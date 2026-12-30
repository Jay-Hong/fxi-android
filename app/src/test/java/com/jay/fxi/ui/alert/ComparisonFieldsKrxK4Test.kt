package com.jay.fxi.ui.alert

import androidx.compose.ui.graphics.Color
import com.jay.fxi.data.alerts.ComparisonAlertKrxPolicy
import com.jay.fxi.data.alerts.ComparisonAlertPair
import com.jay.fxi.domain.model.Bank
import com.jay.fxi.domain.model.Exchange
import com.jay.fxi.domain.model.FreeTab
import com.jay.fxi.domain.model.TopicQuoteKey
import com.jay.fxi.ui.free.FreeComparisonAlertPreviewSession
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * K4 (S10-39): the comparison editor's rules with the 달러선물 leg handed in ([ComparisonKrxDisplay.EXTRA]) and without it.
 * Only the dollar-tab difference (both orders) and the tether kimchi counter gain it, first; the free preview and every other
 * slot keep the general candidates, pairs and digits.
 */
class ComparisonFieldsKrxK4Test {
    private val krx = ComparisonAlertKrxPolicy.LEG
    private val extra = ComparisonKrxDisplay.EXTRA
    private val exchanges = listOf("upbit", "bithumb", "coinone", "korbit", "gopax").map { it to "usdt-krw" }
    private val banks = listOf("investing", "kb", "hana", "shinhan", "woori", "ibk", "nh", "sc", "bs").map { it to "usd-krw" }
    private val refs = listOf("investing", "kb", "hana").map { it to "usd-krw" }
    private fun quotes(vararg values: Pair<ComparisonLeg, Double>) =
        values.associate { (leg, price) -> TopicQuoteKey(leg.first, leg.second) to price }

    @Test fun K4_F01_onlyTheDollarDifferenceAndTheKimchiCounterGainTheLegFirst() {
        val usd = ComparisonFields.create("usd", "absolute", emptyMap(), extra)
        assertEquals(listOf(krx) + banks, usd.candidates())
        assertEquals(listOf(krx) + banks, usd.candidates(right = true))
        assertEquals(90, usd.pairs().size)
        assertTrue(ComparisonAlertPair("usd", "absolute", krx, "kb" to "usd-krw") in usd.pairs())
        assertTrue(ComparisonAlertPair("usd", "absolute", "kb" to "usd-krw", krx) in usd.pairs())
        assertFalse(usd.pairs().any { it.left == it.right })
        assertEquals(72, ComparisonFields.create("usd", "absolute", emptyMap()).pairs().size)

        val kimchi = ComparisonFields.create("tether", "signed", emptyMap(), extra)
        assertEquals(exchanges, kimchi.candidates())
        assertEquals(listOf(krx) + refs, kimchi.candidates(right = true))
        assertEquals(20, kimchi.pairs().size)
        assertTrue(kimchi.pairs().all { it.left in exchanges })
        assertFalse(ComparisonAlertPair("tether", "signed", krx, "upbit" to "usdt-krw").supported(extra.extension))
        assertEquals(15, ComparisonFields.create("tether", "signed", emptyMap()).pairs().size)

        for ((tab, kind) in listOf("tether" to "absolute", "jpy" to "absolute", "eur" to "absolute")) {
            val general = ComparisonFields.create(tab, kind, emptyMap())
            val offered = ComparisonFields.create(tab, kind, emptyMap(), extra)
            assertEquals(general.candidates(), offered.candidates())
            assertEquals(general.candidates(right = true), offered.candidates(right = true))
            assertEquals(general.pairs(), offered.pairs())
        }
        assertTrue(ComparisonAlertKrxPolicy.offers("usd", "absolute") && ComparisonAlertKrxPolicy.offers("tether", "signed"))
        assertFalse(ComparisonAlertKrxPolicy.offers("tether", "absolute") || ComparisonAlertKrxPolicy.offers("usd", "signed"))
    }

    @Test fun K4_F02_theLegIsNamedAndPricedAsTheFuturesRow() {
        val kimchi = ComparisonFields.create("tether", "signed", emptyMap(), extra)
        val priced = quotes(krx to 1397.46, ("bithumb" to "usdt-krw") to 1420.0, ("kb" to "usd-krw") to 1395.0)
        assertEquals("달러선물", kimchi.name(krx))
        assertEquals("1397.5", kimchi.caption(krx, priced))
        assertEquals("1420", kimchi.caption("bithumb" to "usdt-krw", priced))
        val picked = kimchi.select(krx, right = true, priced)
        assertEquals(listOf("bithumb" to "usdt-krw", krx), picked.selection)
        assertEquals(listOf("지금 빗썸-달러선물", "+22.5원", "+1.61%"), picked.current(priced))
        assertTrue(picked.summary!!.startsWith("\"빗썸 김프가 달러선물 대비"))

        val usd = ComparisonFields.create("usd", "absolute", emptyMap(), extra)
            .select(krx, false, priced).select("kb" to "usd-krw", false, priced)
        assertEquals("1397.5", usd.caption(krx, priced))
        assertEquals(listOf("지금 달러선물↔국민", "2.5원"), usd.current(priced))
        assertEquals(2.6, usd.threshold, 1e-9)
        assertTrue(usd.summary!!.startsWith("\"달러선물·국민 차이가"))
        assertEquals("달러선물", ComparisonKrxDisplay.name("krx", "usd-krw-futures"))
        assertEquals("krx", ComparisonKrxDisplay.name("krx", "usd-krw"))
        assertEquals("국민", ComparisonKrxDisplay.name("kb", "usd-krw-futures"))
    }

    @Test fun K4_F03_withoutAFuturesPriceTheThresholdStaysAndSaves() {
        val start = ComparisonFields.create("usd", "absolute", emptyMap(), extra)
        val spot = quotes(("kb" to "usd-krw") to 1395.0)
        val picked = start.select(krx, false, spot).select("kb" to "usd-krw", false, spot)
        assertEquals(2.0, picked.threshold, 0.0)
        assertNull(picked.caption(krx, spot))
        assertEquals(emptyList<String>(), picked.current(spot))
        val draft = picked.draft()
        assertNotNull(draft)
        assertTrue(draft!!.supported(extra.extension))
        assertFalse(draft.supported())
        // The general editor still suggests from a missing difference, as before K4.
        val general = ComparisonFields.create("usd", "absolute", emptyMap())
            .select("hana" to "usd-krw", false, spot).select("kb" to "usd-krw", false, spot)
        assertEquals(0.1, general.threshold, 1e-9)
    }

    @Test fun K4_F04_withoutTheLegAKrxPairIsNeitherOfferedNorSaved() {
        val priced = quotes(krx to 1397.5, ("kb" to "usd-krw") to 1395.0)
        val free = ComparisonFields.create("usd", "absolute", priced)
        assertFalse(krx in free.candidates() || krx in free.candidates(right = true))
        assertEquals(free, free.select(krx, false, priced))
        val row = comparisonFixture(tab = "usd").copy(leftSource = "krx", leftAsset = "usd-krw-futures")
        assertNull(ComparisonFields.restore(row).draft())
        assertEquals("krx", ComparisonFields.restore(row).name(krx))
        val restored = ComparisonFields.restore(row, extra)
        assertNotNull(restored.draft())
        assertEquals("달러선물", restored.name(krx))
        assertEquals(restored.copy(extra = null), ComparisonFields.restore(row))
        // A kimchi counter of 달러선물 never moves to the base side, and the base never takes it.
        val kimchi = ComparisonFields.create("tether", "signed", priced, extra)
        assertEquals(kimchi, kimchi.select(krx, right = false, priced))
    }

    @Test fun K4_F05_theFreePreviewTakesNoLegEvenWhenItsQuotesCarryOne() {
        val raw = mapOf(krx to 1397.5, ("kb" to "usd-krw") to 1395.0, ("investing" to "usd-krw") to 1390.0,
            ("upbit" to "usdt-krw") to 1420.0)
        for ((tab, kind) in listOf(FreeTab.USD to "absolute", FreeTab.TETHER to "signed")) {
            val session = FreeComparisonAlertPreviewSession().apply { invalidate("u", tab) }
            assertNotNull("premise: the $tab sheet opens", session.open("u", tab, kind, session.currentBinding, raw, null))
            val open = session.state as FreeComparisonAlertPreviewSession.State.Open
            assertFalse("no futures quote frozen on $tab", TopicQuoteKey(krx.first, krx.second) in open.quotes)
            assertTrue("premise: the general quotes are frozen on $tab", open.quotes.isNotEmpty())
            assertFalse("no futures candidate on $tab", krx in open.fields.candidates() || krx in open.fields.candidates(right = true))
            assertEquals("krx", open.fields.name(krx))
        }
    }

    @Test fun K4_F06_onlyTheExactFuturesTupleIsTheLeg() {
        val pairs = ComparisonAlertKrxPolicy.PAIRS
        for (wrong in listOf("krx" to "usd-krw", "krx" to "usdt-krw", "hana" to "usd-krw-futures")) {
            assertFalse("$wrong", ComparisonAlertPair("usd", "absolute", wrong, "kb" to "usd-krw").supported(pairs))
            assertFalse("$wrong", ComparisonAlertPair("usd", "absolute", "kb" to "usd-krw", wrong).supported(pairs))
            assertFalse("$wrong", ComparisonAlertPair("tether", "signed", "upbit" to "usdt-krw", wrong).supported(pairs))
        }
        assertFalse("citi is no dollar-tab leg", ComparisonAlertPair("usd", "absolute", krx, "citi" to "usd-krw").supported(pairs))
        assertFalse("a bank is no kimchi base", ComparisonAlertPair("tether", "signed", "kb" to "usd-krw", krx).supported(pairs))
        assertFalse("the leg against itself", ComparisonAlertPair("usd", "absolute", krx, krx).supported(pairs))
        assertTrue(ComparisonAlertPair("usd", "absolute", "hana" to "usd-krw", krx).supported(pairs))
        assertTrue(ComparisonAlertPair("tether", "signed", "gopax" to "usdt-krw", krx).supported(pairs))
    }

    /** S10-48: the chosen cell's tint, as iOS `RateSourceDefinition.selectionColor` names it. */
    @Test fun K4_F07_theChosenFuturesCellWearsItsOwnVioletAndTheRestKeepTheirs() {
        assertEquals(Color(0xFF7C3AED), comparisonSelectionTint(krx.first))
        assertEquals(Color(0xFF5DADE2), comparisonSelectionTint("investing"))
        Exchange.entries.forEach { assertEquals(it.code, Color(it.selectionColorHex), comparisonSelectionTint(it.code)) }
        Bank.entries.filter { it.code != "investing" }.forEach { assertEquals(it.code, Color(it.colorHex), comparisonSelectionTint(it.code)) }
        assertEquals("an unknown source stays grey", Color(0xFF8E8E93), comparisonSelectionTint("nobody"))
    }
}
