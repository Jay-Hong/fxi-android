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
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import com.jay.fxi.domain.model.AlertCondition
import com.jay.fxi.ui.components.BankIcon
import com.jay.fxi.ui.components.BankIconFallback
import com.jay.fxi.ui.theme.Background
import com.jay.fxi.ui.theme.NegativeColor
import com.jay.fxi.ui.theme.PositiveColor
import com.jay.fxi.ui.theme.PrimaryText
import com.jay.fxi.ui.theme.SecondaryText

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun BankHistorySheet(
    sheet: BankHistorySheetState,
    onRetry: () -> Unit,
    onRefresh: () -> Unit,
    onDismiss: () -> Unit
) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        // iOS's large sheet: 0.9 of the window's height, as the app's other large sheets (`AlertAddSheet`), so a strip of the
        // scrim stays above it whatever the host's insets.
        modifier = Modifier.testTag(HISTORY_SURFACE_TAG),
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = Background
    ) {
        Column(modifier = Modifier.fillMaxWidth().fillMaxHeight(0.9f).padding(bottom = 24.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("알림 히스토리", color = PrimaryText, style = MaterialTheme.typography.titleMedium)
                TextButton(onClick = onDismiss) {
                    Text("닫기")
                }
            }
            when (val body = sheet.body) {
                BankHistoryBody.Loading -> HistoryMessage {
                    CircularProgressIndicator(modifier = Modifier.size(28.dp))
                    Text("히스토리 로드 중...", color = SecondaryText)
                }
                BankHistoryBody.Empty -> HistoryMessage {
                    Text("발송된 알림이 없습니다", color = SecondaryText)
                }
                is BankHistoryBody.Failed -> HistoryMessage {
                    Text(body.message, color = PrimaryText)
                    TextButton(onClick = onRetry) {
                        Text("다시 시도")
                    }
                }
                is BankHistoryBody.Loaded -> PullToRefreshBox(
                    isRefreshing = body.refreshing,
                    onRefresh = onRefresh,
                    modifier = Modifier.fillMaxWidth().weight(1f)
                ) {
                    LazyColumn(modifier = Modifier.fillMaxSize()) {
                        items(body.items) { item ->
                            HistoryRow(bankHistoryRow(item))
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun HistoryMessage(content: @Composable () -> Unit) {
    Column(
        modifier = Modifier.fillMaxSize().padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically)
    ) {
        content()
    }
}

/**
 * iOS `AlertHistoryRow`: the name over the condition, the rate that fired it right after them, the date block at the end.
 * Only the symbol and word of the condition take its direction's colour. The text and the rate wrap together, so the date
 * is measured first and the rate is never squeezed to nothing.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun HistoryRow(row: BankHistoryRow) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        val bank = row.bank
        if (bank != null) {
            BankIcon(bank = bank, modifier = Modifier.size(32.dp))
        } else {
            BankIconFallback(bank = null, modifier = Modifier.size(32.dp))
        }
        FlowRow(
            modifier = Modifier.weight(1f),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalArrangement = Arrangement.spacedBy(3.dp)
        ) {
            Column(modifier = Modifier.align(Alignment.CenterVertically), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                val currencyStyle = MaterialTheme.typography.labelSmall.toSpanStyle().copy(color = SecondaryText)
                Text(
                    text = buildAnnotatedString {
                        append(row.bankName)
                        withStyle(currencyStyle) { append(" · ${row.currencyLabel}") }
                    },
                    color = PrimaryText,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                val condition = row.condition
                if (condition == null) {
                    Text("이전 알림", color = SecondaryText.copy(alpha = 0.7f), style = MaterialTheme.typography.bodySmall)
                } else {
                    Text(historyConditionText(condition), color = SecondaryText, style = MaterialTheme.typography.bodySmall)
                }
            }
            Text(
                row.rate,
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

/** The bank and source histories' condition as one text, as before: the threshold plain, the symbol and word in its colour. */
internal fun historyConditionText(condition: BankHistoryConditionText): AnnotatedString = buildAnnotatedString {
    append(condition.threshold)
    append(" ")
    withStyle(SpanStyle(color = if (condition.symbol == AlertCondition.ABOVE.symbol) PositiveColor else NegativeColor)) {
        append(condition.symbol)
        append(" ")
        append(condition.name)
    }
}

/** The history sheets' visible surface, below the strip of scrim kept above it (one history sheet is open at a time). */
internal const val HISTORY_SURFACE_TAG = "history-surface"
