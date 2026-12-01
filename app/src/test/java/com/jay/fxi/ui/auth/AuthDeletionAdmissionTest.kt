package com.jay.fxi.ui.auth

import com.jay.fxi.admission.DeletionGate
import com.jay.fxi.data.auth.AuthIdentityFence
import com.jay.fxi.data.auth.AuthTransitionCoordinator
import com.jay.fxi.data.entitlements.DeletionSnapshot
import com.jay.fxi.data.entitlements.SignOutStart
import com.jay.fxi.data.entitlements.SignOutTicket
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** S10-6: app-owned auth transitions against the deletion gate, and the sign-out carry-over (s10_6_carryover.r1.md). */
@OptIn(ExperimentalCoroutinesApi::class)
class AuthDeletionAdmissionTest {
    private val owner = AuthIdentityFence("A", 1)
    private val ticket = SignOutTicket(1)

    @Test fun anExternalTransitionStartedOnAnOpenGateIsAwaitedByTheHoldsDrain() = runTest {
        val gate = DeletionGate().apply { restored(DeletionSnapshot.Empty) }
        var generationSteps = 0
        val coordinator = AuthTransitionCoordinator(backgroundScope, { generationSteps++ }) { gate }
        val sdk = CompletableDeferred<Unit>()
        val signIn = async { coordinator.withTrackedTransition { sdk.await(); "signed-in" } }
        runCurrent()
        assertEquals(1, generationSteps)
        val hold = checkNotNull(gate.hold(owner))
        val drain = async(start = CoroutineStart.UNDISPATCHED) { gate.drain(hold, owner, orderedServer = true, priorMutationsSettled = true) }
        assertFalse("the drain waits for the admitted SDK transition", drain.isCompleted)
        sdk.complete(Unit)
        assertEquals("signed-in", signIn.await())
        assertTrue(drain.await())
    }

    @Test fun aHeldOrLockedGateRefusesAnExternalTransitionBeforeItsGenerationStep() = runTest {
        val active = DeletionSnapshot.Active(com.jay.fxi.data.entitlements.DeletionRecord(
            ownerUid = "A", ownerGeneration = 1, operationId = "01234567-89ab-4def-8123-456789abcdef",
            phase = com.jay.fxi.data.entitlements.DeletionPhase.REQUESTING_SERVER, revision = 1, createdUtcMillis = 0,
            updatedUtcMillis = 0, lastAuthUid = "A", observation = com.jay.fxi.data.entitlements.AuthObservation.OWNER,
            externalIdentityChange = false, lastExternalChangeRevision = null, serverAttempt = 0, attemptGeneration = 1,
            sdkAttempt = 0, sdkPending = false, retirement = null, journalReference = null))
        for (state in listOf("held", "active", "reading", "recovery")) {
            val gate = DeletionGate()
            when (state) {
                "held" -> { gate.restored(DeletionSnapshot.Empty); checkNotNull(gate.hold(owner)) }
                "active" -> gate.restored(active)
                "reading" -> Unit
                "recovery" -> gate.restored(DeletionSnapshot.IoFailure)
            }
            var generationSteps = 0
            var sdkCalls = 0
            val scope = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler))
            val coordinator = AuthTransitionCoordinator(scope, { generationSteps++ }) { gate }
            val refused = runCatching { coordinator.withTrackedTransition { sdkCalls++ } }.exceptionOrNull()
            assertTrue(state, refused is DeletionGate.Refused)
            assertEquals(state, 0, generationSteps)
            assertEquals(state, 0, sdkCalls)
        }
    }

    @Test fun aHoldDuringTheUnregisterWaitRefusesInvalidationAndSignOutAfterTheDeadline() = runTest {
        for (holdArrives in listOf(true, false)) {
            val gate = DeletionGate().apply { restored(DeletionSnapshot.Empty) }
            val coordinator = AuthTransitionCoordinator(backgroundScope) { gate }
            val waiting = CompletableDeferred<Unit>()
            var invalidations = 0
            var signOuts = 0
            val signOut = async {
                handedOffSignOut(
                    coordinator = coordinator,
                    owner = owner,
                    begin = { SignOutStart.Armed(ticket) },
                    stopDriver = {},
                    unregister = { waiting.complete(Unit); awaitCancellation() },
                    invalidate = { invalidations++; true },
                    signOut = { signOuts++ },
                    unregisterDeadlineMillis = 1_000,
                    deletionGate = gate
                )
            }
            waiting.await()
            if (holdArrives) checkNotNull(gate.hold(owner))
            advanceTimeBy(1_001)
            signOut.await()
            if (holdArrives) {
                assertEquals("invalidation after a hold", 0, invalidations)
                assertEquals("sign-out after a hold", 0, signOuts)
            } else {
                assertEquals("the existing timeout policy continues", 1, invalidations)
                assertEquals(1, signOuts)
            }
        }
    }

    @Test fun aSignOutRefusedByAClosedGateReturnsWithoutAnyEffect() = runTest {
        val gate = DeletionGate().apply { restored(DeletionSnapshot.Empty) }
        checkNotNull(gate.hold(owner))
        val scope = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler))
        val coordinator = AuthTransitionCoordinator(scope) { gate }
        var effects = 0
        handedOffSignOut(
            coordinator = coordinator,
            owner = owner,
            begin = { effects++; SignOutStart.Armed(ticket) },
            stopDriver = { effects++ },
            unregister = { effects++ },
            invalidate = { effects++; true },
            signOut = { effects++ },
            deletionGate = gate
        )
        assertEquals("no begin, unregister, invalidation or sign-out, and no exception", 0, effects)
    }
}
