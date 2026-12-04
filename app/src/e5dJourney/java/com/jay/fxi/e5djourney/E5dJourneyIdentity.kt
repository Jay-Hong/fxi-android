package com.jay.fxi.e5djourney

import com.jay.fxi.data.auth.AuthFenceStream
import com.jay.fxi.data.auth.AuthGenerationSource
import com.jay.fxi.data.auth.AuthIdentity
import com.jay.fxi.data.auth.AuthIdentityChangedException
import com.jay.fxi.data.auth.AuthIdentityFence
import com.jay.fxi.data.auth.AuthSessionGenerationTracker
import com.jay.fxi.data.auth.AuthTokenSource
import com.jay.fxi.data.auth.AuthUnavailableException
import com.jay.fxi.data.auth.AuthUserObservation
import com.jay.fxi.data.auth.ObservedAuthUser
import com.jay.fxi.data.auth.ObservedAuthUserHandle
import com.jay.fxi.data.auth.SerialDeliveryPump
import java.util.concurrent.CopyOnWriteArrayList

/**
 * S7 E5d-J (`e5dj_j2_plan.claude.r3.md` §2, R8): the journey's one owner, behind the three auth bindings, outside Firebase. It
 * keeps the same generation contract as the real sources — one tracker for identity, fences and their order — and starts signed
 * in, as a returning user after a process death would be. [signOut] and [signIn] are the logout case's transitions; they go
 * through the same tracker and notices every auth consumer already reads, so Root and Route see an ordinary auth change.
 *
 * S10-6 (②-B design record §2): the deletion journey restores the local session from its persisted state ([initial]) instead
 * of the per-PID signed-in seed, may sign in the second account [UID_B], and gives each account its own bearer so the test
 * APK's ledger tells the two apart. Each transition is handed to [persist], as Firebase keeps its current user.
 */
internal class E5dJourneyIdentity(
    private val post: (Runnable) -> Unit,
    initial: String? = UID,
    private val persist: (String?) -> Unit = {}
) : AuthUserObservation, AuthTokenSource, AuthFenceStream, AuthGenerationSource {
    private val lock = Any()
    private var session = Any()
    private var uid: String = initial ?: UID

    // Seeded with the signed-in owner, as the real source seeds its tracker with Firebase's current user: a returning user's
    // cold start begins at generation 1 and never hands a subscriber a signed-out fence first.
    private val tracker = AuthSessionGenerationTracker(initial, if (initial != null) session else null)
    private val pump = SerialDeliveryPump { synchronized(lock) { tracker.drainOutbox() } }
    private var signedIn = initial != null
    private val listeners = CopyOnWriteArrayList<() -> Unit>()

    override fun currentGeneration(): Long = tracker.currentGeneration

    fun signIn() = transition(to = true, account = synchronized(lock) { uid })

    fun signOut() = transition(to = false, account = synchronized(lock) { uid })

    /** Signs [account] in, replacing whoever was signed in (S10-6 recovery sign-in). */
    fun signInAs(account: String) = transition(to = true, account = account)

    /**
     * S10-7 (Sol pre r1 Q1): the app-owned sign-out's last step, for [expected] only. Under the lock the current session must be
     * the one [expected]'s successful retire left — the same account, signed in, at exactly the next generation (a retire moves
     * the generation by one and announces nothing). Only then are the sign-out and its stored session applied, inside the same
     * lock, so an account signed in around this step keeps both its identity and its stored session. Returns whether it did.
     */
    fun signOutRetired(expected: AuthIdentityFence): Boolean {
        synchronized(lock) {
            if (!signedIn || uid != expected.uid) return false
            if (observedIdentity() != AuthIdentity(expected.uid, expected.authGeneration + 1)) return false
            signedIn = false
            observedIdentity()
            persist(null)
        }
        pump.run()
        E5dJourneyRecord.add("auth", "signed-out")
        for (listener in listeners) post(Runnable { if (listener in listeners) listener() })
        return true
    }

    fun isSignedIn(): Boolean = synchronized(lock) { signedIn }

    /** The signed-in account, or null. */
    fun currentUid(): String? = synchronized(lock) { uid.takeIf { signedIn } }

    private fun transition(to: Boolean, account: String) {
        synchronized(lock) {
            if (signedIn == to && uid == account) return
            if (uid != account) session = Any()
            uid = account
            signedIn = to
            observedIdentity()
        }
        pump.run()
        persist(if (to) account else null)
        E5dJourneyRecord.add("auth", if (to) "signed-in $account" else "signed-out")
        for (listener in listeners) post(Runnable { if (listener in listeners) listener() })
    }

    private fun observedIdentity(): AuthIdentity? = if (signedIn) tracker.observe(uid, session) else tracker.observe(null, null)

    /** Each fence a production subscriber is actually given is recorded as it is given, with its owner and generation. */
    override fun observe(onFence: (AuthIdentityFence?) -> Unit) {
        synchronized(lock) {
            tracker.subscribe { fence ->
                E5dJourneyRecord.add("auth", if (fence == null) "fence none" else "fence ${fence.uid} gen=${fence.authGeneration}")
                onFence(fence)
            }
        }
        pump.run()
    }

    override fun currentIdentity(): AuthIdentity? {
        val identity = synchronized(lock) { observedIdentity() }
        pump.run()
        return identity
    }

    override fun invalidateCurrentIdentity(): Boolean {
        val invalidated = synchronized(lock) {
            val current = observedIdentity() ?: return@synchronized false
            tracker.invalidate(current)
        }
        pump.run()
        return invalidated
    }

    override fun invalidateCurrentSession(expected: AuthIdentity): Boolean {
        val retired = synchronized(lock) {
            observedIdentity()
            tracker.retire(expected)
        }
        pump.run()
        return retired
    }

    override suspend fun fetchToken(identity: AuthIdentity, forceRefresh: Boolean): String {
        val current = currentIdentity() ?: throw AuthUnavailableException("No authenticated user")
        if (current != identity) throw AuthIdentityChangedException()
        return tokenOf(current.uid)
    }

    /** A handle pinned to the UID observed under the lock: a later sign-in of another account never re-points it (Sol ②-B r1 §2). */
    override fun currentUser(): ObservedAuthUserHandle? = synchronized(lock) { if (signedIn) handleOf(uid) else null }

    override fun register(onChange: () -> Unit): AutoCloseable {
        val listener: () -> Unit = { onChange() }
        listeners += listener
        post(Runnable { if (listener in listeners) listener() })
        return AutoCloseable { listeners -= listener }
    }

    private fun handleOf(account: String) = object : ObservedAuthUserHandle {
        override val uid: String = account
        override fun readProfile(): ObservedAuthUser = ObservedAuthUser(account, email = null, displayName = DISPLAY_NAME, photoUrl = null, providerId = null)
    }

    internal companion object {
        const val UID = "u1"
        const val UID_B = "u2"
        const val DISPLAY_NAME = "E5d journey"
        const val TOKEN = "e5d-journey-token"
        const val TOKEN_B = "e5d-journey-token-b"

        fun tokenOf(uid: String) = if (uid == UID_B) TOKEN_B else TOKEN
    }
}
