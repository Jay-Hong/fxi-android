package com.jay.fxi.ui.screen

import android.os.SystemClock
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.lifecycle.Lifecycle
import androidx.test.platform.app.InstrumentationRegistry
import com.jay.fxi.data.auth.AuthIdentityFence
import com.jay.fxi.data.entitlements.OwnedPremiumAccess
import com.jay.fxi.data.entitlements.PremiumAccessState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/**
 * S10-53: the wait ends on screen by itself. The rules are locked on the JVM in `FirstScreenGateTest`; this runs the one
 * part those tests cannot, Root's own composable waking at the deadline when nothing else changes, with the real clock.
 *
 * ⚠️ CI compiles this and does not run it. It has to be run on a device or emulator.
 */
class FirstScreenPhaseDeviceTest {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    private val gate = FirstScreenGate()
    private var access by mutableStateOf<PremiumAccessState>(PremiumAccessState.NoGrant)
    private var otherLocal by mutableStateOf(true)
    private var startedAt = 0L

    private fun facts(access: PremiumAccessState = PremiumAccessState.NoGrant, local: Boolean = true) = FirstScreenFacts(
        destination = RootDestination.FreeSnapshot,
        identity = AuthIdentityFence("a", 1L),
        access = access,
        owned = OwnedPremiumAccess("a", 1L, access),
        deletionRevision = 1L,
        localPremiumPossible = local,
        confirmedBefore = false
    )

    @Composable
    private fun Root(facts: FirstScreenFacts) {
        Text(if (firstScreenPhase(gate, facts) is FirstScreenPhase.Waiting) WAIT else FREE)
    }

    @Composable
    private fun OtherRoot() = Root(facts(local = otherLocal))

    private fun show() {
        startedAt = SystemClock.elapsedRealtime()
        rule.setContent { Root(facts(access)) }
        rule.onNodeWithText(WAIT).assertExists()
    }

    private fun shown(text: String) = rule.onAllNodesWithText(text).fetchSemanticsNodes().size
    private fun elapsed() = SystemClock.elapsedRealtime() - startedAt

    @Test
    fun theFreeSurfaceReplacesTheSplashAtTheDeadlineWithNothingElseChanging() {
        show()
        rule.waitUntil(10_000) { shown(FREE) == 1 }
        assertTrue("replaced after ${elapsed()} ms", elapsed() in FIRST_SCREEN_LIMIT_MILLIS..FIRST_SCREEN_LIMIT_MILLIS + 2_000)
        assertEquals(0, shown(WAIT))
    }

    @Test
    fun anAnswerReplacesItAtOnceAndItDoesNotComeBack() {
        show()
        rule.runOnIdle { access = PremiumAccessState.FreeConfirmed }
        rule.onNodeWithText(FREE).assertExists()
        rule.runOnIdle { access = PremiumAccessState.NoGrant }
        rule.onNodeWithText(FREE).assertExists()
        assertTrue("the answer came within the wait: ${elapsed()} ms", elapsed() < FIRST_SCREEN_LIMIT_MILLIS)
    }

    @Test
    fun aDeadlinePassedInTheBackgroundIsOverOnReturn() {
        show()
        rule.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
        SystemClock.sleep(FIRST_SCREEN_LIMIT_MILLIS + 500)
        rule.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        rule.waitUntil(1_500) { shown(FREE) == 1 }
        assertEquals(0, shown(WAIT))
    }

    /** A composition that drew the wait keeps its deadline for the process, so the next Activity has only what is left. */
    @Test
    fun theFirstDrawKeepsTheDeadline() {
        show()
        rule.waitForIdle()
        SystemClock.sleep(1_500)
        val kept = rule.runOnIdle { gate.next(facts()) } as FirstScreenPhase.Waiting
        val length = kept.deadline - startedAt
        assertTrue("$length ms", length in FIRST_SCREEN_LIMIT_MILLIS..FIRST_SCREEN_LIMIT_MILLIS + 1_000)
    }

    /** Two Roots of one process: what ends one ends the other, whose own inputs did not change. */
    @Test
    fun anotherRootsEndReachesThisOne() {
        startedAt = SystemClock.elapsedRealtime()
        val mine = facts()
        rule.setContent {
            Column {
                Root(mine)
                OtherRoot()
            }
        }
        assertEquals(2, shown(WAIT))
        rule.runOnIdle { otherLocal = false }
        rule.waitForIdle()
        assertEquals(2, shown(FREE))
        assertTrue("within the wait: ${elapsed()} ms", elapsed() < FIRST_SCREEN_LIMIT_MILLIS)
    }

    /** The same while this Activity is stopped: it does not come back to the splash. */
    @Test
    fun anEndReachedWhileStoppedIsOverOnReturn() {
        show()
        rule.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
        InstrumentationRegistry.getInstrumentation().runOnMainSync { gate.end() }
        rule.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        rule.waitUntil(1_000) { shown(FREE) == 1 }
        assertEquals(0, shown(WAIT))
        assertTrue("within the wait: ${elapsed()} ms", elapsed() < FIRST_SCREEN_LIMIT_MILLIS)
    }

    private companion object {
        const val WAIT = "first-screen-wait"
        const val FREE = "first-screen-free"
    }
}
