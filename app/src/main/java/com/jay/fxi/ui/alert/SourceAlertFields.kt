package com.jay.fxi.ui.alert

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CurrencyBitcoin
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.Numbers
import androidx.compose.material.icons.filled.Repeat
import androidx.compose.material.icons.filled.UnfoldMore
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jay.fxi.domain.model.AlertCondition
import com.jay.fxi.domain.model.Exchange
import com.jay.fxi.ui.components.SourceIcon
import com.jay.fxi.ui.theme.CardBackground
import com.jay.fxi.ui.theme.NegativeColor
import com.jay.fxi.ui.theme.PositiveColor
import com.jay.fxi.ui.theme.Primary
import com.jay.fxi.ui.theme.PrimaryText
import com.jay.fxi.ui.theme.SecondaryText
import com.jay.fxi.ui.theme.StatusError

/*
 * S10-26: the tether alert body both sheets draw — the premium add/edit editor and the free preview (iOS
 * `SourceAlertAddSheet`). It holds no draft and decides nothing: each sheet hands in what to show (its own check or its frozen
 * quotes), its own tags and callbacks already bound to its own input. A callback goes straight into the control that fires
 * it and is never called here, so the free preview's closure keeps its reviewed callback sites.
 */

/** One exchange cell: [onPick] goes to the cell's selection as is. */
internal class SourceAlertCell(val code: String, val name: String, val selected: Boolean, val tag: String, val onPick: () -> Unit)

/** One line under the price input. */
internal class SourceAlertHelperLine(val text: String, val color: Color, val tag: String)

/** One repeat choice in the open menu: [onSelect] is bound by the sheet, which also closes the menu. */
internal class SourceAlertRepeatItem(val label: String, val selected: Boolean, val tag: String,
    /** False for a shown but unpickable item (the comparison editor's kept, uncatalogued interval). */
    val enabled: Boolean = true, val onSelect: () -> Unit)

internal const val SOURCE_ALERT_SECTION_SPACING = 24
internal const val SOURCE_ALERT_SCOPE_LINE = "거래소 테더(USDT/KRW) 시세 알림입니다"

/** The chosen exchange's name and the asset pair, at the two ends of one line (iOS `AlertPairLabel`). */
@Composable
internal fun SourceAlertHeader(name: String, nameTag: String) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
        Text(name, Modifier.testTag(nameTag), color = PrimaryText, fontSize = 20.sp, lineHeight = 25.sp, letterSpacing = 0.sp,
            fontWeight = FontWeight.Bold)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("테더", color = PrimaryText, fontSize = 20.sp, lineHeight = 25.sp, letterSpacing = 0.sp, fontWeight = FontWeight.Bold)
            Spacer(Modifier.width(4.dp))
            Text("(USDT/KRW)", color = SecondaryText, fontSize = 12.sp, lineHeight = 16.sp, letterSpacing = 0.sp)
        }
    }
}

/** Five square cells on one line, 1dp dividers between (iOS `SourceAlertAddSheet.sourceGrid`). */
@Composable
internal fun SourceAlertGrid(cells: List<SourceAlertCell>, enabled: Boolean) {
    val divider = Color.Gray.copy(alpha = 0.3f)
    BoxWithConstraints(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(CardBackground).border(1.dp, divider, RoundedCornerShape(12.dp))
    ) {
        val density = androidx.compose.ui.platform.LocalDensity.current
        val dividerPx = with(density) { 1.dp.roundToPx() }
        val cellsPx = (constraints.maxWidth - (cells.size - 1) * dividerPx).coerceAtLeast(0)
        Row(Modifier.fillMaxWidth()) {
            cells.forEachIndexed { index, c ->
                val sidePx = cellsPx / cells.size + if (index < cellsPx % cells.size) 1 else 0
                val cell = with(density) { sidePx.toDp() }
                if (index > 0) VerticalDivider(Modifier.height(cell), color = divider)
                val tint = Color(Exchange.fromCode(c.code)?.selectionColorHex ?: 0xFF8E8E93)
                val scale by animateFloatAsState(if (c.selected) 1.05f else 1f, tween(200), label = "logo")
                Box(
                    Modifier.size(cell).testTag(c.tag).selectable(selected = c.selected, enabled = enabled, onClick = c.onPick),
                    contentAlignment = Alignment.Center
                ) {
                    if (c.selected) {
                        Box(Modifier.fillMaxSize().background(tint.copy(alpha = 0.15f)))
                        Box(Modifier.fillMaxSize().padding(3.dp).border(2.5.dp, tint, RoundedCornerShape(6.dp)))
                    }
                    val side = cell * 0.68f
                    SourceIcon(c.code, c.name, Modifier.size(side).scale(scale).clip(RoundedCornerShape(side * 0.18f)),
                        highRes = true, selected = c.selected)
                }
            }
        }
    }
}

/** "알림 받을 시세", the stepper box beside the condition button, then [helpers] 8dp under the input, 4dp apart. */
@Composable
internal fun SourceAlertThresholdSection(
    text: String,
    textColor: Color,
    textTag: String,
    enabled: Boolean,
    range: ClosedFloatingPointRange<Double>?,
    current: () -> Double,
    onStep: (Double) -> Unit,
    onText: (String) -> Unit,
    condition: AlertCondition,
    conditionTag: String,
    onToggleCondition: () -> Unit,
    helpers: List<SourceAlertHelperLine>
) {
    Column {
        Text("알림 받을 시세", color = SecondaryText, fontSize = 14.sp, lineHeight = 18.sp, letterSpacing = 0.sp, fontWeight = FontWeight.Medium)
        Spacer(Modifier.height(8.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            ThresholdStepperBox(policy = ThresholdStepPolicy.INTEGER, range = range, enabled = enabled, current = current, onStep = onStep,
                modifier = Modifier.weight(1f)) {
                BasicTextField(
                    value = text,
                    onValueChange = onText,
                    enabled = enabled,
                    modifier = Modifier.weight(1f).testTag(textTag),
                    textStyle = TextStyle(color = textColor, fontSize = 22.sp, fontWeight = FontWeight.SemiBold,
                        fontFamily = FontFamily.Monospace, textAlign = TextAlign.Center),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    singleLine = true,
                    cursorBrush = SolidColor(Primary)
                )
            }
            val color = if (condition == AlertCondition.ABOVE) PositiveColor else NegativeColor
            Row(
                Modifier.height(ALERT_THRESHOLD_ROW_HEIGHT).clip(RoundedCornerShape(12.dp)).background(color.copy(alpha = 0.15f))
                    .border(2.dp, color, RoundedCornerShape(12.dp)).testTag(conditionTag).clickable(enabled = enabled, onClick = onToggleCondition)
                    .padding(horizontal = 16.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Text(condition.symbol, color = color, fontSize = 20.sp, lineHeight = 24.sp, letterSpacing = 0.sp)
                Text(condition.displayText, color = color, fontSize = 14.sp, lineHeight = 18.sp, letterSpacing = 0.sp, fontWeight = FontWeight.SemiBold)
            }
        }
        if (helpers.isNotEmpty()) {
            Spacer(Modifier.height(8.dp))
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                helpers.forEach { line ->
                    Text(line.text, Modifier.testTag(line.tag), color = line.color, fontSize = 12.sp, lineHeight = 16.sp, letterSpacing = 0.sp)
                }
            }
        }
    }
}

/** "반복 발송" and its line on the left; the pill on the right is the only control and the menu's anchor (iOS `Menu`). */
@Composable
internal fun SourceAlertRepeatCard(
    description: String,
    label: String,
    buttonTag: String,
    items: List<SourceAlertRepeatItem>,
    expanded: Boolean,
    enabled: Boolean,
    onExpand: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier
) {
    Row(
        modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(CardBackground).padding(16.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("반복 발송", color = PrimaryText, fontSize = 15.sp, lineHeight = 20.sp, letterSpacing = 0.sp, fontWeight = FontWeight.Medium)
            Text(description, color = SecondaryText, fontSize = 12.sp, lineHeight = 16.sp, letterSpacing = 0.sp)
        }
        Box {
            Row(
                Modifier.clip(RoundedCornerShape(10.dp)).background(Primary.copy(alpha = 0.12f)).testTag(buttonTag)
                    .clickable(enabled = enabled, onClick = onExpand).padding(horizontal = 14.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Text(label, color = Primary, fontSize = 17.sp, lineHeight = 22.sp, letterSpacing = 0.sp, fontWeight = FontWeight.SemiBold)
                Icon(Icons.Default.UnfoldMore, contentDescription = null, tint = Primary, modifier = Modifier.size(12.dp))
            }
            DropdownMenu(expanded = expanded && enabled, onDismissRequest = onDismiss) {
                items.forEach { item ->
                    DropdownMenuItem(
                        text = { Text(item.label, fontWeight = if (item.selected) FontWeight.SemiBold else FontWeight.Normal) },
                        onClick = item.onSelect,
                        enabled = enabled && item.enabled,
                        modifier = Modifier.testTag(item.tag).semantics { selected = item.selected }
                    )
                }
            }
        }
    }
}

/**
 * The note under the repeat card (iOS `infoBanner`): the repeat line ([repeats] picks the repeat or the bell mark), the scope line,
 * and for a premium add with at most three left, the remaining count. Rows are split by dividers 12dp above and below. The cyan
 * and yellow are the bank sheet's, so the two alert sheets mark alike.
 */
@Composable
internal fun SourceAlertInfoBanner(
    repeatLine: String,
    repeatTag: String,
    repeats: Boolean,
    remaining: Int?,
    remainingTag: String?,
    scopeLine: String = SOURCE_ALERT_SCOPE_LINE,
    scopeGlyph: ImageVector = Icons.Default.CurrencyBitcoin,
    modifier: Modifier = Modifier
) {
    val divider = SecondaryText.copy(alpha = 0.2f)
    Column(
        modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(CardBackground)
            .border(1.dp, SecondaryText.copy(alpha = 0.15f), RoundedCornerShape(12.dp)).padding(14.dp)
    ) {
        BannerRow(repeatLine, repeatTag, if (repeats) Icons.Default.Repeat else Icons.Default.Notifications, Primary, circled = false)
        HorizontalDivider(Modifier.padding(vertical = 12.dp), color = divider)
        BannerRow(scopeLine, null, scopeGlyph, Color.Cyan, circled = true)
        if (remaining != null && remaining <= 3) {
            HorizontalDivider(Modifier.padding(vertical = 12.dp), color = divider)
            val atLimit = remaining <= 0
            BannerRow(if (atLimit) "알림을 더 추가할 수 없습니다" else "알림 ${remaining}개 더 추가 가능", remainingTag, Icons.Default.Numbers,
                if (atLimit) StatusError else Color.Yellow, circled = true)
        }
    }
}

/**
 * One banner row: a 24dp box holding the mark, 12dp, the text. The mark is chosen by value, not passed as a composable, so
 * nothing here calls back into a caller's lambda. iOS `bitcoinsign.circle` / `number.circle` have no circled Material form,
 * so [circled] draws an 18dp ring around an 11dp glyph; otherwise the glyph is 18dp.
 */
@Composable
private fun BannerRow(text: String, tag: String?, glyph: ImageVector, color: Color, circled: Boolean) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(24.dp), contentAlignment = Alignment.Center) {
            if (circled) {
                Box(Modifier.size(18.dp).border(1.5.dp, color, CircleShape), contentAlignment = Alignment.Center) {
                    Icon(glyph, null, Modifier.size(11.dp), tint = color)
                }
            } else {
                Icon(glyph, null, Modifier.size(18.dp), tint = color)
            }
        }
        Spacer(Modifier.width(12.dp))
        // S10-31: 13sp, smaller than iOS's 15pt subheadline by the dp-to-point ratio and the user's "더 줄이자".
        Text(text, if (tag != null) Modifier.testTag(tag) else Modifier, color = SecondaryText, fontSize = 13.sp, lineHeight = 17.sp,
            letterSpacing = 0.sp)
    }
}
