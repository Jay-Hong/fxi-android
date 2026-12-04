package com.jay.fxi.di

import com.jay.fxi.admission.DeletionGate
import com.jay.fxi.data.auth.AuthFenceStream
import com.jay.fxi.data.auth.AuthGenerationSource
import com.jay.fxi.data.auth.AuthIdentityFence
import com.jay.fxi.data.entitlements.AuthObservation
import com.jay.fxi.data.entitlements.DeletionPhase
import com.jay.fxi.data.entitlements.DeletionRecord
import com.jay.fxi.data.entitlements.DeletionSnapshot
import com.jay.fxi.data.local.PurgeWriterLifetime
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** P3i-6c B6_LATE_WRITER: a deletion pass closes the four preference writers for its operation; the finalized release ends it. */
class DeletionPassWritersTest {
    private val operation = "01234567-89ab-4def-8123-456789abcdef"
    private var generation = 2L
    private val gate = DeletionGate()
    private val writers = List(4) { PurgeWriterLifetime { gate } }
    private val pass = DeletionPassWriters(writers, AuthGenerationSource { generation }) { gate }
    // Writers without a gate: only their own closures refuse a uid.
    private val bare = List(4) { PurgeWriterLifetime { null } }
    private val barePass = DeletionPassWriters(bare, AuthGenerationSource { generation }) { gate }

    private fun record(phase: DeletionPhase) = DeletionRecord(
        ownerUid = "A", ownerGeneration = 1, operationId = operation, phase = phase, revision = 3,
        createdUtcMillis = 0, updatedUtcMillis = 0, lastAuthUid = "A", observation = AuthObservation.OWNER,
        externalIdentityChange = false, lastExternalChangeRevision = null,
        serverAttempt = if (phase == DeletionPhase.REQUESTING_SERVER) 0 else 1, attemptGeneration = 1,
        sdkAttempt = if (phase >= DeletionPhase.FIREBASE_DELETE_IN_FLIGHT) 1 else 0, sdkPending = false,
        retirement = null, journalReference = null
    )

    private fun fence(uid: String, at: Long) = AuthIdentityFence(uid, at)
    private suspend fun PurgeWriterLifetime.wrote(owner: AuthIdentityFence) = write(owner) { true } == true

    @Test fun theGenerationIsTheFenceIssuersOrFailsWhenItHasNone() {
        class Issuer : AuthFenceStream, AuthGenerationSource {
            override fun observe(onFence: (AuthIdentityFence?) -> Unit) = Unit
            override fun currentGeneration() = 4L
        }
        val issuer = Issuer()
        assertSame(issuer, SettlementModule.provideAuthGenerationSource(issuer))
        val none = SettlementModule.provideAuthGenerationSource(AuthFenceStream { })
        assertTrue("a tracker without a generation fails on use",
            runCatching { none.currentGeneration() }.exceptionOrNull() is IllegalStateException)
    }

    @Test fun anOrdinaryPassClosesNothingAndPassesNoFence() = runTest {
        gate.restored(DeletionSnapshot.Empty)
        var passed: AuthIdentityFence? = fence("x", 0)
        assertEquals("used", pass.withWritersClosed(null) { passed = it; "used" })
        assertNull(passed)
        writers.forEach { assertTrue(it.wrote(fence("A", 2))) }
    }

    @Test fun aRecordTheGateDoesNotReflectAsDeletedIsRefusedBeforeAnyClose() = runTest {
        for (reflected in listOf(DeletionSnapshot.Empty, DeletionSnapshot.Active(record(DeletionPhase.REQUESTING_SERVER)))) {
            gate.restored(reflected)
            val refusal = runCatching { barePass.withWritersClosed(record(DeletionPhase.SERVER_DELETED)) { throw AssertionError("used") } }
            assertTrue(reflected.toString(), refusal.exceptionOrNull() is IllegalStateException)
            bare.forEach { assertTrue("no closure was made: $reflected", it.wrote(fence("A", 2))) }
        }
    }

    @Test fun allFourCloseBeforeTheFirstDrainAndAnotherUidKeepsWriting() = runTest {
        gate.restored(DeletionSnapshot.Active(record(DeletionPhase.SERVER_DELETED)))
        // An edit accepted for B is in flight on the first writer: the pass waits for it.
        val inside = CompletableDeferred<Unit>()
        val finish = CompletableDeferred<Unit>()
        val edit = async(start = CoroutineStart.UNDISPATCHED) {
            bare[0].write(fence("B", 1)) { inside.complete(Unit); finish.await(); true }
        }
        inside.await()
        var used = false
        val closed = async(start = CoroutineStart.UNDISPATCHED) { barePass.withWritersClosed(record(DeletionPhase.SERVER_DELETED)) { used = true; it } }
        // A failed assertion still finishes the in-flight edit, so the test fails instead of waiting on it.
        try {
            assertFalse("the pass waits for the first drain", closed.isCompleted)
            generation = 7
            for (writer in bare.drop(1)) {
                assertFalse("closed before the first drain", writer.wrote(fence("A", 2)))
                assertFalse("a generation issued during the closure", writer.wrote(fence("A", 7)))
                assertTrue(writer.wrote(fence("B", 7)))
            }
            assertFalse(used)
        } finally {
            finish.complete(Unit)
        }
        assertNull(closed.await())
        assertTrue(used)
        assertEquals(true, edit.await())
    }

    @Test fun theFinalizedReleaseEndsTheClosuresAndOnlyALaterGenerationWrites() = runTest {
        gate.releasing = pass::release
        val terminal = record(DeletionPhase.FIREBASE_DELETED)
        gate.restored(DeletionSnapshot.Active(terminal))
        pass.withWritersClosed(terminal) { }
        generation = 5
        val approval = checkNotNull(gate.approveFinalize(terminal))
        gate.restored(DeletionSnapshot.Empty)
        writers.forEach { assertFalse("held until the release", it.accepts(fence("A", 6))) }
        assertTrue(gate.releaseFinalized(approval))
        for (writer in writers) {
            assertFalse("a callback through the release generation", writer.wrote(fence("A", 5)))
            assertTrue("the same uid signed in again after the release", writer.wrote(fence("A", 6)))
        }
        // A late pass of the released operation is refused before any close.
        val late = runCatching { pass.withWritersClosed(terminal) { throw AssertionError("used") } }
        assertTrue(late.exceptionOrNull() is IllegalStateException)
        writers.forEach { assertTrue(it.wrote(fence("A", 6))) }
    }
}
