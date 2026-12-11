package com.jay.fxi

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.junit4.ComposeTestRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.jay.fxi.ui.theme.FXiTheme
import kotlin.math.abs

/**
 * Plan r2 ②'s narrow-screen check on the rates header ([com.jay.fxi.ui.rates.view.RateTableHeader]), one definition for the
 * free screen (FreeRatesTableDeviceTest R03) and the premium screen (PremiumTopicScreenTest c3c2_08b), which both draw it with
 * a table time beside the title — 기준: HH:mm and 업데이트: HH:mm, as iOS's two screens do.
 *
 * [Host] is 320dp wide, narrower than the 360dp the header's own note names, at the app's largest text, 1.1× — the cap
 * [FXiTheme] puts on the system's — and inside [FXiTheme] itself, as MainActivity draws the app, so the header's texts take the
 * app's typography (its letter spacing and line height) and not the bare defaults. [assertWhole] is the check: the title and the
 * time stay whole, one line, neither ellipsized nor clipped; the customize and expand buttons sit whole inside the host; and the
 * four lie in that order without overlapping.
 */
internal class NarrowRatesHeader(private val rule: ComposeTestRule) {

    @Composable
    fun Host(content: @Composable () -> Unit) {
        CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale = 1.1f)) {
            Box(Modifier.size(320.dp, 640.dp).testTag(HOST)) { FXiTheme(content = content) }
        }
    }

    fun px(dp: Float) = with(rule.density) { dp.dp.toPx() }

    private fun host(): Rect = rule.onNodeWithTag(HOST, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot

    /** The one node [matcher] picks that is placed with a size on screen — a page a pager holds off to the side is not. */
    fun onScreen(matcher: SemanticsMatcher, what: String, merged: Boolean = false,
                 also: (SemanticsNode) -> Boolean = { true }): SemanticsNode {
        val nodes = rule.onAllNodes(matcher, useUnmergedTree = !merged).fetchSemanticsNodes().filter {
            it.layoutInfo.isPlaced && it.boundsInRoot.width > 0f && it.boundsInRoot.height > 0f && also(it)
        }
        check("premise: 화면 안의 $what 하나 ${nodes.map { it.boundsInRoot }}", nodes.size == 1)
        return nodes.single()
    }

    fun assertWhole(title: SemanticsNode, time: SemanticsNode, customize: SemanticsNode, expand: SemanticsNode) {
        check("premise: 320dp 폭이다 ${host().width}", abs(host().width - px(320f)) < 1f)
        check("제목이 한 줄로 끝까지 보인다 ${title.boundsInRoot} ${title.size}", whole(title) && unbroken(title))
        check("표 시각이 한 줄로 끝까지 보인다 ${time.boundsInRoot} ${time.size}", whole(time) && unbroken(time))
        check("조정·확대 버튼이 화면 안에 온전히 있다 ${customize.boundsInRoot} ${expand.boundsInRoot}", whole(customize) && whole(expand))
        val order = listOf(title, customize, time, expand).map { it.boundsInRoot }
        check("제목·조정·시각·확대가 겹치지 않고 차례로 놓인다 $order", order.zipWithNext().all { (a, b) -> a.right <= b.left + 0.5f })
    }

    /** A touch on [node] — picked again by its id among what [matcher] finds, so it is the node checked, not a namesake. */
    fun click(matcher: SemanticsMatcher, node: SemanticsNode, merged: Boolean = false) {
        val all = rule.onAllNodes(matcher, useUnmergedTree = !merged)
        val index = all.fetchSemanticsNodes().indexOfFirst { it.id == node.id }
        check("premise: 누를 노드가 그대로 있다", index >= 0)
        all[index].performClick()
        rule.waitForIdle()
    }

    /** Not clipped: its bounds on screen are its whole size, and they lie inside the host on all four sides. */
    private fun whole(node: SemanticsNode): Boolean {
        val box = node.boundsInRoot
        val host = host()
        return abs(box.width - node.size.width) < 0.5f && abs(box.height - node.size.height) < 0.5f &&
            box.left >= host.left - 0.5f && box.right <= host.right + 0.5f &&
            box.top >= host.top - 0.5f && box.bottom <= host.bottom + 0.5f
    }

    /**
     * Its text laid out on one line to its last character, with no ellipsis, the line ending inside its box and the text no
     * taller than it. Not [TextLayoutResult.hasVisualOverflow]: a text sized to its content is laid out in a paragraph as wide
     * as its largest allowed width, so that flag is set on a title that fits (diag_u12_header_r1: 은행별 환율 drawn 227px wide
     * in a 356px paragraph, line ending at 227px).
     */
    private fun unbroken(node: SemanticsNode): Boolean {
        val layouts = mutableListOf<TextLayoutResult>()
        rule.runOnIdle { node.config[SemanticsActions.GetTextLayoutResult].action?.invoke(layouts) }
        val layout = layouts.singleOrNull() ?: return false
        return layout.lineCount == 1 && !layout.isLineEllipsized(0) && !layout.multiParagraph.didExceedMaxLines &&
            layout.getLineEnd(0, visibleEnd = true) == layout.layoutInput.text.length &&
            layout.getLineRight(0) <= layout.size.width + 0.5f && layout.multiParagraph.height <= layout.size.height + 0.5f
    }

    private fun check(message: String, ok: Boolean) {
        if (!ok) throw AssertionError(message)
    }

    private companion object {
        const val HOST = "narrow-rates-header-host"
    }
}
