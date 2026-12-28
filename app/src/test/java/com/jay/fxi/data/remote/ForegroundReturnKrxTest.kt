package com.jay.fxi.data.remote

import com.jay.fxi.data.auth.AuthIdentityChangedException
import com.jay.fxi.data.auth.AuthIdentityFence
import com.jay.fxi.data.entitlements.EntitlementsOutcome
import com.jay.fxi.data.entitlements.EntitlementsResult
import com.jay.fxi.data.entitlements.EntitlementsSource
import com.jay.fxi.data.entitlements.KrxCapabilityState
import com.jay.fxi.data.entitlements.KrxContestPhase
import com.jay.fxi.data.entitlements.KrxHarnessSource
import com.jay.fxi.data.entitlements.PremiumAccessCoordinator
import com.jay.fxi.data.entitlements.QueryOrigin
import com.jay.fxi.data.entitlements.RefreshIntent
import com.jay.fxi.data.graph.KrxGraphFence
import kotlinx.coroutines.ExperimentalCoroutinesApi
import org.junit.Test

/**
 * D5: what a return to the foreground puts on the screen, the socket, the bootstrap endpoint and the graph for KRX.
 *
 * The runtime is the one the factory assembles ([S6Krx4Rig]). `ForegroundReturnTest` covers how the binder and the coordinator
 * come to ask; here the coordinator is asked as the binder asks it, and only what KRX does with the answer is looked at.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ForegroundReturnKrxTest {
    private val krx = S6Krx4Rig.K

    /** Every KRX trace a user or the server could see. */
    private fun S6Krx4Rig.seen() = listOf(
        display.rowAccess, display.rowQuoteCurrent, display.rates.quotes.values.filter { it.source == "krx" },
        observation.live.quotes.values.filter { it.source == "krx" }, krx in desired,
        sends.count { krx in it.first.topics && it.first.type == "subscribe" }, krxCalls.size, drawn()
    )
    /** Production's promise for a query held to one identity: neither asked nor answered as another. */
    private class OwnedSource(private val real: KrxHarnessSource) : EntitlementsSource by real {
        override suspend fun fetchAs(owner: AuthIdentityFence, freshPremium: Boolean): EntitlementsResult {
            if (real.liveFence != owner) throw AuthIdentityChangedException()
            return real.fetch(freshPremium).also { if (real.liveFence != owner) throw AuthIdentityChangedException() }
        }
    }

    private fun put(target: Any, type: Class<*>, name: String, value: Any) =
        type.getDeclaredField(name).apply { isAccessible = true }.set(target, value)

    /**
     * The two things the application connects and this rig, whose own text is frozen, does not. Both go in before anything starts:
     * a source that can be asked as one identity, and the graph's KRX entry, without which no KRX observation is ever offered
     * whatever the session does.
     */
    private fun S6Krx4Rig.connected(): KrxGraphFence {
        put(pac, PremiumAccessCoordinator::class.java, "source", OwnedSource(world.h.source))
        return KrxGraphFence().also { put(observation.session, TopicSessionCoordinator::class.java, "krxGraphIngress", it) }
    }

    private fun S6Krx4Rig.drawn() = world.graph.count { it is TopicGraphInput.Observations && it.topic == krx }

    /** One eligible return, answered now. */
    private suspend fun S6Krx4Rig.comeBack() {
        val asked = queries.size
        val sent = world.h.source.calls.size
        pac.refreshOnForegroundReturn(world.identity, pac.probeEpochNow()); world.drain()
        eq("one query", listOf(QueryOrigin.FOREGROUND_RETURN to RefreshIntent.IF_STALE), queries.drop(asked).map { it.origin to it.intent })
        eq("one send, not premium", listOf(false), world.h.source.calls.drop(sent).map { it.freshPremium })
    }

    @Test
    fun `D5-10 a return during a KRX hold shows, subscribes, bootstraps and draws no KRX before the hold ends`() =
        s64Test("D5-10", "HOLD") { r ->
            fun phase() = r.pac.krxContestView?.state?.phase
            fun until() = checkNotNull(r.pac.krxContestView?.state?.holdUntilMillis)
            r.connected()
            r.start(leaseSeconds = 181, fullActiveAck = true) // Renewed after a second: the first request the server can refuse.
            r.acceptKrx()
            r.pre("KRX is shown before the refusals", r.display.rowAccess != null && r.display.rowQuoteCurrent)
            r.pre("KRX is drawn before the refusals", r.drawn() > 0)
            r.hold()
            repeat(2) { // The third refusal is held for ten seconds, the fourth for twenty: long enough for a return.
                r.world.advance(until() - r.world.clock.nowMillis())
                r.pre("the hold is over", phase() == KrxContestPhase.OPEN)
                r.awaiting().complete(EntitlementsOutcome.StableActive(true))
                r.world.until("held again", 1_000) { phase() == KrxContestPhase.HOLD }
            }
            val end = until()
            r.world.advance(end - r.world.clock.nowMillis() - 5_000)
            val before = r.seen()
            val permit = r.snapshot.krxPermitSeq
            r.pre("nothing of KRX is out during the hold", r.display.rowAccess == null && krx !in r.desired)

            r.comeBack()
            r.world.tick()
            r.eq("held after the return", KrxContestPhase.HOLD, phase())
            r.eq("no KRX after the return", before, r.seen())
            r.world.advance(end - r.world.clock.nowMillis() - 1)
            r.eq("held to the last millisecond", KrxContestPhase.HOLD, phase())
            r.eq("no KRX to the last millisecond", before, r.seen())
            r.eq("no permit to the last millisecond", permit, r.snapshot.krxPermitSeq)

            r.world.advance(1)
            r.eq("the hold ends when it was going to", KrxContestPhase.OPEN, phase())
            val drawn = r.drawn()
            r.world.until("KRX is subscribed again", 1_500) { r.krxSends.size > before[5] as Int }
            r.ackAllFullActive(); r.acceptKrx(1778.0)
            r.yes("KRX is shown and drawn again", r.display.rowAccess != null && r.drawn() > drawn)
        }

    @Test
    fun `D5-10 with the switch off a return answered visible shows, subscribes, bootstraps and draws no KRX`() =
        s64Test("D5-10", "OFF", on = false) { r ->
            val entry = r.connected()
            r.start(visible = false)
            r.world.advance(10_000)
            val before = r.seen()
            r.world.h.source.next = { EntitlementsOutcome.StableActive(true) }
            r.comeBack()
            r.pre("the answer was taken", r.pac.krx.value == KrxCapabilityState.VISIBLE)
            r.world.tick(); r.world.advance(60_000); r.world.tick()
            r.eq("no KRX", before, r.seen())
            r.eq("nothing of KRX at all", listOf(null, false, emptyList<Any>(), emptyList<Any>(), false, 0, 0, 0), before)
            r.eq("no KRX entered the graph", false, entry.hasIssuedCaptures)
        }
}
