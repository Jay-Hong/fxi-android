package com.jay.fxi.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.PixelMap
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.jay.fxi.ui.alert.ComparisonGridItem
import com.jay.fxi.ui.alert.ComparisonSourceGrid
import com.jay.fxi.ui.rates.KRX_COLOR_HEX
import com.jay.fxi.ui.rates.KRX_ROW_LABEL
import com.jay.fxi.ui.rates.KRX_SOURCE
import com.jay.fxi.ui.theme.CardBackground
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import kotlin.math.abs

/**
 * S10-48: the futures wear a white gift box on their own colour, as on iOS, not the first two letters of their name. Read from
 * the pixels, because the box is a picture. The density is fixed at 4px per dp so that every place below is a whole pixel.
 */
class SourceIconKrxDeviceTest {
    @get:Rule val rule = createComposeRule()

    private val px = 4

    private fun show(sideDp: Int, code: String = KRX_SOURCE, selected: Boolean = true, decorative: Boolean = false,
        modifier: Modifier = Modifier.size(sideDp.dp)): PixelMap {
        rule.setContent {
            CompositionLocalProvider(LocalDensity provides Density(px.toFloat(), 1f)) {
                Box(Modifier.testTag("ground").background(Color.Black)) {
                    SourceIcon(code, KRX_ROW_LABEL, modifier, selected = selected, decorative = decorative)
                }
            }
        }
        val image: ImageBitmap = rule.onNodeWithTag("ground").captureToImage()
        assertEquals("premise: $px px per dp", sideDp * px to sideDp * px, image.width to image.height)
        return image.toPixelMap()
    }

    private fun near(what: String, want: Color, got: Color, tolerance: Float = 3f / 255) = assertTrue("$what: want $want, got $got",
        abs(want.red - got.red) <= tolerance && abs(want.green - got.green) <= tolerance && abs(want.blue - got.blue) <= tolerance)

    /** The first and last column, then row, that holds the box's white. */
    private fun PixelMap.whiteEdges(): List<Int> {
        val white = (0 until height).flatMap { y -> (0 until width).filter { x -> this[x, y].let { it.red > 0.9f && it.green > 0.9f } }.map { it to y } }
        assertTrue("some white is drawn", white.isNotEmpty())
        return listOf(white.minOf { it.first }, white.maxOf { it.first }, white.minOf { it.second }, white.maxOf { it.second })
    }

    /** Where a coordinate of the drawing, 21 wide and 21 high, lands in a mark of [sideDp]. */
    private fun place(at: Float, sideDp: Int): Float = 5 * px + at / 21 * (sideDp - 10) * px

    private fun assertGiftBox(map: PixelMap, sideDp: Int) {
        fun at(x: Float, y: Float) = map[place(x, sideDp).toInt(), place(y, sideDp).toInt()]
        val ground = Color(KRX_COLOR_HEX)
        near("$sideDp left edge", ground, map[px, map.height / 2])
        near("$sideDp above the box", ground, map[map.width / 2, 3 * px])
        near("$sideDp the corner is cut off", Color.Black, map[0, 0])
        near("$sideDp the ribbon", Color.White, at(10.5f, 15.5f))
        near("$sideDp the lid's top edge", Color.White, at(5.5f, 6.3f))
        near("$sideDp the box's floor", Color.White, at(6.5f, 20f))
        near("$sideDp inside the box, left", ground, at(6.8f, 15.5f))
        near("$sideDp inside the box, right", ground, at(14.2f, 15.5f))
        near("$sideDp inside the left bow", ground, at(7.75f, 3.7f))
        near("$sideDp inside the right bow", ground, at(13.25f, 3.7f))
        // 5dp in from every side whatever the size, and the box all but fills the rest: on a bar 16.3 by 17.8 of 18dp (iOS 16.2 by 17.7).
        val want = listOf(1f, 20f, 0f, 20.8f).map { place(it, sideDp) }
        map.whiteEdges().zip(want).forEachIndexed { i, (got, w) -> assertTrue("$sideDp white edge $i: want $w, got $got", abs(got - w) <= 2f) }
    }

    @Test fun onABarItIsAWhiteGiftBoxOnTheFuturesColour() = assertGiftBox(show(28), 28)

    @Test fun inAPickerTheMarginStays5dpAndTheBoxGrows() = assertGiftBox(show(48), 48)

    @Test fun aCallerThatNamesNoSizeGetsTheBarsMark() = assertGiftBox(show(28, modifier = Modifier), 28)

    @Test fun itReadsTheNameAndDrawsNoLetters() {
        show(28)
        rule.onNodeWithContentDescription(KRX_ROW_LABEL).assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Image))
        rule.onAllNodesWithText("달러").assertCountEquals(0)
    }

    @Test fun besideItsOwnNameItStaysSilent() {
        assertGiftBox(show(28, decorative = true), 28)
        rule.onAllNodesWithContentDescription(KRX_ROW_LABEL).assertCountEquals(0)
        rule.onAllNodesWithText("달러").assertCountEquals(0)
    }

    /** The logo's own rule: a tenth of the colour left, then half as strong — over black here, so every value halves. */
    @Test fun unselectedItGreysAndHalvesAsALogoDoes() {
        val map = show(48, selected = false)
        val c = Color(KRX_COLOR_HEX)
        val light = 0.213f * c.red + 0.715f * c.green + 0.072f * c.blue
        fun grey(v: Float) = (0.1f * v + 0.9f * light) / 2
        near("ground", Color(grey(c.red), grey(c.green), grey(c.blue)), map[px, map.height / 2])
        near("ribbon", Color(0.5f, 0.5f, 0.5f), map[map.width / 2, place(15.5f, 48).toInt()])
    }

    /** The difference and kimchi pickers: the chosen cell is ringed and tinted in the futures' own colour, as iOS does. */
    @Test fun chosenInThePickerItsCellIsRingedInTheFuturesColour() {
        val legs = listOf(KRX_SOURCE to true, "hana" to false)
        rule.setContent {
            CompositionLocalProvider(LocalDensity provides Density(px.toFloat(), 1f)) {
                Box(Modifier.width(200.dp)) {
                    ComparisonSourceGrid(legs.map { (code, on) -> ComparisonGridItem(code to "usd-krw", on, null, code) }, null, true, {})
                }
            }
        }
        val map = rule.onNodeWithTag("comparison-pick-$KRX_SOURCE").captureToImage().toPixelMap()
        val violet = Color(KRX_COLOR_HEX)
        // The ring is 2.5dp wide and starts 3dp in; outside it only the 15% ground is drawn.
        near("the ring, left", violet, map[17, map.height / 2])
        near("the ring, below", violet, map[map.width / 2, map.height - 18])
        near("the ground", violet.copy(alpha = 0.15f).compositeOver(CardBackground), map[6, map.height / 2])
        val other = rule.onNodeWithTag("comparison-pick-hana").captureToImage().toPixelMap()
        near("no ring on the other cell", CardBackground, other[17, other.height / 2])
    }

    @Test fun anUnknownCodeStillShowsTwoLetters() {
        show(28, code = "krw")
        rule.onAllNodesWithText("달러").assertCountEquals(1)
    }
}
