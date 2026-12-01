package com.jay.fxi.data.auth

import android.app.Activity
import androidx.credentials.CredentialManager
import androidx.credentials.CustomCredential
import androidx.credentials.GetCredentialRequest
import com.google.android.libraries.identity.googleid.GetGoogleIdOption
import com.google.android.libraries.identity.googleid.GoogleIdTokenCredential
import com.google.firebase.FirebaseNetworkException
import com.google.firebase.auth.AuthCredential
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.FirebaseAuthInvalidUserException
import com.google.firebase.auth.FirebaseAuthRecentLoginRequiredException
import com.google.firebase.auth.FirebaseUser
import com.google.firebase.auth.GoogleAuthProvider
import com.google.firebase.auth.OAuthProvider
import com.jay.fxi.R
import com.jay.fxi.util.await
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.suspendCancellableCoroutine

/** The SDK result of one account deletion call, as the S10-6 table distinguishes them. */
internal enum class SdkOutcome { DELETED, USER_NOT_FOUND, RECENT_LOGIN, TOKEN_EXPIRED, DISABLED, NETWORK, OTHER }

/** Firebase's restored user, once it has reported restoration. */
internal sealed interface RestoredUser {
    data object None : RestoredUser
    data class Present(val uid: String) : RestoredUser
}

internal enum class RecoveryProvider { GOOGLE, APPLE }

/** The screen hosting a reauthentication or sign-in UI: an Activity in production; absent, the UI cannot be shown. */
internal class DeletionUiHost(val activity: Activity?)

/** A recovery sign-in's result; only [Owner] may be adopted by the deletion. */
internal sealed interface RecoverySignIn {
    data class Owner(val uid: String) : RecoverySignIn
    data class Other(val uid: String) : RecoverySignIn
    data object Cancelled : RecoverySignIn
    data object Failed : RecoverySignIn
}

/**
 * The account deletion's Firebase boundary (S10-6). Every call is made by the deletion coordinator inside its own auth
 * transition; none of them consults or changes access, push or RevenueCat. The journey build replaces this port.
 */
internal interface DeletionAuthPort {
    /** Suspends until Firebase reports its restored user. */
    suspend fun restored(): RestoredUser

    /** Deletes the current user when it is [ownerUid]; any other current user is not touched ([SdkOutcome.OTHER]). */
    suspend fun deleteCurrent(ownerUid: String): SdkOutcome

    /** Reauthenticates the current user when it is [ownerUid]. True only on the provider's success. */
    suspend fun reauthenticate(host: DeletionUiHost, ownerUid: String): Boolean

    /**
     * Signs in with [provider] to recover [ownerUid] when no user, or another account, is current; another account is
     * reported, never adopted, and never deleted or signed out by the deletion. The screen offers both providers.
     */
    suspend fun signIn(host: DeletionUiHost, ownerUid: String, provider: RecoveryProvider): RecoverySignIn

    /**
     * After Firebase reports its restored user: signs out the current user when it is [ownerUid]; true when it was signed
     * out or the restored user is someone else or nobody. The finalizer calls it inside the deletion's auth lease.
     */
    suspend fun signOut(ownerUid: String): Boolean
}

internal fun classifyDeletionFailure(failure: Exception): SdkOutcome = when (failure) {
    // A subclass of FirebaseAuthInvalidUserException: it must be classified first.
    is FirebaseAuthRecentLoginRequiredException -> SdkOutcome.RECENT_LOGIN
    is FirebaseAuthInvalidUserException -> when (failure.errorCode) {
        "ERROR_USER_NOT_FOUND" -> SdkOutcome.USER_NOT_FOUND
        "ERROR_USER_DISABLED" -> SdkOutcome.DISABLED
        "ERROR_USER_TOKEN_EXPIRED" -> SdkOutcome.TOKEN_EXPIRED
        else -> SdkOutcome.OTHER
    }
    is FirebaseNetworkException -> SdkOutcome.NETWORK
    else -> SdkOutcome.OTHER
}

internal class FirebaseDeletionAdapter(private val auth: FirebaseAuth) : DeletionAuthPort {
    override suspend fun restored(): RestoredUser = suspendCancellableCoroutine { continuation ->
        // Firebase calls a newly added listener once with the restored state.
        val listener = object : FirebaseAuth.AuthStateListener {
            override fun onAuthStateChanged(firebase: FirebaseAuth) {
                firebase.removeAuthStateListener(this)
                val uid = firebase.currentUser?.uid
                if (continuation.isActive) continuation.resumeWith(Result.success(
                    if (uid == null) RestoredUser.None else RestoredUser.Present(uid)))
            }
        }
        auth.addAuthStateListener(listener)
        continuation.invokeOnCancellation { auth.removeAuthStateListener(listener) }
    }

    override suspend fun deleteCurrent(ownerUid: String): SdkOutcome {
        val user = auth.currentUser?.takeIf { it.uid == ownerUid } ?: return SdkOutcome.OTHER
        return try {
            user.delete().await()
            SdkOutcome.DELETED
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            classifyDeletionFailure(failure)
        }
    }

    override suspend fun reauthenticate(host: DeletionUiHost, ownerUid: String): Boolean {
        val activity = host.activity ?: return false
        val user = auth.currentUser?.takeIf { it.uid == ownerUid } ?: return false
        return try {
            when (providerOf(user)) {
                "apple.com" -> user.startActivityForReauthenticateWithProvider(activity, appleProvider()).await()
                else -> user.reauthenticate(googleCredential(activity) ?: return false).await()
            }
            auth.currentUser?.uid == ownerUid
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            false
        }
    }

    override suspend fun signIn(host: DeletionUiHost, ownerUid: String, provider: RecoveryProvider): RecoverySignIn {
        val activity = host.activity ?: return RecoverySignIn.Failed
        // Recovery is for a missing owner: no user, or another account the user chose before. The owner needs none.
        if (auth.currentUser?.uid == ownerUid) return RecoverySignIn.Owner(ownerUid)
        return try {
            val result = when (provider) {
                RecoveryProvider.APPLE -> auth.startActivityForSignInWithProvider(activity, appleProvider()).await()
                RecoveryProvider.GOOGLE -> auth.signInWithCredential(googleCredential(activity, chooseAccount = true)
                    ?: return RecoverySignIn.Cancelled).await()
            }
            val uid = result.user?.uid ?: return RecoverySignIn.Failed
            if (uid == ownerUid) RecoverySignIn.Owner(uid) else RecoverySignIn.Other(uid)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: androidx.credentials.exceptions.GetCredentialCancellationException) {
            RecoverySignIn.Cancelled
        } catch (_: Exception) {
            RecoverySignIn.Failed
        }
    }

    override suspend fun signOut(ownerUid: String): Boolean {
        // Absence counts only after Firebase has reported its restored user.
        if (restored() == RestoredUser.None) return true
        val current = auth.currentUser ?: return true
        if (current.uid != ownerUid) return true
        auth.signOut()
        return auth.currentUser == null
    }

    private fun providerOf(user: FirebaseUser): String? =
        user.providerData.firstOrNull { it.providerId != "firebase" }?.providerId

    private fun appleProvider() = OAuthProvider.newBuilder("apple.com").apply {
        scopes = listOf("email", "name")
        addCustomParameter("locale", Locale.getDefault().language)
    }.build()

    private suspend fun googleCredential(activity: Activity, chooseAccount: Boolean = false): AuthCredential? {
        val serverClientId = activity.getString(R.string.default_web_client_id)
        if (serverClientId.isBlank()) return null
        val option = GetGoogleIdOption.Builder()
            .setFilterByAuthorizedAccounts(!chooseAccount)
            .setServerClientId(serverClientId)
            .setAutoSelectEnabled(!chooseAccount)
            .build()
        val result = CredentialManager.create(activity)
            .getCredential(activity, GetCredentialRequest.Builder().addCredentialOption(option).build())
        val credential = result.credential
        if (credential !is CustomCredential || credential.type != GoogleIdTokenCredential.TYPE_GOOGLE_ID_TOKEN_CREDENTIAL) {
            return null
        }
        return GoogleAuthProvider.getCredential(GoogleIdTokenCredential.createFrom(credential.data).idToken, null)
    }
}
