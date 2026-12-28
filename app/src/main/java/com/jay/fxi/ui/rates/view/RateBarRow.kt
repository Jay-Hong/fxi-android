package com.jay.fxi.ui.rates.view

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jay.fxi.domain.model.Bank
import com.jay.fxi.domain.model.Exchange
import com.jay.fxi.ui.components.OneLineFitText
import com.jay.fxi.ui.components.SourceIcon
import com.jay.fxi.ui.rates.KRX_COLOR_HEX
import com.jay.fxi.ui.rates.KRX_SOURCE
import com.jay.fxi.ui.rates.RateBarAnimation
import com.jay.fxi.ui.rates.RateCue
import com.jay.fxi.ui.rates.RateCueTracker
import com.jay.fxi.ui.rates.RateBarWidth
import com.jay.fxi.ui.rates.RateDirection
import com.jay.fxi.ui.rates.RateDisplay
import com.jay.fxi.ui.rates.RateFigureFit
import com.jay.fxi.ui.rates.RateRow
import com.jay.fxi.ui.theme.LocalRateLayoutMetrics
import com.jay.fxi.ui.theme.NegativeColor
import com.jay.fxi.ui.theme.PositiveColor
import com.jay.fxi.ui.theme.RateLayoutMetrics
import com.jay.fxi.ui.theme.ReferenceBorder
import com.jay.fxi.ui.theme.SecondaryText
import kotlinx.coroutines.delay
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime

/** The filled bar, so a test can measure what the layout actually gave it. */
const val RATE_BAR_TAG = "rate-bar"

/** The column beside the bar — a difference, a cue, or the reference's own name. */
const val RATE_DIFF_TAG = "rate-diff"

/**
 * One rate as a bar: logo and figure inside, the difference beside it, the time on the right.
 *
 * A **copy** of the legacy row's skeleton, not a call into it. `RateBarView.kt` opens with
 * `rate.bankType ?: return`, which silently drops every exchange, and its five D19 breaches — four
 * `tween(1000)`, the pulse, the banded width table, no Reduce Motion, `>= 0.01` compared directly —
 * are all inside the function body with nowhere to inject. Changing its signature would mean
 * editing its only caller, which is a gated file. So it keeps a diff of zero and this owns the
 * decisions, over the pure contract in `com.jay.fxi.ui.rates`.
 *
 * This package is below that one on purpose: the trip-wire that keeps the presenter free of the
 * platform scans that directory and does not recurse, so Compose lives one level down where it
 * cannot quietly climb up.
 */
@Composable
fun RateBarRow(
    row: RateRow,
    domain: ClosedFloatingPointRange<Double>?,
    modifier: Modifier = Modifier,
    metrics: RateLayoutMetrics = LocalRateLayoutMetrics.current
) {
    // First composition snaps: animating a row into existence draws every bar growing out of
    // nothing, which reads as a value climbing when nothing moved. Reduce Motion is not read here —
    // Compose's recomposer already scales every animation by the system setting, and reactively.
    var hasAppeared by remember(row.id) { mutableStateOf(false) }
    LaunchedEffect(row.id) { hasAppeared = true }

    // One fraction moves everything the row draws, and the interpolation is in `Double`.
    //
    // Animating the value as a `Float` — the obvious way — loses the number: 1399.00499 comes back
    // as 1399.01, and it stays wrong after the animation settles, so the figure printed in the bar
    // disagrees with the width and the difference beside it, which are computed from the `Double`.
    // Separate animations per quantity would also be free to drift apart mid-flight.
    //
    // The **domain** is in here too. It belongs to the whole scale, so another row moving changes
    // this row's length without this row's own numbers changing at all — measured, a middle row
    // goes 163.5dp → 141.75dp the instant a neighbour's quote rises. Left out of the transition,
    // that lands as a jump; and the row that did move would shorten first and then grow.
    val frame = RowFrame(
        value = row.value,
        difference = row.difference ?: 0.0,
        low = domain?.start ?: row.value,
        high = domain?.endInclusive ?: row.value
    )
    val roll = remember(row.id) { Animatable(1f) }
    var origin by remember(row.id) { mutableStateOf(frame) }
    var target by remember(row.id) { mutableStateOf(frame) }
    LaunchedEffect(row.id, frame) {
        if (frame == target) return@LaunchedEffect
        // Start from wherever the last roll had reached, so an interrupted one does not jump back.
        origin = lerp(origin, target, roll.value.toDouble())
        target = frame
        roll.snapTo(0f)
        if (RateBarAnimation.animates(hasAppeared)) {
            roll.animateTo(1f, tween(RateBarAnimation.DURATION_MILLIS, easing = LinearEasing))
        } else {
            roll.snapTo(1f)
        }
    }
    val shown = lerp(origin, target, roll.value.toDouble())

    // The cue's memory is this row's: scrolled off a long list and back, it starts over rather than
    // pointing at a move the viewer never had on screen.
    val cue = remember(row.id) { RateCueTracker() }
    var direction by remember(row.id) { mutableStateOf<RateDirection?>(null) }
    LaunchedEffect(row.id, row.value) {
        // Keyed on the value, so a newer move cancels this and restarts the clock — the cue is
        // latest-wins rather than a queue of overlapping timers.
        direction = cue.accept(row.value)
        if (direction != null) {
            delay(RateCue.VISIBLE_MILLIS)
            direction = null
        }
    }

    BoxWithConstraints(modifier.fillMaxWidth().height(metrics.barHeight)) {
        // What the bar may occupy: the row minus the timestamp column and both gaps. Leaving the
        // second gap out lets the longest bar eat into the difference column it is compared against.
        val available = maxWidth - metrics.timestampWidth - metrics.barTimestampSpacing - metrics.barToDiffSpacing
        val barWidth: Dp = RateBarWidth.of(
            value = shown.value,
            low = shown.low,
            high = shown.high,
            available = available.value,
            minBar = metrics.minBarWidth.value,
            diffMin = metrics.diffMinWidth.value
        ).dp
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Row(
                modifier = Modifier
                    .testTag(RATE_BAR_TAG)
                    .width(barWidth)
                    .height(metrics.barHeight)
                    .clip(RoundedCornerShape(6.dp))
                    .background(rateBarColorOf(row.id))
                    .then(
                        when {
                            row.isReference -> Modifier.border(2.dp, ReferenceBorder, RoundedCornerShape(6.dp))
                            // Too dark to see on black: a faint edge, as iOS draws for these three brands.
                            Exchange.fromCode(row.id)?.outlinedBar == true ->
                                Modifier.border(1.dp, DarkBrandBarEdge, RoundedCornerShape(6.dp))
                            else -> Modifier
                        }
                    )
                    .padding(start = metrics.barInnerStartPadding),
                verticalAlignment = Alignment.CenterVertically
            ) {
                SourceIcon(row.id, row.label, Modifier.size(metrics.bankIconSize), decorative = row.isReference)
                Spacer(Modifier.width(FIGURE_GAP))
                // Polish r3: the figure takes all the bar has left and stands at its right end, and shrinks to fit as iOS's
                // `minimumScaleFactor(0.8)` does. It used to sit next to the logo, and on the shortest bar of a 360dp phone at
                // 1.1× the line breaker cut its last digit off. Measured here, before it is drawn, with the style it is drawn in
                // — not shrunk after a layout, which would show one frame cut. No tracking, as iOS draws it.
                val figure = RateDisplay.format(shown.value)
                val figureStyle = LocalTextStyle.current.merge(
                    TextStyle(
                        color = Color.White,
                        fontSize = metrics.rateValueFontSize,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 0.sp,
                        textAlign = TextAlign.End,
                        shadow = Shadow(Color.Black.copy(alpha = 0.8f), Offset(0f, 1.5f), 2f)
                    )
                )
                val measurer = rememberTextMeasurer()
                val room = with(LocalDensity.current) {
                    barWidth.roundToPx() - metrics.barInnerStartPadding.roundToPx() - metrics.bankIconSize.roundToPx() -
                        FIGURE_GAP.roundToPx() - metrics.barInnerEndPadding.roundToPx()
                }
                val scale = RateFigureFit.scale(room.toFloat()) { s ->
                    measurer.measure(figure, figureStyle.copy(fontSize = metrics.rateValueFontSize * s), maxLines = 1,
                        softWrap = false).size.width.toFloat()
                }
                Text(
                    text = figure,
                    maxLines = 1,
                    softWrap = false,
                    modifier = Modifier.weight(1f).padding(end = metrics.barInnerEndPadding),
                    style = figureStyle.copy(fontSize = metrics.rateValueFontSize * scale)
                )
            }

            Spacer(Modifier.width(metrics.barToDiffSpacing))

            Box(
                modifier = Modifier.testTag(RATE_DIFF_TAG).weight(1f).widthIn(min = metrics.diffMinWidth),
                contentAlignment = Alignment.CenterStart
            ) {
                // One of the three is composed, never two stacked at zero alpha: a hidden layer
                // stays in the accessibility tree and the row gets read out twice.
                when {
                    // S10-28: shrunk to fit, not cut — on the longest bar the column is at its minimum, too narrow at 1.1× for
                    // `디지털엑스`, whose last character the line breaker used to drop.
                    row.isReference -> OneLineFitText(
                        text = row.label,
                        color = SecondaryText,
                        fontSize = metrics.referenceLabelFontSize,
                        fontWeight = FontWeight.Medium
                    )
                    direction != null -> Text(
                        text = if (direction == RateDirection.UP) "▲" else "▼",
                        color = if (direction == RateDirection.UP) PositiveColor else NegativeColor,
                        fontSize = metrics.directionFontSize,
                        fontWeight = FontWeight.Bold
                    )
                    row.difference != null -> Text(
                        text = formatDifference(shown.difference),
                        color = differenceColor(row.difference),
                        fontSize = metrics.diffFontSize,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1
                    )
                }
            }

            Spacer(Modifier.width(metrics.barTimestampSpacing))

            Timestamp(row, metrics, Modifier.width(metrics.timestampWidth))
        }
    }
}

@Composable
private fun Timestamp(row: RateRow, metrics: RateLayoutMetrics, modifier: Modifier = Modifier) {
    val (date, time) = remember(row.observedAt) {
        val kst = row.observedAt.toLocalDateTime(TimeZone.of("Asia/Seoul"))
        "%02d-%02d".format(kst.monthNumber, kst.dayOfMonth) to "%02d:%02d".format(kst.hour, kst.minute)
    }
    Column(modifier, horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.Center) {
        Text(date, color = SecondaryText, fontSize = metrics.timestampFontSize, lineHeight = 14.sp, fontWeight = FontWeight.Medium)
        Text(time, color = SecondaryText, fontSize = metrics.timestampFontSize, lineHeight = 14.sp)
    }
}

/** Between the logo and the figure: iOS's `Spacer(minLength: 4)`. */
private val FIGURE_GAP = 4.dp

/** iOS `Color.gray.opacity(0.4)` — the edge of a non-reference bar whose brand fill is near black. */
private val DarkBrandBarEdge = Color(0xFF8E8E93).copy(alpha = 0.4f)

/** The bar's fill: the source's own brand colour, or a neutral one for a source we do not know. */
internal fun rateBarColorOf(id: String): Color = Color(
    Bank.fromCode(id)?.colorHex ?: Exchange.fromCode(id)?.colorHex ?: if (id == KRX_SOURCE) KRX_COLOR_HEX else 0xFF4A4A4A
)

/** Everything the row draws that can move. One fraction carries all of it. */
private data class RowFrame(
    val value: Double,
    val difference: Double,
    val low: Double,
    val high: Double
)

/**
 * Straight-line interpolation, in `Double`, with the ends returned exactly.
 *
 * `from + (to - from) * 1.0` is not `to`: measured, 3000.0 → 921.615 comes out as
 * `921.6149999999998`, which prints `921.61` for a row whose value is `921.62`. A fraction that has
 * finished is not an approximation of the target, so it does not go through the arithmetic at all.
 */
private fun lerp(from: RowFrame, to: RowFrame, fraction: Double): RowFrame = when {
    fraction >= 1.0 -> to
    fraction <= 0.0 -> from
    else -> RowFrame(
        value = from.value + (to.value - from.value) * fraction,
        difference = from.difference + (to.difference - from.difference) * fraction,
        low = from.low + (to.low - from.low) * fraction,
        high = from.high + (to.high - from.high) * fraction
    )
}

private fun formatDifference(difference: Double): String {
    val sign = if (difference >= 0) "+" else ""
    return "$sign${RateDisplay.format(difference)}"
}

private fun differenceColor(difference: Double): Color = when {
    difference > 0.005 -> PositiveColor
    difference < -0.005 -> NegativeColor
    else -> SecondaryText
}
