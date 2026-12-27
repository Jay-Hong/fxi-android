package com.jay.fxi.budget

import com.jay.fxi.budget.S64cMiEvidence.*
import com.jay.fxi.data.entitlements.EntitlementsIdentity
import com.jay.fxi.data.entitlements.KrxContestKey
import com.jay.fxi.data.entitlements.KrxSendMarker
import com.jay.fxi.data.entitlements.KrxSessionStamp
import com.jay.fxi.data.remote.TopicGrantToken
import java.security.MessageDigest
import java.util.Collections
import java.util.IdentityHashMap
import kotlin.coroutines.Continuation
import kotlinx.coroutines.Job

/** 송신 전 정상 접두의 판독 결과: 아직 SEND가 없고 시도도 없다. */
internal fun Verdict.notTried(): Boolean =
    status == Status.UNVERIFIED && code == "SEND/notTried" && attempts == 0 && send == Send.NOT_TRIED

/**
 * 한 실행의 사건 기록기. seq와 ns는 한 잠금 안에서 함께 정해진다. 객체 번호는 `===` 기준,
 * 값 번호는 종류별 값 동등성 기준이며 둘 다 실행 안에서만 뜻을 가진 1 이상의 수다.
 * 관측 실패(시계 예외 포함)는 예외로 제품 경로를 깨지 않고 [problems]에 남으며, 남아 있으면 판정은 UNVERIFIED다.
 * 기록한 사실과 Header는 컬렉션을 수정 불가 사본으로 고정해 보관하므로, 이미 반환한 접두는 나중에 바뀌지 않는다.
 * 주입 시계는 기록기 잠금 아래에서 호출된다. 블로킹하거나 외부 잠금을 얻거나 관측 콜백을 호출하지 않는다.
 */
internal class S64cMiRecorder(
    val site: Site,
    header: Header,
    val originNs: Long,
    private val nanoTime: () -> Long = System::nanoTime
) {
    /** 원 관측 시각을 고정한 사건 자리. 자료는 이 기록기가 발급한 바로 그 핸들로 한 번만 결속한다. */
    class Mark internal constructor(internal val index: Int, val kind: Kind)

    private class Slot(val event: Event, var data: Fact?, val marked: Boolean, var bound: Boolean) {
        var handle: Mark? = null
    }

    private val lock = Any()
    private val slots = ArrayList<Slot>()
    private val refs = IdentityHashMap<Any, Int>()
    private var nextRef = 1
    private val values = HashMap<String, HashMap<Any, Int>>()
    private val firsts = HashSet<Any>()
    private val issues = ArrayList<String>()
    private var lastNs = Long.MIN_VALUE
    private var samplingSendClock = false
    private var sealedAt: Int? = null
    @Volatile var header: Header = freezeHeader(header)
        private set

    fun nowNs(): Long = nanoTime() - originNs
    fun nowMillis(): Long = nowNs() / 1_000_000L

    fun ref(value: Any): Int = synchronized(lock) { refs.getOrPut(value) { nextRef++ } }
    fun uid(value: String): Int = number("uid", value)
    fun grant(value: TopicGrantToken): Int = number("grant", value.value)
    fun markerValue(value: KrxSendMarker): Int = number("marker", value)
    fun stamp(value: KrxSessionStamp): Int = number("stamp", value)
    fun binding(value: EntitlementsIdentity): Int = number("binding", value)
    fun contestKey(value: KrxContestKey): Int = number("contest", value)

    private fun number(space: String, value: Any): Int = synchronized(lock) {
        val table = values.getOrPut(space) { HashMap() }
        table.getOrPut(value) { table.size + 1 }
    }

    fun point(kind: Kind, data: Fact? = null, job: Job? = null, gateAtSend: Gate? = null): Event =
        synchronized(lock) {
            val slot = add(kind, data, job, gateAtSend, marked = false)
            slot.event.copy(data = slot.data)
        }

    /** [key]마다 처음 한 번만 기록한다. 이미 기록했으면 null. */
    fun pointOnce(key: Any, kind: Kind, data: Fact? = null, job: Job? = null): Event? = synchronized(lock) {
        if (!firsts.add(key)) null else {
            val slot = add(kind, data, job, null, marked = false)
            slot.event.copy(data = slot.data)
        }
    }

    fun mark(kind: Kind, job: Job? = null): Mark = synchronized(lock) {
        val slot = add(kind, null, job, null, marked = true)
        Mark(slot.event.seq - 1, kind).also { slot.handle = it }
    }

    fun bind(mark: Mark, data: Fact) = synchronized(lock) {
        val slot = slots.getOrNull(mark.index)
        when {
            slot == null || slot.handle !== mark -> issue("RECORD/mark")
            slot.bound -> issue("RECORD/rebind:${mark.kind}")
            sealedAt != null -> issue("RECORD/afterSeal:${mark.kind}")
            else -> { slot.data = freezeFact(data); slot.bound = true }
        }
    }

    private fun sampleNs(): Long {
        val ns = try {
            nowNs()
        } catch (failure: Throwable) {
            issue("RECORD/clockRead:${failure.javaClass.simpleName}")
            lastNs.coerceAtLeast(0L)
        }
        if (ns < 0L || ns < lastNs) issue("RECORD/clock")
        lastNs = maxOf(lastNs, ns)
        return ns
    }

    private fun add(kind: Kind, data: Fact?, job: Job?, gate: Gate?, marked: Boolean,
        ns: Long = sampleNs()): Slot {
        if (sealedAt != null) issue("RECORD/afterSeal:$kind")
        val thread = refs.getOrPut(Thread.currentThread()) { nextRef++ }
        var jobRef: Int? = null
        var jobClass: String? = null
        var uContJob: Int? = null
        if (job != null) {
            jobRef = refs.getOrPut(job) { nextRef++ }
            if (job.javaClass.name == TIMEOUT) {
                jobClass = TIMEOUT
                val owner = try {
                    (S64cAssembly.field(job, "uCont") as? Continuation<*>)?.context?.get(Job)
                } catch (failure: Throwable) {
                    null
                }
                if (owner == null) issue("RECORD/timeoutOwner")
                else uContJob = refs.getOrPut(owner) { nextRef++ }
            }
        }
        val event = Event(slots.size + 1, ns, kind, header.run, thread, jobRef, null, kind.phase,
            jobClass, uContJob, gate)
        val slot = Slot(event, freezeFact(data), marked, bound = !marked)
        if (sealedAt == null) slots += slot
        return slot
    }

    fun problem(code: String, cause: Throwable? = null) = synchronized(lock) {
        issue(if (cause == null) code else "$code:${cause.javaClass.simpleName}")
    }

    fun problems(): List<String> = synchronized(lock) { issues.toList() }

    private fun issue(code: String) { issues += code }

    /** 지금까지의 사건 사본. 아직 결속하지 않은 자리는 자료 없이 나온다. */
    fun prefix(): S64cMiEvidence = synchronized(lock) { snapshot() }

    /** 송신 전 기록 상태 문제: 첫 기록 문제, 아니면 첫 미결속 자리, 아니면 봉인. */
    private fun preflightProblem(): String? = issues.firstOrNull()
        ?: slots.firstOrNull { it.marked && !it.bound }?.let { "RECORD/unbound:${it.event.kind}" }
        ?: "RECORD/sealed".takeIf { sealedAt != null }

    /** 송신 전 판독. 접두와 기록 상태를 한 잠금에서 읽고, 기록 상태 문제가 있으면 UNVERIFIED다. */
    fun preflight(): Verdict {
        val (evidence, problem) = synchronized(lock) { snapshot() to preflightProblem() }
        return withProblem(evidence, problem)
    }

    /**
     * 실제 송신 허가와 SEND 기록을 한 잠금 구간에서 한다. 접두 판독이 송신 전 정상이고, 기록 상태 문제가 없으며,
     * (I2·I3) gate가 BODY_READ_ENTER의 살아 있는 gate와 같고, 샘플 시각이 호출자 기한과 기록된 ACK 기한 모두 전일 때만
     * [commit]으로 Wire 상태를 재확인한다. null이면 그 시각으로 SEND를 남기고, 그 밖의 값은 중단 이유다.
     */
    internal fun recordSend(ack: Ack, gate: Gate?, limitNs: Long, commit: () -> String?): String? =
        synchronized(lock) {
            if (samplingSendClock) {
                preflightProblem()?.let { return@synchronized "prefix:$it" }
                issue("RECORD/sendClockReentry")
                return@synchronized "prefix:RECORD/sendClockReentry"
            }
            val v = withProblem(snapshot(), preflightProblem())
            if (!v.notTried()) return@synchronized "prefix:${v.code}"
            val renewal = slots.singleOrNull { it.event.kind == Kind.PREPARE }?.data as? Renewal
                ?: return@synchronized "prefix:TRACE/PREPARE"
            if (site != Site.I1) {
                val link = slots.singleOrNull { it.event.kind == Kind.BODY_READ_ENTER }?.data as? Link
                    ?: return@synchronized "gate"
                if (gate != Gate(link.gate, alive = true, timedOut = false, released = false)) {
                    return@synchronized "gate"
                }
                if (slots.any { slot ->
                    when (slot.event.kind) {
                        Kind.TIMEOUT, Kind.RELEASE, Kind.BODY_END -> true
                        else -> false
                    }
                }) return@synchronized "gate"
            }
            val beforeClock = slots.size
            samplingSendClock = true
            val ns = try {
                sampleNs()
            } finally {
                samplingSendClock = false
            }
            preflightProblem()?.let { return@synchronized "prefix:$it" }
            if (slots.size != beforeClock) {
                issue("RECORD/sendClockReentry")
                return@synchronized "prefix:RECORD/sendClockReentry"
            }
            if (ns >= minOf(limitNs, renewal.ackByNs)) return@synchronized "deadline"
            commit()?.let { return@synchronized it }
            add(Kind.SEND, ack, null, gate, marked = false, ns = ns)
            null
        }

    fun seal(final: Header = header): S64cMiEvidence = synchronized(lock) {
        if (sealedAt == null) {
            slots.filter { it.marked && !it.bound }.forEach { issue("RECORD/unbound:${it.event.kind}") }
            if (final.run != header.run || final.general != header.general || final.k != header.k) {
                issue("RECORD/finalHeader")
            } else {
                header = freezeHeader(final)
            }
            sealedAt = slots.size
        }
        snapshot()
    }

    /** 최종 판정. 봉인한 사본과 기록 문제를 한 잠금에서 읽는다. */
    fun verdict(): Verdict {
        val (evidence, problem) = synchronized(lock) { seal() to issues.firstOrNull() }
        return withProblem(evidence, problem)
    }

    private fun withProblem(evidence: S64cMiEvidence, first: String?): Verdict {
        val v = evidence.read()
        if (first == null) return v
        return v.copy(status = Status.UNVERIFIED, duty = "RECORD", code = first, seq = null, current = null)
    }

    private fun snapshot() = S64cMiEvidence(
        site, header, frozenList(slots.map { it.event.copy(data = it.data) })
    )

    private fun <T> frozenList(values: List<T>): List<T> = Collections.unmodifiableList(ArrayList(values))

    private fun <T> frozenSet(values: Set<T>): Set<T> = Collections.unmodifiableSet(LinkedHashSet(values))

    private fun <K, V> frozenMap(values: Map<K, V>): Map<K, V> = Collections.unmodifiableMap(LinkedHashMap(values))

    private fun freezeHeader(value: Header) =
        value.copy(pins = frozenSet(value.pins), general = frozenSet(value.general))

    private fun freezeOrder(value: Order) = value.copy(topics = frozenSet(value.topics))
    private fun freezePending(value: Pending) = value.copy(order = freezeOrder(value.order))
    private fun freezeAck(value: Ack) = value.copy(
        pending = freezePending(value.pending), accepted = frozenSet(value.accepted),
        rejected = frozenMap(value.rejected), leases = frozenMap(value.leases)
    )
    private fun freezeLedger(value: Ledger) = value.copy(pending = frozenSet(value.pending))
    private fun freezeView(value: View) =
        value.copy(old = freezeLedger(value.old), fresh = value.fresh?.let(::freezeLedger))

    /** 컬렉션을 담는 사실 종류 전부(Order·First·Renewal·Pending·Ack·Frame·Admission·Cancel·Discard·Reads·View·Base·GeneralBase·Settlement·Audit). */
    private fun freezeFact(value: Fact?): Fact? = when (value) {
        is Order -> freezeOrder(value)
        is First -> value.copy(order = freezeOrder(value.order))
        is Renewal -> value.copy(order = freezeOrder(value.order))
        is Pending -> freezePending(value)
        is Ack -> freezeAck(value)
        is Frame -> value.copy(ack = freezeAck(value.ack))
        is Admission -> value.copy(stack = frozenList(value.stack))
        is Cancel -> value.copy(stack = frozenList(value.stack))
        is Discard -> value.copy(stack = frozenList(value.stack))
        is Reads -> value.copy(
            before = value.before.copy(slots = frozenList(value.before.slots)),
            after = value.after.copy(slots = frozenList(value.after.slots))
        )
        is View -> freezeView(value)
        is Base -> value.copy(view = freezeView(value.view), received = frozenMap(value.received))
        is GeneralBase -> value.copy(received = frozenMap(value.received))
        is Settlement -> value.copy(view = freezeView(value.view), inFlight = frozenSet(value.inFlight))
        is Audit -> value.copy(counts = frozenMap(value.counts), resources = frozenMap(value.resources))
        else -> value
    }

    companion object {
        const val TIMEOUT = "kotlinx.coroutines.TimeoutCoroutine"

        fun digest(text: String): String = MessageDigest.getInstance("SHA-256")
            .digest(text.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
    }
}
