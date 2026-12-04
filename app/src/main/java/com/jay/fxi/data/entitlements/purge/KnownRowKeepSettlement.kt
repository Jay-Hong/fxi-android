package com.jay.fxi.data.entitlements.purge

import com.jay.fxi.data.entitlements.PurgeResult
import com.jay.fxi.data.entitlements.PurgeScope
import com.jay.fxi.data.entitlements.purge.PurgeSettlementEngine.LineWork
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/**
 * Settles the derived data and the runtime handoff of a journal row whose retired namespace is known.
 *
 * A known row never names the live namespace, so keeping only what the record holds now removes what the
 * row retired. The destinations therefore get the same keep an unknown row gets, built from the current
 * owner and epochs, and answer through the same port.
 *
 * The tuple to keep is the one the engine derives for this line. An epoch of an axis this line does not
 * cover, or a neighbouring line the build cannot interpret, is therefore no reason to defer.
 *
 * Call it with the access exclusion held: the current owner and epochs must not move before the answer.
 */
internal class KnownRowKeepSettlement(
    private val keepPort: SettlementKeepPort,
    // A fresh confirmed read under the exclusion the caller holds. Null when it cannot be confirmed.
    private val confirm: suspend () -> PurgeControlSnapshotRead?
) {
    suspend fun settle(line: LineWork, axis: PurgeScope): PurgeResult {
        val cause = line.cause ?: return unconfirmed
        if (line.namespace == null || line.hold != null || axis !in line.axes) return unconfirmed
        val read = confirm() ?: return unconfirmed
        // The engine already holds a line whose owner key is unreadable or whose own axes lack a live epoch,
        // so the same line worked from this read carries the tuple to keep.
        val namespace = PurgeSettlementEngine.work(read).getOrNull(line.index)?.takeIf { it == line }?.namespace
            ?: return unconfirmed
        val user = namespace.currentUserAccessEpoch?.takeIf { it.isNotBlank() } ?: return unconfirmed
        val capability = if (axis == PurgeScope.CAPABILITY) {
            namespace.currentKrxCapabilityEpoch?.takeIf { it.isNotBlank() } ?: return unconfirmed
        } else {
            null
        }
        val keep = SettlementKeep(
            source = read,
            index = line.index,
            raw = line.raw,
            cause = cause,
            axis = axis,
            currentOwnerUid = read.control.original.asMap().entries.firstOrNull { it.key.name == OWNER }?.value as? String,
            currentUserAccessEpoch = user,
            currentCapabilityEpoch = capability
        )
        var result: PurgeResult = PurgeResult.Completed
        for (target in PurgeManifest.TARGETS) {
            currentCoroutineContext().ensureActive()
            if (axis !in target.scopes || target.classification != PurgeClassification.DERIVED_HERE) continue
            val destination = KeepDestination.entries.single { it.targetId == target.id }
            result = worst(result, keepPort.retire(destination, keep))
        }
        currentCoroutineContext().ensureActive()
        return worst(result, keepPort.retire(KeepDestination.RUNTIME, keep))
    }

    /** A failure outranks a deferral, and either outranks completion. The first of a rank is kept. */
    private fun worst(previous: PurgeResult, next: PurgeResult): PurgeResult = when {
        previous is PurgeResult.Failed -> previous
        next is PurgeResult.Failed -> next
        previous is PurgeResult.Deferred -> previous
        else -> next
    }

    private val unconfirmed = PurgeResult.Deferred("Known row or its current namespace is unconfirmed")

    private companion object {
        const val OWNER = "owner_uid"
    }
}
