package com.jay.fxi.budget

import com.jay.fxi.data.entitlements.KrxCapabilityState
import com.jay.fxi.data.entitlements.KrxContestPhase
import com.jay.fxi.data.remote.TopicCatalogue
import com.jay.fxi.data.remote.TopicCommandPurpose
import kotlinx.coroutines.delay
import org.junit.Assert.assertEquals

private const val KRX = TopicCatalogue.KRX_FUTURES

/** The rows that outlive a lease, whose server therefore says what is left of one. */
internal val W09_LONG_ROWS = setOf("C02M-W09-L1", "C02M-W09-L2")

/**
 * A row with one seal that outlasts the contest's quiet time (KRX beta slice 3, design r5). The server turns down one permit after
 * another, each only once the row lets it; the rotations of the refusals in [breaking] fail until the row lets them land, and the one
 * of [long] fails for at least [span]. [renewed] is how many renewals of the other topics that seal has to outlast.
 */
internal abstract class W09Sealed(
    host: W09Host, input: W09Input, private val breaking: List<Int>, private val long: Int, private val span: Long, private val renewed: Int, private val rowLimit: Long
) : W09Broken(host, input) {
    /** What one refusal led to: the answer to its own query, and the step with which that answer moved the contest's clock. */
    protected class Round(val answer: W09Story.Answered, val step: W09Story.Moved)

    /** Right in front of the send of each refusal, in order. */
    protected val marks = mutableListOf<W09Observer.Raw>()
    /** How many refusals the server may have given; the next subscribe waits for its answer until the row allows one more. */
    protected var allowed = 1
    private val used = linkedMapOf<Long, Pair<String, String>>()
    private var stage = "preparation"
    /** A wait is reading what it waits for; it judges the deadlines itself, by when that came. */
    private var reading = false
    /** From when to when the server refuses whatever comes. */
    private var pressed: LongRange? = null
    private val clocks = System.currentTimeMillis() - host.now()

    final override val rowEnd get() = begun + rowLimit
    override val limits = linkedMapOf("dedicated" to 12, "dedicated_no_retry" to 7)

    /** What failing its two duties is called for a subscribe that goes out after [refusals] refusals. */
    protected abstract fun names(refusals: Int): Pair<String, String>
    final override fun duties(raw: W09Observer.Raw) = names(marks.count { it.seq < raw.seq })

    final override fun refuse(wire: S64cI2Wire.Pending) {
        if (marks.size >= allowed) return
        if (marks.size + 1 in breaking) breakRotations()
        host.wire.refusing = { marks += observer.mark() }
        super.refuse(wire)
    }

    /** No dedicated query of these rows is ever asked twice, so the whole row is one stretch without a retry. */
    final override fun segments(now: Long) =
        listOfNotNull(pressed?.let { Triple("pressure", it.first, releasedAt ?: now) }) + Triple(W09Windows.NO_RETRY, 0L, now)

    /**
     * Waits for what [done] gives the time of. That time, and not the pump that saw it, has to be no later than [limit] and the row's own
     * deadline, and before [limit] itself when [strict]. [contract] is what the product failed if it did not come in time.
     */
    protected suspend fun within(stage: String, limit: Long, contract: String? = null, strict: Boolean = false, done: suspend () -> Long?) {
        this.stage = stage
        val end = minOf(limit, rowEnd)
        while (true) {
            // Read ahead of everything else: what had come by then is in what the pump reads.
            val now = host.now()
            reading = true
            try { host.pump() } finally { reading = false }
            val at = done()
            if (at != null && at <= end && (!strict || at < limit)) return
            if (at != null || now > end) {
                val late = "$stage ${if (at != null) "came at $at, after" else "had not come by"} the ${if (end == limit) "step" else "row"}'s deadline $end"
                if (contract != null && end == limit) throw AssertionError("$row$contract: $late")
                host.pre(late, false)
            }
            delay(5)
        }
    }

    final override suspend fun waitAt(first: String, deadline: Long, predicate: suspend () -> Boolean) =
        within(first, deadline) { if (predicate()) host.now() else null }

    final override suspend fun waitFor(first: String, deadline: Long, done: suspend () -> Long?) = within(first, deadline, done = done)

    /** What the server got shows up without the app's side saying anything. */
    final override fun refreshStory(story: W09Story) = host.now() - story.readAt >= 250L

    final override suspend fun watch(story: W09Story) {
        if (!reading) host.pre("row-deadline: $stage", host.now() <= rowEnd)
        story.seals.forEach { quiet(it, story) }
        if (story.seals.any { it.closed == null } && host.coordinator.krx.value == KrxCapabilityState.VISIBLE)
            holds("sealed-quiet: KRX was shown", !observer.shownSealed())
    }

    /**
     * From the publication that seals KRX up to the one that unseals it no KRX is subscribed, asked for or shown. The order of the readings
     * the seal itself was found in decides; a subscribe that had passed its last check before the seal may still leave behind it.
     */
    private fun quiet(seal: W09Story.Seal, story: W09Story) {
        val raws = story.raws
        val here = seal.opened.seq until (seal.closed?.seq ?: Int.MAX_VALUE)
        val shut = (seal.opened.what as W09Observer.Publish).snapshot.revision
        // What was let through under an older publication, and yet is on the books behind the seal, came in no known order.
        fun broken(what: String, revision: Long?) {
            host.pre("the-order-of-$what-and-the-seal", revision != null && revision >= shut)
            holds("sealed-quiet: $what", false)
        }
        for (raw in raws) when (val what = raw.what) {
            is W09Observer.Sent -> if (KRX in what.attempt.topics) {
                val ready = raws.singleOrNull {
                    it.seq < raw.seq && (it.what as? W09Observer.Ready)?.run { request == what.attempt.requestId && revision == what.attempt.stamp.revision } == true
                }
                host.pre("a-krx-subscribe-has-one-ready", ready != null)
                if (ready!!.seq in here) broken("a subscribe", (ready.what as W09Observer.Ready).revision)
            }
            is W09Observer.Booked -> if (raw.seq in here) broken("a KRX read", what.revision)
            is W09Observer.Publish -> if (raw.seq in here) holds("sealed-quiet: KRX was published", !what.snapshot.facts.capabilityAllowed)
            is W09Observer.EffectiveKrx -> if (raw.seq in here) holds("sealed-quiet: KRX was shown", what.value != KrxCapabilityState.VISIBLE)
            else -> {}
        }
        val stray = story.wire.filter { it.request.type == "subscribe" && KRX in it.request.topics && it.at >= seal.opened.at &&
            it.at < (seal.closed?.at ?: Long.MAX_VALUE) && it.at + 1_000 < story.readAt }
        host.pre("a-subscribe-the-server-got-behind-the-seal-was-seen-leaving", stray.all { wire ->
            raws.any { (it.what as? W09Observer.Sent)?.attempt?.requestId == wire.request.requestId } })
    }

    /** Lets the server give refusal [n], and waits for it. */
    protected suspend fun refusal(n: Int) {
        allowed = n
        within("refusal-$n", host.now() + 30_000) { marks.getOrNull(n - 1)?.at }
    }

    protected suspend fun round(n: Int): Round {
        var found: Round? = null
        within("refusal-$n-is-answered", marks[n - 1].at + 20_000) {
            val story = latest
            val query = story.handovers.getOrNull(n - 1)?.let { round -> story.queries.values.singleOrNull { it.claim == W09Origin.HANDOVER_FE && it.handover === round } }
            val answer = query?.let { story.answered[it.query.order] }
            val step = answer?.let { story.moves.singleOrNull { move -> move.raw === it.answerStep && move.from.phase == KrxContestPhase.AWAITING && timed(move) } }
            if (step == null) null else answer.also { found = Round(it, step) }.behind.at
        }
        return checkNotNull(found).also {
            host.pre("refusal-$n-is-handover-$n", latest.handovers.size == n)
            host.pre("refusal-$n-is-answered-with-true", stableTrue(it.answer, if (n in breaking) W09Story.Effect.HIDDEN else W09Story.Effect.APPLIED))
        }
    }

    private fun timed(move: W09Story.Moved) = move.to.lastStepAtMillis != move.from.lastStepAtMillis

    protected fun opens(round: Round) = round.step.to.run { phase == KrxContestPhase.OPEN && streak == 1 && permitSeq > round.step.from.permitSeq }

    /** The wait that refusal number [streak] of one run has to bring, by this row's own account. */
    protected fun waits(round: Round, streak: Int) = host.pre("refusal-$streak-in-a-row-waits", round.step.to.let {
        it.phase == KrxContestPhase.HOLD && it.streak == streak && it.holdUntilMillis == round.step.raw.at + WAITS[streak - 2]
    })

    /** Keeps the rotations failing until the long seal has lasted [span], with the app hearing from the server all the while. */
    protected suspend fun sit(): W09Observer.View {
        val index = breaking.indexOf(long)
        val until = latest.seals[index].opened.at + span
        var heard = host.onRuntime { observer.received(host.general) }
        var next = host.now() + HEARD_MILLIS
        stage = "the-long-seal"
        while (host.now() < until) {
            host.pump()
            host.pre("the-seal-lasts-its-whole-length", latest.seals[index].closed == null)
            if (host.now() >= next) {
                val now = host.onRuntime { observer.received(host.general) }
                host.pre("the-app-hears-every-other-topic", now.isNotEmpty() && now.all { (topic, count) -> count > heard.getValue(topic) })
                host.pre("one-connection", handshakes() == 1)
                heard = now
                next = host.now() + HEARD_MILLIS
            }
            delay(25)
        }
        // A recovery round holds the issuer's lock from end to end: the one that was running is over once this look is through.
        return observer.look().also { mendRotations() }
    }

    private fun handshakes() = host.recorder.all().count { it.path == "/ws" }

    /** Refusal [n]'s seal comes off by [limit], and what the one dedicated query behind it brings is taken in, when [by] is given before then. */
    protected suspend fun back(n: Int, limit: Long, by: Long? = null): W09Story.Answered {
        val index = breaking.indexOf(n)
        within("the-seal-of-refusal-$n-comes-off", limit) { latest.seals[index].closed?.at }
        val closed = checkNotNull(latest.seals[index].closed)
        fun answer() = latest.queries.values.firstOrNull { it.claim == W09Origin.DEDICATED && it.raw.seq > closed.seq }?.let { latest.answered[it.query.order] }
        within("the-dedicated-answer-of-refusal-$n", by ?: (closed.at + 20_000), strict = by != null) { answer()?.behind?.at }
        return checkNotNull(answer()).also { host.pre("the-dedicated-answer-of-refusal-$n-is-true", stableTrue(it, W09Story.Effect.APPLIED)) }
    }

    protected fun closed(n: Int) = checkNotNull(latest.seals[breaking.indexOf(n)].closed)
    private fun subscribes() = observer.raws().filter { raw -> (raw.what as? W09Observer.Sent)?.let { KRX in it.attempt.topics } == true }
    /** The subscribes that spent [permit]. */
    protected fun spending(permit: Long) = subscribes().filter { raw -> (raw.what as W09Observer.Sent).run { before.consumed < permit && after.consumed == permit } }
    private fun ladders(permit: Long) = observer.ladders().count { it.permit == permit }

    /** [permit] is spent by one subscribe, and one ladder of its own gets as far as the server. */
    protected suspend fun used(permit: Long) {
        val names = names(marks.size).also { used[permit] = it }
        within("permit-$permit-is-spent", host.now() + 10_000, names.first) {
            spending(permit).firstOrNull { subscribeChecked((it.what as W09Observer.Sent).attempt.requestId) }?.at
        }
        holds(names.first, spending(permit).size == 1)
        within("permit-$permit-asks-over-rest", host.now() + 10_000, names.second) { reached(permit) }
        holds(names.second, ladders(permit) == 1)
    }

    /** Refusal [n], the third in a row, is sealed only until its own answer is in: KRX is back before the wait is over, and the timer lets it go on. */
    protected suspend fun unexpired(n: Int) {
        refusal(n)
        val round = round(n)
        waits(round, 3)
        mendRotations()
        val until = checkNotNull(round.step.to.holdUntilMillis)
        val back = back(n, until, until).behind
        host.pre("krx-is-back-before-the-wait-is-over", back.view!!.krx == KrxCapabilityState.VISIBLE)
        fun issued() = latest.issued.filter { it.step.seq > round.step.raw.seq }
        /** Whether a permit was spent behind the refusal and ahead of [end]. */
        fun spent(end: (W09Observer.Raw) -> Boolean) = subscribes().any { raw ->
            raw.seq > marks[n - 1].seq && end(raw) && (raw.what as W09Observer.Sent).run { after.consumed > before.consumed }
        }
        holds("unexpired-hold: it went on waiting", back.view.state.run { phase == KrxContestPhase.HOLD && holdSeq == round.step.to.holdSeq && !holdExpired })
        within("the-wait-of-refusal-$n-is-over", until + 5_000, "unexpired-hold") { issued().firstOrNull()?.step?.at }
        val issue = issued().first()
        holds("unexpired-hold: nothing before the wait was over", issued().none { it.step.at < until } && !spent { it.at < until })
        holds("unexpired-hold", issued().size == 1 && (issue.step.what as W09Observer.Step).event == W09Observer.StepEvent.HOLD &&
            issue.step.view!!.state.run { phase == KrxContestPhase.HOLD && holdSeq == round.step.to.holdSeq && holdUntilMillis == until && !holdExpired } &&
            !spent { it.seq < issue.step.seq })
        used(issue.permit)
    }

    /** The contest's clock stood still between [before] and [after] for longer than the quiet time, and [after] starts from nothing. */
    protected fun quietReset(before: Round, after: Round) {
        val between = before.step.raw.seq + 1 until after.step.raw.seq
        holds("quiet-reset", latest.moves.none { timed(it) && it.raw.seq in between } &&
            observer.raws().none { it.seq in between && (it.what as? W09Observer.Step)?.event == W09Observer.StepEvent.KEY } &&
            after.step.raw.at - before.step.raw.at >= QUIET_MILLIS && listOf(before, after).all { it.step.to.lastStepAtMillis == it.step.raw.at } &&
            opens(after) && after.step.to.holdUntilMillis == null)
    }

    /** From here on the server refuses whatever comes, until a whole window after refusal [n]. */
    protected suspend fun pressOn(n: Int) {
        stage = "pressure"
        val start = marks[n - 1].at
        val end = start + W09Windows.SPAN_MILLIS + 1_000
        host.pre("pressure-window-has-time-left", host.now() < end)
        pressed = start..end
        allowed = Int.MAX_VALUE
        pressUntil(end)
    }

    private fun drift() = System.currentTimeMillis() - host.now() - clocks

    override fun faults(evidence: W09Evidence) {
        super.faults(evidence)
        evidence.fact("clock-drift", drift())
        evidence.fact("refusals-at", marks.map { it.at })
        evidence.fact("permits-used", used.keys.toList())
        evidence.fact("permit-terms", used.map { (permit, names) -> "$permit:${names.first}" })
        evidence.fact("hold-timers", observer.raws().filter { (it.what as? W09Observer.Step)?.event == W09Observer.StepEvent.HOLD }.map { raw ->
            "${raw.at}: hold ${raw.view!!.state.holdSeq}, " + (latest.moves.singleOrNull { it.raw === raw }?.let { "${it.to.phase} expired=${it.to.holdExpired}" } ?: "ignored")
        })
    }

    override fun terms(story: W09Story, record: W09Record) {
        story.seals.forEach { quiet(it, story) }
        brokenAsMeant(emptyList())
        host.pre("every-seal-came-off", story.seals.size == breaking.size && story.seals.all { it.closed != null })
        val seal = story.seals[breaking.indexOf(long)]
        val closed = checkNotNull(seal.closed)
        val here = seal.opened.seq until closed.seq
        host.pre("the-long-seal-is-long-enough", closed.at - seal.opened.at >= span)
        host.pre("recovery-went-on-failing-behind-the-seal", turns().any { it.seq in here && rotated(it).failure != null })
        val dedicated = story.queries.values.filter { it.claim == W09Origin.DEDICATED }
        host.pre("one-dedicated-query-a-seal", dedicated.size == breaking.size && dedicated.withIndex().all { (n, asked) ->
            asked.raw.seq > story.seals[n].closed!!.seq && asked.raw.seq < (story.seals.getOrNull(n + 1)?.opened?.seq ?: Int.MAX_VALUE) && asked.query.attempt == 1 &&
                sends(record, W09Origin.DEDICATED, asked.query.order) == 1 && stableTrue(story.answered[asked.query.order], W09Story.Effect.APPLIED)
        })
        host.pre("nothing-was-asked-twice", story.queries.values.none { it.claim == W09Origin.REARM || it.claim == W09Origin.B2_REQUERY })
        val renewals = story.renewals.filter { !it.krx && listOf(it.sent, it.admitted, it.raw).all { raw -> raw.seq in here } && it.admitted.at < it.before &&
            (it.sent.what as W09Observer.Sent).purpose in RENEWING }.distinctBy { it.sent.seq }.size
        host.pre("the-other-leases-were-renewed-behind-the-seal: $renewals", renewals >= renewed)
        host.pre("one-connection", handshakes() == 1)
        host.pre("the-two-clocks-agree: ${drift()}", drift() in -2_000L..2_000L)
        host.pre("settled-before-the-row's-deadline", record.events.single { it.kind == W09Kind.SETTLED }.at <= rowEnd)
        checkNotNull(pressed).let { window -> host.pre("a-whole-window-of-refusals", checkNotNull(releasedAt) >= window.last &&
            marks.count { it.at >= window.first && it.at < window.first + W09Windows.SPAN_MILLIS } >= 2) }
        used.forEach { (permit, names) ->
            holds(names.first, spending(permit).size == 1)
            holds(names.second, ladders(permit) == 1)
        }
    }

    protected companion object {
        const val QUIET_MILLIS = 600_000L
        /** How long after a fault is off the next recovery round may come: its longest pause, and half a minute to spare. */
        const val RECOVERY_MILLIS = 330_000L
        private const val HEARD_MILLIS = 10_000L
        private val WAITS = longArrayOf(5_000, 10_000, 20_000)
        private val RENEWING = setOf(TopicCommandPurpose.LEASE_RENEWAL, TopicCommandPurpose.LEASE_RENEWAL_WITH_REVALIDATION)
        val PRESSED = "pressure-permit-consume" to "pressure-permit-ladder"
    }
}

/** The first refusal is sealed for 610 s: the permit its own answer brings behind the seal is the one KRX goes on with, and the contest starts afresh. */
internal class W09Carried(host: W09Host) : W09Sealed(host, W09Input.L1, listOf(1), 1, 610_000, 1, 1_140_000) {
    private var carried: Long? = null

    override fun names(refusals: Int) = if (refusals == 1) "open-carry-consume" to "open-carry-ladder" else PRESSED

    override fun consumed(raw: W09Observer.Raw, before: W09Observer.Slot, covered: Boolean) {
        if ((raw.what as W09Observer.Sent).attempt.stamp.permitSeq == carried)
            host.pre("the-carried-permit-is-the-first-to-ask-for-its-ladder", before.satisfied && !covered)
    }

    override suspend fun press(from: Long) {
        val first = round(1)
        val issued = latest.issued.filter { it.step.seq > marks[0].seq }
        host.pre("one-permit-behind-the-seal", opens(first) && issued.map { it.step } == listOf(first.step.raw) && latest.seals.single().run {
            closed == null && first.step.raw.seq > opened.seq })
        val permit = issued.single().permit.also { carried = it }
        sit()
        back(1, checkNotNull(rotations.single().off) + RECOVERY_MILLIS)
        host.pre("the-key-stood-until-the-release", observer.raws().none {
            it.seq in first.step.raw.seq..closed(1).seq && (it.what as? W09Observer.Step)?.event == W09Observer.StepEvent.KEY })
        used(permit)
        refusal(2)
        val carry = closed(1).seq until marks[1].seq
        val now = story()
        holds("open-carry-consume", now.issued.none { it.step.seq in carry } && spending(permit).count { it.seq in carry } == 1 && spending(permit).size == 1)
        quietReset(first, round(2))
        pressOn(2)
    }
}

/**
 * The fourth refusal in a row is sealed for 1,200 s, far past its wait: the permit comes with the answer that shows KRX again. The
 * third in a row, before that and after it, is sealed for a moment only, and its permit comes with the timer.
 */
internal class W09Held(host: W09Host) : W09Sealed(host, W09Input.L2, listOf(3, 4, 7), 4, 1_200_000, 2, 1_800_000) {
    private var expired: String? = null

    override fun names(refusals: Int) = when (refusals) {
        3, 7 -> "unexpired-hold" to "unexpired-hold"
        4 -> "expired-hold-consume" to "expired-hold-ladder"
        else -> PRESSED
    }

    override suspend fun press(from: Long) {
        host.pre("the-first-refusal-does-not-wait", opens(round(1)))
        refusal(2)
        waits(round(2), 2)
        unexpired(3)
        refusal(4)
        val held = round(4)
        waits(held, 4)
        val last = sit()
        expiredHold(held, last)
        refusal(5)
        quietReset(held, round(5))
        refusal(6)
        waits(round(6), 2)
        unexpired(7)
        pressOn(5)
    }

    /** The wait of [held] ran out behind the seal, whose [last] look is the one right before it was let go. */
    private suspend fun expiredHold(held: Round, last: W09Observer.View) {
        val hold = held.step.to.holdSeq
        val answer = back(4, checkNotNull(rotations.last().off) + RECOVERY_MILLIS)
        val raws = observer.raws()
        val timer = raws.firstOrNull { it.seq > held.step.raw.seq && (it.what as? W09Observer.Step)?.event == W09Observer.StepEvent.HOLD }
        host.pre("the-timer-fired-behind-the-seal", timer != null && timer.seq < closed(4).seq && timer.at >= checkNotNull(held.step.to.holdUntilMillis) &&
            timer.view!!.state.holdSeq == hold && timer.view.krx == KrxCapabilityState.HIDDEN)
        // The publication that lets KRX go again is one of them: it still finds the wait as it ran out.
        val kept = raws.filter { it.view != null && it.seq > timer!!.seq && it.seq <= closed(4).seq }
        val issued = latest.issued.filter { it.step.seq > held.step.raw.seq }
        // The answer itself, or the publication it brings, finds the wait of this very refusal run out and gives its permit.
        val x2 = latest.moves.singleOrNull { it.raw.seq in answer.seq + 1 until answer.behind.seq &&
            it.event in setOf(W09Observer.StepEvent.ANSWER, W09Observer.StepEvent.VISIBLE) &&
            it.from.run { phase == KrxContestPhase.HOLD && holdSeq == hold && holdExpired } && it.to.permitSeq == it.from.permitSeq + 1 }
        expired = "before the release ${last.state.phase} hold ${last.state.holdSeq} expired=${last.state.holdExpired}, " +
            "permits by ${issued.map { (it.step.what as W09Observer.Step).event }}"
        holds("expired-hold-permit", kept.isNotEmpty() && kept.all { it.view!!.state.run { phase == KrxContestPhase.HOLD && holdSeq == hold && holdExpired } } &&
            x2 != null && issued.singleOrNull()?.step === x2.raw)
        within("krx-is-shown-again", answer.at + 5_000, "expired-hold-exposure") {
            observer.raws().firstOrNull { it.seq > answer.seq && (it.what as? W09Observer.EffectiveKrx)?.value == KrxCapabilityState.VISIBLE }?.at
        }
        used(issued.single().permit)
    }

    override fun faults(evidence: W09Evidence) {
        super.faults(evidence)
        evidence.fact("expired-hold", expired ?: "not reached")
    }
}

/** The four recorded timelines, each read once out of this JVM, with their dedicated requests and without. No app, no send. */
internal fun w09Compare() {
    val rows = listOf("L2", "B2", "L1", "F", "BASE").map { "C02M-W09-$it" }
    // The order JUnit itself gives the methods of a class without one of its own.
    assertEquals("contract(W09-BASE):source-order", rows, PremiumGraphCutoverAcceptanceTest::class.java.declaredMethods.filter { it.name.substringBefore(' ') in rows }
        .sortedWith(compareBy({ it.name.hashCode() }, { it.name }, { it.toString() })).map { it.name.substringBefore(' ') })
    val order = W09Evidence.ORDERS.incrementAndGet()
    W09Base.close(order, W09Identity.CURRENT, W09Base.SOURCES.map { W09Ledger.SHARED.consume(it, W09Identity.CURRENT, order) }).print()
}
