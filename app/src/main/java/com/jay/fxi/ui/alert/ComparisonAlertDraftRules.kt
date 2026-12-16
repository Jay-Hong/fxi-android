package com.jay.fxi.ui.alert

import com.jay.fxi.data.alerts.ComparisonAlertDraft
import com.jay.fxi.data.alerts.ComparisonAlertPair
import com.jay.fxi.data.alerts.ComparisonPairExtension
import com.jay.fxi.domain.model.Bank
import com.jay.fxi.domain.model.ComparisonAlertSetting
import com.jay.fxi.domain.model.Exchange
import com.jay.fxi.domain.model.RateSourceSets
import com.jay.fxi.domain.model.RepeatInterval
import com.jay.fxi.domain.model.TopicQuoteKey
import java.util.Locale
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor

internal typealias ComparisonLeg = Pair<String, String>
internal typealias ComparisonQuotes = Map<TopicQuoteKey, Double>

/**
 * How far from a grid point, in grid units, a stored threshold still counts as on it: 2^-39, one ulp of 10000.0, which covers
 * the largest grid index the ranges reach (999 on the 0.1 grid is 9990). In the measured sample of tenth-unit pairs with both
 * operands and their mathematical sum within ±999.9, the largest grid-unit error was 2^-40.
 * The stored values 0.09999991 and 4.99999999 both exceed the tolerance.
 */
private const val GRID_TOLERANCE = 1.8189894035458565E-12

internal fun ComparisonAlertSetting.originalPair() =
    ComparisonAlertPair(tab, diffType, leftSource to leftAsset, rightSource to rightAsset)

internal fun comparisonName(code: String) =
    Exchange.fromCode(code)?.displayName ?: Bank.fromCode(code)?.shortName ?: code

private fun fixed(value: Double, digits: Int, signed: Boolean = false) =
    String.format(Locale.ROOT, "%${if (signed) "+" else ""}.${digits}f", value)

private fun general(value: Double, signed: Boolean = false): String {
    val text = String.format(Locale.ROOT, if (signed) "%+g" else "%g", if (value == 0.0) 0.0 else value)
    val mantissa = text.substringBefore('e')
    val number = if ('.' in mantissa) mantissa.trimEnd('0').trimEnd('.') else mantissa
    return number + text.removePrefix(mantissa)
}

internal fun ComparisonQuotes.price(leg: ComparisonLeg) =
    get(TopicQuoteKey(leg.first, leg.second))?.takeIf { it.isFinite() && it > 0.0 }

/**
 * K4: a leg a premium editor may offer beyond the general candidates, with the policy that admits its pairs and how it is shown.
 * Pure values the caller picks; the free preview, and an editor without them, keep the general candidates and policy.
 */
internal data class ComparisonExtraLeg(
    val leg: ComparisonLeg, val name: String, val digits: Int, val extension: ComparisonPairExtension
)

internal enum class ComparisonTone { Up, Down, Neutral }
internal enum class ComparisonCondition(val label: String) {
    Above("△ 이상"), Below("▽ 이하"), Unknown("조건 선택")
}

internal fun nextOperator(current: String) = if (current == "gte") "lte" else "gte"

internal data class ComparisonFields(
    val tab: String, val kind: String, val editing: Boolean, val selection: List<ComparisonLeg>,
    val threshold: Double, val operator: String = "gte", val repeatSeconds: Int? = null,
    val wide: Boolean = false, val manual: Boolean = false, val extra: ComparisonExtraLeg? = null
) {
    val signed get() = kind == "signed"
    val title get() = (if (signed) "김프 알림" else "비교 알림") + if (editing) " 수정" else ""
    val heading get() = if (signed) "김프 기준" else "차이 기준"
    val guidance get() = if (tab == "tether") "비교할 거래소 2곳을 선택해주세요" else "비교할 은행 2곳을 선택해주세요"
    val pair get() = if (selection.size == 2) ComparisonAlertPair(tab, kind, selection[0], selection[1]) else null
    val repeatLabel get() = if (repeatSeconds == null) "한번만" else RepeatInterval.from(repeatSeconds)?.label ?: "기존 반복 간격 유지"
    /** S10-31: the tether editor's repeat lines (`SourceAlertDraftRules`); a kept interval off the catalogue only says it repeats. */
    val repeats get() = repeatSeconds != null
    val repeatDescription get() = when {
        repeatSeconds == null -> SourceAlertDraftRules.addRepeatDescription(null)
        else -> RepeatInterval.from(repeatSeconds)?.let(SourceAlertDraftRules::addRepeatDescription) ?: "조건 충족 동안 반복 발송"
    }
    val repeatBanner get() = when {
        repeatSeconds == null -> SourceAlertDraftRules.addRepeatBanner(null)
        else -> RepeatInterval.from(repeatSeconds)?.let(SourceAlertDraftRules::addRepeatBanner) ?: "조건이 충족되는 동안 반복 발송됩니다"
    }
    /** S10-31: the banner's scope line. The kimchi spread is the signed won difference, base minus counter; its percent only annotates. */
    val bannerScope get() = if (signed) "김프는 테더 시세에서 비교 시세를 뺀 금액(원)입니다"
        else "두 시세의 차이(원)가 설정 조건을 충족하면 알림을 보내드립니다"
    val fieldText get() = when {
        signed -> general(threshold, true)
        tab == "tether" -> general(threshold)
        else -> fixed(threshold, 1)
    }
    val exactText get() = threshold.toString().takeIf { editing && fieldText.toDoubleOrNull() != threshold && threshold.isFinite() }
    /** The name [leg] is shown under: the extra leg's own, else its source's. */
    fun name(leg: ComparisonLeg) = extra?.takeIf { it.leg == leg }?.name ?: comparisonName(leg.first)

    val summary: String? get() {
        val p = pair ?: return null
        val a = name(p.left)
        val b = name(p.right)
        val above = operator == "gte"
        if (!above && operator != "lte") return null
        val text = if (signed) {
            "$a 김프가 $b 대비 ${general(threshold, true)}원 " + if (above) "이상으로 오르면 알려드려요" else "이하로 떨어지면 알려드려요"
        } else {
            "$a·$b 차이가 ${general(abs(threshold))}원 " + if (above) "이상 벌어지면 알려드려요" else "이내로 좁혀지면 알려드려요"
        }
        return "\"$text\""
    }

    val conditionLabel get() = when (operator) {
        "gte" -> ComparisonCondition.Above
        "lte" -> ComparisonCondition.Below
        else -> ComparisonCondition.Unknown
    }

    fun headline(): String = when {
        !signed && pair == null -> guidance
        operator != "gte" && operator != "lte" -> "알림 조건을 선택해주세요"
        !signed -> requireNotNull(summary)
        else -> summary ?: "알림 조건을 선택해주세요"
    }

    fun currentTone(diff: Double) =
        if (!signed || diff >= 0.0) ComparisonTone.Up else ComparisonTone.Down

    fun thresholdTone(threshold: Double) = when {
        !signed -> ComparisonTone.Neutral
        threshold >= 0.0 -> ComparisonTone.Up
        else -> ComparisonTone.Down
    }

    /** The side's choices: the extra leg first where its policy pairs it with one of the other side's general choices. */
    fun candidates(right: Boolean = false): List<ComparisonLeg> {
        val extraLeg = extra?.takeIf { e ->
            generalCandidates(!right).any { other ->
                ComparisonAlertPair(tab, kind, if (right) other else e.leg, if (right) e.leg else other).supported(e.extension)
            }
        }?.leg
        return listOfNotNull(extraLeg) + generalCandidates(right)
    }

    private fun generalCandidates(right: Boolean): List<ComparisonLeg> {
        val asset = RateSourceSets.TAB_ASSETS[tab] ?: return emptyList()
        if (signed && tab != "tether" || kind !in setOf("signed", "absolute")) return emptyList()
        return when {
            signed && right -> listOf("investing", "kb", "hana").map { it to "usd-krw" }
            tab == "tether" -> RateSourceSets.EXCHANGES.map { it to asset }
            else -> RateSourceSets.FX_GRAPH_SOURCES.map { it to asset }
        }
    }

    fun pairs() = candidates().flatMap { left ->
        candidates(right = true).map { right -> ComparisonAlertPair(tab, kind, left, right) }
    }.filter { it.supported(extra?.extension) }

    fun caption(leg: ComparisonLeg, quotes: ComparisonQuotes): String? = quotes.price(leg)?.let {
        fixed(it, when {
            extra != null && leg == extra.leg -> extra.digits
            signed && leg.second == "usd-krw" -> 2
            tab == "tether" -> 0
            else -> 1
        })
    }

    fun difference(quotes: ComparisonQuotes): Double? {
        val p = pair ?: return null
        return (quotes.price(p.left) ?: return null) - (quotes.price(p.right) ?: return null)
    }

    fun current(quotes: ComparisonQuotes): List<String> {
        val p = pair ?: return emptyList()
        val difference = difference(quotes) ?: return emptyList()
        val a = name(p.left)
        val b = name(p.right)
        return if (signed) listOf("지금 $a-$b", fixed(difference, 1, true) + "원",
            fixed(difference / quotes.price(p.right)!! * 100, 2, true) + "%")
        else listOf("지금 $a↔$b", fixed(abs(difference), if (tab == "tether") 0 else 1) + "원")
    }

    private val scale get() = if (signed && !wide || !signed && tab != "tether") 10 else 1
    private val low get() = if (!signed) 0.0 else if (wide) -1000.0 else -100.0
    private val high get() = if (!signed) 999.0 else -low

    private fun units(value: Double): Double {
        val scaled = value * scale
        return Math.copySign(floor(abs(scaled)) + if (abs(scaled) % 1 >= 0.5) 1.0 else 0.0, scaled)
    }

    private fun nearest(value: Double) = units(value) / scale

    private fun suggest(quotes: ComparisonQuotes): ComparisonFields {
        val diff = difference(quotes)
        // K4: a pair with the extra leg makes no suggestion without both prices; the threshold stays as it is.
        if (diff == null && extra != null && extra.leg in selection) return this
        val target = if (signed) diff?.let { nearest(it.coerceIn(low, high)) } ?: threshold
            else ((units(abs(diff ?: 0.0).coerceAtMost(high)) + 1.0) / scale).coerceAtMost(high)
        return copy(threshold = target, manual = false)
    }

    fun select(leg: ComparisonLeg, right: Boolean, quotes: ComparisonQuotes): ComparisonFields {
        if (leg !in candidates(right)) return this
        val next = when {
            signed -> selection.toMutableList().apply { this[if (right) 1 else 0] = leg }
            leg in selection -> selection - leg
            else -> selection.takeLast(1) + leg
        }
        val updated = copy(selection = next)
        if (next.size == 2 && updated.pair?.supported(extra?.extension) != true) return this
        return if (editing) updated else updated.suggest(quotes)
    }

    fun condition(value: String, quotes: ComparisonQuotes): ComparisonFields {
        val next = copy(operator = value)
        return if (editing || signed || value == operator) next else next.suggest(quotes)
    }

    fun widen(quotes: ComparisonQuotes): ComparisonFields {
        if (!signed || wide) return this
        val next = copy(wide = true)
        val target = if (!editing && !manual) difference(quotes) ?: threshold else threshold
        return next.copy(threshold = next.nearest(target.coerceIn(next.low, next.high)))
    }

    /**
     * Polish r2 U6 (iOS `PrecisionHoldStepperButton`): the 0.1 grid steps as iOS `.fx`, the whole-won grid as `.integer`, inside
     * this range. A fresh [ThresholdStepEngine] serves one press.
     */
    val stepPolicy get() = if (scale == 10) ThresholdStepPolicy.FX else ThresholdStepPolicy.INTEGER
    fun stepEngine() = ThresholdStepEngine(stepPolicy, low..high)

    /**
     * The first move of a press on a value the engine cannot step as it is: one stored off this grid lands on the nearest grid
     * point in the pressed direction (50.55 → ＋ 50.6, − 50.5; 3.2 on the whole won → − 3), one outside the range on its nearer
     * end, and a value that is not a number on the end of its sign (NaN on the low end). Null for a value on the grid inside
     * the range; that one the engine steps. The grid test allows float noise, so 0.1 + 0.2 (3.0000000000000004 tenths) is on it,
     * but zero only when exact: the kimchi field shows a tiny value beside it as it is. A landing on zero is a plain zero.
     */
    private fun landing(direction: Int): Double? = when {
        !threshold.isFinite() -> if (threshold > 0.0) high else low
        threshold !in low..high -> threshold.coerceIn(low, high)
        else -> {
            val scaled = threshold * scale
            val nearest = Math.rint(scaled)
            if (scaled == nearest || (nearest != 0.0 && abs(scaled - nearest) <= GRID_TOLERANCE)) null
            else (if (direction > 0) ceil(scaled) else floor(scaled)) / scale + 0.0
        }
    }

    /** A tap: the landing if there is one, else one engine tap. */
    fun step(direction: Int): ComparisonFields = stepped(landing(direction) ?: stepEngine().tap(threshold, direction))

    /** One tick of a hold on [engine] (made by [stepEngine] at the press): the new fields and the delay before the next tick. */
    fun holdStep(engine: ThresholdStepEngine, direction: Int): Pair<ComparisonFields, Long> {
        val step = landing(direction)?.let(engine::landed) ?: engine.next(threshold, direction)
        return stepped(step.value) to step.delayMs
    }

    private fun stepped(value: Double) = copy(threshold = value.coerceIn(low, high), manual = true)

    fun draft(): ComparisonAlertDraft? {
        val target = pair ?: return null
        val repeat = RepeatInterval.from(repeatSeconds)
        if (repeatSeconds != null && repeat == null) return null
        if (abs(threshold) > 10000.0) return null
        return ComparisonAlertDraft(target, operator, threshold, repeat).takeIf { it.supported(extra?.extension) }
    }

    fun duplicate(rows: List<ComparisonAlertSetting>, self: Int?) = rows.any { row ->
        row.id != self && row.operator == operator && pair?.matches(row.originalPair()) == true &&
            abs(row.threshold - threshold) < 0.001
    }

    companion object {
        fun create(tab: String, kind: String, quotes: ComparisonQuotes, extra: ComparisonExtraLeg? = null): ComparisonFields {
            if (kind != "signed") return ComparisonFields(tab, kind, false, emptyList(), 2.0, extra = extra)
            val seed = ComparisonFields(tab, kind, false, listOf("bithumb" to "usdt-krw", "investing" to "usd-krw"), 0.0,
                extra = extra)
            val diff = seed.difference(quotes) ?: return seed
            return seed.copy(wide = abs(diff) > 100).suggest(quotes)
        }

        fun restore(row: ComparisonAlertSetting, extra: ComparisonExtraLeg? = null) = ComparisonFields(row.tab, row.diffType, true,
            listOf(row.leftSource to row.leftAsset, row.rightSource to row.rightAsset), row.threshold,
            row.operator, row.repeatIntervalSec, row.diffType == "signed" && abs(row.threshold) > 100, extra = extra)
    }
}
