package com.jay.fxi.data.entitlements

import com.jay.fxi.data.entitlements.purge.DeletionAuthorization
import com.jay.fxi.data.entitlements.purge.JournalEntry
import com.jay.fxi.data.entitlements.purge.PurgeClassification
import com.jay.fxi.data.entitlements.purge.PurgeCause
import com.jay.fxi.data.entitlements.purge.PurgeDecision
import com.jay.fxi.data.entitlements.purge.PurgeControlSnapshotRead.Journal
import com.jay.fxi.data.entitlements.purge.PurgeManifest
import com.jay.fxi.data.entitlements.purge.TargetDisposition
import com.jay.fxi.data.entitlements.purge.PurgeControlSnapshotRead
import com.jay.fxi.data.entitlements.purge.PurgeJournalCodec
import java.util.concurrent.atomic.AtomicBoolean

/** Evidence read together by the access owner. The journal retains the individual original rows. */
internal data class RetirementObservation(val ownerUid: String?, val epochs: DeletionEpochs, val journal: Journal) {
    fun canReserve(owner: String, plan: DeletionRetirement): Boolean {
        if (owner != ownerUid || epochs != plan.before) return false
        return when (journal) {
            Journal.Absent -> true
            Journal.WrongType -> false
            is Journal.Present -> journal.entries.isNotEmpty() && journal.entries.all { entry ->
                entry is JournalEntry.Owed && entry.pending.ownerUid != null &&
                    entry.pending != plan.obligation(owner).pending
            }
        }
    }

    fun confirmedRow(owner: String, plan: DeletionRetirement): String? {
        if (owner != ownerUid || epochs != plan.after || journal !is Journal.Present) return null
        val lines = journal.raw.split('\n')
        if (lines.size != journal.entries.size) return null
        val expected = plan.obligation(owner)
        var matched: String? = null
        for ((index, entry) in journal.entries.withIndex()) {
            if (entry !is JournalEntry.Owed || entry.pending.ownerUid == null) return null
            if (entry.pending == expected.pending) {
                if (entry != expected || matched != null) return null
                matched = lines[index]
            }
        }
        return matched
    }
}

internal fun journalReference(row: String): String =
    java.security.MessageDigest.getInstance("SHA-256").digest(row.toByteArray(Charsets.UTF_8))
        .joinToString("") { "%02x".format(it) }

/** All fields come from one confirmed access snapshot. Reject malformed keys before projecting absence. */
internal fun PurgeControlSnapshotRead.retirementObservation(): RetirementObservation? {
    if (this is PurgeControlSnapshotRead.Closed && reasons.any {
            it != PurgeControlSnapshotRead.ClosedReason.JOURNAL_PRESENT
        }) return null
    val fields = control.original.asMap()
    val uid = fields[DataStoreAccessEpochStore.OWNER_UID]
    if (uid != null && (uid !is String || uid.isBlank())) return null
    val user = fields[DataStoreAccessEpochStore.USER_EPOCH] as? String
    val capability = fields[DataStoreAccessEpochStore.KRX_EPOCH] as? String
    if (user.isNullOrBlank() || capability.isNullOrBlank()) return null
    return RetirementObservation(uid as? String, DeletionEpochs(user, capability), journal)
}

internal fun DeletionRecord.referencedRow(): String? {
    if (phase == DeletionPhase.REQUESTING_SERVER || journalReference == null) return null
    val entry = retirement?.obligation(ownerUid) ?: return null
    return PurgeJournalCodec.encode(entry).takeIf { journalReference(it) == journalReference }
}

internal fun RetirementObservation.replacementEpochs(record: DeletionRecord): Boolean {
    val plan = record.retirement ?: return false
    if (ownerUid != null && ownerUid != record.ownerUid) return false
    val reserved = setOf(plan.before.user, plan.before.capability, plan.after.user, plan.after.capability)
    return epochs.user !in reserved && epochs.capability !in reserved
}

/** Count only the reserved original. A conflicting or unreadable occurrence invalidates the read. */
internal fun RetirementObservation.recoveryCount(record: DeletionRecord, raw: String): Int? {
    if (record.referencedRow() != raw) return null
    val plan = record.retirement ?: return null
    if (!(ownerUid == record.ownerUid && epochs == plan.after) && !replacementEpochs(record)) return null
    val rows = when (journal) {
        Journal.Absent -> return 0
        Journal.WrongType -> return null
        is Journal.Present -> journal.raw.split('\n').also { lines ->
            if (lines.map(PurgeJournalCodec::decode) != journal.entries) return null
        }
    }
    val expected = plan.obligation(record.ownerUid)
    var count = 0
    for (row in rows) {
        val entry = PurgeJournalCodec.decode(row) as? JournalEntry.Owed ?: return null
        val fields = row.split('|')
        if (entry.pending.ownerUid == null || fields.take(3).any { it.isNotEmpty() && it.isBlank() }) return null
        if (entry.pending == expected.pending) {
            if (row != raw || ++count > 1) return null
        }
    }
    return count
}

/** Tickets carry no reusable purge authorization. Only the serial, checked application mints it. */
internal class DeletionAuthorizationSource(private val store: DeletionRecordStore) {
    internal class Ticket internal constructor(
        internal val record: DeletionRecord, internal val row: String, internal val scope: PurgeScope,
        internal val targetId: String
    ) {
        internal val spent = AtomicBoolean(false)
    }

    suspend fun issue(record: DeletionRecord, row: String, scope: PurgeScope, targetId: String,
        observe: suspend () -> RetirementObservation): Ticket? {
        val valid = store.withCurrent(record) { eligible(record, row, scope, targetId, observe()) }
        return if (valid) Ticket(record, row, scope, targetId) else null
    }

    /** Caller holds the access/journal owner's serial section through observe and destructive apply. */
    suspend fun consume(ticket: Ticket, observe: suspend () -> RetirementObservation, apply: suspend () -> Unit): Boolean =
        store.withCurrent(ticket.record) {
            if (!ticket.spent.compareAndSet(false, true) ||
                !eligible(ticket.record, ticket.row, ticket.scope, ticket.targetId, observe())) false
            else { apply(); true }
        }

    private fun eligible(record: DeletionRecord, row: String, scope: PurgeScope, targetId: String,
        observed: RetirementObservation): Boolean {
        if (record.phase == DeletionPhase.REQUESTING_SERVER || record.journalReference != journalReference(row)) return false
        val plan = record.retirement ?: return false
        val target = PurgeManifest.TARGETS.singleOrNull { it.id == targetId } ?: return false
        if (observed.confirmedRow(record.ownerUid, plan) != row &&
            !(scope == PurgeScope.USER && target.classification == PurgeClassification.ACCOUNT_DELETION_ONLY &&
                observed.replacementEpochs(record) && observed.recoveryCount(record, row) == 1)) return false
        val namespace = PurgeNamespace(record.ownerUid, plan.after.user, plan.after.capability,
            plan.obligation(record.ownerUid).pending)
        if (scope !in target.scopes) return false
        val authorization = if (scope == PurgeScope.USER && target.classification == PurgeClassification.ACCOUNT_DELETION_ONLY) {
            DeletionAuthorization(record.ownerUid, record.operationId, true)
        } else null
        return PurgeDecision.disposition(target, scope, PurgeCause.ACCOUNT_DELETION, namespace, authorization) ==
            TargetDisposition.DELETE_NOW
    }
}
