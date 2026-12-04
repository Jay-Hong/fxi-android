package com.jay.fxi.data.entitlements

import com.jay.fxi.data.auth.AccessOrderSequence
import com.jay.fxi.data.auth.AuthIdentityFence
import com.jay.fxi.data.entitlements.control.*
import com.jay.fxi.data.entitlements.purge.*
import com.jay.fxi.data.remote.S6KrxCleanupRig.Companion.field
import com.jay.fxi.di.drainedInThisProcess
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * P3i-6b unit 7: which answers approve an axis again once its loss is saved.
 *
 * A premium-forced answer approves what it grants. Any other answer grants no premium: it can approve only a
 * capability that is waiting, only when it was asked after the save, and only when nothing stronger is owed.
 *
 * The access coordinator, its restart coordinator and the record file are the real ones. Each request the
 * coordinator sends waits here for its answer, so the order of starts and answers is the test's.
 */
internal class AccessRestartCapabilityApprovalTest {
    @get:Rule val folder = TemporaryFolder()
    private val uid = "A"
    private val identity = EntitlementsIdentity(uid, 1L)
    private val uncertain = TopicAccessBlock.CONTEXT_UNCERTAIN

    private class Call(val freshPremium: Boolean) { val reply = CompletableDeferred<EntitlementsOutcome>() }
    private data class Start(val order: Long, val origin: QueryOrigin, val intent: RefreshIntent)

    private inner class World(
        val scope: CoroutineScope,
        val r: ControlStoreTestStorage,
        val access: PremiumAccessCoordinator,
        val runtime: AccessRestartCoordinator,
        /** Requests sent with `fresh_premium=true`, and the others, each in the order they were sent. */
        val strong: Channel<Call>,
        val weak: Channel<Call>,
        val floors: List<Long>,
        val starts: List<Start>,
        val skew: AtomicLong,
        /** What each settlement pass answered. */
        val passes: List<String>
    ) {
        val facts get() = access.accessSnapshot.facts
        /** The requests owed on disk. */
        suspend fun owed(): String = r.raw()[ControlStoreTestStorage.DEMAND].orEmpty()
        suspend fun evidence() = "floors=$floors starts=$starts owed=${owed()} userBlocks=${facts.userBlocks} " +
            "capabilityBlocks=${facts.capabilityBlocks} journal=${r.owner.load().pendingPurges} " +
            "seals=${r.raw()[ControlStoreTestStorage.SEAL]} passes=${passes.size}:${passes.takeLast(3)}"

        suspend fun until(label: String, reached: suspend () -> Boolean) {
            val end = System.nanoTime() + 20_000_000_000L
            while (!reached()) {
                if (System.nanoTime() > end) throw AssertionError("$label: not reached in 20 s. ${evidence()}")
                delay(2)
            }
        }

        suspend fun next(channel: Channel<Call>, label: String): Call =
            withTimeoutOrNull(20_000) { channel.receive() } ?: throw AssertionError("$label: no such request was sent. ${evidence()}")

        /** A caller's ordinary refresh, past the client debounce on the injected clock. Returns with its request out. */
        suspend fun ordinary(label: String): Pair<Deferred<Unit>, Call> {
            skew.addAndGet(RecheckSchedule.IF_STALE_DEBOUNCE_MILLIS)
            val before = starts.size
            val refresh = scope.async { access.refresh(RefreshIntent.IF_STALE) }
            val call = next(weak, label)
            assertEquals("premise: $label started as an ordinary refresh. ${evidence()}", listOf(RefreshIntent.IF_STALE),
                starts.drop(before).filter { it.origin == QueryOrigin.CALLER }.map { it.intent })
            return refresh to call
        }
    }

    private fun world(name: String, body: suspend World.() -> Unit) = runBlocking {
        val r = ControlStoreTestStorage(File(folder.root, "$name.preferences_pb"))
        val process = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            r.seed()
            r.owner.bindOwner(uid)
            val strong = Channel<Call>(Channel.UNLIMITED)
            val weak = Channel<Call>(Channel.UNLIMITED)
            val source = object : EntitlementsSource {
                override suspend fun currentIdentity() = identity
                override suspend fun fetch(freshPremium: Boolean): EntitlementsResult {
                    val call = Call(freshPremium)
                    (if (freshPremium) strong else weak).send(call)
                    return EntitlementsResult.Answered(identity, call.reply.await())
                }
            }
            val passes = CopyOnWriteArrayList<String>()
            val runtime = AccessRestartCoordinator(r.owner, AccessPurgePort {
                val result = PurgeSettlementRunner(r.owner).runOnce { _, _ -> PurgeResult.Completed }
                passes += result.toString().take(300)
                if ((result as? PurgeSettlementRunner.Result.Attempt)?.confirmation == PurgeSettlementEngine.Confirmation.SAVED) {
                    PurgeResult.Completed
                } else PurgeResult.Deferred("not saved")
            }, { false }, BootReadingSource { BootReading("boot", 1000L) }, ::drainedInThisProcess) { _, _ -> null }
            val skew = AtomicLong()
            val placeholder = UnimplementedScopePurger()
            val access = PremiumAccessCoordinator(source, r.owner, placeholder, placeholder, process,
                { System.nanoTime() / 1_000_000 + skew.get() }, jitter = ProbeJitter.None, persistenceRetryDelayMillis = 50L,
                liveFence = { AuthIdentityFence(uid, 1) }, orders = AccessOrderSequence(), restart = runtime)
            val floors = CopyOnWriteArrayList<Long>()
            val starts = CopyOnWriteArrayList<Start>()
            access.onFreshApprovalRequiredForTest = { floors += it }
            access.onQueryStartedForTest = { order, _, origin, intent, _ -> starts += Start(order, origin, intent) }
            val world = World(this, r, access, runtime, strong, weak, floors, starts, skew, passes)
            withTimeout(120_000) {
                access.onIdentityChanged(AuthIdentityFence(uid, 1))
                world.next(strong, "the first approval").reply.complete(EntitlementsOutcome.StableActive(true))
                world.until("premise: both axes are approved") {
                    world.facts.userAllowed && world.facts.capabilityAllowed && access.topicGrant() != null
                }
                world.body()
            }
        } finally {
            process.coroutineContext[Job]!!.cancelAndJoin()
            r.close()
        }
    }

    /** The server hides KRX: the coordinator journals the capability loss itself. Returns its own request after the save. */
    private suspend fun World.loseCapability(base: Int): Call {
        val lose = scope.async { access.refresh(RefreshIntent.FORCE_ENTITLEMENTS) }
        next(weak, "the caller's refresh").reply.complete(EntitlementsOutcome.StableActive(false))
        lose.await()
        until("the capability loss is saved and a fresh approval is required") { floors.size == base + 1 }
        assertTrue("premise: the capability waits for a fresh approval. ${evidence()}", uncertain in facts.capabilityBlocks)
        assertTrue("premise: the user axis is untouched by a capability loss. ${evidence()}", facts.userAllowed)
        val own = next(strong, "the coordinator's own request after the save")
        assertTrue("premise: the loss's entitlements request is owed. ${evidence()}", "FORCE_ENTITLEMENTS" in owed())
        return own
    }

    @Test fun B6_E2_capabilityLoss_ordinaryRefreshOpensItOnceTheOwedRequestIsAnswered() = world("capability") {
        val base = floors.size
        val own = loseCapability(base)
        // The coordinator's premium-forced request still sees KRX hidden: it settles what is owed and opens nothing.
        own.reply.complete(EntitlementsOutcome.StableActive(false))
        until("B6_E2 the premium-forced answer settles the owed request") { "FORCE_" !in owed() }
        assertTrue("B6_E2 an answer that hides KRX leaves the capability closed. ${evidence()}", uncertain in facts.capabilityBlocks)

        // Nothing stronger is owed now: an ordinary refresh that sees KRX opens the capability.
        val (opened, call) = ordinary("the ordinary refresh once nothing is owed")
        call.reply.complete(EntitlementsOutcome.StableActive(true))
        opened.await()
        assertTrue("B6_E2 the capability is open again. ${evidence()}", facts.capabilityAllowed)
        assertTrue("B6_E2 the user axis was never closed. ${evidence()}", facts.userAllowed && access.topicGrant() != null)
        assertEquals("B6_E2 one approval was required. ${evidence()}", base + 1, floors.size)
    }

    @Test fun B6_E2_capabilityLoss_ordinaryRefreshIsRefusedWhileTheRequestIsOwed() = world("capability-owed") {
        val base = floors.size
        val own = loseCapability(base)
        // An ordinary refresh is weaker than the owed request: a visible answer opens nothing, and the settlement is asked again.
        val (refused, call) = ordinary("the ordinary refresh while the request is owed")
        call.reply.complete(EntitlementsOutcome.StableActive(true))
        refused.await()
        until("B6_E2 the refused approval requires a second fresh approval") { floors.size == base + 2 }
        assertTrue("B6_E2 the capability stays closed. ${evidence()}", uncertain in facts.capabilityBlocks)
        assertTrue("B6_E2 the refusal closes the capability alone. ${evidence()}", facts.userAllowed && access.topicGrant() != null)
        assertTrue("B6_E2 the request is still owed. ${evidence()}", "FORCE_ENTITLEMENTS" in owed())

        // The coordinator's request was out before that second requirement. Its answer is not used, and it asks again.
        own.reply.complete(EntitlementsOutcome.StableActive(true))
        val again = next(strong, "the coordinator's request after the second requirement")
        assertTrue("B6_E2 the earlier premium-forced answer opened nothing. ${evidence()}", uncertain in facts.capabilityBlocks)
        again.reply.complete(EntitlementsOutcome.StableActive(true))
        until("B6_E2 the request asked after the second requirement opens the capability") { facts.capabilityAllowed }
        assertTrue("B6_E2 the owed request is settled. ${evidence()}", "FORCE_" !in owed())
        assertEquals("B6_E2 the approval required nothing more. ${evidence()}", base + 2, floors.size)
    }

    @Test fun B6_E2_premiumLoss_ordinaryRefreshOpensNothingAndOnlyALaterPremiumRequestOpensBoth() = world("premium") {
        val base = floors.size
        val lose = scope.async { access.refresh(RefreshIntent.FORCE_PREMIUM) }
        next(strong, "the caller's premium refresh").reply.complete(EntitlementsOutcome.StableInactive(false))
        lose.await()
        until("the premium loss is saved and a fresh approval is required") { floors.size == base + 1 }
        assertTrue("premise: both axes wait for a fresh approval. ${evidence()}",
            uncertain in facts.userBlocks && uncertain in facts.capabilityBlocks)
        val own = next(strong, "the coordinator's own premium request after the save")
        assertTrue("premise: the loss's premium request is owed. ${evidence()}", "FORCE_PREMIUM" in owed())

        val (refused, first) = ordinary("the ordinary refresh while the premium request is owed")
        first.reply.complete(EntitlementsOutcome.StableActive(true))
        refused.await()
        until("B6_E2 the refused approval requires a second fresh approval") { floors.size == base + 2 }
        assertTrue("B6_E2 both axes stay closed. ${evidence()}",
            uncertain in facts.userBlocks && uncertain in facts.capabilityBlocks && access.topicGrant() == null)
        assertTrue("B6_E2 the premium request is still owed. ${evidence()}", "FORCE_PREMIUM" in owed())

        // The premium request that was already out started before the second requirement: its grant opens nothing.
        own.reply.complete(EntitlementsOutcome.StableActive(true))
        val again = next(strong, "the coordinator's premium request after the second requirement")
        assertTrue("B6_E2 the earlier premium answer opened nothing. ${evidence()}",
            uncertain in facts.userBlocks && uncertain in facts.capabilityBlocks && access.topicGrant() == null)
        again.reply.complete(EntitlementsOutcome.StableActive(true))
        until("B6_E2 the premium request asked after the second requirement opens both") {
            facts.userAllowed && facts.capabilityAllowed && access.topicGrant() != null
        }
        assertTrue("B6_E2 the owed request is settled. ${evidence()}", "FORCE_" !in owed())
        assertEquals("B6_E2 the approval required nothing more. ${evidence()}", base + 2, floors.size)
    }

    @Test fun B6_E2_ordinaryRefreshStartedBeforeTheSaveOpensNothing() = world("before-save") {
        val base = floors.size
        val (early, sent) = ordinary("the ordinary refresh before the loss is saved")
        // The fence and the decision stay as they are: only the request's place before the save can drop its answer.
        r.owner.journalRetired(LossObligation(uid, PurgeScope.CAPABILITY, "previous-c"), PurgeCause.UNKNOWN)
        access.resumePendingPurges()
        until("the row is removed and a fresh approval is required") { floors.size == base + 1 }
        assertTrue("premise: the capability waits for a fresh approval. ${evidence()}", uncertain in facts.capabilityBlocks)
        sent.reply.complete(EntitlementsOutcome.StableActive(true))
        early.await()
        assertTrue("B6_E2 a refresh started before the save approves nothing. ${evidence()}", uncertain in facts.capabilityBlocks)

        // The same answer to a refresh started after the save opens the capability.
        val (late, again) = ordinary("the ordinary refresh after the save")
        again.reply.complete(EntitlementsOutcome.StableActive(true))
        late.await()
        assertTrue("B6_E2 a refresh started after the save opens the capability. ${evidence()}", facts.capabilityAllowed)
        assertEquals("B6_E2 one approval was required. ${evidence()}", base + 1, floors.size)
    }

    @Test fun B6_E2_ordinaryRefreshApprovesTheCapabilityAndNeverTheUser() = world("both-rows") {
        val base = floors.size
        r.owner.journalRetired(LossObligation(uid, PurgeScope.USER, "previous-u"), PurgeCause.UNKNOWN)
        r.owner.journalRetired(LossObligation(uid, PurgeScope.CAPABILITY, "previous-c"), PurgeCause.UNKNOWN)
        access.resumePendingPurges()
        until("both rows are removed and a fresh approval is required") { floors.size == base + 1 }
        assertTrue("premise: both axes wait for a fresh approval. ${evidence()}",
            uncertain in facts.userBlocks && uncertain in facts.capabilityBlocks && access.topicGrant() == null)
        assertTrue("premise: no request is owed on disk. ${evidence()}", "FORCE_" !in owed())
        val own = next(strong, "the coordinator's own premium request after the save")

        val (refresh, call) = ordinary("the ordinary refresh after the save")
        call.reply.complete(EntitlementsOutcome.StableActive(true))
        refresh.await()
        assertTrue("B6_E2 the ordinary answer approves the waiting capability. ${evidence()}", facts.capabilityAllowed)
        assertTrue("B6_E2 the ordinary answer never approves the user axis. ${evidence()}",
            uncertain in facts.userBlocks && access.topicGrant() == null)
        assertEquals("B6_E2 one approval was required. ${evidence()}", base + 1, floors.size)

        own.reply.complete(EntitlementsOutcome.StableActive(true))
        until("B6_E2 the premium request opens the user axis") { facts.userAllowed && access.topicGrant() != null }
    }

    @Test fun B6_E2_ordinaryRefreshLeavesAnApprovedCapabilityAlone() = world("approved") {
        val base = floors.size
        // A user-only rotation, asked of the restart coordinator directly. The access coordinator makes none itself;
        // this is the one way to have a premium request owed on disk while the capability stays approved.
        val before = r.owner.load()
        val binding = field(access, "probeEpoch") as Long
        runtime.rotateAfterConfirmation(before, setOf(PurgeScope.USER), binding, emptySet(), PurgeCause.UNKNOWN) {
            r.owner.beginRotation(true, false, PurgeCause.UNKNOWN)
        }
        access.resumePendingPurges()
        until("the user row is removed and a fresh approval is required") { floors.size == base + 1 }
        assertTrue("premise: a premium request is owed. ${evidence()}", "FORCE_PREMIUM" in owed())
        assertTrue("premise: the user axis waits for a fresh approval. ${evidence()}", uncertain in facts.userBlocks)
        assertTrue("premise: the capability is still approved. ${evidence()}", facts.capabilityAllowed)
        next(strong, "the coordinator's own premium request after the save")

        val (refresh, call) = ordinary("the ordinary refresh while the premium request is owed")
        call.reply.complete(EntitlementsOutcome.StableActive(true))
        refresh.await()
        assertTrue("B6_E2 an approved capability stays open after an ordinary answer. ${evidence()}", facts.capabilityAllowed)
        assertEquals("B6_E2 no further approval is required. ${evidence()}", base + 1, floors.size)
    }
}
