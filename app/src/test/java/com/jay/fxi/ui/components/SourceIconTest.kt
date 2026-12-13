package com.jay.fxi.ui.components

import com.jay.fxi.R
import com.jay.fxi.domain.model.Bank
import com.jay.fxi.domain.model.Exchange
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.security.MessageDigest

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

    /**
     * 디지털엑스 (formerly 코빗) draws the exchange's new PNGs as supplied, byte for byte: the 65px one in both small slots and the
     * 200px one in the large slot, and no other density keeps an older logo under the same name.
     */
    @Test
    fun `the DigitalX logos are the supplied bytes at both sizes and nowhere else`() {
        val small = "f0e450c2e6cb0136015ed62b95bdfa484474cc2eef9e8eb1cff71e4c5a0c659e"
        val large = "6c610f00081dbbab5288d8f8156d10b7858a87ac8f36776d02eb205fa7d50186"
        val expected = mapOf(
            "drawable/ic_exchange_korbit.png" to (small to 65),
            "drawable-xhdpi/ic_exchange_korbit.png" to (small to 65),
            "drawable-xxhdpi/ic_exchange_korbit_large.png" to (large to 200)
        )
        val res = File("src/main/res")
        val found = res.listFiles().orEmpty().filter { it.isDirectory }.flatMap { dir ->
            dir.listFiles().orEmpty().filter { it.name.startsWith("ic_exchange_korbit") }.map { "${dir.name}/${it.name}" }
        }.toSet()
        assertEquals(expected.keys, found)
        for ((path, want) in expected) {
            val bytes = File(res, path).readBytes()
            val sha = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
            assertEquals(path, want.first, sha)
            assertEquals(path, listOf(want.second, want.second), listOf(ByteBuffer.wrap(bytes, 16, 4).int, ByteBuffer.wrap(bytes, 20, 4).int))
        }
    }

    @Test
    fun `the three brands too dark for black get an edge on their bar, the other two do not`() {
        assertEquals(setOf("upbit", "korbit", "gopax"), Exchange.entries.filter { it.outlinedBar }.map { it.code }.toSet())
    }
}
