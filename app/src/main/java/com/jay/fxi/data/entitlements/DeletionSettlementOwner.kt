package com.jay.fxi.data.entitlements

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import com.jay.fxi.admission.DeletionGate
import com.jay.fxi.data.auth.AuthIdentityFence
import com.jay.fxi.data.entitlements.purge.*
import com.jay.fxi.data.entitlements.purge.PurgeSettlementEngine.LineWork
import com.jay.fxi.data.entitlements.purge.PurgeSettlementEngine.Confirmation
import com.jay.fxi.data.entitlements.purge.PurgeSettlementEngine.Plan
import com.jay.fxi.data.entitlements.purge.PurgeSettlementRunner.Result.Attempt
import com.jay.fxi.data.local.*
import java.io.IOException
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Close ingress and drain accepted writers before invoking use. Hold replacement bindings out
 * through its return. Supply the captured local fence or verified cold absence. */
internal interface SettlementWriterExclusion {
    suspend fun <T> withWritersClosed(record: DeletionRecord?, use: suspend (AuthIdentityFence?) -> T): T
}

/** P3i-6c §4: the deletion operation of the pass running in this context; the keep path's runtime questions carry it. */
internal class DeletionPassOperation(val operationId: String) : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<DeletionPassOperation>
}

internal class DeletionPreferenceInputs(
    val graph: (AuthIdentityFence?) -> PreferencePurgeInputs<BackupableUserIntentStore>,
    val userIntent: (AuthIdentityFence?) -> PreferencePurgeInputs<DataStore<Preferences>>,
    val freeGraph: (AuthIdentityFence?) -> PreferencePurgeInputs<DataStore<Preferences>>,
    val freeTab: (AuthIdentityFence?) -> PreferencePurgeInputs<DataStore<Preferences>>
) {
    fun target(id: String, fence: AuthIdentityFence?): DeletionPreferencePurge = when (id) {
        GraphSelectionPurgeAdapter.TARGET_ID -> graph(fence).run { GraphSelectionDeletionPurge(store, drain, readPersisted) }
        "datastore:fxi_user_intent" -> userIntent(fence).run { OwnedPreferenceDeletionPurge.forUserIntent(store, drain, readPersisted) }
        "datastore:fxi_free_graph" -> freeGraph(fence).run { OwnedPreferenceDeletionPurge.forFreeGraph(store, drain, readPersisted) }
        "datastore:fxi_free_tab" -> freeTab(fence).run { OwnedPreferenceDeletionPurge.forFreeTab(store, drain, readPersisted) }
        else -> error("Unknown deletion preference target $id")
    }
}

internal class DeletionSettlementOwner(
    private val owner: DataStoreAccessEpochStore,
    private val records: DeletionRecordStore,
    private val ids: EpochIdGenerator,
    private val writers: SettlementWriterExclusion,
    private val keep: SettlementKeepPort,
    // Known namespace adapters and the runtime handoff for this axis.
    private val known: suspend (LineWork, PurgeScope) -> PurgeResult,
    private val preferences: DeletionPreferenceInputs,
    private val cutover: suspend (String, PurgeCause, ConfirmedDeletionCutover?) -> CutoverSettlement,
    private val signals: Set<CutoverRetrySignal>,
    private val purgePush: suspend (PurgeRequest) -> TargetOutcome,
    private val reopenPush: suspend () -> Unit,
    private val retiredBank: PurgeTargetAdapter,
    private val registration: suspend (DeletionRecord) -> ObligationState,
    private val cacheRemainder: suspend (DeletionRecord) -> ObligationState,
    private val retireOwner: suspend (String) -> ObligationState
) : AccessPurgePort, TerminalObligations, DeletionRetirementPort {
    private val mutex = Mutex()
    private val runner = PurgeSettlementRunner(owner)
    private val tickets = DeletionAuthorizationSource(records)
    private val deferred = PurgeResult.Deferred("No confirmed settlement")
    private var pendingRemoval: Plan.Remove? = null

    private suspend fun <T> excluded(record: DeletionRecord?, block: suspend (AuthIdentityFence?) -> T): T =
        writers.withWritersClosed(record) { fence ->
            require(record == null || fence == null || fence.uid == record.ownerUid)
            try {
                if (record == null) block(fence) else withContext(DeletionPassOperation(record.operationId)) { block(fence) }
            } finally {
                withContext(NonCancellable) { reopenPush() }
            }
        }

    /** Only a saved removal can release the restart coordinator's uncertainty latch. */
    override suspend fun settle(): PurgeResult {
        while (true) {
            val revisions = signals.associateWith { it.revision }
            var waiting = false
            val result = mutex.withLock {
                if (records.readPublished().snapshot != DeletionSnapshot.Empty) return@withLock deferred
                excluded(null) { fence ->
                    if (records.readPublished().snapshot != DeletionSnapshot.Empty) return@excluded deferred
                    pendingRemoval?.let { plan ->
                        val confirmed = owner.underExclusion { latest ->
                            if (PurgeSettlementEngine.confirm(plan, latest?.control?.original) == Confirmation.SAVED)
                                PurgeResult.Completed else deferred
                        }
                        if (confirmed == PurgeResult.Completed) {
                            pendingRemoval = null
                            return@excluded confirmed
                        }
                    }
                    val pass = Pass(null, fence)
                    val attempt = pass.run()
                    waiting = pass.waiting && signals.isNotEmpty()
                    if (attempt?.confirmation == Confirmation.UNCONFIRMED) pendingRemoval = attempt.plan as? Plan.Remove
                    if (attempt?.confirmation == Confirmation.SAVED) {
                        pendingRemoval = null
                        PurgeResult.Completed
                    } else deferred
                }
            }
            if (result == PurgeResult.Completed || !waiting) return result
            coroutineScope {
                val wakes = revisions.map { (signal, revision) -> async { signal.awaitChange(revision) } }
                try { select<Unit> { wakes.forEach { it.onAwait { } } } } finally { wakes.forEach { it.cancel() } }
            }
        }
    }

    override suspend fun reserve(record: DeletionRecord): DeletionRecord? = mutex.withLock {
        if (record.phase != DeletionPhase.SERVER_DELETED || record.retirement != null) return@withLock null
        excluded(record) {
            var reserved: DeletionRecord? = null
            owner.underExclusion { read ->
                val before = read?.retirementObservation() ?: return@underExclusion deferred
                val plan = DeletionRetirement(before.epochs, DeletionEpochs(ids.next(), ids.next()))
                reserved = records.reserve(record, plan, before)
                if (reserved != null) PurgeResult.Completed else deferred
            }
            reserved
        }
    }

    override suspend fun resume(record: DeletionRecord): DeletionRecord? = mutex.withLock {
        val plan = record.retirement ?: return@withLock null
        excluded(record) { fence ->
            if (!records.withCurrent(record) { true }) return@excluded null
            if (record.journalReference != null) {
                while (restoreOriginal(record) == null) {
                    if (Pass(record, fence).run()?.confirmation != Confirmation.SAVED)
                        return@excluded null
                }
                return@excluded record
            }
            // T1 is idempotent on exact before. Only the first transition writes the epochs.
            val owed = PurgeJournalCodec.encode(plan.obligation(record.ownerUid))
            val rotated = owner.transactRecord { prefs ->
                val before = PurgeControlSnapshotReader().read(prefs).retirementObservation()
                if (before?.canReserve(record.ownerUid, plan) != true) RecordTransactionDecision.Observe(false)
                else {
                    val candidate = prefs.toMutablePreferences()
                    candidate[DataStoreAccessEpochStore.USER_EPOCH] = plan.after.user
                    candidate[DataStoreAccessEpochStore.KRX_EPOCH] = plan.after.capability
                    for (key in listOf(DataStoreAccessEpochStore.MAY_CONTAIN_PREMIUM, DataStoreAccessEpochStore.MAY_CONTAIN_KRX)) {
                        if (prefs[key] == true) candidate[key] = false
                    }
                    val key = DataStoreAccessEpochStore.PURGE_JOURNAL
                    candidate[key] = prefs[key]?.let { "$it\n$owed" } ?: owed
                    RecordTransactionDecision.Confirm(candidate.toPreferences(), true)
                }
            }.value
            // S10-9 L3 scene 3: this transaction wrote the rotation, and its attribution is not confirmed yet.
            if (rotated) DeletionGate.process?.observe?.invoke("s106-rotation-saved")
            var confirmed: DeletionRecord? = null
            owner.underExclusion { read ->
                val after = read?.retirementObservation() ?: return@underExclusion deferred
                confirmed = records.confirmRotation(record, after)
                if (confirmed != null) PurgeResult.Completed else deferred
            }
            confirmed
        }
    }

    /** Retry reservation / first confirmation only after a blocking occurrence was saved away. */
    override suspend fun clearPredecessors(record: DeletionRecord): Boolean = mutex.withLock {
        if (record.phase == DeletionPhase.REQUESTING_SERVER || record.journalReference != null) return@withLock false
        excluded(record) { fence ->
            if (!records.withCurrent(record) { true }) return@excluded false
            Pass(record, fence).run()?.confirmation == Confirmation.SAVED
        }
    }

    /** 6-(b) calls back holding the access lock. The record lock spans the actual append. */
    private suspend fun restoreOriginal(record: DeletionRecord): String? {
        val raw = record.referencedRow()
        if (raw == null) {
            // An earlier producer may have serialized the scopes in another order. Only an
            // existing confirmed occurrence supplies those bytes. Never invent them for append.
            val plan = record.retirement ?: return null
            var original: String? = null
            owner.underExclusion { latest ->
                records.withCurrent(record) {
                    original = latest?.retirementObservation()?.confirmedRow(record.ownerUid, plan)
                        ?.takeIf { journalReference(it) == record.journalReference }
                    original != null
                }
                if (original != null) PurgeResult.Completed else deferred
            }
            return original
        }
        var attempted = false
        suspend fun checkRow(): Boolean {
            var present = false
            val saved = owner.withDeletionAppend(raw) { latest, append ->
                records.withCurrent(record) {
                    when (latest.retirementObservation()?.recoveryCount(record, raw)) {
                        0 -> {
                            attempted = true
                            append()
                        }
                        1 -> { present = true; true }
                        else -> false
                    }
                }
            }
            return saved || present
        }
        val confirmed = try { checkRow() } catch (_: IOException) { false }
        if (confirmed) return raw
        if (!attempted || records.readPublished().snapshot != DeletionSnapshot.Active(record)) return null
        return try { raw.takeIf { checkRow() } } catch (_: IOException) { null }
    }

    private inner class Pass(val record: DeletionRecord?, val fence: AuthIdentityFence?, private val original: String? = null) {
        val evidence = mutableSetOf<String>()
        var waiting = false

        private fun preceding(line: LineWork): Boolean {
            val entry = PurgeJournalCodec.decode(line.raw) as? JournalEntry.Owed ?: return false
            if (line.cause != PurgeCause.UNKNOWN) return false
            val current = record ?: return false
            if (entry.pending.ownerUid != null) {
                val plan = current.retirement ?: return false
                val namespace = line.namespace ?: return false
                return current.journalReference == null && entry.pending == plan.obligation(current.ownerUid).pending &&
                    namespace.currentUserAccessEpoch == plan.after.user && namespace.currentKrxCapabilityEpoch == plan.after.capability
            }
            val read = line.keepByAxis.values.firstOrNull()?.source?.retirementObservation() ?: return false
            val plan = current.retirement
            if (current.journalReference != null)
                return current.referencedRow() != null && (read.replacementEpochs(current) ||
                    read.ownerUid == current.ownerUid && read.epochs == plan?.after)
            return read.ownerUid == current.ownerUid && (plan == null && current.phase == DeletionPhase.SERVER_DELETED ||
                read.epochs == plan?.before || read.epochs == plan?.after)
        }

        suspend fun run(): Attempt? {
            val executor = SettlementAxisExecutor(keep, owner::underExclusion, ::knownAxis, ::ownerTarget)
            return runner.runOnce { line, axis ->
                // Before either namespace path: an account-deletion line settles only under its deletion record.
                if (record == null && line.cause == PurgeCause.ACCOUNT_DELETION) deferred
                else if (record != null && line.raw != original && !preceding(line)) deferred
                else executor.execute(line, axis)
            } as? Attempt
        }

        private suspend fun knownAxis(line: LineWork, axis: PurgeScope): PurgeResult {
            val cause = line.cause ?: return deferred
            if (cause == PurgeCause.ACCOUNT_DELETION && (record == null || line.raw != original)) return deferred
            for (target in PurgeManifest.TARGETS.filter { axis in it.scopes }) {
                val result = when (target.classification) {
                    PurgeClassification.ACCOUNT_DELETION_ONLY ->
                        if (cause == PurgeCause.ACCOUNT_DELETION) preference(target, line) else continue
                    PurgeClassification.CUTOVER_OWNED, PurgeClassification.UNDER_REVIEW, PurgeClassification.HANDED_OVER ->
                        owner.underExclusion { latest ->
                            if (latest == null || PurgeSettlementEngine.work(latest).getOrNull(line.index) != line) deferred
                            else if (matchesRecord(latest, line)) ownerTarget(target, line, axis)
                            else deferred
                        }
                    else -> continue
                }
                if (result != PurgeResult.Completed) return result
            }
            return owner.underExclusion { latest ->
                if (latest == null || PurgeSettlementEngine.work(latest).getOrNull(line.index) != line) deferred
                else if (matchesRecord(latest, line)) known(line, axis) else deferred
            }
        }

        private fun matchesRecord(latest: PurgeControlSnapshotRead, line: LineWork): Boolean {
            val current = record ?: return true
            val observed = latest.retirementObservation() ?: return false
            if (preceding(line)) return observed.ownerUid == current.ownerUid && observed.epochs == current.retirement?.after
            val plan = current.retirement ?: return false
            return (observed.confirmedRow(current.ownerUid, plan) == line.raw && journalReference(line.raw) == current.journalReference) ||
                observed.recoveryCount(current, line.raw) == 1
        }

        private suspend fun preference(target: PurgeTarget, line: LineWork): PurgeResult {
            val current = record ?: return deferred
            val plan = current.retirement ?: return deferred
            val access = DeletionPreferenceAccess { use ->
                owner.underExclusion { latest ->
                    val observed = latest?.retirementObservation() ?: return@underExclusion deferred
                    use(observed)
                    PurgeResult.Completed
                }
            }
            var ticket: DeletionAuthorizationSource.Ticket? = null
            access.withCurrentObservation { observed ->
                ticket = tickets.issue(current, line.raw, PurgeScope.USER, target.id) { observed }
            }
            val request = PurgeRequest(target, PurgeScope.USER, PurgeCause.ACCOUNT_DELETION,
                PurgeNamespace(current.ownerUid, plan.after.user, plan.after.capability, plan.obligation(current.ownerUid).pending))
            return outcome(preferences.target(target.id, fence).executePreferencePurge(tickets, ticket, line.raw, request, access))
        }

        private suspend fun ownerTarget(target: PurgeTarget, line: LineWork, axis: PurgeScope): PurgeResult {
            val cause = line.cause ?: return deferred
            val namespace = line.namespace ?: line.keepByAxis.getValue(axis).let {
                val owed = PurgeJournalCodec.decode(line.raw) as JournalEntry.Owed
                PurgeNamespace(owed.pending.ownerUid, it.currentUserAccessEpoch, it.currentCapabilityEpoch, owed.pending)
            }
            val request = PurgeRequest(target, axis, cause, namespace)
            val answer = when {
                target.classification == PurgeClassification.CUTOVER_OWNED -> {
                    val settlement = if (record == null) cutover(target.id, cause, null) else {
                        if (record.phase == DeletionPhase.REQUESTING_SERVER || line.raw != original && !preceding(line)) return deferred
                        ConfirmedDeletionCutover.withConfirmedUserRow(records, record.operationId, record.revision, line, axis) {
                            cutover(target.id, cause, it)
                        } ?: return deferred
                    }
                    when (settlement) {
                        CutoverSettlement.Removed, CutoverSettlement.VerifiedAbsent -> PurgeResult.Completed
                        is CutoverSettlement.Failed -> PurgeResult.Failed(settlement.cause)
                        is CutoverSettlement.Deferred -> { waiting = true; deferred }
                    }
                }
                target.id == "file:news_cache" -> if (NewsCacheRetention.disposition(target, axis, cause) ==
                    TargetDisposition.NOT_APPLICABLE) PurgeResult.Completed else deferred
                target.id == "prefs:push_prefs" -> outcome(purgePush(request))
                target.id == "datastore:fxi_bank_preferences" -> outcome(retiredBank.purge(request))
                else -> deferred
            }
            if (line.raw == original && answer == PurgeResult.Completed) evidence += target.id
            return answer
        }
    }

    private fun outcome(result: TargetOutcome?): PurgeResult = when (result) {
        TargetOutcome.Removed, TargetOutcome.NothingToRemove -> PurgeResult.Completed
        is TargetOutcome.Failed -> PurgeResult.Failed(result.cause ?: IllegalStateException(result.reason))
        null -> deferred
    }

    private suspend fun checkedState(read: suspend () -> ObligationState): ObligationState = try {
        read()
    } catch (cancelled: kotlinx.coroutines.CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        ObligationState.FAILED
    }

    override suspend fun confirm(record: DeletionRecord): List<Obligation> = mutex.withLock {
        if (record.phase != DeletionPhase.FIREBASE_DELETED) return@withLock emptyList()
        if (record.journalReference == null || record.retirement == null) return@withLock emptyList()
        excluded(record) { fence ->
            var result = emptyList<Obligation>()
            while (records.withCurrent(record) { true }) {
                val raw = restoreOriginal(record)
                val pass = Pass(record, fence, raw)
                val attempt = pass.run() ?: break
                if (attempt.confirmation != Confirmation.SAVED) break
                val plan = attempt.plan as Plan.Remove
                val removed = plan.indices.map { attempt.work[it] }
                val original = removed.singleOrNull { it.raw == raw } ?: continue
                val answers = attempt.results.filter { it.index == original.index && it.raw == raw }
                fun axisState(axis: PurgeScope) =
                    if (answers.singleOrNull { it.axis == axis }?.result == PurgeResult.Completed) ObligationState.DONE
                    else ObligationState.PENDING
                val cacheIds = PurgeManifest.TARGETS.filter { it.classification == PurgeClassification.CUTOVER_OWNED }
                    .map { it.id } + "file:news_cache"
                // S10-9 L3 scenes 5–8: each death point sits outside checkedState and names the same pass's prior answer.
                val userPurge = Obligation("user-purge", axisState(PurgeScope.USER))
                val capabilityPurge = Obligation("capability-purge", axisState(PurgeScope.CAPABILITY))
                val push = Obligation("push", if ("prefs:push_prefs" in pass.evidence) {
                    DeletionGate.process?.observe?.invoke("s106-terminal-push")
                    checkedState { registration(record) }
                } else ObligationState.PENDING)
                val cache = Obligation("cache", if (pass.evidence.containsAll(cacheIds)) {
                    DeletionGate.process?.observe?.invoke("s106-terminal-cache push=${push.state}")
                    checkedState { cacheRemainder(record) }
                } else ObligationState.PENDING)
                DeletionGate.process?.observe?.invoke("s106-terminal-rc cache=${cache.state}")
                val rc = Obligation("rc", checkedState { retireOwner(record.ownerUid) })
                DeletionGate.process?.observe?.invoke("s106-terminal-rc-returned rc=${rc.state}")
                val obligations = listOf(userPurge, capabilityPurge, push, cache, rc)
                val unchanged = owner.underExclusion { read ->
                    if (PurgeSettlementEngine.confirm(plan, read?.control?.original) == Confirmation.SAVED)
                        PurgeResult.Completed else deferred
                }
                if (unchanged == PurgeResult.Completed) {
                    result = obligations
                    break
                }
                // A replacement after removal has its own obligations. Read both stores anew.
            }
            result
        }
    }
}
