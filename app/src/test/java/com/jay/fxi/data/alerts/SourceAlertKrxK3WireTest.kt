package com.jay.fxi.data.alerts

import com.jay.fxi.data.auth.AccessOrderSequence
import com.jay.fxi.data.auth.AuthIdentity
import com.jay.fxi.data.auth.AuthIdentityFence
import com.jay.fxi.data.auth.AuthTokenProvider
import com.jay.fxi.data.auth.AuthTokenSource
import com.jay.fxi.data.entitlements.AccessFence
import com.jay.fxi.data.entitlements.KrxContestSwitch
import com.jay.fxi.data.entitlements.OwnedPremiumAccess
import com.jay.fxi.data.entitlements.PremiumAccessState
import com.jay.fxi.data.entitlements.SnapshotTopicUseAuthority
import com.jay.fxi.data.entitlements.TopicAccessBlock
import com.jay.fxi.data.entitlements.TopicAccessFacts
import com.jay.fxi.data.entitlements.TopicAccessSnapshot
import com.jay.fxi.data.remote.AuthSnapshotInterceptor
import com.jay.fxi.data.remote.AuthenticatedApiClient
import com.jay.fxi.data.remote.AuthenticatedApiService
import com.jay.fxi.data.remote.AuthenticatedTransport
import com.jay.fxi.data.remote.MutationOneShotInterceptor
import com.jay.fxi.data.remote.TopicGrantToken
import com.jay.fxi.data.remote.TopicSessionFence
import com.jay.fxi.data.remote.TopicUseNetworkInterceptor
import com.jay.fxi.data.remote.TopicUseTag
import com.jay.fxi.data.repository.AlertRepository
import com.jay.fxi.di.NetworkModule
import com.jakewharton.retrofit2.converter.kotlinx.serialization.asConverterFactory
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import okhttp3.Authenticator
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import retrofit2.Retrofit

/**
 * K3a r3 (`R4c/polish_r7/k3/impl.astra.r2`): the source owner's full GET through the production client chain (application auth
 * interceptor, one-shot body, the network use check) against a real HTTP server, with the real access over the snapshot
 * authority and the KRX switch on in K3_W01 and k3bTapUsesOriginalAssetQueryOnTheWire only. The full GET's first send is
 * answered 401; while the forced credential refresh is held, the same UID's KRX use is withdrawn and granted again; when the
 * refresh goes on, the old request is not sent again, and the new generation's list is read by its own GET. K3_W02 builds the
 * same chain with the switch off (K3a r4, KW15 (가)): the GET asks for the exchange asset alone and only the exchange row is
 * adopted. No PAC is built here.
 */
class SourceAlertKrxK3WireTest {
    private val alice = AuthIdentityFence("user-a", 1)
    private val grantA = TopicGrantToken(11)
    private lateinit var server: MockWebServer
    private val main = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
    private val scope = CoroutineScope(SupervisorJob() + main)

    /** Counts token fetches; [forcedGate] holds a forced refresh, [forcedStarted] completes when one began. */
    private class TokenSource : AuthTokenSource {
        val forcedFetches = AtomicInteger()
        @Volatile var forcedGate: CompletableDeferred<Unit>? = null
        val forcedStarted = CompletableDeferred<Unit>()
        override fun currentIdentity() = AuthIdentity("user-a", 1)
        override suspend fun fetchToken(identity: AuthIdentity, forceRefresh: Boolean): String {
            if (forceRefresh) {
                forcedFetches.incrementAndGet()
                forcedStarted.complete(Unit)
                forcedGate?.await()
            }
            return if (forceRefresh) "fresh" else "credential"
        }
    }

    /** Records each request's path and the send number on its use tag. */
    private data class Sent(val path: String?, val send: Int?)

    private val wire = java.util.Collections.synchronizedList(mutableListOf<Sent>())
    private val source = TokenSource()
    @Volatile private var snapshot = snapshotOf(krx = true)
    private val accessRevisions = MutableStateFlow(0L)
    private lateinit var access: AlertSettingsAccess
    private lateinit var owner: SourceAlertSettingsOwner

    /** The general use standing; [krx] adds an effective capability under record epoch [epoch] (the owner test's snapshot). */
    private fun snapshotOf(krx: Boolean, epoch: String = "K1") = TopicAccessSnapshot.INITIAL.copy(
        revision = 1L,
        facts = TopicAccessFacts.NONE.copy(
            token = grantA, tokenStanding = true, userBlocks = emptySet(),
            capabilityBlocks = if (krx) emptySet() else setOf(TopicAccessBlock.NOT_GRANTED),
            recordFence = AccessFence(alice.uid, "U1", epoch)
        ),
        krxPermitSeq = if (krx) 1L else 0L
    )

    private fun row(id: Int, source: String, asset: String) =
        """{"id":$id,"user_id":"user-a","source":"$source","asset":"$asset","condition":"above","threshold":1400.5,""" +
            """"is_enabled":true,"triggered":false,"repeat_interval_sec":null,"created_at":"2026-12-15T09:00:00+09:00",""" +
            """"updated_at":"2026-12-15T09:00:00+09:00","triggered_at":null}"""

    private fun list(futuresId: Int = 12) = MockResponse().setResponseCode(200).setBody(
        """{"settings":[${row(11, "upbit", "usdt-krw")},${row(futuresId, SourceAlertKrxPolicy.SOURCE, SourceAlertKrxPolicy.ASSET)}],"total_count":2}""")

    @Before fun setUp() {
        server = MockWebServer().apply { start() }
    }

    private fun installOwner(switchOn: Boolean) {
        val provider = AuthTokenProvider(source, orders = AccessOrderSequence())
        val http = OkHttpClient.Builder()
            .retryOnConnectionFailure(false)
            .authenticator(Authenticator.NONE)
            .readTimeout(5, TimeUnit.SECONDS)
            .addInterceptor(AuthSnapshotInterceptor(provider))
            .addInterceptor(MutationOneShotInterceptor())
            .addNetworkInterceptor { chain ->
                wire += Sent(chain.request().url.encodedPath + (chain.request().url.encodedQuery?.let { "?$it" } ?: ""),
                    chain.request().tag(TopicUseTag::class.java)?.send)
                chain.proceed(chain.request())
            }
            .addNetworkInterceptor(TopicUseNetworkInterceptor(provider))
            .build()
        val wireJson = NetworkModule.provideWireJson()
        val retrofit = Retrofit.Builder().baseUrl(server.url("/")).client(http)
            .addConverterFactory(wireJson.asConverterFactory("application/json".toMediaType())).build()
        val repository = AlertRepository(AuthenticatedApiClient(retrofit.create(AuthenticatedApiService::class.java),
            AuthenticatedTransport(provider, admitted = { true }), wireJson))
        val authority = SnapshotTopicUseAuthority { snapshot }
        val premium = MutableStateFlow(OwnedPremiumAccess(alice.uid, alice.authGeneration, PremiumAccessState.PremiumConfirmed))
        access = AlertSettingsAccess({ alice }, { TopicSessionFence(alice, "epoch-1", grantA) }, authority, { premium.value },
            { true }, { true }, authority, KrxContestSwitch(switchOn))
        val clock = { System.nanoTime() / 1_000_000 }
        owner = SourceAlertSettingsOwner(
            { o, admitted -> repository.getSourceSettings(o, SourceAlertRowPolicy.SETTINGS_ASSET, admitted) },
            access, AlertRateLimitFloor(clock), AlertRetryPolicy(), clock, { 0.0 }, scope, { delay(it) }, premium, accessRevisions,
            productionSourceCreate(repository), productionSourceEdit(repository), productionSourceDelete(repository), 1_000L,
            getAllSettings = { o, admitted -> repository.getSourceSettings(o, null, admitted) }
        )
    }

    @After fun tearDown() {
        scope.cancel()
        main.close()
        server.shutdown()
    }

    /** A new access publication, run on the owner's thread; the next block lets its collector see it. */
    private suspend fun publish(next: TopicAccessSnapshot) {
        withContext(main) {
            snapshot = next
            accessRevisions.value++
        }
        withContext(main) { }
    }

    @Test fun k3bTapUsesOriginalAssetQueryOnTheWire() = runBlocking {
        installOwner(switchOn = true)
        repeat(3) { server.enqueue(list()) }
        server.enqueue(list(futuresId = 13))
        withContext(main) { owner.onForeground(false) }
        withTimeout(5_000) { while (withContext(main) { owner.state.value.settings } == null) delay(10) }
        withContext(main) {
            val full = access.withAvailableKrx(checkNotNull(access.acquire()))
            assertTrue(owner.onSourceTap(SourceAlertDelivery("krx", "usd-krw-futures", null, null), full, null))
        }
        withTimeout(5_000) { while (server.requestCount < 2) delay(10) }
        withContext(main) {
            val general = checkNotNull(access.acquire())
            assertTrue(owner.onSourceTap(SourceAlertDelivery("upbit", "usdt-krw", null, null), general, null))
        }
        withTimeout(5_000) {
            while (withContext(main) { owner.state.value.settings.orEmpty().none { it.id == 13 } }) delay(10)
        }
        assertEquals(listOf("/api/source-notification-settings", "/api/source-notification-settings",
            "/api/source-notification-settings?asset=usdt-krw", "/api/source-notification-settings"), wire.toList().map { it.path })
    }

    @Test fun `K3_W01 a full GET's 401 is not resent once its KRX use is withdrawn and granted again, and the new generation reads by its own GET`() = runBlocking {
        installOwner(switchOn = true)
        server.enqueue(MockResponse().setResponseCode(401))
        server.enqueue(list())
        server.enqueue(list()) // there to answer an old request sent again, which must not happen
        val held = CompletableDeferred<Unit>().also { source.forcedGate = it }
        withContext(main) { owner.onForeground(false) }
        withTimeout(5_000) { source.forcedStarted.await() }
        assertEquals("premise: the full GET's first send was answered 401", listOf(Sent("/api/source-notification-settings", 1)),
            wire.toList())

        // The same UID's KRX use is withdrawn and granted again while the refresh is held.
        publish(snapshotOf(krx = false))
        publish(snapshotOf(krx = true, epoch = "K2"))
        held.complete(Unit)

        withTimeout(5_000) {
            while (withContext(main) { owner.state.value.settings?.map { it.id } } != listOf(11, 12)) delay(20)
        }
        assertEquals("K2", withContext(main) { owner.state.value.krx?.krxCapabilityEpoch })
        delay(500)
        assertEquals("the 401, then the new generation's own full GET; the old request is not sent again",
            listOf(Sent("/api/source-notification-settings", 1), Sent("/api/source-notification-settings", 1)), wire.toList())
        assertEquals("on the server too", 2, server.requestCount)
        assertEquals("one forced refresh", 1, source.forcedFetches.get())
    }

    @Test fun `K3_W02 the disabled switch requests and adopts only exchange settings`() = runBlocking {
        installOwner(switchOn = false)
        server.enqueue(list())
        withContext(main) { owner.onForeground(false) }
        val state = withTimeout(5_000) { owner.state.first { it.settings != null } }
        assertEquals(listOf(11), state.settings?.map { it.id })
        assertEquals(listOf(Sent("/api/source-notification-settings?asset=usdt-krw", 1)), wire.toList())
    }
}
