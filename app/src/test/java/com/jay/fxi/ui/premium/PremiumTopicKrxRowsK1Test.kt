package com.jay.fxi.ui.premium

import com.jay.fxi.data.auth.AuthIdentityFence
import com.jay.fxi.data.local.RateRowPreferenceStore
import com.jay.fxi.data.remote.OwnedTopicFocus
import com.jay.fxi.data.remote.TopicConnectionDisplay
import com.jay.fxi.data.remote.TopicDisplayOwner
import com.jay.fxi.data.remote.TopicDisplayState
import com.jay.fxi.domain.model.FreeTab
import com.jay.fxi.domain.model.RateRowList
import com.jay.fxi.domain.model.RateRowPreference
import com.jay.fxi.domain.model.TopicQuote
import com.jay.fxi.domain.model.TopicQuoteKey
import com.jay.fxi.domain.model.TopicRates
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * K1 (2026-12-15, `R4c/polish_r7/krx_k1_minimal_diff.r1.md`): the premium presenter and consumer draw the KRX 달러선물 row from the
 * display's row access, on the dollar and tether tabs only, in the table and in the order sheet, never in the alert or comparison
 * inputs; and a sheet's answer is bound to the access it was drawn under. Without access every surface is the pre-K1 one.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class PremiumTopicKrxRowsK1Test {
    private val a1 = AuthIdentityFence("A", 1L)
    private val owner = TopicDisplayOwner(a1, 1L)
    private val t1 = Instant.parse("2026-10-01T01:00:00Z")
    private fun q(source: String, asset: String, rate: Double) = TopicQuote(source, asset, rate, t1)
    private val rates = TopicRates().merge(listOf(
        q("kb", "usd-krw", 1390.0), q("hana", "usd-krw", 1391.0), q("investing", "usd-krw", 1389.0),
        q("upbit", "usdt-krw", 1400.0), q("bithumb", "usdt-krw", 1401.0),
        q("kb", "jpy-krw", 950.0), q("krx", "usd-krw-futures", 1397.5)
    ))

    /** A stand-in for the session's access: equal only to itself, answering whatever [holds] says now. */
    private class Access(var holds: Boolean = true) : () -> Boolean { override fun invoke() = holds }

    private fun display(access: (() -> Boolean)?, current: Boolean = true, tether: Boolean = true, r: TopicRates = rates) =
        TopicDisplayState(owner, r, false, TopicConnectionDisplay.OPEN,
            rowAccess = access, rowQuoteCurrent = current, tetherReceived = tether)

    private fun present(tab: FreeTab, d: TopicDisplayState, prefs: Map<RateRowList, RateRowPreference> = emptyMap()) =
        PremiumTopicPresenter.present(d, OwnedTopicFocus(a1, tab), a1, prefs, d.rowAccess)

    private fun PremiumTopicUiState.rowIds() = rateSections.flatMap { s -> s.rows.map { it.id } }
    private fun PremiumTopicUiState.editorCodes(list: RateRowList) = rowEditors.single { it.list == list }.entries.map { it.code }

    @Test fun p01_dollarTab_tableAndSheetCarryKrx_alertInputsDoNot() {
        val access = Access()
        val ui = present(FreeTab.USD, display(access))
        val krx = ui.rateSections.flatMap { it.rows }.single { it.id == "krx" }
        assertEquals("contract(K1-P01): label", "달러선물", krx.label)
        assertEquals("contract(K1-P01): value", 1397.5, krx.value, 0.0)
        assertEquals("contract(K1-P01): KRX leads a list with no stored order", "krx", ui.rowIds().first())
        assertTrue("contract(K1-P01): the sheet offers KRX", "krx" in ui.editorCodes(RateRowList.FX_BANKS))
        assertTrue("contract(K1-P01): reset draft offers KRX", ui.rowEditors.single().defaults.any { it.code == "krx" })
        assertFalse("contract(K1-P01): bank alert quotes carry no KRX", "krx" in ui.alertQuotes)
        assertFalse("contract(K1-P01): comparison quotes carry no KRX",
            TopicQuoteKey("krx", "usd-krw-futures") in ui.comparisonQuotes)
        assertSame("contract(K1-P01): the model keeps the access it was drawn under", access, ui.rowAccess)
    }

    @Test fun p02_withoutAccessOrCurrentQuote_theDollarTabIsThePreK1One() {
        val none = present(FreeTab.USD, display(null))
        assertFalse("contract(K1-P02): no access, no KRX row", "krx" in none.rowIds())
        assertNull("contract(K1-P02): no access recorded", none.rowAccess)
        val stale = present(FreeTab.USD, display(Access(), current = false))
        assertFalse("contract(K1-P02): a price kept from an earlier use is not drawn", "krx" in stale.rowIds())
        assertFalse("contract(K1-P02): nor offered in the sheet", "krx" in stale.editorCodes(RateRowList.FX_BANKS))
        assertEquals("contract(K1-P02): the rows are the no-access rows", none.rateSections, stale.rateSections)
        assertEquals("contract(K1-P02): the sheet is the no-access sheet", none.rowEditors, stale.rowEditors)
        assertEquals("contract(K1-P02): alert inputs unchanged", none.alertQuotes, stale.alertQuotes)
        assertEquals("contract(K1-P02): comparison inputs unchanged", none.comparisonQuotes, stale.comparisonQuotes)
    }

    @Test fun p03_tetherTab_waitsForTether_hidesHanaByDefault() {
        val before = present(FreeTab.TETHER, display(Access(), tether = false))
        assertFalse("contract(K1-P03): no KRX row before a tether delivery", "krx" in before.rowIds())
        val ui = present(FreeTab.TETHER, display(Access()))
        assertTrue("contract(K1-P03): KRX row after a tether delivery", "krx" in ui.rowIds())
        assertFalse("contract(K1-P03): hana hidden by default under access", "hana" in ui.rowIds())
        val editor = ui.rowEditors.single { it.list == RateRowList.TETHER_EXCHANGES }
        assertEquals("contract(K1-P03): the sheet agrees with the table on hana",
            false, editor.entries.single { it.code == "hana" }.visible)
        assertEquals("contract(K1-P03): and so does its reset draft", false, editor.defaults.single { it.code == "hana" }.visible)
        assertFalse("contract(K1-P03): tether alert quotes carry no KRX", "krx" in ui.alertQuotes)
    }

    @Test fun p04_otherTabsIgnoreAccess() {
        for (tab in listOf(FreeTab.JPY, FreeTab.EUR, FreeTab.NEWS)) {
            assertEquals("contract(K1-P04): $tab is the same with and without access",
                present(tab, display(null)).copy(rowAccess = null), present(tab, display(Access())).copy(rowAccess = null))
        }
    }

    @Test fun p05_storedOrderAndHiddenKrxAreHonoured() {
        val prefs = mapOf(RateRowList.FX_BANKS to RateRowPreference(order = listOf("hana", "krx", "kb"), hidden = setOf("krx")))
        val ui = present(FreeTab.USD, display(Access()), prefs)
        assertFalse("contract(K1-P05): a stored hidden KRX stays out of the table", "krx" in ui.rowIds())
        val krx = ui.rowEditors.single().entries.single { it.code == "krx" }
        assertFalse("contract(K1-P05): and can be turned back on in the sheet", krx.visible)
        assertEquals("contract(K1-P05): the sheet keeps the stored seat", listOf("hana", "krx", "kb"), ui.editorCodes(RateRowList.FX_BANKS).take(3))
    }

    private class Store(val stored: Map<RateRowList, RateRowPreference> = emptyMap()) : RateRowPreferenceStore {
        val writes = mutableListOf<Pair<RateRowList, RateRowPreference>>()
        override suspend fun preferences(uid: String) = stored
        override suspend fun remember(uid: String, list: RateRowList, preference: RateRowPreference) { writes += list to preference }
    }

    private fun consumerTest(tab: FreeTab, access: Access?, store: Store = Store(),
                             body: suspend TestScope.(PremiumTopicConsumer, MutableStateFlow<TopicDisplayState>, Store) -> Unit) = runTest {
        val scope = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler))
        val display = MutableStateFlow(display(access))
        val focus = MutableStateFlow<OwnedTopicFocus?>(OwnedTopicFocus(a1, tab))
        val consumer = PremiumTopicConsumer(display, focus, { a1 }, store, { _, _ -> }, {}, { _, _ -> }, scope)
        try { consumer.start(); runCurrent(); body(consumer, display, store) } finally { scope.cancel() }
    }

    @Test fun c01_aRevocationWithoutAPublicationTakesTheRowAwayAtTheNextDraw() = consumerTest(FreeTab.USD, Access()) { consumer, _, _ ->
        assertTrue("premise: K1-C01 row drawn", "krx" in consumer.currentState().ui.rowIds())
        val access = consumer.currentState().ui.rowAccess as Access
        access.holds = false
        val after = consumer.currentState().ui
        assertFalse("contract(K1-C01): no KRX row once the access answers false", "krx" in after.rowIds())
        assertTrue("contract(K1-C01): the bank rows stay", "kb" in after.rowIds())
        assertNull("contract(K1-C01): the model carries no access", after.rowAccess)
    }

    @Test fun c02_aSheetAnswerIsBoundToItsAccess() = consumerTest(FreeTab.USD, Access()) { consumer, display, store ->
        val drawnUnder = consumer.currentState().ui.rowAccess
        val order = listOf("krx", "kb", "hana", "investing")
        // A different access: the sheet was drawn under another one.
        consumer.applyRowPreference(owner, FreeTab.USD, RateRowList.FX_BANKS, order, order.reversed(), emptySet(), expectedAccess = Access())
        runCurrent()
        assertTrue("contract(K1-C02): an answer under another access is dropped", store.writes.isEmpty())
        // The same access, now revoked.
        (drawnUnder as Access).holds = false
        consumer.applyRowPreference(owner, FreeTab.USD, RateRowList.FX_BANKS, order, order.reversed(), emptySet(), expectedAccess = drawnUnder)
        runCurrent()
        assertTrue("contract(K1-C02): an answer under a revoked access is dropped", store.writes.isEmpty())
        // No access now, and an old answer that still carries KRX.
        display.value = display(null)
        consumer.applyRowPreference(owner, FreeTab.USD, RateRowList.FX_BANKS, order, order.reversed(), emptySet())
        runCurrent()
        assertTrue("contract(K1-C02): KRX cannot be stored when no sheet offers it", store.writes.isEmpty())
        // Positive control: the same answer without KRX is stored.
        val banks = order - "krx"
        consumer.applyRowPreference(owner, FreeTab.USD, RateRowList.FX_BANKS, banks, banks.reversed(), emptySet())
        runCurrent()
        assertEquals("contract(K1-C02): positive control", listOf(RateRowList.FX_BANKS to RateRowPreference(order = banks.reversed(), hidden = setOf("citi"))), store.writes)
    }

    @Test fun c03_aTetherResetUnderAccessStoresTheSheetsDefaultsAsAbsent() =
        consumerTest(FreeTab.TETHER, Access()) { consumer, display, store ->
            val access = consumer.currentState().ui.rowAccess
            val draft = consumer.currentState().ui.rowEditors.single { it.list == RateRowList.TETHER_EXCHANGES }.defaults
            val codes = draft.map { it.code }
            val hidden = draft.filterNot { it.visible }.map { it.code }.toSet()
            assertEquals("premise: K1-C03 the sheet's defaults hide hana too", setOf("investing", "kb", "hana"), hidden)
            consumer.applyRowPreference(owner, FreeTab.TETHER, RateRowList.TETHER_EXCHANGES, codes, codes, hidden, reset = true, expectedAccess = access)
            runCurrent()
            assertEquals("contract(K1-C03): the sheet's own defaults are stored as absent",
                listOf(RateRowList.TETHER_EXCHANGES to RateRowPreference(null, null)), store.writes)
        }

    @Test fun c04_aSheetDrawnBeforeKrxAppearedUnderTheSameAccessIsDropped() = consumerTest(FreeTab.USD, Access()) { consumer, display, store ->
        val access = consumer.currentState().ui.rowAccess as Access
        display.value = display(access, current = false)
        val before = consumer.currentState().ui
        assertSame("premise: K1-C04 the same access", access, before.rowAccess)
        val old = before.editorCodes(RateRowList.FX_BANKS)
        assertFalse("premise: K1-C04 the sheet drawn before the KRX price offers no KRX", "krx" in old)
        display.value = display(access)
        assertTrue("premise: K1-C04 the sheet now offers KRX", "krx" in consumer.currentState().ui.editorCodes(RateRowList.FX_BANKS))
        consumer.applyRowPreference(owner, FreeTab.USD, RateRowList.FX_BANKS, old, old.reversed(), emptySet(), expectedAccess = access)
        runCurrent()
        assertTrue("contract(K1-C04): the late answer of the sheet without KRX is dropped", store.writes.isEmpty())
        // Positive control: the answer of the sheet drawn now is stored.
        val now = consumer.currentState().ui.editorCodes(RateRowList.FX_BANKS)
        consumer.applyRowPreference(owner, FreeTab.USD, RateRowList.FX_BANKS, now, now.reversed(), emptySet(), expectedAccess = access)
        runCurrent()
        assertEquals("contract(K1-C04): positive control", now.reversed(), store.writes.single().second.order)
    }

    @Test fun c05_anOrdinaryTetherAnswerBeforeHanaArrivesKeepsHanaHidden() = consumerTest(FreeTab.TETHER, Access()) { consumer, display, store ->
        val access = consumer.currentState().ui.rowAccess as Access
        val noHana = TopicRates().merge(listOf(
            q("kb", "usd-krw", 1390.0), q("investing", "usd-krw", 1389.0), q("upbit", "usdt-krw", 1400.0), q("krx", "usd-krw-futures", 1397.5)))
        display.value = display(access, r = noHana)
        val editor = consumer.currentState().ui.rowEditors.single { it.list == RateRowList.TETHER_EXCHANGES }
        val codes = editor.entries.map { it.code }
        assertFalse("premise: K1-C05 hana has not arrived", "hana" in codes)
        consumer.applyRowPreference(owner, FreeTab.TETHER, RateRowList.TETHER_EXCHANGES, codes, codes,
            editor.entries.filterNot { it.visible }.map { it.code }.toSet(), expectedAccess = access)
        runCurrent()
        assertTrue("contract(K1-C05): the stored hidden set keeps hana's default",
            "hana" in store.writes.single().second.hidden.orEmpty())
        display.value = display(access)
        val after = consumer.currentState().ui
        assertTrue("premise: K1-C05 hana arrived, under the same access", "hana" in after.editorCodes(RateRowList.TETHER_EXCHANGES))
        assertFalse("contract(K1-C05): hana stays hidden once it arrives", "hana" in after.rowIds())
    }
}
