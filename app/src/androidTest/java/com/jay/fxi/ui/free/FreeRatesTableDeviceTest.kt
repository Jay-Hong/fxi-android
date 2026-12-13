package com.jay.fxi.ui.free

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.doubleClick
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performScrollToKey
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewModelScope
import androidx.test.espresso.Espresso
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.jay.fxi.NarrowRatesHeader
import com.jay.fxi.data.free.FreeSnapshotEntry
import com.jay.fxi.data.free.FreeSnapshotFreshness
import com.jay.fxi.data.free.FreeSnapshotKey
import com.jay.fxi.data.free.FreeSnapshotReadState
import com.jay.fxi.data.local.DirectPreferenceWriter
import com.jay.fxi.data.local.FreeTabStore
import com.jay.fxi.data.local.FreeVisibleSeriesStore
import com.jay.fxi.data.local.RateRowPreferenceStore
import com.jay.fxi.domain.model.ExchangeRate
import com.jay.fxi.domain.model.FreeGraph
import com.jay.fxi.domain.model.FreeGraphPoint
import com.jay.fxi.domain.model.FreeGraphSeries
import com.jay.fxi.domain.model.FreeRate
import com.jay.fxi.domain.model.FreeSnapshot
import com.jay.fxi.domain.model.FreeTab
import com.jay.fxi.domain.model.GraphPeriod
import com.jay.fxi.domain.model.RateRowList
import com.jay.fxi.domain.model.RateRowPreference
import com.jay.fxi.domain.model.SourceRate
import com.jay.fxi.ui.rates.RateDisplay
import com.jay.fxi.ui.rates.view.RATE_BAR_TAG
import com.jay.fxi.ui.rates.view.RATE_ROW_SHEET_MORE_TAG
import com.jay.fxi.ui.rates.view.RATE_ROW_SHEET_TAG
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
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
    private val resets = mutableListOf<List<Any>>()

    private fun usd(period: GraphPeriod, at: Instant, kb: Double, banks: List<String> = listOf("kb", "hana")) = FreeSnapshot(
        tab = "usd", period = period, asOf = at, generatedAt = at + 7.minutes, refreshNotBefore = at + 48.hours,
        rate = FreeRate.Flat("usd-krw", banks.mapIndexed { i, code -> ExchangeRate("usd-krw", code, kb + i, at - 1.hours) }),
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
            onSubscribe = {},
            onResetRowPreference = { list, defaults, order, hidden -> resets += listOf(list, defaults, order, hidden) }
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
     * S10-30: 기본값으로 초기화 then 완료 answers through the screen's reset callback, from the list's sheet and from the table
     * fullscreen's alike — the arrived banks in arrival order, nothing hidden (Citi, the one FX default to hide, never arrives).
     */
    @Test fun R04_aResetFromEitherSheetAnswersAsAReset() {
        show(usdState())
        check("premise: 표 머리줄이 있다", scrollTo(FreeSnapshotTags.RATES_EXPAND))
        liftAboveSubscribe(FreeSnapshotTags.RATES_EXPAND)
        narrow.click(CUSTOMIZE, narrow.onScreen(CUSTOMIZE, "목록의 조정 버튼", merged = true), merged = true)
        resetAndDone()
        val expected = listOf(RateRowList.FX_BANKS, listOf("kb", "hana"), listOf("kb", "hana"), emptySet<String>())
        check("목록 시트의 초기화가 초기화로 답했다 $resets", resets == listOf(expected))

        check("premise: 표 머리줄이 다시 있다", scrollTo(FreeSnapshotTags.RATES_EXPAND))
        tap(FreeSnapshotTags.RATES_EXPAND)
        compose.onNode(CUSTOMIZE and hasAnyAncestor(hasTestTag(FreeSnapshotTags.RATES_FULLSCREEN))).performClick()
        compose.waitForIdle()
        resetAndDone()
        check("전체화면 시트의 초기화도 초기화로 답했다 $resets", resets == listOf(expected, expected))
    }

    /**
     * S10-30 (iOS `fullscreenRatesView`): the table fullscreen keeps its header at the top and centres the rows in the height
     * under it, 16dp apart — the list's own spacing — rather than drawing them from the top at 8dp.
     */
    @Test fun R05_theFullscreenCentresTheRowsUnderItsHeaderAt16dp() = assertCentred(usdState(), "달러")

    /** The same for 테더, whose table combines bank and exchange rows in one source list. */
    @Test fun R05b_theTetherFullscreenIsCentredTheSameWay() = assertCentred(FreeSnapshotUiState.from("u1", FreeTab.TETHER,
        GraphPeriod.ONE_DAY, FreeSnapshotReadState("u1", mapOf(entry(tether(basis)))), emptySet()), "테더")

    private fun assertCentred(value: FreeSnapshotUiState, tab: String) {
        show(value)
        check("premise: $tab 표 머리줄이 있다", scrollTo(FreeSnapshotTags.RATES_EXPAND))
        // The first two rows, found by their figures on the page and then in the fullscreen: the gap is measured on the same
        // two bars, with their whole sizes, so a list that only looked centred at another spacing fails.
        val section = value.rateSections.single()
        fun pairGap(): Float {
            val (first, second) = section.rows.take(2).map { row ->
                narrow.onScreen(hasTestTag(RATE_BAR_TAG) and hasAnyDescendant(hasText(RateDisplay.format(row.value))), row.id)
            }
            return second.positionInRoot.y - (first.positionInRoot.y + first.size.height)
        }
        val pageList = SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange) and
            hasAnyDescendant(hasTestTag(FreeSnapshotTags.RATES_EXPAND))
        compose.onNode(pageList, useUnmergedTree = true).performScrollToKey("${section.title}/${section.rows.first().id}")
        compose.waitForIdle()
        val pageGap = pairGap()
        check("premise: $tab 확대 버튼으로 돌아왔다", scrollTo(FreeSnapshotTags.RATES_EXPAND))
        tap(FreeSnapshotTags.RATES_EXPAND)
        val bars = fullscreenBars()
        val list = fullscreenList()
        val close = compose.onNodeWithTag(FreeSnapshotTags.RATES_CLOSE, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        check("premise: $tab 막대 두 개 이상 ${bars.size}", bars.size >= 2)
        val gap = pairGap()
        check("$tab 일반 화면과 전체화면의 막대 간격이 같다 page=$pageGap full=$gap", kotlin.math.abs(gap - pageGap) <= 1f)
        check("$tab 막대 사이가 16dp다 gap=$gap", kotlin.math.abs(gap - narrow.px(16f)) <= 1f)
        check("$tab 머리줄은 목록 위에 남는다 $close $list", close.bottom <= list.top + 0.5f)
        val above = bars.first().top - list.top
        val below = list.bottom - bars.last().bottom
        check("$tab 머리줄 아래 높이의 가운데에 놓인다 above=$above below=$below", kotlin.math.abs(above - below) <= 1f)
        check("$tab 위에서부터 그리지 않는다 above=$above", above > narrow.px(16f) + 1f)
    }

    /** A table too tall for the fullscreen starts at the top and scrolls under its header, which stays where it is. */
    @Test fun R06_aTallFullscreenScrollsUnderItsHeaderWhichStays() {
        val codes = listOf("kb", "hana", "shinhan", "woori", "ibk", "nh", "sc", "bs", "investing", "nonghyup2")
        state.value = FreeSnapshotUiState.from("u1", FreeTab.USD, GraphPeriod.ONE_DAY,
            FreeSnapshotReadState("u1", mapOf(entry(usd(GraphPeriod.ONE_DAY, basis, 1400.0, codes)))), emptySet())
        val content = screen()
        compose.setContent { Box(Modifier.height(420.dp)) { content() } }
        compose.waitForIdle()
        check("premise: 표 머리줄이 있다", scrollTo(FreeSnapshotTags.RATES_EXPAND))
        liftAboveSubscribe(FreeSnapshotTags.RATES_EXPAND)
        tap(FreeSnapshotTags.RATES_EXPAND)

        val list = fullscreenList()
        val closeBefore = compose.onNodeWithTag(FreeSnapshotTags.RATES_CLOSE, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        val first = fullscreenBars().first()
        check("넘치는 표는 맨 위부터 그린다 ${first.top} ${list.top}", kotlin.math.abs(first.top - (list.top + narrow.px(16f))) <= 1f)
        compose.onNode(FULLSCREEN_LIST, useUnmergedTree = true).performScrollToIndex(codes.lastIndex)
        compose.waitForIdle()
        val scrolled = compose.onNode(FULLSCREEN_LIST, useUnmergedTree = true).fetchSemanticsNode()
            .config[SemanticsProperties.VerticalScrollAxisRange].value()
        check("표가 스크롤됐다 $scrolled", scrolled > 0f)
        val closeAfter = compose.onNodeWithTag(FreeSnapshotTags.RATES_CLOSE, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        check("머리줄은 그대로다 $closeBefore $closeAfter", kotlin.math.abs(closeBefore.top - closeAfter.top) <= 0.5f &&
            closeAfter.bottom <= list.top + 0.5f)

        // To the very end: the last row lies whole in the list, the header has not moved, and its close button still closes.
        val range = compose.onNode(FULLSCREEN_LIST, useUnmergedTree = true).fetchSemanticsNode()
            .config[SemanticsProperties.VerticalScrollAxisRange]
        check("끝까지 스크롤됐다 ${range.value()} / ${range.maxValue()}", kotlin.math.abs(range.value() - range.maxValue()) <= 0.5f)
        val last = narrow.onScreen(hasTestTag(RATE_BAR_TAG) and hasAnyAncestor(hasTestTag(FreeSnapshotTags.RATES_FULLSCREEN)) and
            hasAnyDescendant(hasContentDescription(codes.last())), "마지막 막대")
        check("마지막 막대가 목록 안에 다 보인다 ${last.boundsInRoot} ${last.size} $list", last.layoutInfo.isPlaced &&
            last.size.height > 0 && kotlin.math.abs(last.boundsInRoot.height - last.size.height) <= 0.5f &&
            last.boundsInRoot.top >= list.top - 0.5f && last.boundsInRoot.bottom <= list.bottom + 0.5f)
        tap(FreeSnapshotTags.RATES_CLOSE)
        check("닫기 버튼이 표 전체화면을 닫는다", count(FreeSnapshotTags.RATES_FULLSCREEN) == 0)
    }

    /**
     * S10-30 through the real view model: with an order and a hidden bank stored, 기본값으로 초기화 then 완료 forgets both
     * — the store is written with neither axis — and the sheet opened again shows the arrival order with every bank shown.
     * The screen is wired to the view model the way [FreeSnapshotRoute] wires it.
     */
    @Test fun R07_aResetThroughTheViewModelForgetsTheStoredChoiceAndTheSheetShowsTheDefaults() {
        val rows = RowStore(mutableMapOf(RateRowList.FX_BANKS to RateRowPreference(order = listOf("shinhan", "hana", "kb"), hidden = setOf("hana"))))
        val reads = MutableStateFlow(FreeSnapshotReadState("u1",
            mapOf(entry(usd(FreeSnapshotUiState.DEFAULT_PERIOD, basis, 1400.0, listOf("kb", "hana", "shinhan"))))))
        val vm = FreeSnapshotViewModel(reads, FreeSnapshotActivityCoordinator({ _, _ -> }, {}), TabStore(), SeriesStore(), rows,
            DirectPreferenceWriter, DirectPreferenceWriter, DirectPreferenceWriter)
        try {
            compose.runOnIdle { vm.viewModelScope.launch { vm.bind("u1") } }
            compose.waitUntil(5_000) { vm.uiState.value.rowEditors.isNotEmpty() }
            compose.setContent {
                val shown by vm.uiState.collectAsState()
                FreeSnapshotScreen(
                    state = shown,
                    onSelectTab = {},
                    onSelectPeriod = {},
                    onToggleSeries = {},
                    onApplyRowPreference = { list, seeded, order, hidden -> vm.applyRowPreference(list, seeded, order, hidden) },
                    onOpenSettings = {},
                    onSubscribe = {},
                    onResetRowPreference = { list, defaults, order, hidden ->
                        vm.applyRowPreference(list, defaults, order, hidden, reset = true)
                    }
                )
            }
            compose.waitForIdle()

            openListSheet()
            check("premise: 저장된 순서로 열린다", sheetOrder() == listOf("신한은행", "하나은행", "국민은행"))
            compose.onNodeWithContentDescription("하나은행 표시하기").assertExists()
            resetAndDone()
            compose.waitUntil(5_000) { rows.writes.isNotEmpty() }
            check("두 축 모두 잊고 저장했다 ${rows.writes}", rows.writes == listOf(RateRowList.FX_BANKS to RateRowPreference(null, null)))

            openListSheet()
            check("다시 연 시트는 도착 순서다 ${sheetOrder()}", sheetOrder() == listOf("국민은행", "하나은행", "신한은행"))
            for (bank in listOf("국민은행", "하나은행", "신한은행")) compose.onNodeWithContentDescription("$bank 숨기기").assertExists()
            compose.onNodeWithContentDescription("하나은행 표시하기").assertDoesNotExist()
        } finally {
            vm.viewModelScope.cancel()
        }
    }

    private fun tether(at: Instant) = FreeSnapshot(
        tab = "tether", period = GraphPeriod.ONE_DAY, asOf = at, generatedAt = at + 7.minutes, refreshNotBefore = at + 48.hours,
        rate = FreeRate.Grouped("usdt-krw", listOf("upbit" to 1432.5, "bithumb" to 1431.0, "korbit" to 1433.4)
            .map { (source, rate) -> SourceRate(source, "usdt-krw", rate, at - 1.hours) },
            listOf(ExchangeRate("usd-krw", "hana", 1400.0, at - 1.hours)), null),
        graph = FreeGraph(null, listOf(FreeGraphSeries("bithumb.usdt-krw", listOf(FreeGraphPoint(at - 2.hours, 1.0, null, null), FreeGraphPoint(at, 2.0, null, null)))))
    )

    /** The list's own customize button, lifted clear of the subscribe button, opens the bank sheet. */
    private fun openListSheet() {
        check("premise: 표 머리줄이 있다", scrollTo(FreeSnapshotTags.RATES_EXPAND))
        liftAboveSubscribe(FreeSnapshotTags.RATES_EXPAND)
        narrow.click(CUSTOMIZE, narrow.onScreen(CUSTOMIZE, "목록의 조정 버튼", merged = true), merged = true)
        check("premise: 시트가 열렸다", count(RATE_ROW_SHEET_TAG) == 1)
    }

    /** The sheet's banks, top to bottom, by their drag handles. */
    private fun sheetOrder(): List<String> =
        compose.onAllNodes(hasContentDescriptionEnding(" 순서 바꾸기"), useUnmergedTree = true).fetchSemanticsNodes()
            .sortedBy { it.boundsInRoot.top }
            .map { it.config[SemanticsProperties.ContentDescription].single().removeSuffix(" 순서 바꾸기") }

    private fun hasContentDescriptionEnding(suffix: String) = SemanticsMatcher("contentDescription ends with $suffix") {
        it.config.getOrNull(SemanticsProperties.ContentDescription)?.any { d -> d.endsWith(suffix) } == true
    }

    private class TabStore : FreeTabStore {
        override suspend fun lastTab(uid: String) = FreeTab.USD
        override suspend fun remember(uid: String, tab: FreeTab) {}
    }

    private class SeriesStore : FreeVisibleSeriesStore {
        override suspend fun visibleSeries(uid: String): Map<FreeTab, Set<String>> = emptyMap()
        override suspend fun remember(uid: String, tab: FreeTab, seriesIds: Set<String>) {}
    }

    private class RowStore(private val stored: MutableMap<RateRowList, RateRowPreference>) : RateRowPreferenceStore {
        val writes = java.util.Collections.synchronizedList(mutableListOf<Pair<RateRowList, RateRowPreference>>())
        override suspend fun preferences(uid: String): Map<RateRowList, RateRowPreference> = stored.toMap()
        override suspend fun remember(uid: String, list: RateRowList, preference: RateRowPreference) {
            stored[list] = preference
            writes += list to preference
        }
    }

    private fun usdState() = FreeSnapshotUiState.from("u1", FreeTab.USD, GraphPeriod.ONE_DAY,
        FreeSnapshotReadState("u1", mapOf(entry(usd(GraphPeriod.ONE_DAY, basis, 1400.0)))), emptySet())

    private fun resetAndDone() {
        compose.onNodeWithTag(RATE_ROW_SHEET_MORE_TAG).performClick()
        compose.onNodeWithText("기본값으로 초기화").performClick()
        compose.onNodeWithText("완료").performClick()
        compose.waitForIdle()
        check("premise: 시트가 닫혔다", count(RATE_ROW_SHEET_TAG) == 0)
    }

    /** The fullscreen table's bars, top to bottom — each as tall as its row. */
    private fun fullscreenBars(): List<Rect> =
        compose.onAllNodes(hasTestTag(RATE_BAR_TAG) and hasAnyAncestor(hasTestTag(FreeSnapshotTags.RATES_FULLSCREEN)),
            useUnmergedTree = true).fetchSemanticsNodes().filter { it.layoutInfo.isPlaced }.map { it.boundsInRoot }.sortedBy { it.top }

    private fun fullscreenList(): Rect = compose.onNode(FULLSCREEN_LIST, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot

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
        val FULLSCREEN_LIST = SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange) and
            hasAnyAncestor(hasTestTag(FreeSnapshotTags.RATES_FULLSCREEN))
    }
}
