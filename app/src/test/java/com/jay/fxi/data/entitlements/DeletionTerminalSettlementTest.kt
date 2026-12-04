package com.jay.fxi.data.entitlements

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import com.jay.fxi.admission.DeletionGate
import com.jay.fxi.data.auth.*
import com.jay.fxi.data.entitlements.purge.*
import com.jay.fxi.data.entitlements.control.ControlStoreTestStorage
import com.jay.fxi.data.local.*
import java.io.File
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.junit.Assert.*
import org.junit.Test

internal class DeletionTerminalSettlementTest : DeletionPreferenceFixture() {

    private class Rig(val root: File) {
        val fence = AuthIdentityFence("A", 93)
        val file = File(root, "access.preferences_pb")
        var access = ControlStoreTestStorage(file)
        private var retainedOwner: DataStoreAccessEpochStore? = null
        val liveOwner get() = retainedOwner ?: access.owner

        // Exchange only the physical storage connection. The access mutex, deletion owner,
        // writer fences and deletion store survive the replacement and subsequent binding.
        fun retainProcess() {
            var epoch = 0
            retainedOwner = DataStoreAccessEpochStore(object : DataStore<Preferences> {
                override val data get() = access.data.data
                override suspend fun updateData(transform: suspend (Preferences) -> Preferences) =
                    access.data.updateData(transform)
            }, EpochIdGenerator { "local-${++epoch}" })
            settlement = bind()
        }
        fun records() = DeletionRecordStore({ root }, DeletionAdmissionStore())
        var store = records()
        val targets = (0..3).map { IntentStoreHarness(File(root, "preference-$it.preferences_pb")) }
        val migrationFile = IntentStoreHarness(File(root, "stage.preferences_pb"))
        lateinit var stages: LocalMigrationJournal
        lateinit var surfaces: List<IntentStoreHarness.Opened>
        lateinit var inputs: DeletionPreferenceInputs
        var foreignSeries = false
        var allocations = 0
        var clears = 0
        var permits = 0
        var keepCalls = 0
        /** Cutover, push purge and retired-bank calls: the destinations besides [keepCalls]. */
        var destinationCalls = 0
        var passes = 0
        val signal = CutoverRetrySignal()
        var released: () -> Unit = {}
        var beforeCutover: suspend () -> Unit = {}
        var ready = false
        var holdUser = false
        var holdCapability = false
        /** The settlement of a known row, when a case binds the real one in place of the two switches above. */
        var known: (suspend (PurgeSettlementEngine.LineWork, PurgeScope) -> PurgeResult)? = null
        var cacheState = ObligationState.ABSENT
        var rcState = ObligationState.DONE
        var registration = ObligationState.DONE
        val gate = DeletionGate().apply { observe = { if (it == "s106-finalize-entered") clears++ } }
        val serial = Mutex()
        val migrations = mapOf(
            "datastore:fxi_cache#rates" to LegacyMigrationTarget.RATES_CACHE,
            "datastore:fxi_cache#last_bank" to LegacyMigrationTarget.LAST_BANK_SELECTION,
            "datastore:fxi_graph_preferences" to LegacyMigrationTarget.GRAPH_PREFERENCES,
            "file:graph_cache" to LegacyMigrationTarget.GRAPH_CACHE_FILES
        )
        lateinit var settlement: DeletionSettlementOwner
        fun bind() = DeletionSettlementOwner(
            liveOwner, store, EpochIdGenerator { "reserved-${++allocations}" },
            object : SettlementWriterExclusion {
                override suspend fun <T> withWritersClosed(record: DeletionRecord?, use: suspend (AuthIdentityFence?) -> T): T =
                    serial.withLock { passes++; use(record?.let { fence }) }
            },
            SettlementKeepPort { _, _ -> keepCalls++; PurgeResult.Completed },
            { line, axis -> known?.invoke(line, axis) ?: when {
                holdCapability && axis == PurgeScope.CAPABILITY -> PurgeResult.Deferred("cap")
                holdUser && axis == PurgeScope.USER -> PurgeResult.Deferred("user")
                else -> PurgeResult.Completed
            } },
            inputs, { id, cause, permit ->
                destinationCalls++
                if (permit != null) permits++
                stages.settleCutover(migrations.getValue(id), cause, permit, { ready }) {
                    val file = File(root, migrations.getValue(id).key)
                    file.exists() && file.delete().also { check(it) }
                }.also { if (it is CutoverSettlement.Deferred) beforeCutover() }
            }, setOf(signal), { destinationCalls++; TargetOutcome.NothingToRemove }, { released() },
            PurgeTargetAdapter { destinationCalls++; TargetOutcome.NothingToRemove },
            { registration }, { cacheState }, { rcState }
        )

        val keys = listOf(
            listOf("A", "B").map { GraphSelectionPreferencesCodec.keyName(GraphSelectionKey(it, GraphSelectionAudience.PREMIUM, "usd")) },
            listOf("last_selected_source_uid_A", "last_selected_source_uid_B"),
            listOf("owner_uid", "visible_series_NEWS"),
            listOf("last_tab_uid_41", "last_tab_uid_42")
        )
        suspend fun open() {
            stages = LocalMigrationJournal(migrationFile.open().dataStore)
            val opened = targets.map { it.open() }
            surfaces = opened
            val writers = opened.map { PurgeWriterLifetime() }
            val graphStore = BackupableUserIntentStore(opened[0].dataStore, writers[0])
            val bound = opened.mapIndexed { i, o -> BoundPreferenceFile(o.dataStore, targets[i].file, writers[i]) }
            fun <T> pair(i: Int, value: T, fence: AuthIdentityFence?) =
                bound[i].inputs(value, opened[i].dataStore, targets[i].file, fence)
            fun data(i: Int, fence: AuthIdentityFence?): PreferencePurgeInputs<DataStore<Preferences>> =
                pair(i, opened[i].dataStore, fence)
            inputs = DeletionPreferenceInputs({ pair(0, graphStore, it) }, { data(1, it) }, { data(2, it) }, { data(3, it) })
            for ((i, target) in opened.withIndex()) target.putRaw { prefs ->
                prefs[stringPreferencesKey(keys[i][0])] = "A"
                prefs[stringPreferencesKey(keys[i][1])] = "B-original"
            }
            access.seed()
            access.data.edit {
                it[DataStoreAccessEpochStore.OWNER_UID] = "A"
                it[DataStoreAccessEpochStore.USER_EPOCH] = "initial-u"
                it[DataStoreAccessEpochStore.KRX_EPOCH] = "initial-c"
            }
            store.read()
            settlement = bind()
        }
        suspend fun close() {
            access.close()
            targets.forEach { it.close() }
            migrationFile.close()
        }
        suspend fun reopen(replace: Boolean = false, rebind: Boolean = false) {
            access.close()
            if (replace) file.writeBytes(byteArrayOf(0xff.toByte()))
            access = ControlStoreTestStorage(file)
            if (replace) {
                liveOwner.load() // corruption handler persists its own UNKNOWN and new epochs
                access.seed() // ⑥'s schema recovery is tested independently
                if (rebind) liveOwner.bindOwner("A")
            }
            if (!rebind) {
                store = records()
                settlement = bind()
            }
            store.read()
        }
        suspend fun server(): DeletionRecord {
            val q = checkNotNull(store.begin(fence))
            val sent = checkNotNull(store.markSending(q, fence))
            return checkNotNull(store.serverDeleted(sent, sent))
        }
        suspend fun deleted(): DeletionRecord = deleted(server())
        suspend fun deleted(s: DeletionRecord): DeletionRecord {
            val reserved = checkNotNull(settlement.reserve(s))
            val confirmed = checkNotNull(settlement.resume(reserved))
            val f = checkNotNull(store.startSdk(confirmed, fence))
            return checkNotNull(store.sdkResult(f, f, true))
        }
        val transitions = object : OwnedAuthTransitions {
            private val authLease = Mutex()
            override suspend fun <T> run(block: suspend () -> T): T = authLease.withLock { block() }
        }
        val auth = object : DeletionAuthPort {
            override suspend fun restored(): RestoredUser = error("unused")
            override suspend fun deleteCurrent(ownerUid: String): SdkOutcome = SdkOutcome.DELETED
            override suspend fun reauthenticate(host: DeletionUiHost, ownerUid: String): Boolean = error("unused")
            override suspend fun signIn(host: DeletionUiHost, ownerUid: String, provider: RecoveryProvider): RecoverySignIn = error("unused")
            override suspend fun signOut(ownerUid: String) = ownerUid == fence.uid
        }
        fun finalizer() = DeletionFinalizer(store, gate, settlement, transitions, auth)
        suspend fun finish(record: DeletionRecord) = finalizer().finish(record, settlement)
        fun coordinator(scope: CoroutineScope) = AccountDeletionCoordinator(
            store, gate, { fence }, object : DeletionServerApi {
                override suspend fun capture(attempt: DeletionGate.SendAttempt): Any = error("unexpected server retry")
                override suspend fun delete(snapshot: Any, send: DeletionGate.DeletionSend): Int = error("unexpected server retry")
            }, auth, transitions, DeletionServerOrdering.NONE, settlement, finalizer(), "fixture", scope
        )
        suspend fun assertContents(label: String) {
            for ((i, target) in targets.withIndex()) {
                val data = readPreferenceFile(target.file).asMap().mapKeys { it.key.name }
                val expected = when {
                    i != 2 -> mapOf(keys[i][1] to "B-original")
                    foreignSeries -> mapOf(keys[i][0] to "B", keys[i][1] to "B-series")
                    else -> emptyMap()
                }
                assertEquals("$label target $i", expected, data)
            }
        }
        suspend fun journal() = PurgeSettlementContractTest.disk(file)[DataStoreAccessEpochStore.PURGE_JOURNAL]
    }

    private suspend fun rig(body: suspend (Rig) -> Unit) {
        val r = Rig(temp.newFolder())
        try { r.open(); body(r) } finally { r.close() }
    }

    @Test fun B6_TARGET() = runBlocking {
        prepare()
        val opened = graphFile.open()
        opened.write(key("A"))
        val writer = PurgeWriterLifetime()
        val pair = BoundPreferenceFile(opened.dataStore, graphFile.file, writer)
            .inputs(opened.store, opened.dataStore, graphFile.file, owner)
        val work = GraphSelectionDeletionPurge(pair.store, pair.drain, pair.readPersisted)
        val calls = opened.dataStore.updates
        assertEquals("B6_TARGET positive", TargetOutcome.Removed, runTarget(work, issue()))
        assertEquals("B6_TARGET edits", calls + 1, opened.dataStore.updates)
        opened.write(key("A"))
        val before = opened.dataStore.updates
        val ticket = checkNotNull(issue(target = other))
        assertNull("B6_TARGET swapped", runTarget(work, ticket))
        assertEquals("B6_TARGET wrong target edits", before, opened.dataStore.updates)
    }

    @Test fun B6_REAPPEND() = runBlocking {
        for (death in listOf("before append", "failed write", "lost reply", "after append")) rig { r ->
            val d = r.deleted()
            val raw = checkNotNull(d.referencedRow())
            assertEquals("B6_REAPPEND initial positive", raw, r.journal())
            assertEquals("B6_REAPPEND initial removal", DeletionFinalizer.REQUIRED,
                r.settlement.confirm(d).filter { it.settled }.map { it.name }.toSet())
            assertNull("B6_REAPPEND saved removal", r.journal())
            if (death != "before append") {
                r.access.storage.before = death == "failed write"
                r.access.storage.afterScope = death == "lost reply"
                assertTrue("B6_REAPPEND $death landed", r.settlement.resume(d) == d)
            }
            r.reopen()
            val before = r.access.storage.writes
            assertEquals("B6_REAPPEND $death resume", d, r.settlement.resume(d))
            assertEquals("B6_REAPPEND $death single original", raw, r.journal())
            assertEquals("B6_REAPPEND $death writes", before + (if (death == "before append") 1 else 0), r.access.storage.writes)
            assertEquals("B6_REAPPEND $death same reservation", d, (r.store.read() as DeletionSnapshot.Active).record)
            assertEquals("B6_REAPPEND $death one rotation", 2, r.allocations)
            assertEquals("B6_REAPPEND $death same epochs", d.retirement!!.after,
                P3i1Settle.confirmedRead(r.access.owner).retirementObservation()?.epochs)
            assertTrue("B6_REAPPEND $death Empty", r.finish(d))
        }
    }

    @Test fun B6_REAPPEND_hashMismatch() = runBlocking {
        rig { r ->
            val current = r.deleted()
            fun path() = File(r.root, "account_deletion/v1.pb")
            r.settlement.confirm(current)
            assertEquals("B6_REAPPEND positive", current, r.settlement.resume(current))
            assertEquals("B6_REAPPEND positive raw", current.referencedRow(), r.journal())
            r.settlement.confirm(current)
            val wrong = current.copy(journalReference = "0".repeat(64))
            path().outputStream().use { DeletionFileSerializer.writeTo(DeletionFile(1, wrong), it) }
            r.reopen()
            r.settlement.resume(wrong)
            assertNull("B6_REAPPEND hash mismatch no append", r.journal())
            assertEquals("B6_REAPPEND mismatch retained", wrong, (r.store.read() as DeletionSnapshot.Active).record)
        }
    }

    @Test fun B6_REPLACED() = runBlocking {
        for (point in listOf("reference", "removal", "rebind")) rig { r ->
            if (point == "rebind") r.retainProcess()
            val originalOwner = r.settlement
            val d = r.deleted()
            var foreignBytes: ByteArray? = null
            if (point == "removal") {
                r.registration = ObligationState.PENDING
                assertFalse("B6_REPLACED pending registration", r.finish(d))
                assertNull("B6_REPLACED prior removal saved", r.journal())
                r.assertContents("B6_REPLACED before replacement")
                // This store has one owner stamp. Exercise its B-only file on replay.
                r.surfaces[2].putRaw {
                    it[stringPreferencesKey(r.keys[2][0])] = "B"
                    it[stringPreferencesKey(r.keys[2][1])] = "B-series"
                }
                r.foreignSeries = true
                foreignBytes = r.targets[2].file.readBytes()
                r.registration = ObligationState.DONE
            }
            r.reopen(replace = true, rebind = point == "rebind")
            if (point == "rebind") assertSame("B6_REPLACED same process owner", originalOwner, r.settlement)
            assertTrue("B6_REPLACED $point replacement UNKNOWN", r.journal()!!.endsWith("|UNKNOWN"))
            assertEquals("B6_REPLACED $point rebound owner", if (point == "rebind") "A" else null, r.liveOwner.load().ownerUid)
            r.holdCapability = true
            assertFalse("B6_REPLACED $point UNKNOWN cannot finish original", r.finish(d))
            assertTrue("B6_REPLACED $point keep executed", r.keepCalls > 0)
            assertEquals("B6_REPLACED $point same PID next pass", d.referencedRow(), r.journal())
            assertEquals("B6_REPLACED $point C independent", 0, r.clears)
            r.holdCapability = false
            assertTrue("B6_REPLACED $point finalizer", r.finish(d))
            r.assertContents("B6_REPLACED $point")
            foreignBytes?.let { assertArrayEquals("B6_REPLACED B file", it, r.targets[2].file.readBytes()) }
            assertEquals("B6_REPLACED $point Empty", DeletionSnapshot.Empty, r.store.read())
        }
    }

    @Test fun B6_H03_H04_unhandledRuntimeKeepsTheExactJournalOccurrence() = runBlocking {
        rig { r ->
            val row = "A|old-u||USER|SIGN_OUT"
            r.access.data.edit { it[DataStoreAccessEpochStore.PURGE_JOURNAL] = row }
            var runtime: PurgeResult = PurgeResult.Deferred("The runtime handoff is not handled")
            val asked = mutableListOf<KeepDestination>()
            val port = SettlementKeepPort { destination, _ ->
                asked += destination
                if (destination == KeepDestination.RUNTIME) runtime else PurgeResult.Completed
            }
            r.known = KnownRowKeepSettlement(port) { r.liveOwner.confirmedReadUnderExclusion() }::settle
            r.ready = true
            r.settlement = r.bind()
            val held = r.settlement.settle()
            val kept = r.journal()
            assertEquals("premise: the runtime was asked, after the disk destinations", KeepDestination.RUNTIME, asked.lastOrNull())
            assertTrue("B6_H03_H04 unhandled runtime keeps the exact journal occurrence, held=$held kept=$kept",
                held is PurgeResult.Deferred && kept == row)
            runtime = PurgeResult.Completed
            val settled = r.settlement.settle()
            assertNull("control: the same row leaves once the runtime answers, settled=$settled", r.journal())
        }
    }

    @Test fun B6_FIVE_liveOwners() = runBlocking {
        rig { r ->
            assertTrue("B6_FIVE complete operation", r.finish(r.deleted()))
            assertEquals("B6_FIVE positive clear", 1, r.clears)
        }
        for (missing in DeletionFinalizer.REQUIRED) rig { r ->
            val record = r.deleted()
            when (missing) {
                "user-purge" -> r.holdUser = true
                "capability-purge" -> r.holdCapability = true
                "push" -> r.registration = ObligationState.FAILED
                "cache" -> r.cacheState = ObligationState.PENDING
                "rc" -> r.rcState = ObligationState.FAILED
            }
            assertFalse("B6_FIVE $missing live owner", r.finish(record))
            assertEquals("B6_FIVE $missing no clear", 0, r.clears)
            assertEquals("B6_FIVE $missing still active", DeletionSnapshot.Active(record), r.store.read())
        }
    }

    @Test fun B6_PRE_RESERVE() = runBlocking {
        for (stage in listOf(null, LegacyMigrationStage.DETECTED)) rig { r ->
            for (target in r.migrations.values) {
                File(r.root, target.key).writeText("legacy")
                if (stage != null) r.stages.detect(target)
            }
            val s = r.server()
            r.access.data.edit { it[DataStoreAccessEpochStore.PURGE_JOURNAL] = "|||CAPABILITY,USER|UNKNOWN" }
            r.reopen()
            assertNull("B6_PRE_RESERVE $stage initially blocked", r.settlement.reserve(s))
            coroutineScope { r.coordinator(this).resume() }
            assertEquals("B6_PRE_RESERVE $stage four permits", 4, r.permits)
            val saved = (r.store.read() as DeletionSnapshot.Active).record
            assertNotNull("B6_PRE_RESERVE $stage reserved", saved.retirement)
            assertEquals("B6_PRE_RESERVE $stage predecessor replaced by original", saved.referencedRow(), r.journal())
            coroutineScope { r.coordinator(this).finishFirebase() }
            assertEquals("B6_PRE_RESERVE $stage terminal", 1, r.clears)
            for (target in r.migrations.values) assertEquals("B6_PRE_RESERVE $stage preserved", stage, r.stages.stage(target))
            assertEquals("B6_PRE_RESERVE $stage Empty", DeletionSnapshot.Empty, r.store.read())
            val q = checkNotNull(r.store.begin(r.fence))
            r.access.data.edit { it[DataStoreAccessEpochStore.PURGE_JOURNAL] = "|||CAPABILITY,USER|UNKNOWN" }
            val positive = r.permits
            assertFalse("B6_PRE_RESERVE requesting rejected", r.settlement.clearPredecessors(q))
            assertEquals("B6_PRE_RESERVE requesting permits", positive, r.permits)
        }
    }

    @Test fun B6_EMPTY_lostRemovalAndConfirmation() = runBlocking {
        rig { r ->
            r.access.close()
            val resource = "/fixtures/p3i1/fxi_access_epoch.legacy.preferences_pb"
            javaClass.getResourceAsStream(resource)!!.use { r.file.writeBytes(it.readBytes()) }
            val journal = DataStoreAccessEpochStore.PURGE_JOURNAL
            var loseReply = true
            var loseRead = false
            var removals = 0
            r.access = ControlStoreTestStorage(r.file) { real ->
                object : DataStore<Preferences> by real {
                    override suspend fun updateData(transform: suspend (Preferences) -> Preferences): Preferences {
                        if (loseRead) {
                            loseRead = false
                            throw java.io.IOException("lost immediate confirmation")
                        }
                        var removed = false
                        val saved = real.updateData { before ->
                            transform(before).also { removed = before[journal] != null && it[journal] == null }
                        }
                        if (removed) {
                            removals++
                            if (loseReply) {
                                loseReply = false
                                loseRead = true
                                throw java.io.IOException("lost removal reply")
                            }
                        }
                        return saved
                    }
                }
            }
            assertTrue("B6_EMPTY recovered fixture", r.access.control.recoverSchemaAbsentLegacy() is
                com.jay.fxi.data.entitlements.control.ControlSchemaUpgradeResult.Confirmed)
            r.ready = true
            r.settlement = r.bind()
            assertTrue("B6_EMPTY lost evidence", r.settlement.settle() is PurgeResult.Deferred)
            assertEquals("B6_EMPTY positive removal", 1, removals)
            assertNull("B6_EMPTY landed file", r.journal())
            assertEquals("B6_EMPTY exact plan reconfirmed", PurgeResult.Completed, r.settlement.settle())
            assertTrue("B6_EMPTY no second credit", r.settlement.settle() is PurgeResult.Deferred)
            assertEquals("B6_EMPTY no repeat removal", 1, removals)
        }
    }

    /** Commit review r1 finding 1: without its deletion record, an account-deletion row reaches no destination on either path. */
    @Test fun B6_ORDINARY_KEEP_DELETION() = runBlocking {
        for (axis in listOf("CAPABILITY", "USER")) for (cause in listOf("SIGN_OUT", "ACCOUNT_DELETION")) rig { r ->
            val row = "A|||$axis|$cause"
            r.access.data.edit { it[DataStoreAccessEpochStore.PURGE_JOURNAL] = row }
            r.ready = true
            r.settlement = r.bind()
            val files = r.targets.map { it.file.readBytes() }
            val result = withTimeout(5000) { r.settlement.settle() }
            val reached = r.keepCalls + r.destinationCalls
            if (cause == "SIGN_OUT") {
                assertTrue("control: the $axis keep-path row reaches its destinations", reached > 0)
                return@rig
            }
            assertTrue("B6_ORDINARY_KEEP_DELETION $axis held, result=$result", result is PurgeResult.Deferred)
            assertEquals("B6_ORDINARY_KEEP_DELETION $axis exact row, no removal", row, r.journal())
            assertEquals("B6_ORDINARY_KEEP_DELETION $axis no destination call", 0, reached)
            for (target in r.migrations.values) assertNull("B6_ORDINARY_KEEP_DELETION $axis stage $target", r.stages.stage(target))
            for ((i, before) in files.withIndex())
                assertArrayEquals("B6_ORDINARY_KEEP_DELETION $axis preference $i", before, r.targets[i].file.readBytes())
        }
    }

    @Test fun B6_EMPTY_WAKE() = runBlocking {
        for (early in listOf(true, false)) rig { r ->
            r.access.data.edit { it[DataStoreAccessEpochStore.PURGE_JOURNAL] = "A|retired||USER|SIGN_OUT" }
            val entered = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            r.beforeCutover = { if (entered.complete(Unit)) release.await() }
            val closed = CompletableDeferred<Unit>()
            r.released = { closed.complete(Unit) }
            val job = Job()
            val initialPasses = r.passes
            coroutineScope {
                val result = async { r.settlement.settle() }
                try {
                    withTimeout(5000) { entered.await() }
                    assertEquals("B6_EMPTY_WAKE $early first pass", initialPasses + 1, r.passes)
                    r.ready = true
                    if (early) r.signal.watch(job)
                    release.complete(Unit)
                    if (!early) {
                        closed.await()
                        assertEquals("B6_EMPTY_WAKE no progress before signal", initialPasses + 1, r.passes)
                        r.signal.watch(job)
                    }
                    assertEquals("B6_EMPTY_WAKE $early saved", PurgeResult.Completed, withTimeoutOrNull(5000) { result.await() })
                } finally { release.complete(Unit); job.cancel(); result.cancel() }
            }
            assertEquals("B6_EMPTY_WAKE $early next pass", initialPasses + 2, r.passes)
            assertNull("B6_EMPTY_WAKE $early fresh pass", r.journal())
        }
    }
}
