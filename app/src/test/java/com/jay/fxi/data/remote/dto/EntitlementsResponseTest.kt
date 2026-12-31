package com.jay.fxi.data.remote.dto

import com.jay.fxi.data.entitlements.EntitlementsClassifier
import com.jay.fxi.data.entitlements.EntitlementsOutcome
import com.jay.fxi.data.remote.AuthenticatedHttpResponse
import com.jay.fxi.di.NetworkModule
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import okhttp3.Headers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

/**
 * S1 (D23): only an envelope that says so in so many words takes premium away. One without `premium_active` is no answer, and
 * neither is one that says inactive without saying whether that is decided.
 */
class EntitlementsResponseTest {

    private val json = NetworkModule.provideWireJson()

    private fun outcomeOf(body: String): EntitlementsOutcome =
        EntitlementsClassifier.classify(
            AuthenticatedHttpResponse(200, Headers.headersOf(), json.decodeFromString(EntitlementsResponse.serializer(), body), null, body.encodeToByteArray())
        )

    @Test
    fun whatTheServerSends_isReadAsSent() {
        assertEquals(EntitlementsOutcome.StableActive(true), outcomeOf("""{"krx_visible":true,"premium_active":true,"premium_pending":false,"retry_after_seconds":null}"""))
        assertEquals(EntitlementsOutcome.StableInactive(false), outcomeOf("""{"krx_visible":false,"premium_active":false,"premium_pending":false,"retry_after_seconds":null}"""))
        assertEquals(EntitlementsOutcome.Pending(false, 5L), outcomeOf("""{"krx_visible":false,"premium_active":false,"premium_pending":true,"retry_after_seconds":5}"""))
    }

    @Test
    fun anActiveAnswer_leavesNothingToSayAboutPending() {
        assertEquals(EntitlementsOutcome.StableActive(false), outcomeOf("""{"krx_visible":false,"premium_active":true}"""))
    }

    /** The journey's fixture server answers with this type: written so, both fields are there, and an inactive answer is read back. */
    @Test
    fun anAnswerWrittenWithThisType_statesBoth() {
        val written = Json { encodeDefaults = true; explicitNulls = false }
        for (active in listOf(true, false)) {
            val body = written.encodeToString(EntitlementsResponse.serializer(), EntitlementsResponse(false, active, premiumPending = false))
            assertEquals("""{"krx_visible":false,"premium_active":$active,"premium_pending":false}""", body)
            assertEquals(if (active) EntitlementsOutcome.StableActive(false) else EntitlementsOutcome.StableInactive(false), outcomeOf(body))
        }
    }

    @Test
    fun anEnvelopeWithoutAnAnswer_doesNotDecode() {
        for (body in listOf("{}", """{"krx_visible":true}""", """{"premium_active":true}""",
                // Neither a loss nor a pending: its krx_visible is not taken either.
                """{"krx_visible":false,"premium_active":false}""", """{"krx_visible":true,"premium_active":false,"retry_after_seconds":5}""",
                """{"krx_visible":false,"premium_active":null,"premium_pending":false}""",
                """{"krx_visible":false,"premium_active":false,"premium_pending":null}""")) {
            assertThrows(body, SerializationException::class.java) { outcomeOf(body) }
        }
    }
}
