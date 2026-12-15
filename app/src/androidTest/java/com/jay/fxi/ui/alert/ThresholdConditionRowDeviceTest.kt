package com.jay.fxi.ui.alert

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jay.fxi.data.remote.dto.RepeatIntervalChange
import com.jay.fxi.domain.model.AlertCondition
import com.jay.fxi.domain.model.Bank
import com.jay.fxi.domain.model.SupportedCurrency
import com.jay.fxi.ui.theme.FXiTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/**
 * A1 (polish r8): the bank and tether threshold rows keep the whole value in sight on a narrow window. A 320dp window cut
 * `1470.10` to `147(` (R4c/polish_r7/a1_narrow_measure). Below the width that gives the field `8888.88` and 4dp, the condition
 * button goes under the box; above it the row is the old side-by-side row. Windows are simulated with a fixed density of 3.0
 * and the app's own theme, so its 1.1 font cap applies.
 */
class ThresholdConditionRowDeviceTest {
    @get:Rule val compose = createComposeRule()

    /**
     * [width] is the window in dp, with the sheet's 16dp margins; [contentPx] instead gives the row exactly that many px. A window
     * wider than the emulator's screen is centred on it, so positions are taken from the window's own bounds.
     */
    private data class Case(val scale: Float, val width: Float = 0f, val contentPx: Int = 0, val tether: Boolean = false)

    private var case by mutableStateOf<Case?>(null)
    private var bank by mutableStateOf(BankAlertEditorInput(Bank.KB, AlertCondition.ABOVE, "1470.10", RepeatIntervalChange.Once))
    private var tether by mutableStateOf("1499.49")
    private var tetherCondition by mutableStateOf(AlertCondition.ABOVE)

    /** The sample's width as the test measures it, in the field's font at the capped scale. */
    private var samplePx = -1

    private val quotes = mapOf("kb" to 1470.1)
    private val px = 3f

    private fun dp(v: Float) = v * px

    @Composable
    private fun ExactWidth(widthPx: Int, content: @Composable () -> Unit) =
        Layout(content) { measurables, constraints ->
            val placeable = measurables.single().measure(Constraints(widthPx, widthPx, 0, constraints.maxHeight))
            layout(widthPx, placeable.height) { placeable.place(0, 0) }
        }

    @Composable
    private fun Rows(c: Case) {
        if (c.tether) {
            SourceAlertThresholdSection(
                text = tether, textColor = Color.White, textTag = VALUE, enabled = true, range = 750.0..2250.0,
                current = { tether.toDoubleOrNull() ?: 0.0 }, onStep = {}, onText = { tether = it },
                condition = tetherCondition, conditionTag = CONDITION,
                onToggleCondition = { tetherCondition = if (tetherCondition == AlertCondition.ABOVE) AlertCondition.BELOW else AlertCondition.ABOVE },
                helpers = emptyList()
            )
        } else {
            val check = BankAlertEditor.check(BankAlertEditorMode.Add, bank, SupportedCurrency.USD_KRW, quotes, emptyList())
            BankAlertEditorFields(BankAlertEditorMode.Add, SupportedCurrency.USD_KRW, quotes, bank, check,
                enabled = true, remaining = null, onInput = { bank = it })
        }
    }

    private fun show(c: Case) {
        compose.runOnIdle { case = c }
        compose.waitForIdle()
    }

    private fun setUp() {
        compose.setContent {
            val c = case ?: return@setContent
            key(c) {
                CompositionLocalProvider(LocalDensity provides Density(px, c.scale)) {
                    FXiTheme {
                        // Written out here rather than read from the app, so a change to the field's font fails this test.
                        val measurer = rememberTextMeasurer()
                        SideEffect {
                            samplePx = measurer.measure("8888.88", TextStyle(fontSize = 22.sp, fontWeight = FontWeight.SemiBold,
                                fontFamily = FontFamily.Monospace), softWrap = false, maxLines = 1).size.width
                        }
                        if (c.contentPx > 0) ExactWidth(c.contentPx) { Rows(c) }
                        else Column(Modifier.requiredWidth(c.width.dp).testTag(WINDOW).padding(horizontal = 16.dp)) { Rows(c) }
                    }
                }
            }
        }
    }

    private fun box(tag: String): Rect = compose.onNode(hasTestTag(tag)).fetchSemanticsNode().boundsInRoot

    private fun valueTag(c: Case) = if (c.tether) VALUE else AlertAddSheetTags.THRESHOLD
    private fun conditionTag(c: Case) = if (c.tether) CONDITION else AlertAddSheetTags.CONDITION

    private fun near(what: String, actual: Float, expected: Float, tolerance: Float = 0.5f) =
        assertTrue("$what: $actual, expected $expected ± $tolerance", kotlin.math.abs(actual - expected) <= tolerance)

    /** True when the button sits under the box. */
    private fun stacked(c: Case): Boolean = box(conditionTag(c)).top >= box(ThresholdStepTags.BOX).bottom

    /** The value is drawn whole: one line no wider than the field, and the field does not scroll it. */
    private fun assertValueWhole(what: String, c: Case, value: String) {
        val node = compose.onNode(hasTestTag(valueTag(c))).fetchSemanticsNode()
        val results = mutableListOf<TextLayoutResult>()
        node.config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action?.invoke(results)
        val layout = results.firstOrNull() ?: throw AssertionError("$what: no text layout")
        assertEquals("$what: value", value, layout.layoutInput.text.text)
        val field = node.boundsInRoot.width
        assertTrue("$what: text ${layout.getLineRight(0) - layout.getLineLeft(0)} wider than field $field",
            layout.getLineRight(0) - layout.getLineLeft(0) <= field + 0.5f)
        assertTrue("$what: layout ${layout.size.width} scrolls in field $field", layout.size.width <= field + 0.5f)
    }

    /** Side by side: 12dp apart on one top, the button at the row's end. */
    private fun assertSideBySide(what: String, c: Case, left: Float, right: Float) {
        val b = box(ThresholdStepTags.BOX)
        val t = box(conditionTag(c))
        assertTrue("$what: side by side", !stacked(c))
        near("$what box start", b.left, left)
        near("$what button end", t.right, right)
        near("$what gap", t.left - b.right, dp(12f))
        near("$what same top", t.top, b.top)
        near("$what box height", b.height, dp(52f))
    }

    /** Stacked: the box across the row, the button 8dp under it at the start, both 52dp. */
    private fun assertStacked(what: String, c: Case, left: Float, right: Float) {
        val b = box(ThresholdStepTags.BOX)
        val t = box(conditionTag(c))
        assertTrue("$what: stacked", stacked(c))
        near("$what box start", b.left, left)
        near("$what box end", b.right, right)
        near("$what button start", t.left, b.left)
        near("$what gap", t.top - b.bottom, dp(8f))
        near("$what box height", b.height, dp(52f))
        near("$what button height", t.height, dp(52f))
    }

    /** Bank at four windows and both scales: 320 and 340dp stack, 360 and 411dp stay side by side; the value is whole. */
    @Test fun A1_bankRowByWindow() {
        setUp()
        for (width in listOf(320f, 340f, 360f, 411f)) for (scale in listOf(1.0f, 1.1f)) {
            val c = Case(scale, width = width)
            show(c)
            val what = "bank ${width}dp ×$scale"
            val window = box(WINDOW)
            val left = window.left + dp(16f)
            val right = window.right - dp(16f)
            if (width < 350f) assertStacked(what, c, left, right) else assertSideBySide(what, c, left, right)
            assertValueWhole(what, c, "1470.10")
        }
    }

    /** Tether at 320dp ×1.1 with a typed decimal: stacked, and `1499.49` is whole. */
    @Test fun A1_tetherRowNarrow() {
        setUp()
        val c = Case(1.1f, width = 320f, tether = true)
        show(c)
        assertStacked("tether 320dp ×1.1", c, box(WINDOW).left + dp(16f), box(WINDOW).right - dp(16f))
        assertValueWhole("tether 320dp ×1.1", c, "1499.49")
        val wide = Case(1.1f, width = 411f, tether = true)
        show(wide)
        assertSideBySide("tether 411dp ×1.1", wide, box(WINDOW).left + dp(16f), box(WINDOW).right - dp(16f))
        assertValueWhole("tether 411dp ×1.1", wide, "1499.49")
    }

    /**
     * The boundary, worked out here from the parts: the sample, 10dp padding, the 44dp steps and the 8dp gaps on each side,
     * 4dp of cursor room, the 12dp gap and the button. One px less stacks; exactly that stays side by side.
     */
    @Test fun A1_boundaryIsTheSampleAndFourDp() {
        setUp()
        for (scale in listOf(1.0f, 1.1f)) {
            show(Case(scale, width = 411f))
            val button = box(AlertAddSheetTags.CONDITION).width.toInt()
            val r = { v: Float -> Math.round(dp(v)) }
            val need = samplePx + 2 * r(10f) + 2 * r(44f) + 2 * r(8f) + r(4f) + r(12f) + button
            assertTrue("premise: sample measured ($samplePx)", samplePx > 0)
            val under = Case(scale, contentPx = need - 1)
            show(under)
            assertTrue("×$scale ${need - 1}px stacks", stacked(under))
            val at = Case(scale, contentPx = need)
            show(at)
            assertTrue("×$scale ${need}px side by side", !stacked(at))
            assertValueWhole("×$scale ${need}px", at, "1470.10")
        }
    }

    /** Tapping the stacked button still turns 이상 to 이하 and back, and the typed value stays. */
    @Test fun A1_stackedButtonStillToggles() {
        setUp()
        val c = Case(1.1f, width = 320f)
        show(c)
        assertTrue("premise: stacked", stacked(c))
        val button = compose.onNode(hasTestTag(AlertAddSheetTags.CONDITION))
        button.assertTextContains("이상", substring = true)
        button.performClick()
        compose.waitForIdle()
        assertEquals(AlertCondition.BELOW, bank.condition)
        button.assertTextContains("이하", substring = true)
        button.performClick()
        compose.waitForIdle()
        assertEquals(AlertCondition.ABOVE, bank.condition)
        assertEquals("1470.10", bank.thresholdText)
        assertValueWhole("after two taps", c, "1470.10")
    }

    private companion object {
        const val VALUE = "a1-tether-value"
        const val CONDITION = "a1-tether-condition"
        const val WINDOW = "a1-window"
    }
}
