package com.jay.fxi.ui.free

import com.jay.fxi.data.free.FreeSnapshotEntry
import com.jay.fxi.data.free.FreeSnapshotFreshness
import com.jay.fxi.data.free.FreeSnapshotKey
import com.jay.fxi.data.free.FreeSnapshotReadState
import com.jay.fxi.domain.model.ExchangeRate
import com.jay.fxi.domain.model.FreeGraph
import com.jay.fxi.domain.model.FreeRate
import com.jay.fxi.domain.model.FreeSnapshot
import com.jay.fxi.domain.model.FreeTab
import com.jay.fxi.domain.model.GraphPeriod
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlinx.datetime.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * ② (POLISH_PLAN_R2 agreed row): the free table and the as_of it was read at are one pair (P-68), the header's three time
 * lines (U4 / P-6 / P-70), and the floating subscribe bar's title (P-1).
 */
class FreeTableTimeTest {
    private val t1 = Instant.parse("2026-12-11T00:30:00Z") // 09:30 KST
    private val t2 = Instant.parse("2026-12-11T06:30:00Z") // 15:30 KST
    private val t3 = Instant.parse("2026-12-11T08:00:00Z") // 17:00 KST

    private fun snap(tab: String, period: GraphPeriod, asOf: Instant, kb: Double) = FreeSnapshot(
        tab = tab, period = period, asOf = asOf, generatedAt = asOf + 1.minutes, refreshNotBefore = asOf + 48.hours,
        rate = FreeRate.Flat("$tab-krw", listOf(ExchangeRate("$tab-krw", "kb", kb, asOf - 1.hours))),
        graph = FreeGraph(null, emptyList())
    )

    private fun entry(s: FreeSnapshot, freshness: FreeSnapshotFreshness = FreeSnapshotFreshness.FRESH) =
        FreeSnapshotKey(s.tab, s.period) to FreeSnapshotEntry(s, freshness)

    private fun state(
        period: GraphPeriod,
        vararg entries: Pair<FreeSnapshotKey, FreeSnapshotEntry>,
        tab: FreeTab = FreeTab.USD,
        readUid: String = "u1",
        held: Pair<FreeSnapshotKey, FreeSnapshotEntry>? = null
    ) = FreeSnapshotUiState.from(
        "u1", tab, period, FreeSnapshotReadState(readUid, entries.toMap()), emptySet(), held = held?.second
    )

    private fun assertNoTable(label: String, s: FreeSnapshotUiState) {
        assertNull("$label: no table time", s.tableAsOf)
        assertTrue("$label: no rows", s.rateSections.isEmpty())
        assertTrue("$label: no editors", s.rowEditors.isEmpty())
        assertFalse("$label: not delayed", s.tableDelayed)
    }

    @Test fun `a period that has not landed keeps the table with its own as_of, and the landed one replaces both`() {
        val day = snap("usd", GraphPeriod.ONE_DAY, t1, 1400.0)
        val week = snap("usd", GraphPeriod.ONE_WEEK, t2, 1410.0)
        val shown = state(GraphPeriod.ONE_DAY, entry(day))
        val held = state(GraphPeriod.ONE_WEEK, entry(day), held = entry(day))
        assertEquals("held: the time it was read at", t1, held.tableAsOf)
        assertEquals("held: the same rows", shown.rateSections, held.rateSections)
        assertEquals("held: the same editors", shown.rowEditors, held.rowEditors)
        assertNull("held: the chart is the period's", held.graph)
        assertEquals("held: still waiting", FreeSnapshotAvailability.AWAITING_SNAPSHOT, held.availability)
        assertNull("held: nothing expired", held.expiredAsOf)

        val landed = state(GraphPeriod.ONE_WEEK, entry(day), entry(week), held = entry(day))
        assertEquals("landed: its own time", t2, landed.tableAsOf)
        assertEquals("landed: its own rows", state(GraphPeriod.ONE_WEEK, entry(week)).rateSections, landed.rateSections)
        assertNotEquals("premise: the two tables differ", held.rateSections, landed.rateSections)
        assertEquals("landed: the header names that time", "오후 3시 30분 기준", landed.headerTimeLabel)
        assertEquals("landed: the table names that time", "기준: 15:30", landed.tableTimeLabel)
    }

    @Test fun `the held table is the one this tab last showed, not a newer warm-up, never another tab's or owner's`() {
        // Astra r1 Q1: 1주 on screen, a newer 1일 warmed up behind it, then 1년 chosen before it lands.
        val week = snap("usd", GraphPeriod.ONE_WEEK, t1, 1400.0)
        val newerDay = snap("usd", GraphPeriod.ONE_DAY, t2, 1420.0)
        val otherTab = snap("jpy", GraphPeriod.ONE_WEEK, t3, 950.0)
        val held = state(GraphPeriod.ONE_YEAR, entry(week), entry(newerDay), entry(otherTab), held = entry(week))
        assertEquals("the table that was on screen", t1, held.tableAsOf)
        assertEquals("its rows", state(GraphPeriod.ONE_WEEK, entry(week)).rateSections, held.rateSections)
        assertNotEquals("premise: the warm-up's rows differ",
            state(GraphPeriod.ONE_DAY, entry(newerDay)).rateSections, held.rateSections)
        assertEquals("still waiting", FreeSnapshotAvailability.AWAITING_SNAPSHOT, held.availability)
        assertTrue("a delayed one says so",
            state(GraphPeriod.ONE_YEAR, entry(week), held = entry(week, FreeSnapshotFreshness.DELAYED)).tableDelayed)

        assertNoTable("nothing shown yet: a newer answer is not a substitute", state(GraphPeriod.ONE_YEAR, entry(newerDay)))
        assertNoTable("its period's cache is gone", state(GraphPeriod.ONE_YEAR, entry(newerDay), held = entry(week)))
        assertNoTable("another tab's answer", state(GraphPeriod.ONE_YEAR, entry(week), entry(otherTab), held = entry(otherTab)))
        assertNoTable("another owner's read", state(GraphPeriod.ONE_YEAR, entry(week), readUid = "u2", held = entry(week)))
        assertNoTable("rendered for another owner", held.forOwner("u2"))
        assertNoTable("news", state(GraphPeriod.ONE_YEAR, entry(week), tab = FreeTab.NEWS, held = entry(week)))
    }

    @Test fun `the held table is the answer shown, not a newer one of the same period that landed since`() {
        // Astra r3 P1: 1주 A (09:30) on screen, 1년 chosen, then a newer 1주 B (15:30) lands before 1년.
        val a = snap("usd", GraphPeriod.ONE_WEEK, t1, 1400.0)
        val b = snap("usd", GraphPeriod.ONE_WEEK, t2, 1410.0)
        val held = state(GraphPeriod.ONE_YEAR, entry(b), held = entry(a))
        assertEquals("A's time", t1, held.tableAsOf)
        assertEquals("A's rows", state(GraphPeriod.ONE_WEEK, entry(a)).rateSections, held.rateSections)
        assertNotEquals("premise: B's rows differ", state(GraphPeriod.ONE_WEEK, entry(b)).rateSections, held.rateSections)
    }

    @Test fun `a held table that expires is the expiry, named by its own as_of, never another period's table`() {
        val week = snap("usd", GraphPeriod.ONE_WEEK, t1, 1400.0)
        val newerDay = snap("usd", GraphPeriod.ONE_DAY, t2, 1420.0)
        val s = state(GraphPeriod.ONE_YEAR, entry(week), entry(newerDay), held = entry(week, FreeSnapshotFreshness.UNAVAILABLE))
        assertEquals(FreeSnapshotAvailability.UNAVAILABLE, s.availability)
        assertNoTable("expired", s)
        assertNull("no chart", s.graph)
        assertEquals(t1, s.expiredAsOf)
        assertEquals("마지막 갱신 12월 11일 09:30", s.expiredLabel)
    }

    @Test fun `an expired selected answer shows no table — not even another period's — only when it was last good`() {
        val day = snap("usd", GraphPeriod.ONE_DAY, t1, 1400.0)
        val week = snap("usd", GraphPeriod.ONE_WEEK, t2, 1410.0)
        val s = state(GraphPeriod.ONE_DAY, entry(day, FreeSnapshotFreshness.UNAVAILABLE), entry(week))
        assertEquals(FreeSnapshotAvailability.UNAVAILABLE, s.availability)
        assertNoTable("expired", s)
        assertNull("no header time", s.headerTimeLabel)
        assertEquals(t1, s.expiredAsOf)
        assertEquals("마지막 갱신 12월 11일 09:30", s.expiredLabel)
        assertNull("a live answer has no expired line", state(GraphPeriod.ONE_DAY, entry(day)).expiredLabel)
    }

    @Test fun `the time lines are Seoul time, the header in iOS's 12-hour wording`() {
        fun at(iso: String) = FreeSnapshotUiState(tableAsOf = Instant.parse(iso), expiredAsOf = Instant.parse(iso))
        assertEquals("오전 9시 30분 기준", at("2026-12-11T00:30:00Z").headerTimeLabel)
        assertEquals("오후 3시 30분 기준", at("2026-12-11T06:30:00Z").headerTimeLabel)
        assertEquals("오전 12시 05분 기준", at("2026-12-10T15:05:00Z").headerTimeLabel)
        assertEquals("오후 12시 00분 기준", at("2026-12-11T03:00:00Z").headerTimeLabel)
        assertEquals("기준: 00:05", at("2026-12-10T15:05:00Z").tableTimeLabel)
        assertEquals("the Seoul date, not UTC's", "마지막 갱신 12월 11일 00:05", at("2026-12-10T15:05:00Z").expiredLabel)
        val none = FreeSnapshotUiState()
        assertNull(none.headerTimeLabel)
        assertNull(none.tableTimeLabel)
        assertNull(none.expiredLabel)
    }

    @Test fun `the subscribe bar names the trial only when one is offered`() {
        assertEquals("프리미엄 구독하기", freeSubscribeTitle(null))
        assertEquals("1주 무료 체험 시작하기", freeSubscribeTitle("1주"))
    }
}
