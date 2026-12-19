package com.jay.fxi.ui.alert

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.SwitchColors
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jay.fxi.R
import com.jay.fxi.domain.model.AlertCondition
import com.jay.fxi.ui.components.oneLineHeight
import com.jay.fxi.ui.free.FreePreviewText
import com.jay.fxi.ui.theme.NegativeColor
import com.jay.fxi.ui.theme.PositiveColor
import com.jay.fxi.ui.theme.Primary
import com.jay.fxi.ui.theme.PrimaryText
import com.jay.fxi.ui.theme.LocalRateLayoutMetrics
import com.jay.fxi.ui.theme.SecondaryText
import com.jay.fxi.ui.theme.StatusError

/**
 * The paid alert cards' own text, in the free cards' scale (`FreePreviewText`): iOS's `.caption` is the free notice's 11sp, and
 * its `.subheadline` the free add button's 13sp. [Prompt] is that 13sp without the button's weight, for the permission prompt's
 * and banner's lines.
 */
internal object AlertCardText {
    val Prompt = TextStyle(fontSize = 13.sp, lineHeight = 18.sp, letterSpacing = 0.sp, fontWeight = FontWeight.Normal)

    /**
     * The free card's add label (13/18sp Medium) for the bank card's add and permission buttons. It has its own name there
     * because the bank section's click lock reads any `…Button` name as a click surface, and this is only a text style.
     */
    val Action: TextStyle = FreePreviewText.AddButton
}

/**
 * The paid cards' count of switched-on alerts (iOS: a white number on the accent capsule) in the free card's badge shape —
 * its corner, padding and text — where the free card shows 미리보기.
 */
@Composable
internal fun ActiveCountBadge(count: Int, modifier: Modifier = Modifier) {
    Text(
        count.toString(),
        modifier = modifier.clip(RoundedCornerShape(50)).background(Primary)
            .padding(horizontal = 6.dp, vertical = 2.dp).oneLineHeight(FreePreviewText.Badge.lineHeight),
        color = Color.White,
        style = LocalTextStyle.current.merge(FreePreviewText.Badge)
    )
}

/**
 * iOS's alert row (`AlertRowView`, `SourceAlertRowView`, `ComparisonAlertRowView` — one form for the four lists): the value in
 * `.body` semibold, the direction mark and word in `.subheadline`.
 */
internal object AlertRowText {
    val Value = TextStyle(fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
    val Direction = TextStyle(fontSize = 14.sp)
}

private val CONDITION_GAP = 4.dp
private val MARK_GAP = 2.dp

/**
 * One row's condition: the value, then the direction. The bank and tether rows give the mark and the word apart, as their rows
 * drew them before (the mark in Black at the layout's mark size); the comparison row gives its one-piece "△ 이상" as the word.
 */
internal data class AlertConditionText(val value: String, val mark: String?, val word: String)

internal fun AlertCondition.conditionText(value: String) = AlertConditionText(value, symbol, displayText)

@Composable
private fun alertMarkStyle() = LocalTextStyle.current.merge(
    TextStyle(fontSize = LocalRateLayoutMetrics.current.alertConditionSymbolFontSize, fontWeight = FontWeight.Black))

/**
 * iOS `alertConditionWidth`: one width for a list's condition column, right after the name and right-aligned, so the directions
 * end on one edge down the list and a value grows leftwards. iOS estimates it from a character count; here the list's widest
 * condition is measured as it is drawn, so a larger text size never cuts one, and one more gap is kept for rounding.
 */
@Composable
internal fun conditionColumnWidth(conditions: List<AlertConditionText>): Dp {
    val measurer = rememberTextMeasurer()
    val valueStyle = LocalTextStyle.current.merge(AlertRowText.Value)
    val markStyle = alertMarkStyle()
    val wordStyle = LocalTextStyle.current.merge(AlertRowText.Direction)
    fun px(text: String, style: TextStyle) = measurer.measure(text, style, maxLines = 1, softWrap = false).size.width
    val density = LocalDensity.current
    val widest = conditions.maxOfOrNull { c ->
        val mark = c.mark?.let { with(density) { px(it, markStyle).toDp() } + MARK_GAP } ?: 0.dp
        with(density) { (px(c.value, valueStyle) + px(c.word, wordStyle)).toDp() } + CONDITION_GAP + mark
    } ?: 0.dp
    return widest + CONDITION_GAP
}

/** One row's condition in its list's column ([width] from [conditionColumnWidth]): the value, then the coloured direction. */
@Composable
internal fun AlertConditionCell(text: AlertConditionText, above: Boolean, width: Dp, modifier: Modifier = Modifier) {
    val color = if (above) PositiveColor else NegativeColor
    Row(modifier.width(width), horizontalArrangement = Arrangement.End, verticalAlignment = Alignment.CenterVertically) {
        Text(text.value, style = LocalTextStyle.current.merge(AlertRowText.Value), color = PrimaryText, maxLines = 1, softWrap = false)
        Spacer(Modifier.width(CONDITION_GAP))
        text.mark?.let {
            Text(it, style = alertMarkStyle(), color = color, maxLines = 1, softWrap = false)
            Spacer(Modifier.width(MARK_GAP))
        }
        Text(text.word, style = LocalTextStyle.current.merge(AlertRowText.Direction), color = color, maxLines = 1, softWrap = false)
    }
}

/**
 * The bank row's switch (`BankSetting`, for iOS's toggle at 0.85): a white thumb on the accent track, drawn at three quarters
 * ([ALERT_ROW_SWITCH_SCALE]). The tether and comparison rows use these; the bank row keeps its own copy, which its structure
 * tests read.
 */
internal const val ALERT_ROW_SWITCH_SCALE = 0.75f

@Composable
internal fun AlertRowSwitchThumb() {
    Box(Modifier.size(24.dp).clip(CircleShape).background(Color.White))
}

@Composable
internal fun alertRowSwitchColors(): SwitchColors = SwitchDefaults.colors(
    checkedThumbColor = Color.White,
    uncheckedThumbColor = Color.White,
    checkedTrackColor = Primary,
    uncheckedTrackColor = SecondaryText.copy(alpha = 0.3f),
    checkedBorderColor = Color.Transparent,
    uncheckedBorderColor = Color.Transparent
)

/** The bank row's bin (iOS's red `trash` at 0.8), for the delete button of a row. */
@Composable
internal fun AlertRowTrash(contentDescription: String) {
    Icon(painterResource(R.drawable.ic_trash), contentDescription, Modifier.size(21.dp), tint = StatusError.copy(alpha = 0.8f))
}
