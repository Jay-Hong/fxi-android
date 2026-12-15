package com.jay.fxi.ui.free

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.requiredWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jay.fxi.data.alerts.SourceAlertRowPolicy
import com.jay.fxi.data.remote.dto.RepeatIntervalChange
import com.jay.fxi.domain.model.AlertCondition
import com.jay.fxi.domain.model.Bank
import com.jay.fxi.domain.model.RepeatInterval
import com.jay.fxi.domain.model.SupportedCurrency
import com.jay.fxi.domain.model.TopicQuoteKey
import com.jay.fxi.ui.alert.AlertAddSheetTags
import com.jay.fxi.ui.alert.BankAlertEditorInput
import com.jay.fxi.ui.alert.ComparisonAlertEditorFields
import com.jay.fxi.ui.alert.ComparisonFields
import com.jay.fxi.ui.alert.ComparisonQuotes
import com.jay.fxi.ui.alert.SourceAlertDraftRules
import com.jay.fxi.ui.alert.ThresholdStepTags
import com.jay.fxi.ui.components.SubscribeCTA
import com.jay.fxi.ui.components.SubscribeCTATags
import com.jay.fxi.ui.theme.FXiTheme
import kotlin.math.abs
import kotlin.math.max
import org.junit.Rule
import org.junit.Test

/**
 * S10-31 (polish r6), the four alert editors made alike, in the windows of [PolishR4FreeDeviceTest] (360dp at the system's
 * 1.15× — the user's phone, which [FXiTheme] caps at 1.1× — 320dp at 1.15×, 392.7dp at 1.1×, and 360dp at 1.0×) where the
 * window can be set, and in the free previews' own sheets — a sheet is its own window, measured at the device's density:
 * R01 — the free previews' title sits on the bar's middle when it fits between rooms as wide as `닫기` on both sides; a wider
 *       one is centred in the room right of `닫기`, and one wider than that room ends in an ellipsis — one line every time,
 *       each branch reached; in each of the four sheets the title is on the window's middle;
 * R02 — the threshold box is 52dp in all four editors, the condition button beside it as high and on the same top, the −/＋
 *       faces (44×36dp) 10dp in from the box's sides and on its middle; the comparison editor's repeat button is the tether
 *       one's height. In the bank and tether sheets a window too narrow for the field puts the button 8dp under the box at its
 *       start instead (S10-34; which windows do is `ThresholdConditionRowDeviceTest`'s);
 * R03 — the comparison and kimchi editors say what the repeat does under `반복 발송` and in the note under it — once, every
 *       5 minutes, a kept interval off the catalogue — with the scope line of their kind and the alerts left at three or fewer
 *       (none in an edit or the free preview); the kept interval's menu item is disabled;
 * R04 — `구독 혜택 보기` is 14sp on an 18sp line, 11dp above and below, its glyphs inside the button and on its middle; a tap
 *       1px inside the 48dp touch height above or below the painted button subscribes once, a tap 2px outside does nothing,
 *       at 1.0× and 1.1× and in the bank preview's own sheet — each tap in a fresh render.
 */
class PolishR6AlertDeviceTest {
    @get:Rule val compose = createComposeRule()

    private data class Window(val width: Float, val density: Float, val scale: Float) {
        override fun toString() = "${width}dp ${density}× 글자 ${scale}×"
    }

    private enum class Kind { BANK, SOURCE, KIMCHI, COMPARISON }

    private sealed interface Scene
    private data class Bar(val window: Window, val title: String, val width: Float) : Scene
    private data class Fields(val window: Window, val fields: ComparisonFields, val quotes: ComparisonQuotes,
        val remaining: Int?) : Scene
    private data class Cta(val window: Window, val round: Int) : Scene
    private data class Sheet(val kind: Kind, val round: Int = 0) : Scene

    private var shown by mutableStateOf<Scene?>(null)
    private var started = false
    private var taps = 0
    private var round = 0

    private val windows = listOf(Window(360f, 3.0f, 1.15f), Window(320f, 3.0f, 1.15f), Window(392.7f, 2.75f, 1.1f),
        Window(360f, 3.0f, 1.0f))

    private fun show(value: Scene) {
        if (!started) {
            started = true
            shown = value
            compose.setContent { Host() }
        } else {
            compose.runOnIdle { shown = value }
        }
        compose.waitForIdle()
        if (value is Sheet) {
            compose.waitUntil(5_000) { nodes(hasTestTag(titleTag(value.kind))).size == 1 }
            compose.waitForIdle()
        }
    }

    private val sources = SourceAlertRowPolicy.EXCHANGES.sources(SourceAlertRowPolicy.SETTINGS_ASSET)
    private val sourceQuotes = mapOf("upbit" to 1432.0, "bithumb" to 1431.0, "korbit" to 1433.0)

    private val fx = listOf("investing", "kb", "hana", "shinhan", "woori", "ibk", "nh", "sc", "bs")
    private val exchanges = listOf("upbit", "bithumb", "coinone", "korbit", "gopax")
    private val counters = listOf("investing", "kb", "hana")
    private val fxQuotes: ComparisonQuotes = fx.withIndex().associate { (i, code) -> TopicQuoteKey(code, "usd-krw") to 1400.0 + i }
    private val tetherQuotes: ComparisonQuotes = exchanges.withIndex()
        .associate { (i, code) -> TopicQuoteKey(code, "usdt-krw") to 1402.0 + i } +
        counters.withIndex().associate { (i, code) -> TopicQuoteKey(code, "usd-krw") to 1400.0 + i }

    private fun comparison(repeat: Int? = null) =
        ComparisonFields("usd", "absolute", false, listOf("kb" to "usd-krw", "hana" to "usd-krw"), 3.0, repeatSeconds = repeat)
    private fun kimchi(repeat: Int? = null) =
        ComparisonFields("tether", "signed", false, listOf("upbit" to "usdt-krw", "investing" to "usd-krw"), 10.0, repeatSeconds = repeat)

    @OptIn(ExperimentalMaterial3Api::class)
    @Composable
    private fun Host() {
        val s = shown ?: return
        key(s) {
            when (s) {
                is Sheet -> FXiTheme {
                    val state = rememberModalBottomSheetState(skipPartiallyExpanded = true)
                    when (s.kind) {
                        Kind.BANK -> FreeBankAlertPreviewSheet(state, SupportedCurrency.USD_KRW, mapOf("kb" to 1480.0),
                            BankAlertEditorInput(Bank.KB, AlertCondition.ABOVE, "1500.00", RepeatIntervalChange.Once),
                            enabled = true, onInput = {}, onClose = {}, onSubscribe = { taps++ })
                        Kind.SOURCE -> FreeSourceAlertPreviewSheet(state, sourceQuotes, SourceAlertDraftRules.seed(sources, sourceQuotes, null),
                            enabled = true, onInput = {}, onClose = {}, onSubscribe = { taps++ })
                        Kind.KIMCHI -> FreeComparisonAlertPreviewSheet(state, kimchi(), tetherQuotes, enabled = true, change = {},
                            onClose = {}, onSubscribe = { taps++ })
                        Kind.COMPARISON -> FreeComparisonAlertPreviewSheet(state, comparison(), fxQuotes, enabled = true, change = {},
                            onClose = {}, onSubscribe = { taps++ })
                    }
                }
                is Bar -> Windowed(s.window) {
                    Box(Modifier.requiredWidth(s.width.dp).testTag(BAR)) {
                        PreviewSheetTitleBar(s.title, BAR_TITLE, BAR_CLOSE, onClose = {})
                    }
                }
                is Fields -> Windowed(s.window) {
                    Column(Modifier.requiredWidth(s.window.width.dp).fillMaxHeight().verticalScroll(rememberScrollState())
                        .padding(horizontal = 16.dp)) {
                        ComparisonAlertEditorFields(s.fields, s.quotes, enabled = true, change = {}, remaining = s.remaining)
                    }
                }
                is Cta -> Windowed(s.window) {
                    Column(Modifier.requiredSize(s.window.width.dp, 300.dp).padding(horizontal = 16.dp)) {
                        Spacer(Modifier.height(40.dp))
                        SubscribeCTA(onClick = { taps++ })
                    }
                }
            }
        }
    }

    @Composable
    private fun Windowed(window: Window, content: @Composable () -> Unit) {
        CompositionLocalProvider(LocalDensity provides Density(window.density, window.scale)) { FXiTheme { content() } }
    }

    private fun check(message: String, ok: Boolean) {
        if (!ok) throw AssertionError("$message — $shown")
    }

    /** The density lengths are drawn at: the scene's window, or for a sheet the device's own. */
    private fun density(): Density = when (val s = shown) {
        is Bar -> Density(s.window.density, minOf(s.window.scale, 1.1f))
        is Fields -> Density(s.window.density, minOf(s.window.scale, 1.1f))
        is Cta -> Density(s.window.density, minOf(s.window.scale, 1.1f))
        is Sheet -> compose.density
        null -> throw AssertionError("premise: 장면")
    }

    private fun dp(value: Float) = value * density().density
    /** An sp length as Compose converts it (above 1.0 a scale is not a plain factor). */
    private fun sp(value: Float) = density().run { value.sp.toPx() }
    private fun near(message: String, actual: Float, expected: Float, slack: Float = 1.5f) =
        check("$message: $actual ≠ $expected", abs(actual - expected) <= slack)

    private fun nodes(matcher: SemanticsMatcher) = compose.onAllNodes(matcher, useUnmergedTree = true).fetchSemanticsNodes()

    private fun node(matcher: SemanticsMatcher, what: String): SemanticsNode {
        val found = nodes(matcher)
        check("premise: $what 하나 (${found.size})", found.size == 1)
        return found.single()
    }

    private fun tag(tag: String) = node(hasTestTag(tag), tag)
    private fun SemanticsNode.box() = Rect(positionInRoot.x, positionInRoot.y, positionInRoot.x + size.width, positionInRoot.y + size.height)
    private fun box(tag: String) = tag(tag).box()

    private fun layout(node: SemanticsNode): TextLayoutResult {
        val results = mutableListOf<TextLayoutResult>()
        check("premise: 글자 배치 결과", node.config[SemanticsActions.GetTextLayoutResult].action?.invoke(results) == true)
        return results.single()
    }

    /** Every line whole and inside its box. */
    private fun whole(what: String, layout: TextLayoutResult) {
        check("$what 생략 없음", (0 until layout.lineCount).none { layout.isLineEllipsized(it) } &&
            layout.getLineEnd(layout.lineCount - 1) == layout.layoutInput.text.length)
        for (line in 0 until layout.lineCount) {
            check("$what ${line}줄 안쪽", layout.getLineLeft(line) >= -0.5f && layout.getLineRight(line) <= layout.size.width + 0.5f)
        }
    }

    private fun sizes(what: String, layout: TextLayoutResult, size: Float, line: Float) {
        check("$what 글자 ${layout.layoutInput.style.fontSize}", layout.layoutInput.style.fontSize.value == size)
        check("$what 줄 높이 ${layout.layoutInput.style.lineHeight}", layout.layoutInput.style.lineHeight.value == line)
    }

    /** The one text node holding exactly [text] under [under]. */
    private fun textUnder(text: String, under: String) = node(hasText(text) and hasAnyAncestor(hasTestTag(under)), "$under 안 '$text'")

    private fun titleText(kind: Kind) = when (kind) {
        Kind.BANK -> "알림 추가 (미리보기)"
        Kind.SOURCE -> "테더 알림 추가 (미리보기)"
        Kind.KIMCHI -> comparisonPreviewTitle(COMPARISON_PREVIEW_SIGNED) + " 추가 (미리보기)"
        Kind.COMPARISON -> comparisonPreviewTitle(COMPARISON_PREVIEW_ABSOLUTE) + " 추가 (미리보기)"
    }

    private fun titleTag(kind: Kind) = when (kind) {
        Kind.BANK -> FreeAlertPreviewTags.TITLE
        Kind.SOURCE -> FreeSourcePreviewTags.TITLE
        Kind.KIMCHI -> comparisonPreviewTag(COMPARISON_PREVIEW_SIGNED, "title")
        Kind.COMPARISON -> comparisonPreviewTag(COMPARISON_PREVIEW_ABSOLUTE, "title")
    }

    private fun closeTag(kind: Kind) = when (kind) {
        Kind.BANK -> FreeAlertPreviewTags.CLOSE
        Kind.SOURCE -> FreeSourcePreviewTags.CLOSE
        Kind.KIMCHI -> comparisonPreviewTag(COMPARISON_PREVIEW_SIGNED, "close")
        Kind.COMPARISON -> comparisonPreviewTag(COMPARISON_PREVIEW_ABSOLUTE, "close")
    }

    private enum class Branch { MIDDLE, ROOM, ELLIPSIS }

    /** The bar alone: which branch the title took, checked against where it must then be. */
    private fun barTitle(what: String): Branch {
        val bar = box(BAR)
        val close = box(BAR_CLOSE)
        val titleNode = tag(BAR_TITLE)
        val title = titleNode.box()
        val text = layout(titleNode)
        check("$what 한 줄", text.lineCount == 1)
        near("$what 닫기와 제목 한 줄", title.center.y, close.center.y, 1f)
        check("premise: $what 닫기가 막대 앞", abs(close.left - bar.left) <= 0.5f)
        val ellipsized = text.isLineEllipsized(0)
        return if (title.width <= bar.width - 2 * close.width) {
            check("$what 가운데 자리에서 생략 없음", !ellipsized)
            whole(what, text)
            near("$what 막대 가운데", title.center.x, bar.center.x, 1f)
            Branch.MIDDLE
        } else {
            check("$what 닫기 오른쪽 ${title.left} ≥ ${close.right}", title.left >= close.right - 0.5f)
            check("$what 막대 안 ${title.right} ≤ ${bar.right}", title.right <= bar.right + 0.5f)
            if (ellipsized) Branch.ELLIPSIS else {
                whole(what, text)
                near("$what 닫기 오른쪽 자리 가운데", title.center.x, (close.right + bar.right) / 2, 1f)
                Branch.ROOM
            }
        }
    }

    @Test fun R01_titleCentredInTheBar() {
        val reached = mutableSetOf<Branch>()
        for (w in windows) for (kind in Kind.entries) {
            show(Bar(w, titleText(kind), w.width - 32f))
            val branch = barTitle("$w ${titleText(kind)}")
            reached += branch
            if (w == windows.last() && kind == Kind.BANK) check("premise: 1.0× 360dp 은행 제목은 가운데 자리", branch == Branch.MIDDLE)
        }
        // A title too wide for the middle but not for the room, then one too wide for the room, at the user's scale.
        val w = windows.first()
        val title = titleText(Kind.SOURCE)
        show(Bar(w, title, w.width - 32f))
        val titleWidth = box(BAR_TITLE).width / w.density
        val closeWidth = box(BAR_CLOSE).width / w.density
        show(Bar(w, title, titleWidth + closeWidth + 10f))
        check("좁은 막대: 닫기 오른쪽 자리", barTitle("좁은 막대").also { reached += it } == Branch.ROOM)
        show(Bar(w, title, closeWidth + titleWidth / 2))
        check("더 좁은 막대: 생략", barTitle("더 좁은 막대").also { reached += it } == Branch.ELLIPSIS)
        check("세 갈래 모두 ($reached)", reached == Branch.entries.toSet())

        // In each sheet — its own window, at the device's density — on the window's middle.
        for (kind in Kind.entries) {
            show(Sheet(kind))
            val titleNode = tag(titleTag(kind))
            val text = layout(titleNode)
            check("$kind 제목 '${text.layoutInput.text}'", text.layoutInput.text.text == titleText(kind))
            check("$kind 제목 한 줄", text.lineCount == 1)
            whole("$kind 제목", text)
            val root = node(isRoot() and hasAnyDescendant(hasTestTag(titleTag(kind))), "$kind 시트 창").box()
            val close = box(closeTag(kind))
            val bar = root.width - 2 * dp(16f)
            check("premise: $kind 제목이 가운데 자리에 들어감", titleNode.box().width <= bar - 2 * close.width)
            near("$kind 제목 창 가운데", titleNode.box().center.x, root.center.x, 1f)
            near("$kind 닫기와 제목 한 줄", titleNode.box().center.y, close.center.y, 1f)
        }
    }

    /**
     * The threshold row: [boxTag] 52dp, [conditionTag] as high on the same top, the faces 44×36dp, 10dp in, on its middle. With
     * [mayStack] (the bank and tether `ThresholdConditionRow`, S10-34) a button under the box is instead 8dp below it at its start.
     */
    private fun thresholdRow(what: String, boxTag: String, conditionTag: String, minus: String, plus: String,
        mayStack: Boolean = false): Rect {
        val box = box(boxTag)
        val condition = box(conditionTag)
        near("$what 입력 상자 높이", box.height, dp(52f), 0.5f)
        near("$what 조건 버튼 높이", condition.height, box.height, 0.5f)
        if (mayStack && condition.top >= box.bottom) {
            near("$what 아래 줄 조건 버튼 간격", condition.top - box.bottom, dp(8f), 0.5f)
            near("$what 아래 줄 조건 버튼 시작", condition.left, box.left, 0.5f)
        } else {
            near("$what 조건 버튼 위", condition.top, box.top, 0.5f)
        }
        for ((sign, face) in listOf("−" to box(minus), "＋" to box(plus))) {
            near("$what $sign 폭", face.width, dp(44f))
            near("$what $sign 높이", face.height, dp(36f))
            near("$what $sign 세로 가운데", face.center.y, box.center.y, 1f)
        }
        near("$what − 왼쪽 안쪽", box(minus).left - box.left, dp(10f), 1f)
        near("$what ＋ 오른쪽 안쪽", box.right - box(plus).right, dp(10f), 1f)
        return box
    }

    private fun comparisonRow(what: String) = thresholdRow(what, "comparison-input-box", "comparison-condition",
        "comparison-step-face-−", "comparison-step-face-＋")

    @Test fun R02_thresholdRowsAlike() {
        for (w in windows) for (fields in listOf(comparison(), kimchi())) {
            show(Fields(w, fields, if (fields.signed) tetherQuotes else fxQuotes, remaining = null))
            comparisonRow("$w ${fields.kind}")
        }
        show(Sheet(Kind.BANK))
        val bank = thresholdRow("은행 시트", ThresholdStepTags.BOX, AlertAddSheetTags.CONDITION, ThresholdStepTags.MINUS, ThresholdStepTags.PLUS,
            mayStack = true)
        show(Sheet(Kind.SOURCE))
        val source = thresholdRow("테더 시트", ThresholdStepTags.BOX, FreeSourcePreviewTags.CONDITION, ThresholdStepTags.MINUS, ThresholdStepTags.PLUS,
            mayStack = true)
        val sourceRepeat = box(FreeSourcePreviewTags.REPEAT_BUTTON)
        for (kind in listOf(Kind.KIMCHI, Kind.COMPARISON)) {
            show(Sheet(kind))
            val row = comparisonRow("$kind 시트")
            near("$kind 시트 입력 높이 = 은행", row.height, bank.height, 0.5f)
            near("$kind 시트 입력 높이 = 테더", row.height, source.height, 0.5f)
            near("$kind 시트 반복 버튼 높이 = 테더", box("comparison-repeat").height, sourceRepeat.height, 0.5f)
        }
    }

    private val unknownSeconds = 7777

    @Test fun R03_repeatLinesAndNote() {
        check("premise: $unknownSeconds 초는 목록 밖", RepeatInterval.from(unknownSeconds) == null)
        val cases = listOf(
            Triple(null as Int?, "조건 충족 시 1회만 발송", "알림은 1회 발송 후 자동으로 꺼집니다"),
            Triple(300, "조건 충족 동안 5분마다 발송", "조건이 충족되는 동안 5분마다 반복 발송됩니다"),
            Triple(unknownSeconds, "조건 충족 동안 반복 발송", "조건이 충족되는 동안 반복 발송됩니다")
        )
        val labels = mapOf(null to "한번만", 300 to "5분", unknownSeconds to "기존 반복 간격 유지")
        for (w in windows) for (signed in listOf(false, true)) for ((seconds, description, banner) in cases) {
            val fields = if (signed) kimchi(seconds) else comparison(seconds)
            show(Fields(w, fields, if (signed) tetherQuotes else fxQuotes, remaining = null))
            val heading = layout(textUnder("반복 발송", "comparison-repeat-row"))
            check("$seconds 반복 머리 15sp", heading.layoutInput.style.fontSize.value == 15f)
            val line = layout(textUnder(description, "comparison-repeat-row"))
            sizes("$seconds 반복 설명", line, 12f, 16f)
            whole("$seconds 반복 설명", line)
            val label = layout(textUnder(labels.getValue(seconds), "comparison-repeat"))
            check("$seconds 반복 값 17sp", label.layoutInput.style.fontSize.value == 17f)
            val repeatLine = tag("comparison-banner-repeat")
            check("$seconds 안내 반복 줄 '${layout(repeatLine).layoutInput.text}'", layout(repeatLine).layoutInput.text.text == banner)
            check("$seconds 안내 반복 줄은 안내 안", nodes(hasTestTag("comparison-banner-repeat") and
                hasAnyAncestor(hasTestTag("comparison-banner"))).size == 1)
            sizes("$seconds 안내 반복 줄", layout(repeatLine), 13f, 17f)
            whole("$seconds 안내 반복 줄", layout(repeatLine))
            val scope = if (signed) "김프는 테더 시세에서 비교 시세를 뺀 금액(원)입니다"
                else "두 시세의 차이(원)가 설정 조건을 충족하면 알림을 보내드립니다"
            val scopeLine = layout(textUnder(scope, "comparison-banner"))
            sizes("$seconds 안내 범위 줄", scopeLine, 13f, 17f)
            whole("$seconds 안내 범위 줄", scopeLine)
            check("$seconds 수정·미리보기에는 남은 개수 없음", nodes(hasTestTag("comparison-remaining")).isEmpty())
        }

        val w = windows.first()
        for ((remaining, text) in listOf(null to null, 4 to null, 3 to "알림 3개 더 추가 가능", 0 to "알림을 더 추가할 수 없습니다")) {
            show(Fields(w, comparison(), fxQuotes, remaining))
            val shown = nodes(hasTestTag("comparison-remaining"))
            if (text == null) {
                check("남은 $remaining 숨김", shown.isEmpty() && nodes(hasText("알림 4개 더 추가 가능")).isEmpty())
            } else {
                check("남은 $remaining 하나", shown.size == 1)
                val l = layout(shown.single())
                check("남은 $remaining '${l.layoutInput.text}'", l.layoutInput.text.text == text)
                sizes("남은 $remaining", l, 13f, 17f)
                check("남은 개수는 안내 안", nodes(hasTestTag("comparison-remaining") and hasAnyAncestor(hasTestTag("comparison-banner"))).size == 1)
            }
        }

        // The kept interval's item is in the menu and disabled; the catalogue's are enabled.
        show(Fields(w, kimchi(unknownSeconds), tetherQuotes, remaining = null))
        compose.onNode(hasTestTag("comparison-repeat"), useUnmergedTree = true).performScrollTo().performClick()
        compose.waitForIdle()
        val options = 1 + RepeatInterval.entries.size
        for (index in 0..options) {
            val item = tag("comparison-repeat-item-$index")
            check("항목 $index 사용 가능 = ${index < options}", item.config.contains(SemanticsProperties.Disabled) == (index >= options))
        }
        check("기존 간격 항목 글자", nodes(hasText("기존 반복 간격 유지") and hasAnyAncestor(hasTestTag("comparison-repeat-item-$options"))).size == 1)
        check("메뉴 항목 수", nodes(hasTestTag("comparison-repeat-item-${options + 1}")).isEmpty())
    }

    /** The empty rows above and below the ink in [tag]'s node between columns [from] and [to], read against its fill. */
    private fun inkGaps(tag: String, from: Int, to: Int): Pair<Int, Int> {
        val bitmap = compose.onNode(hasTestTag(tag), useUnmergedTree = true).captureToImage().asAndroidBitmap()
        val fill = bitmap.getPixel(bitmap.width / 2, 1)
        fun channel(color: Int, shift: Int) = (color shr shift) and 0xFF
        val rows = (0 until bitmap.height).filter { y ->
            (from.coerceAtLeast(0) until to.coerceAtMost(bitmap.width)).any { x ->
                val p = bitmap.getPixel(x, y)
                listOf(16, 8, 0).sumOf { abs(channel(p, it) - channel(fill, it)) } > 60
            }
        }
        check("premise: $tag 글자 픽셀", rows.isNotEmpty())
        return rows.first() to bitmap.height - 1 - rows.last()
    }

    /** One tap at [y] (px from the button's top), counted. */
    private fun tapAt(y: Float): Int {
        taps = 0
        compose.onNode(hasTestTag(SubscribeCTATags.BUTTON), useUnmergedTree = true).performTouchInput {
            click(Offset(width / 2f, y))
        }
        compose.waitForIdle()
        return taps
    }

    /** The button as drawn now, and the four taps at its touch edges — each in [fresh] renders. */
    private fun subscribeEdges(what: String, fresh: () -> Unit) {
        fresh()
        val button = tag(SubscribeCTATags.BUTTON)
        val h = button.size.height.toFloat()
        near("$what 구독 버튼 칠한 높이", h, dp(22f) + max(dp(15f), sp(18f)))
        val labelNode = node(hasText("구독 혜택 보기"), "$what 구독 글자")
        val label = layout(labelNode)
        sizes("$what 구독 글자", label, 14f, 18f)
        check("$what 구독 글자 한 줄", label.lineCount == 1)
        whole("$what 구독 글자", label)
        val from = (labelNode.box().left - button.box().left).toInt()
        val (top, bottom) = inkGaps(SubscribeCTATags.BUTTON, from, from + labelNode.size.width)
        check("$what 글자 잘림 없음: 위 $top 아래 $bottom", minOf(top, bottom) >= dp(6f))
        check("$what 글자 위아래 가운데: 위 $top 아래 $bottom", abs(top - bottom) <= dp(1.5f))
        val reach = (dp(48f) - h) / 2
        check("premise: $what 버튼이 48dp 보다 낮음 ($reach px)", reach >= 3f)
        for ((where, y, expected) in listOf(Triple("위 안", -reach + 1f, 1), Triple("위 밖", -reach - 2f, 0),
            Triple("아래 안", h + reach - 1f, 1), Triple("아래 밖", h + reach + 2f, 0))) {
            fresh()
            val count = tapAt(y)
            check("$what $where 누름 → 구독 $count", count == expected)
        }
    }

    @Test fun R04_subscribeFooter() {
        for (scale in listOf(1.0f, 1.1f)) {
            val w = Window(360f, 3.0f, scale)
            subscribeEdges("$w") { show(Cta(w, ++round)) }
        }
        subscribeEdges("은행 시트") { show(Sheet(Kind.BANK, ++round)) }
    }

    private companion object {
        const val BAR = "r6-bar"
        const val BAR_TITLE = "r6-bar-title"
        const val BAR_CLOSE = "r6-bar-close"
    }
}
