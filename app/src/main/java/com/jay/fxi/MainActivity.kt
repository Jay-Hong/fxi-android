package com.jay.fxi

import androidx.activity.viewModels
import androidx.lifecycle.ViewModel
import androidx.lifecycle.lifecycleScope
import com.jay.fxi.admission.DeletionGate
import com.jay.fxi.data.auth.AuthIdentityFence
import com.jay.fxi.data.auth.AuthTokenProvider
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import com.jay.fxi.admission.ReleaseAdmission
import com.jay.fxi.data.alerts.AlertFamilyRefresherRegistry
import com.jay.fxi.data.entitlements.KrxContestSwitch
import com.jay.fxi.service.AlertTapCaptureResult
import com.jay.fxi.service.AlertTapCodec
import com.jay.fxi.service.AlertTapContext
import com.jay.fxi.service.AlertTapEntry
import com.jay.fxi.service.AndroidAlertTapExtras
import com.jay.fxi.service.AlertEvent
import com.jay.fxi.service.AlertEventBus
import com.jay.fxi.service.AlertPushRouting
import com.jay.fxi.service.FXiMessagingService
import com.jay.fxi.subscription.SubscriptionManager
import com.jay.fxi.ui.screen.RootScreen
import com.jay.fxi.ui.theme.FXI_MAX_FONT_SCALE
import com.jay.fxi.ui.theme.FXiTheme
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Provider

internal class DeferredAlertIntents : ViewModel() {
    data class Input(val intent: Intent, val warm: Boolean, val revision: Long, val owner: AuthIdentityFence?,
                     val savedInstanceState: Bundle?, val tapContext: AlertTapContext?)
    data class ColdSlot(val event: AlertEvent.PendingTap, val revision: Long, val owner: AuthIdentityFence?)
    var changingConfigurationSlot: ColdSlot? = null
    val inputs = ArrayDeque<Input>()
}

@AndroidEntryPoint
class MainActivity : ComponentActivity() {
    @Inject
    lateinit var subscriptionManagerProvider: Provider<SubscriptionManager>

    @Inject
    lateinit var alertEventBusProvider: Provider<AlertEventBus>

    @Inject
    internal lateinit var alertFamiliesProvider: Provider<AlertFamilyRefresherRegistry>

    @Inject
    lateinit var krxContestSwitch: KrxContestSwitch

    // 새 Activity 인스턴스에서 pending 이벤트 저장 (Compose 준비 후 처리)
    private val _pendingAlertEvent = MutableStateFlow<AlertEvent?>(null)
    val pendingAlertEvent: StateFlow<AlertEvent?> = _pendingAlertEvent.asStateFlow()

    private val deferred: DeferredAlertIntents by viewModels()
    @Inject internal lateinit var tokens: Provider<AuthTokenProvider>
    private val gate get() = (application as FXiApplication).deletionGate
    private var selectedRevision = -1L
    private var slotRevision = -1L
    private var slotOwner: AuthIdentityFence? = null

    private fun receive(intent: Intent?, warm: Boolean, savedInstanceState: Bundle? = null) {
        if (savedInstanceState != null) return
        if (intent == null || (!intent.hasExtra("type") && !intent.hasExtra(FXiMessagingService.EXTRA_NOTIFICATION_TYPE))) return
        val state = gate.state.value
        gate.observe?.invoke("tap-received")
        val revision = AlertTapEntry.intakeRevision(state)
        val tapContext = if (revision == null || !krxContestSwitch.enabled) null else when (state.destination) {
            DeletionGate.Destination.Reading -> AlertTapContext.unconfirmed(tokens.get().currentIdentityFence())
            DeletionGate.Destination.Empty -> {
                val permit = gate.capture()?.takeIf { it.revision == revision } ?: return
                gate.use(permit) { alertEventBusProvider.get().pendingTapIntake().context() } ?: return
            }
            else -> return
        }
        val inputOwner = when {
            tapContext != null -> tapContext.identity
            revision != null -> tokens.get().currentIdentityFence()
            else -> null
        }
        if (revision != null && revision == selectedRevision && state.destination == DeletionGate.Destination.Empty) {
            gate.capture()?.takeIf { it.revision == revision }?.let { permit -> gate.use(permit) {
                if (tokens.get().currentIdentityFence() != inputOwner) return@use
                gate.observe?.invoke("tap-intake")
                if (warm) handleNotificationIntent(intent, tapContext) else deliverCold(intent, savedInstanceState, inputOwner, tapContext)
            } }
            return
        }
        val copy = Intent(intent)
        if (tapContext != null) {
            val extras = AndroidAlertTapExtras(intent)
            AlertTapCodec.clear(extras, extras.readString(AlertTapCodec.CUSTOM_TYPE) == "comparison_alert" ||
                extras.readString(AlertTapCodec.SERVER_TYPE) == "comparison_alert")
        } else {
            clearNotificationExtras(intent)
            for (key in com.jay.fxi.service.AlertTapCodec.CLASSIFICATION_KEYS) intent.removeExtra(key)
        }
        if (revision == null) return
        deferred.inputs.addLast(DeferredAlertIntents.Input(copy, warm, revision, inputOwner, savedInstanceState, tapContext))
        if (selectedRevision == revision) deliverDeferred(revision)
    }

    private fun deliverDeferred(revision: Long) {
        selectedRevision = revision
        val permit = gate.capture()?.takeIf { it.revision == revision } ?: return
        if (slotRevision != revision) _pendingAlertEvent.value = null
        slotRevision = revision
        while (deferred.inputs.isNotEmpty()) {
            val input = deferred.inputs.removeFirst()
            if (input.revision != revision) continue
            gate.use(permit) {
                if (input.owner != tokens.get().currentIdentityFence()) return@use
                gate.observe?.invoke("tap-intake")
                if (input.warm) handleNotificationIntent(input.intent, input.tapContext)
                else deliverCold(input.intent, input.savedInstanceState, input.owner, input.tapContext)
            }
        }
    }

    private fun deliverCold(intent: Intent, savedInstanceState: Bundle?, owner: AuthIdentityFence?, tapContext: AlertTapContext?) {
        slotOwner = owner
        if (tapContext != null) {
            if (ReleaseAdmission.isOpen && savedInstanceState == null) parsePendingAlertEvent(intent, tapContext)
            return
        }
        if (ReleaseAdmission.isOpen && savedInstanceState == null) {
            parsePendingAlertEvent(intent)
        }
    }

    /**
     * S10-31: a sheet, dialog, menu or popup is a window of its own, and its view makes its density again from this
     * Context's font scale — [FXiTheme]'s capped [androidx.compose.ui.platform.LocalDensity] does not reach it, so with a large
     * system font those windows grew past what their layouts hold while the main screen stayed capped. Capping the Context's
     * own scale gives every window the theme's limit. `Configuration()` leaves every other field unset, so only the font
     * scale is overridden; a font change recreates this activity (no `configChanges`), which runs this again.
     */
    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(newBase)
        if (newBase.resources.configuration.fontScale > FXI_MAX_FONT_SCALE) {
            applyOverrideConfiguration(Configuration().apply { fontScale = FXI_MAX_FONT_SCALE })
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        val splash = installSplashScreen()
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
        )

        if (savedInstanceState != null && ReleaseAdmission.isOpen && krxContestSwitch.enabled) {
            deferred.changingConfigurationSlot?.let { saved ->
                deferred.changingConfigurationSlot = null
                if (gate.capture()?.revision == saved.revision && tokens.get().currentIdentityFence() == saved.owner) {
                    slotRevision = saved.revision
                    slotOwner = saved.owner
                    _pendingAlertEvent.value = saved.event
                }
            }
        }

        // 알림 탭으로 새 Activity를 열 때 pending 이벤트 저장 (회전/복원 제외)
        if (ReleaseAdmission.isOpen) receive(intent, warm = false, savedInstanceState = savedInstanceState)

        val startupGate = if (shouldStartAppOwnedServices(ReleaseAdmission.isOpen, BuildConfig.BENCHMARK_NO_DATA_MODE)) gate else null
        if (startupGate != null && startupGate.state.value.destination == DeletionGate.Destination.Reading) {
            var contentInstalled = false
            splash.setKeepOnScreenCondition { !contentInstalled }
            // Queue on Main so restoration finishes starting the confirmed services before content is installed.
            lifecycleScope.launch(Dispatchers.Main) {
                startupGate.state.first { it.destination != DeletionGate.Destination.Reading }
                installRootContent(startupGate)
                contentInstalled = true
            }
        } else {
            installRootContent(startupGate)
        }
    }

    private fun installRootContent(startupGate: DeletionGate?) {
        startupGate?.observe?.invoke("root-content")
        setContent {
            FXiTheme {
                RootScreen(
                    subscriptionManagerProvider = subscriptionManagerProvider,
                    pendingAlertEvent = pendingAlertEvent,
                    onPendingAlertEventConsumed = { _pendingAlertEvent.value = null },
                    onNormalRootSelected = ::deliverDeferred,
                    onLockedRootSelected = {
                        selectedRevision = -1L
                        deferred.inputs.clear()
                        _pendingAlertEvent.value = null
                    },
                    slotIsCurrent = { gate.capture()?.revision == slotRevision && tokens.get().currentIdentityFence() == slotOwner },
                    alertEventBusProvider = alertEventBusProvider
                )
            }
        }
    }

    override fun onDestroy() {
        if (isChangingConfigurations && ReleaseAdmission.isOpen && krxContestSwitch.enabled) {
            deferred.changingConfigurationSlot = (_pendingAlertEvent.value as? AlertEvent.PendingTap)?.let {
                DeferredAlertIntents.ColdSlot(it, slotRevision, slotOwner)
            }
        }
        super.onDestroy()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (!ReleaseAdmission.isOpen) return
        // 앱이 이미 실행 중일 때 알림 탭 시 즉시 emit (구독자 준비됨)
        receive(intent, warm = true)
    }

    /**
     * 새 Activity 생성 시 Intent에서 AlertEvent 파싱 (Compose 준비 후 처리)
     */
    private fun parsePendingAlertEvent(intent: Intent?, tapContext: AlertTapContext? = null) {
        if (krxContestSwitch.enabled) {
            if (intent == null || tapContext == null) return
            val result = AlertTapEntry.intakeNew(
                AndroidAlertTapExtras(intent), false, alertEventBusProvider.get().pendingTapIntake(), tapContext
            )
            if (result is AlertTapCaptureResult.CAPTURED) {
                _pendingAlertEvent.value = AlertEvent.PendingTap(result.ticket)
            }
        } else {
        val event = parseAlertEventFromIntent(intent) ?: return
        _pendingAlertEvent.value = event
        clearNotificationExtras(intent)
    }
    }

    /**
     * 앱 실행 중 알림 탭 Intent 처리 (즉시 emit)
     */
    private fun handleNotificationIntent(intent: Intent?, tapContext: AlertTapContext?) {
        if (krxContestSwitch.enabled) {
            if (intent == null || tapContext == null) return
            AlertTapEntry.intakeWarm(
                extras = AndroidAlertTapExtras(intent),
                intake = alertEventBusProvider.get().pendingTapIntake(),
                context = tapContext
            )
        } else {
        val event = parseAlertEventFromIntent(intent) ?: return
        alertEventBusProvider.get().emit(event)
        clearNotificationExtras(intent)
    }
    }

    private fun parseAlertEventFromIntent(intent: Intent?): AlertEvent? {
        if (intent == null) return null
        if (AlertFamilyRefresherRegistry.consumeComparisonTap(
                AndroidAlertTapExtras(intent),
                shouldStartAppOwnedServices(ReleaseAdmission.isOpen, BuildConfig.BENCHMARK_NO_DATA_MODE)
            ) { alertFamiliesProvider.get() }) return null
        if (AlertFamilyRefresherRegistry.consumeSourceTap(
                AndroidAlertTapExtras(intent),
                shouldStartAppOwnedServices(ReleaseAdmission.isOpen, BuildConfig.BENCHMARK_NO_DATA_MODE)
            ) { alertFamiliesProvider.get() }) return null

        // 1. FXiMessagingService가 설정한 커스텀 extra (포그라운드 알림)
        // 2. 서버 FCM data payload 직접 전달 (백그라운드/종료 상태 시스템 알림)
        val type = intent.getStringExtra(FXiMessagingService.EXTRA_NOTIFICATION_TYPE)
            ?: intent.getStringExtra("type")

        // Int extra (커스텀) 또는 String extra (서버 payload) 모두 처리
        val settingId = intent.getIntExtra(FXiMessagingService.EXTRA_SETTING_ID, -1)
            .takeIf { it != -1 }
            ?.toString()
            ?: intent.getStringExtra(FXiMessagingService.EXTRA_SETTING_ID)
            ?: intent.getStringExtra("setting_id")

        val route = AlertPushRouting.route(type, settingId) ?: return null
        AlertFamilyRefresherRegistry.deliverTap(
            route.event, intent.getStringExtra(FXiMessagingService.EXTRA_IS_REPEAT),
            shouldStartAppOwnedServices(ReleaseAdmission.isOpen, BuildConfig.BENCHMARK_NO_DATA_MODE)
        ) { alertFamiliesProvider.get() }
        return route.event
    }

    private fun clearNotificationExtras(intent: Intent?) {
        // 커스텀 extras (FXiMessagingService)
        intent?.removeExtra(FXiMessagingService.EXTRA_NOTIFICATION_TYPE)
        intent?.removeExtra(FXiMessagingService.EXTRA_SETTING_ID)
        // 서버 FCM data payload 키
        intent?.removeExtra("type")
        intent?.removeExtra("setting_id")
        intent?.removeExtra(FXiMessagingService.EXTRA_IS_REPEAT)
    }
}
