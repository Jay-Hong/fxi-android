package com.jay.fxi.ui.graph

import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.tween
import kotlinx.datetime.Instant

/**
 * The frames between two zooms that a double tap moves between (P-27).
 *
 * iOS animates its double tap — `GraphV2Section.handleDoubleTap` sets the window and the
 * tightened value axis inside one `withAnimation(.easeOut(duration: 0.25))` — so the chart
 * glides out to the whole day, or in to six hours, instead of jumping. A pinch or a drag follows
 * the finger and is never animated, there or here.
 *
 * Pure so that the frames can be checked on the JVM; the composable only drives the fraction.
 */
internal object GraphGlide {

    const val DURATION_MILLIS = 250

    /** Core Animation's ease-out, the curve SwiftUI's `.easeOut` draws. */
    val SPEC = tween<Float>(DURATION_MILLIS, easing = CubicBezierEasing(0f, 0f, 0.58f, 1f))

    /**
     * What to draw [fraction] of the way from [from], the plot on screen when the tap landed, to
     * [to], the plot the new zoom settles on.
     *
     * Both the window and the value axis move linearly, as they do in one SwiftUI transaction. The
     * axis is interpolated rather than re-derived from the window in between: a window part way
     * there would tighten onto its own extremes, and the last frame would then jump from those to
     * the target's axis. Where the axis does not depend on the window at all — more than one rate
     * series, or an index on screen — both ends carry the same range and nothing moves.
     */
    fun frame(
        from: GraphPlot,
        to: GraphPlot,
        fraction: Float,
        prepared: PreparedGraph,
        visibleIds: Set<String>,
        rightEdgeNow: Instant?
    ): GraphPlot {
        if (fraction >= 1f) return to
        val window = between(from.display, to.display, fraction)
        val mid = GraphProjection.plot(prepared, visibleIds, window.start..window.end, rightEdgeNow) ?: return to
        // An index line is folded onto this frame's own rate axis and its labels are read off whatever axis is drawn, so
        // the two only agree on the frame's own axis. With an index on screen the rate axis is the whole day's anyway, the
        // same at both ends, so nothing is lost by not interpolating it.
        if (mid.indexRange != null) return mid
        val end = to.valueRange ?: return mid
        // A toggle during the glide changes the lines at once, and the axis they were measured on goes with them: an
        // axis from the old selection could hold none of the new lines. The window keeps gliding; the axis is the new one.
        val sameSeries = from.lines.size == to.lines.size &&
            from.lines.indices.all { from.lines[it].seriesId == to.lines[it].seriesId }
        val start = if (sameSeries) from.valueRange ?: end else end
        val range = between(start, end, fraction)
        return mid.copy(
            valueRange = range,
            // The ladder belongs to rates; an index alone keeps its own column and no ladder.
            valueTicks = if (mid.valueTicks.isEmpty()) emptyList() else GraphAxis.valueTicks(range.start, range.endInclusive)
        )
    }

    internal fun between(from: TimeFrame, to: TimeFrame, fraction: Float): TimeFrame = TimeFrame(
        from.start + (to.start - from.start) * fraction.toDouble(),
        from.end + (to.end - from.end) * fraction.toDouble()
    )

    private fun between(
        from: ClosedFloatingPointRange<Double>,
        to: ClosedFloatingPointRange<Double>,
        fraction: Float
    ): ClosedFloatingPointRange<Double> {
        val f = fraction.toDouble()
        return (from.start + (to.start - from.start) * f)..(from.endInclusive + (to.endInclusive - from.endInclusive) * f)
    }
}
