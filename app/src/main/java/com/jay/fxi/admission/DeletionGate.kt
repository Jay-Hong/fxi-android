package com.jay.fxi.admission

import com.jay.fxi.data.auth.AuthIdentityFence
import com.jay.fxi.data.entitlements.DeletionSnapshot
import java.io.IOException
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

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

    class Refused : IOException("Deletion admission is closed")
    enum class Destination { Reading, Empty, Held, Active, Recovery }
    data class State(val destination: Destination, val revision: Long)
    class Permit(val gate: DeletionGate, val revision: Long, val owner: AuthIdentityFence? = null) : AbstractCoroutineContextElement(Key) {
        companion object Key : CoroutineContext.Key<Permit>
        fun current() = gate.isCurrent(this)
        fun forOwner(fence: AuthIdentityFence) = Permit(gate, revision, fence)
    }
    class Hold internal constructor(val owner: AuthIdentityFence, private val currentOwner: () -> AuthIdentityFence?) {
        fun belongsTo(fence: AuthIdentityFence) = owner == fence && currentOwner() == fence
    }
    private val publication = MutableStateFlow(State(Destination.Reading, 0))
    val state = publication.asStateFlow()
    private var hold: Hold? = null
    private var claimed = false
    private var cancelled = false
    private var snapshot: DeletionSnapshot = DeletionSnapshot.Closed
    private val sockets = mutableSetOf<() -> Unit>()
    private val uncertain = mutableSetOf<String>()
    private var inFlight = 0
    private var settled = CompletableDeferred(Unit)

    @Synchronized
    fun restored(value: DeletionSnapshot) {
        snapshot = value
        val next = when (value) {
            DeletionSnapshot.Closed -> Destination.Reading
            DeletionSnapshot.Empty -> if (hold == null) Destination.Empty else Destination.Held
            is DeletionSnapshot.Active -> Destination.Active
            is DeletionSnapshot.Corrupt, DeletionSnapshot.IoFailure -> Destination.Recovery
        }
        move(next)
    }

    private fun move(next: Destination) {
        val old = publication.value
        if (old.destination == next) return
        publication.value = State(next, Math.addExact(old.revision, 1))
        if (next != Destination.Empty) {
            val retired = sockets.toList()
            sockets.clear()
            retired.forEach { it() }
        }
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

    /** Revocation precedes the disk read. A parked drain can never claim a revoked token. */
    suspend fun cancelUnsentHold(token: Hold, owner: AuthIdentityFence, read: suspend () -> DeletionSnapshot): Boolean {
        synchronized(this) {
            if (hold !== token || claimed || !token.belongsTo(owner) || cancelled) return false
            cancelled = true
        }
        val confirmed = try {
            read()
        } catch (failure: Exception) {
            synchronized(this) {
                if (hold === token) {
                    hold = null
                    restored(DeletionSnapshot.IoFailure)
                }
            }
            if (failure is kotlinx.coroutines.CancellationException) throw failure
            return false
        }
        return synchronized(this) {
            if (hold !== token) return@synchronized false
            val sameOwner = token.belongsTo(owner)
            hold = null
            restored(confirmed)
            sameOwner && confirmed == DeletionSnapshot.Empty
        }
    }

    /** Admission and the in-flight reservation linearize under the same monitor as hold. */
    @Synchronized
    fun enter(permit: Permit) {
        if (!isCurrent(permit)) throw Refused()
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
        waiting.await()
        return synchronized(this) {
            if (hold !== token || cancelled || claimed || !token.belongsTo(owner) || snapshot != DeletionSnapshot.Empty ||
                (!orderedServer && (!priorMutationsSettled || owner.uid in uncertain))) return@synchronized false
            claimed = true
            true
        }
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
