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
import kotlinx.coroutines.sync.withLock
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
            val raw = if (case == "held") "||now-c|CAPABILITY" else both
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
            if (case == "held") assertEquals(label, Hold.LIVE_NAMESPACE, result.work.single().hold)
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
        assertEquals("B6_KEEP_ONLY A07 fixture bytes", 372, bytes.size)
        assertEquals("B6_KEEP_ONLY A07 fixture", "c57d76f8f5fba592c0767db754edf722fe6314b0f2cddf4cd425624c658afce6", hash)
        file.writeBytes(bytes)
        val first = open(file)
        assertTrue("B6_KEEP_ONLY A07 recovery", first.store.control.recoverSchemaAbsentLegacy() is ControlSchemaUpgradeResult.Confirmed)
        first.store.close()
        val r = open(file)
        val old = "p3i1-fixture-uid-a|00000000-0000-4000-8000-00000000a001|00000000-0000-4000-8000-00000000c001|CAPABILITY,USER"
        val added = "p3i1-fixture-uid-a|00000000-0000-4000-8000-00000000a002|00000000-0000-4000-8000-00000000c002|USER|UNKNOWN"
        assertEquals("B6_KEEP_ONLY A07 recovered", "|||CAPABILITY\n$old\n$added", disk(file)[JOURNAL])
        val targets = SettlementKeepFiles(File(folder.root, "A07-targets"), r.store.owner)
        val capDestinations = listOf(KeepDestination.GRAPH_RECORDER, KeepDestination.GRAPH_V2_KRX, KeepDestination.RUNTIME)
        val stale = capDestinations.map { targets.put(it, "previous", "old-user", "old-cap") }
        val untouched = targets.put(KeepDestination.GRAPH_V2_GENERAL, "previous", "old-user", "old-cap")
        // Isolate the unknown occurrence for the final save. Model the known-axis answers as in A02.
        val known = r.run { line, _ ->
            if (line.namespace != null) PurgeResult.Completed else PurgeResult.Deferred("keep owner pending")
        } as Result.Attempt
        assertEquals("B6_KEEP_ONLY A07 known indices", listOf(1, 2), (known.plan as? Plan.Remove)?.indices)
        assertEquals("B6_KEEP_ONLY A07 known saved", Confirmation.SAVED, known.confirmation)
        assertEquals("B6_KEEP_ONLY A07 unknown still owed", "|||CAPABILITY", disk(file)[JOURNAL])
        val attempt = r.run(targets.executor()::execute) as Result.Attempt
        assertEquals("B6_KEEP_ONLY A07 destinations", capDestinations, targets.calls.map { it.first })
        assertTrue("B6_KEEP_ONLY A07 occurrence", targets.calls.all { (_, keep) ->
            keep.source === attempt.read && keep.raw == "|||CAPABILITY" && keep.index == 0 &&
                keep.axis == PurgeScope.CAPABILITY && keep.cause == PurgeCause.UNKNOWN
        })
        assertEquals("B6_KEEP_ONLY A07 retired", stale.size, targets.removals)
        assertTrue("B6_KEEP_ONLY A07 files", stale.none { it.exists() } && untouched.readText() == untouched.name)
        assertEquals("B6_KEEP_ONLY A07 indices", listOf(0), (attempt.plan as? Plan.Remove)?.indices)
        assertEquals("B6_KEEP_ONLY A07 save", Confirmation.SAVED, attempt.confirmation)
        assertNull("B6_KEEP_ONLY A07 final disk", disk(file)[JOURNAL])
    }

    @Test fun B6_SCOPE_exclusions() = contract {
        val r = open()
        val files = SettlementKeepFiles(File(folder.root, "scope-targets"), r.store.owner)
        val execute = files.executor()::execute
        val eligible = "|||CAPABILITY"
        val destination = KeepDestination.GRAPH_V2_KRX
        val live = files.put(destination, "A", "now-u", "now-c")
        files.put(destination, "old", "past", "past-c")
        r.rows(eligible)
        val positive = r.run(execute) as Result.Attempt
        assertEquals("B6_SCOPE positive save", Confirmation.SAVED, positive.confirmation)
        assertEquals("B6_SCOPE positive counters", listOf(1, 1, 1), listOf(r.calls, r.removalCandidates, files.removals))
        assertEquals("B6_SCOPE positive preserved", live.name, live.readText())

        for ((case, raw, hold) in listOf(
            Triple("owner type", eligible, Hold.UNKNOWN_OWNER),
            Triple("owner blank", eligible, Hold.UNKNOWN_OWNER),
            Triple("missing U for C", eligible, Hold.CURRENT_EPOCH_UNREADABLE),
            Triple("missing C", eligible, Hold.CURRENT_EPOCH_UNREADABLE),
            Triple("blank C", eligible, Hold.CURRENT_EPOCH_UNREADABLE),
            Triple("epoch type", eligible, Hold.CURRENT_EPOCH_UNREADABLE),
            Triple("live before unknown", "||now-c|CAPABILITY", Hold.LIVE_NAMESPACE),
            Triple("ownerless live", "||now-c|CAPABILITY", Hold.LIVE_NAMESPACE),
            Triple("blank raw owner", " |||CAPABILITY", Hold.DAMAGED),
            Triple("blank raw epoch", "A| ||USER|SIGN_OUT", Hold.DAMAGED),
            Triple("short widened", "||", Hold.DAMAGED),
            Triple("scope widened", "|||USER,OTHER", Hold.DAMAGED),
            Triple("duplicate widened", "|||USER,USER", Hold.DAMAGED),
            Triple("uninterpretable", "|||CAPABILITY|FUTURE", Hold.UNINTERPRETABLE)
        )) {
            r.rows(raw)
            r.store.data.edit { values ->
                when (case) {
                    "owner type" -> values[intPreferencesKey(DataStoreAccessEpochStore.OWNER_UID.name)] = 1
                    "live before unknown", "owner blank" -> values[DataStoreAccessEpochStore.OWNER_UID] = " "
                    "missing U for C" -> values.remove(DataStoreAccessEpochStore.USER_EPOCH)
                    "missing C" -> values.remove(DataStoreAccessEpochStore.KRX_EPOCH)
                    "blank C" -> values[DataStoreAccessEpochStore.KRX_EPOCH] = " "
                    "epoch type" -> values[intPreferencesKey(DataStoreAccessEpochStore.KRX_EPOCH.name)] = 1
                    else -> Unit
                }
            }
            val old = files.put(destination, "old", "past", "past-c")
            val run = r.run(execute) as Result.Attempt
            assertEquals("B6_SCOPE $case hold", hold, run.work.single().hold)
            assertEquals("B6_SCOPE $case counters", listOf(1, 1, 1), listOf(r.calls, r.removalCandidates, files.removals))
            assertEquals("B6_SCOPE $case plan", Plan.NothingToSave, run.plan)
            assertEquals("B6_SCOPE $case disk", raw, disk(r.file)[JOURNAL])
            assertEquals("B6_SCOPE $case files", listOf(live.name, old.name), listOf(live.readText(), old.readText()))
        }
    }

    @Test fun B6_SCOPE_attribution() = contract {
        val r = open()
        val files = SettlementKeepFiles(File(folder.root, "attribution-targets"), r.store.owner)
        val raw = "|||CAPABILITY,USER"
        r.rows("$raw\n$raw")
        val read = P3i1Settle.confirmedRead(r.store.owner)
        val other = P3i1Settle.confirmedRead(r.store.owner)
        val line = PurgeSettlementEngine.work(read).first()
        val executor = files.executor()
        files.put(KeepDestination.GRAPH_V2_KRX, "previous", "past", "past-c")
        val live = files.put(KeepDestination.GRAPH_V2_KRX, "A", "now-u", "now-c")
        val answers = line.axes.map { axis ->
            PurgeSettlementEngine.AxisResult(read, 0, raw, axis, executor.execute(line, axis))
        }
        val complete = PurgeSettlementEngine.plan(read, answers)
        assertEquals("B6_SCOPE own occurrence only", listOf(0), (complete as? Plan.Remove)?.indices)
        assertEquals("B6_SCOPE attribution positive removal", 1, files.removals)
        val sentinel = files.put(KeepDestination.GRAPH_V2_KRX, "another", "past", "past-c")
        for ((case, results) in listOf(
            "other read" to answers.map { it.copy(source = other) },
            "different occurrences" to listOf(answers.first(), answers.last().copy(index = 1)),
            "duplicate axis" to answers + answers.first(),
            "wrong axis" to listOf(answers.first(), answers.first()),
            "other raw" to answers.map { it.copy(raw = "$raw|UNKNOWN") }
        )) {
            assertEquals("B6_SCOPE $case plan", Plan.NothingToSave, PurgeSettlementEngine.plan(read, results))
            assertEquals("B6_SCOPE $case journal", "$raw\n$raw", disk(r.file)[JOURNAL])
            assertEquals("B6_SCOPE $case target", sentinel.name to live.name, sentinel.readText() to live.readText())
        }
    }

    @Test fun B6_SCOPE_ownerChange() = contract {
        val r = open()
        val files = SettlementKeepFiles(File(folder.root, "race-targets"), r.store.owner)
        val execute = files.executor()::execute
        val raw = "|||USER|SIGN_OUT"
        r.rows(raw)
        files.put(KeepDestination.GRAPH_V2_GENERAL, "B", "now-u", "now-c")
        assertEquals("B6_SCOPE race positive save", Confirmation.SAVED, (r.run(execute) as Result.Attempt).confirmation)
        assertEquals("B6_SCOPE race positive removal", 1 to 1, files.removals to r.removalCandidates)
        assertTrue("B6_SCOPE race positive owners", files.ownerCalls.isNotEmpty() && files.calls.isNotEmpty())
        val calls = files.ownerCalls.size to files.calls.size
        r.rows(raw)
        val futureLive = files.put(KeepDestination.GRAPH_V2_GENERAL, "B", "now-u", "now-c")
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        files.beforeLock = { entered.complete(Unit); release.await() }
        coroutineScope {
            val worker = async { r.run(execute) as Result.Attempt }
            entered.await()
            try {
                files.exclusion.withLock { r.store.data.edit { it[DataStoreAccessEpochStore.OWNER_UID] = "B" } }
            } finally {
                release.complete(Unit)
            }
            val run = worker.await()
            assertEquals("B6_SCOPE changed owner dispatch", calls, files.ownerCalls.size to files.calls.size)
            assertEquals("B6_SCOPE changed owner file", futureLive.name, futureLive.readText())
            assertEquals("B6_SCOPE changed owner counters", 1 to 1, files.removals to r.removalCandidates)
            assertEquals("B6_SCOPE changed owner plan", Plan.NothingToSave, run.plan)
            assertEquals("B6_SCOPE changed owner journal", raw, disk(r.file)[JOURNAL])
        }
    }

    @Test fun B6_SCOPE_originals() = contract {
        val r = open()
        val root = File(folder.root, "original-targets")
        val files = SettlementKeepFiles(root, r.store.owner)
        val originals = listOf("datastore:fxi_user_intent", "datastore:fxi_backupable_user_intent",
            "datastore:fxi_free_graph", "datastore:fxi_free_tab").map { id ->
            File(File(root, id), "A").apply { writeText(id) }
        }
        for (cause in PurgeCause.entries.filter { it != PurgeCause.ACCOUNT_DELETION } + PurgeCause.ACCOUNT_DELETION) {
            val raw = "A|||USER|${cause.name}"
            r.rows(raw)
            val run = r.run(files.executor()::execute) as Result.Attempt
            if (cause != PurgeCause.ACCOUNT_DELETION) {
                assertEquals("B6_SCOPE $cause originals inapplicable", Confirmation.SAVED, run.confirmation)
            } else {
                assertEquals("B6_SCOPE deletion original owed", Plan.NothingToSave, run.plan)
                assertEquals("B6_SCOPE deletion retained", raw, disk(r.file)[JOURNAL])
            }
            assertTrue("B6_SCOPE $cause originals untouched", originals.all { it.readText() == it.parentFile!!.name })
        }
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
        val owner = "main/java/com/jay/fxi/data/entitlements/DeletionSettlementOwner.kt"
        assertEquals("A08_RUNNER_CALLER external", setOf(owner), callers(sources))
        assertFalse("A08_RUNNER_CALLER owner injection", DormantAdapterSourceChecks.wired(sources.getValue(owner)))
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
