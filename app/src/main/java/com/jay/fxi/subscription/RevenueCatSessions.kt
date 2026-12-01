package com.jay.fxi.subscription

import com.jay.fxi.admission.DeletionGate
import com.jay.fxi.data.auth.AuthIdentityFence
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

/**
 * The subscription session RevenueCat work is bound to (S10-6 design record §RC 2-3, contract amendment r3 §D), kept apart
 * from the SDK and the screens so it can be tested: the signed-in state, the session number, its uid, and the auth fence
 * observed when it began. Every caller handed out checks, when its SDK call starts and when its result is applied, that the
 * session is unchanged and the live auth fence is still the one the session began with.
 */
internal class RevenueCatSessions(
    private val currentFence: () -> AuthIdentityFence?,
    private val ticket: () -> DeletionGate.Permit? = { DeletionGate.ticket() }
) {
    /** A begun session; [fresh] when it replaced another or none. */
    class Begun(val session: Long, val fresh: Boolean)

    private val active = AtomicBoolean(false)
    private val session = AtomicLong(0)
    private val uid = AtomicReference<String?>(null)
    private val fence = AtomicReference<AuthIdentityFence?>(null)
    private val scheduledLogin = AtomicReference<Pair<Long, Long?>?>(null)

    val isActive: Boolean get() = active.get()
    val current: Long get() = session.get()
    val currentUid: String? get() = uid.get()

    /** [observed]'s session, paired with the auth fence of this moment; the same uid and fence keep the session. */
    fun begin(observed: String): Begun {
        // A fence of another uid binds nothing: the session then starts no RC work.
        val observedFence = currentFence()?.takeIf { it.uid == observed }
        if (active.get() && uid.get() == observed && fence.get() == observedFence) return Begun(session.get(), false)
        val begun = session.incrementAndGet()
        uid.set(observed)
        fence.set(observedFence)
        active.set(true)
        return Begun(begun, true)
    }

    /** Ends the session; anything bound to it is no longer current. */
    fun signOut() {
        session.incrementAndGet()
        uid.set(null)
        fence.set(null)
        active.set(false)
    }

    private fun isCurrent(expected: Long, owner: AuthIdentityFence) =
        active.get() && session.get() == expected && fence.get() == owner && currentFence() == owner

    /**
     * The login of [observed]'s current session under [permit]. Null when the session has no fence of that uid, or when
     * the same session's login is already scheduled under the same permit revision (a repeated observation joins it).
     */
    fun loginCaller(observed: String, permit: DeletionGate.Permit?): RevenueCatCaller? {
        val expected = session.get()
        val owner = fence.get()?.takeIf { active.get() && it.uid == observed } ?: return null
        val key = expected to permit?.revision
        if (scheduledLogin.getAndSet(key) == key) return null
        return RevenueCatCaller(permit, owner) { isCurrent(expected, owner) }
    }

    /** A re-query or a transaction of the current session, captured now: its uid and caller; null without one. */
    fun capture(): Pair<String, RevenueCatCaller>? {
        if (!active.get()) return null
        val expected = session.get()
        val owner = fence.get() ?: return null
        val caller = RevenueCatCaller.capture(owner, ticket) { isCurrent(expected, owner) } ?: return null
        return owner.uid to caller
    }

    /** The logout for the sign-out just observed: refused once another session begins or the fence is no longer empty. */
    fun signedOutCaller(): RevenueCatCaller? {
        if (active.get()) return null
        val signedOut = session.get()
        return RevenueCatCaller.capture(null, ticket) { !active.get() && session.get() == signedOut && currentFence() == null }
    }
}
