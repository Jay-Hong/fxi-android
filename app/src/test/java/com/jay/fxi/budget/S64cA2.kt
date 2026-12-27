package com.jay.fxi.budget

import com.jay.fxi.data.entitlements.TopicAccessSnapshot
import com.jay.fxi.data.graph.*
import java.util.IdentityHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.datetime.Clock
import kotlinx.datetime.Instant
import kotlin.time.Duration.Companion.seconds

/** A2 전용. registration과 budget은 Main에서 즉시 복사하고 보존한 참조는 동일성 비교에만 쓴다. */
internal class S64cA2(val row: String, private val variant: String) {
    private val gates = List(2) { CountDownLatch(1) }
    private val arrivals = AtomicInteger()
    private val records = mutableListOf<String>()
    private val ids = IdentityHashMap<Any, Int>()
    private val faults = mutableListOf<Throwable>()
    private val cuts = mutableListOf<KrxGraphTopicCutoff>()
    private val issued = mutableListOf<Frame>()
    private val samples = mutableListOf<Frame>()
    private val completed = mutableListOf<Instant>()
    private var released = 0L
    private var forces = 0
    private lateinit var initial: Frame
    private lateinit var inventory: List<SendRecorder.Exchange>
    private var firstRelease: Instant? = null
    private var release1Ns = 0L
    @Volatile private var finished = false
    var rowEnd = 0L
    var tailRelease: () -> Unit = {}
    var pulls: () -> Int = { error("unarmed") }
    var reports: () -> List<Throwable> = { emptyList() }

    @Synchronized private fun id(value: Any?): Int =
        if (value == null) 0 else ids[value] ?: (ids.size + 1).also { ids[value] = it }
    @Synchronized private fun log(value: String) { records += "ns=${System.nanoTime()} $value" }
    @Synchronized private fun fault(t: Throwable) {
        faults += t
        log("fault=${t.javaClass.name}")
    }
    private fun field(o: Any, name: String) = S64cAssembly.field(o, name)
    private fun map(o: Any, name: String) = field(o, name) as Map<*, *>
    private fun requireA2(ok: Boolean, part: String) {
        if (!ok) throw AssertionError("observation(A2):$row/$part")
    }

    // 서버 스레드만 대기한다. 세 번째 요청은 실제 등록을 읽고 곧바로 원 fixture로 응답한다.
    fun arrive(inspect: (Int) -> Unit) {
        if (finished) return
        val n = arrivals.incrementAndGet()
        log("arrival=$n")
        try {
            inspect(n)
            if (n <= 2) requireA2(gates[n - 1].await(30, TimeUnit.SECONDS), "hold-timeout-$n")
        } catch (t: Throwable) {
            fault(t)
            releaseAll()
        }
        log("return=$n")
    }
    fun releaseAll() {
        gates.forEach { it.countDown() }
        tailRelease()
    }

    private data class Request(val obj: Int, val number: Long, val context: Int, val key: Int,
        val generation: Long, val departed: Boolean, val auto: Boolean, val attempt: Boolean,
        val round: Int, val capture: Int, val epoch: Int, val stamp: Int, val scope: Int, val seq: Long?)
    private data class Budget(val obj: Int, val key: Int, val scope: Int, val tab: String,
        val rounds: Int, val rung: Int, val deadline: Instant?, val stop: Int, val round: Int,
        val hold: Int, val permit: Int, val owner: Int, val tabId: Long?, val counted: Boolean, val sent: Boolean)
    private data class Frame(val at: Instant, val context: Int, val source: Int, val key: GraphKey,
        val activity: Long, val catalog: Int, val req: Request?, val budget: Budget?,
        val response: String?, val online: Instant?, val krx: Boolean, val recorder: Int,
        val counters: List<Long>, val purge: Int, val access: Long, val cutoff: Long,
        val pulls: Int, val transport: List<Int>, val tab: SendRecorder.Exchange?)
    private var original: GraphV2AccessCapture? = null
    private var accessStart: TopicAccessSnapshot? = null
    private var recovery: GraphV2AccessCapture? = null
    private var originalBudget: Any? = null
    lateinit var expectedValues: Map<String, Set<Double>>

    private fun request(r: Any): Request {
        val cap = field(r, "accessCapture") as GraphV2AccessCapture?
        val stamp = cap?.krxGraphStamp
        return Request(id(r), field(r, "requestId") as Long, id(field(r, "context")), id(field(r, "key")),
            field(r, "activityGeneration") as Long, field(r, "departed") as Boolean,
            field(r, "automaticRecovery") as Boolean, field(r, "recoveryAttempt") as Boolean,
            id(field(r, "recoveryRound")), id(cap), id(cap?.krxCapabilityEpoch), id(stamp), id(stamp?.scope), stamp?.issueSequence)
    }
    private fun budget(c: GraphV2RequestCoordinator): Budget? {
        val all = map(c, "recoveryBudgets")
        if (all.isEmpty()) return null
        val pair = all.entries.single()
        val k = checkNotNull(pair.key)
        val b = checkNotNull(pair.value)
        val r = field(b, "round")
        val scope = field(k, "scope")
        requireA2(scope != null && scope == c.state.value.dataScope && field(b, "key") == k, "budget-scope")
        return Budget(id(b), id(k), id(scope), field(k, "tab") as String, field(b, "rounds") as Int,
            field(b, "completionRung") as Int, field(b, "deadline") as Instant?, id(field(b, "stop")),
            id(r), id(field(b, "hold")), id(field(b, "permitWait")), id(r?.let { field(it, "budget") }),
            r?.let { field(it, "tabRequestId") as Long? }, r != null && field(r, "counted") == true,
            r != null && field(r, "tabSent") == true)
    }
    private fun live(a: GraphRuntimeAssembly, access: TopicAccessSnapshot, rev: Long) {
        val first = checkNotNull(accessStart)
        val cap = checkNotNull(original)
        val general = a.gate.admits(cap, GraphV2DiskComponent.GENERAL)
        val state = a.krxMemoryPurgeState
        val queued = (field(a, "pendingMemoryPurgePlans") as List<*>).size
        log("access=${access.revision} user=${access.userInvalidations} capability=${access.capabilityInvalidations} " +
            "lastEnd=${access.lastUserEnd?.sequence} permit=${access.krxPermitSeq} general=$general allowed=${access.facts.capabilityAllowed} " +
            "cut=$rev purge=${state?.cutoffRevision}/${state?.accessRevision}/${state?.outcome}/${state?.failure?.javaClass?.name} queued=$queued")
        requireA2(general && access.facts.userAllowed && access.facts.tokenStanding && access.facts.capabilityAllowed &&
            access.krxPermitSeq > 0 && access.facts.recordFence?.krxCapabilityEpoch == cap.krxCapabilityEpoch &&
            access.userInvalidations == first.userInvalidations && access.capabilityInvalidations == first.capabilityInvalidations &&
            access.lastUserEnd == first.lastUserEnd && a.fences.current() == cap.fence, "lifetime")
        requireA2(rev == cuts.size.toLong() && state?.failure == null && state?.outcome?.unresolved != true && queued == 0, "purge")
    }

    private fun frame(stage: String, a: GraphRuntimeAssembly, access: TopicAccessSnapshot,
        graph: List<SendRecorder.Exchange>): Frame {
        val c = a.coordinator
        val state = c.state.value
        val src = checkNotNull(state.source)
        val cap = checkNotNull(original)
        val key = field(c, "activeKey") as GraphKey
        val ctx = checkNotNull(field(c, "context"))
        val rev = a.gate.krxGraphRevisions.value
        live(a, access, rev)
        requireA2(src.fence == cap.fence && src.lifetime == cap.lifetime &&
            field(ctx, "fence") == cap.fence && field(ctx, "lifetime") == cap.lifetime &&
            key.tab == "usd" && key.period.code == "1d", "identity")
        val requests = map(c, "tabRequests")
        val r = requests[key]
        requireA2(requests.size == (if (r == null) 0 else 1), "tab-set")
        val slot = map(c, "protectedSlots")[key]
        val disk = slot?.let { field(it, "components") as GraphV2DiskComponents }
        val exposed = c.protectedEntry(key)
        val entry = state.entries[key]
        val k = exposed?.tab?.graph?.series.orEmpty().any { it.seriesId.startsWith("krx.") }
        val response = disk?.general?.responseId
        if (response != null) {
            requireA2(exposed != null && entry != null && exposed.online200At == entry.online200At &&
                exposed.tab.graph.series.any { !it.seriesId.startsWith("krx.") && it.points.isNotEmpty() } &&
                response.isNotEmpty() && key !in state.failures, "GENERAL")
            val actual = checkNotNull(exposed).tab.graph.series.associate { series ->
                series.seriesId to series.points.flatMap { listOfNotNull(it.rate, it.high, it.low) }.toSet()
            }
            val expected = if (entry?.online200At == null) expectedValues.filterKeys { !it.startsWith("krx.") } else expectedValues
            requireA2(actual == expected && expectedValues.keys.any { it.startsWith("krx.") } == (row != "C12"), "fixture")
            if (entry?.online200At == null) requireA2(!k && checkNotNull(disk).krx == null &&
                checkNotNull(exposed).tab.inProgress.keys.none { it.startsWith("krx.") } &&
                entry?.tab?.graph?.series.orEmpty().none { it.seriesId.startsWith("krx.") }, "excluded-K")
        }
        val rec = a.recorder.state.value
        val counters = listOf("nextRequestId", "nextRecoveryRound", "lastTriggerSequence", "capabilityGeneration",
            "nextSeedId", "seenUserEnd").map { field(c, it) as Long } + (field(a.events, "sequence") as Long)
        val result = Frame(Clock.System.now(), id(ctx), id(src), key, field(c, "activityGeneration") as Long,
            id(state.catalog), r?.let { request(it) }, budget(c), response, entry?.online200At, k,
            id(rec), counters, id(a.krxMemoryPurgeState), access.revision, rev, pulls(), graph.map(::id),
            graph.lastOrNull { it.path == "/api/v2/graph/tab" })
        log("stage=$stage at=${result.at} ctx=${id(ctx)} src=${id(src)} fence=${id(src.fence)} life=${id(src.lifetime)} " +
            "key=${id(key)} activity=${result.activity} catalog=${result.catalog} request=${result.req} budget=${result.budget} " +
            "response=$response online=${entry?.online200At} krx=$k counters=$counters pulls=${result.pulls} purgeId=${result.purge} " +
            "rec=${id(rec)} series=${rec.series.size} pending=${rec.pending.inputs.size} loss=${rec.pending.lostTopics.size}/${rec.pending.krxLost.size} " +
            "owner=${rec.krxSeriesOwners.size} waiting=${rec.untransferredSeries.size}/${rec.krxUntransferred.size} " +
            "graph=${graph.map { listOf(id(it), it.start, it.status, it.end, it.bodyEnd) }}")
        requireA2(field(c, "closed") == false && map(c, "pendingReleased").isEmpty(), "released-or-closed")
        return result
    }

    // onTab 서버 도착과 결속한 Main 판독. 첫 두 요청은 여기서만 cutoff한다.
    fun sent(n: Int, a: GraphRuntimeAssembly, access: () -> TopicAccessSnapshot, graph: List<SendRecorder.Exchange>) {
        val c = a.coordinator
        val key = field(c, "activeKey") as GraphKey
        val r = checkNotNull(map(c, "tabRequests")[key])
        val cap = field(r, "accessCapture") as GraphV2AccessCapture
        val stamp = checkNotNull(cap.krxGraphStamp)
        val ns = checkNotNull(krxGraphNamespace(stamp.scope))
        if (n == 1) { original = cap; accessStart = access() }
        val f = frame("sent-$n", a, access(), graph)
        val req = checkNotNull(f.req)
        val tab = checkNotNull(f.tab)
        val auto = n == 3
        val tabs = graph.filter { it.path == "/api/v2/graph/tab" }
        requireA2(n in 1..3 && issued.size == n - 1 && tabs.size == n && tab.bodyEnd == null &&
            tabs.all { it.param("tab") == "usd" && it.param("period") == "1d" } &&
            tabs.dropLast(1).all { it.status == 200 && it.bodyEnd != null } &&
            req.departed && req.auto == auto && req.attempt == auto && (req.round != 0) == auto &&
            req.context == f.context && req.generation == f.activity && field(r, "key") == key &&
            issued.none { it.req?.number == req.number || it.req?.obj == req.obj || it.tab === tab }, "registration-$n")
        requireA2(cap.fence == original?.fence && cap.lifetime == original?.lifetime &&
            cap.krxCapabilityEpoch == ns.krxCapabilityEpoch && a.gate.admits(cap, GraphV2DiskComponent.KRX) &&
            (cuts.isEmpty() || cuts.last().namespace == ns && stamp.issueSequence > cuts.last().throughIssueSequence), "stamp-$n")
        issued += f
        if (auto) {
            recovery = cap
            val b = checkNotNull(f.budget)
            val prior = checkNotNull(initial.budget)
            requireA2(b.obj == prior.obj && b.key == prior.key && b.scope == prior.scope && b.tab == "usd" &&
                b.rounds == 2 && b.rung == 1 && b.round == req.round && b.owner == b.obj && b.counted && b.sent &&
                b.tabId == req.number && b.stop == 0 && b.hold == 0 && b.permit == 0 &&
                f.at >= checkNotNull(prior.deadline) && f.online == null, "matching-round")
            return
        }
        if (n == 1) requireA2(f.budget == null && f.response == null && f.online == null, "fresh")
        else requireA2(f.budget == initial.budget && f.response == initial.response && f.online == null, "force")
        val cut = a.krxGraphIngress.topicUnavailable(stamp.scope)
        cuts += cut
        log("cutoff=$n result=${cut.result} nsMatch=${cut.namespace == ns} through=${cut.throughIssueSequence} revision=${cut.revision}")
        requireA2(cut.result == KrxGraphTopicResult.INSTALLED && cut.revision == n.toLong() &&
            cut.namespace == ns && cut.throughIssueSequence >= stamp.issueSequence &&
            !a.gate.admits(cap, GraphV2DiskComponent.KRX), "cutoff-$n")
        frame("post-cut-$n", a, access(), graph)
    }

    fun ready(n: Int, a: GraphRuntimeAssembly, access: TopicAccessSnapshot, graph: List<SendRecorder.Exchange>): Boolean {
        synchronized(this) { faults.firstOrNull()?.let { throw it } }
        if (issued.size < n || a.krxMemoryPurgeState?.cutoffRevision != n.toLong()) return false
        val f = frame("ready-$n", a, access, graph)
        val req = checkNotNull(f.req)
        requireA2(f.catalog != 0 && f.tab === issued[n-1].tab && f.tab?.bodyEnd == null &&
            req.obj == issued[n-1].req?.obj && req.stamp == 0 && req.epoch == 0 &&
            a.krxMemoryPurgeState?.outcome?.unresolved == false && f.budget == issued[n-1].budget &&
            graph.count { it.path == "/api/v2/graph/catalog" && it.status == 200 && it.bodyEnd != null } == 1 &&
            graph.size == n + 1, "prepared-$n")
        if (n == 1) {
            release1Ns = System.nanoTime()
            firstRelease = Clock.System.now()
            log("release=1 wall=$firstRelease")
            gates[0].countDown()
        } else inventory = graph.toList()
        return true
    }
    fun force(a: GraphRuntimeAssembly, access: TopicAccessSnapshot, graph: List<SendRecorder.Exchange>, t0: Long) {
        initial = frame("first-U", a, access, graph)
        val b = checkNotNull(initial.budget)
        originalBudget = checkNotNull(map(a.coordinator, "recoveryBudgets").values.single())
        val deadline = checkNotNull(b.deadline)
        val applied = deadline - 3.seconds
        log("t0=$t0 release1Ns=$release1Ns appliedFromDeadline=$applied deadline=$deadline")
        forces++
        requireA2(t0 >= release1Ns && forces == 1 && issued.size == 1 && initial.req == null && initial.response != null &&
            initial.online == null && initial.catalog != 0 && initial.tab === issued.single().tab &&
            graph.all { it.status == 200 && it.bodyEnd != null } && b.tab == "usd" &&
            b.rounds == 1 && b.rung == 1 && b.round == 0 && b.stop == 0 && b.hold == 0 && b.permit == 0 &&
            applied >= checkNotNull(firstRelease) && applied <= initial.at && initial.at < deadline, "first-U")
        a.coordinator.onRefreshRequested(force = true)
    }

    // D18의 cycle이 목록에 들어간 직후다. predicate나 변이 이름을 보지 않는다.
    fun complete(count: Int, cycle: S64cI1D18.Cycle) {
        completed += Clock.System.now()
        if (count == 2) {
            released = System.nanoTime()
            gates[1].countDown()
        }
        log("cycle=${count-1} end=${cycle.completed} wall=${completed.last()} release2=$released " +
            "outside=${cycle.outside.bodies.map { id(it.first) to it.second }} last=${cycle.lastOutside.bodies.map { id(it.first) to it.second }}")
    }
    fun sample(a: GraphRuntimeAssembly, access: TopicAccessSnapshot, graph: List<SendRecorder.Exchange>) {
        try {
            samples += frame("main-${samples.size}", a, access, graph)
        } catch (t: Throwable) {
            // 인과관계 판독 오류는 원 D18 독립 oracle 앞에서 새 첫 실패를 만들지 않는다.
            fault(t)
        }
    }
    private fun same(f: Frame) = f.context == initial.context && f.source == initial.source &&
        f.key == initial.key && f.activity == initial.activity && f.catalog == initial.catalog
    private fun quiet(f: Frame, base: Frame): Boolean =
        same(f) && f.req == null && f.budget == null && f.response != null && f.response == base.response &&
        f.online != null && f.online == base.online && f.krx == (row != "C12") &&
        f.recorder == base.recorder && f.counters == base.counters && f.purge == base.purge &&
        f.cutoff == 2L && f.access == base.access && f.pulls == base.pulls && f.transport == base.transport &&
        graphObservationBucketStart(f.at) == graphObservationBucketStart(base.at)

    /** 원 oracle 종료 뒤 판정한다. 지정 문자열만 맞고 전제나 증거가 틀리면 suppressed 오류로 남긴다. */
    fun audit(o: S64cI1D18, first: Throwable?, a: GraphRuntimeAssembly, access: TopicAccessSnapshot,
        graph: List<SendRecorder.Exchange>) {
        val seal = frame("seal", a, access, graph)
        synchronized(this) { faults.firstOrNull()?.let { throw it } }
        finished = true
        val cycles = o.cycles
        val b = checkNotNull(initial.budget)
        val due = checkNotNull(b.deadline)
        val force = issued[1]
        val tab = checkNotNull(force.tab)
        requireA2(force.counters[0] == initial.counters[0] + 1 && force.counters[1] == initial.counters[1], "force-counter")
        fun pair(i: Int) = samples.subList(2*i, 2*i+2)
        fun outs(i: Int) = listOf(cycles[i].outside, cycles[i].lastOutside)
        fun before(i: Int) = completed[i] < due && cycles[i].completed <= o.settleDeadline
        fun full(i: Int) = cycles[i].stable && outs(i).all { it.bodies.map { p -> p.first } == inventory } &&
            pair(i).all { it.transport == inventory.map(::id) && it.online == null && it.budget == b && it.cutoff == 2L &&
                it.counters == force.counters && it.access == initial.access && it.pulls == initial.pulls }
        fun only(i: Int): Boolean {
            val c = cycles[i]
            return full(i) && before(i) && pair(i).all { it.req == null && it.response != null &&
                it.response != initial.response && it.response == pair(i).first().response } &&
                listOf(c.first, c.second).all { it.demand == GraphTabRecoveryDemand.None && it.tabs.isEmpty() &&
                    it.online200At == null && it.budgets.size == 1 } &&
                outs(i).all { it.bodies.all { p -> p.second != null && p.first.status == 200 } }
        }
        requireA2(o.branch == "U" && cuts.size == 2 && forces == 1 && cycles.size >= 2 &&
            samples.size == cycles.size * 2 && completed.size == cycles.size && released >= cycles[1].completed &&
            o.reads.all { it.succeeded } && o.emissions.all { it.succeeded } &&
            samples.all(::same) && samples.all { it.at >= initial.at && it.at <= seal.at } && issued.all { it.context == initial.context && it.activity == initial.activity &&
                it.source == initial.source && it.key == initial.key } && same(seal), "evidence")
        for ((i, c) in cycles.withIndex()) {
            val gap = c.completed - (if (i == 0) c.a else cycles[i-1].a)
            log("gap[$i]=$gap")
            requireA2(gap in 0L..250_000_000L && c.completed <= rowEnd, "cycle-gap-or-row")
        }
        for (i in 0..1) {
            val c = cycles[i]
            requireA2(full(i) && before(i) && pair(i).all { it.response == initial.response &&
                it.req?.obj == force.req?.obj && it.req?.number == force.req?.number &&
                it.req?.let { r -> r.round == 0 && r.departed && !r.auto && !r.attempt } == true } &&
                listOf(c.first, c.second).all { it.online200At == null && it.tabs.size == 1 &&
                    id(it.tabs.values.single()) == force.req?.obj && it.budgets.size == 1 } &&
                outs(i).all { it.bodies.filter { p -> p.second == null }.singleOrNull()?.first === tab }, "open-$i")
        }
        log("checkpoint=OPEN cycles=0,1 exchange=${id(tab)}")
        val s = cycles.indexOfFirst { it.completed == o.settledAt }
        fun expected(reason: String) {
            val label = "contract(D18-ON-settle):C04/$reason"
            requireA2(row == "C04" && first is AssertionError && first.message == label &&
                o.reasons == listOf(label) && o.failures.single().let { it.failure === first && it.stage == "oracle" &&
                    it.cycle == s + 1 } && cycles.size == s + 2 && first.suppressed.isEmpty(), "wrong-first")
            log("expected-first=$label observed=true")
        }
        if (variant == "m008") {
            requireA2(s == 0, "skip-index")
            expected("settle-entry")
            return
        }
        val j = (2 until cycles.size).firstOrNull { only(it) } ?: error("observation(A2):$row/no-budget-only")
        log("checkpoint=BUDGET_ONLY cycle=$j budget=${b.obj} due=$due")
        if (variant == "m009") {
            requireA2(s == j && only(j+1) && pair(j+1).first().response == pair(j).first().response, "budget-recheck")
            expected("recoveryBudgets")
            return
        }
        val recovered = issued.single { it.req?.auto == true }
        val base = pair(s).first()
        val last = cycles.last()
        val third = checkNotNull(recovered.tab)
        // 이 시점의 종결 필드를 별도로 읽는다. 과거 판독에는 Frame 사본만 쓴다.
        val retired = checkNotNull(originalBudget)
        requireA2(id(retired) == b.obj && field(retired, "rounds") == 2 && field(retired, "completionRung") == 1 &&
            listOf("round", "stop", "hold", "permitWait").all { field(retired, it) == null }, "round-cleared")
        log("removed=${id(retired)} rounds=2 rung=1 round/stop/hold/permit=null")
        requireA2(variant == "normal" && first == null && o.failures.isEmpty() && issued.size == 3 && arrivals.get() == 3 &&
            j < s && recovered.response == pair(j).first().response && base.response != recovered.response &&
            base.response != initial.response && checkNotNull(base.online) >= recovered.at &&
            a.gate.admits(checkNotNull(recovery), GraphV2DiskComponent.KRX) &&
            graph == inventory + third && graph.all { it.bodyEnd != null && it.status == 200 } &&
            base.counters[0] == initial.counters[0] + 2 && base.counters[1] == initial.counters[1] + 1 &&
            base.counters[2] == initial.counters[2] && base.counters.last() == initial.counters.last() &&
            base.counters[2] == base.counters.last() &&
            base.pulls == initial.pulls && base.access == initial.access &&
            recovered.counters[0] == base.counters[0] && recovered.counters[1] == base.counters[1] &&
            recovered.counters[2] == base.counters[2] && recovered.pulls == base.pulls, "recovery")
        requireA2(cycles[s].completed <= o.settleDeadline && s+2 < cycles.size &&
            o.quietNominalEnd == cycles[s].completed + 3_500_000_000L &&
            cycles[cycles.lastIndex-1].completed >= checkNotNull(o.quietNominalEnd) &&
            o.quietActualEnd == last.completed && seal.at >= base.at && quiet(seal, base) &&
            a.krxMemoryPurgeState?.cutoffRevision == 2L, "quiet-end")
        for (i in s..cycles.lastIndex) {
            val c = cycles[i]
            requireA2(c.settled() && pair(i).all { quiet(it, base) } &&
                outs(i).all { it.bodies.map { p -> p.first } == graph }, "quiet-$i")
        }
        log("recovery=observed S=$s e=${last.completed} seal=${seal.at} invariant=observed PENDING_EVIDENCE")
    }

    fun dump(all: List<SendRecorder.Exchange>, server: List<String>, first: Throwable?) {
        val cleanup = S64cAssembly.Cleanup(first)
        reports().forEach { t -> cleanup.attempt { throw t } }
        synchronized(this) {
            faults.forEach { t -> cleanup.attempt { throw t } }
            val out = System.out
            fun emit(text: String) = cleanup.attempt {
                out.println("S64C-A2 row=$row variant=$variant $text")
                check(!out.checkError()) { "evidence(A2):stdout" }
            }
            records.toList().forEachIndexed { n, line -> emit("seq=$n $line") }
            all.forEach { emit("physical=${id(it)} ${it.zone} ${it.path} ${it.start}/${it.end}/${it.bodyEnd} status=${it.status}") }
            emit("records=${records.size} physical=${all.size} server=${server.size} multiset=${server.sorted() == all.map { it.key }.sorted()} " +
                "primary=${first?.javaClass?.name} suppressed=${cleanup.first?.suppressed?.map { it.javaClass.name }} PENDING_EVIDENCE")
        }
        cleanup.finish()
    }
}
