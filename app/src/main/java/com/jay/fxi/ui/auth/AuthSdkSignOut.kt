package com.jay.fxi.ui.auth

import com.jay.fxi.data.auth.AuthIdentityFence
import dagger.BindsOptionalOf
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent

/**
 * S10-7 (Sol pre r1 Q1): the last step of an app-owned sign-out, for the owner the hand-off started with. Bound only in the
 * journey build, whose identity is its own fixture; everywhere else nothing is bound and the step stays FirebaseAuth's
 * `signOut()`, as before.
 */
internal fun interface AuthSdkSignOut {
    /**
     * Signs [expectedOwner] out, but only while the current session is the one [expectedOwner]'s successful retire left;
     * otherwise throws a CancellationException, which the hand-off treats as a stop.
     */
    suspend fun signOut(expectedOwner: AuthIdentityFence)
}

@Module
@InstallIn(SingletonComponent::class)
internal abstract class AuthSdkSignOutModule {
    @BindsOptionalOf
    abstract fun optionalAuthSdkSignOut(): AuthSdkSignOut
}
