package com.jay.fxi.data.remote

import com.jay.fxi.S64HeadWorld
import com.jay.fxi.data.entitlements.EntitlementsOutcome
import com.jay.fxi.data.entitlements.KrxContestPhase
import kotlinx.coroutines.ExperimentalCoroutinesApi
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * K1 (2026-12-15, `R4c/polish_r7/krx_k1_minimal_diff.r1.md`): what the session publishes for the KRX rows.
 *
 * [TopicDisplayState.rowAccess] is the current KRX use as the latest access snapshot still admits it, [TopicDisplayState.rowQuoteCurrent]
 * says the held price was adopted under that use, and [TopicDisplayState.tetherReceived] is a real tether delivery. Every row runs the
 * runtime the factory assembles, as production does: the shared switch installed as the KRX desired producer and the PAC snapshot as the
 * memory snapshot ([S6Krx4Rig]; ON is the test's beta PAC, OFF the real OFF assembly). The A1b rig is not used: its session has a
 * static KRX desire and no installed producer, so it is not the path K1 publishes on.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class TopicSessionKrxRowAccessK1Test {
    private val close = "2026-09-26T15:45:00+09:00"
    private val tether = "usdt:krw"

    /** One KRX frame with a fixed time, so a repeat is the same quote rather than a newer one. */
    private fun S6Krx4Rig.closeFrame(rate: Double = 1397.5) {
        world.wire.deliver(S64HeadWorld.krxFrame(rate).replace("2026-09-26T10:20:00+09:00", close)); world.drain()
    }
    /** The decoder's tether payload (`usdt_krw`); the S6 world's own `frame("usdt:krw")` does not decode as a tether delivery. */
    private fun S6Krx4Rig.tetherFrame(rate: Double = 1444.0) {
        world.wire.deliver(TopicSessionKrxHarness.tetherFrame(rate, "2026-09-26T15:46:00+09:00")); world.drain()
    }
    private fun S6Krx4Rig.has(rate: Double) = display.rates.quotes.values.any { it.source == "krx" && it.rate == rate }
    private fun S6Krx4Rig.krxCount() = display.rates.quotes.keys.count { it.source == "krx" }

    /** Live with a held close, as the session holds one after a KRX acceptance. */
    private suspend fun S6Krx4Rig.live(leaseSeconds: Long = 600, fullActiveAck: Boolean = false) {
        start(leaseSeconds = leaseSeconds, fullActiveAck = fullActiveAck); acceptKrx(); closeFrame()
        pre("the close was adopted", has(1397.5))
    }

    /** The real contest round trip: a refusal opens AWAITING, a fresh true reopens with a new permit, and the new capture is acked. */
    private suspend fun S6Krx4Rig.awaitThenReopen() {
        val permit = snapshot.krxPermitSeq
        val awaiting = pureAwaiting()
        yes("AWAITING withdraws row access", display.rowAccess == null)
        yes("AWAITING keeps the price", has(1397.5))
        awaitPureQuery(awaiting)
        awaiting.response.complete(EntitlementsOutcome.StableActive(true)); world.drain()
        pre("the fresh true reopens with a new permit",
            pac.krxContestView?.state?.phase == KrxContestPhase.OPEN && snapshot.krxPermitSeq > permit && snapshot.facts.capabilityAllowed)
        ackAllFullActive()
    }

    @Test fun s01_admittedUsePublishesRowAccess_tetherWaitsForATetherFrame() = s64Test("K1-S01", "main") { r ->
        r.world.bodyHold = setOf(tether) // a tether REST twin counts as a delivery too; hold it so only the socket can
        r.live()
        val access = r.display.rowAccess
        r.yes("an admitted KRX use publishes row access", access != null)
        r.yes("the published access holds now", access!!.invoke())
        r.yes("the held close was adopted under that use", r.display.rowQuoteCurrent)
        r.yes("a KRX frame is not a tether delivery", !r.display.tetherReceived)
        r.tetherFrame()
        r.yes("a real tether frame sets tetherReceived", r.display.tetherReceived)
        r.eq("a republication under the same use keeps an equal access", access, r.display.rowAccess)
    }

    @Test fun s02_capabilityLossClearsRowAccess_andTheOldAccessAnswersFalse() = s64Test("K1-S02", "main") { r ->
        r.live(); r.tetherFrame()
        val access = r.display.rowAccess
        r.pre("access before the loss", access != null && r.display.tetherReceived)
        r.world.refresh(false)
        r.pre("the capability is lost", !r.snapshot.facts.capabilityAllowed)
        assertNull("contract(K1-S02): main/no row access after the capability loss", r.display.rowAccess)
        r.yes("the access a screen still holds answers false", !access!!.invoke())
        r.yes("no current quote without access", !r.display.rowQuoteCurrent)
        r.yes("tetherReceived is only published with access", !r.display.tetherReceived)
    }

    /**
     * The unresolved case of the minimal diff: after a contest round trip the new use is admitted, the price kept through it belongs to
     * the old one, and the server answers again with the very same close. [TopicRates.merge] keeps the held object for an equal instant,
     * so without re-attestation the row would stay hidden until the next trade.
     */
    @Test fun s03_theSameCloseAfterAContestIsCurrentAgain() = s64Test("K1-S03", "awaiting-reopen") { r ->
        r.live(leaseSeconds = 181, fullActiveAck = true)
        val first = r.display.rowAccess
        r.pre("current before the contest", first != null && r.display.rowQuoteCurrent)
        r.awaitThenReopen()
        val second = r.display.rowAccess
        r.pre("the new use is admitted", second != null && second.invoke())
        assertNotEquals("precondition(K1-S03/awaiting-reopen): a different use than before the contest", first, second)
        r.pre("the kept close still belongs to the old use", !r.display.rowQuoteCurrent && r.has(1397.5))
        r.closeFrame()
        r.yes("the repeated close is re-attested under the new use", r.display.rowQuoteCurrent)
        r.eq("still one KRX quote", 1, r.krxCount())
        r.yes("the same close", r.has(1397.5))
    }

    /** A different price at the same instant is not a repeat: the held one stays, and so does its old scope. */
    @Test fun s04_aDifferentPriceAtTheSameInstantDoesNotReattest() = s64Test("K1-S04", "awaiting-reopen") { r ->
        r.live(leaseSeconds = 181, fullActiveAck = true)
        r.awaitThenReopen()
        r.pre("the kept close belongs to the old use", !r.display.rowQuoteCurrent)
        r.closeFrame(1399.0)
        r.yes("the earlier of two equal instants is kept", r.has(1397.5) && !r.has(1399.0))
        r.yes("a different value does not re-attest the held one", !r.display.rowQuoteCurrent)
    }

    @Test fun s05_offPublishesNoRowAccess() = s64Test("K1-S05", "OFF", on = false) { r ->
        r.start(); r.tetherFrame(); r.closeFrame(1555.0)
        r.pre("OFF has a live owner", r.display.owner != null)
        r.pre("the tether frame was shown", r.display.rates.quotes.values.any { it.rate == 1444.0 })
        assertNull("contract(K1-S05): OFF/OFF publishes no row access", r.display.rowAccess)
        r.yes("OFF publishes no current KRX quote", !r.display.rowQuoteCurrent)
        r.yes("OFF publishes no tether gate", !r.display.tetherReceived)
        assertEquals("contract(K1-S05): OFF/OFF shows no KRX quote", 0, r.krxCount())
    }
}
