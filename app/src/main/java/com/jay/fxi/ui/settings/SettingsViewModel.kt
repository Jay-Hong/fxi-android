package com.jay.fxi.ui.settings

import androidx.lifecycle.ViewModel
import com.jay.fxi.admission.ReleaseAdmission
import com.jay.fxi.data.auth.AuthIdentityFence
import com.jay.fxi.data.auth.AuthTokenProvider
import com.jay.fxi.data.entitlements.AccountDeletionCoordinator
import dagger.hilt.android.lifecycle.HiltViewModel
import java.util.Optional
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Settings' only deletion entry (contract r2, amendment r8): both the free and the paid settings hand the owner they were
 * opened for to the process coordinator. Progress, reauthentication, retry and local cleanup belong to the lock screen, the
 * SDK adapter, the finalizer and the settlement owner; nothing here runs them.
 */
@HiltViewModel
class SettingsViewModel @Inject internal constructor(
    /** Present in the release build types and the journey build; absent elsewhere, where settings show no deletion row. */
    private val deletionCoordinator: Optional<AccountDeletionCoordinator>,
    private val authTokenProvider: AuthTokenProvider
) : ViewModel() {
    private val _errorMessage = MutableStateFlow<String?>(null)
    val errorMessage: StateFlow<String?> = _errorMessage.asStateFlow()

    fun clearError() {
        _errorMessage.value = null
    }

    /** Whether settings show account deletion at all; without the coordinator the row and its divider are not there. */
    val hasDeletionCoordinator: Boolean get() = deletionCoordinator.isPresent

    /**
     * The second confirmation, for the owner the settings were opened for. Returns whether the coordinator took (or joined)
     * the attempt; false means no effect.
     */
    fun startCoordinatedDeletion(expectedOwner: AuthIdentityFence): Boolean {
        val coordinator = deletionCoordinator.orElse(null) ?: return false
        if (!ReleaseAdmission.isOpen) return false
        // The coordinator checks the owner again inside its own section; this read starts no effect.
        if (authTokenProvider.currentIdentityFence() != expectedOwner) return false
        if (coordinator.start(expectedOwner)) return true
        _errorMessage.value = "계정 삭제를 시작할 수 없습니다. 잠시 후 다시 시도해주세요"
        return false
    }
}
