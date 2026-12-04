package com.jay.fxi.data.entitlements.purge

import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import com.jay.fxi.data.entitlements.DataStoreAccessEpochStore
import com.jay.fxi.data.entitlements.LossObligation
import com.jay.fxi.data.entitlements.PurgeScope
import com.jay.fxi.data.entitlements.control.ControlRecordKeys
import com.jay.fxi.data.entitlements.control.ControlRecordRead
import com.jay.fxi.data.entitlements.control.ControlSchemaUpgradeResult
import com.jay.fxi.data.entitlements.control.RecoveryReason
import com.jay.fxi.data.entitlements.purge.PurgeSettlementContractTest.Companion.JOURNAL
import com.jay.fxi.data.entitlements.purge.PurgeSettlementContractTest.Companion.disk
import com.jay.fxi.data.entitlements.purge.PurgeSettlementContractTest.Companion.journal
import com.jay.fxi.data.entitlements.purge.PurgeSettlementContractTest.Companion.seed
import com.jay.fxi.data.entitlements.purge.PurgeSettlementEngine.Confirmation
import com.jay.fxi.data.entitlements.purge.PurgeSettlementEngine.Hold
import com.jay.fxi.data.entitlements.purge.PurgeSettlementEngine.Plan
import java.io.File
import java.security.MessageDigest
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * R4 old-version inputs (P3-i step 1, design P3i-1 r1·r2, agreement record r1, implementation review r1).
 *
 * Two real inputs. The v1.2.2 capture `fixtures/v122/fxi_cache.v122.preferences_pb` is a cache file; its app had no
 * access-epoch file, so the record is opened at a path that does not exist next to a copy of that cache.
 * `fixtures/p3i1/fxi_access_epoch.legacy.preferences_pb` was written by the pre-P3-i production writer (3ee37844) to a
 * real file: no control keys, two four-field journal lines in order (provenance in its manifest). Each test copies its
 * input to a temporary file and opens it with the real owner; a restart is a new owner over the same file. The app's
 * first run, process death and fresh server approval end to end stay with P3-i step 6.
 */
class R4LegacySettlementContractTest {

    @get:Rule val folder = TemporaryFolder()
    private val opened = mutableListOf<P3i1Record>()

    @After fun close() = runBlocking { opened.forEach { it.store.close() } }

    private val legacyBytes: ByteArray = resource("fixtures/p3i1/fxi_access_epoch.legacy.preferences_pb")
    private val manifest: String = String(resource("fixtures/p3i1/fxi_access_epoch.legacy.manifest.json"), Charsets.UTF_8)

    private fun resource(path: String): ByteArray = checkNotNull(javaClass.classLoader!!.getResourceAsStream(path)) { path }.readBytes()

    /** A temporary copy of the legacy fixture, or a path with no file at all. */
    private fun legacyFile(name: String, present: Boolean = true): File =
        File(folder.root, "$name.preferences_pb").also { if (present) it.writeBytes(legacyBytes) }

    private fun open(file: File) = P3i1Record(file).also { opened += it }

    private suspend fun restart(record: P3i1Record): P3i1Record {
        record.store.close()
        return open(record.file)
    }

    private fun sha256(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private fun settle(block: suspend () -> Unit) = runBlocking { withTimeout(60_000) { block() } }

    private val derivedUser = PurgeTarget("test:derived-user", PurgeClassification.DERIVED_HERE, setOf(PurgeScope.USER), "test", "")

    /** Removes only owner A's namespace retired at a002; anything else fails, so only that line can settle. */
    private val onlyA002 = P3i1Settle.manifest(mapOf(derivedUser.id to PurgeTargetAdapter { request ->
        val pending = request.namespace.pending
        if (pending.ownerUid == OWNER_A && pending.userAccessEpoch == A002) TargetOutcome.Removed else TargetOutcome.Failed("not this one")
    }), listOf(derivedUser))

    @Test fun R01_readingAnOldRecordNeverMakesItClean() = settle {
        assertEquals("R01 premise: fixture bytes", FIXTURE_SHA256, sha256(legacyBytes))
        assertTrue("R01 premise: the manifest names these bytes", manifest.contains("\"sha256\": \"$FIXTURE_SHA256\""))
        val file = legacyFile("legacy")
        val keys = disk(file).asMap().entries.associate { it.key.name to it.value::class.simpleName }
        assertEquals("R01 premise: the old writer's keys and types", mapOf(
            "owner_uid" to "String", "user_access_epoch" to "String", "krx_capability_epoch" to "String",
            "may_contain_premium_data" to "Boolean", "may_contain_krx_data" to "Boolean", "pending_purge_journal" to "String"), keys)

        val record = open(file)
        val read = P3i1Settle.confirmedRead(record.owner)
        assertTrue("R01: all seven control keys absent needs recovery, got ${read.control}", read.control is ControlRecordRead.MigrationOrRecoveryRequired)
        val closed = read as PurgeControlSnapshotRead.Closed
        assertTrue("R01: closed for migration/recovery, got ${closed.reasons}",
            PurgeControlSnapshotRead.ClosedReason.CONTROL_MIGRATION_OR_RECOVERY in closed.reasons)
        assertEquals("R01: the four-field lines in their order", LEGACY_JOURNAL, (read.journal as PurgeControlSnapshotRead.Journal.Present).raw)
        assertEquals("R01: reading opens no write scope", 0, record.store.storage.writes)
        assertEquals("R01: reading preserves the fixture bytes", FIXTURE_SHA256, sha256(file.readBytes()))

        var calls = 0
        val everything = P3i1Settle.Purgers { _ -> calls++; error("R01: no line of a record owed recovery reaches a purger") }
        val run = P3i1Settle.once(record.owner, everything)
        assertEquals("R01: every line waits for recovery", listOf(Hold.CONTROL_NOT_READY, Hold.CONTROL_NOT_READY), run.work.map { it.hold })
        assertEquals("R01: no purge, no plan", 0 to Plan.NothingToSave, calls to run.plan)
        assertEquals("R01: settling opens no write scope", 0, record.store.storage.writes)
        assertEquals("R01: settling preserves the fixture bytes", FIXTURE_SHA256, sha256(file.readBytes()))

        val cache = resource("fixtures/v122/fxi_cache.v122.preferences_pb")
        assertEquals("R01 premise: the v1.2.2 capture", 354 to V122_SHA256, cache.size to sha256(cache))
        val v122 = File(folder.root, "v122").also { check(it.mkdir()) }
        File(v122, "fxi_cache.preferences_pb").writeBytes(cache)
        val absent = File(v122, "fxi_access_epoch.preferences_pb")
        assertFalse("R01 premise: that app had no access-epoch file", absent.exists())
        val fresh = P3i1Settle.confirmedRead(open(absent).owner)
        assertTrue("R01: no file needs recovery too, got ${fresh.control}", fresh.control is ControlRecordRead.MigrationOrRecoveryRequired)
        assertEquals("R01: no journal", PurgeControlSnapshotRead.Journal.Absent, fresh.journal)
        assertFalse("R01: reading creates no access-epoch file", absent.exists())
        assertEquals("R01: the cache is untouched", V122_SHA256, sha256(File(v122, "fxi_cache.preferences_pb").readBytes()))
    }

    @Test fun R02_recoveryRetiresEachAxisOnce_acrossInterruptionAndRestart() = settle {
        val file = legacyFile("recovered")
        val first = open(file)
        first.store.storage.before = true
        assertTrue("R02 premise: a failure before the write", recover(first) is ControlSchemaUpgradeResult.Unconfirmed)
        assertEquals("R02: an interrupted recovery leaves the old record", FIXTURE_SHA256, sha256(file.readBytes()))
        val second = restart(first)
        assertTrue(recover(second) is ControlSchemaUpgradeResult.Confirmed)
        val landed = disk(file)
        assertEquals("R02: old lines kept in order, only the missing USER axis added", RECOVERED_JOURNAL, landed[JOURNAL])
        assertEquals("R02: the owner is kept", OWNER_A, landed[DataStoreAccessEpochStore.OWNER_UID])
        val user = landed[DataStoreAccessEpochStore.USER_EPOCH]
        val capability = landed[DataStoreAccessEpochStore.KRX_EPOCH]
        assertTrue("R02: two fresh epochs, got $user / $capability", user != null && capability != null && user != capability &&
            user !in OLD_EPOCHS && capability !in OLD_EPOCHS)
        assertEquals("R02: schema 2", 2, landed[intPreferencesKey(ControlRecordKeys.SCHEMA)])
        for (key in ControlRecordKeys.required(2)) assertEquals("R02: $key empty", "[]", landed[ControlRecordKeys.payload(key)])

        val lost = legacyFile("lost")
        val before = open(lost)
        before.store.storage.afterScope = true
        assertTrue("R02 premise: the write landed and its answer was lost", recover(before) is ControlSchemaUpgradeResult.Unconfirmed)
        val afterLoss = disk(lost)
        assertEquals("R02 premise: it landed", RECOVERED_JOURNAL, afterLoss[JOURNAL])
        val restarted = restart(before)
        assertTrue("R02: the restart confirms instead of retiring again", recover(restarted) is ControlSchemaUpgradeResult.Confirmed)
        val again = disk(lost)
        assertEquals("R02: no second obligation", RECOVERED_JOURNAL, again[JOURNAL])
        assertEquals("R02: no second rotation", afterLoss[DataStoreAccessEpochStore.USER_EPOCH], again[DataStoreAccessEpochStore.USER_EPOCH])
        assertEquals("R02: no second rotation", afterLoss[DataStoreAccessEpochStore.KRX_EPOCH], again[DataStoreAccessEpochStore.KRX_EPOCH])
    }

    @Test fun R03_aRemovalIsSettledOnlyWhenTheDiskShowsIt() = settle {
        val normal = recovered("normal")
        val plain = P3i1Settle.once(normal.owner, onlyA002)
        assertEquals("R03 premise: all three lines are eligible",
            listOf(null, null, null), plain.work.map { it.hold })
        assertEquals("R03 premise: only A's a002 line settles", listOf(2), (plain.plan as Plan.Remove).indices)
        assertEquals(Confirmation.SAVED, plain.confirmation)
        assertEquals("R03: only that line went", LEGACY_JOURNAL, journal(normal))

        val before = recovered("before")
        val failedBefore = P3i1Settle.once(before.owner, onlyA002, beforeApply = { before.store.storage.before = true })
        assertEquals("R03: a write that never ran is not saved", Confirmation.NOT_SAVED, failedBefore.confirmation)
        assertEquals("R03: the line is still owed", RECOVERED_JOURNAL, journal(before))
        assertEquals("R03: the retry settles it", Confirmation.SAVED, P3i1Settle.once(before.owner, onlyA002).confirmation)
        assertEquals(LEGACY_JOURNAL, journal(before))

        val after = recovered("after")
        val failedAfter = P3i1Settle.once(after.owner, onlyA002,
            beforeApply = { after.store.storage.after = true },
            beforeReread = {
                assertEquals("R03 premise: the cache already shows the removal", LEGACY_JOURNAL, after.store.raw()[JOURNAL])
                assertEquals("R03 premise: the file does not", RECOVERED_JOURNAL, journal(after))
            })
        assertEquals("R03: a cached write that never reached the file is not saved", Confirmation.NOT_SAVED, failedAfter.confirmation)
        assertEquals("R03: the line is still owed", RECOVERED_JOURNAL, journal(after))

        val lost = recovered("lost")
        val answerLost = P3i1Settle.once(lost.owner, onlyA002, beforeApply = { lost.store.storage.afterScope = true })
        assertEquals("R03: a landed write whose answer was lost is confirmed from the disk", Confirmation.SAVED, answerLost.confirmation)
        assertEquals(LEGACY_JOURNAL, journal(lost))

        val barrier = recovered("barrier")
        val unconfirmed = P3i1Settle.once(barrier.owner, onlyA002,
            beforeApply = { barrier.store.storage.after = true },
            beforeReread = { barrier.store.storage.before = true })
        assertEquals("R03: no confirmed read, nothing settled", Confirmation.UNCONFIRMED, unconfirmed.confirmation)

        val other = recovered("other")
        var landed: Preferences? = null
        val unattributable = P3i1Settle.once(other.owner, onlyA002,
            beforeApply = { other.store.storage.afterScope = true },
            beforeReread = {
                landed = disk(other.file)
                other.owner.journalRetired(LossObligation(OWNER_A, PurgeScope.USER, A000))
            })
        val now = disk(other.file)
        assertEquals("R03 premise: the removal landed before the other writer", LEGACY_JOURNAL, checkNotNull(landed)[JOURNAL])
        assertEquals("R03 premise: the other writer changed only the journal", without(checkNotNull(landed)), without(now))
        assertEquals("R03 premise: a journal that is neither the plan's nor its premise",
            "$LEGACY_JOURNAL\n$OWNER_A|$A000||USER|UNKNOWN", now[JOURNAL])
        assertEquals("R03: it is not attributed", Confirmation.UNCONFIRMED, unattributable.confirmation)

        val last = open(File(folder.root, "last.preferences_pb"))
        seed(last, owner = "u-a", user = "U1", capability = "C1", journal = "u-a|U0||USER|SIGN_OUT")
        val lastRun = P3i1Settle.once(last.owner, P3i1Settle.manifest(mapOf(derivedUser.id to PurgeTargetAdapter { TargetOutcome.Removed }),
            listOf(derivedUser)), beforeApply = { last.store.storage.afterScope = true })
        assertEquals("R03: the last line's lost answer is confirmed from the disk", Confirmation.SAVED, lastRun.confirmation)
        assertNull("R03: the key is gone", journal(last))
        assertEquals("R03: a new owner finds no journal", PurgeControlSnapshotRead.Journal.Absent,
            P3i1Settle.confirmedRead(restart(last).owner).journal)
    }

    @Test fun R05_damagedOrForeignStatesAreNotRecoveredOrReattributed() = settle {
        for ((label, change, reason) in listOf<Triple<String, (MutablePreferences) -> Unit, RecoveryReason>>(
            Triple("a control payload without its schema", { it[stringPreferencesKey("seal_v1")] = "[]" }, RecoveryReason.UnreadableRecord),
            Triple("a schema of the wrong type", { it[stringPreferencesKey(ControlRecordKeys.SCHEMA)] = "2" }, RecoveryReason.UnreadableRecord),
            Triple("a line from a later build", { it[JOURNAL] = "$LEGACY_JOURNAL\nfrom|a|later|build|with|fields" }, RecoveryReason.JournalMigrationRequired)
        )) {
            val file = legacyFile(label.replace(' ', '-'))
            val record = open(file)
            record.store.data.edit { change(it) }
            val bytes = file.readBytes()
            val result = recover(record)
            assertTrue("R05: $label is not recovered, got $result",
                result is ControlSchemaUpgradeResult.RecoveryRequired && result.reason == reason)
            assertEquals("R05: $label — nothing written", sha256(bytes), sha256(file.readBytes()))
        }

        val switched = open(legacyFile("switched"))
        switched.owner.bindOwner(OWNER_B)
        assertTrue("R05 premise: recovery after B binds", recover(switched) is ControlSchemaUpgradeResult.Confirmed)
        assertEquals("R05 premise: B is bound", OWNER_B, disk(switched.file)[DataStoreAccessEpochStore.OWNER_UID])
        val work = PurgeSettlementEngine.work(P3i1Settle.confirmedRead(switched.owner))
        val raws = work.map { it.raw }
        assertEquals("R05: A's old lines in their order, then A's switch line, then B's recovery line",
            LEGACY_JOURNAL.lines() + "$OWNER_A|$A002|$C002|CAPABILITY,USER|IDENTITY_SWITCH", raws.take(3))
        assertTrue("R05 premise: B's line names B", raws[3].startsWith("$OWNER_B|") && raws[3].endsWith("|USER|UNKNOWN"))
        assertEquals("R05: the unknown line keeps B", OWNER_B, work[0].keepByAxis.getValue(PurgeScope.CAPABILITY).currentOwnerUid)
        assertNull("R05: the unknown line carries no known retirement", work[0].namespace)
        assertEquals("R05: A's lines are A's, B's is B's", listOf(OWNER_A, OWNER_A, OWNER_B),
            work.drop(1).map { checkNotNull(it.namespace).ownerUid })
        assertEquals("R05: and so are the obligations they carry", listOf(OWNER_A, OWNER_A, OWNER_B),
            work.drop(1).map { checkNotNull(it.namespace).pending.ownerUid })
    }

    @Test fun B6_KEEP_ONLY_emptyKeepAfterRecovery() = settle {
        for (case in listOf("v122", "replacement")) {
            val dir = File(folder.root, case).also { check(it.mkdir()) }
            val access = File(dir, "fxi_access_epoch.preferences_pb")
            val cache = File(dir, "fxi_cache.preferences_pb")
            if (case == "v122") {
                val bytes = resource("fixtures/v122/fxi_cache.v122.preferences_pb")
                assertEquals("B6_KEEP_ONLY v122 source", 354 to V122_SHA256, bytes.size to sha256(bytes))
                cache.writeBytes(bytes)
                assertFalse("B6_KEEP_ONLY v122 absent access", access.exists())
            } else {
                access.writeBytes(byteArrayOf(0x0f))
            }
            val record = open(access)
            val files = SettlementKeepFiles(File(dir, "targets"), record.owner)
            val retired = KeepDestination.entries.map { files.put(it, "previous", "U0", "C0") }
            if (case == "replacement") {
                val replaced = P3i1Settle.confirmedRead(record.owner)
                assertEquals("B6_KEEP_ONLY replacement on disk", "|||CAPABILITY,USER|UNKNOWN", journal(record))
                assertTrue("B6_KEEP_ONLY replacement needs recovery", replaced.control is ControlRecordRead.MigrationOrRecoveryRequired)
            }
            assertTrue("B6_KEEP_ONLY $case recovery", recover(record) is ControlSchemaUpgradeResult.Confirmed)
            val raw = journal(record)
            assertEquals("B6_KEEP_ONLY $case raw", "|||CAPABILITY,USER|UNKNOWN", raw)
            val run = PurgeSettlementRunner(record.owner).runOnce(files.executor()::execute) as PurgeSettlementRunner.Result.Attempt
            assertEquals("B6_KEEP_ONLY $case removed files", retired.size, files.removals)
            assertTrue("B6_KEEP_ONLY $case no old files", retired.none { it.exists() })
            assertTrue("B6_SCOPE $case empty keep", files.calls.all { (_, keep) ->
                keep.source === run.read && keep.currentOwnerUid == null && keep.raw == raw && keep.cause == PurgeCause.UNKNOWN
            })
            val capability = listOf(KeepDestination.GRAPH_RECORDER, KeepDestination.GRAPH_V2_KRX, KeepDestination.RUNTIME)
            assertEquals("B6_KEEP_ONLY $case C routing", capability,
                files.calls.filter { it.second.axis == PurgeScope.CAPABILITY }.map { it.first })
            assertEquals("B6_KEEP_ONLY $case U routing", KeepDestination.entries.toSet(),
                files.calls.filter { it.second.axis == PurgeScope.USER }.map { it.first }.toSet())
            assertEquals("B6_SCOPE $case owner routing", listOf("datastore:fxi_cache#rates", "datastore:fxi_cache#last_bank",
                "datastore:fxi_graph_preferences", "file:graph_cache", "file:news_cache", "prefs:push_prefs",
                "datastore:fxi_bank_preferences"), files.ownerCalls)
            assertEquals("B6_KEEP_ONLY $case last occurrence", listOf(0), (run.plan as? Plan.Remove)?.indices)
            assertEquals("B6_KEEP_ONLY $case saved", Confirmation.SAVED, run.confirmation)
            assertNull("B6_KEEP_ONLY $case restarted", journal(restart(record)))
            if (case == "v122") assertEquals("B6_KEEP_ONLY v122 cache", V122_SHA256, sha256(cache.readBytes()))
        }
    }

    private suspend fun recover(record: P3i1Record) = record.store.control.recoverSchemaAbsentLegacy()

    private suspend fun recovered(name: String): P3i1Record {
        val record = open(legacyFile(name))
        check(recover(record) is ControlSchemaUpgradeResult.Confirmed) { "premise: recovery confirmed" }
        check(journal(record) == RECOVERED_JOURNAL) { "premise: recovered journal" }
        return record
    }

    /** Every value but the journal and the owner's barrier, by key name. */
    private fun without(preferences: Preferences): Map<String, Any> =
        preferences.asMap().entries.filter { it.key.name != JOURNAL.name && it.key.name != "read_barrier" }
            .associate { it.key.name to it.value }

    private companion object {
        const val FIXTURE_SHA256 = "c57d76f8f5fba592c0767db754edf722fe6314b0f2cddf4cd425624c658afce6"
        const val V122_SHA256 = "d91a05a9f16aaf63f35b8474859315cd03d6443e7aeaa77b8bb20ebc5ed78bb2"
        const val OWNER_A = "p3i1-fixture-uid-a"
        const val OWNER_B = "p3i1-fixture-uid-b"
        const val A000 = "00000000-0000-4000-8000-00000000a000"
        const val A002 = "00000000-0000-4000-8000-00000000a002"
        const val C002 = "00000000-0000-4000-8000-00000000c002"
        const val LEGACY_JOURNAL = "|||CAPABILITY\n" +
            "p3i1-fixture-uid-a|00000000-0000-4000-8000-00000000a001|00000000-0000-4000-8000-00000000c001|CAPABILITY,USER"
        const val RECOVERED_JOURNAL = "$LEGACY_JOURNAL\n$OWNER_A|$A002|$C002|USER|UNKNOWN"
        val OLD_EPOCHS = setOf(
            "00000000-0000-4000-8000-00000000a001", "00000000-0000-4000-8000-00000000c001", A002, C002)
    }
}
