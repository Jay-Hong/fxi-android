package com.jay.fxi.ui.premium.view

import com.jay.fxi.data.auth.AuthIdentityFence
import com.jay.fxi.data.remote.OwnedTopicFocus
import com.jay.fxi.data.remote.TopicConnectionDisplay
import com.jay.fxi.data.remote.TopicDisplayOwner
import com.jay.fxi.data.remote.TopicDisplayState
import com.jay.fxi.domain.model.FreeTab
import com.jay.fxi.domain.model.TopicDollarIndex
import com.jay.fxi.domain.model.TopicQuote
import com.jay.fxi.domain.model.TopicRates
import com.jay.fxi.ui.premium.PremiumTopicPresenter
import com.jay.fxi.ui.premium.PremiumTopicScreenBanner
import com.jay.fxi.ui.premium.TopicBannerReason
import kotlinx.datetime.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** P-69: what the paid rates area says with no list to draw, from the one status line the screen already has. */
class PremiumRatesEmptyTest {
    @Test fun `a failed connection offers its retry, trouble with nothing coming says so, anything else is loading`() {
        for (arrived in listOf(false, true)) {
            assertEquals(PremiumRatesEmpty.FAILED, PremiumTopicScreenBanner.Failed.ratesEmpty(arrived))
            assertEquals(PremiumRatesEmpty.NO_DATA, PremiumTopicScreenBanner.Offline.ratesEmpty(arrived))
            for (reason in TopicBannerReason.entries) for (canRetry in listOf(false, true))
                assertEquals("$reason $canRetry", PremiumRatesEmpty.NO_DATA, PremiumTopicScreenBanner.Topic(reason, canRetry).ratesEmpty(arrived))
            for (banner in listOf(PremiumTopicScreenBanner.Connecting, PremiumTopicScreenBanner.RefreshingCached,
                PremiumTopicScreenBanner.Reconnecting(1), PremiumTopicScreenBanner.Reconnecting(3)))
                assertEquals("$banner $arrived", PremiumRatesEmpty.LOADING, banner.ratesEmpty(arrived))
        }
    }

    @Test fun `with no banner, an empty list is loading before any table price and out of data after one`() {
        val none: PremiumTopicScreenBanner? = null
        assertEquals(PremiumRatesEmpty.LOADING, none.ratesEmpty(tableQuotesArrived = false))
        assertEquals(PremiumRatesEmpty.NO_DATA, none.ratesEmpty(tableQuotesArrived = true))
    }

    private val a1 = AuthIdentityFence("A", 1L)
    private val t1 = Instant.parse("2026-12-11T01:00:00Z")
    private fun present(tab: FreeTab, vararg quotes: TopicQuote, index: TopicDollarIndex? = null) = PremiumTopicPresenter.present(
        TopicDisplayState(TopicDisplayOwner(a1, 1L), TopicRates(dollarIndex = index).merge(quotes.toList()), false, TopicConnectionDisplay.OPEN),
        OwnedTopicFocus(a1, tab), a1
    )

    @Test fun `a price the list does not draw still counts as arrived, for its own tab only (Astra ② r1 Q5)`() {
        val citi = TopicQuote("citi", "usd-krw", 1395.0, t1)
        val onlyCiti = present(FreeTab.USD, citi)
        assertTrue("premise: Citi draws no row on the paid list", onlyCiti.rateSections.isEmpty())
        assertTrue(onlyCiti.tableQuotesArrived)
        assertFalse("another tab's asset", present(FreeTab.JPY, citi).tableQuotesArrived)

        val futures = TopicQuote("krx", "usd-krw-futures", 1396.0, t1)
        val dxy = TopicDollarIndex(98.5, t1, "investing")
        for (tab in listOf(FreeTab.USD, FreeTab.TETHER)) {
            val graphOnly = present(tab, futures, index = dxy)
            assertTrue("premise: $tab draws no row", graphOnly.rateSections.isEmpty())
            assertFalse("$tab: the dollar index and futures are not the table's", graphOnly.tableQuotesArrived)
        }
        assertTrue(present(FreeTab.TETHER, TopicQuote("upbit", "usdt-krw", 1400.0, t1)).tableQuotesArrived)
        assertFalse("news has no table", present(FreeTab.NEWS, citi).tableQuotesArrived)
    }
}
