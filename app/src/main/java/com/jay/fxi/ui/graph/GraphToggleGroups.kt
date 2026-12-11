package com.jay.fxi.ui.graph

/**
 * U3 / P-22: which group each of a chart's series switches stands in (iOS `fxToggleGroups` and `tetherToggleGroups`).
 *
 * Index series stand in their own column on the left. The tether tab's exchanges are a group of their own; everything else is
 * a reference — 인베스팅, 국민, 하나 first, any other in the order it came. An FX tab has no exchanges, so its references are
 * the whole of the rest. The free chart matches its five exchanges by exact id, as iOS does for the free chart.
 *
 * Nothing is dropped: a series iOS would leave out of its three groups is still a reference here, so no line on the chart is
 * ever without its switch.
 *
 * [groupGraphToggles] orders the free chart. iOS `referencesOrder` puts the futures series ahead of the three USD
 * sources, but the free snapshot refuses that series outright, so the free order needs no place for it. The paid chart
 * keeps its own order from `arrangeGraphV2Toggles` and splits its exchanges out of it by asset, as iOS's paid tether
 * groups do (`graphV2ToggleGroups`).
 */
internal data class GraphToggleGroups<T>(val indices: List<T>, val exchanges: List<T>, val references: List<T>)

/** The five exchanges of the tether tab, by exact id (iOS `freeTetherExchangeSeriesIds`). */
internal val TETHER_EXCHANGE_SERIES_IDS = setOf(
    "upbit.usdt-krw", "bithumb.usdt-krw", "coinone.usdt-krw", "korbit.usdt-krw", "gopax.usdt-krw",
)

/** iOS `referencesOrder` as the free chart meets it: 인베스팅, 국민, 하나. */
private val REFERENCE_PRIORITY = listOf("investing.usd", "kb.usd", "hana.usd")

internal fun <T> groupGraphToggles(items: List<T>, id: (T) -> String, axisGroup: (T) -> String?): GraphToggleGroups<T> {
    val (indices, rest) = items.partition { axisGroup(it) == "index" }
    val (exchanges, others) = rest.partition { id(it) in TETHER_EXCHANGE_SERIES_IDS }
    val references = others.withIndex().sortedWith(
        compareBy<IndexedValue<T>> {
            REFERENCE_PRIORITY.indexOf(id(it.value)).takeIf { rank -> rank >= 0 } ?: REFERENCE_PRIORITY.size
        }.thenBy { it.index }
    ).map { it.value }
    return GraphToggleGroups(indices, exchanges, references)
}
