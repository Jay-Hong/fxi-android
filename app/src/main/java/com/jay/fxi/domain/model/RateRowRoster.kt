package com.jay.fxi.domain.model

/**
 * A list of quotes the user could reorder or hide as a unit.
 *
 * The FX banks and the tether sources are each one editable list. The tether list includes its
 * USD/KRW sources and USDT/KRW exchanges under the existing stored key.
 */
enum class RateRowList {
    FX_BANKS,
    TETHER_EXCHANGES;

    /**
     * The name the store writes down.
     *
     * Separate from [name] on purpose, the same way `FreeTab.storageValue` is: renaming or
     * reordering the constants must not silently orphan what is already on disk.
     */
    val storageValue: String get() = name
}

/**
 * What one user has said about one list. Either half may be absent, and absent is not empty.
 *
 * [order] absent means "no opinion — draw them in the order they arrived". Recording an order the
 * user never asked for would freeze the list as it happened to be on the day they hid something,
 * and a source the server added later would land at the end for good.
 *
 * [hidden] absent means the defaults apply. An empty set is an opinion of its own: show everything,
 * including what the defaults hide.
 */
data class RateRowPreference(
    val order: List<String>? = null,
    val hidden: Set<String>? = null
)

/** What a list draws, and whether any of it is there only because the alternative was nothing. */
data class RateRowSelection(
    val codes: List<String>,
    /**
     * The row D18 rescued, if one was needed.
     *
     * It is not a change to what the user stored, which is why it travels beside [codes] instead of
     * being folded into them — the sheet shows it as temporary, and nothing saves it back.
     */
    val projected: String? = null
)

/**
 * Who is on the list, and in what order.
 *
 * `SourcePreferenceManager`'s job on iOS. The stored half comes from `RateRowPreferenceStore`; the
 * defaults and the projection both halves go through live here, with no Android or storage types in
 * sight so the rules can be checked without a device.
 */
object RateRowRoster {

    /**
     * Default hidden codes among the sources supplied to this roster.
     *
     * FX hides Citi (`ANDROID_V2_PLAN.md §7 S1.5`); tether hides investing and kb. These are
     * roster defaults. Free FX excludes Citi before building the editable list.
     */
    fun hiddenByDefault(list: RateRowList): Set<String> = when (list) {
        RateRowList.FX_BANKS -> setOf("citi")
        RateRowList.TETHER_EXCHANGES -> setOf("investing", "kb")
    }

    /**
     * The codes to draw, in order.
     *
     * D18: eligible is the visible set intersected with what actually arrived. Order is the user's
     * where they have given one, and a code they have never seen is appended in the order it
     * arrived rather than dropped — the sanitizer already decided what may be shown, and a source
     * this app has not been taught about is still a real quote.
     *
     * **The rescue does not change what is stored.** When everything eligible is hidden, one
     * default-visible row is drawn so the heading is not left empty, and it comes back as
     * [RateRowSelection.projected] rather than folded into the codes as though it had been chosen.
     * If not even a default-visible row arrived, nothing is drawn — putting a hidden-by-default row
     * back would say the opposite of what the default says, and that case is reachable: the
     * sanitizer drops entries one at a time, so a payload can hold Citi alone.
     */
    fun effective(
        list: RateRowList,
        present: List<String>,
        preference: RateRowPreference? = null
    ): RateRowSelection {
        val hidden = hidden(list, preference)
        val ordered = arrangement(list, present, preference)
        val eligible = ordered.filterNot { it in hidden }
        if (eligible.isNotEmpty()) return RateRowSelection(eligible)

        val rescued = ordered.firstOrNull { it !in hiddenByDefault(list) }
            ?: return RateRowSelection(emptyList())
        return RateRowSelection(listOf(rescued), projected = rescued)
    }

    /**
     * Every code that arrived, in the order the list draws them — **hidden ones included**.
     *
     * What [effective] shows is a filter over this. The editing sheet needs the unfiltered version,
     * because a row you cannot see is exactly the row you opened the sheet to turn back on.
     *
     * The user's order is honoured, and anything they have not seen keeps the place it arrived in.
     * Appending rather than inserting is the honest choice: a stored order says nothing about where
     * a code nobody has arranged belongs, and guessing a neighbour for it would move rows the user
     * did arrange.
     */
    fun arrangement(
        list: RateRowList,
        present: List<String>,
        preference: RateRowPreference? = null
    ): List<String> {
        val stored = preference?.order ?: return present
        val arrived = present.toSet()
        return stored.filter { it in arrived } + present.filterNot { it in stored }
    }

    /** What this user hides on this list — their own set when they have one, the defaults otherwise. */
    fun hidden(list: RateRowList, preference: RateRowPreference? = null): Set<String> =
        preference?.hidden ?: hiddenByDefault(list)

    /**
     * What to store after the editing sheet answered [order] and [hidden] over what it was opened on.
     *
     * The free surface and the paid one both store through here, so a rule cannot drift between them.
     *
     * **Only the submitted codes are the sheet's to speak for** — [order] is every code it showed. A code that did not arrive
     * keeps its seat in a stored order and its stored visibility: opening the sheet on a thin day and pressing 완료 must not
     * forget the choices about a source that happened to be absent. An axis the user did not touch stays as it was: an order
     * equal to [seeded] is not written down, because recording the arrival order would freeze the list and send every source
     * the server adds later to the end. A hidden set, once there is one, is stored as given — an empty set included, which
     * says "show everything", unlike an absent one.
     *
     * [reset] is 기본값으로 초기화 followed by 완료 (iOS `BankCustomizeSheet`/`SourceCustomizeSheet`). [seeded] is then the
     * default order the sheet reset to, and the stored preference is not consulted: an order equal to the default and a
     * hidden set equal to the defaults are stored as absent, so the list follows the defaults again — new sources included.
     * Codes the sheet did not show are reset with it. iOS differs for exactly one code: its sheets keep a KRX they did not
     * show where it was stored (`BankCustomizeSheet.swift:102`, `SourceCustomizeSheet.swift:63`). Android draws no KRX row
     * yet, so its sheets never show one and cannot newly store one, but a KRX already in a stored preference is reset with
     * the rest. Keeping that seat is left to the change that wires KRX rows (`KrxS6DormancyContractTest.Z03`), and
     * `RateRowRosterAnswerTest` pins the reset it replaces.
     */
    fun answer(
        list: RateRowList,
        stored: RateRowPreference?,
        seeded: List<String>,
        order: List<String>,
        hidden: Set<String>,
        reset: Boolean = false
    ): RateRowPreference {
        val submitted = order.toSet()
        if (reset) {
            val defaults = hiddenByDefault(list)
            return RateRowPreference(
                order = order.takeIf { it != seeded },
                hidden = (defaults.filterNot { it in submitted }.toSet() + hidden).takeIf { it != defaults }
            )
        }
        // A code that did not arrive keeps its seat; the sheet's answer is poured into the rest, in the order the user gave.
        // Everything the sheet showed — codes the stored order has never seen included — fills the seats left over, and
        // whatever does not fit follows at the end, so a new source dragged to the front stays there.
        val mergedOrder = stored?.order?.let { previous ->
            val pouring = ArrayDeque(order)
            previous.map { if (it in submitted) pouring.removeFirstOrNull() else it }
                .filterNotNull() + pouring
        } ?: order
        return RateRowPreference(
            order = if (order == seeded) stored?.order else mergedOrder,
            hidden = hidden(list, stored).filterNot { it in submitted }.toSet() + hidden
        )
    }
}
