package com.jay.fxi.domain.model

import com.jay.fxi.R

/**
 * The five USDT/KRW exchanges the tether tab shows.
 *
 * Names match iOS's `RateSource` entries so the two surfaces read identically. The codes are the
 * server's `source` values; an unknown one is rendered as its raw code rather than dropped, since
 * the sanitizer has already decided what is admissible.
 *
 * [colorHex] is the exchange's brand colour, the same role `Bank.colorHex` plays — what a rate
 * row's bar is filled with. It lives here rather than beside the graph's palette because a chart
 * line and a bar are two views of one identity, and two copies would drift. The graph keeps
 * separate *line* colours on top of these: several brands are too dark to read as a 1dp stroke on
 * a dark chart, which is a drawing problem and not a different identity.
 *
 * [iconRes] and [iconResLarge] are iOS's own logo files copied byte for byte, the way the banks'
 * are, except 디지털엑스's (below): the 65px one for bars and lists, the 200px one for pickers and history (iOS `SourceIconView`).
 *
 * [outlinedBar] marks the brands whose fill is too dark to see against the app's black background;
 * their bar gets a faint grey edge when it is not the reference (iOS `SourceRateBarView`).
 *
 * [selectionColorHex] tints the chosen cell of the tether alert's exchange grid (iOS `RateSourceDefinition.selectionColor`): the brand
 * colour, except where it is too dark to read on black, where iOS keeps a lighter one.
 *
 * [graphToggleName] is what a graph's series switch shows, where five names share a narrow row; everywhere else — rate rows,
 * pickers, alerts, history, the chart's spoken description — reads [displayName]. Only 디지털엑스 differs: the switch shows 엑스
 * and is still announced as 디지털엑스.
 *
 * 디지털엑스 (`korbit`, renamed from 코빗 when the exchange changed its name): the server code and the resource names stay, only
 * what is shown changes. Its two logo files are the exchange's new PNGs as supplied, not yet iOS's; when iOS replaces its own
 * it uses the same files, byte for byte.
 */
enum class Exchange(
    val code: String,
    val displayName: String,
    val colorHex: Long,
    val iconRes: Int,
    val iconResLarge: Int,
    val outlinedBar: Boolean,
    val selectionColorHex: Long = colorHex,
    val graphToggleName: String = displayName
) {
    UPBIT("upbit", "업비트", 0xFF093687, R.drawable.ic_exchange_upbit, R.drawable.ic_exchange_upbit_large, true, 0xFF3F8AE0),
    BITHUMB("bithumb", "빗썸", 0xFFFF6D00, R.drawable.ic_exchange_bithumb, R.drawable.ic_exchange_bithumb_large, false),
    COINONE("coinone", "코인원", 0xFF004CE4, R.drawable.ic_exchange_coinone, R.drawable.ic_exchange_coinone_large, false),
    KORBIT("korbit", "디지털엑스", 0xFF000000, R.drawable.ic_exchange_korbit, R.drawable.ic_exchange_korbit_large, true, 0xFFD6D6D6, "엑스"),
    GOPAX("gopax", "고팍스", 0xFF2C2B2A, R.drawable.ic_exchange_gopax, R.drawable.ic_exchange_gopax_large, true, 0xFFFFB832);

    companion object {
        fun fromCode(code: String): Exchange? = entries.firstOrNull { it.code == code }
    }
}
