package com.jay.fxi.data.local

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import com.jay.fxi.PostS6ApprovedDelta
import com.jay.fxi.admission.DeletionGate
import com.jay.fxi.data.alerts.AlertRateLimitFloor
import com.jay.fxi.data.alerts.AlertRetryPolicy
import com.jay.fxi.data.alerts.AlertSettingsAccess
import com.jay.fxi.data.alerts.BankAlertSettingsOwner
import com.jay.fxi.data.auth.AccessOrderSequence
import com.jay.fxi.data.auth.AuthIdentityFence
import com.jay.fxi.data.auth.AuthSnapshot
import com.jay.fxi.data.entitlements.AccessPurgePort
import com.jay.fxi.data.entitlements.AccessRestartCoordinator
import com.jay.fxi.data.entitlements.DataStoreAccessEpochStore
import com.jay.fxi.data.entitlements.DeletionAdmissionStore
import com.jay.fxi.data.entitlements.DeletionEpochs
import com.jay.fxi.data.entitlements.DeletionRecord
import com.jay.fxi.data.entitlements.DeletionRecordStore
import com.jay.fxi.data.entitlements.DeletionPreferenceInputs
import com.jay.fxi.data.entitlements.DeletionRetirement
import com.jay.fxi.data.entitlements.DeletionSettlementOwner
import com.jay.fxi.data.entitlements.DeletionSnapshot
import com.jay.fxi.data.entitlements.EntitlementsIdentity
import com.jay.fxi.data.entitlements.EntitlementsOutcome
import com.jay.fxi.data.entitlements.EntitlementsResult
import com.jay.fxi.data.entitlements.EntitlementsSource
import com.jay.fxi.data.entitlements.EpochIdGenerator
import com.jay.fxi.data.entitlements.ObligationState
import com.jay.fxi.data.entitlements.OwnedPremiumAccess
import com.jay.fxi.data.entitlements.PremiumAccessCoordinator
import com.jay.fxi.data.entitlements.PurgeResult
import com.jay.fxi.data.entitlements.PurgeScope
import com.jay.fxi.data.entitlements.RefreshIntent
import com.jay.fxi.data.entitlements.RetirementObservation
import com.jay.fxi.data.entitlements.SettlementWriterExclusion
import com.jay.fxi.data.entitlements.TopicAccessSnapshot
import com.jay.fxi.data.entitlements.UnimplementedScopePurger
import com.jay.fxi.data.entitlements.control.BootReading
import com.jay.fxi.data.entitlements.control.BootReadingSource
import com.jay.fxi.data.entitlements.control.ControlStoreTestStorage
import com.jay.fxi.data.entitlements.control.ControlSchemaUpgradeResult
import com.jay.fxi.data.entitlements.purge.DerivedHereSettlementKeepPort
import com.jay.fxi.data.entitlements.purge.KeepDestination
import com.jay.fxi.data.entitlements.purge.KnownRowKeepSettlement
import com.jay.fxi.data.entitlements.purge.P3i1Record
import com.jay.fxi.data.entitlements.purge.P3i1Settle
import com.jay.fxi.data.entitlements.purge.PurgeCause
import com.jay.fxi.data.entitlements.purge.JournalEntry
import com.jay.fxi.data.entitlements.purge.PurgeControlSnapshotRead
import com.jay.fxi.data.entitlements.purge.PurgeJournalCodec
import com.jay.fxi.data.entitlements.purge.PurgeManifest
import com.jay.fxi.data.entitlements.purge.PurgeSettlementContractTest.Companion.JOURNAL
import com.jay.fxi.data.entitlements.purge.PurgeSettlementEngine
import com.jay.fxi.data.entitlements.purge.PurgeTargetAdapter
import com.jay.fxi.data.entitlements.purge.SettlementKeepPort
import com.jay.fxi.data.entitlements.purge.SettlementOwner
import com.jay.fxi.data.entitlements.purge.TargetDisposition
import com.jay.fxi.data.entitlements.purge.TargetOutcome
import com.jay.fxi.data.free.InstallSeedSource
import com.jay.fxi.data.graph.DefaultGraphV2AtomicFileIo
import com.jay.fxi.data.graph.FileGraphV2DiskStore
import com.jay.fxi.data.graph.GraphKey
import com.jay.fxi.data.graph.GraphOwnerSource
import com.jay.fxi.data.graph.GraphRuntimeAssembly
import com.jay.fxi.data.graph.GraphV2Fetching
import com.jay.fxi.data.graph.KrxBetaGraphData
import com.jay.fxi.data.graph.ProcessGraphBuilder
import com.jay.fxi.data.graph.ProcessGraphParts
import com.jay.fxi.data.local.LegacyMigrationStage.CONSUMER_CUTOVER
import com.jay.fxi.data.local.LegacyMigrationStage.DETECTED
import com.jay.fxi.data.local.LegacyMigrationStage.LEGACY_DELETED
import com.jay.fxi.data.local.LegacyMigrationTarget.GRAPH_CACHE_FILES
import com.jay.fxi.data.local.LegacyMigrationTarget.GRAPH_PREFERENCES
import com.jay.fxi.data.local.LegacyMigrationTarget.LAST_BANK_SELECTION
import com.jay.fxi.data.local.LegacyMigrationTarget.RATES_CACHE
import com.jay.fxi.data.remote.C4OwnerHarness
import com.jay.fxi.data.remote.TopicGrantOrigin
import com.jay.fxi.data.remote.TopicRuntimeOwner
import com.jay.fxi.time.AppClock
import java.io.File
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.Duration
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.datetime.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
internal class CutoverSettlementBoundaryTest : SettlementFiles() {
    private inner class Targets(
        name: String,
        val graphReady: GraphConsumerReadiness,
        deleteGraph: (File) -> Boolean = File::delete
    ) {
        val cache = store("cache-$name", "fixtures/v122/fxi_cache.v122.preferences_pb")
        val journalStore = store("journal-$name")
        val journal = LocalMigrationJournal(journalStore)
        val rates = RatesCacheMigration(journal) { deleteLegacyRateKeys(cache) }
        val banks = LastBankSelectionMigration(journal, {}, { CacheService.RetiredKeys(cache).removeBanks() })
        val dir = folder.newFolder(name)
        val files = listOf(dir.resolve("graph_cache_test.json"), dir.resolve("datastore/fxi_graph_preferences.preferences_pb"))
        val graph = GraphCacheMigration(journal, dir, graphReady, deleteGraph)

        init {
            files.forEach { it.parentFile!!.mkdirs(); it.writeText(it.name) }
        }

        suspend fun settle(
            target: LegacyMigrationTarget,
            cause: PurgeCause,
            deletion: ConfirmedDeletionCutover? = null,
            ready: suspend () -> Boolean
        ) = when (target) {
            RATES_CACHE -> rates.settleRates(CacheService.RetiredKeys(cache), cause, deletion, ready)
            LAST_BANK_SELECTION -> banks.settleLastBank(CacheService.RetiredKeys(cache), cause, deletion, ready)
            GRAPH_CACHE_FILES, GRAPH_PREFERENCES -> graph.settleGraph(target, cause, deletion, ready)
        }
    }

    /** Offline owner with real graph startup and host installation. No holder is mounted. */
    private fun topicOwner(test: TestScope, cutover: AppGraphCacheCutover): C4OwnerHarness {
        lateinit var owner: C4OwnerHarness
        val seeds = InstallSeedSource({ "fixture-seed" }, StandardTestDispatcher(test.testScheduler))
        val builder = ProcessGraphBuilder { permit, _, timeEvent, parent ->
            val assembly = GraphRuntimeAssembly(
                accessSnapshot = { TopicAccessSnapshot.INITIAL },
                accessRevisions = owner.fakeIssuer.revisions,
                liveIdentity = { owner.live }, uses = owner.authority, protectedAdmission = { false },
                fetcher = object : GraphV2Fetching {
                    override suspend fun catalog(owner: AuthSnapshot, useAdmitted: () -> Boolean) = error("unexpected catalog")
                    override suspend fun tab(owner: AuthSnapshot, key: GraphKey, useAdmitted: () -> Boolean) = error("unexpected tab")
                },
                owners = object : GraphOwnerSource {
                    override fun currentIdentity() = owner.live
                    override suspend fun capture(expected: AuthIdentityFence) = error("unexpected capture")
                },
                cachePorts = { null }, main = owner.main, parent = parent,
                clock = AppClock { Instant.fromEpochMilliseconds(0) }, rateLimitJitter = { Duration.ZERO },
                onEventFailure = { throw it }, recoveryPermit = { permit.require()() }, timeEvent = timeEvent
            )
            ProcessGraphParts(assembly, seeds) { _, _, _, _ -> error("unexpected holder") }
        }
        owner = C4OwnerHarness(test, live = null, graphBuilder = builder, graphCutover = { cutover }, reportGraph = { throw it })
        return owner
    }

    /** Install the production consumer with its actual memory callback before publishing the binding. */
    private fun bindBankConsumer(test: TestScope, topic: C4OwnerHarness, memory: LastSelectedBankMemory) {
        val premium = MutableStateFlow(OwnedPremiumAccess())
        val now = { test.testScheduler.currentTime }
        BankAlertSettingsOwner(
            getSettings = { _, _ -> error("unexpected alert fetch") },
            access = AlertSettingsAccess({ topic.live }, topic.owner.currentAccessFence, topic.authority,
                { premium.value }, { true }, { false }),
            floor = AlertRateLimitFloor(now), policy = AlertRetryPolicy(), nowMillis = now, jitter = { 0.0 },
            scope = test.backgroundScope, sleep = { delay(it) }, premium = premium, accessRevisions = topic.fakeIssuer.revisions,
            graphHostReady = topic.owner.graphHost.map { it != null },
            setEnabledRemote = { _, _, _, _ -> error("unexpected toggle") },
            deleteRemote = { _, _, _ -> error("unexpected delete") },
            createRemote = { _, _, _ -> error("unexpected create") },
            editRemote = { _, _, _, _ -> error("unexpected edit") },
            rememberAddedBank = memory::acceptAddedBank
        )
        memory.markConsumerBound()
    }

    @Test fun C01() = runTest {
        val activeRoot = folder.newFolder("active")
        fun records(root: File) = DeletionRecordStore({ root }, DeletionAdmissionStore())
        val writer = records(activeRoot)
        val fence = AuthIdentityFence("fixture-owner", 1)
        assertEquals("C01 confirms an empty deletion store before begin", DeletionSnapshot.Empty, writer.read())
        val requested = checkNotNull(writer.begin(fence))
        val sent = checkNotNull(writer.markSending(requested, fence))
        val deleted = checkNotNull(writer.serverDeleted(sent, sent))
        val closed = DeletionGate()
        var starts = 0
        closed.opened = { starts++ }
        val restored = records(activeRoot).read()
        assertEquals("C01 restores the durable deletion", DeletionSnapshot.Active(deleted), restored)
        closed.restored(restored)
        assertNull("C01 restored gate is closed", closed.capture())

        val graphReady = GraphConsumerReadiness()
        val early = Targets("early", graphReady)
        // Hold the normal launch queued so the retry below is the first physical sweep.
        val queued = CoroutineScope(SupervisorJob() + StandardTestDispatcher(TestCoroutineScheduler()))
        val cutover = AppGraphCacheCutover(graphReady, GraphCacheCutover(early.graph, queued) { throw it })
        val topic = topicOwner(this, cutover)
        val userIntent = store("fxi_user_intent")
        var readableChecks = 0
        val bankStore = object : LastSelectedBankStore {
            override suspend fun read(uid: String): String? = error("unexpected preference read")
            override suspend fun remember(uid: String, bankCode: String) = error("unexpected preference write")
            override suspend fun verifyReadable() { userIntent.data.first(); readableChecks++ }
        }
        val bank = LastSelectedBankMemory(bankStore, Dispatchers.Unconfined, backgroundScope, DirectPreferenceWriter) { throw it }
        suspend fun ready(target: LegacyMigrationTarget): Boolean = try {
            when (target) {
                RATES_CACHE -> topic.owner.requireReady()
                LAST_BANK_SELECTION -> bank.requireReady()
                GRAPH_CACHE_FILES, GRAPH_PREFERENCES -> graphReady.requireReady()
            }
            true
        } catch (_: IllegalStateException) {
            false
        }

        try {
            val before = early.cache.values()
            // Real time bounds the synchronous probe even when the test scheduler has other work queued.
            withContext(Dispatchers.Default) {
                withTimeout(10_000) {
                    repeat(2) {
                        for (target in LegacyMigrationTarget.entries) {
                            val result = early.settle(target, PurgeCause.ACCOUNT_DELETION) { ready(target) }
                            assertTrue("C01 deletion cannot bypass readiness", result is CutoverSettlement.Deferred)
                            assertEquals("C01 preserves the detected stage", DETECTED, early.journal.stage(target))
                        }
                    }
                }
            }
            assertEquals("C01 keeps captured cache while closed", before, early.cache.values())
            assertTrue("C01 keeps graph bytes while closed", early.files.all { it.readText() == it.name })
            assertEquals("C01 starts no service while closed", 0, starts)
            assertTrue("C01 publishes no synthetic readiness", LegacyMigrationTarget.entries.none { ready(it) })

            for (terminal in listOf(false, true)) {
                val late = Targets("late-$terminal", graphReady)
                for (target in LegacyMigrationTarget.entries) {
                    late.journal.detect(target)
                    late.journal.cutover(target) {}
                    if (terminal) late.journal.deleteLegacy(target) {}
                    assertEquals("C01 closed gate permits post-cutover cleanup", CutoverSettlement.Removed,
                        late.settle(target, PurgeCause.ACCOUNT_DELETION) { error("late readiness probe") })
                }
            }

            val open = DeletionGate()
            open.restored(records(folder.newFolder("empty")).read())
            assertTrue("C01 confirmed empty admits owner startup", open.capture() != null)
            for (target in LegacyMigrationTarget.entries) {
                assertTrue("C01 open gate alone is insufficient",
                    early.settle(target, cause) { ready(target) } is CutoverSettlement.Deferred)
            }
            topic.owner.start()
            topic.settle(1_000)
            bindBankConsumer(this, topic, bank)
            assertTrue("C01 graph host installed before retry", topic.owner.graphHost.value != null)
            for (target in LegacyMigrationTarget.entries) {
                assertEquals("C01 prepared owner permits retry", CutoverSettlement.Removed, early.settle(target, cause) { ready(target) })
                assertEquals("C01 retry records deletion", LEGACY_DELETED, early.journal.stage(target))
            }
            assertEquals("C01 bound bank consumer checked v2 storage", 1, readableChecks)
        } finally {
            queued.cancel()
            topic.scopes.forEach { it.cancel() }
            topic.ownerMain.cancel()
            topic.settle()
        }
    }

    @Test fun C02() = runBlocking {
        val cache = cache()
        val real = store("journal")
        val fault = object : DataStore<Preferences> by real {
            override suspend fun updateData(transform: suspend (Preferences) -> Preferences) = real.updateData {
                val next = transform(it)
                if (next[stringPreferencesKey(RATES_CACHE.key)] == LEGACY_DELETED.name) throw IOException("marker write")
                next
            }
        }
        val journal = LocalMigrationJournal(fault)
        val runner = RatesCacheMigration(journal) { deleteLegacyRateKeys(cache) }
        val result = runner.settleRates(CacheService.RetiredKeys(cache), cause) { true }
        assertTrue("C02 marker failure withholds physical success", result is CutoverSettlement.Failed && result.cause is IOException)
        closeStores()
        val reopened = store("fxi_cache")
        val next = journal()
        assertEquals("C02 physical deletion survived restart", setOf("last_bank_usd-krw", "last_bank_jpy-krw"), reopened.values().keys)
        assertEquals("C02 marker did not commit", CONSUMER_CUTOVER, next.stage(RATES_CACHE))
        val retry = RatesCacheMigration(next) { deleteLegacyRateKeys(reopened) }
        assertEquals("C02 retry establishes absence", CutoverSettlement.VerifiedAbsent,
            retry.settleRates(CacheService.RetiredKeys(reopened), cause) { error("unexpected cutover") })
        assertEquals("C02 retry commits deletion", LEGACY_DELETED, next.stage(RATES_CACHE))
    }


    private val targetIds = mapOf(
        RATES_CACHE to "datastore:fxi_cache#rates",
        LAST_BANK_SELECTION to "datastore:fxi_cache#last_bank",
        GRAPH_CACHE_FILES to "file:graph_cache",
        GRAPH_PREFERENCES to "datastore:fxi_graph_preferences"
    )

    private fun records(root: File) = DeletionRecordStore({ root }, DeletionAdmissionStore())

    private suspend fun beginDeletion(writer: DeletionRecordStore, serverSucceeded: Boolean): DeletionRecord {
        val fence = AuthIdentityFence("fixture-owner", 1)
        check(writer.read() == DeletionSnapshot.Empty)
        val requesting = checkNotNull(writer.begin(fence))
        val sent = checkNotNull(writer.markSending(requesting, fence))
        return if (serverSucceeded) checkNotNull(writer.serverDeleted(sent, sent)) else sent
    }

    private fun userWork(raw: String): PurgeSettlementEngine.LineWork {
        val entry = PurgeJournalCodec.decode(raw) as JournalEntry.Owed
        return PurgeSettlementEngine.LineWork(0, raw, entry.cause, entry.pending.scopes, null, null)
    }

    private fun deleteWork(record: DeletionRecord) = userWork("${record.ownerUid}|old-u|old-c|USER|ACCOUNT_DELETION")

    private class Completions {
        var count = 0
            private set

        fun record(result: CutoverSettlement): CutoverSettlement {
            if (result == CutoverSettlement.Removed || result == CutoverSettlement.VerifiedAbsent) count++
            return result
        }
    }

    @Test fun B6_ACTIVE_EARLY() = runBlocking {
        val activeRoot = folder.newFolder("b6-active")
        val record = beginDeletion(records(activeRoot), serverSucceeded = true)
        val reopened = records(activeRoot)
        var starts = 0
        val positiveGate = DeletionGate()
        positiveGate.opened = { starts++ }
        positiveGate.restored(records(folder.newFolder("b6-empty-control")).read())
        assertEquals("B6_ACTIVE_EARLY confirmed Empty starts services", 1, starts)
        val activeGate = DeletionGate()
        activeGate.opened = { starts++ }
        activeGate.restored(reopened.read())
        val work = deleteWork(record)
        val deletionCause = checkNotNull(work.cause)
        val settled = Completions()
        val scope = this
        val control = Targets("b6-ready-control", GraphConsumerReadiness())
        var ownerReads = 0
        var bankReads = 0
        val unready = IllegalStateException("fixture owner not ready")
        val resolveOwner: () -> TopicRuntimeOwner = { ownerReads++; throw unready }
        val verifyBank: suspend () -> Unit = { bankReads++ }
        val reported = CompletableDeferred<Throwable>()
        RatesCacheCutover(control.rates, resolveOwner, scope) { reported.complete(it) }.launch().join()
        LastBankSelectionCutover(LastBankSelectionMigration(control.journal, verifyBank, {}), scope) { throw it }.launch().join()
        assertEquals("B6_ACTIVE_EARLY normal launch resolves rates owner", 1, ownerReads)
        assertEquals("B6_ACTIVE_EARLY normal launch reports the same readiness failure", unready, reported.await())
        assertEquals("B6_ACTIVE_EARLY normal bank launch samples readiness", 1, bankReads)

        for ((index, stage) in listOf(null, DETECTED).withIndex()) {
            val stores = Targets("b6-early-$index", GraphConsumerReadiness())
            val sentinel = stringPreferencesKey("sentinel")
            stores.cache.edit { it[sentinel] = "keep" }
            val sidecar = stores.dir.resolve("datastore/fxi_graph_preferences.preferences_pb.tmp").apply { writeText("sidecar") }
            val unrelated = stores.dir.resolve("graph_cache_analysis.json.bak").apply { writeText("keep") }
            val rates = RatesCacheCutover(stores.rates, resolveOwner, scope) { throw it }
            val banks = LastBankSelectionCutover(
                LastBankSelectionMigration(stores.journal, verifyBank, {}),
                scope
            ) { throw it }
            val graph = AppGraphCacheCutover(stores.graphReady, GraphCacheCutover(stores.graph, scope) { throw it })
            val cacheKeys = CacheService.RetiredKeys(stores.cache)
            val results = ConfirmedDeletionCutover.withConfirmedUserRow(reopened, record.operationId, record.revision, work, PurgeScope.USER) { permit ->
                targetIds.keys.associateWith { target ->
                    if (stage == DETECTED) stores.journal.detect(target)
                    settled.record(when (target) {
                        RATES_CACHE -> rates.settle(cacheKeys, deletionCause, permit)
                        LAST_BANK_SELECTION -> banks.settle(cacheKeys, deletionCause, permit)
                        GRAPH_CACHE_FILES, GRAPH_PREFERENCES -> graph.settle(target, deletionCause, permit)
                    })
                }
            }.orEmpty()
            for ((target, id) in targetIds) {
                val label = "B6_ACTIVE_EARLY $stage $id"
                assertEquals("$label direct sweep completed", CutoverSettlement.Removed, results[target])
                assertEquals("$label stage unchanged", stage, stores.journal.stage(target))
            }
            assertEquals("B6_ACTIVE_EARLY $stage legacy cache keys absent", mapOf("sentinel" to "keep"), stores.cache.values())
            assertEquals("B6_ACTIVE_EARLY $stage legacy files absent", emptyList<File>(), (stores.files + sidecar).filter(File::exists))
            assertEquals("B6_ACTIVE_EARLY $stage unrelated file preserved", "keep", unrelated.readText())
            assertEquals("B6_ACTIVE_EARLY $stage no additional rates owner resolution", 1, ownerReads)
            assertEquals("B6_ACTIVE_EARLY $stage no additional bank readiness sample", 1, bankReads)
            assertEquals("B6_ACTIVE_EARLY $stage active deletion starts zero services", 1, starts)
        }
        assertEquals("B6_ACTIVE_EARLY all four targets twice", 8, settled.count)
    }

    @Test fun B6_PRE_RESERVE() = runBlocking {
        val writer = records(folder.newFolder("b6-pre-reserve"))
        val record = beginDeletion(writer, serverSucceeded = true)
        val raw = "|||CAPABILITY,USER|UNKNOWN"
        val access = store("b6-prior-access")
        access.edit { it[JOURNAL] = raw }
        val recordedRaw = checkNotNull(access.data.first()[JOURNAL])
        val prior = userWork(recordedRaw)
        val entry = PurgeJournalCodec.decode(recordedRaw) as JournalEntry.Owed
        val plan = DeletionRetirement(DeletionEpochs("old-u", "old-c"), DeletionEpochs("new-u", "new-c"))
        val observation = RetirementObservation(
            record.ownerUid, plan.before, PurgeControlSnapshotRead.Journal.Present(recordedRaw, listOf(entry))
        )
        assertTrue("B6_PRE_RESERVE empty journal permits the same reservation",
            observation.copy(journal = PurgeControlSnapshotRead.Journal.Absent).canReserve(record.ownerUid, plan))
        assertEquals("B6_PRE_RESERVE ownerless USER occurrence blocks reservation", null, writer.reserve(record, plan, observation))
        val stores = Targets("b6-prior-targets", GraphConsumerReadiness())
        val swept = ConfirmedDeletionCutover.withConfirmedUserRow(writer, record.operationId, record.revision, prior, PurgeScope.USER) { permit ->
            targetIds.keys.associateWith { target ->
                stores.settle(target, PurgeCause.UNKNOWN, deletion = permit) { error("unexpected readiness for ${targetIds[target]}") }
            }
        }.orEmpty()
        for ((target, id) in targetIds) {
            assertEquals("B6_PRE_RESERVE $id preceding USER target completed", CutoverSettlement.Removed, swept[target])
            assertEquals("B6_PRE_RESERVE $id stage unchanged", null, stores.journal.stage(target))
        }
        assertEquals("B6_PRE_RESERVE actual cache empty", emptyMap<String, Any>(), stores.cache.values())
        assertEquals("B6_PRE_RESERVE actual graph targets absent", emptyList<File>(), stores.files.filter(File::exists))
        assertEquals("B6_PRE_RESERVE exact raw awaits the other USER and CAPABILITY targets", raw, access.data.first()[JOURNAL])
        // Unit ⑤ completes the remaining targets, saves removal of this occurrence, and verifies reservation succeeds.
    }

    @Test fun B6_REFUSED_AUTHORITY_AND_STAGE() = runBlocking {
        val confirmed = records(folder.newFolder("b6-confirmed"))
        val record = beginDeletion(confirmed, serverSucceeded = true)
        val requesting = records(folder.newFolder("b6-requesting"))
        val pending = beginDeletion(requesting, serverSucceeded = false)
        val unconfirmedRoot = folder.newFolder("b6-unconfirmed")
        unconfirmedRoot.resolve("account_deletion/v1.pb").apply {
            parentFile!!.mkdirs()
            writeText("unreadable deletion record")
        }
        val unconfirmed = records(unconfirmedRoot)
        assertTrue("B6_REFUSED unconfirmed fixture is unreadable", unconfirmed.read() is DeletionSnapshot.Corrupt)
        val completions = Completions()

        suspend fun attempt(
            writer: DeletionRecordStore, operation: String, revision: Long, work: PurgeSettlementEngine.LineWork, stores: Targets
        ) = ConfirmedDeletionCutover.withConfirmedUserRow(writer, operation, revision, work, PurgeScope.USER) { permit ->
            targetIds.keys.associateWith { target ->
                completions.record(stores.settle(target, checkNotNull(work.cause), deletion = permit) { true })
            }
        }

        val control = attempt(confirmed, record.operationId, record.revision, deleteWork(record), Targets("b6-allowed", GraphConsumerReadiness()))
        assertEquals("B6_REFUSED positive control completed all targets", targetIds.keys, control?.keys)
        assertEquals("B6_REFUSED positive completion count", 4, completions.count)
        for ((case, writer, expected) in listOf(
            Triple("REQUESTING_SERVER", requesting, pending),
            Triple("other operation", confirmed, pending.copy(revision = record.revision)),
            Triple("stale revision", confirmed, record.copy(revision = record.revision - 1)),
            Triple("unconfirmed record", unconfirmed, record)
        )) {
            val stores = Targets("b6-denied-$case", GraphConsumerReadiness())
            val before = stores.cache.values()
            val result = attempt(writer, expected.operationId, expected.revision, deleteWork(record), stores)
            assertEquals("B6_REFUSED $case completion count unchanged", 4, completions.count)
            assertEquals("B6_REFUSED $case no permit", null, result)
            assertEquals("B6_REFUSED $case cache intact", before, stores.cache.values())
            for ((target, id) in targetIds) assertEquals("B6_REFUSED $case $id stage intact", null, stores.journal.stage(target))
            assertTrue("B6_REFUSED $case file bytes intact", stores.files.all { it.readText() == it.name })
        }

        for (wrongType in listOf(false, true)) {
            val stores = Targets("b6-bad-stage-$wrongType", GraphConsumerReadiness())
            stores.journalStore.edit { prefs ->
                for (target in targetIds.keys) {
                    if (wrongType) prefs[intPreferencesKey(target.key)] = 1
                    else prefs[stringPreferencesKey(target.key)] = "HALF_DONE"
                }
            }
            val before = stores.cache.values()
            val journalBefore = stores.journalStore.values()
            val results = attempt(confirmed, record.operationId, record.revision, deleteWork(record), stores).orEmpty()
            for ((target, id) in targetIds) {
                assertTrue("B6_REFUSED unreadable stage wrongType=$wrongType $id failed", results[target] is CutoverSettlement.Failed)
            }
            assertEquals("B6_REFUSED unreadable stage wrongType=$wrongType completion count unchanged", 4, completions.count)
            assertEquals("B6_REFUSED unreadable stage wrongType=$wrongType cache intact", before, stores.cache.values())
            assertEquals("B6_REFUSED unreadable stage wrongType=$wrongType value intact", journalBefore, stores.journalStore.values())
            assertTrue("B6_REFUSED unreadable stage wrongType=$wrongType file bytes intact", stores.files.all { it.readText() == it.name })
        }
    }

    @Test fun B6_EMPTY_WAKE() = runTest {
        for (signalFirst in listOf(false, true)) {
            val label = "B6_EMPTY_WAKE signalFirst=$signalFirst"
            val stores = Targets("b6-wake-$signalFirst", GraphConsumerReadiness())
            val scope = backgroundScope
            val graph = AppGraphCacheCutover(stores.graphReady, GraphCacheCutover(stores.graph, scope) { throw it })
            val test = this
            val topic = topicOwner(test, graph)
            val rates = RatesCacheCutover(stores.rates, topic.owner, scope) { throw it }
            val userIntent = store("b6-bank-preferences-$signalFirst")
            val bankStore = object : LastSelectedBankStore {
                override suspend fun read(uid: String): String? = error("unexpected preference read")
                override suspend fun remember(uid: String, bankCode: String) = error("unexpected preference write")
                override suspend fun verifyReadable() { userIntent.data.first() }
            }
            val bank = LastSelectedBankMemory(bankStore, StandardTestDispatcher(testScheduler), scope, DirectPreferenceWriter) { throw it }
            val banks = LastBankSelectionCutover(
                LastBankSelectionMigration(stores.journal, bank::requireReady) { CacheService.RetiredKeys(stores.cache).removeBanks() },
                scope
            ) { throw it }
            val cacheKeys = CacheService.RetiredKeys(stores.cache)
            val signals = mapOf(
                RATES_CACHE to rates.retrySignal,
                LAST_BANK_SELECTION to banks.retrySignal,
                GRAPH_CACHE_FILES to graph.retrySignal,
                GRAPH_PREFERENCES to graph.retrySignal
            )
            val revision = signals.values.associateWith { it.revision }
            suspend fun settle(target: LegacyMigrationTarget) = when (target) {
                RATES_CACHE -> rates.settle(cacheKeys, cause)
                LAST_BANK_SELECTION -> banks.settle(cacheKeys, cause)
                GRAPH_CACHE_FILES, GRAPH_PREFERENCES -> graph.settle(target, cause)
            }
            suspend fun normalLaunch() {
                val gate = DeletionGate()
                val opened = CompletableDeferred<Unit>()
                gate.opened = { opened.complete(Unit) }
                gate.restored(records(folder.newFolder("b6-wake-empty-$signalFirst")).read())
                opened.await()
                topic.owner.start()
                bindBankConsumer(test, topic, bank)
                topic.settle()
                assertTrue("$label graph host installed", topic.owner.graphHost.value != null)
                assertTrue("$label graph host launched cutover", graph.retrySignal.revision != revision.getValue(graph.retrySignal))
                rates.launch().join()
                banks.launch().join()
                graph.markReadyAndLaunch().join()
            }

            try {
                for ((target, id) in targetIds) assertTrue("$label $id pending before launch", settle(target) is CutoverSettlement.Deferred)
                if (signalFirst) normalLaunch()
                val registered = CompletableDeferred<Unit>()
                val wakes = CompletableDeferred<Set<LegacyMigrationTarget>>()
                val waiters = signals.mapValues { (_, signal) ->
                    scope.async(start = CoroutineStart.UNDISPATCHED) { signal.awaitChange(revision.getValue(signal)) }
                }
                scope.launch {
                    registered.complete(Unit)
                    waiters.values.forEach { it.await() }
                    wakes.complete(waiters.keys)
                }
                registered.await()
                if (!signalFirst) normalLaunch()
                runCurrent()
                assertTrue("$label readiness revision delivered", wakes.isCompleted)
                val restarted = wakes.await().associateWith { target -> settle(target) }
                for ((target, id) in targetIds) {
                    assertEquals("$label $id fresh sweep confirms absence", CutoverSettlement.VerifiedAbsent, restarted[target])
                    assertEquals("$label $id actual stage complete", LEGACY_DELETED, stores.journal.stage(target))
                }
            } finally {
                topic.scopes.forEach { it.cancel() }
                topic.ownerMain.cancel()
                topic.settle()
            }
        }
    }

    @Test fun B6_EMPTY_WAKE_FAILED_JOB() = runTest {
        val stores = Targets("b6-wake-failed", GraphConsumerReadiness(), deleteGraph = { !it.name.endsWith(".json") && it.delete() })
        val reports = mutableListOf<Throwable>()
        val graph = AppGraphCacheCutover(stores.graphReady, GraphCacheCutover(stores.graph, backgroundScope) { reports += it })
        val observed = graph.retrySignal.revision
        assertTrue("B6_EMPTY_WAKE failed job positive initial deferral", graph.settle(GRAPH_CACHE_FILES, cause) is CutoverSettlement.Deferred)
        graph.markReadyAndLaunch().join()
        assertEquals("B6_EMPTY_WAKE failed job reported one error", 1, reports.size)
        assertEquals("B6_EMPTY_WAKE failed job publishes launch and completion revisions", observed + 2, graph.retrySignal.revision)
        val completed = Completions()
        completed.record(graph.settle(GRAPH_PREFERENCES, cause))
        assertEquals("B6_EMPTY_WAKE failed job sibling actually completes", 1, completed.count)
        val failure = completed.record(graph.settle(GRAPH_CACHE_FILES, cause))
        assertTrue("B6_EMPTY_WAKE failed job retries the refused sweep", failure is CutoverSettlement.Failed)
        assertEquals("B6_EMPTY_WAKE failed job leaves completion count unchanged", 1, completed.count)
        assertEquals("B6_EMPTY_WAKE failed job keeps the file", stores.files.first().name, stores.files.first().readText())
        assertEquals("B6_EMPTY_WAKE failed job stage stays pending", CONSUMER_CUTOVER, stores.journal.stage(GRAPH_CACHE_FILES))
    }


    /**
     * Commit review r1 findings 2 and 3: the settlement owner composed as SettlementModule composes it, over a real access file,
     * the real rate, last-bank and graph cache migrations, and the topic owner's graph and session.
     *
     * Process 1: the graph build throws before assembly, so the graph migration is never launched. The rate and last-bank
     * migrations complete; the graph migration defers, so the USER row stays and the coordinator keeps the user axis closed for
     * this process. Process 2, on the same files: the topic owner installs the graph and its install launches the graph
     * migration, so every cutover target settles. The installed graph holds a live scope that the row's keep selects: its
     * memory and runtime defer and the row stays. Once the installed graph's access fence is closed, no scope is live and the
     * next pass saves the removal.
     */
    @Test fun B6_REAL_OWNER_graphBuildFailureHoldsTheRowUntilAProcessInstallsTheGraph() = runTest {
        val label = "B6_REAL_OWNER graph"
        val test = this
        val stores = Targets("b6-real-owner", GraphConsumerReadiness())
        val accessFile = File(folder.newFolder("b6-real-owner-access"), "access.preferences_pb")
        val graphRoot = folder.newFolder("b6-real-owner-graph-v2")
        val row = "A|old-u||USER|SIGN_OUT"
        val fence = AuthIdentityFence("A", 1)
        val cacheKeys = CacheService.RetiredKeys(stores.cache)
        val files = Job()
        val prefs = "datastore:fxi_graph_preferences"
        val manifestOrder = listOf("datastore:fxi_cache#rates", "datastore:fxi_cache#last_bank", prefs, "file:graph_cache")
        suspend fun <T> real(block: suspend () -> T): T = withContext(Dispatchers.Default) { withTimeout(20_000) { block() } }
        // The access storage runs on IO with real-time timeouts of its own: touch it from real time, not the test clock.
        suspend fun journalled(access: ControlStoreTestStorage) = real { access.data.data.first()[DataStoreAccessEpochStore.PURGE_JOURNAL] }
        suspend fun stages() = targetIds.keys.associateWith { stores.journal.stage(it) }
        fun settled(result: CutoverSettlement) = result == CutoverSettlement.Removed || result == CutoverSettlement.VerifiedAbsent
        /** The harness's owner Main runs only when pumped: run the test clock's current tasks and that Main until [reached]. */
        fun pump(topic: C4OwnerHarness, what: String, reached: () -> Boolean) {
            val end = System.nanoTime() + 20_000_000_000L
            while (true) {
                topic.settle()
                if (reached()) return
                if (System.nanoTime() > end) throw AssertionError("$label: $what not reached in 20 s")
                Thread.sleep(2)
            }
        }
        suspend fun <T> onOwner(topic: C4OwnerHarness, read: suspend () -> T): T {
            val answer = test.async(start = CoroutineStart.UNDISPATCHED) { read() }
            pump(topic, "an owner read") { answer.isCompleted }
            return answer.await()
        }

        /** One process's migrations and settlement owner, as SettlementModule binds them. */
        class Pid(n: Int, val topic: C4OwnerHarness, val graph: AppGraphCacheCutover, val access: ControlStoreTestStorage) {
            val cutovers = CopyOnWriteArrayList<Pair<String, CutoverSettlement>>()
            val asked = CopyOnWriteArrayList<Pair<KeepDestination, PurgeResult>>()
            /** Every graph lifetime the keep port was given. */
            val graphSeen = CopyOnWriteArrayList<SettlementOwner<*>>()
            /** A pass returned out of the writer exclusion. */
            val heldExit = CompletableDeferred<Unit>()
            val rates = RatesCacheCutover(RatesCacheMigration(stores.journal) { deleteLegacyRateKeys(stores.cache) }, topic.owner,
                test.backgroundScope) { throw it }
            private val userIntent = store("b6-real-owner-bank-$n")
            val bank = LastSelectedBankMemory(object : LastSelectedBankStore {
                override suspend fun read(uid: String): String? = error("unexpected preference read")
                override suspend fun remember(uid: String, bankCode: String) = error("unexpected preference write")
                override suspend fun verifyReadable() { userIntent.data.first() }
            }, StandardTestDispatcher(test.testScheduler), test.backgroundScope, DirectPreferenceWriter) { throw it }
            val banks = LastBankSelectionCutover(LastBankSelectionMigration(stores.journal, bank::requireReady) { cacheKeys.removeBanks() },
                test.backgroundScope) { throw it }
            private val port = DerivedHereSettlementKeepPort(
                FileGraphV2DiskStore({ graphRoot }, KrxBetaGraphData.codec, DefaultGraphV2AtomicFileIo(),
                    StandardTestDispatcher(test.testScheduler)),
                TopicLastKnownStore(PreferenceDataStoreFactory.create(scope = CoroutineScope(files + StandardTestDispatcher(test.testScheduler))) {
                    File(folder.root, "b6-real-owner-last-known-$n.preferences_pb")
                }, { 0L }, 0L, CoroutineScope(files + StandardTestDispatcher(test.testScheduler))),
                { topic.owner.settlementGraph().also { graphSeen += it } }, { topic.owner.settlementSession() },
                access.owner::confirmedReadUnderExclusion
            )
            private val keep = SettlementKeepPort { destination, k -> port.retire(destination, k).also { asked += destination to it } }
            val owner = DeletionSettlementOwner(
                owner = access.owner,
                records = records(folder.newFolder("b6-real-owner-deletion-$n")),
                ids = EpochIdGenerator { error("The ordinary pass allocates no epoch") },
                writers = object : SettlementWriterExclusion {
                    override suspend fun <T> withWritersClosed(record: DeletionRecord?, use: suspend (AuthIdentityFence?) -> T): T {
                        check(record == null) { "The ordinary pass has no deletion record" }
                        return use(null).also { heldExit.complete(Unit) }
                    }
                },
                keep = keep,
                known = KnownRowKeepSettlement(keep, access.owner::confirmedReadUnderExclusion)::settle,
                preferences = DeletionPreferenceInputs(
                    { error("The ordinary pass purges no preference") }, { error("The ordinary pass purges no preference") },
                    { error("The ordinary pass purges no preference") }, { error("The ordinary pass purges no preference") }
                ),
                cutover = { target, cause, deletion ->
                    when (target) {
                        "datastore:fxi_cache#rates" -> rates.settle(cacheKeys, cause, deletion)
                        "datastore:fxi_cache#last_bank" -> banks.settle(cacheKeys, cause, deletion)
                        "file:graph_cache" -> graph.settle(GRAPH_CACHE_FILES, cause, deletion)
                        prefs -> graph.settle(GRAPH_PREFERENCES, cause, deletion)
                        else -> CutoverSettlement.Failed(IllegalStateException("No cutover owns $target"))
                    }.also { cutovers += target to it }
                },
                signals = setOf(rates.retrySignal, banks.retrySignal, graph.retrySignal),
                purgePush = { TargetOutcome.NothingToRemove },
                reopenPush = {},
                retiredBank = PurgeTargetAdapter { TargetOutcome.NothingToRemove },
                registration = { ObligationState.PENDING },
                cacheRemainder = { ObligationState.PENDING },
                retireOwner = { ObligationState.PENDING }
            )

            /** The process's normal launch: the topic owner, the bank consumer, then the two cache migrations it starts. */
            suspend fun launch() {
                topic.owner.start()
                bindBankConsumer(test, topic, bank)
                topic.settle()
                rates.launch().join()
                banks.launch().join()
            }

            fun close() {
                topic.scopes.forEach { it.cancel() }
                topic.ownerMain.cancel()
                topic.settle()
            }
        }

        val legacy = stores.files.associateWith { it.readText() }
        val access1 = ControlStoreTestStorage(accessFile)
        real {
            access1.seed()
            access1.data.edit {
                it[DataStoreAccessEpochStore.OWNER_UID] = "A"
                it[DataStoreAccessEpochStore.USER_EPOCH] = "initial-u"
                it[DataStoreAccessEpochStore.KRX_EPOCH] = "initial-c"
                it[DataStoreAccessEpochStore.PURGE_JOURNAL] = row
            }
        }
        val buildFailure = IllegalStateException("fixture graph build failed before assembly")
        val reports = CopyOnWriteArrayList<Throwable>()
        val graph1 = AppGraphCacheCutover(stores.graphReady, GraphCacheCutover(stores.graph, backgroundScope) { throw it })
        val topic1 = C4OwnerHarness(test, live = null, graphBuilder = ProcessGraphBuilder { _, _, _, _ -> throw buildFailure },
            graphCutover = { graph1 }, reportGraph = { reports += it })
        val p1 = Pid(1, topic1, graph1, access1)
        val process1 = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            p1.launch()
            assertEquals("premise: process 1's graph build failed and was reported once", listOf<Throwable>(buildFailure), reports)
            assertEquals("premise: process 1's graph is closed and absent", SettlementOwner.ClosedAndAbsent,
                onOwner(topic1) { topic1.owner.settlementGraph() })
            assertTrue("premise: the topic goes on in process 1",
                onOwner(topic1) { topic1.owner.settlementSession() } is SettlementOwner.Installed)
            assertEquals("premise: process 1 never launched its graph migration", 0L, graph1.retrySignal.revision)

            // Process 1's coordinator, with its restart coordinator, asks the owner to settle the journalled row.
            val identity = EntitlementsIdentity("A", 1L)
            val fetches = AtomicInteger()
            val source = object : EntitlementsSource {
                override suspend fun currentIdentity() = identity
                override suspend fun fetch(freshPremium: Boolean): EntitlementsResult {
                    fetches.incrementAndGet()
                    return EntitlementsResult.Answered(identity, EntitlementsOutcome.StableActive(true))
                }
            }
            var settling: Job? = null
            val settleResults = CopyOnWriteArrayList<PurgeResult>()
            val placeholder = UnimplementedScopePurger()
            val pac = PremiumAccessCoordinator(source, access1.owner, placeholder, placeholder, process1,
                { System.nanoTime() / 1_000_000 }, liveFence = { fence }, orders = AccessOrderSequence(),
                restart = AccessRestartCoordinator(access1.owner, AccessPurgePort {
                    settling = currentCoroutineContext()[Job]
                    p1.owner.settle().also { settleResults += it }
                }, { false }, BootReadingSource { BootReading("boot", 1000L) }, { _, _, _ -> null }) { _, _ -> null })
            process1.launch {
                pac.onIdentityChanged(fence)
                pac.resumePendingPurges()
                pac.refresh(RefreshIntent.FORCE_PREMIUM)
            }
            pump(topic1, "process 1's first pass returned") { p1.heldExit.isCompleted }
            val p1Evidence = "cutovers=${p1.cutovers} asked=${p1.asked} results=$settleResults fetches=${fetches.get()}"
            assertTrue("$label process 1: the settlement is still waiting after the graph migration deferred. $p1Evidence",
                settling?.isActive == true && settleResults.isEmpty())
            assertEquals("$label process 1: the rate and last-bank migrations completed, then the graph migration deferred. $p1Evidence",
                listOf(true, true, false), p1.cutovers.map { settled(it.second) })
            assertEquals("$label process 1: the targets asked, in the manifest's order. $p1Evidence",
                manifestOrder.take(3), p1.cutovers.map { it.first })
            assertTrue("$label process 1: the graph migration deferred. $p1Evidence", p1.cutovers.last().second is CutoverSettlement.Deferred)
            assertTrue("$label process 1: no destination of the row was asked after the deferral. $p1Evidence", p1.asked.isEmpty())
            assertEquals("$label process 1: the graph migration's signal never moved", 0L, graph1.retrySignal.revision)
            assertEquals("$label process 1: the exact row stays, nothing removed", row, journalled(access1))
            assertEquals("$label process 1: the graph target reached was detected, the next one untouched", mapOf(
                RATES_CACHE to LEGACY_DELETED, LAST_BANK_SELECTION to LEGACY_DELETED, GRAPH_PREFERENCES to DETECTED,
                GRAPH_CACHE_FILES to null), stages())
            assertEquals("$label process 1: the legacy graph files keep their bytes", legacy, stores.files.associateWith { it.readText() })
            assertFalse("$label process 1: the user axis stays closed while the row is owed. $p1Evidence",
                pac.accessSnapshot.facts.userAllowed)

            process1.coroutineContext[Job]!!.cancelAndJoin()
            assertTrue("premise: process 1's waiting settlement ended with the process", settling?.isCancelled == true)
            assertEquals("$label process 1 ended with the row owed", row, journalled(access1))
        } finally {
            process1.cancel()
            p1.close()
            real { access1.close() }
        }

        // Process 2, on the same files. The cache and journal DataStores are shared: a JVM holds one per file.
        val access2 = ControlStoreTestStorage(accessFile)
        val graph2 = AppGraphCacheCutover(GraphConsumerReadiness(), stores.journal, stores.dir, backgroundScope, { throw it })
        val p2 = Pid(2, topicOwner(test, graph2), graph2, access2)
        try {
            assertEquals("$label process 2 reads the same row from the file", row, journalled(access2))
            assertEquals("premise: process 2's graph migration has not been launched yet", 0L, graph2.retrySignal.revision)
            p2.launch()
            val installed = onOwner(p2.topic) { p2.topic.owner.settlementGraph() }
            assertTrue("$label process 2 installed the graph", installed is SettlementOwner.Installed)
            assertTrue("$label process 2's graph install launched its migration", graph2.retrySignal.revision > 0L)

            // The installed graph holds a live scope that the row's keep selects: its memory and runtime defer, the row stays.
            val first = async { p2.owner.settle() }
            pump(p2.topic, "process 2's first settlement returned") { first.isCompleted }
            val firstEvidence = "cutovers=${p2.cutovers} asked=${p2.asked}"
            assertTrue("$label process 2: the installed graph's deferral returns the pass deferred. $firstEvidence",
                first.await() is PurgeResult.Deferred)
            assertEquals("$label process 2: every cutover target was asked in the manifest's order and settled. $firstEvidence",
                manifestOrder.map { it to true }, p2.cutovers.map { it.first to settled(it.second) })
            assertEquals("$label process 2: the installed graph's memory and runtime deferred, the rest completed. $firstEvidence",
                listOf(
                    KeepDestination.GRAPH_RECORDER to PurgeResult.Deferred("Graph recorder has a live selected scope"),
                    KeepDestination.GRAPH_V2_GENERAL to PurgeResult.Completed,
                    KeepDestination.GRAPH_V2_KRX to PurgeResult.Completed,
                    KeepDestination.TOPIC_LAST_KNOWN to PurgeResult.Completed,
                    KeepDestination.RUNTIME to PurgeResult.Deferred("Graph runtime has a live selected scope")
                ), p2.asked)
            assertEquals("$label process 2: the installed graph's deferral keeps the exact row", row, journalled(access2))

            // With the installed graph's access fence closed, no scope is live: the next pass saves the removal.
            (installed as SettlementOwner.Installed).owner.assembly.fences.setAccess(false, null, TopicGrantOrigin.NewContext)
            p2.cutovers.clear()
            p2.asked.clear()
            val second = async { p2.owner.settle() }
            pump(p2.topic, "process 2's second settlement returned") { second.isCompleted }
            assertEquals("$label process 2 saves the removal once no scope is live. cutovers=${p2.cutovers} asked=${p2.asked}",
                PurgeResult.Completed, second.await())
            assertEquals("$label process 2: every cutover target settled again. ${p2.cutovers}",
                manifestOrder.map { it to true }, p2.cutovers.map { it.first to settled(it.second) })
            assertEquals("$label process 2: the installed graph's memory and the live session answered, the runtime last",
                listOf(KeepDestination.GRAPH_RECORDER, KeepDestination.GRAPH_V2_GENERAL, KeepDestination.GRAPH_V2_KRX,
                    KeepDestination.TOPIC_LAST_KNOWN, KeepDestination.RUNTIME).map { it to PurgeResult.Completed }, p2.asked)
            assertTrue("$label process 2: the keep port was given the installed graph each time it asked. ${p2.graphSeen}",
                p2.graphSeen.isNotEmpty() && p2.graphSeen.all { it is SettlementOwner.Installed })
            assertNull("$label process 2: the row is removed", journalled(access2))
            assertTrue("$label process 2: nothing is owed", real { access2.owner.load() }.pendingPurges.isEmpty())
            assertEquals("$label process 2: every legacy target is migrated", targetIds.keys.associateWith { LEGACY_DELETED }, stages())
            assertEquals("$label process 2: the legacy graph files are gone", emptyList<File>(), stores.files.filter(File::exists))
        } finally {
            p2.close()
            real { access2.close() }
            files.cancelAndJoin()
        }
    }

    @Test fun B6_SWEEP_FAILURE_AND_CANCELLATION() = runBlocking {
        val writer = records(folder.newFolder("b6-fault-deletion"))
        val record = beginDeletion(writer, serverSucceeded = true)
        val work = deleteWork(record)
        val deletionCause = checkNotNull(work.cause)
        val completed = Completions()
        val scope = this

        for (target in listOf(RATES_CACHE, LAST_BANK_SELECTION)) {
            val label = "B6_SWEEP_FAILURE ${targetIds.getValue(target)}"
            val stores = Targets("b6-cache-fault-${target.name}", GraphConsumerReadiness())
            val before = stores.cache.values()
            val editEntered = CompletableDeferred<Unit>()
            var editCalls = 0
            var fault: suspend () -> Unit = {}
            val cache = object : DataStore<Preferences> by stores.cache {
                override suspend fun updateData(transform: suspend (Preferences) -> Preferences): Preferences {
                    editCalls++
                    fault()
                    return stores.cache.updateData(transform)
                }
            }
            val keys = CacheService.RetiredKeys(cache)
            suspend fun sweep() = ConfirmedDeletionCutover.withConfirmedUserRow(writer, record.operationId, record.revision, work, PurgeScope.USER) { permit ->
                completed.record(when (target) {
                    RATES_CACHE -> stores.rates.settleRates(keys, deletionCause, permit) { error("unexpected readiness") }
                    else -> stores.banks.settleLastBank(keys, deletionCause, permit) { error("unexpected readiness") }
                })
            }
            val beforeCount = completed.count
            assertEquals("$label positive sweep completed", CutoverSettlement.Removed, sweep())
            assertEquals("$label positive edit reached the store", 1, editCalls)
            assertEquals("$label positive completion counted", beforeCount + 1, completed.count)
            stores.cache.edit { prefs -> before.forEach { (key, value) ->
                when (value) {
                    is String -> prefs[stringPreferencesKey(key)] = value
                    is Long -> prefs[LegacyRateCacheKeys.RATES_TIMESTAMP] = value
                    else -> error("unexpected fixture value for $key")
                }
            } }
            fault = { throw IOException("edit refused") }
            assertTrue("$label edit failure returned no success", sweep() is CutoverSettlement.Failed)
            assertEquals("$label edit failure leaves bytes intact", before, stores.cache.values())
            fault = { editEntered.complete(Unit); awaitCancellation() }
            val cancelled = CompletableDeferred<Unit>()
            val caller = scope.launch {
                try {
                    sweep()
                    error("$label caller returned after cancellation")
                } catch (error: CancellationException) {
                    cancelled.complete(Unit)
                    throw error
                }
            }
            withTimeout(10_000) { editEntered.await() }
            caller.cancelAndJoin()
            assertTrue("$label caller cancellation propagated", cancelled.isCompleted)
            assertEquals("$label caller cancellation leaves bytes intact", before, stores.cache.values())
            assertEquals("$label edit failure and cancellation reached the same edit", 3, editCalls)
            assertEquals("$label edit failure and cancellation completion count unchanged", beforeCount + 1, completed.count)
            assertEquals("$label stage unchanged", null, stores.journal.stage(target))
        }

        var refuse = false
        var deleteCalls = 0
        val stores = Targets("b6-graph-faults", GraphConsumerReadiness(), deleteGraph = {
            deleteCalls++
            !refuse && it.delete()
        })
        suspend fun sweepGraph(migration: GraphCacheMigration, target: LegacyMigrationTarget) =
            ConfirmedDeletionCutover.withConfirmedUserRow(writer, record.operationId, record.revision, work, PurgeScope.USER) { permit ->
                completed.record(migration.settleGraph(target, deletionCause, permit) { error("unexpected readiness") })
            }

        for ((target, file) in listOf(GRAPH_CACHE_FILES, GRAPH_PREFERENCES).zip(stores.files)) {
            val label = "B6_SWEEP_FAILURE ${targetIds.getValue(target)}"
            val beforeCount = completed.count
            val beforeCalls = deleteCalls
            refuse = false
            assertEquals("$label positive deletion succeeded", CutoverSettlement.Removed, sweepGraph(stores.graph, target))
            assertEquals("$label positive delete attempt counted", beforeCalls + 1, deleteCalls)
            assertEquals("$label positive completion counted", beforeCount + 1, completed.count)
            file.writeText(file.name)
            refuse = true
            assertTrue("$label refusal returned no success", sweepGraph(stores.graph, target) is CutoverSettlement.Failed)
            assertEquals("$label delete refusal reached the same delete", beforeCalls + 2, deleteCalls)
            assertEquals("$label delete failure leaves file intact", file.name, file.readText())
            assertEquals("$label delete failure completion count unchanged", beforeCount + 1, completed.count)
            assertEquals("$label stage unchanged", null, stores.journal.stage(target))
        }

        val file = stores.files.first()
        var listCalls = 0
        var failListing = 0
        val dir = object : File(stores.dir.path) {
            override fun listFiles(): Array<File>? = if (++listCalls == failListing) null else super.listFiles()
        }
        var deleteForReal = true
        val enumerable = GraphCacheMigration(stores.journal, dir, {}) { !deleteForReal || it.delete() }
        val beforeCount = completed.count
        assertEquals("B6_SWEEP_FAILURE enumeration positive deletion succeeded", CutoverSettlement.Removed,
            sweepGraph(enumerable, GRAPH_CACHE_FILES))
        assertEquals("B6_SWEEP_FAILURE enumeration positive completion counted", beforeCount + 1, completed.count)
        file.writeText(file.name)
        deleteForReal = false
        failListing = listCalls + 1
        assertTrue("B6_SWEEP_FAILURE first enumeration fails closed", sweepGraph(enumerable, GRAPH_CACHE_FILES) is CutoverSettlement.Failed)
        failListing = listCalls + 2
        assertTrue("B6_SWEEP_FAILURE second enumeration fails closed", sweepGraph(enumerable, GRAPH_CACHE_FILES) is CutoverSettlement.Failed)
        assertEquals("B6_SWEEP_FAILURE first and second enumeration leave file intact", file.name, file.readText())
        assertEquals("B6_SWEEP_FAILURE enumeration completion count unchanged", beforeCount + 1, completed.count)
        assertEquals("B6_SWEEP_FAILURE graph stage unchanged", null, stores.journal.stage(GRAPH_CACHE_FILES))

        val stageRead = CompletableDeferred<Unit>()
        var stageReads = 0
        var blockStage = false
        val interrupted = object : DataStore<Preferences> by stores.journalStore {
            override val data = flow {
                stageReads++
                if (blockStage) {
                    stageRead.complete(Unit)
                    awaitCancellation()
                }
                emit(stores.journalStore.data.first())
            }
        }
        val checkpoint = LocalMigrationJournal(interrupted)
        val graph = GraphCacheMigration(checkpoint, stores.dir, {})
        assertEquals("B6_SWEEP_FAILURE cancellation positive graph sweep", CutoverSettlement.Removed,
            sweepGraph(graph, GRAPH_CACHE_FILES))
        assertEquals("B6_SWEEP_FAILURE cancellation positive stage read", 1, stageReads)
        file.writeText(file.name)
        val completedBeforeCancel = completed.count
        blockStage = true
        val cancelled = CompletableDeferred<Unit>()
        val caller = scope.launch {
            try {
                sweepGraph(graph, GRAPH_CACHE_FILES)
                error("B6_SWEEP_FAILURE graph returned after caller cancellation")
            } catch (error: CancellationException) {
                cancelled.complete(Unit)
                throw error
            }
        }
        withTimeout(10_000) { stageRead.await() }
        caller.cancelAndJoin()
        assertTrue("B6_SWEEP_FAILURE graph caller cancellation propagated", cancelled.isCompleted)
        assertEquals("B6_SWEEP_FAILURE caller reached the same graph stage read", 2, stageReads)
        assertEquals("B6_SWEEP_FAILURE graph caller cancellation completion count unchanged", completedBeforeCancel, completed.count)
        assertEquals("B6_SWEEP_FAILURE graph caller cancellation leaves bytes intact", file.name, file.readText())
        assertEquals("B6_SWEEP_FAILURE graph caller cancellation keeps the stage", null, stores.journal.stage(GRAPH_CACHE_FILES))
    }

    private val main = "main/java/com/jay/fxi/"
    private val local = main + "data/local/"

    private fun productionSources(): Map<String, String> {
        val src = File("src")
        return src.listFiles()!!.filter { it.isDirectory && !it.name.startsWith("test") && !it.name.startsWith("androidTest") }
            .flatMap { it.walkTopDown().filter { f -> f.isFile && f.extension in setOf("kt", "java") }.toList() }
            .associate { it.relativeTo(src).invariantSeparatorsPath to PostS6ApprovedDelta.codeAndStrings(it.readText()) }
    }

    @Test fun C03() {
        val sources = productionSources()
        val cache = local + "CacheService.kt"
        val rates = local + "RatesCacheMigration.kt"
        val view = main + "ui/viewmodel/AlertViewModel.kt"
        val graph = local + "GraphCacheMigration.kt"
        val manifest = main + "data/entitlements/purge/PurgeManifest.kt"
        val journal = local + "LocalMigrationJournal.kt"
        // P3i-6b: the settlement binding dispatches on the manifest's cutover target ids, each named once.
        val settlement = main + "di/SettlementModule.kt"
        // P3i-6b D1: the upgrade journey's build reads the legacy file's bytes to see what the upgrade left; it writes nothing.
        // The whole read helper is the permitted text, so a write or delete added to it leaves `fxi_cache` behind.
        val upgradeJourney = "e5dJourney/java/com/jay/fxi/e5djourney/E5dJourneyUpgrade.kt"
        // P3i-6c B6_FIVE (Sol plan r1 §1 (v)): the deletion journey names the cache file once, in the helper through which it
        // reads it back and plants one key no cutover owns just before a held D's PID ends. That helper is the permitted text.
        val deletionJourney = "e5dJourney/java/com/jay/fxi/e5djourney/E5dJourneyDeletion.kt"
        val deletionCacheFile =
            """private fun cacheFile(context: Context) = context.applicationContext.preferencesDataStoreFile("fxi_cache")"""
        val upgradeRead = """private fun cache(context: Context): Map<String, Any?> {
            val file = context.applicationContext.preferencesDataStoreFile("fxi_cache")
            if (!file.exists()) return mapOf("present" to false)
            val bytes = file.readBytes()
            val keys = kotlinx.coroutines.runBlocking {
                bytes.inputStream().use { input ->
                    androidx.datastore.preferences.core.PreferencesSerializer.readFrom(input.source().buffer())
                }
            }.asMap().keys.map { it.name }.sorted()
            val digest = java.security.MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
            return mapOf("present" to true, "bytes" to bytes.size, "sha256" to digest, "keys" to keys)
        }"""
        val writer = """suspend fun saveLastSelectedBank(currency: String, bankCode: String) {
            val key = stringPreferencesKey("${'$'}KEY_LAST_BANK_PREFIX${'$'}currency")
            context.dataStore.edit { preferences -> preferences[key] = bankCode }
        }""".trimIndent()
        val wrapper = """fun saveLastSelectedBank(currency: String, bankCode: String) {
            viewModelScope.launch { cacheService.saveLastSelectedBank(currency, bankCode) }
        }"""
        fun flat(source: String) = source.replace(Regex("""\s+"""), " ").trim()
        // P3i-6c D9b: the deletion terminal's remainder sweep names the cutovers' keys only to leave them alone.
        val cutoverOwned = flat("""private fun ownedByCutover(name: String) = name == LegacyRateCacheKeys.RATES.name ||
            name == LegacyRateCacheKeys.RATES_TIMESTAMP.name || name.startsWith(KEY_LAST_BANK_PREFIX)""")
        val code = sources.mapValues { flat(it.value) }
        assertTrue("C03 the remainder sweep's owner predicate appears once", Regex(Regex.escape(cutoverOwned)).findAll(code.getValue(cache)).count() == 1)
        assertTrue("C03 retains the two writer definitions", flat(writer) in code.getValue(cache) && flat(wrapper) in code.getValue(view))
        assertEquals("C03 rejects writer function references", emptySet<String>(),
            code.filterValues { Regex("""::\s*`?saveLastSelectedBank\b""").containsMatchIn(it) }.keys)
        val rest = code.mapValues { (path, text) ->
            when (path) {
                view -> text.replaceFirst(flat(wrapper), "")
                cache -> text.replaceFirst(flat(writer), "")
                else -> text
            }
        }
        assertEquals("C03 rejects calls outside the saved wrapper", emptySet<String>(),
            rest.filterValues { Regex("""\bsaveLastSelectedBank\b""").containsMatchIn(it) }.keys)

        val bankHits = rest.mapValues { (path, text) ->
            when (path) {
                cache -> text.replaceFirst(cutoverOwned, "")
                    .replaceFirst("""private const val KEY_LAST_BANK_PREFIX = "last_bank_"""".trim(), "")
                    .replaceFirst("it.startsWith(KEY_LAST_BANK_PREFIX)", "")
                    .replaceFirst("it.name.startsWith(KEY_LAST_BANK_PREFIX)", "")
                    .replaceFirst(flat("""suspend fun loadLastSelectedBank(currency: String): String? {
                        val key = stringPreferencesKey("${'$'}KEY_LAST_BANK_PREFIX${'$'}currency")
                        val preferences = context.dataStore.data.first()
                        return preferences[key]
                    }"""), "")
                    .replaceFirst("""preferencesDataStore(name = "fxi_cache")""", "")
                journal -> text.replaceFirst("""LAST_BANK_SELECTION("last_bank_selection")""", "")
                manifest -> text.replaceFirst("last_bank_*", "")
                    .replaceFirst("datastore:fxi_cache#rates", "").replaceFirst("datastore:fxi_cache#last_bank", "")
                settlement -> text.replaceFirst("datastore:fxi_cache#rates", "").replaceFirst("datastore:fxi_cache#last_bank", "")
                upgradeJourney -> text.replaceFirst(flat(upgradeRead), "")
                deletionJourney -> text.replaceFirst(flat(deletionCacheFile), "")
                else -> text
            }
        }
        assertEquals("C03 permits only the retired bank key paths", emptySet<String>(),
            bankHits.filterValues { Regex("""last_bank_|KEY_LAST_BANK_PREFIX|\bfxi_cache\b""").containsMatchIn(it) }.keys)

        val rateHits = code.mapValues { (path, text) ->
            when (path) {
                rates -> text.replaceFirst(flat("""internal object LegacyRateCacheKeys {
                    val RATES = stringPreferencesKey("rates")
                    val RATES_TIMESTAMP = longPreferencesKey("rates_timestamp")
                }"""), "")
                    .replaceFirst("preferences.remove(LegacyRateCacheKeys.RATES)", "")
                    .replaceFirst("preferences.remove(LegacyRateCacheKeys.RATES_TIMESTAMP)", "")
                cache -> text.replaceFirst(cutoverOwned, "")
                    .replaceFirst("it == LegacyRateCacheKeys.RATES.name || it == LegacyRateCacheKeys.RATES_TIMESTAMP.name", "")
                main + "data/remote/dto/WebSocketMessage.kt" -> text.replaceFirst("""const val RATES = "rates"""", "")
                else -> text
            }
        }
        assertEquals("C03 rejects retired rate key writes", emptySet<String>(),
            rateHits.filterValues { Regex("""LegacyRateCacheKeys|"(?:rates|rates_timestamp)"""").containsMatchIn(it) }.keys)

        val write = Regex("""\b(?:write\w*|append\w*|outputStream|newOutputStream|writer|bufferedWriter|sink|createNewFile|createFile|renameTo|move|copy|copyTo|FileOutputStream|FileWriter|RandomAccessFile|printWriter|PrintWriter|printStream|PrintStream)\s*\(""")
        val graphHits = sources.filter { (path, text) ->
            when (path) {
                graph -> {
                    val otherUses = text.replaceFirst("""const val CACHE_PREFIX = "graph_cache_"""", "")
                        .replaceFirst("""const val PREFERENCES_BASE = "fxi_graph_preferences.preferences_pb"""", "")
                        .replaceFirst("it.startsWith(CACHE_PREFIX) && it.endsWith(CACHE_SUFFIX)", "")
                        .replaceFirst("""it == PREFERENCES_BASE || it.startsWith("${'$'}PREFERENCES_BASE.")""", "")
                    write.containsMatchIn(text) || Regex("""graph_cache_|fxi_graph_preferences|\b(?:CACHE_PREFIX|PREFERENCES_BASE)\b""")
                        .containsMatchIn(otherUses)
                }
                cache -> {
                    val otherUses = text.replaceFirst("""private const val GRAPH_FILE_PREFIX = "graph_cache_"""", "")
                    val permittedNames = listOf(
                        """"${'$'}{GRAPH_FILE_PREFIX}${'$'}{GRAPH_CACHE_VERSION}_${'$'}{currency}${'$'}GRAPH_FILE_SUFFIX"""",
                        """"${'$'}{GRAPH_FILE_PREFIX}${'$'}{GRAPH_CACHE_VERSION}_${'$'}{currency}_${'$'}{period.code}${'$'}GRAPH_FILE_SUFFIX"""",
                        """"${'$'}GRAPH_FILE_PREFIX${'$'}currency${'$'}GRAPH_FILE_SUFFIX"""",
                        """"${'$'}{GRAPH_FILE_PREFIX}${'$'}{currency}_${'$'}{period.code}${'$'}GRAPH_FILE_SUFFIX""""
                    )
                    val restOfNames = permittedNames.fold(otherUses) { rest, use -> rest.replaceFirst(use, "") }
                    val restOfWrites = text.replaceFirst("File(context.filesDir, NEWS_CACHE_FILE).writeText(json.encodeToString(items))", "")
                    write.containsMatchIn(restOfWrites) || Regex("""graph_cache_|fxi_graph_preferences|\bGRAPH_FILE_PREFIX\b""")
                        .containsMatchIn(restOfNames)
                }
                manifest -> Regex("""graph_cache_|fxi_graph_preferences""").containsMatchIn(
                    text.replaceFirst("datastore:fxi_graph_preferences", "").replaceFirst("graph_cache_v1_*.json", ""))
                journal -> "graph_cache_" in text.replaceFirst("GRAPH_CACHE_FILES(\"graph_cache_files\")", "") ||
                    "fxi_graph_preferences" in text
                settlement -> write.containsMatchIn(text) || Regex("""graph_cache_|fxi_graph_preferences""").containsMatchIn(
                    text.replaceFirst("datastore:fxi_graph_preferences", ""))
                else -> Regex("""graph_cache_|fxi_graph_preferences""").containsMatchIn(text)
            }
        }
        assertEquals("C03 rejects graph writes in production sources", emptySet<String>(), graphHits.keys)
        val sweepStart = "private fun sweep("
        val sweep = code.getValue(graph)
            .substringAfter(sweepStart, "")
            .substringBefore("private fun confirmedMissing(")
            .trim()
        val expectedSweep = flat("""
            private fun sweep(target: LegacyMigrationTarget, verifyDirectory: Boolean = false): GraphLegacySweep {
                val dir = if (target == LegacyMigrationTarget.GRAPH_CACHE_FILES) filesDir else File(filesDir, DATASTORE_DIR)
                val matches: (String) -> Boolean = if (target == LegacyMigrationTarget.GRAPH_CACHE_FILES) {
                    { it.startsWith(CACHE_PREFIX) && it.endsWith(CACHE_SUFFIX) }
                } else {
                    { it == PREFERENCES_BASE || it.startsWith("${'$'}PREFERENCES_BASE.") }
                }
                if (!verifyDirectory && !dir.exists()) return GraphLegacySweep()
                fun list(): Array<File>? {
                    dir.listFiles()?.let { return it }
                    if (verifyDirectory && confirmedMissing(dir)) return emptyArray()
                    return null
                }
                val present = list() ?: return GraphLegacySweep(unreadableDir = dir.path)
                val deleted = mutableListOf<String>()
                val refused = mutableListOf<String>()
                present.filter { matches(it.name) }.forEach { file ->
                    if (file.isDirectory || !delete(file)) refused += file.name else deleted += file.name
                }
                val remaining = list()?.map { it.name }?.filter(matches)
                    ?: return GraphLegacySweep(deleted, refused, dir.path)
                return GraphLegacySweep(deleted, (refused + remaining).distinct())
            }
        """)
        assertEquals("C03 graph sweep only reads or deletes a matched file", expectedSweep, sweepStart + sweep)
        val retiredApis = Regex("""["/]api/graph/\{|\b(?:getGraph|GraphViewModel|GraphPreferenceManager|ExchangeRateRepository(?:Impl)?|GraphResponse|GraphDataResult|PeriodGraphCacheEntry|(?:Mutable)?(?:Period)?GraphCache|(?:Mutable)?GraphSourceData|(?:save|savePeriod|saveAll|load|loadPeriod|loadAll)GraphData|hasValidCache|lastBucketTimestamp|promoteLegacyCacheIfNeeded|resolveReadableCacheFile)\b""")
        assertEquals("C03 variants keep the removed graph APIs retired", emptySet<String>(),
            sources.filter { (path, text) -> !path.startsWith("main/") && retiredApis.containsMatchIn(text) }.keys)
        val removal = LegacyGraphRemovalContractTest()
        removal.GA01a_noV1GraphConsumerRemains()
        removal.GA01b_v1GraphFileNamesSurviveOnlyForDeletionAndObligations()
    }

    @Test fun C04() = runBlocking {
        val real = cache()
        val confirming = CompletableDeferred<Unit>()
        val interrupted = object : DataStore<Preferences> by real {
            override val data = flow<Preferences> {
                confirming.complete(Unit)
                awaitCancellation()
            }
        }
        val journal = journal()
        val runner = RatesCacheMigration(journal) { deleteLegacyRateKeys(real) }
        var propagated = false
        var published: CutoverSettlement? = null
        val caller = launch {
            try {
                published = runner.settleRates(CacheService.RetiredKeys(interrupted), cause) { true }
            } catch (cancelled: CancellationException) {
                propagated = true
                throw cancelled
            }
        }
        withTimeout(10_000) { confirming.await() }
        caller.cancelAndJoin()
        assertTrue("C04 propagates caller cancellation", propagated && published == null)
        assertEquals("C04 retains the interrupted stage", CONSUMER_CUTOVER, journal.stage(RATES_CACHE))
        assertEquals("C04 retry verifies actual absence", CutoverSettlement.VerifiedAbsent,
            runner.settleRates(CacheService.RetiredKeys(real), cause) { error("unexpected readiness") })
        val graph = GraphCacheMigration(journal, folder.root, {})
        val timeout = graph.settleGraph(GRAPH_CACHE_FILES, cause) { withTimeout(1) { delay(60_000); true } }
        assertTrue("C04 active caller receives target timeout",
            timeout is CutoverSettlement.Failed && timeout.cause is kotlinx.coroutines.TimeoutCancellationException)
        assertEquals("C04 timeout leaves graph detected", DETECTED, journal.stage(GRAPH_CACHE_FILES))
        val bankTimeout: Any = try {
            LastBankSelectionMigration(journal, {}, {})
                .settleLastBank(CacheService.RetiredKeys(real), cause) { withTimeout(1) { delay(60_000); true } }
        } catch (thrown: CancellationException) {
            thrown
        }
        assertTrue("C04 active caller receives last-bank timeout",
            bankTimeout is CutoverSettlement.Failed && bankTimeout.cause is kotlinx.coroutines.TimeoutCancellationException)
        assertEquals("C04 timeout leaves last-bank detected", DETECTED, journal.stage(LAST_BANK_SELECTION))
        val ratesJournal = LocalMigrationJournal(store("journal-rates-timeout"))
        val ratesTimeout: Any = try {
            RatesCacheMigration(ratesJournal) { deleteLegacyRateKeys(real) }
                .settleRates(CacheService.RetiredKeys(real), cause) { withTimeout(1) { delay(60_000); true } }
        } catch (thrown: CancellationException) {
            thrown
        }
        assertTrue("C04 active caller receives rates timeout",
            ratesTimeout is CutoverSettlement.Failed && ratesTimeout.cause is kotlinx.coroutines.TimeoutCancellationException)
        assertEquals("C04 timeout leaves rates detected", DETECTED, ratesJournal.stage(RATES_CACHE))
    }

    @Test fun C05() = runBlocking {
        val sources = productionSources()
        val declarations = mapOf(
            "settleRates" to local + "RatesCacheMigration.kt", "settleLastBank" to local + "LastBankSelectionMigration.kt",
            "settleGraph" to local + "GraphCacheMigration.kt", "NewsCacheRetention" to local + "NewsCacheRetention.kt"
        )
        val callers = mapOf(
            "settleRates" to setOf(local + "RatesCacheCutover.kt"),
            "settleLastBank" to setOf(local + "LastBankSelectionMigration.kt"),
            "settleGraph" to setOf(local + "GraphCacheCutover.kt"),
            "NewsCacheRetention" to setOf(main + "data/entitlements/DeletionSettlementOwner.kt")
        )
        for ((name, path) in declarations) {
            val declaration = if (name == "NewsCacheRetention") "internal object $name" else "internal suspend fun $name"
            assertTrue("C05 locates each production declaration", declaration in sources.getValue(path))
            val pattern = Regex("""\b$name\b""")
            val hits = sources.mapValues { (file, text) ->
                pattern.findAll(if (file == path) text.replaceFirst(declaration, "") else text).count()
            }.filterValues { it != 0 }
            assertEquals("C05 exact settlement call sites", callers[name].orEmpty().associateWith { 1 }, hits)
        }
        val common = "settleCutover"
        val commonHits = sources.filter { (path, text) ->
            val permitted = when (path) {
                local + "CutoverSettlement.kt" -> "internal suspend fun LocalMigrationJournal.$common"
                local + "RatesCacheMigration.kt", local + "LastBankSelectionMigration.kt", local + "GraphCacheMigration.kt" -> "journal.$common"
                else -> ""
            }
            val rest = if (permitted.isEmpty()) text else text.replaceFirst(permitted, "")
            Regex("""\b$common\b""").containsMatchIn(rest)
        }
        assertEquals("C05 only the dormant runners use the shared transition", emptySet<String>(), commonHits.keys)
        val cache = sources.getValue(local + "CacheService.kt")
        assertTrue("C05 verified operations use the existing store", "internal val retiredKeys get() = RetiredKeys(context.dataStore)" in cache)
        // P3i-6b: the settlement binding hands the retired keys to the two cutovers that settle them, and nothing else asks.
        val settlement = main + "di/SettlementModule.kt"
        assertEquals("C05 only the settlement binding requests settlement cache access", mapOf(settlement to 2), sources.mapValues { (path, text) ->
            val rest = if (path == local + "CacheService.kt") text.replaceFirst("internal val retiredKeys", "") else text
            Regex("""\bretiredKeys\b""").findAll(rest).count()
        }.filterValues { it != 0 })
        assertTrue("C05 the binding passes the retired keys to the rates and last-bank cutovers only",
            "rates.settle(cache.retiredKeys, cause, deletion)" in sources.getValue(settlement) &&
                "lastBank.settle(cache.retiredKeys, cause, deletion)" in sources.getValue(settlement))
        val module = com.jay.fxi.di.EntitlementsModule
        val placeholder = module.provideUnimplementedScopePurger()
        val namespace = com.jay.fxi.data.entitlements.PurgeNamespace("owner", "u2", "c2",
            com.jay.fxi.data.entitlements.PendingPurge("owner", "u1", "c1", PurgeScope.entries.toSet()))
        assertTrue("C05 user binding defers", module.provideUserScopePurger(placeholder).purgeUserScope(namespace) is PurgeResult.Deferred)
        assertTrue("C05 capability binding defers",
            module.provideCapabilityScopePurger(placeholder).purgeCapabilityScope(namespace) is PurgeResult.Deferred)
    }

    /** Aggregate the observations of one occurrence on one axis. Unobserved applicable targets keep it pending. */
    private suspend fun axisAnswer(line: PurgeSettlementEngine.LineWork, axis: PurgeScope, observations: Map<String, CutoverSettlement>): PurgeResult {
        var pending: PurgeResult.Deferred? = null
        for (target in PurgeManifest.TARGETS.filter { axis in it.scopes }) {
            if (NewsCacheRetention.disposition(target, axis, line.cause) == TargetDisposition.NOT_APPLICABLE) continue
            when (val observation = observations[target.id]) {
                CutoverSettlement.Removed, CutoverSettlement.VerifiedAbsent -> Unit
                is CutoverSettlement.Failed -> return PurgeResult.Failed(observation.cause)
                is CutoverSettlement.Deferred -> pending = PurgeResult.Deferred(observation.reason)
                null -> pending = PurgeResult.Deferred("missing ${target.id}")
            }
        }
        return pending ?: PurgeResult.Completed
    }

    @Test fun C06() = runBlocking {
        val file = folder.root.resolve("access.preferences_pb")
        checkNotNull(javaClass.classLoader!!.getResourceAsStream("fixtures/p3i1/fxi_access_epoch.legacy.preferences_pb")).use { input ->
            file.outputStream().use { input.copyTo(it) }
        }
        val record = P3i1Record(file)
        try {
            check(record.store.control.recoverSchemaAbsentLegacy() is ControlSchemaUpgradeResult.Confirmed)
            val source = P3i1Settle.confirmedRead(record.owner)
            val lines = PurgeSettlementEngine.work(source)
            val held = "|||CAPABILITY"
            val both = "p3i1-fixture-uid-a|00000000-0000-4000-8000-00000000a001|00000000-0000-4000-8000-00000000c001|CAPABILITY,USER"
            val user = "p3i1-fixture-uid-a|00000000-0000-4000-8000-00000000a002|00000000-0000-4000-8000-00000000c002|USER|UNKNOWN"
            assertEquals("C06 works the recovered fixture in order", listOf(held, both, user), lines.map { it.raw })
            check(lines.all { it.hold == null } && lines[0].keepByAxis.keys == setOf(PurgeScope.CAPABILITY) && lines.drop(1).all { it.namespace != null })
            suspend fun answer(index: Int, axis: PurgeScope, deferred: Boolean): PurgeSettlementEngine.AxisResult {
                val line = lines[index]
                check(axis in line.axes && line.namespace != null)
                val observations = PurgeManifest.TARGETS.filter { axis in it.scopes && it.id != "file:news_cache" }
                    .associateTo(mutableMapOf<String, CutoverSettlement>()) { it.id to CutoverSettlement.VerifiedAbsent }
                if (deferred) observations["datastore:fxi_cache#rates"] = CutoverSettlement.Deferred("owner not ready")
                return PurgeSettlementEngine.AxisResult(source, index, line.raw, axis, axisAnswer(line, axis, observations))
            }
            val partial = listOf(answer(1, PurgeScope.USER, false), answer(2, PurgeScope.USER, true))
            assertEquals("C06 deferred target retains the USER occurrence", PurgeSettlementEngine.Plan.NothingToSave,
                PurgeSettlementEngine.plan(source, partial))
            val complete = partial + answer(1, PurgeScope.CAPABILITY, false)
            val plan = PurgeSettlementEngine.plan(source, complete) as PurgeSettlementEngine.Plan.Remove
            assertEquals("C06 only the occurrence with both answers qualifies", listOf(1), plan.indices)
            val write = PurgeSettlementEngine.applyIfCurrent(plan, source.control.original) as PurgeSettlementEngine.Apply.Write
            assertEquals("C06 retains incomplete raw lines in order", "$held\n$user", write.candidate[JOURNAL])
            val userOnly = PurgeSettlementEngine.plan(source, listOf(answer(1, PurgeScope.USER, false), answer(2, PurgeScope.USER, false)))
                as PurgeSettlementEngine.Plan.Remove
            val other = PurgeSettlementEngine.applyIfCurrent(userOnly, source.control.original) as PurgeSettlementEngine.Apply.Write
            assertEquals("C06 missing capability retains the dual-axis raw line", "$held\n$both", other.candidate[JOURNAL])
        } finally {
            record.store.close()
        }
    }
}
