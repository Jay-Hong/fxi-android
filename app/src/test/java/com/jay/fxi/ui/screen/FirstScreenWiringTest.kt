package com.jay.fxi.ui.screen

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * S10-53: pins where the first screen's wait is wired, which no JVM behavioural test can see. Source text, like
 * [IdentityRecoveryWiringTest]: it proves positions and the exact lines below, not execution.
 */
class FirstScreenWiringTest {
    private val root = File("src/main/java/com/jay/fxi/ui/screen/RootScreen.kt").also {
        assertTrue("source not found: ${it.absolutePath}", it.isFile)
    }.readText()
    private val armed = root.indexOf("private fun ArmedRootScreen(")

    private fun once(text: String): Int {
        val at = root.indexOf(text)
        assertTrue("missing: $text", at >= 0)
        assertEquals("more than one: $text", at, root.lastIndexOf(text))
        return at
    }

    /** While it waits, the free surface is not composed at all: nothing of it asks for anything. */
    @Test
    fun theFreeSurfaceIsComposedOnlyWhenTheWaitIsOver() {
        val guard = once("""
                if (user == null || firstPhase is FirstScreenPhase.Waiting) {
                    SplashScreen()
                } else {
""".trimStart('\n'))
        val free = once("FreeSnapshotRoute(\n")
        assertTrue("guard=$guard free=$free", armed in 0 until guard && guard < free)
    }

    /** The destination is decided without RevenueCat and told on as before; the wait only follows it. */
    @Test
    fun theDestinationAndItsNoticeComeBeforeTheWait() {
        val order = listOf(
            "val destination = rootDestinationFor(authState, accessForSession)",
            "if (destination != RootDestination.Splash) SideEffect(onNormalRootSelected)",
            "val firstPhase = firstScreenPhase(firstScreen, FirstScreenFacts("
        ).map(::once)
        assertEquals(order.sorted(), order)
        assertEquals("the local answer is read for the wait alone", 2, Regex("""\blocalPremium\b""").findAll(root).count())
        assertEquals("the wait decides one branch", 2, Regex("""\bfirstPhase\b""").findAll(root).count())
        once("            localPremiumPossible = localPremium,\n")
    }

    /** Below the D24 gate, and a deletion lock or recovery surface ends it. */
    @Test
    fun theGateIsReadOnlyInAnAdmittedBuildAndALockEndsIt() {
        val closed = once("if (!ReleaseAdmission.isOpen) {")
        val gate = once(".firstScreenGate() }")
        val lock = once("""
    if (deletion.destination != DeletionGate.Destination.Reading && !deletion.destination.permitsRoot()) {
        SideEffect {
            firstScreen.end()
            onLockedRootSelected()
        }
    }
""".trimStart('\n'))
        assertTrue("closed=$closed gate=$gate lock=$lock armed=$armed", closed < gate && gate < lock && lock < armed)
    }
}
