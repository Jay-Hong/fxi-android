package com.jay.fxi.ui.graph

import com.jay.fxi.domain.model.FreeGraph
import com.jay.fxi.domain.model.FreeGraphPoint
import com.jay.fxi.domain.model.FreeGraphSeries
import com.jay.fxi.domain.model.GraphPeriod
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlinx.datetime.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * P-27: the frames a double tap glides through, from the chart on screen to the zoom it settles on — the window and the
 * value axis moving together, as iOS animates them in one transaction.
 */
class GraphGlideTest {

    private val midnight = Instant.parse("2026-09-08T00:00:00Z")

    private fun rising(id: String, axis: String?, base: Double) = FreeGraphSeries(
        seriesId = id, label = id, axisGroup = axis,
        points = (0..143).map { FreeGraphPoint(midnight + (it * 10).minutes, base + it * 0.1, null, null) }
    )

    private fun prepared(vararg series: FreeGraphSeries) = GraphPreparedBuilder.build(
        FreeGraph(
            bucketSize = null, series = series.toList(), domainStartAt = midnight, domainEndAt = midnight + 24.hours,
            liveDomainMode = "rolling"
        ),
        GraphPeriod.ONE_DAY
    )

    private val rate = setOf("investing.usd")
    private val sixHours = (midnight + 3.hours)..(midnight + 9.hours)

    @Test
    fun theFirstFrameIsTheChartOnScreen() {
        val p = prepared(rising("investing.usd", "krw", 1400.0))
        val from = GraphProjection.plot(p, rate)!!
        val to = GraphProjection.plot(p, rate, sixHours)!!
        val first = GraphGlide.frame(from, to, 0f, p, rate, null)
        assertEquals(from.display, first.display)
        assertEquals(from.valueRange, first.valueRange)
        assertEquals(from.valueTicks, first.valueTicks)
    }

    @Test
    fun theLastFrameIsTheZoomItself() {
        val p = prepared(rising("investing.usd", "krw", 1400.0))
        val from = GraphProjection.plot(p, rate)!!
        val to = GraphProjection.plot(p, rate, sixHours)!!
        assertSame(to, GraphGlide.frame(from, to, 1f, p, rate, null))
    }

    /**
     * Half way, the window and the axis are each half way — the axis interpolated, not re-tightened onto the half-way
     * window's own extremes, which would leave the last frame to jump onto the target's axis.
     */
    @Test
    fun halfWayTheWindowAndTheAxisAreHalfWay() {
        val p = prepared(rising("investing.usd", "krw", 1400.0))
        val from = GraphProjection.plot(p, rate)!!
        val to = GraphProjection.plot(p, rate, sixHours)!!
        val mid = GraphGlide.frame(from, to, 0.5f, p, rate, null)

        assertEquals(from.display.start + (to.display.start - from.display.start) / 2, mid.display.start)
        assertEquals(from.display.end + (to.display.end - from.display.end) / 2, mid.display.end)
        val range = mid.valueRange!!
        assertEquals((from.valueRange!!.start + to.valueRange!!.start) / 2, range.start, 1e-9)
        assertEquals((from.valueRange!!.endInclusive + to.valueRange!!.endInclusive) / 2, range.endInclusive, 1e-9)
        assertEquals(GraphAxis.valueTicks(range.start, range.endInclusive), mid.valueTicks)
        val retightened = GraphProjection.plot(p, rate, mid.display.start..mid.display.end)!!.valueRange!!
        assertTrue("premise: re-deriving the axis would differ here", retightened != range)
    }

    /** Back out, the same: the zoom is where it starts and the whole day where it ends. */
    @Test
    fun outIsTheSameGlideBackwards() {
        val p = prepared(rising("investing.usd", "krw", 1400.0))
        val zoomed = GraphProjection.plot(p, rate, sixHours)!!
        val whole = GraphProjection.plot(p, rate)!!
        val mid = GraphGlide.frame(zoomed, whole, 0.5f, p, rate, null)
        assertTrue(mid.display.start < zoomed.display.start && mid.display.start > whole.display.start)
        assertTrue(mid.display.end > zoomed.display.end && mid.display.end < whole.display.end)
        assertSame(whole, GraphGlide.frame(zoomed, whole, 1f, p, rate, null))
    }

    /** An index alone owns the axis and labels it in its own column: no rate ladder appears half way. */
    @Test
    fun anIndexAloneKeepsNoRateLadder() {
        val p = prepared(rising("dxy", "index", 99.0))
        val ids = setOf("dxy")
        val from = GraphProjection.plot(p, ids)!!
        val to = GraphProjection.plot(p, ids, sixHours)!!
        assertTrue("premise: an index alone draws no rate ladder", from.valueTicks.isEmpty() && to.valueTicks.isEmpty())
        assertTrue(GraphGlide.frame(from, to, 0.5f, p, ids, null).valueTicks.isEmpty())
    }

    /** A toggle during the glide swaps the lines at once and the axis goes with them; the window keeps gliding. */
    @Test
    fun aToggleMidGlideTakesTheNewSelectionsAxis() {
        val p = prepared(rising("investing.usd", "krw", 1400.0), rising("kb.usd", "krw", 1500.0))
        val now = setOf("kb.usd")
        val from = GraphProjection.plot(p, rate)!!
        val to = GraphProjection.plot(p, now, sixHours)!!
        assertTrue("premise: the two selections sit on different axes", from.valueRange != to.valueRange)
        val mid = GraphGlide.frame(from, to, 0.5f, p, now, null)
        assertEquals(from.display.start + (to.display.start - from.display.start) / 2, mid.display.start)
        assertEquals(to.valueRange, mid.valueRange)
        assertEquals(listOf("kb.usd"), mid.lines.map { it.seriesId })
    }

    /** Switching to an index alone mid-glide draws it on its own axis, not half way from a rate axis it is nowhere near. */
    @Test
    fun aToggleToAnIndexAloneDrawsItOnItsOwnAxis() {
        val p = prepared(rising("investing.usd", "krw", 1400.0), rising("dxy", "index", 99.0))
        val index = setOf("dxy")
        val from = GraphProjection.plot(p, rate)!!
        val to = GraphProjection.plot(p, index, sixHours)!!
        val mid = GraphGlide.frame(from, to, 0.5f, p, index, null)
        val axis = mid.valueRange!!
        assertEquals(GraphProjection.plot(p, index, mid.display.start..mid.display.end)!!.valueRange, axis)
        assertTrue("the index line lies on the axis it is drawn against", mid.lines.single().points.all { it.rate in axis })
    }

    /**
     * With an index on screen every frame keeps its own axis, because the index line is folded onto it: an interpolated
     * axis would draw the line somewhere its own labels do not say. New data arriving mid-glide is how the two ends of
     * the same selection come to differ.
     */
    @Test
    fun anIndexOnScreenKeepsEachFramesOwnAxis() {
        val ids = setOf("investing.usd", "dxy")
        val before = prepared(rising("investing.usd", "krw", 1400.0), rising("dxy", "index", 99.0))
        val after = prepared(rising("investing.usd", "krw", 1410.0), rising("dxy", "index", 99.0))
        val from = GraphProjection.plot(before, ids)!!
        val to = GraphProjection.plot(after, ids, sixHours)!!
        assertTrue("premise: the data moved the rate axis since the glide began", from.valueRange != to.valueRange)
        val mid = GraphGlide.frame(from, to, 0.5f, after, ids, null)
        assertEquals(GraphProjection.plot(after, ids, mid.display.start..mid.display.end)!!.valueRange, mid.valueRange)
    }
}
