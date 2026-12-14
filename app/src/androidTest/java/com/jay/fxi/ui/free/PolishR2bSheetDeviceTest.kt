package com.jay.fxi.ui.free

import androidx.activity.ComponentActivity
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.jay.fxi.domain.model.AlertCondition
import com.jay.fxi.domain.model.SourceAlertSetting
import com.jay.fxi.ui.alert.SourceAlertDraftRules
import com.jay.fxi.ui.alert.SourceAlertEditor
import com.jay.fxi.ui.alert.SourceAlertEditorMode
import com.jay.fxi.ui.alert.SourceAlertEditorSheet
import com.jay.fxi.ui.alert.SourceAlertEditorSheetTags
import com.jay.fxi.ui.alert.ThresholdStepTags
import com.jay.fxi.ui.theme.FXiTheme
import com.jay.fxi.ui.theme.NegativeColor
import com.jay.fxi.ui.theme.PrimaryText
import com.jay.fxi.ui.theme.SecondaryText
import com.jay.fxi.ui.theme.StatusConnecting
import com.jay.fxi.ui.theme.StatusError
import kotlin.math.abs
import kotlinx.datetime.Instant
import org.junit.Rule
import org.junit.Test

/**
 * S10-26 (UI polish r2b): the tether alert body both sheets draw from `SourceAlertFields`, as iOS `SourceAlertAddSheet` lays it
 * out — what the other sheet tests do not measure. The header, the one-row grid of square cells, the 8/4/24dp spacing read at one
 * scroll position (1px for rounding), the helper colours, the note's remaining-count row, and the premium repeat menu. Each sheet is drawn alone, the
 * premium editor with its holder's input and pick as the holder wires them, the free preview over frozen quotes.
 */
@OptIn(ExperimentalMaterial3Api::class)
class PolishR2bSheetDeviceTest {

    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private val sources = listOf("upbit", "bithumb", "coinone", "korbit", "gopax")
    private val names = listOf("업비트", "빗썸", "코인원", "디지털엑스", "고팍스")
    private val quotes = mapOf("upbit" to 1432.5, "bithumb" to 1431.0, "korbit" to 1433.4)

    private sealed interface Scene {
        data class Premium(val mode: SourceAlertEditorMode, val remaining: Int?) : Scene
        data object Free : Scene
    }

    /** One sheet's tags for the same roles. */
    private class Tags(
        val sheet: String, val header: String, val source: (String) -> String, val threshold: String, val condition: String,
        val quote: String, val range: String, val button: String, val banner: String
    )

    private val premiumTags = Tags(SourceAlertEditorSheetTags.SHEET, SourceAlertEditorSheetTags.HEADER, SourceAlertEditorSheetTags::source,
        SourceAlertEditorSheetTags.THRESHOLD, SourceAlertEditorSheetTags.CONDITION, SourceAlertEditorSheetTags.CURRENT_RATE,
        SourceAlertEditorSheetTags.RANGE, SourceAlertEditorSheetTags.REPEAT_BUTTON, SourceAlertEditorSheetTags.BANNER_REPEAT)
    private val freeTags = Tags(FreeSourcePreviewTags.SHEET, FreeSourcePreviewTags.HEADER, FreeSourcePreviewTags::source,
        FreeSourcePreviewTags.THRESHOLD, FreeSourcePreviewTags.CONDITION, FreeSourcePreviewTags.QUOTE, FreeSourcePreviewTags.RANGE,
        FreeSourcePreviewTags.REPEAT_BUTTON, FreeSourcePreviewTags.BANNER_REPEAT)

    private fun tagsOf(scene: Scene) = if (scene is Scene.Free) freeTags else premiumTags

    private val scene = mutableStateOf<Scene?>(null)

    private fun setting(source: String, threshold: Double) = SourceAlertSetting(
        id = 7, userId = "u1", source = source, asset = "usdt-krw", condition = AlertCondition.BELOW, threshold = threshold,
        isEnabled = true, triggered = false, repeatIntervalSec = null, createdAt = Instant.parse("2026-12-01T00:00:00Z"),
        updatedAt = null, triggeredAt = null
    )

    @Composable
    private fun Host() {
        FXiTheme {
            when (val s = scene.value) {
                is Scene.Premium -> key(s) {
                    var input by remember { mutableStateOf(SourceAlertEditor.initial(s.mode, sources, quotes)) }
                    SourceAlertEditorSheet(
                        mode = s.mode, sources = sources, asset = "usdt-krw", quotes = quotes, existing = emptyList(), saving = false,
                        errorMessage = null, remaining = s.remaining, addEnabled = true, input = input, onInput = { input = it },
                        onPick = { input = SourceAlertEditor.onSourcePicked(input, it, s.mode, quotes) },
                        onSubmit = {}, onErrorDismiss = {}, onDismiss = {}
                    )
                }
                Scene.Free -> key(s) {
                    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
                    var input by remember { mutableStateOf(SourceAlertDraftRules.seed(sources, quotes, null)) }
                    FreeSourceAlertPreviewSheet(sheetState, quotes, input, enabled = true, onInput = { input = it }, onClose = {}, onSubscribe = {})
                }
                null -> Unit
            }
        }
    }

    private fun start(first: Scene) {
        scene.value = first
        compose.setContent { Host() }
        settle(first)
    }

    private fun show(next: Scene) {
        compose.runOnIdle { scene.value = next }
        settle(next)
    }

    private fun settle(s: Scene) {
        compose.waitForIdle()
        compose.waitUntil(5_000) { count(tagsOf(s).header) == 1 }
        compose.waitForIdle()
    }

    private fun count(tag: String) = compose.onAllNodes(hasTestTag(tag), useUnmergedTree = true).fetchSemanticsNodes().size
    private fun node(tag: String): SemanticsNode = compose.onNodeWithTag(tag, useUnmergedTree = true).fetchSemanticsNode()
    private fun SemanticsNode.own() = (config.getOrNull(SemanticsProperties.EditableText)?.text
        ?: config.getOrNull(SemanticsProperties.Text)?.joinToString("") { it.text }).orEmpty()

    /** The one unmerged node in the open sheet whose own words are [text]. */
    private fun textNode(sheet: String, text: String): SemanticsNode =
        compose.onAllNodes(SemanticsMatcher("own text $text") { it.own() == text } and hasAnyAncestor(hasTestTag(sheet)),
            useUnmergedTree = true).fetchSemanticsNodes().singleOrNull() ?: throw AssertionError("premise: '$text' 하나")

    /** Every own word under the open [sheet]. */
    private fun sheetWords(sheet: String): List<String> =
        compose.onAllNodes(SemanticsMatcher("any") { true } and hasAnyAncestor(hasTestTag(sheet)), useUnmergedTree = true)
            .fetchSemanticsNodes().map { it.own() }.filter { it.isNotEmpty() }

    private fun colorOf(node: SemanticsNode): Color {
        val results = mutableListOf<TextLayoutResult>()
        node.config[SemanticsActions.GetTextLayoutResult].action!!(results)
        return results.single().layoutInput.style.color
    }

    private fun px(dp: Dp) = with(compose.density) { dp.toPx() }
    private fun near(actual: Float, expected: Float, slack: Float = 1f) = abs(actual - expected) <= slack
    private fun check(message: String, ok: Boolean) {
        if (!ok) throw AssertionError(message)
    }

    private val SemanticsNode.top get() = positionInRoot.y
    private val SemanticsNode.bottom get() = positionInRoot.y + size.height
    private val SemanticsNode.left get() = positionInRoot.x
    private val SemanticsNode.right get() = positionInRoot.x + size.width

    private val premiumAdd = Scene.Premium(SourceAlertEditorMode.Add, remaining = 4)

    @Test fun P01_headerAndOneRowOfSquareCells() {
        start(premiumAdd)
        for (s in listOf(premiumAdd, Scene.Free)) {
            show(s)
            val t = tagsOf(s)
            val message = "머리와 한 줄 정사각 격자 $s"
            val name = node(t.header)
            val tether = textNode(t.sheet, "테더")
            val pair = textNode(t.sheet, "(USDT/KRW)")
            check("$message 머리 name=${name.own()} name=${name.boundsInRoot} tether=${tether.boundsInRoot} pair=${pair.boundsInRoot} 4dp=${px(4.dp)}",
                name.own() == "업비트" && near(tether.top, name.top) && near(pair.left - tether.right, px(4.dp)) && pair.left > name.right)
            val cells = sources.map { node(t.source(it)) }
            val widths = cells.map { it.size.width }
            check("$message 칸별 폭(px)=$widths", widths.max() - widths.min() <= 1)
            check("$message 격자 ${cells.map { it.boundsInRoot }} 1dp=${px(1.dp)}",
                cells.all { near(it.size.width.toFloat(), it.size.height.toFloat()) && near(it.top, cells.first().top) } &&
                cells.zipWithNext().all { (a, b) -> near(b.left - a.right, px(1.dp)) })
            // The pair ends at the grid's right edge: both span the sheet's content width.
            check("$message 가장자리 pair=${pair.boundsInRoot} name=${name.boundsInRoot} cells=${cells.first().boundsInRoot}..${cells.last().boundsInRoot}",
                near(pair.right, cells.last().right, 3f) && near(name.left, cells.first().left, 3f))
            // Each logo is 0.68 of its cell (1.05 of that while chosen), centred, and read by the exchange's name. The drawn
            // bounds carry the chosen logo's scale; its layout size does not.
            val logos = cells.zip(names).map { (cell, label) ->
                cell.children.singleOrNull { it.config.getOrNull(SemanticsProperties.ContentDescription) == listOf(label) }
                    ?: throw AssertionError("$message: $label 로고")
            }
            check("$message 로고 ${logos.map { it.boundsInRoot }} cells=${cells.map { it.boundsInRoot }}", logos.zip(cells).all { (logo, cell) ->
                val side = cell.size.width.toFloat()
                val drawn = logo.boundsInRoot
                val scale = if (cell.config.getOrNull(SemanticsProperties.Selected) == true) 1.05f else 1f
                near(logo.size.width.toFloat(), side * 0.68f) && near(drawn.width, side * 0.68f * scale, 2f) &&
                    near(drawn.center.x, (cell.left + cell.right) / 2) && near(drawn.center.y, (cell.top + cell.bottom) / 2) })
            check("$message 머리-격자 ${cells.first().top - name.bottom} 12dp=${px(12.dp)}", near(cells.first().top - name.bottom, px(12.dp)))
        }
    }

    /**
     * The input row is the stepper box (from S10-31 a fixed `ALERT_THRESHOLD_ROW_HEIGHT` with horizontal padding only, its step
     * buttons and field centred in it) and the condition button, centred on one line; the repeat card is its 16dp padding around the taller of its title column and its pill; the note
     * starts 14dp above its first row, whose line sits centred against a 24dp mark box.
     */
    @Test fun P02_spacingAtOneScrollPosition() {
        start(premiumAdd)
        for (s in listOf(premiumAdd, Scene.Free)) {
            show(s)
            val t = tagsOf(s)
            val message = "간격 8·4·24dp $s"
            val cells = node(t.source("upbit"))
            val label = textNode(t.sheet, "알림 받을 시세")
            val condition = node(t.condition)
            // S10-31: the stepper is a box of its own fixed height (ALERT_THRESHOLD_ROW_HEIGHT), measured as drawn.
            val stepper = node(ThresholdStepTags.BOX).size.height.toFloat()
            val rowHeight = maxOf(condition.size.height.toFloat(), stepper)
            val rowCentre = (condition.top + condition.bottom) / 2
            val quote = node(t.quote)
            val range = node(t.range)
            val title = textNode(t.sheet, "반복 발송")
            val button = node(t.button)
            val cardTop = minOf(title.top, button.top) - px(16.dp)
            val description = textNode(t.sheet, "조건 충족 시 1회만 발송")
            val cardBottom = maxOf(description.bottom, button.bottom) + px(16.dp)
            // The first row centres its line in the taller of the 24dp mark box and the line itself (the font scale can make the
            // line the taller one).
            val bannerLine = node(t.banner)
            val bannerTop = bannerLine.top - (maxOf(px(24.dp), bannerLine.size.height.toFloat()) - bannerLine.size.height) / 2 - px(14.dp)
            val measured = "dp=${px(1.dp)} cells=${cells.boundsInRoot} label=${label.boundsInRoot} cond=${condition.boundsInRoot} " +
                "minus=${node(ThresholdStepTags.MINUS).boundsInRoot} field=${node(t.threshold).boundsInRoot} quote=${quote.boundsInRoot} " +
                "range=${range.boundsInRoot} title=${title.boundsInRoot} button=${button.boundsInRoot} desc=${description.boundsInRoot} " +
                "banner=${node(t.banner).boundsInRoot}"
            check("$message 격자-제목 $measured", near(label.top - cells.bottom, px(24.dp)))
            check("$message 제목-입력 $measured", near(rowCentre - rowHeight / 2 - label.bottom, px(8.dp)))
            check("$message 입력-현재가 $measured", near(quote.top - (rowCentre + rowHeight / 2), px(8.dp)))
            check("$message 현재가-범위 $measured", near(range.top - quote.bottom, px(4.dp)))
            check("$message 범위-카드 $measured", near(cardTop - range.bottom, px(24.dp)))
            check("$message 카드-배너 $measured", near(bannerTop - cardBottom, px(24.dp)))
        }
    }

    @Test fun P03_helperColours() {
        val message = "안내 줄 색"
        val hints = with(SourceAlertEditor.Copy) { setOf(DUPLICATE, OUT_OF_RANGE, NO_QUOTE, PRICE_KEPT) }
        start(premiumAdd)
        // Premium, in range: neutral range, no hint.
        check(message, colorOf(node(SourceAlertEditorSheetTags.CURRENT_RATE)) == SecondaryText &&
            colorOf(node(SourceAlertEditorSheetTags.RANGE)) == SecondaryText && count(SourceAlertEditorSheetTags.HINT) == 0 &&
            colorOf(node(SourceAlertEditorSheetTags.THRESHOLD)) == PrimaryText)
        // Premium, out of range: the range turns the bank sheet's orange, the hint red, the price the warning colour.
        compose.onNodeWithTag(SourceAlertEditorSheetTags.THRESHOLD, useUnmergedTree = true).performTextReplacement("5000")
        compose.waitForIdle()
        check(message, colorOf(node(SourceAlertEditorSheetTags.RANGE)) == StatusConnecting &&
            node(SourceAlertEditorSheetTags.HINT).own() == SourceAlertEditor.Copy.OUT_OF_RANGE &&
            colorOf(node(SourceAlertEditorSheetTags.HINT)) == StatusError &&
            colorOf(node(SourceAlertEditorSheetTags.THRESHOLD)) == NegativeColor)
        // Premium edit of a price kept on an exchange with no quote: the kept-price note is neutral, and there is no range.
        show(Scene.Premium(SourceAlertEditorMode.Edit(setting("coinone", 1400.0)), remaining = null))
        check(message, node(SourceAlertEditorSheetTags.CURRENT_RATE).own() == "현재 시세를 확인할 수 없습니다" &&
            count(SourceAlertEditorSheetTags.RANGE) == 0 && node(SourceAlertEditorSheetTags.HINT).own() == SourceAlertEditor.Copy.PRICE_KEPT &&
            colorOf(node(SourceAlertEditorSheetTags.HINT)) == SecondaryText)
        // Free, out of range: still neutral everywhere, and no hint line.
        show(Scene.Free)
        compose.onNodeWithTag(FreeSourcePreviewTags.THRESHOLD, useUnmergedTree = true).performTextReplacement("99999999")
        compose.waitForIdle()
        check(message, colorOf(node(FreeSourcePreviewTags.QUOTE)) == SecondaryText && colorOf(node(FreeSourcePreviewTags.RANGE)) == SecondaryText &&
            colorOf(node(FreeSourcePreviewTags.THRESHOLD)) == PrimaryText &&
            sheetWords(FreeSourcePreviewTags.SHEET).none { it in hints })
    }

    @Test fun P04_remainingRowOnlyForAnAddWithThreeOrFewer() {
        val message = "남은 수 셋째 줄"
        val scope = "거래소 테더(USDT/KRW) 시세 알림입니다"
        start(premiumAdd)
        check(message, count(SourceAlertEditorSheetTags.REMAINING) == 0 && textNode(SourceAlertEditorSheetTags.SHEET, scope).top >
            node(SourceAlertEditorSheetTags.BANNER_REPEAT).top)
        for ((left, line) in listOf(3 to "알림 3개 더 추가 가능", 1 to "알림 1개 더 추가 가능", 0 to "알림을 더 추가할 수 없습니다")) {
            show(Scene.Premium(SourceAlertEditorMode.Add, remaining = left))
            val row = node(SourceAlertEditorSheetTags.REMAINING)
            check("$message $left", row.own() == line && row.top > textNode(SourceAlertEditorSheetTags.SHEET, scope).top)
        }
        show(Scene.Premium(SourceAlertEditorMode.Edit(setting("upbit", 1400.0)), remaining = 3))
        check("$message edit", count(SourceAlertEditorSheetTags.REMAINING) == 0)
        show(Scene.Free)
        val remainingWords = Regex("""알림 \d+개 더 추가 가능|알림을 더 추가할 수 없습니다""")
        check("$message free", sheetWords(FreeSourcePreviewTags.SHEET).none { remainingWords.matches(it) } &&
            textNode(FreeSourcePreviewTags.SHEET, scope).top > node(FreeSourcePreviewTags.BANNER_REPEAT).top)
    }

    private val menuLabels = listOf("한번만", "1분", "5분", "10분", "30분", "1시간", "2시간", "4시간", "6시간", "12시간", "1일")
    private val optionTags = menuLabels.indices.map { SourceAlertEditorSheetTags.repeatOption(it) }
    private val allMenuTags = optionTags + SourceAlertEditorSheetTags.REPEAT_KEEP

    /** The premium menu's items in drawing order, each read as its merged words with its selected mark; across every root. */
    private fun premiumMenu(): List<Pair<String, Boolean>> = allMenuTags.mapNotNull { tag ->
        compose.onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().singleOrNull()
    }.sortedBy { it.positionInRoot.y }.map { it.own() to (it.config.getOrNull(SemanticsProperties.Selected) == true) }

    private fun merged(tag: String) = compose.onNodeWithTag(tag).fetchSemanticsNode().own()

    private fun openPremiumMenu() {
        compose.onNodeWithTag(SourceAlertEditorSheetTags.REPEAT_BUTTON, useUnmergedTree = true).performScrollTo().performClick()
        compose.waitUntil(5_000) { optionTags.all { count(it) == 1 } }
        compose.waitForIdle()
    }

    private fun choosePremium(tag: String) {
        compose.onNodeWithTag(tag, useUnmergedTree = true).performClick()
        compose.waitUntil(5_000) { allMenuTags.all { count(it) == 0 } }
        compose.waitForIdle()
    }

    /** The pill's words, the card's line and the note's first line, as the sheet shows them. */
    private fun repeatShown() = Triple(merged(SourceAlertEditorSheetTags.REPEAT_BUTTON),
        sheetWords(SourceAlertEditorSheetTags.SHEET).filter { it.startsWith("조건 충족") }, node(SourceAlertEditorSheetTags.BANNER_REPEAT).own())

    /**
     * The premium sheet's repeat card: closed, no item is composed; open, the menu lists its choices in order with the current one
     * alone selected; a choice closes it and the pill, the card's line and the note follow. An edit of an interval the list does
     * not hold keeps it as a first item, so another choice can be undone (S85B d1d's screen half, which that journey cannot reach
     * on this emulator: its start never sees the first GET).
     */
    @Test fun P05_premiumRepeatMenu() {
        val message = "유료 반복 메뉴"
        start(premiumAdd)
        check("$message 닫힘 ${repeatShown()}", allMenuTags.all { count(it) == 0 } &&
            repeatShown() == Triple("한번만", listOf("조건 충족 시 1회만 발송"), "알림은 1회 발송 후 자동으로 꺼집니다"))
        openPremiumMenu()
        check("$message 추가 ${premiumMenu()}", premiumMenu() == menuLabels.mapIndexed { i, label -> label to (i == 0) })
        choosePremium(optionTags[2])
        check("$message 5분 ${repeatShown()}",
            repeatShown() == Triple("5분", listOf("조건 충족 동안 5분마다 발송"), "조건이 충족되는 동안 5분마다 반복 발송됩니다"))
        openPremiumMenu()
        check("$message 5분 다시 ${premiumMenu()}", premiumMenu() == menuLabels.mapIndexed { i, label -> label to (i == 2) })
        choosePremium(optionTags[0])
        check("$message 한번만 ${repeatShown()}",
            repeatShown() == Triple("한번만", listOf("조건 충족 시 1회만 발송"), "알림은 1회 발송 후 자동으로 꺼집니다"))

        show(Scene.Premium(SourceAlertEditorMode.Edit(setting("upbit", 1400.0).copy(repeatIntervalSec = 120)), remaining = null))
        val kept = Triple("기존 반복 간격 유지", listOf("조건 충족 동안 반복 발송"), "조건이 충족되는 동안 반복 발송됩니다")
        check("$message 미등록 ${repeatShown()}", repeatShown() == kept)
        openPremiumMenu()
        check("$message 미등록 메뉴 ${premiumMenu()}",
            premiumMenu() == listOf("기존 반복 간격 유지" to true) + menuLabels.map { it to false })
        choosePremium(optionTags[2])
        check("$message 미등록→5분 ${repeatShown()}",
            repeatShown() == Triple("5분", listOf("조건 충족 동안 5분마다 발송"), "조건이 충족되는 동안 5분마다 반복 발송됩니다"))
        openPremiumMenu()
        check("$message 미등록 다시 ${premiumMenu()}",
            premiumMenu() == listOf("기존 반복 간격 유지" to false) + menuLabels.mapIndexed { i, label -> label to (i == 2) })
        choosePremium(SourceAlertEditorSheetTags.REPEAT_KEEP)
        check("$message 되돌림 ${repeatShown()}", repeatShown() == kept)
    }
}
