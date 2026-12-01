package com.jay.fxi.data.entitlements

import com.jay.fxi.data.auth.AccessOrderSequence
import com.jay.fxi.data.auth.AuthIdentity
import com.jay.fxi.data.auth.AuthIdentityFence
import com.jay.fxi.data.auth.AuthTokenProvider
import com.jay.fxi.data.auth.AuthTokenSource
import kotlin.coroutines.EmptyCoroutineContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * S10-6 ②-A (Sol r4/r5, contract amendment r3 §D): a propagation probe signalled for a transaction's binding starts no
 * query and sends nothing once that binding is no longer current — checked when the scheduled probe is consumed and before
 * every later tick — while a probe for a current binding does both. Counted where the coordinator starts a query
 * ([PremiumAccessCoordinator.onQueryStartedForTest]) and where the entitlements request is sent ([EntitlementsSource.fetch]).
 */
@OptIn(ExperimentalCoroutinesApi::class)
class PremiumProbeBindingTest {
    private class Fixture(testScope: TestScope) {
        val processJob = SupervisorJob()
        private val scope = CoroutineScope(processJob + StandardTestDispatcher(testScope.testScheduler))
        private val identity = AuthIdentity(OWNER, 3L)
        /** Not premium, so a running probe keeps ticking across its window. */
        var outcome: EntitlementsOutcome = EntitlementsOutcome.StableInactive(krxVisible = false)
        var sends = 0
        var starts = 0
        private val orders = AccessOrderSequence()
        private val tokens = AuthTokenProvider(object : AuthTokenSource {
            override fun currentIdentity() = identity
            override suspend fun fetchToken(identity: AuthIdentity, forceRefresh: Boolean): String = error("unused")
        }, scope, orders)
        private val source = object : EntitlementsSource {
            override suspend fun currentIdentity(): EntitlementsIdentity = EntitlementsIdentity(identity.uid, identity.authGeneration)
            override suspend fun fetch(freshPremium: Boolean): EntitlementsResult {
                // Only the probe's premium-forcing requests: scheduled re-checks are not counted.
                if (freshPremium) sends++
                return EntitlementsResult.Answered(currentIdentity(), outcome)
            }
        }
        val coordinator = PremiumAccessCoordinator(
            source = source,
            store = MemoryStore(),
            userPurger = UserScopePurger { PurgeResult.Completed },
            capabilityPurger = CapabilityScopePurger { PurgeResult.Completed },
            scope = scope,
            clock = { testScope.testScheduler.currentTime },
            liveFence = tokens::currentIdentityFence,
            orders = orders
        ).also { it.onQueryStartedForTest = { _, _, _, intent, _ -> if (intent == RefreshIntent.FORCE_PREMIUM) starts++ } }

        suspend fun bind() {
            coordinator.onIdentityChanged(AuthIdentityFence(identity.uid, identity.authGeneration))
        }
    }

    private class MemoryStore : AccessEpochStore {
        private var record = AccessEpochRecord()
        private var nextId = 0
        private val ids = EpochIdGenerator { "epoch-${nextId++}" }
        override suspend fun load(): AccessEpochRecord = record
        override suspend fun bindOwner(uid: String) = AccessEpochTransitions.bindOwner(record, uid, ids).also { record = it }
        override suspend fun signOut() = AccessEpochTransitions.signOut(record, ids).also { record = it }
        override suspend fun retireUnverifiedStart() = AccessEpochTransitions.retireUnverifiedStart(record, ids).also { record = it }
        override suspend fun beginRotation(rotateUser: Boolean, rotateKrx: Boolean) =
            AccessEpochTransitions.rotate(record, rotateUser, rotateKrx, ids).also { record = it }
        override suspend fun completePurges(completed: Collection<PendingPurge>) =
            AccessEpochTransitions.completePurges(record, completed).also { record = it }
        override suspend fun journalRetired(obligation: LossObligation) =
            AccessEpochTransitions.journalRetired(record, obligation).also { record = it }
        override suspend fun markMayContainData(premium: Boolean, krx: Boolean) =
            AccessEpochTransitions.markMayContainData(record, premium, krx).also { record = it }
        override suspend fun beginSignOut(uid: String) = AccessEpochTransitions.beginSignOut(record, uid).also { record = it }
    }

    @Test fun aProbeWhoseBindingEndedBeforeItWasConsumedStartsAndSendsNothing() = runTest {
        val f = Fixture(this)
        f.bind()
        testScheduler.runCurrent()
        val starts = f.starts
        val sends = f.sends
        var current = true
        f.coordinator.onLocalPremiumSignal(EmptyCoroutineContext) { current }
        // Scheduled, not yet consumed: the binding ends now (a deletion hold and its reopen, the same uid).
        current = false
        testScheduler.advanceTimeBy(60_000L)
        testScheduler.runCurrent()
        assertEquals("no query starts for the retired binding", starts, f.starts)
        assertEquals("nothing is sent", sends, f.sends)

        // Positive control on the same path: a current binding's probe starts and sends.
        f.coordinator.onLocalPremiumSignal(EmptyCoroutineContext) { true }
        testScheduler.advanceTimeBy(60_000L)
        testScheduler.runCurrent()
        assertTrue("the current binding's probe starts queries", f.starts > starts)
        assertEquals("each one sent", f.starts - starts, f.sends - sends)
        f.processJob.cancel()
    }

    @Test fun aRunningProbeStopsAtTheNextTickOnceItsBindingEnds() = runTest {
        val f = Fixture(this)
        f.bind()
        testScheduler.runCurrent()
        var current = true
        f.coordinator.onLocalPremiumSignal(EmptyCoroutineContext) { current }
        // Until the probe's first query has started and been sent: the window is then really running.
        var waited = 0L
        while (f.starts == 0 && waited < 60_000L) {
            testScheduler.advanceTimeBy(100L)
            testScheduler.runCurrent()
            waited += 100L
        }
        check(f.starts == 1 && f.sends == 1) { "premise: one probe query running, got ${f.starts}/${f.sends}" }
        val startsAfterFirstTick = f.starts
        val sendsAfterFirstTick = f.sends
        current = false
        testScheduler.advanceTimeBy(60_000L)
        testScheduler.runCurrent()
        assertEquals("no later tick queries", startsAfterFirstTick, f.starts)
        assertEquals(sendsAfterFirstTick, f.sends)
        f.processJob.cancel()
    }

    private companion object {
        const val OWNER = "probe-owner"
    }
}
