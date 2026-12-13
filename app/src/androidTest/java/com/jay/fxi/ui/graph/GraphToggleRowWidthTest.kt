package com.jay.fxi.ui.graph

import android.content.res.Configuration
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/**
 * U3 / P-22, the tether arrangement of [GraphToggleRow] (Astra u3_review r2, change 1). The exchanges are measured before the
 * references, so without a share of their own a long exchange name took the whole width and left the references none. Under
 * Density(1f) on a 320dp row in a 320dp-wide window (so two exchanges stand to a row on any device), with a 48dp button and
 * no index column:
 * T01 — a 60-character exchange name still leaves every reference its own width, inside the row and clear of the button;
 * T02 — the five exchanges by the names their switches show still stand two to a row, so the share does not wrap the usual case;
 * T03 — a shortened switch (엑스 for 디지털엑스) is drawn as wide as its shown name and read once, by its full name.
 */
class GraphToggleRowWidthTest {
    @get:Rule val rule = createComposeRule()

    private val references = listOf("인베스팅", "국민은행", "하나은행")

    private fun show(exchanges: List<String>) {
        rule.setContent {
            val compact = Configuration(LocalConfiguration.current).apply { screenWidthDp = 320 }
            CompositionLocalProvider(
                LocalConfiguration provides compact,
                LocalDensity provides Density(1f),
            ) {
                GraphToggleRow(
                    groups = GraphToggleGroups(emptyList(), exchanges, references),
                    modifier = Modifier.width(320.dp).testTag("row"),
                    tetherLayout = true,
                    trailing = { Box(Modifier.size(48.dp).testTag("button")) },
                ) { name -> SourceToggleChip(name, Color.Gray, selected = true, modifier = Modifier.testTag("chip:$name")) }
            }
        }
        rule.waitForIdle()
    }

    private fun bounds(tag: String): Rect = rule.onNodeWithTag(tag, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot

    @Test fun T01_aLongExchangeNameLeavesTheReferencesTheirWidth() {
        show(listOf("x".repeat(60), "빗썸"))
        val row = bounds("row")
        val button = bounds("button")
        references.forEach {
            val chip = bounds("chip:$it")
            val label = rule.onNodeWithText(it, useUnmergedTree = true).fetchSemanticsNode()
            val layouts = mutableListOf<TextLayoutResult>()
            assertTrue(label.config[SemanticsActions.GetTextLayoutResult].action?.invoke(layouts) == true)
            val nameWidth = kotlin.math.ceil(layouts.single().multiParagraph.maxIntrinsicWidth)
            assertEquals("$it has its natural width and padding", nameWidth + 12f, chip.width, 0f)
            assertTrue("$it stays inside the row", chip.left >= row.left && chip.right <= row.right + 1f)
            assertFalse("$it overlaps the button", chip.overlaps(button))
        }
    }

    @Test fun T02_theFiveExchangesStillStandTwoToARow() {
        val names = listOf("업비트", "빗썸", "코인원", "엑스", "고팍스")
        show(names)
        val tops = names.map { bounds("chip:$it").top }
        assertEquals("업비트 and 빗썸 share the first row", tops[0], tops[1], 1f)
        assertEquals("코인원 and 엑스 share the second row", tops[2], tops[3], 1f)
        assertTrue("the second row is below the first", tops[2] > tops[0] + 1f)
        assertTrue("고팍스 starts the third row", tops[4] > tops[2] + 1f)
    }

    @Test fun T03_aShortenedNameIsDrawnShortAndReadInFull() {
        rule.setContent {
            CompositionLocalProvider(LocalDensity provides Density(1f)) {
                Row {
                    // Merged like the real switches, whose toggleable modifier merges the name into them.
                    SourceToggleChip("엑스", Color.Gray, selected = true,
                        modifier = Modifier.testTag("short").semantics(mergeDescendants = true) {}, spokenLabel = "디지털엑스")
                    SourceToggleChip("엑스", Color.Gray, selected = true, modifier = Modifier.testTag("plain").semantics(mergeDescendants = true) {})
                }
            }
        }
        rule.waitForIdle()
        fun read(tag: String) = rule.onNodeWithTag(tag).fetchSemanticsNode().config
        assertEquals(listOf("디지털엑스"), read("short")[SemanticsProperties.Text].map { it.text })
        assertEquals(null, read("short").getOrNull(SemanticsProperties.ContentDescription))
        assertEquals(listOf("엑스"), read("plain")[SemanticsProperties.Text].map { it.text })
        assertEquals("drawn as its shown name", bounds("plain").width, bounds("short").width, 0f)
        assertEquals("drawn as its shown name", bounds("plain").height, bounds("short").height, 0f)
    }
}
