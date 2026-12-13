package com.jay.fxi

import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import androidx.test.platform.app.InstrumentationRegistry
import androidx.compose.ui.unit.dp
import androidx.test.uiautomator.UiDevice
import com.jay.fxi.domain.model.RateRowList
import com.jay.fxi.ui.free.RateRowEditEntry
import com.jay.fxi.ui.free.RateRowEditor
import com.jay.fxi.ui.rates.view.RATE_ROW_SHEET_MORE_TAG
import com.jay.fxi.ui.rates.view.RATE_ROW_SHEET_TAG
import com.jay.fxi.ui.rates.view.RateRowCustomizeSheet
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/**
 * What the sheet hands back, and what it refuses to hand back.
 *
 * Everything happens in a draft, so the interesting assertions are about 완료 and 취소 — the
 * arithmetic behind them is already checked on the JVM, and what a device adds is whether the two
 * buttons really mean write and forget. S10-30 adds iOS's hint row and its ⋮ → 기본값으로 초기화, which also only edits the
 * draft: 완료 after it answers through the reset callback alone, and anything that closes the sheet otherwise writes nothing.
 */
class RateRowCustomizeSheetTest {

    @get:Rule val rule = createComposeRule()

    /** The user's order with hana hidden; the defaults are the arrival order with everything shown. */
    private val editor = RateRowEditor(
        list = RateRowList.FX_BANKS,
        title = "은행 순서 설정",
        entries = listOf(
            RateRowEditEntry("hana", "하나은행", visible = false),
            RateRowEditEntry("investing", "인베스팅", visible = true),
            RateRowEditEntry("kb", "국민은행", visible = true)
        ),
        defaults = listOf(
            RateRowEditEntry("investing", "인베스팅", visible = true),
            RateRowEditEntry("kb", "국민은행", visible = true),
            RateRowEditEntry("hana", "하나은행", visible = true)
        )
    )

    private data class Answer(val seeded: List<String>, val order: List<String>, val hidden: Set<String>)

    private val applied = mutableListOf<Answer>()
    private val resets = mutableListOf<Answer>()
    private var dismissed = 0
    private var opened by mutableStateOf(true)

    private fun show(model: RateRowEditor = editor, withReset: Boolean = true) {
        rule.setContent {
            if (opened) {
                RateRowCustomizeSheet(
                    editor = model,
                    onDismiss = { dismissed++; opened = false },
                    onApply = { seeded, order, hidden ->
                        applied += Answer(seeded, order, hidden)
                        opened = false
                    },
                    onApplyReset = if (!withReset) null else { defaults, order, hidden ->
                        resets += Answer(defaults, order, hidden)
                        opened = false
                    }
                )
            } else {
                Text("닫힘")
            }
        }
    }

    private fun resetFromTheMenu() {
        rule.onNodeWithTag(RATE_ROW_SHEET_MORE_TAG).performClick()
        rule.onNodeWithText("기본값으로 초기화").performClick()
        rule.waitForIdle()
    }

    /**
     * A hidden row is in the sheet, legible, and says which way its switch goes.
     *
     * It is the one row somebody opens this for. Dropping it — or dimming it to half opacity, which
     * the paid sheet does — would make the rows this screen exists for the hardest to find.
     */
    @Test
    fun aHiddenRowIsPresentAndSaysHowToTurnItOn() {
        show()
        rule.onNodeWithText("하나은행").assertIsDisplayed()
        rule.onNodeWithContentDescription("하나은행 표시하기").assertExists()
        rule.onNodeWithContentDescription("국민은행 숨기기").assertExists()
    }

    /** 완료 hands back the seed as well, because "did they reorder" can only be asked against it. */
    @Test
    fun doneHandsBackTheSeedAndTheDraft() {
        show()
        rule.onNodeWithContentDescription("국민은행 숨기기").performClick()
        rule.onNodeWithText("완료").performClick()
        rule.waitForIdle()

        assertEquals(listOf(Answer(listOf("hana", "investing", "kb"), listOf("hana", "investing", "kb"), setOf("hana", "kb"))), applied)
        assertTrue("초기화하지 않았는데 초기화로 답했다", resets.isEmpty())
    }

    /** Turning a hidden row back on takes it out of the answer's hidden set. */
    @Test
    fun turningARowOnRemovesItFromTheHiddenSet() {
        show()
        rule.onNodeWithContentDescription("하나은행 표시하기").performClick()
        rule.onNodeWithText("완료").performClick()
        rule.waitForIdle()
        assertEquals(emptySet<String>(), applied.single().hidden)
    }

    /** 취소 writes nothing, however much was changed first. */
    @Test
    fun cancelWritesNothing() {
        show()
        rule.onNodeWithContentDescription("국민은행 숨기기").performClick()
        rule.onNodeWithContentDescription("하나은행 표시하기").performClick()
        rule.onNodeWithText("취소").performClick()
        rule.waitForIdle()

        assertTrue("취소했는데 기록됐다", applied.isEmpty() && resets.isEmpty())
        assertEquals(1, dismissed)
    }

    /** iOS's hint, per list, with the ⋮ beside it — and no 되돌리기 any more. */
    @Test
    fun theHintNamesTheReferenceRowAsOnIos() {
        show()
        rule.onNodeWithText("가장 위의 은행이 기준 환율이 됩니다").assertIsDisplayed()
        rule.onNodeWithContentDescription("더보기").assertIsDisplayed()
        rule.onNodeWithText("되돌리기").assertDoesNotExist()
        rule.onNodeWithText("맨 위의 소스가 기준이 됩니다.").assertDoesNotExist()
    }

    @Test
    fun theTetherHintSaysSource() {
        show(editor.copy(list = RateRowList.TETHER_EXCHANGES, title = "소스 순서 설정"))
        rule.onNodeWithText("가장 위의 소스가 기준 환율이 됩니다").assertIsDisplayed()
    }

    /** iOS draws the dots at 16pt; the place to press is still Android's 48dp (plan r3 D). */
    @Test
    fun theMoreButtonKeepsA48dpTouchTarget() {
        show()
        val touch = rule.onNodeWithTag(RATE_ROW_SHEET_MORE_TAG).fetchSemanticsNode().touchBoundsInRoot
        val min = with(rule.density) { 48.dp.toPx() } - 1f
        assertTrue("더보기 누를 곳이 48dp보다 작다 $touch", touch.width >= min && touch.height >= min)
    }

    /** A host that cannot store a reset shows no way to ask for one. */
    @Test
    fun withoutAResetCallbackThereIsNoMenu() {
        show(withReset = false)
        rule.onNodeWithText("가장 위의 은행이 기준 환율이 됩니다").assertIsDisplayed()
        rule.onNodeWithTag(RATE_ROW_SHEET_MORE_TAG).assertDoesNotExist()
        rule.onNodeWithContentDescription("더보기").assertDoesNotExist()
    }

    /** The reset only edits the draft: the defaults show at once, nothing is written until 완료, and 완료 answers once, as a reset. */
    @Test
    fun resetThenDoneAnswersOnceThroughTheResetCallback() {
        show()
        resetFromTheMenu()
        rule.onNodeWithContentDescription("하나은행 숨기기").assertExists()
        rule.onNodeWithTag(RATE_ROW_SHEET_TAG).assertExists()
        assertTrue("완료 전에 기록됐다", applied.isEmpty() && resets.isEmpty())

        rule.onNodeWithText("완료").performClick()
        rule.waitForIdle()

        assertEquals(listOf(Answer(listOf("investing", "kb", "hana"), listOf("investing", "kb", "hana"), emptySet())), resets)
        assertTrue("초기화 뒤 일반 저장도 불렸다", applied.isEmpty())
        rule.onNodeWithText("닫힘").assertExists()
    }

    /** Editing after the reset is still a reset: the default order travels back, with the draft as it ended. */
    @Test
    fun editsAfterTheResetStillAnswerAsAReset() {
        show()
        resetFromTheMenu()
        rule.onNodeWithContentDescription("국민은행 숨기기").performClick()
        rule.onNodeWithText("완료").performClick()
        rule.waitForIdle()

        assertEquals(listOf(Answer(listOf("investing", "kb", "hana"), listOf("investing", "kb", "hana"), setOf("kb"))), resets)
        assertTrue(applied.isEmpty())
    }

    /**
     * A reset followed by a real drag and a hide answers once, as a reset, with the draft as it ended.
     *
     * The drag goes through the row's handle the way a finger does: 인베스팅 is pulled down 1.3 rows, past 국민은행's centre and
     * short of 하나은행's, so exactly one swap happens. The pointer is moved in steps on the sheet, which does not move, with
     * the frame let through between them — the list swaps on what it has laid out.
     */
    @Test
    fun aResetThenADragAndAHideAnswersTheFinalDraftOnce() {
        show()
        resetFromTheMenu()
        val sheet = rule.onNodeWithTag(RATE_ROW_SHEET_TAG)
        val origin = sheet.fetchSemanticsNode().boundsInRoot.topLeft
        val handle = rule.onNodeWithContentDescription("인베스팅 순서 바꾸기").fetchSemanticsNode().boundsInRoot.center
        val step = with(rule.density) { 52.dp.toPx() } * 1.3f / 13
        sheet.performTouchInput { down(handle - origin) }
        repeat(13) {
            sheet.performTouchInput { moveBy(Offset(0f, step)) }
            rule.waitForIdle()
        }
        sheet.performTouchInput { up() }
        rule.waitForIdle()
        val order = listOf("인베스팅", "국민은행", "하나은행").sortedBy {
            rule.onNodeWithContentDescription("$it 순서 바꾸기").fetchSemanticsNode().boundsInRoot.top
        }
        assertEquals("premise: 끌기가 한 칸 내려갔다", listOf("국민은행", "인베스팅", "하나은행"), order)
        assertTrue("완료 전에 기록됐다", applied.isEmpty() && resets.isEmpty())

        rule.onNodeWithContentDescription("하나은행 숨기기").performClick()
        rule.onNodeWithText("완료").performClick()
        rule.waitForIdle()

        assertEquals(listOf(Answer(listOf("investing", "kb", "hana"), listOf("kb", "investing", "hana"), setOf("hana"))), resets)
        assertTrue("초기화 뒤 일반 저장도 불렸다", applied.isEmpty())
    }

    /** Pulling the sheet down after a reset is one more way to leave without writing. */
    @Test
    fun swipingTheSheetAwayAfterAResetWritesNothing() {
        show()
        resetFromTheMenu()
        rule.onNodeWithTag(RATE_ROW_SHEET_TAG).performTouchInput { swipeDown(startY = top + 10f, endY = bottom, durationMillis = 200) }
        rule.waitForIdle()

        assertTrue("쓸어 닫은 초기화가 기록됐다", applied.isEmpty() && resets.isEmpty())
        assertEquals(1, dismissed)
        rule.onNodeWithText("닫힘").assertExists()
    }

    /** A reset left by 취소 or by Back writes nothing, and a sheet opened again has forgotten it. */
    @Test
    fun anAbandonedResetWritesNothingAndIsForgotten() {
        show()
        resetFromTheMenu()
        rule.onNodeWithText("취소").performClick()
        rule.waitForIdle()
        assertTrue("취소한 초기화가 기록됐다", applied.isEmpty() && resets.isEmpty())

        rule.runOnIdle { opened = true }
        rule.onNodeWithContentDescription("하나은행 표시하기").assertExists()
        resetFromTheMenu()
        UiDevice.getInstance(InstrumentationRegistry.getInstrumentation()).pressBack()
        rule.waitForIdle()
        assertTrue("뒤로로 닫은 초기화가 기록됐다", applied.isEmpty() && resets.isEmpty())
        assertEquals(2, dismissed)

        rule.runOnIdle { opened = true }
        rule.onNodeWithContentDescription("하나은행 표시하기").assertExists()
        rule.onNodeWithText("완료").performClick()
        rule.waitForIdle()
        assertEquals(listOf("hana", "investing", "kb"), applied.single().seeded)
        assertTrue("다시 연 시트가 초기화를 기억했다", resets.isEmpty())
    }

    /**
     * A row the screen is only borrowing says so.
     *
     * D18 asks that the settings surface show the same effective result as the screen. Without this
     * the sheet would show every row switched off while one of them was plainly on screen, and
     * nothing would explain which.
     */
    @Test
    fun aBorrowedRowIsLabelledInTheSheet() {
        show(
            editor.copy(
                entries = listOf(
                    RateRowEditEntry("investing", "인베스팅", visible = false, projected = true),
                    RateRowEditEntry("kb", "국민은행", visible = false)
                )
            )
        )
        rule.onNodeWithText("임시 표시 중").assertIsDisplayed()
    }
}
