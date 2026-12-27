package com.jay.fxi.budget

import com.jay.fxi.data.entitlements.KrxSessionStamp
import com.jay.fxi.data.entitlements.KrxUseLifetime
import com.jay.fxi.data.entitlements.TopicAccessSnapshot
import com.jay.fxi.data.remote.TopicCatalogue
import com.jay.fxi.data.remote.TopicSessionCoordinator
import com.jay.fxi.data.remote.TopicSessionFence
import com.jay.fxi.data.remote.TopicSnapshotOutcome
import java.util.Collections
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext

/** 최소 원 issue/Job ledger. reflection은 runtime 직렬 dispatcher에서 읽기만 한다. */
internal class KrxObligationTrace(val row: String, now: () -> Long) {
    companion object {
        fun field(owner: Any, name: String): Any? {
            val f = generateSequence(owner.javaClass as Class<*>?) { it.superclass }
                .mapNotNull { c -> c.declaredFields.singleOrNull { it.name == name } }.firstOrNull()
                ?: throw AssertionError("observation(D19):missing-field/${owner.javaClass.simpleName}/$name")
            return f.apply { isAccessible = true }.get(owner)
        }
    }
    class Entry(val issue: Any, val job: Job, val done: S64cObservation.JobWitness,
        val fence: TopicSessionFence, val stamp: KrxSessionStamp, val use: KrxUseLifetime) {
        @Volatile var outcome: TopicSnapshotOutcome? = null
        @Volatile var cancelled = false
        @Volatile var failed: Throwable? = null
    }
    val observation = S64cObservation(row, now)
    private val entries = Collections.synchronizedList(mutableListOf<Entry>())
    private val samples = Collections.synchronizedList(mutableListOf<Sample>())
    fun all(): List<Entry> = synchronized(entries) { entries.toList() }
    suspend fun bootstrap(session: TopicSessionCoordinator, fence: com.jay.fxi.data.auth.AuthIdentityFence,
        topic: String, delegate: suspend () -> TopicSnapshotOutcome): TopicSnapshotOutcome {
        if (topic != TopicCatalogue.KRX_FUTURES) return delegate()
        val job = checkNotNull(currentCoroutineContext()[Job]) { "observation(D19):missing-original-job" }
        val out = (field(session, "bootstrapsOut") as Map<*, *>).values.filterNotNull()
            .singleOrNull { field(it, "job") === job && field(it, "topic") == topic }
            ?: throw AssertionError("precondition(D19):original-bootstrap-job-join")
        val epoch = field(out, "grantEpoch")
        val issues = (field(session, "krxRestIssues") as Map<*, *>).values.filterNotNull()
            .filter { field(it, "grantEpoch") == epoch && field(it, "topic") == topic }
        if (issues.size != 1) throw AssertionError("precondition(D19):original-issue-count-${issues.size}")
        val issue = issues.single()
        val owner = field(issue, "owner") as TopicSessionFence
        check(owner.identity == fence) { "precondition(D19):original-issue-owner" }
        val entry = Entry(issue, job, observation.retain(job), owner,
            field(issue, "stamp") as KrxSessionStamp, field(issue, "use") as KrxUseLifetime)
        entries += entry
        observation.event("K_SERVICE_ENTRY", issue, job)
        try {
            return delegate().also { entry.outcome = it; observation.event("K_SERVICE_RETURN", issue, job) }
        } catch (cancelled: CancellationException) {
            entry.cancelled = true
            observation.event("K_SERVICE_CANCEL_RETHROW", issue, job)
            throw cancelled
        } catch (failure: Throwable) {
            entry.failed = failure
            observation.event("K_SERVICE_FAILURE_RETHROW", issue, job)
            throw failure
        }
    }
    data class Sample(val sessionKey: Any?, val epoch: Long, val fence: TopicSessionFence?,
        val connection: Any?, val receipt: Any?, val active: Any?, val residualZero: Boolean,
        val plan: Set<*>, val issueCount: Int, val outCount: Int, val owed: Any?, val permitOwed: Any?,
        val consumed: Long, val retired: Map<*, *>, val pendingCapture: Any?, val pendingSent: Boolean, val pendingMasked: Boolean)
    fun sample(s: TopicSessionCoordinator): Sample {
        val c = field(s, "connection")
        val pending = c?.let { field(it, "krxPending") }
        val issues = (field(s, "krxRestIssues") as Map<*, *>).toMap()
        val ladder = field(s, "krxLadderJob") as Job?
        val owed = field(s, "krxBootstrapOwed")
        val plan = (field(s, "unissuedBootstraps") as Set<*>).toSet()
        val out = (field(s, "bootstrapsOut") as Map<*, *>).values.filterNotNull().filter { field(it, "topic") == TopicCatalogue.KRX_FUTURES }
        val zero = issues.isEmpty() && (ladder == null || ladder.isCompleted) && owed == null &&
            TopicCatalogue.KRX_FUTURES !in plan && out.isEmpty()
        return Sample(field(s, "sessionKey"), field(s, "grantEpoch") as Long,
            field(s, "fence") as TopicSessionFence?, c, field(s, "krxWsReceipt"),
            c?.let { field(it, "krxActive") }, zero, plan, issues.size, out.size, owed,
            field(s, "krxPermitOwed"), field(s, "consumedPermit") as Long,
            (field(s, "krxRetired") as Map<*, *>).toMap(), pending?.let { field(it, "capture") },
            pending?.let { field(it, "sent") as Boolean } ?: false,
            pending?.let { field(it, "masked") as Boolean } ?: false).also {
            samples += it
            observation.event("RUNTIME_SAMPLE", it)
        }
    }
    fun captureMatches(s: Sample, capture: Any?, expected: TopicAccessSnapshot): Boolean {
        val c = s.connection ?: return false
        capture ?: return false
        val stamp = field(capture, "stamp") as KrxSessionStamp
        val use = field(capture, "use") as KrxUseLifetime
        return s.fence != null && s.fence == field(c, "fence") && s.fence.grant == expected.facts.token &&
            field(capture, "connectionGeneration") == field(c, "generation") &&
            field(capture, "grantEpoch") == s.epoch && stamp.permitSeq == expected.krxPermitSeq &&
            stamp.capabilityInvalidations == expected.capabilityInvalidations &&
            use.lifetime.grant == expected.facts.token && use.lifetime.invalidations == expected.userInvalidations &&
            use.krxCapabilityEpoch == expected.facts.recordFence?.krxCapabilityEpoch &&
            use.capabilityInvalidations == expected.capabilityInvalidations
    }
    fun receipt(s: Sample, expected: TopicAccessSnapshot): Boolean =
        s.receipt != null && s.active === s.receipt && captureMatches(s, s.receipt, expected)
    // Both consumers implement the same physical K body rule. Non-K API bodies stay raw.
    var physicalCancelRequested: ((SendRecorder.Exchange) -> Boolean)? = null
    fun physicalKBodyEnded(exchange: SendRecorder.Exchange): Boolean = exchange.bodyEnd != null
    fun terminal(s: Sample, expected: TopicAccessSnapshot, exchanges: List<SendRecorder.Exchange>): Boolean {
        observation.assertHealthy()
        val retained = all()
        if (!s.residualZero || retained.any { !it.done.done } ||
            exchanges.any { it.param("topic") == TopicCatalogue.KRX_FUTURES && !physicalKBodyEnded(it) }) return false
        if (!expected.facts.capabilityAllowed || expected.krxPermitSeq == 0L) return true
        val current = retained.filter { it.fence.grant == expected.facts.token && it.stamp.permitSeq == expected.krxPermitSeq &&
            it.stamp.capabilityInvalidations == expected.capabilityInvalidations }
        // W는 non-null 동일 receipt. R은 원 issue의 정상 반환이 별도 양성이다.
        return receipt(s, expected) || current.isNotEmpty() && current.all { it.outcome != null && it.failed == null }
    }
    private fun captureState(capture: Any?): String = capture?.let {
        "request=${field(it, "requestId")} generation=${field(it, "connectionGeneration")} " +
            "epoch=${field(it, "grantEpoch")} stamp=${field(it, "stamp")} use=${field(it, "use")}"
    } ?: "null"
    fun dump() {
        for ((index, s) in synchronized(samples) { samples.toList() }.withIndex())
            println("S64C-I1 D19 row=$row sample=$index epoch=${s.epoch} residualZero=${s.residualZero} issues=${s.issueCount} out=${s.outCount} owed=${s.owed != null} permitOwed=${s.permitOwed != null} consumed=${s.consumed} retired=${s.retired.size} receipt=${s.receipt != null} activeIdentity=${s.receipt != null && s.receipt === s.active} pendingSent=${s.pendingSent} pendingMasked=${s.pendingMasked} fence=${s.fence} connectionFence=${s.connection?.let { field(it, "fence") }} connectionGeneration=${s.connection?.let { field(it, "generation") }} pending=[${captureState(s.pendingCapture)}] active=[${captureState(s.active)}]")
        for (event in observation.snapshot()) println("S64C-I1 D19 row=$row event=$event")
    }
}
