package com.jay.fxi.ui.alert

import com.jay.fxi.data.alerts.AlertSettingsAccess
import com.jay.fxi.data.alerts.ComparisonAlertKrxPolicy
import com.jay.fxi.data.auth.AuthIdentityFence
import com.jay.fxi.data.entitlements.AccessFence
import com.jay.fxi.data.entitlements.DeletionAdmissionStore
import com.jay.fxi.data.entitlements.KrxContestSwitch
import com.jay.fxi.data.entitlements.OwnedPremiumAccess
import com.jay.fxi.data.entitlements.PremiumAccessState
import com.jay.fxi.data.entitlements.SnapshotTopicUseAuthority
import com.jay.fxi.data.entitlements.TopicAccessBlock
import com.jay.fxi.data.entitlements.TopicAccessFacts
import com.jay.fxi.data.entitlements.TopicAccessSnapshot
import com.jay.fxi.data.graph.GraphProtectedAdmission
import com.jay.fxi.data.remote.TopicDisplayOwner
import com.jay.fxi.data.remote.TopicGrantToken
import com.jay.fxi.data.remote.TopicSessionFence
import com.jay.fxi.data.remote.dto.ComparisonAlertHistoryItem
import com.jay.fxi.data.repository.AuthBoundResult
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * K4 (S10-39), the comparison alert history with a 달러선물 leg (`R4c/polish_r7/k4/design.astra.r1` Q4). Only the two slots that
 * offer the leg (dollar difference, tether kimchi) read under the session's KRX use, and only a read under it keeps a 달러선물
 * entry; the end of that use (withdrawal or regrant) closes the sheet, as the end of the general use does. The leg is named
 * `달러선물` with one decimal. OFF, without the KRX use, and in every other slot, the history is the general one.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ComparisonAlertHistoryKrxK4Test {
    private val alice = AuthIdentityFence("user-a", 1)
    private val owner = TopicDisplayOwner(alice, 1)
    private val grantA = TopicGrantToken(11)
    private val stamp = Instant.parse("2026-12-15T01:00:00Z")
    private val krx = ComparisonAlertKrxPolicy.LEG

    private fun snapshotOf(krx: Boolean, epoch: String = "K1") = TopicAccessSnapshot.INITIAL.copy(
        revision = 1L,
        facts = TopicAccessFacts.NONE.copy(
            token = grantA, tokenStanding = true, userBlocks = emptySet(),
            capabilityBlocks = if (krx) emptySet() else setOf(TopicAccessBlock.NOT_GRANTED),
            recordFence = AccessFence(alice.uid, "U1", epoch)
        ),
        krxPermitSeq = if (krx) 1L else 0L
    )

    private fun item(id: Int, tab: String, kind: String, left: Pair<String, String>, leftRate: Double, right: Pair<String, String>,
        rightRate: Double) = ComparisonAlertHistoryItem(id, id, tab, left.first, left.second, right.first, right.second, kind, "gte",
        8.0, leftRate, rightRate, leftRate - rightRate, null, null, false, stamp)

    private val dollarKrx = item(1, "usd", "absolute", krx, 1397.5, "hana" to "usd-krw", 1388.4)
    private val dollar = item(2, "usd", "absolute", "kb" to "usd-krw", 1390.0, "hana" to "usd-krw", 1388.4)
    private val kimchiKrx = item(3, "tether", "signed", "upbit" to "usdt-krw", 1392.0, krx, 1397.5)
    private val kimchi = item(4, "tether", "signed", "upbit" to "usdt-krw", 1392.0, "investing" to "usd-krw", 1388.0)

    private class Read(val tab: String, val kind: String, val guard: () -> Boolean) {
        val answer = CompletableDeferred<AuthBoundResult<List<ComparisonAlertHistoryItem>>>()
    }

    private inner class Rig(val test: TestScope, switchOn: Boolean) {
        var snapshot = snapshotOf(krx = true)
        private val authority = SnapshotTopicUseAuthority { snapshot }
        private val premium = OwnedPremiumAccess(alice.uid, alice.authGeneration, PremiumAccessState.PremiumConfirmed)
        val access = AlertSettingsAccess(
            { alice }, { TopicSessionFence(alice, "epoch-1", grantA) }, authority, { premium }, { true },
            GraphProtectedAdmission({ alice }, DeletionAdmissionStore()), authority, KrxContestSwitch(switchOn)
        )
        val revisions = MutableStateFlow(0L)
        val reads = mutableListOf<Read>()
        var retired = 0

        fun open(tab: String, kind: String): ComparisonAlertHistorySession {
            val read = ComparisonHistoryRead { _, t, k, guard -> Read(t, k, guard).also { reads += it }.answer.await() }
            val wiring = ComparisonHistoryWiring(access, read, revisions, emptyFlow())
            val session = ComparisonAlertHistorySession(owner, tab, kind, wiring, test.backgroundScope, ComparisonRequestSlot(),
                { true }, { retired++ })
            session.open { {} }
            test.runCurrent()
            return session
        }
        fun answer(vararg items: ComparisonAlertHistoryItem) {
            reads.last().answer.complete(AuthBoundResult({}, Result.success(items.toList())))
            test.runCurrent()
        }
        fun revise() {
            revisions.value++
            test.runCurrent()
        }
    }

    private fun ComparisonAlertHistorySession.kept() = (state.value as? ComparisonHistoryBody.Loaded)?.items

    @Test fun `K4_H01 ON the two offering slots read under the KRX use and keep their 달러선물 entries`() = runTest {
        val rig = Rig(this, switchOn = true)
        for ((slot, items) in listOf(("usd" to "absolute") to listOf(dollarKrx, dollar), ("tether" to "signed") to listOf(kimchiKrx, kimchi))) {
            val session = rig.open(slot.first, slot.second)
            assertEquals(slot, rig.reads.last().tab to rig.reads.last().kind)
            assertTrue("premise: the read is admitted while it runs", rig.reads.last().guard())
            rig.answer(*items.toTypedArray())
            assertEquals("kept under the KRX use", items, session.kept())
            session.close()
        }
    }

    @Test fun `K4_H05 a read under the KRX use is refused on the wire once that use ends`() = runTest {
        val rig = Rig(this, switchOn = true)
        rig.open("tether", "signed")
        assertTrue(rig.reads.single().guard())
        rig.snapshot = snapshotOf(krx = false)
        assertFalse("its guard is the KRX use's", rig.reads.single().guard())
    }

    @Test fun `K4_H06 an answer that arrives after the KRX use ended is never shown`() = runTest {
        for (next in listOf(snapshotOf(krx = false), snapshotOf(krx = true, epoch = "K2"))) {
            val rig = Rig(this, switchOn = true)
            val session = rig.open("usd", "absolute")
            assertEquals(ComparisonHistoryBody.Loading, session.state.value)
            rig.snapshot = next
            rig.answer(dollarKrx, dollar)
            assertNull("not published", session.state.value)
            assertEquals(1, rig.retired)
        }
    }

    @Test fun `K4_H02 the 달러선물 leg is named 달러선물 with one decimal`() {
        val usd = comparisonHistoryRow(dollarKrx)
        assertEquals(ComparisonHistoryLeg("krx", "달러선물", "1397.5"), usd.left)
        assertEquals("the spot leg keeps the tab's two decimals", "1388.40", usd.right.rate)
        assertEquals("9.10", usd.spread)
        val kimchiRow = comparisonHistoryRow(kimchiKrx)
        assertEquals("the exchange keeps whole won", "1392", kimchiRow.left.rate)
        assertEquals(ComparisonHistoryLeg("krx", "달러선물", "1397.5"), kimchiRow.right)
        assertEquals("-5.5", kimchiRow.spread)
        assertEquals("a general leg keeps its digits", "1388.00", comparisonHistoryRow(kimchi).right.rate)
    }

    @Test fun `K4_H03 the end of the KRX use closes a sheet read under it, a withdrawal or a regrant alike`() = runTest {
        for (next in listOf(snapshotOf(krx = false), snapshotOf(krx = true, epoch = "K2"))) {
            val rig = Rig(this, switchOn = true)
            val session = rig.open("usd", "absolute")
            rig.answer(dollarKrx, dollar)
            assertEquals(listOf(dollarKrx, dollar), session.kept())
            rig.snapshot = next
            rig.revise()
            assertNull("closed", session.state.value)
            assertEquals(1, rig.retired)
        }
    }

    @Test fun `K4_H04 without a KRX use, OFF or in another slot the history is the general one and outlives a withdrawal`() = runTest {
        val cases = listOf(Triple(true, false, "usd" to "absolute"), Triple(false, true, "usd" to "absolute"),
            Triple(true, true, "tether" to "absolute"), Triple(true, true, "jpy" to "absolute"))
        for ((switchOn, capability, slot) in cases) {
            val rig = Rig(this, switchOn)
            rig.snapshot = snapshotOf(krx = capability)
            val session = rig.open(slot.first, slot.second)
            val general = item(9, slot.first, slot.second, "kb" to "${slot.first}-krw", 10.0, "hana" to "${slot.first}-krw", 9.0)
                .takeUnless { slot.first == "tether" } ?: item(9, "tether", "absolute", "upbit" to "usdt-krw", 10.0, "bithumb" to "usdt-krw", 9.0)
            rig.answer(dollarKrx, kimchiKrx, general)
            assertEquals("$switchOn $capability $slot", listOf(general), session.kept())
            rig.snapshot = snapshotOf(krx = false)
            rig.revise()
            assertEquals("not closed: $switchOn $capability $slot", listOf(general), session.kept())
            assertEquals(0, rig.retired)
            session.close()
        }
    }
}
