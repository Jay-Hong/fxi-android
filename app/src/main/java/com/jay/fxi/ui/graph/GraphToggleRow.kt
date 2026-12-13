package com.jay.fxi.ui.graph

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jay.fxi.ui.theme.InputBackground
import com.jay.fxi.ui.theme.PrimaryText
import com.jay.fxi.ui.theme.SecondaryText

/**
 * U3 / P-27 (iOS `SourceToggleButton`): a series switch is its name, nothing else. Chosen, it is filled with 15% of the line's
 * colour inside a 50% edge and the name is in the primary colour; not chosen, it is the input colour with no edge and the name
 * is secondary. The caller's [modifier] carries the interaction and its semantics, so the free and the paid chart can each say
 * what a switch means without two looks.
 *
 * [spokenLabel] is the name a screen reader says when the switch shows a shortened one (엑스 for 디지털엑스): the shown name's
 * own text is replaced by it, so the switch is announced once, by its full name. Unshortened, the name is left as it was.
 */
@Composable
internal fun SourceToggleChip(
    label: String,
    color: Color,
    selected: Boolean,
    modifier: Modifier = Modifier,
    spokenLabel: String = label,
) {
    val shape = RoundedCornerShape(4.dp)
    Box(
        Modifier
            .clip(shape)
            .background(if (selected) color.copy(alpha = 0.15f) else InputBackground)
            .border(1.dp, if (selected) color.copy(alpha = 0.5f) else Color.Transparent, shape)
            .then(modifier)
            .padding(horizontal = 6.dp, vertical = 3.dp)
    ) {
        // Polish r3: 10sp on a 12sp line inside 6 by 3dp, a size and a margin below iOS `.caption2` (11pt on a 13pt line inside
        // 8 by 4) as the user asked. Polish r2 U2: without its own line height and tracking the name inherited bodyLarge's 24sp
        // line and 0.5sp tracking, so the switch stood tall and wide around it.
        Text(label, color = if (selected) PrimaryText else SecondaryText, fontSize = 10.sp, lineHeight = 12.sp,
            letterSpacing = 0.sp, maxLines = 1,
            modifier = if (spokenLabel == label) Modifier else Modifier.clearAndSetSemantics { text = AnnotatedString(spokenLabel) })
    }
}

/**
 * U3 / P-22: the switches above a chart with the expand or close button at their end, as iOS `toggleHeader` lays them out.
 *
 * The index column stands on the left. On an FX tab the references flow, centred, across the rest. On the tether tab the
 * exchanges stand in the middle two to a row — three on a window 600dp or wider, as iOS gives a regular width — and the
 * references two to a row at the right, beside the button. A group too wide for what is left wraps instead of running under
 * the button: [trailing] is a separate child of the row, so its width is set aside before the switches are measured. The
 * exchanges are measured before the references, so while both are there the exchanges get at most a share of the room in
 * proportion to how many of each stand in a row (2:2, or 3:2 on a wide window) — iOS's `HStack` likewise offers its two
 * grids room side by side — and long names or large text cannot leave the references no width.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun <T> GraphToggleRow(
    groups: GraphToggleGroups<T>,
    modifier: Modifier = Modifier,
    /** The tether arrangement (exchanges in the middle, references at the right); otherwise one centred flow. */
    tetherLayout: Boolean = groups.exchanges.isNotEmpty(),
    indexModifier: Modifier = Modifier,
    exchangeModifier: Modifier = Modifier,
    referenceModifier: Modifier = Modifier,
    trailing: @Composable () -> Unit,
    chip: @Composable (T) -> Unit,
) {
    val spacing = Arrangement.spacedBy(6.dp)
    Row(modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.Top) {
        if (groups.indices.isNotEmpty()) {
            Column(indexModifier, verticalArrangement = spacing) { groups.indices.forEach { chip(it) } }
        }
        if (!tetherLayout) {
            FlowRow(
                referenceModifier.weight(1f),
                horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
                verticalArrangement = spacing,
            ) { groups.references.forEach { chip(it) } }
        } else {
            val perRow = if (LocalConfiguration.current.screenWidthDp >= 600) 3 else 2
            Row(Modifier.weight(1f), verticalAlignment = Alignment.Top) {
                Spacer(Modifier.weight(1f))
                BoxWithConstraints {
                    val exchangeMaxWidth = if (groups.references.isEmpty()) maxWidth
                        else (maxWidth - 8.dp).coerceAtLeast(0.dp) * perRow / (perRow + 2)
                    FlowRow(
                        exchangeModifier.widthIn(max = exchangeMaxWidth),
                        horizontalArrangement = spacing,
                        verticalArrangement = spacing,
                        maxItemsInEachRow = perRow,
                    ) {
                        groups.exchanges.forEach { chip(it) }
                    }
                }
                Spacer(Modifier.weight(1f))
                if (groups.references.isNotEmpty()) {
                    FlowRow(
                        referenceModifier.padding(start = 8.dp),
                        horizontalArrangement = spacing,
                        verticalArrangement = spacing,
                        maxItemsInEachRow = 2,
                    ) { groups.references.forEach { chip(it) } }
                }
            }
        }
        trailing()
    }
}
