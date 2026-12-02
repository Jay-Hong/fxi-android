package com.jay.fxi.ui.free

import com.jay.fxi.data.auth.AuthIdentity
import com.jay.fxi.data.auth.AuthSessionGenerationTracker
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * S10-7 (Sol pre r1 Q1, Q3): the wiring the JVM gate tests cannot reach, read from the source text, and the tracker premise the
 * journey's owner-bound sign-out stands on, run on the real tracker.
 *
 * - The route keys its gate on the uid, closes it when the gate is replaced or the route leaves, collects the process's one
 *   fence feed only while open, hands the paywall through the gate, and binds sign-out and deletion to the opened owner.
 * - The journey fixture checks "the session the retire left" and applies the sign-out and its stored session inside one lock.
 *
 * Source text: comments are stripped and whitespace squashed; a rename shows up as a failure here, which is intended.
 */
class S107FreeSettingsWiringTest {
    private fun source(path: String): String {
        val file = File(path)
        assertTrue("소스를 찾지 못했다 — 경로가 바뀌면 조용히 통과하면 안 된다: ${file.absolutePath}", file.isFile)
        val noBlock = Regex("""/\*.*?\*/""", RegexOption.DOT_MATCHES_ALL).replace(file.readText(), " ")
        val noLine = noBlock.lines().joinToString("\n") { it.replace(Regex("""//.*$"""), "") }
        return noLine.replace(Regex("""\s+"""), " ")
    }

    private val route by lazy { source("src/main/java/com/jay/fxi/ui/free/FreeSnapshotRoute.kt") }
    private val identity by lazy { source("src/e5dJourney/java/com/jay/fxi/e5djourney/E5dJourneyIdentity.kt") }
    private val modules by lazy { source("src/e5dJourney/java/com/jay/fxi/e5djourney/E5dJourneyModules.kt") }
    private val viewModel by lazy { source("src/main/java/com/jay/fxi/ui/auth/AuthViewModel.kt") }

    private fun once(text: String, snippet: String, label: String) =
        assertEquals(label, 1, text.split(snippet).size - 1)

    @Test fun `the route keys the gate on the uid and closes it when the gate is replaced or the route leaves`() {
        once(route, "val gate = remember(uid) { FreeSettingsOwnerGate {", "gate keyed on the uid")
        once(route, "DisposableEffect(gate) { onDispose { gate.close() } }", "closed on replacement or leaving")
        once(route, "gate.onActive(isActive && ownUserInfo != null)", "inactive closes")
    }

    @Test fun `the route observes the fence feed only while open and never subscribes on its own`() {
        once(route, "LaunchedEffect(opened) { entry.value.fenceFeed().fences.collect { gate.onFence(opened, it) } }", "collect while open")
        assertFalse("no own subscription", Regex("""\.observe\s*\{|\.register\s*\(""").containsMatchIn(
            route.substringAfter("fun FreeSnapshotRoute(")))
        once(route, "if (connected.compareAndSet(false, true)) stream.observe { state.value = DeliveredFence(it) }",
            "one connection per process, store only")
    }

    @Test fun `the paywall goes through the gate and confirmations carry the opened owner`() {
        once(route, "onSubscribe = gate.closingBefore(onSubscribe)", "paywall through the gate")
        once(route, "{ if (gate.admit(opened, activeNow)) authViewModel.signOut(opened.owner) }", "owner-bound sign-out")
        once(route, "owner = opened.owner, stillValid = { gate.admit(opened, activeNow) }, onInvalid = { gate.close(opened) }",
            "owner-bound deletion")
        val body = route.substringAfter("fun FreeSnapshotRoute(")
        assertFalse("Root's sign-out callback is not called", Regex("""\bonSignOut\s*\(\s*\)""").containsMatchIn(body))
        assertFalse("no unbound sign-out", Regex("""\.signOut\s*\(\s*\)""").containsMatchIn(body))
    }

    @Test fun `the view model ends an owner-bound hand-off on the bound port, else on FirebaseAuth`() {
        once(viewModel, "if (sdk != null) sdk.signOut(owner) else auth.signOut()", "last step")
    }

    @Test fun `the journey signs out only the session the retire left, applying it and its stored session in one lock`() {
        // The whole locked block, its closing brace included (Sol impl review r1, fix 3): a store moved out of the lock fails.
        val body = identity.substringAfter("fun signOutRetired(expected: AuthIdentityFence): Boolean {")
            .substringBefore("fun isSignedIn()")
        once(body, "synchronized(lock) { if (!signedIn || uid != expected.uid) return false " +
            "if (observedIdentity() != AuthIdentity(expected.uid, expected.authGeneration + 1)) return false " +
            "signedIn = false observedIdentity() persist(null) }", "checked, then signed out, then stored — all inside one lock")
        once(modules, "if (!identity.signOutRetired(expected)) { throw kotlinx.coroutines.CancellationException(",
            "a refusal stops the hand-off")
    }

    @Test fun `on the real tracker, the session a retire left is the same uid at the next generation and nothing later`() {
        val marker = Any()
        val tracker = AuthSessionGenerationTracker("uid-a", marker)
        val a = checkNotNull(tracker.observe("uid-a", marker))
        assertTrue(tracker.retire(a))
        val left = AuthIdentity(a.uid, a.authGeneration + 1)
        assertEquals("the retire moved one generation, same session", left, tracker.observe("uid-a", marker))
        assertNotEquals("another account signed in after it", left, tracker.observe("uid-b", Any()))
        val again = AuthSessionGenerationTracker("uid-a", marker)
        val a1 = checkNotNull(again.observe("uid-a", marker))
        assertTrue(again.retire(a1))
        again.observe(null, null)
        assertNotEquals("signed out and in again as the same account", AuthIdentity(a1.uid, a1.authGeneration + 1),
            again.observe("uid-a", marker))
    }
}
