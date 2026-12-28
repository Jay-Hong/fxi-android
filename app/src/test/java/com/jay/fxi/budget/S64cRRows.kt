package com.jay.fxi.budget

import com.jay.fxi.data.auth.AuthIdentityFence
import com.jay.fxi.data.entitlements.*
import com.jay.fxi.data.remote.*
import com.jay.fxi.domain.model.TopicRejectionReason
import java.util.IdentityHashMap
import kotlin.time.Duration
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okhttp3.Response
import org.junit.Assert.*

/** I3 전용. 원 service/outcome/Job/clock을 위임하고 메모리 신원만 보존한다. */
internal class S64cRRows(val row: String, val now: () -> Long, val deadline: Long) {
    companion object {
        const val K = TopicCatalogue.KRX_FUTURES
        fun field(owner: Any, name: String): Any? {
            val f = generateSequence(owner.javaClass as Class<*>?) { it.superclass }
                .mapNotNull { it.declaredFields.singleOrNull { f -> f.name == name } }.firstOrNull()
                ?: throw AssertionError("precondition(I3):missing-field/$name")
            return f.apply { isAccessible = true }.get(owner)
        }
        fun kFrame(): String {
            val at = kotlinx.datetime.Instant.fromEpochMilliseconds(System.currentTimeMillis())
            return """{"type":"snapshot","version":1,"topic":"$K","data":{"usd_krw_futures":{"source":"krx","asset":"usd-krw-futures","rate":1555.0,"timestamp":"$at"}}}"""
        }
    }
    val trace = S64cObservation(row, now)
    lateinit var session: () -> TopicSessionCoordinator
    lateinit var pac: PremiumAccessCoordinator
    lateinit var calls: S64cLinkedCalls
    private var restoreQueries: (() -> Unit)? = null
    private var restoreRecorder: (() -> Unit)? = null
    private val lock = Any()
    private val entries = mutableListOf<Entry>()
    private val sleeps = mutableListOf<Sleep>()
    private val clockReads = IdentityHashMap<Job, Long>()
    private val watched = IdentityHashMap<Job, Boolean>()
    private val completionTimes = IdentityHashMap<Job, Long>()
    fun completionAt(job: Job): Long? = synchronized(lock) { completionTimes[job] }
    private fun watch(job: Job) {
        trace.retain(job)
        val first = synchronized(lock) { watched.put(job, true) == null }
        if (first) job.invokeOnCompletion { synchronized(lock) { completionTimes[job] = now() } }
    }
    private val reserves = mutableListOf<Reserved>()
    private val processed = mutableListOf<TopicRejectionReservation>()
    private val abandoned = mutableListOf<TopicRejectionReservation>()
    private val attempts = mutableListOf<KrxCommandAttempt>()
    class Entry(val issue: Any, val job: Job, val owner: TopicSessionFence, val epoch: Any?,
        val marker: KrxSendMarker, val use: KrxUseLifetime, val enteredAt: Long) {
        @Volatile var outcome: TopicSnapshotOutcome? = null
        @Volatile var returnedAt: Long? = null
        @Volatile var policyAt: Long? = null
    }
    class Sleep(val job: Job, val target: Long, val enteredAt: Long, val floor: Long) {
        @Volatile var cancelled = false
        @Volatile var exitedAt: Long? = null
    }
    class General(val topic: String, val job: Job, val out: Any, val epoch: Any?, val enteredAt: Long) {
        val release = CompletableDeferred<Unit>()
        val entered = CompletableDeferred<Unit>()
        @Volatile var outcome: TopicSnapshotOutcome? = null
    }
    private val generals = mutableListOf<General>()
    data class Reserved(val reservation: TopicRejectionReservation, val grant: TopicGrantToken,
        val marker: KrxSendMarker?, val arity: Int)
    fun entries() = synchronized(lock) { entries.toList() }
    fun sleeps() = synchronized(lock) { sleeps.toList() }
    fun generals() = synchronized(lock) { generals.toList() }
    fun reserves() = synchronized(lock) { reserves.toList() }
    fun processed() = synchronized(lock) { processed.toList() }
    fun abandoned() = synchronized(lock) { abandoned.toList() }
    fun attempts() = synchronized(lock) { attempts.toList() }
    @Volatile var holdUnsupported = false
    @Volatile var holdPull = false
    @Volatile var holdGeneral = false
    val unsupportedEntered = CompletableDeferred<Unit>()
    val unsupportedRelease = CompletableDeferred<Unit>()
    val pullEntered = CompletableDeferred<Unit>()
    val pullRelease = CompletableDeferred<Unit>()
    @Volatile var unsupportedReleasedAt: Long? = null
    @Volatile var pullReleasedAt: Long? = null

    suspend fun gate(entered: CompletableDeferred<Unit>, release: CompletableDeferred<Unit>, name: String) {
        entered.complete(Unit)
        val left = deadline - now()
        if (left <= 0 || withTimeoutOrNull(left) { release.await(); true } != true)
            trace.fail("precondition($row):$name/deadline")
        assertTrue("precondition($row):$name/returned-in-time", now() <= deadline)
    }

    fun hooks(recorder: SendRecorder): S64cRigHooks = S64cRigHooks(
        contest = com.jay.fxi.di.EntitlementsModule.provideKrxContestSwitch(),
        graphSwitch = { it },
        observeJobs = true,
        service = { retrofit ->
            calls = S64cLinkedCalls(retrofit.callFactory(), trace, requireKrxIssue = true)
            restoreRecorder = calls.observe(recorder)
            val linked = retrofit.newBuilder().callFactory(calls).build()
            S64cLinkedApi(retrofit.create(AuthenticatedApiService::class.java),
                linked.create(S64cLinkedEndpoints::class.java), trace,
                streamingEntitlements = false, requireKrxIssue = true)
        },
        pacReady = { actual ->
            pac = actual
            val restoreTrace = trace.observeQueries(actual)
            val previous = actual.onQueryStartedForTest
            val hook: (Long, Long, QueryOrigin, RefreshIntent, Boolean) -> Unit = { order, at, origin, intent, only ->
                previous?.invoke(order, at, origin, intent, only)
                trace.event("QUERY_FACTS/order=$order/at=$at/origin=$origin/intent=$intent/reapprovalOnly=$only", actual,
                    trace.requireCallbackJob("precondition($row):original-query-facts"))
            }
            actual.onQueryStartedForTest = hook
            restoreQueries = {
                if (actual.onQueryStartedForTest !== hook) trace.fail("precondition($row):query-hook-drift")
                actual.onQueryStartedForTest = previous
                restoreTrace()
            }
        },
        source = { original -> trace.source({ pac }, original) },
        bootstrap = { original -> { fence, topic, admitted -> bootstrap(original, fence, topic, admitted) } },
        issuer = { original -> issuer(original) },
        topicClock = { original -> object : TopicCommandClock {
            override fun nowMillis(): Long = original.nowMillis().also { at ->
                S64cCurrentCoroutine.job()?.let { job -> synchronized(lock) {
                    clockReads[job] = at
                    entries.lastOrNull { it.job === job && it.returnedAt != null && it.policyAt == null }
                        ?.policyAt = at
                } }
            }
            override suspend fun sleep(duration: Duration) {
                val job = trace.requireSuspendJob("precondition($row):original-retry-clock")
                val record = synchronized(lock) {
                    if (entries.none { it.job === job }) null else {
                        val base = clockReads[job] ?: trace.fail("precondition($row):sleep-without-clock-read")
                        @Suppress("UNCHECKED_CAST")
                        val floor = field(session(), "bootstrapNotBeforeMillis") as () -> Long
                        Sleep(job, base + duration.inWholeMilliseconds, now(), floor()).also { sleeps += it }
                    }
                }
                if (record != null) trace.event("RETRY_SLEEP_ENTRY", record, job)
                try { original.sleep(duration) }
                catch (c: kotlinx.coroutines.CancellationException) {
                    record?.cancelled = true
                    if (record != null) trace.event("RETRY_SLEEP_CANCEL_RETHROW", record, job)
                    throw c
                } finally {
                    record?.exitedAt = now()
                    if (record != null) trace.event("RETRY_SLEEP_EXIT", record, job)
                }
            }
        } }
    )

    private suspend fun bootstrap(original: S64cBootstrap, fence: AuthIdentityFence,
        topic: String, admitted: () -> Boolean): TopicSnapshotOutcome {
        if (topic != K && !(holdGeneral && topic == "fx:usd-krw")) return original(fence, topic, admitted)
        val job = trace.requireSuspendJob("precondition($row):original-bootstrap-job")
        val s = session()
        val out = (field(s, "bootstrapsOut") as Map<*, *>).values.filterNotNull()
            .filter { field(it, "topic") == topic && field(it, "job") === job }
        if (out.size != 1) trace.fail("precondition($row):unique-original-bootstrap-out")
        watch(job)
        if (topic != K) {
            val g = General(topic, job, out.single(), field(out.single(), "grantEpoch"), now())
            synchronized(lock) { generals += g }
            return original(fence, topic, admitted).also {
                g.outcome = it
                trace.event("GENERAL_SERVICE_RETURN_HELD", g, job)
                gate(g.entered, g.release, "original-general-return")
                trace.event("GENERAL_CALLBACK_RELEASED", g, job)
            }
        }
        val issues = (field(s, "krxRestIssues") as Map<*, *>).values.filterNotNull()
        if (issues.size != 1) trace.fail("precondition($row):unique-original-k-issue")
        val issue = issues.single()
        val owner = field(issue, "owner") as TopicSessionFence
        if (owner.identity != fence || field(issue, "grantEpoch") != field(s, "grantEpoch"))
            trace.fail("precondition($row):original-k-owner-epoch")
        val e = Entry(issue, job, owner, field(issue, "grantEpoch"), field(issue, "marker") as KrxSendMarker,
            field(issue, "use") as KrxUseLifetime, now())
        synchronized(lock) {
            if (entries.any { it.issue === issue }) trace.fail("precondition($row):duplicate-original-issue")
            entries.lastOrNull { it.job === job }?.let { previous ->
                if (previous.returnedAt == null || previous.owner != owner || previous.epoch != e.epoch ||
                    previous.marker.permitSeq != e.marker.permitSeq || previous.use != e.use ||
                    sleeps.none { it.job === job && it.exitedAt != null && !it.cancelled && it.enteredAt >= previous.returnedAt!! })
                    trace.fail("precondition($row):original-retry-return-sleep-entry-chain")
            }
            entries += e
        }
        trace.event("K_SERVICE_ENTRY", e, job)
        trace.event("ORIGINAL_ISSUE", issue, job)
        trace.event("ORIGINAL_GRANT", owner.grant, job)
        trace.event("ORIGINAL_MARKER", e.marker, job)
        trace.event("ORIGINAL_USE", e.use, job)
        val result = trace.withOriginalIssue(issue, job) { original(fence, topic, admitted) }
        e.outcome = result
        e.returnedAt = now()
        trace.event("K_SERVICE_RETURN", e, job)
        if (holdUnsupported && result is TopicSnapshotOutcome.Unsupported) {
            trace.event("UNSUPPORTED_CALLBACK_HELD", e, job)
            gate(unsupportedEntered, unsupportedRelease, "unsupported-callback")
            trace.event("UNSUPPORTED_CALLBACK_RELEASED", e, job)
        }
        return result
    }

    private fun issuer(original: TopicGrantIssuer) = object : TopicGrantIssuer by original {
        override suspend fun topicGrantResult(): TopicGrantResult {
            if (holdPull) {
                val job = trace.requireSuspendJob("precondition($row):original-grant-pull-job")
                trace.retain(job)
                trace.event("GRANT_PULL_HELD", pullEntered, job)
                gate(pullEntered, pullRelease, "grant-pull")
            }
            return original.topicGrantResult().also { trace.event("GRANT_PULL_RETURN", it) }
        }
        override fun reserveRejection(grant: TopicGrantToken, reasons: Collection<TopicRejectionReason>) =
            original.reserveRejection(grant, reasons).also { synchronized(lock) { reserves += Reserved(it, grant, null, 2) }; trace.event("RESERVE_ARITY2", it) }
        override fun reserveRejection(grant: TopicGrantToken, reasons: Collection<TopicRejectionReason>, marker: KrxSendMarker?) =
            original.reserveRejection(grant, reasons, marker).also { synchronized(lock) { reserves += Reserved(it, grant, marker, 3) }; trace.event("RESERVE_ARITY3", it) }
        override fun abandonRejection(reservation: TopicRejectionReservation) {
            original.abandonRejection(reservation)
            synchronized(lock) { abandoned += reservation }; trace.event("ABANDON", reservation)
        }
        override suspend fun onTopicRejected(reservation: TopicRejectionReservation) {
            original.onTopicRejected(reservation)
            synchronized(lock) { processed += reservation }; trace.event("PAC_RETURN", reservation)
        }
    }

    fun boundary(delegate: KrxCommandAttemptBoundary) = object : KrxCommandAttemptBoundary by delegate {
        override fun sent(attempt: KrxCommandAttempt) {
            delegate.sent(attempt)
            val copy = attempt.copy(topics = attempt.topics.toSet(), pendingAckTopics = attempt.pendingAckTopics.toSet(),
                watched = attempt.watched.toSet(), manualTopics = attempt.manualTopics.toSet())
            synchronized(lock) { attempts += copy }
            trace.event("COMMAND_SENT", copy)
        }
    }
    data class Sample(val sessionKey: Any?, val connection: Any?, val epoch: Any?, val active: Any?, val receipt: Any?,
        val consumed: Long, val permitOwed: Long?, val zero: Boolean)
    fun sample(): Sample {
        val s = session()
        val connection = field(s, "connection")
        val ladder = field(s, "krxLadderJob") as Job?
        val outs = (field(s, "bootstrapsOut") as Map<*, *>).values.filterNotNull()
        val zero = (field(s, "krxRestIssues") as Map<*, *>).isEmpty() && (ladder == null || ladder.isCompleted) &&
            field(s, "krxBootstrapOwed") == null && K !in (field(s, "unissuedBootstraps") as Collection<*>) &&
            outs.none { field(it, "topic") == K }
        return Sample(field(s, "sessionKey"), connection, field(s, "grantEpoch"),
            connection?.let { field(it, "krxActive") }, field(s, "krxWsReceipt"),
            field(s, "consumedPermit") as Long, field(s, "krxPermitOwed") as Long?, zero)
    }
    fun accepted(sample: Sample, e: Entry): Boolean {
        val receipt = sample.receipt ?: return false
        return sample.active === receipt && field(receipt, "grantEpoch") == e.epoch && sample.epoch == e.epoch &&
            field(receipt, "use") == e.use && (field(receipt, "stamp") as KrxSessionStamp).permitSeq == e.marker.permitSeq &&
            e.use.lifetime.grant == e.owner.grant
    }
    fun checkpoint(name: String, sample: Sample) {
        trace.event(name, sample)
        sample.sessionKey?.let { trace.event("CHECKPOINT_SESSION", it) }
        sample.connection?.let { trace.event("CHECKPOINT_CONNECTION", it) }
        sample.active?.let { trace.event("CHECKPOINT_ACTIVE", it) }
        sample.receipt?.let { trace.event("CHECKPOINT_RECEIPT", it) }
        println("S64C-I3 row=$row checkpoint=$name epoch=${sample.epoch} consumed=${sample.consumed} permitOwed=${sample.permitOwed} residualZero=${sample.zero}")
    }
    fun joined(e: Entry): List<S64cLinkedCalls.ExchangeLink> = calls.all().filter {
        it.callLink.issue?.let { link -> link.originalIssue === e.issue && link.originalLadderJob === e.job } == true
    }
    fun jobsDone(): Boolean = entries().all { trace.retain(it.job).done }
    fun releaseAll(cleanup: Boolean) {
        trace.event(if (cleanup) "CLEANUP_RELEASE" else "NORMAL_RELEASE", this)
        unsupportedRelease.complete(Unit); pullRelease.complete(Unit)
        generals().forEach { it.release.complete(Unit) }
    }
    fun audit() { calls.assertNoUnconsumedAllocations(); trace.assertNoUnconsumedQueries() }
    fun restore() { restoreQueries?.invoke(); restoreRecorder?.invoke() }
    fun printEvents() {
        trace.snapshot().forEach { println("S64C-I3 row=$row seq=${it.seq} at=${it.at} kind=${it.kind} id=${it.subject} job=${it.job} cancelled=${it.cancelled} completed=${it.completed}") }
        entries().forEachIndexed { i, e ->
            println("S64C-I3 row=$row entry=$i p=${e.marker.permitSeq} entered=${e.enteredAt} returned=${e.returnedAt} policy=${e.policyAt} outcome=${e.outcome?.javaClass?.simpleName} physical=${joined(e).size}")
        }
        sleeps().forEach { println("S64C-I3 row=$row sleep=${it.enteredAt} target=${it.target} floor=${it.floor} exited=${it.exitedAt} cancelled=${it.cancelled}") }
        reserves().forEach { println("S64C-I3 row=$row reservationOrder=${it.reservation.order} arity=${it.arity} p=${it.marker?.permitSeq}") }
    }
}

/** 원 서버의 opt-in 대체 listener. full active ACK만 보내며 K frame은 R2b가 명시 요청한다. */
internal class S64cRSocket(private val kit: S64cRRows) : WebSocketListener() {
    private val json = com.jay.fxi.di.NetworkModule.provideWireJson()
    data class Input(val socket: WebSocket, val request: com.jay.fxi.data.remote.dto.TopicSubscribeRequest)
    private val inputs = mutableListOf<Input>()
    private val active = IdentityHashMap<WebSocket, LinkedHashMap<String, com.jay.fxi.data.remote.dto.SubscriptionAckTopic>>()
    @Synchronized fun inputs(): List<Input> = inputs.toList()
    override fun onOpen(webSocket: WebSocket, response: Response) = Unit
    @Synchronized override fun onMessage(webSocket: WebSocket, text: String) {
        if (text == "ping") { webSocket.send("""{"type":"pong"}"""); return }
        val r = json.decodeFromString(com.jay.fxi.data.remote.dto.TopicSubscribeRequest.serializer(), text)
        val input = Input(webSocket, r); inputs += input
        val held = active.getOrPut(webSocket) { linkedMapOf() }
        val subscribe = r.type == "subscribe"
        val accepted = if (subscribe) r.topics.map { com.jay.fxi.data.remote.dto.SubscriptionAckTopic(it, "${r.requestId}-$it", 660L) } else emptyList()
        val removed = if (subscribe) emptyList() else r.topics
        accepted.forEach { held[it.topic] = it }; removed.forEach { held.remove(it) }
        val ack = com.jay.fxi.data.remote.dto.SubscriptionAck(r.requestId, r.type, accepted, emptyList(), removed, held.values.toList())
        val payload = json.encodeToJsonElement(com.jay.fxi.data.remote.dto.SubscriptionAck.serializer(), ack)
        // serializer가 만든 필드/값 그대로 type만 서버 envelope에 더한다.
        val fields = (payload as kotlinx.serialization.json.JsonObject).toMutableMap()
        fields["type"] = kotlinx.serialization.json.JsonPrimitive(com.jay.fxi.data.remote.dto.TopicMessageType.SUBSCRIPTION_ACK)
        val frame = kotlinx.serialization.json.JsonObject(fields).toString()
        if (!webSocket.send(frame)) kit.trace.fail("precondition(${kit.row}):ACK-send")
        kit.trace.event("SERVER_ACK", input)
    }
    fun sendK(input: Input) {
        if (input.request.type != "subscribe" || S64cRRows.K !in input.request.topics)
            kit.trace.fail("precondition(${kit.row}):original-accepted-K-command")
        if (!input.socket.send(S64cRRows.kFrame())) kit.trace.fail("precondition(${kit.row}):K-frame-send")
        kit.trace.event("K_FRAME_SENT", input)
    }
}
