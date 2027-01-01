package com.jay.fxi.subscription

import com.jay.fxi.admission.DeletionGate
import com.jay.fxi.data.auth.AuthIdentityFence
import com.jay.fxi.data.entitlements.DeletionSnapshot
import com.jay.fxi.data.entitlements.OwnedPremiumAccess
import com.jay.fxi.data.entitlements.PremiumAccessState
import com.jay.fxi.service.DeleteResult
import com.jay.fxi.service.NotificationCapability
import com.jay.fxi.service.PushDeviceServer
import com.jay.fxi.service.PushIntentReconciler
import com.jay.fxi.service.PushLedgerEntry
import com.jay.fxi.service.PushRegistrationCoordinator
import com.jay.fxi.service.PushRegistrationLedger
import com.jay.fxi.service.PushRegistrationState
import com.jay.fxi.service.PushServerSession
import com.jay.fxi.service.RegisterOutcome
import com.jay.fxi.service.RegisterReply
import com.jay.fxi.ui.auth.EmptyRevisionWatch
import com.jay.fxi.ui.auth.observeReopenedSubscriptions
import com.jay.fxi.ui.subscription.PaywallNotice
import com.jay.fxi.ui.subscription.PaywallTransactions
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * S10-6 ②-A, contract amendment r3 §D: the production [SubscriptionManager] over a controllable SDK port and a real deletion
 * gate. Each zero is paired with its positive control on the same path.
 */
class SubscriptionManagerRevenueCatTest {
    private val a = AuthIdentityFence("A", 1)
    private val b = AuthIdentityFence("B", 2)
    @Volatile private var live: AuthIdentityFence? = a
    private val gate = DeletionGate().also { it.restored(DeletionSnapshot.Empty) }
    private val pushes = CopyOnWriteArrayList<DeletionGate.Permit?>()

    private class Port : RevenueCatPort {
        var listener: (() -> Unit)? = null
        var user = "\$RCAnonymousID:x"
        val premium = mutableMapOf<String, Boolean>()
        val calls = CopyOnWriteArrayList<String>()
        val loginResults = CopyOnWriteArrayList<Pair<String, Boolean>>()
        var held: MutableList<() -> Unit>? = null

        private fun later(callback: () -> Unit) {
            held?.add(callback) ?: callback()
        }

        fun release() {
            val pending = checkNotNull(held)
            held = null
            pending.forEach { it() }
        }

        override fun enabled() = true
        override fun listen(onSignal: () -> Unit) { listener = onSignal }
        override fun ensureConfigured() = true
        override fun appUserId() = user
        override fun isAnonymous() = user.startsWith("\$RCAnonymousID")
        override fun logIn(uid: String, done: (Boolean?) -> Unit) {
            calls += "logIn:$uid"
            later {
                user = uid
                val result = premium[uid] ?: false
                loginResults += uid to result
                done(result)
            }
        }
        override fun logOut(done: (Boolean) -> Unit) {
            calls += "logOut"
            later { user = "\$RCAnonymousID:y"; done(true) }
        }
        override fun premium(done: (Boolean?) -> Unit) {
            calls += "premium:$user"
            val asked = user
            later { done(premium[asked]) }
        }
    }

    private val port = Port().apply { premium["A"] = true }

    private suspend fun withManager(
        rehydratePush: suspend () -> Unit = { pushes += currentCoroutineContext()[DeletionGate.Permit] },
        localPremiumSignal: (CoroutineContext, (() -> Boolean)?) -> Unit = { _, _ -> },
        block: suspend (SubscriptionManager, suspend () -> Unit) -> Unit
    ) =
        withTimeout(30_000) {
            coroutineScope {
                val job = SupervisorJob(coroutineContext[Job])
                val scope = CoroutineScope(coroutineContext + job)
                val settle: suspend () -> Unit = {
                    while (job.children.any { it.isActive }) job.children.toList().forEach { it.join() }
                }
                val manager = SubscriptionManager(
                    rehydratePush = rehydratePush,
                    localPremiumSignal = localPremiumSignal,
                    identity = RevenueCatIdentity(port),
                    currentFence = { live },
                    ticket = { gate.capture() ?: throw DeletionGate.Refused() },
                    revenueCatWork = scope,
                    log = { _, _ -> }
                )
                try {
                    block(manager, settle)
                    settle()
                } finally {
                    job.cancel()
                }
            }
        }

    private suspend fun startedOnly(call: String) {
        while (call !in port.calls) kotlinx.coroutines.yield()
    }

    /** Takes a hold and releases it through a cancellation, so the gate is Empty again at a new revision. */
    private fun holdAndReopen() {
        val hold = checkNotNull(gate.hold(a))
        val approval = checkNotNull(gate.approveCancel("op", hold))
        gate.restored(DeletionSnapshot.Empty)
        check(gate.releaseCancelled(approval))
    }

    @Test fun aLoginAppliesItsPremiumAndCarriesItsOwnPermitAndOwnerToThePushRegistration() = runBlocking {
        withManager { m, settle ->
            m.startRevenueCatSession("A")
            settle()
            assertTrue(m.isPremium.value)
        }
        val push = pushes.single()
        assertSame(gate, push?.gate)
        assertEquals("the push registration compares this owner with its own", a, push?.owner)
    }

    @Test fun aFirebaseSwitchBeforeTheManagerHearsOfItAppliesNothingAndStartsNoRequery() = runBlocking {
        withManager { m, settle ->
            port.held = mutableListOf()
            m.startRevenueCatSession("A")
            // The login keeps RC's mutex until its callback: wait for the start, not for the job.
            startedOnly("logIn:A")
            assertEquals(listOf("logIn:A"), port.calls)
            live = b
            port.release()
            settle()
            assertFalse("the started login's result is not applied", m.isPremium.value)
            checkNotNull(port.listener).invoke()
            settle()
        }
        assertEquals("no re-query starts for the old session", listOf("logIn:A"), port.calls)
        assertTrue("no push", pushes.isEmpty())
    }

    @Test fun aHoldBetweenScheduleAndCallbackDropsTheResultAndTheNextEmptyRevisionLogsInAgain() = runBlocking {
        withManager { m, settle ->
            port.held = mutableListOf()
            m.startRevenueCatSession("A")
            startedOnly("logIn:A")
            checkNotNull(gate.hold(a)).let { hold ->
                port.release()
                settle()
                assertFalse("the result is dropped while held", m.isPremium.value)
                assertTrue(pushes.isEmpty())
                m.startRevenueCatSession("A")
                settle()
                assertEquals("nothing is scheduled while held", 1, port.calls.count { it == "logIn:A" })
                val approval = checkNotNull(gate.approveCancel("op", hold))
                gate.restored(DeletionSnapshot.Empty)
                check(gate.releaseCancelled(approval))
            }
            // The auth screen's re-run at the new Empty revision.
            m.startRevenueCatSession("A")
            settle()
            assertTrue(m.isPremium.value)
        }
        assertEquals(2, port.calls.count { it == "logIn:A" })
        assertEquals(1, pushes.size)
    }

    @Test fun aSignOutsLogoutIsRefusedWhenASignInFollowsBeforeItRuns() = runBlocking {
        withManager { m, settle ->
            m.startRevenueCatSession("A")
            settle()
            live = null
            m.onAuthSignedOut()
            m.endRevenueCatSession()
            live = b
            settle()
            assertFalse("B's RC identity is not touched", "logOut" in port.calls)
            // Positive control: with no sign-in after it, the sign-out's logout runs.
            live = null
            m.endRevenueCatSession()
            settle()
        }
        assertEquals(1, port.calls.count { it == "logOut" })
    }

    @Test fun aTransactionIsAppliedOnlyUnderItsBindingAndADiscardedOneOnlyEndsProgress() = runBlocking {
        var starts = 0
        var applied = 0
        var discarded = 0
        val probes = mutableListOf<Pair<DeletionGate.Permit, () -> Boolean>>()
        withManager(localPremiumSignal = { context, current ->
            probes += checkNotNull(context[DeletionGate.Permit]) to checkNotNull(current)
        }) { m, settle ->
            m.startRevenueCatSession("A")
            settle()
            val request = checkNotNull(m.transactionRequest())
            val binding = checkNotNull(m.submitTransaction(request) { starts++; it })
            m.applyTransaction(binding, onDiscarded = { discarded++ }) { applied++; m.onLocalPremiumSignal(binding) }
            settle()
            assertEquals(1, applied)
            val (permit, current) = probes.single()
            assertSame(gate, permit.gate)
            assertEquals(a, permit.owner)
            assertEquals(gate.state.value.revision, permit.revision)
            assertTrue(current())
            gate.enter(permit)
            gate.finish()
            port.user = "B"
            assertTrue(runCatching { gate.enter(permit) }.exceptionOrNull() is DeletionGate.Refused)
            port.user = "A"
            assertTrue(current())
            holdAndReopen()
            assertFalse(current())
            m.applyTransaction(binding, onDiscarded = { discarded++ }) { applied++; m.onLocalPremiumSignal(binding) }
            settle()
            assertEquals("a result after a hold, even reopened, is not this permit's", 1, applied)
            assertEquals("no late probe", 1, probes.size)
            assertEquals(1, discarded)
            m.startRevenueCatSession("A")
            settle()
            val again = checkNotNull(m.transactionRequest())
            live = b
            assertNull("a request of a session Firebase has left submits nothing", m.submitTransaction(again) { starts++ })
        }
        assertEquals(1, starts)
    }

    @Test fun aRetiredLoginCompletionCannotClearLoading() = runBlocking {
        withManager { m, settle ->
            port.held = mutableListOf()
            m.startRevenueCatSession("A")
            startedOnly("logIn:A")
            assertTrue(m.isLoadingInitial.value)
            holdAndReopen()
            port.release()
            settle()
            assertTrue("the retired completion cannot clear loading", m.isLoadingInitial.value)
            m.startRevenueCatSession("A")
            settle()
            assertFalse("the current completion clears loading", m.isLoadingInitial.value)
            assertEquals(2, port.calls.count { it == "logIn:A" })
        }
    }

    /** S10-53: the first screen reads loading before the flag, which is only right while they are written the other way round. */
    @Test fun aPremiumLoginPublishesTheFlagBeforeItClearsLoading() = runBlocking {
        withManager { m, settle ->
            val seen = CopyOnWriteArrayList<Pair<Boolean, Boolean>>()
            val watch = launch(Dispatchers.Unconfined) { m.isLoadingInitial.collect { seen += it to m.isPremium.value } }
            m.startRevenueCatSession("A")
            settle()
            watch.cancel()
            assertEquals("loading to premium", listOf(true to false, false to true), seen)
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test fun theAuthCollectorRequeriesOnceWhenOnlyTheNewestEmptyIsDelivered() = runTest {
        withManager { m, settle ->
            m.startRevenueCatSession("A")
            settle()
            val initial = gate.state.value
            val delivered = MutableStateFlow(initial)
            var requeries = 0
            backgroundScope.launch {
                observeReopenedSubscriptions(delivered, EmptyRevisionWatch(initial.revision)) {
                    m.startRevenueCatSession(checkNotNull(live).uid)
                    requeries++
                }
            }
            testScheduler.runCurrent()
            assertEquals(0, requeries)
            val callsBeforeReopen = port.calls.size

            holdAndReopen()
            delivered.value = gate.state.value
            testScheduler.runCurrent()
            settle()
            assertEquals(1, requeries)
            assertEquals(listOf("logIn:A"), port.calls.drop(callsBeforeReopen))
            assertTrue(m.isPremium.value)
        }
    }

    @Test fun aDelayedRevenueCatPushCannotRegisterAfterReopen() = runBlocking {
        val tokenRequested = CompletableDeferred<Unit>()
        val token = CompletableDeferred<String?>()
        var sent = 0
        val registration = PushRegistrationCoordinator(
            ledger = object : PushRegistrationLedger {
                override suspend fun entries() = emptyList<PushLedgerEntry>()
                override suspend fun recordMayExist(uid: String, token: String) =
                    PushLedgerEntry(1L, uid, token, PushRegistrationState.MAY_EXIST)
                override suspend fun markOwed(uid: String): List<PushLedgerEntry> = error("unexpected mark")
                override suspend fun recordOwed(uid: String, token: String): PushLedgerEntry = error("unexpected debt")
                override suspend fun complete(entry: PushLedgerEntry): Boolean = error("unexpected completion")
            },
            server = object : PushDeviceServer {
                override suspend fun session(owner: AuthIdentityFence): PushServerSession = object : PushServerSession {
                    override suspend fun register(token: String): RegisterReply {
                        assertEquals(a, owner)
                        sent++
                        return RegisterReply(RegisterOutcome.REGISTERED)
                    }
                    override suspend fun unregister(token: String): DeleteResult = error("unexpected unregister")
                }
            },
            currentFence = { live },
            eligible = { it == a },
            deviceToken = {
                tokenRequested.complete(Unit)
                token.await()
            },
            clearLegacyLocalState = {}
        )
        var intent = true
        val reconciler = PushIntentReconciler(
            capability = { NotificationCapability.GRANTED },
            currentOwner = { live },
            premium = { OwnedPremiumAccess(a.uid, a.authGeneration, PremiumAccessState.PremiumConfirmed) },
            held = { registration.isHeld },
            readIntent = { intent },
            writeIntent = { intent = it },
            register = { owner, knownToken -> registration.register(owner, knownToken = knownToken) }
        )
        withManager(rehydratePush = { reconciler.reconcile(live) }) { m, settle ->
            m.startRevenueCatSession("A")
            tokenRequested.await()
            holdAndReopen()
            token.complete("synthetic-fcm-token")
            settle()
            assertEquals("the retired rehydrate sends no POST", 0, sent)
            m.startRevenueCatSession("A")
            settle()
            assertEquals("the new admission sends exactly one POST", 1, sent)
        }
    }

    @Test fun recreatingThePaywallDoesNotResubmitOrPublishRetiredErrors() = runBlocking {
        withManager { m, settle ->
            m.startRevenueCatSession("A")
            settle()
            val screenJob = SupervisorJob(currentCoroutineContext()[Job])
            val screenScope = CoroutineScope(currentCoroutineContext() + screenJob)
            val pending = mutableListOf<(Boolean, PaywallNotice?) -> Unit>()
            try {
                val first = PaywallTransactions(m, screenScope)
                first.submit { pending += it }
                while (pending.isEmpty()) kotlinx.coroutines.yield()
                assertTrue(first.state.value.isPurchasing)
                first.dispose()
                screenJob.cancel()
                val disposedState = first.state.value
                val recreated = PaywallTransactions(m, this)
                kotlinx.coroutines.yield()
                assertEquals("no SDK resubmission on recreation", 1, pending.size)

                holdAndReopen()
                pending[0](false, PaywallNotice("old SDK error"))
                settle()
                assertSame("no writes to the disposed instance", disposedState, first.state.value)
                assertNull(recreated.state.value.notice)
                assertFalse(recreated.state.value.showNotice)

                recreated.submit { pending += it }
                while (pending.size < 2) kotlinx.coroutines.yield()
                holdAndReopen()
                pending[1](false, PaywallNotice("retired SDK error"))
                settle()
                assertFalse("progress ends on the mounted instance", recreated.state.value.isPurchasing)
                assertNull(recreated.state.value.notice)
                assertFalse(recreated.state.value.showNotice)

                recreated.submit { pending += it }
                while (pending.size < 3) kotlinx.coroutines.yield()
                pending[2](false, PaywallNotice("current SDK error"))
                settle()
                assertEquals(PaywallNotice("current SDK error"), recreated.state.value.notice)
                assertTrue(recreated.state.value.showNotice)
            } finally {
                screenJob.cancel()
            }
        }
    }

    @Test fun aRequestCapturedBeforeAHoldSubmitsNothing() = runBlocking {
        var starts = 0
        withManager { m, settle ->
            m.startRevenueCatSession("A")
            settle()
            val request = checkNotNull(m.transactionRequest())
            checkNotNull(gate.hold(a))
            assertNull(m.submitTransaction(request) { starts++ })
            assertNull("no request while held", m.transactionRequest())
        }
        assertEquals(0, starts)
    }

    /**
     * RC acceptance scope r2, scene 2: two of A's transaction results (a success and an error) and A's login are in
     * flight, a deletion holds A, Firebase moves to B, and A's old results are delivered before the manager has heard
     * of B. While A is held, the old transaction results only end their own progress and B's notice starts no SDK work.
     * Fresh B work after reopening exercises the same observation points. A Paywall success with an active entitlement
     * requests a probe. The Root's automatic dismissal for subscription success requires a server-confirmed grant.
     */
    @Test fun anOldResultDeliveredAfterAHeldSwitchToBIsConsumedNowhereUntilTheGateReopens() = runBlocking {
        val probes = mutableListOf<AuthIdentityFence?>()
        val posts = mutableListOf<AuthIdentityFence>()
        val registration = PushRegistrationCoordinator(
            ledger = object : PushRegistrationLedger {
                override suspend fun entries() = emptyList<PushLedgerEntry>()
                override suspend fun recordMayExist(uid: String, token: String) =
                    PushLedgerEntry(1L, uid, token, PushRegistrationState.MAY_EXIST)
                override suspend fun markOwed(uid: String): List<PushLedgerEntry> = error("unexpected mark")
                override suspend fun recordOwed(uid: String, token: String): PushLedgerEntry = error("unexpected debt")
                override suspend fun complete(entry: PushLedgerEntry): Boolean = error("unexpected completion")
            },
            server = object : PushDeviceServer {
                override suspend fun session(owner: AuthIdentityFence): PushServerSession = object : PushServerSession {
                    override suspend fun register(token: String): RegisterReply {
                        posts += owner
                        return RegisterReply(RegisterOutcome.REGISTERED)
                    }
                    override suspend fun unregister(token: String): DeleteResult = error("unexpected unregister")
                }
            },
            currentFence = { live },
            eligible = { it == live },
            deviceToken = { "synthetic-fcm-token" },
            clearLegacyLocalState = {}
        )
        port.user = "A"
        withManager(
            rehydratePush = { live?.let { registration.register(it) } },
            localPremiumSignal = { context, _ -> probes += context[DeletionGate.Permit]?.owner }
        ) { m, settle ->
            m.beginAuthSession("A")
            val request = checkNotNull(m.transactionRequest())
            val screenJob = SupervisorJob(currentCoroutineContext()[Job])
            val scope = CoroutineScope(currentCoroutineContext() + screenJob)
            val screen = PaywallTransactions(m, scope)
            val errorScreen = PaywallTransactions(m, scope)
            val premium = mutableListOf<Boolean>()
            val shownErrors = mutableListOf<String>()
            scope.launch(kotlinx.coroutines.Dispatchers.Unconfined) { m.isPremium.collect { premium += it } }
            listOf(screen, errorScreen).forEach { transactions ->
                scope.launch(kotlinx.coroutines.Dispatchers.Unconfined) {
                    transactions.state.collect { state ->
                        state.notice?.let { shownErrors += it.text }
                    }
                }
            }
            var sdkStarts = 0
            suspend fun submitBoth(): Pair<(Boolean, PaywallNotice?) -> Unit, (Boolean, PaywallNotice?) -> Unit> {
                val success = CompletableDeferred<(Boolean, PaywallNotice?) -> Unit>()
                val failure = CompletableDeferred<(Boolean, PaywallNotice?) -> Unit>()
                screen.submit {
                    sdkStarts++
                    success.complete(it)
                }
                errorScreen.submit {
                    sdkStarts++
                    failure.complete(it)
                }
                val callbacks = success.await() to failure.await()
                assertTrue(screen.state.value.isPurchasing)
                assertTrue(errorScreen.state.value.isPurchasing)
                return callbacks
            }
            try {
                val (oldSuccess, oldError) = submitBoth()
                // A write of either user's premium would now be visible.
                port.premium["A"] = true
                port.premium["B"] = true
                port.held = mutableListOf()
                m.startRevenueCatSession("A")
                startedOnly("logIn:A")
                assertEquals(1, checkNotNull(port.held).size)
                val hold = checkNotNull(gate.hold(a))
                live = b
                val baseline = port.calls.size

                oldSuccess(true, PaywallNotice.CONFIRMING)
                oldError(false, PaywallNotice("old A error"))
                port.release()
                settle()
                assertEquals(listOf("A" to true), port.loginResults)
                assertFalse("old success ended its progress", screen.state.value.isPurchasing)
                assertFalse("old error ended its progress", errorScreen.state.value.isPurchasing)
                assertEquals("no premium publication before B's notice", listOf(false), premium)
                assertEquals("B has not started signing in", listOf("logIn:A"), port.calls)

                m.startRevenueCatSession("B")
                checkNotNull(port.listener).invoke()
                assertNull(m.submitTransaction(request) { sdkStarts++ })
                settle()
                assertEquals(DeletionGate.Destination.Held, gate.state.value.destination)
                assertEquals("no B login, no logout, no new SDK call for A while held",
                    emptyList<String>(), port.calls.drop(baseline))
                assertEquals("no new transaction SDK start for A", 2, sdkStarts)
                assertEquals("no premium publication", listOf(false), premium)
                assertTrue("no Paywall success signal requesting a probe", probes.isEmpty())
                assertTrue("no push POST", posts.isEmpty())
                assertTrue("no error shown", shownErrors.isEmpty())
                assertFalse(errorScreen.state.value.showNotice)

                // Positive controls, on the same points, once the hold is cancelled and the gate reopens.
                val approval = checkNotNull(gate.approveCancel("op", hold))
                gate.restored(DeletionSnapshot.Empty)
                check(gate.releaseCancelled(approval))
                m.startRevenueCatSession("B")
                settle()
                assertEquals(listOf("logIn:B"), port.calls.drop(baseline))
                assertEquals("B's own login writes premium", listOf(false, true), premium)
                assertEquals("B's admission sends one POST", listOf(b), posts)
                checkNotNull(port.listener).invoke()
                settle()
                assertEquals("the signal re-queries the current session only", listOf("logIn:B", "premium:B"),
                    port.calls.drop(baseline))
                val (currentSuccess, currentError) = submitBoth()
                assertEquals("valid transactions reach the SDK", 4, sdkStarts)
                currentSuccess(true, PaywallNotice.CONFIRMING)
                settle()
                assertEquals("the current success requests a probe for B", listOf(b), probes)
                currentError(false, PaywallNotice("current error"))
                settle()
                assertEquals(listOf(PaywallNotice.CONFIRMING.text, "current error"), shownErrors)
                assertTrue(errorScreen.state.value.showNotice)
                live = null
                m.onAuthSignedOut()
                m.endRevenueCatSession()
                settle()
                assertEquals("a real sign-out still logs out", 1, port.calls.count { it == "logOut" })
            } finally {
                if (port.held != null) port.release()
                screenJob.cancel()
            }
        }
    }
}
