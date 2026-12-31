package com.jay.fxi.service

import android.content.Context
import android.util.Log
import com.google.firebase.messaging.FirebaseMessaging
import com.jay.fxi.admission.ReleaseAdmission
import com.jay.fxi.data.auth.AuthIdentityFence
import com.jay.fxi.data.entitlements.DeletionRecord
import com.jay.fxi.data.entitlements.ObligationState
import com.jay.fxi.data.entitlements.OwnedPremiumAccess
import com.jay.fxi.data.entitlements.PremiumAccessCoordinator
import com.jay.fxi.data.entitlements.confirmsPremiumFor
import com.jay.fxi.data.entitlements.purge.PurgeRequest
import com.jay.fxi.data.entitlements.purge.TargetOutcome
import com.jay.fxi.data.remote.AuthenticatedApiClient
import com.jay.fxi.util.await
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

@Singleton
class PushNotificationManager @Inject constructor(
    @ApplicationContext private val context: Context,
    private val apiService: AuthenticatedApiClient,
    private val premiumAccessCoordinator: PremiumAccessCoordinator,
    ledger: PushRegistrationLedger
) {
    /**
     * Whether the session we are about to register as may be registered.
     *
     * Asked next to the capture rather than handed in as a boolean. Callers used to decide for one
     * identity while this class captured another a moment later, so a grant belonging to A could
     * authorise a registration sent as B — the captured owner is the only identity the request can
     * actually go out under, so it is the only one worth asking about.
     */
    private fun mayRegister(owner: AuthIdentityFence?): Boolean = pushRegistrationAllowed(
        owner, premiumAccessCoordinator.state.value, shouldRegisterForPush,
        capabilityGranted = readNotificationCapability(context) == NotificationCapability.GRANTED
    )
    private val storage = PushPrefsStorage(context)
    private val prefs get() = storage.prefs

    val shouldRegisterForPush: Boolean
        get() = ReleaseAdmission.isOpen && storage.capture() != null && prefs.getBoolean(PUSH_PREFS_INTENT, false)

    internal fun capturePushWriter(): Long? = storage.capture()

    internal suspend fun setPushRegistrationIntent(writer: Long?, owner: AuthIdentityFence?, value: Boolean) {
        if (!ReleaseAdmission.isOpen) return
        storage.write(writer) {
            if (captureOwnerOrNull() == owner) prefs.edit().putBoolean(PUSH_PREFS_INTENT, value).commit()
        }
    }

    internal suspend fun purgePushPreferences(request: PurgeRequest): TargetOutcome = storage.purge(request)

    internal suspend fun reopenPushPreferenceWriters() = storage.reopen()

    /** P3i-6c D9a: the deletion terminal's registration obligation for [record]. */
    internal suspend fun settleDeleted(record: DeletionRecord): ObligationState =
        coordinator.settleDeleted(record, storage::readClosedForTerminal)

    /** Registration and sign-out teardown, serialised over the ledger. */
    private val coordinator = PushRegistrationCoordinator(
        ledger = ledger,
        server = ApiPushDeviceServer(apiService),
        currentFence = ::captureOwnerOrNull,
        eligible = { mayRegister(it) },
        deviceToken = ::currentDeviceToken,
        clearLegacyLocalState = {},
        accessStands = premiumAccessCoordinator::userAccessStands
    )

    private val retry = PushRegistrationRetry(
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
        floorMillis = coordinator::floorMillis,
        confirmPremium = { owner ->
            premiumAccessCoordinator.askPremiumAfresh(owner).confirmed.also { if (it) coordinator.premiumConfirmed(owner) }
        },
        confirmations = premiumAccessCoordinator.premiumConfirmations,
        reportFailure = { Log.w(TAG, "registration retry failed") }
    )

    /** What an evaluation is about: the same again leaves the tries already pending to go on. */
    private fun observed(owner: AuthIdentityFence?): Any =
        listOf(owner, readNotificationCapability(context), premiumAccessCoordinator.state.value)

    private fun reconciler(writer: Long?, capturedOwner: AuthIdentityFence?) = PushIntentReconciler(
        capability = { readNotificationCapability(context) },
        currentOwner = ::captureOwnerOrNull,
        premium = { premiumAccessCoordinator.state.value },
        held = { coordinator.isHeld },
        readIntent = { shouldRegisterForPush },
        writeIntent = { setPushRegistrationIntent(writer, capturedOwner, it) },
        register = { owner, token -> coordinator.register(owner, knownToken = token) }
    )

    /** FCM callbacks can be handled out of order. Even the first try asks for the current token. */
    suspend fun onNewToken() {
        if (!ReleaseAdmission.isOpen) return
        coordinator.tokenAnnounced()
        val owner = captureOwnerOrNull() ?: return
        val outcome = retry.evaluate(owner, observed(owner), renewed = true) {
            reconciler(capturePushWriter(), owner).reconcile(owner)
        }
        Log.d(TAG, "Registration on token rotation: $outcome")
    }

    /**
     * 3중 가드 확인 후 서버 등록
     */
    suspend fun registerIfNeeded() {
        if (!ReleaseAdmission.isOpen) return
        val owner = captureOwnerOrNull() ?: return
        registerIfNeeded(owner)
    }

    suspend fun registerIfNeeded(owner: AuthIdentityFence) {
        if (!ReleaseAdmission.isOpen) return
        val outcome = retry.evaluate(owner, observed(owner)) { coordinator.register(owner) }
        Log.d(TAG, "Registration: $outcome")
    }

    /**
     * 서버에서 기기 등록 해제 (로그아웃 시). [owner] 는 로그아웃을 시작한 세션이다.
     *
     * coordinator 가 첫 suspension 전에 등록 입장을 닫으므로 여기서 다른 문맥으로 옮기지 않는다.
     */
    suspend fun unregisterDeviceFromServer(owner: AuthIdentityFence) {
        if (!ReleaseAdmission.isOpen) return
        val writer = capturePushWriter()
        coordinator.unregister(owner) {
            withContext(NonCancellable) { clearLocalRegistrationState(writer, owner) }
        }
    }

    /**
     * Clears app-owned registration state without issuing an authenticated server mutation.
     *
     * `fcm_token` is no longer written; removing it still clears the value earlier builds left.
     */
    internal suspend fun clearLocalRegistrationState(writer: Long?, owner: AuthIdentityFence) {
        storage.write(writer) {
            val live = captureOwnerOrNull()
            if (live == null || live == owner) {
                prefs.edit().remove(PUSH_PREFS_TOKEN).putBoolean(PUSH_PREFS_INTENT, false).commit()
            }
        }
    }

    private fun captureOwnerOrNull(): AuthIdentityFence? = try {
        apiService.captureIdentityFence()
    } catch (_: IOException) {
        null
    }

    /**
     * This install's current FCM token, or null when it cannot be had. Never a cached one: a cache
     * restored from another device's backup would register — and later delete — that device's token.
     * Cancellation is checked before asking: cancelling the await does not withdraw a request made.
     */
    private suspend fun currentDeviceToken(): String? = try {
        currentCoroutineContext().ensureActive()
        FirebaseMessaging.getInstance().token.await().takeUnless { it.isNullOrBlank() }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (e: Exception) {
        Log.w(TAG, "FCM token unavailable: ${e.message}")
        null
    }

    /** Reconstitutes the current session's intent before evaluating its registration. */
    suspend fun rehydratePushTokenIfNeeded() {
        reconcileRegistration(captureOwnerOrNull())
    }

    suspend fun reconcileRegistration(owner: AuthIdentityFence?) {
        if (!ReleaseAdmission.isOpen) return
        val outcome = retry.evaluate(owner, observed(owner)) { reconciler(capturePushWriter(), owner).reconcile(owner) }
        Log.d(TAG, "Registration on reconcile: $outcome")
    }

    companion object {
        private const val TAG = "PushNotification"
    }
}

/**
 * The push-registration gate shared by fresh admission checks for the captured session.
 * The local intent, current OS capability and that session's server premium must all agree.
 */
internal fun pushRegistrationAllowed(
    owner: AuthIdentityFence?,
    access: OwnedPremiumAccess,
    shouldRegisterForPush: Boolean,
    capabilityGranted: Boolean
): Boolean = shouldRegisterForPush && capabilityGranted && access.confirmsPremiumFor(owner)
