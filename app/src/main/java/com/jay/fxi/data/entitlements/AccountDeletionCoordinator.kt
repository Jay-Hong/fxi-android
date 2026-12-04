package com.jay.fxi.data.entitlements

import com.jay.fxi.admission.DeletionGate
import com.jay.fxi.data.auth.AuthIdentityFence
import com.jay.fxi.data.auth.DeletionAuthPort
import com.jay.fxi.data.auth.DeletionUiHost
import com.jay.fxi.data.auth.RecoveryProvider
import com.jay.fxi.data.auth.RecoverySignIn
import com.jay.fxi.data.auth.RestoredUser
import com.jay.fxi.data.auth.SdkOutcome
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Evidence that no mutation admitted before the hold can recreate the owner's rows after the DELETE (amendment r3 §A). */
internal data class DeletionOrdering(val orderedServer: Boolean, val priorMutationsSettled: Boolean) {
    val admitsDelete get() = orderedServer || priorMutationsSettled
}

/**
 * The source of [DeletionOrdering]. Production sends only to the ordered route and takes its server ordering as evidence
 * (`di/AccountDeletionModule.kt`); [NONE] is the negative control, under which no DELETE is sent.
 */
internal fun interface DeletionServerOrdering {
    fun evidence(owner: AuthIdentityFence): DeletionOrdering

    companion object {
        val NONE = DeletionServerOrdering { DeletionOrdering(orderedServer = false, priorMutationsSettled = false) }
    }
}

/** The account-deletion DELETE, through the authenticated transport's dedicated path. */
internal interface DeletionServerApi {
    /** Acquires the credential for [attempt] and registers it with the gate under that attempt. */
    suspend fun capture(attempt: DeletionGate.SendAttempt): Any

    /** The one DELETE of [send]; the status code, or an exception when the outcome is unknown. */
    suspend fun delete(snapshot: Any, send: DeletionGate.DeletionSend): Int
}

/** The deletion's own Firebase transitions, serialized with the app's auth transitions (no external admission). */
internal interface OwnedAuthTransitions {
    suspend fun <T> run(block: suspend () -> T): T
}

/**
 * The access owner's ACCOUNT_DELETION retirement (contract §4). The application binds the settlement owner's port.
 * The coordinator confirms the reservation before entering the Firebase phase.
 */
internal interface DeletionRetirementPort {
    /** Inside the access owner's serial section: reserve the plan for [record] (SERVER_DELETED). The saved record or null. */
    suspend fun reserve(record: DeletionRecord): DeletionRecord?

    suspend fun clearPredecessors(record: DeletionRecord): Boolean = false

    /** Resumes the reserved plan's rotation and journal confirmation in any later phase. */
    suspend fun resume(record: DeletionRecord): DeletionRecord?
}

/** What the lock screen shows, beside the confirmed record. */
internal sealed interface DeletionNotice {
    data object None : DeletionNotice
    data object Working : DeletionNotice
    data object StartRefused : DeletionNotice
    data object ServerUncertain : DeletionNotice
    data object ServerUnauthorized : DeletionNotice
    data class FirebaseIncomplete(val outcome: SdkOutcome?) : DeletionNotice
    data object OwnerRequired : DeletionNotice
    data object CleanupPending : DeletionNotice
    data object Unreadable : DeletionNotice
}

/**
 * S10-6: the single owner of one installation's account deletion (contract r2 §1–§4, amendment r3 §D, design record
 * `s10_6_design.record.r1.md`). Bound in the release build types and the journey build (`di/AccountDeletionModule.kt`);
 * the free and the paid settings share it, and it is the only account-deletion path.
 *
 * Every decision is taken on one ordered publication of the deletion writer, and that publication is reflected into the
 * gate — a failing write's included. A write loop retries only a compare conflict with a newer confirmed record; a write
 * failure ends it with the lock and the evidence kept.
 *
 * [mutex] serializes begin, a retry's acceptance with the send reservation and mark, cancellation and re-checks. The
 * auth lease serializes every Firebase step with cancellation: a cancellation holds both. Network and SDK calls run
 * outside [mutex]. Lock order: [mutex], then the auth lease, then the writer.
 */
internal class AccountDeletionCoordinator(
    private val store: DeletionRecordStore,
    private val gate: DeletionGate,
    private val currentFence: () -> AuthIdentityFence?,
    private val server: DeletionServerApi,
    private val auth: DeletionAuthPort,
    private val transitions: OwnedAuthTransitions,
    private val ordering: DeletionServerOrdering,
    private val retirement: DeletionRetirementPort?,
    private val finalizer: DeletionFinalizer,
    private val deleteUrl: String,
    private val scope: CoroutineScope,
    private val newOperationId: () -> String = { UUID.randomUUID().toString() }
) {
    private class Attempt(val owner: AuthIdentityFence, val operationId: String, val hold: DeletionGate.Hold) {
        @Volatile var cancelled = false
    }

    private class PendingCancel(val operationId: String, val approval: DeletionGate.CancelApproval)

    private class PendingSdkResult(val attempt: DeletionRecord, val outcome: SdkOutcome) {
        val deleted = outcome == SdkOutcome.DELETED || outcome == SdkOutcome.USER_NOT_FOUND
    }

    /** A write's result and the publication its own section made (a failure's included). */
    private class Written<T>(val value: T?, val publication: DeletionPublication) {
        /** The write could not be saved or read back: the caller stops and keeps the lock. */
        val failed get() = publication.snapshot !is DeletionSnapshot.Active && publication.snapshot != DeletionSnapshot.Empty
    }

    private val mutex = Mutex()
    @Volatile private var attempt: Attempt? = null
    // Guarded by [mutex].
    private var sendingOperation: String? = null
    private var pendingServer204: DeletionRecord? = null
    // Read and written inside the auth lease.
    private var pendingSdkResult: PendingSdkResult? = null
    private var pendingCancel: PendingCancel? = null
    private val resumed = AtomicBoolean(false)
    private val notices = MutableStateFlow<DeletionNotice>(DeletionNotice.None)
    val notice: StateFlow<DeletionNotice> = notices.asStateFlow()

    private fun reflect(publication: DeletionPublication) = gate.restored(publication.snapshot, publication.sequence)

    /**
     * A named boundary for the journey's death runs (S10-6 ②-B design record §1); null outside the journey build. A point after
     * a save is reached only once the write is confirmed and reflected; the names are fixed by that record.
     */
    private fun observe(point: String) = gate.observe?.invoke(point)

    private suspend fun <T> write(call: suspend DeletionRecordStore.() -> T?): Written<T> {
        val sink = DeletionPublicationSink()
        val value = try {
            withContext(sink) { store.call() }
        } catch (cancelled: CancellationException) {
            sink.last?.let(::reflect)
            throw cancelled
        } catch (_: RuntimeException) {
            null
        }
        val publication = sink.last ?: store.readPublished()
        reflect(publication)
        if (publication.snapshot !is DeletionSnapshot.Active && publication.snapshot != DeletionSnapshot.Empty) {
            notices.value = DeletionNotice.Unreadable
        }
        return Written(value, publication)
    }

    /** One ordered read, reflected; the decision uses exactly what was reflected. */
    private suspend fun confirmed(): DeletionSnapshot {
        val publication = store.readPublished()
        reflect(publication)
        return publication.snapshot
    }

    private suspend fun latest(): DeletionRecord? = (confirmed() as? DeletionSnapshot.Active)?.record

    /**
     * Repeats [change] on the latest confirmed record while [same] holds for it. A conflict (another confirmed revision)
     * is retried; a write failure or a record that no longer matches ends it with null.
     */
    private suspend fun retrying(same: (DeletionRecord) -> Boolean,
                                 change: suspend DeletionRecordStore.(DeletionRecord) -> DeletionRecord?): DeletionRecord? {
        while (true) {
            val current = latest()?.takeIf(same) ?: return null
            val written = write { change(current) }
            written.value?.let { return it }
            val published = (written.publication.snapshot as? DeletionSnapshot.Active)?.record
                ?: return null
            if (published.revision <= current.revision || !same(published)) return null
        }
    }

    // --- start ---------------------------------------------------------------------------------------------------

    /**
     * The second confirmation, on the main thread before any suspension: the owner fence, a reserved operation and the
     * hold are bound together. A repeated tap of the same owner joins the attempt in progress; another owner is refused.
     */
    @Synchronized
    fun start(owner: AuthIdentityFence): Boolean {
        attempt?.let { return it.owner == owner && !it.cancelled }
        if (currentFence() != owner) return false
        val hold = com.jay.fxi.service.PushRegistrationCoordinator.holdDeletion(gate, owner, currentFence) ?: return false
        val started = Attempt(owner, newOperationId(), hold)
        attempt = started
        notices.value = DeletionNotice.Working
        scope.launch { runStart(started) }
        return true
    }

    private suspend fun runStart(started: Attempt) {
        val evidence = ordering.evidence(started.owner)
        val drained = com.jay.fxi.service.PushRegistrationCoordinator.drainDeletion(
            gate, started.hold, started.owner, evidence.orderedServer, evidence.priorMutationsSettled)
        val begun = mutex.withLock {
            if (started.cancelled || attempt !== started) return
            // The drain's hold, the reserved operation and the current owner, checked in the same section as begin.
            if (!drained || !gate.holds(started.hold) || currentFence() != started.owner) {
                releaseUnstarted(started)
                notices.value = DeletionNotice.StartRefused
                return
            }
            observe("s106-drained")
            val written = write { begin(started.owner, started.operationId) }
            if (written.value == null) {
                val opened = if (written.failed || written.publication.snapshot == DeletionSnapshot.Empty) {
                    releaseUnstarted(started)
                } else false
                notices.value = if (written.failed && !opened) DeletionNotice.Unreadable else DeletionNotice.StartRefused
                return
            }
            written.value
        }
        observe("s106-q-saved")
        send(begun.operationId, started.owner, retry = false)
    }

    /** Called with [mutex] held, before any saved send mark: releases [started]'s own hold on a confirmed empty. */
    private suspend fun releaseUnstarted(started: Attempt): Boolean {
        started.cancelled = true
        val approval = gate.approveCancel(started.operationId, started.hold) ?: return false
        val pending = PendingCancel(started.operationId, approval)
        pendingCancel = pending
        return confirmed() == DeletionSnapshot.Empty && released(pending)
    }

    // --- the server phase ----------------------------------------------------------------------------------------

    /** The REQUESTING_SERVER record's retry, from the lock screen only: a new attempt of the same operation. */
    fun retryServer() {
        scope.launch { send(operationId = null, fence = null, retry = true) }
    }

    /**
     * One sending attempt. For a [retry], the acceptance itself is in [mutex]: a request already in flight is joined, a
     * kept cancellation is resolved first — a confirmed empty releases it, an unknown read keeps it, and only the same
     * confirmed Q withdraws it. The reservation lasts until the response is attributed or found unknown.
     */
    private suspend fun send(operationId: String?, fence: AuthIdentityFence?, retry: Boolean) {
        var recovered: DeletionRecord? = null
        val reservation = mutex.withLock {
            if (sendingOperation != null) return
            val snapshot = confirmed()
            pendingServer204?.let { received ->
                val active = (snapshot as? DeletionSnapshot.Active)?.record
                if (snapshot == DeletionSnapshot.Empty ||
                    (active != null && active.operationId != received.operationId)) {
                    pendingServer204 = null
                } else {
                    if (operationId != null && operationId != received.operationId) return
                    recovered = attributeDeleted(received)
                    if (recovered != null) pendingServer204 = null
                    else notices.value = DeletionNotice.Unreadable
                    return@withLock null
                }
            }
            val held = pendingCancel
            if (held != null) {
                if (snapshot == DeletionSnapshot.Empty) {
                    released(held)
                    return
                }
                val same = (snapshot as? DeletionSnapshot.Active)?.record
                    ?.takeIf { it.operationId == held.operationId && it.phase == DeletionPhase.REQUESTING_SERVER }
                if (!retry || same == null) return
                gate.withdrawCancel(held.approval)
                pendingCancel = null
            }
            val current = (snapshot as? DeletionSnapshot.Active)?.record ?: return
            if (current.phase != DeletionPhase.REQUESTING_SERVER) return
            if (operationId != null && current.operationId != operationId) return
            val owner = currentFence()
            if (owner == null || owner.uid != current.ownerUid || (fence != null && owner != fence)) {
                notices.value = DeletionNotice.OwnerRequired
                return
            }
            if (!ordering.evidence(owner).admitsDelete) {
                notices.value = DeletionNotice.StartRefused
                return
            }
            gate.revokeSends(current.operationId)
            notices.value = DeletionNotice.Working
            val written = write { markSending(current, owner) }
            val marked = written.value ?: run {
                notices.value = if (written.failed) DeletionNotice.Unreadable else DeletionNotice.ServerUncertain
                return
            }
            val handle = gate.attempt(marked, owner, deleteUrl) ?: run {
                notices.value = DeletionNotice.ServerUncertain
                return
            }
            sendingOperation = marked.operationId
            marked to handle
        }
        if (reservation == null) {
            recovered?.takeIf { it.phase == DeletionPhase.SERVER_DELETED }
                ?.let { continueServerDeleted(it.operationId) }
            return
        }
        val (marked, handle) = reservation
        observe("s106-marked")
        var deleted: DeletionRecord? = null
        var received204 = false
        try {
            val status = try {
                val snapshot = server.capture(handle)
                val right = gate.issueSend(handle) ?: run {
                    notices.value = DeletionNotice.ServerUncertain
                    return
                }
                server.delete(snapshot, right)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                observe(if (failure is java.net.SocketTimeoutException) "s106-timeout-observed" else "s106-reply-lost")
                notices.value = DeletionNotice.ServerUncertain
                return
            }
            if (status in 500..599) observe("s106-5xx-observed")
            when (status) {
                204 -> {
                    received204 = true
                    observe("s106-204")
                    deleted = attributeDeleted(marked)
                    if (deleted == null) notices.value = DeletionNotice.Unreadable
                }
                401 -> notices.value = DeletionNotice.ServerUnauthorized
                else -> notices.value = DeletionNotice.ServerUncertain
            }
        } finally {
            withContext(NonCancellable) {
                mutex.withLock {
                    if (sendingOperation == marked.operationId) {
                        if (received204 && deleted == null) pendingServer204 = marked
                        sendingOperation = null
                    }
                }
            }
        }
        deleted?.takeIf { it.phase == DeletionPhase.SERVER_DELETED }?.let { continueServerDeleted(it.operationId) }
    }

    /**
     * A 204 belongs to [sent]: while the confirmed record is still that attempt, its compare is retried. A record already
     * past the request for the same send (saved, result lost) is that attribution.
     */
    private suspend fun attributeDeleted(sent: DeletionRecord): DeletionRecord? {
        fun sameSend(record: DeletionRecord) =
            record.ownerUid == sent.ownerUid && record.operationId == sent.operationId &&
                record.serverAttempt == sent.serverAttempt

        val current = latest()?.takeIf(::sameSend) ?: return null
        if (current.phase != DeletionPhase.REQUESTING_SERVER) return current

        return retrying({
            sameSend(it) && it.phase == DeletionPhase.REQUESTING_SERVER &&
                it.attemptGeneration == sent.attemptGeneration
        }) { serverDeleted(it, sent) }
    }

    // --- the Firebase phase --------------------------------------------------------------------------------------

    /** After a 204, or from the lock screen in SERVER_DELETED or FIREBASE_DELETE_IN_FLIGHT. */
    fun finishFirebase() {
        scope.launch { latest()?.let { continueServerDeleted(it.operationId) } }
    }

    /**
     * Reserves or resumes the retirement first when a port exists, then one SDK attempt for the current owner — all
     * inside one auth lease, with the operation, phase and owner rechecked after every wait.
     */
    private suspend fun continueServerDeleted(operationId: String) {
        notices.value = DeletionNotice.Working
        val after = transitions.run owned@{
            discardPreviousSdkResult(operationId)
            pendingSdkResult?.let {
                return@owned if (it.attempt.operationId == operationId) settleSdkResult(it) else null
            }
            if (!retirementSettled(operationId)) {
                notices.value = DeletionNotice.FirebaseIncomplete(null)
                return@owned null
            }
            val current = latest()?.takeIf {
                it.operationId == operationId &&
                    (it.phase == DeletionPhase.SERVER_DELETED || it.phase == DeletionPhase.FIREBASE_DELETE_IN_FLIGHT)
            } ?: return@owned null
            val fence = currentFence()?.takeIf { it.uid == current.ownerUid }
            if (fence == null) {
                notices.value = DeletionNotice.OwnerRequired
                return@owned null
            }
            val started = write { startSdk(current, fence) }
            val attempted = started.value ?: return@owned null
            observe("s106-f-saved")
            // A cancellation or a lost result records nothing: the attempt stays pending.
            val result = if (currentFence() == fence) auth.deleteCurrent(attempted.ownerUid)
            else SdkOutcome.OTHER
            observe("s106-sdk-returned")
            val receipt = PendingSdkResult(attempted, result)
            pendingSdkResult = receipt
            settleSdkResult(receipt)
        } ?: return
        finalize(after)
    }

    // Called inside the auth lease. A confirmed current operation supersedes another operation's result.
    private suspend fun discardPreviousSdkResult(operationId: String) {
        val receipt = pendingSdkResult ?: return
        if (receipt.attempt.operationId != operationId && latest()?.operationId == operationId) {
            pendingSdkResult = null
        }
    }

    /** Saves a received SDK result; an unknown save keeps it for the next attempt to settle (inside the auth lease). */
    private suspend fun settleSdkResult(receipt: PendingSdkResult): DeletionRecord? {
        val attempt = receipt.attempt
        fun sameSdk(record: DeletionRecord) =
            record.ownerUid == attempt.ownerUid && record.operationId == attempt.operationId &&
                record.sdkAttempt == attempt.sdkAttempt &&
                record.attemptGeneration == attempt.attemptGeneration

        val current = latest()?.takeIf(::sameSdk)
        val expectedPhase = if (receipt.deleted) DeletionPhase.FIREBASE_DELETED
        else DeletionPhase.FIREBASE_DELETE_IN_FLIGHT
        val saved = when {
            current == null -> null
            current.sdkPending -> retrying({ sameSdk(it) && it.sdkPending }) {
                sdkResult(it, attempt, receipt.deleted)
            }
            current.phase == expectedPhase -> current
            else -> null
        }
        if (saved == null) {
            notices.value = DeletionNotice.Unreadable
            return null
        }
        pendingSdkResult = null
        observe(if (receipt.deleted) "s106-d-saved" else "s106-sdk-failure-saved")
        if (!receipt.deleted) notices.value = DeletionNotice.FirebaseIncomplete(receipt.outcome)
        return saved.takeIf { receipt.deleted }
    }

    /** With a port: the record of [operationId] carries a reservation, reserving or resuming as needed. Without: true. */
    private suspend fun retirementSettled(operationId: String): Boolean {
        val port = retirement ?: return true
        var current = latest()?.takeIf { it.operationId == operationId } ?: return false
        if (current.retirement == null) {
            if (current.phase != DeletionPhase.SERVER_DELETED) return false
            observe("s106-s-saved")
            if (port.reserve(current) == null && port.clearPredecessors(current)) port.reserve(current)
            current = latest()?.takeIf { it.operationId == operationId } ?: return false
        }
        if (current.retirement == null) return false
        observe("s106-reserved")
        resumeRetirement(port, current)
        return latest()?.takeIf { it.operationId == operationId }?.retirement != null
    }

    private suspend fun resumeRetirement(port: DeletionRetirementPort, current: DeletionRecord) {
        if (port.resume(current) == null && current.journalReference == null && port.clearPredecessors(current))
            port.resume(current)
    }

    /** The current owner's reauthentication, rechecked inside the lease after the provider returns. */
    fun reauthenticate(host: DeletionUiHost) {
        scope.launch {
            val operationId = latest()?.operationId ?: return@launch
            val phase = transitions.run owned@{
                val before = latest()?.takeIf { it.operationId == operationId && it.phase != DeletionPhase.FIREBASE_DELETED }
                    ?: return@owned null
                val fence = currentFence()?.takeIf { it.uid == before.ownerUid } ?: run {
                    notices.value = DeletionNotice.OwnerRequired
                    return@owned null
                }
                if (!auth.reauthenticate(host, fence.uid)) {
                    observe("s106-reauth-cancelled")
                    return@owned null
                }
                latest()?.takeIf { it.operationId == operationId && it.phase == before.phase &&
                    currentFence() == fence }?.phase
            } ?: return@launch
            when (phase) {
                DeletionPhase.REQUESTING_SERVER -> send(operationId, null, retry = true)
                DeletionPhase.SERVER_DELETED, DeletionPhase.FIREBASE_DELETE_IN_FLIGHT -> continueServerDeleted(operationId)
                DeletionPhase.FIREBASE_DELETED -> Unit
            }
        }
    }

    /**
     * The owner missing — no user, or another account: a sign-in inside the lease for the same operation in an allowed
     * phase. The account it yields is recorded for that operation; only the owner is adopted. Another account is neither
     * deleted nor signed out, and the screen offers the recovery again.
     */
    fun recoverOwner(host: DeletionUiHost, provider: RecoveryProvider) {
        scope.launch {
            val operationId = latest()?.operationId ?: return@launch
            transitions.run owned@{
                discardPreviousSdkResult(operationId)
                if (pendingSdkResult != null) return@owned
                val restored = auth.restored()
                val current = latest()?.takeIf {
                    it.operationId == operationId && it.phase != DeletionPhase.FIREBASE_DELETED
                } ?: return@owned
                if (restored is RestoredUser.Present && restored.uid == current.ownerUid) return@owned
                if (current.phase == DeletionPhase.FIREBASE_DELETE_IN_FLIGHT && current.sdkPending) {
                    val restoredUid = (restored as? RestoredUser.Present)?.uid
                    val saved = write {
                        observe(current, restored = true, uid = restoredUid, externalSignOut = true)
                    }
                    if (saved.value == null) return@owned
                }
                val result = auth.signIn(host, current.ownerUid, provider)
                val uid = when (result) {
                    is RecoverySignIn.Owner -> result.uid
                    is RecoverySignIn.Other -> result.uid
                    RecoverySignIn.Cancelled, RecoverySignIn.Failed -> null
                }
                if (uid != null) observeSame(operationId, uid)
                if (result !is RecoverySignIn.Owner) notices.value = DeletionNotice.OwnerRequired
            }
        }
    }

    /** Records an observed restored user for [operationId], while the confirmed record is that operation. */
    private suspend fun observeSame(operationId: String, uid: String?): DeletionRecord? =
        retrying({ it.operationId == operationId }) { current -> observe(current, restored = true, uid = uid) }

    // --- cancellation --------------------------------------------------------------------------------------------

    /**
     * Before the attempt's first saved send mark only, decided before anything changes, and held with the auth lease so
     * no Firebase step interleaves. Once admitted, the operation's progress is closed before the write; the approval is
     * kept, so a confirmed empty read later — after a lost result or a failed re-read — is attributed to it.
     */
    suspend fun cancel(): Boolean = mutex.withLock {
        withContext(NonCancellable) { transitions.run owned@{
            val started = attempt
            val snapshot = confirmed()
            val record = (snapshot as? DeletionSnapshot.Active)?.record
            val held = pendingCancel
            if (held != null && snapshot == DeletionSnapshot.Empty) return@owned released(held)
            when {
                record != null -> {
                    if (record.phase != DeletionPhase.REQUESTING_SERVER || record.serverAttempt != 0L) return@owned false
                    if (started != null && started.operationId != record.operationId) return@owned false
                    if (sendingOperation == record.operationId) return@owned false
                }
                snapshot != DeletionSnapshot.Empty || started == null -> return@owned false
            }
            val operationId = record?.operationId ?: started!!.operationId
            val approval = held?.takeIf { it.operationId == operationId }?.approval
                ?: gate.approveCancel(operationId, started?.hold) ?: return@owned false
            val pending = PendingCancel(operationId, approval)
            pendingCancel = pending
            started?.cancelled = true
            if (record != null) write { cancelBeforeSend(record, AuthIdentityFence(record.ownerUid, record.ownerGeneration)) }
            if (confirmed() != DeletionSnapshot.Empty) return@owned false
            released(pending)
        } }
    }

    // Called with [mutex] held: releases the gate for [pending] on the reflected confirmed empty.
    private fun released(pending: PendingCancel): Boolean {
        if (!gate.releaseCancelled(pending.approval)) return false
        pendingCancel = null
        attempt = null
        notices.value = DeletionNotice.None
        return true
    }

    /**
     * A local re-check, from the lock screen (automatically when the confirmed state is empty or unreadable): a kept
     * cancellation or final clear is attributed to the confirmed empty it finds. No network, no Firebase.
     */
    suspend fun recheck(): Boolean = mutex.withLock {
        val snapshot = confirmed()
        if (snapshot != DeletionSnapshot.Empty) return@withLock false
        pendingCancel?.let { if (released(it)) return@withLock true }
        finalizer.resolvePending().also { opened ->
            if (opened) {
                attempt = null
                notices.value = DeletionNotice.None
            }
        }
    }

    // --- restart and the final clear -----------------------------------------------------------------------------

    /** [resume] once per process, for a record found without this process's own start (the lock screen calls it). */
    fun resumeOnce() {
        if (attempt == null && resumed.compareAndSet(false, true)) resume()
    }

    /** A new process with an active record: continue only what does not need the user. Q sends nothing here. */
    fun resume() {
        scope.launch {
            val record = latest() ?: return@launch
            when (record.phase) {
                DeletionPhase.REQUESTING_SERVER -> notices.value = DeletionNotice.ServerUncertain
                DeletionPhase.SERVER_DELETED -> {
                    transitions.run { retirementSettled(record.operationId) }
                    notices.value = DeletionNotice.FirebaseIncomplete(null)
                }
                DeletionPhase.FIREBASE_DELETE_IN_FLIGHT -> resumeFirebase(record.operationId)
                DeletionPhase.FIREBASE_DELETED -> finalize(record)
            }
        }
    }

    /**
     * F after a restart, inside one auth lease: the restored null is applied only to the attempt it was observed for —
     * the same UID, operation, SDK attempt, generation and pending state before and after the observation — and only the
     * four conditions of contract §3 infer the SDK's success.
     */
    private suspend fun resumeFirebase(operationId: String) {
        val deleted = transitions.run owned@{
            discardPreviousSdkResult(operationId)
            pendingSdkResult?.let {
                return@owned if (it.attempt.operationId == operationId) settleSdkResult(it) else null
            }
            retirement?.let { port -> latest()?.takeIf { it.operationId == operationId }?.let { resumeRetirement(port, it) } }
            val before = latest()?.takeIf {
                it.operationId == operationId && it.phase == DeletionPhase.FIREBASE_DELETE_IN_FLIGHT && it.sdkPending
            } ?: run {
                notices.value = DeletionNotice.FirebaseIncomplete(null)
                return@owned null
            }
            val restored = auth.restored()
            val uid = (restored as? RestoredUser.Present)?.uid
            val observed = observeSame(operationId, uid) ?: return@owned null
            if (observed.ownerUid != before.ownerUid || observed.sdkAttempt != before.sdkAttempt ||
                observed.attemptGeneration != before.attemptGeneration || !observed.sdkPending) return@owned null
            if (uid != null) {
                notices.value = if (uid == observed.ownerUid) DeletionNotice.FirebaseIncomplete(null)
                else DeletionNotice.OwnerRequired
                return@owned null
            }
            val inferred = write { confirmRestoredNull(observed) }.value
            if (inferred == null) notices.value = DeletionNotice.OwnerRequired else observe("s106-d-saved")
            inferred
        } ?: return
        finalize(deleted)
    }

    private suspend fun finalize(record: DeletionRecord) {
        val port = retirement
        val current = if (port != null && record.retirement != null) {
            resumeRetirement(port, record)
            latest()?.takeIf {
                it.operationId == record.operationId && it.phase == DeletionPhase.FIREBASE_DELETED
            } ?: run {
                notices.value = DeletionNotice.CleanupPending
                return
            }
        } else record
        if (finalizer.finish(current, retirement)) {
            attempt = null
            notices.value = DeletionNotice.None
        } else {
            notices.value = DeletionNotice.CleanupPending
        }
    }
}

/** The DELETE through the app's authenticated transport, on its dedicated deletion path (S10-6 R2). */
internal class AuthenticatedDeletionServer(
    private val api: com.jay.fxi.data.remote.AuthenticatedApiClient
) : DeletionServerApi {
    override suspend fun capture(attempt: DeletionGate.SendAttempt): Any = api.captureDeletionSnapshot(attempt)

    override suspend fun delete(snapshot: Any, send: DeletionGate.DeletionSend): Int =
        api.deleteUserForDeletion(snapshot as com.jay.fxi.data.auth.AuthSnapshot, send)
}
