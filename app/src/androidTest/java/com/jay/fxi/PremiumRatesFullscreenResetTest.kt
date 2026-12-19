package com.jay.fxi

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.material3.Text
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import com.jay.fxi.data.auth.AuthIdentityFence
import com.jay.fxi.data.remote.OwnedTopicFocus
import com.jay.fxi.data.remote.TopicConnectionDisplay
import com.jay.fxi.data.remote.TopicDisplayOwner
import com.jay.fxi.data.remote.TopicDisplayState
import com.jay.fxi.domain.model.FreeTab
import com.jay.fxi.domain.model.RateRowList
import com.jay.fxi.domain.model.TopicDollarIndex
import com.jay.fxi.domain.model.TopicQuote
import com.jay.fxi.domain.model.TopicRates
import com.jay.fxi.ui.premium.PremiumTopicPresenter
import com.jay.fxi.ui.premium.PremiumTopicScreenState
import com.jay.fxi.ui.premium.view.PremiumTopicScreen
import com.jay.fxi.ui.premium.view.PremiumTopicTags
import com.jay.fxi.ui.rates.view.RATE_ROW_SHEET_MORE_TAG
import com.jay.fxi.ui.rates.view.RATE_ROW_SHEET_TAG
import kotlinx.datetime.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/**
 * S10-30 on the premium screen, run on a device.
 *
 * The row sheet's 기본값으로 초기화 answers through the screen's reset callback with the owner and tab it was opened for, from the
 * page and from the rate fullscreen alike, and a screen given no reset callback shows no menu. The rate fullscreen keeps the first
 * list's header at the top and centres the rest under it at the page's own row spacing (iOS `fullscreenRatesView`); a list too
 * tall to fit scrolls under that header, which stays in place. `PremiumTopicScreenTest` is not edited (R4-c C3c-2).
 */
class PremiumRatesFullscreenResetTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    private val t = Instant.parse("2026-10-01T01:00:00Z")
    private val a1 = AuthIdentityFence("A", 1L)
    private val o1 = TopicDisplayOwner(a1, 1L)
    private fun q(source: String, asset: String, rate: Double) = TopicQuote(source, asset, rate, t)
    private fun rates() = TopicRates(dollarIndex = TopicDollarIndex(98.5, t, "investing")).merge(listOf(
        q("kb", "usd-krw", 1390.0), q("hana", "usd-krw", 1391.0), q("upbit", "usdt-krw", 1400.0), q("bithumb", "usdt-krw", 1399.0)))
    private fun screen(tab: FreeTab) = PremiumTopicScreenState(
        PremiumTopicPresenter.present(TopicDisplayState(o1, rates(), false, TopicConnectionDisplay.OPEN), OwnedTopicFocus(a1, tab), a1),
        null, null)

    /** [tab]'s state with its first section's first row repeated as 24 rows, so the fullscreen cannot fit them. */
    private fun tall(tab: FreeTab): PremiumTopicScreenState {
        val base = screen(tab)
        val section = base.ui.rateSections.first { it.rows.isNotEmpty() }
        val rows = (0 until 24).map { section.rows.first().copy(id = "tall_$it") }
        return base.copy(ui = base.ui.copy(rateSections = listOf(section.copy(rows = rows))))
    }

    private var state by mutableStateOf(PremiumTopicScreenState.NONE)
    private val applied = mutableListOf<List<Any>>()
    private val resets = mutableListOf<List<Any>>()
    private var navBottom = 0

    private fun show(initial: PremiumTopicScreenState, withReset: Boolean = true) {
        state = initial
        rule.setContent {
            val bottom = WindowInsets.navigationBars.getBottom(LocalDensity.current)
            SideEffect { navBottom = bottom }
            PremiumTopicScreen(
                state = state,
                onUserTabSelected = { _, _ -> },
                onRetryConnection = {},
                onRetryTopics = { _, _ -> },
                onApplyRows = { o, tab, list, seeded, order, hidden -> applied += listOf(o, tab, list, seeded, order, hidden) },
                onOpenSettings = {},
                newsContent = { Text("뉴스") },
                onResetRows = if (!withReset) null else { o, tab, list, defaults, order, hidden ->
                    resets += listOf(o, tab, list, defaults, order, hidden)
                }
            )
        }
        rule.waitForIdle()
    }

    private fun px(dp: Float) = dp * rule.density.density
    private val inLayer = hasAnyAncestor(hasTestTag(PremiumTopicTags.FULLSCREEN_LAYER))
    private fun bounds(matcher: SemanticsMatcher): Rect = rule.onNode(matcher, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
    private fun viewport(): Rect =
        bounds(SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange) and inLayer)
    private fun scrolled(): Float = rule.onNode(SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange) and inLayer,
        useUnmergedTree = true).fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange].value()

    private fun resetAndDone() {
        rule.onNodeWithTag(RATE_ROW_SHEET_MORE_TAG).performClick()
        rule.onNodeWithText("기본값으로 초기화").performClick()
        rule.onNodeWithText("완료").performClick()
        rule.waitForIdle()
    }

    @Test fun r530_01_aResetFromThePageOrTheFullscreenAnswersWithItsOwnerAndTab() {
        show(screen(FreeTab.USD))
        val defaults = state.ui.rowEditors.single { it.list == RateRowList.FX_BANKS }.defaults.map { it.code }
        assertTrue("premise: the defaults are the arrived banks $defaults", defaults.containsAll(listOf("kb", "hana")))

        rule.onNodeWithTag(PremiumTopicTags.customize(RateRowList.FX_BANKS)).performClick(); rule.waitForIdle()
        resetAndDone()
        val expected = listOf(o1, FreeTab.USD, RateRowList.FX_BANKS, defaults, defaults, emptySet<String>())
        assertEquals("R5-30-01 the page sheet's reset", listOf(expected), resets)

        rule.onNodeWithTag(PremiumTopicTags.FULLSCREEN).performClick(); rule.waitForIdle()
        rule.onNode(hasTestTag(PremiumTopicTags.customize(RateRowList.FX_BANKS)) and inLayer).performClick(); rule.waitForIdle()
        resetAndDone()
        assertEquals("R5-30-01 the fullscreen sheet's reset", listOf(expected, expected), resets)
        assertTrue("R5-30-01 no ordinary answer", applied.isEmpty())
    }

    @Test fun r530_02_aScreenWithoutAResetCallbackShowsNoMenu() {
        show(screen(FreeTab.USD), withReset = false)
        rule.onNodeWithTag(PremiumTopicTags.customize(RateRowList.FX_BANKS)).performClick(); rule.waitForIdle()
        rule.onNodeWithTag(RATE_ROW_SHEET_TAG).assertExists()
        rule.onNodeWithTag(RATE_ROW_SHEET_MORE_TAG).assertDoesNotExist()
    }

    @Test fun r530_03_theFullscreenCentresTheRowsUnderItsHeaderAtThePagesSpacing() = assertCentred(FreeTab.USD)

    @Test fun r530_03b_theTetherFullscreenIsCentredTheSameWay() = assertCentred(FreeTab.TETHER)

    /** The first two rows the page draws for [tab]: the same two sit the page's distance apart in the fullscreen, centred. */
    private fun assertCentred(tab: FreeTab) {
        show(screen(tab))
        val isRow = SemanticsMatcher("a rate row") { it.config.getOrNull(SemanticsProperties.TestTag)?.startsWith(PremiumTopicTags.row("")) == true }
        fun rows(region: SemanticsMatcher) = rule.onAllNodes(isRow and region, useUnmergedTree = true).fetchSemanticsNodes()
            .map { it.config[SemanticsProperties.TestTag] to it.boundsInRoot }.sortedBy { it.second.top }
        val page = rows(hasAnyAncestor(hasTestTag(PremiumTopicTags.RATES)))
        assertTrue("premise: $tab draws two rows $page", page.size >= 2)
        val pageGap = page[1].second.top - page[0].second.bottom

        rule.onNodeWithTag(PremiumTopicTags.FULLSCREEN).performClick(); rule.waitForIdle()
        val shown = rows(inLayer).toMap()
        val first = shown.getValue(page[0].first)
        val second = shown.getValue(page[1].first)
        // The list ends with its last row: no dollar index line follows it (12-19 user decision, as on iOS).
        val lastBottom = shown.values.maxOf { it.bottom }
        val list = viewport()
        val close = bounds(hasTestTag(PremiumTopicTags.FULLSCREEN_CLOSE) and inLayer)

        assertEquals("R5-30-03 $tab the page's row spacing", pageGap, second.top - first.bottom, 1f)
        assertTrue("R5-30-03 $tab the header stays above the list: $close / $list", close.bottom <= list.top + 0.5f)
        val above = first.top - list.top
        val below = list.bottom - navBottom - lastBottom
        assertEquals("R5-30-03 $tab centred under the header (above=$above below=$below)", above, below, 1f)
        assertTrue("R5-30-03 $tab not drawn from the top: $above", above > px(8f) + 1f)
    }

    @Test fun r530_04_aTallFullscreenScrollsUnderItsHeaderWhichStays() {
        show(tall(FreeTab.USD))
        rule.onNodeWithTag(PremiumTopicTags.FULLSCREEN).performClick(); rule.waitForIdle()
        val list = viewport()
        val closeBefore = bounds(hasTestTag(PremiumTopicTags.FULLSCREEN_CLOSE) and inLayer)
        val first = bounds(hasTestTag(PremiumTopicTags.row("tall_0")) and inLayer)
        assertEquals("R5-30-04 a list that cannot fit starts at the top", list.top + px(8f), first.top, 1f)

        rule.onNode(SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange) and inLayer, useUnmergedTree = true)
            .performTouchInput { swipeUp() }
        rule.waitForIdle()
        assertTrue("R5-30-04 the list scrolled", scrolled() > 0f)
        val closeAfter = bounds(hasTestTag(PremiumTopicTags.FULLSCREEN_CLOSE) and inLayer)
        assertEquals("R5-30-04 the header did not move", closeBefore.top, closeAfter.top, 0.5f)
        rule.onNode(hasTestTag(PremiumTopicTags.FULLSCREEN_CLOSE) and inLayer).assertIsDisplayed()

        // To the last row: the header is still where it was, and its close button still closes.
        rule.onNode(hasTestTag(PremiumTopicTags.row("tall_23")) and inLayer, useUnmergedTree = true).performScrollTo()
        rule.waitForIdle()
        val range = rule.onNode(SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange) and inLayer,
            useUnmergedTree = true).fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange]
        val last = rule.onNode(hasTestTag(PremiumTopicTags.row("tall_23")) and inLayer, useUnmergedTree = true).fetchSemanticsNode()
        assertTrue("R5-30-04 the last row is whole in the list: ${last.boundsInRoot} ${last.size} / $list", last.layoutInfo.isPlaced &&
            last.size.height > 0 && kotlin.math.abs(last.boundsInRoot.height - last.size.height) <= 0.5f &&
            last.boundsInRoot.top >= list.top - 0.5f && last.boundsInRoot.bottom <= list.bottom + 0.5f)
        assertTrue("R5-30-04 scrolled toward the end: ${range.value()} / ${range.maxValue()}", range.value() > 0f)
        val closeAtEnd = bounds(hasTestTag(PremiumTopicTags.FULLSCREEN_CLOSE) and inLayer)
        assertEquals("R5-30-04 the header did not move at the end", closeBefore.top, closeAtEnd.top, 0.5f)
        rule.onNode(hasTestTag(PremiumTopicTags.FULLSCREEN_CLOSE) and inLayer).performClick()
        rule.waitForIdle()
        assertEquals("R5-30-04 the close button closes the fullscreen", 0,
            rule.onAllNodes(hasTestTag(PremiumTopicTags.FULLSCREEN_LAYER), useUnmergedTree = true).fetchSemanticsNodes().size)
    }
}
