package com.jay.fxi.ui.alert

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jay.fxi.ui.theme.InputBackground
import com.jay.fxi.ui.theme.Primary
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.math.abs

/**
 * The −/＋ steps of the threshold inputs — bank, tether, kimchi and comparison — ported from iOS `ThresholdStepPolicy`
 * (2026-07-11). Every value is a whole number of 1/[scale] units, so no float drift reaches the field. The whole won is the
 * [coarse] step in each.
 */
internal enum class ThresholdStepPolicy(val scale: Long, val fine: Long, val coarse: Long, val snap: Long?) {
    /** Bank rates: 0.01 input; a tap snaps a second decimal to the 0.1 boundary, else moves 0.1. */
    BANK(scale = 100, fine = 10, coarse = 100, snap = 10),

    /** iOS `.fx`: the kimchi spread in its default range and an FX comparison, on the 0.1 grid with no snap (polish r2 U6). */
    FX(scale = 10, fine = 1, coarse = 10, snap = null),

    /** Tether prices, tether comparisons and the wide kimchi range: the whole won, one at a time, faster the longer it is held. */
    INTEGER(scale = 1, fine = 1, coarse = 1, snap = null);

    internal companion object {
        const val PAUSE_MS = 500L
        const val FINE_MS = 110L

        /** The 1원 intervals of a hold, the last repeated: 300 ×5, then 180 ×10, then 80. */
        val COARSE_MS: List<Long> = List(5) { 300L } + List(10) { 180L } + 80L

        /** Beyond this a value is left alone rather than scaled into a Long (iOS `maxSteppableMagnitude`). */
        const val MAX_MAGNITUDE = 1e15
    }
}

/**
 * One press of a step button. [tap] is a short press; [next] is each tick of a hold, with the delay before the following one.
 * A hold on a decimal moves 0.1 to the next whole won, pauses there, then moves 1원 at shortening intervals; a hold on a whole
 * won starts at 1원. A value is kept inside [range], or at or above zero without one.
 */
internal class ThresholdStepEngine(
    private val policy: ThresholdStepPolicy,
    private val range: ClosedFloatingPointRange<Double>?
) {
    data class Step(val value: Double, val delayMs: Long)

    private var coarse = false
    private var snapped = false
    private var coarseTick = 0

    fun tap(current: Double, direction: Int): Double {
        if (!current.isFinite() || abs(current) >= ThresholdStepPolicy.MAX_MAGNITUDE) return current
        val dir = if (direction >= 0) 1L else -1L
        val scaled = scaledUnits(current)
        val snap = policy.snap
        return clamp(
            when {
                policy.fine == policy.coarse -> scaled + dir * policy.coarse
                snap != null && mod(scaled, snap) != 0L -> snapTo(scaled, snap, dir)
                else -> scaled + dir * policy.fine
            }
        )
    }

    fun next(current: Double, direction: Int): Step {
        if (!current.isFinite() || abs(current) >= ThresholdStepPolicy.MAX_MAGNITUDE) return Step(current, 100L)
        val dir = if (direction >= 0) 1L else -1L
        var scaled = scaledUnits(current)
        if (policy.fine == policy.coarse) return Step(clamp(scaled + dir * policy.coarse), coarseDelay())
        if (coarse) return Step(clamp(scaled + dir * policy.coarse), coarseDelay())
        val snap = policy.snap
        if (snap != null && !snapped && mod(scaled, snap) != 0L) {
            snapped = true
            scaled = snapTo(scaled, snap, dir)
            return arrive(scaled)
        }
        snapped = true
        if (mod(scaled, policy.coarse) == 0L) {
            coarse = true
            coarseTick = 0
            return Step(clamp(scaled + dir * policy.coarse), coarseDelay())
        }
        return arrive(scaled + dir * policy.fine)
    }

    /**
     * A hold's first tick made by the caller rather than [next] — a kimchi or comparison value stored off this grid, set onto
     * it: the hold goes on from [value] as if a fine move had just ended there (on a whole won it pauses and turns coarse; on
     * the integer grid it waits the first coarse interval).
     */
    fun landed(value: Double): Step {
        if (!value.isFinite() || abs(value) >= ThresholdStepPolicy.MAX_MAGNITUDE) return Step(value, 100L)
        val scaled = scaledUnits(value)
        snapped = true
        if (policy.fine == policy.coarse) return Step(clamp(scaled), coarseDelay())
        return arrive(scaled)
    }

    /** A fine move's result: on a whole won it pauses there and turns coarse, else it waits the fine interval. */
    private fun arrive(scaled: Long): Step {
        if (mod(scaled, policy.coarse) != 0L) return Step(clamp(scaled), ThresholdStepPolicy.FINE_MS)
        coarse = true
        coarseTick = 0
        return Step(clamp(scaled), ThresholdStepPolicy.PAUSE_MS)
    }

    private fun coarseDelay(): Long = ThresholdStepPolicy.COARSE_MS[minOf(coarseTick++, ThresholdStepPolicy.COARSE_MS.lastIndex)]

    private fun snapTo(scaled: Long, snap: Long, dir: Long): Long {
        val rem = mod(scaled, snap)
        return if (dir > 0) scaled - rem + snap else scaled - rem
    }

    private fun clamp(scaled: Long): Double {
        val value = scaled.toDouble() / policy.scale
        return if (range != null) minOf(maxOf(value, range.start), range.endInclusive) else maxOf(0.0, value)
    }

    private fun mod(a: Long, m: Long): Long = ((a % m) + m) % m

    /** `current` in policy units, rounded half away from zero as Swift's `rounded()` is (`Math.round` takes -0.5 to 0). */
    private fun scaledUnits(current: Double): Long {
        val scaled = current * policy.scale
        return if (scaled < 0.0) -Math.round(-scaled) else Math.round(scaled)
    }
}

internal object ThresholdStepTags {
    const val MINUS = "threshold-step-minus"
    const val PLUS = "threshold-step-plus"
    /** S10-31: the box itself, so a test can hold its height against the condition button beside it. */
    const val BOX = "threshold-step-box"
}

/** A hold begins after this long down without moving (iOS `minimumPressDuration` 0.16). */
private const val HOLD_START_MS = 160L

/**
 * S10-31: the threshold row's height in all four alert editors — this box and the condition button beside it. iOS draws 56pt;
 * a dp on the phones measured is about 8% larger than an iPhone point, so 52dp keeps the iOS size.
 */
internal val ALERT_THRESHOLD_ROW_HEIGHT = 52.dp

/**
 * The threshold input box of iOS: −, [content] (the field), ＋, on the input background. [current] is read on each step, so a
 * hold follows the field as it changes; [onStep] receives each new value.
 */
@Composable
internal fun ThresholdStepperBox(
    policy: ThresholdStepPolicy,
    range: ClosedFloatingPointRange<Double>?,
    enabled: Boolean,
    current: () -> Double,
    onStep: (Double) -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable RowScope.() -> Unit
) {
    Row(
        modifier = modifier.height(ALERT_THRESHOLD_ROW_HEIGHT).testTag(ThresholdStepTags.BOX).clip(RoundedCornerShape(12.dp))
            .background(InputBackground).padding(horizontal = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        ThresholdStepButton(-1, policy, range, enabled, current, onStep)
        content()
        ThresholdStepButton(1, policy, range, enabled, current, onStep)
    }
}

/** A1: the value the bank and tether fields must show whole — four digits, a point and two decimals (iOS `fieldMinWidth`). */
private const val THRESHOLD_FIT_SAMPLE = "8888.88"

/** The bank and tether threshold field's text; [ThresholdConditionRow] measures [THRESHOLD_FIT_SAMPLE] in it. */
internal val ThresholdValueStyle = TextStyle(
    fontSize = 22.sp,
    fontWeight = FontWeight.SemiBold,
    fontFamily = FontFamily.Monospace,
    textAlign = TextAlign.Center
)

/**
 * A1: the bank and tether threshold row. The [box] ([ThresholdStepperBox]) and its [condition] button sit 12dp apart, unless
 * that leaves the field less than [THRESHOLD_FIT_SAMPLE] and 4dp of cursor room; then the box takes the row and the button
 * goes under it, 8dp down, at the start (iOS `ThresholdConditionLayout`). A 320dp window cut `1470.10` to `147(`, and the
 * app's 1.1 font cap leaves the width the only cause. The 4dp only decides: a row that fits is laid out as the old `Row` with
 * a weighted box was. Comparison and kimchi show a value they do not edit and keep S10-29's shrinking text.
 */
@Composable
internal fun ThresholdConditionRow(box: @Composable () -> Unit, condition: @Composable () -> Unit) {
    val measurer = rememberTextMeasurer()
    Layout(contents = listOf(box, condition), modifier = Modifier.fillMaxWidth()) { (boxes, conditions), constraints ->
        val button = conditions.single().measure(Constraints(maxHeight = constraints.maxHeight))
        val spacing = 12.dp.roundToPx()
        val sample = measurer.measure(THRESHOLD_FIT_SAMPLE, ThresholdValueStyle, softWrap = false, maxLines = 1).size.width
        // The box around the field: 10dp padding, the 44dp steps and the 8dp gaps on each side (`ThresholdStepperBox`).
        val boxNeed = sample + 2 * 10.dp.roundToPx() + 2 * 44.dp.roundToPx() + 2 * 8.dp.roundToPx() + 4.dp.roundToPx()
        val need = boxNeed + spacing + button.width
        val width = if (constraints.hasBoundedWidth) constraints.maxWidth else need
        if (width >= need) {
            val boxWidth = width - spacing - button.width
            val field = boxes.single().measure(Constraints(boxWidth, boxWidth, 0, constraints.maxHeight))
            val height = maxOf(field.height, button.height)
            layout(width, height) {
                field.placeRelative(0, Alignment.CenterVertically.align(field.height, height))
                button.placeRelative(width - button.width, Alignment.CenterVertically.align(button.height, height))
            }
        } else {
            val field = boxes.single().measure(Constraints(width, width, 0, constraints.maxHeight))
            val gap = 8.dp.roundToPx()
            layout(width, field.height + gap + button.height) {
                field.placeRelative(0, 0)
                button.placeRelative(0, field.height + gap)
            }
        }
    }
}

/**
 * A tap moves one step; a hold of [HOLD_START_MS] runs [ThresholdStepEngine.next] until the finger lifts, leaves the button
 * by 12 dp or is taken by a scroll. Ticks already applied stay.
 */
@Composable
private fun ThresholdStepButton(
    direction: Int,
    policy: ThresholdStepPolicy,
    range: ClosedFloatingPointRange<Double>?,
    enabled: Boolean,
    current: () -> Double,
    onStep: (Double) -> Unit
) {
    val read by rememberUpdatedState(current)
    val write by rememberUpdatedState(onStep)
    // A quote tick can move the range mid-hold. Read, not keyed: a new key would restart the gesture and drop the hold.
    val latestRange by rememberUpdatedState(range)
    val tapStep = { write(ThresholdStepEngine(policy, latestRange).tap(read(), direction)) }
    Box(
        modifier = Modifier.size(width = 44.dp, height = 36.dp)
            .clip(RoundedCornerShape(8.dp))
            .background(Primary.copy(alpha = 0.12f))
            .testTag(if (direction > 0) ThresholdStepTags.PLUS else ThresholdStepTags.MINUS)
            .semantics {
                contentDescription = if (direction > 0) "올리기" else "내리기"
                role = Role.Button
                if (enabled) onClick { tapStep(); true } else disabled()
            }
            .pointerInput(enabled, policy) {
                if (enabled) coroutineScope {
                    val gestureScope = this
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        val slop = 12.dp.toPx()
                        var held = false
                        val hold = gestureScope.launch {
                            delay(HOLD_START_MS)
                            held = true
                            val engine = ThresholdStepEngine(policy, latestRange)
                            while (isActive) {
                                val step = engine.next(read(), direction)
                                write(step.value)
                                delay(maxOf(step.delayMs, 1L))
                            }
                        }
                        var left = false
                        try {
                            while (true) {
                                // The final pass sees a scroll's claim on the pointer, made after this button's main pass.
                                val event = awaitPointerEvent(PointerEventPass.Final)
                                val pointer = event.changes.firstOrNull { it.id == down.id } ?: break
                                if (pointer.isConsumed || (pointer.position - down.position).getDistance() > slop) {
                                    left = true
                                    hold.cancel()
                                }
                                if (!pointer.pressed) {
                                    if (!held && !left) {
                                        pointer.consume()
                                        tapStep()
                                    }
                                    break
                                }
                            }
                        } finally {
                            hold.cancel()
                        }
                    }
                }
            },
        contentAlignment = Alignment.Center
    ) {
        Icon(
            imageVector = if (direction > 0) Icons.Filled.Add else Icons.Filled.Remove,
            contentDescription = null,
            tint = if (enabled) Primary else Primary.copy(alpha = 0.4f),
            modifier = Modifier.size(18.dp)
        )
    }
}
