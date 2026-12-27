package com.jay.fxi.budget

import com.jay.fxi.budget.S64cI2Wire.Pending as ServerPending
import com.jay.fxi.budget.S64cMiEvidence.*
import com.jay.fxi.budget.S64cMiEvidence.Kind.*
import com.jay.fxi.data.remote.DecodedTopicFrame
import com.jay.fxi.data.remote.TopicFrameDecoder
import com.jay.fxi.data.remote.dto.TopicSubscribeRequest
import java.util.IdentityHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.Job
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString

/** 실행마다 새 peer 하나. client·server의 실제 객체는 FIRST의 성공한 양단 요청으로만 결속한다. */
internal class S64cMiSockets(private val recorder: S64cMiRecorder, private val peer: S64cI2Wire) {
    companion object {
        val kinds = setOf(FACTORY, CALLBACK, ENCODE, CLIENT_SEND, PENDING, DETACH, SEND, SENT_TRUE,
            SENT_FALSE, SEND_THROW, ANSWERED, RECEIVE, DECODE, LISTENER_DONE, WIRE_ERROR, UNSUBSCRIBE,
            UNANSWERED, CANCEL, DELEGATE, DELEGATED, CLIENT_TERM, SERVER_TERM)
    }
    private val port = peer.enableMi(recorder)
    private val lock = Any()
    private val json = Json { ignoreUnknownKeys = true }
    private val active = AtomicInteger()
    private val raw = mutableMapOf<Kind, Int>()
    private val clients = mutableListOf<RecordingSocket>()
    private val servers = IdentityHashMap<WebSocket, Boolean>()
    private val registered = IdentityHashMap<ServerPending, Boolean>()
    private val sent = mutableListOf<Attempt>()
    private val encodes = mutableListOf<Encoding>()
    private val unsubscribes = mutableMapOf<RequestKey, MutableSet<String>>()
    private val closing = mutableListOf<Pair<Int, Int>>()
    fun closings(): List<Pair<Int, Int>> = synchronized(lock) { closing.toList() }
    private val contexts = ThreadLocal<Call>()
    private val received = mutableListOf<Call>()
    private var first: RecordingSocket? = null
    private var server: WebSocket? = null
    private var wire: Wire? = null
    private var expected: String? = null
    private var target: ServerPending? = null
    private var single: S64cI2Wire.MiPort.Single? = null
    private var encodedMark: S64cMiRecorder.Mark? = null
    private var closed = false
    @Volatile private var cleanup = false

    /** F3는 원 live·공유 셀·실제 스택을 동기 판독한다. queue 판독은 CANCEL 자리 확보 직후다. */
    @Volatile var cancelFact: ((Wire, Job?, Array<StackTraceElement>) -> Cancel)? = null
    @Volatile var delegated: ((Event) -> Unit)? = null
    @Volatile var decoded: ((WebSocket, DecodedTopicFrame) -> Unit)? = null

    private data class RequestKey(val id: String, val operation: String, val topics: List<String>) {
        constructor(r: TopicSubscribeRequest) : this(r.requestId, r.type, r.topics.toList())
        fun order(w: Wire) = Order(w, id, operation, topics.toSet())
    }
    private class Encoding(val key: RequestKey, val job: Job?)
    private class Attempt(val subject: Any, val key: RequestKey?) {
        var result: Boolean? = null
        var reported = false
    }
    private class Call(val client: WebSocket, val digest: String, val requestId: String?) {
        var text: Text? = null
        var frame: DecodedTopicFrame? = null
        var returned = false
    }
    private fun hit(k: Kind) { raw[k] = (raw[k] ?: 0) + 1 }
    private fun id(x: Any) = recorder.ref(x)
    private fun errorAt(subject: Any) {
        hit(WIRE_ERROR)
        recorder.point(WIRE_ERROR, Ref(id(subject)))
    }
    private fun note(block: () -> Unit) {
        if (cleanup) return
        try {
            synchronized(lock) {
                if (cleanup) return
                if (closed) recorder.problem("WIRE/late") else block()
            }
        } catch (t: Throwable) {
            recorder.problem("WIRE/observer", t)
        }
    }
    private inline fun <T> during(block: () -> T): T {
        active.incrementAndGet()
        try { return block() } finally { active.decrementAndGet() }
    }

    /** 이 경로로 일반 응답·repeat·snapshot을 전부 보낸다. MI 단발은 실물 상태로 별도 감사한다. */
    private fun <T> other(subject: Any, block: () -> T): T = during {
        val a = Attempt(subject, null)
        note { sent += a }
        try {
            block().also { note { a.result = true } }
        } catch (t: Throwable) {
            note { a.result = false; report(a) }
            throw t
        }
    }
    fun answerAuto(p: ServerPending, refuse: Boolean): Long? = other(p) { port.answerAuto(p, refuse) }
    fun repeat(p: ServerPending) = other(p) { peer.repeat(p) }
    fun snapshot(socket: WebSocket, topic: String) = other(socket) { peer.snapshot(socket, topic) }
    private fun report(a: Attempt) {
        if (!a.reported) { a.reported = true; errorAt(a.subject) }
    }

    private fun unsubscribe(key: RequestKey, stage: String, job: Job?, endpoint: WebSocket? = null) {
        if (key.operation != "unsubscribe") return
        val stages = unsubscribes.getOrPut(key) { linkedSetOf() }
        if (!stages.add(stage)) errorAt(key)
        if (stages.size == 1) {
            hit(UNSUBSCRIBE)
            // encode 시점만으로는 어느 연결인지 알 수 없다. 미상 endpoint를 원 연결로 채우지 않는다.
            val w = wire?.takeIf { endpoint != null && (endpoint === first || endpoint === server) }
            recorder.point(UNSUBSCRIBE, w?.let { key.order(it) }, job)
        }
    }

    /** typed prepare 정상 반환 시에만 지정한다. 실제 encoder 정상 반환에 ENCODE 자리를 남긴다. */
    fun expectTarget(requestId: String) = synchronized(lock) {
        check(wire != null && expected == null && requestId.isNotBlank() && encodes.none { it.key.id == requestId })
        expected = requestId
    }
    fun encode(request: TopicSubscribeRequest, job: Job?, original: (TopicSubscribeRequest) -> String): String =
        during {
            val text = try { original(request) } catch (t: Throwable) {
                note {
                    unsubscribe(RequestKey(request), "encode", job)
                    errorAt(request.requestId)
                }
                throw t
            }
            encoded(request, job)
            text
        }
    fun encoded(request: TopicSubscribeRequest, job: Job?) = note {
        val key = RequestKey(request)
        encodes += Encoding(key, job)
        unsubscribe(key, "encode", job)
        if (key.id == expected) {
            hit(ENCODE)
            check(encodedMark == null)
            encodedMark = recorder.mark(ENCODE, job)
        }
    }

    fun factory(original: WebSocket.Factory): WebSocket.Factory = object : WebSocket.Factory {
        override fun newWebSocket(request: Request, listener: WebSocketListener): WebSocket = during {
            val x = RecordingSocket()
            note { clients += x }
            val actual = try { original.newWebSocket(request, ClientListener(x, listener)) }
            catch (t: Throwable) { note { errorAt(x) }; throw t }
            x.bind(actual, false)
            x
        }
    }

    private inner class RecordingSocket : WebSocket {
        @Volatile private var actual: WebSocket? = null
        var factoryMark: S64cMiRecorder.Mark? = null
        var callbackMark: S64cMiRecorder.Mark? = null
        var callback = false
        var returned = false
        fun delegate() = checkNotNull(actual)
        fun bind(socket: WebSocket, fromCallback: Boolean) {
            synchronized(lock) {
                if (actual == null) actual = socket
                note {
                    if (actual !== socket) errorAt(this)
                    if (fromCallback && callback) return@note
                    val original = clients.firstOrNull() === this
                    if (fromCallback) {
                        callback = true
                        if (original) { hit(CALLBACK); callbackMark = recorder.mark(CALLBACK) }
                    } else {
                        returned = true
                        if (original) { hit(FACTORY); factoryMark = recorder.mark(FACTORY) }
                    }
                }
            }
        }

        override fun request() = delegate().request()
        override fun queueSize() = delegate().queueSize()
        override fun close(code: Int, reason: String?) = delegate().close(code, reason)
        override fun send(bytes: ByteString) = sendObserved(this, null) { delegate().send(bytes) }
        override fun send(text: String): Boolean {
            val key = if (text == "ping") null else try {
                RequestKey(json.decodeFromString(TopicSubscribeRequest.serializer(), text))
            } catch (t: Throwable) { note { errorAt(this) }; null }
            return sendObserved(this, key) { delegate().send(text) }
        }

        override fun cancel() {
            val frames = Thread.currentThread().stackTrace
            during {
                val job = S64cCurrentCoroutine.job()
                var original: Wire? = null
                var mark: S64cMiRecorder.Mark? = null
                note {
                    if (this === first) {
                        original = checkNotNull(wire)
                        hit(CANCEL)
                        mark = recorder.mark(CANCEL, job)
                    } else errorAt(this)
                }
                val w = original
                if (w != null) {
                    try {
                        val fact = checkNotNull(cancelFact).invoke(w, job, frames)
                        recorder.bind(checkNotNull(mark), fact)
                    } catch (t: Throwable) { recorder.problem("WIRE/cancel", t) }
                    note { hit(DELEGATE); recorder.point(DELEGATE, w, job) }
                }
                try { delegate().cancel() } catch (t: Throwable) { note { errorAt(this) }; throw t }
                if (w != null) {
                    var event: Event? = null
                    note { hit(DELEGATED); event = recorder.point(DELEGATED, w, job) }
                    try { event?.let { delegated?.invoke(it) } }
                    catch (t: Throwable) { recorder.problem("WIRE/delegated", t) }
                }
            }
        }
    }

    private fun sendObserved(subject: WebSocket, key: RequestKey?, send: () -> Boolean): Boolean = during {
        val a = Attempt(subject, key)
        note {
            sent += a
            if (key != null) unsubscribe(key, "client", S64cCurrentCoroutine.job(), subject)
        }
        val result = try { send() } catch (t: Throwable) {
            note { a.result = false; report(a) }
            throw t
        }
        note {
            a.result = result
            if (!result) report(a)
            if (result && key != null && key.id == expected) {
                hit(CLIENT_SEND)
                check(subject === first)
                recorder.point(CLIENT_SEND, key.order(checkNotNull(wire)), S64cCurrentCoroutine.job())
            }
        }
        result
    }

    private inner class ClientListener(val x: RecordingSocket, val inner: WebSocketListener) : WebSocketListener() {
        override fun onOpen(webSocket: WebSocket, response: Response) = during {
            x.bind(webSocket, true)
            inner.onOpen(x, response)
        }
        override fun onMessage(webSocket: WebSocket, bytes: ByteString) = during {
            x.bind(webSocket, true)
            inner.onMessage(x, bytes)
        }
        override fun onMessage(webSocket: WebSocket, text: String) = during {
            x.bind(webSocket, true)
            val previous = contexts.get()
            // 식별자만 읽는다. Frame과 ACK 사실의 유일한 자료는 아래 원 decoder의 반환이다.
            val requestId = runCatching {
                ((json.parseToJsonElement(text) as? JsonObject)?.get("request_id") as? JsonPrimitive)?.content
            }.getOrNull()
            val call = Call(x, S64cMiRecorder.digest(text), requestId)
            contexts.set(call)
            try {
                note {
                    received += call
                    if (requestId != null && requestId == expected) {
                        hit(RECEIVE)
                        check(x === first && target != null)
                        call.text = Text(checkNotNull(wire), requestId, call.digest, id(call))
                        recorder.point(RECEIVE, call.text)
                    }
                }
                inner.onMessage(x, text)
                note {
                    call.returned = true
                    call.text?.let {
                        hit(LISTENER_DONE)
                        recorder.point(LISTENER_DONE, it)
                    }
                }
            } finally {
                if (previous == null) contexts.remove() else contexts.set(previous)
            }
        }
        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) = during {
            x.bind(webSocket, true)
            note { closing += id(webSocket) to code }
            inner.onClosing(x, code, reason)
        }
        override fun onClosed(webSocket: WebSocket, code: Int, reason: String) = during {
            x.bind(webSocket, true)
            terminal(CLIENT_TERM, webSocket, "onClosed", code.toString())
            inner.onClosed(x, code, reason)
        }
        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) = during {
            x.bind(webSocket, true)
            terminal(CLIENT_TERM, webSocket, "onFailure", t.javaClass.name)
            inner.onFailure(x, t, response)
        }
    }

    fun decode(original: TopicFrameDecoder, text: String): DecodedTopicFrame {
        val call = contexts.get()
        val frame = try { original.decode(text) } catch (t: Throwable) {
            note { errorAt(call ?: original) }
            throw t
        }
        note {
            val c = checkNotNull(call)
            check(c.frame == null && c.digest == S64cMiRecorder.digest(text))
            c.frame = frame
            val v = (frame as? DecodedTopicFrame.Acknowledgement)?.value
            if (c.text != null || v != null && v.requestId == expected) {
                hit(DECODE)
                val t = checkNotNull(c.text)
                val ack = checkNotNull(v)
                val p = checkNotNull(target)
                val order = RequestKey(p.request).order(t.wire)
                check(t.id == ack.requestId && order.operation == ack.operation && ack.removedTopics.isEmpty())
                val fact = Ack(Pending(order, id(p)), c.digest, ack.acceptedTopics.map { it.topic }.toSet(),
                    ack.rejectedTopics.associate { it.topic to it.error },
                    ack.activeSubscriptions.associate { it.topic to checkNotNull(it.leaseId) })
                check(fact.accepted.size == ack.acceptedTopics.size && fact.rejected.size == ack.rejectedTopics.size &&
                    fact.leases.size == ack.activeSubscriptions.size)
                recorder.point(DECODE, Frame(t, id(frame), id(ack), fact))
            }
        }
        if (!cleanup && call != null) try { decoded?.invoke(call.client, frame) }
        catch (t: Throwable) { recorder.problem("WIRE/frameHook", t) }
        return frame
    }

    private fun terminal(kind: Kind, socket: WebSocket, callback: String, detail: String) = note {
        val endpoint = if (kind == CLIENT_TERM) first?.delegate() else server
        if (socket === endpoint) {
            hit(kind)
            recorder.point(kind, Terminal(id(socket), callback, detail))
        } else errorAt(socket)
    }

    private inner class PongAudit(val real: WebSocket) : WebSocket by real {
        override fun send(text: String) = sendObserved(real, null) { real.send(text) }
    }
    fun serverListener(): WebSocketListener = ServerListener()
    private inner class ServerListener : WebSocketListener() {
        override fun onOpen(webSocket: WebSocket, response: Response) = during {
            note { if (servers.put(webSocket, true) != null) errorAt(webSocket) }
            peer.onOpen(webSocket, response)
        }
        override fun onMessage(webSocket: WebSocket, text: String) = during {
            if (text == "ping") peer.onMessage(PongAudit(webSocket), text)
            else {
                // 일반 요청의 Pending은 실물 socket이다. 등록과 PENDING 사이에 pump가 선점하지 못한다.
                synchronized(peer.requests) {
                    val n = peer.requests.size
                    peer.onMessage(webSocket, text)
                    note {
                        check(peer.requests.size == n + 1)
                        val p = peer.requests[n]
                        check(p.socket === webSocket && registered.put(p, true) == null)
                        val key = RequestKey(p.request)
                        unsubscribe(key, "server", null, webSocket)
                        if (key.id == expected) {
                            hit(PENDING)
                            check(p.socket === server)
                            recorder.point(PENDING, Pending(key.order(checkNotNull(wire)), id(p)))
                        }
                    }
                }
            }
        }
        override fun onMessage(webSocket: WebSocket, bytes: ByteString) = during {
            peer.onMessage(webSocket, bytes)
        }
        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) = during {
            note { closing += id(webSocket) to code }
            peer.onClosing(webSocket, code, reason)
        }
        override fun onClosed(webSocket: WebSocket, code: Int, reason: String) = during {
            terminal(SERVER_TERM, webSocket, "onClosed", code.toString())
            peer.onClosed(webSocket, code, reason)
        }
        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) = during {
            terminal(SERVER_TERM, webSocket, "onFailure", t.javaClass.name)
            peer.onFailure(webSocket, t, response)
        }
    }

    private fun matched(p: ServerPending): RecordingSocket {
        val key = RequestKey(p.request)
        check(p in registered && p.socket in servers && key.topics.distinct().size == key.topics.size)
        val a = sent.single { it.key?.id == key.id }
        check(a.result == true && a.key == key && encodes.single { it.key.id == key.id }.key == key)
        return clients.single { it === a.subject && it.callback && it.returned }
    }
    fun bindOriginal(pending: ServerPending): Wire {
        check(peer.all().single { it.request.requestId == pending.request.requestId } === pending)
        return synchronized(lock) {
            val x = matched(pending)
            check(wire == null && x === clients.first() && pending.request.type == "subscribe")
            first = x
            server = pending.socket
            val w = Wire(id(x), id(x.delegate()), id(pending.socket))
            recorder.bind(checkNotNull(x.factoryMark), w)
            recorder.bind(checkNotNull(x.callbackMark), w)
            wire = w
            w
        }
    }

    /** 실제 typed ENCODE와 Pending을 대조하고 F2a의 분리 핸들을 그대로 반환한다. */
    fun bindTarget(pending: ServerPending, renewal: Renewal): S64cI2Wire.MiPort.Single {
        synchronized(lock) {
            val key = RequestKey(pending.request)
            check(target == null && key.id == expected && pending.socket === server && matched(pending) === first &&
                key.order(checkNotNull(wire)) == renewal.order)
            val job = checkNotNull(encodes.single { it.key == key }.job)
            val parent = if (job.javaClass.name == S64cMiRecorder.TIMEOUT)
                (S64cAssembly.field(job, "uCont") as? kotlin.coroutines.Continuation<*>)?.context?.get(Job) else null
            check(id(job) == renewal.cmd.owner || parent?.let(::id) == renewal.cmd.owner)
            recorder.bind(checkNotNull(encodedMark), renewal)
            target = pending
        }
        val issued = port.detach(pending, renewal.order)
        synchronized(lock) { single = issued }
        return issued
    }

    /** F3가 새 FIRST의 실제 ACK value 및 wrapper를 얻는 경계. 원 응답과 같은 참조 사슬을 확인한다. */
    fun firstAck(p: ServerPending): Pair<Wire, DecodedTopicFrame.Acknowledgement> = synchronized(lock) {
        val x = matched(p)
        val c = received.single { it.client === x && it.requestId == p.request.requestId }
        val f = c.frame as DecodedTopicFrame.Acknowledgement
        check(c.returned && c.digest == S64cMiRecorder.digest(checkNotNull(p.payload)) &&
            f.value.requestId == p.request.requestId && f.value.operation == "subscribe" &&
            f.value.rejectedTopics.isEmpty() && f.value.removedTopics.isEmpty() &&
            f.value.acceptedTopics.map { it.topic }.sorted() == p.request.topics.sorted())
        Wire(id(x), id(x.delegate()), id(p.socket)) to f
    }

    private val unanswered = IdentityHashMap<ServerPending, Boolean>()
    fun auditOtherSends() = synchronized(lock) {
        sent.filter { it.result != true }.forEach(::report)
        if (peer.failure != null) errorAt(peer)
        if (received.any { !it.returned || it.frame == null }) errorAt(received)
        if (clients.any { !it.callback || !it.returned }) errorAt(clients)
        Unit
    }

    fun auditPending() {
        val all = peer.all()
        val owners = all.map { it to port.owner(it) }
        synchronized(lock) {
            if (registered.size != all.size || all.map { it.request.requestId }.distinct().size != all.size ||
                all.none { it === target }) errorAt(peer)
            for ((p, status) in owners) {
                if (runCatching { matched(p) }.isFailure) errorAt(p)
                if (p === target && status == S64cI2Wire.Owner.MI_DETACHED) continue
                if (p.answered == null && unanswered.put(p, true) == null) {
                    hit(UNANSWERED)
                    val x = runCatching { matched(p) }.getOrNull()
                    val w = x?.let { Wire(id(it), id(it.delegate()), id(p.socket)) }
                    recorder.point(UNANSWERED, w?.let { Pending(RequestKey(p.request).order(it), id(p)) })
                }
                if (status != S64cI2Wire.Owner.AUTO_FINISHED || p !in registered) errorAt(p)
            }
            for (a in sent) {
                val key = a.key ?: continue
                if (a.result == true && all.count { RequestKey(it.request) == key } != 1) report(a)
            }
        }
    }

    internal fun closeWindow(owner: S64cMiRecorder, fresh: S64cMiAudit.AckPath?): Map<Kind, Int> {
        check(owner === recorder)
        auditPending()
        auditOtherSends()
        val issued = synchronized(lock) { single }
        val detached = issued != null && port.owner(issued.pending) == S64cI2Wire.Owner.MI_DETACHED
        val all = peer.all()
        return synchronized(lock) {
            check(!closed && !cleanup)
            closed = true
            if (active.get() != 0) recorder.problem("WIRE/busy")
            val s = single
            if (s == null || issued !== s || s.pending !== target || !detached) {
                recorder.problem("WIRE/target")
                return@synchronized emptyMap()
            }
            val state = s.state
            if (state == Send.NOT_TRIED || state == Send.IN_PROGRESS || s.attempts != 1)
                recorder.problem("WIRE/unfinished")
            val pathOk = runCatching {
                val path = checkNotNull(fresh)
                val p = all.single { it.request.requestId == path.order.id }
                val (w, f) = firstAck(p)
                val client = matched(p)
                val job = checkNotNull(encodes.single { it.key.id == path.order.id }.job)
                client !== first && p.socket !== server && RequestKey(p.request).order(w) == path.order &&
                    id(f.value) == path.ack && id(job) == path.command.owner &&
                    job.isCompleted && !job.isCancelled && registered.size == all.size
            }.getOrDefault(false)
            if (!pathOk) recorder.problem("WIRE/fresh")
            raw[DETACH] = 1
            raw[SEND] = s.attempts
            raw[ANSWERED] = if (s.pending.answered == null) 0 else 1
            when (state) {
                Send.TRUE -> hit(SENT_TRUE)
                Send.FALSE -> hit(SENT_FALSE)
                Send.THROW -> hit(SEND_THROW)
                else -> Unit
            }
            if (clients.size != 2 || servers.size != 2 || received.none { it.frame is DecodedTopicFrame.Acknowledgement })
                recorder.problem("WIRE/coverage")
            kinds.associateWith { raw[it] ?: 0 }
        }
    }

    /** 감사 종료 뒤 실제 cleanup 진입 직전에만 전환한다. 위임은 유지한다. */
    fun beginCleanup() { synchronized(lock) { cleanup = true } }
}
