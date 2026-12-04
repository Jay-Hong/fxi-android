package com.jay.fxi.data.graph

import com.jay.fxi.data.entitlements.PendingPurge
import com.jay.fxi.data.entitlements.PurgeNamespace
import com.jay.fxi.data.entitlements.PurgeResult
import com.jay.fxi.data.entitlements.TopicAccessSnapshot
import com.jay.fxi.data.entitlements.PurgeScope
import com.jay.fxi.data.entitlements.purge.*
import com.jay.fxi.data.remote.*
import com.jay.fxi.data.remote.S6KrxCleanupRig.Companion.field
import com.jay.fxi.data.remote.S6KrxCleanupRig.Companion.setField
import com.jay.fxi.data.local.SettlementFiles
import com.jay.fxi.data.local.TopicLastKnownStore
import com.jay.fxi.domain.model.GraphPeriod
import com.jay.fxi.ui.premium.graph.GraphV2ScreenStateHolder
import com.jay.fxi.ui.premium.graph.GraphRuntimeRetirementPort
import java.io.File
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.test.*
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
internal class DerivedHereRuntimeHandoffContractTest : SettlementFiles() {
    private fun publishScreens(retirement: GraphRuntimeRetirement, holders: List<GraphV2ScreenStateHolder>,
        selects: (GraphDataScope) -> Boolean): List<GraphV2ScreenStateHolder> {
        if (retirement == GraphRuntimeRetirement.LIVE_SCOPE_SELECTED) return emptyList()
        return holders.map { holder ->
            holder.retireScopes(selects)
            holder
        }
    }

    @Test fun H01_userHandoff() = runTest {
        val g = S6KrxGraphRig(this, "H01")
        val physical = S6KrxGraphMemoryPurgeRig(g)
        val record = P3i1Record(File(folder.newFolder(), "access.preferences_pb"))
        try {
            val initialUserEpoch = "epoch-0"
            val nextUserEpoch = "$initialUserEpoch-next"
            val keep = settlementKeepFrom(record, PurgeScope.USER, checkNotNull(g.r.identity).uid, nextUserEpoch, "C")
            g.start()
            val oldFence = checkNotNull(g.owner)
            val old = g.dataScope
            val selects: (GraphDataScope) -> Boolean = { it == old }
            assertEquals(initialUserEpoch, old.userAccessEpoch)
            assertEquals(keep.currentOwnerUid, old.uid)
            val ns = PurgeNamespace(old.uid, nextUserEpoch, null,
                PendingPurge(old.uid, old.userAccessEpoch, null, setOf(PurgeScope.USER)))
            val request = PurgeRequest(physical.memoryTarget, PurgeScope.USER, PurgeCause.IDENTITY_SWITCH, ns)
            g.adopt()
            val input = g.general()
            val coordinator = g.readyCoordinator()
            physical.primeSpentBudget(coordinator)
            val holders = List(2) { g.holder(coordinator, g.gate, { g.owner }, g.recorder, "usd") }
            val session = g.session.cleanup.session
            g.session.target = TopicGraphSink { input ->
                if (input is TopicGraphInput.Observations) TopicGraphOffer.FULL else TopicGraphOffer.ENQUEUED
            }
            g.r.generalTick(1666.0)
            assertNotNull(session.graphLoss.value)
            val before = holders.map { it.state.value }
            assertTrue(before.all { it.inlineToken != null })
            val refused = coordinator.retireScopes(selects)
            assertEquals(GraphRuntimeRetirement.LIVE_SCOPE_SELECTED, refused)
            assertTrue(publishScreens(refused, holders, selects).isEmpty())
            assertEquals(before, holders.map { it.state.value })

            // Releasing a request at a grant change preserves the same data scope's slots and budget.
            coordinator.onActivated(GraphKey("usd", GraphPeriod.ONE_DAY))
            coordinator.onRefreshRequested(force = true)
            runCurrent()
            val call = g.sent.last()
            assertEquals(GraphPeriod.ONE_DAY, call.key.period)
            assertFalse(call.response.isCompleted)
            g.owner = oldFence.copy(grant = TopicGrantToken(oldFence.grant.value + 1))
            coordinator.onContextChanged()
            runCurrent()
            val released = (field(coordinator, "pendingReleased") as Map<*, *>).values.filterNotNull()
            fun holdsCapture() = released.any { (field(it, "recoveryRequests") as List<*>).isNotEmpty() }
            assertTrue("released fetch retains its original recovery capture", holdsCapture())

            // Switch epochs and sweep in a single turn, before any ordinary screen reconciliation.
            g.owner = oldFence
            holders.forEach { it.onActivated(checkNotNull(g.r.display.owner)) }
            runCurrent()
            assertTrue(holders.all { it.state.value.inlineToken != null })
            assertEquals(TopicGraphOffer.ENQUEUED, g.sink.tryOffer(input))
            val completed = mutableSetOf<String>()
            val required = setOf("recorder", "released", "slots and budget", "screen 0", "screen 1", "loss", "USER end")
            withContext(g.dispatcher) {
                g.owner = oldFence.copy(userAccessEpoch = ns.currentUserAccessEpoch)
                val memory = physical.adapter(coordinator).purge(request)
                assertEquals(TargetOutcome.Removed, memory)
                completed += "recorder"
                assertTrue(physical.queued(g.sink).isEmpty())
                assertTrue(g.raw.series.keys.none { selects(it.scope) })
                assertTrue("recorder success leaves released ownership", holdsCapture())
                assertTrue("recorder success leaves protected slots", (field(coordinator, "protectedSlots") as Map<*, *>).isNotEmpty())
                assertTrue("recorder success leaves spent budget", physical.budgetImage(coordinator).isNotEmpty())
                assertNotNull(session.graphLoss.value)

                val runtime = GraphRuntimeRetirementPort(coordinator, { holders }, g.dispatcher)
                assertEquals("B6_H03_H04 graph runtime receipt", PurgeResult.Completed, runtime.retireOutside(keep) { true })
                assertTrue("B6_H03_H04 detached capture released", released.all { field(it, "capturedOwner") == null && (field(it, "recoveryRequests") as List<*>).isEmpty() })
                completed += "released"
                assertTrue((field(coordinator, "protectedSlots") as Map<*, *>).isEmpty())
                assertTrue(physical.budgetImage(coordinator).isEmpty())
                completed += "slots and budget"
                val repeat = coordinator.retireScopes(selects)
                assertEquals(GraphRuntimeRetirement.NOTHING_TO_REMOVE, repeat)
                holders.forEachIndexed { index, holder ->
                    assertNull("B6_H03_H04 retired token gone from screen $index", holder.state.value.inlineToken)
                    completed += "screen $index"
                }
            }
            assertEquals(setOf("loss", "USER end"), required - completed)
            assertNotNull("screen replies still leave the session outstanding", session.graphLoss.value)
            val cleanup = g.session.cleanup
            val beforeEnd = cleanup.cleanup.size
            cleanup.f.loss("uid")
            assertNotNull("the session observed a USER end", g.snapshot.lastUserEnd)
            assertTrue("this end cleaned the session", cleanup.cleanup.drop(beforeEnd).any {
                it.cause == KrxMemoryCause.USER_END && it.result == KrxMemoryCleanupResult.SESSION_MEMORY_CLEANED
            })
            cleanup.noKrx()
            completed += "USER end"
            assertEquals(setOf("loss"), required - completed)
            assertNotNull("the separate GENERAL loss survives the session USER cleanup", session.graphLoss.value)
            val loss = session.purgeGraphLossReceipt(selects, GraphLossRetirement(retiredScopes = setOf(old)))
            assertEquals(GraphLossReceipt.Removed, loss)
            assertNull(session.graphLoss.value)
            completed += "loss"
            assertEquals(required, completed)
        } finally {
            g.close()
            record.store.close()
        }
    }

    @Test fun B6_H03_H04_holderMountedDuringConfirmationIsVisited() = runTest {
        val g = S6KrxGraphRig(this, "B6_H03_H04 late mount")
        val record = P3i1Record(File(folder.newFolder(), "access.preferences_pb"))
        try {
            val nextUserEpoch = "epoch-0-next"
            val keep = settlementKeepFrom(record, PurgeScope.USER, checkNotNull(g.r.identity).uid, nextUserEpoch, "C")
            g.start()
            val oldFence = checkNotNull(g.owner)
            g.adopt()
            val coordinator = g.readyCoordinator()
            val (early, late, outsider) = List(3) { g.holder(coordinator, g.gate, { g.owner }, g.recorder, "usd") }
            listOf(early, late, outsider).forEach { it.onActivated(checkNotNull(g.r.display.owner)) }
            runCurrent()
            assertTrue("premise: every screen holds a token of the retired scope",
                listOf(early, late, outsider).all { it.state.value.inlineToken != null })
            val mounted = mutableListOf(early)
            val runtime = GraphRuntimeRetirementPort(coordinator, { mounted }, g.dispatcher)
            withContext(g.dispatcher) {
                g.owner = oldFence.copy(userAccessEpoch = nextUserEpoch)
                val answer = runtime.retireOutside(keep) {
                    mounted += late
                    true
                }
                assertNull("premise: the screen mounted before the confirmation is visited", early.state.value.inlineToken)
                assertNotNull("premise: a screen the port is not given keeps its token", outsider.state.value.inlineToken)
                assertTrue("B6_H03_H04 holder mounted during confirmation is visited before SAVED",
                    answer == PurgeResult.Completed && late.state.value.inlineToken == null)
            }
        } finally {
            g.close()
            record.store.close()
        }
    }

    @Test fun B6_H03_H04_capabilityLoopReceipt() = runTest {
        val rig = S6KrxGraphSessionRig(this, "B6_H03_H04 capability loop")
        val s = rig.cleanup.session
        val record = P3i1Record(File(folder.newFolder(), "access.preferences_pb"))
        try {
            // Prepare both file observations before the session schedules timers.
            val nextC = "new-C"
            val keep = settlementKeepFrom(record, PurgeScope.CAPABILITY, checkNotNull(rig.r.identity).uid, "epoch-0", nextC)
            val confirmed = P3i1Settle.confirmedRead(record.owner)
            rig.start()
            rig.target = TopicGraphSink { TopicGraphOffer.FULL }
            val batch = rig.ws()
            rig.r.generalTick(1666.0)
            val original = checkNotNull(batch.krxGraphStamp)
            val owner = original.scope.owner
            val before = checkNotNull(s.graphLoss.value)
            assertTrue("B6_H03_H04 positive original loss", original in before.krxLost.values.flatten())
            val beforeDisplay = s.display.value
            assertTrue("B6_H03_H04 positive original display", KRX_MEMORY_KEY in beforeDisplay.rates.quotes)
            val general = beforeDisplay.rates.quotes - KRX_MEMORY_KEY
            assertTrue("B6_H03_H04 positive GENERAL display", general.isNotEmpty())
            val recordFence = checkNotNull(rig.r.snapshot.facts.recordFence)
            assertEquals(keep.currentOwnerUid, owner.identity.uid)
            assertEquals(keep.currentUserAccessEpoch, owner.userAccessEpoch)
            assertTrue(checkNotNull(recordFence.krxCapabilityEpoch) != nextC)
            val snapshot: () -> TopicAccessSnapshot = {
                val held = rig.r.snapshot
                held.copy(revision = held.revision + 10, facts = held.facts.copy(recordFence = recordFence.copy(krxCapabilityEpoch = nextC)))
            }
            setField(s, "krxMemorySnapshot", snapshot)
            val entered = CompletableDeferred<Unit>()
            val proceed = CompletableDeferred<Unit>()
            val disk = FileGraphV2DiskStore({ folder.newFolder() }, KrxBetaGraphData.codec, DefaultGraphV2AtomicFileIo(),
                StandardTestDispatcher(testScheduler))
            val lastKnown = TopicLastKnownStore(store("B6-loop"), { 0L }, 0L, backgroundScope)
            val port = DerivedHereSettlementKeepPort(disk, lastKnown, { SettlementOwner.ClosedAndAbsent },
                { SettlementOwner.Installed(s) }) {
                entered.complete(Unit)
                proceed.await()
                confirmed
            }
            val retired = backgroundScope.async(Dispatchers.Unconfined, start = CoroutineStart.UNDISPATCHED) {
                val result = port.retire(KeepDestination.RUNTIME, keep)
                Triple(result, s.display.value, s.graphLoss.value)
            }
            runCurrent()
            assertTrue("B6_H03_H04 confirmation reached on loop", entered.isCompleted)
            assertSame("B6_H03_H04 on-loop unpublished loss", before, s.graphLoss.value)
            assertSame("B6_H03_H04 on-loop unpublished display", beforeDisplay, s.display.value)
            assertFalse("B6_H03_H04 on-loop unpublished answer", retired.isCompleted)
            proceed.complete(Unit)
            runCurrent()
            val (result, display, loss) = retired.getCompleted()
            assertEquals("B6_H03_H04 current loop completed", PurgeResult.Completed, result)
            assertEquals("B6_H03_H04 at reply display already republished", general, display.rates.quotes)
            val remaining = checkNotNull(loss)
            assertTrue("B6_H03_H04 GENERAL loss survived a new revision", remaining.revision > before.revision && remaining.topics.isNotEmpty())
            assertFalse("B6_H03_H04 KRX original loss gone", original in remaining.krxLost.values.flatten())
            rig.cleanup.noKrx()
            val ledger = field(s, "graphLossLedger") as TopicGraphLossLedger
            val late = TopicGraphInput.Observations(Long.MAX_VALUE, batch.topic, batch.path, batch.attribution,
                batch.connectionGeneration, batch.candidates, original)
            assertFalse("B6_H03_H04 retired KRX original cannot re-enter the ledger", ledger.record(late, TopicGraphOffer.FULL, 0))
            s.stop()
            runCurrent()
            assertTrue("B6_H03_H04 NotHandled must defer", port.retire(KeepDestination.RUNTIME, keep) is PurgeResult.Deferred)
        } finally {
            rig.close()
            record.store.close()
        }
    }

    @Test fun B6_H03_H04_userLoopReceipt() = runTest {
        val rig = S6KrxGraphSessionRig(this, "B6_H03_H04 USER loop")
        val s = rig.cleanup.session
        val record = P3i1Record(File(folder.newFolder(), "access.preferences_pb"))
        try {
            val keep = settlementKeepFrom(record, PurgeScope.USER, checkNotNull(rig.r.identity).uid, "new-U", "C")
            rig.start()
            rig.target = TopicGraphSink { TopicGraphOffer.FULL }
            val original = rig.ws()
            rig.r.generalTick(1666.0)
            assertTrue("B6_H03_H04 USER positive KRX price", KRX_MEMORY_KEY in s.display.value.rates.quotes)
            assertTrue("B6_H03_H04 USER positive graph losses", checkNotNull(s.graphLoss.value).count > 0)
            val old = original.attribution.owner
            assertEquals(keep.currentOwnerUid, old.identity.uid)
            assertTrue(checkNotNull(old.userAccessEpoch) != keep.currentUserAccessEpoch)
            val atReply = backgroundScope.async(Dispatchers.Unconfined, start = CoroutineStart.UNDISPATCHED) {
                val result = s.retireOutside(keep) { true }
                Triple(result, s.graphLoss.value, s.display.value)
            }
            runCurrent()
            val (result, loss, display) = atReply.getCompleted()
            assertEquals("B6_H03_H04 USER loop retired", PurgeResult.Completed, result)
            assertNull("B6_H03_H04 USER graph losses gone at reply", loss)
            assertFalse("B6_H03_H04 USER display republished at reply", KRX_MEMORY_KEY in display.rates.quotes)
            rig.cleanup.noKrx()
        } finally {
            rig.close()
            record.store.close()
        }
    }

    @Test fun H02_sessionReceipt() = runTest {
        val rig = S6KrxGraphSessionRig(this, "H02")
        val s = rig.cleanup.session
        val none = GraphLossRetirement()
        try {
            assertEquals(GraphLossReceipt.NotHandled, s.purgeGraphLossReceipt({ true }, none))
            assertFalse(s.purgeGraphLoss({ true }, none))
            rig.start()
            val f = checkNotNull(rig.r.issuer.topicGrantResult().fence)
            val live = GraphDataScope(f.identity.uid, checkNotNull(f.userAccessEpoch))
            val absent = live.copy(userAccessEpoch = live.userAccessEpoch + "-ended")
            val boundary = GraphLossRetirement(retiredScopes = setOf(absent))
            val asked = mutableListOf<GraphDataScope>()
            assertEquals(GraphLossReceipt.CheckedEmpty, s.purgeGraphLossReceipt({ asked += it; it == absent }, boundary))
            assertEquals(listOf(absent), asked)
            assertFalse(s.purgeGraphLoss({ it == absent }, boundary))
            val ledger = field(s, "graphLossLedger") as TopicGraphLossLedger
            val ledgerState = checkNotNull(field(ledger, "state"))
            assertTrue(absent in (field(ledgerState, "retiredScopes") as Set<*>))
            assertNull(s.graphLoss.value)

            rig.target = TopicGraphSink { TopicGraphOffer.FULL }
            rig.ws()
            val held = checkNotNull(s.graphLoss.value)
            val rejected = runCatching { s.purgeGraphLossReceipt({ false }, boundary) }.exceptionOrNull()
            assertTrue(rejected is IllegalArgumentException)
            assertSame(held, s.graphLoss.value)
            // A floor below the active lifetime preserves it, then a higher floor removes it.
            val use = checkNotNull(rig.inputs.filterIsInstance<TopicGraphInput.Observations>().last().attribution.lifetime)
            val floor = GraphLossRetirement(endedUseFloors = mapOf(live to use.invalidations))
            assertEquals(GraphLossReceipt.CheckedEmpty, s.purgeGraphLossReceipt({ it == live }, floor))
            assertSame(held, s.graphLoss.value)
            val gone = GraphLossRetirement(endedUseFloors = mapOf(live to use.invalidations + 1))
            val atAnswer = backgroundScope.async(Dispatchers.Unconfined, start = CoroutineStart.UNDISPATCHED) {
                s.purgeGraphLossReceipt({ it == live }, gone) to s.graphLoss.value
            }
            runCurrent()
            assertEquals(GraphLossReceipt.Removed to null, atAnswer.getCompleted())

            s.stop()
            val behindStop = backgroundScope.async(start = CoroutineStart.UNDISPATCHED) {
                s.purgeGraphLossReceipt({ error("stopped loop selected a scope") }, boundary)
            }
            assertFalse(behindStop.isCompleted)
            runCurrent()
            assertEquals(GraphLossReceipt.NotHandled, behindStop.getCompleted())
            assertEquals(GraphLossReceipt.NotHandled, s.purgeGraphLossReceipt({ true }, none))
            assertFalse(s.purgeGraphLoss({ true }, none))
        } finally { rig.close() }

        val queued = S6KrxGraphSessionRig(this, "H02-queued")
        try {
            queued.start()
            val session = queued.cleanup.session
            queued.target = TopicGraphSink { TopicGraphOffer.FULL }
            val batch = queued.ws()
            val fence = batch.attribution.owner
            val owner = GraphDataScope(fence.identity.uid, checkNotNull(fence.userAccessEpoch))
            assertTrue(session.purgeGraphLoss({ it == owner }, GraphLossRetirement(retiredScopes = setOf(owner))))
            session.setOnline(false)
            val pending = backgroundScope.async(start = CoroutineStart.UNDISPATCHED) {
                session.purgeGraphLossReceipt({ error("undelivered request selected a scope") }, none)
            }
            val channel = field(session, "inputs") as Channel<*>
            assertFalse("actually queued", channel.isEmpty)
            assertFalse(pending.isCompleted)
            (field(session, "loop") as Job).cancel()
            runCurrent()
            assertEquals("queued then undelivered", GraphLossReceipt.NotHandled, pending.getCompleted())
        } finally { queued.close() }
    }
}
