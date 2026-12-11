package com.jay.fxi.ui.graph

import com.jay.fxi.domain.model.FreeGraph
import com.jay.fxi.domain.model.FreeGraphPoint
import com.jay.fxi.domain.model.FreeGraphSeries
import com.jay.fxi.domain.model.GraphPeriod
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlinx.datetime.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * P-23: the shaded band is cut into pieces wherever no spread was observed between two band points, as iOS cuts it
 * (`GraphBucketMath.segmentedBands`), so the fill never bridges a stretch that carried only a close.
 */
class GraphBandSegmentsTest {

    private val midnight = Instant.parse("2026-09-08T00:00:00Z")
    private val bucket = 10.minutes

    private fun at(minutes: Int) = BandPoint(midnight + minutes.minutes, 1400.0, 1401.0)

    @Test
    fun noBandIsNoPiece() {
        assertEquals(emptyList<List<BandPoint>>(), GraphProjection.bandSegments(emptyList(), bucket))
    }

    @Test
    fun pointsOneBucketApartAreOnePiece() {
        val band = (0..5).map { at(it * 10) }
        assertEquals(listOf(band), GraphProjection.bandSegments(band, bucket))
    }

    /** The cut is strictly beyond one and a half buckets: exactly 1.5 stays in the piece, a second more starts a new one. */
    @Test
    fun theCutIsStrictlyBeyondOneAndAHalfBuckets() {
        val first = at(0)
        val atTheLimit = BandPoint(first.ts + bucket * 1.5, 1400.0, 1401.0)
        assertEquals(listOf(listOf(first, atTheLimit)), GraphProjection.bandSegments(listOf(first, atTheLimit), bucket))

        val beyond = BandPoint(first.ts + bucket * 1.5 + 1.seconds, 1400.0, 1401.0)
        assertEquals(listOf(listOf(first), listOf(beyond)), GraphProjection.bandSegments(listOf(first, beyond), bucket))
    }

    /**
     * High/low, then a bucket that carried only a close, then high/low again: no spread was seen in the middle, so the band
     * stops on both sides of it — and a piece of one point encloses no area, so nothing is shaded there. Before P-23 the fill
     * ran straight from the first spread to the third. The line still passes through the close.
     */
    @Test
    fun aCloseOnlyBucketBreaksTheBand() {
        val series = FreeGraphSeries(
            seriesId = "investing.usd", label = "인베스팅", axisGroup = "krw",
            points = listOf(
                FreeGraphPoint(midnight, 1400.0, 1405.0, 1395.0),
                FreeGraphPoint(midnight + 10.minutes, 1400.0, null, null),
                FreeGraphPoint(midnight + 20.minutes, 1400.0, 1405.0, 1395.0)
            )
        )
        val prepared = GraphPreparedBuilder.build(
            FreeGraph(
                bucketSize = null, series = listOf(series), domainStartAt = midnight, domainEndAt = midnight + 24.hours,
                liveDomainMode = "rolling"
            ),
            GraphPeriod.ONE_DAY
        )
        val line = GraphProjection.plot(prepared, setOf("investing.usd"))!!.lines.single()

        assertEquals("premise: both spreads are band points", 2, line.band.size)
        assertEquals(listOf(listOf(line.band[0]), listOf(line.band[1])), line.bandSegments)
        // A piece of one point shades nothing, so it cannot stretch the reading either: what is on screen is the flat line.
        val observed = GraphProjection.plot(prepared, setOf("investing.usd"))!!.observed!!
        assertEquals(1400.0, observed.start, 1e-9)
        assertEquals(1400.0, observed.endInclusive, 1e-9)
    }

    /** The plot cuts with its own period's bucket: an hour apart is one piece on 1주 and two on 1일. */
    @Test
    fun thePieceSizeIsThePeriodsBucket() {
        val band = listOf(at(0), at(60))
        assertEquals(1, GraphProjection.bandSegments(band, GraphPreparedBuilder.bucketFor(GraphPeriod.ONE_WEEK)).size)
        assertEquals(2, GraphProjection.bandSegments(band, GraphPreparedBuilder.bucketFor(GraphPeriod.ONE_DAY)).size)
        assertTrue(GraphProjection.bandSegments(band, GraphPreparedBuilder.bucketFor(GraphPeriod.ONE_DAY)).all { it.size == 1 })
    }
}
