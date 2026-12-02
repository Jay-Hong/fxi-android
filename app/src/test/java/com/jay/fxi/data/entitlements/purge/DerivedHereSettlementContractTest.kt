package com.jay.fxi.data.entitlements.purge

import com.jay.fxi.data.entitlements.*
import com.jay.fxi.data.entitlements.control.SealSourceTripwire
import com.jay.fxi.data.graph.*
import com.jay.fxi.data.local.SettlementFiles
import com.jay.fxi.data.local.TopicLastKnownOwner
import com.jay.fxi.data.local.TopicLastKnownStore
import com.jay.fxi.data.remote.S6KrxCleanupRig.Companion.setField
import com.jay.fxi.data.remote.TopicSessionFence
import com.jay.fxi.data.remote.TopicGraphOffer
import com.jay.fxi.data.remote.TopicGrantOrigin
import com.jay.fxi.domain.model.GraphPeriod
import com.jay.fxi.domain.model.TopicQuote
import com.jay.fxi.domain.model.TopicRates
import java.io.File
import java.io.IOException
import kotlinx.coroutines.*
import kotlinx.coroutines.test.*
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
internal class DerivedHereSettlementContractTest : SettlementFiles() {
    private val user = PurgeScope.USER
    private val cap = PurgeScope.CAPABILITY
    private val topicId = "datastore:fxi_topic_last_known"
    private val generalId = "file:graph_v2_general"
    private val krxId = "file:graph_v2_krx"
    private val recorderId = "memory:graph_recorder"
    private val ids get() = setOf(topicId, generalId, krxId, recorderId)
    private val open = GraphV2IoAdmission { true }

    private fun ns(uid: String = "owner", old: String = "old", keep: String = "live", keepK: String = "liveK") =
        PurgeNamespace(uid, keep, keepK, PendingPurge(uid, old, "oldK", setOf(user, cap)))

    private suspend fun Map<String, PurgeTargetAdapter>.runTarget(id: String, axis: PurgeScope, namespace: PurgeNamespace) =
        getValue(id).purge(PurgeRequest(checkNotNull(PurgeManifest.byId(id)), axis, cause, namespace))

    private fun components(uid: String, epoch: String, capability: String) =
        KrxBetaGraphData.components(KrxBetaGraphData.serverTab(),
            GraphV2GeneralKey(uid, epoch, "usd", GraphPeriod.THREE_MONTHS.code), capability)

    private fun GraphV2DiskStore.reserve(c: GraphV2DiskComponents) =
        (reserveWrite(c) as GraphV2WriteReservation.Reserved).ticket

    private inner class Fixture(val test: TestScope, val row: String) {
        val graph = S6KrxGraphRig(test, row)
        val root = folder.newFolder()
        val topicData = store(row)
        val topic = TopicLastKnownStore(topicData, { 0L }, 60_000L, test.backgroundScope)
        var failComponent: String? = null
        val ioFailure = IOException("enumeration")
        private val io = object : GraphV2AtomicFileIo by DefaultGraphV2AtomicFileIo() {
            override fun enumerateFiles(root: File): List<File> {
                if (root.parentFile.name == failComponent) throw ioFailure
                return DefaultGraphV2AtomicFileIo().enumerateFiles(root)
            }
        }
        fun newDisk() = FileGraphV2DiskStore({ root }, KrxBetaGraphData.codec, io, graph.dispatcher)
        val disk = newDisk()
        val assembly by lazy { graph.assembly() }
        fun register(writer: GraphV2DiskStore = disk) = derivedHereAdapters(topic, writer, assembly, graph.dispatcher)
    }

    private fun fixture(row: String, block: suspend Fixture.() -> Unit) = runTest {
        val f = Fixture(this, row)
        try { f.block() } finally { f.graph.close() }
    }

    @Test fun D01_registration() = fixture("D01") {
        graph.start()
        val old = graph.dataScope
        val namespace = ns(old.uid, old.userAccessEpoch)
        val ticket = disk.reserve(components(old.uid, old.userAccessEpoch, "oldK"))
        val rates = TopicRates().merge(listOf(TopicQuote("kb", "usd-krw", 1400.0, KrxBetaGraphData.NOON)))
        topic.offer(TopicLastKnownOwner(old.uid, old.userAccessEpoch), rates)
        val input = graph.general()
        assertEquals(TopicGraphOffer.ENQUEUED, assembly.sink.tryOffer(input))
        assembly.fences.setAccess(false, null, TopicGrantOrigin.NewContext)
        val targets = register()
        assertEquals(ids, targets.keys)
        assertTrue("only the pending writer holds the seed", topicData.values().isEmpty())
        assertEquals(listOf(input), S6KrxGraphMemoryPurgeRig(graph).queued(assembly.sink))
        assertFalse(root.walk().any { it.isFile })
        val topicRequest = PurgeRequest(checkNotNull(PurgeManifest.byId(topicId)), user, cause, namespace)
        for (bad in listOf(topicRequest.copy(target = checkNotNull(PurgeManifest.byId(recorderId))),
                topicRequest.copy(scope = cap), topicRequest.copy(namespace = namespace.copy(ownerUid = "other")),
                topicRequest.copy(namespace = namespace.copy(currentUserAccessEpoch = old.userAccessEpoch)),
                topicRequest.copy(namespace = namespace.copy(pending = namespace.pending.copy(scopes = setOf(cap)))))) {
            assertTrue(targets.getValue(topicId).purge(bad) is TargetOutcome.Failed)
        }
        assertEquals("original topic pending write", TargetOutcome.Removed, targets.runTarget(topicId, user, namespace))
        assertEquals("original writer reservation", TargetOutcome.Removed, targets.runTarget(generalId, user, namespace))
        assertEquals("separate component of the original reservation", TargetOutcome.Removed, targets.runTarget(krxId, user, namespace))
        assertFalse(disk.withdrawKrx(ticket))
        assertTrue(disk.write(ticket, open).general is GraphV2ComponentWriteOutcome.Skipped)
        assertEquals(TargetOutcome.Removed, targets.runTarget(recorderId, user, namespace))
        assertTrue(S6KrxGraphMemoryPurgeRig(graph).queued(assembly.sink).isEmpty())
        for (id in ids) assertEquals(id, TargetOutcome.NothingToRemove, targets.runTarget(id, user, namespace))
    }

    @Test fun D02_axisSelection() = fixture("D02") {
        graph.r.approve()
        val record = checkNotNull(graph.snapshot.facts.recordFence)
        val uid = checkNotNull(record.ownerUid)
        val liveU = checkNotNull(record.userAccessEpoch)
        val liveK = checkNotNull(record.krxCapabilityEpoch)
        val namespace = ns(uid, keep = liveU, keepK = liveK)
        val tuples = listOf(components(uid, "old", "oldK"), components(uid, liveU, "oldK"),
            components(uid, liveU, liveK), components("other", "old", "oldK"))
        for (c in tuples) {
            val report = disk.write(disk.reserve(c), open)
            assertEquals(GraphV2ComponentWriteOutcome.Replaced, report.general)
            assertEquals(GraphV2ComponentWriteOutcome.Replaced, report.krx)
        }
        fun present() = tuples.map { KrxBetaGraphData.krxPath(root, checkNotNull(it.krx).key).isFile }
        val targets = register()
        assertTrue(targets.runTarget(krxId, cap, namespace.copy(currentUserAccessEpoch = null)) is TargetOutcome.Failed)
        assertTrue(targets.runTarget(krxId, cap, namespace.copy(currentKrxCapabilityEpoch = null)) is TargetOutcome.Failed)
        assertEquals(TargetOutcome.NothingToRemove, targets.runTarget(recorderId, cap, namespace.copy(currentUserAccessEpoch = null)))
        assertEquals(listOf(true, true, true, true), present())
        val calls = mutableListOf<Pair<String, PurgeScope>>()
        val adapters = targets.mapValues { (id, target) -> PurgeTargetAdapter {
            calls += id to it.scope
            target.purge(it)
        } }
        val purger = ManifestScopePurger(adapters, PurgeManifest.TARGETS.filter { it.id in ids })
        assertEquals(PurgeResult.Completed, purger.purgeUserScope(namespace))
        assertEquals(listOf(false, true, true, true), present())
        assertEquals(listOf(false, true, true, true), tuples.map { KrxBetaGraphData.generalPath(root, it.general.key).isFile })
        calls.clear()
        assertEquals(PurgeResult.Completed, purger.purgeCapabilityScope(namespace))
        assertEquals(listOf(false, false, true, true), present())
        assertEquals(listOf(false, true, true, true), tuples.map { KrxBetaGraphData.generalPath(root, it.general.key).isFile })
        assertEquals(listOf(recorderId to cap, krxId to cap), calls)
    }

    @Test fun D03_independentResults() = fixture("D03") {
        val targets = register()
        val namespace = ns()
        disk.reserve(components("owner", "old", "oldK"))
        assertFalse(root.walk().any { it.isFile })
        for (id in listOf(generalId, krxId)) {
            assertEquals("reservation alone: $id", TargetOutcome.Removed, targets.runTarget(id, user, namespace))
            assertEquals(TargetOutcome.NothingToRemove, targets.runTarget(id, user, namespace))
        }
        for ((failed, directory) in listOf(krxId to "krx", generalId to "general")) {
            val epoch = "past-$directory"
            disk.reserve(components("owner", epoch, "pastK"))
            failComponent = directory
            val results = listOf(generalId, krxId).associateWith { targets.runTarget(it, user, namespace) }
            val good = if (failed == krxId) generalId else krxId
            assertEquals(good, TargetOutcome.Removed, results[good])
            assertTrue(failed, results[failed] is TargetOutcome.Failed)
            assertSame(failed, ioFailure, (results[failed] as TargetOutcome.Failed).cause)
        }
        failComponent = null
        assertTrue(ManifestScopePurger(targets).purgeUserScope(namespace) is PurgeResult.Deferred)
    }

    @Test fun D04_cancellation() = fixture("D04") {
        val inner = CancellationException("child store")
        val fault = IOException("storage")
        var operation: suspend () -> TargetOutcome = { throw inner }
        val writer = object : GraphV2DiskStore by disk {
            override suspend fun purge(component: GraphV2DiskComponent, scope: PurgeScope, namespace: PurgeNamespace) = operation()
        }
        val targets = register(writer)
        val activeAnswer = runCatching { targets.runTarget(generalId, user, ns()) }.getOrNull()
        assertTrue("active caller receives a target failure", activeAnswer is TargetOutcome.Failed)
        assertSame(inner, (activeAnswer as TargetOutcome.Failed).cause)
        assertTrue(currentCoroutineContext().isActive)

        val owner = currentCoroutineContext()
        var entered = 0
        operation = { entered++; TargetOutcome.Removed }
        var refused: Throwable? = null
        val beforeCall = CancellationException("before store")
        CoroutineScope(owner).launch(start = CoroutineStart.UNDISPATCHED) {
            currentCoroutineContext().cancel(beforeCall)
            refused = runCatching { targets.runTarget(generalId, user, ns()) }.exceptionOrNull()
        }.join()
        assertSame(beforeCall, refused)
        assertEquals("cancelled before entry", 0, entered)

        val record = P3i1Record(File(folder.root, "cancel.preferences_pb"))
        val raw = "owner|old||USER|SIGN_OUT"
        try {
            PurgeSettlementContractTest.seed(record, "owner", "live", "liveK", raw)
            for (exit in listOf("normal", "failed", "throw", "cancel")) {
                val cancellation = CancellationException("caller $exit")
                operation = {
                    currentCoroutineContext().cancel(cancellation)
                    when (exit) {
                        "normal" -> TargetOutcome.Removed
                        "failed" -> TargetOutcome.Failed("failure", fault)
                        "throw" -> throw fault
                        else -> throw inner
                    }
                }
                var saves = 0
                var observed: Throwable? = null
                CoroutineScope(owner).launch(start = CoroutineStart.UNDISPATCHED) {
                    try {
                        P3i1Settle.once(record.owner, P3i1Settle.manifest(targets, listOf(checkNotNull(PurgeManifest.byId(generalId)))),
                            beforeApply = { saves++ })
                    } catch (failure: Throwable) { observed = failure }
                }.join()
                assertSame("caller cancellation wins at $exit", cancellation, observed)
                assertEquals(0, saves)
                assertEquals(raw, PurgeSettlementContractTest.journal(record))
            }
        } finally { record.store.close() }

        val brokenFence: () -> TopicSessionFence? = { throw fault }
        val brokenSnapshot: () -> TopicAccessSnapshot = { throw fault }
        setField(assembly.recorder, "currentAccessFence", brokenFence)
        setField(assembly.recorder, "accessSnapshot", brokenSnapshot)
        withContext(graph.dispatcher) {
            for (axis in listOf(user, cap)) {
                val failed = targets.runTarget(recorderId, axis, ns()) as TargetOutcome.Failed
                // Coroutine stack-trace recovery (assertions on) may rethrow a copy whose cause chain holds the original.
                assertTrue("recorder $axis carries the original failure",
                    generateSequence(failed.cause) { it.cause }.any { it === fault })
            }
        }
    }

    private data class Observation(
        val source: PurgeControlSnapshotRead,
        val index: Int,
        val raw: String,
        val cause: PurgeCause,
        val axis: PurgeScope,
        val target: String,
        val outcome: TargetOutcome
    )

    @Test fun D05_axisAttribution() = fixture("D05") {
        graph.r.approve()
        val fence = checkNotNull(graph.snapshot.facts.recordFence)
        val uid = checkNotNull(fence.ownerUid)
        val raw = "$uid|old|oldK|CAPABILITY,USER|SIGN_OUT"
        val lines = listOf(raw, raw, raw.replace("SIGN_OUT", "IDENTITY_SWITCH"))
        val record = P3i1Record(File(folder.root, "attribution.preferences_pb"))
        try {
            PurgeSettlementContractTest.seed(record, uid, fence.userAccessEpoch, fence.krxCapabilityEpoch, lines.joinToString("\n"))
            val read = P3i1Settle.confirmedRead(record.owner)
            val separate = P3i1Settle.confirmedRead(record.owner)
            val work = PurgeSettlementEngine.work(read)
            assertEquals(lines, work.map { it.raw })
            val observations = mutableListOf<Observation>()
            for (badAxis in listOf(cap, user)) {
                observations.clear()
                val writer = object : GraphV2DiskStore by disk {
                    override suspend fun purge(component: GraphV2DiskComponent, scope: PurgeScope, namespace: PurgeNamespace) =
                        if (component == GraphV2DiskComponent.KRX && scope == badAxis) TargetOutcome.Failed("disk", ioFailure)
                        else disk.purge(component, scope, namespace)
                }
                val targets = register(writer)
                for (line in work) {
                    assertNull(line.hold)
                    val ns = checkNotNull(line.namespace)
                    val adapters = targets.mapValues { (id, adapter) -> PurgeTargetAdapter { request ->
                        adapter.purge(request).also { result ->
                            observations += Observation(read, line.index, line.raw, request.cause, request.scope, id, result)
                        }
                    } }
                    val purger = ManifestScopePurger(adapters, PurgeManifest.TARGETS.filter { it.id in ids },
                        causeOf = { checkNotNull(line.cause) })
                    val userResult = purger.purgeUserScope(ns)
                    val capResult = purger.purgeCapabilityScope(ns)
                    val axes = listOf(
                        PurgeSettlementEngine.AxisResult(read, line.index, line.raw, user, userResult),
                        PurgeSettlementEngine.AxisResult(read, line.index, line.raw, cap, capResult)
                    )
                    val trace = observations.filter { it.index == line.index }
                    assertEquals(6, trace.size)
                    assertEquals(ids, trace.filter { it.axis == user }.map { it.target }.toSet())
                    assertEquals(setOf(krxId, recorderId), trace.filter { it.axis == cap }.map { it.target }.toSet())
                    val expectedCause = if (line.index == 2) PurgeCause.IDENTITY_SWITCH else PurgeCause.SIGN_OUT
                    assertTrue(trace.all { it.source === read && it.raw == lines[line.index] && it.cause == expectedCause })
                    assertEquals(listOf(badAxis to krxId), trace.filter { it.outcome is TargetOutcome.Failed }.map { it.axis to it.target })
                    assertEquals(2, axes.size)
                    assertEquals(PurgeSettlementEngine.Plan.NothingToSave, PurgeSettlementEngine.plan(read, axes))
                    assertTrue(axes.single { it.axis == badAxis }.result is PurgeResult.Failed)
                    assertEquals(PurgeResult.Completed, axes.single { it.axis != badAxis }.result)
                    val successful = axes.map { it.copy(result = PurgeResult.Completed) }
                    assertEquals(listOf(line.index), (PurgeSettlementEngine.plan(read, successful) as PurgeSettlementEngine.Plan.Remove).indices)
                    val otherOccurrence = successful.last().copy(index = (line.index + 1) % lines.size)
                    for (mixed in listOf(otherOccurrence, successful.last().copy(source = separate))) {
                        assertEquals(PurgeSettlementEngine.Plan.NothingToSave, PurgeSettlementEngine.plan(read, listOf(successful.first(), mixed)))
                    }
                }
                assertEquals(lines.joinToString("\n"), PurgeSettlementContractTest.journal(record))
            }
        } finally { record.store.close() }
    }

    @Test fun D06_dormancy() {
        val root = SealSourceTripwire.sourceRoot(File(checkNotNull(System.getProperty("user.dir"))), System.getProperty("fxi.seal.sourceRoot"))
        val all = SealSourceTripwire.read(root)
        val base = "main/java/com/jay/fxi/"
        val registry = base + "data/entitlements/purge/DerivedHereAdapters.kt"
        val session = base + "data/remote/TopicSessionCoordinator.kt"
        val text = all.getValue(registry)
        val declaration = "internal fun derivedHereAdapters("
        assertTrue(declaration in text)
        val wrapper = ").mapValues { (id, adapter) ->\n    PurgeTargetAdapter { request ->"
        val delegate = "else -> adapter.purge(request)"
        assertTrue("registration creates a deferred adapter", wrapper in text)
        assertTrue("the adapter body delegates purge", delegate in text.substringAfter(wrapper))
        assertEquals(1, Regex(Regex.escape(delegate)).findAll(text).count())
        val withoutDelegate = text.replaceFirst(delegate, "")
        val operation = Regex(
            """\b(?:purge\w*|start|runBlocking|launch|async)\s*(?:\(|\{)|::\s*(?:purge\w*|start)\b"""
        )
        assertFalse("registration has no other purge or startup operation", operation.containsMatchIn(withoutDelegate))
        val module = all.getValue(base + "di/EntitlementsModule.kt").replace(Regex("""\s+"""), " ")
        assertTrue("provideUserScopePurger(purger: UnimplementedScopePurger): UserScopePurger = purger" in module)
        assertTrue("provideCapabilityScopePurger( purger: UnimplementedScopePurger ): CapabilityScopePurger = purger" in module)
        val placeholder = all.getValue(base + "data/entitlements/ScopePurger.kt")
        assertEquals(2, Regex("""PurgeResult\.Deferred\(DEFERRED_REASON\)""").findAll(placeholder).count())
        val name = Regex("""\bderivedHereAdapters\b""")
        val probe = "import com.jay.fxi.data.entitlements.purge.derivedHereAdapters as buildTargets\nval ref = ::buildTargets"
        assertTrue("alias import must be detected", name.containsMatchIn(probe))
        assertEquals("no production registry reference", emptySet<String>(), all.filter { (path, source) ->
            name.containsMatchIn(if (path == registry) source.replaceFirst(declaration, "") else source)
        }.keys)
        val receipt = Regex("""\bpurgeGraphLossReceipt\b""")
        val sessionText = all.getValue(session)
        val detailed = "internal suspend fun purgeGraphLossReceipt("
        val delegation = "purgeGraphLossReceipt(selects, retirement) == GraphLossReceipt.Removed"
        assertTrue(detailed in sessionText && delegation in sessionText)
        assertEquals(emptySet<String>(), all.filter { (path, source) ->
            receipt.containsMatchIn(if (path == session) source.replaceFirst(detailed, "").replaceFirst(delegation, "") else source)
        }.keys)
        for ((symbol, owner, count) in listOf(
                Triple("GraphV2PurgeAdapter", "data/graph/GraphV2DiskStore.kt", 4),
                Triple("TopicLastKnownPurgeAdapter", "data/entitlements/purge/TopicLastKnownPurgeAdapter.kt", 1),
                Triple("GraphRecorderPurgeAdapter", "data/entitlements/purge/GraphRecorderPurgeAdapter.kt", 2))) {
            val token = Regex("""\b$symbol\b""")
            assertEquals(mapOf(base + owner to 1, registry to count),
                all.mapValues { token.findAll(it.value).count() }.filterValues { it > 0 })
        }
        val diName = "(?:Provides|Binds|Inject|AssistedInject|Singleton|Module|InstallIn|EntryPoint)"
        val di = Regex("""(?m)@(?:[\w.]+\.)?$diName\b|^[ \t]*import[ \t]+[\w.]+\.$diName[ \t]+as\b""")
        assertFalse("registry has no DI annotation or annotation alias", di.containsMatchIn(text))
    }
}
