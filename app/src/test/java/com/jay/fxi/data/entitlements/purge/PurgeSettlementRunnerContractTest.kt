package com.jay.fxi.data.entitlements.purge

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import com.jay.fxi.PostS6ApprovedDelta
import com.jay.fxi.data.entitlements.DataStoreAccessEpochStore
import com.jay.fxi.data.entitlements.PurgeResult
import com.jay.fxi.data.entitlements.PurgeScope
import com.jay.fxi.data.entitlements.RecordTransactionDecision
import com.jay.fxi.data.entitlements.control.ControlRecordKeys
import com.jay.fxi.data.entitlements.control.ControlSchemaUpgradeResult
import com.jay.fxi.data.entitlements.control.ControlStoreTestStorage
import com.jay.fxi.data.entitlements.control.ReclamationFixtures
import com.jay.fxi.data.entitlements.control.SealSourceTripwire
import com.jay.fxi.data.entitlements.purge.PurgeSettlementContractTest.Companion.JOURNAL
import com.jay.fxi.data.entitlements.purge.PurgeSettlementContractTest.Companion.disk
import com.jay.fxi.data.entitlements.purge.PurgeSettlementContractTest.Companion.readableControl
import com.jay.fxi.data.entitlements.purge.PurgeSettlementEngine.Confirmation
import com.jay.fxi.data.entitlements.purge.PurgeSettlementEngine.Hold
import com.jay.fxi.data.entitlements.purge.PurgeSettlementEngine.LineWork
import com.jay.fxi.data.entitlements.purge.PurgeSettlementEngine.Plan
import com.jay.fxi.data.entitlements.purge.PurgeSettlementRunner.Result
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PurgeSettlementRunnerContractTest {
    @get:Rule val folder = TemporaryFolder()
    private val opened = mutableListOf<Record>()
    @After fun close() = runBlocking { opened.forEach { it.store.close() } }

    private class Record(val file: File) {
        var updates = 0
        var removalCandidates = 0
        var calls = 0
        var atDecision: () -> Unit = {}
        var decisionFinished: () -> Unit = {}
        var afterUpdate: () -> Unit = {}
        var failedUpdate: () -> Unit = {}
        val store = ControlStoreTestStorage(file) { real ->
            object : DataStore<Preferences> by real {
                override suspend fun updateData(transform: suspend (Preferences) -> Preferences): Preferences {
                    updates++
                    val saved = try {
                        real.updateData { current ->
                            atDecision()
                            try {
                                transform(current).also { next ->
                                    if (current.asMap().containsKey(JOURNAL) && !next.asMap().containsKey(JOURNAL)) removalCandidates++
                                }
                            } finally {
                                decisionFinished()
                            }
                        }
                    } catch (e: IOException) {
                        failedUpdate()
                        throw e
                    }
                    afterUpdate()
                    return saved
                }
            }
        }
        val runner = PurgeSettlementRunner(store.owner)

        suspend fun rows(raw: String) {
            store.data.edit {
                it.clear()
                it.readableControl()
                it[DataStoreAccessEpochStore.OWNER_UID] = "A"
                it[DataStoreAccessEpochStore.USER_EPOCH] = "now-u"
                it[DataStoreAccessEpochStore.KRX_EPOCH] = "now-c"
                it[JOURNAL] = raw
            }
        }

        suspend fun run(execute: suspend (LineWork, PurgeScope) -> PurgeResult): Result =
            runner.runOnce { line, axis -> calls++; execute(line, axis) }

        suspend fun positive(label: String) {
            rows(ROW)
            val baseline = listOf(calls, removalCandidates, store.storage.writes)
            val result = run { _, _ -> PurgeResult.Completed }
            assertEquals("$label positive save", Confirmation.SAVED, (result as? Result.Attempt)?.confirmation)
            assertEquals("$label positive counters", baseline.map { it + 1 }, listOf(calls, removalCandidates, store.storage.writes))
            assertNull("$label positive disk", disk(file)[JOURNAL])
        }
    }

    private fun open(file: File = File(folder.root, "access-${opened.size}.preferences_pb")) =
        Record(file).also { opened += it }

    private fun contract(block: suspend () -> Unit) = runBlocking { withTimeout(60_000) { block() } }

    @Test fun A01_initialRead() = contract {
        val r = open()
        r.positive("A01_UNCONFIRMED_IO")
        val newRow = "B|retired||USER"
        r.rows(newRow)
        val calls = r.calls
        val failure = runCatching {
            r.store.storage.before = true
            r.store.owner.markMayContainData(premium = true, krx = false)
        }.exceptionOrNull()
        assertTrue("A01_UNCONFIRMED_IO pending barrier", failure is IOException)
        r.store.storage.before = true
        val result = r.run { _, _ -> PurgeResult.Completed }
        assertEquals("A01_UNCONFIRMED_IO", Result.Unconfirmed, result)
        assertEquals("A01_UNCONFIRMED_IO executor", calls, r.calls)
        assertEquals("A01_UNCONFIRMED_IO disk", newRow, disk(r.file)[JOURNAL])
        val retry = r.run { _, _ -> PurgeResult.Completed }
        assertEquals("A01 retry save", Confirmation.SAVED, (retry as? Result.Attempt)?.confirmation)
        assertEquals("A01 retry calls", calls + 1, r.calls)
        assertNull("A01 retry disk", disk(r.file)[JOURNAL])

        for (case in listOf("wrong journal type", "missing schema", "legacy schema absent", "schema one", "unknown obligation",
            "unknown metadata", "empty")) {
            r.rows(ROW)
            r.store.data.edit {
                when (case) {
                    "wrong journal type" -> it[intPreferencesKey(JOURNAL.name)] = 5
                    "missing schema" -> it.remove(intPreferencesKey(ControlRecordKeys.SCHEMA))
                    "legacy schema absent" -> {
                        it.remove(intPreferencesKey(ControlRecordKeys.SCHEMA))
                        for (key in ControlRecordKeys.required(2)) it.remove(ControlRecordKeys.payload(key))
                    }
                    "schema one" -> {
                        it[intPreferencesKey(ControlRecordKeys.SCHEMA)] = 1
                        for (key in ControlRecordKeys.forbidden(1)) it.remove(ControlRecordKeys.payload(key))
                    }
                    "unknown obligation" -> it[ControlStoreTestStorage.HOLD] = "[7]"
                    "unknown metadata" -> it[ReclamationFixtures.evidenceKey] = "[7]"
                    "empty" -> it.remove(JOURNAL)
                    else -> error(case)
                }
            }
            val label = "A01_CONTROL $case"
            val before = disk(r.file)
            val counters = listOf(r.calls, r.removalCandidates, r.store.storage.writes)
            val stopped = r.run { _, _ -> PurgeResult.Completed }
            if (case == "empty") assertEquals(label, Plan.NothingToSave, (stopped as? Result.Attempt)?.plan)
            else assertTrue(label, stopped is Result.Blocked)
            assertEquals("$label counters", counters, listOf(r.calls, r.removalCandidates, r.store.storage.writes))
            assertEquals("$label disk", before, disk(r.file))
        }
    }

    @Test fun A02_occurrences() = contract {
        val r = open()
        val other = "A|old||USER|PREMIUM_REVOKE"
        val lines = listOf(ROW, other, ROW)
        val foreign = "A|old||USER|FUTURE"
        r.rows((lines + foreign).joinToString("\n"))
        val seen = mutableListOf<List<Any?>>()
        val result = r.run { line, axis ->
            seen += listOf(line.index, line.raw, line.cause, axis)
            if (line.index == 2) PurgeResult.Completed else PurgeResult.Deferred("later")
        } as Result.Attempt
        val expected = lines.mapIndexed { i, raw ->
            listOf(i, raw, if (i == 1) PurgeCause.PREMIUM_REVOKE else PurgeCause.SIGN_OUT, PurgeScope.USER)
        }
        assertEquals("A02_OCCURRENCE executor", expected, seen)
        assertEquals("A02_OCCURRENCE attribution", lines.mapIndexed { i, raw -> Triple(i, raw, PurgeScope.USER) },
            result.results.map { Triple(it.index, it.raw, it.axis) })
        assertTrue("A02_OCCURRENCE source", result.results.all { it.source === result.read })
        assertEquals("A02_OCCURRENCE indices", listOf(2), (result.plan as? Plan.Remove)?.indices)
        assertEquals("A02_OCCURRENCE saved", Confirmation.SAVED, result.confirmation)
        assertEquals("A02_OCCURRENCE disk", "$ROW\n$other\n$foreign", disk(r.file)[JOURNAL])
    }

    @Test fun A03_axes() = contract {
        val r = open()
        val both = "A|old|old-c|USER,CAPABILITY|SIGN_OUT"
        r.rows(both)
        val axes = listOf(PurgeScope.CAPABILITY, PurgeScope.USER)
        val positiveWrites = r.store.storage.writes
        val positiveUpdates = r.updates
        val positive = r.run { _, _ -> PurgeResult.Completed } as Result.Attempt
        assertEquals("A03_BOTH_AXES positive owner calls", positiveUpdates + 2, r.updates)
        assertEquals("A03_BOTH_AXES positive axes", axes, positive.results.map { it.axis })
        assertEquals("A03_BOTH_AXES positive save", Confirmation.SAVED, positive.confirmation)
        assertNull("A03_BOTH_AXES positive disk", disk(r.file)[JOURNAL])
        assertEquals("A03_BOTH_AXES positive removals", 1, r.removalCandidates)
        assertEquals("A03_BOTH_AXES positive calls", 2, r.calls)
        assertTrue("A03_BOTH_AXES positive write", r.store.storage.writes > positiveWrites)
        for (case in listOf("capability deferred", "user failed", "held")) {
            val label = "A03_BOTH_AXES $case"
            val raw = if (case == "held") "|||CAPABILITY" else both
            r.rows(raw)
            val counters = r.removalCandidates to r.store.storage.writes
            val previousCalls = r.calls
            val previousUpdates = r.updates
            val seen = mutableListOf<PurgeScope>()
            val answers = mutableListOf<PurgeResult>()
            val result = r.run { _, axis ->
                seen += axis
                (when {
                    case == "capability deferred" && axis == PurgeScope.CAPABILITY -> PurgeResult.Deferred(case)
                    case == "user failed" && axis == PurgeScope.USER -> PurgeResult.Failed(IOException(case))
                    else -> PurgeResult.Completed
                }).also { answers += it }
            } as Result.Attempt
            assertEquals("$label calls", if (case == "held") emptyList() else axes, seen)
            assertEquals("$label executor counter", previousCalls + (if (case == "held") 0 else 2), r.calls)
            if (case == "held") assertEquals(label, Hold.UNKNOWN_OWNER, result.work.single().hold)
            assertEquals("$label plan", Plan.NothingToSave, result.plan)
            assertEquals("$label results", answers, result.results.map { it.result })
            assertEquals("$label owner calls", previousUpdates + 1, r.updates)
            assertEquals("$label counters", counters, r.removalCandidates to r.store.storage.writes)
            assertEquals("$label disk", raw, disk(r.file)[JOURNAL])
        }
    }

    @Test fun A04_stale() = contract {
        val r = open()
        r.positive("A04_STALE")
        r.rows(ROW)
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val newer = "B|old||USER"
        coroutineScope {
            val pending = async(Dispatchers.Default) {
                r.run { _, _ -> entered.complete(Unit); release.await(); PurgeResult.Completed } as Result.Attempt
            }
            entered.await()
            val writer = async {
                r.store.owner.transactRecord { current ->
                    val next = current.toMutablePreferences()
                    next[JOURNAL] = "$ROW\n$newer"
                    RecordTransactionDecision.Confirm(next, Unit)
                }
            }
            val writes = try {
                assertNotNull("A04_OWNER_PROGRESS", withTimeoutOrNull(30_000) { writer.await() })
                // An unchanged Confirm would now advance the barrier. Stale must Observe.
                r.store.storage.before = true
                val failure = runCatching { r.store.owner.markMayContainData(premium = true, krx = false) }.exceptionOrNull()
                assertTrue("A04_STALE pending barrier", failure is IOException)
                r.store.storage.writes
            } finally {
                release.complete(Unit)
            }
            val stale = pending.await()
            assertTrue("A04_STALE planned removal", stale.plan is Plan.Remove)
            assertNull("A04_STALE skipped confirmation", stale.confirmation)
            assertEquals("A04_STALE writes", writes, r.store.storage.writes)
            assertEquals("A04_STALE disk", "$ROW\n$newer", disk(r.file)[JOURNAL])
        }
        val retry = r.run { _, _ -> PurgeResult.Completed } as Result.Attempt
        assertEquals("A04_STALE retry indices", listOf(0, 1), (retry.plan as? Plan.Remove)?.indices)
        assertEquals("A04_STALE retry save", Confirmation.SAVED, retry.confirmation)
        assertNull("A04_STALE retry disk", disk(r.file)[JOURNAL])
    }

    @Test fun A05_savedOnDisk() = contract {
        for ((case, expected) in listOf("landed" to Confirmation.SAVED, "before" to Confirmation.NOT_SAVED,
            "before rename" to Confirmation.NOT_SAVED, "unreadable" to Confirmation.UNCONFIRMED)) {
            val r = open()
            r.positive("A05 $case")
            r.rows(ROW)
            val updates = r.updates
            val result = r.run { _, _ ->
                when (case) {
                    "landed" -> r.store.storage.afterScope = true
                    "before" -> r.store.storage.before = true
                    "before rename" -> r.store.storage.after = true
                    "unreadable" -> {
                        r.store.storage.afterScope = true
                        r.failedUpdate = { r.store.storage.before = true }
                    }
                }
                PurgeResult.Completed
            } as Result.Attempt
            val label = when (case) {
                "landed" -> "A05_LANDED"
                "unreadable" -> "A05_NO_READ"
                else -> "A05_NOT_SAVED"
            }
            assertEquals("A05_REREAD $case owner calls", updates + 3, r.updates)
            assertEquals("$label $case", expected, result.confirmation)
            assertEquals("$label $case disk", if (case == "landed" || case == "unreadable") null else ROW, disk(r.file)[JOURNAL])
        }
    }

    @Test fun A06_cancel() = contract {
        val active = open()
        active.positive("A06_CHILD")
        for (failure in listOf(CancellationException("child"), IOException("executor"), AssertionError("executor"))) {
            active.rows(ROW)
            val case = failure.javaClass.simpleName
            val writes = active.store.storage.writes
            val outcome = runCatching { active.run { _, _ -> throw failure } }.getOrNull() as? Result.Attempt
            val answer = outcome?.results?.singleOrNull()?.result as? PurgeResult.Failed
            assertSame("A06_CHILD $case", failure, answer?.cause)
            assertEquals("A06_CHILD $case writes", writes, active.store.storage.writes)
            assertEquals("A06_CHILD $case disk", ROW, disk(active.file)[JOURNAL])
        }

        for (case in listOf("ENTRY", "INITIAL_RETURN", "CALLER_RETURN", "CATCH", "DRAIN", "APPLY",
            "OWNER_RETURN", "IO_CATCH", "REREAD_RETURN")) {
            val r = open()
            val label = "A06_$case"
            r.positive(label)
            r.rows(ROW)
            if (case == "INITIAL_RETURN") r.store.data.edit { it[ControlStoreTestStorage.HOLD] = "[7]" }
            val updates = r.updates
            val writes = r.store.storage.writes
            val candidates = r.removalCandidates
            val entered = CompletableDeferred<Unit>()
            val decisionDone = CompletableDeferred<Unit>()
            var caught: CancellationException? = null
            var published: Result? = null
            coroutineScope {
                val worker = launch {
                    val caller = currentCoroutineContext()
                    val stop = { caller.cancel(CancellationException(label)) }
                    if (case == "ENTRY") stop()
                    if (case == "INITIAL_RETURN") r.afterUpdate = stop
                    try {
                        published = r.run { _, _ ->
                            when (case) {
                                "DRAIN" -> { entered.complete(Unit); awaitCancellation() }
                                "CALLER_RETURN" -> { stop(); PurgeResult.Completed }
                                "CATCH" -> { stop(); throw IOException("executor stopped") }
                                "APPLY" -> {
                                    r.atDecision = stop
                                    r.decisionFinished = { decisionDone.complete(Unit) }
                                    PurgeResult.Completed
                                }
                                "OWNER_RETURN" -> { r.afterUpdate = stop; PurgeResult.Completed }
                                "IO_CATCH" -> {
                                    r.store.storage.before = true
                                    r.failedUpdate = stop
                                    PurgeResult.Completed
                                }
                                "REREAD_RETURN" -> {
                                    r.store.storage.afterScope = true
                                    r.failedUpdate = { r.afterUpdate = stop }
                                    PurgeResult.Completed
                                }
                                else -> PurgeResult.Completed
                            }
                        }
                    } catch (e: CancellationException) {
                        caught = e
                    }
                }
                if (case == "DRAIN") {
                    entered.await()
                    worker.cancel(CancellationException(label))
                }
                worker.join()
                if (case == "APPLY") decisionDone.await()
            }
            assertTrue("$label propagated", generateSequence<Throwable>(caught) { it.cause }.any { it.message == label })
            assertNull("$label publication", published)
            val expectedUpdates = when (case) {
                "ENTRY" -> 0
                "APPLY", "OWNER_RETURN", "IO_CATCH" -> 2
                "REREAD_RETURN" -> 3
                else -> 1
            }
            assertEquals("$label owner calls", updates + expectedUpdates, r.updates)
            val applied = case in setOf("OWNER_RETURN", "IO_CATCH", "REREAD_RETURN")
            val landed = case in setOf("OWNER_RETURN", "REREAD_RETURN")
            assertEquals("$label removal candidates", candidates + (if (applied) 1 else 0), r.removalCandidates)
            if (!applied) assertEquals("$label writes", writes, r.store.storage.writes)
            r.store.close()
            val restarted = open(r.file)
            assertEquals("$label restarted owner", if (landed) null else ROW, P3i1Settle.confirmedRead(restarted.store.owner).control.original[JOURNAL])
            assertEquals("$label disk", if (landed) null else ROW, disk(r.file)[JOURNAL])
        }
        val runnerCode = PostS6ApprovedDelta.codeWithoutLiterals(sources().getValue(RUNNER))
        val entryCheck = Regex(
            """\bfor\s*\(\s*axis\s+in\s+line\s*\.\s*axes\s*\.\s*sortedBy\s*\{\s*it\s*\.\s*name\s*\}\s*\)\s*\{\s*caller\s*\.\s*ensureActive\s*\(\s*\)"""
        )
        assertTrue("A06_EXECUTOR_ENTRY", entryCheck.containsMatchIn(runnerCode))
    }

    @Test fun A07_legacy() = contract {
        val file = File(folder.root, "legacy.preferences_pb")
        val bytes = javaClass.getResourceAsStream("/fixtures/p3i1/fxi_access_epoch.legacy.preferences_pb")!!.use { it.readBytes() }
        val hash = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
        assertEquals("A07_HELD_RAW fixture", "c57d76f8f5fba592c0767db754edf722fe6314b0f2cddf4cd425624c658afce6", hash)
        file.writeBytes(bytes)
        val first = open(file)
        assertTrue("A07_HELD_RAW recovery", first.store.control.recoverSchemaAbsentLegacy() is ControlSchemaUpgradeResult.Confirmed)
        first.store.close()
        val r = open(file)
        val old = "p3i1-fixture-uid-a|00000000-0000-4000-8000-00000000a001|00000000-0000-4000-8000-00000000c001|CAPABILITY,USER"
        val added = "p3i1-fixture-uid-a|00000000-0000-4000-8000-00000000a002|00000000-0000-4000-8000-00000000c002|USER"
        assertEquals("A07_HELD_RAW recovered", "|||CAPABILITY\n$old\n$added", disk(file)[JOURNAL])
        val seen = mutableListOf<Triple<Int, String, PurgeScope>>()
        val attempt = r.run { line, axis -> seen += Triple(line.index, line.raw, axis); PurgeResult.Completed } as Result.Attempt
        assertEquals("A07_HELD_RAW executor", listOf(Triple(1, old, PurgeScope.CAPABILITY), Triple(1, old, PurgeScope.USER),
            Triple(2, added, PurgeScope.USER)), seen)
        assertEquals("A07_HELD_RAW held", Hold.UNKNOWN_OWNER, attempt.work.first().hold)
        assertEquals("A07_HELD_RAW indices", listOf(1, 2), (attempt.plan as? Plan.Remove)?.indices)
        assertEquals("A07_HELD_RAW saved", Confirmation.SAVED, attempt.confirmation)
        assertEquals("A07_HELD_RAW disk", "|||CAPABILITY", disk(file)[JOURNAL])
    }

    private fun sources(): Map<String, String> {
        val root = SealSourceTripwire.sourceRoot(File(checkNotNull(System.getProperty("user.dir"))), System.getProperty("fxi.seal.sourceRoot"))
        return SealSourceTripwire.read(root)
    }

    @Test fun A08_dormant() {
        val sources = sources()
        for (set in listOf("main", "debug", "benchmark", "s5Benchmark", "e5dJourney", "productionBindings", "e5dHooksDefault")) {
            assertTrue("A08_ROOT $set", sources.keys.any { it.startsWith("$set/") })
        }
        val declaration = sources.getValue(RUNNER)
        assertTrue("A08_ROOT declaration", "internal class PurgeSettlementRunner(" in declaration)
        assertTrue("A08_ROOT engine", "internal object PurgeSettlementEngine" in sources.getValue(RUNNER.replace("Runner.kt", "Engine.kt")))
        val module = sources.getValue("main/java/com/jay/fxi/di/EntitlementsModule.kt")
        for (scope in listOf("User", "Capability")) {
            val provider = Regex("""fun\s+provide${scope}ScopePurger\(\s*purger:\s*UnimplementedScopePurger\s*\):\s*${scope}ScopePurger\s*=\s*purger\b""")
            assertTrue("A08_ROOT $scope placeholder", provider.containsMatchIn(module))
        }
        val name = Regex("""\b(PurgeSettlementRunner|runOnce)\b""")
        fun callers(files: Map<String, String>) = files.filter { (path, text) -> path != RUNNER && name.containsMatchIn(text) }.keys
        val external = "benchmark/java/test/External.kt"
        for ((kind, code) in mapOf("constructor" to "PurgeSettlementRunner(owner)", "call" to "runner.runOnce(execute)",
            "reference" to "runner::runOnce", "alias" to "import com.jay.fxi.data.entitlements.purge.PurgeSettlementRunner as Runner",
            "provider" to "@Provides fun runner(): PurgeSettlementRunner = make()")) {
            assertEquals("A08_DETECT $kind", setOf(external), callers(mapOf(RUNNER to declaration, external to code)))
        }
        assertEquals("A08_RUNNER_CALLER external", emptySet<String>(), callers(sources))
        assertEquals("A08_RUNNER_CALLER internal", listOf("PurgeSettlementRunner", "runOnce"), name.findAll(declaration).map { it.value }.toList())
        for (code in listOf(
            "class Example @Inject constructor()",
            "@dagger.Module class Example",
            "@field:javax.inject.Inject lateinit var dependency: Dependency",
            "@field:[javax.inject.Inject] lateinit var dependency: Dependency",
            "import javax.inject.Inject as Wire",
            "@field:javax.inject./* field */Inject lateinit var dependency: Dependency",
        )) {
            assertTrue("A08_DETECT injection $code", DormantAdapterSourceChecks.wired(code))
        }
        assertFalse("A08_RUNNER_CALLER injection", DormantAdapterSourceChecks.wired(declaration))
    }

    private companion object {
        const val ROW = "A|old||USER|SIGN_OUT"
        const val RUNNER = "main/java/com/jay/fxi/data/entitlements/purge/PurgeSettlementRunner.kt"
    }
}
