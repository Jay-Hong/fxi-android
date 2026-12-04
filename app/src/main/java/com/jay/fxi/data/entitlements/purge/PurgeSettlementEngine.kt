package com.jay.fxi.data.entitlements.purge

import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.stringPreferencesKey
import com.jay.fxi.data.entitlements.PurgeNamespace
import com.jay.fxi.data.entitlements.PurgeResult
import com.jay.fxi.data.entitlements.PurgeScope
import com.jay.fxi.data.entitlements.control.ControlRecordRead

/**
 * Settles purge journal lines against one confirmed snapshot (P3-i step 1, design P3i-1 r1·r2).
 *
 * **Dormant.** The settlement runner and its row executor use this engine.
 * The runner has no production entry point. The access-epoch record keeps its typed four-field
 * `completePurges`, which rewrites every remaining line in the old shape, until P3-i step 6b wires
 * settlement together with the writer, restart restore, the real purgers and protected admission.
 *
 * The engine only decides. It never reads or writes a store, never runs a purger and never opens an
 * entry. The caller confirms a snapshot with the record's single owner, asks [work] which lines may be
 * purged and how, runs the purgers itself, hands every answer back to [plan] tagged with the snapshot it
 * came from, applies the plan inside the owner's transaction through [applyIfCurrent], and then asks
 * [confirm] whether the removal is on disk. A plan the transaction refused as stale is not confirmed at
 * all: the caller plans again from a new snapshot. Each judgement lives here once, so the same code serves
 * the contract tests now and the wiring later.
 *
 * Nothing is worked before the record's control state is readable schema 2: a record that still needs
 * migration or explicit recovery keeps every line as it is.
 *
 * Settlement is per **occurrence**, not per obligation: a line is its position, its exact text, its cause
 * and the axes it names. Two lines with the same obligation and different causes, or the same text twice,
 * stay distinct. A line is removed only when every axis it names answered [PurgeResult.Completed] in this
 * run. Everything else — a deferral, a failure, a missing or duplicate answer, an answer for different
 * text — keeps it, and the text of every line that stays is written back exactly as it was read.
 */
internal object PurgeSettlementEngine {

    private const val JOURNAL = "pending_purge_journal"
    private const val READ_BARRIER = "read_barrier"
    private const val USER_EPOCH = "user_access_epoch"
    private const val CAPABILITY_EPOCH = "krx_capability_epoch"
    private const val LINE_SEPARATOR = "\n"
    private const val FIELD_SEPARATOR = "|"
    private const val SCOPE_SEPARATOR = ","
    private val JOURNAL_KEY = stringPreferencesKey(JOURNAL)

    /** Why a line is kept without being worked. A held line is never purged and never removed. */
    enum class Hold {
        /** The record's control state is not readable schema 2; migration or explicit recovery comes first. */
        CONTROL_NOT_READY,

        /** A line this build cannot interpret: kept verbatim, its obligation neither done nor dropped. */
        UNINTERPRETABLE,

        /** A broken legacy line was widened, or a namespace field contains only whitespace. */
        DAMAGED,

        /** The current owner key is present but cannot identify a namespace to keep. */
        UNKNOWN_OWNER,

        /** The line names the live epoch of an axis it covers; a live namespace is not a retired one. */
        LIVE_NAMESPACE,

        /** The record's current epochs cannot be read, so no line can be told apart from the live namespace. */
        CURRENT_EPOCH_UNREADABLE
    }

    /**
     * One occurrence of a journal line and what may be done with it.
     *
     * For a known retirement, [namespace] carries the line's **own** owner — never the current one: a line whose
     * owner is unknown stays unknown, so a deletion authorised for the signed-in user cannot reach it.
     */
    data class LineWork(
        val index: Int,
        val raw: String,
        val cause: PurgeCause?,
        val axes: Set<PurgeScope>,
        val namespace: PurgeNamespace?,
        val hold: Hold?,
        val keepByAxis: Map<PurgeScope, SettlementKeep> = emptyMap()
    )

    /** What one axis of one line answered in this run, attributed by the snapshot it was worked from, position and exact text. */
    data class AxisResult(
        val source: PurgeControlSnapshotRead,
        val index: Int,
        val raw: String,
        val axis: PurgeScope,
        val result: PurgeResult
    )

    sealed interface Plan {
        /** No line can be removed from this snapshot. */
        data object NothingToSave : Plan

        /**
         * Remove the lines at [indices] if, and only if, the record still holds exactly the values this plan
         * was computed from.
         */
        class Remove internal constructor(
            internal val premise: Map<String, Any>,
            val indices: List<Int>,
            internal val expectedJournal: String?
        ) : Plan
    }

    sealed interface Apply {
        /** The candidate to hand the owner's transaction: the latest record with only the planned lines gone. */
        data class Write(val candidate: Preferences) : Apply

        /** The record changed since the plan; write nothing and plan again from a new snapshot. */
        data object Stale : Apply
    }

    enum class Confirmation {
        /** The observed record is the planned removal and nothing else changed: this plan's lines are settled. */
        SAVED,

        /** The observed record is still the planned one: nothing landed, the lines remain owed. */
        NOT_SAVED,

        /** No read, or a record that is neither: the outcome cannot be attributed, so nothing is settled. */
        UNCONFIRMED
    }

    /** Every line of [read]'s journal, in order, with the purge work it allows. */
    fun work(read: PurgeControlSnapshotRead): List<LineWork> {
        val journal = read.journal as? PurgeControlSnapshotRead.Journal.Present ?: return emptyList()
        val raws = journal.raw.split(LINE_SEPARATOR)
        val values = read.control.original.asMap().entries.associate { it.key.name to it.value }
        val ownerValue = values["owner_uid"]
        val owner = ownerValue as? String
        val user = values[USER_EPOCH] as? String
        val capability = values[CAPABILITY_EPOCH] as? String
        val ownerUnreadable = ownerValue != null && owner.isNullOrBlank()
        val epochsReadable = (USER_EPOCH !in values || user != null) &&
            (CAPABILITY_EPOCH !in values || capability != null) && raws.size == journal.entries.size
        val control = read.control
        val controlReady = control is ControlRecordRead.Supported && control.schemaVersion == 2 &&
            !control.hasUninterpretable && !control.hasUninterpretableMetadata
        return raws.mapIndexed { index, raw ->
            val entry = journal.entries.getOrNull(index)
            when {
                !epochsReadable -> held(index, raw, Hold.CURRENT_EPOCH_UNREADABLE)
                !controlReady -> held(index, raw, Hold.CONTROL_NOT_READY)
                entry !is JournalEntry.Owed -> held(index, raw, Hold.UNINTERPRETABLE)
                damaged(raw) -> held(index, raw, Hold.DAMAGED)
                namesLiveEpoch(entry, user, capability) -> held(index, raw, Hold.LIVE_NAMESPACE)
                ownerUnreadable -> held(index, raw, Hold.UNKNOWN_OWNER)
                entry.pending.scopes.any { liveEpoch(it, user, capability).isNullOrBlank() } ->
                    held(index, raw, Hold.CURRENT_EPOCH_UNREADABLE)
                entry.pending.ownerUid == null || entry.pending.scopes.any { recordedEpoch(entry, it) == null } -> {
                    if (user.isNullOrBlank()) {
                        held(index, raw, Hold.CURRENT_EPOCH_UNREADABLE)
                    } else {
                        val keeps = entry.pending.scopes.associateWith { axis ->
                            SettlementKeep(read, index, raw, entry.cause, axis, owner, user,
                                if (axis == PurgeScope.CAPABILITY) capability else null)
                        }
                        LineWork(index, raw, entry.cause, entry.pending.scopes, null, null, keeps)
                    }
                }
                else -> LineWork(
                    index = index,
                    raw = raw,
                    cause = entry.cause,
                    axes = entry.pending.scopes,
                    namespace = PurgeNamespace(
                        ownerUid = entry.pending.ownerUid,
                        currentUserAccessEpoch = user,
                        currentKrxCapabilityEpoch = capability,
                        pending = entry.pending
                    ),
                    hold = null
                )
            }
        }
    }

    /**
     * The removal [results] justify in [read], or [Plan.NothingToSave].
     *
     * A worked line is removable when it received exactly one answer for each axis it names, all worked from
     * this very [read] and for its own text, and every one of them is [PurgeResult.Completed]. A deferral is not
     * completion even though it is not a failure.
     */
    fun plan(read: PurgeControlSnapshotRead, results: List<AxisResult>): Plan {
        val journal = read.journal as? PurgeControlSnapshotRead.Journal.Present ?: return Plan.NothingToSave
        val byIndex = results.groupBy { it.index }
        val removable = work(read).filter { line ->
            val answers = byIndex[line.index].orEmpty()
            line.hold == null &&
                answers.all { it.source === read && it.raw == line.raw } &&
                answers.size == line.axes.size &&
                answers.map { it.axis }.toSet() == line.axes &&
                answers.all { it.result == PurgeResult.Completed }
        }.map { it.index }
        if (removable.isEmpty()) return Plan.NothingToSave
        val remaining = journal.raw.split(LINE_SEPARATOR).filterIndexed { index, _ -> index !in removable }
        return Plan.Remove(
            premise = premiseOf(read.control.original),
            indices = removable,
            expectedJournal = remaining.takeIf { it.isNotEmpty() }?.joinToString(LINE_SEPARATOR)
        )
    }

    /**
     * The transaction candidate for [plan] from [latest], the snapshot the owner's transaction just read.
     *
     * Anything but the owner's own barrier differing from the plan's premise makes it [Apply.Stale]. Otherwise
     * only the planned lines go; the last one going removes the journal key, and every other key stays.
     */
    fun applyIfCurrent(plan: Plan.Remove, latest: Preferences): Apply {
        if (premiseOf(latest) != plan.premise) return Apply.Stale
        val candidate = latest.toMutablePreferences()
        val expected = plan.expectedJournal
        if (expected == null) candidate.remove(JOURNAL_KEY) else candidate[JOURNAL_KEY] = expected
        return Apply.Write(candidate.toPreferences())
    }

    /**
     * Whether [plan]'s removal is what [observed] holds.
     *
     * [observed] is the snapshot of a transaction that returned normally, or one the owner re-confirmed after
     * a transaction that did not; `null` is a read that could not be confirmed. Only the planned removal with
     * every other value unchanged is [Confirmation.SAVED]: a journal that merely differs from the planned
     * one says nothing about whose write it is.
     */
    fun confirm(plan: Plan.Remove, observed: Preferences?): Confirmation {
        if (observed == null) return Confirmation.UNCONFIRMED
        val now = premiseOf(observed)
        if (now - JOURNAL != plan.premise - JOURNAL) return Confirmation.UNCONFIRMED
        return when (now[JOURNAL]) {
            plan.expectedJournal -> Confirmation.SAVED
            plan.premise[JOURNAL] -> Confirmation.NOT_SAVED
            else -> Confirmation.UNCONFIRMED
        }
    }

    private fun held(index: Int, raw: String, hold: Hold) =
        LineWork(index = index, raw = raw, cause = null, axes = emptySet(), namespace = null, hold = hold)

    /**
     * An old-shape line the reader could only widen: fewer than four fields, or four whose scope list it does
     * not fully recognise. Whitespace-only namespace fields are damaged in either shape. A line the codec could not read is
     * already [JournalEntry.Uninterpretable].
     */
    private fun damaged(raw: String): Boolean {
        val fields = raw.split(FIELD_SEPARATOR)
        if (fields.size < 4) return true
        if (fields.take(3).any { it.isNotEmpty() && it.isBlank() }) return true
        if (fields.size > 4) return false
        val names = fields[3].split(SCOPE_SEPARATOR)
        return names.distinct().size != names.size || names.any { name -> PurgeScope.entries.none { it.name == name } }
    }

    private fun namesLiveEpoch(entry: JournalEntry.Owed, user: String?, capability: String?): Boolean =
        entry.pending.scopes.any { axis ->
            val recorded = recordedEpoch(entry, axis)
            recorded != null && recorded == liveEpoch(axis, user, capability)
        }

    private fun recordedEpoch(entry: JournalEntry.Owed, axis: PurgeScope): String? = when (axis) {
        PurgeScope.USER -> entry.pending.userAccessEpoch
        PurgeScope.CAPABILITY -> entry.pending.krxCapabilityEpoch
    }

    private fun liveEpoch(axis: PurgeScope, user: String?, capability: String?): String? = when (axis) {
        PurgeScope.USER -> user
        PurgeScope.CAPABILITY -> capability
    }

    /** Compare the confirmed execution premise while the destination owner excludes changes. */
    internal fun samePremise(source: PurgeControlSnapshotRead, latest: PurgeControlSnapshotRead): Boolean =
        premiseOf(source.control.original) == premiseOf(latest.control.original)

    /** Every value of [preferences] by key name, except the owner's barrier; byte arrays compare by content. */
    private fun premiseOf(preferences: Preferences): Map<String, Any> =
        preferences.asMap().entries
            .filter { it.key.name != READ_BARRIER }
            .associate { (key, value) -> key.name to if (value is ByteArray) value.toList() else value }
}
