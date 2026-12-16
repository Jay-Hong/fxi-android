package com.jay.fxi.ui.premium

import com.jay.fxi.data.auth.AuthIdentityFence
import com.jay.fxi.data.remote.OwnedTopicFocus
import com.jay.fxi.data.remote.TopicConnectionDisplay
import com.jay.fxi.data.remote.TopicDisplayOwner
import com.jay.fxi.data.remote.TopicDisplayState
import com.jay.fxi.domain.model.FreeTab
import com.jay.fxi.domain.model.TopicQuote
import com.jay.fxi.domain.model.TopicQuoteKey
import com.jay.fxi.domain.model.TopicRates
import kotlinx.datetime.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * K4 (S10-39): the 달러선물 comparison quote (`R4c/polish_r7/k4/design.astra.r1` Q4) is the exact futures row the model is drawn
 * under, on the dollar and tether tabs only, and its own price: no spot price, no rounding. It is null without that access,
 * while the held price may not be drawn, before the tether tab has its own frame, and on every other tab; the general
 * comparison quotes never carry it.
 */
class PremiumTopicKrxComparisonQuoteK4Test {
    private val a1 = AuthIdentityFence("A", 1L)
    private val owner = TopicDisplayOwner(a1, 1L)
    private val t1 = Instant.parse("2026-10-01T01:00:00Z")
    private val futures = TopicQuoteKey("krx", "usd-krw-futures")
    private fun q(source: String, asset: String, rate: Double) = TopicQuote(source, asset, rate, t1)
    private val rates = TopicRates().merge(listOf(
        q("kb", "usd-krw", 1390.0), q("hana", "usd-krw", 1391.0), q("investing", "usd-krw", 1389.0),
        q("upbit", "usdt-krw", 1400.0), q("bithumb", "usdt-krw", 1401.0), q("kb", "jpy-krw", 950.0),
        q("krx", "usd-krw-futures", 1397.5)
    ))
    private val access: () -> Boolean = { true }

    private fun display(rowAccess: (() -> Boolean)?, current: Boolean = true, tether: Boolean = true) =
        TopicDisplayState(owner, rates, false, TopicConnectionDisplay.OPEN,
            rowAccess = rowAccess, rowQuoteCurrent = current, tetherReceived = tether)

    private fun present(tab: FreeTab, d: TopicDisplayState) =
        PremiumTopicPresenter.present(d, OwnedTopicFocus(a1, tab), a1, emptyMap(), d.rowAccess)

    @Test fun `K4_P01 the dollar and tether tabs under the KRX access carry the futures row's own price`() {
        for (tab in listOf(FreeTab.USD, FreeTab.TETHER)) {
            assertEquals("contract(K4-P01): $tab", 1397.5, present(tab, display(access)).krxComparisonQuote!!, 0.0)
        }
    }

    @Test fun `K4_P02 without the access, with a held price, before the tether frame or on another tab there is none`() {
        for (tab in listOf(FreeTab.USD, FreeTab.TETHER)) {
            assertNull("contract(K4-P02): no access on $tab", present(tab, display(null)).krxComparisonQuote)
            assertNull("contract(K4-P02): a held price on $tab", present(tab, display(access, current = false)).krxComparisonQuote)
        }
        assertNull("contract(K4-P02): the tether tab before its frame", present(FreeTab.TETHER, display(access, tether = false)).krxComparisonQuote)
        for (tab in listOf(FreeTab.JPY, FreeTab.EUR, FreeTab.NEWS)) {
            assertNull("contract(K4-P02): $tab", present(tab, display(access)).krxComparisonQuote)
        }
    }

    @Test fun `K4_P03 the general comparison quotes never carry the futures price and are the ones drawn without access`() {
        for (tab in listOf(FreeTab.USD, FreeTab.TETHER, FreeTab.JPY, FreeTab.EUR)) {
            val on = present(tab, display(access))
            assertFalse("contract(K4-P03): $tab", futures in on.comparisonQuotes)
            assertEquals("contract(K4-P03): $tab", present(tab, display(null)).comparisonQuotes, on.comparisonQuotes)
        }
    }
}
