package com.jay.fxi.ui.alert

import com.jay.fxi.data.alerts.ComparisonAlertKrxPolicy
import com.jay.fxi.domain.model.ComparisonAlertSetting
import com.jay.fxi.domain.model.TopicQuoteKey
import com.jay.fxi.ui.rates.KRX_ROW_LABEL

/**
 * K4 (S10-39): how the 달러선물 leg of a comparison alert is shown, and the one comparison file that reads [KRX_ROW_LABEL]: that
 * label and one decimal, for the exact (`krx`, `usd-krw-futures`) tuple only. Every other leg keeps its screen's own name and digits.
 */
internal object ComparisonKrxDisplay {
    const val DIGITS = 1

    /** The premium editor's extra leg while its use carries the session's KRX use; never the free preview's. */
    val EXTRA = ComparisonExtraLeg(ComparisonAlertKrxPolicy.LEG, KRX_ROW_LABEL, DIGITS, ComparisonAlertKrxPolicy.PAIRS)

    fun isKrx(source: String, asset: String) = ComparisonAlertKrxPolicy.isKrx(source to asset)

    /** A stored leg's name: the label for the exact tuple, else its source's. */
    fun name(source: String, asset: String) = if (isKrx(source, asset)) KRX_ROW_LABEL else comparisonName(source)

    fun involves(row: ComparisonAlertSetting) = ComparisonAlertKrxPolicy.involves(row.originalPair())

    /** [quotes] with the 달러선물 [price] under its tuple; [quotes] itself without a price. */
    fun withQuote(quotes: ComparisonQuotes, price: Double?): ComparisonQuotes =
        if (price == null) quotes else quotes + (TopicQuoteKey(ComparisonAlertKrxPolicy.LEG.first, ComparisonAlertKrxPolicy.LEG.second) to price)
}
