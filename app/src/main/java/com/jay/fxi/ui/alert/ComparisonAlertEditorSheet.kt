package com.jay.fxi.ui.alert

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material.icons.filled.SwapHoriz
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jay.fxi.domain.model.RepeatInterval
import com.jay.fxi.ui.components.OneLineFitText
import com.jay.fxi.ui.components.oneLineHeight
import com.jay.fxi.ui.theme.*
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

internal const val comparisonPartialFailure = "새 알림은 생성됐습니다. 기존 알림을 삭제하지 못했습니다. 목록에서 기존 알림을 직접 삭제해 주세요."

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ComparisonAlertEditorSheet(fields: ComparisonFields, quotes: ComparisonQuotes, pending: Boolean,
    canSave: Boolean, message: String?, change: ((ComparisonFields, ComparisonQuotes) -> ComparisonFields) -> Unit,
    save: () -> Unit, dismiss: () -> Unit, remaining: Int? = null) {
    ModalBottomSheet(onDismissRequest = dismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = Background,
        dragHandle = { BankAlertSheetDragHandle() }, modifier = Modifier.testTag("comparison-editor")) {
        // The free sheet's height (`FreeComparisonAlertPreviewSheet`): nine tenths of the window, the body scrolling under the bar.
        Column(Modifier.fillMaxWidth().fillMaxHeight(0.9f).padding(horizontal = 16.dp)) {
            // S10-29: the bar of the bank and tether editors (`AlertAddSheet`, `SourceAlertEditorSheet`). While a save runs the
            // progress replaces the save button, as iOS's does; the button keeps its room, unseen and unheard, so the title
            // does not move.
            Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween, Alignment.CenterVertically) {
                TextButton(onClick = dismiss) { Text("취소", color = SecondaryText) }
                // One line centred between 취소 and 저장 — two text buttons of one width, so on the bar as the free sheet centres it.
                // The free sheet's title less its preview suffix: "… 추가" for a new alert; the rules' title stays the edit one.
                Text(if (fields.editing) fields.title else "${fields.title} 추가", Modifier.weight(1f).testTag("comparison-title"), color = PrimaryText, fontSize = 17.sp,
                    fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Box(contentAlignment = Alignment.Center) {
                    TextButton(onClick = save, enabled = canSave && !pending,
                        modifier = if (pending) Modifier.alpha(0f).clearAndSetSemantics {} else Modifier.testTag("comparison-save")) {
                        Text("저장", color = if (canSave) Primary else SecondaryText.copy(alpha = 0.5f), fontWeight = FontWeight.SemiBold)
                    }
                    if (pending) CircularProgressIndicator(Modifier.size(24.dp))
                }
            }
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(top = 12.dp, bottom = 24.dp)) {
                ComparisonAlertEditorFields(fields, quotes, !pending, change, message, remaining)
            }
        }
    }
}

/** Between the editor's sections (iOS `AlertPreviewScroll`'s spacing). */
internal const val COMPARISON_SECTION_SPACING = 24

@Composable
internal fun ComparisonAlertEditorFields(fields: ComparisonFields, quotes: ComparisonQuotes, enabled: Boolean,
    change: ((ComparisonFields, ComparisonQuotes) -> ComparisonFields) -> Unit, message: String? = null,
    /** A premium add's alerts left, for the banner (shown at three or fewer); null in an edit and in the free preview. */
    remaining: Int? = null) {
    var wideOpen by remember { mutableStateOf(false) }
    var repeatOpen by remember { mutableStateOf(false) }
    val duplicate = message == comparisonDuplicate
    val headlineStyle = LocalTextStyle.current.copy(
        color = if (duplicate) StatusConnecting else PrimaryText,
        // S10-31: 14sp, iOS's 15pt subheadline at the same physical size.
        fontSize = 14.sp, fontWeight = FontWeight.Medium, fontFamily = FontFamily.Default, lineHeight = 19.sp
    )
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    val signed = fields.signed
    val headlineMinHeight = remember(signed, headlineStyle, measurer, density) {
        // minLines uses Latin metrics, which can be shorter than two lines of Hangul.
        if (signed) with(density) { measurer.measure("가\n가", headlineStyle).size.height.toDp() } else 0.dp
    }
    // S10-29: iOS's sections, 24dp apart — the summary, an error, the pickers (kimchi: base, then counter), the current gap,
    // the threshold with its own lines, the repeat card. A section's own lines keep their own gaps.
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(COMPARISON_SECTION_SPACING.dp)) {
        Text(if (duplicate) comparisonDuplicate else fields.headline(),
            Modifier.fillMaxWidth().heightIn(min = headlineMinHeight).testTag("comparison-headline"),
            style = headlineStyle, color = headlineStyle.color, minLines = if (signed) 2 else 1)
        if (message != null && !duplicate) {
            Text(message, Modifier.testTag("comparison-message"), color = StatusError, fontSize = 12.sp, lineHeight = 16.sp,
                letterSpacing = 0.sp, fontWeight = FontWeight.Normal, fontFamily = FontFamily.Default)
        }
        for (right in if (signed) listOf(false, true) else listOf(false)) {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (signed) ComparisonSectionLabel(if (right) "비교" else "기준")
                ComparisonSourceGrid(
                    fields.candidates(right).map {
                        ComparisonGridItem(it, it in fields.selection, fields.caption(it, quotes), fields.name(it))
                    },
                    // iOS: the kimchi base fills one row; the FX nine wrap 5+4 and the kimchi counter's three sit in five columns.
                    columnsBasis = if (signed && !right) null else 5,
                    enabled = enabled,
                    onPick = { leg -> change { state, live -> state.select(leg, right, live) } },
                    modifier = Modifier.testTag(if (right) "comparison-right" else "comparison-left")
                )
            }
        }
        ComparisonCurrent(fields, quotes)
        Column(verticalArrangement = Arrangement.spacedBy(if (signed) 10.dp else 8.dp)) {
            Row(Modifier.fillMaxWidth().testTag("comparison-heading-row"), verticalAlignment = Alignment.CenterVertically) {
                ComparisonSectionLabel(fields.heading)
                if (signed) {
                    if (fields.wide) Text("넓은 범위 ±1000", Modifier.padding(start = 6.dp)
                        .background(Primary.copy(alpha = 0.12f), RoundedCornerShape(4.dp)).padding(horizontal = 6.dp, vertical = 1.dp),
                        color = Primary, fontSize = 11.sp, lineHeight = 13.sp, letterSpacing = 0.sp, fontWeight = FontWeight.Normal,
                        fontFamily = FontFamily.Default)
                    Spacer(Modifier.weight(1f))
                    Box {
                        Box(Modifier.size(32.dp).testTag("comparison-wide").clip(RoundedCornerShape(8.dp))
                            .clickable(enabled = enabled, role = Role.Button) { wideOpen = true },
                            contentAlignment = Alignment.Center) {
                            Text("⋮", color = SecondaryText, fontSize = 16.sp, lineHeight = 20.sp, letterSpacing = 0.sp,
                                fontWeight = FontWeight.SemiBold, fontFamily = FontFamily.Default)
                        }
                        DropdownMenu(expanded = wideOpen && enabled, onDismissRequest = { wideOpen = false }) {
                            DropdownMenuItem(text = { Text(if (fields.wide) "넓은 범위 사용 중 (±1000)" else "넓은 범위 설정") },
                                enabled = !fields.wide, onClick = {
                                    wideOpen = false
                                    change { state, live -> state.widen(live) }
                                })
                        }
                    }
                }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically) {
                // S10-31: the bank and tether box's height (`ThresholdStepperBox`). The 48dp touch squares keep 2dp above and
                // below, and 8dp at the sides puts their 44dp faces 10dp in, where the other editors' buttons sit.
                Row(Modifier.weight(1f).height(ALERT_THRESHOLD_ROW_HEIGHT).testTag("comparison-input-box")
                    .background(InputBackground, RoundedCornerShape(12.dp)).padding(horizontal = 8.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    // A widening during a hold changes the grid and the range together (only widening changes either), and a
                    // press's engine was made for the old ones: the press ends with them.
                    key(fields.stepPolicy) { ComparisonStepButton("−", enabled, -1, change) }
                    val inputColor = when (fields.thresholdTone(fields.threshold)) {
                        ComparisonTone.Up -> StatusOnline
                        ComparisonTone.Down -> StatusError
                        ComparisonTone.Neutral -> PrimaryText
                    }
                    // S10-29: shrinks to 0.8 before a sign or a last digit would be cut on a narrow phone (`+1000` at 320dp).
                    OneLineFitText(fields.fieldText, LocalTextStyle.current.merge(TextStyle(color = inputColor, fontSize = 22.sp,
                        letterSpacing = 0.sp, fontWeight = FontWeight.SemiBold, fontFamily = FontFamily.Monospace)),
                        modifier = Modifier.weight(1f), textModifier = Modifier.testTag("comparison-value"),
                        contentAlignment = Alignment.Center)
                    key(fields.stepPolicy) { ComparisonStepButton("＋", enabled, 1, change) }
                }
                ComparisonConditionButton(fields, enabled, change)
            }
            fields.exactText?.let {
                Text(it, color = SecondaryText, fontSize = 12.sp, lineHeight = 16.sp, letterSpacing = 0.sp,
                    fontFamily = FontFamily.Default)
            }
            if (fields.wide) Text("비정상 급등락 감지용 넓은 범위(±1000)입니다. 시트를 닫으면 기본(±100)으로 돌아갑니다.",
                color = SecondaryText, fontSize = 11.sp, lineHeight = 14.sp, letterSpacing = 0.sp, fontWeight = FontWeight.Normal,
                fontFamily = FontFamily.Default)
        }
        // S10-31: the tether editor's repeat card and note (`SourceAlertRepeatCard`, `SourceAlertInfoBanner`), so the four
        // editors read alike: "반복 발송" with the line for the pick, and under it the repeat, what fires, and the alerts left.
        val options = listOf("한번만") + RepeatInterval.entries.map { it.label }
        val unknown = fields.repeatLabel !in options
        val labels = if (unknown) options + fields.repeatLabel else options
        Box(Modifier.fillMaxWidth().testTag("comparison-repeat-card")) {
            SourceAlertRepeatCard(
                description = fields.repeatDescription,
                label = fields.repeatLabel,
                buttonTag = "comparison-repeat",
                items = labels.mapIndexed { index, option ->
                    SourceAlertRepeatItem(option, fields.repeatLabel == option, "comparison-repeat-item-$index", onSelect = {
                        repeatOpen = false
                        change { state, _ -> state.copy(repeatSeconds = RepeatInterval.entries.getOrNull(index - 1)?.seconds) }
                    }, enabled = index < options.size)
                },
                expanded = repeatOpen,
                enabled = enabled,
                onExpand = { repeatOpen = true },
                onDismiss = { repeatOpen = false },
                modifier = Modifier.testTag("comparison-repeat-row")
            )
        }
        SourceAlertInfoBanner(
            repeatLine = fields.repeatBanner,
            repeatTag = "comparison-banner-repeat",
            repeats = fields.repeats,
            remaining = remaining,
            remainingTag = "comparison-remaining",
            scopeLine = fields.bannerScope,
            scopeGlyph = if (fields.signed) Icons.Default.Remove else Icons.Default.SwapHoriz,
            modifier = Modifier.testTag("comparison-banner")
        )
    }
}

/** A section's own label: the kimchi pickers' 기준/비교 and the threshold's heading (iOS `.subheadline` medium, secondary). */
@Composable
private fun ComparisonSectionLabel(text: String) {
    Text(text, color = SecondaryText, fontSize = 15.sp, lineHeight = 20.sp, letterSpacing = 0.sp, fontWeight = FontWeight.Medium,
        fontFamily = FontFamily.Default)
}

/**
 * △/▽ in the large symbol size and 이상/이하 beside it (iOS `conditionToggleButton`: `.title2` and semibold `.subheadline`,
 * 4 apart); one control, one click. An operator it does not know keeps the single line `조건 선택`.
 */
@Composable
private fun ComparisonConditionButton(fields: ComparisonFields, enabled: Boolean,
    change: ((ComparisonFields, ComparisonQuotes) -> ComparisonFields) -> Unit) {
    val condition = fields.conditionLabel
    val color = when (condition) {
        ComparisonCondition.Above -> PositiveColor
        ComparisonCondition.Below -> NegativeColor
        ComparisonCondition.Unknown -> SecondaryText
    }
    Row(Modifier.height(ALERT_THRESHOLD_ROW_HEIGHT).clip(RoundedCornerShape(12.dp)).background(color.copy(alpha = 0.15f))
        .border(2.dp, color, RoundedCornerShape(12.dp)).testTag("comparison-condition")
        .clickable(enabled = enabled, role = Role.Button) {
            change { state, live -> state.condition(nextOperator(state.operator), live) }
        }.padding(horizontal = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
        // S10-31: the tether button's sizes (`SourceAlertThresholdSection`).
        val word = TextStyle(color = color, fontSize = 14.sp, lineHeight = 18.sp, letterSpacing = 0.sp,
            fontWeight = FontWeight.SemiBold, fontFamily = FontFamily.Default)
        when (condition) {
            ComparisonCondition.Unknown -> Text(condition.label, style = LocalTextStyle.current.merge(word))
            else -> {
                val (symbol, text) = condition.label.split(" ", limit = 2)
                Text(symbol, style = LocalTextStyle.current.merge(word.copy(fontSize = 20.sp, lineHeight = 24.sp,
                    fontWeight = FontWeight.Normal)))
                Text(text, style = LocalTextStyle.current.merge(word))
            }
        }
    }
}

@Composable
private fun ComparisonCurrent(fields: ComparisonFields, quotes: ComparisonQuotes) {
    val lines = fields.current(quotes)
    // S10-29: oneLineHeight sets the amount line to 19sp. The outer semantics makes Compose use that line box for the
    // amount node's bounds. The kimchi percent is 11sp with a 15sp line height. The empty row reserves 19sp for comparison
    // and 19sp plus 15sp for kimchi, keeping the next section in place as quotes come and go (iOS reserves 20 and 34).
    val reserve = with(LocalDensity.current) { (19.sp.roundToPx() + if (fields.signed) 15.sp.roundToPx() else 0).toDp() }
    Row(Modifier.fillMaxWidth().testTag("comparison-current").heightIn(min = reserve),
        horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
        val diff = fields.difference(quotes)
        if (diff != null) {
            val amountColor = if (fields.currentTone(diff) == ComparisonTone.Down) StatusError else StatusOnline
            Text(lines[0], color = SecondaryText, fontSize = 12.sp, lineHeight = 16.sp, letterSpacing = 0.sp,
                fontWeight = FontWeight.Normal, fontFamily = FontFamily.Default)
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(lines[1], Modifier.semantics {}.oneLineHeight(19.sp), color = amountColor, fontSize = 15.sp,
                    fontWeight = FontWeight.Bold, fontFamily = FontFamily.Default,
                    style = TextStyle(fontFeatureSettings = "tnum", lineHeight = 19.sp))
                if (fields.signed) Text(lines[2], color = amountColor.copy(alpha = 0.65f), fontSize = 11.sp,
                    fontWeight = FontWeight.Normal, fontFamily = FontFamily.Default,
                    style = TextStyle(fontFeatureSettings = "tnum", lineHeight = 15.sp))
            }
        }
    }
}

/**
 * A kimchi or comparison −/＋. Polish r2 U6: a tap is [ComparisonFields.step]; a press held [COMPARISON_HOLD_START_MS] runs
 * [ComparisonFields.holdStep] on one [ComparisonFields.stepEngine] until the finger lifts or leaves the button, as iOS
 * `PrecisionHoldStepperButton` does — a decimal moves 0.1 to the whole won, pauses there, then moves 1원 at shortening
 * intervals. The gesture is kept: the down is taken in the initial pass so the sheet never scrolls under it, leaving the
 * button stops the hold at once, and a hold adds no tap.
 */
@Composable
private fun ComparisonStepButton(label: String, enabled: Boolean, direction: Int,
    change: ((ComparisonFields, ComparisonQuotes) -> ComparisonFields) -> Unit) {
    val apply by rememberUpdatedState(change)
    val tap = { apply { state, _ -> state.step(direction) } }
    // S10-29: the face is iOS `PrecisionHoldStepperButton`'s and the bank and tether steppers' (44×36, r8), drawn in the middle
    // of the 48dp square that takes the touch — a held finger keeps the room it had to drift before the hold stops.
    Box(Modifier.size(48.dp).testTag("comparison-step-$label").semantics {
        contentDescription = label
        role = Role.Button
        if (enabled) onClick { tap(); true } else disabled()
    }.pointerInput(enabled) {
        if (enabled) coroutineScope {
            val gestureScope = this
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = true, pass = PointerEventPass.Initial)
                down.consume()
                var held = false
                val repeat = gestureScope.launch {
                    delay(COMPARISON_HOLD_START_MS)
                    held = true
                    var engine: ThresholdStepEngine? = null
                    while (true) {
                        // The owner applies a change at once or not at all (a closing or replaced sheet): no tick, no hold.
                        var wait: Long? = null
                        apply { state, _ ->
                            val ticker = engine ?: state.stepEngine().also { engine = it }
                            val (next, delayMs) = state.holdStep(ticker, direction)
                            wait = delayMs
                            next
                        }
                        delay(maxOf(wait ?: break, 1L))
                    }
                }
                var inside = true
                try {
                    do {
                        val event = awaitPointerEvent(PointerEventPass.Initial)
                        val pointer = event.changes.firstOrNull { it.id == down.id } ?: break
                        val pos = pointer.position
                        if (pos.x < 0 || pos.y < 0 || pos.x >= size.width || pos.y >= size.height || pointer.isConsumed) {
                            inside = false
                            repeat.cancel()
                        }
                        pointer.consume()
                        if (!pointer.pressed) {
                            if (inside && !held) tap()
                            break
                        }
                    } while (true)
                } finally {
                    repeat.cancel()
                }
            }
        }
    }, contentAlignment = Alignment.Center) {
        Box(Modifier.size(width = 44.dp, height = 36.dp).clip(RoundedCornerShape(8.dp)).background(Primary.copy(alpha = 0.12f))
            .testTag("comparison-step-face-$label"), contentAlignment = Alignment.Center) {
            // S10-31: the bank and tether buttons' 18dp marks (`ThresholdStepButton`); the parent keeps the label as its description.
            Icon(if (direction > 0) Icons.Default.Add else Icons.Default.Remove, contentDescription = null,
                tint = if (enabled) Primary else Primary.copy(alpha = 0.4f), modifier = Modifier.size(18.dp))
        }
    }
}

/** A hold begins after this long down (iOS `minimumPressDuration` 0.16, the bank and tether steppers' start). */
private const val COMPARISON_HOLD_START_MS = 160L
