package com.jay.fxi.service

import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import android.os.Looper
import android.util.Log
import com.jay.fxi.data.auth.AuthIdentityFence
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import androidx.core.app.NotificationCompat
import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage
import com.jay.fxi.admission.DeletionGate
import com.jay.fxi.data.auth.AuthTokenProvider
import com.jay.fxi.BuildConfig
import com.jay.fxi.MainActivity
import com.jay.fxi.R
import com.jay.fxi.admission.ReleaseAdmission
import com.jay.fxi.data.alerts.AlertFamilyRefresherRegistry
import com.jay.fxi.shouldStartAppOwnedServices
import com.jay.fxi.showAlertNotification
import com.jay.fxi.data.entitlements.KrxContestSwitch
import com.jay.fxi.subscription.SubscriptionManager
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Provider

@AndroidEntryPoint
class FXiMessagingService : FirebaseMessagingService() {

    @Inject lateinit var pushNotificationManagerProvider: Provider<PushNotificationManager>
    @Inject lateinit var subscriptionManagerProvider: Provider<SubscriptionManager>
    @Inject lateinit var alertEventBusProvider: Provider<AlertEventBus>
    @Inject internal lateinit var alertFamiliesProvider: Provider<AlertFamilyRefresherRegistry>

    @Inject lateinit var krxContestSwitch: KrxContestSwitch

    @Inject internal lateinit var tokens: Provider<AuthTokenProvider>
    private val gate get() = checkNotNull(DeletionGate.process)
    private val serviceScope by lazy { CoroutineScope(SupervisorJob() + Dispatchers.IO) }

    private data class Delivery(val permit: DeletionGate.Permit, val owner: AuthIdentityFence?)
    private val sdkDelivery = ThreadLocal<Delivery>()

    private fun initialDelivery(kind: String): Delivery? {
        if (BuildConfig.BENCHMARK_NO_DATA_MODE) return null
        val state = gate.state.value
        val reading = state.destination == DeletionGate.Destination.Reading && state.revision == 0L
        if (!reading && state.destination != DeletionGate.Destination.Empty) return null
        val owner = tokens.get().currentIdentityFence()
        val revision = if (reading) {
            if (Looper.myLooper() == Looper.getMainLooper()) return null
            gate.observe?.invoke("service-$kind-wait")
            val next = runBlocking {
                withTimeoutOrNull(INITIAL_READ_TIMEOUT_MS) { gate.state.first { it.revision != state.revision } }
            } ?: run {
                gate.observe?.invoke("service-$kind-timeout")
                return null
            }
            if (next.destination != DeletionGate.Destination.Empty || next.revision != state.revision + 1) return null
            next.revision
        } else state.revision
        val permit = gate.capture()?.takeIf { it.revision == revision } ?: return null
        return gate.use(permit) { Delivery(permit, owner).takeIf { tokens.get().currentIdentityFence() == owner } }
    }

    // Notification messages received in the background can be displayed by the SDK before
    // onMessageReceived. Serialize that SDK delivery against closing the app's admission.
    override fun handleIntent(intent: Intent) {
        if (intent.action == "com.google.android.c2dm.intent.RECEIVE" ||
            intent.action == "com.google.firebase.messaging.RECEIVE_DIRECT_BOOT") {
            if (!ReleaseAdmission.isOpen) return
            val delivery = initialDelivery("message") ?: run {
                gate.observe?.invoke("message-refused-${intent.getStringExtra("google.message_id")}")
                return
            }
            gate.use(delivery.permit) {
                if (tokens.get().currentIdentityFence() != delivery.owner) return@use
                sdkDelivery.set(delivery)
                try { super.handleIntent(intent) } finally { sdkDelivery.remove() }
            }
        } else {
            super.handleIntent(intent)
        }
    }

    override fun onNewToken(token: String) {
        if (!ReleaseAdmission.isOpen) return
        super.onNewToken(token)
        Log.d(TAG, "New FCM token received")
        fun completed() {
            gate.observe?.invoke("token-done")
            gate.effects?.after("token-completed", token, true)
        }
        val delivery = initialDelivery("token")
        val owner = delivery?.owner
        if (delivery == null || owner == null) {
            completed()
            return
        }
        val permit = delivery.permit
        // Undispatched: the change is announced before this callback returns, not when a worker gets to it.
        serviceScope.launch(permit.forOwner(owner), CoroutineStart.UNDISPATCHED) {
            // A token rotation reaches this service whether or not any screen exists, so gating
            // Root was never enough. No flag is passed at all now: the push manager decides against
            // the identity it captures, which is the only one the registration can actually be sent
            // as.
            try {
                if (!permit.current() || tokens.get().currentIdentityFence() != owner) return@launch
                gate.observe?.invoke("token-admitted")
                pushNotificationManagerProvider.get().onNewToken()
            } finally {
                completed()
            }
        }
    }

    internal data class ReceivedAlert(val raw: RemoteMessage, val permit: DeletionGate.Permit,
                                     val owner: AuthIdentityFence?) {
        val data get() = raw.data
        val notification get() = raw.notification
    }

    override fun onMessageReceived(received: RemoteMessage) {
        if (!ReleaseAdmission.isOpen) return
        val delivery = sdkDelivery.get() ?: return
        if (!delivery.permit.current() || tokens.get().currentIdentityFence() != delivery.owner) return
        super.onMessageReceived(received)
        val message = ReceivedAlert(received, delivery.permit, delivery.owner)
        Log.d(TAG, "Message received: type=${message.data["type"]}")

        if (message.data["type"] == AlertFamilyRefresherRegistry.COMPARISON_ALERT ||
            message.data["notification_type"] == AlertFamilyRefresherRegistry.COMPARISON_ALERT) {
            if (shouldStartAppOwnedServices(ReleaseAdmission.isOpen, BuildConfig.BENCHMARK_NO_DATA_MODE)) {
                AlertFamilyRefresherRegistry.deliverComparisonPush(message.data, { alertFamiliesProvider.get() }) { admitted ->
                    showAlertNotification(message, AlertFamilyRefresherRegistry.COMPARISON_ALERT, admitted)
                }
            }
            return
        }
        val type = message.data["type"] ?: return
        val route = AlertPushRouting.route(type, message.data["setting_id"]) ?: return
        if (type == AlertFamilyRefresherRegistry.SOURCE_RATE_ALERT) {
            if (shouldStartAppOwnedServices(ReleaseAdmission.isOpen, BuildConfig.BENCHMARK_NO_DATA_MODE)) {
                AlertFamilyRefresherRegistry.deliverSourcePush(message.data, { alertFamiliesProvider.get() }) { admitted ->
                    showAlertNotification(message, type, admitted)
                }
            }
            return
        }
        // S1 (D21): a bank alert acts only for the session it came to, while its premium stands, up to the banner. The silent
        // sync shows nothing and the registry checks it.
        val admitted = { alertFamiliesProvider.get().confirms(message.owner) }
        if (route.showBanner && !admitted()) return
        alertEventBusProvider.get().emit(route.event)
        AlertFamilyRefresherRegistry.deliverPush(
            type, message.data["setting_id"], message.data["is_repeat"],
            shouldStartAppOwnedServices(ReleaseAdmission.isOpen, BuildConfig.BENCHMARK_NO_DATA_MODE)
        ) { alertFamiliesProvider.get() }
        if (route.showBanner) showAlertNotification(message, type, admitted)
    }

    /**
     * 알림 메시지에서 title/body 추출 (notification → data → default 폴백)
     */
    private fun parseNotificationContent(message: ReceivedAlert): Pair<String, String> {
        val title = message.notification?.title
            ?: message.data["title"]
            ?: "환율 알림"
        val body = message.notification?.body
            ?: message.data["body"]
            ?: "목표 환율에 도달했습니다"
        return title to body
    }

    internal fun showAlertNotification(
        message: ReceivedAlert,
        type: String,
        familyAdmitted: () -> Boolean,
        permit: DeletionGate.Permit,
        admitted: () -> Boolean = {
            familyAdmitted() && tokens.get().currentIdentityFence() == message.owner && permit.current()
        }
    ) {
        if (!ReleaseAdmission.isOpen || !admitted()) return
        val (title, body) = parseNotificationContent(message)

        val settingId = message.data["setting_id"]?.toIntOrNull()
        val intent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra(EXTRA_NOTIFICATION_TYPE, type)
            if (settingId != null) {
                putExtra(EXTRA_SETTING_ID, settingId)
            }
            message.data[EXTRA_IS_REPEAT]?.let { putExtra(EXTRA_IS_REPEAT, it) }
        }
        if (krxContestSwitch.enabled) {
            AlertTapEntry.copyForegroundClassification(message.data, AndroidAlertTapExtras(intent))
        } else if (type == AlertFamilyRefresherRegistry.SOURCE_RATE_ALERT) {
            intent.putExtra("source", message.data["source"])
            intent.putExtra("asset", message.data["asset"])
        } else if (type == AlertFamilyRefresherRegistry.COMPARISON_ALERT) {
            for (key in AlertFamilyRefresherRegistry.COMPARISON_PAIR_KEYS) {
                message.data[key]?.let { intent.putExtra(key, it) }
            }
        }
        // 고유 notificationId를 requestCode로 사용 (동일 알림 업데이트 보장)
        val notificationId = System.currentTimeMillis().toInt()
        if (!admitted()) return
        val pendingIntent = PendingIntent.getActivity(
            this, notificationId, intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val notification = NotificationCompat.Builder(this, CHANNEL_RATE_ALERTS)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setContentIntent(pendingIntent)
            .build()

        permit.gate.effects?.before("notify", type)
        val notificationManager = getSystemService(NotificationManager::class.java)
        if (admitted()) notificationManager.notify(notificationId, notification)
    }

    companion object {
        private const val INITIAL_READ_TIMEOUT_MS = 10_000L
        private const val TAG = "FXiMessaging"
        const val CHANNEL_RATE_ALERTS = "rate_alerts"
        const val EXTRA_NOTIFICATION_TYPE = "notification_type"
        const val EXTRA_SETTING_ID = "setting_id"
        const val EXTRA_IS_REPEAT = "is_repeat"
    }
}
