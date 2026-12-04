package com.jay.fxi.ui.settings

import android.app.Activity
import android.util.Log
import androidx.credentials.CredentialManager
import androidx.credentials.GetCredentialRequest
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.google.android.libraries.identity.googleid.GetGoogleIdOption
import com.google.android.libraries.identity.googleid.GoogleIdTokenCredential
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.FirebaseAuthRecentLoginRequiredException
import com.google.firebase.auth.FirebaseUser
import com.google.firebase.auth.GoogleAuthProvider
import com.google.firebase.auth.OAuthProvider
import com.jay.fxi.BuildConfig
import com.jay.fxi.R
import com.jay.fxi.data.auth.AuthIdentityChangedException
import com.jay.fxi.data.auth.AuthIdentityFence
import com.jay.fxi.data.auth.AuthSnapshot
import com.jay.fxi.data.entitlements.DeletionAdmissionStore
import com.jay.fxi.data.local.CacheService
import com.jay.fxi.data.remote.AuthenticatedApiClient
import com.jay.fxi.data.remote.AuthenticatedHttpResponse
import com.jay.fxi.data.repository.DeletionAdmissionRevisions
import com.jay.fxi.service.PushNotificationManager
import com.jay.fxi.util.await
import dagger.hilt.android.lifecycle.HiltViewModel
import java.io.IOException
import java.util.Locale
import java.util.UUID
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

enum class DeletionStep {
    REAUTH, SERVER_DELETE, REVENUECAT_LOGOUT, FIREBASE_DELETE, LOCAL_CLEANUP
}

/**
 * Keeps account-delete response application in the same owner-bound call stack.
 *
 * S4 CUT-CC3: also publishes the deletion admission. Once the owner's snapshot is captured, the owner's UID is blocked
 * before the request leaves; that operation's 204 advances it to SERVER_DELETED, including a 204 the transport refused
 * because the session moved meanwhile. Every other outcome — another status, IO failure, timeout, cancellation — keeps the
 * request standing. Nothing here releases it: no unsent request is proven at this point. The owner check and the
 * application follow the publication, so a late answer records the server's deletion yet changes nothing on screen.
 */
internal class AccountDeletionServerStage(
    private val captureSnapshot: suspend (AuthIdentityFence) -> AuthSnapshot,
    private val deleteUser: suspend (AuthSnapshot) -> AuthenticatedHttpResponse<Unit>,
    private val requireCurrent: (AuthIdentityFence) -> Unit,
    private val deletions: DeletionAdmissionStore,
    private val newOperationId: () -> String = { UUID.randomUUID().toString() },
    /** Non-suspending, non-throwing notification immediately after each admission publication. */
    private val onPublished: () -> Unit = {}
) {
    constructor(api: AuthenticatedApiClient, deletions: DeletionAdmissionStore, onPublished: () -> Unit = {}) : this(
        captureSnapshot = { owner -> api.captureSnapshot(owner) },
        deleteUser = api::deleteUser,
        requireCurrent = api::requireCurrent,
        deletions = deletions,
        onPublished = onPublished
    )

    suspend fun <T> execute(
        owner: AuthIdentityFence,
        apply: (AuthenticatedHttpResponse<Unit>) -> T
    ): T {
        val snapshot = captureSnapshot(owner)
        val operation = newOperationId()
        deletions.begin(owner, operation)
        onPublished()
        val response = try {
            deleteUser(snapshot)
        } catch (changed: AuthIdentityChangedException) {
            if (changed.statusCode == 204) {
                deletions.serverDeleted(operation)
                onPublished()
            }
            throw changed
        }
        if (response.statusCode == 204) {
            deletions.serverDeleted(operation)
            onPublished()
        }
        requireCurrent(owner)
        return apply(response)
    }
}

@HiltViewModel
class SettingsViewModel @Inject internal constructor(
    private val auth: FirebaseAuth,
    private val apiService: AuthenticatedApiClient,
    private val cacheService: CacheService,
    private val pushNotificationManager: PushNotificationManager,
    /** S10-6: present only in the journey build. When present it is the only deletion path; there is no fallback to the one below. */
    private val deletionCoordinator: java.util.Optional<com.jay.fxi.data.entitlements.AccountDeletionCoordinator>,
    private val revenueCat: com.jay.fxi.subscription.RevenueCatIdentity,
    private val authTokenProvider: com.jay.fxi.data.auth.AuthTokenProvider,
    revisions: DeletionAdmissionRevisions,
    deletions: DeletionAdmissionStore
) : ViewModel() {
    private val accountDeletionServerStage = AccountDeletionServerStage(apiService, deletions, revisions::published)

    private val _isDeleting = MutableStateFlow(false)
    val isDeleting: StateFlow<Boolean> = _isDeleting.asStateFlow()

    private val _deletionStep = MutableStateFlow<DeletionStep?>(null)
    val deletionStep: StateFlow<DeletionStep?> = _deletionStep.asStateFlow()

    private val _errorMessage = MutableStateFlow<String?>(null)
    val errorMessage: StateFlow<String?> = _errorMessage.asStateFlow()

    // 서버 삭제 성공 후 Firebase 삭제 실패 시 재시도용
    private val _serverDeletedButFirebaseFailed = MutableStateFlow(false)
    val serverDeletedButFirebaseFailed: StateFlow<Boolean> = _serverDeletedButFirebaseFailed.asStateFlow()
    private var pendingFirebaseDeletionOwner: AuthIdentityFence? = null

    fun clearError() {
        _errorMessage.value = null
    }

    /**
     * S10-7: whether the free settings may show account deletion at all. Only a build with the coordinator bound has a
     * deletion path free settings may reach; without it the row, its divider and the retry are not there.
     */
    val hasDeletionCoordinator: Boolean get() = deletionCoordinator.isPresent

    /**
     * S10-7: the free settings' second confirmation, for the owner those settings were opened for. The only deletion entry the
     * free settings have: it never reaches the in-process path of [deleteAccount], with or without a coordinator. Returns
     * whether the coordinator took (or joined) the attempt; false means no effect.
     */
    fun startCoordinatedDeletion(expectedOwner: AuthIdentityFence): Boolean {
        val coordinator = deletionCoordinator.orElse(null) ?: return false
        if (!com.jay.fxi.admission.ReleaseAdmission.isOpen) return false
        // The coordinator checks the owner again inside its own section; this read starts no effect.
        if (authTokenProvider.currentIdentityFence() != expectedOwner) return false
        if (coordinator.start(expectedOwner)) return true
        _errorMessage.value = "계정 삭제를 시작할 수 없습니다. 잠시 후 다시 시도해주세요"
        return false
    }

    /**
     * 계정 삭제 5단계 플로우 (CLAUDE.md 순서)
     * Activity는 재인증에 필요 → ViewModel에 보관하지 않고 파라미터로 전달
     */
    fun deleteAccount(activity: Activity) {
        val coordinator = deletionCoordinator.orElse(null)
        if (coordinator != null) {
            // The second confirmation binds owner, operation and hold before any suspension; the lock screen takes over.
            // The fence read starts no effect, so a repeated tap reaches the coordinator's join of the same attempt.
            if (!com.jay.fxi.admission.ReleaseAdmission.isOpen) return
            val owner = authTokenProvider.currentIdentityFence() ?: run {
                _errorMessage.value = "로그인 상태가 아닙니다"
                return
            }
            if (!coordinator.start(owner)) _errorMessage.value = "계정 삭제를 시작할 수 없습니다. 잠시 후 다시 시도해주세요"
            return
        }
        val deletionIntent = captureDeletionIntentOrNull() ?: return
        val user = auth.currentUser ?: run {
            _errorMessage.value = "로그인 상태가 아닙니다"
            return
        }
        if (deletionIntent.uid != user.uid || !isCurrent(deletionIntent)) {
            _errorMessage.value = "로그인 계정이 변경되었습니다. 다시 시도해주세요"
            return
        }
        val pendingOwner = pendingFirebaseDeletionOwner
        if (pendingOwner != null && pendingOwner != deletionIntent) {
            _errorMessage.value = "이전 계정의 삭제 재시도가 남아 있습니다"
            return
        }

        val pushWriter = pushNotificationManager.capturePushWriter()
        viewModelScope.launch {
            apiService.requireCurrent(deletionIntent)
            _isDeleting.value = true
            _errorMessage.value = null
            if (pendingOwner == null) _serverDeletedButFirebaseFailed.value = false

            try {
                // 1. 재인증
                _deletionStep.value = DeletionStep.REAUTH
                val providerId = user.providerData.firstOrNull { it.providerId != "firebase" }?.providerId
                apiService.requireCurrent(deletionIntent)
                try {
                    when (providerId) {
                        "google.com" -> reauthenticateWithGoogle(activity, user)
                        "apple.com" -> reauthenticateWithApple(activity, user)
                    }
                    apiService.requireCurrent(deletionIntent)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (e: Exception) {
                    apiService.requireCurrent(deletionIntent)
                    Log.w(TAG, "Reauthentication skipped or failed: ${e.message}")
                    // 최근 로그인이면 재인증 불필요할 수 있음 — 계속 진행
                }

                // 2. 서버 삭제 (실패 시 즉시 중단)
                _deletionStep.value = DeletionStep.SERVER_DELETE
                val serverDeleted = accountDeletionServerStage.execute(deletionIntent) { response ->
                    if (!response.isSuccessful) {
                        val code = response.code()
                        _errorMessage.value = when (code) {
                            401 -> "인증이 만료되었습니다. 다시 시도해주세요"
                            503 -> "서버가 일시적으로 불안정합니다. 잠시 후 다시 시도해주세요"
                            else -> "서버 오류가 발생했습니다 ($code)"
                        }
                        false
                    } else {
                        pendingFirebaseDeletionOwner = deletionIntent
                        _serverDeletedButFirebaseFailed.value = true
                        true
                    }
                }
                if (!serverDeleted) return@launch

                // 3. RevenueCat 로그아웃 (best-effort)
                _deletionStep.value = DeletionStep.REVENUECAT_LOGOUT
                apiService.requireCurrent(deletionIntent)
                if (BuildConfig.REVENUECAT_API_KEY.isNotBlank()) {
                    // Not awaited, as before. Bound now to the gate permit and this deletion's owner: it logs RevenueCat out
                    // only while RC's actual user is that owner (S10-6 design record §RC 3).
                    val caller = com.jay.fxi.subscription.RevenueCatCaller.capture(deletionIntent) { isCurrent(deletionIntent) }
                    if (caller != null) viewModelScope.launch {
                        try {
                            if (!revenueCat.logOutIfOwner(deletionIntent.uid, caller)) Log.w(TAG, "RevenueCat logout failed")
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (e: Exception) {
                            Log.w(TAG, "RevenueCat logout failed", e)
                        }
                    }
                }

                // 4. Firebase 계정 삭제
                _deletionStep.value = DeletionStep.FIREBASE_DELETE
                apiService.requireCurrent(deletionIntent)
                try {
                    user.delete().await()
                    requireOwnerUnlessSignedOut(deletionIntent)
                } catch (e: FirebaseAuthRecentLoginRequiredException) {
                    // 재인증 후 재시도
                    try {
                        apiService.requireCurrent(deletionIntent)
                        when (providerId) {
                            "google.com" -> reauthenticateWithGoogle(activity, user)
                            "apple.com" -> reauthenticateWithApple(activity, user)
                        }
                        apiService.requireCurrent(deletionIntent)
                        user.delete().await()
                        requireOwnerUnlessSignedOut(deletionIntent)
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (retryError: Exception) {
                        requireOwnerUnlessSignedOut(deletionIntent)
                        _serverDeletedButFirebaseFailed.value = true
                        _errorMessage.value = "서버 데이터는 삭제되었으나 계정 삭제가 완료되지 않았습니다. 재인증 후 다시 시도해주세요."
                        return@launch
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (e: Exception) {
                    requireOwnerUnlessSignedOut(deletionIntent)
                    _serverDeletedButFirebaseFailed.value = true
                    _errorMessage.value = "서버 데이터는 삭제되었으나 계정 삭제가 완료되지 않았습니다. 재인증 후 다시 시도해주세요."
                    return@launch
                }

                // 5. 로컬 정리
                // 서버 디바이스 등록은 step 2(deleteUser)에서 이미 삭제됐다. 여기서 인증 DELETE를
                // 다시 보내면 늦은 A 정리가 B 등록을 지울 수 있으므로 로컬 상태만 먼저 비운다.
                _deletionStep.value = DeletionStep.LOCAL_CLEANUP
                requireOwnerUnlessSignedOut(deletionIntent)
                pendingFirebaseDeletionOwner = null
                _serverDeletedButFirebaseFailed.value = false
                pushNotificationManager.clearLocalRegistrationState(pushWriter, deletionIntent)
                cacheService.clearAllCache()

            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (e: Exception) {
                if (!isCurrentOrSignedOut(deletionIntent)) return@launch
                Log.e(TAG, "Account deletion failed", e)
                _errorMessage.value = "계정 삭제 중 오류가 발생했습니다"
            } finally {
                _isDeleting.value = false
                _deletionStep.value = null
            }
        }
    }

    /**
     * Firebase 삭제 재시도 (서버 삭제 성공 후 Firebase 실패 케이스)
     */
    fun retryFirebaseDelete(activity: Activity) {
        val deletionIntent = pendingFirebaseDeletionOwner ?: run {
            _errorMessage.value = "재시도할 계정 삭제가 없습니다"
            return
        }
        val user = auth.currentUser ?: run {
            _errorMessage.value = "삭제를 시작한 계정으로 다시 로그인해주세요"
            return
        }
        if (deletionIntent.uid != user.uid || !isCurrent(deletionIntent)) {
            _errorMessage.value = "삭제를 시작한 동일 로그인 세션에서만 재시도할 수 있습니다"
            return
        }
        val providerId = user.providerData.firstOrNull { it.providerId != "firebase" }?.providerId

        val pushWriter = pushNotificationManager.capturePushWriter()
        viewModelScope.launch {
            apiService.requireCurrent(deletionIntent)
            _isDeleting.value = true
            _errorMessage.value = null
            try {
                apiService.requireCurrent(deletionIntent)
                when (providerId) {
                    "google.com" -> reauthenticateWithGoogle(activity, user)
                    "apple.com" -> reauthenticateWithApple(activity, user)
                }
                apiService.requireCurrent(deletionIntent)
                user.delete().await()
                requireOwnerUnlessSignedOut(deletionIntent)
                pendingFirebaseDeletionOwner = null
                _serverDeletedButFirebaseFailed.value = false

                requireOwnerUnlessSignedOut(deletionIntent)
                pushNotificationManager.clearLocalRegistrationState(pushWriter, deletionIntent)
                cacheService.clearAllCache()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (e: Exception) {
                if (!isCurrentOrSignedOut(deletionIntent)) return@launch
                _errorMessage.value = "계정 삭제가 완료되지 않았습니다. 다시 시도해주세요."
            } finally {
                _isDeleting.value = false
            }
        }
    }

    private fun captureDeletionIntentOrNull(): AuthIdentityFence? = try {
        apiService.captureIdentityFence()
    } catch (_: IOException) {
        _errorMessage.value = "로그인 상태가 아닙니다"
        null
    }

    private fun isCurrent(owner: AuthIdentityFence): Boolean = try {
        apiService.requireCurrent(owner)
        true
    } catch (_: CancellationException) {
        false
    }

    private fun isCurrentOrSignedOut(owner: AuthIdentityFence): Boolean =
        auth.currentUser == null || isCurrent(owner)

    private fun requireOwnerUnlessSignedOut(owner: AuthIdentityFence) {
        if (auth.currentUser != null) apiService.requireCurrent(owner)
    }

    private suspend fun reauthenticateWithGoogle(
        activity: Activity,
        user: FirebaseUser
    ) {
        val serverClientId = activity.getString(R.string.default_web_client_id)
        if (serverClientId.isBlank()) {
            throw IllegalStateException("Google 로그인 설정이 필요합니다")
        }

        val googleIdOption = GetGoogleIdOption.Builder()
            .setFilterByAuthorizedAccounts(true)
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
            val googleIdTokenCredential = GoogleIdTokenCredential.createFrom(credential.data)
            val firebaseCredential = GoogleAuthProvider.getCredential(
                googleIdTokenCredential.idToken,
                null
            )
            user.reauthenticate(firebaseCredential).await()
        }
    }

    private suspend fun reauthenticateWithApple(
        activity: Activity,
        user: FirebaseUser
    ) {
        val provider = OAuthProvider.newBuilder("apple.com")
        provider.scopes = listOf("email", "name")
        provider.addCustomParameter("locale", Locale.getDefault().language)

        user.startActivityForReauthenticateWithProvider(activity, provider.build()).await()
    }

    companion object {
        private const val TAG = "Settings"
    }
}
