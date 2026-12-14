package com.jay.fxi.ui.alert

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.UnfoldMore
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jay.fxi.ui.theme.CardBackground
import com.jay.fxi.ui.theme.Primary
import com.jay.fxi.ui.theme.PrimaryText
import com.jay.fxi.ui.theme.SecondaryText

/*
 * S10-32: the repeat card and the note row every alert sheet draws — bank, tether, comparison and kimchi, premium and free
 * preview alike (iOS `AlertAddSheet` and `SourceAlertAddSheet` each declare a matching `repeatIntervalSection` and note
 * rows). They sit in this file of their own so a sheet that needs only these two reaches nothing else: no exchange grid, no
 * icons of a source. Callbacks go straight into the control that fires them and are never called here.
 */

/** One repeat choice in the open menu: [onSelect] is bound by the sheet, which also closes the menu. */
internal class SourceAlertRepeatItem(val label: String, val selected: Boolean, val tag: String,
    /** False for a shown but unpickable item (the comparison editor's kept, uncatalogued interval). */
    val enabled: Boolean = true, val onSelect: () -> Unit)

/**
 * "반복 발송" and its line on the left; the pill on the right is the only control and the menu's anchor (iOS `Menu`).
 * [descriptionTag] and [labelTag] tag the line and the pill's text, for a sheet whose tests read them (the bank sheet).
 */
@Composable
internal fun SourceAlertRepeatCard(
    description: String,
    label: String,
    buttonTag: String,
    items: List<SourceAlertRepeatItem>,
    expanded: Boolean,
    enabled: Boolean,
    onExpand: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    descriptionTag: String? = null,
    labelTag: String? = null
) {
    Row(
        modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(CardBackground).padding(16.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("반복 발송", color = PrimaryText, fontSize = 15.sp, lineHeight = 20.sp, letterSpacing = 0.sp, fontWeight = FontWeight.Medium)
            Text(description, if (descriptionTag != null) Modifier.testTag(descriptionTag) else Modifier, color = SecondaryText,
                fontSize = 12.sp, lineHeight = 16.sp, letterSpacing = 0.sp)
        }
        Box {
            Row(
                Modifier.clip(RoundedCornerShape(10.dp)).background(Primary.copy(alpha = 0.12f)).testTag(buttonTag)
                    .clickable(enabled = enabled, onClick = onExpand).padding(horizontal = 14.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Text(label, if (labelTag != null) Modifier.testTag(labelTag) else Modifier, color = Primary, fontSize = 17.sp,
                    lineHeight = 22.sp, letterSpacing = 0.sp, fontWeight = FontWeight.SemiBold)
                Icon(Icons.Default.UnfoldMore, contentDescription = null, tint = Primary, modifier = Modifier.size(12.dp))
            }
            DropdownMenu(expanded = expanded && enabled, onDismissRequest = onDismiss) {
                items.forEach { item ->
                    DropdownMenuItem(
                        text = { Text(item.label, fontWeight = if (item.selected) FontWeight.SemiBold else FontWeight.Normal) },
                        onClick = item.onSelect,
                        enabled = enabled && item.enabled,
                        modifier = Modifier.testTag(item.tag).semantics { selected = item.selected }
                    )
                }
            }
        }
    }
}

/**
 * One note row: a 24dp box holding the mark, 12dp, the text (iOS: an 18pt symbol in a 24pt frame, `HStack(spacing: 12)`,
 * vertically centred). The mark is chosen by value, not passed as a composable, so nothing here calls back into a caller's
 * lambda. iOS `bitcoinsign.circle` / `number.circle` have no circled Material form, so [circled] draws an 18dp ring around an
 * 11dp glyph; otherwise the glyph is 18dp. [glyphTag] tags the 24dp box; [textColor] is the bank sheet's red at the limit.
 */
@Composable
internal fun AlertBannerRow(
    text: String,
    tag: String?,
    glyph: ImageVector,
    color: Color,
    circled: Boolean,
    textColor: Color = SecondaryText,
    glyphTag: String? = null
) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(if (glyphTag != null) Modifier.testTag(glyphTag).size(24.dp) else Modifier.size(24.dp), contentAlignment = Alignment.Center) {
            if (circled) {
                Box(Modifier.size(18.dp).border(1.5.dp, color, CircleShape), contentAlignment = Alignment.Center) {
                    Icon(glyph, null, Modifier.size(11.dp), tint = color)
                }
            } else {
                Icon(glyph, null, Modifier.size(18.dp), tint = color)
            }
        }
        Spacer(Modifier.width(12.dp))
        // S10-31: 13sp, smaller than iOS's 15pt subheadline by the dp-to-point ratio and the user's "더 줄이자".
        Text(text, if (tag != null) Modifier.testTag(tag) else Modifier, color = textColor, fontSize = 13.sp, lineHeight = 17.sp,
            letterSpacing = 0.sp)
    }
}
