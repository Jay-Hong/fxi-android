package com.jay.fxi.ui.alert

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.requiredWidth
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.jay.fxi.domain.model.TopicQuoteKey
import com.jay.fxi.ui.free.COMPARISON_PREVIEW_SIGNED
import com.jay.fxi.ui.free.FreeComparisonAlertPreviewSheet
import com.jay.fxi.ui.free.comparisonPreviewTag
import com.jay.fxi.ui.theme.FXiTheme
import kotlin.math.abs
import org.junit.Rule
import org.junit.Test

/**
 * S10-29 (polish r4), the comparison and kimchi editors as iOS lays them out, in the windows of [PolishR4FreeDeviceTest]
 * (360dp at the system's 1.15× — the user's phone — 320dp at 1.15×, 392.7dp at 1.1×, and 360dp at 1.0×), the fields in the
 * sheet's 16dp margins:
 * C01 — the sections stand 24dp apart (iOS `AlertPreviewScroll`): the summary, the pickers (kimchi: 기준 then 비교, each label
 *       12dp above its grid), the current gap, the threshold, the repeat card — the last threshold line, the wide-range notice
 *       when there is one, 24dp above the card; the threshold's heading 8dp (comparison) or 10dp (kimchi) above its input;
 *       when a chosen source's quote goes and comes back, the current gap's row keeps its height and the threshold heading
 *       its place; the kimchi percent's node starts at or below the amount's;
 * C02 — the pickers are one box of square cells: the FX nine wrap 5+4, the second row's cells under the first's; the kimchi base
 *       fills one row of five and the counter's three keep the five-column cell. Each name and price is outside the box, 6dp
 *       from it — for two rows the top row's above the box, the bottom row's below — centred on its cell; a missing price
 *       leaves the name alone; in each row the names stand on one baseline and so do the prices, a Latin-only `SC` (Roboto,
 *       priced or not) beside Hangul names included; `디지털엑스`, chosen or not, is one line, whole, inside its column at every window;
 * C03 — a wrapping grid goes on one row only past 500dp (500 keeps 5+4, 501 is one row); the kimchi counter keeps its five
 *       columns there too;
 * C04 — each −/＋ takes the touch in a 48dp square and shows iOS's 44×36dp face centred in it; the input's value (`+1000`, `-1000`, `999.0`) is one line and whole between them, 22sp
 *       shrunk at most to 0.8; the condition shows its symbol at 20sp and its word at 14sp in one control, the tether
 *       editor's (S10-31); the repeat value is 17sp;
 * C05 — the paid sheet's title keeps its place and the bar its height whether the save is enabled, disabled or running, the
 *       running save showing a progress in the save button's place and no save node; the free sheet's bar is `닫기` and a 17sp
 *       title;
 * C06 — each cell speaks its name, its price when there is one, and whether it is chosen, and says it is disabled when the
 *       grid is; every caption line is hidden from the screen reader yet kept in the tree; a tap on a cell or on its caption
 *       picks that item once, and nothing while the grid is disabled.
 */
class PolishR4ComparisonDeviceTest {
    @get:Rule val compose = createComposeRule()

    private data class Window(val width: Float, val density: Float, val scale: Float) {
        override fun toString() = "${width}dp ${density}× 글자 ${scale}×"
    }

    private sealed interface Scene
    private data class Fields(val window: Window, val fields: ComparisonFields, val quotes: ComparisonQuotes) : Scene
    private data class Grid(val width: Float, val items: List<ComparisonGridItem>, val basis: Int?,
        val enabled: Boolean = true) : Scene
    private data class Sheet(val window: Window, val pending: Boolean, val canSave: Boolean) : Scene
    private data class FreeSheet(val window: Window) : Scene

    private var shown by mutableStateOf<Scene?>(null)
    private val picks = mutableListOf<ComparisonLeg>()
    private var started = false

    private val windows = listOf(Window(360f, 3.0f, 1.15f), Window(320f, 3.0f, 1.15f), Window(392.7f, 2.75f, 1.1f),
        Window(360f, 3.0f, 1.0f))

    private fun show(value: Scene) {
        shown = value
        if (!started) {
            started = true
            compose.setContent { Host() }
        }
        compose.waitForIdle()
    }

    @OptIn(ExperimentalMaterial3Api::class)
    @Composable
    private fun Host() {
        val s = shown ?: return
        key(s) {
            val window = when (s) {
                is Fields -> s.window
                is Sheet -> s.window
                is FreeSheet -> s.window
                is Grid -> Window(s.width, 3.0f, 1.0f)
            }
            CompositionLocalProvider(LocalDensity provides Density(window.density, window.scale)) {
                FXiTheme {
                    when (s) {
                        is Fields -> Column(Modifier.requiredSize(window.width.dp, 900.dp).padding(horizontal = 16.dp)) {
                            ComparisonAlertEditorFields(s.fields, s.quotes, enabled = true, change = {})
                        }
                        is Grid -> Box(Modifier.requiredWidth(s.width.dp)) {
                            ComparisonSourceGrid(s.items, s.basis, enabled = s.enabled, onPick = { picks += it })
                        }
                        is Sheet -> ComparisonAlertEditorSheet(kimchi(), tetherQuotes, s.pending, s.canSave, message = null,
                            change = {}, save = {}, dismiss = {})
                        is FreeSheet -> FreeComparisonAlertPreviewSheet(rememberModalBottomSheetState(skipPartiallyExpanded = true),
                            kimchi(), tetherQuotes, enabled = true, change = {}, onClose = {}, onSubscribe = {})
                    }
                }
            }
        }
    }

    private fun check(message: String, ok: Boolean) {
        if (!ok) throw AssertionError("$message — $shown")
    }

    private fun window() = when (val s = shown) {
        is Fields -> s.window
        is Sheet -> s.window
        is FreeSheet -> s.window
        is Grid -> Window(s.width, 3.0f, 1.0f)
        null -> throw AssertionError("premise: 장면")
    }

    private fun dp(value: Float) = value * window().density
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
    private fun text(text: String) = node(hasText(text), text).box()

    private fun layout(node: SemanticsNode): TextLayoutResult {
        val results = mutableListOf<TextLayoutResult>()
        check("premise: 글자 배치 결과", node.config[SemanticsActions.GetTextLayoutResult].action?.invoke(results) == true)
        return results.single()
    }

    private fun texts(under: String) = nodes(hasAnyAncestor(hasTestTag(under)))
        .mapNotNull { n -> n.config.getOrNull(SemanticsProperties.Text)?.joinToString("") { it.text } }

    /** One line, its last character drawn, inside its box. */
    private fun oneLine(what: String, layout: TextLayoutResult) {
        check("$what 한 줄", layout.lineCount == 1 && !layout.isLineEllipsized(0) &&
            layout.getLineEnd(0) == layout.layoutInput.text.length)
        check("$what 안쪽 (${layout.getLineRight(0)} / ${layout.size.width})",
            layout.getLineLeft(0) >= -0.5f && layout.getLineRight(0) <= layout.size.width + 0.5f)
    }

    private val fx = listOf("investing", "kb", "hana", "shinhan", "woori", "ibk", "nh", "sc", "bs")
    private val exchanges = listOf("upbit", "bithumb", "coinone", "korbit", "gopax")
    private val counters = listOf("investing", "kb", "hana")

    /** Every FX price but SC's, every exchange's but Gopax's, the counters'. */
    private val fxQuotes: ComparisonQuotes = fx.filter { it != "sc" }.withIndex()
        .associate { (i, code) -> TopicQuoteKey(code, "usd-krw") to 1400.0 + i }
    private val tetherQuotes: ComparisonQuotes = exchanges.filter { it != "gopax" }.withIndex()
        .associate { (i, code) -> TopicQuoteKey(code, "usdt-krw") to 1402.0 + i } +
        counters.withIndex().associate { (i, code) -> TopicQuoteKey(code, "usd-krw") to 1400.0 + i }

    private fun comparison(threshold: Double = 3.0) =
        ComparisonFields("usd", "absolute", false, listOf("kb" to "usd-krw", "hana" to "usd-krw"), threshold)

    /** The kimchi editor with 디지털엑스 chosen, wide, an edited value the field rounds (so its exact value is shown). */
    private fun kimchi(threshold: Double = 1000.0004) = ComparisonFields("tether", "signed", true,
        listOf("korbit" to "usdt-krw", "investing" to "usd-krw"), threshold, wide = true)

    /** The threshold row: the input box (S10-31: its own node, 52dp) and the condition button beside it. */
    private fun inputRow(): Rect {
        val input = box("comparison-input-box")
        val condition = box("comparison-condition")
        return Rect(input.left, minOf(input.top, condition.top), condition.right, maxOf(input.bottom, condition.bottom))
    }

    @Test fun C01_sectionsStand24Apart() {
        for (w in windows) for (signed in listOf(false, true)) {
            val fields = if (signed) kimchi() else comparison()
            show(Fields(w, fields, if (signed) tetherQuotes else fxQuotes))
            val headline = box("comparison-headline")
            val left = box("comparison-left")
            val lastPicker = if (signed) box("comparison-right") else left
            if (signed) {
                val base = text("기준")
                val counter = text("비교")
                near("요약 → 기준", base.top - headline.bottom, dp(24f))
                near("기준 → 격자", left.top - base.bottom, dp(12f))
                near("기준 격자 → 비교", counter.top - left.bottom, dp(24f))
                near("비교 → 격자", box("comparison-right").top - counter.bottom, dp(12f))
            } else {
                near("요약 → 격자", left.top - headline.bottom, dp(24f))
            }
            val current = box("comparison-current")
            near("격자 → 현재", current.top - lastPicker.bottom, dp(24f))
            val heading = box("comparison-heading-row")
            near("현재 → 기준", heading.top - current.bottom, dp(24f))
            val input = inputRow()
            near("기준 머리 → 입력", input.top - heading.bottom, dp(if (signed) 10f else 8f))
            val last = if (signed) {
                val exact = text("1000.0004")
                val notice = text("비정상 급등락 감지용 넓은 범위(±1000)입니다. 시트를 닫으면 기본(±100)으로 돌아갑니다.")
                near("입력 → 편집 원값", exact.top - input.bottom, dp(10f))
                near("편집 원값 → 넓은 범위 안내", notice.top - exact.bottom, dp(10f))
                notice.bottom
            } else input.bottom
            near("마지막 기준 줄 → 반복 카드", box("comparison-repeat-card").top - last, dp(24f))
            val quotes = if (signed) tetherQuotes else fxQuotes
            if (signed) {
                val (_, amount, percent) = fields.current(quotes)
                check("김프 금액과 퍼센트 노드 경계", text(percent).top >= text(amount).bottom)
            }
            val gone = fields.selection.first().let { (code, asset) -> TopicQuoteKey(code, asset) }
            check("premise: $gone 시세 있음, 현재값 표시", gone in quotes && texts("comparison-current").isNotEmpty())
            for ((what, q) in listOf("빠짐" to quotes - gone, "복원" to quotes)) {
                show(Fields(w, fields, q))
                check("premise: 시세 $what — 현재값 ${if (q === quotes) "표시" else "비움"}",
                    texts("comparison-current").isEmpty() == (q !== quotes))
                near("시세 $what → 현재 높이", box("comparison-current").height, current.height, 1f)
                near("시세 $what → 기준 머리", box("comparison-heading-row").top, heading.top, 1f)
            }
        }
    }

    private fun cells(codes: List<String>) = codes.map { box("comparison-pick-$it") }

    private fun captionsAround(what: String, codes: List<String>, row: List<Rect>, above: Boolean) {
        for ((code, cell) in codes.zip(row)) {
            val caption = box("comparison-caption-$code")
            if (above) near("$what $code 캡션 → 상자", cell.top - caption.bottom, dp(6f))
            else near("$what $code 상자 → 캡션", caption.top - cell.bottom, dp(6f))
            near("$what $code 캡션 가운데", caption.center.x, cell.center.x, 2f)
        }
    }

    private fun squares(what: String, all: List<Rect>) {
        val side = all.first().width
        for (cell in all) {
            near("$what 정사각", cell.height, cell.width)
            near("$what 같은 크기", cell.width, side)
        }
    }

    private fun captions(code: String, price: Boolean) {
        val words = texts("comparison-caption-$code")
        check("$code 캡션 $words", comparisonName(code) in words && words.size == if (price) 2 else 1)
    }

    /** The baseline, in the root, of the caption line [text] of [code]. */
    private fun baseline(code: String, text: String): Float {
        val line = node(hasText(text) and hasAnyAncestor(hasTestTag("comparison-caption-$code")), "$code $text")
        return line.positionInRoot.y + layout(line).firstBaseline
    }

    /** One caption row: its names on one baseline, its prices (where there are any) on another. */
    private fun level(what: String, codes: List<String>) {
        val names = codes.map { baseline(it, comparisonName(it)) }
        for ((code, b) in codes.zip(names)) near("$what $code 이름 기준선", b, names.first(), 1f)
        val priced = codes.mapNotNull { code ->
            texts("comparison-caption-$code").singleOrNull { it != comparisonName(code) }?.let { code to it }
        }
        val rates = priced.map { (code, price) -> baseline(code, price) }
        for ((pair, b) in priced.zip(rates)) near("$what ${pair.first} 시세 기준선", b, rates.first(), 1f)
    }

    @Test fun C02_gridsAndCaptions() {
        for (w in windows) {
            show(Fields(w, comparison(), fxQuotes))
            val all = cells(fx)
            val (top, bottom) = all.take(5) to all.drop(5)
            check("FX 첫 줄 한 높이", top.map { it.top }.distinct().size == 1)
            check("FX 둘째 줄 한 높이", bottom.map { it.top }.distinct().size == 1)
            near("FX 두 줄 사이 구분선", bottom.first().top - top.first().bottom, dp(1f))
            for ((a, b) in top.take(4).zip(bottom)) near("FX 둘째 줄 칸이 첫 줄 아래", b.left, a.left, 0.5f)
            squares("FX", all)
            near("FX 다섯 칸과 구분선이 격자 폭", top.last().right - top.first().left, box("comparison-left").width)
            captionsAround("FX 윗줄", fx.take(5), top, above = true)
            captionsAround("FX 아랫줄", fx.drop(5), bottom, above = false)
            for (code in fx) captions(code, price = code != "sc")
            level("FX 윗줄", fx.take(5))
            level("FX 아랫줄", fx.drop(5))

            show(Fields(w, kimchi(), tetherQuotes))
            val base = cells(exchanges)
            val counter = cells(counters)
            check("김프 기준 한 줄", base.map { it.top }.distinct().size == 1)
            check("김프 비교 한 줄", counter.map { it.top }.distinct().size == 1)
            squares("김프", base + counter)
            captionsAround("김프 기준", exchanges, base, above = false)
            captionsAround("김프 비교", counters, counter, above = false)
            for (code in exchanges) captions(code, price = code != "gopax")
            for (code in counters) captions(code, price = true)
            level("김프 기준", exchanges)
            level("김프 비교", counters)
            // 디지털엑스 whole on one line both chosen (SemiBold) and not chosen (Normal).
            for (base in listOf("korbit", "upbit")) {
                show(Fields(w, kimchi().copy(selection = listOf(base to "usdt-krw", "investing" to "usd-krw")), tetherQuotes))
                val name = node(hasText("디지털엑스") and hasAnyAncestor(hasTestTag("comparison-caption-korbit")), "디지털엑스")
                oneLine("디지털엑스 (기준 $base)", layout(name))
                val column = box("comparison-caption-korbit")
                check("디지털엑스 칸 안 (기준 $base)",
                    name.box().left >= column.left - 0.5f && name.box().right <= column.right + 0.5f)
            }
        }
        // SC priced too, so its price line is checked against its Hangul neighbours' (the scenes above leave it out).
        show(Grid(360f, fx.mapIndexed { i, code -> ComparisonGridItem(code to "usd-krw", i == 1, "${1400 + i}.0") }, 5))
        captions("sc", price = true)
        level("모든 시세 FX 윗줄", fx.take(5))
        level("모든 시세 FX 아랫줄", fx.drop(5))
    }

    private fun fxItems() = fx.map { ComparisonGridItem(it to "usd-krw", false, null) }

    @Test fun C03_oneRowOnlyPast500() {
        for ((width, rows) in listOf(500f to 2, 501f to 1)) {
            show(Grid(width, fxItems(), 5))
            check("$width dp: FX ${rows}줄", cells(fx).map { it.top }.distinct().size == rows)
            show(Grid(width, counters.map { ComparisonGridItem(it to "usd-krw", false, null) }, 5))
            near("$width dp: 김프 비교 다섯 칸 크기", cells(counters).first().width, (dp(width) - 4 * dp(1f)) / 5f)
        }
    }

    @Test fun C04_controls() {
        for (w in windows) for ((fields, value) in listOf(kimchi(1000.0) to "+1000", kimchi(-1000.0) to "-1000", comparison(999.0) to "999.0")) {
            show(Fields(w, fields, if (fields.signed) tetherQuotes else fxQuotes))
            val minus = box("comparison-step-−")
            val plus = box("comparison-step-＋")
            for ((what, step) in listOf("−" to minus, "＋" to plus)) {
                // The touch keeps its 48dp square (a hold stops when the finger leaves it); the face inside is iOS's 44×36.
                near("$what 입력 영역 폭", step.width, dp(48f))
                near("$what 입력 영역 높이", step.height, dp(48f))
                val face = box("comparison-step-face-$what")
                near("$what 폭", face.width, dp(44f))
                near("$what 높이", face.height, dp(36f))
                near("$what 외형 가로 가운데", face.center.x, step.center.x, 1f)
                near("$what 외형 세로 가운데", face.center.y, step.center.y, 1f)
            }
            val valueNode = tag("comparison-value")
            val shown = layout(valueNode)
            check("값 $value", shown.layoutInput.text.text == value)
            oneLine("값 $value", shown)
            val size = shown.layoutInput.style.fontSize.value
            check("값 $value 크기 $size", size in 22f * 0.8f - 0.01f..22f)
            check("값이 두 버튼 사이", valueNode.box().left >= minus.right - 0.5f && valueNode.box().right <= plus.left + 0.5f)
            val above = fields.operator == "gte"
            val symbol = layout(node(hasText(if (above) "△" else "▽") and hasAnyAncestor(hasTestTag("comparison-condition")), "조건 기호"))
            val word = layout(node(hasText(if (above) "이상" else "이하") and hasAnyAncestor(hasTestTag("comparison-condition")), "조건 글자"))
            check("조건 기호 20sp", symbol.layoutInput.style.fontSize.value == 20f)
            check("조건 글자 14sp SemiBold", word.layoutInput.style.fontSize.value == 14f &&
                word.layoutInput.style.fontWeight == FontWeight.SemiBold)
            check("조건 조작 하나", nodes(hasAnyAncestor(hasTestTag("comparison-condition")) and
                SemanticsMatcher.keyIsDefined(SemanticsActions.OnClick)).isEmpty() &&
                tag("comparison-condition").config.getOrNull(SemanticsActions.OnClick) != null)
            val repeat = layout(node(hasText("한번만") and hasAnyAncestor(hasTestTag("comparison-repeat")), "반복 값"))
            check("반복 값 17sp", repeat.layoutInput.style.fontSize.value == 17f)
        }
    }

    @Test fun C05_sheetBars() {
        val w = windows.first()
        var title: Rect? = null
        var cancel: Rect? = null
        var save: Rect? = null
        for ((pending, canSave) in listOf(false to true, false to false, true to true)) {
            show(Sheet(w, pending, canSave))
            val titleBox = box("comparison-title")
            // A button merges its label: found in the merged tree.
            val cancels = compose.onAllNodes(hasText("취소") and hasAnyAncestor(hasTestTag("comparison-editor")) and
                SemanticsMatcher.keyIsDefined(SemanticsActions.OnClick)).fetchSemanticsNodes()
            check("premise: 취소 하나 (${cancels.size})", cancels.size == 1)
            val cancelBox = cancels.single().box()
            val sheet = box("comparison-editor")
            near("제목 가운데 ($pending $canSave)", titleBox.center.x, sheet.center.x, dp(2f))
            title?.let { near("제목 자리 ($pending $canSave)", titleBox.top, it.top, 0.5f); near("제목 가로", titleBox.left, it.left, 0.5f) }
            cancel?.let { near("바 높이 ($pending $canSave)", cancelBox.height, it.height, 0.5f); near("취소 자리", cancelBox.top, it.top, 0.5f) }
            title = titleBox
            cancel = cancelBox
            if (pending) {
                check("진행 중 저장 노드 없음", nodes(hasTestTag("comparison-save")).isEmpty())
                val progress = node(SemanticsMatcher.keyIsDefined(SemanticsProperties.ProgressBarRangeInfo) and
                    hasAnyAncestor(hasTestTag("comparison-editor")), "진행").box()
                save?.let { near("진행이 저장 자리", progress.center.x, it.center.x, 1f); near("진행 세로", progress.center.y, it.center.y, 1f) }
            } else {
                val saveNode = tag("comparison-save")
                check("저장 사용 가능 = $canSave", (saveNode.config.getOrNull(SemanticsProperties.Disabled) == null) == canSave)
                save = saveNode.box()
            }
        }
        show(FreeSheet(w))
        val kind = COMPARISON_PREVIEW_SIGNED
        val titleLayout = layout(tag(comparisonPreviewTag(kind, "title")))
        check("무료 제목 17sp SemiBold", titleLayout.layoutInput.style.fontSize.value == 17f &&
            titleLayout.layoutInput.style.fontWeight == FontWeight.SemiBold)
        check("무료 닫기", texts(comparisonPreviewTag(kind, "close")) == listOf("닫기"))
        near("닫기와 제목 한 줄", box(comparisonPreviewTag(kind, "close")).center.y, box(comparisonPreviewTag(kind, "title")).center.y, 1f)
    }

    @Test fun C06_cellsSpeakAndTapsPick() {
        val items = fx.mapIndexed { i, code ->
            ComparisonGridItem(code to "usd-krw", i == 1, if (code == "sc") null else "${1400 + i}.0")
        }
        for (enabled in listOf(true, false)) {
            show(Grid(360f, items, 5, enabled))
            for (item in items) {
                val code = item.leg.first
                val cell = compose.onNode(hasTestTag("comparison-pick-$code")).fetchSemanticsNode().config
                val spoken = listOfNotNull(comparisonName(code), item.caption).joinToString(", ")
                check("$code 낭독 ${cell.getOrNull(SemanticsProperties.ContentDescription)}",
                    cell.getOrNull(SemanticsProperties.ContentDescription) == listOf(spoken))
                check("$code 선택 상태", cell.getOrNull(SemanticsProperties.Selected) == item.selected)
                check("$code 사용 가능 = $enabled", cell.contains(SemanticsProperties.Disabled) == !enabled)
                val lines = nodes(hasAnyAncestor(hasTestTag("comparison-caption-$code")))
                    .filter { it.config.contains(SemanticsProperties.Text) }
                check("premise: $code 캡션 ${lines.size}줄", lines.size == if (item.caption == null) 1 else 2)
                for (line in lines) check("$code 캡션 줄 낭독 숨김",
                    line.config.contains(SemanticsProperties.HideFromAccessibility))
                for (target in listOf("comparison-pick-$code", "comparison-caption-$code")) {
                    picks.clear()
                    compose.onNode(hasTestTag(target), useUnmergedTree = true).performClick()
                    compose.waitForIdle()
                    check("$target 누름 → $picks", picks == if (enabled) listOf(item.leg) else emptyList())
                }
            }
        }
    }
}
