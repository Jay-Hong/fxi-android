package com.jay.fxi.data.remote

import com.jay.fxi.data.entitlements.EntitlementsOutcome
import com.jay.fxi.data.entitlements.KrxContestPhase
import com.jay.fxi.data.entitlements.KrxSendMarker
import com.jay.fxi.data.entitlements.QueryOrigin
import com.jay.fxi.data.entitlements.RefreshIntent
import com.jay.fxi.data.entitlements.TopicAccessSnapshot
import com.jay.fxi.data.remote.KrxSessionIntegrationRig.Companion.KRX
import com.jay.fxi.data.remote.KrxSessionIntegrationRig.Companion.TETHER
import com.jay.fxi.data.remote.dto.TopicSubscribeRequest
import com.jay.fxi.domain.model.TopicSubscriptionSnapshot
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import org.junit.Assert.assertTrue

/**
 * [r] against a server that is always one round trip away (KRX beta slice 4): a subscribe is acknowledged, and an entitlements query
 * answered, [TRIP] after it really left. What is not the server's comes at the moment it is due: a connection opens as it is made, a
 * KRX read has its token, and a drop follows the send it is for. [reply] says what the server makes of the KRX subscribe of that
 * number, from 0. The clock only goes forward and nothing is searched for; what the product does is written down with its time, and
 * nothing is asserted on the way. Times are the scheduler's own; [since] counts them from the first KRX subscribe.
 */
internal class KrxTimedSession(val r: KrxSessionIntegrationRig, private val reply: (Int) -> Reply) {
    enum class Reply { ACCEPT, REFUSE, DROP }

    class Query(val order: Long, val at: Long, val origin: QueryOrigin, val intent: RefreshIntent, val only: Boolean) {
        val gate = CompletableDeferred<EntitlementsOutcome>()
        /** When its answer became the contest's newest truthful one, and what it left: phase, streak, KRX allowed. */
        var appliedAt: Long? = null
        var appliedState: Triple<KrxContestPhase, Int, Boolean>? = null
    }

    /** The last permit the session has spent, and the one it still owes a subscribe. */
    data class Permits(val spent: Long, val owed: Long?)

    /** A KRX subscribe the socket took: the session's permits as it went out, and right behind the session's booking of it. */
    class Send(val request: TopicSubscribeRequest, val at: Long, val before: Permits) {
        lateinit var after: Permits
        lateinit var attempt: KrxCommandAttempt
        /** A first KRX read may have spent the permit just before; the subscribe it owes is then what this one settles. */
        val spends get() = attempt.stamp.permitSeq.let { permit ->
            after.spent == permit && after.owed == null &&
                (before.spent < permit || (before.spent == permit && before.owed == permit))
        }
    }

    /** A refusal the app took in, the contest's barrier and refused permit right behind it, and KRX's epoch on the record before and behind it. */
    class Refusal(
        val request: String, val at: Long, val marker: KrxSendMarker?, val order: Long, val barrier: Long?, val rejectedPermit: Long?, val epochs: Pair<String?, String?>
    ) {
        val rotated get() = epochs.second != null && epochs.first != epochs.second
    }
    class Hold(val from: Long, val until: Long)
    /** A refusal that took their permit from KRX reads the server had already got: how many of them, and how many were cancelled right then. */
    data class Withdrawal(val at: Long, val reads: Int, val cancelled: Int)
    /** How many frames of the other topics' and of KRX the app counted for one [hear]. */
    data class Heard(val at: Long, val general: Long, val krx: Long)
    private class Due(val at: Long, val act: suspend () -> Unit)

    val queries = mutableListOf<Query>()
    val sends = mutableListOf<Send>()
    val refusals = mutableListOf<Refusal>()
    val holds = mutableListOf<Hold>()
    /** Each connection the session made, by the generation it gave it, and when it opened. */
    val opens = mutableListOf<Pair<Long, Long>>()
    /** When each permit was first published open. */
    val permits = sortedMapOf<Long, Long>()
    /** When the app took the server's yes to KRX: this subscribe's own acknowledgement, with the lease it brought. */
    val accepted = mutableListOf<Long>()
    /** Everything the access side published, and every state the session gave out, by time. */
    val shots = mutableListOf<Pair<Long, TopicAccessSnapshot>>()
    val states = mutableListOf<Pair<Long, TopicSubscriptionSnapshot>>()
    val heard = mutableListOf<Heard>()
    val withdrawals = mutableListOf<Withdrawal>()
    /** The contest's key as it stood at the start and behind every refusal and answer. */
    val contests = linkedSetOf<Any?>()
    /** The KRX reads found going on, once an instant was through, without the permit they were let out with. */
    val strays = linkedSetOf<KrxSessionIntegrationRig.Call>()
    var origin = 0L
        private set
    val now get() = r.clock.nowMillis()

    /** What the server answers a query; a row that needs a no says so here. */
    var answer: (Query) -> EntitlementsOutcome = { EntitlementsOutcome.StableActive(true) }
    /** How the server's refusal of a subscribe reaches the app. */
    var refuse: suspend (TopicSubscribeRequest) -> Unit = { r.ack(it, reject = true) }
    var lease: (Int) -> Long = { 600 }

    private val due = mutableListOf<Due>()
    private var hearing: KrxWire? = null
    private lateinit var firstConnection: Any

    private fun standing() = Permits(r.consumed, KrxSessionIntegrationRig.privateValue(checkNotNull(r.session), "krxPermitOwed") as Long?)

    private fun connection() = KrxSessionIntegrationRig.privateValue(checkNotNull(r.session), "connection")
    /** The KRX reads that are with the server and may still go on, as [shot] has it. */
    private fun reading(shot: TopicAccessSnapshot, may: Boolean) = r.krxCalls.filter { it.stage == KrxSessionIntegrationRig.Stage.BODY && permitted(it, shot) == may }
    private fun permitted(call: KrxSessionIntegrationRig.Call, shot: TopicAccessSnapshot) = shot.facts.capabilityAllowed &&
        call.read.krxPermitSeq == shot.krxPermitSeq && call.read.capabilityInvalidations == shot.capabilityInvalidations

    fun since(at: Long) = at - origin
    /** The session is still on the connection the first subscribe went out on, and never made another. */
    fun keptFirstConnection() = r.wires.size == 1 && connection() === firstConnection
    /** The queries the schedule asked at a refusal's own strength; [others] is what else was asked. */
    fun handovers() = queries.filter(::handover)
    fun others() = queries.filterNot(::handover).map { Triple(it.origin, it.intent, it.only) }
    private fun handover(query: Query) = query.origin == QueryOrigin.SCHEDULED && query.intent == RefreshIntent.FORCE_ENTITLEMENTS && !query.only
    fun at(ms: Long, act: suspend () -> Unit) { due += Due(origin + ms, act) }

    /** Up to and with the first subscribe, which has KRX in it. */
    suspend fun start() {
        r.approve()
        val held = r.snapshot.krxPermitSeq
        r.pac.onQueryStartedForTest = { order, at, origin, intent, only ->
            val query = Query(order, at, origin, intent, only)
            queries += query
            r.h.source.gates += query.gate
            due += Due(at + TRIP) { answered(query) }
        }
        r.beta!!.check.observe { shot ->
            shots += now to shot
            if (shot.facts.capabilityAllowed && shot.krxPermitSeq > held) permits.putIfAbsent(shot.krxPermitSeq, now)
        }
        r.onState = { states += now to it }
        r.onCall = { call -> if (call.topic == KRX) call.token.complete(Unit) }
        r.onWireCreated = { generation, wire -> opens += generation to now; wire.open() }
        r.wireWindow = { sent ->
            if (sent.accepted && KRX in sent.request.topics) sends += Send(sent.request, sent.at, standing())
            else if (sent.accepted) r.wire.let { wire -> due += Due(sent.at + TRIP) { if (wire === r.wire) r.ack(sent.request) } }
        }
        r.onSent = ::sent
        r.start()
        assertTrue("premise: ${r.row} the first subscribe has KRX in it", sends.size == 1)
        origin = sends.single().at
        firstConnection = checkNotNull(connection())
        contests += r.pac.krxContestView?.key
    }

    /** The other topics are heard every ten seconds, and KRX as well while [krx] says so: nobody has to ask whether anything still comes. */
    fun hear(from: Long, krx: (Long) -> Boolean = { false }) {
        at(from) {
            if (hearing === r.wire) {
                fun frames(topic: String) = r.store.snapshot.stateFor(topic).receiveGeneration
                val (general, own) = frames(TETHER) to frames(KRX)
                r.generalTick()
                if (krx(since(now))) r.krxTick()
                heard += Heard(now, frames(TETHER) - general, frames(KRX) - own)
            }
            hear(from + 10_000, krx)
        }
    }

    /** The row's own query, asked as any caller of the app would. */
    fun ask(intent: RefreshIntent) {
        r.h.parts.scope.launch { r.pac.refresh(intent) }
        r.drain()
    }

    /** On to [ms] after the first KRX subscribe, everything of that instant included. */
    suspend fun runUntil(ms: Long) {
        while (true) {
            val next = due.minByOrNull { it.at }
            if (next != null && next.at <= now) {
                due -= next
                next.act()
                r.drain()
            } else {
                val left = origin + ms - now
                if (left <= 0) return
                // Stops at every whole trip from the origin. What comes up on the way is answered a trip later, so no answer is passed by.
                r.advance(minOf(TRIP - since(now) % TRIP, left, (next?.at ?: Long.MAX_VALUE) - now))
            }
            strays += reading(r.snapshot, may = false)
        }
    }

    private fun sent(attempt: KrxCommandAttempt) {
        val index = sends.indexOfLast { it.request.requestId == attempt.requestId }
        val send = sends[index]
        send.after = standing()
        send.attempt = attempt
        val wire = r.wire
        when (reply(index)) {
            Reply.DROP -> wire.drop()
            Reply.REFUSE -> due += Due(send.at + TRIP) {
                if (wire !== r.wire) return@Due
                val before = r.issuer.reserved.size
                val epoch = r.h.store.record.krxCapabilityEpoch
                val reads = reading(r.snapshot, may = true)
                refuse(send.request)
                r.drain()
                val taken = reads.filterNot { permitted(it, r.snapshot) }
                if (taken.isNotEmpty()) withdrawals += Withdrawal(now, taken.size, taken.count { it.cancelled })
                val view = r.pac.krxContestView
                contests += view?.key
                r.issuer.reserved.drop(before).forEach {
                    refusals += Refusal(send.request.requestId, now, it.marker, it.reservation.order, view?.state?.barrier, view?.rejectedPermit,
                        epoch to r.h.store.record.krxCapabilityEpoch)
                }
                hearing = wire
            }
            Reply.ACCEPT -> due += Due(send.at + TRIP) {
                if (wire !== r.wire) return@Due
                val before = r.acknowledgements.size
                r.ack(send.request, seconds = lease(index))
                accepted += r.acknowledgements.drop(before).filter { ack ->
                    KRX in ack.accepted && ack.leases.any { it.topic == KRX && it.leaseId == "${send.request.requestId}-$KRX" }
                }.map { it.acknowledgedAtMillis }
                hearing = wire
            }
        }
    }

    private fun answered(query: Query) {
        query.gate.complete(answer(query))
        r.drain()
        val view = checkNotNull(r.pac.krxContestView)
        contests += view.key
        if (view.reapproval.truthfulOrder != query.order) return
        query.appliedAt = now
        query.appliedState = Triple(view.state.phase, view.state.streak, r.snapshot.facts.capabilityAllowed)
        if (view.state.phase == KrxContestPhase.HOLD && holds.none { it.until == view.state.holdUntilMillis })
            holds += Hold(now, checkNotNull(view.state.holdUntilMillis))
    }

    companion object {
        const val TRIP = 100L
    }
}
