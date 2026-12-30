package com.jay.fxi.ui.alert

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jay.fxi.domain.model.Bank
import com.jay.fxi.domain.model.Exchange
import com.jay.fxi.ui.components.OneLineFitText
import com.jay.fxi.ui.components.SourceIcon
import com.jay.fxi.ui.components.oneLineHeight
import com.jay.fxi.ui.rates.KRX_COLOR_HEX
import com.jay.fxi.ui.rates.KRX_SOURCE
import com.jay.fxi.ui.theme.CardBackground
import com.jay.fxi.ui.theme.PrimaryText
import com.jay.fxi.ui.theme.SecondaryText

/** One candidate of a comparison or kimchi grid: its leg, whether it is chosen and its price caption (null when missing). */
/** [name]: the cell's name, its source's unless the editor names the leg itself (K4). */
internal class ComparisonGridItem(
    val leg: ComparisonLeg, val selected: Boolean, val caption: String?, val name: String = comparisonName(leg.first)
)

/** Past this width a grid that wraps is laid out on one row (iOS `SourceSegmentGrid.columnsPerRow`). */
internal const val COMPARISON_GRID_WIDE_DP = 500

/**
 * S10-29: the comparison and kimchi sheets' source picker, as iOS `SourceSegmentGrid` draws it. Square icon cells sit in one
 * box (r12, 1dp dividers), [columnsBasis] a row — all in one row when null — and the rest wrap into a partial row that keeps
 * the same cell size, left-aligned behind one more divider. A grid that wraps goes on one row when it is wider than
 * [COMPARISON_GRID_WIDE_DP]; a grid that only aligns a short row to [columnsBasis] keeps doing so.
 *
 * Each column's name and price sit outside the box, 6dp away: under it for one row; for two rows the top row's above the box
 * (the price outermost, the name next to the icons) and the bottom row's under it. A tap on a cell or on its caption picks
 * the same item once; only the cell speaks to accessibility — its name, its price when there is one, and whether it is chosen —
 * and the caption lines stay out of the screen reader's way (they remain in the semantics tree).
 */
@Composable
internal fun ComparisonSourceGrid(items: List<ComparisonGridItem>, columnsBasis: Int?, enabled: Boolean,
    onPick: (ComparisonLeg) -> Unit, modifier: Modifier = Modifier) {
    if (items.isEmpty()) return
    BoxWithConstraints(modifier.fillMaxWidth()) {
        val portrait = maxOf(columnsBasis ?: items.size, 1)
        val columns = if (items.size > portrait && maxWidth > COMPARISON_GRID_WIDE_DP.dp) items.size else portrait
        val rows = items.chunked(columns)
        val dividerPx = with(LocalDensity.current) { 1.dp.roundToPx() }
        val cellsPx = (constraints.maxWidth - (columns - 1) * dividerPx).coerceAtLeast(0)
        val sides = List(columns) { cellsPx / columns + if (it < cellsPx % columns) 1 else 0 }
        val sandwich = rows.size == 2
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            if (sandwich) ComparisonCaptionRow(rows.first(), sides, dividerPx, columns, rateOnTop = true, enabled, onPick)
            Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(CardBackground)
                .border(1.dp, GRID_DIVIDER, RoundedCornerShape(12.dp))) {
                rows.forEachIndexed { index, row ->
                    if (index > 0) HorizontalDivider(thickness = 1.dp, color = GRID_DIVIDER)
                    ComparisonIconRow(row, sides, columns, enabled, onPick)
                }
            }
            val under = if (sandwich) rows.last() else rows.firstOrNull()
            under?.let { ComparisonCaptionRow(it, sides, dividerPx, columns, rateOnTop = false, enabled, onPick) }
        }
    }
}

private val GRID_DIVIDER = Color.Gray.copy(alpha = 0.3f)

@Composable
private fun ComparisonIconRow(row: List<ComparisonGridItem>, sides: List<Int>, columns: Int, enabled: Boolean,
    onPick: (ComparisonLeg) -> Unit) {
    val density = LocalDensity.current
    val height = with(density) { sides.max().toDp() }
    Row(Modifier.fillMaxWidth().height(height)) {
        row.forEachIndexed { index, item ->
            if (index > 0) VerticalDivider(Modifier.height(height), thickness = 1.dp, color = GRID_DIVIDER)
            ComparisonCell(item, with(density) { sides[index].toDp() }, enabled, onPick)
        }
        if (row.size < columns) {
            VerticalDivider(Modifier.height(height), thickness = 1.dp, color = GRID_DIVIDER)
            Spacer(Modifier.weight(1f))
        }
    }
}

@Composable
private fun ComparisonCell(item: ComparisonGridItem, side: Dp, enabled: Boolean,
    onPick: (ComparisonLeg) -> Unit) {
    val code = item.leg.first
    val tint = comparisonSelectionTint(code)
    val scale by animateFloatAsState(if (item.selected) 1.05f else 1f, tween(200), label = "logo")
    Box(Modifier.size(side).testTag("comparison-pick-$code")
        .selectable(selected = item.selected, enabled = enabled, onClick = { onPick(item.leg) }),
        contentAlignment = Alignment.Center) {
        if (item.selected) {
            Box(Modifier.fillMaxSize().background(tint.copy(alpha = 0.15f)))
            Box(Modifier.fillMaxSize().padding(3.dp).border(2.5.dp, tint, RoundedCornerShape(6.dp)))
        }
        val icon = side * 0.68f
        val spoken = listOfNotNull(item.name, item.caption).joinToString(", ")
        SourceIcon(code, spoken, Modifier.size(icon).scale(scale).clip(RoundedCornerShape(icon * 0.18f)),
            highRes = true, selected = item.selected)
    }
}

/**
 * One row of captions, each as wide as its icon column and 1dp apart so the columns line up with the cells. A top row
 * ([rateOnTop]) puts the price above the name and sits on the box; a bottom row puts the name first and hangs from it. Each
 * line shrinks to 0.8 before it would be cut (iOS `minimumScaleFactor(0.8)`).
 */
@Composable
private fun ComparisonCaptionRow(row: List<ComparisonGridItem>, sides: List<Int>, dividerPx: Int, columns: Int,
    rateOnTop: Boolean, enabled: Boolean, onPick: (ComparisonLeg) -> Unit) {
    val density = LocalDensity.current
    val gap = with(density) { dividerPx.toDp() }
    Row(Modifier.fillMaxWidth(), verticalAlignment = if (rateOnTop) Alignment.Bottom else Alignment.Top) {
        row.forEachIndexed { index, item ->
            if (index > 0) Spacer(Modifier.width(gap))
            ComparisonCaption(item, sides[index], rateOnTop, enabled, onPick)
        }
        if (row.size < columns) Spacer(Modifier.weight(1f))
    }
}

@Composable
private fun ComparisonCaption(item: ComparisonGridItem, widthPx: Int, rateOnTop: Boolean, enabled: Boolean,
    onPick: (ComparisonLeg) -> Unit) {
    val pick by rememberUpdatedState { onPick(item.leg) }
    val code = item.leg.first
    val caption = LocalTextStyle.current.merge(CAPTION)
    val name = caption.copy(
        color = if (item.selected) PrimaryText else SecondaryText,
        fontWeight = if (item.selected) FontWeight.SemiBold else FontWeight.Normal
    )
    val rate = caption.copy(color = SecondaryText, fontFeatureSettings = "tnum")
    Column(
        Modifier.width(with(LocalDensity.current) { widthPx.toDp() }).testTag("comparison-caption-$code")
            .pointerInput(enabled) { if (enabled) detectTapGestures { pick() } },
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(1.dp)
    ) {
        val line = Modifier.oneLineHeight(CAPTION.lineHeight, CAPTION_BASELINE).semantics { hideFromAccessibility() }
        if (rateOnTop) item.caption?.let { OneLineFitText(it, rate, textModifier = line) }
        OneLineFitText(item.name, name, textModifier = line)
        if (!rateOnTop) item.caption?.let { OneLineFitText(it, rate, textModifier = line) }
    }
}

private val CAPTION = TextStyle(fontSize = 12.sp, lineHeight = 15.sp, letterSpacing = 0.sp)

/**
 * Every caption line is [CAPTION]'s 15sp with its baseline this far down (iOS's 12pt system line is about 14.3pt with the
 * baseline 11.4pt down), so `SC`'s Roboto line and the Hangul names' taller lines stand level in a row.
 */
private val CAPTION_BASELINE = 12.sp

/**
 * The chosen cell's tint (iOS `RateSourceDefinition.selectionColor`): an exchange's own, Investing's light blue (its navy
 * bar colour disappears on the dark sheet), a bank's brand colour, the futures' own violet.
 */
internal fun comparisonSelectionTint(code: String): Color = when (code) {
    "investing" -> Color(0xFF5DADE2)
    KRX_SOURCE -> Color(KRX_COLOR_HEX)
    else -> Color(Exchange.fromCode(code)?.selectionColorHex ?: Bank.fromCode(code)?.colorHex ?: 0xFF8E8E93)
}
