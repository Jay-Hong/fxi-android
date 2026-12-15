package com.jay.fxi.domain.model

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * What [RateRowRoster.answer] stores when the row sheet answers — the one rule the free and the paid surface share.
 *
 * `reset = false` is the sheet's ordinary 완료 and keeps the merge both surfaces had before S10-30. `reset = true` is
 * 기본값으로 초기화 followed by 완료 (iOS `BankCustomizeSheet`/`SourceCustomizeSheet`): the sheet hands back the default order
 * as `seeded`, the stored preference is not consulted, and each axis that matches its default is stored as absent, so the list
 * follows the defaults again — sources the server adds later included. The one exception is a KRX the sheet did not show (K1, as on
 * iOS): its stored seat and visibility are kept.
 */
class RateRowRosterAnswerTest {

    private val fx = RateRowList.FX_BANKS
    private val tether = RateRowList.TETHER_EXCHANGES

    private fun reset(list: RateRowList, stored: RateRowPreference?, defaults: List<String>, order: List<String>, hidden: Set<String>) =
        RateRowRoster.answer(list, stored, defaults, order, hidden, reset = true)

    /** Pressing 완료 right after the reset forgets both axes, whatever was stored. */
    @Test
    fun aResetLeftAsItWasStoresNothing() {
        val stored = RateRowPreference(order = listOf("hana", "bs", "kb"), hidden = setOf("bs"))
        assertEquals(RateRowPreference(null, null), reset(fx, stored, listOf("kb", "hana"), listOf("kb", "hana"), emptySet()))
        assertEquals(RateRowPreference(null, null), reset(fx, null, listOf("kb", "hana"), listOf("kb", "hana"), emptySet()))
    }

    /** Each axis is judged on its own: a drag after the reset stores an order and still forgets the hidden set, and the reverse. */
    @Test
    fun theTwoAxesAreJudgedSeparately() {
        val stored = RateRowPreference(order = listOf("hana", "bs", "kb"), hidden = setOf("bs"))
        assertEquals(
            RateRowPreference(order = listOf("hana", "kb"), hidden = null),
            reset(fx, stored, listOf("kb", "hana"), listOf("hana", "kb"), emptySet())
        )
        assertEquals(
            RateRowPreference(order = null, hidden = setOf("citi", "hana")),
            reset(fx, stored, listOf("kb", "hana"), listOf("kb", "hana"), setOf("hana"))
        )
    }

    /**
     * An order stored after the reset is the one the sheet answered — the stored order's absent codes do not come back into it,
     * because the reset was the user saying to forget them.
     */
    @Test
    fun anOrderAfterTheResetDoesNotMergeTheStoredOne() {
        val stored = RateRowPreference(order = listOf("bs", "hana", "kb"), hidden = null)
        assertEquals(
            RateRowPreference(order = listOf("hana", "kb"), hidden = setOf("citi", "kb")),
            reset(fx, stored, listOf("kb", "hana"), listOf("hana", "kb"), setOf("kb"))
        )
    }

    /** Tether: hiding exactly investing and kb is the default, so it is stored as absent — an empty stored set included. */
    @Test
    fun tetherBackToItsDefaultsStoresNothing() {
        val shown = listOf("hana", "upbit", "bithumb", "investing", "kb")
        val stored = RateRowPreference(order = listOf("kb", "hana"), hidden = emptySet())
        assertEquals(RateRowPreference(null, null), reset(tether, stored, shown, shown, setOf("investing", "kb")))
        assertEquals(
            RateRowPreference(order = null, hidden = setOf("kb")),
            reset(tether, stored, shown, shown, setOf("kb"))
        )
    }

    /** A default-hidden code the sheet did not show is reset to hidden with the rest, so the answer still equals the defaults. */
    @Test
    fun aDefaultHiddenCodeThatDidNotArriveStaysAtItsDefault() {
        val shown = listOf("hana", "upbit", "investing")
        val stored = RateRowPreference(order = null, hidden = setOf("upbit"))
        assertEquals(RateRowPreference(null, null), reset(tether, stored, shown, shown, setOf("investing")))
    }

    /** Citi is never drawn on FX (S10-30); a stored order and visibility that showed it go back to the defaults too. */
    @Test
    fun aStoredCitiChoiceIsResetWithTheRest() {
        val stored = RateRowPreference(order = listOf("citi", "kb", "hana"), hidden = emptySet())
        assertEquals(RateRowPreference(null, null), reset(fx, stored, listOf("kb", "hana"), listOf("kb", "hana"), emptySet()))
    }

    /** A code the registry no longer has keeps nothing after a reset — the case a general "keep what was not shown" rule fails. */
    @Test
    fun aRetiredCodeIsForgottenByTheReset() {
        val stored = RateRowPreference(order = listOf("old_bank", "hana", "kb"), hidden = setOf("old_bank"))
        assertEquals(RateRowPreference(null, null), reset(fx, stored, listOf("kb", "hana"), listOf("kb", "hana"), emptySet()))
    }

    /**
     * K1 replaces S10-30's reset tripwire: a KRX the sheet did not show keeps its stored seat and visibility (iOS
     * `BankCustomizeSheet.swift:102`, `SourceCustomizeSheet.swift:63`). The seat follows the nearest stored code before it that
     * was submitted, wherever the reset put that code. Dropping KRX here would leave `(null, null)`; keeping it at its old index
     * would give `[kb, krx, hana]`.
     */
    @Test
    fun resetKeepsAnUnshownKrxSeatAndVisibility_fx() {
        val stored = RateRowPreference(order = listOf("hana", "krx", "kb"), hidden = setOf("krx"))
        assertEquals(
            RateRowPreference(order = listOf("kb", "hana", "krx"), hidden = setOf("citi", "krx")),
            reset(fx, stored, listOf("kb", "hana"), listOf("kb", "hana"), emptySet())
        )
    }

    /** The same on the tether list, whose defaults hide investing and kb. */
    @Test
    fun resetKeepsAnUnshownKrxSeatAndVisibility_tether() {
        val shown = listOf("hana", "upbit", "bithumb", "investing", "kb")
        val stored = RateRowPreference(order = listOf("upbit", "krx", "bithumb"), hidden = setOf("krx"))
        assertEquals(
            RateRowPreference(order = listOf("hana", "upbit", "krx", "bithumb", "investing", "kb"), hidden = setOf("investing", "kb", "krx")),
            reset(tether, stored, shown, shown, setOf("investing", "kb"))
        )
    }

    /** A KRX the sheet showed is reset like any other row, on both lists — its stored hidden opinion included. */
    @Test
    fun resetResetsAShownKrx() {
        val fxStored = RateRowPreference(order = listOf("hana", "krx", "kb"), hidden = setOf("krx"))
        assertEquals(RateRowPreference(null, null), reset(fx, fxStored, listOf("krx", "kb", "hana"), listOf("krx", "kb", "hana"), emptySet()))
        val shown = listOf("krx", "hana", "upbit")
        val tetherStored = RateRowPreference(order = listOf("upbit", "krx"), hidden = setOf("krx", "investing", "kb"))
        assertEquals(RateRowPreference(null, null), reset(tether, tetherStored, shown, shown, setOf("investing", "kb")))
    }

    /** Only a seat, only a hidden opinion, no submitted code before it, and another unshown code that is still forgotten. */
    @Test
    fun resetKeepsAnUnshownKrx_partsAndEdges() {
        assertEquals(
            RateRowPreference(order = listOf("krx", "kb", "hana"), hidden = null),
            reset(fx, RateRowPreference(order = listOf("krx", "hana", "kb"), hidden = null), listOf("kb", "hana"), listOf("kb", "hana"), emptySet())
        )
        assertEquals(
            RateRowPreference(order = null, hidden = setOf("citi", "krx")),
            reset(fx, RateRowPreference(order = null, hidden = setOf("krx")), listOf("kb", "hana"), listOf("kb", "hana"), emptySet())
        )
        assertEquals(
            RateRowPreference(order = listOf("krx", "kb", "hana"), hidden = setOf("citi", "krx")),
            reset(fx, RateRowPreference(order = listOf("old_bank", "krx", "hana"), hidden = setOf("old_bank", "krx")),
                listOf("kb", "hana"), listOf("kb", "hana"), emptySet())
        )
        // The anchor is the nearest submitted code; one the reset dropped is skipped, and the user's new order decides the place.
        assertEquals(
            RateRowPreference(order = listOf("hana", "kb", "krx"), hidden = null),
            reset(fx, RateRowPreference(order = listOf("kb", "old_bank", "krx"), hidden = null), listOf("kb", "hana"), listOf("hana", "kb"), emptySet())
        )
    }

    /**
     * Under KRX access the tether sheet also hides hana by default; a reset hands that set over as `resetDefaults`, so hiding
     * exactly it is stored as absent instead of freezing hana's hidden state as the user's own choice.
     */
    @Test
    fun aTetherResetUnderKrxAccessComparesWithTheSheetsOwnDefaults() {
        val shown = listOf("krx", "hana", "upbit", "investing", "kb")
        val sheetDefaults = setOf("investing", "kb", "hana")
        assertEquals(
            RateRowPreference(null, null),
            RateRowRoster.answer(tether, null, shown, shown, sheetDefaults, reset = true, resetDefaults = sheetDefaults)
        )
        assertEquals(
            RateRowPreference(null, sheetDefaults),
            RateRowRoster.answer(tether, null, shown, shown, sheetDefaults, reset = true)
        )
    }

    /** The tether list's own edges: only a seat, only a hidden opinion, and no submitted code before the seat. */
    @Test
    fun resetKeepsAnUnshownKrx_partsAndEdges_tether() {
        val shown = listOf("upbit", "bithumb")
        assertEquals(
            RateRowPreference(order = listOf("krx", "upbit", "bithumb"), hidden = null),
            reset(tether, RateRowPreference(order = listOf("krx", "bithumb", "upbit"), hidden = null), shown, shown, emptySet())
        )
        assertEquals(
            RateRowPreference(order = null, hidden = setOf("investing", "kb", "krx")),
            reset(tether, RateRowPreference(order = null, hidden = setOf("krx")), shown, shown, emptySet())
        )
        assertEquals(
            RateRowPreference(order = listOf("krx", "upbit", "bithumb"), hidden = setOf("investing", "kb", "krx")),
            reset(tether, RateRowPreference(order = listOf("old_exchange", "krx", "upbit"), hidden = setOf("old_exchange", "krx")),
                shown, shown, emptySet())
        )
    }

    /**
     * K1: an ordinary 완료 on the tether sheet under KRX access, with nothing stored, keeps hana hidden when the sheet did not show
     * it — the default it would be drawn with when it arrives. A shown hana follows the sheet, a stored hidden set still wins, and
     * without the access (the free surface and OFF) the defaults are the pre-K1 ones.
     */
    @Test
    fun anOrdinaryTetherAnswerUnderKrxAccessKeepsTheSheetsDefaultForAnUnshownHana() {
        val sheetDefaults = setOf("investing", "kb", "hana")
        val noHana = listOf("upbit", "investing", "kb", "krx")
        assertEquals(
            RateRowPreference(order = null, hidden = sheetDefaults),
            RateRowRoster.answer(tether, null, noHana, noHana, setOf("investing", "kb"), resetDefaults = sheetDefaults)
        )
        val withHana = listOf("upbit", "hana", "investing", "kb", "krx")
        assertEquals(
            RateRowPreference(order = null, hidden = setOf("investing", "kb")),
            RateRowRoster.answer(tether, null, withHana, withHana, setOf("investing", "kb"), resetDefaults = sheetDefaults)
        )
        assertEquals(
            RateRowPreference(order = null, hidden = setOf("kb")),
            RateRowRoster.answer(tether, RateRowPreference(null, setOf("kb")), listOf("upbit"), listOf("upbit"), emptySet(), resetDefaults = sheetDefaults)
        )
        assertEquals(
            RateRowPreference(order = null, hidden = setOf("investing", "kb")),
            RateRowRoster.answer(tether, null, listOf("upbit"), listOf("upbit"), emptySet())
        )
    }

    /** `reset = false` keeps the pre-S10-30 rule: an absent code keeps its seat and visibility, and an untouched order stays as stored. */
    @Test
    fun anOrdinaryAnswerStillMergesWithWhatWasStored() {
        val stored = RateRowPreference(order = listOf("hana", "bs", "kb"), hidden = setOf("bs"))
        assertEquals(
            RateRowPreference(order = listOf("kb", "bs", "hana"), hidden = setOf("bs")),
            RateRowRoster.answer(fx, stored, listOf("hana", "kb"), listOf("kb", "hana"), emptySet())
        )
        assertEquals(
            RateRowPreference(order = listOf("hana", "bs", "kb"), hidden = setOf("bs", "kb")),
            RateRowRoster.answer(fx, stored, listOf("hana", "kb"), listOf("hana", "kb"), setOf("kb"))
        )
        assertEquals(
            RateRowPreference(order = null, hidden = setOf("citi", "hana")),
            RateRowRoster.answer(fx, null, listOf("kb", "hana"), listOf("kb", "hana"), setOf("hana"))
        )
    }

    /** The difference the flag makes: the answer of [aResetLeftAsItWasStoresNothing] without it keeps every stored choice. */
    @Test
    fun theSameAnswerWithoutTheFlagKeepsTheStoredChoices() {
        val stored = RateRowPreference(order = listOf("hana", "bs", "kb"), hidden = setOf("bs"))
        assertEquals(
            RateRowPreference(order = listOf("hana", "bs", "kb"), hidden = setOf("bs")),
            RateRowRoster.answer(fx, stored, listOf("kb", "hana"), listOf("kb", "hana"), emptySet())
        )
    }
}
