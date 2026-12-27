package com.jay.fxi.budget

import com.jay.fxi.budget.S64cAssembly.field
import com.jay.fxi.budget.S64cI2Measures.BodyGate
import com.jay.fxi.budget.S64cMiEvidence.*
import com.jay.fxi.budget.S64cMiEvidence.Kind.*
import com.jay.fxi.budget.S64cMiFixture.GrantRead
import com.jay.fxi.data.auth.AuthIdentityFence
import com.jay.fxi.data.entitlements.TopicAccessEndReason
import com.jay.fxi.data.entitlements.TopicAccessSnapshot
import com.jay.fxi.data.entitlements.TopicGrantResult
import com.jay.fxi.data.entitlements.admitsUse
import com.jay.fxi.data.remote.KrxRetirementDisposition
import com.jay.fxi.data.remote.KrxRetirementWire
import com.jay.fxi.data.remote.KrxSubscriptionRetirement
import com.jay.fxi.data.remote.OwnedTopicFocus
import com.jay.fxi.data.remote.TopicGrantOrigin
import com.jay.fxi.data.remote.TopicSessionFence
import com.jay.fxi.domain.model.FreeTab
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout

/** ③ 한 실행. pull과 탭은 원 runtime에서 대기하며 PAC 공개만 다른 생산자에서 들어온다. */
internal class S64cMiWithdrawal : S64cMiWithdrawalPort {
    override val site = Site.I3
    private lateinit var rig: S64cMiFixture
    private val rec get() = rig.rec
    private val cmd get() = rig.commands
    private val old get() = cmd.original
    private val session get() = rig.session
    private val deliverer get() = checkNotNull(field(rig.runtime, "deliverer"))
    private class Arm(val snapshot: TopicAccessSnapshot, val delivered: TopicSessionFence,
        val loop: Job, val next: AuthIdentityFence, val pulls: Int, val grants: Int, val tabs: Int)
    @Volatile private var armed: Arm? = null
    private val arm get() = checkNotNull(armed)
    private val next get() = Fence(rec.uid(arm.next.uid), arm.next.authGeneration)
    private val limit get() = minOf(cmd.renewal.ackByNs, Math.addExact(checkNotNull(rig.t0).ns, 1_800_000_000L))
    private class End(val snapshot: TopicAccessSnapshot, val fact: UserEnd, val event: Event)
    private val publication = CompletableDeferred<End>()
    @Volatile private var publishedEnd: End? = null
    private val releaseTab = CompletableDeferred<Event>()

    private class Pull(val job: Job, val requested: Long, val withdrawal: Boolean) {
        var entered: Event? = null
        var result: TopicGrantResult? = null
        var issuer: Event? = null
        var thread: Thread? = null
        var access: GrantRead? = null
        var revised: GrantRead? = null
    }
    private val pulls = mutableListOf<Pull>()
    private var pulling = false
    private class Restore(val call: Int, val job: Job) {
        var requested: Tab? = null
        var waited = false
        var release: Event? = null
        var result: FreeTab? = null
        var returned: Tab? = null
    }
    private val tabs = mutableListOf<Restore>()
    private var restoring = false
    private var focus: OwnedTopicFocus? = null
    private var access: Event? = null
    private var cancellation: List<StackTraceElement>? = null
    private var delegated: Event? = null
    private val conflicts = mutableListOf<Any>()
    @Volatile private var seen: BodyGate? = null
    private var signalJob: Job? = null
    private var signalReturned = false
    private var checked = false

    override suspend fun install(f: S64cMiFixture) {
        check(!::rig.isInitialized && f.scenario === this && f.pins.site == site)
        rig = f
        f.pins.requireClass(S64cMiBoundaryTest::class.java)
    }

    private fun compete(subject: Any): Nothing {
        rig.requireSerial()
        conflicts += subject
        rec.point(COMPETING, Ref(rec.ref(subject)))
        error("MI/competing")
    }

    private fun lifecycle(loop: Job) {
        rig.requireSerial()
        if (field(session, "loop") !== loop || !loop.isActive || !rig.runtimeJob.isActive ||
            field(session, "stopped") != false || field(session, "foreground") != true ||
            field(session, "online") != true || field(rig.runtime, "stopped") != false) compete(loop)
    }

    /** 한 pull의 동기 반환과 두 번째 sink의 실제 호출을 순서대로 소진한다. */
    private fun paired() {
        rig.requireSerial()
        check(!pulling && pulls.size == rig.grantResults.size)
        var index = 0
        for ((i, p) in pulls.withIndex()) {
            check(p.result === rig.grantResults[i])
            p.access?.let { check(rig.grants[index++] === it) }
            check(rig.grants[index++] === checkNotNull(p.revised))
        }
        check(index == rig.grants.size)
    }

    override suspend fun beforeBase(f: S64cMiFixture) = f.onRuntime {
        check(f === rig && armed == null && !restoring && tabs.isNotEmpty())
        paired()
        cmd.active(old)
        cmd.observeRetirements()
        check(cmd.retirementReads.all { it.isEmpty() })
        val loop = field(session, "loop") as Job
        lifecycle(loop)
        val identity = old.fence.identity
        val snapshot = f.coordinator.accessSnapshot
        val binding = checkNotNull(snapshot.facts.binding)
        check(binding.ownerUid == identity.uid && binding.authGeneration == identity.authGeneration &&
            f.provider.currentIdentityFence() == identity && snapshot.admitsUse(old.raw.generalLifetime) &&
            field(old.live, "lifetime") === old.raw.generalLifetime && old.fence.userAccessEpoch != null &&
            snapshot.facts.recordFence?.userAccessEpoch == old.fence.userAccessEpoch)
        check(f.runtime.focus.value == OwnedTopicFocus(identity, FreeTab.USD) && tabs.all { it.result == FreeTab.USD })
        val delivered = field(deliverer, "delivered") as TopicSessionFence
        check(pulls.first().access?.fence === old.fence && pulls.last().access?.fence === delivered &&
            field(session, "fence") === old.fence && field(deliverer, "endSeen") == (snapshot.lastUserEnd?.sequence ?: 0L))
        for ((i, p) in pulls.withIndex()) {
            val grant = checkNotNull(p.access)
            check(grant.allowed == true && grant.fence == old.fence && grant.origin == TopicGrantOrigin.NewContext &&
                p.result?.snapshot === snapshot && (0 until i).none { pulls[it].access?.fence === grant.fence })
        }
        val fresh = AuthIdentityFence(identity.uid, Math.addExact(identity.authGeneration, 1L))
        armed = Arm(snapshot, delivered, loop, fresh, pulls.size, f.grants.size, tabs.size)
        rec.point(TAB_ARM, Ref(arm.tabs))
        Unit
    }

    private fun rotate() {
        val b = checkNotNull(rig.base)
        val s = arm.snapshot
        lifecycle(arm.loop)
        check(rig.coordinator.accessSnapshot === s && b.binding.id == rec.binding(checkNotNull(s.facts.binding)) &&
            b.revision == s.revision && b.userEnd == (s.lastUserEnd?.sequence ?: 0L) &&
            b.fenceRef == rec.ref(arm.delivered) && field(deliverer, "delivered") === arm.delivered &&
            pulls.size == arm.pulls && rig.grants.size == arm.grants && tabs.size == arm.tabs &&
            !pulling && !restoring && publishedEnd == null && field(session, "access") == true &&
            rig.runtime.focus.value == OwnedTopicFocus(old.fence.identity, FreeTab.USD))
        rig.rotate()
        check(checkNotNull(rig.t0).data == next && rig.provider.currentIdentityFence() == arm.next)
    }

    /** checker 뒤, PAC mutex 안. 다른 runtime 작업의 완료를 기다리지 않는다. */
    override fun published(snapshot: TopicAccessSnapshot) {
        val a = armed ?: return
        val previous = publishedEnd
        if (previous != null) {
            check(snapshot.lastUserEnd === previous.snapshot.lastUserEnd)
            return
        }
        val end = snapshot.lastUserEnd ?: return
        if (end.sequence <= (a.snapshot.lastUserEnd?.sequence ?: 0L)) return
        val b = checkNotNull(rig.base)
        val binding = checkNotNull(end.binding)
        check(checkNotNull(rig.t0).data == next && rig.provider.currentIdentityFence() == a.next &&
            snapshot.revision > b.revision && end.sequence > b.userEnd &&
            end.reason == TopicAccessEndReason.IDENTITY_CHANGED && binding == a.snapshot.facts.binding &&
            binding == snapshot.facts.binding && rec.binding(binding) == b.binding.id &&
            binding.ownerUid == a.next.uid && end.ownerUid == a.next.uid &&
            binding.authGeneration == old.fence.identity.authGeneration &&
            end.namespace == old.fence.userAccessEpoch && !snapshot.admitsUse(old.raw.generalLifetime))
        val fact = UserEnd(rec.binding(binding), end.reason.name, end.sequence, rec.ref(end))
        val event = rec.point(USER_END, fact, S64cCurrentCoroutine.job())
        val issued = End(snapshot, fact, event)
        publishedEnd = issued
        check(publication.complete(issued))
    }

    /** 대기 중에도 같은 Job과 dispatcher를 유지한다. 정리 취소는 실제 위임 복귀로 세지 않는다. */
    override suspend fun pull(real: suspend () -> TopicGrantResult): TopicGrantResult {
        rig.requireSerial()
        if (rig.cleaning) return real()
        val job = checkNotNull(currentCoroutineContext()[Job])
        val a = armed
        val p = Pull(job, rec.nowNs(), a != null && seen?.normalRelease != true)
        try {
            if (pulling || (pulls.isNotEmpty() && pulls.last().revised == null)) compete(p)
            pulling = true
            pulls += p
            if (p.withdrawal) {
                val t0 = checkNotNull(rig.t0)
                check(p.requested >= t0.ns)
                val end = if (pulls.size == arm.pulls + 1) publication.await() else checkNotNull(publishedEnd)
                rig.requireSerial()
                check(end === publishedEnd && rec.nowNs() < limit && currentCoroutineContext()[Job] === job)
                p.entered = rec.point(PULL, Ref(rec.ref(p)), job)
            }
            val result = real()
            if (!rig.cleaning) rig.observe("issuer") {
                rig.requireSerial()
                p.result = result
                p.thread = Thread.currentThread()
                check(rig.grantResults.last() === result && S64cCurrentCoroutine.job() === job)
                if (p.withdrawal) {
                    val end = checkNotNull(publishedEnd)
                    val s = result.snapshot
                    if (result.fence != null || s.lastUserEnd !== end.snapshot.lastUserEnd ||
                        s.revision < end.snapshot.revision || s.revision <= arm.snapshot.revision ||
                        s.admitsUse(old.raw.generalLifetime) || s.facts.userAllowed ||
                        s.facts.binding?.let { it.ownerUid == arm.next.uid && it.authGeneration == arm.next.authGeneration } != true ||
                        s.revision != checkNotNull(pulls[arm.pulls].result).snapshot.revision) compete(p)
                    p.issuer = rec.point(ISSUER, Delivery(rec.ref(p), s.revision, end.fact, null, null), job)
                }
            }
            return result
        } catch (t: Throwable) {
            if (!rig.cleaning) rig.noteFailure("pull", t)
            throw t
        } finally {
            pulling = false
        }
    }

    override fun grant(read: GrantRead) {
        rig.requireSerial()
        val p = pulls.lastOrNull() ?: compete(read)
        val result = p.result ?: compete(read)
        if (pulling || read.thread !== p.thread || p.revised != null || rig.grants.last() !== read ||
            S64cCurrentCoroutine.job() !== p.job) compete(read)
        if (!p.withdrawal) {
            val fence = result.fence ?: compete(read)
            if (armed != null && (seen?.normalRelease != true || fence.identity != arm.next ||
                    fence.grant == old.fence.grant)) compete(read)
            if (read.allowed == true && read.fence === fence && read.origin == TopicGrantOrigin.NewContext &&
                p.access == null) p.access = read
            else if (read.allowed == null && p.access != null) p.revised = read
            else compete(read)
            return
        }
        val first = p === pulls[arm.pulls]
        val fact = checkNotNull(p.issuer).data as Delivery
        if (read.allowed != null) {
            if (!first || access != null || read.allowed != false || read.fence !== arm.delivered ||
                read.origin != TopicGrantOrigin.NewContext || field(deliverer, "delivered") !== arm.delivered ||
                rig.grants.size != arm.grants + 1 || field(session, "connection") !== old.live ||
                field(session, "access") != true || field(old.live, "ended") != false) compete(read)
            p.access = read
            val delivery = fact.copy(fence = old.origin.fence, fenceRef = rec.ref(arm.delivered),
                allowed = read.allowed, origin = "NewContext")
            // FanOut의 첫 sink가 post했지만 loop는 아직 실행되지 않았다. C1의 하한은 이 ACCESS다.
            access = cmd.trigger(ACCESS, delivery, p.job)
        } else {
            if (access == null || first != (p.access != null) || read.fence != null || read.origin != null ||
                field(deliverer, "delivered") != null) compete(read)
            p.revised = read
            rec.point(REVISED, fact, p.job)
        }
    }

    override suspend fun lastTab(uid: String, real: suspend () -> FreeTab): FreeTab {
        rig.requireSerial()
        if (rig.cleaning) return real()
        val job = checkNotNull(currentCoroutineContext()[Job])
        val tab = Restore(tabs.size + 1, job)
        val a = armed
        tabs += tab
        try {
            if (restoring) compete(tab)
            restoring = true
            if (a != null) {
                if (tab.call != a.tabs + 1 || uid != a.next.uid || rig.provider.currentIdentityFence() != a.next ||
                    rig.t0 == null || releaseTab.isCompleted || rig.runtime.focus.value != null) compete(tab)
                val request = Tab(tab.call, next, FreeTab.USD.name, null)
                tab.requested = request
                rec.point(TAB_REQUEST, request, job)
                check(rec.nowNs() < limit && !releaseTab.isCompleted)
                tab.waited = true
                rec.point(TAB_WAIT, request, job)
                val exit = releaseTab.await()
                rig.requireSerial()
                check(exit === delegated && rec.nowNs() < limit && !rig.cleaning && currentCoroutineContext()[Job] === job)
                tab.release = exit
            }
            val value = real()
            if (!rig.cleaning) rig.observe("tabReturn") {
                rig.requireSerial()
                tab.result = value
                if (a != null) {
                    check(value == FreeTab.USD && rig.provider.currentIdentityFence() == a.next)
                    val fact = Tab(tab.call, next, value.name, checkNotNull(tab.release).seq)
                    tab.returned = fact
                    check(rec.point(TAB_RETURN, fact, job).ns < limit)
                }
            }
            return value
        } catch (t: Throwable) {
            if (!rig.cleaning) rig.noteFailure("lastTab", t)
            throw t
        } finally {
            restoring = false
        }
    }

    /** cancel 진입 때 W는 이미 socket을 떼었고 T는 아직 connection을 떼지 않았다. */
    private fun transport(): Boolean {
        val w = old.transport
        check(rig.sockets.closings().isEmpty())
        return synchronized(checkNotNull(field(w, "lock"))) {
            check((field(w, "stage") as Enum<*>).name == "FINISHED" && field(w, "socket") == null &&
                field(w, "cancelRequested") == true && field(w, "closeRequested") == false &&
                field(w, "pendingClose") == null)
            field(w, "terminalObserved") as Boolean
        }
    }

    override fun cancelStack(f: S64cMiFixture, job: Job?, frames: Array<StackTraceElement>): List<String> {
        try {
            check(f === rig && !f.cleaning && cancellation == null)
            lifecycle(arm.loop)
            val path = f.pins.path("cancel", frames)
            check(path.size == 9 && path[6].methodName == "access\$handle" && path[6].lineNumber == 432 &&
                path[7].lineNumber == 1858 && job === arm.loop && job === S64cCurrentCoroutine.job())
            check(access != null && pulls[arm.pulls].revised != null && field(session, "access") == false &&
                field(session, "fence") === arm.delivered && field(session, "connection") === old.live &&
                field(session, "grantEpoch") == Math.addExact(old.origin.epoch, 1L) &&
                field(old.live, "ended") == true && field(old.live, "transport") === old.transport &&
                field(old.live, "generation") == old.origin.n && !transport())
            cancellation = path
            return listOf("X.cancel", "W.cancel", "end", "reconsider2686", "dispatch2147", "handle")
        } catch (t: Throwable) {
            if (!f.cleaning) f.noteFailure("cancelPath", t)
            throw t
        }
    }

    override fun delegated(f: S64cMiFixture, event: Event) {
        if (f.cleaning) return
        f.observe("tabRelease") {
            f.requireSerial()
            check(f === rig && cancellation != null && delegated == null && event.kind == DELEGATED &&
                event.data == cmd.renewal.order.wire && event.job == rec.ref(arm.loop) &&
                event.thread == rec.ref(Thread.currentThread()) && S64cCurrentCoroutine.job() === arm.loop &&
                tabs.size == arm.tabs + 1 && restoring && tabs.last().waited && !releaseTab.isCompleted)
            delegated = event
            check(releaseTab.complete(event))
        }
    }

    private fun held(g: BodyGate): Gate {
        val link = rig.audit.link(g)
        val state = rig.audit.gateState(g)
        check(g.query === rig.bodyQuery && g.query.pac === rig.coordinator &&
            g.miMode == S64cI2Measures.MiBodyMode.HOLD && !g.miBodyFailed && g.alive() &&
            link.tag == next && link.query == rec.ref(g.query) && link.gate == rec.ref(g) &&
            g.joined.request.tag(AuthIdentityFence::class.java) == arm.next &&
            state == Gate(link.gate, alive = true, timedOut = false, released = false))
        return state
    }

    private fun ready(): Boolean {
        lifecycle(arm.loop)
        check(rec.nowNs() < limit)
        val gates = rig.m.bodies()
        check(gates.size <= 1)
        val g = gates.singleOrNull()
        if (g != null && g.firstReadEntered) {
            // entered는 Audit callback 직전에 보인다. 두 경계를 모두 확인한다.
            if (rec.prefix().events.none { it.kind == BODY_READ_ENTER }) return false
            held(g)
            if (seen == null) {
                seen = g
                rec.point(DRIVER_SEEN, rig.audit.link(g))
            } else check(seen === g)
        }
        observeFocus()
        if (delegated == null || pulling || seen == null) return false
        val events = rec.prefix().events
        return events.any { it.kind == CLIENT_TERM } && events.any { it.kind == SERVER_TERM } && transport()
    }

    private fun observeFocus(): Boolean {
        rig.requireSerial()
        val restored = rig.runtime.focus.value
        if (restoring && delegated != null) check(rec.nowNs() < limit)
        if (focus == null && restored != null && restored.identity == arm.next) {
            check(restored.tab == FreeTab.USD && !restoring && tabs.size == arm.tabs + 1)
            val tab = tabs.last()
            check(tab.release === delegated && tab.result == restored.tab && tab.job.isCompleted && !tab.job.isCancelled)
            focus = restored
            rec.point(FOCUS, checkNotNull(tab.returned))
        }
        return focus != null && focus === restored
    }

    /** C1. 최초 관측은 Commands가 소유한다. 직전 사본부터 현재까지 완성된 두 결과의 전후를 다시 대조한다. */
    private fun retirements(sample: Boolean = true) {
        if (sample) cmd.observeRetirements() else check(cmd.retirementReads.last() == session.krxRetirementRecords)
        val expected = setOf(KrxSubscriptionRetirement(old.origin.n, cmd.first.order.id, cmd.first.lease),
            KrxSubscriptionRetirement(old.origin.n, cmd.renewal.order.id, null))
        val reads = cmd.retirementReads
        val at = reads.indexOfFirst { it.isNotEmpty() }
        check(at > 0 && reads[at].keys == expected && reads.drop(at).all { it == reads[at] })
        check(reads[at].values.all { it != null && it.wire == KrxRetirementWire.SKIPPED_CLOSED &&
            it.disposition == KrxRetirementDisposition.LOCAL_CONNECTION_ENDED })
        val rows = rec.prefix().events.filter { it.kind == RETIRE }
        check(rows.size == 2 && rows.all { it.seq > checkNotNull(access).seq } &&
            rows.map { it.data }.toSet() == expected.map {
                Retirement(it.requestId, it.leaseId, "SKIPPED_CLOSED", "LOCAL_CONNECTION_ENDED")
            }.toSet())
    }

    private fun pending(): S64cI2Wire.MiPort.Single {
        val h = field(cmd, "single") as S64cI2Wire.MiPort.Single
        check(field(rig.sockets, "single") === h && h.pending === cmd.pending(old) &&
            h.pending.socket === cmd.first.pending.socket && h.pending.answered == null &&
            h.pending.payload == null && !h.pending.refused && h.stopReason == null)
        return h
    }

    /** E의 송신 전 접두는 JOIN까지만 판독한다. 위치 전제는 최초 검사와 beforeCall 모두에서 판독한다. */
    private fun verifyClosed(g: BodyGate) {
        lifecycle(arm.loop)
        paired()
        retirements()
        held(g)
        check(g === seen && rig.m.bodies().single() === g && transport() && cancellation != null &&
            field(session, "connection") == null && field(session, "access") == false &&
            field(session, "fence") === arm.delivered && field(deliverer, "delivered") == null &&
            field(old.live, "ended") == true && field(session, "identityLostFor") == null &&
            field(session, "refusedFor") == null && rig.provider.currentIdentityFence() == arm.next &&
            tabs.size == arm.tabs + 1 && tabs.last().waited && releaseTab.isCompleted &&
            conflicts.isEmpty() && rig.peer.failure == null && rig.peer.all().size == 2)
        val h = pending()
        check(h.attempts == 0 && h.state == Send.NOT_TRIED && h.sendFailure == null)
        val events = rec.prefix().events
        fun one(k: Kind) = events.single { it.kind == k }
        fun ordered(vararg ks: Kind) = ks.map { one(it).seq }.zipWithNext().all { it.first < it.second }
        val wire = cmd.renewal.order.wire
        val c = one(CANCEL).data as Cancel
        val exit = checkNotNull(delegated)
        val end = checkNotNull(publishedEnd)
        val first = pulls[arm.pulls]
        check(c.wire == wire && c.live == old.origin.live && c.ended && one(DELEGATE).data == wire &&
            one(DELEGATED) == exit && one(CANCEL).thread == exit.thread && one(DELEGATE).thread == exit.thread &&
            one(ACCESS) == access && one(USER_END) == end.event && first.access === rig.grants[arm.grants] &&
            one(NOTIFY).seq < end.event.seq && end.event.seq < checkNotNull(first.entered).seq &&
            checkNotNull(first.entered).seq < checkNotNull(first.issuer).seq &&
            checkNotNull(first.issuer).seq < one(ACCESS).seq && first.revised === rig.grants[arm.grants + 1] &&
            ordered(T0, NOTIFY, NOTIFIED) && ordered(ACCESS, CANCEL, DELEGATE, DELEGATED) &&
            ordered(TAB_ARM, T0, TAB_REQUEST, TAB_WAIT, DELEGATED))
        if (!restoring) check(tabs.last().release === exit && one(TAB_RETURN).ns < limit)
        for ((kind, id) in listOf(CLIENT_TERM to wire.delegate, SERVER_TERM to wire.server)) {
            val e = one(kind)
            val t = e.data as Terminal
            check(one(DELEGATE).seq < e.seq && t.endpoint == id && t.detail.isNotBlank() &&
                t.callback in setOf("onClosed", "onFailure"))
        }
        val link = rig.audit.link(g)
        check(ordered(NOTIFY, QUERY, FETCH, IO, EXCHANGE, BODY_READ_ENTER, DRIVER_SEEN) &&
            (one(QUERY).data as Query).ref == link.query && one(QUERY).job == rec.ref(g.query.job) &&
            one(IO).job == rec.ref(checkNotNull(g.ioJob)) && one(BODY_READ_ENTER).job == one(IO).job &&
            listOf(FETCH, IO, EXCHANGE, BODY_READ_ENTER, DRIVER_SEEN).all { one(it).data == link })
        check(events.none { it.kind in setOf(COMPETING, LOOP_FAULT, WIRE_ERROR, UNSUBSCRIBE, UNANSWERED,
            ADMISSION, QUEUED, RECEIVE, DECODE, LISTENER_DONE, ANSWERED, TIMEOUT, RELEASE, BODY_END,
            SEND, SENT_TRUE, SENT_FALSE, SEND_THROW, SIGNAL, SIGNAL_RETURN, CLEANUP) })
        check(rec.nowNs() < limit && rec.problems().isEmpty() && rig.failure == null && !rig.cleaning)
    }

    override suspend fun stimulate(f: S64cMiFixture) {
        check(f === rig)
        f.onRuntime { rotate() }
        val remaining = limit - rec.nowNs()
        check(remaining > 0L)
        withTimeout((remaining + 999_999L) / 1_000_000L) {
            f.await { f.onRuntime { ready() } }
            f.settlement.bindOutstandingCauses(f)
        }
        val g = checkNotNull(seen)
        f.onRuntime {
            f.sockets.auditOtherSends()
            f.sockets.auditPending()
            verifyClosed(g)
            val result = cmd.sendOnce(g) {
                verifyClosed(g)
                rec.nowNs() < limit
            }
            if (result == Send.THROW) f.noteFailure("wireSend",
                checkNotNull((field(cmd, "single") as S64cI2Wire.MiPort.Single).sendFailure))
            check(result == Send.FALSE && cmd.sendAttempts == 1 && pending().state == Send.FALSE)
            check(rec.prefix().events.single { it.kind == SENT_FALSE }.ns < limit)
        }
        withContext(Dispatchers.Default + S64cCurrentCoroutine()) {
            val job = checkNotNull(currentCoroutineContext()[Job])
            check(signalJob == null && S64cCurrentCoroutine.job() === job && f.failure == null)
            val state = held(g)
            signalJob = job
            rec.point(SIGNAL, state, job)
            f.coordinator.onLocalPremiumSignal()
            rec.point(SIGNAL_RETURN, job = job)
            signalReturned = true
        }
        held(g)
        g.open()
        check(g.normalRelease && !g.cleanupRelease && !g.timedOut)
    }

    override suspend fun verifyBoundary(f: S64cMiFixture) {
        check(f === rig && !checked && signalReturned && checkNotNull(seen).normalRelease)
        // 탭 반환과 Focus 복원을 송신의 인위적인 선행 조건으로 만들지 않는다.
        f.await { f.onRuntime { observeFocus() } }
        f.onRuntime { verifyResult() }
    }

    private fun verifyResult() {
        lifecycle(arm.loop)
        retirements()
        val events = rec.prefix().events
        fun one(k: Kind) = events.single { it.kind == k }
        val send = one(SEND)
        val exit = one(SENT_FALSE)
        val signal = one(SIGNAL)
        check(tabs.last().release === delegated && one(TAB_RETURN).ns < limit &&
            one(DELEGATED).seq < one(TAB_RETURN).seq && one(TAB_RETURN).seq < one(FOCUS).seq &&
            one(FOCUS).data == tabs.last().returned && rig.runtime.focus.value === focus)
        check(pending().attempts == 1 && cmd.sendState == Send.FALSE && cmd.preflight?.notTried() == true &&
            send.seq < exit.seq && exit.seq < signal.seq && signal.seq < one(SIGNAL_RETURN).seq &&
            one(SIGNAL_RETURN).seq < one(RELEASE).seq && signal.data == send.gateAtSend &&
            listOf(CLIENT_TERM, SERVER_TERM, DELEGATED).all { one(it).seq < send.seq } &&
            events.none { it.kind in setOf(SENT_TRUE, SEND_THROW, ANSWERED, RECEIVE, DECODE, LISTENER_DONE,
                ADMISSION, QUEUED) })
        // 2초 책임은 실제 SIGNAL 시각과 정상 RELEASE 이후의 전체 자료로 E가 판정한다.
        checked = true
    }

    override fun counts(): Map<Kind, Int> {
        lifecycle(arm.loop)
        paired()
        retirements(sample = false)
        val window = pulls.drop(arm.pulls).takeWhile { it.withdrawal }
        val restored = tabs.drop(arm.tabs)
        val fresh = pulls.drop(arm.pulls + window.size)
        check(checked && !restoring && restored.size == 1 && window.isNotEmpty() &&
            fresh.isNotEmpty() && fresh.all { !it.withdrawal && it.access?.allowed == true } &&
            rig.runtime.focus.value === focus && transport() && pending().state == Send.FALSE &&
            conflicts.isEmpty() && window.all { it.result?.fence == null && it.revised != null } &&
            cancellation != null && delegated != null && restored.single().release === delegated)
        // ③에는 admission 관측기와 큐 제어가 없다. 두 branch의 0은 원 ACK 부재와 실제 설치 상태로 한정한다.
        check(rig.scenario === this && rec.site == Site.I3 && cmd.decoded.none {
            val frame = it.frame
            frame is com.jay.fxi.data.remote.DecodedTopicFrame.Acknowledgement &&
                frame.value.requestId == old.raw.requestId
        })
        fun present(value: Boolean) = if (value) 1 else 0
        return mapOf(TAB_ARM to present(armed != null), TAB_REQUEST to restored.count { it.requested != null },
            TAB_WAIT to restored.count { it.waited }, TAB_RETURN to restored.count { it.returned != null },
            FOCUS to present(focus != null), USER_END to present(publishedEnd != null),
            PULL to window.count { it.entered != null }, ISSUER to window.count { it.result != null },
            ACCESS to window.count { it.access != null }, REVISED to window.count { it.revised != null },
            COMPETING to conflicts.size, DRIVER_SEEN to present(seen != null),
            SIGNAL to present(signalJob != null), SIGNAL_RETURN to present(signalReturned),
            CELL_SENT to 0, CELL_BEFORE to 0, ADMISSION to 0, PARK to 0, PRE to 0, RECHECK to 0,
            QUEUED to 0, AFTER_SIGNAL to 0, RESUME to 0, AT_CANCEL to 0, IDLE to 0, FOREGROUND to 0,
            FOLLOW to 0, LOOP_FAULT to 0)
    }

    override fun releaseForCleanup(f: S64cMiFixture) {
        publication.cancel()
        releaseTab.cancel()
    }
}
