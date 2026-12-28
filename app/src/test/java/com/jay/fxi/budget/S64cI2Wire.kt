package com.jay.fxi.budget

import com.jay.fxi.budget.S64cMiEvidence.Kind
import com.jay.fxi.budget.S64cMiEvidence.Send
import com.jay.fxi.data.remote.TopicCatalogue
import com.jay.fxi.data.remote.dto.*
import java.util.Collections
import kotlinx.serialization.json.Json
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener

/** A server-side policy only; it never creates an operational marker/receipt/outcome. */
internal class S64cI2Wire(
    private val now: () -> Long,
    private val leaseSeconds: Long = 660L,
    private val validateAck: (SubscriptionAck) -> Unit = {},
    /** Reports a lease it already gave with what is left of it, as the real server does; without this it reports the first length again. */
    private val restateRemaining: Boolean = false
) : WebSocketListener() {
    class Pending(val socket: WebSocket, val request: TopicSubscribeRequest, val at: Long) {
        @Volatile var answered: Long? = null
        @Volatile var refused = false
        @Volatile var payload: String? = null
    }
    val requests = Collections.synchronizedList(mutableListOf<Pending>())
    val sockets = Collections.synchronizedList(mutableListOf<WebSocket>())
    private val actives = java.util.IdentityHashMap<WebSocket, LinkedHashMap<String, SubscriptionAckTopic>>()
    /** When each lease given runs out on this server's own clock; kept only to restate what is left. */
    private val ends = java.util.IdentityHashMap<WebSocket, HashMap<String, Long>>()
    @Volatile var failure: Throwable? = null
    /** Called right in front of the send of an answer that refuses. */
    @Volatile var refusing: () -> Unit = {}
    private val json = Json { ignoreUnknownKeys = true }
    // MI: 응답 소유권과 실제 active 장부는 같은 잠금이다. 어느 잠금 안에서도 send·검증기를 부르지 않는다.
    private val miLock = Any()
    private val ledgerLock = miLock
    private val versions = java.util.IdentityHashMap<WebSocket, Long>()
    private val owners = java.util.IdentityHashMap<Pending, Owner>()
    @Volatile private var mi: MiPort? = null
    internal enum class Owner { AVAILABLE, AUTO_CLAIMED, MI_DETACHED, AUTO_FINISHED, AUTO_FAILED }
    override fun onOpen(webSocket: WebSocket, response: Response) { sockets += webSocket }
    override fun onMessage(webSocket: WebSocket, text: String) {
        if (text == "ping") { webSocket.send("""{"type":"pong"}"""); return }
        val request = try { json.decodeFromString(TopicSubscribeRequest.serializer(), text) }
        catch (caught: Throwable) { failure = caught; return }
        // Do not retain or print the wire's id_token.
        requests += Pending(webSocket, request.copy(idToken = null), now())
    }
    fun all(): List<Pending> = synchronized(requests) { requests.toList() }
    fun answer(p: Pending, refuse: Boolean): Long {
        val port = mi ?: return respond(p, refuse)
        check(port.claim(p)) { "precondition(MI):answer-not-available/${port.owner(p)}" }
        return port.settle(p) { respond(p, refuse) }
    }
    private fun respond(p: Pending, refuse: Boolean): Long {
        check(p.answered == null) { "precondition(I2):duplicate-server-answer" }
        val subscribe = p.request.type == "subscribe"
        check(subscribe || p.request.type == "unsubscribe")
        val rejected = if (subscribe && refuse && TopicCatalogue.KRX_FUTURES in p.request.topics)
            listOf(SubscriptionRejection(TopicCatalogue.KRX_FUTURES, "krx_entitlement_required")) else emptyList()
        val accepted = if (subscribe) p.request.topics.filter { t -> rejected.none { it.topic == t } }
            .map { SubscriptionAckTopic(it, p.request.requestId + "-" + it, leaseSeconds) } else emptyList()
        val removed = if (subscribe) emptyList() else p.request.topics
        val stamp = if (restateRemaining) now() else null
        // Restatements preserve the installed lease object for unrelated active topics.
        val snapshot = synchronized(ledgerLock) {
            val active = actives.getOrPut(p.socket) { linkedMapOf() }
            accepted.forEach { active[it.topic] = it }
            removed.forEach { active.remove(it) }
            versions[p.socket] = (versions[p.socket] ?: 0L) + 1
            if (stamp == null) active.values.toList() else {
                val ends = ends.getOrPut(p.socket) { hashMapOf() }
                accepted.forEach { ends[checkNotNull(it.leaseId)] = stamp + leaseSeconds * 1_000 }
                active.values.map { it.copy(leaseDurationSeconds = ((ends.getValue(checkNotNull(it.leaseId)) - stamp) / 1_000).coerceAtLeast(0)) }
            }
        }
        val ack = SubscriptionAck(p.request.requestId, p.request.type, accepted, rejected, removed, snapshot)
        validateAck(ack)
        val at = stamp ?: now()
        val payload = Json.encodeToString(SubscriptionAck.serializer(), ack).replaceFirst("{", """{"type":"subscription_ack",""")
        p.payload = payload
        if (rejected.isNotEmpty()) refusing()
        check(p.socket.send(payload)) { "precondition(I2):server-send-false" }
        p.refused = rejected.isNotEmpty()
        p.answered = at
        return at
    }
    fun repeat(p: Pending) {
        val port = mi
        if (port?.owner(p) == Owner.MI_DETACHED) {
            port.rejectRepeat()
            return
        }
        check(p.refused && p.socket.send(checkNotNull(p.payload))) { "precondition(I2):duplicate-refusal-send-false" }
    }
    fun snapshot(socket: WebSocket, topic: String) {
        check(socket.send(frame(topic))) { "precondition(I2):snapshot-send-false" }
    }
    /** MI 전용 포트를 켠다. 켠 인스턴스에서만 [answer]가 소유권을 확인한다. */
    fun enableMi(recorder: S64cMiRecorder): MiPort = synchronized(miLock) {
        check(mi == null) { "precondition(MI):second-enable" }
        MiPort(recorder).also { mi = it }
    }

    internal inner class MiPort(private val recorder: S64cMiRecorder) {
        private var single: Single? = null

        /** 분리한 원 요청은 단발 송신만 보낸다. 재전송 시도는 보내지 않고 기록 문제로 남긴다. */
        internal fun rejectRepeat() { recorder.problem("WIRE/resend") }

        internal fun owner(p: Pending): Owner = synchronized(miLock) { owners[p] ?: Owner.AVAILABLE }

        internal fun claim(p: Pending): Boolean = synchronized(miLock) {
            if (p.answered != null || (owners[p] ?: Owner.AVAILABLE) != Owner.AVAILABLE) false
            else { owners[p] = Owner.AUTO_CLAIMED; true }
        }

        internal fun settle(p: Pending, block: () -> Long): Long = try {
            block().also { synchronized(miLock) { owners[p] = Owner.AUTO_FINISHED } }
        } catch (failure: Throwable) {
            synchronized(miLock) { owners[p] = Owner.AUTO_FAILED }
            throw failure
        }

        /** 일반 응답. 이미 분리됐거나 다른 경로가 가져간 Pending이면 null이고 아무것도 보내지 않는다. */
        fun answerAuto(p: Pending, refuse: Boolean): Long? =
            if (!claim(p)) null else settle(p) { respond(p, refuse) }

        /** 일반 미응답 검사 대상. 분리한 원 요청은 단발 결과로 따로 판정한다. */
        fun remaining(): List<Pending> = all().filter { p ->
            p.answered == null && synchronized(miLock) { owners[p] } != Owner.MI_DETACHED
        }

        /** 원 요청을 자동 응답에서 떼어 단발 송신 하나만 발급한다. 실패하면 아무것도 바꾸지 않는다. */
        fun detach(p: Pending, expected: S64cMiEvidence.Order): Single = synchronized(miLock) {
            synchronized(requests) { detachRegistered(p, expected) }
        }

        /** 등록 유일성 확인부터 소유권 전이까지 등록이 끼어들 수 없다. */
        private fun detachRegistered(p: Pending, expected: S64cMiEvidence.Order): Single {
            check(mi === this) { "precondition(MI):inactive-port" }
            check(single == null) { "precondition(MI):second-detach" }
            check(requests.any { it === p }) { "precondition(MI):unregistered-pending" }
            val same = requests.count { it.request.requestId == p.request.requestId }
            check(same == 1) { "precondition(MI):duplicate-request-id" }
            check(p.answered == null && (owners[p] ?: Owner.AVAILABLE) == Owner.AVAILABLE) {
                "precondition(MI):not-available/${owners[p]}"
            }
            check(expected.id == p.request.requestId && expected.operation == p.request.type &&
                expected.topics == p.request.topics.toSet() && expected.topics.size == p.request.topics.size &&
                expected.wire.server == recorder.ref(p.socket)) { "precondition(MI):order-mismatch" }
            val order = expected.copy(topics = Collections.unmodifiableSet(LinkedHashSet(expected.topics)))
            val fact = S64cMiEvidence.Pending(order, recorder.ref(p))
            val issued = Single(p, fact)
            owners[p] = Owner.MI_DETACHED
            single = issued
            recorder.point(Kind.DETACH, fact)
            return issued
        }

        internal inner class Single internal constructor(val pending: Pending, private val fact: S64cMiEvidence.Pending) {
            private inner class Prepared(val payload: String, val accepted: List<SubscriptionAckTopic>,
                val version: Long, val ack: S64cMiEvidence.Ack)
            @Volatile private var prepared: Prepared? = null
            private var prepareStarted = false
            @Volatile var state: Send = Send.NOT_TRIED
                private set
            @Volatile var attempts = 0
                private set
            /** 실제 호출 전에 멈춘 이유. 실제 호출 뒤에는 바뀌지 않는다. */
            @Volatile var stopReason: String? = null
                private set
            @Volatile var sendFailure: Throwable? = null
                private set

            /** 실제 active 장부에서 K를 그대로 두고 G만 갱신한 거절 ACK를 만든다. 원 Pending과 장부는 바꾸지 않는다. */
            fun prepare(): S64cMiEvidence.Ack {
                synchronized(miLock) {
                    check(single === this && owners[pending] == Owner.MI_DETACHED) {
                        "precondition(MI):unissued-single"
                    }
                    check(!prepareStarted) { "precondition(MI):second-prepare" }
                    prepareStarted = true
                }
                return try {
                    prepareAck().also { prepared = it }.ack
                } catch (failure: Throwable) {
                    recorder.problem("WIRE/prepare", failure)
                    throw failure
                }
            }

            private fun prepareAck(): Prepared {
                val h = recorder.header
                val req = pending.request
                check(all().count { it.request.requestId == req.requestId } == 1) {
                    "precondition(MI):duplicate-request-id"
                }
                check(req.type == "subscribe" && req.topics.size == h.general.size + 1 &&
                    req.topics.toSet() == h.general + h.k) { "precondition(MI):request-topics" }
                val (ledger, version) = synchronized(ledgerLock) {
                    LinkedHashMap(actives[pending.socket] ?: linkedMapOf()) to (versions[pending.socket] ?: 0L)
                }
                val k = checkNotNull(ledger[h.k]) { "precondition(MI):no-active-k" }
                check(!k.leaseId.isNullOrBlank() && (k.leaseDurationSeconds ?: 0L) > 0L) { "precondition(MI):k-lease" }
                // 원 FIRST가 설치한 K 임대가 지금도 장부의 K다. 다른 경로가 K를 바꿨다면 준비하지 않는다.
                val first = recorder.prefix().events.singleOrNull { it.kind == Kind.FIRST }?.data
                check(first is S64cMiEvidence.First && first.lease == k.leaseId) { "precondition(MI):first-k-lease" }
                val rejected = listOf(SubscriptionRejection(h.k, "krx_entitlement_required"))
                val accepted = req.topics.filter { it != h.k }
                    .map { SubscriptionAckTopic(it, req.requestId + "-" + it, leaseSeconds) }
                accepted.forEach { ledger[it.topic] = it }
                val active = ledger.values.toList()
                check(active.map { it.topic }.distinct().size == active.size &&
                    active.all { !it.leaseId.isNullOrBlank() && (it.leaseDurationSeconds ?: 0L) > 0L }) {
                    "precondition(MI):active-ledger"
                }
                val ack = SubscriptionAck(req.requestId, req.type, accepted, rejected, emptyList(), active)
                validateAck(ack)
                val payload = Json.encodeToString(SubscriptionAck.serializer(), ack)
                    .replaceFirst("{", """{"type":"subscription_ack",""")
                // 실제로 보낼 문자열을 독립적으로 다시 읽어 판독기의 SEND/payload 조건과 대조한다.
                val decoded = json.decodeFromString(SubscriptionAck.serializer(), payload)
                check(decoded == ack && decoded.removedTopics.isEmpty() &&
                    decoded.acceptedTopics.map { it.topic }.toSet() == h.general &&
                    decoded.activeSubscriptions.map { it.topic }.toSet() == h.general + h.k) {
                    "precondition(MI):ack-payload"
                }
                val e = S64cMiEvidence.Ack(
                    fact, S64cMiRecorder.digest(payload),
                    Collections.unmodifiableSet(decoded.acceptedTopics.mapTo(linkedSetOf()) { it.topic }),
                    Collections.unmodifiableMap(decoded.rejectedTopics.associate { it.topic to it.error }),
                    Collections.unmodifiableMap(decoded.activeSubscriptions.associate { it.topic to it.leaseId!! })
                )
                return Prepared(payload, decoded.acceptedTopics, version, e)
            }

            /**
             * 단 한 번의 실제 송신. 호출자 선검사 뒤, 소유권·장부 버전 확인과 기록기의 송신 허가(접두 판독·기록 상태·gate·
             * 두 기한)와 시도 확정·SEND 기록을 한 잠금 구간에서 한다. SEND 기록 뒤에는 호출을 건너뛰는 분기가 없다.
             * 결과 상태는 결과 사건 기록보다 먼저 확정한다. 재호출은 socket을 부르지 않고 기록 문제로 남긴다.
             */
            fun sendOnce(limitNs: Long, gate: () -> S64cMiEvidence.Gate?, beforeCall: () -> Boolean): Send {
                if (attempts != 0 || state != Send.NOT_TRIED || stopReason != null) {
                    recorder.problem("WIRE/resend")
                    return state
                }
                val ready = prepared ?: return halt("unprepared")
                val v = recorder.preflight()
                if (!v.notTried()) return halt("prefix:${v.code}")
                val atGate = try {
                    if (!beforeCall()) return halt("site")
                    gate()
                } catch (failure: Throwable) {
                    recorder.problem("WIRE/site", failure)
                    return halt("site")
                }
                synchronized(miLock) {
                    if (attempts != 0 || state != Send.NOT_TRIED || stopReason != null) {
                        recorder.problem("WIRE/resend")
                        return state
                    }
                    if (single !== this || owners[pending] != Owner.MI_DETACHED) return halt("owner")
                    if ((versions[pending.socket] ?: 0L) != ready.version) return halt("ledger")
                    recorder.recordSend(ready.ack, atGate, limitNs) {
                        when {
                            attempts != 0 || state != Send.NOT_TRIED || stopReason != null -> {
                                recorder.problem("WIRE/resend")
                                "resend"
                            }
                            single !== this || owners[pending] != Owner.MI_DETACHED -> "owner"
                            (versions[pending.socket] ?: 0L) != ready.version -> "ledger"
                            else -> {
                                attempts = 1
                                state = Send.IN_PROGRESS
                                null
                            }
                        }
                    }?.let { return halt(it) }
                }
                val ok = try {
                    pending.socket.send(ready.payload)
                } catch (failure: Throwable) {
                    sendFailure = failure
                    state = Send.THROW
                    recorder.point(Kind.SEND_THROW, fact)
                    return state
                }
                if (!ok) {
                    state = Send.FALSE
                    recorder.point(Kind.SENT_FALSE, fact)
                    return state
                }
                state = Send.TRUE
                val ledgerRaced = synchronized(ledgerLock) {
                    val version = versions[pending.socket] ?: 0L
                    if (version != ready.version) {
                        true
                    } else {
                        val active = actives.getOrPut(pending.socket) { linkedMapOf() }
                        ready.accepted.forEach { active[it.topic] = it }
                        versions[pending.socket] = version + 1
                        false
                    }
                }
                if (ledgerRaced) recorder.problem("WIRE/ledger-race")
                pending.payload = ready.payload
                pending.refused = true
                recorder.point(Kind.SENT_TRUE, fact)
                pending.answered = try {
                    now()
                } catch (failure: Throwable) {
                    recorder.problem("WIRE/answered-clock", failure)
                    return state
                }
                recorder.point(Kind.ANSWERED, fact)
                return state
            }

            /** 실제 호출 전 멈춤만 이유를 남긴다. 현재 상태를 그대로 돌려준다. */
            private fun halt(reason: String): Send = synchronized(miLock) {
                if (attempts == 0 && stopReason == null) stopReason = reason
                state
            }
        }
    }

    fun frame(topic: String): String {
        val stamp = kotlinx.datetime.Clock.System.now().toString()
        val asset = topic.removePrefix("fx:")
        return when (topic) {
            TopicCatalogue.KRX_FUTURES -> """{"type":"snapshot","version":1,"topic":"$topic","data":{"usd_krw_futures":{"source":"krx","asset":"usd-krw-futures","rate":1555.0,"timestamp":"$stamp"}}}"""
            "usdt:krw" -> """{"type":"snapshot","version":1,"topic":"usdt:krw","data":{"usdt_krw":[{"source":"upbit","asset":"usdt-krw","rate":1555.0,"timestamp":"$stamp"}],"usd_krw_banks":[{"source":"kb","asset":"usd-krw","rate":1555.0,"timestamp":"$stamp"}]}}"""
            "dxy:spot" -> """{"type":"snapshot","version":1,"topic":"dxy:spot","data":{"dxy":{"rate":99.0,"timestamp":"$stamp","source":"investing"}}}"""
            else -> """{"type":"snapshot","version":1,"topic":"$topic","data":{"banks":[{"source":"kb","asset":"$asset","rate":1555.0,"timestamp":"$stamp"}]}}"""
        }
    }
}
