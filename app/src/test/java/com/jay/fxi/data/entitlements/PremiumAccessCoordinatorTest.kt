package com.jay.fxi.data.entitlements

import com.jay.fxi.BuildConfig
import com.jay.fxi.data.auth.AccessOrderSequence
import com.jay.fxi.data.auth.AuthIdentityFence
import com.jay.fxi.data.remote.TopicGrantToken
import com.jay.fxi.domain.model.TopicRejectionReason
import com.jay.fxi.data.entitlements.control.ControlStoreTestStorage
import com.jay.fxi.data.entitlements.purge.PurgeSettlementRunner
import com.jay.fxi.data.entitlements.purge.PurgeSettlementEngine
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.rules.TemporaryFolder
import kotlin.coroutines.EmptyCoroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import kotlinx.coroutines.launch
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Coordinator behaviour the pure reducer cannot cover: the three staleness fences, the order of
 * persistence versus publication, sign-out teardown, the owner-bound escalation latch, and
 * per-entry journal completion.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class PremiumAccessCoordinatorTest {

    @get:Rule val folder = TemporaryFolder()
    private val processJob = SupervisorJob()
    private suspend fun <R> disk(name: String, body: suspend (ControlStoreTestStorage) -> R): R {
        val r = ControlStoreTestStorage(File(folder.root, "$name.preferences_pb"))
        try { return body(r) } finally { r.close() }
    }

    /** In-memory store built on the production transitions so the fake cannot drift. */
    private class FakeStore(private val ids: EpochIdGenerator) : AccessEpochStore {
        var record = AccessEpochRecord()
        var failNextRotation = false
        var failNextLoad = false

        /** Parks the next load so a test can hold the coordinator's lock from the outside. */
        var blockNextLoadOn: CompletableDeferred<Unit>? = null

        /** Parks the teardown/bind writes, to observe what a reader sees while they are running. */
        var blockNextSignOutOn: CompletableDeferred<Unit>? = null
        var blockNextBindOn: CompletableDeferred<Unit>? = null

        var loads = 0
        var rotations = 0

        override suspend fun load(): AccessEpochRecord {
            loads += 1
            if (failNextLoad) {
                failNextLoad = false
                throw java.io.IOException("simulated read failure")
            }
            blockNextLoadOn?.let { gate ->
                blockNextLoadOn = null
                gate.await()
            }
            return record
        }
        override suspend fun bindOwner(uid: String): AccessEpochRecord {
            blockNextBindOn?.let { gate -> blockNextBindOn = null; gate.await() }
            return AccessEpochTransitions.bindOwner(record, uid, ids).also { record = it }
        }
        override suspend fun signOut(): AccessEpochRecord {
            blockNextSignOutOn?.let { gate -> blockNextSignOutOn = null; gate.await() }
            return AccessEpochTransitions.signOut(record, ids).also { record = it }
        }
        override suspend fun retireUnverifiedStart(): AccessEpochRecord =
            AccessEpochTransitions.retireUnverifiedStart(record, ids).also { record = it }
        override suspend fun beginRotation(rotateUser: Boolean, rotateKrx: Boolean): AccessEpochRecord {
            if (failNextRotation) throw java.io.IOException("simulated persistence failure")
            rotations += 1
            return AccessEpochTransitions.rotate(record, rotateUser, rotateKrx, ids).also { record = it }
        }
        override suspend fun completePurges(completed: Collection<PendingPurge>) =
            AccessEpochTransitions.completePurges(record, completed).also { record = it }
        override suspend fun journalRetired(obligation: LossObligation) =
            AccessEpochTransitions.journalRetired(record, obligation).also { record = it }
        override suspend fun markMayContainData(premium: Boolean, krx: Boolean) =
            AccessEpochTransitions.markMayContainData(record, premium, krx).also { record = it }

        override suspend fun beginSignOut(uid: String) =
            AccessEpochTransitions.beginSignOut(record, uid).also { record = it }
    }

    private class RecordingPurger(var result: PurgeResult) : UserScopePurger, CapabilityScopePurger {
        val calls = mutableListOf<PurgeNamespace>()
        override suspend fun purgeUserScope(namespace: PurgeNamespace) = result.also { calls += namespace }
        override suspend fun purgeCapabilityScope(namespace: PurgeNamespace) = result.also { calls += namespace }
    }

    private class FakeSource(
        var identity: EntitlementsIdentity? = EntitlementsIdentity(OWNER, 1L),
        val onFetch: suspend (Boolean) -> EntitlementsResult
    ) : EntitlementsSource {
        /** Parks the identity read, so a test can land a sign-out inside that window. */
        var identityGate: CompletableDeferred<Unit>? = null

        /** Thrown by the next identity read. The production source never throws but cancellation; a fake can. */
        var identityFailure: Throwable? = null

        override suspend fun fetch(freshPremium: Boolean) = onFetch(freshPremium)
        override suspend fun fetchAs(owner: AuthIdentityFence, freshPremium: Boolean): EntitlementsResult {
            if (identity != EntitlementsIdentity(owner.uid, owner.authGeneration)) throw CancellationException("the session moved")
            return onFetch(freshPremium)
        }
        override suspend fun currentIdentity(): EntitlementsIdentity? {
            // Snapshot *then* park. The race being modelled is a read that was live when it
            // happened and stale by the time the caller acts on it — parking before the read
            // would just return the new value and reproduce nothing.
            identityFailure?.let { failure -> identityFailure = null; throw failure }
            val snapshot = identity
            identityGate?.let { gate -> identityGate = null; gate.await() }
            return snapshot
        }
    }

    private fun answer(
        outcome: EntitlementsOutcome,
        uid: String = OWNER,
        generation: Long = 1L
    ): EntitlementsResult =
        EntitlementsResult.Answered(EntitlementsIdentity(uid, generation), outcome)

    private fun TestScope.build(
        store: FakeStore,
        source: EntitlementsSource,
        purger: RecordingPurger = RecordingPurger(PurgeResult.Completed),
        /** The live auth fence the coordinator reads. Signed out unless a test says otherwise. */
        live: () -> AuthIdentityFence? = { null },
        beforeRejectionRecheckArmed: suspend () -> Unit = {},
        orders: AccessOrderSequence = AccessOrderSequence(),
        jitter: ProbeJitter = ProbeJitter.None
    ) = PremiumAccessCoordinator(
        source = source,
        store = store,
        userPurger = purger,
        capabilityPurger = purger,
        scope = CoroutineScope(processJob + StandardTestDispatcher(testScheduler)),
        clock = { testScheduler.currentTime },
        // Exact nominal delays. Production spreads them; a test that cannot pin the spread
        // cannot assert when a tick fired.
        jitter = jitter,
        liveFence = live,
        beforeRejectionRecheckArmed = beforeRejectionRecheckArmed,
        orders = orders
    )

    private fun ids(): EpochIdGenerator {
        var n = 0
        return EpochIdGenerator { "epoch-${n++}" }
    }

    // --- staleness fences ------------------------------------------------------------------------

    @Test
    fun staleNamespaceResponse_cannotReopenARejection() = runTest {
        val store = FakeStore(ids())
        val release = CompletableDeferred<Unit>()
        var calls = 0
        val source = FakeSource {
            calls += 1
            if (calls > 1) release.await()
            answer(EntitlementsOutcome.StableActive(krxVisible = false))
        }
        val coordinator = build(store, source)
        coordinator.onIdentityChanged(ownerFence(OWNER))
        coordinator.refresh(RefreshIntent.FORCE_PREMIUM)
        advanceUntilIdle()
        assertEquals(PremiumAccessState.PremiumConfirmed, coordinator.state.value.state)
        val grant = coordinator.issuedGrant()

        val inFlight = async { coordinator.refresh(RefreshIntent.FORCE_PREMIUM) }
        runCurrent()
        val fenceBefore = store.record.fence()

        coordinator.onTopicRejected(grant, PREMIUM_REFUSAL)
        runCurrent()
        assertEquals(PremiumAccessState.Rejected, coordinator.state.value.state)
        assertNotEquals("a grant rejection must rotate", fenceBefore, store.record.fence())

        release.complete(Unit)
        inFlight.await()
        advanceUntilIdle()

        assertEquals(PremiumAccessState.Rejected, coordinator.state.value.state)
        processJob.cancel()
    }

    /**
     * Regression: an authoritative loss while nothing was granted rotates no epoch, so the
     * namespace fence still matches. Only a decision generation catches this.
     *
     * Driven by a stable `premium_active=false` answer. A topic refusal used to stand in for it,
     * but a refusal now needs an issued grant, and there is none while nothing is granted.
     */
    @Test
    fun anAuthoritativeLossWithoutAGrant_stillInvalidatesAnInFlightActive() = runTest {
        val store = FakeStore(ids())
        val release = CompletableDeferred<Unit>()
        var calls = 0
        val source = FakeSource {
            calls += 1
            if (calls == 1) {
                release.await()
                answer(EntitlementsOutcome.StableActive(krxVisible = false))
            } else {
                answer(EntitlementsOutcome.StableInactive(krxVisible = false))
            }
        }
        val coordinator = build(store, source)
        coordinator.onIdentityChanged(ownerFence(OWNER))

        val inFlight = async { coordinator.refresh(RefreshIntent.FORCE_PREMIUM) }
        runCurrent()
        val fenceBefore = store.record.fence()

        coordinator.refresh(RefreshIntent.FORCE_ENTITLEMENTS)
        runCurrent()
        assertEquals(PremiumAccessState.FreeConfirmed, coordinator.state.value.state)
        assertEquals("nothing was protected, so nothing rotated", fenceBefore, store.record.fence())

        release.complete(Unit)
        inFlight.await()
        advanceUntilIdle()

        assertEquals(
            "an ACTIVE that left before the loss must not grant",
            PremiumAccessState.FreeConfirmed,
            coordinator.state.value.state
        )
        assertEquals(fenceBefore, store.record.fence())
        processJob.cancel()
    }

    /** Regression: the transport captures its own credential, so the answer may be another user's. */
    @Test
    fun answerFetchedAsAnotherUser_isDropped() = runTest {
        val store = FakeStore(ids())
        val source = FakeSource {
            answer(EntitlementsOutcome.StableActive(krxVisible = true), uid = "user-b")
        }
        val coordinator = build(store, source)
        coordinator.onIdentityChanged(ownerFence(OWNER))

        coordinator.refresh(RefreshIntent.FORCE_PREMIUM)
        advanceUntilIdle()

        assertEquals(
            "user-b's entitlement must not grant user-a",
            PremiumAccessState.NoGrant,
            coordinator.state.value.state
        )
        processJob.cancel()
    }

    @Test
    fun currentNamespaceResponse_isApplied() = runTest {
        val store = FakeStore(ids())
        val coordinator = build(store, FakeSource { answer(EntitlementsOutcome.StableActive(krxVisible = true)) })
        coordinator.onIdentityChanged(ownerFence(OWNER))

        coordinator.refresh(RefreshIntent.FORCE_PREMIUM)
        advanceUntilIdle()

        assertEquals(PremiumAccessState.PremiumConfirmed, coordinator.state.value.state)
        assertEquals(KrxCapabilityState.VISIBLE, coordinator.krx.value)
        processJob.cancel()
    }

    /**
     * Slice 7a: KRX used to be hidden only after the disk work of an identity transition. A read or
     * write that failed there left the previous session's VISIBLE standing while the premium state
     * had already dropped to NoGrant — the capability outliving the grant it belongs to.
     */
    @Test
    fun anIdentityChangeWhoseDiskWorkFails_stillHidesKrxFirst() = runTest {
        val store = FakeStore(ids())
        val coordinator = build(store, FakeSource { answer(EntitlementsOutcome.StableActive(krxVisible = true)) })
        coordinator.onIdentityChanged(ownerFence(OWNER))
        coordinator.refresh(RefreshIntent.FORCE_PREMIUM)
        advanceUntilIdle()
        assertEquals(KrxCapabilityState.VISIBLE, coordinator.krx.value)

        store.failNextLoad = true
        // Slice 7b took the propagation over: with no attempt open the failure is held, not thrown.
        // What this test is about is unchanged — nothing readable survives it either way.
        coordinator.onIdentityChanged(ownerFence("user-b")).heldByPersistence("신원 전환의 디스크 실패")

        assertEquals(KrxCapabilityState.HIDDEN, coordinator.krx.value)
        assertEquals(PremiumAccessState.NoGrant, coordinator.state.value.state)
        processJob.cancel()
    }

    @Test
    fun aSignOutWhoseDiskWorkFails_stillHidesKrxFirst() = runTest {
        val store = FakeStore(ids())
        val coordinator = build(store, FakeSource { answer(EntitlementsOutcome.StableActive(krxVisible = true)) })
        coordinator.onIdentityChanged(ownerFence(OWNER))
        coordinator.refresh(RefreshIntent.FORCE_PREMIUM)
        advanceUntilIdle()
        assertEquals(KrxCapabilityState.VISIBLE, coordinator.krx.value)

        store.failNextLoad = true
        coordinator.onSignedOut(ownerFence(OWNER)).heldByPersistence("로그아웃의 디스크 실패")

        assertEquals(KrxCapabilityState.HIDDEN, coordinator.krx.value)
        assertEquals(PremiumAccessState.NoGrant, coordinator.state.value.state)
        processJob.cancel()
    }

    /**
     * The timing, not just the outcome: KRX is hidden *before* the first suspension, so it is
     * already hidden while the disk work is still parked. An implementation that hid it from a
     * failure path instead would pass the two tests above and fail this one.
     */
    @Test
    fun anIdentityChange_hidesKrxBeforeItsDiskWorkEvenStarts() = runTest {
        val store = FakeStore(ids())
        val coordinator = build(store, FakeSource { answer(EntitlementsOutcome.StableActive(krxVisible = true)) })
        coordinator.onIdentityChanged(ownerFence(OWNER))
        coordinator.refresh(RefreshIntent.FORCE_PREMIUM)
        advanceUntilIdle()
        assertEquals(KrxCapabilityState.VISIBLE, coordinator.krx.value)

        val parked = CompletableDeferred<Unit>()
        store.blockNextLoadOn = parked
        val binding = async { coordinator.onIdentityChanged(ownerFence("user-b")) }
        runCurrent()

        assertEquals("디스크 작업이 아직 도는 중인데 KRX 가 보였다", KrxCapabilityState.HIDDEN, coordinator.krx.value)
        assertEquals(PremiumAccessState.NoGrant, coordinator.state.value.state)

        parked.complete(Unit)
        binding.await()
        assertEquals(KrxCapabilityState.HIDDEN, coordinator.krx.value)
        processJob.cancel()
    }

    @Test
    fun aSignOut_hidesKrxBeforeItsDiskWorkEvenStarts() = runTest {
        val store = FakeStore(ids())
        val coordinator = build(store, FakeSource { answer(EntitlementsOutcome.StableActive(krxVisible = true)) })
        coordinator.onIdentityChanged(ownerFence(OWNER))
        coordinator.refresh(RefreshIntent.FORCE_PREMIUM)
        advanceUntilIdle()
        assertEquals(KrxCapabilityState.VISIBLE, coordinator.krx.value)

        val parked = CompletableDeferred<Unit>()
        store.blockNextLoadOn = parked
        val ending = async { coordinator.onSignedOut(ownerFence(OWNER)) }
        runCurrent()

        assertEquals("해제의 디스크 작업 중에 KRX 가 보였다", KrxCapabilityState.HIDDEN, coordinator.krx.value)

        parked.complete(Unit)
        ending.await()
        assertEquals(KrxCapabilityState.HIDDEN, coordinator.krx.value)
        processJob.cancel()
    }

    /**
     * Regression: the answer carried an auth generation that nothing checked, so a reply from a
     * session the transport had already superseded still granted.
     */
    @Test
    fun anAnswerFromASupersededAuthSession_isDropped() = runTest {
        val store = FakeStore(ids())
        val release = CompletableDeferred<Unit>()
        val source = FakeSource {
            release.await()
            answer(EntitlementsOutcome.StableActive(krxVisible = false), generation = 1L)
        }
        val coordinator = build(store, source)
        coordinator.onIdentityChanged(ownerFence(OWNER))

        val inFlight = async { coordinator.refresh(RefreshIntent.FORCE_PREMIUM) }
        runCurrent()
        // Same uid, new session: a token re-issue the transport already treats as authoritative.
        source.identity = EntitlementsIdentity(OWNER, 2L)

        release.complete(Unit)
        inFlight.await()
        advanceUntilIdle()

        assertEquals(PremiumAccessState.NoGrant, coordinator.state.value.state)
        processJob.cancel()
    }

    /**
     * Regression: the auth-session fence dropped the answer whenever the live identity did not
     * match — including when the transport simply had no credential to report. A *different*
     * session is owned by whatever established it, but an unavailable one supersedes nothing, so
     * that drop left nobody to re-check and stranded the caller.
     */
    @Test
    fun anAnswerTheTransportCannotConfirm_isHeldBackButRetried() = runTest {
        val store = FakeStore(ids())
        var calls = 0
        val source = FakeSource(identity = null) {
            calls += 1
            answer(EntitlementsOutcome.StableActive(krxVisible = false))
        }
        val coordinator = build(store, source)
        coordinator.onIdentityChanged(ownerFence(OWNER))

        coordinator.refresh(RefreshIntent.FORCE_PREMIUM)
        runCurrent()
        assertEquals(
            "an answer no live session confirms must not grant",
            PremiumAccessState.NoGrant,
            coordinator.state.value.state
        )

        // The credential comes back. The re-check that was armed must pick the grant up.
        source.identity = EntitlementsIdentity(OWNER, 1L)
        advanceUntilIdle()

        assertTrue("no re-check was armed for an unconfirmable session", calls >= 2)
        assertEquals(PremiumAccessState.PremiumConfirmed, coordinator.state.value.state)
        processJob.cancel()
    }

    /**
     * Regression: holding an answer back also discarded the retry floor that answer carried.
     * Declining to apply a decision is not the same as ignoring the rate limit stated with it.
     */
    @Test
    fun anUnconfirmableAnswer_keepsTheRetryFloorItCarried() = runTest {
        val store = FakeStore(ids())
        val queriedAt = mutableListOf<Long>()
        val source = FakeSource(identity = null) {
            queriedAt += testScheduler.currentTime
            answer(EntitlementsOutcome.Pending(krxVisible = false, retryAfterSeconds = 60))
        }
        val coordinator = build(store, source)
        coordinator.onIdentityChanged(ownerFence(OWNER))

        coordinator.refresh(RefreshIntent.FORCE_PREMIUM)
        testScheduler.advanceTimeBy(59_000)
        testScheduler.runCurrent()
        assertEquals("the server asked for 60 s before the next query", listOf(0L), queriedAt)

        testScheduler.advanceTimeBy(1_000)
        testScheduler.runCurrent()
        assertEquals("the retry was dropped rather than deferred", listOf(0L, 60_000L), queriedAt)
        processJob.cancel()
    }

    /**
     * Regression: the latch release waited on the coordinator mutex, and a cancelled coroutine
     * cannot wait on anything. Whenever something else held the lock at cancellation time the
     * token outlived its own request and no later escalation could start.
     */
    @Test
    fun aCancelledQuery_stillReleasesItsEscalationLatch() = runTest {
        val store = FakeStore(ids())
        val started = CompletableDeferred<Unit>()
        var calls = 0
        val source = FakeSource {
            calls += 1
            if (calls == 1) {
                started.complete(Unit)
                CompletableDeferred<Unit>().await()
            }
            answer(EntitlementsOutcome.StableActive(krxVisible = false))
        }
        val coordinator = build(store, source)
        coordinator.onIdentityChanged(ownerFence(OWNER))

        val cancelled = async { coordinator.refresh(RefreshIntent.FORCE_PREMIUM) }
        runCurrent()
        assertTrue("the first query never started", started.isCompleted)

        // Something else is inside the coordinator lock when the cancellation lands.
        val gate = CompletableDeferred<Unit>()
        store.blockNextLoadOn = gate
        val holder = async { coordinator.resumePendingPurges() }
        runCurrent()

        cancelled.cancel()
        runCurrent()
        gate.complete(Unit)
        holder.await()
        runCurrent()

        coordinator.refresh(RefreshIntent.FORCE_PREMIUM)
        advanceUntilIdle()

        assertEquals("the cancelled request's latch blocked the next escalation", 2, calls)
        assertEquals(PremiumAccessState.PremiumConfirmed, coordinator.state.value.state)
        processJob.cancel()
    }

    /** Regression: a token that could not be acquired escaped classification entirely. */
    @Test
    fun anUnauthenticatedResult_preservesTheGrantAndSchedulesARetry() = runTest {
        val store = FakeStore(ids())
        var calls = 0
        val source = FakeSource {
            calls += 1
            if (calls == 1) {
                answer(EntitlementsOutcome.StableActive(krxVisible = false))
            } else {
                EntitlementsResult.Unauthenticated(
                    EntitlementsOutcome.Indeterminate(IndeterminateReason.TRANSIENT)
                )
            }
        }
        val coordinator = build(store, source)
        coordinator.onIdentityChanged(ownerFence(OWNER))
        coordinator.refresh(RefreshIntent.FORCE_PREMIUM)
        advanceUntilIdle()
        assertEquals(PremiumAccessState.PremiumConfirmed, coordinator.state.value.state)

        coordinator.refresh(RefreshIntent.FORCE_ENTITLEMENTS)
        runCurrent()

        assertEquals(
            "a credential failure must not downgrade a grant",
            PremiumAccessState.PremiumConfirmed,
            coordinator.state.value.state
        )
        assertTrue("no re-check was armed", calls >= 2)
        processJob.cancel()
    }

    /** D12: the re-query after a failure that names no delay waits the injected spread of the backoff, not the nominal. */
    @Test
    fun aRetryWithNoServerDelay_waitsTheSpreadBackoff() = runTest {
        val fetched = mutableListOf<Long>()
        val source = FakeSource {
            fetched += testScheduler.currentTime
            answer(EntitlementsOutcome.Indeterminate(IndeterminateReason.TRANSIENT))
        }
        val coordinator = build(FakeStore(ids()), source, jitter = object : ProbeJitter {
            override fun delayMillisFor(index: Int, nominalMillis: Long) = nominalMillis
            override fun backoffMillisFor(nominalMillis: Long) = nominalMillis + nominalMillis / 5
        })
        try {
            coordinator.onIdentityChanged(ownerFence(OWNER))
            coordinator.refresh(RefreshIntent.FORCE_PREMIUM)
            advanceTimeBy(24_000L)
            runCurrent()
            assertEquals("each wait spread: 5s, 5s and 10s by a fifth more", listOf(0L, 6_000L, 12_000L, 24_000L), fetched)
        } finally {
            processJob.cancel()
        }
    }

    /** S1 (D21, D23): only an answer to this very question, and one that confirms premium, counts as confirmed. */
    @Test
    fun aFreshQuestion_saysWhetherItWasAskedAndConfirmed() = runTest {
        for ((outcome, confirmed) in listOf(
            EntitlementsOutcome.StableActive(krxVisible = false) to true,
            EntitlementsOutcome.StableInactive(krxVisible = false) to false,
            EntitlementsOutcome.Pending(krxVisible = false, retryAfterSeconds = 5) to false,
            EntitlementsOutcome.Indeterminate(IndeterminateReason.UNTYPED_FORBIDDEN) to false
        )) {
            val coordinator = build(FakeStore(ids()), FakeSource { answer(outcome) }, live = { ownerFence(OWNER) })
            coordinator.onIdentityChanged(ownerFence(OWNER))
            val question = coordinator.askPremiumAfresh(ownerFence(OWNER))
            assertEquals("$outcome", confirmed, question.confirmed)
            assertEquals("$outcome", if (confirmed) 1L else 0L, coordinator.premiumConfirmations.value)
            assertEquals("$outcome: nothing else was out", false, question.earlierStillOut)
        }

        val release = CompletableDeferred<Unit>()
        var calls = 0
        val coordinator = build(FakeStore(ids()), FakeSource {
            calls += 1
            release.await()
            answer(EntitlementsOutcome.StableActive(krxVisible = false))
        }, live = { ownerFence(OWNER) })
        coordinator.onIdentityChanged(ownerFence(OWNER))
        val first = async { coordinator.askPremiumAfresh(ownerFence(OWNER)) }
        runCurrent()
        val second = coordinator.askPremiumAfresh(ownerFence(OWNER))
        assertEquals("asked beside the first", 1, calls)
        assertEquals(true, second.earlierStillOut)
        release.complete(Unit)
        assertEquals(true, first.await().confirmed)
        assertEquals("the first one's answer was taken for the second's", false, second.confirmed)
        val another = coordinator.askPremiumAfresh(AuthIdentityFence(OWNER, 2L))
        assertEquals("another session's question went out", 1, calls)
        assertEquals(false to false, another.confirmed to another.earlierStillOut)
        processJob.cancel()
    }

    /** S1 (D21): a question the server's own wait puts off is neither confirmed nor answered by an earlier one. */
    @Test
    fun aFreshQuestionInsideAStatedWait_isPutOff() = runTest {
        var calls = 0
        var next: EntitlementsOutcome = EntitlementsOutcome.Indeterminate(IndeterminateReason.TRANSIENT, retryAfterSeconds = 60)
        val coordinator = build(FakeStore(ids()), FakeSource { calls += 1; answer(next) }, live = { ownerFence(OWNER) })
        coordinator.onIdentityChanged(ownerFence(OWNER))
        coordinator.askPremiumAfresh(ownerFence(OWNER))
        next = EntitlementsOutcome.StableActive(krxVisible = false)

        val heldBack = coordinator.askPremiumAfresh(ownerFence(OWNER))

        assertEquals("sent inside the wait", 1, calls)
        assertEquals(false to false, heldBack.confirmed to heldBack.earlierStillOut)
        assertEquals(0L, coordinator.premiumConfirmations.value)

        advanceTimeBy(60_000L)
        runCurrent()
        assertEquals("the question put off is asked when the wait is over", 2, calls)
        assertEquals("and its answer heard by whoever was put off", 1L, coordinator.premiumConfirmations.value)
        processJob.cancel()
    }

    /**
     * Regression: a purchase arriving during a `Retry-After` wait returned immediately and the
     * retry that eventually ran was still the weaker ordinary mode, so it could not grant.
     */
    @Test
    fun aForcedCallerBlockedByTheFloor_upgradesTheQueuedRetry() = runTest {
        val store = FakeStore(ids())
        val modes = mutableListOf<Boolean>()
        val source = FakeSource { fresh ->
            modes += fresh
            if (modes.size == 1) {
                answer(EntitlementsOutcome.Pending(krxVisible = false, retryAfterSeconds = 60))
            } else {
                answer(EntitlementsOutcome.StableActive(krxVisible = false))
            }
        }
        val coordinator = build(store, source)
        coordinator.onIdentityChanged(ownerFence(OWNER))

        coordinator.refresh(RefreshIntent.IF_STALE)
        runCurrent()
        assertEquals(listOf(false), modes)

        // A purchase lands one second into the 60 s floor.
        coordinator.refresh(RefreshIntent.FORCE_PREMIUM)
        runCurrent()
        assertEquals("the floor must still be honoured", 1, modes.size)

        advanceUntilIdle()

        assertEquals("the retry ran, but not strongly enough to grant", listOf(false, true), modes)
        assertEquals(PremiumAccessState.PremiumConfirmed, coordinator.state.value.state)
        processJob.cancel()
    }

    // --- escalation latch -------------------------------------------------------------------------

    /** Regression: a failure between latching and fetching used to wedge escalation permanently. */
    @Test
    fun escalationLatch_isReleasedWhenTheQueryFails() = runTest {
        val store = FakeStore(ids())
        var calls = 0
        val source = FakeSource {
            calls += 1
            if (calls == 1) throw java.io.IOException("network down")
            answer(EntitlementsOutcome.StableActive(krxVisible = false))
        }
        val coordinator = build(store, source)
        coordinator.onIdentityChanged(ownerFence(OWNER))

        runCatching { coordinator.refresh(RefreshIntent.FORCE_PREMIUM) }
        advanceUntilIdle()

        coordinator.refresh(RefreshIntent.FORCE_PREMIUM)
        advanceUntilIdle()

        assertEquals("the second escalation was suppressed", 2, calls)
        assertEquals(PremiumAccessState.PremiumConfirmed, coordinator.state.value.state)
        processJob.cancel()
    }

    /**
     * Regression: an escalation still running for the previous user used to suppress the new
     * user's first query, leaving them stuck at NoGrant with nothing in flight.
     */
    @Test
    fun escalationLatch_doesNotBlockTheNextUsersFirstQuery() = runTest {
        val store = FakeStore(ids())
        val release = CompletableDeferred<Unit>()
        var calls = 0
        val source = FakeSource {
            calls += 1
            if (calls == 1) release.await()
            answer(EntitlementsOutcome.StableActive(krxVisible = false), uid = "user-b")
        }
        val coordinator = build(store, source)
        coordinator.onIdentityChanged(ownerFence(OWNER))

        val stuck = async { coordinator.refresh(RefreshIntent.FORCE_PREMIUM) }
        runCurrent()

        coordinator.onIdentityChanged(ownerFence("user-b"))
        // The transport is now signed in as user-b, so its answers are attributable to user-b.
        source.identity = EntitlementsIdentity("user-b", 1L)
        coordinator.refresh(RefreshIntent.FORCE_PREMIUM)
        advanceUntilIdle()

        assertEquals("user-b never got to query", 2, calls)
        assertEquals(PremiumAccessState.PremiumConfirmed, coordinator.state.value.state)

        release.complete(Unit)
        stuck.await()
        advanceUntilIdle()
        processJob.cancel()
    }

    /** Regression: an old request's cleanup used to release whatever latch was current. */
    @Test
    fun anOldRequestFinishing_doesNotReleaseTheCurrentRequestsLatch() = runTest {
        val store = FakeStore(ids())
        val gateA = CompletableDeferred<Unit>()
        val gateB = CompletableDeferred<Unit>()
        var calls = 0
        val source = FakeSource {
            calls += 1
            when (calls) {
                1 -> { gateA.await(); answer(EntitlementsOutcome.StableActive(false)) }
                2 -> { gateB.await(); answer(EntitlementsOutcome.StableActive(false), uid = "user-b") }
                else -> answer(EntitlementsOutcome.StableActive(false), uid = "user-b")
            }
        }
        val coordinator = build(store, source)
        coordinator.onIdentityChanged(ownerFence(OWNER))
        val a = async { coordinator.refresh(RefreshIntent.FORCE_PREMIUM) }
        runCurrent()

        coordinator.onIdentityChanged(ownerFence("user-b"))
        val b = async { coordinator.refresh(RefreshIntent.FORCE_PREMIUM) }
        runCurrent()

        // A finishes. Its cleanup must not unlatch B's still-running escalation.
        gateA.complete(Unit)
        a.await()
        runCurrent()

        coordinator.refresh(RefreshIntent.FORCE_PREMIUM)
        runCurrent()
        assertEquals("a third query ran while B's escalation was still in flight", 2, calls)

        gateB.complete(Unit)
        b.await()
        advanceUntilIdle()
        processJob.cancel()
    }

    /**
     * Regression: the generation was bumped from the resulting *state*, so a cached ACTIVE landing
     * on an already-free state counted as a fresh rejection and discarded the real answer.
     */
    @Test
    fun aCachedActive_doesNotInvalidateAnInFlightFreshQuery() = runTest {
        val store = FakeStore(ids())
        val release = CompletableDeferred<Unit>()
        var calls = 0
        val source = FakeSource { fresh ->
            calls += 1
            when {
                calls == 1 -> answer(EntitlementsOutcome.StableInactive(krxVisible = false))
                fresh -> { release.await(); answer(EntitlementsOutcome.StableActive(krxVisible = false)) }
                else -> answer(EntitlementsOutcome.StableActive(krxVisible = false))
            }
        }
        val coordinator = build(store, source)
        coordinator.onIdentityChanged(ownerFence(OWNER))
        coordinator.refresh(RefreshIntent.FORCE_PREMIUM)
        advanceUntilIdle()
        assertEquals(PremiumAccessState.FreeConfirmed, coordinator.state.value.state)

        val fresh = async { coordinator.refresh(RefreshIntent.FORCE_PREMIUM) }
        runCurrent()
        // A separate ordinary query lands a cached ACTIVE: no state change, no new rejection.
        coordinator.refresh(RefreshIntent.FORCE_ENTITLEMENTS)
        runCurrent()

        release.complete(Unit)
        fresh.await()
        advanceUntilIdle()

        assertEquals(
            "the fresh grant was discarded by a bump that no rejection caused",
            PremiumAccessState.PremiumConfirmed,
            coordinator.state.value.state
        )
        processJob.cancel()
    }

    // --- propagation probe ------------------------------------------------------------------------

    /**
     * `ANDROID_V2_PLAN.md` D23 `FreeConfirmed` row lists `[0,2,5,10,20]s`. iOS
     * (`EntitlementsManager.swift`) consumes that list as a **sleep per tick**, so the window is
     * cumulative. Reading it as absolute offsets would finish the whole probe inside 20s.
     */
    @Test
    fun probeTicks_fireAtCumulativeDelays_notAbsoluteOffsets() = runTest {
        val store = FakeStore(ids())
        val firedAt = mutableListOf<Long>()
        val source = FakeSource {
            firedAt += testScheduler.currentTime
            answer(EntitlementsOutcome.StableInactive(krxVisible = false))
        }
        val coordinator = build(store, source)
        coordinator.onIdentityChanged(ownerFence(OWNER))
        advanceUntilIdle()
        firedAt.clear()

        coordinator.onLocalPremiumSignal()
        advanceUntilIdle()

        assertEquals(listOf(0L, 2_000L, 7_000L, 17_000L, 37_000L), firedAt)
        processJob.cancel()
    }

    /**
     * The probe exists *for* the window in which the server still answers free. Stopping on
     * `FreeConfirmed` would end it on the first answer it was written to survive.
     */
    @Test
    fun probe_survivesFreeConfirmed_becauseThatIsThePropagationWindow() = runTest {
        val store = FakeStore(ids())
        var calls = 0
        val source = FakeSource {
            calls += 1
            answer(EntitlementsOutcome.StableInactive(krxVisible = false))
        }
        val coordinator = build(store, source)
        coordinator.onIdentityChanged(ownerFence(OWNER))
        advanceUntilIdle()
        calls = 0

        coordinator.onLocalPremiumSignal()
        advanceUntilIdle()

        assertEquals("the probe stopped inside its own window", 5, calls)
        assertEquals(PremiumAccessState.FreeConfirmed, coordinator.state.value.state)
        processJob.cancel()
    }

    @Test
    fun probe_stopsOnceThePurchaseIsConfirmed() = runTest {
        val store = FakeStore(ids())
        var calls = 0
        val source = FakeSource {
            calls += 1
            if (calls >= 2) answer(EntitlementsOutcome.StableActive(krxVisible = false))
            else answer(EntitlementsOutcome.StableInactive(krxVisible = false))
        }
        val coordinator = build(store, source)
        coordinator.onIdentityChanged(ownerFence(OWNER))
        advanceUntilIdle()
        calls = 0

        coordinator.onLocalPremiumSignal()
        advanceUntilIdle()

        assertEquals("the goal was reached; later ticks must not re-query", 2, calls)
        assertEquals(PremiumAccessState.PremiumConfirmed, coordinator.state.value.state)
        processJob.cancel()
    }

    @Test
    fun probe_stopsOnAnAuthoritativeRejection() = runTest {
        val store = FakeStore(ids())
        var calls = 0
        val source = FakeSource {
            calls += 1
            answer(EntitlementsOutcome.PremiumRequired)
        }
        val coordinator = build(store, source)
        coordinator.onIdentityChanged(ownerFence(OWNER))
        advanceUntilIdle()
        calls = 0

        coordinator.onLocalPremiumSignal()
        advanceUntilIdle()

        assertEquals("a local true must not keep re-asking past a typed rejection", 1, calls)
        assertEquals(PremiumAccessState.Rejected, coordinator.state.value.state)
        processJob.cancel()
    }

    /**
     * Regression guard for the one line that must never change: the probe calls `refresh` with the
     * default CALLER origin. SCHEDULED returns true unconditionally in `shouldQuery`, so the probe
     * would walk straight past a server `Retry-After`.
     */
    @Test
    fun probeTick_respectsAServerRetryAfterFloor() = runTest {
        val store = FakeStore(ids())
        val firedAt = mutableListOf<Long>()
        val source = FakeSource {
            firedAt += testScheduler.currentTime
            answer(EntitlementsOutcome.Pending(krxVisible = false, retryAfterSeconds = 30))
        }
        val coordinator = build(store, source)
        coordinator.onIdentityChanged(ownerFence(OWNER))
        advanceUntilIdle()

        coordinator.onLocalPremiumSignal()
        testScheduler.advanceTimeBy(20_000)
        testScheduler.runCurrent()

        // One query at t=0 sets a 30s floor; the 2s and 7s and 17s ticks are all inside it.
        assertEquals(listOf(0L), firedAt)
        processJob.cancel()
    }

    @Test
    fun aBoundProbeBlockedByRetryAfter_doesNotLeaveAPremiumRetry() = runTest {
        try {
            for (retireBinding in listOf(true, false)) {
                val store = FakeStore(ids())
                val fence = ownerFence(OWNER)
                val starts = mutableListOf<Pair<Long, QueryOrigin>>()
                val sends = mutableListOf<Long>()
                var ordinarySends = 0
                // The first answer's live identity lookup is unavailable. Its Retry-After
                // leaves an ordinary demand at the strength of the original IF_STALE query.
                val source = FakeSource(identity = null) { fresh ->
                    if (fresh) {
                        sends += testScheduler.currentTime
                        answer(EntitlementsOutcome.StableActive(krxVisible = false))
                    } else if (++ordinarySends == 1) {
                        answer(EntitlementsOutcome.Indeterminate(IndeterminateReason.TRANSIENT, retryAfterSeconds = 30L))
                    } else {
                        answer(EntitlementsOutcome.StableInactive(krxVisible = false))
                    }
                }
                var nextTickAt: Long? = null
                val coordinator = build(
                    store,
                    source,
                    live = { fence },
                    jitter = ProbeJitter { index, nominal ->
                        if (index == 1) nextTickAt = testScheduler.currentTime + nominal
                        nominal
                    }
                )
                coordinator.onQueryStartedForTest = { _, at, origin, intent, _ ->
                    if (intent == RefreshIntent.FORCE_PREMIUM) starts += at to origin
                }
                coordinator.onIdentityChanged(fence)
                coordinator.refresh(RefreshIntent.IF_STALE)
                assertEquals(RefreshIntent.IF_STALE, coordinator.recheckDiagnostics().owedIntent)
                source.identity = EntitlementsIdentity(OWNER, 1L)

                advanceTimeBy(29_000L)
                runCurrent()
                assertEquals(1, ordinarySends)
                var current = true
                val secondTickAt = testScheduler.currentTime + 2_000L
                coordinator.onLocalPremiumSignal(EmptyCoroutineContext) { current }
                runCurrent()
                assertEquals("the first tick was consumed inside the floor", secondTickAt, nextTickAt)
                assertEquals("FORCE_PREMIUM starts inside the floor", 0, starts.size)
                assertEquals("FORCE_PREMIUM sends inside the floor", 0, sends.size)

                if (retireBinding) current = false
                advanceTimeBy(2_000L)
                runCurrent()

                val expected = if (retireBinding) emptyList() else listOf(secondTickAt)
                assertEquals("FORCE_PREMIUM starts after the floor", expected.map { it to QueryOrigin.CALLER }, starts)
                assertEquals("FORCE_PREMIUM sends after the floor", expected, sends)
                assertEquals("the ordinary retry still ran", 2, ordinarySends)
                advanceUntilIdle()
                assertEquals("no later old-signal starts", expected.size, starts.size)
                assertEquals("no later old-signal sends", expected.size, sends.size)
            }
        } finally {
            processJob.cancel()
        }
    }

    @Test
    fun aProbeLossHeldByAFailedRead_appliesOnlyWhileItsBindingIsCurrent() = runTest {
        try {
            for (retireBinding in listOf(true, false)) {
                val store = FakeStore(ids())
                val fence = ownerFence(OWNER)
                val recoverRead = CompletableDeferred<Unit>()
                var sends = 0
                val source = FakeSource { fresh ->
                    assertTrue("the loss came from a probe query", fresh)
                    sends += 1
                    store.failNextLoad = true
                    store.blockNextLoadOn = recoverRead
                    answer(EntitlementsOutcome.PremiumRequired)
                }
                val coordinator = build(store, source, live = { fence })
                coordinator.onIdentityChanged(fence)
                // Give the loss an epoch to retire while leaving the probe eligible to run.
                store.markMayContainData(premium = true, krx = false)
                val before = store.record.fence()
                val stateBefore = coordinator.state.value
                val generationBefore = coordinator.accessSnapshot.facts.decisionGeneration
                var current = true
                coordinator.onLocalPremiumSignal(EmptyCoroutineContext) { current }
                runCurrent()

                assertEquals(1, sends)
                assertTrue(
                    "the failed decision read left a loss candidate",
                    TopicAccessBlock.LOSS_CANDIDATE in coordinator.accessSnapshot.facts.userBlocks
                )
                assertNull("the recovery load entered its barrier", store.blockNextLoadOn)
                assertEquals(stateBefore, coordinator.state.value)
                assertEquals(0, store.rotations)

                if (retireBinding) current = false
                recoverRead.complete(Unit)
                runCurrent()

                assertEquals(0, coordinator.heldLossCandidateCount())
                assertEquals(1, sends)
                val expectedLosses = if (retireBinding) 0 else 1
                assertEquals(
                    "authoritative loss publications",
                    expectedLosses.toLong(),
                    coordinator.accessSnapshot.facts.decisionGeneration - generationBefore
                )
                assertEquals("epoch rotations", expectedLosses, store.rotations)
                if (retireBinding) {
                    assertEquals(stateBefore, coordinator.state.value)
                    assertEquals(before, store.record.fence())
                } else {
                    assertEquals(PremiumAccessState.Rejected, coordinator.state.value.state)
                    assertNotEquals(before.userAccessEpoch, store.record.userAccessEpoch)
                }
            }
        } finally {
            processJob.cancel()
        }
    }

    /**
     * Sol r8: a bound probe's answer that asks to be asked again later leaves that to the probe's own remaining ticks. Only the
     * floor is recorded; the shared schedule is not armed with it, so once the binding ends nothing more starts or is sent.
     */
    @Test
    fun aBoundProbeAnsweredPending_leavesItsRetryToItsOwnTicks() = runTest {
        try {
            for (retireBinding in listOf(true, false)) {
                val store = FakeStore(ids())
                val fence = ownerFence(OWNER)
                val starts = mutableListOf<Pair<Long, QueryOrigin>>()
                val sends = mutableListOf<Long>()
                var ordinarySends = 0
                val source = FakeSource { fresh ->
                    if (fresh) sends += testScheduler.currentTime else ordinarySends += 1
                    answer(EntitlementsOutcome.Pending(krxVisible = false, retryAfterSeconds = 30))
                }
                val coordinator = build(store, source, live = { fence })
                coordinator.onQueryStartedForTest = { _, at, origin, intent, _ ->
                    if (intent == RefreshIntent.FORCE_PREMIUM) starts += at to origin
                }
                coordinator.onIdentityChanged(fence)
                runCurrent()
                val signalledAt = testScheduler.currentTime
                var current = true
                coordinator.onLocalPremiumSignal(EmptyCoroutineContext) { current }
                runCurrent()
                assertEquals("premise: the first tick started once", listOf(signalledAt to QueryOrigin.CALLER), starts)
                assertEquals("premise: and sent once", listOf(signalledAt), sends)

                // The answer is settled; the binding ends inside its 30 s floor (a deletion hold and reopen, the same uid).
                if (retireBinding) current = false
                advanceUntilIdle()

                // The ticks at +2, +7 and +17 s fall inside the floor. The one at +37 s runs only for a current binding.
                val expected = if (retireBinding) listOf(signalledAt) else listOf(signalledAt, signalledAt + 37_000L)
                assertEquals("FORCE_PREMIUM starts", expected.map { it to QueryOrigin.CALLER }, starts)
                assertEquals("FORCE_PREMIUM sends", expected, sends)
                assertEquals("no ordinary query", 0, ordinarySends)
            }
        } finally {
            processJob.cancel()
        }
    }

    /**
     * Sol r8: a bound probe's answer held back because the live identity could not be read is retried by the probe's own
     * remaining ticks, not by the shared schedule, so once the binding ends nothing more starts or is sent.
     */
    @Test
    fun aBoundProbeAnswerHeldBackForItsLiveIdentity_leavesItsRetryToItsOwnTicks() = runTest {
        try {
            for (retireBinding in listOf(true, false)) {
                val store = FakeStore(ids())
                val fence = ownerFence(OWNER)
                val starts = mutableListOf<Pair<Long, QueryOrigin>>()
                val sends = mutableListOf<Long>()
                var ordinarySends = 0
                lateinit var source: FakeSource
                source = FakeSource { fresh ->
                    if (fresh) sends += testScheduler.currentTime else ordinarySends += 1
                    // The first answer's live identity lookup finds no credential.
                    if (sends.size == 1) source.identity = null
                    answer(EntitlementsOutcome.StableInactive(krxVisible = false))
                }
                val coordinator = build(store, source, live = { fence })
                coordinator.onQueryStartedForTest = { _, at, origin, intent, _ ->
                    if (intent == RefreshIntent.FORCE_PREMIUM) starts += at to origin
                }
                coordinator.onIdentityChanged(fence)
                runCurrent()
                val stateBefore = coordinator.state.value
                val signalledAt = testScheduler.currentTime
                var current = true
                coordinator.onLocalPremiumSignal(EmptyCoroutineContext) { current }
                runCurrent()
                assertEquals("premise: the first tick started once", listOf(signalledAt to QueryOrigin.CALLER), starts)
                assertEquals("premise: and sent once", listOf(signalledAt), sends)
                assertEquals("premise: its answer was held back, not decided", stateBefore, coordinator.state.value)
                source.identity = EntitlementsIdentity(OWNER, 1L)

                if (retireBinding) current = false
                advanceUntilIdle()

                // The tick at +2 s falls inside the default 5 s floor; +7, +17 and +37 s run only for a current binding.
                val expected = if (retireBinding) {
                    listOf(signalledAt)
                } else {
                    listOf(signalledAt, signalledAt + 7_000L, signalledAt + 17_000L, signalledAt + 37_000L)
                }
                assertEquals("FORCE_PREMIUM starts", expected.map { it to QueryOrigin.CALLER }, starts)
                assertEquals("FORCE_PREMIUM sends", expected, sends)
                assertEquals("no ordinary query", 0, ordinarySends)
            }
        } finally {
            processJob.cancel()
        }
    }

    /**
     * Sol r9: a bound probe's query can reach the topic re-approval. Its tick reads the state before another query confirms
     * premium and a refusal is reported, and on the production dispatcher's other thread only reaches [refresh] after both.
     * Started here through [refresh] with the binding predicate, the path a tick takes once its state check has passed. The
     * re-approval checks the transaction's binding after its last suspended read.
     */
    @Test
    fun aBoundProbesReapproval_issuesNothingOnceItsBindingEndsDuringTheLastRead() = runTest {
        try {
            for (retireBinding in listOf(true, false)) {
                val store = FakeStore(ids())
                var fetchGate: CompletableDeferred<Unit>? = null
                val source = FakeSource { _ ->
                    fetchGate?.let { gate -> fetchGate = null; gate.await() }
                    answer(EntitlementsOutcome.StableActive(krxVisible = false))
                }
                val coordinator = build(store, source)
                coordinator.onIdentityChanged(ownerFence(OWNER))
                coordinator.refresh(RefreshIntent.FORCE_PREMIUM)
                advanceUntilIdle()
                assertEquals(PremiumAccessState.PremiumConfirmed, coordinator.state.value.state)
                val grant = coordinator.issuedGrant()

                // The session reports a premium refusal of the grant; the coordinator has not taken it over yet.
                val reservation = coordinator.reserveRejection(grant, PREMIUM_REFUSAL)
                // The bound query starts after that report and before the refusal's floor exists. Its answer is held.
                var boundOrder: Long? = null
                coordinator.onQueryStartedForTest = { order, _, _, intent, _ ->
                    if (intent == RefreshIntent.FORCE_PREMIUM) boundOrder = order
                }
                val heldFetch = CompletableDeferred<Unit>()
                fetchGate = heldFetch
                var current = true
                val bound = launch { coordinator.refresh(RefreshIntent.FORCE_PREMIUM, requireProbeCurrent = { current }) }
                runCurrent()
                val started = checkNotNull(boundOrder) { "premise: the bound query started" }
                assertTrue("premise: it started after the report", started > reservation.order)
                assertNull("premise: its fetch is held", fetchGate)

                // Taken over while the live identity cannot be read: the refusal stands with its 5 s floor; so does the grant.
                source.identity = null
                coordinator.onTopicRejected(reservation)
                source.identity = EntitlementsIdentity(OWNER, 1L)
                assertEquals("premise: the grant stands", grant, coordinator.accessSnapshot.facts.token)
                assertNotNull("premise: the refusal is on the grant", coordinator.rejectionView(grant).latestCurrent)

                // The answer arrives. The apply's identity read is parked, then the re-approval's store read.
                val firstRead = CompletableDeferred<Unit>()
                source.identityGate = firstRead
                heldFetch.complete(Unit)
                runCurrent()
                assertNull("premise: the apply's identity read is parked", source.identityGate)
                val lastRead = CompletableDeferred<Unit>()
                store.blockNextLoadOn = lastRead
                firstRead.complete(Unit)
                runCurrent()
                assertNull("premise: the re-approval's store read is parked", store.blockNextLoadOn)
                assertEquals("premise: nothing rotated yet", grant, coordinator.accessSnapshot.facts.token)

                // The binding ends during that read: the Firebase fence and the stored context are unchanged.
                if (retireBinding) current = false
                lastRead.complete(Unit)
                // Asserted before virtual time moves, so the refusal's own scheduled re-query cannot be what answers.
                runCurrent()
                assertTrue("the bound query finished", bound.isCompleted)

                if (retireBinding) {
                    assertEquals("a retired binding's answer re-approved", grant, coordinator.accessSnapshot.facts.token)
                    assertNotNull("the refusal is kept", coordinator.rejectionView(grant).latestCurrent)
                } else {
                    val reapproved = checkNotNull(coordinator.accessSnapshot.facts.token)
                    assertNotEquals("the current binding's answer re-approves", grant, reapproved)
                    val cause = coordinator.topicGrantResult().cause as TopicGrantCause.RefusalReapproval
                    assertEquals(grant, cause.from)
                    assertEquals("re-approved by the bound query", started, cause.queryOrder)
                }
            }
        } finally {
            processJob.cancel()
        }
    }

    @Test
    fun probe_isAbandonedWhenTheOwnerChanges() = runTest {
        val store = FakeStore(ids())
        var calls = 0
        val source = FakeSource {
            calls += 1
            answer(EntitlementsOutcome.StableInactive(krxVisible = false))
        }
        val coordinator = build(store, source)
        coordinator.onIdentityChanged(ownerFence(OWNER))
        advanceUntilIdle()

        coordinator.onLocalPremiumSignal()
        testScheduler.advanceTimeBy(3_000)
        testScheduler.runCurrent()
        val duringProbe = calls

        coordinator.onIdentityChanged(ownerFence("user-b"))
        source.identity = EntitlementsIdentity("user-b", 1L)
        advanceUntilIdle()

        assertEquals("the departed owner's probe kept querying", duringProbe, calls)
        processJob.cancel()
    }

    @Test
    fun probe_isAbandonedOnSignOut() = runTest {
        val store = FakeStore(ids())
        var calls = 0
        val source = FakeSource {
            calls += 1
            answer(EntitlementsOutcome.StableInactive(krxVisible = false))
        }
        val coordinator = build(store, source)
        coordinator.onIdentityChanged(ownerFence(OWNER))
        advanceUntilIdle()

        coordinator.onLocalPremiumSignal()
        testScheduler.advanceTimeBy(3_000)
        testScheduler.runCurrent()
        val duringProbe = calls

        coordinator.onSignedOut(ownerFence(OWNER))
        advanceUntilIdle()

        assertEquals("a signed-out user's probe kept querying", duringProbe, calls)
        processJob.cancel()
    }

    /** iOS parity: a later billing callback joins the running budget instead of extending it. */
    @Test
    fun repeatedSignals_shareOneBudget() = runTest {
        val store = FakeStore(ids())
        var calls = 0
        val source = FakeSource {
            calls += 1
            answer(EntitlementsOutcome.StableInactive(krxVisible = false))
        }
        val coordinator = build(store, source)
        coordinator.onIdentityChanged(ownerFence(OWNER))
        advanceUntilIdle()
        calls = 0

        coordinator.onLocalPremiumSignal()
        testScheduler.advanceTimeBy(3_000)
        testScheduler.runCurrent()
        coordinator.onLocalPremiumSignal()
        coordinator.onLocalPremiumSignal()
        advanceUntilIdle()

        assertEquals("a repeated signal restarted the window instead of joining it", 5, calls)
        processJob.cancel()
    }

    /**
     * A signal that arrives before any owner is bound is dropped, not queued.
     *
     * Reachable only in theory — the paywall sits behind the signed-in branch and the binder
     * starts at process start — but the behaviour should be stated rather than discovered: a
     * queued signal would later fire an escalation for whoever happened to sign in next.
     */
    @Test
    fun aPremiumSignalWithNoBoundOwner_isDropped() = runTest {
        val store = FakeStore(ids())
        var calls = 0
        val coordinator = build(store, FakeSource {
            calls += 1
            answer(EntitlementsOutcome.StableActive(krxVisible = false))
        })

        coordinator.onLocalPremiumSignal()
        advanceUntilIdle()
        assertEquals("no owner is bound, so there is nobody to query for", 0, calls)

        // And it is not replayed when someone does sign in.
        coordinator.onIdentityChanged(ownerFence(OWNER))
        advanceUntilIdle()
        assertEquals(0, calls)
        processJob.cancel()
    }

    /**
     * Regression: a probe gated on persisted ownership still started after a logout. With no
     * credential the transport throws, which classifies TRANSIENT, which arms a recheck — a retry
     * ladder that outlives the probe window and restarts work the teardown had just stopped.
     *
     * Since slice 5 the landed sign-out also gives up the owner, so the disk check refuses this one
     * too. The credential gate is what
     * [aPremiumSignalWithNoCredential_whileTheRecordStillNamesItsOwner_startsNothing] holds down.
     */
    @Test
    fun aPremiumSignalDeliveredAfterSignOut_startsNothing() = runTest {
        val store = FakeStore(ids())
        var calls = 0
        // The real post-logout chain: no credential -> IOException -> TRANSIENT -> a recheck.
        val source = FakeSource {
            calls += 1
            EntitlementsResult.Unauthenticated(
                EntitlementsOutcome.Indeterminate(IndeterminateReason.TRANSIENT)
            )
        }
        val coordinator = build(store, source)
        try {
            coordinator.onIdentityChanged(ownerFence(OWNER))
            advanceUntilIdle()

            coordinator.onSignedOut(ownerFence(OWNER))
            source.identity = null
            assertNull("a landed sign-out gives up the owner", store.record.ownerUid)
            calls = 0

            coordinator.onLocalPremiumSignal()
            // Bounded, not advanceUntilIdle(): the defect is an *unbounded* retry ladder, so an
            // unbounded advance hangs instead of failing. 60 s spans the whole probe window.
            testScheduler.advanceTimeBy(60_000)
            testScheduler.runCurrent()

            assertEquals("a signal after teardown restarted querying", 0, calls)
        } finally {
            // Must run even when the assertion above fails: runTest's own teardown drains the
            // scheduler, so a leftover retry ladder would turn a red test into a hang.
            processJob.cancel()
        }
    }

    /**
     * The credential gate alone. An external sign-out takes the credential away while the record
     * still names its owner, which is the one shape the disk read cannot refuse — so this is the
     * case that fails if the probe goes back to trusting persisted ownership.
     */
    @Test
    fun aPremiumSignalWithNoCredential_whileTheRecordStillNamesItsOwner_startsNothing() = runTest {
        val store = FakeStore(ids())
        var calls = 0
        val source = FakeSource {
            calls += 1
            EntitlementsResult.Unauthenticated(
                EntitlementsOutcome.Indeterminate(IndeterminateReason.TRANSIENT)
            )
        }
        val coordinator = build(store, source)
        try {
            coordinator.onIdentityChanged(ownerFence(OWNER))
            advanceUntilIdle()

            source.identity = null
            assertEquals("no teardown ran, so the record still names its owner", OWNER, store.record.ownerUid)
            calls = 0

            coordinator.onLocalPremiumSignal()
            testScheduler.advanceTimeBy(60_000)
            testScheduler.runCurrent()

            assertEquals("a signal with no credential started querying", 0, calls)
        } finally {
            processJob.cancel()
        }
    }

    /**
     * Regression: the identity read used to sit outside the coordinator lock. A sign-out landing
     * in that window left the probe holding a stale-but-matching identity, and it then captured
     * the *post*-sign-out epoch as its own — so every later fence passed.
     *
     * Since slice 5, the null-owner check also refuses this case. This test verifies the outcome,
     * but no longer isolates the placement of the identity read.
     */
    @Test
    fun aSignOutLandingDuringTheIdentityRead_stillStopsTheProbe() = runTest {
        val store = FakeStore(ids())
        var calls = 0
        val source = FakeSource {
            calls += 1
            EntitlementsResult.Unauthenticated(
                EntitlementsOutcome.Indeterminate(IndeterminateReason.TRANSIENT)
            )
        }
        val coordinator = build(store, source)
        try {
            coordinator.onIdentityChanged(ownerFence(OWNER))
            advanceUntilIdle()

            val gate = CompletableDeferred<Unit>()
            source.identityGate = gate
            coordinator.onLocalPremiumSignal()
            runCurrent()

            // The sign-out happens while the probe is parked reading the identity.
            val signOut = async { coordinator.onSignedOut(ownerFence(OWNER)) }
            runCurrent()
            source.identity = null
            gate.complete(Unit)
            signOut.await()

            testScheduler.advanceTimeBy(60_000)
            testScheduler.runCurrent()

            assertEquals("the probe outran the sign-out", 0, calls)
        } finally {
            processJob.cancel()
        }
    }

    /**
     * The signal carries no identity, so a callback raised under one account and delivered after
     * a switch runs for whoever is live. That is bounded and cannot leak a grant — the server
     * answers per uid — but it is a decision, so it is stated rather than left to be discovered.
     */
    @Test
    fun aPremiumSignalAfterAnAccountSwitch_runsForTheLiveOwner() = runTest {
        val store = FakeStore(ids())
        val seenAs = mutableListOf<String?>()
        val source = FakeSource {
            seenAs += store.record.ownerUid
            answer(EntitlementsOutcome.StableActive(krxVisible = false), uid = "user-b")
        }
        val coordinator = build(store, source)
        coordinator.onIdentityChanged(ownerFence(OWNER))
        advanceUntilIdle()

        coordinator.onIdentityChanged(ownerFence("user-b"))
        source.identity = EntitlementsIdentity("user-b", 1L)
        advanceUntilIdle()
        seenAs.clear()

        // A callback raised while user-a was signed in, delivered now.
        coordinator.onLocalPremiumSignal()
        advanceUntilIdle()

        assertEquals(listOf("user-b"), seenAs)
        processJob.cancel()
    }

    /**
     * Regression: the probe's own pre-tick epoch check narrows the window but cannot close it. A
     * sign-out landing between that check and the critical section that builds `StartedQuery`
     * makes the captured generation and fence *post*-sign-out, so every later staleness check
     * agrees and a TRANSIENT answer arms a recheck. The epoch has to be re-checked where the
     * state is captured, which is what `requireProbeEpoch` does.
     */
    @Test
    fun aQueryCarryingAStaleProbeEpoch_neverStarts() = runTest {
        val store = FakeStore(ids())
        var calls = 0
        val source = FakeSource {
            calls += 1
            answer(EntitlementsOutcome.StableActive(krxVisible = false))
        }
        val coordinator = build(store, source)
        try {
            coordinator.onIdentityChanged(ownerFence(OWNER))
            advanceUntilIdle()
            calls = 0

            // An epoch no probe can still own — every sign-out and owner change advances it.
            coordinator.refresh(RefreshIntent.FORCE_PREMIUM, requireProbeEpoch = -1L)
            advanceUntilIdle()
            assertEquals("a superseded probe still reached the transport", 0, calls)

            // Positive control through the real path: the probe passes its own live epoch, so a
            // guard that simply blocked everything would fail here. Asserting a literal epoch
            // instead would only re-encode the internal counter, which onIdentityChanged advances.
            coordinator.onLocalPremiumSignal()
            advanceUntilIdle()
            assertEquals("the live epoch was refused too — the guard blocks everything", 1, calls)
        } finally {
            processJob.cancel()
        }
    }

    // --- persistence ordering ----------------------------------------------------------------------

    /**
     * This test used to lock persist-before-observe as "nothing is published when the write fails". The plan never
     * required keeping the previous grant on a failed write, and amendment 7's explicit seal contract does not allow it:
     * the loss is published and what could not be persisted is sealed (S1r-2b). The persist-first order on the success
     * path is still checked by the rotation tests.
     *
     * The fake keeps failing, so recovery keeps retrying: only the work already due is run here.
     */
    @Test
    fun persistenceFailure_publishesTheLossAndSealsWhatWasNotPersisted() = runTest {
        val store = FakeStore(ids())
        val coordinator = build(store, FakeSource { answer(EntitlementsOutcome.StableActive(krxVisible = true)) })
        coordinator.onIdentityChanged(ownerFence(OWNER))
        coordinator.refresh(RefreshIntent.FORCE_PREMIUM)
        advanceUntilIdle()
        assertEquals(KrxCapabilityState.VISIBLE, coordinator.krx.value)
        val epochBefore = store.record.userAccessEpoch
        val grant = coordinator.issuedGrant()

        store.failNextRotation = true
        coordinator.onTopicRejected(grant, PREMIUM_REFUSAL)
        runCurrent()

        assertEquals(PremiumAccessState.Rejected, coordinator.state.value.state)
        assertEquals(KrxCapabilityState.HIDDEN, coordinator.krx.value)
        assertEquals("nothing reached the disk", epochBefore, store.record.userAccessEpoch)
        assertNull("a sealed user axis issues no grant", coordinator.topicGrant())
        processJob.cancel()
    }

    // --- topic grant and refusals (L-4d) --------------------------------------------------------------

    private class Granted(
        val store: FakeStore,
        val source: FakeSource,
        val purger: RecordingPurger,
        val coordinator: PremiumAccessCoordinator,
        val grant: TopicGrantToken,
        val fetches: () -> Int,
        /** Fetches that asked for a fresh premium answer, a `FORCE_PREMIUM` query's (L-4e E4a). */
        val freshFetches: () -> Int = { 0 }
    )

    /** A bound owner with a confirmed premium grant and the topic grant issued for it. */
    private suspend fun TestScope.granted(
        krxVisible: Boolean = false,
        live: () -> AuthIdentityFence? = { null },
        next: () -> EntitlementsOutcome = { EntitlementsOutcome.StableActive(krxVisible = krxVisible) },
        /** Parks a fetch while it is set; the fetch takes and clears it (L-4e E4a). */
        fetchGate: () -> CompletableDeferred<Unit>? = { null },
        beforeRejectionRecheckArmed: suspend () -> Unit = {},
        orders: AccessOrderSequence = AccessOrderSequence()
    ): Granted {
        val store = FakeStore(ids())
        var fetches = 0
        var freshFetches = 0
        val source = FakeSource { fresh ->
            fetches += 1
            if (fresh) freshFetches += 1
            fetchGate()?.await()
            answer(next())
        }
        val purger = RecordingPurger(PurgeResult.Completed)
        val coordinator = build(store, source, purger, live, beforeRejectionRecheckArmed, orders)
        coordinator.onIdentityChanged(ownerFence(OWNER))
        coordinator.refresh(RefreshIntent.FORCE_PREMIUM)
        advanceUntilIdle()
        assertEquals(PremiumAccessState.PremiumConfirmed, coordinator.state.value.state)
        return Granted(store, source, purger, coordinator, coordinator.issuedGrant(), { fetches }, { freshFetches })
    }

    @Test
    fun topicGrant_isIssuedOnlyForAStandingPremiumGrantOfTheBoundLiveOwner() = runTest {
        val never = build(FakeStore(ids()), FakeSource { answer(EntitlementsOutcome.StableActive(krxVisible = false)) })
        assertNull("아무도 바인딩되지 않았는데 grant 가 나왔다", never.topicGrant())

        val store = FakeStore(ids())
        val source = FakeSource { answer(EntitlementsOutcome.StableActive(krxVisible = false)) }
        val coordinator = build(store, source)
        coordinator.onIdentityChanged(ownerFence(OWNER))
        assertNull("권한 확인 전에 grant 가 나왔다", coordinator.topicGrant())

        coordinator.refresh(RefreshIntent.FORCE_PREMIUM)
        advanceUntilIdle()
        val issued = checkNotNull(coordinator.topicGrant())
        assertEquals(ownerFence(OWNER), issued.identity)
        assertEquals(store.record.userAccessEpoch, issued.userAccessEpoch)

        source.identity = EntitlementsIdentity(OWNER, 2L)
        assertNull("live 세션이 바인딩과 다른데 grant 가 나왔다", coordinator.topicGrant())
        source.identity = null
        assertNull("live 신원을 읽지 못했는데 grant 가 나왔다", coordinator.topicGrant())
        source.identity = EntitlementsIdentity(OWNER, 1L)

        val owned = store.record
        store.record = owned.copy(ownerUid = "someone-else")
        assertNull("디스크 소유자가 바인딩과 다른데 grant 가 나왔다", coordinator.topicGrant())
        store.record = owned

        assertEquals(issued, coordinator.topicGrant())
        processJob.cancel()
    }

    @Test
    fun topicGrant_isTheSameTokenWhileItsContextHolds_andANewOneAfterAKrxRotation() = runTest {
        var krxVisible = true
        val g = granted(next = { EntitlementsOutcome.StableActive(krxVisible = krxVisible) })
        assertEquals(KrxCapabilityState.VISIBLE, g.coordinator.krx.value)

        assertEquals("같은 문맥인데 토큰이 바뀌었다", g.grant, g.coordinator.issuedGrant())

        g.store.record = AccessEpochTransitions.markMayContainData(g.store.record, premium = true, krx = true)
        g.store.record = g.store.record.copy(
            pendingPurges = g.store.record.pendingPurges +
                PendingPurge("someone-else", "old-user", "old-krx", setOf(PurgeScope.USER))
        )
        assertEquals("표식·journal 만 바뀌었는데 토큰이 바뀌었다", g.grant, g.coordinator.issuedGrant())

        krxVisible = false
        g.coordinator.refresh(RefreshIntent.FORCE_ENTITLEMENTS)
        advanceUntilIdle()
        assertEquals(PremiumAccessState.PremiumConfirmed, g.coordinator.state.value.state)
        assertEquals(KrxCapabilityState.HIDDEN, g.coordinator.krx.value)
        assertNotEquals("KRX 가 회전했는데 같은 토큰이다", g.grant, g.coordinator.issuedGrant())
        processJob.cancel()
    }

    @Test
    fun topicGrant_aFailedOrCancelledIssueLeavesTheStandingGrant() = runTest {
        val g = granted()

        g.store.failNextLoad = true
        assertTrue(runCatching { g.coordinator.topicGrant() }.isFailure)
        g.source.identityFailure = java.io.IOException("simulated identity failure")
        assertTrue(runCatching { g.coordinator.topicGrant() }.isFailure)
        val gate = CompletableDeferred<Unit>()
        g.source.identityGate = gate
        val cancelled = async { g.coordinator.topicGrant() }
        runCurrent()
        cancelled.cancel()
        runCurrent()

        g.coordinator.onTopicRejected(g.grant, PREMIUM_REFUSAL)
        assertEquals("실패한 발급이 서 있던 grant 를 바꿨다", PremiumAccessState.Rejected, g.coordinator.state.value.state)
        processJob.cancel()
    }

    @Test
    fun refusals_collapseToOneDecisionPerAcknowledgement_premiumFirst() = runTest {
        val premium = TopicRejectionReason.PREMIUM_REQUIRED
        val krx = TopicRejectionReason.KRX_ENTITLEMENT_REQUIRED
        assertEquals(TopicRejection.PREMIUM_REQUIRED, TopicRejection.of(listOf(krx, premium)))
        assertEquals(TopicRejection.PREMIUM_REQUIRED, TopicRejection.of(listOf(premium, krx)))
        assertEquals(TopicRejection.PREMIUM_REQUIRED, TopicRejection.of(listOf(premium, premium)))
        assertEquals(TopicRejection.KRX_ENTITLEMENT_REQUIRED, TopicRejection.of(listOf(krx, krx)))
        assertNull(
            TopicRejection.of(
                listOf(
                    TopicRejectionReason.TOPICS_DISABLED,
                    TopicRejectionReason.TOPIC_UNAVAILABLE,
                    TopicRejectionReason.UNKNOWN_TOPIC
                )
            )
        )
        assertNull(TopicRejection.of(emptyList()))

        // Consumed in both orders. The reducer's application count is not observable from here, so the
        // yardstick is what one premium refusal does on its own: applied one at a time, KRX first would
        // rotate the capability epoch and leave the premium refusal stale. After premium, the same grant
        // is stale too; a KRX re-query would require incorrectly bypassing that check.
        val alone = granted(krxVisible = true)
        val aloneRotations = alone.store.rotations
        alone.coordinator.onTopicRejected(alone.grant, listOf(premium))
        advanceUntilIdle()
        for (order in listOf(listOf(krx, premium), listOf(premium, krx))) {
            val g = granted(krxVisible = true)
            val rotationsBefore = g.store.rotations
            val fetchesBefore = g.fetches()
            g.coordinator.onTopicRejected(g.grant, order)
            advanceUntilIdle()
            assertEquals("$order: 상태", PremiumAccessState.Rejected, g.coordinator.state.value.state)
            assertEquals("$order: 회전이 premium 거부 하나와 다르다", alone.store.rotations - aloneRotations, g.store.rotations - rotationsBefore)
            assertEquals("$order: purge 가 premium 거부 하나와 다르다", alone.purger.calls.size, g.purger.calls.size)
            assertEquals("$order: premium 거부 뒤에 KRX 재조회가 걸렸다", fetchesBefore, g.fetches())
        }
        processJob.cancel()
    }

    @Test
    fun refusalsThatAreNotAboutAccess_reachNeitherTheReducerNorTheSchedule() = runTest {
        var pending = false
        val g = granted(krxVisible = true, next = {
            if (pending) EntitlementsOutcome.Pending(krxVisible = true, retryAfterSeconds = 5)
            else EntitlementsOutcome.StableActive(krxVisible = true)
        })
        pending = true
        g.coordinator.refresh(RefreshIntent.FORCE_ENTITLEMENTS)
        runCurrent()
        // One pending answer is enough to arm the retry. Left pending, every retry would arm the next
        // one, and a failing assertion below would turn into a test that never finishes.
        pending = false
        val loadsBefore = g.store.loads
        val recordBefore = g.store.record
        val fetchesBefore = g.fetches()

        g.coordinator.onTopicRejected(g.grant, listOf(TopicRejectionReason.TOPIC_UNAVAILABLE))
        g.coordinator.onTopicRejected(g.grant, emptyList())
        runCurrent()

        assertEquals(loadsBefore, g.store.loads)
        assertEquals(recordBefore, g.store.record)
        assertEquals(PremiumAccessState.PremiumConfirmed, g.coordinator.state.value.state)
        assertEquals(KrxCapabilityState.VISIBLE, g.coordinator.krx.value)

        // The retry the pending answer scheduled still runs: nothing here cancelled or replaced it.
        advanceTimeBy(5_100)
        runCurrent()
        assertTrue("접근과 무관한 거부가 예약된 재조회를 없앴다", g.fetches() > fetchesBefore)
        processJob.cancel()
    }

    @Test
    fun aKrxRefusalForTheStandingGrant_rotatesTheCapabilityOnlyAndAsksAgain() = runTest {
        var krxVisible = true
        val g = granted(next = { EntitlementsOutcome.StableActive(krxVisible = krxVisible) })
        assertEquals(KrxCapabilityState.VISIBLE, g.coordinator.krx.value)
        // The re-query the refusal asks for answers as the server would after revoking KRX.
        krxVisible = false
        val before = g.store.record
        val fetchesBefore = g.fetches()

        g.coordinator.onTopicRejected(g.grant, KRX_REFUSAL)
        advanceUntilIdle()

        assertEquals(PremiumAccessState.PremiumConfirmed, g.coordinator.state.value.state)
        assertEquals(KrxCapabilityState.HIDDEN, g.coordinator.krx.value)
        assertEquals(before.userAccessEpoch, g.store.record.userAccessEpoch)
        assertNotEquals(before.krxCapabilityEpoch, g.store.record.krxCapabilityEpoch)
        assertTrue("KRX 거부 뒤 재조회가 없었다", g.fetches() > fetchesBefore)
        processJob.cancel()
    }

    @Test
    fun aKrxRefusalWithKrxAlreadyHidden_rotatesNothingButStillAsksAgain() = runTest {
        val g = granted(krxVisible = false)
        val rotationsBefore = g.store.rotations
        val fetchesBefore = g.fetches()

        g.coordinator.onTopicRejected(g.grant, KRX_REFUSAL)
        advanceUntilIdle()

        assertEquals("숨겨진 KRX 를 다시 회전했다", rotationsBefore, g.store.rotations)
        assertEquals("아무것도 안 바뀌었는데 토큰이 바뀌었다", g.grant, g.coordinator.issuedGrant())
        assertTrue("KRX 거부 뒤 재조회가 없었다", g.fetches() > fetchesBefore)
        processJob.cancel()
    }

    @Test
    fun aPremiumRefusalForTheStandingGrant_tearsTheGrantDown() = runTest {
        val g = granted(krxVisible = true)
        val before = g.store.record

        g.coordinator.onTopicRejected(g.grant, PREMIUM_REFUSAL)
        advanceUntilIdle()

        assertEquals(PremiumAccessState.Rejected, g.coordinator.state.value.state)
        assertEquals(KrxCapabilityState.HIDDEN, g.coordinator.krx.value)
        assertNotEquals(before.userAccessEpoch, g.store.record.userAccessEpoch)
        assertNotEquals(before.krxCapabilityEpoch, g.store.record.krxCapabilityEpoch)
        assertTrue("refusal journaled the standing owner", g.store.record.pendingPurges.any {
            it.ownerUid == OWNER && it.userAccessEpoch == before.userAccessEpoch
        })
        assertNull("거부된 뒤에도 topic grant 가 나왔다", g.coordinator.topicGrant())
        processJob.cancel()
    }

    /**
     * A refusal delivered after its context moved, with nobody having asked for a new grant.
     *
     * The token, generation, record-fence and live-identity cases isolate those checks.
     * Rebinding to another account changes generation, record fence and binding together. A live identity that cannot be read
     * is not a moved context and is kept rather than discarded (L-4e E4a R1′); see the refusal re-check section.
     */
    @Test
    fun aDelayedRefusalIsDiscarded_whenItsContextMovedWithoutAReissue() = refusalTest {
        val external = run { var n = 0; EpochIdGenerator { "external-${n++}" } }
        fun case(name: String, move: suspend Granted.() -> TopicGrantToken) = name to move
        val cases = listOf(
            case("토큰 불일치") { TopicGrantToken(grant.value + 100) },
            case("같은 신원 재바인딩(세대만 이동)") { coordinator.onIdentityChanged(ownerFence(OWNER)); grant },
            case("user epoch 회전") {
                store.record = AccessEpochTransitions.rotate(store.record, rotateUser = true, rotateKrx = false, ids = external)
                grant
            },
            case("KRX epoch 회전") {
                store.record = AccessEpochTransitions.rotate(store.record, rotateUser = false, rotateKrx = true, ids = external)
                grant
            },
            case("live 세션 이동") { source.identity = EntitlementsIdentity(OWNER, 2L); grant },
            case("다른 계정 바인딩") { coordinator.onIdentityChanged(ownerFence("user-b")); grant }
        )
        for ((name, move) in cases) {
            val g = granted()
            val token = g.move()
            val stateBefore = g.coordinator.state.value
            val recordBefore = g.store.record
            val purgesBefore = g.purger.calls.size

            g.coordinator.onTopicRejected(token, PREMIUM_REFUSAL)
            // Bounded, not until idle: a discard leaves nothing to run, and a refusal wrongly kept would re-check forever.
            advanceTimeBy(120_000)
            runCurrent()

            assertEquals("$name: 상태가 바뀌었다", stateBefore, g.coordinator.state.value)
            assertEquals("$name: 기록이 바뀌었다", recordBefore, g.store.record)
            assertEquals("$name: purge 가 돌았다", purgesBefore, g.purger.calls.size)
            assertNull("$name: 버린 거부가 재확인을 남겼다", g.coordinator.recheckDiagnostics().owedIntent)
            assertNull("$name: 버린 거부가 인계로 기록됐다", g.coordinator.rejectionView(token).latestCurrent)
            assertEquals("$name: 예약이 남았다", emptyList<Long>(), g.coordinator.rejectionView(token).pendingOrders)
        }
        processJob.cancel()
    }

    @Test
    fun aDelayedRefusalIsDiscarded_whileASignOutIsOpen() = refusalTest {
        val g = granted(live = { ownerFence(OWNER) })
        assertTrue(g.coordinator.prepareSignOut(ownerFence(OWNER)) is SignOutStart.Armed)
        val loadsBefore = g.store.loads
        val recordBefore = g.store.record

        g.coordinator.onTopicRejected(g.grant, PREMIUM_REFUSAL)
        advanceUntilIdle()

        assertEquals("봉인 중에 저장소를 읽었다", loadsBefore, g.store.loads)
        assertEquals(recordBefore, g.store.record)
        assertNull("봉인 중에 grant 가 나왔다", g.coordinator.topicGrant())
        // L-4e E4a: not admitted is not a refusal kept for later.
        assertNull(g.coordinator.recheckDiagnostics().owedIntent)
        assertEquals(emptyList<Long>(), g.coordinator.rejectionView(g.grant).pendingOrders)
        assertNull(g.coordinator.rejectionView(g.grant).latestCurrent)
        processJob.cancel()
    }

    @Test
    fun aRefusalDuringAPersistenceHold_isDiscardedWithoutChangingItsContext() = refusalTest {
        val g = granted()
        val generation = g.coordinator.accessSnapshot.facts.decisionGeneration
        g.store.failNextLoad = true
        val held = g.coordinator.resumeStartupPurge().heldByPersistence()
        val snapshot = g.coordinator.accessSnapshot
        val record = g.store.record
        val loads = g.store.loads
        val fetches = g.fetches()
        assertEquals(generation, snapshot.facts.decisionGeneration)

        g.source.identity = null
        g.coordinator.onTopicRejected(g.grant, PREMIUM_REFUSAL)
        assertEquals(loads, g.store.loads)
        assertEquals(record, g.store.record)
        assertEquals(snapshot, g.coordinator.accessSnapshot)
        assertNull(g.coordinator.owed())
        val ended = g.coordinator.rejectionView(g.grant)
        assertEquals(emptyList<Long>(), ended.pendingOrders)
        assertTrue(ended.latestReported != null)
        assertNull(ended.latestCurrent)

        g.source.identity = EntitlementsIdentity(OWNER, 1L)
        advanceTimeBy(60_000)
        runCurrent()
        assertEquals(fetches, g.fetches())
        g.coordinator.resumePersistence(held.id).applied()
        advanceTimeBy(60_000)
        runCurrent()
        assertEquals("보류 중 거부가 해제 뒤 조회를 만들었다", fetches, g.fetches())
        assertEquals(g.grant, g.coordinator.issuedGrant())
        processJob.cancel()
    }

    /** A sign-out opened after an undecidable refusal left its demand: that demand is not run for the binding that is ending. */
    @Test
    fun anUndecidableRefusalsDemand_isNotRunOnceASignOutIsOpen() = refusalTest {
        val g = granted(live = { ownerFence(OWNER) })
        val fetches = g.fetches()
        g.source.identity = null
        g.coordinator.onTopicRejected(g.grant, PREMIUM_REFUSAL)
        assertEquals(RefreshIntent.FORCE_PREMIUM, g.coordinator.recheckDiagnostics().owedIntent)
        assertTrue(g.coordinator.prepareSignOut(ownerFence(OWNER)) is SignOutStart.Armed)
        g.source.identity = EntitlementsIdentity(OWNER, 1L)
        advanceTimeBy(60_000)
        runCurrent()
        assertEquals("봉인된 binding 의 demand 가 돌았다", fetches, g.fetches())
        processJob.cancel()
    }

    @Test
    fun aReissuedGrantIsAccepted_whereTheOneItReplacedIsNot() = runTest {
        var krxVisible = true
        val g = granted(next = { EntitlementsOutcome.StableActive(krxVisible = krxVisible) })
        krxVisible = false
        g.coordinator.refresh(RefreshIntent.FORCE_ENTITLEMENTS)
        advanceUntilIdle()
        val replacement = g.coordinator.issuedGrant()
        assertNotEquals(g.grant, replacement)

        g.coordinator.onTopicRejected(g.grant, PREMIUM_REFUSAL)
        advanceUntilIdle()
        assertEquals("대체된 grant 의 거부가 적용됐다", PremiumAccessState.PremiumConfirmed, g.coordinator.state.value.state)

        g.coordinator.onTopicRejected(replacement, PREMIUM_REFUSAL)
        advanceUntilIdle()
        assertEquals(PremiumAccessState.Rejected, g.coordinator.state.value.state)
        processJob.cancel()
    }

    /**
     * What a discard leaves alone is observed by the scheduled retry actually running, not by a
     * count of timers.
     */
    @Test
    fun aDiscardedOrFailedRefusal_leavesTheScheduledRecheckToRun() = refusalTest {
        var pending = false
        val g = granted(next = {
            if (pending) EntitlementsOutcome.Pending(krxVisible = false, retryAfterSeconds = 5)
            else EntitlementsOutcome.StableActive(krxVisible = false)
        })
        pending = true
        g.coordinator.refresh(RefreshIntent.FORCE_ENTITLEMENTS)
        runCurrent()
        // Armed once; see refusalsThatAreNotAboutAccess for why it is not left pending.
        pending = false
        assertEquals(PremiumAccessState.PremiumConfirmed, g.coordinator.state.value.state)
        val fetchesBefore = g.fetches()

        g.source.identity = null
        g.coordinator.onTopicRejected(g.grant, PREMIUM_REFUSAL)
        g.source.identity = EntitlementsIdentity(OWNER, 1L)
        g.source.identityFailure = java.io.IOException("simulated identity failure")
        // L-4e E4a: a throwing identity read is kept like an unreadable one, not thrown; both leave a premium-strength demand.
        assertTrue(runCatching { g.coordinator.onTopicRejected(g.grant, PREMIUM_REFUSAL) }.isSuccess)
        assertEquals(PremiumAccessState.PremiumConfirmed, g.coordinator.state.value.state)
        assertEquals(RefreshIntent.FORCE_PREMIUM, g.coordinator.recheckDiagnostics().owedIntent)

        // S1r-2c: a refusal whose record cannot be read is held rather than thrown, and recovery applies it once the
        // record reads. Neither answers the demand behind the scheduled re-check.
        g.store.failNextLoad = true
        assertTrue(runCatching { g.coordinator.onTopicRejected(g.grant, PREMIUM_REFUSAL) }.isSuccess)
        assertEquals("읽지 못한 거부의 보류가 grant 를 가리지 않았다", PremiumAccessState.NoGrant, g.coordinator.state.value.state)
        runCurrent()
        assertEquals("복구가 거부를 적용하지 않았다", PremiumAccessState.Rejected, g.coordinator.state.value.state)

        // Armed three times at the same instant — the pending answer's, then each kept refusal's — so the third arming's
        // backoff (10 s) is the deadline, not the 5 s floor.
        advanceTimeBy(9_900)
        runCurrent()
        assertEquals("재무장의 backoff 전에 재조회했다", fetchesBefore, g.fetches())
        advanceTimeBy(200)
        runCurrent()
        assertTrue("보존·실패한 거부가 예약된 재조회를 없앴다", g.fetches() > fetchesBefore)
        assertTrue("재조회가 premium 강도가 아니었다", g.freshFetches() > 0)
        processJob.cancel()
    }

    // --- sign-out and journal ------------------------------------------------------------------------

    @Test
    fun signOut_rotatesAndJournals_soTheNamespaceIsNotInherited() = runTest {
        val store = FakeStore(ids())
        val purger = RecordingPurger(PurgeResult.Deferred("test"))
        val coordinator = build(store, FakeSource { answer(EntitlementsOutcome.StableActive(krxVisible = false)) }, purger)
        coordinator.onIdentityChanged(ownerFence(OWNER))
        coordinator.refresh(RefreshIntent.FORCE_PREMIUM)
        advanceUntilIdle()
        val epochWhileSignedIn = store.record.userAccessEpoch

        coordinator.onSignedOut(ownerFence(OWNER))
        advanceUntilIdle()

        assertNotEquals(epochWhileSignedIn, store.record.userAccessEpoch)
        assertEquals(epochWhileSignedIn, store.record.pendingPurges.single().userAccessEpoch)
        assertEquals(OWNER, store.record.pendingPurges.single().ownerUid)
        assertEquals(PremiumAccessState.NoGrant, coordinator.state.value.state)
        processJob.cancel()
    }

    @Test
    fun aRecoveredRecord_deliversItsUnknownObligationToBothPurgers_whileSignedOut() = runBlocking {
        disk("unknown") { r ->
            r.data.updateData { DataStoreAccessEpochStore.recoveryPreferences(ids()) }
            r.seed()
            val axes = mutableListOf<PurgeScope>()
            val pass = PurgeSettlementRunner(r.owner).runOnce { line, axis ->
                assertNull("recovery keeps no owner", line.namespace)
                axes += axis
                PurgeResult.Deferred("unavailable")
            } as PurgeSettlementRunner.Result.Attempt
            assertEquals(PurgeScope.entries.toSet(), axes.toSet())
            assertEquals(PurgeSettlementEngine.Plan.NothingToSave, pass.plan)
            assertEquals(1, r.owner.load().pendingPurges.size)
        }
    }

    @Test
    fun deferredPurge_keepsTheJournalForALaterAttempt() = runBlocking {
        disk("deferred") { r ->
            r.seed()
            r.owner.bindOwner(OWNER)
            val original = r.owner.signOut()
            val runner = PurgeSettlementRunner(r.owner)
            var calls = 0
            runner.runOnce { _, _ -> calls++; PurgeResult.Deferred("unavailable") }
            assertEquals(2, calls)
            assertEquals(original, r.owner.load())
            val retry = runner.runOnce { _, _ -> PurgeResult.Completed } as PurgeSettlementRunner.Result.Attempt
            assertEquals(PurgeSettlementEngine.Confirmation.SAVED, retry.confirmation)
            assertTrue(r.owner.load().pendingPurges.isEmpty())
        }
    }

    @Test
    fun completingOnePurge_leavesTheOtherOwnersEntryOwed() = runBlocking {
        disk("selective") { r ->
            r.seed()
            r.owner.bindOwner("user-a")
            r.owner.bindOwner("user-b")
            r.owner.bindOwner("user-c")
            assertEquals(2, r.owner.load().pendingPurges.size)
            val pass = PurgeSettlementRunner(r.owner).runOnce { line, _ ->
                if (line.namespace?.ownerUid == "user-a") PurgeResult.Completed else PurgeResult.Deferred("stuck")
            } as PurgeSettlementRunner.Result.Attempt
            assertEquals(PurgeSettlementEngine.Confirmation.SAVED, pass.confirmation)
            assertEquals("user-b", r.owner.load().pendingPurges.single().ownerUid)
        }
    }

    // --- slice boundary -------------------------------------------------------------------------------

    @Test
    fun pushDelete_isDeclaredButThisSliceExecutesNothing() = runTest {
        val store = FakeStore(ids())
        val coordinator = build(store, FakeSource { answer(EntitlementsOutcome.StableActive(krxVisible = false)) })
        coordinator.onIdentityChanged(ownerFence(OWNER))
        coordinator.refresh(RefreshIntent.FORCE_PREMIUM)
        advanceUntilIdle()

        coordinator.onTopicRejected(coordinator.issuedGrant(), PREMIUM_REFUSAL)
        advanceUntilIdle()

        assertTrue(AccessEffect.PushDelete in coordinator.lastEffects.value)
        processJob.cancel()
    }

    @Test
    fun pendingRetry_actuallyRuns_despiteTheOrdinaryDebounce() = runTest {
        val store = FakeStore(ids())
        var calls = 0
        val source = FakeSource {
            calls += 1
            if (calls == 1) {
                answer(EntitlementsOutcome.Pending(krxVisible = false, retryAfterSeconds = 5))
            } else {
                answer(EntitlementsOutcome.StableInactive(krxVisible = false))
            }
        }
        val coordinator = build(store, source)
        coordinator.onIdentityChanged(ownerFence(OWNER))

        coordinator.refresh(RefreshIntent.IF_STALE)
        advanceUntilIdle()

        assertEquals("the scheduled retry never ran", 2, calls)
        assertEquals(PremiumAccessState.FreeConfirmed, coordinator.state.value.state)
        assertFalse(coordinator.state.value.state.grantsPremiumRuntime)
        processJob.cancel()
    }

    /**
     * Persist-before-observe is the rule for handing a grant out. Taking one away is the mirror:
     * `store.signOut()` is disk I/O, and until it returns a reader still sees the old grant. A
     * same-uid sign-in landing in that window matches on uid and opens the premium surface on a
     * session that no longer exists.
     */
    @Test
    fun signOut_revokesBeforeItPersists() = runTest {
        val store = FakeStore(ids())
        val coordinator = build(
            store,
            FakeSource { answer(EntitlementsOutcome.StableActive(krxVisible = false)) }
        )
        coordinator.onIdentityChanged(ownerFence(OWNER))
        coordinator.refresh(RefreshIntent.FORCE_PREMIUM)
        advanceUntilIdle()
        assertEquals(PremiumAccessState.PremiumConfirmed, coordinator.state.value.state)

        val gate = CompletableDeferred<Unit>()
        store.blockNextSignOutOn = gate
        val teardown = launch { coordinator.onSignedOut(ownerFence(OWNER)) }
        advanceUntilIdle()

        assertEquals(
            "the old grant stayed readable while the teardown was still writing",
            PremiumAccessState.NoGrant,
            coordinator.state.value.state
        )
        assertNull("the old owner stayed readable too", coordinator.state.value.uid)

        gate.complete(Unit)
        teardown.join()
        processJob.cancel()
    }

    /** Same rule when the owner changes rather than leaves. */
    @Test
    fun ownerChange_revokesBeforeItPersists() = runTest {
        val store = FakeStore(ids())
        val coordinator = build(
            store,
            FakeSource { answer(EntitlementsOutcome.StableActive(krxVisible = false)) }
        )
        coordinator.onIdentityChanged(ownerFence(OWNER))
        coordinator.refresh(RefreshIntent.FORCE_PREMIUM)
        advanceUntilIdle()
        assertEquals(PremiumAccessState.PremiumConfirmed, coordinator.state.value.state)

        val gate = CompletableDeferred<Unit>()
        store.blockNextBindOn = gate
        val rebind = launch { coordinator.onIdentityChanged(ownerFence("user-b")) }
        advanceUntilIdle()

        assertEquals(
            "the previous owner's grant stayed readable while the bind was still writing",
            PremiumAccessState.NoGrant,
            coordinator.state.value.state
        )

        gate.complete(Unit)
        rebind.join()
        processJob.cancel()
    }

    /**
     * The published grant has to say which *session* it belongs to. A sign-out followed by a
     * sign-in of the same user rotates only the auth generation, so a reader comparing uid alone
     * cannot tell the torn-down session's grant from the new one's.
     */
    @Test
    fun theGrantIsPublishedWithTheSessionItWasDecidedFor() = runTest {
        val store = FakeStore(ids())
        val source = FakeSource(
            identity = EntitlementsIdentity(OWNER, 7L)
        ) { answer(EntitlementsOutcome.StableActive(krxVisible = false), generation = 7L) }
        val coordinator = build(store, source)

        // The generation now travels with the observation instead of being re-read at bind time,
        // so the caller states the session it saw. That is the point of the change: a binding can
        // no longer pair one observation's uid with another's generation.
        coordinator.onIdentityChanged(ownerFence(OWNER, 7L))
        advanceUntilIdle()
        assertEquals(
            "the binding published no session",
            7L,
            coordinator.state.value.authGeneration
        )

        coordinator.refresh(RefreshIntent.FORCE_PREMIUM)
        advanceUntilIdle()
        assertEquals(PremiumAccessState.PremiumConfirmed, coordinator.state.value.state)
        assertEquals(
            "the grant lost the session it was decided for",
            7L,
            coordinator.state.value.authGeneration
        )
        processJob.cancel()
    }

    /**
     * An identity boundary keeps the server's floor and cancels the pending retry, so a new
     * binding's first query is refused with nothing to fold into. Without a deferral it is simply
     * dropped and that user stays on `NoGrant` with nothing scheduled to ask again.
     */
    @Test
    fun aFirstQueryRefusedByAPreservedFloor_stillRunsWhenTheFloorLapses() = runTest {
        val store = FakeStore(ids())
        val firedAt = mutableListOf<Long>()
        val modes = mutableListOf<Boolean>()
        val source = FakeSource { fresh ->
            firedAt += testScheduler.currentTime
            modes += fresh
            if (firedAt.size == 1) {
                answer(EntitlementsOutcome.Pending(krxVisible = false, retryAfterSeconds = 30L))
            } else {
                answer(EntitlementsOutcome.StableActive(krxVisible = false))
            }
        }
        val coordinator = build(store, source)
        try {
            val firstBinding = coordinator.onIdentityChanged(ownerFence(OWNER)).boundGeneration()
            coordinator.refresh(RefreshIntent.FORCE_PREMIUM, requireDecisionGeneration = firstBinding)
            advanceTimeBy(1_000L)
            val liveBinding = coordinator.onIdentityChanged(ownerFence(OWNER)).boundGeneration()
            coordinator.refresh(RefreshIntent.FORCE_PREMIUM, requireDecisionGeneration = liveBinding)
            advanceTimeBy(28_999L)
            runCurrent()
            assertEquals("the new binding queried inside the preserved floor", listOf(0L), firedAt)

            advanceTimeBy(1L)
            runCurrent()
            assertEquals("the live deferred refresh missed its deadline", listOf(0L, 30_000L), firedAt)
            assertEquals(listOf(true, true), modes)
            assertEquals(PremiumAccessState.PremiumConfirmed, coordinator.state.value.state)
        } finally {
            processJob.cancel()
        }
    }

    @Test
    fun aQueuedLookupForARetiredGeneration_cannotReviveAPreservedFloor() = runTest {
        val store = FakeStore(ids())
        var fetches = 0
        val source = FakeSource {
            fetches += 1
            if (fetches == 1) {
                answer(EntitlementsOutcome.Pending(krxVisible = false, retryAfterSeconds = 30L))
            } else {
                EntitlementsResult.Unauthenticated(
                    EntitlementsOutcome.Indeterminate(IndeterminateReason.TRANSIENT)
                )
            }
        }
        val coordinator = build(store, source)
        try {
            val binding = coordinator.onIdentityChanged(ownerFence(OWNER)).boundGeneration()
            coordinator.refresh(RefreshIntent.FORCE_PREMIUM, requireDecisionGeneration = binding)
            advanceTimeBy(1_000L)

            // The binder queued this launch while binding N was alive; logout wins delivery.
            val queuedLookup = launch {
                coordinator.refresh(RefreshIntent.FORCE_PREMIUM, requireDecisionGeneration = binding)
            }
            source.identity = null
            coordinator.onSignedOut(ownerFence(OWNER))
            runCurrent()
            queuedLookup.join()
            advanceTimeBy(30_000L)
            runCurrent()
            assertEquals("the stale lookup resurrected the cancelled timer", 1, fetches)
            assertEquals(OwnedPremiumAccess(), coordinator.state.value)
        } finally {
            processJob.cancel()
        }
    }

    @Test
    fun aStaleProbeTick_cannotReviveAPreservedFloor() = runTest {
        val store = FakeStore(ids())
        var fetches = 0
        val source = FakeSource {
            fetches += 1
            answer(EntitlementsOutcome.Pending(krxVisible = false, retryAfterSeconds = 30L))
        }
        val coordinator = build(store, source)
        try {
            coordinator.onIdentityChanged(ownerFence(OWNER))
            coordinator.refresh(RefreshIntent.FORCE_PREMIUM)
            advanceTimeBy(1_000L)
            source.identity = null
            coordinator.onSignedOut(ownerFence(OWNER))
            // The first binding owns probe epoch 1; sign-out has advanced it to 2.
            coordinator.refresh(RefreshIntent.FORCE_PREMIUM, requireProbeEpoch = 1L)
            advanceTimeBy(30_000L)
            runCurrent()
            assertEquals("a retired probe revived the timer before its epoch check", 1, fetches)
            assertEquals(OwnedPremiumAccess(), coordinator.state.value)
        } finally {
            processJob.cancel()
        }
    }

    @Test
    fun aStaleLookup_cannotUpgradeTheNewBindingsDeferredIntent() = runTest {
        val store = FakeStore(ids())
        val modes = mutableListOf<Boolean>()
        val source = FakeSource { fresh ->
            modes += fresh
            if (modes.size == 1) {
                answer(EntitlementsOutcome.Pending(krxVisible = false, retryAfterSeconds = 30L))
            } else {
                answer(EntitlementsOutcome.StableInactive(krxVisible = false))
            }
        }
        val coordinator = build(store, source)
        try {
            val oldBinding = coordinator.onIdentityChanged(ownerFence(OWNER)).boundGeneration()
            coordinator.refresh(RefreshIntent.IF_STALE, requireDecisionGeneration = oldBinding)
            advanceTimeBy(1_000L)
            val newBinding = coordinator.onIdentityChanged(ownerFence(OWNER)).boundGeneration()
            coordinator.refresh(RefreshIntent.IF_STALE, requireDecisionGeneration = newBinding)
            coordinator.refresh(RefreshIntent.FORCE_PREMIUM, requireDecisionGeneration = oldBinding)
            advanceTimeBy(29_000L)
            runCurrent()
            assertEquals("stale work strengthened the live binding's retry", listOf(false, false), modes)
            assertEquals(PremiumAccessState.FreeConfirmed, coordinator.state.value.state)
        } finally {
            processJob.cancel()
        }
    }

    @Test
    fun aScheduledCallbackForARetiredEpoch_cannotQueryOrRearm() = runTest {
        val store = FakeStore(ids())
        var fetches = 0
        val source = FakeSource {
            fetches += 1
            answer(EntitlementsOutcome.Pending(krxVisible = false, retryAfterSeconds = 30L))
        }
        val coordinator = build(store, source)
        try {
            coordinator.onIdentityChanged(ownerFence(OWNER)) // first binding owns probe epoch 1
            coordinator.refresh(RefreshIntent.FORCE_PREMIUM)
            advanceTimeBy(1_000L)
            source.identity = null
            coordinator.onSignedOut(ownerFence(OWNER))
            // Model a callback already delivered when cancellation arrives. SCHEDULED bypasses
            // the floor, but must still validate the epoch captured when the timer was armed.
            coordinator.refresh(
                RefreshIntent.FORCE_PREMIUM,
                origin = QueryOrigin.SCHEDULED,
                requireProbeEpoch = 1L
            )
            advanceTimeBy(30_000L)
            runCurrent()
            assertEquals("scheduled origin bypassed the binding lifetime check", 1, fetches)
            assertEquals(OwnedPremiumAccess(), coordinator.state.value)
        } finally {
            processJob.cancel()
        }
    }

    // --- refusal re-check and the rejection ledger (L-4e E4a) --------------------------------------------------------------

    private suspend fun PremiumAccessCoordinator.owed(): RefreshIntent? = recheckDiagnostics().owedIntent

    /**
     * [runTest] that ends the coordinators' shared job however the body ends (L-4e E4a). A refusal kept for an unreadable identity
     * re-checks until the identity reads; a failing assertion that skipped the cancel would leave that running, and the test would
     * hang in its own cleanup instead of failing.
     */
    private fun refusalTest(body: suspend TestScope.() -> Unit) = runTest {
        try {
            body()
        } finally {
            processJob.cancel()
        }
    }

    /** A refusal for the standing grant whose live identity cannot be read changes nothing, and asks again at premium strength. */
    @Test
    fun anUndecidableRefusal_changesNothing_andAsksAgainAtPremiumStrengthAfterTheFloor() = refusalTest {
        var outcome: EntitlementsOutcome = EntitlementsOutcome.StableActive(krxVisible = false)
        val g = granted(next = { outcome })
        val state = g.coordinator.state.value
        val record = g.store.record
        val purges = g.purger.calls.size
        val revision = g.coordinator.accessSnapshot.revision
        val fetches = g.fetches()
        val fresh = g.freshFetches()

        g.source.identity = null
        g.coordinator.onTopicRejected(g.grant, PREMIUM_REFUSAL)
        runCurrent()
        assertEquals(state, g.coordinator.state.value)
        assertEquals(record, g.store.record)
        assertEquals(purges, g.purger.calls.size)
        assertEquals("판정 불가 보존이 snapshot 을 바꿨다", revision, g.coordinator.accessSnapshot.revision)
        assertEquals(RefreshIntent.FORCE_PREMIUM, g.coordinator.owed())
        val view = g.coordinator.rejectionView(g.grant)
        assertEquals(emptyList<Long>(), view.pendingOrders)
        assertTrue("판정 불가 보존이 인계로 기록되지 않았다", view.latestCurrent != null)
        assertEquals(view.latestReported, view.latestCurrent)

        advanceTimeBy(4_990)
        runCurrent()
        assertEquals("floor 전에 재조회했다", fetches, g.fetches())
        g.source.identity = EntitlementsIdentity(OWNER, 1L)
        outcome = EntitlementsOutcome.StableInactive(krxVisible = false)
        val ends = g.coordinator.accessSnapshot.lastUserEnd?.sequence ?: 0L
        advanceTimeBy(20)
        runCurrent()
        assertEquals(fetches + 1, g.fetches())
        assertEquals("재조회가 premium 강도가 아니었다", fresh + 1, g.freshFetches())
        assertEquals(PremiumAccessState.FreeConfirmed, g.coordinator.state.value.state)
        assertTrue("손실이 USER 종료로 기록되지 않았다", (g.coordinator.accessSnapshot.lastUserEnd?.sequence ?: 0L) > ends)
        assertNull(g.coordinator.owed())
        processJob.cancel()
    }

    @Test
    fun anUndecidableRefusalAnsweredPremiumRequired_isARejection() = refusalTest {
        var outcome: EntitlementsOutcome = EntitlementsOutcome.StableActive(krxVisible = false)
        val g = granted(next = { outcome })
        g.source.identity = null
        g.coordinator.onTopicRejected(g.grant, PREMIUM_REFUSAL)
        g.source.identity = EntitlementsIdentity(OWNER, 1L)
        outcome = EntitlementsOutcome.PremiumRequired
        advanceTimeBy(5_010)
        runCurrent()
        assertEquals(PremiumAccessState.Rejected, g.coordinator.state.value.state)
        processJob.cancel()
    }

    /**
     * Answered active with the whole context held: the latched grant is re-approved once with a new token in the same context,
     * the demand is settled and nothing more is asked (L-4e E4b; E4a kept the token here).
     */
    @Test
    fun anUndecidableRefusalAnsweredActive_settlesTheDemand_andReapprovesWithANewToken() = refusalTest {
        val g = granted()
        g.source.identity = null
        g.coordinator.onTopicRejected(g.grant, PREMIUM_REFUSAL)
        val taken = g.coordinator.rejectionView(g.grant)
        val revision = g.coordinator.accessSnapshot.revision
        g.source.identity = EntitlementsIdentity(OWNER, 1L)
        advanceTimeBy(5_010)
        runCurrent()
        val fetches = g.fetches()
        assertNull(g.coordinator.owed())
        assertEquals(PremiumAccessState.PremiumConfirmed, g.coordinator.state.value.state)
        assertTrue("재승인이 게시되지 않았다", g.coordinator.accessSnapshot.revision > revision)
        val reapproved = checkNotNull(g.coordinator.accessSnapshot.facts.token)
        assertNotEquals("재승인이 토큰을 바꾸지 않았다", g.grant, reapproved)
        assertTrue("같은 문맥의 재승인이 standing 이 아니다", g.coordinator.accessSnapshot.facts.tokenStanding)
        val result = g.coordinator.topicGrantResult()
        assertEquals(reapproved, checkNotNull(result.fence).grant)
        val cause = result.cause as TopicGrantCause.RefusalReapproval
        assertEquals(g.grant, cause.from)
        assertEquals(taken.latestCurrent, cause.refusalOrder)
        assertTrue("거부 전에 시작한 조회가 재승인했다", cause.queryOrder > checkNotNull(taken.latestReported))
        assertEquals("옛 grant 의 요약이 남았다", TopicRejectionView(emptyList(), null, null), g.coordinator.rejectionView(g.grant))

        advanceTimeBy(120_000)
        runCurrent()
        assertEquals("해소된 뒤 또 물었다", fetches, g.fetches())
        assertEquals("다시 회전했다", reapproved, g.coordinator.issuedGrant())
        assertEquals(cause, g.coordinator.topicGrantResult().cause)
    }

    /** A refusal reported and dropped while the approving query ran blocks that answer and keeps the demand; a later query issues. */
    @Test
    fun aRefusalReportedDuringTheQuery_blocksItsReapproval_andALaterQueryIssuesIt() = refusalTest {
        refusalDuringTheQuery(AccessOrderSequence(), between = {})
    }

    /**
     * The same, with the token provider taking numbers from the shared order at every step (S1 recovery signal §3): numbers it
     * takes only add gaps, so the query still started before the refusal and nothing re-numbers it.
     */
    @Test
    fun providerNumbersBetweenEveryStep_changeNoRefusalComparison() = refusalTest {
        val orders = AccessOrderSequence()
        refusalDuringTheQuery(orders, between = { repeat(3) { orders.next() } })
    }

    private suspend fun TestScope.refusalDuringTheQuery(orders: AccessOrderSequence, between: () -> Unit) {
        var gate: CompletableDeferred<Unit>? = null
        val g = granted(fetchGate = { between(); gate.also { gate = null } }, orders = orders)
        between()
        g.source.identity = null
        g.coordinator.onTopicRejected(g.grant, PREMIUM_REFUSAL)
        between()
        g.source.identity = EntitlementsIdentity(OWNER, 1L)
        val parked = CompletableDeferred<Unit>()
        gate = parked
        advanceTimeBy(5_010)
        runCurrent()
        val fetches = g.fetches()
        between()
        g.coordinator.abandonRejection(g.coordinator.reserveRejection(g.grant, PREMIUM_REFUSAL))
        between()
        parked.complete(Unit)
        runCurrent()
        assertEquals("뒤에 보고된 거부 앞의 조회로 회전했다", g.grant, g.coordinator.issuedGrant())
        assertEquals("막힌 답이 요구를 지웠다", RefreshIntent.FORCE_PREMIUM, g.coordinator.owed())

        advanceTimeBy(4_990)
        runCurrent()
        assertEquals("floor 전에 다시 물었다", fetches, g.fetches())
        advanceTimeBy(20)
        runCurrent()
        assertEquals(fetches + 1, g.fetches())
        assertNotEquals("뒤에 시작한 조회가 재승인하지 않았다", g.grant, g.coordinator.issuedGrant())
        assertNull(g.coordinator.owed())
    }

    /** An answer to a query that did not ask for premium issues nothing and leaves the demand for the one that did. */
    @Test
    fun anAnswerThatDidNotAskForPremium_leavesTheGrantAndTheDemand() = refusalTest {
        var gate: CompletableDeferred<Unit>? = null
        val g = granted(fetchGate = { gate.also { gate = null } })
        g.source.identity = null
        g.coordinator.onTopicRejected(g.grant, PREMIUM_REFUSAL)
        g.source.identity = EntitlementsIdentity(OWNER, 1L)
        val parked = CompletableDeferred<Unit>()
        gate = parked
        advanceTimeBy(5_010)
        runCurrent()
        val fetches = g.fetches()
        val entitlements = launch { g.coordinator.refresh(RefreshIntent.FORCE_ENTITLEMENTS) }
        runCurrent()
        assertTrue(entitlements.isCompleted)
        assertEquals("FORCE_ENTITLEMENTS 조회가 돌지 않았다", fetches + 1, g.fetches())
        assertEquals("premium 을 묻지 않은 답으로 회전했다", g.grant, g.coordinator.issuedGrant())
        assertEquals(RefreshIntent.FORCE_PREMIUM, g.coordinator.owed())

        parked.complete(Unit)
        runCurrent()
        assertNotEquals(g.grant, g.coordinator.issuedGrant())
        assertNull(g.coordinator.owed())
    }

    @Test
    fun aBlockedWeakAnswerFollowedByCancellation_rearmsThePremiumDemand() = refusalTest {
        var gate: CompletableDeferred<Unit>? = null
        val g = granted(fetchGate = { gate.also { gate = null } })
        g.source.identity = null
        g.coordinator.onTopicRejected(g.grant, PREMIUM_REFUSAL)
        g.source.identity = EntitlementsIdentity(OWNER, 1L)

        val parked = CompletableDeferred<Unit>()
        gate = parked
        advanceTimeBy(5_010)
        runCurrent()
        val running = g.coordinator.recheckDiagnostics().inFlightOrders.single()

        g.coordinator.refresh(RefreshIntent.FORCE_ENTITLEMENTS)
        runCurrent()
        assertEquals(
            "막힌 약한 답이 실행 중인 premium 조회를 끊었다",
            listOf(running),
            g.coordinator.recheckDiagnostics().inFlightOrders
        )
        assertEquals(g.grant, g.coordinator.accessSnapshot.facts.token)
        assertEquals(RefreshIntent.FORCE_PREMIUM, g.coordinator.owed())

        val fetches = g.fetches()
        parked.cancel()
        runCurrent()
        assertTrue(g.coordinator.recheckDiagnostics().inFlightOrders.isEmpty())
        assertEquals(RefreshIntent.FORCE_PREMIUM, g.coordinator.owed())

        advanceTimeBy(4_999)
        runCurrent()
        assertEquals("취소 뒤 재시도가 floor를 앞당겼다", fetches, g.fetches())
        advanceTimeBy(1)
        runCurrent()
        assertEquals("취소 뒤 요구가 다시 실행되지 않았다", fetches + 1, g.fetches())
        assertNotEquals(g.grant, g.coordinator.accessSnapshot.facts.token)
        assertNull(g.coordinator.owed())
    }

    /** A premium query answered pending keeps the grant it had, but approves nothing: no re-approval until an active answer. */
    @Test
    fun aPendingAnswerToAPremiumQuery_issuesNothing() = refusalTest {
        var outcome: EntitlementsOutcome = EntitlementsOutcome.StableActive(krxVisible = false)
        val g = granted(next = { outcome })
        g.source.identity = null
        g.coordinator.onTopicRejected(g.grant, PREMIUM_REFUSAL)
        g.source.identity = EntitlementsIdentity(OWNER, 1L)
        outcome = EntitlementsOutcome.Pending(krxVisible = false)
        val fetches = g.fetches()
        advanceTimeBy(5_010)
        runCurrent()
        assertEquals(fetches + 1, g.fetches())
        assertEquals(PremiumAccessState.PremiumConfirmed, g.coordinator.state.value.state)
        assertEquals("pending 답으로 재승인했다", g.grant, g.coordinator.accessSnapshot.facts.token)
        assertEquals(RefreshIntent.FORCE_PREMIUM, g.coordinator.owed())

        outcome = EntitlementsOutcome.StableActive(krxVisible = false)
        advanceTimeBy(20_000)
        runCurrent()
        assertNotEquals(g.grant, g.coordinator.issuedGrant())
        assertNull(g.coordinator.owed())
    }

    /**
     * A re-approval checked again after the decision is published: a live identity that moved, or a record that cannot be read at
     * that last check, issues nothing, keeps the grant and its history, and leaves the demand for a later query.
     */
    @Test
    fun aReapprovalWhoseLastCheckFails_issuesNothing_andKeepsWhatIsOwed() = refusalTest {
        for (failure in listOf("identity", "record")) {
            var gate: CompletableDeferred<Unit>? = null
            val g = granted(fetchGate = { gate.also { gate = null } })
            g.source.identity = null
            g.coordinator.onTopicRejected(g.grant, PREMIUM_REFUSAL)
            val taken = g.coordinator.rejectionView(g.grant)
            g.source.identity = EntitlementsIdentity(OWNER, 1L)
            val parked = CompletableDeferred<Unit>()
            gate = parked
            advanceTimeBy(5_010)
            runCurrent()
            // Held at the answer's own read, so the change lands after the checks the answer passed and before the last one.
            val held = CompletableDeferred<Unit>()
            if (failure == "identity") g.source.identityGate = held else g.store.blockNextLoadOn = held
            parked.complete(Unit)
            runCurrent()
            if (failure == "identity") g.source.identity = EntitlementsIdentity(OWNER, 2L) else g.store.failNextLoad = true
            held.complete(Unit)
            runCurrent()
            assertEquals("$failure: 답이 결정되지 않았다", PremiumAccessState.PremiumConfirmed, g.coordinator.state.value.state)
            assertEquals("$failure: 마지막 검사가 실패했는데 회전했다", g.grant, g.coordinator.accessSnapshot.facts.token)
            assertEquals("$failure: 실패한 검사가 요약을 퇴역시켰다", taken, g.coordinator.rejectionView(g.grant))
            assertEquals("$failure: 요구를 지웠다", RefreshIntent.FORCE_PREMIUM, g.coordinator.owed())

            g.source.identity = EntitlementsIdentity(OWNER, 1L)
            advanceTimeBy(20_000)
            runCurrent()
            assertNotEquals("$failure: 뒤의 조회가 재승인하지 않았다", g.grant, g.coordinator.issuedGrant())
            assertNull(g.coordinator.owed())
            processJob.children.forEach { it.cancel() }
        }
    }

    /** A user hold that stands and goes while the approving query runs leaves an invalidation behind: that answer issues nothing. */
    @Test
    fun aUserHoldThatCameAndWentDuringTheQuery_blocksItsReapproval() = refusalTest {
        var gate: CompletableDeferred<Unit>? = null
        var outcome: EntitlementsOutcome = EntitlementsOutcome.StableActive(krxVisible = false)
        val g = granted(next = { outcome }, fetchGate = { gate.also { gate = null } })
        g.source.identity = null
        g.coordinator.onTopicRejected(g.grant, PREMIUM_REFUSAL)
        g.source.identity = EntitlementsIdentity(OWNER, 1L)
        val approving = CompletableDeferred<Unit>()
        gate = approving
        advanceTimeBy(5_010)
        runCurrent()
        val invalidations = g.coordinator.accessSnapshot.userInvalidations

        // Another query answers a loss the record cannot confirm: a USER hold. Its recovery then finds a different live session and
        // releases it as stale, with the context unchanged.
        val losing = CompletableDeferred<Unit>()
        gate = losing
        val other = launch { g.coordinator.refresh(RefreshIntent.FORCE_ENTITLEMENTS) }
        runCurrent()
        outcome = EntitlementsOutcome.StableInactive(krxVisible = false)
        g.store.failNextLoad = true
        g.source.identity = EntitlementsIdentity(OWNER, 2L)
        losing.complete(Unit)
        runCurrent()
        assertTrue(other.isCompleted)
        assertTrue("무효화가 남지 않았다", g.coordinator.accessSnapshot.userInvalidations > invalidations)
        assertTrue("보류가 풀리지 않았다", g.coordinator.accessSnapshot.facts.userAllowed)

        g.source.identity = EntitlementsIdentity(OWNER, 1L)
        outcome = EntitlementsOutcome.StableActive(krxVisible = false)
        approving.complete(Unit)
        runCurrent()
        assertEquals(PremiumAccessState.PremiumConfirmed, g.coordinator.state.value.state)
        assertEquals("무효화를 지난 답이 재승인했다", g.grant, g.coordinator.accessSnapshot.facts.token)
        assertEquals(RefreshIntent.FORCE_PREMIUM, g.coordinator.owed())

        advanceTimeBy(20_000)
        runCurrent()
        assertNotEquals("무효화 뒤에 시작한 조회가 재승인하지 않았다", g.grant, g.coordinator.issuedGrant())
    }

    /**
     * A premium refusal still on its way is owed: an answer landing meanwhile blocks and keeps a demand it would otherwise settle.
     * Without a demand it adds none; the refusal's own hand-over owns what follows, and dropping it leaves nothing owed.
     */
    @Test
    fun aPremiumRefusalOnItsWay_keepsADemand_butAddsNone() = refusalTest {
        val withDemand = granted()
        withDemand.source.identity = null
        withDemand.coordinator.onTopicRejected(withDemand.grant, KRX_REFUSAL)
        withDemand.source.identity = EntitlementsIdentity(OWNER, 1L)
        val onItsWay = withDemand.coordinator.reserveRejection(withDemand.grant, PREMIUM_REFUSAL)
        advanceTimeBy(5_010)
        runCurrent()
        assertEquals(withDemand.grant, withDemand.coordinator.issuedGrant())
        assertEquals("처리 중인 premium 거부가 있는데 요구를 지웠다", RefreshIntent.FORCE_PREMIUM, withDemand.coordinator.owed())
        withDemand.coordinator.abandonRejection(onItsWay)
        advanceTimeBy(20_000)
        runCurrent()
        assertNull("버린 거부가 요구로 남았다", withDemand.coordinator.owed())
        assertEquals("버린 거부로 회전했다", withDemand.grant, withDemand.coordinator.issuedGrant())
        processJob.children.forEach { it.cancel() }

        val without = granted()
        val reserved = without.coordinator.reserveRejection(without.grant, PREMIUM_REFUSAL)
        without.coordinator.refresh(RefreshIntent.FORCE_PREMIUM)
        runCurrent()
        assertNull("demand 없는 요구가 demand 를 만들었다", without.coordinator.owed())
        assertEquals(without.grant, without.coordinator.issuedGrant())
        without.source.identity = null
        without.coordinator.onTopicRejected(reserved)
        assertEquals(RefreshIntent.FORCE_PREMIUM, without.coordinator.owed())
        without.source.identity = EntitlementsIdentity(OWNER, 1L)
        advanceTimeBy(20_000)
        runCurrent()
        assertNotEquals(without.grant, without.coordinator.issuedGrant())
        assertNull(without.coordinator.owed())
    }

    /**
     * An approving answer held as a capability candidate and resolved later, with the context unchanged: the resolution issues
     * nothing, but it does not settle what the refusal is owed either, and the query that follows re-approves.
     */
    @Test
    fun aHeldActiveAnswerResolvedInTheSameContext_keepsTheDemandForTheNextQuery() = refusalTest {
        var gate: CompletableDeferred<Unit>? = null
        val g = granted(fetchGate = { gate.also { gate = null } })
        assertEquals(KrxCapabilityState.HIDDEN, g.coordinator.krx.value)
        g.source.identity = null
        g.coordinator.onTopicRejected(g.grant, PREMIUM_REFUSAL)
        g.source.identity = EntitlementsIdentity(OWNER, 1L)
        val parked = CompletableDeferred<Unit>()
        gate = parked
        advanceTimeBy(5_010)
        runCurrent()
        g.store.failNextLoad = true
        g.source.identity = null
        parked.complete(Unit)
        runCurrent()
        assertTrue(
            "답이 후보로 보류되지 않았다",
            TopicAccessBlock.LOSS_CANDIDATE in g.coordinator.accessSnapshot.facts.capabilityBlocks
        )
        val fence = g.store.record.fence()

        g.source.identity = EntitlementsIdentity(OWNER, 1L)
        advanceTimeBy(2_010)
        runCurrent()
        assertFalse(TopicAccessBlock.LOSS_CANDIDATE in g.coordinator.accessSnapshot.facts.capabilityBlocks)
        assertEquals("후보 해소가 문맥을 바꿨다", fence, g.store.record.fence())
        assertEquals("후보 해소가 회전했다", g.grant, g.coordinator.accessSnapshot.facts.token)
        assertEquals("후보 해소가 요구를 지웠다", RefreshIntent.FORCE_PREMIUM, g.coordinator.owed())

        advanceTimeBy(20_000)
        runCurrent()
        assertNotEquals("다음 조회가 재승인하지 않았다", g.grant, g.coordinator.issuedGrant())
        assertNull(g.coordinator.owed())
    }

    /** A capability hold made for a grant later re-approved is still that grant's: it resolves instead of being released as stale. */
    @Test
    fun aCapabilityHoldForAReapprovedGrant_isResolvedNotReleased() = refusalTest {
        val g = granted(krxVisible = true)
        g.source.identity = null
        g.coordinator.onTopicRejected(g.grant, PREMIUM_REFUSAL)
        g.store.failNextLoad = true
        g.coordinator.onTopicRejected(g.grant, KRX_REFUSAL)
        advanceTimeBy(3_000)
        g.source.identity = EntitlementsIdentity(OWNER, 1L)
        advanceTimeBy(1_990)
        runCurrent()
        assertTrue("보류가 서지 않았다", TopicAccessBlock.LOSS_CANDIDATE in g.coordinator.accessSnapshot.facts.capabilityBlocks)
        assertEquals(g.grant, g.coordinator.accessSnapshot.facts.token)
        val epoch = g.store.record.krxCapabilityEpoch

        advanceTimeBy(4_000)
        runCurrent()
        // Resolved before the re-approval, the KRX loss would have moved the context and left nothing to re-approve: a new token
        // together with the loss applied means the hold outlived the re-approval and was then resolved.
        assertNotEquals("보류가 선 채 재승인하지 않았다", g.grant, g.coordinator.accessSnapshot.facts.token)
        assertFalse(TopicAccessBlock.LOSS_CANDIDATE in g.coordinator.accessSnapshot.facts.capabilityBlocks)
        // Released as stale, the hold would leave the capability as it was; resolved, the loss rotates its epoch.
        assertNotEquals("재승인이 옛 grant 의 보류를 stale 로 풀었다", epoch, g.store.record.krxCapabilityEpoch)
    }

    @Test
    fun aCapabilityCandidate_survivesTwoReapprovals() = refusalTest {
        val g = granted(krxVisible = true)
        val original = checkNotNull(g.coordinator.topicGrant())
        val oldUse = checkNotNull(g.coordinator.accessSnapshot.acquireUse(original))
        val epoch = g.store.record.krxCapabilityEpoch

        g.source.identity = null
        g.coordinator.onTopicRejected(g.grant, PREMIUM_REFUSAL)
        g.store.failNextLoad = true
        g.coordinator.onTopicRejected(g.grant, KRX_REFUSAL)

        // Candidate recovery retries at 0, 2, 6 and 14 seconds.
        advanceTimeBy(4_990)
        runCurrent()
        assertEquals(1, g.coordinator.heldLossCandidateCount())
        g.source.identity = EntitlementsIdentity(OWNER, 1L)
        advanceTimeBy(20)
        runCurrent()

        val first = checkNotNull(g.coordinator.accessSnapshot.facts.token)
        assertNotEquals(g.grant, first)
        assertEquals(1, g.coordinator.heldLossCandidateCount())
        assertEquals(epoch, g.store.record.krxCapabilityEpoch)
        // Checked before the next pull: publication alone ends the old use.
        assertFalse(g.coordinator.accessSnapshot.admitsUse(oldUse))
        assertEquals(
            g.grant,
            (g.coordinator.topicGrantResult().cause as TopicGrantCause.RefusalReapproval).from
        )

        g.source.identity = null
        g.coordinator.onTopicRejected(first, PREMIUM_REFUSAL)
        advanceTimeBy(4_990)
        runCurrent()
        assertEquals(1, g.coordinator.heldLossCandidateCount())
        g.source.identity = EntitlementsIdentity(OWNER, 1L)
        advanceTimeBy(20)
        runCurrent()

        val second = checkNotNull(g.coordinator.accessSnapshot.facts.token)
        assertNotEquals(first, second)
        assertEquals(1, g.coordinator.heldLossCandidateCount())
        assertEquals(epoch, g.store.record.krxCapabilityEpoch)
        assertEquals(
            first,
            (g.coordinator.topicGrantResult().cause as TopicGrantCause.RefusalReapproval).from
        )
        assertNull(g.coordinator.owed())

        advanceTimeBy(4_000)
        runCurrent()
        assertEquals(0, g.coordinator.heldLossCandidateCount())
        assertNotEquals(
            "두 번째 회전이 최초 후보를 stale로 해제했다",
            epoch,
            g.store.record.krxCapabilityEpoch
        )
        assertEquals(TopicGrantCause.Context, g.coordinator.topicGrantResult().cause)
    }

    /** After a re-approval the replaced grant's late refusal is discarded; a refusal for the new grant is re-approved in turn. */
    @Test
    fun aLateRefusalForTheReplacedGrant_isDiscarded_andTheNewGrantCanBeReapprovedAgain() = refusalTest {
        val g = granted()
        g.source.identity = null
        g.coordinator.onTopicRejected(g.grant, PREMIUM_REFUSAL)
        g.source.identity = EntitlementsIdentity(OWNER, 1L)
        advanceTimeBy(5_010)
        runCurrent()
        val first = g.coordinator.issuedGrant()
        assertNotEquals(g.grant, first)
        val fetches = g.fetches()

        g.coordinator.onTopicRejected(g.grant, PREMIUM_REFUSAL)
        runCurrent()
        assertEquals("옛 grant 의 늦은 거부가 결정됐다", PremiumAccessState.PremiumConfirmed, g.coordinator.state.value.state)
        assertNull(g.coordinator.owed())
        assertEquals(TopicRejectionView(emptyList(), null, null), g.coordinator.rejectionView(first))
        advanceTimeBy(60_000)
        runCurrent()
        assertEquals("옛 grant 의 늦은 거부가 조회를 만들었다", fetches, g.fetches())
        assertEquals(first, g.coordinator.issuedGrant())

        g.source.identity = null
        g.coordinator.onTopicRejected(first, PREMIUM_REFUSAL)
        g.source.identity = EntitlementsIdentity(OWNER, 1L)
        advanceTimeBy(5_010)
        runCurrent()
        val second = g.coordinator.topicGrantResult()
        assertNotEquals(first, checkNotNull(second.fence).grant)
        assertEquals(first, (second.cause as TopicGrantCause.RefusalReapproval).from)
    }

    /**
     * Blocked right after an authentication stop is lifted, when the stop left the refusal's re-query unarmed and the schedule's
     * attempts at zero: the retry still waits the default floor instead of asking again at once.
     */
    @Test
    fun aBlockedAnswerAfterAnAuthenticationStop_stillWaitsTheFloor() = refusalTest {
        var gate: CompletableDeferred<Unit>? = null
        var outcome: EntitlementsOutcome = EntitlementsOutcome.StableActive(krxVisible = false)
        val g = granted(next = { outcome }, fetchGate = { gate.also { gate = null } })
        outcome = EntitlementsOutcome.Indeterminate(IndeterminateReason.AUTHENTICATION)
        g.coordinator.refresh(RefreshIntent.FORCE_ENTITLEMENTS)
        runCurrent()
        val stopped = g.fetches()
        g.source.identity = null
        g.coordinator.onTopicRejected(g.grant, PREMIUM_REFUSAL)
        g.source.identity = EntitlementsIdentity(OWNER, 1L)
        outcome = EntitlementsOutcome.StableActive(krxVisible = false)
        advanceTimeBy(5_010)
        runCurrent()
        assertEquals("AUTH 정지 중에 스스로 다시 물었다", stopped, g.fetches())

        val parked = CompletableDeferred<Unit>()
        gate = parked
        launch { g.coordinator.refresh(RefreshIntent.FORCE_PREMIUM) }
        runCurrent()
        val fetches = g.fetches()
        assertEquals(stopped + 1, fetches)
        g.coordinator.abandonRejection(g.coordinator.reserveRejection(g.grant, PREMIUM_REFUSAL))
        parked.complete(Unit)
        runCurrent()
        assertEquals(g.grant, g.coordinator.accessSnapshot.facts.token)
        assertEquals(RefreshIntent.FORCE_PREMIUM, g.coordinator.owed())

        advanceTimeBy(4_990)
        runCurrent()
        assertEquals("막힌 답의 재시도가 floor 없이 다시 물었다", fetches, g.fetches())
        advanceTimeBy(20)
        runCurrent()
        assertEquals(fetches + 1, g.fetches())
        assertNotEquals(g.grant, g.coordinator.issuedGrant())
        assertNull(g.coordinator.owed())
    }

    /** A re-approval blocked again and again is one requirement retried along the schedule's ladder, not restarted each time. */
    @Test
    fun aRepeatedlyBlockedReapproval_backsOffAlongTheSchedule() = refusalTest {
        val g = granted()
        g.source.identity = null
        val start = testScheduler.currentTime
        g.coordinator.onTopicRejected(g.grant, KRX_REFUSAL)
        g.source.identity = EntitlementsIdentity(OWNER, 1L)
        // Never handed over: every answer finds a premium refusal still on its way.
        g.coordinator.reserveRejection(g.grant, PREMIUM_REFUSAL)
        val fetches = g.fetches()
        val at = mutableListOf<Long>()
        repeat(60) {
            advanceTimeBy(1_000)
            runCurrent()
            if (g.fetches() > fetches + at.size) at += testScheduler.currentTime - start
        }
        // The refusal's floor, then the schedule's attempts: 5 s, 10 s, 20 s after each blocked answer.
        assertEquals("막힌 답의 재시도가 사다리를 따르지 않았다: $at", listOf(5_000L, 10_000L, 20_000L, 40_000L), at)
        assertEquals(RefreshIntent.FORCE_PREMIUM, g.coordinator.owed())
        assertEquals(g.grant, g.coordinator.issuedGrant())
    }

    /** Cancelled while the re-approval's last check is suspended: the issue is completed as a whole, and what is owed settles. */
    @Test
    fun aQueryCancelledDuringTheLastCheck_stillCompletesTheIssueWhole() = refusalTest {
        var gate: CompletableDeferred<Unit>? = null
        val g = granted(fetchGate = { gate.also { gate = null } })
        g.source.identity = null
        g.coordinator.onTopicRejected(g.grant, PREMIUM_REFUSAL)
        g.source.identity = EntitlementsIdentity(OWNER, 1L)
        advanceTimeBy(5_000)
        val parked = CompletableDeferred<Unit>()
        gate = parked
        val caller = launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
            g.coordinator.refresh(RefreshIntent.FORCE_PREMIUM)
        }
        runCurrent()
        val answering = CompletableDeferred<Unit>()
        g.store.blockNextLoadOn = answering
        parked.complete(Unit)
        runCurrent()
        val lastCheck = CompletableDeferred<Unit>()
        g.store.blockNextLoadOn = lastCheck
        answering.complete(Unit)
        runCurrent()
        caller.cancel()
        runCurrent()
        lastCheck.complete(Unit)
        runCurrent()

        val facts = g.coordinator.accessSnapshot.facts
        val reapproved = checkNotNull(facts.token)
        assertNotEquals("취소가 발급을 막았다", g.grant, reapproved)
        assertTrue(facts.tokenStanding)
        assertEquals(TopicRejectionView(emptyList(), null, null), g.coordinator.rejectionView(g.grant))
        val result = g.coordinator.topicGrantResult()
        assertEquals(reapproved, checkNotNull(result.fence).grant)
        assertEquals(g.grant, (result.cause as TopicGrantCause.RefusalReapproval).from)

        advanceTimeBy(60_000)
        runCurrent()
        assertNull("취소 뒤 요구가 해소되지 않았다", g.coordinator.owed())
        assertEquals("취소 뒤 다시 회전했다", reapproved, g.coordinator.issuedGrant())
    }

    @Test
    fun anUndecidableKrxRefusal_asksAtEntitlementsStrength() = refusalTest {
        val g = granted()
        val fresh = g.freshFetches()
        val fetches = g.fetches()
        g.source.identity = null
        g.coordinator.onTopicRejected(g.grant, KRX_REFUSAL)
        assertEquals(RefreshIntent.FORCE_ENTITLEMENTS, g.coordinator.owed())
        g.source.identity = EntitlementsIdentity(OWNER, 1L)
        advanceTimeBy(5_010)
        runCurrent()
        assertEquals(fetches + 1, g.fetches())
        assertEquals("KRX 거부가 premium 강도로 물었다", fresh, g.freshFetches())
        processJob.cancel()
    }

    @Test
    fun aRefusalFromAnotherLiveSession_isDiscarded_andAsksNothing() = refusalTest {
        val g = granted()
        val fetches = g.fetches()
        g.source.identity = EntitlementsIdentity(OWNER, 2L)
        g.coordinator.onTopicRejected(g.grant, PREMIUM_REFUSAL)
        advanceTimeBy(120_000)
        runCurrent()
        assertNull(g.coordinator.owed())
        assertEquals(fetches, g.fetches())
        val view = g.coordinator.rejectionView(g.grant)
        assertNull("stale 거부가 인계로 기록됐다", view.latestCurrent)
        assertTrue("보고된 거부의 순서가 남지 않았다", view.latestReported != null)
        processJob.cancel()
    }

    @Test
    fun aThrowingIdentityRead_isKeptLikeAnUnreadableOne_butCancellationStillThrows() = refusalTest {
        val g = granted()
        g.source.identityFailure = java.io.IOException("identity")
        assertTrue(runCatching { g.coordinator.onTopicRejected(g.grant, PREMIUM_REFUSAL) }.isSuccess)
        assertEquals(RefreshIntent.FORCE_PREMIUM, g.coordinator.owed())
        assertTrue(g.coordinator.rejectionView(g.grant).latestCurrent != null)

        val c = granted()
        c.source.identityFailure = kotlinx.coroutines.CancellationException("identity read cancelled")
        val thrown = runCatching { c.coordinator.onTopicRejected(c.grant, PREMIUM_REFUSAL) }.exceptionOrNull()
        assertTrue("취소가 전파되지 않았다: $thrown", thrown is kotlinx.coroutines.CancellationException)
        assertNull(c.coordinator.owed())
        assertEquals(TopicRejectionView(emptyList(), c.coordinator.rejectionView(c.grant).latestReported, null), c.coordinator.rejectionView(c.grant))
        processJob.cancel()
    }

    /** Several undecidable refusals at once leave one demand and one query, behind the schedule's backoff. */
    @Test
    fun repeatedUndecidableRefusals_leaveOneQueryBehindTheBackoff() = refusalTest {
        val g = granted()
        val fetches = g.fetches()
        g.source.identity = null
        repeat(3) { g.coordinator.onTopicRejected(g.grant, PREMIUM_REFUSAL) }
        g.source.identity = EntitlementsIdentity(OWNER, 1L)
        advanceTimeBy(9_990)
        runCurrent()
        assertEquals("backoff 전에 물었다", fetches, g.fetches())
        advanceTimeBy(20)
        runCurrent()
        assertEquals(fetches + 1, g.fetches())
        advanceTimeBy(120_000)
        runCurrent()
        assertEquals("반복 거부가 조회를 늘렸다", fetches + 1, g.fetches())
        processJob.cancel()
    }

    @Test
    fun strengthsJoinWithoutWeakening_andRefusalsNotAboutAccessLeaveNothing() = refusalTest {
        val a = granted()
        a.source.identity = null
        a.coordinator.onTopicRejected(a.grant, PREMIUM_REFUSAL)
        a.coordinator.onTopicRejected(a.grant, KRX_REFUSAL)
        assertEquals("KRX 거부가 premium demand 를 약화했다", RefreshIntent.FORCE_PREMIUM, a.coordinator.owed())
        // The coordinators share one scheduler: each identity comes back so its demand ends before the next is set up.
        a.source.identity = EntitlementsIdentity(OWNER, 1L)

        val b = granted()
        b.source.identity = null
        b.coordinator.onTopicRejected(b.grant, KRX_REFUSAL)
        b.coordinator.onTopicRejected(b.grant, PREMIUM_REFUSAL)
        assertEquals(RefreshIntent.FORCE_PREMIUM, b.coordinator.owed())
        b.source.identity = EntitlementsIdentity(OWNER, 1L)

        val c = granted()
        c.source.identity = null
        c.coordinator.onTopicRejected(c.grant, KRX_REFUSAL + PREMIUM_REFUSAL)
        assertEquals("혼합 거부가 premium 우선이 아니었다", RefreshIntent.FORCE_PREMIUM, c.coordinator.owed())
        c.source.identity = EntitlementsIdentity(OWNER, 1L)

        val d = granted()
        d.source.identity = null
        d.coordinator.onTopicRejected(d.grant, emptyList())
        d.coordinator.onTopicRejected(d.grant, listOf(TopicRejectionReason.TOPICS_DISABLED))
        assertNull(d.coordinator.owed())
        assertEquals(TopicRejectionView(emptyList(), null, null), d.coordinator.rejectionView(d.grant))
        processJob.cancel()
    }

    /**
     * A query that started before a refusal does not answer it; a query that starts after does. With a demand already owed, a
     * new undecidable refusal takes a new order, so the query running for the old one does not settle it (L-4e E4a §3.2).
     *
     * The running query is a caller's, started the instant the first refusal's floor lapses and ahead of its timer, which then
     * stands aside for it. A query the timer itself started would not do: arming for the second refusal cancels the timer's
     * running query, and a cancelled query answers nothing either way.
     */
    @Test
    fun aQueryRunningBeforeARefusal_doesNotAnswerIt_evenWhenADemandWasAlreadyOwed() = refusalTest {
        var gate: CompletableDeferred<Unit>? = null
        val g = granted(fetchGate = { gate.also { gate = null } })
        val fetches = g.fetches()
        g.source.identity = null
        g.coordinator.onTopicRejected(g.grant, PREMIUM_REFUSAL)
        g.source.identity = EntitlementsIdentity(OWNER, 1L)

        // Exactly at the floor, before the timer's own turn at that instant.
        advanceTimeBy(5_000)
        val parked = CompletableDeferred<Unit>()
        gate = parked
        val caller = launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
            g.coordinator.refresh(RefreshIntent.FORCE_PREMIUM)
        }
        runCurrent()
        assertEquals("타이머가 달리는 조회를 두고 또 물었다", fetches + 1, g.fetches())
        val running = g.coordinator.recheckDiagnostics().inFlightOrders.single()

        g.source.identity = null
        g.coordinator.onTopicRejected(g.grant, PREMIUM_REFUSAL)
        val reported = g.coordinator.rejectionView(g.grant).latestReported!!
        assertTrue("거부 순서가 먼저 시작한 조회보다 앞섰다", reported > running)
        assertEquals("두 번째 거부의 무장이 달리는 caller 조회를 끊었다", listOf(running), g.coordinator.recheckDiagnostics().inFlightOrders)
        g.source.identity = EntitlementsIdentity(OWNER, 1L)
        parked.complete(Unit)
        runCurrent()
        assertTrue(caller.isCompleted)
        assertEquals("거부 전에 시작한 조회가 새 demand 에 답했다", RefreshIntent.FORCE_PREMIUM, g.coordinator.owed())
        assertEquals("거부 전에 시작한 조회가 재승인했다", g.grant, g.coordinator.accessSnapshot.facts.token)

        advanceTimeBy(5_010)
        runCurrent()
        assertEquals("남은 demand 가 돌지 않았다", fetches + 2, g.fetches())
        assertNull(g.coordinator.owed())

        val later = CompletableDeferred<Unit>()
        gate = later
        val next = launch { g.coordinator.refresh(RefreshIntent.FORCE_PREMIUM) }
        advanceTimeBy(60_000)
        runCurrent()
        assertTrue(
            "거부 뒤에 시작한 조회의 순서가 거부보다 앞섰다",
            g.coordinator.recheckDiagnostics().inFlightOrders.single() > reported
        )
        next.cancel()
        later.complete(Unit)
        processJob.cancel()
    }

    /** The query that was covering the demand ends without answering it: the demand still runs. */
    @Test
    fun aCoveringQueryThatIsCancelled_leavesTheDemandToRun() = refusalTest {
        var gate: CompletableDeferred<Unit>? = null
        val g = granted(fetchGate = { gate.also { gate = null } })
        val parked = CompletableDeferred<Unit>()
        gate = parked
        val caller = launch { g.coordinator.refresh(RefreshIntent.FORCE_PREMIUM) }
        runCurrent()
        val fetches = g.fetches()
        g.source.identity = null
        g.coordinator.onTopicRejected(g.grant, PREMIUM_REFUSAL)
        g.source.identity = EntitlementsIdentity(OWNER, 1L)
        caller.cancel()
        runCurrent()
        assertEquals(RefreshIntent.FORCE_PREMIUM, g.coordinator.owed())
        advanceTimeBy(5_010)
        runCurrent()
        assertEquals("취소된 조회가 demand 를 가져갔다", fetches + 1, g.fetches())
        assertNull(g.coordinator.owed())
        processJob.cancel()
    }

    /** Stopped by an authentication answer: the refusal keeps its floor and demand, and only a caller resumes it. */
    @Test
    fun anUndecidableRefusalWhileAuthenticationStopped_waitsForACaller() = refusalTest {
        var auth = false
        val g = granted(next = {
            if (auth) EntitlementsOutcome.Indeterminate(IndeterminateReason.AUTHENTICATION)
            else EntitlementsOutcome.StableActive(krxVisible = false)
        })
        auth = true
        g.coordinator.refresh(RefreshIntent.FORCE_PREMIUM)
        runCurrent()
        auth = false
        val fetches = g.fetches()

        g.source.identity = null
        g.coordinator.onTopicRejected(g.grant, PREMIUM_REFUSAL)
        g.source.identity = EntitlementsIdentity(OWNER, 1L)
        advanceTimeBy(120_000)
        runCurrent()
        assertEquals("AUTH 정지 중에 자동으로 물었다", fetches, g.fetches())
        assertEquals(RefreshIntent.FORCE_PREMIUM, g.coordinator.owed())

        g.coordinator.refresh(RefreshIntent.FORCE_PREMIUM)
        runCurrent()
        assertEquals(fetches + 1, g.fetches())
        assertNull(g.coordinator.owed())
        processJob.cancel()
    }

    @Test
    fun anUndecidableRefusal_doesNotBringALongerServerFloorForward() = refusalTest {
        var pending = false
        val g = granted(next = {
            if (pending) EntitlementsOutcome.Pending(krxVisible = false, retryAfterSeconds = 30)
            else EntitlementsOutcome.StableActive(krxVisible = false)
        })
        pending = true
        g.coordinator.refresh(RefreshIntent.FORCE_ENTITLEMENTS)
        runCurrent()
        pending = false
        val fetches = g.fetches()
        g.source.identity = null
        g.coordinator.onTopicRejected(g.grant, PREMIUM_REFUSAL)
        g.source.identity = EntitlementsIdentity(OWNER, 1L)
        advanceTimeBy(29_990)
        runCurrent()
        assertEquals("서버 floor 전에 물었다", fetches, g.fetches())
        advanceTimeBy(20)
        runCurrent()
        assertEquals(fetches + 1, g.fetches())
        processJob.cancel()
    }

    /** What counts as taken over: a decision, a standing demand or a held candidate — not a refusal found stale on the way. */
    @Test
    fun onlyATakenOverRefusal_recordsItsOrder() = refusalTest {
        val decided = granted()
        decided.coordinator.onTopicRejected(decided.grant, PREMIUM_REFUSAL)
        assertEquals(PremiumAccessState.Rejected, decided.coordinator.state.value.state)
        val d = decided.coordinator.rejectionView(decided.grant)
        assertTrue(d.latestCurrent != null && d.latestCurrent == d.latestReported)

        val held = granted()
        held.store.failNextLoad = true
        held.coordinator.onTopicRejected(held.grant, PREMIUM_REFUSAL)
        val h = held.coordinator.rejectionView(held.grant)
        assertTrue("후보가 인계로 기록되지 않았다", h.latestCurrent != null && h.latestCurrent == h.latestReported)

        val known = granted(live = { ownerFence(OWNER, 2L) })
        known.store.failNextLoad = true
        known.coordinator.onTopicRejected(known.grant, PREMIUM_REFUSAL)
        assertEquals("알려진 stale 이 후보가 됐다", PremiumAccessState.PremiumConfirmed, known.coordinator.state.value.state)
        val k = known.coordinator.rejectionView(known.grant)
        assertNull("후보를 만들지 않은 기록 실패가 인계로 기록됐다", k.latestCurrent)
        assertTrue(k.latestReported != null)
        processJob.cancel()
    }

    /** A refusal reported while a query runs and then never handed over still leaves its order for that query to be judged by. */
    @Test
    fun aRefusalReportedAndAbandoned_keepsItsOrderAheadOfTheRunningQuery() = refusalTest {
        var gate: CompletableDeferred<Unit>? = null
        val g = granted(fetchGate = { gate.also { gate = null } })
        g.source.identity = null
        g.coordinator.onTopicRejected(g.grant, PREMIUM_REFUSAL)
        val first = g.coordinator.rejectionView(g.grant).latestCurrent!!
        g.source.identity = EntitlementsIdentity(OWNER, 1L)
        val parked = CompletableDeferred<Unit>()
        gate = parked
        advanceTimeBy(5_010)
        runCurrent()
        val running = g.coordinator.recheckDiagnostics().inFlightOrders.single()

        val second = g.coordinator.reserveRejection(g.grant, PREMIUM_REFUSAL)
        g.coordinator.abandonRejection(second)
        val view = g.coordinator.rejectionView(g.grant)
        assertEquals(emptyList<Long>(), view.pendingOrders)
        assertEquals(second.order, view.latestReported)
        assertTrue(second.order > running)
        assertEquals("버린 예약이 인계로 기록됐다", first, view.latestCurrent)

        parked.complete(Unit)
        runCurrent()
        assertEquals(view, g.coordinator.rejectionView(g.grant))
        processJob.cancel()
    }

    @Test
    fun aNewGrant_retiresTheOldSummary_andLateEndingsForTheOldGrantDoNotTouchIt() = refusalTest {
        var krxVisible = true
        val g = granted(next = { EntitlementsOutcome.StableActive(krxVisible = krxVisible) })
        val late = g.coordinator.reserveRejection(g.grant, PREMIUM_REFUSAL)
        krxVisible = false
        g.coordinator.refresh(RefreshIntent.FORCE_ENTITLEMENTS)
        advanceUntilIdle()
        val replacement = g.coordinator.issuedGrant()
        assertNotEquals(g.grant, replacement)
        val fresh = g.coordinator.reserveRejection(replacement, KRX_REFUSAL)

        g.coordinator.onTopicRejected(late)
        g.coordinator.onTopicRejected(g.grant, PREMIUM_REFUSAL)
        assertEquals("퇴역한 요약이 되살아났다", TopicRejectionView(emptyList(), null, null), g.coordinator.rejectionView(g.grant))
        assertEquals(TopicRejectionView(listOf(fresh.order), fresh.order, null), g.coordinator.rejectionView(replacement))
        g.coordinator.abandonRejection(late)
        assertEquals(listOf(fresh.order), g.coordinator.rejectionView(replacement).pendingOrders)
        processJob.cancel()
    }

    /** Reserving waits on neither the issuer's lock nor an identity read (L-4e E4a §3.5). */
    @Test
    fun reserving_doesNotWaitOnTheIssuersLockOrAnIdentityRead() = refusalTest {
        val g = granted()
        val loadGate = CompletableDeferred<Unit>()
        g.store.blockNextLoadOn = loadGate
        val holder = launch { g.coordinator.refresh(RefreshIntent.FORCE_ENTITLEMENTS) }
        runCurrent()
        val reservation = g.coordinator.reserveRejection(g.grant, PREMIUM_REFUSAL)
        assertEquals(listOf(reservation.order), g.coordinator.rejectionView(g.grant).pendingOrders)
        g.coordinator.abandonRejection(reservation)
        assertEquals(emptyList<Long>(), g.coordinator.rejectionView(g.grant).pendingOrders)
        loadGate.complete(Unit)
        holder.cancel()

        val r = granted()
        val identityGate = CompletableDeferred<Unit>()
        r.source.identityGate = identityGate
        val reading = launch { r.coordinator.onTopicRejected(r.grant, PREMIUM_REFUSAL) }
        runCurrent()
        val parkedOrder = r.coordinator.rejectionView(r.grant).pendingOrders.single()
        val second = r.coordinator.reserveRejection(r.grant, KRX_REFUSAL)
        assertEquals("identity 읽기 대기 중에 예약하지 못했다", listOf(parkedOrder, second.order), r.coordinator.rejectionView(r.grant).pendingOrders)
        r.coordinator.abandonRejection(second)
        identityGate.complete(Unit)
        runCurrent()
        assertTrue(reading.isCompleted)
        assertEquals(emptyList<Long>(), r.coordinator.rejectionView(r.grant).pendingOrders)
        processJob.cancel()
    }

    /** Cancellation before, during and after the hand-over: the reservation ends, and it counts as taken over only after it. */
    @Test
    fun cancellation_endsTheReservation_andCountsOnlyAHandOverThatHappened() = refusalTest {
        val before = granted()
        val loadGate = CompletableDeferred<Unit>()
        before.store.blockNextLoadOn = loadGate
        val holder = launch { before.coordinator.refresh(RefreshIntent.FORCE_ENTITLEMENTS) }
        runCurrent()
        val waiting = launch { before.coordinator.onTopicRejected(before.grant, PREMIUM_REFUSAL) }
        runCurrent()
        assertEquals(1, before.coordinator.rejectionView(before.grant).pendingOrders.size)
        waiting.cancel()
        runCurrent()
        val b = before.coordinator.rejectionView(before.grant)
        assertEquals("락을 기다리다 취소된 예약이 남았다", emptyList<Long>(), b.pendingOrders)
        assertNull(b.latestCurrent)
        assertTrue(b.latestReported != null)
        loadGate.complete(Unit)
        holder.cancel()

        val candidate = granted()
        candidate.store.failNextLoad = true
        var thrown: Throwable? = null
        launch {
            coroutineContext[kotlinx.coroutines.Job]!!.cancel()
            thrown = runCatching { candidate.coordinator.onTopicRejected(candidate.grant, PREMIUM_REFUSAL) }.exceptionOrNull()
        }
        runCurrent()
        assertTrue(thrown is kotlinx.coroutines.CancellationException)
        assertNotEquals("후보가 남지 않았다", PremiumAccessState.PremiumConfirmed, candidate.coordinator.state.value.state)
        val c = candidate.coordinator.rejectionView(candidate.grant)
        assertTrue("후보 삽입 뒤 취소가 인계를 지웠다", c.latestCurrent != null && c.pendingOrders.isEmpty())

        val decided = granted()
        thrown = null
        launch {
            coroutineContext[kotlinx.coroutines.Job]!!.cancel()
            thrown = runCatching { decided.coordinator.onTopicRejected(decided.grant, PREMIUM_REFUSAL) }.exceptionOrNull()
        }
        runCurrent()
        assertTrue(thrown is kotlinx.coroutines.CancellationException)
        assertEquals(PremiumAccessState.Rejected, decided.coordinator.state.value.state)
        assertTrue("결정 게시 뒤 취소가 인계를 지웠다", decided.coordinator.rejectionView(decided.grant).latestCurrent != null)
        processJob.cancel()
    }

    /**
     * Cancelled while arming the demand an undecidable refusal left: the demand still has its query, and the caller still sees
     * the cancellation (L-4e E4a §2.2).
     */
    @Test
    fun cancellationWhileArmingAnUndecidableRefusalsDemand_stillRunsTheDemand() = refusalTest {
        val barrier = CompletableDeferred<Unit>()
        var armed = false
        val g = granted(beforeRejectionRecheckArmed = { if (!armed) { armed = true; barrier.await() } })
        val fetches = g.fetches()
        val fresh = g.freshFetches()
        g.source.identity = null
        var thrown: Throwable? = null
        val caller = launch { thrown = runCatching { g.coordinator.onTopicRejected(g.grant, PREMIUM_REFUSAL) }.exceptionOrNull() }
        runCurrent()
        assertTrue("barrier 에 닿지 않았다", armed)
        caller.cancel()
        barrier.complete(Unit)
        runCurrent()
        assertTrue("취소가 호출자에게 전파되지 않았다: $thrown", thrown is kotlinx.coroutines.CancellationException)
        assertEquals(RefreshIntent.FORCE_PREMIUM, g.coordinator.owed())
        val ended = g.coordinator.rejectionView(g.grant)
        assertEquals(emptyList<Long>(), ended.pendingOrders)
        assertTrue(ended.latestCurrent != null)
        assertEquals(ended.latestReported, ended.latestCurrent)
        assertEquals(fetches, g.fetches())

        g.source.identity = EntitlementsIdentity(OWNER, 1L)
        advanceTimeBy(4_999)
        runCurrent()
        assertEquals("floor 전에 조회했다", fetches, g.fetches())
        advanceTimeBy(1)
        runCurrent()
        assertEquals("취소가 demand 의 조회를 끊었다", fetches + 1, g.fetches())
        assertEquals(fresh + 1, g.freshFetches())
        processJob.cancel()
    }

    /** The grant a topic session would be issued right now; fails the test when there is none. */
    private suspend fun PremiumAccessCoordinator.issuedGrant(): TopicGrantToken =
        checkNotNull(topicGrant()) { "no topic grant was issued" }.grant

    // --- C4 diagnostic log (S10-42, H B1) ------------------------------------------------------------
    //
    // Inserted before the companion object of PremiumAccessCoordinatorTest.kt.
    // Requires: import com.jay.fxi.BuildConfig
    //
    // The expectation is keyed on BUILD_TYPE, not on C4_DIAGNOSTIC_LOG itself, so a wrong field value in
    // a variant fails here instead of being mirrored by the assertion.

    private val c4On: Boolean get() = BuildConfig.BUILD_TYPE == "ciMinified"

    private fun PremiumAccessCoordinator.c4Lines(): MutableList<Pair<String, String>> {
        val lines = mutableListOf<Pair<String, String>>()
        c4SinkForTest = { tag, message -> lines += tag to message }
        return lines
    }

    private fun c4Rejected(at: Long) = "FXI_C4" to "kind=REJECTED source=WS_PREMIUM_REQUIRED mono_ms=$at"
    private fun c4Free(at: Long) = "FXI_C4" to "kind=FREE_CONFIRMED source=HTTP_STABLE_INACTIVE mono_ms=$at"
    private fun c4Expect(vararg on: Pair<String, String>) = if (c4On) on.toList() else emptyList()

    @Test
    fun c4DiagnosticIsEnabledOnlyInCiMinified() {
        assertEquals(BuildConfig.BUILD_TYPE == "ciMinified", BuildConfig.C4_DIAGNOSTIC_LOG)
    }

    /** B01 · B15: a premium refusal for the standing grant logs one WS line, and tears the grant down as before. */
    @Test
    fun c4_B01_premiumRefusalForTheStandingGrant_logsOneWsLine() = refusalTest {
        val g = granted(krxVisible = true)
        val before = g.store.record
        val lines = g.coordinator.c4Lines()
        val at = testScheduler.currentTime

        g.coordinator.onTopicRejected(g.grant, PREMIUM_REFUSAL)
        runCurrent()

        assertEquals(c4Expect(c4Rejected(at)), lines)
        assertEquals(PremiumAccessState.Rejected, g.coordinator.state.value.state)
        assertNotEquals(before.userAccessEpoch, g.store.record.userAccessEpoch)
        assertTrue(g.store.record.pendingPurges.any { it.ownerUid == OWNER && it.userAccessEpoch == before.userAccessEpoch })
        assertNull(g.coordinator.topicGrant())
    }

    /** B02: a duplicate premium refusal mixed with a KRX one is one decision and one WS line, in both orders. */
    @Test
    fun c4_B02_mixedRefusals_logOneWsLine() = refusalTest {
        val premium = TopicRejectionReason.PREMIUM_REQUIRED
        val krx = TopicRejectionReason.KRX_ENTITLEMENT_REQUIRED
        for (order in listOf(listOf(krx, premium, premium), listOf(premium, krx, premium))) {
            val g = granted(krxVisible = true)
            val lines = g.coordinator.c4Lines()
            val at = testScheduler.currentTime
            val fetches = g.fetches()

            g.coordinator.onTopicRejected(g.grant, order)
            runCurrent()

            assertEquals("$order", c4Expect(c4Rejected(at)), lines)
            assertEquals("$order", PremiumAccessState.Rejected, g.coordinator.state.value.state)
            assertEquals("$order: premium 거부 뒤 KRX 재조회", fetches, g.fetches())
        }
    }

    /** B03 · B15: an authoritative StableInactive answer for the live owner logs one HTTP line. */
    @Test
    fun c4_B03_stableInactiveAnswer_logsOneHttpLine() = refusalTest {
        var outcome: EntitlementsOutcome = EntitlementsOutcome.StableActive(krxVisible = false)
        val g = granted(next = { outcome })
        g.source.identity = EntitlementsIdentity(OWNER, 1L)
        val lines = g.coordinator.c4Lines()
        outcome = EntitlementsOutcome.StableInactive(krxVisible = false)
        val at = testScheduler.currentTime

        g.coordinator.refresh(RefreshIntent.FORCE_ENTITLEMENTS)
        runCurrent()

        assertEquals(PremiumAccessState.FreeConfirmed, g.coordinator.state.value.state)
        assertEquals(c4Expect(c4Free(at)), lines)
    }

    /** B04 · B05: an undecidable WS refusal logs nothing; the premium-strength re-check that answers inactive logs HTTP only. */
    @Test
    fun c4_B04_B05_undecidableRefusal_thenInactiveRecheck_logsHttpOnly() = refusalTest {
        var outcome: EntitlementsOutcome = EntitlementsOutcome.StableActive(krxVisible = false)
        val g = granted(next = { outcome })
        val lines = g.coordinator.c4Lines()
        val fresh = g.freshFetches()

        g.source.identity = null
        val refusedAt = testScheduler.currentTime
        g.coordinator.onTopicRejected(g.grant, PREMIUM_REFUSAL)
        runCurrent()
        assertEquals("판정 불가 WS 거부가 기록됐다", emptyList<Pair<String, String>>(), lines)
        assertEquals(RefreshIntent.FORCE_PREMIUM, g.coordinator.owed())

        advanceTimeBy(4_990)
        runCurrent()
        assertEquals(emptyList<Pair<String, String>>(), lines)
        g.source.identity = EntitlementsIdentity(OWNER, 1L)
        outcome = EntitlementsOutcome.StableInactive(krxVisible = false)
        advanceTimeBy(20)
        runCurrent()

        assertEquals(fresh + 1, g.freshFetches())
        assertEquals(PremiumAccessState.FreeConfirmed, g.coordinator.state.value.state)
        // The re-check runs at the floor, not at the end of the advance.
        assertEquals(c4Expect(c4Free(refusedAt + PremiumAccessReducer.DEFAULT_BACKOFF_FLOOR_MILLIS)), lines)
    }

    /** B06: an HTTP answer whose live identity cannot be read is held, and logs nothing. */
    @Test
    fun c4_B06_inactiveAnswerWithUnreadableLiveIdentity_logsNothing() = refusalTest {
        var outcome: EntitlementsOutcome = EntitlementsOutcome.StableActive(krxVisible = false)
        val g = granted(next = { outcome })
        val lines = g.coordinator.c4Lines()
        val state = g.coordinator.state.value
        outcome = EntitlementsOutcome.StableInactive(krxVisible = false)
        g.source.identity = null

        g.coordinator.refresh(RefreshIntent.FORCE_ENTITLEMENTS)
        runCurrent()

        assertEquals(state, g.coordinator.state.value)
        assertEquals(emptyList<Pair<String, String>>(), lines)
    }

    /** B07: stale token, re-bound generation and a different live session log nothing and change nothing. */
    @Test
    fun c4_B07_staleInputs_logNothing() = refusalTest {
        // Stale token.
        run {
            val g = granted()
            val lines = g.coordinator.c4Lines()
            val record = g.store.record
            g.coordinator.onTopicRejected(TopicGrantToken(g.grant.value + 100), PREMIUM_REFUSAL)
            runCurrent()
            assertEquals(emptyList<Pair<String, String>>(), lines)
            assertEquals(record, g.store.record)
            assertEquals(PremiumAccessState.PremiumConfirmed, g.coordinator.state.value.state)
        }
        // Same identity re-bound: the generation moved.
        run {
            val g = granted()
            val lines = g.coordinator.c4Lines()
            g.coordinator.onIdentityChanged(ownerFence(OWNER))
            g.coordinator.onTopicRejected(g.grant, PREMIUM_REFUSAL)
            runCurrent()
            assertEquals(emptyList<Pair<String, String>>(), lines)
            assertNotEquals(PremiumAccessState.Rejected, g.coordinator.state.value.state)
        }
        // Only the stored user epoch moves. The issued token and live identity stay the same.
        run {
            val g = granted()
            val lines = g.coordinator.c4Lines()
            val state = g.coordinator.state.value
            val fetches = g.fetches()
            val rotations = g.store.rotations
            val moved = g.store.record.copy(userAccessEpoch = "c4-external-user-epoch")
            assertNotEquals(g.store.record.userAccessEpoch, moved.userAccessEpoch)
            g.store.record = moved

            g.coordinator.onTopicRejected(g.grant, PREMIUM_REFUSAL)
            runCurrent()

            assertEquals(emptyList<Pair<String, String>>(), lines)
            assertEquals(state, g.coordinator.state.value)
            assertEquals(moved, g.store.record)
            assertEquals(rotations, g.store.rotations)
            assertEquals(fetches, g.fetches())
            assertNull(g.coordinator.owed())
            assertNull(g.coordinator.rejectionView(g.grant).latestCurrent)
        }
        // A different live session answers inactive.
        run {
            var outcome: EntitlementsOutcome = EntitlementsOutcome.StableActive(krxVisible = false)
            val g = granted(next = { outcome })
            val lines = g.coordinator.c4Lines()
            outcome = EntitlementsOutcome.StableInactive(krxVisible = false)
            g.source.identity = EntitlementsIdentity(OWNER, 2L)
            g.coordinator.refresh(RefreshIntent.FORCE_ENTITLEMENTS)
            runCurrent()
            assertEquals(emptyList<Pair<String, String>>(), lines)
            assertEquals(PremiumAccessState.PremiumConfirmed, g.coordinator.state.value.state)
        }
    }

    /** B08: Pending, Indeterminate, StableActive answers and a KRX-only refusal log nothing. */
    @Test
    fun c4_B08_nonLossInputs_logNothing() = refusalTest {
        val outcomes = listOf(
            EntitlementsOutcome.Pending(krxVisible = false, retryAfterSeconds = 5),
            EntitlementsOutcome.Indeterminate(IndeterminateReason.TRANSIENT),
            EntitlementsOutcome.StableActive(krxVisible = false)
        )
        for (next in outcomes) {
            var outcome: EntitlementsOutcome = EntitlementsOutcome.StableActive(krxVisible = false)
            val g = granted(next = { outcome })
            val lines = g.coordinator.c4Lines()
            outcome = next
            g.coordinator.refresh(RefreshIntent.FORCE_ENTITLEMENTS)
            runCurrent()
            // Answered once; left as is, every retry it armed would arm the next and later advanceUntilIdle calls never end.
            outcome = EntitlementsOutcome.StableActive(krxVisible = false)
            assertEquals("$next", emptyList<Pair<String, String>>(), lines)
        }
        var krxVisible = true
        val g = granted(next = { EntitlementsOutcome.StableActive(krxVisible = krxVisible) })
        val lines = g.coordinator.c4Lines()
        krxVisible = false
        g.coordinator.onTopicRejected(g.grant, KRX_REFUSAL)
        advanceUntilIdle()
        assertEquals(KrxCapabilityState.HIDDEN, g.coordinator.krx.value)
        assertEquals("KRX 단독 거부가 기록됐다", emptyList<Pair<String, String>>(), lines)
    }

    /** B12: an HTTP answer of PremiumRequired is a rejection as before, but is not attributed to WS. */
    @Test
    fun c4_B12_httpPremiumRequired_logsNothing() = refusalTest {
        var outcome: EntitlementsOutcome = EntitlementsOutcome.StableActive(krxVisible = false)
        val g = granted(next = { outcome })
        val lines = g.coordinator.c4Lines()
        outcome = EntitlementsOutcome.PremiumRequired

        g.coordinator.refresh(RefreshIntent.FORCE_ENTITLEMENTS)
        runCurrent()

        assertEquals(PremiumAccessState.Rejected, g.coordinator.state.value.state)
        assertEquals("HTTP premium_required 가 WS 로 기록됐다", emptyList<Pair<String, String>>(), lines)
    }

    /** B13: a sink that throws is tried once where enabled, and cleanup, state and the returned decision are unchanged. */
    @Test
    fun c4_B13_throwingSink_doesNotInterruptTheLoss() = refusalTest {
        val g = granted(krxVisible = true)
        val before = g.store.record
        var calls = 0
        var loadsAtSink = -1
        val fetches = g.fetches()
        g.coordinator.c4SinkForTest = { _, _ ->
            calls += 1
            loadsAtSink = g.store.loads
            throw IllegalStateException("sink failure")
        }

        g.coordinator.onTopicRejected(g.grant, PREMIUM_REFUSAL)
        if (c4On) {
            assertEquals("sink 실패 뒤 settlement 요청이 빠졌다", loadsAtSink + 1, g.store.loads)
        }
        runCurrent()

        assertEquals(if (c4On) 1 else 0, calls)
        val view = g.coordinator.rejectionView(g.grant)
        assertNotNull(view.latestCurrent)
        assertEquals(view.latestReported, view.latestCurrent)
        assertTrue(view.pendingOrders.isEmpty())
        assertNull(g.coordinator.owed())
        assertEquals(fetches, g.fetches())
        assertEquals(PremiumAccessState.Rejected, g.coordinator.state.value.state)
        assertNotEquals(before.userAccessEpoch, g.store.record.userAccessEpoch)
        assertTrue("sink 실패가 purge 기록을 막았다", g.store.record.pendingPurges.any {
            it.ownerUid == OWNER && it.userAccessEpoch == before.userAccessEpoch
        })
        assertNull(g.coordinator.topicGrant())
    }

    /** B14: two separate inactive decisions log two lines; equal states are not de-duplicated. */
    @Test
    fun c4_B14_twoInactiveDecisions_logTwoLines() = refusalTest {
        var outcome: EntitlementsOutcome = EntitlementsOutcome.StableActive(krxVisible = false)
        val g = granted(next = { outcome })
        g.source.identity = EntitlementsIdentity(OWNER, 1L)
        val lines = g.coordinator.c4Lines()
        outcome = EntitlementsOutcome.StableInactive(krxVisible = false)

        val first = testScheduler.currentTime
        g.coordinator.refresh(RefreshIntent.FORCE_ENTITLEMENTS)
        runCurrent()
        advanceTimeBy(1_000)
        val second = testScheduler.currentTime
        g.coordinator.refresh(RefreshIntent.FORCE_ENTITLEMENTS)
        runCurrent()

        assertEquals(PremiumAccessState.FreeConfirmed, g.coordinator.state.value.state)
        assertEquals(c4Expect(c4Free(first), c4Free(second)), lines)
    }

    private companion object {
        val PREMIUM_REFUSAL = listOf(TopicRejectionReason.PREMIUM_REQUIRED)
        val KRX_REFUSAL = listOf(TopicRejectionReason.KRX_ENTITLEMENT_REQUIRED)
        const val OWNER = "user-a"
    }

    // ---- identity mixing (L-4b) -------------------------------------------------------------------

    /**
     * C1 — the binding publishes the generation it was **handed**, not one it read for itself.
     *
     * The two are deliberately different here. They agree whenever the observation the binding
     * was handed is the live one — which is the common case, and exactly why a re-read survived
     * this long: it produced the right answer for the wrong reason. They do **not** always agree;
     * the delayed-observation race two tests below is the case where they differ on a real path.
     * Using different generations makes the source of the published value observable in this test.
     */
    @Test
    fun theBindingUsesTheObservedGenerationRatherThanRereadingIt() = runTest {
        val store = FakeStore(ids())
        // The source would answer 1. The observation carried 9.
        val source = FakeSource(identity = EntitlementsIdentity(OWNER, 1L)) {
            answer(EntitlementsOutcome.StableActive(krxVisible = false), generation = 1L)
        }
        val coordinator = build(store, source)

        coordinator.onIdentityChanged(ownerFence(OWNER, 9L))
        advanceUntilIdle()

        assertEquals(
            "the binding re-read the generation instead of using the one it was given",
            9L,
            coordinator.state.value.authGeneration
        )
    }

    /**
     * C2 — an answer from a session the binding is not standing on is refused.
     *
     * The delayed-observation race: bound from `(OWNER, 1)` while the live session is already
     * `(OWNER, 2)`, so the query runs and answers as 2. Every earlier check passes — the decision
     * generation has not moved, the namespace is the same, the owner uid matches, and the answer's
     * session *is* the live one. Without the bound-identity comparison the grant lands and is
     * published carrying the 1 the binding still holds.
     */
    @Test
    fun anAnswerFromASessionTheBindingIsNotOnIsRefused() = runTest {
        val store = FakeStore(ids())
        val source = FakeSource(identity = EntitlementsIdentity(OWNER, 2L)) {
            answer(EntitlementsOutcome.StableActive(krxVisible = false), generation = 2L)
        }
        val coordinator = build(store, source)

        coordinator.onIdentityChanged(ownerFence(OWNER, 1L))
        advanceUntilIdle()
        coordinator.refresh(RefreshIntent.FORCE_PREMIUM)
        advanceUntilIdle()

        assertEquals(
            "a grant decided on another session was applied",
            PremiumAccessState.NoGrant,
            coordinator.state.value.state
        )
    }

    /**
     * C2 control — the same setup with the binding standing on the answering session **does**
     * apply. Without this the test above would pass on a coordinator that refuses everything.
     */
    @Test
    fun anAnswerFromTheSessionTheBindingIsOnIsApplied() = runTest {
        val store = FakeStore(ids())
        val source = FakeSource(identity = EntitlementsIdentity(OWNER, 2L)) {
            answer(EntitlementsOutcome.StableActive(krxVisible = false), generation = 2L)
        }
        val coordinator = build(store, source)

        coordinator.onIdentityChanged(ownerFence(OWNER, 2L))
        advanceUntilIdle()
        coordinator.refresh(RefreshIntent.FORCE_PREMIUM)
        advanceUntilIdle()

        assertEquals(PremiumAccessState.PremiumConfirmed, coordinator.state.value.state)
    }
}

/**
 * An explicit binding fence, independent of FakeSource.identity.
 *
 * Generation 1 is a fixture default, not a reconstruction of every old source read. The old
 * onOwnerChanged read returned 1 for the default FakeSource identity, but null when that identity
 * was null. This helper supplies generation 1 even in those null-source cases, so their bindings
 * now carry a generation where the old bindings did not.
 * Tests requiring another generation pass it explicitly; the identity-mixing tests are above.
 */
private fun ownerFence(uid: String, generation: Long = 1L) = AuthIdentityFence(uid, generation)
