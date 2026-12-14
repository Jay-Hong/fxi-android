package com.jay.fxi.ui.free

import android.graphics.Bitmap
import android.util.Log
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Numbers
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.jay.fxi.data.alerts.SourceAlertRowPolicy
import com.jay.fxi.data.remote.dto.RepeatIntervalChange
import com.jay.fxi.domain.model.AlertCondition
import com.jay.fxi.domain.model.AlertSetting
import com.jay.fxi.domain.model.Bank
import com.jay.fxi.domain.model.RepeatInterval
import com.jay.fxi.domain.model.SupportedCurrency
import com.jay.fxi.ui.alert.AlertAddSheet
import com.jay.fxi.ui.alert.AlertAddSheetTags
import com.jay.fxi.ui.alert.BankAlertEditor
import com.jay.fxi.ui.alert.BankAlertEditorFields
import com.jay.fxi.ui.alert.BankAlertEditorInput
import com.jay.fxi.ui.alert.BankAlertEditorMode
import com.jay.fxi.ui.alert.SourceAlertDraftRules
import com.jay.fxi.ui.theme.Background
import com.jay.fxi.ui.theme.CardBackground
import com.jay.fxi.ui.theme.FXiTheme
import com.jay.fxi.ui.theme.StatusError
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.datetime.Instant
import org.junit.Rule
import org.junit.Test

/**
 * S10-32 (polish r7, plan `R4c/polish_r7/plan_s1032.r5.md` §4): the bank sheet's repeat card and note rows drawn with the
 * parts the tether, comparison and kimchi sheets share (`AlertSheetSharedParts.kt`), on the Pixel 3a API 32 emulator.
 * G — the free bank and tether previews, `한번만` and `1분`: card height, pill height, the description's width and the note's
 *     first line start each within 1px of each other;
 * ① — only the pill opens the menu, a tap on the description does not;
 * ② — the current item is selected and SemiBold, the rest neither; a kept interval off the catalogue selects none;
 * ③ — in a two-line note row the mark sits on the text's vertical middle;
 * ④ — the remaining-count mark is a 24dp box with an 18dp ring and an 11dp glyph, at both colours under the r5 pixel comparison rule in R4_remainingMarkMatchesReference.
 * Every node is looked up in the unmerged tree; a capture and node positions are put in one frame by subtracting the
 * captured node's position from the others' in the same root.
 */
class PolishR7BankRepeatDeviceTest {
    @get:Rule val compose = createComposeRule()

    private sealed interface Scene
    private data class BankSheet(val repeat: RepeatIntervalChange) : Scene
    private data class SourceSheet(val repeat: RepeatIntervalChange) : Scene
    private data class Premium(val mode: BankAlertEditorMode, val remaining: Int?) : Scene
    private object Fields : Scene { override fun toString() = "Fields" }
    private data class Reference(val color: Color) : Scene

    private var shown by mutableStateOf<Scene?>(null)
    private var bankInput by mutableStateOf(bankSeed(RepeatIntervalChange.Once))
    private var started = false

    private val quotes = mapOf("kb" to 1480.0)
    private val sources = SourceAlertRowPolicy.EXCHANGES.sources(SourceAlertRowPolicy.SETTINGS_ASSET)
    private val sourceQuotes = mapOf("upbit" to 1432.0, "bithumb" to 1431.0, "korbit" to 1433.0)
    private val oneMinute = RepeatIntervalChange.Every(RepeatInterval.ONE_MINUTE)

    private fun bankSeed(repeat: RepeatIntervalChange) = BankAlertEditorInput(Bank.KB, AlertCondition.ABOVE, "1500.00", repeat)

    private fun row(repeat: Int?) = AlertSetting(
        id = 7, userId = "u", bank = "kb", currency = "usd-krw", condition = AlertCondition.BELOW, threshold = 1400.0,
        isEnabled = true, triggered = false, createdAt = Instant.fromEpochSeconds(0), updatedAt = Instant.fromEpochSeconds(0),
        triggeredAt = null, repeatIntervalSec = repeat
    )

    @OptIn(ExperimentalMaterial3Api::class)
    @Composable
    private fun Host() {
        val s = shown ?: return
        key(s) {
            when (s) {
                is BankSheet -> FXiTheme {
                    val state = rememberModalBottomSheetState(skipPartiallyExpanded = true)
                    FreeBankAlertPreviewSheet(state, SupportedCurrency.USD_KRW, quotes, bankInput, enabled = true,
                        onInput = { bankInput = it }, onClose = {}, onSubscribe = {})
                }
                is SourceSheet -> FXiTheme {
                    val state = rememberModalBottomSheetState(skipPartiallyExpanded = true)
                    FreeSourceAlertPreviewSheet(state, sourceQuotes,
                        SourceAlertDraftRules.seed(sources, sourceQuotes, null).copy(repeat = s.repeat),
                        enabled = true, onInput = {}, onClose = {}, onSubscribe = {})
                }
                is Premium -> FXiTheme {
                    AlertAddSheet(s.mode, SupportedCurrency.USD_KRW, quotes, emptyList(), saving = false, errorMessage = null,
                        remaining = s.remaining, onSubmit = {}, onErrorDismiss = {}, onDismiss = {})
                }
                Fields -> CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 1f)) {
                    FXiTheme {
                        val input = bankSeed(RepeatIntervalChange.Once)
                        val check = BankAlertEditor.check(BankAlertEditorMode.Add, input, SupportedCurrency.USD_KRW, quotes, emptyList())
                        Box(Modifier.requiredWidth(256.dp).fillMaxHeight().background(Background).testTag(HOST)) {
                            BankAlertEditorFields(BankAlertEditorMode.Add, SupportedCurrency.USD_KRW, quotes, input, check,
                                enabled = true, remaining = null, onInput = {}, modifier = Modifier.fillMaxWidth())
                        }
                    }
                }
                is Reference -> Box(Modifier.padding(24.dp).size(24.dp).background(CardBackground).testTag(REFERENCE),
                    contentAlignment = Alignment.Center) {
                    Box(Modifier.size(18.dp).border(1.5.dp, s.color, CircleShape), contentAlignment = Alignment.Center) {
                        Icon(Icons.Default.Numbers, null, Modifier.size(11.dp), tint = s.color)
                    }
                }
            }
        }
    }

    private fun sheetTag(scene: Scene): String? = when (scene) {
        is BankSheet -> FreeAlertPreviewTags.SHEET
        is SourceSheet -> FreeSourcePreviewTags.SHEET
        is Premium -> AlertAddSheetTags.SHEET
        else -> null
    }

    private fun show(value: Scene) {
        if (!started) {
            started = true
            if (value is BankSheet) bankInput = bankSeed(value.repeat)
            shown = value
            compose.setContent { Host() }
        } else {
            compose.runOnIdle {
                if (value is BankSheet) bankInput = bankSeed(value.repeat)
                shown = value
            }
        }
        compose.waitForIdle()
        sheetTag(value)?.let { tag ->
            compose.waitUntil(5_000) { nodes(hasTestTag(tag)).size == 1 }
            compose.waitForIdle()
        }
    }

    private fun check(message: String, ok: Boolean) {
        if (!ok) throw AssertionError("$message — $shown")
    }

    private fun record(message: String) = Log.i(LOG, "$shown: $message")

    private val density get() = compose.density.density

    private fun nodes(matcher: SemanticsMatcher) = compose.onAllNodes(matcher, useUnmergedTree = true).fetchSemanticsNodes()

    private fun node(matcher: SemanticsMatcher, what: String): SemanticsNode {
        val found = nodes(matcher)
        check("premise: $what 하나 (${found.size})", found.size == 1)
        return found.single()
    }

    private fun tag(tag: String) = node(hasTestTag(tag), tag)

    private fun SemanticsNode.box() = Rect(positionInRoot.x, positionInRoot.y, positionInRoot.x + size.width, positionInRoot.y + size.height)

    /** Whole: not cut by a scroll, the sheet or the window. */
    private fun whole(what: String, node: SemanticsNode) {
        val shown = node.boundsInWindow
        check("premise: $what 전체 표시 ${shown.width}×${shown.height} vs ${node.size}",
            abs(shown.width - node.size.width) <= 0.5f && abs(shown.height - node.size.height) <= 0.5f)
    }

    private fun layout(node: SemanticsNode): TextLayoutResult {
        val results = mutableListOf<TextLayoutResult>()
        check("premise: 글자 배치 결과", node.config[SemanticsActions.GetTextLayoutResult].action?.invoke(results) == true)
        return results.single()
    }

    private fun text(node: SemanticsNode) = node.config.getOrNull(SemanticsProperties.Text)?.joinToString("") { it.text }

    private fun capture(tag: String): Bitmap =
        compose.onNode(hasTestTag(tag), useUnmergedTree = true).captureToImage().asAndroidBitmap()

    private fun scrollTo(tag: String) {
        compose.onNode(hasTestTag(tag), useUnmergedTree = true).performScrollTo()
        compose.waitForIdle()
    }

    private fun options() = (0 until BankAlertEditor.REPEAT_CHOICES.size).sumOf { nodes(hasTestTag(AlertAddSheetTags.repeatOption(it))).size }

    private fun tap(tag: String) {
        compose.onNode(hasTestTag(tag), useUnmergedTree = true).performTouchInput { click(center) }
        compose.waitForIdle()
    }

    // ── G: the bank and tether previews alike ─────────────────────────────────────────────────────────────────────────────

    private data class Geometry(val sheetWidth: Int, val card: Int, val pill: Int, val description: Float, val bannerStart: Float)

    private fun measure(sheet: String, pill: String, label: String, description: SemanticsMatcher, descriptionText: String,
        banner: String): Geometry {
        scrollTo(banner)
        val sheetNode = tag(sheet)
        val image = capture(sheet)
        check("premise: 시트 캡처 ${image.width}×${image.height} = 노드 ${sheetNode.size}",
            image.width == sheetNode.size.width && image.height == sheetNode.size.height)
        val origin = sheetNode.positionInRoot
        fun at(node: SemanticsNode): Rect = node.box().translate(-origin)
        fun px(x: Int, y: Int) = image.getPixel(x, y)
        val card = CardBackground.toArgb()

        // Card height: from `반복 발송`'s middle, left to the card's edge, then a line 14dp inside it, read up and down.
        val title = at(node(hasText("반복 발송") and hasAnyAncestor(hasTestTag(sheet)), "반복 발송"))
        val y0 = title.center.y.toInt()
        val sheetColor = px(1, y0)
        check("premise: 시트 배경이 카드색과 다름", sheetColor != card)
        var x = title.left.toInt() - 1
        while (x >= 0 && px(x, y0) == card) x--
        check("premise: 카드 왼쪽 경계 (x=$x)", x >= 0 && px(x, y0) == sheetColor)
        val line = x + 1 + (14 * density).roundToInt()
        check("premise: 세로선이 제목 왼쪽 ($line < ${title.left})", line < title.left)
        var up = y0
        while (up >= 0 && px(line, up) == card) up--
        var down = y0
        while (down < image.height && px(line, down) == card) down++
        check("premise: 카드 위아래에 시트 배경 ($up, $down)",
            up >= 0 && down < image.height && px(line, up) == sheetColor && px(line, down) == sheetColor)
        val cardHeight = down - up - 1

        // Pill: an enabled clickable node holding the expected label.
        val pillNode = tag(pill)
        check("premise: 알약 클릭 가능", pillNode.config.contains(SemanticsActions.OnClick))
        check("premise: 알약 활성", !pillNode.config.contains(SemanticsProperties.Disabled))
        node(hasText(label) and hasAnyAncestor(hasTestTag(pill)), "알약 '$label'")

        // Description: one line of the expected text.
        val descriptionNode = node(description, "설명")
        val descriptionLayout = layout(descriptionNode)
        check("premise: 설명 '${descriptionLayout.layoutInput.text}'", descriptionLayout.layoutInput.text.text == descriptionText)
        check("premise: 설명 한 줄", descriptionLayout.lineCount == 1)
        val descriptionWidth = descriptionLayout.getLineRight(0) - descriptionLayout.getLineLeft(0)

        // Note: the banner's left outer edge at the first line's middle, from the sheet's left.
        val bannerNode = tag(banner)
        val bannerText = at(bannerNode)
        check("premise: 안내 첫 줄이 캡처 안", bannerText.top >= 0 && bannerText.bottom <= image.height)
        val yb = bannerText.center.y.toInt()
        var edge = 0
        while (edge < bannerText.left && px(edge, yb) == sheetColor) edge++
        check("premise: 안내 왼쪽 외곽 (x=$edge, 글자 ${bannerText.left})", edge in 1 until bannerText.left.toInt())

        return Geometry(image.width, cardHeight, pillNode.size.height, descriptionWidth, bannerText.left - edge)
    }

    @Test fun G01_bankAndTetherCardsAlike() {
        val failures = mutableListOf<String>()
        for ((name, repeat) in listOf("한번만" to RepeatIntervalChange.Once, "1분" to oneMinute)) {
            val description = if (repeat == RepeatIntervalChange.Once) "조건 충족 시 1회만 발송" else "조건 충족 동안 1분마다 발송"
            show(BankSheet(repeat))
            check("premise: 은행 알약 라벨", text(tag(AlertAddSheetTags.REPEAT_LABEL)) == name)
            val bank = measure(FreeAlertPreviewTags.SHEET, AlertAddSheetTags.REPEAT, name,
                hasTestTag(AlertAddSheetTags.REPEAT_DESCRIPTION), description, AlertAddSheetTags.BANNER_REPEAT)
            show(SourceSheet(repeat))
            val source = measure(FreeSourcePreviewTags.SHEET, FreeSourcePreviewTags.REPEAT_BUTTON, name,
                hasText(description) and hasAnyAncestor(hasTestTag(FreeSourcePreviewTags.SHEET)), description,
                FreeSourcePreviewTags.BANNER_REPEAT)
            record("G01 $name 은행 $bank / 테더 $source")
            check("premise: $name 두 시트 폭 (${bank.sheetWidth}, ${source.sheetWidth})", bank.sheetWidth == source.sheetWidth)
            fun compare(what: String, a: Float, b: Float) {
                if (abs(a - b) > 1f) failures += "$name $what: 은행 $a vs 테더 $b"
            }
            compare("카드 높이", bank.card.toFloat(), source.card.toFloat())
            compare("알약 높이", bank.pill.toFloat(), source.pill.toFloat())
            compare("설명 폭", bank.description, source.description)
            compare("안내 첫 줄 시작", bank.bannerStart, source.bannerStart)
        }
        check("은행·테더 차이 1px 이하: $failures", failures.isEmpty())
    }

    // ── ①, ②: the pill alone opens the menu, and the menu marks the current item ────────────────────────────────────────

    @Test fun R1_onlyThePillOpensTheMenu() {
        show(BankSheet(RepeatIntervalChange.Once))
        scrollTo(AlertAddSheetTags.REPEAT)
        val description = tag(AlertAddSheetTags.REPEAT_DESCRIPTION)
        val pill = tag(AlertAddSheetTags.REPEAT)
        whole("설명", description)
        whole("알약", pill)
        check("premise: 설명 중앙이 알약 밖", !pill.box().contains(description.box().center))
        check("premise: 처음 옵션 0개 (${options()})", options() == 0)
        tap(AlertAddSheetTags.REPEAT_DESCRIPTION)
        val afterDescription = options()
        record("R1 설명 터치 뒤 옵션 $afterDescription")
        check("① 설명 중앙 터치 뒤 옵션 0개 ($afterDescription)", afterDescription == 0)
        tap(AlertAddSheetTags.REPEAT)
        compose.waitUntil(5_000) { nodes(hasTestTag(AlertAddSheetTags.repeatOption(0))).size == 1 }
        compose.waitForIdle()
        node(hasText("한번만") and hasAnyAncestor(hasTestTag(AlertAddSheetTags.repeatOption(0))), "옵션 0 '한번만'")
        compose.onNode(hasTestTag(AlertAddSheetTags.repeatOption(0)), useUnmergedTree = true).assertIsDisplayed()
    }

    /** Each catalogue item once, at least one shown; per item its Selected value and its label's weight. */
    private fun menuState(): List<Pair<Boolean?, FontWeight?>> {
        compose.waitUntil(5_000) { nodes(hasTestTag(AlertAddSheetTags.repeatOption(0))).size == 1 }
        compose.waitForIdle()
        var displayed = 0
        val state = BankAlertEditor.REPEAT_CHOICES.indices.map { i ->
            val optionTag = AlertAddSheetTags.repeatOption(i)
            val option = tag(optionTag)
            if (runCatching { compose.onNode(hasTestTag(optionTag), useUnmergedTree = true).assertIsDisplayed() }.isSuccess) displayed++
            val label = node(hasAnyAncestor(hasTestTag(optionTag)) and SemanticsMatcher.keyIsDefined(SemanticsActions.GetTextLayoutResult),
                "옵션 $i 라벨")
            option.config.getOrNull(SemanticsProperties.Selected) to layout(label).layoutInput.style.fontWeight
        }
        check("premise: 표시된 옵션 1개 이상 ($displayed)", displayed >= 1)
        return state
    }

    @Test fun R2_currentItemSelectedAndBold() {
        show(BankSheet(RepeatIntervalChange.Once))
        scrollTo(AlertAddSheetTags.REPEAT)
        tap(AlertAddSheetTags.REPEAT)
        compose.waitUntil(5_000) { nodes(hasTestTag(AlertAddSheetTags.repeatOption(1))).size == 1 }
        compose.onNode(hasTestTag(AlertAddSheetTags.repeatOption(1)), useUnmergedTree = true).performClick()
        compose.waitUntil(5_000) { options() == 0 }
        compose.waitForIdle()
        check("premise: 알약 라벨 1분 (${text(tag(AlertAddSheetTags.REPEAT_LABEL))})", text(tag(AlertAddSheetTags.REPEAT_LABEL)) == "1분")
        tap(AlertAddSheetTags.REPEAT)
        val state = menuState()
        record("R2 1분 재개방 $state")
        val selected = state.withIndex().filter { (i, s) -> s.first != (i == 1) }.map { (i, s) -> "$i=${s.first}" }
        val weight = state.withIndex().filter { (i, s) -> s.second != (if (i == 1) FontWeight.SemiBold else FontWeight.Normal) }
            .map { (i, s) -> "$i=${s.second}" }
        check("② 선택 수 ${state.count { it.first == true }} — 어긋난 Selected $selected / 어긋난 굵기 $weight",
            selected.isEmpty() && weight.isEmpty())
    }

    @Test fun R2b_keptIntervalSelectsNone() {
        show(Premium(BankAlertEditorMode.Edit(row(repeat = 90)), remaining = null))
        scrollTo(AlertAddSheetTags.REPEAT)
        check("premise: 알약 라벨 반복 알림 (${text(tag(AlertAddSheetTags.REPEAT_LABEL))})",
            text(tag(AlertAddSheetTags.REPEAT_LABEL)) == "반복 알림")
        tap(AlertAddSheetTags.REPEAT)
        val state = menuState()
        record("R2b 90초 $state")
        check("② 90초: 선택 0개 (${state.count { it.first == true }})", state.none { it.first == true })
    }

    // ── ③: the mark on a two-line note's middle ───────────────────────────────────────────────────────────────────────────

    @Test fun R3_markOnTwoLineMiddle() {
        show(Fields)
        val matcher = hasText(CYAN_TEXT) and hasAnyAncestor(hasTestTag(HOST))
        compose.onNode(matcher, useUnmergedTree = true).performScrollTo()
        compose.waitForIdle()
        val hostNode = tag(HOST)
        check("premise: 필드 폭 256dp (${hostNode.size.width})", hostNode.size.width == (256 * density).roundToInt())
        val image = capture(HOST)
        check("premise: 호스트 캡처 ${image.width}×${image.height} = 노드 ${hostNode.size}",
            image.width == hostNode.size.width && image.height == hostNode.size.height)
        val textNode = node(matcher, "청록 안내")
        val textLayout = layout(textNode)
        check("premise: 두 줄 (${textLayout.lineCount})", textLayout.lineCount == 2)
        check("premise: 글자 높이 24dp 초과 (${textNode.size.height})", textNode.size.height > 24 * density)
        val box = textNode.box().translate(-hostNode.positionInRoot)
        check("premise: 행이 캡처 안 ($box)", box.left > 0 && box.top >= 0 && box.bottom <= image.height)
        val cyan = Color.Cyan.toArgb()
        val rows = (box.top.toInt() until box.bottom.toInt()).filter { y -> (0 until box.left.toInt()).any { x -> image.getPixel(x, y) == cyan } }
        check("premise: 글자 왼쪽 청록 픽셀", rows.isNotEmpty())
        val mark = (rows.first() + rows.last() + 1) / 2f
        val middle = (box.top + box.bottom) / 2f
        record("R3 표시 중심 $mark 글자 중심 $middle (청록 ${rows.first()}..${rows.last()}, 글자 ${box.top}..${box.bottom})")
        check("③ 표시 중심 $mark vs 글자 중심 $middle (1dp=${density}px)", abs(mark - middle) <= density)
    }

    // ── ④: the remaining-count mark against a reference drawn here ─────────────────────────────────────────────────────

    @Test fun R4_remainingMarkMatchesReference() {
        val failures = mutableListOf<String>()
        val expected = (24 * density).roundToInt()
        for ((remaining, color, words) in listOf(Triple(2, Color.Yellow, "알림 2개 더 추가 가능"),
            Triple(0, StatusError, "알림을 더 추가할 수 없습니다"))) {
            show(Reference(color))
            val reference = capture(REFERENCE)
            check("premise: 기준 캡처 ${reference.width}×${reference.height} = $expected",
                reference.width == expected && reference.height == expected)
            show(Premium(BankAlertEditorMode.Add, remaining))
            scrollTo(AlertAddSheetTags.REMAINING)
            check("premise: 남은 개수 문구 (${text(tag(AlertAddSheetTags.REMAINING))})", text(tag(AlertAddSheetTags.REMAINING)) == words)
            whole("남은 개수 표시", tag(AlertAddSheetTags.REMAINING_ICON))
            val actual = capture(AlertAddSheetTags.REMAINING_ICON)
            if (actual.width != expected || actual.height != expected) {
                failures += "$remaining 크기: 실제 ${actual.width}×${actual.height} vs 기준 ${reference.width}×${reference.height}"
                continue
            }
            // Plan r5 §4-④ (Astra): alpha equal everywhere; where the reference's 3×3 neighbourhood (inside the capture) is all
            // CardBackground or all the expected colour, RGB equal too; elsewhere — the shapes' blended edges, which the sheet's
            // own layer can round one step apart — each RGB channel within 1.
            val card = CardBackground.toArgb()
            val pure = color.toArgb()
            fun plain(x: Int, y: Int): Boolean {
                var allCard = true
                var allColour = true
                for (ny in y - 1..y + 1) for (nx in x - 1..x + 1) {
                    if (nx !in 0 until expected || ny !in 0 until expected) continue
                    val p = reference.getPixel(nx, ny)
                    if (p != card) allCard = false
                    if (p != pure) allColour = false
                }
                return allCard || allColour
            }
            var violations = 0
            var ones = 0
            var largest = 0
            val samples = mutableListOf<String>()
            for (y in 0 until expected) for (x in 0 until expected) {
                val a = actual.getPixel(x, y)
                val r = reference.getPixel(x, y)
                if (a == r) continue
                val alpha = abs((a ushr 24) - (r ushr 24))
                val rgb = listOf(16, 8, 0).maxOf { abs(((a shr it) and 0xFF) - ((r shr it) and 0xFF)) }
                largest = maxOf(largest, alpha, rgb)
                if (maxOf(alpha, rgb) == 1) ones++
                val plainHere = plain(x, y)
                if (alpha != 0 || (if (plainHere) rgb != 0 else rgb > 1)) {
                    violations++
                    if (samples.size < 12) samples += "($x,$y)${if (plainHere) "순" else "경"} ${Integer.toHexString(a)}/${Integer.toHexString(r)}"
                }
            }
            record("R4 $remaining 위반 픽셀 $violations 차 1 픽셀 $ones 최대 채널 차 $largest $samples")
            if (violations != 0) failures += "$remaining 위반 픽셀 $violations (최대 채널 차 $largest) $samples"
        }
        check("④ 남은 개수 표시 = 기준: $failures", failures.isEmpty())
    }

    private companion object {
        const val LOG = "PolishR7"
        const val HOST = "polish-r7-fields-host"
        const val REFERENCE = "polish-r7-reference"
        const val CYAN_TEXT = "환율 변동으로 목표에 도달하면 알림을 보내드립니다"
    }
}
