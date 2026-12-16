package com.jay.fxi.data.alerts

import com.jay.fxi.domain.model.RateSourceSets

/**
 * K4 (S10-39): the 달러선물 leg of a comparison alert, apart from [ComparisonAlertRowPolicy] so that the general policy (and the
 * free preview reaching it) carries no KRX pair. Pure. Exactly (`krx`, `usd-krw-futures`) on one side of:
 * - a dollar-tab difference (`usd`, `absolute`) with one of the dollar tab's spot sources, in either order;
 * - a tether kimchi spread (`tether`, `signed`) as its counter, against one of the five exchanges on the left.
 * Every other tab, kind and leg stays the general policy's.
 */
internal object ComparisonAlertKrxPolicy {
    val LEG: Pair<String, String> = SourceAlertKrxPolicy.SOURCE to SourceAlertKrxPolicy.ASSET

    fun isKrx(leg: Pair<String, String>): Boolean = leg == LEG

    fun involves(pair: ComparisonAlertPair): Boolean = isKrx(pair.left) || isKrx(pair.right)

    private fun usdSpot(leg: Pair<String, String>) =
        leg.second == RateSourceSets.TAB_ASSETS["usd"] && leg.first in RateSourceSets.FX_GRAPH_SOURCES

    private fun exchange(leg: Pair<String, String>) =
        leg.second == RateSourceSets.TAB_ASSETS["tether"] && leg.first in RateSourceSets.EXCHANGES

    /** The two slots above, the only ones whose lists, history and editor may carry a 달러선물 leg. */
    fun offers(tab: String, diffType: String) = (tab == "usd" && diffType == "absolute") || (tab == "tether" && diffType == "signed")

    /** The pairs above; admitted only from a GET sent, and a write only under, a use carrying the session's KRX use. */
    val PAIRS = ComparisonPairExtension { tab, diffType, left, right ->
        when {
            !offers(tab, diffType) -> false
            tab == "usd" -> (isKrx(left) && usdSpot(right)) || (isKrx(right) && usdSpot(left))
            else -> exchange(left) && isKrx(right)
        }
    }

    /** The extension of a use that does ([krx]) or does not carry a KRX use. */
    fun forKrx(krx: Boolean): ComparisonPairExtension? = if (krx) PAIRS else null
}
