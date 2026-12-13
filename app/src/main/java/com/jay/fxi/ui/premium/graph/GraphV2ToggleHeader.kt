package com.jay.fxi.ui.premium.graph

import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.selection.triStateToggleable
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.unit.dp
import com.jay.fxi.ui.graph.GraphSeriesStyles
import com.jay.fxi.ui.graph.GraphToggleGroups
import com.jay.fxi.ui.graph.GraphToggleRow
import com.jay.fxi.ui.graph.SourceToggleChip
import com.jay.fxi.ui.rates.view.CloseCircleButton
import com.jay.fxi.ui.rates.view.ExpandTileButton

internal enum class GraphV2HeaderAction { EXPAND, CLOSE }

/**
 * U3 / P-22: the paid chart's switch groups. [arrangeGraphV2Toggles] keeps its order; on the tether tab the exchanges are
 * split out of its references as a group of their own, and `partition` keeps that order on both sides. An FX tab has no
 * exchange group. Nothing is dropped (see `GraphToggleGroups`).
 */
internal fun graphV2ToggleGroups(toggles: List<GraphV2SeriesToggle>, isTether: Boolean): GraphToggleGroups<GraphV2SeriesToggle> {
    val layout = arrangeGraphV2Toggles(toggles)
    if (!isTether) return GraphToggleGroups(layout.indexColumn, emptyList(), layout.referenceFlow)
    val (exchanges, references) = layout.referenceFlow.partition(::isPaidTetherExchange)
    return GraphToggleGroups(layout.indexColumn, exchanges, references)
}

/**
 * iOS `tetherToggleGroups`: an exchange is a krw-axis series whose asset is USDT, by iOS `liveTopicKey` — the id split once
 * after its source, an asset without a "-" read as "-krw" — so the paid chart takes an exchange the server adds without a
 * new id here. Leading dots are skipped, as Swift's `split` skips empty pieces.
 */
internal fun isPaidTetherExchange(toggle: GraphV2SeriesToggle): Boolean {
    if (toggle.axisGroup != "krw") return false
    val asset = toggle.seriesId.trimStart('.').substringAfter('.', "")
    return asset == "usdt" || asset == "usdt-krw"
}

@Composable
internal fun GraphV2ToggleHeader(
    toggles: List<GraphV2SeriesToggle>,
    isTether: Boolean,
    selectionStatus: GraphV2SelectionStatus,
    token: GraphV2UiToken?,
    action: GraphV2HeaderAction,
    onToggle: (GraphV2UiToken, String) -> Unit,
    onAction: (GraphV2UiToken) -> Unit,
    modifier: Modifier = Modifier,
) {
    val surface = if (action == GraphV2HeaderAction.EXPAND) GraphV2Surface.INLINE else GraphV2Surface.FULLSCREEN
    GraphToggleRow(
        groups = graphV2ToggleGroups(toggles, isTether),
        // iOS lays the tether tab out as tether whether or not an exchange arrived: the references stay at the right.
        tetherLayout = isTether,
        modifier = modifier,
        // The index column is measured before the button, so a long index name would take the button's room without its cap.
        indexModifier = Modifier.widthIn(max = 96.dp).testTag(GraphV2UiTags.indices(surface)),
        referenceModifier = Modifier.testTag(GraphV2UiTags.references(surface)),
        trailing = {
            // U3: iOS `fullscreenButton` and `closeFullscreenButton`, with their accessibility names. The paid button keeps the
            // 48dp touch target it had before the shared look; the tile and the glyph stay the shared size inside it.
            val onClick = { if (token != null) onAction(token) }
            if (action == GraphV2HeaderAction.EXPAND) {
                ExpandTileButton(
                    "그래프 전체화면", onClick, Modifier.size(48.dp).testTag(GraphV2UiTags.expand()), enabled = token != null
                )
            } else {
                CloseCircleButton(
                    "전체화면 닫기", onClick, Modifier.size(48.dp).testTag(GraphV2UiTags.close()), enabled = token != null
                )
            }
        },
    ) { toggle -> GraphV2Toggle(toggle, selectionStatus, token, surface, onToggle) }
}

@Composable
private fun GraphV2Toggle(
    toggle: GraphV2SeriesToggle,
    selectionStatus: GraphV2SelectionStatus,
    token: GraphV2UiToken?,
    surface: GraphV2Surface,
    onToggle: (GraphV2UiToken, String) -> Unit,
) {
    val confirmed = selectionStatus == GraphV2SelectionStatus.READY
    val enabled = confirmed && toggle.enabled && token != null
    val selected = confirmed && toggle.selected
    val toggleState = when {
        !confirmed -> ToggleableState.Indeterminate
        selected -> ToggleableState.On
        else -> ToggleableState.Off
    }
    SourceToggleChip(
        label = GraphSeriesStyles.toggleLabelOf(toggle.seriesId, toggle.style.label),
        color = Color(toggle.style.colorHex),
        selected = selected,
        modifier = Modifier
            .testTag(GraphV2UiTags.toggle(surface, toggle.seriesId))
            .triStateToggleable(state = toggleState, enabled = enabled, role = Role.Checkbox) {
                if (enabled) onToggle(token, toggle.seriesId)
            }
            .semantics { if (!confirmed) stateDescription = "설정 확인 중" },
        spokenLabel = toggle.style.label,
    )
}
