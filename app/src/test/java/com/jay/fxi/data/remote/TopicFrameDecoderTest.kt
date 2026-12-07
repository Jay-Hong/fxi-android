package com.jay.fxi.data.remote

import kotlinx.coroutines.flow.toList
import kotlinx.datetime.Instant
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class TopicFrameDecoderTest {
    private val decoder = TopicFrameDecoder(Json { ignoreUnknownKeys = true })

    @Test
    fun `legacy rates remain outside the topic decoder`() {
        assertEquals(
            DecodedTopicFrame.NotTopic,
            decoder.decode("""{"type":"rates","data":{},"graph_buckets":{}}""")
        )
    }

    @Test
    fun `subscription ack is decoded through the correlated object schema`() {
        val frame = decoder.decode(
            """
            {
              "type":"subscription_ack","request_id":"r1","operation":"subscribe",
              "accepted_topics":[],"rejected_topics":[],"removed_topics":[],
              "active_subscriptions":[]
            }
            """.trimIndent()
        )

        assertTrue(frame is DecodedTopicFrame.Acknowledgement)
        assertEquals("r1", (frame as DecodedTopicFrame.Acknowledgement).value.requestId)
    }

    @Test
    fun `snapshot routes to the topic-specific payload`() {
        val frame = decoder.decode(
            """
            {
              "type":"snapshot","version":1,"topic":"krx:usd-krw-futures",
              "data":{"usd_krw_futures":null}
            }
            """.trimIndent()
        )

        assertTrue(frame is DecodedTopicFrame.Krx)
        assertEquals("krx:usd-krw-futures", (frame as DecodedTopicFrame.Krx).value.topic)
    }

    @Test
    fun `future topic is explicit unsupported instead of legacy`() {
        assertEquals(
            DecodedTopicFrame.Unsupported("snapshot", "future:asset"),
            decoder.decode(
                """{"type":"snapshot","version":1,"topic":"future:asset","data":{}}"""
            )
        )
    }

    /** The dollar index gets a branch of its own — it is not a `(source, asset)` topic. */
    @Test
    fun `the dollar index snapshot routes to its own frame`() {
        val frame = decoder.decode(
            """
            {
              "type":"snapshot","version":1,"topic":"dxy:spot",
              "data":{"dxy":{
                "rate":104.52,"timestamp":"2026-08-21T14:30:00+09:00","source":"investing"
              }}
            }
            """.trimIndent()
        )

        assertTrue(frame is DecodedTopicFrame.Dxy)
        assertEquals(104.52, (frame as DecodedTopicFrame.Dxy).value.data.dxy.rate, 0.0)
    }

    /**
     * An `update` frame is ignored rather than decoded (D9).
     *
     * The server is snapshot-only. `update` used to share the snapshot branch, which meant a frame
     * nobody sends had a live parsing path — and, for a known topic, would have reached the domain
     * as though it were a snapshot. It now lands in the unsupported case, which is where the
     * transport drops it.
     */
    @Test
    fun `an update frame is unsupported rather than decoded`() {
        assertEquals(
            DecodedTopicFrame.Unsupported("update", "usdt:krw"),
            decoder.decode(
                """{"type":"update","version":1,"topic":"usdt:krw","data":{"usdt_krw":[]}}"""
            )
        )
    }

    /** …and a dollar-index snapshot with no index in it is malformed, not empty. */
    @Test
    fun `a dollar index snapshot without the index fails closed`() {
        assertThrows(SerializationException::class.java) {
            decoder.decode("""{"type":"snapshot","version":1,"topic":"dxy:spot","data":{}}""")
        }
    }

    /**
     * The keep-alive answer is its own frame, and the legacy payload is not it.
     *
     * A pong timeout waits for this. Sharing a case with `rates` — which the server pushes to
     * everyone the instant they connect — would let a connection that answers nothing look like
     * one that answers pings.
     */
    @Test
    fun `the keep-alive answer is told apart from the legacy payload`() {
        assertEquals(DecodedTopicFrame.Pong, decoder.decode("""{"type":"pong"}"""))
        assertEquals(
            DecodedTopicFrame.NotTopic,
            decoder.decode("""{"type":"rates","data":{},"graph_buckets":{}}""")
        )
    }

    /**
     * There is no raw-text fast path for a pong (D10).
     *
     * The client sends raw `ping`; the server answers in JSON. A bare `pong` on the wire is not
     * JSON, so it fails to decode like any other malformed frame and the transport isolates it —
     * accepting it here would invent a keep-alive contract the server does not have.
     */
    @Test
    fun `a raw text pong is not a pong`() {
        assertThrows(SerializationException::class.java) { decoder.decode("pong") }
    }

    @Test
    fun `known topic with malformed payload fails closed`() {
        assertThrows(SerializationException::class.java) {
            decoder.decode("""{"type":"snapshot","version":1,"topic":"usdt:krw","data":{}}""")
        }
    }

    /**
     * S4-4a parse-failure row (iOS §5.1): a graph timestamp that is not an ISO instant with an offset fails the frame
     * before any observation.
     *
     * Each column starts from a frame that decodes and replaces one timestamp — an FX bank, the FX reference, the dollar
     * index or a tether exchange — with `x` or a time without an offset. The production decoder throws and the production
     * transport files the frame as undecodable, so it delivers nothing to observe: no empty entry list and no receive-time
     * substitute. The next valid frame of that topic is delivered with its original times.
     */
    @Test
    fun `invalid graph timestamps fail before observation`() {
        val bankAt = "2026-08-21T14:30:00+09:00"
        val referenceAt = "2026-08-21T14:29:51+09:00"
        fun fx(bank: String, reference: String) = """
            {"type":"snapshot","version":1,"topic":"fx:usd-krw","data":{
              "banks":[{"source":"kb","asset":"usd-krw","rate":1342.1,"timestamp":"$bank"}],
              "reference":{"source":"investing","asset":"usd-krw","rate":1341.9,"timestamp":"$reference"}
            }}
        """.trimIndent()
        fun dxy(time: String) =
            """{"type":"snapshot","version":1,"topic":"dxy:spot","data":{"dxy":{"rate":104.52,"timestamp":"$time","source":"investing"}}}"""
        fun tether(time: String) =
            """{"type":"snapshot","version":1,"topic":"usdt:krw","data":{"usdt_krw":[{"source":"upbit","asset":"usdt-krw","rate":1380.0,"timestamp":"$time"}],"usd_krw_banks":[]}}"""
        fun times(frame: DecodedTopicFrame): List<Instant> = when (frame) {
            is DecodedTopicFrame.Fx -> frame.value.data.banks.map { it.timestamp } + listOfNotNull(frame.value.data.reference?.timestamp)
            is DecodedTopicFrame.Dxy -> listOf(frame.value.data.dxy.timestamp)
            is DecodedTopicFrame.Tether -> frame.value.data.usdtKrw.map { it.timestamp }
            else -> throw AssertionError("unexpected frame $frame")
        }
        val validFx = fx(bankAt, referenceAt)
        val fxTimes = listOf(Instant.parse(bankAt), Instant.parse(referenceAt))
        val validDxy = dxy(bankAt)
        val validTether = tether(bankAt)
        val oneTime = listOf(Instant.parse(bankAt))
        assertEquals("premise: the valid FX frame", fxTimes, times(decoder.decode(validFx)))
        assertEquals("premise: the valid DXY frame", oneTime, times(decoder.decode(validDxy)))
        assertEquals("premise: the valid tether frame", oneTime, times(decoder.decode(validTether)))
        for (bad in listOf("x", "2026-08-21T14:30:00")) {
            val columns = listOf(
                Triple("fx bank", fx(bad, referenceAt), validFx to fxTimes),
                Triple("fx reference", fx(bankAt, bad), validFx to fxTimes),
                Triple("dxy", dxy(bad), validDxy to oneTime),
                Triple("tether", tether(bad), validTether to oneTime)
            )
            for ((column, text, next) in columns) {
                assertThrows("$column '$bad' fails", IllegalArgumentException::class.java) { decoder.decode(text) }
                val wire = KrxWire { _, _ -> }
                val transport = TopicTransport(wire, decoder::decode)
                transport.open(okhttp3.Request.Builder().url(TopicSessionKrxHarness.URL).build())
                wire.deliver(text)
                wire.deliver(next.first)
                transport.cancel()
                val events = kotlinx.coroutines.runBlocking { transport.events.toList() }
                assertEquals("$column '$bad': exactly two transport events", 2, events.size)
                assertTrue("$column '$bad': the bad frame is not delivered", events[0] is TopicTransportEvent.Undecodable)
                assertEquals("$column '$bad': the next delivered frame keeps its original times", next.second,
                    times((events[1] as TopicTransportEvent.Received).frame))
            }
        }
    }
}
