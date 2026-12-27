package com.jay.fxi.budget

import com.jay.fxi.data.entitlements.KrxContestSwitch
import com.jay.fxi.data.remote.TopicCatalogue
import com.jay.fxi.data.remote.TopicCommandClock
import com.jay.fxi.data.remote.TopicSessionCoordinator
import com.jay.fxi.data.remote.dto.*
import java.util.Collections
import java.util.IdentityHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.time.Duration
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.serialization.json.*
import okhttp3.Interceptor
import okhttp3.ResponseBody
import okhttp3.WebSocket
import okio.Buffer
import okio.ForwardingSource
import okio.buffer

internal class S64cI1D19Fixture(val case: S64cI1D19Cases.Case, val now: () -> Long, generic: Boolean, val contestOn: Boolean = true, recorder: SendRecorder? = null) {
    companion object {
        const val K = TopicCatalogue.KRX_FUTURES
        const val X = "d19:unexpected"
        fun frame(topic: String, empty: Boolean = false): String {
            val stamp = kotlinx.datetime.Clock.System.now().toString()
            val data = when {
                empty -> "{}"
                topic == K -> """{"usd_krw_futures":{"source":"krx","asset":"usd-krw-futures","rate":1555.0,"timestamp":"$stamp"}}"""
                topic == "usdt:krw" -> """{"usdt_krw":[{"source":"upbit","asset":"usdt-krw","rate":1400.0,"timestamp":"$stamp"}],"usd_krw_banks":[{"source":"kb","asset":"usd-krw","rate":1400.0,"timestamp":"$stamp"}]}"""
                topic == "dxy:spot" -> """{"dxy":{"source":"investing","rate":99.0,"timestamp":"$stamp"}}"""
                else -> """{"banks":[{"source":"kb","asset":"${topic.removePrefix("fx:")}","rate":1400.0,"timestamp":"$stamp"}]}"""
            }
            return """{"type":"snapshot","version":1,"topic":"$topic","data":$data}"""
        }
    }
    val rowDeadline = now() + 30_000L
    var newSince = now()
    var expectedEntitlements = 1
    var retryResponse = case.kind in setOf("R", "old-grant-terminal", "same-grant-old-permit-terminal") || case.target == "N11"
    val tokenJob = kotlinx.coroutines.SupervisorJob()
    val trace = KrxObligationTrace(case.id, now)
    lateinit var session: () -> TopicSessionCoordinator
    var tokenBootstrap: S64cBootstrap? = null
    @Volatile var tokenEntered = false
    val tokenRelease = CompletableDeferred<Unit>()
    @Volatile var holdEntry = false
    val entryRelease = CompletableDeferred<Unit>()
    val sleeps = Collections.synchronizedSet(mutableSetOf<Job>())
    val readEntered = AtomicBoolean(false)
    val bodyRelease = CountDownLatch(1)
    @Volatile var holdBody = false
    @Volatile var cleanupStarted = false
    @Volatile var automaticAck = true
    val predicateRead = CompletableDeferred<Unit>()
    @Volatile var lastPredicate = false
    val firstClose = AtomicBoolean(false)
    val inputs = Collections.synchronizedList(mutableListOf<Input>())
    data class Input(val socket: WebSocket, val request: TopicSubscribeRequest)
    private val active = IdentityHashMap<WebSocket, LinkedHashMap<String, SubscriptionAckTopic>>()
    private val json = com.jay.fxi.di.NetworkModule.provideWireJson()
    @Volatile var identityReadable = true
    var boundary: (suspend () -> Unit)? = null
    // E02 alone needs a physical Call/Exchange/issue/original-Job join.
    val physicalK = if (case.id == "PGCAT.E02.K-body-only-held" && contestOn)
        S64cI40KBodyObservation(trace, checkNotNull(recorder), case.first,
            { !cleanupStarted && !firstClose.get() }).also { trace.physicalCancelRequested = it::cancelRequested }
        else null
    private val issued = if (generic && contestOn) com.jay.fxi.data.entitlements.S64cD19On() else null

    private var betaOwner: com.jay.fxi.data.entitlements.PremiumAccessCoordinator? = null
    private var betaCheck: com.jay.fxi.data.entitlements.KrxOnPublicationCheck? = null

    suspend fun checkedRow(body: suspend () -> Unit) {
        val cleanup = S64cAssembly.Cleanup()
        try { body() }
        catch (failure: Throwable) { cleanup.first = failure; throw failure }
        finally {
            issued?.let { on ->
                cleanup.attempt { on.verify() }
                cleanup.attempt { on.checker.assertHeld() }
            }
            if (contestOn && issued == null) {
                cleanup.attempt { check(checkNotNull(betaOwner).onAccessPublishedForTest === checkNotNull(betaCheck)) }
                cleanup.attempt { checkNotNull(betaCheck).assertHeld() }
            }
            cleanup.finish()
        }
    }

    val hooks = S64cRigHooks(contest = issued?.sharedSwitch ?: KrxContestSwitch.OFF,
        pacReady = { ready ->
            when {
                issued != null -> issued.bind(ready)
                contestOn -> {
                    check(betaOwner == null)
                    betaOwner = ready
                    betaCheck = checkNotNull(ready.onAccessPublishedForTest as? com.jay.fxi.data.entitlements.KrxOnPublicationCheck)
                }
                else -> check(ready.krxContestView == null)
            }
        },
        observeJobs = physicalK != null,
        service = { retrofit -> physicalK?.service(retrofit)
            ?: retrofit.create(com.jay.fxi.data.remote.AuthenticatedApiService::class.java) },
        source = { original -> object : com.jay.fxi.data.entitlements.EntitlementsSource by original {
            override suspend fun currentIdentity() = if (identityReadable) original.currentIdentity() else null
        } },
        bootstrap = { original -> { fence, topic, admitted ->
            trace.bootstrap(session(), fence, topic) {
                if (topic == K && holdEntry) entryRelease.await()
                if (topic == K && tokenBootstrap != null) checkNotNull(tokenBootstrap)(fence, topic, admitted)
                else if (topic == K && physicalK != null)
                    physicalK.withOriginalIssue { original(fence, topic, admitted) }
                else original(fence, topic, admitted)
            }
        } },
        topicClock = { original -> object : TopicCommandClock {
            override fun nowMillis() = original.nowMillis()
            override suspend fun sleep(duration: Duration) {
                val job = currentCoroutineContext()[Job]
                if (trace.all().any { it.job === job }) {
                    sleeps += checkNotNull(job)
                    trace.observation.event("K_SLEEP_ENTRY", job, job)
                }
                try { original.sleep(duration) }
                catch (cancelled: kotlinx.coroutines.CancellationException) {
                    if (job != null && trace.all().any { it.job === job }) trace.observation.event("K_SLEEP_CANCEL_RETHROW", job, job)
                    throw cancelled
                } finally {
                    // 과거 진입 이력(event)과 현재 sleep 상태를 구분한다.
                    if (job != null) sleeps -= job
                }
            }
        } })
    fun receive(socket: WebSocket, text: String) {
        if (text == "ping") { check(socket.send("""{"type":"pong"}""")); return }
        val request = json.decodeFromString(TopicSubscribeRequest.serializer(), text)
        val input = Input(socket, request)
        inputs += input
        if (automaticAck) answer(input)
    }
    fun inputsCopy() = synchronized(inputs) { inputs.toList() }
    @Synchronized fun answer(input: Input) {
        val r = input.request
        val live = active.getOrPut(input.socket) { linkedMapOf() }
        val accepted = if (r.type == "subscribe") r.topics.map { SubscriptionAckTopic(it, "${r.requestId}-$it", 660L) } else emptyList()
        val removed = if (r.type == "subscribe") emptyList() else r.topics
        accepted.forEach { live[it.topic] = it }; removed.forEach { live.remove(it) }
        val ack = SubscriptionAck(r.requestId, r.type, accepted, emptyList(), removed, live.values.toList())
        val frame = buildJsonObject {
            put("type", TopicMessageType.SUBSCRIPTION_ACK)
            json.encodeToJsonElement(SubscriptionAck.serializer(), ack).jsonObject.forEach { (key, value) -> put(key, value) }
        }
        check(input.socket.send(frame.toString())) { "precondition(D19):ACK-send" }
        accepted.filter { it.topic != K }.forEach { check(input.socket.send(Companion.frame(it.topic))) }
    }
    val bodyInterceptor = Interceptor { chain ->
        val response = chain.proceed(chain.request())
        if (!holdBody || chain.request().url.queryParameter("topic") != K) response else {
            val real = checkNotNull(response.body)
            response.newBuilder().body(object : ResponseBody() {
                override fun contentType() = real.contentType()
                override fun contentLength() = real.contentLength()
                private val source = object : ForwardingSource(real.source()) {
                    override fun read(sink: Buffer, byteCount: Long): Long {
                        readEntered.set(true)
                        if (!bodyRelease.await(30, TimeUnit.SECONDS)) throw AssertionError("precondition(D19):body-release-watchdog")
                        return super.read(sink, byteCount)
                    }
                }.buffer()
                override fun source() = source
            }).build()
        }
    }
    fun predicate(value: Boolean): Boolean {
        lastPredicate = value
        trace.observation.event("HELPER_PREDICATE_READ", this)
        predicateRead.complete(Unit)
        return value
    }
    fun beginCleanup() {
        cleanupStarted = true
        trace.observation.event("CLEANUP_STARTED", this)
        tokenRelease.complete(Unit); entryRelease.complete(Unit); bodyRelease.countDown()
    }
    fun releaseNormally() {
        check(!cleanupStarted) { "contract(D19):cleanup-is-not-normal-release" }
        entryRelease.complete(Unit); bodyRelease.countDown()
    }
}

/** m013's observer keeps raw recorder fields separate from the subject predicate. */
internal class S64cI40KBodyObservation(
    private val trace: KrxObligationTrace,
    private val recorder: SendRecorder,
    private val first: String,
    private val beforeCleanup: () -> Boolean
) {
    private var calls: S64cLinkedCalls? = null
    private var restore: (() -> Unit)? = null
    private var held: S64cLinkedCalls.ExchangeLink? = null
    private var entry: KrxObligationTrace.Entry? = null
    val original: KrxObligationTrace.Entry get() = checkNotNull(entry)
    val completion = CompletableDeferred<Boolean>()
    // Only an actual false row-barrier read permits normal release. A true read is
    // followed synchronously by the raw row observer, which rejects before release.
    val rowDecision = CompletableDeferred<Unit>()
    @Volatile private var otherAndReady = false
    @Volatile var rowFailure: Throwable? = null
        private set

    fun service(retrofit: retrofit2.Retrofit): com.jay.fxi.data.remote.AuthenticatedApiService {
        check(calls == null) { "precondition(D19):m013/service-once" }
        val linkedCalls = S64cLinkedCalls(retrofit.callFactory(), trace.observation,
            requireQueryTags = false, requireKrxIssue = true)
        calls = linkedCalls
        restore = linkedCalls.observe(recorder)
        val original = retrofit.create(com.jay.fxi.data.remote.AuthenticatedApiService::class.java)
        val linked = retrofit.newBuilder().callFactory(linkedCalls).build().create(S64cLinkedEndpoints::class.java)
        return object : com.jay.fxi.data.remote.AuthenticatedApiService by original {
            override suspend fun getTopicSnapshot(auth: com.jay.fxi.data.remote.AuthRequestTag,
                topic: String): retrofit2.Response<ResponseBody> {
                if (topic != TopicCatalogue.KRX_FUTURES) return original.getTopicSnapshot(auth, topic)
                val issue = checkNotNull(currentCoroutineContext()[S64cIssueLink]) {
                    "precondition(D19):m013/missing-original-issue-tag"
                }
                check(issue.trace === trace.observation) { "precondition(D19):m013/foreign-issue-tag" }
                return linked.topicSnapshot(auth, topic, issue)
            }
        }
    }
    suspend fun <T> withOriginalIssue(block: suspend () -> T): T {
        val job = checkNotNull(currentCoroutineContext()[Job])
        val original = trace.all().single { it.job === job }
        return trace.observation.withOriginalIssue(original.issue, original.job, block)
    }
    private fun join(exchange: SendRecorder.Exchange): S64cLinkedCalls.ExchangeLink {
        val matches = checkNotNull(calls).all().filter { it.exchange === exchange }
        check(matches.size == 1) { "precondition(D19):m013/original-exchange-count" }
        val joined = matches.single()
        val issue = checkNotNull(joined.callLink.issue)
        val retained = trace.all().filter { it.issue === issue.originalIssue && it.job === issue.originalLadderJob }
        check(issue.trace === trace.observation && retained.size == 1 &&
            joined.callLink.fetch == null && joined.ordinal == 1 &&
            joined.originalCall.request().tag(S64cCallLink::class.java) === joined.callLink &&
            joined.request.tag(S64cIssueLink::class.java) === issue) {
            "precondition(D19):m013/original-call-exchange-issue-job-identity"
        }
        return joined
    }
    fun bindHeld(exchange: SendRecorder.Exchange, original: KrxObligationTrace.Entry) {
        check(held == null && entry == null && beforeCleanup()) { "precondition(D19):m013/bind-once-before-cleanup" }
        val joined = join(exchange)
        check(joined.callLink.issue!!.originalIssue === original.issue &&
            joined.callLink.issue!!.originalLadderJob === original.job && original.job.isActive &&
            exchange.path == "/api/v2/topics/snapshot" && exchange.param("topic") == TopicCatalogue.KRX_FUTURES &&
            exchange.status == 200 && exchange.end != null && exchange.bodyEnd == null &&
            !joined.originalCall.isCanceled()) { "precondition(D19):m013/original-held-before-receipt" }
        held = joined; entry = original
        original.job.invokeOnCompletion { cause -> completion.complete(cause is kotlinx.coroutines.CancellationException) }
        trace.observation.event("M013_ORIGINAL_HELD_BOUND", exchange, original.job)
    }
    fun cancelRequested(exchange: SendRecorder.Exchange): Boolean {
        // Real physical Call state, never Job.isCancelled or a test-written flag.
        return join(exchange).originalCall.isCanceled()
    }
    fun heldExchange(): SendRecorder.Exchange = checkNotNull(held).exchange
    fun ready() {
        check(!otherAndReady && beforeCleanup() && heldExchange().bodyEnd == null &&
            cancelRequested(heldExchange())) { "precondition(D19):m013/other-AND-before-release" }
        otherAndReady = true
        trace.observation.event("M013_INDEPENDENT_OTHER_AND", original.issue, original.job)
        println("S64C-I40 m013 originalCall=cancelled originalJob=completed otherAND=1 rawK=OPEN cleanup=0")
    }
    fun rowFailed(failure: Throwable) {
        // Propagate the original cause before normal finish could wait on the held body.
        if (rowFailure == null) rowFailure = failure
        rowDecision.completeExceptionally(failure)
    }
    fun blockedAtRow() {
        // Later polls can race a legitimate release after the first false read.
        if (rowDecision.isCompleted) return
        check(otherAndReady && beforeCleanup() && heldExchange().bodyEnd == null) {
            "precondition(D19):m013/actual-row-blocked-before-release"
        }
        trace.observation.event("M013_ROW_BARRIER_BLOCKED", heldExchange(), original.job)
        rowDecision.complete(Unit)
    }
    fun afterRowBarrier() {
        check(otherAndReady && beforeCleanup()) { "precondition(D19):m013/row-before-cleanup" }
        val physical = recorder.all().filter { it.param("topic") == TopicCatalogue.KRX_FUTURES }
        check(physical.size == 1 && physical.single() === heldExchange()) {
            "precondition(D19):m013/raw-global-K-identity"
        }
        // Independent oracle: do not call physicalKBodyEnded/cancelRequested here.
        val ended = physical.all { it.bodyEnd != null }
        trace.observation.event("M013_RAW_ROW_BODY_OBSERVER", heldExchange(), original.job)
        println("S64C-I40 m013 rowBarrier=passed rawK=" + (if (ended) "ENDED" else "OPEN") + " cleanup=0")
        if (!ended) {
            val failure = AssertionError(first)
            rowFailed(failure)
            throw failure
        }
    }
    fun closeAfterHttp() {
        check(recorder.all().filter { it.zone == "api" }.all { it.bodyEnd != null }) {
            "precondition(D19):m013/restore-after-HTTP"
        }
        checkNotNull(restore).invoke()
        restore = null
    }
}
