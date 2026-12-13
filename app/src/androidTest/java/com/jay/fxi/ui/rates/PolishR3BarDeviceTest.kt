package com.jay.fxi.ui.rates

import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.jay.fxi.ui.rates.view.RATE_BAR_TAG
import com.jay.fxi.ui.rates.view.RATE_DIFF_TAG
import com.jay.fxi.ui.rates.view.RateBarRow
import com.jay.fxi.ui.theme.FXiTheme
import com.jay.fxi.ui.theme.RateLayoutMetrics
import kotlin.math.abs
import kotlinx.datetime.Instant
import org.junit.Rule
import org.junit.Test

/**
 * Polish r3, the rate bars as the user's phone draws them — a 360dp window (1080px at density 480) at the system's 1.15×, which
 * [FXiTheme] caps at 1.1× — and as a 392.7dp one (440dpi) at 1.0× and 1.1×, each in the free list's 20dp margins:
 * B01 — under 375dp the compact tier reaches the row (a 38dp bar), from 375dp the phone's (42dp);
 * B02 — every figure is one line, whole to its last character, not overflowing, at `0.80..1.00` of its size, and its line ends
 *       12dp before the bar's end, the shortest bar (exactly the minimum width) included — `1325.24` and `1327.50`, whose last
 *       `0` matters too;
 * B03 — a figure wider than the shortest bar's room shrinks below its size, inside `0.80..1.00`, whole and right-aligned, and
 *       the same figure on the longest bar keeps its size. A five-digit `10325.24` makes the room certainly too small: a
 *       four-digit one is within a pixel of the room on some windows, so whether it shrinks there depends on the font;
 * B04 — the reference's name is two below the difference (compact 11 and 13, phone 13 and 15), whether the reference is the
 *       longest bar or the shortest;
 * B05 — a reference name too wide for the difference column, `디지털엑스` (S10-28), stays one line and whole to its fifth
 *       character, inside the column, at `0.80..1.00` of the name's size: below it on the user's phone when it is the longest
 *       bar, where the column is at its minimum and the line breaker used to cut it to `디지털엑`, and at its size when it is
 *       the shortest. B04's `인베스팅` keeps its size.
 */
class PolishR3BarDeviceTest {
    @get:Rule val compose = createComposeRule()

    private val at = Instant.parse("2026-12-12T04:30:00Z")

    private data class Shown(val width: Float, val density: Float, val scale: Float, val quotes: List<RateQuote>) {
        override fun toString() = "${width}dp ${density}× 글자 ${scale}× ${quotes.map { it.value }}"
    }

    private var shown by mutableStateOf<Shown?>(null)
    private var started = false
    private var metrics: RateLayoutMetrics? = null

    private fun show(value: Shown) {
        shown = value
        if (!started) {
            started = true
            compose.setContent { Host() }
        }
        compose.waitForIdle()
    }

    @Composable
    private fun Host() {
        val s = shown ?: return
        key(s) {
            CompositionLocalProvider(LocalDensity provides Density(s.density, s.scale)) {
                FXiTheme {
                    BoxWithConstraints(Modifier.requiredSize(s.width.dp, 600.dp)) {
                        // As the free screen measures it: on the whole window, then a list with 20dp margins.
                        val m = RateLayoutMetrics.fromWindow(maxWidth, maxHeight).also { metrics = it }
                        val view = RateRowPresenter
                            .present(RateScale(listOf(RateQuoteGroup("은행별 환율", "usd-krw", s.quotes))))
                            .single()
                        Column(Modifier.padding(horizontal = 20.dp)) {
                            view.rows.forEach { RateBarRow(it, view.domain, metrics = m) }
                        }
                    }
                }
            }
        }
    }

    private fun quotes(vararg pairs: Pair<String, Double>) = pairs.map { (id, value) ->
        RateQuote(id, LABELS.getValue(id), value, at)
    }

    /** The reference (the first) longest and an ordinary row shortest, `1325.24` on the shortest. */
    private val longestReference = quotes("investing" to 1340.0, "hana" to 1331.1, "kb" to 1325.24)

    /** As above with `1327.50` on the shortest. */
    private val trailingZero = quotes("investing" to 1335.0, "kb" to 1330.0, "hana" to 1327.5)

    /** The reference shortest and `1325.24` on the longest. */
    private val shortestReference = quotes("investing" to 1300.0, "hana" to 1312.4, "kb" to 1325.24)

    /** B05: `디지털엑스` the reference on the longest bar, and then on the shortest. */
    private val digitalXLongest = quotes("korbit" to 1340.0, "hana" to 1331.1, "kb" to 1325.24)
    private val digitalXShortest = quotes("korbit" to 1300.0, "hana" to 1312.4, "kb" to 1325.24)

    /** B03: `10325.24` on the shortest bar, and then on the longest. */
    private val wideOnShortest = quotes("investing" to 10340.0, "hana" to 10331.1, "kb" to 10325.24)
    private val wideOnLongest = quotes("investing" to 10300.0, "hana" to 10312.4, "kb" to 10325.24)

    private val phone = Triple(360f, 3.0f, 1.15f)
    private val windows = listOf(phone, Triple(360f, 3.0f, 1.0f), Triple(392.7f, 2.75f, 1.0f), Triple(392.7f, 2.75f, 1.1f))

    private fun check(message: String, ok: Boolean) {
        if (!ok) throw AssertionError(message)
    }

    private fun Shown.px(dp: Float) = dp * density

    private fun layout(node: SemanticsNode): TextLayoutResult {
        val results = mutableListOf<TextLayoutResult>()
        check("premise: 글자 배치 결과", node.config[SemanticsActions.GetTextLayoutResult].action?.invoke(results) == true)
        return results.single()
    }

    private fun node(matcher: SemanticsMatcher, what: String): SemanticsNode {
        val nodes = compose.onAllNodes(matcher, useUnmergedTree = true).fetchSemanticsNodes()
        check("premise: $what 하나 ${nodes.size}", nodes.size == 1)
        return nodes.single()
    }

    private fun bars() = compose.onAllNodes(hasTestTag(RATE_BAR_TAG), useUnmergedTree = true).fetchSemanticsNodes()

    /** The figure's scale: the size it is drawn at over the tier's figure size. */
    private fun figureScale(layout: TextLayoutResult, m: RateLayoutMetrics) =
        layout.layoutInput.style.fontSize.value / m.rateValueFontSize.value

    /** B02: whole, one line, not overflowing, in `0.80..1.00`, its line ending 12dp before the bar's end. Returns its scale. */
    private fun assertFigure(s: Shown, m: RateLayoutMetrics, index: Int, value: Double): Float {
        val text = RateDisplay.format(value)
        val at = "$s $text"
        val figure = node(hasText(text), "숫자 $text")
        val l = layout(figure)
        check("한 줄 ($at) ${l.lineCount}", l.lineCount == 1)
        check("끝 글자까지 ($at) ${l.getLineEnd(0)}", l.getLineEnd(0) == text.length)
        check("넘치지 않는다 ($at) ${l.size} ${l.multiParagraph.width}", !l.hasVisualOverflow)
        val scale = figureScale(l, m)
        check("배율 0.80..1.00 ($at) $scale", scale >= RateFigureFit.MIN_SCALE - 1e-4f && scale <= 1f + 1e-4f)
        val bar = bars()[index].boundsInRoot
        val lineRight = figure.boundsInRoot.left + l.getLineRight(0)
        val expected = bar.right - s.px(12f)
        check("막대 끝에서 12dp 안쪽에 오른쪽 정렬 ($at) 줄 끝 $lineRight 기대 $expected 막대 $bar",
            abs(lineRight - expected) <= 1f)
        return scale
    }

    private fun showAndCheck(window: Triple<Float, Float, Float>, quotes: List<RateQuote>): Pair<Shown, RateLayoutMetrics> {
        val s = Shown(window.first, window.second, window.third, quotes)
        show(s)
        val m = checkNotNull(metrics)
        // B01: the tier the window picks reaches the row.
        val tier = if (s.width < 375f) RateLayoutMetrics.Compact else RateLayoutMetrics.Phone
        check("premise: 폭 구간 ($s) ${m.barHeight}", m.copy(graphHeight = tier.graphHeight) == tier)
        val bars = bars()
        check("premise: 막대 ${quotes.size}개 ($s)", bars.size == quotes.size)
        bars.forEach { check("막대 높이 ${m.barHeight} ($s) ${it.size.height}", abs(it.size.height - s.px(m.barHeight.value)) <= 1f) }
        // The shortest bar is exactly the minimum width: the figure is checked where it has the least room.
        val shortest = quotes.indices.minBy { quotes[it].value }
        val expectedMinPx = with(Density(s.density)) { 120.dp.roundToPx() }
        check("premise: 가장 짧은 막대가 120dp ($s) ${bars[shortest].size.width}",
            bars[shortest].size.width == expectedMinPx)
        return s to m
    }

    @Test fun B01_B02_everyFigureIsWholeAndRightAligned() {
        for (window in windows) for (set in listOf(longestReference, trailingZero, shortestReference)) {
            val (s, m) = showAndCheck(window, set)
            set.forEachIndexed { i, q -> assertFigure(s, m, i, q.value) }
        }
    }

    @Test fun B03_aFigureTooWideForTheShortestBarShrinksAndOnTheLongestKeepsItsSize() {
        for (window in listOf(phone, Triple(392.7f, 2.75f, 1.1f))) {
            val (s1, m1) = showAndCheck(window, wideOnShortest)
            val shrunk = assertFigure(s1, m1, 2, 10325.24)
            val figure = hasText(RateDisplay.format(10325.24))
            val shortRoomPx = node(figure, "짧은 막대 숫자").size.width
            check("가장 짧은 막대에서 10325.24가 줄어든다 ($s1) $shrunk", shrunk < 1f - 1e-4f)
            val (s2, m2) = showAndCheck(window, wideOnLongest)
            val kept = assertFigure(s2, m2, 2, 10325.24)
            val naturalPx = layout(node(figure, "긴 막대 숫자")).multiParagraph.maxIntrinsicWidth
            check("premise: 자연 폭 $naturalPx > 짧은 칸 $shortRoomPx ($s1)", naturalPx > shortRoomPx)
            check("가장 긴 막대에서는 제 크기 ($s2) $kept", abs(kept - 1f) <= 1e-4f)
        }
    }

    @Test fun B04_theReferenceNameIsTwoBelowTheDifference() {
        for (window in windows) for (set in listOf(longestReference, shortestReference)) {
            val (s, m) = showAndCheck(window, set)
            val inDiff = hasAnyAncestor(hasTestTag(RATE_DIFF_TAG))
            val name = layout(node(hasText(LABELS.getValue("investing")) and inDiff, "기준 이름 ($s)"))
            check("기준 이름 ${m.referenceLabelFontSize} ($s) ${name.layoutInput.style.fontSize}",
                name.layoutInput.style.fontSize == m.referenceLabelFontSize)
            val expectedName = if (s.width < 375f) 11f else 13f
            check("기준 이름 크기 ($s) ${m.referenceLabelFontSize}", m.referenceLabelFontSize.value == expectedName)
            val differences = compose.onAllNodes(inDiff and SemanticsMatcher.keyIsDefined(SemanticsActions.GetTextLayoutResult),
                useUnmergedTree = true).fetchSemanticsNodes().filter { layout(it).layoutInput.text.text != LABELS.getValue("investing") }
            check("premise: 차잇값 ${set.size - 1}개 ($s) ${differences.size}", differences.size == set.size - 1)
            val expectedDiff = if (s.width < 375f) 13f else 15f
            differences.forEach {
                val size = layout(it).layoutInput.style.fontSize
                check("차잇값 ${expectedDiff}sp ($s) $size", size == m.diffFontSize && size.value == expectedDiff)
            }
        }
    }

    @Test fun B05_aLongReferenceNameShrinksToStayWhole() {
        val name = LABELS.getValue("korbit")
        val inDiff = hasAnyAncestor(hasTestTag(RATE_DIFF_TAG))
        val narrow = Triple(320f, 3.0f, 1.15f)
        for (window in listOf(narrow) + windows + listOf(Triple(411.4f, 2.625f, 1.1f))) {
            for (set in listOf(digitalXLongest, digitalXShortest)) {
                val (s, m) = showAndCheck(window, set)
                val at = "$s $name"
                val node = node(hasText(name) and inDiff, "기준 이름 ($s)")
                val l = layout(node)
                check("한 줄 ($at) ${l.lineCount}", l.lineCount == 1 && !l.multiParagraph.didExceedMaxLines)
                check("말줄임 없음 ($at)", !l.isLineEllipsized(0))
                check("다섯째 글자까지 ($at) ${l.getLineEnd(0, visibleEnd = true)}",
                    l.getLineEnd(0, visibleEnd = true) == name.length)
                check("칸 안에 ($at) 줄 끝 ${l.getLineRight(0)} 칸 ${node.size.width}", l.getLineRight(0) <= node.size.width)
                val scale = l.layoutInput.style.fontSize.value / m.referenceLabelFontSize.value
                check("배율 0.80..1.00 ($at) $scale", scale >= RateFigureFit.MIN_SCALE - 1e-4f && scale <= 1f + 1e-4f)
                if (set === digitalXShortest) check("가장 짧은 막대에서는 제 크기 ($at) $scale", abs(scale - 1f) <= 1e-4f)
                else if (window == phone || window == narrow) check("가장 긴 막대에서 줄어든다 ($at) $scale", scale < 1f - 1e-4f)
            }
        }
    }

    private companion object {
        val LABELS = mapOf("investing" to "인베스팅", "kb" to "국민은행", "hana" to "하나은행", "korbit" to "디지털엑스")
    }
}
