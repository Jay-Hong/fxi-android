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
import com.jay.fxi.data.remote.DecodedTopicFrame
import com.jay.fxi.data.remote.KrxRetirementDisposition
import com.jay.fxi.data.remote.KrxRetirementWire
import com.jay.fxi.data.remote.KrxSubscriptionRetirement
import com.jay.fxi.data.remote.OwnedTopicFocus
import com.jay.fxi.data.remote.TopicGrantOrigin
import com.jay.fxi.data.remote.TopicSessionFence
import com.jay.fxi.domain.model.FreeTab
import java.lang.reflect.Field
import java.lang.reflect.Modifier
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReferenceArray
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout

/**
 * ② 한 실행. 원 loop가 iterator에서 기다리는 동안 다음 재개 runnable 하나를 보관하고, 철회 입력과 원 ACK가
 * inputs에 쌓이는 모습을 수신 API 없이 판독한다. 보관을 푼 뒤 A:2686의 cancel 안에서 Access 한 칸만 소비됐는지,
 * 첫 idle 경계에서 ACK 칸이 소비됐는지, 이어지는 Foreground(false) 하나가 loop에서 처리되는지를 본다.
 */
internal class S64cMiQueue : S64cMiQueuePort {
    override val site = Site.I2
    private val hold = LoopHold()
    override val dispatcher: CoroutineDispatcher get() = hold
    @Volatile private var reader: Reader? = null
    private val read get() = checkNotNull(reader)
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
    /** 송신 준비와 호출의 상한. */
    private val sendLimit get() = minOf(cmd.renewal.ackByNs, Math.addExact(checkNotNull(rig.t0).ns, 1_800_000_000L))
    /** QUEUED까지의 상한. 그 뒤의 신호가 t0 + 2초를 넘지 않게 한다. */
    private val queuedLimit get() = Math.addExact(checkNotNull(rig.t0).ns, 1_900_000_000L)
    /** RESUME 뒤 소비·후속 효과 관측의 상한(설계 §2.2의 별도 2초). */
    @Volatile private var observeLimit: Long? = null
    private val pullLimit get() = observeLimit ?: sendLimit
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

    /** PARK에서 확정한 원 loop·inputs·보관 runnable·대기 칸·iterator. */
    private class Park(val loop: Job, val inputs: Any, val runnable: Runnable, val wait: Long,
        val iterator: Any, val fact: Loop)
    private var park: Park? = null
    private val parked get() = checkNotNull(park)
    /** PRE에서 RECHECK까지, 그리고 송신 뒤 AT_CANCEL까지 새 전달은 경쟁이다. */
    private var frozen = false
    private var pre: Event? = null
    private var recheck: Event? = null
    private var queued: Event? = null
    private var ackCell: Reader.Cell? = null
    private var afterSignal: Event? = null
    private var resumed: Event? = null
    private var atCancel: Event? = null
    private var idle: Event? = null
    private var idleFact: Actor? = null
    private var probe: Event? = null
    private var follow: Event? = null
    /** 최초 IDLE 경계의 판정과 Foreground(false) 인계가 끝났다. [firstIdle]만 쓴다. */
    @Volatile private var firstIdleDone = false
    private val faults = AtomicInteger()

    override fun verifyControl(pins: S64cMiPins) {
        check(pins.site == site && reader == null)
        pins.requireClass(javaClass)
        pins.requireClass(LoopHold::class.java)
        pins.requireClass(Reader::class.java)
        check(hold.javaClass === pins.type(pins.setting("dispatcher")) &&
            Reader::class.java === pins.type(pins.setting("reader")))
        val r = Reader(pins)
        // layout SET은 calibrate가 돌려준 배치 서술 문자열의 SHA-256(소문자 16진수)이다.
        check(r.library == pins.setting("coroutines") && S64cMiRecorder.digest(r.calibrate()) == pins.setting("layout"))
        hold.verify()
        reader = r
    }

    override fun shutdown() = hold.shutdown()

    override suspend fun install(f: S64cMiFixture) {
        check(!::rig.isInitialized && f.scenario === this && f.pins.site == site && reader != null)
        rig = f
        f.pins.requireClass(S64cMiBoundaryTest::class.java)
        hold.fault = { job ->
            faults.incrementAndGet()
            f.rec.point(LOOP_FAULT, Ref(f.rec.ref(job)), job)
        }
    }

    /** runtime 직렬 context이거나, RESUME runnable 직후 같은 executor 작업(최초 IDLE 경계)이어야 한다. */
    private fun serial() {
        if (!hold.atBoundary()) rig.requireSerial()
    }

    private fun compete(subject: Any): Nothing {
        serial()
        conflicts += subject
        rec.point(COMPETING, Ref(rec.ref(subject)))
        error("MI/competing")
    }

    /** FOREGROUND 전에는 true, 그 뒤에는 false가 원 상태다. */
    private fun lifecycle(loop: Job, foregrounded: Boolean = probe == null) {
        serial()
        if (field(session, "loop") !== loop || !loop.isActive || !rig.runtimeJob.isActive ||
            field(session, "stopped") != false || field(session, "foreground") != foregrounded ||
            field(session, "online") != true || field(rig.runtime, "stopped") != false ||
            (park != null && field(session, "inputs") !== parked.inputs)) compete(loop)
    }

    /** RESUME 전까지 보관한 runnable이 그대로이고 실행되지 않았다. */
    private fun held() {
        rig.requireSerial()
        val p = parked
        check(resumed == null && hold.held() === p.runnable && hold.heldJob === p.loop && hold.releases == 0 &&
            faults.get() == 0 && field(session, "loop") === p.loop && field(session, "inputs") === p.inputs)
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

    private fun senders(): Long = read.senders(parked.inputs)

    // ---- 판독 -----------------------------------------------------------------------------

    private fun slot(c: Reader.Cell): Slot {
        val e = c.element
        val segment = rec.ref(c.segment)
        val state = if (c.state === read.buffered) "BUFFERED" else "NOT_BUFFERED/" + read.name(c.state)
        if (e == null) return Slot(c.index, segment, c.offset, 0, "null", state)
        val element = rec.ref(e)
        return when (e.javaClass.name) {
            ACCESS_CLASS -> Slot(c.index, segment, c.offset, element, "Access", state,
                fenceRef = field(e, "fence")?.let(rec::ref), allowed = field(e, "allowed") as Boolean,
                origin = field(e, "origin")?.javaClass?.simpleName)
            TRANSPORT_CLASS -> {
                val event = field(e, "event")
                val frame = if (event?.javaClass?.name == RECEIVED_CLASS) field(event, "frame") else null
                Slot(c.index, segment, c.offset, element, "Transport." + (event?.javaClass?.simpleName ?: "null"),
                    state, n = field(e, "generation") as Long, frame = frame?.let(rec::ref),
                    value = (frame as? DecodedTopicFrame.Acknowledgement)?.value?.let(rec::ref))
            }
            else -> Slot(c.index, segment, c.offset, element, e.javaClass.simpleName, state)
        }
    }

    /** 한 번의 판독. 채널 상태와 같은 순간의 원 live·현재 connection을 함께 읽는다. */
    private fun snapshot(): Pair<Queue, Reader.Snap> {
        rig.requireSerial()
        val p = parked
        val snap = read.read(p.inputs)
        val queue = Queue(p.fact, snap.receivers, snap.senders, Math.toIntExact(snap.close),
            snap.active().map(::slot), rec.ref(old.live), field(old.live, "ended") == true,
            field(session, "connection")?.let(rec::ref))
        return queue to snap
    }

    /** 서로 독립인 두 판독. 같은지는 판정기가 본다. */
    private fun reads(): Pair<Reads, Reader.Snap> {
        val (before, _) = snapshot()
        val (after, raw) = snapshot()
        return Reads(before, after) to raw
    }

    private fun actor(receivers: Long): Actor {
        val loop = parked.loop
        return Actor(parked.fact, receivers, loop.isActive, field(session, "stopped") == true,
            field(session, "foreground") == true, field(old.live, "ended") == true,
            field(session, "connection")?.let(rec::ref))
    }

    // ---- 준비 -----------------------------------------------------------------------------

    /** 원 loop가 iterator에서 기다리는 칸을 확인하고, 같은 값 setOnline(true) 한 번이 만든 재개 하나를 보관한다. */
    private fun parkLoop(loop: Job) {
        rig.requireSerial()
        check(park == null && hold.held() == null)
        val inputs = checkNotNull(field(session, "inputs"))
        check(inputs.javaClass === read.channel)
        val before = read.stable(inputs)
        check(before.close == 0L && before.receivers == Math.addExact(before.senders, 1L))
        val s = before.senders
        val waiting = checkNotNull(before.cell(s))
        val iterator = checkNotNull(waiting.state)
        check(waiting.element == null && iterator.javaClass === read.iterator)
        val thread = Thread.currentThread()
        hold.arm(loop)
        try {
            rig.runtime.setOnline(true)
        } finally {
            hold.disarm()
        }
        val runnable = checkNotNull(hold.held())
        val after = read.stable(inputs)
        val handoff = checkNotNull(after.cell(s))
        check(hold.heldJob === loop && hold.heldThread === thread && hold.releases == 0 && faults.get() == 0 &&
            after.close == 0L && after.senders == s + 1 && after.receivers == before.receivers &&
            handoff.segment === waiting.segment && handoff.offset == waiting.offset &&
            handoff.element == null && handoff.state === read.doneRcv && field(session, "online") == true &&
            field(session, "loop") === loop && field(session, "inputs") === inputs)
        val fact = Loop(rec.ref(loop), rec.ref(inputs), rec.ref(runnable), s)
        park = Park(loop, inputs, runnable, s, iterator, fact)
        rec.point(PARK, fact, loop)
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
        check(field(session, "connection") === old.live && field(old.live, "ended") == false &&
            field(session, "access") == true)
        parkLoop(loop)
        val fresh = AuthIdentityFence(identity.uid, Math.addExact(identity.authGeneration, 1L))
        armed = Arm(snapshot, delivered, loop, fresh, pulls.size, f.grants.size, tabs.size)
        rec.point(TAB_ARM, Ref(arm.tabs))
        Unit
    }

    private fun rotate() {
        val b = checkNotNull(rig.base)
        val s = arm.snapshot
        lifecycle(arm.loop)
        held()
        check(rig.coordinator.accessSnapshot === s && b.binding.id == rec.binding(checkNotNull(s.facts.binding)) &&
            b.revision == s.revision && b.userEnd == (s.lastUserEnd?.sequence ?: 0L) &&
            b.fenceRef == rec.ref(arm.delivered) && field(deliverer, "delivered") === arm.delivered &&
            pulls.size == arm.pulls && rig.grants.size == arm.grants && tabs.size == arm.tabs &&
            !pulling && !restoring && publishedEnd == null && field(session, "access") == true &&
            rig.runtime.focus.value == OwnedTopicFocus(old.fence.identity, FreeTab.USD) &&
            senders() == parked.wait + 1)
        rig.rotate()
        check(checkNotNull(rig.t0).data == next && rig.provider.currentIdentityFence() == arm.next)
    }

    // ---- 철회 공급 --------------------------------------------------------------------------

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
            if (pulling || (pulls.isNotEmpty() && pulls.last().revised == null) || frozen) compete(p)
            pulling = true
            pulls += p
            if (p.withdrawal) {
                val t0 = checkNotNull(rig.t0)
                check(p.requested >= t0.ns)
                val end = if (pulls.size == arm.pulls + 1) publication.await() else checkNotNull(publishedEnd)
                rig.requireSerial()
                check(end === publishedEnd && rec.nowNs() < pullLimit && currentCoroutineContext()[Job] === job)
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
                    // TSC가 아직 이 결과의 입력을 넣기 전이다. I0이면 a, 이후 Ii면 a+i+1이어야 한다.
                    p.issuer = rec.point(ISSUER, Delivery(rec.ref(p), s.revision, end.fact, null, senders()), job)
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

    /** FanOut은 TSC sink 다음에 이 sink를 부른다. senders는 TSC가 방금 넣은 입력까지 센다. */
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
                allowed = read.allowed, origin = "NewContext", senders = senders())
            // ②의 C1 하한은 이 ACCESS가 아니라 보관한 loop를 푸는 RESUME이다.
            access = rec.point(ACCESS, delivery, p.job)
        } else {
            if (access == null || first != (p.access != null) || read.fence != null || read.origin != null ||
                field(deliverer, "delivered") != null) compete(read)
            p.revised = read
            rec.point(REVISED, fact.copy(senders = senders()), p.job)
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
                check(rec.nowNs() < sendLimit && !releaseTab.isCompleted)
                tab.waited = true
                rec.point(TAB_WAIT, request, job)
                val exit = releaseTab.await()
                rig.requireSerial()
                check(exit === delegated && rec.nowNs() < checkNotNull(observeLimit) && !rig.cleaning &&
                    currentCoroutineContext()[Job] === job)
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
                    check(rec.point(TAB_RETURN, fact, job).ns < checkNotNull(observeLimit))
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

    // ---- 종료 경계 --------------------------------------------------------------------------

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

    /** A:2686의 cancel 안, CANCEL 표시 뒤·DELEGATE 앞. Access 한 칸만 소비되고 ACK[b]가 그대로인지 판독한다. */
    override fun cancelStack(f: S64cMiFixture, job: Job?, frames: Array<StackTraceElement>): List<String> {
        try {
            check(f === rig && !f.cleaning && cancellation == null && resumed != null && atCancel == null && frozen)
            lifecycle(arm.loop)
            val path = f.pins.path("cancel", frames)
            check(path.size == 9 && path[6].methodName == "access\$handle" && path[6].lineNumber == 432 &&
                path[7].lineNumber == 1858 && job === arm.loop && job === S64cCurrentCoroutine.job())
            check(access != null && pulls[arm.pulls].revised != null && field(session, "access") == false &&
                field(session, "fence") === arm.delivered && field(session, "connection") === old.live &&
                field(session, "grantEpoch") == Math.addExact(old.origin.epoch, 1L) &&
                field(old.live, "ended") == true && field(old.live, "transport") === old.transport &&
                field(old.live, "generation") == old.origin.n && !transport())
            check(field(session, "loop") === parked.loop && field(session, "inputs") === parked.inputs &&
                hold.held() == null && hold.releases == 1 && faults.get() == 0)
            cancellation = path
            val (reads, _) = reads()
            atCancel = rec.point(AT_CANCEL, reads, job)
            val stacked = (checkNotNull(queued).data as Reads).after
            val expected = stacked.copy(receivers = stacked.receivers + 1,
                slots = stacked.slots.drop(1), ended = true)
            check(reads.before == expected && reads.after == expected)
            frozen = false
            return listOf("X.cancel", "W.cancel", "end", "reconsider2686", "dispatch2147", "handle")
        } catch (t: Throwable) {
            if (!f.cleaning) f.noteFailure("cancelPath", t)
            throw t
        }
    }

    private fun resumeHealthy(): Boolean {
        // 다른 스레드가 먼저 실패를 기록했으면 예외 없이 false로 끝낸다. 예외는 호출부 observe가 기록 문제로 남긴다.
        if (rig.failure != null) return false
        check(!rig.cleaning && rec.problems().isEmpty() &&
            rig.hooks.miClockFailure == null && rig.peer.failure == null && faults.get() == 0)
        rig.m.trace.assertHealthy()
        val events = rec.prefix().events
        val effectKinds = setOf(RESERVE2, RESERVE3, RESERVED, RESERVE_THROW, PROCESS, ABANDON,
            HANDOVER, APPLY_ACK, COMMAND_FINISHED, ON_ACK)
        if (events.any { it.kind in effectKinds || (it.kind == QUERY && (it.data as? Query)?.origin == "SCHEDULED") }) {
            rig.noteFailure("resumeEffect", IllegalStateException("MI/resumeEffect"))
            return false
        }
        val gate = checkNotNull(seen)
        held(gate)
        check(!gate.query.job.isCancelled && gate.ioJob?.isCancelled == false)
        check(rig.sockets.closings().isEmpty() && cmd.discards.none { it.failed } &&
            cmd.decoded.none { it.frame is DecodedTopicFrame.RequestFailure })
        retirements(sample = false)
        // 정산 포트에 넣지 않는다. Fixture.kt 줄이 밀리면 I3에 고정한 Fixture class 바이트가 바뀐다.
        (rig.settlement as S64cMiSettlement).requireQueueResumeHealth()

        val forbidden = setOf(WIRE_ERROR, UNSUBSCRIBE, UNANSWERED, SENT_FALSE, SEND_THROW, ADMISSION,
            COMPETING, LOOP_FAULT, TIMEOUT, RELEASE, BODY_END, CELL_SENT, CELL_BEFORE, TAB_RETURN, FOCUS,
            JOB_STATE, POST)
        check(events.none { it.kind in forbidden })
        fun one(kind: Kind) = events.single { it.kind == kind }
        for (kind in listOf(CONNECT, QUERY, SEND, SENT_TRUE, ANSWERED, RECEIVE, LISTENER_DONE,
            CANCEL, AT_CANCEL, DELEGATED)) one(kind)
        val resume = one(RESUME)
        val delegate = one(DELEGATE)
        check(events.none {
            (it.kind == CLIENT_TERM || it.kind == SERVER_TERM) && it.seq < delegate.seq ||
                it.kind in setOf(DISCARD, DISCARDED, JOB_DONE) &&
                (it.seq < resume.seq || it.ns >= cmd.renewal.ackByNs)
        })
        val base = checkNotNull(rig.base)
        val ack = (one(DECODE).data as Frame).value
        var rotated = false
        for (event in events) {
            when (val fact = event.data) {
                is Publication -> check(fact.marker != cmd.renewal.cmd.marker &&
                    fact.ack != ack && fact.reason != "REJECTION" &&
                    (event.kind != PUBLICATION || fact.reason != "QUERY"))
                is View -> {
                    check(fact.old == base.view.old && (fact.fresh == null || fact.fresh == Ledger(null, emptySet())) &&
                        fact.rejected == base.view.rejected && fact.withheld == null && fact.reopen == null)
                    if (fact.key == base.view.key) {
                        check(!rotated && fact == base.view)
                    } else {
                        check(fact.phase in setOf("NONE", "OPEN") && fact.permit >= base.view.permit)
                        rotated = true
                    }
                }
            }
        }
        check(one(SIGNAL).ns - checkNotNull(rig.t0).ns <= 2_000_000_000L &&
            rec.nowNs() < checkNotNull(observeLimit) && rec.problems().isEmpty())
        return true
    }

    override fun delegated(f: S64cMiFixture, event: Event) {
        // 확정된 실패가 있으면 검사도 기록도 하지 않는다. 기록 문제가 생기면 Fixture가 최초 중단 접두를 판정하지 않는다.
        if (f.cleaning || f.failure != null) return
        f.observe("tabRelease") {
            f.requireSerial()
            check(f === rig && cancellation != null && atCancel != null && !frozen && delegated == null &&
                event.kind == DELEGATED && event.data == cmd.renewal.order.wire && event.job == rec.ref(arm.loop) &&
                event.thread == rec.ref(Thread.currentThread()) && S64cCurrentCoroutine.job() === arm.loop &&
                tabs.size == arm.tabs + 1 && restoring && tabs.last().waited && !releaseTab.isCompleted &&
                rec.nowNs() < checkNotNull(observeLimit))
            if (!resumeHealthy()) return@observe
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

    /** 송신 준비: 실제 hold, USER_END와 철회 전달 한 묶음, 탭 대기. 보관한 loop는 그대로다. */
    private fun ready(): Boolean {
        lifecycle(arm.loop)
        held()
        check(rec.nowNs() < sendLimit)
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
        if (seen == null || pulling || publishedEnd == null || access == null) return false
        val window = pulls.drop(arm.pulls)
        if (window.isEmpty() || window.last().revised == null) return false
        return tabs.size == arm.tabs + 1 && tabs.last().waited
    }

    private fun observeFocus(): Boolean {
        rig.requireSerial()
        val restored = rig.runtime.focus.value
        if (restoring && delegated != null) check(rec.nowNs() < checkNotNull(observeLimit))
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
        check(rows.size == 2 && rows.all { it.seq > checkNotNull(resumed).seq } &&
            rows.map { it.data }.toSet() == expected.map {
                Retirement(it.requestId, it.leaseId, "SKIPPED_CLOSED", "LOCAL_CONNECTION_ENDED")
            }.toSet())
    }

    private fun single(): S64cI2Wire.MiPort.Single {
        val h = field(cmd, "single") as S64cI2Wire.MiPort.Single
        check(field(rig.sockets, "single") === h && h.pending === cmd.pending(old) &&
            h.pending.socket === cmd.first.pending.socket)
        return h
    }

    private fun unsent(): S64cI2Wire.MiPort.Single = single().also { h ->
        check(h.pending.answered == null && h.pending.payload == null && !h.pending.refused && h.stopReason == null &&
            h.attempts == 0 && h.state == Send.NOT_TRIED && h.sendFailure == null)
    }

    /** 송신 전 전제. 최초 확인과 Wire의 beforeCall에서 같은 함수로 다시 판독한다. */
    private fun verifyOpen(g: BodyGate) {
        lifecycle(arm.loop)
        held()
        paired()
        held(g)
        cmd.observeRetirements()
        check(cmd.retirementReads.last().isEmpty())
        cmd.active(old)
        val end = checkNotNull(publishedEnd)
        check(g === seen && rig.m.bodies().single() === g && cancellation == null && delegated == null &&
            atCancel == null && field(session, "connection") === old.live && field(session, "access") == true &&
            field(session, "fence") === old.fence && field(deliverer, "delivered") == null &&
            field(old.live, "ended") == false && field(session, "identityLostFor") == null &&
            field(session, "refusedFor") == null && rig.provider.currentIdentityFence() == arm.next &&
            tabs.size == arm.tabs + 1 && tabs.last().waited && !releaseTab.isCompleted && !pulling &&
            conflicts.isEmpty() && rig.peer.failure == null && rig.peer.all().size == 2 &&
            rig.sockets.closings().isEmpty())
        unsent()
        val events = rec.prefix().events
        fun one(k: Kind) = events.single { it.kind == k }
        fun ordered(vararg ks: Kind) = ks.map { one(it).seq }.zipWithNext().all { it.first < it.second }
        val first = pulls[arm.pulls]
        check(one(ACCESS) == access && one(USER_END) == end.event && first.access === rig.grants[arm.grants] &&
            first.revised === rig.grants[arm.grants + 1] && one(NOTIFY).seq < end.event.seq &&
            end.event.seq < checkNotNull(first.entered).seq &&
            checkNotNull(first.entered).seq < checkNotNull(first.issuer).seq &&
            checkNotNull(first.issuer).seq < one(ACCESS).seq && ordered(PARK, TAB_ARM, T0, NOTIFY, NOTIFIED) &&
            ordered(T0, TAB_REQUEST, TAB_WAIT))
        val link = rig.audit.link(g)
        check(ordered(NOTIFY, QUERY, FETCH, IO, EXCHANGE, BODY_READ_ENTER, DRIVER_SEEN) &&
            (one(QUERY).data as Query).ref == link.query && one(QUERY).job == rec.ref(g.query.job) &&
            one(IO).job == rec.ref(checkNotNull(g.ioJob)) && one(BODY_READ_ENTER).job == one(IO).job &&
            listOf(FETCH, IO, EXCHANGE, BODY_READ_ENTER, DRIVER_SEEN).all { one(it).data == link })
        check(events.none { it.kind in setOf(COMPETING, LOOP_FAULT, WIRE_ERROR, UNSUBSCRIBE, UNANSWERED,
            ADMISSION, QUEUED, RECEIVE, DECODE, LISTENER_DONE, ANSWERED, TIMEOUT, RELEASE, BODY_END,
            SEND, SENT_TRUE, SENT_FALSE, SEND_THROW, SIGNAL, SIGNAL_RETURN, CLEANUP, CANCEL, DELEGATE,
            DELEGATED, CLIENT_TERM, SERVER_TERM, RETIRE, AFTER_SIGNAL, RESUME, AT_CANCEL, IDLE, FOREGROUND,
            FOLLOW, DISCARD, DISCARDED, JOB_DONE, JOB_STATE, POST, TAB_RETURN, FOCUS, CELL_SENT, CELL_BEFORE) })
        check(rec.nowNs() < sendLimit && rec.problems().isEmpty() && rig.failure == null && !rig.cleaning)
    }

    /** PRE와 RECHECK. 활성 구간은 Access 하나와 같은 철회의 AccessRevised뿐이어야 하며, 판정은 판정기가 한다. */
    private fun freeze(): Queue {
        check(pre == null && recheck == null && !frozen)
        val (reads, _) = reads()
        pre = rec.point(PRE, reads)
        frozen = true
        val window = pulls.drop(arm.pulls)
        recheck = rec.point(RECHECK, Tail(senders(), window.size,
            Math.subtractExact(rig.grants.size, arm.grants), if (pulling) 1 else 0))
        return reads.before
    }

    /** 원 RECEIVE·DECODE·LISTENER_DONE과 같은 F. 아직이면 null. loop는 계속 보관 중이어야 한다. */
    private fun decoded(): DecodedTopicFrame.Acknowledgement? {
        lifecycle(arm.loop)
        held()
        check(cancellation == null && rec.nowNs() < queuedLimit)
        val events = rec.prefix().events
        val done = events.filter { it.kind == LISTENER_DONE }
        check(done.size <= 1)
        if (done.isEmpty()) return null
        val decode = events.single { it.kind == DECODE }.data as Frame
        val frame = cmd.decoded.map { it.frame }.filterIsInstance<DecodedTopicFrame.Acknowledgement>()
            .filter { it.value.requestId == old.raw.requestId }.single()
        check(rec.ref(frame) == decode.frame && rec.ref(frame.value) == decode.value)
        return frame
    }

    /**
     * ACK[b]가 PRE 구간 뒤에 한 칸으로 쌓였는가. 두 판독이 모두 PRE와 똑같으면 아직이다.
     * 그 밖의 모양은 한 번 기록하고 다시 읽지 않는다.
     */
    private fun queued(before: Queue, frame: DecodedTopicFrame.Acknowledgement): Queue? {
        lifecycle(arm.loop)
        held()
        check(cancellation == null && rec.nowNs() < queuedLimit)
        val (reads, raw) = reads()
        if (reads.before == before && reads.after == before) return null
        queued = rec.point(QUEUED, reads)
        val q = reads.after
        val ack = checkNotNull(q.slots.lastOrNull())
        check(reads.before == q && q == before.copy(senders = before.senders + 1, slots = before.slots + ack))
        check(ack.index == before.senders && ack.type == "Transport.Received" && ack.frame == rec.ref(frame) &&
            ack.value == rec.ref(frame.value) && ack.n == old.origin.n && ack.state == "BUFFERED")
        val cell = checkNotNull(raw.cell(ack.index))
        val element = checkNotNull(cell.element)
        check(element.javaClass.name == TRANSPORT_CLASS && field(checkNotNull(field(element, "event")), "frame") === frame)
        ackCell = cell
        return q
    }

    /**
     * 최초 IDLE 경계. RESUME으로 돌려준 runnable이 반환된 직후 같은 executor 작업 안에서 한 번 실행된다. 그래서
     * 그 runnable이 예약한 다른 작업(취소된 명령의 정리와 그 CommandDone, 탭 복귀 등)보다 먼저 판독한다. 이
     * 경계에서 loop가 원 iterator로 기다리지 않으면 표본을 중단한다. 같은 작업 안에서 Foreground(false) 하나를
     * 넣고 그 대기 칸으로 인계됐는지 확인한다.
     */
    private fun firstIdle() {
        if (rig.failure != null) return
        check(hold.atBoundary() && idle == null && !firstIdleDone)
        // held()가 lock을 먼저 잡는다. release()가 lock 안에서 제출·계수를 마친 뒤 releases를 읽는다.
        check(hold.held() == null && hold.releases == 1 && faults.get() == 0 && !frozen)
        if (!resumeHealthy()) return
        val p = parked
        val snap = read.stable(p.inputs)
        val waiting = checkNotNull(snap.cell(snap.senders))
        check(snap.receivers == snap.senders + 1 && waiting.element == null && waiting.state === p.iterator)
        lifecycle(p.loop)
        val cell = checkNotNull(ackCell)
        val (element, state) = read.slot(cell.segment, cell.offset)
        check(delegated != null && atCancel != null && element == null &&
            state === read.doneRcv && snap.receivers > cell.index && snap.close == 0L &&
            field(old.live, "ended") == true && field(session, "connection") !== old.live &&
            field(session, "foreground") == true)
        val fact = actor(snap.receivers)
        idleFact = fact
        idle = rec.point(IDLE, fact)
        probe = rec.point(FOREGROUND, p.fact)
        if (!resumeHealthy()) return
        rig.runtime.setForeground(false)
        val handoff = read.stable(p.inputs)
        val delivered = checkNotNull(handoff.cell(waiting.index))
        check(handoff.close == 0L && handoff.senders == snap.senders + 1 && handoff.receivers == snap.receivers &&
            delivered.segment === waiting.segment && delivered.offset == waiting.offset &&
            delivered.element == null && delivered.state === read.doneRcv)
        firstIdleDone = true
    }

    /** 최초 IDLE 경계의 판정과 인계가 끝났는가. 판정은 [firstIdle]이 한다. */
    private fun idled(): Boolean {
        rig.requireSerial()
        check(rec.nowNs() < checkNotNull(observeLimit))
        return firstIdleDone
    }

    /** Foreground(false)가 loop에서 처리됐다. 아니면 false. receiver와 foreground 밖의 loop 상태는 IDLE과 같아야 한다. */
    private fun follow(): Boolean {
        rig.requireSerial()
        check(rec.nowNs() < checkNotNull(observeLimit))
        if (field(session, "foreground") != false) return false
        lifecycle(parked.loop, foregrounded = false)
        val snap = read.stable(parked.inputs)
        val before = checkNotNull(idleFact)
        val later = actor(snap.receivers)
        check(snap.close == 0L && later.receivers > before.receivers &&
            later == before.copy(receivers = later.receivers, foreground = false))
        follow = rec.point(FOLLOW, later)
        return true
    }

    private suspend fun until(end: Long, ready: suspend () -> Boolean) {
        val remaining = end - rec.nowNs()
        check(remaining > 0L)
        withTimeout((remaining + 999_999L) / 1_000_000L) { rig.await(ready) }
        check(rec.nowNs() < end)
    }

    override suspend fun stimulate(f: S64cMiFixture) {
        check(f === rig)
        f.onRuntime { rotate() }
        val remaining = sendLimit - rec.nowNs()
        check(remaining > 0L)
        withTimeout((remaining + 999_999L) / 1_000_000L) {
            f.await { f.onRuntime { ready() } }
            f.settlement.bindOutstandingCauses(f)
        }
        val g = checkNotNull(seen)
        val before = f.onRuntime {
            f.sockets.auditOtherSends()
            f.sockets.auditPending()
            check(ready())
            verifyOpen(g)
            val q = freeze()
            val result = cmd.sendOnce(g) {
                verifyOpen(g)
                val (current, _) = reads()
                check(current.before == q && current.after == q &&
                    pulls.drop(arm.pulls).size == q.slots.size - 1)
                rec.nowNs() < sendLimit
            }
            if (result == Send.THROW) f.noteFailure("wireSend", checkNotNull(single().sendFailure))
            check(result == Send.TRUE && cmd.sendAttempts == 1 && single().state == Send.TRUE)
            check(rec.prefix().events.single { it.kind == SENT_TRUE }.ns < sendLimit)
            q
        }
        var frame: DecodedTopicFrame.Acknowledgement? = null
        until(queuedLimit) { f.onRuntime { decoded()?.also { frame = it } != null } }
        val ack = checkNotNull(frame)
        var stacked: Queue? = null
        until(queuedLimit) { f.onRuntime { queued(before, ack)?.also { stacked = it } != null } }
        val q = checkNotNull(stacked)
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
        f.onRuntime {
            lifecycle(arm.loop)
            held()
            check(cancellation == null && delegated == null)
            val (reads, _) = reads()
            afterSignal = rec.point(AFTER_SIGNAL, reads)
            check(reads.before == q && reads.after == q)
            val p = parked
            val event = cmd.trigger(RESUME, p.fact, p.loop)
            resumed = event
            observeLimit = Math.addExact(event.ns, 2_000_000_000L)
            check(hold.release(cleanup = false) { f.observe("firstIdle") { firstIdle() } } === p.runnable &&
                hold.releases == 1)
        }
        val limit = checkNotNull(observeLimit)
        until(limit) { f.onRuntime { idled() } }
        until(limit) { f.onRuntime { follow() } }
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
        fun ordered(vararg ks: Kind) = ks.map { one(it).seq }.zipWithNext().all { it.first < it.second }
        val send = one(SEND)
        val limit = checkNotNull(observeLimit)
        check(tabs.last().release === delegated && one(TAB_RETURN).ns < limit &&
            one(DELEGATED).seq < one(TAB_RETURN).seq && one(TAB_RETURN).seq < one(FOCUS).seq &&
            one(FOCUS).data == tabs.last().returned && rig.runtime.focus.value === focus)
        check(single().attempts == 1 && cmd.sendState == Send.TRUE && cmd.preflight?.notTried() == true &&
            one(SIGNAL).data == send.gateAtSend && one(IDLE) == idle && one(FOLLOW) == follow &&
            ordered(PRE, RECHECK, SEND, SENT_TRUE, LISTENER_DONE, QUEUED, SIGNAL, SIGNAL_RETURN, AFTER_SIGNAL,
                RESUME, CANCEL, AT_CANCEL, DELEGATE, DELEGATED, IDLE, FOREGROUND, FOLLOW, RELEASE) &&
            one(FOLLOW).ns < limit &&
            events.none { it.kind in setOf(SENT_FALSE, SEND_THROW, ADMISSION, COMPETING, LOOP_FAULT) })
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
            rig.runtime.focus.value === focus && transport() && single().state == Send.TRUE &&
            conflicts.isEmpty() && window.all { it.result?.fence == null && it.revised != null } &&
            cancellation != null && delegated != null && restored.single().release === delegated &&
            hold.held() == null && hold.releases == 1 && !frozen)
        // ②의 원 ACK는 정확히 하나 decode됐고 inputs에 한 번 쌓였다. admission 관측기는 없다.
        check(rig.scenario === this && rec.site == Site.I2 && cmd.decoded.count {
            val frame = it.frame
            frame is DecodedTopicFrame.Acknowledgement && frame.value.requestId == old.raw.requestId
        } == 1)
        fun present(value: Any?) = if (value != null) 1 else 0
        return mapOf(TAB_ARM to present(armed), TAB_REQUEST to restored.count { it.requested != null },
            TAB_WAIT to restored.count { it.waited }, TAB_RETURN to restored.count { it.returned != null },
            FOCUS to present(focus), USER_END to present(publishedEnd),
            PULL to window.count { it.entered != null }, ISSUER to window.count { it.result != null },
            ACCESS to window.count { it.access != null }, REVISED to window.count { it.revised != null },
            COMPETING to conflicts.size, DRIVER_SEEN to present(seen),
            SIGNAL to present(signalJob), SIGNAL_RETURN to if (signalReturned) 1 else 0,
            CELL_SENT to 0, CELL_BEFORE to 0, ADMISSION to 0, PARK to present(park), PRE to present(pre),
            RECHECK to present(recheck), QUEUED to present(queued), AFTER_SIGNAL to present(afterSignal),
            RESUME to present(resumed), AT_CANCEL to present(atCancel), IDLE to present(idle),
            FOREGROUND to present(probe), FOLLOW to present(follow), LOOP_FAULT to faults.get())
    }

    /** 정리에서는 보관한 runnable을 한 번 돌려준다. 이것은 RESUME이 아니다. */
    override fun releaseForCleanup(f: S64cMiFixture) {
        publication.cancel()
        releaseTab.cancel()
        hold.release(cleanup = true)
    }

    /**
     * ②의 runtime 직렬 dispatcher. 단일 daemon thread가 한 번에 하나의 runnable만 실행한다. arm 동안
     * context[Job]이 지정한 loop Job과 같은 첫 dispatch 하나만 보관하고 나머지는 바로 넣는다. 보관과 해제는
     * 이 예약 경계에서만 하며 실행 중인 runnable이나 thread를 멈추지 않는다. Delay는 구현하지 않는다.
     */
    internal class LoopHold : CoroutineDispatcher() {
        private val threads = AtomicInteger()
        private val executor: ExecutorService = Executors.newSingleThreadExecutor { work ->
            threads.incrementAndGet()
            Thread(work, "mi-queue-runtime").apply { isDaemon = true }
        }
        private val lock = Any()
        private var target: Job? = null
        private var kept: Runnable? = null
        @Volatile var heldJob: Job? = null
            private set
        @Volatile var heldThread: Thread? = null
            private set
        @Volatile var releases = 0
            private set
        @Volatile var cleanupReleases = 0
            private set
        @Volatile var fault: ((Job) -> Unit)? = null
        /** [verify]가 확인한 유일한 실행 thread. */
        @Volatile private var worker: Thread? = null
        /** [release]의 afterRun이 실행 중임을 그 thread에서만 표시한다. */
        private val boundary = ThreadLocal<Boolean>()

        override fun dispatch(context: CoroutineContext, block: Runnable) {
            val job = context[Job]
            var faulted: Job? = null
            synchronized(lock) {
                val t = target
                if (t != null && job === t && kept == null) {
                    kept = block
                    target = null
                    heldJob = job
                    heldThread = Thread.currentThread()
                    return
                }
                // 보관 중 같은 Job의 dispatch가 또 오면 정상 경로가 아니다. 실행은 막지 않고 기록한다.
                if (job != null && kept != null && job === heldJob) faulted = job
            }
            try {
                faulted?.let { j -> fault?.invoke(j) }
            } finally {
                executor.execute(block)
            }
        }

        fun arm(job: Job) = synchronized(lock) {
            check(kept == null && target == null && heldJob == null && releases == 0)
            target = job
        }

        fun disarm() = synchronized(lock) { target = null }

        fun held(): Runnable? = synchronized(lock) { kept }

        /**
         * 보관한 runnable 하나를 같은 executor에 한 번 넣는다. 없으면 null. afterRun이 있으면 같은 executor 작업
         * 안에서 runnable 바로 뒤에 실행하므로 그 사이에 다른 작업이 끼지 않는다. 넣기에 실패하면 보관을 유지한다.
         */
        fun release(cleanup: Boolean, afterRun: (() -> Unit)? = null): Runnable? = synchronized(lock) {
            target = null
            val r = kept ?: return null
            if (afterRun == null) executor.execute(r) else executor.execute {
                r.run()
                boundary.set(true)
                try {
                    afterRun()
                } finally {
                    boundary.remove()
                }
            }
            kept = null
            if (cleanup) cleanupReleases++ else releases++
            r
        }

        /** [release]의 afterRun 안이며 유일한 실행 thread일 때만 true다. */
        fun atBoundary(): Boolean = boundary.get() == true && Thread.currentThread() === worker

        /** 실행 thread는 하나뿐이어야 한다. 아직 없으면 하나를 띄워 이름과 수를 확인한다. */
        fun verify() {
            val seen = java.util.concurrent.CompletableFuture<Thread>()
            executor.execute { seen.complete(Thread.currentThread()) }
            val thread = seen.get(5, TimeUnit.SECONDS)
            check(threads.get() == 1 && thread.isDaemon && thread.name == "mi-queue-runtime")
            worker = thread
        }

        /** 보관 작업이 남아 있으면 한 번 돌려주고, 이미 넣은 작업까지 처리하는 종료를 5초까지 기다린다. */
        fun shutdown() {
            synchronized(lock) {
                release(cleanup = true)
                executor.shutdown()
            }
            check(executor.awaitTermination(5, TimeUnit.SECONDS) && threads.get() <= 1)
        }
    }

    /**
     * inputs의 비소비 판독기. 수신·iterator 생성·drain·재삽입을 하지 않고 승인된 클래스의 필드만 읽는다.
     * 판독 모형은 생성 시 별도 채널에 서로 다른 두 객체를 넣어 대조한다.
     */
    internal class Reader(pins: S64cMiPins) {
        class Cell(val index: Long, val segment: Any, val offset: Int, val element: Any?, val state: Any?)
        class Snap(val senders: Long, val close: Long, val receivers: Long, val send: Any, val receive: Any,
            val cells: List<Cell>) {
            fun cell(index: Long): Cell? = cells.singleOrNull { it.index == index }
            fun active(): List<Cell> = cells.filter { it.index >= receivers && it.index < senders }
            fun same(o: Snap): Boolean = senders == o.senders && close == o.close && receivers == o.receivers &&
                send === o.send && receive === o.receive && cells.size == o.cells.size && cells.zip(o.cells).all { (p, q) ->
                    p.index == q.index && p.segment === q.segment && p.offset == q.offset &&
                        p.element === q.element && p.state === q.state
                }
        }

        val channel: Class<*> = pins.type(CHANNEL)
        private val segmentType: Class<*> = pins.type(SEGMENT)
        private val kt: Class<*> = pins.type(CHANNEL_KT)
        val iterator: Class<*> = pins.type(ITERATOR)
        private val base: Class<*> = pins.type(SEGMENT_BASE)
        private val node: Class<*> = pins.type(NODE)
        private val symbol: Class<*> = pins.type(SYMBOL)
        val library: String

        init {
            val locations = listOf(channel, segmentType, kt, iterator, base, node, symbol)
                .map { checkNotNull(checkNotNull(checkNotNull(it.protectionDomain).codeSource).location).toExternalForm() }
            check(locations.distinct().size == 1 && locations.first().startsWith("file:"))
            library = locations.first().substringAfterLast('/')
            check(segmentType.superclass === base && base.superclass === node)
        }

        private fun declared(c: Class<*>, name: String, static: Boolean, type: Class<*>? = null): Field =
            c.getDeclaredField(name).also {
                check(Modifier.isStatic(it.modifiers) == static && (type == null || it.type == type))
                it.isAccessible = true
            }

        private val sendersField = declared(channel, "sendersAndCloseStatus\$volatile", false, java.lang.Long.TYPE)
        private val receiversField = declared(channel, "receivers\$volatile", false, java.lang.Long.TYPE)
        private val sendSegment = declared(channel, "sendSegment\$volatile", false)
        private val receiveSegment = declared(channel, "receiveSegment\$volatile", false)
        private val data = declared(segmentType, "data", false, AtomicReferenceArray::class.java)
        private val id = declared(base, "id", false, java.lang.Long.TYPE)
        private val nextField = declared(node, "_next\$volatile", false)
        private val symbolName = declared(symbol, "symbol", false, String::class.java)
        private val segmentSize: Int = declared(kt, "SEGMENT_SIZE", true, Integer.TYPE).getInt(null)
        private val shift: Int = declared(kt, "SENDERS_CLOSE_STATUS_SHIFT", true, Integer.TYPE).getInt(null)
        private val mask: Long = declared(kt, "SENDERS_COUNTER_MASK", true, java.lang.Long.TYPE).getLong(null)
        val buffered: Any = checkNotNull(declared(kt, "BUFFERED", true).get(null))
        val doneRcv: Any = checkNotNull(declared(kt, "DONE_RCV", true).get(null))

        init {
            check(segmentSize > 0 && shift in 1..62 && mask == (1L shl shift) - 1L && symbol.isInstance(buffered) &&
                symbol.isInstance(doneRcv) && buffered !== doneRcv)
        }

        fun stable(ch: Any): Snap {
            val first = read(ch)
            val second = read(ch)
            check(first.same(second))
            return second
        }

        fun read(ch: Any): Snap {
            check(ch.javaClass === channel)
            val sc = sendersField.getLong(ch)
            val senders = sc and mask
            val close = sc ushr shift
            val receivers = receiversField.getLong(ch)
            val send = checkNotNull(sendSegment.get(ch))
            val receive = checkNotNull(receiveSegment.get(ch))
            check(segmentType.isInstance(send) && segmentType.isInstance(receive))
            val top = maxOf(senders, receivers)
            val lastId = if (top == 0L) 0L else (top - 1) / segmentSize
            var segment: Any? = if (id.getLong(send) <= id.getLong(receive)) send else receive
            val cells = mutableListOf<Cell>()
            var previous = -1L
            while (segment != null && segmentType.isInstance(segment)) {
                val sid = id.getLong(segment)
                check(sid > previous)
                previous = sid
                if (sid > lastId) break
                val array = array(segment)
                check(array.length() == 2 * segmentSize)
                for (i in 0 until segmentSize) {
                    val index = sid * segmentSize + i
                    if (index < top) cells += Cell(index, segment, i, array.get(i * 2), array.get(i * 2 + 1))
                }
                segment = nextField.get(segment)
            }
            val indices = cells.map { it.index }.toSet()
            for (i in receivers until senders) check(i in indices)
            return Snap(senders, close, receivers, send, receive, cells)
        }

        /** sendersAndCloseStatus의 senders 카운터 한 번 읽기. */
        fun senders(ch: Any): Long {
            check(ch.javaClass === channel)
            return sendersField.getLong(ch) and mask
        }

        /** 보존한 segment 객체의 칸을 목록을 다시 걷지 않고 읽는다. */
        fun slot(segment: Any, offset: Int): Pair<Any?, Any?> {
            check(segmentType.isInstance(segment) && offset in 0 until segmentSize)
            val array = array(segment)
            return array.get(offset * 2) to array.get(offset * 2 + 1)
        }

        @Suppress("UNCHECKED_CAST")
        private fun array(segment: Any) = data.get(segment) as AtomicReferenceArray<Any?>

        fun name(v: Any?): String = when {
            v == null -> "null"
            symbol.isInstance(v) -> symbolName.get(v) as String
            else -> v.javaClass.simpleName
        }

        /**
         * 별도 UNLIMITED 채널에 서로 다른 두 객체를 넣고 한 번 받는다. 순서, 활성 구간, 소비 뒤 제외,
         * 칸 배치(원소 2i·상태 2i+1), BUFFERED·DONE_RCV의 뜻을 대조하고 배치 서술을 돌려준다.
         */
        fun calibrate(): String {
            val probe = Channel<Any>(Channel.UNLIMITED)
            try {
                check(probe.javaClass === channel)
                val a = Any()
                val b = Any()
                check(a !== b && probe.trySend(a).isSuccess && probe.trySend(b).isSuccess)
                val first = stable(probe)
                val x = first.active()
                check(first.senders == 2L && first.receivers == 0L && first.close == 0L && x.size == 2 &&
                    x[0].index == 0L && x[0].element === a && x[0].state === buffered && x[0].offset == 0 &&
                    x[1].index == 1L && x[1].element === b && x[1].state === buffered && x[1].offset == 1 &&
                    x[0].segment === x[1].segment && id.getLong(x[0].segment) == 0L)
                val array = array(x[0].segment)
                check(array.get(0) === a && array.get(1) === buffered && array.get(2) === b && array.get(3) === buffered)
                check(probe.tryReceive().getOrNull() === a)
                val second = stable(probe)
                val y = second.active()
                val used = checkNotNull(second.cell(0))
                check(second.senders == 2L && second.receivers == 1L && second.close == 0L && y.size == 1 &&
                    y[0].index == 1L && y[0].element === b && y[0].state === buffered && y[0].segment === x[1].segment &&
                    used.segment === x[0].segment && used.element == null && used.state === doneRcv)
            } finally {
                probe.cancel()
            }
            return "segment=$segmentSize;shift=$shift;stride=2;element=0;state=1;" +
                "buffered=${name(buffered)};done=${name(doneRcv)}"
        }
    }

    private companion object {
        const val ACCESS_CLASS = "com.jay.fxi.data.remote.SessionInput\$Access"
        const val TRANSPORT_CLASS = "com.jay.fxi.data.remote.SessionInput\$Transport"
        const val RECEIVED_CLASS = "com.jay.fxi.data.remote.TopicTransportEvent\$Received"
        const val CHANNEL = "kotlinx.coroutines.channels.BufferedChannel"
        const val SEGMENT = "kotlinx.coroutines.channels.ChannelSegment"
        const val CHANNEL_KT = "kotlinx.coroutines.channels.BufferedChannelKt"
        const val ITERATOR = "kotlinx.coroutines.channels.BufferedChannel\$BufferedChannelIterator"
        const val SEGMENT_BASE = "kotlinx.coroutines.internal.Segment"
        const val NODE = "kotlinx.coroutines.internal.ConcurrentLinkedListNode"
        const val SYMBOL = "kotlinx.coroutines.internal.Symbol"
    }
}
