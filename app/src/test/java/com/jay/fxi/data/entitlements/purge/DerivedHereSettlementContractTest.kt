package com.jay.fxi.data.entitlements.purge

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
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
import com.jay.fxi.data.remote.TopicGraphInput
import com.jay.fxi.data.remote.TopicUseAttribution
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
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
        var leaveFiles = false
        var deletions = 0
        val ioFailure = IOException("enumeration")
        private val io = object : GraphV2AtomicFileIo by DefaultGraphV2AtomicFileIo() {
            override fun enumerateFiles(root: File): List<File> {
                if (root.parentFile.name == failComponent || root.name == failComponent) throw ioFailure
                return DefaultGraphV2AtomicFileIo().enumerateFiles(root)
            }

            override fun deleteIfExists(file: File): Boolean {
                deletions++
                return !leaveFiles && DefaultGraphV2AtomicFileIo().deleteIfExists(file)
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
        assertEquals(listOf(input), S6KrxGraphMemoryPurgeRig(graph).queued(assembly.sink))
        assertFalse(root.walk().any { it.isFile })
        val topicRequest = PurgeRequest(checkNotNull(PurgeManifest.byId(topicId)), user, cause, namespace)
        for (bad in listOf(topicRequest.copy(target = checkNotNull(PurgeManifest.byId(recorderId))),
                topicRequest.copy(scope = cap), topicRequest.copy(namespace = namespace.copy(ownerUid = "other")),
                topicRequest.copy(namespace = namespace.copy(currentUserAccessEpoch = old.userAccessEpoch)),
                topicRequest.copy(namespace = namespace.copy(pending = namespace.pending.copy(scopes = setOf(cap)))))) {
            assertTrue(targets.getValue(topicId).purge(bad) is TargetOutcome.Failed)
        }
        assertEquals("original writer reservation", TargetOutcome.Removed, targets.runTarget(generalId, user, namespace))
        assertEquals("separate component of the original reservation", TargetOutcome.Removed, targets.runTarget(krxId, user, namespace))
        assertFalse(disk.withdrawKrx(ticket))
        assertTrue(disk.write(ticket, open).general is GraphV2ComponentWriteOutcome.Skipped)
        assertEquals(TargetOutcome.Removed, targets.runTarget(recorderId, user, namespace))
        assertTrue(S6KrxGraphMemoryPurgeRig(graph).queued(assembly.sink).isEmpty())
        for (id in ids - topicId) assertEquals(id, TargetOutcome.NothingToRemove, targets.runTarget(id, user, namespace))

        assertTrue("only the pending writer holds the seed", topicData.values().isEmpty())
        assertEquals("original topic pending write", TargetOutcome.Removed, targets.runTarget(topicId, user, namespace))
        assertEquals(topicId, TargetOutcome.NothingToRemove, targets.runTarget(topicId, user, namespace))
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

    private fun keepFixture(row: String, body: suspend (Fixture, P3i1Record) -> Unit) = runTest {
        val r = Fixture(this, row)
        val record = P3i1Record(File(folder.newFolder(), "access.preferences_pb"))
        try {
            body(r, record)
        } finally {
            r.graph.close()
            record.store.close()
        }
    }

    private fun Fixture.keepPort(
        confirm: suspend () -> PurgeControlSnapshotRead?,
        graphOwner: suspend () -> SettlementOwner<SettlementGraphOwners> = { SettlementOwner.ClosedAndAbsent }
    ) = DerivedHereSettlementKeepPort(disk, topic, graphOwner, { SettlementOwner.ClosedAndAbsent }, confirm)

    private suspend fun Fixture.publish(c: GraphV2DiskComponents) {
        val result = disk.write(disk.reserve(c), open)
        assertEquals("$row positive GENERAL publish", GraphV2ComponentWriteOutcome.Replaced, result.general)
        assertEquals("$row positive KRX publish", GraphV2ComponentWriteOutcome.Replaced, result.krx)
    }

    @Test fun B6_KEEP_LIVE_diskUser() = keepFixture("B6_KEEP_LIVE USER") { r, record ->
        val live = components("owner", "live", "C")
        val old = components("owner", "old", "C")
        val other = components("other", "live", "C")
        for (c in listOf(live, old, other)) r.publish(c)
        val general = listOf(live, old, other).map { KrxBetaGraphData.generalPath(r.root, it.general.key) }
        val capability = listOf(live, old, other).map { KrxBetaGraphData.krxPath(r.root, checkNotNull(it.krx).key) }
        val staged = File(general[1].parentFile, ".graph-v2-staged.tmp").apply { writeText("prepared") }
        val images = listOf(general.first(), capability.first()).map { it.readBytes().toList() }
        PurgeSettlementContractTest.seed(record, "owner", "live", "C", "|||CAPABILITY,USER|SIGN_OUT")
        val source = P3i1Settle.confirmedRead(record.owner)
        val keeps = PurgeSettlementEngine.work(source).single().keepByAxis
        val keep = keeps.getValue(user)
        val port = r.keepPort({ P3i1Settle.confirmedRead(record.owner) })
        assertEquals("B6_KEEP_LIVE USER general reply", PurgeResult.Completed, port.retire(KeepDestination.GRAPH_V2_GENERAL, keep))
        assertEquals("B6_KEEP_LIVE USER capability file reply", PurgeResult.Completed, port.retire(KeepDestination.GRAPH_V2_KRX, keep))
        assertEquals("B6_KEEP_LIVE USER same UID old epoch and other UID", listOf(true, false, false), general.map { it.exists() })
        assertEquals("B6_KEEP_LIVE USER capability files by U", listOf(true, false, false), capability.map { it.exists() })
        assertFalse("B6_H03_H04 USER staging artifact retired", staged.exists())
        assertEquals("B6_KEEP_LIVE USER live bytes", images, listOf(general.first(), capability.first()).map { it.readBytes().toList() })
        assertEquals("B6_KEEP_LIVE USER already absent in C scope", PurgeResult.Completed,
            port.retire(KeepDestination.GRAPH_V2_KRX, keeps.getValue(cap)))
    }

    @Test fun B6_KEEP_LIVE_diskCapability() = keepFixture("B6_KEEP_LIVE C-only") { r, record ->
        val live = components("owner", "live", "C")
        val oldC = components("owner", "live", "old-C")
        val oldU = components("owner", "old-U", "C")
        val other = components("other", "live", "C")
        for (c in listOf(oldC, oldU, other, live)) r.publish(c)
        val general = listOf(live, oldU, other).associate { c ->
            KrxBetaGraphData.generalPath(r.root, c.general.key).let { it to it.readBytes().toList() }
        }
        val kept = KrxBetaGraphData.krxPath(r.root, checkNotNull(live.krx).key)
        val image = kept.readBytes().toList()
        val comparison = r.disk.reserve(oldC)
        assertTrue("B6_H03_H04 positive candidate can be withdrawn", r.disk.withdrawKrx(comparison))
        r.disk.cancelWrite(comparison)
        val late = r.disk.reserve(oldC)
        val keep = settlementKeepFrom(record, cap, "owner", "live", "C")
        val port = r.keepPort({ P3i1Settle.confirmedRead(record.owner) })
        val axis = SettlementAxisExecutor(port, { action -> action(P3i1Settle.confirmedRead(record.owner)) },
            { _, _ -> error("keep used a known path") }, { _, _, _ -> PurgeResult.Completed })
        assertEquals("B6_KEEP_LIVE C-only axis reply", PurgeResult.Completed,
            axis.execute(PurgeSettlementEngine.work(keep.source).single(), cap))
        assertEquals("B6_KEEP_LIVE C-only GENERAL bytes", general, general.keys.filter { it.isFile }.associateWith { it.readBytes().toList() })
        assertEquals("B6_KEEP_LIVE C-only live bytes", image, kept.readBytes().toList())
        for (c in listOf(oldC, oldU, other)) {
            assertFalse("B6_KEEP_LIVE C-only old tuple", KrxBetaGraphData.krxPath(r.root, checkNotNull(c.krx).key).exists())
        }
        assertFalse("B6_H03_H04 unpublished KRX reservation was still valid", r.disk.withdrawKrx(late))
        val report = r.disk.write(late, open)
        assertEquals("B6_KEEP_LIVE C-only GENERAL reservation was invalidated", GraphV2ComponentWriteOutcome.Replaced, report.general)
        assertTrue("B6_H03_H04 late KRX publish", report.krx is GraphV2ComponentWriteOutcome.Skipped)
    }

    @Test fun B6_KEEP_LIVE_emptyAndRemainder() = keepFixture("B6_KEEP_LIVE empty") { r, record ->
        val c = components("old", "U", "C")
        r.publish(c)
        val general = KrxBetaGraphData.generalPath(r.root, c.general.key)
        val keep = settlementKeepFrom(record, user, null, "new-U", "new-C")
        val port = r.keepPort({ P3i1Settle.confirmedRead(record.owner) })
        val destination = KeepDestination.GRAPH_V2_GENERAL
        assertEquals("B6_KEEP_LIVE empty result", PurgeResult.Completed, port.retire(destination, keep))
        assertTrue("B6_KEEP_LIVE empty must attempt deletion", r.deletions > 0)
        assertFalse("B6_KEEP_LIVE empty has no GENERAL keep", general.exists())
        assertEquals("B6_KEEP_LIVE empty KRX result", PurgeResult.Completed, port.retire(KeepDestination.GRAPH_V2_KRX, keep))
        assertFalse("B6_KEEP_LIVE empty has no KRX keep", r.root.walk().any { it.isFile })

        val next = components("another", "later", "C")
        r.publish(next)
        val nextFile = KrxBetaGraphData.generalPath(r.root, next.general.key)
        r.leaveFiles = true
        val deletedBefore = r.deletions
        val result = port.retire(destination, keep)
        assertEquals("B6_KEEP_LIVE remainder delete attempt", deletedBefore + 1, r.deletions)
        assertTrue("B6_KEEP_LIVE remainder must defer", result is PurgeResult.Deferred)
        assertTrue("B6_KEEP_LIVE remainder exists", nextFile.isFile)
        r.leaveFiles = false
        assertEquals("B6_KEEP_LIVE remainder retry", PurgeResult.Completed, port.retire(destination, keep))
        assertFalse("B6_KEEP_LIVE remainder gone", nextFile.exists())
        val unknown = File(nextFile.parentFile, "unknown.json").apply { writeText("unknown") }
        assertTrue("B6_KEEP_LIVE unclassified leaf", port.retire(destination, keep) is PurgeResult.Failed)
        assertTrue("B6_KEEP_LIVE unclassified leaf preserved", unknown.isFile)
        r.failComponent = "general"
        assertTrue("B6_KEEP_LIVE enumeration failure", port.retire(destination, keep) is PurgeResult.Failed)
        r.failComponent = null

        val capOnly = components("former", "former-U", "former-C")
        r.publish(capOnly)
        val capKeep = settlementKeepFrom(record, cap, null, "new-U", "new-C")
        val generalImage = KrxBetaGraphData.generalPath(r.root, capOnly.general.key).readBytes().toList()
        val capFile = KrxBetaGraphData.krxPath(r.root, checkNotNull(capOnly.krx).key)
        assertEquals("B6_KEEP_LIVE empty CAPABILITY reply", PurgeResult.Completed, port.retire(KeepDestination.GRAPH_V2_KRX, capKeep))
        assertFalse("B6_KEEP_LIVE empty CAPABILITY former file", capFile.exists())
        assertEquals("B6_KEEP_LIVE empty CAPABILITY GENERAL bytes", generalImage,
            KrxBetaGraphData.generalPath(r.root, capOnly.general.key).readBytes().toList())
    }

    @Test fun B6_KEEP_LIVE_changedPremise() = keepFixture("B6_KEEP_LIVE premise") { r, record ->
        val target = KeepDestination.GRAPH_V2_GENERAL
        val retired = components("old", "U", "C")
        r.publish(retired)
        val first = settlementKeepFrom(record, user, "new", "U", "C")
        val port = r.keepPort({ P3i1Settle.confirmedRead(record.owner) })
        assertEquals("B6_KEEP_LIVE premise positive", PurgeResult.Completed, port.retire(target, first))
        assertEquals("B6_KEEP_LIVE premise positive delete counter", 1, r.deletions)
        val next = components("next", "N", "C")
        r.publish(next)
        val nextFile = KrxBetaGraphData.generalPath(r.root, next.general.key)
        val image = nextFile.readBytes().toList()
        val entered = CompletableDeferred<Unit>()
        val resume = CompletableDeferred<Unit>()
        val gated = r.keepPort({
            entered.complete(Unit)
            resume.await()
            P3i1Settle.confirmedRead(record.owner)
        })
        coroutineScope {
            val answer = async { gated.retire(target, first) }
            entered.await()
            settlementKeepFrom(record, user, "next", "N", "C")
            resume.complete(Unit)
            assertTrue("B6_KEEP_LIVE changed premise deferred", answer.await() is PurgeResult.Deferred)
        }
        assertEquals("B6_KEEP_LIVE changed premise zero deletions", 1, r.deletions)
        assertEquals("B6_KEEP_LIVE changed premise bytes", image, nextFile.readBytes().toList())
    }

    @Test fun B6_KEEP_LIVE_topic() = keepFixture("B6_KEEP_LIVE topic") { r, record ->
        val live = TopicLastKnownOwner("owner", "live")
        val old = live.copy(userAccessEpoch = "old")
        val other = TopicLastKnownOwner("other", "live")
        val rates = TopicRates().merge(listOf(TopicQuote("kb", "usd-krw", 1400.0, KrxBetaGraphData.NOON)))
        val clock = TopicLastKnownStore(r.topicData, { 0L }, 0L, r.test.backgroundScope)
        for (owner in listOf(live, old, other)) clock.offer(owner, rates)
        val before = r.topicData.data.first { it.asMap().size == 3 }.asMap()
        val expected = before.filterKeys { it.name.startsWith("topic_last_known_6f776e6572_6c697665_") }
        assertEquals("B6_KEEP_LIVE topic positive live restore", rates, clock.restore(live))
        val keep = settlementKeepFrom(record, user, live.uid, live.userAccessEpoch, "C")
        val port = r.keepPort({ P3i1Settle.confirmedRead(record.owner) })
        val target = KeepDestination.TOPIC_LAST_KNOWN
        assertEquals("B6_KEEP_LIVE topic reply", PurgeResult.Completed, port.retire(target, keep))
        assertEquals("B6_KEEP_LIVE topic disk outside empty pending", expected, r.topicData.data.first().asMap())
        assertEquals("B6_KEEP_LIVE topic live value", rates, r.topic.restore(live))
        r.topic.offer(live, rates)
        val empty = settlementKeepFrom(record, user, null, "new-U", "new-C")
        assertEquals("B6_KEEP_LIVE topic empty reply", PurgeResult.Completed, port.retire(target, empty))
        val next = TopicLastKnownOwner("next", "new-U")
        r.topic.offer(next, rates)
        val pending = com.jay.fxi.data.remote.S6KrxCleanupRig.field(r.topic, "pending") as Map<*, *>
        val pendingBefore = pending.size
        assertEquals("B6_H03_H04 positive next owner offer", 1, pendingBefore)
        for (owner in listOf(live, old, other)) r.topic.offer(owner, rates)
        assertEquals("B6_H03_H04 late retired offers", pendingBefore, pending.size)
        assertTrue("B6_KEEP_LIVE topic empty disk", r.topicData.values().isEmpty())
    }

    @Test fun B6_H03_H04_lateTopicRestore() = keepFixture("B6_H03_H04 late topic restore") { r, record ->
        val old = TopicLastKnownOwner("old", "U")
        val rates = TopicRates().merge(listOf(TopicQuote("kb", "usd-krw", 1400.0, KrxBetaGraphData.NOON)))
        val writer = TopicLastKnownStore(r.topicData, { 0L }, 0L, r.test.backgroundScope)
        writer.offer(old, rates)
        r.topicData.data.first { it.asMap().isNotEmpty() }
        val entered = CompletableDeferred<Unit>()
        val proceed = CompletableDeferred<Unit>()
        var holdRead = false
        var reads = 0
        val pauseRestore = object : DataStore<Preferences> by r.topicData {
            override val data = flow {
                val held = r.topicData.data.first()
                reads++
                if (holdRead) {
                    holdRead = false
                    entered.complete(Unit)
                    proceed.await()
                }
                emit(held)
            }
        }
        val topic = TopicLastKnownStore(pauseRestore, { 0L }, 0L, r.test.backgroundScope)
        assertEquals("B6_H03_H04 positive stored restore", rates, topic.restore(old))
        assertEquals("B6_H03_H04 positive read counter", 1, reads)
        val empty = settlementKeepFrom(record, user, null, "new-U", "new-C")
        val port = DerivedHereSettlementKeepPort(r.disk, topic, { SettlementOwner.ClosedAndAbsent },
            { SettlementOwner.ClosedAndAbsent }) { P3i1Settle.confirmedRead(record.owner) }
        coroutineScope {
            holdRead = true
            val restore = async { topic.restore(old) }
            entered.await()
            assertEquals("B6_H03_H04 old disk read already captured", 2, reads)
            assertEquals("B6_H03_H04 empty keep with in-flight restore", PurgeResult.Completed,
                port.retire(KeepDestination.TOPIC_LAST_KNOWN, empty))
            proceed.complete(Unit)
            assertEquals("B6_H03_H04 in-flight retired restore rejected", TopicRates(), restore.await())
        }
    }

    @Test fun B6_KEEP_LIVE_userMemory() = keepFixture("B6_KEEP_LIVE USER memory") { r, record ->
        val g = r.graph
        // Read both access states before starting the timed rig.
        val live = settlementKeepFrom(record, user, checkNotNull(g.r.identity).uid, "epoch-0", "C")
        var confirmed = P3i1Settle.confirmedRead(record.owner)
        val empty = settlementKeepFrom(record, user, null, "new-U", "new-C")
        val emptyConfirmed = P3i1Settle.confirmedRead(record.owner)
        g.start()
        assertEquals(live.currentOwnerUid, g.dataScope.uid)
        assertEquals(live.currentUserAccessEpoch, g.dataScope.userAccessEpoch)
        val input = g.general()
        val a = r.assembly
        val before = withContext(g.dispatcher) {
            a.recorder.observe(input)
            a.recorder.state.value
        }
        assertEquals("B6_KEEP_LIVE USER memory positive recorder", g.dataScope, before.scope)
        val originals = S6KrxGraphMemoryPurgeRig(g)
        val owner = input.attribution.owner
        val oldU = owner.copy(userAccessEpoch = "old-U")
        val other = owner.copy(identity = owner.identity.copy(uid = "other"))
        fun reattribute(fence: TopicSessionFence) = TopicGraphInput.Observations(
            input.sequence, input.topic, input.path,
            TopicUseAttribution(input.attribution.sessionKey, fence, input.attribution.grantEpoch, input.attribution.lifetime),
            input.connectionGeneration, input.candidates
        )
        for (batch in listOf(input, reattribute(oldU), reattribute(other))) {
            assertEquals("B6_KEEP_LIVE USER memory positive queue entry", TopicGraphOffer.ENQUEUED, a.sink.tryOffer(batch))
        }
        assertEquals("B6_KEEP_LIVE USER memory positive queue count", 3, originals.queued(a.sink).size)
        val port = r.keepPort({ confirmed }) {
            SettlementOwner.Installed(SettlementGraphOwners(a, { emptyList() }, g.dispatcher))
        }
        assertEquals("B6_KEEP_LIVE USER memory reply", PurgeResult.Completed, port.retire(KeepDestination.GRAPH_RECORDER, live))
        assertSame("B6_KEEP_LIVE USER recorder value", before, a.recorder.state.value)
        assertEquals("B6_KEEP_LIVE USER queue value", listOf(input), originals.queued(a.sink))
        confirmed = emptyConfirmed
        assertTrue("B6_KEEP_LIVE empty while live remains deferred", port.retire(KeepDestination.GRAPH_RECORDER, empty) is PurgeResult.Deferred)
        a.fences.setAccess(false, null, TopicGrantOrigin.NewContext)
        assertEquals("B6_KEEP_LIVE empty memory reply", PurgeResult.Completed, port.retire(KeepDestination.GRAPH_RECORDER, empty))
        assertNull("B6_KEEP_LIVE empty recorder scope", a.recorder.state.value.scope)
        assertTrue("B6_KEEP_LIVE empty graph queue", originals.queued(a.sink).isEmpty())
    }

    @Test fun B6_KEEP_LIVE_capabilityMemory() = keepFixture("B6_KEEP_LIVE CAPABILITY memory") { r, record ->
        val g = r.graph
        val keep = settlementKeepFrom(record, cap, checkNotNull(g.r.identity).uid, "epoch-0", "epoch-1")
        val confirmed = P3i1Settle.confirmedRead(record.owner)
        g.start()
        assertEquals(keep.currentOwnerUid, g.dataScope.uid)
        assertEquals(keep.currentUserAccessEpoch, g.dataScope.userAccessEpoch)
        val input = g.adopt()
        val a = r.assembly
        val general = g.general()
        val inspector = S6KrxGraphMemoryPurgeRig(g)
        val original = checkNotNull(input.krxGraphStamp)
        assertEquals(keep.currentCapabilityEpoch, checkNotNull(original.scope.use.krxCapabilityEpoch))
        val old = original.copy(scope = original.scope.copy(
            use = original.scope.use.copy(krxCapabilityEpoch = "old-C"), acquiredRevision = original.scope.acquiredRevision - 1
        ))
        fun batch(stamp: KrxGraphStamp?) = TopicGraphInput.Observations(
            input.sequence, input.topic, input.path, input.attribution, input.connectionGeneration, input.candidates, stamp
        )
        val stale = batch(old)
        val oldUser = input.attribution.owner.copy(userAccessEpoch = "old-U")
        val oldUserStamp = original.copy(scope = original.scope.copy(
            owner = oldUser, acquiredRevision = original.scope.acquiredRevision - 1
        ))
        val staleUser = TopicGraphInput.Observations(input.sequence, input.topic, input.path,
            TopicUseAttribution(input.attribution.sessionKey, oldUser, input.attribution.grantEpoch, input.attribution.lifetime),
            input.connectionGeneration, input.candidates, oldUserStamp)
        for (offered in listOf(input, general, stale, staleUser)) {
            assertEquals("B6_KEEP_LIVE CAPABILITY memory positive queue entry", TopicGraphOffer.ENQUEUED, a.sink.tryOffer(offered))
        }
        assertEquals("B6_KEEP_LIVE CAPABILITY memory positive queue count", 4, inspector.queued(a.sink).size)
        val port = r.keepPort({ confirmed }) {
            SettlementOwner.Installed(SettlementGraphOwners(a, { emptyList() }, g.dispatcher))
        }
        assertEquals("B6_KEEP_LIVE CAPABILITY memory reply", PurgeResult.Completed, port.retire(KeepDestination.GRAPH_RECORDER, keep))
        assertEquals("B6_KEEP_LIVE CAPABILITY queue values", listOf(input, general), inspector.queued(a.sink))
        val unknown = batch(null)
        assertEquals("B6_H03_H04 unstamped original placed", TopicGraphOffer.ENQUEUED, a.sink.tryOffer(unknown))
        assertTrue("B6_H03_H04 unresolved original deferred", port.retire(KeepDestination.GRAPH_RECORDER, keep) is PurgeResult.Deferred)
        assertEquals("B6_H03_H04 unstamped original remains unresolved", listOf(input, general, unknown), inspector.queued(a.sink))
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

internal suspend fun settlementKeepFrom(
    record: P3i1Record,
    axis: PurgeScope,
    owner: String?,
    userEpoch: String,
    capabilityEpoch: String
): SettlementKeep {
    PurgeSettlementContractTest.seed(record, owner, userEpoch, capabilityEpoch, "|||${axis.name}|SIGN_OUT")
    val source = P3i1Settle.confirmedRead(record.owner)
    return PurgeSettlementEngine.work(source).single().keepByAxis.getValue(axis)
}
