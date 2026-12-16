package com.jay.fxi.ui.alert

import android.content.Context
import androidx.compose.foundation.clickable
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.AlertDialog
import androidx.compose.runtime.SideEffect
import com.jay.fxi.data.alerts.ComparisonAlertDraft
import com.jay.fxi.data.alerts.ComparisonAlertPair
import com.jay.fxi.data.alerts.ComparisonAlertHandle
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.SwapHoriz
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import com.jay.fxi.data.alerts.AlertLoadFailure
import com.jay.fxi.data.alerts.AlertLoadPhase
import com.jay.fxi.data.alerts.ComparisonAlertSettingsOwner
import com.jay.fxi.data.alerts.ComparisonAlertSettingsState
import com.jay.fxi.data.auth.AuthIdentityFence
import com.jay.fxi.data.remote.TopicDisplayOwner
import com.jay.fxi.data.repository.AlertRepositoryFailureKind
import com.jay.fxi.domain.model.ComparisonAlertSetting
import com.jay.fxi.data.entitlements.KrxUseLifetime
import com.jay.fxi.domain.model.FreeTab
import com.jay.fxi.domain.model.RepeatInterval
import com.jay.fxi.ui.components.SourceIcon
import com.jay.fxi.ui.premium.PremiumTopicConsumer
import com.jay.fxi.ui.theme.CardBackground
import com.jay.fxi.ui.theme.NegativeColor
import com.jay.fxi.ui.theme.PositiveColor
import com.jay.fxi.ui.theme.Primary
import com.jay.fxi.ui.theme.PrimaryText
import com.jay.fxi.ui.theme.SecondaryText
import com.jay.fxi.ui.theme.StatusConnecting
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import java.math.RoundingMode
import java.text.DecimalFormat
import java.text.DecimalFormatSymbols
import java.util.Locale
import kotlinx.coroutines.flow.StateFlow

@EntryPoint
@InstallIn(SingletonComponent::class)
internal interface ComparisonAlertSectionEntryPoint {
    fun comparisonAlertSettingsOwner(): ComparisonAlertSettingsOwner
}

internal interface ComparisonAlertSectionSource {
    val state: StateFlow<ComparisonAlertSettingsState>
    fun ensure()
    fun authoritative()
    fun add(identity: AuthIdentityFence, draft: ComparisonAlertDraft): ComparisonAlertHandle
    fun edit(identity: AuthIdentityFence, oldId: Int, originPair: ComparisonAlertPair, draft: ComparisonAlertDraft): ComparisonAlertHandle
    fun setEnabled(identity: AuthIdentityFence, id: Int, enabled: Boolean): ComparisonAlertHandle
    fun delete(identity: AuthIdentityFence, id: Int): ComparisonAlertHandle
    /** K4 (S10-39): whether [krx], the KRX use [state] was read with, still stands now; none does by default. */
    fun krxStands(krx: KrxUseLifetime): Boolean = false
}

internal fun interface ComparisonAlertSectionSourceFactory {
    fun create(context: Context): ComparisonAlertSectionSource
}

internal class OwnerComparisonSectionSource(owner: ComparisonAlertSettingsOwner) : ComparisonAlertSectionSource {
    private val settingsOwner = owner
    override val state = owner.state
    override fun ensure() = settingsOwner.ensure()
    override fun authoritative() = settingsOwner.authoritative()
    override fun add(identity: AuthIdentityFence, draft: ComparisonAlertDraft) = settingsOwner.add(identity, draft)
    override fun edit(identity: AuthIdentityFence, oldId: Int, originPair: ComparisonAlertPair, draft: ComparisonAlertDraft) = settingsOwner.edit(identity, oldId, originPair, draft)
    override fun setEnabled(identity: AuthIdentityFence, id: Int, enabled: Boolean) = settingsOwner.setEnabled(identity, id, enabled)
    override fun delete(identity: AuthIdentityFence, id: Int) = settingsOwner.delete(identity, id)
    override fun krxStands(krx: KrxUseLifetime) = settingsOwner.krxStands(krx)
}

internal object ProductionComparisonAlertSectionSourceFactory : ComparisonAlertSectionSourceFactory {
    override fun create(context: Context): ComparisonAlertSectionSource {
        val entry = EntryPointAccessors.fromApplication(context, ComparisonAlertSectionEntryPoint::class.java)
        return OwnerComparisonSectionSource(entry.comparisonAlertSettingsOwner())
    }
}

internal sealed interface ComparisonSectionBody {
    data object Loading : ComparisonSectionBody
    data class Error(val message: String) : ComparisonSectionBody
    data class Loaded(val rows: List<ComparisonAlertSetting>) : ComparisonSectionBody {
        val enabledCount = rows.count { it.isEnabled }
    }
}

internal fun ComparisonAlertSettingsState.body(
    identityNow: AuthIdentityFence, tab: String, kind: String, krxStands: (KrxUseLifetime) -> Boolean = { false }
): ComparisonSectionBody {
    if (identity == identityNow && adopted != null) {
        // K4 (S10-39): the 달러선물 rows only while the KRX use they were read with still stands, rechecked at every draw.
        val standing = krx?.let(krxStands) == true
        return ComparisonSectionBody.Loaded(adopted.project(tab, kind).filter { standing || !ComparisonKrxDisplay.involves(it) })
    }
    val error = phase as? AlertLoadPhase.TerminalError ?: return ComparisonSectionBody.Loading
    if (identity != null && identity != identityNow) return ComparisonSectionBody.Loading
    val message = when (val failure = error.failure) {
        AlertLoadFailure.AuthRequired -> "로그인이 필요합니다."
        AlertLoadFailure.Forbidden -> "접근 권한이 없습니다."
        is AlertLoadFailure.Failed -> if (failure.kind == AlertRepositoryFailureKind.NETWORK) {
            "네트워크 연결을 확인해 주세요."
        } else {
            "알림 설정을 불러오지 못했습니다."
        }
    }
    return ComparisonSectionBody.Error(message)
}

internal data class ComparisonRowText(
    val pair: String, val value: String, val direction: String, val description: String, val note: String?
)

internal fun ComparisonAlertSetting.rowText(): ComparisonRowText {
    val left = ComparisonKrxDisplay.name(leftSource, leftAsset)
    val right = ComparisonKrxDisplay.name(rightSource, rightAsset)
    val signed = diffType == "signed"
    val pattern = if (tab == "tether") "0.##" else "0.0"
    val number = DecimalFormat(pattern, DecimalFormatSymbols(Locale.ROOT)).apply {
        roundingMode = RoundingMode.HALF_EVEN
        isGroupingUsed = false
    }.format(if (threshold == 0.0) 0.0 else threshold)
    val value = if (signed && threshold > 0) "+$number" else number
    val spoken = if (signed && threshold >= 0) "+$number" else number
    val above = operator == "gte"
    val direction = if (above) "이상" else "이하"
    val description = if (signed) {
        "$left vs $right 김프 ${spoken}원 $direction"
    } else {
        val change = if (above) "벌어지면" else "좁혀지면"
        "${left}−${right} 차이 ${spoken}원 $direction $change"
    }
    return ComparisonRowText(if (signed) "$left-$right" else "$left↔$right", value,
        if (above) "△ 이상" else "▽ 이하", description,
        if (triggered) "알림 발송됨" else RepeatInterval.from(repeatIntervalSec)?.everyLabel)
}

/** Main-confined. Once a publication or a live check retires this mount its saved actions stay inert. */
internal class ComparisonSectionMount(private val shown: () -> Boolean, private val retired: () -> Unit) {
    private var alive = true

    fun end() {
        if (alive) {
            alive = false
            retired()
        }
    }

    fun dispose() { alive = false }

    fun runShown(action: () -> Unit) {
        if (!alive) return
        if (shown() && alive) action() else end()
    }
}

internal class ComparisonSlot(private val owner: TopicDisplayOwner, private val tab: FreeTab) {
    fun matches(publishedOwner: TopicDisplayOwner?, selectedTab: FreeTab?) =
        publishedOwner == owner && selectedTab == tab
}

@Composable
internal fun ComparisonAlertSection(
    tab: FreeTab, kind: String, owner: TopicDisplayOwner, consumer: PremiumTopicConsumer,
    sourceFactory: ComparisonAlertSectionSourceFactory, historyWiring: ComparisonAlertHistoryWiringFactory, isShown: () -> Boolean
) {
    val slot = remember(owner, tab) { ComparisonSlot(owner, tab) }
    val current = { consumer.currentState().ui.let { slot.matches(it.owner, it.selectedTab) } && isShown() }
    val published by consumer.state.collectAsState()
    if (!slot.matches(published.ui.owner, published.ui.selectedTab)) return
    val displayedQuotes = published.ui.comparisonQuotes
    val krxSlot = (tab == FreeTab.USD && kind == "absolute") || (tab == FreeTab.TETHER && kind == "signed")
    ComparisonSectionMountContent(tab, kind, owner, sourceFactory, current, {
        // Observe the publication for rendering and recheck the consumer at the time of every input.
        val ui = consumer.currentState().ui
        if (!slot.matches(ui.owner, ui.selectedTab)) emptyMap() else {
            val general = if (ui.comparisonQuotes == displayedQuotes) displayedQuotes else ui.comparisonQuotes
            // K4 (S10-39): the 달러선물 quote joins only these two slots, under the KRX access the model was drawn under, now.
            val krxQuote = ui.krxComparisonQuote?.let { quote -> if (krxSlot && ui.rowAccess?.invoke() == true) quote else null }
            ComparisonKrxDisplay.withQuote(general, krxQuote)
        }
    }, historyWiring) { end ->
        consumer.addScreenListener { published ->
            if (!slot.matches(published.ui.owner, published.ui.selectedTab)) end()
        }
    }
}

@Composable
internal fun ComparisonSectionMountContent(
    tab: FreeTab, kind: String, owner: TopicDisplayOwner, sourceFactory: ComparisonAlertSectionSourceFactory,
    shown: () -> Boolean, quotes: () -> ComparisonQuotes = { emptyMap() },
    historyWiring: ComparisonAlertHistoryWiringFactory = ProductionComparisonAlertHistoryWiring,
    listen: (() -> Unit) -> (() -> Unit)
) {
    val serverTab = tab.serverTab ?: return
    val current by rememberUpdatedState(shown)
    if (!current()) return
    var epoch by remember(owner, tab, kind) { mutableStateOf(0L) }
    key(owner, tab, kind, sourceFactory, epoch) {
        val context = LocalContext.current.applicationContext
        val source = remember(context, sourceFactory) { sourceFactory.create(context) }
        val scope = rememberCoroutineScope()
        val requests = remember { ComparisonRequestSlot() }
        var session by remember { mutableStateOf<ComparisonAlertHistorySession?>(null) }
        val action by rememberUpdatedState(rememberNotificationPermissionAction())
        val liveQuotes by rememberUpdatedState(quotes)
        var ended by remember { mutableStateOf(false) }
        val holder = remember {
            ComparisonAlertSectionHolder(source, owner.identity, serverTab, kind, scope, { !ended && current() },
                { session != null }, { liveQuotes() }, permission = { granted -> action.run { granted() } })
        }
        val mount = remember { ComparisonSectionMount({ current() }, {
            ended = true
            holder.retire()
            session?.close()
            epoch++
        }) }
        val open = {
            mount.runShown {
                if (holder.modalFree) {
                    val fresh = ComparisonAlertHistorySession(owner, serverTab, kind, historyWiring.create(context), scope, requests,
                        { current() }, { retired -> if (session === retired) session = null })
                    session = fresh
                    fresh.open(listen)
                }
            }
        }
        var attached by remember { mutableStateOf(false) }
        DisposableEffect(mount) {
            val stop = listen(mount::end)
            mount.runShown {
                source.ensure()
                attached = true
            }
            onDispose {
                stop()
                session?.close()
                holder.retire()
                mount.dispose()
            }
        }
        val body = if (attached) {
            val state by source.state.collectAsState()
            state.body(owner.identity, serverTab, kind, source::krxStands)
        } else ComparisonSectionBody.Loading
        SideEffect { holder.reconcile() }
        ComparisonCard(kind, serverTab, body, holder, holder.addAvailable, holder.remaining, open) {
            mount.runShown(source::authoritative)
        }
        val editing = holder.editor?.let { token -> if (holder.standing(token)) token else null }
        editing?.let { token ->
            ComparisonAlertEditorSheet(token.fields, quotes(), token.pending, holder.canSave(token), holder.message(token),
                { update -> holder.change(token, update) }, { holder.save(token) }, { holder.dismiss(token) },
                remaining = if (token.original == null) holder.remainingCount else null)
        }
        val confirming = holder.confirm?.let { token -> if (holder.standing(token)) token else null }
        confirming?.let { token ->
            AlertDialog(onDismissRequest = { holder.dismiss(token) },
                title = { Text(if (kind == "signed") "김프 알림을 삭제할까요?" else "비교 알림을 삭제할까요?") },
                confirmButton = { TextButton(onClick = { holder.delete(token) }) { Text("삭제") } },
                dismissButton = { TextButton(onClick = { holder.dismiss(token) }) { Text("취소") } })
        }
        session?.let { opened ->
            val observed by opened.state.collectAsState()
            observed.let { opened.currentState() }?.let { sheet ->
                ComparisonAlertHistorySheet(kind, sheet,
                    onRetry = { mount.runShown { if (session === opened) opened.retry() } },
                    onRefresh = { mount.runShown { if (session === opened) opened.refresh() } },
                    onDismiss = opened::close)
            }
        }
    }
}

@Composable
private fun ComparisonCard(kind: String, tab: String, body: ComparisonSectionBody, holder: ComparisonAlertSectionHolder,
    addAvailable: Boolean, remaining: String?, open: () -> Unit, refresh: () -> Unit) {
    val expanded = holder.expanded
    val signed = kind == "signed"
    val title = if (signed) "김프 알림" else "비교 알림"
    Column(Modifier.fillMaxWidth().testTag("comparison-$kind").padding(8.dp)
        .background(CardBackground, RoundedCornerShape(12.dp)).padding(12.dp)) {
        Row(Modifier.testTag("comparison-$kind-header"), verticalAlignment = Alignment.CenterVertically) {
            if (signed) {
                Box(Modifier.testTag("comparison-won-icon").size(24.dp).border(1.dp, Primary, CircleShape), contentAlignment = Alignment.Center) {
                    Text("₩", Modifier.clearAndSetSemantics {}, color = Primary)
                }
            } else {
                Icon(Icons.Default.SwapHoriz, null, Modifier.testTag("comparison-swap-icon"), tint = Primary)
            }
            Text(title, Modifier.padding(start = 8.dp), color = PrimaryText)
            if (body is ComparisonSectionBody.Loaded && body.enabledCount > 0) {
                Text(body.enabledCount.toString(), Modifier.padding(start = 6.dp).testTag("comparison-$kind-count")
                    .background(Primary, CircleShape).padding(horizontal = 6.dp), color = Color.White)
            }
            IconButton(open, Modifier.testTag("comparison-$kind-history")) {
                Icon(Icons.Default.History, "$title 히스토리", Modifier.background(Primary.copy(alpha = 0.15f),
                    RoundedCornerShape(6.dp)).padding(3.dp), tint = Primary)
            }
            Spacer(Modifier.weight(1f))
            IconButton(refresh, Modifier.testTag("comparison-$kind-refresh")) { Icon(Icons.Default.Refresh, "$title 새로고침") }
            IconButton({ holder.expand(!holder.expanded) }, Modifier.testTag("comparison-$kind-expand")) {
                Icon(if (expanded) Icons.Default.KeyboardArrowUp else Icons.Default.KeyboardArrowDown,
                    "$title " + if (expanded) "접기" else "펼치기")
            }
        }
        if (expanded) when (body) {
            ComparisonSectionBody.Loading -> Row(verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(Modifier.size(18.dp))
                Text("불러오는 중...", Modifier.padding(start = 8.dp), color = SecondaryText)
            }
            is ComparisonSectionBody.Error -> {
                Text(body.message, color = SecondaryText)
                TextButton(refresh, Modifier.testTag("comparison-$kind-retry")) { Text("다시 시도") }
            }
            is ComparisonSectionBody.Loaded -> {
                if (body.rows.isEmpty()) Text(when {
                    signed -> "거래소 시세와 환율의 차이(김프/역프) 알림"
                    tab == "tether" -> "거래소 간 가격 차이 알림"
                    else -> "소스 간 가격 차이 알림"
                }, color = SecondaryText)
                body.rows.forEachIndexed { index, row ->
                    if (index > 0) HorizontalDivider(Modifier.padding(start = 12.dp).testTag("comparison-$kind-divider"),
                        color = SecondaryText.copy(alpha = 0.2f))
                    ComparisonRow(row, holder)
                }
                holder.rowMessage?.let { Text(it) }
                if (addAvailable) {
                    TextButton(onClick = holder::add, modifier = Modifier.testTag("comparison-$kind-add")) { Text("$title 추가") }
                    remaining?.let { Text(it) }
                } else Text(comparisonCap)
            }
        }
    }
}

@Composable
private fun ComparisonRow(row: ComparisonAlertSetting, holder: ComparisonAlertSectionHolder) {
    val text = row.rowText()
    Row(Modifier.fillMaxWidth().testTag("comparison-row-${row.id}").padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).alpha(if (row.isEnabled) 1f else 0.5f)
            .testTag("comparison-edit-${row.id}")
            .clickable(onClickLabel = "${text.description} 알림 수정") { holder.edit(row) }
            .semantics { contentDescription = text.description }) {
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                SourceIcon(row.leftSource, ComparisonKrxDisplay.name(row.leftSource, row.leftAsset), Modifier.size(18.dp), decorative = true)
                Text(text.pair, color = PrimaryText, modifier = Modifier.weight(1f, fill = false))
                SourceIcon(row.rightSource, ComparisonKrxDisplay.name(row.rightSource, row.rightAsset), Modifier.size(18.dp), decorative = true)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(text.value, color = PrimaryText)
                Text(text.direction, color = if (row.operator == "gte") PositiveColor else NegativeColor)
            }
            text.note?.let { Text(it, color = if (row.triggered) StatusConnecting else Primary) }
        }
        Switch(checked = row.isEnabled, onCheckedChange = { enabled -> holder.toggle(row, enabled) },
            modifier = Modifier.testTag("comparison-toggle-${row.id}").semantics {
            stateDescription = if (row.isEnabled) "켜짐" else "꺼짐"
        })
        IconButton({ holder.askDelete(row) }, Modifier.testTag("comparison-delete-${row.id}")) {
            Icon(Icons.Default.Delete, "${text.description} 삭제")
        }
    }
}
