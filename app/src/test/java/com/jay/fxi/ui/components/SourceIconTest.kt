package com.jay.fxi.ui.components

import com.jay.fxi.R
import com.jay.fxi.domain.model.Bank
import com.jay.fxi.domain.model.Exchange
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Which logo a source code draws: every bank and every exchange has one, both sizes; an unknown code has none. */
class SourceIconTest {
    @Test
    fun `each exchange draws its own iOS logo, the small one on bars and the large one in sheets`() {
        val expected = mapOf(
            "upbit" to (R.drawable.ic_exchange_upbit to R.drawable.ic_exchange_upbit_large),
            "bithumb" to (R.drawable.ic_exchange_bithumb to R.drawable.ic_exchange_bithumb_large),
            "coinone" to (R.drawable.ic_exchange_coinone to R.drawable.ic_exchange_coinone_large),
            "korbit" to (R.drawable.ic_exchange_korbit to R.drawable.ic_exchange_korbit_large),
            "gopax" to (R.drawable.ic_exchange_gopax to R.drawable.ic_exchange_gopax_large)
        )
        assertEquals(Exchange.entries.map { it.code }.toSet(), expected.keys)
        for ((code, icons) in expected) {
            assertEquals(code, icons.first, sourceIconRes(code, highRes = false))
            assertEquals(code, icons.second, sourceIconRes(code, highRes = true))
        }
        assertEquals("ten distinct images for five exchanges", 10, expected.values.flatMap { listOf(it.first, it.second) }.toSet().size)
    }

    @Test
    fun `a bank still draws its own logo`() {
        for (bank in Bank.entries) {
            assertEquals(bank.code, bank.iconRes, sourceIconRes(bank.code, highRes = false))
            assertEquals(bank.code, bank.iconResLarge, sourceIconRes(bank.code, highRes = true))
        }
    }

    @Test
    fun `an unknown code draws no logo and falls back to two letters`() {
        assertNull(sourceIconRes("krw", highRes = false))
        assertNull(sourceIconRes("", highRes = true))
        assertEquals("새거", sourceMonogram("새거래소"))
        assertEquals("a", sourceMonogram("a"))
    }

    @Test
    fun `the three brands too dark for black get an edge on their bar, the other two do not`() {
        assertEquals(setOf("upbit", "korbit", "gopax"), Exchange.entries.filter { it.outlinedBar }.map { it.code }.toSet())
    }
}
