package com.jay.fxi.budget

import com.jay.fxi.budget.S64cAssembly.field
import com.jay.fxi.budget.S64cMiEvidence.*
import com.jay.fxi.budget.S64cMiEvidence.Kind.*
import com.jay.fxi.data.auth.AuthIdentityFence
import com.jay.fxi.data.entitlements.SnapshotTopicUseAuthority
import com.jay.fxi.data.entitlements.TopicAccessSnapshot
import com.jay.fxi.data.entitlements.admitsUse
import com.jay.fxi.data.remote.DecodedTopicFrame
import com.jay.fxi.data.remote.TopicSessionCoordinator
import com.jay.fxi.data.remote.TopicSessionFence
import com.jay.fxi.data.remote.TopicSubscribeCommand
import com.jay.fxi.domain.model.TopicControlState
import com.jay.fxi.domain.model.TopicSubscriptionSnapshot
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeout

/** ① 원 갱신 한 건. 두 공급자는 원래 값을 돌려주고 판독과 중단은 driver에서 한다. */
internal class S64cMiAdmission : S64cMiAdmissionPort {
    override val site = Site.I1
    private lateinit var rig: S64cMiFixture
    private val rec get() = rig.rec
    private val cmd get() = rig.commands
    private val old get() = cmd.original
    private val session get() = rig.session
    private val deadline get() = cmd.renewal.ackByNs
    private val common = listOf("admitsAnswer", "L3718", "admit", "settle", "drive")
    private val cancelPath = listOf("X.cancel", "W.cancel", "end", "retireIdentity", "enforceLiveIdentity") + common
    private val effects = setOf(RESERVE2, RESERVE3, RESERVED, RESERVE_THROW, PROCESS, ABANDON,
        HANDOVER, APPLY_ACK, COMMAND_FINISHED, ON_ACK)

    private class Arm(val attempt: S64cMiCommands.Attempt, val snapshot: TopicAccessSnapshot,
        val loop: Job, val next: AuthIdentityFence, val single: S64cI2Wire.MiPort.Single)
    private lateinit var arm: Arm
    private val sentCells = mutableListOf<Cell>()
    private val beforeCells = mutableListOf<Cell>()
    private class Read(val frames: List<StackTraceElement>, val job: Job?, val thread: Thread,
        val live: AuthIdentityFence?, val authority: TopicAccessSnapshot?,
        val decoded: S64cMiCommands.Decoded, val resumed: S64cMiCommands.ClockRead,
        val event: Event, val prefix: S64cMiEvidence, val intact: Boolean)
    private val reads = mutableListOf<Read>()
    @Volatile private var witnessed: Read? = null
    @Volatile private var watching = false
    private var cancellation: List<StackTraceElement>? = null
    private val returns = mutableListOf<Event>()
    private var checked = false
    // 봉인 결과와 구별한다. 후속 관측 손상이나 정리 실패를 민감도 성공으로 바꾸지 않는다.
    var firstDuty: Verdict? = null
        private set

    override suspend fun install(f: S64cMiFixture) {
        check(!::rig.isInitialized && f.scenario === this && f.pins.site == site)
        rig = f
        f.pins.requireClass(S64cMiBoundaryTest::class.java)
    }

    private fun fence(id: AuthIdentityFence) = Fence(rec.uid(id.uid), id.authGeneration)

    private fun single(): S64cI2Wire.MiPort.Single {
        rig.requireSerial()
        val h = field(cmd, "single") as S64cI2Wire.MiPort.Single
        check(h === field(rig.sockets, "single") && h.pending === cmd.pending(old) &&
            h.pending.socket === cmd.first.pending.socket)
        return h
    }

    private fun lifecycle() {
        rig.requireSerial()
        check(rig.runtimeJob.isActive && arm.loop.isActive && field(session, "loop") === arm.loop &&
            field(session, "stopped") == false && field(rig.runtime, "stopped") == false &&
            field(session, "foreground") == true && field(session, "online") == true)
    }

    /** 통지 전까지 query·publication과 원 효과가 없어야 한다. 잘못된 접두로 자극을 더하지 않는다. */
    private fun quiet() {
        check(rig.failure == null && !rig.cleaning)
        lifecycle()
        check(rec.problems().isEmpty() &&
            rig.hooks.miClockFailure == null && rig.peer.failure == null && rec.nowNs() < deadline)
        rig.m.trace.assertHealthy()
        val events = rec.prefix().events
        check(events.none { it.kind in effects || it.kind in setOf(NOTIFY, NOTIFIED, QUERY, FETCH, IO,
            EXCHANGE, BODY_READ_ENTER, BODY_END, TIMEOUT, RELEASE, SIGNAL, SIGNAL_RETURN, PUBLICATION,
            RECHECK_ARM, WIRE_ERROR, UNSUBSCRIBE, UNANSWERED, COMPETING, LOOP_FAULT, CLEANUP) })
        check(events.filter { it.kind == VIEW }.all { it.data == rig.base?.view && rig.t0 != null &&
            it.seq > checkNotNull(rig.t0).seq })
        check(rig.bodyQuery == null && rig.m.bodies().isEmpty() && rig.m.reservations.isEmpty() &&
            rig.m.processed.isEmpty() && rig.m.abandoned.isEmpty() && rig.sockets.closings().isEmpty() &&
            rig.coordinator.accessSnapshot === arm.snapshot && rig.peer.all().size == 2 &&
            cmd.attempts.size == 2 && cmd.attempts.last() === arm.attempt && old === arm.attempt &&
            cmd.discards.none { it.failed } && cmd.decoded.none { it.frame is DecodedTopicFrame.RequestFailure })
        (rig.settlement as S64cMiSettlement).requireQueueResumeHealth()
    }

    /** 원 command의 가변 필드와 실물 참조 번호를 다시 결속한다. */
    private fun active() {
        cmd.active(old)
        val a = old
        check(a === arm.attempt && cmd.renewal.cmd == a.cmd && a.cmd == Command(a.raw.commandId,
            rec.ref(a.command), rec.ref(a.raw), rec.ref(a.raw.marker), rec.ref(a.scope.read),
            rec.ref(a.ticket), rec.ref(a.owner)) && a.scope.read.marker === a.raw.marker &&
            a.raw.requestId == cmd.renewal.order.id && a.origin == cmd.renewal.origin &&
            field(a.live, "generation") == a.origin.n && field(a.live, "fence") === a.fence &&
            field(a.live, "lifetime") === a.raw.generalLifetime && field(a.live, "transport") === a.transport &&
            field(a.command, "store") === cmd.store && field(session, "access") == true &&
            field(session, "fence") == a.fence && field(a.live, "krxActive") === cmd.first.a.capture &&
            field(session, "krxWsReceipt") === cmd.first.a.capture)
    }

    private fun unsent(identity: AuthIdentityFence): Cell {
        quiet()
        active()
        cmd.observeRetirements()
        check(cmd.retirementReads.all { it.isEmpty() })
        val h = single()
        val w = old.transport
        check(h === arm.single && h.state == Send.NOT_TRIED && h.attempts == 0 && h.stopReason == null &&
            h.sendFailure == null && h.pending.answered == null && h.pending.payload == null && !h.pending.refused)
        check(rig.provider.currentIdentityFence() == identity && field(session, "identityLostFor") == null &&
            field(session, "refusedFor") == null && field(w, "cancelRequested") == false &&
            field(w, "terminalObserved") == false && field(w, "closeRequested") == false &&
            field(w, "pendingClose") == null && cmd.discards.none { it.attempt === old.raw })
        val s = cmd.store.snapshot
        check(s.controlState == TopicControlState.PENDING && s.stateFor(rig.k).confirmed &&
            s.stateFor(rig.k).rejection == null)
        val events = rec.prefix().events
        check(events.count { it.kind == CONNECT } == 1 && events.none { it.kind in setOf(SEND, SENT_TRUE,
            SENT_FALSE, SEND_THROW, ANSWERED, RECEIVE, DECODE, LISTENER_DONE, ADMISSION, CLIENT_TERM,
            SERVER_TERM, CANCEL, DELEGATE, DELEGATED, DISCARD, DISCARDED, RETIRE, JOB_DONE, JOB_STATE, POST) })
        return cmd.cell(old).also { check(it.ref == rec.ref(old.cell) && it.element == null) }
    }

    override suspend fun beforeBase(f: S64cMiFixture) = f.onRuntime {
        check(f === rig && !::arm.isInitialized && f.base == null && f.t0 == null)
        val id = old.fence.identity
        val snapshot = f.coordinator.accessSnapshot
        val binding = checkNotNull(snapshot.facts.binding)
        check(binding.ownerUid == id.uid && binding.authGeneration == id.authGeneration &&
            snapshot.admitsUse(old.raw.generalLifetime) && old.fence.userAccessEpoch != null &&
            snapshot.facts.recordFence?.userAccessEpoch == old.fence.userAccessEpoch)
        arm = Arm(old, snapshot, field(session, "loop") as Job,
            AuthIdentityFence(id.uid, Math.addExact(id.authGeneration, 1L)), single())
        val cell = unsent(id)
        check(f.failure == null && !f.cleaning)
        sentCells += cell
        rec.point(CELL_SENT, cell)
        Unit
    }

    private fun send() {
        rig.requireSerial()
        if (rig.failure != null || rig.cleaning) return
        rig.sockets.auditOtherSends()
        rig.sockets.auditPending()
        val base = checkNotNull(rig.base)
        val initial = sentCells.single()
        check(base.fenceRef == rec.ref(old.fence) && base.binding.fence == old.origin.fence &&
            base.binding.id == rec.binding(checkNotNull(arm.snapshot.facts.binding)) &&
            base.revision == arm.snapshot.revision && unsent(old.fence.identity) == initial)
        if (rig.failure != null || rig.cleaning) return
        rig.rotate()
        check(checkNotNull(rig.t0).data == fence(arm.next))
        val cell = unsent(arm.next)
        check(cell == initial && beforeCells.isEmpty())
        if (rig.failure != null || rig.cleaning) return
        beforeCells += cell
        rec.point(CELL_BEFORE, cell)
        watching = true
        if (rig.failure != null || rig.cleaning) return
        val result = cmd.sendOnce(null) {
            rig.failure == null && !rig.cleaning && unsent(arm.next) == cell &&
                rec.nowNs() < deadline && rec.problems().isEmpty()
        }
        if (result == Send.THROW) rig.noteFailure("wireSend", checkNotNull(arm.single.sendFailure))
        check(result == Send.TRUE && cmd.sendAttempts == 1 && cmd.sendState == Send.TRUE &&
            arm.single.pending.answered != null && arm.single.pending.refused &&
            cmd.preflight?.notTried() == true && rec.prefix().events.single { it.kind == SENT_TRUE }.ns < deadline)
    }

    override fun live(value: AuthIdentityFence?, job: Job?, frames: Array<StackTraceElement>) {
        record("live", value, null, job, frames)
    }

    override fun authority(value: TopicAccessSnapshot, job: Job?, frames: Array<StackTraceElement>) {
        record("authority", null, value, job, frames)
    }

    /** 공급자의 모든 사용처 중 직접 호출 쌍만 선택한다. 중첩된 철수의 admitsKrx 등은 대상이 아니다.
     * 실제 한 스택의 승인 경로와 원 응답을 결속한 뒤에만 의미 이름을 부여한다. 여기서는 판독기를 돌리지 않는다. */
    private fun record(key: String, live: AuthIdentityFence?, authority: TopicAccessSnapshot?,
        job: Job?, frames: Array<StackTraceElement>) {
        if (!watching || rig.cleaning || rig.failure != null) return
        val t = TopicSessionCoordinator::class.java.name
        val at = frames.indexOfFirst { it.className == t && it.methodName == "admitsAnswer" }
        if (at <= 0) return
        val source = frames[at - 1]
        val fromLive = key == "live"
        if (fromLive) {
            if (source.className != t || source.methodName != "enforceLiveIdentity") return
        } else if (source.className != SnapshotTopicUseAuthority::class.java.name || source.methodName != "admits") return

        rig.requireSerial()
        val path = rig.pins.path(key, frames)
        val reader = S64cMiFixture::class.java.name + if (fromLive) "\$LiveReader" else "\$SnapshotReader"
        check(path.size == 11 && path.take(2).all { it.className == reader && it.methodName == "invoke" } &&
            path[2] == source && path[3] == frames[at] && path[4].lineNumber == 3718)
        active()
        val a = old
        check(rig.pins.beforeCell(a.command, a.scope.read) === a.cell)
        val decoded = cmd.decoded.single {
            (it.frame as? DecodedTopicFrame.Acknowledgement)?.value?.requestId == a.raw.requestId
        }
        val frame = decoded.frame as DecodedTopicFrame.Acknowledgement
        val fact = rec.prefix().events.single { it.kind == DECODE }.data as Frame
        check(decoded.client === a.wrapper && rec.ref(frame) == fact.frame && rec.ref(frame.value) == fact.value &&
            fact.text.wire == cmd.renewal.order.wire && fact.text.id == a.raw.requestId &&
            frame.value !== cmd.first.frame.value && fact.ack.pending.pending == rec.ref(arm.single.pending))
        val thread = Thread.currentThread()
        val resumed = cmd.clocks.single { read ->
            read.job === job && read.thread === thread && read.ns >= decoded.ns && read.frames.any {
                it.className == TopicSubscribeCommand::class.java.name && it.methodName == "awaitAnswer" &&
                    it.lineNumber == 767
            }
        }
        val current = field(session, "connection")
        fun latch(name: String) = (field(session, name) as TopicSessionFence?)?.identity?.let(::fence)
        val branch = if (fromLive) "liveFence2516" else "authority2548"
        val data = Admission(a.cmd, rec.ref(frame.value), current?.let(rec::ref), latch("refusedFor"),
            latch("identityLostFor"), a.owner.isActive, listOf(branch) + common, live?.let(::fence))
        if (rig.failure != null || rig.cleaning) return
        val event = cmd.trigger(ADMISSION, data, job)
        val read = Read(path, job, thread, live, authority, decoded, resumed, event, rec.prefix(),
            rig.failure == null && rec.problems().isEmpty() && rig.hooks.miClockFailure == null)
        reads += read
        witnessed = read
    }

    /** ACK 결속이 끝나는 최초의 실제 접두. listener 복귀와 직렬 runtime의 재개는 서로 앞설 수 있다. */
    private suspend fun readAdmission() {
        // 직렬 작업을 다시 예약하지 않는다. 뒤이은 취소나 정리 훅이 먼저 끝날 수 있다.
        while (witnessed == null) {
            if (rig.failure != null || rec.problems().isNotEmpty() || rig.hooks.miClockFailure != null ||
                rig.peer.failure != null || arm.attempt.owner.isCompleted) {
                check(witnessed != null)
                break
            }
            check(rec.nowNs() < deadline)
            delay(10)
        }
        val read = checkNotNull(witnessed)
        var evidence = read.prefix
        while (evidence.events.none { it.kind == LISTENER_DONE }) {
            check(rec.nowNs() < deadline)
            delay(10)
            evidence = rec.prefix()
        }
        val done = evidence.events.first { it.kind == LISTENER_DONE }
        val e = read.event
        val prefix = evidence.copy(events = evidence.events.take(maxOf(e.seq, done.seq)))
        val verdict = prefix.read()
        // 공통 접두에서는 E가 ACK·원 command·Job·current·latch·active·기한을 먼저 확인한다.
        // 취소, 셀 쓰기, Job 완료, POST, 새 binding, 후속 관측 상태를 이 분기 앞으로 옮기지 않는다.
        val prior = prefix.events.take(e.seq - 1)
        if (read.intact && prior.none { it.kind in effects || it.kind in setOf(WIRE_ERROR, UNSUBSCRIBE,
                UNANSWERED, NOTIFY, QUERY, PUBLICATION, RECHECK_ARM, CANCEL, RETIRE, DISCARD, JOB_DONE) } &&
            verdict.status == Status.FAIL && verdict.seq == e.seq &&
            verdict.duty == "MI-B-I1" && verdict.code == "contract(MI-B-I1):admitsAnswer/IDENTITY_LOST") {
            firstDuty = verdict
            // 원 동기 호출이 반환하기 전에 driver 정리가 관측 창을 닫지 않도록 직렬 경계를 지난다.
            rig.onRuntime { Unit }
            error("MI/admission")
        }
        check(read.intact && rig.failure == null && rec.problems().isEmpty() && verdict.status != Status.FAIL)
        val data = e.data as Admission
        check(data.stack == listOf("liveFence2516") + common && read.live == arm.next && read.authority == null &&
            data.observedFence == fence(arm.next) && data.currentLive == old.origin.live && data.active &&
            data.refused == null && data.lost == null && e.ns < deadline && read.resumed.ns <= e.ns &&
            read.frames.size == 11 && read.decoded.ns <= read.resumed.ns && e.seq > prefix.events.single { it.kind == DECODE }.seq)
    }

    override suspend fun stimulate(f: S64cMiFixture) {
        check(f === rig && ::arm.isInitialized && !watching)
        if (f.failure != null || f.cleaning) error("MI/stopped")
        f.settlement.bindOutstandingCauses(f)
        f.onRuntime { send() }
        check(watching && cmd.sendState == Send.TRUE)
        val left = deadline - rec.nowNs()
        check(left > 0L)
        withTimeout((left + 999_999L) / 1_000_000L) { readAdmission() }
        check(rec.nowNs() < deadline && f.failure == null && rec.problems().isEmpty())
    }

    /** Commands가 같은 CANCEL mark의 원 owner·공유 셀을 보존한다. 아직 T.end 내부다. */
    override fun cancelStack(f: S64cMiFixture, job: Job?, frames: Array<StackTraceElement>): List<String> {
        if (f.cleaning || f.failure != null) return emptyList()
        try {
            f.requireSerial()
            val path = f.pins.path("cancel", frames)
            val read = reads.single()
            check(f === rig && watching && cancellation == null && path.size == 13 &&
                path.drop(5) == read.frames.drop(3) && job === read.job && job === S64cCurrentCoroutine.job() &&
                Thread.currentThread() === read.thread && field(session, "connection") === old.live &&
                field(old.live, "ended") == true && field(old.live, "generation") == old.origin.n &&
                field(old.live, "transport") === old.transport && field(session, "identityLostFor") == old.fence &&
                field(session, "refusedFor") == null && field(old.command, "activeKrxAttempt") === old.raw)
            cancellation = path
            return cancelPath
        } catch (t: Throwable) {
            if (!f.cleaning && f.failure == null) f.noteFailure("cancelPath", t)
            throw t
        }
    }

    override fun delegated(f: S64cMiFixture, event: Event) {
        if (f.cleaning || f.failure != null || rec.problems().isNotEmpty()) return
        f.observe("admissionDelegate") {
            if (f.failure != null) return@observe
            f.requireSerial()
            returns += event
        }
    }

    private fun retirement(events: List<Event>, trigger: Event) {
        rig.requireSerial()
        cmd.observeRetirements()
        val all = cmd.retirementReads.last()
        check(all.size == 2 && all.keys.all { it.connectionGeneration == old.origin.n })
        val expected = setOf(
            Retirement(cmd.first.order.id, cmd.first.lease, "SKIPPED_CLOSED", "LOCAL_CONNECTION_ENDED"),
            Retirement(cmd.renewal.order.id, null, "SKIPPED_CLOSED", "LOCAL_CONNECTION_ENDED"))
        check(all.map { (k, value) ->
            val v = checkNotNull(value)
            Retirement(k.requestId, k.leaseId, v.wire.name, v.disposition.name)
        }.toSet() == expected)
        val records = events.filter { it.kind == RETIRE }
        check(records.size == 2 && records.map { it.data }.toSet() == expected &&
            records.all { it.seq > trigger.seq && it.seq < events.single { e -> e.kind == POST }.seq })
    }

    /** POST까지 완료된 정상 분기만 같은 g+1 통지로 나갈 수 있다. */
    override suspend fun verifyBoundary(f: S64cMiFixture) {
        if (f.failure != null || f.cleaning) error("MI/stopped")
        f.onRuntime {
            check(f === rig && watching && !checked && firstDuty == null)
            quiet()
            val evidence = rec.prefix()
            val events = evidence.events
            fun one(k: Kind) = events.single { it.kind == k }
            fun ordered(vararg kinds: Kind) = kinds.map { one(it).seq }.zipWithNext().all { it.first < it.second }
            val read = reads.single()
            val admission = one(ADMISSION)
            val cancel = one(CANCEL)
            val x = cancel.data as Cancel
            val d = one(DISCARD)
            val discard = d.data as Discard
            val post = one(POST).data as Post
            val state = one(JOB_STATE).data as JobState
            val wire = cmd.renewal.order.wire
            check(read === witnessed && admission == read.event && ordered(SENT, CELL_SENT, BASE, T0, CELL_BEFORE, SEND, SENT_TRUE, ANSWERED) &&
                ordered(SEND, RECEIVE, DECODE, LISTENER_DONE) && ordered(DECODE, ADMISSION, CANCEL, DELEGATE,
                    DELEGATED, DISCARD, DISCARDED, JOB_DONE, JOB_STATE, POST))
            check(one(SEND).gateAtSend == null && one(DELEGATED) == returns.single() && one(DELEGATE).data == wire &&
                returns.single().data == wire && x.wire == wire && x.live == old.origin.live && x.ended &&
                x.cmd == old.cmd && x.stack == cancelPath && cancellation != null &&
                listOf(cancel, one(DELEGATE), one(DELEGATED)).all {
                    it.thread == admission.thread && it.job == admission.job && it.ns < deadline
                })
            check(events.none { (it.kind == CLIENT_TERM || it.kind == SERVER_TERM) && it.seq < one(DELEGATE).seq })
            val drop = cmd.discards.single { it.attempt === old.raw }
            f.pins.requireOwner(drop.job, old.owner)
            check(!drop.failed && checkNotNull(drop.returnedNs) <= one(JOB_DONE).ns &&
                f.pins.discard(drop.frames.toTypedArray()) == discard.stack && discard.cmd == old.cmd &&
                d.thread == one(DISCARDED).thread && one(DISCARDED).data == old.cmd &&
                one(JOB_DONE).job == old.cmd.owner && one(JOB_STATE).job == old.cmd.owner &&
                state.completed && state.cancelled && old.owner.isCompleted && old.owner.isCancelled)
            val initial = sentCells.single()
            val end = checkNotNull(discard.cell)
            val snapshot = field(old.cell, "element") as TopicSubscriptionSnapshot
            check(one(CELL_SENT).data == initial && one(CELL_BEFORE).data == beforeCells.single() &&
                beforeCells.single() == initial && x.cell == initial && initial.element == null &&
                end.ref == initial.ref && end.element == rec.ref(snapshot) && end == post.cell && end == cmd.cell(old) &&
                snapshot.controlState == TopicControlState.IDLE && snapshot.topics.values.none { it.confirmed } &&
                snapshot.stateFor(f.k).rejection == null)
            val s = cmd.store.snapshot
            check(s.controlState == TopicControlState.IDLE && s.topics.values.none { it.confirmed } &&
                s.stateFor(f.k).rejection == null && field(old.command, "activeKrxAttempt") == null &&
                field(old.command, "ticket") === old.ticket && field(old.command, "authTicket") == null &&
                field(cmd.store, "currentTicket") == null && post.ticket == old.cmd.ticket && post.requested == null)
            check(post.live == old.origin.live && post.ended && post.connection == null && post.stage == "FINISHED" &&
                post.cancelRequested && post.socket == null && post.lost == old.origin.fence && post.refused == null &&
                field(session, "identityLostFor") == old.fence && field(session, "refusedFor") == null &&
                field(session, "connection") == null && f.provider.currentIdentityFence() == arm.next)
            retirement(events, admission)
            check(evidence.read().code == "TRACE/NOTIFY")
            quiet()
            watching = false
            checked = true
        }
        check(f.failure == null && !f.cleaning && rec.problems().isEmpty() && rec.nowNs() < deadline)
    }

    override fun counts(): Map<Kind, Int> {
        lifecycle()
        check(checked && !watching && firstDuty == null && rig.scenario === this && rec.site == Site.I1 &&
            field(rig, "admission") === this && field(rig, "withdrawal") == null && field(rig, "queue") == null &&
            cancellation != null && returns.size == 1 && reads.single().live == arm.next &&
            sentCells.single() == beforeCells.single() && single() === arm.single && cmd.sendAttempts == 1 &&
            cmd.sendState == Send.TRUE && rig.m.ticks().isEmpty())
        val gate = rig.m.bodies().single()
        val link = rig.audit.link(gate)
        check(gate.query === rig.bodyQuery && gate.miMode == S64cI2Measures.MiBodyMode.OBSERVE &&
            !gate.normalRelease && !gate.released && !gate.cleanupRelease && !gate.timedOut && !gate.miBodyFailed &&
            link.tag == fence(arm.next) && link.gate == rec.ref(gate) && link.query == rec.ref(gate.query))
        val events = rec.prefix().events
        fun one(k: Kind) = events.single { it.kind == k }
        check(listOf(POST, NOTIFY, QUERY, FETCH, IO, EXCHANGE, BODY_READ_ENTER, BODY_END)
            .map { one(it).seq }.zipWithNext().all { it.first < it.second })
        check(listOf(FETCH, IO, EXCHANGE, BODY_READ_ENTER, BODY_END).all { one(it).data == link } &&
            one(IO).job == one(BODY_READ_ENTER).job && one(IO).job == one(BODY_END).job &&
            (one(QUERY).data as Query).ref == link.query && events.none { it.kind == RELEASE || it.kind == TIMEOUT })
        // 철회 포트·큐 제어 미설치, 일반 통지와 OBSERVE만 수행했다. 해당 도우미의 사건은 모두 0이다.
        return mapOf(CELL_SENT to sentCells.size, CELL_BEFORE to beforeCells.size, ADMISSION to reads.size,
            TAB_ARM to 0, TAB_REQUEST to 0, TAB_WAIT to 0, TAB_RETURN to 0, FOCUS to 0, USER_END to 0,
            PULL to 0, ISSUER to 0, ACCESS to 0, REVISED to 0, COMPETING to 0, DRIVER_SEEN to 0,
            SIGNAL to 0, SIGNAL_RETURN to 0, PARK to 0, PRE to 0, RECHECK to 0, QUEUED to 0,
            AFTER_SIGNAL to 0, RESUME to 0, AT_CANCEL to 0, IDLE to 0, FOREGROUND to 0, FOLLOW to 0, LOOP_FAULT to 0)
    }

    override fun releaseForCleanup(f: S64cMiFixture) {
        watching = false
    }
}
