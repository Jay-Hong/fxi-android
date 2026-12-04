package com.jay.fxi.di

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import com.jay.fxi.S64HeadWorld
import com.jay.fxi.data.auth.AuthIdentityFence
import com.jay.fxi.data.entitlements.AccessPurgePort
import com.jay.fxi.data.entitlements.DeletionAdmissionStore
import com.jay.fxi.data.entitlements.DeletionPreferenceInputs
import com.jay.fxi.data.entitlements.DeletionRecord
import com.jay.fxi.data.entitlements.DeletionRecordStore
import com.jay.fxi.data.entitlements.DeletionSettlementOwner
import com.jay.fxi.data.entitlements.DeletionSnapshot
import com.jay.fxi.data.entitlements.EntitlementsOutcome
import com.jay.fxi.data.entitlements.EpochIdGenerator
import com.jay.fxi.data.entitlements.ObligationState
import com.jay.fxi.data.entitlements.PurgeResult
import com.jay.fxi.data.entitlements.PurgeScope
import com.jay.fxi.data.entitlements.QueryOrigin
import com.jay.fxi.data.entitlements.RefreshIntent
import com.jay.fxi.data.entitlements.SettlementWriterExclusion
import com.jay.fxi.data.entitlements.applied
import com.jay.fxi.data.entitlements.purge.DerivedHereSettlementKeepPort
import com.jay.fxi.data.entitlements.purge.KeepDestination
import com.jay.fxi.data.entitlements.purge.KnownRowKeepSettlement
import com.jay.fxi.data.entitlements.purge.PurgeCause
import com.jay.fxi.data.entitlements.purge.PurgeTargetAdapter
import com.jay.fxi.data.entitlements.purge.SettlementKeepPort
import com.jay.fxi.data.entitlements.purge.SettlementOwner
import com.jay.fxi.data.entitlements.purge.TargetOutcome
import com.jay.fxi.data.graph.DefaultGraphV2AtomicFileIo
import com.jay.fxi.data.graph.FileGraphV2DiskStore
import com.jay.fxi.data.graph.KrxBetaGraphData
import com.jay.fxi.data.local.CutoverRetrySignal
import com.jay.fxi.data.local.CutoverSettlement
import com.jay.fxi.data.local.TopicLastKnownStore
import com.jay.fxi.data.remote.S6Krx4Rig
import com.jay.fxi.data.remote.S6Krx4Rig.Companion.G
import com.jay.fxi.data.remote.S6Krx4Rig.Companion.K
import com.jay.fxi.data.remote.TopicDisplayOwner
import com.jay.fxi.data.remote.TopicUseLifetime
import java.io.File
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * P3i-6b unit 7: one access file, the access coordinator on it, its restart coordinator, the settlement
 * owner and the keep port, with the topic session the runtime factory assembled and that is live.
 *
 * The coordinator asks for the settlement itself. Nothing here calls the owner or the port.
 */
@OptIn(ExperimentalCoroutinesApi::class)
internal class SettlementRealOwnerContractTest {

    @get:Rule val folder = TemporaryFolder()

    private class Gate {
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
    }

    /** One question the settlement asked of a destination: the journal row it was working, by position and bytes. */
    private data class Ask(val index: Int, val raw: String, val axis: PurgeScope, val destination: KeepDestination,
        val result: PurgeResult)

    /** What the session showed before a loss, to tell what is kept through it and what comes back after it. */
    private class Mark(val permit: Long, val owner: TopicDisplayOwner?, val wires: Int, val general: Int, val krx: Int,
        val use: TopicUseLifetime)

    /**
     * The composition of the header for one case. A case causes a loss through the coordinator's own inputs and reads
     * what the coordinator, the settlement and the session then do.
     */
    private inner class Composition(private val test: TestScope, sub: String) {
        val rig = S6Krx4Rig(test, "B6_REAL_OWNER", sub, restores = true)
        val parts get() = rig.world.h.parts
        val source get() = rig.world.h.source
        val asked = mutableListOf<Ask>()
        val passes = mutableListOf<PurgeResult>()
        val cutovers = mutableListOf<String>()
        val floors = mutableListOf<Long>()
        private val files = Job()
        private var held: Gate? = null

        suspend fun close() {
            rig.close()
            files.cancelAndJoin()
        }

        fun evidence() = "asked=$asked passes=$passes cutovers=$cutovers floors=$floors fetches=${source.calls.size} " +
            "queries=${rig.queries.takeLast(8)} userBlocks=${rig.snapshot.facts.userBlocks} " +
            "capabilityBlocks=${rig.snapshot.facts.capabilityBlocks} permit=${rig.snapshot.krxPermitSeq} " +
            "desiredK=${K in rig.desired} krxSends=${rig.krxSends.size} owner=${rig.display.owner} wires=${rig.world.wires.size} " +
            "identity=${rig.world.identity}"

        /** Runs the scheduler until [reached]. The deletion record store answers from IO threads, so this waits in real time too. */
        fun pump(label: String, reached: () -> Boolean) {
            val end = System.nanoTime() + 20_000_000_000L
            while (true) {
                test.runCurrent()
                if (reached()) return
                if (System.nanoTime() > end) throw AssertionError("$label: not reached in 20 s. ${evidence()}")
                Thread.sleep(2)
                test.advanceTimeBy(5)
            }
        }

        /** Starts [block] beside the case and runs it to its first wait. */
        fun <T> background(block: suspend () -> T): Deferred<T> = test.async { block() }.also { test.runCurrent() }

        fun krxShown() = rig.display.rates.quotes.values.any { it.source == "krx" }
        fun shows(rate: Double) = rig.display.rates.quotes.values.any { it.rate == rate }
        private fun generalSubscribes() = rig.sends.count { it.first.type == "subscribe" && it.first.topics.any(G::contains) }
        fun mark() = Mark(rig.snapshot.krxPermitSeq, rig.display.owner, rig.world.wires.size, generalSubscribes(), rig.krxSends.size,
            checkNotNull(rig.observation.connection()) { "premise: a live connection" }.use)

        /** Assembles the owner and the port on the rig's store and session, starts the session and binds the settlement. */
        suspend fun live(leaseSeconds: Long = 600) {
            val session = rig.world.runtime.ownedSession
            val graphRoot = folder.newFolder("graph")
            val disk = FileGraphV2DiskStore({ graphRoot }, KrxBetaGraphData.codec, DefaultGraphV2AtomicFileIo(),
                StandardTestDispatcher(test.testScheduler))
            val lastKnown = TopicLastKnownStore(
                PreferenceDataStoreFactory.create(scope = CoroutineScope(files + StandardTestDispatcher(test.testScheduler))) {
                    File(folder.root, "last-known.preferences_pb")
                }, { 0L }, 0L, CoroutineScope(files + StandardTestDispatcher(test.testScheduler)))
            val real = DerivedHereSettlementKeepPort(disk, lastKnown, { SettlementOwner.ClosedAndAbsent },
                { SettlementOwner.Installed(session) }) {
                held?.let { gate ->
                    gate.entered.complete(Unit)
                    gate.release.await()
                }
                parts.store.confirmedReadUnderExclusion()
            }
            val keep = SettlementKeepPort { destination, keep ->
                real.retire(destination, keep).also { asked += Ask(keep.index, keep.raw, keep.axis, destination, it) }
            }
            val recordRoot = folder.newFolder("deletion")
            val records = DeletionRecordStore({ recordRoot }, DeletionAdmissionStore())
            val owner = DeletionSettlementOwner(
                owner = parts.store,
                records = records,
                ids = EpochIdGenerator { error("The ordinary pass allocates no epoch") },
                writers = object : SettlementWriterExclusion {
                    override suspend fun <T> withWritersClosed(record: DeletionRecord?, use: suspend (AuthIdentityFence?) -> T): T {
                        check(record == null) { "The ordinary pass has no deletion record" }
                        return use(null)
                    }
                },
                keep = keep,
                known = KnownRowKeepSettlement(keep, parts.store::confirmedReadUnderExclusion)::settle,
                preferences = DeletionPreferenceInputs(
                    { error("The ordinary pass purges no preference") }, { error("The ordinary pass purges no preference") },
                    { error("The ordinary pass purges no preference") }, { error("The ordinary pass purges no preference") }
                ),
                cutover = { target, _, _ -> cutovers += target; CutoverSettlement.VerifiedAbsent },
                signals = setOf(CutoverRetrySignal()),
                purgePush = { TargetOutcome.NothingToRemove },
                reopenPush = {},
                retiredBank = PurgeTargetAdapter { TargetOutcome.NothingToRemove },
                registration = { ObligationState.PENDING },
                cacheRemainder = { ObligationState.PENDING },
                retireOwner = { ObligationState.PENDING }
            )
            assertEquals("premise: no deletion is recorded", DeletionSnapshot.Empty, records.read())
            assertTrue("premise: this coordinator is on the real store, with a restart coordinator", rig.pac.restoresControl)

            rig.start(leaseSeconds = leaseSeconds)
            rig.acceptKrx()
            assertTrue("premise: the live session shows a KRX quote", krxShown())
            rig.pac.onFreshApprovalRequiredForTest = { floors += it }
            checkNotNull(rig.purge).bound = AccessPurgePort { owner.settle().also { passes += it } }
        }

        /** The next settlement stops at its first confirmed read, where it holds the access exclusion. */
        fun hold() = Gate().also { held = it }

        fun release(gate: Gate) {
            held = null
            gate.release.complete(Unit)
        }

        /**
         * [lose] makes the coordinator journal a real loss. The settlement it starts is held at its first confirmed
         * read, with the access exclusion taken; [whileOwed] runs there. It is released once the coordinator is seen
         * waiting at the store.
         */
        suspend fun settle(label: String, closed: () -> Boolean, whileOwed: suspend () -> Unit = {}, lose: suspend () -> Unit): List<Ask> {
            val gate = hold()
            val askedBefore = asked.size
            val floorsBefore = floors.size
            lose()
            pump("$label: the settlement reached its first confirmation") { gate.entered.isCompleted }

            // The settlement holds the access exclusion here. This call takes the coordinator's lock and then waits at the store.
            val waiting = background { rig.pac.resumePendingPurges() }
            assertFalse("premise: $label the coordinator waits at the store while the exclusion is held", waiting.isCompleted)
            assertTrue("B6_REAL_OWNER $label: the axis is closed and no KRX quote is shown while its row is owed. ${evidence()}",
                closed() && !krxShown())
            whileOwed()

            release(gate)
            pump("$label: the rows were removed and a fresh approval was required") {
                waiting.isCompleted && floors.size > floorsBefore
            }
            assertTrue("B6_REAL_OWNER $label: the removal is saved. ${evidence()}", parts.store.load().pendingPurges.isEmpty())
            assertEquals("B6_REAL_OWNER $label: one fresh approval is required after the removal. ${evidence()}",
                floorsBefore + 1, floors.size)
            return asked.drop(askedBefore)
        }

        /** A capability row alone is owed: KRX is neither wanted nor asked for, and the grant and its GENERAL use stand. */
        fun capabilityAloneIsClosed(label: String, before: Mark) {
            assertTrue("B6_REAL_OWNER $label: KRX is not desired while its row is owed. ${evidence()}", K !in rig.desired)
            assertEquals("B6_REAL_OWNER $label: no KRX subscribe goes out while its row is owed. ${evidence()}",
                before.krx, rig.krxSends.size)
            assertTrue("B6_REAL_OWNER $label: the user axis stays open through a capability loss. ${evidence()}",
                rig.snapshot.facts.userAllowed)
            assertEquals("B6_REAL_OWNER $label: the grant owner is kept through a capability loss. ${evidence()}",
                before.owner, rig.display.owner)
            assertTrue("B6_REAL_OWNER $label: the GENERAL use is still admitted through a capability loss. ${evidence()}",
                rig.world.uses.admits(before.use))
        }

        /** The capability came back on the grant that was kept: what a hide followed by a show gives without a restart coordinator (S6 D03). */
        fun returnedOnTheKeptGrant(label: String, before: Mark, rate: Double) {
            assertTrue("B6_REAL_OWNER $label: the permit advanced. ${evidence()}", rig.snapshot.krxPermitSeq > before.permit)
            rig.world.ackAll()
            rig.world.advance(3_000)
            rig.world.ackAll()
            assertEquals("B6_REAL_OWNER $label: one KRX subscribe went out for the new permit, naming KRX alone. ${evidence()}",
                listOf(listOf(K)), rig.krxSends.drop(before.krx).map { it.first.topics })
            assertEquals("B6_REAL_OWNER $label: KRX is desired again. ${evidence()}", G + K, rig.desired)
            assertEquals("B6_REAL_OWNER $label: the grant owner is the one kept. ${evidence()}", before.owner, rig.display.owner)
            assertEquals("B6_REAL_OWNER $label: the socket is the one kept. ${evidence()}", before.wires, rig.world.wires.size)
            assertEquals("B6_REAL_OWNER $label: no GENERAL subscribe was repeated. ${evidence()}", before.general, generalSubscribes())
            assertTrue("B6_REAL_OWNER $label: the GENERAL use is still admitted. ${evidence()}", rig.world.uses.admits(before.use))
            rig.acceptKrx(rate)
            assertTrue("B6_REAL_OWNER $label: the KRX quote is back. ${evidence()}", krxShown() && shows(rate))
        }

        /** The premium came back as a new grant on its own socket: what a withdrawal followed by an approval gives (S6 D10, D11). */
        fun returnedOnANewGrant(label: String, before: Mark, rate: Double) {
            pump("$label: a new grant is published") { rig.display.owner.let { it != null && it != before.owner } }
            assertEquals("B6_REAL_OWNER $label: the new grant is the live account's. ${evidence()}",
                rig.world.identity, rig.display.owner?.identity)
            pump("$label: the new grant opened its own socket") { rig.world.wires.size > before.wires }
            rig.world.open()
            rig.world.ackAll()
            assertTrue("B6_REAL_OWNER $label: KRX is desired again. ${evidence()}", K in rig.desired)
            rig.acceptKrx(rate)
            assertTrue("B6_REAL_OWNER $label: the KRX quote is back. ${evidence()}", krxShown() && shows(rate))
        }
    }

    private fun composed(sub: String, body: suspend Composition.() -> Unit) = runTest {
        val composition = Composition(this, sub)
        try {
            composition.body()
        } finally {
            composition.close()
        }
    }

    /** Every destination of [axis] completed for the row at [index], in the order given. */
    private fun completed(index: Int, raw: String, axis: PurgeScope, vararg destinations: KeepDestination) =
        destinations.map { Ask(index, raw, axis, it, PurgeResult.Completed) }

    /** The server hides KRX and shows it again; then it withdraws the premium and grants it again. */
    @Test fun B6_REAL_OWNER_bothAxesAreSavedThroughTheLiveSessionWhileTheCoordinatorWaitsAtTheStore() = composed("axes") {
        live()
        val shown = mark()

        // The server hides KRX: a capability loss the coordinator journals itself.
        val asksBeforeCapability = source.calls.size
        val hidden = parts.store.load()
        val capability = settle("CAPABILITY", { !rig.snapshot.facts.capabilityAllowed },
            whileOwed = { capabilityAloneIsClosed("CAPABILITY", shown) }) { rig.world.publish(false) }
        // The rotation journals the namespace with its cause; the control settlement of the seal adds its own row for
        // the same namespace. Both are worked in the one pass, each destination once for each row, the runtime last.
        val retiredKrx = "${hidden.ownerUid}||${hidden.krxCapabilityEpoch}|CAPABILITY"
        assertEquals("B6_REAL_OWNER CAPABILITY: one pass, every destination completed for each row, the runtime last. ${evidence()}",
            listOf("$retiredKrx|CAPABILITY_REVOKE", "$retiredKrx|UNKNOWN").flatMapIndexed { index, raw ->
                completed(index, raw, PurgeScope.CAPABILITY, KeepDestination.GRAPH_RECORDER, KeepDestination.GRAPH_V2_KRX,
                    KeepDestination.RUNTIME)
            }, capability)
        assertEquals("B6_REAL_OWNER CAPABILITY: one pass. ${evidence()}", listOf<PurgeResult>(PurgeResult.Completed), passes)
        assertEquals("premise: a capability row asks no cutover", emptyList<String>(), cutovers)
        // The coordinator asks again itself once the removal is saved. The server still hides KRX, so nothing opens.
        pump("CAPABILITY: the coordinator's own question was asked") { source.calls.size >= asksBeforeCapability + 2 }
        assertTrue("premise: that question bypasses the premium cache", source.calls.last().freshPremium)
        rig.world.advance(1_000)
        assertFalse("B6_REAL_OWNER CAPABILITY stays closed until an approval that started after the removal grants it. ${evidence()}",
            rig.snapshot.facts.capabilityAllowed)
        capabilityAloneIsClosed("CAPABILITY after the save", shown)
        rig.world.publish(true)
        pump("CAPABILITY: the fresh approval reopened the axis") {
            rig.snapshot.facts.userAllowed && rig.snapshot.facts.capabilityAllowed
        }
        returnedOnTheKeptGrant("CAPABILITY", shown, 1888.0)

        // The server withdraws the premium: a loss of both axes. The rotation journals both in one row; the control
        // settlement adds one row for each seal.
        val granted = mark()
        val withdrawn = parts.store.load()
        val user = settle("USER", { !rig.snapshot.facts.userAllowed && !rig.snapshot.facts.capabilityAllowed }) { rig.withdraw() }
        val capabilityDestinations = arrayOf(KeepDestination.GRAPH_RECORDER, KeepDestination.GRAPH_V2_KRX, KeepDestination.RUNTIME)
        val userDestinations = arrayOf(KeepDestination.GRAPH_RECORDER, KeepDestination.GRAPH_V2_GENERAL,
            KeepDestination.GRAPH_V2_KRX, KeepDestination.TOPIC_LAST_KNOWN, KeepDestination.RUNTIME)
        val both = "${withdrawn.ownerUid}|${withdrawn.userAccessEpoch}|${withdrawn.krxCapabilityEpoch}|CAPABILITY,USER|PREMIUM_REVOKE"
        val userSeal = "${withdrawn.ownerUid}|${withdrawn.userAccessEpoch}||USER|UNKNOWN"
        val capabilitySeal = "${withdrawn.ownerUid}||${withdrawn.krxCapabilityEpoch}|CAPABILITY|UNKNOWN"
        assertEquals("B6_REAL_OWNER USER: one pass, every destination of each row's axes completed, the runtime last of each. " +
            evidence(),
            completed(0, both, PurgeScope.CAPABILITY, *capabilityDestinations) + completed(0, both, PurgeScope.USER, *userDestinations) +
                completed(1, userSeal, PurgeScope.USER, *userDestinations) +
                completed(2, capabilitySeal, PurgeScope.CAPABILITY, *capabilityDestinations),
            user)
        val targets = listOf("datastore:fxi_cache#rates", "datastore:fxi_cache#last_bank", "datastore:fxi_graph_preferences",
            "file:graph_cache")
        assertEquals("B6_REAL_OWNER USER: the four cutover targets were asked for each row that covers the user axis. ${evidence()}",
            targets + targets, cutovers)
        assertEquals("B6_REAL_OWNER USER: one more pass. ${evidence()}",
            listOf<PurgeResult>(PurgeResult.Completed, PurgeResult.Completed), passes)
        assertFalse("B6_REAL_OWNER USER stays closed until a fresh approval. ${evidence()}", rig.snapshot.facts.userAllowed)
        assertFalse("B6_REAL_OWNER USER: no KRX quote is shown until a fresh approval. ${evidence()}", krxShown())
        source.next = { EntitlementsOutcome.StableActive(true) }
        rig.pac.refresh(RefreshIntent.FORCE_PREMIUM)
        pump("USER: the fresh approval reopened both axes") {
            rig.snapshot.facts.userAllowed && rig.snapshot.facts.capabilityAllowed
        }
        returnedOnANewGrant("USER", granted, 1999.0)
        assertTrue("B6_REAL_OWNER nothing is owed at the end. ${evidence()}", parts.store.load().pendingPurges.isEmpty())
    }

    /** The caller asks for KRX again in the instant the server hid it (the order of S6 D03, D04 and D08). */
    @Test fun B6_REAL_OWNER_aQuestionAskedWithTheLossIsNotStartedAndTheCoordinatorAsksAfterTheSave() = composed("same-instant") {
        live()
        val shown = mark()
        var fetchesAtLoss = -1
        var queriesAtLoss = -1
        var again: Deferred<Unit>? = null
        settle("SAME-INSTANT", { !rig.snapshot.facts.capabilityAllowed }, whileOwed = {
            capabilityAloneIsClosed("SAME-INSTANT", shown)
            assertEquals("B6_REAL_OWNER SAME-INSTANT: the question asked with the loss is not started while the row is owed. ${evidence()}",
                fetchesAtLoss, source.calls.size)
        }) {
            rig.world.publish(false)
            fetchesAtLoss = source.calls.size
            queriesAtLoss = rig.queries.size
            // The server shows KRX again at once and the caller asks at once.
            again = background { rig.world.publish(true) }
        }
        pump("SAME-INSTANT: the axis reopened") { rig.snapshot.facts.userAllowed && rig.snapshot.facts.capabilityAllowed }
        assertTrue("premise: the caller's question returned. ${evidence()}", checkNotNull(again).isCompleted)
        val started = rig.queries.drop(queriesAtLoss)
        assertEquals("B6_REAL_OWNER SAME-INSTANT: the one question after the loss is the coordinator's own. ${evidence()}",
            listOf(QueryOrigin.SCHEDULED to RefreshIntent.FORCE_PREMIUM), started.map { it.origin to it.intent })
        assertTrue("B6_REAL_OWNER SAME-INSTANT: it started after the removal was saved. ${evidence()}",
            started.single().order > floors.last())
        returnedOnTheKeptGrant("SAME-INSTANT", shown, 1888.0)
        assertTrue("B6_REAL_OWNER SAME-INSTANT nothing is owed at the end. ${evidence()}", parts.store.load().pendingPurges.isEmpty())
    }

    /**
     * A question was out before the loss. The removal is not saved while it is out; its `true` answer brings nothing
     * back; and the axis reopens only on the answer to a question that started after the removal was saved.
     */
    @Test fun B6_REAL_OWNER_aQuestionAskedBeforeTheLossHoldsTheSettlementAndItsAnswerBringsNothingBack() = composed("early-answer") {
        live()
        val shown = mark()
        val fetches = source.calls.size
        val early = CompletableDeferred<EntitlementsOutcome>().also { source.gates += it }
        val asking = background { rig.pac.refresh(RefreshIntent.FORCE_ENTITLEMENTS) }
        assertTrue("premise: the early question is out and unanswered. ${evidence()}",
            source.calls.size == fetches + 1 && !asking.isCompleted)

        val own = CompletableDeferred<EntitlementsOutcome>()
        settle("EARLY", { !rig.snapshot.facts.capabilityAllowed }, whileOwed = {
            capabilityAloneIsClosed("EARLY with the early answer taken", shown)
            assertEquals("B6_REAL_OWNER EARLY: the early answer started no question. ${evidence()}", fetches + 2, source.calls.size)
            // The coordinator's own question after the save waits for its answer here.
            source.gates += own
        }) {
            // The server hides KRX in its answer to a second question, while the early one is still out.
            source.next = { EntitlementsOutcome.StableActive(false) }
            val losing = background { rig.pac.refresh(RefreshIntent.FORCE_PREMIUM) }
            pump("EARLY: the hiding answer was taken") { losing.isCompleted }
            assertTrue("premise: the loss came from its own question, and the early one is still out. ${evidence()}",
                source.calls.size == fetches + 2 && !asking.isCompleted && !rig.snapshot.facts.capabilityAllowed)
            val owed = parts.store.load().pendingPurges
            assertTrue("premise: the loss is journalled. ${evidence()}", owed.isNotEmpty())
            // Longer than the settlement's retry delay, several times over.
            rig.world.advance(10_000)
            assertTrue("B6_REAL_OWNER EARLY: no settlement pass runs while a question from before the loss is out. ${evidence()}",
                passes.isEmpty() && asked.isEmpty())
            assertEquals("B6_REAL_OWNER EARLY: the row stays owed while that question is out. ${evidence()}",
                owed, parts.store.load().pendingPurges)
            capabilityAloneIsClosed("EARLY while the early question is out", shown)
            assertFalse("B6_REAL_OWNER EARLY: no KRX quote is shown while the early question is out. ${evidence()}", krxShown())

            early.complete(EntitlementsOutcome.StableActive(true))
            pump("EARLY: the early answer was taken") { asking.isCompleted }
            assertFalse("B6_REAL_OWNER EARLY: the answer to a question from before the loss opens nothing. ${evidence()}",
                rig.snapshot.facts.capabilityAllowed)
        }
        pump("EARLY: the coordinator's own question is out") { source.calls.size == fetches + 3 }
        rig.world.advance(3_000)
        assertFalse("B6_REAL_OWNER EARLY stays closed until the question that started after the removal is answered. ${evidence()}",
            rig.snapshot.facts.capabilityAllowed)
        capabilityAloneIsClosed("EARLY after the save", shown)
        assertFalse("B6_REAL_OWNER EARLY: no KRX quote is shown before that answer. ${evidence()}", krxShown())

        own.complete(EntitlementsOutcome.StableActive(true))
        pump("EARLY: the fresh approval reopened the axis") { rig.snapshot.facts.userAllowed && rig.snapshot.facts.capabilityAllowed }
        returnedOnTheKeptGrant("EARLY", shown, 1888.0)
        assertTrue("B6_REAL_OWNER EARLY nothing is owed at the end. ${evidence()}", parts.store.load().pendingPurges.isEmpty())
    }

    /** The server refuses KRX on the socket; the coordinator asks the server once the removal is saved, and the server shows KRX. */
    @Test fun B6_REAL_OWNER_aKrxRefusalOnTheSocketIsSettledBeforeTheServerIsAsked() = composed("wire-refusal") {
        live(leaseSeconds = 181)
        val fetches = source.calls.size
        var refused: Mark? = null
        var answer: CompletableDeferred<EntitlementsOutcome>? = null
        settle("WIRE", { !rig.snapshot.facts.capabilityAllowed }, whileOwed = {
            capabilityAloneIsClosed("WIRE", checkNotNull(refused))
            assertEquals("B6_REAL_OWNER WIRE: the server is not asked while the row is owed. ${evidence()}", fetches, source.calls.size)
        }) {
            answer = rig.awaiting()
            refused = mark()
        }
        pump("WIRE: the coordinator's question is out") { source.calls.size == fetches + 1 }
        assertFalse("B6_REAL_OWNER WIRE stays closed until the server answers. ${evidence()}", rig.snapshot.facts.capabilityAllowed)
        checkNotNull(answer).complete(EntitlementsOutcome.StableActive(true))
        pump("WIRE: the server's answer reopened the axis") { rig.snapshot.facts.userAllowed && rig.snapshot.facts.capabilityAllowed }
        returnedOnTheKeptGrant("WIRE", checkNotNull(refused), 1888.0)
        assertTrue("B6_REAL_OWNER WIRE nothing is owed at the end. ${evidence()}", parts.store.load().pendingPurges.isEmpty())
    }

    /** Another account signs in while the first one's row is owed; the first one's late acknowledgement and quote arrive then. */
    @Test fun B6_REAL_OWNER_anAccountSignedInWhileARowIsOwedGetsNothingOfTheFirst() = composed("uid-change") {
        live(leaseSeconds = 181)
        rig.world.until("UID: a sent KRX renewal still awaits its ACK", 1_500) {
            rig.krxSends.any { it.first.requestId == rig.observation.connection()?.pendingRequestId }
        }
        val shown = mark()
        val firstWire = rig.world.wire
        val pending = checkNotNull(rig.observation.connection()?.pendingRequestId)
        val firstRequest = rig.krxSends.single { it.first.requestId == pending }.first

        // The first account loses KRX, and its settlement is held.
        val gate = hold()
        rig.world.publish(false)
        pump("UID: the first account's settlement reached its first confirmation") { gate.entered.isCompleted }
        val fetches = source.calls.size
        capabilityAloneIsClosed("UID", shown)

        // The second account signs in. What is late of the first arrives before the session and the coordinator are told.
        rig.world.changeLiveUidOnly("user-b")
        val second = rig.world.identity
        rig.world.ackOn(firstWire, firstRequest)
        assertFalse("B6_REAL_OWNER UID: the late ACK did not activate the first account's renewal. ${evidence()}",
            rig.observation.connection()?.capture?.tuple?.requestId == firstRequest.requestId)
        firstWire.deliver(S64HeadWorld.krxFrame(1999.0))
        rig.world.drain()
        assertFalse("B6_REAL_OWNER UID: the first account's late quote is not shown. ${evidence()}", krxShown() || shows(1999.0))
        rig.world.deliverIdentity()
        val told = background { rig.pac.onIdentityChanged(second).applied() }
        assertFalse("B6_REAL_OWNER UID: nothing of the first account is shown to the second while the row is owed. ${evidence()}",
            krxShown() || shows(1999.0) || rig.display.owner?.identity == second)
        assertEquals("B6_REAL_OWNER UID: no question is started while the row is owed. ${evidence()}", fetches, source.calls.size)

        // The server approves the second account. The settlement is released.
        source.next = { EntitlementsOutcome.StableActive(true) }
        release(gate)
        pump("UID: the coordinator took the second account") { told.isCompleted }
        pump("UID: the second account was approved") {
            rig.snapshot.facts.userAllowed && rig.snapshot.facts.capabilityAllowed && rig.display.owner?.identity == second
        }
        val record = parts.store.load()
        assertEquals("B6_REAL_OWNER UID: the access file is the second account's. ${evidence()}", second.uid, record.ownerUid)
        assertTrue("B6_REAL_OWNER UID: the removal of the first account's rows is saved. ${evidence()} pending=${record.pendingPurges}",
            record.pendingPurges.isEmpty())
        assertTrue("B6_REAL_OWNER UID: the approval started after the last removal was saved. ${evidence()}",
            rig.queries.last().order > floors.last())
        returnedOnANewGrant("UID", shown, 2777.0)
        assertFalse("B6_REAL_OWNER UID: the first account's quote never reached the second. ${evidence()}", shows(1999.0))
        assertTrue("B6_REAL_OWNER UID nothing is owed at the end. ${evidence()}", parts.store.load().pendingPurges.isEmpty())
    }
}
