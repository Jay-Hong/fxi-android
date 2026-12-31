package com.jay.fxi.data.entitlements

import com.jay.fxi.data.auth.AuthIdentityFence
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * S1 (D23): a protected 403 and an opened premium push have premium asked afresh. The first asks at once, those that come
 * while it runs or in the ten seconds after it share one later question, and none is lost to a failure, to a session that moved
 * on, to another session's signal or to an earlier question still out. What the question may say is the coordinator's own.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class FreshPremiumRequestsTest {

    private val a = AuthIdentityFence("user-a", 1L)
    private val b = AuthIdentityFence("user-b", 2L)
    private val scope = TestScope(StandardTestDispatcher())
    private val asked = mutableListOf<Pair<Long, AuthIdentityFence>>()
    private var failures = 0
    private var answer: suspend () -> Unit = {}
    private var askedNow = true
    private val requests = FreshPremiumRequests(scope, { failures++ }) {
        asked += scope.testScheduler.currentTime to it
        answer()
        askedNow
    }

    private fun during(body: () -> Unit) = try { body() } finally { scope.cancel() }

    @Test
    fun theFirstRequestAsksAtOnce_andABurstCostsOneMoreAfterTheQuiet() = during {
        requests.request(a)
        scope.runCurrent()
        assertEquals(listOf(0L to a), asked)

        repeat(5) { requests.request(a) }
        scope.advanceTimeBy(9_999L)
        scope.runCurrent()
        assertEquals("asked again inside the quiet", listOf(0L to a), asked)

        scope.advanceTimeBy(1L)
        scope.runCurrent()
        assertEquals("the last refusals were never asked about", listOf(0L to a, 10_000L to a), asked)

        scope.advanceTimeBy(60_000L)
        scope.runCurrent()
        assertEquals("a question nobody asked for", 2, asked.size)
    }

    @Test
    fun aRequestAfterAQuietSpell_asksAtOnceAgain() = during {
        requests.request(a)
        scope.advanceTimeBy(10_001L)
        scope.runCurrent()
        requests.request(b)
        scope.runCurrent()
        assertEquals(listOf(0L to a, 10_001L to b), asked)
    }

    @Test
    fun requestsWhileTheQuestionIsOut_areAskedAfterIt_eachSessionOnce() = during {
        val out = CompletableDeferred<Unit>()
        answer = { out.await() }
        requests.request(a)
        scope.runCurrent()
        requests.request(b)
        // A refusal of the session before that arrives late: it must not stand in for the live one's.
        requests.request(a)
        requests.request(a)
        scope.advanceTimeBy(30_000L)
        scope.runCurrent()
        assertEquals("a second question beside the first", listOf(0L to a), asked)

        answer = {}
        out.complete(Unit)
        scope.advanceTimeBy(10_000L)
        scope.runCurrent()
        assertEquals(listOf(0L to a, 40_000L to b, 40_000L to a), asked)
    }

    @Test
    fun aQuestionPutOffByAnEarlierOneStillOut_isKeptUntilItIsAsked() = during {
        askedNow = false
        requests.request(a)
        scope.advanceTimeBy(20_000L)
        scope.runCurrent()
        assertEquals(listOf(0L to a, 10_000L to a, 20_000L to a), asked)

        askedNow = true
        scope.advanceTimeBy(60_000L)
        scope.runCurrent()
        assertEquals("asked again after it was", listOf(0L to a, 10_000L to a, 20_000L to a, 30_000L to a), asked)
    }

    @Test
    fun aFailureOrASessionThatMovedOn_endsOnlyItsOwnQuestion() = during {
        for ((index, thrown) in listOf(IllegalStateException("store"), CancellationException("another session")).withIndex()) {
            val start = scope.testScheduler.currentTime
            asked.clear()
            answer = { throw thrown }
            requests.request(a)
            scope.runCurrent()
            answer = {}
            requests.request(b)
            scope.advanceTimeBy(10_000L)
            scope.runCurrent()
            assertEquals("$thrown stopped the asking", listOf(start to a, start + 10_000L to b), asked)
            assertEquals("only a failure is reported", 1, failures)
            scope.advanceTimeBy(10_001L + index)
            scope.runCurrent()
        }
    }
}
