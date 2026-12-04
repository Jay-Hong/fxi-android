package com.jay.fxi.data.graph

import com.jay.fxi.data.remote.TopicGraphInput
import com.jay.fxi.data.remote.TopicGraphOffer
import com.jay.fxi.data.remote.TopicGraphSink
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.yield

/** Synchronous, non-suspending calls made on the sink's serial executor, including [close]. */
internal interface GraphTopicInputConsumer {
    fun observe(input: TopicGraphInput.Observations)
    fun observe(input: TopicGraphInput.Continuity)
    fun loseTopics(ownerScope: GraphDataScope, maxInvalidationsByTopic: Map<String, Long>)
    fun loseKrxTopics(stampsByTopic: Map<String, Set<KrxGraphStamp>>) {}
    fun close()
}

/**
 * Hands whole inputs to [consumer] through a FIFO queue with a budget of 512 units. An observation
 * costs its candidate count; a continuity fact costs one. A batch that does not fit returns FULL
 * without evicting anything. [tryOffer] reads no suppliers and calls no consumer: it returns promptly
 * with ENQUEUED, FULL or FAILED and wakes the worker for all three. Its own Exceptions become FAILED;
 * Throwables outside Exception are not caught. Queue acceptance authorizes no deferred adoption.
 *
 * The supplied [scope] must use a serial executor that always dispatches the worker; Unconfined and
 * immediate execution are forbidden. The caller must run [start], [close] and all other consumer use on that
 * same executor. Consumer methods are synchronous and non-suspending. One worker delivers the same
 * input objects in order, one at a time, releasing each input's units before calling the consumer.
 * After each input, and even with an empty queue, it swaps the loss ledger and calls [consumer]'s
 * loseTopics once per original scope. Losses recorded during those calls wait for the next turn.
 *
 * FULL and FAILED inputs record each topic's maximum original lifetime invalidation count under
 * the original (uid, epoch). Missing owner, epoch or lifetime means no ledger entry. The sink does
 * not filter by the recorder's current scope or invalidation floor. Ledger map and set operations
 * are assumed not to throw, including when recording an offer failure.
 *
 * [close] stops acceptance, drops the queue and ledger, cancels only this worker, and closes the
 * consumer once without cancelling [scope]. A consumer Exception ends the pipeline the same way,
 * with no retry or further delivery; CancellationException is rethrown. Worker completion also
 * stops acceptance and discards pending work, including cancellation before its body ever runs.
 * CLOSED is returned before reading an input. A conflated wake send needs no failure handling:
 * it succeeds while open, and a closed channel belongs to an already ended pipeline.
 *
 * [purge] removes only selected scopes from the queue and ledger, preserving inputs without a
 * scope and the order of survivors. It refunds cached units and answers whether any item was
 * removed, judged by count rather than units, so a zero-unit input counts. Call it on the serial executor outside consumer calls: a dequeued
 * input or a handed-over ledger is no longer held here. It calls no consumer and does not close.
 *
 * The worker starts on construction by default. With [startImmediately] false, inputs and losses
 * are kept without delivery until [start]. Starting is idempotent and cannot restart a closed or
 * completed worker. The worker belongs to [scope] even before start, so scope completion closes
 * acceptance and drops pending work without calling the consumer off its executor.
 */
internal class GraphRecorderTopicSink(
    scope: CoroutineScope,
    private val consumer: GraphTopicInputConsumer,
    startImmediately: Boolean = true
) : TopicGraphSink {
    private class QueuedInput(val input: TopicGraphInput, val units: Int)

    private val lock = Any()
    private val queue = ArrayDeque<QueuedInput>()
    private var usedUnits = 0
    private var ledger = mutableMapOf<GraphDataScope, MutableMap<String, Long>>()
    private var krxLedger = mutableMapOf<String, Set<KrxGraphStamp>>()
    private var closed = false
    private var consumerClosed = false
    private val wake = Channel<Unit>(Channel.CONFLATED)
    private val worker: Job = scope.launch(start = CoroutineStart.LAZY) { drain() }.also { job ->
        // A finally in the worker body cannot cover cancellation before the first dispatch.
        job.invokeOnCompletion { synchronized(lock) { dropLocked() } }
    }

    init {
        if (startImmediately) start()
    }

    /** Starts the sole worker, once, on the supplied serial executor; after close this is a no-op. */
    fun start() {
        worker.start()
    }

    override fun tryOffer(input: TopicGraphInput): TopicGraphOffer {
        return try {
            val result = synchronized(lock) {
                if (closed) return TopicGraphOffer.CLOSED
                val units = input.pendingUnits()
                if (units > MAX_UNITS - usedUnits) {
                    recordLocked(input)
                    TopicGraphOffer.FULL
                } else {
                    // Cache the accepted cost so dequeue never reads a batch's size again.
                    queue.addLast(QueuedInput(input, units))
                    usedUnits += units
                    TopicGraphOffer.ENQUEUED
                }
            }
            wake.trySend(Unit)
            result
        } catch (_: Exception) {
            synchronized(lock) { if (!closed) recordLocked(input) }
            wake.trySend(Unit)
            TopicGraphOffer.FAILED
        }
    }

    /** Scans and commits under one lock; a throwing selector leaves both holdings unchanged. */
    fun purge(selects: (GraphDataScope) -> Boolean): Boolean = synchronized(lock) {
        if (closed) return false
        val kept = queue.filter { queued -> ownerScope(queued.input)?.let(selects) != true }
        val keptLedger = ledger.filterKeys { !selects(it) }
        val keptKrxLedger = krxLedger.mapValues { (_, stamps) -> stamps.filterTo(linkedSetOf()) {
            val owner = it.scope.owner
            !selects(GraphDataScope(owner.identity.uid, checkNotNull(owner.userAccessEpoch)))
        } }.filterValues { it.isNotEmpty() }
        val removed = kept.size != queue.size || keptLedger.size != ledger.size || keptKrxLedger != krxLedger
        if (removed) {
            queue.clear()
            queue.addAll(kept)
            usedUnits = kept.sumOf { it.units }
            ledger = keptLedger.toMutableMap()
            krxLedger = keptKrxLedger.toMutableMap()
        }
        removed
    }

    fun hasOutsideScopes(selects: (GraphDataScope) -> Boolean): Boolean = synchronized(lock) {
        queue.any { ownerScope(it.input)?.let(selects) != false } || ledger.keys.any(selects) ||
            krxLedger.values.any { stamps -> stamps.any {
                val owner = it.scope.owner
                owner.userAccessEpoch?.let { epoch -> selects(GraphDataScope(owner.identity.uid, epoch)) } != false
            } }
    }

    /** Preflight the complete target under its lock; offer and drain retain their original contract. */
    fun hasOutsideOriginals(plan: KrxGraphPurgePlan): Boolean {
        val remainder = projectOriginals(plan, apply = false)
        return remainder.removed || remainder.unresolved
    }

    fun purgeKrxMemory(plan: KrxGraphPurgePlan): KrxGraphPurgeOutcome = projectOriginals(plan, apply = true)

    private fun projectOriginals(plan: KrxGraphPurgePlan, apply: Boolean): KrxGraphPurgeOutcome = synchronized(lock) {
        var outcome = KrxGraphPurgeOutcome(false, false)
        val kept = queue.mapNotNull { queued ->
            val projection: KrxGraphInputProjection = projectKrxGraphInput(queued.input, plan)
            outcome += projection.outcome
            projection.input?.let { input ->
                if (input === queued.input) queued else QueuedInput(input, input.pendingUnits())
            }
        }
        val losses = krxLedger.mapValues { (_, originals) -> originals.filterTo(linkedSetOf()) {
            val decision = plan.classify(it, it.scope.owner.identity.uid)
            outcome += KrxGraphPurgeOutcome(decision == KrxGraphPurgeDecision.REMOVE,
                decision == KrxGraphPurgeDecision.UNRESOLVED)
            decision != KrxGraphPurgeDecision.REMOVE
        } }.filterValues { it.isNotEmpty() }
        for ((owner, topics) in ledger) {
            outcome += KrxGraphPurgeOutcome(false, plan.unresolvedTopics(topics.keys, owner.uid))
        }
        val units = kept.sumOf { it.units }
        if (apply && outcome.removed) {
            queue.clear()
            queue.addAll(kept)
            usedUnits = units
            krxLedger = losses.toMutableMap()
        }
        outcome
    }

    fun close() {
        val closeConsumer = synchronized(lock) {
            dropLocked()
            if (consumerClosed) false else true.also { consumerClosed = true }
        }
        worker.cancel()
        if (closeConsumer) {
            try {
                consumer.close()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // The pipeline is already closed; a failed close is never retried.
            }
        }
    }

    private suspend fun drain() {
        for (signal in wake) {
            while (true) {
                val next = synchronized(lock) {
                    if (closed) return
                    queue.removeFirstOrNull()?.also { usedUnits -= it.units }
                }
                if (next != null && !deliver {
                        when (val input = next.input) {
                            is TopicGraphInput.Observations -> consumer.observe(input)
                            is TopicGraphInput.Continuity -> consumer.observe(input)
                        }
                    }
                ) return
                val losses = synchronized(lock) {
                    if (closed) return
                    val originals = ledger to copyKrxGraphStamps(krxLedger)
                    ledger = mutableMapOf()
                    krxLedger = mutableMapOf()
                    originals
                }
                for ((owner, topics) in losses.first) {
                    if (synchronized(lock) { closed }) return
                    if (!deliver { consumer.loseTopics(owner, topics) }) return
                }
                if (losses.second.isNotEmpty()) {
                    if (synchronized(lock) { closed }) return
                    if (!deliver { consumer.loseKrxTopics(losses.second) }) return
                }
                if (next == null && losses.first.isEmpty() && losses.second.isEmpty()) break
                yield()
            }
        }
    }

    private inline fun deliver(call: () -> Unit): Boolean = try {
        call()
        true
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        close()
        false
    }

    private fun dropLocked() {
        closed = true
        queue.clear()
        ledger = mutableMapOf()
        krxLedger = mutableMapOf()
        usedUnits = 0
        wake.close()
    }

    private fun ownerScope(input: TopicGraphInput): GraphDataScope? {
        val owner = when (input) {
            is TopicGraphInput.Observations -> input.attribution.owner
            is TopicGraphInput.Continuity -> input.authority.owner
        } ?: return null
        val epoch = owner.userAccessEpoch ?: return null
        return GraphDataScope(owner.identity.uid, epoch)
    }

    private fun recordLocked(input: TopicGraphInput) {
        val krxLoss = input.krxGraphLoss()
        for ((topic, stamps) in krxLoss) krxLedger[topic] = krxLedger[topic].orEmpty() + stamps
        val owner = ownerScope(input) ?: return
        val invalidations = when (input) {
            is TopicGraphInput.Observations -> input.attribution.lifetime.invalidations
            is TopicGraphInput.Continuity -> input.authority.lifetime?.invalidations
        } ?: return
        val topics = when (input) {
            is TopicGraphInput.Observations -> setOf(input.topic)
            is TopicGraphInput.Continuity -> input.topics
        }
        val general = topics - krxLoss.keys
        if (general.isEmpty()) return
        val byTopic = ledger.getOrPut(owner) { mutableMapOf() }
        for (topic in general) {
            byTopic[topic] = maxOf(byTopic[topic] ?: invalidations, invalidations)
        }
    }

    private companion object {
        const val MAX_UNITS = 512
    }
}
