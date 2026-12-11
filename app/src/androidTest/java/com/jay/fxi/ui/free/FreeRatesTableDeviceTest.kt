package com.jay.fxi.ui.free

import androidx.activity.ComponentActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.doubleClick
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTouchInput
import androidx.test.espresso.Espresso
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.jay.fxi.NarrowRatesHeader
import com.jay.fxi.data.free.FreeSnapshotEntry
import com.jay.fxi.data.free.FreeSnapshotFreshness
import com.jay.fxi.data.free.FreeSnapshotKey
import com.jay.fxi.data.free.FreeSnapshotReadState
import com.jay.fxi.domain.model.ExchangeRate
import com.jay.fxi.domain.model.FreeGraph
import com.jay.fxi.domain.model.FreeGraphPoint
import com.jay.fxi.domain.model.FreeGraphSeries
import com.jay.fxi.domain.model.FreeRate
import com.jay.fxi.domain.model.FreeSnapshot
import com.jay.fxi.domain.model.FreeTab
import com.jay.fxi.domain.model.GraphPeriod
import com.jay.fxi.ui.rates.view.RATE_BAR_TAG
import com.jay.fxi.ui.rates.view.RATE_ROW_SHEET_TAG
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlinx.datetime.Instant
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * UI polish ② on the real [FreeSnapshotScreen], with states made by the real [FreeSnapshotUiState.from].
 *
 * R01 (P-5): the rates table's expand button opens the table's own fullscreen, not the chart's (an expand that opens the graph
 * fails); its close button, a double tap on the table and Back each bring the list back, a double tap on a row of the list
 * opens it again, and the selected tab never changes.
 *
 * R02 (P-68): while the selected period has not landed, the table the tab last showed keeps its own time — in the header and
 * beside the table — though a newer answer of its own period and one of another period are cached (an older table under a
 * newer time fails). The expected words are written out here, not read from the state, so a wrong time in the state fails.
 *
 * R03 (plan r2 ②): the first list's header — 은행별 환율, its customize button, the table time 기준: HH:mm and the expand
 * button — in [NarrowRatesHeader]'s host, 320dp wide at the app's largest text, 1.1×. Its title and time stay whole, the
 * customize and expand buttons sit whole on screen, the four in that order without overlapping, and each button still does its
 * job. The premium screen's header, with its 업데이트: HH:mm on a wider list, is checked the same way in PremiumTopicScreenTest
 * c3c2_08b: which of the two is tighter is not assumed.
 */
@RunWith(AndroidJUnit4::class)
class FreeRatesTableDeviceTest {

    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val narrow = NarrowRatesHeader(compose)

    /** 10:30 in Seoul. */
    private val basis = Instant.parse("2026-11-23T01:30:00Z")
    private val state = mutableStateOf(FreeSnapshotUiState(uid = "u1"))
    private val requestedTabs = mutableListOf<FreeTab>()

    private fun usd(period: GraphPeriod, at: Instant, kb: Double) = FreeSnapshot(
        tab = "usd", period = period, asOf = at, generatedAt = at + 7.minutes, refreshNotBefore = at + 48.hours,
        rate = FreeRate.Flat("usd-krw", listOf(ExchangeRate("usd-krw", "kb", kb, at - 1.hours), ExchangeRate("usd-krw", "hana", kb + 1, at - 1.hours))),
        graph = FreeGraph(null, listOf(FreeGraphSeries("investing.usd", listOf(FreeGraphPoint(at - 2.hours, 1.0, null, null), FreeGraphPoint(at, 2.0, null, null)))))
    )

    private fun entry(snapshot: FreeSnapshot) =
        FreeSnapshotKey(snapshot.tab, snapshot.period) to FreeSnapshotEntry(snapshot, FreeSnapshotFreshness.FRESH)

    private fun show(value: FreeSnapshotUiState) {
        state.value = value
        compose.setContent(screen())
        compose.waitForIdle()
    }

    private fun screen() = @Composable {
        FreeSnapshotScreen(
            state = state.value,
            onSelectTab = { requestedTabs += it },
            onSelectPeriod = {},
            onToggleSeries = {},
            onApplyRowPreference = { _, _, _, _ -> },
            onOpenSettings = {},
            onSubscribe = {}
        )
    }

    private fun count(tag: String) = compose.onAllNodes(hasTestTag(tag), useUnmergedTree = true).fetchSemanticsNodes().size
    private fun texts(text: String) = compose.onAllNodes(hasText(text), useUnmergedTree = true).fetchSemanticsNodes().size
    private fun tap(tag: String) { compose.onNodeWithTag(tag, useUnmergedTree = true).performClick(); compose.waitForIdle() }
    private fun check(message: String, ok: Boolean) {
        if (!ok) throw AssertionError(message)
    }

    /**
     * Scrolls whichever vertical list holds [tag] to it; true when it is then composed. Only vertical lists: scrolling the pager
     * would compose 뉴스, whose view model needs a Hilt activity this rig does not have.
     */
    private fun scrollTo(tag: String): Boolean {
        val lists = compose.onAllNodes(hasScrollToNodeAction() and SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange),
            useUnmergedTree = true)
        for (i in 0 until lists.fetchSemanticsNodes().size) {
            try { lists[i].performScrollToNode(hasTestTag(tag)); compose.waitForIdle(); if (count(tag) > 0) return true } catch (_: AssertionError) { }
        }
        return count(tag) > 0
    }

    /**
     * A double tap on the first rate bar placed on screen with a size — the list's row, or the fullscreen's table. A page the
     * pager holds off to the side is placed outside the root across, and is skipped.
     */
    private fun doubleTapRow(message: String) {
        val root = compose.onRoot().fetchSemanticsNode().boundsInRoot
        val bars = compose.onAllNodes(hasTestTag(RATE_BAR_TAG), useUnmergedTree = true)
        val index = bars.fetchSemanticsNodes().indexOfFirst {
            val box = it.boundsInRoot
            it.layoutInfo.isPlaced && box.width > 0f && box.height > 0f && box.left >= root.left && box.right <= root.right &&
                box.top >= root.top && box.bottom <= root.bottom
        }
        if (index < 0) throw AssertionError("premise: $message")
        bars[index].performTouchInput { doubleClick() }
        compose.waitForIdle()
    }

    @Test fun R01_tableExpandOpensTheTableAndEveryWayBack() {
        show(FreeSnapshotUiState.from("u1", FreeTab.USD, GraphPeriod.ONE_DAY,
            FreeSnapshotReadState("u1", mapOf(entry(usd(GraphPeriod.ONE_DAY, basis, 1400.0)))), emptySet()))
        fun open() = count(FreeSnapshotTags.RATES_FULLSCREEN) == 1 && count(FreeSnapshotTags.RATES_CLOSE) == 1
        fun closed() = count(FreeSnapshotTags.RATES_FULLSCREEN) == 0 && scrollTo(FreeSnapshotTags.RATES_EXPAND)

        check("premise: 표 확대 버튼이 있다", scrollTo(FreeSnapshotTags.RATES_EXPAND) && count(FreeSnapshotTags.RATES_FULLSCREEN) == 0)
        tap(FreeSnapshotTags.RATES_EXPAND)
        check("표 확대는 표 전체화면을 연다", open())
        tap(FreeSnapshotTags.RATES_CLOSE)
        check("닫기 버튼이 목록으로 돌아간다", closed())

        check("premise: 목록에 막대가 있다", scrollTo(RATE_BAR_TAG))
        doubleTapRow("목록의 막대")
        check("목록 행의 두 번 탭이 표 전체화면을 연다", open())
        doubleTapRow("전체화면의 막대")
        check("전체화면의 두 번 탭이 닫는다", closed())

        tap(FreeSnapshotTags.RATES_EXPAND)
        check("다시 연다", open())
        Espresso.pressBack()
        compose.waitForIdle()
        check("뒤로가 표 전체화면을 닫는다", closed() && !compose.activity.isFinishing)
        check("표 전체화면을 여닫는 동안 탭 선택 요청이 없다 $requestedTabs", requestedTabs.isEmpty())
    }

    @Test fun R02_heldTableKeepsItsOwnTime() {
        val shown = usd(GraphPeriod.ONE_DAY, basis, 1400.0)
        val refreshed = usd(GraphPeriod.ONE_DAY, basis + 3.hours, 1410.0)
        val warmUp = usd(GraphPeriod.ONE_WEEK, basis + 2.hours, 1420.0)
        val read = FreeSnapshotReadState("u1", mapOf(entry(refreshed), entry(warmUp)))
        show(FreeSnapshotUiState.from("u1", FreeTab.USD, GraphPeriod.THREE_MONTHS, read, emptySet(),
            held = FreeSnapshotEntry(shown, FreeSnapshotFreshness.FRESH)))

        val header = compose.onAllNodes(hasText("오전 10시 30분 기준") and hasAnyAncestor(hasTestTag(FreeSnapshotTags.HEADER)),
            useUnmergedTree = true).fetchSemanticsNodes().size
        check("머리글은 보류 표의 시각이다", header == 1 && texts("오후 1시 30분 기준") == 0 && texts("오후 12시 30분 기준") == 0)
        check("premise: 표 머리줄이 있다", scrollTo(FreeSnapshotTags.RATES_EXPAND))
        check("표 옆 시각도 보류 표의 시각이다", texts("기준: 10:30") == 1 && texts("기준: 13:30") == 0 && texts("기준: 12:30") == 0)
    }

    @Test fun R03_aNarrowScreenAtTheLargestTextKeepsTheWholeHeader() {
        state.value = FreeSnapshotUiState.from("u1", FreeTab.USD, GraphPeriod.ONE_DAY,
            FreeSnapshotReadState("u1", mapOf(entry(usd(GraphPeriod.ONE_DAY, basis, 1400.0)))), emptySet())
        val content = screen()
        compose.setContent { narrow.Host { content() } }
        compose.waitForIdle()
        check("premise: 표 머리줄이 있다", scrollTo(FreeSnapshotTags.RATES_EXPAND))
        liftAboveSubscribe(FreeSnapshotTags.RATES_EXPAND)

        val title = narrow.onScreen(hasText("은행별 환율"), "제목")
        val time = narrow.onScreen(hasText("기준: 10:30"), "표 시각")
        val expand = narrow.onScreen(hasTestTag(FreeSnapshotTags.RATES_EXPAND), "확대 버튼")
        val customize = narrow.onScreen(CUSTOMIZE, "같은 줄의 조정 버튼", merged = true) {
            it.boundsInRoot.center.y in title.boundsInRoot.top..title.boundsInRoot.bottom
        }
        narrow.assertWhole(title, time, customize, expand)

        narrow.click(CUSTOMIZE, customize, merged = true)
        check("조정 버튼이 조정 시트를 연다", count(RATE_ROW_SHEET_TAG) == 1)
        Espresso.pressBack()
        compose.waitForIdle()
        check("premise: 뒤로가 조정 시트를 닫았다", count(RATE_ROW_SHEET_TAG) == 0)
        narrow.click(hasTestTag(FreeSnapshotTags.RATES_EXPAND), expand)
        check("확대 버튼이 표 전체화면을 연다", count(FreeSnapshotTags.RATES_FULLSCREEN) == 1)
    }

    /**
     * P-1: the subscribe button floats over the page's bottom, so a node a scroll has just brought into the list's viewport can
     * still lie under it, where a touch reaches the button instead. Moves the list until [tag] ends 8dp above the button.
     */
    private fun liftAboveSubscribe(tag: String) {
        val bar = compose.onNodeWithTag(FreeSnapshotTags.SUBSCRIBE, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        val target = narrow.onScreen(hasTestTag(tag), tag)
        val by = target.boundsInRoot.bottom + narrow.px(8f) - bar.top
        if (by > 0f) {
            val list = generateSequence(target.parent) { it.parent }
                .first { SemanticsActions.ScrollBy in it.config && SemanticsProperties.VerticalScrollAxisRange in it.config }
            compose.runOnIdle { list.config[SemanticsActions.ScrollBy].action?.invoke(0f, by) }
            compose.waitForIdle()
        }
        val bottom = narrow.onScreen(hasTestTag(tag), tag).boundsInRoot.bottom
        check("premise: 구독 버튼 위에 놓였다 bottom=$bottom bar=$bar", bottom <= bar.top)
    }

    private companion object {
        val CUSTOMIZE = hasContentDescription("조정") and hasClickAction()
    }
}
