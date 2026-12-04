package com.jay.fxi.data.local

import com.jay.fxi.admission.DeletionGate
import com.jay.fxi.data.auth.AuthIdentityFence
import com.jay.fxi.data.entitlements.AuthObservation
import com.jay.fxi.data.entitlements.DeletionPhase
import com.jay.fxi.data.entitlements.DeletionRecord
import com.jay.fxi.data.entitlements.DeletionSnapshot
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** P3i-6c D5: a preference writer under the deletion gate, and a deletion operation's closure and release. */
class PurgeWriterDeletionTest {
    private val operation = "01234567-89ab-4def-8123-456789abcdef"
    private val a1 = AuthIdentityFence("A", 1)
    private val a2 = AuthIdentityFence("A", 2)
    private val a5 = AuthIdentityFence("A", 5)
    private val b1 = AuthIdentityFence("B", 1)

    private fun record(phase: DeletionPhase) = DeletionRecord(
        ownerUid = "A", ownerGeneration = 1, operationId = operation, phase = phase, revision = 3,
        createdUtcMillis = 0, updatedUtcMillis = 0, lastAuthUid = "A", observation = AuthObservation.OWNER,
        externalIdentityChange = false, lastExternalChangeRevision = null,
        serverAttempt = if (phase == DeletionPhase.REQUESTING_SERVER) 0 else 1, attemptGeneration = 1,
        sdkAttempt = if (phase >= DeletionPhase.FIREBASE_DELETE_IN_FLIGHT) 1 else 0, sdkPending = false,
        retirement = null, journalReference = null
    )

    private suspend fun PurgeWriterLifetime.wrote(owner: AuthIdentityFence) = write(owner) { true } == true

    @Test fun aWriteBeforeTheFirstReadWaitsAndAcceptsSaysYes() = runTest {
        val gate = DeletionGate()
        val writer = PurgeWriterLifetime { gate }
        assertTrue("accepts answers yes before the read", writer.accepts(a1))
        val waiting = async(start = CoroutineStart.UNDISPATCHED) { writer.wrote(a1) }
        testScheduler.runCurrent()
        assertFalse("the write waits for the read", waiting.isCompleted)
        gate.restored(DeletionSnapshot.Empty)
        assertTrue(waiting.await())
    }

    @Test fun aWriteWaitingForTheReadIsRefusedWhenTheReadFindsItsUidsDeletion() = runTest {
        val gate = DeletionGate()
        val writer = PurgeWriterLifetime { gate }
        val a = async(start = CoroutineStart.UNDISPATCHED) { writer.wrote(a1) }
        val b = async(start = CoroutineStart.UNDISPATCHED) { writer.wrote(b1) }
        gate.restored(DeletionSnapshot.Active(record(DeletionPhase.REQUESTING_SERVER)))
        assertFalse("the deleting uid is refused from the first read, before any close", a.await())
        assertTrue("another uid writes", b.await())
        assertFalse(writer.accepts(a5))
        assertTrue(writer.accepts(b1))
    }

    @Test fun anUnreadableStateRefusesEveryUid() = runTest {
        for (failure in listOf(DeletionSnapshot.IoFailure, DeletionSnapshot.Corrupt("bad"))) {
            val gate = DeletionGate().apply { restored(failure) }
            val writer = PurgeWriterLifetime { gate }
            assertFalse(failure.toString(), writer.accepts(a1))
            assertFalse(failure.toString(), writer.accepts(b1))
            assertFalse(failure.toString(), writer.wrote(b1))
        }
    }

    @Test fun noGateMeansNoDeletionCheck() = runTest {
        val writer = PurgeWriterLifetime { null }
        assertTrue(writer.accepts(a1))
        assertTrue(writer.wrote(a1))
    }

    @Test fun aCloseRefusesEveryGenerationOfItsUidUntilItsOwnRelease() = runTest {
        val writer = PurgeWriterLifetime { null }
        writer.close("A", operation, generation = 2)
        assertFalse(writer.wrote(a1))
        assertFalse(writer.wrote(a2))
        assertFalse("a generation issued during the closure", writer.wrote(a5))
        assertTrue(writer.wrote(b1))
        writer.release("A", "another-operation", generation = 5)
        assertFalse("another operation's release leaves the closure", writer.wrote(AuthIdentityFence("A", 9)))
        writer.release("A", operation, generation = 5)
        assertFalse("callbacks through the release generation stay refused", writer.wrote(a5))
        assertTrue("a generation issued after the release writes", writer.wrote(AuthIdentityFence("A", 6)))
    }

    @Test fun aLateCloseOfAReleasedOperationClosesNothing() = runTest {
        val writer = PurgeWriterLifetime { null }
        writer.close("A", operation, generation = 2)
        writer.release("A", operation, generation = 3)
        writer.close("A", operation, generation = 7)
        assertTrue("the re-entered uid's new generation writes", writer.wrote(AuthIdentityFence("A", 4)))
    }

    @Test fun aSecondCloseOfTheSameOperationOnlyRaisesTheThreshold() = runTest {
        val writer = PurgeWriterLifetime { null }
        writer.close("A", operation, generation = 2)
        writer.close("A", operation, generation = 4)
        writer.release("A", operation, generation = 3)
        assertFalse("the higher close threshold holds after the release", writer.wrote(AuthIdentityFence("A", 4)))
        assertTrue(writer.wrote(a5))
    }

    @Test fun anAcceptedEditFinishesBeforeTheDrainAndALaterOneIsRefused() = runTest {
        val writer = PurgeWriterLifetime { null }
        val inside = CompletableDeferred<Unit>()
        val finish = CompletableDeferred<Unit>()
        val edit = async(start = CoroutineStart.UNDISPATCHED) { writer.write(a1) { inside.complete(Unit); finish.await(); true } }
        inside.await()
        writer.close("A", operation, generation = 1)
        val drain = async(start = CoroutineStart.UNDISPATCHED) { writer.awaitWrites() }
        // A failed assertion still finishes the in-flight edit, so the test fails instead of waiting on it.
        val queued = try {
            assertFalse(drain.isCompleted)
            async(start = CoroutineStart.UNDISPATCHED) { writer.write(a1) { true } }.also { assertFalse("the closed uid is refused while the drain waits", writer.accepts(a1)) }
        } finally {
            finish.complete(Unit)
        }
        drain.await()
        assertNull("a write queued behind the drain is refused", queued.await())
        assertEquals(true, edit.await())
    }

    @Test fun theGateHoldsTheDeletedUidAfterTheClearUntilTheFinalizedReleaseWhichReleasesTheWritersFirst() = runTest {
        val gate = DeletionGate()
        val writer = PurgeWriterLifetime { gate }
        val seen = mutableListOf<String>()
        gate.releasing = { uid, op ->
            seen += "$uid/$op published=${gate.state.value.destination}"
            writer.release(uid, op, generation = 5)
        }
        val terminal = record(DeletionPhase.FIREBASE_DELETED)
        gate.restored(DeletionSnapshot.Active(terminal))
        writer.close("A", operation, generation = 2)
        val approval = checkNotNull(gate.approveFinalize(terminal))
        gate.restored(DeletionSnapshot.Empty)
        assertFalse("the clear alone does not admit the deleted uid", writer.accepts(AuthIdentityFence("A", 6)))
        assertTrue(gate.releaseFinalized(approval))
        assertEquals(listOf("A/$operation published=Active"), seen)
        assertFalse(writer.wrote(a5))
        assertTrue(writer.wrote(AuthIdentityFence("A", 6)))
    }

    @Test fun aCancelledOperationLiftsTheGatesHoldWithoutAWriterRelease() = runTest {
        val gate = DeletionGate()
        val writer = PurgeWriterLifetime { gate }
        var releases = 0
        gate.releasing = { _, _ -> releases++ }
        gate.restored(DeletionSnapshot.Active(record(DeletionPhase.REQUESTING_SERVER)))
        val approval = checkNotNull(gate.approveCancel(operation, null))
        gate.restored(DeletionSnapshot.Empty)
        assertTrue(gate.releaseCancelled(approval))
        assertEquals(0, releases)
        assertTrue("the cancelled operation's uid writes again", writer.wrote(a1))
    }
}
