package com.jay.fxi.ui.alert

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.AddCircle
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.NotificationsActive
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jay.fxi.R
import com.jay.fxi.data.auth.AuthIdentityFence
import com.jay.fxi.domain.model.AlertCondition
import com.jay.fxi.domain.model.AlertSetting
import com.jay.fxi.domain.model.RepeatInterval
import com.jay.fxi.domain.model.SupportedCurrency
import com.jay.fxi.ui.alert.BankAlertSectionState.Content
import com.jay.fxi.ui.components.oneLineHeight
import com.jay.fxi.ui.free.FreePreviewText
import com.jay.fxi.ui.theme.CardBackground
import com.jay.fxi.ui.theme.InputBackground
import com.jay.fxi.ui.theme.LocalRateLayoutMetrics
import com.jay.fxi.ui.theme.Primary
import com.jay.fxi.ui.theme.PrimaryText
import com.jay.fxi.ui.theme.RateLayoutMetrics
import com.jay.fxi.ui.theme.SecondaryText
import com.jay.fxi.ui.theme.StatusConnecting
import com.jay.fxi.ui.theme.StatusError

@Composable
internal fun AlertSection(
    currency: SupportedCurrency,
    state: BankAlertSectionState,
    onRetry: () -> Unit,
    onRefresh: () -> Unit,
    actionIdentity: AuthIdentityFence?,
    onToggle: (Int, Boolean) -> Unit,
    onDelete: (Int) -> Unit,
    notificationsBlocked: Boolean,
    onEnableNotifications: () -> Unit,
    addAvailability: BankAlertAddAvailability,
    onAdd: () -> Unit,
    onEdit: (Int) -> Unit,
    modifier: Modifier = Modifier,
    metrics: RateLayoutMetrics = LocalRateLayoutMetrics.current,
    onHistory: (() -> Unit)? = null
) {
    var isExpanded by remember { mutableStateOf(true) }
    var pendingDelete by remember(actionIdentity) { mutableStateOf<PendingBankDelete?>(null) }
    val onToggleExpanded = { isExpanded = !isExpanded }

    // The free 환율 card's frame (`FreeBankAlertPreviewSection`): its corner, padding, 16dp inset, heading, rule, notice block
    // and add button, in the paid page's side inset and gap. The paid parts — the count, the history, the refresh, the rows, the
    // permission prompt and banner — are iOS `AlertSection`'s, in the free card's text sizes.
    val inset = 16.dp
    Column(
        modifier = modifier
            // The gap above the card, as the tether and comparison cards keep it.
            .padding(top = metrics.sectionSpacing)
            .testTag(BankAlertSectionTags.ROOT)
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(CardBackground)
            .padding(vertical = 12.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(onClick = onToggleExpanded)
                .padding(horizontal = inset),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = Icons.Default.Notifications,
                contentDescription = null,
                tint = SecondaryText,
                modifier = Modifier.size(16.dp)
            )
            Spacer(Modifier.width(8.dp))
            Text(
                text = "환율 알림",
                color = PrimaryText,
                fontSize = 16.sp,
                fontWeight = FontWeight.SemiBold
            )
            if (state.activeCount > 0) {
                Spacer(Modifier.width(8.dp))
                ActiveCountBadge(state.activeCount)
            }
            // Paid parity (iOS `AlertSection`): the history opens from a small tinted clock right after the title.
            onHistory?.let { open ->
                Spacer(Modifier.width(8.dp))
                IconButton(onClick = open, modifier = Modifier.testTag(BankHistoryTags.ENTRY).size(32.dp)) {
                    Icon(
                        imageVector = Icons.Default.History,
                        contentDescription = "알림 히스토리",
                        tint = Primary,
                        modifier = Modifier.clip(RoundedCornerShape(6.dp)).background(Primary.copy(alpha = 0.15f))
                            .padding(6.dp).size(14.dp)
                    )
                }
            }
            Spacer(Modifier.weight(1f))
            IconButton(
                onClick = onRefresh,
                enabled = state.refreshEnabled,
                modifier = Modifier
                    .testTag(BankAlertSectionTags.REFRESH)
                    .size(32.dp)
            ) {
                if (state.refreshSpinning) {
                    CircularProgressIndicator(
                        color = Primary,
                        strokeWidth = 2.dp,
                        modifier = Modifier.size(16.dp)
                    )
                } else {
                    Icon(
                        imageVector = Icons.Default.Refresh,
                        contentDescription = "새로고침",
                        tint = if (state.refreshEnabled) SecondaryText else SecondaryText.copy(alpha = 0.3f),
                        modifier = Modifier.size(16.dp)
                    )
                }
            }
            Spacer(Modifier.width(12.dp))
            // The free card's 24dp chevron, kept a button of its own for its label.
            IconButton(
                onClick = onToggleExpanded,
                modifier = Modifier
                    .testTag(BankAlertSectionTags.TOGGLE_EXPANDED)
                    .size(24.dp)
            ) {
                Icon(
                    imageVector = if (isExpanded) Icons.Default.KeyboardArrowUp else Icons.Default.KeyboardArrowDown,
                    contentDescription = if (isExpanded) "접기" else "펼치기",
                    tint = SecondaryText
                )
            }
        }

        AnimatedVisibility(
            visible = isExpanded,
            enter = expandVertically(animationSpec = tween(150)),
            exit = shrinkVertically(animationSpec = tween(150))
        ) {
            Column(Modifier.fillMaxWidth()) {
                HorizontalDivider(
                    modifier = Modifier.padding(top = 10.dp),
                    color = SecondaryText.copy(alpha = 0.2f)
                )
                when (val content = state.content) {
                    Content.Loading -> {
                        Row(
                            modifier = Modifier
                                .testTag(BankAlertSectionTags.LOADING)
                                .fillMaxWidth()
                                .padding(vertical = 20.dp),
                            horizontalArrangement = Arrangement.Center,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            CircularProgressIndicator(
                                color = Primary,
                                strokeWidth = 2.dp,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(Modifier.width(8.dp))
                            Text("알림 설정 로드 중...", color = SecondaryText, fontSize = 12.sp)
                        }
                    }
                    is Content.Error -> {
                        Column(
                            modifier = Modifier
                                .testTag(BankAlertSectionTags.ERROR)
                                .fillMaxWidth()
                                .padding(horizontal = inset, vertical = 12.dp),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            Text(content.message, color = StatusError, fontSize = 13.sp)
                            TextButton(
                                onClick = onRetry,
                                modifier = Modifier.testTag(BankAlertSectionTags.RETRY)
                            ) {
                                Text("다시 시도", color = Primary, fontSize = 13.sp)
                            }
                        }
                    }
                    Content.Empty -> {
                        // iOS `permissionPromptView` (bank), a paid-only block: the 32dp badged bell 8dp down, the two lines and
                        // a full-width button, 12dp apart.
                        if (notificationsBlocked) {
                            Column(
                                modifier = Modifier
                                    .testTag(BankAlertSectionTags.NOTIFY_PROMPT)
                                    .fillMaxWidth()
                                    .padding(top = 8.dp)
                                    .padding(horizontal = inset),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(12.dp)
                            ) {
                                Icon(
                                    painter = painterResource(R.drawable.ic_bell_badge),
                                    contentDescription = null,
                                    tint = StatusConnecting,
                                    modifier = Modifier.padding(top = 8.dp).size(32.dp)
                                )
                                Text(
                                    text = "환율 알림을 받으려면\n알림 권한이 필요합니다",
                                    modifier = Modifier.fillMaxWidth(),
                                    color = PrimaryText,
                                    style = LocalTextStyle.current.merge(AlertCardText.Prompt),
                                    textAlign = TextAlign.Center
                                )
                                Text(
                                    text = "원하는 환율에 도달하면 푸시 알림으로 알려드립니다",
                                    modifier = Modifier.fillMaxWidth(),
                                    color = SecondaryText,
                                    style = LocalTextStyle.current.merge(FreePreviewText.Notice),
                                    textAlign = TextAlign.Center
                                )
                                Button(
                                    onClick = onAdd,
                                    modifier = Modifier.testTag(BankAlertSectionTags.NOTIFY_PROMPT_BUTTON).padding(top = 4.dp, bottom = 8.dp)
                                        .fillMaxWidth(),
                                    shape = RoundedCornerShape(8.dp),
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = Primary,
                                        contentColor = Color.White
                                    ),
                                    contentPadding = PaddingValues(vertical = 12.dp)
                                ) {
                                    Icon(Icons.Default.Notifications, contentDescription = null, modifier = Modifier.size(14.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text("알림 권한 설정하기", Modifier.oneLineHeight(AlertCardText.Action.lineHeight),
                                        style = LocalTextStyle.current.merge(AlertCardText.Action))
                                }
                            }
                        } else {
                            // The free notice block, with the paid line.
                            Column(
                                modifier = Modifier
                                    .testTag(BankAlertSectionTags.EMPTY)
                                    .fillMaxWidth()
                                    .padding(vertical = 16.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.NotificationsActive,
                                    contentDescription = null,
                                    tint = SecondaryText.copy(alpha = 0.6f)
                                )
                                Text(
                                    "설정된 알림이 없습니다",
                                    modifier = Modifier.fillMaxWidth().padding(horizontal = inset),
                                    color = SecondaryText,
                                    style = LocalTextStyle.current.merge(FreePreviewText.Notice),
                                    textAlign = TextAlign.Center
                                )
                            }
                            BankAlertAddArea(addAvailability, inset, 4.dp, onAdd)
                        }
                    }
                    is Content.Rows -> {
                        // iOS `permissionWarningBanner` (bank): an orange box with the warning sign, the two lines and a chevron;
                        // the whole box is the one way to the permission.
                        if (notificationsBlocked) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = inset)
                                    .padding(top = 12.dp)
                                    .testTag(BankAlertSectionTags.NOTIFY_BANNER)
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(StatusConnecting.copy(alpha = 0.15f))
                                    .clickable(onClick = onEnableNotifications)
                                    .padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Warning,
                                    contentDescription = null,
                                    tint = StatusConnecting,
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(Modifier.width(10.dp))
                                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                    Text(
                                        text = "알림을 받을 수 없습니다",
                                        color = PrimaryText,
                                        style = LocalTextStyle.current.merge(AlertCardText.Prompt).copy(fontWeight = FontWeight.Medium)
                                    )
                                    Text("알림 권한을 설정해주세요", color = SecondaryText, style = LocalTextStyle.current.merge(FreePreviewText.Notice))
                                }
                                Icon(
                                    imageVector = Icons.Filled.ChevronRight,
                                    contentDescription = null,
                                    tint = SecondaryText.copy(alpha = 0.5f),
                                    modifier = Modifier.size(16.dp)
                                )
                            }
                        }
                        Column(
                            Modifier
                                .testTag(BankAlertSectionTags.ROWS)
                                .fillMaxWidth()
                                .padding(top = 8.dp)
                        ) {
                            // iOS's one condition column for the list (`alertConditionWidth`), as the tether and comparison rows.
                            val conditionWidth = conditionColumnWidth(content.rows.map { it.condition.conditionText(it.formattedThreshold) })
                            content.rows.forEachIndexed { index, setting ->
                                key(currency, setting.id) {
                                    BankSetting(
                                        setting = setting,
                                        metrics = metrics,
                                        conditionWidth = conditionWidth,
                                        onOpen = { onEdit(setting.id) },
                                        onToggle = { enabled -> onToggle(setting.id, enabled) },
                                        onDelete = {
                                            val id = setting.id
                                            pendingDelete = PendingBankDelete(
                                                id = id,
                                                bankName = setting.bankType?.displayName ?: setting.bank,
                                                confirm = { onDelete(id) }
                                            )
                                        }
                                    )
                                }
                                if (index < content.rows.lastIndex) {
                                    HorizontalDivider(
                                        modifier = Modifier.padding(start = inset),
                                        color = SecondaryText.copy(alpha = 0.1f),
                                        thickness = 0.5.dp
                                    )
                                }
                            }
                        }
                        BankAlertAddArea(addAvailability, inset, 12.dp, onAdd)
                    }
                }
            }
        }
    }

    pendingDelete?.let { pending ->
        AlertDialog(
            modifier = Modifier.testTag(BankAlertSectionTags.DELETE_DIALOG),
            onDismissRequest = { pendingDelete = null },
            title = { Text("알림 삭제") },
            text = { Text("'${pending.bankName}' 알림을 삭제하시겠습니까?") },
            confirmButton = {
                TextButton(
                    modifier = Modifier.testTag(BankAlertSectionTags.DELETE_CONFIRM),
                    onClick = {
                        pendingDelete = null
                        pending.confirm()
                    }
                ) { Text("삭제", color = StatusError) }
            },
            dismissButton = {
                TextButton(
                    modifier = Modifier.testTag(BankAlertSectionTags.DELETE_CANCEL),
                    onClick = { pendingDelete = null }
                ) { Text("취소") }
            }
        )
    }
}

/**
 * The free card's add button (its corner, tint, padding and label), with iOS's remaining count inside it; [top] is the free
 * card's 4dp under the notice block, or iOS's 12 under the rows.
 */
@Composable
private fun BankAlertAddArea(
    availability: BankAlertAddAvailability,
    inset: Dp,
    top: Dp,
    onAdd: () -> Unit
) {
    when (availability) {
        BankAlertAddAvailability.Hidden -> Unit
        is BankAlertAddAvailability.Available -> {
            Row(
                modifier = Modifier
                    .padding(horizontal = inset)
                    .padding(top = top)
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .background(InputBackground)
                    .testTag(BankAlertSectionTags.ADD_BUTTON)
                    .clickable(onClick = onAdd)
                    .padding(vertical = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(Icons.Default.AddCircle, contentDescription = null, tint = Primary, modifier = Modifier.size(16.dp))
                Text(
                    "알림 추가",
                    Modifier.oneLineHeight(AlertCardText.Action.lineHeight),
                    color = Primary,
                    style = LocalTextStyle.current.merge(AlertCardText.Action)
                )
                if (availability.remaining in 1..3) {
                    Text(
                        "(${availability.remaining}개 남음)",
                        Modifier.oneLineHeight(FreePreviewText.Notice.lineHeight),
                        color = SecondaryText,
                        style = LocalTextStyle.current.merge(FreePreviewText.Notice)
                    )
                }
            }
        }
        BankAlertAddAvailability.AtCap -> {
            Row(
                modifier = Modifier
                    .testTag(BankAlertSectionTags.ADD_AT_CAP)
                    .fillMaxWidth()
                    .padding(horizontal = inset)
                    .padding(top = top)
                    .padding(vertical = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(Icons.Default.ErrorOutline, contentDescription = null, tint = SecondaryText, modifier = Modifier.size(14.dp))
                Text(
                    "최대 30개까지 설정할 수 있습니다",
                    color = SecondaryText,
                    style = LocalTextStyle.current.merge(FreePreviewText.Notice)
                )
            }
        }
    }
}

private data class PendingBankDelete(val id: Int, val bankName: String, val confirm: () -> Unit)

@Composable
private fun BankSetting(
    setting: AlertSetting,
    metrics: RateLayoutMetrics,
    conditionWidth: Dp,
    onOpen: () -> Unit,
    onToggle: (Boolean) -> Unit,
    onDelete: () -> Unit
) {
    val statusLabel = when {
        setting.triggered -> "알림 발송됨"
        setting.repeatIntervalSec == null -> null
        else -> RepeatInterval.from(setting.repeatIntervalSec)?.everyLabel ?: "반복 알림"
    }

    Row(
        modifier = Modifier
            .testTag(BankAlertSectionTags.row(setting.id))
            .fillMaxWidth()
            .semantics(mergeDescendants = true) {
                stateDescription = if (setting.isEnabled) "켜짐" else "꺼짐"
            }
            .padding(horizontal = 16.dp, vertical = metrics.alertRowVerticalPadding),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Row(
            modifier = Modifier
                .weight(1f)
                .testTag(BankAlertSectionTags.rowOpen(setting.id))
                .clickable(onClick = onOpen),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            // The name gives way, as the comparison pair does, so on a narrow window at large text the condition stays whole.
            Column(
                Modifier.weight(1f, fill = false).widthIn(max = metrics.alertBankNameWidth).fillMaxWidth()
                    .alpha(if (setting.isEnabled) 1f else 0.5f)
            ) {
                Text(
                    text = setting.bankType?.displayName ?: setting.bank,
                    color = PrimaryText,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    softWrap = false
                )
                if (statusLabel != null) {
                    Text(
                        text = statusLabel,
                        color = if (setting.triggered) StatusConnecting else Primary,
                        fontSize = 11.sp,
                        modifier = Modifier.offset(y = (-7).dp)
                    )
                }
            }
            // iOS (the four lists' one form): the condition in the list's column right after the name, its end on one edge.
            AlertConditionCell(setting.condition.conditionText(setting.formattedThreshold),
                setting.condition == AlertCondition.ABOVE, conditionWidth, Modifier.alpha(if (setting.isEnabled) 1f else 0.5f))
        }
        Spacer(Modifier.width(12.dp))
        Switch(
            checked = setting.isEnabled,
            onCheckedChange = onToggle,
            modifier = Modifier.testTag(BankAlertSectionTags.toggle(setting.id)).scale(0.75f),
            thumbContent = {
                Box(
                    modifier = Modifier
                        .size(24.dp)
                        .clip(CircleShape)
                        .background(Color.White)
                )
            },
            colors = SwitchDefaults.colors(
                checkedThumbColor = Color.White,
                uncheckedThumbColor = Color.White,
                checkedTrackColor = Primary,
                uncheckedTrackColor = SecondaryText.copy(alpha = 0.3f),
                checkedBorderColor = Color.Transparent,
                uncheckedBorderColor = Color.Transparent
            )
        )
        Spacer(modifier = Modifier.width(4.dp))
        IconButton(
            onClick = onDelete,
            modifier = Modifier.testTag(BankAlertSectionTags.delete(setting.id)).size(32.dp)
        ) {
            Icon(
                painter = painterResource(R.drawable.ic_trash),
                contentDescription = "삭제",
                tint = StatusError.copy(alpha = 0.8f),
                modifier = Modifier.size(21.dp)
            )
        }
    }
}
