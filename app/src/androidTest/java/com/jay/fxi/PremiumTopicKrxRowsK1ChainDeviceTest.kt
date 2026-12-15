package com.jay.fxi

import android.os.SystemClock
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.test.platform.app.InstrumentationRegistry
import com.jay.fxi.admission.DeletionGate
import com.jay.fxi.data.alerts.AlertLoadPhase
import com.jay.fxi.data.alerts.BankAlertSettingsState
import com.jay.fxi.data.alerts.ManualRefreshState
import com.jay.fxi.data.auth.AccessOrderSequence
import com.jay.fxi.data.auth.AuthCredentialRecoveryStream
import com.jay.fxi.data.auth.AuthFenceStream
import com.jay.fxi.data.auth.AuthIdentityFence
import com.jay.fxi.data.auth.AuthSnapshot
import com.jay.fxi.data.entitlements.DataStoreAccessEpochStore
import com.jay.fxi.data.entitlements.DeletionSnapshot
import com.jay.fxi.data.entitlements.EntitlementsIdentity
import com.jay.fxi.data.entitlements.EntitlementsOutcome
import com.jay.fxi.data.entitlements.EntitlementsResult
import com.jay.fxi.data.entitlements.EntitlementsSource
import com.jay.fxi.data.entitlements.EpochIdGenerator
import com.jay.fxi.data.entitlements.IdentityStep
import com.jay.fxi.data.entitlements.KrxContestSwitch
import com.jay.fxi.data.entitlements.PremiumAccessCoordinator
import com.jay.fxi.data.entitlements.PremiumAccessTopicGrantIssuer
import com.jay.fxi.data.entitlements.ProbeJitter
import com.jay.fxi.data.entitlements.RecheckClock
import com.jay.fxi.data.entitlements.RefreshIntent
import com.jay.fxi.data.entitlements.SnapshotTopicUseAuthority
import com.jay.fxi.data.entitlements.UnimplementedScopePurger
import com.jay.fxi.data.local.FreeTabStore
import com.jay.fxi.data.local.RateRowPreferenceStore
import com.jay.fxi.data.remote.ElapsedRealtimeTopicCommandClock
import com.jay.fxi.data.remote.TopicBootstrapFloor
import com.jay.fxi.data.remote.TopicCommandCredentials
import com.jay.fxi.data.remote.TopicForegroundStream
import com.jay.fxi.data.remote.TopicFrameDecoder
import com.jay.fxi.data.remote.TopicRuntimeFactory
import com.jay.fxi.data.remote.TopicRuntimeOwner
import com.jay.fxi.data.remote.TopicSnapshotOutcome
import com.jay.fxi.data.remote.dto.TopicSubscribeRequest
import com.jay.fxi.domain.model.AuthProvider
import com.jay.fxi.domain.model.FreeTab
import com.jay.fxi.domain.model.NewsItem
import com.jay.fxi.domain.model.RateRowList
import com.jay.fxi.domain.model.RateRowPreference
import com.jay.fxi.domain.model.UserInfo
import com.jay.fxi.domain.repository.NewsRepository
import com.jay.fxi.ui.alert.BankAlertSectionSource
import com.jay.fxi.ui.alert.BankAlertSectionSourceFactory
import com.jay.fxi.ui.alert.CountingSourceAlertSection
import com.jay.fxi.ui.alert.CountingSourceHistoryWiring
import com.jay.fxi.ui.premium.view.PremiumTopicRoute
import com.jay.fxi.ui.premium.view.PremiumTopicTags
import com.jay.fxi.ui.viewmodel.NewsViewModel
import java.io.File
import java.util.Collections
import java.util.UUID
import java.util.concurrent.ConcurrentLinkedQueue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.Clock
import kotlinx.datetime.Instant
import kotlinx.serialization.json.Json
import okhttp3.Request
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test

/**
 * K1 b1, end to end on a device (2026-12-15, the approved plan's Q3; Astra K1_IMPL r2 Ⓒ): the real PAC with the KRX switch on in
 * this test only — one `KrxContestSwitch(true)`, shared with the runtime factory's desired producer — the real topic runtime and
 * session, the runtime owner's real consumer and presenter, and the real `PremiumTopicRoute` at 360dp. Only the entitlement answer,
 * the socket, the REST bootstrap, credentials and stores are doubles; nothing here sets a K1 display field.
 *
 * Without the capability both tabs show bank quotes and omit KRX from the table and sheet. Granting it on the same screen
 * adds the dollar row at the close, then the tether row after a tether delivery. Revoking it closes the open sheet and removes
 * the row without a write. A late frame draws nothing. After regrant, the USD row waits for a fresh close and both tabs recover.
 * Before that close, `owner.consumer.state.value.ui.rowAccess` on USD must differ from the revoked access and return true.
 */
class PremiumTopicKrxRowsK1ChainDeviceTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    private companion object {
        const val USD = "fx:usd-krw"
        const val TETHER = "usdt:krw"
        const val KRX = "krx:usd-krw-futures"
    }

    private val a1 = AuthIdentityFence("A", 1L)
    private val scopes = Collections.synchronizedList(mutableListOf<CoroutineScope>())
    private fun newScope() = CoroutineScope(SupervisorJob() + Dispatchers.Default.limitedParallelism(1)).also { scopes += it }
    private val storeDir = File(InstrumentationRegistry.getInstrumentation().targetContext.cacheDir, "k1-chain-${UUID.randomUUID()}")

    /**
     * The process's deletion gate. App-owned services are off in this instrumentation process, so the application never
     * reads the deletion record and the gate stays `Reading`, which keeps the owner's runtime offline. For this test only, a
     * gate at Empty is installed in @Before, before owner.start() and the first transport. Teardown restores the original
     * gate even if cancelling a scope fails. With the services off the application installs no open callback.
     */
    private val gateField = DeletionGate::class.java.getDeclaredField("process").apply { isAccessible = true }
    private val processGate: Any? = gateField.get(null)
    @Before fun installTestGate() {
        gateField.set(null, DeletionGate().also { it.restored(DeletionSnapshot.Empty) })
    }

    @After fun tearDown() {
        try {
            scopes.forEach { it.cancel() }
        } finally {
            gateField.set(null, processGate)
            storeDir.deleteRecursively()
        }
    }

    /** The server's entitlement answer: an active premium with the given KRX visibility. */
    private class Source : EntitlementsSource {
        @Volatile var krxVisible = false
        override suspend fun fetch(freshPremium: Boolean): EntitlementsResult =
            EntitlementsResult.Answered(EntitlementsIdentity("A", 1L), EntitlementsOutcome.StableActive(krxVisible))
        override suspend fun currentIdentity(): EntitlementsIdentity = EntitlementsIdentity("A", 1L)
    }
    private class NoNews : NewsRepository {
        override suspend fun fetchNews(limit: Int, hours: Double) = emptyList<NewsItem>()
        override suspend fun saveCache(items: List<NewsItem>) = Unit
        override suspend fun loadCache(): List<NewsItem>? = null
    }
    private class MemoryRows : RateRowPreferenceStore {
        val writes = Collections.synchronizedList(mutableListOf<Pair<RateRowList, RateRowPreference>>())
        override suspend fun preferences(uid: String) = emptyMap<RateRowList, RateRowPreference>()
        override suspend fun remember(uid: String, list: RateRowList, preference: RateRowPreference) { writes += list to preference }
    }
    private class NoBankAlerts : BankAlertSectionSourceFactory {
        override fun create(context: android.content.Context): BankAlertSectionSource = object : BankAlertSectionSource {
            override val settings = MutableStateFlow(BankAlertSettingsState(AlertLoadPhase.Idle, null, null))
            override val manualRefresh = MutableStateFlow(ManualRefreshState())
            override fun ensure() {}
            override fun authoritative() {}
            override fun manual() {}
            override fun setEnabled(id: Int, enabled: Boolean) {}
            override fun add(draft: com.jay.fxi.data.alerts.BankAlertDraft): com.jay.fxi.data.alerts.BankAlertSaveRequest = error("K1: not used")
            override fun edit(id: Int, edit: com.jay.fxi.data.alerts.BankAlertEdit): com.jay.fxi.data.alerts.BankAlertSaveRequest = error("K1: not used")
            override val bankSelection = MutableStateFlow<com.jay.fxi.data.local.BankSelectionSnapshot>(com.jay.fxi.data.local.BankSelectionSnapshot.None)
            override suspend fun prepareBankSelection(identity: AuthIdentityFence) {
                bankSelection.value = com.jay.fxi.data.local.BankSelectionSnapshot.Ready(identity, 1, null)
            }
            override fun delete(id: Int) {}
        }
    }

    private val source = Source()
    private val orders = AccessOrderSequence()
    private val purger = UnimplementedScopePurger()
    private val sharedSwitch = KrxContestSwitch(true)
    private val pacScope = newScope()
    private val pac = PremiumAccessCoordinator(
        source = source,
        store = DataStoreAccessEpochStore(
            PreferenceDataStoreFactory.create(scope = newScope()) { File(storeDir, "access.preferences_pb") }, EpochIdGenerator.Random),
        userPurger = purger, capabilityPurger = purger, scope = pacScope,
        clock = RecheckClock { SystemClock.elapsedRealtime() }, jitter = ProbeJitter.None,
        liveFence = { a1 }, orders = orders, krxContest = sharedSwitch)
    private val authority = SnapshotTopicUseAuthority { pac.accessSnapshot }

    private val sent = ConcurrentLinkedQueue<Pair<TestSocket, String>>()
    @Volatile private var connection: TestSocket? = null

    private inner class TestSocket(private val handshake: Request, val listener: WebSocketListener) : WebSocket {
        // Updated by ackAll() on the test thread. Each connection starts with no leases.
        val activeLeases = mutableMapOf<String, String>()

        override fun cancel() = Unit
        override fun close(code: Int, reason: String?) = true
        override fun queueSize() = 0L
        override fun request() = handshake
        override fun send(text: String): Boolean {
            if (text == "ping") listener.onMessage(this, """{"type":"pong"}""") else sent.add(this to text)
            return true
        }
        override fun send(bytes: okio.ByteString) = true
    }
    private val wireJson = Json { ignoreUnknownKeys = true }

    private val factory = TopicRuntimeFactory(
        webSocketFactory = {
            WebSocket.Factory { request, listener ->
                val socket = TestSocket(request, listener)
                connection = socket
                listener.onOpen(socket, okhttp3.Response.Builder().request(request).protocol(okhttp3.Protocol.HTTP_1_1)
                    .code(101).message("").build())
                socket
            }
        },
        webSocketUrl = "http://localhost/ws",
        decode = TopicFrameDecoder(wireJson)::decode,
        // No KRX price from the REST twin: the first one is the close delivered below.
        bootstrap = { _, topic, _ -> if (topic == KRX) awaitCancellation() else TopicSnapshotOutcome.Degraded },
        issuer = PremiumAccessTopicGrantIssuer(pac),
        fences = AuthFenceStream { it(a1) },
        liveFence = { a1 },
        recoveries = AuthCredentialRecoveryStream { },
        tabs = object : FreeTabStore {
            override suspend fun lastTab(uid: String) = FreeTab.USD
            override suspend fun remember(uid: String, tab: FreeTab) = Unit
        },
        credentials = object : TopicCommandCredentials {
            override suspend fun currentSnapshot() = AuthSnapshot(a1.uid, a1.authGeneration, "token")
            override suspend fun refreshAfterUnauthorized(rejected: AuthSnapshot): AuthSnapshot? = null
            override suspend fun recordRejected(credential: AuthSnapshot) = Unit
            override suspend fun recordRejectionEvidence(credential: AuthSnapshot) = Unit
        },
        orders = orders,
        authority = authority,
        clock = ElapsedRealtimeTopicCommandClock(),
        newBootstrapFloor = {
            object : TopicBootstrapFloor {
                override fun record(statusCode: Int?, retryAfter: String?) = Unit
                override fun notBeforeMillis() = 0L
            }
        },
        newScope = ::newScope,
        encode = { Json.encodeToString(TopicSubscribeRequest.serializer(), it) },
        newRequestId = { UUID.randomUUID().toString() },
        jitter = { 0.0 },
        krxSendReader = authority,
        krxMemorySnapshot = { pac.accessSnapshot }
    ).also { it.installKrxDesiredProducer(sharedSwitch) }

    private val rows = MemoryRows()
    private val owner = TopicRuntimeOwner(
        factory = factory, online = MutableStateFlow(true), foreground = TopicForegroundStream { it(true) },
        fences = AuthFenceStream { it(a1) }, liveIdentity = { a1 }, rowPreferenceStore = rows,
        main = CoroutineScope(Dispatchers.Main + SupervisorJob()).also { scopes += it })

    // ---- the server side --------------------------------------------------------------------------------------------------

    /** Request ids already acknowledged, and how many acknowledged requests carried each topic. */
    private val acked = mutableSetOf<String>()
    private val ackedTopics = mutableMapOf<String, Int>()

    /** Acknowledges every subscribe sent so far, as the server would. */
    private fun ackAll() {
        while (true) {
            val (socket, text) = sent.poll() ?: return
            val request = runCatching { wireJson.decodeFromString(TopicSubscribeRequest.serializer(), text) }.getOrNull() ?: continue
            if (request.type == "unsubscribe") {
                for (topic in request.topics) socket.activeLeases.remove(topic)
                continue
            }
            if (request.type != "subscribe" || !acked.add(request.requestId)) continue
            for (topic in request.topics) ackedTopics[topic] = (ackedTopics[topic] ?: 0) + 1
            val accepted = request.topics.associateWith { topic ->
                """{"topic":"$topic","lease_id":"${request.requestId}-$topic","lease_duration_seconds":600}"""
            }
            socket.activeLeases.putAll(accepted)
            val entries = accepted.values.joinToString(",")
            val active = socket.activeLeases.values.joinToString(",")
            socket.listener.onMessage(socket, """{"type":"subscription_ack","request_id":"${request.requestId}","operation":"subscribe","accepted_topics":[$entries],"rejected_topics":[],"removed_topics":[],"active_subscriptions":[$active]}""")
        }
    }

    private val now: String = Instant.fromEpochSeconds(Clock.System.now().epochSeconds).toString()
    private val close: String = now
    // Hana is visible on the ordinary tether tab from the USD feed, before any tether delivery.
    private fun usdFrame() = """{"type":"snapshot","version":1,"topic":"$USD","data":{"banks":[
        {"source":"kb","asset":"usd-krw","rate":1390.0,"timestamp":"$now"},
        {"source":"hana","asset":"usd-krw","rate":1391.0,"timestamp":"$now"}]}}"""
    private fun tetherFrame() = """{"type":"snapshot","version":1,"topic":"$TETHER","data":{"usdt_krw":[{"source":"upbit","asset":"usdt-krw","rate":1400.0,"timestamp":"$now"}],"usd_krw_banks":[]}}"""
    private fun krxFrame() = """{"type":"snapshot","version":1,"topic":"$KRX","data":{"usd_krw_futures":{"source":"krx","asset":"usd-krw-futures","rate":1397.5,"timestamp":"$close"}}}"""
    private fun deliver(text: String, to: TestSocket = checkNotNull(connection)) = to.listener.onMessage(to, text)

    // ---- the app side -----------------------------------------------------------------------------------------------------

    private fun until(label: String, millis: Long = 10_000, condition: () -> Boolean) {
        runCatching { rule.waitUntil(millis) { ackAll(); condition() } }
        assertTrue("contract(K1-D08): $label", condition())
    }

    private suspend fun answer(krxVisible: Boolean, intent: RefreshIntent) {
        source.krxVisible = krxVisible
        pac.refresh(intent)
    }

    private fun krxRows() = rule.onAllNodesWithTag(PremiumTopicTags.row("krx"), useUnmergedTree = true).fetchSemanticsNodes().size
    private fun bankRows(code: String = "kb") = rule.onAllNodesWithTag(PremiumTopicTags.row(code), useUnmergedTree = true).fetchSemanticsNodes().size
    private fun texts(text: String) = rule.onAllNodesWithText(text, useUnmergedTree = true).fetchSemanticsNodes().size
    private fun described(text: String) = rule.onAllNodesWithContentDescription(text, substring = true, useUnmergedTree = true)
        .fetchSemanticsNodes().size
    private fun tab(tab: FreeTab) { rule.onNodeWithTag(PremiumTopicTags.tab(tab)).performClick(); rule.waitForIdle() }

    private fun editorShown(list: RateRowList) = rule.onAllNodesWithTag(PremiumTopicTags.customize(list))
        .fetchSemanticsNodes().size == 1

    private fun assertNoKrxWithoutCapability(list: RateRowList) {
        until("① $list shows a bank quote and its editor button") { editorShown(list) && bankRows("hana") > 0 }
        assertEquals("contract(K1-D08): ① $list has no KRX row", 0, krxRows())
        assertEquals("contract(K1-D08): ① $list has no 달러선물 text", 0, texts("달러선물"))
        assertEquals("contract(K1-D08): ① $list has no 달러선물 description", 0, described("달러선물"))
        rule.onNodeWithTag(PremiumTopicTags.customize(list)).performClick()
        until("① $list sheet shows its bank entry") { texts("완료") == 1 && described("하나은행 숨기기") == 1 }
        assertEquals("contract(K1-D08): ① $list sheet has no 달러선물 entry", 0, texts("달러선물"))
        assertEquals("contract(K1-D08): ① $list sheet has no 달러선물 control", 0, described("달러선물"))
        rule.onNodeWithText("취소").performClick()
        until("① $list sheet is dismissed") { texts("완료") == 0 }
    }

    private fun publishedUi() = rule.runOnIdle { owner.consumer.state.value.ui }

    private fun show() {
        rule.runOnUiThread { owner.start() }
        val vm = NewsViewModel(NoNews())
        rule.setContent {
            Box(Modifier.width(360.dp)) {
                PremiumTopicRoute(consumer = owner.consumer, identity = a1, isActive = true, newsViewModel = vm,
                    userInfo = UserInfo("A", null, null, null, AuthProvider.entries.first()), onSignOut = {},
                    settingsContent = { _, _, _, _ -> }, bankAlertSectionSourceFactory = NoBankAlerts(),
                    sourceAlertSectionSourceFactory = CountingSourceAlertSection(), sourceHistoryWiring = CountingSourceHistoryWiring(),
                    comparisonAlertSectionSourceFactory = comparisonTestFactory(owner.consumer))
            }
        }
        rule.waitForIdle()
    }

    @Test fun k1d08_grantRevokeLateFrameAndRegrant_fromThePacToTheScreen() {
        runBlocking {
            assertTrue("premise: the identity is applied", pac.onIdentityChanged(a1) is IdentityStep.Applied)
            answer(false, RefreshIntent.FORCE_PREMIUM)
        }
        until("① premium is granted without the KRX capability") {
            pac.accessSnapshot.facts.let { it.userAllowed && !it.capabilityAllowed }
        }
        show()
        until("premise: the runtime opened a connection") { connection != null }

        // ① Bank quotes reach both tabs from USD alone while KRX is denied.
        until("① the dollar subscription is acknowledged") { (ackedTopics[USD] ?: 0) > 0 }
        deliver(usdFrame())
        assertNoKrxWithoutCapability(RateRowList.FX_BANKS)
        tab(FreeTab.TETHER)
        assertNoKrxWithoutCapability(RateRowList.TETHER_EXCHANGES)
        tab(FreeTab.USD)
        until("① back on USD with the bank quote") { editorShown(RateRowList.FX_BANKS) && bankRows() > 0 }

        // ② Grant KRX on the mounted route, then send the first close.
        val krxAcksWhileDenied = ackedTopics[KRX] ?: 0
        runBlocking { answer(true, RefreshIntent.FORCE_ENTITLEMENTS) }
        until("② premium and the KRX capability are granted") {
            pac.accessSnapshot.facts.let { it.userAllowed && it.capabilityAllowed }
        }
        until("② the KRX subscription is acknowledged") { (ackedTopics[KRX] ?: 0) > krxAcksWhileDenied }
        deliver(krxFrame())
        until("② the dollar row arrives at the close, two decimals, no grouping") { krxRows() == 1 && texts("1397.50") >= 1 }
        assertTrue("contract(K1-D08): ② labelled 달러선물", texts("달러선물") >= 1)
        assertTrue("contract(K1-D08): ② the bank rows stay", bankRows() > 0)
        tab(FreeTab.TETHER)
        until("② the tether tab is drawn and its subscription is acknowledged") {
            editorShown(RateRowList.TETHER_EXCHANGES) && (ackedTopics[TETHER] ?: 0) > 0 &&
                connection?.activeLeases?.containsKey(TETHER) == true
        }
        assertEquals("contract(K1-D08): ② no tether KRX row before a tether delivery", 0, krxRows())
        deliver(tetherFrame())
        until("② the tether row arrives after a tether delivery") { krxRows() == 1 }
        val tetherGrant = checkNotNull(publishedUi().owner)
        val tetherAcksBefore = ackedTopics[TETHER] ?: 0
        rule.onNodeWithTag(PremiumTopicTags.customize(RateRowList.TETHER_EXCHANGES)).performClick()
        until("② the tether sheet offers the KRX row") { texts("완료") == 1 && described("달러선물 숨기기") == 1 }
        rule.onNodeWithText("취소").performClick()
        until("② the tether sheet is dismissed") { texts("완료") == 0 }
        tab(FreeTab.USD)
        until("② back on the dollar tab, the row") { editorShown(RateRowList.FX_BANKS) && krxRows() == 1 }

        // ③ revocation with the sheet open and a draft change, and no new price.
        rule.onNodeWithTag(PremiumTopicTags.customize(RateRowList.FX_BANKS)).performClick(); rule.waitForIdle()
        rule.onNode(hasContentDescription("달러선물 숨기기")).performClick(); rule.waitForIdle()
        val revokedAccess = checkNotNull(publishedUi().rowAccess)
        val revokedConnection = checkNotNull(connection)
        runBlocking { answer(false, RefreshIntent.FORCE_ENTITLEMENTS) }
        until("③ the capability is lost") { !pac.accessSnapshot.facts.capabilityAllowed }
        until("③ the sheet closes and the row goes with no new price") { texts("완료") == 0 && krxRows() == 0 }
        assertEquals("contract(K1-D08): ③ no 달러선물 description", 0, described("달러선물"))
        assertEquals("contract(K1-D08): ③ no 달러선물 text", 0, texts("달러선물"))
        assertTrue("contract(K1-D08): ③ the bank rows stay", bankRows() > 0)
        assertTrue("contract(K1-D08): ③ nothing was stored", rows.writes.isEmpty())

        // ③ a late frame of the revoked use, on its connection: nothing is drawn. Absence is checked after a settle time.
        deliver(krxFrame(), revokedConnection)
        SystemClock.sleep(1_000); rule.waitForIdle()
        assertEquals("contract(K1-D08): ③ a late frame after revocation draws no KRX row", 0, krxRows())
        assertEquals("contract(K1-D08): ③ nor any 달러선물 text", 0, texts("달러선물"))

        // ④ A fresh access alone must not revive the old close.
        val krxAcksBefore = ackedTopics[KRX] ?: 0
        runBlocking { answer(true, RefreshIntent.FORCE_ENTITLEMENTS) }
        until("④ the capability is back") { pac.accessSnapshot.facts.capabilityAllowed }
        until("④ a new KRX subscription is acknowledged") { (ackedTopics[KRX] ?: 0) > krxAcksBefore }
        until("④ the consumer publishes the new USD access") {
            val ui = publishedUi()
            ui.selectedTab == FreeTab.USD && ui.rowAccess != revokedAccess && ui.rowAccess?.invoke() == true
        }
        rule.waitForIdle()
        assertEquals("contract(K1-D08): ④ no USD KRX row before the fresh close", 0, krxRows())
        deliver(krxFrame())
        until("④ the USD row is back at the same close") { krxRows() == 1 && texts("1397.50") >= 1 }
        tab(FreeTab.TETHER)
        until("④ the consumer selects tether under the regranted access") {
            val ui = publishedUi()
            ui.selectedTab == FreeTab.TETHER && ui.rowAccess != revokedAccess && ui.rowAccess?.invoke() == true
        }
        if (checkNotNull(publishedUi().owner) != tetherGrant) {
            until("④ the new grant's tether subscription is acknowledged") {
                (ackedTopics[TETHER] ?: 0) > tetherAcksBefore && connection?.activeLeases?.containsKey(TETHER) == true
            }
            assertEquals("contract(K1-D08): ④ a new grant waits for its own tether delivery", 0, krxRows())
            deliver(tetherFrame())
        }
        until("④ the tether row is back at the same close") {
            editorShown(RateRowList.TETHER_EXCHANGES) && krxRows() == 1 && texts("1397.50") >= 1
        }
        assertTrue("contract(K1-D08): ④ still nothing stored", rows.writes.isEmpty())
    }
}
