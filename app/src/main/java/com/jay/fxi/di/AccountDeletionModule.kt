package com.jay.fxi.di

import android.content.Context
import com.google.firebase.auth.FirebaseAuth
import com.jay.fxi.BuildConfig
import com.jay.fxi.FXiApplication
import com.jay.fxi.admission.ReleaseAdmission
import com.jay.fxi.data.auth.AuthTokenProvider
import com.jay.fxi.data.auth.AuthTransitionCoordinator
import com.jay.fxi.data.auth.DeletionAuthPort
import com.jay.fxi.data.auth.FirebaseDeletionAdapter
import com.jay.fxi.data.entitlements.AccountDeletionCoordinator
import com.jay.fxi.data.entitlements.AuthenticatedDeletionServer
import com.jay.fxi.data.entitlements.DeletionFinalizer
import com.jay.fxi.data.entitlements.DeletionOrdering
import com.jay.fxi.data.entitlements.DeletionRecordStore
import com.jay.fxi.data.entitlements.DeletionRetirementPort
import com.jay.fxi.data.entitlements.DeletionServerApi
import com.jay.fxi.data.entitlements.DeletionServerOrdering
import com.jay.fxi.data.entitlements.OwnedAuthTransitions
import com.jay.fxi.data.entitlements.TerminalObligations
import com.jay.fxi.data.remote.AuthenticatedApiClient
import com.jay.fxi.data.remote.ORDERED_DELETE_PATH
import dagger.BindsOptionalOf
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import java.util.Optional
import javax.inject.Inject
import javax.inject.Provider
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import retrofit2.Retrofit

/**
 * The fixture ports a local journey build substitutes. Bound only in that build's source set; the coordinator, its writer,
 * gate, transport and settlement owner stay the application's own.
 */
internal interface DeletionPortOverrides {
    val auth: DeletionAuthPort
    val ordering: DeletionServerOrdering
    fun server(real: DeletionServerApi): DeletionServerApi
    fun retirement(real: DeletionRetirementPort): DeletionRetirementPort
    fun obligations(real: TerminalObligations): TerminalObligations
}

@Module
@InstallIn(SingletonComponent::class)
internal abstract class DeletionPortBindings {
    @BindsOptionalOf
    abstract fun overrides(): DeletionPortOverrides
}

/**
 * Account deletion (contract r2 with amendment r8): one coordinator per process, shared by the free and the paid settings.
 *
 * Present in the release build types and, with its fixture ports, in the journey build. Absent when D24 is closed, in the
 * no-data benchmark and in every other build type (the S5 fixture included); an absent coordinator is decided before the
 * factory is touched, so nothing deletion-related is assembled there.
 */
@Module
@InstallIn(SingletonComponent::class)
internal object AccountDeletionModule {
    private val RELEASE_BUILD_TYPES = setOf("release", "ciMinified")

    @Provides
    @Singleton
    fun coordinator(
        factory: Provider<AccountDeletionFactory>,
        overrides: Optional<Provider<DeletionPortOverrides>>
    ): Optional<AccountDeletionCoordinator> {
        if (!ReleaseAdmission.isOpen || BuildConfig.BENCHMARK_NO_DATA_MODE) return Optional.empty()
        val journey = overrides.orElse(null)
        if (journey != null) return Optional.of(factory.get().create(journey.get()))
        if (BuildConfig.BUILD_TYPE !in RELEASE_BUILD_TYPES) return Optional.empty()
        return Optional.of(factory.get().create(null))
    }
}

/**
 * Assembles the coordinator on the application's own writer, process gate, auth fence, owned auth transitions and
 * authenticated transport. Production sends only to the ordered route (server SV-G): a 204 there is the server's commit of
 * the marker with the deletions, which orders every later write of that UID, so the evidence is `orderedServer`. A server
 * without SV-G answers 404 and an unready one 503; both keep the request standing.
 */
internal class AccountDeletionFactory @Inject constructor(
    @ApplicationContext private val context: Context,
    private val tokens: AuthTokenProvider,
    private val api: AuthenticatedApiClient,
    private val firebase: Provider<FirebaseAuth>,
    private val transitions: AuthTransitionCoordinator,
    @ProtectedRest private val retrofit: Retrofit,
    private val store: DeletionRecordStore,
    private val obligations: TerminalObligations,
    private val retirement: DeletionRetirementPort
) {
    fun create(overrides: DeletionPortOverrides?): AccountDeletionCoordinator {
        val gate = (context.applicationContext as FXiApplication).deletionGate
        val owned = object : OwnedAuthTransitions {
            override suspend fun <T> run(block: suspend () -> T): T = transitions.withOwnedTransition(block)
        }
        val real = AuthenticatedDeletionServer(api)
        val auth = overrides?.auth ?: FirebaseDeletionAdapter(firebase.get())
        val finalizer = DeletionFinalizer(store, gate, overrides?.obligations(obligations) ?: obligations, owned, auth)
        return AccountDeletionCoordinator(
            store, gate, tokens::currentIdentityFence, overrides?.server(real) ?: real, auth, owned,
            overrides?.ordering ?: ORDERED_SERVER, overrides?.retirement(retirement) ?: retirement, finalizer,
            requireNotNull(retrofit.baseUrl().resolve(ORDERED_DELETE_PATH)).toString(),
            CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        )
    }

    private companion object {
        val ORDERED_SERVER = DeletionServerOrdering { DeletionOrdering(orderedServer = true, priorMutationsSettled = false) }
    }
}
