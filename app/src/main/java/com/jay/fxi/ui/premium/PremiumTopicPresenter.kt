package com.jay.fxi.ui.premium

import com.jay.fxi.data.alerts.SourceAlertKrxPolicy
import com.jay.fxi.data.auth.AuthIdentityFence
import com.jay.fxi.data.remote.OwnedTopicFocus
import com.jay.fxi.data.remote.TopicConnectionDisplay
import com.jay.fxi.data.remote.TopicDisplayState
import com.jay.fxi.domain.model.TopicQuoteKey
import com.jay.fxi.domain.model.FreeTab
import com.jay.fxi.domain.model.RateSourceSets
import com.jay.fxi.domain.model.RateRowList
import com.jay.fxi.domain.model.RateRowPreference
import com.jay.fxi.domain.model.RateRowRoster
import com.jay.fxi.ui.free.RateRowEditEntry
import com.jay.fxi.ui.free.RateRowEditor
import com.jay.fxi.ui.rates.RateQuote
import com.jay.fxi.ui.rates.RateRowPresenter
import com.jay.fxi.ui.rates.KrxRowGate
import com.jay.fxi.ui.rates.premiumDisplayFor
import com.jay.fxi.ui.rates.premiumEditableRostersFor
import com.jay.fxi.ui.rates.premiumEntriesFor
import com.jay.fxi.ui.rates.editableRostersFor

/**
 * R4-c C3b: turns the session's display state, the accepted tab and the live identity into what the premium screen draws.
 * Pure: no Compose, Android, clock, network or store. Prices are drawn through the free tab's own projection and presenter.
 */
internal object PremiumTopicPresenter {
    /**
     * [preferences] must be the ones accepted for the current identity; the map carries no identity of its own. [rowAccess] is the
     * display's KRX access the caller has just checked again for this tab (K1); null draws exactly the rows drawn before K1.
     */
    fun present(
        display: TopicDisplayState,
        focus: OwnedTopicFocus?,
        liveIdentity: AuthIdentityFence?,
        preferences: Map<RateRowList, RateRowPreference> = emptyMap(),
        rowAccess: (() -> Boolean)? = null
    ): PremiumTopicUiState {
        val owner = display.owner ?: return PremiumTopicUiState.NONE
        val acceptedFocus = focus ?: return PremiumTopicUiState.NONE
        if (owner.identity != acceptedFocus.identity || owner.identity != liveIdentity) {
            return PremiumTopicUiState.NONE
        }

        val tab = acceptedFocus.tab
        val gate = KrxRowGate(rowAccess != null, display.tetherReceived, display.rowQuoteCurrent)
        val projection = display.rates.premiumDisplayFor(tab, preferences, gate)
        // The alert and comparison inputs below keep the ordinary rosters: KRX rows reach the table and the sheet only (K1).
        val rosters = display.rates.editableRostersFor(tab)
        val rowEditors = if (gate.visible && (tab == FreeTab.USD || tab == FreeTab.TETHER)) {
            editors(display.rates.premiumEditableRostersFor(tab, gate), preferences, premium = true)
        } else editors(rosters, preferences)
        // S8-5b: the tether tab's alert quotes are every arrived exchange USDT/KRW quote, hidden rows included (the iOS
        // last-known merge); the three FX tabs keep their bank quotes. Other assets in the tether list never enter.
        val alertQuotes = when (tab) {
            FreeTab.TETHER -> {
                val tetherAsset = RateSourceSets.TAB_ASSETS.getValue(requireNotNull(FreeTab.TETHER.serverTab))
                rosters[RateRowList.TETHER_EXCHANGES].orEmpty().filter { it.id in RateSourceSets.EXCHANGES && it.asset == tetherAsset }
            }
            else -> rosters[RateRowList.FX_BANKS].orEmpty()
        }
            .filter { it.value.isFinite() && it.value > 0.0 }
            .associate { it.id to it.value }
        // K3 (S10-37): the dollar tab's 달러선물 alert quote, only under the KRX access this model is drawn under and only while
        // its held price may be drawn (the K1 rows' rule); the bank quotes above stay without it.
        val krxAlertQuotes = if (tab == FreeTab.USD && gate.visible) {
            display.rates.premiumEditableRostersFor(tab, gate)[RateRowList.FX_BANKS].orEmpty()
                .filter { it.id == SourceAlertKrxPolicy.SOURCE && it.asset == SourceAlertKrxPolicy.ASSET }
                .filter { it.value.isFinite() && it.value > 0.0 }
                .associate { it.id to it.value }
        } else emptyMap()
        // K4 (S10-39): the 달러선물 comparison quote on the dollar and tether tabs, under the same rule; [comparisonQuotes] stays
        // without it, and only the dollar-tab difference and the tether kimchi sections add it.
        val krxComparisonQuote = if (gate.visible && (tab == FreeTab.USD || tab == FreeTab.TETHER)) {
            val list = if (tab == FreeTab.USD) RateRowList.FX_BANKS else RateRowList.TETHER_EXCHANGES
            display.rates.premiumEditableRostersFor(tab, gate)[list].orEmpty()
                .firstOrNull { it.id == SourceAlertKrxPolicy.SOURCE && it.asset == SourceAlertKrxPolicy.ASSET }
                ?.value?.takeIf { it.isFinite() && it > 0.0 }
        } else null
        val comparisonQuotes = buildMap {
            for (quote in rosters.values.flatten()) {
                val asset = quote.asset ?: continue
                if (quote.value.isFinite() && quote.value > 0.0) {
                    put(TopicQuoteKey(quote.id, asset), quote.value)
                }
            }
        }
        val editableLists = rowEditors.map { it.list }.toSet()
        val sections = projection.scales.flatMap { RateRowPresenter.present(it) }
            .filter { it.rows.isNotEmpty() || it.list in editableLists }
        val dollarIndex = projection.dollarIndex.takeIf { tab == FreeTab.USD || tab == FreeTab.TETHER }
        val banner = when {
            display.connection == TopicConnectionDisplay.OFFLINE -> PremiumTopicBanner.OFFLINE
            display.containsSeed && !display.cachedRefreshResolved -> PremiumTopicBanner.REFRESHING_CACHED
            else -> null
        }
        val drawnAt = sections.flatMap { section -> section.rows.map { it.observedAt } }
        val latest = (drawnAt + listOfNotNull(dollarIndex?.at)).maxOrNull()
        val lastUpdated = if (banner == null) null else latest
        val tableUpdated = if (drawnAt.isEmpty()) null else latest
        val tableAsset = tab.serverTab?.let { RateSourceSets.TAB_ASSETS[it] }
        val tableQuotesArrived = tableAsset != null && display.rates.quotes.keys.any { it.asset == tableAsset }
        return PremiumTopicUiState(
            owner = owner,
            selectedTab = tab,
            rateSections = sections,
            rowEditors = rowEditors,
            dollarIndex = dollarIndex,
            statusBanner = banner,
            lastUpdated = lastUpdated,
            tableUpdated = tableUpdated,
            alertQuotes = alertQuotes,
            krxAlertQuotes = krxAlertQuotes,
            comparisonQuotes = comparisonQuotes,
            krxComparisonQuote = krxComparisonQuote,
            tableQuotesArrived = tableQuotesArrived,
            rowAccess = rowAccess
        )
    }

    /**
     * The next preference for [list] after the sheet answered with [order] and [hidden] over what it [seeded] — or, with
     * [reset], over the default order it reset to. The rule is [RateRowRoster.answer], shared with the free surface.
     */
    fun nextRowPreference(
        list: RateRowList,
        stored: RateRowPreference?,
        seeded: List<String>,
        order: List<String>,
        hidden: Set<String>,
        reset: Boolean = false,
        resetDefaults: Set<String> = RateRowRoster.hiddenByDefault(list)
    ): RateRowPreference = RateRowRoster.answer(list, stored, seeded, order, hidden, reset, resetDefaults)

    /**
     * Built from every arrived quote so a hidden row can still be turned back on. With [premium] the sheet uses the table's own
     * premium order, hidden set and rescue; its second list is what 기본값으로 초기화 puts in the sheet (K1).
     */
    private fun editors(
        rosters: Map<RateRowList, List<RateQuote>>,
        preferences: Map<RateRowList, RateRowPreference>,
        premium: Boolean = false
    ): List<RateRowEditor> = rosters.mapNotNull { (list, quotes) ->
        if (quotes.isEmpty()) return@mapNotNull null
        val preference = preferences[list]
        if (premium) return@mapNotNull RateRowEditor(
            list, list.editorTitle, quotes.premiumEntriesFor(list, preference), quotes.premiumEntriesFor(list, null)
        )
        val codes = quotes.map { it.id }
        val hidden = RateRowRoster.hidden(list, preference)
        val projected = RateRowRoster.effective(list, codes, preference).projected
        val byCode = quotes.associateBy { it.id }
        val entries = RateRowRoster.arrangement(list, codes, preference).mapNotNull { code ->
            byCode[code]?.let { RateRowEditEntry(code, it.label, code !in hidden, code == projected) }
        }
        RateRowEditor(list, list.editorTitle, entries, RateRowEditor.defaultsFor(list, quotes))
    }

    private val RateRowList.editorTitle: String
        get() = when (this) {
            RateRowList.FX_BANKS -> "은행 순서 설정"
            RateRowList.TETHER_EXCHANGES -> "소스 순서 설정"
        }
}
