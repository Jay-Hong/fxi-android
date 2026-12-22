package com.jay.fxi.ui.alert

import android.content.Context
import androidx.compose.foundation.clickable
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.runtime.SideEffect
import com.jay.fxi.data.alerts.ComparisonAlertDraft
import com.jay.fxi.data.alerts.ComparisonAlertPair
import com.jay.fxi.data.alerts.ComparisonAlertHandle
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AddCircle
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.SwapHoriz
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.IconButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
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
import com.jay.fxi.ui.components.OneLineFitText
import com.jay.fxi.ui.components.oneLineHeight
import com.jay.fxi.ui.free.FreePreviewText
import com.jay.fxi.ui.premium.PremiumTopicConsumer
import com.jay.fxi.ui.rates.RateFigureFit
import com.jay.fxi.ui.theme.CardBackground
import com.jay.fxi.ui.theme.InputBackground
import com.jay.fxi.ui.theme.LocalRateLayoutMetrics
import com.jay.fxi.ui.theme.Primary
import com.jay.fxi.ui.theme.PrimaryText
import com.jay.fxi.ui.theme.RateLayoutMetrics
import com.jay.fxi.ui.theme.SecondaryText
import com.jay.fxi.ui.theme.StatusConnecting
import com.jay.fxi.ui.theme.StatusError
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

/** The row's condition for the shared column: the comparison keeps its one-piece direction, "△ 이상", as the word. */
private fun ComparisonRowText.conditionText() = AlertConditionText(value, null, direction)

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
                confirmButton = { TextButton(onClick = { holder.delete(token) }) { Text("삭제", color = StatusError) } },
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

/**
 * The free 비교/김프 card's frame (`FreeComparisonAlertPreviewSection`): its corner, padding, 16dp inset, heading that folds
 * the card from anywhere on it, rule, notice block with the ringed icon, and add button, in the paid page's side inset and
 * gap. The paid parts — the count, the history, the refresh and the rows — are iOS `ComparisonAlertSection`'s, in the free
 * card's text sizes.
 */
@Composable
private fun ComparisonCard(kind: String, tab: String, body: ComparisonSectionBody, holder: ComparisonAlertSectionHolder,
    addAvailable: Boolean, remaining: String?, open: () -> Unit, refresh: () -> Unit) {
    val metrics = LocalRateLayoutMetrics.current
    val inset = 16.dp
    val expanded = holder.expanded
    val signed = kind == "signed"
    val title = if (signed) "김프 알림" else "비교 알림"
    Column(Modifier.padding(top = metrics.sectionSpacing).fillMaxWidth().testTag("comparison-$kind")
        .clip(RoundedCornerShape(12.dp)).background(CardBackground).padding(vertical = 12.dp)) {
        Row(Modifier.testTag("comparison-$kind-header").fillMaxWidth().clickable { holder.expand(!holder.expanded) }
            .padding(horizontal = inset), verticalAlignment = Alignment.CenterVertically) {
            Row(Modifier.testTag("comparison-$kind-title"), verticalAlignment = Alignment.CenterVertically) {
                ComparisonIcon(signed, 16.dp, SecondaryText, circled = false,
                    tag = if (signed) "comparison-won-icon" else "comparison-swap-icon")
                Spacer(Modifier.width(8.dp))
                Text(title, color = PrimaryText, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                if (body is ComparisonSectionBody.Loaded && body.enabledCount > 0) {
                    Spacer(Modifier.width(8.dp))
                    ActiveCountBadge(body.enabledCount, Modifier.testTag("comparison-$kind-count"))
                }
            }
            Spacer(Modifier.width(8.dp))
            IconButton(open, Modifier.testTag("comparison-$kind-history").size(32.dp)) {
                Icon(Icons.Default.History, "$title 히스토리", Modifier.clip(RoundedCornerShape(6.dp))
                    .background(Primary.copy(alpha = 0.15f)).padding(6.dp).size(14.dp), tint = Primary)
            }
            Spacer(Modifier.weight(1f))
            IconButton(refresh, Modifier.testTag("comparison-$kind-refresh").size(32.dp)) {
                Icon(Icons.Default.Refresh, "$title 새로고침", Modifier.size(16.dp), tint = SecondaryText)
            }
            Spacer(Modifier.width(12.dp))
            // The free card's 24dp chevron, kept a button of its own for its label.
            IconButton({ holder.expand(!holder.expanded) }, Modifier.testTag("comparison-$kind-expand").size(24.dp)) {
                Icon(if (expanded) Icons.Default.KeyboardArrowUp else Icons.Default.KeyboardArrowDown,
                    "$title " + if (expanded) "접기" else "펼치기", tint = SecondaryText)
            }
        }
        if (expanded) HorizontalDivider(Modifier.padding(top = 10.dp).testTag("comparison-$kind-rule"),
            color = SecondaryText.copy(alpha = 0.2f))
        if (expanded) when (body) {
            ComparisonSectionBody.Loading -> Row(Modifier.fillMaxWidth().padding(vertical = 20.dp),
                horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(Modifier.size(16.dp), color = Primary, strokeWidth = 2.dp)
                Text("불러오는 중...", Modifier.padding(start = 8.dp), color = SecondaryText, fontSize = 12.sp)
            }
            is ComparisonSectionBody.Error -> Column(Modifier.fillMaxWidth().padding(horizontal = inset, vertical = 16.dp),
                horizontalAlignment = Alignment.CenterHorizontally) {
                Text(body.message, color = SecondaryText, fontSize = 12.sp, textAlign = TextAlign.Center)
                TextButton(refresh, Modifier.testTag("comparison-$kind-retry")) {
                    Text("다시 시도", color = Primary, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                }
            }
            is ComparisonSectionBody.Loaded -> {
                // The free notice block, its ringed icon and the paid line.
                if (body.rows.isEmpty()) Column(Modifier.fillMaxWidth().padding(vertical = 16.dp),
                    horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    ComparisonIcon(signed, 24.dp, SecondaryText.copy(alpha = 0.6f), circled = true, tag = "comparison-$kind-guide-icon")
                    Text(when {
                        signed -> "거래소 시세와 환율의 차이(김프/역프) 알림"
                        tab == "tether" -> "거래소 간 가격 차이 알림"
                        else -> "소스 간 가격 차이 알림"
                    }, Modifier.fillMaxWidth().padding(horizontal = inset), color = SecondaryText,
                        style = LocalTextStyle.current.merge(FreePreviewText.Notice), textAlign = TextAlign.Center)
                }
                val conditionWidth = conditionColumnWidth(body.rows.map { it.rowText().conditionText() })
                body.rows.forEachIndexed { index, row ->
                    if (index > 0) HorizontalDivider(Modifier.padding(start = inset).testTag("comparison-$kind-divider"),
                        thickness = 0.5.dp, color = SecondaryText.copy(alpha = 0.1f))
                    ComparisonRow(row, holder, inset, conditionWidth)
                }
                holder.rowMessage?.let {
                    Text(it, Modifier.fillMaxWidth().padding(horizontal = inset, vertical = 4.dp), color = SecondaryText,
                        style = LocalTextStyle.current.merge(FreePreviewText.Notice))
                }
                // The free card's add button: 4dp under the notice block, iOS's 12 under the rows.
                val addTop = if (body.rows.isEmpty()) 4.dp else 12.dp
                if (addAvailable) {
                    TextButton(onClick = holder::add, modifier = Modifier.padding(start = inset, top = addTop, end = inset)
                        .fillMaxWidth().testTag("comparison-$kind-add"), shape = RoundedCornerShape(10.dp),
                        colors = ButtonDefaults.textButtonColors(containerColor = InputBackground, contentColor = Primary),
                        contentPadding = PaddingValues(vertical = 12.dp)) {
                        Icon(Icons.Default.AddCircle, null, Modifier.size(16.dp), tint = Primary)
                        Spacer(Modifier.width(8.dp))
                        Text("$title 추가", Modifier.oneLineHeight(FreePreviewText.AddButton.lineHeight),
                            style = LocalTextStyle.current.merge(FreePreviewText.AddButton))
                    }
                    remaining?.let {
                        Text(it, Modifier.fillMaxWidth().padding(start = inset, top = 8.dp, end = inset), color = SecondaryText,
                            style = LocalTextStyle.current.merge(FreePreviewText.Notice), textAlign = TextAlign.Center)
                    }
                } else Row(Modifier.fillMaxWidth().padding(horizontal = inset).padding(top = addTop)
                    .padding(vertical = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                    verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Default.ErrorOutline, null, Modifier.size(14.dp), tint = SecondaryText)
                    Text(comparisonCap, color = SecondaryText, style = LocalTextStyle.current.merge(FreePreviewText.Notice))
                }
            }
        }
    }
}

/**
 * The free card's icons (`FreeComparisonAlertPreviewSection`): iOS's `wonsign.circle` (a ringed ₩, sized in dp so the font
 * scale keeps it in its ring) for the kimchi card, `arrow.left.arrow.right` for the comparison card — ringed ([circled]) in
 * the notice block.
 */
@Composable
private fun ComparisonIcon(signed: Boolean, size: Dp, tint: Color, circled: Boolean, tag: String) {
    when {
        signed -> {
            val glyph = with(LocalDensity.current) { (size * 0.62f).toSp() }
            Box(Modifier.testTag(tag).size(size).border(1.dp, tint, CircleShape), contentAlignment = Alignment.Center) {
                Text("₩", Modifier.clearAndSetSemantics {}, color = tint, style = LocalTextStyle.current.merge(
                    TextStyle(fontSize = glyph, lineHeight = glyph, letterSpacing = 0.sp, fontWeight = FontWeight.Medium)))
            }
        }
        circled -> Box(Modifier.testTag(tag).size(size).border(1.dp, tint, CircleShape), contentAlignment = Alignment.Center) {
            Icon(Icons.Default.SwapHoriz, null, Modifier.size(size * 0.6f), tint = tint)
        }
        else -> Icon(Icons.Default.SwapHoriz, null, Modifier.testTag(tag).size(size), tint = tint)
    }
}

@Composable
private fun ComparisonRow(row: ComparisonAlertSetting, holder: ComparisonAlertSectionHolder, inset: Dp, conditionWidth: Dp) {
    val text = row.rowText()
    val metrics = LocalRateLayoutMetrics.current
    // Paid parity (iOS `ComparisonAlertRowView`, the tether row's form): one line — the pair in its column with its note under
    // it, then the list's condition column, the switch and the bin. No source marks, as iOS draws none here. The pair column
    // is iOS's width and gives way first on a narrow window, so a value is never cut; a pair still too wide there at the
    // floor breaks once at its sign ([ComparisonPairText]), so no name is cut either.
    Row(Modifier.fillMaxWidth().testTag("comparison-row-${row.id}").padding(horizontal = inset, vertical = metrics.alertRowVerticalPadding),
        verticalAlignment = Alignment.CenterVertically) {
        Row(Modifier.weight(1f).alpha(if (row.isEnabled) 1f else 0.5f)
            .testTag("comparison-edit-${row.id}")
            .clickable(onClickLabel = "${text.description} 알림 수정") { holder.edit(row) }
            .semantics { contentDescription = text.description }
            .minimumInteractiveComponentSize(),
            // iOS's 12 between the pair and the condition; a compact window, which also keeps 12 before the switch, gives the
            // pair 4 of them, so its longest name still fits its column at the floor (S10-43). Compact by its base: the window's
            // height scales only the graph's height, so the comparison takes that field from the metrics themselves.
            horizontalArrangement = Arrangement.spacedBy(
                if (metrics == RateLayoutMetrics.Compact.copy(graphHeight = metrics.graphHeight)) 8.dp else 12.dp
            ),
            verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f, fill = false).widthIn(max = metrics.alertBankNameWidth + 45.dp).fillMaxWidth()) {
                ComparisonPairText(text.pair, if (row.diffType == "signed") '-' else '↔')
                text.note?.let { Text(it, color = if (row.triggered) StatusConnecting else Primary, fontSize = 11.sp) }
            }
            AlertConditionCell(text.conditionText(), row.operator == "gte", conditionWidth,
                Modifier.testTag("comparison-condition-${row.id}"))
        }
        Spacer(Modifier.width(12.dp))
        // iOS's toggle and red bin, in the bank row's form (`AlertCardParts`).
        Switch(checked = row.isEnabled, onCheckedChange = { enabled -> holder.toggle(row, enabled) },
            modifier = Modifier.testTag("comparison-toggle-${row.id}").scale(ALERT_ROW_SWITCH_SCALE).semantics {
            stateDescription = if (row.isEnabled) "켜짐" else "꺼짐"
        }, thumbContent = { AlertRowSwitchThumb() }, colors = alertRowSwitchColors())
        Spacer(Modifier.width(4.dp))
        IconButton({ holder.askDelete(row) }, Modifier.testTag("comparison-delete-${row.id}").size(32.dp)) {
            AlertRowTrash("${text.description} 삭제")
        }
    }
}

/**
 * The row's pair in its column (iOS: one line with `minimumScaleFactor`), shrunk to fit as the tether row's name is
 * ([OneLineFitText]). iOS keeps the pair's width and lets the value give way; here the value is never cut, so on a narrow
 * phone at large text a long pair (디지털엑스 against a four-letter name) can be too wide even at the floor. That pair breaks
 * once at its [mark] instead of ending in an ellipsis — after a kimchi pair's hyphen, so the second line does not read as a
 * minus, and before a comparison pair's arrow, which keeps the first line to one name. Both lines keep the floor size the
 * pair had shrunk to, so a broken pair is never drawn larger than a long pair left on one line. A pair that fits at the floor
 * stays the one line it was: the test is [OneLineFitText]'s own measure, so the two agree.
 */
@Composable
private fun ComparisonPairText(pair: String, mark: Char) {
    val style = LocalTextStyle.current.merge(TextStyle(color = PrimaryText, fontSize = 15.sp, fontWeight = FontWeight.SemiBold))
    BoxWithConstraints {
        val measurer = rememberTextMeasurer()
        val floor = style.copy(fontSize = style.fontSize * RateFigureFit.MIN_SCALE)
        val at = pair.indexOf(mark)
        if (at <= 0 || measurer.measure(pair, floor, maxLines = 1, softWrap = false).size.width <= constraints.maxWidth) {
            OneLineFitText(pair, style)
        } else {
            val split = if (mark == '-') at + 1 else at
            Column {
                for (line in listOf(pair.substring(0, split), pair.substring(split)))
                    Text(line, maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis, style = floor)
            }
        }
    }
}
