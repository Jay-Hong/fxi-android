package com.jay.fxi.budget

import com.jay.fxi.data.entitlements.EntitlementsOutcome
import com.jay.fxi.data.entitlements.KrxCapabilityState
import com.jay.fxi.data.entitlements.KrxContestPhase
import com.jay.fxi.data.entitlements.QueryOrigin
import com.jay.fxi.data.entitlements.TopicAccessBlock
import com.jay.fxi.data.remote.KrxAttemptSource
import java.util.concurrent.atomic.AtomicReference
import org.junit.Assert.assertTrue

/** The row [label] runs. */
internal fun w09Row(host: W09Host, label: String): W09Normal = when (val input = W09Input.valueOf(label.removePrefix("C02M-W09-"))) {
    W09Input.F -> W09Failing(host)
    W09Input.B2 -> W09Released(host)
    W09Input.L1 -> W09Carried(host)
    W09Input.L2 -> W09Held(host)
    else -> W09Normal(host, input)
}

/** What a row makes the issuer's store fail with. It has a field of its own, so coroutines hand on this very instance and no copy. */
internal class W09Break(val what: String) : RuntimeException("W09: $what")

/**
 * A row that keeps the issuer from rotating its record (KRX beta slice 2, design r2.1): KRX stays sealed behind a refusal until a
 * later rotation lands. The app's own recovery makes every attempt; the row only decides which of them fail.
 */
internal abstract class W09Broken(host: W09Host, input: W09Input) : W09Normal(host, input) {
    protected class Fault(val failure: W09Break, val on: Long) { var off: Long? = null }

    protected val rotations = mutableListOf<Fault>()
    /** The fault that is on now. */
    protected val broken get() = rotations.lastOrNull()?.takeIf { it.off == null }
    private var read = -1
    /** The story as the last pump read it. */
    protected lateinit var latest: W09Story
        private set

    protected fun breakRotations() {
        host.pre("one-rotation-fault-at-a-time", broken == null)
        val fault = Fault(W09Break("rotation ${rotations.size + 1}"), host.now())
        rotations += fault
        host.failRotations(fault.failure)
    }

    protected fun mendRotations() {
        host.letRotations()
        checkNotNull(broken).off = host.now()
    }

    /** At the head of every pump, whether or not anything was read since the last one. */
    protected abstract suspend fun watch(story: W09Story)

    /** Whether [story] has to be read again though the app's side of it has nothing new. */
    protected open fun refreshStory(story: W09Story): Boolean = false

    final override suspend fun watch() {
        val raws = observer.raws().size
        if (raws != read || refreshStory(latest)) {
            read = raws
            latest = story()
        }
        watch(latest)
    }

    override suspend fun calm(): Boolean {
        val facts = host.coordinator.accessSnapshot.facts
        return broken == null && TopicAccessBlock.EXPLICIT_SEAL !in facts.capabilityBlocks + facts.userBlocks && observer.settledFaults()
    }

    override fun faults(evidence: W09Evidence) = rotations.forEach { fault ->
        evidence.event(W09Kind.FAULT_ON, fault.on, w09Ref("fault" to fault.failure.what, "hits" to 0))
        fault.off?.let { off -> evidence.event(W09Kind.FAULT_OFF, off, w09Ref("fault" to fault.failure.what, "hits" to host.failedRotations().count { it === fault.failure })) }
    }

    /** Only KRX's own rotations failed, each with what the row gave it, and nothing but [escaped] left the app's jobs uncaught. */
    protected fun brokenAsMeant(escaped: List<Throwable>) {
        val failed = turns().map { it.what as W09Observer.Rotated }.filter { it.failure != null }
        val given = host.failedRotations()
        host.pre("only-krx-rotations-failed", failed.none { it.user } && failed.all { it.krx } && failed.size == given.size &&
            failed.indices.all { failed[it].failure === given[it] })
        val left = observer.escaped.toList()
        assertTrue(row + "uncaught: $left", left.size == escaped.size && left.indices.all { left[it] === escaped[it] })
    }

    protected fun turns() = observer.raws().filter { it.what is W09Observer.Rotated }
    protected fun rotated(raw: W09Observer.Raw) = raw.what as W09Observer.Rotated
    protected fun stableTrue(answer: W09Story.Answered?, effect: W09Story.Effect) =
        answer?.effect == effect && (answer.outcome as? EntitlementsOutcome.StableActive)?.krxVisible == true
    /**
     * Whether [retry] is the second try of what [original] was asked for: armed for that same demand once the first was answered and
     * over, not before [notBefore], and started no sooner than the schedule's own five seconds and any floor it already had.
     */
    protected fun armedAgain(story: W09Story, original: W09Story.Asked, retry: W09Story.Asked, notBefore: Long): Boolean {
        val answer = story.answered[original.query.order] ?: return false
        val owed = checkNotNull(original.raw.view!!.demand).original
        val armed = observer.raws().lastOrNull { it.what is W09Observer.Arm && it.seq < retry.raw.seq && it.view!!.demand?.original === owed } ?: return false
        val arm = armed.what as W09Observer.Arm
        return answer.seq < armed.seq && original.query.order !in armed.view!!.out && armed.at >= notBefore && arm.attempt == 2 &&
            retry.query.origin == QueryOrigin.SCHEDULED && retry.query.attempt == 2 &&
            retry.raw.at >= maxOf(armed.at + 5_000L, arm.floor ?: Long.MIN_VALUE)
    }

    /** The physical sends of query [order]. */
    protected fun sends(record: W09Record, origin: W09Origin, order: Long) =
        record.sends.count { it.origin == origin && flag(it.ref, "query") == order.toString() }
}

/**
 * Every refusal's rotation fails until that refusal's own answer has come in behind the seal, so each time KRX comes back through a
 * dedicated query. After a minute of that one dedicated answer is lost on its way in, and its own retry has to bring KRX back.
 */
internal class W09Failing(host: W09Host) : W09Broken(host, W09Input.F) {
    init { observer.losing = { order -> if (late()?.let(::query)?.order == order) W09Break("the answer to query $order") else null } }

    override val limits = linkedMapOf("dedicated" to 12, "dedicated_no_retry" to 7)

    private fun query(raw: W09Observer.Raw) = raw.what as? W09Observer.Query
    private fun dedicated(raw: W09Observer.Raw) = query(raw)?.let { it.origin == QueryOrigin.SCHEDULED && it.only } == true
    /** The first dedicated query a whole window after the first refusal: the one whose answer is lost. */
    private fun late(): W09Observer.Raw? =
        pressedAt?.let { from -> observer.raws().firstOrNull { dedicated(it) && it.at >= from + W09Windows.SPAN_MILLIS } }
    private fun lost(): W09Observer.Raw? = observer.raws().singleOrNull { it.what is W09Observer.Lost }

    override fun refuse(wire: S64cI2Wire.Pending) {
        breakRotations()
        super.refuse(wire)
    }

    override suspend fun watch(story: W09Story) {
        observer.raws().filter { it.what is W09Observer.Query }.zipWithNext { before, it ->
            if (dedicated(it)) assertTrue(row + "dedicated-gap", it.at - before.at >= GAP_MILLIS)
        }
        broken?.let { fault ->
            if (story.queries.values.any { it.claim == W09Origin.HANDOVER_FE && it.raw.at >= fault.on && story.answered[it.query.order]?.effect == W09Story.Effect.HIDDEN })
                mendRotations()
        }
    }

    /** Where what [seal]'s end left owed was first held to the gap, still inside the recovery round that ended it. */
    private fun owed(seal: W09Story.Seal): W09Observer.Raw? {
        val closed = seal.closed ?: return null
        val job = closed.job ?: return null
        val raws = observer.raws()

        fun startsRound(raw: W09Observer.Raw): Boolean =
            raw.job === job &&
                (raw.what as? W09Observer.Loaded)?.callers?.firstOrNull() == "lossRecoveryRoundLocked"

        if (raws.none { it.seq < closed.seq && startsRound(it) }) return null
        return raws.asSequence()
            .drop(closed.seq + 1)
            .takeWhile { !startsRound(it) }
            .firstOrNull { it.job === job && (it.what as? W09Observer.Gap)?.inLossRecovery == true }
    }

    /** Until one dedicated answer is lost, and then for a whole window more. */
    override suspend fun press(from: Long) {
        waitAt("a-dedicated-answer-is-lost", from + 2 * W09Windows.SPAN_MILLIS + 15_000) { lost() != null }
        pressUntil(checkNotNull(late()).at + W09Windows.SPAN_MILLIS)
    }

    override fun segments(now: Long): List<Triple<String, Long, Long>> {
        val from = pressedAt ?: return emptyList()
        val late = late()?.at ?: return super.segments(now) + Triple(W09Windows.NO_RETRY, from, now)
        return super.segments(now) + Triple(W09Windows.NO_RETRY, from, late) + Triple("retry", late, releasedAt ?: now)
    }

    override fun faults(evidence: W09Evidence) {
        super.faults(evidence)
        lost()?.let { raw ->
            val what = ((raw.what as W09Observer.Lost).failure as W09Break).what
            evidence.event(W09Kind.FAULT_ON, raw.at, w09Ref("fault" to what, "hits" to 0))
            evidence.event(W09Kind.FAULT_OFF, raw.at, w09Ref("fault" to what, "hits" to 1))
        }
        evidence.fact("dedicated-owed", story().seals.map { seal -> owed(seal)?.let { "${it.at}:${it.view!!.demand?.only}" } ?: "none" })
    }

    override fun terms(story: W09Story, record: W09Record) {
        val lost = lost()?.what as? W09Observer.Lost
        host.pre("one-dedicated-answer-was-lost", lost != null)
        brokenAsMeant(listOf(checkNotNull(lost).failure))
        val queries = story.queries.values.toList()
        host.pre("failing-rounds", story.handovers.size >= 4 && story.seals.size == story.handovers.size)
        story.handovers.forEachIndexed { n, round ->
            fun from(at: W09Story.Handover) = observer.raws().first { it.what === at.refusal }.seq
            val here = from(round) until (story.handovers.getOrNull(n + 1)?.let(::from) ?: Int.MAX_VALUE)
            fun pre(what: String, yes: Boolean) = host.pre("round-${n + 1}-$what", yes)
            val turns = turns().filter { it.seq in here }
            pre("decision-failed-first", rotated(turns.first()).failure != null && turns.first().entry === round.refusal.reservation)
            pre("recovery-rotated-once", turns.count { rotated(it).changed } == 1 && rotated(turns.last()).changed && turns.last().entry == null)
            val seal = story.seals[n]
            val closed = seal.closed
            pre("sealed-and-released", seal.opened.seq in here && closed != null && closed.seq in here && closed.seq > turns.last().seq)
            val asked = queries.single { it.claim == W09Origin.HANDOVER_FE && it.handover === round }
            val hidden = story.answered[asked.query.order]
            pre("answer-taken-in-behind-the-seal", stableTrue(hidden, W09Story.Effect.HIDDEN) && hidden!!.seq < closed!!.seq &&
                hidden.behind.view!!.evidence?.suppressedTrueOrder == asked.query.order)
            val own = queries.filter { it.claim == W09Origin.DEDICATED && it.raw.seq in here }
            pre("dedicated-asked", own.isNotEmpty() && own.first().raw.seq > closed!!.seq)
            val first = own.first()
            val gap = owed(seal)
            val previous = gap?.let { sample -> queries.lastOrNull { it.raw.seq < sample.seq } }
            pre("dedicated-was-owed-before-its-gap-was-up", closed!!.view!!.demand == null && gap != null && previous != null &&
                (gap.what as W09Observer.Gap).inLossRecovery && gap.job != null && gap.job === closed.job && gap.seq < first.raw.seq &&
                gap.view!!.demand.let { it?.only == true && it.original === first.raw.view!!.demand?.original } &&
                gap.at < previous.raw.at + GAP_MILLIS)
            val applied = story.answered[own.last().query.order]
            pre("dedicated-asked-and-shown", own.all { sends(record, W09Origin.DEDICATED, it.query.order) == 1 } && stableTrue(applied, W09Story.Effect.APPLIED))
            permit(story, n, here, seal, checkNotNull(hidden), checkNotNull(applied))
        }
        val quiet = segments(host.now()).single { it.first == W09Windows.NO_RETRY }
        host.pre("dedicated-without-a-retry", queries.count { it.claim == W09Origin.DEDICATED && it.raw.at in quiet.second until quiet.third } >= 3)
        val failed = queries.single { it.query.order == lost.order }
        val same = queries.filter { it.raw.view!!.demand?.original === failed.raw.view!!.demand!!.original }
        holds("retry-counted", same.map { it.query.attempt } == listOf(1, 2) && same.all { it.claim == W09Origin.DEDICATED && sends(record, W09Origin.DEDICATED, it.query.order) == 1 } &&
            same.map { story.answered[it.query.order]?.effect } == listOf(W09Story.Effect.FAILED, W09Story.Effect.APPLIED) &&
            armedAgain(story, failed, same.last(), failed.raw.at + GAP_MILLIS))
    }

    /**
     * Round [n]'s permit: the first comes with the answer the seal kept [hidden], each later one when its wait is over and KRX is back
     * behind it, whichever is last; and it is spent only once KRX is shown again, after the dedicated answer was [applied].
     */
    private fun permit(story: W09Story, n: Int, here: IntRange, seal: W09Story.Seal, hidden: W09Story.Answered, applied: W09Story.Answered) {
        val issued = story.issued.filter { it.step.seq in here }
        val moves = story.moves.filter { it.raw.seq in here }
        val stepped = moves.filter { it.to.lastStepAtMillis != it.from.lastStepAtMillis }
        host.pre("round-${n + 1}-one-permit-and-one-step: ${issued.size}, ${stepped.size}", issued.size == 1 && stepped.size == 1)
        val issue = issued.single().step
        val permit = issued.single().permit
        val t2 = stepped.single()
        holds("round-step-by-suppressed-answer", t2.raw === hidden.answerStep && t2.from.phase == KrxContestPhase.AWAITING &&
            t2.raw.seq < checkNotNull(seal.closed).seq)
        val shown = observer.raws().firstOrNull { it.seq in here && it.seq > seal.opened.seq && (it.what as? W09Observer.Publish)?.snapshot?.facts?.capabilityAllowed == true }
        val spent = observer.raws().firstOrNull { (it.what as? W09Observer.Sent)?.attempt?.let { a -> a.source == KrxAttemptSource.PERMIT && a.stamp.permitSeq == permit } == true }
        holds("round-permit-consumed", shown != null && spent != null && applied.seq < shown.seq && issue.seq <= shown.seq && shown.seq < spent.seq &&
            (spent.what as W09Observer.Sent).let { it.before.consumed < permit && it.after.consumed == permit })
        if (n == 0) {
            holds("first-permit-issued-by-suppressed-answer", issue === t2.raw && hidden.seq < issue.seq && issue.seq < seal.closed!!.seq &&
                t2.from.phase == KrxContestPhase.AWAITING && t2.to.phase == KrxContestPhase.OPEN)
            return
        }
        val until = t2.raw.at + COOLDOWNS[minOf(n, COOLDOWNS.lastIndex)]
        val expiry = moves.singleOrNull { it.event == W09Observer.StepEvent.HOLD }
        holds("hold-deadline", t2.to.phase == KrxContestPhase.HOLD && t2.to.holdUntilMillis == until && expiry != null && expiry.raw.at >= until)
        holds("hold-expiry", expiry!!.run {
            if (raw.view!!.krx == KrxCapabilityState.HIDDEN) to.holdExpired && to.permitSeq == from.permitSeq && issue.seq > raw.seq
            else issue === raw && to.phase == KrxContestPhase.OPEN
        })
    }

    private companion object {
        const val GAP_MILLIS = 5_000L
        /** This row's own account of how long each round waits. */
        val COOLDOWNS = longArrayOf(0, 5_000, 10_000, 20_000, 40_000, 60_000)
    }
}

/**
 * The first refusal's rotation fails four times while its own answer is still out, and lands on the fifth: the answer then belongs to
 * a namespace that is gone, and the same demand has to ask again. That second query and the graph's own requests fall in one window.
 */
internal class W09Released(host: W09Host) : W09Broken(host, W09Input.B2) {
    /** The first refusal's own query, from the moment it starts. */
    private val target = AtomicReference<Long?>()
    private var released: Long? = null
    private var judged = false

    /** The row's one limit holds only where [limited] says so. */
    override val limits = emptyMap<String, Int>()
    private val window get() = released?.let { it + 100 until it + 100 + W09Windows.SPAN_MILLIS }

    override fun refuse(wire: S64cI2Wire.Pending) {
        if (rotations.isEmpty()) {
            host.measures.queryObserver = { if (it.origin == QueryOrigin.SCHEDULED) target.compareAndSet(null, it.order) }
            host.measures.selectBody = { it.order == target.get() }
            breakRotations()
        }
        super.refuse(wire)
    }

    override suspend fun watch(story: W09Story) {
        val gate = host.measures.bodies().singleOrNull() ?: return
        val order = gate.query.order
        val graph = checkNotNull(observer.graph)
        if (broken != null) {
            val failed = host.failedRotations().size
            host.pre("the-first-flip-is-over-before-a-fifth-failure", failed <= 4)
            val first = story.handovers.firstOrNull()
            val held = story.queries[order]
            if (failed == 4 && first != null && held?.claim == W09Origin.HANDOVER_FE && held.handover === first &&
                host.onMain { graph.flips().singleOrNull()?.let { it.connected && it.allowed == false && graph.over(it, WEEK) } == true } &&
                !gate.released && !gate.timedOut && gate.alive()) mendRotations()
        }
        val closed = story.seals.singleOrNull()?.closed ?: return
        if (released == null) {
            host.pre("the-answer-is-out-when-the-seal-comes-off", gate.entered?.let { it <= closed.at } == true && !gate.released && gate.alive())
            val before = checkNotNull(story.queries.getValue(order).raw.view!!.demand)
            val now = observer.look().demand
            host.pre("the-answer-is-still-out", gate.alive())
            assertTrue(row + "demand-unchanged-by-release", now != null && now.original === before.original && now.binding == before.binding &&
                now.raisedAt == before.raisedAt && now.intent == before.intent && now.only == before.only)
            released = closed.at
        }
        if (!gate.released && host.now() >= checkNotNull(window).first) gate.open()
        val answer = story.answered[order] ?: return
        if (!judged) {
            judged = true
            // Turned down for the very rotation that took the seal off, and for nothing else.
            holds("original-answer-discarded", stableTrue(answer, W09Story.Effect.DISCARDED) && !answer.settled && answer.seq > closed.seq &&
                answer.outrun === turns().last { it.seq < closed.seq })
        }
    }

    private fun again(story: W09Story) = story.queries.values.filter { it.claim == W09Origin.B2_REQUERY }

    /** Until the demand's own second query is answered, and then past the end of the window the release opened. */
    override suspend fun press(from: Long) {
        waitAt("the-same-demand-is-answered", from + 30_000) {
            story().let { story -> again(story).any { stableTrue(story.answered[it.query.order], W09Story.Effect.APPLIED) } }
        }
        pressUntil(checkNotNull(window).last + 1_000)
    }

    override fun segments(now: Long): List<Triple<String, Long, Long>> =
        super.segments(now) + listOfNotNull(window?.let { Triple("b2-window", it.first, it.last + 1) })

    /** Whether no other handover began while a second query was still to answer, and none of its own answers failed into another try. */
    private fun limited(story: W09Story) = again(story).all { second ->
        val since = story.queries.getValue(checkNotNull(second.dropped)).raw.seq
        val answer = story.answered[second.query.order]
        story.queries.values.none { it.claim == W09Origin.HANDOVER_FE && it.raw.seq > since && it.raw.seq < (answer?.seq ?: Int.MAX_VALUE) } &&
            !(answer?.effect == W09Story.Effect.FAILED && story.queries.values.any {
                it.raw.seq > answer.seq && it.query.origin == QueryOrigin.SCHEDULED && it.query.attempt > second.query.attempt &&
                    it.raw.view!!.demand?.original === second.raw.view!!.demand?.original
            })
    }

    override fun faults(evidence: W09Evidence) {
        super.faults(evidence)
        evidence.fact("b2-requery-limit-applies", limited(story()))
    }

    override fun terms(story: W09Story, record: W09Record) {
        brokenAsMeant(emptyList())
        val window = checkNotNull(window)
        val first = story.handovers.first()
        val turns = turns()
        host.pre("four-failures-then-the-release", turns.take(5).map { rotated(it).failure != null } == listOf(true, true, true, true, false) &&
            turns[0].entry === first.refusal.reservation && turns.subList(1, 5).all { it.entry == null } && rotated(turns[4]).changed)
        host.pre("later-rotations-landed", turns.drop(5).all { rotated(it).changed })
        val flips = checkNotNull(observer.graph).flips().filter { !it.joined }
        val epoch = rotated(turns[4]).after
        host.pre("the-first-flip-was-the-seal's", flips.first().run { allowed == false && this.epoch == rotated(turns[4]).before && at < window.first })
        holds("dedicated-zero", story.queries.values.none { it.claim == W09Origin.DEDICATED })
        val asked = story.queries.values.single { it.claim == W09Origin.HANDOVER_FE && it.handover === first }
        val again = again(story).filter {
            it.raw.at in window && it.dropped == asked.query.order && it.raw.view!!.demand?.original === asked.raw.view!!.demand?.original
        }
        holds("same-demand-requery", again.size == 1 && armedAgain(story, asked, again.single(), story.answered.getValue(asked.query.order).at))
        if (limited(story)) holds("window/b2_requery", record.windows.getValue("b2_requery") <= 6)
        val answer = story.answered[again.single().query.order]
        host.pre("no-refusal-before-the-second-answer", stableTrue(answer, W09Story.Effect.APPLIED) &&
            observer.raws().filter { it.what is W09Observer.Reserve }.drop(1).all { it.seq > answer!!.seq })
        val closed = checkNotNull(story.seals.first().closed)
        holds("release-graph-sends", flips.any { flip ->
            flip.generation != flips.first().generation && flip.connected && flip.allowed == false && flip.epoch == epoch && flip.at >= closed.at &&
                sent(record, W09Origin.FLIP_TAB, flip.tab).any { it.start in window } &&
                sent(record, W09Origin.FLIP_CATALOG, flip.catalog).any { it.start in window }
        })
    }
}
