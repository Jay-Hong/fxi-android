package com.jay.fxi.budget

import com.jay.fxi.budget.S64cAssembly.field
import com.jay.fxi.budget.S64cMiCommands.Attempt
import com.jay.fxi.budget.S64cMiCommands.FirstPath
import com.jay.fxi.budget.S64cMiEvidence.*
import com.jay.fxi.budget.S64cMiEvidence.Kind.*
import com.jay.fxi.data.auth.AuthIdentityFence
import com.jay.fxi.data.entitlements.AccessFence
import com.jay.fxi.data.entitlements.EntitlementsIdentity
import com.jay.fxi.data.entitlements.EntitlementsOutcome
import com.jay.fxi.data.entitlements.EntitlementsResult
import com.jay.fxi.data.entitlements.EntitlementsSource
import com.jay.fxi.data.entitlements.KrxContestView
import com.jay.fxi.data.entitlements.KrxSessionStamp
import com.jay.fxi.data.entitlements.PremiumAccessCoordinator
import com.jay.fxi.data.entitlements.PremiumAccessState
import com.jay.fxi.data.entitlements.QueryOrigin
import com.jay.fxi.data.entitlements.RecheckSchedule
import com.jay.fxi.data.entitlements.RefreshIntent
import com.jay.fxi.data.entitlements.TopicAccessEndReason
import com.jay.fxi.data.entitlements.TopicAccessSnapshot
import com.jay.fxi.data.entitlements.TopicRejectionLedger
import com.jay.fxi.data.entitlements.TopicRejectionReservation
import com.jay.fxi.data.entitlements.confirmsPremiumFor
import com.jay.fxi.data.remote.DecodedTopicFrame
import com.jay.fxi.data.remote.KrxAttemptSource
import com.jay.fxi.data.remote.TopicGrantOrigin
import com.jay.fxi.data.remote.TopicGrantToken
import com.jay.fxi.data.remote.TopicSessionCoordinator
import com.jay.fxi.data.remote.TopicSnapshotOutcome
import com.jay.fxi.data.remote.TopicSubscribeCommand
import com.jay.fxi.domain.model.TopicSubscriptionSnapshot
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.Continuation
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.Job
import kotlinx.coroutines.ThreadContextElement
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** 실행별 원 자료. 원 객체와 스택은 메모리 안에만 둔다. 외부 실패 경계는 Fixture.observe/execute다. */
internal class S64cMiSettlement : S64cMiSettlementPort {
    private lateinit var rig: S64cMiFixture
    private val pac get() = rig.coordinator
    private val m get() = rig.m
    private val rec get() = rig.rec
    private val cmd get() = rig.commands
    private val session get() = rig.session
    private val audit get() = rig.audit
    private val topics get() = rig.general + rig.k
    private val serial = AtomicInteger()
    private val busy = AtomicInteger()
    private val windowClosed = AtomicBoolean()
    private val wrapped = AtomicBoolean()
    private val restores = mutableListOf<() -> Unit>()
    private val pacClass = PremiumAccessCoordinator::class.java.name
    private val tClass = TopicSessionCoordinator::class.java.name
    private val cClass = TopicSubscribeCommand::class.java.name

    private class Point(val seq: Int, val ns: Long, val job: Job?, val thread: Thread,
        val frames: List<StackTraceElement>) {
        fun at(owner: String, method: String, line: Int) = frames.any {
            it.className == owner && it.methodName.substringBefore('-').substringBefore('$') == method &&
                it.lineNumber == line
        }
        fun path(owner: String, name: String) = frames.any {
            (it.className == owner || it.className.startsWith(owner + '$')) &&
                (it.methodName.split('$').any { n -> n.substringBefore('-') == name } ||
                    it.className.removePrefix(owner).split('$').any { n -> n.substringBefore('-') == name })
        }
    }
    private fun point(job: Job?, frames: Array<StackTraceElement> = Thread.currentThread().stackTrace) =
        Point(serial.incrementAndGet(), rec.nowNs(), job, Thread.currentThread(), frames.toList())

    private fun <T> List<T>.copyLocked(): List<T> = synchronized(this) { toList() }
    private fun observe(where: String, block: () -> Unit) = rig.observe(where) {
        busy.incrementAndGet()
        try {
            check(!windowClosed.get())
            block()
        } finally { busy.decrementAndGet() }
    }

    private class Start(val copy: S64cQueryStart, val at: Point, val snapshot: TopicAccessSnapshot,
        val binding: Binding, val registration: Any)
    private class Fetch(val link: S64cFetchLink, val enter: Point, val premium: Boolean) {
        @Volatile var result: EntitlementsResult? = null
        @Volatile var exit: Point? = null
    }
    private class Identity(val enter: Point) {
        @Volatile var result: EntitlementsIdentity? = null
        @Volatile var exit: Point? = null
    }
    private class Answer(val order: Long, val fence: AccessFence, val identity: EntitlementsIdentity,
        val outcome: EntitlementsOutcome, val before: Point)
    private class Apply(val order: Long, val intent: RefreshIntent, val active: Boolean, val at: Point,
        val snapshot: TopicAccessSnapshot, val probe: Long)
    private class PublicRead(val raw: S64cMiAudit.Published, val at: Point, val probe: Long,
        val contest: KrxContestView, val registered: Map<Long, Any>) {
        val snapshot get() = raw.snapshot
    }
    private val starts = CopyOnWriteArrayList<Start>()
    private val fetches = CopyOnWriteArrayList<Fetch>()
    private val identities = CopyOnWriteArrayList<Identity>()
    private val answers = CopyOnWriteArrayList<Answer>()
    private val applies = CopyOnWriteArrayList<Apply>()
    private val publications = CopyOnWriteArrayList<PublicRead>()
    private val mutex get() = field(pac, "mutex") as Mutex
    private fun probeEpoch() = field(pac, "probeEpoch") as Long
    private fun registrations(): Map<Long, Any> {
        check(mutex.isLocked)
        return (field(pac, "inFlightQueries") as Map<*, *>).entries.associate {
            (it.key as Long) to checkNotNull(it.value)
        }
    }
    private fun registered() = registrations().keys.toSet()
    private fun binding(snapshot: TopicAccessSnapshot, probe: Long): Binding {
        val facts = snapshot.facts
        val id = checkNotNull(facts.binding)
        return Binding(rec.ref(pac), rec.binding(id), facts.decisionGeneration, probe,
            Fence(rec.uid(id.ownerUid), id.authGeneration))
    }

    override fun source(real: EntitlementsSource): EntitlementsSource {
        check(wrapped.compareAndSet(false, true))
        return object : EntitlementsSource by real {
            override suspend fun fetch(freshPremium: Boolean): EntitlementsResult {
                val context = currentCoroutineContext()
                var read: Fetch? = null
                observe("sourceEntry") {
                    val link = checkNotNull(context[S64cFetchLink])
                    val io = checkNotNull(context[Job])
                    check(link.ioJob === io && link.trace === m.trace && link.query.pac === pac)
                    read = Fetch(link, point(io), freshPremium).also { fetches += it }
                }
                try {
                    val value = real.fetch(freshPremium)
                    observe("sourceReturn") { checkNotNull(read).result = value }
                    return value
                } finally {
                    observe("sourceExit") { checkNotNull(read).exit = point(context[Job]) }
                }
            }

            override suspend fun currentIdentity(): EntitlementsIdentity? {
                val job = currentCoroutineContext()[Job]
                var read: Identity? = null
                observe("identityEntry") { read = Identity(point(checkNotNull(job))).also { identities += it } }
                try {
                    val value = real.currentIdentity()
                    observe("identityReturn") { checkNotNull(read).result = value }
                    return value
                } finally {
                    observe("identityExit") { checkNotNull(read).exit = point(job) }
                }
            }
        }
    }

    private lateinit var queryHook: (S64cQueryStart) -> Unit
    private lateinit var beforeHook: suspend (Long, AccessFence, EntitlementsIdentity, EntitlementsOutcome) -> Unit
    private lateinit var applyHook: (Long, RefreshIntent, Boolean) -> Unit

    override fun install(f: S64cMiFixture) {
        check(!::rig.isInitialized && wrapped.get() && f.settlement === this)
        rig = f
        check(m.pac === pac && m.queries.isEmpty() && m.published.isEmpty() && !rig.issuerJob.children.any())
        val oldQuery = m.queryObserver
        queryHook = { start ->
            oldQuery?.invoke(start)
            observe("queryStart") {
                val snapshot = pac.accessSnapshot
                check(mutex.isLocked && start.pac === pac && start.order in registered())
                check(snapshot.facts.decisionGeneration == field(pac, "decisionGeneration"))
                val registration = registrations().getValue(start.order)
                check(field(registration, "binding") == probeEpoch() && field(registration, "intent") == start.intent &&
                    field(registration, "scheduledJob") === (if (start.origin == QueryOrigin.SCHEDULED) start.job else null))
                starts += Start(start, point(start.job), snapshot, binding(snapshot, probeEpoch()), registration)
                timersLocked()
            }
        }
        m.queryObserver = queryHook
        restores += {
            check(m.queryObserver === queryHook)
            m.queryObserver = oldQuery
        }
        val oldBefore = pac.beforeAnswerAppliedForTest
        beforeHook = { order, fence, identity, outcome ->
            oldBefore?.invoke(order, fence, identity, outcome)
            val job = currentCoroutineContext()[Job]
            observe("answerBefore") { answers += Answer(order, fence, identity, outcome, point(checkNotNull(job))) }
        }
        pac.beforeAnswerAppliedForTest = beforeHook
        restores += {
            check(pac.beforeAnswerAppliedForTest === beforeHook)
            pac.beforeAnswerAppliedForTest = oldBefore
        }
        val oldApply = pac.onAnswerForTest
        applyHook = { order, intent, active ->
            oldApply?.invoke(order, intent, active)
            observe("answerApply") {
                val p = point(checkNotNull(S64cCurrentCoroutine.job()))
                check(mutex.isLocked && order in registered() && p.at(pacClass, "apply", 2211))
                check(starts.single { it.copy.order == order }.registration === registrations().getValue(order))
                applies += Apply(order, intent, active, p, pac.accessSnapshot, probeEpoch())
                timersLocked()
                audit.checkpoint()
            }
        }
        pac.onAnswerForTest = applyHook
        restores += {
            check(pac.onAnswerForTest === applyHook)
            pac.onAnswerForTest = oldApply
        }
    }

    private fun installed() = restores.size == 3 && m.queryObserver === queryHook &&
        pac.beforeAnswerAppliedForTest === beforeHook && pac.onAnswerForTest === applyHook

    override fun restore() {
        val cleanup = S64cAssembly.Cleanup()
        for (undo in restores.asReversed()) cleanup.attempt { undo() }
        restores.clear()
        cleanup.finish()
    }

    override fun published(snapshot: TopicAccessSnapshot, job: Job?, frames: Array<StackTraceElement>) {
        check(!windowClosed.get() && mutex.isLocked && pac.accessSnapshot === snapshot)
        val p = point(checkNotNull(job), frames)
        val raw = audit.publications().last()
        check(raw.snapshot === snapshot && raw.job === job && p.at(pacClass, "publishAccessSnapshotLocked", 3417))
        check(snapshot.revision == (publications.lastOrNull()?.snapshot?.revision ?: 0L) + 1)
        rememberRejection(p)
        publications += PublicRead(raw, p, probeEpoch(), checkNotNull(pac.krxContestView), registrations())
        timersLocked()
    }

    // withContext 복귀 중 보이는 자식은 승인된 실제 continuation의 부모만 좇는다.
    private fun belongs(job: Job?, owner: Job): Boolean {
        if (job === owner) return true
        if (job == null) return false
        val scope = rig.pins.type("kotlinx.coroutines.internal.ScopeCoroutine")
        if (!scope.isInstance(job)) return false
        rig.pins.requireClass(job.javaClass)
        val continuation = field(job, "uCont") as Continuation<*>
        rig.pins.requireClass(continuation.javaClass)
        return continuation.context[Job] === owner
    }

    private fun startFor(q: S64cQueryStart): Start {
        val start = starts.single { it.copy.order == q.order }
        check(S64cMiAudit.Start(q).paired(S64cMiAudit.Start(start.copy)))
        check(q.pac === pac && start.at.job === q.job && start.at.path(pacClass, "refresh"))
        return start
    }

    private fun applied(q: S64cQueryStart): Apply {
        val s = startFor(q)
        val read = fetches.single { it.link.query === q }
        val answer = answers.single { it.order == q.order }
        val actual = read.result as EntitlementsResult.Answered
        val apply = applies.single { it.order == q.order }
        check(read.premium == q.intent.canGrantPremium && read.enter.job === read.link.ioJob &&
            checkNotNull(read.exit).job === read.enter.job && s.at.seq < read.enter.seq &&
            read.enter.seq < checkNotNull(read.exit).seq && checkNotNull(read.exit).seq < answer.before.seq &&
            answer.before.seq < apply.at.seq)
        check(answer.before.job === q.job && belongs(apply.at.job, q.job) &&
            answer.identity === actual.identity && answer.outcome === actual.outcome &&
            answer.fence == s.snapshot.facts.recordFence && actual.identity == s.snapshot.facts.binding &&
            apply.intent == q.intent && apply.active == (actual.outcome is EntitlementsOutcome.StableActive) &&
            binding(apply.snapshot, apply.probe) == s.binding)
        return apply
    }

    private fun decision(p: PublicRead): S64cQueryStart {
        val stack = p.at.frames.filter { it.className == pacClass }
        val publish = stack.indexOfFirst { it.methodName == "publishLocked" && it.lineNumber == 2755 }
        val decide = stack.indexOfFirst { it.methodName == "decideLocked" && it.lineNumber == 2604 }
        val caller = stack.indexOfFirst { it.methodName.contains("decideAnswer") && it.lineNumber == 2270 }
        check(publish >= 0 && decide > publish && caller > decide && p.at.at(pacClass, "apply", 2284))
        val order = checkNotNull(p.contest.reapproval.truthfulOrder)
        val q = fetches.single { it.link.query.order == order }.link.query
        val start = startFor(q)
        val a = applied(q)
        val read = identities.single { it.enter.path(pacClass, "apply") && it.enter.at(pacClass, "apply", 2281) &&
            it.enter.seq in (a.at.seq + 1) until p.at.seq && it.enter.job === q.job }
        val answer = answers.single { it.order == q.order }
        val loads = m.loads.copyLocked().filter { it.job === q.job && it.rejection == null }
        val entry = loads.single { "refresh" in it.provenance && "apply" !in it.provenance }
        val applied = loads.single { "apply" in it.provenance }
        check(entry !== applied && listOf(entry, applied).all { it.returnedSame && it.mutexHeld &&
            it.probeEpoch == start.binding.probe && it.record.fence() == answer.fence })
        check(entry.returned <= q.startedAt && applied.entered >= a.at.ns / 1_000_000L &&
            applied.returned <= read.enter.ns / 1_000_000L)
        check(p.registered[order] === start.registration && belongs(p.at.job, q.job) && read.result == answer.identity &&
            checkNotNull(read.exit).seq < p.at.seq && checkNotNull(read.exit).job === q.job)
        check(p.snapshot.revision == a.snapshot.revision + 1 && p.snapshot.facts.binding == answer.identity &&
            p.snapshot.facts.recordFence == answer.fence && p.probe == start.binding.probe &&
            p.snapshot.facts.decisionGeneration - start.binding.epoch in 0L..1L)
        check(a.active && (answer.outcome as EntitlementsOutcome.StableActive).krxVisible &&
            p.snapshot.facts.userAllowed && p.snapshot.facts.capabilityAllowed)
        return q
    }

    private class Cause(val fact: Publication, val query: S64cQueryStart?)
    private val causes = linkedMapOf<PublicRead, Cause>()
    private fun queryCause(q: S64cQueryStart) =
        Cause(Publication(startFor(q).binding, rec.ref(q), "QUERY", null, null), q)

    private fun rejectionAt(at: Point): TopicRejectionReservation {
        val active = field(m, "rejectionJobs") as Map<*, *>
        val calls = synchronized(active) { active.map { (job, r) -> job as Job to r as TopicRejectionReservation } }
        return calls.single { (job, _) -> belongs(at.job, job) }.second
    }

    private val rejectionReads = CopyOnWriteArrayList<Pair<Point, TopicRejectionReservation>>()

    private fun rememberRejection(at: Point) {
        if (at.path(pacClass, "onTopicRejected")) rejectionReads += at to rejectionAt(at)
    }

    private fun rejection(at: Point, b: Binding): Cause {
        val r = rejectionReads.single { it.first === at }.second
        check(m.reservations.copyLocked().single { it.reservation === r }.arity in 2..3)
        return Cause(Publication(b, null, "REJECTION", r.marker?.let(rec::ref), null), null)
    }

    private fun Point.identityWrite() =
        (at(pacClass, "onIdentityChanged", 561) || at(pacClass, "onIdentityChanged", 562)) &&
            at(pacClass + "\$Authoritative", "setValue", 307) && at(pacClass, "republishEffectiveLocked", 3476)

    private fun classify(read: PublicRead, window: List<PublicRead>): Cause {
        val b = checkNotNull(rig.base)
        val at = read.at
        val s = read.snapshot
        val facts = s.facts
        val id = checkNotNull(facts.binding)
        val next = b.binding.fence.copy(g = Math.addExact(b.binding.fence.g, 1L))
        fun actual() = binding(s, read.probe)
        // 서로 같은 identity, 세대 또는 decideLocked 하나만으로 QUERY로 승격하지 않는다.
        check(!at.path(pacClass, "resolveCandidateLocked") && !at.path(pacClass, "releaseCandidateLocked") &&
            !at.path(pacClass, "holdUnreadableLossLocked") && !at.path(pacClass, "lossRecoveryRoundLocked"))
        if (at.path(pacClass, "onTopicRejected")) return rejection(at, actual())
        if (at.path(pacClass, "decideLocked")) return queryCause(decision(read))
        if (at.at(pacClass, "onIdentityChanged", 555)) {
            val end = checkNotNull(s.lastUserEnd)
            val replacement = window.single { it.at.identityWrite() &&
                it.at.job === at.job && it.snapshot.revision == s.revision + 1 }
            val cause = binding(replacement.snapshot, replacement.probe)
            check(read === window.first() && s.revision == b.revision + 1 &&
                end.binding == id && end.reason == TopicAccessEndReason.IDENTITY_CHANGED && end.sequence > b.userEnd &&
                rec.binding(id) == b.binding.id && read.probe == b.binding.probe &&
                cause.epoch == facts.decisionGeneration && cause.epoch == b.binding.epoch + 1 &&
                cause.probe == b.binding.probe + 1 && cause.fence == next &&
                replacement.snapshot.lastUserEnd === end && !replacement.snapshot.facts.userAllowed)
            return Cause(Publication(cause, null, "BINDING", null, null), null)
        }
        val cause = actual()
        check(cause.fence == next && cause.id != b.binding.id)
        when {
            at.identityWrite() -> {
                check(window.first().at.job === at.job && window.first().at.at(pacClass, "onIdentityChanged", 555))
            }
            at.at(pacClass, "issueTopicGrantLocked", 1889) -> {
                val context = checkNotNull(facts.issuedFor)
                check(facts.tokenStanding && facts.userAllowed && facts.token != null &&
                    facts.token != cmd.original.fence.grant && context.identity == id &&
                    context.generation == cause.epoch && context.access == facts.recordFence?.copy(krxCapabilityEpoch = null))
            }
            at.path(pacClass, "runPropagationProbe") && !at.path(pacClass, "apply") &&
                !at.path(pacClass, "refresh") -> {
                check(probeEntries().single().enter.job === at.job)
                return Cause(Publication(cause, null, "SIGNAL", null, null), null)
            }
            else -> error("MI/publicationOrigin")
        }
        return Cause(Publication(cause, null, "BINDING", null, null), null)
    }

    // issuer의 직접 자식만 최초 실행부터 보존한다. 재개, IO 자식과 NonCancellable을 새 probe로 세지 않는다.
    private object IssuerKey : CoroutineContext.Key<IssuerObserver>
    private class Root(val job: Job, val begin: Long) {
        @Volatile var ended: Long? = null
        @Volatile var failure: String? = null
    }
    private val roots = CopyOnWriteArrayList<Root>()
    private val running = AtomicInteger()
    private fun installedRig() = ::rig.isInitialized
    private inner class IssuerObserver : AbstractCoroutineContextElement(IssuerKey), ThreadContextElement<Boolean> {
        override fun updateThreadContext(context: CoroutineContext): Boolean {
            if (!installedRig() || rig.cleaning) return false
            running.incrementAndGet()
            observe("issuerRun") {
                val job = checkNotNull(context[Job])
                if (rig.issuerJob.children.any { it === job } && roots.none { it.job === job }) {
                    val root = Root(job, rec.nowNs())
                    roots += root
                    job.invokeOnCompletion { failure ->
                        observe("issuerEnd") {
                            check(root.ended == null)
                            root.failure = failure?.javaClass?.name
                            root.ended = rec.nowNs()
                        }
                    }
                }
            }
            return true
        }
        override fun restoreThreadContext(context: CoroutineContext, oldState: Boolean) {
            if (oldState) running.decrementAndGet()
        }
    }
    override val issuerObserver: ThreadContextElement<Boolean> = IssuerObserver()

    private class TimerRead(val ns: Long, val hold: Job?, val approval: Job?, val deadline: Long?,
        val holdSeq: Long, val probe: Long)
    private val handovers = CopyOnWriteArrayList<Pair<Point, Effect>>()
    private val timerReads = CopyOnWriteArrayList<TimerRead>()
    private class Schedule(val at: Point, val millis: Long, val binding: Binding, val revision: Long,
        val attempt: Int, val floor: Long?, val pending: Job?, val inFlight: Set<Long>)
    private val scheduleReads = CopyOnWriteArrayList<Schedule>()
    private val approvalReads = CopyOnWriteArrayList<Schedule>()
    private val floors = mutableListOf<S64cI2Measures.Floor>()
    private val approvedTimers = mutableListOf<Job>()
    private val confirmed = mutableListOf<Job>()

    private fun timersLocked(): TimerRead {
        check(mutex.isLocked)
        val c = checkNotNull(pac.krxContestView)
        return TimerRead(rec.nowNs(), field(pac, "holdTimer") as Job?, field(pac, "reapprovalTimer") as Job?,
            field(pac, "reapprovalTimerDeadline") as Long?, c.state.holdSeq, probeEpoch()).also { timerReads += it }
    }

    override fun pacClock(at: Long, job: Job?, frames: Array<StackTraceElement>) {
        if (!::rig.isInitialized) return
        check(!windowClosed.get())
        if (frames.any { it.className == pacClass && it.methodName == "handOverKrxLocked" && it.lineNumber == 2980 } &&
            frames.any { it.className == pacClass && it.methodName == "hideKrxContestLocked" && it.lineNumber == 3090 }) {
            val p = point(checkNotNull(job), frames)
            val ledger = field(pac, "rejectionLedger") as TopicRejectionLedger
            val r = rejectionAt(p)
            check(ledger.pendingReservations().any { it === r })
            check(mutex.isLocked && m.reservations.copyLocked().single { it.reservation === r }.arity in 2..3 &&
                p.at(pacClass, "stepContestLocked", 3047) &&
                (listOf(2042, 2061, 2084).count { p.at(pacClass, "onTopicRejected", it) } +
                    listOf(p.at(pacClass + "\$onTopicRejected\$3\$decision\$1", "invokeSuspend", 2099))
                        .count { it }) == 1)
            val fact = Effect(rec.grant(r.grant), r.marker?.let(rec::ref), r.order, rec.ref(r))
            handovers += p to fact
            audit.privateEffect(HANDOVER, fact)
        }
        val schedule = frames.any { it.className == RecheckSchedule::class.java.name && it.methodName == "schedule" }
        val approval = frames.any { it.className == pacClass && it.lineNumber == 3222 }
        if (!schedule && !approval) return
        val s = checkNotNull(field(pac, "schedule"))
        check(mutex.isLocked)
        val p = point(checkNotNull(job), frames)
        val b = binding(pac.accessSnapshot, probeEpoch())
        rememberRejection(p)
        timersLocked()
        if (schedule) {
            check((field(s, "mutex") as Mutex).isLocked)
            scheduleReads += Schedule(p, at, b, field(s, "revision") as Long, field(s, "consecutiveAttempts") as Int,
                field(s, "earliestAllowedAtMillis") as Long?, field(s, "pending") as Job?, registered())
        } else {
            // schedule 필드에는 접근하지 않는다. 별도 deadline의 원인 후보만 저장한다.
            approvalReads += Schedule(p, at, b, -1L, -1, null, null, registered())
        }
    }

    private fun timerCause(s: Schedule): Cause {
        val p = s.at
        check(!p.path(pacClass, "resolveCandidateLocked") && !p.path(pacClass, "candidateRecoveryRoundLocked"))
        if (p.path(pacClass, "onTopicRejected")) return rejection(p, s.binding)
        if (p.path(pacClass, "apply") || p.path(pacClass, "settleDemandLocked")) {
            val q = fetches.map { it.link.query }.single { it.order in s.inFlight && belongs(p.job, it.job) }
            check(applied(q).at.seq < p.seq && startFor(q).binding == s.binding)
            return queryCause(q)
        }
        check(p.path(pacClass, "refresh") && !p.path(pacClass, "decideLocked") &&
            probeEntries().single().enter.job === p.job)
        return Cause(Publication(s.binding, null, "SIGNAL", null, null), null)
    }

    private suspend fun bindArms(reads: List<Schedule>, timer: TimerRead) {
        val arms = audit.arms()
        val source = m.arms.copyLocked()
        check(source.size >= reads.size && arms.size >= reads.size)
        for ((i, r) in reads.withIndex()) {
            val a = arms[i]
            val raw = source[i]
            check(a.job === r.at.job && raw.job === a.job && r.millis == raw.at &&
                a.revision == r.revision && a.attempt == r.attempt && raw.attempt == a.attempt &&
                a.previousFloor == r.floor && raw.previousFloor == r.floor && a.previous === r.pending)
            check(a.mark != null)
            if (a.bound) continue
            val cause = timerCause(r)
            // PAC, schedule, Audit 및 F3 장부 잠금이 모두 풀린 driver 문맥에서만 확인한다.
            check(S64cCurrentCoroutine.job() == null)
            val floor = m.floor()
            val pending = checkNotNull(floor.pending)
            check(pending !== a.previous && floor.revision == a.revision + 1 && floor.attempt == a.attempt &&
                checkNotNull(floor.absolute) >= maxOf(r.millis, r.floor ?: Long.MIN_VALUE))
            audit.confirmArm(a, cause.fact, cause.query)
            val after = m.floor()
            check(after.pending === pending && after.copy(at = floor.at) == floor)
            confirmed += pending
            floors += after
        }
        val approval = timer.approval ?: return
        if (approvedTimers.any { it === approval }) return
        val deadline = checkNotNull(timer.deadline)
        val input = approvalReads.single { it.at.ns <= timer.ns && it.millis < deadline &&
            it.binding.probe == timer.probe && starts.any { q -> q.copy.startedAt + 5_000L == deadline &&
                q.binding == it.binding && q.at.seq < it.at.seq } }
        val cause = timerCause(input)
        audit.reapprovalTimer(approval, cause.fact, cause.query)
        approvedTimers += approval
    }

    override suspend fun bindOutstandingCauses(f: S64cMiFixture) {
        check(f === rig && installed() && S64cCurrentCoroutine.job() == null)
        // PAC mutex를 획득해 관측 중인 공개와 schedule 호출의 반환을 기다린 뒤 사본만 가져온다.
        val (window, schedules, timer) = mutex.withLock {
            val timer = if (windowClosed.get()) {
                val last = timerReads.last()
                check(field(pac, "holdTimer") === last.hold && field(pac, "reapprovalTimer") === last.approval &&
                    field(pac, "reapprovalTimerDeadline") == last.deadline && probeEpoch() == last.probe)
                last
            } else timersLocked()
            Triple(publications.filter { it.raw.mark != null }, scheduleReads.toList(), timer)
        }
        for (read in window) {
            if (read.raw.bound) {
                check(read in causes)
                continue
            }
            val cause = classify(read, window)
            audit.bindPublication(read.raw, cause.fact, cause.query)
            causes[read] = cause
        }
        bindArms(schedules, timer)
        if (windowClosed.get()) check(audit.publications().all { it.mark == null || it.bound } &&
            audit.arms().all { it.bound } && schedules.size == confirmed.size)
    }

    // K의 REST 반영과 WS 반영은 서로 다른 두 증가 지점이다. 호출 직후의 revision으로 양쪽을 전수 대조한다.
    private class KWrite(val at: Point, val revision: Long, val epoch: Long, val rest: S64cMiFixture.Rest?,
        val receipt: Any?)
    private val writes = mutableListOf<KWrite>()
    private enum class Stage { ADMIT, BEFORE_STORE, IN_ACK, ACTOR }
    private class Edge(val at: Point, val millis: Long, val stage: Stage, val attempt: Attempt,
        val decoded: S64cMiCommands.Decoded, val cell: Any?, val store: TopicSubscriptionSnapshot,
        val ticket: Any?, val active: Any?)
    private class Interval(val kind: Kind, val path: FirstPath, val from: Point, val to: Point,
        val edge: Edge, val proof: String)
    private val deadlines = mutableListOf<Pair<Attempt, Point>>()
    private val edges = mutableListOf<Edge>()
    private val intervals = mutableListOf<Interval>()

    override fun runtimeClock(at: Long, job: Job?, frames: Array<StackTraceElement>) {
        if (frames.any { it.className == cClass && it.methodName == "awaitUntil" && it.lineNumber == 902 }) {
            rig.requireSerial()
            check(!windowClosed.get())
            val a = cmd.attempts.single { it.ready && belongs(job, it.owner) }
            deadlines += a to point(job, frames)
        }
        val frame = frames.firstOrNull { it.className == tClass } ?: return
        val stage = when {
            frame.methodName == "admitsAnswer" && frame.lineNumber == 2559 -> Stage.ADMIT
            frame.methodName == "admitKrxAcknowledgement" && frame.lineNumber == 1040 -> Stage.BEFORE_STORE
            frame.methodName == "applyLeases" && frame.lineNumber == 3981 -> Stage.IN_ACK
            frames.any { it.className == tClass && it.methodName == "dispatch" && it.lineNumber == 2278 } &&
                frame.methodName.startsWith("enforceLeaseExpiry") -> Stage.ACTOR
            else -> null
        }
        val rest = frame.methodName == "applyKrxBootstrap" && frame.lineNumber == 1260
        val ws = frame.methodName == "receiveKrx" && frame.lineNumber == 1073
        if (stage == null && !rest && !ws) return
        rig.requireSerial()
        check(!windowClosed.get())
        val p = point(checkNotNull(job), frames)
        if (rest || ws) {
            check(job === field(session, "loop"))
            val epoch = field(session, "grantEpoch") as Long
            val r = if (rest) rig.rests.single { it.epoch == epoch && it.topic == rig.k &&
                it.outcome is TopicSnapshotOutcome.Delivered && it.exitedNs != null &&
                writes.none { w -> w.rest === it } } else null
            val receipt = if (ws) {
                check(p.at(tClass, "onFrame", 2847) && p.at(tClass, "onTransportEvent", 2814) &&
                    p.at(tClass, "dispatch", 2270) && p.at(tClass, "handle", 2008))
                val active = checkNotNull(field(checkNotNull(field(session, "connection")), "krxActive"))
                check(field(session, "krxWsReceipt") === active &&
                    field(active, "grantEpoch") == epoch &&
                    field(active, "stamp") == field(session, "krxSession"))
                active
            } else null
            writes += KWrite(p, field(session, "krxSnapshotRevision") as Long, epoch, r, receipt)
            return
        }
        checkNotNull(stage)
        val live = checkNotNull(field(session, "connection"))
        val running = field(live, "commands") as Map<*, *>
        val a = cmd.attempts.single { candidate ->
            candidate.ready && candidate.live === live && running.containsKey(candidate.raw.commandId) &&
                (stage == Stage.ACTOR || belongs(job, candidate.owner))
        }
        val entry = checkNotNull(running[a.raw.commandId])
        check(field(entry, "job") === a.owner && field(entry, "command") === a.command)
        if (stage == Stage.ACTOR) {
            check(job === field(session, "loop") && p.at(tClass, "handle", 2008) &&
                running.keys == setOf(a.raw.commandId) && a.owner.isCompleted && !a.owner.isCancelled)
        } else {
            rig.pins.requireOwner(job, a.owner)
            check(p.at(cClass, "drive", 565) && p.at(cClass, "settle", when (stage) {
                Stage.ADMIT -> 805
                Stage.BEFORE_STORE -> 806
                Stage.IN_ACK -> 816
                Stage.ACTOR -> error("MI/actor")
            }))
            check(field(a.command, "activeKrxAttempt") === a.raw)
        }
        val decoded = cmd.decoded.single { it.client === a.wrapper &&
            (it.frame as? DecodedTopicFrame.Acknowledgement)?.value?.requestId == a.raw.requestId }
        val cell = rig.pins.beforeCell(a.command, a.scope.read)
        check(cell === a.cell)
        val edge = Edge(p, at, stage, a, decoded, field(cell, "element"), cmd.store.snapshot,
            field(cmd.store, "currentTicket"), field(live, "krxActive"))
        edges += edge
        if (a.raw.source == KrxAttemptSource.RENEWAL) {
            val fact = Effect(a.origin.grant, a.cmd.marker, null, null)
            if (stage == Stage.IN_ACK) {
                audit.privateEffect(APPLY_ACK, fact)
                audit.privateEffect(ON_ACK, fact)
            }
            if (stage == Stage.ACTOR) audit.privateEffect(COMMAND_FINISHED, fact)
        }
    }

    private fun acknowledged(s: TopicSubscriptionSnapshot) =
        s.controlState.name == "ACKNOWLEDGED" && s.wholeFailure == null && s.authResolution.name == "RESOLVED" &&
            topics.all { s.stateFor(it).let { state -> state.confirmed && state.rejection == null } }

    private fun proveFirst(path: FirstPath): List<Edge> {
        val a = path.a
        val reads = edges.filter { it.attempt === a }
        check(reads.map { it.stage } == Stage.entries.toList() && reads.zipWithNext().all { (x, y) ->
            x.at.seq < y.at.seq && x.at.ns <= y.at.ns && x.millis <= y.millis
        })
        val (admit, before, ack, actor) = reads
        check(reads.all { it.decoded === admit.decoded && it.decoded.frame === path.frame &&
            it.decoded.ns <= it.at.ns && it.decoded.client === a.wrapper })
        fun bridge(e: Edge, method: String, line: Int) = e.at.frames.count {
            it.className == tClass && it.methodName == method && it.lineNumber == line
        } == 1
        check(bridge(admit, "startCommand\$lambda\$171", 3718) &&
            bridge(before, "startCommand\$lambda\$179", 3744) &&
            bridge(ack, "startCommand\$lambda\$169", 3710))
        check(admit.cell == null && admit.at.at(cClass, "admit", 413) &&
            admit.store.controlState.name == "PENDING" && admit.store == before.store &&
            before.cell is TopicSubscriptionSnapshot && before.cell == before.store &&
            before.active === a.capture && ack.active === a.capture && actor.active === a.capture)
        check(reads.take(3).all { it.at.thread === admit.at.thread && it.ticket === a.ticket } &&
            ack.cell == null && ack.at.at(tClass, "onAcknowledged", 3897) &&
            acknowledged(ack.store) && acknowledged(actor.store) && actor.cell == null && actor.ticket == null)
        val discard = cmd.discards.single { it.attempt === a.raw }
        check(!discard.failed && discard.job === a.owner && discard.ns >= ack.at.ns &&
            checkNotNull(discard.returnedNs) <= checkNotNull(a.completedNs) &&
            checkNotNull(a.completedNs) <= actor.at.ns && a.normal && a.owner.isCompleted && !a.owner.isCancelled)
        check(field(a.command, "activeKrxAttempt") == null && field(a.command, "authTicket") == null &&
            field(a.command, "ticket") === a.ticket && !(field(a.live, "commands") as Map<*, *>).containsKey(a.cmd.id))
        return reads
    }

    private fun recordEffects(path: FirstPath, receipt: Capture) {
        val a = path.a
        val (_, before, ack, actor) = proveFirst(path)
        val discard = cmd.discards.single { it.attempt === a.raw }
        val delivery = cmd.clocks.filter { it.job === a.owner && it.frames.any { frame ->
            frame.className == cClass && frame.methodName == "awaitUntil" && frame.lineNumber == 902
        } }.last()
        val endWait = deadlines.last { it.first === a }.second
        check(endWait.job === a.owner && endWait.thread === delivery.thread && endWait.frames == delivery.frames &&
            delivery.ns <= endWait.ns && endWait.ns <= discard.ns && delivery.ns >= ack.at.ns && delivery.at >=
            checkNotNull(com.jay.fxi.domain.model.TopicRequestPolicy.deadlinesFor(checkNotNull(a.typed.register).at)).deliverByMillis)
        val end = point(null)
        check(field(session, "firstDeliveryOutstanding") == false && field(a.live, "controlOwner") == null)
        check(intervals.isEmpty())
        intervals += Interval(APPLY_ACK, path, before.at, ack.at, ack, "C806-815/T1040/T3981")
        intervals += Interval(ON_ACK, path, before.at, ack.at, ack, "C816/T3708-3710/T3897")
        intervals += Interval(COMMAND_FINISHED, path,
            endWait, end, actor, "C902/T3793/T2278/T2305")
        val key = S64cMiAudit.AckPath(a.cmd, path.order, a.origin, rec.ref(path.frame.value))
        check(audit.normalEffects().isEmpty())
        audit.newFirst(key, receipt, a.owner)
        for (effect in intervals) {
            check(effect.path === path && effect.edge.attempt === a && effect.from.ns <= effect.to.ns)
            audit.privateEffect(effect.kind, Effect(a.origin.grant, a.cmd.marker, null, null), key)
        }
        check(audit.normalEffects() == intervals.map { it.kind to key })
    }

    private fun view(old: TopicGrantToken, fresh: TopicGrantToken?, c: KrxContestView): View {
        fun ledger(grant: TopicGrantToken): Ledger {
            val read = pac.rejectionView(grant)
            return Ledger(read.latestCurrent, read.pendingOrders.toSet())
        }
        val key = checkNotNull(c.key)
        return View(ledger(old), fresh?.let(::ledger), rec.contestKey(key), c.state.phase.name,
            c.state.permitSeq, c.rejectedPermit, c.withheld?.let(rec::ref), c.reopenOwed?.let(rec::ref),
            rec.binding(checkNotNull(key.identity)))
    }

    private class State(val snapshot: TopicAccessSnapshot, val contest: KrxContestView, val binding: Binding,
        val view: View, val premium: String, val owed: Int?, val registered: Set<Long>, val timers: TimerRead)

    private suspend fun state(fresh: Attempt?): State {
        val d = pac.recheckDiagnostics()
        check(pac.accessFactsAreCurrent() && pac.heldLossCandidateCount() == 0)
        return mutex.withLock {
            val snapshot = pac.accessSnapshot
            val c = checkNotNull(pac.krxContestView)
            val a = fresh ?: cmd.original
            val ids = registered()
            val probe = probeEpoch()
            check(d.bindingEpoch == probe && d.registeredQueryCount == ids.size && d.inFlightOrders == ids.sorted() &&
                !d.authStopped && (field(pac, "recheckDemand") == null) == (d.owedIntent == null))
            check(pac.state.value.state == PremiumAccessState.PremiumConfirmed &&
                pac.state.value.confirmsPremiumFor(a.fence.identity) && pac.liveIdentity() == a.fence.identity &&
                snapshot.facts.token == a.fence.grant && snapshot.facts.tokenStanding &&
                snapshot.facts.userAllowed && snapshot.facts.capabilityAllowed && !snapshot.facts.recordUnconfirmed &&
                snapshot.revision == a.raw.stamp.revision && snapshot.krxPermitSeq == a.origin.permit &&
                snapshot.facts.decisionGeneration == field(pac, "decisionGeneration") &&
                pac.accessRevisions.value == snapshot.revision && c.key?.identity == snapshot.facts.binding &&
                c.key?.decisionGeneration == snapshot.facts.decisionGeneration && c.key?.binding == probe &&
                c.key?.userAccessEpoch == a.fence.userAccessEpoch)
            check(field(pac, "probeRunning") == null && field(pac, "lossRecovery") == null &&
                field(pac, "candidateRecovery") == null && field(pac, "settlementWorker") == null)
            State(snapshot, c, binding(snapshot, probe), view(cmd.original.fence.grant, fresh?.fence?.grant, c),
                pac.state.value.state.javaClass.simpleName, d.owedIntent?.let(rec::ref), ids, timersLocked())
        }
    }

    private fun received() = cmd.store.snapshot.let { snapshot ->
        rig.general.associateWith { snapshot.stateFor(it).receiveGeneration }
    }
    private fun checkLive(a: Attempt) {
        rig.requireSerial()
        check(field(session, "connection") === a.live && field(a.live, "ended") == false &&
            field(a.live, "generation") == a.origin.n && field(a.transport, "socket") === a.wrapper &&
            field(session, "fence") == a.fence && field(session, "grantEpoch") == a.origin.epoch &&
            field(session, "krxSession") == a.raw.stamp && field(session, "access") == true &&
            field(session, "stopped") == false && (field(session, "loop") as Job).isActive)
    }

    private lateinit var initial: State
    private lateinit var originalExpiries: Map<String, Job>
    private lateinit var firstQuery: S64cQueryStart
    private lateinit var originalResources: Inventory
    override suspend fun baseline(f: S64cMiFixture): Base {
        check(f === rig && installed() && f.base == null && !::initial.isInitialized)
        val q = fetches.single().link.query
        firstQuery = q
        check(q.origin == QueryOrigin.CALLER && q.intent == RefreshIntent.FORCE_PREMIUM && !q.reapprovalOnly)
        initial = state(null)
        val s = initial
        val floor = m.floor()
        floors += floor
        check(floor.pending == null && floor.token == null && floor.owner == null && floor.intent == null &&
            s.timers.hold == null && s.timers.approval == null && s.registered.isEmpty() && s.owed == null &&
            scheduleReads.isEmpty() && audit.arms().isEmpty() && roots.isEmpty() && !f.issuerJob.children.any())
        check(s.binding == startFor(q).binding && s.contest.reapproval.truthfulOrder == q.order &&
            decision(publications.single { it.at.path(pacClass, "publishLocked") }) === q)
        return f.onRuntime {
            val a = cmd.original
            cmd.active(a)
            cmd.observeRetirements()
            checkLive(a)
            proveFirst(cmd.first)
            originalExpiries = listOf("expiryTimer", "krxExpiryTimer").associateWith { name ->
                (field(a.live, name) as Job).also { check(it.isActive) }
            }
            check(noRestPending() && field(a.live, "krxActive") === cmd.first.a.capture &&
                field(session, "krxWsReceipt") === cmd.first.a.capture && pac.accessSnapshot === s.snapshot)
            check(s.view.phase == "OPEN" && s.view.old == Ledger(null, emptySet()) && s.view.permit == a.origin.permit)
            originalResources = inventory(listOf(cmd.first.a), listOf(q))
            check(m.reservations.isEmpty() && m.processed.isEmpty() && m.abandoned.isEmpty())
            check(cmd.clocks.any { it.job === a.owner && it.frames.any { frame ->
                frame.className == cClass && frame.methodName == "awaitAnswer" && frame.lineNumber == 765
            } })
            Base(s.binding, s.snapshot.revision, s.snapshot.lastUserEnd?.sequence ?: 0L,
                q.order, rec.ref(a.fence), s.view, received())
        }
    }

    private fun noRestPending(): Boolean {
        rig.requireSerial()
        return (field(session, "krxRestIssues") as Map<*, *>).isEmpty() &&
            (field(session, "unissuedBootstraps") as Set<*>).isEmpty() &&
            (field(session, "bootstrapsOut") as Map<*, *>).isEmpty() &&
            field(session, "krxBootstrapOwed") == null && field(session, "krxPermitOwed") == null &&
            field(session, "stagedKrxBootstrapRead") == null &&
            (field(session, "krxLadderJob") as Job?)?.isCompleted != false &&
            (field(session, "bootstrapIssueTimer") as Job?)?.isCompleted != false
    }

    private fun checkBody(q: S64cQueryStart) {
        val g = m.bodies().single()
        val io = checkNotNull(g.ioJob)
        check(q === rig.bodyQuery && g.query === q && g.joined.callLink.fetch?.ioJob === io &&
            g.firstReadEntered && g.readExited && g.closeExited && g.joined.exchange.bodyEnd != null &&
            !g.timedOut && !g.cleanupRelease && !g.miBodyFailed && io.isCompleted && q.job.isCompleted)
        val hold = rec.site != Site.I1
        check(g.miMode == (if (hold) S64cI2Measures.MiBodyMode.HOLD else S64cI2Measures.MiBodyMode.OBSERVE) &&
            g.normalRelease == hold && g.released == hold && audit.link(g).query == rec.ref(q))
        check(m.trace.countEvents("BODY_READ_ENTER", g, io) == 1 &&
            m.trace.countEvents("BODY_READ_EXIT", g, io) >= 1 &&
            m.trace.countEvents("BODY_CLOSE_EXIT", g, io) == 1 &&
            m.trace.countEvents("BODY_NORMAL_RELEASE", g, io) == (if (hold) 1 else 0))
    }

    private fun DecodedTopicFrame.topic(): String? = when (this) {
        is DecodedTopicFrame.Tether -> value.topic
        is DecodedTopicFrame.Fx -> value.topic
        is DecodedTopicFrame.Dxy -> value.topic
        is DecodedTopicFrame.Krx -> value.topic
        else -> null
    }

    private fun probeEntries() = identities.filter { it.enter.at(pacClass, "runPropagationProbe", 1524) }

    fun requireQueueResumeHealth() {
        // 두 호출 지점 모두 같은 runtime worker에서 실행된다.
        check(edges.none { it.attempt === cmd.original } && deadlines.none { it.first === cmd.original })
        val probes = probeEntries()
        check(probes.size <= 1 && probes.none { probe ->
            roots.any { it.job === probe.enter.job && it.failure != null }
        })
        check(rig.rests.none {
            val outcome = it.outcome
            it.topic != rig.k && outcome != null && outcome !is TopicSnapshotOutcome.Delivered
        })
    }

    private fun probes(expected: Boolean): List<Job> {
        val seen = probeEntries()
        val ticks = m.ticks()
        val signal = if (expected) rec.prefix().events.single { it.kind == SIGNAL } else null
        check(seen.size == (if (expected) 1 else 0))
        val jobs = seen.map { entry ->
            val job = checkNotNull(entry.enter.job)
            val root = roots.single { it.job === job }
            val end = checkNotNull(root.ended)
            check(root.failure == null && job.isCompleted && !job.isCancelled &&
                checkNotNull(signal).ns <= root.begin && root.begin <= entry.enter.ns &&
                checkNotNull(entry.exit).ns <= end && entry.result == pac.accessSnapshot.facts.binding)
            val original = m.loads.copyLocked().single { it.job === job && "runPropagationProbe" in it.provenance &&
                "refresh" !in it.provenance && "apply" !in it.provenance }
            check(original.returnedSame && original.record.ownerUid == checkNotNull(entry.result).ownerUid)
            val nominal = listOf(0L, 2_000L, 5_000L, 10_000L, 20_000L)
            val delays = ticks.filter { it.job === job }
            // 진입했으나 jitter 전 끝난 Job도 roots에 남는다. 정상 신호의 자원으로 인정하지 않는다.
            check(delays.isNotEmpty() && delays.size <= nominal.size)
            delays.forEachIndexed { i, tick ->
                check(tick.index == i && tick.nominal == nominal[i] && tick.value == tick.nominal &&
                    tick.at in (root.begin / 1_000_000L)..(end / 1_000_000L) &&
                    m.trace.countEvents("PROBE_DELAY_REQUEST_" + i, job, job) == 1)
            }
            job
        }
        check(ticks.all { tick -> jobs.any { it === tick.job } })
        return jobs
    }

    private class Inventory(val queries: List<S64cQueryStart>, val links: List<S64cFetchLink>,
        val io: List<Job>, val bodies: List<S64cI2Measures.BodyGate>, val rests: List<S64cMiFixture.Rest>,
        val probes: List<Job>, val exchanges: List<S64cLinkedCalls.ExchangeLink>, val traceSize: Int)

    private fun inventory(firsts: List<Attempt>, queries: List<S64cQueryStart>): Inventory {
        rig.requireSerial()
        m.audit()
        val trace = m.trace
        val api = rig.sends.all().filter { it.zone == "api" }
        val all = m.calls.all()
        val rests = rig.rests.toList()
        val observed = trace.snapshot()
        fun events(name: String) = observed.count { it.kind == name }
        fun once(name: String, subject: Any, job: Job) {
            check(trace.countEvents(name, subject, job) == 1)
        }
        val n = queries.size
        check(all.size == api.size && events("EXCHANGE_ALLOCATED") == api.size &&
            api.all { e -> all.count { it.exchange === e } == 1 && e.status == 200 &&
                e.start <= checkNotNull(e.end) && checkNotNull(e.end) <= checkNotNull(e.bodyEnd) })
        for (x in all) {
            val link = x.callLink
            check(x.request.tag(S64cCallLink::class.java) === link &&
                x.request.tag(S64cFetchLink::class.java) === link.fetch &&
                x.request.tag(S64cIssueLink::class.java) === link.issue &&
                (link.issue == null) != (link.fetch == null))
            val call = all.filter { it.callLink === link }
            check(call.all { it.originalCall === x.originalCall } && call.map { it.ordinal }.sorted() == (1..call.size).toList())
            check(all.none { it.originalCall === x.originalCall && it.callLink !== link })
        }
        check(events("CALL_CREATED") == all.distinctBy { rec.ref(it.originalCall) }.size &&
            events("QUERY_START") == n && events("FETCH_ENTRY") == n && events("IO_ENTRY") == n &&
            events("FETCH_EXIT") == n && events("IO_EXIT") == n && events("IO_RETURN") == n &&
            events("ISSUE_ENTRY") == rests.size && events("ISSUE_EXIT") == rests.size &&
            events("ISSUE_RETURN") == rests.size)
        val copies = m.queries.copyLocked()
        val results = m.sourceResults.copyLocked()
        check(copies.size == n && starts.size == n && answers.size == n && applies.size == n &&
            fetches.size == n && results.size == n && queries.map { it.order }.distinct().size == n &&
            all.count { it.callLink.fetch != null } == n && identities.size == m.identityReads.size &&
            identities.all { it.exit != null && it.enter.job === it.exit?.job })
        val links = queries.mapIndexed { i, q ->
            val start = startFor(q)
            val fetch = fetches.single { it.link.query === q }
            val link = fetch.link
            val io = checkNotNull(link.ioJob)
            val result = checkNotNull(fetch.result)
            check(start.copy === copies[i] && result === results[i] && !q.reapprovalOnly &&
                q.origin == QueryOrigin.CALLER && q.intent == RefreshIntent.FORCE_PREMIUM)
            applied(q)
            once("QUERY_START", q, q.job)
            once("FETCH_ENTRY", link, q.job)
            once("FETCH_EXIT", link, q.job)
            once("IO_ENTRY", link, io)
            once("IO_RETURN", link, io)
            once("IO_EXIT", link, io)
            once("ORIGINAL_SOURCE_RESULT_" + result.javaClass.simpleName, result, io)
            val x = all.single { it.callLink.fetch === link }
            val tag = checkNotNull(x.request.tag(AuthIdentityFence::class.java))
            check(x.exchange.path == "/api/entitlements" && x.exchange.param("fresh_premium") == "true" &&
                x.ordinal == 1 && tag == firsts[i].fence.identity && link.trace === trace &&
                start.binding.fence == firsts[i].origin.fence)
            if (i != 0) {
                check(m.bodies().single().joined === x)
                checkBody(q)
            }
            link
        }
        check(m.bodies().size == n - 1 && firsts.size == n)
        for (r in rests) {
            val a = firsts.single { it.origin.epoch == r.epoch }
            val issue = r.issue
            val matches = all.filter { it.callLink.issue?.originalIssue === issue }
            val tag = checkNotNull(matches.first().callLink.issue)
            check(rests.count { it.issue === issue } == 1 && tag.originalLadderJob === r.job &&
                tag.trace === trace && r.topic in topics && field(issue, "topic") == r.topic &&
                field(issue, "grantEpoch") == r.epoch && r.enteredNs <= checkNotNull(r.exitedNs))
            once("ISSUE_ENTRY", tag, r.job)
            once("ISSUE_RETURN", tag, r.job)
            once("ISSUE_EXIT", tag, r.job)
            check(matches.all { it.callLink.issue === tag && it.exchange.path == "/api/v2/topics/snapshot" &&
                it.exchange.param("topic") == r.topic && it.request.tag(AuthIdentityFence::class.java) == a.fence.identity &&
                it.exchange.start >= r.enteredNs / 1_000_000L &&
                checkNotNull(it.exchange.bodyEnd) <= checkNotNull(r.exitedNs) / 1_000_000L })
            val result = checkNotNull(r.outcome)
            if (result is TopicSnapshotOutcome.Delivered) check(result.frame.topic() == r.topic)
            if (r.topic == rig.k) {
                val id = field(issue, "requestId") as Long
                check(id > 0 && rests.count { it.topic == rig.k && field(it.issue, "requestId") == id } == 1 &&
                    field(issue, "owner") == a.fence && field(issue, "stamp") == a.raw.stamp &&
                    field(issue, "marker") == a.raw.marker && field(issue, "use") == a.raw.krxUse)
                val applied = writes.filter { it.rest === r }
                if (result is TopicSnapshotOutcome.Delivered) {
                    val write = applied.single()
                    check(result.frame is DecodedTopicFrame.Krx &&
                        write.epoch == r.epoch && write.at.ns >= checkNotNull(r.exitedNs) &&
                        write.at.at(tClass, "applyBootstrap", 4323) && write.at.at(tClass, "dispatch", 2266))
                } else check(applied.isEmpty())
            } else check(result is TopicSnapshotOutcome.Delivered && field(issue, "job") === r.job)
        }
        check(all.filter { it.callLink.issue != null }.all { x ->
            rests.count { it.issue === x.callLink.issue?.originalIssue } == 1
        })
        val ladders = field(session, "krxLaddersStarted") as Set<*>
        check(ladders == rests.filter { it.topic == rig.k }
            .map { (field(it.issue, "stamp") as KrxSessionStamp).permitSeq }.toSet())
        for (a in firsts) {
            val calls = rests.filter { it.epoch == a.origin.epoch }
            check(rig.general.all { topic -> calls.count { it.topic == topic } == 1 })
            val ladder = calls.filter { it.topic == rig.k }.sortedBy { it.enteredNs }
            if (ladder.isNotEmpty()) {
                check(ladder.all { it.job === ladder.first().job } &&
                    ladder.dropLast(1).none { it.outcome is TopicSnapshotOutcome.Delivered } &&
                    ladder.last().outcome is TopicSnapshotOutcome.Delivered &&
                    ladder.zipWithNext().all { (x, y) -> checkNotNull(x.exitedNs) <= y.enteredNs })
            }
            val ws = writes.filter { it.receipt === a.capture && it.epoch == a.origin.epoch }
            val frames = cmd.decoded.filter { it.client === a.wrapper && it.frame is DecodedTopicFrame.Krx }
            check(ws.isNotEmpty() && ws.size == frames.size && ws.indices.all { i ->
                frames[i].frame.topic() == rig.k && frames[i].ns <= ws[i].at.ns
            })
        }
        check(writes.map { it.revision } == (1L..writes.size.toLong()).toList() &&
            field(session, "krxSnapshotRevision") == writes.size.toLong() &&
            writes.all { w -> if (w.rest == null) firsts.any { it.capture === w.receipt && w.epoch == it.origin.epoch }
                else rests.any { it === w.rest } })
        val probes = probes(n > 1 && rec.site != Site.I1)
        val io = links.map { checkNotNull(it.ioJob) }
        val jobs = (queries.map { it.job } + io + rests.map { it.job } + probes).distinctBy { rec.ref(it) }
        check(events("JOB_COMPLETION") == jobs.size)
        for (job in jobs) {
            check(job.isCompleted && !job.isCancelled)
            once("JOB_COMPLETION", job, job)
        }
        val pubs = audit.publications()
        val snapshots = m.published.copyLocked()
        check(pubs.size == publications.size && snapshots.size == pubs.size &&
            pubs.indices.all { i -> publications[i].raw === pubs[i] && pubs[i].snapshot === snapshots[i] } &&
            snapshots.last() === pac.accessSnapshot)
        return Inventory(queries, links, io, m.bodies(), rests, probes, all, observed.size)
    }

    private class Premium(val at: Point, val from: PublicRead, val owner: Attempt, val snapshot: TopicAccessSnapshot)
    private class General(val at: Point, val a: Attempt, val values: Map<String, Long>)
    private class Increment(val at: Point, val topic: String, val generation: Long, val previous: Long)
    private class Promotion(val at: Point, val path: FirstPath, val active: Any, val receipt: Any?,
        val stamp: KrxSessionStamp, val epoch: Long)
    private class Feed(val at: Point, val a: Attempt, val selected: Set<String>)
    private val premiums = mutableListOf<Premium>()
    private val bases = mutableListOf<General>()
    private val increments = mutableListOf<Increment>()
    private val promotions = mutableListOf<Promotion>()
    private val feeds = mutableListOf<Feed>()
    private val last = linkedMapOf<String, Long>()
    private lateinit var path: FirstPath
    private lateinit var settled: Settlement
    private lateinit var finalState: State
    private lateinit var resources: Inventory
    private var stopped = false

    private fun select(a: Attempt, q: S64cQueryStart) {
        checkLive(a)
        val b = checkNotNull(rig.base)
        val old = cmd.original
        val from = causes.entries.single { it.value.query === q }.key
        val current = pac.accessSnapshot
        val fresh = startFor(q).binding
        check(q.order > b.order && fresh.epoch > b.binding.epoch && fresh.probe > b.binding.probe &&
            fresh.id != b.binding.id && a.origin.fence == fresh.fence && a.origin.fence ==
            old.origin.fence.copy(g = old.origin.fence.g + 1L))
        check(pac.state.value.confirmsPremiumFor(a.fence.identity) && current.facts.binding == from.snapshot.facts.binding &&
            current.facts.token == a.fence.grant && current.facts.tokenStanding && current.facts.userAllowed &&
            current.facts.capabilityAllowed && current.krxPermitSeq == a.raw.marker.permitSeq &&
            current.revision == a.raw.stamp.revision && current.facts.decisionGeneration == fresh.epoch)
        check(publications.single { it.snapshot === current }.at.at(pacClass, "issueTopicGrantLocked", 1889))
        val grant = rig.grants.single { it.allowed == true && it.fence === a.fence &&
            it.origin == TopicGrantOrigin.NewContext }
        check(grant.ns in from.at.ns..a.prepareNs)
        check(cmd.attempts.size == 3 && cmd.attempts.last() === a && a.raw.source == KrxAttemptSource.FIRST &&
            a.origin.epoch > old.origin.epoch && a.origin.n == old.origin.n + 1 &&
            a.origin.permit > old.origin.permit && a.live !== old.live && a.wrapper !== old.wrapper &&
            a.transport !== old.transport && a.fence.grant != old.fence.grant)
        for (prior in listOf(cmd.first.a, old)) {
            check(a.raw.requestId != prior.raw.requestId && a.raw.marker != prior.raw.marker &&
                a.owner !== prior.owner && a.command !== prior.command && a.ticket !== prior.ticket &&
                a.scope.read !== prior.scope.read && a.capture !== prior.capture && a.cell !== prior.cell)
        }
        cmd.observeRetirements()
        audit.checkpoint()
        premiums += Premium(point(null), from, a, current)
        rec.point(PREMIUM, a.origin)
        val values = received()
        check(values.keys == rig.general && values.values.all { it >= 0L } && feeds.isEmpty())
        bases += General(point(null), a, values)
        last.putAll(values)
        rec.point(GENERAL_BASE, GeneralBase(a.origin.live, values))
    }

    private fun capture(first: FirstPath, receipt: Boolean): Capture {
        val a = first.a
        checkLive(a)
        val active = checkNotNull(field(a.live, "krxActive"))
        val actual = field(session, "krxWsReceipt")
        val stamp = field(session, "krxSession") as KrxSessionStamp
        val epoch = field(session, "grantEpoch") as Long
        check(active === a.capture && field(a.live, "krxPending") == null &&
            field(active, "requestId") == first.order.id && field(active, "commandId") == a.cmd.id &&
            field(active, "grantEpoch") == epoch && field(active, "connectionGeneration") == a.origin.n &&
            field(active, "stamp") == stamp && field(active, "use") == a.raw.krxUse &&
            a.scope.read.marker === a.raw.marker && field(a.live, "krxLeaseMasked") == false)
        check(if (receipt) actual === active else actual === cmd.first.a.capture && actual !== active)
        return Capture(a.origin, rec.ref(active), if (receipt) rec.ref(active) else null, rec.stamp(stamp), epoch,
            rec.ref(a.raw.marker), first.order.id, rec.ref(first.frame.value))
    }

    private fun promotion(first: FirstPath, receipt: Boolean): Capture {
        val value = capture(first, receipt)
        check(promotions.size == (if (receipt) 1 else 0))
        promotions += Promotion(point(null), first, checkNotNull(field(first.a.live, "krxActive")),
            field(session, "krxWsReceipt"), field(session, "krxSession") as KrxSessionStamp,
            field(session, "grantEpoch") as Long)
        rec.point(if (receipt) RECEIPT else CAPTURE, value)
        return value
    }

    private fun sampleGeneral(a: Attempt) {
        checkLive(a)
        for ((topic, generation) in received()) {
            val previous = last.getValue(topic)
            check(generation >= previous)
            if (generation == previous) continue
            check(generation == Math.addExact(previous, 1L) &&
                feeds.any { it.a === a && topic in it.selected } && rig.delivered(topic, a.origin.epoch))
            increments += Increment(point(null), topic, generation, previous)
            rec.point(GENERAL_RX, Rx(a.origin.live, topic, generation))
            last[topic] = generation
        }
    }

    private fun feed(first: FirstPath, selected: Set<String>) {
        check(!stopped && bases.single().a === first.a && selected.isNotEmpty())
        if (rig.k in selected) check(promotions.first().active === first.a.capture)
        val read = Feed(point(null), first.a, selected.toSet())
        cmd.feed(first.a, first.pending, read.selected)
        feeds += read
    }

    private fun drained(a: Attempt): Boolean {
        val client = cmd.decoded.filter { it.client === a.wrapper }
        val sent = feeds.flatMap { it.selected }.groupingBy { it }.eachCount()
        val decoded = client.mapNotNull { it.frame.topic() }.groupingBy { it }.eachCount()
        val base = bases.single().values
        return sent.keys == topics && sent == decoded &&
            rig.general.all { last.getValue(it) - base.getValue(it) == sent.getValue(it).toLong() } &&
            writes.count { it.receipt === a.capture } == sent.getValue(rig.k)
    }

    override suspend fun awaitFreshSettlement(f: S64cMiFixture): Settlement {
        check(f === rig && !::path.isInitialized && f.base != null)
        f.await {
            check(cmd.attempts.size <= 3)
            val a = cmd.attempts.getOrNull(2)
            val g = m.bodies().singleOrNull()
            g != null && g.query.job.isCompleted && g.ioJob?.isCompleted == true && g.closeExited &&
                a != null && a.ready && cmd.pending(a) != null
        }
        val q = checkNotNull(f.bodyQuery)
        checkBody(q)
        bindOutstandingCauses(f)
        val a = cmd.attempts[2]
        val pending = checkNotNull(cmd.pending(a))
        f.onRuntime {
            select(a, q)
            cmd.answerFirst(a, pending)
        }
        f.await {
            f.onRuntime {
                checkLive(a)
                field(a.live, "krxActive") === a.capture && edges.any { it.attempt === a && it.stage == Stage.IN_ACK }
            }
        }
        f.onRuntime {
            path = cmd.firstPath(a, pending)
            promotion(path, false)
        }
        var heartbeat = 0L
        var receipt: Capture? = null
        f.await {
            f.onRuntime {
                sampleGeneral(a)
                if (receipt == null && field(session, "krxWsReceipt") === a.capture) {
                    check(feeds.any { f.k in it.selected } && writes.any { it.receipt === a.capture })
                    receipt = promotion(path, true)
                }
                if (a.completedNs == null && rec.nowNs() >= heartbeat) {
                    val base = bases.single().values
                    val ready = f.general.filterTo(linkedSetOf()) { topic ->
                        f.delivered(topic, a.origin.epoch) && last.getValue(topic) - base.getValue(topic) ==
                            feeds.count { topic in it.selected }.toLong()
                    }
                    if (noRestPending() && f.general.all { last.getValue(it) > base.getValue(it) } &&
                        writes.count { it.receipt === a.capture } == feeds.count { f.k in it.selected })
                        ready += f.k
                    if (ready.isNotEmpty()) feed(path, ready)
                    heartbeat = rec.nowNs() + 500_000_000L
                }
                if (a.completedNs != null) stopped = true
                stopped && receipt != null && a.owner.isCompleted &&
                    (field(a.live, "commands") as Map<*, *>).isEmpty() && drained(a)
            }
        }
        f.onRuntime {
            cmd.observeRetirements()
            check(a.normal && !a.owner.isCancelled && capture(path, true) == checkNotNull(receipt))
            cmd.recordFresh(path)
            recordEffects(path, checkNotNull(receipt))
            audit.checkpoint()
        }
        bindOutstandingCauses(f)
        finalState = state(a)
        return f.onRuntime {
            checkLive(a)
            settled = settlement(finalState)
            settled
        }
    }

    private fun settlement(s: State): Settlement {
        rig.requireSerial()
        val ladder = field(session, "krxLadderJob") as Job?
        return Settlement(s.binding, s.premium, capture(path, true), s.view, s.owed, s.registered.size,
            s.registered, (field(session, "krxRestIssues") as Map<*, *>).size,
            (field(session, "unissuedBootstraps") as Set<*>).size, (field(session, "bootstrapsOut") as Map<*, *>).size,
            field(session, "krxBootstrapOwed")?.let(rec::ref), field(session, "krxPermitOwed")?.let(rec::ref),
            field(session, "stagedKrxBootstrapRead")?.let(rec::ref), ladder != null && !ladder.isCompleted)
    }

    private fun transportIdle() {
        val deliverer = checkNotNull(field(rig.runtime, "deliverer"))
        check(field(deliverer, "retryTimer") == null && field(deliverer, "pullOwed") == false &&
            field(deliverer, "delivered") == path.a.fence && field(deliverer, "attemptedRevision") == finalState.snapshot.revision)
        check(field(session, "reconnectJob") == null && field(session, "firstDeliveryOutstanding") == false &&
            (field(session, "krxPreparedSignals") as Map<*, *>).isEmpty() &&
            (field(path.a.live, "commands") as Map<*, *>).isEmpty() && field(path.a.live, "controlOwner") == null &&
            field(cmd.store, "currentTicket") == null && field(cmd.store, "currentAuthTicket") == null &&
            field(cmd.original.live, "ended") == true && field(cmd.original.transport, "socket") == null)
        check(cmd.sendAttempts == 1 && cmd.sendState == (if (rec.site == Site.I3) Send.FALSE else Send.TRUE))
        check(rig.peer.all().size == 3 && rig.peer.failure == null && rig.sockets.closings().isEmpty())
        check(stopped && noRestPending() && drained(path.a) && last == received() && acknowledged(cmd.store.snapshot))
    }

    private class Window(val at: Long, val seq: Int, val publications: Int, val grants: Int, val loads: Int,
        val grantResults: Int,
        val clocks: Int, val decoded: Int, val writes: Int, val edges: Int, val requests: Int,
        val rests: Int, val api: Int, val observations: Int, val signals: Int, val callbacks: Int)
    private lateinit var window: Window
    private fun sampleWindow() = Window(rec.nowNs(), serial.get(), publications.size, rig.grants.size, m.loads.size,
        rig.grantResults.size,
        m.clocks.size, cmd.decoded.size, writes.size, edges.size, rig.peer.all().size, rig.rests.size,
        rig.sends.all().count { it.zone == "api" }, m.trace.snapshot().size, m.ticks().size, busy.get() + running.get())

    private fun stillClosed(): Boolean {
        val w = sampleWindow()
        return windowClosed.get() && w.at >= window.at && w.seq == window.seq && w.publications == window.publications &&
            w.grants == window.grants && w.loads == window.loads && w.clocks == window.clocks &&
            w.grantResults == window.grantResults &&
            w.decoded == window.decoded && w.writes == window.writes && w.edges == window.edges &&
            w.requests == window.requests && w.rests == window.rests && w.api == window.api &&
            w.observations == window.observations && w.signals == window.signals && w.callbacks == 0 &&
            !rig.issuerJob.children.any() && pac.accessSnapshot === finalState.snapshot &&
            pac.krxContestView === finalState.contest && installed()
    }

    override suspend fun quiesce(f: S64cMiFixture) {
        check(f === rig && stopped && !windowClosed.get() && ::settled.isInitialized)
        f.await {
            busy.get() == 0 && running.get() == 0 && !f.issuerJob.children.any() &&
                roots.all { it.ended != null } && f.rests.all { it.exitedNs != null && it.job.isCompleted } &&
                fetches.all { it.exit != null && it.link.query.job.isCompleted && it.link.ioJob?.isCompleted == true } &&
                f.sends.all().none { it.zone == "api" && it.bodyEnd == null } &&
                m.clients.all { it.dispatcher.runningCallsCount() == 0 && it.dispatcher.queuedCallsCount() == 0 }
        }
        // PAC→schedule을 먼저 끝낸다. runtime 직렬 구간에서 이 두 mutex를 기다리지 않는다.
        bindOutstandingCauses(f)
        val again = state(path.a)
        val floor = m.floor()
        floors += floor
        check(again.snapshot === finalState.snapshot && again.contest === finalState.contest &&
            again.view == finalState.view && again.registered == finalState.registered && again.owed == finalState.owed)
        f.onRuntime {
            cmd.observeRetirements()
            checkLive(path.a)
            transportIdle()
            check(settled == settlement(again))
            audit.checkpoint()
            window = sampleWindow()
            resources = inventory(listOf(cmd.first.a, path.a), listOf(firstQuery, checkNotNull(f.bodyQuery)))
            check(windowClosed.compareAndSet(false, true))
            check(window.callbacks == 0 && window.observations == resources.traceSize && stillClosed())
        }
    }

    /** 승인 문서의 REVIEW ID와 실제 관측 범위를 함께 보존한다. 이벤트열로 driver 계수를 만들지 않는다. */
    internal class Support(val item: String, val ids: Map<Pin, String>, val firstSeq: Int, val lastSeq: Int,
        val throughNs: Long, val ranges: Map<String, Int>, val verified: Boolean)
    private val support = mutableListOf<Support>()
    fun reviewSupport(): List<Support> = support.toList()

    /** F2 판독을 그대로 남긴다. 실제 첫 중단 전에 이미 관측된 금지 효과만 driver의 별도 책임이다. */
    override fun earlyEffect(prefix: S64cMiEvidence, result: Verdict): Verdict? {
        if (!::initial.isInitialized || prefix.site != rec.site || prefix.header != rec.header ||
            result.status != Status.UNVERIFIED || prefix.read().status == Status.FAIL ||
            cmd.preflight?.notTried() != true || result.attempts != 1 || cmd.sendAttempts != 1 ||
            cmd.sendState != result.send || result.send != (if (rec.site == Site.I3) Send.FALSE else Send.TRUE)) return null
        val events = prefix.events
        val renewal = cmd.renewal
        val a = cmd.original
        val t0 = events.singleOrNull { it.kind == T0 } ?: return null
        val sent = events.singleOrNull { it.kind == SEND } ?: return null
        val exit = events.singleOrNull { it.kind in setOf(SENT_TRUE, SENT_FALSE, SEND_THROW) } ?: return null
        val pending = (sent.data as? Ack)?.pending ?: return null
        if (pending.order != renewal.order || exit.data != pending || sent.thread != exit.thread ||
            exit.kind != (if (result.send == Send.FALSE) SENT_FALSE else SENT_TRUE) ||
            t0.seq >= sent.seq || sent.seq >= exit.seq || exit.ns >= renewal.ackByNs) return null
        if (events.any { it.kind == SETTLED || it.kind == AUDIT_END || it.kind == CLEANUP } ||
            events.singleOrNull { it.kind == PREPARE }?.data != renewal ||
            events.singleOrNull { it.kind == SENT }?.data != a.cmd ||
            events.singleOrNull { it.kind == BASE }?.data != rig.base ||
            a.cmd != renewal.cmd || a.origin != renewal.origin || a.origin.grant != rec.grant(a.fence.grant) ||
            a.cmd.marker != rec.ref(a.raw.marker) || cmd.firstProblem != null || cmd.beforeFailure != null) return null
        val effects = setOf(RESERVE2, RESERVE3, RESERVED, RESERVE_THROW, PROCESS, ABANDON, HANDOVER,
            APPLY_ACK, ON_ACK, COMMAND_FINISHED)
        val bad = events.firstOrNull { it.kind in effects }
        if (bad != null) {
            val fact = bad.data as? Effect ?: return null
            if (bad.seq <= t0.seq || (fact.grant != a.origin.grant && fact.marker != a.cmd.marker)) return null
            return result.copy(status = Status.FAIL, duty = "EFFECT", code = "EFFECT/" + bad.kind.name,
                seq = bad.seq, current = null)
        }
        val notify = events.singleOrNull { it.kind == NOTIFY } ?: return null
        val event = events.firstOrNull { it.kind == QUERY && (it.data as? Query)?.origin == "SCHEDULED" }
            ?: return null
        val q = event.data as Query
        val raw = starts.singleOrNull { it.copy.order == q.order } ?: return null
        if (event.seq <= notify.seq || raw.copy.pac !== pac || raw.copy.origin != QueryOrigin.SCHEDULED ||
            raw.binding != q.binding || event.job != rec.ref(raw.copy.job) ||
            field(raw.registration, "scheduledJob") !== raw.copy.job) return null
        return result.copy(status = Status.FAIL, duty = "EFFECT", code = "EFFECT/scheduled", seq = event.seq,
            current = null)
    }

    private fun branch(): Boolean {
        val a = cmd.original
        val events = rec.prefix().events
        fun one(k: Kind) = events.single { it.kind == k }
        fun none(vararg kinds: Kind) = events.none { it.kind in kinds }
        val old = cmd.discards.single { it.attempt === a.raw }
        rig.pins.requireOwner(old.job, a.owner)
        rig.pins.discard(old.frames.toTypedArray())
        val post = one(POST).data as Post
        val discard = one(DISCARD)
        val job = one(JOB_DONE)
        val cancel = one(CANCEL).data as Cancel
        val oldFrames = cmd.decoded.filter { it.client === a.wrapper && it.frame is DecodedTopicFrame.Acknowledgement &&
            it.frame.value.requestId == a.raw.requestId }
        val clocks = cmd.clocks.filter { r -> r.frames.any { it.className == cClass && it.methodName == "awaitAnswer" } &&
            belongs(r.job, a.owner) }
        fun count(line: Int) = clocks.count { r -> r.frames.any { it.className == cClass &&
            it.methodName == "awaitAnswer" && it.lineNumber == line } }
        check(count(764) == 1 && count(765) == 1 && count(767) == (if (rec.site == Site.I1) 1 else 0))
        check(clocks.all { it.ns < cmd.renewal.ackByNs } && old.ns < cmd.renewal.ackByNs &&
            checkNotNull(old.returnedNs) <= job.ns && job.ns < cmd.renewal.ackByNs &&
            !old.failed && discard.seq < one(DISCARDED).seq && one(DISCARDED).seq < job.seq &&
            job.job == a.cmd.owner && job.seq < one(JOB_STATE).seq && one(JOB_STATE).seq < one(POST).seq &&
            a.owner.isCancelled && a.owner.isCompleted && post.live == a.origin.live && post.ended &&
            post.connection != post.live && post.socket == null && post.cancelRequested &&
            cancel.ended && cancel.live == a.origin.live && cancel.wire == cmd.renewal.order.wire)
        check(field(a.command, "activeKrxAttempt") == null && field(a.command, "ticket") === a.ticket &&
            field(a.command, "authTicket") == null && cmd.attempts.map { it.cmd.id } == listOf(1L, 2L, 3L) &&
            field(session, "commandSerial") == 3L && field(cmd.store, "requestSerial") == 6L &&
            field(cmd.store, "authRefreshSerial") == 0L && cmd.encodings.size == 6 &&
            cmd.decoded.none { it.frame is DecodedTopicFrame.RequestFailure } &&
            cmd.decoded.count { it.frame is DecodedTopicFrame.Acknowledgement } == 2 + oldFrames.size &&
            cmd.attempts.all { it.ready && cmd.pending(it) != null } && cmd.discards.size == 3 &&
            edges.none { it.attempt === a } && deadlines.none { it.first === a })
        if (rec.site == Site.I3) {
            return oldFrames.isEmpty() && none(RECEIVE, DECODE, LISTENER_DONE, ADMISSION, QUEUED, ANSWERED) &&
                one(SENT_FALSE).seq > one(SEND).seq && one(CLIENT_TERM).seq < one(SEND).seq &&
                one(SERVER_TERM).seq < one(SEND).seq && one(ACCESS).seq < one(CANCEL).seq &&
                one(DELEGATED).seq < one(SEND).seq
        }
        val decoded = oldFrames.single().frame as DecodedTopicFrame.Acknowledgement
        val frame = one(DECODE).data as Frame
        check(frame.frame == rec.ref(decoded) && frame.value == rec.ref(decoded.value) &&
            one(RECEIVE).data == frame.text && one(LISTENER_DONE).data == frame.text &&
            one(SENT_TRUE).seq < one(ANSWERED).seq && decoded.value !== path.frame.value)
        if (rec.site == Site.I1) {
            val admission = one(ADMISSION).data as Admission
            val cell = (discard.data as Discard).cell
            val initial = one(CELL_SENT).data as Cell
            return admission.cmd == a.cmd && admission.value == frame.value && admission.active &&
                admission.stack.first() == "liveFence2516" && admission.observedFence == one(T0).data &&
                initial.element == null && initial.ref == rec.ref(a.cell) && one(CELL_BEFORE).data == initial &&
                cancel.cell == initial && cell != null && cell.ref == initial.ref && cell.element != null &&
                cell == post.cell && cell.control == "IDLE" && cell.confirmed == 0 && post.lost == a.origin.fence &&
                one(ADMISSION).seq < one(CANCEL).seq && one(POST).seq < one(NOTIFY).seq
        }
        val pre = one(PRE).data as Reads
        val queued = one(QUEUED).data as Reads
        val at = one(AT_CANCEL).data as Reads
        val idle = one(IDLE).data as Actor
        val follow = one(FOLLOW).data as Actor
        val slot = queued.before.slots.last()
        return none(ADMISSION, LOOP_FAULT, COMPETING) && queued.before == queued.after &&
            one(AFTER_SIGNAL).data == queued && slot.frame == frame.frame && slot.value == frame.value &&
            slot.n == a.origin.n && at.before == at.after && at.before.ended &&
            pre.before == pre.after && pre.before.slots.size >= 2 && pre.before.slots.first().type == "Access" &&
            pre.before.slots.drop(1).all { it.type == "AccessRevised" } &&
            queued.before.slots.dropLast(1) == pre.before.slots && slot.index == pre.before.senders &&
            at.before.loop == pre.before.loop && at.before.receivers == pre.before.receivers + 1 &&
            at.before.slots == queued.before.slots.drop(1) && at.before.slots.last() == slot &&
            one(RESUME).seq < one(CANCEL).seq && one(AT_CANCEL).seq < one(IDLE).seq &&
            idle.loop == queued.before.loop && idle.receivers > slot.index && idle.active && idle.ended &&
            idle.connection != a.origin.live && follow.loop == idle.loop && follow.receivers > idle.receivers &&
            follow.active && !follow.foreground && rig.pins.reviewed.containsAll(Pin.entries)
    }

    private fun timers(): Boolean {
        val first = floors.first()
        val end = floors.last()
        val hold = timerReads.mapNotNull { it.hold }.distinctBy { rec.ref(it) }
        val approvals = timerReads.mapNotNull { it.approval }.distinctBy { rec.ref(it) }
        val observed = resources.probes + confirmed + approvals + hold
        check(roots.all { root -> root.ended != null && observed.any { it === root.job } } &&
            observed.all { job -> job.isCompleted && roots.count { it.job === job } == 1 })
        check(timerReads.all { (it.approval == null) == (it.deadline == null) } &&
            approvals.size == approvedTimers.size && approvals.all { job -> approvedTimers.any { it === job } } &&
            timerReads.last().hold == null && timerReads.last().approval == null &&
            timerReads.all { it.holdSeq == initial.contest.state.holdSeq } && hold.isEmpty())
        check(scheduleReads.size == audit.arms().size && scheduleReads.size == confirmed.size &&
            confirmed.distinctBy { rec.ref(it) }.size == confirmed.size && audit.arms().all { it.bound } &&
            first.pending == null && end.pending == null && !end.fired && end.intent == null &&
            end.attempt == 0 && end.absolute == null && end.token == null && end.owner == null)
        // 한 번의 identity cancel과 한 번의 정상 답 cancel. 숨은 재무장·취소 쌍도 허용하지 않는다.
        check(end.revision == first.revision + 2L + confirmed.size)
        return cmd.arms.size == 4 && cmd.arms.all { arm ->
            if (arm.attempt === cmd.first.a) arm.timer.job.isCompleted
            else arm.attempt === path.a && arm.timer.job.isActive &&
                arm.timer.job === field(path.a.live, if (arm.krx) "krxRenewalTimer" else "renewalTimer")
        } && originalExpiries.all { (name, old) ->
            val fresh = field(path.a.live, name) as Job
            old.isCompleted && fresh !== old && fresh.isActive
        } && rec.nowNs() < checkNotNull(cmd.timing.fresh).conservativeLimitNs
    }

    private fun ledger(): Boolean {
        val old = cmd.original.fence.grant
        val fresh = path.a.fence.grant
        val actual = field(pac, "rejectionLedger") as TopicRejectionLedger
        val c = finalState.contest
        val k = checkNotNull(c.key)
        val b = checkNotNull(rig.base)
        val rotated = publications.filter { it.raw.mark != null }
        val lastKey = checkNotNull(initial.contest.key)
        check(rotated.isNotEmpty() && causes.keys.toList() == rotated && rotated.all { it.raw.bound })
        var moved = false
        for (read in rotated) {
            val v = read.contest
            check(v.rejectedPermit == b.view.rejected && v.withheld == null && v.reopenOwed == null)
            if (v.key != lastKey) {
                moved = true
                check(v.key == k && v.state.phase.name in setOf("NONE", "OPEN") &&
                    v.state.permitSeq in b.view.permit..path.a.origin.permit)
            } else check(!moved && v.state == initial.contest.state)
        }
        return moved && old != fresh && actual.pendingReservations().isEmpty() &&
            listOf(old, fresh).all { grant ->
                val v = pac.rejectionView(grant)
                v.pendingOrders.isEmpty() && v.latestReported == null && v.latestCurrent == null
            } && handovers.isEmpty() && c.state.phase.name == "OPEN" && c.rejectedPermit == b.view.rejected &&
            c.state.permitSeq == path.a.origin.permit && c.reapproval.truthfulOrder == rig.bodyQuery?.order &&
            c.withheld == null && c.reopenOwed == null && c.key != lastKey &&
            view(old, fresh, c) == settled.view && field(session, "consumedPermit") == path.a.origin.permit
    }

    private fun delegates(): Boolean {
        val source = m.sourceResults.copyLocked()
        return installed() && wrapped.get() && starts.size == 2 && starts.size == fetches.size &&
            fetches.indices.all { i -> fetches[i].result === source[i] && fetches[i].exit != null } &&
            answers.size == starts.size && applies.size == answers.size && m.loads.copyLocked().all { it.returnedSame } &&
            identities.size == m.identityReads.size && identities.count { it.result == null } ==
                m.identityReads.copyLocked().count { it.second } &&
            identities.all { it.exit != null } &&
            m.reservations.isEmpty() && m.processed.isEmpty() && m.abandoned.isEmpty() &&
            cmd.attempts.all { a -> cmd.discards.single { it.attempt === a.raw }.let { !it.failed && it.returnedNs != null } } &&
            rig.rests.all { it.outcome != null && it.exitedNs != null } && rig.failure == null &&
            rig.hooks.miClockFailure == null && rec.problems().isEmpty()
    }

    override fun review(): S64cMiAudit.Review {
        rig.requireSerial()
        check(stillClosed() && support.isEmpty() && settlement(finalState) == settled)
        transportIdle()
        val pins = rig.pins
        val ids = pins.reviewed.associateWith { pins.reviewId(it) }
        val ranges = mapOf("publication" to publications.size, "start" to starts.size, "identity" to identities.size,
            "fetch" to fetches.size, "apply" to applies.size, "clock" to cmd.clocks.size, "edge" to edges.size,
            "effect" to intervals.size, "timer" to timerReads.size, "floor" to floors.size,
            "issuer" to roots.size, "exchange" to resources.exchanges.size, "rest" to resources.rests.size,
            "probe" to resources.probes.size, "trace" to resources.traceSize, "retirement" to cmd.retirementReads.size,
            "feed" to feeds.size, "grant" to rig.grants.size, "kWrite" to writes.size,
            "grantResult" to rig.grantResults.size,
            "sourceResult" to m.sourceResults.size, "storeLoad" to m.loads.size, "registration" to starts.size,
            "reserve" to m.reservations.size, "processed" to m.processed.size, "abandoned" to m.abandoned.size,
            "handover" to handovers.size, "attempt" to cmd.attempts.size, "discard" to cmd.discards.size,
            "decode" to cmd.decoded.size, "commandTimer" to cmd.arms.size, "schedule" to scheduleReads.size,
            "approval" to approvalReads.size, "body" to resources.bodies.size, "io" to resources.io.size)
        fun proof(name: String, ok: Boolean): Boolean {
            support += Support(name, ids, 1, window.seq, window.at, ranges, ok)
            return ok
        }
        pins.requireClass(pac.javaClass)
        pins.requireClass(session.javaClass)
        pins.requireClass(javaClass)
        val calls = ids.keys.containsAll(setOf(Pin.LOAD_SHA, Pin.LINES, Pin.CALL_SITES, Pin.LAMBDA_BRIDGE, Pin.CAPTURE)) &&
            ids.values.all { it.length == 64 } && intervals.map { it.kind } == listOf(APPLY_ACK, ON_ACK, COMMAND_FINISHED) &&
            audit.normalEffects().map { it.first } == intervals.map { it.kind } &&
            intervals.all { it.from.seq < it.to.seq && it.proof.isNotEmpty() && it.path === path } &&
            edges.size == 8 && proveFirst(path).size == 4 && proveFirst(cmd.first).size == 4
        val all = resources
        val previous = originalResources
        val complete = all.queries.size == 2 && all.queries.first() === previous.queries.single() &&
            all.links.first() === previous.links.single() && all.io.first() === previous.io.single() &&
            all.bodies.single().query === rig.bodyQuery && previous.bodies.isEmpty() &&
            previous.exchanges.all { x -> all.exchanges.any { it === x } } &&
            previous.rests.all { r -> all.rests.any { it === r } } &&
            all.rests.size == rig.rests.size && all.exchanges.size == window.api &&
            all.observedJobsDone() && stillClosed()
        return S64cMiAudit.Review(rec.site, cmd.original.cmd,
            proof("linesAndCalls", calls), proof("noOtherResult", branch()),
            proof("ledgersAndContest", ledger()), proof("allTimers", timers()),
            proof("allDelegates", delegates()), proof("allResources", complete))
    }

    private fun Inventory.observedJobsDone() = (queries.map { it.job } + io + rests.map { it.job } + probes).all {
        it.isCompleted && m.trace.countEvents("JOB_COMPLETION", it, it) == 1
    } && exchanges.all { it.exchange.bodyEnd != null }

    override fun counts(): Map<Kind, Int> {
        rig.requireSerial()
        check(support.size == 6 && support.all { it.verified } && stillClosed())
        val a = path.a
        // PAC는 같은 토큰의 재조회에도 새 fence를 만든다. 실제 반환과 전달을 순서대로 한 번씩 맞춘다.
        val results = rig.grantResults.filter { it.fence?.grant == a.fence.grant }
        val grants = rig.grants.filter { it.fence?.grant == a.fence.grant }
        check(grants.isNotEmpty() && grants.size == results.size && grants.first().fence === a.fence &&
            grants.last().fence === field(checkNotNull(field(rig.runtime, "deliverer")), "delivered"))
        for ((i, grant) in grants.withIndex()) {
            val result = results[i]
            check(grant.allowed == true && grant.origin == TopicGrantOrigin.NewContext &&
                grant.fence == a.fence && grant.fence === result.fence && result.snapshot === finalState.snapshot &&
                (0 until i).none { grants[it].fence === grant.fence })
        }
        check(premiums.single().let { it.owner === a && it.snapshot === finalState.snapshot &&
            it.from.at.seq < it.at.seq && it.at.seq < bases.single().at.seq } &&
            bases.single().at.seq < feeds.first().at.seq && feeds.all { it.a === a } &&
            increments.all { it.previous < it.generation && it.at.seq > bases.single().at.seq } &&
            increments.map { it.topic }.toSet() == rig.general && promotions.size == 2 &&
            promotions.all { it.path === path && it.active === a.capture && it.stamp == a.raw.stamp &&
                it.epoch == a.origin.epoch } &&
            promotions.first().at.seq < feeds.first { rig.k in it.selected }.at.seq &&
            promotions.last().at.seq > feeds.first { rig.k in it.selected }.at.seq)
        return mapOf(PREMIUM to premiums.size, GENERAL_BASE to bases.size, GENERAL_RX to increments.size,
            CAPTURE to promotions.count { it.receipt === cmd.first.a.capture }, RECEIPT to promotions.count { it.receipt === it.active })
    }
}
