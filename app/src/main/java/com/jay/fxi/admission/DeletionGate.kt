package com.jay.fxi.admission

import com.jay.fxi.data.auth.AuthIdentityFence
import com.jay.fxi.data.entitlements.DeletionPhase
import com.jay.fxi.data.entitlements.DeletionRecord
import com.jay.fxi.data.entitlements.DeletionSnapshot
import java.io.IOException
import java.util.Collections
import java.util.IdentityHashMap
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first

/** Installed by the Application constructor, before providers, services or Activity injection. */
internal class DeletionGate {
    // The journey provider installs these before Application.onCreate; production leaves both absent.
    var beforeRead: (suspend () -> Unit)? = null
    @Volatile var observe: ((String) -> Unit)? = null

    // Optional journey observations at the same effect sites used by the running application.
    interface Effects {
        fun before(point: String, input: String)
        fun after(point: String, input: String, accepted: Boolean)
        fun socketOpened(send: (String) -> Boolean)
    }
    @Volatile var effects: Effects? = null

    /** Told once per move to Empty, outside the monitor; the application starts its confirmed services from it. */
    @Volatile var opened: (() -> Unit)? = null

    /**
     * P3i-6c D5: told under the monitor by [releaseFinalized], before Empty is published, with the released record's uid
     * and operation. The settlement binding releases that operation's preference-writer closures from it.
     */
    @Volatile var releasing: ((uid: String, operationId: String) -> Unit)? = null

    class Refused : IOException("Deletion admission is closed")
    enum class Destination { Reading, Empty, Held, Active, Recovery }
    data class State(val destination: Destination, val revision: Long)
    class Permit(
        val gate: DeletionGate,
        val revision: Long,
        val owner: AuthIdentityFence? = null,
        internal val sendCheck: (() -> Boolean)? = null
    ) : AbstractCoroutineContextElement(Key) {
        companion object Key : CoroutineContext.Key<Permit>
        fun current() = gate.isCurrent(this)
        fun forOwner(fence: AuthIdentityFence) = Permit(gate, revision, fence, sendCheck)
        fun withSendCheck(check: () -> Boolean) = Permit(gate, revision, owner, check)
    }
    class Hold internal constructor(val owner: AuthIdentityFence, private val currentOwner: () -> AuthIdentityFence?) {
        fun belongsTo(fence: AuthIdentityFence) = owner == fence && currentOwner() == fence
    }

    /**
     * S10-6: one saved sending attempt of one operation. It admits only the credential capture for that attempt; a
     * send right comes from [issueSend], once, for the snapshot captured under it.
     */
    class SendAttempt internal constructor(
        internal val gate: DeletionGate, val owner: AuthIdentityFence, val operationId: String, internal val revision: Long,
        internal val serverAttempt: Long, internal val attemptGeneration: Long, val url: String
    ) {
        internal var revoked = false
        internal var sendIssued = false
        // The credential object the transport acquired and rechecked under this attempt; the only one a right is issued for.
        internal var credential: Any? = null
    }

    /** The one physical DELETE of one [SendAttempt], bound to the credential snapshot object captured for it. */
    class DeletionSend internal constructor(val attempt: SendAttempt, internal val snapshot: Any) {
        internal var revoked = false
        internal var spent = false
    }

    /** A cancellation admitted before the attempt's first `markSending`; it releases only its own hold and operation. */
    class CancelApproval internal constructor(internal val operationId: String, internal val hold: Hold?, internal val after: Long)

    /** The finalizer's admission to open the gate on the confirmed empty its own clear produced. */
    class FinalizeApproval internal constructor(internal val operationId: String, internal val after: Long)

    private val publication = MutableStateFlow(State(Destination.Reading, 0))
    val state = publication.asStateFlow()
    private var hold: Hold? = null
    private var claimed = false
    private var cancelled = false
    private var snapshot: DeletionSnapshot = DeletionSnapshot.Closed
    private var sequence = 0L
    private var lockedOperation: String? = null
    // P3i-6c D5: the uid of the locked operation's record, refused by the preference writers until the lock is released.
    private var lockedOwner: String? = null
    private val attempts = mutableListOf<SendAttempt>()
    private val sends: MutableSet<DeletionSend> = Collections.newSetFromMap(IdentityHashMap())
    private val cancels = mutableMapOf<String, CancelApproval>()
    private val finals = mutableMapOf<String, FinalizeApproval>()
    private val sockets = mutableSetOf<() -> Unit>()
    private val uncertain = mutableSetOf<String>()
    private var inFlight = 0
    private var settled = CompletableDeferred(Unit)

    /**
     * Reflects one ordered publication of the deletion writer. An older one than the last reflected is ignored. While an
     * operation is locked, a confirmed empty does not open the gate; only that operation's approval does.
     */
    fun restored(value: DeletionSnapshot, order: Long) {
        val open = synchronized(this) {
            if (order <= sequence) return
            sequence = order
            reflect(value)
        }
        if (open) opened?.invoke()
    }

    /** Gate unit tests without a writer: reflects [value] as the newest publication. Production code passes the order. */
    fun restored(value: DeletionSnapshot) {
        val order = synchronized(this) { sequence + 1 }
        restored(value, order)
    }

    // Called with the monitor held; true when this reflection opened the gate.
    private fun reflect(value: DeletionSnapshot): Boolean {
        snapshot = value
        if (value is DeletionSnapshot.Active) {
            lockedOperation = value.record.operationId
            lockedOwner = value.record.ownerUid
        }
        val next = when (value) {
            DeletionSnapshot.Closed -> Destination.Reading
            DeletionSnapshot.Empty -> when {
                lockedOperation != null -> Destination.Active
                hold == null -> Destination.Empty
                else -> Destination.Held
            }
            is DeletionSnapshot.Active -> Destination.Active
            is DeletionSnapshot.Corrupt, DeletionSnapshot.IoFailure -> Destination.Recovery
        }
        return move(next)
    }

    // True when the destination changed to Empty.
    private fun move(next: Destination): Boolean {
        val old = publication.value
        if (old.destination == next) return false
        publication.value = State(next, Math.addExact(old.revision, 1))
        if (next != Destination.Empty) {
            val retired = sockets.toList()
            sockets.clear()
            retired.forEach { it() }
        }
        return next == Destination.Empty
    }

    /**
     * P3i-6c D5: whether the reflected deletion state admits a preference write by [uid]. Null before the first read. An
     * unreadable state admits no uid; a locked operation refuses its own record's uid until the lock is released.
     */
    @Synchronized
    fun writerAdmits(uid: String): Boolean? = when (snapshot) {
        DeletionSnapshot.Closed -> null
        is DeletionSnapshot.Corrupt, DeletionSnapshot.IoFailure -> false
        else -> lockedOwner != uid
    }

    /** P3i-6c D5 and §4: the reflected snapshot is [operationId]'s Active record at SERVER_DELETED or later. */
    @Synchronized
    fun reflectsDeleted(operationId: String): Boolean = (snapshot as? DeletionSnapshot.Active)?.record
        ?.let { it.operationId == operationId && it.phase >= DeletionPhase.SERVER_DELETED } == true

    /** P3i-6c D5 Q1: returns once the first deletion read has been reflected. */
    suspend fun awaitRead() {
        state.first { it.destination != Destination.Reading }
    }

    fun capture(): Permit? = publication.value.let {
        if (it.destination == Destination.Empty) Permit(this, it.revision) else null
    }

    fun isCurrent(permit: Permit): Boolean = publication.value.let {
        permit.gate === this && it.destination == Destination.Empty && it.revision == permit.revision
    }

    @Synchronized
    fun <T> use(permit: Permit, action: () -> T): T? = if (isCurrent(permit)) action() else null

    @Synchronized
    fun attachSocket(permit: Permit, cancel: () -> Unit): Boolean =
        isCurrent(permit) && sockets.add(cancel)

    @Synchronized
    fun detachSocket(cancel: () -> Unit) { sockets.remove(cancel) }

    @Synchronized
    fun hold(owner: AuthIdentityFence, currentOwner: () -> AuthIdentityFence? = { owner }): Hold? {
        if (publication.value.destination != Destination.Empty || currentOwner() != owner) return null
        return Hold(owner, currentOwner).also {
            hold = it
            claimed = false
            cancelled = false
            move(Destination.Held)
        }
    }

    /** True while [token] is this gate's current hold (S10-6: checked in the section that saves the first record). */
    @Synchronized
    fun holds(token: Hold): Boolean = hold === token && !cancelled

    /** S10-5 journey path. Revocation precedes the disk read. A parked drain can never claim a revoked token. */
    suspend fun cancelUnsentHold(token: Hold, owner: AuthIdentityFence, read: suspend () -> DeletionSnapshot): Boolean =
        cancelHold(token, owner) { read().let { it to null } }

    /** The same, with the writer's ordered publication. */
    suspend fun cancelUnsentHeld(token: Hold, owner: AuthIdentityFence,
                                 read: suspend () -> Pair<DeletionSnapshot, Long>): Boolean =
        cancelHold(token, owner) { read().let { (value, order) -> value to order } }

    private suspend fun cancelHold(token: Hold, owner: AuthIdentityFence,
                                   read: suspend () -> Pair<DeletionSnapshot, Long?>): Boolean {
        synchronized(this) {
            if (hold !== token || claimed || !token.belongsTo(owner) || cancelled) return false
            cancelled = true
        }
        val confirmed = try {
            read()
        } catch (failure: Exception) {
            synchronized(this) {
                // No ordered publication arrived: the lock stays, without changing the confirmed snapshot or its order.
                if (hold === token) {
                    hold = null
                    move(Destination.Recovery)
                }
            }
            if (failure is kotlinx.coroutines.CancellationException) throw failure
            return false
        }
        var open = false
        val result = synchronized(this) {
            if (hold !== token) return@synchronized false
            val sameOwner = token.belongsTo(owner)
            hold = null
            val (value, order) = confirmed
            if (order == null) {
                sequence += 1
                open = reflect(value)
            } else if (order > sequence) {
                sequence = order
                open = reflect(value)
            } else {
                open = reflect(snapshot)
            }
            // The latest confirmed state in the monitor decides, not a read that arrived after a newer one.
            sameOwner && snapshot == DeletionSnapshot.Empty
        }
        if (open) opened?.invoke()
        return result
    }

    /** Admission and the in-flight reservation linearize under the same monitor as hold. */
    @Synchronized
    fun enter(permit: Permit) {
        if (!isCurrent(permit) || permit.sendCheck?.invoke() == false) throw Refused()
        if (inFlight++ == 0) settled = CompletableDeferred()
    }

    @Synchronized
    fun finish(unknownOwner: String? = null) {
        if (unknownOwner != null) uncertain.add(unknownOwner)
        check(inFlight > 0)
        if (--inFlight == 0) settled.complete(Unit)
    }

    /** The server-ordering proof is supplied only by the isolated journey adapter. */
    suspend fun drain(token: Hold, owner: AuthIdentityFence, orderedServer: Boolean = false,
                      priorMutationsSettled: Boolean): Boolean {
        val waiting = synchronized(this) {
            if (hold !== token || cancelled || !token.belongsTo(owner)) return false
            settled
        }
        // S10-6 ②-B: a hold waiting on a registration mutation still in flight (§4 ①).
        if (!waiting.isCompleted) observe?.invoke("s106-drain-waiting")
        waiting.await()
        return synchronized(this) {
            if (hold !== token || cancelled || claimed || !token.belongsTo(owner) || snapshot != DeletionSnapshot.Empty ||
                (!orderedServer && (!priorMutationsSettled || owner.uid in uncertain))) return@synchronized false
            claimed = true
            true
        }
    }

    // --- S10-6 dedicated deletion send ---------------------------------------------------------------------------

    /** The latest reflected record when it is [record]'s saved sending attempt, under a Held or Active destination. */
    private fun sendable(operationId: String, revision: Long, serverAttempt: Long, generation: Long): DeletionRecord? {
        val destination = publication.value.destination
        if (destination != Destination.Held && destination != Destination.Active) return null
        val record = (snapshot as? DeletionSnapshot.Active)?.record ?: return null
        return record.takeIf {
            it.operationId == operationId && it.revision == revision && it.phase == DeletionPhase.REQUESTING_SERVER &&
                it.serverAttempt == serverAttempt && it.serverAttempt > 0 && it.attemptGeneration == generation &&
                lockedOperation == operationId
        }
    }

    /**
     * One handle per saved attempt: [record] must be the reflected record, saved by `markSending` for [owner].
     * Every earlier attempt of the operation, and every right issued for one, is revoked.
     */
    @Synchronized
    fun attempt(record: DeletionRecord, owner: AuthIdentityFence, url: String): SendAttempt? {
        if (record.ownerUid != owner.uid || record.attemptGeneration != owner.authGeneration) return null
        if (sendable(record.operationId, record.revision, record.serverAttempt, record.attemptGeneration) != record) return null
        if (attempts.any { it.operationId == record.operationId && it.serverAttempt == record.serverAttempt }) return null
        revokeLocked(record.operationId)
        return SendAttempt(this, owner, record.operationId, record.revision, record.serverAttempt,
            record.attemptGeneration, url).also { attempts += it }
    }

    @Synchronized
    fun attemptCurrent(attempt: SendAttempt): Boolean = attemptCurrentLocked(attempt)

    private fun attemptCurrentLocked(attempt: SendAttempt): Boolean =
        attempt.gate === this && attempts.any { it === attempt } && !attempt.revoked &&
            sendable(attempt.operationId, attempt.revision, attempt.serverAttempt, attempt.attemptGeneration)
                ?.ownerUid == attempt.owner.uid

    /**
     * The transport registers the credential it acquired for [attempt] after rechecking the attempt and [fence]. Only
     * this object can later receive the attempt's right; a second registration is refused.
     */
    @Synchronized
    fun bindCredential(attempt: SendAttempt, credential: Any, fence: AuthIdentityFence?): Boolean {
        if (!attemptCurrentLocked(attempt) || fence != attempt.owner || attempt.credential != null) return false
        attempt.credential = credential
        return true
    }

    /** The send right for the credential registered under [attempt]; at most one per attempt. */
    @Synchronized
    fun issueSend(attempt: SendAttempt): DeletionSend? {
        val credential = attempt.credential ?: return null
        if (!attemptCurrentLocked(attempt) || attempt.sendIssued) return null
        attempt.sendIssued = true
        return DeletionSend(attempt, credential).also { sends += it }
    }

    /**
     * The physical send's admission, once: an issued, unrevoked, unspent right whose attempt is still the reflected
     * saved attempt, for the current owner fence, the bound snapshot object, and exactly `DELETE` of the bound url.
     */
    @Synchronized
    fun consume(send: DeletionSend, currentFence: AuthIdentityFence?, snapshot: Any?, method: String, url: String): Boolean {
        val installed = process
        if (installed != null && installed !== this) return false
        if (send !in sends || send.revoked || send.spent || !attemptCurrentLocked(send.attempt)) return false
        if (currentFence != send.attempt.owner || snapshot !== send.snapshot) return false
        if (method != "DELETE" || url != send.attempt.url) return false
        send.spent = true
        return true
    }

    /** Before the next attempt is saved: every unspent right and handle of [operationId] stops admitting. */
    @Synchronized
    fun revokeSends(operationId: String) = revokeLocked(operationId)

    private fun revokeLocked(operationId: String) {
        attempts.filter { it.operationId == operationId }.forEach { it.revoked = true }
        sends.filter { it.attempt.operationId == operationId }.forEach { it.revoked = true }
    }

    /** True when a right of [operationId] has been spent: its request may have left. */
    @Synchronized
    fun sent(operationId: String): Boolean = sends.any { it.attempt.operationId == operationId && it.spent }

    // --- S10-6 approvals for opening an operation's lock -----------------------------------------------------------

    /**
     * Registers the cancellation of [operationId] before its first saved sending attempt. [token] is the operation's own
     * hold in this process, or null for an operation restored without one.
     */
    @Synchronized
    fun approveCancel(operationId: String, token: Hold?): CancelApproval? {
        if (sends.any { it.attempt.operationId == operationId } || hold !== token) return null
        if (lockedOperation != null && lockedOperation != operationId) return null
        return CancelApproval(operationId, token, sequence).also { cancels[operationId] = it }
    }

    /** The user chose to retry the request instead: the pending cancellation no longer admits a release. */
    @Synchronized
    fun withdrawCancel(approval: CancelApproval) {
        if (cancels[approval.operationId] === approval) cancels.remove(approval.operationId)
    }

    /** Opens on the confirmed empty reflected after [approval]; a later failure, another lock or hold refuses. */
    fun releaseCancelled(approval: CancelApproval): Boolean {
        val open = synchronized(this) {
            if (cancels[approval.operationId] !== approval || hold !== approval.hold) return false
            if (lockedOperation != null && lockedOperation != approval.operationId) return false
            if (snapshot != DeletionSnapshot.Empty || sequence <= approval.after) return false
            if (sends.any { it.attempt.operationId == approval.operationId }) return false
            cancels.remove(approval.operationId)
            hold = null
            claimed = false
            cancelled = false
            lockedOperation = null
            lockedOwner = null
            move(Destination.Empty)
        }
        if (open) opened?.invoke()
        return true
    }

    /** Registers the finalizer's clear of [record], the reflected FIREBASE_DELETED record of the locked operation. */
    @Synchronized
    fun approveFinalize(record: DeletionRecord): FinalizeApproval? {
        val current = (snapshot as? DeletionSnapshot.Active)?.record ?: return null
        if (current != record || record.phase != DeletionPhase.FIREBASE_DELETED || lockedOperation != record.operationId) return null
        return FinalizeApproval(record.operationId, sequence).also { finals[record.operationId] = it }
    }

    /** Opens on the confirmed empty reflected after [approval], with or without this process's hold. */
    fun releaseFinalized(approval: FinalizeApproval): Boolean {
        val open = synchronized(this) {
            if (finals[approval.operationId] !== approval || lockedOperation != approval.operationId) return false
            if (snapshot != DeletionSnapshot.Empty || sequence <= approval.after) return false
            finals.remove(approval.operationId)
            // P3i-6c D5: the operation's writer closures end before Empty is published, under this monitor.
            lockedOwner?.let { releasing?.invoke(it, approval.operationId) }
            hold = null
            claimed = false
            cancelled = false
            lockedOperation = null
            lockedOwner = null
            move(Destination.Empty)
        }
        if (open) opened?.invoke()
        return true
    }

    companion object {
        @Volatile var process: DeletionGate? = null
            private set
        fun install() = DeletionGate().also { process = it }

        /** Standalone domain constructors have no Application. A running installation always has a gate. */
        fun ticket(): Permit? {
            val gate = process ?: return null
            return gate.capture() ?: throw Refused()
        }

        fun admitted(permit: Permit?) = permit?.current() ?: (process == null)
    }
}
