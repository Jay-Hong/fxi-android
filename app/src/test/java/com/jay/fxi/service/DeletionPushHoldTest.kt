package com.jay.fxi.service

import com.jay.fxi.admission.DeletionGate
import com.jay.fxi.data.auth.AuthIdentityFence
import com.jay.fxi.data.entitlements.DeletionSnapshot
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Assert.*
import org.junit.Test

class DeletionPushHoldTest {
    private val owner = AuthIdentityFence("A", 1)
    private val gate = DeletionGate().apply { restored(DeletionSnapshot.Empty) }
    private val post = CompletableDeferred<Unit>()
    private val token = CompletableDeferred<String?>()
    private var markBarrier: CompletableDeferred<Unit>? = null
    private var marks = 0
    private var ledgerWrite: CompletableDeferred<Unit>? = null
    private var sent = 0
    private var recorded = 0
    private val push = PushRegistrationCoordinator(
        ledger = object : PushRegistrationLedger {
            override suspend fun entries() = emptyList<PushLedgerEntry>()
            override suspend fun recordMayExist(uid: String, token: String): PushLedgerEntry {
                ledgerWrite?.await()
                return PushLedgerEntry((++recorded).toLong(), uid, token, PushRegistrationState.MAY_EXIST)
            }
            override suspend fun markOwed(uid: String): List<PushLedgerEntry> {
                marks++
                markBarrier?.await()
                return emptyList()
            }
            override suspend fun recordOwed(uid: String, token: String): PushLedgerEntry = error("unexpected")
            override suspend fun complete(entry: PushLedgerEntry): Boolean = error("unexpected")
        },
        server = object : PushDeviceServer {
            override suspend fun session(owner: AuthIdentityFence) = object : PushServerSession {
                override suspend fun register(token: String): RegisterReply { sent++; post.await(); return RegisterReply(RegisterOutcome.REGISTERED) }
                override suspend fun unregister(token: String): DeleteResult = error("unexpected")
            }
        },
        currentFence = { owner }, eligible = { true }, deviceToken = { token.await() }, clearLegacyLocalState = {}
    )

    @Test fun unregisterWithRetiredPermitCancelsTheIdentityTransition() = runTest {
        val permit = gate.capture()!!
        val hold = gate.hold(owner)!!
        assertTrue(gate.cancelUnsentHold(hold, owner) { DeletionSnapshot.Empty })
        assertFalse(permit.current())
        // Inspect the original exception before withContext can recover its coroutine stack trace.
        val refusal = withContext(permit) {
            runCatching { push.unregister(owner) }.exceptionOrNull()
        }
        assertTrue("retired admission cancels sign-out", refusal is kotlinx.coroutines.CancellationException)
        assertTrue("gate refusal is the direct cause", refusal?.cause is DeletionGate.Refused)
        assertEquals(0, marks)
        assertEquals(0, recorded)
        assertEquals(0, sent)

        token.complete(null)
        withContext(gate.capture()!!) { push.unregister(owner) }
        assertEquals(1, marks)
    }

    @Test fun holdAfterUnregisterAdmissionCancelsSignOutEvenIfCleanupReturnsNormally() = runTest {
        token.complete(null)
        val permit = gate.capture()!!
        val barrier = CompletableDeferred<Unit>()
        markBarrier = barrier
        val unregister = async(permit, start = CoroutineStart.UNDISPATCHED) { push.unregister(owner) }
        testScheduler.runCurrent()
        assertEquals(1, marks)
        assertFalse(unregister.isCompleted)
        val hold = gate.hold(owner)!!
        barrier.complete(Unit)
        val refusal = runCatching { unregister.await() }.exceptionOrNull()
        assertTrue(refusal is kotlinx.coroutines.CancellationException)
        assertEquals("Deletion admission retired during sign-out", refusal?.message)
        assertTrue(gate.cancelUnsentHold(hold, owner) { DeletionSnapshot.Empty })
        withContext(gate.capture()!!) { push.unregister(owner) }
        assertEquals(2, marks)
    }

    @Test fun postedRegistrationDrainsAfterLedgerAndBeforeProceed() = runTest {
        val permit = gate.capture()!!
        val registration = async(permit, start = CoroutineStart.UNDISPATCHED) { push.register(owner, "rotation") }
        assertEquals(1, sent)
        assertEquals(1, recorded)
        val held = PushRegistrationCoordinator.holdDeletion(gate, owner) { owner }!!
        val drain = async(start = CoroutineStart.UNDISPATCHED) { PushRegistrationCoordinator.drainDeletion(gate, held, owner, priorMutationsSettled = true) }
        assertFalse(drain.isCompleted)
        assertEquals(RegisterOutcome.HELD, withContext(permit) { push.register(owner, "late") })
        post.complete(Unit)
        assertEquals(RegisterOutcome.REGISTERED, registration.await())
        assertTrue(drain.await())
        assertEquals(1, sent)
    }

    @Test fun evaluationWaitingForTokenCannotRegisterAfterHoldAndRelease() = runTest {
        val permit = gate.capture()!!
        val waiting = async(permit, start = CoroutineStart.UNDISPATCHED) { push.register(owner) }
        val held = PushRegistrationCoordinator.holdDeletion(gate, owner) { owner }!!
        assertTrue(PushRegistrationCoordinator.cancelUnsent(gate, held, owner) { DeletionSnapshot.Empty })
        token.complete("old")
        assertEquals(RegisterOutcome.HELD, waiting.await())
        assertEquals(0, sent)
        post.complete(Unit)
        assertEquals(RegisterOutcome.REGISTERED, withContext(gate.capture()!!) { push.register(owner, "new") })
        assertEquals(1, sent)
    }
    @Test fun ledgerReservationMustSettleAndOldRotationCannotMoveToAnotherOwner() = runTest {
        val permit = gate.capture()!!.forOwner(owner)
        val b = AuthIdentityFence("B", 2)
        assertEquals(RegisterOutcome.STALE, withContext(permit) { push.register(b, "from-A") })
        ledgerWrite = CompletableDeferred()
        val waiting = async(permit, start = CoroutineStart.UNDISPATCHED) { push.register(owner, "old") }
        val held = PushRegistrationCoordinator.holdDeletion(gate, owner) { owner }!!
        val drained = async(start = CoroutineStart.UNDISPATCHED) { gate.drain(held, owner, priorMutationsSettled = true) }
        assertFalse(drained.isCompleted)
        assertEquals(0, recorded)
        ledgerWrite!!.complete(Unit)
        assertEquals(RegisterOutcome.HELD, waiting.await())
        assertEquals(1, recorded)
        assertEquals(0, sent)
        assertTrue(drained.await())
        assertFalse(gate.drain(held, owner, priorMutationsSettled = true))
    }
}
