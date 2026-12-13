package com.jay.fxi.ui.free

import androidx.lifecycle.viewModelScope
import com.jay.fxi.data.auth.AuthIdentityFence
import com.jay.fxi.data.entitlements.AuthUidStream
import com.jay.fxi.data.free.FreeSnapshotEntry
import com.jay.fxi.data.free.FreeSnapshotFreshness
import com.jay.fxi.data.free.FreeSnapshotKey
import com.jay.fxi.data.free.FreeSnapshotReadState
import com.jay.fxi.data.free.FreeSnapshotSchedulePolicy
import com.jay.fxi.data.free.FreeSnapshotScheduler
import com.jay.fxi.data.local.FreeTabStore
import com.jay.fxi.data.local.FreeVisibleSeriesStore
import com.jay.fxi.data.local.RateRowPreferenceStore
import com.jay.fxi.data.remote.dto.GraphV2CatalogPeriod
import com.jay.fxi.data.remote.dto.GraphV2CatalogTab
import com.jay.fxi.domain.model.ExchangeRate
import com.jay.fxi.domain.model.FreeGraph
import com.jay.fxi.domain.model.FreeGraphPoint
import com.jay.fxi.domain.model.FreeGraphSeries
import com.jay.fxi.domain.model.FreeRate
import com.jay.fxi.domain.model.FreeSnapshot
import com.jay.fxi.domain.model.FreeTab
import com.jay.fxi.domain.model.GraphPeriod
import com.jay.fxi.domain.model.RateRowList
import com.jay.fxi.domain.model.RateRowPreference
import com.jay.fxi.domain.model.SourceRate
import com.jay.fxi.ui.graph.LinePoint
import com.jay.fxi.domain.repository.FreeSnapshotFetching
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.datetime.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import com.jay.fxi.ui.premium.graph.TetherGraphData
import com.jay.fxi.ui.premium.graph.TetherGraphFixture
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalCoroutinesApi::class)
class FreeSnapshotViewModelTest {
    private val key = FreeSnapshotKey("usd", FreeSnapshotUiState.DEFAULT_PERIOD)
    private val basis = Instant.parse("2026-09-06T02:30:00Z")

    private fun snapshot(key: FreeSnapshotKey = this.key) = FreeSnapshot(
        tab = key.tab,
        period = key.period,
        asOf = basis,
        generatedAt = basis + 1.minutes,
        refreshNotBefore = basis + 48.hours,
        rate = FreeRate.Flat("usd-krw", listOf(ExchangeRate("usd-krw", "kb", 1400.0, basis - 1.hours))),
        graph = FreeGraph(null, listOf(FreeGraphSeries(
            seriesId = "investing.usd",
            points = listOf(
                FreeGraphPoint(basis - 2.hours, 1390.0, null, null),
                FreeGraphPoint(basis, 1400.0, null, null)
            )
        )))
    )

    /** u1's cache as the scheduler would publish it now: each answer's freshness by the shared policy, all from [slot]. */
    private fun TestScope.answers(vararg answers: FreeSnapshot, slot: Long = 1L) = FreeSnapshotReadState(
        "u1", answers.associate { answer ->
            val now = basis + testScheduler.currentTime.milliseconds
            FreeSnapshotKey(answer.tab, answer.period) to
                FreeSnapshotEntry(answer, FreeSnapshotSchedulePolicy.freshnessOf(answer.asOf, now), slot)
        }
    )

    private fun readState(
        uid: String = "u1",
        freshness: FreeSnapshotFreshness = FreeSnapshotFreshness.FRESH,
        snapshot: FreeSnapshot = snapshot()
    ) = FreeSnapshotReadState(uid, mapOf(FreeSnapshotKey(snapshot.tab, snapshot.period) to FreeSnapshotEntry(snapshot, freshness)))

    /** Answers instantly unless a test hands it a gate, which is how the pre-restore state is seen. */
    private class FakeTabStore(
        private var stored: Pair<String, FreeTab>? = null,
        private val gate: CompletableDeferred<Unit>? = null
    ) : FreeTabStore {
        val writes = mutableListOf<Pair<String, FreeTab>>()

        override suspend fun lastTab(uid: String): FreeTab {
            gate?.await()
            return stored?.takeIf { it.first == uid }?.second ?: FreeTab.INITIAL
        }

        override suspend fun remember(uid: String, tab: FreeTab) {
            stored = uid to tab
            writes += uid to tab
        }
    }

    private class FakeSeriesStore(
        private var stored: MutableMap<FreeTab, Set<String>> = mutableMapOf()
    ) : FreeVisibleSeriesStore {
        var owner: String? = null
        val writes = mutableListOf<Pair<FreeTab, Set<String>>>()

        override suspend fun visibleSeries(uid: String): Map<FreeTab, Set<String>> =
            if (owner == null || owner == uid) stored.toMap() else emptyMap()

        override suspend fun remember(uid: String, tab: FreeTab, seriesIds: Set<String>) {
            owner = uid
            stored[tab] = seriesIds
            writes += tab to seriesIds
        }
    }

    /** Same shape as the real one: a different owner sees nothing, and writing claims the file. */
    private class FakeRowStore(
        private val stored: MutableMap<RateRowList, RateRowPreference> = mutableMapOf()
    ) : RateRowPreferenceStore {
        var owner: String? = null
        val writes = mutableListOf<Pair<RateRowList, RateRowPreference>>()

        override suspend fun preferences(uid: String): Map<RateRowList, RateRowPreference> =
            if (owner == null || owner == uid) stored.toMap() else emptyMap()

        override suspend fun remember(uid: String, list: RateRowList, preference: RateRowPreference) {
            owner = uid
            stored[list] = preference
            writes += list to preference
        }
    }

    private fun withViewModel(
        tabStore: FreeTabStore = FakeTabStore(),
        seriesStore: FreeVisibleSeriesStore = FakeSeriesStore(),
        rowStore: RateRowPreferenceStore = FakeRowStore(),
        block: suspend TestScope.(FreeSnapshotViewModel, MutableStateFlow<FreeSnapshotReadState>) -> Unit
    ) = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val reads = MutableStateFlow(FreeSnapshotReadState())
        val vm = FreeSnapshotViewModel(
            reads, FreeSnapshotActivityCoordinator({ _, _ -> }, {}), tabStore, seriesStore, rowStore,
            com.jay.fxi.data.local.DirectPreferenceWriter,
            com.jay.fxi.data.local.DirectPreferenceWriter,
            com.jay.fxi.data.local.DirectPreferenceWriter,
            clock = { basis + testScheduler.currentTime.milliseconds }
        )
        try {
            block(vm, reads)
        } finally {
            // Cancel the actual ViewModel scope without Android/Compose test artifacts.
            vm.viewModelScope.cancel()
            Dispatchers.resetMain()
        }
    }

    @Test
    fun absenceIsNeutral_andBindDoesNotActivateOrFetch() = withViewModel { vm, reads ->
        vm.bind("u1")
        testScheduler.runCurrent()
        assertEquals(FreeSnapshotAvailability.AWAITING_SNAPSHOT, vm.uiState.value.availability)
        assertTrue(vm.uiState.value.rateSections.isEmpty())
        assertNull(vm.uiState.value.graph)
        reads.value = FreeSnapshotReadState("u1")
        testScheduler.runCurrent()
        assertEquals(FreeSnapshotAvailability.AWAITING_SNAPSHOT, vm.uiState.value.availability)
    }

    @Test
    fun ownerMismatchNeverRenders_andUidSwitchClearsSynchronously() = withViewModel { vm, reads ->
        reads.value = readState()
        vm.bind("u1")
        assertFalse(vm.uiState.value.rateSections.isEmpty())
        // Render-time fence closes the frame before the new UID's bind effect.
        assertTrue(vm.uiState.value.forOwner("u2").rateSections.isEmpty())
        vm.bind("u2")
        assertTrue(vm.uiState.value.rateSections.isEmpty())
        testScheduler.runCurrent()
        assertNull(vm.uiState.value.tableAsOf)
        reads.value = readState(uid = "u2")
        testScheduler.runCurrent()
        assertFalse(vm.uiState.value.rateSections.isEmpty())
        reads.value = readState(uid = "u1", freshness = FreeSnapshotFreshness.DELAYED)
        testScheduler.runCurrent()
        assertEquals(FreeSnapshotAvailability.AWAITING_SNAPSHOT, vm.uiState.value.availability)
    }

    @Test
    fun switchingToUncachedPeriodCannotReusePreviousChart() = withViewModel { vm, reads ->
        reads.value = readState()
        vm.bind("u1")
        val other = key.copy(period = GraphPeriod.ONE_WEEK)
        vm.selectPeriod(other.period)
        assertNull("the previous period's graph was reused", vm.uiState.value.graph)
        // P-68: the table stays, with the time it was really read at; only the chart belongs to the period.
        assertEquals(basis, vm.uiState.value.tableAsOf)
        assertFalse(vm.uiState.value.rateSections.isEmpty())
        reads.value = readState(snapshot = snapshot(other))
        testScheduler.runCurrent()
        assertEquals(other, vm.uiState.value.dataKey)
        assertEquals(listOf("investing.usd"), vm.uiState.value.drawnSeriesIds)
    }

    @Test
    fun heldTableIsTheLastShownPeriod_notANewerWarmUp_andIsForgottenWithTheOwner() = withViewModel { vm, reads ->
        val week = key.copy(period = GraphPeriod.ONE_WEEK)
        val weekEntry = FreeSnapshotEntry(snapshot(week), FreeSnapshotFreshness.FRESH)
        val newerDay = snapshot().copy(
            asOf = basis + 1.hours,
            rate = FreeRate.Flat("usd-krw", listOf(ExchangeRate("usd-krw", "kb", 1420.0, basis)))
        )
        fun both(uid: String) =
            FreeSnapshotReadState(uid, mapOf(week to weekEntry, key to FreeSnapshotEntry(newerDay, FreeSnapshotFreshness.FRESH)))
        vm.bind("u1")
        vm.selectPeriod(GraphPeriod.ONE_WEEK)
        reads.value = FreeSnapshotReadState("u1", mapOf(week to weekEntry))
        testScheduler.runCurrent()
        val weekRows = vm.uiState.value.rateSections
        reads.value = both("u1")   // a warm-up of 1일 lands behind it, with a newer basis
        testScheduler.runCurrent()
        vm.selectPeriod(GraphPeriod.ONE_YEAR)
        assertEquals("the table on screen stays", basis, vm.uiState.value.tableAsOf)
        assertEquals(weekRows, vm.uiState.value.rateSections)

        // A new owner has shown nothing yet: u1's 1주 does not carry over, even though u2's read holds a 1주.
        vm.bind("u2")
        reads.value = FreeSnapshotReadState("u2", mapOf(week to weekEntry))
        testScheduler.runCurrent()
        assertEquals(GraphPeriod.ONE_DAY, vm.uiState.value.period)
        assertNull("nothing shown for u2 yet", vm.uiState.value.tableAsOf)
        assertTrue(vm.uiState.value.rateSections.isEmpty())
    }

    @Test
    fun heldTableIsTheAnswerShown_notALaterOneOfItsPeriod_andAgesOnItsOwn() = withViewModel { vm, reads ->
        // Astra r3 P1: 1주 A on screen, 1년 chosen, a newer 1주 B lands, and 1년 C only later.
        val week = key.copy(period = GraphPeriod.ONE_WEEK)
        val year = key.copy(period = GraphPeriod.ONE_YEAR)
        val a = snapshot(week)
        val b = a.copy(
            asOf = basis + 1.hours,
            rate = FreeRate.Flat("usd-krw", listOf(ExchangeRate("usd-krw", "kb", 1420.0, basis)))
        )
        vm.bind("u1")
        vm.selectPeriod(GraphPeriod.ONE_WEEK)
        reads.value = answers(a)
        testScheduler.runCurrent()
        val aRows = vm.uiState.value.rateSections
        vm.selectPeriod(GraphPeriod.ONE_YEAR)
        reads.value = answers(b)
        testScheduler.runCurrent()
        assertEquals("B does not move the table", basis, vm.uiState.value.tableAsOf)
        assertEquals("오전 11시 30분 기준", vm.uiState.value.headerTimeLabel)
        assertEquals(aRows, vm.uiState.value.rateSections)
        assertTrue("premise: B's rows differ", aRows != FreeSnapshotUiState.from(
            "u1", FreeTab.USD, GraphPeriod.ONE_WEEK, answers(b), emptySet()).rateSections)

        testScheduler.advanceTimeBy(2.hours.inWholeMilliseconds)
        testScheduler.runCurrent()
        assertTrue("A is delayed on its own time, though nothing was read", vm.uiState.value.tableDelayed)
        assertEquals(basis, vm.uiState.value.tableAsOf)
        testScheduler.advanceTimeBy(22.hours.inWholeMilliseconds)
        testScheduler.runCurrent()
        assertEquals(FreeSnapshotAvailability.UNAVAILABLE, vm.uiState.value.availability)
        assertTrue(vm.uiState.value.rateSections.isEmpty())
        assertEquals("A expired: its own last time", basis, vm.uiState.value.expiredAsOf)
        assertEquals("마지막 갱신 9월 6일 11:30", vm.uiState.value.expiredLabel)

        // Astra r4 P1-2: C answers now, as the scheduler would publish it — not a day-old answer it would call unavailable.
        val c = snapshot(year).copy(asOf = basis + 24.hours, generatedAt = basis + 24.hours + 1.minutes)
        reads.value = answers(b, c)
        testScheduler.runCurrent()
        assertEquals(year, vm.uiState.value.dataKey)
        assertEquals(FreeSnapshotAvailability.FRESH, vm.uiState.value.availability)
        assertEquals("C, once it lands", c.asOf, vm.uiState.value.tableAsOf)
        assertNull(vm.uiState.value.expiredAsOf)
    }

    /** Astra r4 P1-1: the cache is emptied (a deletion step for the same owner) while 1년 has not landed, then 1주 refills. */
    @Test
    fun aHeldTableEndsWithItsSlot_whenTheCacheIsEmptiedAndFilledAgain() = withViewModel { vm, reads ->
        val week = key.copy(period = GraphPeriod.ONE_WEEK)
        val a = snapshot(week)
        val b = a.copy(asOf = basis + 1.hours)
        vm.bind("u1")
        vm.selectPeriod(GraphPeriod.ONE_WEEK)
        reads.value = answers(a, slot = 1)
        testScheduler.runCurrent()
        vm.selectPeriod(GraphPeriod.ONE_YEAR)
        reads.value = answers(b, slot = 1)
        testScheduler.runCurrent()
        assertEquals("premise: B in A's slot keeps A", basis, vm.uiState.value.tableAsOf)

        reads.value = FreeSnapshotReadState()
        testScheduler.runCurrent()
        assertNull(vm.uiState.value.tableAsOf)
        reads.value = answers(b, slot = 2)
        testScheduler.runCurrent()
        assertNull("A does not come back with the refill", vm.uiState.value.tableAsOf)
        assertTrue(vm.uiState.value.rateSections.isEmpty())
        testScheduler.advanceTimeBy(2.hours.inWholeMilliseconds)
        testScheduler.runCurrent()
        assertFalse("nor does its deadline", vm.uiState.value.tableDelayed)
        assertNull(vm.uiState.value.tableAsOf)
    }

    /** The same, read without the empty cache between: a StateFlow hands its reader only the latest value. */
    @Test
    fun aHeldTableEndsWithItsSlot_evenWhenOnlyTheRefillIsRead() = withViewModel { vm, reads ->
        val week = key.copy(period = GraphPeriod.ONE_WEEK)
        val a = snapshot(week)
        vm.bind("u1")
        vm.selectPeriod(GraphPeriod.ONE_WEEK)
        reads.value = answers(a, slot = 1)
        testScheduler.runCurrent()
        vm.selectPeriod(GraphPeriod.ONE_YEAR)
        testScheduler.runCurrent()
        assertEquals("premise: A is held", basis, vm.uiState.value.tableAsOf)
        reads.value = answers(a.copy(asOf = basis + 1.hours), slot = 2)
        testScheduler.runCurrent()
        assertNull("a refilled slot is not the one A came from", vm.uiState.value.tableAsOf)
        assertTrue(vm.uiState.value.rateSections.isEmpty())
    }

    @Test
    fun delayedRetainsSnapshot_expiredRemovesAllValues_butKeepsBasis() = withViewModel { vm, reads ->
        reads.value = readState()
        vm.bind("u1")
        assertEquals("오전 11시 30분 기준", vm.uiState.value.headerTimeLabel)
        assertEquals("기준: 11:30", vm.uiState.value.tableTimeLabel)
        assertFalse(vm.uiState.value.tableDelayed)
        val fresh = vm.uiState.value
        reads.value = readState(freshness = FreeSnapshotFreshness.DELAYED)
        testScheduler.runCurrent()
        assertEquals(FreeSnapshotAvailability.DELAYED, vm.uiState.value.availability)
        assertEquals(fresh.rateSections, vm.uiState.value.rateSections)
        assertEquals(fresh.graph, vm.uiState.value.graph)
        assertEquals(fresh.tableAsOf, vm.uiState.value.tableAsOf)
        assertTrue("past the delay mark", vm.uiState.value.tableDelayed)
        reads.value = readState(freshness = FreeSnapshotFreshness.UNAVAILABLE)
        testScheduler.runCurrent()
        assertEquals(FreeSnapshotAvailability.UNAVAILABLE, vm.uiState.value.availability)
        assertTrue(vm.uiState.value.rateSections.isEmpty())
        assertNull(vm.uiState.value.graph)
        assertNull("an expired answer has no table time", vm.uiState.value.tableAsOf)
        assertEquals(fresh.tableAsOf, vm.uiState.value.expiredAsOf)
        assertEquals("마지막 갱신 9월 6일 11:30", vm.uiState.value.expiredLabel)
    }

    @Test
    fun emptySuccessfulPayloadIsStillFresh() = withViewModel { vm, reads ->
        reads.value = readState(snapshot = snapshot().copy(rate = FreeRate.Flat("usd-krw", emptyList()), graph = FreeGraph(null, emptyList())))
        vm.bind("u1")
        assertEquals(FreeSnapshotAvailability.FRESH, vm.uiState.value.availability)
        assertTrue(vm.uiState.value.drawnSeriesIds.isEmpty())
        assertTrue(vm.uiState.value.rateSections.isEmpty())
    }

    @Test
    fun chartUsesSnapshotTimeAndValues_withoutSyntheticLiveTail() = withViewModel { vm, reads ->
        reads.value = readState()
        vm.bind("u1")
        // Nothing is invented *past* the last reading — 1일 never holds out to the right edge.
        val points = vm.uiState.value.pointsOf("investing.usd")
        assertEquals("a tail was invented past the last reading", basis, points.last().ts)
        assertEquals(1400.0, points.last().rate, 0.0)
        assertEquals(basis - 2.hours, points.first().ts)
        // Between them there *is* a hold: the 1일 bucket is ten minutes, so two readings two hours
        // apart are a gap, and a gap is held flat and then stepped rather than drawn through.
        assertEquals(listOf(1390.0, 1390.0, 1400.0), points.map { it.rate })
        assertEquals(basis - 10.minutes, points[1].ts)

        val single = snapshot().let { it.copy(graph = FreeGraph(null, listOf(it.graph.series.single().copy(points = it.graph.series.single().points.take(1))))) }
        reads.value = readState(snapshot = single)
        testScheduler.runCurrent()
        assertEquals(listOf(basis - 2.hours), vm.uiState.value.pointsOf("investing.usd").map { it.ts })
    }

    @Test
    fun schedulerFreshnessWakeExpiresScreenWithoutFetch_orUiTimer() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val scope = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler))
        var calls = 0
        val scheduler = FreeSnapshotScheduler(
            fetcher = object : FreeSnapshotFetching {
                override suspend fun fetch(tab: String, period: GraphPeriod): FreeSnapshot {
                    calls++
                    return snapshot(FreeSnapshotKey(tab, period))
                }
            },
            uidStream = AuthUidStream { it("u1") },
            authFence = { AuthIdentityFence("u1", 1L) },
            scope = scope,
            clock = { basis + testScheduler.currentTime.milliseconds },
            installId = { "test-install" }
        )
        val vm = FreeSnapshotViewModel(scheduler, FakeTabStore(), FakeSeriesStore(), FakeRowStore())
        try {
            scheduler.start()
            vm.bind("u1")
            vm.activityCoordinator.update("u1", key.tab, key.period, true, true)
            testScheduler.runCurrent()
            val initialCalls = calls
            assertEquals(FreeSnapshotAvailability.FRESH, vm.uiState.value.availability)
            testScheduler.advanceTimeBy(2.hours.inWholeMilliseconds)
            testScheduler.runCurrent()
            assertEquals(FreeSnapshotAvailability.DELAYED, vm.uiState.value.availability)
            testScheduler.advanceTimeBy(22.hours.inWholeMilliseconds)
            testScheduler.runCurrent()
            assertEquals(FreeSnapshotAvailability.UNAVAILABLE, vm.uiState.value.availability)
            assertTrue(vm.uiState.value.drawnSeriesIds.isEmpty())
            assertEquals(initialCalls, calls)
        } finally {
            vm.viewModelScope.cancel()
            scope.cancel()
            Dispatchers.resetMain()
        }
    }

    /**
     * `ANDROID_V2_PLAN.md §7 S2` — the row opens where this UID left it, and on 달러 for anyone else.
     * The owner is stored beside the value precisely so a second account cannot inherit the first
     * one's tab.
     */
    @Test
    fun theStoredTabIsRestoredForItsOwnerOnly() = withViewModel(FakeTabStore("u1" to FreeTab.TETHER)) { vm, _ ->
        vm.bind("u1")
        assertEquals(FreeTab.TETHER, vm.uiState.value.selectedTab)
        assertEquals(FreeSnapshotKey("tether", FreeSnapshotUiState.DEFAULT_PERIOD), vm.uiState.value.dataKey)
        vm.bind("u2")
        assertEquals(FreeTab.USD, vm.uiState.value.selectedTab)
    }

    /**
     * Publishing 달러 while the stored tab is still being read would activate 달러 on the way to
     * 테더 — one wasted request against the free endpoint on every cold start. Nothing is selected,
     * and so nothing is activated, until the answer lands.
     */
    @Test
    fun noTabIsSelectedUntilTheStoreAnswers() {
        val gate = CompletableDeferred<Unit>()
        withViewModel(FakeTabStore("u1" to FreeTab.TETHER, gate)) { vm, _ ->
            val bound = launch { vm.bind("u1") }
            testScheduler.runCurrent()
            assertNull(vm.uiState.value.selectedTab)
            assertNull("a request was authorised before the selection was known", vm.uiState.value.dataKey)
            gate.complete(Unit)
            testScheduler.runCurrent()
            assertEquals(FreeTab.TETHER, vm.uiState.value.selectedTab)
            bound.join()
        }
    }

    /**
     * The surface's pager reports whatever page it is anchored on, and it is built before the
     * restore lands. A report that arrived first must not become the selection, and above all must
     * not be written to the store — that would destroy the tab being restored at that very moment.
     */
    @Test
    fun aSelectionArrivingBeforeTheRestoreCannotSurviveIt() {
        val gate = CompletableDeferred<Unit>()
        val store = FakeTabStore("u1" to FreeTab.TETHER, gate)
        withViewModel(store) { vm, _ ->
            val bound = launch { vm.bind("u1") }
            testScheduler.runCurrent()
            vm.selectTab(FreeTab.USD)
            testScheduler.runCurrent()
            assertNull(vm.uiState.value.selectedTab)
            assertTrue("a stray selection was persisted with no owner", store.writes.isEmpty())
            gate.complete(Unit)
            testScheduler.runCurrent()
            assertEquals(FreeTab.TETHER, vm.uiState.value.selectedTab)
            assertTrue(store.writes.isEmpty())
            bound.join()
        }
    }

    @Test
    fun selectingATabPersistsIt_andNewsAuthorisesNothing() {
        val store = FakeTabStore()
        withViewModel(store) { vm, _ ->
            vm.bind("u1")
            vm.selectTab(FreeTab.NEWS)
            testScheduler.runCurrent()
            assertEquals(FreeTab.NEWS, vm.uiState.value.selectedTab)
            assertNull("뉴스 is not snapshot data", vm.uiState.value.dataKey)
            assertEquals(listOf("u1" to FreeTab.NEWS), store.writes)
            // Reselecting the same tab is not a change and must not rewrite the store.
            vm.selectTab(FreeTab.NEWS)
            testScheduler.runCurrent()
            assertEquals(1, store.writes.size)
        }
    }

    /**
     * P-24: each tab keeps its own period, as iOS keeps one `activePeriod` in each tab's view model — a choice on 달러 does not
     * move 엔화, and coming back finds each where it was left. A new owner starts every tab on the default again.
     */
    @Test
    fun eachTabKeepsItsOwnPeriod_andANewOwnerStartsOver() = withViewModel { vm, _ ->
        vm.bind("u1")
        testScheduler.runCurrent()
        vm.selectTab(FreeTab.USD)
        vm.selectPeriod(GraphPeriod.ONE_WEEK)
        assertEquals(GraphPeriod.ONE_WEEK, vm.uiState.value.period)

        vm.selectTab(FreeTab.JPY)
        assertEquals("엔화 was never moved", FreeSnapshotUiState.DEFAULT_PERIOD, vm.uiState.value.period)
        vm.selectPeriod(GraphPeriod.ONE_YEAR)
        assertEquals(GraphPeriod.ONE_YEAR, vm.uiState.value.period)

        vm.selectTab(FreeTab.USD)
        assertEquals("달러 kept its own", GraphPeriod.ONE_WEEK, vm.uiState.value.period)
        vm.selectTab(FreeTab.JPY)
        assertEquals("엔화 kept its own", GraphPeriod.ONE_YEAR, vm.uiState.value.period)

        vm.bind("u2")
        testScheduler.runCurrent()
        vm.selectTab(FreeTab.JPY)
        assertEquals(FreeSnapshotUiState.DEFAULT_PERIOD, vm.uiState.value.period)
        vm.selectTab(FreeTab.USD)
        assertEquals("u1's choices do not carry over", FreeSnapshotUiState.DEFAULT_PERIOD, vm.uiState.value.period)
    }

    /** Nothing is bound yet, so a selection has no owner to be stored against. */
    @Test
    fun selectionsBeforeBindAreIgnored() {
        val store = FakeTabStore()
        withViewModel(store) { vm, _ ->
            vm.selectTab(FreeTab.EUR)
            vm.selectPeriod(GraphPeriod.ONE_YEAR)
            testScheduler.runCurrent()
            assertNull(vm.uiState.value.selectedTab)
            assertTrue(store.writes.isEmpty())
        }
    }

    /**
     * Citi reaches neither the rows nor the editing sheet, whatever is stored.
     *
     * S10-30 (iOS `Bank.displayCases`): the sanitizer still admits Citi — the last-known store keeps it — but the free list
     * draws and edits the same banks as the paid one. A stored set that shows every bank, written back when Citi could still
     * be turned on, must not bring it back, which is why the second half binds with exactly that.
     */
    @Test
    fun citiIsNeverShownOrEdited() = withViewModel(FakeTabStore("u1" to FreeTab.USD)) { vm, reads ->
        val usd = FreeSnapshotKey("usd", FreeSnapshotUiState.DEFAULT_PERIOD)
        val withCiti = snapshot(usd).copy(
            rate = FreeRate.Flat(
                "usd-krw",
                listOf(
                    ExchangeRate("usd-krw", "investing", 1398.8, basis),
                    ExchangeRate("usd-krw", "kb", 1399.0, basis),
                    ExchangeRate("usd-krw", "citi", 1401.6, basis)
                )
            )
        )
        reads.value = readState(snapshot = withCiti)
        vm.bind("u1")
        val rows = vm.uiState.value.rateSections.single().rows
        assertEquals(listOf("investing", "kb"), rows.map { it.id })
        // …and the hidden row is gone from the scale too, not merely from the list.
        assertTrue("씨티가 도메인에 남아 있다", vm.uiState.value.rateSections.single().domain!!.endInclusive < 1401.0)
        assertEquals(listOf("investing", "kb"), vm.uiState.value.rowEditors.single().entries.map { it.code })
    }

    /** A stored "show everything" from before S10-30 does not put Citi back on the list or in the sheet. */
    @Test
    fun aStoredChoiceToShowCitiNoLongerShowsIt() {
        val rows = FakeRowStore(
            mutableMapOf(RateRowList.FX_BANKS to RateRowPreference(order = listOf("citi", "investing", "kb"), hidden = emptySet()))
        )
        withViewModel(FakeTabStore("u1" to FreeTab.USD), rowStore = rows) { vm, reads ->
            reads.value = readState(
                snapshot = fxSnapshot(
                    listOf(
                        ExchangeRate("usd-krw", "investing", 1398.8, basis),
                        ExchangeRate("usd-krw", "kb", 1399.0, basis),
                        ExchangeRate("usd-krw", "citi", 1401.6, basis)
                    )
                )
            )
            vm.bind("u1")
            assertEquals(listOf("investing", "kb"), vm.uiState.value.rateSections.single().rows.map { it.id })
            assertEquals(listOf("investing", "kb"), vm.uiState.value.rowEditors.single().entries.map { it.code })
        }
    }

    /**
     * The sheet's answer reaches the screen and the store, and the order it did not change is not
     * written down.
     *
     * Recording the arrival order because somebody hid one bank would freeze the list: every source
     * the server added afterwards would land at the end for good. So the sheet returns what it was
     * seeded with, and only a difference from that counts as an order.
     */
    @Test
    fun hidingOneBankStoresTheHiddenSetAndNotAnOrder() {
        val rows = FakeRowStore()
        withViewModel(FakeTabStore("u1" to FreeTab.USD), rowStore = rows) { vm, reads ->
            reads.value = readState(snapshot = fxSnapshot())
            vm.bind("u1")
            val seeded = listOf("investing", "kb", "hana")
            vm.applyRowPreference(RateRowList.FX_BANKS, seeded, seeded, setOf("kb"))
            testScheduler.runCurrent()

            assertEquals(listOf("investing", "hana"), vm.uiState.value.rateSections.single().rows.map { it.id })
            val written = rows.writes.single().second
            assertNull("순서를 바꾸지 않았는데 순서가 기록됐다", written.order)
            // The defaults become the user's own set the moment they have one — Citi has to stay in
            // it or the next launch would show a bank they never asked for. Absent means defaults,
            // and once the set exists the defaults no longer apply to it at all.
            assertEquals(setOf("citi", "kb"), written.hidden)
        }
    }

    /** Reordering is written down, because that one the user did ask for. */
    @Test
    fun reorderingIsStored() {
        val rows = FakeRowStore()
        withViewModel(FakeTabStore("u1" to FreeTab.USD), rowStore = rows) { vm, reads ->
            reads.value = readState(snapshot = fxSnapshot())
            vm.bind("u1")
            vm.applyRowPreference(
                RateRowList.FX_BANKS,
                seeded = listOf("investing", "kb", "hana"),
                order = listOf("hana", "investing", "kb"),
                hidden = emptySet()
            )
            testScheduler.runCurrent()

            assertEquals(listOf("hana", "investing", "kb"), vm.uiState.value.rateSections.single().rows.map { it.id })
            assertEquals(listOf("hana", "investing", "kb"), rows.writes.single().second.order)
        }
    }

    /**
     * A source that did not arrive keeps the choice the user made about it.
     *
     * The sheet can only speak for what the payload carried. Treating its answer as the whole truth
     * would mean that opening it on a thin day and pressing 완료 quietly forgot every choice about a
     * source that happened to be absent — and the user would have no way to know.
     */
    @Test
    fun aSourceThatDidNotArriveKeepsItsStoredChoice() {
        val rows = FakeRowStore(
            mutableMapOf(
                RateRowList.FX_BANKS to RateRowPreference(
                    order = listOf("sc", "investing", "bs", "kb", "hana"),
                    hidden = setOf("bs", "citi")
                )
            )
        )
        withViewModel(FakeTabStore("u1" to FreeTab.USD), rowStore = rows) { vm, reads ->
            reads.value = readState(snapshot = fxSnapshot())
            vm.bind("u1")
            // Only investing/kb/hana arrived. The sheet moves hana to the front and hides kb.
            vm.applyRowPreference(
                RateRowList.FX_BANKS,
                seeded = listOf("investing", "kb", "hana"),
                order = listOf("hana", "investing", "kb"),
                hidden = setOf("kb")
            )
            testScheduler.runCurrent()

            val written = rows.writes.single().second
            // sc and bs keep their seats; the three that arrived fill the rest in their new order.
            assertEquals(listOf("sc", "hana", "bs", "investing", "kb"), written.order)
            // bs and citi were not on screen, so their hidden state is untouched; kb joins them.
            assertEquals(setOf("bs", "citi", "kb"), written.hidden)
        }
    }

    /**
     * A source the stored order has never seen can be dragged anywhere, not just to the end.
     *
     * The first version filled the seats the stored list already had, so a code with no seat was
     * appended however far the user had dragged it — investing moved to the front came back last.
     * Found by review; the sheet's order is the whole truth about the codes it showed.
     */
    @Test
    fun aNewSourceCanBeDraggedToTheFront() {
        val rows = FakeRowStore(
            mutableMapOf(RateRowList.FX_BANKS to RateRowPreference(order = listOf("kb", "hana")))
        )
        withViewModel(FakeTabStore("u1" to FreeTab.USD), rowStore = rows) { vm, reads ->
            reads.value = readState(snapshot = fxSnapshot())
            vm.bind("u1")
            // investing has no stored seat, so the sheet opens on [kb, hana, investing].
            val editor = vm.uiState.value.rowEditors.single()
            assertEquals(listOf("kb", "hana", "investing"), editor.entries.map { it.code })

            vm.applyRowPreference(
                RateRowList.FX_BANKS,
                seeded = listOf("kb", "hana", "investing"),
                order = listOf("investing", "kb", "hana"),
                hidden = emptySet()
            )
            testScheduler.runCurrent()

            assertEquals(listOf("investing", "kb", "hana"), rows.writes.single().second.order)
            assertEquals(
                listOf("investing", "kb", "hana"),
                vm.uiState.value.rateSections.single().rows.map { it.id }
            )
        }
    }

    /**
     * 기본값으로 초기화 then 완료 forgets what was stored, on both axes (S10-30, iOS `BankCustomizeSheet`).
     *
     * The editor carries the defaults the sheet resets to — the arrival order with the default visibility — and the answer that
     * keeps them stores absent axes, so the list follows the defaults again rather than a frozen copy of today's. The stored
     * seat of a source that did not arrive is forgotten with the rest, unlike an ordinary 완료.
     */
    @Test
    fun aResetToTheDefaultsForgetsTheStoredChoices() {
        val rows = FakeRowStore(
            mutableMapOf(
                RateRowList.FX_BANKS to RateRowPreference(
                    order = listOf("sc", "hana", "bs", "kb", "investing"),
                    hidden = setOf("bs", "kb")
                )
            )
        )
        withViewModel(FakeTabStore("u1" to FreeTab.USD), rowStore = rows) { vm, reads ->
            reads.value = readState(snapshot = fxSnapshot())
            vm.bind("u1")
            val editor = vm.uiState.value.rowEditors.single()
            assertEquals(listOf("hana", "kb", "investing"), editor.entries.map { it.code })
            assertEquals(listOf("investing", "kb", "hana"), editor.defaults.map { it.code })
            assertTrue("기본값에 숨김이 있다", editor.defaults.all { it.visible })

            val defaults = editor.defaults.map { it.code }
            vm.applyRowPreference(RateRowList.FX_BANKS, defaults, defaults, emptySet(), reset = true)
            testScheduler.runCurrent()

            assertEquals(RateRowPreference(null, null), rows.writes.single().second)
            assertEquals(listOf("investing", "kb", "hana"), vm.uiState.value.rateSections.single().rows.map { it.id })
            assertEquals(listOf("investing", "kb", "hana"), vm.uiState.value.rowEditors.single().entries.map { it.code })
        }
    }

    /**
     * Hiding everything still draws one row, and the sheet says that row is only borrowed.
     *
     * D18: the projection must not change what is stored. The store still says all three are
     * hidden, and the editor marks the drawn one so the sheet can say why it is there.
     */
    @Test
    fun hidingEverythingDrawsOneBorrowedRow() {
        val rows = FakeRowStore()
        withViewModel(FakeTabStore("u1" to FreeTab.USD), rowStore = rows) { vm, reads ->
            reads.value = readState(snapshot = fxSnapshot())
            vm.bind("u1")
            vm.applyRowPreference(
                RateRowList.FX_BANKS,
                seeded = listOf("investing", "kb", "hana"),
                order = listOf("investing", "kb", "hana"),
                hidden = setOf("investing", "kb", "hana")
            )
            testScheduler.runCurrent()

            assertEquals(listOf("investing"), vm.uiState.value.rateSections.single().rows.map { it.id })
            assertEquals(setOf("citi", "investing", "kb", "hana"), rows.writes.single().second.hidden)
            val editor = vm.uiState.value.rowEditors.single { it.list == RateRowList.FX_BANKS }
            assertEquals(listOf(true, false, false), editor.entries.map { it.projected })
            assertTrue("숨긴 행이 편집 목록에서 사라졌다", editor.entries.none { it.visible })
        }
    }

    /**
     * The heading survives an empty list, because it is where the way back lives.
     *
     * Everything hidden leaves one projected row here, so the emptier case is the section being
     * dropped entirely — which would take the 조정 button with it. Tether's investing and kb alone reach it: both are hidden
     * by default and neither is a rescue candidate. (FX reached it with Citi alone until S10-30 took Citi off the list.)
     */
    @Test
    fun anEditableHeadingSurvivesWithNothingToDraw() {
        withViewModel(FakeTabStore("u1" to FreeTab.TETHER)) { vm, reads ->
            val tether = FreeSnapshotKey("tether", FreeSnapshotUiState.DEFAULT_PERIOD)
            reads.value = readState(
                snapshot = snapshot(tether).copy(
                    rate = FreeRate.Grouped(
                        primaryAsset = "usdt-krw",
                        usdtKrw = emptyList(),
                        usdKrwBanks = listOf(ExchangeRate("usd-krw", "kb", 1399.0, basis)),
                        usdKrwReference = ExchangeRate("usd-krw", "investing", 1398.8, basis)
                    )
                )
            )
            vm.bind("u1")
            val section = vm.uiState.value.rateSections.single()
            assertTrue("행이 남아 있다", section.rows.isEmpty())
            assertEquals(RateRowList.TETHER_EXCHANGES, section.list)
            assertEquals(listOf("investing", "kb"), vm.uiState.value.rowEditors.single().entries.map { it.code })
        }
    }

    /** Citi alone is nothing to draw and nothing to edit: no heading, no sheet, the table's empty line instead. */
    @Test
    fun citiAloneLeavesNoListAndNoEditor() {
        withViewModel(FakeTabStore("u1" to FreeTab.USD)) { vm, reads ->
            reads.value = readState(
                snapshot = fxSnapshot(listOf(ExchangeRate("usd-krw", "citi", 1401.6, basis)))
            )
            vm.bind("u1")
            assertTrue("씨티만 왔는데 섹션이 있다", vm.uiState.value.rateSections.isEmpty())
            assertTrue("씨티만 왔는데 편집기가 있다", vm.uiState.value.rowEditors.isEmpty())
        }
    }

    /**
     * A stored arrangement is in force from the first frame, not from the first edit.
     *
     * The whole point of the store. Everything else here writes and then reads its own memory, so
     * without this the surface could ignore the file entirely and every other test would pass.
     */
    @Test
    fun aStoredArrangementIsAppliedOnBind() {
        val rows = FakeRowStore(
            mutableMapOf(
                RateRowList.FX_BANKS to RateRowPreference(
                    order = listOf("hana", "investing", "kb"),
                    hidden = setOf("kb")
                )
            )
        )
        withViewModel(FakeTabStore("u1" to FreeTab.USD), rowStore = rows) { vm, reads ->
            reads.value = readState(snapshot = fxSnapshot())
            vm.bind("u1")
            assertEquals(
                listOf("hana", "investing"),
                vm.uiState.value.rateSections.single().rows.map { it.id }
            )
            // …and the sheet opens on the same arrangement, hidden row included.
            val editor = vm.uiState.value.rowEditors.single()
            assertEquals(listOf("hana", "investing", "kb"), editor.entries.map { it.code })
            assertEquals(listOf(true, true, false), editor.entries.map { it.visible })
            assertTrue("읽기만 했는데 기록됐다", rows.writes.isEmpty())
        }
    }

    /** Another owner's stored arrangement is not read for this one. */
    @Test
    fun anotherOwnersArrangementIsNotRead() {
        val rows = FakeRowStore(
            mutableMapOf(RateRowList.FX_BANKS to RateRowPreference(hidden = setOf("investing")))
        ).apply { owner = "someone-else" }
        withViewModel(FakeTabStore("u1" to FreeTab.USD), rowStore = rows) { vm, reads ->
            reads.value = readState(snapshot = fxSnapshot())
            vm.bind("u1")
            assertEquals(
                listOf("investing", "kb", "hana"),
                vm.uiState.value.rateSections.single().rows.map { it.id }
            )
        }
    }

    private fun fxSnapshot(
        entries: List<ExchangeRate> = listOf(
            ExchangeRate("usd-krw", "investing", 1398.8, basis),
            ExchangeRate("usd-krw", "kb", 1399.0, basis),
            ExchangeRate("usd-krw", "hana", 1398.4, basis)
        )
    ) = snapshot(FreeSnapshotKey("usd", FreeSnapshotUiState.DEFAULT_PERIOD))
        .copy(rate = FreeRate.Flat("usd-krw", entries))

    /**
     * The tether tab's rate block is one list under one heading, first row the reference — iOS a36682f
     * `FreeSnapshotViewModel.buildTetherSourceState` (S1.5-b4a), with hana ahead of the exchanges by default.
     */
    @Test
    fun tetherIsOneList_hanaFirst() = withViewModel(FakeTabStore("u1" to FreeTab.TETHER)) { vm, reads ->
        val tether = FreeSnapshotKey("tether", FreeSnapshotUiState.DEFAULT_PERIOD)
        val grouped = snapshot(tether).copy(
            rate = FreeRate.Grouped(
                primaryAsset = "usdt-krw",
                usdtKrw = listOf(SourceRate("upbit", "usdt-krw", 1401.0, basis)),
                usdKrwBanks = listOf(ExchangeRate("usd-krw", "hana", 1400.0, basis)),
                usdKrwReference = null
            )
        )
        reads.value = readState(snapshot = grouped)
        vm.bind("u1")
        assertEquals(
            listOf("테더 시세" to listOf("하나은행", "업비트")),
            vm.uiState.value.rateSections.map { section -> section.title to section.rows.map { it.label } }
        )
        // The sheet edits every source, banks and exchanges together, under iOS's title (`SourceCustomizeSheet.swift:51`).
        val editor = vm.uiState.value.rowEditors.single()
        assertEquals("소스 순서 설정", editor.title)
        assertEquals(listOf("hana", "upbit"), editor.entries.map { it.code })
    }

    /**
     * `ANDROID_V2_PLAN.md §7 S2`. The defaults match iOS's `FreeCurrencyConfig`. Binding alone must
     * not persist the resolved default; the first toggle persists the resulting selection,
     * including an empty set when everything is off.
     */
    @Test
    fun graphSeriesStartOnTheTabsDefault_andOnlyRealChangesArePersisted() {
        val series = FakeSeriesStore()
        withViewModel(seriesStore = series) { vm, reads ->
            reads.value = readState()
            vm.bind("u1")
            assertEquals(
                listOf("investing.usd" to true),
                vm.uiState.value.seriesToggles.map { it.seriesId to it.visible }
            )
            assertFalse(vm.uiState.value.drawnSeriesIds.isEmpty())
            assertTrue("the default was written back as if it were a choice", series.writes.isEmpty())

            // The default carries four ids; this answer only carries one of them, so hiding it
            // empties the graph while the other three stay chosen.
            vm.toggleSeries("investing.usd")
            testScheduler.runCurrent()
            assertTrue(vm.uiState.value.drawnSeriesIds.isEmpty())
            assertEquals(
                listOf(FreeTab.USD to setOf("kb.usd", "hana.usd", "dxy")),
                series.writes
            )
        }
    }

    /**
     * All-off is a choice the plan permits, so it has to be storable *and* distinguishable from
     * "never chosen" on the way back in — an empty set that read as absence would reopen on the
     * default every launch.
     */
    @Test
    fun turningEverySeriesOffIsStored_andSurvivesARebind() {
        val series = FakeSeriesStore()
        withViewModel(seriesStore = series) { vm, reads ->
            reads.value = readState()
            vm.bind("u1")
            FreeTab.USD.defaultVisibleSeriesIds.forEach { vm.toggleSeries(it) }
            testScheduler.runCurrent()
            assertEquals(emptySet<String>(), series.writes.last().second)

            vm.bind("u2")
            vm.bind("u1")
            reads.value = readState()
            testScheduler.runCurrent()
            assertEquals(
                listOf("investing.usd" to false),
                vm.uiState.value.seriesToggles.map { it.seriesId to it.visible }
            )
            assertTrue("all-off did not survive the rebind", vm.uiState.value.drawnSeriesIds.isEmpty())
        }
    }

    /** A toggle before anything is bound has no owner to be stored against. */
    @Test
    fun seriesTogglesBeforeBindAreIgnored() {
        val series = FakeSeriesStore()
        withViewModel(seriesStore = series) { vm, _ ->
            vm.toggleSeries("investing.usd")
            testScheduler.runCurrent()
            assertTrue(series.writes.isEmpty())
        }
    }

    /** 뉴스 has no graph, so there is nothing on it to show or hide. */
    @Test
    fun theNewsTabHasNoSeriesToToggle() {
        val series = FakeSeriesStore()
        withViewModel(seriesStore = series) { vm, _ ->
            vm.bind("u1")
            vm.selectTab(FreeTab.NEWS)
            vm.toggleSeries("investing.usd")
            testScheduler.runCurrent()
            assertTrue(series.writes.isEmpty())
            assertTrue(vm.uiState.value.seriesToggles.isEmpty())
        }
    }
    // --- S5-3 T25 (tether) and S4-4a T25 (banks, investing, DXY): the free snapshot keeps its as_of and server data ----

    @get:Rule val folder = TemporaryFolder()

    private val tetherPeriods = listOf(GraphPeriod.ONE_DAY, GraphPeriod.ONE_WEEK, GraphPeriod.THREE_MONTHS, GraphPeriod.ONE_YEAR)

    /** A free tab's synthetic period snapshots: each series' id, base value and axis group, in server order. */
    private class PeriodTab(val free: FreeTab, val series: List<Triple<String, Double, String>>) {
        val tab: String get() = checkNotNull(free.serverTab)
        val ids: List<String> get() = series.map { it.first }
    }
    private val tetherTab = PeriodTab(FreeTab.TETHER, listOf(Triple("upbit.usdt-krw", 1380.0, "krw"), Triple("hana.usd", 1350.0, "krw")))
    private val tetherIds = tetherTab.ids
    /** S4-4a: the free FX tabs - investing and a bank per currency, and the dollar index on its own axis in USD. */
    private val fxTabs = listOf(
        PeriodTab(FreeTab.USD, listOf(Triple("investing.usd", 1350.0, "krw"), Triple("kb.usd", 1360.0, "krw"), Triple("dxy", 100.0, "index"))),
        PeriodTab(FreeTab.JPY, listOf(Triple("investing.jpy", 900.0, "krw"), Triple("hana.jpy", 910.0, "krw"))),
        PeriodTab(FreeTab.EUR, listOf(Triple("investing.eur", 1500.0, "krw"), Triple("hana.eur", 1510.0, "krw")))
    )

    /**
     * Each period's as_of lies in the current publish slot (11:30 KST, `FreeSnapshotSchedulePolicy.basisOf`), a minute apart,
     * so none is query-stale and each shows its own label.
     */
    private fun tetherAsOf(period: GraphPeriod) = basis + tetherPeriods.indexOf(period).minutes

    /** A tether snapshot of [period] whose as_of and values differ by period: upbit and hana.usd, two readings each. */
    private fun tetherSnapshot(period: GraphPeriod): FreeSnapshot = periodSnapshot(tetherTab, period)

    /**
     * A snapshot of [spec]'s tab for [period] whose as_of and values differ by period, two readings per series. A KRW reading
     * carries a high and low; an index reading carries none, as the server sends it (its extrema exclude high and low).
     */
    private fun periodSnapshot(spec: PeriodTab, period: GraphPeriod): FreeSnapshot {
        val i = tetherPeriods.indexOf(period)
        val asOf = tetherAsOf(period)
        val step = when (period) {
            GraphPeriod.ONE_DAY -> 10.minutes
            GraphPeriod.ONE_WEEK -> 1.hours
            else -> 24.hours
        }
        fun series(id: String, base: Double, axis: String) = FreeGraphSeries(id, listOf(
            FreeGraphPoint(asOf - step, base + i, null, null),
            if (axis == "index") FreeGraphPoint(asOf, base + i + 1, null, null)
            else FreeGraphPoint(asOf, base + i + 1, base + i + 1.5, base + i + 0.5)
        ), axisGroup = axis)
        return FreeSnapshot(
            tab = spec.tab, period = period, asOf = asOf, generatedAt = asOf + 1.minutes, refreshNotBefore = basis + 48.hours,
            rate = if (spec.free == FreeTab.TETHER) FreeRate.Grouped("usdt-krw", emptyList(), emptyList(), null)
            else FreeRate.Flat("${spec.tab}-krw", emptyList()),
            graph = FreeGraph(
                bucketSize = null,
                series = spec.series.map { (id, base, axis) -> series(id, base, axis) },
                domainStartAt = asOf - step * 2,
                domainEndAt = asOf,
                liveDomainMode = if (period == GraphPeriod.ONE_DAY) "rolling" else "fixed_start"
            )
        )
    }

    private fun tetherReads() = FreeSnapshotReadState("u1", tetherPeriods.associate {
        FreeSnapshotKey("tether", it) to FreeSnapshotEntry(tetherSnapshot(it), FreeSnapshotFreshness.FRESH)
    })
    private fun fxReads() = FreeSnapshotReadState("u1", fxTabs.flatMap { spec ->
        tetherPeriods.map { FreeSnapshotKey(spec.tab, it) to FreeSnapshotEntry(periodSnapshot(spec, it), FreeSnapshotFreshness.FRESH) }
    }.toMap())

    /** The selected tether period shows its own snapshot: its key, as_of, last reading and nothing else. */
    private fun assertShowsTetherSnapshot(label: String, state: FreeSnapshotUiState, period: GraphPeriod, foreign: Set<Double>) =
        assertShowsSnapshot(label, state, tetherTab, period, foreign)

    /** The selected period of [spec]'s tab shows its own snapshot: its key, as_of, last reading and nothing else. */
    private fun assertShowsSnapshot(label: String, state: FreeSnapshotUiState, spec: PeriodTab, period: GraphPeriod, foreign: Set<Double>) {
        val snapshot = periodSnapshot(spec, period)
        assertEquals("$label: the key", FreeSnapshotKey(spec.tab, period), state.dataKey)
        assertEquals("$label: the table's as_of", snapshot.asOf, state.tableAsOf)
        val graph = checkNotNull(state.graph)
        assertEquals("$label: graph period", period, graph.period)
        assertEquals("$label: series order", spec.ids, graph.order)
        assertEquals("$label: no extra series", spec.ids.toSet(), graph.bySeries.keys)
        val domain = checkNotNull(graph.domain)
        assertEquals("$label: domain start", snapshot.graph.domainStartAt, domain.start)
        assertEquals("$label: domain end", snapshot.graph.domainEndAt, domain.end)
        assertEquals("$label: domain mode",
            if (period == GraphPeriod.ONE_DAY) com.jay.fxi.ui.graph.LiveDomainMode.ROLLING
            else com.jay.fxi.ui.graph.LiveDomainMode.FIXED_START,
            domain.mode)
        val stamps = snapshot.graph.series.flatMap { s -> s.points.map { it.timestamp } }
        val bounds = checkNotNull(graph.dataBounds)
        assertEquals("$label: data start", stamps.minOrNull(), bounds.start)
        assertEquals("$label: data end", stamps.maxOrNull(), bounds.end)
        for (id in spec.ids) {
            val raw = snapshot.graph.series.single { it.seriesId == id }.points
            val points = state.pointsOf(id)
            val prepared = graph.bySeries.getValue(id)
            assertEquals("$label $id: exactly the server points",
                raw.map { LinePoint(it.timestamp, it.rate) }, points)
            assertEquals("$label $id: server high/low",
                raw.mapNotNull { p ->
                    val low = p.low
                    val high = p.high
                    if (low == null || high == null) null
                    else com.jay.fxi.ui.graph.BandPoint(p.timestamp, low, high)
                }, prepared.bandPoints)
            val values = raw.flatMap { listOfNotNull(it.rate, it.low, it.high) }
            assertEquals("$label $id: server extrema", values.min()..values.max(), prepared.extrema)
            assertEquals("$label $id: ends at the last reading, no tail", LinePoint(raw.last().timestamp, raw.last().rate), points.last())
            assertEquals("$label $id: starts at the first reading", raw.first().timestamp, points.first().ts)
            assertTrue("$label $id: only server values ${points.map { it.rate }}", points.all { it.rate in raw.map { r -> r.rate } })
            assertTrue("$label $id: no foreign value", points.none { it.rate in foreign })
        }
    }

    /**
     * U1 (S5-3, T25 tether): the free tether tab with four distinct period snapshots. A real recorder adopts an exchange and
     * a reference observation (the positive control: the producer did update). Through 1d -> 1w -> 3m -> 1y -> 1d and a tab
     * round trip, each period shows its own server data and as_of with no observation, new bucket or tail, and the last 1d
     * equals the first. The free view model has no recorder link today, so this records isolation under synthetic inputs; it
     * does not prove causal detection of a recorder leak.
     */
    @Test
    fun u1_tetherSnapshotKeepsItsServerDataAcrossObservationsPeriodsAndReturns() =
        withViewModel(FakeTabStore("u1" to FreeTab.TETHER)) { vm, reads ->
            reads.value = tetherReads()
            vm.bind("u1")
            testScheduler.runCurrent()
            val foreign = setOf(1999.0, 1888.0)
            assertShowsTetherSnapshot("1d first", vm.uiState.value, GraphPeriod.ONE_DAY, foreign)
            val firstDay = checkNotNull(vm.uiState.value.graph)

            val producer = TetherGraphFixture(this, folder)
            try {
                producer.start()
                producer.activate("tether")
                producer.exchange("upbit", 1999.0, TetherGraphData.B + 30.seconds)
                producer.tetherRow("hana", 1888.0, TetherGraphData.B + 30.seconds)
                val adopted = producer.recorder.state.value.series.keys.map { it.seriesId }.toSet()
                assertTrue("premise: the recorder adopted both observations: $adopted", adopted.containsAll(tetherIds))
                testScheduler.runCurrent()

                for (period in tetherPeriods.drop(1) + GraphPeriod.ONE_DAY) {
                    vm.selectPeriod(period)
                    testScheduler.runCurrent()
                    assertShowsTetherSnapshot("$period", vm.uiState.value, period, foreign)
                }
                assertEquals("the last 1d equals the first", firstDay, vm.uiState.value.graph)
                vm.selectTab(FreeTab.USD); testScheduler.runCurrent()
                vm.selectTab(FreeTab.TETHER); testScheduler.runCurrent()
                assertShowsTetherSnapshot("after the tab round trip", vm.uiState.value, GraphPeriod.ONE_DAY, foreign)
                assertEquals("the same 1d after the tab round trip", firstDay, vm.uiState.value.graph)
            } finally {
                producer.close()
            }
        }

    /**
     * U2 (S5-3, T25 tether): the real scheduler, view model and activity coordinator over a recording fetch and a wall clock
     * the test can move. After the four periods warm up, within the freshness bound and before any period's refresh is due,
     * several 10-minute boundaries, the clock moved forward and back, deactivation and return, foreground loss and return,
     * and the four period switches each keep the shown snapshot and as_of and ask for nothing more. (The absence of a premium
     * graph request path is structural and is not measured here.)
     */
    @Test
    fun u2_tetherSnapshotAsksNothingMoreAcrossTimeReturnsAndPeriods() = asksNothingMoreAcrossTimeReturnsAndPeriods(tetherTab)

    /** U4 (S4-4a, T25 banks, investing and DXY): U2 over the free USD tab, the dollar index included. */
    @Test
    fun u4_usdSnapshotAsksNothingMoreAcrossTimeReturnsAndPeriods() = asksNothingMoreAcrossTimeReturnsAndPeriods(fxTabs[0])

    /** U4 (S4-4a, T25 banks and investing): U2 over the free JPY tab. */
    @Test
    fun u4_jpySnapshotAsksNothingMoreAcrossTimeReturnsAndPeriods() = asksNothingMoreAcrossTimeReturnsAndPeriods(fxTabs[1])

    /** U4 (S4-4a, T25 banks and investing): U2 over the free EUR tab. */
    @Test
    fun u4_eurSnapshotAsksNothingMoreAcrossTimeReturnsAndPeriods() = asksNothingMoreAcrossTimeReturnsAndPeriods(fxTabs[2])

    /**
     * U3 (S4-4a, T25 banks, investing and DXY): U1 over the free USD, JPY and EUR tabs. A real recorder adopts investing and KB by
     * `fx:usd-krw`, the dollar index by `dxy:spot` and hana by `fx:jpy-krw` and `fx:eur-krw` (the positive control). Through each
     * tab's 1d -> 1w -> 3m -> 1y -> 1d and a round trip across the three tabs, each shows its own server data and as_of with no
     * observation, new bucket or tail. Like U1 it records isolation under synthetic inputs, not causal detection of a leak.
     */
    @Test
    fun u3_fxSnapshotsKeepTheirServerDataAcrossObservationsPeriodsAndReturns() =
        withViewModel(FakeTabStore("u1" to FreeTab.USD)) { vm, reads ->
            reads.value = fxReads()
            vm.bind("u1")
            testScheduler.runCurrent()
            val foreign = setOf(1999.0, 1888.0, 177.7, 1777.0, 1666.0)
            assertShowsSnapshot("usd 1d first", vm.uiState.value, fxTabs[0], GraphPeriod.ONE_DAY, foreign)
            val usdFirst = checkNotNull(vm.uiState.value.graph)

            val producer = TetherGraphFixture(this, folder)
            try {
                producer.catalogDto = producer.catalogDto.copy(tabs = producer.catalogDto.tabs + listOf("jpy", "eur").map { ccy ->
                    val ids = listOf("investing.$ccy", "hana.$ccy")
                    GraphV2CatalogTab(ccy, ccy, emptyMap(), mapOf("1d" to GraphV2CatalogPeriod(ids, ids)))
                })
                producer.start()
                producer.activate("usd")
                val at = TetherGraphData.B + 30.seconds
                producer.fx("investing", 1999.0, at)
                producer.fx("kb", 1888.0, at)
                producer.dxy(177.7, at)
                producer.fx("hana", 1777.0, at, ccy = "jpy")
                producer.fx("hana", 1666.0, at, ccy = "eur")
                // The premise is each supplied observation itself in the recorder, not only its series' presence.
                val supplied = mapOf(
                    "investing.usd" to 1999.0, "kb.usd" to 1888.0, "dxy" to 177.7,
                    "hana.jpy" to 1777.0, "hana.eur" to 1666.0
                )
                val adopted = producer.recorder.state.value.series.entries
                    .groupBy({ it.key.seriesId }, { it.value.data.app.observations })
                for ((id, rate) in supplied) {
                    assertTrue("premise: $id adopted $rate at $at: ${adopted[id]}",
                        adopted[id].orEmpty().flatten().any { it.observedAt == at && it.rate == rate })
                }
                testScheduler.runCurrent()

                val firstDays = mutableMapOf<FreeTab, Any>()
                for (spec in fxTabs) {
                    vm.selectTab(spec.free); testScheduler.runCurrent()
                    assertShowsSnapshot("${spec.tab} 1d", vm.uiState.value, spec, GraphPeriod.ONE_DAY, foreign)
                    val firstDay = checkNotNull(vm.uiState.value.graph)
                    firstDays[spec.free] = firstDay
                    for (period in tetherPeriods.drop(1) + GraphPeriod.ONE_DAY) {
                        vm.selectPeriod(period)
                        testScheduler.runCurrent()
                        assertShowsSnapshot("${spec.tab} $period", vm.uiState.value, spec, period, foreign)
                    }
                    assertEquals("${spec.tab}: the last 1d equals the first", firstDay, vm.uiState.value.graph)
                }
                assertEquals("usd: the 1d before the observations", usdFirst, firstDays[FreeTab.USD])
                for (spec in fxTabs.reversed()) {
                    vm.selectTab(spec.free); testScheduler.runCurrent()
                    assertShowsSnapshot("${spec.tab} after the round trip", vm.uiState.value, spec, GraphPeriod.ONE_DAY, foreign)
                    assertEquals("${spec.tab}: the same 1d after the round trip", firstDays[spec.free], vm.uiState.value.graph)
                }
            } finally {
                producer.close()
            }
        }

    /** U2's procedure over [spec]'s free tab (S5-3 tether; S4-4a USD, JPY, EUR). */
    private fun asksNothingMoreAcrossTimeReturnsAndPeriods(spec: PeriodTab) = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val scope = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler))
        val calls = mutableListOf<FreeSnapshotKey>()
        var wallOffset = 0.minutes
        var lastClockReading: Instant? = null
        val scheduler = FreeSnapshotScheduler(
            fetcher = object : FreeSnapshotFetching {
                override suspend fun fetch(tab: String, period: GraphPeriod): FreeSnapshot {
                    calls += FreeSnapshotKey(tab, period)
                    return if (tab == spec.tab) periodSnapshot(spec, period) else snapshot(FreeSnapshotKey(tab, period))
                }
            },
            uidStream = AuthUidStream { it("u1") },
            authFence = { AuthIdentityFence("u1", 1L) },
            scope = scope,
            clock = {
                (basis + 5.minutes + testScheduler.currentTime.milliseconds + wallOffset)
                    .also { lastClockReading = it }
            },
            installId = { "test-install" }
        )
        val vm = FreeSnapshotViewModel(scheduler, FakeTabStore("u1" to spec.free), FakeSeriesStore(), FakeRowStore())
        val coordinator = vm.activityCoordinator
        fun step(ms: Long = 1_000) { testScheduler.advanceTimeBy(ms); testScheduler.runCurrent() }
        try {
            scheduler.start()
            vm.bind("u1")
            coordinator.update("u1", spec.tab, GraphPeriod.ONE_DAY, true, true)
            testScheduler.runCurrent()
            step(60_000)
            assertEquals("premise: the four periods warmed up once each",
                tetherPeriods.associate { FreeSnapshotKey(spec.tab, it) to 1 },
                calls.groupingBy { it }.eachCount())
            val baseline = calls.size
            val foreign = emptySet<Double>()
            assertShowsSnapshot("warm", vm.uiState.value, spec, GraphPeriod.ONE_DAY, foreign)

            step(25.minutes.inWholeMilliseconds)
            assertEquals("10-minute boundaries ask nothing", baseline, calls.size)
            assertShowsSnapshot("after 25 min", vm.uiState.value, spec, GraphPeriod.ONE_DAY, foreign)

            fun assertAfterClockMove(label: String) {
                val expectedNow = basis + 5.minutes + testScheduler.currentTime.milliseconds + wallOffset
                scheduler.onActivated(spec.tab, GraphPeriod.ONE_DAY)
                testScheduler.runCurrent()
                assertEquals("$label: the scheduler observed the moved clock",
                    expectedNow, lastClockReading)
                assertEquals("$label: no additional request", baseline, calls.size)
                assertShowsSnapshot(label, vm.uiState.value, spec, GraphPeriod.ONE_DAY, foreign)
            }

            wallOffset += 5.minutes; step()
            assertAfterClockMove("after the clock moves forward")
            wallOffset -= 8.minutes; step()
            assertAfterClockMove("after the clock moves backward")

            coordinator.update("u1", spec.tab, GraphPeriod.ONE_DAY, true, false); step()
            coordinator.update("u1", spec.tab, GraphPeriod.ONE_DAY, true, true); step()
            coordinator.update("u1", spec.tab, GraphPeriod.ONE_DAY, false, true); step(70_000)
            coordinator.update("u1", spec.tab, GraphPeriod.ONE_DAY, true, true); step()
            assertEquals("deactivation, background and return ask nothing", baseline, calls.size)
            assertShowsSnapshot("after the return", vm.uiState.value, spec, GraphPeriod.ONE_DAY, foreign)

            for (period in tetherPeriods.drop(1) + GraphPeriod.ONE_DAY) {
                vm.selectPeriod(period)
                coordinator.update("u1", spec.tab, period, true, true); step()
                assertShowsSnapshot("$period", vm.uiState.value, spec, period, foreign)
            }
            assertEquals("period switches ask nothing", baseline, calls.size)
            assertEquals(FreeSnapshotAvailability.FRESH, vm.uiState.value.availability)
        } finally {
            vm.viewModelScope.cancel()
            scope.cancel()
            Dispatchers.resetMain()
        }
    }

}

/**
 * What the chart would draw, from the state alone.
 *
 * The view model no longer produces per-series cards — it produces the whole prepared graph plus
 * the visible set, and the chart decides. These read that decision back without a Compose runtime.
 */
private val FreeSnapshotUiState.drawnSeriesIds: List<String>
    get() = graph?.order.orEmpty().filter { it in visibleSeriesIds && graph?.bySeries?.get(it)?.linePoints?.isNotEmpty() == true }

private fun FreeSnapshotUiState.pointsOf(seriesId: String): List<LinePoint> =
    graph?.bySeries?.get(seriesId)?.linePoints.orEmpty()
