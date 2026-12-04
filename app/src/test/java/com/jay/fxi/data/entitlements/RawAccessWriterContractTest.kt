package com.jay.fxi.data.entitlements

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import com.jay.fxi.data.entitlements.control.*
import com.jay.fxi.data.entitlements.purge.P3i1Settle
import com.jay.fxi.data.entitlements.purge.PurgeControlSnapshotRead
import com.jay.fxi.data.entitlements.purge.PurgeCause
import com.jay.fxi.data.entitlements.purge.PurgeSettlementEngine
import com.jay.fxi.data.entitlements.purge.PurgeSettlementRunner
import com.jay.fxi.data.entitlements.purge.PurgeJournalCodec
import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class RawAccessWriterContractTest {
    @get:Rule val folder = TemporaryFolder()
    private val key = DataStoreAccessEpochStore.PURGE_JOURNAL
    private val legacy = "old|u|c|USER,CAPABILITY"
    private val current = "other||c|CAPABILITY|SIGN_OUT"
    private val rows = listOf(legacy, current, legacy, "old|u||USER|FUTURE", "old|u||USER|SIGN_OUT|6", "broken", "old|||USER,")
        .joinToString("\n")

    private suspend fun <R> open(file: File, body: suspend (ControlStoreTestStorage) -> R): R {
        val r = ControlStoreTestStorage(file)
        try { return body(r) } finally { r.close() }
    }

    @Test fun B6_RAW_writers() = runBlocking {
        for (kind in listOf("mark", "bind", "sign-out", "intent", "rotation", "unverified", "retired")) {
            val file = File(folder.root, "$kind.preferences_pb")
            val expected = open(file) { r ->
                r.seed()
                r.owner.bindOwner("A")
                r.data.edit {
                    it[DataStoreAccessEpochStore.USER_EPOCH] = if (kind == "retired") "live-u" else "u"
                    it[DataStoreAccessEpochStore.KRX_EPOCH] = "c"
                    it[key] = rows
                }
                val extra = when (kind) {
                    "mark" -> {
                        val writes = r.storage.writes
                        r.owner.markMayContainData(true, false)
                        assertEquals("B6_RAW mark positive", writes + 1, r.storage.writes)
                        r.owner.markMayContainData(true, false)
                        assertEquals("B6_RAW mark no-op", writes + 1, r.storage.writes)
                        null
                    }
                    "intent" -> { r.owner.beginSignOut("A"); null }
                    "bind" -> { r.owner.bindOwner("B"); "A|u|c|CAPABILITY,USER|IDENTITY_SWITCH" }
                    "sign-out" -> { r.owner.beginSignOut("A"); r.owner.signOut(); "A|u|c|CAPABILITY,USER|SIGN_OUT" }
                    "rotation" -> {
                        r.owner.beginRotation(false, true, PurgeCause.UNCLEAN_RESTART)
                        "A||c|CAPABILITY|UNCLEAN_RESTART"
                    }
                    "unverified" -> { r.owner.retireUnverifiedStart(); "A|u|c|CAPABILITY,USER|UNVERIFIED_START" }
                    else -> {
                        val obligation = LossObligation("old", PurgeScope.USER, "u")
                        r.owner.journalRetired(obligation, PurgeCause.PREMIUM_REVOKE)
                        r.owner.journalRetired(obligation, PurgeCause.PREMIUM_REVOKE)
                        "old|u||USER|PREMIUM_REVOKE"
                    }
                }
                listOfNotNull(rows, extra).joinToString("\n")
            }
            open(file) { r ->
                assertArrayEquals("B6_RAW $kind disk", expected.toByteArray(), r.raw()[key]?.toByteArray())
                val snapshot = P3i1Settle.confirmedRead(r.owner)
                assertEquals("B6_RAW_READ confirmed bytes", expected,
                    (snapshot.journal as PurgeControlSnapshotRead.Journal.Present).raw)
                val pending = r.owner.load().pendingPurges
                assertEquals("B6_RAW_READ legacy", PendingPurge("old", "u", "c", PurgeScope.entries.toSet()), pending[0])
                assertEquals("B6_RAW_READ five", PendingPurge("other", null, "c", setOf(PurgeScope.CAPABILITY)), pending[1])
                assertEquals("B6_RAW_READ duplicate", pending[0], pending[2])
                assertEquals("B6_RAW_READ opaque and damaged", List(4) { PurgeJournalCodec.WIDENED }, pending.subList(3, 7))
                val refusal = runCatching { r.owner.completePurges(pending) }.exceptionOrNull()
                assertTrue("B6_RAW typed removal closed", refusal is UnsupportedOperationException)
            }
        }
    }

    @Test fun B6_RAW_controlRecovery() = runBlocking {
        val hold = HoldRecoveryFixtures.input(h = HoldRecoveryFixtures.hold(floor = false), g = null)
        val intent = """{"id":"i","sessionId":"prior","ownerUid":"A","axis":"USER","targetEpoch":"u"}"""
        val intentRecord = NamespaceSettlementFixtures.raw(seals = "[]").toMutablePreferences().apply {
            this[ControlStoreTestStorage.RECOVERY] = "[$intent]"
        }
        val records = mapOf(
            "namespace" to NamespaceSettlementFixtures.raw(),
            "current-null" to CurrentNullFixtures.raw(),
            "retired" to RetiredNamespaceFixtures.raw(),
            "retired-null" to RetiredNullFixtures.raw(),
            "intent" to intentRecord,
            "hold" to HoldRecoveryFixtures.before(hold, siblings = false)
        )
        val known = listOf(legacy, current, legacy).joinToString("\n")
        for ((name, record) in records) {
            var changed = 0
            for (opaque in listOf(false, true)) {
                val file = File(folder.root, "$name-$opaque.preferences_pb")
                val original = if (opaque) rows else known
                val previous = open(file) { r ->
                    r.data.updateData { record.toMutablePreferences().apply { this[key] = original } }
                    r.control.trackingLifetimeId.value
                }
                open(file) { r ->
                    val runtime = AccessRestartCoordinator(r.owner, AccessPurgePort { error("unexpected purge") },
                        { false }, BootReadingSource { BootReading("boot", 11000) }, { _, _, _ -> null }) { source, executor ->
                        HoldRecoveryClosure.AfterRestart(source, executor, previous, true, true)
                    }
                    val step = runtime.step(RestartIdentity.SAME_UID, 3, 2, true)
                    if (!opaque) assertTrue("B6_RAW $name confirmed control",
                        step in setOf(RestartStep.RecoverIntent, RestartStep.SettleSeal, RestartStep.RecoverHold))
                    else assertTrue("B6_RAW $name opaque refused", step is RestartStep.Blocked)
                }
                open(file) { r ->
                    val raw = checkNotNull(r.raw()[key])
                    if (raw != original) changed++
                    assertEquals("B6_RAW $name control writes", 1, changed)
                    if (opaque) assertArrayEquals("B6_RAW $name opaque bytes", rows.toByteArray(), raw.toByteArray())
                    else {
                        assertArrayEquals("B6_RAW $name survivors", known.toByteArray(),
                            raw.substringBeforeLast('\n').toByteArray())
                        val cause = if (name == "hold") "CAPABILITY_REVOKE" else "UNKNOWN"
                        assertTrue("B6_RAW $name appended cause", raw.endsWith("|$cause"))
                    }
                }
            }
        }
    }

    @Test fun B6_RAW_legacyRestart() = runBlocking {
        for (fault in listOf("before", "afterScope")) {
            val file = File(folder.root, "$fault.preferences_pb")
            file.writeBytes(checkNotNull(javaClass.classLoader!!.getResourceAsStream(
                "fixtures/p3i1/fxi_access_epoch.legacy.preferences_pb")).use { it.readBytes() })
            val original = open(file) { r ->
                val raw = checkNotNull(r.raw()[key])
                r.storage.before = fault == "before"
                r.storage.afterScope = fault == "afterScope"
                assertTrue("B6_RAW recovery $fault lost", r.control.recoverSchemaAbsentLegacy() is ControlSchemaUpgradeResult.Unconfirmed)
                raw
            }
            val landed = open(file) { r ->
                assertTrue("B6_RAW recovery $fault confirmed", r.control.recoverSchemaAbsentLegacy() is ControlSchemaUpgradeResult.Confirmed)
                r.raw()
            }
            open(file) { r ->
                val after = checkNotNull(r.raw()[key])
                assertEquals("B6_RAW recovery survivors", original, after.substringBeforeLast('\n'))
                assertTrue("B6_RAW recovery cause", after.endsWith("|USER|UNKNOWN"))
                assertTrue("B6_RAW recovery retry", r.control.recoverSchemaAbsentLegacy() is ControlSchemaUpgradeResult.Confirmed)
                assertEquals("B6_RAW recovery no second rotation", landed, r.raw())
            }
        }
    }

    @Test fun B6_RAW_nullRotationLossDoesNotRotateTheNewEpoch() = runBlocking {
        for (fault in listOf("before", "afterScope")) {
            val file = File(folder.root, "null-$fault.preferences_pb")
            lateinit var first: ControlStoreTestStorage
            var armed = false
            var writes = 0
            first = ControlStoreTestStorage(file) { data ->
                object : DataStore<Preferences> by data {
                    override suspend fun updateData(transform: suspend (Preferences) -> Preferences) =
                        data.updateData { old ->
                            val next = transform(old)
                            if (armed && old[DataStoreAccessEpochStore.KRX_EPOCH] == null &&
                                next[DataStoreAccessEpochStore.KRX_EPOCH] != null) {
                                armed = false
                                writes++
                                first.storage.before = fault == "before"
                                first.storage.afterScope = fault == "afterScope"
                            }
                            next
                        }
                }
            }
            val tracker = first.control.trackingLifetimeId.value
            try {
                first.seed()
                first.data.edit {
                    it[DataStoreAccessEpochStore.OWNER_UID] = "A"
                    it[DataStoreAccessEpochStore.USER_EPOCH] = "u"
                }
                val runtime = AccessRestartCoordinator(first.owner, AccessPurgePort { error("unexpected purge") },
                    { false }, BootReadingSource { BootReading("boot", 10) }, { _, _, _ -> null }) { _, _ -> null }
                val axes = setOf(PurgeScope.CAPABILITY)
                armed = true
                val failed = runCatching {
                    runtime.rotateAfterConfirmation(first.owner.load(), axes, 1, axes, PurgeCause.CAPABILITY_REVOKE) {
                        error("a null seal owns the rotation")
                    }
                }
                assertEquals("B6_RAW null $fault attempted rotation", 1, writes)
                assertTrue("B6_RAW null $fault lost reply", failed.isFailure)
            } finally { first.close() }
            val landedEpoch = open(file) { r -> r.owner.load().krxCapabilityEpoch }
            open(file) { r ->
                val runtime = AccessRestartCoordinator(r.owner, AccessPurgePort { error("unexpected purge") },
                    { false }, BootReadingSource { BootReading("boot", 10) }, { _, _, _ -> null }) { source, executor ->
                    HoldRecoveryClosure.AfterRestart(source, executor, tracker, true, true)
                }
                var step: RestartStep = RestartStep.ReRead
                repeat(5) { if (step != RestartStep.Purge) step = runtime.step(RestartIdentity.SAME_UID, 1, 1, true) }
                assertEquals("B6_RAW null $fault restart handoff", RestartStep.Purge, step)
                val after = r.owner.load()
                assertNotNull("B6_RAW null $fault confirmed epoch", after.krxCapabilityEpoch)
                if (fault == "afterScope") assertEquals("B6_RAW null landed epoch preserved", landedEpoch, after.krxCapabilityEpoch)
                val cause = if (fault == "before") "UNKNOWN" else "CAPABILITY_REVOKE"
                assertEquals("B6_RAW null $fault one retirement", "A|||CAPABILITY|$cause", r.raw()[key])
            }
        }
    }

    @Test fun B6_RAW_signOutLossAcrossOwners() = runBlocking {
        for (fault in listOf("before", "afterScope")) {
            val file = File(folder.root, "sign-out-$fault.preferences_pb")
            open(file) { r ->
                r.seed()
                r.owner.bindOwner("A")
                r.data.edit {
                    it[DataStoreAccessEpochStore.USER_EPOCH] = "u"
                    it[DataStoreAccessEpochStore.KRX_EPOCH] = "c"
                    it[key] = rows
                }
                assertEquals("B6_RAW $fault durable intent", "A", r.owner.beginSignOut("A").teardownOwedFor)
                r.storage.before = fault == "before"
                r.storage.afterScope = fault == "afterScope"
                assertTrue("B6_RAW $fault lost response", runCatching { r.owner.signOut() }.exceptionOrNull() is java.io.IOException)
            }
            val landed = open(file) { r ->
                val before = r.owner.load()
                assertEquals("B6_RAW $fault owner before retry", if (fault == "before") "A" else null, before.ownerUid)
                val after = r.owner.signOut()
                if (fault == "afterScope") assertEquals("B6_RAW landed loss no second rotation", before, after)
                assertEquals("B6_RAW $fault exact retirement", rows + "\nA|u|c|CAPABILITY,USER|SIGN_OUT", r.raw()[key])
                after
            }
            open(file) { r -> assertEquals("B6_RAW $fault new owner retry", landed, r.owner.signOut()) }
        }
    }

    @Test fun B6_RAW_exclusionAndAppend() = runBlocking {
        val file = File(folder.root, "locked.preferences_pb")
        val updates = AtomicInteger()
        val expected: String
        val r = ControlStoreTestStorage(file) { real ->
            object : DataStore<Preferences> by real {
                override suspend fun updateData(transform: suspend (Preferences) -> Preferences): Preferences {
                    updates.incrementAndGet()
                    return real.updateData(transform)
                }
            }
        }
        try {
            r.seed()
            r.owner.bindOwner("A")
            val baselineUpdates = updates.get()
            val base = r.storage.writes
            r.owner.markMayContainData(true, false)
            assertEquals("B6_RAW exclusion positive", base + 1, r.storage.writes)
            assertEquals("B6_RAW update positive", baselineUpdates + 1, updates.get())
            val entered = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            val read = async {
                r.owner.underExclusion {
                    assertNotNull("B6_RAW locked read", it)
                    entered.complete(Unit)
                    release.await()
                    PurgeResult.Completed
                }
            }
            entered.await()
            val whileHeld = updates.get()
            val writer = async(start = CoroutineStart.UNDISPATCHED) { r.owner.bindOwner("B") }
            assertEquals("B6_RAW writer excluded", whileHeld, updates.get())
            assertFalse("B6_RAW writer unfinished", writer.isCompleted)
            release.complete(Unit)
            assertEquals("B6_RAW callback completed", PurgeResult.Completed, read.await())
            assertEquals("B6_RAW writer resumed", "B", writer.await().ownerUid)
            val row = "B|old-u|old-c|CAPABILITY,USER|ACCOUNT_DELETION"
            val prior = r.raw()[key]
            expected = "$prior\n$row"
            assertTrue("B6_RAW reappend saved", r.owner.withDeletionAppend(row) { _, append ->
                val saved = append()
                assertFalse("B6_RAW reappend once", append())
                saved
            })
            assertEquals("B6_RAW reappend disk", "$prior\n$row", r.raw()[key])
            assertFalse("B6_RAW reappend retry", r.owner.withDeletionAppend(row) { _, append -> append() })
        } finally { r.close() }
        open(file) { reopened ->
            assertArrayEquals("B6_RAW reappend reopened", expected.toByteArray(), reopened.raw()[key]?.toByteArray())
        }
    }

    @Test fun B6_RAW_reappendReplyLoss() = runBlocking {
        val row = "A|old-u|old-c|CAPABILITY,USER|ACCOUNT_DELETION"
        for (fault in listOf("before", "afterScope")) {
            val file = File(folder.root, "append-$fault.preferences_pb")
            val before = open(file) { r ->
                r.seed()
                val state = r.owner.bindOwner("A")
                r.storage.before = fault == "before"
                r.storage.afterScope = fault == "afterScope"
                val result = runCatching { r.owner.withDeletionAppend(row) { _, append -> append() } }
                assertTrue("B6_RAW append $fault response lost", result.exceptionOrNull() is java.io.IOException)
                state
            }
            open(file) { r ->
                val present = r.raw()[key] == row
                assertEquals("B6_RAW append $fault landing", fault == "afterScope", present)
                var observed = 0
                val saved = r.owner.withDeletionAppend(row) { _, append ->
                    observed++
                    append()
                }
                assertEquals("B6_RAW append $fault confirmed observation", 1, observed)
                assertEquals("B6_RAW append $fault retry", !present, saved)
            }
            open(file) { r ->
                assertEquals("B6_RAW append $fault one occurrence", row, r.raw()[key])
                assertEquals("B6_RAW append $fault namespace", before, r.owner.load().copy(pendingPurges = emptyList()))
            }
        }
    }
}


/** Transfer an in-memory identity fixture's obligations to the real occurrence runner and return its confirmed remainder. */
internal suspend fun settleIdentityFixture(file: File, record: AccessEpochRecord): AccessEpochRecord =
    // Callers run under a test scheduler. Suspending there on real storage lets virtual time fire the storage
    // deadlines at once and advance the scenario's own timers, so the real file work blocks the calling thread instead.
    runBlocking(Dispatchers.IO) {
        val r = ControlStoreTestStorage(file)
        try {
            r.seed()
            r.data.edit { p ->
                record.ownerUid?.let { p[DataStoreAccessEpochStore.OWNER_UID] = it }
                record.userAccessEpoch?.let { p[DataStoreAccessEpochStore.USER_EPOCH] = it }
                record.krxCapabilityEpoch?.let { p[DataStoreAccessEpochStore.KRX_EPOCH] = it }
                p[DataStoreAccessEpochStore.PURGE_JOURNAL] = record.pendingPurges.joinToString("\n") {
                    PurgeJournalCodec.encode(com.jay.fxi.data.entitlements.purge.JournalEntry.Owed(it, PurgeCause.UNKNOWN))
                }
            }
            record.copy(pendingPurges = settleFixtureOccurrences(r.owner).pendingPurges)
        } finally { r.close() }
    }

/** Models completed fixture targets, preserving the runner's occurrence and storage checks. */
internal suspend fun settleFixtureOccurrences(
    owner: DataStoreAccessEpochStore,
    select: (Set<PurgeScope>) -> Boolean = { true }
): AccessEpochRecord {
    val result = PurgeSettlementRunner(owner).runOnce { line, _ ->
        if (select(line.axes)) PurgeResult.Completed else PurgeResult.Deferred("unselected fixture occurrence")
    }
    assertEquals("fixture requires saved occurrences", PurgeSettlementEngine.Confirmation.SAVED,
        (result as? PurgeSettlementRunner.Result.Attempt)?.confirmation)
    return owner.load()
}
