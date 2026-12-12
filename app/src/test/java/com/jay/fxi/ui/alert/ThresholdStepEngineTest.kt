package com.jay.fxi.ui.alert

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The −/＋ steps of the bank and tether inputs, the iOS `ThresholdStepEngineTests` cases for the two policies Android uses. */
class ThresholdStepEngineTest {
    private fun engine(policy: ThresholdStepPolicy, range: ClosedFloatingPointRange<Double>? = null) =
        ThresholdStepEngine(policy, range)

    /** A hold of [ticks] ticks from [from], each tick reading the value the last one wrote. */
    private fun hold(e: ThresholdStepEngine, from: Double, direction: Int, ticks: Int): List<ThresholdStepEngine.Step> {
        var current = from
        return List(ticks) { e.next(current, direction).also { current = it.value } }
    }

    private fun close(expected: Double, actual: Double, msg: String = "") = assertEquals(msg, expected, actual, 0.0001)

    @Test
    fun `a value too large or not finite is left as it is`() {
        for (policy in ThresholdStepPolicy.entries) for (bad in listOf(1e20, 1e300, Double.POSITIVE_INFINITY,
            Double.NEGATIVE_INFINITY, -1e20, Double.NaN)) {
            val held = engine(policy).next(bad, 1).value
            val tapped = engine(policy).tap(bad, 1)
            if (bad.isNaN()) assertTrue(held.isNaN() && tapped.isNaN()) else { assertEquals(bad, held, 0.0); assertEquals(bad, tapped, 0.0) }
        }
        close(1401.0, engine(ThresholdStepPolicy.INTEGER).next(1400.0, 1).value)
    }

    @Test
    fun `a bank tap snaps a second decimal to the tenth, else moves a tenth`() {
        val e = engine(ThresholdStepPolicy.BANK)
        close(1453.30, e.tap(1453.27, 1))
        close(1453.20, e.tap(1453.27, -1))
        close(1453.40, e.tap(1453.30, 1))
        close(1453.20, e.tap(1453.30, -1))
        close(1454.10, e.tap(1454.00, 1), "a tap on a whole won keeps the tenth")
        close(1453.90, e.tap(1454.00, -1))
        close(1454.00, e.tap(1453.97, 1))
    }

    @Test
    fun `a bank hold snaps first, and a snap onto a whole won pauses there and turns to the won`() {
        val up = engine(ThresholdStepPolicy.BANK)
        val first = up.next(1453.97, 1)
        close(1454.0, first.value); assertEquals(500L, first.delayMs)
        close(1455.0, up.next(1454.0, 1).value)
        val down = engine(ThresholdStepPolicy.BANK).next(1453.02, -1)
        close(1453.0, down.value); assertEquals(500L, down.delayMs)
        val fine = engine(ThresholdStepPolicy.BANK).next(1453.27, 1)
        close(1453.3, fine.value); assertEquals(110L, fine.delayMs)
    }

    @Test
    fun `a bank hold moves a tenth to the whole won, pauses, then moves a won at shortening intervals`() {
        val seq = hold(engine(ThresholdStepPolicy.BANK), 1453.6, 1, 21)
        close(1453.7, seq[0].value); assertEquals(110L, seq[0].delayMs)
        close(1453.8, seq[1].value)
        close(1453.9, seq[2].value)
        close(1454.0, seq[3].value); assertEquals(500L, seq[3].delayMs)
        close(1455.0, seq[4].value)
        assertEquals(List(5) { 300L } + List(10) { 180L } + listOf(80L, 80L), seq.drop(4).map { it.delayMs })
        val minus = hold(engine(ThresholdStepPolicy.BANK), 1454.3, -1, 4)
        assertEquals(listOf(1454.2, 1454.1, 1454.0, 1453.0), minus.map { Math.round(it.value * 10) / 10.0 })
    }

    @Test
    fun `a bank hold on a whole won goes straight to the won`() {
        val seq = hold(engine(ThresholdStepPolicy.BANK), 1454.0, 1, 3)
        assertEquals(listOf(1455.0, 1456.0, 1457.0), seq.map { it.value })
        assertEquals(300L, seq[0].delayMs)
    }

    @Test
    fun `a tether step is a whole won, faster the longer it is held, with no pause`() {
        val e = engine(ThresholdStepPolicy.INTEGER)
        close(5.0, e.tap(4.0, 1)); close(3.0, e.tap(4.0, -1))
        val seq = hold(engine(ThresholdStepPolicy.INTEGER), 4.0, 1, 6)
        assertEquals(listOf(5.0, 6.0, 7.0, 8.0, 9.0, 10.0), seq.map { it.value })
        assertEquals(listOf(300L, 300L, 300L, 300L, 300L, 180L), seq.map { it.delayMs })
    }

    @Test
    fun `a value stays inside the range, or at or above zero without one`() {
        val floor = hold(engine(ThresholdStepPolicy.BANK), 0.2, -1, 5)
        close(0.1, floor[0].value); close(0.0, floor[1].value); assertEquals(500L, floor[1].delayMs)
        assertTrue(floor.all { it.value >= 0.0 })
        val range = 730.0..2180.0
        assertTrue(hold(engine(ThresholdStepPolicy.INTEGER, range), 2175.0, 1, 10).all { it.value <= 2180.0 })
        close(2180.0, engine(ThresholdStepPolicy.INTEGER, range).tap(3000.0, 1), "an input above the range comes back to its top")
        close(730.0, engine(ThresholdStepPolicy.BANK, range).tap(10.0, -1), "an input below the range comes back to its bottom")
    }

    @Test
    fun `each press starts fine again`() {
        val first = engine(ThresholdStepPolicy.BANK)
        hold(first, 1453.9, 1, 3)
        close(1456.0, first.next(1455.0, 1).value, "the first press is coarse by now")
        close(1455.2, engine(ThresholdStepPolicy.BANK).next(1455.3, -1).value, "a new press on a decimal moves a tenth")
    }

    @Test
    fun `an fx tap moves a tenth with no snap, and an fx hold goes a tenth to the whole won, pauses, then a won`() {
        val range = -100.0..100.0
        val e = engine(ThresholdStepPolicy.FX, range)
        close(4.9, e.tap(4.8, 1))
        close(4.7, e.tap(4.8, -1))
        close(5.1, e.tap(5.0, 1), "a tap on a whole won keeps the tenth")
        close(-3.6, e.tap(-3.5, -1))
        val up = hold(engine(ThresholdStepPolicy.FX, range), 4.8, 1, 4)
        assertEquals(listOf(4.9, 5.0, 6.0, 7.0), up.map { it.value })
        assertEquals(listOf(110L, 500L, 300L, 300L), up.map { it.delayMs })
        val down = hold(engine(ThresholdStepPolicy.FX, range), -9.8, -1, 3)
        assertEquals(listOf(-9.9, -10.0, -11.0), down.map { it.value })
        assertEquals(listOf(110L, 500L, 300L), down.map { it.delayMs })
        assertEquals(listOf(6.0, 7.0), hold(engine(ThresholdStepPolicy.FX, range), 5.0, 1, 2).map { it.value })
        close(100.0, hold(engine(ThresholdStepPolicy.FX, range), 99.8, 1, 4).last().value)
    }

    @Test
    fun `a landed value goes on as if a fine move had just ended there`() {
        val fx = engine(ThresholdStepPolicy.FX, 0.0..999.0)
        val first = fx.landed(4.9)
        close(4.9, first.value); assertEquals(110L, first.delayMs)
        val toWhole = fx.next(4.9, 1)
        close(5.0, toWhole.value); assertEquals(500L, toWhole.delayMs)
        val whole = engine(ThresholdStepPolicy.FX, 0.0..999.0)
        assertEquals(500L, whole.landed(5.0).delayMs)
        val coarse = whole.next(5.0, 1)
        close(6.0, coarse.value); assertEquals(300L, coarse.delayMs)
        val integer = engine(ThresholdStepPolicy.INTEGER, 0.0..999.0)
        val landed = integer.landed(4.0)
        close(4.0, landed.value); assertEquals(300L, landed.delayMs)
        assertEquals(List(4) { 300L } + 180L, hold(integer, 4.0, 1, 5).map { it.delayMs })
        close(999.0, engine(ThresholdStepPolicy.INTEGER, 0.0..999.0).landed(1500.0).value)
        assertTrue(engine(ThresholdStepPolicy.FX, null).landed(Double.NaN).value.isNaN())
    }

    @Test
    fun `a negative half rounds away from zero, as Swift rounds`() {
        // Math.round(-0.5) is 0, Swift's (-0.5).rounded() is -1: one step up then lands on 0 on iOS, not 1.
        close(0.0, engine(ThresholdStepPolicy.INTEGER).tap(-0.5, 1))
        close(0.0, engine(ThresholdStepPolicy.INTEGER).next(-0.5, 1).value)
        close(2.0, engine(ThresholdStepPolicy.INTEGER).tap(2.5, -1), "a positive half still rounds up first")
    }

    @Test
    fun `a typed zero is stepped from, not replaced by the quote`() {
        assertEquals(0.0, BankAlertEditor.stepValue("0"))
        assertEquals(0.0, BankAlertEditor.stepValue("0.00"))
        assertEquals(1454.1, BankAlertEditor.stepValue("1454.1"))
        assertNull(BankAlertEditor.stepValue(""))
        assertNull(BankAlertEditor.stepValue("1.2.3"))
        assertEquals(0.0, SourceAlertEditor.stepValue("0"))
        assertEquals(0.0, SourceAlertDraftRules.normalize("0.4", allowZero = true))
        assertNull("saving still refuses zero", SourceAlertDraftRules.normalize("0"))
        assertNull(SourceAlertEditor.normalize("0"))
        // iOS: 0 with a 1454 quote, then ＋, lands on the range's bottom.
        close(730.0, engine(ThresholdStepPolicy.INTEGER, 730.0..2180.0).tap(SourceAlertEditor.stepValue("0")!!, 1))
    }
}
