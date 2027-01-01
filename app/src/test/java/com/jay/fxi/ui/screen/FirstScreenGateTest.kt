package com.jay.fxi.ui.screen

import androidx.compose.runtime.snapshots.Snapshot
import com.jay.fxi.data.auth.AuthIdentityFence
import com.jay.fxi.data.entitlements.OwnedPremiumAccess
import com.jay.fxi.data.entitlements.PremiumAccessState
import com.jay.fxi.domain.model.AuthProvider
import com.jay.fxi.domain.model.AuthState
import com.jay.fxi.domain.model.UserInfo
import com.jay.fxi.ui.screen.FirstScreenPhase.Ended
import com.jay.fxi.ui.screen.FirstScreenPhase.Unstarted
import com.jay.fxi.ui.screen.FirstScreenPhase.Waiting
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.ExperimentalForInheritanceCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** S10-53: when the process's first screen keeps the splash where the free surface would be, and what ends that for good. */
@OptIn(ExperimentalCoroutinesApi::class)
class FirstScreenGateTest {
    private val user = AuthState.SignedIn(UserInfo("a", null, null, null, AuthProvider.GOOGLE))
    private var now = 10_000L
    private val gate = FirstScreenGate { now }

    private fun facts(
        auth: AuthState = user,
        access: PremiumAccessState = PremiumAccessState.NoGrant,
        identity: AuthIdentityFence? = AuthIdentityFence("a", 1L),
        owned: OwnedPremiumAccess = OwnedPremiumAccess("a", 1L, access),
        revision: Long = 1L,
        local: Boolean = true,
        confirmedBefore: Boolean = false
    ) = FirstScreenFacts(
        destination = rootDestinationFor(auth, access),
        identity = identity,
        access = access,
        owned = owned,
        deletionRevision = revision,
        localPremiumPossible = local,
        confirmedBefore = confirmedBefore
    )

    /** What Root draws for [facts], and the gate's keeping of it, as one applied composition does. */
    private fun draw(facts: FirstScreenFacts): String {
        val phase = gate.next(facts)
        gate.settle(phase)
        return when (facts.destination) {
            RootDestination.Splash -> "splash"
            RootDestination.Login -> "login"
            RootDestination.Premium -> "premium"
            RootDestination.FreeSnapshot -> if (phase is Waiting) "splash" else "free"
        }
    }

    private val restoring = facts(auth = AuthState.Unknown, identity = null, owned = OwnedPremiumAccess())
    private val unbound = facts(owned = OwnedPremiumAccess())

    @Test
    fun `a subscriber's cold start goes from the splash to premium without the free surface`() {
        assertEquals("splash", draw(restoring))
        now += 200
        assertEquals("before the coordinator binds the restored user", "splash", draw(unbound))
        now += 100
        assertEquals("splash", draw(facts()))
        now += 800
        assertEquals("premium", draw(facts(access = PremiumAccessState.PremiumConfirmed)))
        assertEquals("a later loss goes straight to the free surface", "free", draw(facts(access = PremiumAccessState.Rejected)))
        assertEquals("and a later NoGrant does too", "free", draw(facts()))
    }

    @Test
    fun `the wait is 3,000 ms from the first armed Root, the time before a user is known included`() {
        assertEquals("splash", draw(restoring))
        now = 10_000L + 2_999
        assertEquals("splash", draw(facts()))
        now = 10_000L + 3_000
        assertEquals("free", draw(facts()))
        now = 10_000L + 3_001
        assertEquals("free", draw(facts()))

        for ((elapsed, drawn) in listOf(2_999L to "splash", 3_000L to "free", 3_001L to "free")) {
            now = 50_000L
            val other = FirstScreenGate { now }
            other.settle(other.next(facts()))
            now += elapsed
            assertEquals("$elapsed ms", drawn == "splash", other.next(facts()) is Waiting)
        }
    }

    @Test
    fun `an answer that arrives with the deadline opens premium`() {
        draw(facts())
        now += FIRST_SCREEN_LIMIT_MILLIS
        assertEquals("premium", draw(facts(access = PremiumAccessState.PremiumConfirmed)))
    }

    @Test
    fun `any decision that leaves NoGrant but premium shows the free surface at once and never waits again`() {
        for (answer in listOf(
            PremiumAccessState.FreeConfirmed,
            PremiumAccessState.Rejected,
            PremiumAccessState.Pending(continuityEligible = false),
            PremiumAccessState.Pending(continuityEligible = true)
        )) {
            val first = FirstScreenGate { now }
            first.settle(first.next(facts()))
            val answered = first.next(facts(access = answer))
            assertEquals("$answer", Ended, answered)
            first.settle(answered)
            assertEquals("$answer, then NoGrant", Ended, first.next(facts()))
        }
    }

    @Test
    fun `RevenueCat saying free ends it, and a premium it says afterwards does not bring it back`() {
        assertEquals("splash", draw(facts(local = true)))
        assertEquals("free", draw(facts(local = false)))
        assertEquals("free", draw(facts(local = true)))
    }

    @Test
    fun `RevenueCat's answer does not matter before there is a user to ask about`() {
        assertEquals("splash", draw(restoring.copy(localPremiumPossible = false)))
        assertEquals("splash", draw(facts(local = true)))
    }

    @Test
    fun `another user or another session ends it, whether or not access was bound to the first`() {
        val b = AuthState.SignedIn(UserInfo("b", null, null, null, AuthProvider.GOOGLE))
        val sessionB = AuthIdentityFence("b", 2L)
        val nextA = AuthIdentityFence("a", 2L)
        for ((before, first) in listOf("unbound" to unbound, "bound" to facts())) {
            for ((what, next) in listOf(
                "another user, not bound" to facts(auth = b, identity = sessionB, owned = OwnedPremiumAccess()),
                "another user, bound" to facts(auth = b, identity = sessionB, owned = OwnedPremiumAccess("b", 2L)),
                "another user Root has not been told of" to first.copy(identity = sessionB),
                "the same user's next session, before anything else moved" to first.copy(identity = nextA),
                "the same user's next session, bound" to facts(identity = nextA, owned = OwnedPremiumAccess("a", 2L)),
                "a binding to another session" to facts(owned = OwnedPremiumAccess("a", 2L)),
                "the session gone" to first.copy(identity = null)
            )) {
                val other = FirstScreenGate { now }
                other.settle(other.next(restoring))
                other.settle(other.next(first))
                assertTrue("$before premise", other.next(first) is Waiting)
                val changed = other.next(next)
                assertEquals("$before: $what", Ended, changed)
                other.settle(changed)
                assertEquals("$before: $what, then back", Ended, other.next(facts()))
            }
        }
    }

    /** Two Activities of one process share the gate: the first wait kept is the wait, and an end reaches both. */
    @Test
    fun `another Root neither restarts the wait nor misses its end`() {
        val first = gate.next(restoring)
        now += 400
        val second = gate.next(unbound)
        gate.settle(first)
        gate.settle(second)
        assertEquals(Waiting(13_000L, 1L, AuthIdentityFence("a", 1L)), gate.next(facts()))

        val read = mutableListOf<Any>()
        val drawn = Snapshot.takeSnapshot { read += it }
        try { drawn.enter { gate.next(facts()) } } finally { drawn.dispose() }
        val written = mutableSetOf<Any>()
        val watch = Snapshot.registerApplyObserver { changed, _ -> written.addAll(changed) }
        try {
            gate.end()
            Snapshot.sendApplyNotifications()
        } finally {
            watch.dispose()
        }
        assertTrue("a composition that read the wait is told of the end", read.any { it in written })
    }

    @Test
    fun `a new Activity of the same process keeps the first deadline while its user is read again`() {
        draw(facts())
        now += 1_000
        assertEquals("splash", draw(facts(auth = AuthState.Unknown)))
        now += 1_999
        assertEquals("splash", draw(facts()))
        now += 1
        assertEquals("free", draw(facts()))
    }

    @Test
    fun `a deletion lock ends it, whether Root saw the lock or only the revision after it`() {
        draw(facts())
        assertEquals("free", draw(facts(revision = 2L)))
        assertEquals("free", draw(facts(revision = 1L)))

        val locked = FirstScreenGate { now }
        locked.end()
        assertEquals("a lock shown before any armed Root", Ended, locked.next(facts()))
        val waiting = FirstScreenGate { now }
        waiting.settle(waiting.next(facts()))
        waiting.end()
        assertEquals("a lock shown while waiting", Ended, waiting.next(facts()))
    }

    @Test
    fun `any ordinary screen ends it for the process`() {
        for ((what, shown) in listOf(
            "login" to facts(auth = AuthState.SignedOut, owned = OwnedPremiumAccess()),
            "premium" to facts(access = PremiumAccessState.PremiumConfirmed),
            "free" to facts(local = false)
        )) {
            val other = FirstScreenGate { now }
            other.settle(other.next(shown))
            assertEquals(what, Ended, other.next(facts()))
        }
    }

    @Test
    fun `a process the server already answered premium does not wait when access is withheld at its first screen`() {
        assertEquals("free", draw(facts(confirmedBefore = true)))
    }

    /** An approval whose access is still withheld shows as NoGrant here: premium follows, so the free surface must not. */
    @Test
    fun `a grant that is withheld for a moment keeps the wait, and the deadline still ends it`() {
        draw(facts())
        now += 500
        assertEquals("splash", draw(facts(confirmedBefore = true)))
        now += 500
        assertEquals("premium", draw(facts(access = PremiumAccessState.PremiumConfirmed, confirmedBefore = true)))

        val held = FirstScreenGate { now }
        held.settle(held.next(facts()))
        now += FIRST_SCREEN_LIMIT_MILLIS
        assertEquals(Ended, held.next(facts(confirmedBefore = true)))
    }

    /** A composition that was never applied keeps nothing, and a settled end outlives a phase computed before it. */
    @Test
    fun `reading keeps nothing and an end is final`() {
        gate.next(facts())
        now += 5_000
        val waiting = gate.next(facts())
        assertEquals("nothing was kept, so this is the first", Waiting(now + 3_000, 1L, AuthIdentityFence("a", 1L)), waiting)
        gate.end()
        gate.settle(waiting)
        assertEquals("the end outlives a wait still running", Ended, gate.next(facts()))
        assertEquals(Ended, nextFirstScreenPhase(Ended, facts(), now))
        assertTrue(nextFirstScreenPhase(Unstarted, facts(), now) is Waiting)
    }

    @Test
    fun `the deadline wakes at its time, and only what is left is waited after a stop`() = runTest {
        val clock = FirstScreenGate { testScheduler.currentTime }
        val first = launch { clock.awaitDeadline(3_000L) }
        testScheduler.advanceTimeBy(2_999)
        runCurrent()
        assertTrue("it woke early", first.isActive)
        testScheduler.advanceTimeBy(1)
        runCurrent()
        assertFalse("it did not wake at the deadline", first.isActive)

        val stopped = launch { clock.awaitDeadline(6_000L) }
        testScheduler.advanceTimeBy(1_000)
        stopped.cancelAndJoin()
        testScheduler.advanceTimeBy(1_500)
        val again = async { clock.awaitDeadline(6_000L); testScheduler.currentTime }
        assertEquals(6_000L, again.await())
        assertEquals("a passed deadline is not waited for", 6_000L, async { clock.awaitDeadline(6_000L); testScheduler.currentTime }.await())
    }

    /** The manager writes the flag, then clears loading. Here the flag's emission arrives after the load's. */
    @Test
    @OptIn(ExperimentalForInheritanceCoroutinesApi::class)
    fun `a finished load is never read with the flag from before it`() = runTest {
        for ((says, expected) in listOf(true to listOf(true), false to listOf(true, false))) {
            val loading = MutableStateFlow(true)
            val flag = MutableStateFlow(false)
            val premium = object : StateFlow<Boolean> by flag {
                override suspend fun collect(collector: FlowCollector<Boolean>): Nothing = flag.collect { delay(1); collector.emit(it) }
            }
            val seen = mutableListOf<Boolean>()
            val job = launch { localPremiumPossible(loading, premium).collect { seen += it } }
            testScheduler.advanceTimeBy(2)
            assertEquals("loading", listOf(true), seen)
            flag.value = says
            loading.value = false
            testScheduler.advanceTimeBy(2)
            assertEquals("premium=$says", expected, seen)
            job.cancelAndJoin()
        }
    }

    /** The same pair when both writes land between the two reads: the flag read first would be the one from before them. */
    @Test
    @OptIn(ExperimentalForInheritanceCoroutinesApi::class)
    fun `the load is read before the flag`() {
        val loading = MutableStateFlow(true)
        val flag = MutableStateFlow(false)
        val premium = object : StateFlow<Boolean> by flag {
            override val value: Boolean get() = flag.value.also { flag.value = true; loading.value = false }
        }
        assertTrue(readLocalPremiumPossible(loading, premium))
    }
}
