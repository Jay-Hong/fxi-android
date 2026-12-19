package com.jay.fxi.ui.alert

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jay.fxi.data.remote.dto.RepeatIntervalChange
import com.jay.fxi.domain.model.AlertCondition
import com.jay.fxi.domain.model.Exchange
import com.jay.fxi.domain.model.SourceAlertSetting
import com.jay.fxi.ui.theme.Background
import com.jay.fxi.ui.theme.CardBackground
import com.jay.fxi.ui.theme.Primary
import com.jay.fxi.ui.theme.PrimaryText
import com.jay.fxi.ui.theme.SecondaryText
import com.jay.fxi.ui.theme.StatusConnecting
import com.jay.fxi.ui.theme.StatusError

internal object SourceAlertEditorSheetTags {
    const val SHEET = "source-alert-editor-sheet"
    const val CANCEL = "source-alert-editor-cancel"
    const val SAVE = "source-alert-editor-save"
    const val TITLE = "source-alert-editor-title"
    fun source(code: String) = "source-alert-editor-source-$code"
    const val THRESHOLD = "source-alert-editor-threshold"
    const val CONDITION = "source-alert-editor-condition"
    const val CURRENT_RATE = "source-alert-editor-current-rate"
    const val RANGE = "source-alert-editor-range"
    const val HINT = "source-alert-editor-hint"
    const val HEADER = "source-alert-editor-header"
    const val REPEAT_BUTTON = "source-alert-editor-repeat-button"
    const val BANNER_REPEAT = "source-alert-editor-banner-repeat"
    fun repeatOption(i: Int) = "source-alert-editor-repeat-option-$i"
    const val REPEAT_KEEP = "source-alert-editor-repeat-keep"
    const val REMAINING = "source-alert-editor-remaining"
    const val SAVING = "source-alert-editor-saving"
    const val ERROR_DIALOG = "source-alert-editor-error-dialog"
    const val ERROR_CONFIRM = "source-alert-editor-error-confirm"
}

/**
 * S8-5b: one editor object, one draft. The sheet reads no owner, repository, store or permission helper; it draws the holder's
 * [input], shows the pure editor's check of it against [quotes] and [existing], and hands typing to [onInput], an exchange
 * pick to [onPick] (the holder refills from the live quotes) and a save to [onSubmit].
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SourceAlertEditorSheet(
    mode: SourceAlertEditorMode,
    sources: List<String>,
    asset: String,
    quotes: Map<String, Double>,
    existing: List<SourceAlertSetting>,
    saving: Boolean,
    errorMessage: String?,
    remaining: Int?,
    addEnabled: Boolean,
    input: SourceAlertEditorInput,
    onInput: (SourceAlertEditorInput) -> Unit,
    onPick: (String) -> Unit,
    onSubmit: () -> Unit,
    onErrorDismiss: () -> Unit,
    onDismiss: () -> Unit,
    scope: SourceAlertTabScope = SourceAlertTabScope.TETHER
) {
    // Later quotes recheck the input but never rewrite it.
    val check = SourceAlertEditor.check(mode, input, sources, asset, quotes, existing, scope.digits)
    val canSave = check.canSave && !saving && (mode != SourceAlertEditorMode.Add || addEnabled)
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        modifier = Modifier.testTag(SourceAlertEditorSheetTags.SHEET),
        containerColor = Background,
        dragHandle = { SourceSheetHandle() }
    ) {
        Box(modifier = Modifier.fillMaxWidth().fillMaxHeight(0.9f)) {
            Column(modifier = Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    TextButton(onClick = onDismiss, modifier = Modifier.testTag(SourceAlertEditorSheetTags.CANCEL)) {
                        Text(SourceAlertEditor.Copy.CANCEL, color = SecondaryText)
                    }
                    // The free sheet's title without its "(미리보기)" (테더 알림 추가, 달러선물 알림 수정), on one line centred
                    // between 취소 and 저장 — two text buttons of one width, so on the bar as the free sheet centres it.
                    Text(
                        text = scope.headerNoun + " " +
                            if (mode == SourceAlertEditorMode.Add) SourceAlertEditor.Copy.ADD_TITLE else SourceAlertEditor.Copy.EDIT_TITLE,
                        modifier = Modifier.weight(1f).testTag(SourceAlertEditorSheetTags.TITLE),
                        color = PrimaryText,
                        fontSize = 17.sp,
                        fontWeight = FontWeight.SemiBold,
                        textAlign = TextAlign.Center,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    TextButton(
                        onClick = { if (canSave) onSubmit() },
                        enabled = canSave,
                        modifier = Modifier.testTag(SourceAlertEditorSheetTags.SAVE)
                    ) {
                        Text(
                            SourceAlertEditor.Copy.SAVE,
                            color = if (canSave) Primary else SecondaryText.copy(alpha = 0.5f),
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }
                SourceAlertEditorFields(
                    mode = mode,
                    sources = sources,
                    quotes = quotes,
                    input = input,
                    check = check,
                    enabled = !saving,
                    remaining = remaining.takeIf { mode == SourceAlertEditorMode.Add },
                    onInput = { if (!saving) onInput(it) },
                    onPick = { if (!saving) onPick(it) },
                    modifier = Modifier.weight(1f),
                    scope = scope
                )
            }
            if (saving) SourceSavingOverlay()
        }
    }

    if (errorMessage != null) {
        AlertDialog(
            onDismissRequest = onErrorDismiss,
            modifier = Modifier.testTag(SourceAlertEditorSheetTags.ERROR_DIALOG),
            title = { Text(SourceAlertEditor.Copy.ERROR_TITLE) },
            text = { Text(errorMessage) },
            confirmButton = {
                TextButton(onClick = onErrorDismiss, modifier = Modifier.testTag(SourceAlertEditorSheetTags.ERROR_CONFIRM)) {
                    Text(SourceAlertEditor.Copy.OK)
                }
            }
        )
    }
}

@Composable
private fun SourceAlertEditorFields(
    mode: SourceAlertEditorMode,
    sources: List<String>,
    quotes: Map<String, Double>,
    input: SourceAlertEditorInput,
    check: SourceAlertEditorCheck,
    enabled: Boolean,
    remaining: Int?,
    onInput: (SourceAlertEditorInput) -> Unit,
    onPick: (String) -> Unit,
    modifier: Modifier = Modifier,
    scope: SourceAlertTabScope = SourceAlertTabScope.TETHER
) {
    var menu by remember { mutableStateOf(false) }
    // K3: a single-source tab (the 달러선물) shows its fixed name and no picker, as iOS does for one source.
    val name = scope.fixedSourceLabel ?: Exchange.fromCode(input.source)?.displayName ?: input.source
    val digits = scope.digits
    Column(
        modifier = modifier.verticalScroll(rememberScrollState()).padding(vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(SOURCE_ALERT_SECTION_SPACING.dp)
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            SourceAlertHeader(name, SourceAlertEditorSheetTags.HEADER, scope.headerNoun, scope.pairCode)
            if (scope.fixedSourceLabel == null) {
                SourceAlertGrid(
                    cells = sources.map { code ->
                        SourceAlertCell(code, Exchange.fromCode(code)?.displayName ?: code, code == input.source,
                            SourceAlertEditorSheetTags.source(code)) { onPick(code) }
                    },
                    enabled = enabled
                )
            }
        }
        SourceAlertThresholdSection(
            text = input.thresholdText,
            // The free sheet's colour: what is wrong is said under the field, not by tinting the number.
            textColor = PrimaryText,
            textTag = SourceAlertEditorSheetTags.THRESHOLD,
            enabled = enabled,
            range = check.range,
            current = { SourceAlertEditor.stepValue(input.thresholdText, digits) ?: check.quote ?: 0.0 },
            onStep = { value -> if (enabled) onInput(input.copy(thresholdText = SourceAlertEditor.formatThreshold(value, digits))) },
            onText = { onInput(input.copy(thresholdText = it)) },
            condition = input.condition,
            conditionTag = SourceAlertEditorSheetTags.CONDITION,
            onToggleCondition = {
                onInput(input.copy(condition = if (input.condition == AlertCondition.ABOVE) AlertCondition.BELOW else AlertCondition.ABOVE))
            },
            helpers = listOfNotNull(
                SourceAlertHelperLine(
                    check.quote?.let { "현재 $name 시세: ${SourceAlertEditor.formatThreshold(it, digits)}원" } ?: "현재 시세를 확인할 수 없습니다",
                    SecondaryText,
                    SourceAlertEditorSheetTags.CURRENT_RATE
                ),
                check.range?.let { range ->
                    SourceAlertHelperLine(
                        "설정 가능: ${SourceAlertEditor.formatThreshold(range.start)} ~ ${SourceAlertEditor.formatThreshold(range.endInclusive)}원",
                        if (check.outOfRange) StatusConnecting else SecondaryText,
                        SourceAlertEditorSheetTags.RANGE
                    )
                },
                SourceAlertEditor.hint(check)?.let { hint ->
                    SourceAlertHelperLine(hint, if (hint == SourceAlertEditor.Copy.PRICE_KEPT) SecondaryText else StatusError,
                        SourceAlertEditorSheetTags.HINT)
                }
            ),
            stepPolicy = scope.stepPolicy
        )
        val texts = SourceAlertEditor.repeatTexts(mode, input.repeat)
        // An unregistered original interval keeps its own choice, so another choice can be undone.
        val unregistered = (mode as? SourceAlertEditorMode.Edit)?.setting?.repeatIntervalSec?.let { seconds ->
            com.jay.fxi.domain.model.RepeatInterval.from(seconds) == null
        } == true
        val keptUnregistered = unregistered && input.repeat == RepeatIntervalChange.Keep
        val selectedSeconds = when (val repeat = input.repeat) {
            RepeatIntervalChange.Keep -> (mode as? SourceAlertEditorMode.Edit)?.setting?.repeatIntervalSec
            RepeatIntervalChange.Once -> null
            is RepeatIntervalChange.Every -> repeat.interval.seconds
        }
        val items = buildList {
            if (unregistered) {
                add(SourceAlertRepeatItem("기존 반복 간격 유지", keptUnregistered, SourceAlertEditorSheetTags.REPEAT_KEEP) {
                    menu = false
                    if (enabled) onInput(input.copy(repeat = RepeatIntervalChange.Keep))
                })
            }
            SourceAlertEditor.REPEAT_CHOICES.forEachIndexed { i, interval ->
                val change = interval?.let { RepeatIntervalChange.Every(it) } ?: RepeatIntervalChange.Once
                add(SourceAlertRepeatItem(interval?.label ?: "한번만", !keptUnregistered && selectedSeconds == interval?.seconds,
                    SourceAlertEditorSheetTags.repeatOption(i)) {
                    menu = false
                    if (enabled) onInput(input.copy(repeat = change))
                })
            }
        }
        SourceAlertRepeatCard(
            description = texts.description,
            label = texts.label,
            buttonTag = SourceAlertEditorSheetTags.REPEAT_BUTTON,
            items = items,
            expanded = menu,
            enabled = enabled,
            onExpand = { menu = true },
            onDismiss = { menu = false }
        )
        SourceAlertInfoBanner(
            repeatLine = texts.banner,
            repeatTag = SourceAlertEditorSheetTags.BANNER_REPEAT,
            repeats = texts.repeats,
            remaining = remaining,
            remainingTag = SourceAlertEditorSheetTags.REMAINING,
            scopeLine = scope.scopeLine
        )
    }
}

@Composable
private fun SourceSheetHandle() {
    Box(Modifier.padding(vertical = 8.dp).width(36.dp).height(4.dp).clip(RoundedCornerShape(2.dp)).background(SecondaryText.copy(alpha = 0.4f)))
}

@Composable
private fun SourceSavingOverlay() {
    Box(
        modifier = Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.4f)).testTag(SourceAlertEditorSheetTags.SAVING),
        contentAlignment = Alignment.Center
    ) {
        Column(
            modifier = Modifier.clip(RoundedCornerShape(16.dp)).background(CardBackground).padding(32.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            CircularProgressIndicator(Modifier.size(32.dp), color = PrimaryText, strokeWidth = 3.dp)
            Text(SourceAlertEditor.Copy.SAVING, color = PrimaryText, fontSize = 14.sp)
        }
    }
}
