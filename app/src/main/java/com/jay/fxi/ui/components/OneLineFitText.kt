package com.jay.fxi.ui.components

import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.TextUnit
import com.jay.fxi.ui.rates.RateFigureFit

/**
 * A name on one line that shrinks to fit the width it is given, as iOS's `minimumScaleFactor(0.8)` does (S10-28).
 *
 * `디지털엑스` is wider than the five-character names before it: in the rate list's reference column and the tether alert row's
 * name column, on a 360dp phone at the app's 1.1× text, the line breaker cut it to `디지털엑` and the ellipsis to `디지털…`. It is
 * measured on the width it is given, before it is drawn, with the style it is drawn in, as the rate bar's figure is, and
 * shrinks no further than [RateFigureFit.MIN_SCALE]; only a name still too wide there ends in an ellipsis. A name that fits
 * keeps its size.
 */
@Composable
fun OneLineFitText(
    text: String,
    color: Color,
    fontSize: TextUnit,
    fontWeight: FontWeight,
    modifier: Modifier = Modifier
) {
    BoxWithConstraints(modifier) {
        val style = LocalTextStyle.current.merge(TextStyle(color = color, fontSize = fontSize, fontWeight = fontWeight))
        val measurer = rememberTextMeasurer()
        val scale = RateFigureFit.scale(constraints.maxWidth.toFloat()) { s ->
            measurer.measure(text, style.copy(fontSize = fontSize * s), maxLines = 1, softWrap = false).size.width.toFloat()
        }
        Text(text, maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis, style = style.copy(fontSize = fontSize * scale))
    }
}
