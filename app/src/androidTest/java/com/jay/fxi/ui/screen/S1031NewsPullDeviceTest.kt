package com.jay.fxi.ui.screen

import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.lerp
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.jay.fxi.domain.model.NewsItem
import kotlinx.coroutines.CompletableDeferred
import kotlinx.datetime.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * S10-31: the news list's pull arrow. The M3 box hides its indicator only when `isRefreshing` changes; a pull that started no
 * request (the cooldown, a refusing caller) or one answered within a frame never showed a change, and the arrow stayed where the
 * pull left it. Each case counts the pull callbacks and the requests they made, and ends with the indicator back at 0.
 */
@RunWith(AndroidJUnit4::class)
class S1031NewsPullDeviceTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private var pulls = 0
    private var requests = 0
    private var allow = true
    private var gate: CompletableDeferred<Unit>? = null
    private var reader: (() -> Float)? = null
    private var animatingReader: (() -> Boolean)? = null
    private var vmRefreshing by mutableStateOf(false)

    private val items = (1..12).map {
        NewsItem("n$it", "환율 기사 $it", "https://news.example/$it", "합성 뉴스", "external_link",
            Instant.parse("2026-12-14T00:00:00Z"))
    }

    private fun show() {
        compose.setContent {
            NewsTabContent(
                newsItems = items, isLoading = false, error = null, refreshTrigger = 0, isPremium = true,
                isTabVisible = true, isDetailOpen = false, onRetry = {}, onDetailOpen = {}, admitKbArticle = { true },
                isRefreshing = vmRefreshing,
                onRefresh = {
                    pulls++
                    if (allow) {
                        requests++
                        gate?.await()
                    }
                },
                pullProbe = { distance, animating -> reader = distance; animatingReader = animating }
            )
        }
        compose.waitForIdle()
        assertEquals("premise: the indicator starts hidden", 0f, distance(), 0f)
    }

    private fun distance(): Float {
        val read = checkNotNull(reader) { "premise: the probe is wired" }
        return compose.runOnIdle { read() }
    }

    private fun animating(): Boolean {
        val read = checkNotNull(animatingReader) { "premise: the probe is wired" }
        return compose.runOnIdle { read() }
    }

    private fun pull(durationMillis: Long = 600) {
        compose.onRoot().performTouchInput { swipeDown(startY = top + 40f, endY = bottom - 40f, durationMillis = durationMillis) }
    }

    private fun awaitHidden() {
        compose.waitUntil(5_000) { distance() == 0f }
        compose.waitForIdle()
        assertEquals("the arrow went back", 0f, distance(), 0f)
    }

    @Test fun aPullThatReturnsAtOnceHidesTheArrow() {
        show()
        pull()
        awaitHidden()
        assertEquals(listOf(1, 1), listOf(pulls, requests))
    }

    @Test fun aRefusedPullStartsNoRequestAndHidesTheArrow() {
        allow = false   // the cooldown, or a caller that refuses
        show()
        pull()
        awaitHidden()
        assertEquals(listOf(1, 0), listOf(pulls, requests))
    }

    @Test fun aSlowPullKeepsTheArrowUntilItEnds_andAPullMeanwhileAddsNothing() {
        val slow = CompletableDeferred<Unit>().also { gate = it }
        show()
        pull()
        compose.waitForIdle()
        assertTrue("the arrow shows while the request runs", distance() > 0f)
        pull()   // while refreshing: M3 takes no new pull, and the token admits one at a time
        compose.waitForIdle()
        assertEquals(listOf(1, 1), listOf(pulls, requests))
        assertTrue(distance() > 0f)
        slow.complete(Unit)
        awaitHidden()
        assertEquals(listOf(1, 1), listOf(pulls, requests))
    }

    @Test fun theViewModelsOwnRefreshingKeepsTheArrowAfterThePullReturns() {
        show()
        vmRefreshing = true   // a pull that joined a request in flight elsewhere
        compose.waitForIdle()
        assertTrue(distance() > 0f)
        vmRefreshing = false
        awaitHidden()
    }

    /**
     * The [pull] path (`swipeDown` from `top + 40` to `bottom - 40`, one move per event period) split before the release, so that
     * [atRelease] reads the arrow at the release's own time. The injector moves the test clock by the time between events even
     * with `autoAdvance = false`, and `up()` adds none.
     */
    private fun pullReadingAtRelease(durationMillis: Long, atRelease: () -> Unit) {
        compose.onRoot().performTouchInput {
            val start = Offset(centerX, top + 40f)
            val end = Offset(centerX, bottom - 40f)
            val steps = maxOf(1L, durationMillis / eventPeriodMillis)
            down(start)
            for (i in 1..steps) moveTo(lerp(start, end, i / steps.toFloat()), delayMillis = durationMillis / steps)
        }
        atRelease()
        compose.onRoot().performTouchInput { up() }
    }

    @Test fun aPullDuringTheHideAnimationAddsNothing_andTheSamePullAfterItRunsOnce() {
        val slow = CompletableDeferred<Unit>().also { gate = it }
        show()
        pull()
        compose.waitForIdle()
        assertTrue(distance() > 0f)
        // Hold the clock: end the request, let one frame hand the box `isRefreshing = false`, and pull while the arrow is still
        // on its way up. M3 takes no scroll while it animates, so the release finds the arrow under its threshold. A distance
        // between 0 and 1 alone does not show that: once the hide ends, M3 takes the rest of the pull and snaps the arrow to it.
        // Only the hide's own animation runs here (no request, `isRefreshing` stays false), so the box still animating at the
        // release means it took none of the pull.
        compose.mainClock.autoAdvance = false
        try {
            slow.complete(Unit)
            compose.waitForIdle()
            var frames = 0
            while (distance() >= 1f && frames < 10) { compose.mainClock.advanceTimeByFrame(); frames++ }
            compose.mainClock.advanceTimeByFrame()
            val midHide = distance()
            assertTrue("premise: the arrow is mid-hide before the pull ($midHide)", midHide > 0f && midHide < 1f)
            assertTrue("premise: the hide animation runs before the pull", animating())
            pullReadingAtRelease(80) {
                val atRelease = distance()
                assertTrue("premise: the arrow is still mid-hide at the release ($atRelease)", atRelease > 0f && atRelease < 1f)
                assertTrue("premise: the hide animation still runs at the release, so M3 took none of the pull", animating())
            }
        } finally {
            compose.mainClock.autoAdvance = true
        }
        awaitHidden()
        assertEquals("a pull inside the hide adds no callback", listOf(1, 1), listOf(pulls, requests))
        // The control: the same 80 ms pull under the same held clock, once the arrow is hidden, crosses the threshold and runs once.
        gate = null
        compose.mainClock.autoAdvance = false
        try {
            pullReadingAtRelease(80) {
                val atRelease = distance()
                assertTrue("the same pull crosses the threshold once hidden ($atRelease)", atRelease >= 1f)
                assertTrue("once hidden, nothing animates while the pull is taken", !animating())
            }
        } finally {
            compose.mainClock.autoAdvance = true
        }
        awaitHidden()
        assertEquals("once hidden, the same pull runs once", listOf(2, 2), listOf(pulls, requests))
    }
}
