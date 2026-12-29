package com.jay.fxi

import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import com.jay.fxi.data.alerts.*
import com.jay.fxi.data.auth.AuthIdentityFence
import com.jay.fxi.data.entitlements.*
import com.jay.fxi.data.remote.TopicGrantToken
import com.jay.fxi.data.remote.TopicSessionFence
import com.jay.fxi.data.repository.AuthBoundResult
import com.jay.fxi.domain.model.*
import com.jay.fxi.service.*
import javax.inject.Provider
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.MutableStateFlow
import com.jay.fxi.data.remote.AuthSnapshotInterceptor
import com.jay.fxi.data.remote.AuthenticatedApiClient
import com.jay.fxi.data.remote.AuthenticatedApiService
import com.jay.fxi.data.remote.AuthenticatedTransport
import com.jay.fxi.data.repository.AlertRepository
import com.jay.fxi.di.NetworkModule
import com.jakewharton.retrofit2.converter.kotlinx.serialization.asConverterFactory
import kotlinx.serialization.encodeToString
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody.Companion.toResponseBody
import kotlinx.datetime.Instant
import org.junit.Assert.*
import org.junit.Test
import android.app.Activity
import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.UiDevice
import com.google.firebase.messaging.RemoteMessage
import com.jay.fxi.admission.DeletionGate
import com.jay.fxi.data.auth.AuthTokenProvider
import com.jay.fxi.data.local.FreeTabStore
import com.jay.fxi.subscription.SubscriptionManager
import com.jay.fxi.ui.premium.PremiumTopicConsumer
import dagger.hilt.android.EntryPointAccessors
import java.io.ByteArrayOutputStream
import java.util.concurrent.Callable
import java.util.concurrent.FutureTask
import java.util.concurrent.atomic.AtomicInteger
import kotlin.jvm.internal.CallableReference
import org.junit.After
import org.junit.Assume.assumeTrue
import org.junit.Before

abstract class K3bTapActivityFixture {
    internal open val enabled = false
    internal open fun registry(r: JourneyOwners) = AlertFamilyRefresherRegistry(r.families, { r.lifecycle },
        { action -> android.os.Handler(android.os.Looper.getMainLooper()).post(action); Unit },
        r.premium, { r.identity }, r.scope, captureSourceUse = r.access::acquire)
    internal var lastInbound: Intent? = null
    internal var recordRawArrival = false
    internal var rawArrival: Intent? = null
    internal val slots = mutableListOf<String>()
    internal val ordinary = mutableListOf<String>()
    internal var registryReads = 0
    internal val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    internal val app get() = instrumentation.targetContext.applicationContext as FXiApplication
    internal val gate get() = app.deletionGate
    internal val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    internal lateinit var owners: JourneyOwners
    internal lateinit var tokens: AuthTokenProvider
    internal lateinit var tabs: FreeTabStore
    internal lateinit var consumer: PremiumTopicConsumer
    internal val switch by lazy { KrxContestSwitch(enabled) }
    internal val selected = AtomicInteger()
    internal val writes = AtomicInteger()
    internal val createdNotifications = mutableListOf<Int>()
    internal val cleanup = ArrayDeque<() -> Unit>()
    internal var current: MainActivity? = null
    internal var resumes = 0
    internal var newIntents = 0
    internal var intakes = 0
    internal var rootSelections = 0
    internal var readsOfBus = 0
    internal var readsAtRoot = 0
    internal var atRoot: (() -> Unit)? = null
    internal var savedTab: FreeTab? = null
    internal fun <T> main(block: () -> T): T {
        val task = FutureTask(Callable { block() })
        instrumentation.runOnMainSync(task)
        return task.get()
    }
    internal fun until(message: String, condition: () -> Boolean) {
        val end = SystemClock.elapsedRealtime() + 10_000
        while (!condition()) {
            check(SystemClock.elapsedRealtime() < end) { message }
            instrumentation.waitForIdleSync()
            SystemClock.sleep(20)
        }
    }
    internal val callbacks = object : Application.ActivityLifecycleCallbacks {
        override fun onActivityPreCreated(activity: Activity, state: Bundle?) {
            if (activity is MainActivity) {
                current = activity
                if (enabled && state != null) {
                    // Hilt registered its listener in the constructor. Set the test switch before onCreate restores the slot.
                    activity.addOnContextAvailableListener { activity.krxContestSwitch = switch }
                }
                if (recordRawArrival) rawArrival = Intent(activity.intent)
            }
        }
        override fun onActivityCreated(activity: Activity, state: Bundle?) {
            if (activity !is MainActivity) return
            lastInbound = activity.intent
            activity.addOnNewIntentListener {
                lastInbound = it
                if (recordRawArrival) rawArrival = Intent(it)
                newIntents++
            }
            scope.launch(Dispatchers.Main.immediate) {
                activity.pendingAlertEvent.collect { event -> if (event != null) slots += event.javaClass.simpleName }
            }.also { job -> activity.lifecycle.addObserver(object : androidx.lifecycle.DefaultLifecycleObserver {
                override fun onDestroy(owner: LifecycleOwner) { job.cancel() }
            }) }
        }
        override fun onActivityResumed(activity: Activity) { if (activity is MainActivity) resumes++ }
        override fun onActivityDestroyed(activity: Activity) { if (current === activity) current = null }
        override fun onActivityStarted(activity: Activity) {}
        override fun onActivityPaused(activity: Activity) {}
        override fun onActivityStopped(activity: Activity) {}
        override fun onActivitySaveInstanceState(activity: Activity, state: Bundle) {}
    }

    internal fun start(fields: Map<String, String> = emptyMap()) {
        val intent = Intent(app, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        fields.forEach { (key, value) -> intent.putExtra(key, value) }
        app.startActivity(intent)
    }

    internal fun install(activity: MainActivity) {
        activity.krxContestSwitch = switch
        activity.alertEventBusProvider = Provider { readsOfBus++; owners.bus }
        activity.tokens = Provider { tokens }
        activity.alertFamiliesProvider = Provider { registryReads++; owners.registry }
    }

    @Before open fun prepare() {
        assumeTrue(BuildConfig.BUILD_TYPE == "e5dJourney" && Build.VERSION.SDK_INT >= 29)
        val type = Class.forName("com.jay.fxi.e5djourney.E5dJourneyEntryPoint")
        val graph = EntryPointAccessors.fromApplication(app, type)
        val identity = type.getMethod("identity").invoke(graph)
        identity.javaClass.getMethod("signIn").invoke(identity)
        val server = type.getMethod("server").invoke(graph)
        server.javaClass.getMethod("answer", Boolean::class.javaPrimitiveType).invoke(server, true)
        tokens = type.getMethod("tokens").invoke(graph) as AuthTokenProvider
        val subscriptions = type.getMethod("subscriptionManager").invoke(graph) as SubscriptionManager
        app.registerActivityLifecycleCallbacks(callbacks)
        cleanup.addFirst { app.unregisterActivityLifecycleCallbacks(callbacks) }
        start()
        until("normal admitted activity") { main { current != null && gate.capture() != null } }
        main { subscriptions.onLocalPremiumSignal() }
        until("journey fixture reached the premium tabs") {
            main { runCatching { app.topicRuntimeOwner.get().consumer.currentState().ui.owner }.getOrNull() != null }
        }
        main {
            consumer = app.topicRuntimeOwner.get().consumer
            val process = object : LifecycleOwner { override val lifecycle = LifecycleRegistry.createUnsafe(this) }
            process.lifecycle.currentState = Lifecycle.State.STARTED
            owners = JourneyOwners(scope, checkNotNull(tokens.currentIdentityFence()), SystemClock::elapsedRealtime, process.lifecycle, enabled, tokens)
            owners.registry = registry(owners)
            owners.registry.start()
            scope.launch(Dispatchers.Main.immediate) {
                owners.bus.events.collect { event -> if (event !is AlertEvent.PendingTap) ordinary += event.toString() }
            }
            install(checkNotNull(current))
            val previous = gate.observe
            gate.observe = { point ->
                previous?.invoke(point)
                when (point) {
                    "tap-received" -> { install(checkNotNull(current)) }
                    "root-content" -> { install(checkNotNull(current)); readsAtRoot = readsOfBus; atRoot?.invoke() }
                    "tap-intake" -> intakes++
                    "normal-root" -> rootSelections++
                }
            }
            cleanup.addFirst { gate.observe = previous }
            installTabCounters()
        }
        until("no-tap lifecycle loads settled") { main { owners.reads.size == 3 && owners.inFlight == 0 && owners.bank.state.value.settings != null &&
            owners.source.state.value.settings != null && owners.comparison.state.value.adopted != null } }
        savedTab = runBlocking { tabs.lastTab(owners.identity.uid) }
    }

    /** Both counters wrap the actual delegates used by the process consumer and focus provider. */
    @Suppress("UNCHECKED_CAST")
    internal fun installTabCounters() {
        val select = consumer.javaClass.getDeclaredField("selectTab").apply { isAccessible = true }
        val original = select.get(consumer) as (AuthIdentityFence, FreeTab) -> Unit
        val runtime = (original as CallableReference).boundReceiver
        val focus = runtime.javaClass.getDeclaredField("focusProvider").apply { isAccessible = true }.get(runtime)
        val store = focus.javaClass.getDeclaredField("tabs").apply { isAccessible = true }
        tabs = store.get(focus) as FreeTabStore
        val tracedSelect: (AuthIdentityFence, FreeTab) -> Unit = { identity, tab -> selected.incrementAndGet(); original(identity, tab) }
        select.set(consumer, tracedSelect)
        cleanup.addFirst { select.set(consumer, original) }
        store.set(focus, object : FreeTabStore by tabs {
            override suspend fun remember(uid: String, tab: FreeTab) {
                writes.incrementAndGet()
                tabs.remember(uid, tab)
            }
        })
        cleanup.addFirst { store.set(focus, tabs) }
    }

    internal fun choose(tab: FreeTab) {
        if (main { consumer.currentState().ui.selectedTab == tab } && runBlocking { tabs.lastTab(owners.identity.uid) } == tab) return
        main { consumer.onUserTabSelected(checkNotNull(consumer.currentState().ui.owner), tab) }
        until("screen and user store reached $tab") {
            main { consumer.currentState().ui.selectedTab == tab } && runBlocking { tabs.lastTab(owners.identity.uid) } == tab
        }
    }

    internal fun closeActivity() {
        main { current?.finish() }
        until("activity finished") { main { current == null } }
    }

    internal fun bannerIds() = app.getSystemService(NotificationManager::class.java).activeNotifications.map { it.id }.toSet()

    /** Execute the production notification builder and obtain the PendingIntent actually posted to Android. */
    internal fun posted(fields: Map<String, String>): android.app.PendingIntent {
        val manager = app.getSystemService(NotificationManager::class.java)
        // Android applies notify() and cancel() asynchronously, and from the fourth ungrouped banner it adds its own
        // group summary later. Keep at most one app banner and wait for each change to land.
        main { manager.cancelAll() }
        until("previous banners cleared") { bannerIds().isEmpty() }
        main {
            manager.createNotificationChannel(NotificationChannel(FXiMessagingService.CHANNEL_RATE_ALERTS, "Rate alerts",
                NotificationManager.IMPORTANCE_HIGH))
            val service = FXiMessagingService()
            ContextWrapper::class.java.getDeclaredMethod("attachBaseContext", Context::class.java).apply { isAccessible = true }.invoke(service, app)
            service.krxContestSwitch = switch
            service.tokens = Provider { tokens }
            val permit = checkNotNull(gate.capture())
            val message = RemoteMessage.Builder("journey").setData(fields).build()
            service.showAlertNotification(FXiMessagingService.ReceivedAlert(message, permit, owners.identity),
                fields.getValue("type"), { true }, permit)
        }
        until("posted banner is active") { bannerIds().isNotEmpty() }
        return main {
            val posted = manager.activeNotifications.single()
            createdNotifications += posted.id
            checkNotNull(posted.notification.contentIntent)
        }
    }

    @After fun release() {
        if (cleanup.isEmpty()) return
        try {
            main {
                if (gate.state.value.destination == DeletionGate.Destination.Reading && atRoot != null) gate.restored(DeletionSnapshot.Empty)
                atRoot = null
                if (::owners.isInitialized) owners.beforeRead = {}
                current?.finish()
                scope.cancel()
            }
        } finally {
            main {
                while (cleanup.isNotEmpty()) cleanup.removeFirst().invoke()
                val manager = app.getSystemService(NotificationManager::class.java)
                createdNotifications.forEach { manager.cancel(it) }
            }
            savedTab?.let { runBlocking { tabs.remember(owners.identity.uid, it) } }
        }
    }
}

internal class JourneyOwners(
    val scope: CoroutineScope,
    val identity: AuthIdentityFence,
    val now: () -> Long,
    val lifecycle: Lifecycle,
    val enabled: Boolean, tokens: AuthTokenProvider
) {
    val binding = EntitlementsIdentity(identity.uid, identity.authGeneration)
    val record = AccessFence(identity.uid, "user-epoch", "capability-epoch")
    val fence = TopicSessionFence(identity, "user-epoch", TopicGrantToken(7L))
    val granted = TopicAccessSnapshot.INITIAL.copy(revision = 1L, krxPermitSeq = 1L,
        facts = TopicAccessFacts.NONE.copy(token = fence.grant, binding = binding, recordFence = record,
            issuedFor = TopicGrantContext(binding, record, 1L), tokenStanding = true,
            userBlocks = emptySet(), capabilityBlocks = emptySet()))
    var snapshot = granted
    val authority = SnapshotTopicUseAuthority { snapshot }
    val premium = MutableStateFlow(OwnedPremiumAccess(identity.uid, identity.authGeneration, PremiumAccessState.PremiumConfirmed))
    val revisions = MutableStateFlow(1L)
    val access = AlertSettingsAccess({ identity }, { fence }, authority, { premium.value }, { true }, { true },
        authority, KrxContestSwitch(enabled))
    val floor = AlertRateLimitFloor(now)
    var admitBus: () -> Boolean = { true }
    val bus = AlertEventBus(PendingAlertTapOwner(), enabled, { admitBus() }, { snapshot }, { identity }, revisions, scope = scope)
    val reads = java.util.concurrent.CopyOnWriteArrayList<String>()
    val wire = java.util.concurrent.CopyOnWriteArrayList<String>()
    var inFlight = 0
    var beforeRead: (String) -> Unit = {}
    private val stamp = Instant.fromEpochMilliseconds(1L)
    private val bankRows = listOf(AlertSetting(7, identity.uid, "kb", "usd-krw", AlertCondition.ABOVE,
        1400.0, true, false, stamp, stamp, null, null))
    private val sourceRows = listOf("upbit", "bithumb", "coinone", "korbit", "gopax", "krx").mapIndexed { index, source ->
        SourceAlertSetting(7 + index, identity.uid, source, if (source == "krx") "usd-krw-futures" else "usdt-krw",
            AlertCondition.ABOVE, 1400.0, true, false, null, stamp, stamp, null)
    }
    private val comparisons = listOf(
        ComparisonAlertSetting(7, identity.uid, "usd", "kb", "usd-krw", "hana", "usd-krw", "absolute",
            "gte", 1.0, true, false, null, null, stamp, stamp),
        ComparisonAlertSetting(8, identity.uid, "tether", "upbit", "usdt-krw", "kb", "usd-krw", "signed",
            "gte", 1.0, true, false, null, null, stamp, stamp)
    ).let { rows -> if (!enabled) rows else rows + listOf(   // S10-47: the 달러선물 rows, 하나↔달러선물 and 업비트−달러선물
        rows[0].copy(id = 12, leftSource = "krx", leftAsset = "usd-krw-futures"),
        rows[1].copy(id = 13, rightSource = "krx", rightAsset = "usd-krw-futures")) }
    private val json = NetworkModule.provideWireJson()
    private val http = okhttp3.OkHttpClient.Builder().addInterceptor(AuthSnapshotInterceptor(tokens)).addInterceptor { chain ->
        val request = chain.request()
        val url = request.url
        val query = url.encodedQuery?.let { "?$it" }.orEmpty()
        check(request.method == "GET")
        val (family, key, rows) = when (url.encodedPath) {
            "/api/notification-settings" -> Triple("bank", "settings", json.encodeToString(bankRows))
            "/api/source-notification-settings" -> Triple("source$query", "settings",
                json.encodeToString(if (query.isEmpty()) sourceRows else sourceRows.filter { it.asset == url.queryParameter("asset") }))
            "/api/comparison-alerts" -> Triple("comparison", "alerts", json.encodeToString(comparisons))
            else -> error("Unexpected settings path ${url.encodedPath}")
        }
        wire += "GET ${url.encodedPath}$query"
        reads += family
        val count = kotlinx.serialization.json.Json.parseToJsonElement(rows).let { it as kotlinx.serialization.json.JsonArray }.size
        val body = """{"$key":$rows,"total_count":$count}"""
        okhttp3.Response.Builder().request(request).code(200).message("OK").protocol(okhttp3.Protocol.HTTP_1_1)
            .body(body.toResponseBody("application/json".toMediaType())).build()
    }.build()
    private val retrofit = retrofit2.Retrofit.Builder().baseUrl("http://localhost/").client(http)
        .addConverterFactory(json.asConverterFactory("application/json".toMediaType())).build()
    private val repository = AlertRepository(AuthenticatedApiClient(retrofit.create(AuthenticatedApiService::class.java),
        AuthenticatedTransport(tokens, admitted = { true }), json))

    private suspend fun <T> read(family: String, request: suspend () -> AuthBoundResult<List<T>>): AuthBoundResult<List<T>> {
        inFlight++
        return try { beforeRead(family); request() } finally { inFlight-- }
    }

    val bank = BankAlertSettingsOwner({ who, guard -> read("bank") { repository.getSettings(who, guard) } }, access, floor, AlertRetryPolicy(),
        now, { 0.0 }, scope, { delay(it) }, premium, revisions, MutableStateFlow(false),
        { _, _, _, _ -> error("toggle") }, { _, _, _ -> error("delete") }, { _, _, _ -> error("create") },
        { _, _, _, _ -> error("edit") })
    val source = SourceAlertSettingsOwner({ who, guard -> read("source") { repository.getSourceSettings(who, SourceAlertRowPolicy.SETTINGS_ASSET, guard) } },
        access, floor, AlertRetryPolicy(), now, { 0.0 }, scope, { delay(it) }, premium, revisions,
        { _, _, _ -> error("create") }, { _, _, _, _ -> error("edit") }, { _, _, _ -> error("delete") },
        getAllSettings = { who, guard -> read("source") { repository.getSourceSettings(who, null, guard) } })
    val comparison = ComparisonAlertSettingsOwner({ use, guard -> read("comparison") { repository.getComparisonAlerts(use.identity, useAdmitted = guard) } },
        access, { identity }, premium, revisions, scope, { delay(it) }, { 0.0 }, post = { _, _, _ -> error("create") },
        put = { _, _, _, _ -> error("edit") }, remove = { _, _, _ -> error("delete") })
    var resolves = 0
    var failures = 0
    val families: List<() -> AlertLifecycleAdapter> = listOf({ bank }, { source }, { comparison })
    lateinit var registry: AlertFamilyRefresherRegistry

    fun marked(endpoint: String, id: Int): Boolean = when (endpoint.substringBefore('?')) {
        "bank" -> bank.state.value.settings.orEmpty().any { it.id == id && it.triggered && !it.isEnabled }
        "source" -> source.state.value.settings.orEmpty().any { it.id == id && it.triggered && !it.isEnabled }
        else -> comparison.state.value.adopted?.rows.orEmpty().any { it.id == id && it.triggered && !it.isEnabled }
    }

    fun futuresComparison(kimchi: Boolean): Map<String, String> = fields("comparison_alert", if (kimchi) "13" else "12") + if (kimchi)
        mapOf("tab" to "tether", "diff_type" to "signed", "left_source" to "upbit", "left_asset" to "usdt-krw",
            "right_source" to "krx", "right_asset" to "usd-krw-futures")
        else mapOf("right_source" to "krx", "right_asset" to "usd-krw-futures")

    fun fields(type: String, id: String = "7") = mutableMapOf("type" to type, "setting_id" to id, "is_repeat" to "false").apply {
        when (type) {
            "source_rate_alert" -> putAll(mapOf("source" to "upbit", "asset" to "usdt-krw"))
            "comparison_alert" -> putAll(mapOf("tab" to "usd", "diff_type" to "absolute", "left_source" to "hana",
                "left_asset" to "usd-krw", "right_source" to "kb", "right_asset" to "usd-krw"))
        }
    }
}

/** This file also compiles against the S10-37 parent. Supply its output directory as k3bParent on the candidate run. */
class K3bOffAlertTapJourneyTest : K3bTapActivityFixture() {
    @Test fun parentAndCandidateOffHaveIdenticalNativeEffectsAndWindow() {
        val candidate = AlertEventBus::class.java.declaredMethods.any { method ->
            method.name.substringBefore('$') == "registerPendingTapConsumer" && method.parameterTypes.singleOrNull() == Set::class.java
        }
        val external = checkNotNull(app.getExternalFilesDir(null))
        val root = java.io.File(external, if (candidate) "k3b-off-candidate" else "k3b-off-parent").apply { mkdirs() }
        val reference = if (candidate) {
            val path = InstrumentationRegistry.getArguments().getString("k3bParent")
            (path?.let { java.io.File(it) } ?: java.io.File(external, "k3b-off-parent")).also {
                check(it.isDirectory && it.canonicalFile != root.canonicalFile) { "Fresh S10-37 parent traces required: $it" }
            }
        } else null
        val cases = listOf("control" to emptyMap(), "bank" to owners.fields("rate_alert"),
            "tether" to owners.fields("source_rate_alert"), "comparison" to owners.fields("comparison_alert"),
            "futures" to (owners.fields("source_rate_alert", "12") + mapOf("source" to "krx", "asset" to "usd-krw-futures")))
        for (cold in listOf(false, true)) for (appPosted in listOf(false, true)) for ((label, data) in cases) {
            if (appPosted && data.isEmpty()) continue
            if (main { current == null }) start()
            until("premium ready") { main { current != null && consumer.currentState().ui.owner != null } }
            val tab = if (cold) FreeTab.EUR else FreeTab.JPY
            choose(tab)
            if (cold) closeActivity()
            val input = if (data.isEmpty()) data else data + ("other" to "kept")
            val notice = if (appPosted) posted(input) else null
            val beforeNotices = bannerIds()
            val markStates = mutableListOf<Boolean>()
            main {
                owners.reads.clear(); owners.wire.clear(); ordinary.clear(); slots.clear()
                owners.beforeRead = { markStates += owners.marked(it, input["setting_id"]?.toIntOrNull() ?: 0) }
                registryReads = 0; readsOfBus = 0
            }
            val selections = selected.get(); val remembers = writes.get()
            val roots = main { rootSelections }
            val warmIntents = main { newIntents }
            if (notice == null) start(input) else notice.send()
            until("native delivery completed") { main {
                current != null && (if (cold) rootSelections > roots else
                    newIntents > warmIntents || appPosted && rootSelections > roots) &&
                    (label !in listOf("bank", "tether", "comparison") || owners.reads.isNotEmpty()) && owners.inFlight == 0
            } }
            UiDevice.getInstance(instrumentation).waitForIdle()
            instrumentation.waitForIdleSync()
            val evidence = main {
                val extras = lastInbound?.extras
                val remaining = extras?.keySet().orEmpty().sorted().associateWith { extras?.get(it) }
                val report = owners.bus.pendingTapReport()
                listOf(remaining.toString(), "newIntent=${newIntents - warmIntents}", "normalRoots=${rootSelections - roots}", "providers=$registryReads,$readsOfBus", "slot=$slots", "bus=$ordinary",
                    "requests=${owners.wire}", "marks=$markStates", "purge=$report",
                    "tab=${consumer.currentState().ui.selectedTab}", "select=${selected.get() - selections}",
                    "remember=${writes.get() - remembers}", "newBanners=${bannerIds().subtract(beforeNotices).size}").joinToString("\n")
            }
            val prefix = "${if (cold) "cold" else "warm"}-${if (appPosted) "posted" else "server"}-$label"
            val dump = ByteArrayOutputStream().also { UiDevice.getInstance(instrumentation).dumpWindowHierarchy(it) }.toByteArray()
            assertTrue(dump.isNotEmpty())
            for ((name, bytes) in listOf("$prefix.txt" to evidence.toByteArray(), "$prefix.xml" to dump)) {
                if (reference != null) assertArrayEquals(name, java.io.File(reference, name).readBytes(), bytes)
                java.io.File(root, name).writeBytes(bytes)
            }
        }
    }
}
