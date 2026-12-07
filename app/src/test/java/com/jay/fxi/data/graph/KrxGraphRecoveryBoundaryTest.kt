package com.jay.fxi.data.graph

import com.jay.fxi.data.auth.AuthSnapshot
import com.jay.fxi.data.entitlements.admitsKrxUse
import com.jay.fxi.data.entitlements.admitsUse
import com.jay.fxi.data.graph.S6KrxGraphRig.Companion.GENERAL
import com.jay.fxi.data.graph.S6KrxGraphRig.Companion.KRX
import com.jay.fxi.data.remote.*
import com.jay.fxi.data.remote.S6KrxCleanupRig.Companion.field
import com.jay.fxi.data.remote.S6KrxCleanupRig.Companion.setField
import com.jay.fxi.data.remote.S6KrxGraphSessionRig.Companion.AT
import com.jay.fxi.data.remote.dto.*
import com.jay.fxi.domain.model.*
import com.jay.fxi.ui.graph.BandPoint
import com.jay.fxi.ui.graph.LinePoint
import com.jay.fxi.ui.graph.PreparedSeries
import com.jay.fxi.ui.premium.graph.GraphV2ChartModel
import com.jay.fxi.ui.premium.graph.GraphV2ScreenStateHolder
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.datetime.Instant
import okhttp3.Headers
import org.junit.Assert.assertSame
import org.junit.Test

/**
 * S10-9 S4-4a (Astra design r1 sections 2-4): KRX rows of the iOS 89e866de plan that the S6, tether and FX/DXY tests leave
 * open. Every consumer is real (S6KrxGraphRig): the checked PAC, the typed session and its wire ACKs, [GraphRecorder] and
 * [GraphV2RequestCoordinator]; the fakes are HTTP, the clock, persistence and disk.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class KrxGraphRecoveryBoundaryTest {
    private val oneDay = GraphKey("usd", GraphPeriod.ONE_DAY)
    private val closed = AT - 10.minutes

    /**
     * iOS T12 (`:260`) where K1 alone holds a demand: a closed KRX bucket is the tab's only demand, the 1d data is online
     * (a 200 without the KRX series, T15) and a 503 recovery round has set the next deadline (9 s on the 0/3/9/21/45/93 s
     * ladder). Kept: that deadline sends one request capturing K1, and the response supplying the bucket ends the demand.
     * Revoked before it through the actual PAC refresh, with USER access open: the capability change takes the entry offline,
     * so the deadline sends one request that captures no K1 and only confirms the 1d data; once it answers, nothing more is
     * sent through 93 s and beyond, no K1 is captured and K1 stays hidden, while the 1d key stays active and the clock runs.
     */
    @Test fun t12_revokingTheOnlyClosedKrxDemandStopsItsDueRound() = s63b1Test("KBd-T12", "kept", "revoked") { g, col ->
        g.start()
        val old = closedKrxDemand(g)
        val coordinator = g.readyCoordinator()
        coordinator.onActivated(oneDay); runCurrent()
        val t0 = testScheduler.currentTime
        val clock0 = g.clock.now()
        val first = g.need(g.sent.lastOrNull { it.key == oneDay }, "actual 1d request")
        g.eq("the first 1d request captures K1 alone", setOf(g.krxKey), captured(g, coordinator))
        first.response.complete(S6KrxGraphRig.ok(generalOnly())); runCurrent()
        g.yes("the 1d data is online", coordinator.state.value.entries[oneDay]?.online200At != null)
        g.yes("a 200 without the KRX series keeps K1's demand", closed in g.krx().pending)
        val beforeRound = g.sent.size
        at(g, t0, 2_999)
        g.eq("nothing before the 3 s round", beforeRound, g.sent.size)
        at(g, t0, 3_000)
        val round = g.need(g.sent.drop(beforeRound).singleOrNull(), "the 3 s recovery round sends one request")
        g.eq("the 3 s round is the 1d key", oneDay, round.key)
        g.yes("the 3 s round captures K1", g.krxKey in captured(g, coordinator))
        round.response.complete(status(503)); runCurrent()
        g.yes("a 503 keeps K1's demand", closed in g.krx().pending)
        val beforeDue = g.sent.size
        if (col == "kept") {
            at(g, t0, 8_999)
            g.eq("nothing before the 9 s deadline", beforeDue, g.sent.size)
            at(g, t0, 9_000)
            val due = g.need(g.sent.drop(beforeDue).singleOrNull(), "the 9 s deadline sends one request")
            g.eq("the 9 s round is the 1d key", oneDay, due.key)
            g.yes("the 9 s round captures K1", g.krxKey in captured(g, coordinator))
            due.response.complete(S6KrxGraphRig.ok(S6KrxGraphRig.tabDto(oneDay))); runCurrent()
            g.yes("the response supplying the bucket is applied", due.returned && g.krx().lastAppliedVersion != null)
            g.yes("the bucket's demand ends with its answer", closed !in g.krx().pending)
        } else {
            at(g, t0, 5_000)
            g.eq("premise: K1's demand is the tab's only demand before the end", GraphTabRecoveryDemand.Pending(true, false), demand(g))
            g.session.capEnd()
            g.yes("USER access stays open", g.snapshot.admitsUse(g.use))
            g.yes("K1 is closed", !g.snapshot.admitsKrxUse(g.need(old.krxGraphStamp, "K1 stamp").scope.use))
            g.eq("the recorder reads no demand left", GraphTabRecoveryDemand.None, demand(g))
            at(g, t0, 8_999)
            g.eq("nothing before the 9 s deadline", beforeDue, g.sent.size)
            at(g, t0, 9_000)
            // The capability change takes every entry offline (synchronizeCapabilityConfiguration); with a budget open, the
            // budget replaces the flip confirmation (requireFlipConfirmation), so one GENERAL request confirms the entry.
            val confirm = g.need(g.sent.drop(beforeDue).singleOrNull(), "one request at the 9 s deadline")
            g.eq("it is the 1d key", oneDay, confirm.key)
            g.yes("the entry it confirms went offline with the capability change", coordinator.state.value.entries[oneDay]?.online200At == null)
            g.eq("the offline 1d confirmation captures no recovery series",
                emptySet<GraphObservationSeriesKey>(), captured(g, coordinator))
            val k1 = g.print(g.krx())
            confirm.response.complete(S6KrxGraphRig.ok(S6KrxGraphRig.tabDto(oneDay))); runCurrent()
            g.yes("the 1d data is online again", coordinator.state.value.entries[oneDay]?.online200At != null)
            g.yes("the entry keeps no KRX", g.need(coordinator.protectedEntry(oneDay), "1d entry").tab.graph.series.none { it.seriesId == KRX })
            g.eq("its KRX half does not reach K1", k1, g.print(g.krx()))
            val afterConfirm = beforeDue + 1
            g.eq("the confirmation request returned", true, confirm.returned)
            g.eq("no extra request on confirmation completion", afterConfirm, g.sent.size)
            for (point in listOf(9_001L, 21_000L, 45_000L, 93_000L, 100_000L)) {
                at(g, t0, point)
                g.eq("no request at $point ms", afterConfirm, g.sent.size)
                g.yes("no K1 capture at $point ms", g.requests().none { it.seriesKey == g.krxKey })
                g.yes("K1 stays hidden at $point ms", g.krxKey !in g.exposed())
            }
            g.eq("the 1d key stays active", oneDay, field(coordinator, "activeKey"))
            g.yes("the clock ran 100 s past the first request", g.clock.now() >= clock0 + 100.seconds)
        }
    }

    /**
     * iOS T23 (`:271`) capability part with an active K1 beside a bank and the dollar index of the same tab, through the app
     * assembly (TopicRuntimeOwner -> GraphRuntimeAssembly). Before the end: K1 from the actual WS, kb.usd 1342.1 and dxy 105.1
     * are exposed, and the actual 1d registration captures K1. The actual PAC refresh ends the capability with USER access
     * open: KB and DXY keep their observations, tip, buckets and demand and stay exposed; K1 leaves exposure and capture, and
     * the assembly's own purge removes its raw data. A valid 200 for that request, returned before the end and handed to the
     * coordinator after it, carries GENERAL and a sentinel KRX price and seed that admission alone keeps: GENERAL is adopted,
     * and the sentinel reaches neither the recorder, the protected entry nor any holder publication; KB and DXY, which it
     * does not answer, stay as they were and stay exposed. The capability end advances while the USER invalidation count and
     * the original USER lifetime stay as they were.
     */
    @Test fun t23_capabilityEndKeepsBankAndDxyAndRejectsLateKrx() = s63b1Test("KBd-T23") { g, _ ->
        // The assembly's recorder reads the coordinator's (HTTP) catalog; the rig's own `catalog` feeds only its unused recorder.
        answerCatalogWith(g, catalogWith(listOf(GENERAL, KRX, KB, DXY)))
        val (assembly, _) = g.ownerAssembly()
        val recorder = assembly.recorder
        val coordinator = assembly.coordinator
        coordinator.onActivated(GraphKey("usd", GraphPeriod.THREE_MONTHS)); runCurrent()
        g.sent.filter { !it.response.isCompleted }.forEach { it.response.complete(S6KrxGraphRig.ok(S6KrxGraphRig.tabDto(it.key))) }
        runCurrent()
        g.eq("premise: the HTTP catalog lists KB and DXY for usd 1d", listOf(GENERAL, KRX, KB, DXY),
            g.need(coordinator.state.value.catalog, "the HTTP catalog").tabs["usd"]?.periods?.get(GraphPeriod.ONE_DAY)?.allSeries)
        val old = g.session.ws(1555.0, AT); runCurrent()
        val k1 = g.need(old.krxGraphStamp, "K1 stamp")
        val owner = g.need(g.owner, "owner")
        val originalUse = g.use
        val attribution = TopicUseAttribution(Any(), owner, 1, originalUse)
        // boundary-input: KB and DXY records with their original source and time, under the actual owner and use.
        recorder.observe(TopicGraphInput.Observations(200, "fx:usd-krw", TopicGraphPath.WS, attribution, 1,
            listOf(TopicGraphCandidate.Quote("kb", "usd-krw", 1342.1, AT, null))))
        recorder.observe(TopicGraphInput.Observations(201, "dxy:spot", TopicGraphPath.WS, attribution, 1,
            listOf(TopicGraphCandidate.DollarIndex(105.1, AT, "investing"))))
        runCurrent()
        val krxKey = g.krxKey
        val kbKey = GraphObservationSeriesKey(g.dataScope, KB)
        val dxyKey = GraphObservationSeriesKey(g.dataScope, DXY)
        fun raw() = recorder.state.value
        fun exposed() = recorder.exposed(owner, originalUse).keys
        g.yes("before the end: KRX, KB and DXY are exposed", exposed().containsAll(listOf(krxKey, kbKey, dxyKey)))
        g.eq("before the end: K1 owns the KRX series", k1, raw().krxSeriesOwners[KRX])
        g.yes("before the end: K1's actual observation", g.need(raw().series[krxKey], "KRX series").data.app.observations.any { it.rate == 1555.0 })
        g.eq("before the end: KB as observed", listOf(1342.1), g.need(raw().series[kbKey], "KB series").data.app.observations.map { it.rate })
        g.eq("before the end: DXY as observed", listOf(105.1), g.need(raw().series[dxyKey], "DXY series").data.app.observations.map { it.rate })
        val holder = g.holder(assembly, "usd")
        val call = g.need(g.sent.lastOrNull { it.key == oneDay && !it.response.isCompleted }, "the actual 1d request")
        g.yes("the 1d registration captures K1", krxKey in captured(g, coordinator))
        val kb = g.print(g.need(raw().series[kbKey], "KB"))
        val dxy = g.print(g.need(raw().series[dxyKey], "DXY"))
        val beforeEnd = g.snapshot
        val late = lateAnswer()
        val admittedLate = g.need((GraphV2Domain.admit(late, oneDay.tab, oneDay.period,
            coordinator.state.value.catalog) as? GraphTabAdmission.Accepted)?.tab, "the late 200 is admissible")
        g.eq("premise: admission keeps the late KRX price", SENTINEL,
            admittedLate.graph.series.single { it.seriesId == KRX }.points.single().rate)
        g.eq("premise: admission keeps the late KRX seed", SENTINEL, admittedLate.inProgress.getValue(KRX).close)
        val published = mutableListOf<GraphV2ChartModel>()
        val observer = g.scope.launch(UnconfinedTestDispatcher(testScheduler)) {
            holder.state.collect { state -> state.chart?.let { published += it } }
        }
        g.CompletionBarrier(coordinator).use { barrier ->
            call.response.complete(S6KrxGraphRig.ok(late)); runCurrent()
            g.yes("the request returned normally before the end", call.returned && !call.cancelled)
            g.eq("its completion is produced and held", 1, barrier.enqueued)
            published.clear()
            g.session.capEnd(); runCurrent()
            g.yes("the capability end advances",
                g.need(g.snapshot.lastCapabilityEnd, "capability end").sequence > (beforeEnd.lastCapabilityEnd?.sequence ?: 0L))
            g.eq("the USER invalidation count is unchanged", beforeEnd.userInvalidations, g.snapshot.userInvalidations)
            g.yes("the original USER lifetime stays open", g.snapshot.admitsUse(originalUse))
            g.yes("K1 is closed", !g.snapshot.admitsKrxUse(k1.scope.use))
            g.eq("after the end: KB is unchanged", kb, g.print(g.need(raw().series[kbKey], "KB")))
            g.eq("after the end: DXY is unchanged", dxy, g.print(g.need(raw().series[dxyKey], "DXY")))
            g.yes("after the end: KB and DXY stay exposed", exposed().containsAll(listOf(kbKey, dxyKey)))
            g.yes("after the end: K1 is not exposed", krxKey !in exposed())
            g.yes("after the end: no K1 capture",
                recorder.captureRequests(setOf(krxKey), owner, originalUse).isEmpty())
            val purge = g.need(assembly.krxMemoryPurgeState, "the assembly's own purge ran")
            g.yes("premise: the purge completed", purge.failure == null && purge.outcome?.let { it.removed && !it.unresolved } == true)
            g.yes("the purge removed K1's raw data", krxKey !in raw().series && k1 !in raw().krxSeriesOwners.values)
            barrier.release()
        }
        runCurrent()
        val entry = g.need(coordinator.protectedEntry(oneDay), "the late completion was consumed")
        g.yes("GENERAL from the late answer is adopted", entry.tab.graph.series.any { it.seriesId == GENERAL })
        g.yes("the protected entry has no KRX points or seed",
            entry.tab.graph.series.none { it.seriesId == KRX } && KRX !in entry.tab.inProgress)
        val sentinelValues = setOf(SENTINEL, SENTINEL - 2, SENTINEL + 2)
        g.yes("the protected entry has no KRX sentinel",
            entry.tab.graph.series.flatMap { it.points }.none { point ->
                listOfNotNull(point.rate, point.low, point.high).any { it in sentinelValues }
            } && entry.tab.inProgress.values.none { seed ->
                listOf(seed.close, seed.low, seed.high).any { it in sentinelValues }
            })
        g.yes("no K1 after the late answer", krxKey !in raw().series && k1 !in raw().krxSeriesOwners.values && krxKey !in exposed())
        g.yes("the sentinel reaches no recorder series", raw().series.values.none { s ->
            s.data.app.observations.any { it.rate == SENTINEL } || s.data.serverBuckets.values.any(::carriesSentinel) })
        g.eq("KB is unchanged by an answer without it", kb, g.print(g.need(raw().series[kbKey], "KB")))
        g.eq("DXY is unchanged by an answer without it", dxy, g.print(g.need(raw().series[dxyKey], "DXY")))
        g.yes("premise: the holder published after the end", published.isNotEmpty())
        g.yes("KB and DXY stay exposed after the late answer", exposed().containsAll(listOf(kbKey, dxyKey)))
        g.yes("no holder publication after the end renders KRX", published.none { KRX in it.renderedIds })
        g.yes("no holder publication after the end contains a KRX sentinel", published.none { chart ->
            chart.prepared.bySeries.values.any { series ->
                series.linePoints.any { it.rate in sentinelValues } ||
                    series.bandPoints.any { it.low in sentinelValues || it.high in sentinelValues }
            }
        })
        g.yes("the holder renders GENERAL", holder.currentState().chart?.renderedIds?.contains(GENERAL) == true)
        observer.cancel()
    }

    /**
     * iOS T13 (`:261`) with the KRX part of T22 (`:270`): one K1 series read by the dollar and tether tabs of one app assembly.
     * The first tab mounts and its 1d request captures K1; the second mounts and its request captures K1 again. K1 observes
     * 1342.1 in B, the bucket of the rig clock, and the answers carry the common KRX seed [1341.7, 1341.9] for B. Where the
     * first request's answer completes last it is the older one and carries a distinct seed [1340.4, 1340.6] instead. Either
     * way both tabs, inline and fullscreen, read at one fixed now the same KRX line ending at 1342.1 and the same B range
     * [1341.7, 1342.1] at B's start and at the live edge, from the version the newer answer applied; the older answer,
     * completing last, changes neither. Each registration carries K1's original stamp and the second a higher application
     * version; in order, each answer applies its own version. While the older answer completing last is handled, its tab
     * receives the distinct seed and no publication of either tab carries its low, high or close in a line or a band.
     * Fullscreen is read with its own token visible, shown only after hiding the inline surface has cleared the live edge.
     */
    @Test fun t13_t22_bothTabsPublishTheSameKrxRangeAcrossReversedReplies() = s63b1Test("KBd-T13",
        "usd-first/in-order", "usd-first/reversed", "tether-first/in-order", "tether-first/reversed") { g, col ->
        val mount = if (col.startsWith("usd")) listOf("usd", "tether") else listOf("tether", "usd")
        val (assembly, _) = g.ownerAssembly()
        val recorder = assembly.recorder
        assembly.coordinator.onActivated(GraphKey("usd", GraphPeriod.THREE_MONTHS)); runCurrent()
        g.sent.filter { !it.response.isCompleted }.forEach { it.response.complete(S6KrxGraphRig.ok(S6KrxGraphRig.tabDto(it.key))) }
        runCurrent()
        g.need(assembly.coordinator.state.value.catalog, "premise: the HTTP catalog")
        val observedAt = g.clock.now()
        val b = graphObservationBucketStart(observedAt)
        val k1 = g.need(g.session.ws(1342.1, observedAt).krxGraphStamp, "K1 stamp"); runCurrent()
        g.eq("premise: K1 owns the KRX series", k1, recorder.state.value.krxSeriesOwners[KRX])
        val holders = mutableMapOf<String, GraphV2ScreenStateHolder>()
        val calls = mutableListOf<S6KrxGraphRig.Sent>()
        val versions = mutableListOf<Long>()
        for (tab in mount) {
            holders[tab] = g.holder(assembly, tab)
            val key = GraphKey(tab, GraphPeriod.ONE_DAY)
            calls += g.need(g.sent.lastOrNull { it.key == key && !it.response.isCompleted }, "the actual $tab 1d request")
            val request = g.need(recoveryRequests(g, assembly.coordinator, key).singleOrNull { it.seriesKey == g.krxKey },
                "the $tab 1d registration captures K1")
            g.eq("the $tab registration carries the original K1 stamp", k1, request.krxGraphStamp)
            versions += request.applicationVersion
        }
        val (older, newer) = calls
        val (olderVersion, newerVersion) = versions
        g.yes("the second registration has a higher application version", newerVersion > olderVersion)
        fun complete(call: S6KrxGraphRig.Sent, low: Double, high: Double) {
            call.response.complete(S6KrxGraphRig.ok(krxSeeded(call.key, low, high, b))); runCurrent()
            g.yes("the ${call.key.tab} request returned", call.returned && !call.cancelled)
        }
        if (col.endsWith("in-order")) {
            complete(older, 1341.7, 1341.9)
            g.eq("the first answer applies its own version", olderVersion,
                recorder.state.value.series[g.krxKey]?.lastAppliedVersion)
        }
        complete(newer, 1341.7, 1341.9)
        g.eq("the second answer applies its own version", newerVersion,
            recorder.state.value.series[g.krxKey]?.lastAppliedVersion)
        for (holder in holders.values) holder.setSurfaceVisible(g.need(holder.currentState().inlineToken, "inline token"), true)
        runCurrent()
        val reads = linkedMapOf<String, Pair<PreparedSeries, Instant?>>()
        fun read(label: String, tabs: List<String> = listOf("usd", "tether")) {
            for (tab in tabs) {
                val chart = g.need(holders.getValue(tab).currentState().chart, "$label $tab chart")
                g.yes("$label $tab renders KRX", KRX in chart.renderedIds)
                reads["$label/$tab"] = chart.prepared.bySeries.getValue(KRX) to chart.rightEdgeNow
            }
        }
        if (col.endsWith("reversed")) {
            // The first-mounted tab has no chart until its own (older) answer completes; the newer tab is read before it.
            read("inline-before-older", listOf(newer.key.tab))
            val publications = mutableListOf<PreparedSeries>()
            val observers = holders.values.map { holder ->
                g.scope.launch(UnconfinedTestDispatcher(testScheduler)) {
                    holder.state.collect { state -> state.chart?.prepared?.bySeries?.get(KRX)?.let { publications += it } }
                }
            }
            try {
                publications.clear()
                complete(older, 1340.4, 1340.6)
                val oldEntry = g.need(assembly.coordinator.protectedEntry(older.key), "the older HTTP completion was consumed")
                val oldSeed = oldEntry.tab.inProgress.getValue(KRX)
                g.eq("the older tab received its distinct seed", Triple(1340.4, 1340.6, 1340.5),
                    Triple(oldSeed.low, oldSeed.high, oldSeed.close))
                val oldSeedValues = setOf(oldSeed.low, oldSeed.high, oldSeed.close)
                g.eq("the older answer keeps the newer recorder version", newerVersion,
                    recorder.state.value.series[g.krxKey]?.lastAppliedVersion)
                g.yes("a KRX chart was published while handling the older answer", publications.isNotEmpty())
                g.yes("no publication uses the older seed", publications.none { series ->
                    series.linePoints.any { it.rate in oldSeedValues } ||
                        series.bandPoints.any { it.low in oldSeedValues || it.high in oldSeedValues }
                })
            } finally {
                observers.forEach { it.cancel() }
            }
        }
        read("inline")
        for (holder in holders.values) {
            val inline = g.need(holder.currentState().inlineToken, "inline token")
            holder.enterFullscreen(inline); runCurrent()
            val fullscreen = g.need(holder.currentState().fullscreenToken, "fullscreen token")
            holder.setSurfaceVisible(inline, false)
            runCurrent()
            val hidden = g.need(holder.currentState().chart, "chart after hiding inline")
            g.eq("hiding inline clears the live edge before fullscreen is shown", null, hidden.rightEdgeNow)
            holder.setSurfaceVisible(fullscreen, true)
        }
        runCurrent()
        read("fullscreen")
        g.eq("premise: every read is in B", b, graphObservationBucketStart(g.clock.now()))
        val now = g.need(reads.getValue("inline/usd").second, "a live edge")
        val first = reads.getValue("inline/usd").first
        for ((label, value) in reads) {
            val (krx, edge) = value
            g.eq("$label: one fixed now", now, edge)
            g.eq("$label: B range at the bucket start", BandPoint(b, 1341.7, 1342.1),
                krx.bandPoints.singleOrNull { it.ts == b })
            g.eq("$label: B range at the live edge", BandPoint(now, 1341.7, 1342.1), krx.bandPoints.last())
            g.eq("$label: the line ends at K1's 1342.1", LinePoint(now, 1342.1), krx.linePoints.last())
            g.eq("$label: the same KRX line as the dollar tab", first.linePoints, krx.linePoints)
            g.eq("$label: the same KRX band as the dollar tab", first.bandPoints, krx.bandPoints)
        }
    }

    // --- helpers ----------------------------------------------------------------------------------------------------------

    private val KB = "kb.usd"
    private val DXY = "dxy"
    private val SENTINEL = 1999.9

    /**
     * boundary-input: the rig's HTTP fetcher answers the catalog with [body]; tab requests go to the rig's own fetcher. Set by
     * reflection, so the S6 fixture (pinned by the S6 source inventory) is unchanged; read back to catch fixture drift.
     */
    private fun answerCatalogWith(g: S6KrxGraphRig, body: GraphV2CatalogResponse) {
        val original = g.fetcher
        val wrapped = object : GraphV2Fetching {
            override suspend fun catalog(owner: AuthSnapshot, useAdmitted: () -> Boolean) = S6KrxGraphRig.ok(body)
            override suspend fun tab(owner: AuthSnapshot, key: GraphKey, useAdmitted: () -> Boolean) = original.tab(owner, key, useAdmitted)
        }
        setField(g, "fetcher", wrapped)
        assertSame("premise: the catalog answer is installed", wrapped, g.fetcher)
    }

    /** The rig's catalog with [usdOneDay] as the usd 1d series. */
    private fun catalogWith(usdOneDay: List<String>) = S6KrxGraphRig.catalogDto().let { c ->
        c.copy(tabs = c.tabs.map { t -> if (t.id == "usd") t.copy(periods = t.periods + ("1d" to GraphV2CatalogPeriod(usdOneDay, usdOneDay))) else t })
    }

    /** A valid 1d answer with GENERAL at the rig's values and KRX at the sentinel, each with an in-progress seed. */
    private fun lateAnswer(): GraphV2TabResponse = S6KrxGraphRig.tabDto(oneDay).let { tab ->
        tab.copy(series = tab.series.map { s -> if (s.id == KRX) s.copy(data = s.data.map { it.copy(rate = SENTINEL) }) else s },
            inProgress = tab.inProgress?.mapValues { (id, seed) ->
                if (id == KRX) seed.copy(high = SENTINEL + 2, low = SENTINEL - 2, close = SENTINEL) else seed })
    }

    private fun carriesSentinel(bucket: GraphServerBucket): Boolean = when (bucket) {
        is GraphServerBucket.Seeds -> bucket.close == SENTINEL || bucket.range.high == SENTINEL + 2 || bucket.range.low == SENTINEL - 2
        is GraphServerBucket.Closed -> bucket.point.rate == SENTINEL
    }

    /** A valid 1d answer whose KRX in-progress seed for bucket [b] is [low, high]; GENERAL keeps the rig's values. */
    private fun krxSeeded(key: GraphKey, low: Double, high: Double, b: Instant): GraphV2TabResponse = S6KrxGraphRig.tabDto(key).let { tab ->
        tab.copy(inProgress = tab.inProgress?.mapValues { (id, seed) ->
            if (id == KRX) seed.copy(bucketStart = b, high = high, low = low, close = (low + high) / 2, sampledAt = b) else seed })
    }

    /** G16's prefix: the actual WS end and resumed observation leave K1 one closed demand at [closed]; no GENERAL series. */
    private suspend fun closedKrxDemand(g: S6KrxGraphRig): TopicGraphInput.Observations {
        val input = g.adopt(at = closed)
        val from = g.session.inputs.size; val wires = g.r.wires.size
        g.r.wire.drop(); g.r.drain()
        g.yes("premise: the actual WS end produced continuity", g.session.inputs.drop(from).filterIsInstance<TopicGraphInput.Continuity>()
            .any { it.kind == TopicGraphEventKind.DELIVERY_INTERRUPTED && input.topic in it.topics })
        g.r.until(g.c("premise: a new connection for the resumed producer"), 2_600) { g.r.wires.size == wires + 1 }
        g.r.open(); g.r.ack(g.session.cleanup.lastKrxRequest())
        g.session.ws(1556.0, AT - 9.minutes)
        g.yes("premise: K1 holds the closed demand", closed in g.krx().pending)
        g.yes("premise: no GENERAL series", g.raw.series.keys.none { it.seriesId == GENERAL })
        g.eq("premise: K1's closed demand alone, no mapping wait", GraphTabRecoveryDemand.Pending(true, false), demand(g))
        return input
    }

    private fun demand(g: S6KrxGraphRig) = g.recorder.recoveryDemand("usd", g.need(g.owner, "owner"), g.use, g.clock.now())

    private fun at(g: S6KrxGraphRig, t0: Long, offset: Long) {
        val wait = t0 + offset - g.test.testScheduler.currentTime
        check(wait >= 0) { "premise: the clock is already past $offset ms" }
        g.test.advanceTimeBy(wait); g.test.runCurrent()
    }

    /** The series keys the in-flight registration of [key] captured. */
    private fun captured(g: S6KrxGraphRig, coordinator: GraphV2RequestCoordinator, key: GraphKey = oneDay): Set<GraphObservationSeriesKey> =
        recoveryRequests(g, coordinator, key).mapTo(linkedSetOf()) { it.seriesKey }

    /** The recovery requests the in-flight registration of [key] captured. */
    private fun recoveryRequests(g: S6KrxGraphRig, coordinator: GraphV2RequestCoordinator, key: GraphKey): List<GraphRecoveryRequest> {
        @Suppress("UNCHECKED_CAST") val registered = field(coordinator, "tabRequests") as Map<GraphKey, Any>
        val registration = g.need(registered[key], "the $key registration is in flight")
        @Suppress("UNCHECKED_CAST")
        return field(registration, "recoveryRequests") as List<GraphRecoveryRequest>
    }

    /** A valid 1d response without the KRX series (T15's missing-series answer). */
    private fun generalOnly(): GraphV2TabResponse = S6KrxGraphRig.tabDto(oneDay).let { tab ->
        tab.copy(series = tab.series.filter { it.id == GENERAL }, inProgress = tab.inProgress?.filterKeys { it == GENERAL })
    }

    private fun <T> status(code: Int): AuthenticatedHttpResponse<T> = AuthenticatedHttpResponse(
        code, Headers.headersOf(), null,
        AuthenticatedHttpFailure(code, Headers.headersOf(), byteArrayOf(), null, null, AuthenticatedFailureKind.OTHER_HTTP),
        byteArrayOf(1)
    )
}
