package com.jay.fxi.ui.free

import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

/**
 * S10-29: the text the three free alert teasers share — the 미리보기 badge, the line about the subscription and the button
 * into the preview (iOS `FreeAlertPreviewSection`, `FreeSourceAlertPreviewSection`, `FreeComparisonAlertPreviewSection`,
 * `FreeKimchiAlertPreviewSection` draw them alike). Each style names its line height and a zero letter spacing: a plain
 * `Text` keeps `bodyLarge`'s 0.5sp spacing and 24sp line. A one-line text also needs `Modifier.oneLineHeight`: Compose keeps
 * a line no shorter than the font's own height — about 1.45em for Hangul — whatever line height is named, which is what
 * made the badge and the buttons taller than iOS's.
 */
internal object FreePreviewText {
    val Badge = TextStyle(fontSize = 11.sp, lineHeight = 13.sp, letterSpacing = 0.sp, fontWeight = FontWeight.Medium)
    val Notice = TextStyle(fontSize = 11.sp, lineHeight = 15.sp, letterSpacing = 0.sp, fontWeight = FontWeight.Normal)
    val AddButton = TextStyle(fontSize = 13.sp, lineHeight = 18.sp, letterSpacing = 0.sp, fontWeight = FontWeight.Medium)
}
