package com.jay.fxi.data.entitlements

import com.jay.fxi.admission.DeletionGate
import com.jay.fxi.data.auth.DeletionAuthPort
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** One terminal obligation as its owner confirms it durably: done, or its target proven absent. */
internal enum class ObligationState { DONE, ABSENT, PENDING, FAILED }

internal data class Obligation(val name: String, val state: ObligationState) {
    val settled get() = state == ObligationState.DONE || state == ObligationState.ABSENT
}

/**
 * Each owner's durable confirmation of its part of a record's terminal cleanup (contract r2 §4). The finalizer, not the
 * reporter, decides which obligations a record owes. Starting a cleanup is not a confirmation.
 */
internal fun interface TerminalObligations {
    suspend fun confirm(record: DeletionRecord): List<Obligation>

    companion object {
        /** The prepared build: nothing is settled before P3-i, so a deleted account's record is never cleared. */
        val UNSETTLED = TerminalObligations { emptyList() }
    }
}

/**
 * The only writer of FIREBASE_DELETED → empty (contract r2 §4, S10-6 design record).
 *
 * A record is cleared only when its own retirement was reserved and its rotation confirmed, every [REQUIRED] obligation is
 * settled, and the original owner is signed out or absent — the sign-out inside the deletion's own auth lease. The gate
 * opens only on the confirmed empty of this clear; the approval is kept with its record, so a clear whose result and
 * first re-read were lost is still attributed by [resolvePending]. Every step is serialized.
 */
internal class DeletionFinalizer(
    private val store: DeletionRecordStore,
    private val gate: DeletionGate,
    private val obligations: TerminalObligations,
    private val transitions: OwnedAuthTransitions,
    private val auth: DeletionAuthPort
) {
    companion object {
        /** Besides the confirmed retirement: the journal's user and capability targets, push, cache and RevenueCat. */
        val REQUIRED = setOf("user-purge", "capability-purge", "push", "cache", "rc")
    }

    private class Pending(val operationId: String, val approval: DeletionGate.FinalizeApproval)

    private val mutex = Mutex()
    private var pending: Pending? = null

    private suspend fun confirmed(): DeletionSnapshot {
        val publication = store.readPublished()
        gate.restored(publication.snapshot, publication.sequence)
        return publication.snapshot
    }

    private fun settled(record: DeletionRecord, confirmed: List<Obligation>): Boolean =
        record.retirement != null && record.journalReference != null &&
            REQUIRED.all { name -> confirmed.any { it.name == name && it.settled } } &&
            confirmed.none { it.name in REQUIRED && !it.settled }

    /** A kept clear of this process, attributed to the confirmed empty a later read finds. True when it opened the gate. */
    suspend fun resolvePending(): Boolean = mutex.withLock { resolvePendingLocked() }

    private suspend fun resolvePendingLocked(): Boolean {
        val held = pending ?: return false
        if (confirmed() != DeletionSnapshot.Empty) return false
        return gate.releaseFinalized(held.approval).also { if (it) pending = null }
    }

    /** True when [record] was cleared and the gate opened. Any unsettled or unknown step leaves the record and the lock. */
    suspend fun finish(record: DeletionRecord, retirement: DeletionRetirementPort?): Boolean = mutex.withLock {
        if (retirement == null) return@withLock false
        if (pending?.operationId == record.operationId && resolvePendingLocked()) return@withLock true
        val current = (confirmed() as? DeletionSnapshot.Active)?.record ?: return@withLock false
        if (current != record || current.phase != DeletionPhase.FIREBASE_DELETED) return@withLock false
        if (!settled(current, obligations.confirm(current))) {
            // The journey's death point after the deferred D was re-read and found unsettled (S10-6 ②-B record §4 ⑩).
            gate.observe?.invoke("s106-terminal-deferred")
            return@withLock false
        }
        val approval = gate.approveFinalize(current) ?: return@withLock false
        val signedOut = transitions.run {
            // Inside the lease: the record is still this deleted one when the owner is signed out.
            (confirmed() as? DeletionSnapshot.Active)?.record == current &&
                run { gate.observe?.invoke("s106-final-sign-out-entered"); auth.signOut(current.ownerUid) }
        }
        if (!signedOut) return@withLock false
        pending = Pending(current.operationId, approval)
        val sink = DeletionPublicationSink()
        try {
            gate.observe?.invoke("s106-finalize-entered")
            kotlinx.coroutines.withContext(sink) { store.finalizeEmpty(current) }
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            sink.last?.let { gate.restored(it.snapshot, it.sequence) }
            throw cancelled
        } catch (_: RuntimeException) {
            // The writer published the failure; the re-read below decides.
        }
        sink.last?.let { gate.restored(it.snapshot, it.sequence) }
        resolvePendingLocked()
    }
}
