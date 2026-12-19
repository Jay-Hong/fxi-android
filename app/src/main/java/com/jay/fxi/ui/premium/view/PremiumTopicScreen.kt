package com.jay.fxi.ui.premium.view

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jay.fxi.R
import com.jay.fxi.data.remote.TopicDisplayOwner
import com.jay.fxi.domain.model.FreeTab
import com.jay.fxi.domain.model.RateRowList
import com.jay.fxi.ui.free.JPY_UNIT_CAPTION
import com.jay.fxi.ui.free.RateRowEditor
import com.jay.fxi.ui.premium.PremiumTopicScreenBanner
import com.jay.fxi.ui.premium.PremiumTopicScreenState
import com.jay.fxi.ui.premium.PremiumTopicUiState
import com.jay.fxi.ui.premium.graph.GraphV2Fullscreen
import com.jay.fxi.ui.premium.graph.GraphV2Section
import com.jay.fxi.ui.rates.RateRowsView
import com.jay.fxi.ui.rates.view.RateBarRow
import com.jay.fxi.ui.rates.view.RateRowCustomizeSheet
import com.jay.fxi.ui.rates.view.RateTableHeader
import com.jay.fxi.ui.theme.Background
import com.jay.fxi.ui.theme.LocalRateLayoutMetrics
import com.jay.fxi.ui.theme.Primary
import com.jay.fxi.ui.theme.PrimaryText
import com.jay.fxi.ui.theme.RateLayoutMetrics
import com.jay.fxi.ui.theme.SecondaryText
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first

/**
 * R4-c C3c-2: the premium topic screen's layout — five tabs in a pager, the status line, the selected tab's rows, the row sheet,
 * the rate fullscreen and the news slot. It draws [state] as given and reports only confirmed user actions through the Root route.
 */
@Composable
internal fun PremiumTopicScreen(
    state: PremiumTopicScreenState,
    onUserTabSelected: (TopicDisplayOwner, FreeTab) -> Unit,
    onRetryConnection: (TopicDisplayOwner) -> Unit,
    onRetryTopics: (TopicDisplayOwner, FreeTab) -> Unit,
    onApplyRows: (owner: TopicDisplayOwner, tab: FreeTab, list: RateRowList, seeded: List<String>, order: List<String>, hidden: Set<String>) -> Unit,
    onOpenSettings: () -> Unit,
    newsContent: @Composable (isTabVisible: Boolean) -> Unit,
    modifier: Modifier = Modifier,
    graphSlot: PremiumFxGraphSlot? = null,
    /** S8-5b: the slot gets the tab and a check, read at the moment of a click, that neither fullscreen is shown. */
    belowRates: (@Composable (FreeTab, () -> Boolean) -> Unit)? = null,
    /** S10-30: 기본값으로 초기화 followed by 완료 in the row sheet, with the default order in place of the seed. Null hides the menu. */
    onResetRows: ((TopicDisplayOwner, FreeTab, RateRowList, List<String>, List<String>, Set<String>) -> Unit)? = null
) {
    val owner = state.ui.owner
    val selectedTab = state.ui.selectedTab
    // A length-prefixed UID keeps all three owner components in an unambiguous Bundle key.
    val ownerKey = owner?.let {
        "${it.identity.uid.length}:${it.identity.uid}:${it.identity.authGeneration}:${it.grantEpoch}"
    }
    val ownerState = rememberSaveableStateHolder()
    var savedOwnerKey by rememberSaveable { mutableStateOf(ownerKey) }
    SideEffect {
        if (savedOwnerKey != ownerKey) {
            // After the old provider has disposed, discard its saved pages and overlays too.
            savedOwnerKey?.let(ownerState::removeState)
            savedOwnerKey = ownerKey
        }
    }

    Surface(modifier = modifier.fillMaxSize(), color = Background, contentColor = PrimaryText) {
        if (owner != null && ownerKey != null && selectedTab != null) {
            // The provider starts a fresh composition per owner key, so nothing remembered crosses owners.
            ownerState.SaveableStateProvider(ownerKey) {
                PremiumTopicOwnedScreen(state, owner, selectedTab, onUserTabSelected, onRetryConnection,
                    onRetryTopics, onApplyRows, onOpenSettings, newsContent, graphSlot, belowRates, onResetRows)
            }
        }
    }
}

private data class PremiumTopicEdit(val owner: TopicDisplayOwner, val tab: FreeTab, val editor: RateRowEditor)
private enum class PremiumTopicOverlay { NONE, RATES, GRAPH }

@Composable
private fun PremiumTopicOwnedScreen(
    state: PremiumTopicScreenState,
    owner: TopicDisplayOwner,
    selectedTab: FreeTab,
    onUserTabSelected: (TopicDisplayOwner, FreeTab) -> Unit,
    onRetryConnection: (TopicDisplayOwner) -> Unit,
    onRetryTopics: (TopicDisplayOwner, FreeTab) -> Unit,
    onApplyRows: (TopicDisplayOwner, FreeTab, RateRowList, List<String>, List<String>, Set<String>) -> Unit,
    onOpenSettings: () -> Unit,
    newsContent: @Composable (Boolean) -> Unit,
    graphSlot: PremiumFxGraphSlot?,
    belowRates: (@Composable (FreeTab, () -> Boolean) -> Unit)?,
    onResetRows: ((TopicDisplayOwner, FreeTab, RateRowList, List<String>, List<String>, Set<String>) -> Unit)?
) {
    val tabs = FreeTab.entries
    val pager = rememberPagerState(initialPage = selectedTab.ordinal) { tabs.size }
    val pages = rememberSaveableStateHolder()
    val currentTab by rememberUpdatedState(selectedTab)
    val reportSelection by rememberUpdatedState(onUserTabSelected)
    var gestureActive by remember { mutableStateOf(false) }
    var fullscreen by rememberSaveable { mutableStateOf(false) }
    var overlayTab by rememberSaveable { mutableStateOf(selectedTab.name) }
    // K1: a change of KRX access, or a KRX row arriving or leaving, closes a sheet opened over the earlier rows.
    val offersKrx = state.ui.rowEditors.any { list -> list.entries.any { it.code == "krx" } }
    var editing by remember(state.ui.rowAccess, offersKrx) { mutableStateOf<PremiumTopicEdit?>(null) }

    // Observe only for invalidation; one fresh answer drives this render's graph, overlay and pager.
    val graph = graphSlot?.let { slot ->
        val observed by slot.state.collectAsState()
        observed.let { slot.acceptedState(owner, selectedTab) }
    }
    fun overlayFor(graphFullscreen: Boolean): PremiumTopicOverlay = when {
        graphFullscreen -> PremiumTopicOverlay.GRAPH
        fullscreen && currentTab.isData -> PremiumTopicOverlay.RATES
        else -> PremiumTopicOverlay.NONE
    }
    val overlay = overlayFor(graph?.fullscreenToken != null)
    // S8-5b: read when called, never the value of the last render: the rate fullscreen state and the slot's accepted graph.
    // Each overlay entry, and any check that finds one shown, ends the tether slot's session for good; the slot's content is
    // keyed by that session, so a return draws a new one.
    val liveOwner by rememberUpdatedState(owner)
    val liveGraphSlot by rememberUpdatedState(graphSlot)
    var overlayEpoch by remember { mutableStateOf(0L) }
    val overlayTicket = overlayEpoch
    val overlayClearNow: () -> Boolean = {
        val clear = overlayFor(liveGraphSlot?.acceptedState(liveOwner, currentTab)?.fullscreenToken != null) == PremiumTopicOverlay.NONE
        if (!clear && overlayTicket == overlayEpoch) overlayEpoch++
        clear && overlayTicket == overlayEpoch
    }
    SideEffect {
        // An externally published graph fullscreen replaces, rather than suspends, the rate layer.
        if (overlay == PremiumTopicOverlay.GRAPH) fullscreen = false
    }
    // The tether graph's fullscreen entry ends the slot's session once the holder has taken it. Remembered, so the graph sees
    // the same actions on every frame.
    val graphActions = remember(graphSlot?.actions, selectedTab) {
        graphSlot?.actions?.let { original ->
            if (selectedTab != FreeTab.TETHER) original else original.copy(enterFullscreen = { token ->
                original.enterFullscreen(token)
                if (liveGraphSlot?.acceptedState(liveOwner, currentTab)?.fullscreenToken != null) overlayEpoch++
            })
        }
    }

    LaunchedEffect(pager) {
        var drag: DragInteraction.Start? = null
        var startPage = pager.settledPage
        pager.interactionSource.interactions.collectLatest { interaction ->
            when (interaction) {
                is DragInteraction.Start -> {
                    drag = interaction
                    startPage = pager.settledPage
                    gestureActive = true
                }
                is DragInteraction.Stop -> if (interaction.start == drag) {
                    // Stop is emitted before the fling starts. Cross a frame before awaiting its final settle.
                    withFrameNanos { }
                    snapshotFlow { pager.isScrollInProgress }.first { !it }
                    val landed = pager.settledPage
                    drag = null
                    gestureActive = false
                    if (landed != startPage) reportSelection(owner, tabs[landed])
                }
                is DragInteraction.Cancel -> if (interaction.start == drag) {
                    withFrameNanos { }
                    snapshotFlow { pager.isScrollInProgress }.first { !it }
                    drag = null
                    gestureActive = false
                    pager.scrollToPage(currentTab.ordinal)
                }
                else -> Unit
            }
        }
    }
    LaunchedEffect(selectedTab) {
        if (gestureActive) {
            snapshotFlow { gestureActive }.first { !it }
            // Allow the final user report to be answered before applying a deferred focus correction.
            withFrameNanos { }
        }
        pager.scrollToPage(currentTab.ordinal)
    }
    LaunchedEffect(selectedTab) {
        if (overlayTab != selectedTab.name) {
            editing = null
            fullscreen = false
            overlayTab = selectedTab.name
        }
    }

    val openEditor: (RateRowEditor) -> Unit = { editing = PremiumTopicEdit(owner, selectedTab, it) }
    val ratesEmpty = state.banner.ratesEmpty(state.ui.tableQuotesArrived)
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val metrics = RateLayoutMetrics.fromWindow(maxWidth, maxHeight)
        CompositionLocalProvider(LocalRateLayoutMetrics provides metrics) {
            Column(Modifier.fillMaxSize().then(
                if (overlay != PremiumTopicOverlay.NONE) Modifier.clearAndSetSemantics {} else Modifier
            ).windowInsetsPadding(WindowInsets.statusBars)) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    tabs.forEach { tab ->
                        val isSelected = selectedTab == tab
                        Column(
                            Modifier.weight(1f).testTag(PremiumTopicTags.tab(tab))
                                .semantics { selected = isSelected }
                                .clickable { onUserTabSelected(owner, tab) }
                                .padding(vertical = 10.dp),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            // Polish r3: 13sp (was 14), the whole screen a step smaller as the user asked.
                            Text(tab.title, fontSize = 13.sp, color = if (isSelected) PrimaryText else SecondaryText,
                                fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal)
                            Spacer(Modifier.height(4.dp))
                            Box(Modifier.fillMaxWidth().height(2.dp).background(if (isSelected) Primary else Color.Transparent))
                        }
                    }
                    // Polish r2 U7: iOS `SettingsButton`'s own image in its own colours, drawn at 20dp inside the 48dp target.
                    IconButton(onClick = onOpenSettings, modifier = Modifier.testTag(PremiumTopicTags.SETTINGS)) {
                        Icon(painterResource(R.drawable.ic_settings), contentDescription = "설정", tint = Color.Unspecified,
                            modifier = Modifier.size(20.dp))
                    }
                }
                state.banner?.let { banner ->
                    Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(banner.text, Modifier.testTag(PremiumTopicTags.BANNER), style = MaterialTheme.typography.bodySmall)
                            state.updatedText?.let {
                                Text(it, Modifier.testTag(PremiumTopicTags.BANNER_TIME), style = MaterialTheme.typography.bodySmall)
                            }
                        }
                        banner.action?.let {
                            TextButton(onClick = {
                                when (banner) {
                                    PremiumTopicScreenBanner.Failed -> onRetryConnection(owner)
                                    is PremiumTopicScreenBanner.Topic -> onRetryTopics(owner, selectedTab)
                                    else -> Unit
                                }
                            }, modifier = Modifier.testTag(PremiumTopicTags.BANNER_ACTION)) {
                                Text(it)
                            }
                        }
                    }
                }
                HorizontalPager(state = pager, modifier = Modifier.weight(1f).testTag(PremiumTopicTags.PAGER),
                    key = { tabs[it].name }, userScrollEnabled = overlay == PremiumTopicOverlay.NONE && editing == null) { page ->
                    val tab = tabs[page]
                    pages.SaveableStateProvider(tab.name) {
                        if (tab == FreeTab.NEWS) {
                            newsContent(pager.settledPage == page)
                        } else {
                            // Keep each page's position even while it has no accepted rows to draw.
                            val scroll = rememberScrollState()
                            if (tab == selectedTab) {
                                PremiumTopicRates(state.ui, state.tableTimeText, ratesEmpty, scroll, fullscreen = false,
                                    onRetry = { onRetryConnection(owner) }, onToggleFullscreen = {
                                    if (!fullscreen && tab == FreeTab.TETHER) overlayEpoch++
                                    fullscreen = true
                                },
                                    onOpenEditor = openEditor, graphContent = if (graph != null && graphActions != null) {
                                        { GraphV2Section(graph, graphActions, hostExposed = overlay == PremiumTopicOverlay.NONE) }
                                    } else null, belowRates = belowRates?.takeIf { overlay == PremiumTopicOverlay.NONE }?.let { content ->
                                        { key(if (tab == FreeTab.TETHER) overlayTicket else 0L) { content(tab, overlayClearNow) } }
                                    })
                            } else {
                                Box(Modifier.fillMaxSize())
                            }
                        }
                    }
                }
            }
            if (overlay == PremiumTopicOverlay.RATES) {
                BackHandler(enabled = editing == null) { fullscreen = false }
                Surface(Modifier.fillMaxSize().testTag(PremiumTopicTags.FULLSCREEN_LAYER)
                    .pointerInput(Unit) { detectTapGestures(onDoubleTap = { fullscreen = false }) },
                    color = Background, contentColor = PrimaryText) {
                    PremiumTopicRates(state.ui, state.tableTimeText, ratesEmpty, rememberScrollState(), fullscreen = true,
                        onRetry = { onRetryConnection(owner) }, onToggleFullscreen = { fullscreen = false }, onOpenEditor = openEditor,
                        modifier = Modifier.windowInsetsPadding(WindowInsets.statusBars))
                }
            }
            if (overlay == PremiumTopicOverlay.GRAPH && graph != null && graphActions != null) {
                // Non-clickable Surface blocks hits in its margin without adding a dismiss gesture.
                Surface(Modifier.fillMaxSize().testTag(PremiumTopicTags.GRAPH_LAYER),
                    color = Background, contentColor = PrimaryText) {
                    GraphV2Fullscreen(graph, graphActions)
                }
            }
            editing?.takeIf { it.owner == owner && it.tab == selectedTab }?.let { edit ->
                RateRowCustomizeSheet(editor = edit.editor, onDismiss = { editing = null },
                    onApply = { seeded, order, hidden ->
                        editing = null
                        onApplyRows(edit.owner, edit.tab, edit.editor.list, seeded, order, hidden)
                    },
                    onApplyReset = onResetRows?.let { reset ->
                        { defaults: List<String>, order: List<String>, hidden: Set<String> ->
                            editing = null
                            reset(edit.owner, edit.tab, edit.editor.list, defaults, order, hidden)
                        }
                    })
            }
        }
    }
}

@Composable
private fun PremiumTopicRates(
    ui: PremiumTopicUiState,
    timeText: String?,
    empty: PremiumRatesEmpty,
    scroll: ScrollState,
    fullscreen: Boolean,
    onRetry: () -> Unit,
    onToggleFullscreen: () -> Unit,
    onOpenEditor: (RateRowEditor) -> Unit,
    modifier: Modifier = Modifier,
    graphContent: (@Composable () -> Unit)? = null,
    /** S5: the stable slot after the rates in the same scroll flow (S8/S9 fill it); the rate fullscreen never gets it. */
    belowRates: (@Composable () -> Unit)? = null
) {
    val metrics = LocalRateLayoutMetrics.current
    // With anything above or below the rates, the whole page scrolls as one; otherwise the rates scroll on their own.
    val pageScrolls = graphContent != null || belowRates != null
    // S10-30 (iOS `fullscreenRatesView`): the fullscreen keeps the first list's header at the top and centres the rest in the
    // height under it, at the page's own row spacing. A list too tall to fit scrolls under the header and its close button.
    val pinned = fullscreen && ui.rateSections.isNotEmpty()

    /** U5 (iOS `ratesSection` header): the title with its customize button, then — on the first list only — the table's time and the fullscreen button. */
    @Composable
    fun header(index: Int, section: RateRowsView, modifier: Modifier = Modifier) {
        val editor = ui.rowEditors.firstOrNull { it.list == section.list }
        val first = index == 0 && !fullscreen
        RateTableHeader(
            title = section.title,
            timeText = timeText.takeIf { index == 0 },
            expanded = fullscreen,
            onCustomize = editor?.let { { onOpenEditor(it) } },
            onExpand = onToggleFullscreen.takeIf { index == 0 },
            modifier = modifier.fillMaxWidth(),
            titleModifier = if (first) Modifier.testTag(PremiumTopicTags.HEADING) else Modifier,
            customizeModifier = editor?.let { Modifier.testTag(PremiumTopicTags.customize(it.list)) } ?: Modifier,
            timeModifier = if (first) Modifier.testTag(PremiumTopicTags.TABLE_TIME) else Modifier,
            expandModifier = Modifier.testTag(
                if (fullscreen) PremiumTopicTags.FULLSCREEN_CLOSE else PremiumTopicTags.FULLSCREEN)
        )
    }

    Column(modifier.fillMaxSize()
        .then(if (pageScrolls && !fullscreen) Modifier.testTag(PremiumTopicTags.PAGE_SCROLL) else Modifier)
        .then(if (pageScrolls) Modifier.verticalScroll(scroll) else Modifier)) {
        graphContent?.invoke()
        if (pinned) {
            key(ui.rateSections.first().asset, ui.rateSections.first().list) {
                // The side insets the rates below take for themselves: in landscape the navigation bar can sit by the close button.
                header(0, ui.rateSections.first(),
                    Modifier.windowInsetsPadding(WindowInsets.navigationBars.only(WindowInsetsSides.Horizontal))
                        .padding(horizontal = metrics.horizontalPadding).padding(top = 8.dp))
            }
        }
        /** The rates, with [minHeight] the height a pinned fullscreen centres them in. */
        @Composable
        fun rates(minHeight: Dp?, outer: Modifier) = Column(
            outer.fillMaxWidth()
                .then(if (fullscreen) Modifier else Modifier.testTag(PremiumTopicTags.RATES)
                    .pointerInput(Unit) { detectTapGestures(onDoubleTap = { onToggleFullscreen() }) })
                .then(if (!pageScrolls) Modifier.verticalScroll(scroll) else Modifier)
                .then(if (minHeight != null) Modifier.heightIn(min = minHeight) else Modifier)
                // S7-c: with a slot below, the bottom navigation inset goes after the slot, the end of the scroll flow.
                .windowInsetsPadding(if (belowRates != null) WindowInsets.navigationBars.only(WindowInsetsSides.Horizontal)
                    else WindowInsets.navigationBars)
                .padding(horizontal = metrics.horizontalPadding, vertical = 8.dp),
            verticalArrangement = if (minHeight != null) Arrangement.spacedBy(metrics.rowSpacing, Alignment.CenterVertically)
                else Arrangement.spacedBy(metrics.rowSpacing)
        ) {
            if (ui.rateSections.isEmpty()) {
                // The fullscreen keeps its way out when there is nothing to draw.
                if (fullscreen) RateTableHeader(title = "", timeText = null, expanded = true, onCustomize = null,
                    onExpand = onToggleFullscreen, modifier = Modifier.fillMaxWidth(),
                    expandModifier = Modifier.testTag(PremiumTopicTags.FULLSCREEN_CLOSE))
                PremiumRatesEmptyState(empty, onRetry)
            }
            ui.rateSections.forEachIndexed { index, section ->
                key(section.asset, section.list) {
                    if (!(pinned && index == 0)) header(index, section)
                    if (index == 0 && ui.selectedTab == FreeTab.JPY) Text(JPY_UNIT_CAPTION, color = SecondaryText, fontSize = 11.sp)
                    if (section.rows.isEmpty()) Text("모두 숨겨져 있습니다. 조정에서 다시 켤 수 있습니다.")
                    section.rows.forEach { row ->
                        key(row.id) { RateBarRow(row, section.domain, Modifier.testTag(PremiumTopicTags.row(row.id))) }
                    }
                }
            }
            // No 달러 인덱스 line under the rates, as on iOS: it is not a rate the list compares. The graph keeps it.
        }
        if (pinned) {
            BoxWithConstraints(Modifier.fillMaxWidth().weight(1f)) { rates(maxHeight, Modifier) }
        } else {
            rates(null, if (!pageScrolls) Modifier.weight(1f) else Modifier)
        }
        belowRates?.let { content ->
            // Paid parity (iOS `TetherTabView`/`CurrencyTabView`): the alert cards keep the page's side inset, as the rate rows above.
            Box(Modifier.fillMaxWidth().testTag(PremiumTopicTags.BELOW_RATES).windowInsetsPadding(WindowInsets.navigationBars)
                .padding(start = metrics.horizontalPadding, end = metrics.horizontalPadding, bottom = metrics.sectionSpacing)) { content() }
        }
    }
}

/** P-69 (iOS `LoadingView`, `ErrorView`): what the rates area says while it has no list to draw. */
internal enum class PremiumRatesEmpty { LOADING, FAILED, NO_DATA }

/**
 * A failed connection offers its retry; offline or topic trouble has nothing coming. With no banner, prices that arrived for the
 * table yet drew no row mean there is nothing to show — iOS says 환율 데이터가 없습니다 for any empty table — and before any,
 * the first answer is still on its way. A remaining banner is still arriving.
 */
internal fun PremiumTopicScreenBanner?.ratesEmpty(tableQuotesArrived: Boolean): PremiumRatesEmpty = when (this) {
    PremiumTopicScreenBanner.Failed -> PremiumRatesEmpty.FAILED
    PremiumTopicScreenBanner.Offline, is PremiumTopicScreenBanner.Topic -> PremiumRatesEmpty.NO_DATA
    null -> if (tableQuotesArrived) PremiumRatesEmpty.NO_DATA else PremiumRatesEmpty.LOADING
    else -> PremiumRatesEmpty.LOADING
}

@Composable
private fun PremiumRatesEmptyState(empty: PremiumRatesEmpty, onRetry: () -> Unit) {
    Column(
        Modifier.fillMaxWidth().padding(vertical = 40.dp).testTag(PremiumTopicTags.RATES_EMPTY),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        when (empty) {
            PremiumRatesEmpty.LOADING -> {
                CircularProgressIndicator(Modifier.size(28.dp), strokeWidth = 3.dp)
                Text("환율 정보를 불러오는 중...", color = SecondaryText, style = MaterialTheme.typography.bodyMedium)
            }
            PremiumRatesEmpty.FAILED -> {
                Text("연결할 수 없습니다", style = MaterialTheme.typography.titleSmall)
                Button(onClick = onRetry, modifier = Modifier.testTag(PremiumTopicTags.RATES_RETRY)) {
                    Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("다시 시도")
                }
            }
            PremiumRatesEmpty.NO_DATA -> Text("표시할 환율 데이터가 없습니다.", color = SecondaryText)
        }
    }
}
