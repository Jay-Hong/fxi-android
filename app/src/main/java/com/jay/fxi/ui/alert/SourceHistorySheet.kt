package com.jay.fxi.ui.alert

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.jay.fxi.data.remote.dto.SourceAlertHistoryItem
import com.jay.fxi.data.alerts.SourceAlertKrxPolicy
import com.jay.fxi.domain.model.Exchange
import com.jay.fxi.ui.rates.KRX_ROW_LABEL
import com.jay.fxi.ui.components.SourceIcon
import com.jay.fxi.ui.theme.Background
import com.jay.fxi.ui.theme.PrimaryText
import com.jay.fxi.ui.theme.SecondaryText
import java.util.Locale
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime

/** One delivered source alert as drawn: the condition's threshold and the rate that fired it are separate fields. */
internal data class SourceHistoryRow(
    /** The server's source code, which picks the logo; [exchangeName] is what is printed and read. */
    val source: String,
    val exchangeName: String,
    val condition: BankHistoryConditionText,
    val triggeredRate: String,
    val date: String,
    val time: String
)

internal fun sourceHistoryRow(item: SourceAlertHistoryItem): SourceHistoryRow {
    val local = item.sentAt.toLocalDateTime(TimeZone.of("Asia/Seoul"))
    return SourceHistoryRow(
        source = item.source,
        exchangeName = if (SourceAlertKrxPolicy.isKrx(item.source, item.asset)) KRX_ROW_LABEL
            else Exchange.fromCode(item.source)?.displayName ?: item.source,
        condition = BankHistoryConditionText(formatSourceHistoryNumber(item.threshold), item.condition.symbol,
            item.condition.displayText),
        triggeredRate = formatSourceHistoryNumber(item.triggeredRate),
        date = String.format(Locale.ROOT, "%02d-%02d", local.monthNumber, local.dayOfMonth),
        time = String.format(Locale.ROOT, "%02d:%02d", local.hour, local.minute)
    )
}

/** Fixed decimal point, exactly two fraction digits, no grouping or currency rescaling (as the bank history). */
private fun formatSourceHistoryNumber(value: Double): String = String.format(Locale.ROOT, "%.2f", value)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SourceHistorySheet(
    sheet: SourceHistorySheetState,
    onRetry: () -> Unit,
    onRefresh: () -> Unit,
    onDismiss: () -> Unit,
    title: String = "알림 히스토리"
) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        // iOS's large sheet, as the bank history (`BankHistorySheet`).
        modifier = Modifier.testTag(HISTORY_SURFACE_TAG),
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = Background
    ) {
        Column(modifier = Modifier.fillMaxWidth().fillMaxHeight(0.9f).testTag(SourceHistoryTags.SHEET).padding(bottom = 24.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(title, color = PrimaryText, style = MaterialTheme.typography.titleMedium)
                TextButton(onClick = onDismiss) {
                    Text("닫기")
                }
            }
            when (val body = sheet.body) {
                SourceHistoryBody.Loading -> SourceHistoryMessage {
                    CircularProgressIndicator(modifier = Modifier.size(28.dp))
                    Text("히스토리 로드 중...", color = SecondaryText)
                }
                SourceHistoryBody.Empty -> SourceHistoryMessage {
                    Text("발송된 알림이 없습니다", color = SecondaryText)
                }
                is SourceHistoryBody.Failed -> SourceHistoryMessage {
                    Text(body.message, color = PrimaryText)
                    TextButton(onClick = onRetry) {
                        Text("다시 시도")
                    }
                }
                is SourceHistoryBody.Loaded -> PullToRefreshBox(
                    isRefreshing = body.refreshing,
                    onRefresh = onRefresh,
                    modifier = Modifier.fillMaxWidth().weight(1f)
                ) {
                    LazyColumn(modifier = Modifier.fillMaxSize()) {
                        items(body.items) { item ->
                            SourceHistoryReadRow(sourceHistoryRow(item))
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SourceHistoryMessage(content: @Composable () -> Unit) {
    Column(
        modifier = Modifier.fillMaxSize().padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically)
    ) {
        content()
    }
}

/** iOS `SourceAlertHistoryRow`, in the bank history's form (`BankHistorySheet` `HistoryRow`). */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SourceHistoryReadRow(row: SourceHistoryRow) {
    Row(
        modifier = Modifier.fillMaxWidth().testTag(SourceHistoryTags.ROW).padding(horizontal = 16.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        SourceIcon(row.source, row.exchangeName, Modifier.size(32.dp), highRes = true, decorative = true)
        FlowRow(
            modifier = Modifier.weight(1f),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalArrangement = Arrangement.spacedBy(3.dp)
        ) {
            Column(modifier = Modifier.align(Alignment.CenterVertically), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(row.exchangeName, color = PrimaryText, style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(historyConditionText(row.condition), color = SecondaryText, style = MaterialTheme.typography.bodySmall)
            }
            Text(
                row.triggeredRate,
                modifier = Modifier.align(Alignment.CenterVertically),
                color = PrimaryText,
                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold, fontFeatureSettings = "tnum"),
                maxLines = 1,
                softWrap = false
            )
        }
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(1.dp)) {
            Text(row.date, color = SecondaryText, style = MaterialTheme.typography.labelSmall)
            Text(row.time, color = SecondaryText, style = MaterialTheme.typography.labelSmall)
        }
    }
}
