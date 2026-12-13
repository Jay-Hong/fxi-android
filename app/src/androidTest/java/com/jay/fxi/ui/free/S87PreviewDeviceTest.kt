package com.jay.fxi.ui.free

import android.Manifest
import android.app.NotificationManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.util.Log
import android.view.WindowInsets
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.unit.dp
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import androidx.test.espresso.Espresso
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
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
import com.jay.fxi.domain.model.RateRowList
import com.jay.fxi.domain.model.RateRowPreference
import com.jay.fxi.domain.model.SourceRate
import com.jay.fxi.ui.alert.ThresholdStepTags
import com.jay.fxi.ui.components.SourceLogoPixels
import com.jay.fxi.ui.components.SubscribeCTATags
import java.io.File
import java.security.MessageDigest
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlinx.datetime.Instant
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * S8-7 (`R4c/S8/s8_7_contract.codex.r2.md` §4 D01–D07) on the real [FreeSnapshotScreen], with states made by the real
 * [FreeSnapshotUiState.from] over cached snapshots: one collapsed tether teaser on the selected tether page only; a modal with the
 * preview's fields and footer and nothing else; the five policy exchanges; a draft frozen against every upstream change; a trial
 * without quotes; the teaser's flag owned by the page; every way out discards, and the CTA opens the paywall once with no OS
 * permission prompt, no posted notification and no change of the notification permission.
 */
@RunWith(AndroidJUnit4::class)
class S87PreviewDeviceTest {

    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private val basis = Instant.parse("2026-11-23T01:30:00Z")
    private var paywalls = 0
    private val state = mutableStateOf(FreeSnapshotUiState(uid = "u1"))
    private val mounted = mutableStateOf(true)
    private var tetherQuotes = mapOf("upbit" to 1432.5, "bithumb" to 1431.0, "korbit" to 1433.4)
    private var tetherFreshness = FreeSnapshotFreshness.FRESH
    private var tetherPreferences: Map<RateRowList, RateRowPreference> = emptyMap()

    private fun tetherSnapshot(period: GraphPeriod, at: Instant) = FreeSnapshot(
        tab = "tether", period = period, asOf = at, generatedAt = at + 7.minutes, refreshNotBefore = at + 48.hours,
        rate = FreeRate.Grouped("usdt-krw", tetherQuotes.map { (s, r) -> SourceRate(s, "usdt-krw", r, at - 1.hours) },
            listOf(ExchangeRate("usd-krw", "hana", 1400.0, at - 1.hours)), null),
        graph = FreeGraph(null, listOf(FreeGraphSeries("bithumb.usdt-krw", listOf(FreeGraphPoint(at - 2.hours, 1.0, null, null), FreeGraphPoint(at, 2.0, null, null)))))
    )

    private fun usdSnapshot(period: GraphPeriod, at: Instant) = FreeSnapshot(
        tab = "usd", period = period, asOf = at, generatedAt = at + 7.minutes, refreshNotBefore = at + 48.hours,
        rate = FreeRate.Flat("usd-krw", listOf(ExchangeRate("usd-krw", "kb", 1400.0, at - 1.hours))),
        graph = FreeGraph(null, listOf(FreeGraphSeries("investing.usd", listOf(FreeGraphPoint(at - 2.hours, 1.0, null, null), FreeGraphPoint(at, 2.0, null, null)))))
    )

    private fun stateFor(tab: FreeTab, period: GraphPeriod = FreeSnapshotUiState.DEFAULT_PERIOD, at: Instant = basis): FreeSnapshotUiState {
        val snapshot = when (tab) {
            FreeTab.TETHER -> tetherSnapshot(period, at)
            FreeTab.NEWS -> null
            else -> usdSnapshot(period, at).copy(tab = tab.serverTab!!)
        }
        val freshness = if (tab == FreeTab.TETHER) tetherFreshness else FreeSnapshotFreshness.FRESH
        val entries = snapshot?.let { mapOf(FreeSnapshotKey(it.tab, it.period) to FreeSnapshotEntry(it, freshness)) }.orEmpty()
        return FreeSnapshotUiState.from("u1", tab, period, FreeSnapshotReadState("u1", entries), emptySet(),
            if (tab == FreeTab.TETHER) tetherPreferences else emptyMap())
    }

    private fun screen(modifier: Modifier = Modifier) = @androidx.compose.runtime.Composable {
        if (mounted.value) FreeSnapshotScreen(
            state = state.value,
            onSelectTab = { tab -> state.value = stateFor(tab) },
            onSelectPeriod = { period -> state.value = stateFor(state.value.selectedTab!!, period) },
            onToggleSeries = {},
            onApplyRowPreference = { _, _, _, _ -> },
            onOpenSettings = {},
            onSubscribe = { paywalls += 1 },
            modifier = modifier
        )
    }

    private fun count(tag: String) = compose.onAllNodes(hasTestTag(tag), useUnmergedTree = true).fetchSemanticsNodes().size
    private fun update(block: () -> Unit) { compose.runOnIdle(block); compose.waitForIdle() }
    private fun tap(tag: String) { compose.onNodeWithTag(tag, useUnmergedTree = true).performClick(); compose.waitForIdle() }
    private fun sheetOpen() = count(FreeSourcePreviewTags.SHEET) == 1
    private fun SemanticsNode.own() = (config.getOrNull(SemanticsProperties.EditableText)?.text
        ?: config.getOrNull(SemanticsProperties.Text)?.joinToString("") { it.text }).orEmpty()
    private fun textOf(tag: String): String = compose.onNodeWithTag(tag, useUnmergedTree = true).fetchSemanticsNode().own()
        .ifEmpty { compose.onNodeWithTag(tag, useUnmergedTree = false).fetchSemanticsNode().own() }
    private fun check(message: String, ok: Boolean) {
        if (!ok) throw AssertionError(message)
    }

    /** [tag] inside the open sheet. */
    private fun inSheet(tag: String) = hasTestTag(tag) and hasAnyAncestor(hasTestTag(FreeSourcePreviewTags.SHEET))

    /** The one node with [tag]: inside the open sheet, and nowhere else in the tree; otherwise the case's [message]. */
    private fun sheetNode(tag: String, message: String): SemanticsNode {
        val inside = compose.onAllNodes(inSheet(tag), useUnmergedTree = true).fetchSemanticsNodes()
        if (inside.size != 1 || count(tag) != 1) throw AssertionError(message)
        return inside.single()
    }

    /** The sheet's one editable field with [tag]: its edited text, and nothing else counts as one. */
    private fun sheetEditable(tag: String, message: String): String =
        sheetNode(tag, message).config.getOrNull(SemanticsProperties.EditableText)?.text ?: throw AssertionError(message)

    /** The sheet's one node with [tag]: its own words, or its merged words when it has none of its own. */
    private fun sheetText(tag: String, message: String): String = sheetNode(tag, message).own()
        .ifEmpty { compose.onAllNodes(inSheet(tag), useUnmergedTree = false).fetchSemanticsNodes().singleOrNull()?.own() ?: throw AssertionError(message) }

    /** Every word under the sheet's one node with [tag]. */
    private fun sheetLabels(tag: String, message: String): List<String> =
        generateSequence(listOf(sheetNode(tag, message))) { level -> level.flatMap { it.children }.ifEmpty { null } }.flatten()
            .map { it.own() }.filter { it.isNotEmpty() }.toList()

    /** Presses the sheet's one node with [tag], once it is known to be that node and clickable, scrolled into the sheet's view first. */
    private fun pressInSheet(tag: String, message: String) {
        if (sheetNode(tag, message).config.getOrNull(SemanticsActions.OnClick) == null) throw AssertionError(message)
        compose.onNode(inSheet(tag), useUnmergedTree = true).performScrollTo()
        compose.waitForIdle()
        compose.onNode(inSheet(tag), useUnmergedTree = true).performClick()
        compose.waitForIdle()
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

    private val verticalList = hasScrollToNodeAction() and SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange)

    /**
     * P-1: the subscribe button floats over the pager's bottom, as iOS's does on purpose, so a node a scroll has brought into the
     * list's viewport can still lie under it, where a touch reaches the button instead. Moves the settled list until the one [tag]
     * on screen ends 8dp above the button; each page's end clearance (`FREE_CTA_CLEARANCE`) leaves room for it.
     */
    private fun clearOfSubscribe(tag: String) {
        val bar = compose.onNodeWithTag(FreeSnapshotTags.SUBSCRIBE, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        fun bottom(): Float {
            val shown = compose.onAllNodes(hasTestTag(tag), useUnmergedTree = true).fetchSemanticsNodes().filter(::onScreen)
            if (shown.size != 1) throw AssertionError("premise: 화면에 놓인 $tag 하나 ${shown.map { it.boundsInRoot }}")
            return shown.single().let { it.positionInRoot.y + it.size.height }
        }
        val by = bottom() + with(compose.density) { 8.dp.toPx() } - bar.top
        if (by > 0f) {
            list().performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, by) }
            compose.waitForIdle()
        }
        if (bottom() > bar.top) throw AssertionError("premise: $tag 가 구독 버튼 위에 놓였다 bar=$bar")
    }

    /** A control in the settled page's list, moved clear of the floating subscribe button first. */
    private fun tapInList(tag: String) { clearOfSubscribe(tag); tap(tag) }

    /** Placed in the last layout, with a size, inside the root across: a page the pager holds off to the side reports a zero box. */
    private fun onScreen(node: SemanticsNode): Boolean {
        val root = compose.onRoot().fetchSemanticsNode().boundsInRoot
        val box = node.boundsInRoot
        return node.layoutInfo.isPlaced && box.width > 0f && box.height > 0f && box.left >= root.left && box.right <= root.right
    }

    /** The settled page's list: exactly one vertical list on screen (the pager itself scrolls sideways). */
    private fun list(): SemanticsNodeInteraction {
        val all = compose.onAllNodes(verticalList, useUnmergedTree = true)
        val nodes = all.fetchSemanticsNodes()
        val shown = nodes.indices.filter { onScreen(nodes[it]) }
        if (shown.size != 1) throw AssertionError("premise: 보이는 세로 목록이 하나다 ${nodes.map { it.boundsInRoot }}")
        return all[shown.single()]
    }

    private fun imeShown(): Boolean {
        var shown = false
        compose.activityRule.scenario.onActivity { shown = it.window.decorView.rootWindowInsets?.isVisible(WindowInsets.Type.ime()) == true }
        return shown
    }

    /** A Back while the keyboard is up only closes the keyboard, so every way out starts with it closed. */
    private fun closeKeyboard() {
        Espresso.closeSoftKeyboard()
        compose.waitUntil(5_000) { !imeShown() }
        if (imeShown()) throw AssertionError("premise: 키보드가 닫혔다")
    }

    /**
     * A tap on the scrim above the sheet. The tagged node's box is the sheet's whole window, not where the sheet is drawn, so the
     * sheet's top is estimated from its topmost placed descendant, the header row: the sheet's own handle above it is a plain Box
     * (8dp + 4dp + 8dp, no semantics), and 22dp leaves 2dp to spare. The case is judged by the sheet actually closing and the draft
     * being gone, not by this estimate.
     */
    private fun tapScrim() {
        val sheet = compose.onNodeWithTag(FreeSourcePreviewTags.SHEET, useUnmergedTree = true).fetchSemanticsNode()
        val window = sheet.boundsInRoot
        // Wrappers as tall as the window are not where the sheet is drawn.
        val placed = generateSequence(sheet.children) { level -> level.flatMap { it.children }.ifEmpty { null } }.flatten()
            .filter { it.layoutInfo.isPlaced && it.size.height > 0 && it.size.height < window.height * 0.9f }.toList()
        val inner = placed.minOfOrNull { it.positionInRoot.y } ?: throw AssertionError("premise: 시트 안에 놓인 node 가 있다")
        val handle = with(compose.density) { 22.dp.toPx() }
        val margin = with(compose.density) { 48.dp.toPx() }
        val sheetTop = inner - handle
        if (sheetTop < margin) throw AssertionError("premise: 시트 위에 scrim 이 보인다 window=$window inner=$inner sheetTop=$sheetTop " +
            "top=${placed.sortedBy { it.positionInRoot.y }.take(5).map { "${it.positionInRoot.y}/${it.size.height}" }}")
        compose.onNodeWithTag(FreeSourcePreviewTags.SHEET, useUnmergedTree = true)
            .performTouchInput { click(Offset(width / 2f, sheetTop / 2f - sheet.boundsInRoot.top)) }
        compose.waitForIdle()
    }

    /** Every app-local store file — DataStore and SharedPreferences — by path, with its SHA-256. The remembered source lives here. */
    private fun stores(context: Context): Map<String, String> {
        val data = File(context.applicationInfo.dataDir)
        return listOf(File(context.filesDir, "datastore"), File(data, "shared_prefs")).flatMap { dir -> dir.walkTopDown().filter { it.isFile }.toList() }
            .associate { f -> f.relativeTo(data).path to MessageDigest.getInstance("SHA-256").digest(f.readBytes()).joinToString("") { "%02x".format(it) } }
    }

    private fun showTether() {
        state.value = stateFor(FreeTab.TETHER)
        compose.setContent(screen())
        compose.waitForIdle()
    }

    private fun openTrial(message: String = "premise: 테더 체험 시트를 연다") {
        if (!scrollTo(FreeSourcePreviewTags.SECTION)) throw AssertionError(message)
        if (count(FreeSourcePreviewTags.OPEN) == 0) {
            if (count(FreeSourcePreviewTags.TOGGLE) != 1) throw AssertionError(message)
            tapInList(FreeSourcePreviewTags.TOGGLE)
        }
        if (count(FreeSourcePreviewTags.OPEN) != 1) throw AssertionError(message)
        val open = compose.onNodeWithTag(FreeSourcePreviewTags.OPEN, useUnmergedTree = true)
        open.performScrollTo()
        compose.waitForIdle()
        clearOfSubscribe(FreeSourcePreviewTags.OPEN)
        if (!open.isDisplayed()) throw AssertionError(message)
        open.performClick()
        try {
            compose.waitUntil(5_000) { sheetOpen() }
        } catch (failure: androidx.compose.ui.test.ComposeTimeoutException) {
            throw AssertionError(message, failure)
        }
    }

    private fun closeBy(tag: String = FreeSourcePreviewTags.CLOSE) { tap(tag); compose.waitUntil(5_000) { !sheetOpen() } }

    /** Every text and every tag in the modal, unmerged, wherever it sits in the sheet's scroll. */
    private fun modalTexts(): List<String> = compose.onAllNodes(hasTestTag(FreeSourcePreviewTags.SHEET), useUnmergedTree = true)
        .fetchSemanticsNodes().flatMap { root -> generateSequence(listOf(root)) { level -> level.flatMap { it.children }.ifEmpty { null } }.flatten().toList() }
        .map { it.own() }.filter { it.isNotEmpty() }

    @Test fun D01_selectedTetherOwnsOneSection() {
        showTether()
        val tether = scrollTo(FreeSourcePreviewTags.SECTION) && count(FreeSourcePreviewTags.SECTION) == 1 && count(FreeSourcePreviewTags.OPEN) == 0
        val header = tether && modalLessText(FreeSourcePreviewTags.SECTION).containsAll(listOf("테더 알림", "미리보기"))
        tapInList(FreeSourcePreviewTags.TOGGLE)
        val expanded = count(FreeSourcePreviewTags.OPEN) == 1 && modalLessText(FreeSourcePreviewTags.SECTION)
            .containsAll(listOf("구독하면 거래소별 목표 시세 알림을 받을 수 있어요", "알림 추가 (미리보기)"))
        // 테더 → 달러 with the clock held: the tether page still lies across the screen's left edge but is no longer the selected
        // page, and it has no section. This direction prefetches 엔, not 뉴스.
        compose.mainClock.autoAdvance = false
        compose.runOnIdle { state.value = stateFor(FreeTab.USD) }
        val width = compose.onRoot().fetchSemanticsNode().boundsInRoot.width
        fun straddling() = compose.onAllNodes(verticalList, useUnmergedTree = true).fetchSemanticsNodes()
            .any { it.layoutInfo.isPlaced && it.positionInRoot.x < 0f && it.positionInRoot.x + it.size.width > width * 0.2f }
        var frames = 0
        while (!straddling() && frames < 30) { compose.mainClock.advanceTimeByFrame(); frames++ }
        if (!straddling()) throw AssertionError("premise: 테더 페이지가 화면 왼쪽에 걸쳐 있다 frames=$frames")
        val inactive = count(FreeSourcePreviewTags.SECTION) == 0 && count(FreeSourcePreviewTags.OPEN) == 0
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
        // 뉴스 is not composed here (its view model needs Hilt); its page never renders FreeSnapshotTabContent, and R01/W01 lock
        // the tether guard.
        val others = listOf(FreeTab.USD, FreeTab.JPY, FreeTab.EUR).map { t ->
            update { state.value = stateFor(t) }
            scrollTo(FreeSourcePreviewTags.SECTION)
            count(FreeSourcePreviewTags.SECTION) == 0
        }
        check("선택 테더의 섹션", tether && header && expanded && inactive && others.all { it })
    }

    private fun modalLessText(tag: String): List<String> = compose.onAllNodes(hasTestTag(tag), useUnmergedTree = true).fetchSemanticsNodes()
        .flatMap { root -> generateSequence(listOf(root)) { level -> level.flatMap { it.children }.ifEmpty { null } }.flatten().toList() }
        .map { it.own() }.filter { it.isNotEmpty() }

    /** The ten repeat intervals the menu offers after "한번만", with the label each is shown by. */
    private val intervals = listOf(60 to "1분", 300 to "5분", 600 to "10분", 1800 to "30분", 3600 to "1시간",
        7200 to "2시간", 14400 to "4시간", 21600 to "6시간", 43200 to "12시간", 86400 to "1일")

    /** The repeat menu's eleven item tags, in the order the menu lists them. */
    private val menuTags = listOf(FreeSourcePreviewTags.REPEAT_ONCE) + intervals.map { FreeSourcePreviewTags.repeat(it.first) }

    /** Every own word under [node], top first. */
    private fun labelsUnder(node: SemanticsNode): List<String> =
        generateSequence(listOf(node)) { level -> level.flatMap { it.children }.ifEmpty { null } }.flatten()
            .map { it.own() }.filter { it.isNotEmpty() }.toList()

    /** Every accessibility name under the sheet's one node with [tag]. */
    private fun sheetNames(tag: String, message: String): List<String> =
        generateSequence(listOf(sheetNode(tag, message))) { level -> level.flatMap { it.children }.ifEmpty { null } }.flatten()
            .flatMap { it.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty() }.toList()

    /** The repeat menu is closed: none of its items is composed anywhere. */
    private fun menuClosed() = menuTags.all { count(it) == 0 } &&
        compose.onAllNodes(androidx.compose.ui.test.isPopup(), useUnmergedTree = true).fetchSemanticsNodes().isEmpty()

    /** Opens the repeat menu by its one control, the pill in the sheet. */
    private fun openMenu(message: String) {
        pressInSheet(FreeSourcePreviewTags.REPEAT_BUTTON, message)
        try {
            compose.waitUntil(5_000) { menuTags.all { count(it) == 1 } }
        } catch (failure: androidx.compose.ui.test.ComposeTimeoutException) {
            throw AssertionError(message, failure)
        }
    }

    /**
     * The open menu lists the eleven choices once each, top to bottom, each a live control reading its own label, with [chosen]
     * alone selected. The menu is its own popup, so its items are looked up across every root, not under the sheet.
     */
    private fun checkMenu(chosen: String, message: String) {
        val labels = listOf("한번만") + intervals.map { it.second }
        val popup = androidx.compose.ui.test.isPopup()
        check(message, compose.onAllNodes(popup, useUnmergedTree = true).fetchSemanticsNodes().size == 1)
        val nodes = compose.onAllNodes(
            hasAnyAncestor(popup) and SemanticsMatcher.keyIsDefined(SemanticsActions.OnClick),
            useUnmergedTree = true
        ).fetchSemanticsNodes().sortedBy { it.positionInRoot.y }
        check(message, nodes.map { it.config.getOrNull(SemanticsProperties.TestTag) } == menuTags)
        check(message, nodes.zip(labels).all { (n, label) -> labelsUnder(n) == listOf(label) })
        check(message, nodes.zipWithNext().all { (a, b) -> a.positionInRoot.y < b.positionInRoot.y })
        check(message, nodes.all { it.config.getOrNull(SemanticsActions.OnClick) != null && SemanticsProperties.Disabled !in it.config })
        check(message, menuTags.zip(nodes).all { (tag, n) -> (n.config.getOrNull(SemanticsProperties.Selected) == true) == (tag == chosen) })
    }

    /** Picks [tag] in the open menu; the menu then closes. */
    private fun chooseRepeat(tag: String, message: String) {
        compose.onNodeWithTag(tag, useUnmergedTree = true).performScrollTo().performClick()
        compose.waitForIdle()
        try {
            compose.waitUntil(5_000) { menuClosed() }
        } catch (failure: androidx.compose.ui.test.ComposeTimeoutException) {
            throw AssertionError(message, failure)
        }
    }

    @Test fun D02_modalHasOnlyPreviewContent() {
        showTether()
        openTrial()
        val message = "무료 모달의 허용 문구와 동작"
        val field = hasTestTag(FreeSourcePreviewTags.THRESHOLD) and hasAnyAncestor(hasTestTag(FreeSourcePreviewTags.SHEET))
        val fields = compose.onAllNodes(field, useUnmergedTree = true).fetchSemanticsNodes()
        check(message, fields.size == 1 && count(FreeSourcePreviewTags.THRESHOLD) == 1 &&
            fields.single().config.getOrNull(SemanticsActions.SetText) != null)
        compose.onNode(field, useUnmergedTree = true).performTextReplacement("99999999")
        compose.waitForIdle()
        closeKeyboard()
        // Every word the closed sheet shows or reads, by how many times: the chosen exchange is the header's name and the first
        // cell's accessibility name; the other cells are read only by their names.
        val fixed = mapOf("테더 알림 추가 (미리보기)" to 1, "닫기" to 1, "업비트" to 2, "빗썸" to 1, "코인원" to 1, "디지털엑스" to 1, "고팍스" to 1,
            "테더" to 1, "(USDT/KRW)" to 1, "알림 받을 시세" to 1, "99999999" to 1, "원" to 1, "내리기" to 1, "올리기" to 1, "▽" to 1,
            "이하" to 1, "현재 업비트 시세: 1433원" to 1, "설정 가능: 720 ~ 2150원" to 1, "반복 발송" to 1,
            "거래소 테더(USDT/KRW) 시세 알림입니다" to 1, "구독 혜택 보기" to 1, "알림 저장과 발송은 구독 후 사용할 수 있어요" to 1)
        val forbiddenWords = listOf("저장", "중복", "최대", "추가할 수", "범위를 벗어", "발송됨", "기록", "KRX", "달러선물", "거래소 선택", "알림 방식")
        val pickers = listOf("upbit", "bithumb", "coinone", "korbit", "gopax").map(FreeSourcePreviewTags::source)
        val allowed = pickers + listOf(FreeSourcePreviewTags.REPEAT_BUTTON, FreeSourcePreviewTags.CONDITION, FreeSourcePreviewTags.THRESHOLD,
            FreeSourcePreviewTags.CLOSE, SubscribeCTATags.BUTTON, ThresholdStepTags.MINUS, ThresholdStepTags.PLUS)
        /** The closed sheet with [line] as the repeat card's line, [label] on its button and [banner] as the note's first line. */
        fun inspect(line: String, label: String, banner: String) {
            val root = compose.onAllNodes(hasTestTag(FreeSourcePreviewTags.SHEET), useUnmergedTree = true).fetchSemanticsNodes().singleOrNull()
                ?: throw AssertionError(message)
            fun walk(n: SemanticsNode): List<SemanticsNode> = listOf(n) + n.children.flatMap(::walk)
            val nodes = walk(root)
            val words = nodes.flatMap { n -> listOf(n.own()).filter(String::isNotEmpty) + n.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty() }
            val want = fixed + mapOf(line to 1, label to 1, banner to 1)
            check(message, want.all { (w, times) -> words.count { it == w } == times } && words.all { it in want })
            check(message, words.none { t -> t != "알림 저장과 발송은 구독 후 사용할 수 있어요" && forbiddenWords.any { it in t } })
            check(message, menuClosed())
            // Each word in its role: the header names the chosen exchange, each cell is read by its own name and shows no word.
            check(message, sheetText(FreeSourcePreviewTags.HEADER, message) == "업비트" &&
                pickers.zip(listOf("업비트", "빗썸", "코인원", "디지털엑스", "고팍스")).all { (tag, name) ->
                    sheetNames(tag, message) == listOf(name) && sheetLabels(tag, message).isEmpty() } &&
                sheetText(FreeSourcePreviewTags.REPEAT_BUTTON, message) == label &&
                sheetText(FreeSourcePreviewTags.BANNER_REPEAT, message) == banner)
            fun at(text: String) = (nodes.singleOrNull { it.own() == text } ?: throw AssertionError(message)).positionInRoot
            val order = listOf(sheetNode(FreeSourcePreviewTags.HEADER, message).positionInRoot.y,
                sheetNode(pickers.first(), message).positionInRoot.y, at("알림 받을 시세").y,
                sheetNode(FreeSourcePreviewTags.QUOTE, message).positionInRoot.y, sheetNode(FreeSourcePreviewTags.RANGE, message).positionInRoot.y,
                at("반복 발송").y, at(line).y, sheetNode(FreeSourcePreviewTags.BANNER_REPEAT, message).positionInRoot.y,
                at("거래소 테더(USDT/KRW) 시세 알림입니다").y)
            check(message, order.zipWithNext().all { (a, b) -> a < b } &&
                sheetNode(FreeSourcePreviewTags.REPEAT_BUTTON, message).positionInRoot.x > at(line).x)
            val actions = nodes.filter { it.config.getOrNull(SemanticsActions.OnClick) != null }
            check(message, actions.map { it.config.getOrNull(SemanticsProperties.TestTag) }.groupingBy { it }.eachCount() ==
                allowed.associateWith { 1 } && actions.none { SemanticsProperties.Disabled in it.config })
            check(message, count(SubscribeCTATags.NOTE) == 1 && count(FreeSourcePreviewTags.RANGE) == 1)
        }
        val onceLine = "조건 충족 시 1회만 발송"
        val onceBanner = "알림은 1회 발송 후 자동으로 꺼집니다"
        inspect(onceLine, "한번만", onceBanner)
        var chosen = FreeSourcePreviewTags.REPEAT_ONCE
        for ((seconds, label) in intervals) {
            openMenu(message)
            checkMenu(chosen, message)
            chooseRepeat(FreeSourcePreviewTags.repeat(seconds), message)
            inspect("조건 충족 동안 ${label}마다 발송", label, "조건이 충족되는 동안 ${label}마다 반복 발송됩니다")
            chosen = FreeSourcePreviewTags.repeat(seconds)
        }
        openMenu(message)
        checkMenu(chosen, message)
        // The last choice was 1일. Back must preserve it.
        UiDevice.getInstance(InstrumentationRegistry.getInstrumentation()).pressBack()
        try {
            compose.waitUntil(5_000) { menuClosed() }
        } catch (failure: androidx.compose.ui.test.ComposeTimeoutException) {
            throw AssertionError(message, failure)
        }
        check(message, sheetOpen())
        inspect("조건 충족 동안 1일마다 발송", "1일", "조건이 충족되는 동안 1일마다 반복 발송됩니다")
        openMenu(message)
        checkMenu(chosen, message)
        chooseRepeat(FreeSourcePreviewTags.REPEAT_ONCE, message)
        inspect(onceLine, "한번만", onceBanner)
    }

    @Test fun D03_pickerUsesFivePolicySources() {
        showTether()
        openTrial()
        val message = "거래소 선택지 다섯 개"
        val codes = listOf("upbit", "bithumb", "coinone", "korbit", "gopax")
        val prefix = FreeSourcePreviewTags.source("")
        fun pickers(): Boolean {
            val nodes = compose.onAllNodes(SemanticsMatcher("source picker") {
                it.config.getOrNull(SemanticsProperties.TestTag)?.startsWith(prefix) == true
            } and hasAnyAncestor(hasTestTag(FreeSourcePreviewTags.SHEET)), useUnmergedTree = true).fetchSemanticsNodes()
            val tags = nodes.map { it.config.getOrNull(SemanticsProperties.TestTag) }
            return tags.size == codes.size && tags.toSet() == codes.map(FreeSourcePreviewTags::source).toSet() &&
                nodes.all { it.config.getOrNull(SemanticsActions.OnClick) != null }
        }
        val present = pickers()
        check(message, present)
        val names = listOf("업비트", "빗썸", "코인원", "디지털엑스", "고팍스")
        check(message, codes.zip(names).all { (code, name) ->
            sheetNames(FreeSourcePreviewTags.source(code), message) == listOf(name) && sheetLabels(FreeSourcePreviewTags.source(code), message).isEmpty() })
        // One row, left to right in policy order.
        val positions = codes.map { sheetNode(FreeSourcePreviewTags.source(it), message).positionInRoot }
        val ordered = positions.zipWithNext().all { (a, b) -> a.y == b.y && a.x < b.x }
        fun price() = sheetEditable(FreeSourcePreviewTags.THRESHOLD, message)
        fun quote() = sheetText(FreeSourcePreviewTags.QUOTE, message)
        fun header() = sheetText(FreeSourcePreviewTags.HEADER, message)
        fun only(code: String) = codes.all { c ->
            (sheetNode(FreeSourcePreviewTags.source(c), message).config.getOrNull(SemanticsProperties.Selected) == true) == (c == code) }
        val first = only("upbit") && header() == "업비트"
        pressInSheet(FreeSourcePreviewTags.source("bithumb"), message)
        val bithumb = price() == "1431" && quote() == "현재 빗썸 시세: 1431원" && header() == "빗썸" && only("bithumb")
        pressInSheet(FreeSourcePreviewTags.source("coinone"), message)
        val coinone = price() == "1431" && quote() == "현재 시세를 확인할 수 없습니다" && count(FreeSourcePreviewTags.RANGE) == 0 &&
            header() == "코인원" && only("coinone")
        pressInSheet(FreeSourcePreviewTags.source("korbit"), message)
        val korbit = price() == "1433" && header() == "디지털엑스" && only("korbit")
        pressInSheet(FreeSourcePreviewTags.source("gopax"), message)
        val gopax = quote() == "현재 시세를 확인할 수 없습니다" && count(FreeSourcePreviewTags.RANGE) == 0 && header() == "고팍스" && only("gopax")
        pressInSheet(FreeSourcePreviewTags.source("upbit"), message)
        check(message, present && ordered && first && bithumb && coinone && korbit && gopax && quote() == "현재 업비트 시세: 1433원" &&
            only("upbit"))
        closeBy()
        tetherQuotes = mapOf("upbit" to 1401.0, "bithumb" to 1402.0, "coinone" to 1403.0, "korbit" to 1404.0, "gopax" to 1405.0)
        update { state.value = stateFor(FreeTab.TETHER, at = basis + 1.hours) }
        openTrial()
        check(message, pickers())
        val wired = codes.zip(names).zip(listOf("1401", "1402", "1403", "1404", "1405")).map { (pair, value) ->
            val (code, name) = pair
            pressInSheet(FreeSourcePreviewTags.source(code), message)
            quote() == "현재 $name 시세: ${value}원" && price() == value && header() == name && only(code)
        }
        check(message, wired.size == 5 && wired.all { it })
    }

    @Test fun D04_openDraftSurvivesUpdates() {
        showTether()
        openTrial()
        val message = "premise: 갱신 전 초안 설정"
        pressInSheet(FreeSourcePreviewTags.source("bithumb"), message)
        pressInSheet(FreeSourcePreviewTags.CONDITION, message)
        compose.onNode(inSheet(FreeSourcePreviewTags.THRESHOLD), useUnmergedTree = true).performTextReplacement("1500")
        compose.waitForIdle()
        closeKeyboard()
        openMenu(message)
        chooseRepeat(FreeSourcePreviewTags.repeat(300), message)
        fun same() = sheetOpen() && count(FreeSourcePreviewTags.THRESHOLD) == 1 && count(FreeSourcePreviewTags.QUOTE) == 1 &&
            count(FreeSourcePreviewTags.CONDITION) == 1 && count(FreeSourcePreviewTags.RANGE) == 1 &&
            textOf(FreeSourcePreviewTags.RANGE) == "설정 가능: 720 ~ 2150원" && textOf(FreeSourcePreviewTags.THRESHOLD) == "1500" &&
            textOf(FreeSourcePreviewTags.QUOTE) == "현재 빗썸 시세: 1431원" && textOf(FreeSourcePreviewTags.HEADER) == "빗썸" &&
            textOf(FreeSourcePreviewTags.CONDITION) == "△이상" && modalTexts().contains("조건 충족 동안 5분마다 발송") &&
            textOf(FreeSourcePreviewTags.REPEAT_BUTTON) == "5분" &&
            textOf(FreeSourcePreviewTags.BANNER_REPEAT) == "조건이 충족되는 동안 5분마다 반복 발송됩니다" && menuClosed()
        check(message, same())
        update { state.value = stateFor(FreeTab.TETHER, GraphPeriod.entries.first { it != FreeSnapshotUiState.DEFAULT_PERIOD }) }
        check("열린 입력과 시세 고정", same())
        tetherQuotes = mapOf("upbit" to 1500.0, "bithumb" to 1499.0)
        update { state.value = stateFor(FreeTab.TETHER, at = basis + 1.hours) }
        check("열린 입력과 시세 고정", same())
        tetherPreferences = mapOf(RateRowList.TETHER_EXCHANGES to RateRowPreference(hidden = setOf("bithumb")))
        update { state.value = stateFor(FreeTab.TETHER, at = basis + 1.hours) }
        check("열린 입력과 시세 고정", same())
        tetherFreshness = FreeSnapshotFreshness.UNAVAILABLE
        update { state.value = stateFor(FreeTab.TETHER, at = basis + 1.hours) }
        check("열린 입력과 시세 고정", same())
        closeBy()
        tetherFreshness = FreeSnapshotFreshness.FRESH
        update { state.value = stateFor(FreeTab.TETHER, at = basis + 2.hours) }
        openTrial("열린 입력과 시세 고정")
        val fresh = textOf(FreeSourcePreviewTags.THRESHOLD) == "1500" && textOf(FreeSourcePreviewTags.QUOTE) == "현재 업비트 시세: 1500원" &&
            textOf(FreeSourcePreviewTags.CONDITION) == "▽이하" && modalTexts().contains("조건 충족 시 1회만 발송") &&
            textOf(FreeSourcePreviewTags.REPEAT_BUTTON) == "한번만" &&
            textOf(FreeSourcePreviewTags.BANNER_REPEAT) == "알림은 1회 발송 후 자동으로 꺼집니다"
        check("열린 입력과 시세 고정", fresh)
    }

    @Test fun D05_missingQuoteStillAllowsTrial() {
        showTether()
        for (waiting in listOf(true, false)) {
        if (waiting) update { state.value = FreeSnapshotUiState(uid = "u1", selectedTab = FreeTab.TETHER) }
        else {
            tetherFreshness = FreeSnapshotFreshness.UNAVAILABLE
            update { state.value = stateFor(FreeTab.TETHER) }
        }
        paywalls = 0
        openTrial("무시세 체험 가능")
        val blank = textOf(FreeSourcePreviewTags.THRESHOLD) == "" && textOf(FreeSourcePreviewTags.QUOTE) == "현재 시세를 확인할 수 없습니다" &&
            count(FreeSourcePreviewTags.RANGE) == 0
        tap(FreeSourcePreviewTags.source("gopax"))
        compose.onNodeWithTag(FreeSourcePreviewTags.THRESHOLD, useUnmergedTree = true).performTextReplacement("1400")
        compose.waitForIdle()
        closeKeyboard()
        val typed = textOf(FreeSourcePreviewTags.THRESHOLD) == "1400"
        tap(SubscribeCTATags.BUTTON)
        compose.waitUntil(5_000) { paywalls == 1 }
        compose.waitForIdle()
        openTrial("무시세 체험 가능")
        val again = textOf(FreeSourcePreviewTags.THRESHOLD) == ""
        check("무시세 체험 가능", blank && typed && paywalls == 1 && again)
        closeBy()
        }
    }

    /**
     * The teaser's flag belongs to the page: scrolled out of the list and back it is still open, and so after the rows change; the
     * page disposed and mounted again, or a save-and-restore, collapse it. 테더 left for another tab and taken back is not here:
     * the pager going onto 테더 prefetches 뉴스, whose view model needs a Hilt activity this rig does not have.
     */
    @Test fun D06_expansionBelongsToPage() {
        val restoration = StateRestorationTester(compose)
        state.value = stateFor(FreeTab.TETHER)
        // A short screen, so that the section really leaves the list when it scrolls to the top: on the rig's full screen the
        // page since U3 (the graph in one card) is short enough to keep it composed there.
        restoration.setContent(screen(Modifier.height(480.dp)))
        compose.waitForIdle()
        scrollTo(FreeSourcePreviewTags.SECTION)
        tapInList(FreeSourcePreviewTags.TOGGLE)
        val open = count(FreeSourcePreviewTags.OPEN) == 1
        list().performScrollToIndex(0)
        compose.waitForIdle()
        var tries = 0
        while (count(FreeSourcePreviewTags.SECTION) > 0 && tries < 3) {
            // Read off the main thread: the action's block runs on it, where a lookup cannot wait for idle.
            val activeList = list()
            val height = activeList.fetchSemanticsNode().boundsInRoot.height
            activeList.performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, -height) }
            compose.waitForIdle()
            tries++
        }
        if (count(FreeSourcePreviewTags.SECTION) != 0) throw AssertionError("premise: section item 이 목록에서 폐기됐다")
        scrollTo(FreeSourcePreviewTags.SECTION)
        val keptAfterScroll = count(FreeSourcePreviewTags.OPEN) == 1
        tetherQuotes = mapOf("upbit" to 1432.5)
        update { state.value = stateFor(FreeTab.TETHER, at = basis + 1.hours) }
        scrollTo(FreeSourcePreviewTags.SECTION)
        val keptOnRows = count(FreeSourcePreviewTags.OPEN) == 1
        update { mounted.value = false }
        if (count(FreeSourcePreviewTags.SECTION) != 0) throw AssertionError("premise: 페이지가 폐기됐다")
        update { mounted.value = true }
        val collapsedAfterRemount = scrollTo(FreeSourcePreviewTags.SECTION) && count(FreeSourcePreviewTags.SECTION) == 1 &&
            count(FreeSourcePreviewTags.OPEN) == 0
        check("페이지 수명의 펼침 상태", collapsedAfterRemount)
        tapInList(FreeSourcePreviewTags.TOGGLE)
        if (count(FreeSourcePreviewTags.OPEN) != 1) throw AssertionError("premise: 다시 펼쳤다")
        restoration.emulateSavedInstanceStateRestore()
        compose.waitForIdle()
        val collapsedAfterRestore = scrollTo(FreeSourcePreviewTags.SECTION) && count(FreeSourcePreviewTags.SECTION) == 1 &&
            count(FreeSourcePreviewTags.OPEN) == 0
        check("페이지 수명의 펼침 상태", open && keptAfterScroll && keptOnRows && collapsedAfterRemount && collapsedAfterRestore)
    }

    /** What D07 compares at each point: the permission UI, the permission, the posted notifications by identity, the store files. */
    private data class Observation(val prompt: Boolean, val permission: Int, val posted: Set<String>, val stores: Map<String, String>)

    @Test fun D07_closePathsDiscardWithoutEffects() {
        val message = "닫기 경로의 폐기와 무발송"
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
        val manager = context.getSystemService(NotificationManager::class.java)
        val permissionBefore = permissionState(context)
        if (Build.VERSION.SDK_INT >= 33 && permissionBefore != PackageManager.PERMISSION_DENIED)
            throw AssertionError("premise: POST_NOTIFICATIONS 미허용")
        fun posted(): Set<String> = manager.activeNotifications.map { "${it.id}|${it.tag}|${it.key}" }.toSet()
        fun observe(point: String): Observation {
            val now = Observation(promptShown(device), permissionState(context), posted(), stores(context))
            // One short line per point (a logcat line is cut near 4 KB): the store files as their count and one digest.
            val digest = MessageDigest.getInstance("SHA-256").digest(now.stores.toSortedMap().entries.joinToString("\n") { "${it.key}=${it.value}" }
                .toByteArray()).joinToString("") { "%02x".format(it) }
            Log.i("S87D07", "point=$point api=${Build.VERSION.SDK_INT} prompt=${now.prompt} " +
                "permission=${if (Build.VERSION.SDK_INT >= 33) now.permission.toString() else "constant<33"} posted=${now.posted.sorted()} " +
                "files=${now.stores.size} storesDigest=$digest")
            now.stores.toSortedMap().forEach { (path, hash) ->
                val record = if (point == "start") "file $path $hash" else "snapshot=$point file=$path sha256=$hash"
                Log.i("S87D07", record)
            }
            return now
        }
        val start = observe("start")
        if (start.prompt) throw AssertionError("premise: 시작 시 권한 UI 없음")
        showTether()
        val discards = mutableListOf<Boolean>()
        for (way in listOf("close", "back", "scrim", "swipe")) {
            openTrial()
            if (sheetNode(FreeSourcePreviewTags.THRESHOLD, message).config.getOrNull(SemanticsActions.SetText) == null) throw AssertionError(message)
            compose.onNode(inSheet(FreeSourcePreviewTags.THRESHOLD), useUnmergedTree = true).performTextReplacement("1999")
            compose.waitForIdle()
            closeKeyboard()
            if (sheetEditable(FreeSourcePreviewTags.THRESHOLD, message) != "1999") throw AssertionError(message)
            when (way) {
                "close" -> closeBy()
                "back" -> { Espresso.pressBack(); compose.waitUntil(5_000) { !sheetOpen() } }
                "scrim" -> { tapScrim(); compose.waitUntil(5_000) { !sheetOpen() } }
                "swipe" -> {
                    compose.onNodeWithTag(FreeSourcePreviewTags.SHEET, useUnmergedTree = true).performTouchInput { swipeDown() }
                    compose.waitUntil(5_000) { !sheetOpen() }
                }
            }
            discards += observe("after $way") == start
            openTrial(message)
            discards += sheetEditable(FreeSourcePreviewTags.THRESHOLD, message) == "1433" && paywalls == 0
            closeBy()
        }
        openTrial()
        tap(SubscribeCTATags.BUTTON)
        compose.waitUntil(5_000) { paywalls == 1 }
        compose.waitForIdle()
        val afterCta = observe("after cta")
        check(message, discards.size == 8 && discards.all { it } && paywalls == 1 && afterCta == start)
    }

    /**
     * Each exchange cell draws its own logo (UI polish ① and r2b: a cell that falls back to a monogram fails). The logo is read by
     * its accessibility name, so its pixels are what show it is there: the selected cell is captured and the square around its
     * centre, where `SourceAlertGrid` puts a logo 0.68 of the cell's side and scales the selected one by 1.05, is compared with the
     * centre of every exchange's logo. An unselected cell greys its logo, so each cell is judged once selected; the capture is
     * retried briefly while the press ripple fades and the scale settles.
     */
    @Test fun D08_selectedCardShowsItsLogo() {
        showTether()
        openTrial()
        val message = "선택한 거래소 카드의 로고"
        val codes = listOf("upbit", "bithumb", "coinone", "korbit", "gopax")
        val resources = InstrumentationRegistry.getInstrumentation().targetContext.resources
        val logos = codes.associateWith { SourceLogoPixels.logoMean(resources, it) }
        val seen = codes.map { code ->
            val tag = FreeSourcePreviewTags.source(code)
            pressInSheet(tag, message)
            fun ranked(): List<Pair<String, Float>> {
                val cell = sheetNode(tag, message)
                if (cell.config.getOrNull(SemanticsProperties.Selected) != true) throw AssertionError("$message: $code 선택")
                val image = compose.onNode(inSheet(tag), useUnmergedTree = true).captureToImage()
                val side = cell.size.width * 0.68f * 1.05f * SourceLogoPixels.CENTRE
                return SourceLogoPixels.ranked(SourceLogoPixels.regionMean(image, image.width / 2f, image.height / 2f, side), logos)
            }
            var last = ranked()
            try {
                compose.waitUntil(3_000) { last = ranked(); SourceLogoPixels.shows(code, last) }
            } catch (_: androidx.compose.ui.test.ComposeTimeoutException) { }
            Log.i("S87D08", "$code ${SourceLogoPixels.report(last)}")
            code to SourceLogoPixels.shows(code, last)
        }
        check("$message $seen", seen.all { it.second })
    }

    private fun promptShown(device: UiDevice): Boolean =
        device.findObject(By.pkg("com.google.android.permissioncontroller")) != null ||
            device.findObject(By.pkg("com.android.permissioncontroller")) != null

    private fun permissionState(context: Context): Int =
        if (Build.VERSION.SDK_INT >= 33) context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) else PackageManager.PERMISSION_GRANTED
}
