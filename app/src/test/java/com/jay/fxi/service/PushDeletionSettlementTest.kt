package com.jay.fxi.service

import com.jay.fxi.data.auth.AuthIdentityFence
import com.jay.fxi.data.entitlements.AuthObservation
import com.jay.fxi.data.entitlements.DeletionPhase
import com.jay.fxi.data.entitlements.DeletionRecord
import com.jay.fxi.data.entitlements.ObligationState
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** P3i-6c D9a: the registration obligation of a deletion record, settled locally at its terminal. */
class PushDeletionSettlementTest {
    private class Ledger : PushRegistrationLedger {
        var state = PushLedger.EMPTY
        var reads = 0
        var failRead: Int? = null
        var failComplete = false
        var refuseComplete = false

        override suspend fun entries(): List<PushLedgerEntry> {
            reads += 1
            if (reads == failRead) throw IOException("read")
            return state.entries
        }
        override suspend fun recordMayExist(uid: String, token: String): PushLedgerEntry? =
            apply(PushLedgerTransitions.recordMayExist(state, uid, token))
        override suspend fun markOwed(uid: String): List<PushLedgerEntry> = apply(PushLedgerTransitions.markOwed(state, uid))
        override suspend fun recordOwed(uid: String, token: String): PushLedgerEntry =
            apply(PushLedgerTransitions.recordOwed(state, uid, token))
        override suspend fun complete(entry: PushLedgerEntry): Boolean {
            if (failComplete) throw IOException("write")
            if (refuseComplete) return false
            return apply(PushLedgerTransitions.complete(state, entry))
        }
        private fun <T> apply(result: PushLedgerTransitions.Result<T>): T { state = result.ledger; return result.value }
    }

    private val ledger = Ledger()
    private var prefsReads = 0
    private var prefs: suspend () -> Map<String, Any>? = { emptyMap() }
    private val push = PushRegistrationCoordinator(
        ledger = ledger,
        server = object : PushDeviceServer {
            override suspend fun session(owner: AuthIdentityFence): PushServerSession? = error("no network at the terminal")
        },
        currentFence = { null }, eligible = { false }, deviceToken = { null }, clearLegacyLocalState = {}
    )

    private fun record(phase: DeletionPhase) = DeletionRecord(
        ownerUid = "A", ownerGeneration = 1, operationId = "01234567-89ab-4def-8123-456789abcdef", phase = phase,
        revision = 3, createdUtcMillis = 0, updatedUtcMillis = 0, lastAuthUid = "A", observation = AuthObservation.OWNER,
        externalIdentityChange = false, lastExternalChangeRevision = null,
        serverAttempt = if (phase == DeletionPhase.REQUESTING_SERVER) 0 else 1, attemptGeneration = 1,
        sdkAttempt = if (phase >= DeletionPhase.FIREBASE_DELETE_IN_FLIGHT) 1 else 0, sdkPending = false,
        retirement = null, journalReference = null
    )

    private suspend fun seed() {
        ledger.recordMayExist("A", "t1")
        ledger.recordOwed("A", "t2")
        ledger.recordMayExist("B", "t3")
        ledger.reads = 0
    }

    private suspend fun settle(phase: DeletionPhase = DeletionPhase.FIREBASE_DELETED) =
        push.settleDeleted(record(phase)) { prefsReads += 1; prefs() }

    private fun uids() = ledger.state.entries.map { it.uid to it.token }

    @Test fun beforeTheServerDeletedNothingIsSettled() = runTest {
        seed()
        assertEquals(ObligationState.PENDING, settle(DeletionPhase.REQUESTING_SERVER))
        assertEquals(listOf("A" to "t1", "A" to "t2", "B" to "t3"), uids())
        assertEquals(0, ledger.reads)
        assertEquals(0, prefsReads)
    }

    @Test fun eachPhaseAfterTheServerDeletedSettlesOnlyTheOwnersEntries() = runTest {
        for (phase in DeletionPhase.entries.filter { it >= DeletionPhase.SERVER_DELETED }) {
            ledger.state = PushLedger.EMPTY
            seed()
            assertEquals(phase.name, ObligationState.DONE, settle(phase))
            assertEquals(phase.name, listOf("B" to "t3"), uids())
        }
    }

    @Test fun anEmptyLedgerWithEmptyClosedPreferencesIsDone() = runTest {
        assertEquals(ObligationState.DONE, settle())
        assertEquals(2, ledger.reads)
        assertEquals(1, prefsReads)
    }

    @Test fun openPreferencesArePending() = runTest {
        seed()
        prefs = { null }
        assertEquals(ObligationState.PENDING, settle())
        assertEquals("the ledger is still settled", listOf("B" to "t3"), uids())
    }

    @Test fun anyClosedPreferenceValueIsPending() = runTest {
        for (value in listOf<Map<String, Any>>(mapOf(PUSH_PREFS_INTENT to false), mapOf(PUSH_PREFS_INTENT to true),
            mapOf("fcm_token" to "left"))) {
            prefs = { value }
            assertEquals(value.toString(), ObligationState.PENDING, settle())
        }
    }

    @Test fun anEntryTheLedgerKeepsIsPendingBeforeThePreferencesAreRead() = runTest {
        seed()
        ledger.refuseComplete = true
        assertEquals(ObligationState.PENDING, settle())
        assertEquals(0, prefsReads)
    }

    @Test fun ledgerAndPreferenceFailuresAreFailed() = runTest {
        seed()
        ledger.failComplete = true
        assertEquals("complete", ObligationState.FAILED, settle())
        ledger.failComplete = false
        for (read in 1..2) {
            ledger.state = PushLedger.EMPTY
            seed()
            ledger.failRead = read
            assertEquals("read $read", ObligationState.FAILED, settle())
        }
        ledger.failRead = null
        prefs = { throw IOException("bak") }
        assertEquals("preferences", ObligationState.FAILED, settle())
        prefs = { throw IllegalArgumentException("Unexpected push preferences root") }
        assertEquals("malformed preferences", ObligationState.FAILED, settle())
    }

    @Test fun cancellationPropagates() = runTest {
        prefs = { throw CancellationException("stopped") }
        val thrown = runCatching { settle() }.exceptionOrNull()
        assertTrue(thrown is CancellationException)
        assertEquals("stopped", thrown?.message)
    }

    @Test fun unrecordedMarksOfTheUidAreSettledAndOthersKept() {
        val memory = UnrecordedObligations()
        memory.markUid("A", 1)
        memory.remember("A", "t1", 1)
        memory.markUid("B", 2)
        memory.remember("B", "t3", 2)
        memory.settleUid("A")
        assertNull(memory.uidMark("A"))
        assertNull(memory.tokenMark("A", "t1"))
        assertEquals(2L, memory.uidMark("B"))
        assertEquals(2L, memory.tokenMark("B", "t3"))
    }
}
