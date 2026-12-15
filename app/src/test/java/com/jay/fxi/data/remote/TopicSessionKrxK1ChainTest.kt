package com.jay.fxi.data.remote

import com.jay.fxi.S64HeadWorld
import com.jay.fxi.data.local.RateRowPreferenceStore
import com.jay.fxi.domain.model.FreeTab
import com.jay.fxi.domain.model.RateRowList
import com.jay.fxi.domain.model.RateRowPreference
import com.jay.fxi.ui.premium.PremiumTopicConsumer
import com.jay.fxi.ui.premium.PremiumTopicUiState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * K1 b1, the JVM half (2026-12-15): the runtime the factory assembles with the KRX switch on in the test only ([S6Krx4Rig]: the
 * shared switch as the desired producer, the PAC snapshot as the memory snapshot), the real topic session, the real premium consumer
 * and presenter. Grant → the dollar row arrives with the close and the tether row with a tether delivery; revocation takes the row
 * away without a new price and drops a sheet answer drawn under it; a regrant with the same close brings it back.
 * The device half draws the same states through the real `PremiumTopicRoute` (`PremiumTopicKrxRowsK1DeviceTest`).
 */
@OptIn(ExperimentalCoroutinesApi::class)
class TopicSessionKrxK1ChainTest {
    private val close = "2026-09-26T15:45:00+09:00"

    private class Rows : RateRowPreferenceStore {
        val writes = mutableListOf<Pair<RateRowList, RateRowPreference>>()
        override suspend fun preferences(uid: String) = emptyMap<RateRowList, RateRowPreference>()
        override suspend fun remember(uid: String, list: RateRowList, preference: RateRowPreference) { writes += list to preference }
    }

    private fun PremiumTopicUiState.rowIds() = rateSections.flatMap { s -> s.rows.map { it.id } }

    @Test fun b1_grantRevokeRegrant_throughTheRealSessionAndConsumer() = s64Test("K1-B1", "chain") { r ->
        r.world.bodyHold = setOf(S6Krx4Rig.K) // no KRX price from the REST twin: the first one is the close below
        r.start()
        val identity = r.world.identity
        val focus = MutableStateFlow<OwnedTopicFocus?>(OwnedTopicFocus(identity, FreeTab.USD))
        val scope = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler))
        val rows = Rows()
        val consumer = PremiumTopicConsumer(r.world.runtime.display, focus, { r.world.identity }, rows,
            { _, _ -> }, {}, { _, _ -> }, scope)
        fun closeFrame() { r.world.wire.deliver(S64HeadWorld.krxFrame(1397.5).replace("2026-09-26T10:20:00+09:00", close)); r.world.drain() }
        try {
            consumer.start(); r.world.drain()
            r.world.wire.deliver(TopicSessionKrxHarness.tetherFrame(1400.0, "2026-09-26T15:44:00+09:00")); r.world.drain()
            fun usd(): PremiumTopicUiState { focus.value = OwnedTopicFocus(identity, FreeTab.USD); r.world.drain(); return consumer.currentState().ui }
            fun tether(): PremiumTopicUiState { focus.value = OwnedTopicFocus(identity, FreeTab.TETHER); r.world.drain(); return consumer.currentState().ui }

            // ① granted, no KRX price yet: the ordinary rows only.
            r.yes("no KRX row before a KRX price", "krx" !in usd().rowIds())
            r.pre("the bank row is drawn", "kb" in usd().rowIds())

            // ② the close arrives.
            closeFrame()
            val dollar = usd().rateSections.flatMap { it.rows }.single { it.id == "krx" }
            r.eq("the dollar row is 달러선물", "달러선물", dollar.label)
            assertEquals("contract(K1-B1): chain/at the close", 1397.5, dollar.value, 0.0)
            r.yes("the sheet offers it", usd().rowEditors.single().entries.any { it.code == "krx" })
            r.yes("the tether delivery before reaches the tether table", "krx" in tether().rowIds())

            // ③ revocation, with no new price: the row and the sheet entry go, the bank rows stay, an old answer is dropped.
            val drawn = usd()
            r.world.refresh(false)
            r.pre("the capability is lost", !r.snapshot.facts.capabilityAllowed)
            val revoked = usd()
            r.yes("no KRX row after revocation", "krx" !in revoked.rowIds())
            r.yes("no KRX in the sheet after revocation", revoked.rowEditors.single().entries.none { it.code == "krx" })
            r.yes("the bank rows stay", "kb" in revoked.rowIds())
            // The answer is submitted on the dollar tab it was drawn on, so the tab check cannot drop it.
            val order = drawn.rowEditors.single().entries.map { it.code }
            consumer.applyRowPreference(checkNotNull(drawn.owner), FreeTab.USD, RateRowList.FX_BANKS, order, order.reversed(),
                emptySet(), expectedAccess = drawn.rowAccess)
            r.world.drain()
            r.yes("a sheet answer drawn under the revoked access stores nothing", rows.writes.isEmpty())
            r.yes("nor on the tether tab", "krx" !in tether().rowIds())
            // A close that arrives late, after the revocation, draws nothing either.
            closeFrame()
            r.yes("a late close after the revocation draws no KRX row", "krx" !in usd().rowIds())
            r.yes("nor a KRX sheet entry", usd().rowEditors.single().entries.none { it.code == "krx" })

            // ④ regrant: a new use, a new capture, and the same close again.
            val sent = r.krxSends.size
            r.world.refresh(true)
            r.world.until("the regrant sends a new actual capture", 2_100) { r.krxSends.size > sent }
            r.world.ackAll()
            closeFrame()
            r.yes("the same close brings the dollar row back", "krx" in usd().rowIds())
            // The first use's sheet, KRX offered again: its answer is still dropped, and the regranted sheet's answer is stored.
            val again = usd()
            val regranted = checkNotNull(again.owner)
            consumer.applyRowPreference(regranted, FreeTab.USD, RateRowList.FX_BANKS, order, order.reversed(),
                emptySet(), expectedAccess = drawn.rowAccess)
            r.world.drain()
            r.yes("the first use's answer stores nothing after the regrant", rows.writes.isEmpty())
            val fresh = again.rowEditors.single().entries.map { it.code }
            consumer.applyRowPreference(regranted, FreeTab.USD, RateRowList.FX_BANKS, fresh, fresh.reversed(),
                emptySet(), expectedAccess = again.rowAccess)
            r.world.drain()
            r.eq("positive control: the regranted sheet's answer is stored", 1, rows.writes.size)
            r.world.wire.deliver(TopicSessionKrxHarness.tetherFrame(1444.0, "2026-09-26T15:46:00+09:00")); r.world.drain()
            r.yes("and the tether row, once this grant's tether frame is in", "krx" in tether().rowIds())
        } finally { scope.cancel() }
    }
}
