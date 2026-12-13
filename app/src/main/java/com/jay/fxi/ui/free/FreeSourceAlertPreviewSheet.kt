package com.jay.fxi.ui.free

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SheetState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jay.fxi.data.alerts.SourceAlertRowPolicy
import com.jay.fxi.data.remote.dto.RepeatIntervalChange
import com.jay.fxi.domain.model.AlertCondition
import com.jay.fxi.domain.model.Exchange
import com.jay.fxi.domain.model.RepeatInterval
import com.jay.fxi.ui.alert.SourceAlertDraftRules
import com.jay.fxi.ui.alert.SourceAlertEditorInput
import com.jay.fxi.ui.alert.SOURCE_ALERT_SECTION_SPACING
import com.jay.fxi.ui.alert.SourceAlertCell
import com.jay.fxi.ui.alert.SourceAlertGrid
import com.jay.fxi.ui.alert.SourceAlertHeader
import com.jay.fxi.ui.alert.SourceAlertHelperLine
import com.jay.fxi.ui.alert.SourceAlertInfoBanner
import com.jay.fxi.ui.alert.SourceAlertRepeatCard
import com.jay.fxi.ui.alert.SourceAlertRepeatItem
import com.jay.fxi.ui.alert.SourceAlertThresholdSection
import com.jay.fxi.ui.components.SubscribeCTA
import com.jay.fxi.ui.theme.Background
import com.jay.fxi.ui.theme.PrimaryText
import com.jay.fxi.ui.theme.SecondaryText

internal object FreeSourcePreviewTags {
    const val SECTION = "free-source-preview-section"
    const val TOGGLE = "free-source-preview-toggle"
    const val OPEN = "free-source-preview-open"
    const val BADGE = "free-source-preview-badge"
    const val SHEET = "free-source-preview-sheet"
    const val TITLE = "free-source-preview-title"
    const val CLOSE = "free-source-preview-close"
    const val QUOTE = "free-source-preview-quote"
    const val RANGE = "free-source-preview-range"
    const val THRESHOLD = "free-source-preview-threshold"
    const val CONDITION = "free-source-preview-condition"
    const val REPEAT_ONCE = "free-source-preview-repeat-once"
    const val HEADER = "free-source-preview-header"
    const val REPEAT_BUTTON = "free-source-preview-repeat-button"
    const val BANNER_REPEAT = "free-source-preview-banner-repeat"
    fun source(code: String) = "free-source-preview-source-$code"
    fun repeat(seconds: Int) = "free-source-preview-repeat-$seconds"
}

/**
 * S8-7 (D26 for 테더, `R4c/S8/s8_7_contract.codex.r2.md` §2·§3): the free tether alert preview. The premium add editor's
 * fields over the quotes it opened with — the five exchanges of the row policy, the current quote and range as information,
 * the price, the condition, the repeat and its description — and in place of a save, only [SubscribeCTA]. No save, no saving
 * state, no range warning or error colour, no duplicate or remaining count, no remembered exchange; it starts nothing: hiding,
 * finishing and the paywall belong to the host that owns [sheetState]. [enabled] is false while the host is closing it.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun FreeSourceAlertPreviewSheet(
    sheetState: SheetState,
    quotes: Map<String, Double>,
    input: SourceAlertEditorInput,
    enabled: Boolean,
    onInput: (SourceAlertEditorInput) -> Unit,
    onClose: () -> Unit,
    onSubscribe: () -> Unit
) {
    val sources = SourceAlertRowPolicy.EXCHANGES.sources(SourceAlertRowPolicy.SETTINGS_ASSET)
    val quote = SourceAlertDraftRules.usableQuote(quotes[input.source])
    val range = SourceAlertDraftRules.range(quote)
    val name = Exchange.fromCode(input.source)?.displayName ?: input.source
    var menu by remember { mutableStateOf(false) }
    ModalBottomSheet(
        onDismissRequest = onClose,
        sheetState = sheetState,
        modifier = Modifier.testTag(FreeSourcePreviewTags.SHEET),
        containerColor = Background,
        dragHandle = { PreviewSheetHandle() }
    ) {
        Column(modifier = Modifier.fillMaxWidth().fillMaxHeight(0.9f).padding(horizontal = 16.dp)) {
            Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = onClose, modifier = Modifier.testTag(FreeSourcePreviewTags.CLOSE)) {
                    Text("닫기", color = SecondaryText)
                }
                Text(
                    text = "테더 알림 추가 (미리보기)",
                    modifier = Modifier.weight(1f).testTag(FreeSourcePreviewTags.TITLE),
                    color = PrimaryText,
                    fontSize = 17.sp,
                    fontWeight = FontWeight.SemiBold
                )
            }
            Column(
                modifier = Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(SOURCE_ALERT_SECTION_SPACING.dp)
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    SourceAlertHeader(name, FreeSourcePreviewTags.HEADER)
                    SourceAlertGrid(
                        cells = sources.map { code ->
                            SourceAlertCell(code, Exchange.fromCode(code)?.displayName ?: code, code == input.source,
                                FreeSourcePreviewTags.source(code)) { onInput(SourceAlertDraftRules.pick(input, code, quotes)) }
                        },
                        enabled = enabled
                    )
                }
                SourceAlertThresholdSection(
                    text = input.thresholdText,
                    textColor = PrimaryText,
                    textTag = FreeSourcePreviewTags.THRESHOLD,
                    enabled = enabled,
                    range = range,
                    current = { SourceAlertDraftRules.normalize(input.thresholdText, allowZero = true) ?: quote ?: 0.0 },
                    onStep = { value -> if (enabled) onInput(input.copy(thresholdText = SourceAlertDraftRules.formatThreshold(value))) },
                    onText = { onInput(input.copy(thresholdText = it)) },
                    condition = input.condition,
                    conditionTag = FreeSourcePreviewTags.CONDITION,
                    onToggleCondition = {
                        onInput(input.copy(condition = if (input.condition == AlertCondition.ABOVE) AlertCondition.BELOW else AlertCondition.ABOVE))
                    },
                    helpers = listOfNotNull(
                        SourceAlertHelperLine(
                            quote?.let { "현재 $name 시세: ${SourceAlertDraftRules.formatThreshold(it)}원" } ?: "현재 시세를 확인할 수 없습니다",
                            SecondaryText,
                            FreeSourcePreviewTags.QUOTE
                        ),
                        range?.let {
                            SourceAlertHelperLine(
                                "설정 가능: ${SourceAlertDraftRules.formatThreshold(it.start)} ~ ${SourceAlertDraftRules.formatThreshold(it.endInclusive)}원",
                                SecondaryText,
                                FreeSourcePreviewTags.RANGE
                            )
                        }
                    )
                )
                val chosen = (input.repeat as? RepeatIntervalChange.Every)?.interval
                SourceAlertRepeatCard(
                    description = SourceAlertDraftRules.addRepeatDescription(chosen),
                    label = chosen?.label ?: "한번만",
                    buttonTag = FreeSourcePreviewTags.REPEAT_BUTTON,
                    items = (listOf<RepeatInterval?>(null) + RepeatInterval.entries).map { interval ->
                        val change = interval?.let { RepeatIntervalChange.Every(it) } ?: RepeatIntervalChange.Once
                        SourceAlertRepeatItem(interval?.label ?: "한번만", chosen == interval,
                            interval?.let { FreeSourcePreviewTags.repeat(it.seconds) } ?: FreeSourcePreviewTags.REPEAT_ONCE) {
                            menu = false
                            if (enabled) onInput(input.copy(repeat = change))
                        }
                    },
                    expanded = menu,
                    enabled = enabled,
                    onExpand = { menu = true },
                    onDismiss = { menu = false }
                )
                SourceAlertInfoBanner(
                    repeatLine = SourceAlertDraftRules.addRepeatBanner(chosen),
                    repeatTag = FreeSourcePreviewTags.BANNER_REPEAT,
                    repeats = chosen != null,
                    remaining = null,
                    remainingTag = null
                )
            }
            SubscribeCTA(onClick = onSubscribe, modifier = Modifier.padding(vertical = 12.dp))
        }
    }
}

@Composable
private fun PreviewSheetHandle() {
    Box(Modifier.padding(vertical = 8.dp).width(36.dp).height(4.dp).clip(RoundedCornerShape(2.dp)).background(SecondaryText.copy(alpha = 0.4f)))
}
