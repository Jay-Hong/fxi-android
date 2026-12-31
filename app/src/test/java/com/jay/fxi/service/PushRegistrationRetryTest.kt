package com.jay.fxi.service

import com.jay.fxi.data.auth.AuthIdentityFence
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * S1 (D21), as iOS PushNotificationService: a registration that failed for now is tried six times in all, 1, 2, 4, 8 and 16
 * seconds apart, never inside the server's stated wait; a refusal (403) is tried once more, and only after the server
 * confirmed premium afresh, however long that takes; anything decided is not tried again; an evaluation of the same moment
 * joins the tries pending, and any other takes over from them.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class PushRegistrationRetryTest {

    private val a = AuthIdentityFence("user-a", 1L)
    private val scope = TestScope(StandardTestDispatcher())
    private val now get() = scope.testScheduler.currentTime
    private val asked = mutableListOf<Pair<Long, AuthIdentityFence>>()
    private val tries = mutableListOf<Long>()
    private var floorUntil = 0L
    private var failures = 0
    private var confirm: suspend () -> Boolean = { true }
    /** Moves as the server confirms premium to anyone's question. */
    private val confirmations = MutableStateFlow(0L)
    private val retry = PushRegistrationRetry(
        scope = scope,
        floorMillis = { (floorUntil - now).coerceAtLeast(0L) },
        confirmPremium = { asked += now to it; confirm() },
        confirmations = confirmations,
        spread = { it },
        reportFailure = { failures++ }
    )

    /** Each try's outcome in turn, the last one for every later try. */
    private fun evaluate(vararg outcomes: RegisterOutcome?, owner: AuthIdentityFence? = a, seen: Any? = Any(),
                         renewed: Boolean = false, name: suspend (Int) -> Unit = {}): () -> RegisterOutcome? {
        var index = 0
        var first: RegisterOutcome? = null
        scope.launch {
            first = retry.evaluate(owner, seen, renewed) {
                tries += now
                name(index)
                outcomes[minOf(index++, outcomes.lastIndex)]
            }
        }
        scope.runCurrent()
        return { first }
    }

    private fun pass(millis: Long) {
        scope.advanceTimeBy(millis)
        scope.runCurrent()
    }

    private fun during(body: () -> Unit) = try { body() } finally { scope.cancel() }

    @Test
    fun aFailureForNow_isTriedSixTimesInAll_eachWaitTwiceTheLast() {
        for (outcome in listOf(RegisterOutcome.POST_FAILED, RegisterOutcome.NO_TOKEN, RegisterOutcome.ACCESS_UNSETTLED, RegisterOutcome.LEDGER_UNAVAILABLE)) {
            tries.clear()
            val start = now
            assertEquals("the caller gets the first answer at once", outcome, evaluate(outcome)())
            pass(120_000L)
            assertEquals("$outcome", listOf(0L, 1_000L, 3_000L, 7_000L, 15_000L, 31_000L), tries.map { it - start })
        }
        assertEquals(emptyList<Pair<Long, AuthIdentityFence>>(), asked)
        scope.cancel()
    }

    @Test
    fun theTriesStopAtTheFirstDecidedAnswer() {
        val notYet = listOf(RegisterOutcome.POST_FAILED, RegisterOutcome.NO_TOKEN, RegisterOutcome.POST_REFUSED, RegisterOutcome.ACCESS_UNSETTLED,
            RegisterOutcome.LEDGER_UNAVAILABLE)
        for (decided in RegisterOutcome.entries - notYet + listOf(null)) {
            tries.clear()
            evaluate(decided)
            pass(120_000L)
            assertEquals("$decided was tried again", 1, tries.size)
            tries.clear()
            evaluate(RegisterOutcome.POST_FAILED, decided)
            pass(120_000L)
            assertEquals("$decided after a failure", 2, tries.size)
        }
        scope.cancel()
    }

    @Test
    fun aStatedWait_isNeverCutShort_andNotAddedToTheOwnOne() = during {
        floorUntil = 20_000L
        evaluate(RegisterOutcome.POST_FAILED, name = { index -> if (index == 1) floorUntil = 21_000L })
        pass(19_999L)
        assertEquals("tried inside the server's wait", listOf(0L), tries)
        pass(100_000L)
        assertEquals("20 s stated, then the longer of 2 s and the 1 s left, then its own", listOf(0L, 20_000L, 22_000L, 26_000L, 34_000L, 50_000L), tries)
    }

    @Test
    fun aRefusal_isTriedOnceMore_onlyAfterPremiumWasConfirmedAfresh() = during {
        val answered = CompletableDeferred<Boolean>()
        confirm = { answered.await() }
        evaluate(RegisterOutcome.POST_REFUSED)
        pass(60_000L)
        assertEquals("tried before the question was answered", listOf(0L), tries)
        assertEquals(listOf(0L to a), asked)

        answered.complete(true)
        pass(120_000L)
        assertEquals("a second refusal stands", listOf(0L, 60_000L), tries)
        assertEquals("asked about it twice", 1, asked.size)
    }

    @Test
    fun anUnconfirmedRefusal_repeatsTheQuestion_andNeverThePost() = during {
        confirm = { false }
        evaluate(RegisterOutcome.POST_REFUSED)
        pass(120_000L)
        assertEquals("sent again with premium unconfirmed", listOf(0L), tries)
        assertEquals(listOf(0L, 1_000L, 3_000L, 7_000L, 15_000L, 31_000L), asked.map { it.first })

        tries.clear(); asked.clear()
        val start = now
        confirm = { now - start >= 3_000L }
        evaluate(RegisterOutcome.POST_REFUSED, RegisterOutcome.REGISTERED)
        pass(120_000L)
        assertEquals("confirmed at the third question", listOf(0L, 3_000L), tries.map { it - start })
        assertEquals(3, asked.size)
    }

    /** The server put the question off past the last try, and confirmed premium to its own later query. */
    @Test
    fun aQuestionPutOffPastTheTries_isAskedAgainWhenTheServerNextConfirms() = during {
        val failed = RegisterOutcome.POST_FAILED
        for ((what, before) in listOf("the first try" to emptyArray<RegisterOutcome>(), "the last try" to Array(5) { failed })) {
            tries.clear(); asked.clear()
            val start = now
            confirm = { now - start >= 60_000L }
            evaluate(*before, RegisterOutcome.POST_REFUSED, RegisterOutcome.REGISTERED)
            pass(59_999L)
            assertEquals("$what: sent again with premium unconfirmed", before.size + 1, tries.size)
            val questions = asked.size
            pass(1L)
            assertEquals("$what: asked by the clock alone", questions, asked.size)

            confirmations.value += 1
            pass(120_000L)
            assertEquals("$what: the question", 60_000L, asked.last().first - start)
            assertEquals("$what: asked more than once more", questions + 1, asked.size)
            assertEquals("$what: the one POST a confirmation allows", before.size + 2, tries.size)
            assertEquals(60_000L, tries.last() - start)
        }
    }

    /** Another's question was still out, so this one was not asked; its answer does not settle this one, only prompts it. */
    @Test
    fun aConfirmationOfAnothersQuestion_bringsThisOneForwardAndDoesNotStandInForIt() = during {
        confirm = { false }
        evaluate(RegisterOutcome.POST_REFUSED, RegisterOutcome.REGISTERED)
        pass(400L)
        confirmations.value += 1
        pass(0L)
        assertEquals("asked again at once", listOf(0L, 400L), asked.map { it.first })
        assertEquals("another's answer let the POST out", listOf(0L), tries)
        confirm = { true }
        confirmations.value += 1
        pass(0L)
        assertEquals(listOf(0L, 400L), tries)
    }

    @Test
    fun aRefusalOfTheLastTry_isAskedAboutToo() = during {
        val failed = RegisterOutcome.POST_FAILED
        evaluate(failed, failed, failed, failed, failed, RegisterOutcome.POST_REFUSED, RegisterOutcome.REGISTERED)
        pass(120_000L)
        assertEquals(listOf(31_000L to a), asked)
        assertEquals("the one POST a confirmation allows", listOf(0L, 1_000L, 3_000L, 7_000L, 15_000L, 31_000L, 31_000L), tries)
    }

    @Test
    fun aConfirmedRefusal_stillWaitsOutAStatedWait() = during {
        floorUntil = 20_000L
        evaluate(RegisterOutcome.POST_REFUSED, RegisterOutcome.REGISTERED)
        pass(120_000L)
        assertEquals(listOf(0L to a), asked)
        assertEquals(listOf(0L, 20_000L), tries)
    }

    @Test
    fun aRefusalAmongFailures_keepsTheCountAndIsAskedAboutOnce() = during {
        evaluate(RegisterOutcome.POST_FAILED, RegisterOutcome.POST_REFUSED, RegisterOutcome.POST_FAILED, RegisterOutcome.POST_REFUSED)
        pass(120_000L)
        assertEquals("the refused try's repeat waits for the answer alone", listOf(0L, 1_000L, 1_000L, 3_000L), tries)
        assertEquals("the second refusal stands", listOf(1_000L to a), asked)
    }

    @Test
    fun aNewEvaluation_takesOverFromTheTriesOfTheOneBefore() = during {
        val names = mutableListOf<String>()
        evaluate(RegisterOutcome.POST_FAILED, name = { names += "first" })
        pass(1_500L)
        evaluate(RegisterOutcome.POST_FAILED, RegisterOutcome.REGISTERED, name = { names += "second" })
        pass(120_000L)
        assertEquals(listOf("first", "first", "second", "second"), names)
    }

    @Test
    fun anEvaluationOfTheSameMoment_joinsTheTriesPending() = during {
        evaluate(RegisterOutcome.POST_FAILED, seen = "one")
        pass(1_500L)
        assertEquals("a second POST beside the tries", null, evaluate(RegisterOutcome.REGISTERED, seen = "one")())
        pass(120_000L)
        assertEquals("its own count started over", listOf(0L, 1_000L, 3_000L, 7_000L, 15_000L, 31_000L), tries)
        assertEquals("nothing pending any more: it is evaluated", RegisterOutcome.REGISTERED, evaluate(RegisterOutcome.REGISTERED, seen = "one")())
    }

    /** Nothing is tried any more, so there is nothing to join: the question is put again at once. */
    @Test
    fun anEvaluationOfTheSameMoment_takesOverOnceOnlyTheServersWordIsAwaited() = during {
        confirm = { false }
        evaluate(RegisterOutcome.POST_REFUSED, seen = "one")
        pass(30_999L)
        assertEquals("still trying", null, evaluate(RegisterOutcome.REGISTERED, seen = "one")())
        pass(1L)
        val questions = asked.size
        assertEquals(RegisterOutcome.POST_REFUSED, evaluate(RegisterOutcome.POST_REFUSED, seen = "one")())
        assertEquals("the question is put again", questions + 1, asked.size)
        confirmations.value += 1
        pass(0L)
        assertEquals("the one taken over from still asks", questions + 2, asked.size)
        assertEquals("the new one is trying again: it is joined", null, evaluate(RegisterOutcome.REGISTERED, seen = "one")())
    }

    /** The same for the tries of an overtaken one: they are the current ones from then on. */
    @Test
    fun anOvertakenRefusalsTriesSpent_anEvaluationOfTheSameMomentTakesOver() = during {
        confirm = { false }
        val answered = CompletableDeferred<Unit>()
        evaluate(RegisterOutcome.POST_REFUSED, seen = "one", name = { answered.await() })
        evaluate(RegisterOutcome.REGISTERED, seen = "one", renewed = true)
        answered.complete(Unit)
        pass(30_999L)
        assertEquals("still trying", null, evaluate(RegisterOutcome.REGISTERED, seen = "one")())
        pass(1L)
        assertEquals(RegisterOutcome.REGISTERED, evaluate(RegisterOutcome.REGISTERED, seen = "one")())
    }

    @Test
    fun aTokenJustAnnounced_takesOverWhateverTheTriesSaw() = during {
        val names = mutableListOf<String>()
        evaluate(RegisterOutcome.POST_FAILED, seen = "one", name = { names += "before" })
        assertEquals(RegisterOutcome.POST_FAILED, evaluate(RegisterOutcome.POST_FAILED, RegisterOutcome.REGISTERED, seen = "one", renewed = true, name = { names += "announced" })())
        assertEquals("the same moment joins the tries of the announced one", null, evaluate(RegisterOutcome.REGISTERED, seen = "one")())
        pass(120_000L)
        assertEquals(listOf("before", "announced", "announced"), names)
    }

    /** The one before answers only after the one that overtook it has started its tries. */
    @Test
    fun anEvaluationOvertakenWhileUnanswered_startsNoTriesAndStopsNone() = during {
        val answered = CompletableDeferred<Unit>()
        val names = mutableListOf<String>()
        evaluate(RegisterOutcome.POST_FAILED, name = { names += "first"; answered.await() })
        evaluate(RegisterOutcome.POST_FAILED, name = { names += "second" })
        answered.complete(Unit)
        pass(120_000L)
        assertEquals(listOf("first") + List(6) { "second" }, names)
    }

    /** The newer evaluation is over, so nobody else would ask: the refusal is followed all the same, and once. */
    @Test
    fun aRefusalOfAnOvertakenEvaluation_isAskedAboutToo() = during {
        val answered = CompletableDeferred<Unit>()
        evaluate(RegisterOutcome.POST_REFUSED, RegisterOutcome.REGISTERED, name = { if (it == 0) answered.await() })
        assertEquals(RegisterOutcome.REGISTERED, evaluate(RegisterOutcome.REGISTERED)())
        assertEquals(emptyList<Pair<Long, AuthIdentityFence>>(), asked)
        answered.complete(Unit)
        pass(120_000L)
        assertEquals("nobody asked about the refusal", 1, asked.size)
        assertEquals("the older, the newer, and the one POST a confirmation allows", 3, tries.size)
    }

    /** Only a refusal is followed so: any other answer of an overtaken one is settled by the newer. */
    @Test
    fun aFailureOfAnOvertakenEvaluation_startsNoTries() = during {
        val answered = CompletableDeferred<Unit>()
        evaluate(RegisterOutcome.POST_FAILED, RegisterOutcome.REGISTERED, name = { if (it == 0) answered.await() })
        assertEquals(RegisterOutcome.REGISTERED, evaluate(RegisterOutcome.REGISTERED)())
        answered.complete(Unit)
        pass(120_000L)
        assertEquals("the older and the newer, nothing more", 2, tries.size)
    }

    /** The registration remembers the refusal, so the newer one's own tries meet it and ask. */
    @Test
    fun aRefusalOfAnOvertakenEvaluation_isLeftToTheTriesPending() = during {
        val answered = CompletableDeferred<Unit>()
        val names = mutableListOf<String>()
        evaluate(RegisterOutcome.POST_REFUSED, name = { names += "older"; answered.await() })
        evaluate(RegisterOutcome.POST_FAILED, RegisterOutcome.POST_REFUSED, RegisterOutcome.REGISTERED, name = { names += "newer" })
        answered.complete(Unit)
        pass(120_000L)
        assertEquals(listOf("older", "newer", "newer", "newer"), names)
        assertEquals("asked by two", 1, asked.size)
    }

    /** The word awaited has come, so a try is pending again and an evaluation of the same moment joins it. */
    @Test
    fun onceTheServersWordHasCome_anEvaluationOfTheSameMomentJoinsAgain() = during {
        confirm = { false }
        val sent = CompletableDeferred<Unit>()
        evaluate(RegisterOutcome.POST_REFUSED, RegisterOutcome.REGISTERED, seen = "one", name = { if (it == 1) sent.await() })
        pass(31_000L)
        confirm = { true }
        confirmations.value += 1
        pass(0L)
        assertEquals("the one POST a confirmation allows is out", 2, tries.size)
        assertEquals("a second POST beside it", null, evaluate(RegisterOutcome.REGISTERED, seen = "one")())
        sent.complete(Unit)
        pass(120_000L)
        assertEquals(2, tries.size)
    }

    @Test
    fun aQuestionStillUndecidedAfterTheSignal_goesBackToWaiting() = during {
        confirm = { false }
        evaluate(RegisterOutcome.POST_REFUSED, seen = "one")
        pass(31_000L)
        val questions = asked.size
        confirmations.value += 1
        pass(120_000L)
        assertEquals(questions + 1, asked.size)
        assertEquals(listOf(0L), tries)
        assertEquals(RegisterOutcome.POST_REFUSED, evaluate(RegisterOutcome.POST_REFUSED, seen = "one")())
        assertEquals(questions + 2, asked.size)
    }

    /** The newer one meets the same refusal, so the question passes to it and one POST follows, not two. */
    @Test
    fun aRefusalAskedAboutWhileTheNewerIsUnanswered_passesToTheNewer() = during {
        val older = CompletableDeferred<Unit>()
        val newer = CompletableDeferred<Unit>()
        val word = CompletableDeferred<Boolean>()
        val names = mutableListOf<String>()
        confirm = { word.await() }
        evaluate(RegisterOutcome.POST_REFUSED, RegisterOutcome.REGISTERED, name = { names += "older"; older.await() })
        evaluate(RegisterOutcome.POST_REFUSED, RegisterOutcome.REGISTERED, name = { names += "newer"; newer.await() })
        older.complete(Unit)
        pass(0L)
        assertEquals("nobody asked meanwhile", 1, asked.size)
        newer.complete(Unit)
        pass(0L)
        word.complete(true)
        pass(120_000L)
        assertEquals(listOf("older", "newer", "newer"), names)
    }

    @Test
    fun aRegistrationForNobody_isNotTriedAgain_andStillStopsTheTriesBefore() = during {
        evaluate(RegisterOutcome.POST_FAILED)
        evaluate(RegisterOutcome.POST_FAILED, owner = null)
        pass(120_000L)
        assertEquals(listOf(0L, 0L), tries)
    }

    @Test
    fun aFailingQuestion_isReportedAndEndsTheTries() = during {
        confirm = { throw IllegalStateException("store") }
        evaluate(RegisterOutcome.POST_REFUSED)
        pass(120_000L)
        assertEquals(listOf(0L), tries)
        assertEquals(1, failures)
    }

    /** iOS parity ±20%: within the bounds for every draw, and the draws differ. */
    @Test
    fun theProductionSpread_staysWithinTwentyPercent_andVaries() = during {
        val first = (1..200).map {
            val start = now
            val at = mutableListOf<Long>()
            val spread = PushRegistrationRetry(scope, { 0L }, { true }, confirmations)
            scope.launch { spread.evaluate(a, null) { at += now - start; if (at.size == 1) RegisterOutcome.POST_FAILED else RegisterOutcome.REGISTERED } }
            pass(2_000L)
            at[1]
        }
        assertTrue("outside 800..1200: ${first.min()}..${first.max()}", first.all { it in 800L..1_200L })
        assertTrue("one value for every client", first.toSet().size > 1)
    }
}
