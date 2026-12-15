package com.jay.fxi

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import com.jay.fxi.data.alerts.AlertLoadPhase
import com.jay.fxi.data.alerts.BankAlertSettingsState
import com.jay.fxi.data.alerts.ManualRefreshState
import com.jay.fxi.data.auth.AuthIdentityFence
import com.jay.fxi.data.local.RateRowPreferenceStore
import com.jay.fxi.data.remote.OwnedTopicFocus
import com.jay.fxi.data.remote.TopicConnectionDisplay
import com.jay.fxi.data.remote.TopicDisplayOwner
import com.jay.fxi.data.remote.TopicDisplayState
import com.jay.fxi.domain.model.AuthProvider
import com.jay.fxi.domain.model.FreeTab
import com.jay.fxi.domain.model.NewsItem
import com.jay.fxi.domain.model.RateRowList
import com.jay.fxi.domain.model.RateRowPreference
import com.jay.fxi.domain.model.TopicQuote
import com.jay.fxi.domain.model.TopicRates
import com.jay.fxi.domain.model.UserInfo
import com.jay.fxi.domain.repository.NewsRepository
import com.jay.fxi.ui.alert.BankAlertSectionSource
import com.jay.fxi.ui.alert.BankAlertSectionSourceFactory
import com.jay.fxi.ui.alert.CountingSourceAlertSection
import com.jay.fxi.ui.alert.CountingSourceHistoryWiring
import com.jay.fxi.ui.premium.PremiumTopicConsumer
import com.jay.fxi.ui.premium.view.PremiumTopicRoute
import com.jay.fxi.ui.premium.view.PremiumTopicTags
import com.jay.fxi.ui.rates.view.RATE_ROW_SHEET_MORE_TAG
import com.jay.fxi.ui.viewmodel.NewsViewModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.datetime.Instant
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/**
 * K1 b1, the device half (2026-12-15): the real `PremiumTopicRoute` with a real consumer and presenter at 360dp, drawing the
 * session's published K1 fields (`rowAccess`, `rowQuoteCurrent`, `tetherReceived`). The JVM half (`TopicSessionKrxK1ChainTest`)
 * produces those fields from the real PAC and topic session; here they are given, and the screen must draw, hide and close by them.
 */
class PremiumTopicKrxRowsK1DeviceTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    private val t = Instant.parse("2026-10-01T01:00:00Z")
    private val a1 = AuthIdentityFence("A", 1L)
    private val o1 = TopicDisplayOwner(a1, 1L)
    private val rates = TopicRates().merge(listOf(
        TopicQuote("kb", "usd-krw", 1390.0, t), TopicQuote("hana", "usd-krw", 1391.0, t),
        TopicQuote("upbit", "usdt-krw", 1400.0, t), TopicQuote("bithumb", "usdt-krw", 1401.0, t),
        TopicQuote("krx", "usd-krw-futures", 1397.5, t)))

    /** The session's access as a screen holds it: equal only to itself. */
    private class Access : () -> Boolean { override fun invoke() = true }

    private class NoNews : NewsRepository {
        override suspend fun fetchNews(limit: Int, hours: Double) = emptyList<NewsItem>()
        override suspend fun saveCache(items: List<NewsItem>) = Unit
        override suspend fun loadCache(): List<NewsItem>? = null
    }
    private class MemoryRows : RateRowPreferenceStore {
        val writes = mutableListOf<Pair<RateRowList, RateRowPreference>>()
        var stored = emptyMap<RateRowList, RateRowPreference>()
        override suspend fun preferences(uid: String) = stored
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

    private fun state(access: (() -> Boolean)?, tether: Boolean = true) =
        TopicDisplayState(o1, rates, false, TopicConnectionDisplay.OPEN, rowAccess = access, rowQuoteCurrent = access != null,
            tetherReceived = access != null && tether)

    private val display = MutableStateFlow(state(null))
    private val focus = MutableStateFlow<OwnedTopicFocus?>(OwnedTopicFocus(a1, FreeTab.USD))
    private val rows = MemoryRows()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val consumer = PremiumTopicConsumer(display, focus, { a1 }, rows,
        { o, tab -> focus.value = OwnedTopicFocus(o, tab) }, { }, { _, _ -> }, scope)
    @After fun tearDown() = scope.cancel()

    private fun show() {
        val vm = NewsViewModel(NoNews())
        rule.setContent {
            Box(Modifier.width(360.dp)) {
                PremiumTopicRoute(consumer = consumer, identity = a1, isActive = true, newsViewModel = vm,
                    userInfo = UserInfo("A", null, null, null, AuthProvider.entries.first()), onSignOut = {},
                    settingsContent = { _, _, _, _ -> }, bankAlertSectionSourceFactory = NoBankAlerts(),
                    sourceAlertSectionSourceFactory = CountingSourceAlertSection(), sourceHistoryWiring = CountingSourceHistoryWiring(),
                    comparisonAlertSectionSourceFactory = comparisonTestFactory(consumer))
            }
        }
        rule.waitForIdle()
    }

    private fun publish(value: TopicDisplayState) { rule.runOnUiThread { display.value = value }; rule.waitForIdle() }
    private fun select(tab: FreeTab) { rule.runOnUiThread { focus.value = OwnedTopicFocus(a1, tab) }; rule.waitForIdle() }
    private fun krxRows() = rule.onAllNodesWithTag(PremiumTopicTags.row("krx"), useUnmergedTree = true).fetchSemanticsNodes().size
    private fun texts(text: String) = rule.onAllNodesWithText(text, useUnmergedTree = true).fetchSemanticsNodes().size
    private fun described(text: String) = rule.onAllNodesWithContentDescription(text, substring = true, useUnmergedTree = true)
        .fetchSemanticsNodes().size
    private val inLayer = hasAnyAncestor(hasTestTag(PremiumTopicTags.FULLSCREEN_LAYER))
    private fun layerRows(id: String) = rule.onAllNodes(hasTestTag(PremiumTopicTags.row(id)) and inLayer, useUnmergedTree = true)
        .fetchSemanticsNodes().size
    private fun openSheet(list: RateRowList) {
        rule.onNodeWithTag(PremiumTopicTags.customize(list)).performClick(); rule.waitForIdle()
    }

    @Test fun k1d01_withoutAccessNothingSaysDollarFutures() {
        show()
        for (tab in listOf(FreeTab.USD, FreeTab.TETHER)) {
            select(tab)
            assertEquals("contract(K1-D01): $tab no KRX row", 0, krxRows())
            assertEquals("contract(K1-D01): $tab no 달러선물 text", 0, texts("달러선물"))
            assertEquals("contract(K1-D01): $tab no 달러선물 description", 0, described("달러선물"))
        }
        select(FreeTab.USD)
        openSheet(RateRowList.FX_BANKS)
        assertEquals("contract(K1-D01): the sheet offers no 달러선물", 0, described("달러선물"))
    }

    @Test fun k1d02_theDollarRowAndItsSheetEntry_atTheClose() {
        show()
        publish(state(Access()))
        assertEquals("contract(K1-D02): one KRX row", 1, krxRows())
        assertTrue("contract(K1-D02): labelled 달러선물", texts("달러선물") >= 1)
        assertTrue("contract(K1-D02): at the close, two decimals and no grouping", texts("1397.50") >= 1)
        assertTrue("contract(K1-D02): the bank rows stay", rule.onAllNodesWithTag(PremiumTopicTags.row("kb"), useUnmergedTree = true)
            .fetchSemanticsNodes().isNotEmpty())
        openSheet(RateRowList.FX_BANKS)
        rule.onNode(hasContentDescription("달러선물 숨기기")).performClick(); rule.waitForIdle()
        rule.onNodeWithText("완료").performClick(); rule.waitForIdle()
        assertTrue("contract(K1-D02): 완료 under the access stores the hidden KRX", "krx" in rows.writes.single().second.hidden.orEmpty())
        assertEquals("contract(K1-D02): and the row goes", 0, krxRows())
    }

    @Test fun k1d05_aResetUnderTheAccessIsStoredAsTheDefaults() {
        show()
        publish(state(Access()))
        openSheet(RateRowList.FX_BANKS)
        rule.onNode(hasContentDescription("달러선물 숨기기")).performClick(); rule.waitForIdle()
        rule.onNodeWithTag(RATE_ROW_SHEET_MORE_TAG).performClick(); rule.waitForIdle()
        rule.onNodeWithText("기본값으로 초기화").performClick(); rule.waitForIdle()
        rule.onNodeWithText("완료").performClick(); rule.waitForIdle()
        assertEquals("contract(K1-D05): the reset is stored as absent",
            listOf(RateRowList.FX_BANKS to RateRowPreference(null, null)), rows.writes)
        assertEquals("contract(K1-D05): the KRX row follows the defaults", 1, krxRows())
    }

    @Test fun k1d03_revocationClosesAnOpenSheet_andTakesTheRowAway_withNothingStored() {
        show()
        publish(state(Access()))
        openSheet(RateRowList.FX_BANKS)
        rule.onNode(hasContentDescription("달러선물 숨기기")).performClick(); rule.waitForIdle()
        publish(state(null))
        assertEquals("contract(K1-D03): the sheet drawn under the access is closed", 0, texts("완료"))
        assertEquals("contract(K1-D03): no KRX row", 0, krxRows())
        assertEquals("contract(K1-D03): no 달러선물 description", 0, described("달러선물"))
        assertTrue("contract(K1-D03): the bank rows stay", rule.onAllNodesWithTag(PremiumTopicTags.row("kb"), useUnmergedTree = true)
            .fetchSemanticsNodes().isNotEmpty())
        assertTrue("contract(K1-D03): nothing was stored", rows.writes.isEmpty())
    }

    @Test fun k1d04_theTetherRowWaitsForATetherDelivery() {
        show()
        select(FreeTab.TETHER)
        publish(state(Access(), tether = false))
        assertEquals("contract(K1-D04): no tether KRX row before a tether delivery", 0, krxRows())
        publish(state(Access(), tether = true))
        assertEquals("contract(K1-D04): one tether KRX row after it", 1, krxRows())
        openSheet(RateRowList.TETHER_EXCHANGES)
        rule.onNode(hasContentDescription("달러선물 숨기기")).assertExists()
        rule.onNodeWithText("완료").assertExists()
    }

    @Test fun k1d06_revocationTakesTheRowOutOfTheOpenFullscreen() {
        show()
        publish(state(Access()))
        rule.onNodeWithTag(PremiumTopicTags.FULLSCREEN).performClick(); rule.waitForIdle()
        assertEquals("premise: K1-D06 the fullscreen draws the KRX row", 1, layerRows("krx"))
        publish(state(null))
        assertEquals("contract(K1-D06): no KRX row in the fullscreen after revocation", 0, layerRows("krx"))
        assertEquals("contract(K1-D06): no 달러선물 description", 0, described("달러선물"))
        assertTrue("contract(K1-D06): the fullscreen bank rows stay", layerRows("kb") >= 1)
    }

    @Test fun k1d07_aStoredHiddenKrxStaysHiddenAfterARegrant_andTheSheetTurnsItBackOn() {
        rows.stored = mapOf(RateRowList.FX_BANKS to RateRowPreference(order = null, hidden = setOf("citi", "krx")))
        show()
        publish(state(Access()))
        assertEquals("premise: K1-D07 the stored hidden KRX is not drawn", 0, krxRows())
        publish(state(null))
        publish(state(Access()))
        assertEquals("contract(K1-D07): still hidden under the new access", 0, krxRows())
        openSheet(RateRowList.FX_BANKS)
        rule.onNode(hasContentDescription("달러선물 표시하기")).performClick(); rule.waitForIdle()
        rule.onNodeWithText("완료").performClick(); rule.waitForIdle()
        assertEquals("contract(K1-D07): the sheet turns it back on", 1, krxRows())
        assertEquals("contract(K1-D07): and stores it shown", setOf("citi"), rows.writes.single().second.hidden)
    }
}
