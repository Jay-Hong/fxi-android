package com.jay.fxi.data.entitlements.purge

import com.jay.fxi.admission.DeletionGate
import com.jay.fxi.data.entitlements.DataStoreAccessEpochStore
import com.jay.fxi.data.entitlements.PurgeResult
import com.jay.fxi.data.entitlements.PurgeScope
import com.jay.fxi.data.entitlements.RecordTransactionDecision
import com.jay.fxi.data.entitlements.control.RestartRead
import com.jay.fxi.data.entitlements.purge.PurgeControlSnapshotRead.ClosedReason
import com.jay.fxi.data.entitlements.purge.PurgeSettlementEngine.Apply
import com.jay.fxi.data.entitlements.purge.PurgeSettlementEngine.AxisResult
import com.jay.fxi.data.entitlements.purge.PurgeSettlementEngine.Confirmation
import com.jay.fxi.data.entitlements.purge.PurgeSettlementEngine.LineWork
import com.jay.fxi.data.entitlements.purge.PurgeSettlementEngine.Plan
import java.io.IOException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/**
 * Reads a confirmed record, executes each eligible occurrence outside the owner transaction,
 * then conditionally applies and confirms that plan. A save IOException while the caller is active triggers a fresh
 * confirmation attempt. A stale plan returns without confirmation.
 *
 * The caller must establish writer exclusion, issue and consume the required tickets, verify
 * each target on persistent storage, verify that restart ordering has reached Purge, and keep
 * protected admission closed pending fresh approval.
 */
internal class PurgeSettlementRunner(
    private val owner: DataStoreAccessEpochStore,
) {
    sealed interface Result {
        data object Unconfirmed : Result
        data class Blocked(val read: PurgeControlSnapshotRead) : Result

        /** For Remove, a null confirmation means stale. Only SAVED settles the plan's indices. */
        data class Attempt(
            val read: PurgeControlSnapshotRead,
            val work: List<LineWork>,
            val results: List<AxisResult>,
            val plan: Plan,
            val confirmation: Confirmation?,
        ) : Result
    }

    private val reader = PurgeControlConfirmedRead(owner)

    suspend fun runOnce(execute: suspend (LineWork, PurgeScope) -> PurgeResult): Result {
        val caller = currentCoroutineContext()
        caller.ensureActive()
        val initial = reader.read()
        caller.ensureActive()
        if (initial !is RestartRead.Confirmed) return Result.Unconfirmed
        val read = initial.snapshot
        if (read is PurgeControlSnapshotRead.Closed && read.reasons.any {
                it != ClosedReason.JOURNAL_PRESENT && it != ClosedReason.JOURNAL_UNINTERPRETABLE
            }) return Result.Blocked(read)

        val work = PurgeSettlementEngine.work(read)
        val results = mutableListOf<AxisResult>()
        for (line in work) {
            if (line.hold != null) continue
            for (axis in line.axes.sortedBy { it.name }) {
                caller.ensureActive()
                val result = try {
                    execute(line, axis)
                } catch (failure: Throwable) {
                    PurgeResult.Failed(failure)
                }
                caller.ensureActive()
                results += AxisResult(read, line.index, line.raw, axis, result)
            }
        }
        val plan = PurgeSettlementEngine.plan(read, results)
        // S10-9 P-12 ③: the upgrade journey's death point after the targets ran and before the removal is saved.
        if (plan is Plan.Remove) DeletionGate.process?.observe?.invoke("p12-targets-run")
        val confirmation = if (plan !is Plan.Remove) null else try {
            val transaction = owner.transactRecord { latest ->
                caller.ensureActive()
                when (val applied = PurgeSettlementEngine.applyIfCurrent(plan, latest)) {
                    is Apply.Write -> RecordTransactionDecision.Confirm(applied.candidate, applied)
                    Apply.Stale -> RecordTransactionDecision.Observe(Apply.Stale)
                }
            }
            if (transaction.value == Apply.Stale) null else PurgeSettlementEngine.confirm(plan, transaction.snapshot)
        } catch (_: IOException) {
            caller.ensureActive()
            val reread = reader.read()
            PurgeSettlementEngine.confirm(plan, (reread as? RestartRead.Confirmed)?.snapshot?.control?.original)
        }
        // The single return of an attempt: the caller is checked after the last computation.
        caller.ensureActive()
        return Result.Attempt(read, work, results, plan, confirmation)
    }
}
