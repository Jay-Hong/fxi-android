package com.jay.fxi.data.entitlements

import com.jay.fxi.data.auth.DeletionUiHost
import com.jay.fxi.admission.DeletionGate
import com.jay.fxi.data.auth.AuthIdentityFence
import com.jay.fxi.data.auth.DeletionAuthPort
import com.jay.fxi.data.auth.RecoveryProvider
import com.jay.fxi.data.auth.RecoverySignIn
import com.jay.fxi.data.auth.RestoredUser
import com.jay.fxi.data.auth.SdkOutcome
import java.io.File
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.withLock
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * S10-6 contract r2 §3 rows over the real writer and gate. The server, Firebase and the auth lease are fakes; the fake
 * server answers only after the gate admits the send right exactly as the last network interceptor does.
 */
class AccountDeletionCoordinatorTest {
    @get:Rule val temp = TemporaryFolder()
    private val owner = AuthIdentityFence("A", 1)
    private val url = "https://fixture.invalid/api/user/me/ordered"

    private val plan = DeletionRetirement(DeletionEpochs("u1", "c1"), DeletionEpochs("u2", "c2"))
    private val row = com.jay.fxi.data.entitlements.purge.PurgeJournalCodec.encode(plan.obligation("A"))
    private val beforeRotation = RetirementObservation("A", plan.before,
        com.jay.fxi.data.entitlements.purge.PurgeControlSnapshotRead.Journal.Absent)
    private val afterRotation = RetirementObservation("A", plan.after,
        com.jay.fxi.data.entitlements.purge.PurgeControlSnapshotRead.Journal.Present(row,
            listOf(com.jay.fxi.data.entitlements.purge.PurgeJournalCodec.decode(row))))
    private val settled = TerminalObligations { DeletionFinalizer.REQUIRED.map { Obligation(it, ObligationState.DONE) } }

    private inner class Harness(
        var fence: AuthIdentityFence? = owner,
        val ordering: DeletionServerOrdering = DeletionServerOrdering { DeletionOrdering(true, true) },
        obligations: TerminalObligations = TerminalObligations.UNSETTLED,
        withRetirement: Boolean = false
    ) {
        val admission = DeletionAdmissionStore()
        /** Runs once after the next committed rename; it may make the file unreadable and fail the write's result. */
        var afterCommit: (() -> Unit)? = null
        /** While set, every write fails before it commits; reads keep working. */
        @Volatile var failWrites = false
        val store = DeletionRecordStore({ temp.root }, admission) { target ->
            val delegate = androidx.datastore.core.FileStorage(DeletionFileSerializer) { target }
            object : androidx.datastore.core.Storage<DeletionFile> {
                override fun createConnection(): androidx.datastore.core.StorageConnection<DeletionFile> {
                    val connection = delegate.createConnection()
                    return object : androidx.datastore.core.StorageConnection<DeletionFile> by connection {
                        override suspend fun writeScope(
                            block: suspend androidx.datastore.core.WriteScope<DeletionFile>.() -> Unit
                        ) {
                            if (failWrites) throw IOException("write refused")
                            connection.writeScope(block)
                            afterCommit?.let { hook -> afterCommit = null; hook() }
                        }
                    }
                }
            }
        }
        val gate = DeletionGate()
        val replies = ArrayDeque<() -> Int>()
        val sent = CopyOnWriteArrayList<DeletionGate.DeletionSend>()
        val events = CopyOnWriteArrayList<String>()
        var sdk: SdkOutcome = SdkOutcome.DELETED
        var restored: RestoredUser = RestoredUser.None
        var beforeReply: suspend () -> Unit = {}
        var replyGate: CompletableDeferred<Unit>? = null
        var signOutCheck: suspend () -> Unit = {}
        val signIns = ArrayDeque<RecoverySignIn>()
        var signInCalls = 0

        val server = object : DeletionServerApi {
            override suspend fun capture(attempt: DeletionGate.SendAttempt): Any =
                Any().also { check(gate.bindCredential(attempt, it, fence)) }
            override suspend fun delete(snapshot: Any, send: DeletionGate.DeletionSend): Int {
                if (!gate.consume(send, fence, snapshot, "DELETE", url)) throw IOException("refused")
                sent += send
                events += "delete"
                beforeReply()
                replyGate?.await()
                return replies.removeFirstOrNull()?.invoke() ?: 204
            }
        }
        val auth = object : DeletionAuthPort {
            override suspend fun restored() = restored
            override suspend fun deleteCurrent(ownerUid: String): SdkOutcome { events += "sdk"; onSdk(); return sdk }
            override suspend fun reauthenticate(host: DeletionUiHost, ownerUid: String) = true
            override suspend fun signIn(host: DeletionUiHost, ownerUid: String, provider: RecoveryProvider): RecoverySignIn {
                signInCalls++
                onSignIn()
                return signIns.removeFirstOrNull() ?: RecoverySignIn.Owner(ownerUid)
            }
            override suspend fun signOut(ownerUid: String): Boolean { signOutCheck(); events += "sign-out"; return true }
        }
        /** A real lease: a nested acquisition would deadlock, and the test timeout turns that into a failure. */
        val lease = kotlinx.coroutines.sync.Mutex()
        val transitions = object : OwnedAuthTransitions {
            override suspend fun <T> run(block: suspend () -> T): T = lease.withLock { block() }
        }
        var reserveFailures = 0
        var rotationFailures = 0
        /** Reserves only; the rotation is confirmed by [DeletionRetirementPort.resume], as the interface separates them. */
        val retirement: DeletionRetirementPort? = if (!withRetirement) null else object : DeletionRetirementPort {
            override suspend fun reserve(record: DeletionRecord): DeletionRecord? {
                if (reserveFailures > 0) { reserveFailures--; return null }
                events += "reserve"
                return store.reserve(record, plan, beforeRotation)
            }
            override suspend fun resume(record: DeletionRecord): DeletionRecord? {
                if (record.retirement == null || record.journalReference != null) return record
                if (rotationFailures > 0) { rotationFailures--; return null }
                return store.confirmRotation(record, afterRotation)
            }
        }
        var onSdk: () -> Unit = {}
        var onSignIn: () -> Unit = {}
        val finalizer = DeletionFinalizer(store, gate, obligations, transitions, auth)
        /** Operation ids handed out in order; then the default one. */
        val operations = ArrayDeque<String>()

        fun coordinator(scope: CoroutineScope, operation: String = "01234567-89ab-4def-8123-456789abcdef") =
            AccountDeletionCoordinator(store, gate, { fence }, server, auth, transitions, ordering, retirement, finalizer,
                url, scope) { operations.removeFirstOrNull() ?: operation }

        suspend fun open() {
            val (_, publication) = store.published { read() }
            gate.restored(publication.snapshot, publication.sequence)
        }

        suspend fun record(): DeletionRecord? = (store.read() as? DeletionSnapshot.Active)?.record
    }

    private val file get() = File(temp.root, "account_deletion/v1.pb")

    @Test fun confirmedStartRunsQToDAndLeavesUnsettledRecordLocked() = runBlocking {
        val h = Harness()
        h.open()
        coroutineScope { assertTrue(h.coordinator(this).start(owner)) }
        val record = checkNotNull(h.record())
        assertEquals(DeletionPhase.FIREBASE_DELETED, record.phase)
        assertEquals(listOf("delete", "sdk"), h.events)
        assertEquals(1, h.sent.size)
        assertEquals(DeletionGate.Destination.Active, h.gate.state.value.destination)
        assertNull(h.gate.capture())
    }

    @Test fun noOrderingEvidenceReleasesTheHoldWithoutAQOrADelete() = runBlocking {
        val h = Harness(ordering = DeletionServerOrdering.NONE)
        h.open()
        coroutineScope { assertTrue(h.coordinator(this).start(owner)) }
        assertFalse(file.exists())
        assertTrue(h.events.isEmpty())
        assertEquals(DeletionGate.Destination.Empty, h.gate.state.value.destination)
    }

    @Test fun lostReplyKeepsQAndOnlyTheUserRetrySendsTheSameOperationAgain() = runBlocking {
        val h = Harness()
        h.open()
        h.replies += { throw IOException("reply lost after commit") }
        coroutineScope { h.coordinator(this).start(owner) }
        val q = checkNotNull(h.record())
        assertEquals(DeletionPhase.REQUESTING_SERVER, q.phase)
        assertEquals(1L, q.serverAttempt)
        val first = h.sent.single()
        coroutineScope {
            val c = h.coordinator(this)
            assertFalse("S106_LOST_REPLY_UNLOCKED", c.cancel())
            c.retryServer()
        }
        val s = checkNotNull(h.record())
        assertEquals(q.operationId, s.operationId)
        assertEquals(2L, s.serverAttempt)
        assertTrue(s.phase >= DeletionPhase.SERVER_DELETED)
        assertFalse("an earlier attempt's right never sends again", h.gate.consume(first, owner, Any(), "DELETE", url))
    }

    @Test fun unauthorizedKeepsQ() = runBlocking {
        val h = Harness()
        h.open()
        h.replies += { 401 }
        coroutineScope { h.coordinator(this).start(owner) }
        val q = checkNotNull(h.record())
        assertEquals(DeletionPhase.REQUESTING_SERVER, q.phase)
        assertEquals(DeletionGate.Destination.Active, h.gate.state.value.destination)
    }

    @Test fun cancelDuringDrainReleasesOnlyThatHoldAndTheStartNeverBegins() = runBlocking {
        val h = Harness()
        h.open()
        val earlier = checkNotNull(h.gate.capture())
        h.gate.enter(earlier)
        coroutineScope {
            val c = h.coordinator(this)
            assertTrue(c.start(owner))
            assertEquals(DeletionGate.Destination.Held, h.gate.state.value.destination)
            assertTrue(c.cancel())
            assertEquals(DeletionGate.Destination.Empty, h.gate.state.value.destination)
            h.gate.finish()
        }
        assertFalse(file.exists())
        assertTrue(h.events.isEmpty())
        assertTrue("same-owner positive control: a new hold is admitted", h.gate.hold(owner) != null)
    }

    @Test fun restoredUnsentQCancelsAndOpensOnlyThroughItsApproval() = runBlocking {
        val previous = Harness()
        previous.store.read()
        checkNotNull(previous.store.begin(owner, "01234567-89ab-4def-8123-456789abcdef"))
        val h = Harness()
        h.open()
        assertEquals(DeletionGate.Destination.Active, h.gate.state.value.destination)
        h.gate.restored(DeletionSnapshot.Empty, Long.MAX_VALUE - 1)
        assertEquals("an empty without approval keeps the lock", DeletionGate.Destination.Active,
            h.gate.state.value.destination)
        val again = Harness()
        again.open()
        coroutineScope { assertTrue(again.coordinator(this).cancel()) }
        assertEquals("a valid empty file, not a removed one", DeletionSnapshot.Empty, again.store.read())
        assertEquals(DeletionGate.Destination.Empty, again.gate.state.value.destination)
    }

    @Test fun aLate204AdvancesOnlyTheSentOwnersRecordAfterAnAccountSwitch() = runBlocking {
        val h = Harness()
        h.open()
        h.beforeReply = {
            val q = checkNotNull(h.record())
            assertEquals(DeletionPhase.REQUESTING_SERVER, q.phase)
            h.fence = AuthIdentityFence("B", 2)
            checkNotNull(h.store.observe(q, restored = true, uid = "B"))
        }
        coroutineScope { assertTrue(h.coordinator(this).start(owner)) }
        val s = checkNotNull(h.record())
        assertEquals(owner.uid, s.ownerUid)
        assertEquals(DeletionPhase.SERVER_DELETED, s.phase)
        assertEquals(1L, s.serverAttempt)
        assertEquals(owner.authGeneration, s.attemptGeneration)
        assertEquals(listOf("delete"), h.events)
    }

    @Test fun a204IsAttributedAcrossARevisionStepOfTheSameAttempt() = runBlocking {
        val h = Harness()
        h.open()
        h.beforeReply = {
            val current = checkNotNull(h.record())
            checkNotNull(h.store.observe(current, restored = true, uid = owner.uid))
        }
        h.sdk = SdkOutcome.NETWORK
        coroutineScope { h.coordinator(this).start(owner) }
        val record = checkNotNull(h.record())
        assertEquals(DeletionPhase.FIREBASE_DELETE_IN_FLIGHT, record.phase)
        assertFalse(record.sdkPending)
    }

    @Test fun restoredNullAfterAPendingSdkAttemptIsTerminalOnlyUnderAllFourConditions() = runBlocking {
        for (external in listOf(false, true)) {
            temp.root.listFiles()?.forEach { it.deleteRecursively() }
            val seed = Harness()
            seed.store.read()
            val q = checkNotNull(seed.store.begin(owner, "01234567-89ab-4def-8123-456789abcdef"))
            val marked = checkNotNull(seed.store.markSending(q, owner))
            val s = checkNotNull(seed.store.serverDeleted(marked, marked))
            var f = checkNotNull(seed.store.startSdk(s, owner))
            // The attempt resets earlier evidence; an external sign-out after it is the counter-case.
            if (external) f = checkNotNull(seed.store.observe(f, restored = true, uid = owner.uid, externalSignOut = true))
            assertTrue(f.sdkPending)
            val h = Harness(fence = null)
            h.restored = RestoredUser.None
            h.open()
            coroutineScope { h.coordinator(this).resume() }
            val after = checkNotNull(h.record())
            if (external) assertEquals("an external sign-out after the attempt is evidence against inference",
                DeletionPhase.FIREBASE_DELETE_IN_FLIGHT, after.phase)
            else assertEquals("S106_REMOTE_SUCCESS_NOT_RESUMED", DeletionPhase.FIREBASE_DELETED, after.phase)
        }
    }

    @Test fun disabledStaysInFlightWhileTheSameUsersNotFoundIsTerminal() = runBlocking {
        for (outcome in listOf(SdkOutcome.DISABLED, SdkOutcome.USER_NOT_FOUND)) {
            temp.root.listFiles()?.forEach { it.deleteRecursively() }
            val h = Harness()
            h.sdk = outcome
            h.open()
            coroutineScope { h.coordinator(this).start(owner) }
            val phase = checkNotNull(h.record()).phase
            if (outcome == SdkOutcome.DISABLED) {
                assertEquals("S106_DISABLED_TERMINAL", DeletionPhase.FIREBASE_DELETE_IN_FLIGHT, phase)
            } else {
                assertEquals(DeletionPhase.FIREBASE_DELETED, phase)
            }
        }
    }

    @Test fun unsettledObligationsNeverClearTheRecord() = runBlocking {
        val h = Harness()
        h.open()
        coroutineScope { h.coordinator(this).start(owner) }
        assertEquals("S106_DEFERRED_RECORD_CLEARED", DeletionPhase.FIREBASE_DELETED, checkNotNull(h.record()).phase)
        assertFalse("no sign-out before the obligations settle", "sign-out" in h.events)
    }

    @Test fun settledObligationsSignOutBeforeTheLastClearAndOpenTheGateOnce() = runBlocking {
        val h = Harness(obligations = settled, withRetirement = true)
        h.signOutCheck = {
            assertEquals("the owner is signed out while the record is still deleted, not yet cleared",
                DeletionPhase.FIREBASE_DELETED, checkNotNull(h.record()).phase)
        }
        val opened = CompletableDeferred<Unit>()
        var openings = 0
        h.open()
        h.gate.opened = { openings++; opened.complete(Unit) }
        openings = 0
        coroutineScope { h.coordinator(this).start(owner) }
        assertEquals(listOf("delete", "reserve", "sdk", "sign-out"), h.events)
        assertEquals(DeletionSnapshot.Empty, h.store.read())
        assertEquals(DeletionGate.Destination.Empty, h.gate.state.value.destination)
        assertEquals(1, openings)
    }

    @Test fun B6_FIVE() = runBlocking {
        val all = DeletionFinalizer.REQUIRED.map { Obligation(it, ObligationState.DONE) }
        suspend fun clears(answers: List<Obligation>, installed: Boolean = true): Int {
            temp.root.listFiles()?.forEach { it.deleteRecursively() }
            val h = Harness(obligations = TerminalObligations { answers }, withRetirement = installed)
            h.open()
            val points = h.recordPoints()
            coroutineScope { h.coordinator(this).start(owner) }
            val count = points.count { it == "s106-finalize-entered" }
            if (count == 0) {
                assertEquals("B6_FIVE retained", DeletionPhase.FIREBASE_DELETED, checkNotNull(h.record()).phase)
                assertFalse("B6_FIVE owned sign-out", "sign-out" in h.events)
            } else assertEquals("B6_FIVE confirmed Empty", DeletionSnapshot.Empty, h.store.read())
            return count
        }
        assertEquals("B6_FIVE positive", 1, clears(all))
        for (item in all) {
            val others = all - item
            for ((case, answers) in mapOf(
                "missing" to others,
                "pending" to (others + item.copy(state = ObligationState.PENDING)),
                "failed" to (others + item.copy(state = ObligationState.FAILED)),
                "unknown" to (others + Obligation("unknown", ObligationState.DONE)),
                "contradiction" to (all + item.copy(state = ObligationState.FAILED))
            )) assertEquals("B6_FIVE ${item.name} $case clear", 0, clears(answers))
        }
        assertEquals("B6_FIVE absent retirement", 0, clears(all, installed = false))
    }

    @Test fun aRetryWhileTheRequestIsInFlightJoinsItInsteadOfSendingAgain() = runBlocking {
        val h = Harness()
        h.open()
        val reply = CompletableDeferred<Unit>()
        h.replyGate = reply
        coroutineScope {
            val c = h.coordinator(this)
            assertFalse(c.start(AuthIdentityFence(owner.uid, owner.authGeneration + 1)))
            assertNull(h.record())
            assertTrue(c.start(owner))
            while (h.sent.isEmpty()) kotlinx.coroutines.yield()
            assertTrue("the same second confirmation joins the start", c.start(owner))
            c.retryServer()
            repeat(20) { kotlinx.coroutines.yield() }
            assertEquals("no second attempt while the first is unanswered", 1L, checkNotNull(h.record()).serverAttempt)
            reply.complete(Unit)
        }
        assertEquals(1, h.events.count { it == "delete" })
        assertTrue(checkNotNull(h.record()).phase >= DeletionPhase.SERVER_DELETED)
    }

    @Test fun aRestoredRequestSendsNothingUntilTheUserRetries() = runBlocking {
        val seed = Harness()
        seed.store.read()
        val q = checkNotNull(seed.store.begin(owner, "01234567-89ab-4def-8123-456789abcdef"))
        checkNotNull(seed.store.markSending(q, owner))
        val h = Harness()
        h.open()
        coroutineScope { h.coordinator(this).resume() }
        assertTrue("PID swap: no automatic DELETE", h.events.isEmpty())
        assertEquals(DeletionPhase.REQUESTING_SERVER, checkNotNull(h.record()).phase)
    }

    @Test fun aRestoredInFlightAttemptIsNotInferredFromAnotherOrAPresentUserOrASettledAttempt() = runBlocking {
        for (case in listOf("other", "owner", "settled")) {
            temp.root.listFiles()?.forEach { it.deleteRecursively() }
            val seed = Harness()
            seed.store.read()
            val q = checkNotNull(seed.store.begin(owner, "01234567-89ab-4def-8123-456789abcdef"))
            val marked = checkNotNull(seed.store.markSending(q, owner))
            val s = checkNotNull(seed.store.serverDeleted(marked, marked))
            var f = checkNotNull(seed.store.startSdk(s, owner))
            if (case == "settled") f = checkNotNull(seed.store.sdkResult(f, f, false))
            val h = Harness(fence = null)
            h.restored = when (case) {
                "other" -> RestoredUser.Present("B")
                "owner" -> RestoredUser.Present("A")
                else -> RestoredUser.None
            }
            h.open()
            coroutineScope { h.coordinator(this).resume() }
            assertEquals(case, DeletionPhase.FIREBASE_DELETE_IN_FLIGHT, checkNotNull(h.record()).phase)
            assertFalse(case, "sdk" in h.events || "sign-out" in h.events)
        }
    }

    /** After the committed rename: the result is lost and the file is unreadable until [restore] puts it back. */
    private fun loseResultAndRead(h: Harness): () -> Unit {
        var saved: ByteArray? = null
        h.afterCommit = {
            saved = file.readBytes()
            check(file.delete())
            check(file.mkdir())
            throw IOException("result lost after rename")
        }
        return {
            check(file.delete())
            file.writeBytes(checkNotNull(saved))
        }
    }

    @Test fun aCancellationWhoseResultAndFirstReadAreLostIsReleasedByItsKeptApproval() = runBlocking {
        val seed = Harness()
        seed.store.read()
        checkNotNull(seed.store.begin(owner, "01234567-89ab-4def-8123-456789abcdef"))
        val h = Harness()
        h.open()
        val restore = loseResultAndRead(h)
        coroutineScope {
            val c = h.coordinator(this)
            assertFalse("unknown: the lock stays", c.cancel())
            assertEquals(DeletionGate.Destination.Recovery, h.gate.state.value.destination)
            restore()
            assertTrue("the later confirmed empty belongs to this cancellation", c.cancel())
        }
        assertEquals(DeletionGate.Destination.Empty, h.gate.state.value.destination)
    }

    @Test fun aFinalClearWhoseResultAndFirstReadAreLostIsReleasedByTheSameCoordinatorsRecheck() = runBlocking {
        val h = Harness(obligations = settled, withRetirement = true)
        h.open()
        var openings = 0
        h.gate.opened = { openings++ }
        var restore: (() -> Unit)? = null
        h.signOutCheck = { if (restore == null) restore = loseResultAndRead(h) }
        withCoordinator(h) { c, settle ->
            c.start(owner)
            settle()
            assertEquals("unknown: still locked", DeletionGate.Destination.Recovery, h.gate.state.value.destination)
            checkNotNull(restore).invoke()
            assertTrue("the kept approval attributes the confirmed empty", c.recheck())
        }
        assertEquals(DeletionGate.Destination.Empty, h.gate.state.value.destination)
        assertEquals(1, openings)
        assertEquals("no second sign-out", 1, h.events.count { it == "sign-out" })
    }

    @Test fun aRetryArrivingWhileTheFirstRequestWaitsIsJoinedEvenWhenTheFirstEndsUnauthorized() = runBlocking {
        val h = Harness()
        h.open()
        val reply = CompletableDeferred<Unit>()
        h.replyGate = reply
        h.replies += { 401 }
        withCoordinator(h) { c, settle ->
            c.start(owner)
            while (h.sent.isEmpty()) kotlinx.coroutines.yield()
            c.retryServer()
            reply.complete(Unit)
            settle()
        }
        assertEquals("one DELETE: the retry joined the request in flight", 1, h.events.count { it == "delete" })
        assertEquals(DeletionPhase.REQUESTING_SERVER, checkNotNull(h.record()).phase)
    }

    @Test fun aPersistentWriteFailureEndsAttributionAndReleasesTheReservation() = runBlocking {
        val h = Harness()
        h.open()
        h.beforeReply = { h.failWrites = true }
        withCoordinator(h) { c, settle ->
            c.start(owner)
            settle()
            assertEquals("the 204 could not be saved: still Q", DeletionPhase.REQUESTING_SERVER, checkNotNull(h.record()).phase)
            h.failWrites = false
            h.beforeReply = {}
            c.retryServer()
            settle()
        }
        assertEquals("the received 204 is attributed to its own attempt: no second DELETE", 1,
            h.events.count { it == "delete" })
        val record = checkNotNull(h.record())
        assertEquals(1L, record.serverAttempt)
        assertTrue(record.phase >= DeletionPhase.SERVER_DELETED)
    }

    @Test fun aRestoredServerDeletedRecordWithoutAReservationReservesBeforeTheFirebasePhase() = runBlocking {
        val seed = Harness()
        seed.store.read()
        val q = checkNotNull(seed.store.begin(owner, "01234567-89ab-4def-8123-456789abcdef"))
        val marked = checkNotNull(seed.store.markSending(q, owner))
        checkNotNull(seed.store.serverDeleted(marked, marked))
        val h = Harness(obligations = settled, withRetirement = true)
        h.reserveFailures = 1
        h.open()
        withCoordinator(h) { c, settle ->
            c.finishFirebase()
            settle()
            assertEquals("a failed reservation keeps S, no SDK call", DeletionPhase.SERVER_DELETED, checkNotNull(h.record()).phase)
            assertFalse("sdk" in h.events)
            c.resume()
            settle()
            assertTrue("the restored S reserved", checkNotNull(h.record()).retirement != null)
            c.finishFirebase()
            settle()
        }
        assertEquals(listOf("reserve", "sdk", "sign-out"), h.events)
        assertEquals(DeletionGate.Destination.Empty, h.gate.state.value.destination)
    }

    @Test fun anotherAccountChosenDuringRecoveryIsRecordedAndTheOwnerCanStillBeRecovered() = runBlocking {
        val seed = Harness()
        seed.store.read()
        val q = checkNotNull(seed.store.begin(owner, "01234567-89ab-4def-8123-456789abcdef"))
        val marked = checkNotNull(seed.store.markSending(q, owner))
        checkNotNull(seed.store.serverDeleted(marked, marked))
        val h = Harness(fence = null)
        h.open()
        h.signIns += RecoverySignIn.Other("B")
        withCoordinator(h) { c, settle ->
            c.recoverOwner(activity(), RecoveryProvider.GOOGLE)
            settle()
            val afterOther = checkNotNull(h.record())
            assertEquals(AuthObservation.OTHER, afterOther.observation)
            h.restored = RestoredUser.Present("B")
            c.recoverOwner(activity(), RecoveryProvider.GOOGLE)
            settle()
        }
        assertEquals(AuthObservation.OWNER, checkNotNull(h.record()).observation)
        assertEquals(2, h.signInCalls)
        assertFalse("no delete or sign-out of B", "sdk" in h.events || "sign-out" in h.events)
    }

    private fun activity() = DeletionUiHost(null)

    /** A coordinator on a child scope of this test; [settle] waits until every job it launched has ended. */
    private suspend fun withCoordinator(h: Harness,
                                        block: suspend (AccountDeletionCoordinator, suspend () -> Unit) -> Unit) =
        kotlinx.coroutines.withTimeout(30_000) {
            coroutineScope {
                val job = kotlinx.coroutines.SupervisorJob(coroutineContext[kotlinx.coroutines.Job])
                val scope = CoroutineScope(coroutineContext + job)
                val settle: suspend () -> Unit = {
                    while (job.children.any { it.isActive }) job.children.toList().forEach { it.join() }
                }
                try {
                    block(h.coordinator(scope), settle)
                    settle()
                } finally {
                    job.cancel()
                }
            }
        }

    private suspend fun seedServerDeleted(): DeletionRecord {
        val seed = Harness()
        seed.store.read()
        val q = checkNotNull(seed.store.begin(owner, "01234567-89ab-4def-8123-456789abcdef"))
        val marked = checkNotNull(seed.store.markSending(q, owner))
        return checkNotNull(seed.store.serverDeleted(marked, marked))
    }

    @Test fun aSavedServerDeletionWhoseResultAndFirstReadAreLostIsAttributedByTheRetry() = runBlocking {
        val h = Harness()
        h.open()
        var restore: (() -> Unit)? = null
        h.beforeReply = { if (restore == null) restore = loseResultAndRead(h) }
        withCoordinator(h) { c, settle ->
            c.start(owner)
            settle()
            checkNotNull(restore).invoke()
            c.retryServer()
            settle()
        }
        assertEquals("the kept 204 is attributed to the saved S and the deletion continues; no second DELETE",
            listOf("delete", "sdk"), h.events)
        assertEquals(DeletionPhase.FIREBASE_DELETED, checkNotNull(h.record()).phase)
    }

    @Test fun aDeletedSdkResultWhoseSaveFailedIsSavedByTheSameCoordinatorWithoutAnotherCall() = runBlocking {
        val h = Harness()
        h.open()
        h.onSdk = { h.failWrites = true; h.fence = null }
        withCoordinator(h) { c, settle ->
            c.start(owner)
            settle()
            assertEquals(DeletionPhase.FIREBASE_DELETE_IN_FLIGHT, checkNotNull(h.record()).phase)
            h.failWrites = false
            c.finishFirebase()
            settle()
        }
        assertEquals("one SDK call", 1, h.events.count { it == "sdk" })
        assertEquals(DeletionPhase.FIREBASE_DELETED, checkNotNull(h.record()).phase)
    }

    @Test fun aGenerationChangeAfterTheSavedSdkAttemptCallsNoSdk() = runBlocking {
        val h = Harness()
        h.open()
        // After the 204 the next commits are S, then the saved SDK attempt; the second one moves the generation.
        h.beforeReply = { h.afterCommit = { h.afterCommit = { h.fence = AuthIdentityFence("A", 2) } } }
        withCoordinator(h) { c, settle ->
            c.start(owner)
            settle()
        }
        assertFalse("no SDK call for a moved generation", "sdk" in h.events)
        val record = checkNotNull(h.record())
        assertEquals(DeletionPhase.FIREBASE_DELETE_IN_FLIGHT, record.phase)
        assertFalse(record.sdkPending)
    }

    @Test fun aCancelledCallerDoesNotReleaseTheCancellationsSectionBeforeItsReleaseReturns() = runBlocking {
        val seed = Harness()
        seed.store.read()
        checkNotNull(seed.store.begin(owner, "01234567-89ab-4def-8123-456789abcdef"))
        val h = Harness()
        h.open()
        val reached = java.util.concurrent.CountDownLatch(1)
        val proceed = java.util.concurrent.CountDownLatch(1)
        // Blocks inside the handed-off auth block after the clear, outside the writer and the gate's monitor.
        h.gate.opened = { reached.countDown(); check(proceed.await(10, java.util.concurrent.TimeUnit.SECONDS)) }
        kotlinx.coroutines.withTimeout(30_000) {
            coroutineScope {
                val process = CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.Default)
                val auth = com.jay.fxi.data.auth.AuthTransitionCoordinator(process) { null }
                val handOff = object : OwnedAuthTransitions {
                    override suspend fun <T> run(block: suspend () -> T): T = auth.withOwnedTransition(block)
                }
                val c = AccountDeletionCoordinator(h.store, h.gate, { h.fence }, h.server, h.auth, handOff, h.ordering,
                    null, h.finalizer, url, this) { "01234567-89ab-4def-8123-456789abcdef" }
                val caller = launch(kotlinx.coroutines.Dispatchers.Default) { c.cancel() }
                kotlinx.coroutines.runInterruptible(kotlinx.coroutines.Dispatchers.IO) { check(reached.await(10, java.util.concurrent.TimeUnit.SECONDS)) }
                caller.cancel()
                val recheck = async(kotlinx.coroutines.Dispatchers.Default) { c.recheck() }
                kotlinx.coroutines.delay(300)
                assertFalse("the section is still the cancellation's", recheck.isCompleted)
                proceed.countDown()
                recheck.await()
                process.cancel()
            }
            Unit
        }
        assertEquals(DeletionGate.Destination.Empty, h.gate.state.value.destination)
    }

    @Test fun anUnstartedReleaseWhoseFirstReadFailsKeepsItsApprovalForTheRecheck() = runBlocking {
        val h = Harness(ordering = DeletionServerOrdering.NONE)
        h.open()
        var openings = 0
        h.gate.opened = { openings++ }
        withCoordinator(h) { c, settle ->
            assertTrue(c.start(owner))
            check(file.parentFile!!.mkdirs() || file.parentFile!!.isDirectory)
            check(file.mkdir())
            settle()
            assertEquals(DeletionGate.Destination.Recovery, h.gate.state.value.destination)
            check(file.delete())
            assertTrue(c.recheck())
        }
        assertEquals(DeletionGate.Destination.Empty, h.gate.state.value.destination)
        assertEquals(1, openings)
    }

    @Test fun aRecoverySignInInFlightFirstSavesTheIdentityChangeEvidence() = runBlocking {
        for (case in listOf("evidence-fails", "observation-lost")) {
            temp.root.listFiles()?.forEach { it.deleteRecursively() }
            val s = seedServerDeleted()
            val seed = Harness()
            seed.store.read()
            checkNotNull(seed.store.startSdk(s, owner))
            val h = Harness(fence = null)
            h.open()
            if (case == "evidence-fails") h.failWrites = true
            else {
                h.signIns += RecoverySignIn.Other("B")
                h.onSignIn = { h.failWrites = true }
            }
            withCoordinator(h) { c, settle ->
                c.recoverOwner(activity(), RecoveryProvider.GOOGLE)
                settle()
            }
            h.failWrites = false
            if (case == "evidence-fails") {
                assertEquals("no sign-in without the saved evidence", 0, h.signInCalls)
            } else {
                assertEquals(1, h.signInCalls)
                val later = Harness(fence = null)
                later.restored = RestoredUser.None
                later.open()
                withCoordinator(later) { c, settle -> c.resume(); settle() }
                assertEquals("the lost observation cannot be replaced by a null inference",
                    DeletionPhase.FIREBASE_DELETE_IN_FLIGHT, checkNotNull(later.record()).phase)
            }
        }
    }

    @Test fun aRotationConfirmedLateIsResumedBeforeTheFinalClear() = runBlocking {
        val h = Harness(obligations = settled, withRetirement = true)
        h.rotationFailures = 1
        h.open()
        withCoordinator(h) { c, settle ->
            c.start(owner)
            settle()
        }
        assertEquals(DeletionSnapshot.Empty, h.store.read())
        assertEquals(DeletionGate.Destination.Empty, h.gate.state.value.destination)
    }

    @Test fun aReservedDeletedRecordRestoredWithoutAPortIsNeverCleared() = runBlocking {
        val s = seedServerDeleted()
        val seed = Harness()
        seed.store.read()
        val reserved = checkNotNull(seed.store.reserve(s, plan, beforeRotation))
        val rotated = checkNotNull(seed.store.confirmRotation(reserved, afterRotation))
        val f = checkNotNull(seed.store.startSdk(rotated, owner))
        checkNotNull(seed.store.sdkResult(f, f, true))
        val h = Harness(obligations = settled)
        h.open()
        withCoordinator(h) { c, settle -> c.resume(); settle() }
        assertEquals(DeletionPhase.FIREBASE_DELETED, checkNotNull(h.record()).phase)
        assertFalse("sign-out" in h.events)
    }

    private val secondOperation = "fedcba98-7654-4321-8fed-cba987654321"

    @Test fun anEarlierOperationsKept204DoesNotBlockTheNextOperationsDelete() = runBlocking {
        val h = Harness(obligations = settled, withRetirement = true)
        h.operations += listOf("01234567-89ab-4def-8123-456789abcdef", secondOperation)
        h.open()
        var restore: (() -> Unit)? = null
        h.beforeReply = { if (restore == null) restore = loseResultAndRead(h) }
        withCoordinator(h) { c, settle ->
            c.start(owner)
            settle()
            checkNotNull(restore).invoke()
            // The lock screen's S action, not the request retry: the kept 204 is never consulted on this path.
            c.finishFirebase()
            settle()
            assertEquals(DeletionSnapshot.Empty, h.store.read())
            assertTrue("a second deletion in the same process", c.start(owner))
            settle()
        }
        assertEquals(listOf("delete", "reserve", "sdk", "sign-out", "delete", "reserve", "sdk", "sign-out"), h.events)
        assertEquals(DeletionSnapshot.Empty, h.store.read())
    }

    @Test fun anEarlierOperationsKeptSdkResultDoesNotBlockTheNextOperation() = runBlocking {
        val h = Harness(obligations = settled, withRetirement = true)
        h.operations += listOf("01234567-89ab-4def-8123-456789abcdef", secondOperation)
        h.open()
        var restore: (() -> Unit)? = null
        h.onSdk = { if (restore == null) restore = loseResultAndRead(h) }
        withCoordinator(h) { c, settle ->
            c.start(owner)
            settle()
            checkNotNull(restore).invoke()
            c.resume()
            settle()
            assertEquals(DeletionSnapshot.Empty, h.store.read())
            assertTrue("a second deletion in the same process", c.start(owner))
            settle()
        }
        assertEquals("the second operation's SDK is called once",
            listOf("delete", "reserve", "sdk", "sign-out", "delete", "reserve", "sdk", "sign-out"), h.events)
        assertEquals(DeletionSnapshot.Empty, h.store.read())
    }

    @Test fun aFirstQSaveFailureIsReleasedByTheSameCoordinatorsRecheckOnceTheDiskReadsEmpty() = runBlocking {
        val h = Harness()
        h.open()
        var openings = 0
        h.gate.opened = { openings++ }
        check(file.parentFile!!.mkdirs() || file.parentFile!!.isDirectory)
        check(file.mkdir())
        withCoordinator(h) { c, settle ->
            assertTrue(c.start(owner))
            settle()
            assertEquals(DeletionGate.Destination.Recovery, h.gate.state.value.destination)
            check(file.delete())
            assertTrue("the kept approval releases the hold on the confirmed empty", c.recheck())
        }
        assertEquals(DeletionGate.Destination.Empty, h.gate.state.value.destination)
        assertEquals(1, openings)
        assertTrue("no DELETE, no SDK", h.events.isEmpty())
    }

    @Test fun aFirstQSavedButLostKeepsTheLockAndOnlyTheRetrySendsIt() = runBlocking {
        val h = Harness()
        h.open()
        val restore = loseResultAndRead(h)
        withCoordinator(h) { c, settle ->
            assertTrue(c.start(owner))
            settle()
            restore()
            assertFalse("the saved Q keeps the lock", c.recheck())
            assertEquals(DeletionGate.Destination.Active, h.gate.state.value.destination)
            assertTrue("nothing was sent", h.events.isEmpty())
            c.retryServer()
            settle()
        }
        assertEquals(1, h.events.count { it == "delete" })
        assertTrue(checkNotNull(h.record()).phase >= DeletionPhase.SERVER_DELETED)
    }

    private fun Harness.recordPoints(): MutableList<String> = CopyOnWriteArrayList<String>().also { points ->
        gate.observe = { point -> if (point.startsWith("s106-")) points += point }
    }

    @Test fun theDeathPointsOfACompleteRunComeInOrderAndTheClearIsEnteredOnlyWhenSettled() = runBlocking {
        for (settledRun in listOf(true, false)) {
            temp.root.listFiles()?.forEach { it.deleteRecursively() }
            val h = Harness(obligations = if (settledRun) settled else TerminalObligations.UNSETTLED, withRetirement = true)
            h.open()
            val points = h.recordPoints()
            withCoordinator(h) { c, settle -> c.start(owner); settle() }
            val common = listOf("s106-drained", "s106-q-saved", "s106-marked", "s106-204", "s106-s-saved", "s106-reserved",
                "s106-f-saved", "s106-sdk-returned", "s106-d-saved")
            val tail = if (settledRun) listOf("s106-final-sign-out-entered", "s106-finalize-entered")
            else listOf("s106-terminal-deferred")
            assertEquals(common + tail, points)
        }
    }

    @Test fun theFailedSendPointsNameWhatTheAppObserved() = runBlocking {
        for ((reply, point) in listOf<Pair<() -> Int, String>>(
            { throw java.net.SocketTimeoutException("timeout") } to "s106-timeout-observed",
            { throw IOException("unexpected end of stream") } to "s106-reply-lost",
            { 503 } to "s106-5xx-observed"
        )) {
            temp.root.listFiles()?.forEach { it.deleteRecursively() }
            val h = Harness()
            h.open()
            h.replies += reply
            val points = h.recordPoints()
            withCoordinator(h) { c, settle -> c.start(owner); settle() }
            assertEquals(listOf("s106-drained", "s106-q-saved", "s106-marked", point), points)
            assertEquals(DeletionPhase.REQUESTING_SERVER, checkNotNull(h.record()).phase)
        }
    }

    @Test fun aRestoredDeletedRecordWithAReservationButNoJournalResumesItAndNeverClearsWhileUnsettled() = runBlocking {
        val s = seedServerDeleted()
        val seed = Harness()
        seed.store.read()
        val reserved = checkNotNull(seed.store.reserve(s, plan, beforeRotation))
        val f = checkNotNull(seed.store.startSdk(reserved, owner))
        val d = checkNotNull(seed.store.sdkResult(f, f, true))
        assertNull(d.journalReference)
        val h = Harness(withRetirement = true)
        h.open()
        val points = h.recordPoints()
        withCoordinator(h) { c, settle -> c.resume(); settle() }
        val after = checkNotNull(h.record())
        assertEquals(DeletionPhase.FIREBASE_DELETED, after.phase)
        assertEquals("the same reservation is resumed", d.retirement, after.retirement)
        assertTrue("its rotation is confirmed", after.journalReference != null)
        assertEquals(listOf("s106-terminal-deferred"), points)
        assertFalse("no sign-out", "sign-out" in h.events)
    }
}
