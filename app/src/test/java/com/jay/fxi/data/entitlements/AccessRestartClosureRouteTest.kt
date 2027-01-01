package com.jay.fxi.data.entitlements

import com.jay.fxi.data.auth.AccessOrderSequence
import com.jay.fxi.data.auth.AuthCredentialRecoveryStream
import com.jay.fxi.data.auth.AuthFenceStream
import com.jay.fxi.data.auth.AuthIdentityFence
import com.jay.fxi.data.entitlements.control.*
import com.jay.fxi.data.entitlements.purge.*
import com.jay.fxi.di.closureOfEndedIssuer
import com.jay.fxi.di.drainedInThisProcess
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * P3i-6b unit 7: the two answers that let a coordinator take over what an ended session was allowed to start.
 *
 * A session that ends in this process is closed by this process's own answer. A session of an earlier process is
 * closed by reading who issued its row. Each test here has a twin whose answer is withheld: with it nothing is
 * approved again, so the approval in the first is the answer's.
 *
 * As in `B6_FRESH_requestStart`, a use is counted only when the coordinator hands out a grant: what an earlier
 * start was told gives none, and the start after the save gives one.
 *
 * The access coordinator, its restart coordinator and the record file are the real ones. Each request the
 * coordinator sends waits here for its answer.
 */
internal class AccessRestartClosureRouteTest {
    @get:Rule val folder = TemporaryFolder()
    private val uid = "A"
    /** Processes started in this test, in order. */
    private var processes = 0
    /** When set before a [Process] starts, its epochs are named apart from every other process's (see P-10). */
    private var distinctEpochs = false
    /** What a [Process] started from here on waits before it tries an unsaved settlement again. */
    private var retryMillis = 50L

    private class Call(val freshPremium: Boolean, val identity: EntitlementsIdentity) {
        val reply = CompletableDeferred<EntitlementsOutcome>()
    }
    private data class Start(val order: Long, val origin: QueryOrigin, val intent: RefreshIntent)

    private fun interface Local {
        fun answer(source: ControlNode, executor: SettlementExecutor, generation: Long): HoldRecoveryClosure.SameProcess?
    }
    private fun interface Previous {
        fun answer(source: ControlNode, executor: SettlementExecutor): HoldRecoveryClosure.AfterRestart?
    }

    /** One process on [file]: its storage scope, its restart coordinator and its access coordinator. */
    private inner class Process(file: File, local: Local, previous: Previous) {
        val r = ControlStoreTestStorage(file)
        private val number = ++processes
        /** The access record over [r]'s file. With [distinctEpochs] its epoch names carry this process's number. */
        val owner: DataStoreAccessEpochStore = if (!distinctEpochs) r.owner else {
            var next = 0
            DataStoreAccessEpochStore(r.data, EpochIdGenerator { "p$number-epoch-${next++}" })
        }
        val control: ControlRecordStore = if (owner === r.owner) r.control else ControlRecordStore(owner)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        /** Who is signed in. The source and the coordinator's live check both read it. */
        val live = AtomicReference<AuthIdentityFence?>(null)
        val calls = Channel<Call>(Channel.UNLIMITED)
        val floors = CopyOnWriteArrayList<Long>()
        val starts = CopyOnWriteArrayList<Start>()
        val passes = CopyOnWriteArrayList<String>()
        /** What each of the two ports was asked and answered, in order. */
        val locals = CopyOnWriteArrayList<HoldRecoveryClosure.SameProcess?>()
        val previouses = CopyOnWriteArrayList<HoldRecoveryClosure.AfterRestart?>()
        val trackingId: String get() = control.trackingLifetimeId.value
        var uses = 0
        /** When set, the restart coordinator's purge waits for it, so a test can read the journal before it is purged. */
        @Volatile var purgeGate: Deferred<Unit>? = null
        /** When set, each purge target waits for it: the removal is then saved against the record read before the wait. */
        @Volatile var targetGate: Deferred<Unit>? = null
        @Volatile var targetsStarted = 0
        /** Purge passes still to end without a saved removal, as an unfinished target leaves one. */
        @Volatile var unsavedPasses = 0

        private val source = object : EntitlementsSource {
            override suspend fun currentIdentity() = live.get()?.let { EntitlementsIdentity(it.uid, it.authGeneration) }
            override suspend fun fetch(freshPremium: Boolean): EntitlementsResult {
                val identity = checkNotNull(currentIdentity()) { "a request was sent with nobody signed in" }
                val call = Call(freshPremium, identity)
                calls.send(call)
                return EntitlementsResult.Answered(identity, call.reply.await())
            }
        }
        private val runtime = AccessRestartCoordinator(owner, AccessPurgePort {
            purgeGate?.await()
            val unfinished = unsavedPasses > 0
            if (unfinished) unsavedPasses--
            val result = PurgeSettlementRunner(owner).runOnce { _, _ ->
                targetsStarted++
                targetGate?.await()
                if (unfinished) PurgeResult.Deferred("unfinished") else PurgeResult.Completed
            }
            passes += result.toString().take(200)
            if ((result as? PurgeSettlementRunner.Result.Attempt)?.confirmation == PurgeSettlementEngine.Confirmation.SAVED) {
                PurgeResult.Completed
            } else PurgeResult.Deferred("not saved")
        }, { false }, BootReadingSource { BootReading("boot", 1000L) },
            { s, e, g -> local.answer(s, e, g).also { locals += it } }) { s, e -> previous.answer(s, e).also { previouses += it } }
        /**
         * When set, the access coordinator's record reads fail, as a disk fault would, until one is made while the open
         * attempt is held: that read succeeds, is counted, and ends the fault.
         */
        @Volatile var failReadsUntilHeld = false
        @Volatile var readsWhileHeld = 0
        private val accessStore: AccessEpochStore = object : AccessEpochStore by owner {
            override suspend fun load(): AccessEpochRecord {
                if (failReadsUntilHeld) {
                    if (!access.attemptSignals.value.held) throw java.io.IOException("the record cannot be read")
                    failReadsUntilHeld = false
                    readsWhileHeld++
                }
                return owner.load()
            }
            override suspend fun beginRotation(rotateUser: Boolean, rotateKrx: Boolean, cause: PurgeCause): AccessEpochRecord =
                owner.beginRotation(rotateUser, rotateKrx, cause)
            override suspend fun journalRetired(obligation: LossObligation, cause: PurgeCause): AccessEpochRecord =
                owner.journalRetired(obligation, cause)
        }
        private val placeholder = UnimplementedScopePurger()
        val access = PremiumAccessCoordinator(source, accessStore, placeholder, placeholder, scope,
            { System.nanoTime() / 1_000_000 }, jitter = ProbeJitter.None, persistenceRetryDelayMillis = retryMillis,
            liveFence = { live.get() }, orders = AccessOrderSequence(), restart = runtime).also {
            it.onFreshApprovalRequiredForTest = { floor -> floors += floor }
            it.onQueryStartedForTest = { order, _, origin, intent, _ -> starts += Start(order, origin, intent) }
        }

        suspend fun use() { if (access.topicGrant() != null) uses++ }

        /** The production funnel for identity events, with no auth source attached: each test hands it the fences. */
        fun binder(recoverAutomatically: Boolean = false): AuthAccessBinder = AuthAccessBinder(access, scope, AuthFenceStream { },
            AuthCredentialRecoveryStream { }, recoverAutomatically = recoverAutomatically).also { it.start() }

        suspend fun evidence(): String {
            val raw = r.raw()
            return "uses=$uses grant=${access.topicGrant() != null} floors=$floors starts=$starts " +
                "locals=${locals.map { it != null }} previouses=${previouses.map { it?.previousTrackingLifetimeId }} " +
                "tracking=$trackingId intents=${raw[ControlStoreTestStorage.RECOVERY]} holds=${raw[ControlStoreTestStorage.HOLD]} " +
                "seals=${raw[ControlStoreTestStorage.SEAL]} journal=${owner.load().pendingPurges} " +
                "passes=${passes.size}:${passes.takeLast(2)}"
        }

        suspend fun until(label: String, reached: suspend () -> Boolean) {
            val end = System.nanoTime() + 20_000_000_000L
            while (!reached()) {
                if (System.nanoTime() > end) throw AssertionError("$label: not reached in 20 s. ${evidence()}")
                delay(2)
            }
        }

        suspend fun next(label: String): Call =
            withTimeoutOrNull(20_000) { calls.receive() } ?: throw AssertionError("$label: no such request was sent. ${evidence()}")

        suspend fun signIn(fence: AuthIdentityFence) {
            live.set(fence)
            access.onIdentityChanged(fence).applied("sign-in of generation ${fence.authGeneration}")
        }

        /** A first sign-in on a record nobody has used: one premium-forced request, answered, approves both axes. */
        suspend fun approveFirst() {
            r.seed()
            owner.bindOwner(uid)
            signIn(AuthIdentityFence(uid, 1))
            val first = next("the first approval")
            assertTrue("premise: the first approval is asked premium-forced. ${evidence()}", first.freshPremium)
            first.reply.complete(EntitlementsOutcome.StableActive(true))
            until("premise: the first session is approved") {
                access.accessSnapshot.facts.userAllowed && access.accessSnapshot.facts.capabilityAllowed && access.topicGrant() != null
            }
            use()
            assertEquals("B6_FRESH positive grant. ${evidence()}", 1, uses)
        }

        /** Long enough for many retries of a settlement that cannot proceed: nothing new was required or started. */
        suspend fun staysClosed(label: String, floorsBefore: Int, startsBefore: Int, usesBefore: Int) {
            delay(1_500)
            use()
            assertEquals("$label: no fresh approval was required. ${evidence()}", floorsBefore, floors.size)
            assertEquals("$label: no request was started. ${evidence()}", startsBefore, starts.size)
            assertNull("$label: no grant is handed out. ${evidence()}", access.topicGrant())
            assertEquals("$label: nothing was used. ${evidence()}", usesBefore, uses)
            assertNull("$label: no request waits unanswered. ${evidence()}", calls.tryReceive().getOrNull())
        }

        suspend fun end() {
            scope.coroutineContext[Job]!!.cancelAndJoin()
            r.close()
        }
    }

    private fun scenario(body: suspend CoroutineScope.(File) -> Unit) = runBlocking {
        withTimeout(120_000) { body(File(folder.root, "closure.preferences_pb")) }
    }

    /** What the first session left behind: its unanswered request, and how much had been required and started by then. */
    private class Ended(val earlier: Deferred<Unit>, val unanswered: Call, val floors: Int, val starts: Int)

    /** Same process: A signs out with a request still unanswered, and A signs in again. */
    private suspend fun CoroutineScope.signOutAndIn(p: Process): Ended {
        p.approveFirst()
        val earlier = async { p.access.refresh(RefreshIntent.FORCE_PREMIUM) }
        val unanswered = p.next("the request sent before the sign-out")
        assertEquals("premise: that request was sent by the first session. ${p.evidence()}", 1L, unanswered.identity.authGeneration)
        val ended = Ended(earlier, unanswered, p.floors.size, p.starts.size)
        p.live.set(null)
        p.access.onSignedOut(AuthIdentityFence(uid, 1)).applied("sign-out")
        p.use()
        assertEquals("B6_FRESH nothing is used once signed out. ${p.evidence()}", 1, p.uses)
        p.signIn(AuthIdentityFence(uid, 2))
        return ended
    }

    @Test fun B6_D2_theEndedSessionIsClosedByThisProcessAndTheNewSignInIsApprovedByItsOwnRequest() = scenario { file ->
        val p = Process(file, Local(::drainedInThisProcess)) { _, _ -> null }
        try {
            val ended = signOutAndIn(p)
            p.until("B6_D2 the ended session is settled and a fresh approval is required") { p.floors.size > ended.floors }
            assertTrue("B6_D2 this process answered for the session it ended. ${p.evidence()}", p.locals.any { it != null })
            assertTrue("B6_D2 no earlier process was asked about. ${p.evidence()}", p.previouses.isEmpty())
            p.use()
            assertEquals("B6_FRESH blocked until the new start is answered. ${p.evidence()}", 1, p.uses)

            // The first session's request is answered now, with success. It was started before the save.
            ended.unanswered.reply.complete(EntitlementsOutcome.StableActive(true))
            ended.earlier.await()
            p.use()
            assertEquals("B6_FRESH pre-settlement success. ${p.evidence()}", 1, p.uses)
            assertNull("B6_D2 the earlier session's answer hands out no grant. ${p.evidence()}", p.access.topicGrant())

            val own = p.next("the coordinator's own request after the save")
            assertTrue("B6_D2 the new start is premium-forced. ${p.evidence()}", own.freshPremium)
            assertEquals("B6_D2 the new start is the new session's. ${p.evidence()}", 2L, own.identity.authGeneration)
            assertEquals("B6_D2 one request was started for the new session. ${p.evidence()}", ended.starts + 1, p.starts.size)
            assertTrue("B6_D2 the new start is after the save. ${p.evidence()}", p.starts.last().order > p.floors.last())
            own.reply.complete(EntitlementsOutcome.StableActive(true))
            p.until("B6_D2 the new session is approved") { p.access.topicGrant() != null }
            p.use()
            assertEquals("B6_FRESH post-settlement success. ${p.evidence()}", 2, p.uses)
            assertTrue("B6_D2 both axes are approved. ${p.evidence()}",
                p.access.accessSnapshot.facts.userAllowed && p.access.accessSnapshot.facts.capabilityAllowed)
        } finally { p.end() }
    }

    @Test fun B6_D2_withoutThisProcessesAnswerTheNewSignInStaysClosed() = scenario { file ->
        val p = Process(file, { _, _, _ -> null }) { _, _ -> null }
        try {
            val ended = signOutAndIn(p)
            p.until("B6_D2 control: this process was asked about the session it ended") { p.locals.isNotEmpty() }
            ended.unanswered.reply.complete(EntitlementsOutcome.StableActive(true))
            ended.earlier.await()
            p.staysClosed("B6_D2 control", ended.floors, ended.starts, 1)
            assertTrue("B6_D2 control: every answer was withheld. ${p.evidence()}", p.locals.all { it == null })
            assertTrue("B6_D2 control: no earlier process was asked about. ${p.evidence()}", p.previouses.isEmpty())
        } finally { p.end() }
    }

    /** An earlier process approves A and ends with its row on disk. Returns that process's tracking id. */
    private suspend fun endedProcess(file: File): String {
        val first = Process(file, Local(::drainedInThisProcess)) { _, _ -> null }
        try {
            first.approveFirst()
            assertTrue("premise: the first process left a row naming itself. ${first.evidence()}",
                first.trackingId in first.r.raw()[ControlStoreTestStorage.RECOVERY].orEmpty())
            return first.trackingId
        } finally { first.end() }
    }

    @Test fun B6_D1_aRowOfAnEndedProcessIsClosedByItsIssuerAndTheNewProcessIsApprovedByItsOwnRequest() = scenario { file ->
        val ended = endedProcess(file)
        val p = Process(file, { _, _, _ -> null }, Previous(::closureOfEndedIssuer))
        try {
            assertNotEquals("premise: the new process tracks the file under its own id", ended, p.trackingId)
            p.use()
            assertEquals("B6_FRESH the earlier process's approval gives the new process no use. ${p.evidence()}", 0, p.uses)
            p.signIn(AuthIdentityFence(uid, 1))
            p.until("B6_D1 the ended process's row is settled and a fresh approval is required") { p.floors.isNotEmpty() }
            assertEquals("B6_D1 the row was closed by the process that issued it. ${p.evidence()}",
                listOf(ended), p.previouses.mapNotNull { it?.previousTrackingLifetimeId }.distinct())
            assertTrue("B6_D1 every such answer says both the caller and its storage ended. ${p.evidence()}",
                p.previouses.all { it != null && it.previousCallerEnded && it.previousStorageScopeEnded })
            assertTrue("B6_D1 this process was not asked to answer for a row it did not issue. ${p.evidence()}", p.locals.isEmpty())
            p.use()
            assertEquals("B6_FRESH blocked until the new start is answered. ${p.evidence()}", 0, p.uses)

            val own = p.next("the coordinator's own request after the save")
            assertTrue("B6_D1 the new start is premium-forced. ${p.evidence()}", own.freshPremium)
            assertTrue("B6_D1 the new start is after the save. ${p.evidence()}", p.starts.last().order > p.floors.last())
            own.reply.complete(EntitlementsOutcome.StableActive(true))
            p.until("B6_D1 the new process is approved") { p.access.topicGrant() != null }
            p.use()
            assertEquals("B6_FRESH post-settlement success. ${p.evidence()}", 1, p.uses)
            assertTrue("B6_D1 both axes are approved. ${p.evidence()}",
                p.access.accessSnapshot.facts.userAllowed && p.access.accessSnapshot.facts.capabilityAllowed)
        } finally { p.end() }
    }

    @Test fun B6_D1_withoutTheIssuersEndTheNewProcessStaysClosed() = scenario { file ->
        endedProcess(file)
        val p = Process(file, { _, _, _ -> null }) { _, _ -> null }
        try {
            p.signIn(AuthIdentityFence(uid, 1))
            p.until("B6_D1 control: the ended process's row was asked about") { p.previouses.isNotEmpty() }
            p.staysClosed("B6_D1 control", 0, p.starts.size, 0)
            assertTrue("B6_D1 control: every answer was withheld. ${p.evidence()}", p.previouses.all { it == null })
            assertTrue("B6_D1 control: this process was not asked to answer for it. ${p.evidence()}", p.locals.isEmpty())
        } finally { p.end() }
    }

    // P-10 and P-11 (`p3i6_design` :48 and §4④ :76): the restart's first observation goes through the production binder, whose
    // first observation asks `permitsInitialIdentity` before it binds anyone. Each test reads the entry it ends in.
    //
    // The test storage names epochs `epoch-0`, `epoch-1`, ... from zero in every process, so a rotation in the second process
    // would produce the very strings the first one did, and the restart compares epochs by value. P-10 therefore names each
    // process's epochs apart ([distinctEpochs]), as real UUIDs are.

    /** Each journal row's owner and the user namespace it retires. */
    private suspend fun Process.journal() = owner.load().pendingPurges.map { it.ownerUid to it.userAccessEpoch }

    /**
     * The teardown keeps the ended owner: A's user namespace is journaled, and every row names A and only A's epochs. The
     * ended process's own recovery rows for the same namespaces may join it, one per axis, while the purge waits.
     */
    private suspend fun Process.keepsTheEndedOwner(label: String, ended: AccessEpochRecord) {
        val rows = owner.load().pendingPurges
        assertTrue("$label the teardown journals A's user namespace. ${evidence()}",
            rows.any { it.ownerUid == uid && it.userAccessEpoch == ended.userAccessEpoch })
        assertTrue("$label every row is A's and names only A's epochs. ${evidence()}", rows.all {
            it.ownerUid == uid && it.userAccessEpoch in setOf(ended.userAccessEpoch, null) &&
                it.krxCapabilityEpoch in setOf(ended.krxCapabilityEpoch, null)
        })
    }

    /**
     * After the restart's settlement requires a fresh approval, [fence]'s own premium-forced request approves both axes.
     *
     * A request can have been started before the settlement's save. Such a request is answered here with success, as in
     * `B6_D2`: it hands out nothing.
     */
    private suspend fun Process.approvedByOwnRequest(label: String, fence: AuthIdentityFence) {
        until("$label a fresh approval is required after the settlement") { floors.isNotEmpty() }
        val floor = floors.last()
        repeat(starts.count { it.order < floor }) {
            next("$label a request started before the save").reply.complete(EntitlementsOutcome.StableActive(true))
        }
        until("$label a request is started after the save") { starts.any { it.order > floor } }
        use()
        assertEquals("B6_FRESH blocked until the new start is answered. ${evidence()}", 0, uses)
        assertNull("$label an answer to a start before the save hands out no grant. ${evidence()}", access.topicGrant())
        val own = next("$label the coordinator's own request after the save")
        assertTrue("$label the new start is premium-forced. ${evidence()}", own.freshPremium)
        assertEquals("$label the new start is ${fence.uid}'s. ${evidence()}",
            EntitlementsIdentity(fence.uid, fence.authGeneration), own.identity)
        assertTrue("$label the new start is after the save. ${evidence()}", starts.last().order > floor)
        own.reply.complete(EntitlementsOutcome.StableActive(true))
        until("$label the new session is approved") { access.topicGrant() != null }
        use()
        assertEquals("B6_FRESH post-settlement success. ${evidence()}", 1, uses)
        assertTrue("$label both axes are approved. ${evidence()}",
            access.accessSnapshot.facts.userAllowed && access.accessSnapshot.facts.capabilityAllowed)
        assertEquals("$label the access is ${fence.uid}'s. ${evidence()}", fence.uid, access.state.value.uid)
    }

    @Test fun P10_NO_UID_aSignedOutRestartRetiresTheEndedOwnerOnceAndIsLoginOnly() = scenario { file ->
        distinctEpochs = true
        endedProcess(file)
        val p = Process(file, { _, _, _ -> null }, Previous(::closureOfEndedIssuer))
        val gate = CompletableDeferred<Unit>()
        p.purgeGate = gate
        try {
            val before = p.owner.load()
            assertEquals("premise: the ended process left A as the owner. ${p.evidence()}", uid, before.ownerUid)
            assertTrue("premise: nothing is journaled yet. ${p.evidence()}", before.pendingPurges.isEmpty())
            p.binder().onFenceObserved(null)
            p.until("P10 NO_UID the ended owner is retired") { p.owner.load().ownerUid == null }
            val retired = p.owner.load()
            assertNotEquals("P10 NO_UID A's user namespace is rotated away. ${p.evidence()}",
                before.userAccessEpoch, retired.userAccessEpoch)
            p.keepsTheEndedOwner("P10 NO_UID", before)
            gate.complete(Unit)
            p.until("P10 NO_UID the settlement purges the retired row") { p.journal().isEmpty() }
            assertEquals("P10 NO_UID the settlement does not rotate again. ${p.evidence()}",
                retired.userAccessEpoch, p.owner.load().userAccessEpoch)
            assertNull("P10 NO_UID nobody is bound. ${p.evidence()}", p.owner.load().ownerUid)

            // D23 Login only: nothing asked, nothing granted, both axes closed, KRX hidden.
            delay(1_500)
            p.use()
            assertTrue("P10 NO_UID no request was started. ${p.evidence()}", p.starts.isEmpty())
            assertNull("P10 NO_UID no request waits. ${p.evidence()}", p.calls.tryReceive().getOrNull())
            assertNull("P10 NO_UID no grant is handed out. ${p.evidence()}", p.access.topicGrant())
            assertEquals("P10 NO_UID nothing was used. ${p.evidence()}", 0, p.uses)
            assertNull("P10 NO_UID the access is nobody's. ${p.evidence()}", p.access.state.value.uid)
            assertEquals("P10 NO_UID no grant state. ${p.evidence()}", PremiumAccessState.NoGrant, p.access.state.value.state)
            assertEquals("P10 NO_UID KRX is hidden. ${p.evidence()}", KrxCapabilityState.HIDDEN, p.access.krx.value)
            assertFalse("P10 NO_UID the user axis is closed. ${p.evidence()}", p.access.accessSnapshot.facts.userAllowed)
            assertFalse("P10 NO_UID the capability axis is closed. ${p.evidence()}", p.access.accessSnapshot.facts.capabilityAllowed)
        } finally { gate.complete(Unit); p.end() }
    }

    @Test fun P10_UID_CHANGED_aRestartUnderAnotherUidTearsDownTheEndedOwnerOnceAndIsApprovedByItsOwnRequest() = scenario { file ->
        distinctEpochs = true
        val ended = endedProcess(file)
        val p = Process(file, { _, _, _ -> null }, Previous(::closureOfEndedIssuer))
        val gate = CompletableDeferred<Unit>()
        p.purgeGate = gate
        try {
            val before = p.owner.load()
            assertEquals("premise: the ended process left A as the owner. ${p.evidence()}", uid, before.ownerUid)
            val b = AuthIdentityFence("B", 1)
            p.live.set(b)
            p.binder().onFenceObserved(b)
            p.until("P10 UID_CHANGED B is bound") { p.owner.load().ownerUid == "B" }
            val bound = p.owner.load()
            assertNotEquals("P10 UID_CHANGED A's user namespace is rotated away. ${p.evidence()}",
                before.userAccessEpoch, bound.userAccessEpoch)
            p.keepsTheEndedOwner("P10 UID_CHANGED", before)
            p.use()
            assertNull("P10 UID_CHANGED no grant before the settlement. ${p.evidence()}", p.access.topicGrant())
            gate.complete(Unit)
            p.approvedByOwnRequest("P10 UID_CHANGED", b)
            assertEquals("P10 UID_CHANGED the ended process's row was closed by its issuer. ${p.evidence()}",
                listOf(ended), p.previouses.mapNotNull { it?.previousTrackingLifetimeId }.distinct())
            assertTrue("P10 UID_CHANGED A's row is purged. ${p.evidence()}", p.journal().isEmpty())
            assertEquals("P10 UID_CHANGED neither the settlement nor the approval rotates again. ${p.evidence()}",
                bound.userAccessEpoch, p.owner.load().userAccessEpoch)
            assertEquals("P10 UID_CHANGED B stays bound. ${p.evidence()}", "B", p.owner.load().ownerUid)
        } finally { gate.complete(Unit); p.end() }
    }

    /**
     * P-11's opaque journal: one row this build reads and one it cannot. A row of five fields with a cause this build does not
     * know is the one the codec keeps as uninterpretable; a short row would read as an owed, widened one instead.
     */
    private val readableJournal = "old|u|c|USER,CAPABILITY"
    private val opaqueJournal = "$readableJournal\nold|u2|c2|USER,CAPABILITY|FUTURE_CAUSE"

    @Test fun P11_aRestartOverAnUninterpretableJournalStaysClosedAndLeavesItsBytes() = scenario { file ->
        endedProcess(file)
        ControlStoreTestStorage(file).let { s ->
            try {
                s.data.updateData { it.toMutablePreferences().apply { this[DataStoreAccessEpochStore.PURGE_JOURNAL] = opaqueJournal } }
            } finally { s.close() }
        }
        val p = Process(file, { _, _, _ -> null }, Previous(::closureOfEndedIssuer))
        try {
            assertEquals("premise: the restart blocks on this journal as uninterpretable and on nothing else. ${p.evidence()}",
                RestartStep.Blocked(setOf(PurgeControlSnapshotRead.ClosedReason.JOURNAL_UNINTERPRETABLE)),
                ControlRestartModel.decide(RestartRead.Confirmed(PurgeControlSnapshotReader().read(p.r.raw())), RestartIdentity.SAME_UID))
            assertFalse("premise: the restart refuses a first sign-in over this journal. ${p.evidence()}",
                p.access.permitsInitialIdentity(uid))
            val stored = p.r.raw().asMap()
            val a = AuthIdentityFence(uid, 1)
            p.live.set(a)
            p.binder().onFenceObserved(a)
            p.staysClosed("P11 Blocked", 0, 0, 0)
            assertEquals("P11 nothing is written while the restart is refused. ${p.evidence()}", stored, p.r.raw().asMap())
            assertNull("P11 the access is nobody's. ${p.evidence()}", p.access.state.value.uid)
            assertFalse("P11 the user axis is closed. ${p.evidence()}", p.access.accessSnapshot.facts.userAllowed)
            assertArrayEquals("P11 the journal bytes are left as they were. ${p.evidence()}",
                opaqueJournal.toByteArray(), checkNotNull(p.r.raw()[DataStoreAccessEpochStore.PURGE_JOURNAL]).toByteArray())
        } finally { p.end() }
    }

    @Test fun P11_control_theSameRestartWithoutTheOpaqueRowIsApprovedThroughTheBinder() = scenario { file ->
        endedProcess(file)
        ControlStoreTestStorage(file).let { s ->
            try {
                s.data.updateData { it.toMutablePreferences().apply { this[DataStoreAccessEpochStore.PURGE_JOURNAL] = readableJournal } }
            } finally { s.close() }
        }
        val p = Process(file, { _, _, _ -> null }, Previous(::closureOfEndedIssuer))
        try {
            val a = AuthIdentityFence(uid, 1)
            p.live.set(a)
            p.binder().onFenceObserved(a)
            p.approvedByOwnRequest("P11 control", a)
        } finally { p.end() }
    }

    // S10-52: a restart after a premium session has the ended session's rows to settle before any answer can approve. A request
    // started meanwhile approves nothing, and when it writes the record between the removal's read and its save, the removal is
    // not saved and waits out a whole retry, two more seconds on the free screen. The restart therefore asks once, after the save.

    @Test fun S10_52_aRestartAsksOnceAfterItsFirstRemovalIsSaved() = scenario { file ->
        distinctEpochs = true
        endedProcess(file)
        // Past every wait here: a settlement that needs its retry never reaches the approval.
        retryMillis = 60_000L
        val p = Process(file, { _, _, _ -> null }, Previous(::closureOfEndedIssuer))
        val targets = CompletableDeferred<Unit>()
        p.targetGate = targets
        try {
            val a = AuthIdentityFence(uid, 1)
            p.live.set(a)
            p.binder().onFenceObserved(a)
            p.until("S10-52 the removal is under way over the record it read") { p.targetsStarted > 0 }
            p.until("S10-52 A is bound meanwhile") { p.access.state.value.uid == uid }
            delay(300)
            assertTrue("S10-52 nothing is asked under the removal. ${p.evidence()}", p.starts.isEmpty())
            p.access.refreshOnForegroundReturn(a, p.access.probeEpochNow())
            val question = p.access.askPremiumAfresh(a)
            assertTrue("S10-52 neither a return nor a premium question asks. ${p.evidence()}", p.starts.isEmpty())
            assertEquals("S10-52 that question is put off, not waited for", false to false, question.confirmed to question.earlierStillOut)
            targets.complete(Unit)
            p.approvedByOwnRequest("S10-52", a)
            assertEquals("S10-52 the first removal was the saved one. ${p.evidence()}", 1, p.passes.size)
            assertEquals("S10-52 the restart asked once. ${p.evidence()}", 1, p.starts.size)
            assertNull("S10-52 no other request waits. ${p.evidence()}", p.calls.tryReceive().getOrNull())
        } finally { targets.complete(Unit); p.end() }
    }

    @Test fun S10_52_aRestartWhoseRemovalIsNotSavedStillAsksByItself() = scenario { file ->
        distinctEpochs = true
        endedProcess(file)
        val p = Process(file, { _, _, _ -> null }, Previous(::closureOfEndedIssuer))
        p.unsavedPasses = 2
        try {
            val a = AuthIdentityFence(uid, 1)
            p.live.set(a)
            p.binder().onFenceObserved(a)
            p.approvedByOwnRequest("S10-52 retried", a)
            assertEquals("S10-52 retried: two removals were not saved and the third was. ${p.evidence()}", 3, p.passes.size)
            assertEquals("S10-52 retried: the restart asked once. ${p.evidence()}", 1, p.starts.size)
        } finally { p.end() }
    }

    // S10-9 step 4 chapters 5 and 6: a sign-out whose purge has not landed when its automatic recovery run reaches the
    // barrier. Through the production binder and the real record, in both orders of the purge and the next sign-in, the
    // next account must be asked about on its own, sign out once, and the first account must be approved again. A third
    // order fails the next account's first record read while the run waits: the run is the one that reads it back.

    /** Answers [who]'s requests with [outcome] until [reached]. A request of anyone else fails the test. */
    private suspend fun Process.serveUntil(
        label: String, who: AuthIdentityFence, outcome: EntitlementsOutcome, reached: suspend () -> Boolean
    ) {
        val end = System.nanoTime() + 20_000_000_000L
        while (!reached()) {
            if (System.nanoTime() > end) throw AssertionError("$label: not reached in 20 s. ${evidence()}")
            val call = calls.tryReceive().getOrNull()
            if (call == null) { delay(2); continue }
            assertEquals("$label: only ${who.uid}'s requests are sent. ${evidence()}",
                EntitlementsIdentity(who.uid, who.authGeneration), call.identity)
            call.reply.complete(outcome)
        }
    }

    private fun signOutRecovery(purgeBeforeNextSignIn: Boolean, nextReadFailsOnce: Boolean = false) = scenario { file ->
        check(!(purgeBeforeNextSignIn && nextReadFailsOnce)) { "the read fails while the purge waits" }
        val p = Process(file, Local(::drainedInThisProcess)) { _, _ -> null }
        val gate = CompletableDeferred<Unit>()
        val waits = Channel<SignOutTicket>(Channel.UNLIMITED)
        p.access.onSettlementWaitForTest = { waits.trySend(it) }
        suspend fun nextWait(label: String) =
            withTimeoutOrNull(20_000) { waits.receive() } ?: throw AssertionError("$label: no wait began in 20 s. ${p.evidence()}")
        try {
            p.r.seed()
            p.owner.bindOwner(uid)
            val binder = p.binder(recoverAutomatically = true)
            val a = AuthIdentityFence(uid, 1)
            p.live.set(a)
            binder.onFenceObserved(a)
            p.serveUntil("premise: A is approved", a, EntitlementsOutcome.StableActive(true)) { p.access.topicGrant() != null }
            p.use()
            assertEquals("premise: A's grant was used. ${p.evidence()}", 1, p.uses)

            // A request A sends before its sign-out stays unanswered until B is free. Its late answer must give B nothing.
            val earlier = async { p.access.refresh(RefreshIntent.FORCE_PREMIUM) }
            val late = mutableListOf(p.next("A's request before the sign-out"))
            while (true) late += p.calls.tryReceive().getOrNull() ?: break
            assertTrue("premise: every unanswered request is A's. ${p.evidence()}",
                late.all { it.identity == EntitlementsIdentity(uid, 1) })

            // A signs out while the purge its rotation owes waits.
            p.purgeGate = gate
            val start = binder.beginSignOut(a)
            assertTrue("premise: A's sign-out is armed. $start ${p.evidence()}", start is SignOutStart.Armed)
            val ticket = (start as SignOutStart.Armed).ticket
            p.live.set(null)
            binder.onFenceObserved(null)
            assertEquals("the run waits for the purge rather than ending as a failed cleanup. ${p.evidence()}",
                ticket, nextWait("A's run"))
            assertEquals("the run is still under way. ${p.evidence()}",
                SignOutRecoveryStatus(ticket, running = true), p.access.recoveryStatus.value)
            p.use()
            assertNull("nothing is handed out while the purge waits. ${p.evidence()}", p.access.topicGrant())
            assertEquals("nothing was used while the purge waits. ${p.evidence()}", 1, p.uses)
            assertTrue("premise: A's purge is still journaled. ${p.evidence()}", p.journal().any { it.first == uid })

            val b = AuthIdentityFence("B", 1)
            if (purgeBeforeNextSignIn) {
                gate.complete(Unit)
                p.until("A's purge is saved before B signs in") { p.journal().isEmpty() }
            }
            p.failReadsUntilHeld = nextReadFailsOnce
            p.live.set(b)
            binder.onFenceObserved(b)
            if (!purgeBeforeNextSignIn) {
                p.until("B is bound while A's purge is still journaled") {
                    p.owner.load().ownerUid == b.uid && p.journal().any { it.first == uid }
                }
                if (nextReadFailsOnce) {
                    assertEquals("premise: B's read failed and was read back while the attempt was held. ${p.evidence()}",
                        1, p.readsWhileHeld)
                    assertEquals("the run read it back and waits for the purge again. ${p.evidence()}", ticket, nextWait("A's run, again"))
                }
                p.use()
                assertNull("nothing is handed out to B while A's purge waits. ${p.evidence()}", p.access.topicGrant())
                assertEquals("KRX stays hidden while A's purge waits. ${p.evidence()}", KrxCapabilityState.HIDDEN, p.access.krx.value)
                assertEquals("nothing was used while A's purge waits. ${p.evidence()}", 1, p.uses)
                gate.complete(Unit)
            }

            // B is asked about on its own and is free.
            val own = p.next("B's own request")
            assertEquals("the request is B's. ${p.evidence()}", EntitlementsIdentity("B", 1), own.identity)
            assertTrue("B's own request is a fresh one. ${p.evidence()}", own.freshPremium)
            own.reply.complete(EntitlementsOutcome.StableInactive(false))
            p.serveUntil("B is free", b, EntitlementsOutcome.StableInactive(false)) {
                p.access.state.value.let { it.uid == "B" && it.state == PremiumAccessState.FreeConfirmed }
            }
            p.use()
            assertNull("B has no grant. ${p.evidence()}", p.access.topicGrant())
            assertEquals("B used nothing. ${p.evidence()}", 1, p.uses)
            late.forEach { it.reply.complete(EntitlementsOutcome.StableActive(true)) }
            earlier.await()
            delay(200)
            p.use()
            assertNull("A's late answer gives B nothing. ${p.evidence()}", p.access.topicGrant())
            assertEquals("A's late answer is not adopted. ${p.evidence()}",
                OwnedPremiumAccess("B", 1, PremiumAccessState.FreeConfirmed), p.access.state.value)
            assertEquals("B still used nothing. ${p.evidence()}", 1, p.uses)

            assertNull("A's attempt is closed in this process. ${p.evidence()}", p.access.recoveryStatus.value)

            // B signs out once.
            val bOut = binder.beginSignOut(b)
            assertTrue("B's sign-out is armed, not refused. $bOut ${p.evidence()}", bOut is SignOutStart.Armed)
            p.live.set(null)
            binder.onFenceObserved(null)

            // A signs in again and is approved by its own request.
            val a2 = AuthIdentityFence(uid, 2)
            p.live.set(a2)
            binder.onFenceObserved(a2)
            p.serveUntil("A is approved again", a2, EntitlementsOutcome.StableActive(true)) {
                p.access.topicGrant() != null && p.access.state.value.uid == uid
            }
            p.use()
            assertEquals("A's new grant was used. ${p.evidence()}", 2, p.uses)
            assertTrue("A's both axes are approved. ${p.evidence()}",
                p.access.accessSnapshot.facts.userAllowed && p.access.accessSnapshot.facts.capabilityAllowed)
        } finally { gate.complete(Unit); p.end() }
    }

    @Test fun S10_9_signOut_purgeLandsBeforeTheNextSignIn() = signOutRecovery(purgeBeforeNextSignIn = true)

    @Test fun S10_9_signOut_purgeLandsAfterTheNextSignIn() = signOutRecovery(purgeBeforeNextSignIn = false)

    @Test fun S10_9_signOut_nextSignInsReadFailsWhileTheRunWaits() =
        signOutRecovery(purgeBeforeNextSignIn = false, nextReadFailsOnce = true)
}
