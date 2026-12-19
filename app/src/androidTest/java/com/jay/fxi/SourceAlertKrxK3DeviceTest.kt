package com.jay.fxi

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.test.platform.app.InstrumentationRegistry
import com.jakewharton.retrofit2.converter.kotlinx.serialization.asConverterFactory
import com.jay.fxi.admission.DeletionGate
import com.jay.fxi.data.alerts.AlertFamilyRefresherRegistry
import com.jay.fxi.data.alerts.AlertLifecycleAdapter
import com.jay.fxi.data.alerts.AlertLoadPhase
import com.jay.fxi.data.alerts.AlertRateLimitEvidence
import com.jay.fxi.data.alerts.AlertRateLimitFloor
import com.jay.fxi.data.alerts.AlertRetryPolicy
import com.jay.fxi.data.alerts.AlertSettingsAccess
import com.jay.fxi.data.alerts.BankAlertSettingsState
import com.jay.fxi.data.alerts.ManualRefreshState
import com.jay.fxi.data.alerts.SourceAlertDraft
import com.jay.fxi.data.alerts.SourceAlertEdit
import com.jay.fxi.data.alerts.SourceAlertKrxPolicy
import com.jay.fxi.data.alerts.SourceAlertRowPolicy
import com.jay.fxi.data.alerts.SourceAlertSettingsOwner
import com.jay.fxi.data.alerts.productionSourceCreate
import com.jay.fxi.data.alerts.productionSourceDelete
import com.jay.fxi.data.alerts.productionSourceEdit
import com.jay.fxi.data.auth.AccessOrderSequence
import com.jay.fxi.data.auth.AuthIdentity
import com.jay.fxi.data.auth.AuthIdentityFence
import com.jay.fxi.data.auth.AuthTokenProvider
import com.jay.fxi.data.auth.AuthTokenSource
import com.jay.fxi.data.entitlements.AccessFence
import com.jay.fxi.data.entitlements.DeletionSnapshot
import com.jay.fxi.data.entitlements.KrxContestSwitch
import com.jay.fxi.data.entitlements.OwnedPremiumAccess
import com.jay.fxi.data.entitlements.PremiumAccessState
import com.jay.fxi.data.entitlements.SnapshotTopicUseAuthority
import com.jay.fxi.data.entitlements.TopicAccessBlock
import com.jay.fxi.data.entitlements.TopicAccessFacts
import com.jay.fxi.data.entitlements.TopicAccessSnapshot
import com.jay.fxi.data.local.LastSelectedSourceMemory
import com.jay.fxi.data.local.LastSelectedSourceStore
import com.jay.fxi.data.local.RateRowPreferenceStore
import com.jay.fxi.data.remote.AuthSnapshotInterceptor
import com.jay.fxi.data.remote.AuthenticatedApiClient
import com.jay.fxi.data.remote.AuthenticatedApiService
import com.jay.fxi.data.remote.AuthenticatedEndpoint
import com.jay.fxi.data.remote.AuthenticatedTransport
import com.jay.fxi.data.remote.OwnedTopicFocus
import com.jay.fxi.data.remote.TopicConnectionDisplay
import com.jay.fxi.data.remote.TopicDisplayOwner
import com.jay.fxi.data.remote.TopicDisplayState
import com.jay.fxi.data.remote.TopicGrantToken
import com.jay.fxi.data.remote.TopicSessionFence
import com.jay.fxi.data.repository.AlertRepository
import com.jay.fxi.data.repository.BankHistoryAccess
import com.jay.fxi.data.repository.BankHistoryUse
import com.jay.fxi.di.NetworkModule
import com.jay.fxi.domain.model.AuthProvider
import com.jay.fxi.domain.model.FreeTab
import com.jay.fxi.domain.model.NewsItem
import com.jay.fxi.domain.model.RateRowList
import com.jay.fxi.domain.model.RateRowPreference
import com.jay.fxi.domain.model.RepeatInterval
import com.jay.fxi.domain.model.SourceAlertSetting
import com.jay.fxi.domain.model.TopicQuote
import com.jay.fxi.domain.model.TopicRates
import com.jay.fxi.domain.model.UserInfo
import com.jay.fxi.domain.repository.NewsRepository
import com.jay.fxi.service.NotificationCapability
import com.jay.fxi.service.readNotificationCapability
import com.jay.fxi.ui.alert.BankAlertSectionSource
import com.jay.fxi.ui.alert.BankAlertSectionSourceFactory
import com.jay.fxi.ui.alert.BankAlertSectionTags
import com.jay.fxi.ui.alert.BankHistoryRead
import com.jay.fxi.ui.alert.BankHistoryWiring
import com.jay.fxi.ui.alert.BankHistoryWiringFactory
import com.jay.fxi.ui.alert.LocalNotificationPermissionEnvironment
import com.jay.fxi.ui.alert.NotificationPermissionEnvironment
import com.jay.fxi.ui.alert.SettingsSourceHistoryAccess
import com.jay.fxi.ui.alert.SourceAlertEditor
import com.jay.fxi.ui.alert.SourceAlertEditorSheetTags
import com.jay.fxi.ui.alert.SourceAlertSectionSource
import com.jay.fxi.ui.alert.SourceAlertSectionSourceFactory
import com.jay.fxi.ui.alert.SourceAlertSectionTags
import com.jay.fxi.ui.alert.SourceHistoryFloor
import com.jay.fxi.ui.alert.SourceHistoryTags
import com.jay.fxi.ui.alert.SourceHistoryWiring
import com.jay.fxi.ui.alert.SourceHistoryWiringFactory
import com.jay.fxi.ui.alert.productionSourceHistoryRead
import com.jay.fxi.ui.premium.PremiumTopicConsumer
import com.jay.fxi.ui.premium.view.PremiumTopicRoute
import com.jay.fxi.ui.theme.RateLayoutMetrics
import com.jay.fxi.ui.viewmodel.NewsViewModel
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.datetime.Instant
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import retrofit2.Retrofit

/**
 * K3a (S10-37) with the KRX switch on in this test only, on the emulator: the real route, the real 달러선물 and tether sections
 * and holders, the real source owner and `AlertSettingsAccess` with `KrxContestSwitch(true)` over the real snapshot authority,
 * repository, client and transport, the HTTP exchange ending at an in-process server that keeps rows and answers each verb as the
 * server does (nothing leaves the device). The display carries the K1 row access the session would publish.
 *
 * Under the KRX access the one GET has no asset and the dollar tab lists the 달러선물 row only; its add has no picker, seeds the
 * 0.1-grid price from the 달러선물 quote and sends one POST of the 달러선물 pair. A withdrawal removes the 달러선물 section and rows
 * at once and sends and reads nothing (K3_O04), while the tether tab's exchange row stays; a regrant reads the full list again.
 *
 * K3a r2 (`R4c/polish_r7/k3/impl.astra.r1`): the server answers PUT as well, and a 1400.1 달러선물 alert makes the round trip
 * POST→GET→PUT(every 5 minutes)→GET→PUT(once)→GET→DELETE→GET through the sheets, each GET reading back what was written. The
 * real foreground delivery entry (`deliverSourcePush` into a registry over this owner) marks the once row, publishes once and
 * reads the full list again, and the dollar tab's history entry reads the 달러선물 asset through the production history assembly.
 */
class SourceAlertKrxK3DeviceTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    private val t = Instant.parse("2026-12-15T01:00:00Z")
    private val a1 = AuthIdentityFence("A", 1L)
    private val o1 = TopicDisplayOwner(a1, 1L)
    private val fence = TopicSessionFence(a1, "e1", TopicGrantToken(1L))
    private val scopes = mutableListOf<CoroutineScope>()

    /**
     * The process's deletion gate. App-owned services are off in this instrumentation process, so the application never
     * reads the deletion record and the gate stays `Reading`, which refuses every authenticated request. For this test only, a
     * gate already at Empty stands in, before anything captures it; the process gate is put back after the test (as in
     * PremiumTopicKrxRowsK1ChainDeviceTest).
     */
    private val gateField = DeletionGate::class.java.getDeclaredField("process").apply { isAccessible = true }
    private val processGate: Any? = gateField.get(null)
    init { gateField.set(null, DeletionGate().also { it.restored(DeletionSnapshot.Empty) }) }
    private val rates = TopicRates().merge(listOf(
        TopicQuote("kb", "usd-krw", 1390.0, t), TopicQuote("hana", "usd-krw", 1391.0, t),
        TopicQuote("upbit", "usdt-krw", 1401.0, t), TopicQuote("krx", "usd-krw-futures", 1397.5, t)))

    private class NoNews : NewsRepository {
        override suspend fun fetchNews(limit: Int, hours: Double): List<NewsItem> = emptyList()
        override suspend fun saveCache(items: List<NewsItem>) = Unit
        override suspend fun loadCache(): List<NewsItem>? = null
    }
    private class NoRowPreferences : RateRowPreferenceStore {
        override suspend fun preferences(uid: String) = emptyMap<RateRowList, RateRowPreference>()
        override suspend fun remember(uid: String, list: RateRowList, preference: RateRowPreference) = Unit
    }
    private class Bank : BankAlertSectionSourceFactory {
        override fun create(context: Context): BankAlertSectionSource = object : BankAlertSectionSource {
            override val settings = MutableStateFlow(BankAlertSettingsState(AlertLoadPhase.Idle, null, null))
            override val manualRefresh = MutableStateFlow(ManualRefreshState())
            override fun ensure() {}
            override fun authoritative() {}
            override fun manual() {}
            override fun setEnabled(id: Int, enabled: Boolean) = error("K3: no bank write")
            override fun add(draft: com.jay.fxi.data.alerts.BankAlertDraft): com.jay.fxi.data.alerts.BankAlertSaveRequest = error("K3: no bank write")
            override fun edit(id: Int, edit: com.jay.fxi.data.alerts.BankAlertEdit): com.jay.fxi.data.alerts.BankAlertSaveRequest = error("K3: no bank write")
            override val bankSelection = MutableStateFlow<com.jay.fxi.data.local.BankSelectionSnapshot>(com.jay.fxi.data.local.BankSelectionSnapshot.None)
            override suspend fun prepareBankSelection(identity: AuthIdentityFence) = Unit
            override fun delete(id: Int) = error("K3: no bank write")
        }
    }
    /** The last added exchange per UID, in memory; [reads] and [writes] count what reached it. */
    private class MemoryStore : LastSelectedSourceStore {
        val values = java.util.concurrent.ConcurrentHashMap<String, String>()
        val reads = java.util.concurrent.atomic.AtomicInteger()
        val writes = CopyOnWriteArrayList<Pair<String, String>>()
        override suspend fun read(uid: String): String? {
            reads.incrementAndGet()
            return values[uid]
        }
        override suspend fun remember(uid: String, sourceCode: String) {
            writes += uid to sourceCode
            values[uid] = sourceCode
        }
    }

    /** One request the server received; [asset] is the GET's asset query, null when it has none. */
    private data class Received(val method: String, val path: String, val asset: String?, val body: String)

    /** Keeps rows by id and answers each verb as the server does; a GET with an asset lists that asset's rows only. */
    private class Server : Interceptor {
        private val rows = linkedMapOf<Int, JsonObject>()
        private var nextId = 1
        val received = CopyOnWriteArrayList<Received>()

        fun seed(vararg seeded: JsonObject) = synchronized(this) {
            for (row in seeded) {
                rows[row.id()] = row
                nextId = maxOf(nextId, row.id() + 1)
            }
        }
        private val logs = mutableListOf<JsonObject>()
        fun ids(): Set<Int> = synchronized(this) { rows.keys.toSet() }
        /** The server's own change of a row, as when it fires a once alert. */
        fun update(id: Int, vararg fields: Pair<String, JsonPrimitive>) = synchronized(this) {
            rows[id] = JsonObject(rows.getValue(id) + fields)
        }
        fun log(vararg items: JsonObject) = synchronized(this) { logs += items }
        /** Every row's `updated_at` moves to [at] on the server alone: only a GET's answer carries it to the screen. */
        fun stamp(at: String) = synchronized(this) {
            for (id in rows.keys.toList()) rows[id] = JsonObject(rows.getValue(id) + ("updated_at" to JsonPrimitive(at)))
        }
        /** While set, a settings GET is received and counted, then waits for it before it is answered. */
        @Volatile var holdGets: CountDownLatch? = null
        /** The settings GETs; the history's are [logReads]. */
        fun gets(): List<Received> = received.filter { it.method == "GET" && it.path == PATH }
        fun logReads(): List<Received> = received.filter { it.method == "GET" && it.path == LOGS_PATH }
        fun writes(): List<Received> = received.filter { it.method != "GET" }

        override fun intercept(chain: Interceptor.Chain): Response {
            val request = chain.request()
            val body = request.body?.let { b -> Buffer().also { b.writeTo(it) }.readUtf8() }.orEmpty()
            val r = Received(request.method, request.url.encodedPath, request.url.queryParameter("asset"), body)
            received += r
            if (r.method == "GET" && r.path == PATH) holdGets?.await(10, TimeUnit.SECONDS)
            val (code, text) = synchronized(this) { handle(r) }
            return Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(code).message(if (code < 300) "OK" else "Error")
                .body(text.toResponseBody("application/json".toMediaType())).build()
        }

        private fun handle(r: Received): Pair<Int, String> {
            val id = r.path.removePrefix(PATH).removePrefix("/").toIntOrNull()
            return when (r.method) {
                "GET" -> if (r.path == LOGS_PATH) {
                    val listed = logs.filter { r.asset == null || it.getValue("asset").jsonPrimitive.content == r.asset }
                    200 to """{"logs":[${listed.joinToString(",")}],"total_count":${listed.size}}"""
                } else {
                    val listed = rows.values.filter { r.asset == null || it.getValue("asset").jsonPrimitive.content == r.asset }
                    200 to """{"settings":[${listed.joinToString(",")}],"total_count":${listed.size}}"""
                }
                "POST" -> {
                    val row = rowJson(nextId++, Json.parseToJsonElement(r.body).jsonObject)
                    rows[row.id()] = row
                    200 to row.toString()
                }
                // A partial update: only the fields sent change; the repeat's JSON null is once (the server's PUT).
                "PUT" -> rows[id]?.let { old -> JsonObject(old + Json.parseToJsonElement(r.body).jsonObject) }
                    ?.also { rows[id!!] = it }?.let { 200 to it.toString() } ?: (404 to """{"detail":"not found"}""")
                "DELETE" -> if (id != null && rows.remove(id) != null) 204 to "" else 404 to """{"detail":"not found"}"""
                else -> 405 to "{}"
            }
        }
    }

    private val server = Server()
    private val store = MemoryStore()
    /** The session's KRX row access as a screen holds it; a withdrawal turns it off before the next publication. */
    private val krxGranted = AtomicBoolean(true)
    private val rowAccess: () -> Boolean = { krxGranted.get() }
    private fun displayed(access: (() -> Boolean)?) = TopicDisplayState(o1, rates, false, TopicConnectionDisplay.OPEN,
        rowAccess = access, rowQuoteCurrent = access != null, tetherReceived = access != null)
    private val display = MutableStateFlow(displayed(rowAccess))
    private val focus = MutableStateFlow<OwnedTopicFocus?>(OwnedTopicFocus(a1, FreeTab.USD))
    private val premium = MutableStateFlow(OwnedPremiumAccess("A", 1L, PremiumAccessState.PremiumConfirmed))
    private val accessRevisions = MutableStateFlow(0L)
    @Volatile private var snapshot = snapshotOf(krx = true)
    private lateinit var owner: SourceAlertSettingsOwner
    private lateinit var access: AlertSettingsAccess
    private lateinit var sourceHistory: SourceHistoryWiringFactory
    private lateinit var memory: LastSelectedSourceMemory
    private lateinit var consumer: PremiumTopicConsumer
    private val env = NotificationPermissionEnvironment(
        admitted = { true },
        liveIdentity = { a1 },
        premium = MutableStateFlow(OwnedPremiumAccess(a1.uid, a1.authGeneration, PremiumAccessState.PremiumConfirmed)),
        displayed = MutableStateFlow(NotificationCapability.GRANTED),
        onRequestResult = { false },
        onAlreadyGranted = { true }
    )
    private val section = SourceAlertSectionSourceFactory {
        object : SourceAlertSectionSource {
            override val settings = owner.state
            override val manualRefresh = owner.manualRefresh
            override val selection = memory.selection
            override suspend fun prepareSelection(identity: AuthIdentityFence) = memory.prepare(identity)
            override fun acceptAddedSource(identity: AuthIdentityFence, sourceCode: String) = memory.acceptAddedSource(identity, sourceCode)
            override fun ensure() = owner.ensure()
            override fun authoritative() = owner.authoritative()
            override fun manual() = owner.manual()
            override fun addAlert(draft: SourceAlertDraft) = owner.addAlert(draft)
            override fun editAlert(id: Int, edit: SourceAlertEdit) = owner.editAlert(id, edit)
            override fun setEnabled(id: Int, enabled: Boolean) = owner.setEnabled(id, enabled)
            override fun delete(id: Int) = owner.delete(id)
        }
    }
    private val history = BankHistoryWiringFactory { _, _ ->
        BankHistoryWiring(object : BankHistoryAccess {
            override fun acquire(owner: TopicDisplayOwner): BankHistoryUse? = null
            override fun admits(use: BankHistoryUse) = false
        }, BankHistoryRead { _, _, _ -> awaitCancellation() }, MutableStateFlow(0L), MutableStateFlow(0L))
    }

    /** The general use standing; [krx] adds the effective KRX capability (K3 owner test's snapshot). */
    private fun snapshotOf(krx: Boolean) = TopicAccessSnapshot.INITIAL.copy(
        revision = 1L,
        facts = TopicAccessFacts.NONE.copy(
            token = fence.grant, tokenStanding = true, userBlocks = emptySet(),
            capabilityBlocks = if (krx) emptySet() else setOf(TopicAccessBlock.NOT_GRANTED),
            recordFence = AccessFence(a1.uid, "U1", "K1")
        ),
        krxPermitSeq = if (krx) 1L else 0L,
        userInvalidations = 0L
    )

    @Before fun grantedDevice() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        assertEquals("precondition: this device shows notifications, so the helper's continuation runs at once",
            NotificationCapability.GRANTED, readNotificationCapability(context))
    }

    @After fun tearDown() {
        scopes.forEach { it.cancel() }
        gateField.set(null, processGate)
        AlertFamilyRefresherRegistry.krxDelivery = false
    }

    private fun start(vararg seeded: JsonObject) {
        server.seed(*seeded)
        val tokens = AuthTokenProvider(object : AuthTokenSource {
            override fun currentIdentity() = AuthIdentity("A", 1L)
            override suspend fun fetchToken(identity: AuthIdentity, forceRefresh: Boolean) = "credential"
        }, orders = AccessOrderSequence())
        val http = OkHttpClient.Builder().addInterceptor(AuthSnapshotInterceptor(tokens)).addInterceptor(server).build()
        val wireJson = NetworkModule.provideWireJson()
        val retrofit = Retrofit.Builder().baseUrl("http://localhost/").client(http)
            .addConverterFactory(wireJson.asConverterFactory("application/json".toMediaType())).build()
        val repository = AlertRepository(AuthenticatedApiClient(retrofit.create(AuthenticatedApiService::class.java),
            AuthenticatedTransport(tokens, admitted = { true }), wireJson))
        val authority = SnapshotTopicUseAuthority { snapshot }
        // The protected admission is open here: it is not what this test is about (the process gate above stands at Empty).
        access = AlertSettingsAccess(tokens::currentIdentityFence, { fence }, authority, { premium.value }, { true },
            { true }, authority, KrxContestSwitch(true))
        val floor = AlertRateLimitFloor(SystemClock::elapsedRealtime)
        // ProductionSourceHistoryWiring's assembly, over this test's access, floor and repository instead of the entry point's.
        sourceHistory = SourceHistoryWiringFactory { _, displayOwner ->
            SourceHistoryWiring(
                access = SettingsSourceHistoryAccess(access, displayOwner),
                krxAccess = SettingsSourceHistoryAccess.krx(access, displayOwner),
                read = productionSourceHistoryRead(repository),
                floor = object : SourceHistoryFloor {
                    override fun remainingMillis() = floor.remainingMillis(AuthenticatedEndpoint.SOURCE_NOTIFICATION_LOGS)
                    override fun record(evidence: AlertRateLimitEvidence) = floor.record(AuthenticatedEndpoint.SOURCE_NOTIFICATION_LOGS, evidence)
                },
                accessRevisions = accessRevisions,
                deletionRevisions = MutableStateFlow(0L)
            )
        }
        rule.runOnUiThread {
            val main = CoroutineScope(SupervisorJob() + Dispatchers.Main).also { scopes += it }
            owner = SourceAlertSettingsOwner(
                { o, admitted -> repository.getSourceSettings(o, SourceAlertRowPolicy.SETTINGS_ASSET, admitted) }, access,
                floor, AlertRetryPolicy(), SystemClock::elapsedRealtime, { 0.0 }, main,
                { delay(it) }, premium, accessRevisions,
                productionSourceCreate(repository), productionSourceEdit(repository), productionSourceDelete(repository),
                getAllSettings = { o, admitted -> repository.getSourceSettings(o, null, admitted) })
            memory = LastSelectedSourceMemory(store, Dispatchers.Main.immediate,
                CoroutineScope(SupervisorJob() + Dispatchers.IO).also { scopes += it },
                com.jay.fxi.data.local.DirectPreferenceWriter) { }
            consumer = PremiumTopicConsumer(display, focus, { a1 }, NoRowPreferences(),
                { o, tab -> focus.value = OwnedTopicFocus(o, tab) }, { }, { _, _ -> }, main)
            owner.onForeground(false)
        }
        await("the first GET is adopted under the KRX use") { onMain { owner.state.value.let { it.settings != null && it.krx != null } } }
        val vm = NewsViewModel(NoNews())
        rule.setContent {
            CompositionLocalProvider(LocalNotificationPermissionEnvironment provides env) {
                PremiumTopicRoute(consumer = consumer, identity = a1, isActive = true, newsViewModel = vm,
                    userInfo = UserInfo("A", null, null, null, AuthProvider.entries.first()), onSignOut = {},
                    settingsContent = { _, _, _, _ -> }, graphHost = null, bankHistoryWiring = history,
                    bankAlertSectionSourceFactory = Bank(), sourceAlertSectionSourceFactory = section,
                    sourceHistoryWiring = sourceHistory,
                    comparisonAlertSectionSourceFactory = comparisonTestFactory(consumer))
            }
        }
        rule.waitForIdle()
    }

    // ---- reads and taps ------------------------------------------------------------------------------------------------

    private fun <T> onMain(block: () -> T): T {
        var result: Any? = null
        rule.runOnUiThread { result = block() }
        @Suppress("UNCHECKED_CAST")
        return result as T
    }
    private fun await(label: String, condition: () -> Boolean) {
        try {
            rule.waitUntil(10_000) { condition() }
        } catch (e: ComposeTimeoutException) {
            throw AssertionError("timed out: $label", e)
        }
    }
    private fun count(tag: String) = rule.onAllNodesWithTag(tag, useUnmergedTree = true).fetchSemanticsNodes().size
    private fun texts(text: String) = rule.onAllNodes(hasText(text), useUnmergedTree = true).fetchSemanticsNodes().size
    private val pickerPrefix = SourceAlertEditorSheetTags.source("")
    private fun pickerChips(): Int = rule.onAllNodes(SemanticsMatcher("a picker chip") {
        it.config.getOrNull(SemanticsProperties.TestTag)?.startsWith(pickerPrefix) == true
    }, useUnmergedTree = true).fetchSemanticsNodes().size
    private fun tap(tag: String) {
        rule.onNodeWithTag(tag, useUnmergedTree = true).performScrollTo().performClick()
        rule.waitForIdle()
    }
    private fun tapInSheet(tag: String) {
        rule.onNodeWithTag(tag, useUnmergedTree = true).performSemanticsAction(SemanticsActions.OnClick)
        rule.waitForIdle()
    }
    private fun threshold(): String = rule.onNodeWithTag(SourceAlertEditorSheetTags.THRESHOLD, useUnmergedTree = true)
        .fetchSemanticsNode().config.getOrNull(SemanticsProperties.EditableText)?.text.orEmpty()
    private fun sheetOpen() = count(SourceAlertEditorSheetTags.SAVE) == 1
    /**
     * 12-19 (paid sheets on the free frame): the sheet's title — the free sheet's less "(미리보기)" — read exactly, on one line,
     * whole and centred on its own window, as PaidSectionsParityDeviceTest p09 measures the tether and comparison ones.
     */
    private fun sheetTitle(expected: String) {
        val node = rule.onNodeWithTag(SourceAlertEditorSheetTags.TITLE, useUnmergedTree = true).fetchSemanticsNode()
        val layouts = mutableListOf<TextLayoutResult>()
        rule.runOnUiThread { checkNotNull(node.config[SemanticsActions.GetTextLayoutResult].action).invoke(layouts) }
        val layout = layouts.single()
        assertEquals("the sheet's title", expected, layout.layoutInput.text.text)
        val need = layout.multiParagraph.intrinsics.maxIntrinsicWidth
        assertTrue("$expected: one line, no ellipsis, whole (needs $need px in ${node.size.width} px)",
            layout.lineCount == 1 && !layout.isLineEllipsized(0) && need <= node.size.width + 1f)
        val window = rule.onNode(isRoot() and hasAnyDescendant(hasTestTag(SourceAlertEditorSheetTags.TITLE)), useUnmergedTree = true)
            .fetchSemanticsNode().boundsInRoot
        val middle = node.boundsInRoot.left + (layout.getLineLeft(0) + layout.getLineRight(0)) / 2
        assertEquals("$expected: centred on its sheet", window.center.x, middle, with(rule.density) { 1.dp.toPx() })
    }
    /** A read that must not happen: a second of quiet after the screen settles, and the GET count is still [before]. */
    private fun noRead(label: String, before: Int) {
        rule.waitForIdle()
        SystemClock.sleep(1_000)
        rule.waitForIdle()
        assertEquals(label, before, server.gets().size)
    }
    private fun body(r: Received): Map<String, String> = Json.parseToJsonElement(r.body).jsonObject.mapValues { it.value.toString() }
    private fun shownIds(): Set<Int> = onMain { owner.state.value.settings.orEmpty().map { it.id }.toSet() }
    private fun shownRow(id: Int): SourceAlertSetting? = onMain { owner.state.value.settings?.singleOrNull { it.id == id } }
    private fun type(text: String) {
        rule.onNodeWithTag(SourceAlertEditorSheetTags.THRESHOLD, useUnmergedTree = true).performTextReplacement(text)
        rule.waitForIdle()
    }
    /** The repeat card's menu, then a choice in it (S85B's helper); null is 한번만. */
    private fun repeat(interval: RepeatInterval?) {
        tapInSheet(SourceAlertEditorSheetTags.REPEAT_BUTTON)
        await("the repeat menu opened") { count(SourceAlertEditorSheetTags.repeatOption(0)) == 1 }
        tapInSheet(SourceAlertEditorSheetTags.repeatOption(SourceAlertEditor.REPEAT_CHOICES.indexOf(interval)))
        await("the repeat menu closed") { count(SourceAlertEditorSheetTags.repeatOption(0)) == 0 }
    }
    private var stamps = 0
    /** Moves every row's `updated_at` on the server to a new minute and returns that instant (10:mm KST = 01:mm UTC). */
    private fun stampServer(): Instant {
        val minute = ++stamps
        server.stamp("2026-12-15T10:%02d:00+09:00".format(minute))
        return Instant.parse("2026-12-15T01:%02d:00Z".format(minute))
    }
    /** Whether every shown row carries [at], which only a settings GET's answer brings. */
    private fun adoptedAt(at: Instant): Boolean = onMain { owner.state.value.settings.orEmpty().all { it.updatedAt == at } }
    /**
     * A settings GET the test asks for, as the section's retry does; [shows] is what the adopted list must then hold. The rows are
     * stamped on the server first, so the check holds only once that GET's answer is adopted, not on a write's own answer.
     */
    private fun reread(label: String, shows: () -> Boolean) {
        val at = stampServer()
        val before = server.gets().size
        rule.runOnUiThread { owner.authoritative() }
        await("$label: a GET without an asset") { server.gets().drop(before).any { it.asset == null } }
        await("$label: read back") {
            onMain { owner.state.value.phase == AlertLoadPhase.Ready } && shownIds() == server.ids() && adoptedAt(at) && shows()
        }
    }

    @Test fun k3_on_theDollarFuturesAlertIsListedAddedAndGoesWithItsAccess() {
        start(rowJson(1, source = "upbit", asset = "usdt-krw"),
            rowJson(2, source = SourceAlertKrxPolicy.SOURCE, asset = SourceAlertKrxPolicy.ASSET, threshold = 1400.5))
        assertEquals("one GET, without an asset, under the KRX use", listOf(null as String?), server.gets().map { it.asset })

        // The dollar tab lists the 달러선물 row only.
        await("the 달러선물 section is drawn") { count(SourceAlertSectionTags.ROOT) == 1 }
        await("its row is drawn") { count(SourceAlertSectionTags.rowOpen(2)) == 1 }
        assertEquals("the exchange row is not on the dollar tab", 0, count(SourceAlertSectionTags.rowOpen(1)))
        assertTrue("the section names itself", texts("달러선물 알림") >= 1)
        // S10-40 (paid parity, Unit B): the 달러선물 history is its card header's clock, and the bank card keeps the section gap.
        val krxEntry = rule.onNode(hasTestTag(SourceHistoryTags.ENTRY) and hasAnyAncestor(hasTestTag(SourceAlertSectionTags.ROOT)))
            .fetchSemanticsNode()
        assertEquals("the 달러선물 history's name", listOf("달러선물 알림 히스토리"), krxEntry.config[SemanticsProperties.ContentDescription])
        val krxRefresh = rule.onNodeWithTag(SourceAlertSectionTags.REFRESH).fetchSemanticsNode().boundsInRoot
        assertEquals("the 달러선물 history is on the header line", krxRefresh.center.y, krxEntry.boundsInRoot.center.y, 1f)
        assertTrue("and left of refresh", krxEntry.boundsInRoot.right <= krxRefresh.left + 0.5f)
        with(rule.density) {
            val width = rule.onRoot().fetchSemanticsNode().boundsInRoot.width.toDp().value
            assertTrue("premise: a phone-width window ($width dp) draws the Phone metrics", width >= 375f && width < 600f)
            val gap = rule.onNodeWithTag(BankAlertSectionTags.ROOT).fetchSemanticsNode().boundsInRoot.top -
                rule.onNodeWithTag(SourceAlertSectionTags.ROOT).fetchSemanticsNode().boundsInRoot.bottom
            assertEquals("the bank card keeps the section gap below the 달러선물 card", RateLayoutMetrics.Phone.sectionSpacing.value,
                gap.toDp().value, 1f)
        }

        // The add: no picker, the 0.1-grid price seeded from the 달러선물 quote, one POST of the 달러선물 pair.
        tap(SourceAlertSectionTags.ADD_BUTTON)
        assertTrue("the add opened", sheetOpen())
        assertEquals("the 달러선물 has no picker", 0, pickerChips())
        assertEquals("seeded from the 달러선물 quote on the 0.1 grid", "1397.5", threshold())
        rule.onNodeWithTag(SourceAlertEditorSheetTags.THRESHOLD, useUnmergedTree = true).performTextReplacement("1410.5")
        rule.waitForIdle()
        tapInSheet(SourceAlertEditorSheetTags.SAVE)
        await("the add settled") { !sheetOpen() && shownIds().size == 3 }
        val post = server.writes().single()
        assertEquals("POST $PATH", "${post.method} ${post.path}")
        assertEquals("the 달러선물 draft as typed", mapOf("source" to "\"krx\"", "asset" to "\"usd-krw-futures\"",
            "condition" to "\"below\"", "threshold" to "1410.5", "is_enabled" to "true"), body(post))
        assertEquals("the server's rows are shown", server.ids(), shownIds())
        assertEquals("a 달러선물 add is not remembered", emptyList<Pair<String, String>>(), store.writes.toList())
        assertEquals("the dollar tab never reads the remembered exchange", 0, store.reads.get())
        val added = (shownIds() - setOf(1, 2)).single()
        await("the added row is drawn") { count(SourceAlertSectionTags.rowOpen(added)) == 1 }

        // The withdrawal: the access goes before the next publication, then the session publishes without it.
        val gets = server.gets().size
        krxGranted.set(false)
        rule.runOnUiThread {
            snapshot = snapshotOf(krx = false)
            accessRevisions.value++
            display.value = displayed(null)
        }
        await("the 달러선물 section is gone") { count(SourceAlertSectionTags.ROOT) == 0 }
        await("the owner holds no 달러선물 row") { onMain { owner.state.value.krx } == null && shownIds() == setOf(1) }
        assertNull("no KRX scope stays", onMain { owner.state.value.krx })
        assertEquals("a withdrawal sends no write", 1, server.writes().size)
        assertEquals("and deletes nothing on the server", setOf(1, 2, added), server.ids())
        assertEquals("the 달러선물 add button is gone with it", 0, count(SourceAlertSectionTags.ADD_BUTTON))
        assertEquals("and its history button (S10-40)", 0, count(SourceHistoryTags.ENTRY))
        // K3_O04: the exchange rows were read in the full scope and stay current, so the withdrawal itself reads nothing.
        noRead("a withdrawal reads nothing (K3_O04)", gets)

        // The tether tab keeps its exchange row.
        rule.runOnUiThread { focus.value = OwnedTopicFocus(a1, FreeTab.TETHER) }
        await("the tether section is drawn") { count(SourceAlertSectionTags.ROOT) == 1 }
        await("the exchange row stays") { count(SourceAlertSectionTags.rowOpen(1)) == 1 }
        assertEquals("no 달러선물 row on the tether tab", 0, count(SourceAlertSectionTags.rowOpen(2)))
        await("premise: the tether section reads the remembered exchange (the counter works)") { store.reads.get() > 0 }
    }

    @Test fun k3_on_aWithdrawalUnderTheOpenAddClosesItAndSendsNothing_andARegrantReadsEverythingAgain() {
        start(rowJson(1, source = "upbit", asset = "usdt-krw"),
            rowJson(2, source = SourceAlertKrxPolicy.SOURCE, asset = SourceAlertKrxPolicy.ASSET, threshold = 1400.5))
        await("its row is drawn") { count(SourceAlertSectionTags.rowOpen(2)) == 1 }
        tap(SourceAlertSectionTags.ADD_BUTTON)
        assertTrue("the add opened", sheetOpen())
        rule.onNodeWithTag(SourceAlertEditorSheetTags.THRESHOLD, useUnmergedTree = true).performTextReplacement("1410.5")
        rule.waitForIdle()

        // The withdrawal under the open sheet: the section and its sheet go, and the typed add is never sent.
        val gets = server.gets().size
        krxGranted.set(false)
        rule.runOnUiThread {
            snapshot = snapshotOf(krx = false)
            accessRevisions.value++
            display.value = displayed(null)
        }
        await("the 달러선물 section is gone") { count(SourceAlertSectionTags.ROOT) == 0 }
        await("its sheet is gone with it") { !sheetOpen() }
        await("the owner holds no 달러선물 row") { onMain { owner.state.value.krx } == null && shownIds() == setOf(1) }
        noRead("a withdrawal reads nothing (K3_O04)", gets)
        assertEquals("nothing was written", emptyList<Received>(), server.writes())

        // The regrant: the full list is read again and the 달러선물 row comes back, with its add.
        val regets = server.gets().size
        krxGranted.set(true)
        rule.runOnUiThread {
            snapshot = snapshotOf(krx = true)
            accessRevisions.value++
            display.value = displayed(rowAccess)
        }
        await("a GET without an asset") { server.gets().drop(regets).any { it.asset == null } }
        await("the 달러선물 scope is back") { onMain { owner.state.value.krx } != null && shownIds() == setOf(1, 2) }
        await("the 달러선물 section is drawn again") { count(SourceAlertSectionTags.ROOT) == 1 }
        await("its row is drawn again") { count(SourceAlertSectionTags.rowOpen(2)) == 1 }
        await("its add is offered again") { count(SourceAlertSectionTags.ADD_BUTTON) == 1 }
        assertEquals("still nothing written", emptyList<Received>(), server.writes())
        assertEquals("the dollar tab never reads the remembered exchange", 0, store.reads.get())
    }

    @Test fun k3_on_a1400_1DollarFuturesAlertRoundTripsOnceAndRepeat_aForegroundDeliveryMarksIt_andItsHistoryReads() {
        start(rowJson(1, source = "upbit", asset = "usdt-krw"))
        await("the 달러선물 section is drawn") { count(SourceAlertSectionTags.ROOT) == 1 }

        // POST, once: the price as typed on the 0.1 grid.
        tap(SourceAlertSectionTags.ADD_BUTTON)
        assertTrue("the add opened", sheetOpen())
        assertEquals("the futures add title", 1, texts("달러선물 알림 추가"))
        sheetTitle("달러선물 알림 추가")
        type("1400.1")
        tapInSheet(SourceAlertEditorSheetTags.SAVE)
        await("the add settled") { !sheetOpen() && shownIds().size == 2 }
        val post = server.writes().single()
        assertEquals("POST $PATH", "${post.method} ${post.path}")
        assertEquals("the 달러선물 draft, once by omission", mapOf("source" to "\"krx\"", "asset" to "\"usd-krw-futures\"",
            "condition" to "\"below\"", "threshold" to "1400.1", "is_enabled" to "true"), body(post))
        val id = (shownIds() - setOf(1)).single()
        reread("after the POST") { shownRow(id)?.let { it.threshold == 1400.1 && it.repeatIntervalSec == null } == true }

        // PUT: every 5 minutes, then GET.
        await("its row is drawn") { count(SourceAlertSectionTags.rowOpen(id)) == 1 }
        tap(SourceAlertSectionTags.rowOpen(id))
        assertTrue("the edit opened", sheetOpen())
        assertEquals("the futures edit title", 1, texts("달러선물 알림 수정"))
        sheetTitle("달러선물 알림 수정")
        assertEquals("the row's price on the 0.1 grid", "1400.1", threshold())
        repeat(RepeatInterval.FIVE_MINUTES)
        tapInSheet(SourceAlertEditorSheetTags.SAVE)
        await("the edit settled") { !sheetOpen() && server.writes().size == 2 }
        val every = server.writes()[1]
        assertEquals("PUT $PATH/$id", "${every.method} ${every.path}")
        assertEquals("only the repeat", mapOf("repeat_interval_sec" to "300"), body(every))
        reread("after the PUT to repeat") { shownRow(id)?.let { it.threshold == 1400.1 && it.repeatIntervalSec == 300 } == true }

        // PUT: back to once (JSON null), then GET.
        tap(SourceAlertSectionTags.rowOpen(id))
        assertTrue("the edit opened again", sheetOpen())
        repeat(null)
        tapInSheet(SourceAlertEditorSheetTags.SAVE)
        await("the second edit settled") { !sheetOpen() && server.writes().size == 3 }
        assertEquals("once is the repeat's JSON null", mapOf("repeat_interval_sec" to "null"), body(server.writes()[2]))
        reread("after the PUT to once") { shownRow(id)?.let { it.threshold == 1400.1 && it.repeatIntervalSec == null } == true }

        // The foreground delivery entry: the server fired the once alert and marked it; the push reaches the real registry.
        server.update(id, "is_enabled" to JsonPrimitive(false), "triggered" to JsonPrimitive(true))
        // The list read the delivery asks for is held, so the delivery's own mark and that read are seen apart.
        val hold = CountDownLatch(1).also { server.holdGets = it }
        val delivered = stampServer()
        val reads = server.gets().size
        val published = CopyOnWriteArrayList<() -> Boolean>()
        val process = object : LifecycleOwner {
            val registry: LifecycleRegistry = LifecycleRegistry.createUnsafe(this).also { it.currentState = Lifecycle.State.STARTED }
            override val lifecycle: Lifecycle get() = registry
        }
        val registry = onMain {
            AlertFamilyRefresherRegistry(
                families = listOf<() -> AlertLifecycleAdapter>({ owner }),
                lifecycle = { process.registry },
                postToMain = { action -> Handler(Looper.getMainLooper()).post { action() }; Unit },
                premium = premium,
                liveIdentity = { a1 },
                scope = CoroutineScope(SupervisorJob() + Dispatchers.Main).also { scopes += it },
                captureSourceUse = { access.acquire() },
                attachSourceKrx = access::withAvailableKrx
            ).also { it.start() }
        }
        AlertFamilyRefresherRegistry.krxDelivery = true
        AlertFamilyRefresherRegistry.deliverSourcePush(mapOf("type" to AlertFamilyRefresherRegistry.SOURCE_RATE_ALERT,
            "source" to SourceAlertKrxPolicy.SOURCE, "asset" to SourceAlertKrxPolicy.ASSET, "setting_id" to "$id",
            "is_repeat" to "false"), { registry }) { published += it }
        await("one publication") { published.size == 1 }
        assertTrue("its banner check holds", onMain { published.single()() })
        await("the full list is asked for again") { server.gets().drop(reads).any { it.asset == null } }
        await("the delivery itself marks the once row off and triggered") { shownRow(id)?.let { !it.isEnabled && it.triggered } == true }
        assertEquals("while that read's answer is held", false, adoptedAt(delivered))
        server.holdGets = null
        hold.countDown()
        await("then the read's answer is adopted") { adoptedAt(delivered) && shownRow(id)?.let { !it.isEnabled && it.triggered } == true }
        assertEquals("one publication only", 1, published.size)

        // DELETE, then GET.
        tap(SourceAlertSectionTags.delete(id))
        tapInSheet(SourceAlertSectionTags.DELETE_CONFIRM)
        await("the delete settled") { server.writes().size == 4 && id !in shownIds() }
        assertEquals("DELETE $PATH/$id", server.writes()[3].let { "${it.method} ${it.path}" })
        reread("after the DELETE") { shownIds() == setOf(1) }
        assertEquals("the round trip's writes", listOf("POST", "PUT", "PUT", "DELETE"), server.writes().map { it.method })

        // The dollar tab's history entry reads the 달러선물 asset through the production history assembly.
        server.log(historyJson(9, settingId = id, threshold = 1400.1, rate = 1400.2))
        assertEquals("premise: no history read yet", 0, server.logReads().size)
        tap(SourceHistoryTags.ENTRY)
        await("the 달러선물 history is read") { server.logReads().isNotEmpty() }
        await("its row is drawn") { count(SourceHistoryTags.ROW) == 1 }
        assertEquals("one read, of the 달러선물 asset", listOf<String?>(SourceAlertKrxPolicy.ASSET), server.logReads().map { it.asset })
        assertTrue("its row names the 달러선물", texts("달러선물") >= 1)
        assertEquals("the exchange alert is untouched", setOf(1), server.ids())
    }

    private companion object {
        const val PATH = "/api/source-notification-settings"
        const val LOGS_PATH = "/api/source-notification-logs"

        fun historyJson(id: Int, settingId: Int, threshold: Double, rate: Double): JsonObject = JsonObject(mapOf(
            "id" to JsonPrimitive(id), "setting_id" to JsonPrimitive(settingId), "source" to JsonPrimitive(SourceAlertKrxPolicy.SOURCE),
            "asset" to JsonPrimitive(SourceAlertKrxPolicy.ASSET), "condition" to JsonPrimitive("below"),
            "threshold" to JsonPrimitive(threshold), "triggered_rate" to JsonPrimitive(rate),
            "sent_at" to JsonPrimitive("2026-12-15T09:30:00+09:00")
        ))
        fun JsonObject.id(): Int = getValue("id").jsonPrimitive.int

        fun rowJson(id: Int, fields: JsonObject = JsonObject(emptyMap()), source: String = fields["source"]?.jsonPrimitive?.content ?: "upbit",
                    asset: String = fields["asset"]?.jsonPrimitive?.content ?: "usdt-krw", threshold: Double = 1400.0): JsonObject = JsonObject(mapOf(
            "id" to JsonPrimitive(id), "user_id" to JsonPrimitive("A"), "source" to JsonPrimitive(source),
            "asset" to JsonPrimitive(asset), "condition" to JsonPrimitive("below"), "threshold" to JsonPrimitive(threshold),
            "is_enabled" to JsonPrimitive(true), "triggered" to JsonPrimitive(false), "repeat_interval_sec" to JsonNull,
            "created_at" to JsonPrimitive("2026-12-15T09:%02d:00+09:00".format(id % 60)),
            "updated_at" to JsonPrimitive("2026-12-15T09:00:00+09:00"), "triggered_at" to JsonNull
        ) + fields)
    }
}
