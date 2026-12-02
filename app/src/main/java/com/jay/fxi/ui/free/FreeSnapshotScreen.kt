package com.jay.fxi.ui.free

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.runtime.CompositionLocalProvider
import com.jay.fxi.ui.rates.view.RateBarRow
import com.jay.fxi.ui.rates.view.RateRowCustomizeSheet
import com.jay.fxi.ui.theme.LocalRateLayoutMetrics
import com.jay.fxi.ui.theme.RateLayoutMetrics
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.SaveableStateHolder
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextAlign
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
import com.jay.fxi.ui.graph.GraphZoomState
import com.jay.fxi.ui.graph.GraphZoomStateSaver
import com.jay.fxi.ui.theme.Background
import com.jay.fxi.ui.theme.Primary
import com.jay.fxi.ui.theme.PrimaryText
import com.jay.fxi.ui.theme.SecondaryText
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop

/**
 * Renders sanitized hourly data only. No live tail, request status inference, or premium VM.
 *
 * S10-7: [onOpenSettings] is the header's settings button. Sign-out is reached through settings → profile, as on iOS; the
 * header has no sign-out of its own.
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
    userInfo: UserInfo? = null,
    modifier: Modifier = Modifier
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

    // The flag belongs to the tab it was opened from, and only a tab with a graph can open it. If a
    // restore ever lands on 뉴스 while it is set, drop it — otherwise the next data tab the user
    // opens would arrive already in fullscreen, which they never asked for.
    val selectedTab = state.selectedTab
    LaunchedEffect(selectedTab) { if (selectedTab != null && !selectedTab.isData) fullscreen = false }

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
    val pageState = rememberSaveableStateHolder()

    Surface(color = Background, contentColor = PrimaryText, modifier = modifier.fillMaxSize()) {
    if (fullscreen && selectedTab?.isData == true) {
        FreeGraphFullscreen(
            tab = selectedTab,
            state = state,
            onSelectPeriod = onSelectPeriod,
            onToggleSeries = onToggleSeries,
            onClose = { fullscreen = false }
        )
        return@Surface
    }
    Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.statusBars)) {
        Row(
            Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp, top = 12.dp),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column(Modifier.weight(1f)) {
                Text("무료 · 시간별 스냅샷", style = MaterialTheme.typography.bodyMedium)
                (userInfo?.displayName ?: userInfo?.email)?.let {
                    Text(it, style = MaterialTheme.typography.bodySmall)
                }
            }
            IconButton(onClick = onOpenSettings, modifier = Modifier.testTag(FreeSnapshotTags.SETTINGS)) {
                Icon(Icons.Default.Settings, contentDescription = "설정")
            }
        }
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
                        onApplyRowPreference, onExpand = { fullscreen = true }, onSubscribe = onSubscribe,
                        onOpenComparisonPreview = openComparisonPreview,
                        onOpenSourcePreview = openSourcePreview, onOpenPreview = openPreview,
                        onPage = hooks::onPage)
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
    onExpand: () -> Unit,
    onSubscribe: () -> Unit,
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
    LaunchedEffect(selected) {
        if (pagerState.currentPage != selected.ordinal) pagerState.animateScrollToPage(selected.ordinal)
    }

    // Equal widths, not a scrolling row. Five two-character labels fit any phone, and letting the
    // row scroll centred 달러 and pushed 뉴스 and 유로 half off their edges. Deliberately the same
    // idiom as the premium topic tab row so the two surfaces do not drift apart.
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 12.dp).padding(top = 4.dp),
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
                    fontSize = 14.sp,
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
    }
    HorizontalPager(
        state = pagerState,
        modifier = Modifier.fillMaxSize().weight(1f),
        key = { tabs[it].name }
    ) { page ->
        pageState.SaveableStateProvider(tabs[page].name) {
        when (val tab = tabs[page]) {
            FreeTab.NEWS -> FreeNewsTab(isVisible = pagerState.settledPage == page)
            // Every data tab reads the state for the *selected* one. An off-screen page holds no
            // snapshot of its own, which is why only the settled page is ever the one shown.
            else -> FreeSnapshotTabContent(
                tab = tab,
                state = if (tab == selected) state else FreeSnapshotUiState(uid = state.uid),
                isSelectedPage = tab == selected,
                onSelectPeriod = onSelectPeriod,
                onToggleSeries = onToggleSeries,
                onApplyRowPreference = onApplyRowPreference,
                onExpand = onExpand,
                onSubscribe = onSubscribe,
                onOpenComparisonPreview = { kind -> if (tab == selected) onOpenComparisonPreview.open(tab, kind, state.comparisonPreviewQuotes, state.comparisonPreviewAsOf) },
                onOpenSourcePreview = { if (tab == selected) onOpenSourcePreview.open(tab, state.sourcePreviewQuotes, state.sourcePreviewAsOf) },
                onOpenPreview = { onOpenPreview.open(tab, state.previewQuotes, state.previewAsOf) },
                onPage = onPage
            )
        }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun FreeSnapshotTabContent(
    tab: FreeTab,
    state: FreeSnapshotUiState,
    isSelectedPage: Boolean,
    onSelectPeriod: (GraphPeriod) -> Unit,
    onToggleSeries: (String) -> Unit,
    onApplyRowPreference: (RateRowList, List<String>, List<String>, Set<String>) -> Unit,
    onExpand: () -> Unit,
    onSubscribe: () -> Unit,
    onOpenComparisonPreview: (String) -> Unit,
    onOpenSourcePreview: () -> Unit,
    onOpenPreview: () -> Unit,
    onPage: (PreviewPageMount, Boolean) -> Unit
) {
    val visible = state.availability == FreeSnapshotAvailability.FRESH ||
        state.availability == FreeSnapshotAvailability.DELAYED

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

    // The metrics are the *window's*, measured outside the list. Read from inside an item they
    // would be the content width — 40dp narrower here — and the phone/tablet threshold would move
    // by that much, which is invisible until a device lands between the two.
    BoxWithConstraints(Modifier.fillMaxSize()) {
    val rateMetrics = RateLayoutMetrics.fromWindow(maxWidth, maxHeight)
    CompositionLocalProvider(LocalRateLayoutMetrics provides rateMetrics) {
    LazyColumn(
        modifier = Modifier.fillMaxSize().padding(horizontal = 20.dp),
        contentPadding = WindowInsets.navigationBars.asPaddingValues(),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        item {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(tab.heading, style = MaterialTheme.typography.headlineSmall)
                state.asOfLabel?.let { Text("기준시각 $it", style = MaterialTheme.typography.bodySmall) }
                when (state.availability) {
                    FreeSnapshotAvailability.FRESH -> FreshnessBadge("정상", delayed = false)
                    FreeSnapshotAvailability.DELAYED -> {
                        FreshnessBadge("지연", delayed = true)
                        Text("업데이트가 지연되어 마지막 스냅샷을 표시합니다.")
                    }
                    FreeSnapshotAvailability.AWAITING_SNAPSHOT,
                    FreeSnapshotAvailability.UNAVAILABLE ->
                        state.availability.missingChartNotice?.let { Text(it) }
                }
            }
        }
        // Outside `visible`: the four periods stay reachable while the selected one is expired or
        // has not arrived. Hiding them would strand the user on the one period they cannot see.
        item { PeriodTabBar(state.period, onSelectPeriod) }
        if (visible) {
            item { Text("환율 추이", style = MaterialTheme.typography.titleMedium) }
            if (state.seriesToggles.isNotEmpty()) {
                item { SeriesToggles(state.seriesToggles, onToggleSeries) }
            }
            item {
                Card(Modifier.fillMaxWidth()) {
                    Column {
                        Row(
                            Modifier.fillMaxWidth().padding(end = 4.dp, top = 4.dp),
                            horizontalArrangement = Arrangement.End
                        ) {
                            TextButton(onClick = onExpand) { Text("전체화면") }
                        }
                        GraphSurface(
                            state,
                            Modifier.fillMaxWidth().height(220.dp).padding(12.dp),
                            zoom = zoom,
                            onZoom = { zoom = it }
                        )
                    }
                }
            }
            if (state.rateSections.isEmpty()) {
                item { Text("표시할 환율 데이터가 없습니다.") }
            }
            state.rateSections.forEach { section ->
                item {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            section.title,
                            modifier = Modifier.weight(1f),
                            style = MaterialTheme.typography.titleMedium
                        )
                        // The way back. It sits on the heading rather than under the rows so that a
                        // list with nothing left to draw still has it — that is the case where it
                        // matters most.
                        state.rowEditors.firstOrNull { it.list == section.list }?.let { editor ->
                            TextButton(onClick = { editing = editor.list }) { Text("조정") }
                        }
                    }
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
                        RateBarRow(row, section.domain, metrics = rateMetrics)
                    }
                }
            }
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
        item {
            Button(onClick = onSubscribe, modifier = Modifier.fillMaxWidth().padding(vertical = 12.dp)) {
                Text("프리미엄 구독")
            }
        }
    }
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

@Composable
private fun FreshnessBadge(label: String, delayed: Boolean) {
    Surface(
        color = if (delayed) MaterialTheme.colorScheme.tertiaryContainer else MaterialTheme.colorScheme.secondaryContainer,
        shape = MaterialTheme.shapes.small
    ) {
        Text(label, modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp))
    }
}

/**
 * What the screen says in place of a chart it cannot draw.
 *
 * Inline this only ever reaches the header, because the chart card is not built at all unless the
 * snapshot is FRESH or DELAYED. Fullscreen keeps its chrome across a period change, so it can be
 * holding the frame when the answer turns out to be missing or expired — and there the same
 * sentence goes where the chart was, from here, so the two cannot come to disagree.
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

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SeriesToggles(toggles: List<FreeSeriesToggle>, onToggle: (String) -> Unit) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        toggles.forEach { series ->
            FilterChip(
                selected = series.visible,
                onClick = { onToggle(series.seriesId) },
                label = { Text(series.label) },
                // The line's own colour. Without it several lines in one frame are unattributable
                // — the per-series cards used to carry the name, and merging them took that away.
                leadingIcon = {
                    Box(
                        Modifier
                            .size(10.dp)
                            .background(
                                Color(GraphSeriesStyles.of(series.seriesId, series.label).colorHex),
                                CircleShape
                            )
                    )
                }
            )
        }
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
    tab: FreeTab,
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
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(tab.heading, style = MaterialTheme.typography.titleMedium)
            TextButton(onClick = onClose) { Text("닫기") }
        }
        PeriodTabBar(state.period, onSelectPeriod)
        if (state.seriesToggles.isNotEmpty()) SeriesToggles(state.seriesToggles, onToggleSeries)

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
    /** The header's settings button, the free surface's only way to settings, profile and sign-out. */
    const val SETTINGS = "free-settings"
}
