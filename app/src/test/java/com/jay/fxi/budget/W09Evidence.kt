package com.jay.fxi.budget

import java.security.MessageDigest
import java.util.Collections
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue

/**
 * W09's evidence lines (KRX beta slice 0, format r3): what a W09 row saw, written once at its end as `W09 <label> <kind> <json>`
 * and closed by an END line that carries the line counts and a hash. `tools/contracts/c02_w09_evidence.py` reads them back and
 * recomputes every excess, window and difference on its own; the rows keep their own assertions about state and causes. Test
 * source only. Times are the row's monotonic milliseconds; no host name, path or wall time is written.
 */
internal enum class W09Origin {
    INITIAL, HANDOVER_FE, DEDICATED, B2_REQUERY, REARM, K_LADDER, FLIP_TAB, FLIP_CATALOG, FOREGROUND_RETURN, GENERAL, OTHER, UNVERIFIED
}

internal enum class W09Kind {
    REFUSAL, QUERY, ANSWER, PERMIT, K_SUBSCRIBE, K_ACK, LADDER, ROTATION, SEAL_OPEN, SEAL_CLOSE, STEP, EXPOSURE, LEASE, FLIP,
    FAULT_ON, FAULT_OFF, SEGMENT, SETTLED
}

/** One reading of where a send came from. A send needs exactly one; none or several is [W09Origin.UNVERIFIED], never a guess. */
internal data class W09Claim(val origin: W09Origin, val ref: JsonObject)

internal data class W09Event(val at: Long, val kind: W09Kind, val ref: JsonObject)

/** An exchange as it ended, copied out of the live recorder. [excess] is the candidate value, a refused send's too. */
internal data class W09Send(
    val i: Int,
    val zone: String,
    val key: String,
    val start: Long,
    val end: Long?,
    val bodyEnd: Long?,
    val status: Int?,
    val origin: W09Origin,
    val ref: JsonObject,
    val excess: Long,
    val rejected: Boolean
) {
    /** The same exchange for [ColdStartBudget.judge], which reads only zone, start, ends and status. */
    fun exchange(): SendRecorder.Exchange = SendRecorder.Exchange(start, key, emptyMap(), zone).also {
        it.end = end
        it.status = status
        bodyEnd?.let(it::endBody)
    }
}

internal data class W09Excess(val milli: Long, val rejected: Boolean)

/** Who ran: one [run] per JVM, and the runner's key and candidate. A row run by hand says LOCAL, which CI's reader refuses. */
internal data class W09Identity(val run: String, val key: String, val candidate: String) {
    companion object {
        const val LOCAL = "LOCAL"
        val CURRENT: W09Identity by lazy {
            W09Identity(UUID.randomUUID().toString(), env("S64C_RUN_KEY"), env("S64C_CANDIDATE_SHA"))
        }

        private fun env(name: String) = System.getenv(name)?.takeIf { it.isNotBlank() } ?: LOCAL
    }
}

internal fun w09Ref(vararg fields: Pair<String, Any?>): JsonObject = JsonObject(fields.associate { (name, value) -> name to w09Json(value) })

private fun w09Json(value: Any?): JsonElement = when (value) {
    null -> JsonNull
    is JsonElement -> value
    is Boolean -> JsonPrimitive(value)
    is Number -> JsonPrimitive(value)
    is String -> JsonPrimitive(value)
    is Enum<*> -> JsonPrimitive(value.name)
    is List<*> -> JsonArray(value.map(::w09Json))
    else -> error("no JSON form for ${value.javaClass.name}")
}

private fun JsonObject.text(name: String) = getValue(name).jsonPrimitive.content
private fun JsonObject.long(name: String) = getValue(name).jsonPrimitive.long
private fun JsonObject.flag(name: String) = getValue(name).jsonPrimitive.boolean

internal object W09Windows {
    const val SPAN_MILLIS = 60_000L
    const val NO_RETRY = "r1-no-retry"

    /** The most of [times] any half-open 60 s window holds; those at one instant are in or out together. */
    fun max(times: List<Long>): Int {
        val sorted = times.sorted()
        var from = 0
        var most = 0
        sorted.forEachIndexed { at, time ->
            while (time - sorted[from] >= SPAN_MILLIS) from++
            most = maxOf(most, at - from + 1)
        }
        return most
    }

    /** The same over the windows that lie whole inside `[from, until)`; null when none fits. */
    fun maxInside(times: List<Long>, from: Long, until: Long): Int? {
        val last = until - SPAN_MILLIS
        if (last < from) return null
        return (times.filter { it in from..last } + last).maxOf { start -> times.count { it >= start && it < start + SPAN_MILLIS } }
    }

    fun metrics(sends: List<W09Send>, events: List<W09Event>): Map<String, Int> {
        fun started(vararg origins: W09Origin) = sends.filter { it.origin in origins }.map { it.start }
        fun queries(match: (JsonObject) -> Boolean) = events.filter { it.kind == W09Kind.QUERY && match(it.ref) }.map { it.at }
        val subscribes = events.filter { it.kind == W09Kind.K_SUBSCRIBE }
        val first = subscribes.indexOfFirst { it.ref.text("frame") == "FIRST" && it.ref.flag("first") }
        val dedicated = queries(::isDedicated)
        val counted = linkedMapOf(
            "handover_fe" to max(queries { it.text("class") == W09Origin.HANDOVER_FE.name }),
            "permit" to max(events.filter { it.kind == W09Kind.PERMIT && it.ref.flag("counted") }.map { it.at }),
            "consume_subscribe" to max(subscribes.filterIndexed { n, it -> n == first || consumes(it.ref) }.map { it.at }),
            "fe_plus_ladder" to max(started(W09Origin.HANDOVER_FE, W09Origin.K_LADDER)),
            "flip_tab" to max(started(W09Origin.FLIP_TAB)),
            "flip_catalog" to max(started(W09Origin.FLIP_CATALOG)),
            "loop_api" to max(sends.filter(::inLoop).map { it.start }),
            "dedicated" to max(dedicated),
            "b2_requery" to max(queries { it.text("class") == W09Origin.B2_REQUERY.name }),
            "handover_fe_http" to max(started(W09Origin.HANDOVER_FE))
        )
        val quiet = events.filter { it.kind == W09Kind.SEGMENT && it.ref.text("name") == NO_RETRY }
            .mapNotNull { maxInside(dedicated, it.ref.long("start"), it.ref.long("end")) }
        if (quiet.isNotEmpty()) counted["dedicated_no_retry"] = quiet.max()
        return counted
    }

    fun isDedicated(query: JsonObject) = query.text("origin") == "SCHEDULED" && query.flag("reapprovalOnly")

    /** A FIRST or PERMIT that spent its permit: a reconnect's FIRST carrying one already spent does not, and a renewal never counts. */
    fun consumes(subscribe: JsonObject) = subscribe.text("frame") in setOf("FIRST", "PERMIT") &&
        subscribe.long("before") < subscribe.long("permit") && subscribe.long("after") == subscribe.long("permit")

    private fun inLoop(send: W09Send) = when (send.origin) {
        W09Origin.HANDOVER_FE, W09Origin.DEDICATED, W09Origin.B2_REQUERY, W09Origin.K_LADDER, W09Origin.FLIP_TAB, W09Origin.FLIP_CATALOG -> true
        W09Origin.REARM -> send.ref.text("root") in setOf(W09Origin.HANDOVER_FE.name, W09Origin.DEDICATED.name)
        else -> false
    }
}

private fun <T> List<T>.frozen(): List<T> = Collections.unmodifiableList(ArrayList(this))
private fun JsonElement.frozen(): JsonElement = when (this) {
    is JsonObject -> JsonObject(Collections.unmodifiableMap(mapValues { it.value.frozen() }))
    is JsonArray -> JsonArray(map { it.frozen() }.frozen())
    else -> this
}

/** A row's finished evidence. Nothing here changes after [W09Evidence.close], not even through a list handed in. */
internal class W09Record(
    val label: String,
    val order: Int,
    val identity: W09Identity,
    sends: List<W09Send>,
    events: List<W09Event>,
    windows: Map<String, Int>,
    verdict: ColdStartBudget.Verdict,
    lines: List<String>,
    val sha256: String
) {
    val sends: List<W09Send> = sends.map { it.copy(ref = it.ref.frozen() as JsonObject) }.frozen()
    val events: List<W09Event> = events.map { it.copy(ref = it.ref.frozen() as JsonObject) }.frozen()
    val windows: Map<String, Int> = Collections.unmodifiableMap(LinkedHashMap(windows))
    val verdict: ColdStartBudget.Verdict = verdict.copy(refused = verdict.refused.frozen())
    val lines: List<String> = lines.frozen()

    fun print() = println(lines.joinToString("\n"))

    fun assertOriginsVerified() {
        val sends = sends.filter { it.origin == W09Origin.UNVERIFIED }.map { "send ${it.i} ${it.key}: ${it.ref}" }
        val queries = events.filter { it.kind == W09Kind.QUERY && it.ref.text("class") == W09Origin.UNVERIFIED.name }.map { "query ${it.ref}" }
        assertEquals("contract(W09):origin-unverified", emptyList<String>(), sends + queries)
    }
}

/** Collects one row's events and facts from any thread, then binds them to its exchanges. */
internal class W09Evidence(
    val label: String,
    private val input: String,
    private val identity: W09Identity = W09Identity.CURRENT,
    private val orders: AtomicInteger = ORDERS
) {
    private val events = mutableListOf<W09Event>()
    private val facts = mutableListOf<JsonObject>()
    private var closed = false

    @Synchronized
    fun event(kind: W09Kind, at: Long, ref: JsonObject = w09Ref()) {
        check(!closed) { "$label: $kind after the record closed" }
        events += W09Event(at, kind, ref)
    }

    @Synchronized
    fun fact(name: String, value: Any?) {
        check(!closed) { "$label: fact $name after the record closed" }
        facts += w09Ref("name" to name, "value" to value)
    }

    @Synchronized
    fun events(): List<W09Event> = events.toList()

    /** [all] is the recorder's own order; [received] is what the server collected by itself; [claims] is every reading of a send. */
    @Synchronized
    fun close(
        all: List<SendRecorder.Exchange>,
        received: List<String>,
        verdict: ColdStartBudget.Verdict,
        claims: (SendRecorder.Exchange) -> List<W09Claim>
    ): W09Record {
        check(!closed) { "$label closed twice" }
        closed = true
        val excess = perSend(all.map { it.zone to it.start })
        val sends = all.mapIndexed { i, sent ->
            val claim = only(claims(sent))
            W09Send(i, sent.zone, sent.key, sent.start, sent.end, sent.bodyEnd, sent.status, claim.origin, claim.ref, excess[i].milli, excess[i].rejected)
        }
        val events = events.toList()
        val windows = W09Windows.metrics(sends, events)
        val order = orders.incrementAndGet()
        val lines = W09Lines(label)
        lines.id(identity, order, input)
        sends.forEach {
            lines.add("SEND", w09Ref("i" to it.i, "zone" to it.zone, "key" to it.key, "start" to it.start, "end" to it.end, "bodyEnd" to it.bodyEnd,
                "status" to it.status, "origin" to it.origin, "ref" to it.ref, "excess" to it.excess, "rejected" to it.rejected))
        }
        events.forEach { lines.add("EVENT", w09Ref("at" to it.at, "kind" to it.kind, "ref" to it.ref)) }
        lines.add("RECEIVED", w09Ref(*received.groupingBy { it }.eachCount().toSortedMap().map { it.key to it.value }.toTypedArray()))
        windows.forEach { (metric, most) -> lines.add("WINDOW", w09Ref("metric" to metric, "max" to most)) }
        facts.forEach { lines.add("FACT", it) }
        val sha256 = lines.seal()
        return W09Record(label, order, identity, sends, events, windows, verdict, lines.all(), sha256)
    }

    companion object {
        internal val ORDERS = AtomicInteger()

        fun only(claims: List<W09Claim>): W09Claim = claims.singleOrNull() ?: W09Claim(W09Origin.UNVERIFIED,
            w09Ref("why" to if (claims.isEmpty()) "no origin" else "${claims.size} origins: " + claims.joinToString { "${it.origin}${it.ref}" }))

        /** Each send's own excess in its zone, in the given order. */
        fun perSend(sends: List<Pair<String, Long>>): List<W09Excess> {
            val out = arrayOfNulls<W09Excess>(sends.size)
            sends.withIndex().groupBy { it.value.first }.forEach { (zone, members) ->
                val rule = when (zone) {
                    "api" -> NginxLimitModel.API
                    "ws" -> NginxLimitModel.WS_HANDSHAKE
                    else -> error("unknown zone $zone")
                }
                NginxLimitModel.limitReq(rule, members.map { it.value.second }) { at, candidate, rejected ->
                    out[members[at].index] = W09Excess(candidate, rejected)
                }
            }
            return out.map(::checkNotNull)
        }
    }
}

private class W09Lines(private val label: String) {
    private val lines = mutableListOf<String>()
    private val counts = linkedMapOf<String, Int>()

    fun id(identity: W09Identity, order: Int, input: String) = add("ID", w09Ref("v" to 1, "run" to identity.run, "key" to identity.key,
        "candidate" to identity.candidate, "order" to order, "input" to input))

    fun add(kind: String, body: JsonObject) {
        lines += "W09 $label $kind $body"
        counts[kind] = (counts[kind] ?: 0) + 1
    }

    /** END hashes every line before it, each with its newline, as UTF-8. */
    fun seal(): String {
        val sha256 = MessageDigest.getInstance("SHA-256").digest(lines.joinToString("") { it + "\n" }.toByteArray())
            .joinToString("") { "%02x".format(it) }
        lines += "W09 $label END " + w09Ref("counts" to JsonObject(counts.mapValues { JsonPrimitive(it.value) }), "sha256" to sha256)
        return sha256
    }

    fun all(): List<String> = lines.toList()
}

/**
 * Hands the finished F·L1·L2·B2 records to BASE inside one JVM. What was published and consumed is never forgotten, so a second
 * publication, a second consumption and a publication after the consumption all fail.
 */
internal class W09Ledger {
    private val published = linkedMapOf<String, W09Record>()
    private val consumed = mutableSetOf<String>()

    /** A producing row's last statement: everything it had to prove is already proved and printed. */
    @Synchronized
    fun publish(record: W09Record) {
        if (published.containsKey(record.label)) throw AssertionError("contract(W09-BASE):source ${record.label} published twice")
        published[record.label] = record
    }

    @Synchronized
    fun consume(label: String, identity: W09Identity, before: Int): W09Record {
        val record = published[label] ?: throw AssertionError("contract(W09-BASE):source $label was not published")
        if (!consumed.add(label)) throw AssertionError("contract(W09-BASE):source $label consumed twice")
        assertEquals("contract(W09-BASE):source $label is another run's", identity, record.identity)
        assertTrue("contract(W09-BASE):source $label closed as ${record.order}, not before $before", record.order < before)
        return record
    }

    companion object {
        val SHARED = W09Ledger()
    }
}

/** W09-BASE: the recorded timelines of the four rows, with only the dedicated queries' exchanges taken out. No app, no send. */
internal object W09Base {
    const val LABEL = "C02M-W09-BASE"
    val SOURCES = listOf("C02M-W09-F", "C02M-W09-L1", "C02M-W09-L2", "C02M-W09-B2")

    /** [k] is the send's place in its zone's baseline model input; [i] is its number in the original timeline. */
    data class Diff(val row: String, val k: Int, val i: Int, val zone: String, val start: Long, val actual: Long, val base: Long)

    /** BASE sends nothing, so its timeline line names the four timelines it read, by their END hashes. */
    class Record(val verdict: ColdStartBudget.Verdict, lines: List<String>, sources: List<String>) {
        val lines: List<String> = lines + "CUT-C02 $LABEL timeline: ${sources.joinToString(" ")}" + "CUT-C02 $LABEL verdict: $verdict"

        fun print() = println(lines.joinToString("\n"))
    }

    fun common(sends: List<W09Send>): List<W09Send> = sends.filter { it.origin != W09Origin.DEDICATED }

    fun compare(row: String, source: List<W09Send>, base: List<W09Send>): List<Diff> {
        assertEquals("contract(W09-BASE):timeline-unchanged $row", common(source), common(base))
        assertEquals("contract(W09-BASE):removed-count $row", source.count { it.origin == W09Origin.DEDICATED }, source.size - base.size)
        val actual = W09Evidence.perSend(source.map { it.zone to it.start })
        val without = W09Evidence.perSend(base.map { it.zone to it.start })
        val places = mutableMapOf<String, Int>()
        val at = source.withIndex().associate { it.value.i to it.index }
        val diffs = base.mapIndexed { n, sent ->
            val k = places.merge(sent.zone, 1, Int::plus)!! - 1
            Diff(row, k, sent.i, sent.zone, sent.start, actual[at.getValue(sent.i)].milli, without[n].milli)
        }
        assertEquals("contract(W09-BASE):non-negative-diff $row", emptyList<Diff>(), diffs.filter { it.actual < it.base })
        if (row == "C02M-W09-B2") {
            assertTrue("contract(W09-BASE):b2-identical", source == base && diffs.all { it.actual == it.base })
        }
        return diffs
    }

    fun close(order: Int, identity: W09Identity, sources: List<W09Record>): Record {
        assertEquals("contract(W09-BASE):source", SOURCES, sources.map { it.label })
        val lines = W09Lines(LABEL)
        lines.id(identity, order, "BASE")
        val diffs = sources.map { source ->
            val verdict = ColdStartBudget.judge(source.sends.map { it.exchange() }, bodyInFlight = true)
            assertEquals("contract(W09-BASE):source-verdict ${source.label}", source.verdict, verdict)
            ColdStartBudget.assertWithin(verdict)
            val base = common(source.sends)
            lines.add("SOURCE", w09Ref("row" to source.label, "order" to source.order, "sha256" to source.sha256,
                "dedicatedQueries" to source.events.count { it.kind == W09Kind.QUERY && W09Windows.isDedicated(it.ref) },
                "removedSends" to source.sends.size - base.size, "commonSends" to base.size,
                "verdict" to w09Ref("api" to verdict.apiExcessMilli, "ws" to verdict.wsExcessMilli, "inFlight" to verdict.apiInFlight,
                    "refused" to verdict.refused, "429" to verdict.answered429)))
            compare(source.label, source.sends, base)
        }
        diffs.flatten().forEach {
            lines.add("DIFF", w09Ref("row" to it.row, "k" to it.k, "i" to it.i, "zone" to it.zone, "start" to it.start,
                "actual" to it.actual, "base" to it.base, "diff" to it.actual - it.base))
        }
        lines.seal()
        val verdicts = sources.map { it.verdict }
        return Record(ColdStartBudget.Verdict(
            verdicts.maxOf { it.apiExcessMilli }, verdicts.maxOf { it.wsExcessMilli }, verdicts.maxOf { it.apiInFlight },
            verdicts.map { it.refused }.maxBy { it.size }, verdicts.maxOf { it.answered429 },
            verdicts.maxOf { it.apiInFlightHeaders }, verdicts.maxOf { it.apiInFlightBodies ?: 0 }
        ), lines.all(), sources.map { it.sha256 })
    }
}
