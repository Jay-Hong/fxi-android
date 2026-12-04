package com.jay.fxi.data.remote

import com.jay.fxi.admission.DeletionGate
import com.jay.fxi.data.entitlements.AuthObservation
import com.jay.fxi.data.entitlements.DeletionPhase
import com.jay.fxi.data.entitlements.DeletionRecord
import com.jay.fxi.data.entitlements.DeletionSnapshot
import com.jay.fxi.data.entitlements.purge.SettlementOwner
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * P3i-6c §4: a pass with a deletion record asks the runtime with its operation. Before any start, a gate reflecting that
 * operation's record at SERVER_DELETED or later proves both owners absent; any other question keeps the 6b answer.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class TopicRuntimeOwnerDeletionAbsenceTest {
    private val operation = "01234567-89ab-4def-8123-456789abcdef"

    private fun record(phase: DeletionPhase) = DeletionRecord(
        ownerUid = "A", ownerGeneration = 1, operationId = operation, phase = phase, revision = 3,
        createdUtcMillis = 0, updatedUtcMillis = 0, lastAuthUid = "A", observation = AuthObservation.OWNER,
        externalIdentityChange = false, lastExternalChangeRevision = null,
        serverAttempt = if (phase == DeletionPhase.REQUESTING_SERVER) 0 else 1, attemptGeneration = 1,
        sdkAttempt = if (phase >= DeletionPhase.FIREBASE_DELETE_IN_FLIGHT) 1 else 0, sdkPending = false,
        retirement = null, journalReference = null
    )

    private suspend fun <T> TestScope.read(h: C4OwnerHarness, action: suspend () -> T): T {
        val answer = async(start = CoroutineStart.UNDISPATCHED) { action() }
        assertFalse("§4 off-Main read waits for owner Main", answer.isCompleted)
        h.settle()
        assertTrue("§4 settlement read answers on owner Main", answer.isCompleted)
        return answer.await()
    }

    private inline fun withProcessGate(block: (DeletionGate) -> Unit) {
        val previous = DeletionGate.process
        val gate = DeletionGate.install()
        try {
            block(gate)
        } finally {
            // The production gate is process-global. Restore the previous value for the other owner tests.
            DeletionGate::class.java.getDeclaredField("process").apply { isAccessible = true }.set(null, previous)
        }
    }

    @Test
    fun beforeStartOnlyThePasssOwnDeletedOperationIsAbsent() = runTest {
        val h = C4OwnerHarness(this)
        try {
            withProcessGate { gate ->
                for (phase in DeletionPhase.entries.filter { it >= DeletionPhase.SERVER_DELETED }) {
                    gate.restored(DeletionSnapshot.Active(record(phase)))
                    assertSame("§4 graph at $phase", SettlementOwner.ClosedAndAbsent, read(h) { h.owner.settlementGraph(operation) })
                    assertSame("§4 session at $phase", SettlementOwner.ClosedAndAbsent, read(h) { h.owner.settlementSession(operation) })
                    assertSame("§4 another operation", SettlementOwner.Unconfirmed, read(h) { h.owner.settlementGraph("other") })
                    assertSame("§4 an ordinary pass", SettlementOwner.Unconfirmed, read(h) { h.owner.settlementSession() })
                }
                gate.restored(DeletionSnapshot.Active(record(DeletionPhase.REQUESTING_SERVER)))
                assertSame("§4 before the server deleted", SettlementOwner.Unconfirmed, read(h) { h.owner.settlementGraph(operation) })
                gate.restored(DeletionSnapshot.Empty)
                assertSame("§4 an empty gate", SettlementOwner.Unconfirmed, read(h) { h.owner.settlementSession(operation) })
            }
            assertTrue("§4 the questions create no runtime", h.scopes.isEmpty())
        } finally {
            h.ownerMain.cancel()
        }
    }

    @Test
    fun withoutAProcessGateTheAbsenceIsUnconfirmed() = runTest {
        val h = C4OwnerHarness(this)
        try {
            val previous = DeletionGate.process
            DeletionGate::class.java.getDeclaredField("process").apply { isAccessible = true }.set(null, null)
            try {
                assertSame(SettlementOwner.Unconfirmed, read(h) { h.owner.settlementGraph(operation) })
            } finally {
                DeletionGate::class.java.getDeclaredField("process").apply { isAccessible = true }.set(null, previous)
            }
        } finally {
            h.ownerMain.cancel()
        }
    }

    @Test
    fun aStartedRuntimeAnswersAsBefore() = runTest {
        val h = C4OwnerHarness(this)
        try {
            withProcessGate { gate ->
                gate.restored(DeletionSnapshot.Active(record(DeletionPhase.SERVER_DELETED)))
                h.owner.start()
                val session = read(h) { h.owner.settlementSession(operation) }
                assertTrue("§4 a started runtime supplies its session", session is SettlementOwner.Installed)
            }
        } finally {
            h.ownerMain.cancel()
            h.settle()
        }
    }
}
