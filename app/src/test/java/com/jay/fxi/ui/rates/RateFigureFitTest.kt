package com.jay.fxi.ui.rates

import kotlin.math.ceil
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Polish r3: [RateFigureFit] — how far the figure in a rate bar shrinks, as iOS's `minimumScaleFactor(0.8)`. The widths here are
 * made up; the device test measures real ones.
 */
class RateFigureFitTest {

    /** A width proportional to the scale, and the scales it was asked for. */
    private class Linear(private val natural: Float) : (Float) -> Float {
        val asked = mutableListOf<Float>()
        override fun invoke(scale: Float): Float = (natural * scale).also { asked += scale }
    }

    @Test fun F01_aFigureThatFitsKeepsItsSize() {
        val width = Linear(100f)
        assertEquals(1f, RateFigureFit.scale(100f, width), 0f)
        assertEquals("measured once, at its own size", listOf(1f), width.asked)
        assertEquals(1f, RateFigureFit.scale(150f, Linear(100f)), 0f)
    }

    @Test fun F02_aFigureTooWideShrinksToTheRoom() {
        val width = Linear(100f)
        val scale = RateFigureFit.scale(90f, width)
        assertEquals(0.9f, scale, 1e-6f)
        assertEquals("the shrink is measured before it is taken", listOf(1f, scale), width.asked)
    }

    @Test fun F03_itShrinksNoFurtherThanTheFloor() {
        val width = Linear(100f)
        assertEquals(RateFigureFit.MIN_SCALE, RateFigureFit.scale(50f, width), 0f)
        assertEquals("at the floor it stops measuring", listOf(1f, RateFigureFit.MIN_SCALE), width.asked)
        assertEquals("exactly the floor's width still fits", RateFigureFit.MIN_SCALE, RateFigureFit.scale(80f, Linear(100f)), 0f)
    }

    /** Hinting is not linear: a shrink by the ratio can still come out a pixel wide, so it is measured and shrunk again. */
    @Test fun F04_aShrinkThatComesOutAPixelWideIsShrunkAgain() {
        val asked = mutableListOf<Float>()
        fun hinted(s: Float) = if (s >= 1f) 100f else ceil(99f * s) + 1f
        val scale = RateFigureFit.scale(90f) { s ->
            asked += s
            hinted(s)
        }
        assertTrue("it fits at the scale it returns: $scale", hinted(scale) <= 90f)
        assertTrue("corrected above the floor: $scale", scale > 0.8f && scale < 0.9f)
        assertEquals(listOf(1f, 0.9f, scale), asked)
    }

    /**
     * A width that never comes down to the room: after the corrections the floor is measured, and returned though it still
     * overflows.
     */
    @Test fun F05_aShrinkNeverMeasuredToFitIsNotTaken() {
        val asked = mutableListOf<Float>()
        val stubborn: (Float) -> Float = { s -> asked += s; 100.5f }
        assertEquals(RateFigureFit.MIN_SCALE, RateFigureFit.scale(100f, stubborn), 0f)
        assertEquals(RateFigureFit.PASSES + 1, asked.size)
        assertTrue("earlier probes are above the floor: $asked", asked.dropLast(1).all { it > 0.8f })
        assertEquals("the last probe measures the floor", 0.8f, asked.last(), 0f)
    }

    @Test fun F06_noRoomGetsTheFloorWithoutMeasuring() {
        for (room in listOf(0f, -12f, Float.NaN)) {
            val width = Linear(100f)
            assertEquals("room $room", RateFigureFit.MIN_SCALE, RateFigureFit.scale(room, width), 0f)
            assertEquals("room $room", emptyList<Float>(), width.asked)
        }
    }

    @Test fun F07_anEmptyFigureFits() {
        assertEquals(1f, RateFigureFit.scale(70f, Linear(0f)), 0f)
    }
}
