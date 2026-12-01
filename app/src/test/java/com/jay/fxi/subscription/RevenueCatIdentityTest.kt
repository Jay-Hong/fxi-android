package com.jay.fxi.subscription

import com.jay.fxi.admission.DeletionGate
import com.jay.fxi.data.auth.AuthIdentityFence
import com.jay.fxi.data.entitlements.DeletionSnapshot
import com.jay.fxi.data.entitlements.ObligationState
import java.io.File
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * S10-6 design record r1 §RC 1–6 and contract amendment r3 §D over a fake SDK port and the real deletion gate: one mutex
 * owner kept until the SDK reports, calls started only inside their gate permit, results applied only while their RC
 * binding and permit are both current, and the finalizer's absence proof.
 */
class RevenueCatIdentityTest {
    private class FakePort : RevenueCatPort {
        var key = true
        var configureCalls = 0
        var user = "\$RCAnonymousID:a"
        var anonymous = true
        var logOutSucceeds = true
        var logOutChangesUser = true
        val premium = mutableMapOf<String, Boolean>()
        val calls = mutableListOf<String>()
        /** While set, callbacks wait here until the test runs them. */
        var held: MutableList<() -> Unit>? = null

        private fun later(callback: () -> Unit) {
            held?.add(callback) ?: callback()
        }

        fun release() {
            val pending = checkNotNull(held)
            held = null
            pending.forEach { it() }
        }

        override fun enabled() = key
        override fun listen(onSignal: () -> Unit) = Unit
        override fun ensureConfigured(): Boolean { configureCalls++; return key }
        override fun appUserId() = user
        override fun isAnonymous() = anonymous
        override fun logIn(uid: String, done: (Boolean?) -> Unit) {
            calls += "logIn:$uid"
            later { user = uid; anonymous = false; done(premium[uid] ?: false) }
        }
        override fun logOut(done: (Boolean) -> Unit) {
            calls += "logOut"
            later {
                if (logOutChangesUser) { user = "\$RCAnonymousID:b"; anonymous = true }
                done(logOutSucceeds)
            }
        }
        override fun premium(done: (Boolean?) -> Unit) {
            calls += "premium:$user"
            val asked = user
            later { done(premium[asked]) }
        }
    }

    private val owner = AuthIdentityFence("A", 1)
    private val gate = DeletionGate().also { it.restored(DeletionSnapshot.Empty) }

    private fun caller(current: () -> Boolean = { true }) = RevenueCatCaller(checkNotNull(gate.capture()), owner, current)

    @Test fun aLoginKeepsTheMutexUntilTheSdkReportsEvenWhenItsCallerIsCancelled() = runBlocking {
        val port = FakePort()
        val identity = RevenueCatIdentity(port)
        port.held = mutableListOf()
        withTimeout(10_000) {
            coroutineScope {
                val login = launch { identity.logIn("A", caller()) }
                while ("logIn:A" !in port.calls) yield()
                login.cancel()
                // Before the login reports, RC's user is anonymous: an absence judged now would be wrong.
                val retire = async { identity.retireOwner("A") }
                repeat(50) { yield() }
                assertFalse("the finalizer waits for the started login", retire.isCompleted)
                port.release()
                assertEquals(ObligationState.DONE, retire.await())
            }
        }
        assertEquals(listOf("logIn:A", "logOut"), port.calls)
    }

    @Test fun aGeneralCallScheduledBeforeAHoldStartsNothingAfterIt() = runBlocking {
        val port = FakePort().apply { user = "A"; anonymous = false }
        val identity = RevenueCatIdentity(port)
        val scheduled = caller()
        checkNotNull(gate.hold(owner))
        assertNull(identity.logIn("A", scheduled))
        assertNull(identity.premiumOf("A", scheduled))
        assertFalse(identity.logOut(scheduled))
        assertNull(identity.submit("A", scheduled) { "started" })
        assertTrue("no SDK call starts outside its permit", port.calls.isEmpty())
    }

    @Test fun aResultStartedBeforeAHoldIsNotAppliedAfterIt() = runBlocking {
        val port = FakePort().apply { user = "A"; anonymous = false; premium["A"] = true }
        val identity = RevenueCatIdentity(port)
        val scheduled = caller()
        port.held = mutableListOf()
        var applied = false
        withTimeout(10_000) {
            coroutineScope {
                val query = async { identity.premiumOf("A", scheduled) }
                while ("premium:A" !in port.calls) yield()
                checkNotNull(gate.hold(owner))
                port.release()
                val result = checkNotNull(query.await())
                assertFalse(identity.apply(result.binding, scheduled) { applied = true })
            }
        }
        assertFalse("the late result is not published", applied)
    }

    @Test fun aRequeryRunsOnlyForRcsActualUserAndItsCallersSession() = runBlocking {
        val port = FakePort().apply { premium["A"] = true }
        val identity = RevenueCatIdentity(port)
        identity.logIn("A", caller())
        assertNull("Firebase moved to B while RC is still A: no result for B", identity.premiumOf("B", caller()))
        assertNull("a session that ended starts nothing", identity.premiumOf("A", caller { false }))
        assertEquals(true, identity.premiumOf("A", caller())?.premium)
        assertEquals(listOf("logIn:A", "premium:A"), port.calls)
    }

    @Test fun aBindingStopsBeingCurrentAtTheNextTransitionEvenForTheSameUser() = runBlocking {
        val port = FakePort().apply { premium["A"] = true }
        val identity = RevenueCatIdentity(port)
        val first = checkNotNull(identity.logIn("A", caller()))
        var applied = 0
        assertTrue(identity.apply(first.binding, caller()) { applied++ })
        assertTrue(identity.probeCurrent(first.binding, caller()))
        assertFalse(identity.probeCurrent(first.binding, caller { false }))
        port.user = "B"
        assertFalse(identity.probeCurrent(first.binding, caller()))
        port.user = "A"
        identity.logOut(caller())
        assertFalse(identity.apply(first.binding, caller()) { applied++ })
        identity.logIn("A", caller())
        assertFalse("a later login of the same uid is another transition", identity.apply(first.binding, caller()) { applied++ })
        assertFalse(identity.probeCurrent(first.binding, caller()))
        val fresh = checkNotNull(identity.premiumOf("A", caller()))
        assertTrue(identity.apply(fresh.binding, caller()) { applied++ })
        assertTrue(identity.probeCurrent(fresh.binding, caller()))
        assertEquals(2, applied)
    }

    @Test fun aTransactionIsSubmittedOnceForRcsActualUserAndAppliedOnlyWhileItsBindingHolds() = runBlocking {
        val port = FakePort().apply { user = "B"; anonymous = false }
        val identity = RevenueCatIdentity(port)
        var starts = 0
        assertNull("RC is B: nothing is submitted for A", identity.submit("A", caller()) { starts++ })
        port.user = "A"
        val binding = checkNotNull(identity.submit("A", caller()) { starts++; it })
        assertEquals(1, starts)
        assertTrue(identity.apply(binding, caller()) {})
        identity.logOut(caller())
        assertFalse("after a transition the result is not this session's", identity.apply(binding, caller()) {})
    }

    @Test fun theFinalizersRcObligationIsJudgedOnTheActualUserAfterTheLogout() = runBlocking {
        val noKey = FakePort().apply { key = false }
        assertEquals("no key: RC never had an identity", ObligationState.ABSENT, RevenueCatIdentity(noKey).retireOwner("A"))
        assertTrue("configuration is attempted while locked", noKey.configureCalls > 0)

        val other = FakePort().apply { user = "B"; anonymous = false }
        assertEquals(ObligationState.ABSENT, RevenueCatIdentity(other).retireOwner("A"))
        assertTrue("B is not logged out", other.calls.isEmpty())

        val reportedFailureButGone = FakePort().apply { user = "A"; anonymous = false; logOutSucceeds = false }
        assertEquals(ObligationState.DONE, RevenueCatIdentity(reportedFailureButGone).retireOwner("A"))

        val reportedSuccessButStill = FakePort().apply { user = "A"; anonymous = false; logOutChangesUser = false }
        assertEquals(ObligationState.FAILED, RevenueCatIdentity(reportedSuccessButStill).retireOwner("A"))

        val owner = FakePort().apply { user = "A"; anonymous = false }
        assertEquals(ObligationState.DONE, RevenueCatIdentity(owner).retireOwner("A"))
        assertEquals(listOf("logOut"), owner.calls)
    }

    @Test fun theOldPathsLogoutTouchesOnlyItsOwner() = runBlocking {
        val other = FakePort().apply { user = "B"; anonymous = false }
        assertTrue(RevenueCatIdentity(other).logOutIfOwner("A", caller()))
        assertTrue("B stays logged in", other.calls.isEmpty())
        val owner = FakePort().apply { user = "A"; anonymous = false }
        assertTrue(RevenueCatIdentity(owner).logOutIfOwner("A", caller()))
        assertEquals(listOf("logOut"), owner.calls)
    }

    @Test fun anAnonymousLogoutIsNotATransition() = runBlocking {
        val port = FakePort()
        val identity = RevenueCatIdentity(port)
        assertTrue(identity.logOut(caller()))
        assertTrue(port.calls.isEmpty())
    }

    @Test fun everyRevenueCatIdentityCallAndTheConfigurationLiveInTheIdentityOwner() {
        val root = File("src/main/java")
        assertTrue(root.absolutePath, root.isDirectory)
        val owner = File(root, "com/jay/fxi/subscription/RevenueCatIdentity.kt").canonicalFile
        val forbidden = Regex("""Purchases\s*\.\s*(?:sharedInstance\s*\.\s*(?:logIn|logOut|getCustomerInfo)\s*\(|configure\s*\()""")
        val offenders = root.walkTopDown().filter { it.isFile && it.extension == "kt" && it.canonicalFile != owner }
            .filter { forbidden.containsMatchIn(it.readText()) }.map { it.name }.toList()
        assertEquals("RC logIn, logOut, customer-info queries and configuration only in the identity owner",
            emptyList<String>(), offenders)
        val manager = File(root, "com/jay/fxi/subscription/SubscriptionManager.kt").readText()
        assertTrue("the SDK listener is a re-query signal only", manager.contains("identity.listen { requery() }") &&
            owner.readText().contains("Purchases.sharedInstance.updatedCustomerInfoListener = UpdatedCustomerInfoListener { onSignal() }"))
        assertEquals("the listener is installed only by the identity owner", 1,
            root.walkTopDown().filter { it.isFile && it.extension == "kt" }
                .count { it.readText().contains("updatedCustomerInfoListener =") })
        val paywall = File(root, "com/jay/fxi/ui/subscription/PaywallScreen.kt").readText()
        assertEquals("purchase and restore each start through the Paywall's submitted SDK callback", 2,
            Regex("""transactions\.submit \{ completed ->\s*Purchases\.sharedInstance\.(?:purchase|restorePurchases)\(""")
                .findAll(paywall).count())
        assertTrue("the Paywall's SDK callback starts and applies under a transaction binding",
            Regex("""submitTransaction\(request\) \{ binding ->\s*start \{ premium, message ->\s*subscriptionManager\.applyTransaction\(binding,""")
                .containsMatchIn(paywall))
        assertTrue("the positive control: the owner itself holds the calls", forbidden.containsMatchIn(owner.readText()))
    }
}
