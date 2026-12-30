package com.jay.fxi.ui.components

import androidx.annotation.DrawableRes
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.painter.ColorPainter
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jay.fxi.R
import com.jay.fxi.domain.model.Bank
import com.jay.fxi.domain.model.Exchange
import com.jay.fxi.ui.rates.KRX_COLOR_HEX
import com.jay.fxi.ui.rates.KRX_SOURCE

/**
 * The logo a source code draws, or null when the app ships none for it.
 *
 * Banks first, then exchanges: the two code sets do not overlap, and the order only says which table
 * is asked first. [highRes] picks the 200px file (pickers, history) over the 65px one (bars, lists).
 */
@DrawableRes
internal fun sourceIconRes(code: String, highRes: Boolean): Int? =
    Bank.fromCode(code)?.let { if (highRes) it.iconResLarge else it.iconRes }
        ?: Exchange.fromCode(code)?.let { if (highRes) it.iconResLarge else it.iconRes }

/**
 * An unselected logo's grey: a tenth of its colour left, as iOS `SourceSegmentGrid` greys the whole icon with
 * `grayscale(0.9)` (the opacity is applied beside it). Lazy, so the file's pure helpers (`sourceIconRes`,
 * `sourceMonogram`) build no platform filter when they are first called.
 */
private val UNSELECTED_GREY by lazy { ColorFilter.colorMatrix(ColorMatrix().apply { setToSaturation(0.1f) }) }

/** Two characters of the display name — what a source without a logo shows; an unknown code reads as itself. */
internal fun sourceMonogram(label: String): String = label.take(2)

/**
 * A rate source's mark — the one place a source code becomes a picture (iOS `SourceIconView`).
 *
 * Every bar, sheet and history row that names a bank or an exchange by its mark goes through here,
 * so the mark a row wears and the mark its entry in a sheet wears are the same mark.
 *
 * **The mark carries the name.** [label] is read in place of the picture, or in place of the
 * monogram's two letters while leaving the monogram on screen.
 *
 * Order: a bank's or an exchange's logo, the futures' gift box, then the monogram of anything else.
 *
 * [decorative] is for a mark printed beside its own name (a picker card, a history row): the name
 * is already read, so the mark stays silent rather than saying it twice.
 *
 * [selected] false greys the logo out and halves it, the way the bank picker always drew an
 * unselected bank (iOS grayscale 0.9 + opacity 0.5).
 */
@Composable
fun SourceIcon(
    code: String,
    label: String,
    modifier: Modifier = Modifier,
    highRes: Boolean = false,
    selected: Boolean = true,
    decorative: Boolean = false
) {
    val res = sourceIconRes(code, highRes)
    if (res != null) {
        Image(
            painter = painterResource(id = res),
            contentDescription = if (decorative) null else label,
            modifier = modifier.clip(RoundedCornerShape(6.dp)),
            contentScale = ContentScale.Fit,
            alpha = if (selected) 1f else 0.5f,
            colorFilter = if (selected) null else UNSELECTED_GREY
        )
        return
    }
    if (code == KRX_SOURCE) {
        KrxMark(label, modifier, selected, decorative)
        return
    }
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(6.dp))
            .background(Color.White.copy(alpha = 0.22f)),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = sourceMonogram(label),
            color = Color.White,
            fontSize = 10.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
            modifier = if (decorative) Modifier.clearAndSetSemantics {} else Modifier.semantics { contentDescription = label }
        )
    }
}

/**
 * The futures' mark: a white gift box on their own colour, the colour of their bar (iOS `SourceIconView.symbolIcon`). The box
 * stands 5dp in from every side at any size, as iOS pads it, so it grows with the mark; a caller that names no size gets a bar's
 * 28dp. Unselected, the whole mark greys and halves as a logo does.
 */
@Composable
private fun KrxMark(label: String, modifier: Modifier, selected: Boolean, decorative: Boolean) {
    Box(
        modifier
            .defaultMinSize(28.dp, 28.dp)
            .clip(RoundedCornerShape(6.dp))
            .alpha(if (selected) 1f else 0.5f)
            .then(if (decorative) Modifier else Modifier.semantics { contentDescription = label; role = Role.Image })
    ) {
        Image(
            painter = ColorPainter(Color(KRX_COLOR_HEX)),
            contentDescription = null,
            modifier = Modifier.matchParentSize(),
            colorFilter = if (selected) null else UNSELECTED_GREY
        )
        Image(
            painter = painterResource(R.drawable.ic_source_krx),
            contentDescription = null,
            modifier = Modifier.matchParentSize().padding(5.dp),
            contentScale = ContentScale.Fit
        )
    }
}
