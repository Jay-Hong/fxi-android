package com.jay.fxi.ui.rates.view

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Cancel
import androidx.compose.material.icons.filled.OpenInFull
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jay.fxi.ui.theme.InputBackground
import com.jay.fxi.ui.theme.Primary
import com.jay.fxi.ui.theme.PrimaryText
import com.jay.fxi.ui.theme.SecondaryText

/**
 * The rates card's one header line, as iOS draws it over 은행별 환율 and 테더 시세 (`CurrencyTabView`, `FreeCurrencyTabView`):
 * the title with the customize button beside it, then, pushed right, the table's own time and the expand button — or, in
 * the table's fullscreen, the close button in its place.
 *
 * Each button is a 40dp target around a 28dp tile, so the line stays one row at 360dp and 1.1× while staying pressable.
 * A null [onCustomize] or [onExpand] leaves that button out; a null [timeText] leaves the time out.
 */
@Composable
internal fun RateTableHeader(
    title: String,
    timeText: String?,
    expanded: Boolean,
    onCustomize: (() -> Unit)?,
    onExpand: (() -> Unit)?,
    modifier: Modifier = Modifier,
    titleModifier: Modifier = Modifier,
    customizeModifier: Modifier = Modifier,
    timeModifier: Modifier = Modifier,
    expandModifier: Modifier = Modifier
) {
    Row(modifier, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        // The title and its button take all the time and the expand button leave. Beside a weighted spacer a weighted title
        // got only half of it and cut short where it fitted, and an unweighted one could squeeze the buttons out instead.
        Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                title,
                modifier = titleModifier.weight(1f, fill = false),
                color = PrimaryText,
                fontSize = 16.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            onCustomize?.let { HeaderButton(Icons.Filled.Tune, "조정", Primary, Primary.copy(alpha = 0.15f), it, customizeModifier) }
        }
        timeText?.let { Text(it, timeModifier, color = SecondaryText, fontSize = 11.sp, maxLines = 1, softWrap = false) }
        onExpand?.let {
            if (expanded) {
                Box(expandModifier.size(40.dp).clickable(role = Role.Button, onClick = it), Alignment.Center) {
                    Icon(Icons.Filled.Cancel, contentDescription = "닫기", tint = SecondaryText, modifier = Modifier.size(24.dp))
                }
            } else {
                HeaderButton(Icons.Filled.OpenInFull, "전체화면", SecondaryText, InputBackground, it, expandModifier)
            }
        }
    }
}

@Composable
private fun HeaderButton(icon: ImageVector, label: String, tint: Color, tile: Color, onClick: () -> Unit, modifier: Modifier) {
    Box(modifier.size(40.dp).clickable(role = Role.Button, onClick = onClick), contentAlignment = Alignment.Center) {
        Box(Modifier.size(28.dp).clip(RoundedCornerShape(6.dp)).background(tile), contentAlignment = Alignment.Center) {
            Icon(icon, contentDescription = label, tint = tint, modifier = Modifier.size(16.dp))
        }
    }
}
