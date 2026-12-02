package com.jay.fxi.data.local

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.stringPreferencesKey
import com.jay.fxi.PostS6ApprovedDelta
import com.jay.fxi.admission.DeletionGate
import com.jay.fxi.data.alerts.AlertRateLimitFloor
import com.jay.fxi.data.alerts.AlertRetryPolicy
import com.jay.fxi.data.alerts.AlertSettingsAccess
import com.jay.fxi.data.alerts.BankAlertSettingsOwner
import com.jay.fxi.data.auth.AuthIdentityFence
import com.jay.fxi.data.auth.AuthSnapshot
import com.jay.fxi.data.entitlements.DeletionAdmissionStore
import com.jay.fxi.data.entitlements.DeletionRecordStore
import com.jay.fxi.data.entitlements.DeletionSnapshot
import com.jay.fxi.data.entitlements.OwnedPremiumAccess
import com.jay.fxi.data.entitlements.PurgeResult
import com.jay.fxi.data.entitlements.PurgeScope
import com.jay.fxi.data.entitlements.TopicAccessSnapshot
import com.jay.fxi.data.entitlements.control.ControlSchemaUpgradeResult
import com.jay.fxi.data.entitlements.purge.P3i1Record
import com.jay.fxi.data.entitlements.purge.P3i1Settle
import com.jay.fxi.data.entitlements.purge.PurgeCause
import com.jay.fxi.data.entitlements.purge.PurgeManifest
import com.jay.fxi.data.entitlements.purge.PurgeSettlementContractTest.Companion.JOURNAL
import com.jay.fxi.data.entitlements.purge.PurgeSettlementEngine
import com.jay.fxi.data.entitlements.purge.TargetDisposition
import com.jay.fxi.data.free.InstallSeedSource
import com.jay.fxi.data.graph.GraphKey
import com.jay.fxi.data.graph.GraphOwnerSource
import com.jay.fxi.data.graph.GraphRuntimeAssembly
import com.jay.fxi.data.graph.GraphV2Fetching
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
import com.jay.fxi.time.AppClock
import java.io.File
import java.io.IOException
import kotlin.time.Duration
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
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
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.datetime.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
internal class CutoverSettlementBoundaryTest : SettlementFiles() {
    private inner class Targets(name: String, val graphReady: GraphConsumerReadiness) {
        val cache = store("cache-$name", "fixtures/v122/fxi_cache.v122.preferences_pb")
        val journal = LocalMigrationJournal(store("journal-$name"))
        val rates = RatesCacheMigration(journal) { deleteLegacyRateKeys(cache) }
        val banks = LastBankSelectionMigration(journal, {}, { CacheService.RetiredKeys(cache).removeBanks() })
        val dir = folder.newFolder(name)
        val files = listOf(dir.resolve("graph_cache_test.json"), dir.resolve("datastore/fxi_graph_preferences.preferences_pb"))
        val graph = GraphCacheMigration(journal, dir, graphReady)

        init {
            files.forEach { it.parentFile!!.mkdirs(); it.writeText(it.name) }
        }

        suspend fun settle(target: LegacyMigrationTarget, cause: PurgeCause, ready: suspend () -> Boolean) = when (target) {
            RATES_CACHE -> rates.settleRates(CacheService.RetiredKeys(cache), cause, ready)
            LAST_BANK_SELECTION -> banks.settleLastBank(CacheService.RetiredKeys(cache), cause, ready)
            GRAPH_CACHE_FILES, GRAPH_PREFERENCES -> graph.settleGraph(target, cause, ready)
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
    private fun TestScope.bindBankConsumer(topic: C4OwnerHarness, memory: LastSelectedBankMemory) {
        val premium = MutableStateFlow(OwnedPremiumAccess())
        val now = { testScheduler.currentTime }
        BankAlertSettingsOwner(
            getSettings = { _, _ -> error("unexpected alert fetch") },
            access = AlertSettingsAccess({ topic.live }, topic.owner.currentAccessFence, topic.authority,
                { premium.value }, { true }, { false }),
            floor = AlertRateLimitFloor(now), policy = AlertRetryPolicy(), nowMillis = now, jitter = { 0.0 },
            scope = backgroundScope, sleep = { delay(it) }, premium = premium, accessRevisions = topic.fakeIssuer.revisions,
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
        val bank = LastSelectedBankMemory(bankStore, Dispatchers.Unconfined, backgroundScope) { throw it }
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
            bindBankConsumer(topic, bank)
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
        val writer = """suspend fun saveLastSelectedBank(currency: String, bankCode: String) {
            val key = stringPreferencesKey("${'$'}KEY_LAST_BANK_PREFIX${'$'}currency")
            context.dataStore.edit { preferences -> preferences[key] = bankCode }
        }""".trimIndent()
        val wrapper = """fun saveLastSelectedBank(currency: String, bankCode: String) {
            viewModelScope.launch { cacheService.saveLastSelectedBank(currency, bankCode) }
        }"""
        fun flat(source: String) = source.replace(Regex("""\s+"""), " ").trim()
        val code = sources.mapValues { flat(it.value) }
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
                cache -> text.replaceFirst("""private const val KEY_LAST_BANK_PREFIX = "last_bank_"""".trim(), "")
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
                cache -> text.replaceFirst("it == LegacyRateCacheKeys.RATES.name || it == LegacyRateCacheKeys.RATES_TIMESTAMP.name", "")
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
        for ((name, path) in declarations) {
            val declaration = if (name == "NewsCacheRetention") "internal object $name" else "internal suspend fun $name"
            assertTrue("C05 locates each production declaration", declaration in sources.getValue(path))
            val hits = sources.filter { (file, text) ->
                Regex("""\b$name\b""").containsMatchIn(if (file == path) text.replaceFirst(declaration, "") else text)
            }
            assertEquals("C05 normal production has no settlement caller", emptySet<String>(), hits.keys)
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
        assertEquals("C05 no production code requests settlement cache access", emptySet<String>(), sources.filter { (path, text) ->
            val rest = if (path == local + "CacheService.kt") text.replaceFirst("internal val retiredKeys", "") else text
            Regex("""\bretiredKeys\b""").containsMatchIn(rest)
        }.keys)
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
            val user = "p3i1-fixture-uid-a|00000000-0000-4000-8000-00000000a002|00000000-0000-4000-8000-00000000c002|USER"
            assertEquals("C06 works the recovered fixture in order", listOf(held, both, user), lines.map { it.raw })
            check(lines[0].hold != null && lines.drop(1).all { it.hold == null })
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
