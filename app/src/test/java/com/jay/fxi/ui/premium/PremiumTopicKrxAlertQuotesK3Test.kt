package com.jay.fxi.ui.premium

import com.jay.fxi.data.auth.AuthIdentityFence
import com.jay.fxi.data.remote.OwnedTopicFocus
import com.jay.fxi.data.remote.TopicConnectionDisplay
import com.jay.fxi.data.remote.TopicDisplayOwner
import com.jay.fxi.data.remote.TopicDisplayState
import com.jay.fxi.domain.model.FreeTab
import com.jay.fxi.domain.model.TopicQuote
import com.jay.fxi.domain.model.TopicRates
import kotlinx.datetime.Instant
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * K3 (S10-37): the dollar tab's 달러선물 alert quote comes from the KRX row the model is drawn under and nowhere else. It is empty
 * without that access, while the held price may not be drawn, and on every other tab; the bank alert quotes never carry it.
 */
class PremiumTopicKrxAlertQuotesK3Test {
    private val a1 = AuthIdentityFence("A", 1L)
    private val owner = TopicDisplayOwner(a1, 1L)
    private val t1 = Instant.parse("2026-10-01T01:00:00Z")
    private fun q(source: String, asset: String, rate: Double) = TopicQuote(source, asset, rate, t1)
    private val rates = TopicRates().merge(listOf(
        q("kb", "usd-krw", 1390.0), q("hana", "usd-krw", 1391.0), q("investing", "usd-krw", 1389.0),
        q("upbit", "usdt-krw", 1400.0), q("kb", "jpy-krw", 950.0), q("krx", "usd-krw-futures", 1397.5)
    ))
    private val access: () -> Boolean = { true }

    private fun display(rowAccess: (() -> Boolean)?, current: Boolean = true) =
        TopicDisplayState(owner, rates, false, TopicConnectionDisplay.OPEN,
            rowAccess = rowAccess, rowQuoteCurrent = current, tetherReceived = true)

    private fun present(tab: FreeTab, d: TopicDisplayState) =
        PremiumTopicPresenter.present(d, OwnedTopicFocus(a1, tab), a1, emptyMap(), d.rowAccess)

    @Test fun `K3_P01 the dollar tab under the KRX access carries the 달러선물 quote apart from the bank quotes`() {
        val on = present(FreeTab.USD, display(access))
        assertEquals("contract(K3-P01): the 달러선물 quote by its source code", mapOf("krx" to 1397.5), on.krxAlertQuotes)
        assertEquals("contract(K3-P01): the bank quotes are the ones drawn without access",
            present(FreeTab.USD, display(null)).alertQuotes, on.alertQuotes)
    }

    @Test fun `K3_P02 without the access, with a held price that may not be drawn, or on another tab there is no 달러선물 quote`() {
        assertEquals("contract(K3-P02): no access", emptyMap<String, Double>(), present(FreeTab.USD, display(null)).krxAlertQuotes)
        assertEquals("contract(K3-P02): a held price", emptyMap<String, Double>(),
            present(FreeTab.USD, display(access, current = false)).krxAlertQuotes)
        for (tab in listOf(FreeTab.TETHER, FreeTab.JPY, FreeTab.EUR, FreeTab.NEWS)) {
            assertEquals("contract(K3-P02): $tab", emptyMap<String, Double>(), present(tab, display(access)).krxAlertQuotes)
        }
    }
}
