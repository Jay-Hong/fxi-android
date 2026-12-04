package com.jay.fxi.data.entitlements.purge

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import com.jay.fxi.admission.DeletionGate
import com.jay.fxi.data.auth.*
import com.jay.fxi.data.entitlements.*
import com.jay.fxi.data.entitlements.control.SealSourceTripwire
import com.jay.fxi.data.graph.GraphSelectionApplyResult
import com.jay.fxi.data.graph.GraphSeriesSelectionSession
import com.jay.fxi.data.local.*
import com.jay.fxi.domain.model.FreeTab
import com.jay.fxi.domain.model.GraphSelectionChange
import com.jay.fxi.domain.model.GraphSeriesSelection
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.NoSuchFileException
import java.nio.file.attribute.BasicFileAttributes
import kotlinx.coroutines.*
import org.junit.After
import org.junit.Assert.*
import org.junit.Test

internal class StoredPreferenceDeletionContractTest : DeletionPreferenceFixture() {
    private val freeGraph = checkNotNull(PurgeManifest.byId("datastore:fxi_free_graph"))
    private val freeTab = checkNotNull(PurgeManifest.byId("datastore:fxi_free_tab"))
    private val targets = listOf(graph, other, freeGraph, freeTab)
    private val files = mutableListOf<IntentStoreHarness>()

    @After fun closeTargets() = runBlocking { files.forEach { it.close() } }

    private suspend fun open(target: PurgeTarget): Surface {
        val file = File(temp.root, "${target.id.substringAfter(':')}-${files.size}.preferences_pb")
        val harness = IntentStoreHarness(file)
        files += harness
        return Surface(target, harness, harness.open())
    }

    private inner class Surface(
        val target: PurgeTarget, val harness: IntentStoreHarness, var opened: IntentStoreHarness.Opened
    ) {
        suspend fun persisted(): Preferences {
            val path = harness.file.toPath()
            val attributes = try {
                Files.readAttributes(path, BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
            } catch (_: NoSuchFileException) {
                return emptyPreferences()
            }
            require(attributes.isRegularFile)
            return PurgeSettlementContractTest.disk(harness.file)
        }

        fun work(
            data: DataStore<Preferences> = opened.dataStore,
            drain: suspend (PurgeRequest) -> Unit = {},
            read: suspend () -> Preferences = ::persisted
        ): DeletionPreferencePurge = when (target) {
            graph -> GraphSelectionDeletionPurge(opened.store, drain, read)
            other -> OwnedPreferenceDeletionPurge.forUserIntent(data, drain, read)
            freeGraph -> OwnedPreferenceDeletionPurge.forFreeGraph(data, drain, read)
            freeTab -> OwnedPreferenceDeletionPurge.forFreeTab(data, drain, read)
            else -> error("Unexpected target")
        }

        suspend fun execute(purge: DeletionPreferencePurge = work()) =
            runTarget(purge, issue(target = target), request.copy(target = target))

        suspend fun reopen(): Map<String, Any> {
            opened = harness.open()
            return opened.raw().named()
        }

        suspend fun replace(values: Map<String, Any>) = opened.putRaw { prefs ->
            prefs.clear()
            for ((name, value) in values) when (value) {
                is String -> prefs[stringPreferencesKey(name)] = value
                is Int -> prefs[intPreferencesKey(name)] = value
                else -> error("Unsupported fixture value")
            }
        }

        fun owned(uid: String = "A"): Map<String, Any> = when (target) {
            graph -> mapOf(GraphSelectionPreferencesCodec.keyName(key(uid)) to "damaged payload")
            other -> mapOf("last_selected_source_uid_$uid" to "exchange")
            freeGraph -> mapOf("owner_uid" to uid, "visible_series_NEWS" to "")
            freeTab -> mapOf("last_tab_uid_${uid.encodeToByteArray().joinToString("") { "%02x".format(it) }}" to "future")
            else -> error("Unexpected target")
        }

        suspend fun positive(label: String, purge: DeletionPreferencePurge = work()) {
            replace(owned())
            val edits = opened.dataStore.updates
            val writes = opened.storage.writes
            assertEquals("$label positive outcome", TargetOutcome.Removed, execute(purge))
            assertEquals("$label positive edit", edits + 1, opened.dataStore.updates)
            assertTrue("$label positive physical write", opened.storage.writes > writes)
        }

        suspend fun checkCase(
            label: String, original: Map<String, Any>, expected: Map<String, Any>, refused: Boolean = false,
            checkKeyOrder: Boolean = false
        ) {
            positive(label)
            replace(original)
            if (checkKeyOrder) assertEquals("$label persisted key order", original.keys.toList(), persisted().named().keys.toList())
            val edits = opened.dataStore.updates
            val writes = opened.storage.writes
            val outcome = execute()
            if (refused) assertTrue("$label refused: $outcome", outcome is TargetOutcome.Failed)
            else assertEquals("$label outcome", if (expected == original) TargetOutcome.NothingToRemove else TargetOutcome.Removed, outcome)
            val changed = original != expected
            assertEquals("$label edit", edits + (if (changed) 1 else 0), opened.dataStore.updates)
            if (!changed) assertEquals("$label physical writes", writes, opened.storage.writes)
            assertEquals("$label reopened", expected, reopen())
        }
    }

    @Test fun b6OnlyAAndLateWriter() = runBlocking {
        prepare()
        val cases = listOf(false to false, false to true, true to false)
        for (target in targets) for ((foreignOnly, freshAfter) in cases) {
            val surface = open(target)
            val opened = surface.opened
            val writer = PurgeWriterLifetime()
            val old = AuthIdentityFence("A", 1L)
            val fresh = AuthIdentityFence("A", 3L)
            val foreign = AuthIdentityFence("AB", 2L)
            val label = "B6_ONLY_A ${target.id} foreignOnly=$foreignOnly freshAfter=$freshAfter"
            val binding = BoundPreferenceFile(opened.dataStore, surface.harness.file, writer)
            val inputs = binding.inputs(opened.dataStore, opened.dataStore, surface.harness.file, old)
            val graphStore = BackupableUserIntentStore(opened.dataStore, writer)
            val tabStore = DataStoreFreeTabStore(opened.dataStore)
            val seriesStore = DataStoreFreeVisibleSeriesStore(opened.dataStore)

            suspend fun put(owner: AuthIdentityFence, value: String) {
                when (target) {
                    graph -> graphStore.writeGraphSelection(owner, key(owner.uid), selection(value))
                    freeTab -> writer.write(owner) { tabStore.remember(owner.uid, FreeTab.fromStorageValue(value)) }
                    freeGraph -> writer.write(owner) { seriesStore.remember(owner.uid, FreeTab.USD, setOf(value)) }
                    else -> writer.write(owner) {
                        opened.dataStore.edit { prefs ->
                            for ((name, _) in surface.owned(owner.uid)) {
                                prefs[stringPreferencesKey(name)] = if (name == "owner_uid") owner.uid else value
                            }
                        }
                    }
                }
            }

            val before = opened.storage.writes
            if (target != freeGraph || foreignOnly) put(foreign, FreeTab.EUR.storageValue)
            val kept = inputs.readPersisted().named()
            if (!foreignOnly) put(old, FreeTab.JPY.storageValue)
            assertTrue("$label positive physical write", opened.storage.writes > before)

            val parked = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            val delayed = launch(start = CoroutineStart.UNDISPATCHED) {
                parked.complete(Unit)
                release.await()
                put(old, FreeTab.TETHER.storageValue)
            }
            parked.await()
            val predicate = if (target == graph) GraphSelectionDeletionPurge(graphStore, inputs.drain, inputs.readPersisted)
                else surface.work(inputs.store, inputs.drain, inputs.readPersisted)
            try {
                assertEquals("$label deletion", if (foreignOnly) TargetOutcome.NothingToRemove else TargetOutcome.Removed,
                    surface.execute(predicate))
                assertEquals("$label retained keys and values", kept, inputs.readPersisted().named())
                if (freshAfter) {
                    val beforeFresh = opened.storage.writes
                    put(fresh, FreeTab.USD.storageValue)
                    assertTrue("B6_LATE_WRITER ${target.id} fresh generation wrote", opened.storage.writes > beforeFresh)
                }
                val saved = inputs.readPersisted().named()
                val writes = opened.storage.writes
                release.complete(Unit)
                delayed.join()
                assertEquals("B6_LATE_WRITER ${target.id} retired write count", writes, opened.storage.writes)
                assertEquals("B6_LATE_WRITER ${target.id} reopened", saved, surface.reopen())
            } finally {
                release.complete(Unit)
                delayed.join()
            }
        }
    }

    @Test fun b6DrainsAStartedEditBeforeReading() = runBlocking {
        prepare()
        val surface = open(other)
        val writer = PurgeWriterLifetime()
        val owner = AuthIdentityFence("A", 1L)
        val opened = surface.opened
        val file = surface.harness.file
        val inputs = BoundPreferenceFile(opened.dataStore, file, writer).inputs(opened.dataStore, opened.dataStore, file, owner)
        var reads = 0
        val read: suspend () -> Preferences = { reads++; inputs.readPersisted() }
        read()
        assertEquals("B6_LATE_WRITER positive reader count", 1, reads)
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val store = object : LastSelectedBankStore {
            override suspend fun read(uid: String): String? = error("unexpected bank read")
            override suspend fun verifyReadable() = Unit
            override suspend fun remember(uid: String, bankCode: String) {
                opened.dataStore.edit {
                    entered.complete(Unit)
                    release.await()
                    it[stringPreferencesKey("last_selected_bank_owner_uid")] = uid
                    it[stringPreferencesKey("last_selected_bank")] = bankCode
                }
            }
        }
        val writerScope = CoroutineScope(coroutineContext + SupervisorJob(coroutineContext.job))
        val memory = LastSelectedBankMemory(store, Dispatchers.Unconfined, writerScope, writer) { throw it }
        memory.acceptAddedBank(owner, "started")
        entered.await()
        writerScope.cancel()
        val drained = async(start = CoroutineStart.UNDISPATCHED) { inputs.drain(request.copy(target = other)) }
        val work = surface.work(inputs.store, inputs.drain, read)
        val ticket = issue(target = other)
        val deletion = async(start = CoroutineStart.UNDISPATCHED) {
            runTarget(work, ticket, request.copy(target = other))
        }
        try {
            assertFalse("B6_LATE_WRITER drain waits for physical edit", drained.isCompleted)
            assertEquals("B6_LATE_WRITER drain before first persisted read", 1, reads)
            release.complete(Unit)
            assertEquals("B6_LATE_WRITER positive drained deletion", TargetOutcome.Removed, deletion.await())
            assertEquals("B6_LATE_WRITER positive persisted reads", 3, reads)
            assertTrue("B6_LATE_WRITER physical edit and delete", opened.storage.writes >= 2)
        } finally {
            release.complete(Unit)
            writerScope.coroutineContext.job.join()
        }
    }

    @Test fun b6BenchmarkPreSignInWriterSharesSelectionBoundary() = runBlocking {
        val surface = open(graph)
        val writer = PurgeWriterLifetime()
        val store = BackupableUserIntentStore(surface.opened.dataStore, writer)
        val write: suspend (AuthIdentityFence, GraphSelectionKey, GraphSeriesSelection) -> GraphSelectionWriteResult =
            store::writeGraphSelection
        // The frozen S5 seeder's call: the unfenced write, which the store runs through the same lifetime as generation 0.
        val seed: suspend (GraphSelectionKey, GraphSeriesSelection) -> GraphSelectionWriteResult = store::writeGraphSelection
        val owner = AuthIdentityFence("fixture-owner", 0L)
        val key = key(owner.uid)
        assertEquals("B6_LATE_WRITER benchmark positive", GraphSelectionWriteResult.Committed,
            seed(key, selection("seed")))
        val parked = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val old = async(start = CoroutineStart.UNDISPATCHED) {
            parked.complete(Unit)
            release.await()
            seed(key, selection("old"))
        }
        try {
            parked.await()
            writer.closeAndDrain(AuthIdentityFence(owner.uid, 1L))
            assertEquals("B6_LATE_WRITER benchmark fresh", GraphSelectionWriteResult.Committed,
                write(AuthIdentityFence(owner.uid, 3L), key, selection("fresh")))
            val writes = surface.opened.storage.writes
            release.complete(Unit)
            assertTrue("B6_LATE_WRITER benchmark old refused", old.await() is GraphSelectionWriteResult.NotCommitted)
            assertEquals("B6_LATE_WRITER benchmark retired physical writes", writes, surface.opened.storage.writes)
            surface.reopen()
            assertEquals("B6_LATE_WRITER benchmark reopened", selection("fresh"),
                (surface.opened.store.readGraphSelection(key) as GraphSelectionReadResult.Present).record.selection)
        } finally {
            release.complete(Unit)
        }
    }

    @Test fun b6PairRejectsDifferentStoreOrFile() = runBlocking {
        val first = open(other)
        val second = open(other)
        val store = first.opened.dataStore
        val path = first.harness.file
        val binding = BoundPreferenceFile(store, path, PurgeWriterLifetime())
        val owner = AuthIdentityFence("A", 1L)
        assertSame("B6_LATE_WRITER paired store positive", store, binding.inputs(store, store, path, owner).store)
        assertTrue("B6_LATE_WRITER different file rejected",
            runCatching { binding.inputs(store, store, second.harness.file, owner) }.exceptionOrNull() is IllegalArgumentException)
        assertTrue("B6_LATE_WRITER different store rejected",
            runCatching { binding.inputs(store, second.opened.dataStore, path, owner) }.exceptionOrNull() is IllegalArgumentException)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test fun b6BankReadQueuedBeforeRetirement() = kotlinx.coroutines.test.runTest {
        val surface = open(other)
        val opened = surface.opened
        val bankOwner = stringPreferencesKey("last_selected_bank_owner_uid")
        val bank = stringPreferencesKey("last_selected_bank")
        val old = AuthIdentityFence("bank-lifetime-test", 1L)
        val fresh = AuthIdentityFence(old.uid, 3L)
        val foreign = "bank-fixture"
        var reads = 0

        val freshWrite = CompletableDeferred<Unit>()
        val store = object : LastSelectedBankStore {
            override suspend fun read(uid: String): String? {
                reads++
                return opened.dataStore.edit { prefs ->
                    if (prefs[bankOwner] != uid) {
                        prefs.remove(bankOwner)
                        prefs.remove(bank)
                    }
                }[bank]
            }
            override suspend fun remember(uid: String, bankCode: String) {
                opened.dataStore.edit { prefs ->
                    prefs[bankOwner] = uid
                    prefs[bank] = bankCode
                }
                if (uid == fresh.uid) freshWrite.complete(Unit)
            }
            override suspend fun verifyReadable() = Unit
        }
        val writerScope = CoroutineScope(backgroundScope.coroutineContext + kotlinx.coroutines.test.StandardTestDispatcher(testScheduler))
        val writer = PurgeWriterLifetime()
        val inputs = BoundPreferenceFile(opened.dataStore, surface.harness.file, writer)
            .inputs(opened.dataStore, opened.dataStore, surface.harness.file, old)
        val memory = LastSelectedBankMemory(store, Dispatchers.Unconfined, writerScope, writer) { throw it }
        store.remember(foreign, "fixture")
        val before = opened.storage.writes
        memory.prepare(AuthIdentityFence(old.uid, 0L))
        assertEquals("B6_LATE_WRITER bank read positive invocation", 1, reads)
        assertTrue("B6_LATE_WRITER bank read positive edit", opened.storage.writes > before)

        store.remember(foreign, "kept")
        val queued = async(start = CoroutineStart.UNDISPATCHED) { memory.prepare(old) }
        inputs.drain(request.copy(target = other,
            namespace = request.namespace.copy(ownerUid = old.uid)))
        val writes = opened.storage.writes
        queued.await()
        assertEquals("B6_LATE_WRITER bank queued read count", 1, reads)
        assertEquals("B6_LATE_WRITER bank queued read edits", writes, opened.storage.writes)
        assertEquals("B6_LATE_WRITER bank persisted after retired read",
            mapOf(bankOwner.name to foreign, bank.name to "kept"), inputs.readPersisted().named())
        memory.acceptAddedBank(fresh, "fresh")
        // A prepare for another revision would itself edit the file. Instead let the worker run
        // and wait for its real store's acknowledgement before independently reopening the file.
        freshWrite.await()
        assertEquals("B6_LATE_WRITER bank reopened", mapOf(bankOwner.name to fresh.uid, bank.name to "fresh"), surface.reopen())
    }

    private fun Preferences.named() = asMap().mapKeys { it.key.name }

    @Test fun requestMatrix() = runBlocking {
        prepare()
        val damaged = PurgeJournalCodec.decode("broken")
        assertEquals("B01_NO_IO widened", JournalEntry.Owed(PurgeJournalCodec.WIDENED, PurgeCause.UNKNOWN), damaged)
        val legacy = row.substringBeforeLast('|')
        assertEquals("B01_NO_IO legacy", JournalEntry.Owed(ns.pending, PurgeCause.UNKNOWN), PurgeJournalCodec.decode(legacy))
        for (target in targets) {
            val s = open(target)
            var reads = 0
            var drains = 0
            val work = s.work(drain = { drains++ }, read = { reads++; s.persisted() })
            val label = "B01_NO_IO ${target.id}"
            s.positive(label, work)
            assertEquals("$label positive reads", 2, reads)
            assertEquals("$label positive drain", 1, drains)
            val original = s.owned()
            s.replace(original)
            val edits = s.opened.dataStore.updates
            val writes = s.opened.storage.writes
            val req = request.copy(target = target)
            val ticket = checkNotNull(issue(target = target)) { "$label issue" }
            assertNull("$label capability ticket", issue(target = target, axis = cap))
            suspend fun refuse(case: String, r: PurgeRequest, t: DeletionAuthorizationSource.Ticket? = ticket, raw: String = row) {
                assertNull("$label $case result", runTarget(work, t, r, raw))
                assertEquals("$label $case reads", 2, reads)
                assertEquals("$label $case drains", 1, drains)
                assertEquals("$label $case edits", edits, s.opened.dataStore.updates)
                assertEquals("$label $case writes", writes, s.opened.storage.writes)
                assertEquals("$label $case disk", original, s.persisted().named())
            }
            for (axis in both) for (cause in PurgeCause.entries) {
                if (axis != user || cause != req.cause) refuse("$axis $cause", req.copy(scope = axis, cause = cause))
                val aggregate = ManifestScopePurger(emptyMap(), listOf(target), { cause })
                val result = if (axis == user) aggregate.purgeUserScope(ns) else aggregate.purgeCapabilityScope(ns)
                if (axis == user && cause == req.cause) assertTrue("$label $axis $cause outstanding", result is PurgeResult.Deferred)
                else assertEquals("$label $axis $cause N/A", PurgeResult.Completed, result)
            }
            for (foreign in targets - target) refuse("ticket ${foreign.id}", req, checkNotNull(issue(target = foreign)) { "$label issue ${foreign.id}" })
            refuse("metadata", req.copy(target = target.copy(note = "forged")))
            refuse("owner", req.copy(namespace = ns.copy(ownerUid = "AB")))
            refuse("missing", req, null)
            for (raw in listOf(legacy, "broken")) {
                val decoded = PurgeJournalCodec.decode(raw) as JournalEntry.Owed
                refuse(raw, req, raw = raw)
                refuse("decoded $raw", req.copy(cause = decoded.cause, namespace = ns.copy(pending = decoded.pending)))
                seed(raw)
                assertNull("$label issue $raw", issue(raw, target = target))
                seed(row)
            }
            assertEquals("$label reopened", original, s.reopen())
        }
    }

    @Test fun graphOwnedKeys() = runBlocking {
        prepare()
        val s = open(graph)
        for (audience in GraphSelectionAudience.entries) for (tab in listOf("usd", "future/tab")) {
            for (uid in listOf("A", "AB")) {
                assertEquals("B02_GRAPH_KEYS seed $uid $audience $tab", GraphSelectionWriteResult.Committed,
                    s.opened.store.writeGraphSelection(key(uid, tab, audience), selection(tab)))
            }
        }
        val valid = s.opened.raw().named()
        val kept = valid.filterKeys { GraphSelectionPreferencesCodec.keyFromName(it).uid == "AB" }.toMutableMap()
        val damaged = mutableMapOf<String, Any>()
        for (uid in listOf("A", "AB")) {
            val opposite = if (uid == "A") "AB" else "A"
            val foreignPayload = GraphSelectionPreferencesCodec.encode(
                GraphSelectionRecord(1, opposite, GraphSelectionAudience.PREMIUM, "wrong owner", emptySet(), emptySet())
            )
            for ((tab, payload) in mapOf("invalid" to "{", "numeric" to 7, "wrong owner" to foreignPayload)) {
                val name = GraphSelectionPreferencesCodec.keyName(key(uid, tab))
                damaged[name] = payload
                if (uid == "AB") kept[name] = payload
            }
        }
        kept["graph_selection_extra"] = 42
        s.replace(valid + damaged + ("graph_selection_extra" to 42))
        assertEquals("B02_GRAPH_KEYS outcome", TargetOutcome.Removed, s.execute())
        assertEquals("B02_GRAPH_KEYS reopened", kept, s.reopen())
    }

    @Test fun graphUnknownTail() = runBlocking {
        prepare()
        val s = open(graph)
        for (owner in listOf("A", "AB")) for (name in listOf(
            "graph_selection", "graph_selection/v2/QQ/free/dA", "graph_selection/v1/QR/free/dA", "graph_selection/v1/QQ/new/dA"
        )) {
            val original = s.owned(owner) + (name to "future")
            s.checkCase("B03_GRAPH_UNKNOWN $owner $name", original, original, refused = true, checkKeyOrder = true)
        }
    }

    @Test fun mixedIntentOwners() = runBlocking {
        prepare()
        val s = open(other)
        val sources = mapOf("last_selected_source_uid_A" to "", "last_selected_source_uid_AB" to "two",
            "last_selected_source_uid_한/_이" to "three")
        for (rate in listOf("A", "AB")) for (axes in listOf(emptyMap(), mapOf("rate_row_order_FX_BANKS" to ""),
            mapOf("rate_row_hidden_TETHER_EXCHANGES" to ""), mapOf("rate_row_hidden_FX_BANKS" to "x", "rate_row_order_TETHER_EXCHANGES" to "y"))) {
            val bank = if (rate == "A") "AB" else "A"
            val rows = axes + ("rate_row_owner_uid" to rate)
            val pair = mapOf("last_selected_bank_owner_uid" to bank, "last_selected_bank" to "")
            s.checkCase("B04_MIXED_KEYS $rate $axes", sources + rows + pair,
                (sources - "last_selected_source_uid_A") + (if (rate == "A") pair else rows))
        }
    }

    @Test fun ambiguousIntent() = runBlocking {
        prepare()
        val s = open(other)
        for (bad in listOf(mapOf("rate_row_order_FX_BANKS" to ""), mapOf("last_selected_bank" to "x"),
            mapOf("last_selected_bank_owner_uid" to "A"), mapOf("rate_row_owner_uid" to " "),
            mapOf("last_selected_bank_owner_uid" to " ", "last_selected_bank" to "x"),
            mapOf("rate_row_owner_uid" to 1), mapOf("last_selected_source_uid_B" to 1),
            mapOf("last_selected_bank_owner_uid" to "AB", "last_selected_bank" to 2),
            mapOf("rate_row_owner_uid" to "A", "rate_row_hidden_FX_BANKS" to 3),
            mapOf("last_selected_source_uid_" to ""), mapOf("last_selected_source_uid_ " to ""),
            mapOf("rate_row_owner_uid" to "A", "rate_row_hidden_FUTURE" to ""), mapOf("future" to ""),
            mapOf("last_selected_bank_owner_uid_extra" to "AB"))) {
            val original = s.owned() + bad
            s.checkCase("B05_INTENT_ATOMIC $bad", original, original, refused = true)
        }
    }

    @Test fun freeGraphOwnership() = runBlocking {
        prepare()
        val s = open(freeGraph)
        s.checkCase("B06_GRAPH_SCHEMA empty", emptyMap(), emptyMap())
        for (uid in listOf("A", "AB")) for (values in listOf(emptyMap(), FreeTab.entries.associate { "visible_series_${it.storageValue}" to "" })) {
            val original = values + ("owner_uid" to uid)
            s.checkCase("B06_GRAPH_SCHEMA $uid $values", original, if (uid == "A") emptyMap() else original)
        }
        for (bad in listOf(mapOf("visible_series_NEWS" to ""), mapOf("owner_uid" to ""), mapOf("owner_uid" to 1),
            s.owned() + ("visible_series_USD" to 7), s.owned() + ("visible_series_FUTURE" to ""),
            s.owned() + ("future" to "x"), s.owned("AB") + ("future" to "x"))) {
            s.checkCase("B06_GRAPH_SCHEMA $bad", bad, bad, refused = true)
        }
    }

    @Test fun tabCoexistence() = runBlocking {
        prepare()
        val s = open(freeTab)
        for (legacyOwner in listOf("A", "AB")) {
            val writer = DataStoreFreeTabStore(s.opened.dataStore)
            for (uid in listOf("A", "AB", "한/_이")) writer.remember(uid, FreeTab.JPY)
            val current = s.opened.raw().named() + ("last_tab_uid_4142" to "unknown current")
            val legacy = mapOf("owner_uid" to legacyOwner, "last_tab" to "unknown legacy")
            s.replace(current + legacy + ("last_tab_uid_41" to "unknown retired"))
            assertEquals("B07_TAB_KEYS $legacyOwner result", TargetOutcome.Removed, s.execute())
            assertEquals("B07_TAB_KEYS $legacyOwner reopened",
                (current - "last_tab_uid_41") + (if (legacyOwner == "AB") legacy else emptyMap()), s.reopen())
        }
    }

    @Test fun tabUnknown() = runBlocking {
        prepare()
        val s = open(freeTab)
        // Exercise the selector directly with a blank UID and one that does not round-trip through UTF-8.
        s.replace(s.owned())
        val snapshot = s.persisted()
        val select = Class.forName("com.jay.fxi.data.entitlements.purge.OwnedPreferenceDeletionPurgeKt")
            .getDeclaredMethod("freeTabKeys", Preferences::class.java, String::class.java)
            .apply { isAccessible = true }
        assertEquals("B08_TAB_REFUSE valid requested UID", listOf("last_tab_uid_41"),
            select.invoke(null, snapshot, "A"))
        for ((name, uid) in listOf("blank" to " ", "unpaired surrogate" to 0xD800.toChar().toString())) {
            val failure = runCatching { select.invoke(null, snapshot, uid) }.exceptionOrNull()?.cause
            assertTrue("B08_TAB_REFUSE $name requested UID",
                failure is IllegalArgumentException && failure.message == "Invalid requested tab owner")
        }
        for (bad in listOf(mapOf("owner_uid" to "A"), mapOf("last_tab" to "USD"), mapOf("owner_uid" to " ", "last_tab" to ""),
            mapOf("owner_uid" to 1, "last_tab" to ""), mapOf("owner_uid" to "AB", "last_tab" to 1),
            mapOf("last_tab_uid_4142" to 2), mapOf("future" to ""), mapOf("last_tab_extra" to "future")) +
            listOf("", "4", "4A", "ff", "c080", "20").map { mapOf("last_tab_uid_$it" to "") }) {
            val original = s.owned() + bad
            s.checkCase("B08_TAB_REFUSE $bad", original, original, refused = true)
        }
    }

    private fun singleTargetDriver(
        attempt: suspend (PurgeSettlementEngine.LineWork, PurgeNamespace) -> TargetOutcome?
    ) = P3i1Settle.Purgers { line ->
        UserScopePurger { namespace ->
            when (val outcome = attempt(line, namespace)) {
                TargetOutcome.Removed, TargetOutcome.NothingToRemove -> PurgeResult.Completed
                is TargetOutcome.Failed -> PurgeResult.Failed(outcome.cause ?: IllegalStateException(outcome.reason))
                null -> PurgeResult.Deferred("missing ticket")
            }
        } to CapabilityScopePurger { PurgeResult.Completed }
    }

    private suspend fun confirmCompletionCounter(label: String) {
        val before = accessOwner.store.storage.writes
        val completed = P3i1Settle.Purgers {
            UserScopePurger { PurgeResult.Completed } to CapabilityScopePurger { PurgeResult.Completed }
        }
        assertEquals("$label positive save", PurgeSettlementEngine.Confirmation.SAVED,
            P3i1Settle.once(accessOwner.owner, completed).confirmation)
        assertTrue("$label positive completion write", accessOwner.store.storage.writes > before)
        seed(row)
    }

    @Test fun persistedAndAtomic() = runBlocking {
        prepare()
        confirmCompletionCounter("B09_DISK")
        for (target in targets) {
            val label = "B09_DISK ${target.id}"
            val s = open(target)
            val first = s.execute()
            val firstEdits = s.opened.dataStore.updates
            val firstWrites = s.opened.storage.writes
            val created = s.harness.file.exists()
            s.positive(label)
            assertEquals("$label never created", TargetOutcome.NothingToRemove, first)
            assertFalse("$label created file", created)
            assertEquals("$label first edits", 0, firstEdits)
            assertEquals("$label first writes", 0, firstWrites)

            if (target != graph) for (unknown in listOf(false, true)) {
                val race = "B09_RESELECT ${target.id} unknown=$unknown"
                s.positive(race)
                s.replace(s.owned())
                val replacement = if (unknown) s.owned() + ("future" to "x") else s.owned("AB")
                val entered = CompletableDeferred<Unit>()
                val release = CompletableDeferred<Unit>()
                val data = object : DataStore<Preferences> by s.opened.dataStore {
                    override suspend fun updateData(transform: suspend (Preferences) -> Preferences): Preferences {
                        entered.complete(Unit)
                        release.await()
                        return s.opened.dataStore.updateData(transform)
                    }
                }
                var reads = 0
                val pending = async {
                    s.execute(s.work(data = data, read = { reads++; s.persisted() }))
                }
                val commitWrites = try {
                    withTimeout(10_000) { entered.await() }
                    s.replace(replacement)
                    s.opened.storage.writes
                } finally {
                    release.complete(Unit)
                }
                val outcome = pending.await()
                if (unknown) assertTrue("$race refuses", outcome is TargetOutcome.Failed)
                else assertEquals("$race other owner", TargetOutcome.NothingToRemove, outcome)
                assertEquals("$race persisted reads", if (unknown) 1 else 2, reads)
                assertEquals("$race deletion writes", commitWrites, s.opened.storage.writes)
                assertEquals("$race reopened", replacement, s.reopen())
            }

            for (stage in listOf("cache ahead", "before commit", "before rename", "after commit", "post read", "post assertion", "post present", "post present after empty edit")) {
                val saved = accessOwner.store.storage.writes
                s.replace(s.owned())
                when (stage) {
                    "cache ahead" -> {
                        s.opened.storage.failAfterWrite = true
                        assertTrue("$label cache setup", runCatching { s.replace(emptyMap()) }.isFailure)
                        assertTrue("$label cache serves absence", s.opened.raw().asMap().isEmpty())
                        assertEquals("$label disk still owned", s.owned(), s.persisted().named())
                        s.opened.dataStore.failBeforeUpdate = true
                    }
                    "before commit" -> s.opened.dataStore.failBeforeUpdate = true
                    "before rename" -> s.opened.storage.failAfterWrite = true
                    "after commit" -> s.opened.dataStore.failAfterUpdate = true
                }
                var reads = 0
                val work = s.work(read = {
                    if (++reads == 2) when (stage) {
                        "post read" -> throw IOException("injected post read")
                        "post assertion" -> throw AssertionError("injected post assertion")
                        "post present", "post present after empty edit" -> s.replace(s.owned())
                    }
                    val snapshot = s.persisted()
                    if (stage == "post present after empty edit" && reads == 1) s.replace(s.owned("AB"))
                    snapshot
                })
                var result: TargetOutcome? = null
                val driver = singleTargetDriver { line, namespace ->
                    runTarget(work, issue(line.raw, target = target), request.copy(target = target, namespace = namespace),
                        line.raw).also { result = it }
                }
                val run = P3i1Settle.once(accessOwner.owner, driver)
                assertTrue("$label $stage Failed: $result", result is TargetOutcome.Failed)
                assertTrue("$label $stage user failure", run.results.single { it.axis == user }.result is PurgeResult.Failed)
                val failure = result as TargetOutcome.Failed
                if (stage.startsWith("post present")) {
                    assertEquals("$label $stage reason", "Preference deletion did not confirm absence", failure.reason)
                } else if (stage == "post assertion") {
                    assertEquals("$label post assertion reason", "Preference storage failed", failure.reason)
                    assertTrue("$label post assertion cause", failure.cause is AssertionError)
                } else {
                    val message = when (stage) {
                        "post read" -> "injected post read"
                        "after commit" -> "injected after the delegate returned"
                        "before rename" -> "injected after the write block, before the rename"
                        else -> "injected before the delegate"
                    }
                    assertTrue("$label $stage cause", PurgeAdapterContract.chainHas(failure.cause, IOException::class.java, message))
                }
                val expected = if (stage in listOf("post read", "post assertion", "after commit")) emptyMap() else s.owned()
                assertEquals("$label $stage completion writes", saved, accessOwner.store.storage.writes)
                if (stage == "after commit") {
                    // A retry after an uncertain return needs a new ticket and its own disk evidence.
                    assertEquals("$label uncertain file", emptyMap<String, Any>(), s.persisted().named())
                    val attempts = s.opened.dataStore.updates
                    val physical = s.opened.storage.writes
                    restart()
                    assertEquals("$label uncertain retry", TargetOutcome.NothingToRemove, s.execute())
                    assertEquals("$label uncertain retry edits", attempts, s.opened.dataStore.updates)
                    assertEquals("$label uncertain retry writes", physical, s.opened.storage.writes)
                }
                assertEquals("$label $stage file", expected, s.reopen())
                assertEquals("$label $stage row", row, journal())
            }
            s.positive(label)
            restart()
            val edits = s.opened.dataStore.updates
            val writes = s.opened.storage.writes
            assertEquals("$label reissued", TargetOutcome.NothingToRemove, s.execute())
            assertEquals("$label retry edits", edits, s.opened.dataStore.updates)
            assertEquals("$label retry writes", writes, s.opened.storage.writes)
            assertEquals("$label retry file", emptyMap<String, Any>(), s.reopen())
        }
    }

    @Test fun drainBeforeStorage() = runBlocking {
        prepare()
        confirmCompletionCounter("B10_DRAIN")
        for (target in targets) withTimeout(30_000) {
            val s = open(target)
            val label = "B10_DRAIN ${target.id}"
            var reads = 0
            val read: suspend () -> Preferences = { reads++; s.persisted() }
            s.positive(label, s.work(read = read))
            assertEquals("$label positive reads", 2, reads)
            val entered = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            val draining = CompletableDeferred<Unit>()
            val sessions = mutableListOf<GraphSeriesSelectionSession>()
            val jobs = mutableListOf<Deferred<*>>()
            var late: suspend () -> Unit = {}
            if (target == graph) {
                val decorated = object : GraphSelectionStore by s.opened.store {
                    override suspend fun writeGraphSelection(
                        owner: AuthIdentityFence, key: GraphSelectionKey, selection: GraphSeriesSelection
                    ): GraphSelectionWriteResult {
                        entered.complete(Unit)
                        release.await()
                        return s.opened.store.writeGraphSelection(owner, key, selection)
                    }
                }
                val bindings = listOf("usd", "jpy").map { tab ->
                    val session = GraphSeriesSelectionSession(decorated, GraphSelectionAudience.PREMIUM, tab, this, Dispatchers.Default)
                    sessions += session
                    val binding = checkNotNull(session.bind(owner)) { "$label bind $tab" }
                    session.restore(binding)
                    binding
                }
                jobs += async { sessions.first().apply(bindings.first()) { GraphSelectionChange.Replace(selection("accepted")) } }
                entered.await()
                val queued = async(start = CoroutineStart.UNDISPATCHED) {
                    sessions.first().apply(bindings.first()) { GraphSelectionChange.Replace(selection("queued")) }
                }
                jobs += queued
                late = {
                    assertEquals("$label queued", GraphSelectionApplyResult.StaleBinding, queued.await())
                    for ((session, binding) in sessions.zip(bindings)) {
                        assertEquals("$label closed ${binding.key.tab}", GraphSelectionApplyResult.StaleBinding,
                            session.apply(binding) { GraphSelectionChange.Replace(selection("late")) })
                        assertNull("$label no rebind ${binding.key.tab}", session.bind(owner))
                    }
                }
            } else {
                jobs += async {
                    s.opened.dataStore.edit { prefs ->
                        entered.complete(Unit)
                        release.await()
                        for ((name, value) in s.owned()) prefs[stringPreferencesKey(name)] = value as String
                    }
                }
                entered.await()
            }
            val purge = s.work(drain = {
                coroutineScope {
                    sessions.forEach { launch(start = CoroutineStart.UNDISPATCHED) { it.close() } }
                    draining.complete(Unit)
                    jobs.awaitAll()
                }
            }, read = read)
            val ticket = issue(target = target)
            val edits = s.opened.dataStore.updates
            val physical = s.opened.storage.writes
            val pending = async(start = CoroutineStart.UNDISPATCHED) { runTarget(purge, ticket, request.copy(target = target)) }
            try {
                assertTrue("$label entered drain", draining.isCompleted)
                assertFalse("$label waits", pending.isCompleted)
                assertEquals("$label pre-release reads", 2, reads)
                assertEquals("$label pre-release edits", edits, s.opened.dataStore.updates)
                assertEquals("$label pre-release physical writes", physical, s.opened.storage.writes)
            } finally {
                release.complete(Unit)
            }
            assertEquals("$label result", TargetOutcome.Removed, pending.await())
            late()
            assertEquals("$label reopened", emptyMap<String, Any>(), s.reopen())

            val writes = accessOwner.store.storage.writes
            for (failure in listOf(IOException("drain"), CancellationException("inner"), AssertionError("drain assertion"))) {
                var result: TargetOutcome? = null
                val driver = singleTargetDriver { line, namespace ->
                    val failing = s.work(drain = { throw failure })
                    runTarget(failing, issue(line.raw, target = target), request.copy(target = target, namespace = namespace),
                        line.raw).also { result = it }
                }
                val run = runCatching { P3i1Settle.once(accessOwner.owner, driver) }.getOrNull()
                val failed = result as? TargetOutcome.Failed
                assertTrue("$label ${failure.javaClass.simpleName} drain failure", failed?.cause === failure)
                assertTrue("$label ${failure.javaClass.simpleName} user failure", run?.results?.single { it.axis == user }?.result is PurgeResult.Failed)
            }
            var caught: CancellationException? = null
            val stop = CancellationException("caller after access")
            val valid = issue(target = target)
            launch {
                val caller = currentCoroutineContext()
                val locked = DeletionPreferenceAccess { use ->
                    access.withCurrentObservation(use)
                    caller.cancel(stop)
                }
                val driver = singleTargetDriver { line, namespace ->
                    try {
                        runTarget(s.work(), valid, request.copy(target = target, namespace = namespace), line.raw, locked)
                    } catch (cancelled: CancellationException) {
                        caught = cancelled
                        throw cancelled
                    }
                }
                try {
                    P3i1Settle.once(accessOwner.owner, driver)
                } catch (_: CancellationException) {
                    // The assertion below observes cancellation at the target boundary.
                }
            }.join()
            assertTrue("$label caller cancellation", PurgeAdapterContract.chainHas(caught, CancellationException::class.java, stop.message!!))
            assertEquals("$label completion writes", writes, accessOwner.store.storage.writes)
            assertEquals("$label row", row, journal())
        }
    }

    @Test fun settleFourTargets() = runBlocking {
        val previous = "B|older||USER"
        val next = "C||earlier|CAPABILITY"
        val original = "$previous\n$row\n$next"
        prepare(original)
        record = checkNotNull(records.startSdk(record, owner))
        record = checkNotNull(records.sdkResult(record, record, true))
        val surfaces = targets.associateWith { open(it) }
        var missing: PurgeTarget? = freeTab
        var capability: PurgeResult = PurgeResult.Deferred("still owed")
        val outcomes = mutableMapOf<String, TargetOutcome?>()
        suspend fun settle(manifest: List<PurgeTarget>, failSave: Boolean = false): P3i1Settle.Run {
            outcomes.clear()
            val purgers = P3i1Settle.Purgers { line ->
                val userPurger = UserScopePurger { namespace ->
                    if (line.raw != row) return@UserScopePurger PurgeResult.Deferred("keep neighbour")
                    val adapters = mutableMapOf<String, PurgeTargetAdapter>()
                    for ((target, surface) in surfaces) {
                        val ticket = if (target == missing) null else issue(line.raw, target = target)
                        val req = PurgeRequest(target, user, checkNotNull(line.cause), namespace)
                        if (ticket == null) {
                            outcomes[target.id] = runTarget(surface.work(), null, req, line.raw)
                            assertNull("B11_ROW ${target.id} missing ticket", outcomes[target.id])
                        } else {
                            adapters[target.id] = PurgeTargetAdapter { actual ->
                                assertEquals("B11_ROW ${target.id} request", req, actual)
                                checkNotNull(runTarget(surface.work(), ticket, actual, line.raw)).also { outcomes[target.id] = it }
                            }
                        }
                    }
                    ManifestScopePurger(adapters, manifest, { checkNotNull(line.cause) },
                        { DeletionAuthorization(record.ownerUid, record.operationId, true) }).purgeUserScope(namespace)
                }
                userPurger to CapabilityScopePurger { if (line.raw == row) capability else PurgeResult.Deferred("keep neighbour") }
            }
            return P3i1Settle.once(accessOwner.owner, purgers, beforeApply = { accessOwner.store.storage.before = failSave })
        }
        fun userResult(run: P3i1Settle.Run) = run.results.single { it.raw == row && it.axis == user }.result
        for (surface in surfaces.values) surface.replace(surface.owned())
        val partial = settle(targets)
        assertTrue("B11_ROW three successes", userResult(partial) is PurgeResult.Deferred)
        assertEquals("B11_ROW per-target tickets", targets.associate { it.id to
            if (it == missing) null else TargetOutcome.Removed }, outcomes)
        assertEquals("B11_ROW missing ticket", original, journal())
        val failing = surfaces.getValue(graph)
        failing.replace(failing.owned())
        failing.opened.dataStore.failBeforeUpdate = true
        val failed = settle(targets)
        assertTrue("B11_ROW failure outranks missing", userResult(failed) is PurgeResult.Failed)
        assertEquals("B11_ROW failed and missing", setOf(graph.id, freeTab.id),
            outcomes.filterValues { it == null || it is TargetOutcome.Failed }.keys)
        assertEquals("B11_ROW failed", original, journal())
        missing = null
        val all = settle(targets)
        assertEquals("B11_ROW four successes", PurgeResult.Completed, userResult(all))
        assertTrue("B11_ROW capability still owed", all.results.single { it.raw == row && it.axis == cap }.result is PurgeResult.Deferred)
        assertEquals("B11_ROW incomplete axes", original, journal())
        capability = PurgeResult.Completed
        assertTrue("B11_ROW other manifest obligations", userResult(settle(PurgeManifest.TARGETS)) is PurgeResult.Deferred)
        assertEquals("B11_ROW full manifest", original, journal())
        val unsaved = settle(targets, failSave = true)
        assertEquals("B11_ROW unsaved axes", PurgeResult.Completed, userResult(unsaved))
        assertNotEquals("B11_ROW unsaved", PurgeSettlementEngine.Confirmation.SAVED, unsaved.confirmation)
        assertEquals("B11_ROW unsaved journal", original, journal())
        val saved = settle(targets)
        assertEquals("B11_ROW confirmed", PurgeSettlementEngine.Confirmation.SAVED, saved.confirmation)
        assertEquals("B11_ROW neighbours", "$previous\n$next", journal())
        val terminalPoints = mutableListOf<String>()
        val gate = DeletionGate().apply { observe = { terminalPoints += it } }
        val purges = saved.results.filter { it.raw == row && it.result == PurgeResult.Completed }.map {
            Obligation(if (it.axis == user) "user-purge" else "capability-purge", ObligationState.DONE)
        }
        assertEquals("B11_ROW terminal purge evidence", setOf("user-purge", "capability-purge"), purges.map { it.name }.toSet())
        val transitions = object : OwnedAuthTransitions {
            override suspend fun <T> run(block: suspend () -> T): T = error("B11_ROW unexpected auth lease")
        }
        val auth = object : DeletionAuthPort {
            override suspend fun restored(): RestoredUser = error("B11_ROW auth")
            override suspend fun deleteCurrent(ownerUid: String): SdkOutcome = error("B11_ROW auth")
            override suspend fun reauthenticate(host: DeletionUiHost, ownerUid: String): Boolean = error("B11_ROW auth")
            override suspend fun signIn(host: DeletionUiHost, ownerUid: String, provider: RecoveryProvider): RecoverySignIn = error("B11_ROW auth")
            override suspend fun signOut(ownerUid: String): Boolean = error("B11_ROW auth")
        }
        val retirement = object : DeletionRetirementPort {
            override suspend fun reserve(record: DeletionRecord): DeletionRecord? = error("B11_ROW reserve")
            override suspend fun resume(record: DeletionRecord): DeletionRecord? = error("B11_ROW resume")
        }
        val otherObligations = listOf("push", "cache", "rc")
        assertEquals("B11_ROW terminal names are the finalizer's", DeletionFinalizer.REQUIRED,
            (purges.map { it.name } + otherObligations).toSet())
        for (missing in otherObligations) {
            terminalPoints.clear()
            val obligations = TerminalObligations {
                purges + otherObligations.filter { it != missing }.map { Obligation(it, ObligationState.DONE) }
            }
            assertFalse("B11_ROW terminal held $missing",
                DeletionFinalizer(records, gate, obligations, transitions, auth).finish(record, retirement))
            assertEquals("B11_ROW terminal obligations $missing", listOf("s106-terminal-deferred"), terminalPoints)
            assertEquals("B11_ROW terminal record $missing", record, (records.read() as DeletionSnapshot.Active).record)
        }
    }

    @Test fun dormantReferences() {
        val checks = DormantAdapterSourceChecks
        val local = checks.MAIN + "data/local/"
        val purge = checks.MAIN + "data/entitlements/purge/"
        val g = purge + "GraphSelectionDeletionPurge.kt"
        val owned = purge + "OwnedPreferenceDeletionPurge.kt"
        val writer = local + "BackupableUserIntentStore.kt"
        val tab = local + "FreeTabStore.kt"
        val series = local + "FreeVisibleSeriesStore.kt"
        val settlementOwner = checks.MAIN + "data/entitlements/DeletionSettlementOwner.kt"
        val table = mapOf(
            "GraphSelectionDeletionPurge" to mapOf(g to 1, settlementOwner to 1),
            "OwnedPreferenceDeletionPurge" to mapOf(owned to 4, settlementOwner to 3),
            "forUserIntent" to mapOf(owned to 1, settlementOwner to 1),
            "forFreeGraph" to mapOf(owned to 1, settlementOwner to 1),
            "forFreeTab" to mapOf(owned to 1, settlementOwner to 1),
            "readPersisted" to mapOf(g to 2, owned to 8, local + "PurgeWriterLifetime.kt" to 2, settlementOwner to 4),
            "readPersisted()" to mapOf(g to 1, owned to 1),
            "GraphSelectionPurgeAdapter(store) { authorization }.purge(request)" to mapOf(g to 1),
            "select(current, authorization.ownerUid)" to mapOf(owned to 1),
            "deleteGraphSelections" to mapOf(writer to 1, purge + "GraphSelectionPurgeAdapter.kt" to 1),
            "\"graph_selection\"" to mapOf(writer to 1),
            "GraphSelectionPreferencesCodec" to mapOf(writer to 7, g to 3),
            "keyFromName" to mapOf(writer to 2, g to 1),
            "isGraphNamespace" to mapOf(writer to 2, g to 1),
            "\"owner_uid\"" to mapOf(tab to 1, series to 1, owned to 1, checks.MAIN + "data/entitlements/DataStoreAccessEpochStore.kt" to 1,
                purge + "PurgeSettlementEngine.kt" to 1, purge + "KnownRowKeepSettlement.kt" to 1),
            "\"visible_series_\${tab.storageValue}\"" to mapOf(series to 1, owned to 1),
            "\"last_tab_uid_\"" to mapOf(tab to 1, owned to 1),
            "\"last_tab\"" to mapOf(tab to 1, owned to 1)
        )
        val sources = checks.code(checks.sources)
        for ((symbol, expected) in table) {
            assertEquals("B12_REFERENCE $symbol", expected, SealSourceTripwire.occurrences(sources, symbol))
        }
        val foreign = checks.MAIN + "di/Extra.kt"
        checks.refuses(table, "B12_REFERENCE external") { it + (foreign to "val f = OwnedPreferenceDeletionPurge::forFreeTab") }
        checks.refuses(table, "B12_REFERENCE moved") {
            it + (owned to it.getValue(owned).replace("forFreeTab", "renamed")) + (foreign to "val f = ::forFreeTab")
        }
        checks.assertNotWired(sources.getValue(g))
        checks.assertNotWired(sources.getValue(owned))
        checks.assertNoReflectiveLookup()
        checks.assertProductionPurgersAreThePlaceholder(ns, ns.copy(pending = ns.pending.copy(scopes = setOf(cap))))
    }
}
