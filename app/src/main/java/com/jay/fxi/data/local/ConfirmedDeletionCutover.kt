package com.jay.fxi.data.local

import com.jay.fxi.data.entitlements.DeletionPhase
import com.jay.fxi.data.entitlements.DeletionRecordStore
import com.jay.fxi.data.entitlements.DeletionSnapshot
import com.jay.fxi.data.entitlements.PurgeScope
import com.jay.fxi.data.entitlements.purge.PurgeCause
import com.jay.fxi.data.entitlements.purge.PurgeSettlementEngine.LineWork
import java.util.concurrent.atomic.AtomicBoolean

/** A scoped permit for the four legacy sweeps of one eligible USER row. */
internal class ConfirmedDeletionCutover private constructor(
    val operationId: String,
    val line: LineWork
) {
    private val active = AtomicBoolean(true)

    internal fun permits(cause: PurgeCause) = active.get() && line.cause == cause

    companion object {
        /**
         * The deletion settlement owner selects the exact occurrence from its confirmed read: this operation's USER
         * obligation or a USER row blocking its reservation or original-row confirmation. It keeps
         * the access serial section, closed admission and drained writer fences through [use].
         * Attribute [use]'s results only to [line]. Finish the sweeps inside [use] and apply their
         * settlement results after leaving the deletion record lock.
         */
        suspend fun <T : Any> withConfirmedUserRow(
            records: DeletionRecordStore,
            operationId: String,
            recordRevision: Long,
            line: LineWork,
            axis: PurgeScope,
            use: suspend (ConfirmedDeletionCutover) -> T
        ): T? {
            if (axis != PurgeScope.USER || axis !in line.axes || line.hold != null || line.cause == null) return null
            val record = (records.readPublished().snapshot as? DeletionSnapshot.Active)?.record ?: return null
            if (record.operationId != operationId || record.revision != recordRevision ||
                record.phase == DeletionPhase.REQUESTING_SERVER
            ) return null
            var result: T? = null
            val confirmed = records.withCurrent(record) {
                val permit = ConfirmedDeletionCutover(operationId, line)
                try {
                    result = use(permit)
                    true
                } finally {
                    permit.active.set(false)
                }
            }
            return if (confirmed) result else null
        }
    }
}
