package com.jay.fxi.budget

import com.jay.fxi.data.entitlements.EntitlementsSource
import com.jay.fxi.data.entitlements.PremiumAccessCoordinator
import com.jay.fxi.data.entitlements.QueryOrigin
import com.jay.fxi.data.entitlements.RefreshIntent
import java.util.IdentityHashMap
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ThreadContextElement
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.withContext

/** Scope에 더할 뿐 dispatcher/Job을 교체하지 않는다. 중첩 update/restore는 이전 값을 복구한다. */
internal class S64cCurrentCoroutine :
    ThreadContextElement<Job?>, AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<S64cCurrentCoroutine> {
        private val current = ThreadLocal<Job?>()
        fun job(): Job? = current.get()
    }
    override fun updateThreadContext(context: CoroutineContext): Job? =
        current.get().also { current.set(context[Job]) }
    override fun restoreThreadContext(context: CoroutineContext, oldState: Job?) {
        if (oldState == null) current.remove() else current.set(oldState)
    }
}

/** 원 객체는 메모리에만 둔다. 출력은 row-local ID와 시각/seq, enum만 사용한다. */
internal class S64cQueryStart(
    val pac: PremiumAccessCoordinator,
    val order: Long,
    val startedAt: Long,
    val origin: QueryOrigin,
    val intent: RefreshIntent,
    val reapprovalOnly: Boolean,
    val job: Job
)

internal class S64cFetchLink(val trace: S64cObservation, val query: S64cQueryStart) :
    AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<S64cFetchLink>
    @Volatile var ioJob: Job? = null
        internal set
}

/** 원 issue를 직렬 checkpoint에서 유일하게 확정한 뒤에만 만든다. 최신 issue 선택은 제공하지 않는다. */
internal class S64cIssueLink(
    val trace: S64cObservation,
    val originalIssue: Any,
    val originalLadderJob: Job
) : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<S64cIssueLink>
}

/**
 * 한 fresh row/subcase의 원 객체 registry. 완료 콜백은 registry 기록을 마친 뒤 설치된 MI 감사에 진입한다.
 * MI 관측은 동기로 실행되며 감사 잠금 → 기록기 잠금 순서를 따른다.
 */
internal class S64cObservation(val row: String, private val nowMillis: () -> Long) {
    @Volatile private var mi: S64cMiAudit? = null
    internal fun observeMi(audit: S64cMiAudit): () -> Unit {
        synchronized(this) {
            check(mi == null)
            mi = audit
        }
        return {
            synchronized(this) {
                check(mi === audit)
                mi = null
            }
        }
    }
    data class Event(
        val seq: Long, val at: Long, val kind: String, val subject: Int,
        val job: Int?, val cancelled: Boolean?, val completed: Boolean?
    )
    class JobWitness(val original: Job) {
        @Volatile var completionCallback = false
            internal set
        val done: Boolean get() = completionCallback && original.isCompleted
    }
    private val lock = Any()
    private val ids = IdentityHashMap<Any, Int>()
    private val jobs = IdentityHashMap<Job, JobWitness>()
    private val pending = IdentityHashMap<PremiumAccessCoordinator, IdentityHashMap<Job, S64cQueryStart>>()
    private val events = mutableListOf<Event>()
    private val errors = mutableListOf<String>()
    private var sequence = 0L

    private fun idLocked(value: Any): Int = ids[value] ?: (ids.size + 1).also { ids[value] = it }

    fun event(kind: String, subject: Any, job: Job? = null) {
        synchronized(lock) {
            events += Event(++sequence, nowMillis(), kind, idLocked(subject),
                job?.let(::idLocked), job?.isCancelled, job?.isCompleted)
        }
    }

    /** Read the original event registry by object identity; never infer exit from cancellation. */
    fun countEvents(kind: String, subject: Any, job: Job): Int = synchronized(lock) {
        val subjectId = ids[subject] ?: return@synchronized 0
        val jobId = ids[job] ?: return@synchronized 0
        events.count { it.kind == kind && it.subject == subjectId && it.job == jobId }
    }

    fun fail(reason: String): Nothing {
        synchronized(lock) { errors += reason }
        throw AssertionError(reason)
    }

    fun assertHealthy() {
        val failure = synchronized(lock) { errors.firstOrNull() }
        if (failure != null) throw AssertionError(failure)
    }

    fun snapshot(): List<Event> = synchronized(lock) { events.toList() }

    /** catch/classifier로 예외가 변환돼도 기록 오류가 사라지지 않는다. 정상 row 반환 전에 호출한다. */
    fun assertNoUnconsumedQueries() {
        assertHealthy()
        val empty = synchronized(lock) { pending.values.all { it.isEmpty() } }
        if (!empty) fail("precondition(K1j):query-exchange-original-job-join:unconsumed-query")
    }

    fun retain(job: Job): JobWitness {
        val witness: JobWitness
        synchronized(lock) {
            jobs[job]?.let { return it }
            witness = JobWitness(job)
            jobs[job] = witness
        }
        job.invokeOnCompletion {
            witness.completionCallback = true
            event("JOB_COMPLETION", job, job)
            mi?.observe { jobCompleted(job) }
        }
        return witness
    }

    fun requireCallbackJob(first: String): Job =
        S64cCurrentCoroutine.job() ?: fail(first + ":missing-context-job")

    suspend fun requireSuspendJob(first: String): Job {
        val context = currentCoroutineContext()
        val actual = context[Job] ?: fail(first + ":missing-job")
        // Timeout scope는 부모 continuation을 inline으로 재개한다. ThreadLocal은 아직 자식일 수 있다.
        // suspend 경계의 원 Job은 continuation에서 읽고, 동기 callback만 ThreadLocal을 사용한다.
        if (context[S64cCurrentCoroutine] == null) fail(first + ":missing-context-observer")
        return actual
    }

    /** 설치/복구는 live query 밖에서 호출한다. 기존 hook을 정확히 한 번 보존한다. */
    fun observeQueries(pac: PremiumAccessCoordinator): () -> Unit {
        val previous = pac.onQueryStartedForTest
        val hook: (Long, Long, QueryOrigin, RefreshIntent, Boolean) -> Unit = { order, at, origin, intent, only ->
            previous?.invoke(order, at, origin, intent, only)
            val first = "precondition(K1j):query-exchange-original-job-join"
            val job = requireCallbackJob(first)
            val start = S64cQueryStart(pac, order, at, origin, intent, only, job)
            mi?.observe { queryStarted(start) }
            synchronized(lock) {
                val queue = pending.getOrPut(pac) { IdentityHashMap() }
                if (queue.containsKey(job)) fail(first + ":multiple-unconsumed-starts")
                queue[job] = start
            }
            retain(job)
            event("QUERY_START", start, job)
        }
        pac.onQueryStartedForTest = hook
        return {
            if (pac.onQueryStartedForTest !== hook)
                fail("precondition(K1j):query-exchange-original-job-join:hook-drift")
            pac.onQueryStartedForTest = previous
        }
    }

    /** 원 source/classifier 전체를 IO에서 delegate한다. NonCancellable/취소 삼킴/가짜 fetch가 없다. */
    fun source(pac: () -> PremiumAccessCoordinator, original: EntitlementsSource): EntitlementsSource =
        object : EntitlementsSource by original {
            override suspend fun fetch(freshPremium: Boolean) = linked { original.fetch(freshPremium) }

            override suspend fun fetchAs(owner: com.jay.fxi.data.auth.AuthIdentityFence, freshPremium: Boolean) =
                linked { original.fetchAs(owner, freshPremium) }

            private suspend fun linked(
                ask: suspend () -> com.jay.fxi.data.entitlements.EntitlementsResult
            ): com.jay.fxi.data.entitlements.EntitlementsResult {
                val first = "precondition(K1j):query-exchange-original-job-join"
                val job = requireSuspendJob(first)
                val coordinator = pac()
                val start = synchronized(lock) { pending[coordinator]?.remove(job) } ?: fail(first + ":start-count-zero")
                val link = S64cFetchLink(this@S64cObservation, start)
                mi?.observe { fetchEntered(link, job) }
                event("FETCH_ENTRY", link, job)
                try {
                    return withContext(link + Dispatchers.IO) {
                        val ioJob = requireSuspendJob(first)
                        link.ioJob = ioJob
                        retain(ioJob)
                        mi?.observe { ioEntered(link, ioJob) }
                        event("IO_ENTRY", link, ioJob)
                        try {
                            ask().also { event("IO_RETURN", link, ioJob) }
                        } catch (cancelled: CancellationException) {
                            event("IO_CANCEL_RETHROW", link, ioJob)
                            throw cancelled
                        } catch (failure: Throwable) {
                            event("IO_FAILURE_RETHROW", link, ioJob)
                            throw failure
                        } finally {
                            mi?.observe { ioExited(link, ioJob) }
                            event("IO_EXIT", link, ioJob)
                        }
                    }
                } catch (cancelled: CancellationException) {
                    event("FETCH_CANCEL_RETHROW", link, job)
                    throw cancelled
                } catch (failure: Throwable) {
                    event("FETCH_FAILURE_RETHROW", link, job)
                    throw failure
                } finally {
                    mi?.observe { fetchExited(link, job) }
                    event("FETCH_EXIT", link, job)
                }
            }
        }

    suspend fun <T> withOriginalIssue(issue: Any, ladderJob: Job, block: suspend () -> T): T {
        val first = "precondition(D19):original-issue-exchange-direct-join"
        if (requireSuspendJob(first) !== ladderJob) fail(first + ":original-ladder-job-mismatch")
        retain(ladderJob)
        val link = S64cIssueLink(this, issue, ladderJob)
        event("ISSUE_ENTRY", link, ladderJob)
        try {
            return withContext(link) { block() }.also { event("ISSUE_RETURN", link, ladderJob) }
        } catch (cancelled: CancellationException) {
            event("ISSUE_CANCEL_RETHROW", link, ladderJob)
            throw cancelled
        } catch (failure: Throwable) {
            event("ISSUE_FAILURE_RETHROW", link, ladderJob)
            throw failure
        } finally {
            event("ISSUE_EXIT", link, ladderJob)
        }
    }
}
