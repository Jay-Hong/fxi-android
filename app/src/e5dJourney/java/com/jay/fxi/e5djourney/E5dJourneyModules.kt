package com.jay.fxi.e5djourney

import android.content.Context
import android.os.Handler
import android.os.Looper
import com.jay.fxi.data.auth.AuthFenceStream
import com.jay.fxi.data.auth.AuthTokenSource
import com.jay.fxi.data.auth.AuthUserObservation
import com.jay.fxi.data.entitlements.PremiumAccessCoordinator
import com.jay.fxi.data.local.DataStoreLastSelectedBankStore
import com.jay.fxi.di.GraphWallClock
import com.jay.fxi.di.ServerEndpoints
import com.jay.fxi.subscription.SubscriptionManager
import com.jay.fxi.time.AppClock
import com.jay.fxi.time.SystemAppClock
import dagger.Module
import dagger.Provides
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

/**
 * S7 E5d-J (`e5dj_design.claude.r3.md` §3.2, `e5dj_j2_plan.claude.r3.md` §2): the journey build type's bindings for the five
 * points every other build type takes from src/productionBindings — one identity behind the three auth bindings, the loopback
 * server's endpoints, and the wall clock the free scheduler also reads. Same component and scopes as the production modules.
 */
@Module
@InstallIn(SingletonComponent::class)
internal object E5dJourneyBindingsModule {

    @Provides
    @Singleton
    fun provideE5dJourneyIdentity(@ApplicationContext context: Context): E5dJourneyIdentity {
        val main = Handler(Looper.getMainLooper())
        // S10-6: a deletion run restores the persisted local session; every other run keeps the signed-in seed.
        val (deletionRun, restored) = S106Control.localSession(context)
        return if (!deletionRun) E5dJourneyIdentity({ main.post(it) })
        else E5dJourneyIdentity({ main.post(it) }, restored, S106Control.persister(context))
    }

    @Provides
    fun provideAuthUserObservation(identity: E5dJourneyIdentity): AuthUserObservation = identity

    @Provides
    @Singleton
    fun provideAuthTokenSource(identity: E5dJourneyIdentity): AuthTokenSource = identity

    @Provides
    @Singleton
    fun provideAuthFenceStream(identity: E5dJourneyIdentity): AuthFenceStream = identity

    /**
     * S10-7 (Sol pre r1 Q1): the app-owned sign-out ends on this identity, for the owner the hand-off started with only. A
     * refusal is a CancellationException, which the hand-off stops on.
     */
    @Provides
    fun provideAuthSdkSignOut(identity: E5dJourneyIdentity): com.jay.fxi.ui.auth.AuthSdkSignOut =
        com.jay.fxi.ui.auth.AuthSdkSignOut { expected ->
            if (!identity.signOutRetired(expected)) {
                throw kotlinx.coroutines.CancellationException("S10-7: the current session is not the one the retire left")
            }
        }

    @Provides
    @GraphWallClock
    fun provideGraphWallClock(): AppClock = SystemAppClock

    /** §4 ⑩: the mark lives in the journey's own store, so it outlives the process and `configure` clears it. */
    @Provides
    @Singleton
    fun provideE5dJourneySettlementHold(@ApplicationContext context: Context): E5dJourneySettlementHold =
        E5dJourneySettlementHold(
            marked = { S106Control.prefs(context).getBoolean(S106Control.HOLD_SETTLEMENT, false) },
            mark = { check(S106Control.prefs(context).edit().putBoolean(S106Control.HOLD_SETTLEMENT, true).commit()) },
            observe = E5dJourneyUpgrade::pass
        )

    @Provides
    fun provideSettlementPassHold(
        hold: E5dJourneySettlementHold
    ): com.jay.fxi.data.entitlements.purge.SettlementPassHold = hold
}

@Module
@InstallIn(SingletonComponent::class)
internal object E5dJourneyEndpointsModule {

    @Provides
    @Singleton
    fun provideE5dJourneyServer(@ApplicationContext context: Context): E5dJourneyServer =
        E5dJourneyServer(
            load = { name -> context.assets.open(name).use { it.readBytes() } },
            holdEntitlements = { request -> E5dJourneyUpgrade.awaitEntitlement(context, request) },
            holdLive = { what -> E5dJourneySeed.holdLive(context, what) },
            deferLive = { what, send -> E5dJourneySeed.deferLive(context, what, send) },
            cutEntitlements = { E5dJourneySeed.cut(context) }
        ).also { it.start() }

    @Provides
    fun provideServerEndpoints(server: E5dJourneyServer): ServerEndpoints = server.endpoints
}

/** What the control receiver reads from the very graph the production consumers use (R7): never a second instance. */
@EntryPoint
@InstallIn(SingletonComponent::class)
internal interface E5dJourneyEntryPoint {
    fun deletionAdmission(): com.jay.fxi.data.entitlements.DeletionAdmissionStore
    fun tokens(): com.jay.fxi.data.auth.AuthTokenProvider
    fun newsApi(): com.jay.fxi.data.remote.FXiApiService
    fun protectedApi(): com.jay.fxi.data.remote.AuthenticatedApiClient
    fun alertBus(): com.jay.fxi.service.AlertEventBus
    fun identity(): E5dJourneyIdentity
    fun server(): E5dJourneyServer
    fun authUserObservation(): AuthUserObservation
    fun authTokenSource(): AuthTokenSource
    fun authFenceStream(): AuthFenceStream
    fun serverEndpoints(): ServerEndpoints
    fun subscriptionManager(): SubscriptionManager
    fun premiumAccessCoordinator(): PremiumAccessCoordinator
    fun lastSelectedBankStore(): DataStoreLastSelectedBankStore
    fun settlementHold(): E5dJourneySettlementHold

    @GraphWallClock
    fun graphWallClock(): AppClock
}
