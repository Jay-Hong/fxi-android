package com.jay.fxi.data.entitlements.purge

import androidx.datastore.preferences.core.stringPreferencesKey
import com.jay.fxi.admission.DeletionGate
import com.jay.fxi.data.auth.AuthIdentityFence
import com.jay.fxi.data.auth.DeletionAuthPort
import com.jay.fxi.data.auth.DeletionUiHost
import com.jay.fxi.data.auth.RecoveryProvider
import com.jay.fxi.data.auth.RecoverySignIn
import com.jay.fxi.data.auth.RestoredUser
import com.jay.fxi.data.auth.SdkOutcome
import com.jay.fxi.data.entitlements.*
import com.jay.fxi.data.entitlements.control.SealSourceTripwire
import com.jay.fxi.data.graph.GraphSelectionApplyResult
import com.jay.fxi.data.graph.GraphSeriesSelectionSession
import com.jay.fxi.data.local.*
import com.jay.fxi.domain.model.GraphSelectionChange
import com.jay.fxi.domain.model.GraphSeriesSelection
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.NoSuchFileException
import java.nio.file.attribute.BasicFileAttributes
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DeletionPreferencePurgeContractTest {
    @get:Rule val temp = TemporaryFolder()
    private val owner = AuthIdentityFence("A", 1)
    private val plan = DeletionRetirement(DeletionEpochs("u0", "c0"), DeletionEpochs("u1", "c1"))
    private val row = "A|u0|c0|USER,CAPABILITY|ACCOUNT_DELETION"
    private val graph = checkNotNull(PurgeManifest.byId(GraphSelectionPurgeAdapter.TARGET_ID))
    private val other = checkNotNull(PurgeManifest.byId("datastore:fxi_user_intent"))
    private val user = PurgeScope.USER
    private val cap = PurgeScope.CAPABILITY
    private val both = PurgeScope.entries.toSet()
    private val ns = PurgeNamespace("A", "u1", "c1", plan.obligation("A").pending)
    private val request = PurgeRequest(graph, user, PurgeCause.ACCOUNT_DELETION, ns)
    private val graphFile by lazy { IntentStoreHarness(File(temp.root, "selection.preferences_pb")) }
    private val accessFile by lazy { File(temp.root, "access.preferences_pb") }
    private var accessRecord: P3i1Record? = null
    private val accessOwner get() = checkNotNull(accessRecord)
    private val serial = Mutex()
    private fun newRecords() = DeletionRecordStore({ temp.root }, DeletionAdmissionStore())
    private var records = newRecords()
    private var source = DeletionAuthorizationSource(records)
    private lateinit var record: DeletionRecord

    @After fun close() = runBlocking {
        graphFile.close()
        accessRecord?.store?.close()
        Unit
    }

    private suspend fun seed(text: String?, epochs: DeletionEpochs = plan.after, uid: String = owner.uid) = serial.withLock {
        PurgeSettlementContractTest.seed(accessOwner, uid, epochs.user, epochs.capability, text)
    }

    private suspend fun observation(): RetirementObservation {
        val snapshot = P3i1Settle.confirmedRead(accessOwner.owner)
        val prefs = snapshot.control.original
        return RetirementObservation(prefs[DataStoreAccessEpochStore.OWNER_UID], DeletionEpochs(
            checkNotNull(prefs[DataStoreAccessEpochStore.USER_EPOCH]),
            checkNotNull(prefs[DataStoreAccessEpochStore.KRX_EPOCH])
        ), snapshot.journal)
    }

    private val access = DeletionPreferenceAccess { use -> serial.withLock { use(observation()) } }

    private suspend fun issue(
        raw: String = row, current: DeletionRecord = record, target: PurgeTarget = graph, axis: PurgeScope = user
    ) = serial.withLock {
        val observed = observation()
        source.issue(current, raw, axis, target.id) { observed }
    }

    private suspend fun reissue(): DeletionAuthorizationSource.Ticket? = serial.withLock {
        val observed = observation()
        val raw = observed.confirmedRow(record.ownerUid, checkNotNull(record.retirement)) ?: return@withLock null
        source.issue(record, raw, user, graph.id) { observed }
    }

    private suspend fun prepare(text: String = row) {
        accessRecord = P3i1Record(accessFile)
        seed(null, plan.before)
        records.read()
        val initial = checkNotNull(records.begin(owner))
        assertNull("requesting phase", issue(current = initial))
        val sent = checkNotNull(records.markSending(initial, owner))
        val deleted = checkNotNull(records.serverDeleted(sent, sent))
        val reserved = serial.withLock { checkNotNull(records.reserve(deleted, plan, observation())) }
        seed(text)
        record = serial.withLock { checkNotNull(records.confirmRotation(reserved, observation())) }
    }

    private suspend fun restart() {
        accessOwner.store.close()
        accessRecord = P3i1Record(accessFile)
        records = newRecords()
        record = (records.read() as DeletionSnapshot.Active).record
        source = DeletionAuthorizationSource(records)
    }

    private suspend fun journal() = PurgeSettlementContractTest.journal(accessOwner)

    private open inner class GraphWork(val opened: IntentStoreHarness.Opened) : DeletionPreferencePurge(graph.id) {
        override suspend fun closeAndDrain(request: PurgeRequest) = Unit
        override suspend fun remove(request: PurgeRequest, authorization: DeletionAuthorization) =
            GraphSelectionPurgeAdapter(opened.store) { authorization }.purge(request)

        override suspend fun isAbsent(uid: String): Boolean {
            // A file that was never created is a confirmed absence; anything else at the path that is not a file is not.
            val attributes = try {
                Files.readAttributes(graphFile.file.toPath(), BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
            } catch (missing: NoSuchFileException) {
                return true
            }
            if (!attributes.isRegularFile) throw IOException("Graph selection path is not a regular file")
            // Decode every reserved key, including the tail after a match. Inspect the actual file under writer exclusion.
            val names = PurgeSettlementContractTest.disk(graphFile.file).asMap().keys.map { it.name }
            val owners = names.filter(GraphSelectionPreferencesCodec::isGraphNamespace)
                .map { GraphSelectionPreferencesCodec.keyFromName(it).uid }
            return uid !in owners
        }
    }

    private open class Probe(id: String) : DeletionPreferencePurge(id) {
        val applied = mutableListOf<Pair<PurgeRequest, DeletionAuthorization>>()
        var absent = false
        override suspend fun closeAndDrain(request: PurgeRequest) = Unit
        override suspend fun isAbsent(uid: String) = absent
        override suspend fun remove(request: PurgeRequest, authorization: DeletionAuthorization): TargetOutcome {
            applied += request to authorization
            absent = true
            return TargetOutcome.Removed
        }
    }

    private suspend fun runTarget(
        work: DeletionPreferencePurge, ticket: DeletionAuthorizationSource.Ticket?, req: PurgeRequest = request,
        raw: String = row, locked: DeletionPreferenceAccess = access
    ) = work.executePreferencePurge(source, ticket, raw, req, locked)

    private fun selection(id: String) = GraphSeriesSelection(setOf(id), setOf(id))
    private fun key(uid: String, tab: String = "usd", audience: GraphSelectionAudience = GraphSelectionAudience.PREMIUM) =
        GraphSelectionKey(uid, audience, tab)

    private suspend fun IntentStoreHarness.Opened.write(key: GraphSelectionKey) {
        assertEquals(GraphSelectionWriteResult.Committed, store.writeGraphSelection(key, selection(key.tab)))
    }

    @Test fun A01() = runBlocking {
        val ids = listOf(graph.id, other.id, "datastore:fxi_free_graph", "datastore:fxi_free_tab")
        val targets = ids.map { checkNotNull(PurgeManifest.byId(it)) }
        assertEquals(ids.toSet(), PurgeManifest.TARGETS.filter {
            it.classification == PurgeClassification.ACCOUNT_DELETION_ONLY
        }.map { it.id }.toSet())
        val covered = DeletionAuthorization("A", "fixture", true)
        for (target in targets) for (axis in both) for (cause in PurgeCause.entries) {
            for (auth in listOf(covered, null)) {
                val label = "A01 ${target.id} $axis $cause auth=${auth != null}"
                val original = mutableListOf("original")
                var calls = 0
                val purger = ManifestScopePurger(mapOf(target.id to PurgeTargetAdapter {
                    calls++
                    original.clear()
                    TargetOutcome.Removed
                }), listOf(target), { cause }, { auth })
                val result = if (axis == user) purger.purgeUserScope(ns) else purger.purgeCapabilityScope(ns)
                val expected = when {
                    axis != user || cause != PurgeCause.ACCOUNT_DELETION -> TargetDisposition.NOT_APPLICABLE
                    auth == null -> TargetDisposition.OUTSTANDING
                    else -> TargetDisposition.DELETE_NOW
                }
                val permitted = expected == TargetDisposition.DELETE_NOW
                assertEquals("$label calls", if (permitted) 1 else 0, calls)
                assertEquals("$label original", if (permitted) emptyList() else listOf("original"), original)
                assertEquals("$label disposition", expected, PurgeDecision.disposition(target, axis, cause, ns, auth))
                if (expected == TargetDisposition.OUTSTANDING) assertTrue("$label deferred", result is PurgeResult.Deferred)
                else assertEquals("$label completed", PurgeResult.Completed, result)
            }
        }
        prepare()
        val disk = graphFile.open()
        disk.write(key("A"))
        val original = disk.raw()
        val writes = disk.dataStore.updates
        val ticket = checkNotNull(issue())
        for (axis in both) for (cause in PurgeCause.entries) {
            if (axis == user && cause == PurgeCause.ACCOUNT_DELETION) continue
            val refused = runTarget(GraphWork(disk), ticket, request.copy(scope = axis, cause = cause))
            assertEquals("A01 preserved store calls $axis $cause", writes, disk.dataStore.updates)
            assertNull("A01 refused $axis $cause", refused)
        }
        assertEquals("A01 reopened original", original, graphFile.open().raw())
        val damaged = PurgeJournalCodec.decode("A|broken") as JournalEntry.Owed
        for (target in targets) for (axis in both) {
            val widened = PurgeAdapterContract.request(target, axis, both, owner = null, epochs = false, cause = damaged.cause)
            assertEquals("A01 widened", damaged.pending, widened.namespace.pending)
            val work = Probe(target.id)
            assertNull("A01 damaged request", runTarget(work, issue(target = target), widened))
            assertTrue("A01 damaged calls", work.applied.isEmpty())
        }
        seed("A|broken")
        assertNull("A01 damaged evidence", issue(raw = "A|broken"))
        val held = P3i1Settle.once(accessOwner.owner, P3i1Settle.Purgers { error("A01 held row reached dispatch") })
        assertEquals("A01 damaged hold", PurgeSettlementEngine.Hold.DAMAGED, held.work.single().hold)
        assertEquals("A01 damaged journal", "A|broken", journal())
    }

    @Test fun A02() = runBlocking {
        prepare()
        val graphTicket = checkNotNull(issue())
        val differentWork = Probe(other.id)
        val cross = runTarget(differentWork, graphTicket, request.copy(target = other))
        assertEquals("A02 cross-target apply", 0, differentWork.applied.size)
        assertNull("A02 cross-target result", cross)
        val work = Probe(graph.id)
        val wrongRequests = listOf(
            "target" to request.copy(target = other),
            "metadata" to request.copy(target = graph.copy(note = "different")),
            "axis" to request.copy(scope = cap),
            "cause" to request.copy(cause = PurgeCause.SIGN_OUT),
            "owner" to request.copy(namespace = ns.copy(ownerUid = "B")),
            "pending owner" to request.copy(namespace = ns.copy(pending = ns.pending.copy(ownerUid = "B"))),
            "pending user" to request.copy(namespace = ns.copy(pending = ns.pending.copy(userAccessEpoch = "old"))),
            "pending capability" to request.copy(namespace = ns.copy(pending = ns.pending.copy(krxCapabilityEpoch = "old"))),
            "pending axes" to request.copy(namespace = ns.copy(pending = ns.pending.copy(scopes = setOf(user)))),
            "current user" to request.copy(namespace = ns.copy(currentUserAccessEpoch = "other")),
            "current capability" to request.copy(namespace = ns.copy(currentKrxCapabilityEpoch = "other"))
        )
        for ((label, req) in wrongRequests) {
            assertNull("A02 $label", runTarget(work, graphTicket, req))
            assertEquals("A02 $label apply", 0, work.applied.size)
        }
        assertNull("A02 other raw", runTarget(work, graphTicket, raw = row + " "))
        assertNull("A02 missing ticket", runTarget(work, null))
        assertEquals("A02 positive", TargetOutcome.Removed, runTarget(work, graphTicket))
        assertEquals("A02 identity", listOf(request to DeletionAuthorization("A", record.operationId, true)), work.applied)
        val recorder = checkNotNull(PurgeManifest.byId("memory:graph_recorder"))
        assertNotNull("A02 recorder capability", issue(target = recorder, axis = cap))
    }

    private fun race(block: suspend CoroutineScope.() -> Unit) = runBlocking { withTimeout(60_000, block) }

    @Test fun A03() = race {
        prepare()
        val shared = checkNotNull(issue())
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val calls = AtomicInteger()
        suspend fun attempt() = serial.withLock {
            val current = observation()
            source.consume(shared, { current }) {
                calls.incrementAndGet()
                entered.complete(Unit)
                release.await()
            }
        }
        val first = async { attempt() }
        entered.await()
        val second = async(start = CoroutineStart.UNDISPATCHED) { attempt() }
        release.complete(Unit)
        val answers = listOf(first.await(), second.await())
        assertEquals("A03 concurrent apply", 1, calls.get())
        assertEquals("A03 concurrent success", 1, answers.count { it })
        val work = Probe(graph.id)
        val changes = listOf<Pair<String, suspend () -> Unit>>(
            "missing" to { seed(null) },
            "duplicate" to { seed("$row\n$row") },
            "raw" to { seed(row.replace("USER,CAPABILITY", "CAPABILITY,USER")) },
            "owner" to { seed(row, uid = "B") },
            "user epoch" to { seed(row, plan.after.copy(user = "u2")) },
            "capability epoch" to { seed(row, plan.after.copy(capability = "c2")) }
        )
        for ((label, change) in changes) {
            val (issuedFrom, ticket) = serial.withLock {
                val evidence = observation()
                evidence to checkNotNull(source.issue(record, row, user, graph.id) { evidence })
            }
            assertEquals("A03 issued row", row, issuedFrom.confirmedRow("A", plan))
            change()
            val result = runTarget(work, ticket, locked = access)
            assertEquals("A03 $label apply", 0, work.applied.size)
            assertNull("A03 $label", result)
            seed(row)
            assertNull("A03 $label spent", runTarget(work, ticket))
            assertTrue("A03 $label replay apply", work.applied.isEmpty())
        }
        val stale = checkNotNull(issue())
        record = checkNotNull(records.startSdk(record, owner))
        assertNull("A03 revision", runTarget(work, stale))
        assertNotNull("A03 in flight", issue())
        record = checkNotNull(records.sdkResult(record, record, true))
        val cleared = checkNotNull(issue())
        assertTrue("A03 final clear", records.finalizeEmpty(record))
        assertNull("A03 after clear", runTarget(work, cleared))
        assertEquals("A03 stale apply", 0, work.applied.size)
    }

    @Test fun A04() = runBlocking {
        val previous = "B|older||USER"
        val next = "C||earlier|CAPABILITY"
        val text = "$previous\n$row\n$next"
        prepare(text)
        restart()
        assertEquals("A04 original reissue", row, reissue()?.row)
        assertEquals("A04 reopened journal", text, journal())
        val sorted = PurgeJournalCodec.encode(PurgeJournalCodec.decode(row))
        fun digest(value: String) = MessageDigest.getInstance("SHA-256").digest(value.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
        assertEquals("A04 original digest", digest(row), record.journalReference)
        assertNotEquals("A04 sorted digest", digest(sorted), record.journalReference)
        assertNull("A04 sorted reissue", issue(sorted))
        for (rows in listOf(listOf(previous, next), listOf(previous, row, row, next))) {
            seed(rows.joinToString("\n"))
            assertNull("A04 missing or duplicate $rows", reissue())
        }
        seed(text)
        val completed = P3i1Settle.Purgers { line ->
            val answer = if (line.raw == row) PurgeResult.Completed else PurgeResult.Deferred("keep neighbour")
            UserScopePurger { answer } to CapabilityScopePurger { answer }
        }
        assertEquals("A04 saved", PurgeSettlementEngine.Confirmation.SAVED, P3i1Settle.once(accessOwner.owner, completed).confirmation)
        assertArrayEquals("A04 neighbours", "$previous\n$next".toByteArray(), checkNotNull(journal()).toByteArray())
    }

    @Test fun A05() = race {
        prepare()
        val ticket = checkNotNull(issue())
        val opened = graphFile.open()
        opened.write(key("B"))
        val before = opened.raw()
        opened.write(key("A", "previous"))
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val events = java.util.Collections.synchronizedList(mutableListOf<String>())
        val decorated = object : GraphSelectionStore by opened.store {
            override suspend fun writeGraphSelection(key: GraphSelectionKey, selection: GraphSeriesSelection): GraphSelectionWriteResult {
                val id = selection.visibleSeriesIds.single()
                events += "enter $id"
                if (id == "started") {
                    started.complete(Unit)
                    release.await()
                }
                return opened.store.writeGraphSelection(key, selection).also { events += "finish $id" }
            }
        }
        val workers = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        var accepting = true
        val sessions = mutableListOf<GraphSeriesSelectionSession>()
        fun open(tab: String): GraphSeriesSelectionSession? {
            if (!accepting) return null
            return GraphSeriesSelectionSession(decorated, GraphSelectionAudience.PREMIUM, tab, workers, Dispatchers.Default)
                .also { sessions += it }
        }
        try {
            val first = checkNotNull(open("usd"))
            val second = checkNotNull(open("jpy"))
            val a = checkNotNull(first.bind(owner))
            val b = checkNotNull(second.bind(owner))
            first.restore(a)
            second.restore(b)
            val pending = async(start = CoroutineStart.UNDISPATCHED) {
                first.apply(a) { GraphSelectionChange.Replace(selection("started")) }
            }
            started.await()
            val queued = async(start = CoroutineStart.UNDISPATCHED) {
                first.apply(a) { GraphSelectionChange.Replace(selection("queued")) }
            }
            val work = object : GraphWork(opened) {
                override suspend fun closeAndDrain(request: PurgeRequest) {
                    accepting = false
                    coroutineScope {
                        for (session in sessions) launch(start = CoroutineStart.UNDISPATCHED) { session.close() }
                    }
                }

                override suspend fun remove(request: PurgeRequest, authorization: DeletionAuthorization): TargetOutcome {
                    events += "delete"
                    return super.remove(request, authorization)
                }

                override suspend fun isAbsent(uid: String) = super.isAbsent(uid).also { if (it) events += "absent" }
            }
            val locked = DeletionPreferenceAccess { use ->
                events += "access"
                access.withCurrentObservation(use)
            }
            val purge = async(start = CoroutineStart.UNDISPATCHED) { runTarget(work, ticket, locked = locked) }
            try {
                // An early consumer can finish against the old A record while the accepted write is paused.
                if ("access" in events) purge.await()
                assertEquals("A05 before release", 0, events.count { it == "delete" })
                assertNull("A05 new holder", open("usd"))
            } finally {
                release.complete(Unit)
            }
            pending.await()
            val queuedResult = queued.await()
            val result = purge.await()
            val late = second.apply(b) { GraphSelectionChange.Replace(selection("late")) }
            assertFalse("A05 late store entry", "enter late" in events)
            assertEquals("A05 late result", GraphSelectionApplyResult.StaleBinding, late)
            assertNull("A05 same uid rebind", second.bind(owner))
            assertEquals("A05 queued result", GraphSelectionApplyResult.StaleBinding, queuedResult)
            assertEquals("A05 write/delete/read order", listOf("enter started", "finish started", "access", "delete", "absent"), events)
            assertEquals("A05 removed", TargetOutcome.Removed, result)
            assertEquals("A05 reopened", before, graphFile.open().raw())
        } finally {
            release.complete(Unit)
            workers.coroutineContext[Job]!!.cancelAndJoin()
        }
    }

    @Test fun A06() = runBlocking {
        prepare()
        val opened = graphFile.open()
        assertEquals("A06 never created", TargetOutcome.NothingToRemove, runTarget(GraphWork(opened), issue()))
        assertEquals("A06 never created updates", 0, opened.dataStore.updates)
        assertFalse("A06 never created file", graphFile.file.exists())
        opened.write(key("B"))
        opened.putRaw { it[stringPreferencesKey("unrelated")] = "keep" }
        val kept = opened.raw()
        for (audience in GraphSelectionAudience.entries) for (tab in listOf("usd", "jpy", "custom")) {
            opened.write(key("A", tab, audience))
        }
        val updates = opened.dataStore.updates
        val first = runTarget(GraphWork(opened), issue())
        assertEquals("A06 first removed", TargetOutcome.Removed, first)
        assertEquals("A06 verification updates", updates + 1, opened.dataStore.updates)
        assertEquals("A06 all owned keys gone", kept, opened.raw())
        assertEquals("A06 before settlement", row, journal())
        restart()
        val disk = graphFile.open()
        assertEquals("A06 reopened keys and values", kept, disk.raw())
        val writes = disk.storage.writes
        val attempts = disk.dataStore.updates
        assertEquals("A06 restart observes absence", TargetOutcome.NothingToRemove, runTarget(GraphWork(disk), reissue()))
        assertEquals("A06 read-only retry", attempts, disk.dataStore.updates)
        assertEquals("A06 physical writes", writes, disk.storage.writes)
        disk.write(key("A"))
        disk.dataStore.failAfterUpdate = true
        assertTrue("A06 uncertain Failed", runTarget(GraphWork(disk), issue()) is TargetOutcome.Failed)
        val retry = graphFile.open()
        assertEquals("A06 uncertain reached file", kept, retry.raw())
        retry.write(key("A"))
        retry.dataStore.failBeforeUpdate = true
        assertTrue("A06 not committed Failed", runTarget(GraphWork(retry), issue()) is TargetOutcome.Failed)
        assertNotEquals("A06 not committed keeps A", kept, retry.raw())
        val noAuth = object : GraphWork(retry) {
            override suspend fun remove(request: PurgeRequest, authorization: DeletionAuthorization) =
                GraphSelectionPurgeAdapter(retry.store).purge(request)
        }
        val seeded = retry.raw()
        val beforeNoAuth = retry.dataStore.updates
        assertTrue("A06 default provider", runTarget(noAuth, issue()) is TargetOutcome.Failed)
        assertEquals("A06 no unauthorized update", beforeNoAuth, retry.dataStore.updates)
        assertEquals("A06 no unauthorized delete", seeded, retry.raw())

        for (reported in listOf(TargetOutcome.Removed, TargetOutcome.NothingToRemove)) {
            val noChange = object : GraphWork(retry) {
                override suspend fun remove(request: PurgeRequest, authorization: DeletionAuthorization) = reported
            }
            assertTrue("A06 unconfirmed $reported Failed", runTarget(noChange, issue()) is TargetOutcome.Failed)
            assertEquals("A06 unconfirmed original", seeded, retry.raw())
        }

        val failedRead = object : GraphWork(retry) {
            var reads = 0
            override suspend fun isAbsent(uid: String): Boolean {
                if (++reads == 2) throw IOException("A06 read back")
                return super.isAbsent(uid)
            }
        }
        val failure = runTarget(failedRead, issue()) as? TargetOutcome.Failed
        assertTrue("A06 failed read", PurgeAdapterContract.chainHas(failure?.cause, IOException::class.java, "A06 read back"))
        retry.putRaw { it[stringPreferencesKey("graph_selection/future/unknown")] = "?" }
        assertTrue("A06 unreadable reserved key", runTarget(GraphWork(retry), issue()) is TargetOutcome.Failed)
        assertEquals("A06 pending", row, journal())
    }

    @Test fun A07() = runBlocking {
        prepare()
        for (phase in listOf("drain", "observe", "precheck", "target", "verify")) {
            for (fault in listOf<Throwable>(CancellationException("A07 $phase cancelled"), AssertionError("A07 $phase assertion"))) {
                val kind = fault.javaClass.simpleName
                val ticket = checkNotNull(issue())
                val work = object : Probe(graph.id) {
                    override suspend fun closeAndDrain(request: PurgeRequest) {
                        if (phase == "drain") throw fault
                    }

                    override suspend fun remove(request: PurgeRequest, authorization: DeletionAuthorization): TargetOutcome {
                        if (phase == "target") throw fault
                        return super.remove(request, authorization)
                    }

                    override suspend fun isAbsent(uid: String): Boolean {
                        if ((!absent && phase == "precheck") || (absent && phase == "verify")) throw fault
                        return super.isAbsent(uid)
                    }
                }
                val locked = DeletionPreferenceAccess { use ->
                    if (phase == "observe") throw fault
                    access.withCurrentObservation(use)
                }
                val result = runCatching { runTarget(work, ticket, locked = locked) }
                assertTrue("A07 $phase $kind active caller Failed", result.getOrNull() is TargetOutcome.Failed)
                val failed = PurgeAdapterContract.failure(checkNotNull(result.getOrNull()))
                assertTrue("A07 $phase $kind cause", PurgeAdapterContract.chainHas(failed.cause, fault.javaClass, fault.message!!))
                // The boundary's two catches answer for different steps: before the ticket is consumed, and inside it.
                val reason = if (phase in listOf("drain", "observe")) "Preference purge failed" else "Preference storage failed"
                assertEquals("A07 $phase $kind reason", reason, failed.reason)
                if (phase in listOf("drain", "observe", "precheck")) assertEquals("A07 $phase $kind apply", 0, work.applied.size)
                assertTrue("A07 $phase $kind caller", currentCoroutineContext().isActive)
                assertEquals("A07 $phase $kind journal", row, journal())
            }
        }
    }

    @Test fun A08() = runBlocking {
        prepare()
        // Where the caller is cancelled, and how far the boundary must have gone: drains, absence reads, removals.
        val points = listOf(
            "entry" to Triple(0, 0, 0), "drain" to Triple(1, 0, 0), "before remove" to Triple(1, 1, 0),
            "target" to Triple(1, 1, 1), "after access" to Triple(1, 2, 1)
        )
        for ((whenCancelled, expected) in points) {
            assertEquals("A08 $whenCancelled record", record, (records.read() as DeletionSnapshot.Active).record)
            val ticket = checkNotNull(issue())
            val stop = CancellationException("A08 $whenCancelled")
            var caught: Throwable? = null
            var drains = 0
            var reads = 0
            var calls = 0
            val writes = accessOwner.store.storage.writes
            launch(Dispatchers.IO) {
                val caller = currentCoroutineContext()
                val work = object : Probe(graph.id) {
                    override suspend fun closeAndDrain(request: PurgeRequest) {
                        drains++
                        if (whenCancelled == "drain") caller.cancel(stop)
                    }

                    override suspend fun isAbsent(uid: String): Boolean {
                        reads++
                        if (whenCancelled == "before remove") caller.cancel(stop)
                        return super.isAbsent(uid)
                    }

                    override suspend fun remove(request: PurgeRequest, authorization: DeletionAuthorization): TargetOutcome {
                        calls++
                        if (whenCancelled == "target") caller.cancel(stop)
                        return super.remove(request, authorization)
                    }
                }
                // The owner can finish its protected work normally even after the initiating job was cancelled.
                val locked = DeletionPreferenceAccess { use ->
                    withContext(NonCancellable) { access.withCurrentObservation(use) }
                    if (whenCancelled == "after access") caller.cancel(stop)
                }
                val purgers = P3i1Settle.Purgers { line ->
                    UserScopePurger { namespace ->
                        if (whenCancelled == "entry") caller.cancel(stop)
                        val outcome = try {
                            runTarget(work, ticket, request.copy(namespace = namespace), line.raw, locked)
                        } catch (cancelled: CancellationException) {
                            // Observe at the boundary itself, before the driver's next cancellable call.
                            caught = cancelled
                            throw cancelled
                        }
                        if (outcome == TargetOutcome.Removed) PurgeResult.Completed else PurgeResult.Deferred("still owed")
                    } to CapabilityScopePurger { PurgeResult.Completed }
                }
                try {
                    P3i1Settle.once(accessOwner.owner, purgers)
                } catch (_: CancellationException) {
                    // The child owns this cancellation. Its parent checks the boundary and disk independently.
                }
            }.join()
            assertTrue("A08 $whenCancelled propagated", PurgeAdapterContract.chainHas(caught, CancellationException::class.java, stop.message!!))
            assertEquals("A08 $whenCancelled drains", expected.first, drains)
            assertEquals("A08 $whenCancelled absence reads", expected.second, reads)
            assertEquals("A08 $whenCancelled apply", expected.third, calls)
            assertEquals("A08 $whenCancelled completion writes", writes, accessOwner.store.storage.writes)
            assertEquals("A08 $whenCancelled row", row, journal())
        }
    }

    @Test fun A09() = runBlocking {
        prepare()
        record = checkNotNull(records.startSdk(record, owner))
        record = checkNotNull(records.sdkResult(record, record, true))
        val opened = graphFile.open()
        opened.write(key("A"))
        val work = GraphWork(opened)
        var capability: PurgeResult = PurgeResult.Deferred("capability outstanding")
        fun purgers(manifest: List<PurgeTarget>) = P3i1Settle.Purgers { line ->
            val adapter = PurgeTargetAdapter { req ->
                runTarget(work, issue(line.raw), req, line.raw) ?: error("A09 expected a current ticket")
            }
            // Classification fixture for the manifest. The graph adapter gets only the permission minted inside consume.
            val aggregate = ManifestScopePurger(mapOf(graph.id to adapter), manifest, { checkNotNull(line.cause) },
                { DeletionAuthorization("A", record.operationId, true) })
            aggregate to CapabilityScopePurger { capability }
        }
        val partial = P3i1Settle.once(accessOwner.owner, purgers(listOf(graph)))
        val answer = partial.results.single { it.axis == user }
        assertEquals("A09 USER", PurgeResult.Completed, answer.result)
        val read = answer.source
        val capAnswer = answer.copy(axis = cap)
        val otherRead = P3i1Settle.confirmedRead(accessOwner.owner)
        for ((label, answers) in listOf(
            "missing capability" to listOf(answer),
            "other snapshot" to listOf(answer.copy(source = otherRead), capAnswer),
            "other index" to listOf(answer.copy(index = 1), capAnswer),
            "target failed" to listOf(answer.copy(result = PurgeResult.Failed(IOException("store"))), capAnswer)
        )) {
            assertEquals("A09 $label", PurgeSettlementEngine.Plan.NothingToSave, PurgeSettlementEngine.plan(read, answers))
        }
        assertEquals("A09 partial row", row, journal())
        val full = P3i1Settle.once(accessOwner.owner, purgers(PurgeManifest.TARGETS))
        assertTrue("A09 full manifest deferred", full.results.single { it.axis == user }.result is PurgeResult.Deferred)
        opened.write(key("A"))
        opened.dataStore.failBeforeUpdate = true
        val failed = P3i1Settle.once(accessOwner.owner, purgers(PurgeManifest.TARGETS))
        assertTrue("A09 failure outranks deferral", failed.results.single { it.axis == user }.result is PurgeResult.Failed)
        assertEquals("A09 failed row", row, journal())
        capability = PurgeResult.Completed
        val saved = P3i1Settle.once(accessOwner.owner, purgers(listOf(graph)))
        assertEquals("A09 saved", PurgeSettlementEngine.Confirmation.SAVED, saved.confirmation)
        assertNull("A09 saved row", journal())
        // The real finalizer, told only that the user purge is done: one settled obligation does not clear the record.
        val terminalPoints = mutableListOf<String>()
        val gate = DeletionGate().apply { observe = { terminalPoints += it } }
        val obligations = TerminalObligations { current ->
            assertEquals("A09 terminal owner record", record, current)
            val userSaved = saved.confirmation == PurgeSettlementEngine.Confirmation.SAVED &&
                saved.results.single { it.axis == user }.result == PurgeResult.Completed
            if (userSaved) listOf(Obligation("user-purge", ObligationState.DONE)) else emptyList()
        }
        val transitions = object : OwnedAuthTransitions {
            override suspend fun <T> run(block: suspend () -> T): T = error("A09 unexpected auth lease")
        }
        val auth = object : DeletionAuthPort {
            override suspend fun restored(): RestoredUser = error("A09 unexpected restored read")
            override suspend fun deleteCurrent(ownerUid: String): SdkOutcome = error("A09 unexpected SDK deletion")
            override suspend fun reauthenticate(host: DeletionUiHost, ownerUid: String): Boolean =
                error("A09 unexpected reauthentication")
            override suspend fun signIn(host: DeletionUiHost, ownerUid: String, provider: RecoveryProvider): RecoverySignIn =
                error("A09 unexpected sign-in")
            override suspend fun signOut(ownerUid: String): Boolean = error("A09 unexpected sign-out")
        }
        val retirement = object : DeletionRetirementPort {
            override suspend fun reserve(record: DeletionRecord): DeletionRecord? = error("A09 unexpected reserve")
            override suspend fun resume(record: DeletionRecord): DeletionRecord? = error("A09 unexpected resume")
        }
        val finalizer = DeletionFinalizer(records, gate, obligations, transitions, auth)
        assertFalse("A09 terminal held", finalizer.finish(record, retirement))
        assertEquals("A09 terminal deferred", listOf("s106-terminal-deferred"), terminalPoints)
        assertEquals("A09 terminal record", record, (records.read() as DeletionSnapshot.Active).record)
    }

    private val checks = DormantAdapterSourceChecks
    private val main = DormantAdapterSourceChecks.MAIN
    private val boundary = main + "data/entitlements/purge/DeletionPreferencePurge.kt"
    private val adapterFile = main + "data/entitlements/purge/GraphSelectionPurgeAdapter.kt"
    private val sessionFile = main + "data/graph/GraphSeriesSelectionSession.kt"
    private val holder = main + "ui/premium/graph/GraphV2ScreenStateHolder.kt"
    private val builder = main + "data/graph/ProcessGraphBuilder.kt"
    private val entryName = "executePreferencePurge"
    private val entryTable get() = mapOf(
        entryName to mapOf(boundary to 1),
        "DeletionPreferencePurge" to mapOf(boundary to 1),
        "DeletionPreferenceAccess" to mapOf(boundary to 2),
        "DeletionAuthorizationSource" to mapOf(main + "data/entitlements/DeletionAuthorizationSource.kt" to 1, boundary to 3),
        "GraphSelectionPurgeAdapter" to mapOf(adapterFile to 1),
        "GraphSeriesSelectionSession" to mapOf(sessionFile to 1, builder to 1, holder to 2)
    )

    /** Counts the named references per production file after removing comments. */
    @Test fun W01() {
        val actual = checks.code(checks.sources)
        val declaration = Regex("""\bfun\s+executePreferencePurge\b""")
        assertEquals("W01 declaration", 1, declaration.findAll(actual.getValue(boundary)).count())
        SealSourceTripwire.verify(actual, entryTable)
        val pkg = "com.jay.fxi.data.entitlements.purge"
        checks.probe(pkg, "DeletionPreferencePurge")
        checks.probe(pkg, entryName)
        val foreign = main + "di/Extra.kt"
        checks.refuses(entryTable, "W01 alias reference") { sources ->
            sources + (foreign to "import $pkg.DeletionPreferencePurge as Alias\nprivate val use = Alias::$entryName")
        }
        checks.refuses(entryTable, "W01 moved direct reference") { sources ->
            moveWriterReference(sources)
        }
        checks.assertNotWired(actual.getValue(boundary))
        checks.assertNoReflectiveLookup()
        checks.assertProductionPurgersAreThePlaceholder(ns, ns.copy(pending = ns.pending.copy(scopes = setOf(cap))))
    }

    private fun moveWriterReference(sources: Map<String, String>): Map<String, String> {
        val symbol = "GraphSeriesSelectionSession"
        val previous = sources.getValue(builder)
        check(SealSourceTripwire.occurrences(checks.code(mapOf(builder to previous)), symbol)[builder] == 1)
        return sources + (builder to previous.replace(symbol, "/* $symbol */ Alias")) +
            (main + "di/Moved.kt" to "val session = $symbol::class")
    }

    /** Counts the specified writer types, calls and seeder method references in the scanned source sets. */
    @Test fun W02() {
        val store = main + "data/local/BackupableUserIntentStore.kt"
        val bank = main + "data/local/LastSelectedBankMemory.kt"
        val sourceMemory = main + "data/local/LastSelectedSourceMemory.kt"
        val screen = main + "ui/free/FreeSnapshotViewModel.kt"
        val consumer = main + "ui/premium/PremiumTopicConsumer.kt"
        val focus = main + "data/remote/TopicFocusProvider.kt"
        val scheduler = main + "di/FreeSnapshotSchedulerModule.kt"
        val journey = "e5dJourney/java/com/jay/fxi/e5djourney/"
        val seeder = "s5Benchmark/java/com/jay/fxi/s5fixture/S5FixtureSelectionSeeder.kt"
        val table = mapOf(
            "writeGraphSelection" to mapOf(store to 2, sessionFile to 1, seeder to 1),
            "store::writeGraphSelection" to mapOf(seeder to 1),
            "store::confirmGraphSelection" to mapOf(seeder to 1),
            "backupableUserIntentDataStore" to mapOf(store to 2),
            "userIntentDataStore" to mapOf(main + "data/local/UserIntentDataStore.kt" to 1,
                main + "data/local/LastSelectedBankStore.kt" to 3, sourceMemory to 2,
                main + "data/local/RateRowPreferenceStore.kt" to 2),
            "freeTabDataStore" to mapOf(main + "data/local/FreeTabStore.kt" to 2),
            "freeGraphDataStore" to mapOf(main + "data/local/FreeVisibleSeriesStore.kt" to 3),
            "store.read(E5dJourneyIdentity.UID)" to mapOf(journey + "E5dJourneyControl.kt" to 1),
            "deleteGraphSelections" to mapOf(store to 1, adapterFile to 1),
            "FreeTabStore" to mapOf(scheduler to 2, main + "data/local/FreeTabStore.kt" to 2,
                main + "data/remote/TopicRuntime.kt" to 4, focus to 2, screen to 3),
            "FreeVisibleSeriesStore" to mapOf(scheduler to 2, main + "data/local/FreeVisibleSeriesStore.kt" to 2, screen to 3),
            "RateRowPreferenceStore" to mapOf(scheduler to 2, main + "data/local/RateRowPreferenceStore.kt" to 2,
                main + "data/remote/TopicRuntimeOwner.kt" to 3, screen to 3, consumer to 2, journey + "E5dJourneyDeletion.kt" to 2),
            "LastSelectedBankStore" to mapOf(main + "data/local/LastSelectedBankStore.kt" to 2, bank to 1),
            "LastSelectedSourceStore" to mapOf(sourceMemory to 3),
            "store.remember" to mapOf(bank to 1, sourceMemory to 1, journey + "E5dJourneyControl.kt" to 1),
            "rateRows(context).remember" to mapOf(journey + "E5dJourneyDeletion.kt" to 1),
            "store.read(identity.uid)" to mapOf(bank to 1, sourceMemory to 1),
            "rowPreferenceStore.remember" to mapOf(consumer to 1),
            "rowStore.remember" to mapOf(screen to 1),
            "seriesStore.remember" to mapOf(screen to 1),
            "tabStore.remember" to mapOf(screen to 1),
            "tabs.remember" to mapOf(focus to 1)
        )
        val actual = checks.code(checks.sources)
        SealSourceTripwire.verify(actual, table)
        val extra = main + "data/graph/Extra.kt"
        val edit = { sources: Map<String, String> -> sources + (extra to "val writer = store::writeGraphSelection") }
        checks.refuses(table, "W02 extra method reference", edit)
        val failure = runCatching { SealSourceTripwire.verify(checks.code(edit(checks.sources)), table) }.exceptionOrNull()
        val expectedReason = "occurrences of writeGraphSelection"
        assertTrue("W02 fixture reason was ${failure?.message}", failure is AssertionError && failure.message.orEmpty().contains(expectedReason))
    }
}
