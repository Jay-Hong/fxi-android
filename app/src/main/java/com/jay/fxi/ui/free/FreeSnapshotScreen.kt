package com.jay.fxi.ui.free

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.runtime.CompositionLocalProvider
import com.jay.fxi.R
import com.jay.fxi.ui.rates.view.RateBarRow
import com.jay.fxi.ui.rates.view.RateRowCustomizeSheet
import com.jay.fxi.ui.rates.view.CloseCircleButton
import com.jay.fxi.ui.rates.view.ExpandTileButton
import com.jay.fxi.ui.rates.view.RateTableHeader
import com.jay.fxi.ui.theme.LocalRateLayoutMetrics
import com.jay.fxi.ui.theme.RateLayoutMetrics
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CardGiftcard
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.WorkspacePremium
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.SaveableStateHolder
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jay.fxi.domain.model.FreeTab
import com.jay.fxi.domain.model.SupportedCurrency
import com.jay.fxi.domain.model.GraphPeriod
import com.jay.fxi.domain.model.RateRowList
import com.jay.fxi.domain.model.UserInfo
import com.jay.fxi.ui.components.PeriodTabBar
import com.jay.fxi.ui.graph.GraphChart
import com.jay.fxi.ui.graph.GraphSeriesStyles
import com.jay.fxi.ui.graph.GraphToggleRow
import com.jay.fxi.ui.graph.SourceToggleChip
import com.jay.fxi.ui.graph.groupGraphToggles
import com.jay.fxi.ui.graph.GraphZoomState
import com.jay.fxi.ui.graph.GraphZoomStateSaver
import com.jay.fxi.ui.theme.Background
import com.jay.fxi.ui.theme.CardBackground
import com.jay.fxi.ui.theme.Primary
import com.jay.fxi.ui.theme.PrimaryText
import com.jay.fxi.ui.theme.SecondaryText
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop

/**
 * Renders sanitized hourly data only. No live tail, request status inference, or premium VM.
 *
 * S10-7: [onOpenSettings] is the settings button at the end of the tab row (P-75, iOS `LockedTabPicker`). Sign-out is reached
 * through settings → profile, as on iOS. There is no account header: the first thing under the tabs is the tab's own basis
 * time and what the free plan gives (U4).
 *
 * [trialDuration] is the store's free-trial length when the annual plan offers one to this account — the floating button
 * then says so; null (none, or not known yet) says 프리미엄 구독하기 (P-1, iOS `primaryCTATitle`).
 */
@Composable
fun FreeSnapshotScreen(
    state: FreeSnapshotUiState,
    onSelectTab: (FreeTab) -> Unit,
    onSelectPeriod: (GraphPeriod) -> Unit,
    onToggleSeries: (String) -> Unit,
    onApplyRowPreference: (RateRowList, List<String>, List<String>, Set<String>) -> Unit,
    onOpenSettings: () -> Unit,
    onSubscribe: () -> Unit,
    @Suppress("UNUSED_PARAMETER") userInfo: UserInfo? = null,
    modifier: Modifier = Modifier,
    trialDuration: String? = null,
    onResetRowPreference: ((RateRowList, List<String>, List<String>, Set<String>) -> Unit)? = null
) {
    // Edge-to-edge is on for the whole app, so a surface that insets nowhere is drawn under the
    // clock and under the navigation bar. The premium topic surface also pads the status bar;
    // the bottom is handled as list padding so content still scrolls under
    // the bar rather than stopping short of it.
    // Two things, and painting only the first is worse than painting neither.
    //
    // The window theme is `Theme.Material.Light`, so a Compose surface that paints nothing shows
    // white through — and this app is dark-only. Every other screen paints the app background
    // itself (`SettingsScreen`, `PremiumTopicScreen`, the splash); this one was the exception.
    //
    // `LocalContentColor` also defaults to black outside a `Surface`, so every `Text` that does not
    // name a colour — the heading, the basis time, the bank rows, the empty and expired notices —
    // was black. On the white background that was merely wrong; on the dark one it is invisible.
    // Fullscreen is a branch, not a Dialog: it belongs to this surface's state and to the same
    // view model, so the period chosen inside it is still chosen when it closes. Saved, so a
    // rotation does not drop the user back out of it.
    var fullscreen by rememberSaveable { mutableStateOf(false) }
    // The rates table's own fullscreen (U5, P-5): a separate flag, so the table's expand button can never open the chart.
    // Keyed by the owner, so an account change closes it rather than handing the open table to someone else (Astra ② r1 Q8).
    var ratesFullscreen by key(state.uid) { rememberSaveable { mutableStateOf(false) } }

    // The flag belongs to the tab it was opened from, and only a tab with a graph can open it. If a
    // restore ever lands on 뉴스 while it is set, drop it — otherwise the next data tab the user
    // opens would arrive already in fullscreen, which they never asked for.
    val selectedTab = state.selectedTab
    LaunchedEffect(selectedTab) {
        if (selectedTab != null && !selectedTab.isData) {
            fullscreen = false
            ratesFullscreen = false
        }
    }

    // iOS presents fullscreen *over* the free screen (`.fullScreenCover`), so the list underneath is
    // still there when it closes. Replacing the content instead keeps the pager and its chart from
    // drawing behind an opaque cover — but on its own it throws away where the user had scrolled to,
    // and the 전체화면 button is far enough down the list to be worth coming back to.
    //
    // Held here, above the branch, and handed to each page rather than wrapped around the whole
    // pager: a lazy layout keeps its items' state in a holder that **prunes every item that is not
    // currently composed** whenever it is asked to save (`LazySaveableStateHolder.performSave`,
    // foundation 1.7.2, and its KDoc says so outright). Wrapping the pager would therefore restore
    // the page you left from and silently drop the other four — the news list you had scrolled
    // included. Providing per page puts that state in this holder instead, where nothing prunes it.
    // Per account, like the rates fullscreen flag above: an article left open (뉴스's `detailUrl`) or a scrolled list belongs
    // to the account that left it, and the next account's first 뉴스 page is the list. A rotation keeps the same account.
    val pageState = key(state.uid) { rememberSaveableStateHolder() }

    // The rate layout's metrics, measured on the whole window here and nowhere further in, as the paid screen measures them.
    BoxWithConstraints(modifier.fillMaxSize()) {
    CompositionLocalProvider(LocalRateLayoutMetrics provides RateLayoutMetrics.fromWindow(maxWidth, maxHeight)) {
    Surface(color = Background, contentColor = PrimaryText, modifier = Modifier.fillMaxSize()) {
    if (fullscreen && selectedTab?.isData == true) {
        FreeGraphFullscreen(
            state = state,
            onSelectPeriod = onSelectPeriod,
            onToggleSeries = onToggleSeries,
            onClose = { fullscreen = false }
        )
        return@Surface
    }
    if (ratesFullscreen && selectedTab?.isData == true) {
        FreeRatesFullscreen(
            tab = selectedTab,
            state = state,
            onApplyRowPreference = onApplyRowPreference,
            onResetRowPreference = onResetRowPreference,
            onClose = { ratesFullscreen = false }
        )
        return@Surface
    }
    Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.statusBars)) {
        // The row and the pager come up with the restored selection, and not one frame before it.
        // `rememberPagerState` captures its initial page exactly once: built while the selection is
        // still unknown, it anchors on 달러 and then *reports that back* as its settled page —
        // overwriting the stored tab with one the user never chose. Waiting is what makes that
        // impossible, rather than a guard that has to stay ahead of the coroutine that races it.
        val selected = selectedTab ?: return@Column
        // S7 E5d: the bank alert preview lives here, above the pager, so that one owner holds it for the whole surface and
        // closes it when the owner or the settled tab changes. Fullscreen leaves this branch, and the preview with it.
        val hooks = currentPreviewHostHooks()
        FreeAlertPreviewHost(
            uid = state.uid,
            activeTab = selected,
            onSubscribe = onSubscribe,
            hide = hooks::hide,
            onEvent = hooks::onEvent,
            beforeDeliver = hooks::beforeDeliver,
            onContext = hooks::onContext
        ) { openPreview ->
            // S8-7: the tether alert preview's own host, for the same owner, selection and paywall, with its default seams.
            FreeSourceAlertPreviewHost(uid = state.uid, activeTab = selected, onSubscribe = onSubscribe) { openSourcePreview ->
                FreeComparisonAlertPreviewHost(uid = state.uid, activeTab = selected, onSubscribe = onSubscribe) { openComparisonPreview ->
                    FreeSnapshotTabs(selected, state, pageState, onSelectTab, onSelectPeriod, onToggleSeries,
                        onApplyRowPreference, onResetRowPreference, onExpand = { fullscreen = true },
                        onExpandRates = { ratesFullscreen = true }, onOpenSettings = onOpenSettings,
                        onSubscribe = onSubscribe, trialDuration = trialDuration,
                        onOpenComparisonPreview = openComparisonPreview,
                        onOpenSourcePreview = openSourcePreview, onOpenPreview = openPreview,
                        onPage = hooks::onPage)
                }
            }
        }
    }
    }
    }
    }
}

@Composable
private fun ColumnScope.FreeSnapshotTabs(
    selected: FreeTab,
    state: FreeSnapshotUiState,
    pageState: SaveableStateHolder,
    onSelectTab: (FreeTab) -> Unit,
    onSelectPeriod: (GraphPeriod) -> Unit,
    onToggleSeries: (String) -> Unit,
    onApplyRowPreference: (RateRowList, List<String>, List<String>, Set<String>) -> Unit,
    onResetRowPreference: ((RateRowList, List<String>, List<String>, Set<String>) -> Unit)?,
    onExpand: () -> Unit,
    onExpandRates: () -> Unit,
    onOpenSettings: () -> Unit,
    onSubscribe: () -> Unit,
    trialDuration: String?,
    onOpenComparisonPreview: FreeComparisonAlertPreviewOpener,
    onOpenSourcePreview: FreeSourceAlertPreviewOpener,
    onOpenPreview: FreeAlertPreviewOpener,
    onPage: (PreviewPageMount, Boolean) -> Unit
) {
    val tabs = FreeTab.entries
    val pagerState = rememberPagerState(initialPage = selected.ordinal) { tabs.size }

    // Two directions, one owner. A swipe reports only its *settled* page, so the selection — and
    // with it the one activated snapshot key — never lands on a tab the finger merely passed over.
    //
    // `drop(1)` discards the pager's opening report, which is never a choice anyone made: it is
    // whatever page the pager came up on. `rememberPagerState` saves and restores its page, and a
    // restore outranks `initialPage`, so after process death that opening report is the page from
    // the *last* process — and reporting it would overwrite the stored tab with it. The stored tab
    // is authoritative and the effect below is what moves the pager onto it.
    LaunchedEffect(pagerState) {
        snapshotFlow { pagerState.settledPage }
            .distinctUntilChanged()
            .drop(1)
            .collect { page -> tabs.getOrNull(page)?.let(onSelectTab) }
    }
    // P-4: a tab two or more pages away is jumped to, not swept to — an animated sweep composes and settles on every page in
    // between, and the free pages each read the selected tab's state. A neighbour still slides (iOS `LockedTabPicker`).
    LaunchedEffect(selected) {
        val distance = kotlin.math.abs(pagerState.currentPage - selected.ordinal)
        when {
            distance == 0 -> Unit
            distance == 1 -> pagerState.animateScrollToPage(selected.ordinal)
            else -> pagerState.scrollToPage(selected.ordinal)
        }
    }

    // Equal widths, not a scrolling row. Five two-character labels fit any phone, and letting the
    // row scroll centred 달러 and pushed 뉴스 and 유로 half off their edges. Deliberately the same
    // idiom as the premium topic tab row so the two surfaces do not drift apart.
    Row(
        Modifier.fillMaxWidth().padding(start = 12.dp, end = 4.dp).padding(top = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        tabs.forEach { tab ->
            val isSelected = tab == selected
            Column(
                modifier = Modifier.weight(1f).clickable { onSelectTab(tab) },
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Text(
                    text = tab.title,
                    // Polish r3: 13sp (was 14), the whole screen a step smaller as the user asked.
                    fontSize = 13.sp,
                    color = if (isSelected) PrimaryText else SecondaryText,
                    fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal
                )
                Spacer(Modifier.height(4.dp))
                Box(
                    Modifier.fillMaxWidth().height(2.dp)
                        .background(if (isSelected) Primary else Color.Transparent)
                )
            }
        }
        // P-75: settings at the end of the tab row, as iOS puts it, so no account header stands above the tab's content.
        // Polish r2 U7: iOS `SettingsButton`'s own image in its own colours, drawn at 20dp inside the 48dp touch target.
        IconButton(onClick = onOpenSettings, modifier = Modifier.testTag(FreeSnapshotTags.SETTINGS)) {
            Icon(painterResource(R.drawable.ic_settings), contentDescription = "설정", tint = Color.Unspecified,
                modifier = Modifier.size(20.dp))
        }
    }
    // P-1: the subscribe button floats over every page, 뉴스 included, as iOS floats it over its pager. Each page leaves
    // [FREE_CTA_CLEARANCE] at its end so its last row can still be scrolled clear of the button.
    Box(Modifier.fillMaxSize().weight(1f)) {
    HorizontalPager(
        state = pagerState,
        modifier = Modifier.fillMaxSize(),
        key = { tabs[it].name }
    ) { page ->
        pageState.SaveableStateProvider(tabs[page].name) {
        when (val tab = tabs[page]) {
            FreeTab.NEWS -> FreeNewsTab(isVisible = pagerState.settledPage == page, bottomClearance = FREE_CTA_CLEARANCE)
            // Every data tab reads the state for the *selected* one. An off-screen page holds no
            // snapshot of its own, which is why only the settled page is ever the one shown.
            else -> FreeSnapshotTabContent(
                tab = tab,
                state = if (tab == selected) state else FreeSnapshotUiState(uid = state.uid),
                isSelectedPage = tab == selected,
                onSelectPeriod = onSelectPeriod,
                onToggleSeries = onToggleSeries,
                onApplyRowPreference = onApplyRowPreference,
                onResetRowPreference = onResetRowPreference,
                onExpand = onExpand,
                onExpandRates = onExpandRates,
                onOpenComparisonPreview = { kind -> if (tab == selected) onOpenComparisonPreview.open(tab, kind, state.comparisonPreviewQuotes, state.comparisonPreviewAsOf) },
                onOpenSourcePreview = { if (tab == selected) onOpenSourcePreview.open(tab, state.sourcePreviewQuotes, state.sourcePreviewAsOf) },
                onOpenPreview = { onOpenPreview.open(tab, state.previewQuotes, state.previewAsOf) },
                onPage = onPage
            )
        }
        }
    }
    FreeSubscribeBar(
        trialDuration = trialDuration,
        onClick = onSubscribe,
        modifier = Modifier.align(Alignment.BottomCenter)
            .windowInsetsPadding(WindowInsets.navigationBars)
            .padding(horizontal = 24.dp, vertical = 12.dp)
    )
    }
}

/** What each free page leaves below its last row so the floating subscribe button never hides it (iOS 70pt). */
internal val FREE_CTA_CLEARANCE = 76.dp

/**
 * P-1 (iOS `floatingCTAWithGlass`): one capsule over the free pager. A trial the store offers this account is named — gift,
 * "{기간} 무료 체험 시작하기" — and otherwise the crown and 프리미엄 구독하기. Gold on a dark glass, an orange edge, a chevron.
 */
@Composable
internal fun FreeSubscribeBar(trialDuration: String?, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val gold = Brush.linearGradient(listOf(Color(0xFFFFD60A), Color(0xFFFF9F0A)))
    val capsule = RoundedCornerShape(percent = 50)
    Row(
        modifier = modifier.fillMaxWidth()
            .testTag(FreeSnapshotTags.SUBSCRIBE)
            .clip(capsule)
            .background(CardBackground.copy(alpha = 0.92f))
            .border(1.dp, Color(0xFFFF9F0A).copy(alpha = 0.5f), capsule)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 20.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Icon(
            if (trialDuration != null) Icons.Filled.CardGiftcard else Icons.Filled.WorkspacePremium,
            contentDescription = null,
            tint = Color(0xFFFFC20A),
            modifier = Modifier.size(20.dp)
        )
        Text(
            freeSubscribeTitle(trialDuration),
            modifier = Modifier.weight(1f),
            style = MaterialTheme.typography.bodyMedium.merge(androidx.compose.ui.text.TextStyle(brush = gold)),
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        Icon(Icons.Filled.ChevronRight, contentDescription = null, tint = Color(0xFFFF9F0A).copy(alpha = 0.7f), modifier = Modifier.size(18.dp))
    }
}

/** iOS `primaryCTATitle`. */
internal fun freeSubscribeTitle(trialDuration: String?): String =
    trialDuration?.let { "$it 무료 체험 시작하기" } ?: "프리미엄 구독하기"

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun FreeSnapshotTabContent(
    tab: FreeTab,
    state: FreeSnapshotUiState,
    isSelectedPage: Boolean,
    onSelectPeriod: (GraphPeriod) -> Unit,
    onToggleSeries: (String) -> Unit,
    onApplyRowPreference: (RateRowList, List<String>, List<String>, Set<String>) -> Unit,
    onResetRowPreference: ((RateRowList, List<String>, List<String>, Set<String>) -> Unit)?,
    onExpand: () -> Unit,
    onExpandRates: () -> Unit,
    onOpenComparisonPreview: (String) -> Unit,
    onOpenSourcePreview: () -> Unit,
    onOpenPreview: () -> Unit,
    onPage: (PreviewPageMount, Boolean) -> Unit
) {
    val visible = state.availability == FreeSnapshotAvailability.FRESH ||
        state.availability == FreeSnapshotAvailability.DELAYED
    // P-68: a table can stand while the selected period is still on its way; the chart card then stays too, saying so.
    val hasTable = state.tableAsOf != null

    // Held per page, inside the holder slice 5 put around each one: that makes the zoom this tab's
    // own, and carries it across the fullscreen trip that removes the pager. iOS gets the same two
    // properties from `.fullScreenCover` leaving the inline chart alive underneath.
    var zoom by rememberSaveable(stateSaver = GraphZoomStateSaver) {
        mutableStateOf(GraphZoomState())
    }
    // Changing period drops the window, as `resetZoom` does on iOS — but only on an actual change.
    // Keyed on entering composition it would also fire on the way back from fullscreen and undo
    // the very thing the holder just restored.
    var zoomedPeriod by rememberSaveable { mutableStateOf(state.period.name) }
    LaunchedEffect(state.period) {
        if (zoomedPeriod != state.period.name) {
            zoom = GraphZoomState()
            zoomedPeriod = state.period.name
        }
    }

    // Which list's sheet is open, if any. Held here rather than in the view model because it is a
    // fact about this screen being on screen, not about the user's data.
    var comparisonExpanded by remember { mutableStateOf(false) }
    var kimchiExpanded by remember { mutableStateOf(false) }
    var editing by rememberSaveable { mutableStateOf<RateRowList?>(null) }
    state.rowEditors.firstOrNull { it.list == editing }?.let { editor ->
        RateRowCustomizeSheet(
            editor = editor,
            onDismiss = { editing = null },
            onApply = { seeded, order, hidden ->
                onApplyRowPreference(editor.list, seeded, order, hidden)
                editing = null
            },
            onApplyReset = onResetRowPreference?.let { reset ->
                { defaults: List<String>, order: List<String>, hidden: Set<String> ->
                    reset(editor.list, defaults, order, hidden)
                    editing = null
                }
            }
        )
    }

    // The teaser's open flag is held by the page, not by its lazy item: an item's own `remember` goes with the item — scrolled
    // out of view, or moved to another index when the rows above it change or expire — while iOS keeps the section's `@State`
    // for as long as its view lives. Plain `remember` (D26, nothing saved): a new page, a remount or a restore starts collapsed.
    var previewExpanded by remember { mutableStateOf(false) }
    // S8-7: the tether teaser's open flag, held by the page for the same reason and with the same lifetime.
    var sourcePreviewExpanded by remember { mutableStateOf(false) }
    // The same composition's lifetime, told to the preview host's test seams: one new mount per composition, gone with it.
    val pageMount = remember { PreviewPageMount(tab) }
    DisposableEffect(pageMount) {
        onPage(pageMount, true)
        onDispose { onPage(pageMount, false) }
    }

    // The metrics are the *window's*, measured once at the screen's root as the paid screen does. Read from inside an item they
    // would be the content width — 40dp narrower here — and read inside the pager the height would lose the status bar and the
    // tab row; either moves a threshold by that much, which is invisible until a device lands between the two.
    val rateMetrics = LocalRateLayoutMetrics.current
    val navBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    LazyColumn(
        modifier = Modifier.fillMaxSize().padding(horizontal = 20.dp),
        contentPadding = PaddingValues(top = 12.dp, bottom = navBottom + FREE_CTA_CLEARANCE),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        item { FreeSnapshotHeader(tab, state) }
        if (visible || hasTable) {
            // U3 (iOS `FreeGraphView`): one card — the switches with the expand button at their end, the chart at the window's
            // chart height (P-26), and the period bar under it (P-21).
            item {
                Column(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(CardBackground)
                        .padding(rateMetrics.sectionPadding),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    FreeGraphToggleHeader(state, onToggleSeries) {
                        ExpandTileButton("그래프 전체화면", onExpand, Modifier.testTag(FreeSnapshotTags.GRAPH_EXPAND))
                    }
                    GraphSurface(
                        state,
                        Modifier.fillMaxWidth().padding(vertical = rateMetrics.graphVerticalPadding).height(rateMetrics.graphHeight),
                        zoom = zoom,
                        onZoom = { zoom = it }
                    )
                    PeriodTabBar(state.period, onSelectPeriod)
                }
            }
        } else {
            // Without the card the four periods still stand on their own: the selected one may be expired or not arrived
            // while another is there, and hiding them would strand the user on the one period they cannot see.
            item { PeriodTabBar(state.period, onSelectPeriod) }
        }
        if (hasTable) {
            if (state.rateSections.isEmpty()) {
                item { Text("표시할 환율 데이터가 없습니다.") }
            }
            state.rateSections.forEachIndexed { index, section ->
                item {
                    // U5: one line — the title with its customize button, then the table's own time and the expand
                    // button, on the first list only. The customize button is the way back: it sits on the heading rather
                    // than under the rows so that a list with nothing left to draw still has it.
                    RateTableHeader(
                        title = section.title,
                        timeText = state.tableTimeLabel.takeIf { index == 0 },
                        expanded = false,
                        onCustomize = state.rowEditors.firstOrNull { it.list == section.list }?.let { editor -> { editing = editor.list } },
                        onExpand = onExpandRates.takeIf { index == 0 },
                        modifier = Modifier.fillMaxWidth(),
                        expandModifier = Modifier.testTag(FreeSnapshotTags.RATES_EXPAND)
                    )
                }
                if (index == 0 && tab == FreeTab.JPY) {
                    item { Text(JPY_UNIT_CAPTION, color = SecondaryText, fontSize = 11.sp) }
                }
                if (section.rows.isEmpty()) {
                    item {
                        Text(
                            "모두 숨겨져 있습니다. 조정에서 다시 켤 수 있습니다.",
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                }
                section.rows.forEach { row ->
                    item(key = "${section.title}/${row.id}") {
                        // P-5: a double tap on the table opens the table's fullscreen, as iOS's `onTapGesture(count: 2)`.
                        Box(Modifier.pointerInput(onExpandRates) { detectTapGestures(onDoubleTap = { onExpandRates() }) }) {
                            RateBarRow(row, section.domain, metrics = rateMetrics)
                        }
                    }
                }
            }
        } else if (state.availability == FreeSnapshotAvailability.UNAVAILABLE) {
            item { FreeUnavailableCard(state) }
        }
        // S7 E5d (D26): outside `visible`, as on iOS — with no live snapshot the preview still opens, on empty quotes.
        if (tab in FREE_BANK_ALERT_PREVIEW_TABS) {
            item { FreeBankAlertPreviewSection(expanded = previewExpanded, onToggle = { previewExpanded = !previewExpanded }, onOpen = onOpenPreview) }
            item { FreeComparisonAlertPreviewSection(tab = tab, kind = COMPARISON_PREVIEW_ABSOLUTE, expanded = comparisonExpanded, onToggle = { comparisonExpanded = !comparisonExpanded }, onOpen = onOpenComparisonPreview) }
        }
        // S8-7 (D26 for 테더): the selected tether page only, outside `visible` like the bank teaser.
        if (tab == FreeTab.TETHER && isSelectedPage) {
            item { FreeSourceAlertPreviewSection(expanded = sourcePreviewExpanded, onToggle = { sourcePreviewExpanded = !sourcePreviewExpanded }, onOpen = onOpenSourcePreview) }
            item { FreeComparisonAlertPreviewSection(tab = tab, kind = COMPARISON_PREVIEW_SIGNED, expanded = kimchiExpanded, onToggle = { kimchiExpanded = !kimchiExpanded }, onOpen = onOpenComparisonPreview) }
            item { FreeComparisonAlertPreviewSection(tab = tab, kind = COMPARISON_PREVIEW_ABSOLUTE, expanded = comparisonExpanded, onToggle = { comparisonExpanded = !comparisonExpanded }, onOpen = onOpenComparisonPreview) }
        }
    }
}

/**
 * "달러 · USD/KRW" for a currency tab, the plain title otherwise.
 *
 * The yen tab says what its figures are per. The rows print a bare number, matching iOS and the
 * app's own paid rows, and 950 is meaningless without knowing whether it buys one yen or a
 * hundred. The unit left the row, so it has to be somewhere — this is the only heading every
 * figure below it belongs to.
 */
internal val FreeTab.heading: String
    get() = currency?.let {
        val unit = if (it == SupportedCurrency.JPY_KRW) " · 100엔당" else ""
        "$title · ${it.displayName}$unit"
    } ?: title

/** The yen table's unit. Its rows print a bare number, as iOS does, so the table says what the number buys. */
internal const val JPY_UNIT_CAPTION = "단위: 원 (100엔)"

private val Amber = Color(0xFFFF9F0A)

/**
 * U4 / P-6 / P-70 (iOS `FreeCurrencyTabView.header`, `FreeTetherTabView.header`): the first line of a free data tab.
 *
 * With a table, its time — "오후 3시 30분 기준", with 업데이트 지연 beside it once the answer is past the delay mark — on the
 * left, and on the right how often it changes and what the subscription adds, worded for currencies or for tether. With the
 * selected answer expired, only when it was last good: never its time as if it were current. Before anything has landed,
 * the plain waiting line.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun FreeSnapshotHeader(tab: FreeTab, state: FreeSnapshotUiState) {
    val time = state.headerTimeLabel
    val expired = state.expiredLabel
    when {
        // Polish r2 U1: iOS `HStack(alignment: .firstTextBaseline)` — the time and the first line on the right share a baseline,
        // and every text sets its own line height and tracking (footnote 13/18, caption 12/16, caption2 11/13) rather than
        // inheriting bodyLarge's 24sp line and 0.5sp tracking, which spread the two lines far apart.
        time != null -> Row(Modifier.fillMaxWidth().testTag(FreeSnapshotTags.HEADER)) {
            FlowRow(
                Modifier.weight(1f).alignByBaseline(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Text(
                    time,
                    modifier = Modifier.alignByBaseline(),
                    color = PrimaryText,
                    fontSize = 13.sp,
                    lineHeight = 18.sp,
                    letterSpacing = 0.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1
                )
                if (state.tableDelayed) {
                    Text(
                        "업데이트 지연",
                        modifier = Modifier.alignByBaseline().clip(RoundedCornerShape(percent = 50))
                            .background(Amber.copy(alpha = 0.18f)).padding(horizontal = 6.dp, vertical = 2.dp),
                        color = Amber,
                        fontSize = 11.sp,
                        lineHeight = 13.sp,
                        letterSpacing = 0.sp,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1
                    )
                }
            }
            Spacer(Modifier.width(8.dp))
            Column(Modifier.alignByBaseline(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("- 매시 30분 갱신", color = SecondaryText, fontSize = 12.sp, lineHeight = 16.sp, letterSpacing = 0.sp)
                Text(
                    if (tab == FreeTab.TETHER) "- 실시간 시세와 알림은 구독 시 제공" else "- 실시간 환율과 알림은 구독 시 제공",
                    color = SecondaryText,
                    fontSize = 12.sp,
                    lineHeight = 16.sp,
                    letterSpacing = 0.sp
                )
            }
        }
        expired != null -> Row(
            Modifier.fillMaxWidth().testTag(FreeSnapshotTags.HEADER),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Icon(Icons.Outlined.Schedule, contentDescription = null, tint = Amber, modifier = Modifier.size(16.dp))
            Text(expired, color = SecondaryText, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
        }
        else -> state.availability.missingChartNotice?.let { Text(it, Modifier.testTag(FreeSnapshotTags.HEADER)) }
    }
}

/** iOS `unavailableCard`: where the table was, the reason it is not there and when it was last good. */
@Composable
private fun FreeUnavailableCard(state: FreeSnapshotUiState) {
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(CardBackground).padding(vertical = 16.dp, horizontal = 12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Icon(Icons.Outlined.Schedule, contentDescription = null, tint = SecondaryText, modifier = Modifier.size(24.dp))
        Text(
            listOfNotNull("데이터를 일시적으로 불러올 수 없습니다", state.expiredLabel).joinToString("\n"),
            color = SecondaryText,
            textAlign = TextAlign.Center,
            style = MaterialTheme.typography.bodyMedium
        )
    }
}

/**
 * What the screen says in place of a chart it cannot draw.
 *
 * Inline it is the header's line before anything has landed, and the chart card's while a table held from another period
 * stands below it (P-68). Fullscreen keeps its chrome across a period change, so it can be holding the frame when the
 * answer turns out to be missing or expired — and there the same sentence goes where the chart was, from here, so the
 * two cannot come to disagree.
 */
private val FreeSnapshotAvailability.missingChartNotice: String?
    get() = when (this) {
        FreeSnapshotAvailability.AWAITING_SNAPSHOT -> "아직 표시할 스냅샷이 없습니다."
        FreeSnapshotAvailability.UNAVAILABLE -> "스냅샷이 만료되어 데이터를 표시할 수 없습니다."
        FreeSnapshotAvailability.FRESH, FreeSnapshotAvailability.DELAYED -> null
    }

/**
 * The graph, filling whatever it is given.
 *
 * Shared by the card and the fullscreen view so the two cannot drift: the empty-state wording in
 * particular has to say the same thing in both, and it distinguishes "you switched everything off"
 * from "this period has no data".
 */
@Composable
private fun GraphSurface(
    state: FreeSnapshotUiState,
    modifier: Modifier = Modifier,
    zoom: GraphZoomState = GraphZoomState(),
    onZoom: ((GraphZoomState) -> Unit)? = null,
    onSingleTap: (() -> Unit)? = null
) {
    val graph = state.graph
    if (graph == null) {
        // Empty space here reads as a chart that broke rather than one that is not there yet.
        Box(
            modifier.then(if (onSingleTap == null) Modifier else Modifier.clickable(onClick = onSingleTap)),
            contentAlignment = Alignment.Center
        ) {
            state.availability.missingChartNotice?.let { Text(it, textAlign = TextAlign.Center) }
        }
        return
    }
    GraphChart(
        prepared = graph,
        visibleIds = state.visibleSeriesIds,
        modifier = modifier,
        zoom = zoom,
        onZoom = onZoom,
        onSingleTap = onSingleTap,
        emptyMessage = if (state.seriesToggles.isNotEmpty() && state.seriesToggles.none { it.visible }) {
            "표시할 항목을 선택해 주세요."
        } else {
            "표시할 그래프 데이터가 없습니다."
        }
    )
}

/**
 * U3 (iOS `FreeGraphView.toggleHeader`): the series switches in the paid chart's groups and look, with [trailing] — the expand
 * or the close button — at their end. A switch is coloured as its line, so several lines in one frame stay attributable.
 */
@Composable
private fun FreeGraphToggleHeader(state: FreeSnapshotUiState, onToggle: (String) -> Unit, trailing: @Composable () -> Unit) {
    GraphToggleRow(
        groups = groupGraphToggles(state.seriesToggles, { it.seriesId }, { it.axisGroup }),
        trailing = trailing
    ) { series ->
        SourceToggleChip(
            label = GraphSeriesStyles.toggleLabelOf(series.seriesId, series.label),
            color = Color(GraphSeriesStyles.of(series.seriesId, series.label).colorHex),
            selected = series.visible,
            modifier = Modifier.toggleable(value = series.visible, role = Role.Checkbox) { onToggle(series.seriesId) },
            spokenLabel = series.label
        )
    }
}

/**
 * The graph with the chrome that changes it, and nothing else.
 *
 * The period bar and the toggles come along because changing either is the reason to be here; they
 * are bound to the same view model, so a period picked in fullscreen is still picked on the way
 * out. Everything else — tabs, rates, the subscribe button — is covered.
 */
@Composable
private fun FreeGraphFullscreen(
    state: FreeSnapshotUiState,
    onSelectPeriod: (GraphPeriod) -> Unit,
    onToggleSeries: (String) -> Unit,
    onClose: () -> Unit
) {
    BackHandler(onBack = onClose)
    // Fullscreen owns its zoom, and owning it here is what makes it start unzoomed every time.
    // `rememberSaveable` inside a composable that leaves the composition takes its entry with it,
    // so closing throws the zoom away while a rotation keeps it — which is what iOS gets for free
    // by presenting a **separate chart instance** over the inline one: fullscreen always opens at
    // full extent, and the inline zoom underneath is untouched by the trip.
    var zoom by rememberSaveable(stateSaver = GraphZoomStateSaver) {
        mutableStateOf(GraphZoomState())
    }
    // Same rule the card uses: a period change is a different chart, so the window from the old one
    // means nothing. Tracked by name because the effect must not fire on the way in.
    var zoomedPeriod by rememberSaveable { mutableStateOf(state.period.name) }
    LaunchedEffect(state.period) {
        if (zoomedPeriod != state.period.name) {
            zoom = GraphZoomState()
            zoomedPeriod = state.period.name
        }
    }
    Column(
        Modifier
            .fillMaxSize()
            .windowInsetsPadding(WindowInsets.safeDrawing)
            .padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // U3 (iOS `fullscreenGraphView`): the switches with the close button, the chart, then the period bar at the bottom.
        FreeGraphToggleHeader(state, onToggleSeries) {
            CloseCircleButton("전체화면 닫기", onClose, Modifier.testTag(FreeSnapshotTags.GRAPH_CLOSE))
        }

        // A tap anywhere leaves, on every period — but by two different mechanisms, because on 1일
        // the same finger might be starting a zoom.
        //
        // iOS switches on exactly this: its SwiftUI dismissal tap is turned off on 1일 with
        // `GestureMask(.subviews)` and the UIKit `singleTap.require(toFail: doubleTap)` takes over,
        // while every other period keeps the SwiftUI tap because no gesture overlay is mounted
        // (`GraphV2Section.swift`'s fullscreen view). The reason is recorded there as a measurement,
        // not a preference: a tap recogniser that fires on the first tap turned a fullscreen
        // double-tap zoom into a dismissal on iPadOS 17.
        //
        // Which mechanism runs is decided inside the chart, not here: a `clickable` put on this
        // modifier and the zoom loop end up as two nodes in one chain on the Canvas, and the inner
        // one cannot defer delivery to the outer one or un-consume what it took. Handing the chart the intent and letting it choose also covers
        // the two states that draw a message instead of a chart — split across this call site, a
        // fullscreen with no data was one early return away from having no way out but the button.
        GraphSurface(
            state,
            Modifier.fillMaxWidth().weight(1f),
            zoom = zoom,
            onZoom = { zoom = it },
            onSingleTap = onClose
        )
        PeriodTabBar(state.period, onSelectPeriod, Modifier.padding(bottom = 16.dp))
    }
}

/**
 * S7 E5d-J (`e5dj_design.claude.r3.md` §3.1): what the preview host and page test seams are fed with, read on each composition through
 * [currentPreviewHostHooks]. Each existing build type compiles the no-op accessor in `src/e5dHooksDefault/java`.
 * The planned local journey fixture will supply its own accessor instead. The screen's public signature, and the Root
 * and Route above it, stay as they are.
 */
internal interface PreviewHostHooks {
    /** Performs the hide it is handed. */
    suspend fun hide(realHide: suspend () -> Unit)

    fun onEvent(event: String)

    suspend fun beforeDeliver(origin: PreviewSignalOrigin)

    fun onContext(context: PreviewHostContext?)

    fun onPage(mount: PreviewPageMount, composed: Boolean)
}

/** The behaviour with no fixture: the real hide, exactly once, and nothing else. */
internal object NoPreviewHostHooks : PreviewHostHooks {
    override suspend fun hide(realHide: suspend () -> Unit) = realHide()

    override fun onEvent(event: String) = Unit

    override suspend fun beforeDeliver(origin: PreviewSignalOrigin) = Unit

    override fun onContext(context: PreviewHostContext?) = Unit

    override fun onPage(mount: PreviewPageMount, composed: Boolean) = Unit
}

/** One composition of a data tab's page, by identity: a new one for each mount, so two mounts of the same tab never match. */
internal class PreviewPageMount(val tab: FreeTab)

/** S10-7: test tags of the free surface. */
internal object FreeSnapshotTags {
    /** The tab row's settings button, the free surface's only way to settings, profile and sign-out. */
    const val SETTINGS = "free-settings"

    /** A data tab's first line: its basis time and the free plan's terms, the expired notice, or the waiting line. */
    const val HEADER = "free-header"

    /** The floating subscribe button over the pager. */
    const val SUBSCRIBE = "free-subscribe"

    /** The rates table's expand button on a data tab. */
    const val RATES_EXPAND = "free-rates-expand"

    /** The rates table's fullscreen. */
    const val RATES_FULLSCREEN = "free-rates-fullscreen"

    /** The close button of the rates table's fullscreen. */
    const val RATES_CLOSE = "free-rates-close"

    /** U3: the chart card's expand button. */
    const val GRAPH_EXPAND = "free-graph-expand"

    /** U3: the close button of the chart's fullscreen. */
    const val GRAPH_CLOSE = "free-graph-close"
}

/**
 * U5 / P-5 (iOS `fullscreenRatesView`): the table alone, its header in the expanded form — customize, the table's time, and
 * a close button where the expand button was. Back, that button or a double tap on the table closes it. A branch of the
 * surface like the chart's fullscreen: it reads the same state, so the customize sheet here edits the same lists, and a
 * table with nothing to show still has its way out.
 */
@Composable
private fun FreeRatesFullscreen(
    tab: FreeTab,
    state: FreeSnapshotUiState,
    onApplyRowPreference: (RateRowList, List<String>, List<String>, Set<String>) -> Unit,
    onResetRowPreference: ((RateRowList, List<String>, List<String>, Set<String>) -> Unit)?,
    onClose: () -> Unit
) {
    BackHandler(onBack = onClose)
    var editing by rememberSaveable { mutableStateOf<RateRowList?>(null) }
    state.rowEditors.firstOrNull { it.list == editing }?.let { editor ->
        RateRowCustomizeSheet(
            editor = editor,
            onDismiss = { editing = null },
            onApply = { seeded, order, hidden ->
                onApplyRowPreference(editor.list, seeded, order, hidden)
                editing = null
            },
            onApplyReset = onResetRowPreference?.let { reset ->
                { defaults: List<String>, order: List<String>, hidden: Set<String> ->
                    reset(editor.list, defaults, order, hidden)
                    editing = null
                }
            }
        )
    }
    BoxWithConstraints(Modifier.fillMaxSize().testTag(FreeSnapshotTags.RATES_FULLSCREEN)) {
        val metrics = RateLayoutMetrics.fromWindow(maxWidth, maxHeight)
        CompositionLocalProvider(LocalRateLayoutMetrics provides metrics) {
            Column(
                Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).padding(horizontal = 16.dp)
                    .pointerInput(onClose) { detectTapGestures(onDoubleTap = { onClose() }) }
            ) {
                if (state.rateSections.isEmpty()) {
                    RateTableHeader(
                        title = "",
                        timeText = state.tableTimeLabel,
                        expanded = true,
                        onCustomize = null,
                        onExpand = onClose,
                        modifier = Modifier.fillMaxWidth(),
                        expandModifier = Modifier.testTag(FreeSnapshotTags.RATES_CLOSE)
                    )
                    Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
                        // Expiry while it is open is named as on the list, as iOS keeps its expired card under the cover.
                        if (state.availability == FreeSnapshotAvailability.UNAVAILABLE) FreeUnavailableCard(state)
                        else Text("표시할 환율 데이터가 없습니다.", color = SecondaryText)
                    }
                    return@Column
                }
                // S10-30 (iOS `fullscreenRatesView`): the first list's header stays at the top, and the rest is centred in the
                // height under it at the list's own 16dp — the spacing the table has before it is expanded. A list too tall to
                // fit scrolls under the header, which keeps the way out in sight.
                @Composable
                fun header(index: Int, section: FreeSnapshotRateSection) = RateTableHeader(
                    title = section.title,
                    timeText = state.tableTimeLabel.takeIf { index == 0 },
                    expanded = true,
                    onCustomize = state.rowEditors.firstOrNull { it.list == section.list }
                        ?.let { editor -> { editing = editor.list } },
                    onExpand = onClose.takeIf { index == 0 },
                    modifier = Modifier.fillMaxWidth(),
                    expandModifier = Modifier.testTag(FreeSnapshotTags.RATES_CLOSE)
                )
                header(0, state.rateSections.first())
                LazyColumn(
                    Modifier.fillMaxWidth().weight(1f),
                    contentPadding = PaddingValues(vertical = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically)
                ) {
                    state.rateSections.forEachIndexed { index, section ->
                        if (index > 0) item { header(index, section) }
                        if (index == 0 && tab == FreeTab.JPY) {
                            item { Text(JPY_UNIT_CAPTION, color = SecondaryText, fontSize = 11.sp) }
                        }
                        if (section.rows.isEmpty()) {
                            item { Text("모두 숨겨져 있습니다. 조정에서 다시 켤 수 있습니다.", style = MaterialTheme.typography.bodySmall) }
                        }
                        section.rows.forEach { row ->
                            item(key = "${section.title}/${row.id}") { RateBarRow(row, section.domain, metrics = metrics) }
                        }
                    }
                }
            }
        }
    }
}
