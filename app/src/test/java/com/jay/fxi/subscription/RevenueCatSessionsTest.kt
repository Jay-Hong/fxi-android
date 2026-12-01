package com.jay.fxi.subscription

import com.jay.fxi.admission.DeletionGate
import com.jay.fxi.data.auth.AuthIdentityFence
import com.jay.fxi.data.entitlements.DeletionSnapshot
import com.jay.fxi.ui.auth.EmptyRevisionWatch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * S10-6 ②-A r2: the subscription session's binding to the auth fence it began with, one login per session and permit
 * revision, a sign-out's logout refused once a sign-in follows, and the auth screen's re-run on any new Empty revision.
 */
class RevenueCatSessionsTest {
    private val a = AuthIdentityFence("A", 1)
    private val b = AuthIdentityFence("B", 2)
    private var live: AuthIdentityFence? = a
    private val sessions = RevenueCatSessions(currentFence = { live })
    private val gate = DeletionGate().also { it.restored(DeletionSnapshot.Empty) }

    /** RC's port that records every start; nothing should start for a caller that is no longer current. */
    private class Port : RevenueCatPort {
        var user = "A"
        val calls = mutableListOf<String>()
        override fun enabled() = true
        override fun listen(onSignal: () -> Unit) = Unit
        override fun ensureConfigured() = true
        override fun appUserId() = user
        override fun isAnonymous() = false
        override fun logIn(uid: String, done: (Boolean?) -> Unit) { calls += "logIn:$uid"; user = uid; done(true) }
        override fun logOut(done: (Boolean) -> Unit) { calls += "logOut"; user = "\$RCAnonymousID:x"; done(true) }
        override fun premium(done: (Boolean?) -> Unit) { calls += "premium:$user"; done(true) }
    }

    @Test fun aFirebaseSwitchBeforeTheManagerUpdatesStartsAndAppliesNothing() = runBlocking {
        val port = Port()
        val identity = RevenueCatIdentity(port)
        sessions.begin("A")
        val login = checkNotNull(sessions.loginCaller("A", gate.capture()))
        val (uid, requery) = checkNotNull(sessions.capture())
        assertEquals("A", uid)
        val started = checkNotNull(identity.premiumOf("A", requery))
        // Firebase is B now; the subscription session has not heard of it yet.
        live = b
        assertNull("no login starts for the old session", identity.logIn("A", login))
        assertNull("no re-query starts", identity.premiumOf("A", requery))
        var applied = false
        assertFalse(identity.apply(started.binding, requery) { applied = true })
        assertFalse("a result started before the switch is not applied", applied)
        assertEquals(listOf("premium:A"), port.calls)
    }

    @Test fun aFenceOfAnotherUidBindsNothing() {
        live = b
        sessions.begin("A")
        assertNull(sessions.loginCaller("A", gate.capture()))
        assertNull(sessions.capture())
    }

    @Test fun oneLoginPerSessionAndPermitRevision() {
        sessions.begin("A")
        val first = checkNotNull(gate.capture())
        assertNotNull(sessions.loginCaller("A", first))
        assertNull("the registration's notice and a reopen at the same revision join", sessions.loginCaller("A", first))
        val later = DeletionGate.Permit(gate, first.revision + 1)
        assertNotNull("a new Empty revision schedules the login again", sessions.loginCaller("A", later))
        sessions.signOut()
        sessions.begin("A")
        assertNotNull("a new session schedules its own login", sessions.loginCaller("A", later))
    }

    @Test fun aSignedOutLogoutIsRefusedOnceASignInFollows() {
        sessions.begin("A")
        sessions.signOut()
        live = null
        val logout = checkNotNull(sessions.signedOutCaller())
        assertEquals(true, logout.admit { true })
        live = b
        assertNull("Firebase signed in again before the manager heard", logout.admit { true })
        live = null
        sessions.begin("B")
        assertNull("another session began", logout.admit { true })
        assertNull("no logout while signed in", sessions.signedOutCaller())
    }

    @Test fun anyNewEmptyRevisionReRunsTheObservationOnceEvenWithoutTheHeldStateBetween() {
        val watch = EmptyRevisionWatch(1)
        assertFalse("the registration's own revision", watch.reopened(DeletionGate.Destination.Empty, 1))
        assertFalse(watch.reopened(DeletionGate.Destination.Held, 2))
        assertTrue("Empty r3 after an undelivered Held", EmptyRevisionWatch(1).reopened(DeletionGate.Destination.Empty, 3))
        assertTrue(watch.reopened(DeletionGate.Destination.Empty, 3))
        assertFalse("once per revision", watch.reopened(DeletionGate.Destination.Empty, 3))
        assertTrue("no Empty before the registration", EmptyRevisionWatch(null).reopened(DeletionGate.Destination.Empty, 1))
    }
}
