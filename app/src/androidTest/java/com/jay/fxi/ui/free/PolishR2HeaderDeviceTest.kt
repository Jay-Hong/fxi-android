package com.jay.fxi.ui.free

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.jay.fxi.data.auth.AuthIdentityFence
import com.jay.fxi.data.graph.GraphSelectionBinding
import com.jay.fxi.data.free.FreeSnapshotEntry
import com.jay.fxi.data.free.FreeSnapshotFreshness
import com.jay.fxi.data.free.FreeSnapshotKey
import com.jay.fxi.data.free.FreeSnapshotReadState
import com.jay.fxi.data.local.GraphSelectionAudience
import com.jay.fxi.data.local.GraphSelectionKey
import com.jay.fxi.data.remote.OwnedTopicFocus
import com.jay.fxi.data.remote.TopicConnectionDisplay
import com.jay.fxi.data.remote.TopicDisplayOwner
import com.jay.fxi.data.remote.TopicDisplayState
import com.jay.fxi.data.remote.TopicGrantToken
import com.jay.fxi.data.remote.TopicSessionFence
import com.jay.fxi.data.remote.TopicUseLifetime
import com.jay.fxi.domain.model.ExchangeRate
import com.jay.fxi.domain.model.FreeGraph
import com.jay.fxi.domain.model.FreeGraphPoint
import com.jay.fxi.domain.model.FreeGraphSeries
import com.jay.fxi.domain.model.FreeRate
import com.jay.fxi.domain.model.FreeSnapshot
import com.jay.fxi.domain.model.FreeTab
import com.jay.fxi.domain.model.GraphPeriod
import com.jay.fxi.domain.model.SourceRate
import com.jay.fxi.domain.model.TopicDollarIndex
import com.jay.fxi.domain.model.TopicQuote
import com.jay.fxi.domain.model.TopicRates
import com.jay.fxi.ui.graph.GraphSeriesStyles
import com.jay.fxi.ui.premium.PremiumTopicPresenter
import com.jay.fxi.ui.premium.PremiumTopicScreenState
import com.jay.fxi.ui.premium.graph.GraphV2HeaderAction
import com.jay.fxi.ui.premium.graph.GraphV2SelectionStatus
import com.jay.fxi.ui.premium.graph.GraphV2SeriesToggle
import com.jay.fxi.ui.premium.graph.GraphV2Surface
import com.jay.fxi.ui.premium.graph.GraphV2ToggleHeader
import com.jay.fxi.ui.premium.graph.GraphV2UiToken
import com.jay.fxi.ui.premium.view.PremiumTopicScreen
import com.jay.fxi.ui.premium.view.PremiumTopicTags
import com.jay.fxi.ui.theme.FXiTheme
import kotlin.math.abs
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlinx.datetime.Instant
import org.junit.Rule
import org.junit.Test

/**
 * UI polish r2 (S10-25) on the real screens inside [FXiTheme], so every text that sets no style of its own inherits the app's
 * bodyLarge (16sp on a 24sp line, 0.5sp tracking) exactly as on the phone.
 *
 * H01 (U1, iOS `HStack(alignment: .firstTextBaseline)`): on the free USD and tether tabs, the header's time and the first line
 * on its right share a first baseline to within a pixel; the two right lines stand 4dp apart, each no taller than its own font's line ([ownLine]); and the
 * 업데이트 지연 badge, when shown, is no taller than its own either. At 320dp and 600dp, text 1.0× and 1.1× (the cap of [FXiTheme]), with
 * and without the badge — the badge wrapped under the time at 320dp and beside it at 600dp (both premises).
 *
 * C01 (U2, iOS `.caption2` in `SourceToggleButton`): each series switch of the free and the paid chart is its name with exactly
 * 8dp beside and 4dp above and below, the name no taller than its own font's line; a touch 2px inside the facing edges of two
 * neighbouring switches toggles the one touched and only it. The paid switches are the paid chart's own header
 * ([GraphV2ToggleHeader], tri-state), shown alone.
 *
 * S01 (U7, iOS `SettingsButton`): the settings button of the free and the paid screen draws its image at 20dp, keeps a touch
 * target of at least 48dp (the semantics bounds are the 40dp button; the touch bounds the minimum target), and opens settings.
 */
class PolishR2HeaderDeviceTest {

    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    /** 10:30 in Seoul. */
    private val basis = Instant.parse("2026-11-23T01:30:00Z")
    private val toggled = mutableListOf<String>()
    private var settingsOpened = 0

    private val switches = listOf(
        FreeSeriesToggle("investing.usd", "인베스팅", true),
        FreeSeriesToggle("kb.usd", "국민은행", false),
        FreeSeriesToggle("hana.usd", "하나은행", true)
    )

    private fun freeState(delayed: Boolean, tab: FreeTab): FreeSnapshotUiState {
        val tether = tab == FreeTab.TETHER
        val snapshot = FreeSnapshot(
            tab = if (tether) "tether" else "usd", period = GraphPeriod.ONE_DAY, asOf = basis, generatedAt = basis + 7.minutes,
            refreshNotBefore = basis + 48.hours,
            rate = if (tether) FreeRate.Grouped("usdt-krw", listOf(SourceRate("upbit", "usdt-krw", 1402.0, basis - 1.hours),
                SourceRate("bithumb", "usdt-krw", 1390.0, basis - 1.hours)), listOf(ExchangeRate("usd-krw", "hana", 1400.0, basis - 1.hours)), null)
            else FreeRate.Flat("usd-krw", listOf(ExchangeRate("usd-krw", "kb", 1400.0, basis - 1.hours))),
            graph = FreeGraph(null, listOf(FreeGraphSeries(if (tether) "bithumb.usdt-krw" else "investing.usd",
                listOf(FreeGraphPoint(basis - 2.hours, 1.0, null, null), FreeGraphPoint(basis, 2.0, null, null)))))
        )
        val read = FreeSnapshotReadState("u1", mapOf(FreeSnapshotKey(snapshot.tab, snapshot.period) to
            FreeSnapshotEntry(snapshot, FreeSnapshotFreshness.FRESH)))
        return FreeSnapshotUiState.from("u1", tab, GraphPeriod.ONE_DAY, read, emptySet())
            .copy(tableDelayed = delayed, seriesToggles = switches)
    }

    private val paidToggles = listOf("investing.usd" to true, "kb.usd" to false, "hana.usd" to true).map { (id, selected) ->
        GraphV2SeriesToggle(id, GraphSeriesStyles.of(id, id), selected, true, "krw")
    }

    private val paidToken: GraphV2UiToken by lazy {
        val a = AuthIdentityFence("u1", 1L)
        GraphV2UiToken(TopicDisplayOwner(a, 1L), TopicSessionFence(a, "e1", TopicGrantToken(7L)), TopicUseLifetime(TopicGrantToken(7L), 3L),
            GraphSelectionBinding(a, GraphSelectionKey("u1", GraphSelectionAudience.PREMIUM, "usd"), 1L), "usd", GraphPeriod.ONE_DAY, 1L,
            GraphV2Surface.INLINE, 0L)
    }

    private val premium: PremiumTopicScreenState by lazy {
        val owner = TopicDisplayOwner(AuthIdentityFence("A", 1L), 1L)
        val t = Instant.parse("2026-10-01T01:00:00Z")
        val rates = TopicRates(dollarIndex = TopicDollarIndex(98.5, t, "investing"))
            .merge(listOf(TopicQuote("kb", "usd-krw", 1390.0, t), TopicQuote("hana", "usd-krw", 1391.0, t)))
        PremiumTopicScreenState(PremiumTopicPresenter.present(TopicDisplayState(owner, rates, false, TopicConnectionDisplay.OPEN),
            OwnedTopicFocus(owner.identity, FreeTab.USD), owner.identity), null, null)
    }

    /** What is on screen. The rule takes content once per test, so each case changes this instead. */
    private data class Shown(
        val width: Int,
        val scale: Float,
        val delayed: Boolean = false,
        val premium: Boolean = false,
        val tab: FreeTab = FreeTab.USD,
        val paidChips: Boolean = false
    )
    private var shown by mutableStateOf<Shown?>(null)

    private fun show(value: Shown) {
        val first = shown == null
        shown = value
        if (first) compose.setContent { shown?.let { Screen(it) } }
        compose.waitForIdle()
    }

    @Composable
    private fun Screen(s: Shown) {
        CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, s.scale)) {
            // Unbounded from the top start: the emulator's window is narrower than 600dp, and a plain size would shrink to it.
            Box(Modifier.wrapContentSize(Alignment.TopStart, unbounded = true).size(s.width.dp, 640.dp).testTag(HOST)) {
                FXiTheme {
                    if (s.paidChips) GraphV2ToggleHeader(
                        toggles = paidToggles,
                        isTether = false,
                        selectionStatus = GraphV2SelectionStatus.READY,
                        token = paidToken,
                        action = GraphV2HeaderAction.EXPAND,
                        onToggle = { _, id -> toggled += id },
                        onAction = {}
                    ) else if (s.premium) PremiumTopicScreen(
                        state = premium,
                        onUserTabSelected = { _, _ -> },
                        onRetryConnection = {},
                        onRetryTopics = { _, _ -> },
                        onApplyRows = { _, _, _, _, _, _ -> },
                        onOpenSettings = { settingsOpened += 1 },
                        newsContent = { Text("뉴스") }
                    ) else key(s.tab) {
                        // A fresh screen per tab opens on it: paging from USD to tether would also compose the news page
                        // beside it, whose view model needs a Hilt activity this test does not have.
                        FreeSnapshotScreen(
                            state = freeState(s.delayed, s.tab),
                            onSelectTab = {},
                            onSelectPeriod = {},
                            onToggleSeries = { toggled += it },
                            onApplyRowPreference = { _, _, _, _ -> },
                            onOpenSettings = { settingsOpened += 1 },
                            onSubscribe = {}
                        )
                    }
                }
            }
        }
    }

    private fun check(message: String, ok: Boolean) {
        if (!ok) throw AssertionError(message)
    }

    private fun px(dp: Float) = with(compose.density) { dp.dp.toPx() }
    private fun spPx(sp: Float, fontScale: Float) = sp * fontScale * compose.density.density

    /**
     * The tallest a one-line text of [fontSp] may stand: 1.5× its size. A Hangul line is the font's own height, about 1.45× the
     * size (measured on Pixel 3a: 12sp → 48px, 11sp → 44px at 2.75), whatever smaller line height is asked; bodyLarge's
     * inherited 24sp line — 66px there — is well above it, so this fails exactly when a text inherits it again.
     */
    private fun ownLine(fontSp: Float, fontScale: Float) = spPx(fontSp * 1.5f, fontScale) + 1f

    /** The one placed node with a size that [matcher] picks. */
    private fun node(matcher: SemanticsMatcher, what: String, merged: Boolean = false): SemanticsNode {
        val nodes = compose.onAllNodes(matcher, useUnmergedTree = !merged).fetchSemanticsNodes().filter {
            it.layoutInfo.isPlaced && it.size.width > 0 && it.size.height > 0
        }
        check("premise: $what 하나 ${nodes.map { it.boundsInRoot }}", nodes.size == 1)
        return nodes.single()
    }

    private fun layout(node: SemanticsNode): TextLayoutResult {
        val results = mutableListOf<TextLayoutResult>()
        check("premise: 글자 배치 결과", node.config[SemanticsActions.GetTextLayoutResult].action?.invoke(results) == true)
        return results.single()
    }

    private fun top(node: SemanticsNode) = node.positionInRoot.y
    private fun bottom(node: SemanticsNode) = node.positionInRoot.y + node.size.height
    private fun baseline(node: SemanticsNode) = top(node) + layout(node).firstBaseline

    @Test fun H01_theHeaderSharesAFirstBaselineAndKeepsItsLinesTight() {
        val inHeader = hasAnyAncestor(hasTestTag(FreeSnapshotTags.HEADER))
        for (tab in listOf(FreeTab.USD, FreeTab.TETHER)) for (width in listOf(320, 600)) for (scale in listOf(1.0f, 1.1f))
        for (delayed in listOf(false, true)) {
            val at = "$tab ${width}dp ${scale}× 지연=$delayed"
            show(Shown(width, scale, delayed, tab = tab))
            val time = node(hasText("오전 10시 30분 기준") and inHeader, "머리글 시각 ($at)")
            val first = node(hasText("- 매시 30분 갱신") and inHeader, "오른쪽 첫 줄 ($at)")
            val notice = if (tab == FreeTab.TETHER) "- 실시간 시세와 알림은 구독 시 제공" else "- 실시간 환율과 알림은 구독 시 제공"
            val second = node(hasText(notice) and inHeader, "오른쪽 둘째 줄 ($at)")
            check("시각과 오른쪽 첫 줄의 첫 기준선이 1px 안 ($at) ${baseline(time)} ${baseline(first)}",
                abs(baseline(time) - baseline(first)) <= 1f)
            val gap = top(second) - bottom(first)
            check("오른쪽 두 줄 사이 4dp ($at) $gap", abs(gap - px(4f)) <= 1f)
            for (line in listOf(first, second))
                check("오른쪽 줄이 제 글꼴 높이를 넘지 않는다 ($at) ${line.size.height}", line.size.height <= ownLine(12f, scale))
            if (delayed) {
                val badge = node(hasText("업데이트 지연") and inHeader, "지연 표시 ($at)")
                check("지연 표시가 제 글꼴 높이를 넘지 않는다 ($at) ${badge.size.height}", badge.size.height <= ownLine(11f, scale))
                val wrapped = top(badge) >= bottom(time) - 1f
                check("premise: 320dp에서는 시각 아래로, 600dp에서는 옆에 ($at) wrapped=$wrapped 시각 ${time.boundsInRoot} 표시 ${badge.boundsInRoot} " +
                    "오른쪽 ${first.boundsInRoot} ${second.boundsInRoot} 머리글 ${node(hasTestTag(FreeSnapshotTags.HEADER), "머리글").boundsInRoot}",
                    wrapped == (width == 320))
            }
        }
    }

    @Test fun C01_aSeriesSwitchHugsItsNameAndATouchTogglesOnlyItself() {
        val toggleable = SemanticsMatcher.keyIsDefined(SemanticsProperties.ToggleableState)
        for (paid in listOf(false, true)) for (scale in listOf(1.0f, 1.1f)) {
            val at = "${if (paid) "유료" else "무료"} $scale×"
            show(Shown(360, scale, paidChips = paid))
            val shownSwitches = if (paid) paidToggles.map { it.seriesId to it.style.label } else switches.map { it.seriesId to it.label }
            val chips = shownSwitches.map { (id, label) ->
                val chip = node(hasText(label) and toggleable, "$label 스위치 ($at)", merged = true)
                val name = node(hasText(label) and hasAnyAncestor(toggleable), "$label 이름 ($at)")
                // Polish r3: 10sp inside 6 by 3dp (was 11sp inside 8 by 4), smaller and closer to its edge as the user asked.
                check("$label: 좌우 6dp씩 ($at) ${chip.size.width} ${name.size.width}",
                    abs(chip.size.width - name.size.width - px(12f)) <= 1f)
                check("$label: 위아래 3dp씩 ($at) ${chip.size.height} ${name.size.height}",
                    abs(chip.size.height - name.size.height - px(6f)) <= 1f)
                check("$label: 이름이 제 글꼴 높이를 넘지 않는다 ($at) ${name.size.height}",
                    name.size.height <= ownLine(10f, scale))
                id to chip
            }
            // The two leftmost of the first row: each chart orders its switches its own way (the paid one by priority).
            val (leftEntry, rightEntry) = chips.sortedWith(compareBy({ top(it.second) }, { it.second.boundsInRoot.left })).take(2)
            val (left, right) = leftEntry.second to rightEntry.second
            check("premise: 첫 두 스위치가 한 줄에 나란히 ($at) ${left.boundsInRoot} ${right.boundsInRoot}",
                abs(top(left) - top(right)) <= 1f && left.boundsInRoot.right <= right.boundsInRoot.left)
            val y = left.boundsInRoot.center.y
            toggled.clear()
            compose.onRoot(useUnmergedTree = true).performTouchInput { click(Offset(left.boundsInRoot.right - 2f, y)) }
            compose.waitForIdle()
            check("왼쪽 스위치의 오른쪽 끝 안쪽을 누르면 그 스위치만 ($at) $toggled", toggled == listOf(leftEntry.first))
            toggled.clear()
            compose.onRoot(useUnmergedTree = true).performTouchInput { click(Offset(right.boundsInRoot.left + 2f, y)) }
            compose.waitForIdle()
            check("오른쪽 스위치의 왼쪽 끝 안쪽을 누르면 그 스위치만 ($at) $toggled", toggled == listOf(rightEntry.first))
        }
    }

    @Test fun S01_theSettingsButtonDrawsTheIosImageAt20dpAndOpensSettings() {
        show(Shown(360, 1.0f))
        assertSettings(FreeSnapshotTags.SETTINGS, "무료")
        show(Shown(360, 1.0f, premium = true))
        assertSettings(PremiumTopicTags.SETTINGS, "유료")
    }

    private fun assertSettings(tag: String, screen: String) {
        val button = node(hasTestTag(tag), "$screen 설정 버튼", merged = true)
        val image = node(hasContentDescription("설정") and hasAnyAncestor(hasTestTag(tag)), "$screen 설정 그림")
        check("$screen: 그림 20dp ${image.size}", abs(image.size.width - px(20f)) <= 1f && abs(image.size.height - px(20f)) <= 1f)
        val touch = button.touchBoundsInRoot
        check("$screen: 누를 곳 48dp 이상 $touch", touch.width >= px(48f) - 1f && touch.height >= px(48f) - 1f)
        val before = settingsOpened
        compose.onNodeWithTag(tag).performClick()
        compose.waitForIdle()
        check("$screen: 설정을 연다", settingsOpened == before + 1)
    }

    private companion object {
        const val HOST = "polish-r2-host"
    }
}
