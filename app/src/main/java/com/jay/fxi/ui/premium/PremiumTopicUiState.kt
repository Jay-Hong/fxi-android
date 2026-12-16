package com.jay.fxi.ui.premium

import com.jay.fxi.data.auth.AuthIdentityFence
import com.jay.fxi.data.remote.OwnedTopicFocus
import com.jay.fxi.data.remote.TopicDisplayOwner
import com.jay.fxi.data.remote.TopicDisplayState
import com.jay.fxi.domain.model.TopicQuoteKey
import com.jay.fxi.domain.model.FreeTab
import com.jay.fxi.domain.model.TopicDollarIndex
import com.jay.fxi.ui.free.RateRowEditor
import com.jay.fxi.ui.rates.RateRowsView
import kotlinx.datetime.Instant

/** C3b's offline and cached-price status lines, using the iOS banner texts. */
internal enum class PremiumTopicBanner(val text: String) {
    OFFLINE("오프라인 모드"),
    REFRESHING_CACHED("저장된 환율 · 최신 데이터 확인 중")
}

/**
 * What the premium topic screen draws for one owner and one accepted tab (R4-c C3b). Pure data: the presenter fills it, the
 * screen only lays it out. [lastUpdated] is the latest observed time among what is shown, and only when a banner is shown.
 * [tableUpdated] is the table's own time (P-5, iOS `업데이트:` beside the rates' title): the same latest time, whenever a row is
 * drawn. It lives with the rows, not with a banner, so the two come and go on their own.
 */
internal data class PremiumTopicUiState(
    val owner: TopicDisplayOwner?,
    val selectedTab: FreeTab?,
    val rateSections: List<RateRowsView>,
    val rowEditors: List<RateRowEditor>,
    val dollarIndex: TopicDollarIndex?,
    val statusBanner: PremiumTopicBanner?,
    val lastUpdated: Instant?,
    val tableUpdated: Instant? = null,
    val alertQuotes: Map<String, Double> = emptyMap(),
    /** K3 (S10-37): the 달러선물 alert quote by source code, on the dollar tab under [rowAccess] only; empty otherwise. */
    val krxAlertQuotes: Map<String, Double> = emptyMap(),
    val comparisonQuotes: Map<TopicQuoteKey, Double> = emptyMap(),
    /** K4 (S10-39): the 달러선물 comparison quote on the dollar and tether tabs under [rowAccess] only; null otherwise. */
    val krxComparisonQuote: Double? = null,
    /**
     * P-69: a merged or restored price for this tab's table asset exists, even one the list does not draw (Citi on the FX tabs).
     * An empty list with one is out of data, not still loading; the dollar index and KRX futures are other assets and do not count.
     */
    val tableQuotesArrived: Boolean = false,
    /** K1: the KRX access this model was drawn under; an open sheet and its answer are tied to it. Null without KRX rows. */
    val rowAccess: (() -> Boolean)? = null
) {
    /** This model when it still belongs to the current owner, grant turn and tab; [NONE] otherwise. */
    fun forCurrent(display: TopicDisplayState, focus: OwnedTopicFocus?, liveIdentity: AuthIdentityFence?): PremiumTopicUiState {
        val currentOwner = display.owner ?: return NONE
        val currentFocus = focus ?: return NONE
        return if (
            currentOwner.identity == currentFocus.identity &&
            currentOwner.identity == liveIdentity &&
            owner == currentOwner && selectedTab == currentFocus.tab
        ) this else NONE
    }

    companion object {
        val NONE = PremiumTopicUiState(null, null, emptyList(), emptyList(), null, null, null)
    }
}
