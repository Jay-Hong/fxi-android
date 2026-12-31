package com.jay.fxi.data.remote

import com.jakewharton.retrofit2.converter.kotlinx.serialization.asConverterFactory
import com.jay.fxi.data.auth.AccessOrderSequence
import com.jay.fxi.data.auth.AuthIdentity
import com.jay.fxi.data.auth.AuthIdentityFence
import com.jay.fxi.data.auth.AuthSnapshot
import com.jay.fxi.data.auth.AuthTokenProvider
import com.jay.fxi.data.auth.AuthTokenSource
import com.jay.fxi.data.remote.dto.AlertSettingRequest
import com.jay.fxi.data.remote.dto.AlertSettingUpdateRequest
import com.jay.fxi.data.remote.dto.ComparisonAlertRequest
import com.jay.fxi.data.remote.dto.ComparisonAlertUpdateRequest
import com.jay.fxi.data.remote.dto.DeviceRequest
import com.jay.fxi.data.remote.dto.SourceAlertSettingRequest
import com.jay.fxi.data.remote.dto.SourceAlertSettingUpdateRequest
import com.jay.fxi.di.NetworkModule
import com.jay.fxi.domain.model.AlertCondition
import kotlinx.coroutines.test.runTest
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import retrofit2.Retrofit

/**
 * S1 (D23): a 403 from a premium endpoint tells which session it refused, whichever endpoint it is; the four whose 403 says
 * nothing about premium, or is asked about by their caller, stay silent. Every endpoint of the client is in one of the lists.
 */
class PremiumRefusalSignalTest {

    private lateinit var server: MockWebServer
    private lateinit var api: AuthenticatedApiClient
    private val signals = mutableListOf<AuthIdentityFence>()
    private val source = object : AuthTokenSource {
        @Volatile var identity = AuthIdentity("user-a", 1)
        override fun currentIdentity(): AuthIdentity = identity
        override suspend fun fetchToken(identity: AuthIdentity, forceRefresh: Boolean): String = if (forceRefresh) "fresh" else "first"
    }

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        val provider = AuthTokenProvider(source, orders = AccessOrderSequence())
        val http = OkHttpClient.Builder().addInterceptor(AuthSnapshotInterceptor(provider)).addInterceptor(MutationOneShotInterceptor()).build()
        val json = NetworkModule.provideWireJson()
        val retrofit = Retrofit.Builder().baseUrl(server.url("/")).client(http)
            .addConverterFactory(json.asConverterFactory("application/json".toMediaType())).build()
        api = AuthenticatedApiClient(
            retrofit.create(AuthenticatedApiService::class.java),
            AuthenticatedTransport(provider, admitted = { true }, onForbidden = { signals += it }),
            json
        )
    }

    @After
    fun tearDown() = server.shutdown()

    private val premium: Map<String, suspend (AuthSnapshot) -> AuthenticatedHttpResponse<*>> = mapOf(
        "getTopicSnapshot" to { api.getTopicSnapshot(it, "fx:usd-krw") },
        "getNotificationSettings" to { api.getNotificationSettings(it) },
        "getSourceNotificationSettings" to { api.getSourceNotificationSettings(it, null) },
        "createSourceNotificationSetting" to { api.createSourceNotificationSetting(it, SourceAlertSettingRequest("upbit", "usdt-krw", AlertCondition.ABOVE, 1.0, true)) },
        "updateSourceNotificationSetting" to { api.updateSourceNotificationSetting(it, 1, SourceAlertSettingUpdateRequest(isEnabled = true)) },
        "deleteSourceNotificationSetting" to { api.deleteSourceNotificationSetting(it, 1) },
        "getSourceNotificationLogs" to { api.getSourceNotificationLogs(it, null, 1) },
        "getComparisonAlerts" to { api.getComparisonAlerts(it, null) },
        "createComparisonAlert" to { api.createComparisonAlert(it, ComparisonAlertRequest("usd", "kb", "usd-krw", "hana", "usd-krw", "absolute", "gte", 1.0, true)) },
        "updateComparisonAlert" to { api.updateComparisonAlert(it, 1, ComparisonAlertUpdateRequest(isEnabled = true)) },
        "deleteComparisonAlert" to { api.deleteComparisonAlert(it, 1) },
        "getComparisonNotificationLogs" to { api.getComparisonNotificationLogs(it, null, null, 1) },
        "getGraphV2Catalog" to { api.getGraphV2Catalog(it) { true } },
        "getGraphV2Tab" to { api.getGraphV2Tab(it, "usd", "1d") { true } },
        "getNotificationLogs" to { api.getNotificationLogs(it, null, 1) },
        "createNotificationSetting" to { api.createNotificationSetting(it, AlertSettingRequest("kb", "usd-krw", AlertCondition.ABOVE, 1.0, true)) },
        "updateNotificationSetting" to { api.updateNotificationSetting(it, 1, AlertSettingRequest("kb", "usd-krw", AlertCondition.ABOVE, 1.0, true)) },
        "updateNotificationSettingPartial" to { api.updateNotificationSettingPartial(it, 1, AlertSettingUpdateRequest(isEnabled = true)) },
        "deleteNotificationSetting" to { api.deleteNotificationSetting(it, 1) }
    )
    private val silent: Map<String, suspend (AuthSnapshot) -> AuthenticatedHttpResponse<*>> = mapOf(
        "getEntitlements" to { api.getEntitlements(it, freshPremium = true) },
        "getFreeSnapshot" to { api.getFreeSnapshot(it, "usd", "1d") },
        "registerDevice" to { api.registerDevice(it, DeviceRequest(deviceToken = "t", platform = "android")) },
        "unregisterDevice" to { api.unregisterDevice(it, "t") }
    )

    private fun answer(vararg codes: Int) = codes.forEach { code ->
        server.enqueue(MockResponse().setResponseCode(code).apply { if (code != 204) setBody("{}") })
    }

    @Test
    fun aRefusalByAPremiumEndpoint_namesTheSession_andByTheOthersSaysNothing() = runTest {
        for ((name, call) in premium + silent) {
            signals.clear()
            answer(403)
            assertEquals(name, 403, call(api.captureSnapshot()).statusCode)
            assertEquals(name, if (name in premium) listOf(AuthIdentityFence("user-a", 1)) else emptyList(), signals)
        }
    }

    @Test
    fun noOtherAnswer_isARefusal() = runTest {
        for (code in listOf(400, 404, 409, 422, 429, 500, 503)) {
            answer(code, code)
            api.getNotificationSettings(api.captureSnapshot())
            api.deleteNotificationSetting(api.captureSnapshot(), 1)
        }
        answer(401)
        api.deleteNotificationSetting(api.captureSnapshot(), 1)
        answer(204)
        api.deleteNotificationSetting(api.captureSnapshot(), 1)
        assertEquals(emptyList<AuthIdentityFence>(), signals)
    }

    @Test
    fun aRefusalAfterTheTokenWasRefreshed_isToldOnce() = runTest {
        answer(401, 403)
        assertEquals(403, api.getNotificationSettings(api.captureSnapshot()).statusCode)
        assertEquals(listOf(AuthIdentityFence("user-a", 1)), signals)
    }

    /** The session it refused is gone, so there is nothing to ask about. */
    @Test
    fun aRefusalForASessionThatMovedOn_saysNothing() = runTest {
        val snapshot = api.captureSnapshot()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                source.identity = AuthIdentity("user-a", 2)
                return MockResponse().setResponseCode(403).setBody("{}")
            }
        }
        assertTrue(runCatching { api.getNotificationSettings(snapshot) }.isFailure)
        assertEquals(emptyList<AuthIdentityFence>(), signals)
    }

    /** A new endpoint has to be placed in one of the lists. The account deletion keeps its own path ([AuthenticatedTransport.executeDeletion]). */
    @Test
    fun everyEndpointOfTheClient_isListed() {
        val declared = AuthenticatedApiService::class.java.declaredMethods.map { it.name }.filterNot { "$" in it }.toSet()
        assertEquals(declared - "deleteOrderedUser", premium.keys + silent.keys)
    }
}
