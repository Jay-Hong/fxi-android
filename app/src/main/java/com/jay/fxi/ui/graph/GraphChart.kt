package com.jay.fxi.ui.graph

import androidx.compose.animation.core.animate
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.SemanticsPropertyKey
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.sp
import com.jay.fxi.domain.model.GraphPeriod
import com.jay.fxi.domain.model.GraphSource
import com.jay.fxi.ui.theme.SecondaryText
import kotlinx.datetime.Instant

/**
 * One framed chart for every visible series.
 *
 * It holds no state of its own. Everything that could be decided wrongly — which window, which
 * axis, what is folded onto what — was decided by [GraphProjection], which is testable on the JVM;
 * this only turns that into pixels.
 *
 * The zoom is passed in and handed back ([zoom]/[onZoom]) rather than kept here, so that it can
 * outlive this composable — the free screen replaces its content to go fullscreen, and a zoom that
 * lived in the chart would be thrown away on the way there and back. Gestures are attached only
 * when [onZoom] is given, and only on 1일.
 */
/**
 * A plain dismissal tap, for the places the zoom loop does not reach.
 *
 * The loop owns the tap wherever it runs, because on 1일 the same finger might be opening a zoom
 * and the answer has to wait out the double-tap window. Everywhere else — other periods, and the
 * two empty states that draw a message instead of a chart — there is nothing to arbitrate with, and
 * a tap should leave at once. Keeping both in this file is deliberate: split across the caller it
 * was already one early return away from a fullscreen nobody could tap out of.
 */
@Composable
private fun Modifier.dismissOnTap(onSingleTap: (() -> Unit)?): Modifier {
    val interaction = remember { MutableInteractionSource() }
    return if (onSingleTap == null) this
    else clickable(interactionSource = interaction, indication = null, onClick = onSingleTap)
}

@Composable
fun GraphChart(
    prepared: PreparedGraph,
    visibleIds: Set<String>,
    modifier: Modifier = Modifier,
    zoom: GraphZoomState = GraphZoomState(),
    onZoom: ((GraphZoomState) -> Unit)? = null,
    /** What a lone tap means here, or null if nothing. Fullscreen passes leaving; the card does not. */
    onSingleTap: (() -> Unit)? = null,
    emptyMessage: String = "표시할 그래프 데이터가 없습니다.",
    rightEdgeNow: Instant? = null
) {
    // The right edge the zoom follows, resolved the same way the projection resolves it — the
    // unpadded end of the data window, not the padded frame the x scale maps onto.
    val frame = remember(prepared, rightEdgeNow) { GraphFrame.resolve(prepared, rightEdgeNow) }
    val window = remember(zoom, frame, prepared.period, rightEdgeNow) { zoom.windowFor(frame, prepared.period) }
    val target = remember(prepared, visibleIds, window, rightEdgeNow) {
        GraphProjection.plot(prepared, visibleIds, window, rightEdgeNow)
    }
    // A double tap glides to its window instead of jumping there; see `GraphGlide`. Forgotten with
    // the period, because a glide that began on another period has nothing to glide from. The
    // effect runs before the early return below so that it occupies the same slot either way.
    var glideFrom by remember(prepared.period) { mutableStateOf<GraphPlot?>(null) }
    var glideFraction by remember { mutableFloatStateOf(1f) }
    var glides by remember { mutableIntStateOf(0) }
    // The tap this effect belongs to is taken when it is composed, not when it starts running: one that starts late reads
    // the number a newer tap already set. A new period restarts it too, and finds no glide.
    val run = glides
    LaunchedEffect(prepared.period, run) {
        if (glides != run || glideFrom == null) return@LaunchedEffect
        // A newer double tap restarts this effect, but only at the next recomposition: a frame of the old glide can still
        // land after the tap has set its own start, and the old ending could clear it. Each write checks it is still current.
        animate(0f, 1f, animationSpec = GraphGlide.SPEC) { value, _ -> if (glides == run) glideFraction = value }
        if (glides == run) glideFrom = null
    }
    val from = glideFrom
    val plot = remember(target, from, glideFraction, prepared, visibleIds, rightEdgeNow) {
        if (from == null || target == null) target
        else GraphGlide.frame(from, target, glideFraction, prepared, visibleIds, rightEdgeNow)
    }
    if (plot == null || plot.isEmpty) {
        // No loop here at all, so the tap is unconditional — including on 1일.
        Box(modifier.dismissOnTap(onSingleTap), contentAlignment = Alignment.Center) {
            Text(emptyMessage, color = SecondaryText, fontSize = 12.sp)
        }
        return
    }

    val measurer = rememberTextMeasurer()
    val axisStyle = TextStyle(fontSize = 10.sp, color = SecondaryText, fontFeatureSettings = "tnum")
    val indexStyle = remember {
        TextStyle(
            fontSize = 10.sp,
            color = Color(GraphSource.DXY.colorHex).copy(alpha = 0.85f),
            fontFeatureSettings = "tnum"
        )
    }
    val density = LocalDensity.current
    // The gestures start from the window that is **on screen**, not the one that was stored. If the
    // clamp above moved or dropped a restored window, handing the raw one to the reducer would make
    // the first touch jump back to it — the drag would look dead and a pinch would anchor somewhere
    // the user is not looking. Worse, a window the clamp dropped entirely would still read as
    // `isZoomed`, so a one-finger drag would be eaten as a pan while the chart shows the whole day.
    // Nothing needs writing back: the first gesture emits a fresh state and the stored one catches
    // up.
    val effectiveZoom = remember(zoom, window) {
        if (window == null) GraphZoomState() else zoom.copy(visible = window)
    }
    val gestures = rememberGraphZoomGestures(
        enabled = onZoom != null,
        period = prepared.period,
        plot = plot,
        zoom = effectiveZoom,
        // Any gesture that moves the zoom ends a glide still in flight: a pinch or a drag follows
        // the finger from where the zoom now is. A double tap starts its own glide just after.
        onZoom = { next -> glideFrom = null; onZoom?.invoke(next) },
        onSingleTap = onSingleTap,
        onDoubleTap = { glideFrom = plot; glideFraction = 0f; glides++ }
    )

    // The loop reports the dismissal only where it actually runs: on 1일, and only when zoom is
    // wired at all. Anywhere else it returns without reading a single event, so the tap needs its
    // own node. Both halves of that condition matter — a caller that asked for a dismissal but no
    // zoom would otherwise get neither, and a chart with no way out looks perfectly fine.
    val loopOwnsTheTap = onZoom != null && prepared.period == GraphPeriod.ONE_DAY
    // The loop answers fingers, not assistive technology: it reads raw pointer events and reports
    // nothing to the semantics tree, while `clickable` contributes an activation action for free.
    // Without this the one period that zooms would be the one period a screen reader cannot close,
    // which is the sort of gap that only shows up when someone depends on it.
    val dismissal = when {
        !loopOwnsTheTap -> Modifier.dismissOnTap(onSingleTap)
        onSingleTap == null -> Modifier
        else -> Modifier.semantics { onClick(label = "닫기") { onSingleTap(); true } }
    }
    Canvas(
        modifier.then(dismissal).then(gestures).semantics {
            contentDescription = plot.describe()
            this[GraphShownWindow] = plot.display
        }
    ) {
        // Shared with the gestures rather than computed here: see `GraphPlotGeometry`.
        val plotted = GraphPlotGeometry.area(
            widthPx = size.width,
            heightPx = size.height,
            hasIndex = plot.indexRange != null,
            density = density.density
        )
        if (plotted.isEmpty) return@Canvas
        val area = Rect(plotted.left, plotted.top, plotted.right, plotted.bottom)

        drawGridlines(plot, area, measurer, axisStyle)
        // Bands first so no line is buried under a neighbour's shading.
        plot.lines.forEach { line -> drawBand(line, plot, area) }
        plot.lines.forEach { line -> drawLine(line, plot, area, density.density) }
        drawValueLabels(plot, area, measurer, axisStyle, size.width)
        drawIndexLabels(plot, area, measurer, indexStyle)
    }
}

private fun DrawScope.drawGridlines(
    plot: GraphPlot,
    area: Rect,
    measurer: TextMeasurer,
    style: TextStyle
) {
    val gridColor = SecondaryText.copy(alpha = 0.15f)
    plot.valueTicks.forEach { tick ->
        val range = plot.valueRange ?: return@forEach
        if (tick.value < range.start || tick.value > range.endInclusive) return@forEach
        val y = area.top + GraphProjection.yOf(tick.value, range) * area.height
        drawLine(gridColor, Offset(area.left, y), Offset(area.right, y), strokeWidth = 1f)
    }
    plot.xTicks.forEach { tick ->
        val x = area.left + GraphProjection.xOf(tick.ts, plot.display) * area.width
        if (x < area.left || x > area.right) return@forEach
        drawLine(gridColor, Offset(x, area.top), Offset(x, area.bottom), strokeWidth = 1f)
        if (!tick.showLabel) return@forEach
        val laid = measurer.measure(tick.label, style)
        drawText(laid, topLeft = Offset(x - laid.size.width / 2f, area.bottom + 2f))
    }
}

private fun DrawScope.drawBand(line: GraphPlotLine, plot: GraphPlot, area: Rect) {
    val range = plot.valueRange ?: return
    // P-23: one shaded piece per run of observed spread (iOS `segmentedBands`), at iOS's 0.35.
    line.bandSegments.forEach { segment ->
        // The same rule the line uses: keep the shoulders that straddle the window, or the band stops
        // short of the edge the line runs to.
        val visible = GraphProjection.visibleBandSpan(segment, plot.display)
        if (visible.size < 2) return@forEach
        val path = Path()
        visible.forEachIndexed { index, point ->
            val x = area.left + GraphProjection.xOf(point.ts, plot.display) * area.width
            val y = area.top + GraphProjection.yOf(point.high, range) * area.height
            if (index == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        visible.asReversed().forEach { point ->
            val x = area.left + GraphProjection.xOf(point.ts, plot.display) * area.width
            val y = area.top + GraphProjection.yOf(point.low, range) * area.height
            path.lineTo(x, y)
        }
        path.close()
        clipRect(area.left, area.top, area.right, area.bottom) {
            drawPath(path, Color(line.style.colorHex).copy(alpha = BAND_ALPHA))
        }
    }
}

/**
 * The window the chart is drawing at this frame, for device tests of the double-tap glide.
 *
 * A custom key, so assistive technology never sees it; what a screen reader hears is [describe].
 */
internal val GraphShownWindow = SemanticsPropertyKey<TimeFrame>("GraphShownWindow")

/** The opacity of the band `AreaMark` in iOS `GraphV2Section.chartMarks`. */
internal const val BAND_ALPHA = 0.35f

private fun DrawScope.drawLine(line: GraphPlotLine, plot: GraphPlot, area: Rect, density: Float) {
    val range = plot.valueRange ?: return
    val points = GraphProjection.visibleSpan(line.points, plot.display)
    if (points.isEmpty()) return
    val color = Color(line.style.colorHex)
    if (points.size == 1) {
        val point = points.single()
        val x = area.left + GraphProjection.xOf(point.ts, plot.display) * area.width
        val y = area.top + GraphProjection.yOf(point.rate, range) * area.height
        clipRect(area.left, area.top, area.right, area.bottom) {
            drawCircle(color, radius = 2.5f * density, center = Offset(x, y))
        }
        return
    }
    val path = Path()
    points.forEachIndexed { index, point ->
        val x = area.left + GraphProjection.xOf(point.ts, plot.display) * area.width
        val y = area.top + GraphProjection.yOf(point.rate, range) * area.height
        if (index == 0) path.moveTo(x, y) else path.lineTo(x, y)
    }
    clipRect(area.left, area.top, area.right, area.bottom) {
        drawPath(path, color, style = Stroke(width = line.style.lineWidthDp * density, cap = StrokeCap.Round))
    }
}

private fun DrawScope.drawValueLabels(
    plot: GraphPlot,
    area: Rect,
    measurer: TextMeasurer,
    style: TextStyle,
    width: Float
) {
    val range = plot.valueRange ?: return
    plot.valueTicks.forEach { tick ->
        if (tick.value < range.start || tick.value > range.endInclusive) return@forEach
        val y = area.top + GraphProjection.yOf(tick.value, range) * area.height
        val laid = measurer.measure(tick.label, style)
        drawText(laid, topLeft = Offset(width - laid.size.width - 4f, y - laid.size.height / 2f))
    }
}

/** The index keeps its own numbers on the left, so a folded line is still readable as an index. */
private fun DrawScope.drawIndexLabels(
    plot: GraphPlot,
    area: Rect,
    measurer: TextMeasurer,
    style: TextStyle
) {
    val rates = plot.valueRange ?: return
    val index = plot.indexRange ?: return
    plot.indexTicks.forEach { tick ->
        val folded = GraphAxis.normalizeIndexValue(
            tick.value, rates.start, rates.endInclusive, index.start, index.endInclusive
        )
        val y = area.top + GraphProjection.yOf(folded, rates) * area.height
        if (y < area.top || y > area.bottom) return@forEach
        val laid = measurer.measure(tick.label, style)
        drawText(laid, topLeft = Offset(2f, y - laid.size.height / 2f))
    }
}

/**
 * What a screen reader hears.
 *
 * The numbers are the **observed** extremes, not the axis range. The axis is padded by design —
 * five per cent on each side — so reading it out as "최저/최고" reports values no series reached.
 * That is the same mistake a per-series caption made before this chart replaced it, and losing it
 * once was enough.
 */
internal fun GraphPlot.describe(): String {
    val names = lines.filter { it.points.isNotEmpty() }.joinToString(", ") { it.style.label }
    val range = observed?.let { " 최저 %.2f 최고 %.2f".format(it.start, it.endInclusive) }.orEmpty()
    return "환율 추이 그래프. $names.$range"
}
