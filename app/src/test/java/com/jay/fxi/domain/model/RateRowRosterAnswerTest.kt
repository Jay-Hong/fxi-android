package com.jay.fxi.domain.model

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * What [RateRowRoster.answer] stores when the row sheet answers — the one rule the free and the paid surface share.
 *
 * `reset = false` is the sheet's ordinary 완료 and keeps the merge both surfaces had before S10-30. `reset = true` is
 * 기본값으로 초기화 followed by 완료 (iOS `BankCustomizeSheet`/`SourceCustomizeSheet`): the sheet hands back the default order
 * as `seeded`, the stored preference is not consulted, and each axis that matches its default is stored as absent, so the list
 * follows the defaults again — sources the server adds later included.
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
     * The reset forgets a stored KRX seat and visibility while Android draws no KRX row.
     *
     * iOS keeps a KRX its sheet did not show (`BankCustomizeSheet.swift:102`, `SourceCustomizeSheet.swift:63`). Android's sheets
     * cannot show or newly store one yet, and `KrxS6DormancyContractTest.Z03` fails the day KRX rows are wired; that change
     * replaces this test with one that keeps an unshown KRX's stored seat and visibility on both lists and resets a shown one.
     * Dropping only KRX from the stored order would leave `[hana, kb]`, so a half-done rule fails here too.
     */
    @Test
    fun resetForgetsAStoredKrxSeat_untilKrxRowsAreWired() {
        val stored = RateRowPreference(order = listOf("hana", "krx", "kb"), hidden = setOf("krx"))
        assertEquals(RateRowPreference(null, null), reset(fx, stored, listOf("kb", "hana"), listOf("kb", "hana"), emptySet()))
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
