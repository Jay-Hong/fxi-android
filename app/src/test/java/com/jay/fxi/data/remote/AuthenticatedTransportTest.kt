package com.jay.fxi.data.remote

import com.jay.fxi.admission.DeletionGate
import com.jay.fxi.data.auth.AccessOrderSequence
import com.jay.fxi.data.auth.AuthIdentity
import com.jay.fxi.data.auth.AuthIdentityChangedException
import com.jay.fxi.data.auth.AuthIdentityFence
import com.jay.fxi.data.auth.AuthSnapshot
import com.jay.fxi.data.auth.AuthTokenProvider
import com.jay.fxi.data.auth.AuthTokenSource
import com.jay.fxi.data.entitlements.DeletionSnapshot
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import okhttp3.Headers.Companion.toHeaders
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.ResponseBody.Companion.toResponseBody
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import retrofit2.Response

class AuthenticatedTransportTest {

    @Test
    fun admissionRunsBeforeTokenLookup() = runTest {
        val source = FakeAuthTokenSource()
        val transport = AuthenticatedTransport(
            AuthTokenProvider(source, backgroundScope, AccessOrderSequence()),
            admitted = { false }
        )

        try {
            transport.executeMutation<Unit>(AuthSnapshot("user-a", 1, "unused")) {
                error("request must not be created")
            }
            fail("closed admission must fail")
        } catch (error: IOException) {
            assertEquals("D24 release admission is OFF", error.message)
        }
        assertEquals(0, source.fetchCount)
    }

    @Test
    fun mutation401_isReturnedWithoutRefreshOrReplay() = runTest {
        val source = FakeAuthTokenSource()
        val transport = AuthenticatedTransport(
            AuthTokenProvider(source, backgroundScope, AccessOrderSequence()),
            admitted = { true }
        )
        var calls = 0
        val expected = errorResponse<String>(401, "denied", mapOf("Retry-After" to "7"))
        val snapshot = transport.captureSnapshot()

        val actual = transport.executeMutation(snapshot) {
            calls += 1
            expected
        }

        assertSame(expected, actual)
        assertEquals("denied", actual.errorBody()!!.string())
        assertEquals("7", actual.headers()["Retry-After"])
        assertEquals(1, calls)
        assertEquals(0, source.forceRefreshCount)
    }

    @Test
    fun read401_refreshesOnce_andReplaysWithBoundFreshSnapshot() = runTest {
        val source = FakeAuthTokenSource()
        val provider = AuthTokenProvider(source, backgroundScope, AccessOrderSequence())
        val transport = AuthenticatedTransport(provider, admitted = { true })
        val seen = mutableListOf<String>()
        val snapshot = provider.currentSnapshot()

        val response = transport.executeRead(snapshot) { tag ->
            seen += tag.snapshot.token
            if (seen.size == 1) {
                errorResponse(401, "expired")
            } else {
                Response.success("ok")
            }
        }

        assertEquals("ok", response.body())
        assertEquals(listOf("old-token", "fresh-token"), seen)
        assertEquals(1, source.forceRefreshCount)
    }

    @Test
    fun replay401_marksFreshSnapshotRejected_andNeverStartsSecondRefresh() = runTest {
        val source = FakeAuthTokenSource()
        val provider = AuthTokenProvider(source, backgroundScope, AccessOrderSequence())
        val transport = AuthenticatedTransport(provider, admitted = { true })
        val snapshot = provider.currentSnapshot()

        val first = transport.executeRead<String>(snapshot) { errorResponse(401, "denied") }
        assertEquals(401, first.code())
        assertEquals(1, source.forceRefreshCount)

        val secondSnapshot = provider.currentSnapshot()
        val second = transport.executeRead<String>(secondSnapshot) {
            errorResponse(401, "denied-again")
        }
        assertEquals(401, second.code())
        assertEquals(1, source.forceRefreshCount)
    }

    @Test
    fun lateOld401_doesNotReplayCredentialAlreadyRejectedByConcurrentRequest() = runTest {
        val source = FakeAuthTokenSource()
        val provider = AuthTokenProvider(source, backgroundScope, AccessOrderSequence())
        val transport = AuthenticatedTransport(provider, admitted = { true })
        val firstFinished = CompletableDeferred<Unit>()
        var firstCalls = 0
        var lateCalls = 0
        val snapshot = provider.currentSnapshot()

        val first = async {
            transport.executeRead<String>(snapshot) {
                firstCalls += 1
                errorResponse(401, "denied")
            }.also { firstFinished.complete(Unit) }
        }
        val late = async {
            transport.executeRead<String>(snapshot) {
                lateCalls += 1
                if (lateCalls == 1) firstFinished.await()
                errorResponse(401, "late-denied")
            }
        }

        assertEquals(401, first.await().code())
        assertEquals(401, late.await().code())
        assertEquals(2, firstCalls)
        assertEquals(1, lateCalls)
        assertEquals(1, source.forceRefreshCount)
    }

    @Test
    fun identityChangeWhileRequestIsInFlight_discardsResponse() = runTest {
        val source = FakeAuthTokenSource()
        val transport = AuthenticatedTransport(
            AuthTokenProvider(source, backgroundScope, AccessOrderSequence()),
            admitted = { true }
        )
        val snapshot = transport.captureSnapshot()

        try {
            transport.executeMutation(snapshot) {
                assertEquals("user-a", it.snapshot.uid)
                source.identity = AuthIdentity("user-b", 2)
                Response.success(Unit)
            }
            fail("response from a stale auth generation must be discarded")
        } catch (_: AuthIdentityChangedException) {
            // Expected.
        }
    }

    /**
     * The body is refused because it was authorised as somebody else. A rate limit was not: it is
     * levied on the transport by address and endpoint, it outlives the credential that carried it,
     * and dropping it makes the next request land inside a window the server explicitly closed.
     */
    @Test
    fun identityChangeWhileRequestIsInFlight_stillCarriesOutTheRateLimit() = runTest {
        val source = FakeAuthTokenSource()
        val transport = AuthenticatedTransport(
            AuthTokenProvider(source, backgroundScope, AccessOrderSequence()),
            admitted = { true }
        )
        val snapshot = transport.captureSnapshot()

        try {
            transport.executeMutation<Unit>(snapshot) {
                source.identity = AuthIdentity("user-a", 2)   // same uid, rotated session
                val raw = okhttp3.Response.Builder()
                    .code(429)
                    .message("Too Many Requests")
                    .protocol(okhttp3.Protocol.HTTP_1_1)
                    .request(Request.Builder().url("https://example.invalid/x").build())
                    .headers(mapOf("Retry-After" to "900").toHeaders())
                    .build()
                Response.error("".toResponseBody(null), raw)
            }
            fail("a response from a superseded session must be discarded")
        } catch (error: AuthIdentityChangedException) {
            assertEquals(429, error.statusCode)
            assertEquals("900", error.retryAfter)
        }
    }

    @Test
    fun authInterceptorUsesCapturedSnapshot_andRedactsItsTag() {
        val source = FakeAuthTokenSource()
        val provider = AuthTokenProvider(source, orders = AccessOrderSequence())
        val server = MockWebServer()
        server.enqueue(MockResponse().setResponseCode(204))
        server.start()
        try {
            val client = OkHttpClient.Builder()
                .addInterceptor(AuthSnapshotInterceptor(provider))
                .build()
            val snapshot = AuthSnapshot("user-a", 1, "secret-bearer")
            val tag = AuthRequestTag(snapshot)
            val request = Request.Builder()
                .url(server.url("/protected"))
                .tag(AuthRequestTag::class.java, tag)
                .build()

            client.newCall(request).execute().close()

            val recorded = server.takeRequest()
            assertEquals("Bearer secret-bearer", recorded.getHeader("Authorization"))
            assertFalse(tag.toString().contains("user-a"))
            assertFalse(tag.toString().contains("secret-bearer"))
            assertTrue(tag.toString().contains("authGeneration=1"))
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun authInterceptorRejectsMissingSnapshot_beforeNetwork() {
        val provider = AuthTokenProvider(FakeAuthTokenSource(), orders = AccessOrderSequence())
        val server = MockWebServer()
        server.start()
        try {
            val client = OkHttpClient.Builder()
                .addInterceptor(AuthSnapshotInterceptor(provider))
                .build()
            val request = Request.Builder().url(server.url("/protected")).build()

            val failure = runCatching { client.newCall(request).execute().close() }.exceptionOrNull()

            assertTrue(failure is MissingAuthRequestTagException)
            assertEquals(0, server.requestCount)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun permitSendCheckGuardsTheFirstReadAnd401ReplayAtTheNetworkBoundary() = runTest {
        for (retireBeforeSend in listOf(1, 2, null)) {
            val source = FakeAuthTokenSource()
            val provider = AuthTokenProvider(source, backgroundScope, AccessOrderSequence())
            val transport = AuthenticatedTransport(provider, admitted = { true })
            val gate = DeletionGate().apply { restored(DeletionSnapshot.Empty) }
            val gateState = gate.state.value
            val fence = checkNotNull(provider.currentIdentityFence())
            var current = true
            val permit = checkNotNull(gate.capture()).forOwner(fence).withSendCheck { current }
            val attempted = mutableListOf<String?>()
            val client = OkHttpClient.Builder()
                .retryOnConnectionFailure(false)
                .addInterceptor(AuthSnapshotInterceptor(provider))
                .addNetworkInterceptor { chain ->
                    val request = chain.request()
                    assertSame(permit, request.tag(DeletionGate.Permit::class.java))
                    assertEquals(fence, request.tag(AuthIdentityFence::class.java))
                    attempted += request.header("Authorization")
                    // executeBound has admitted this attempt. Change only the predicate just
                    // before TopicUseNetworkInterceptor checks the permit for the actual send.
                    if (attempted.size == retireBeforeSend) current = false
                    chain.proceed(request)
                }
                .addNetworkInterceptor(TopicUseNetworkInterceptor(provider))
                .build()
            val server = MockWebServer()
            server.enqueue(MockResponse().setResponseCode(401))
            server.enqueue(MockResponse().setResponseCode(200))
            server.start()
            try {
                val result = runCatching {
                    withContext(permit) {
                        val snapshot = transport.captureSnapshot()
                        transport.executeRead<Unit>(snapshot) { tag ->
                            val request = Request.Builder()
                                .url(server.url("/protected"))
                                .tag(AuthRequestTag::class.java, tag)
                                .build()
                            client.newCall(request).execute().use { wire ->
                                if (wire.isSuccessful) Response.success(Unit)
                                else errorResponse(wire.code, "expired")
                            }
                        }
                    }
                }

                val expectedSends = if (retireBeforeSend == null) 2 else retireBeforeSend - 1
                assertEquals("HTTP sends when retiring before send $retireBeforeSend", expectedSends, server.requestCount)
                assertEquals(
                    listOf("Bearer old-token", "Bearer fresh-token").take(retireBeforeSend ?: 2),
                    attempted
                )
                assertEquals(if (retireBeforeSend == 1) 0 else 1, source.forceRefreshCount)
                assertEquals(gateState, gate.state.value)
                assertTrue(permit.current())
                assertEquals(fence, provider.currentIdentityFence())
                if (retireBeforeSend == null) {
                    assertEquals(200, result.getOrThrow().code())
                } else {
                    val failure = result.exceptionOrNull()
                    assertTrue("expected DeletionGate.Refused, got $failure", failure is DeletionGate.Refused)
                }
            } finally {
                server.shutdown()
            }
        }
    }

    private fun <T> errorResponse(
        code: Int,
        body: String,
        headers: Map<String, String> = emptyMap()
    ): Response<T> = Response.error(
        body.toResponseBody(),
        headers.toHeaders().let { responseHeaders ->
            okhttp3.Response.Builder()
                .request(Request.Builder().url("https://example.invalid/test").build())
                .protocol(okhttp3.Protocol.HTTP_1_1)
                .code(code)
                .message("test")
                .headers(responseHeaders)
                .body(body.toResponseBody())
                .build()
        }
    )

    private class FakeAuthTokenSource : AuthTokenSource {
        var identity: AuthIdentity? = AuthIdentity("user-a", 1)
        var currentToken = "old-token"
        var fetchCount = 0
        var forceRefreshCount = 0

        override fun currentIdentity(): AuthIdentity? = identity

        override suspend fun fetchToken(identity: AuthIdentity, forceRefresh: Boolean): String {
            fetchCount += 1
            if (forceRefresh) {
                forceRefreshCount += 1
                currentToken = "fresh-token"
            }
            return currentToken
        }
    }
}
