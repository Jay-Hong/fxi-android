package com.jay.fxi.ui.free

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.sp
import com.jay.fxi.ui.theme.PrimaryText
import com.jay.fxi.ui.theme.SecondaryText

/**
 * S10-31: the free alert previews' top bar — 닫기 at the start and the title centred, as iOS's inline navigation title is.
 * The title sits on the bar's middle when it fits between rooms as wide as 닫기 on both sides; a wider one is centred in the
 * room right of 닫기, and one wider than that room ends in an ellipsis. One line.
 */
@Composable
internal fun PreviewSheetTitleBar(title: String, titleTag: String, closeTag: String, onClose: () -> Unit) {
    Layout(
        content = {
            TextButton(onClick = onClose, modifier = Modifier.testTag(closeTag)) {
                Text("닫기", color = SecondaryText)
            }
            Text(title, Modifier.testTag(titleTag), color = PrimaryText, fontSize = 17.sp, fontWeight = FontWeight.SemiBold,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
        },
        modifier = Modifier.fillMaxWidth()
    ) { measurables, constraints ->
        val width = constraints.maxWidth
        val close = measurables[0].measure(constraints.copy(minWidth = 0, minHeight = 0))
        val room = (width - close.width).coerceAtLeast(0)
        val text = measurables[1].measure(Constraints(maxWidth = room))
        val height = maxOf(close.height, text.height).coerceIn(constraints.minHeight, constraints.maxHeight)
        layout(width, height) {
            close.placeRelative(0, (height - close.height) / 2)
            val x = if (text.width <= width - 2 * close.width) (width - text.width) / 2 else close.width + (room - text.width) / 2
            text.placeRelative(x, (height - text.height) / 2)
        }
    }
}
