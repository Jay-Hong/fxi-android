package com.jay.fxi.ui.premium.view

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.jay.fxi.data.auth.AuthIdentityFence
import com.jay.fxi.domain.model.FreeTab
import com.jay.fxi.domain.model.UserInfo
import com.jay.fxi.ui.alert.ComparisonAlertHistoryWiringFactory
import com.jay.fxi.ui.alert.ProductionComparisonAlertHistoryWiring
import com.jay.fxi.ui.alert.ComparisonAlertSection
import com.jay.fxi.ui.alert.ComparisonAlertSectionSourceFactory
import com.jay.fxi.ui.alert.ProductionComparisonAlertSectionSourceFactory
import com.jay.fxi.ui.alert.BankAlertSection
import com.jay.fxi.ui.alert.BankAlertSectionSourceFactory
import com.jay.fxi.ui.alert.ProductionBankAlertSectionSourceFactory
import com.jay.fxi.ui.alert.BankHistoryEntry
import com.jay.fxi.ui.alert.BankHistoryWiringFactory
import com.jay.fxi.ui.alert.ProductionBankHistoryWiring
import com.jay.fxi.ui.alert.ProductionSourceAlertSectionSourceFactory
import com.jay.fxi.ui.alert.SourceAlertSection
import com.jay.fxi.ui.alert.SourceAlertSectionSourceFactory
import com.jay.fxi.ui.alert.SourceAlertTabScope
import com.jay.fxi.ui.alert.ProductionSourceHistoryWiring
import com.jay.fxi.ui.alert.SourceHistoryEntry
import com.jay.fxi.ui.alert.SourceHistoryWiringFactory
import com.jay.fxi.ui.premium.PremiumTopicConsumer
import com.jay.fxi.ui.premium.PremiumTopicScreenState
import com.jay.fxi.ui.premium.graph.GraphScreenHost
import com.jay.fxi.ui.premium.graph.GraphScreenMount
import com.jay.fxi.ui.premium.graph.GraphV2ScreenStateHolder
import com.jay.fxi.ui.premium.graph.GraphV2UiActions
import com.jay.fxi.ui.screen.NewsDetailOverlay
import com.jay.fxi.ui.screen.NewsTabContent
import com.jay.fxi.ui.settings.SettingsDeletion
import com.jay.fxi.ui.settings.SettingsScreen
import com.jay.fxi.ui.theme.Background
import com.jay.fxi.ui.theme.PrimaryText
import com.jay.fxi.ui.viewmodel.NewsViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * R4-c C3c-2: connects [PremiumTopicScreen] to its consumer, the news view model and settings. The host owns the consumer and its
 * main-thread scope; this route neither creates nor stops the topic runtime. Root mounts it for a current premium grant.
 *
 * S4 CUT-CC5-3: with a [graphHost], the route opens one mount of it in an effect and closes it on dispose or when the host
 * changes; the mount, a Compose state, never outlives its host. The host starts and closes the holders. The active target is
 * the holder of the selected usd/jpy/eur/tether tab for the fresh screen's owner while the route is active: a new target
 * deactivates the previous holder before activating the new one; NEWS, no owner, inactive and dispose release it,
 * and recomposition, graph updates and inline/fullscreen switches do not. A new identity or a new set of mounted holders is
 * enqueued to each holder as a context change. The graph slot carries that holder's state, fresh reads and actions.
 */
@Composable
internal fun PremiumTopicRoute(
    consumer: PremiumTopicConsumer,
    identity: AuthIdentityFence?,
    isActive: Boolean,
    newsViewModel: NewsViewModel,
    userInfo: UserInfo?,
    onSignOut: () -> Unit,
    modifier: Modifier = Modifier,
    settingsContent: @Composable (
        userInfo: UserInfo?, onSignOut: () -> Unit, onDismiss: () -> Unit, deletion: SettingsDeletion.Coordinated
    ) -> Unit = { u, s, d, del ->
        SettingsScreen(userInfo = u, onSignOut = s, onDismiss = d, deletion = del)
    },
    graphHost: GraphScreenHost? = null,
    bankHistoryWiring: BankHistoryWiringFactory = ProductionBankHistoryWiring,
    bankAlertSectionSourceFactory: BankAlertSectionSourceFactory = ProductionBankAlertSectionSourceFactory,
    sourceAlertSectionSourceFactory: SourceAlertSectionSourceFactory = ProductionSourceAlertSectionSourceFactory,
    sourceHistoryWiring: SourceHistoryWiringFactory = ProductionSourceHistoryWiring,
    comparisonAlertSectionSourceFactory: ComparisonAlertSectionSourceFactory = ProductionComparisonAlertSectionSourceFactory,
    comparisonHistoryWiring: ComparisonAlertHistoryWiringFactory = ProductionComparisonAlertHistoryWiring
) {
    LaunchedEffect(consumer) { consumer.start() }
    LaunchedEffect(consumer, identity) { consumer.onIdentityChanged() }
    val observed by consumer.state.collectAsState()
    // Observe publications, but recheck live inputs immediately before rendering.
    val screen = observed.let { if (isActive) consumer.currentState() else PremiumTopicScreenState.NONE }
    val activeNow by rememberUpdatedState(isActive)
    val signOutNow by rememberUpdatedState(onSignOut)
    val userNow by rememberUpdatedState(userInfo)
    val owner = screen.ui.owner

    var mount by remember { mutableStateOf<GraphScreenMount?>(null) }
    DisposableEffect(graphHost) {
        val opened = graphHost?.open()
        mount = opened
        onDispose {
            mount = null
            opened?.close()
        }
    }
    // Keyed by the mount, so a new mount never shows the previous one's holders for a frame.
    val holders = key(mount) { (mount?.holders ?: NO_HOLDERS).collectAsState().value }
    LaunchedEffect(identity, holders) { holders.values.forEach { it.onContextChanged() } }
    // usd, jpy, eur and tether have holders; NEWS finds none.
    val holder = screen.ui.selectedTab?.serverTab?.let { holders[it] }
    // An inactive route draws NONE, so it has no owner and no target.
    val target = if (owner != null && holder != null) holder to owner else null
    DisposableEffect(target) {
        target?.let { (h, o) -> h.onActivated(o) }
        onDispose { target?.first?.onDeactivated() }
    }
    val graphSlot = target?.let { (h, o) ->
        remember(h, o) {
            PremiumFxGraphSlot(
                owner = o,
                state = h.state,
                currentState = h::currentState,
                actions = GraphV2UiActions(
                    selectPeriod = h::selectPeriod,
                    toggleSeries = h::toggleSeries,
                    enterFullscreen = h::enterFullscreen,
                    exitFullscreen = h::exitFullscreen,
                    retrySelection = h::retrySelection,
                    setSurfaceVisible = h::setSurfaceVisible
                )
            )
        }
    }

    Box(modifier.fillMaxSize()) {
        if (owner != null && screen.ui.selectedTab != null) {
            key(consumer, owner) {
                // Temporary overlays are never restored into another owner or a new active session.
                var settingsOpen by remember { mutableStateOf(false) }
                var detailUrl by remember { mutableStateOf<String?>(null) }
                val allowed: () -> Boolean = { activeNow && consumer.currentState().ui.owner == owner }
                // S8-5b: the tether section's session. Leaving this owner's tether tab, opening settings or a news detail, and any
                // check that finds the section not shown end it for good; the section is keyed by it, so a return is a new one.
                var tetherEpoch by remember { mutableStateOf(0L) }
                val tetherTab = screen.ui.selectedTab == FreeTab.TETHER
                DisposableEffect(consumer, owner, tetherTab) {
                    if (!tetherTab) return@DisposableEffect onDispose { }
                    var wasTether = false
                    val stop = consumer.addScreenListener { published ->
                        val tether = published.ui.owner == owner && published.ui.selectedTab == FreeTab.TETHER
                        if (wasTether && !tether) tetherEpoch++
                        wasTether = tether
                    }
                    onDispose { stop() }
                }
                // K3 (S10-37): the dollar tab's 달러선물 section has its own session, ended as the tether one is; it is keyed by the
                // session and by the KRX access its model was drawn under, so a return or another access is a new section. It listens
                // only while that section can exist (the dollar tab under a KRX access): without KRX the route adds no listener.
                var krxEpoch by remember { mutableStateOf(0L) }
                val krxSession = screen.ui.selectedTab == FreeTab.USD && screen.ui.rowAccess != null
                DisposableEffect(consumer, owner, krxSession) {
                    if (!krxSession) return@DisposableEffect onDispose { }
                    var wasUsd = false
                    val stop = consumer.addScreenListener { published ->
                        val usd = published.ui.owner == owner && published.ui.selectedTab == FreeTab.USD
                        if (wasUsd && !usd) krxEpoch++
                        wasUsd = usd
                    }
                    onDispose { stop() }
                }
                val lifecycle = LocalLifecycleOwner.current.lifecycle
                val context = LocalContext.current

                PremiumTopicScreen(
                    state = screen,
                    onUserTabSelected = { capturedOwner, tab ->
                        if (allowed() && capturedOwner == owner) consumer.onUserTabSelected(capturedOwner, tab)
                    },
                    onRetryConnection = { capturedOwner ->
                        if (allowed() && capturedOwner == owner) consumer.retryConnection(capturedOwner)
                    },
                    onRetryTopics = { capturedOwner, tab ->
                        if (allowed() && capturedOwner == owner) consumer.retryTopics(capturedOwner, tab)
                    },
                    onApplyRows = { capturedOwner, tab, list, seeded, order, hidden ->
                        if (allowed() && capturedOwner == owner) {
                            consumer.applyRowPreference(capturedOwner, tab, list, seeded, order, hidden, expectedAccess = screen.ui.rowAccess)
                        }
                    },
                    onResetRows = { capturedOwner, tab, list, defaults, order, hidden ->
                        if (allowed() && capturedOwner == owner) {
                            consumer.applyRowPreference(
                                capturedOwner, tab, list, defaults, order, hidden, reset = true, expectedAccess = screen.ui.rowAccess
                            )
                        }
                    },
                    onOpenSettings = {
                        if (allowed() && !settingsOpen) {
                            tetherEpoch++
                            krxEpoch++
                            settingsOpen = true
                        }
                    },
                    newsContent = { visible ->
                        val items by newsViewModel.newsItems.collectAsState()
                        val loading by newsViewModel.isLoading.collectAsState()
                        val error by newsViewModel.error.collectAsState()
                        val refresh by newsViewModel.refreshTrigger.collectAsState()
                        val pulling by newsViewModel.isRefreshing.collectAsState()
                        val visibleNow by rememberUpdatedState(visible)

                        DisposableEffect(newsViewModel, visible) {
                            val appeared = visible && allowed()
                            if (appeared) newsViewModel.onTabAppear(isPremium = true)
                            onDispose { if (appeared) newsViewModel.onTabDisappear() }
                        }
                        DisposableEffect(lifecycle, newsViewModel) {
                            var stopped = false
                            val observer = LifecycleEventObserver { _, event ->
                                when (event) {
                                    Lifecycle.Event.ON_STOP -> stopped = true
                                    Lifecycle.Event.ON_RESUME -> {
                                        // NewsViewModel ignores a resume while its page is not shown (onTabDisappear).
                                        if (stopped && allowed()) {
                                            newsViewModel.onForegroundResume(isPremium = true)
                                        }
                                        stopped = false
                                    }
                                    else -> Unit
                                }
                            }
                            lifecycle.addObserver(observer)
                            onDispose { lifecycle.removeObserver(observer) }
                        }
                        NewsTabContent(
                            newsItems = items, isLoading = loading, error = error, refreshTrigger = refresh,
                            isPremium = true, isTabVisible = visible, isDetailOpen = detailUrl != null,
                            onRetry = { if (visibleNow && allowed()) newsViewModel.retry(isPremium = true) },
                            onDetailOpen = { url ->
                                if (visibleNow && allowed()) {
                                    tetherEpoch++
                                    krxEpoch++
                                    detailUrl = url
                                }
                            },
                            admitKbArticle = { visibleNow && allowed() },
                            isRefreshing = pulling,
                            onRefresh = { if (visibleNow && allowed()) newsViewModel.pullRefresh(isPremium = true) }
                        )
                    },
                    graphSlot = graphSlot,
                    belowRates = if (screen.ui.selectedTab in listOf(FreeTab.USD, FreeTab.JPY, FreeTab.EUR) && !settingsOpen && detailUrl == null) {
                        { tab, fxOverlayClear ->
                            Column {
                                // K3 (S10-37): the 달러선물 alerts, above the bank alerts as on iOS, only while this model carries
                                // the KRX access. One read of the current state answers the owner, the tab, the access and the quote
                                // together; null ends this session.
                                val krxAccess = screen.ui.rowAccess
                                if (tab == FreeTab.USD && krxAccess != null) {
                                    // The history of this access only: another access ends it (key), and every fresh read
                                    // requires the same access still granted. Its button is drawn in the section's header.
                                    val futuresHistory =
                                        key(krxAccess) {
                                            SourceHistoryEntry(
                                                tab = tab,
                                                owner = owner,
                                                shown = {
                                                    consumer.state.value.ui.let {
                                                        if (it.rowAccess == krxAccess && krxAccess()) it.owner to it.selectedTab else null to null
                                                    }
                                                },
                                                listen = consumer::addScreenListener,
                                                wiring = { sourceHistoryWiring.create(context) { consumer.state.value.ui.owner } },
                                                tabScope = SourceAlertTabScope.USD_KRX
                                            )
                                        }
                                    val ticket = krxEpoch
                                    key(ticket, krxAccess) {
                                        val krxQuotes: () -> Map<String, Double>? = {
                                            val ui = consumer.currentState().ui
                                            val shown = ticket == krxEpoch && activeNow && ui.owner == owner &&
                                                ui.selectedTab == FreeTab.USD && ui.rowAccess == krxAccess && krxAccess() &&
                                                !settingsOpen && detailUrl == null && fxOverlayClear()
                                            if (!shown && ticket == krxEpoch) krxEpoch++
                                            ui.krxAlertQuotes.takeIf { shown }
                                        }
                                        SourceAlertSection(
                                            tab = tab,
                                            owner = owner,
                                            isShown = { krxQuotes() != null },
                                            sourceFactory = sourceAlertSectionSourceFactory,
                                            quotes = screen.ui.krxAlertQuotes,
                                            liveQuotes = krxQuotes,
                                            onHistory = futuresHistory,
                                            tabScope = SourceAlertTabScope.USD_KRX
                                        )
                                    }
                                }
                                val bankHistory = BankHistoryEntry(
                                    tab = tab,
                                    owner = owner,
                                    shown = { consumer.state.value.ui.let { it.owner to it.selectedTab } },
                                    listen = consumer::addScreenListener,
                                    wiring = { bankHistoryWiring.create(context) { consumer.state.value.ui.owner } }
                                )
                                BankAlertSection(
                                    tab = tab,
                                    sourceFactory = bankAlertSectionSourceFactory,
                                    alertQuotes = screen.ui.alertQuotes,
                                    onHistory = bankHistory
                                )
                                ComparisonAlertSection(
                                    tab, "absolute", owner, consumer, comparisonAlertSectionSourceFactory, comparisonHistoryWiring,
                                    isShown = { activeNow && !settingsOpen && detailUrl == null && fxOverlayClear() }
                                )
                            }
                        }
                    } else if (screen.ui.selectedTab == FreeTab.TETHER && !settingsOpen && detailUrl == null) {
                        { tab, overlayClearNow ->
                            if (tab == FreeTab.TETHER) {
                                Column {
                                    val tetherHistory = SourceHistoryEntry(
                                        tab = tab,
                                        owner = owner,
                                        shown = { consumer.state.value.ui.let { it.owner to it.selectedTab } },
                                        listen = consumer::addScreenListener,
                                        wiring = { sourceHistoryWiring.create(context) { consumer.state.value.ui.owner } }
                                    )
                                    val ticket = tetherEpoch
                                    key(ticket) {
                                        // S8-5b: one read of the current state answers the owner, the tab and the quotes together, never
                                        // the last render's; null is a withdrawn session, and finding one ends this session.
                                        val liveQuotes: () -> Map<String, Double>? = {
                                            val ui = consumer.currentState().ui
                                            val shown = ticket == tetherEpoch && activeNow && ui.owner == owner &&
                                                ui.selectedTab == FreeTab.TETHER && !settingsOpen && detailUrl == null && overlayClearNow()
                                            if (!shown && ticket == tetherEpoch) tetherEpoch++
                                            ui.alertQuotes.takeIf { shown }
                                        }
                                        SourceAlertSection(
                                            tab = tab,
                                            owner = owner,
                                            isShown = { liveQuotes() != null },
                                            sourceFactory = sourceAlertSectionSourceFactory,
                                            quotes = screen.ui.alertQuotes,
                                            liveQuotes = liveQuotes,
                                            onHistory = tetherHistory
                                        )
                                        ComparisonAlertSection(
                                            tab, "signed", owner, consumer, comparisonAlertSectionSourceFactory, comparisonHistoryWiring,
                                            isShown = { liveQuotes() != null }
                                        )
                                        ComparisonAlertSection(
                                            tab, "absolute", owner, consumer, comparisonAlertSectionSourceFactory, comparisonHistoryWiring,
                                            isShown = { liveQuotes() != null }
                                        )
                                    }
                                }
                            }
                        }
                    } else null
                )
                if (settingsOpen) {
                    BackHandler { settingsOpen = false }
                    Surface(Modifier.fillMaxSize(), color = Background, contentColor = PrimaryText) {
                        settingsContent(
                            userInfo?.takeIf { it.uid == owner.identity.uid },
                            { if (allowed() && userNow?.uid == owner.identity.uid) signOutNow() },
                            { settingsOpen = false },
                            SettingsDeletion.Coordinated(
                                owner.identity,
                                stillValid = { settingsOpen && allowed() && userNow?.uid == owner.identity.uid },
                                onInvalid = { settingsOpen = false }
                            )
                        )
                    }
                }
                detailUrl?.let { url ->
                    NewsDetailOverlay(url = url, onDismiss = { detailUrl = null })
                }
            }
        }
    }
}

private val NO_HOLDERS: StateFlow<Map<String, GraphV2ScreenStateHolder>> = MutableStateFlow(emptyMap())
