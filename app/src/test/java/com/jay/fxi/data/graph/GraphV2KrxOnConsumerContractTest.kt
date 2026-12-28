package com.jay.fxi.data.graph

import com.jay.fxi.data.auth.AuthIdentityFence
import com.jay.fxi.data.entitlements.*
import com.jay.fxi.data.graph.KrxBetaGraphData.KEY
import com.jay.fxi.data.graph.KrxBetaGraphData.KRX_SERIES
import com.jay.fxi.data.graph.KrxBetaGraphData.ONLINE
import com.jay.fxi.data.graph.KrxBetaGraphData.NOON
import com.jay.fxi.data.graph.KrxBetaGraphData.ok
import com.jay.fxi.data.graph.KrxBetaGraphData.onlineDto
import com.jay.fxi.data.remote.*
import com.jay.fxi.domain.model.GraphPeriod
import com.jay.fxi.ui.premium.graph.KrxBetaConsumerHolder
import com.jay.fxi.ui.premium.graph.GraphV2Content
import kotlin.time.Duration.Companion.minutes
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** β r2 §6. G01–G05/G12 use S-1; G06–G11 use checked real PAC publications.
 * Gate :315–327 remains OFF; α 02-3 owns its ON pair, without a duplicate β row.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class GraphV2KrxOnConsumerContractTest {
    @get:Rule val folder = TemporaryFolder(b1dEvidenceRoot())
    private val x = KrxBetaGraphRigExtras(folder)
    private fun c(message: String) = x.c(message)
    private fun hand(k: String = "K1", cap: Long = 0, allowed: Boolean = true, p: Long = 1,
                     user: Boolean = true) = a1Snap(
        record = KrxHandSnapshots.record(k), issuedRecord = KrxHandSnapshots.RECORD_K1,
        capabilityBlocks = if (allowed) emptySet() else setOf(TopicAccessBlock.KRX_CONTESTED),
        userBlocks = if (user) emptySet() else setOf(TopicAccessBlock.PERSISTENCE_HOLD),
        projectKrx = true, userInvalidations = 3, capabilityInvalidations = cap, krxPermitSeq = p)

    @Test fun G01_memoryKeepsOriginalEpochAndCWithIndependentControls() = x.trial("G01") {
        for ((k, cap) in listOf("K2" to 0L, "K1" to 1L, "K2" to 1L)) {
            val g = x.graph(this)
            g.adopt(this, onlineDto(1500.0, inProgress = true))
            val general = g.exposed()!!.tab.graph.series.filterNot { it.seriesId.startsWith("krx.") }
            assertTrue("premise: G01 K1 memory present", KRX_SERIES in g.ids())
            g.handSnapshot = hand(k, cap, p = 2)
            assertEquals(c("same token/U in epoch=$k C=$cap"), KrxHandSnapshots.LIFETIME7, g.uses.acquire(KrxHandSnapshots.FENCE7))
            assertEquals(c("old memory KRX hidden independently epoch=$k C=$cap"), listOf(ONLINE), g.exposedIds())
            assertEquals(c("GENERAL unchanged"), general, g.exposed()!!.tab.graph.series)
            assertFalse(c("old KRX current bucket hidden"), KRX_SERIES in g.exposed()!!.tab.inProgress)
            g.coordinator.onContextChanged(); runCurrent()
            b1dFresh(g)
        }
    }

    @Test fun G02_sameEpochRoundTripKeepsGeneralAndCompletionStampButNotOldKrxExposure() = x.trial("G02") {
        val g = x.graph(this)
        g.adopt(this, onlineDto(1500.0))
        g.coordinator.onRefreshRequested(force = true); runCurrent()
        val old = g.sent.last()
        g.flip(this, hand(cap = 1, allowed = false))
        assertNotNull(c("GENERAL remains exposed during hold"), g.exposed())
        assertEquals(c("hold hides only KRX"), listOf(ONLINE), g.exposedIds())
        g.flip(this, hand(cap = 1, p = 2))
        assertFalse("premise: G02 old response still in window and no newer answer", old.tab.isCompleted)
        old.tab.complete(ok(onlineDto(1600.0))); runCurrent()
        assertEquals(c("old GENERAL adopted"), 1600.0, g.rate())
        assertEquals(c("same completion configuration confirms stamp"), NOON, g.entry().online200At)
        assertEquals(c("old capture KRX protected read zero"), listOf(ONLINE), g.exposedIds())
        // Raw adoption is deliberately distinct from protected exposure; do not require a raw purge.
        b1dFresh(g)
    }

    @Test fun G03_holdKeepsRecordLiveWithOneReadRecordOwnerAndNoSessionBranches() = x.trial("G03") {
        val g = x.graph(this); g.adopt(this, onlineDto(1500.0))
        val before = g.state
        val reads = g.accessReads
        g.atAccessRead(reads + 2) { error("contract(G03): retirement read snapshot twice") }
        assertEquals(c("record live selection refused"), setOf(g.scope("K1")) to GraphRuntimeRetirement.LIVE_SCOPE_SELECTED, g.retire { true })
        assertEquals(c("one snapshot read"), reads + 1, g.accessReads); g.clearAccessHooks()
        g.handSnapshot = hand().let { it.copy(facts = it.facts.copy(binding = EntitlementsIdentity("u2", 2))) }
        g.fence = TopicSessionFence(AuthIdentityFence("u2", 2), "U2", TopicGrantToken(9))
        assertEquals(c("live uses record owner"), setOf(GraphCapabilityScope("u1", "K1")) to GraphRuntimeRetirement.LIVE_SCOPE_SELECTED,
            g.retire { it == GraphCapabilityScope("u1", "K1") })
        g.fence = null
        assertEquals(c("live without session"), setOf(GraphCapabilityScope("u1", "K1")) to GraphRuntimeRetirement.LIVE_SCOPE_SELECTED, g.retire { true })
        g.fence = KrxHandSnapshots.FENCE7; g.handSnapshot = hand()
        assertEquals(c("live refusals preserve state"), before, g.state)
        g.coordinator.onRefreshRequested(force = true); runCurrent(); val old = g.sent.last()
        g.flip(this, hand(cap = 1, allowed = false)); val held = g.state
        assertEquals(c("hold is not retirement"), setOf(g.scope("K1")) to GraphRuntimeRetirement.LIVE_SCOPE_SELECTED, g.retire { true })
        assertEquals(c("held state unchanged"), held, g.state)
        g.flip(this, hand(cap = 1, p = 2))
        assertFalse("premise: G03 old request outstanding", old.tab.isCompleted)
        old.tab.complete(ok(onlineDto(1600.0))); runCurrent()
        assertEquals(c("old GENERAL completes"), 1600.0, g.rate())
        assertEquals(c("old capture KRX cannot reopen"), listOf(ONLINE), g.exposedIds())
        b1dFresh(g)
    }

    @Test fun G04_closedBindingStillRetiresK1AndPreservesGeneralWithoutStrip() = x.trial("G04") {
        val g = x.graph(this); g.adopt(this, onlineDto(1500.0)); val before = g.entry()
        assertTrue(c("K1 target present before closed binding retirement"), KRX_SERIES in g.ids())
        g.protectedOpen = false; g.handSnapshot = hand("K2", 1, false)
        g.coordinator.onContextChanged(); runCurrent()
        assertEquals("premise: G04 strip did not run in closed binding", before, g.entry())
        assertNull(c("binding actually closed"), g.exposed())
        assertEquals(c("closed binding retires K1"), GraphRuntimeRetirement.REMOVED, g.retire { it.krxCapabilityEpoch == "K1" }.second)
        assertEquals(c("GENERAL and stamp preserved"), before.copy(tab = before.tab.copy(graph = before.tab.graph.copy(
            series = before.tab.graph.series.filterNot { it.seriesId.startsWith("krx.") }))), g.entry())
        g.protectedOpen = true
        assertEquals(c("same U GENERAL remains readable"), listOf(ONLINE), g.exposedIds())
    }

    @Test fun G05_derivedSealWithNoLiveEpochKeepsGeneralUnlessUserAlsoBlocked() = x.trial("G05") {
        for (userOpen in listOf(true, false)) {
            val g = x.graph(this); g.adopt(this, onlineDto(1500.0)); val stamp = g.entry().online200At
            assertTrue(c("K1 target present before derived seal retirement"), KRX_SERIES in g.ids())
            g.handSnapshot = a1Snap(record = KrxHandSnapshots.record(null), issuedRecord = KrxHandSnapshots.RECORD_K1,
                capabilityBlocks = setOf(TopicAccessBlock.DERIVED_SEAL),
                userBlocks = if (userOpen) emptySet() else setOf(TopicAccessBlock.PERSISTENCE_HOLD),
                userInvalidations = 3, capabilityInvalidations = 1, krxPermitSeq = 1, projectKrx = true)
            assertEquals(c("no live epoch; K1 removable"), setOf(g.scope("K1")) to GraphRuntimeRetirement.REMOVED, g.retire { true })
            assertEquals(c("GENERAL raw preserved"), listOf(ONLINE), g.ids())
            assertEquals(c("stamp preserved"), stamp, g.entry().online200At)
            if (userOpen) {
                assertNotNull(c("KRX-only seal keeps GENERAL protected admission"), g.exposed())
                assertEquals(c("KRX-only seal preserves GENERAL"), listOf(ONLINE), g.exposedIds())
            }
            else assertNull(c("independent USER block enforced"), g.exposed())
        }
    }

    @Test fun G06_retiredRealRequestAdoptsReservesPreparesAndWritesOnlyGeneral() = x.trial("G06") {
        for (open in listOf(true, false)) {
            val p = x.pac(this)
            val calls = mutableListOf<Pair<GraphV2AccessCapture, Boolean>>()
            val issuer = IssuerGraphWritePreparation(p.c::markGraphData)
            val g = x.graph(this, p, GraphV2WritePorts(GraphV2PrepareWrite { capture, wants ->
                calls += capture to wants; issuer.prepare(capture, wants)
            }, { error(c("preparation blocked $it")) }, { error(c("write diagnostic $it")) }))
            g.start(); g.coordinator.onActivated(KEY); runCurrent(); val old = g.sent.single()
            val before = p.snapshot; val k1 = p.store.record.krxCapabilityEpoch
            p.rotate(); if (open) p.reopen()
            assertEquals(c("retire request K1"), GraphRuntimeRetirement.REMOVED, g.retire { it.krxCapabilityEpoch == k1 }.second)
            p.sameGeneral(before)
            assertFalse("premise: G06 K1 response held and no newer result", old.tab.isCompleted)
            old.tab.complete(ok(onlineDto(1500.0))); runCurrent()
            assertNotNull(c("valid GENERAL completion is adopted"), g.state.entries[KEY])
            assertEquals(c("GENERAL alone adopted"), listOf(ONLINE), g.ids())
            assertEquals(c("completion stamp open=$open"), if (open) null else NOON, g.entry().online200At)
            assertEquals(c("GENERAL reservation"), 1, g.store.reservations.size)
            assertEquals(c("one preparation"), 1, calls.size)
            assertEquals(c("original GENERAL fence"), p.fence, calls.single().first.fence)
            assertNull(c("retired capture owns no KRX"), calls.single().first.krxCapabilityEpoch)
            assertFalse(c("wantsKrx false"), calls.single().second)
            assertEquals(c("GENERAL written"), GraphV2ComponentWriteOutcome.Replaced, g.store.writes.single().general)
            assertNull(c("no KRX write candidate"), g.store.writes.single().krx)
            val path = KrxBetaGraphData.generalPath(g.root, g.generalKey())
            assertTrue(c("GENERAL file exists"), path.isFile)
            assertTrue(c("K1 file zero"), g.root.walkTopDown().filter { it.isFile && KrxBetaGraphData.isKrx(g.root, it) }.none())
        }
    }

    @Test fun G07_realUserHoldRejectsOldResponseBeforeAdoptionReservationOrPreparation() = x.trial("G07") {
        val p = x.pac(this); var preparations = 0
        val g = x.graph(this, p, GraphV2WritePorts(GraphV2PrepareWrite { capture, wants ->
            preparations++; IssuerGraphWritePreparation(p.c::markGraphData).prepare(capture, wants)
        }, {}, {}))
        g.start(); g.coordinator.onActivated(KEY); runCurrent(); val old = g.sent.single()
        val use = checkNotNull(g.uses.acquire(p.fence))
        val k1 = checkNotNull(p.store.record.krxCapabilityEpoch)
        p.rotate()
        assertEquals(c("old request K1 retired before USER hold"), GraphRuntimeRetirement.REMOVED,
            g.retire { it.krxCapabilityEpoch == k1 }.second)
        p.userHold()
        assertFalse(c("old lifetime actually denied"), g.uses.admits(use))
        assertFalse("premise: G07 old response is still outstanding", old.tab.isCompleted)
        old.tab.complete(ok(onlineDto(1500.0))); runCurrent()
        assertNull(c("USER-held completion adopts nothing"), g.state.entries[KEY])
        assertTrue(c("USER-held completion reserves nothing"), g.store.reservations.isEmpty())
        assertEquals(c("USER-held completion prepares nothing"), 0, preparations)
    }

    @Test fun G08_freshRealUserLifetimeReadsNeitherOldCatalogNorFailureBeforeSync() = x.trial("G08") {
        val p = x.pac(this); val h = KrxBetaConsumerHolder(this, folder, p)
        try { h.freshUserWindow(p) } finally { h.close() }
    }

    @Test fun G09_realRotationKeepsOwnerGeneralCatalogPeriodFullscreenAndRawSelection() = x.trial("G09") {
        val p = x.pac(this); val h = KrxBetaConsumerHolder(this, folder, p)
        try { h.rotation(p) } finally { h.close() }
    }

    @Test fun G10_realUserHoldBlocksHolderInsideRetirementPublication() = x.trial("G10") {
        val p = x.pac(this); val h = KrxBetaConsumerHolder(this, folder, p)
        try { h.blocked(p) } finally { h.close() }
    }

    @Test fun G11_realUserHoldRefusesOldBatchPriceAndKeepsHandoverLoss() = x.trial("G11") {
        val p = x.pac(this); val fence = p.fence
        val use = checkNotNull(p.snapshot.acquireUse(fence))
        val at = NOON - 1.minutes
        val catalog = GraphV2Domain.catalog(com.jay.fxi.ui.premium.graph.TetherGraphData.catalog())
        val input = { value: Double -> TopicGraphInput.Observations(1, "fx:usd-krw", TopicGraphPath.WS,
            TopicUseAttribution(Any(), fence, 1, use), 1,
            listOf(TopicGraphCandidate.Quote("investing", "usd-krw", value, at, null),
                TopicGraphCandidate.Quote("investing", "usd-krw", value + 1, at - 10.minutes, null))) }
        val r = GraphRecorderReducer
        val ready = r.syncAccess(r.empty(), p.snapshot, fence)
        val first = r.observe(ready, input(1400.0), catalog, p.snapshot, fence, true, NOON)
        assertEquals("premise: G11 existing recorder series", 1, first.series.size)
        p.userHold()
        val denied = p.snapshot.admitsUse(use)
        assertFalse(c("real old lifetime denied"), denied)
        val result = r.observe(first, input(1999.0), catalog, p.snapshot, fence, denied, NOON)
        val state = result.series.values.single()
        val expected = requireGraphRecovery(first.series.values.single(), at - 10.minutes, at, GraphRecoveryReason.HANDOVER_LOSS, NOON)
        assertEquals(c("HANDOVER_LOSS covers complete refused span"), expected.pending, state.pending)
        assertEquals(c("refused span gaps retained"), expected.gapHistory, state.gapHistory)
        assertFalse(c("rejected price zero"), state.data.app.observations.any { it.rate == 1999.0 || it.rate == 2000.0 })
        assertTrue(c("HANDOVER_LOSS retained"), state.pending.values.any { GraphRecoveryReason.HANDOVER_LOSS in it.reasons })
        assertEquals(c("old observation preserved"), first.series.values.single().data.app.observations, state.data.app.observations)
    }

    @Test fun G12_sameLifetimeWithDifferentAuthFenceReadsCatalogOnlyAfterSync() = x.trial("G12") {
        val h = KrxBetaConsumerHolder(this, folder, null)
        try { h.changedFence() } finally { h.close() }
    }

    /**
     * One graph beside one session (CAP-G02), both on the test's clock and on one real PAC: every publication wakes the graph once, as
     * the product's own bridge does, and the server refuses KRX as often as it is asked for. Times are from the first refusal.
     */
    private inner class Handoff(private val test: TestScope, val label: String, private val tab: String, private val catalogs: Boolean, private val blind: Boolean) {
        val key = GraphKey(tab, GraphPeriod.ONE_WEEK)
        var undecided = 0
        val r = KrxSessionIntegrationRig(test, label, beforeRejectionRecheckArmed = { undecided++ })
        val s = KrxTimedSession(r) { KrxTimedSession.Reply.REFUSE }
        lateinit var g: KrxBetaGraphRig
        private var base = 0L
        private var prepared = 0
        private var preparedCatalogs = 0
        /** The graph's own requests as it registered them, tab and catalog. */
        private val tabsAsked = mutableListOf<Asked>()
        private val catalogsAsked = mutableListOf<Asked>()
        /** Publications as the graph was told of them: revision, when published, when told. */
        val told = mutableListOf<Triple<Long, Long, Long>>()
        /** When the graph took up another KRX configuration. */
        private val turned = mutableListOf<Long>()
        private var generation = 0L
        private lateinit var fence: TopicSessionFence
        private lateinit var lifetime: TopicUseLifetime
        private val lifetimes = mutableListOf<TopicUseLifetime?>()
        private var epoch: String? = null
        private val branches = mutableListOf<Branch>()

        private fun graph(name: String) = KrxSessionIntegrationRig.privateValue(g.coordinator, name)
        fun rel(at: Long) = s.since(at) - KrxTimedSession.TRIP
        fun tabs() = g.sent.drop(prepared).map { rel(base + it.atMs) }
        fun catalogTimes() = g.catalogAt.drop(preparedCatalogs).map { rel(base + it) }
        fun queries() = s.handovers().map { rel(it.at) }
        fun permits() = s.permits.values.map(::rel)

        /** Behind each input the graph took in: how far its KRX has turned, and what it now has asked for. */
        private fun took(turn: Long) {
            val next = graph("capabilityGeneration") as Long
            repeat((next - generation).toInt()) { turned += rel(s.now) }
            generation = next
            fun id(owner: Any?) = owner?.let { KrxSessionIntegrationRig.privateValue(it, "requestId") as Long? }
            fun note(asked: MutableList<Asked>, owner: Any?) {
                val request = id(owner) ?: return
                if (asked.none { it.requestId == request }) asked += Asked(turn, rel(s.now), request, id(graph("flipOwner")))
            }
            note(catalogsAsked, graph("catalogRequest"))
            note(tabsAsked, (graph("tabRequests") as Map<*, *>)[key])
        }

        suspend fun prepare() {
            s.start()
            fence = KrxSessionIntegrationRig.privateValue(checkNotNull(r.session), "fence") as TopicSessionFence
            base = test.testScheduler.currentTime
            g = KrxBetaGraphRig(test, folder.newFolder(), r.snapshot, fence, label, realSnapshot = { r.snapshot })
            g.tabs = listOf("usd", tab)
            if (!catalogs) g.catalogAnswer = { KrxBetaGraphData.status(503) }
            g.onTabSent = { sent -> if (sent.key == key) sent.tab.complete(ok(onlineDto(1500.0 + g.sent.size, GraphPeriod.ONE_WEEK, tab = tab))) }
            g.watchInputs(::took)
            g.start(); g.coordinator.onActivated(key); test.runCurrent()
            assertNotNull("premise: $label the graph holds a fresh tab", g.entry(key).online200At)
            assertTrue("premise: $label with KRX in it", KRX_SERIES in g.exposedIds(key))
            assertEquals("premise: $label its catalog", catalogs, g.state.catalog != null)
            calm()
            lifetime = checkNotNull(g.uses.acquire(fence))
            epoch = r.h.store.record.krxCapabilityEpoch
            prepared = g.sent.size
            preparedCatalogs = g.catalogAt.size
            listOf(tabsAsked, catalogsAsked, turned).forEach { it.clear() }
            r.beta!!.check.observe { shot ->
                val at = s.now
                lifetimes += shot.acquireUse(fence)
                g.scope.launch { told += Triple(shot.revision, at, s.now); g.coordinator.onContextChanged() }
            }
            if (blind) {
                r.processRefusals = false
                s.refuse = { request ->
                    r.ack(request, reject = true)
                    r.h.source.identityNulls = 1
                    val before = undecided
                    r.flushRefusals()
                    branches += Branch(undecided - before, r.h.source.identityNulls, r.pac.krxContestView?.state?.phase, r.h.store.record.krxCapabilityEpoch)
                }
            }
        }

        private fun calm() {
            assertEquals("premise: $label no recovery", 0, (graph("recoveryBudgets") as Map<*, *>).size)
            assertNull("premise: $label no cold start", graph("coldOwner"))
            assertNull("premise: $label no retry floor", graph("sharedRetryFloor"))
        }

        /** What holds however the refusals are taken: the same grant, each publication told at once, each flip's requests its own. */
        fun verify() {
            assertEquals(c("[$label] every publication reached the graph at once"), emptyList<Any>(), told.filter { it.second != it.third })
            assertEquals(c("[$label] the graph's KRX turned with every refusal and permit"), (s.refusals.map { rel(it.at) } + permits()).sorted(), turned)
            assertEquals(c("[$label] a catalog goes with a tab only when none is held"), if (catalogs) emptyList() else tabs(), catalogTimes())
            assertEquals(c("[$label] each tab is asked for by the flip itself"), tabs() to tabsAsked.map { it.requestId }, tabsAsked.map { it.at } to tabsAsked.map { it.flipRequestId })
            assertEquals(c("[$label] and the catalog by the very same turn, just ahead of it"),
                if (catalogs) emptyList() else tabsAsked.map { it.turn to it.requestId - 1 }, catalogsAsked.map { it.turn to it.requestId })
            assertEquals(c("[$label] no query beside the handovers and the row's own"),
                if (blind) emptyList() else listOf(Triple(QueryOrigin.CALLER, RefreshIntent.FORCE_PREMIUM, false)), s.others())
            assertEquals(c("[$label] each handover answer applied"), queries().map { it + KrxTimedSession.TRIP }, s.handovers().map { it.appliedAt?.let(::rel) })
            assertEquals(c("[$label] one refusal a permit"), s.sends.map { it.attempt.marker }, s.refusals.map { it.marker })
            for (refusal in s.refusals)
                assertEquals(c("[$label] the contest stands behind each refusal"), refusal.order to refusal.marker?.permitSeq, refusal.barrier to refusal.rejectedPermit)
            assertEquals(c("[$label] each refusal the app could place gave KRX a new epoch"), if (blind) 0 else s.refusals.size, s.refusals.count { it.rotated })
            assertEquals(c("[$label] one grant"), listOf(g.fence?.grant), r.issuer.reserved.map { it.grant }.distinct())
            assertEquals(c("[$label] one USER lifetime in every publication"), setOf<TopicUseLifetime?>(lifetime), lifetimes.toSet())
            assertTrue(c("[$label] the session kept its first connection"), s.keptFirstConnection())
            assertTrue("premise: $label a KRX read was with the server when it lost its permit", s.withdrawals.isNotEmpty())
            assertEquals(c("[$label] each such read was cancelled right then"), s.withdrawals.map { it.reads }, s.withdrawals.map { it.cancelled })
            assertEquals(c("[$label] KRX reads that outlive their permit"), emptyList<Long>(), s.strays.map { rel(it.at) })
            assertEquals(c("[$label] no graph event failures"), emptyList<Throwable>(), g.failures)
            calm()
        }

        /** Each refusal by itself: it goes once through the branch that cannot tell whose session it is, and leaves the contest waiting. */
        fun assertUndecided() =
            assertEquals(c("[$label] what each refusal went through"), s.refusals.map { Branch(1, 0, KrxContestPhase.AWAITING, epoch) }, branches)

        /** The graph's own closing, asked for by name: cancelling its scope brings it on only later, where nobody would see it fail. */
        fun closeCoordinator() { if (::g.isInitialized) g.coordinator.close() }
        fun closeGraph() { if (::g.isInitialized) g.close() }
    }

    /** One request of the graph's: the input that brought it, when, and the request its flip owner then waited for. */
    private data class Asked(val turn: Long, val at: Long, val requestId: Long, val flipRequestId: Long?)
    /** One refusal the app could not place: how often it took that branch, unreadable sessions left, the contest's phase and KRX's epoch. */
    private data class Branch(val undecided: Int, val nullsLeft: Int, val phase: KrxContestPhase?, val epoch: String?)

    /** Runs [body] on its own pair of rigs and takes both down, whatever it found; what fails only then is added to that. */
    private suspend fun TestScope.handoff(label: String, tab: String, catalogs: Boolean = true, blind: Boolean = false, body: suspend Handoff.() -> Unit) {
        val h = Handoff(this, label, tab, catalogs, blind)
        var failure: Throwable? = null
        try { h.prepare(); h.body() } catch (t: Throwable) { failure = t } finally {
            krxTakeDown(failure, { h.closeCoordinator() }, { h.closeGraph() }, { h.r.beta!!.check.assertHeld() }, { h.r.close() })
        }
    }

    /**
     * CAP-G02, the ordinary handover: refusal, query and permit come so fast that several changes fall into one flip, and its tab goes
     * out three seconds after the first of them. A yes that comes again while the contest waits brings no request and no permit.
     */
    @Test fun capG02_normalHandoff_reusesFlipDeadlineAcrossTabsAndCatalogFailures() = x.trial("CAP-G02") {
        for ((tab, catalogs) in listOf("tether" to true, "jpy" to true, "tether" to false)) {
            handoff("$tab, catalog ${if (catalogs) "held" else "503"}", tab, catalogs) {
                s.hear(5_050)
                s.at(10_100) { s.ask(RefreshIntent.FORCE_PREMIUM) }
                s.runUntil(60_099)
                assertEquals(c("[$label] flip tabs"), listOf(3_000L, 8_300, 18_500, 38_700), tabs())
                assertEquals(c("[$label] handover queries"), listOf(0L, 200, 5_400, 15_600, 35_800), queries())
                assertEquals(c("[$label] new permits"), listOf(100L, 5_300, 15_500, 35_700), permits())
                val asked = s.queries.single { it.origin == QueryOrigin.CALLER }
                assertEquals(c("[$label] a yes in the middle of a wait is taken in"), listOf(10_000L, 10_100), listOf(rel(asked.at), asked.appliedAt?.let(::rel)))
                assertEquals(c("[$label] repeated true uses FORCE_PREMIUM"), RefreshIntent.FORCE_PREMIUM, asked.intent)
                assertTrue("premise: $label it came in a wait", s.holds.any { asked.at >= it.from && checkNotNull(asked.appliedAt) < it.until })
                verify()
            }
        }
    }

    /**
     * CAP-G02 H1′: the app cannot read whose session a refusal was for, five times over. Nothing is decided then, the re-check waits
     * its five seconds, and what the contest hides and shows is five flips apart, each with its own deadline.
     */
    @Test fun capG02_liveReadFailure_hasFiveDistinctFlipDeadlines() = x.trial("CAP-G02H1P") {
        handoff("tether, session unreadable", "tether", blind = true) {
            s.hear(7_050)
            s.runUntil(61_000)
            assertEquals(c("[$label] handover queries"), listOf(5_000L, 10_200, 20_400, 35_600, 60_800), queries())
            assertEquals(c("[$label] flip tabs in the first minute"), listOf(3_000L, 8_100, 18_300, 33_500, 58_700), tabs().filter { it < 60_000 })
            assertEquals(c("[$label] new permits in the first minute"), listOf(5_100L, 15_300, 30_500, 55_700), permits().filter { it < 60_000 })
            assertUndecided()
            verify()
        }
    }
}
