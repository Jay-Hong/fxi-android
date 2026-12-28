package com.jay.fxi.ui.rates

import androidx.compose.ui.graphics.Color
import com.jay.fxi.domain.model.Bank
import com.jay.fxi.domain.model.Exchange
import com.jay.fxi.ui.graph.GraphSeriesStyles
import com.jay.fxi.ui.rates.view.rateBarColorOf
import org.junit.Assert.assertEquals
import org.junit.Test

/** S10-46: the futures' bar, graph line and graph switch are the one colour iOS draws them in. */
class KrxColorTest {

    @Test
    fun theFuturesBarLineAndSwitchAreIosPurple() {
        val purple = 0xFF7C3AED
        assertEquals("the graph's line and switch", purple, GraphSeriesStyles.of("krx.usd-krw-futures", "KRX 미국달러선물").colorHex)
        assertEquals("the rate bar", Color(purple), rateBarColorOf("krx"))
    }

    @Test
    fun nothingElseMoved() {
        assertEquals("another krx series is still unknown", 0xFFE8EAED, GraphSeriesStyles.colorOf("krx.other"))
        assertEquals(Color(0xFF4A4A4A), rateBarColorOf("unknown"))
        Bank.entries.forEach { assertEquals(it.code, Color(it.colorHex), rateBarColorOf(it.code)) }
        Exchange.entries.forEach { assertEquals(it.code, Color(it.colorHex), rateBarColorOf(it.code)) }
    }
}
