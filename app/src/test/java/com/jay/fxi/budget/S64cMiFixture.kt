@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package com.jay.fxi.budget

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import com.jakewharton.retrofit2.converter.kotlinx.serialization.asConverterFactory
import com.jay.fxi.admission.ReleaseAdmissionInterceptor
import com.jay.fxi.budget.S64cAssembly.field
import com.jay.fxi.budget.S64cMiEvidence.*
import com.jay.fxi.budget.S64cMiEvidence.Kind.*
import com.jay.fxi.data.auth.AccessOrderSequence
import com.jay.fxi.data.auth.AuthFenceStream
import com.jay.fxi.data.auth.AuthIdentity
import com.jay.fxi.data.auth.AuthIdentityFence
import com.jay.fxi.data.auth.AuthTokenProvider
import com.jay.fxi.data.auth.AuthTokenSource
import com.jay.fxi.data.entitlements.ACCESS_EPOCH_STORE_NAME
import com.jay.fxi.data.entitlements.AuthAccessBinder
import com.jay.fxi.data.entitlements.AuthenticatedEntitlementsSource
import com.jay.fxi.data.entitlements.DataStoreAccessEpochStore
import com.jay.fxi.data.entitlements.EntitlementsSource
import com.jay.fxi.data.entitlements.EpochIdGenerator
import com.jay.fxi.data.entitlements.KrxBetaPac
import com.jay.fxi.data.entitlements.PremiumAccessCoordinator
import com.jay.fxi.data.entitlements.PremiumAccessState
import com.jay.fxi.data.entitlements.PremiumAccessTopicGrantIssuer
import com.jay.fxi.data.entitlements.ProbeJitter
import com.jay.fxi.data.entitlements.QueryOrigin
import com.jay.fxi.data.entitlements.RecheckClock
import com.jay.fxi.data.entitlements.RefreshIntent
import com.jay.fxi.data.entitlements.SnapshotTopicUseAuthority
import com.jay.fxi.data.entitlements.TopicAccessSnapshot
import com.jay.fxi.data.entitlements.TopicGrantIssuer
import com.jay.fxi.data.entitlements.TopicGrantResult
import com.jay.fxi.data.entitlements.UnimplementedScopePurger
import com.jay.fxi.data.entitlements.accessEpochCorruptionHandler
import com.jay.fxi.data.entitlements.krxBetaPac
import com.jay.fxi.data.local.FreeTabStore
import com.jay.fxi.data.remote.AuthSnapshotInterceptor
import com.jay.fxi.data.remote.AuthTokenTopicCommandCredentials
import com.jay.fxi.data.remote.AuthenticatedApiClient
import com.jay.fxi.data.remote.AuthenticatedTransport
import com.jay.fxi.data.remote.TopicBootstrapRetryFloor
import com.jay.fxi.data.remote.TopicCatalogue
import com.jay.fxi.data.remote.TopicCommandClock
import com.jay.fxi.data.remote.TopicFrameDecoder
import com.jay.fxi.data.remote.TopicGrantOrigin
import com.jay.fxi.data.remote.TopicGrantSink
import com.jay.fxi.data.remote.TopicRuntime
import com.jay.fxi.data.remote.TopicRuntimeFactory
import com.jay.fxi.data.remote.TopicSessionCoordinator
import com.jay.fxi.data.remote.TopicSessionFence
import com.jay.fxi.data.remote.TopicSnapshotBootstrapService
import com.jay.fxi.data.remote.TopicSnapshotOutcome
import com.jay.fxi.data.remote.TopicUseNetworkInterceptor
import com.jay.fxi.di.NetworkModule
import com.jay.fxi.domain.model.FreeTab
import java.io.File
import java.net.Proxy
import java.util.Collections
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asContextElement
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.datetime.Clock
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.logging.HttpLoggingInterceptor
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import retrofit2.Retrofit

/** F3a2. 설치가 끝난 실제 감사만 허용한다. 정상 창 종료 전 모든 외부 공급을 멈춘다. */
internal interface S64cMiSettlementPort {
    fun source(real: EntitlementsSource): EntitlementsSource
    fun earlyEffect(prefix: S64cMiEvidence, result: Verdict): Verdict?
    val issuerObserver: kotlinx.coroutines.ThreadContextElement<Boolean>
    fun pacClock(at: Long, job: Job?, frames: Array<StackTraceElement>)
    fun runtimeClock(at: Long, job: Job?, frames: Array<StackTraceElement>)
    fun install(f: S64cMiFixture)
    fun published(snapshot: TopicAccessSnapshot, job: Job?, frames: Array<StackTraceElement>)
    suspend fun baseline(f: S64cMiFixture): Base
    suspend fun bindOutstandingCauses(f: S64cMiFixture)
    suspend fun awaitFreshSettlement(f: S64cMiFixture): Settlement
    suspend fun quiesce(f: S64cMiFixture)
    fun review(): S64cMiAudit.Review
    fun counts(): Map<Kind, Int>
    fun restore()
}

/** stimulate은 ①에서 통지 전에, ②③에서 정상 release 뒤에 복귀한다. */
internal interface S64cMiScenario {
    val site: Site
    suspend fun install(f: S64cMiFixture)
    suspend fun beforeBase(f: S64cMiFixture)
    suspend fun stimulate(f: S64cMiFixture)
    suspend fun verifyBoundary(f: S64cMiFixture)
    fun cancelStack(f: S64cMiFixture, job: Job?, frames: Array<StackTraceElement>): List<String>
    fun delegated(f: S64cMiFixture, event: Event)
    fun counts(): Map<Kind, Int>
    fun releaseForCleanup(f: S64cMiFixture)
}

internal interface S64cMiWithdrawalPort : S64cMiScenario {
    suspend fun pull(real: suspend () -> TopicGrantResult): TopicGrantResult
    suspend fun lastTab(uid: String, real: suspend () -> FreeTab): FreeTab
    fun grant(read: S64cMiFixture.GrantRead)
    fun published(snapshot: TopicAccessSnapshot)
}

internal interface S64cMiQueuePort : S64cMiWithdrawalPort {
    val dispatcher: CoroutineDispatcher
    fun verifyControl(pins: S64cMiPins)
    fun shutdown()
}

internal interface S64cMiAdmissionPort : S64cMiScenario {
    fun live(value: AuthIdentityFence?, job: Job?, frames: Array<StackTraceElement>)
    fun authority(value: TopicAccessSnapshot, job: Job?, frames: Array<StackTraceElement>)
}

/** 한 fixture가 한 실행과 그 임시 epoch 디렉터리를 소유한다. 디렉터리 수명은 호출자에게 있다. */
internal class S64cMiFixture private constructor(
    private val root: File, val scenario: S64cMiScenario, val settlement: S64cMiSettlementPort,
    val pins: S64cMiPins, originNs: Long
) {
    companion object {
        fun create(root: File, scenario: S64cMiScenario, settlement: S64cMiSettlementPort): S64cMiFixture {
            val origin = System.nanoTime()
            try {
                val pins = S64cMiPins.load(scenario.site)
                S64cAssembly.requireNoGate()
                check(root.isDirectory && root.list()?.isEmpty() == true)
                pins.requireClass(scenario.javaClass)
                pins.requireClass(settlement.javaClass)
                check((scenario is S64cMiAdmissionPort) == (pins.site == Site.I1))
                check((scenario is S64cMiWithdrawalPort) == (pins.site != Site.I1))
                check((scenario is S64cMiQueuePort) == (pins.site == Site.I2))
                if (scenario is S64cMiQueuePort) {
                    check(scenario.dispatcher.javaClass === pins.type(pins.setting("dispatcher")))
                    scenario.verifyControl(pins)
                }
                return S64cMiFixture(root, scenario, settlement, pins, origin)
            } catch (t: Throwable) {
                val failure = IllegalStateException("UNVERIFIED/MI/start/" + t.javaClass.name)
                failure.stackTrace = t.stackTrace
                if (scenario is S64cMiQueuePort) try { scenario.shutdown() } catch (next: Throwable) {
                    failure.addSuppressed(IllegalStateException("MI/queue/" + next.javaClass.name)
                        .also { it.stackTrace = next.stackTrace })
                }
                throw failure
            }
        }
    }

    private val admission = scenario as? S64cMiAdmissionPort
    private val withdrawal = scenario as? S64cMiWithdrawalPort
    private val queue = scenario as? S64cMiQueuePort
    private val once = AtomicBoolean()
    val k = TopicCatalogue.KRX_FUTURES
    val general = TopicCatalogue.DESIRED - k
    val row = "B04-" + pins.site.name
    private val header = Header(pins.run, "OFFLINE_REVIEWED", if (pins.site == Site.I1) "NA" else "BODY_READ_ENTER",
        "IMPLEMENTED", pins.reviewed, general, k)
    val rec = S64cMiRecorder(pins.site, header, originNs, System::nanoTime)
    val audit = S64cMiAudit(rec)
    val sends = SendRecorder(rec::nowMillis)
    val m = S64cI2Measures(row, rec::nowMillis, sends, settlement::source)
    val peer = S64cI2Wire(rec::nowMillis, leaseSeconds = 240L)
    val sockets = S64cMiSockets(rec, peer)
    val commands = S64cMiCommands(this)
    val hooks = m.hooks()
    val orders = AccessOrderSequence()
    private val server = MockWebServer()
    private var serving = false
    private val main = Executors.newSingleThreadExecutor { work -> Thread(work, "mi-main") }.asCoroutineDispatcher()
    private var mainSet = false
    private val serial = ThreadLocal<Boolean>()
    private val dispatcher: CoroutineDispatcher = queue?.dispatcher ?: Dispatchers.Default.limitedParallelism(1)
    private val providerJob = SupervisorJob()
    val issuerJob = SupervisorJob()
    val runtimeJob = SupervisorJob()
    private val ioJob = SupervisorJob()
    val binderJob = SupervisorJob()
    private val jobs = listOf(binderJob, runtimeJob, issuerJob, ioJob, providerJob)
    internal val reportGate = S64cMiDump.ReportGate(); private val uncaught: CoroutineExceptionHandler = CoroutineExceptionHandler { _, t -> val entered = reportGate.enter(); var normal = false; try {
        noteFailure("coroutine", t)
        rec.problem("MI/coroutine", t); normal = true } finally { reportGate.exit(entered, normal) }
    }
    private lateinit var pac: KrxBetaPac
    val coordinator: PremiumAccessCoordinator get() = pac.coordinator
    lateinit var runtime: TopicRuntime
        private set
    val session: TopicSessionCoordinator get() = runtime.ownedSession
    lateinit var provider: AuthTokenProvider
        private set
    lateinit var uses: SnapshotTopicUseAuthority
        private set
    private var http: OkHttpClient? = null
    private var ws: OkHttpClient? = null
    private var detach: (() -> Unit)? = null
    private var scenarioStarted = false
    private var settlementStarted = false
    private var linked = false
    @Volatile var cleaning = false
        private set
    @Volatile private var closed = false
    private val callbacks = AtomicInteger()
    private val first = AtomicReference<Throwable?>()
    val failure: Throwable? get() = first.get()
    class Stop(val where: String, val ns: Long, val prefix: S64cMiEvidence, val attempts: Int,
        val state: Send, val reason: String?, val issues: List<String>)
    private val stopped = AtomicReference<Stop?>()
    val stop: Stop? get() = stopped.get()
    var reader: Verdict? = null
        private set
    private var phase = "entry"

    /** 외부 Throwable의 message, cause, suppression, 원 객체 문자열을 출력 경계로 전달하지 않는다. */
    internal fun noteFailure(where: String, t: Throwable) {
        val at = rec.nowNs()
        val safe = IllegalStateException("MI/" + where + "/" + t.javaClass.name)
        safe.stackTrace = t.stackTrace
        if (first.compareAndSet(null, safe)) {
            val captured = rec.prefix()
            val prefix = captured.copy(events = Collections.unmodifiableList(captured.events.takeWhile { it.ns < at }))
            stopped.set(Stop(where, at, prefix, commands.sendAttempts, commands.sendState,
                commands.stopReason, rec.problems()))
        } else first.get()?.addSuppressed(safe)
    }

    internal fun observe(where: String, action: () -> Unit) {
        callbacks.incrementAndGet()
        try {
            if (cleaning) return
            if (closed) rec.problem("MI/late")
            else action()
        } catch (t: Throwable) {
            noteFailure(where, t)
            rec.problem("MI/" + where, t)
        } finally { callbacks.decrementAndGet() }
    }

    fun requireSerial() { check(serial.get() == true) }
    suspend fun <T> onRuntime(block: () -> T): T = withContext(dispatcher + serial.asContextElement(true)) {
        block()
    }

    suspend fun await(ready: suspend () -> Boolean) {
        while (true) {
            healthy()
            if (ready()) return
            delay(10)
        }
    }

    private fun healthy() {
        check(failure == null && rec.problems().isEmpty() && hooks.miClockFailure == null && peer.failure == null)
        m.trace.assertHealthy()
    }

    private inner class Auth : AuthTokenSource, AuthFenceStream {
        @Volatile var identity = AuthIdentity("mi-fixture", 1L)
        @Volatile private var token = UUID.randomUUID().toString()
        val observers = CopyOnWriteArrayList<(AuthIdentityFence?) -> Unit>()
        override fun currentIdentity(): AuthIdentity = identity
        override suspend fun fetchToken(identity: AuthIdentity, forceRefresh: Boolean): String {
            if (forceRefresh) token = UUID.randomUUID().toString()
            return token
        }
        override fun observe(onFence: (AuthIdentityFence?) -> Unit) {
            observers += onFence
            val id = identity
            onFence(AuthIdentityFence(id.uid, id.authGeneration))
        }
    }
    private val auth = Auth()
    private val rotations = mutableListOf<AuthIdentityFence>()
    private val notifications = mutableListOf<AuthIdentityFence>()
    private val returns = mutableListOf<AuthIdentityFence>()
    private val selectedQuery = AtomicReference<S64cQueryStart?>()
    val bodyQuery: S64cQueryStart? get() = selectedQuery.get()
    private fun belongsToBinder(job: Job, root: Job = binderJob, depth: Int = 0): Boolean =
        depth < 6 && root.children.any { it === job || belongsToBinder(job, it, depth + 1) }

    @Volatile var base: Base? = null
        private set
    var t0: Event? = null
        private set

    /** ①은 POST 뒤 driver가 같은 fence를 통지한다. ②③은 전환과 통지를 한 호출에서 잇는다. */
    fun rotate() {
        requireSerial()
        check(rotations.isEmpty() && base != null && !cleaning)
        commands.active(commands.original)
        commands.observeRetirements()
        healthy()
        val old = auth.identity
        val next = old.copy(authGeneration = Math.addExact(old.authGeneration, 1L))
        val fence = AuthIdentityFence(next.uid, next.authGeneration)
        check(commands.original.fence.identity == AuthIdentityFence(old.uid, old.authGeneration))
        rotations += fence
        t0 = rec.point(T0, Fence(rec.uid(fence.uid), fence.authGeneration))
        auth.identity = next
        if (withdrawal != null) notifyCurrent()
    }

    private fun notifyCurrent() {
        val fence = rotations.single()
        check(notifications.isEmpty() && provider.currentIdentityFence() == fence)
        val callbacks = auth.observers.toList()
        check(callbacks.isNotEmpty())
        val fact = Fence(rec.uid(fence.uid), fence.authGeneration)
        notifications += fence
        rec.point(NOTIFY, fact)
        callbacks.forEach { it(fence) }
        rec.point(NOTIFIED, fact)
        returns += fence
    }

    private inner class LiveReader : () -> AuthIdentityFence? {
        override fun invoke(): AuthIdentityFence? {
            val frames = Thread.currentThread().stackTrace
            val value = provider.currentIdentityFence()
            if (admission != null) observe("live") { admission.live(value, S64cCurrentCoroutine.job(), frames) }
            return value
        }
    }

    private inner class SnapshotReader : () -> TopicAccessSnapshot {
        override fun invoke(): TopicAccessSnapshot {
            val frames = Thread.currentThread().stackTrace
            val value = coordinator.accessSnapshot
            if (admission != null) observe("authority") { admission.authority(value, S64cCurrentCoroutine.job(), frames) }
            return value
        }
    }

    private val tabs = object : FreeTabStore {
        @Volatile private var value = FreeTab.USD
        override suspend fun lastTab(uid: String): FreeTab {
            val gate = withdrawal ?: return value
            return gate.lastTab(uid) { value }
        }
        override suspend fun remember(uid: String, tab: FreeTab) { value = tab }
    }

    class GrantRead(val ns: Long, val allowed: Boolean?, val fence: TopicSessionFence?,
        val origin: TopicGrantOrigin?, val thread: Thread)
    val grants = CopyOnWriteArrayList<GrantRead>()
    val grantResults = CopyOnWriteArrayList<TopicGrantResult>()
    private fun rememberGrant(result: TopicGrantResult) = observe("grantResult") {
        requireSerial()
        grantResults += result
    }
    private val sink = object : TopicGrantSink {
        override fun setAccess(allowed: Boolean, fence: TopicSessionFence?, origin: TopicGrantOrigin) =
            record(allowed, fence, origin)
        override fun accessRevised() = record(null, null, null)
        private fun record(allowed: Boolean?, fence: TopicSessionFence?, origin: TopicGrantOrigin?) {
            observe("grant") {
                requireSerial()
                val read = GrantRead(rec.nowNs(), allowed, fence, origin, Thread.currentThread())
                grants += read
                withdrawal?.grant(read)
            }
        }
    }

    class Rest(val topic: String, val issue: Any, val job: Job, val epoch: Long, val enteredNs: Long) {
        @Volatile var outcome: TopicSnapshotOutcome? = null
        @Volatile var exitedNs: Long? = null
    }
    val rests = CopyOnWriteArrayList<Rest>()
    fun delivered(topic: String, epoch: Long) = rests.any { it.topic == topic && it.epoch == epoch &&
        it.outcome is TopicSnapshotOutcome.Delivered && it.exitedNs != null }

    /** 원 ladder 자체가 직렬 dispatcher에 있다. 여기서 suspend하거나 다른 Job으로 바꾸지 않는다. */
    private suspend fun issue(topic: String): Any? = try {
        requireSerial()
        val job = checkNotNull(currentCoroutineContext()[Job])
        val out = (field(session, "bootstrapsOut") as Map<*, *>).values.filterNotNull()
            .single { field(it, "job") === job }
        val epoch = field(session, "grantEpoch") as Long
        check(field(out, "topic") == topic && field(out, "grantEpoch") == epoch)
        if (topic != k) out else {
            check(field(session, "krxLadderJob") === job)
            val issues = field(session, "krxRestIssues") as Map<*, *>
            val entry = issues.entries.single { e ->
                val current = checkNotNull(e.value)
                field(current, "grantEpoch") == epoch && field(current, "topic") == topic &&
                    field(current, "requestId") == e.key && field(current, "owner") == field(session, "fence")
            }
            checkNotNull(entry.value)
        }
    } catch (t: Throwable) {
        noteFailure("issue", t)
        rec.problem("REST/issue", t)
        null
    }

    private fun installServer() {
        val listener = sockets.serverListener()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val url = request.requestUrl ?: return MockResponse().setResponseCode(400)
                return when (url.encodedPath) {
                    "/ws" -> MockResponse().withWebSocketUpgrade(listener)
                    "/api/entitlements" -> MockResponse().setBody("""{"krx_visible":true,"premium_active":true}""")
                    "/api/v2/topics/snapshot" -> url.queryParameter("topic")?.let { MockResponse().setBody(peer.frame(it)) }
                        ?: MockResponse().setResponseCode(400)
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        m.beforeBootstrap = ::issue
        m.bootstrapEvent = { topic, raw, outcome, job, exit ->
            observe("bootstrap") {
                val issue = checkNotNull(raw)
                if (outcome == null && !exit) {
                    check(rests.none { it.issue === issue })
                    rests += Rest(topic, issue, job, field(issue, "grantEpoch") as Long, rec.nowNs())
                } else {
                    val r = rests.single { it.topic == topic && it.issue === issue && it.job === job }
                    check(r.exitedNs == null)
                    if (exit) r.exitedNs = rec.nowNs() else {
                        check(r.outcome == null)
                        r.outcome = checkNotNull(outcome)
                    }
                }
            }
        }
        m.miBodyMode = { q ->
            val b = base
            when {
                b == null || cleaning -> S64cI2Measures.MiBodyMode.NONE
                q.pac !== coordinator || q.order <= b.order || q.origin != QueryOrigin.CALLER ||
                    q.intent != RefreshIntent.FORCE_PREMIUM -> S64cI2Measures.MiBodyMode.NONE
                !belongsToBinder(q.job) || !selectedQuery.compareAndSet(null, q) -> {
                    rec.problem("HOLD/origin")
                    S64cI2Measures.MiBodyMode.NONE
                }
                admission != null -> S64cI2Measures.MiBodyMode.OBSERVE
                else -> S64cI2Measures.MiBodyMode.HOLD
            }
        }
        serving = true
        server.start()
    }

    private suspend fun assemble() {
        Dispatchers.setMain(main)
        mainSet = true
        detach = audit.attach(m)
        scenarioStarted = true
        scenario.install(this)
        installServer()
        provider = AuthTokenProvider(auth, processScope = CoroutineScope(providerJob + Dispatchers.IO + uncaught),
            orders = orders)
        val json = NetworkModule.provideWireJson()
        val client = NetworkModule.provideProtectedOkHttpClient(
            AuthSnapshotInterceptor(provider), TopicUseNetworkInterceptor(provider)
        ).newBuilder().proxy(Proxy.NO_PROXY).apply {
            check(interceptors().first() is ReleaseAdmissionInterceptor)
            interceptors()[0] = ReleaseAdmissionInterceptor(admitted = { true })
            // 이 fixture의 복사본에서만 요청·응답 logger를 끈다.
            interceptors().indices.forEach { i ->
                if (interceptors()[i] is HttpLoggingInterceptor) interceptors()[i] = HttpLoggingInterceptor()
            }
        }.addNetworkInterceptor(sends.interceptor).build()
        http = client
        val retrofit = Retrofit.Builder().baseUrl(server.url("/")).client(client)
            .addConverterFactory(json.asConverterFactory("application/json".toMediaType())).build()
        val api = AuthenticatedApiClient(hooks.service(retrofit),
            AuthenticatedTransport(provider, admitted = { true }), json)
        linked = true
        val epochStore = DataStoreAccessEpochStore(
            PreferenceDataStoreFactory.create(
                corruptionHandler = accessEpochCorruptionHandler(EpochIdGenerator.Random),
                scope = CoroutineScope(ioJob + Dispatchers.IO + uncaught)
            ) { File(root, "$ACCESS_EPOCH_STORE_NAME.preferences_pb") }, EpochIdGenerator.Random
        )
        val purger = UnimplementedScopePurger()
        pac = krxBetaPac(
            source = hooks.source(AuthenticatedEntitlementsSource(api)), store = hooks.store(epochStore),
            userPurger = purger, capabilityPurger = purger,
            scope = hooks.scope(CoroutineScope(issuerJob + Dispatchers.Default + uncaught + settlement.issuerObserver)),
            clock = hooks.recheckClock(RecheckClock {
                val at = rec.nowMillis()
                observe("pacClock") {
                    settlement.pacClock(at, S64cCurrentCoroutine.job(), Thread.currentThread().stackTrace)
                }
                at
            }),
            jitter = hooks.jitter(ProbeJitter.None), liveFence = provider::currentIdentityFence, orders = orders
        )
        hooks.pacReady(coordinator)
        settlementStarted = true
        settlement.install(this)
        pac.check.observe { snapshot ->
            val frames = Thread.currentThread().stackTrace
            observe("publication") {
                check(pac.check.published.last() === snapshot && synchronized(m.published) { m.published.last() } === snapshot)
                settlement.published(snapshot, S64cCurrentCoroutine.job(), frames)
            }
            if (withdrawal != null) observe("userEnd") { withdrawal.published(snapshot) }
        }
        uses = SnapshotTopicUseAuthority(SnapshotReader())
        AuthAccessBinder(coordinator, hooks.scope(CoroutineScope(binderJob + Dispatchers.Default + uncaught)),
            fenceStream = auth, recoveryStream = provider).start()
        await { coordinator.state.value.state == PremiumAccessState.PremiumConfirmed }
        val initial = synchronized(m.queries) { m.queries.single() }
        check(initial.origin == QueryOrigin.CALLER && initial.intent == RefreshIntent.FORCE_PREMIUM)
        startRuntime(api, json)
    }

    private suspend fun startRuntime(api: AuthenticatedApiClient, json: Json) {
        val decoder = TopicFrameDecoder(json)
        val service = TopicSnapshotBootstrapService(api, TopicFrameDecoder(json), 10.seconds)
        val clock = hooks.miTopicClock(object : TopicCommandClock {
            override fun nowMillis() = rec.nowMillis()
            override suspend fun sleep(duration: Duration) {
                val job = currentCoroutineContext()[Job]
                observe("sleep") { commands.sleep(checkNotNull(job), duration) }
                delay(duration)
            }
        }) { at, job, frames ->
            commands.clock(at, job, frames)
            observe("runtimeClock") { settlement.runtimeClock(at, job, frames) }
        }
        val client = OkHttpClient.Builder().proxy(Proxy.NO_PROXY).addInterceptor(sends.interceptor).build()
        ws = client
        val recording = sockets.factory(client)
        val real = PremiumAccessTopicGrantIssuer(coordinator)
        val issuer = object : TopicGrantIssuer by real {
            override suspend fun topicGrantResult(): TopicGrantResult {
                val port = withdrawal ?: return real.topicGrantResult().also(::rememberGrant)
                var pulled: TopicGrantResult? = null
                val returned = port.pull {
                    real.topicGrantResult().also { result ->
                        observe("grantResult") {
                            requireSerial()
                            grantResults += result
                            check(pulled == null)
                            pulled = result
                        }
                    }
                }
                observe("grantResult") {
                    requireSerial()
                    check(returned === pulled)
                }
                return returned
            }
        }
        val factory = TopicRuntimeFactory(
            webSocketFactory = {
                commands.connect()
                recording
            },
            webSocketUrl = server.url("/ws").toString(),
            decode = { sockets.decode(decoder, it) },
            bootstrap = hooks.bootstrap { fence, topic, admitted -> service.bootstrap(fence, topic, admitted) },
            issuer = hooks.issuer(issuer), fences = auth, liveFence = LiveReader(), recoveries = provider,
            tabs = tabs, credentials = AuthTokenTopicCommandCredentials(provider), orders = orders,
            authority = uses, krxSendReader = uses, krxMemorySnapshot = { coordinator.accessSnapshot },
            clock = clock, newBootstrapFloor = { TopicBootstrapRetryFloor(it) { Clock.System.now() } },
            newScope = { hooks.scope(CoroutineScope(runtimeJob + dispatcher + serial.asContextElement(true) + uncaught)) },
            encode = { request -> commands.encode(json, request) },
            newRequestId = { UUID.randomUUID().toString() }, jitter = { 0.0 }
        )
        factory.installKrxDesiredProducer(pac.sharedSwitch)
        runtime = factory.create(extraGrantSink = sink)
        onRuntime {
            S64cAssembly.assertConnected(row, factory, session, coordinator, uses)
            commands.install()
            runtime.start()
            runtime.setOnline(true)
            runtime.setForeground(true)
        }
    }

    private suspend fun <T> until(end: Long, block: suspend () -> T): T {
        val remaining = end - rec.nowNs()
        check(remaining > 0L)
        val value = withTimeout((remaining + 999_999L) / 1_000_000L) { block() }
        check(rec.nowNs() < end)
        return value
    }

    private suspend fun drive() {
        until(90_000_000_000L) {
            phase = "assemble"
            assemble()
            phase = "first"
            commands.bindOriginal()
            phase = "renewal"
            commands.bindRenewal()
            // 마지막 snapshot과 경합하는 기존 수신을 먼저 흘려보낸다. 정숙 자체를 종료 증명으로 쓰지 않는다.
            val heldAt = rec.nowNs()
            await { rec.nowNs() - maxOf(heldAt, commands.decoded.lastOrNull()?.ns ?: 0L) >= 300_000_000L }
            phase = "base"
            scenario.beforeBase(this@S64cMiFixture)
            val b = settlement.baseline(this@S64cMiFixture)
            onRuntime {
                commands.active(commands.original)
                commands.observeRetirements()
                check(b.fenceRef == rec.ref(commands.original.fence) && b.binding.fence == commands.original.origin.fence)
                // 같은 값의 재전달에서 T는 최초 fence를, TGD는 마지막 fence를 보유한다.
                // 위의 원 live 검증은 유지하고 철회가 돌려줄 바로 그 객체만 BASE에 결속한다.
                val bound = if (withdrawal == null) b else {
                    val last = grants.last { it.allowed != null }
                    val delivered = field(checkNotNull(field(runtime, "deliverer")), "delivered") as TopicSessionFence
                    check(last.allowed == true && last.origin == TopicGrantOrigin.NewContext &&
                        last.fence === delivered && delivered == commands.original.fence)
                    b.copy(fenceRef = rec.ref(delivered))
                }
                healthy()
                audit.begin(bound)
                base = bound
            }
        }
        healthy()
        phase = "stimulus"
        scenario.stimulate(this)
        phase = "command"
        if (admission != null) {
            until(commands.renewal.ackByNs) {
                commands.readCommandEnd()
                scenario.verifyBoundary(this@S64cMiFixture)
            }
            notifyCurrent()
        } else {
            scenario.verifyBoundary(this)
            commands.readCommandEnd()
        }
        val anchor = if (admission != null) NOTIFY else SIGNAL
        val from = rec.prefix().events.single { it.kind == anchor }.ns
        until(Math.addExact(from, 55_000_000_000L)) {
            phase = "settlement"
            settlement.bindOutstandingCauses(this@S64cMiFixture)
            val settled = settlement.awaitFreshSettlement(this@S64cMiFixture)
            phase = "audit"
            settlement.quiesce(this@S64cMiFixture)
            settlement.bindOutstandingCauses(this@S64cMiFixture)
            onRuntime {
                commands.observeRetirements()
                healthy()
                check(m.bodies().single().query === checkNotNull(bodyQuery))
                val proof = settlement.review()
                check(proof.linesAndCalls && proof.noOtherResult && proof.ledgersAndContest &&
                    proof.allTimers && proof.allDelegates && proof.allResources)
                audit.review(proof)
                audit.driverCounts(mapOf(T0 to rotations.size, NOTIFY to notifications.size, NOTIFIED to returns.size))
                audit.driverCounts(commands.counts())
                audit.driverCounts(scenario.counts())
                audit.driverCounts(settlement.counts())
                commands.checkWindow(rec.nowNs())
                closed = true
                check(callbacks.get() == 0)
                audit.finish(settled, sockets)
                commands.recordAuditEnd()
                healthy()
            }
        }
    }

    /** 실행 중 원 판독과 driver의 최초 실패를 별도 보존한다. 실패 시 정상 종료 사건을 보충하지 않는다. */
    suspend fun execute(): Verdict {
        check(once.compareAndSet(false, true))
        var normal = false
        val cleanup = S64cAssembly.Cleanup()
        try {
            until(155_000_000_000L) { drive() }
            normal = true
        } catch (t: Throwable) {
            noteFailure(phase, t)
        } finally {
            withContext(NonCancellable) {
                val end = minOf(165_000_000_000L, rec.nowNs() + 10_000_000_000L)
                cleaning = true
                cleanup.attempt { sockets.beginCleanup() }
                cleanup.attempt { audit.beginCleanup() }
                cleanup.attempt { m.releaseAll(cleanup = true) }
                cleanup.attempt { if (scenarioStarted) scenario.releaseForCleanup(this@S64cMiFixture) }
                cleanup.attempt { if (::runtime.isInitialized) runtime.stop() }
                jobs.forEach { job -> cleanup.attempt { job.cancel() } }
                jobs.forEach { job -> cleanup.attempt { until(end) { job.join() } } }
                cleanup.attempt { m.releaseAll(cleanup = true) }
                cleanup.attempt {
                    until(end) {
                        while (sends.all().any { it.zone == "api" && it.bodyEnd == null }) delay(10)
                    }
                }
                cleanup.attempt { if (::runtime.isInitialized && runtimeJob.isCompleted) commands.restore() }
                cleanup.attempt {
                    if (::pac.isInitialized) check(coordinator.onAccessPublishedForTest === pac.check)
                }
                cleanup.attempt { if (::pac.isInitialized) pac.check.assertHeld() }
                cleanup.attempt { if (linked) m.audit() }
                cleanup.attempt { if (settlementStarted) settlement.restore() }
                cleanup.attempt { m.restorePublications() }
                cleanup.attempt { m.restore() }
                cleanup.attempt { detach?.invoke() }
                for (client in listOfNotNull(ws, http)) {
                    cleanup.attempt { client.dispatcher.cancelAll() }
                    cleanup.attempt { client.connectionPool.evictAll() }
                    cleanup.attempt { client.dispatcher.executorService.shutdownNow() }
                }
                cleanup.attempt { if (serving) server.shutdown() }
                cleanup.attempt { if (mainSet) Dispatchers.resetMain() }
                cleanup.attempt { main.close() }
                cleanup.attempt { queue?.shutdown() }
                cleanup.attempt { S64cAssembly.requireNoGate() }
                cleanup.attempt { check(rec.nowNs() < end && callbacks.get() == 0) }
                val failed = cleanup.first
                if (failed != null) {
                    noteFailure("cleanup", failed)
                    failed.suppressed.forEach { noteFailure("cleanup", it) }
                }
                rec.point(if (failed == null) CLEANED else CLEANUP_THROW)
            }
        }
        if (hooks.miClockFailure != null) rec.problem("TIME/clock")
        if (rec.nowNs() >= 165_000_000_000L) rec.problem("TIME/method")
        reader = rec.also { S64cMiDump.stage(this, "reader", "enter", null) }.prefix().read()
        // 자극 전 설치 실패는 coverage 결측이다. 자극 이후에는 실제 접두의 첫 책임을 유지한다.
        val beforeSeal = rec.also { S64cMiDump.stage(this, "beforeSeal", "enter", null) }.problems().also { S64cMiDump.stage(this, "beforeSeal", "done", it) }
        rec.seal((if (t0 != null) header else header.copy(audit2_3 = "INCOMPLETE")).also { S64cMiDump.stage(this, "seal", "enter", null) }).also { S64cMiDump.stage(this, "seal", "done", null) }
        val result = rec.also { S64cMiDump.stage(this, "sealed", "enter", null) }.verdict().also { S64cMiDump.stage(this, "sealed", "done", it) }
        // 정상 종료가 불가능했던 경우에도 최초 중단 전에 확정된 판정을 보존한다.
        val firstStop = stop
        if (!normal && result.status == Status.UNVERIFIED && beforeSeal.isEmpty() &&
            rec.problems().all { it.startsWith("RECORD/unbound:") } &&
            hooks.miClockFailure == null && settlementStarted && firstStop != null && firstStop.issues.isEmpty()) {
            try {
                val prefix = firstStop.prefix
                val prior = prefix.also { S64cMiDump.stage(this, "prefixRead", "enter", null) }.read().also { S64cMiDump.stage(this, "prefixRead", "done", it) }
                if (prior.status == Status.FAIL) {
                    return result.copy(status = prior.status, duty = prior.duty, code = prior.code,
                        seq = prior.seq, current = prior.current)
                }
                settlement.earlyEffect(prefix, result.also { S64cMiDump.stage(this, "earlyEffect", "enter", null) }).also { S64cMiDump.stage(this, "earlyEffect", "done", it) }?.let {
                    check(it.status == Status.FAIL && it.duty == "EFFECT" && it.seq != null)
                    return it
                }
            } catch (t: Throwable) {
                noteFailure("earlyEffect", t)
            }
        }
        if (!normal && result.status != Status.FAIL && rec.problems().isEmpty()) {
            return result.copy(status = Status.UNVERIFIED, duty = "MI", code = "MI/" + phase, current = null)
        }
        return result
    }
}
