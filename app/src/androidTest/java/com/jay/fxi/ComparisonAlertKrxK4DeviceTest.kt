package com.jay.fxi

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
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
import com.jay.fxi.data.alerts.AlertSettingsAccess
import com.jay.fxi.data.alerts.BankAlertSettingsState
import com.jay.fxi.data.alerts.ComparisonAlertKrxPolicy
import com.jay.fxi.data.alerts.ComparisonAlertSettingsOwner
import com.jay.fxi.data.alerts.ManualRefreshState
import com.jay.fxi.data.alerts.SourceAlertDraft
import com.jay.fxi.data.alerts.SourceAlertEdit
import com.jay.fxi.data.alerts.SourceAlertSaveRequest
import com.jay.fxi.data.alerts.SourceAlertSettingsState
import com.jay.fxi.data.alerts.comparisonCreate
import com.jay.fxi.data.alerts.comparisonDelete
import com.jay.fxi.data.alerts.comparisonSettingsGet
import com.jay.fxi.data.alerts.comparisonUpdate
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
import com.jay.fxi.data.local.RateRowPreferenceStore
import com.jay.fxi.data.local.SourceSelectionSnapshot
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
import com.jay.fxi.domain.model.TopicQuote
import com.jay.fxi.domain.model.TopicRates
import com.jay.fxi.domain.model.UserInfo
import com.jay.fxi.domain.repository.NewsRepository
import com.jay.fxi.service.NotificationCapability
import com.jay.fxi.service.readNotificationCapability
import com.jay.fxi.ui.alert.BankAlertSectionSource
import com.jay.fxi.ui.alert.BankAlertSectionSourceFactory
import com.jay.fxi.ui.alert.BankHistoryRead
import com.jay.fxi.ui.alert.BankHistoryWiring
import com.jay.fxi.ui.alert.BankHistoryWiringFactory
import com.jay.fxi.ui.alert.ComparisonAlertHistoryWiringFactory
import com.jay.fxi.ui.alert.ComparisonAlertSectionSourceFactory
import com.jay.fxi.ui.alert.ComparisonHistoryWiring
import com.jay.fxi.ui.alert.LocalNotificationPermissionEnvironment
import com.jay.fxi.ui.alert.NotificationPermissionEnvironment
import com.jay.fxi.ui.alert.OwnerComparisonSectionSource
import com.jay.fxi.ui.alert.SettingsSourceHistoryAccess
import com.jay.fxi.ui.alert.SourceAlertSectionSource
import com.jay.fxi.ui.alert.SourceAlertSectionSourceFactory
import com.jay.fxi.ui.alert.SourceHistoryFloor
import com.jay.fxi.ui.alert.SourceHistoryWiring
import com.jay.fxi.ui.alert.SourceHistoryWiringFactory
import com.jay.fxi.ui.alert.comparisonHistoryRead
import com.jay.fxi.ui.alert.productionSourceHistoryRead
import com.jay.fxi.ui.premium.PremiumTopicConsumer
import com.jay.fxi.ui.premium.view.PremiumTopicRoute
import com.jay.fxi.ui.viewmodel.NewsViewModel
import java.util.concurrent.CopyOnWriteArrayList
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
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import retrofit2.Retrofit

/**
 * K4 (S10-39) with the KRX switch on in this test only, on the emulator: the real route and comparison sections and holders,
 * the real comparison owner and `AlertSettingsAccess` with `KrxContestSwitch(true)` over the real snapshot authority,
 * repository, client and transport, the HTTP exchange ending at an in-process server that keeps rows and answers each verb as
 * the server does (nothing leaves the device). The display carries the K1 row access the session would publish.
 *
 * Under the KRX access the one GET (no tab) adopts the 달러선물 pairs of the two slots, the dollar-tab difference
 * (`usd`/`absolute`) and the tether kimchi (`tether`/`signed`, as the counter); their editors offer 달러선물 first, priced with one
 * decimal, and an add sends one POST of the pair. A withdrawal hides those rows at once, closes an opening that carries the leg
 * and sends and reads nothing; a regrant reads the list again. The real foreground delivery entry (`deliverComparisonPush` into
 * a registry over this owner) marks the once row, publishes once and reads the list again, and the dollar-tab difference's
 * history reads under the KRX use and names 달러선물.
 */
class ComparisonAlertKrxK4DeviceTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    private val t = Instant.parse("2026-12-15T01:00:00Z")
    private val a1 = AuthIdentityFence("A", 1L)
    private val o1 = TopicDisplayOwner(a1, 1L)
    private val fence = TopicSessionFence(a1, "e1", TopicGrantToken(1L))
    private val scopes = mutableListOf<CoroutineScope>()

    /** The process's deletion gate, at Empty for this test only and put back after it (as in SourceAlertKrxK3DeviceTest). */
    private val gateField = DeletionGate::class.java.getDeclaredField("process").apply { isAccessible = true }
    private val processGate: Any? = gateField.get(null)
    init { gateField.set(null, DeletionGate().also { it.restored(DeletionSnapshot.Empty) }) }
    private val rates = TopicRates().merge(listOf(
        TopicQuote("kb", "usd-krw", 1390.0, t), TopicQuote("hana", "usd-krw", 1391.0, t),
        TopicQuote("investing", "usd-krw", 1389.0, t), TopicQuote("upbit", "usdt-krw", 1401.0, t),
        TopicQuote("bithumb", "usdt-krw", 1402.0, t), TopicQuote("krx", "usd-krw-futures", 1397.5, t)))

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
            override fun setEnabled(id: Int, enabled: Boolean) = error("K4: no bank write")
            override fun add(draft: com.jay.fxi.data.alerts.BankAlertDraft): com.jay.fxi.data.alerts.BankAlertSaveRequest = error("K4: no bank write")
            override fun edit(id: Int, edit: com.jay.fxi.data.alerts.BankAlertEdit): com.jay.fxi.data.alerts.BankAlertSaveRequest = error("K4: no bank write")
            override val bankSelection = MutableStateFlow<com.jay.fxi.data.local.BankSelectionSnapshot>(com.jay.fxi.data.local.BankSelectionSnapshot.None)
            override suspend fun prepareBankSelection(identity: AuthIdentityFence) = Unit
            override fun delete(id: Int) = error("K4: no bank write")
        }
    }
    /** The source sections stay idle: this test is about the comparison sections. */
    private val sourceSection = SourceAlertSectionSourceFactory {
        object : SourceAlertSectionSource {
            override val settings = MutableStateFlow(SourceAlertSettingsState(AlertLoadPhase.Idle, null, null))
            override val manualRefresh = MutableStateFlow(ManualRefreshState())
            override val selection = MutableStateFlow<SourceSelectionSnapshot>(SourceSelectionSnapshot.None)
            override suspend fun prepareSelection(identity: AuthIdentityFence) = Unit
            override fun acceptAddedSource(identity: AuthIdentityFence, sourceCode: String) = Unit
            override fun ensure() {}
            override fun authoritative() {}
            override fun manual() {}
            override fun addAlert(draft: SourceAlertDraft): SourceAlertSaveRequest = error("K4: no source write")
            override fun editAlert(id: Int, edit: SourceAlertEdit): SourceAlertSaveRequest = error("K4: no source write")
            override fun setEnabled(id: Int, enabled: Boolean) = error("K4: no source write")
            override fun delete(id: Int) = error("K4: no source write")
        }
    }

    /** One request the server received; [query] is the request's query string, null when it has none. */
    private data class Received(val method: String, val path: String, val query: String?, val body: String)

    /** Keeps comparison rows by id and answers each verb as the server does; the logs GET filters by tab and kind. */
    private class Server : Interceptor {
        private val rows = linkedMapOf<Int, JsonObject>()
        private val logs = mutableListOf<JsonObject>()
        private var nextId = 1
        val received = CopyOnWriteArrayList<Received>()

        fun seed(vararg seeded: JsonObject) = synchronized(this) {
            for (row in seeded) {
                rows[row.id()] = row
                nextId = maxOf(nextId, row.id() + 1)
            }
        }
        fun ids(): Set<Int> = synchronized(this) { rows.keys.toSet() }
        /** The server's own change of a row, as when it fires a once alert. */
        fun update(id: Int, vararg fields: Pair<String, JsonPrimitive>) = synchronized(this) {
            rows[id] = JsonObject(rows.getValue(id) + fields)
        }
        fun log(vararg items: JsonObject) = synchronized(this) { logs += items }
        fun gets(): List<Received> = received.filter { it.method == "GET" && it.path == PATH }
        fun logReads(): List<Received> = received.filter { it.method == "GET" && it.path == LOGS_PATH }
        fun writes(): List<Received> = received.filter { it.method != "GET" }

        override fun intercept(chain: Interceptor.Chain): Response {
            val request = chain.request()
            val body = request.body?.let { b -> Buffer().also { b.writeTo(it) }.readUtf8() }.orEmpty()
            val r = Received(request.method, request.url.encodedPath, request.url.encodedQuery, body)
            received += r
            val (code, text) = synchronized(this) { handle(r, request.url.queryParameter("tab"), request.url.queryParameter("diff_type")) }
            return Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(code).message(if (code < 300) "OK" else "Error")
                .body(text.toResponseBody("application/json".toMediaType())).build()
        }

        private fun handle(r: Received, tab: String?, kind: String?): Pair<Int, String> {
            val id = r.path.removePrefix(PATH).removePrefix("/").toIntOrNull()
            return when (r.method) {
                "GET" -> if (r.path == LOGS_PATH) {
                    val listed = logs.filter { (tab == null || it.text("tab") == tab) && (kind == null || it.text("diff_type") == kind) }
                    200 to """{"logs":[${listed.joinToString(",")}],"total_count":${listed.size}}"""
                } else {
                    val listed = rows.values.filter { tab == null || it.text("tab") == tab }
                    200 to """{"alerts":[${listed.joinToString(",")}],"total_count":${listed.size}}"""
                }
                "POST" -> {
                    val row = rowJson(nextId++, Json.parseToJsonElement(r.body).jsonObject)
                    rows[row.id()] = row
                    200 to row.toString()
                }
                "PUT" -> rows[id]?.let { old -> JsonObject(old + Json.parseToJsonElement(r.body).jsonObject) }
                    ?.also { rows[id!!] = it }?.let { 200 to it.toString() } ?: (404 to """{"detail":"not found"}""")
                "DELETE" -> if (id != null && rows.remove(id) != null) 204 to "" else 404 to """{"detail":"not found"}"""
                else -> 405 to "{}"
            }
        }
    }

    private val server = Server()
    /** The session's KRX row access as a screen holds it; a withdrawal turns it off before the next publication. */
    private val krxGranted = AtomicBoolean(true)
    private val rowAccess: () -> Boolean = { krxGranted.get() }
    private fun displayed(access: (() -> Boolean)?) = TopicDisplayState(o1, rates, false, TopicConnectionDisplay.OPEN,
        rowAccess = access, rowQuoteCurrent = access != null, tetherReceived = true)
    private val display = MutableStateFlow(displayed(rowAccess))
    private val focus = MutableStateFlow<OwnedTopicFocus?>(OwnedTopicFocus(a1, FreeTab.USD))
    private val premium = MutableStateFlow(OwnedPremiumAccess("A", 1L, PremiumAccessState.PremiumConfirmed))
    private val accessRevisions = MutableStateFlow(0L)
    @Volatile private var snapshot = snapshotOf(krx = true)
    private lateinit var owner: ComparisonAlertSettingsOwner
    private lateinit var access: AlertSettingsAccess
    private lateinit var repository: AlertRepository
    private lateinit var consumer: PremiumTopicConsumer
    private val env = NotificationPermissionEnvironment(
        admitted = { true },
        liveIdentity = { a1 },
        premium = MutableStateFlow(OwnedPremiumAccess(a1.uid, a1.authGeneration, PremiumAccessState.PremiumConfirmed)),
        displayed = MutableStateFlow(NotificationCapability.GRANTED),
        onRequestResult = { false },
        onAlreadyGranted = { true }
    )
    private val comparisonSection = ComparisonAlertSectionSourceFactory { OwnerComparisonSectionSource(owner) }
    private val comparisonHistory = ComparisonAlertHistoryWiringFactory {
        ComparisonHistoryWiring(access, comparisonHistoryRead(repository), accessRevisions, MutableStateFlow(0L))
    }
    private val history = BankHistoryWiringFactory { _, _ ->
        BankHistoryWiring(object : BankHistoryAccess {
            override fun acquire(owner: TopicDisplayOwner): BankHistoryUse? = null
            override fun admits(use: BankHistoryUse) = false
        }, BankHistoryRead { _, _, _ -> awaitCancellation() }, MutableStateFlow(0L), MutableStateFlow(0L))
    }

    /** The general use standing; [krx] adds the effective KRX capability (K3/K4 owner tests' snapshot). */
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
        repository = AlertRepository(AuthenticatedApiClient(retrofit.create(AuthenticatedApiService::class.java),
            AuthenticatedTransport(tokens, admitted = { true }), wireJson))
        val authority = SnapshotTopicUseAuthority { snapshot }
        // The protected admission is open here: it is not what this test is about (the process gate above stands at Empty).
        access = AlertSettingsAccess(tokens::currentIdentityFence, { fence }, authority, { premium.value }, { true },
            { true }, authority, KrxContestSwitch(true))
        val floor = AlertRateLimitFloor(SystemClock::elapsedRealtime)
        val sourceHistory = SourceHistoryWiringFactory { _, displayOwner ->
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
            // Every PUT and DELETE in this class is on a 달러선물 row: each must ride the KRX use the list was adopted with.
            val put = comparisonUpdate(repository)
            val delete = comparisonDelete(repository)
            owner = ComparisonAlertSettingsOwner(comparisonSettingsGet(repository), access, { a1 }, premium, accessRevisions,
                main, { delay(it) }, { 0.0 }, comparisonCreate(repository),
                put = { use, id, request, guard ->
                    assertEquals("PUT uses the adopted KRX grant", checkNotNull(owner.state.value.krx), use.krx)
                    put(use, id, request, guard)
                },
                remove = { use, id, guard ->
                    assertEquals("DELETE uses the adopted KRX grant", checkNotNull(owner.state.value.krx), use.krx)
                    delete(use, id, guard)
                })
            consumer = PremiumTopicConsumer(display, focus, { a1 }, NoRowPreferences(),
                { o, tab -> focus.value = OwnedTopicFocus(o, tab) }, { }, { _, _ -> }, main)
            owner.onForeground(false)
        }
        await("the first GET is adopted under the KRX use") { onMain { owner.state.value.let { it.adopted != null && it.krx != null } } }
        val vm = NewsViewModel(NoNews())
        rule.setContent {
            CompositionLocalProvider(LocalNotificationPermissionEnvironment provides env) {
                PremiumTopicRoute(consumer = consumer, identity = a1, isActive = true, newsViewModel = vm,
                    userInfo = UserInfo("A", null, null, null, AuthProvider.entries.first()), onSignOut = {},
                    settingsContent = { _, _, _, _ -> }, graphHost = null, bankHistoryWiring = history,
                    bankAlertSectionSourceFactory = Bank(), sourceAlertSectionSourceFactory = sourceSection,
                    sourceHistoryWiring = sourceHistory,
                    comparisonAlertSectionSourceFactory = comparisonSection, comparisonHistoryWiring = comparisonHistory)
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
    /** Text nodes under a node tagged [tag] that show [text] (exactly, unless [substring]). */
    private fun textsUnder(tag: String, text: String, substring: Boolean = false) =
        rule.onAllNodes(hasAnyAncestor(hasTestTag(tag)) and hasText(text, substring = substring), useUnmergedTree = true)
            .fetchSemanticsNodes().size
    /** The node's own click action, run on Main (the editor route test's way: no scrolling, no hit testing). */
    private fun tap(tag: String) {
        val nodes = rule.onAllNodesWithTag(tag, useUnmergedTree = true).fetchSemanticsNodes()
        assertEquals("one node tagged $tag", 1, nodes.size)
        val click = nodes.single().config.getOrNull(SemanticsActions.OnClick)?.action
        assertNotNull("$tag is clickable", click)
        rule.runOnUiThread { click!!() }
        rule.waitForIdle()
    }
    private fun sheetOpen() = count("comparison-editor") == 1
    /** A read that must not happen: a second of quiet after the screen settles, and the GET count is still [before]. */
    private fun noRead(label: String, before: Int) {
        rule.waitForIdle()
        SystemClock.sleep(1_000)
        rule.waitForIdle()
        assertEquals(label, before, server.gets().size)
    }
    private fun body(r: Received): Map<String, String> = Json.parseToJsonElement(r.body).jsonObject.mapValues { it.value.toString() }
    private fun shownIds(): Set<Int> = onMain { owner.state.value.adopted?.rows.orEmpty().map { it.id }.toSet() }
    private fun withdraw() {
        krxGranted.set(false)
        rule.runOnUiThread {
            // The capability hold comes: its invalidations move, so the old KRX use never stands again.
            snapshot = snapshotOf(krx = false).copy(
                revision = snapshot.revision + 1L,
                capabilityInvalidations = snapshot.capabilityInvalidations + 1L
            )
            accessRevisions.value++
            display.value = displayed(null)
        }
    }
    private fun regrant() {
        krxGranted.set(true)
        rule.runOnUiThread {
            // ... and goes: a new permit over the moved invalidations, another KRX generation.
            snapshot = snapshotOf(krx = true).copy(
                revision = snapshot.revision + 1L,
                krxPermitSeq = snapshot.capabilityInvalidations + 1L,
                capabilityInvalidations = snapshot.capabilityInvalidations
            )
            accessRevisions.value++
            display.value = displayed(rowAccess)
        }
    }

    /** The dialog or sheet button labelled [label]: exactly one clickable node, its own click action run on Main. */
    private fun button(label: String) {
        val nodes = rule.onAllNodes(hasText(label) and hasClickAction()).fetchSemanticsNodes()
        assertEquals("one clickable '$label'", 1, nodes.size)
        val click = nodes.single().config.getOrNull(SemanticsActions.OnClick)?.action
        assertNotNull("'$label' is clickable", click)
        rule.runOnUiThread { click!!() }
        rule.waitForIdle()
    }
    private fun shown(text: String) = rule.onAllNodes(hasText(text)).fetchSemanticsNodes().size
    private fun row(id: Int) = onMain { owner.state.value.adopted?.rows?.singleOrNull { it.id == id } }
    /** The section's refresh: one more GET, and its response adopted (the server moved [id]'s threshold to 4.0 first). */
    private fun readAgain(kind: String, id: Int) {
        val reads = server.gets().size
        server.update(id, "threshold" to JsonPrimitive(4.0))
        tap("comparison-$kind-refresh")
        await("the refresh response was adopted") { row(id)?.threshold == 4.0 }
        assertEquals("one more GET", reads + 1, server.gets().size)
        assertNull("the read has no tab", server.gets().last().query)
    }

    @Test fun k4_on_theDollarDifferenceListsAddsAndGoesWithItsAccess_andARegrantReadsItAgain() {
        start(rowJson(1, tab = "usd", kind = "absolute", left = "kb" to "usd-krw", right = "hana" to "usd-krw"),
            rowJson(2, tab = "usd", kind = "absolute", left = KRX, right = "kb" to "usd-krw"),
            rowJson(3, tab = "tether", kind = "signed", left = "upbit" to "usdt-krw", right = KRX))
        assertEquals("one GET, without a tab, under the KRX use", listOf(null as String?), server.gets().map { it.query })
        assertEquals("all three adopted", setOf(1, 2, 3), shownIds())

        // The dollar tab's difference section lists the 달러선물 row under its label.
        await("the general row is drawn") { count("comparison-row-1") == 1 }
        await("the 달러선물 row is drawn") { count("comparison-row-2") == 1 }
        assertTrue("named 달러선물", textsUnder("comparison-row-2", "달러선물", substring = true) >= 1)

        // The add: 달러선물 offered first with one decimal; the pair goes out in one POST.
        tap("comparison-absolute-add")
        await("the add opened") { sheetOpen() }
        assertEquals("the 달러선물 cell", 1, count("comparison-pick-krx"))
        assertEquals("its price with one decimal", 1, textsUnder("comparison-caption-krx", "1397.5"))
        assertEquals("its name", 1, textsUnder("comparison-caption-krx", "달러선물"))
        tap("comparison-pick-krx")
        tap("comparison-pick-hana")
        tap("comparison-save")
        await("the add settled") { !sheetOpen() && shownIds().size == 4 }
        val post = server.writes().single()
        assertEquals("POST $PATH", "${post.method} ${post.path}")
        val sent = body(post)
        assertEquals(listOf("\"usd\"", "\"absolute\"", "\"krx\"", "\"usd-krw-futures\"", "\"hana\"", "\"usd-krw\""),
            listOf(sent["tab"], sent["diff_type"], sent["left_source"], sent["left_asset"], sent["right_source"], sent["right_asset"]))
        val added = (shownIds() - setOf(1, 2, 3)).single()
        await("the added row is drawn") { count("comparison-row-$added") == 1 }

        // The withdrawal: the 달러선물 rows go at once, nothing is written or read, the general row stays.
        val gets = server.gets().size
        withdraw()
        await("the 달러선물 rows are gone") { count("comparison-row-2") == 0 && count("comparison-row-$added") == 0 }
        await("the owner holds no 달러선물 row") { onMain { owner.state.value.krx } == null && shownIds() == setOf(1) }
        assertEquals("the general row stays", 1, count("comparison-row-1"))
        assertEquals("a withdrawal sends no write", 1, server.writes().size)
        assertEquals("and deletes nothing on the server", setOf(1, 2, 3, added), server.ids())
        noRead("a withdrawal reads nothing", gets)

        // Without the use the add offers no 달러선물.
        tap("comparison-absolute-add")
        await("the add opened") { sheetOpen() }
        assertEquals("no 달러선물 cell", 0, count("comparison-pick-krx"))
        tap("comparison-pick-kb")
        assertEquals("still nothing written", 1, server.writes().size)

        // The regrant: the list is read again in the new scope and the 달러선물 rows come back.
        val regets = server.gets().size
        regrant()
        await("a GET in the new scope") { server.gets().size > regets }
        await("the 달러선물 scope is back") { onMain { owner.state.value.krx } != null && shownIds() == setOf(1, 2, 3, added) }
        await("the 달러선물 row is drawn again") { count("comparison-row-2") == 1 }
        assertEquals("still nothing written", 1, server.writes().size)
    }

    @Test fun k4_on_theKimchiCounterIsOffered_andAWithdrawalClosesTheOpenAddCarryingIt() {
        start(rowJson(3, tab = "tether", kind = "signed", left = "upbit" to "usdt-krw", right = KRX),
            rowJson(4, tab = "tether", kind = "signed", left = "upbit" to "usdt-krw", right = "investing" to "usd-krw"))
        rule.runOnUiThread { focus.value = OwnedTopicFocus(a1, FreeTab.TETHER) }
        await("the 달러선물 kimchi row is drawn") { count("comparison-row-3") == 1 }
        await("the general kimchi row is drawn") { count("comparison-row-4") == 1 }

        tap("comparison-signed-add")
        await("the add opened") { sheetOpen() }
        assertEquals("the 달러선물 counter cell", 1, count("comparison-pick-krx"))
        assertEquals("its price with one decimal", 1, textsUnder("comparison-caption-krx", "1397.5"))
        tap("comparison-pick-upbit")
        tap("comparison-pick-krx")

        // The withdrawal under the open sheet: the sheet carrying the leg goes, and the add is never sent.
        val gets = server.gets().size
        withdraw()
        await("its sheet is gone") { !sheetOpen() }
        await("the 달러선물 row is gone") { count("comparison-row-3") == 0 }
        assertEquals("the general row stays", 1, count("comparison-row-4"))
        noRead("a withdrawal reads nothing", gets)
        assertEquals("nothing was written", emptyList<Received>(), server.writes())
        assertEquals("the server keeps both", setOf(3, 4), server.ids())
    }

    @Test fun k4_on_aForegroundDeliveryMarksTheOnceRow_andTheDifferenceHistoryReadsTheFuturesPair() {
        start(rowJson(103, tab = "usd", kind = "absolute", left = KRX, right = "hana" to "usd-krw"),
            rowJson(107, tab = "usd", kind = "absolute", left = "kb" to "usd-krw", right = "hana" to "usd-krw"))
        await("the 달러선물 row is drawn") { count("comparison-row-103") == 1 }

        // The foreground delivery entry: the server fired the once alert and marked it; the push reaches the real registry.
        server.update(103, "is_enabled" to JsonPrimitive(false), "triggered" to JsonPrimitive(true))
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
        AlertFamilyRefresherRegistry.deliverComparisonPush(mapOf("type" to AlertFamilyRefresherRegistry.COMPARISON_ALERT,
            "setting_id" to "103", "tab" to "usd", "diff_type" to "absolute", "left_source" to KRX.first,
            "left_asset" to KRX.second, "right_source" to "hana", "right_asset" to "usd-krw", "is_repeat" to "false"),
            { registry }) { published += it }
        await("one publication") { published.size == 1 }
        assertTrue("its banner check holds", onMain { published.single()() })
        await("the once row reads off and triggered") {
            onMain { owner.state.value.adopted?.rows?.singleOrNull { it.id == 103 }?.let { !it.isEnabled && it.triggered } } == true
        }
        await("and the list is read again") { server.gets().size > reads }
        assertEquals("one publication only", 1, published.size)
        assertEquals("a delivery writes nothing", emptyList<Received>(), server.writes())

        // The difference history reads under the KRX use, keeps the 달러선물 entry and names it.
        server.log(historyJson(9, settingId = 103))
        assertEquals("premise: no history read yet", 0, server.logReads().size)
        tap("comparison-absolute-history")
        await("the history is read") { server.logReads().isNotEmpty() }
        await("its row is drawn") { count("comparison-history-row") == 1 }
        val read = server.logReads().single().query.orEmpty()
        assertTrue("the dollar difference's read: $read", "tab=usd" in read && "diff_type=absolute" in read)
        assertTrue("its row names 달러선물", textsUnder("comparison-history-row", "달러선물", substring = true) >= 1)
        assertTrue("with one decimal", textsUnder("comparison-history-row", "1397.5", substring = true) >= 1)
        assertNull("the history writes nothing", server.writes().firstOrNull())
    }

    @Test fun k4_on_theDollarFuturesRowIsEditedToggledAndDeletedUnderItsUse() {
        start(rowJson(2, JsonObject(mapOf("is_enabled" to JsonPrimitive(false))), tab = "usd", kind = "absolute",
                left = KRX, right = "kb" to "usd-krw"),
            rowJson(1, tab = "usd", kind = "absolute", left = "kb" to "usd-krw", right = "hana" to "usd-krw"))
        await("the 달러선물 row is drawn") { count("comparison-row-2") == 1 }
        assertEquals("premise: it starts off", false, row(2)?.isEnabled)

        // The edit: the sheet opens on the 달러선물 pair; its save, the condition flipped to 이하, turns the row on in one PUT.
        tap("comparison-edit-2")
        await("the edit opened") { sheetOpen() }
        assertEquals("the 달러선물 cell is offered", 1, count("comparison-pick-krx"))
        tap("comparison-condition")
        tap("comparison-save")
        await("the edit settled") { !sheetOpen() && server.writes().size == 1 && row(2)?.isEnabled == true }
        val edit = server.writes().single()
        assertEquals("PUT $PATH/2", "${edit.method} ${edit.path}")
        assertEquals("turned on", "true", body(edit)["is_enabled"])
        assertEquals("condition edited", "\"lte\"", body(edit)["operator"])

        // The read again keeps the 달러선물 row under the KRX use.
        readAgain("absolute", 2)
        await("kept under the KRX use") { onMain { owner.state.value.krx } != null && shownIds() == setOf(1, 2) }

        // The toggle: one PUT turns it off. The switch moves at once; the wait is for its response (the server's updated_at),
        // so the delete never meets the toggle still queued.
        server.update(2, "updated_at" to JsonPrimitive(t.toString()))
        tap("comparison-toggle-2")
        await("the toggle response was adopted") {
            server.writes().size == 2 && row(2)?.let { !it.isEnabled && it.updatedAt == t } == true
        }
        val toggle = server.writes()[1]
        assertEquals("PUT $PATH/2", "${toggle.method} ${toggle.path}")
        assertEquals("turned off", "false", body(toggle)["is_enabled"])

        // The delete: confirmed once, one DELETE; the row leaves the screen and the server, the general row stays.
        tap("comparison-delete-2")
        await("the confirmation is shown") { shown("비교 알림을 삭제할까요?") == 1 }
        // A delete publishes twice: the row hidden at once, then the queue drained after the response; wait for both.
        val beforeDelete = onMain { owner.publications }
        button("삭제")
        await("the delete settled") {
            onMain { owner.publications >= beforeDelete + 2 } &&
                server.writes().size == 3 && count("comparison-row-2") == 0
        }
        val delete = server.writes()[2]
        assertEquals("DELETE $PATH/2", "${delete.method} ${delete.path}")
        assertEquals("the server keeps the general row", setOf(1), server.ids())
        assertEquals("the general row stays", 1, count("comparison-row-1"))
    }

    @Test fun k4_on_theKimchiFuturesCounterIsAddedReadToggledEditedAndDeleted_andAWithdrawalClosesItsHistory() {
        start(rowJson(3, tab = "tether", kind = "signed", left = "bithumb" to "usdt-krw", right = KRX))
        rule.runOnUiThread { focus.value = OwnedTopicFocus(a1, FreeTab.TETHER) }
        await("the 달러선물 kimchi row is drawn") { count("comparison-row-3") == 1 }

        // The add: upbit against 달러선물 goes out in one POST, in the user's order.
        tap("comparison-signed-add")
        await("the add opened") { sheetOpen() }
        tap("comparison-pick-upbit")
        tap("comparison-pick-krx")
        tap("comparison-save")
        await("the add settled") { !sheetOpen() && shownIds().size == 2 }
        val post = server.writes().single()
        assertEquals("POST $PATH", "${post.method} ${post.path}")
        val sent = body(post)
        assertEquals(listOf("\"tether\"", "\"signed\"", "\"upbit\"", "\"usdt-krw\"", "\"krx\"", "\"usd-krw-futures\""),
            listOf(sent["tab"], sent["diff_type"], sent["left_source"], sent["left_asset"], sent["right_source"], sent["right_asset"]))
        val added = (shownIds() - 3).single()
        await("the added row is drawn") { count("comparison-row-$added") == 1 }

        // The read again keeps both 달러선물 rows.
        readAgain("signed", added)
        await("both kept under the KRX use") { onMain { owner.state.value.krx } != null && shownIds() == setOf(3, added) }

        // The toggle turns the new row off (its response adopted before the edit); the edit's save, the condition flipped to
        // 이하, turns it back on. One PUT each.
        server.update(added, "updated_at" to JsonPrimitive(t.toString()))
        tap("comparison-toggle-$added")
        await("the toggle response was adopted") {
            server.writes().size == 2 && row(added)?.let { !it.isEnabled && it.updatedAt == t } == true
        }
        assertEquals("PUT $PATH/$added", server.writes()[1].let { "${it.method} ${it.path}" })
        assertEquals("turned off", "false", body(server.writes()[1])["is_enabled"])
        tap("comparison-edit-$added")
        await("the edit opened") { sheetOpen() }
        assertEquals("the 달러선물 counter is offered", 1, count("comparison-pick-krx"))
        tap("comparison-condition")
        tap("comparison-save")
        await("the edit settled") { !sheetOpen() && server.writes().size == 3 && row(added)?.isEnabled == true }
        val edit = server.writes()[2]
        assertEquals("PUT $PATH/$added", "${edit.method} ${edit.path}")
        assertEquals("turned on", "true", body(edit)["is_enabled"])
        assertEquals("condition edited", "\"lte\"", body(edit)["operator"])

        // The kimchi history reads under the KRX use and names its counter.
        server.log(kimchiHistoryJson(11, settingId = added))
        assertEquals("premise: no history read yet", 0, server.logReads().size)
        tap("comparison-signed-history")
        await("the history is read") { server.logReads().isNotEmpty() }
        await("its row is drawn") { count("comparison-history-row") == 1 }
        val historyQuery = "tab=tether&diff_type=signed&limit=100"
        assertEquals("the kimchi read", historyQuery, server.logReads().single().query)
        assertTrue("its row names 달러선물", textsUnder("comparison-history-row", "달러선물", substring = true) >= 1)
        assertTrue("with one decimal", textsUnder("comparison-history-row", "1397.5", substring = true) >= 1)

        // The withdrawal closes the open history and the 달러선물 row; nothing is read or written.
        val gets = server.gets().size
        val priorKrx = checkNotNull(onMain { owner.state.value.krx })
        withdraw()
        await("the history sheet is gone") { count("comparison-history-sheet") == 0 }
        await("the 달러선물 row is gone") { count("comparison-row-$added") == 0 }
        noRead("a withdrawal reads nothing", gets)
        assertEquals("nor the history again", 1, server.logReads().size)
        assertEquals("nothing more written", 3, server.writes().size)

        // The regrant is another KRX generation: one list GET adopts it; the closed history stays closed and unread.
        regrant()
        await("the list is adopted under a new KRX grant") {
            onMain { owner.state.value.krx?.let { it != priorKrx } == true } &&
                count("comparison-row-$added") == 1
        }
        noRead("one list GET on regrant", gets + 1)
        assertNull("the regrant GET has no tab", server.gets().last().query)
        assertEquals("the history stays closed", 0, count("comparison-history-sheet"))
        assertEquals("and unread", 1, server.logReads().size)
        assertEquals("still nothing more written", 3, server.writes().size)

        // Reopened under the new grant, the history reads again and names its counter.
        tap("comparison-signed-history")
        await("reopened history adopts the futures row") { count("comparison-history-row") == 1 }
        assertEquals("one new history GET", listOf(historyQuery, historyQuery), server.logReads().map { it.query })
        assertTrue("the reopened row names 달러선물", textsUnder("comparison-history-row", "달러선물", substring = true) >= 1)
        button("닫기")
        await("the reopened history closes") { count("comparison-history-sheet") == 0 }

        // The delete of the added row under the new grant: confirmed once, one DELETE; the seeded row stays.
        tap("comparison-delete-$added")
        await("the confirmation is shown") { shown("김프 알림을 삭제할까요?") == 1 }
        // A delete publishes twice: the row hidden at once, then the queue drained after the response; wait for both.
        val beforeDelete = onMain { owner.publications }
        button("삭제")
        await("the delete settled") {
            onMain { owner.publications >= beforeDelete + 2 } &&
                server.writes().size == 4 && server.ids() == setOf(3) && count("comparison-row-$added") == 0
        }
        assertEquals("DELETE $PATH/$added", server.writes()[3].let { "${it.method} ${it.path}" })
    }

    private companion object {
        const val PATH = "/api/comparison-alerts"
        const val LOGS_PATH = "/api/comparison-notification-logs"
        val KRX: Pair<String, String> = ComparisonAlertKrxPolicy.LEG

        fun JsonObject.id(): Int = getValue("id").jsonPrimitive.int
        fun JsonObject.text(key: String): String? = get(key)?.jsonPrimitive?.content

        fun rowJson(id: Int, fields: JsonObject = JsonObject(emptyMap()), tab: String = fields.text("tab") ?: "usd",
                    kind: String = fields.text("diff_type") ?: "absolute",
                    left: Pair<String, String> = (fields.text("left_source") ?: "kb") to (fields.text("left_asset") ?: "usd-krw"),
                    right: Pair<String, String> = (fields.text("right_source") ?: "hana") to (fields.text("right_asset") ?: "usd-krw")
        ): JsonObject = JsonObject(mapOf(
            "id" to JsonPrimitive(id), "user_id" to JsonPrimitive("A"), "tab" to JsonPrimitive(tab),
            "left_source" to JsonPrimitive(left.first), "left_asset" to JsonPrimitive(left.second),
            "right_source" to JsonPrimitive(right.first), "right_asset" to JsonPrimitive(right.second),
            "diff_type" to JsonPrimitive(kind), "operator" to JsonPrimitive("gte"), "threshold" to JsonPrimitive(3.0),
            "is_enabled" to JsonPrimitive(true), "triggered" to JsonPrimitive(false), "repeat_interval_sec" to JsonNull,
            "last_notified_spread" to JsonNull,
            "created_at" to JsonPrimitive("2026-12-15T09:%02d:00+09:00".format(id % 60)),
            "updated_at" to JsonPrimitive("2026-12-15T09:00:00+09:00")
        ) + fields)

        /** A delivered dollar difference of 달러선물 against Hana, as the server logs it. */
        fun historyJson(id: Int, settingId: Int): JsonObject = JsonObject(mapOf(
            "id" to JsonPrimitive(id), "setting_id" to JsonPrimitive(settingId), "tab" to JsonPrimitive("usd"),
            "left_source" to JsonPrimitive(KRX.first), "left_asset" to JsonPrimitive(KRX.second),
            "right_source" to JsonPrimitive("hana"), "right_asset" to JsonPrimitive("usd-krw"),
            "diff_type" to JsonPrimitive("absolute"), "operator" to JsonPrimitive("gte"), "threshold" to JsonPrimitive(3.0),
            "left_rate" to JsonPrimitive(1397.5), "right_rate" to JsonPrimitive(1391.0), "spread" to JsonPrimitive(6.5),
            "left_observed_at" to JsonNull, "right_observed_at" to JsonNull, "is_repeat" to JsonPrimitive(false),
            "sent_at" to JsonPrimitive("2026-12-15T09:30:00+09:00")
        ))

        /** A delivered kimchi spread of upbit against 달러선물, as the server logs it. */
        fun kimchiHistoryJson(id: Int, settingId: Int): JsonObject = JsonObject(mapOf(
            "id" to JsonPrimitive(id), "setting_id" to JsonPrimitive(settingId), "tab" to JsonPrimitive("tether"),
            "left_source" to JsonPrimitive("upbit"), "left_asset" to JsonPrimitive("usdt-krw"),
            "right_source" to JsonPrimitive(KRX.first), "right_asset" to JsonPrimitive(KRX.second),
            "diff_type" to JsonPrimitive("signed"), "operator" to JsonPrimitive("gte"), "threshold" to JsonPrimitive(3.0),
            "left_rate" to JsonPrimitive(1401.0), "right_rate" to JsonPrimitive(1397.5), "spread" to JsonPrimitive(3.5),
            "left_observed_at" to JsonNull, "right_observed_at" to JsonNull, "is_repeat" to JsonPrimitive(false),
            "sent_at" to JsonPrimitive("2026-12-15T09:40:00+09:00")
        ))
    }
}
