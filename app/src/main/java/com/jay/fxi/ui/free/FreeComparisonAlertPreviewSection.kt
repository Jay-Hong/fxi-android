package com.jay.fxi.ui.free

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
import androidx.compose.material.icons.filled.AddCircle
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.SwapHoriz
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jay.fxi.domain.model.FreeTab
import com.jay.fxi.ui.components.oneLineHeight
import com.jay.fxi.ui.theme.CardBackground
import com.jay.fxi.ui.theme.InputBackground
import com.jay.fxi.ui.theme.Primary
import com.jay.fxi.ui.theme.PrimaryText
import com.jay.fxi.ui.theme.SecondaryText

internal const val COMPARISON_PREVIEW_ABSOLUTE = "absolute"
internal const val COMPARISON_PREVIEW_SIGNED = "signed"

internal fun comparisonPreviewTitle(kind: String) = if (kind == COMPARISON_PREVIEW_SIGNED) "김프 알림" else "비교 알림"
internal fun comparisonPreviewTag(kind: String, part: String) =
    (if (kind == COMPARISON_PREVIEW_SIGNED) "free-kimchi-preview-" else "free-comparison-preview-") + part

@Composable
internal fun FreeComparisonAlertPreviewSection(tab: FreeTab, kind: String, expanded: Boolean, onToggle: () -> Unit, onOpen: (String) -> Unit, modifier: Modifier = Modifier) {
    Column(
        modifier = modifier.fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(CardBackground)
            .testTag(comparisonPreviewTag(kind, "section"))
            .padding(vertical = 12.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth()
                .testTag(comparisonPreviewTag(kind, "toggle"))
                .clickable(onClick = onToggle)
                .padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            ComparisonPreviewIcon(kind, 16.dp, SecondaryText, circled = false, tag = comparisonPreviewTag(kind, "header-icon"))
            Spacer(Modifier.width(8.dp))
            Text(comparisonPreviewTitle(kind), color = PrimaryText, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.width(8.dp))
            Text(
                "미리보기",
                modifier = Modifier.testTag(comparisonPreviewTag(kind, "badge"))
                    .clip(RoundedCornerShape(50)).background(InputBackground)
                    .padding(horizontal = 6.dp, vertical = 2.dp).oneLineHeight(FreePreviewText.Badge.lineHeight),
                color = SecondaryText,
                style = LocalTextStyle.current.merge(FreePreviewText.Badge)
            )
            Spacer(Modifier.weight(1f))
            Icon(
                if (expanded) Icons.Default.KeyboardArrowUp else Icons.Default.KeyboardArrowDown,
                contentDescription = null,
                modifier = Modifier.testTag(comparisonPreviewTag(kind, "chevron")).clickable(onClick = onToggle),
                tint = SecondaryText
            )
        }
        if (expanded) {
            HorizontalDivider(modifier = Modifier.padding(top = 10.dp), color = SecondaryText.copy(alpha = 0.2f))
            Column(
                modifier = Modifier.fillMaxWidth().padding(vertical = 16.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                ComparisonPreviewIcon(kind, 24.dp, SecondaryText.copy(alpha = 0.6f), circled = true,
                    tag = comparisonPreviewTag(kind, "guide-icon"))
                Text(when {
                    kind == COMPARISON_PREVIEW_SIGNED -> "구독하면 거래소와 환율 간 김치프리미엄 알림을 받을 수 있어요"
                    tab == FreeTab.TETHER -> "구독하면 거래소 간 시세 차이 알림을 받을 수 있어요"
                    else -> "구독하면 은행 간 환율 차이 알림을 받을 수 있어요"
                }, modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp), color = SecondaryText,
                    style = LocalTextStyle.current.merge(FreePreviewText.Notice), textAlign = TextAlign.Center)
            }
            Row(
                modifier = Modifier.padding(horizontal = 16.dp).padding(top = 4.dp).fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .background(InputBackground)
                    .testTag(comparisonPreviewTag(kind, "open"))
                    .clickable { onOpen(kind) }
                    .padding(vertical = 12.dp),
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(Icons.Default.AddCircle, contentDescription = null, tint = Primary, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(8.dp))
                Text(
                    comparisonPreviewTitle(kind) + " 추가 (미리보기)",
                    Modifier.oneLineHeight(FreePreviewText.AddButton.lineHeight),
                    color = Primary,
                    style = LocalTextStyle.current.merge(FreePreviewText.AddButton)
                )
            }
        }
    }
}

/**
 * S10-29: the teaser's own icon, as iOS draws it and as the premium cards already tell the two apart — the kimchi teaser a
 * ringed ₩ (`wonsign.circle`) in its heading and its opened guide, the comparison teaser two arrows
 * (`arrow.left.arrow.right`) in its heading and the same arrows ringed in its guide (`arrow.left.arrow.right.circle`).
 * Sizes stay those of the bank and tether teasers' bells on the same screen (16dp heading, 24dp guide). The ₩ is sized in
 * dp, so the font scale does not push it out of its ring, and kept out of what a screen reader says, as on the premium card.
 */
@Composable
private fun ComparisonPreviewIcon(kind: String, size: Dp, tint: Color, circled: Boolean, tag: String) {
    when {
        kind == COMPARISON_PREVIEW_SIGNED -> {
            val glyph = with(LocalDensity.current) { (size * 0.62f).toSp() }
            Box(Modifier.size(size).testTag(tag).border(1.dp, tint, CircleShape), contentAlignment = Alignment.Center) {
                Text("₩", Modifier.clearAndSetSemantics {}, color = tint, style = LocalTextStyle.current.merge(
                    TextStyle(fontSize = glyph, lineHeight = glyph, letterSpacing = 0.sp, fontWeight = FontWeight.Medium)))
            }
        }
        circled -> Box(Modifier.size(size).testTag(tag).border(1.dp, tint, CircleShape), contentAlignment = Alignment.Center) {
            Icon(Icons.Default.SwapHoriz, contentDescription = null, tint = tint, modifier = Modifier.size(size * 0.6f))
        }
        else -> Icon(Icons.Default.SwapHoriz, contentDescription = null, tint = tint, modifier = Modifier.size(size).testTag(tag))
    }
}
