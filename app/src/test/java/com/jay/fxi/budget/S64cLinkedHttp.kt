package com.jay.fxi.budget

import com.jay.fxi.data.remote.AuthRequestTag
import com.jay.fxi.data.remote.AuthenticatedApiService
import com.jay.fxi.data.remote.TopicCatalogue
import java.util.IdentityHashMap
import kotlinx.coroutines.currentCoroutineContext
import okhttp3.Call
import okhttp3.Request
import okhttp3.ResponseBody
import retrofit2.Response
import retrofit2.http.GET
import retrofit2.http.Query
import retrofit2.http.Streaming
import retrofit2.http.Tag

/** AuthRequestTag와 별도 타입인 시험 tag. credential/header/query로 변환하지 않는다. */
internal class S64cCallLink(val fetch: S64cFetchLink?, val issue: S64cIssueLink?)

/** 원 buffering/streaming 경계를 명시적으로 고른다. topic endpoint에는 Streaming을 추가하지 않는다. */
internal interface S64cLinkedEndpoints {
    @GET("api/entitlements")
    suspend fun bufferedEntitlements(
        @Tag auth: AuthRequestTag,
        @Query("fresh_premium") freshPremium: Boolean?,
        @Tag fetch: S64cFetchLink
    ): Response<ResponseBody>

    @Streaming
    @GET("api/entitlements")
    suspend fun streamingEntitlements(
        @Tag auth: AuthRequestTag,
        @Query("fresh_premium") freshPremium: Boolean?,
        @Tag fetch: S64cFetchLink
    ): Response<ResponseBody>

    @GET("api/v2/topics/snapshot")
    suspend fun topicSnapshot(
        @Tag auth: AuthRequestTag,
        @Query("topic") topic: String,
        @Tag issue: S64cIssueLink
    ): Response<ResponseBody>
}

internal class S64cLinkedApi(
    private val original: AuthenticatedApiService,
    private val linked: S64cLinkedEndpoints,
    private val trace: S64cObservation,
    private val streamingEntitlements: Boolean,
    private val requireKrxIssue: Boolean = false
) : AuthenticatedApiService by original {
    override suspend fun getEntitlements(auth: AuthRequestTag, freshPremium: Boolean?): Response<ResponseBody> {
        val link = currentCoroutineContext()[S64cFetchLink]
            ?: trace.fail("precondition(K1j):query-exchange-original-job-join:missing-service-fetch-tag")
        if (link.trace !== trace)
            trace.fail("precondition(K1j):query-exchange-original-job-join:foreign-service-fetch-tag")
        return if (streamingEntitlements) linked.streamingEntitlements(auth, freshPremium, link)
        else linked.bufferedEntitlements(auth, freshPremium, link)
    }

    override suspend fun getTopicSnapshot(auth: AuthRequestTag, topic: String): Response<ResponseBody> {
        val link = currentCoroutineContext()[S64cIssueLink]
        if (link == null) {
            if (requireKrxIssue && topic == TopicCatalogue.KRX_FUTURES)
                trace.fail("precondition(D19):original-issue-exchange-direct-join:missing-service-issue-tag")
            return original.getTopicSnapshot(auth, topic)
        }
        if (link.trace !== trace)
            trace.fail("precondition(D19):original-issue-exchange-direct-join:foreign-service-issue-tag")
        return linked.topicSnapshot(auth, topic, link)
    }
}

/** Call.Factory와 REC allocation이 같은 row-local 인스턴스를 쓴다. synthetic Exchange를 만들지 않는다. */
internal class S64cLinkedCalls(
    private val original: Call.Factory,
    private val trace: S64cObservation,
    private val requireQueryTags: Boolean = true,
    private val requireKrxIssue: Boolean = false,
    private val exposeAllocation: Boolean = false
) : Call.Factory {
    class ExchangeLink(
        val exchange: SendRecorder.Exchange, val request: Request, val callLink: S64cCallLink,
        val originalCall: Call, val ordinal: Int
    )
    private val lock = Any()
    private val calls = IdentityHashMap<S64cCallLink, Call>()
    private val ordinals = IdentityHashMap<S64cCallLink, Int>()
    private val exchanges = IdentityHashMap<SendRecorder.Exchange, ExchangeLink>()
    private val followingInterceptor = IdentityHashMap<Thread, ExchangeLink>()

    override fun newCall(request: Request): Call {
        val fetch = request.tag(S64cFetchLink::class.java)
        val issue = request.tag(S64cIssueLink::class.java)
        if (fetch == null && issue == null) return original.newCall(request)
        if (fetch != null && issue != null)
            trace.fail("precondition(D19):original-issue-exchange-direct-join:two-context-links")
        if (fetch?.trace?.let { it !== trace } == true || issue?.trace?.let { it !== trace } == true)
            trace.fail("precondition(D19):original-issue-exchange-direct-join:foreign-call-link")
        val link = S64cCallLink(fetch, issue)
        val call = original.newCall(request.newBuilder().tag(S64cCallLink::class.java, link).build())
        synchronized(lock) { calls[link] = call }
        trace.event("CALL_CREATED", link)
        return call
    }

    /** 기존 callback과 합성하며 원 callback도 정확히 한 번 부른다. restore는 HTTP 종료 후에만 한다. */
    fun observe(recorder: SendRecorder): () -> Unit {
        val previous = recorder.onExchangeAllocated
        val hook: (SendRecorder.Exchange, Request) -> Unit = { exchange, request ->
            previous?.invoke(exchange, request)
            allocated(exchange, request)
        }
        recorder.onExchangeAllocated = hook
        return {
            if (recorder.onExchangeAllocated !== hook)
                trace.fail("precondition(D19):original-issue-exchange-direct-join:recorder-hook-drift")
            recorder.onExchangeAllocated = previous
        }
    }

    private fun allocated(exchange: SendRecorder.Exchange, request: Request) {
        val fetch = request.tag(S64cFetchLink::class.java)
        val issue = request.tag(S64cIssueLink::class.java)
        if (requireQueryTags && exchange.path == "/api/entitlements" && fetch == null)
            trace.fail("precondition(K1j):query-exchange-original-job-join:untagged-entitlements-exchange")
        if (requireKrxIssue && exchange.path == "/api/v2/topics/snapshot" &&
            exchange.param("topic") == TopicCatalogue.KRX_FUTURES && issue == null)
            trace.fail("precondition(D19):original-issue-exchange-direct-join:untagged-krx-exchange")
        if (fetch == null && issue == null) return
        val link = request.tag(S64cCallLink::class.java)
            ?: trace.fail("precondition(D19):original-issue-exchange-direct-join:missing-call-tag")
        if (link.fetch !== fetch || link.issue !== issue)
            trace.fail("precondition(D19):original-issue-exchange-direct-join:network-tag-drift")
        val error = synchronized(lock) {
            val call = calls[link]
            val thread = Thread.currentThread()
            when {
                exchanges.containsKey(exchange) -> "duplicate-allocation"
                call == null -> "unregistered-original-call"
                exposeAllocation && followingInterceptor.containsKey(thread) -> "unconsumed-original-allocation"
                else -> {
                    val ordinal = (ordinals[link] ?: 0) + 1
                    ordinals[link] = ordinal
                    val joined = ExchangeLink(exchange, request, link, call, ordinal)
                    exchanges[exchange] = joined
                    if (exposeAllocation) followingInterceptor[thread] = joined
                    null
                }
            }
        }
        if (error != null) trace.fail("precondition(D19):original-issue-exchange-direct-join:" + error)
        trace.event("EXCHANGE_ALLOCATED", exchange)
    }

    fun all(): List<ExchangeLink> = synchronized(lock) { exchanges.values.toList() }

    /** REC 바로 안쪽의 같은 network thread에서 원 allocation을 한 번 소비한다. Request 동일성 필수. */
    fun originalAllocation(request: Request): ExchangeLink {
        val joined = synchronized(lock) { followingInterceptor.remove(Thread.currentThread()) }
        if (joined == null || joined.request !== request)
            trace.fail("precondition(D19):original-issue-exchange-direct-join:unknown-original-request")
        return joined
    }

    fun assertNoUnconsumedAllocations() {
        val empty = synchronized(lock) { followingInterceptor.isEmpty() }
        if (!empty) trace.fail("precondition(D19):original-issue-exchange-direct-join:unconsumed-original-allocation")
    }
}
