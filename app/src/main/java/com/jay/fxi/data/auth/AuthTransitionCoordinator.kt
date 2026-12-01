package com.jay.fxi.data.auth

import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Serializes app-owned Firebase sign-in and sign-out transitions within this process. */
@Singleton
class AuthTransitionCoordinator internal constructor(
    private val processScope: CoroutineScope,
    private val beforeTrackedTransition: () -> Unit = {},
    private val deletionGate: () -> com.jay.fxi.admission.DeletionGate? = { com.jay.fxi.admission.DeletionGate.process }
) {
    @Inject
    constructor(authTokenProvider: AuthTokenProvider) : this(
        processScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate),
        beforeTrackedTransition = { authTokenProvider.advanceGenerationBeforeSignIn() }
    )

    private val mutex = Mutex()

    suspend fun <T> withTransition(block: suspend () -> T): T = mutex.withLock {
        block()
    }

    /**
     * Waits for the transition lease in the caller so cancellation can discard queued UI work.
     * Once the lease is acquired, the SDK operation starts undispatched and ownership moves to the
     * process scope until that already-started operation reaches a terminal state.
     */
    suspend fun <T> withTrackedTransition(block: suspend () -> T): T =
        handOff(beforeTrackedTransition, block)

    /**
     * The same hand-off as [withTrackedTransition], without the sign-in hook. For sign-out.
     *
     * The sign-in hook uses the announcing invalidation path. Sign-out instead uses
     * [AuthTokenProvider.invalidateCurrentSession], whose retire step does not announce its
     * generation change; an identity change found by its preceding observation can still be
     * delivered. Announcing the retirement's same-uid fence could make AuthAccessBinder rebind
     * the uid being signed out.
     */
    suspend fun <T> withHandedOffTransition(block: suspend () -> T): T = handOff({}, block)

    /**
     * S10-6: the account deletion's own Firebase transitions (owner reauthentication, recovery sign-in, the SDK delete and
     * the final sign-out). The same lease and hand-off, without the external admission: the deletion coordinator checks
     * its operation and fence inside [block], and records what it observes.
     */
    internal suspend fun <T> withOwnedTransition(block: suspend () -> T): T = handOff({}, block, external = false)

    /**
     * S10-6: an app-owned sign-in or sign-out outside the deletion runs only on an open deletion gate. Its admission is
     * taken before the first identity effect — the generation step and the SDK call — and kept until the started
     * operation ends, so a deletion hold either refuses it or its drain waits for it. Any other destination refuses it.
     */
    private fun admitExternal(): com.jay.fxi.admission.DeletionGate.Permit? {
        val gate = deletionGate() ?: return null
        val permit = gate.capture() ?: throw com.jay.fxi.admission.DeletionGate.Refused()
        gate.enter(permit)
        return permit
    }

    private suspend fun <T> handOff(before: () -> Unit, block: suspend () -> T, external: Boolean = true): T {
        currentCoroutineContext().ensureActive()
        val lockOwner = Any()
        mutex.lock(lockOwner)
        var handedOff = false
        try {
            // A caller canceled while queued must not start a stale Firebase operation after the
            // preceding transition releases the mutex.
            currentCoroutineContext().ensureActive()
            val operation = processScope.async(start = CoroutineStart.UNDISPATCHED) {
                try {
                    val permit = if (external) admitExternal() else null
                    try {
                        // The block's sends (a sign-out's unregister and invalidation) use this one admission.
                        kotlinx.coroutines.withContext(permit ?: kotlin.coroutines.EmptyCoroutineContext) {
                            before()
                            block()
                        }
                    } finally {
                        permit?.gate?.finish()
                    }
                } finally {
                    mutex.unlock(lockOwner)
                }
            }
            handedOff = true
            return operation.await()
        } finally {
            if (!handedOff) {
                mutex.unlock(lockOwner)
            }
        }
    }
}
