package com.jay.fxi.ui.free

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
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jay.fxi.domain.model.FreeTab
import com.jay.fxi.ui.components.SubscribeCTA
import com.jay.fxi.ui.components.SubscribeCTATags
import com.jay.fxi.ui.theme.FXiTheme
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sin
import org.junit.Rule
import org.junit.Test

/**
 * S10-29 (polish r4), the free screen's alert teasers and the subscribe footer as the user's phone draws them — a 360dp window
 * at the system's 1.15× (which [FXiTheme] caps at 1.1×), a 320dp one at 1.15×, a 392.7dp one (440dpi) at 1.1× and, as the
 * control, 360dp at 1.0× — each card in the free list's 20dp margins:
 * F01 — every teaser's `미리보기` badge is one line of 11sp on a 13sp line (iOS `.caption2`; a plain `Text` used to keep
 *       `bodyLarge`'s 24sp line and made the capsule tall), its notice 11sp on 15sp lines, centred, each line inside the card
 *       16dp from either side, and its `… 추가 (미리보기)` button 13sp on an 18sp line, 12dp above and below, so the painted
 *       button is `24dp + max(16dp, 18sp)` high;
 * F02 — the kimchi teaser shows a ringed ₩ in its heading (16dp) and its guide (24dp), the comparison teaser plain arrows in its
 *       heading (16dp) and ringed arrows in its guide (24dp) — not the bell the bank and tether teasers keep. A ring is told
 *       from a glyph by the pixels on a circle 0.5dp inside the icon's edge: a ring covers it, a bell or bare arrows do not;
 * F03 — the footer's `구독 혜택 보기` is 14sp on an 18sp line, 11dp above and below, so the painted button is
 *       `22dp + max(15dp, 18sp)` high (S10-31: lower than iOS's 15pt semibold, `.padding(.vertical, 14)`, at the user's
 *       request), and its note 11sp on 14sp lines.
 */
class PolishR4FreeDeviceTest {
    @get:Rule val compose = createComposeRule()

    private data class Window(val width: Float, val density: Float, val scale: Float) {
        override fun toString() = "${width}dp ${density}× 글자 ${scale}×"
    }

    private enum class Card { BANK, SOURCE, KIMCHI, COMPARISON, CTA }

    private data class Shown(val window: Window, val card: Card)

    private var shown by mutableStateOf<Shown?>(null)
    private var started = false

    private val windows = listOf(Window(360f, 3.0f, 1.15f), Window(320f, 3.0f, 1.15f), Window(392.7f, 2.75f, 1.1f),
        Window(360f, 3.0f, 1.0f))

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
            CompositionLocalProvider(LocalDensity provides Density(s.window.density, s.window.scale)) {
                FXiTheme {
                    Column(Modifier.requiredSize(s.window.width.dp, 600.dp).padding(horizontal = 20.dp)) {
                        when (s.card) {
                            Card.BANK -> FreeBankAlertPreviewSection(expanded = true, onToggle = {}, onOpen = {})
                            Card.SOURCE -> FreeSourceAlertPreviewSection(expanded = true, onToggle = {}, onOpen = {})
                            Card.KIMCHI -> FreeComparisonAlertPreviewSection(FreeTab.TETHER, COMPARISON_PREVIEW_SIGNED,
                                expanded = true, onToggle = {}, onOpen = {})
                            Card.COMPARISON -> FreeComparisonAlertPreviewSection(FreeTab.USD, COMPARISON_PREVIEW_ABSOLUTE,
                                expanded = true, onToggle = {}, onOpen = {})
                            Card.CTA -> SubscribeCTA(onClick = {}, modifier = Modifier.padding(vertical = 12.dp))
                        }
                    }
                }
            }
        }
    }

    private fun check(message: String, ok: Boolean) {
        if (!ok) throw AssertionError("$message — $shown")
    }

    private fun window() = shown!!.window
    private fun dp(value: Float) = value * window().density
    /**
     * An sp length as drawn: the window's scale, capped at 1.1 by [FXiTheme], converted as Compose converts it — above 1.0 a
     * scale is not a plain factor (at 1.1, 20sp is 21.2dp, not 22).
     */
    private fun sp(value: Float) = Density(window().density, minOf(window().scale, 1.1f)).run { value.sp.toPx() }
    private fun near(message: String, actual: Float, expected: Float, slack: Float = 1.5f) =
        check("$message: $actual ≠ $expected", abs(actual - expected) <= slack)

    private fun nodes(matcher: SemanticsMatcher) = compose.onAllNodes(matcher, useUnmergedTree = true).fetchSemanticsNodes()

    private fun node(matcher: SemanticsMatcher, what: String): SemanticsNode {
        val found = nodes(matcher)
        check("premise: $what 하나 (${found.size})", found.size == 1)
        return found.single()
    }

    private fun SemanticsNode.box() = Rect(positionInRoot.x, positionInRoot.y, positionInRoot.x + size.width, positionInRoot.y + size.height)

    private fun layout(node: SemanticsNode): TextLayoutResult {
        val results = mutableListOf<TextLayoutResult>()
        check("premise: 글자 배치 결과", node.config[SemanticsActions.GetTextLayoutResult].action?.invoke(results) == true)
        return results.single()
    }

    /** Every line whole and inside its box. */
    private fun whole(what: String, layout: TextLayoutResult) {
        check("$what 생략 없음", (0 until layout.lineCount).none { layout.isLineEllipsized(it) } &&
            layout.getLineEnd(layout.lineCount - 1) == layout.layoutInput.text.length)
        for (line in 0 until layout.lineCount) {
            check("$what ${line}줄 안쪽", layout.getLineLeft(line) >= -0.5f && layout.getLineRight(line) <= layout.size.width + 0.5f)
        }
    }

    /**
     * The size and line height the text was laid out with, and between lines the named height. A first line's top and a last
     * line's bottom stay at the font's own height (Compose keeps them), so where one line must be exactly its line height the
     * box around it is measured instead.
     */
    private fun sizes(what: String, layout: TextLayoutResult, size: Float, line: Float) {
        check("$what 글자 ${layout.layoutInput.style.fontSize}", layout.layoutInput.style.fontSize.value == size)
        check("$what 줄 높이 ${layout.layoutInput.style.lineHeight}", layout.layoutInput.style.lineHeight.value == line)
        for (i in 1 until layout.lineCount) {
            near("$what ${i}줄 간격", layout.getLineBaseline(i) - layout.getLineBaseline(i - 1), sp(line))
        }
    }

    private val notices = mapOf(
        Card.BANK to "구독하면 목표 환율 알림을 받을 수 있어요",
        Card.SOURCE to "구독하면 거래소별 목표 시세 알림을 받을 수 있어요",
        Card.KIMCHI to "구독하면 거래소와 환율 간 김치프리미엄 알림을 받을 수 있어요",
        Card.COMPARISON to "구독하면 은행 간 환율 차이 알림을 받을 수 있어요"
    )

    private fun section(card: Card) = when (card) {
        Card.BANK -> FreeAlertPreviewTags.SECTION
        Card.SOURCE -> FreeSourcePreviewTags.SECTION
        Card.KIMCHI -> comparisonPreviewTag(COMPARISON_PREVIEW_SIGNED, "section")
        else -> comparisonPreviewTag(COMPARISON_PREVIEW_ABSOLUTE, "section")
    }

    private fun badge(card: Card) = when (card) {
        Card.BANK -> FreeAlertPreviewTags.BADGE
        Card.SOURCE -> FreeSourcePreviewTags.BADGE
        Card.KIMCHI -> comparisonPreviewTag(COMPARISON_PREVIEW_SIGNED, "badge")
        else -> comparisonPreviewTag(COMPARISON_PREVIEW_ABSOLUTE, "badge")
    }

    private fun open(card: Card) = when (card) {
        Card.BANK -> FreeAlertPreviewTags.OPEN
        Card.SOURCE -> FreeSourcePreviewTags.OPEN
        Card.KIMCHI -> comparisonPreviewTag(COMPARISON_PREVIEW_SIGNED, "open")
        else -> comparisonPreviewTag(COMPARISON_PREVIEW_ABSOLUTE, "open")
    }

    @Test fun F01_badgeNoticeAndAddButton() {
        for (w in windows) for (card in listOf(Card.BANK, Card.SOURCE, Card.KIMCHI, Card.COMPARISON)) {
            show(Shown(w, card))
            val inside = hasAnyAncestor(hasTestTag(section(card)))
            val sectionBox = node(hasTestTag(section(card)), "$card 카드").box()

            val badge = layout(node(hasText("미리보기") and inside, "$card 배지"))
            sizes("$card 배지", badge, 11f, 13f)
            val capsule = node(hasTestTag(badge(card)), "$card 배지 캡슐")
            near("$card 배지 칠한 높이", capsule.size.height.toFloat(), sp(13f) + dp(4f))
            inkCentred("$card 배지", badge(card), capsule.size.width / 4, capsule.size.width * 3 / 4)
            check("$card 배지 한 줄", badge.lineCount == 1)
            whole("$card 배지", badge)

            val noticeNode = node(hasText(notices.getValue(card)) and inside, "$card 안내")
            val notice = layout(noticeNode)
            sizes("$card 안내", notice, 11f, 15f)
            whole("$card 안내", notice)
            near("$card 안내 왼쪽 여백", noticeNode.box().left - sectionBox.left, dp(16f))
            near("$card 안내 오른쪽 여백", sectionBox.right - noticeNode.box().right, dp(16f))
            for (line in 0 until notice.lineCount) {
                near("$card 안내 ${line}줄 가운데", notice.getLineLeft(line), notice.size.width - notice.getLineRight(line), 2f)
            }

            val button = node(hasTestTag(open(card)), "$card 추가 버튼")
            near("$card 추가 버튼 칠한 높이", button.size.height.toFloat(), dp(24f) + max(dp(16f), sp(18f)))
            val label = layout(node(hasAnyAncestor(hasTestTag(open(card))) and
                SemanticsMatcher.keyIsDefined(SemanticsActions.GetTextLayoutResult), "$card 추가 글자"))
            sizes("$card 추가 글자", label, 13f, 18f)
            centred("$card 추가 버튼", node(hasAnyAncestor(hasTestTag(open(card))) and
                SemanticsMatcher.keyIsDefined(SemanticsActions.GetTextLayoutResult), "$card 추가 글자").box(), label, button.box(), 18f)
            check("$card 추가 글자 한 줄", label.lineCount == 1)
            whole("$card 추가 글자", label)
        }
    }

    /**
     * The empty rows above and below the glyphs in [tag]'s node, from a capture: a row holds ink when a pixel in columns
     * [from] until [to] (px from the node's left) differs from the node's fill, read at the middle of its second row.
     */
    private fun inkGaps(tag: String, from: Int, to: Int): Pair<Int, Int> {
        val bitmap = compose.onNode(hasTestTag(tag), useUnmergedTree = true).captureToImage().asAndroidBitmap()
        val fill = bitmap.getPixel(bitmap.width / 2, 1)
        fun channel(color: Int, shift: Int) = (color shr shift) and 0xFF
        val rows = (0 until bitmap.height).filter { y ->
            (from.coerceAtLeast(0) until to.coerceAtMost(bitmap.width)).any { x ->
                val p = bitmap.getPixel(x, y)
                listOf(16, 8, 0).sumOf { abs(channel(p, it) - channel(fill, it)) } > 60
            }
        }
        check("premise: $tag 글자 픽셀", rows.isNotEmpty())
        return rows.first() to bitmap.height - 1 - rows.last()
    }

    /**
     * The glyphs sit in the middle of [tag]'s node: as much room above as below, within [slack]dp — Hangul sits a little low
     * in its font's box (up to 1.1dp seen at 11sp), and cutting the line from one side only would move it by a third of the
     * font's height.
     */
    private fun inkCentred(what: String, tag: String, from: Int, to: Int, slack: Float = 1.5f) {
        val (top, bottom) = inkGaps(tag, from, to)
        check("$what 글자 위아래 가운데: 위 $top 아래 $bottom", abs(top - bottom) <= dp(slack))
    }

    /**
     * A one-line label kept to its [line] height: the text's own box — the font's full height, taller than the line — is
     * centred on [around], so what the line leaves out is cut evenly above and below. (Its glyphs need not look centred:
     * Hangul sits a little low in its font's box, and a parenthesis reaches below the line.)
     */
    private fun centred(what: String, labelBox: Rect, label: TextLayoutResult, around: Rect, line: Float) {
        near("$what 글자 상자는 글꼴 높이", labelBox.height, label.size.height.toFloat())
        check("$what 글꼴 높이가 줄 높이보다 큼 ${labelBox.height} > ${sp(line)}", labelBox.height > sp(line) + 1f)
        near("$what 글자 상자 가운데", labelBox.center.y, around.center.y, 1f)
    }

    /** How many of 48 points on a circle 0.5dp inside the icon's edge differ from the corner (the card behind it). */
    private fun ringCover(tag: String): Int {
        val bitmap = compose.onNode(hasTestTag(tag), useUnmergedTree = true).captureToImage().asAndroidBitmap()
        val corner = bitmap.getPixel(0, 0)
        val cx = bitmap.width / 2f
        val cy = bitmap.height / 2f
        val r = minOf(bitmap.width, bitmap.height) / 2f - dp(0.5f)
        fun channel(color: Int, shift: Int) = (color shr shift) and 0xFF
        return (0 until 48).count { i ->
            val a = 2 * Math.PI * i / 48
            val x = (cx + r * cos(a)).toInt().coerceIn(0, bitmap.width - 1)
            val y = (cy + r * sin(a)).toInt().coerceIn(0, bitmap.height - 1)
            val p = bitmap.getPixel(x, y)
            listOf(16, 8, 0).sumOf { abs(channel(p, it) - channel(corner, it)) } > 24
        }
    }

    @Test fun F02_kimchiAndComparisonIcons() {
        for (w in windows) for ((card, kind) in listOf(Card.KIMCHI to COMPARISON_PREVIEW_SIGNED, Card.COMPARISON to COMPARISON_PREVIEW_ABSOLUTE)) {
            show(Shown(w, card))
            val header = comparisonPreviewTag(kind, "header-icon")
            val guide = comparisonPreviewTag(kind, "guide-icon")
            for ((tag, side) in listOf(header to 16f, guide to 24f)) {
                val box = node(hasTestTag(tag), "$card $tag").box()
                near("$card $tag 폭", box.width, dp(side))
                near("$card $tag 높이", box.height, dp(side))
            }
            val ringed = ringCover(guide)
            check("$card 펼침 아이콘은 원 ($ringed/48)", ringed >= 40)
            val heading = ringCover(header)
            if (card == Card.KIMCHI) check("김프 머리 아이콘은 원 안 ₩ ($heading/48)", heading >= 40)
            else check("비교 머리 아이콘은 원 없는 화살표 ($heading/48)", heading <= 12)
        }
    }

    @Test fun F03_subscribeFooter() {
        for (w in windows) {
            show(Shown(w, Card.CTA))
            val button = node(hasTestTag(SubscribeCTATags.BUTTON), "구독 버튼")
            near("구독 버튼 칠한 높이", button.size.height.toFloat(), dp(22f) + max(dp(15f), sp(18f)))
            val label = layout(node(hasText("구독 혜택 보기"), "구독 버튼 글자"))
            sizes("구독 버튼 글자", label, 14f, 18f)
            centred("구독 버튼", node(hasText("구독 혜택 보기"), "구독 버튼 글자").box(), label, button.box(), 18f)
            check("구독 버튼 글자 한 줄", label.lineCount == 1)
            whole("구독 버튼 글자", label)
            val note = layout(node(hasTestTag(SubscribeCTATags.NOTE), "구독 안내"))
            sizes("구독 안내", note, 11f, 14f)
            whole("구독 안내", note)
        }
    }
}
