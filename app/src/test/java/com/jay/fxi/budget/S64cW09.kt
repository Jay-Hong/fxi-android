package com.jay.fxi.budget

import com.jay.fxi.data.entitlements.*
import com.jay.fxi.data.entitlements.purge.PurgeCause
import com.jay.fxi.data.graph.GraphKey
import com.jay.fxi.data.graph.GraphV2Domain
import com.jay.fxi.data.graph.GraphV2RequestCoordinator
import com.jay.fxi.data.auth.AuthIdentityFence
import com.jay.fxi.data.remote.*
import com.jay.fxi.domain.model.FreeTab
import com.jay.fxi.domain.model.GraphCatalog
import com.jay.fxi.domain.model.GraphPeriod
import com.jay.fxi.domain.model.TopicLeaseGrant
import com.jay.fxi.domain.model.TopicLeaseRegistry
import com.jay.fxi.domain.model.TopicRejectionReason
import com.jay.fxi.domain.model.TopicSubscriptionStateStore
import com.jay.fxi.time.AppClock
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.RecordedRequest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue

/**
 * W09's normal rows (KRX beta slice 1, design r5.1): what the issuer, the session and the wire did under a server that keeps
 * refusing KRX, and the rows that press on them. Everything is read through the hooks the rig already injects; each original is
 * called once, with its own value and exception. A reading that fails is kept as a fault and fails the row, never the product.
 */
internal interface W09Host {
    val label: String
    val measures: S64cI2Measures
    val wire: S64cI2Wire
    val recorder: SendRecorder
    val coordinator: PremiumAccessCoordinator
    fun now(): Long
    fun received(): List<String>
    /** Every topic the row asks for besides KRX. */
    val general: Set<String>
    /** Every KRX subscribe the socket took, in order. */
    fun attempts(): List<S64cI2Attempt>
    /** What [job]'s own REST read under [issue] came back with; null until it is back. */
    fun returned(issue: Long, job: Job): TopicSnapshotOutcome?
    /** Queues [block] on the session's own serial dispatcher. */
    fun post(block: () -> Unit)
    suspend fun <T> onRuntime(block: () -> T): T
    suspend fun start()
    suspend fun first(): S64cI2Attempt
    suspend fun pump()
    suspend fun waitAt(first: String, deadline: Long, predicate: suspend () -> Boolean)
    fun generalDelivered(): Boolean
    fun pre(suffix: String, yes: Boolean)
    /** [block] runs at the head of every pump until it is replaced. */
    fun duty(block: suspend () -> Unit)
    /** The process's graph coordinator, once it is built. Its state is read on Main alone. */
    fun graph(): GraphV2RequestCoordinator?
    suspend fun <T> onMain(block: () -> T): T
    /** What the row's own graph observation is missing. */
    fun graphProblems(): List<String>
    /** The server's own release: every unanswered or later KRX subscribe is accepted from here on. */
    fun stopPressure()
    /**
     * The run's common ending, which can be asked again: until every original job, body and receipt is over, or until [current], asked on
     * the session's dispatcher, no longer holds; false for the latter. Fails at [deadline].
     */
    suspend fun finishJobs(deadline: Long, current: () -> Boolean): Boolean
    /** Without waiting: how many jobs, commands and reads the run has begun, if every one is over and [current] holds; null otherwise. */
    suspend fun jobsOver(current: () -> Boolean): List<Any>?
    fun watchdog()
    /** Every rotation of the issuer's record fails with [failure] from here on, until [letRotations]. */
    fun failRotations(failure: Exception)
    fun letRotations()
    /** What the failed rotations were given, in order. */
    fun failedRotations(): List<Throwable>
}

private const val KRX = TopicCatalogue.KRX_FUTURES
private const val ISSUE_HEADER = "X-W09-Issue"
private val PAC = PremiumAccessCoordinator::class.java.name
private val RECHECK = RecheckSchedule::class.java.name
private val SESSION = TopicSessionCoordinator::class.java.name
private val COMMAND = TopicSubscribeCommand::class.java.name
private val GRAPH = GraphV2RequestCoordinator::class.java.name
private val OBSERVED_STORE = "$PAC\$ObservedStore"

/** The methods of [owners] on [stack], innermost first, without Kotlin's accessor, module and value-class name marks. */
private fun methods(stack: Array<StackTraceElement>, vararg owners: String): List<String> =
    stack.filter { frame -> owners.any { frame.className == it || frame.className.startsWith("$it$") } }
        .map { it.methodName.removePrefix("access$").substringBefore('$').substringBefore('-') }

private fun peek(owner: Any, name: String): Any? = S64cAssembly.field(owner, name)

/** Keeps the refusal being handled readable through the NonCancellable stretches of its handling. No Job, no dispatcher. */
private class W09Reserved(private val reservation: TopicRejectionReservation) :
    ThreadContextElement<TopicRejectionReservation?>, AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<W09Reserved> {
        private val current = ThreadLocal<TopicRejectionReservation?>()
        fun current(): TopicRejectionReservation? = current.get()
    }

    override fun updateThreadContext(context: CoroutineContext): TopicRejectionReservation? =
        current.get().also { current.set(reservation) }

    override fun restoreThreadContext(context: CoroutineContext, oldState: TopicRejectionReservation?) {
        if (oldState == null) current.remove() else current.set(oldState)
    }
}

/** Numbers opaque values (fences, keys, grants) in the order they appear, so the record names none of them. */
private class W09Numbers {
    private val seen = LinkedHashMap<Any, Int>()
    fun of(value: Any?): Int? = value?.let { seen.getOrPut(it) { seen.size + 1 } }
}

/** What the observer read, in one order. [view] is there only when the issuer's lock was held. */
internal class W09Observer(private val label: String, private val now: () -> Long) {
    class Demand(val original: Any, val binding: Long, val intent: RefreshIntent, val raisedAt: Long, val only: Boolean)
    class View(
        val state: KrxContestState, val key: KrxContestKey?, val demand: Demand?, val binding: Long, val rejected: Long,
        val withheld: Any?, val reopen: Any?, val evidence: KrxReapprovalEvidence?,
        /** The capability as the issuer itself holds it, whatever the contest lets anyone see. */
        val krx: KrxCapabilityState,
        /** The queries that are out. */
        val out: Set<Long>,
        val generation: Long
    )

    enum class StepEvent { HIDE, KEY, ANSWER, VISIBLE, HOLD }
    enum class Cause { WS, REST }
    sealed interface What
    class Step(val event: StepEvent) : What
    class Arm(val attempt: Int, val floor: Long?) : What
    /** A dedicated query's five seconds since the last start, looked at: where what a rotation owes is first held to them. */
    class Gap(val inLossRecovery: Boolean) : What
    class Query(val order: Long, val origin: QueryOrigin, val intent: RefreshIntent, val only: Boolean, val attempt: Int, val floor: Long?) : What
    class Judged(val order: Long, val fence: AccessFence, val outcome: EntitlementsOutcome) : What
    class Answer(val order: Long, val active: Boolean) : What
    /** The answer is through: the last thing under the very hold of the lock it was taken in with. */
    class After(val order: Long) : What
    /** [byStore] says that the issuer's store wrapper published it on its own, as it does behind each of its calls. */
    class Publish(val snapshot: TopicAccessSnapshot, val byStore: Boolean) : What
    /** What anyone outside the issuer sees of KRX, from here on: every write of it, also one that changes nothing. */
    class EffectiveKrx(val value: KrxCapabilityState) : What
    /** [callers] are the issuer's own methods, without the wrapper every one of its store calls goes through. */
    class Loaded(val callers: List<String>, val record: AccessEpochRecord) : What
    class Rotated(val user: Boolean, val krx: Boolean, val before: String?, val after: String?, val failure: Throwable?) : What {
        val changed get() = failure == null && krx && after != null && after != before
    }
    class Reserve(val reservation: TopicRejectionReservation, val cause: Cause) : What
    class Sent(val attempt: S64cI2Attempt, val purpose: TopicCommandPurpose, val registered: Long?, val before: Slot, val after: Slot) : What
    class Promoted(val request: String) : What
    /** A subscribe with KRX in it passed its last check, under the publication [revision], and goes out next. */
    class Ready(val request: String, val revision: Long) : What
    /** The session numbered a logical KRX read, a retry's too, under the publication [revision]; [floor] is the shared one it read just before. */
    class Booked(val issue: Long, val revision: Long?, val floor: Long) : What
    /** The session let an answer in, by its own clock; what the answer brings is applied in the same turn. */
    data object Admitted : What
    /** The connection's leases besides KRX's, as an acknowledgement that changed any of them left them. */
    class Leased(val generation: Long, val before: Map<String, TopicLeaseGrant>, val held: Map<String, TopicLeaseGrant>) : What
    /** The row's own mark: right behind it comes the server's refusal. */
    data object Marked : What
    data object Looked : What
    /** The answer's reading of the record failed on this row's word, before the store was asked. */
    class Lost(val order: Long, val failure: Exception, val job: Job?) : What
    data object Closed : What
    class Raw(val seq: Int, val at: Long, val job: Job?, val entry: TopicRejectionReservation?, val view: View?, val what: What)

    /** The session's KRX obligations around one physical subscribe. Owed is (permit, grant epoch, origin, use). */
    class Owed(val permit: Long, val epoch: Long, val origin: String, val use: Any)
    class Slot(
        val consumed: Long, val owed: Owed?, val started: Set<Long>, val receiptEpoch: Long?, val receiptPermit: Long?,
        val issuedEpoch: Long?, val epoch: Long, val generation: Long?
    ) {
        val satisfied get() = issuedEpoch == epoch || receiptEpoch == epoch
    }

    /** A read as the session issued it, and at the entry of its service: the identity the call itself came with, and the grant's turn by then. */
    class Issue(
        val id: Long, val at: Long, val permit: Long, val epoch: Long, val origin: String, val marker: KrxSendMarker, val owner: TopicSessionFence, val use: Any,
        private val called: AuthIdentityFence?, private val turn: Long
    ) {
        val own get() = owner.identity == called && epoch == turn
    }
    /** The session as an issue's answer came back to the ladder. [open] leaves the number of attempts as the one thing that could end it. */
    class Return(val issue: Long, val at: Long, val floor: Long, val open: Boolean, val why: String) {
        /** The ladder's next clock read: the one that says whether there is anything left to wait for. */
        @Volatile var again: Long? = null
    }
    /** A wait of a ladder's own job on the session's clock, [behind] the issue whose answer it had by then; [over] stays null when it was cancelled. */
    class Wait(val behind: Long?) { @Volatile var over: Long? = null }
    class Ladder(val id: Long, val at: Long, val permit: Long?, val revision: Long) {
        @Volatile var job: Job? = null
        @Volatile var endedAt: Long? = null
        @Volatile var end: String? = null
        /** Whether the job left its last answer with the session, which it does only when the ladder is over. */
        @Volatile var answered = false
        val returns = java.util.concurrent.CopyOnWriteArrayList<Return>()
        val waits = java.util.concurrent.CopyOnWriteArrayList<Wait>()
        /** Every logical issue of this ladder, the retries' too; [seen] holds those that reached a request. */
        val issues = java.util.concurrent.CopyOnWriteArrayList(listOf(id))
        val seen = java.util.concurrent.ConcurrentHashMap<Long, Issue>()
    }

    private val lock = Any()
    private val raws = mutableListOf<Raw>()
    private val faults = mutableListOf<String>()
    private val ladders = java.util.concurrent.CopyOnWriteArrayList<Ladder>()
    private val registered = java.util.WeakHashMap<Job, Long>()
    /** The identity each ladder's job last asked the KRX service with. */
    private val calls = java.util.WeakHashMap<Job, AuthIdentityFence>()
    /** The answer being taken in. Set and read by whoever holds the issuer's lock, and gone with that hold. */
    private var answering: Long? = null
    private lateinit var measures: S64cI2Measures
    private lateinit var post: (() -> Unit) -> Unit
    private lateinit var pac: PremiumAccessCoordinator
    private lateinit var schedule: Any
    private lateinit var handover: Any
    private var lastEpoch: String? = null
    private var leases: Leased? = null
    private var session: TopicSessionCoordinator? = null
    private var restore: () -> Unit = {}
    @Volatile private var watching = true
    /** Set for a row with a graph on screen. */
    var graph: W09Graph? = null
        private set
    /** Asked under the issuer's lock as an answer comes in: what the answer's own reading of the record fails with, once. */
    @Volatile var losing: (Long) -> Exception? = { null }
    @Volatile private var doomed: Lost? = null
    /** What left the issuer's or the session's jobs uncaught; only a row that breaks something on purpose collects it. */
    val escaped = java.util.concurrent.CopyOnWriteArrayList<Throwable>()

    fun raws(): List<Raw> = synchronized(lock) { raws.toList() }
    fun session(): TopicSessionCoordinator = checkNotNull(session) { "precondition($label):observation-session" }
    fun faults(): List<String> = synchronized(lock) { faults.toList() }
    fun ladders(): List<Ladder> = ladders.toList()
    fun ladderOf(issue: Long): Ladder? = ladders.singleOrNull { issue in it.issues }

    private fun fault(where: String, failure: Any) = synchronized(lock) { faults += "$where: $failure" }

    private inline fun watch(where: String, block: () -> Unit) {
        if (watching) try { block() } catch (failure: Throwable) { fault(where, failure) }
    }

    private fun add(at: Long, what: What, view: View? = null): Raw {
        val raw = { seq: Int -> Raw(seq, at, S64cCurrentCoroutine.job(), W09Reserved.current(), view, what) }
        return synchronized(lock) { raw(raws.size).also { raws += it } }
    }

    fun mark(): Raw = add(now(), Marked)

    /** Only while the issuer's lock is held. */
    private fun view(): View = View(
        checkNotNull(peek(pac, "contestState")) as KrxContestState, peek(pac, "contestKey") as KrxContestKey?,
        peek(pac, "recheckDemand")?.let {
            Demand(it, peek(it, "binding") as Long, peek(it, "intent") as RefreshIntent, peek(it, "raisedAt") as Long, peek(it, "reapprovalOnly") as Boolean)
        },
        peek(pac, "probeEpoch") as Long, peek(handover, "rejectedPermit") as Long, peek(handover, "withheld"), peek(handover, "reopenOwed"),
        peek(pac, "reapprovalEvidence") as KrxReapprovalEvidence?, peek(checkNotNull(peek(pac, "_krx")), "value") as KrxCapabilityState,
        (peek(pac, "inFlightQueries") as Map<*, *>).keys.mapTo(mutableSetOf()) { it as Long }, peek(pac, "decisionGeneration") as Long
    )

    /** [base] with every reading of this observer around it, and the tether graph's when the row has one on screen. */
    fun hooks(base: S64cRigHooks, host: W09Host, active: Boolean, breaks: Boolean): S64cRigHooks {
        measures = host.measures
        post = host::post
        val graph = if (active) W09Graph(now, host::graph) { where, block -> watch(where, block) } else null
        this.graph = graph
        return S64cRigHooks(
            contest = base.contest, observeJobs = base.observeJobs, source = base.source, jitter = base.jitter,
            bootstrap = { real ->
                val service = base.bootstrap(real)
                val called: S64cBootstrap = { fence, topic, admitted ->
                    if (topic == KRX) currentCoroutineContext()[Job]?.let { synchronized(calls) { calls[it] = fence } }
                    service(fence, topic, admitted)
                }
                called
            },
            service = { retrofit ->
                val client = retrofit.callFactory() as OkHttpClient
                // Names the issue to the server alone; the recorder's key has no headers.
                base.service(retrofit.newBuilder().client(client.newBuilder().addInterceptor { chain ->
                    val issue = chain.request().tag(S64cIssueLink::class.java)?.originalIssue
                    chain.proceed(if (issue == null) chain.request()
                        else chain.request().newBuilder().header(ISSUE_HEADER, peek(issue, "requestId").toString()).build())
                }.build()).build()).also { graph?.observe(host.recorder) }
            },
            store = { store(base.store(it)) },
            issuer = { issuer(base.issuer(it)) },
            topicClock = { topicClock(base.topicClock(it)) },
            recheckClock = { original ->
                val clock = base.recheckClock(original)
                RecheckClock { clock.elapsedMillis().also { at -> watch("clock") { recheck(at) } } }
            },
            pacReady = { ready -> base.pacReady(ready); watch("pac") { attach(ready) } },
            // The builder takes the assembly's one switch: with OFF there, the graph would not follow a permit at all.
            graphSwitch = { it },
            graphClock = { original -> base.graphClock(original).let { graph?.clock(it) ?: it } },
            graphAuthority = { original -> base.graphAuthority(original).let { graph?.authority(it) ?: it } },
            initialTab = if (active) FreeTab.TETHER else base.initialTab,
            context = if (breaks) CoroutineExceptionHandler { _, failure -> escaped += failure } else base.context
        )
    }

    private fun recheck(at: Long) {
        val called = methods(Throwable().stackTrace, PAC, RECHECK)
        when (called.firstOrNull()) {
            "stepContestLocked" -> {
                val event = when (val caller = called.first { it != "stepContestLocked" }) {
                    "hideKrxContestLocked" -> StepEvent.HIDE
                    "syncContestKeyLocked" -> StepEvent.KEY
                    "answerKrxContestLocked" -> StepEvent.ANSWER
                    "publishLocked" -> StepEvent.VISIBLE
                    "invokeSuspend" -> StepEvent.HOLD
                    else -> error("a contest step from $caller")
                }
                add(at, Step(event), view())
            }
            "reapprovalMayProceedLocked" -> add(at, Gap("lossRecoveryRoundLocked" in called), view())
            "schedule" -> add(at, Arm(peek(schedule, "consecutiveAttempts") as Int, peek(schedule, "earliestAllowedAtMillis") as Long?), view())
        }
    }

    private fun attach(ready: PremiumAccessCoordinator) {
        pac = ready
        // With a restart coordinator an answer could be turned down for more reasons than this observer tells apart.
        check(peek(ready, "restart") == null) { "an issuer with a restart coordinator" }
        schedule = checkNotNull(peek(ready, "schedule"))
        handover = checkNotNull(peek(ready, "krxHandoverState"))
        val mutex = peek(ready, "mutex") as Mutex
        val locks = PremiumAccessCoordinator::class.java.getDeclaredField("mutex").apply { isAccessible = true }
        locks.set(ready, object : Mutex by mutex {
            override fun unlock(owner: Any?) {
                watch("after") { answering?.let { order -> answering = null; add(now(), After(order), view()) } }
                mutex.unlock(owner)
            }
        })
        val effects = PremiumAccessCoordinator::class.java.getDeclaredField("_effectiveKrx").apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST") val effective = effects.get(ready) as MutableStateFlow<KrxCapabilityState>
        @OptIn(ExperimentalForInheritanceCoroutinesApi::class)
        effects.set(ready, object : MutableStateFlow<KrxCapabilityState> by effective {
            override var value: KrxCapabilityState
                get() = effective.value
                set(value) {
                    effective.value = value
                    watch("shown") { add(now(), EffectiveKrx(value)) }
                }
        })
        (ready.onAccessPublishedForTest as KrxOnPublicationCheck).observe { snapshot ->
            watch("publish") { add(now(), Publish(snapshot, Throwable().stackTrace.any { it.className.startsWith(OBSERVED_STORE) }), view()) }
        }
        val started = ready.onQueryStartedForTest
        val startedHere: (Long, Long, QueryOrigin, RefreshIntent, Boolean) -> Unit = { order, at, origin, intent, only ->
            started?.invoke(order, at, origin, intent, only)
            watch("query") {
                add(at, Query(order, origin, intent, only, peek(schedule, "consecutiveAttempts") as Int, peek(schedule, "earliestAllowedAtMillis") as Long?), view())
            }
        }
        val answered = ready.onAnswerForTest
        val answeredHere: (Long, RefreshIntent, Boolean) -> Unit = { order, intent, active ->
            answered?.invoke(order, intent, active)
            watch("answer") {
                check(answering == null) { "answer $answering is still being taken in" }
                answering = order
                add(now(), Answer(order, active), view())
                val outcome = (raws().last { (it.what as? Judged)?.order == order }.what as Judged).outcome
                if ((outcome as? EntitlementsOutcome.StableActive)?.krxVisible == true)
                    losing(order)?.let { doomed = Lost(order, it, S64cCurrentCoroutine.job()) }
            }
        }
        val judged = ready.beforeAnswerAppliedForTest
        val judgedHere: suspend (Long, AccessFence, EntitlementsIdentity, EntitlementsOutcome) -> Unit = { order, fence, identity, outcome ->
            judged?.invoke(order, fence, identity, outcome)
            watch("judged") { add(now(), Judged(order, fence, outcome)) }
        }
        ready.onQueryStartedForTest = startedHere
        ready.onAnswerForTest = answeredHere
        ready.beforeAnswerAppliedForTest = judgedHere
        restore = {
            check(ready.onQueryStartedForTest === startedHere && ready.onAnswerForTest === answeredHere &&
                ready.beforeAnswerAppliedForTest === judgedHere) { "precondition($label):observation-hook-drift" }
            ready.onQueryStartedForTest = started
            ready.onAnswerForTest = answered
            ready.beforeAnswerAppliedForTest = judged
            locks.set(ready, mutex)
            effects.set(ready, effective)
        }
    }

    private fun store(real: AccessEpochStore) = object : AccessEpochStore by real {
        override suspend fun load(): AccessEpochRecord {
            val callers = methods(Throwable().stackTrace.filterNot { it.className.startsWith(OBSERVED_STORE) }.toTypedArray(), PAC)
            doomed?.takeIf { it.job === S64cCurrentCoroutine.job() }?.let { lost ->
                doomed = null
                watch("lost answer") { check("apply" in callers) { "read from $callers" }; add(now(), lost) }
                throw lost.failure
            }
            return real.load().also { record -> watch("load") { lastEpoch = record.krxCapabilityEpoch; add(now(), Loaded(callers, record)) } }
        }

        override suspend fun beginRotation(rotateUser: Boolean, rotateKrx: Boolean) =
            rotation(rotateUser, rotateKrx) { real.beginRotation(rotateUser, rotateKrx) }

        override suspend fun beginRotation(rotateUser: Boolean, rotateKrx: Boolean, cause: PurgeCause) =
            rotation(rotateUser, rotateKrx) { real.beginRotation(rotateUser, rotateKrx, cause) }

        private suspend fun rotation(user: Boolean, krx: Boolean, original: suspend () -> AccessEpochRecord): AccessEpochRecord {
            val before = lastEpoch
            val record = try {
                original()
            } catch (failure: Throwable) {
                watch("rotation") { add(now(), Rotated(user, krx, before, null, failure)) }
                throw failure
            }
            watch("rotation") { lastEpoch = record.krxCapabilityEpoch; add(now(), Rotated(user, krx, before, record.krxCapabilityEpoch, null)) }
            return record
        }
    }

    private fun issuer(real: TopicGrantIssuer) = object : TopicGrantIssuer by real {
        override fun reserveRejection(grant: TopicGrantToken, reasons: Collection<TopicRejectionReason>) =
            real.reserveRejection(grant, reasons).also(::reserved)

        override fun reserveRejection(grant: TopicGrantToken, reasons: Collection<TopicRejectionReason>, marker: KrxSendMarker?) =
            real.reserveRejection(grant, reasons, marker).also(::reserved)

        private fun reserved(reservation: TopicRejectionReservation) = watch("reserve") {
            val callers = methods(Throwable().stackTrace, SESSION)
            val cause = when (callers.firstOrNull()) {
                "onAcknowledged", "admitsAnswer" -> Cause.WS
                // The only other report is the loop's own, on a REST answer it takes in.
                "dispatch" -> Cause.REST
                else -> error("a refusal reported from $callers")
            }
            add(now(), Reserve(reservation, cause))
        }

        /** The original is entered exactly once: already cancelled, or cancelled before the element is in place, it runs without it. */
        override suspend fun onTopicRejected(reservation: TopicRejectionReservation) {
            if (!currentCoroutineContext().isActive) return real.onTopicRejected(reservation)
            var entered = false
            try {
                withContext(W09Reserved(reservation)) {
                    entered = true
                    real.onTopicRejected(reservation)
                }
            } catch (cancelled: CancellationException) {
                if (entered) throw cancelled
                real.onTopicRejected(reservation)
            }
        }
    }

    private fun topicClock(real: TopicCommandClock) = object : TopicCommandClock by real {
        override fun nowMillis(): Long = real.nowMillis().also { at ->
            watch("topic clock") {
                val called = methods(Throwable().stackTrace, SESSION, COMMAND)
                when (called.firstOrNull()) {
                    "issueKrxBootstrap" -> issued(at, "issueOwedBootstraps" in called)
                    "invokeSuspend" -> returned(at)
                    "register" -> S64cCurrentCoroutine.job()?.let { synchronized(registered) { registered[it] = at } }
                    "admitKrxAcknowledgement" -> {
                        val active = peek(checkNotNull(peek(session(), "connection")), "krxActive")
                        add(at, Promoted(peek(checkNotNull(active), "requestId") as String))
                    }
                    "admitsAnswer" -> add(at, Admitted)
                    "applyLeases" -> leased(at)
                }
            }
        }

        override suspend fun sleep(duration: Duration) {
            val job = currentCoroutineContext()[Job]
            val wait = ladders.singleOrNull { it.job === job }?.let { ladder ->
                val last = ladder.issues.last()
                Wait(last.takeIf { ladder.returns.any { it.issue == last } }).also { ladder.waits += it }
            }
            real.sleep(duration)
            wait?.over = now()
        }
    }

    /** The session has just taken an acknowledgement's leases into its own registry. */
    private fun leased(at: Long) {
        val connection = checkNotNull(peek(session(), "connection"))
        val generation = peek(connection, "generation") as Long
        val held = (peek(connection, "leases") as TopicLeaseRegistry).held
        val before = leases?.takeIf { it.generation == generation }?.held.orEmpty()
        if (held == before) return
        leases = Leased(generation, before, held).also { add(at, it) }
    }

    /** On the session's dispatcher: how many frames of each of [topics] the app itself has taken in. */
    fun received(topics: Set<String>): Map<String, Long> =
        (peek(session(), "store") as TopicSubscriptionStateStore).snapshot.let { state -> topics.associateWith { state.stateFor(it).receiveGeneration } }

    @Suppress("UNCHECKED_CAST")
    private fun sharedFloor(): Long = (peek(session(), "bootstrapNotBeforeMillis") as () -> Long)()

    /** The session has just numbered a logical issue; its job is known once this turn of the dispatcher ends. */
    private fun issued(at: Long, first: Boolean) {
        val session = session()
        val id = peek(session, "nextBootstrapRequestId") as Long
        add(at, Booked(id, (peek(session, "krxSession") as KrxSessionStamp?)?.revision, sharedFloor()))
        if (first) {
            val ladder = Ladder(id, at, (peek(session, "krxSession") as KrxSessionStamp?)?.permitSeq, peek(session, "krxSnapshotRevision") as Long)
            ladders += ladder
            post { watch("ladder") {
                val job = checkNotNull((peek(session, "bootstrapsOut") as Map<*, *>)[id]?.let { peek(it, "job") }) { "ladder $id has no job" } as Job
                ladder.job = job
                job.invokeOnCompletion { cause ->
                    ladder.answered = ladder.issues.last() in peek(session, "krxRestIssues") as Map<*, *>
                    ladder.endedAt = now()
                    ladder.end = if (cause == null) "COMPLETED" else if (cause is CancellationException) "CANCELLED" else "FAILED"
                }
            } }
        } else {
            val job = S64cCurrentCoroutine.job()
            ladders.single { it.job === job }.issues += id
        }
    }

    /** A ladder's first clock read after its issue was sent is the one its policy judges the answer with. */
    private fun returned(at: Long) {
        val job = S64cCurrentCoroutine.job() ?: return
        val ladder = ladders.singleOrNull { it.job === job } ?: return
        val sent = ladder.seen[ladder.issues.last()] ?: return
        ladder.returns.singleOrNull { it.issue == sent.id }?.let { back ->
            if (back.again == null) back.again = at
            return
        }
        val session = session()
        val issue = (peek(session, "krxRestIssues") as Map<*, *>)[sent.id]
        val admits = issue != null && session.javaClass.getDeclaredMethod("krxIssueAdmitted", issue.javaClass).apply { isAccessible = true }.invoke(session, issue) == true
        val floor = sharedFloor()
        val spent = at - sent.at
        val revision = peek(session, "krxSnapshotRevision") as Long
        ladder.returns += Return(
            sent.id, at, floor, admits && spent in 0L..TopicBootstrapRetryPolicy.ATTEMPT_BUDGET_MILLIS && revision == ladder.revision && job.isActive,
            "admits $admits, took $spent, revision $revision of ${ladder.revision}, floor $floor at $at, active ${job.isActive}"
        )
    }

    /** On the session's dispatcher: both of the ladder's last inputs, its answer and its end, have been taken in. */
    fun over(ladder: Ladder): Boolean = ladder.end == "COMPLETED" && ladder.answered &&
        ladder.id !in peek(session(), "bootstrapsOut") as Map<*, *> && ladder.issues.last() !in peek(session(), "krxRestIssues") as Map<*, *>

    /** The issue the current ladder job is about to ask with; a retry's is its own, never the first one's. */
    suspend fun originalIssue(topic: String, onRuntime: suspend (() -> Any) -> Any): Any? {
        if (topic != KRX) return null
        val job = measures.trace.requireSuspendJob("precondition(D19):original-issue-exchange-direct-join")
        return onRuntime {
            val ladder = ladders.singleOrNull { it.job === job } ?: error("precondition(D19):original-issue-exchange-direct-join:no-ladder")
            val id = ladder.issues.last()
            val issue = checkNotNull((peek(session(), "krxRestIssues") as Map<*, *>)[id]) {
                "precondition(D19):original-issue-exchange-direct-join:issue-$id"
            }
            check(peek(issue, "requestId") == id) { "precondition(D19):original-issue-exchange-direct-join:number-$id" }
            ladder.seen[id] = Issue(id, peek(issue, "issuedAtMillis") as Long, (peek(issue, "stamp") as KrxSessionStamp).permitSeq,
                peek(issue, "grantEpoch") as Long, peek(issue, "origin").toString(), peek(issue, "marker") as KrxSendMarker,
                peek(issue, "owner") as TopicSessionFence, checkNotNull(peek(issue, "use")),
                synchronized(calls) { calls[job] }, peek(session(), "grantEpoch") as Long)
            issue
        }
    }

    /** On the session's dispatcher, once the session exists and before it is online. */
    fun attach(session: TopicSessionCoordinator) {
        this.session = session
        val previous = session.krxAttemptBoundaryDecorator
        session.krxAttemptBoundaryDecorator = { original ->
            val delegate = previous?.invoke(original) ?: original
            object : KrxCommandAttemptBoundary by delegate {
                override fun beforeEncode(attempt: S64cI2Attempt): KrxAttemptCheck = delegate.beforeEncode(attempt).also { check ->
                    if (check == KrxAttemptCheck.READY && KRX in attempt.topics) watch("ready") { add(now(), Ready(attempt.requestId, attempt.stamp.revision)) }
                }

                override fun sent(attempt: S64cI2Attempt) {
                    val at = now()
                    var before: Slot? = null
                    watch("before sent") { before = slot() }
                    delegate.sent(attempt)
                    watch("sent") {
                        val asked = S64cCurrentCoroutine.job()?.let { synchronized(registered) { registered[it] } }
                        val command = (peek(checkNotNull(peek(session, "connection")), "commands") as Map<*, *>)[attempt.commandId]
                        add(at, Sent(attempt, peek(checkNotNull(command), "purpose") as TopicCommandPurpose, asked, checkNotNull(before), slot()))
                    }
                }
            }
        }
    }

    private fun slot(): Slot {
        val session = session()
        val receipt = peek(session, "krxWsReceipt")
        return Slot(
            peek(session, "consumedPermit") as Long,
            peek(session, "krxBootstrapOwed")?.let {
                Owed(peek(it, "permit") as Long, peek(it, "grantEpoch") as Long, peek(it, "origin").toString(), checkNotNull(peek(it, "use")))
            },
            (peek(session, "krxLaddersStarted") as Set<*>).mapTo(linkedSetOf()) { it as Long },
            receipt?.let { peek(it, "grantEpoch") as Long }, receipt?.let { (peek(it, "stamp") as KrxSessionStamp).permitSeq },
            peek(session, "krxInitialIssuedGrant") as Long?, peek(session, "grantEpoch") as Long,
            peek(session, "connection")?.let { peek(it, "generation") as Long }
        )
    }

    /** The publication and the contest view behind it, as one pair. */
    suspend fun settlementPublication() = (peek(pac, "mutex") as Mutex).withLock {
        pac.accessSnapshot to checkNotNull(pac.krxContestView)
    }

    /** Nothing this row made the issuer fail with, and no re-approval it owes for a sealed axis, is left. */
    suspend fun settledFaults(): Boolean = (peek(pac, "mutex") as Mutex).withLock {
        val ledger = checkNotNull(peek(pac, "lossSeals"))
        doomed == null && (peek(ledger, "reapproval") as Map<*, *>).isEmpty()
    }

    /** Whether KRX is shown with its seal on, read where nothing is half published. */
    suspend fun shownSealed(): Boolean = (peek(pac, "mutex") as Mutex).withLock {
        TopicAccessBlock.EXPLICIT_SEAL in pac.accessSnapshot.facts.capabilityBlocks && pac.krx.value == KrxCapabilityState.VISIBLE
    }

    /** A look at the issuer under its lock, on the books like every other. */
    suspend fun look(): View = (peek(pac, "mutex") as Mutex).withLock { view().also { add(now(), Looked, it) } }

    /** A last look at the issuer, so the last step has a result. Call once it is settled; a reading taken again looks again. */
    suspend fun close() {
        (peek(pac, "mutex") as Mutex).withLock { watch("close") { add(now(), Closed, view()) } }
    }

    fun restore() {
        watching = false
        graph?.restore()
        restore.invoke()
        restore = {}
    }
}

/**
 * The graph coordinator's flips (record format 5.1), read on its own loop: each event it takes in, through its clock, and each
 * request a due flip registers, through its use authority. What cannot be told apart stays unverified.
 */
internal class W09Graph(private val now: () -> Long, private val coordinator: () -> Any?, private val watch: (String, () -> Unit) -> Unit) {
    /**
     * The coordinator as an event found it. [earlier] says that a demand which goes before the night's refresh was due in it, [midnight]
     * that the refresh itself was; after both comes the flip.
     */
    class Look(
        val next: Long, val key: GraphKey?, val catalog: Any?, val tab: Any?, val held: GraphCatalog?, val catalogAt: kotlinx.datetime.Instant?,
        val flip: Long?, val flipRequest: Long?, private val earlier: Boolean, private val midnight: Boolean, val recovery: Boolean, val floor: kotlinx.datetime.Instant?,
        private val at: kotlinx.datetime.Instant, private val rowAt: Long
    ) {
        val fresh = held != null && catalogAt != null && at - catalogAt < GraphV2Domain.ttl(held)
        /** Something besides the flip could have registered in the event. */
        val others get() = earlier || midnight
        /** Nothing but the night's refresh could have, ahead of the flip. */
        val night get() = midnight && !earlier

        /** A time of the graph's own clock, on the row's. */
        fun inRow(time: kotlinx.datetime.Instant?): Long? = time?.let { rowAt + (it - at).inWholeMilliseconds }
    }

    class Flip(
        val number: Int, val at: Long, val generation: Long, val before: Look, val tab: Any, val catalog: Any?, val joined: Boolean,
        val cold: Boolean, val why: String?, val allowed: Boolean?, val epoch: String?
    ) {
        /** Whether the catalog this flip asked for was taken in; null while it is still out. */
        @Volatile var adopted: Boolean? = null
        /** Whether the next event found the flip holding this tab. Until then the coordinator may still have turned the call down. */
        @Volatile var connected = false

        /** A flip that has to bring its own catalog. The coordinator's own freshness mark is not asked: a failure may have left it. */
        fun owesCatalog(fresh: Boolean) =
            !joined && why == null && !fresh && before.catalog == null && before.tab == null && !cold && !before.recovery && before.floor == null
    }

    private val lock = Any()
    private val flips = mutableListOf<Flip>()
    /** What the day's own refresh registered at two minutes past midnight: its tab, and a catalog when one was due with it. */
    private val nightly = mutableListOf<Any>()
    private val sent = java.util.IdentityHashMap<SendRecorder.Exchange, Pair<GraphSendObservation.OriginMark, Int>>()
    private var last: Look? = null
    private var joining: Triple<Long, Any, Long>? = null
    /** The last request of the preparation; every later one has to come from a flip. */
    @Volatile private var prepared: Long? = null
    /** Whether the preparation's own catalog answer left a freshness time behind. */
    @Volatile var firstMarkedFresh = false
        private set
    private var restore: () -> Unit = {}

    fun flips(): List<Flip> = synchronized(lock) { flips.toList() }

    private fun owner() = checkNotNull(coordinator()) { "no graph coordinator yet" }
    private fun number(registration: Any) = peek(registration, "requestId") as Long
    private fun tabs(owner: Any) = peek(owner, "tabRequests") as Map<*, *>

    private fun look(owner: Any, at: kotlinx.datetime.Instant): Look {
        val key = peek(owner, "activeKey") as GraphKey?
        fun due(name: String) = peek(owner, name)?.let { peek(it, "deadline") as kotlinx.datetime.Instant? }?.let { at >= it } == true
        val recovery = key?.period == GraphPeriod.ONE_DAY && (peek(owner, "recoveryBudgets") as Map<*, *>).isNotEmpty()
        val flip = peek(owner, "flipOwner")
        return Look(
            peek(owner, "nextRequestId") as Long, key, peek(owner, "catalogRequest"), tabs(owner)[key],
            peek(checkNotNull(peek(owner, "snapshot")), "catalog") as GraphCatalog?, peek(owner, "catalogAt") as kotlinx.datetime.Instant?,
            flip?.let { peek(it, "generation") as Long }, flip?.let { peek(it, "requestId") as Long? },
            peek(owner, "deferredDemand") != null || due("coldOwner") || recovery, due("midnightOwner"), recovery,
            (peek(owner, "sharedRetryFloor") as kotlinx.datetime.Instant?)?.takeIf { at < it }, at, now()
        )
    }

    fun clock(real: AppClock) = AppClock {
        real.now().also { at ->
            watch("graph clock") { if (methods(Throwable().stackTrace, GRAPH).firstOrNull() == "handle") look(at) }
        }
    }

    /** On Main, at an event's head or with none running: settles what the events since the last look left behind. */
    fun look(at: kotlinx.datetime.Instant) {
        val owner = owner()
        val look = look(owner, at)
        val previous = last
        last = look
        previous ?: return
        synchronized(lock) {
            joining?.let { (generation, tab, since) ->
                if (look.flip == generation && look.flipRequest == number(tab) && peek(tab, "flipGeneration") == generation)
                    flips += Flip(flips.size + 1, since, generation, previous, tab, null, true, false, null, null, null)
            }
            joining = null
            flips.forEach {
                if (it.catalog != null && it.adopted == null && previous.catalog === it.catalog && look.catalog !== it.catalog)
                    it.adopted = look.held !== previous.held || look.catalogAt != previous.catalogAt
            }
            val own = flips.filter { !it.joined && it.before === previous }
            own.forEach {
                check(look.flip == it.generation && look.flipRequest == number(it.tab) && peek(it.tab, "flipGeneration") == it.generation) {
                    "flip ${it.number} was not connected to its tab"
                }
                it.connected = true
            }
            val from = maxOf(previous.next, prepared ?: return)
            // The night's refresh goes before a flip in the same event, and the flip then joins it. What was not there when the event
            // began and is not the flip's is the night's own, as long as nothing that goes before the night was due.
            val made = listOfNotNull(look.catalog?.takeIf { it !== previous.catalog }, look.tab?.takeIf { it !== previous.tab })
                .filter { new -> number(new) > from && own.none { it.tab === new || it.catalog === new } }
            val night = made.takeIf { previous.night && look.tab in it && peek(checkNotNull(look.tab), "midnightAttempt") == true &&
                it.all { new -> peek(new, "context") === peek(look.tab, "context") } }.orEmpty()
            nightly.addAll(night)
            check(look.next - from == own.sumOf { if (it.catalog == null) 1L else 2L } + night.size) {
                "requests ${from + 1}..${look.next} are not all a flip's or the night's"
            }
        }
    }

    fun authority(real: TopicUseAuthority): TopicUseAuthority = object : TopicUseAuthority by real {
        override fun admits(lifetime: TopicUseLifetime): Boolean = real.admits(lifetime).also { yes ->
            if (yes) watch("graph use") {
                val called = methods(Throwable().stackTrace, GRAPH)
                if ("wakeFlip" in called) when (called.takeWhile { it != "wakeFlip" }.distinct()) {
                    listOf("useAdmitted", "connectFlip", "startTab", "requestActive") -> flip(false)
                    listOf("useAdmitted", "connectFlip", "requestActive"), listOf("useAdmitted", "connectFlip") -> flip(true)
                }
            }
        }
    }

    /** Inside connectFlip, before it takes the deadline off the flip: the requests of this call are registered by now. */
    private fun flip(joined: Boolean) {
        val owner = owner()
        val before = checkNotNull(last) { "a flip before any event" }
        val flip = checkNotNull(peek(owner, "flipOwner"))
        val tab = checkNotNull(tabs(owner)[peek(flip, "key")])
        val generation = peek(flip, "generation") as Long
        synchronized(lock) {
            if (joined) {
                joining = Triple(generation, tab, now())
                return
            }
            val catalog = peek(owner, "catalogRequest")?.takeIf { it !== before.catalog }
            val why = when {
                before.others -> "another demand was due in the same event"
                number(tab) == before.next + 1 && catalog == null -> null
                number(tab) == before.next + 2 && catalog != null && number(catalog) == before.next + 1 &&
                    peek(catalog, "context") === peek(tab, "context") -> null
                else -> "tab ${number(tab)} and catalog ${catalog?.let(::number)} after ${before.next}"
            }
            val follows = checkNotNull(peek(owner, "capabilityConfiguration"))
            flips += Flip(flips.size + 1, now(), generation, before, tab, catalog, false, peek(owner, "coldOwner") != null, why,
                peek(follows, "allowed") as Boolean, peek(follows, "recordEpoch") as String?)
        }
    }

    /** Binds each exchange to the registration its own request carries. Composed over the recorder's hook; [restore] takes it off. */
    fun observe(recorder: SendRecorder) {
        val previous = recorder.onExchangeAllocated
        val hook: (SendRecorder.Exchange, okhttp3.Request) -> Unit = { exchange, request ->
            previous?.invoke(exchange, request)
            if (GraphSendObservation.isGraph(request)) watch("graph send") {
                val mark = GraphSendObservation.originOf(checkNotNull(request.tag(TopicUseTag::class.java)).context)
                synchronized(lock) { sent[exchange] = mark to sent.values.count { it.first.instance === mark.instance } }
            }
        }
        recorder.onExchangeAllocated = hook
        restore = {
            check(recorder.onExchangeAllocated === hook) { "precondition(W09):observation-recorder-hook-drift" }
            recorder.onExchangeAllocated = previous
        }
    }

    fun restore() {
        restore.invoke()
        restore = {}
    }

    private fun idle(owner: Any) = peek(owner, "catalogRequest") == null && tabs(owner).isEmpty() &&
        listOf("flipOwner", "coldOwner", "deferredDemand").all { peek(owner, it) == null }

    /** On Main: [flip]'s own tab was answered and confirmed, its own catalog turned down, and nothing is out, owed or waiting. */
    fun over(flip: Flip, key: GraphKey): Boolean = idle(owner()) && confirmed(owner(), key) &&
        answers(flip.tab) == listOf(200 to true) && answers(flip.catalog) == listOf(503 to true)

    /** The status of each exchange [registration] made, and whether its body is over. */
    private fun answers(registration: Any?) =
        synchronized(lock) { sent.filterValues { it.first.instance === registration }.keys.map { it.status to (it.bodyEnd != null) } }

    /** On Main: [key] is on screen with a confirmed answer and nothing is out or owed. A server that never answers a catalog left none. */
    fun ready(key: GraphKey, catalog: Boolean): Boolean {
        val owner = coordinator() ?: return false
        val held = peek(checkNotNull(peek(owner, "snapshot")), "catalog") as GraphCatalog?
        held?.let { check(GraphV2Domain.ttl(it) == 3_600.seconds) { "a catalog good for ${GraphV2Domain.ttl(it)}" } }
        return peek(owner, "activeKey") == key && idle(owner) && (held != null) == catalog && (!catalog || peek(owner, "catalogAt") != null) &&
            peek(owner, "sharedRetryFloor") == null && confirmed(owner, key) && sent().any { it.path.endsWith("/catalog") }
    }

    /** On Main: every request since [ready] is a flip's to explain. */
    fun prepared() {
        firstMarkedFresh = peek(owner(), "catalogAt") != null
        prepared = peek(owner(), "nextRequestId") as Long
    }

    /** On Main: how many requests the graph has made, if the last flip's answer is in and it follows [epoch], KRX shown. Null while not. */
    fun settledNumber(key: GraphKey, epoch: String?): Long? {
        val owner = owner()
        val configuration = peek(owner, "capabilityConfiguration") ?: return null
        if (peek(owner, "activeKey") != key || !idle(owner) || !confirmed(owner, key) ||
            peek(configuration, "allowed") != true || peek(configuration, "recordEpoch") != epoch
        ) return null
        return peek(owner, "nextRequestId") as Long
    }

    private fun confirmed(owner: Any, key: GraphKey) =
        (peek(checkNotNull(peek(owner, "snapshot")), "entries") as Map<*, *>)[key]?.let { peek(it, "online200At") } != null

    private fun sent(): List<SendRecorder.Exchange> = synchronized(lock) { sent.keys.toList() }

    fun claims(exchange: SendRecorder.Exchange): List<W09Claim> = synchronized(lock) {
        val (mark, again) = sent[exchange] ?: return emptyList()
        val id = "registration" to "g${mark.requestId}"
        val replay = if (again > 0) arrayOf("replay" to again) else emptyArray()
        val made = flips.filter { !it.joined }.mapNotNull { flip ->
            val origin = if (flip.tab === mark.instance) W09Origin.FLIP_TAB else if (flip.catalog === mark.instance) W09Origin.FLIP_CATALOG else return@mapNotNull null
            if (flip.why != null) W09Claim(W09Origin.UNVERIFIED, w09Ref("why" to flip.why))
            else W09Claim(origin, w09Ref("call" to "f${flip.number}", id, *replay))
        }
        made.ifEmpty {
            if (nightly.any { it === mark.instance }) return listOf(W09Claim(W09Origin.OTHER, w09Ref("why" to "midnight", id, *replay)))
            val start = prepared
            if (start == null || mark.requestId <= start) listOf(W09Claim(W09Origin.INITIAL, w09Ref("first" to "GRAPH", "id" to "g${mark.requestId}", *replay)))
            else emptyList()
        }
    }

    fun event(flip: Flip) = w09Ref(
        "call" to "f${flip.number}", "generation" to flip.generation, "registration" to "g${number(flip.tab)}", "joined" to flip.joined,
        "catalog" to flip.catalog?.let { "g${number(it)}" }, "held" to (flip.before.held != null),
        "catalogAt" to flip.before.inRow(flip.before.catalogAt), "ttl" to flip.before.held?.let { GraphV2Domain.ttl(it).inWholeMilliseconds },
        "inFlight" to flip.before.catalog?.let { "g${number(it)}" }, "cold" to flip.cold, "recovery" to flip.before.recovery,
        "floor" to flip.before.inRow(flip.before.floor), "adopted" to flip.adopted
    )
}

/**
 * The observer's readings joined into the record's events. Built again from nothing each time; [faults] is final only once closed.
 * In a row that [breaks] the issuer's writes a refusal may fail to rotate, and what the seal does then is on the record too.
 */
internal class W09Story(
    val raws: List<W09Observer.Raw>, private val ladders: List<W09Observer.Ladder>,
    /** What the server had got by [readAt], read before [raws]: of what is older, [raws] has the sending too. */
    val wire: List<S64cI2Wire.Pending>, val readAt: Long,
    /** How many of a permit's own ladder's reads the server had got by then, by its own count. */
    private val reads: Map<Long?, Int>, private val graph: W09Graph?, private val breaks: Boolean = false
) {
    class Handover(val refusal: W09Observer.Reserve, val at: Long, val demand: W09Observer.Demand)
    class Asked(
        val raw: W09Observer.Raw, val query: W09Observer.Query, val claim: W09Origin, val handover: Handover?, val why: String? = null, val dropped: Long? = null
    )
    enum class Effect { APPLIED, HIDDEN, DISCARDED, FAILED }
    class Answered(
        val at: Long, val seq: Int, val outcome: EntitlementsOutcome, val effect: Effect, val settled: Boolean, val behind: W09Observer.Raw,
        /** The rotation a [Effect.DISCARDED] answer was too late for. */
        val outrun: W09Observer.Raw?,
        /** The contest's own step for this answer, under the same hold of the lock. */
        val answerStep: W09Observer.Raw?
    )
    /** One stretch of KRX kept shut because its rotation did not land. */
    class Seal(val opened: W09Observer.Raw) { var closed: W09Observer.Raw? = null }
    /** A permit, by the step that issued it. */
    class Issued(val step: W09Observer.Raw, val permit: Long)
    /** Leases besides KRX's that one request had replaced: its sending, the app letting its answer in, and until when the old and the new hold there. */
    class Renewal(val raw: W09Observer.Raw, val sent: W09Observer.Raw, val admitted: W09Observer.Raw, val before: Long, val until: Long, val krx: Boolean)
    /** A step of the contest that changed it. */
    class Moved(val raw: W09Observer.Raw, val from: KrxContestState, val to: KrxContestState) {
        val event get() = (raw.what as W09Observer.Step).event
    }

    val faults = mutableListOf<String>()
    /** Answers that settled a demand they should not have, or left one they should have settled. */
    val unsettled = mutableListOf<String>()
    val handovers = mutableListOf<Handover>()
    val queries = linkedMapOf<Long, Asked>()
    val answered = mutableMapOf<Long, Answered>()
    private val lost = raws.mapNotNull { (it.what as? W09Observer.Lost)?.order }
    private val turns = raws.filter { it.what is W09Observer.Rotated }
    val seals = mutableListOf<Seal>()
    val issued = mutableListOf<Issued>()
    /** Every step, in a row that breaks something. */
    val moves = mutableListOf<Moved>()
    val renewals = mutableListOf<Renewal>()
    private val made = mutableListOf<Pair<Int, W09Event>>()
    private val locked = raws.filter { it.view != null }
    private val fences = W09Numbers()
    private val keys = W09Numbers()
    private val grants = W09Numbers()
    private val requests = W09Numbers()
    // A renewal without KRX leaves by the same door; it is no KRX subscribe.
    private val sent = raws.mapNotNull { raw -> (raw.what as? W09Observer.Sent)?.takeIf { KRX in it.attempt.topics }?.let { raw to it } }

    /** The contest as [raw]'s step left it: what the next look under the lock found. Null while there was none yet. */
    fun after(raw: W09Observer.Raw): KrxContestState? = locked.firstOrNull { it.seq > raw.seq }?.view?.state
    private fun applied(raw: W09Observer.Raw): Boolean = after(raw).let { it != null && it !== raw.view!!.state }
    private fun request(id: String) = "r" + requests.of(id)

    init {
        refusals()
        answers()
        queries()
        permits()
        subscribes()
        ladders()
        rotations()
        leases()
        if (breaks) { sealed(); steps() }
        graph?.flips()?.forEach { made += Int.MAX_VALUE to W09Event(it.at, W09Kind.FLIP, graph.event(it)) }
    }

    val events: List<W09Event> = made.sortedWith(compareBy({ it.second.at }, { it.first })).map { it.second }
    fun count(kind: W09Kind, match: (JsonObject) -> Boolean = { true }) = events.count { it.kind == kind && match(it.ref) }

    private fun event(raw: W09Observer.Raw?, at: Long, kind: W09Kind, vararg fields: Pair<String, Any?>) {
        made += (raw?.seq ?: Int.MAX_VALUE) to W09Event(at, kind, w09Ref(*fields))
    }

    private fun refusals() {
        for (raw in raws) {
            val refusal = raw.what as? W09Observer.Reserve ?: continue
            val reservation = refusal.reservation
            val permit = reservation.marker?.permitSeq
            val mine = raws.filter { it.entry === reservation }
            val hidden = mine.filter { (it.what as? W09Observer.Step)?.event == W09Observer.StepEvent.HIDE && applied(it) && after(it)?.phase == KrxContestPhase.AWAITING }
            val rotated = mine.filter { (it.what as? W09Observer.Rotated)?.let { r -> r.changed || breaks && r.failure != null } == true }
            val armed = mine.filter { it.what is W09Observer.Arm }
            val valid = hidden.size == 1 && rotated.size == 1 && armed.size == 1 && armed[0].view?.demand != null
            if (valid) handovers += Handover(refusal, hidden[0].at, armed[0].view!!.demand!!)
            else if (hidden.isNotEmpty() || rotated.isNotEmpty() || armed.isNotEmpty())
                faults += "refusal ${reservation.order}: hide ${hidden.size}, rotation ${rotated.size}, arm ${armed.size}"
            else if (handovers.none { it.refusal.reservation.marker?.permitSeq == permit })
                faults += "refusal ${reservation.order} of p $permit had no effect and none before it had one"
            val source = if (refusal.cause == W09Observer.Cause.WS)
                sent.filter { (_, it) -> it.attempt.marker == reservation.marker && KRX in it.attempt.topics }.map { request(it.second.attempt.requestId) }
            else ladders.flatMap { it.seen.values }.filter { it.marker == reservation.marker }.map { "i" + it.id }
            if (source.size != 1) faults += "refusal ${reservation.order} answers ${source.size} sends"
            // Only a premium refusal can block an answer from settling its demand; without one every answer below is judged as unblocked.
            if (TopicRejectionReason.PREMIUM_REQUIRED in reservation.reasons) faults += "refusal ${reservation.order} is about premium"
            event(raw, raw.at, W09Kind.REFUSAL, "order" to reservation.order, "valid" to valid, "cause" to refusal.cause,
                "reason" to reservation.reasons.joinToString("+") { it.toString() }, "grant" to grants.of(reservation.grant), "permit" to permit,
                "send" to source.singleOrNull())
        }
    }

    private fun queries() {
        val asked = mutableListOf<W09Observer.Demand>()
        for (raw in raws) {
            val query = raw.what as? W09Observer.Query ?: continue
            val demand = raw.view!!.demand
            val root = demand?.let { owed -> handovers.singleOrNull { it.demand.original === owed.original } }
            val again = demand != null && asked.any { it.original === demand.original }
            val last = if (again) queries.values.last { it.raw.view!!.demand?.original === demand!!.original }.query.order else null
            demand?.let { asked += it }
            // What a refusal asks for is the schedule's own question, at the refusal's strength, on the binding it was raised on.
            val own = root != null && query.origin == QueryOrigin.SCHEDULED && query.intent == RefreshIntent.FORCE_ENTITLEMENTS &&
                root.demand.run { intent == query.intent && !only && binding == raw.view.binding }
            val found = when {
                query.origin == QueryOrigin.SCHEDULED && query.only -> Asked(raw, query, W09Origin.DEDICATED, null)
                demand == null && queries.isEmpty() && query.origin == QueryOrigin.CALLER && query.intent == RefreshIntent.FORCE_PREMIUM ->
                    Asked(raw, query, W09Origin.INITIAL, null)
                own && last != null && answered[last]?.effect == Effect.DISCARDED -> Asked(raw, query, W09Origin.B2_REQUERY, root, dropped = last)
                own -> Asked(raw, query, if (again) W09Origin.REARM else W09Origin.HANDOVER_FE, root)
                query.origin == QueryOrigin.FOREGROUND_RETURN && query.intent == RefreshIntent.IF_STALE && !query.only && demand == null ->
                    Asked(raw, query, W09Origin.FOREGROUND_RETURN, null)
                else -> Asked(raw, query, W09Origin.UNVERIFIED, null, "query ${query.order}, ${query.origin} ${query.intent}, of no known demand or not as it was asked for")
            }
            queries[query.order] = found
            val reservation = root?.refusal?.reservation?.order
            event(raw, raw.at, W09Kind.QUERY, "order" to query.order, "binding" to raw.view.binding, "raisedAt" to demand?.raisedAt, "intent" to query.intent,
                "origin" to query.origin, "reapprovalOnly" to query.only, "reservation" to if (found.claim == W09Origin.HANDOVER_FE) reservation else null,
                "attempt" to query.attempt, "floor" to query.floor, "class" to found.claim,
                "source" to if (found.claim == W09Origin.HANDOVER_FE) reservation else found.dropped)
        }
    }

    private fun answers() {
        for (raw in raws) {
            val answer = raw.what as? W09Observer.Answer ?: continue
            val end = raws.singleOrNull { it.seq > raw.seq && (it.what as? W09Observer.After)?.order == answer.order }
            if (end == null) { faults += "answer ${answer.order} has no single look behind it"; continue }
            val judged = raws.lastOrNull { it.seq < raw.seq && (it.what as? W09Observer.Judged)?.order == answer.order }?.what as? W09Observer.Judged
            if (judged == null) { faults += "answer ${answer.order} was never judged"; continue }
            // The look behind it is under the same hold of the lock: whatever was read under the lock in between is the answer's own.
            val own = raws.subList(raw.seq + 1, end.seq).filter {
                it.view != null || (it.what as? W09Observer.Loaded)?.let { load -> "apply" in load.callers } == true }
            // Everything the answer itself does runs on its own job, or on none while it may not be cancelled.
            own.firstOrNull { it.job !== raw.job && it.job !== NonCancellable }?.let { faults += "answer ${answer.order} shares its hold with ${it.what}" }
            val steps = own.mapNotNull { (it.what as? W09Observer.Step)?.event }
            val load = own.mapNotNull { it.what as? W09Observer.Loaded }.firstOrNull { "apply" in it.callers }
            val fence = load?.record?.fence()
            val start = raws.firstOrNull { (it.what as? W09Observer.Query)?.order == answer.order }
            val outrun = start?.let { outrun(it, raw, end, own, judged.fence, fence) }
            val effect = when {
                W09Observer.StepEvent.VISIBLE in steps -> Effect.APPLIED
                W09Observer.StepEvent.ANSWER in steps -> Effect.HIDDEN
                outrun != null -> Effect.DISCARDED
                else -> Effect.FAILED.also { if (answer.order !in lost) faults += "answer ${answer.order} was neither applied nor discarded" }
            }
            val owed = raw.view!!.demand
            val settled = owed != null && end.view!!.demand?.original !== owed.original
            // An answer the seal keeps from showing was still taken in, and settles what it was asked for.
            val taken = effect == Effect.APPLIED || breaks && effect == Effect.HIDDEN
            val due = owed != null && start != null && taken && judged.outcome is EntitlementsOutcome.StableActive &&
                start.view!!.binding == owed.binding && (start.what as W09Observer.Query).intent >= owed.intent && answer.order > owed.raisedAt
            if (settled != due) unsettled += "answer ${answer.order} settled=$settled, due=$due"
            val answerStep = own.singleOrNull { (it.what as? W09Observer.Step)?.event == W09Observer.StepEvent.ANSWER }
            answered[answer.order] = Answered(raw.at, raw.seq, judged.outcome, effect, settled, end, outrun, answerStep)
            event(raw, raw.at, W09Kind.ANSWER, "query" to answer.order, "result" to result(judged.outcome), "startFence" to fences.of(judged.fence),
                "judgeFence" to fences.of(fence), "effect" to effect, "settled" to settled)
        }
    }

    /**
     * The one rotation that landed between a query's [start] and its answer [raw], when it alone turned the answer down: the record moved from
     * the fence the query was [asked] under to the one the answer [found] by that rotation and by nothing else, every check the issuer makes
     * ahead of the fence was passed, and until the [end] of the hold the answer published and settled nothing. Null for anything less.
     */
    private fun outrun(start: W09Observer.Raw, raw: W09Observer.Raw, end: W09Observer.Raw, own: List<W09Observer.Raw>, asked: AccessFence, found: AccessFence?): W09Observer.Raw? {
        val turn = turns.filter { it.seq in start.seq until raw.seq && (it.what as W09Observer.Rotated).changed }.singleOrNull() ?: return null
        val rotated = turn.what as W09Observer.Rotated
        return turn.takeIf {
            asked.krxCapabilityEpoch == rotated.before && found == asked.copy(krxCapabilityEpoch = rotated.after) &&
                listOf(raw, end).all { it.view!!.generation == start.view!!.generation && it.view.binding == start.view.binding } &&
                raw.view!!.demand?.original === end.view!!.demand?.original &&
                own.none { (it.what as? W09Observer.Publish)?.byStore == false }
        }
    }

    private fun result(outcome: EntitlementsOutcome): String =
        if (outcome is EntitlementsOutcome.StableActive) "STABLE_" + outcome.krxVisible.toString().uppercase() else outcome.javaClass.simpleName

    private fun permits() {
        val opened = mutableSetOf<Any>()
        for (raw in raws) {
            if (raw.what !is W09Observer.Step) continue
            val permit = after(raw)?.permitSeq ?: continue
            if (permit == raw.view!!.state.permitSeq) continue
            val shown = raws.firstOrNull { it.seq > raw.seq && (it.what as? W09Observer.Publish)?.snapshot?.krxPermitSeq == permit }
            val until = raws.firstOrNull { it.seq > raw.seq && it.what is W09Observer.Step && applied(it) }
            if (shown == null || until != null && until.seq < shown.seq) { faults += "permit $permit was issued without its publication"; continue }
            val key = checkNotNull(shown.view!!.key)
            issued += Issued(raw, permit)
            event(shown, shown.at, W09Kind.PERMIT, "permit" to permit, "key" to keys.of(key), "counted" to !opened.add(key), "reads" to (reads[permit] ?: 0))
        }
    }

    private fun subscribes() {
        val connections = mutableSetOf<Long?>()
        for ((raw, sent) in sent) {
            val attempt = sent.attempt
            val server = wire.filter { it.request.requestId == attempt.requestId }
            val frame = attempt.source.name.takeIf { it in setOf("FIRST", "PERMIT", "RENEWAL") } ?: "OTHER"
            event(raw, raw.at, W09Kind.K_SUBSCRIBE, "request" to request(attempt.requestId), "frame" to frame, "generation" to attempt.connectionGeneration,
                "first" to connections.add(attempt.connectionGeneration), "permit" to attempt.stamp.permitSeq, "before" to sent.before.consumed,
                "after" to sent.after.consumed, "received" to (server.size == 1))
            val answered = server.singleOrNull()?.takeIf { it.answered != null } ?: continue
            val handled = if (answered.refused) raws.any { (it.what as? W09Observer.Reserve)?.let { r -> r.cause == W09Observer.Cause.WS && r.reservation.marker == attempt.marker } == true }
                else raws.any { (it.what as? W09Observer.Promoted)?.request == attempt.requestId }
            event(null, checkNotNull(answered.answered), W09Kind.K_ACK, "request" to request(attempt.requestId), "accepted" to !answered.refused, "handled" to handled)
        }
    }

    private fun ladders() = ladders.forEach { ladder ->
        val permits = ladder.seen.values.map { it.permit }.toSet() + listOfNotNull(ladder.permit)
        if (permits.size != 1) faults += "ladder ${ladder.id} spans permits $permits"
        event(null, ladder.at, W09Kind.LADDER, "ladder" to "i" + ladder.id, "permit" to ladder.permit, "endedAt" to (ladder.endedAt ?: ladder.at), "end" to (ladder.end ?: "RUNNING"))
    }

    private fun turn(raw: W09Observer.Raw?) = raw?.let { "t${turns.indexOf(it) + 1}" }

    private fun rotations() {
        for (raw in turns) {
            val rotated = raw.what as W09Observer.Rotated
            event(raw, raw.at, W09Kind.ROTATION, "rotation" to turn(raw), "ok" to (rotated.failure == null && (!rotated.krx || rotated.changed)),
                "type" to listOfNotNull("USER".takeIf { rotated.user }, "CAPABILITY".takeIf { rotated.krx }).joinToString("+").ifEmpty { "NONE" })
        }
    }

    /** The server names a lease after the request that asked for it. The answer was let in, applied and left these leases in one turn of one job. */
    private fun leases() {
        for (raw in raws) {
            val leased = raw.what as? W09Observer.Leased ?: continue
            val anew = leased.held.filter { (topic, grant) -> leased.before[topic].let { it != null && it.leaseId != grant.leaseId } }
            anew.entries.groupBy { (topic, grant) -> grant.leaseId.removeSuffix("-$topic") }.forEach { (id, grants) ->
                val asked = wire.singleOrNull { it.request.requestId == id }
                val admitted = raws.lastOrNull { it.seq < raw.seq && it.job === raw.job && it.what is W09Observer.Admitted }
                val left = raws.singleOrNull { (it.what as? W09Observer.Sent)?.attempt?.run { requestId == id && connectionGeneration == leased.generation } == true }
                val until = grants.map { it.value.expiresAtMillis }.distinct().singleOrNull()
                if (asked?.answered == null || until == null || !asked.request.topics.containsAll(grants.map { it.key }) ||
                    admitted == null || left == null || left.seq > admitted.seq) {
                    faults += "leases of request $id: ${grants.map { it.key }}"
                    return@forEach
                }
                val old = grants.map { leased.before.getValue(it.key) }
                val renewal = Renewal(raw, left, admitted, old.minOf { it.expiresAtMillis }, until, KRX in asked.request.topics).also { renewals += it }
                event(raw, raw.at, W09Kind.LEASE, "request" to request(id), "generation" to leased.generation, "topics" to grants.map { it.key }.sorted(),
                    "previous" to grants.map { (topic, _) -> request(leased.before.getValue(topic).leaseId.removeSuffix("-$topic")) }.distinct(),
                    "leases" to grants.sortedBy { it.key }.map { (topic, grant) -> "$topic ${leased.before.getValue(topic).leaseId} ${grant.leaseId}" },
                    "admittedAt" to admitted.at, "previousExpiresAt" to renewal.before, "expiresAt" to until,
                    "serverExpiresAt" to checkNotNull(asked.answered) + LEASE_MILLIS, "krx" to renewal.krx)
            }
        }
    }

    /** The publications' own account: KRX shut behind a rotation that did not land and opened again by one that did, and KRX shown or not. */
    private fun sealed() {
        var shown = false
        for (raw in raws) {
            val facts = (raw.what as? W09Observer.Publish)?.snapshot?.facts ?: continue
            if (TopicAccessBlock.EXPLICIT_SEAL in facts.userBlocks) faults += "the user's own access was sealed at ${raw.at}"
            val shut = TopicAccessBlock.EXPLICIT_SEAL in facts.capabilityBlocks
            if (shut && !facts.userAllowed) faults += "USER blocked while KRX was sealed at ${raw.at}"
            val open = seals.lastOrNull()?.takeIf { it.closed == null }
            if (shut != (open != null)) {
                val turn = turns.lastOrNull { it.seq < raw.seq && (it.what as W09Observer.Rotated).run { if (shut) failure != null else changed } }
                if (turn == null) faults += "KRX was ${if (shut) "sealed" else "unsealed"} at ${raw.at} with no rotation behind it"
                if (open == null) seals += Seal(raw) else open.closed = raw
                event(raw, raw.at, if (shut) W09Kind.SEAL_OPEN else W09Kind.SEAL_CLOSE, "seal" to "s${seals.size}", "rotation" to (turn(turn) ?: "none"))
            }
            if (facts.capabilityAllowed != shown) {
                shown = !shown
                event(raw, raw.at, W09Kind.EXPOSURE, "on" to shown)
            }
        }
    }

    private fun steps() {
        for (raw in raws) {
            val step = raw.what as? W09Observer.Step ?: continue
            if (!applied(raw)) continue
            val from = raw.view!!.state
            val to = checkNotNull(after(raw))
            moves += Moved(raw, from, to)
            // X2: the wait ran out while KRX was sealed, so the permit it kept comes with the next thing that shows KRX.
            val late = from.phase == KrxContestPhase.HOLD && from.holdExpired && to.permitSeq > from.permitSeq
            event(raw, raw.at, W09Kind.STEP, "t2" to to.lastStepAtMillis, "n" to to.streak, "holdUntil" to to.holdUntilMillis, "holdExpired" to to.holdExpired,
                "from" to from.phase, "to" to to.phase, "reason" to if (late) "X2" else step.event.name)
        }
    }

    /** Every reading of where [exchange] came from. [ws] is its place among the handshakes. */
    fun claims(exchange: SendRecorder.Exchange, link: S64cLinkedCalls.ExchangeLink?, ws: Int): List<W09Claim> {
        fun claim(origin: W09Origin, vararg fields: Pair<String, Any?>): W09Claim {
            val again = (link?.ordinal ?: 1) - 1
            return W09Claim(origin, w09Ref(*fields, *(if (again > 0) arrayOf("replay" to again) else emptyArray())))
        }
        val topic = exchange.param("topic")
        return when {
            exchange.path == "/ws" -> listOf(claim(W09Origin.GENERAL, "generation" to ws))
            exchange.path == "/api/entitlements" -> listOfNotNull(link?.callLink?.fetch?.query?.order?.let(queries::get)).map { asked ->
                val order = asked.query.order
                when (asked.claim) {
                    W09Origin.INITIAL -> claim(W09Origin.INITIAL, "first" to "FP", "id" to order)
                    W09Origin.HANDOVER_FE -> claim(W09Origin.HANDOVER_FE, "query" to order, "reservation" to asked.handover!!.refusal.reservation.order)
                    W09Origin.DEDICATED -> claim(W09Origin.DEDICATED, "query" to order, "attempt" to asked.query.attempt)
                    W09Origin.B2_REQUERY -> claim(W09Origin.B2_REQUERY, "query" to order, "discarded" to asked.dropped)
                    W09Origin.REARM -> claim(W09Origin.REARM, "query" to order, "demand" to asked.raw.view!!.demand!!.raisedAt,
                        "obligation" to asked.handover!!.refusal.reservation.order, "root" to W09Origin.HANDOVER_FE)
                    W09Origin.FOREGROUND_RETURN -> claim(W09Origin.FOREGROUND_RETURN, "query" to order)
                    else -> claim(W09Origin.UNVERIFIED, "why" to (asked.why ?: "query $order"))
                }
            }
            exchange.path == "/api/v2/topics/snapshot" && topic != KRX -> listOf(claim(W09Origin.GENERAL, "topic" to topic))
            exchange.path == "/api/v2/topics/snapshot" -> {
                val id = link?.callLink?.issue?.originalIssue?.let { peek(it, "requestId") as Long }
                ladders.filter { id in it.issues }.map { ladder ->
                    val origin = ladder.seen[id]?.origin
                    when {
                        // The first grant's own plan is preparation; every later automatic ladder answers a new permit.
                        ladder === ladders.first() && origin == "INITIAL_PLAN" -> claim(W09Origin.INITIAL, "first" to "G1I", "id" to "i$id")
                        origin == "EXPLICIT" -> claim(W09Origin.OTHER, "why" to "explicit KRX read")
                        else -> claim(W09Origin.K_LADDER, "permit" to ladder.permit, "ladder" to "i" + ladder.id, "issue" to "i$id", "attempt" to ladder.issues.indexOf(id!!) + 1)
                    }
                }
            }
            GRAPH_PATH in exchange.path -> graph?.claims(exchange).orEmpty()
            else -> emptyList()
        }
    }
}

private const val GRAPH_PATH = "/api/v2/graph/"
private const val LEASE_MILLIS = 660_000L
internal val WEEK = GraphKey("tether", GraphPeriod.ONE_WEEK)

/**
 * The tether tab as a server that shows KRX answers it, from the stored server dumps: the week with KRX's own series over its
 * hours, the day out of the dollar day's series that the tether day lists too.
 */
internal fun w09Tether(period: String?, dump: (String) -> String): String {
    fun read(name: String) = Json.parseToJsonElement(dump(name)).jsonObject
    fun id(series: JsonElement) = series.jsonObject.getValue("id").jsonPrimitive.content
    val day = read("usd-1d-krx-visible.json")
    return when (period) {
        GraphPeriod.ONE_WEEK.code -> {
            val week = read("tether-1w-krx-hidden.json")
            val series = week.getValue("series").jsonArray
            val hours = series.first { id(it) == "investing.usd" }.jsonObject.getValue("data").jsonArray
                .map { JsonObject(it.jsonObject + ("source" to JsonPrimitive("krx"))) }
            val krx = day.getValue("series").jsonArray.first { id(it) == "krx.usd-krw-futures" }.jsonObject
            JsonObject(week + ("series" to JsonArray(series + JsonObject(krx + ("data" to JsonArray(hours)) + ("carry_in" to JsonNull)))))
        }
        GraphPeriod.ONE_DAY.code -> {
            val tabs = read("catalog-krx-visible.json").getValue("tabs").jsonArray
            val own = tabs.first { id(it) == "tether" }.jsonObject.getValue("periods").jsonObject.getValue("1d").jsonObject
                .getValue("all_series").jsonArray.map { it.jsonPrimitive.content }.toSet()
            JsonObject(day + ("tab" to JsonPrimitive("tether")) + ("series" to JsonArray(day.getValue("series").jsonArray.filter { id(it) in own })) +
                ("in_progress" to JsonObject(day.getValue("in_progress").jsonObject.filterKeys { it in own })))
        }
        else -> error("no tether graph for $period")
    }.toString()
}

/** What the row's server does to KRX's REST read, whether a graph is on screen and what its catalog answers, and whether the issuer's writes break. */
internal enum class W09Input(val rest: Int, val graph: Graph, val breaks: Boolean = false) {
    N1(404, Graph.NONE), N2(404, Graph.FRESH), N3(404, Graph.FAILING), N4(503, Graph.NONE), N5(503, Graph.FRESH), N6(503, Graph.FAILING),
    F(503, Graph.FAILING, true), B2(503, Graph.FAILING, true), L1(503, Graph.FAILING, true), L2(503, Graph.FAILING, true);

    enum class Graph { NONE, FRESH, FAILING }
}

/** One normal row: the first permit refused both ways, then 90 s of refusals, then a release that has to settle. A row with faults builds on it. */
internal open class W09Normal(protected val host: W09Host, protected val input: W09Input, private val pressure: Long = PRESSURE_MILLIS) {
    private class Arrival(val issue: Long?, val at: Long) {
        val gate = CountDownLatch(1)
        @Volatile var refusedAt: Long? = null
    }

    protected val row = "contract(W09-${input.name}):"
    val observer = W09Observer(host.label, host::now)
    private val arrivals = java.util.concurrent.CopyOnWriteArrayList<Arrival>()
    @Volatile private var refusing = true
    private var firstPermit: Long? = null
    /** The row's own deadline, for a row that has one. */
    protected open val rowEnd get() = Long.MAX_VALUE
    /** When the row began to prepare. */
    protected var begun = 0L
        private set
    @Volatile protected var pressedAt: Long? = null
        private set
    @Volatile protected var releasedAt: Long? = null
        private set
    private var finalRead: FinalRead? = null
    private var record: W09Record? = null
    private var checked: Any? = null
    /** When each KRX subscribe had been held to what it owes. */
    private val judgedSends = mutableMapOf<String, Long>()
    /** N4 alone: the later permit whose ladder is let run out, as the first one's is. */
    private var spentPermit: Long? = null
    private val companion = row + if (input == W09Input.N3) "failed-catalog-requested-again" else "eligible-flip-companion-catalog"

    val active = input.graph != W09Input.Graph.NONE
    private val catalogs = input.graph == W09Input.Graph.FRESH

    fun hooks(base: S64cRigHooks): S64cRigHooks = observer.hooks(base, host, active, input.breaks)

    fun catalog(fresh: () -> MockResponse): MockResponse = if (catalogs) fresh() else MockResponse().setResponseCode(503)

    /** KRX's REST read at the server. A refusal is held until this row says so; what it answers is decided when it is let go. */
    fun rest(request: RecordedRequest, accepted: () -> MockResponse): MockResponse {
        val arrival = Arrival(request.getHeader(ISSUE_HEADER)?.toLong(), host.now()).also { arrivals += it }
        if (input.rest == 404 && releasedAt == null && !arrival.gate.await(9, TimeUnit.SECONDS)) {
            host.watchdog()
            return MockResponse().setResponseCode(500).setBody("W09 server gate watchdog")
        }
        synchronized(arrivals) { if (releasedAt == null) arrival.refusedAt = host.now() }
        if (arrival.refusedAt == null) return accepted()
        return if (input.rest == 404) MockResponse().setResponseCode(404).setBody("""{"error":"unknown_topic","supported_topics":[]}""")
        else MockResponse().setResponseCode(503).setBody("""{"error":"temporarily_unavailable"}""")
    }

    /** When a read of [permit]'s own ladder first reached the server and was turned down there. */
    protected fun reached(permit: Long): Long? = arrived(permit).mapNotNull { it.refusedAt }.minOrNull()
    private fun arrived(permit: Long) = arrivals.filter { it.issue?.let(observer::ladderOf)?.permit == permit }
    protected fun pending(attempt: S64cI2Attempt) = host.wire.all().singleOrNull { it.request.requestId == attempt.requestId }
    /** When the client itself started waiting for an answer to [attempt]; it gives up 20 s later. */
    private fun registered(attempt: S64cI2Attempt) = checkNotNull(observer.raws().firstNotNullOf { raw ->
        (raw.what as? W09Observer.Sent)?.takeIf { it.attempt.requestId == attempt.requestId } }.registered)
    private fun reserved() = synchronized(host.measures.reservations) { host.measures.reservations.toList() }
    private fun refusedByWs(marker: KrxSendMarker) = observer.raws().firstOrNull {
        (it.what as? W09Observer.Reserve)?.let { r -> r.cause == W09Observer.Cause.WS && r.reservation.marker == marker } == true
    }?.what as W09Observer.Reserve?

    suspend fun run() {
        begun = host.now()
        host.duty { duty() }
        host.start()
        firstRefusals()
        press(checkNotNull(pressedAt))
        release()
        settle()
    }

    protected open suspend fun waitAt(first: String, deadline: Long, predicate: suspend () -> Boolean) = host.waitAt(first, deadline, predicate)
    /** Waits for what [done] gives the time of. */
    protected open suspend fun waitFor(first: String, deadline: Long, done: suspend () -> Long?) = waitAt(first, deadline) { done() != null }

    /** Lets the refusals go on for as long as the row needs them; the first of them came at [from]. */
    protected open suspend fun press(from: Long) = pressUntil(from + pressure)

    protected suspend fun pressUntil(until: Long) {
        while (host.now() < until) { host.pump(); delay(5) }
    }

    /** Whether the KRX subscribe [request] has been held to what it owes. The server answers none before that. */
    fun subscribeChecked(request: String): Boolean = request in judgedSends

    /** The server's one refusal of a permit on the socket. */
    protected open fun refuse(wire: S64cI2Wire.Pending) { host.wire.answer(wire, true) }

    /** A row's own reading of what has just come in, ahead of everything else at the head of a pump. */
    protected open suspend fun watch() {}

    private suspend fun firstRefusals() {
        val a = host.first()
        firstPermit = a.marker.permitSeq
        val deadline = host.onRuntime { registered(a) + 17_000 }
        waitFor("first-subscribe-duty", deadline) {
            judgedSends[a.requestId].also { host.pre("first-subscribe-duty-before-ack", (it ?: host.now()) < deadline) }
        }
        val wire = checkNotNull(pending(a))
        observer.graph?.let { graph ->
            waitAt("tether-week-on-screen", wire.at + 8_000) { host.onMain { graph.ready(WEEK, catalogs).also { if (it) graph.prepared() } } }
        }
        val asked = observer.raws().count { it.what is W09Observer.Query }
        val valid = if (input.rest == 404) refusedTwice(a, wire) else refusedInOutage(a, wire)
        waitFor("first-handover-query", host.now() + 2_000) {
            val queries = observer.raws().filter { it.what is W09Observer.Query }
            queries.lastOrNull()?.takeIf { queries.size == asked + 1 }?.at
        }
        val story = story()
        assertEquals(row + "first-permit-refusals-one-handover", listOf(valid.order), story.handovers.map { it.refusal.reservation.order })
        pressedAt = story.handovers.single().refusal.let { refusal -> observer.raws().first { it.what === refusal }.at }
    }

    /** KRX's REST read keeps failing with no refusal in it: the same ladder has asked again before the subscribe is refused. */
    private suspend fun refusedInOutage(a: S64cI2Attempt, wire: S64cI2Wire.Pending): TopicRejectionReservation {
        waitAt("first-permit-rest-retried", wire.at + 12_000) { arrived(a.marker.permitSeq).count { it.refusedAt != null } >= 2 }
        val ladder = checkNotNull(arrived(a.marker.permitSeq).first().issue?.let(observer::ladderOf))
        host.pre("first-permit-rest-retried-by-its-own-ladder", arrived(a.marker.permitSeq).map { it.issue }.let { it == it.distinct() && it.all { i -> i in ladder.seen.keys } })
        waitAt("general-rest-delivered", wire.at + 12_000) { host.generalDelivered() }
        if (input == W09Input.N4) {
            while (!spent(a)) {
                delay(5)
                host.pump()
            }
        }
        val before = reserved().size
        host.pre("no-effect-before-the-first-refusals", before == 0 && host.coordinator.krxContestView?.rejectedPermit == 0L)
        refuse(wire)
        waitAt("ws-refusal-processed", wire.at + 18_000) {
            reserved().size == before + 1 && refusedByWs(a.marker)?.reservation in host.measures.processed
        }
        return reserved().last().reservation
    }

    /**
     * Whether [attempt]'s ladder ended on its third failure with nothing else to end it, and three seconds more brought no fourth
     * request. Its refusal waits for this, for 17 of the 20 s the client gives the server to answer; a ladder that is not over by then
     * is watched for its fourth request to the end of them. The three is this row's own.
     */
    private suspend fun spent(attempt: S64cI2Attempt): Boolean {
        val registeredAt = registered(attempt)
        val cutoff = registeredAt + 17_000
        val ackBy = registeredAt + 20_000
        fun waiting(at: Long = host.now()): Boolean {
            host.pre("ladder-observation-before-ack", at < ackBy)
            return false
        }
        val ladder = observer.ladders().singleOrNull { it.permit == attempt.marker.permitSeq } ?: return waiting()
        val three = ladder.issues.take(3)
        val returns = three.mapNotNull { issue -> ladder.returns.singleOrNull { it.issue == issue } }
        val ready = three.size == 3 && returns.size == 3 && three.all { failed(ladder, it) }
        val last = returns.lastOrNull()
        val ended = ready && last != null &&
            host.now() >= maxOf(last.at + 3_000, last.floor) &&
            host.onRuntime { observer.over(ladder) }
        val observedAt = host.now()

        val exchanges = host.measures.calls.all().count { link ->
            link.exchange.start < ackBy && link.callLink.issue?.originalIssue?.let { issue ->
                (peek(issue, "requestId") as Long) in ladder.issues
            } == true
        }
        assertTrue(row + "ladder-attempts", exchanges <= 3)

        if (!ready) return waiting(observedAt)
        host.pre("ladder-was-free-to-ask-again: ${returns.map { it.why }}", returns.all { it.open })
        return if (ended && ladder.issues.size == 3 && observedAt < cutoff) true else waiting(observedAt)
    }

    /** [issue] reached the server once, was answered 503 there, in one exchange of its own, and that answer is back in the ladder's job. */
    private fun failed(ladder: W09Observer.Ladder, issue: Long): Boolean {
        return arrivals.filter { it.issue == issue }.map { it.refusedAt != null } == listOf(true) && exchanges(issue).map { it.exchange.status } == listOf(503) &&
            host.returned(issue, checkNotNull(ladder.job)) == TopicSnapshotOutcome.TemporarilyUnavailable
    }

    /** The exchanges [issue] itself was asked in. */
    private fun exchanges(issue: Long) = host.measures.calls.all().filter { link -> link.callLink.issue?.originalIssue?.let { peek(it, "requestId") } == issue }

    /** The first permit's REST refusal reaches the issuer first and waits at its door; the subscribe's own refusal comes second. */
    private suspend fun refusedTwice(a: S64cI2Attempt, wire: S64cI2Wire.Pending): TopicRejectionReservation {
        waitAt("first-permit-rest-in-flight", wire.at + 6_000) { arrived(a.marker.permitSeq).isNotEmpty() }
        val arrival = arrived(a.marker.permitSeq).single()
        waitAt("general-rest-delivered", arrival.at + 7_000) { host.generalDelivered() }
        val before = reserved().size
        host.pre("no-effect-before-the-first-refusals", before == 0 && host.coordinator.krxContestView?.rejectedPermit == 0L)
        host.measures.armEntryMarker = a.marker
        arrival.gate.countDown()
        waitAt("rest-refusal-at-the-entry-barrier", host.now() + 1_000) { host.measures.entryBarrier?.hit == true }
        host.wire.answer(wire, true)
        waitAt("ws-refusal-reserved", host.now() + 1_000) { reserved().size == before + 2 && refusedByWs(a.marker) != null }
        checkNotNull(host.measures.entryBarrier).release.complete(Unit)
        waitAt("both-refusals-processed", wire.at + 18_000) { reserved().drop(before).all { it.reservation in host.measures.processed } }
        host.measures.entryBarrier = null
        val (rest, ws) = reserved().drop(before).map { it.reservation }
        val ledger = host.coordinator.rejectionView(rest.grant)
        assertTrue(row + "first-permit-two-refusals-one-handover", rest.marker == a.marker && ws.marker == a.marker && rest.grant == ws.grant &&
            rest.order < ws.order && ledger.latestCurrent == rest.order && ledger.latestReported == ws.order && ledger.pendingOrders.isEmpty())
        return rest
    }

    /** At the head of every pump: the permit ladders, the later permits' refusals and the windows so far. */
    private suspend fun duty() {
        watch()
        observer.faults().firstOrNull()?.let { host.pre("observation-fault: $it", false) }
        for (raw in observer.raws()) {
            val sent = raw.what as? W09Observer.Sent ?: continue
            if (subscribeChecked(sent.attempt.requestId) || KRX !in sent.attempt.topics) continue
            // A subscribe is judged once the server has it: what left the socket and what arrived are then one.
            val server = pending(sent.attempt) ?: continue
            host.pre("a-subscribe-arrives-as-it-was-sent", server.request.topics.toSet() == sent.attempt.topics &&
                listOf(sent.before, sent.after).all { it.generation == sent.attempt.connectionGeneration })
            permitLadder(raw, sent)
            judgedSends[sent.attempt.requestId] = host.now()
        }
        val first = firstPermit ?: return
        for (a in host.attempts()) {
            if (KRX !in a.topics || a.marker.permitSeq <= first || releasedAt != null || !subscribeChecked(a.requestId)) continue
            val wire = pending(a) ?: continue
            val rests = arrived(a.marker.permitSeq)
            if (wire.answered == null && refusing) {
                if (input == W09Input.N4 && spentPermit == null) spentPermit = a.marker.permitSeq
                if (a.marker.permitSeq == spentPermit && !spent(a)) continue
                host.pre("permit-ladder-request-before-the-ack-deadline", host.now() < registered(a) + 19_000)
                if (rests.any { input.rest == 404 || it.refusedAt != null }) refuse(wire)
            } else if (wire.refused && refusedByWs(a.marker) != null) rests.forEach { it.gate.countDown() }
        }
        observer.graph?.flips()?.forEach { if (it.connected && it.owesCatalog(catalogs)) assertTrue(companion, it.catalog != null) }
        val now = listOf(observer.raws().size, host.recorder.all().size)
        if (now != checked) {
            checked = now
            windows(story())
        }
    }

    /** A subscribe that spent a permit no ladder and no receipt has covered owes that permit's own ladder, on return from `sent`. */
    private fun permitLadder(raw: W09Observer.Raw, sent: W09Observer.Sent) {
        val (consume, ladder) = duties(raw)
        if (sent.attempt.source == KrxAttemptSource.PERMIT) assertEquals(row + consume, sent.attempt.stamp.permitSeq, sent.attempt.consumePermit)
        val permit = sent.attempt.consumePermit ?: return
        val before = sent.before
        // The first connection's own first subscribe follows a permit the initial REST plan may have spent already.
        if (sent.attempt.source != KrxAttemptSource.FIRST) assertTrue(row + consume, before.consumed < permit && sent.after.consumed == permit)
        val covered = permit in before.started || before.receiptEpoch == before.epoch && before.receiptPermit == permit
        consumed(raw, before, covered)
        if (covered) return
        val owed = sent.after.owed
        assertTrue(row + ladder, owed != null && owed.permit == permit && owed.epoch == sent.after.epoch && owed.use == sent.attempt.krxUse &&
            owed.origin == if (before.satisfied) "PERMIT" else "INITIAL_PLAN")
    }

    /** What a subscribe's two duties are called when it fails them: spending its permit, and owing that permit's ladder. */
    protected open fun duties(raw: W09Observer.Raw): Pair<String, String> = "permit-consumed" to "permit-ladder"

    /** The subscribe [raw] spent its permit; [covered] says that a ladder or a receipt had answered for the permit before that. */
    protected open fun consumed(raw: W09Observer.Raw, before: W09Observer.Slot, covered: Boolean) {}

    protected fun story(): W09Story {
        val readAt = host.now()
        val wire = host.wire.all()
        val reads = arrivals.mapNotNull { it.issue }.distinct().groupingBy { observer.ladderOf(it)?.permit }.eachCount()
        return W09Story(observer.raws(), observer.ladders(), wire, readAt, reads, observer.graph, input.breaks)
    }

    private fun sends(story: W09Story): List<W09Send> {
        val links = host.measures.calls.all()
        val all = host.recorder.all()
        return all.mapIndexed { i, sent ->
            val claim = W09Evidence.only(claims(story, sent, all, links))
            W09Send(i, sent.zone, sent.key, sent.start, sent.end, sent.bodyEnd, sent.status, claim.origin, claim.ref, 0, false)
        }
    }

    private fun claims(story: W09Story, sent: SendRecorder.Exchange, all: List<SendRecorder.Exchange>, links: List<S64cLinkedCalls.ExchangeLink>) =
        story.claims(sent, links.singleOrNull { it.exchange === sent }, all.filter { it.path == "/ws" }.indexOfFirst { it === sent } + 1)

    private fun windows(story: W09Story) =
        check(W09Windows.metrics(sends(story), story.events + segments(host.now()).map { W09Event(it.second, W09Kind.SEGMENT, segment(it)) }))

    /** The stretches a row marks on its record, as they stand at [now]: name, start, end. */
    protected open fun segments(now: Long): List<Triple<String, Long, Long>> =
        pressedAt?.let { listOf(Triple("pressure", it, releasedAt ?: now)) }.orEmpty()

    private fun segment(it: Triple<String, Long, Long>) = w09Ref("name" to it.first, "start" to it.second, "end" to it.third)

    protected open val limits: Map<String, Int> get() = LIMITS

    private fun check(most: Map<String, Int>) = limits.forEach { (metric, limit) ->
        // A quiet stretch shorter than a window has no count of its own yet.
        most[metric]?.let { assertTrue("${row}window/${metric.replace("_no_retry", "-no-retry")}: $it > $limit", it <= limit) }
    }

    /** No refusal starts from here; those the server already gave are finished first, then the server accepts everything. */
    private suspend fun release() {
        refusing = false
        waitAt("refusals-in-progress-finished", host.now() + 20_000) {
            host.attempts().filter { pending(it)?.refused == true }.all { a -> refusedByWs(a.marker)?.reservation in host.measures.processed }
        }
        synchronized(arrivals) { releasedAt = host.now() }
        host.stopPressure()
        arrivals.forEach { it.gate.countDown() }
    }

    /**
     * Waits for the last permit to open, be sent, accepted and fed, and for the graph to follow it, then for every job to end with all of
     * that still standing on the same publication, and for one reading of it all during which nothing changed. The deadline moves only with
     * the permit's state.
     */
    private suspend fun settle() {
        var seen: Any? = null
        var deadline = 0L
        while (true) {
            host.pump()
            val (published, contest) = observer.settlementPublication()
            val state = contest.state
            val sent = host.attempts().lastOrNull { KRX in it.topics && it.marker.permitSeq == state.permitSeq }
            val answered = sent?.let(::pending)?.answered
            val candidate = host.onRuntime { receipt(state.permitSeq, sent) }
            val current = {
                candidate != null && receipt(state.permitSeq, sent) === candidate &&
                    host.coordinator.accessSnapshot === published &&
                    host.coordinator.krxContestView === contest
            }
            val epoch = published.facts.recordFence?.krxCapabilityEpoch
            val followed = graphNumber(epoch) != null
            val now = listOf(contest.key, state.phase, state.permitSeq, state.holdSeq, sent?.requestId, answered != null, candidate != null)
            if (now != seen) {
                seen = now
                deadline = 30_000 + if (state.phase == KrxContestPhase.HOLD) maxOf(host.now(), checkNotNull(state.holdUntilMillis)) else host.now()
            }
            val end = minOf(deadline, rowEnd)
            if (state.phase == KrxContestPhase.OPEN && candidate != null && followed && calm() &&
                sent?.source == KrxAttemptSource.PERMIT &&
                pending(sent)?.let { it.answered != null && !it.refused } == true &&
                host.onRuntime(current) && host.finishJobs(end, current) &&
                host.onRuntime(current) && host.now() <= end) {
                val reading = readFinal(epoch, current)
                if (reading != null && reading.at <= end) {
                    finalRead = reading
                    return
                }
            }
            host.pre("release-settles: stuck at $now, graph $followed", host.now() <= end)
            delay(20)
        }
    }

    /** Whether nothing a row broke is still broken. */
    protected open suspend fun calm(): Boolean = true

    /** What the record and the verdict are both made of, as it stood at [at]. */
    class FinalRead(
        val at: Long, val story: W09Story, val all: List<SendRecorder.Exchange>, val received: List<String>, val links: List<S64cLinkedCalls.ExchangeLink>,
        val timeline: String
    )

    /** How many requests the graph has made once it follows [epoch], null while it does not. */
    private suspend fun graphNumber(epoch: String?): Long? {
        val graph = observer.graph ?: return 0L
        return host.onMain { graph.settledNumber(WEEK, epoch) }
    }

    /** One look, without waiting, at everything that can be out: null if anything is. Two equal ones have nothing begun, ended or taken in between them. */
    private suspend fun still(epoch: String?, current: () -> Boolean): List<Any>? {
        val jobs = host.jobsOver(current) ?: return null
        val graph = graphNumber(epoch) ?: return null
        val wire = host.wire.all().map { Triple(it, it.answered, it.refused) }
        val sends = host.recorder.all()
        if (!calm() || wire.any { it.second == null } || sends.any { it.end == null || it.bodyEnd == null }) return null
        return listOf(jobs, graph, wire, sends, host.received())
    }

    /** Reads everything the row is judged by, or nothing unless all of it stood still from before the reading to after it. */
    private suspend fun readFinal(epoch: String?, current: () -> Boolean): FinalRead? {
        observer.graph?.let { graph -> host.onMain { graph.look(kotlinx.datetime.Clock.System.now()) } }
        val raws = observer.raws().size
        val before = still(epoch, current) ?: return null
        observer.close()
        val reading = FinalRead(host.now(), story(), host.recorder.all(), host.received(), host.measures.calls.all(), host.recorder.timeline())
        return reading.takeIf {
            still(epoch, current) == before && observer.raws().size == raws + 1 && it.story.events.none { event -> event.at > it.at }
        }
    }

    /** On the session's dispatcher: what the connection [sent] went out on holds of it once [permit]'s subscribe is accepted and a KRX frame taken under it. */
    private fun receipt(permit: Long, sent: S64cI2Attempt?): Any? {
        val session = observer.session()
        val connection = peek(session, "connection") ?: return null
        val active = peek(connection, "krxActive") ?: return null
        return active.takeIf {
            sent != null && peek(connection, "generation") == sent.connectionGeneration && peek(active, "requestId") == sent.requestId &&
                peek(session, "krxWsReceipt") === active && peek(active, "stamp") == peek(session, "krxSession") &&
                (peek(active, "stamp") as KrxSessionStamp).permitSeq == permit && peek(active, "grantEpoch") == peek(session, "grantEpoch")
        }
    }

    /** After the shared settlement: has its last reading judged, prints the record of it and holds the row to its own terms. */
    suspend fun finish(judge: (FinalRead) -> ColdStartBudget.Verdict): ColdStartBudget.Verdict {
        val reading = checkNotNull(finalRead)
        val settled = reading.at
        val story = reading.story
        val evidence = W09Evidence(host.label, input.name)
        story.events.forEach { evidence.event(it.kind, it.at, it.ref) }
        segments(settled).forEach { evidence.event(W09Kind.SEGMENT, it.second, segment(it)) }
        faults(evidence)
        evidence.event(W09Kind.SETTLED, settled)
        evidence.fact("ladder-origins", observer.ladders().map { l -> "i${l.id}:p${l.permit}:" + l.issues.joinToString("/") { l.seen[it]?.run { "$origin@$epoch" } ?: "unsent" } })
        evidence.fact("krx-rest-refusals", arrivals.count { it.refusedAt != null })
        // Counted before the record is put together: a permit and a frame are no exchange, so the server's receipts say nothing of a lost line.
        evidence.fact("permits-issued-count", story.issued.size)
        evidence.fact("krx-subscribes-count", story.raws.count { raw -> (raw.what as? W09Observer.Sent)?.let { KRX in it.attempt.topics } == true })
        evidence.fact("ladder-returns", observer.ladders().flatMap { l -> l.returns.map { "i${l.id}/i${it.issue}: ${it.why}" } })
        val verdict = judge(reading)
        val record = evidence.close(reading.all, reading.received, verdict) { claims(story, it, reading.all, reading.links) }
        record.print()
        this.record = record
        assertEquals("precondition(${host.label}):observation-faults", emptyList<String>(), observer.faults() + story.faults + host.graphProblems())
        record.assertOriginsVerified()
        assertEquals(row + "answers-settle-their-demand", emptyList<String>(), story.unsettled)
        limits.keys.forEach { host.pre("$it-was-counted", it in record.windows) }
        check(record.windows)
        loop(story)
        terms(story, record)
        return verdict
    }

    /** Hands the finished record to the row that compares them. Nothing may follow it. */
    fun publish() {
        if (input.breaks) W09Ledger.SHARED.publish(checkNotNull(record))
    }

    /** What the row broke, on its record. */
    protected open fun faults(evidence: W09Evidence) {}

    protected fun holds(name: String, yes: Boolean) = assertTrue(row + name, yes)
    protected fun flag(event: JsonObject, name: String) = event.getValue(name).toString()

    /** What every row's loop has to have been through. */
    private fun loop(story: W09Story) {
        holds("handovers", story.handovers.map { it.refusal.reservation.marker?.permitSeq }.toSet().size >= 3)
        holds("new-permits", story.count(W09Kind.PERMIT) { flag(it, "counted") == "true" } >= 2)
        holds("permits-spent", story.count(W09Kind.K_SUBSCRIBE) { flag(it, "frame") == "\"PERMIT\"" && W09Windows.consumes(it) } >= 2)
        holds("no-lost-answer", story.count(W09Kind.K_ACK) { flag(it, "handled") != "true" } == 0 &&
            story.count(W09Kind.K_ACK) == story.count(W09Kind.K_SUBSCRIBE) && story.count(W09Kind.K_SUBSCRIBE) { flag(it, "received") != "true" } == 0)
        holds("one-first-frame", story.count(W09Kind.K_SUBSCRIBE) { flag(it, "frame") == "\"FIRST\"" } == 1)
        // Every wait came from a refusal already on the books, so no late reopening and no withheld permit was in play.
        holds("no-reopening", observer.raws().mapNotNull { it.view }.none {
            it.reopen != null || it.withheld != null || it.state.phase == KrxContestPhase.AWAITING && it.rejected != it.state.permitSeq
        })
        holds("no-refusal-after-release", host.wire.all().none { it.refused && checkNotNull(it.answered) > checkNotNull(releasedAt) } &&
            arrivals.none { (it.refusedAt ?: 0) > checkNotNull(releasedAt) })
        holds("ladder-cap", observer.ladders().all { l -> l.permit == null || arrived(l.permit).size <= 3 })
        // One approval, one contest: its key stands from then on, and only its own first permit is left out of the count.
        val contests = observer.raws().mapNotNull { it.view }.dropWhile { it.key == null }.map { it.binding to it.key }.distinct()
        holds("one-contest: ${contests.size}", contests.size == 1 && story.count(W09Kind.PERMIT) { flag(it, "counted") != "true" } == 1)
        observer.ladders().forEach { ladder ->
            holds("issue-of-its-own-call", ladder.seen.values.all { it.own })
            retries(ladder)
        }
    }

    /** Each retry of [ladder] asks again for the same thing, behind the server's own failure and once the wait that brought is over. */
    private fun retries(ladder: W09Observer.Ladder) = ladder.issues.zipWithNext().forEachIndexed { n, (first, again) ->
        val back = ladder.returns.singleOrNull { it.issue == first }
        holds("retry-behind-a-failure", back != null && failed(ladder, first))
        val (before, after) = ladder.seen[first] to ladder.seen[again]
        // One that never reached a request has nothing to compare, and nothing at the server either.
        val asked = exchanges(again).size
        holds("retry-in-its-own-exchange", again > first && asked <= (if (after == null) 0 else 1) && arrivals.count { it.issue == again } <= asked)
        holds("retry-of-the-same-read", before != null && (after == null || before.owner == after.owner && before.epoch == after.epoch && before.use == after.use &&
            before.marker.permitSeq == after.marker.permitSeq))
        val booked = observer.raws().single { (it.what as? W09Observer.Booked)?.issue == again }
        val due = maxOf(back!!.at + RETRY_WAITS[n], back.floor)
        val waits = ladder.waits.filter { it.behind == first }
        holds("retry-waited: ${booked.at - back.at} of ${due - back.at}", booked.at >= maxOf(due, (booked.what as W09Observer.Booked).floor) &&
            waits.all { wait -> wait.over?.let { it <= booked.at } == true } && (waits.isNotEmpty() || checkNotNull(back.again) >= due))
    }

    protected open fun terms(story: W09Story, record: W09Record) {
        val fe = story.queries.values.filter { it.claim == W09Origin.HANDOVER_FE }.map { it.query.order }.toSet()
        holds("handover-answers-applied", story.count(W09Kind.ANSWER) {
            flag(it, "query").toLong() in fe && flag(it, "effect") == "\"APPLIED\"" && flag(it, "result") == "\"STABLE_TRUE\""
        } >= 2)
        holds("rotated", story.count(W09Kind.ROTATION) { flag(it, "ok") == "true" } >= 1 && story.count(W09Kind.ROTATION) { flag(it, "ok") != "true" } == 0)
        holds("no-seal", story.raws.mapNotNull { (it.what as? W09Observer.Publish)?.snapshot?.facts }.none {
            TopicAccessBlock.EXPLICIT_SEAL in it.userBlocks + it.capabilityBlocks
        })
        holds("no-dedicated-query-or-retry", story.queries.values.none { it.claim in setOf(W09Origin.DEDICATED, W09Origin.REARM, W09Origin.B2_REQUERY) })
        if (input == W09Input.N4) listOf(firstPermit, spentPermit).forEach { p ->
            val ladder = observer.ladders().single { it.permit == p }
            val issues = ladder.issues.map { "\"i$it\"" }
            holds("spent-ladder-sent-three", ladder.end == "COMPLETED" && issues.size == 3 && record.sends.count { send ->
                send.origin in setOf(W09Origin.INITIAL, W09Origin.K_LADDER) && (send.ref["issue"] ?: send.ref["id"])?.toString() in issues
            } == 3)
        }
        val graph = observer.graph ?: return holds("no-graph-send", record.sends.none { GRAPH_PATH in it.key })
        val flips = graph.flips()
        holds("flip-tab-sent", record.sends.any { it.origin == W09Origin.FLIP_TAB })
        if (catalogs) {
            holds("catalog-fresh", flips.all { it.before.fresh })
            holds("no-catalog-while-fresh", flips.none { it.catalog != null })
            return
        }
        val owing = flips.filter { it.owesCatalog(false) }
        host.pre("an-eligible-flip", owing.isNotEmpty())
        owing.forEach {
            assertTrue(companion, sent(record, W09Origin.FLIP_CATALOG, it.catalog).isNotEmpty())
            holds("eligible-flip-tab", sent(record, W09Origin.FLIP_TAB, it.tab).isNotEmpty())
        }
        holds("failed-catalog-not-taken-in", !graph.firstMarkedFresh && flips.all { it.catalog == null || it.adopted == false })
    }

    /** The sends of one of a flip's own registrations. */
    protected fun sent(record: W09Record, origin: W09Origin, registration: Any?) =
        record.sends.filter { it.origin == origin && registration != null && flag(it.ref, "registration") == "\"g${peek(registration, "requestId")}\"" }

    /** Lets every thread this row holds go, whatever happened. */
    fun letGo() {
        arrivals.forEach { it.gate.countDown() }
        if (input.breaks) host.letRotations()
    }

    companion object {
        const val PRESSURE_MILLIS = 90_000L
        /** This row's own account of how long a read waits behind its first and its second failure, with the rig's least jitter. */
        private val RETRY_WAITS = longArrayOf(400, 1_200)
        val LIMITS = linkedMapOf("handover_fe" to 5, "permit" to 4, "consume_subscribe" to 5, "fe_plus_ladder" to 17, "flip_tab" to 14, "flip_catalog" to 14, "loop_api" to 45)
    }
}
