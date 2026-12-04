package com.jay.fxi.data.entitlements.purge

import com.jay.fxi.data.entitlements.PurgeNamespace
import com.jay.fxi.data.entitlements.PurgeResult
import com.jay.fxi.data.entitlements.PurgeScope
import com.jay.fxi.data.entitlements.purge.PurgeSettlementEngine.LineWork
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

internal enum class KeepDestination(val targetId: String?) {
    GRAPH_RECORDER("memory:graph_recorder"),
    GRAPH_V2_GENERAL("file:graph_v2_general"),
    GRAPH_V2_KRX("file:graph_v2_krx"),
    TOPIC_LAST_KNOWN("datastore:fxi_topic_last_known"),
    RUNTIME(null)
}

internal class SettlementKeep internal constructor(
    val source: PurgeControlSnapshotRead,
    val index: Int,
    val raw: String,
    val cause: PurgeCause,
    val axis: PurgeScope,
    val currentOwnerUid: String?,
    val currentUserAccessEpoch: String,
    val currentCapabilityEpoch: String?
) {
    /** Compare a freshly confirmed owner snapshot under exclusion held through the mutation. */
    fun stillCurrent(latest: PurgeControlSnapshotRead): Boolean =
        PurgeSettlementEngine.samePremise(source, latest)
}

internal fun interface SettlementKeepPort {
    /**
     * Retire this destination's data outside the namespace kept by the confirmed source read.
     * A missing current owner means an empty keep. USER compares (owner, user epoch).
     * CAPABILITY compares (owner, user epoch, capability epoch).
     *
     * Immediately before mutation, confirm a fresh owner snapshot and check [SettlementKeep.stillCurrent]
     * under exclusion that prevents premise changes through the mutation. Defer if the premise changed
     * or cannot be confirmed. Complete only after verifying the destination's remainder or, for RUNTIME,
     * finishing the required handoffs for this occurrence and axis.
     */
    suspend fun retire(destination: KeepDestination, keep: SettlementKeep): PurgeResult
}

/** Routes known retirements intact. For a keep, each applicable owner must answer for this occurrence. */
internal class SettlementAxisExecutor(
    private val keepPort: SettlementKeepPort,
    // Supply a fresh confirmed snapshot under writer exclusion held until the block returns.
    // Target I/O runs outside the record transaction.
    private val underExclusion: suspend (suspend (PurgeControlSnapshotRead?) -> PurgeResult) -> PurgeResult,
    private val known: suspend (LineWork, PurgeScope) -> PurgeResult,
    private val ownerTarget: suspend (PurgeTarget, LineWork, PurgeScope) -> PurgeResult
) {
    suspend fun execute(line: LineWork, axis: PurgeScope): PurgeResult {
        require(line.hold == null && axis in line.axes)
        if (line.namespace != null) return known(line, axis)
        val keep = line.keepByAxis.getValue(axis)
        return underExclusion { latest ->
            if (latest == null || !keep.stillCurrent(latest)) PurgeResult.Deferred("Keep premise changed or unconfirmed")
            else retire(line, keep)
        }
    }

    private suspend fun retire(line: LineWork, keep: SettlementKeep): PurgeResult {
        val axis = keep.axis
        val journal = keep.source.journal as PurgeControlSnapshotRead.Journal.Present
        val pending = (journal.entries[keep.index] as JournalEntry.Owed).pending
        val recorded = PurgeNamespace(pending.ownerUid, keep.currentUserAccessEpoch, keep.currentCapabilityEpoch, pending)
        var result: PurgeResult = PurgeResult.Completed
        for (target in PurgeManifest.TARGETS) {
            currentCoroutineContext().ensureActive()
            if (axis !in target.scopes) continue
            val answer = when (target.classification) {
                PurgeClassification.DERIVED_HERE -> {
                    val destination = KeepDestination.entries.single { it.targetId == target.id }
                    keepPort.retire(destination, keep)
                }
                PurgeClassification.ACCOUNT_DELETION_ONLY ->
                    when (PurgeDecision.disposition(target, axis, keep.cause, recorded, null)) {
                        TargetDisposition.NOT_APPLICABLE -> PurgeResult.Completed
                        else -> PurgeResult.Deferred("No deletion authorization for ${target.id}")
                    }
                PurgeClassification.NOT_USER_DATA -> continue
                PurgeClassification.CUTOVER_OWNED, PurgeClassification.UNDER_REVIEW,
                PurgeClassification.HANDED_OVER -> ownerTarget(target, line, axis)
            }
            result = aggregate(result, answer)
        }
        currentCoroutineContext().ensureActive()
        return aggregate(result, keepPort.retire(KeepDestination.RUNTIME, keep))
    }

    private fun aggregate(previous: PurgeResult, next: PurgeResult): PurgeResult = when {
        previous is PurgeResult.Failed -> previous
        next is PurgeResult.Failed -> next
        previous is PurgeResult.Deferred -> previous
        else -> next
    }
}
