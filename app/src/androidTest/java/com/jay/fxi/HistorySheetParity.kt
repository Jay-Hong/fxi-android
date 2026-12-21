package com.jay.fxi

import androidx.activity.ComponentActivity
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.AndroidComposeTestRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.jay.fxi.domain.model.AlertCondition
import com.jay.fxi.ui.alert.BankHistoryConditionText
import com.jay.fxi.ui.alert.HISTORY_SURFACE_TAG
import com.jay.fxi.ui.alert.symbol
import com.jay.fxi.ui.theme.NegativeColor
import com.jay.fxi.ui.theme.PositiveColor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import kotlin.math.abs

/** S10-43: where the system bars leave the screen, in screen pixels: the safe top and the foot above the navigation bar. */
private fun AndroidComposeTestRule<*, out ComponentActivity>.safeScreen(): Pair<Int, Int> {
    var top = 0
    var foot = 0
    runOnUiThread {
        val decor = activity.window.decorView
        val insets = checkNotNull(ViewCompat.getRootWindowInsets(decor))
            .getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
        val at = IntArray(2).also { decor.getLocationOnScreen(it) }
        top = at[1] + insets.top
        foot = at[1] + decor.height - insets.bottom
    }
    return top to foot
}

/**
 * S10-43: the open history sheet's drawn top and bottom on the screen. The tagged surface's own semantics are taken before
 * M3's drag offset (the sheet's modifier sits outside its anchors), so its position is that of the undragged box; the drawn
 * top is that of its topmost child, the drag handle, and the bottom that top plus the surface's height.
 */
private fun AndroidComposeTestRule<*, out ComponentActivity>.drawnSheet(): Pair<SemanticsNode, Pair<Float, Float>> {
    val surface = onNodeWithTag(HISTORY_SURFACE_TAG, useUnmergedTree = true).fetchSemanticsNode()
    val top = checkNotNull(surface.children.minOfOrNull { it.positionOnScreen.y }) { "premise: the sheet draws its handle" }
    return surface to (top to top + surface.size.height)
}

/**
 * S10-43: the open history sheet rises as iOS's large sheet, the size of the app's other large sheets (0.9 of the window): its
 * top stands within the top eighth of the screen between the system bars, with a strip of the scrim at least 12 dp tall left
 * above it, and it runs down to the screen's foot. The old sheet, its list a fixed 400 dp, stopped about a third down.
 * Returns the sheet's drawn top in screen pixels.
 */
internal fun AndroidComposeTestRule<*, out ComponentActivity>.assertLargeHistorySheet(label: String): Float {
    waitForIdle()
    val (_, drawn) = drawnSheet()
    val (sheetTop, sheetBottom) = drawn
    val (top, foot) = safeScreen()
    val room = (foot - top).toFloat()
    val strip = sheetTop - top
    assertTrue("$label: a strip of the scrim above the sheet ($strip px)", strip >= 12 * density.density)
    assertTrue("$label: the sheet's top within the top eighth of the screen ($strip of $room px)", strip <= room / 8f)
    assertTrue("$label: the sheet runs to the screen's foot ($sheetBottom of $foot px)", sheetBottom >= foot - 1f)
    return sheetTop
}

/** S10-43: the screen point in the scrim strip between the status bar and the open history sheet's drawn top. */
internal fun AndroidComposeTestRule<*, out ComponentActivity>.historyScrimPoint(): Pair<Int, Int> {
    val (surface, drawn) = drawnSheet()
    val (top, _) = safeScreen()
    assertTrue("premise: a scrim strip above the sheet (${drawn.first - top} px)", drawn.first - top >= 12 * density.density)
    return (surface.positionOnScreen.x + surface.size.width / 2f).toInt() to ((top + drawn.first) / 2f).toInt()
}

/**
 * S10-43: a bank or tether history row as iOS draws it, inside [row]. The condition is one text whose threshold is plain and
 * whose symbol and word alone take the direction's colour; the rate stands 12 dp after the name and condition column and
 * before the date block.
 */
internal fun AndroidComposeTestRule<*, out ComponentActivity>.assertHistoryRowParity(label: String, row: SemanticsMatcher,
    name: String, condition: BankHistoryConditionText, rate: String, date: String) {
    val inRow = hasAnyAncestor(row)
    fun node(text: String) = onNode(inRow and hasText(text), useUnmergedTree = true).fetchSemanticsNode()
    val shown = "${condition.threshold} ${condition.symbol} ${condition.name}"
    val conditionNode = node(shown)
    val annotated = conditionNode.config[SemanticsProperties.Text].single()
    val span = annotated.spanStyles.single()
    assertEquals("$label: only the symbol and word are coloured", "${condition.symbol} ${condition.name}",
        annotated.text.substring(span.start, span.end))
    assertEquals("$label: the colour of the direction",
        if (condition.symbol == AlertCondition.ABOVE.symbol) PositiveColor else NegativeColor, span.item.color)
    val nameBox: Rect = node(name).boundsInRoot
    val conditionBox = conditionNode.boundsInRoot
    val rateBox = node(rate).boundsInRoot
    val dateBox = node(date).boundsInRoot
    val info = maxOf(nameBox.right, conditionBox.right)
    val gap = (rateBox.left - info) / density.density
    assertTrue("$label: the rate stands 12 dp after the name and condition ($gap dp)", abs(gap - 12f) <= 1f)
    assertTrue("$label: the rate ends before the date block", rateBox.right < dateBox.left)
    assertTrue("$label: the rate centres on the row's text", rateBox.center.y in nameBox.top..conditionBox.bottom)
}
