package com.jay.fxi.budget

import java.io.File
import java.util.IdentityHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.experimental.categories.Category
import org.junit.runners.MethodSorters

/** KRX beta slice 0: W09's evidence format, its windows and its baseline, on made-up rows. No app and no server. */
class W09EvidenceTest {

    // ---- windows

    @Test
    fun W01_aWindowIsHalfOpen_59999InAnd60000Out() {
        assertEquals(2, W09Windows.max(listOf(0L, 59_999L)))
        assertEquals(1, W09Windows.max(listOf(0L, 60_000L)))
        assertEquals(2, W09Windows.max(listOf(0L, 60_000L, 119_999L)))
    }

    @Test
    fun W02_oneInstantIsOneGroup_andNoEventsHoldNothing() {
        assertEquals(3, W09Windows.max(listOf(0L, 60_000L, 60_000L, 60_000L)))
        assertEquals(4, W09Windows.max(listOf(1L, 60_000L, 60_000L, 60_000L)))
        assertEquals(0, W09Windows.max(emptyList()))
    }

    @Test
    fun W03_aSegmentCountsOnlyWindowsLyingWholeInsideIt() {
        assertNull(W09Windows.maxInside(listOf(0L), 0L, 59_999L))
        assertEquals(1, W09Windows.maxInside(listOf(0L, 60_000L), 0L, 60_000L))
        // The last window that fits starts at 10000, before any event there: it still counts what it holds.
        assertEquals(3, W09Windows.maxInside(listOf(5_000L, 20_000L, 30_000L, 69_999L, 70_000L), 6_000L, 70_000L))
    }

    @Test
    fun W04_onlyTheRowsFirstSubscribe_andAPermitSpentByFirstOrPermit_areCounted() {
        fun subscribe(at: Long, frame: String, first: Boolean, permit: Int, before: Int) = W09Event(at, W09Kind.K_SUBSCRIBE,
            w09Ref("frame" to frame, "first" to first, "permit" to permit, "before" to before, "after" to permit))
        fun counted(vararg events: W09Event) = W09Windows.metrics(emptyList(), events.toList()).getValue("consume_subscribe")
        val initial = subscribe(1, "FIRST", true, 1, 1)
        assertEquals(1, counted(initial))
        assertEquals(1, counted(initial, subscribe(2, "FIRST", true, 1, 1)))
        assertEquals(3, counted(initial, subscribe(2, "PERMIT", false, 2, 1), subscribe(3, "FIRST", true, 3, 2)))
        assertEquals(1, counted(subscribe(0, "RENEWAL", false, 2, 1), initial, subscribe(2, "RENEWAL", false, 2, 1)))
    }

    // ---- per-send excess

    @Test
    fun M01_theOptionalOutputChangesNoVerdict() {
        val starts = List(23) { 0L } + 334L + 5_000L
        val seen = mutableListOf<Triple<Int, Long, Boolean>>()
        val with = NginxLimitModel.limitReq(NginxLimitModel.API, starts) { at, candidate, rejected -> seen += Triple(at, candidate, rejected) }
        assertEquals(NginxLimitModel.limitReq(NginxLimitModel.API, starts), with)
        assertEquals(starts.indices.toList(), seen.map { it.first })
        assertEquals(with.rejected, seen.filter { it.third }.map { it.first })
        assertEquals(with.maxExcessMilli, seen.filterNot { it.third }.maxOf { it.second })
    }

    @Test
    fun M02_aRefusedSendCarriesItsCandidate_andLeavesTheNextOneAlone() {
        val each = W09Evidence.perSend(List(23) { "api" to 0L } + ("api" to 334L))
        assertEquals(listOf(W09Excess(20_000, false), W09Excess(21_000, true), W09Excess(21_000, true), W09Excess(19_998, false)), each.takeLast(4))
    }

    @Test
    fun M03_theZonesAreCountedApart() {
        assertEquals(listOf(0L, 0L, 1_000L, 1_000L),
            W09Evidence.perSend(listOf("api" to 0L, "ws" to 0L, "api" to 0L, "ws" to 0L)).map { it.milli })
    }

    // ---- origins

    @Test
    fun O01_noOriginOrTwoIsUnverified_neverAGuess() {
        val one = W09Claim(W09Origin.GENERAL, w09Ref("topic" to "fx"))
        assertEquals(one, W09Evidence.only(listOf(one)))
        assertEquals(W09Origin.UNVERIFIED, W09Evidence.only(emptyList()).origin)
        assertEquals(W09Origin.UNVERIFIED, W09Evidence.only(listOf(one, one)).origin)
    }

    @Test
    fun O02_anUnverifiedSendOrQueryFailsItsRow() {
        val sample = W09Sample("C02M-W09-N1", "N1").apply { send(0, "/api/entitlements", W09Origin.OTHER, "why" to "x") }
        sample.close().assertOriginsVerified()
        val unbound = W09Sample("C02M-W09-N1", "N1").apply { send(0, "/api/entitlements", null) }.close()
        assertFails("contract(W09):origin-unverified") { unbound.assertOriginsVerified() }
        val query = W09Sample("C02M-W09-N1", "N1").apply { query(1, 0, W09Origin.UNVERIFIED) }.close()
        assertFails("contract(W09):origin-unverified") { query.assertOriginsVerified() }
    }

    @Test
    fun O03_aClosedRecordTakesNothingMore() {
        val sample = W09Sample("C02M-W09-N1", "N1").also { it.close() }
        assertThrows(IllegalStateException::class.java) { sample.evidence.event(W09Kind.SETTLED, 1) }
        assertThrows(IllegalStateException::class.java) { sample.close() }
    }

    // ---- ledger

    @Test
    fun L01_eachRecordIsPublishedOnceAndConsumedOnce_andNeverComesBack() {
        val ledger = W09Ledger()
        val record = W09Sample("C02M-W09-F", "F").close()
        assertFails("contract(W09-BASE):source") { ledger.consume(record.label, W09Sample.IDENTITY, 9) }
        ledger.publish(record)
        assertFails("published twice") { ledger.publish(record) }
        assertTrue(record === ledger.consume(record.label, W09Sample.IDENTITY, 9))
        assertFails("consumed twice") { ledger.consume(record.label, W09Sample.IDENTITY, 9) }
        assertFails("published twice") { ledger.publish(record) }
    }

    @Test
    fun L02_anotherRunsRecord_orOneClosedLater_isNoSource() {
        val record = W09Sample("C02M-W09-F", "F").close()
        listOf(W09Sample.IDENTITY.copy(run = "other"), W09Sample.IDENTITY.copy(key = "2-1"), W09Sample.IDENTITY.copy(candidate = "b".repeat(40)))
            .forEach { other -> assertFails("another run's") { W09Ledger().apply { publish(record) }.consume(record.label, other, 9) } }
        assertFails("not before 1") { W09Ledger().apply { publish(record) }.consume(record.label, W09Sample.IDENTITY, record.order) }
    }

    @Test
    fun L03_whatWasPublishedNoLongerChanges() {
        val source = W09Sample("C02M-W09-F", "F").apply { prepare() }.close()
        val sends = source.sends.toMutableList()
        val lines = source.lines.toMutableList()
        val record = W09Record(source.label, source.order, source.identity, sends, source.events, source.windows, source.verdict, lines, source.sha256)
        sends.clear()
        lines.clear()
        assertEquals(source.sends to source.lines, record.sends to record.lines)
        assertThrows(UnsupportedOperationException::class.java) { (record.sends as MutableList<W09Send>).clear() }
    }

    @Test
    fun L04_norThroughAMapOrListItsWriterStillHolds() {
        val source = W09Sample("C02M-W09-F", "F").apply { prepare() }.close()
        val list = mutableListOf<JsonElement>(JsonPrimitive(1))
        val inner = mutableMapOf<String, JsonElement>("list" to JsonArray(list))
        val outer = mutableMapOf<String, JsonElement>("reapprovalOnly" to JsonPrimitive(true), "inner" to JsonObject(inner))
        val record = W09Record(source.label, source.order, source.identity, source.sends.map { it.copy(ref = JsonObject(outer)) },
            source.events.map { it.copy(ref = JsonObject(outer)) }, source.windows, source.verdict, source.lines, source.sha256)
        val before = """{"reapprovalOnly":true,"inner":{"list":[1]}}"""
        list += JsonPrimitive(2)
        inner["more"] = JsonPrimitive(2)
        outer["reapprovalOnly"] = JsonPrimitive(false)
        assertEquals(setOf(before), (record.sends.map { it.ref } + record.events.map { it.ref }).map { it.toString() }.toSet())
    }

    // ---- baseline

    private fun mixed() = W09Sample("C02M-W09-F", "F").apply {
        send(0, "/ws", W09Origin.GENERAL, "generation" to 1, zone = "ws")
        send(0, "/api/a", W09Origin.OTHER, "why" to "x")
        send(0, "/api/b", W09Origin.OTHER, "why" to "x")
        send(10, "/api/entitlements", W09Origin.DEDICATED, "query" to 1, "attempt" to 1)
        send(20, "/api/entitlements", W09Origin.DEDICATED, "query" to 2, "attempt" to 2)
        send(30, "/api/c", W09Origin.OTHER, "why" to "x")
    }.close().sends

    @Test
    fun B01_onlyTheDedicatedSendsLeave_andEveryLaterSendIsCompared() {
        val source = mixed()
        val base = W09Base.common(source)
        assertEquals(listOf(0, 1, 2, 5), base.map { it.i })
        val diffs = W09Base.compare("C02M-W09-F", source, base)
        assertEquals(listOf(0, 0, 1, 2), diffs.map { it.k })
        // 0, 1000, then 1970 and 2940 for the dedicated; at 30 ms: 2940 − 30 + 1000 against 1000 − 90 + 1000.
        assertEquals(listOf(0L to 0L, 0L to 0L, 1_000L to 1_000L, 3_910L to 1_910L), diffs.map { it.actual to it.base })
    }

    @Test
    fun B02_aMovedSend_orTwoSwappedAtOneInstant_isNotTheSameTimeline() {
        val source = mixed()
        val base = W09Base.common(source)
        val moved = base.map { if (it.i == 5) it.copy(start = 29) else it }
        assertFails("contract(W09-BASE):timeline-unchanged") { W09Base.compare("C02M-W09-F", source, moved) }
        val swapped = listOf(base[0], base[2], base[1], base[3])
        assertFails("contract(W09-BASE):timeline-unchanged") { W09Base.compare("C02M-W09-F", source, swapped) }
    }

    @Test
    fun B03_aDedicatedRetryLeftBehind_isCounted() {
        val source = mixed()
        assertFails("contract(W09-BASE):removed-count") {
            W09Base.compare("C02M-W09-F", source, source.filterNot { it.origin == W09Origin.DEDICATED && it.i == 3 })
        }
    }

    @Test
    fun B04_b2WithADedicatedSend_isNotIdentical() {
        val source = mixed()
        assertFails("contract(W09-BASE):b2-identical") { W09Base.compare("C02M-W09-B2", source, W09Base.common(source)) }
    }

    @Test
    fun B05_aSourceWhoseWrittenVerdictIsNotItsOwn_isRefused() {
        val sources = W09Sample.sources()
        val f = sources.first()
        val forged = W09Record(f.label, f.order, f.identity, f.sends, f.events, f.windows, f.verdict.copy(apiExcessMilli = 1), f.lines, f.sha256)
        assertFails("contract(W09-BASE):source-verdict") { W09Base.close(9, W09Sample.IDENTITY, listOf(forged) + sources.drop(1)) }
        assertFails("contract(W09-BASE):source") { W09Base.close(9, W09Sample.IDENTITY, sources.drop(1)) }
    }

    /** JUnit's own order of the five names, by its own comparator; the rows themselves are checked once they exist. */
    @Suppress("unused", "FunctionName")
    private class Names {
        fun `C02M-W09-F rotation failures and dedicated reapproval retries stay within budget`() = Unit
        fun `C02M-W09-L1 a 610 second seal preserves the prior permit and resets quiet`() = Unit
        fun `C02M-W09-L2 a 1200 second seal preserves held permit obligations`() = Unit
        fun `C02M-W09-B2 a prewindow release carries the same demand and graph requests`() = Unit
        fun `C02M-W09-BASE the same recorded timelines without dedicated requests are compared`() = Unit
    }

    @Test
    fun B06_junitRunsBaseAfterItsFourSources() {
        val names = Names::class.java.declaredMethods.filter { it.name.startsWith("C02M-W09-") }
            .sortedWith(MethodSorters.DEFAULT.comparator).map { it.name.substringBefore(' ').removePrefix("C02M-W09-") }
        assertEquals(listOf("L2", "B2", "L1", "F", "BASE"), names)
    }

    // ---- the format itself, shared with tools/contracts/test_c02_w09_evidence.py

    @Test
    fun F01_theSampleIsWrittenByteForByte() {
        val written = W09Sample.document()
        val kept = javaClass.classLoader!!.getResourceAsStream("krx/w09/evidence_sample.r1.txt")?.use { it.readBytes().decodeToString() }
        if (written != kept) println("W09-SAMPLE-BEGIN\n${written}W09-SAMPLE-END")
        assertEquals(kept, written)
    }

    // ---- the beta's list

    @Test
    fun L01_theBetaListNamesEveryMeasuredRowButK1x() {
        val list = Json.parseToJsonElement(File("../tools/contracts/c02_measurement_cases.beta_final.json").readText()).jsonObject
        val listed = list.getValue("cases").jsonArray.map { it.jsonPrimitive.content }
        val host = PremiumGraphCutoverAcceptanceTest::class.java
        val measured = host.methods.filter { method ->
            method.isAnnotationPresent(Test::class.java) && method.getAnnotation(Category::class.java)?.value.orEmpty()
                .any { it == C02Measurement::class || it == C02K1Followup::class }
        }.map { it.name }.filterNot {
            it == "C02M-K1x the production build subscribes no KRX topic and draws no KRX refusal"
        }
        assertEquals(host.name, list.getValue("class").jsonPrimitive.content)
        assertEquals(measured.sorted(), listed.sorted())
        assertEquals(39, listed.size)
        // In the original measurement's category too, the row would run where KRX is off.
        for (name in listed.filter { it.startsWith("C02M-W09-") || it.startsWith("C02M-D5 ") }) {
            assertEquals(
                name,
                listOf(C02K1Followup::class),
                host.getMethod(name).getAnnotation(Category::class.java)?.value.orEmpty().toList(),
            )
        }
    }

    private fun assertFails(message: String, block: () -> Unit) {
        val failure = assertThrows(AssertionError::class.java) { block() }
        assertTrue("${failure.message}", failure.message.orEmpty().contains(message))
    }
}

/** Made-up W09 rows, small but complete by the reader's rules. The causes are written down here, not observed. */
internal class W09Sample(label: String, input: String, orders: AtomicInteger = AtomicInteger()) {
    val evidence = W09Evidence(label, input, IDENTITY, orders)
    private val all = mutableListOf<SendRecorder.Exchange>()
    private val claims = IdentityHashMap<SendRecorder.Exchange, W09Claim>()
    private var order = 0
    private var permit = 0

    fun send(at: Long, path: String, origin: W09Origin?, vararg ref: Pair<String, Any?>, zone: String = "api") {
        val sent = SendRecorder.Exchange(at, path, emptyMap(), zone)
        sent.end = at + 20
        sent.status = if (zone == "ws") 101 else 200
        sent.endBody(if (zone == "ws") at + 20 else at + 30)
        all += sent
        if (origin != null) claims[sent] = W09Claim(origin, w09Ref(*ref))
    }

    fun event(kind: W09Kind, at: Long, vararg ref: Pair<String, Any?>) = evidence.event(kind, at, w09Ref(*ref))

    fun query(number: Int, at: Long, kind: W09Origin, source: Any? = null, raised: Long? = null, attempt: Int = 1) {
        val dedicated = kind == W09Origin.DEDICATED
        event(W09Kind.QUERY, at, "order" to number, "binding" to 1, "raisedAt" to raised, "intent" to "FORCE_PREMIUM",
            "origin" to if (dedicated || attempt > 1) "SCHEDULED" else "CALLER", "reapprovalOnly" to dedicated,
            "reservation" to source.takeIf { kind == W09Origin.HANDOVER_FE }, "attempt" to attempt, "floor" to null, "class" to kind, "source" to source)
    }

    private fun answer(number: Int, at: Long, effect: String, settled: Boolean) = event(W09Kind.ANSWER, at, "query" to number,
        "result" to "PREMIUM", "startFence" to 1, "judgeFence" to (if (effect == "DISCARDED") 2 else 1), "effect" to effect, "settled" to settled)

    private fun subscribe(at: Long, frame: String, before: Int) {
        event(W09Kind.K_SUBSCRIBE, at, "request" to "r$permit", "frame" to frame, "generation" to 1, "first" to (frame == "FIRST"),
            "permit" to permit, "before" to before, "after" to permit, "received" to true)
        event(W09Kind.K_ACK, at + 5, "request" to "r$permit", "accepted" to false, "handled" to true)
    }

    fun prepare() {
        send(0, "/api/entitlements", W09Origin.INITIAL, "first" to "FP", "id" to 1)
        query(++order, 0, W09Origin.INITIAL)
        answer(order, 40, "APPLIED", false)
        send(100, "/ws", W09Origin.GENERAL, "generation" to 1, zone = "ws")
        send(120, "/api/v2/topics/snapshot?topic=fx", W09Origin.GENERAL, "topic" to "fx")
        send(130, "/api/v2/topics/snapshot?topic=krx", W09Origin.INITIAL, "first" to "G1I", "id" to "i1")
        permit = 1
        event(W09Kind.PERMIT, 50, "permit" to 1, "key" to 1, "counted" to false, "reads" to 1)
        event(W09Kind.LADDER, 125, "ladder" to "i1", "permit" to 1, "endedAt" to 180, "end" to "SETTLED")
        subscribe(200, "FIRST", 0)
    }

    /**
     * One refusal at [at]: the handover, its answer, the next permit, its subscribe and ladder; with [seal], a release and a dedicated query.
     * [carried] says that the permit comes with the handover's answer, behind the seal.
     */
    fun round(at: Long, seal: Int = 0, graph: Boolean = false, applyFails: Boolean = false, carried: Boolean = false) {
        val reservation = order
        event(W09Kind.REFUSAL, at, "order" to reservation, "valid" to true, "cause" to "WS", "reason" to "krx_entitlement_required",
            "grant" to 1, "permit" to permit, "send" to "r$permit")
        if (seal == 0) event(W09Kind.ROTATION, at + 1, "rotation" to "t$at", "ok" to true, "type" to "CAPABILITY")
        else {
            event(W09Kind.FAULT_ON, at - 10, "fault" to "rotation", "hits" to 0)
            repeat(seal) { event(W09Kind.ROTATION, at + 1 + it * 300, "rotation" to "t$at-$it", "ok" to false, "type" to "CAPABILITY") }
            event(W09Kind.SEAL_OPEN, at + 2, "seal" to "s$at", "rotation" to "t$at-0")
        }
        query(++order, at + 3, W09Origin.HANDOVER_FE, reservation, at)
        send(at + 4, "/api/entitlements", W09Origin.HANDOVER_FE, "query" to order, "reservation" to reservation)
        answer(order, at + 40, if (seal == 0) "APPLIED" else "HIDDEN", true)
        if (seal != 0) {
            event(W09Kind.FAULT_OFF, at + 1_500, "fault" to "rotation", "hits" to seal)
            event(W09Kind.ROTATION, at + 2_000, "rotation" to "t$at-ok", "ok" to true, "type" to "CAPABILITY")
            event(W09Kind.SEAL_CLOSE, at + 2_000, "seal" to "s$at", "rotation" to "t$at-ok")
            dedicated(at + 5_003, applyFails)
        }
        if (graph) flip(at + 3_000)
        val before = permit++
        event(W09Kind.PERMIT, at + if (carried) 41 else 5_100, "permit" to permit, "key" to 1, "counted" to true, "reads" to 1)
        subscribe(at + 5_200, "PERMIT", before)
        event(W09Kind.LADDER, at + 5_210, "ladder" to "b$permit", "permit" to permit, "endedAt" to at + 5_260, "end" to "SETTLED")
        send(at + 5_220, "/api/v2/topics/snapshot?topic=krx", W09Origin.K_LADDER, "permit" to permit, "ladder" to "b$permit",
            "issue" to "i$permit", "attempt" to 1)
    }

    private fun dedicated(at: Long, applyFails: Boolean) {
        query(++order, at, W09Origin.DEDICATED, null, at - 3_000)
        send(at + 1, "/api/entitlements", W09Origin.DEDICATED, "query" to order, "attempt" to 1)
        answer(order, at + 40, if (applyFails) "FAILED" else "APPLIED", !applyFails)
        if (!applyFails) return
        query(++order, at + 5_040, W09Origin.DEDICATED, null, at - 3_000, attempt = 2)
        send(at + 5_041, "/api/entitlements", W09Origin.DEDICATED, "query" to order, "attempt" to 2)
        answer(order, at + 5_080, "APPLIED", true)
    }

    fun flip(at: Long) {
        event(W09Kind.FLIP, at, "call" to "f$at", "generation" to 1, "registration" to "g$at", "joined" to false, "catalog" to "c$at",
            "held" to false, "catalogAt" to null, "ttl" to null, "inFlight" to null, "cold" to false, "recovery" to false, "floor" to null,
            "adopted" to false)
        send(at + 5, "/api/v2/graph/tab?period=1w&tab=tether", W09Origin.FLIP_TAB, "call" to "f$at", "registration" to "g$at")
        send(at + 6, "/api/v2/graph/catalog", W09Origin.FLIP_CATALOG, "call" to "f$at", "registration" to "c$at")
    }

    /** B2: the handover's answer comes back after the release's rotation, is dropped, and the same demand asks again. */
    fun releaseWithinAQuery(at: Long) {
        event(W09Kind.REFUSAL, at, "order" to 1, "valid" to true, "cause" to "WS", "reason" to "krx_entitlement_required", "grant" to 1,
            "permit" to 1, "send" to "r1")
        repeat(4) { event(W09Kind.ROTATION, at + 1 + it * 1_000, "rotation" to "t$it", "ok" to false, "type" to "CAPABILITY") }
        event(W09Kind.SEAL_OPEN, at + 2, "seal" to "s", "rotation" to "t0")
        query(++order, at + 3, W09Origin.HANDOVER_FE, 1, at)
        send(at + 4, "/api/entitlements", W09Origin.HANDOVER_FE, "query" to order, "reservation" to 1)
        event(W09Kind.ROTATION, at + 7_000, "rotation" to "ok", "ok" to true, "type" to "CAPABILITY")
        event(W09Kind.SEAL_CLOSE, at + 7_000, "seal" to "s", "rotation" to "ok")
        event(W09Kind.SEGMENT, at + 7_100, "name" to "b2-window", "start" to at + 7_100, "end" to at + 67_100)
        answer(order, at + 7_200, "DISCARDED", false)
        flip(at + 10_000)
        val first = order
        query(++order, at + 12_200, W09Origin.B2_REQUERY, first, at, attempt = 2)
        send(at + 12_201, "/api/entitlements", W09Origin.B2_REQUERY, "query" to order, "discarded" to first)
        answer(order, at + 12_240, "APPLIED", true)
    }

    fun close(at: Long = 0): W09Record {
        if (at > 0) {
            evidence.event(W09Kind.SETTLED, at)
            listOf("permits-issued-count", "krx-subscribes-count").forEach { evidence.fact(it, permit) }  // here every permit has its one frame
        }
        val sorted = all.sortedBy { it.start }
        return evidence.close(sorted, sorted.map { it.key }.reversed(), ColdStartBudget.judge(sorted, bodyInFlight = true)) { listOfNotNull(claims[it]) }
    }

    companion object {
        val IDENTITY = W09Identity("00000000-0000-4000-8000-000000000001", "1-1", "a".repeat(40))

        private fun row(name: String, orders: AtomicInteger, end: Long, body: W09Sample.() -> Unit) =
            W09Sample("C02M-W09-$name", name, orders).apply { prepare(); body() }.close(end)

        /** In JUnit's order, as a run closes them; returned in BASE's. */
        fun sources(orders: AtomicInteger = AtomicInteger()): List<W09Record> {
            val l2 = row("L2", orders, 90_000) {
                listOf(10_000L, 30_000L, 50_000L).forEach { round(it, seal = 2) }
                repeat(2) { event(W09Kind.LEASE, 20_000L + it, "request" to "l$it", "expiresAt" to 680_000) }
                evidence.fact("permits-used", (2..4).toList())
                event(W09Kind.SEGMENT, 0, "name" to W09Windows.NO_RETRY, "start" to 0, "end" to 90_000)
            }
            val b2 = row("B2", orders, 90_000) { releaseWithinAQuery(10_000) }
            val l1 = row("L1", orders, 80_000) {
                round(10_000, seal = 2, carried = true)
                event(W09Kind.LEASE, 20_000, "request" to "l0", "expiresAt" to 680_000)
                evidence.fact("permits-used", listOf(2))
                event(W09Kind.SEGMENT, 0, "name" to W09Windows.NO_RETRY, "start" to 0, "end" to 80_000)
            }
            val f = row("F", orders, 120_000) {
                listOf(10_000L, 30_000L, 50_000L, 70_000L, 90_000L).forEach { round(it, seal = 1, applyFails = it == 90_000L) }
                event(W09Kind.SEGMENT, 10_000, "name" to W09Windows.NO_RETRY, "start" to 10_000, "end" to 90_000)
                event(W09Kind.SEGMENT, 90_000, "name" to "retry", "start" to 90_000, "end" to 120_000)
            }
            return listOf(f, l1, l2, b2)
        }

        /** Every sample row's output as a testcase would print it, one after the other. */
        fun document(): String {
            val orders = AtomicInteger()
            val n1 = row("N1", orders, 90_000) {
                listOf(10_000L, 30_000L, 50_000L, 70_000L).forEach { round(it) }
                evidence.fact("graph", "inactive")
            }
            val n6 = row("N6", orders, 90_000) { listOf(10_000L, 30_000L, 50_000L).forEach { round(it, graph = true) } }
            val sources = sources(orders)
            val base = W09Base.close(orders.incrementAndGet(), IDENTITY, sources)
            return (listOf(n1, n6) + sources).joinToString("") { it.lines.joinToString("\n", postfix = "\n") + "CUT-C02 ${it.label} verdict: ${it.verdict}\n" } +
                base.lines.joinToString("\n", postfix = "\n")
        }
    }
}
