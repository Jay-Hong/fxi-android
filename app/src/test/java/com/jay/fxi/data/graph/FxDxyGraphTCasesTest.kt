package com.jay.fxi.data.graph

import com.jay.fxi.data.auth.AuthIdentityFence
import com.jay.fxi.data.entitlements.EntitlementsIdentity
import com.jay.fxi.data.entitlements.TopicAccessBlock
import com.jay.fxi.data.entitlements.TopicAccessEnd
import com.jay.fxi.data.entitlements.TopicAccessEndReason
import com.jay.fxi.data.entitlements.TopicAccessFacts
import com.jay.fxi.data.entitlements.TopicAccessSnapshot
import com.jay.fxi.data.graph.GraphRecoveryReason.RECEIVE_GAP
import com.jay.fxi.data.remote.TopicGrantToken
import com.jay.fxi.data.remote.TopicGraphAuthority
import com.jay.fxi.data.remote.TopicGraphCandidate
import com.jay.fxi.data.remote.TopicGraphEventKind
import com.jay.fxi.data.remote.TopicGraphInput
import com.jay.fxi.data.remote.TopicGraphPath
import com.jay.fxi.data.remote.TopicSessionFence
import com.jay.fxi.data.remote.TopicUseAttribution
import com.jay.fxi.data.remote.TopicUseLifetime
import com.jay.fxi.domain.model.FreeGraph
import com.jay.fxi.domain.model.FreeGraphPoint
import com.jay.fxi.domain.model.FreeGraphSeries
import com.jay.fxi.domain.model.GraphCatalog
import com.jay.fxi.domain.model.GraphCatalogPeriod
import com.jay.fxi.domain.model.GraphCatalogTab
import com.jay.fxi.domain.model.GraphPeriod
import com.jay.fxi.domain.model.GraphV2InProgress
import com.jay.fxi.domain.model.GraphV2Tab
import kotlin.time.Duration.Companion.hours
import kotlinx.datetime.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * S4-4a (JVM): the iOS synthetic cases applied to the bank and investing adapter, per currency, and to the dollar-index adapter,
 * for the recorder and seeded-reducer cases listed below.
 *
 * Oracles: ANDROID_V2_PLAN.md S4-4a (bank, investing per currency and DXY adapters pass the iOS 89e866d synthetic inputs as
 * written - T02, T04-T12, T14-T21, T23 general part, T25 free regression, T26 banks - and the low-symmetric rows); iOS 89e866d
 * GRAPH_LIVE_BAND_IMPLEMENTATION_PLAN.md :249-274 (T01-T26) and :280-286 (low-symmetric rows), B = 20:00-20:10 KST, no server
 * seed unless stated. DXY carries no range or shading contract (DxyGraphObservationAdapterTest E2 design; plan :1360-1364), so
 * the range rows run over the 27 FX series only and the time and recovery rows over those and every dollar-index supplier.
 *
 * Here, through the shared recorder or the seeded reducer exactly as the tether rows in TetherGraphObservationAdapterTest:
 * T02, T04 (time), T06/T06-L, T07/T07-L, T08/T08-L, T10/T10-L, T26 (FX range), T11 capture part and T15, T14, T12 recorder
 * part, T23 general part (FX and DXY). Rows already applied per source and currency elsewhere: T17, T18
 * (FxGraphObservationAdapterTest M05, M06), T19 (M07), T20 (DxyGraphObservationAdapterTest X04).
 * For T11 after capture, GraphV2RecoveryRequestContractTest R2/R3 cover joining, failure, cancellation and a current-bucket
 * cache hit. GraphRecoveryBudgetContractTest P02 checks the demand after retry exhaustion. TetherGraphRecoveryTest M, C2,
 * L, I, W and H check a closed-bucket cache hit, reconnect cooldown, Retry-After, joining, withdrawal and handoff on the
 * shared request path. T05, T09, T16 and T21 projection and publication cases are in GraphV2LiveProjectionTest,
 * GraphV2LivePublishTest and TetherGraphPublishTest. T25 for the free USD, JPY and EUR tabs is in FreeSnapshotViewModelTest
 * u3 and u4. Recovery-state rows do not depend on the price, so the dollar index takes the same
 * synthetic prices there.
 */
class FxDxyGraphTCasesTest {

    private val scope = GraphDataScope("u1", "e1")
    private val sources = listOf("investing", "kb", "hana", "shinhan", "woori", "ibk", "nh", "sc", "bs")
    private val currencies = listOf("usd", "jpy", "eur")
    private val suppliers = listOf("investing", "cnbc", "yahoo")

    private fun kst(hhmmss: String): Instant = Instant.parse("2026-10-06T$hhmmss+09:00")

    private val a = kst("19:50:00")
    private val b = kst("20:00:00")
    private val now = kst("20:02:00")

    private fun ids(ccy: String) = sources.map { "$it.$ccy" }
    private fun tab(id: String, oneDay: List<String>) =
        GraphCatalogTab(id, id, emptyMap(), mapOf(GraphPeriod.ONE_DAY to GraphCatalogPeriod(oneDay, oneDay.take(3))))
    private val current = GraphCatalog(
        1.hours,
        mapOf(
            "usd" to tab("usd", ids("usd") + "dxy" + "krx.usd-krw-futures"),
            "jpy" to tab("jpy", ids("jpy")),
            "eur" to tab("eur", ids("eur")),
            "tether" to tab("tether", listOf("bithumb.usdt-krw", "investing.usd", "kb.usd", "hana.usd", "dxy", "dxy_futures"))
        )
    )

    private val grant = TopicGrantToken(7L)
    private val fence = TopicSessionFence(AuthIdentityFence("u1", 1L), "e1", grant)
    private val lifetime = TopicUseLifetime(grant, 3L)
    private val attribution = TopicUseAttribution(Any(), fence, 1L, lifetime)

    /**
     * One adapter series a row runs over: the topic carrying it, its series id, its tab, its source and asset, and the topics a
     * loss names so the waiting-series premise of T12 is not empty (the dollar index has one series, so `fx:usd-krw` joins it).
     */
    private class Subject(
        val label: String,
        val topic: String,
        val tab: String,
        val seriesId: String,
        val source: String,
        val asset: String,
        val lost: Set<String>,
        val waiting: Set<String>,
        val send: (Double, Instant) -> TopicGraphCandidate
    )

    private val fx = currencies.flatMap { ccy ->
        sources.map { source ->
            Subject(
                "$source.$ccy", "fx:$ccy-krw", ccy, "$source.$ccy", source, "$ccy-krw",
                setOf("fx:$ccy-krw"), (ids(ccy) - "$source.$ccy").toSet()
            ) { rate, t -> TopicGraphCandidate.Quote(source, "$ccy-krw", rate, t, null) }
        }
    }
    private val dxy = suppliers.map { source ->
        Subject(
            "dxy by $source", "dxy:spot", "usd", "dxy", source, "dxy",
            setOf("dxy:spot", "fx:usd-krw"), ids("usd").toSet()
        ) { rate, t -> TopicGraphCandidate.DollarIndex(rate, t, source) }
    }
    private val all = fx + dxy

    private fun key(id: String) = GraphObservationSeriesKey(scope, id)
    private fun id(subject: Subject, rate: Double, t: Instant) = GraphObservationId(subject.source, subject.asset, t, rate)
    private fun batch(subject: Subject, rate: Double, t: Instant, sequence: Long = 1) =
        TopicGraphInput.Observations(sequence, subject.topic, TopicGraphPath.WS, attribution, 1L, listOf(subject.send(rate, t)))

    // --- the recorder ---------------------------------------------------------------------------------------------------

    private val R = GraphRecorderReducer
    private fun snap(
        revision: Long,
        userEnd: Long? = null,
        capabilityEnd: Long? = null,
        capabilityBlocks: Set<TopicAccessBlock> = emptySet(),
        floor: Long = 0L
    ) =
        TopicAccessSnapshot(
            revision = revision,
            facts = TopicAccessFacts.NONE.copy(
                token = grant, binding = EntitlementsIdentity("u1", 1L), tokenStanding = true,
                userBlocks = emptySet(), capabilityBlocks = capabilityBlocks
            ),
            userInvalidations = 3L,
            lastUserEnd = userEnd?.let {
                TopicAccessEnd(it, TopicAccessEndReason.AUTHORITATIVE_LOSS, EntitlementsIdentity("u1", 1L), "u1", "e1")
            },
            lastCapabilityEnd = capabilityEnd?.let {
                TopicAccessEnd(it, TopicAccessEndReason.CAPABILITY_REVOKED, EntitlementsIdentity("u1", 1L), "u1", "K1")
            },
            userEndInvalidationsFloor = floor
        )
    private fun ready() = R.syncAccess(R.empty(), snap(1), fence)
    private fun observe(s: GraphRecorderState, subject: Subject, rate: Double, t: Instant, sequence: Long = 1, at: Instant = now) =
        R.observe(s, batch(subject, rate, t, sequence), current, snap(1), fence, true, at)
    private fun series(s: GraphRecorderState, subject: Subject) = s.series.getValue(key(subject.seriesId))
    private fun range(s: GraphRecoverableState, start: Instant) = s.data.app.buckets.getValue(start).let { it.low.rate to it.high.rate }
    private fun pending(s: GraphRecorderState, subject: Subject) = series(s, subject).pending.keys
    private fun reasons(s: GraphRecorderState, subject: Subject, start: Instant) = series(s, subject).pending[start]?.reasons.orEmpty()
    private fun capture(s: GraphRecorderState, subject: Subject) = R.captureRequests(s, setOf(key(subject.seriesId)), snap(1), fence, true)
    private fun respond(s: GraphRecorderState, request: GraphRecoveryRequest, tab: GraphV2Tab, at: Instant) =
        R.applyResponse(s, request, tab, snap(1), fence, true, at)
    private fun resumed(topic: String) = TopicGraphInput.Continuity(
        9L, TopicGraphEventKind.DELIVERY_RESUMED, null, setOf(topic), setOf(TopicGraphPath.WS),
        TopicGraphAuthority(Any(), fence, 1L, lifetime), 1L, 1_000L
    )
    /** The state classes have no value equality, so series are compared by their readable fields. */
    private fun print(s: GraphRecoverableState) = listOf(
        s.data.app.buckets, s.data.app.tip, s.data.app.observations, s.data.serverBuckets, s.pending, s.gapHistory, s.generation
    )

    /** A 1d response of [subject]'s tab: its series with [points] (or none when absent) and an in-progress [seed]. */
    private fun seededTab(
        subject: Subject,
        seed: GraphV2InProgress? = null,
        points: List<FreeGraphPoint> = emptyList(),
        fetchedAt: Instant,
        present: Boolean = true
    ) = GraphV2Tab(
        subject.tab, GraphPeriod.ONE_DAY, "10min", fetchedAt,
        FreeGraph("10min", if (present) listOf(FreeGraphSeries(subject.seriesId, points)) else emptyList()),
        if (seed != null && present) mapOf(subject.seriesId to seed) else emptyMap()
    )

    // --- time (T02, T04), every FX series and dollar-index supplier ---------------------------------------------------------

    /**
     * T02 and T04: a record stamped 19:59:55 that arrives at 20:02 stays in the 19:50 bucket under its own time and makes no
     * observation at the receive time; 19:59:59.999 and 20:00:00 each fall in their own bucket without copying into the other.
     * FX ranges are checked too; a dollar-index range is not a display contract.
     */
    @Test fun T02_T04_aRecordKeepsItsOwnTimeAndBucket() {
        for (subject in all) {
            val late = series(observe(ready(), subject, 1342.0, kst("19:59:55"), at = kst("20:02:00")), subject)
            assertEquals(subject.label, setOf(id(subject, 1342.0, kst("19:59:55"))), late.data.app.observations)
            assertEquals(subject.label, setOf(a), late.data.app.buckets.keys)

            var s = observe(ready(), subject, 1342.0, kst("19:59:59.999"), at = kst("20:00:30"))
            s = observe(s, subject, 1341.5, b, sequence = 2, at = kst("20:00:30"))
            val edge = series(s, subject)
            assertEquals(
                subject.label, setOf(id(subject, 1342.0, kst("19:59:59.999")), id(subject, 1341.5, b)), edge.data.app.observations
            )
            assertEquals(subject.label, setOf(a, b), edge.data.app.buckets.keys)
            if (subject in fx) {
                assertEquals(subject.label, 1342.0 to 1342.0, range(edge, a))
                assertEquals(subject.label, 1341.5 to 1341.5, range(edge, b))
            }
        }
    }

    // --- seeds and closed buckets (T06, T07, T10, T26 and the low rows), every FX series ------------------------------------

    private fun seeded(subject: Subject) = GraphSeededObservationState.empty(key(subject.seriesId), GraphObservationOrder(emptyList()))
    /** Maps one record through the FX adapter (exactly one observation, so the row cannot pass on an empty mapping). */
    private fun observed(s: GraphSeededObservationState, subject: Subject, rate: Double, t: Instant): GraphSeededObservationState {
        val mapped = fxGraphObservations(scope, batch(subject, rate, t), current)
        assertEquals(subject.label, listOf(GraphObservation(key(subject.seriesId), id(subject, rate, t))), mapped)
        return reduceSeededGraphObservations(s, mapped).state
    }
    private fun unreplaced(s: GraphSeededObservationState, start: Instant) =
        composeGraphBucket(s, start) as GraphComposedBucket.Unreplaced

    /** T06 and T06-L: an app high 1342.1 (low 1341.5) in B survives a later seed `[1341.7, 1341.9]` and stays the close. */
    @Test fun T06_anAppExtremeSurvivesALaterSeed() {
        val cases = listOf("T06" to (1342.1 to (1341.7 to 1342.1)), "T06-L" to (1341.5 to (1341.5 to 1341.9)))
        for (subject in fx) for ((row, case) in cases) {
            val (app, expected) = case
            var s = observed(seeded(subject), subject, app, kst("20:01:00"))
            s = applyGraphServerTab(
                s, scope, seededTab(subject, GraphV2InProgress(b, 1341.9, 1341.7, 1341.8, kst("20:05:00")), fetchedAt = kst("20:05:00")),
                kst("20:05:00")
            )
            val bucket = unreplaced(s, b)
            assertEquals("${subject.label} $row", expected, bucket.range.low to bucket.range.high)
            assertEquals("${subject.label} $row", app, bucket.close, 0.0)
        }
    }

    /** T07 and T07-L: a flat seed of 1346.4 (1338.2) is kept as range once the app observes 1342.3. */
    @Test fun T07_aFlatSeedIsKeptAsRange() {
        for (subject in fx) for ((flat, expected) in listOf(1346.4 to (1342.3 to 1346.4), 1338.2 to (1338.2 to 1342.3))) {
            var s = applyGraphServerTab(
                seeded(subject), scope,
                seededTab(subject, GraphV2InProgress(b, flat, flat, flat, kst("20:02:00")), fetchedAt = kst("20:02:00")),
                kst("20:02:00")
            )
            s = observed(s, subject, 1342.3, kst("20:04:00"))
            val bucket = unreplaced(s, b)
            assertEquals("${subject.label} $flat", expected, bucket.range.low to bucket.range.high)
        }
    }

    /** T10 and T10-L: once the server provides B closed `[1341.7, 1341.9]`, B is that point whatever the app saw. */
    @Test fun T10_aClosedBucketReplacesTheAppRange() {
        val closed = FreeGraphPoint(b, 1341.8, 1341.9, 1341.7)
        for (subject in fx) for (app in listOf(1342.1, 1341.5)) {
            var s = observed(seeded(subject), subject, app, kst("20:01:00"))
            s = applyGraphServerTab(s, scope, seededTab(subject, points = listOf(closed), fetchedAt = kst("20:10:30")), kst("20:10:30"))
            assertEquals("${subject.label} $app", GraphComposedBucket.Closed(closed), composeGraphBucket(s, b))
        }
    }

    /**
     * T26: a seed carrying 1346.4 into B, then 20:04's 1342.3, is `[1342.3, 1346.4]` in progress. A response that leaves B out
     * and one without the series change nothing; only a response providing B closed `[1342.3, 1342.3]` replaces it. (A request
     * that fails or is never answered applies nothing; its kept demand is T11 below.)
     */
    @Test fun T26_aCarriedSeedIsReplacedOnlyByTheProvidedClosedBucket() {
        val next = FreeGraphPoint(kst("20:10:00"), 1342.0, 1342.2, 1341.8)
        val closedB = FreeGraphPoint(b, 1342.3, 1342.3, 1342.3)
        for (subject in fx) {
            var s = applyGraphServerTab(
                seeded(subject), scope,
                seededTab(subject, GraphV2InProgress(b, 1346.4, 1346.4, 1346.4, kst("20:02:00")), fetchedAt = kst("20:02:00")),
                kst("20:02:00")
            )
            s = observed(s, subject, 1342.3, kst("20:04:00"))
            assertEquals(subject.label, 1342.3 to 1346.4, unreplaced(s, b).range.let { it.low to it.high })
            s = applyGraphServerTab(s, scope, seededTab(subject, points = listOf(next), fetchedAt = kst("20:22:00")), kst("20:22:00"))
            assertEquals("${subject.label} B left out", 1342.3 to 1346.4, unreplaced(s, b).range.let { it.low to it.high })
            s = applyGraphServerTab(s, scope, seededTab(subject, fetchedAt = kst("20:23:00"), present = false), kst("20:23:00"))
            assertEquals("${subject.label} no series", 1342.3 to 1346.4, unreplaced(s, b).range.let { it.low to it.high })
            s = applyGraphServerTab(s, scope, seededTab(subject, points = listOf(closedB), fetchedAt = kst("20:24:00")), kst("20:24:00"))
            assertEquals(subject.label, GraphComposedBucket.Closed(closedB), composeGraphBucket(s, b))
        }
    }

    /**
     * T08 and T08-L: with a recovery request waiting, B's verified 1342.2 (1341.4) is collected; once the response brings the
     * seed `[1341.7, 1341.9]`, B is `[1341.7, 1342.2]` (`[1341.4, 1341.9]`) and the waiting observation is kept.
     */
    @Test fun T08_anObservationWhileARequestWaitsSurvivesTheResponse() {
        for (subject in fx) for ((app, expected) in listOf(1342.2 to (1341.7 to 1342.2), 1341.4 to (1341.4 to 1341.9))) {
            val label = "${subject.label} $app"
            val created = observe(ready(), subject, 1341.8, kst("19:59:00"), at = kst("20:01:00"))
            val (captured, requests) = capture(created, subject)
            val waiting = observe(captured, subject, app, kst("20:01:30"), sequence = 2)
            assertEquals(label, app to app, range(series(waiting, subject), b))
            val applied = respond(
                waiting, requests.single(),
                seededTab(subject, GraphV2InProgress(b, 1341.9, 1341.7, 1341.8, kst("20:05:00")), fetchedAt = kst("20:05:00")),
                kst("20:05:00")
            )
            val data = series(applied, subject).data
            val bucket = composeGraphBucket(data, b) as GraphComposedBucket.Unreplaced
            assertEquals(label, expected, bucket.range.low to bucket.range.high)
            assertTrue(label, id(subject, app, kst("20:01:30")) in data.app.observations)
        }
    }

    // --- recovery (T11, T14, T15), every FX series and dollar-index supplier -----------------------------------------------

    /**
     * T11 (capture part) and T15: a demand stays for a captured request without an applied response, and through a 200 response
     * without the series, one without B, one whose seed is the previous bucket's - not moved into B - and one bringing B's
     * in-progress seed after 20:10, neither moved into the new current bucket nor taken as B closed. Only a response providing
     * B closed ends B's demand.
     */
    @Test fun T11_T15_aDemandEndsOnlyWithItsActualAnswer() {
        val closedA = FreeGraphPoint(a, 1341.0, 1341.2, 1340.8)
        val closedB = FreeGraphPoint(b, 1341.8, 1341.9, 1341.7)
        for (subject in all) {
            val label = subject.label
            val created = observe(ready(), subject, 1342.0, kst("20:01:00"), at = kst("20:01:30"))
            val (captured, requests) = capture(created, subject)
            val request = requests.single()
            assertTrue(label, b in pending(captured, subject))
            val noSeries = respond(captured, request, seededTab(subject, fetchedAt = kst("20:05:00"), present = false), kst("20:05:00"))
            assertTrue("$label without the series", b in pending(noSeries, subject))
            val withoutB = respond(captured, request, seededTab(subject, points = listOf(closedA), fetchedAt = kst("20:05:00")), kst("20:05:00"))
            assertTrue("$label without B", b in pending(withoutB, subject))
            val oldSeed = respond(
                captured, request,
                seededTab(subject, GraphV2InProgress(a, 1350.0, 1350.0, 1350.0, kst("19:59:00")), fetchedAt = kst("20:05:00")),
                kst("20:05:00")
            )
            assertTrue("$label previous-bucket seed", b in pending(oldSeed, subject))
            assertNull("$label the old seed is not B's", series(oldSeed, subject).data.serverBuckets[b])
            val crossed = respond(
                captured, request,
                seededTab(subject, GraphV2InProgress(b, 1341.9, 1341.7, 1341.8, kst("20:09:50")), fetchedAt = kst("20:10:30")),
                kst("20:10:30")
            )
            val crossedData = series(crossed, subject).data
            assertTrue("$label B still owed after the boundary", b in pending(crossed, subject))
            assertNull("$label B's seed is not B closed", crossedData.serverBuckets[b])
            assertNull("$label nor the new current bucket's", crossedData.serverBuckets[kst("20:10:00")])
            val answered = respond(captured, request, seededTab(subject, points = listOf(closedB), fetchedAt = kst("20:10:30")), kst("20:10:30"))
            assertFalse(label, b in pending(answered, subject))
        }
    }

    /**
     * T14: a 19:58-20:02 gap marks both 19:50 and 20:00; a partial answer providing only 19:50 ends 19:50 alone; and after a
     * further gap during the request, the earlier request's answer does not end the new gap's demand on 19:50.
     */
    @Test fun T14_eachGapBucketIsTrackedOnItsOwn() {
        val closedA = FreeGraphPoint(a, 1341.0, 1341.2, 1340.8)
        for (subject in all) {
            val label = subject.label
            var s = observe(ready(), subject, 1342.0, kst("19:57:00"), at = kst("19:57:30"))
            s = R.continuity(s, resumed(subject.topic), current, snap(1), fence, kst("20:02:00"))
            assertTrue(label, RECEIVE_GAP in reasons(s, subject, a) && RECEIVE_GAP in reasons(s, subject, b))
            val (captured, requests) = capture(s, subject)
            val partial = respond(captured, requests.single(), seededTab(subject, points = listOf(closedA), fetchedAt = kst("20:05:00")), kst("20:05:00"))
            assertFalse("$label 19:50 answered", a in pending(partial, subject))
            assertTrue("$label 20:00 still owed", b in pending(partial, subject))
            val again = R.continuity(captured, resumed(subject.topic), current, snap(1), fence, kst("20:03:00"))
            val stale = respond(again, requests.single(), seededTab(subject, points = listOf(closedA), fetchedAt = kst("20:05:00")), kst("20:05:00"))
            assertTrue("$label the new gap's 19:50 is not ended by the earlier request", a in pending(stale, subject))
            assertTrue(label, b in pending(stale, subject))
        }
    }

    // --- ends of access (T12) and interruptions (T23) -------------------------------------------------------------------------

    /**
     * T12 (recorder part): a user end, a new epoch of the same user, another user and a purge of the retired scope each leave no
     * series, held input, lost topic or waiting series - right after, after an old frame and after the answer to a request
     * captured before. Ending retries and the per-screen access check are series-agnostic (GraphV2RequestCoordinator*Test).
     */
    @Test fun T12_nothingComesBackAfterAnEndANewScopeOrAPurge() {
        val epochFence = TopicSessionFence(AuthIdentityFence("u1", 1L), "e2", grant)
        val otherUser = TopicSessionFence(AuthIdentityFence("u2", 1L), "e9", grant)
        fun assertEmpty(label: String, s: GraphRecorderState) {
            assertTrue("$label series", s.series.isEmpty())
            assertTrue("$label inputs", s.pending.inputs.isEmpty())
            assertTrue("$label lost topics", s.pending.lostTopics.isEmpty())
            assertTrue("$label waiting", s.untransferredSeries.isEmpty())
        }
        for (subject in all) {
            var created = observe(ready(), subject, 1342.0, kst("20:01:00"), at = kst("20:01:30"))
            created = R.loseTopics(created, scope, subject.lost.associateWith { lifetime.invalidations }, current, snap(1), fence, now)
            created = R.offerPending(created, batch(subject, 1342.1, kst("20:01:30"), sequence = 2), snap(1), fence, true)
            created = R.offerPending(created, batch(subject, 1342.2, kst("20:01:40"), sequence = 3), snap(1), fence, false)
            val (captured, requests) = capture(created, subject)
            assertEquals(subject.label, 1, requests.size)
            assertTrue("${subject.label} premise: series", captured.series.isNotEmpty())
            assertTrue("${subject.label} premise: held input", captured.pending.inputs.isNotEmpty())
            assertEquals("${subject.label} premise: lost topic", setOf(subject.topic), captured.pending.lostTopics)
            assertEquals("${subject.label} premise: waiting series", subject.waiting, captured.untransferredSeries)
            val oldFrame = batch(subject, 1343.0, kst("20:02:00"), sequence = 2)
            val tab = seededTab(subject, points = listOf(FreeGraphPoint(b, 1341.8, 1341.9, 1341.7)), fetchedAt = kst("20:10:30"))
            val afterEnd = snap(2, userEnd = 1, floor = 4L)
            data class End(val label: String, val state: GraphRecorderState, val access: TopicAccessSnapshot, val live: TopicSessionFence?)
            val ends = listOf(
                End("user end", R.syncAccess(captured, afterEnd, fence), afterEnd, fence),
                End("new epoch", R.syncAccess(captured, snap(2), epochFence), snap(2), epochFence),
                End("other user", R.syncAccess(captured, snap(2), otherUser), snap(2), otherUser),
                End("purge", R.purge(R.syncAccess(captured, snap(2), null), { it == scope }), snap(2), null)
            )
            for (end in ends) {
                val label = "${subject.label} ${end.label}"
                assertEmpty("$label right after", end.state)
                val framed = R.observe(end.state, oldFrame, current, end.access, end.live, false, now)
                assertEmpty("$label old frame", framed)
                val answered = R.applyResponse(framed, requests.single(), tab, end.access, end.live, true, kst("20:10:30"))
                assertEmpty("$label old answer", answered)
            }
        }
    }

    /**
     * T23 (general part): a temporary interruption of every FX topic and `dxy:spot`, and a KRX-only cancel, keep every bank,
     * investing and dollar-index series' observations, tip, range and recovery state as they were. Ends of access are T12.
     */
    @Test fun T23_interruptionsAndAKrxCancelKeepTheFxAndDxySeries() {
        val t0 = kst("20:01:00")
        var s = ready()
        for ((i, ccy) in currencies.withIndex()) {
            s = R.observe(
                s, TopicGraphInput.Observations(
                    i + 1L, "fx:$ccy-krw", TopicGraphPath.WS, attribution, 1L,
                    sources.map { TopicGraphCandidate.Quote(it, "$ccy-krw", 1342.0, t0, null) }
                ), current, snap(1), fence, true, now
            )
        }
        s = R.observe(
            s, TopicGraphInput.Observations(
                4L, "dxy:spot", TopicGraphPath.WS, attribution, 1L, suppliers.map { TopicGraphCandidate.DollarIndex(1342.0, t0, it) }
            ), current, snap(1), fence, true, now
        )
        s = R.captureRequests(s, s.series.keys, snap(1), fence, true).first
        val expected = (currencies.flatMap(::ids) + "dxy").map(::key).toSet()
        assertEquals("premise: every series", expected, s.series.keys)
        assertTrue("premise: a recovery demand", s.series.values.all { it.pending.isNotEmpty() })
        val before = s.series.mapValues { (_, v) -> print(v) }
        val topics = currencies.map { "fx:$it-krw" }.toSet() + "dxy:spot"
        val interrupted = TopicGraphInput.Continuity(
            9L, TopicGraphEventKind.DELIVERY_INTERRUPTED, null, topics, setOf(TopicGraphPath.WS),
            TopicGraphAuthority(Any(), fence, 1L, lifetime), 1L, 1_000L
        )
        val paused = R.continuity(s, interrupted, current, snap(1), fence, now)
        val krxCancel = R.syncAccess(s, snap(2, capabilityEnd = 1, capabilityBlocks = setOf(TopicAccessBlock.NOT_GRANTED)), fence)
        for ((label, kept) in listOf("interrupted" to paused, "krx cancel" to krxCancel)) {
            assertEquals(label, expected, kept.series.keys)
            for ((k, print) in before) assertEquals("$label ${k.seriesId}", print, print(kept.series.getValue(k)))
        }
    }
}
