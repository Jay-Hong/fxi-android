package com.jay.fxi.budget

import com.jay.fxi.data.remote.TopicCatalogue
import com.jay.fxi.data.remote.dto.SubscriptionAck
import com.jay.fxi.data.remote.dto.TopicSubscribeRequest
import com.jay.fxi.domain.model.TopicLeaseInput
import com.jay.fxi.domain.model.TopicLeaseRegistry
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Test

/** What the long rows' server says is left of a lease, and what the app makes of it. */
class S64cW09LeaseTest {
    private val json = Json { ignoreUnknownKeys = true }

    /** The answers of a server to [asked] (when, request ID, topics), each as it went out. */
    private fun answers(restates: Boolean, vararg asked: Triple<Long, String, List<String>>): List<String> {
        var now = 0L
        val wire = if (restates) S64cI2Wire({ now }, restateRemaining = true) else S64cI2Wire({ now })
        val socket = S64cMiRig.Socket()
        asked.forEach { (at, id, topics) ->
            now = at
            val pending = S64cI2Wire.Pending(socket, TopicSubscribeRequest("subscribe", id, null, topics), at).also { wire.requests += it }
            assertEquals(at, wire.answer(pending, false))
        }
        return socket.sent
    }

    private fun ack(text: String) = json.decodeFromString(SubscriptionAck.serializer(), text)
    private fun left(text: String) = ack(text).activeSubscriptions.map { Triple(it.topic, it.leaseId, it.leaseDurationSeconds) }
    private val asked = arrayOf(
        Triple(1_000L, "a", listOf("fx:usd", "usdt:krw")), Triple(101_400L, "b", listOf(TopicCatalogue.KRX_FUTURES)),
        Triple(481_000L, "c", listOf("usdt:krw")), Triple(661_000L, "d", listOf(TopicCatalogue.KRX_FUTURES)), Triple(900_000L, "e", listOf("fx:usd"))
    )

    @Test
    fun `a lease given before is restated with its own ID and the whole seconds left of it`() {
        val k = TopicCatalogue.KRX_FUTURES
        assertEquals(listOf(
            listOf(Triple("fx:usd", "a-fx:usd", 660L), Triple("usdt:krw", "a-usdt:krw", 660L)),
            listOf(Triple("fx:usd", "a-fx:usd", 559L), Triple("usdt:krw", "a-usdt:krw", 559L), Triple(k, "b-$k", 660L)),
            listOf(Triple("fx:usd", "a-fx:usd", 180L), Triple("usdt:krw", "c-usdt:krw", 660L), Triple(k, "b-$k", 280L)),
            listOf(Triple("fx:usd", "a-fx:usd", 0L), Triple("usdt:krw", "c-usdt:krw", 480L), Triple(k, "d-$k", 660L)),
            listOf(Triple("fx:usd", "e-fx:usd", 660L), Triple("usdt:krw", "c-usdt:krw", 241L), Triple(k, "d-$k", 421L))
        ), answers(true, *asked).map(::left))
    }

    @Test
    fun `every other row's server still says what it said before`() {
        fun lease(id: String, topic: String) = """{"topic":"$topic","lease_id":"$id-$topic","lease_duration_seconds":660}"""
        fun answer(id: String, topic: String, vararg active: String) =
            """{"type":"subscription_ack","request_id":"$id","operation":"subscribe","accepted_topics":[${lease(id, topic)}],"rejected_topics":[],"removed_topics":[],"active_subscriptions":[${active.joinToString(",")}]}"""
        assertEquals(listOf(
            answer("a", "fx:usd", lease("a", "fx:usd")),
            answer("b", "usdt:krw", lease("a", "fx:usd"), lease("b", "usdt:krw")),
            answer("c", "fx:usd", lease("c", "fx:usd"), lease("b", "usdt:krw"))
        ), answers(false, Triple(0L, "a", listOf("fx:usd")), Triple(400_000L, "b", listOf("usdt:krw")), Triple(500_000L, "c", listOf("fx:usd"))))
    }

    /** The app paces its renewal by what the server says is left: one that keeps saying 660 s would have it renew after the lease is over. */
    @Test
    fun `a server that repeats the first length is told by when the app would renew`() {
        val first = Triple(0L, "a", listOf("fx:usd"))
        val later = Triple(400_000L, "b", listOf(TopicCatalogue.KRX_FUTURES))
        fun renewsAt(restates: Boolean): Long {
            val registry = TopicLeaseRegistry()
            val due = listOf(first, later).zip(answers(restates, first, later)).map { (asked, answer) ->
                asked.first + checkNotNull(registry.apply(asked.first, left(answer).map { TopicLeaseInput(it.first, checkNotNull(it.second), checkNotNull(it.third)) }, 0).renewAfter).inWholeMilliseconds
            }
            assertEquals(660_000L, registry.held.getValue("fx:usd").expiresAtMillis)
            return due.last()
        }
        assertEquals(480_000L, renewsAt(true))
        assertEquals(880_000L, renewsAt(false))
    }
}
