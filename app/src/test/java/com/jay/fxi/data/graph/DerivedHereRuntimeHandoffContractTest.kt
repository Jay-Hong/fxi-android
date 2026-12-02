package com.jay.fxi.data.graph

import com.jay.fxi.data.entitlements.PendingPurge
import com.jay.fxi.data.entitlements.PurgeNamespace
import com.jay.fxi.data.entitlements.PurgeScope
import com.jay.fxi.data.entitlements.purge.*
import com.jay.fxi.data.remote.*
import com.jay.fxi.data.remote.S6KrxCleanupRig.Companion.field
import com.jay.fxi.domain.model.GraphPeriod
import com.jay.fxi.ui.premium.graph.GraphV2ScreenStateHolder
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.test.*
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
internal class DerivedHereRuntimeHandoffContractTest {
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
        try {
            g.start()
            val oldFence = checkNotNull(g.owner)
            val old = g.dataScope
            val selects: (GraphDataScope) -> Boolean = { it == old }
            val ns = PurgeNamespace(old.uid, old.userAccessEpoch + "-next", null,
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

                assertEquals(GraphRuntimeRetirement.REMOVED, coordinator.retireScopes(selects))
                assertTrue(released.all { field(it, "capturedOwner") == null && (field(it, "recoveryRequests") as List<*>).isEmpty() })
                completed += "released"
                assertTrue((field(coordinator, "protectedSlots") as Map<*, *>).isEmpty())
                assertTrue(physical.budgetImage(coordinator).isEmpty())
                completed += "slots and budget"
                val repeat = coordinator.retireScopes(selects)
                assertEquals(GraphRuntimeRetirement.NOTHING_TO_REMOVE, repeat)
                assertTrue(holders.all { it.state.value.inlineToken != null })
                val published = publishScreens(repeat, holders, selects)
                assertEquals("each mounted holder republishes once", holders, published)
                published.forEachIndexed { index, holder ->
                    assertNull("retired token gone from screen $index", holder.state.value.inlineToken)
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
        } finally { g.close() }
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
