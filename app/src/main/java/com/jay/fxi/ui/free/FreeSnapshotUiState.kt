package com.jay.fxi.ui.free

import com.jay.fxi.data.free.FreeSnapshotEntry
import com.jay.fxi.data.free.FreeSnapshotFreshness
import com.jay.fxi.data.free.FreeSnapshotKey
import com.jay.fxi.data.free.FreeSnapshotReadState
import com.jay.fxi.domain.model.FreeRate
import com.jay.fxi.domain.model.FreeSnapshot
import com.jay.fxi.domain.model.FreeTab
import com.jay.fxi.domain.model.GraphPeriod
import com.jay.fxi.ui.alert.BankAlertEditor
import com.jay.fxi.ui.graph.GraphPreparedBuilder
import com.jay.fxi.ui.graph.GraphSeriesStyles
import com.jay.fxi.ui.graph.PreparedGraph
import com.jay.fxi.domain.model.RateRowList
import com.jay.fxi.domain.model.RateRowPreference
import com.jay.fxi.domain.model.RateRowRoster
import com.jay.fxi.ui.rates.RateQuote
import com.jay.fxi.ui.rates.RateRowPresenter
import com.jay.fxi.ui.rates.editableRosters
import com.jay.fxi.ui.rates.RateRowsView
import com.jay.fxi.ui.rates.asRateScales
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.datetime.Instant

/** Missing entries carry no request status: neither a spinner nor an error can be inferred. */
enum class FreeSnapshotAvailability { AWAITING_SNAPSHOT, FRESH, DELAYED, UNAVAILABLE }

/**
 * A titled group of rows, as it will be drawn.
 *
 * FX and tether each draw one group. The tether payload's separate source kinds are arranged into
 * one list, with the first visible row as its reference.
 *
 * The rows keep their numbers. An earlier shape carried `(source: String, value: String)`, which
 * lost the value, the observation time and the source's identity somewhere between the snapshot and
 * the Canvas — so the screen could only print two columns of text, and every decision
 * `RateRowPresenter` makes had nowhere to land.
 */
typealias FreeSnapshotRateSection = RateRowsView

/**
 * One row as the editing sheet shows it.
 *
 * Hidden rows are here and nowhere else on the surface — a row you cannot see is exactly the row
 * you open the sheet to turn back on.
 */
data class RateRowEditEntry(
    val code: String,
    val label: String,
    val visible: Boolean,
    /**
     * Drawn only because hiding everything would have left the heading empty — D18's rescue.
     *
     * Shown as temporary rather than as a choice, and never written back: the user's own set still
     * says hidden, which is what "원본은 바꾸지 않고" asks for.
     */
    val projected: Boolean = false
)

/** One list the user can rearrange, with everything that arrived for it. */
data class RateRowEditor(
    val list: RateRowList,
    val title: String,
    val entries: List<RateRowEditEntry>,
    /**
     * The same rows as a fresh install would show them — arrival order, the default visibility, the rescue worked out over
     * the defaults. What 기본값으로 초기화 puts in the sheet; [entries] is already in the user's order, so it cannot be
     * recovered from them.
     */
    val defaults: List<RateRowEditEntry> = entries
) {
    companion object {
        /** [defaults] for [quotes] as they arrived, before any preference. */
        fun defaultsFor(list: RateRowList, quotes: List<RateQuote>): List<RateRowEditEntry> {
            val codes = quotes.map { it.id }
            val hidden = RateRowRoster.hiddenByDefault(list)
            val projected = RateRowRoster.effective(list, codes).projected
            return quotes.map { RateRowEditEntry(it.id, it.label, it.id !in hidden, it.id == projected) }
        }
    }
}

/**
 * One entry of the graph's series switch. Absent from the snapshot means absent from the row. [axisGroup] is the series' own,
 * which decides the group the switch stands in (U3).
 */
data class FreeSeriesToggle(val seriesId: String, val label: String, val visible: Boolean, val axisGroup: String? = null)

data class FreeSnapshotUiState(
    val uid: String? = null,
    /**
     * Null until the stored selection has been read.
     *
     * The distinction is load-bearing rather than cosmetic: [dataKey] is what the surface activates
     * the scheduler for, and defaulting to 달러 here would fire a request for 달러 on the way to a
     * user whose stored tab is 테더 — one wasted round trip on every cold start, against an
     * endpoint whose whole point is that clients ask for it rarely.
     */
    val selectedTab: FreeTab? = null,
    val period: GraphPeriod = DEFAULT_PERIOD,
    val availability: FreeSnapshotAvailability = FreeSnapshotAvailability.AWAITING_SNAPSHOT,
    /**
     * The as_of of the snapshot [rateSections] and [rowEditors] were built from — the one pair the table and its time are
     * (P-68). The selected period's, or, while that one has not landed, the as_of of the exact snapshot this tab last displayed:
     * changing period keeps the table on screen with the time it really has, rather than blanking it or stamping it with a
     * time it was not read at. Null when there is no table — never an expired one's.
     */
    val tableAsOf: Instant? = null,
    /** The table's snapshot is past the delay mark: the header says 업데이트 지연 beside its time. */
    val tableDelayed: Boolean = false,
    /**
     * The expired as_of the unavailable notice names — the selected period's, or the held table's while that period has not
     * landed. Null unless [availability] is UNAVAILABLE.
     */
    val expiredAsOf: Instant? = null,
    val rateSections: List<FreeSnapshotRateSection> = emptyList(),
    /** Draw-ready geometry for every series in the answer, hidden ones included. */
    val graph: PreparedGraph? = null,
    /** Which of them are drawn. The chart needs both: the frame spans all, the axes span these. */
    val visibleSeriesIds: Set<String> = emptySet(),
    /** Every series this answer carries, whether drawn or not — the row has to offer both. */
    val seriesToggles: List<FreeSeriesToggle> = emptyList(),
    /** The lists this tab lets the user rearrange. Empty on 뉴스 and before a snapshot lands. */
    val rowEditors: List<RateRowEditor> = emptyList(),
    /**
     * S7 E5d (D26): what the bank alert preview opens with — each editor bank's rate in this tab's snapshot, the hidden rows'
     * included, before any preference. Empty off the three bank tabs, for another owner, and with no live snapshot.
     */
    val previewQuotes: Map<String, Double> = emptyMap(),
    /** The as_of of the snapshot [previewQuotes] came from, kept with it even when no bank in it is an editor bank. */
    val previewAsOf: Instant? = null,
    /**
     * S8-7 (D26 for 테더): what the tether alert preview opens with — each allowed exchange's usdt-krw rate in the tether
     * snapshot, the hidden rows' included ([sourcePreviewQuotes]). Empty off 테더, for another owner, and with no live snapshot.
     */
    val sourcePreviewQuotes: Map<String, Double> = emptyMap(),
    /** The as_of of the snapshot [sourcePreviewQuotes] came from, kept with it even when no exchange in it is allowed. */
    val sourcePreviewAsOf: Instant? = null,
    val comparisonPreviewQuotes: Map<Pair<String, String>, Double> = emptyMap(),
    val comparisonPreviewAsOf: Instant? = null
) {
    /**
     * What the scheduler would be activated for.
     *
     * Null on 뉴스, and null before the stored selection has been read. Both mean the same thing to
     * the one caller that acts on it — run nothing — which is why they need no separate states.
     */
    val dataKey: FreeSnapshotKey?
        get() = selectedTab?.serverTab?.let { FreeSnapshotKey(it, period) }

    /** The header's time, iOS `"a h시 mm분" 기준` (`FreeCurrencyTabView`): "오후 3시 30분 기준". */
    val headerTimeLabel: String?
        get() = tableAsOf?.let { headerFormatter.format(it.toJavaInstant()) + " 기준" }

    /** The table's own time beside its header, iOS `기준: HH:mm`. */
    val tableTimeLabel: String?
        get() = tableAsOf?.let { "기준: " + timeFormatter.format(it.toJavaInstant()) }

    /** iOS `lastUpdatedLabel`: "마지막 갱신 12월 11일 09:30". */
    val expiredLabel: String?
        get() = expiredAsOf?.let { "마지막 갱신 " + stampFormatter.format(it.toJavaInstant()) }

    /** Also used at render time, before the effect binding a changed UID has run. */
    fun forOwner(uid: String): FreeSnapshotUiState =
        if (this.uid == uid) this else FreeSnapshotUiState(uid = uid)

    companion object {
        /**
         * 1일, as on iOS.
         *
         * The free surface opened on 3달 while everything else opened on 1일 — an inconsistency
         * rather than a decision; nothing recorded a reason for it. It also decided which period
         * the scheduler fetches first, and 1일 is the only period that will carry zoom.
         */
        val DEFAULT_PERIOD = GraphPeriod.ONE_DAY

        internal fun from(
            uid: String,
            tab: FreeTab,
            period: GraphPeriod,
            readState: FreeSnapshotReadState,
            visibleSeriesIds: Set<String>,
            rowPreferences: Map<RateRowList, RateRowPreference> = emptyMap(),
            /**
             * The answer this tab's table was last shown from, for the same owner (P-68), with its freshness now — null if
             * none has been yet.
             */
            held: FreeSnapshotEntry? = null
        ): FreeSnapshotUiState {
            val empty = FreeSnapshotUiState(uid = uid, selectedTab = tab, period = period)
            // 뉴스 has no snapshot of its own, so there is nothing here that could be stale,
            // delayed or expired — the neutral state is the whole of it.
            val key = empty.dataKey ?: return empty
            if (readState.uid != uid) return empty
            val entry = readState.entries[key] ?: return heldTable(empty, key, readState, rowPreferences, held)
            val availability = when (entry.freshness) {
                FreeSnapshotFreshness.FRESH -> FreeSnapshotAvailability.FRESH
                FreeSnapshotFreshness.DELAYED -> FreeSnapshotAvailability.DELAYED
                FreeSnapshotFreshness.UNAVAILABLE -> FreeSnapshotAvailability.UNAVAILABLE
            }
            val state = empty.copy(availability = availability)
            // Expired values must not survive in the presentation state, including chart points — and no other period's
            // table stands in for them either: iOS shows nothing over an expired answer rather than an older one.
            if (availability == FreeSnapshotAvailability.UNAVAILABLE) return state.copy(expiredAsOf = entry.snapshot.asOf)
            // Built over the whole answer, hidden series included: the time axis spans all of
            // them, so filtering here would let a toggle slide the chart sideways. All-off then
            // draws an empty frame, which `ANDROID_V2_PLAN.md §7 S2` allows outright — D18's
            // "project one candidate rather than show nothing" is a rule for source lists.
            val graph = GraphPreparedBuilder.build(entry.snapshot.graph, period)
            val tether = (entry.snapshot.rate as? FreeRate.Grouped)?.takeIf { tab == FreeTab.TETHER }
            val comparison = comparisonPreviewBasis(tab, entry.snapshot.rate, entry.snapshot.asOf)
            return state.copy(
                tableAsOf = entry.snapshot.asOf,
                tableDelayed = availability == FreeSnapshotAvailability.DELAYED,
                comparisonPreviewQuotes = comparison.first,
                comparisonPreviewAsOf = comparison.second,
                rateSections = sections(entry.snapshot.rate, rowPreferences),
                rowEditors = editors(entry.snapshot.rate, rowPreferences),
                previewQuotes = (entry.snapshot.rate as? FreeRate.Flat)?.takeIf { tab in FREE_BANK_ALERT_PREVIEW_TABS }?.let(::previewQuotes).orEmpty(),
                previewAsOf = entry.snapshot.asOf.takeIf { tab in FREE_BANK_ALERT_PREVIEW_TABS && entry.snapshot.rate is FreeRate.Flat },
                sourcePreviewQuotes = tether?.let(::sourcePreviewQuotes).orEmpty(),
                sourcePreviewAsOf = entry.snapshot.asOf.takeIf { tether != null },
                graph = graph,
                visibleSeriesIds = visibleSeriesIds,
                seriesToggles = graph.order.mapNotNull { id ->
                    graph.bySeries[id]?.let {
                        FreeSeriesToggle(id, GraphSeriesStyles.of(id, it.label).label, id in visibleSeriesIds, it.axisGroup)
                    }
                }
            )
        }

        /**
         * The table while the selected period has not landed (P-68, iOS `displayData`'s sticky `lastLoaded`): the very
         * answer this tab last showed, with its own as_of — not another period's newer warm-up, which would change the values
         * under a user who only changed period, and not a newer answer of the same period either: the selected period's own
         * answer, once it lands, may be older, and the time on screen would go forward and back with nothing touched. Only
         * the table — the chart is the period's, and the alert previews stay on the selected answer they have always read.
         * Nothing shown yet is a wait; a held answer that has expired is the expiry, named by its as_of, as iOS turns a stale
         * sticky load into `.unavailable(lastAsOf:)`. It stands only while its period is still cached for this owner, so a
         * cleared cache takes it too.
         */
        private fun heldTable(
            empty: FreeSnapshotUiState,
            key: FreeSnapshotKey,
            readState: FreeSnapshotReadState,
            preferences: Map<RateRowList, RateRowPreference>,
            pinned: FreeSnapshotEntry?
        ): FreeSnapshotUiState {
            val held = pinned?.takeIf {
                it.snapshot.tab == key.tab && FreeSnapshotKey(key.tab, it.snapshot.period) in readState.entries
            } ?: return empty
            if (held.freshness == FreeSnapshotFreshness.UNAVAILABLE) {
                return empty.copy(availability = FreeSnapshotAvailability.UNAVAILABLE, expiredAsOf = held.snapshot.asOf)
            }
            return empty.copy(
                tableAsOf = held.snapshot.asOf,
                tableDelayed = held.freshness == FreeSnapshotFreshness.DELAYED,
                rateSections = sections(held.snapshot.rate, preferences),
                rowEditors = editors(held.snapshot.rate, preferences)
            )
        }

        /**
         * Each editor bank's rate, in payload order, when it is finite and positive. Citi, KRX and anything unknown are not editor
         * banks. A bank's first entry claims it even when its value is unusable — a later one never repairs it — which is the
         * sanitizer's own rule; it already keeps one entry per bank, and this holds without relying on it.
         */
        internal fun previewQuotes(rate: FreeRate.Flat): Map<String, Double> {
            val allowed = BankAlertEditor.BANK_CHOICES.mapTo(HashSet()) { it.code }
            val claimed = HashSet<String>()
            val out = LinkedHashMap<String, Double>()
            for (entry in rate.entries) {
                if (entry.bank !in allowed || !claimed.add(entry.bank)) continue
                if (entry.rate.isFinite() && entry.rate > 0) out[entry.bank] = entry.rate
            }
            return out
        }

        /**
         * Empty groups are dropped rather than shown as headings with nothing under them.
         *
         * Each scale is presented once. Tether supplies one scale for its combined source list.
         */
        private fun sections(
            rate: FreeRate,
            preferences: Map<RateRowList, RateRowPreference>
        ): List<FreeSnapshotRateSection> {
            // A list the user can still open keeps its heading even when it draws nothing, because
            // the heading is where the button that reopens the sheet lives. Drop it and someone who
            // hid everything is left with a sentence and no way back.
            //
            // "Can still open" means the payload actually carried rows for it. A heading with
            // nothing behind it and nothing to edit is noise, and that is the empty-answer case.
            val openable = rate.editableRosters().filterValues { it.isNotEmpty() }.keys
            return rate.asRateScales(preferences).flatMap { RateRowPresenter.present(it) }
                .filter { it.rows.isNotEmpty() || it.list in openable }
        }

        /**
         * What the sheet edits, built from the payload rather than from the sections.
         *
         * A hidden row is not in a section, so a sheet built from sections could never show it —
         * and then nothing could ever be turned back on.
         */
        private fun editors(
            rate: FreeRate,
            preferences: Map<RateRowList, RateRowPreference>
        ): List<RateRowEditor> = rate.editableRosters().mapNotNull { (list, quotes) ->
            if (quotes.isEmpty()) return@mapNotNull null
            val preference = preferences[list]
            val hidden = RateRowRoster.hidden(list, preference)
            val projected = RateRowRoster.effective(list, quotes.map { it.id }, preference).projected
            val byCode = quotes.associateBy { it.id }
            val entries = RateRowRoster.arrangement(list, quotes.map { it.id }, preference)
                .mapNotNull { code ->
                    byCode[code]?.let {
                        RateRowEditEntry(code, it.label, code !in hidden, code == projected)
                    }
                }
            RateRowEditor(list, list.editorTitle, entries, RateRowEditor.defaultsFor(list, quotes))
        }

        /** What the sheet is called. The heading it edits, not the type's name. */
        private val RateRowList.editorTitle: String
            get() = when (this) {
                RateRowList.FX_BANKS -> "은행 순서 설정"
                RateRowList.TETHER_EXCHANGES -> "소스 순서 설정"
            }

        private val zone = ZoneId.of("Asia/Seoul")
        private val headerFormatter = DateTimeFormatter.ofPattern("a h시 mm분", Locale.KOREAN).withZone(zone)
        private val timeFormatter = DateTimeFormatter.ofPattern("HH:mm").withZone(zone)
        private val stampFormatter = DateTimeFormatter.ofPattern("M월 d일 HH:mm").withZone(zone)
        private val dateFormatter = DateTimeFormatter.ofPattern("MM.dd").withZone(zone)

        private fun Instant.toJavaInstant() = java.time.Instant.ofEpochSecond(epochSeconds, nanosecondsOfSecond.toLong())

    }
}
