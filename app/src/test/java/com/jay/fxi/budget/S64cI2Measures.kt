package com.jay.fxi.budget

import com.jay.fxi.data.auth.AuthIdentityFence
import com.jay.fxi.data.entitlements.*
import com.jay.fxi.data.remote.*
import com.jay.fxi.domain.model.TopicRejectionReason
import java.util.Collections
import java.util.IdentityHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.OkHttpClient
import okhttp3.ResponseBody
import okio.Buffer
import okio.ForwardingSource
import okio.buffer

/** I2 only. Delegate values/records, original Jobs and exceptions are preserved. */
internal class S64cI2Measures(
    val row: String,
    val now: () -> Long,
    val recorder: SendRecorder,
    private val sourceInput: (EntitlementsSource) -> EntitlementsSource = { it }
) {
    @Volatile private var mi: S64cMiAudit? = null
    internal fun observeMi(audit: S64cMiAudit): () -> Unit {
        synchronized(this) {
            check(mi == null)
            mi = audit
        }
        return {
            synchronized(this) {
                check(mi === audit)
                mi = null
            }
        }
    }

    internal enum class MiBodyMode { NONE, OBSERVE, HOLD }
    @Volatile internal var miBodyMode: (S64cQueryStart) -> MiBodyMode = { MiBodyMode.NONE }

    private inline fun miReserve(arity: Int, grant: TopicGrantToken, marker: KrxSendMarker?,
        delegate: () -> TopicRejectionReservation): TopicRejectionReservation {
        val audit = mi ?: return delegate()
        var call: S64cMiAudit.ReservationCall? = null
        audit.observe { call = reserveEnter(arity, grant, marker) }
        val result = try {
            delegate()
        } catch (failure: Throwable) {
            audit.observe { reserveThrow(checkNotNull(call), failure) }
            throw failure
        }
        audit.observe { reserveReturn(checkNotNull(call), result) }
        return result
    }
    val trace = S64cObservation(row, now)
    lateinit var pac: PremiumAccessCoordinator
    lateinit var calls: S64cLinkedCalls
    private var restoreQueries: (() -> Unit)? = null
    private var restoreCalls: (() -> Unit)? = null
    private var restorePublication: (() -> Unit)? = null
    val published = Collections.synchronizedList(mutableListOf<TopicAccessSnapshot>())
    private var restoreCapturedQueries: (() -> Unit)? = null
    val clients = mutableListOf<OkHttpClient>()
    val sourceResults = Collections.synchronizedList(mutableListOf<EntitlementsResult>())
    val identityReads = Collections.synchronizedList(mutableListOf<Pair<Long, Boolean>>())
    val queries = Collections.synchronizedList(mutableListOf<S64cQueryStart>())
    val reservations = Collections.synchronizedList(mutableListOf<Reserved>())
    val processed = Collections.synchronizedList(mutableListOf<TopicRejectionReservation>())
    val abandoned = Collections.synchronizedList(mutableListOf<TopicRejectionReservation>())
    val gates = Collections.synchronizedList(mutableListOf<BodyGate>())
    val loads = Collections.synchronizedList(mutableListOf<Load>())
    val clocks = Collections.synchronizedList(mutableListOf<ClockRead>())
    val arms = Collections.synchronizedList(mutableListOf<Arm>())
    val jitters = Collections.synchronizedList(mutableListOf<Tick>())
    private val rejectionJobs = IdentityHashMap<Job, TopicRejectionReservation>()
    /** The refusal that [job] is handing over right now, if that is what it does. */
    fun refusalOf(job: Job): TopicRejectionReservation? = synchronized(rejectionJobs) { rejectionJobs[job] }
    // A row-local observer only. Invoked under queries' monitor after the original callback.
    @Volatile var queryObserver: ((S64cQueryStart) -> Unit)? = null
    @Volatile var selectBody: (S64cQueryStart) -> Boolean = { false }
    @Volatile var armReturnMarker: KrxSendMarker? = null
    @Volatile var armEntryMarker: KrxSendMarker? = null
    @Volatile var returnGate: ReturnGate? = null
    @Volatile var entryBarrier: EntryBarrier? = null
    @Volatile var beforeBootstrap: suspend (String) -> Any? = { null }
    @Volatile var bootstrapEvent: (String, Any?, TopicSnapshotOutcome?, Job, Boolean) -> Unit = { _, _, _, _, _ -> }

    class Reserved(val reservation: TopicRejectionReservation, val arity: Int, val at: Long)
    class ReturnGate(val expected: TopicRejectionReservation) {
        val release = CompletableDeferred<Unit>()
        @Volatile var hit: Load? = null
    }
    class EntryBarrier(val expected: TopicRejectionReservation) {
        val release = CompletableDeferred<Unit>()
        @Volatile var hit = false
    }
    class Load(val job: Job, val entered: Long, val returned: Long, val record: AccessEpochRecord,
        val provenance: List<String>, val rejection: TopicRejectionReservation?, val token: Any?,
        val ownerMatches: Boolean, val probeEpoch: Any?, val mutexHeld: Boolean) {
        @Volatile var returnedSame = false
    }
    class ClockRead(val job: Job, val at: Long, val phase: List<String>)
    class Arm(val job: Job, val at: Long, val attempt: Int, val previousFloor: Long?)
    class Tick(val job: Job, val index: Int, val nominal: Long, val value: Long, val at: Long)
    data class Floor(val at: Long, val attempt: Int, val absolute: Long?, val revision: Long,
        val fired: Boolean, val intent: Any?, val pending: Job?, val token: Any?, val owner: Any?) {
        val remaining: Long? get() = absolute?.minus(at)
        fun safe() = "at=$at attempt=$attempt absolute=$absolute remaining=$remaining revision=$revision fired=$fired intent=$intent"
    }

    /** Lock order is PAC -> schedule. No field writes. */
    suspend fun floor(): Floor {
        return (peek(pac, "mutex") as Mutex).withLock {
            val schedule = checkNotNull(peek(pac, "schedule"))
            (peek(schedule, "mutex") as Mutex).withLock {
                Floor(now(), peek(schedule, "consecutiveAttempts") as Int,
                    peek(schedule, "earliestAllowedAtMillis") as Long?,
                    peek(schedule, "revision") as Long, peek(schedule, "pendingFired") as Boolean,
                    peek(schedule, "pendingIntent"), peek(schedule, "pending") as Job?,
                    peek(pac, "forcePremiumToken"), peek(pac, "forcePremiumOwner"))
            }
        }
    }
    fun hooks(): S64cRigHooks = S64cRigHooks(
        contest = com.jay.fxi.di.EntitlementsModule.provideKrxContestSwitch(),
        graphSwitch = { it },
        observeJobs = true,
        service = { retrofit ->
            val originalClient = retrofit.callFactory() as? OkHttpClient
                ?: trace.fail("precondition($row):original-okhttp-client")
            check(originalClient.networkInterceptors.last() === recorder.interceptor) {
                "precondition($row):recorder-before-body-gate"
            }
            val client = originalClient.newBuilder().apply {
                // BODY logger는 @Streaming 응답도 OkHttp callback에서 선독한다.
                // 공유 원 logger에는 쓰지 않고, 이 fixture의 client에만 비선독 logger를 둔다.
                interceptors().indices.forEach { index ->
                    val interceptor = interceptors()[index]
                    if (interceptor is okhttp3.logging.HttpLoggingInterceptor &&
                        interceptor.level == okhttp3.logging.HttpLoggingInterceptor.Level.BODY) {
                        interceptors()[index] = okhttp3.logging.HttpLoggingInterceptor().apply {
                            level = okhttp3.logging.HttpLoggingInterceptor.Level.HEADERS
                            redactHeader("Authorization")
                        }
                    }
                }
            }.addNetworkInterceptor { chain ->
                val request = chain.request()
                val tagged = request.tag(S64cFetchLink::class.java) != null ||
                    request.tag(S64cIssueLink::class.java) != null
                val joined = if (tagged) calls.originalAllocation(request) else null
                if (joined != null) mi?.observe { exchangeAllocated(joined) }
                val response = chain.proceed(request)
                val q = joined?.callLink?.fetch?.query
                var mode = MiBodyMode.NONE
                if (q != null) mi?.observe { mode = miBodyMode(q) }
                if (q != null && mode != MiBodyMode.NONE) {
                    val gate = BodyGate(checkNotNull(joined), checkNotNull(response.body))
                    gate.miMode = mode
                    mi?.observe { bodyAllocated(gate) }
                    gates += gate
                    response.newBuilder().body(gate).build()
                } else
                if (q == null || !selectBody(q)) response
                else {
                    val gate = BodyGate(checkNotNull(joined), checkNotNull(response.body))
                    gates += gate
                    response.newBuilder().body(gate).build()
                }
            }.build()
            clients += client
            calls = S64cLinkedCalls(client, trace, exposeAllocation = true)
            restoreCalls = calls.observe(recorder)
            val linked = retrofit.newBuilder().callFactory(calls).build()
            S64cLinkedApi(linked.create(AuthenticatedApiService::class.java),
                linked.create(S64cLinkedEndpoints::class.java), trace, streamingEntitlements = true)
        },
        source = { http ->
            // Input-origin validation precedes the observer and every production fetch.
            val real = sourceInput(http)
            trace.source({ pac }, object : EntitlementsSource by real {
                override suspend fun currentIdentity(): EntitlementsIdentity? =
                    real.currentIdentity().also { identityReads += now() to (it == null) }
                override suspend fun fetch(freshPremium: Boolean): EntitlementsResult = returned(real.fetch(freshPremium))
                override suspend fun fetchAs(owner: AuthIdentityFence, freshPremium: Boolean): EntitlementsResult =
                    returned(real.fetchAs(owner, freshPremium))
                private suspend fun returned(answer: EntitlementsResult): EntitlementsResult {
                    sourceResults += answer
                    trace.event("ORIGINAL_SOURCE_RESULT_" + answer.javaClass.simpleName, answer,
                        trace.requireSuspendJob("precondition($row):original-source-result-job"))
                    return answer
                }
            })
        },
        store = { real ->
            object : AccessEpochStore by real {
                override suspend fun load(): AccessEpochRecord {
                    val job = trace.requireSuspendJob("precondition($row):store-original-job")
                    val provenance = coordinatorPhases(Throwable().stackTrace)
                    val reservation = synchronized(rejectionJobs) { rejectionJobs[job] }
                    val entered = now()
                    val record = real.load()
                    val token = if (::pac.isInitialized) peek(pac, "forcePremiumToken") else null
                    val ownerMatches = ::pac.isInitialized && peek(pac, "forcePremiumOwner") == record.ownerUid
                    val load = Load(job, entered, now(), record, provenance, reservation, token,
                        ownerMatches, if (::pac.isInitialized) peek(pac, "probeEpoch") else null,
                        ::pac.isInitialized && (peek(pac, "mutex") as Mutex).isLocked)
                    loads += load
                    trace.event("STORE_RETURN_token_" + (token != null) + "_owner_" + ownerMatches, load, job)
                    trace.event("STORE_ORIGINAL_RECORD", record, job)
                    val armed = returnGate
                    if (armed != null && reservation === armed.expected) {
                        if ("onTopicRejected" !in provenance || armed.hit != null || !load.mutexHeld)
                            trace.fail("precondition($row):load-return-provenance")
                        armed.hit = load
                        withTimeout(2_000) { armed.release.await() }
                    }
                    load.returnedSame = true
                    return record
                }
            }
        },
        recheckClock = { original ->
            RecheckClock {
                val value = original.elapsedMillis()
                val job = trace.requireCallbackJob("precondition(M1k):original-probe-tick-join")
                val frames = Throwable().stackTrace
                val phase = coordinatorPhases(frames)
                clocks += ClockRead(job, value, phase)
                if (::pac.isInitialized && frames.any {
                    it.className == RecheckSchedule::class.java.name && it.methodName == "schedule"
                }) {
                    val schedule = checkNotNull(peek(pac, "schedule"))
                    arms += Arm(job, value, peek(schedule, "consecutiveAttempts") as Int,
                        peek(schedule, "earliestAllowedAtMillis") as Long?)
                    mi?.observe {
                        recheckArm(job, peek(schedule, "consecutiveAttempts") as Int,
                            peek(schedule, "earliestAllowedAtMillis") as Long?,
                            peek(schedule, "revision") as Long, peek(schedule, "pending") as Job?)
                    }
                }
                value
            }
        },
        jitter = { original ->
            ProbeJitter { index, nominal ->
                val job = trace.requireCallbackJob("precondition(M1k):original-probe-tick-join")
                mi?.observe { probe(job, index) }
                val result = original.delayMillisFor(index, nominal)
                jitters += Tick(job, index, nominal, result, now())
                trace.retain(job)
                trace.event("PROBE_DELAY_REQUEST_$index", job, job)
                result
            }
        },
        issuer = { real ->
            object : TopicGrantIssuer by real {
                override fun reserveRejection(grant: TopicGrantToken, reasons: Collection<TopicRejectionReason>): TopicRejectionReservation =
                    miReserve(2, grant, null) { real.reserveRejection(grant, reasons) }.also { reservations += Reserved(it, 2, now()) }
                override fun reserveRejection(grant: TopicGrantToken, reasons: Collection<TopicRejectionReason>,
                    marker: KrxSendMarker?): TopicRejectionReservation =
                    miReserve(3, grant, marker) { real.reserveRejection(grant, reasons, marker) }.also {
                        if (marker != null && marker == armReturnMarker) {
                            armReturnMarker = null; returnGate = ReturnGate(it)
                        }
                        if (marker != null && marker == armEntryMarker) {
                            armEntryMarker = null; entryBarrier = EntryBarrier(it)
                        }
                        reservations += Reserved(it, 3, now())
                        trace.event("RESERVATION_ARITY3_ORDER_" + it.order + "_P_" + marker?.permitSeq, it)
                        if (marker != null) trace.event("RESERVATION_ORIGINAL_MARKER", marker)
                        trace.event("RESERVATION_ORIGINAL_GRANT", grant)
                    }
                override fun abandonRejection(reservation: TopicRejectionReservation) {
                    mi?.observe { abandoning(reservation) }
                    try {
                        try { real.abandonRejection(reservation) } finally { abandoned += reservation }
                    } finally { mi?.observe { checkpoint() } }
                }
                override suspend fun onTopicRejected(reservation: TopicRejectionReservation) {
                    val job = trace.requireSuspendJob("precondition($row):original-rejection-job")
                    synchronized(rejectionJobs) { rejectionJobs[job] = reservation }
                    try {
                        val barrier = entryBarrier
                        if (barrier != null && barrier.expected === reservation) {
                            barrier.hit = true
                            withTimeout(2_000) { barrier.release.await() }
                        }
                        mi?.observe { processing(reservation, job) }
                        try {
                            real.onTopicRejected(reservation)
                        } finally { mi?.observe { checkpoint() } }
                        processed += reservation
                        trace.event("RESERVATION_PROCESSED", reservation, job)
                    } finally { synchronized(rejectionJobs) { rejectionJobs.remove(job) } }
                }
            }
        },
        bootstrap = { real ->
            { fence, topic, admitted ->
                val job = trace.requireSuspendJob("precondition($row):original-bootstrap-job")
                trace.retain(job)
                val audit = mi
                val invocation = audit?.let { Any() }
                audit?.observe { bootstrapEntered(checkNotNull(invocation), topic, job) }
                try {
                    val issue = beforeBootstrap(topic)
                    audit?.observe { bootstrapIssue(checkNotNull(invocation), issue) }
                    bootstrapEvent(topic, issue, null, job, false)
                    try {
                        val answer = if (issue == null) real(fence, topic, admitted)
                            else trace.withOriginalIssue(issue, job) { real(fence, topic, admitted) }
                        bootstrapEvent(topic, issue, answer, job, false)
                        answer
                    } finally { bootstrapEvent(topic, issue, null, job, true) }
                } finally { audit?.observe { bootstrapExited(checkNotNull(invocation), job) } }
            }
        },
        pacReady = { ready ->
            check(!this::pac.isInitialized && restorePublication == null)
            pac = ready
            val checker = checkNotNull(ready.onAccessPublishedForTest as? KrxOnPublicationCheck)
            val lock = Any()
            var observing = true
            checker.observe { snapshot ->
                synchronized(lock) {
                    if (observing) {
                        published += snapshot
                        trace.event("ACCESS_PUBLICATION_P_" + snapshot.krxPermitSeq, snapshot)
                        mi?.observe { publication(snapshot) }
                    }
                }
            }
            restorePublication = {
                synchronized(lock) { observing = false }
                check(ready.onAccessPublishedForTest === checker) { "precondition($row):publication-hook-drift" }
            }
            restoreQueries = trace.observeQueries(ready)
            val previous = ready.onQueryStartedForTest
            val capture: (Long, Long, QueryOrigin, RefreshIntent, Boolean) -> Unit = { order, at, origin, intent, only ->
                previous?.invoke(order, at, origin, intent, only)
                val started = S64cQueryStart(ready, order, at, origin, intent, only,
                    trace.requireCallbackJob("precondition($row):capture-original-query"))
                mi?.observe { queryCaptured(started) }
                synchronized(queries) {
                    queries += started
                    queryObserver?.invoke(started)
                }
            }
            ready.onQueryStartedForTest = capture
            restoreCapturedQueries = {
                check(ready.onQueryStartedForTest === capture) { "precondition($row):capture-hook-drift" }
                ready.onQueryStartedForTest = previous
            }
        }
    )

    inner class BodyGate(val joined: S64cLinkedCalls.ExchangeLink, private val delegate: ResponseBody) : ResponseBody() {
        @Volatile internal var miMode = MiBodyMode.NONE
        private val miReleased = java.util.concurrent.atomic.AtomicBoolean(false)
        val released: Boolean get() = miReleased.get() || release.count == 0L
        @Volatile var normalRelease = false
            private set
        val firstReadEntered: Boolean get() = entered != null
        private val release = CountDownLatch(1)
        @Volatile var entered: Long? = null
        @Volatile var readExited = false
        @Volatile var closeExited = false
        @Volatile internal var miBodyFailed = false
            private set
        @Volatile var ioJob: Job? = null
        @Volatile var cleanupRelease = false
        @Volatile var timedOut = false
        val query: S64cQueryStart get() = checkNotNull(joined.callLink.fetch).query
        private val buffered by lazy {
            object : ForwardingSource(delegate.source()) {
                override fun read(sink: Buffer, byteCount: Long): Long {
                    if (entered == null) {
                        val actual = S64cCurrentCoroutine.job()
                        val fetch = checkNotNull(joined.callLink.fetch)
                        if (actual == null || actual !== fetch.ioJob)
                            trace.fail("precondition(K1j):original-fetch-body-gate-lifetime:read-outside-io")
                        ioJob = actual
                        trace.retain(actual)
                        entered = now()
                        if (miMode != MiBodyMode.NONE) mi?.observe { bodyEntered(this@BodyGate, actual) }
                        trace.event("BODY_READ_ENTER", this@BodyGate, ioJob)
                    }
                    waitForRelease()
                    return try {
                        super.read(sink, byteCount)
                    } catch (failure: Throwable) {
                        if (miMode != MiBodyMode.NONE) miBodyFailed = true
                        throw failure
                    } finally { readExited = true; trace.event("BODY_READ_EXIT", this@BodyGate, ioJob) }
                }
                override fun close() {
                    waitForRelease()
                    try {
                        super.close()
                    } catch (failure: Throwable) {
                        if (miMode != MiBodyMode.NONE) miBodyFailed = true
                        throw failure
                    } finally { closeExited = true; trace.event("BODY_CLOSE_EXIT", this@BodyGate, ioJob) }
                }
            }.buffer()
        }
        private fun waitForRelease() {
            if (miMode == MiBodyMode.OBSERVE) return
            val end = (entered ?: now()) + 15_000
            if (!release.await((end - now()).coerceAtLeast(0), TimeUnit.MILLISECONDS)) {
                timedOut = true
                if (miMode == MiBodyMode.HOLD) mi?.observe { bodyTimedOut(this@BodyGate) }
                trace.fail("precondition(K1j):original-fetch-body-gate-lifetime:watchdog")
            }
        }
        fun open(cleanup: Boolean = false) {
            if (miMode == MiBodyMode.OBSERVE) return
            if (miMode == MiBodyMode.HOLD) {
                synchronized(release) {
                    if (!miReleased.compareAndSet(false, true)) return
                    normalRelease = !cleanup
                    if (cleanup) cleanupRelease = true
                    mi?.observe { bodyReleased(this@BodyGate, cleanup) }
                    trace.event(if (cleanup) "BODY_CLEANUP_RELEASE" else "BODY_NORMAL_RELEASE", this, ioJob)
                    release.countDown()
                }
                return
            }
            if (miReleased.compareAndSet(false, true)) normalRelease = !cleanup
            if (cleanup) cleanupRelease = true
            trace.event(if (cleanup) "BODY_CLEANUP_RELEASE" else "BODY_NORMAL_RELEASE", this, ioJob)
            release.countDown()
        }
        override fun contentType() = delegate.contentType()
        override fun contentLength() = delegate.contentLength()
        override fun source() = buffered
        fun alive(): Boolean = entered != null && !readExited && !closeExited &&
            (miMode == MiBodyMode.NONE || miMode == MiBodyMode.HOLD && !released && !cleanupRelease && !timedOut) &&
            joined.exchange.bodyEnd == null && !query.job.isCompleted &&
            ioJob?.let { !it.isCompleted } == true
        fun ended(): Boolean = entered != null && readExited && joined.exchange.bodyEnd != null &&
            trace.retain(query.job).done && ioJob?.let { trace.retain(it).done } == true
    }

    fun bodies(): List<BodyGate> = synchronized(gates) { gates.toList() }
    fun ticks(): List<Tick> = synchronized(jitters) { jitters.toList() }
    fun releaseAll(cleanup: Boolean) {
        returnGate?.release?.complete(Unit)
        entryBarrier?.release?.complete(Unit)
        synchronized(gates) { gates.toList() }.forEach { it.open(cleanup) }
    }
    fun audit() {
        trace.assertNoUnconsumedQueries()
        calls.assertNoUnconsumedAllocations()
        check(bodies().none { it.timedOut }) { "precondition($row):gate-watchdog" }
    }
    fun restorePublications() {
        restorePublication?.invoke()
        restorePublication = null
    }
    fun restore() {
        restoreCapturedQueries?.invoke()
        restoreQueries?.invoke()
        restoreCalls?.invoke()
        clients.forEach { it.dispatcher.executorService.shutdown(); it.connectionPool.evictAll() }
    }
    companion object {
        // internal 및 value-class 인자의 JVM 맹글링만 제거한다. 원 PAC frame과 Job 결속은 유지한다.
        private fun coordinatorPhases(frames: Array<StackTraceElement>): List<String> {
            val owner = PremiumAccessCoordinator::class.java.name
            return frames.filter { it.className == owner || it.className.startsWith(owner + '$') }
                .map { it.methodName.substringBefore('$').substringBefore('-') }.distinct()
        }
        fun peek(owner: Any, name: String): Any? =
            owner.javaClass.getDeclaredField(name).apply { isAccessible = true }.get(owner)
    }
}

internal typealias S64cI2Attempt = com.jay.fxi.data.remote.KrxCommandAttempt
internal typealias S64cI2Outcome = com.jay.fxi.data.remote.TopicSnapshotOutcome
