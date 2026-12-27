package com.jay.fxi.budget

import com.jay.fxi.budget.S64cI2Measures.BodyGate
import com.jay.fxi.budget.S64cI2Measures.MiBodyMode
import com.jay.fxi.budget.S64cLinkedCalls.ExchangeLink
import com.jay.fxi.budget.S64cMiEvidence.*
import com.jay.fxi.budget.S64cMiEvidence.Kind.*
import com.jay.fxi.data.auth.AuthIdentityFence
import com.jay.fxi.data.entitlements.KrxSendMarker
import com.jay.fxi.data.entitlements.TopicAccessSnapshot
import com.jay.fxi.data.entitlements.TopicRejectionReservation
import com.jay.fxi.data.remote.TopicGrantToken
import java.util.IdentityHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.Job

/** 한 실행 전용. O/I callback은 아래 observe 안에서만 진입한다. 직렬 판독·대기·제품 위임은 밖에서 한다. */
internal class S64cMiAudit(val recorder: S64cMiRecorder) {
    private val lock = Any()
    private val callbacks = AtomicInteger()
    private var measures: S64cI2Measures? = null
    private var base: Base? = null
    private var finished = false
    private var cleaning = false
    private var attached = false
    private val restoreEnds = mutableListOf<() -> Unit>()
    private val raw = mutableMapOf<Kind, Int>()
    private val external = mutableMapOf<Kind, Int>()
    private val resourceTypes = setOf("QUERY", "FETCH", "IO", "BODY", "REST", "PROBE")
    private val direct = setOf(QUERY, FETCH, IO, EXCHANGE, BODY_READ_ENTER, RELEASE, BODY_END, TIMEOUT,
        RESERVE2, RESERVE3, RESERVED, RESERVE_THROW, PROCESS, ABANDON, RECHECK_ARM, PUBLICATION, VIEW,
        RESOURCE, COMPLETED)
    private val hidden = setOf(HANDOVER, APPLY_ACK, COMMAND_FINISHED, ON_ACK)
    private val commandKinds = setOf(JOB_WATCH, JOB_DONE, JOB_STATE)
    private val local = direct + hidden + commandKinds + setOf(BASE, SETTLED)

    fun observe(block: S64cMiAudit.() -> Unit) {
        callbacks.incrementAndGet()
        try {
            synchronized(lock) {
                if (cleaning) return
                if (finished) recorder.problem("AUDIT/late")
                else block()
            }
        } catch (failure: Throwable) {
            recorder.problem("AUDIT/hook", failure)
        } finally {
            callbacks.decrementAndGet()
        }
    }

    fun attach(measures: S64cI2Measures): () -> Unit {
        check(this.measures == null && base == null)
        val undoO = measures.trace.observeMi(this)
        val undoI = try { measures.observeMi(this) } catch (t: Throwable) { undoO(); throw t }
        this.measures = measures
        attached = true
        return {
            synchronized(lock) {
                check(attached)
                if (!cleaning) recorder.problem("AUDIT/earlyDetach")
                attached = false
                try { undoI() } finally {
                    try { undoO() } finally { restoreEnds.asReversed().forEach { it() } }
                }
            }
        }
    }

    private fun hit(k: Kind) { raw[k] = (raw[k] ?: 0) + 1 }
    private fun bad(code: String) { recorder.problem("AUDIT/" + code) }
    private fun id(x: Any) = recorder.ref(x)

    /** F3 소유 지점만 받는다. 값은 사건열이 아니라 각 원 hook/직렬 판독 장부에서 가져온다.
     * 비해당 site의 0도 F3에서 경로를 확인한 경우에만 넘긴다. 누락은 그대로 결측이다. */
    fun driverCounts(counts: Map<Kind, Int>) = synchronized(lock) {
        check(!finished)
        for ((k, n) in counts) {
            check(k.ordinal < AUDIT_END.ordinal && k !in local && k !in S64cMiSockets.kinds &&
                n >= 0 && k !in external)
            external[k] = n
        }
    }

    private var owner: Job? = null
    private var done = false
    private var stateRead = false
    private var watched: Command? = null
    fun watchCommand(command: Command, owner: Job) = synchronized(lock) {
        check(this.owner == null && base == null && command.owner == id(owner) && !owner.isCompleted)
        this.owner = owner
        watched = command
        hit(JOB_WATCH)
        recorder.point(JOB_WATCH, job = owner)
        owner.invokeOnCompletion {
            observe {
                hit(JOB_DONE)
                done = true
                recorder.point(JOB_DONE, job = owner)
            }
        }
        Unit
    }

    /** callback 뒤 별도 직렬 checkpoint에서만 호출한다. */
    fun commandState(job: Job) = synchronized(lock) {
        check(owner === job && done && !stateRead && !finished)
        stateRead = true
        hit(JOB_STATE)
        recorder.point(JOB_STATE, JobState(job.isCompleted, job.isCancelled), job)
    }

    private class Life(val fact: Resource, val job: Job, val inWindow: Boolean) {
        var exited = false
        var body: BodyGate? = null
        var callback = false
        var closed = false
        val exchanges = mutableListOf<SendRecorder.Exchange>()
    }
    private val lives = linkedMapOf<Resource, Life>()
    private val ended = IdentityHashMap<SendRecorder.Exchange, Boolean>()
    private val oCallbacks = IdentityHashMap<Job, Boolean>()
    private val probeTicks = IdentityHashMap<Job, Int>()

    fun opened(type: String, subject: Any, job: Job): Resource = synchronized(lock) {
        val fact = Resource(type, id(subject), id(job))
        if (finished || type !in resourceTypes || fact in lives || job.isCompleted) {
            bad("open")
            return@synchronized fact
        }
        val life = Life(fact, job, base != null)
        lives[fact] = life
        if (life.inWindow) {
            hit(RESOURCE)
            recorder.point(RESOURCE, fact, job)
        }
        job.invokeOnCompletion {
            observe {
                life.callback = true
                completed(fact, job)
            }
        }
        fact
    }

    fun jobCompleted(job: Job) {
        if (oCallbacks.put(job, true) != null || !job.isCompleted) bad("jobCallback")
    }

    fun completed(resource: Resource, job: Job) = synchronized(lock) {
        val life = lives[resource]
        if (life == null || life.fact !== resource || life.job !== job || !life.callback ||
            !job.isCompleted || life.closed || finished) {
            bad("completion")
            return@synchronized
        }
        val ready = when (resource.type) {
            "QUERY", "PROBE" -> true
            "FETCH", "IO" -> life.exited
            "REST" -> life.exited && life.exchanges.isNotEmpty() &&
                life.exchanges.all { ended[it] == true && it.bodyEnd != null }
            "BODY" -> life.body?.let { g ->
                g.firstReadEntered && g.readExited && g.closeExited && !g.miBodyFailed &&
                    !g.cleanupRelease && !g.timedOut &&
                    (g.miMode == MiBodyMode.OBSERVE || g.normalRelease) &&
                    ended[g.joined.exchange] == true && g.joined.exchange.bodyEnd != null
            } == true
            else -> false
        }
        if (!ready) { bad("exit/" + resource.type); return@synchronized }
        life.closed = true
        if (life.inWindow) {
            hit(COMPLETED)
            recorder.point(COMPLETED, resource, job)
        }
        Unit
    }

    private fun exit(fact: Resource, job: Job) {
        val life = lives.getValue(fact)
        check(life.job === job && !life.exited && !life.closed)
        life.exited = true
    }

    fun probe(job: Job, index: Int) {
        check(index == (probeTicks[job] ?: 0))
        if (index == 0) opened("PROBE", job, job)
        probeTicks[job] = index + 1
    }

    private class Rest(val topic: String, val fact: Resource) { var issue: Any? = null }
    private val calls = IdentityHashMap<Any, Rest>()
    fun bootstrapEntered(invocation: Any, topic: String, job: Job) {
        check(invocation !in calls)
        calls[invocation] = Rest(topic, opened("REST", invocation, job))
    }
    fun bootstrapIssue(invocation: Any, issue: Any?) {
        // G도 F3가 beforeBootstrap에서 실제 호출별 객체를 준다. null을 최근 교환과 짝짓지 않는다.
        check(issue != null && calls.values.none { it.issue === issue })
        calls.getValue(invocation).issue = issue
    }
    fun bootstrapExited(invocation: Any, job: Job) = exit(calls.getValue(invocation).fact, job)

    /** PAC 없는 합성 시험에서도 같은 동일성·값 비교 경계를 사용한다. */
    internal class Start(val source: Any, val pac: Any, val order: Long, val at: Long,
        val origin: String, val mode: String, val only: Boolean, val job: Job) {
        constructor(s: S64cQueryStart) : this(s, s.pac, s.order, s.startedAt, s.origin.name,
            s.intent.name, s.reapprovalOnly, s.job)
        fun paired(other: Start) = source !== other.source && pac === other.pac && job === other.job &&
            order == other.order && at == other.at && origin == other.origin && mode == other.mode && only == other.only
    }

    internal class Join(val start: Start, val fetch: Any, val io: Job, val allocation: Any,
        val exchange: Any, val gate: Any, val tag: Fence) {
        fun link(rec: S64cMiRecorder, query: Any, actualFetch: Any, actualIo: Job, actualAllocation: Any,
            actualExchange: Any, actualGate: Any, actualTag: Fence): Link? {
            if (query !== start.source || actualFetch !== fetch || actualIo !== io || actualAllocation !== allocation ||
                actualExchange !== exchange || actualGate !== gate || actualTag != tag) return null
            return Link(rec.ref(query), rec.ref(fetch), rec.ref(io), rec.ref(exchange), rec.ref(gate), tag)
        }
    }

    private class Flow(val start: Start, val query: Query?) {
        var captured: Start? = null
        var fetching = false
        var inIo = false
        lateinit var fetch: S64cFetchLink
        lateinit var fetchLife: Resource
        lateinit var ioLife: Resource
        var allocation: ExchangeLink? = null
        var join: Join? = null
        var entered = false
        var released = false
        val marks = mutableListOf<S64cMiRecorder.Mark>()
    }
    private val flows = IdentityHashMap<S64cQueryStart, Flow>()
    private val allocations = IdentityHashMap<SendRecorder.Exchange, ExchangeLink>()

    fun queryStarted(start: S64cQueryStart) {
        val pac = start.pac
        check(pac === measures?.pac && start !in flows)
        val q = if (base == null) null else {
            hit(QUERY)
            val facts = pac.accessSnapshot.facts
            val identity = checkNotNull(facts.binding)
            val epoch = S64cAssembly.field(pac, "decisionGeneration") as Long
            check(epoch == facts.decisionGeneration)
            val binding = Binding(id(pac), recorder.binding(identity), epoch,
                S64cAssembly.field(pac, "probeEpoch") as Long,
                Fence(recorder.uid(identity.ownerUid), identity.authGeneration))
            Query(id(start), start.order, binding, start.origin.name, start.intent.name).also {
                recorder.point(QUERY, it, start.job)
            }
        }
        flows[start] = Flow(Start(start), q)
        opened("QUERY", start, start.job)
        checkpoint()
    }

    fun queryCaptured(start: S64cQueryStart) {
        val other = Start(start)
        val flow = flows.values.single { it.start.paired(other) }
        check(flow.captured == null)
        flow.captured = other
    }

    private fun Flow.mark(kind: Kind, job: Job?) {
        if (query != null) {
            hit(kind)
            marks += recorder.mark(kind, job)
        }
    }

    fun fetchEntered(link: S64cFetchLink, job: Job) {
        val f = flows.getValue(link.query)
        check(f.captured != null && link.trace === measures?.trace && job === f.start.job)
        check(!f.fetching)
        f.fetching = true
        f.mark(FETCH, job)
        f.fetch = link
        f.fetchLife = opened("FETCH", link, job)
    }
    fun ioEntered(link: S64cFetchLink, job: Job) {
        val f = flows.getValue(link.query)
        check(link === f.fetch && job === link.ioJob && !f.inIo)
        f.inIo = true
        f.mark(IO, job)
        f.ioLife = opened("IO", job, job)
    }
    fun ioExited(link: S64cFetchLink, job: Job) {
        val f = flows.getValue(link.query)
        check(link === f.fetch && job === link.ioJob)
        exit(f.ioLife, job)
    }
    fun fetchExited(link: S64cFetchLink, job: Job) {
        val f = flows.getValue(link.query)
        check(link === f.fetch)
        exit(f.fetchLife, job)
    }

    private fun tag(link: ExchangeLink): Fence {
        val fence = checkNotNull(link.request.tag(AuthIdentityFence::class.java))
        return Fence(recorder.uid(fence.uid), fence.authGeneration)
    }

    fun exchangeAllocated(link: ExchangeLink) {
        val exchange = link.exchange
        check(exchange !in allocations && link.request.tag(S64cCallLink::class.java) === link.callLink)
        allocations[exchange] = link
        restoreEnds += exchange.observeMiBodyEnd { e -> observe { bodyEnded(e) } }
        val fetch = link.callLink.fetch
        if (fetch == null) {
            val issue = checkNotNull(link.callLink.issue)
            check(issue.trace === measures?.trace && link.request.tag(S64cIssueLink::class.java) === issue)
            val call = calls.values.single { it.issue === issue.originalIssue }
            val life = lives.getValue(call.fact)
            check(life.job === issue.originalLadderJob && !life.closed && exchange.param("topic") == call.topic)
            life.exchanges += exchange
            return
        }
        val f = flows.getValue(fetch.query)
        check(link.request.tag(S64cFetchLink::class.java) === fetch && fetch === f.fetch &&
            f.ioLife.job == id(checkNotNull(fetch.ioJob)) && link.ordinal == 1 && f.allocation == null)
        f.allocation = link
        f.mark(EXCHANGE, null)
        if (f.query != null) check(tag(link) == f.query.binding.fence)
    }

    fun bodyAllocated(gate: BodyGate) {
        val f = flows.getValue(gate.query)
        val a = checkNotNull(f.allocation)
        val io = checkNotNull(f.fetch.ioJob)
        check(f.query != null && f.join == null && a === gate.joined && allocations[a.exchange] === a &&
            gate.miMode == (if (recorder.site == Site.I1) MiBodyMode.OBSERVE else MiBodyMode.HOLD))
        f.join = Join(f.start, f.fetch, io, a, a.exchange, gate, tag(a))
        val link = link(gate)
        check(f.marks.map { it.kind } == listOf(FETCH, IO, EXCHANGE))
        f.marks.forEach { recorder.bind(it, link) }
        lives.getValue(opened("BODY", gate, io)).body = gate
    }

    fun link(gate: BodyGate): Link = synchronized(lock) {
        val f = flows.getValue(gate.query)
        val a = gate.joined
        val fetch = checkNotNull(a.callLink.fetch)
        checkNotNull(checkNotNull(f.join).link(recorder, gate.query, fetch, checkNotNull(fetch.ioJob),
            a, a.exchange, gate, tag(a)))
    }

    fun bodyEntered(gate: BodyGate, job: Job) {
        val f = flows.getValue(gate.query)
        check(!f.entered && gate.firstReadEntered && gate.ioJob === job && f.fetch.ioJob === job)
        f.entered = true
        hit(BODY_READ_ENTER)
        recorder.point(BODY_READ_ENTER, link(gate), job)
    }
    fun gateState(gate: BodyGate): Gate = synchronized(lock) {
        val f = flows.getValue(gate.query)
        val ref = link(gate).gate
        Gate(ref, f.entered && !f.released && gate.alive() && gate.ioJob === f.fetch.ioJob,
            gate.timedOut, gate.released)
    }
    fun bodyReleased(gate: BodyGate, cleanup: Boolean) {
        val f = flows.getValue(gate.query)
        check(!cleanup && f.entered && !f.released && gate.normalRelease && !gate.timedOut)
        f.released = true
        hit(RELEASE)
        recorder.point(RELEASE, link(gate))
    }
    fun bodyTimedOut(gate: BodyGate) {
        hit(TIMEOUT)
        recorder.point(TIMEOUT, Ref(link(gate).gate))
    }
    fun bodyEnded(exchange: SendRecorder.Exchange) {
        val a = allocations.getValue(exchange)
        check(exchange.bodyEnd != null && ended.put(exchange, true) == null)
        val fetch = a.callLink.fetch ?: return
        val f = flows.getValue(fetch.query)
        if (f.query == null) return
        hit(BODY_END)
        val gate = checkNotNull(f.join).gate as BodyGate
        check(f.entered && gate.joined === a && (gate.miMode == MiBodyMode.OBSERVE || f.released))
        val actual = S64cCurrentCoroutine.job()
        check(actual != null && actual === gate.ioJob)
        recorder.point(BODY_END, link(gate), actual)
    }

    class ReservationCall internal constructor(val arity: Int, val grant: TopicGrantToken,
        val marker: KrxSendMarker?, val entry: Int) {
        var result: TopicRejectionReservation? = null
            internal set
        var thrown: String? = null
            internal set
    }
    private val reservations = mutableListOf<ReservationCall>()
    private val results = IdentityHashMap<TopicRejectionReservation, ReservationCall>()
    private var original: Renewal? = null
    private var oldGrant: TopicGrantToken? = null
    private var freshGrant: TopicGrantToken? = null

    fun original(renewal: Renewal, grant: TopicGrantToken) = synchronized(lock) {
        check(original == null && base == null && recorder.grant(grant) == renewal.origin.grant)
        original = renewal
        oldGrant = grant
    }

    private fun effect(grant: TopicGrantToken, marker: KrxSendMarker?, result: TopicRejectionReservation?) =
        Effect(recorder.grant(grant), marker?.let(::id), result?.order, result?.let(::id))

    fun reserveEnter(arity: Int, grant: TopicGrantToken, marker: KrxSendMarker?): ReservationCall {
        check(arity == 3 || arity == 2 && marker == null)
        val call = ReservationCall(arity, grant, marker, reservations.size)
        reservations += call
        val kind = if (arity == 2) RESERVE2 else RESERVE3
        hit(kind)
        recorder.point(kind, effect(grant, marker, null), S64cCurrentCoroutine.job())
        checkpoint()
        return call
    }

    private fun pending(call: ReservationCall) {
        check(reservations.getOrNull(call.entry) === call && call.result == null && call.thrown == null)
    }
    fun reserveReturn(call: ReservationCall, result: TopicRejectionReservation) {
        hit(RESERVED)
        pending(call)
        call.result = result
        recorder.point(RESERVED, effect(result.grant, result.marker, result), S64cCurrentCoroutine.job())
        check(result.grant == call.grant && result.marker === call.marker && results.put(result, call) == null)
        checkpoint()
    }
    fun reserveThrow(call: ReservationCall, failure: Throwable) {
        hit(RESERVE_THROW)
        pending(call)
        call.thrown = failure.javaClass.name
        recorder.point(RESERVE_THROW, effect(call.grant, call.marker, null), S64cCurrentCoroutine.job())
        checkpoint()
    }
    private fun disposition(kind: Kind, r: TopicRejectionReservation, job: Job?) {
        hit(kind)
        recorder.point(kind, effect(r.grant, r.marker, r), job)
        if (results[r]?.result !== r) bad("reservation")
        checkpoint()
    }
    fun processing(reservation: TopicRejectionReservation, job: Job) = disposition(PROCESS, reservation, job)
    fun abandoning(reservation: TopicRejectionReservation) = disposition(ABANDON, reservation, S64cCurrentCoroutine.job())

    /** 새 FIRST의 실제 command·attempt·owner·응답·수신을 F3가 같은 실행에서 연결한다. */
    data class AckPath(val command: Command, val order: Order, val origin: Origin, val ack: Int)
    private var fresh: AckPath? = null
    private val normal = mutableListOf<Pair<Kind, AckPath>>()
    fun normalEffects(): List<Pair<Kind, AckPath>> = synchronized(lock) { normal.toList() }

    fun newFirst(path: AckPath, receipt: Capture, owner: Job) = synchronized(lock) {
        val old = checkNotNull(original)
        val c = path.command
        val n = path.origin
        check(listOf(c.owner, c.command, c.attempt, c.marker, c.ticket, c.admission).all { it > 0 })
        check(!finished && fresh == null && n == receipt.origin && receipt.active > 0 &&
            receipt.receipt == receipt.active && receipt.sessionEpoch == n.epoch && receipt.sessionStamp == n.stamp &&
            path.ack > 0 && path.ack == receipt.ack && path.order.id == receipt.requestId &&
            path.order.id != old.order.id && path.order.operation == "subscribe" &&
            path.order.topics == old.order.topics && path.order.wire.wrapper != old.order.wire.wrapper &&
            path.order.wire.delegate != old.order.wire.delegate && path.order.wire.server != old.order.wire.server &&
            n.live != old.origin.live && n.n > old.origin.n && n.grant != old.origin.grant &&
            n.markerValue != old.origin.markerValue && c.marker == receipt.marker && c.marker != old.cmd.marker &&
            c.owner == id(owner) && c.owner != old.cmd.owner && c.command != old.cmd.command &&
            c.attempt != old.cmd.attempt && c.id != old.cmd.id && owner.isCompleted && !owner.isCancelled)
        fresh = path.copy(order = path.order.copy(topics = path.order.topics.toSet()))
    }

    /** private 경로는 확인된 원 자료만 받는다. 불명확한 효과도 사건에서 지우지 않는다. */
    fun privateEffect(kind: Kind, fact: Effect, path: AckPath? = null) = synchronized(lock) {
        check(kind in hidden && !finished)
        val old = original
        if (kind != HANDOVER && path != null && path == fresh && old != null &&
            fact == Effect(path.origin.grant, path.command.marker, null, null) &&
            fact.grant != old.origin.grant && fact.marker != old.cmd.marker) {
            normal += kind to path
        } else {
            hit(kind)
            recorder.point(kind, fact)
        }
    }

    /** E가 독립 대조하는 site별 선행 사건에 더해 F3의 빌드·분기 검토가 필요하다.
     * 예외/큐 소비/미수신과 정상 결과 우회 부재, 두 ledger 및 timer 전수 확인을 분리한다. */
    data class Review(val site: Site, val command: Command, val linesAndCalls: Boolean,
        val noOtherResult: Boolean, val ledgersAndContest: Boolean, val allTimers: Boolean,
        val allDelegates: Boolean, val allResources: Boolean)
    private var reviewed: Review? = null
    fun review(value: Review) = synchronized(lock) {
        check(!finished && reviewed == null && value.site == recorder.site && value.command == original?.cmd)
        reviewed = value
    }

    /** snapshot은 원 상태 그대로 보존한다. 전환 원인의 binding은 별도로 판독한 뒤 같은 mark에 묶는다. */
    class Published internal constructor(val snapshot: TopicAccessSnapshot, val job: Job?,
        internal val mark: S64cMiRecorder.Mark?) {
        internal var bound = false
    }
    private val pubs = mutableListOf<Published>()
    fun publications(): List<Published> = synchronized(lock) { pubs.toList() }
    fun publication(snapshot: TopicAccessSnapshot) {
        val job = S64cCurrentCoroutine.job()
        val mark = if (base == null) null else {
            hit(PUBLICATION)
            recorder.mark(PUBLICATION, job)
        }
        pubs += Published(snapshot, job, mark)
        checkpoint()
    }
    private fun checkCause(cause: Publication, query: S64cQueryStart?) {
        check(cause.binding.pac == base?.binding?.pac)
        if (cause.reason == "QUERY") {
            val q = checkNotNull(flows.getValue(checkNotNull(query)).query)
            check(q.ref == cause.query && q.binding.copy(probe = cause.binding.probe) == cause.binding)
        } else check(cause.reason in setOf("BINDING", "SIGNAL", "REJECTION") && query == null && cause.query == null)
    }
    fun bindPublication(p: Published, cause: Publication, query: S64cQueryStart? = null) = synchronized(lock) {
        check(!finished && pubs.any { it === p } && !p.bound)
        checkCause(cause, query)
        if (cause.reason == "QUERY") {
            val facts = p.snapshot.facts
            val identity = checkNotNull(facts.binding)
            // 권위 손실 답은 같은 PAC 잠금 안에서 decisionGeneration을 한 번 올린 뒤 다시 공개한다.
            check(cause.binding.id == recorder.binding(identity) &&
                facts.decisionGeneration - cause.binding.epoch in 0L..1L &&
                cause.binding.fence == Fence(recorder.uid(identity.ownerUid), identity.authGeneration))
        }
        recorder.bind(checkNotNull(p.mark), cause)
        p.bound = true
    }

    class Arm internal constructor(val job: Job, val attempt: Int, val previousFloor: Long?,
        val revision: Long, val previous: Job?, internal val mark: S64cMiRecorder.Mark?) {
        internal var bound = false
    }
    private val candidates = mutableListOf<Arm>()
    fun arms(): List<Arm> = synchronized(lock) { candidates.toList() }
    fun recheckArm(job: Job, attempt: Int, previousFloor: Long?, revision: Long, previous: Job?) {
        val mark = if (base == null) null else recorder.mark(RECHECK_ARM, job)
        candidates += Arm(job, attempt, previousFloor, revision, previous, mark)
        checkpoint()
    }
    suspend fun confirmArm(arm: Arm, cause: Publication, query: S64cQueryStart? = null) {
        val floor = checkNotNull(measures).floor()
        synchronized(lock) {
            check(!finished && candidates.any { it === arm } && !arm.bound && arm.attempt == floor.attempt &&
                floor.revision == arm.revision + 1 && floor.pending != null && floor.pending !== arm.previous &&
                checkNotNull(floor.absolute) >= (arm.previousFloor ?: Long.MIN_VALUE))
            checkCause(cause, query)
            hit(RECHECK_ARM)
            recorder.bind(checkNotNull(arm.mark), cause)
            arm.bound = true
        }
    }

    private val reapprovalTimers = IdentityHashMap<Job, Boolean>()

    fun reapprovalTimer(job: Job, cause: Publication, query: S64cQueryStart? = null) = synchronized(lock) {
        check(!finished && S64cAssembly.field(checkNotNull(measures).pac, "reapprovalTimer") === job)
        checkCause(cause, query)
        if (reapprovalTimers.put(job, true) == null) {
            hit(RECHECK_ARM)
            recorder.point(RECHECK_ARM, cause, job)
        }
    }

    /** PAC callback에서 suspend/대기/제품 상태 변경 없이 공개된 contest와 원 ledger를 읽는다. */
    fun checkpoint() = synchronized(lock) {
        if (base == null) return@synchronized
        check(!finished)
        val pac = checkNotNull(measures).pac
        val old = checkNotNull(oldGrant)
        val facts = pac.accessSnapshot.facts
        val c = checkNotNull(pac.krxContestView)
        val token = facts.token
        if (token != null && token != old) {
            check(freshGrant == null || freshGrant == token)
            freshGrant = token
        }
        fun ledger(token: TopicGrantToken): Ledger {
            val v = pac.rejectionView(token)
            return Ledger(v.latestCurrent, v.pendingOrders.toSet())
        }
        val identity = checkNotNull(c.key?.identity ?: facts.binding)
        view(View(ledger(old), freshGrant?.let { ledger(it) }, c.key?.let(recorder::contestKey),
            c.state.phase.name, c.state.permitSeq, c.rejectedPermit, c.withheld?.let(::id),
            c.reopenOwed?.let(::id), recorder.binding(identity)))
    }
    fun view(value: View) = synchronized(lock) {
        check(!finished && base != null)
        hit(VIEW)
        recorder.point(VIEW, value)
    }

    fun begin(base: Base) = synchronized(lock) {
        check(this.base == null && !finished)
        if (original != null && (watched != original?.cmd || owner?.isCompleted != false)) bad("command")
        if (lives.values.any { !it.closed } || allocations.keys.any { ended[it] != true }) bad("preparation")
        if (callbacks.get() != 0) bad("busyBase")
        this.base = base
        hit(BASE)
        recorder.point(BASE, base)
    }

    private fun counts(socket: Map<Kind, Int>, settlement: Settlement): Map<Kind, Int> {
        val result = external.toMutableMap()
        result.putAll(socket)
        result.putAll(raw)
        val proof = reviewed
        if (attached && proof?.allDelegates == true && proof.allResources) {
            for (kind in direct) {
                if (kind != RECHECK_ARM || proof.allTimers) result.putIfAbsent(kind, 0)
            }
        }
        if (proof?.allTimers != true || candidates.any { it.mark != null && !it.bound }) result.remove(RECHECK_ARM)
        if (!attached || proof == null || !proof.allDelegates || !proof.allResources) result.remove(RESOURCE)
        if (proof?.linesAndCalls == true && proof.ledgersAndContest && proof.allTimers &&
            proof.allDelegates && proof.allResources && reservations.isEmpty() &&
            result[PUBLICATION] != null && (result[VIEW] ?: 0) > 0) result.putIfAbsent(HANDOVER, 0)
        val branch = when (recorder.site) {
            Site.I1 -> result[ADMISSION] == 1 && result[CELL_BEFORE] == 1 && result[DECODE] == 1
            Site.I2 -> result[QUEUED] == 1 && result[IDLE] == 1 && result[FOLLOW] == 1
            Site.I3 -> result[SENT_FALSE] == 1 && result[RECEIVE] == 0 && result[DECODE] == 0
        }
        val path = fresh
        if (proof?.linesAndCalls == true && proof.noOtherResult && branch && done && stateRead &&
            result[DISCARD] == 1 && result[DISCARDED] == 1 && result[POST] == 1 && result[SEND] == 1 &&
            path != null && path.origin == settlement.capture.origin && path.ack == settlement.capture.ack &&
            path.order.id == settlement.capture.requestId && path.command.marker == settlement.capture.marker) {
            for (k in hidden - HANDOVER) if (normal.count { it.first == k } == 1) result.putIfAbsent(k, 0)
        }
        return result
    }

    /** F3가 외부 생산자를 정지하고 원 장부를 넘긴 뒤 호출한다. cleanup 사건은 이후 별도로 봉인한다. */
    fun finish(settlement: Settlement, sockets: S64cMiSockets? = null): Audit {
        val path = synchronized(lock) { fresh }
        val socket = sockets?.closeWindow(recorder, path).orEmpty()
        return synchronized(lock) {
            check(!finished && !cleaning && base != null)
            if (callbacks.get() != 0) bad("busy")
            if (lives.values.any { !it.closed } || allocations.keys.any { ended[it] != true } ||
                flows.values.any { it.captured == null || it.allocation == null || it.query != null && !it.entered } ||
                measures?.recorder?.all()?.any { it.zone == "api" && it.bodyEnd == null } == true) bad("residual")
            if (lives.values.any { it.fact.type != "BODY" && oCallbacks[it.job] != true }) bad("originalCallback")
            if (reservations.any { it.result == null && it.thrown == null }) bad("reserveExit")
            if (pubs.any { it.mark != null && !it.bound }) bad("publication")
            hit(SETTLED)
            val audit = Audit(counts(socket, settlement), resourceTypes.associateWith { type ->
                lives.values.count { it.inWindow && it.fact.type == type }
            })
            finished = true
            recorder.point(SETTLED, settlement)
            recorder.point(AUDIT_END, audit)
            if (callbacks.get() != 0) bad("busy")
            audit
        }
    }

    fun beginCleanup() = synchronized(lock) {
        check(!cleaning)
        cleaning = true
        recorder.point(CLEANUP)
    }
}
