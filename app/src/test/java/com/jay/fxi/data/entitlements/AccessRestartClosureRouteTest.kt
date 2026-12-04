package com.jay.fxi.data.entitlements

import com.jay.fxi.data.auth.AccessOrderSequence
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
        val trackingId: String get() = r.control.trackingLifetimeId.value
        var uses = 0

        private val source = object : EntitlementsSource {
            override suspend fun currentIdentity() = live.get()?.let { EntitlementsIdentity(it.uid, it.authGeneration) }
            override suspend fun fetch(freshPremium: Boolean): EntitlementsResult {
                val identity = checkNotNull(currentIdentity()) { "a request was sent with nobody signed in" }
                val call = Call(freshPremium, identity)
                calls.send(call)
                return EntitlementsResult.Answered(identity, call.reply.await())
            }
        }
        private val runtime = AccessRestartCoordinator(r.owner, AccessPurgePort {
            val result = PurgeSettlementRunner(r.owner).runOnce { _, _ -> PurgeResult.Completed }
            passes += result.toString().take(200)
            if ((result as? PurgeSettlementRunner.Result.Attempt)?.confirmation == PurgeSettlementEngine.Confirmation.SAVED) {
                PurgeResult.Completed
            } else PurgeResult.Deferred("not saved")
        }, { false }, BootReadingSource { BootReading("boot", 1000L) },
            { s, e, g -> local.answer(s, e, g).also { locals += it } }) { s, e -> previous.answer(s, e).also { previouses += it } }
        private val placeholder = UnimplementedScopePurger()
        val access = PremiumAccessCoordinator(source, r.owner, placeholder, placeholder, scope,
            { System.nanoTime() / 1_000_000 }, jitter = ProbeJitter.None, persistenceRetryDelayMillis = 50L,
            liveFence = { live.get() }, orders = AccessOrderSequence(), restart = runtime).also {
            it.onFreshApprovalRequiredForTest = { floor -> floors += floor }
            it.onQueryStartedForTest = { order, _, origin, intent, _ -> starts += Start(order, origin, intent) }
        }

        suspend fun use() { if (access.topicGrant() != null) uses++ }

        suspend fun evidence(): String {
            val raw = r.raw()
            return "uses=$uses grant=${access.topicGrant() != null} floors=$floors starts=$starts " +
                "locals=${locals.map { it != null }} previouses=${previouses.map { it?.previousTrackingLifetimeId }} " +
                "tracking=$trackingId intents=${raw[ControlStoreTestStorage.RECOVERY]} holds=${raw[ControlStoreTestStorage.HOLD]} " +
                "seals=${raw[ControlStoreTestStorage.SEAL]} journal=${r.owner.load().pendingPurges} " +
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
            r.owner.bindOwner(uid)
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
}
