package com.jay.fxi.data.entitlements.purge

import androidx.datastore.preferences.core.edit
import com.jay.fxi.data.entitlements.*
import com.jay.fxi.data.entitlements.control.ControlStoreTestStorage
import com.jay.fxi.data.graph.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

@OptIn(ExperimentalCoroutinesApi::class)
class S6KrxGraphPurgeAggregationContractTest {
    @get:Rule val folder = TemporaryFolder()
    @Test fun m05_fakeDiskAndMemoryAggregateTruthfully() {
        for (memory in listOf("Removed", "Nothing", "Failed", "unknown"))
            for (disk in listOf("Removed", "Nothing", "Failed", "missing", "Failed+missing"))
                s63b2Test("M05", "$memory-$disk") { p, _ ->
                    val g = p.g; g.start()
                    val original = if (memory == "Nothing") p.need(g.session.inputs.filterIsInstance<com.jay.fxi.data.remote.TopicGraphInput.Continuity>()
                        .lastOrNull { it.authority.krxGraphStamp != null }?.authority?.krxGraphStamp, "actual ACK-only CAP original")
                    else g.adopt().krxGraphStamp!!
                    val coordinator = g.readyCoordinator()
                    g.session.capEnd()
                    var namespace = p.namespace(original)
                    if (memory == "Failed") namespace = namespace.copy(ownerUid = "foreign")
                    if (memory == "unknown") namespace = namespace.copy(currentKrxCapabilityEpoch = null)
                    val target = p.memoryTarget
                    p.eq("real memory target participates on CAP axis", setOf(PurgeScope.USER, PurgeScope.CAPABILITY), target.scopes)
                    val actualAdapter = p.adapter(coordinator)
                    var memoryCalls = 0
                    var memoryAnswer: TargetOutcome? = null
                    val memoryAdapter = PurgeTargetAdapter { request ->
                        memoryCalls++; actualAdapter.purge(request).also { memoryAnswer = it }
                    }
                    val diskTarget = p.need(PurgeManifest.byId("file:graph_v2_krx"), "KRX disk manifest target")
                    // Fake disk inventory only. No production store or filesystem I/O.
                    val sentinel = mutableSetOf("old", "current", "foreign", "GENERAL")
                    if (disk == "Nothing") sentinel.remove("old")
                    var diskCalls = 0
                    val fakeDisk = PurgeTargetAdapter {
                        diskCalls++
                        if (disk.startsWith("Failed")) TargetOutcome.Failed("boundary-input: fake disk refusal")
                        else if (sentinel.remove("old")) TargetOutcome.Removed else TargetOutcome.NothingToRemove
                    }
                    val adapters = mutableMapOf(target.id to memoryAdapter)
                    if (disk != "missing") adapters[diskTarget.id] = fakeDisk
                    val fixture = listOf(target, diskTarget) + if (disk == "Failed+missing") listOf(
                        diskTarget.copy(id = "fake:missing-second-krx-disk")) else emptyList()
                    val result = ManifestScopePurger(adapters, fixture).purgeCapabilityScope(namespace)
                    p.eq("memory adapter really visited once", 1, memoryCalls)
                    when (memory) {
                        "Removed" -> p.eq("real memory removed its own payload", TargetOutcome.Removed, memoryAnswer)
                        "Nothing" -> p.eq("real empty memory answers only for itself", TargetOutcome.NothingToRemove, memoryAnswer)
                        else -> p.yes("real memory unknown/refusal is Failed", memoryAnswer is TargetOutcome.Failed)
                    }
                    p.eq("fake disk visitation is explicit", if (disk == "missing") 0 else 1, diskCalls)
                    when {
                        memory in setOf("Failed", "unknown") || disk.startsWith("Failed") ->
                            p.yes("failure outranks missing/deferred", result is PurgeResult.Failed)
                        disk == "missing" -> p.yes("missing fake disk remains Deferred", result is PurgeResult.Deferred)
                        else -> p.eq("only all fixture targets complete", PurgeResult.Completed, result)
                    }
                    p.yes("disk current, foreign and GENERAL sentinels survive", setOf("current", "foreign", "GENERAL").all { it in sentinel })
                    if (memory == "Removed" && result !is PurgeResult.Failed) p.rawRemoved(original)
                }
    }

    @Test fun m06_journalAndControlRecordsSurviveIncompletePurge() = s63b2Test("M06", "D1", "withheld", "Deferred", "Failed", "Completed") { p, col ->
        val g = p.g
        val memory = p.memoryTarget.copy(scopes = setOf(PurgeScope.USER, PurgeScope.CAPABILITY))
        val disk = p.need(PurgeManifest.byId("file:graph_v2_krx"), "disk fixture target")
        val visits = mutableListOf<String>()
        val adapters = mutableMapOf(memory.id to PurgeTargetAdapter { visits += "memory"; TargetOutcome.Removed })
        if (col == "Failed") adapters[disk.id] = PurgeTargetAdapter { visits += "disk"; TargetOutcome.Failed("boundary-input: fake disk failure") }
        if (col == "Completed") adapters[disk.id] = PurgeTargetAdapter { visits += "disk"; TargetOutcome.NothingToRemove }
        val cause = PurgeCause.CAPABILITY_REVOKE
        val purger = ManifestScopePurger(adapters, listOf(memory, disk), causeOf = { cause })
        g.start(); val old = g.adopt(); g.general()
        val control = g.r.h.store.record
        val raw = g.raw
        val original = p.need(old.krxGraphStamp, "actual raw K1 before fake-target settlement exercise")
        p.yes("raw payload is positively held independently of fake memory result", original in raw.krxSeriesOwners.values && g.krxKey in raw.series)
        val general = g.generalPrint()
        val floor = raw.versionFloor
        val visitsBefore = visits.toList()
        if (col == "D1" || col == "withheld") {
            if (col == "D1") g.session.d1() else g.session.cleanup.hold()
            p.eq("D1/WITHHELD does not start whole namespace purge", visitsBefore, visits)
            p.eq("D1/WITHHELD preserves persisted control/journal", control, g.r.h.store.record)
            p.eq("USER floor remains unchanged", floor, g.raw.versionFloor)
        } else {
            g.session.capEnd()
            val current = g.r.h.store.record
            p.eq("CAP purge preserves USER epoch", control.userAccessEpoch, current.userAccessEpoch)
            p.eq("CAP purge preserves owner", control.ownerUid, current.ownerUid)
            val retired = old.krxGraphStamp!!.scope.use.krxCapabilityEpoch
            val pending = p.need(current.pendingPurges.singleOrNull { it.krxCapabilityEpoch == retired },
                "PAC records the exact retired capability obligation")
            p.eq("only CAPABILITY is owed", setOf(PurgeScope.CAPABILITY), pending.scopes)
            val file = folder.newFolder().resolve("access.preferences_pb")
            g.r.h.store.record = runBlocking(Dispatchers.IO) {
                val storage = ControlStoreTestStorage(file)
                val journal = DataStoreAccessEpochStore.PURGE_JOURNAL
                try {
                    storage.seed()
                    storage.data.edit { prefs ->
                        current.ownerUid?.let { prefs[DataStoreAccessEpochStore.OWNER_UID] = it }
                        current.userAccessEpoch?.let { prefs[DataStoreAccessEpochStore.USER_EPOCH] = it }
                        current.krxCapabilityEpoch?.let { prefs[DataStoreAccessEpochStore.KRX_EPOCH] = it }
                        prefs[DataStoreAccessEpochStore.MAY_CONTAIN_PREMIUM] = current.mayContainPremiumData
                        prefs[DataStoreAccessEpochStore.MAY_CONTAIN_KRX] = current.mayContainKrxData
                        prefs[journal] = current.pendingPurges.joinToString("\n") {
                            PurgeJournalCodec.encode(JournalEntry.Owed(it, if (it == pending) cause else PurgeCause.UNKNOWN))
                        }
                    }
                    val before = storage.raw()
                    val runner = PurgeSettlementRunner(storage.owner)
                    suspend fun pass() = runner.runOnce { line, axis ->
                        val namespace = line.namespace
                        if (axis == PurgeScope.CAPABILITY && namespace?.pending == pending) {
                            purger.purgeCapabilityScope(checkNotNull(namespace))
                        } else PurgeResult.Deferred("another occurrence")
                    } as PurgeSettlementRunner.Result.Attempt

                    val first = pass()
                    val expectedVisits = if (col == "Deferred") listOf("memory") else listOf("memory", "disk")
                    p.eq("settlement visits the available targets", expectedVisits, visits)
                    if (col != "Completed") {
                        val rawPending = PurgeJournalCodec.encode(JournalEntry.Owed(pending, cause))
                        val result = first.results.single { it.raw == rawPending }.result
                        p.yes("fake disk leaves the selected operation incomplete",
                            if (col == "Deferred") result is PurgeResult.Deferred else result is PurgeResult.Failed)
                        p.eq("memory success does not settle incomplete scope", PurgeSettlementEngine.Plan.NothingToSave, first.plan)
                        p.eq("incomplete settlement preserves raw control and journal", before, storage.raw())
                        p.yes("journal is still positively held before explicit resume", pending in storage.owner.load().pendingPurges)
                        val resumeCalls = visits.size
                        adapters[disk.id] = PurgeTargetAdapter { visits += "disk-completed"; TargetOutcome.Removed }
                        val resumed = pass()
                        p.eq("retry revisits both outstanding targets", listOf("memory", "disk-completed"), visits.drop(resumeCalls))
                        p.eq("retry confirms only subsequently completed work", PurgeSettlementEngine.Confirmation.SAVED, resumed.confirmation)
                    } else {
                        p.eq("all-target completion confirms removal", PurgeSettlementEngine.Confirmation.SAVED, first.confirmation)
                    }
                    val after = storage.raw()
                    p.eq("settlement changes only the journal",
                        before.toMutablePreferences().apply { remove(journal) }.toPreferences(),
                        after.toMutablePreferences().apply { remove(journal) }.toPreferences())
                    val remainder = storage.owner.load().pendingPurges
                    p.eq("only the selected obligation leaves the journal", current.pendingPurges - pending, remainder)
                    current.copy(pendingPurges = remainder)
                } finally {
                    storage.close()
                }
            }
        }
        // The memory target is fake, so verify that the real recorder payload survived.
        p.yes("fake memory success does not fabricate physical REC removal", original in g.raw.krxSeriesOwners.values && g.krxKey in g.raw.series)
        p.eq("raw K1 data survives this fake-target fixture", g.print(raw.series.getValue(g.krxKey)), g.print(g.raw.series.getValue(g.krxKey)))
        p.unchangedGeneral(general, floor)
    }
}
