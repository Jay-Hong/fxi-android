package com.jay.fxi.ui.auth

import android.app.Activity
import androidx.credentials.CredentialManager
import androidx.credentials.GetCredentialRequest
import androidx.credentials.exceptions.GetCredentialCancellationException
import androidx.credentials.exceptions.GetCredentialException
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.google.android.libraries.identity.googleid.GetGoogleIdOption
import com.google.android.libraries.identity.googleid.GoogleIdTokenCredential
import com.google.android.libraries.identity.googleid.GoogleIdTokenParsingException
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.GoogleAuthProvider
import com.google.firebase.auth.OAuthProvider
import com.jay.fxi.BuildConfig
import com.jay.fxi.R
import com.jay.fxi.data.auth.AuthIdentityFence
import com.jay.fxi.data.auth.AuthTokenProvider
import com.jay.fxi.data.auth.AuthTransitionCoordinator
import com.jay.fxi.data.auth.AuthUserObservation
import com.jay.fxi.data.entitlements.AuthAccessBinder
import com.jay.fxi.data.entitlements.PremiumAccessCoordinator
import com.jay.fxi.data.entitlements.SignOutStart
import com.jay.fxi.data.entitlements.SignOutTicket
import com.jay.fxi.domain.model.AuthProvider
import com.jay.fxi.domain.model.AuthState
import com.jay.fxi.domain.model.UserInfo
import com.jay.fxi.service.PushNotificationManager
import com.jay.fxi.subscription.SubscriptionManager
import com.jay.fxi.util.await
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Locale
import javax.inject.Inject

@HiltViewModel
class AuthViewModel @Inject internal constructor(
    private val auth: FirebaseAuth,
    private val users: AuthUserObservation,
    private val authTokenProvider: AuthTokenProvider,
    private val authTransitionCoordinator: AuthTransitionCoordinator,
    private val subscriptionManager: SubscriptionManager,
    private val pushNotificationManager: PushNotificationManager,
    private val authAccessBinder: AuthAccessBinder,
    private val premiumAccessCoordinator: PremiumAccessCoordinator,
    /** S10-7: present only in the journey build; empty, the sign-out ends with FirebaseAuth as before. */
    private val sdkSignOut: java.util.Optional<AuthSdkSignOut>
) : ViewModel() {

    private val _authState = MutableStateFlow<AuthState>(AuthState.Unknown)
    val authState: StateFlow<AuthState> = _authState.asStateFlow()

    private val _isLoading = MutableStateFlow(false)
    val isLoading: StateFlow<Boolean> = _isLoading.asStateFlow()

    private val _errorMessage = MutableStateFlow<String?>(null)
    val errorMessage: StateFlow<String?> = _errorMessage.asStateFlow()

    // S5-4 slice 3: the user comes from the observation port; sign-in and sign-out below stay on FirebaseAuth.
    private val onUserChanged: () -> Unit = {
        viewModelScope.launch {
            val user = users.currentUser()
            if (user != null) {
                if (BuildConfig.REVENUECAT_API_KEY.isNotBlank()) {
                    // As before, the screen does not wait for RevenueCat. The login is bound to the gate permit, the uid
                    // and the session now, and is skipped while a deletion locks the gate (S10-6 design record §RC 2-3).
                    subscriptionManager.startRevenueCatSession(user.uid)
                } else {
                    subscriptionManager.onAuthCompleted()
                }

                val profile = user.readProfile()
                val provider = when (profile.providerId) {
                    "apple.com" -> AuthProvider.APPLE
                    else -> AuthProvider.GOOGLE
                }

                _authState.value = AuthState.SignedIn(
                    UserInfo(
                        uid = profile.uid,
                        email = profile.email,
                        displayName = profile.displayName,
                        photoUrl = profile.photoUrl,
                        provider = provider
                    )
                )
            } else {
                subscriptionManager.onAuthSignedOut()
                // Bound to this sign-out and its gate permit: a sign-in after it is never logged out (§RC 3).
                subscriptionManager.endRevenueCatSession()
                _authState.value = AuthState.SignedOut
            }
        }
    }

    // S10-6: the Empty revision the registration below starts under. RevenueCat work is skipped while a deletion holds or
    // locks the gate; any later Empty revision — even when the held state between was never delivered — re-runs the
    // observation, so the current user's session and login start again under that revision's permit.
    private val emptyWatch = EmptyRevisionWatch(com.jay.fxi.admission.DeletionGate.process?.state?.value
        ?.takeIf { it.destination == com.jay.fxi.admission.DeletionGate.Destination.Empty }?.revision)

    private val userRegistration: AutoCloseable = users.register(onUserChanged)

    private val reopened = viewModelScope.launch {
        com.jay.fxi.admission.DeletionGate.process?.state?.let { states ->
            observeReopenedSubscriptions(states, emptyWatch) { onUserChanged() }
        }
    }

    fun signInWithGoogle(activity: Activity) {
        viewModelScope.launch {
            _isLoading.value = true
            _errorMessage.value = null
            try {
                val serverClientId = activity.getString(R.string.default_web_client_id)
                if (serverClientId.isBlank()) {
                    _errorMessage.value = "Google 로그인 설정이 필요합니다"
                    return@launch
                }

                val googleIdOption = GetGoogleIdOption.Builder()
                    .setFilterByAuthorizedAccounts(false)
                    .setServerClientId(serverClientId)
                    .setAutoSelectEnabled(true)
                    .build()

                val request = GetCredentialRequest.Builder()
                    .addCredentialOption(googleIdOption)
                    .build()

                val credentialManager = CredentialManager.create(activity)
                val result = credentialManager.getCredential(activity, request)
                val credential = result.credential

                if (credential is androidx.credentials.CustomCredential &&
                    credential.type == GoogleIdTokenCredential.TYPE_GOOGLE_ID_TOKEN_CREDENTIAL
                ) {
                    val googleIdTokenCredential =
                        GoogleIdTokenCredential.createFrom(credential.data)
                    val firebaseCredential = GoogleAuthProvider.getCredential(
                        googleIdTokenCredential.idToken,
                        null
                    )
                    authTransitionCoordinator.withTrackedTransition {
                        auth.signInWithCredential(firebaseCredential).await()
                    }
                } else {
                    _errorMessage.value = "지원하지 않는 로그인 방식입니다"
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (e: Exception) {
                _errorMessage.value = mapAuthError(e)
            } finally {
                _isLoading.value = false
            }
        }
    }

    fun signInWithApple(activity: Activity) {
        viewModelScope.launch {
            _isLoading.value = true
            _errorMessage.value = null
            try {
                authTransitionCoordinator.withTrackedTransition {
                    val provider = OAuthProvider.newBuilder("apple.com")
                    provider.scopes = listOf("email", "name")
                    provider.addCustomParameter("locale", Locale.getDefault().language)

                    val pending = auth.pendingAuthResult
                    if (pending != null) {
                        pending.await()
                    } else {
                        auth.startActivityForSignInWithProvider(activity, provider.build()).await()
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (e: Exception) {
                _errorMessage.value = mapAuthError(e)
            } finally {
                _isLoading.value = false
            }
        }
    }

    fun clearError() {
        _errorMessage.value = null
    }

    fun signOut() {
        val owner = authTokenProvider.currentIdentityFence() ?: return
        launchSignOut(owner)
    }

    /**
     * S10-7: a sign-out bound to the owner the caller confirmed it for. Nothing happens unless that owner is the current one
     * here, and the whole hand-off then runs for it; it never reads the current owner again. The no-argument [signOut]
     * captures whoever is current, which another thread may already have replaced after the caller's own check.
     */
    fun signOut(expectedOwner: AuthIdentityFence) {
        val owner = ownerBoundSignOutOwner(expectedOwner, authTokenProvider.currentIdentityFence()) ?: return
        launchSignOut(owner)
    }

    private fun launchSignOut(owner: AuthIdentityFence) {
        viewModelScope.launch {
            handedOffSignOut(
                coordinator = authTransitionCoordinator,
                owner = owner,
                begin = authAccessBinder::beginSignOut,
                stopDriver = { ticket -> premiumAccessCoordinator.stopDriver(ticket) },
                unregister = pushNotificationManager::unregisterDeviceFromServer,
                invalidate = authTokenProvider::invalidateCurrentSession,
                // S10-7: the journey's fixture signs out the owner this hand-off started with, and no one else.
                signOut = {
                    val sdk = sdkSignOut.orElse(null)
                    if (sdk != null) sdk.signOut(owner) else auth.signOut()
                }
            )
        }
    }

    override fun onCleared() {
        userRegistration.close()
        super.onCleared()
    }

    private fun mapAuthError(error: Exception): String? {
        return when (error) {
            is GetCredentialCancellationException -> null
            is GetCredentialException -> "로그인에 실패했습니다. 다시 시도해주세요"
            is GoogleIdTokenParsingException -> "Google 토큰 파싱에 실패했습니다"
            else -> "로그인 중 문제가 발생했습니다"
        }
    }
}

/**
 * S10-7: the owner an owner-bound sign-out runs for — [expected] when it is the [current] one, otherwise none. Never
 * [current] itself: a caller that confirmed for A must not sign out a B that replaced A after its check.
 */
internal fun ownerBoundSignOutOwner(expected: AuthIdentityFence, current: AuthIdentityFence?): AuthIdentityFence? =
    expected.takeIf { it == current }

/** How long sign-out waits to unregister this device, credential acquisition included, before going on. */
internal const val UNREGISTER_DEADLINE_MILLIS = 10_000L

/**
 * Runs sign-out in the coordinator's process scope once handed off, independently of caller
 * cancellation. The transition keeps the lease until it terminates.
 *
 * [begin] opens the sign-out attempt; only an armed one runs the authentication side effects, and
 * only for this driver. A driver that stops before the Firebase sign-out returns hands the attempt to
 * recovery through [stopDriver]. One whose sign-out returns does nothing more: the end that sign-out
 * produces finishes the attempt, and if it cannot, the binder's automatic recovery takes the attempt.
 */
internal suspend fun handedOffSignOut(
    coordinator: AuthTransitionCoordinator,
    owner: AuthIdentityFence,
    begin: suspend (AuthIdentityFence) -> SignOutStart,
    stopDriver: suspend (SignOutTicket) -> Unit,
    unregister: suspend (AuthIdentityFence) -> Unit,
    invalidate: (AuthIdentityFence) -> Boolean,
    signOut: suspend () -> Unit,
    unregisterDeadlineMillis: Long = UNREGISTER_DEADLINE_MILLIS,
    deletionGate: com.jay.fxi.admission.DeletionGate? = com.jay.fxi.admission.DeletionGate.process
) = try {
    signOutAdmitted(coordinator, owner, begin, stopDriver, unregister, invalidate, signOut, unregisterDeadlineMillis,
        deletionGate)
} catch (_: com.jay.fxi.admission.DeletionGate.Refused) {
    // A closed deletion gate refuses the app-owned sign-out before any identity effect: nothing ran, nothing to stop.
}

private suspend fun signOutAdmitted(
    coordinator: AuthTransitionCoordinator,
    owner: AuthIdentityFence,
    begin: suspend (AuthIdentityFence) -> SignOutStart,
    stopDriver: suspend (SignOutTicket) -> Unit,
    unregister: suspend (AuthIdentityFence) -> Unit,
    invalidate: (AuthIdentityFence) -> Boolean,
    signOut: suspend () -> Unit,
    unregisterDeadlineMillis: Long,
    deletionGate: com.jay.fxi.admission.DeletionGate?
) {
    coordinator.withHandedOffTransition {
        currentCoroutineContext().ensureActive()
        // S10-6 carry-over: the sign-out's identity invalidation is bound to the admission it started under, so a deletion
        // hold that arrives while the unregister waits (and outlasts its deadline) refuses the invalidation and the sign-out.
        val permit = currentCoroutineContext()[com.jay.fxi.admission.DeletionGate.Permit] ?: deletionGate?.capture()
        if (deletionGate != null && permit == null) return@withHandedOffTransition
        // The binder serves a queued preparation even after its caller is cancelled, so the answer is
        // awaited through cancellation: an Armed ticket nobody holds could never be stopped. Work
        // cancelled by the time it arrives only stops the driver.
        val armed = withContext(NonCancellable) { begin(owner) } as? SignOutStart.Armed
            ?: return@withHandedOffTransition
        if (!currentCoroutineContext().isActive) {
            withContext(NonCancellable) { stopDriver(armed.ticket) }
            return@withHandedOffTransition
        }
        val signedOut = try {
            ownerBoundSignOut(
                owner = owner,
                // Only running out of time lets the sign-out go on without the unregister.
                unregister = { captured ->
                    withTimeoutOrNull(unregisterDeadlineMillis) {
                        withContext(permit ?: kotlin.coroutines.EmptyCoroutineContext) { unregister(captured) }
                    }
                },
                invalidate = { captured ->
                    if (permit == null) invalidate(captured)
                    else permit.gate.use(permit) { invalidate(captured) } == true
                },
                signOut = signOut
            )
        } catch (failure: Exception) {
            // Stopped part way, the Firebase sign-out included: what it did is recovery's to find out.
            withContext(NonCancellable) { stopDriver(armed.ticket) }
            // A CancellationException — the identity changed under the unregister, or this work was
            // cancelled — only stops the driver; cancelled work still completes as cancelled.
            if (failure !is CancellationException) throw failure
            return@withHandedOffTransition
        }
        if (!signedOut) {
            withContext(NonCancellable) { stopDriver(armed.ticket) }
        }
    }
}

/**
 * Orders the destructive sign-out boundary and treats generation invalidation as a CAS. True once
 * the Firebase sign-out has returned; false when the CAS found the session already moved.
 */
internal suspend fun ownerBoundSignOut(
    owner: AuthIdentityFence,
    unregister: suspend (AuthIdentityFence) -> Unit,
    invalidate: (AuthIdentityFence) -> Boolean,
    signOut: suspend () -> Unit
): Boolean {
    unregister(owner)
    if (!invalidate(owner)) return false
    signOut()
    return true
}

internal suspend fun observeReopenedSubscriptions(
    states: kotlinx.coroutines.flow.Flow<com.jay.fxi.admission.DeletionGate.State>,
    watch: EmptyRevisionWatch,
    onReopen: suspend () -> Unit
) {
    states.collect { state ->
        if (watch.reopened(state.destination, state.revision)) onReopen()
    }
}

/**
 * S10-6: whether a delivered gate state is an Empty revision the auth screen has not run under yet. A conflated state flow
 * may deliver `Empty(r1)` then `Empty(r3)` without the held state between, so the revision decides, not the transition.
 */
internal class EmptyRevisionWatch(private var last: Long?) {
    fun reopened(destination: com.jay.fxi.admission.DeletionGate.Destination, revision: Long): Boolean {
        if (destination != com.jay.fxi.admission.DeletionGate.Destination.Empty || revision == last) return false
        last = revision
        return true
    }
}
