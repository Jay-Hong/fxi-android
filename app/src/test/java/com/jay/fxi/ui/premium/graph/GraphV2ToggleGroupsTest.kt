package com.jay.fxi.ui.premium.graph

import com.jay.fxi.ui.graph.GraphSeriesStyle
import com.jay.fxi.ui.graph.GraphToggleGroups
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

/**
 * U3 / P-22: the paid chart's switch groups. On the tether tab the header splits the exchanges — krw-axis series whose asset
 * is USDT, as iOS `tetherToggleGroups` reads them — out of [arrangeGraphV2Toggles]'s reference flow; both sides keep that
 * flow's order (the futures still first among the references), the index column is untouched, an FX tab has no exchange
 * group, and no switch is dropped.
 */
class GraphV2ToggleGroupsTest {

    private fun toggle(id: String, axis: String = "krw") =
        GraphV2SeriesToggle(id, GraphSeriesStyle(0xFF000000, "label:$id", 1.5f), selected = false, enabled = true, axisGroup = axis)

    @Test
    fun theTetherTabSplitsItsExchangesOutOfThePaidOrder() {
        val dxy = toggle("dxy", "index")
        val dxyFutures = toggle("dxy_futures", "index")
        val bithumb = toggle("bithumb.usdt-krw")
        val upbit = toggle("upbit.usdt-krw")
        val coinone = toggle("coinone.usdt-krw")
        val korbit = toggle("korbit.usdt-krw")
        val gopax = toggle("gopax.usdt-krw")
        val newExchange = toggle("other.usdt-krw")
        val futures = toggle("krx.usd-krw-futures")
        val investing = toggle("investing.usd")
        val kb = toggle("kb.usd")
        val hana = toggle("hana.usd")
        val input = listOf(bithumb, hana, upbit, dxy, coinone, investing, korbit, newExchange, futures, gopax, kb, dxyFutures)

        val groups = graphV2ToggleGroups(input, isTether = true)

        assertEquals(listOf(dxy, dxyFutures), groups.indices)
        assertEquals(listOf(bithumb, upbit, coinone, korbit, newExchange, gopax), groups.exchanges)
        assertEquals(listOf(futures, investing, kb, hana), groups.references)
        groups.references.zip(listOf(futures, investing, kb, hana)).forEach { (out, inp) -> assertSame(inp, out) }
    }

    /** iOS `liveTopicKey`: the id is split once after its source, and an asset without a "-" is read as "-krw". */
    @Test
    fun anExchangeIsAKrwSeriesWhoseAssetIsUsdt() {
        assertEquals(true, isPaidTetherExchange(toggle("other.usdt")))
        assertEquals(true, isPaidTetherExchange(toggle("..bithumb.usdt-krw")))
        assertEquals(false, isPaidTetherExchange(toggle("foo.bar.usdt-krw")))
        assertEquals(false, isPaidTetherExchange(toggle("usdt-krw")))
        assertEquals(false, isPaidTetherExchange(toggle("bithumb.")))
        assertEquals(false, isPaidTetherExchange(toggle("bithumb.usdt-krw", "index")))
        assertEquals(false, isPaidTetherExchange(toggle("bithumb.usdt-krw", "usd")))
        assertEquals(false, isPaidTetherExchange(toggle("investing.usd")))
    }

    /** Off the krw axis a USDT id is no exchange, and it keeps its switch among the references rather than vanishing. */
    @Test
    fun aSeriesNoGroupClaimsStaysAReference() {
        val bithumb = toggle("bithumb.usdt-krw")
        val elsewhere = toggle("odd.usdt-krw", "usd")
        val investing = toggle("investing.usd")

        val groups = graphV2ToggleGroups(listOf(elsewhere, bithumb, investing), isTether = true)

        assertEquals(listOf(bithumb), groups.exchanges)
        assertEquals(listOf(investing, elsewhere), groups.references)
    }

    @Test
    fun anFxTabHasNoExchanges() {
        val dxy = toggle("dxy", "index")
        val shinhan = toggle("shinhan.usd")
        val investing = toggle("investing.usd")
        val futures = toggle("krx.usd-krw-futures")
        val stray = toggle("bithumb.usdt-krw")

        val groups = graphV2ToggleGroups(listOf(shinhan, stray, investing, dxy, futures), isTether = false)

        assertEquals(listOf(dxy), groups.indices)
        assertEquals(emptyList<GraphV2SeriesToggle>(), groups.exchanges)
        assertEquals(listOf(futures, investing, shinhan, stray), groups.references)
    }

    @Test
    fun nothingIsNothing() {
        val none = GraphToggleGroups<GraphV2SeriesToggle>(emptyList(), emptyList(), emptyList())
        assertEquals(none, graphV2ToggleGroups(emptyList(), isTether = true))
        assertEquals(none, graphV2ToggleGroups(emptyList(), isTether = false))
    }
}
