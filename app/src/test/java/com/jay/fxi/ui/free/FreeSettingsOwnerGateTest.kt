package com.jay.fxi.ui.free

import com.jay.fxi.data.auth.AuthIdentityFence
import com.jay.fxi.domain.model.AuthProvider
import com.jay.fxi.domain.model.UserInfo
import com.jay.fxi.ui.auth.ownerBoundSignOutOwner
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * S10-7 (design record `s10_7_design.agreed.record.r1.md` §3, §5 JVM): the free settings' owner boundary. Opening needs an
 * active route, a profile for the route's uid and a current fence of that uid. A confirmation takes effect only for the open
 * session, while the route is active and its owner is still the current fence; anything else closes the session with no
 * effect. Sign-out then runs for the opened owner only, never for whoever replaced it.
 */
class FreeSettingsOwnerGateTest {
    private val a1 = AuthIdentityFence("uid-a", 1)
    private val a2 = AuthIdentityFence("uid-a", 2)
    private val b1 = AuthIdentityFence("uid-b", 1)
    private val profileA = UserInfo("uid-a", null, null, null, AuthProvider.GOOGLE)
    private val profileB = UserInfo("uid-b", null, null, null, AuthProvider.GOOGLE)

    private var current: AuthIdentityFence? = a1
    private val gate = FreeSettingsOwnerGate { current }

    private fun openA(): FreeSettingsSession {
        assertTrue("premise: opens for A", gate.open(isActive = true, routeUid = "uid-a", userInfo = profileA))
        return checkNotNull(gate.session)
    }

    @Test fun `opens for the current owner of the route's uid and binds that fence`() {
        val opened = openA()
        assertEquals(a1, opened.owner)
    }

    @Test fun `does not open while inactive, for another uid's profile, without a profile, or without a matching fence`() {
        assertFalse(gate.open(isActive = false, routeUid = "uid-a", userInfo = profileA))
        assertFalse(gate.open(isActive = true, routeUid = "uid-a", userInfo = profileB))
        assertFalse(gate.open(isActive = true, routeUid = "uid-a", userInfo = null))
        current = b1
        assertFalse(gate.open(isActive = true, routeUid = "uid-a", userInfo = profileA))
        current = null
        assertFalse(gate.open(isActive = true, routeUid = "uid-a", userInfo = profileA))
        assertNull(gate.session)
    }

    @Test fun `a second open while one is open opens nothing new`() {
        val opened = openA()
        assertFalse(gate.open(isActive = true, routeUid = "uid-a", userInfo = profileA))
        assertSame(opened, gate.session)
    }

    @Test fun `a confirmation is admitted for the open session of the current owner while active`() {
        val opened = openA()
        assertTrue(gate.admit(opened, isActive = true))
        assertSame("admitting keeps it open", opened, gate.session)
    }

    @Test fun `a kept confirmation from an earlier uid, the same uid's next generation, a sign-out or the paywall has no effect and closes`() {
        for ((label, change) in listOf<Pair<String, () -> Unit>>(
            "another uid" to { current = b1 },
            "same uid, new generation" to { current = a2 },
            "signed out" to { current = null }
        )) {
            current = a1
            val opened = openA()
            change()
            assertFalse(label, gate.admit(opened, isActive = true))
            assertNull("$label closes", gate.session)
        }
        current = a1
        val opened = openA()
        assertFalse("paywall (inactive)", gate.admit(opened, isActive = false))
        assertNull(gate.session)
    }

    @Test fun `a confirmation from a closed or replaced session has no effect and leaves the open one alone`() {
        val first = openA()
        gate.close(first)
        assertFalse(gate.admit(first, isActive = true))
        val second = openA()
        assertFalse("the earlier session's confirmation", gate.admit(first, isActive = true))
        assertSame(second, gate.session)
    }

    @Test fun `a delivered fence closes the session unless it is the owner, and the feed's initial nothing is not a sign-out`() {
        val opened = openA()
        gate.onFence(opened, null)
        assertSame("nothing delivered yet: stays open", opened, gate.session)
        gate.onFence(opened, DeliveredFence(a1))
        assertSame("the owner's own fence: stays open", opened, gate.session)
        gate.onFence(opened, DeliveredFence(a2))
        assertNull("same uid, next generation: closed", gate.session)
        for (fence in listOf(b1, null)) {
            current = a1
            val again = openA()
            gate.onFence(again, DeliveredFence(fence))
            assertNull("delivered $fence: closed", gate.session)
        }
    }

    @Test fun `a same-uid generation change leaves kept sign-out and deletion confirmations without effect`() {
        val opened = openA()
        current = a2
        gate.onFence(opened, DeliveredFence(a2))
        assertFalse("kept sign-out", gate.admit(opened, isActive = true))
        assertNull(ownerBoundSignOutOwner(opened.owner, current))
        assertFalse("kept deletion's second confirmation", gate.admit(opened, isActive = true))
    }

    @Test fun `once the route has gone, kept confirmations from it have no effect even under the same fence`() {
        val opened = openA()
        gate.close() // the route's DisposableEffect(gate) on leaving or on another uid
        assertEquals("the fence did not change", a1, current)
        assertFalse(gate.admit(opened, isActive = true))
        assertNull(gate.session)
    }

    @Test fun `the paywall hand-off closes the settings before it runs`() {
        val opened = openA()
        var sessionWhenDelegated: FreeSettingsSession? = opened
        var delegated = 0
        gate.closingBefore { sessionWhenDelegated = gate.session; delegated++ }()
        assertEquals(1, delegated)
        assertNull("closed before the paywall", sessionWhenDelegated)
        assertFalse(gate.admit(opened, isActive = true))
    }

    @Test fun `going inactive closes the settings and becoming active again opens nothing`() {
        val opened = openA()
        gate.onActive(true)
        assertSame(opened, gate.session)
        gate.onActive(false)
        assertNull(gate.session)
        gate.onActive(true)
        assertNull("no reopening on return", gate.session)
        assertFalse(gate.admit(opened, isActive = true))
    }

    @Test fun `closing a session that is no longer open leaves the open one alone`() {
        val first = openA()
        gate.close(first)
        val second = openA()
        gate.close(first)
        assertSame(second, gate.session)
        gate.onFence(first, DeliveredFence(b1))
        assertSame(second, gate.session)
    }

    @Test fun `sign-out runs for the opened owner, and for no one once another owner replaced it after the UI check`() {
        val opened = openA()
        assertTrue("UI check passes for A", gate.admit(opened, isActive = true))
        assertEquals(a1, ownerBoundSignOutOwner(opened.owner, current))
        // Another thread replaces A right after the UI check: the view model's own check finds no owner to sign out. The
        // hand-off it would otherwise start is itself bound to A (AuthViewModelSignOutTest.staleIntent_neverSignsOutTheReplacementSession).
        for (replacement in listOf(b1, a2, null)) {
            current = replacement
            assertNull("replaced by $replacement", ownerBoundSignOutOwner(opened.owner, current))
        }
    }

    @Test fun `the opened owner, not the current one, is what sign-out is given`() {
        current = b1
        assertNotNull(ownerBoundSignOutOwner(b1, current))
        assertNull("never falls back to the current owner", ownerBoundSignOutOwner(a1, current))
    }

    @Test fun `the fence feed connects to the stream once, starts with nothing and keeps the last delivery`() {
        var subscriptions = 0
        var listener: ((AuthIdentityFence?) -> Unit)? = null
        val feed = FreeSettingsFenceFeed(com.jay.fxi.data.auth.AuthFenceStream { subscriptions++; listener = it })
        assertEquals("not connected before first use", 0, subscriptions)
        assertNull(feed.fences.value)
        feed.fences
        feed.fences
        assertEquals("one connection per process", 1, subscriptions)
        checkNotNull(listener)(a1)
        assertEquals(a1, feed.fences.value?.fence)
        checkNotNull(listener)(null)
        val signedOut = feed.fences.value
        assertNotNull("a delivered sign-out is a value", signedOut)
        assertNull(signedOut?.fence)
    }
}
