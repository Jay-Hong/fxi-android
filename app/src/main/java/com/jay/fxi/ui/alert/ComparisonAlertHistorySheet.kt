package com.jay.fxi.ui.alert

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.NotificationsOff
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.*
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.jay.fxi.data.remote.dto.ComparisonAlertHistoryItem
import com.jay.fxi.ui.components.SourceIcon
import com.jay.fxi.ui.theme.*
import java.math.BigDecimal
import java.math.MathContext
import java.math.RoundingMode
import java.util.Locale
import kotlin.math.abs
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime

internal data class ComparisonHistoryLeg(val code: String, val name: String, val rate: String)
internal data class ComparisonHistoryRow(
    val left: ComparisonHistoryLeg, val spread: String, val detail: String?, val right: ComparisonHistoryLeg,
    val negativeSpread: Boolean, val threshold: String, val direction: String, val date: String, val time: String
)

private fun sign(value: Double, signed: Boolean) = when {
    value.toRawBits() < 0 -> "-"
    signed -> "+"
    else -> ""
}

private fun fixed(value: Double, decimals: Int, signed: Boolean = false): String =
    sign(value, signed) + BigDecimal(abs(value)).setScale(decimals, RoundingMode.HALF_EVEN).toPlainString()

private fun threshold(value: Double, signed: Boolean): String {
    val rounded = BigDecimal(abs(value)).round(MathContext(6, RoundingMode.HALF_EVEN)).stripTrailingZeros()
    val exponent = rounded.precision() - rounded.scale() - 1
    val magnitude = if (exponent in -4..5) rounded.toPlainString() else {
        rounded.movePointLeft(exponent).stripTrailingZeros().toPlainString() +
            String.format(Locale.ROOT, "e%+03d", exponent)
    }
    return sign(value, signed) + magnitude
}

internal fun comparisonHistoryRow(item: ComparisonAlertHistoryItem): ComparisonHistoryRow {
    val signed = item.diffType == "signed"
    val decimals = if (item.tab == "tether") 0 else 2
    fun leg(code: String, asset: String, rate: Double, places: Int) = ComparisonHistoryLeg(code, ComparisonKrxDisplay.name(code, asset),
        fixed(rate, if (ComparisonKrxDisplay.isKrx(code, asset)) ComparisonKrxDisplay.DIGITS else places))
    val detail = when {
        !signed -> "↔"
        item.rightRate == 0.0 -> null
        else -> (item.spread / item.rightRate * 100).takeIf { it.isFinite() }?.let { fixed(it, 2, true) + "%" }
    }
    val local = item.sentAt.toLocalDateTime(TimeZone.of("Asia/Seoul"))
    return ComparisonHistoryRow(
        leg(item.leftSource, item.leftAsset, item.leftRate, decimals),
        if (signed) fixed(item.spread, 1, true) else fixed(abs(item.spread), decimals),
        detail, leg(item.rightSource, item.rightAsset, item.rightRate, if (signed) 2 else decimals),
        signed && item.spread < 0, threshold(item.threshold, signed),
        if (item.operator == "gte") "△ 이상" else "▽ 이하",
        String.format(Locale.ROOT, "%02d-%02d", local.monthNumber, local.dayOfMonth),
        String.format(Locale.ROOT, "%02d:%02d", local.hour, local.minute)
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ComparisonAlertHistorySheet(kind: String, body: ComparisonHistoryBody, onRetry: () -> Unit,
    onRefresh: () -> Unit, onDismiss: () -> Unit) {
    val title = if (kind == "signed") "김프 알림" else "비교 알림"
    // iOS's large sheet, as the bank history (`BankHistorySheet`).
    ModalBottomSheet(onDismissRequest = onDismiss,
        modifier = Modifier.testTag(HISTORY_SURFACE_TAG),
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true), containerColor = Background) {
        Column(Modifier.fillMaxWidth().fillMaxHeight(0.9f).testTag("comparison-history-sheet").padding(bottom = 24.dp)) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically) {
                Text("$title 히스토리", color = PrimaryText, style = MaterialTheme.typography.titleMedium)
                TextButton(onDismiss) { Text("닫기") }
            }
            when (body) {
                ComparisonHistoryBody.Loading -> Message {
                    CircularProgressIndicator(Modifier.size(28.dp))
                    Text("히스토리 로드 중...", color = SecondaryText)
                }
                ComparisonHistoryBody.Empty -> Message {
                    Icon(Icons.Default.NotificationsOff, null, tint = SecondaryText)
                    Text("발송된 ${title}이 없습니다", color = SecondaryText)
                }
                is ComparisonHistoryBody.Failed -> Message {
                    Icon(if (body.temporary) Icons.Default.Schedule else Icons.Default.Warning, null,
                        tint = if (body.temporary) StatusConnecting else StatusError)
                    Text(body.message, color = PrimaryText)
                    TextButton(onRetry) { Text("다시 시도") }
                }
                is ComparisonHistoryBody.Loaded -> PullToRefreshBox(body.refreshing, onRefresh,
                    Modifier.fillMaxWidth().weight(1f).testTag("comparison-history-list")) {
                    LazyColumn(Modifier.fillMaxSize()) {
                        items(body.items) { item -> DeliveredRow(comparisonHistoryRow(item)) }
                    }
                }
            }
        }
    }
}

@Composable
private fun Message(content: @Composable () -> Unit) {
    Column(Modifier.fillMaxSize().padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically)) { content() }
}

/**
 * iOS's comparison and kimchi history rows: the two legs around the spread, then the threshold and its direction on one line,
 * centred in the space left between the right leg and the date block, which keeps the row's end. Children are measured once
 * each: the gaps shrink from 8dp to 4dp before anything moves; then the condition and date go down a line together (the
 * condition centred in the space left of the date), and only when even that does not fit does the date go a line further.
 */
@Composable
private fun DeliveredRow(row: ComparisonHistoryRow) {
    val color = if (row.negativeSpread) StatusError else StatusOnline
    val directionColor = if (row.direction == "△ 이상") PositiveColor else NegativeColor
    val numeric = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum")
    Layout(
        modifier = Modifier.fillMaxWidth().testTag("comparison-history-row").semantics { isTraversalGroup = true }
            .padding(horizontal = 12.dp, vertical = 8.dp),
        content = {
            Leg(row.left, left = true)
            Column(Modifier.semantics(mergeDescendants = true) {}, horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(1.dp)) {
                Text(row.spread, color = color, style = numeric.copy(fontWeight = FontWeight.Bold), maxLines = 1, softWrap = false)
                row.detail?.let { Text(it, color = if (it == "↔") SecondaryText else color.copy(alpha = 0.65f),
                    style = MaterialTheme.typography.labelSmall, maxLines = 1, softWrap = false) }
            }
            Leg(row.right, left = false)
            // One line always; the scroll only guards a condition wider than the whole row.
            Row(Modifier.semantics(mergeDescendants = true) {}.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(2.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(row.threshold, color = PrimaryText, style = numeric.copy(fontWeight = FontWeight.SemiBold), maxLines = 1,
                    softWrap = false)
                Text(row.direction, color = directionColor, style = MaterialTheme.typography.bodySmall, maxLines = 1,
                    softWrap = false)
            }
            Column(Modifier.semantics(mergeDescendants = true) {}, horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(1.dp)) {
                Text(row.date, color = SecondaryText, style = MaterialTheme.typography.labelSmall, maxLines = 1, softWrap = false)
                Text(row.time, color = SecondaryText, style = MaterialTheme.typography.labelSmall, maxLines = 1, softWrap = false)
            }
        }
    ) { measurables, constraints ->
        val width = constraints.maxWidth
        val cells = measurables.map { it.measure(constraints.copy(minWidth = 0, minHeight = 0)) }
        val condition = cells[3]
        val date = cells[4]
        val gap = ((width - cells.sumOf { it.width }) / 4).coerceIn(4.dp.roundToPx(), 8.dp.roundToPx())
        val x = IntArray(5)
        val line = IntArray(5)
        var current = 0
        var end = 0
        for (i in 0..2) {
            if (end > 0 && end + gap + cells[i].width > width) {
                current++
                end = 0
            }
            x[i] = if (end == 0) 0 else end + gap
            line[i] = current
            end = x[i] + cells[i].width
        }
        val dateX = width - date.width
        if (dateX - end >= condition.width + 2 * gap) {
            x[3] = end + (dateX - end - condition.width) / 2
            line[3] = current
            line[4] = current
        } else if (condition.width + gap + date.width <= width) {
            current++
            x[3] = (dateX - condition.width) / 2
            line[3] = current
            line[4] = current
        } else {
            current++
            x[3] = (width - condition.width) / 2
            line[3] = current
            current++
            line[4] = current
        }
        x[4] = dateX
        val heights = IntArray(current + 1)
        cells.forEachIndexed { i, cell -> heights[line[i]] = maxOf(heights[line[i]], cell.height) }
        val tops = IntArray(heights.size)
        for (i in 1 until heights.size) tops[i] = tops[i - 1] + heights[i - 1] + 4.dp.roundToPx()
        layout(width, tops.last() + heights.last()) {
            cells.forEachIndexed { i, cell -> cell.placeRelative(x[i], tops[line[i]] + (heights[line[i]] - cell.height) / 2) }
        }
    }
}

@Composable
private fun Leg(leg: ComparisonHistoryLeg, left: Boolean) {
    val side = if (left) "왼쪽" else "오른쪽"
    val glyph: @Composable () -> Unit = { SourceIcon(leg.code, leg.name, Modifier.size(26.dp), highRes = true) }
    Row(Modifier.clearAndSetSemantics { contentDescription = "$side ${leg.name} ${leg.rate}" },
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        if (left) glyph()
        Column(Modifier.weight(1f, fill = false), horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(1.dp)) {
            Text(leg.rate, color = PrimaryText,
                style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold, fontFeatureSettings = "tnum"),
                maxLines = 1, softWrap = false)
            Text(leg.name, color = SecondaryText, style = MaterialTheme.typography.labelSmall)
        }
        if (!left) glyph()
    }
}
