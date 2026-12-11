package com.jay.fxi.ui.components

import android.content.res.Resources
import android.graphics.BitmapFactory
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toPixelMap
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Which logo a captured mark is, read from its pixels: a decorative logo has no semantics, so where a test has to know that
 * the picture is there, and whose it is, it compares colours. Only the centre of a logo is used — the four 200px logos
 * compared here are opaque there and differ plainly in colour (upbit blue, bithumb peach, KB yellow), while their edges are
 * rounded off on screen.
 */
internal object SourceLogoPixels {
    /** The share of a logo's side, around its centre, that is compared. */
    const val CENTRE = 0.6f

    /** Mean red, green and blue (0–1) of the centre of [code]'s 200px logo as the app ships it. */
    fun logoMean(resources: Resources, code: String): FloatArray {
        val res = checkNotNull(sourceIconRes(code, highRes = true)) { "premise: $code has a logo" }
        val bitmap = checkNotNull(BitmapFactory.decodeResource(resources, res, BitmapFactory.Options().apply { inScaled = false }))
        val from = ((1f - CENTRE) / 2f * bitmap.width).roundToInt()
        val to = bitmap.width - from
        val sum = FloatArray(3)
        var n = 0
        for (y in from until to) for (x in from until to) {
            val p = bitmap.getPixel(x, y)
            sum[0] += (p shr 16 and 0xFF) / 255f; sum[1] += (p shr 8 and 0xFF) / 255f; sum[2] += (p and 0xFF) / 255f
            n++
        }
        return FloatArray(3) { sum[it] / n }
    }

    /** Mean red, green and blue (0–1) of the square of [side] px centred on ([cx], [cy]) in [image]. */
    fun regionMean(image: ImageBitmap, cx: Float, cy: Float, side: Float): FloatArray {
        val map = image.toPixelMap()
        val x0 = (cx - side / 2).roundToInt().coerceIn(0, map.width - 1)
        val x1 = (cx + side / 2).roundToInt().coerceIn(x0 + 1, map.width)
        val y0 = (cy - side / 2).roundToInt().coerceIn(0, map.height - 1)
        val y1 = (cy + side / 2).roundToInt().coerceIn(y0 + 1, map.height)
        val sum = FloatArray(3)
        var n = 0
        for (y in y0 until y1) for (x in x0 until x1) {
            val c = map[x, y]
            sum[0] += c.red; sum[1] += c.green; sum[2] += c.blue
            n++
        }
        return FloatArray(3) { sum[it] / n }
    }

    /** Mean absolute difference per channel (0–1). */
    fun distance(a: FloatArray, b: FloatArray): Float = (abs(a[0] - b[0]) + abs(a[1] - b[1]) + abs(a[2] - b[2])) / 3f

    /** [rgb]'s distance to each of [logos], nearest first. */
    fun ranked(rgb: FloatArray, logos: Map<String, FloatArray>): List<Pair<String, Float>> =
        logos.map { (code, mean) -> code to distance(rgb, mean) }.sortedBy { it.second }

    /** The largest distance at which a drawn logo still counts as [code]'s. */
    const val NEAR = 0.08f

    /** [code] is the nearest logo, near in itself, and at most half as far as the next one. */
    fun shows(code: String, ranked: List<Pair<String, Float>>): Boolean =
        ranked.size >= 2 && ranked[0].first == code && ranked[0].second <= NEAR && ranked[0].second * 2 <= ranked[1].second

    fun report(ranked: List<Pair<String, Float>>): String = ranked.joinToString(" ") { (code, d) -> "$code=${"%.3f".format(d)}" }

    fun describe(rgb: FloatArray): String = rgb.joinToString(",", "(", ")") { (it * 255).roundToInt().toString() }
}
