package com.jay.fxi.data.alerts

import com.jay.fxi.admission.DeletionGate
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import com.jay.fxi.data.auth.AuthIdentityFence
import com.jay.fxi.data.auth.AuthTokenProvider
import com.jay.fxi.data.entitlements.FreshPremiumRequests
import com.jay.fxi.data.entitlements.OwnedPremiumAccess
import com.jay.fxi.data.entitlements.PremiumAccessCoordinator
import com.jay.fxi.data.entitlements.confirmsPremiumFor
import com.jay.fxi.data.remote.TopicRuntimeOwner
import com.jay.fxi.data.remote.TopicUseAuthority
import com.jay.fxi.service.AlertTapCodec
import com.jay.fxi.service.AlertTapExtraKind
import com.jay.fxi.service.AlertTapExtras
import com.jay.fxi.service.AlertEvent
import com.jay.fxi.service.AlertEventBus
import com.jay.fxi.service.AlertTapReceipt
import com.jay.fxi.service.ClaimedAlertTap
import com.jay.fxi.service.PendingTapRegistration
import com.jay.fxi.service.tapFamily
import kotlinx.coroutines.flow.onSubscription
import com.jay.fxi.service.AlertFamily
import com.jay.fxi.service.NotificationCapabilityMonitor
import javax.inject.Inject
import javax.inject.Provider
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch

/** S8-3: what every registered family receives: the process lifecycle and the silent sync. */
internal interface AlertLifecycleAdapter {
    fun onForeground(authoritative: Boolean = false)
    fun onBackground()
    fun onSync()
}

/** A family that also takes the bank's individual push and tap; the registry hands those to such a family only. */
internal interface AlertFamilyAdapter : AlertLifecycleAdapter {
    fun onBankPush(id: Int?, isRepeat: String?) {}
}

internal data class SourceAlertDelivery(
    val source: String,
    val asset: String,
    val id: Int?,
    val repeat: String?
)

@Singleton
internal class AlertFamilyRefresherRegistry internal constructor(
    private val families: List<() -> AlertLifecycleAdapter>,
    private val lifecycle: () -> Lifecycle,
    private val postToMain: (() -> Unit) -> Unit,
    private val premium: StateFlow<OwnedPremiumAccess>,
    private val liveIdentity: () -> AuthIdentityFence?,
    private val scope: CoroutineScope,
    private val reportFailure: () -> Unit = {
        Log.w(TAG, "alert family adapter dispatch failed")
        Unit
    },
    private val foregroundHooks: List<() -> Unit> = emptyList(),
    private var captureSourceUse: () -> AlertSettingsUse? = { null },
    /** K3 (S10-37): the captured source use with the KRX use its lifetime has now; unchanged when the switch is off. */
    private var attachSourceKrx: (AlertSettingsUse) -> AlertSettingsUse = { it },
    /** S1 (D23): an opened premium push has the session's premium asked afresh. */
    private val askPremium: (AuthIdentityFence) -> Unit = {},
    /** S1 (D21): false from the moment an end of access is recorded, before the premium state shows it. */
    private val accessStands: () -> Boolean = { true },
    private val tapBus: Provider<AlertEventBus>? = null,
    private var tapEnabled: Boolean = false
) {
    @Inject constructor(
        bank: Provider<BankAlertSettingsOwner>,
        source: Provider<SourceAlertSettingsOwner>,
        comparison: Provider<ComparisonAlertSettingsOwner>,
        coordinator: PremiumAccessCoordinator,
        tokens: AuthTokenProvider,
        freshPremium: FreshPremiumRequests,
        capability: Provider<NotificationCapabilityMonitor>,
        bus: Provider<AlertEventBus>
    ) : this(
        listOf({ bank.get() }, { source.get() }, { comparison.get() }),
        { ProcessLifecycleOwner.get().lifecycle },
        { action -> Handler(Looper.getMainLooper()).post { action() }; Unit },
        coordinator.state,
        tokens::currentIdentityFence,
        CoroutineScope(SupervisorJob() + Dispatchers.Main),
        foregroundHooks = listOf({ capability.get().onForeground() }),
        askPremium = freshPremium::request,
        accessStands = coordinator::userAccessStands,
        tapBus = bus
    )

    @Inject
    internal fun bindSourceUse(topic: TopicRuntimeOwner, uses: TopicUseAuthority, access: AlertSettingsAccess) {
        captureSourceUse = capture@{
            val fence = topic.currentAccessFence() ?: return@capture null
            val lifetime = uses.acquire(fence) ?: return@capture null
            AlertSettingsUse(fence.identity, fence, lifetime).takeIf(access::admits)
        }
        attachSourceKrx = access::withAvailableKrx
        krxDelivery = access.krxEnabled
        tapEnabled = access.krxEnabled
    }

    private var started = false
    private var foreground: Boolean? = null
    private var pendingFor: AuthIdentityFence? = null
    private val adapters = mutableListOf<AlertLifecycleAdapter>()

    /** Main. Resolve families only once, before an observer can replay the current foreground. */
    fun start() {
        if (started) return
        started = true
        families.forEach { supplier ->
            try {
                adapters += supplier()
            } catch (e: Exception) {
                reportFailure()
            }
        }
        if (tapEnabled) startTapConsumer()
        val process = lifecycle()
        process.addObserver(object : DefaultLifecycleObserver {
            override fun onStart(owner: LifecycleOwner) {
                setForeground(true)
            }

            override fun onStop(owner: LifecycleOwner) {
                setForeground(false)
            }
        })
        scope.launch {
            premium.collect { access ->
                val pending = pendingFor
                if (pending != null && (liveIdentity() != pending || !access.confirmsPremiumFor(pending))) {
                    pendingFor = null
                }
            }
        }
        setForeground(process.currentState.isAtLeast(Lifecycle.State.STARTED))
    }

    private fun startTapConsumer() {
        val installed = buildSet {
            if (adapters.any { it is BankAlertSettingsOwner }) add(AlertFamily.BANK)
            if (adapters.any { it is SourceAlertSettingsOwner }) add(AlertFamily.SOURCE)
            if (adapters.any { it is ComparisonAlertSettingsOwner }) add(AlertFamily.COMPARISON)
        }
        if (installed.isEmpty()) return
        val bus = checkNotNull(tapBus).get()
        scope.launch {
            var registration: PendingTapRegistration? = null
            try {
                bus.events.onSubscription {
                    registration = bus.registerPendingTapConsumer(installed)
                }.collect { event ->
                    if (event is AlertEvent.PendingTap) {
                        try {
                            bus.consumePendingTap(event, checkNotNull(registration), ::deliverClaimedTap)
                        } catch (failure: Exception) {
                            if (failure is kotlinx.coroutines.CancellationException) throw failure
                            reportFailure()
                        }
                    } else {
                        bus.pendingTapCapacityAvailable()
                    }
                }
            } finally {
                registration?.close()
            }
        }
    }

    internal fun deliverClaimedTap(tap: ClaimedAlertTap): AlertTapReceipt {
        val context = tap.context
        val identity = context.identity ?: return AlertTapReceipt.UNHANDLED
        if (liveIdentity() != identity) return AlertTapReceipt.REJECTED
        val raw = tap.metadata
        val family = tap.event.tapFamily()
        val fence = context.generalFence
        val lifetime = context.generalLifetime
        val use = if (fence != null && lifetime != null) AlertSettingsUse(identity, fence, lifetime,
            if (family == AlertFamily.SOURCE) context.scope?.use else null) else null
        val accepted = when (family) {
            AlertFamily.BANK -> {
                val bank = adapters.filterIsInstance<BankAlertSettingsOwner>().single()
                if (use == null && context.userAccessEpoch != null) return AlertTapReceipt.UNHANDLED
                val trigger = tap.event as? AlertEvent.SettingTriggered
                bank.onBankTap(trigger?.settingId, trigger?.let { raw.isRepeat }, identity, use, tap.permit)
            }
            AlertFamily.SOURCE -> {
                if (use == null) return AlertTapReceipt.UNHANDLED
                val event = SourceAlertDelivery(raw.source ?: return AlertTapReceipt.UNHANDLED,
                    raw.asset ?: return AlertTapReceipt.UNHANDLED, raw.intSettingId ?: raw.rawSettingId?.toIntOrNull(), raw.isRepeat)
                adapters.filterIsInstance<SourceAlertSettingsOwner>().single().onSourceTap(event, use, tap.permit)
            }
            AlertFamily.COMPARISON -> {
                if (use == null) return AlertTapReceipt.UNHANDLED
                val pair = ComparisonAlertPair(raw.tab ?: return AlertTapReceipt.UNHANDLED,
                    raw.diffType ?: return AlertTapReceipt.UNHANDLED,
                    (raw.leftSource ?: return AlertTapReceipt.UNHANDLED) to (raw.leftAsset ?: return AlertTapReceipt.UNHANDLED),
                    (raw.rightSource ?: return AlertTapReceipt.UNHANDLED) to (raw.rightAsset ?: return AlertTapReceipt.UNHANDLED))
                // S10-47: a pair with a 달러선물 leg is handled only under the KRX use captured with the tap, never one taken here.
                val tapUse = if (!ComparisonAlertKrxPolicy.involves(pair)) use
                    else AlertSettingsUse(identity, use.fence, use.lifetime, context.scope?.use ?: return AlertTapReceipt.UNHANDLED)
                if (!pair.supported(ComparisonAlertKrxPolicy.forKrx(tapUse.krx != null))) return AlertTapReceipt.UNHANDLED
                val id = when (raw.idKind) {
                    AlertTapExtraKind.MISSING -> null
                    AlertTapExtraKind.INT -> if (raw.rawCustomType == COMPARISON_ALERT) raw.intSettingId else return AlertTapReceipt.UNHANDLED
                    AlertTapExtraKind.STRING -> if (raw.rawType == COMPARISON_ALERT) raw.rawSettingId?.toIntOrNull() else return AlertTapReceipt.UNHANDLED
                    else -> return AlertTapReceipt.UNHANDLED
                }
                adapters.filterIsInstance<ComparisonAlertSettingsOwner>().single().onComparisonTap(pair, id, raw.isRepeat, tapUse, tap.permit)
            }
            null -> return AlertTapReceipt.UNHANDLED
        }
        if (!accepted) return AlertTapReceipt.REJECTED
        askPremium(identity)
        return AlertTapReceipt.HANDLED
    }

    /** S1 (D21): [owner]'s session is still the live one and its premium stands. */
    fun confirms(owner: AuthIdentityFence?): Boolean =
        liveIdentity() == owner && premium.value.confirmsPremiumFor(owner) && accessStands()

    /** The enqueue itself may throw; the caller's delivery boundary reports that failure. */
    fun onSyncAlerts() {
        postToMain {
            val identity = liveIdentity()
            if (!premium.value.confirmsPremiumFor(identity)) {
                pendingFor = null
            } else if (foreground == true) {
                dispatch { it.onSync() }
            } else {
                pendingFor = identity
            }
        }
    }

    fun onBankPush(id: Int?, isRepeat: String?) {
        postToMain { dispatch { (it as? AlertFamilyAdapter)?.onBankPush(id, isRepeat) } }
    }

    private fun deliverComparison(pair: ComparisonAlertPair, id: Int?, repeat: String?, publish: ((() -> Boolean) -> Unit)?) {
        if (!pair.supported(ComparisonAlertKrxPolicy.forKrx(krxDelivery))) return
        val general = captureSourceUse() ?: return
        // K4: a pair with a 달러선물 leg is handled only under the session's KRX use, captured here and rechecked up to the banner.
        val use = if (!ComparisonAlertKrxPolicy.involves(pair)) general
            else attachSourceKrx(general).takeIf { it.krx != null } ?: return
        val deliver: () -> Unit = action@{
            try {
                val owner = adapters.filterIsInstance<ComparisonAlertSettingsOwner>().singleOrNull() ?: return@action
                if (publish != null && foreground != true) return@action
                if (!owner.onComparisonDelivery(pair, id, repeat, use)) return@action
                if (publish != null && owner.admitsDelivery(use)) publish { foreground == true && owner.admitsDelivery(use) }
            } catch (failure: Exception) {
                reportFailure()
            }
        }
        if (publish == null) deliver() else postToMain(deliver)
    }

    private fun deliverSource(event: SourceAlertDelivery, publish: ((() -> Boolean) -> Unit)?) {
        val general = captureSourceUse() ?: return
        // A 달러선물 alert is handled only under the session's KRX use, captured here and rechecked up to the banner.
        val use = if (!SourceAlertKrxPolicy.isKrx(event.source, event.asset)) general
            else attachSourceKrx(general).takeIf { it.krx != null } ?: return
        val deliver: () -> Unit = action@{
            try {
                val owner = adapters.filterIsInstance<SourceAlertSettingsOwner>().singleOrNull() ?: return@action
                if (publish != null && foreground != true) return@action
                if (!owner.admitsDelivery(use)) return@action
                owner.onSourceDelivery(event, use)
                if (publish != null && owner.admitsDelivery(use)) publish { foreground == true && owner.admitsDelivery(use) }
            } catch (failure: Exception) {
                reportFailure()
            }
        }
        if (publish == null) deliver() else postToMain(deliver)
    }

    private fun setForeground(value: Boolean) {
        if (foreground == value) return
        foreground = value
        if (value) {
            foregroundHooks.forEach { hook ->
                try {
                    hook()
                } catch (e: Exception) {
                    reportFailure()
                }
            }
            val pending = pendingFor
            pendingFor = null
            val authoritative = pending != null && liveIdentity() == pending && premium.value.confirmsPremiumFor(pending)
            dispatch { it.onForeground(authoritative) }
        } else {
            dispatch { it.onBackground() }
        }
    }

    private fun dispatch(action: (AlertLifecycleAdapter) -> Unit) {
        adapters.toList().forEach { adapter ->
            try {
                action(adapter)
            } catch (e: Exception) {
                reportFailure()
            }
        }
    }

    companion object {
        private const val TAG = "AlertFamilies"
        const val SYNC_ALERTS = "sync_alerts"
        const val RATE_ALERT = "rate_alert"
        const val SOURCE_RATE_ALERT = "source_rate_alert"
        const val COMPARISON_ALERT = "comparison_alert"
        val COMPARISON_PAIR_KEYS = listOf("tab", "diff_type", "left_source", "left_asset", "right_source", "right_asset")

        /**
         * K3 (S10-37): the shared switch as the registry was injected with it. Off (the default, also before injection) refuses a
         * 달러선물 pair before the registry is resolved, as before K3; a foreground delivery needs a started registry anyway.
         */
        @Volatile internal var krxDelivery = false

        /** [extension]: the KRX pairs a push may carry ([krxDelivery]); a tap parses with the general policy only. */
        private fun comparisonPair(field: (String) -> String?, extension: ComparisonPairExtension? = null): ComparisonAlertPair? {
            val tab = field("tab") ?: return null
            val kind = field("diff_type") ?: return null
            val left = (field("left_source") ?: return null) to (field("left_asset") ?: return null)
            val right = (field("right_source") ?: return null) to (field("right_asset") ?: return null)
            return ComparisonAlertPair(tab, kind, left, right).takeIf { it.supported(extension) }
        }

        fun deliverComparisonPush(
            data: Map<String, String>, resolve: () -> AlertFamilyRefresherRegistry, publish: (() -> Boolean) -> Unit
        ) {
            if (data["type"] != COMPARISON_ALERT || data["notification_type"]?.let { it != COMPARISON_ALERT } == true) return
            val pair = comparisonPair(data::get, ComparisonAlertKrxPolicy.forKrx(krxDelivery)) ?: return
            try {
                resolve().deliverComparison(pair, data["setting_id"]?.toIntOrNull(), data["is_repeat"], publish)
            } catch (failure: Exception) {
                Log.w(TAG, "comparison alert delivery failed")
            }
        }

        fun consumeComparisonTap(extras: AlertTapExtras, gateOpen: Boolean, resolve: () -> AlertFamilyRefresherRegistry): Boolean {
            fun string(key: String) = if (extras.kind(key) == AlertTapExtraKind.STRING) extras.readString(key) else null
            val custom = string(AlertTapCodec.CUSTOM_TYPE)
            val server = string(AlertTapCodec.SERVER_TYPE)
            if (custom != COMPARISON_ALERT && server != COMPARISON_ALERT) return false
            val idKey = AlertTapCodec.CUSTOM_ID
            val pair: ComparisonAlertPair
            val id: Int?
            val repeat: String?
            try {
                if (!gateOpen) return true
                if (extras.kind(AlertTapCodec.CUSTOM_TYPE) != AlertTapExtraKind.MISSING && custom != COMPARISON_ALERT) return true
                if (extras.kind(AlertTapCodec.SERVER_TYPE) != AlertTapExtraKind.MISSING && server != COMPARISON_ALERT) return true
                pair = comparisonPair(::string) ?: return true
                id = when (extras.kind(idKey)) {
                    AlertTapExtraKind.MISSING -> null
                    AlertTapExtraKind.INT -> if (custom != null) extras.readInt(idKey, -1) else return true
                    AlertTapExtraKind.STRING -> if (server != null) string(idKey)?.toIntOrNull() else return true
                    else -> return true
                }
                repeat = string("is_repeat")
            } finally {
                for (key in COMPARISON_PAIR_KEYS + listOf(AlertTapCodec.CUSTOM_TYPE, AlertTapCodec.SERVER_TYPE,
                        idKey, "is_repeat", "source", "asset", "title", "body", "left_rate", "right_rate",
                        "left_observed_at", "right_observed_at", "threshold", "operator", "spread")) extras.remove(key)
            }
            try {
                resolve().deliverComparison(pair, id, repeat, null)
            } catch (failure: Exception) {
                Log.w(TAG, "comparison alert tap delivery failed")
            }
            return true
        }

        private fun acceptSource(
            source: String?, asset: String?, id: Int?, repeat: String?,
            resolve: () -> AlertFamilyRefresherRegistry, publish: ((() -> Boolean) -> Unit)?
        ) {
            if (source == null || asset == null || !SourceAlertKrxPolicy.forKrx(krxDelivery).admits(source, asset)) return
            try {
                resolve().deliverSource(SourceAlertDelivery(source, asset, id, repeat), publish)
            } catch (failure: Exception) {
                Log.w(TAG, "source alert delivery failed")
            }
        }

        fun deliverSourcePush(
            data: Map<String, String>, resolve: () -> AlertFamilyRefresherRegistry, publish: (() -> Boolean) -> Unit
        ) {
            if (data["type"] != SOURCE_RATE_ALERT) return
            acceptSource(data["source"], data["asset"], data["setting_id"]?.toIntOrNull(), data["is_repeat"], resolve, publish)
        }

        fun consumeSourceTap(extras: AlertTapExtras, gateOpen: Boolean, resolve: () -> AlertFamilyRefresherRegistry): Boolean {
            fun string(key: String): String? = if (extras.kind(key) == AlertTapExtraKind.STRING) extras.readString(key) else null
            val custom = string(AlertTapCodec.CUSTOM_TYPE)
            val server = string(AlertTapCodec.SERVER_TYPE)
            if (custom != SOURCE_RATE_ALERT && server != SOURCE_RATE_ALERT) return false
            try {
                fun agrees(key: String, value: String?) =
                    extras.kind(key) == AlertTapExtraKind.MISSING || value == SOURCE_RATE_ALERT
                if (gateOpen && agrees(AlertTapCodec.CUSTOM_TYPE, custom) && agrees(AlertTapCodec.SERVER_TYPE, server)) {
                    val id = when (extras.kind(AlertTapCodec.CUSTOM_ID)) {
                        AlertTapExtraKind.INT -> extras.readInt(AlertTapCodec.CUSTOM_ID, -1)
                        AlertTapExtraKind.STRING -> extras.readString(AlertTapCodec.CUSTOM_ID)?.toIntOrNull()
                        else -> null
                    }
                    acceptSource(string("source"), string("asset"), id,
                        string("is_repeat"), resolve, null)
                }
            } finally {
                for (key in listOf(AlertTapCodec.CUSTOM_TYPE, AlertTapCodec.SERVER_TYPE, AlertTapCodec.CUSTOM_ID,
                        "is_repeat", "source", "asset")) extras.remove(key)
            }
            return true
        }

        fun deliverPush(
            type: String,
            settingId: String?,
            isRepeat: String?,
            gateOpen: Boolean,
            reportFailure: () -> Unit = {
                Log.w(TAG, "alert family push delivery failed")
                Unit
            },
            resolve: () -> AlertFamilyRefresherRegistry
        ) {
            if (!gateOpen) return
            try {
                when (type) {
                    SYNC_ALERTS -> resolve().onSyncAlerts()
                    RATE_ALERT -> resolve().onBankPush(settingId?.toIntOrNull(), isRepeat)
                }
            } catch (e: Exception) {
                reportFailure()
            }
        }

        fun deliverTap(
            event: AlertEvent,
            isRepeat: String?,
            gateOpen: Boolean,
            reportFailure: () -> Unit = {
                Log.w(TAG, "alert family tap delivery failed")
                Unit
            },
            resolve: () -> AlertFamilyRefresherRegistry
        ) {
            if (!gateOpen) return
            try {
                when {
                    event is AlertEvent.SettingTriggered && event.family == AlertFamily.BANK -> resolve().onBankPush(event.settingId, isRepeat)
                    event == AlertEvent.RefreshNeeded -> resolve().onBankPush(null, null)
                }
            } catch (e: Exception) {
                reportFailure()
            }
        }
    }
}

/** The deletion revision travels with the original protected use through waits and retries. */
internal class AlertTapRead(val use: AlertSettingsUse, val permit: DeletionGate.Permit?) {
    fun current(): Boolean = current(permit)

    companion object {
        fun current(permit: DeletionGate.Permit?): Boolean {
            val process = DeletionGate.process
            return DeletionGate.admitted(permit) && (process == null || process === permit?.gate)
        }
    }
}
