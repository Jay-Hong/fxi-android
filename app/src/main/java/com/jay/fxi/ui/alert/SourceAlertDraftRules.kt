package com.jay.fxi.ui.alert

import com.jay.fxi.data.remote.dto.RepeatIntervalChange
import com.jay.fxi.domain.model.AlertCondition
import com.jay.fxi.domain.model.RepeatInterval
import java.math.BigDecimal
import java.math.RoundingMode
import kotlin.math.floor

/**
 * S8-7 (`R4c/S8/s8_7_contract.codex.r2.md` §2): the tether alert draft's pure rules, shared by the premium add editor and the
 * free preview — the first input, an explicit source pick, the whole-won text of a quote, its usable value and range, and the
 * one line that describes an add's repeat choice. It knows no policy, no user, no saved model, no mode and no result, so the
 * free preview can use it without reaching any of them.
 */
internal object SourceAlertDraftRules {

    /** An add's first input: [preferred] when it is one of [sources], else the first; below; once; the quote's whole won. */
    fun seed(sources: List<String>, quotes: Map<String, Double>, preferred: String?, digits: Int = 0): SourceAlertEditorInput {
        val source = preferred?.takeIf { it in sources } ?: sources.first()
        return SourceAlertEditorInput(
            source = source,
            condition = AlertCondition.BELOW,
            thresholdText = usableQuote(quotes[source])?.let { formatThreshold(it, digits) }.orEmpty(),
            repeat = RepeatIntervalChange.Once
        )
    }

    /** An add's explicit pick of [source]: refilled from its quote when there is one; without one the typed text stays. */
    fun pick(input: SourceAlertEditorInput, source: String, quotes: Map<String, Double>, digits: Int = 0): SourceAlertEditorInput =
        input.copy(source = source, thresholdText = usableQuote(quotes[source])?.let { formatThreshold(it, digits) } ?: input.thresholdText)

    /** The repeat card's line for an add (under "반복 발송"): once when [interval] is null, else the repeat at that interval. */
    fun addRepeatDescription(interval: RepeatInterval?): String =
        if (interval == null) "조건 충족 시 1회만 발송" else "조건 충족 동안 ${interval.everyLabel} 발송"

    /** The first line of the note under the repeat card (iOS `infoBanner`): once when [interval] is null, else the repeat. */
    fun addRepeatBanner(interval: RepeatInterval?): String =
        if (interval == null) "알림은 1회 발송 후 자동으로 꺼집니다" else "조건이 충족되는 동안 ${interval.everyLabel} 반복 발송됩니다"

    /** A whole won ([digits] 0) or [digits] decimals always shown (the 달러선물's 0.1), no grouping: a quote's seed and a row's value. */
    fun formatThreshold(value: Double, digits: Int = 0): String =
        BigDecimal.valueOf(value).setScale(digits, RoundingMode.HALF_UP).toPlainString()

    /**
     * The decimal input as typed, rounded to the nearest won (or [digits] decimals), half up, in exact decimal; null for an empty, malformed, negative,
     * zero or overflowing input, or one that rounds to zero. [allowZero] keeps zero, for what the − / ＋ buttons step from
     * (iOS steps from the typed `0` rather than from the quote).
     */
    fun normalize(text: String, allowZero: Boolean = false, digits: Int = 0): Double? {
        if (text.isEmpty() || text.any { it !in '0'..'9' && it != '.' } || text.count { it == '.' } > 1) return null
        val value = text.toBigDecimalOrNull() ?: return null
        if (value.signum() < 0 || (value.signum() == 0 && !allowZero)) return null
        return value.setScale(digits, RoundingMode.HALF_UP).toDouble().takeIf { it.isFinite() && (it > 0 || allowZero) }
    }

    /** A quote the editor can use: finite and positive. */
    fun usableQuote(quote: Double?): Double? = quote?.takeIf { it.isFinite() && it > 0 }

    /** `[round10(0.5q), round10(1.5q)]`, both ends included; none without a usable quote or for a non-finite bound. */
    fun range(quote: Double?): ClosedFloatingPointRange<Double>? {
        val q = usableQuote(quote) ?: return null
        val lower = floor(q * 0.5 / 10.0 + 0.5) * 10.0
        val upper = floor(q * 1.5 / 10.0 + 0.5) * 10.0
        return if (lower.isFinite() && upper.isFinite()) lower..upper else null
    }
}
