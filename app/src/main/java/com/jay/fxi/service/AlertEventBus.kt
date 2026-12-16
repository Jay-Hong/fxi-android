package com.jay.fxi.service

import com.jay.fxi.admission.ReleaseAdmission
import com.jay.fxi.data.auth.AuthFenceStream
import com.jay.fxi.data.auth.AuthIdentityFence
import com.jay.fxi.data.auth.AuthTokenProvider
import com.jay.fxi.data.entitlements.KrxContestSwitch
import com.jay.fxi.data.entitlements.PremiumAccessCoordinator
import com.jay.fxi.data.entitlements.TopicAccessSnapshot
import javax.inject.Inject
import javax.inject.Provider
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch

@Singleton
class AlertEventBus() {
    private var krxContestSwitch = KrxContestSwitch.OFF
    private var admitted: () -> Boolean = { ReleaseAdmission.isOpen }
    private var tapOwner: PendingAlertTapOwner? = null
    private var snapshot: (() -> TopicAccessSnapshot)? = null
    private var liveIdentity: (() -> AuthIdentityFence?)? = null
    private val pumpLock = Any()
    private var pumping = false
    private var pumpRequested = false
    private var bufferFull = false
    private var drains = 0L

    @Inject
    internal constructor(
        krxContestSwitch: KrxContestSwitch,
        coordinatorProvider: Provider<PremiumAccessCoordinator>,
        authTokenProvider: Provider<AuthTokenProvider>,
        authFenceStream: Provider<AuthFenceStream>
    ) : this() {
        this.krxContestSwitch = krxContestSwitch
        // D24 precedes both the mode read and every provider resolution.
        if (ReleaseAdmission.isOpen && krxContestSwitch.enabled) {
            val coordinator = coordinatorProvider.get()
            val auth = authTokenProvider.get()
            install(
                PendingAlertTapOwner(), { coordinator.accessSnapshot }, auth::currentIdentityFence,
                coordinator.accessRevisions, authFenceStream.get(),
                CoroutineScope(SupervisorJob() + Dispatchers.Default)
            )
        }
    }

    internal constructor(
        tapOwner: PendingAlertTapOwner?, enabled: Boolean, admitted: () -> Boolean,
        accessSnapshot: () -> TopicAccessSnapshot = { TopicAccessSnapshot.INITIAL },
        liveFence: () -> AuthIdentityFence? = { null },
        revisions: StateFlow<Long>? = null, fences: AuthFenceStream? = null,
        scope: CoroutineScope? = null
    ) : this() {
        this.krxContestSwitch = KrxContestSwitch(enabled)
        this.admitted = admitted
        if (admitted() && enabled) install(tapOwner ?: PendingAlertTapOwner(), accessSnapshot, liveFence, revisions, fences, scope)
    }

    private fun install(
        owner: PendingAlertTapOwner,
        accessSnapshot: () -> TopicAccessSnapshot,
        liveFence: () -> AuthIdentityFence?,
        revisions: StateFlow<Long>?,
        fences: AuthFenceStream?,
        scope: CoroutineScope?
    ) {
        tapOwner = owner
        snapshot = accessSnapshot
        liveIdentity = liveFence
        if (scope == null) return
        if (fences != null) {
            val identities = Channel<AuthIdentityFence?>(Channel.UNLIMITED)
            fences.observe { identity ->
                // This may run under the auth delivery pump/PAC mutex: enqueue only.
                check(identities.trySend(identity).isSuccess)
            }
            scope.launch {
                for (identity in identities) {
                    owner.identityChanged(identity)
                    reconcileAndPump()
                }
            }
        }
        if (revisions != null) scope.launch { revisions.collect { reconcileAndPump() } }
        scope.launch {
            _events.subscriptionCount.collect {
                if (it > 0) reconcileAndPump()
            }
        }
    }

    internal val pendingTapEnabled: Boolean get() = krxContestSwitch.enabled
    internal fun pendingTapReport(): PendingTapPurgeReport = tapOwner?.report() ?: PendingTapPurgeReport()

    internal fun pendingTapIntake(): AlertTapIntake = AlertTapIntake(
        context = {
            check(admitted() && pendingTapEnabled)
            val read = readAccess()
            tapOwner?.reconcile(read.first, read.second)
            AlertTapContext.capture(read.first, read.second)
        },
        capture = ::capturePendingTap,
        classify = { ticket -> tapOwner?.classify(ticket) ?: AlertTapClassification.UNKNOWN },
        forward = ::forwardPendingTap
    )

    internal fun capturePendingTap(
        event: AlertEvent?, metadata: AlertTapMetadata, context: AlertTapContext
    ): AlertTapCaptureResult {
        if (!admitted() || !pendingTapEnabled) return AlertTapCaptureResult.REJECTED
        return tapOwner?.capture(event, metadata, context, awaitingForward = true) ?: AlertTapCaptureResult.REJECTED
    }

    internal fun forwardPendingTap(event: AlertEvent): Boolean {
        if (!admitted() || !pendingTapEnabled || event !is AlertEvent.PendingTap) return false
        val owner = tapOwner ?: return false
        if (!owner.forward(event.ticket)) return false
        reconcileAndPump()
        return true
    }

    /** The legacy VM consumes ordinary events only. */
    internal fun registerPendingTapConsumer(): AutoCloseable = AutoCloseable {}

    internal fun registerPendingTapConsumer(families: Set<AlertFamily>): PendingTapRegistration {
        val handle = PendingTapRegistration(this)
        if (families.isNotEmpty() && admitted() && pendingTapEnabled) {
            tapOwner?.register(handle, families)
            reconcileAndPump()
        }
        return handle
    }

    internal fun closeRegistration(handle: PendingTapRegistration) {
        tapOwner?.unregister(handle)
        reconcileAndPump()
    }

    internal fun consumePendingTap(event: AlertEvent, action: (AlertEvent) -> AlertTapReceipt): AlertTapReceipt {
        if (!admitted() || event is AlertEvent.PendingTap) return AlertTapReceipt.REJECTED
        return try { action(event) } finally { reconcileAndPump() }
    }

    internal fun consumePendingTap(
        event: AlertEvent.PendingTap,
        registration: PendingTapRegistration,
        action: (ClaimedAlertTap) -> AlertTapReceipt
    ): AlertTapReceipt {
        if (!admitted() || !pendingTapEnabled || registration.bus !== this) return AlertTapReceipt.REJECTED
        val owner = tapOwner ?: return AlertTapReceipt.REJECTED
        val receipt = owner.consumeCurrent(event.ticket, registration, ::reconcileAndPump, ::readAccess, action)
        if (receipt != AlertTapReceipt.REJECTED) reconcileAndPump()
        return receipt
    }

    internal fun pendingTapCapacityAvailable() {
        val retry = synchronized(pumpLock) {
            drains++
            bufferFull
        }
        if (retry) reconcileAndPump()
    }

    private fun readAccess(): Pair<TopicAccessSnapshot, AuthIdentityFence?> {
        // Read live first: auth callbacks only enqueue and cannot re-enter this bridge.
        return try {
            val identitySupplier = liveIdentity
            val live = identitySupplier?.invoke()
            (snapshot?.invoke() ?: TopicAccessSnapshot.INITIAL) to live
        } catch (error: Throwable) {
            tapOwner?.recordFailure()
            throw error
        }
    }

    private fun reconcileAndPump() {
        if (!admitted() || !pendingTapEnabled) return
        val owner = tapOwner ?: return
        synchronized(pumpLock) {
            if (pumping) {
                pumpRequested = true
                return
            }
            pumping = true
        }
        try {
            do {
                val drainBefore = synchronized(pumpLock) { bufferFull = false; drains }
                val read = readAccess()
                val ready = owner.dispatchable(read.first, read.second)
                if (_events.subscriptionCount.value > 0) {
                    for (ticket in ready) {
                        if (!owner.markQueued(ticket)) continue
                        if (!_events.tryEmit(AlertEvent.PendingTap(ticket))) {
                            owner.releaseQueued(ticket)
                            synchronized(pumpLock) {
                                bufferFull = true
                                if (drains != drainBefore) pumpRequested = true
                            }
                            break
                        }
                    }
                }
                synchronized(pumpLock) {
                    if (!pumpRequested) {
                        pumping = false
                        return
                    }
                    pumpRequested = false
                }
            } while (true)
        } catch (failure: Throwable) {
            synchronized(pumpLock) { pumping = false }
            throw failure
        }
    }

    private val _events = MutableSharedFlow<AlertEvent>(extraBufferCapacity = 10)
    val events: SharedFlow<AlertEvent> = _events.asSharedFlow()

    fun emit(event: AlertEvent): Boolean {
        if (!admitted()) return false
        return _events.tryEmit(event)
    }
}

internal class PendingTapRegistration(internal val bus: AlertEventBus) : AutoCloseable {
    override fun close() = bus.closeRegistration(this)
}

/** The three server alert families (FCM `type`: rate_alert / source_rate_alert / comparison_alert). */
enum class AlertFamily { BANK, SOURCE, COMPARISON }

sealed class AlertEvent {
    /** Only the owner can unwrap this process-local custody marker. */
    internal data class PendingTap(val ticket: AlertTapTicket) : AlertEvent()

    /** One setting of [family] fired. */
    data class SettingTriggered(val settingId: Int, val family: AlertFamily = AlertFamily.BANK) : AlertEvent()
    /** [family]'s settings need a reload (its push carried no readable setting id). */
    data class FamilyRefreshNeeded(val family: AlertFamily) : AlertEvent()
    /** Every family needs a reload (sync_alerts or an unreadable bank setting id). */
    data object RefreshNeeded : AlertEvent()
}
