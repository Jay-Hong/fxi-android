package com.jay.fxi.data.entitlements

import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import com.jay.fxi.data.auth.AccessOrderSequence
import com.jay.fxi.data.auth.AuthFenceStream
import com.jay.fxi.data.auth.AuthIdentity
import com.jay.fxi.data.auth.AuthIdentityFence
import com.jay.fxi.data.auth.AuthTokenProvider
import com.jay.fxi.data.auth.AuthTokenSource
import com.jay.fxi.data.auth.AuthUnavailableException
import com.jay.fxi.data.entitlements.control.AuthSnapshotV1
import com.jay.fxi.data.entitlements.control.BootReading
import com.jay.fxi.data.entitlements.control.BootReadingSource
import com.jay.fxi.data.entitlements.control.ControlKind
import com.jay.fxi.data.entitlements.control.ControlRecordKeys
import com.jay.fxi.data.entitlements.control.ControlStoreTestStorage
import com.jay.fxi.data.entitlements.control.DemandAuthFixtures
import com.jay.fxi.data.remote.AuthRequestTag
import com.jay.fxi.data.remote.AuthenticatedApiClient
import com.jay.fxi.data.remote.AuthenticatedApiService
import com.jay.fxi.data.remote.AuthenticatedTransport
import com.jay.fxi.data.remote.C4MemoryPrefs
import com.jay.fxi.data.remote.ProcessTopicForegroundStream
import com.jay.fxi.di.EntitlementsModule
import com.jay.fxi.di.NetworkModule
import java.lang.reflect.Proxy
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import retrofit2.Response

/**
 * D5: a return to the foreground asks once whether access changed while the app was away.
 *
 * The process foreground stream, the binder, the coordinator, its schedule, the entitlements source, the transport and the token
 * provider are the production ones; the lifecycle, Firebase, the HTTP service and the epoch record are stand-ins.
 *
 * Two controls keep one entry condition from hiding another. [World.skew] moves the clock the schedule reads without moving the
 * timers, so a floor and the debounce can be past while a re-query is still armed. [Parking] holds coroutines the binder has
 * launched but not yet run, so what the binder decided and what the coordinator later finds can differ. Where only a state the
 * binder does not produce by itself separates two conditions, the test says so.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ForegroundReturnTest {

    private val job = SupervisorJob()
    private val betas = mutableListOf<KrxBetaPac>()

    private val a1 = AuthIdentity("user-a", 1L)
    private val a2 = AuthIdentity("user-a", 2L)
    private val b1 = AuthIdentity("user-b", 3L)

    private fun returnTest(body: suspend TestScope.() -> Unit) = runTest {
        try {
            body()
        } finally {
            job.cancel()
            betas.forEach { it.check.assertHeld() }
        }
    }

    // --- the parts --------------------------------------------------------------------------------------------------------

    private class Process : LifecycleOwner {
        val registry: LifecycleRegistry = LifecycleRegistry.createUnsafe(this).apply { currentState = Lifecycle.State.CREATED }
        override val lifecycle: Lifecycle get() = registry

        fun start() { registry.currentState = Lifecycle.State.STARTED }
        fun stop() { registry.currentState = Lifecycle.State.CREATED }
        fun comeBack() { stop(); start() }
    }

    private class Tokens : AuthTokenSource {
        var identity: AuthIdentity? = null
        /** Runs once, after the next identity read has taken its value. */
        var afterNextRead: (() -> Unit)? = null
        var number = 1
        /** What a forced refresh does: hand out a new credential, or fail. */
        var forcedFails = false
        var forcedKeeps = false
        val forced = mutableListOf<AuthIdentity>()
        /** Holds the next acquisition until it completes; false fails it. */
        var gate: CompletableDeferred<Boolean>? = null

        override fun currentIdentity(): AuthIdentity? {
            val read = identity
            afterNextRead?.let { afterNextRead = null; it() }
            return read
        }

        override suspend fun fetchToken(identity: AuthIdentity, forceRefresh: Boolean): String {
            gate?.let { held ->
                gate = null
                if (!held.await()) throw AuthUnavailableException("Firebase ID token acquisition failed")
            }
            if (forceRefresh) {
                forced += identity
                if (forcedFails) throw AuthUnavailableException("Firebase ID token acquisition failed")
                if (!forcedKeeps) number += 1
            }
            return "${identity.uid}/${identity.authGeneration}/$number"
        }
    }

    /** One `/api/entitlements` send as the server sees it. */
    private data class Send(val token: String, val fresh: Boolean, val atMillis: Long)

    private class Service(private val now: () -> Long) : AuthenticatedApiService by unused() {
        val sends = mutableListOf<Send>()
        var answer: (Send) -> Response<ResponseBody> = { active(krx = true) }
        val gates = ArrayDeque<CompletableDeferred<Response<ResponseBody>>>()

        override suspend fun getEntitlements(auth: AuthRequestTag, freshPremium: Boolean?): Response<ResponseBody> {
            val send = Send(auth.snapshot.token, freshPremium == true, now())
            sends += send
            return gates.removeFirstOrNull()?.await() ?: answer(send)
        }
    }

    /** Runs like [real], except that while [holding] a coroutine that has not run yet is kept in [parked]. */
    private class Parking(private val real: CoroutineDispatcher) : CoroutineDispatcher() {
        var holding = false
        val parked = ArrayDeque<Pair<CoroutineContext, Runnable>>()
        private val running = mutableSetOf<Job?>()

        override fun dispatch(context: CoroutineContext, block: Runnable) {
            if (running.add(context[Job]) && holding) parked += context to block else real.dispatch(context, block)
        }

        fun releaseLast() = parked.removeLast().let { (context, block) -> real.dispatch(context, block) }
        fun releaseFirst() = parked.removeFirst().let { (context, block) -> real.dispatch(context, block) }
    }

    private data class Start(val order: Long, val origin: QueryOrigin, val intent: RefreshIntent, val dedicated: Boolean)

    private inner class World(
        val test: TestScope,
        on: Boolean = true,
        store: AccessEpochStore? = null,
        restart: AccessRestartCoordinator? = null
    ) {
        private val timed = StandardTestDispatcher(test.testScheduler)
        val scope = CoroutineScope(job + timed)
        val parking = Parking(timed)
        var skew = 0L
        val process = Process()
        val tokens = Tokens()
        val service = Service { test.testScheduler.currentTime }
        private val orders = AccessOrderSequence()
        val provider = AuthTokenProvider(tokens, scope, orders)
        private var n = 0
        val record = KrxHarnessStore { "epoch-${n++}" }
        /** What binding again owes is already cleaned up: the cleanup itself needs the restart's worker, which these tests leave out. */
        private val cleaned = object : AccessEpochStore by record {
            override suspend fun bindOwner(uid: String): AccessEpochRecord =
                record.bindOwner(uid).let { record.completePurges(it.pendingPurges) }
        }
        private val source = AuthenticatedEntitlementsSource(
            AuthenticatedApiClient(service, AuthenticatedTransport(provider, admitted = { true }), NetworkModule.provideWireJson())
        )
        private val clock = RecheckClock { test.testScheduler.currentTime + skew }
        val pac: PremiumAccessCoordinator = KrxHarnessPurger().let { purger ->
            if (on) {
                krxBetaPac(
                    source = source, store = store ?: cleaned, userPurger = purger, capabilityPurger = purger, scope = scope,
                    clock = clock, liveFence = provider::currentIdentityFence, orders = orders, restart = restart
                ).also { betas += it }.coordinator
            } else {
                PremiumAccessCoordinator(
                    source = source, store = store ?: cleaned, userPurger = purger, capabilityPurger = purger, scope = scope,
                    clock = clock, jitter = ProbeJitter.None, liveFence = provider::currentIdentityFence, orders = orders,
                    restart = restart
                )
            }
        }
        val starts = mutableListOf<Start>()
        var onReturnStarted: () -> Unit = {}
        val binder = AuthAccessBinder(
            pac, CoroutineScope(job + parking), AuthFenceStream { it(provider.currentIdentityFence()) }, provider,
            recoverAutomatically = false,
            foregroundReturns = ProcessForegroundReturns(ProcessTopicForegroundStream { process.lifecycle })
        )

        init {
            pac.onQueryStartedForTest = { order, _, origin, intent, dedicated ->
                starts += Start(order, origin, intent, dedicated)
                if (origin == QueryOrigin.FOREGROUND_RETURN) onReturnStarted()
            }
        }

        fun step(millis: Long = 0L) = test.step(millis)
        val returns get() = starts.filter { it.origin == QueryOrigin.FOREGROUND_RETURN }
        val contest get() = checkNotNull(pac.krxContestView).state

        /** The live identity moves and the binder is told, as the tracker does. */
        fun move(to: AuthIdentity?) {
            tokens.identity = to
            binder.onFenceObserved(to?.let { AuthIdentityFence(it.uid, it.authGeneration) })
        }

        /** Bound to [identity] and confirmed by the binding's own query, with the app in the foreground for the first time. */
        fun bound(identity: AuthIdentity = a1) {
            tokens.identity = identity
            binder.start()
            process.start()
            step()
            assertEquals("premise: bound and confirmed", PremiumAccessState.PremiumConfirmed, pac.state.value.state)
            assertEquals("premise: by its own premium query", listOf(true), service.sends.map { it.fresh })
        }

        /** Bound to a1, without premium by the binding's own query. */
        fun boundFree() {
            service.answer = { inactive() }
            tokens.identity = a1
            binder.start()
            process.start()
            step()
            service.answer = { active(krx = true) }
            assertEquals("premise: bound without premium", PremiumAccessState.FreeConfirmed, pac.state.value.state)
        }

        /** The debounce is over; no timer has moved. */
        fun pastDebounce() { skew += RecheckSchedule.IF_STALE_DEBOUNCE_MILLIS }

        fun comeBack() { process.comeBack(); step() }

        private fun field(name: String): Any? =
            PremiumAccessCoordinator::class.java.getDeclaredField(name).apply { isAccessible = true }.get(pac)

        val schedule get() = field("schedule") as RecheckSchedule
        val demand get() = field("recheckDemand")

        /** What a return that is dropped must leave as it was. */
        suspend fun kept(): Map<String, Any?> = mapOf(
            "demand" to demand,
            "diagnostics" to pac.recheckDiagnostics(),
            "authStateOrder" to field("authStateOrder"),
            "authStopAppliedOrder" to field("authStopAppliedOrder"),
            "schedule" to listOf(
                "revision", "pendingFired", "pendingIntent", "consecutiveAttempts", "lastQueryAtMillis", "earliestAllowedAtMillis"
            ).associateWith { schedule.readPrivate(it) },
            "contest" to pac.krxContestView,
            "access" to pac.accessSnapshot,
            "state" to pac.state.value,
            "krx" to pac.krx.value,
            "starts" to starts.toList(),
            "sends" to service.sends.toList()
        )

        /** The return is dropped: nothing is asked and nothing changes. */
        suspend fun dropsTheReturn(because: String) {
            val before = kept()
            comeBack()
            assertEquals("$because: the return changed something", before, kept())
        }

        /** The return asks one ordinary question, sent once as the bound identity, and leaves nothing owed. */
        suspend fun asksOnce(because: String) {
            val asked = starts.size
            val sent = service.sends.size
            comeBack()
            assertEquals("$because: one logical query", listOf(QueryOrigin.FOREGROUND_RETURN to RefreshIntent.IF_STALE),
                starts.drop(asked).map { it.origin to it.intent })
            assertEquals("$because: one send", listOf(false), service.sends.drop(sent).map { it.fresh })
            assertNull("$because: nothing owed", pac.recheckDiagnostics().owedIntent)
            assertFalse("$because: nothing armed", schedule.isArmed)
        }

        /** A KRX refusal reported now and not yet acted on. */
        suspend fun krxRefused(): TopicRejectionReservation = pac.reserveRejection(
            checkNotNull(pac.topicGrantResult().fence).grant, KrxHarnessDefaults.KRX_REFUSAL,
            KrxSendMarker(record.record.krxCapabilityEpoch, contest.permitSeq)
        )

        /** Refused KRX by the server, with the re-check that refusal asks for answered. */
        suspend fun refuseKrx() {
            val grant = checkNotNull(pac.topicGrantResult().fence).grant
            pac.onTopicRejected(grant, KrxHarnessDefaults.KRX_REFUSAL)
            step(100)
        }
    }

    private fun AuthIdentity.fence() = AuthIdentityFence(uid, authGeneration)

    // --- 1. the signal ----------------------------------------------------------------------------------------------------

    @Test
    fun `D5-1 only a real return is signalled`() {
        for (registeredInForeground in listOf(false, true)) {
            val process = Process()
            if (registeredInForeground) process.start()
            var returns = 0
            ProcessForegroundReturns(ProcessTopicForegroundStream { process.lifecycle }).observe { returns += 1 }
            process.start()
            process.registry.currentState = Lifecycle.State.RESUMED
            process.start()
            assertEquals("D5-1 the first time in the foreground, resumed and paused", 0, returns)
            process.stop()
            process.stop()
            assertEquals("D5-1 leaving", 0, returns)
            process.start()
            process.start()
            assertEquals("D5-1 one return", 1, returns)
            process.comeBack()
            assertEquals("D5-1 each return once", 2, returns)
        }
    }

    @Test
    fun `D5-1 a process bound before its first foreground asks nothing when it gets there`() = returnTest {
        val w = World(this)
        w.tokens.identity = a1
        w.binder.start()
        w.step()
        w.pastDebounce()
        val before = w.kept()
        w.process.start()
        w.step()
        assertEquals("D5-1 the first foreground is not a return", before, w.kept())
        w.asksOnce("D5-1 the return after it")
    }

    // --- 3. a return that asks --------------------------------------------------------------------------------------------

    @Test
    fun `D5-3 a return asks once and leaves nothing behind`() = returnTest {
        for (on in listOf(true, false)) {
            val w = World(this, on)
            w.bound()
            w.pastDebounce()
            val order = w.kept()["authStateOrder"]
            w.asksOnce("D5-3 on=$on")
            assertEquals("D5-3 on=$on: the return is no authentication event", order, w.kept()["authStateOrder"])
            val after = w.kept()
            step(KrxHarnessDefaults.SETTLE)
            assertEquals("D5-3 on=$on: nothing followed", after, w.kept())
        }
    }

    @Test
    fun `D5-3 a return still asks after the binding's decision generation has moved`() = returnTest {
        val w = World(this)
        w.bound()
        w.service.answer = { inactive() }
        w.pastDebounce()
        val generation = w.pac.accessSnapshot.facts.decisionGeneration
        w.asksOnce("D5-3 the loss")
        assertNotEquals("premise: the loss moved the generation", generation, w.pac.accessSnapshot.facts.decisionGeneration)
        w.pastDebounce()
        w.asksOnce("D5-3 after the loss")
    }

    // --- 2. each entry condition on its own -------------------------------------------------------------------------------

    @Test
    fun `D5-2-1 an open sign-out admits no return`() = returnTest {
        val w = World(this)
        w.bound()
        val start = async { w.binder.beginSignOut(a1.fence()) }
        step()
        assertTrue("premise: the sign-out is open", start.await() is SignOutStart.Armed)
        w.pastDebounce()
        assertNull("premise: nothing else stands in the way", w.demand)
        w.dropsTheReturn("D5-2-1")
    }

    @Test
    fun `D5-2-2 a return with nobody signed in asks nothing`() = returnTest {
        val w = World(this)
        w.bound()
        w.move(null)
        w.step()
        w.pastDebounce()
        w.dropsTheReturn("D5-2-2 signed out")
    }

    /** The coordinator is moved alone, which the binder never lets happen: only then is the binder's own comparison the one that refuses. */
    @Test
    fun `D5-2-2 the binder refuses a return of an identity it has not bound`() = returnTest {
        val w = World(this)
        w.bound()
        w.tokens.identity = a2
        w.pac.onIdentityChanged(a2.fence()).applied()
        w.pastDebounce()
        w.dropsTheReturn("D5-2-2 binder")
    }

    /** As above, with the live identity left where the binder is: only the coordinator's binding differs. */
    @Test
    fun `D5-2-2 the coordinator refuses a return its binding is not standing on`() = returnTest {
        val w = World(this)
        w.bound()
        w.pac.onIdentityChanged(a2.fence()).applied()
        w.pastDebounce()
        w.dropsTheReturn("D5-2-2 binding")
    }

    @Test
    fun `D5-2-2 the coordinator refuses a return whose identity is no longer live`() = returnTest {
        for (to in listOf(null, a2, b1)) {
            val w = World(this)
            w.bound()
            w.pastDebounce()
            w.parking.holding = true
            w.comeBack()
            assertEquals("premise: the binder let it through", 1, w.parking.parked.size)
            // The tracker has moved and its event has not reached the binder yet.
            w.tokens.identity = to
            val before = w.kept()
            w.parking.releaseFirst()
            w.step()
            assertEquals("D5-2-2 live to $to", before, w.kept())
        }
    }

    @Test
    fun `D5-2-3 and 9 a return does not lift an authentication stop, and asks again once a credential recovers`() = returnTest {
        val w = World(this)
        w.bound()
        w.tokens.forcedKeeps = true
        w.service.answer = { unauthorized() }
        w.pastDebounce()
        w.asksOnce("premise: the return answered 401")
        assertTrue("premise: re-queries are stopped", w.pac.recheckDiagnostics().authStopped)
        assertEquals("D5-9 the return's 401 was owed the one forced refresh", listOf(a1), w.tokens.forced)
        w.pastDebounce()
        w.dropsTheReturn("D5-2-3")

        // Somebody else's request gets a usable credential: that, and not the return, lifts the stop.
        w.tokens.number += 1
        w.service.answer = { active(krx = true) }
        w.provider.currentSnapshot()
        w.step()
        assertFalse("premise: the recovery resumed re-queries", w.pac.recheckDiagnostics().authStopped)
        w.asksOnce("D5-9 after the recovery")
    }

    @Test
    fun `D5-9 a return's late 401 does not stop what a later recovery resumed`() = returnTest {
        val w = World(this)
        w.bound()
        w.tokens.forcedKeeps = true
        w.pastDebounce()
        val late = CompletableDeferred<Response<ResponseBody>>()
        w.service.gates += late
        w.comeBack()
        assertEquals("premise: the return is out", 1, w.returns.size)
        w.service.answer = { unauthorized() }
        w.pac.refresh(RefreshIntent.FORCE_ENTITLEMENTS)
        w.step()
        assertTrue("premise: a later query stopped re-queries", w.pac.recheckDiagnostics().authStopped)
        w.tokens.number += 1
        w.service.answer = { active(krx = true) }
        w.provider.currentSnapshot()
        w.step()
        assertFalse("premise: the recovery resumed them", w.pac.recheckDiagnostics().authStopped)

        late.complete(unauthorized())
        w.step()
        assertTrue("premise: the return has ended", w.pac.recheckDiagnostics().inFlightOrders.isEmpty())
        assertFalse("D5-9 the earlier query's 401 is older than the recovery", w.pac.recheckDiagnostics().authStopped)
        w.pastDebounce()
        w.asksOnce("D5-9 after the late 401")
    }

    @Test
    fun `D5-2-4 a query still out holds a return back whatever its strength`() = returnTest {
        for (intent in RefreshIntent.entries) {
            val w = World(this)
            w.bound()
            w.pastDebounce()
            val gate = CompletableDeferred<Response<ResponseBody>>()
            w.service.gates += gate
            w.scope.launch { w.pac.refresh(intent) }
            w.step()
            assertEquals("premise: $intent is out", 1, w.pac.recheckDiagnostics().inFlightOrders.size)
            assertNull("premise: nothing owed", w.demand)
            w.pastDebounce()
            w.dropsTheReturn("D5-2-4 $intent")
            gate.complete(active(krx = true))
            w.step()
            w.asksOnce("D5-2-4 once $intent has ended")
        }
    }

    @Test
    fun `D5-2-5 an owed re-query holds a return back after its floor has passed`() = returnTest {
        val w = World(this)
        w.bound()
        w.service.answer = { pending(retryAfterSeconds = 30) }
        w.pastDebounce()
        w.comeBack()
        assertTrue("premise: the pending answer armed a re-query", w.schedule.isArmed && w.demand != null)
        w.skew += 31_000
        assertFalse("premise: the floor is past while the timer has not fired", w.schedule.floorBlocksNow())
        w.dropsTheReturn("D5-2-5")
        w.service.answer = { active(krx = true) }
        step(31_000)
        assertNull("D5-2-5 the re-query itself was kept", w.demand)
    }

    /** The binder raises no floor without a demand: the coordinator is re-bound alone, which keeps the floor and ends the demand. */
    @Test
    fun `D5-2-6 and 6 a floor on its own holds a return back and gets nothing scheduled by it`() = returnTest {
        val w = World(this)
        w.bound()
        w.service.answer = { pending(retryAfterSeconds = 30) }
        w.pastDebounce()
        w.comeBack()
        w.pac.onIdentityChanged(a1.fence()).applied()
        w.pastDebounce()
        assertTrue("premise: a floor", w.schedule.floorBlocksNow())
        assertTrue("premise: with nothing owed or out", w.demand == null && w.pac.recheckDiagnostics().inFlightOrders.isEmpty())
        w.dropsTheReturn("D5-2-6 floor")
        val before = w.kept()
        step(KrxHarnessDefaults.SETTLE)
        assertEquals("D5-6 nothing was scheduled for the floor's end", before, w.kept())
        w.service.answer = { inactive() }
        w.asksOnce("D5-6 a later return")
    }

    @Test
    fun `D5-2-6 the debounce holds a return back until ten seconds after the last query left`() = returnTest {
        val w = World(this)
        w.bound()
        w.skew = 9_999
        w.dropsTheReturn("D5-2-6 at 9,999 ms")
        w.skew = 10_000
        w.asksOnce("D5-2-6 at 10,000 ms")
    }

    // --- 4. returns of a binding that has ended ---------------------------------------------------------------------------

    @Test
    fun `D5-4 a return the identity moves behind asks nothing`() = returnTest {
        for (to in listOf(null, a2, b1)) {
            val w = World(this)
            w.bound()
            w.pastDebounce()
            val sent = w.service.sends.size
            w.process.comeBack()
            w.move(to)
            w.step()
            assertEquals("D5-4 return, then $to", emptyList<Start>(), w.returns)
            assertEquals("D5-4 return, then $to: only the new binding's query", listOfNotNull(to).map { "${it.uid}/${it.authGeneration}/1" to true },
                w.service.sends.drop(sent).map { it.token to it.fresh })
        }
    }

    @Test
    fun `D5-4 a return raised by an identity that moved ahead of it asks nothing`() = returnTest {
        for (to in listOf(null, a2, b1)) {
            val w = World(this)
            w.bound()
            w.pastDebounce()
            val sent = w.service.sends.size
            w.process.stop()
            // The return reads the old identity, and the tracker's event is queued before the return is.
            w.tokens.afterNextRead = { w.move(to) }
            w.process.start()
            w.step()
            assertEquals("D5-4 $to, then the return", emptyList<Start>(), w.returns)
            assertEquals("D5-4 $to, then the return: only the new binding's query", listOfNotNull(to).map { "${it.uid}/${it.authGeneration}/1" to true },
                w.service.sends.drop(sent).map { it.token to it.fresh })
        }
    }

    /** Sign-out recovery binds the same identity again behind [World.parking]; the released query is left parked. */
    private suspend fun TestScope.reboundBehindTheBarrier(w: World) {
        val start = async { w.binder.beginSignOut(a1.fence()) }
        step()
        val ticket = (start.await() as SignOutStart.Armed).ticket
        assertTrue(w.pac.stopDriver(ticket))
        val recovery = async { w.binder.recoverSignOut(ticket) }
        step()
        assertEquals("premise: the same identity is bound again", RecoveryOutcome.FINISHED, recovery.await())
        assertEquals("premise: with no access yet", PremiumAccessState.NoGrant, w.pac.state.value.state)
    }

    @Test
    fun `D5-4 a return already let through does not outlive its binding when the barrier binds the same identity again`() = returnTest {
        val w = World(this)
        w.bound()
        w.pastDebounce()
        w.parking.holding = true
        w.comeBack()
        assertEquals("premise: the return is launched and has not run", 1, w.parking.parked.size)
        reboundBehindTheBarrier(w)
        assertEquals("premise: the barrier's own query is behind it", 2, w.parking.parked.size)
        w.parking.releaseLast()
        w.step()
        assertEquals("D5-4 the new binding's query is kept", PremiumAccessState.PremiumConfirmed, w.pac.state.value.state)
        w.pastDebounce()
        val before = w.kept()
        w.parking.releaseLast()
        w.step()
        assertEquals("D5-4 the return belonged to the binding before", before, w.kept())
    }

    // --- 5. the binding's own query ---------------------------------------------------------------------------------------

    @Test
    fun `D5-5 a binding's first query launched but not yet asked holds a return back, and identities go on`() = returnTest {
        val w = World(this)
        w.parking.holding = false
        w.tokens.identity = null
        w.binder.start()
        w.process.start()
        w.step()
        w.parking.holding = true
        w.move(a1)
        w.step()
        assertEquals("premise: the first query is launched and has not run", 1, w.parking.parked.size)
        assertTrue("premise: the coordinator knows nothing of it", w.pac.recheckDiagnostics().inFlightOrders.isEmpty() && w.demand == null)
        w.comeBack()
        assertEquals("D5-5 the return was dropped by the binder", 1, w.parking.parked.size)
        w.move(b1)
        w.step()
        assertEquals("D5-5 the next identity is bound meanwhile", "user-b", w.pac.state.value.uid)
        assertEquals("premise: with its own query behind the first", 2, w.parking.parked.size)
        w.comeBack()
        assertEquals("D5-5 a second return was dropped for the new query", 2, w.parking.parked.size)
        w.parking.releaseFirst()
        w.parking.releaseFirst()
        w.step()
        assertEquals("D5-5 only the standing binding's query was asked", listOf("user-b/3/1" to true), w.service.sends.map { it.token to it.fresh })
        assertEquals(PremiumAccessState.PremiumConfirmed, w.pac.state.value.state)
    }

    @Test
    fun `D5-5 the query a barrier released holds a return back the same way`() = returnTest {
        val w = World(this)
        w.bound()
        w.pastDebounce()
        w.parking.holding = true
        reboundBehindTheBarrier(w)
        assertEquals("premise: the released query is launched and has not run", 1, w.parking.parked.size)
        assertTrue("premise: the coordinator knows nothing of it", w.pac.recheckDiagnostics().inFlightOrders.isEmpty() && w.demand == null)
        w.comeBack()
        assertEquals("D5-5 the return was dropped by the binder", 1, w.parking.parked.size)
        w.parking.holding = false
        w.parking.releaseFirst()
        w.step()
        assertEquals("D5-5 the released query was kept", PremiumAccessState.PremiumConfirmed, w.pac.state.value.state)
        assertEquals(emptyList<Start>(), w.returns)
        w.move(b1)
        w.step()
        assertEquals("D5-5 identities go on", "user-b", w.pac.state.value.uid)
    }

    // --- 6. the restart's own refusal -------------------------------------------------------------------------------------

    /**
     * Bound with a real restart coordinator on a clean record. Each query asks [onCheck] twice whether to refuse it: 1 at the
     * restart's protection, 2 at its registration.
     */
    private inner class RestartWorld(test: TestScope, store: DataStoreAccessEpochStore, private val prefs: C4MemoryPrefs) {
        var checks = 0
        var onCheck: ((Int) -> Boolean)? = null
        private val restart = AccessRestartCoordinator(
            store, AccessPurgePort { error("unexpected purge on a clean binding") },
            deletionPending = { onCheck?.let { checks += 1; it(checks) } ?: false },
            clock = BootReadingSource { BootReading("boot", test.testScheduler.currentTime) },
            drainLocal = { _, _, _ -> null }, previousClosure = { _, _ -> null }
        )
        val world = World(test, store = store, restart = restart)
        val registered: Set<Any?>
            get() = (AccessRestartCoordinator::class.java.getDeclaredField("registered").apply { isAccessible = true }
                .get(restart) as Map<*, *>).keys

        /** The re-queries and the authentication state as stored. */
        val stored: List<Map<String, String>>
            get() = Json.parseToJsonElement(checkNotNull(prefs.state.value[DEMANDS])).jsonArray
                .map { row -> row.jsonObject.mapValues { it.value.toString() } }

        /**
         * A premium re-query and a stopped authentication of an earlier binding, stored behind this process's back. Found at its
         * start they would have made it owe a re-query, and a return waits for that.
         */
        suspend fun leaveRowsOfAnEarlierBinding() {
            val auth = AuthSnapshotV1(a1.uid, 0L, 7L, DemandAuthFixtures.life, true, 10L, 20L)
            val rows = listOf(DemandAuthFixtures.request("owed", a1.uid, 7L), DemandAuthFixtures.guard(auth))
                .joinToString(",", "[", "]") { it.toPayloadEntry().fields.toString() }
            prefs.updateData { read -> read.toMutablePreferences().also { it[DEMANDS] = rows } }
        }
    }

    private suspend fun TestScope.restartWorld(bind: World.() -> Unit = { bound() }): RestartWorld {
        val prefs = C4MemoryPrefs()
        prefs.updateData { read ->
            read.toMutablePreferences().also { row ->
                row[ControlStoreTestStorage.SCHEMA] = 2
                for (key in ControlRecordKeys.required(2)) row[ControlRecordKeys.payload(key)] = "[]"
            }
        }
        var epoch = 0
        val store = DataStoreAccessEpochStore(prefs, EpochIdGenerator { "epoch-${epoch++}" })
        store.bindOwner(a1.uid)
        return RestartWorld(this, store, prefs).also { it.world.bind(); it.world.pastDebounce() }
    }

    @Test
    fun `D5-6 a restart that refuses the query refuses the return`() = returnTest {
        for (refused in 1..2) {
            val r = restartWorld()
            r.onCheck = { it == refused }
            r.world.dropsTheReturn("D5-6 refused at check $refused")
            assertEquals("premise: refused where it says", refused, r.checks)
            r.onCheck = null
            r.world.asksOnce("D5-6 once the restart allows it")
        }
    }

    // --- 7, 8. the identity a return is sent as ---------------------------------------------------------------------------

    @Test
    fun `D5-7 an identity replaced while the query waits for the store or the restart starts nothing`() = returnTest {
        for (to in listOf(null, a2, b1)) {
            val w = World(this)
            w.bound()
            w.pastDebounce()
            val before = w.kept()
            val gate = CompletableDeferred<Unit>()
            w.record.loadGate = gate
            w.comeBack()
            assertNull("premise: the query is waiting for the store", w.record.loadGate)
            w.tokens.identity = to
            gate.complete(Unit)
            w.step()
            assertEquals("D5-7 at the store, then $to: the return changed something", before, w.kept())
        }
        for (to in listOf(null, a2, b1)) {
            val r = restartWorld()
            val before = r.world.kept()
            r.onCheck = { if (it == 2) r.world.tokens.identity = to; false }
            r.world.comeBack()
            assertEquals("premise: the identity went as the query was registered", 2, r.checks)
            assertEquals("D5-7 at the restart, then $to: the return changed something", before, r.world.kept())
            assertEquals("D5-7 at the restart, then $to: nothing stays registered", emptySet<Any?>(), r.registered)
        }
    }

    @Test
    fun `D5-7 a return dropped for its identity leaves the stored re-queries owed`() = returnTest {
        for (gone in 1..2) {
            for (to in listOf(null, a2, b1)) {
                val because = "D5-7 gone at check $gone, then $to"
                val r = restartWorld()
                r.leaveRowsOfAnEarlierBinding()
                val before = r.world.kept()
                val stored = r.stored
                r.onCheck = { if (it == gone) r.world.tokens.identity = to; false }
                r.world.comeBack()
                assertTrue("premise: $because: the query got that far", r.checks >= gone)
                assertEquals("$because: the return changed something", before, r.world.kept())
                assertEquals("$because: nothing stays registered", emptySet<Any?>(), r.registered)
                // A registration under way names this binding in what it finds; what is owed, how strongly and by whom stays.
                fun owed(rows: List<Map<String, String>>) =
                    if (gone == 1) rows else rows.map { row -> row.filterKeys { it in setOf("id", "kind", "ownerUid", "intent") } }
                assertEquals("$because: what was stored is still owed", owed(stored), owed(r.stored))
                r.onCheck = null
                r.world.tokens.identity = a1
                r.world.pac.refresh(RefreshIntent.FORCE_PREMIUM)
                assertEquals("$because: and an accepted premium query still settles it", listOf("\"SCHEDULE_GUARD\""), r.stored.map { it["kind"] })
            }
        }
    }

    @Test
    fun `D5-7 an identity replaced between the query's start and its credential gets no send and no answer`() = returnTest {
        for (to in listOf(null, a2, b1)) {
            val w = World(this)
            w.bound()
            w.pastDebounce()
            val sent = w.service.sends.size
            w.onReturnStarted = { w.tokens.identity = to }
            w.comeBack()
            assertEquals("premise: the return had started", 1, w.returns.size)
            assertEquals("D5-7 nothing was sent as $to", sent, w.service.sends.size)
            val left = w.pac.recheckDiagnostics()
            assertTrue("D5-7 the change is neither an authentication failure nor owed", !left.authStopped && left.owedIntent == null && left.inFlightOrders.isEmpty())
            assertFalse(w.schedule.isArmed)
            w.move(to)
            w.step()
            assertEquals("D5-7 only the new binding's query", listOfNotNull(to).map { "${it.uid}/${it.authGeneration}/1" to true },
                w.service.sends.drop(sent).map { it.token to it.fresh })
            assertNull(w.demand)
        }
    }

    @Test
    fun `D5-7 an identity that goes while the credential is acquired ends the return without a verdict`() = returnTest {
        for (acquired in listOf(true, false)) {
            val w = World(this)
            w.bound()
            w.pastDebounce()
            val sent = w.service.sends.size
            val gate = CompletableDeferred<Boolean>()
            w.tokens.gate = gate
            w.comeBack()
            assertEquals("premise: the return is waiting for its credential", 1, w.returns.size)
            var answers = 0
            w.pac.onAnswerForTest = { _, _, _ -> answers += 1 }
            w.tokens.identity = null
            gate.complete(acquired)
            w.step()
            assertEquals("D5-7 acquired=$acquired: nothing reached the coordinator as an answer", 0, answers)
            val left = w.pac.recheckDiagnostics()
            assertEquals("D5-7 acquired=$acquired: nothing sent", sent, w.service.sends.size)
            assertTrue("D5-7 acquired=$acquired: not an authentication failure, not owed, not out",
                !left.authStopped && left.owedIntent == null && left.inFlightOrders.isEmpty())
            assertFalse(w.schedule.isArmed)
        }
    }

    @Test
    fun `D5-7 a return's answer that arrives as its identity goes owes nothing`() = returnTest {
        val answers = mapOf<String, Response<ResponseBody>?>("access" to active(krx = true), "no KRX" to active(krx = false),
            "no premium" to inactive(), "pending" to pending(retryAfterSeconds = 30), "401" to unauthorized(), "no credential" to null)
        for (to in listOf(null, a2, b1)) {
            for ((name, answer) in answers) {
                val because = "D5-7 $name, then $to"
                val w = World(this)
                w.bound()
                w.pastDebounce()
                val credential = CompletableDeferred<Boolean>()
                w.tokens.gate = credential
                w.comeBack()
                assertEquals("premise: the return is out", 1, w.returns.size)
                val before = w.kept() - "diagnostics" - "sends"
                // The transport has handed the answer over and the binder has not been told that the identity went.
                var reached = 0
                w.pac.onAnswerForTest = { _, _, _ -> reached += 1; w.tokens.identity = to }
                answer?.let { w.service.gates += CompletableDeferred(it) }
                w.tokens.forcedFails = true
                credential.complete(answer != null)
                w.step()
                assertEquals("premise: $because: the answer was there when the identity went", 1, reached)
                w.pac.onAnswerForTest = null
                w.tokens.forcedFails = false
                val left = w.pac.recheckDiagnostics()
                assertEquals("$because: the answer changed something", before, w.kept() - "diagnostics" - "sends")
                assertTrue("$because: not stopped, not owed, not out", !left.authStopped && left.owedIntent == null && left.inFlightOrders.isEmpty())
                val sent = w.service.sends.size
                w.move(null)
                w.move(a2)
                w.step()
                assertEquals("$because: the next binding's own query is not held back", listOf("user-a/2/1" to true),
                    w.service.sends.drop(sent).map { it.token to it.fresh })
                assertEquals("$because: and is kept", PremiumAccessState.PremiumConfirmed, w.pac.state.value.state)
            }
        }
    }

    @Test
    fun `D5-7 an unreadable pending answer for a departed identity leaves no hold or floor`() = returnTest {
        for (to in listOf(null, a2, b1)) {
            val because = "D5-7 unreadable Pending, then $to"
            val w = World(this)
            w.bound()
            w.pastDebounce()
            assertTrue("premise: KRX is allowed", w.pac.accessSnapshot.facts.capabilityAllowed)
            val response = CompletableDeferred<Response<ResponseBody>>()
            w.service.gates += response
            w.comeBack()
            assertEquals("premise: the return sent once as A", listOf("user-a/1/1" to false),
                w.service.sends.drop(1).map { it.token to it.fresh })
            val before = w.kept() - "access" - "diagnostics"
            val loads = w.record.loads
            val read = CompletableDeferred<Unit>()
            w.record.loadGate = read
            w.record.loadFailures = 1
            response.complete(pending(retryAfterSeconds = 30, krx = false))
            w.step()
            assertNull("premise: the answer entered the store read", w.record.loadGate)
            assertEquals("premise: the read has yet to fail", 1, w.record.loadFailures)

            // The live fence moves while the answer holds the coordinator lock and the binder still stands on A.
            w.tokens.identity = to
            read.complete(Unit)
            w.step()
            assertEquals("premise: the answer's read threw", 0, w.record.loadFailures)
            assertEquals("$because: no held loss", 0, w.pac.heldLossCandidateCount())
            assertEquals("$because: no recovery read", loads + 1, w.record.loads)
            assertTrue("$because: the failed read is still recorded", w.pac.accessSnapshot.facts.recordUnconfirmed)
            assertTrue("$because: KRX is still allowed", w.pac.accessSnapshot.facts.capabilityAllowed)
            assertEquals("$because: the answer changed the binding or schedule", before, w.kept() - "access" - "diagnostics")
            val left = w.pac.recheckDiagnostics()
            assertTrue("$because: no auth stop, demand or in-flight query",
                !left.authStopped && left.owedIntent == null && left.inFlightOrders.isEmpty())
            assertFalse("$because: no recheck timer", w.schedule.isArmed)
            assertFalse("$because: no server floor", w.schedule.floorBlocksNow())

            val sent = w.service.sends.size
            val now = testScheduler.currentTime
            if (to == null) {
                w.move(null)
                w.step()
            }
            val next = to ?: a2
            w.move(next)
            w.step()
            assertEquals("$because: the new binding sent its first FORCE_PREMIUM immediately",
                listOf(Send("${next.uid}/${next.authGeneration}/1", true, now)), w.service.sends.drop(sent))
            assertEquals("$because: the new binding was confirmed", PremiumAccessState.PremiumConfirmed, w.pac.state.value.state)
        }
    }

    @Test
    fun `D5-7 a captured answer identity must still be live before decision`() = returnTest {
        val w = World(this)
        w.bound()
        w.pastDebounce()
        val response = CompletableDeferred<Response<ResponseBody>>()
        w.service.gates += response
        w.comeBack()
        assertEquals("premise: the return is out", 1, w.pac.recheckDiagnostics().inFlightOrders.size)
        val before = w.kept() - "diagnostics"
        w.pac.onAnswerForTest = { _, _, _ ->
            w.tokens.afterNextRead = { w.tokens.identity = null }
        }
        response.complete(pending(retryAfterSeconds = 30, krx = false))
        w.step()
        assertNull("premise: the identity went as the source captured it", w.tokens.identity)
        assertEquals("D5-7 the answer left no decision or retry", before, w.kept() - "diagnostics")
        assertTrue(w.pac.recheckDiagnostics().inFlightOrders.isEmpty())

        // Nor is an answer that could approve something put to the restart.
        val r = restartWorld { boundFree() }
        r.world.comeBackAndAnswerLater().let { answer ->
            r.world.pac.onAnswerForTest = { _, _, _ -> r.world.tokens.afterNextRead = { r.world.tokens.identity = null } }
            r.checks = 0
            r.onCheck = { false }
            answer.complete(active(krx = true))
            r.world.step()
        }
        assertNull("premise: the identity went as the source captured it", r.world.tokens.identity)
        assertEquals("D5-7 nothing is approved for the identity that went", 0, r.checks)
    }

    private fun World.comeBackAndAnswerLater(): CompletableDeferred<Response<ResponseBody>> {
        val answer = CompletableDeferred<Response<ResponseBody>>()
        service.gates += answer
        comeBack()
        assertEquals("premise: the return is out", 1, returns.size)
        return answer
    }

    @Test
    fun `D5-7 an identity that goes while the return's answer is being approved gets no decision and owes nothing`() = returnTest {
        for (to in listOf(null, a2, b1)) {
            val because = "D5-7 during the approval, then $to"
            val r = restartWorld { boundFree() }
            val w = r.world
            val answer = w.comeBackAndAnswerLater()
            // Meanwhile a caller's own premium query is told to come back in a second: one more re-query would now back off for five.
            w.service.answer = { pending(retryAfterSeconds = 1) }
            w.pac.refresh(RefreshIntent.FORCE_PREMIUM)
            w.service.answer = { active(krx = true) }
            assertEquals("premise: the caller's is owed", RefreshIntent.FORCE_PREMIUM, w.pac.recheckDiagnostics().owedIntent)
            val before = w.kept() - "diagnostics" - "demand"
            r.checks = 0
            r.onCheck = { w.tokens.identity = to; false }
            answer.complete(active(krx = true))
            w.step()
            assertTrue("premise: the identity went as the answer was approved", r.checks >= 1)
            r.onCheck = null
            // The schedule is the caller's still: its one attempt, and the floor the next binding inherits. The settlement a refused
            // approval is handed to may raise the same demand again for whoever is live, under that timer.
            assertEquals("$because: the answer changed something", before, w.kept() - "diagnostics" - "demand")
            assertEquals("$because: what is owed is the caller's", RefreshIntent.FORCE_PREMIUM, w.pac.recheckDiagnostics().owedIntent)
        }
    }

    @Test
    fun `D5-7 an identity that goes while the return's decision is being written owes nothing`() = returnTest {
        for (to in listOf(null, a2, b1)) {
            val because = "D5-7 during the write, then $to"
            val w = World(this)
            w.bound()
            w.pastDebounce()
            val write = CompletableDeferred<Unit>()
            w.record.rotationGate = write
            w.service.gates += CompletableDeferred(pending(retryAfterSeconds = 30, krx = false))
            w.comeBack()
            assertNull("premise: the decision is being written", w.record.rotationGate)
            assertEquals("premise: and has yet to land", 0, w.record.rotationAttempts)
            w.tokens.identity = to
            write.complete(Unit)
            w.step()
            assertEquals("premise: it landed", 1, w.record.rotationAttempts)
            val left = w.pac.recheckDiagnostics()
            assertTrue("$because: not stopped, not owed, not out", !left.authStopped && left.owedIntent == null && left.inFlightOrders.isEmpty())
            assertFalse("$because: no recheck timer", w.schedule.isArmed)
            assertFalse("$because: no server floor", w.schedule.floorBlocksNow())

            val sent = w.service.sends.size
            val now = testScheduler.currentTime
            if (to == null) w.move(null)
            val next = to ?: a2
            w.move(next)
            w.step()
            assertEquals("$because: the new binding sent its first FORCE_PREMIUM immediately",
                listOf(Send("${next.uid}/${next.authGeneration}/1", true, now)), w.service.sends.drop(sent))
            assertEquals("$because: the new binding was confirmed", PremiumAccessState.PremiumConfirmed, w.pac.state.value.state)
        }
    }

    @Test
    fun `D5-7 a return's answer that arrives under a new binding changes nothing there`() = returnTest {
        for (to in listOf(a2, b1)) {
            for (late in listOf(inactive(), active(krx = false), pending(retryAfterSeconds = 30), unauthorized())) {
                val w = World(this)
                w.bound()
                w.pastDebounce()
                val gate = CompletableDeferred<Response<ResponseBody>>()
                w.service.gates += gate
                w.comeBack()
                assertEquals("premise: the return is out", 1, w.returns.size)
                w.move(to)
                w.step()
                assertEquals("premise: the new binding is confirmed", PremiumAccessState.PremiumConfirmed, w.pac.state.value.state)
                val before = w.kept()
                gate.complete(late)
                w.step()
                assertEquals("D5-7 $to after ${late.code()}", before, w.kept())
            }
        }
    }

    @Test
    fun `D5-8 a return of the identity before does not spend the new identity's forced refresh`() = returnTest {
        for (to in listOf(a2, b1)) {
            val w = World(this)
            w.bound()
            w.pastDebounce()
            w.service.answer = { if (it.token.endsWith("/1")) unauthorized() else active(krx = true) }
            w.tokens.forcedFails = true
            w.onReturnStarted = { w.tokens.identity = to }
            w.comeBack()
            w.tokens.forcedFails = false
            w.move(to)
            w.step()
            assertEquals("D5-8 the new identity's own 401 got its forced refresh", listOf(to), w.tokens.forced)
            assertEquals("D5-8 and its replay", listOf("${to.uid}/${to.authGeneration}/1", "${to.uid}/${to.authGeneration}/2"),
                w.service.sends.drop(1).map { it.token })
            assertEquals(PremiumAccessState.PremiumConfirmed, w.pac.state.value.state)
            assertFalse(w.pac.recheckDiagnostics().authStopped)
        }
    }

    @Test
    fun `D5-8 a return answered 401 as the same identity is refreshed and replayed once`() = returnTest {
        val w = World(this)
        w.bound()
        w.pastDebounce()
        w.service.answer = { if (it.token.endsWith("/1")) unauthorized() else active(krx = true) }
        w.comeBack()
        assertEquals("D5-8 one logical query", 1, w.returns.size)
        assertEquals("D5-8 sent, refused, replayed", listOf("user-a/1/1" to false, "user-a/1/2" to false),
            w.service.sends.drop(1).map { it.token to it.fresh })
        assertFalse(w.pac.recheckDiagnostics().authStopped)
        assertNull(w.demand)
    }

    // --- 10. what the answer does -----------------------------------------------------------------------------------------

    @Test
    fun `D5-10 access granted while away is confirmed by the premium query the return's answer asks for`() = returnTest {
        for (on in listOf(true, false)) {
            val w = World(this, on)
            w.service.answer = { inactive() }
            w.tokens.identity = a1
            w.binder.start()
            w.process.start()
            w.step()
            assertEquals("premise: no premium", PremiumAccessState.FreeConfirmed, w.pac.state.value.state)
            w.service.answer = { active(krx = true) }
            w.pastDebounce()
            w.comeBack()
            assertEquals("D5-10 the return, then the premium query it led to", listOf(true, false, true), w.service.sends.map { it.fresh })
            assertEquals(PremiumAccessState.PremiumConfirmed, w.pac.state.value.state)
            assertEquals(KrxCapabilityState.VISIBLE, w.pac.krx.value)
            assertNull(w.demand)
        }
    }

    @Test
    fun `D5-10 premium and KRX lost or gained while away follow the return's answer`() = returnTest {
        val w = World(this)
        w.service.answer = { active(krx = false) }
        w.bound()
        assertEquals("premise: no KRX", KrxCapabilityState.HIDDEN, w.pac.krx.value)
        w.service.answer = { active(krx = true) }
        w.pastDebounce()
        w.asksOnce("D5-10 KRX granted")
        assertEquals(KrxCapabilityState.VISIBLE, w.pac.krx.value)
        assertTrue(w.pac.accessSnapshot.facts.capabilityAllowed && w.contest.phase == KrxContestPhase.OPEN)
        w.service.answer = { active(krx = false) }
        w.pastDebounce()
        w.asksOnce("D5-10 KRX withdrawn")
        assertEquals(KrxCapabilityState.HIDDEN, w.pac.krx.value)
        assertFalse(w.pac.accessSnapshot.facts.capabilityAllowed)
        assertTrue("D5-10 premium stays", w.pac.accessSnapshot.facts.userAllowed)
        w.service.answer = { inactive() }
        w.pastDebounce()
        w.asksOnce("D5-10 premium withdrawn")
        assertEquals(PremiumAccessState.FreeConfirmed, w.pac.state.value.state)
        assertFalse(w.pac.accessSnapshot.facts.userAllowed)
    }

    @Test
    fun `D5-10 a pending answer owes its own re-query and the next return waits for it`() = returnTest {
        val w = World(this)
        w.bound()
        w.service.answer = { pending(retryAfterSeconds = 30) }
        w.pastDebounce()
        w.comeBack()
        assertEquals("premise: one return", 1, w.returns.size)
        assertEquals("D5-10 access is kept", PremiumAccessState.PremiumConfirmed, w.pac.state.value.state)
        val sent = w.service.sends.size
        step(20_000)
        w.dropsTheReturn("D5-10 pending")
        w.service.answer = { active(krx = true) }
        step(10_000)
        assertEquals("D5-10 the owed re-query ran once", sent + 1, w.service.sends.size)
        assertNull(w.demand)
    }

    /** Awaiting an answer with nothing owed and nothing out: the true answer of the re-query was withheld by the refusal returned. */
    private suspend fun TestScope.awaitingWithNothingOwed(): Pair<World, TopicRejectionReservation> {
        val w = World(this)
        w.bound()
        w.service.answer = { pending(retryAfterSeconds = 30, krx = false) }
        w.pac.refresh(RefreshIntent.FORCE_ENTITLEMENTS)
        assertEquals("premise: awaiting", KrxContestPhase.AWAITING, w.contest.phase)
        w.skew += 30_000
        w.dropsTheReturn("D5-10 the re-query owed for it")

        val owed = CompletableDeferred<Response<ResponseBody>>()
        w.service.gates += owed
        step(30_000)
        assertEquals("premise: the owed re-query is out", 1, w.pac.recheckDiagnostics().inFlightOrders.size)
        w.pastDebounce()
        w.dropsTheReturn("D5-10 its re-query out")
        val refusal = w.krxRefused()
        owed.complete(active(krx = true))
        step()
        assertEquals("premise: still awaiting", KrxContestPhase.AWAITING, w.contest.phase)
        assertNull("premise: nothing owed", w.demand)
        w.pastDebounce()
        w.service.answer = { active(krx = true) }
        return w to refusal
    }

    @Test
    fun `D5-10 a return while KRX awaits an answer opens it when no later refusal stands`() = returnTest {
        val (w, refusal) = awaitingWithNothingOwed()
        val permit = w.contest.permitSeq
        w.asksOnce("D5-10 awaiting")
        assertEquals("D5-10 the return's own true answer opens it", KrxContestPhase.OPEN, w.contest.phase)
        assertEquals("D5-10 one permit", permit + 1, w.pac.accessSnapshot.krxPermitSeq)
        assertTrue(w.pac.accessSnapshot.facts.capabilityAllowed)
        val asked = w.starts.size
        w.pac.abandonRejection(refusal)
        step(KrxHarnessDefaults.SETTLE)
        assertEquals("D5-10 the earlier refusal ending adds nothing", asked to permit + 1,
            w.starts.size to w.pac.accessSnapshot.krxPermitSeq)
    }

    @Test
    fun `D5-10 a return while KRX awaits an answer opens nothing over a refusal reported after it`() = returnTest {
        val (w, first) = awaitingWithNothingOwed()
        val permit = w.contest.permitSeq
        val asked = w.service.sends.size
        val answer = CompletableDeferred<Response<ResponseBody>>()
        w.service.gates += answer
        w.comeBack()
        assertEquals("D5-10 one send", asked + 1, w.service.sends.size)
        val second = w.krxRefused()
        answer.complete(active(krx = true))
        step()
        assertEquals("D5-10 the true answer opened nothing", KrxContestPhase.AWAITING, w.contest.phase)
        assertEquals("D5-10 no permit", permit, w.pac.accessSnapshot.krxPermitSeq)
        assertFalse(w.pac.accessSnapshot.facts.capabilityAllowed)

        w.pac.abandonRejection(first)
        w.pac.abandonRejection(second)
        step(KrxHarnessDefaults.SETTLE)
        assertEquals("D5-10 KRX opens by its own path", KrxContestPhase.OPEN, w.contest.phase)
        assertEquals(permit + 1, w.pac.accessSnapshot.krxPermitSeq)
    }

    /** Four refusals each answered true: the fourth is held for twenty seconds. */
    private suspend fun TestScope.heldForTwentySeconds(): World {
        val w = World(this)
        w.bound()
        repeat(4) { round ->
            w.record.record = w.record.record.copy(mayContainPremiumData = true, mayContainKrxData = true)
            w.refuseKrx()
            if (round < 3) {
                step(KrxContestPolicy.cooldownMillis(round + 1))
                assertEquals("premise: round $round is over", KrxContestPhase.OPEN, w.contest.phase)
            }
        }
        assertEquals("premise: held", KrxContestPhase.HOLD, w.contest.phase)
        assertNull("premise: nothing owed", w.demand)
        return w
    }

    @Test
    fun `D5-10 a return ten seconds into a KRX hold asks once and shows no KRX before the hold ends`() = returnTest {
        val w = heldForTwentySeconds()
        val until = checkNotNull(w.contest.holdUntilMillis)
        val permit = w.contest.permitSeq
        step(until - testScheduler.currentTime - 5_000)
        w.asksOnce("D5-10 held")
        step(4_999)
        assertEquals("D5-10 the true answer did not end the hold", KrxContestPhase.HOLD, w.contest.phase)
        assertEquals("D5-10 no permit before it ends", permit, w.pac.accessSnapshot.krxPermitSeq)
        assertFalse(w.pac.accessSnapshot.facts.capabilityAllowed)
        step(1)
        assertEquals("D5-10 the hold ends when it was going to", KrxContestPhase.OPEN, w.contest.phase)
        assertEquals(permit + 1, w.pac.accessSnapshot.krxPermitSeq)
        assertTrue(w.pac.accessSnapshot.facts.capabilityAllowed)
    }

    @Test
    fun `D5-10 KRX withdrawn during a hold stays away after it`() = returnTest {
        val w = heldForTwentySeconds()
        val permit = w.contest.permitSeq
        step(checkNotNull(w.contest.holdUntilMillis) - testScheduler.currentTime - 5_000)
        w.service.answer = { active(krx = false) }
        w.asksOnce("D5-10 withdrawn during the hold")
        step(KrxHarnessDefaults.SETTLE)
        assertEquals(KrxCapabilityState.HIDDEN, w.pac.krx.value)
        assertEquals("D5-10 no permit", permit, w.pac.accessSnapshot.krxPermitSeq)
        assertFalse(w.pac.accessSnapshot.facts.capabilityAllowed)
    }

    @Test
    fun `D5-10 with the contest off a return issues no KRX permit`() = returnTest {
        val w = World(this, on = false)
        w.service.answer = { active(krx = false) }
        w.bound()
        w.service.answer = { active(krx = true) }
        w.pastDebounce()
        w.asksOnce("D5-10 off")
        step(KrxHarnessDefaults.SETTLE)
        assertNull("D5-10 off: no contest", w.pac.krxContestView)
        assertEquals("D5-10 off: no permit", 0L, w.pac.accessSnapshot.krxPermitSeq)
    }

    // --- production wiring ------------------------------------------------------------------------------------------------

    @Test
    fun `D5-W production hands the binder the process foreground`() = returnTest {
        val w = World(this)
        w.bound()
        val binder = EntitlementsModule.provideAuthAccessBinder(w.pac, AuthFenceStream { }, w.provider)
        fun Any.field(name: String): Any? = javaClass.getDeclaredField(name).apply { isAccessible = true }.get(this)
        val returns = binder.field("foregroundReturns")
        assertTrue("D5-W $returns", returns is ProcessForegroundReturns)
        assertTrue(checkNotNull(returns).field("foreground") is ProcessTopicForegroundStream)
    }

    private companion object {
        private val DEMANDS = ControlRecordKeys.payload(ControlKind.DEMAND)
        private val JSON = "application/json".toMediaType()
        private fun ok(body: String): Response<ResponseBody> = Response.success(body.toResponseBody(JSON))

        fun active(krx: Boolean) = ok("""{"krx_visible":$krx,"premium_active":true}""")
        fun inactive() = ok("""{"krx_visible":false,"premium_active":false,"premium_pending":false}""")
        fun pending(retryAfterSeconds: Int, krx: Boolean = true) =
            ok("""{"krx_visible":$krx,"premium_active":false,"premium_pending":true,"retry_after_seconds":$retryAfterSeconds}""")
        fun unauthorized(): Response<ResponseBody> = Response.error(401, "expired".toResponseBody(JSON))

        /** Every other endpoint: these tests must not reach them. */
        fun unused(): AuthenticatedApiService = Proxy.newProxyInstance(
            AuthenticatedApiService::class.java.classLoader,
            arrayOf(AuthenticatedApiService::class.java)
        ) { _, method, _ -> throw UnsupportedOperationException(method.name) } as AuthenticatedApiService
    }
}
