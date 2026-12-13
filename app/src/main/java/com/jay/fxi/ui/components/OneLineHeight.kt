package com.jay.fxi.ui.components

import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.AlignmentLine
import androidx.compose.ui.layout.FirstBaseline
import androidx.compose.ui.layout.layout
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.constrainHeight

/**
 * S10-29: lays a one-line `Text` out exactly [lineHeight] tall, the way iOS sizes a line by its line height. Compose keeps a
 * text's first line top and last line bottom at the font's own ascent and descent — about 1.45em for Hangul — however small
 * a line height is named, so on its own the box never shrinks. Without [baseline] the text's own box is centred in the line.
 * With [baseline] the text's first baseline is put that far down the line instead, so lines drawn by different fonts — a
 * Latin-only `SC` (Roboto) beside Hangul names (the taller CJK fallback) — share one baseline, as iOS's do; centring their
 * boxes would still leave them about 0.1em apart. Whether every glyph's ink stays inside depends on the font and the text
 * (parentheses reach below it); nothing clips it.
 */
internal fun Modifier.oneLineHeight(lineHeight: TextUnit, baseline: TextUnit? = null): Modifier =
    layout { measurable, constraints ->
        val placeable = measurable.measure(constraints.copy(minHeight = 0, maxHeight = Constraints.Infinity))
        val height = constraints.constrainHeight(lineHeight.roundToPx())
        val first = placeable[FirstBaseline]
        val y = if (baseline == null || first == AlignmentLine.Unspecified) (height - placeable.height) / 2
            else baseline.roundToPx() - first
        layout(placeable.width, height) { placeable.place(0, y) }
    }
