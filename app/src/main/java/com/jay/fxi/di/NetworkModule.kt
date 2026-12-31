package com.jay.fxi.di

import com.jay.fxi.admission.DeletionGate
import com.jay.fxi.BuildConfig
import com.jay.fxi.admission.ReleaseAdmissionInterceptor
import com.jay.fxi.data.auth.AuthTokenProvider
import com.jay.fxi.data.entitlements.FreshPremiumRequests
import com.jay.fxi.data.remote.AuthSnapshotInterceptor
import com.jay.fxi.data.remote.AuthenticatedApiClient
import com.jay.fxi.data.remote.AuthenticatedApiService
import com.jay.fxi.data.remote.AuthenticatedTransport
import com.jay.fxi.data.remote.ClientMetadataInterceptor
import com.jay.fxi.data.remote.FXiApiService
import com.jay.fxi.data.remote.MutationOneShotInterceptor
import com.jay.fxi.data.remote.TopicFrameDecoder
import com.jay.fxi.data.remote.TopicUseNetworkInterceptor
import com.jakewharton.retrofit2.converter.kotlinx.serialization.asConverterFactory
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import kotlinx.serialization.json.Json
import okhttp3.Authenticator
import okhttp3.Call
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.logging.HttpLoggingInterceptor
import retrofit2.Retrofit
import java.util.concurrent.TimeUnit
import javax.inject.Singleton

internal class DeletionAdmissionCallFactory(val delegate: OkHttpClient) : Call.Factory {
    override fun newCall(request: Request): Call {
        // S10-6: the account deletion's own DELETE carries a gate-issued send right instead, consumed once at the last
        // network interceptor; it is the one request that must pass while the deletion holds or locks the gate.
        if (request.tag(com.jay.fxi.data.remote.AuthRequestTag::class.java)?.deletion != null) return delegate.newCall(request)
        val permit = DeletionGate.ticket()
        return delegate.newCall(request.newBuilder().tag(DeletionGate.Permit::class.java, permit).build())
    }
}

@Module
@InstallIn(SingletonComponent::class)
object NetworkModule {

    @Provides
    @Singleton
    @WireJson
    fun provideWireJson(): Json = Json {
        ignoreUnknownKeys = true
        coerceInputValues = false
        isLenient = false
        explicitNulls = true
    }

    /**
     * The topic frame decoder's first production binding — until now it existed only in tests.
     *
     * Bound to [WireJson] rather than a literal of its own: the socket and the REST twin decode the
     * same DTOs, and two `Json` instances would be two leniency policies that drift apart.
     */
    @Provides
    @Singleton
    fun provideTopicFrameDecoder(@WireJson json: Json): TopicFrameDecoder = TopicFrameDecoder(json)

    @Provides
    @Singleton
    @StorageJson
    fun provideStorageJson(): Json = Json {
        ignoreUnknownKeys = true
        coerceInputValues = true
        isLenient = true
        explicitNulls = true
    }

    @Provides
    @Singleton
    @PublicRest
    internal fun providePublicOkHttpClient(): OkHttpClient = commonRestClientBuilder()
        .addNetworkInterceptor { chain ->
            val gate = DeletionGate.process
            if (gate == null) return@addNetworkInterceptor chain.proceed(chain.request())
            val permit = chain.request().tag(DeletionGate.Permit::class.java)
                ?: throw java.io.IOException("Public request missing deletion admission")
            gate.enter(permit)
            try { chain.proceed(chain.request()) } finally { gate.finish() }
        }
        .build()

    @Provides
    @Singleton
    @ProtectedRest
    internal fun provideProtectedOkHttpClient(
        authSnapshotInterceptor: AuthSnapshotInterceptor,
        topicUseNetworkInterceptor: TopicUseNetworkInterceptor
    ): OkHttpClient = commonRestClientBuilder(
        beforeLogging = { addInterceptor(authSnapshotInterceptor) },
        afterLogging = {
            // Must remain the final application interceptor, closest to retry/follow-up.
            addInterceptor(MutationOneShotInterceptor())
        }
    )
        // Must remain the final network interceptor: it checks each exchange, follow-ups included, right before it is written.
        .addNetworkInterceptor(topicUseNetworkInterceptor)
        .retryOnConnectionFailure(false)
        .followRedirects(false)
        .followSslRedirects(false)
        .authenticator(Authenticator.NONE)
        .proxyAuthenticator(Authenticator.NONE)
        .build()

    @Provides
    @Singleton
    @PublicRest
    fun providePublicRetrofit(
        @PublicRest okHttpClient: OkHttpClient,
        @WireJson json: Json,
        endpoints: ServerEndpoints
    ): Retrofit = retrofit(okHttpClient, json, endpoints.restBaseUrl)

    @Provides
    @Singleton
    @ProtectedRest
    internal fun provideProtectedRetrofit(
        @ProtectedRest okHttpClient: OkHttpClient,
        @WireJson json: Json,
        endpoints: ServerEndpoints
    ): Retrofit = retrofit(okHttpClient, json, endpoints.restBaseUrl)

    @Provides
    @Singleton
    fun provideFXiApiService(@PublicRest retrofit: Retrofit): FXiApiService {
        return retrofit.create(FXiApiService::class.java)
    }

    @Provides
    @Singleton
    internal fun provideAuthenticatedApiClient(
        @ProtectedRest retrofit: Retrofit,
        tokenProvider: AuthTokenProvider,
        @WireJson wireJson: Json,
        freshPremium: FreshPremiumRequests
    ): AuthenticatedApiClient = AuthenticatedApiClient(
        service = retrofit.create(AuthenticatedApiService::class.java),
        transport = AuthenticatedTransport(tokenProvider, onForbidden = freshPremium::request),
        wireJson = wireJson
    )

    private fun commonRestClientBuilder(
        beforeLogging: OkHttpClient.Builder.() -> Unit = {},
        afterLogging: OkHttpClient.Builder.() -> Unit = {}
    ): OkHttpClient.Builder = OkHttpClient.Builder()
        // D24 must run before auth token lookup, metadata, DNS, or socket work.
        .addInterceptor(ReleaseAdmissionInterceptor())
        .addInterceptor(ClientMetadataInterceptor()) // ADR-039 관측 헤더 (X-Client-*)
        .apply(beforeLogging)
        .apply {
            if (BuildConfig.DEBUG) {
                addInterceptor(
                    HttpLoggingInterceptor().apply {
                        level = HttpLoggingInterceptor.Level.BODY
                        redactHeader("Authorization")
                    }
                )
            }
        }
        .apply(afterLogging)
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .writeTimeout(15, TimeUnit.SECONDS)

    private fun retrofit(okHttpClient: OkHttpClient, json: Json, baseUrl: String): Retrofit {
        val contentType = "application/json".toMediaType()
        return Retrofit.Builder()
            .baseUrl(baseUrl)
            .callFactory(DeletionAdmissionCallFactory(okHttpClient))
            .addConverterFactory(json.asConverterFactory(contentType))
            .build()
    }
}
