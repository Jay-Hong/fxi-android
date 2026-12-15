package com.jay.fxi

import androidx.activity.ComponentActivity
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import com.jay.fxi.data.alerts.AlertLoadPhase
import com.jay.fxi.data.alerts.BankAlertSettingsState
import com.jay.fxi.data.alerts.ManualRefreshState
import com.jay.fxi.data.auth.AuthIdentityFence
import com.jay.fxi.data.auth.AuthSnapshot
import com.jay.fxi.data.entitlements.KrxContestSwitch
import com.jay.fxi.data.entitlements.TopicAccessBlock
import com.jay.fxi.data.entitlements.TopicAccessSnapshot
import com.jay.fxi.data.graph.GraphKey
import com.jay.fxi.data.graph.GraphOwnerSource
import com.jay.fxi.data.graph.GraphRuntimeAssembly
import com.jay.fxi.data.graph.GraphSeriesSelectionSession
import com.jay.fxi.data.graph.GraphV2Fetching
import com.jay.fxi.data.local.GraphSelectionAudience
import com.jay.fxi.data.local.GraphSelectionKey
import com.jay.fxi.data.local.GraphSelectionReadResult
import com.jay.fxi.data.local.GraphSelectionRecord
import com.jay.fxi.data.local.GraphSelectionStore
import com.jay.fxi.data.local.GraphSelectionWriteResult
import com.jay.fxi.data.local.RateRowPreferenceStore
import com.jay.fxi.data.remote.AuthenticatedHttpResponse
import com.jay.fxi.data.remote.OwnedTopicFocus
import com.jay.fxi.data.remote.TopicConnectionDisplay
import com.jay.fxi.data.remote.TopicDisplayOwner
import com.jay.fxi.data.remote.TopicDisplayState
import com.jay.fxi.data.remote.TopicSessionFence
import com.jay.fxi.data.remote.TopicUseAuthority
import com.jay.fxi.data.remote.dto.GraphV2CatalogPeriod
import com.jay.fxi.data.remote.dto.GraphV2CatalogResponse
import com.jay.fxi.data.remote.dto.GraphV2CatalogTab
import com.jay.fxi.data.remote.dto.GraphV2Metadata
import com.jay.fxi.data.remote.dto.GraphV2Point
import com.jay.fxi.data.remote.dto.GraphV2Provenance
import com.jay.fxi.data.remote.dto.GraphV2Range
import com.jay.fxi.data.remote.dto.GraphV2Series
import com.jay.fxi.data.remote.dto.GraphV2TabResponse
import com.jay.fxi.domain.model.FreeTab
import com.jay.fxi.domain.model.GraphPeriod
import com.jay.fxi.domain.model.GraphSeriesSelection
import com.jay.fxi.domain.model.NewsItem
import com.jay.fxi.domain.model.RateRowList
import com.jay.fxi.domain.model.RateRowPreference
import com.jay.fxi.domain.model.TopicQuote
import com.jay.fxi.domain.model.TopicRates
import com.jay.fxi.domain.repository.NewsRepository
import com.jay.fxi.time.SystemAppClock
import com.jay.fxi.ui.alert.BankAlertSectionSource
import com.jay.fxi.ui.alert.BankAlertSectionSourceFactory
import com.jay.fxi.ui.alert.CountingSourceAlertSection
import com.jay.fxi.ui.alert.CountingSourceHistoryWiring
import com.jay.fxi.ui.premium.PremiumTopicConsumer
import com.jay.fxi.ui.premium.graph.GraphScreenHost
import com.jay.fxi.ui.premium.graph.GraphV2Content
import com.jay.fxi.ui.premium.graph.GraphV2ScreenStateHolder
import com.jay.fxi.ui.premium.graph.GraphV2SelectionStatus
import com.jay.fxi.ui.premium.graph.GraphV2Surface
import com.jay.fxi.ui.premium.graph.GraphV2UiTags
import com.jay.fxi.ui.premium.view.PremiumTopicRoute
import com.jay.fxi.ui.viewmodel.NewsViewModel
import kotlin.time.Duration
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.datetime.Instant
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/**
 * Claude-owned S10-36 (K2, D17) device acceptance (`polish_r7/k2/design.astra.r1.log` P7·Q3·Q4): the real PremiumTopicRoute
 * with a graph host over a real GraphRuntimeAssembly with cache ports (so a capability flip makes the coordinator ask for
 * the tab again after its flip interval, as in the app), real tether holders built the way AppProcessGraphBuilder builds
 * them — `d17Enabled = krxSwitch.enabled` from one [KrxContestSwitch] — and the drawn inline and fullscreen surfaces.
 * Doubles stand only at the input boundary: the published topic access, the catalog and tab answers, and a selection store
 * that reads back what it stored. The KRX capability is withdrawn and granted by the published access alone; the series
 * toggle is clicked on the drawn fullscreen, which stays open across every flip.
 */
class PremiumTopicKrxGraphK2DeviceTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    private val t = Instant.parse("2026-10-01T01:00:00Z")
    private val a1 = AuthIdentityFence("A", 1L)
    private val o1 = TopicDisplayOwner(a1, 1L)
    private val fence = TopicSessionFence(a1, "e1", com.jay.fxi.data.remote.TopicGrantToken(1L))
    private val display = MutableStateFlow(TopicDisplayState(o1, TopicRates().merge(listOf(
        TopicQuote("kb", "usd-krw", 1390.0, t), TopicQuote("upbit", "usdt-krw", 1400.0, t))), false, TopicConnectionDisplay.OPEN))
    private val focus = MutableStateFlow<OwnedTopicFocus?>(OwnedTopicFocus(a1, FreeTab.TETHER))
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val consumer = PremiumTopicConsumer(display, focus, { a1 }, object : RateRowPreferenceStore {
        override suspend fun preferences(uid: String) = emptyMap<RateRowList, RateRowPreference>()
        override suspend fun remember(uid: String, list: RateRowList, preference: RateRowPreference) = Unit
    }, { o, tab -> focus.value = OwnedTopicFocus(o, tab) }, { }, { _, _ -> }, scope)
    private val hostScopes = mutableListOf<CoroutineScope>()
    private val cacheRoots = java.util.Collections.synchronizedList(mutableListOf<java.io.File>())
    @After fun tearDown() {
        scope.cancel()
        hostScopes.forEach { it.cancel() }
        cacheRoots.forEach { it.deleteRecursively() }
    }

    private class NoBankAlerts : BankAlertSectionSourceFactory {
        override fun create(context: android.content.Context): BankAlertSectionSource = object : BankAlertSectionSource {
            override val settings = MutableStateFlow(BankAlertSettingsState(AlertLoadPhase.Idle, null, null))
            override val manualRefresh = MutableStateFlow(ManualRefreshState())
            override fun ensure() {}
            override fun authoritative() {}
            override fun manual() {}
            override fun setEnabled(id: Int, enabled: Boolean) {}
            override fun add(draft: com.jay.fxi.data.alerts.BankAlertDraft): com.jay.fxi.data.alerts.BankAlertSaveRequest = error("not used")
            override fun edit(id: Int, edit: com.jay.fxi.data.alerts.BankAlertEdit): com.jay.fxi.data.alerts.BankAlertSaveRequest = error("not used")
            override val bankSelection = MutableStateFlow<com.jay.fxi.data.local.BankSelectionSnapshot>(com.jay.fxi.data.local.BankSelectionSnapshot.None)
            override suspend fun prepareBankSelection(identity: AuthIdentityFence) {
                bankSelection.value = com.jay.fxi.data.local.BankSelectionSnapshot.Ready(identity, 1, null)
            }
            override fun delete(id: Int) {}
        }
    }

    /** The issuer's published access for [fence], with the KRX capability record K1, withdrawn by [capabilityBlocks]. */
    private fun access(capabilityBlocks: Set<TopicAccessBlock>, revision: Long): TopicAccessSnapshot {
        val binding = com.jay.fxi.data.entitlements.EntitlementsIdentity("A", 1L)
        val record = com.jay.fxi.data.entitlements.AccessFence("A", "e1", "K1")
        return TopicAccessSnapshot.INITIAL.copy(
            revision = revision,
            facts = com.jay.fxi.data.entitlements.TopicAccessFacts.NONE.copy(
                token = fence.grant,
                issuedFor = com.jay.fxi.data.entitlements.TopicGrantContext(binding, record, 10L),
                binding = binding,
                recordFence = record,
                decisionGeneration = 10L,
                tokenStanding = true,
                userBlocks = emptySet(),
                capabilityBlocks = capabilityBlocks
            ),
            userInvalidations = 3L
        )
    }

    private val withdrawn = setOf(TopicAccessBlock.LOSS_CANDIDATE)
    @Volatile private var snapshot: TopicAccessSnapshot = access(withdrawn, 100L)
    /** One revision stream for the assembly and every holder, as the app's issuer publishes one. */
    private val revisions = MutableStateFlow(0L)

    /** Grants ([granted]) or withdraws the KRX capability in the published access and announces it. */
    private fun publish(granted: Boolean) {
        snapshot = access(if (granted) emptySet() else withdrawn, snapshot.revision + 1)
        revisions.value += 1
    }

    /** A store that reads back what it stored; writes are logged in order, and [holdNextWrite] holds the next one. */
    private class ReadBackStore : GraphSelectionStore {
        val stored = java.util.concurrent.ConcurrentHashMap<GraphSelectionKey, GraphSeriesSelection>()
        val writes = java.util.Collections.synchronizedList(mutableListOf<String>())
        @Volatile var hold: Pair<CompletableDeferred<Unit>, CompletableDeferred<Unit>>? = null

        fun holdNextWrite(): Pair<CompletableDeferred<Unit>, CompletableDeferred<Unit>> =
            (CompletableDeferred<Unit>() to CompletableDeferred<Unit>()).also { hold = it }

        private fun current(key: GraphSelectionKey) = stored[key]?.let {
            GraphSelectionReadResult.Present(GraphSelectionRecord(1, key.uid, key.audience, key.tab, it.visibleSeriesIds, it.initializedSeries))
        } ?: GraphSelectionReadResult.Absent

        override suspend fun readGraphSelection(key: GraphSelectionKey) = current(key)
        override suspend fun confirmGraphSelection(key: GraphSelectionKey) = current(key)
        override suspend fun writeGraphSelection(key: GraphSelectionKey, selection: GraphSeriesSelection): GraphSelectionWriteResult {
            writes += w(key.tab, selection)
            hold?.let { (reached, release) ->
                hold = null
                reached.complete(Unit)
                release.await()
            }
            stored[key] = selection
            return GraphSelectionWriteResult.Committed
        }
    }

    /** Answers at once: tether's four series in every period (hana, KRX and upbit by default) and the FX tabs' two. */
    private val fetcher = object : GraphV2Fetching {
        private fun <T> ok(body: T) = AuthenticatedHttpResponse(200, okhttp3.Headers.headersOf(), body, null, byteArrayOf(1))
        private fun ids(tab: String) = if (tab == "tether") listOf(X, KRX, UPBIT, DXY) else listOf("investing.$tab-krw", "kb.$tab-krw")
        private fun defaults(tab: String) = if (tab == "tether") listOf(X, KRX, UPBIT) else listOf("investing.$tab-krw")
        override suspend fun catalog(owner: AuthSnapshot, useAdmitted: () -> Boolean) = ok(GraphV2CatalogResponse(
            tabs = listOf("usd", "jpy", "eur", "tether").map { tab ->
                GraphV2CatalogTab(tab, tab, emptyMap(), GraphPeriod.entries.associate { it.code to GraphV2CatalogPeriod(ids(tab), defaults(tab)) })
            },
            version = "2026-05-27",
            supportedPeriods = listOf("1w", "3m", "1y"),
            cacheTtlSeconds = 172800
        ))
        override suspend fun tab(owner: AuthSnapshot, key: GraphKey, useAdmitted: () -> Boolean): AuthenticatedHttpResponse<GraphV2TabResponse> {
            val now = SystemAppClock.now()
            val hour = kotlin.time.Duration.parse("1h")
            return ok(GraphV2TabResponse(
                tab = key.tab,
                period = key.period.code,
                series = ids(key.tab).map { id ->
                    val index = id == DXY
                    val base = if (index) 99.0 else 1390.0
                    GraphV2Series(id, id, if (index) "index" else "krw", if (index) "pt" else "KRW", 2,
                        listOf(GraphV2Point(now - hour - hour, base, "x"), GraphV2Point(now - hour, base + 1.0, "x")),
                        GraphV2Provenance(false, emptyList()), null)
                },
                metadata = GraphV2Metadata(now, if (key.period == GraphPeriod.ONE_DAY) "10min" else "1d",
                    GraphV2Range((now - kotlin.time.Duration.parse("1d") * 400).toString().take(10), now.toString().take(10)))
            ))
        }
    }

    private val built = java.util.Collections.synchronizedList(mutableListOf<GraphV2ScreenStateHolder>())

    /** A host built the way AppProcessGraphBuilder builds one: every holder takes `d17Enabled = krxSwitch.enabled`. */
    private fun newHost(store: GraphSelectionStore, krxSwitch: KrxContestSwitch): GraphScreenHost {
        val hostScope = CoroutineScope(SupervisorJob() + Dispatchers.Main).also { hostScopes += it }
        val authority: TopicUseAuthority = com.jay.fxi.data.entitlements.SnapshotTopicUseAuthority { snapshot }
        val assembly = GraphRuntimeAssembly(
            accessSnapshot = { snapshot },
            accessRevisions = revisions,
            liveIdentity = { a1 },
            uses = authority,
            protectedAdmission = { true },
            fetcher = fetcher,
            owners = object : GraphOwnerSource {
                override fun currentIdentity(): AuthIdentityFence = a1
                override suspend fun capture(expected: AuthIdentityFence) = AuthSnapshot(expected.uid, expected.authGeneration, "token")
            },
            cachePorts = { gate ->
                val root = java.io.File(rule.activity.cacheDir, "k2-graph-${java.util.UUID.randomUUID()}").also { cacheRoots += it }
                com.jay.fxi.data.graph.GraphV2CachePorts(
                    store = com.jay.fxi.data.graph.FileGraphV2DiskStore({ root }, com.jay.fxi.data.graph.JsonGraphV2EnvelopeCodec(),
                        com.jay.fxi.data.graph.DefaultGraphV2AtomicFileIo(), Dispatchers.IO),
                    gate = gate,
                    onSeedDiagnostic = { }
                )
            },
            main = Dispatchers.Main,
            parent = Job(hostScope.coroutineContext[Job]),
            clock = SystemAppClock,
            rateLimitJitter = { Duration.ZERO },
            onEventFailure = { }
        )
        assembly.fences.setAccess(true, fence, com.jay.fxi.data.remote.TopicGrantOrigin.NewContext)
        rule.runOnUiThread { assembly.start() }
        return GraphScreenHost(hostScope, { tab ->
            val session = GraphSeriesSelectionSession(store, GraphSelectionAudience.PREMIUM, tab, hostScope, Dispatchers.Main)
            GraphV2ScreenStateHolder(tab, assembly.coordinator, session, { a1 }, display, focus, assembly.fences.current, authority,
                assembly.gate, revisions, hostScope, Dispatchers.Main, recorder = assembly.recorder,
                d17Enabled = krxSwitch.enabled).also { built += it }
        }, { })
    }

    private fun show(host: GraphScreenHost) {
        val vm = NewsViewModel(object : NewsRepository {
            override suspend fun fetchNews(limit: Int, hours: Double): List<NewsItem> = emptyList()
            override suspend fun saveCache(items: List<NewsItem>) = Unit
            override suspend fun loadCache(): List<NewsItem>? = null
        })
        rule.setContent {
            PremiumTopicRoute(consumer = consumer, identity = a1, isActive = true, newsViewModel = vm, userInfo = null,
                onSignOut = { }, graphHost = host, bankAlertSectionSourceFactory = NoBankAlerts(),
                sourceAlertSectionSourceFactory = CountingSourceAlertSection(), sourceHistoryWiring = CountingSourceHistoryWiring(),
                comparisonAlertSectionSourceFactory = comparisonTestFactory(consumer))
        }
        rule.waitForIdle()
    }

    private fun <T> onMain(read: () -> T): T {
        var result: Result<T>? = null
        rule.runOnUiThread { result = runCatching(read) }
        return checkNotNull(result).getOrThrow()
    }

    private fun GraphV2ScreenStateHolder.field(name: String): Any? =
        GraphV2ScreenStateHolder::class.java.getDeclaredField(name).apply { isAccessible = true }.get(this)

    private fun holder(tab: String) = onMain { built.toList().single { it.field("tab") == tab && !(it.field("closed") as Boolean) } }
    private fun state(tab: String = "tether") = holder(tab).let { h -> onMain { h.currentState() } }
    private fun rendered(tab: String = "tether") = state(tab).chart?.renderedIds

    private fun until(label: String, timeoutMs: Long = 5_000, condition: () -> Boolean) =
        rule.waitUntil(timeoutMs) { condition() }.also { assertTrue(label, condition()) }

    private fun exists(tag: String) = rule.onAllNodesWithTag(tag, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
    private fun toggleNode(tag: String) = rule.onAllNodesWithTag(tag, useUnmergedTree = true).fetchSemanticsNodes().singleOrNull()
    private fun drawnOn(tag: String) = toggleNode(tag)?.config?.getOrNull(SemanticsProperties.ToggleableState) == ToggleableState.On
    private fun drawnEnabled(tag: String) = toggleNode(tag)?.config?.contains(SemanticsProperties.Disabled) == false

    private val inline = GraphV2Surface.INLINE
    private val full = GraphV2Surface.FULLSCREEN

    /** Both surfaces draw the chart with exactly [ids] switched on (and every other tether toggle off or absent). */
    private fun drawnBoth(ids: Set<String>): Boolean = listOf(inline, full).all { s ->
        exists(GraphV2UiTags.chart(s)) && listOf(X, KRX, UPBIT, DXY).all { id -> drawnOn(GraphV2UiTags.toggle(s, id)) == (id in ids) }
    }

    /**
     * K2-D01: with the switch on, the tether graph takes its first exposure (KRX withdrawn) as the baseline and writes nothing;
     * each later KRX flip resets the hana/KRX pair and initializes the result in one write, drawn on the inline and the open
     * fullscreen surface: grant (KRX on, hana off), KRX turned off by hand on the fullscreen, withdrawal (hana back, KRX gone
     * everywhere) — while that write is held, neither surface draws a chart or an enabled toggle — and grant again.
     */
    @Test fun k2d01_eachFlipResetsThePairOnBothSurfaces() {
        val store = ReadBackStore()
        val tkey = GraphSelectionKey("A", GraphSelectionAudience.PREMIUM, "tether")
        store.stored[tkey] = GraphSeriesSelection(setOf(X, DXY), setOf(X, DXY, UPBIT))
        show(newHost(store, KrxContestSwitch(true)))

        until("K2-D01 the baseline is drawn: hana and dxy, no KRX toggle", 10_000) {
            drawnOn(GraphV2UiTags.toggle(inline, X)) && drawnOn(GraphV2UiTags.toggle(inline, DXY)) &&
                !exists(GraphV2UiTags.toggle(inline, KRX)) && exists(GraphV2UiTags.chart(inline))
        }
        assertEquals("K2-D01 the first exposure writes nothing", emptyList<String>(), store.writes.toList())
        assertEquals(GraphV2SelectionStatus.READY, state().selectionStatus)

        rule.onNodeWithTag(GraphV2UiTags.expand(), useUnmergedTree = true).performClick()
        until("K2-D01 the fullscreen is open") { state().fullscreenOpen && exists(GraphV2UiTags.root(full)) }

        // Grant: one write; once the coordinator has asked again (its flip interval), KRX is drawn and hana is not.
        publish(granted = true)
        val granted = GraphSeriesSelection(setOf(DXY, KRX), setOf(DXY, UPBIT, X, KRX))
        until("K2-D01 grant: KRX and dxy drawn on both surfaces, hana off", 15_000) {
            rendered() == setOf(DXY, KRX) && drawnBoth(setOf(DXY, KRX))
        }
        assertEquals("K2-D01 grant: one write of reset then initialize", listOf(w("tether", granted)), store.writes.toList())
        assertEquals(granted, store.stored[tkey])
        assertTrue("K2-D01 the fullscreen stayed open", state().fullscreenOpen)

        // KRX off by hand, on the drawn fullscreen.
        rule.onNodeWithTag(GraphV2UiTags.toggle(full, KRX), useUnmergedTree = true).performClick()
        val off = GraphSeriesSelection(setOf(DXY), granted.initializedSeries)
        until("K2-D01 the hand toggle is saved and drawn") { store.stored[tkey] == off && drawnBoth(setOf(DXY)) }

        // Withdrawal: hold its write and look at both surfaces while it is pending.
        val (reached, release) = store.holdNextWrite()
        publish(granted = false)
        until("K2-D01 the withdrawal's flip is being written", 10_000) { reached.isCompleted }
        val revoked = GraphSeriesSelection(setOf(DXY, X), setOf(DXY, UPBIT, X))
        assertEquals(w("tether", revoked), store.writes.last())
        val pending = state()
        assertEquals(GraphV2SelectionStatus.INITIALIZING, pending.selectionStatus)
        assertEquals(GraphV2Content.SELECTION_PENDING, pending.content)
        assertTrue("K2-D01 pending: no enabled or selected toggle", pending.toggles.none { it.enabled || it.selected })
        rule.waitForIdle()
        for (s in listOf(inline, full)) {
            assertFalse("K2-D01 pending: no chart on $s", exists(GraphV2UiTags.chart(s)))
            for (id in listOf(X, KRX, UPBIT, DXY)) {
                assertFalse("K2-D01 pending: $id not enabled on $s", drawnEnabled(GraphV2UiTags.toggle(s, id)))
            }
        }
        assertTrue("K2-D01 the fullscreen stays open through the flip", exists(GraphV2UiTags.root(full)))
        release.complete(Unit)
        until("K2-D01 withdrawal: hana and dxy drawn on both surfaces, KRX gone") {
            rendered() == setOf(DXY, X) && drawnBoth(setOf(DXY, X)) &&
                !exists(GraphV2UiTags.toggle(inline, KRX)) && !exists(GraphV2UiTags.toggle(full, KRX))
        }
        assertEquals(revoked, store.stored[tkey])

        // Grant again: the pair is reset once more.
        publish(granted = true)
        until("K2-D01 grant again: KRX and dxy drawn on both surfaces", 15_000) {
            rendered() == setOf(DXY, KRX) && drawnBoth(setOf(DXY, KRX))
        }
        assertEquals("K2-D01 the journey's writes, in order",
            listOf(w("tether", granted), w("tether", off), w("tether", revoked), w("tether", granted)), store.writes.toList())
        assertEquals(granted, store.stored[tkey])
        assertTrue(state().fullscreenOpen)
    }

    /**
     * K2-D02: the same journey with the switch off (the app's switch today) writes only the hand toggle; the grant draws KRX
     * beside hana as before K2, and the withdrawal draws hana and dxy at once, READY throughout.
     */
    @Test fun k2d02_withTheSwitchOffOnlyTheHandToggleIsWritten() {
        val store = ReadBackStore()
        val tkey = GraphSelectionKey("A", GraphSelectionAudience.PREMIUM, "tether")
        store.stored[tkey] = GraphSeriesSelection(setOf(X, DXY), setOf(X, DXY, UPBIT, KRX))
        show(newHost(store, KrxContestSwitch(false)))

        until("K2-D02 the baseline is drawn", 10_000) { rendered() == setOf(X, DXY) && exists(GraphV2UiTags.chart(inline)) }
        rule.onNodeWithTag(GraphV2UiTags.expand(), useUnmergedTree = true).performClick()
        until("K2-D02 the fullscreen is open") { state().fullscreenOpen && exists(GraphV2UiTags.root(full)) }

        publish(granted = true)
        until("K2-D02 grant: KRX is offered, unselected, beside hana", 15_000) {
            exists(GraphV2UiTags.toggle(full, KRX)) && drawnBoth(setOf(X, DXY))
        }
        rule.onNodeWithTag(GraphV2UiTags.toggle(full, KRX), useUnmergedTree = true).performClick()
        val on = GraphSeriesSelection(setOf(X, DXY, KRX), setOf(X, DXY, UPBIT, KRX))
        until("K2-D02 the hand toggle is saved and drawn") { store.stored[tkey] == on && drawnBoth(setOf(X, DXY, KRX)) }

        publish(granted = false)
        until("K2-D02 withdrawal: hana and dxy drawn, KRX gone") {
            rendered() == setOf(X, DXY) && drawnBoth(setOf(X, DXY)) && !exists(GraphV2UiTags.toggle(full, KRX))
        }
        assertEquals(GraphV2SelectionStatus.READY, state().selectionStatus)
        assertEquals("K2-D02 only the hand toggle was written", listOf(w("tether", on)), store.writes.toList())
        assertEquals("K2-D02 the raw KRX choice is kept", on, store.stored[tkey])
    }

    private companion object {
        const val X = "hana.usd"
        const val KRX = "krx.usd-krw-futures"
        const val UPBIT = "upbit.usdt-krw"
        const val DXY = "dxy"
        fun w(tab: String, s: GraphSeriesSelection) = "write:$tab:${s.visibleSeriesIds.sorted()}/${s.initializedSeries.sorted()}"
    }
}
