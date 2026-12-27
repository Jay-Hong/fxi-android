package com.jay.fxi.budget

import com.jay.fxi.budget.S64cAssembly.field
import com.jay.fxi.budget.S64cI2Wire.Pending as Request
import com.jay.fxi.budget.S64cMiEvidence.*
import com.jay.fxi.budget.S64cMiEvidence.Kind.*
import com.jay.fxi.data.remote.DecodedTopicFrame
import com.jay.fxi.data.remote.KrxAttemptScope
import com.jay.fxi.data.remote.KrxAttemptSource
import com.jay.fxi.data.remote.KrxCommandAttempt
import com.jay.fxi.data.remote.KrxCommandAttemptBoundary
import com.jay.fxi.data.remote.KrxRetirementRecord
import com.jay.fxi.data.remote.KrxSubscriptionRetirement
import com.jay.fxi.data.remote.TopicCommandPurpose
import com.jay.fxi.data.remote.TopicSessionFence
import com.jay.fxi.data.remote.TopicSubscribeCommand
import com.jay.fxi.data.remote.dto.TopicSubscribeRequest
import com.jay.fxi.domain.model.TopicLeasePolicy
import com.jay.fxi.domain.model.TopicLeaseRegistry
import com.jay.fxi.domain.model.TopicRequestPolicy
import com.jay.fxi.domain.model.TopicSubscriptionSnapshot
import com.jay.fxi.domain.model.TopicSubscriptionStateStore
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.time.Duration
import kotlinx.coroutines.Job
import kotlinx.serialization.json.Json
import okhttp3.WebSocket

/** 제품의 register 값(ms)과 관측 시각(ns)을 구별한다. 모든 시각은 recorder의 원점에 상대적이다. */
internal class S64cMiCommands(private val f: S64cMiFixture) {
    private val rec = f.rec
    private val pins = f.pins
    private val sockets = f.sockets
    private val session: com.jay.fxi.data.remote.TopicSessionCoordinator get() = f.session
    private val topics = f.general + f.k
    val store: TopicSubscriptionStateStore get() = S64cAssembly.field(session, "store") as TopicSubscriptionStateStore
    class ClockRead(val at: Long, val ns: Long, val job: Job?, val thread: Thread,
        val frames: List<StackTraceElement>, val typed: Boolean?)
    class Encoding(val id: String, val op: String, val topics: List<String>, val job: Job?,
        val thread: Thread, val ns: Long, val register: ClockRead?)
    class Decoded(val client: WebSocket, val frame: DecodedTopicFrame, val ns: Long)
    class Attempt(val scope: KrxAttemptScope, val raw: KrxCommandAttempt, val owner: Job,
        val prepareNs: Long, val mark: S64cMiRecorder.Mark?) {
        lateinit var live: Any
        lateinit var transport: Any
        lateinit var wrapper: WebSocket
        lateinit var fence: TopicSessionFence
        lateinit var command: TopicSubscribeCommand
        lateinit var ticket: Any
        lateinit var cell: Any
        lateinit var capture: Any
        lateinit var origin: Origin
        lateinit var cmd: Command
        lateinit var typed: Encoding
        lateinit var probe: Encoding
        var sentNs: Long? = null
        @Volatile var completedNs: Long? = null
        @Volatile var normal = false
        @Volatile var ready = false
    }
    class FirstPath(val a: Attempt, val pending: Request, val order: Order,
        val frame: DecodedTopicFrame.Acknowledgement, val lease: String)
    class DiscardRead(val attempt: KrxCommandAttempt, val job: Job?, val ns: Long,
        val frames: List<StackTraceElement>) {
        var returnedNs: Long? = null
        var failed = false
    }
    class Sleep(val job: Job, val ns: Long, val duration: Duration)
    // 정상 Times 결속 전에 실패해도 원 FIRST별 timer와 시각은 보존한다.
    class Arm(val attempt: Attempt, val krx: Boolean, val timer: Sleep, val dueNs: Long)
    val arms = CopyOnWriteArrayList<Arm>()
    data class Times(val firstRegisterNs: Long, val firstSentNs: Long, val ackNs: Long,
        val doneNs: Long, val generalAppliedNs: Long, val krxAppliedNs: Long,
        val generalTimerNs: Long, val krxTimerNs: Long, val renewalDueNs: Long,
        val conservativeLimitNs: Long)
    private var originalTiming: Times? = null
    private var observedRenewalSentNs: Long? = null
    private var freshTiming: Times? = null
    private var observedAuditEndNs: Long? = null

    inner class TimingLedger {
        val original get() = originalTiming
        val renewalSentNs get() = observedRenewalSentNs
        val fresh get() = freshTiming
        val auditEndNs get() = observedAuditEndNs
        val marginNs get() = auditEndNs?.let { end -> fresh?.conservativeLimitNs?.minus(end) }
    }
    val timing = TimingLedger()
    val clocks = CopyOnWriteArrayList<ClockRead>()
    val encodings = CopyOnWriteArrayList<Encoding>()
    val attempts = CopyOnWriteArrayList<Attempt>()
    val discards = CopyOnWriteArrayList<DiscardRead>()
    val decoded = CopyOnWriteArrayList<Decoded>()
    val sleeps = CopyOnWriteArrayList<Sleep>()
    private val connects = CopyOnWriteArrayList<S64cMiRecorder.Mark>()
    private val retirements = linkedMapOf<KrxSubscriptionRetirement, KrxRetirementRecord>()
    val retirementReads = mutableListOf<Map<KrxSubscriptionRetirement, KrxRetirementRecord?>>()
    private val posts = mutableListOf<Post>()
    private val firsts = mutableListOf<First>()
    private val originalSends = mutableListOf<Attempt>()
    private var installed: ((KrxCommandAttemptBoundary) -> KrxCommandAttemptBoundary)? = null
    @Volatile private var target: KrxCommandAttempt? = null
    lateinit var first: FirstPath
        private set
    lateinit var original: Attempt
        private set
    lateinit var renewal: Renewal
        private set
    private var single: S64cI2Wire.MiPort.Single? = null
    val sendState get() = single?.state ?: Send.NOT_TRIED
    val sendAttempts get() = single?.attempts ?: 0
    val stopReason get() = single?.stopReason
    var preflight: Verdict? = null
        private set
    var firstProblem: String? = null
        private set
    var beforeFailure: String? = null
        private set

    fun connect() {
        if (!f.cleaning) connects += rec.mark(CONNECT, S64cCurrentCoroutine.job())
    }

    fun clock(at: Long, job: Job?, frames: Array<StackTraceElement>) {
        if (f.cleaning) return
        val ns = rec.nowNs()
        val typed = pins.register(frames)
        if (typed != null || frames.any { it.className == TopicSubscribeCommand::class.java.name ||
                it.methodName in setOf("admitsAnswer", "admitKrxAcknowledgement", "applyLeases", "onAcknowledged") }) {
            clocks += ClockRead(at, ns, job, Thread.currentThread(), frames.toList(), typed)
        }
    }

    fun sleep(job: Job, duration: Duration) {
        if (f.cleaning || duration.inWholeSeconds != 60L) return
        val timer = Sleep(job, rec.nowNs(), duration)
        sleeps += timer
        f.requireSerial()
        val live = field(session, "connection") ?: return
        val krx = field(live, "krxRenewalTimer") === job
        if (!krx && field(live, "renewalTimer") !== job) return
        val a = attempts.single { it.ready && it.raw.source == KrxAttemptSource.FIRST && it.live === live }
        check(arms.none { it.attempt === a && it.krx == krx })
        arms += Arm(a, krx, timer, Math.addExact(timer.ns, duration.inWholeNanoseconds))
    }

    fun encode(json: Json, request: TopicSubscribeRequest): String {
        val job = S64cCurrentCoroutine.job()
        val text = sockets.encode(request, job) { json.encodeToString(TopicSubscribeRequest.serializer(), it) }
        f.observe("encode") {
            val read = clocks.lastOrNull { it.job === job && it.typed != null }
            encodings += Encoding(request.requestId, request.type, request.topics.toList(), job,
                Thread.currentThread(), rec.nowNs(), read)
        }
        return text
    }

    fun install() {
        f.requireSerial()
        check(session.krxAttemptBoundaryDecorator == null && installed == null)
        installed = { delegate -> AttemptRecorder(delegate) }
        session.krxAttemptBoundaryDecorator = installed
        sockets.decoded = { client, frame -> decoded += Decoded(client, frame, rec.nowNs()) }
        sockets.cancelFact = { wire, job, frames ->
            f.requireSerial()
            observeRetirements()
            pins.path("cancel", frames)
            check(wire == renewal.order.wire)
            val a = original
            if (rec.site == Site.I1) pins.requireOwner(job, a.owner)
            val cell = if (rec.site == Site.I1) cell(a) else null
            val stack = f.scenario.cancelStack(f, job, frames)
            Cancel(wire, rec.ref(a.live), field(a.live, "ended") == true, stack, cell,
                if (rec.site == Site.I1) a.cmd else null)
        }
        sockets.delegated = { event ->
            f.observe("delegated") { observeRetirements() }
            f.scenario.delegated(f, event)
        }
    }

    fun restore() {
        val expected = installed ?: return
        check(session.krxAttemptBoundaryDecorator === expected)
        session.krxAttemptBoundaryDecorator = null
        sockets.cancelFact = null
        sockets.delegated = null
        sockets.decoded = null
    }

    private inner class AttemptRecorder(private val delegate: KrxCommandAttemptBoundary) : KrxCommandAttemptBoundary {
        override fun prepare(scope: KrxAttemptScope): KrxCommandAttempt? {
            val a = delegate.prepare(scope)
            f.observe("prepare") {
                checkNotNull(a)
                val job = checkNotNull(S64cCurrentCoroutine.job())
                val mark = if (a.source == KrxAttemptSource.RENEWAL) rec.mark(PREPARE, job) else null
                val at = Attempt(scope, a, job, rec.nowNs(), mark)
                attempts += at
                if (mark != null) {
                    check(target == null && firsts.size == 1 && timing.fresh == null)
                    target = a
                    sockets.expectTarget(a.requestId)
                }
            }
            return a
        }
        override fun beforeEncode(attempt: KrxCommandAttempt) = delegate.beforeEncode(attempt)
        override fun sent(attempt: KrxCommandAttempt) {
            delegate.sent(attempt)
            f.observe("sent") {
                val ns = rec.nowNs()
                val job = checkNotNull(S64cCurrentCoroutine.job())
                val mark = if (attempt === target) rec.mark(SENT, job) else null
                val a = attempts.single { it.raw === attempt }
                check(a.sentNs == null && job === a.owner)
                a.sentNs = ns
                bindSent(a)
                if (mark != null) {
                    originalSends += a
                    rec.bind(mark, a.cmd)
                    observedRenewalSentNs = ns
                } else {
                    check(attempt.source == KrxAttemptSource.FIRST)
                    job.invokeOnCompletion { failure ->
                        if (!f.cleaning) {
                            a.normal = failure == null && !job.isCancelled
                            a.completedNs = rec.nowNs()
                        }
                    }
                }
                a.ready = true
            }
        }
        override fun discard(attempt: KrxCommandAttempt) {
            val frames = Thread.currentThread().stackTrace
            var read: DiscardRead? = null
            f.observe("discard") {
                val job = S64cCurrentCoroutine.job()
                read = DiscardRead(attempt, job, rec.nowNs(), frames.toList()).also { discards += it }
                if (attempt === target) {
                    val mark = rec.mark(DISCARD, job)
                    observeRetirements()
                    val a = original
                    check(attempt === a.raw && field(a.command, "activeKrxAttempt") === attempt)
                    pins.requireOwner(job, a.owner)
                    val stack = pins.discard(frames)
                    // ②③에는 ①의 셀 증명이 없다. null은 관측 대상이 아님을 나타낸다.
                    rec.bind(mark, Discard(a.cmd, stack, if (rec.site == Site.I1) cell(a) else null))
                }
            }
            try { delegate.discard(attempt) } catch (t: Throwable) {
                read?.failed = true
                throw t
            }
            f.observe("discardReturn") {
                read?.returnedNs = rec.nowNs()
                if (attempt === target) {
                    val job = S64cCurrentCoroutine.job()
                    rec.point(DISCARDED, original.cmd, job)
                    pins.requireOwner(job, original.owner)
                    observeRetirements()
                }
            }
        }
    }

    private fun bindSent(a: Attempt) {
        f.requireSerial()
        val raw = a.raw
        val s = a.scope
        check(s.requestId == raw.requestId && s.source == raw.source && s.topics == topics)
        check(raw.topics == topics && raw.pendingAckTopics == topics && raw.manualTopics.isEmpty())
        check(raw.watched == s.watched && raw.watched == (if (a.mark == null) topics else emptySet<String>()))
        check(raw.marker.permitSeq == raw.stamp.permitSeq && raw.stamp.permitSeq > 0)
        check(s.read.admitted && s.read.marker === raw.marker && s.read.session == raw.stamp &&
            raw.krxUse != null && s.read.krxUse === raw.krxUse)
        a.live = checkNotNull(field(session, "connection"))
        a.transport = checkNotNull(field(a.live, "transport"))
        a.wrapper = field(a.transport, "socket") as WebSocket
        a.fence = field(a.live, "fence") as TopicSessionFence
        check(field(a.live, "generation") == raw.connectionGeneration && field(a.live, "ended") == false)
        check(field(a.live, "lifetime") === raw.generalLifetime && a.fence.grant == raw.generalLifetime.grant)
        check(field(session, "grantEpoch") == raw.grantEpoch && field(session, "krxSession") == raw.stamp)
        val running = checkNotNull((field(a.live, "commands") as Map<*, *>)[raw.commandId])
        val purpose = if (a.mark == null) TopicCommandPurpose.FIRST_DELIVERY else TopicCommandPurpose.LEASE_RENEWAL
        check(field(running, "purpose") == purpose && field(running, "krxSource") == raw.source)
        check(field(running, "job") === a.owner && a.owner.isActive)
        a.command = field(running, "command") as TopicSubscribeCommand
        check(field(a.command, "activeKrxAttempt") === raw && field(a.command, "store") === store)
        a.ticket = checkNotNull(field(a.command, "ticket"))
        check(field(store, "currentTicket") === a.ticket)
        a.cell = pins.beforeCell(a.command, s.read)
        check(field(a.cell, "element") == null)
        val pending = checkNotNull(field(a.live, "krxPending"))
        check(field(pending, "sent") == true && field(pending, "masked") == false)
        a.capture = checkNotNull(field(pending, "capture"))
        check(field(a.capture, "requestId") == raw.requestId && field(a.capture, "commandId") == raw.commandId &&
            field(a.capture, "connectionGeneration") == raw.connectionGeneration &&
            field(a.capture, "grantEpoch") == raw.grantEpoch && field(a.capture, "stamp") == raw.stamp &&
            field(a.capture, "use") == raw.krxUse)
        a.origin = Origin(rec.ref(a.live), raw.connectionGeneration, fence(a.fence),
            rec.grant(a.fence.grant), raw.grantEpoch, rec.stamp(raw.stamp), raw.stamp.permitSeq,
            rec.markerValue(raw.marker))
        a.cmd = Command(raw.commandId, rec.ref(a.command), rec.ref(raw), rec.ref(raw.marker),
            rec.ref(s.read), rec.ref(a.ticket), rec.ref(a.owner))
        val pair = encodings.filter { it.job === a.owner }
        val reads = clocks.filter { it.job === a.owner && it.typed != null }
        check(pair.size == 2 && reads.map { it.typed } == listOf(false, true))
        a.probe = pair.first()
        a.typed = pair.last()
        check(a.probe.id != raw.requestId && a.typed.id == raw.requestId && raw.requestId.isNotBlank())
        check(pair.all { it.op == "subscribe" && it.topics.size == topics.size && it.topics.toSet() == topics })
        check(pair.indices.all { i ->
            val r = reads[i]
            pair[i].register === r && r.thread === pair[i].thread && r.at >= 0 && r.ns <= pair[i].ns
        })
        check(a.probe.ns <= a.prepareNs && a.prepareNs <= reads.last().ns && a.typed.ns <= checkNotNull(a.sentNs))
        if (a.mark == null) {
            check(raw.consumePermit == raw.stamp.permitSeq)
            val n = connects.size
            check(n in 1..2 && n == attempts.count { it.raw.source == KrxAttemptSource.FIRST })
            rec.bind(connects.last(), a.origin)
        } else check(raw.consumePermit == null)
    }

    private fun fence(value: TopicSessionFence) = Fence(rec.uid(value.identity.uid), value.identity.authGeneration)

    fun cell(a: Attempt): Cell {
        f.requireSerial()
        check(pins.beforeCell(a.command, a.scope.read) === a.cell)
        val value = field(a.cell, "element")
        if (value == null) return Cell(rec.ref(a.cell), null, null, null, 0)
        check(value is TopicSubscriptionSnapshot)
        return Cell(rec.ref(a.cell), rec.ref(value), value.javaClass.simpleName, value.controlState.name,
            value.topics.values.count { it.confirmed })
    }

    fun active(a: Attempt) {
        f.requireSerial()
        val pending = checkNotNull(field(a.live, "krxPending"))
        val running = checkNotNull((field(a.live, "commands") as Map<*, *>)[a.raw.commandId])
        check(field(session, "connection") === a.live && field(a.live, "ended") == false &&
            field(a.transport, "socket") === a.wrapper && field(a.live, "controlOwner") == a.raw.commandId &&
            field(running, "job") === a.owner && field(running, "command") === a.command && a.owner.isActive &&
            field(a.command, "activeKrxAttempt") === a.raw && field(a.command, "ticket") === a.ticket &&
            field(store, "currentTicket") === a.ticket && field(pending, "capture") === a.capture &&
            field(pending, "sent") == true && field(pending, "masked") == false &&
            field(session, "grantEpoch") == a.origin.epoch && field(session, "krxSession") == a.raw.stamp)
    }

    private fun ms(value: Long) = Math.multiplyExact(value, 1_000_000L)
    private fun deadline(a: Attempt, p: Request): Long {
        val r = checkNotNull(a.typed.register)
        check(r.typed == true && r.job === a.owner && r.at <= p.at && a.typed.id == p.request.requestId)
        check(p.request.type == "subscribe" && p.request.topics == a.typed.topics)
        check(encodings.count { it.id == a.typed.id } == 1 && f.peer.all().none { it.request.requestId == a.probe.id })
        val ack = checkNotNull(TopicRequestPolicy.deadlinesFor(r.at)).ackByMillis
        check(ack > r.at && f.hooks.miClockFailure == null)
        return ms(ack)
    }

    fun pending(a: Attempt): Request? {
        val matches = f.peer.all().filter { it.request.requestId == a.raw.requestId }
        check(matches.size <= 1)
        return matches.singleOrNull()
    }

    /** 일반 응답은 결속한 두 FIRST에만 허용한다. 갱신이나 미확인 요청은 가져가지 않는다. */
    fun answerFirst(a: Attempt, p: Request) {
        f.requireSerial()
        check(a.ready && a.raw.source == KrxAttemptSource.FIRST && a.raw !== target && p === pending(a))
        active(a)
        check(rec.nowNs() < deadline(a, p))
        if (::first.isInitialized) check(a.live !== first.a.live && p.socket !== first.pending.socket)
        checkNotNull(sockets.answerAuto(p, false))
    }

    fun firstPath(a: Attempt, p: Request): FirstPath {
        f.requireSerial()
        val (wire, frame) = sockets.firstAck(p)
        check(a.raw.source == KrxAttemptSource.FIRST && rec.ref(a.wrapper) == wire.wrapper && pending(a) === p)
        val ack = frame.value
        check(ack.activeSubscriptions.size == topics.size && ack.activeSubscriptions.toSet() == ack.acceptedTopics.toSet())
        val lease = checkNotNull(ack.activeSubscriptions.single { it.topic == f.k }.leaseId)
        check(lease.isNotBlank() && ack.activeSubscriptions.all { it.leaseDurationSeconds == 240L })
        return FirstPath(a, p, Order(wire, a.typed.id, a.typed.op, a.typed.topics.toSet()), frame, lease)
    }

    fun feed(a: Attempt, p: Request, selected: Set<String>) {
        f.requireSerial()
        check(a.raw.source == KrxAttemptSource.FIRST && p === pending(a) && p.answered != null)
        check(field(session, "connection") === a.live && field(a.live, "ended") == false &&
            field(a.live, "generation") == a.origin.n && field(a.transport, "socket") === a.wrapper)
        for (topic in selected) {
            check(topic in topics)
            if (topic == f.k) check(field(a.live, "krxActive") === a.capture)
            else check(f.delivered(topic, a.origin.epoch))
            sockets.snapshot(p.socket, topic)
        }
    }

    suspend fun bindOriginal() {
        f.await { attempts.firstOrNull()?.ready == true }
        val a = attempts.single()
        f.await { pending(a) != null }
        val p = checkNotNull(pending(a))
        val wire = f.onRuntime {
            check(connects.size == 1 && f.peer.all().single() === p)
            sockets.bindOriginal(p).also {
                check(it.wrapper == rec.ref(a.wrapper))
                answerFirst(a, p)
            }
        }
        var heartbeat = Long.MIN_VALUE
        f.await {
            f.onRuntime {
                val active = field(a.live, "krxActive") === a.capture
                if (rec.nowNs() >= heartbeat) {
                    val allowed = f.general.filterTo(linkedSetOf()) { f.delivered(it, a.origin.epoch) }
                    if (active && allowed == f.general && allowed.all { store.snapshot.stateFor(it).receiveGeneration > 0 }) {
                        allowed += f.k
                    }
                    feed(a, p, allowed)
                    heartbeat = rec.nowNs() + 500_000_000L
                }
                active && field(session, "krxWsReceipt") === a.capture && a.completedNs != null &&
                    f.general.all { store.snapshot.stateFor(it).receiveGeneration > 0 } &&
                    f.sends.all().filter { it.zone == "api" }.all { it.bodyEnd != null }
            }
        }
        f.onRuntime {
            first = firstPath(a, p)
            check(first.order.wire == wire)
            originalTiming = times(first)
            val fact = First(first.order, a.origin, first.lease)
            firsts += fact
            rec.point(FIRST, fact)
        }
    }

    suspend fun bindRenewal() {
        val b = first.a
        var heartbeat = rec.nowNs()
        f.await {
            f.onRuntime {
                if (rec.nowNs() >= heartbeat && target == null) {
                    feed(b, first.pending, topics)
                    heartbeat = rec.nowNs() + 500_000_000L
                }
                val a = attempts.singleOrNull { it.raw === target }
                a != null && a.ready && pending(a) != null
            }
        }
        f.onRuntime {
            val a = attempts.single { it.raw === target }
            original = a
            active(a)
            val p = checkNotNull(pending(a))
            check(attempts.size == 2 && f.peer.all().size == 2 && p.socket === first.pending.socket)
            check(a.live === b.live && a.wrapper === b.wrapper && a.transport === b.transport && a.fence === b.fence &&
                a.origin == b.origin && a.raw.marker == b.raw.marker && a.raw.stamp == b.raw.stamp &&
                a.raw.requestId != b.raw.requestId && a.owner !== b.owner && a.command !== b.command)
            check(field(a.live, "krxActive") === b.capture && field(session, "krxWsReceipt") === b.capture)
            check(sockets.closings().isEmpty() && field(a.transport, "cancelRequested") == false &&
                field(a.transport, "terminalObserved") == false && field(a.transport, "closeRequested") == false &&
                field(a.transport, "pendingClose") == null)
            val limit = deadline(a, p)
            check(rec.nowNs() < limit && a.typed.ns >= checkNotNull(timing.original).conservativeLimitNs)
            renewal = Renewal(Order(first.order.wire, a.typed.id, a.typed.op, topics), a.origin, a.cmd,
                rec.ref(a.scope.read), TopicCommandPurpose.LEASE_RENEWAL.name, a.raw.source.name, limit)
            rec.bind(checkNotNull(a.mark), renewal)
            f.audit.original(renewal, a.fence.grant)
            val handle = sockets.bindTarget(p, renewal)
            single = handle
            f.audit.watchCommand(a.cmd, a.owner)
            val ack = handle.prepare()
            check(ack.accepted == f.general && ack.leases[f.k] == first.lease &&
                ack.rejected == mapOf(f.k to "krx_entitlement_required"))
            observeRetirements()
            check(retirements.isEmpty())
        }
    }

    /** 두 registry의 실제 만료 시각에서 적용 기준을 복원하고, 두 상대 timer의 sleep 위임과 대조한다. */
    private fun times(path: FirstPath): Times {
        f.requireSerial()
        val a = path.a
        val live = a.live
        check(a.normal && a.owner.isCompleted && !a.owner.isCancelled)
        check(field(session, "connection") === live && field(live, "ended") == false &&
            field(live, "krxActive") === a.capture && field(session, "krxWsReceipt") === a.capture &&
            field(live, "renewalScope") == topics && field(live, "krxRenewalScope") == setOf(f.k))
        val frame = decoded.single { it.frame === path.frame }
        check(frame.client === a.wrapper && frame.ns < deadline(a, path.pending))
        val sent = checkNotNull(a.sentNs)
        val done = checkNotNull(a.completedNs)
        val register = ms(checkNotNull(a.typed.register).at)
        check(register <= sent && sent <= frame.ns && frame.ns <= done)
        val leases = path.frame.value.activeSubscriptions.associateBy { it.topic }
        fun applied(name: String, expected: Set<String>): Long {
            val held = (field(live, name) as TopicLeaseRegistry).held
            check(held.keys == expected && held.all { (t, g) -> g.leaseId == leases.getValue(t).leaseId })
            val at = Math.subtractExact(held.values.map { it.expiresAtMillis }.distinct().single(), 240_000L)
            check(at >= frame.ns / 1_000_000L && at >= checkNotNull(a.typed.register).at)
            return ms(at)
        }
        val g = applied("leases", f.general)
        val k = applied("krxLeases", setOf(f.k))
        val delay = checkNotNull(TopicLeasePolicy.renewAfter(leases.values.map { checkNotNull(it.leaseDurationSeconds) }, 0L))
        check(delay.inWholeNanoseconds == 60_000_000_000L)
        fun timer(name: String, appliedNs: Long): Long {
            val job = field(live, name) as Job
            val sleep = sleeps.single { it.job === job }
            check(job.isActive && sleep.duration == delay && sleep.ns >= appliedNs)
            val arm = arms.single { it.attempt === a && it.krx == (name == "krxRenewalTimer") }
            check(arm.timer === sleep)
            return arm.dueNs
        }
        val gt = timer("renewalTimer", g)
        val kt = timer("krxRenewalTimer", k)
        // ms 절삭과 dispatcher 지연을 포함해 더 보수적인 적용 기준도 넘지 않는다.
        val due = minOf(gt, kt)
        val limit = minOf(due, Math.addExact(minOf(g, k), delay.inWholeNanoseconds))
        check(done < limit)
        return Times(register, sent, frame.ns, done, g, k, gt, kt, due, limit)
    }

    fun recordFresh(path: FirstPath) {
        f.requireSerial()
        check(timing.fresh == null && attempts.size == 3 && connects.size == 2)
        check(path.a === attempts.last() && path.a.live !== first.a.live && path.pending.socket !== first.pending.socket)
        check(path.frame !== first.frame && path.frame.value !== first.frame.value)
        val actual = firstPath(path.a, path.pending)
        check(path.order == actual.order && path.frame === actual.frame && path.lease == actual.lease)
        freshTiming = times(path)
    }

    fun checkWindow(endNs: Long) {
        val due = checkNotNull(timing.fresh).conservativeLimitNs
        if (endNs >= due) {
            rec.problem("TIME/nextRenewal")
            error("TIME/nextRenewal")
        }
        check(f.hooks.miClockFailure == null && attempts.size == 3 && f.peer.all().size == 3)
        check(checkNotNull(timing.renewalSentNs) >= checkNotNull(timing.original).conservativeLimitNs)
    }

    fun recordAuditEnd() {
        val end = rec.prefix().events.single { it.kind == AUDIT_END }.ns
        observedAuditEndNs = end
        checkWindow(end)
    }

    /** PRE·RECHECK 및 미결속 mark 해소 뒤 호출한다. 같은 실물 전제는 Wire 안에서도 다시 읽는다. */
    fun sendOnce(gate: S64cI2Measures.BodyGate?, verify: () -> Boolean): Send {
        val handle = checkNotNull(single)
        check(preflight == null && handle.attempts == 0)
        val t0 = rec.prefix().events.single { it.kind == T0 }.ns
        val limit = if (rec.site == Site.I1) renewal.ackByNs else
            minOf(renewal.ackByNs, Math.addExact(t0, 1_800_000_000L))
        firstProblem = rec.problems().firstOrNull()
        val v = rec.preflight()
        preflight = v
        check(firstProblem == null && v.notTried() && f.hooks.miClockFailure == null)
        check((gate == null) == (rec.site == Site.I1) && rec.nowNs() < limit)
        if (gate != null) check(gate.query === f.bodyQuery && f.m.bodies().single() === gate)
        val result = handle.sendOnce(limit, { gate?.let { f.audit.gateState(it) } }) {
            try {
                check(verify())
                check(f.hooks.miClockFailure == null && f.failure == null && !f.cleaning)
                true
            } catch (failure: Throwable) {
                beforeFailure = failure.javaClass.name
                f.noteFailure("beforeCall", failure)
                false
            }
        }
        check(result != Send.NOT_TRIED && result != Send.IN_PROGRESS && handle.attempts == 1)
        return result
    }

    /** trigger를 직접 기록하는 세 경계가 호출한다. RETIRE의 하한을 CANCEL로 늦추지 않는다. */
    private var trigger: Event? = null
    fun trigger(kind: Kind, fact: Fact, job: Job?): Event {
        f.requireSerial()
        check(trigger == null && kind == when (rec.site) {
            Site.I1 -> ADMISSION
            Site.I2 -> RESUME
            Site.I3 -> ACCESS
        })
        if (kind == ADMISSION) pins.requireOwner(job, original.owner)
        observeRetirements()
        return rec.point(kind, fact, job).also { trigger = it }
    }

    fun observeRetirements() {
        f.requireSerial()
        val all = session.krxRetirementRecords
        retirementReads += all
        check(retirements.all { (key, old) -> all[key] == old })
        for ((key, result) in all) {
            if (result == null) {
                rec.problem("WIRE/retirementOpen")
                continue
            }
            if (key !in retirements) {
                retirements[key] = result
                val fact = Retirement(key.requestId, key.leaseId, result.wire.name, result.disposition.name)
                checkNotNull(rec.pointOnce(rec.header.run to key, RETIRE, fact))
                if (trigger == null) rec.problem("WIRE/retirementEarly")
                val expected = key.connectionGeneration == first.a.origin.n &&
                    (key.requestId == first.order.id && key.leaseId == first.lease ||
                        key.requestId == target?.requestId && key.leaseId == null)
                if (!expected || fact.wire != "SKIPPED_CLOSED" || fact.disposition != "LOCAL_CONNECTION_ENDED")
                    rec.problem("WIRE/retirementUnexpected")
            }
        }
    }

    suspend fun readCommandEnd() {
        val a = original
        a.owner.join()
        f.onRuntime {
            observeRetirements()
            f.audit.commandState(a.owner)
            observeRetirements()
            val live = a.live
            val w = a.transport
            val lost = field(session, "identityLostFor") as TopicSessionFence?
            val refused = field(session, "refusedFor") as TopicSessionFence?
            val post = Post(rec.ref(live), field(session, "connection")?.let(rec::ref),
                field(live, "ended") == true, (field(w, "stage") as Enum<*>).name,
                field(w, "cancelRequested") == true, field(w, "socket")?.let(rec::ref),
                if (rec.site == Site.I1) cell(a) else null, lost?.let(::fence), refused?.let(::fence),
                field(a.command, "ticket")?.let(rec::ref), field(store, "currentTicket")?.let(rec::ref))
            posts += post
            rec.point(POST, post)
            check(field(a.command, "activeKrxAttempt") == null && field(w, "closeRequested") == false &&
                field(w, "pendingClose") == null)
            if (rec.site == Site.I1) check(lost == a.fence && refused == null &&
                field(a.command, "ticket") === a.ticket && post.requested == null)
            observeRetirements()
        }
    }

    fun counts(): Map<Kind, Int> {
        f.requireSerial()
        check(trigger != null && retirements.size == 2 && retirementReads.last().size == 2)
        check(session.krxAttemptBoundaryDecorator === installed && installed != null)
        val old = discards.filter { it.attempt === original.raw }
        return mapOf(CONNECT to connects.size, FIRST to firsts.size,
            PREPARE to attempts.count { it.mark != null }, SENT to originalSends.size,
            DISCARD to old.size, DISCARDED to old.count { it.returnedNs != null && !it.failed },
            POST to posts.size, RETIRE to retirements.size)
    }
}
