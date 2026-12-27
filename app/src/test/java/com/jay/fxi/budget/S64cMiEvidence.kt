package com.jay.fxi.budget

import com.jay.fxi.budget.S64cMiEvidence.*
import com.jay.fxi.budget.S64cMiEvidence.Kind.*
import com.jay.fxi.budget.S64cMiEvidence.Phase.*

/** 한 실행의 봉인된 기록. 객체 참조 번호는 실행 안에서만 유효한 양수다. */
internal data class S64cMiEvidence(val site: Site, val header: Header, val events: List<Event>) {
    enum class Site { I1, I2, I3 }
    enum class Status { PASS, FAIL, UNVERIFIED }
    enum class Send { NOT_TRIED, IN_PROGRESS, TRUE, FALSE, THROW }
    enum class Current { INFERRED_NULL }
    enum class Pin { LOAD_SHA, LINES, CALL_SITES, LAMBDA_BRIDGE, CAPTURE, CHANNEL_LAYOUT,
        CHANNEL_CONTROL, FIFO, SINGLE_CONSUMER, SERIAL_HANDLE, NO_BYPASS, SINGLE_WRITER, MONOTONE_N, END_IRREVERSIBLE }
    data class Header(val run: Int, val lineTable: String, val holdTime: String, val audit2_3: String,
        val pins: Set<Pin>, val general: Set<String>, val k: String)
    data class Verdict(val status: Status, val duty: String?, val code: String?, val seq: Int?,
        val attempts: Int, val send: Send, val cleanup: Phase?, val current: Current? = null)
    enum class Phase { POINT, ENTER, RETURN, THROW }
    enum class Kind(val phase: Phase = POINT) {
        FACTORY(RETURN), CALLBACK(ENTER), FIRST, PREPARE(RETURN), ENCODE(RETURN), CLIENT_SEND(RETURN),
        PENDING, SENT(RETURN), DETACH, JOB_WATCH, BASE, T0, NOTIFY(ENTER), NOTIFIED(RETURN),
        SEND(ENTER), SENT_TRUE(RETURN), SENT_FALSE(RETURN), SEND_THROW(THROW), ANSWERED,
        RECEIVE(ENTER), DECODE(RETURN), LISTENER_DONE(RETURN), WIRE_ERROR, UNSUBSCRIBE, UNANSWERED,
        CELL_SENT, CELL_BEFORE, ADMISSION, CANCEL(ENTER), DELEGATE(ENTER), DELEGATED(RETURN),
        DISCARD(ENTER), DISCARDED(RETURN), JOB_DONE, JOB_STATE, POST, RETIRE, CLIENT_TERM, SERVER_TERM,
        TAB_ARM, TAB_REQUEST(ENTER), TAB_WAIT, TAB_RETURN(RETURN), FOCUS, USER_END, PULL(ENTER),
        ISSUER(RETURN), ACCESS, REVISED, COMPETING, PARK, PRE, RECHECK, QUEUED, AFTER_SIGNAL,
        RESUME, AT_CANCEL, IDLE, FOREGROUND(ENTER), FOLLOW, LOOP_FAULT,
        QUERY(ENTER), FETCH(ENTER), IO(ENTER), EXCHANGE, BODY_READ_ENTER(ENTER), DRIVER_SEEN,
        SIGNAL(ENTER), SIGNAL_RETURN(RETURN), RELEASE, BODY_END(RETURN), TIMEOUT,
        RESERVE2(ENTER), RESERVE3(ENTER), RESERVED(RETURN), RESERVE_THROW(THROW), PROCESS, ABANDON,
        HANDOVER, APPLY_ACK, COMMAND_FINISHED, ON_ACK, RECHECK_ARM, PUBLICATION, VIEW,
        RESOURCE, COMPLETED, CONNECT, PREMIUM, GENERAL_BASE, GENERAL_RX, CAPTURE, RECEIPT, SETTLED, AUDIT_END,
        CLEANUP(ENTER), CLEANED(RETURN), CLEANUP_THROW(THROW)
    }
    interface Fact
    data class Event(val seq: Int, val ns: Long, val kind: Kind, val run: Int, val thread: Int,
        val job: Int?, val data: Fact? = null, val phase: Phase = kind.phase,
        val jobClass: String? = null, val uContJob: Int? = null, val gateAtSend: Gate? = null)
    data class Ref(val id: Int) : Fact
    data class Fence(val uid: Int, val g: Long) : Fact
    data class Wire(val wrapper: Int, val delegate: Int, val server: Int) : Fact
    data class Order(val wire: Wire, val id: String, val operation: String, val topics: Set<String>) : Fact
    data class Origin(val live: Int, val n: Long, val fence: Fence, val grant: Int, val epoch: Long,
        val stamp: Int, val permit: Long, val markerValue: Int) : Fact
    data class First(val order: Order, val origin: Origin, val lease: String) : Fact
    data class Command(val id: Long, val command: Int, val attempt: Int, val marker: Int,
        val admission: Int, val ticket: Int, val owner: Int) : Fact
    data class Renewal(val order: Order, val origin: Origin, val cmd: Command, val scopeRead: Int,
        val purpose: String, val source: String, val ackByNs: Long) : Fact
    data class Pending(val order: Order, val pending: Int) : Fact
    data class Ack(val pending: Pending, val digest: String, val accepted: Set<String>,
        val rejected: Map<String, String>, val leases: Map<String, String>) : Fact
    data class Text(val wire: Wire, val id: String, val digest: String, val call: Int) : Fact
    data class Frame(val text: Text, val frame: Int, val value: Int, val ack: Ack) : Fact
    data class Cell(val ref: Int, val element: Int?, val type: String?, val control: String?, val confirmed: Int) : Fact
    data class Admission(val cmd: Command, val value: Int, val currentLive: Int?, val refused: Fence?,
        val lost: Fence?, val active: Boolean, val stack: List<String>, val observedFence: Fence?) : Fact
    data class Cancel(val wire: Wire, val live: Int, val ended: Boolean, val stack: List<String>,
        val cell: Cell? = null, val cmd: Command? = null) : Fact
    data class Discard(val cmd: Command, val stack: List<String>, val cell: Cell?) : Fact
    data class Post(val live: Int, val connection: Int?, val ended: Boolean, val stage: String,
        val cancelRequested: Boolean, val socket: Int?, val cell: Cell? = null, val lost: Fence? = null,
        val refused: Fence? = null, val ticket: Int? = null, val requested: Int? = null) : Fact
    data class JobState(val completed: Boolean, val cancelled: Boolean) : Fact
    data class Retirement(val id: String, val lease: String?, val wire: String, val disposition: String) : Fact
    data class Terminal(val endpoint: Int, val callback: String, val detail: String) : Fact
    data class Tab(val call: Int, val fence: Fence, val tab: String, val releasedBy: Int?) : Fact
    data class UserEnd(val binding: Int, val reason: String, val serial: Long, val value: Int) : Fact
    data class Delivery(val pull: Int, val revision: Long, val end: UserEnd, val fence: Fence?,
        val senders: Long?, val fenceRef: Int? = null, val allowed: Boolean? = null, val origin: String? = null) : Fact
    data class Loop(val job: Int, val inputs: Int, val runnable: Int, val waitIndex: Long) : Fact
    data class Slot(val index: Long, val segment: Int, val offset: Int, val element: Int, val type: String,
        val state: String, val fenceRef: Int? = null, val allowed: Boolean? = null, val origin: String? = null,
        val n: Long? = null, val frame: Int? = null, val value: Int? = null)
    data class Queue(val loop: Loop, val receivers: Long, val senders: Long, val closed: Int,
        val slots: List<Slot>, val live: Int, val ended: Boolean, val connection: Int?)
    data class Reads(val before: Queue, val after: Queue) : Fact
    data class Tail(val senders: Long, val starts: Int, val sinks: Int, val inflight: Int) : Fact
    data class Actor(val loop: Loop, val receivers: Long, val active: Boolean, val stopped: Boolean,
        val foreground: Boolean, val ended: Boolean, val connection: Int?) : Fact
    data class Binding(val pac: Int, val id: Int, val epoch: Long, val probe: Long, val fence: Fence)
    data class Query(val ref: Int, val order: Long, val binding: Binding, val origin: String, val mode: String) : Fact
    data class Link(val query: Int, val fetch: Int, val io: Int, val exchange: Int, val gate: Int, val tag: Fence) : Fact
    data class Gate(val ref: Int, val alive: Boolean, val timedOut: Boolean, val released: Boolean) : Fact
    data class Ledger(val latest: Long?, val pending: Set<Long>)
    data class View(val old: Ledger, val fresh: Ledger?, val key: Int?, val phase: String, val permit: Long,
        val rejected: Long, val withheld: Int?, val reopen: Int?, val binding: Int) : Fact
    data class Base(val binding: Binding, val revision: Long, val userEnd: Long, val order: Long,
        val fenceRef: Int, val view: View, val received: Map<String, Long>) : Fact
    data class Publication(val binding: Binding, val query: Int?, val reason: String, val marker: Int?, val ack: Int?) : Fact
    data class Effect(val grant: Int?, val marker: Int?, val order: Long?, val reservation: Int?) : Fact
    data class Resource(val type: String, val ref: Int, val job: Int?) : Fact
    data class GeneralBase(val live: Int, val received: Map<String, Long>) : Fact
    data class Rx(val live: Int, val topic: String, val generation: Long) : Fact
    data class Capture(val origin: Origin, val active: Int, val receipt: Int?, val sessionStamp: Int,
        val sessionEpoch: Long, val marker: Int, val requestId: String, val ack: Int) : Fact
    data class Settlement(val binding: Binding, val premium: String, val capture: Capture, val view: View,
        val owed: Int?, val registered: Int, val inFlight: Set<Long>, val restIssues: Int, val unissued: Int,
        val out: Int, val bootstrapOwed: Int?, val permitOwed: Int?, val staged: Int?, val ladderActive: Boolean) : Fact
    data class Audit(val counts: Map<Kind, Int>, val resources: Map<String, Int>) : Fact

    fun read(): Verdict = S64cMiReader(this).read()
}

private class S64cMiReader(input: S64cMiEvidence) {
    private val site = input.site
    private val h = input.header
    private val events = input.events
    private val groups = events.groupBy { it.kind }
    private fun all(k: Kind) = groups[k].orEmpty()
    private fun select(vararg kinds: Kind) = events.filter { it.kind in kinds }
    private val sends = all(SEND)
    private val exits = select(SENT_TRUE, SENT_FALSE, SEND_THROW)
    private val clean = select(CLEANED, CLEANUP_THROW).singleOrNull()
    private val cleanupPhase = clean?.takeIf { end ->
        val enter = all(CLEANUP).singleOrNull()
        enter != null && enter.seq < end.seq && enter.phase == ENTER && end == events.lastOrNull() &&
            end.phase == end.kind.phase && enter.run == h.run && end.run == h.run
    }?.phase
    private val send = when {
        sends.isEmpty() -> Send.NOT_TRIED
        else -> when (exits.firstOrNull { it.seq > sends.first().seq }?.kind) {
            SENT_TRUE -> Send.TRUE
            SENT_FALSE -> Send.FALSE
            SEND_THROW -> Send.THROW
            else -> Send.IN_PROGRESS
        }
    }
    private class Stop(val code: String, val at: Int?, val status: Status) : RuntimeException()
    private fun stop(code: String, at: Event?, status: Status = Status.UNVERIFIED): Nothing =
        throw Stop(code, at?.seq ?: events.lastOrNull()?.seq, status)
    private fun need(ok: Boolean, code: String, at: Event?) { if (!ok) stop(code, at) }
    private fun duty(ok: Boolean, code: String, at: Event?) { if (!ok) stop(code, at, Status.FAIL) }
    private fun one(k: Kind, code: String = "TRACE/$k"): Event =
        all(k).singleOrNull() ?: stop(code, all(k).getOrNull(1))
    private inline fun <reified T : Fact> Event.fact(code: String = "TRACE/$kind"): T =
        data as? T ?: stop(code, this)
    private fun chain(code: String, vararg steps: Event) {
        for (i in 1 until steps.size) need(steps[i - 1].seq < steps[i].seq, code, steps[i])
    }
    private lateinit var r: Renewal
    private lateinit var first: First
    private lateinit var base: Base
    private lateinit var t0: Event
    private lateinit var start: Event
    private lateinit var finish: Event
    private lateinit var next: Fence
    private lateinit var pending: Pending
    private val old get() = r.origin
    private val cmd get() = r.cmd
    private val wire get() = r.order.wire

    fun read(): Verdict = try {
        verify()
        Verdict(Status.PASS, null, null, null, sends.size, send, cleanupPhase,
            if (site == Site.I2) Current.INFERRED_NULL else null)
    } catch (s: Stop) {
        val owner = if (s.code.startsWith("contract(")) "MI-B-I1" else s.code.substringBefore('/')
        Verdict(s.status, owner, s.code, s.at, sends.size, send, cleanupPhase)
    }

    private fun verify() {
        val anchor = events.firstOrNull()
        need(h.run > 0 && events.isNotEmpty(), "TRACE/run", anchor)
        for ((i, e) in events.withIndex()) {
            need(e.run == h.run && e.seq == i + 1 && e.thread > 0 && (e.job == null || e.job > 0) &&
                e.phase == e.kind.phase && e.ns >= 0 && (i == 0 || e.ns >= events[i - 1].ns), "TRACE/order", e)
        }
        need(h.lineTable == "OFFLINE_REVIEWED" && h.pins.containsAll(listOf(Pin.LOAD_SHA, Pin.LINES,
            Pin.CALL_SITES, Pin.LAMBDA_BRIDGE, Pin.CAPTURE)), "HEADER/lines", anchor)
        need(h.holdTime == "BODY_READ_ENTER" || site == Site.I1 && h.holdTime == "NA", "HEADER/hold", anchor)
        need(h.audit2_3 == "IMPLEMENTED", "AUDIT/missing", anchor)
        join()
        if (site == Site.I2) need(Pin.CHANNEL_LAYOUT in h.pins && Pin.CHANNEL_CONTROL in h.pins,
            "QUEUE/invariant", anchor)
        val pre = if (site == Site.I2) preflight() else null
        val frame = sendAndReceive()
        when (site) {
            Site.I1 -> admission(frame ?: stop("ACK/decode", finish))
            Site.I2, Site.I3 -> {
                hold()
                val cancel = withdrawal()
                if (site == Site.I2) queue(pre ?: stop("QUEUE/pre", start), frame ?: stop("ACK/decode", finish), cancel)
                else terminals(cancel)
            }
        }
        need(one(NOTIFY).data == next && one(NOTIFIED).data == next, "JOIN/fence", one(NOTIFY))
        chain("JOIN/order", t0, one(NOTIFY), one(NOTIFIED), one(SETTLED))
        completion()
        need(all(COMPETING).isEmpty() && all(LOOP_FAULT).isEmpty(), "END/competition",
            select(COMPETING, LOOP_FAULT).firstOrNull())
        audit(frame)
        val cleanup = one(CLEANUP, "CLEANUP/missing")
        chain("CLEANUP/order", one(AUDIT_END), cleanup)
        need(clean != null && clean == events.last() && clean.seq > cleanup.seq, "CLEANUP/missing", cleanup)
        duty(clean?.kind == CLEANED, "CLEANUP/failed", clean)
    }

    private fun join() {
        first = one(FIRST).fact()
        r = one(PREPARE).fact()
        base = one(BASE).fact()
        t0 = one(T0)
        next = t0.fact()
        pending = one(PENDING).fact()
        val f = first.order
        val sent = one(SENT)
        val actual = one(ENCODE).fact<Renewal>()
        val client = one(CLIENT_SEND).fact<Order>()
        val orders = listOf(r.order, actual.order, client, pending.order)
        need(listOf(wire.wrapper, wire.delegate, wire.server).all { it > 0 } && wire.wrapper != wire.delegate &&
            wire == f.wire && one(FACTORY).data == wire && one(CALLBACK).data == wire &&
            orders.all { it.wire == wire }, "JOIN/wire", one(PENDING))
        need(f.id.isNotBlank() && r.order.id.isNotBlank() && f.id != r.order.id &&
            orders.all { it.id == r.order.id }, "JOIN/requestId", one(PENDING))
        need(h.general.isNotEmpty() && h.k.isNotBlank() && h.k !in h.general && first.lease.isNotBlank() &&
            (orders + f).all { it.operation == "subscribe" && it.topics == h.general + h.k } &&
            r.purpose == "LEASE_RENEWAL" && r.source == "RENEWAL", "JOIN/request", one(PREPARE))
        need(old == first.origin && old == actual.origin && old.n > 0 && old.epoch > 0 && old.permit > 0 &&
            listOf(old.live, old.grant, old.stamp, old.markerValue, old.fence.uid).all { it > 0 }, "JOIN/origin", one(PREPARE))
        need(cmd.marker > 0 && actual.cmd.marker == cmd.marker && r.scopeRead == cmd.admission &&
            actual.scopeRead == cmd.admission, "JOIN/marker", one(ENCODE))
        need(cmd.id > 0 && listOf(cmd.command, cmd.attempt, cmd.admission, cmd.ticket, cmd.owner).all { it > 0 } &&
            actual == r && sent.data == cmd, "JOIN/command", sent)
        need(one(JOB_WATCH).job == cmd.owner && sent.job == cmd.owner, "JOIN/job", one(JOB_WATCH))
        need(pending.pending > 0 && one(DETACH).data == pending, "JOIN/pending", one(DETACH))
        need(old.fence.g in 0L until Long.MAX_VALUE && next == old.fence.copy(g = old.fence.g + 1) &&
            base.binding.fence == old.fence && base.fenceRef > 0, "JOIN/fence", t0)
        chain("JOIN/order", one(FACTORY), one(FIRST), one(PREPARE), one(ENCODE), one(CLIENT_SEND), sent, one(BASE), t0)
        chain("JOIN/order", one(CALLBACK), one(FIRST), one(PENDING), one(DETACH), t0)
        chain("JOIN/order", one(ENCODE), one(PENDING))
        chain("JOIN/order", one(JOB_WATCH), t0)
    }

    private fun sendAndReceive(): Frame? {
        duty(sends.size <= 1 && exits.size <= 1, "SEND/duplicate", sends.getOrNull(1) ?: exits.getOrNull(1))
        start = one(SEND, "SEND/notTried")
        finish = exits.singleOrNull() ?: stop("SEND/inProgress", start)
        chain("SEND/order", t0, start, finish)
        val ack = start.fact<Ack>()
        need(ack.pending == pending && finish.data == pending && start.thread == finish.thread &&
            ack.digest.isNotBlank() && ack.accepted == h.general && ack.rejected == mapOf(h.k to "krx_entitlement_required") &&
            ack.leases.keys == r.order.topics && ack.leases[h.k] == first.lease &&
            ack.leases.values.none { it.isBlank() }, "SEND/payload", start)
        need(finish.ns < r.ackByNs, "TIME/ack", finish)
        if (site == Site.I3) {
            need(send == Send.FALSE, if (send == Send.THROW) "I3/throw" else "I3/true", finish)
            need(all(ANSWERED).isEmpty(), "I3/answered", all(ANSWERED).firstOrNull())
            need(all(RECEIVE).isEmpty(), "I3/receive", all(RECEIVE).firstOrNull())
            need(all(DECODE).isEmpty() && all(LISTENER_DONE).isEmpty() && all(QUEUED).isEmpty(),
                "I3/decode", select(DECODE, LISTENER_DONE, QUEUED).firstOrNull())
            return null
        }
        need(send == Send.TRUE && one(ANSWERED).data == pending, "SEND/result", finish)
        chain("SEND/order", finish, one(ANSWERED))
        val rx = one(RECEIVE, "ACK/receive")
        val decode = one(DECODE, "ACK/decode")
        val text = rx.fact<Text>()
        val frame = decode.fact<Frame>()
        need(text.wire == wire && text.id == r.order.id && text.digest == ack.digest && text.call > 0 &&
            frame.text == text && frame.ack == ack && frame.frame > 0 && frame.value > 0 &&
            one(LISTENER_DONE).data == text && rx.thread == decode.thread && rx.thread == one(LISTENER_DONE).thread,
            "ACK/binding", decode)
        chain("ACK/order", start, rx, decode, one(LISTENER_DONE))
        return frame
    }

    private fun bound(e: Event) = e.job == cmd.owner || (e.job != null &&
        e.jobClass == "kotlinx.coroutines.TimeoutCoroutine" && e.uContJob == cmd.owner)
    private fun delegate(c: Event): Event {
        val enter = one(DELEGATE)
        val exit = one(DELEGATED)
        val x = c.fact<Cancel>()
        need(x.wire == wire && x.live == old.live && x.ended && enter.data == wire && exit.data == wire &&
            c.thread == enter.thread && c.thread == exit.thread, "END/delegate", c)
        chain("END/order", t0, c, enter, exit)
        return exit
    }

    private fun admission(frame: Frame) {
        val e = one(ADMISSION, "I1/admission")
        val a = e.fact<Admission>("I1/admission")
        val common = listOf("admitsAnswer", "L3718", "admit", "settle", "drive")
        need(e.seq > one(DECODE).seq && e.ns < r.ackByNs && a.cmd == cmd && a.value == frame.value && bound(e) &&
            a.currentLive == old.live && a.refused == null && a.lost == null && a.active &&
            a.stack.drop(1) == common && a.stack.first() in listOf("liveFence2516", "authority2548"),
            "I1/admission", e)
        // 두 위임은 모두 current와 latch 검사 뒤에 있다. authority 위임에 도달하면 guard 우회가 확인된다.
        duty(a.stack.first() == "liveFence2516", "contract(MI-B-I1):admitsAnswer/IDENTITY_LOST", e)
        need(a.observedFence == next, "I1/fence", e)
        val c = one(CANCEL, "I1/cancel")
        val x = c.fact<Cancel>()
        need(c.thread == e.thread && bound(c) && x.cmd == cmd && c.ns < r.ackByNs &&
            x.stack == listOf("X.cancel", "W.cancel", "end", "retireIdentity", "enforceLiveIdentity") + common,
            "I1/cancel", c)
        val d = one(DISCARD, "I1/unwind")
        val post = one(POST).fact<Post>()
        val initial = one(CELL_SENT).fact<Cell>()
        val snapshot = d.fact<Discard>().cell
        need(initial.ref > 0 && initial.element == null && initial == one(CELL_BEFORE).data && initial == x.cell &&
            snapshot != null && snapshot.ref == initial.ref && (snapshot.element ?: 0) > 0 &&
            snapshot.type == "TopicSubscriptionSnapshot" && snapshot.control == "IDLE" &&
            snapshot.confirmed == 0 && post.cell == snapshot, "I1/cell", d)
        need(post.lost == old.fence && post.refused == null && post.ticket == cmd.ticket &&
            post.requested == null, "I1/post", one(POST))
        chain("I1/order", one(SENT), one(CELL_SENT), t0, one(CELL_BEFORE), start)
        chain("I1/order", e, c, delegate(c), d, one(DISCARDED, "I1/unwind"), one(JOB_DONE, "JOB/done"),
            one(JOB_STATE, "JOB/state"), one(POST), one(NOTIFY))
    }

    private fun completion() {
        val d = one(DISCARD, "JOB/discard")
        val discard = d.fact<Discard>()
        val exit = one(DISCARDED, if (site == Site.I1) "I1/unwind" else "JOB/discard")
        val done = one(JOB_DONE, "JOB/done")
        val state = one(JOB_STATE, "JOB/state")
        need(bound(d) && bound(exit) && discard.cmd == cmd && exit.data == cmd && d.thread == exit.thread &&
            discard.stack == listOf("discard", "releaseKrxAttempt", "run429"), "JOB/discard", d)
        need(done.job == cmd.owner && state.job == cmd.owner, "JOB/owner", done)
        val job = state.fact<JobState>("JOB/state")
        duty(job.completed && job.cancelled, "JOB/incomplete", state)
        val trigger = when (site) { Site.I1 -> one(ADMISSION); Site.I2 -> one(RESUME); Site.I3 -> one(ACCESS) }
        chain("JOB/order", t0, trigger, d, exit, done, state, one(SETTLED))
        val post = one(POST).fact<Post>()
        need(post.live == old.live && post.ended && (post.connection == null ||
            site != Site.I1 && post.connection != old.live) && post.stage == "FINISHED" &&
            post.cancelRequested && post.socket == null, "END/post", one(POST))
        chain("END/order", one(DELEGATED), one(POST), one(SETTLED))
        val retired = all(RETIRE)
        val expected = listOf(Retirement(first.order.id, first.lease, "SKIPPED_CLOSED", "LOCAL_CONNECTION_ENDED"),
            Retirement(r.order.id, null, "SKIPPED_CLOSED", "LOCAL_CONNECTION_ENDED"))
        need(retired.size == 2 && retired.map { it.data }.toSet() == expected.toSet() &&
            retired.all { it.seq > trigger.seq && it.seq < one(SETTLED).seq }, "WIRE/retirement", retired.lastOrNull())
        select(WIRE_ERROR, UNSUBSCRIBE, UNANSWERED).firstOrNull()?.let { duty(false, "WIRE/other", it) }
    }

    private fun hold() {
        val body = one(BODY_READ_ENTER, "HOLD/entry")
        val q = all(QUERY).singleOrNull { (it.data as? Query)?.let { x ->
            x.binding.fence == next && x.origin == "CALLER" && x.mode == "FORCE_PREMIUM"
        } == true } ?: stop("HOLD/query", body)
        val query = q.fact<Query>()
        val link = body.fact<Link>()
        val signal = one(SIGNAL, "TIME/signalMissing")
        need(query.order > base.order && query.ref == link.query && q.job != null && link.tag == next &&
            listOf(link.query, link.fetch, link.io, link.exchange, link.gate).all { it > 0 } &&
            listOf(FETCH, IO, EXCHANGE, RELEASE, BODY_END).all { one(it).data == link }, "HOLD/link", body)
        chain("HOLD/order", one(NOTIFY), q, one(FETCH), one(IO), one(EXCHANGE), body, start, finish,
            signal, one(SIGNAL_RETURN), one(RELEASE), one(BODY_END), one(SETTLED))
        for (seen in all(DRIVER_SEEN)) need(seen.seq > body.seq && seen.data == link, "HOLD/driver", seen)
        val alive = Gate(link.gate, alive = true, timedOut = false, released = false)
        need(start.gateAtSend == alive, "HOLD/alive", start)
        need(signal.data == alive && all(TIMEOUT).isEmpty(), "HOLD/alive", signal)
        duty(signal.ns - t0.ns <= 2_000_000_000L, "TIME/signal", signal)
    }

    private fun withdrawal(): Event {
        val c = one(CANCEL, "END/cause")
        val pub = one(USER_END).fact<UserEnd>()
        val pull = all(PULL).firstOrNull() ?: stop("END/pull", c)
        val firstRead = all(ISSUER).firstOrNull() ?: stop("END/pull", c)
        val issued = firstRead.fact<Delivery>()
        val w = one(ACCESS, "END/cause")
        val access = w.fact<Delivery>()
        val path = listOf("X.cancel", "W.cancel", "end", "reconsider2686", "dispatch2147", "handle")
        need(pub.binding == base.binding.id && pub.reason == "IDENTITY_CHANGED" && pub.serial > base.userEnd &&
            pub.value > 0 && issued.end == pub && issued.revision > base.revision && issued.fence == null &&
            issued.pull > 0 && pull.data == Ref(issued.pull) && access.fence == old.fence &&
            access.fenceRef == base.fenceRef && access.allowed == false && access.origin == "NewContext" &&
            firstRead.thread == w.thread && access.pull == issued.pull && access.end == pub &&
            access.revision == issued.revision && c.fact<Cancel>().stack == path &&
            select(ISSUER, ACCESS, REVISED).take(2) == listOf(firstRead, w) && all(COMPETING).isEmpty(), "END/cause", c)
        chain("END/cause", one(NOTIFY), one(USER_END), pull, firstRead, w, c)
        val exit = delegate(c)
        val request = one(TAB_REQUEST).fact<Tab>()
        val returned = one(TAB_RETURN).fact<Tab>()
        need(one(TAB_ARM).fact<Ref>().id >= 1 && request.call == one(TAB_ARM).fact<Ref>().id + 1 &&
            request.fence == next && request.releasedBy == null && request.tab == "USD" &&
            one(TAB_WAIT).data == request && returned == request.copy(releasedBy = exit.seq) &&
            one(FOCUS).data == returned, "END/tab", one(TAB_RETURN))
        chain("END/tab", one(TAB_ARM), t0, one(TAB_REQUEST), one(TAB_WAIT), exit, one(TAB_RETURN), one(FOCUS), one(SETTLED))
        return c
    }

    private fun terminals(c: Event) {
        need(c.seq < start.seq && one(DELEGATED).seq < start.seq, "I3/delegate", c)
        for ((kind, endpoint) in listOf(CLIENT_TERM to wire.delegate, SERVER_TERM to wire.server)) {
            val e = one(kind, "I3/terminal")
            val end = e.fact<Terminal>()
            need(end.endpoint == endpoint && end.callback in listOf("onClosed", "onFailure") &&
                end.detail.isNotBlank(), "I3/terminal", e)
            chain("I3/late", one(DELEGATE), e, start)
        }
        need(all(ADMISSION).isEmpty(), "I3/admission", all(ADMISSION).firstOrNull())
    }

    private fun stable(e: Event, code: String): Queue {
        val pair = e.fact<Reads>(code)
        val q = pair.before
        need(q == pair.after && q.closed == 0 && q.live == old.live && q.receivers >= 0 &&
            q.senders >= q.receivers && q.senders - q.receivers == q.slots.size.toLong() &&
            q.slots.withIndex().all { (i, s) -> s.index == q.receivers + i && s.segment > 0 &&
                s.offset >= 0 && s.state == "BUFFERED" && s.element > 0 } &&
            q.slots.map { it.segment to it.offset }.distinct().size == q.slots.size, code, e)
        return q
    }

    // 송신 전 위반을 실제로 관측했는데도 호출했다면 시도 자체가 실패다.
    private fun preflight(): Queue = try {
        freeze()
    } catch (s: Stop) {
        val call = sends.firstOrNull()
        if (call != null && s.at != null && s.at < call.seq && !s.code.startsWith("TRACE/")) {
            stop("SEND/preViolation", call, Status.FAIL)
        }
        throw s
    }

    private fun freeze(): Queue {
        val pre = one(PRE, "QUEUE/pre")
        val q = stable(pre, "QUEUE/pre")
        val loop = one(PARK).fact<Loop>()
        val a = q.receivers
        need(loop == q.loop && loop.job > 0 && loop.inputs > 0 && loop.runnable > 0 && loop.waitIndex >= 0 && a == loop.waitIndex + 1 &&
            !q.ended && q.connection == old.live && q.slots.size >= 2 && all(COMPETING).none { it.seq <= pre.seq }, "QUEUE/pre", pre)
        val front = q.slots.first()
        need(front.type == "Access" && front.allowed == false && front.origin == "NewContext" &&
            front.fenceRef == base.fenceRef && q.slots.drop(1).all { it.type == "AccessRevised" }, "QUEUE/layout", pre)
        val check = one(RECHECK, "QUEUE/recheck")
        chain("QUEUE/pre", one(PARK), t0, one(NOTIFY), one(USER_END), pre, check)
        val deliveries = select(ISSUER, ACCESS, REVISED).filter { it.seq < pre.seq }
        val pulls = all(PULL).filter { it.seq < pre.seq }
        // I0, W, R0, (Ii, Ri)*. 활성 구간에서 필요한 쌍의 수를 구한다.
        val count = q.slots.size - 1
        need(deliveries.size == 1 + count * 2 && pulls.size == count && deliveries.first().seq > t0.seq &&
            pulls.map { it.data }.distinct().size == count, "QUEUE/revision", pre)
        val bound = deliveries.first().fact<Delivery>("QUEUE/revision")
        val end = one(USER_END).fact<UserEnd>()
        for (i in 0 until count) {
            val issuer = deliveries[if (i == 0) 0 else 2 * i + 1]
            val sink = deliveries[2 * i + 2]
            val read = issuer.fact<Delivery>("QUEUE/revision")
            val revision = sink.fact<Delivery>("QUEUE/revision")
            need(issuer.kind == ISSUER && sink.kind == REVISED && read.fence == null &&
                read.revision == bound.revision && read.revision > base.revision && read.end == end &&
                read.pull > 0 && pulls[i].data == Ref(read.pull) && pulls[i].seq < issuer.seq &&
                issuer.thread == sink.thread && revision.pull == read.pull && revision.end == end &&
                revision.revision == read.revision && revision.fence == null &&
                read.senders == (if (i == 0) a else a + i + 1) && revision.senders == a + i + 2,
                "QUEUE/revision", sink)
        }
        val w = deliveries[1]
        val x = w.fact<Delivery>("QUEUE/revision")
        need(w.kind == ACCESS && x.pull == bound.pull && x.revision == bound.revision && x.end == end &&
            w.thread == deliveries.first().thread && x.senders == a + 1 &&
            x.fence == old.fence && x.fenceRef == front.fenceRef && x.allowed == false && x.origin == front.origin &&
            end.serial > base.userEnd && end.binding == base.binding.id && end.reason == "IDENTITY_CHANGED" &&
            one(USER_END).seq < pulls.first().seq, "QUEUE/revision", w)
        val limit = sends.firstOrNull()?.seq ?: Int.MAX_VALUE
        need(check.data == Tail(q.senders, count, count + 1, 0) && check.seq < limit &&
            select(ISSUER, ACCESS, REVISED, PULL, COMPETING).none { it.seq in pre.seq until limit },
            "QUEUE/recheck", check)
        return q
    }

    private fun queue(pre: Queue, f: Frame, c: Event) {
        val queued = one(QUEUED, "QUEUE/queued")
        val q = stable(queued, "QUEUE/prefix")
        // 송신 전 꼬리가 ACK 위치여야 한다. 그 앞에 새 revision 하나만 끼어도 귀속이 불명확하다.
        val b = pre.senders
        need(q.loop == pre.loop && q.receivers == pre.receivers && !q.ended && q.connection == old.live &&
            q.slots.size == pre.slots.size + 1 && q.slots.dropLast(1) == pre.slots, "QUEUE/prefix", queued)
        val ack = q.slots.last()
        need(ack.index == b && ack.type == "Transport.Received" && ack.frame == f.frame &&
            ack.value == f.value, "QUEUE/frame", queued)
        need(ack.n == old.n, "QUEUE/generation", queued)
        val after = one(AFTER_SIGNAL, "QUEUE/recheckAck")
        need(stable(after, "QUEUE/recheckAck") == q, "QUEUE/recheckAck", after)
        val at = one(AT_CANCEL, "QUEUE/cancelAck")
        val during = stable(at, "QUEUE/cancelAck")
        need(c.job == pre.loop.job && at.job == c.job && at.thread == c.thread && during.loop == pre.loop &&
            during.ended && during.connection == old.live && during.receivers == pre.receivers + 1 && during.slots == q.slots.drop(1) &&
            one(RESUME).data == pre.loop, "QUEUE/cancelAck", at)
        chain("QUEUE/order", one(LISTENER_DONE), queued, one(SIGNAL), one(SIGNAL_RETURN), after, one(RESUME),
            c, at, one(DELEGATE), one(DELEGATED), one(IDLE))
        need(select(ISSUER, ACCESS, REVISED, PULL).none { it.seq in start.seq..at.seq }, "QUEUE/competition", at)
        val idle = one(IDLE).fact<Actor>()
        need(idle.loop == pre.loop && idle.receivers > b && idle.ended && idle.connection != old.live &&
            idle.active && !idle.stopped && idle.foreground, "QUEUE/consume", one(IDLE))
        val follow = one(FOLLOW, "QUEUE/follow")
        val later = follow.fact<Actor>()
        need(one(FOREGROUND, "QUEUE/follow").data == pre.loop && later.receivers > idle.receivers &&
            later == idle.copy(receivers = later.receivers, foreground = false), "QUEUE/follow", follow)
        chain("QUEUE/follow", one(IDLE), one(FOREGROUND), follow, one(SETTLED))
        need(h.pins.containsAll(Pin.entries) && all(LOOP_FAULT).isEmpty() && all(ADMISSION).isEmpty(),
            "QUEUE/invariant", follow)
    }

    private fun audit(frame: Frame?) {
        val end = one(AUDIT_END, "AUDIT/missing")
        val counts = end.fact<Audit>("AUDIT/missing")
        val settled = one(SETTLED, "SETTLE/missing")
        val s = settled.fact<Settlement>()
        val fresh = s.binding
        val capture = s.capture
        val n = capture.origin
        val oldView = base.view
        need(settled.seq == end.seq - 1 && events.drop(end.seq).all {
            it.kind in listOf(CLEANUP, CLEANED, CLEANUP_THROW)
        }, "AUDIT/window", end)
        need(oldView.old.pending.isEmpty() && oldView.binding == base.binding.id && oldView.permit == old.permit &&
            oldView.phase == "OPEN" && oldView.rejected < old.permit && oldView.withheld == null &&
            oldView.reopen == null && oldView.key != null && oldView.fresh == null, "AUDIT/base", one(BASE))
        val effects = select(RESERVE2, RESERVE3, RESERVED, RESERVE_THROW, PROCESS, ABANDON, HANDOVER,
            APPLY_ACK, COMMAND_FINISHED, ON_ACK)
        effects.firstOrNull()?.let { e ->
            val effect = e.fact<Effect>("AUDIT/attribution")
            need(effect.grant == old.grant || effect.marker == cmd.marker, "AUDIT/attribution", e)
            stop("EFFECT/" + e.kind.name, e, Status.FAIL)
        }
        fun belongs(b: Binding) = b.copy(probe = fresh.probe) == fresh &&
            b.probe >= base.binding.probe && b.probe <= fresh.probe
        val queries = all(QUERY)
        for (e in queries) {
            val q = e.fact<Query>()
            duty(q.origin != "SCHEDULED", "EFFECT/scheduled", e)
            need(belongs(q.binding) && q.order > base.order && q.ref > 0 && e.job != null &&
                e.seq > one(NOTIFY).seq, "AUDIT/query", e)
        }
        need(queries.isNotEmpty() && queries.map { it.fact<Query>().ref }.distinct().size == queries.size &&
            queries.map { it.fact<Query>().order }.distinct().size == queries.size &&
            queries.any { it.fact<Query>().let { q -> q.origin == "CALLER" && q.mode == "FORCE_PREMIUM" } },
            "AUDIT/query", settled)
        val pubs = all(PUBLICATION)
        for (e in pubs + all(RECHECK_ARM)) {
            val p = e.fact<Publication>()
            duty(p.marker != cmd.marker && (p.ack == null || p.ack != frame?.value) &&
                p.reason != "REJECTION", "EFFECT/publication", e)
            need(belongs(p.binding) && e.seq > one(NOTIFY).seq && p.reason in listOf("BINDING", "QUERY", "SIGNAL") &&
                (p.reason != "QUERY" || queries.any { it.seq < e.seq && it.fact<Query>().ref == p.query }),
                "AUDIT/publication", e)
        }
        val rotation = pubs.firstOrNull { it.fact<Publication>().reason == "BINDING" } ?: stop("AUDIT/rotation", settled)
        val publication = pubs.firstOrNull { it.fact<Publication>().reason == "QUERY" } ?: stop("AUDIT/publication", settled)
        need(all(VIEW).any { it.seq > rotation.seq } && all(VIEW).all { it.seq > t0.seq }, "AUDIT/view", settled)
        var rotated = false
        for (e in all(VIEW) + settled) {
            val v = if (e == settled) s.view else e.fact<View>()
            val changed = v.key != oldView.key
            duty(v.old == oldView.old && (v.fresh == null || v.fresh == Ledger(null, emptySet())) &&
                v.rejected == oldView.rejected && v.withheld == null && v.reopen == null &&
                (if (changed) e.seq > rotation.seq && v.binding == fresh.id && v.phase in listOf("NONE", "OPEN") &&
                    (v.key == null || v.key == s.view.key) && v.permit in old.permit..n.permit
                else !rotated && v == oldView), "EFFECT/contest", e)
            rotated = changed
        }
        duty(rotated && s.view.key != null && s.view.phase == "OPEN" && s.view.fresh != null &&
            s.view.permit == n.permit && n.permit > old.permit, "SETTLE/contest", settled)
        duty(fresh.id > 0 && fresh.id != base.binding.id && fresh.pac == base.binding.pac && fresh.pac > 0 &&
            fresh.epoch > base.binding.epoch && fresh.probe > base.binding.probe && fresh.fence == next &&
            s.premium == "PremiumConfirmed" && one(PREMIUM).data == n, "SETTLE/binding", settled)
        val connections = all(CONNECT)
        need(connections.size >= 2, "SETTLE/missing", settled)
        duty(connections.map { it.data } == listOf(old, n) && n.live > 0 && n.live != old.live &&
            n.n > old.n && n.epoch > old.epoch && n.fence == next, "SETTLE/connection", settled)
        chain("SETTLE/order", connections.first(), one(FIRST), t0, rotation, publication, one(PREMIUM), settled)
        chain("SETTLE/order", one(DELEGATED), connections.last(), one(CAPTURE), one(RECEIPT), settled)
        if (site != Site.I1) chain("SETTLE/release", one(BODY_END), publication)
        for (e in listOf(one(CAPTURE), one(RECEIPT), settled)) {
            val k = if (e == settled) capture else e.fact<Capture>()
            duty(k.origin.grant > 0 && k.origin.grant != old.grant && k.marker > 0 && k.marker != cmd.marker &&
                k.origin.markerValue > 0 && k.origin.markerValue != old.markerValue && k.ack > 0 && k.ack != frame?.value &&
                k.requestId.isNotBlank() && k.requestId !in listOf(first.order.id, r.order.id), "SETTLE/contamination", e)
            duty(k.origin == n && k.active > 0 && k.sessionStamp == n.stamp && n.stamp > 0 &&
                k.sessionEpoch == n.epoch && k == capture.copy(receipt = k.receipt) &&
                (e.kind == CAPTURE && k.receipt == null || k.receipt == k.active), "SETTLE/receipt", e)
        }
        need(base.received.keys == h.general && all(GENERAL_RX).all { it.fact<Rx>().topic in h.general },
            "AUDIT/general", one(BASE))
        val generalStart = one(GENERAL_BASE, "SETTLE/generalBase")
        val freshBase = generalStart.fact<GeneralBase>("SETTLE/generalBase")
        need(generalStart.seq > connections.last().seq && generalStart.seq < settled.seq &&
            freshBase.live == n.live && freshBase.received.keys == h.general &&
            freshBase.received.values.all { it >= 0L }, "SETTLE/generalBase", generalStart)
        for (topic in h.general.sorted()) {
            val reads = all(GENERAL_RX).filter { it.fact<Rx>().topic == topic }
            need(reads.isNotEmpty(), "SETTLE/generalMissing", settled)
            var previous = freshBase.received.getValue(topic)
            for (e in reads) {
                val rx = e.fact<Rx>()
                duty(e.seq > generalStart.seq && e.seq < settled.seq && rx.live == n.live &&
                    rx.generation > previous, "SETTLE/general", e)
                previous = rx.generation
            }
        }
        duty(s.owed == null && s.registered == 0 && s.inFlight.isEmpty() && s.restIssues == 0 &&
            s.unissued == 0 && s.out == 0 && s.bootstrapOwed == null && s.permitOwed == null &&
            s.staged == null && !s.ladderActive, "SETTLE/residual", settled)
        resources(counts, settled)
        for (k in Kind.entries.takeWhile { it != AUDIT_END }) {
            need(counts.counts[k] == all(k).size, "AUDIT/coverage", end)
        }
    }

    private fun resources(audit: Audit, settled: Event) {
        val opened = all(RESOURCE)
        val closed = all(COMPLETED)
        val types = setOf("QUERY", "FETCH", "IO", "BODY", "REST", "PROBE")
        val records = opened.map { it.fact<Resource>() }
        need(audit.resources.keys == types && types.all { name ->
            audit.resources[name] == records.count { it.type == name }
        } && records.distinct().size == records.size && records.all { it.type in types && it.ref > 0 && it.job != null },
            "AUDIT/inventory", settled)
        for (e in all(QUERY)) need(Resource("QUERY", e.fact<Query>().ref, e.job) in records, "AUDIT/inventory", e)
        need(records.any { it.type == "FETCH" } && records.any { it.type == "IO" } &&
            records.any { it.type == "BODY" }, "AUDIT/inventory", settled)
        if (site != Site.I1) {
            val body = one(BODY_READ_ENTER)
            val l = body.fact<Link>()
            need(body.job == one(IO).job && body.job == one(BODY_END).job && Resource("BODY", l.gate, body.job) in records &&
                Resource("FETCH", l.fetch, one(FETCH).job) in records && Resource("IO", l.io, body.job) in records,
                "HOLD/job", body)
        }
        for (e in opened) {
            val r = e.fact<Resource>()
            val done = closed.singleOrNull { it.data == r } ?: stop("JOB/resource", e)
            val last = when (r.type) {
                "QUERY" -> all(QUERY).singleOrNull { it.fact<Query>().ref == r.ref } ?: stop("AUDIT/inventory", e)
                "BODY", "IO", "FETCH" -> if (site == Site.I1) e else one(BODY_END)
                else -> e
            }
            need(done.job == r.job && e.job == r.job && e.seq < done.seq && last.seq < done.seq && done.seq < settled.seq,
                "JOB/resource", done)
        }
        need(closed.size == opened.size, "JOB/resource", settled)
    }
}
