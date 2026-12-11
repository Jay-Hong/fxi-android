package com.jay.fxi.ui.graph

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * U3 / P-22: the switch groups of the free chart, as iOS's `fxToggleGroups` and `tetherToggleGroups` lay them out. Inputs
 * are the series a free snapshot can carry; the paid chart's split is pinned in `GraphV2ToggleGroupsTest`.
 */
class GraphToggleGroupsTest {

    private data class S(val id: String, val axis: String?)

    private fun group(vararg series: S) = groupGraphToggles(series.toList(), { it.id }, { it.axis })
    private fun ids(list: List<S>) = list.map { it.id }

    /** 달러: 달러지수 on the left, 인베스팅·국민·하나 first among the references, the rest in server order. */
    @Test
    fun theDollarTab() {
        val groups = group(
            S("shinhan.usd", "krw"), S("hana.usd", "krw"), S("woori.usd", "krw"), S("kb.usd", "krw"),
            S("investing.usd", "krw"), S("dxy", "index")
        )
        assertEquals(listOf("dxy"), ids(groups.indices))
        assertEquals(emptyList<String>(), ids(groups.exchanges))
        assertEquals(
            listOf("investing.usd", "kb.usd", "hana.usd", "shinhan.usd", "woori.usd"),
            ids(groups.references)
        )
    }

    /** 엔화·유로: no index, no exchange — the references are the server's order, none of them being in iOS's list. */
    @Test
    fun theYenTabKeepsTheServersOrder() {
        val groups = group(S("investing.jpy", "krw"), S("kb.jpy", "krw"), S("hana.jpy", "krw"), S("shinhan.jpy", "krw"))
        assertEquals(emptyList<String>(), ids(groups.indices))
        assertEquals(emptyList<String>(), ids(groups.exchanges))
        assertEquals(listOf("investing.jpy", "kb.jpy", "hana.jpy", "shinhan.jpy"), ids(groups.references))
    }

    /** 테더: the indices on the left, the five exchanges in catalog order, the references ordered. */
    @Test
    fun theTetherTab() {
        val groups = group(
            S("bithumb.usdt-krw", "krw"), S("upbit.usdt-krw", "krw"), S("hana.usd", "krw"), S("dxy", "index"),
            S("coinone.usdt-krw", "krw"), S("investing.usd", "krw"), S("korbit.usdt-krw", "krw"),
            S("gopax.usdt-krw", "krw"), S("kb.usd", "krw"), S("dxy_futures", "index")
        )
        assertEquals(listOf("dxy", "dxy_futures"), ids(groups.indices))
        assertEquals(
            listOf("bithumb.usdt-krw", "upbit.usdt-krw", "coinone.usdt-krw", "korbit.usdt-krw", "gopax.usdt-krw"),
            ids(groups.exchanges)
        )
        assertEquals(listOf("investing.usd", "kb.usd", "hana.usd"), ids(groups.references))
    }

    /**
     * An exchange is one of the five by exact id, as iOS's `freeTetherExchangeSeriesIds`: a look-alike suffix is not one. It is
     * still given a switch — as a reference, after the known ones — so no line goes without its switch.
     */
    @Test
    fun onlyTheFiveExactIdsAreExchanges() {
        val groups = group(S("other.usdt-krw", "krw"), S("upbit.usdt-krw", "krw"), S("investing.usd", "krw"), S("mystery", null))
        assertEquals(listOf("upbit.usdt-krw"), ids(groups.exchanges))
        assertEquals(listOf("investing.usd", "other.usdt-krw", "mystery"), ids(groups.references))
    }

    @Test
    fun nothingIsNothing() {
        val groups = group()
        assertEquals(GraphToggleGroups<S>(emptyList(), emptyList(), emptyList()), groups)
    }
}
