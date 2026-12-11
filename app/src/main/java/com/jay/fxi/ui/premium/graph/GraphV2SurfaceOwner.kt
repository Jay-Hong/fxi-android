package com.jay.fxi.ui.premium.graph

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.jay.fxi.ui.components.PeriodTabBar
import com.jay.fxi.ui.graph.GraphChart
import com.jay.fxi.ui.graph.GraphZoomState
import com.jay.fxi.ui.graph.GraphZoomStateSaver
import com.jay.fxi.ui.theme.Background
import com.jay.fxi.ui.theme.CardBackground
import com.jay.fxi.ui.theme.LocalRateLayoutMetrics

/** Each surface owns a saveable zoom for its rendered token, independently of the chart branch. */
@Composable
internal fun GraphV2SurfaceOwner(
    state: GraphV2ScreenState,
    actions: GraphV2UiActions,
    surface: GraphV2Surface,
    modifier: Modifier = Modifier,
    hostExposed: Boolean = true,
) {
    val report by rememberUpdatedState(actions.setSurfaceVisible)
    val fullscreen = surface == GraphV2Surface.FULLSCREEN
    val token = when (surface) {
        GraphV2Surface.INLINE -> state.inlineToken
        GraphV2Surface.FULLSCREEN -> state.fullscreenToken ?: return
    }
    val presentation = resolveGraphV2Status(state)
    if (presentation.center.kind == GraphV2CenterKind.NONE) return
    // Tokens change on context/period transitions and fullscreen reopening, but not selection
    // or data refresh. Keep the zoom alive while a status replaces the chart on the same surface.
    key(token) {
        // Null until the first onGloballyPositioned measures the surface.
        var inViewport by remember { mutableStateOf<Boolean?>(null) }
        val shown = hostExposed && inViewport == true
        if (token != null) {
            // Ends the token with false on stop or disposal even before the first measurement; it never reports a start.
            val lifecycleOwner = LocalLifecycleOwner.current
            DisposableEffect(token, lifecycleOwner) {
                val observer = LifecycleEventObserver { _, event ->
                    if (event == Lifecycle.Event.ON_STOP) report(token, false)
                }
                lifecycleOwner.lifecycle.addObserver(observer)
                onDispose {
                    lifecycleOwner.lifecycle.removeObserver(observer)
                    report(token, false)
                }
            }
            // An exposed surface omits its start reports until it is measured (the observer above still ends it with false),
            // so the holder keeps what it already knows; a surface that is not host-exposed reports false on lifecycle start
            // even before measurement.
            if (!hostExposed || inViewport != null) {
                LifecycleStartEffect(token, shown) {
                    report(token, shown)
                    onStopOrDispose { report(token, false) }
                }
            }
        }
        var zoom by rememberSaveable(stateSaver = GraphZoomStateSaver) {
            mutableStateOf(GraphZoomState())
        }
        val onClose: (() -> Unit)? = if (fullscreen) {
            { actions.exitFullscreen(checkNotNull(token)) }
        } else null
        if (onClose != null) BackHandler(onBack = onClose)
        val metrics = LocalRateLayoutMetrics.current
        // U3 (iOS `GraphV2Section` body): inline, a card of the section padding on the card colour with rounded corners, inset
        // like the rates under it.
        // The section's own box — its tag and what decides whether it is on screen — is the whole section, the inset around the
        // card included, as it was before the card: a section counts as shown while any of it is.
        val root = Modifier.testTag(GraphV2UiTags.root(surface)).onGloballyPositioned { coordinates ->
            val bounds = coordinates.boundsInWindow()
            inViewport = bounds.width > 0f && bounds.height > 0f
        }
        val surfaceModifier = if (fullscreen) {
            modifier.fillMaxSize().background(Background)
                .windowInsetsPadding(WindowInsets.safeDrawing).padding(horizontal = 16.dp).then(root)
        } else {
            modifier.fillMaxWidth().then(root).padding(horizontal = metrics.horizontalPadding)
                .clip(RoundedCornerShape(12.dp)).background(CardBackground).padding(metrics.sectionPadding)
        }
        Column(modifier = surfaceModifier, verticalArrangement = Arrangement.spacedBy(10.dp)) {
            GraphV2ToggleHeader(
                toggles = state.toggles,
                isTether = state.tab == "tether",
                selectionStatus = state.selectionStatus,
                token = token,
                action = if (fullscreen) GraphV2HeaderAction.CLOSE else GraphV2HeaderAction.EXPAND,
                onToggle = actions.toggleSeries,
                onAction = if (fullscreen) actions.exitFullscreen else actions.enterFullscreen,
            )
            // P-26: the window's chart height (iOS `metrics.graphHeight`) with its padding above and below, not a fixed 240dp.
            val centerModifier = if (fullscreen) Modifier.fillMaxWidth().weight(1f)
                else Modifier.fillMaxWidth().padding(vertical = metrics.graphVerticalPadding).height(metrics.graphHeight)
            when (presentation.center.kind) {
                GraphV2CenterKind.CHART -> {
                    val chart = requireNotNull(state.chart) { "READY requires a chart model" }
                    GraphChart(
                        prepared = chart.prepared,
                        visibleIds = chart.renderedIds,
                        modifier = centerModifier.testTag(GraphV2UiTags.chart(surface)),
                        zoom = zoom,
                        onZoom = { zoom = it },
                        onSingleTap = onClose,
                        rightEdgeNow = chart.rightEdgeNow,
                    )
                }
                GraphV2CenterKind.STATUS -> GraphV2StatusArea(
                    state = state,
                    token = token,
                    onRetrySelection = actions.retrySelection,
                    modifier = centerModifier,
                    onClose = if (fullscreen) actions.exitFullscreen else null,
                )
                GraphV2CenterKind.NONE -> Unit
            }
            GraphV2SecondaryStatusArea(presentation, surface)
            PeriodTabBar(
                activePeriod = state.activePeriod,
                onSelectPeriod = { period -> if (token != null) actions.selectPeriod(token, period) },
                // iOS fullscreen: the bar 16 above the bottom edge.
                modifier = Modifier.testTag(GraphV2UiTags.periods(surface)).then(if (fullscreen) Modifier.padding(bottom = 16.dp) else Modifier),
                periods = state.periods,
                enabled = token != null,
            )
        }
    }
}
