package com.jay.fxi.data.remote

import com.jay.fxi.admission.DeletionGate
import com.jay.fxi.data.entitlements.DeletionSnapshot
import com.jay.fxi.data.entitlements.purge.SettlementGraphOwners
import com.jay.fxi.data.entitlements.purge.SettlementOwner
import com.jay.fxi.data.graph.GraphRuntimeAssembly
import com.jay.fxi.data.graph.ProcessGraphBuilder
import com.jay.fxi.ui.premium.graph.GraphRuntimeRetirementPort
import com.jay.fxi.ui.premium.graph.GraphV2ScreenStateHolder
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class TopicRuntimeOwnerSettlementLifetimeContractTest {
    @Test
    fun beforeStartBothOwnersAreUnconfirmed() = runTest {
        val h = C4OwnerHarness(this)
        try {
            assertSame("B6_LIFETIME graph before start is unconfirmed",
                SettlementOwner.Unconfirmed, read(h) { h.owner.settlementGraph() })
            assertSame("B6_LIFETIME session before start is unconfirmed",
                SettlementOwner.Unconfirmed, read(h) { h.owner.settlementSession() })
            assertTrue("B6_LIFETIME reads before start create no runtime", h.scopes.isEmpty())
        } finally {
            h.ownerMain.cancel()
        }
    }

    @Test
    fun withoutBuilderOnlyGraphIsClosedAndAbsent() = runTest {
        val h = C4OwnerHarness(this)
        try {
            h.owner.start()
            assertSame("B6_LIFETIME no builder closes graph creation",
                SettlementOwner.ClosedAndAbsent, read(h) { h.owner.settlementGraph() })
            val session = read(h) { h.owner.settlementSession() }
            assertTrue("B6_LIFETIME runtime without builder supplies its session", session is SettlementOwner.Installed)
            assertEquals("B6_LIFETIME runtime keeps the same session", session, read(h) { h.owner.settlementSession() })
            assertEquals("B6_LIFETIME settlement reads do not start another runtime", 1, h.scopes.size)
        } finally {
            h.ownerMain.cancel()
            h.settle()
        }
    }

    @Test
    fun assembledGraphWaitsForGateThenSuppliesOneInstalledOwner() = runTest {
        val fixture = GraphFixture(this)
        val h = fixture.harness
        val previousGate = DeletionGate.process
        val gate = DeletionGate.install()
        try {
            h.owner.start()
            h.settle()
            val assembly = checkNotNull(fixture.assembly) { "B6_LIFETIME fixture assembled before the gate opens" }
            assertNull("B6_LIFETIME waiting graph has no published host", h.owner.graphHost.value)
            assertEquals("B6_LIFETIME assembled graph waiting on gate is unconfirmed",
                Result.success(SettlementOwner.Unconfirmed), read(h) { runCatching { h.owner.settlementGraph() } })

            gate.restored(DeletionSnapshot.Empty)
            h.settle()
            val installed = read(h) { h.owner.settlementGraph() }
            assertTrue("B6_LIFETIME graph is installed after the gate opens", installed is SettlementOwner.Installed)
            val owners = (installed as SettlementOwner.Installed).owner
            assertSame("B6_LIFETIME graph belongs to the installed assembly", assembly, owners.assembly)
            val again = read(h) { h.owner.settlementGraph() } as SettlementOwner.Installed
            assertSame("B6_LIFETIME same assembly returns the same graph owners", owners, again.owner)
            assertSame("B6_LIFETIME graph retirement uses owner Main", h.main, owners.serialDispatcher)

            val host = checkNotNull(h.owner.graphHost.value)
            val mount = onMain(h) { host.open() }
            val enumerate = holderSupplier(owners)
            onMain(h) {
                val mounted = host.retirementHolders()
                assertFalse("B6_LIFETIME fixture has mounted holders", mounted.isEmpty())
                assertEquals("B6_LIFETIME holder enumeration matches the published host", mounted, enumerate().toList())
                mount.close()
                assertTrue("B6_LIFETIME fixture has only retiring holders", host.holders().isEmpty())
                assertEquals("B6_LIFETIME holder enumeration includes retiring holders", mounted, enumerate().toList())
            }
            assertTrue("B6_LIFETIME holder enumeration follows completed closes", onMain(h) { enumerate().isEmpty() })
        } finally {
            try {
                fixture.close(this)
            } finally {
                // The production gate is process-global. Restore the previous value for the other owner tests.
                DeletionGate::class.java.getDeclaredField("process").apply { isAccessible = true }.set(null, previousGate)
            }
        }
    }

    @Test
    fun graphGiveUpKeepsLifetimeUnconfirmed() = runTest {
        val failure = IllegalStateException("fixture host install failed")
        val fixture = GraphFixture(this, hostFailure = failure)
        val h = fixture.harness
        try {
            h.owner.start()
            h.settle()
            assertEquals("B6_LIFETIME fixture reached graph give-up", listOf(failure), fixture.reports)
            assertSame("B6_LIFETIME graph after give-up is unconfirmed",
                SettlementOwner.Unconfirmed, read(h) { h.owner.settlementGraph() })
            assertTrue("B6_LIFETIME graph give-up retains the created session",
                read(h) { h.owner.settlementSession() } is SettlementOwner.Installed)
        } finally {
            fixture.close(this)
        }
    }

    @Test
    fun graphBuildFailureClosesGraphLifetime() = runTest {
        val failure = IllegalStateException("fixture graph build failed")
        val reports = mutableListOf<Throwable>()
        val h = C4OwnerHarness(this, graphBuilder = ProcessGraphBuilder { _, _, _, _ -> throw failure },
            reportGraph = { reports += it })
        try {
            h.owner.start()
            assertEquals("B6_LIFETIME fixture graph build failed and was reported", listOf<Throwable>(failure), reports)
            assertSame("B6_LIFETIME graph that built nothing is closed and absent",
                SettlementOwner.ClosedAndAbsent, read(h) { h.owner.settlementGraph() })
            assertTrue("B6_LIFETIME topic goes on after a graph build failure",
                read(h) { h.owner.settlementSession() } is SettlementOwner.Installed)
        } finally {
            h.ownerMain.cancel()
            h.settle()
        }
    }

    @Test
    fun topicFailureAfterAssemblyKeepsGraphUnconfirmed() = runTest {
        val fixture = GraphFixture(this, failFirstCreate = true)
        val h = fixture.harness
        try {
            assertThrows("B6_LIFETIME fixture runtime creation fails after assembly", IllegalStateException::class.java) { h.owner.start() }
            checkNotNull(fixture.assembly) { "B6_LIFETIME fixture assembled before the runtime failed" }
            assertSame("B6_LIFETIME assembled graph given up for a topic failure is unconfirmed",
                SettlementOwner.Unconfirmed, read(h) { h.owner.settlementGraph() })
        } finally {
            h.ownerMain.cancel()
            h.settle()
        }
    }

    @Test
    fun runtimeCreationFailureKeepsSessionUnconfirmed() = runTest {
        val h = C4OwnerHarness(this, failFirstCreate = true)
        try {
            assertThrows("B6_LIFETIME fixture runtime creation fails", IllegalStateException::class.java) { h.owner.start() }
            assertEquals("B6_LIFETIME session without a runtime is unconfirmed",
                Result.success(SettlementOwner.Unconfirmed), read(h) { runCatching { h.owner.settlementSession() } })
        } finally {
            h.ownerMain.cancel()
            h.settle()
        }
    }

    @Test
    fun topicInstallFailureAfterCreationStillSuppliesSession() = runTest {
        val h = C4OwnerHarness(this, failFenceObserve = true)
        try {
            assertThrows("B6_LIFETIME fixture topic installation fails", IllegalStateException::class.java) { h.owner.start() }
            assertTrue("B6_LIFETIME a created runtime supplies its session after topic install failure",
                read(h) { h.owner.settlementSession() } is SettlementOwner.Installed)
        } finally {
            h.ownerMain.cancel()
            h.settle()
        }
    }

    /** Calls from the test dispatcher and pumps the rig's separate Main until it answers. */
    private suspend fun <T> TestScope.read(h: C4OwnerHarness, action: suspend () -> T): T {
        val answer = async(start = CoroutineStart.UNDISPATCHED) { action() }
        assertFalse("B6_LIFETIME off-Main read waits for owner Main", answer.isCompleted)
        h.settle()
        assertTrue("B6_LIFETIME settlement read answers on owner Main", answer.isCompleted)
        return answer.await()
    }

    private suspend fun <T> TestScope.onMain(h: C4OwnerHarness, action: suspend () -> T): T =
        read(h) { withContext(h.main) { action() } }

    @Suppress("UNCHECKED_CAST")
    private fun holderSupplier(owners: SettlementGraphOwners): () -> Collection<GraphV2ScreenStateHolder> =
        GraphRuntimeRetirementPort::class.java.getDeclaredField("holders").apply { isAccessible = true }
            .get(owners.runtime) as () -> Collection<GraphV2ScreenStateHolder>

    /** Reuses the other owner test's private real-assembly fixture without editing that test. */
    private inner class GraphFixture(test: TestScope, hostFailure: Throwable? = null, failFirstCreate: Boolean = false) {
        private val rig = TopicRuntimeOwnerGraphContractTest::class.java.declaredClasses.single { it.simpleName == "GraphRig" }
            .declaredConstructors.single { it.parameterCount == 4 }.apply { isAccessible = true }
            .newInstance(test, null, { "seed-1" }, null)

        private fun field(name: String) = rig.javaClass.getDeclaredField(name).apply { isAccessible = true }

        val reports = mutableListOf<Throwable>()
        val harness = C4OwnerHarness(
            test,
            failFirstCreate = failFirstCreate,
            graphBuilder = field("builder").get(rig) as ProcessGraphBuilder,
            reportGraph = { reports += it },
            newGraphHost = if (hostFailure == null) null else { _, _, _ -> throw hostFailure }
        ).also { field("h").set(rig, it) }

        val assembly: GraphRuntimeAssembly? get() = field("assembly").get(rig) as GraphRuntimeAssembly?

        suspend fun close(test: TestScope) {
            try {
                val graph = assembly ?: return
                test.onMain(harness) { graph.close() }
            } finally {
                harness.ownerMain.cancel()
                harness.settle()
            }
        }
    }
}
