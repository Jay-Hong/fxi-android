package com.jay.fxi.ui.alert

import com.jay.fxi.data.alerts.AlertLoadPhase
import com.jay.fxi.data.alerts.ComparisonAlertDraft
import com.jay.fxi.data.alerts.ComparisonAlertHandle
import com.jay.fxi.data.alerts.ComparisonAlertKrxPolicy
import com.jay.fxi.data.alerts.ComparisonAlertOutcome
import com.jay.fxi.data.alerts.ComparisonAlertPair
import com.jay.fxi.data.alerts.ComparisonAlertRowPolicy
import com.jay.fxi.data.alerts.ComparisonAlertSettingsState
import com.jay.fxi.data.auth.AuthIdentityFence
import com.jay.fxi.data.entitlements.KrxUseLifetime
import com.jay.fxi.data.remote.TopicGrantToken
import com.jay.fxi.data.remote.TopicUseLifetime
import com.jay.fxi.domain.model.ComparisonAlertSetting
import com.jay.fxi.domain.model.TopicQuoteKey
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * K4 (S10-39), the comparison section's 달러선물 holder (`R4c/polish_r7/k4/design.astra.r1` Q3): the 달러선물 rows are drawn and
 * opened only while the KRX use the list was read with stands; an opening offers the leg only under it, on the dollar-tab
 * difference and the tether kimchi slots; once that use ends an opening carrying the leg closes (pending or not) and any other
 * keeps its input and loses the choice.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ComparisonAlertSectionKrxK4Test {
    private val alice = AuthIdentityFence("user-a", 1)
    private val krxUse = KrxUseLifetime(TopicUseLifetime(TopicGrantToken(11), 0L), "K1", 0L)
    private val regrant = KrxUseLifetime(TopicUseLifetime(TopicGrantToken(11), 0L), "K2", 0L)
    private val leg = ComparisonAlertKrxPolicy.LEG
    private val kb = "kb" to "usd-krw"
    private val hana = "hana" to "usd-krw"
    private val shinhan = "shinhan" to "usd-krw"
    private val upbit = "upbit" to "usdt-krw"

    private fun row(id: Int, tab: String, kind: String, left: Pair<String, String>, right: Pair<String, String>) =
        ComparisonAlertSetting(id, alice.uid, tab, left.first, left.second, right.first, right.second, kind, "gte", 3.0, true,
            false, null, null, Instant.fromEpochMilliseconds(0), null)

    private val dollar = row(1, "usd", "absolute", kb, hana)
    private val dollarKrx = row(2, "usd", "absolute", leg, kb)
    private val kimchiKrx = row(3, "tether", "signed", upbit, leg)
    private val quotes: ComparisonQuotes = mapOf(TopicQuoteKey("kb", "usd-krw") to 1388.0,
        TopicQuoteKey("hana", "usd-krw") to 1389.0, TopicQuoteKey(leg.first, leg.second) to 1397.5,
        TopicQuoteKey("upbit", "usdt-krw") to 1392.0)

    private fun read(krx: KrxUseLifetime?, vararg rows: ComparisonAlertSetting) = ComparisonAlertSettingsState(
        AlertLoadPhase.Ready, alice, ComparisonAlertRowPolicy.adopt(alice.uid, rows.toList(), ComparisonAlertKrxPolicy.forKrx(krx != null)),
        krx)

    private class Source : ComparisonAlertSectionSource {
        override val state = MutableStateFlow(ComparisonAlertSettingsState())
        var standing: KrxUseLifetime? = null
        val adds = mutableListOf<ComparisonAlertDraft>()
        val edits = mutableListOf<Pair<Int, ComparisonAlertDraft>>()
        val handles = mutableListOf<ComparisonAlertHandle>()
        val deletes = mutableListOf<Int>()
        override fun ensure() = Unit
        override fun authoritative() = Unit
        override fun add(identity: AuthIdentityFence, draft: ComparisonAlertDraft) =
            ComparisonAlertHandle().also { adds += draft; handles += it }
        override fun edit(identity: AuthIdentityFence, oldId: Int, originPair: ComparisonAlertPair, draft: ComparisonAlertDraft) =
            ComparisonAlertHandle().also { edits += oldId to draft; handles += it }
        override fun setEnabled(identity: AuthIdentityFence, id: Int, enabled: Boolean) = ComparisonAlertHandle()
        override fun delete(identity: AuthIdentityFence, id: Int) = ComparisonAlertHandle().also { deletes += id }
        var withdrawAfterKrxRead = false
        override fun krxStands(krx: KrxUseLifetime): Boolean {
            val stands = krx == standing
            if (withdrawAfterKrxRead) standing = null
            return stands
        }
    }

    private fun rig(tab: String = "usd", kind: String = "absolute",
        body: suspend TestScope.(Source, ComparisonAlertSectionHolder) -> Unit) = runTest {
        val scope = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler))
        val source = Source()
        source.state.value = read(krxUse, dollar, dollarKrx, kimchiKrx)
        source.standing = krxUse
        val holder = ComparisonAlertSectionHolder(source, alice, tab, kind, scope, { true }, { false }, { quotes }, { it() })
        try {
            body(this, source, holder)
        } finally {
            scope.cancel()
        }
    }

    private fun loaded(body: ComparisonSectionBody) = (body as ComparisonSectionBody.Loaded).rows.map { it.id }

    @Test fun `K4_E01 the 달러선물 rows are drawn only while the KRX use they were read with stands`() {
        val source = Source()
        val state = read(krxUse, dollar, dollarKrx, kimchiKrx)
        source.standing = krxUse
        assertEquals(listOf(1, 2), loaded(state.body(alice, "usd", "absolute", source::krxStands)))
        assertEquals(listOf(3), loaded(state.body(alice, "tether", "signed", source::krxStands)))
        assertEquals("the default draws none", listOf(1), loaded(state.body(alice, "usd", "absolute")))
        source.standing = regrant
        assertEquals("another generation is not the one read", listOf(1), loaded(state.body(alice, "usd", "absolute", source::krxStands)))
        source.standing = null
        assertEquals(listOf(1), loaded(state.body(alice, "usd", "absolute", source::krxStands)))
        assertEquals(emptyList<Int>(), loaded(state.body(alice, "tether", "signed", source::krxStands)))
        source.standing = krxUse
        assertEquals("a list without a KRX use draws none", listOf(1),
            loaded(state.copy(krx = null).body(alice, "usd", "absolute", source::krxStands)))
    }

    @Test fun `K4_E02 an add under the standing use offers the leg first and sends it, the other slots never`() = rig { source, holder ->
        holder.add()
        val token = holder.editor!!
        assertEquals(ComparisonKrxDisplay.EXTRA, token.fields.extra)
        assertEquals(krxUse, token.krx)
        assertEquals("the leg first", leg, token.fields.candidates().first())
        holder.change(token) { f, q -> f.select(leg, false, q) }
        holder.change(token) { f, q -> f.select(hana, true, q) }
        assertTrue(holder.canSave(token))
        holder.save(token)
        runCurrent()
        assertEquals(ComparisonAlertPair("usd", "absolute", leg, hana), source.adds.single().pair)
    }

    @Test fun `K4_E03 the tether difference slot offers no leg even under the use`() = rig("tether", "absolute") { _, holder ->
        holder.add()
        val token = holder.editor!!
        assertNull(token.fields.extra)
        assertNull(token.krx)
        assertFalse(leg in token.fields.candidates() || leg in token.fields.candidates(true))
    }

    @Test fun `K4_E04 a withdrawal keeps an opening without the leg and only takes the choice`() = rig { source, holder ->
        holder.add()
        val token = holder.editor!!
        holder.change(token) { f, q -> f.select(kb, false, q) }
        holder.change(token) { f, q -> f.select(shinhan, true, q) }
        source.standing = null
        assertTrue("no leg selected: still drawn", holder.standing(token))
        holder.reconcile()
        assertSame(token, holder.editor)
        assertNull(token.krx)
        assertNull(token.fields.extra)
        assertEquals(listOf(kb, shinhan), token.fields.selection)
        assertFalse(leg in token.fields.candidates())
        assertTrue(holder.canSave(token))
    }

    @Test fun `K4_E05 a withdrawal or a regrant closes an opening carrying the leg`() {
        for (end in listOf<Source.() -> Unit>({ standing = null }, { standing = regrant; state.value = read(regrant, dollar, dollarKrx) })) {
            rig { source, holder ->
                holder.add()
                val token = holder.editor!!
                holder.change(token) { f, q -> f.select(leg, false, q) }
                holder.change(token) { f, q -> f.select(kb, true, q) }
                source.end()
                assertFalse("not drawn", holder.standing(token))
                assertFalse("not saved", holder.canSave(token))
                holder.reconcile()
                assertNull(holder.editor)
                holder.save(token)
                assertEquals(0, source.adds.size)
            }
        }
    }

    @Test fun `K4_E06 a pending edit of a 달러선물 row closes at the withdrawal and its late answer lands nowhere`() = rig { source, holder ->
        holder.edit(dollarKrx)
        val token = holder.editor!!
        assertEquals(ComparisonKrxDisplay.EXTRA, token.fields.extra)
        holder.change(token) { f, _ -> f.copy(threshold = 4.0) }
        holder.save(token)
        assertTrue(token.pending)
        assertEquals(listOf(2), source.edits.map { it.first })
        source.standing = null
        holder.reconcile()
        assertNull("pending or not", holder.editor)
        source.handles.single().finish(ComparisonAlertOutcome.Saved(dollarKrx.copy(threshold = 4.0)))
        runCurrent()
        assertNull(holder.editor)
        assertNull(holder.rowMessage)
    }

    @Test fun `K4_E07 without the standing use a 달러선물 row neither opens nor asks to delete, and a shown confirmation closes`() =
        rig { source, holder ->
            holder.askDelete(dollarKrx)
            val confirm = holder.confirm!!
            source.standing = null
            assertFalse(holder.standing(confirm))
            holder.reconcile()
            assertNull(holder.confirm)
            holder.edit(dollarKrx)
            assertNull(holder.editor)
            holder.askDelete(dollarKrx)
            assertNull(holder.confirm)
            holder.edit(dollar)
            assertNotNull("a general row still opens", holder.editor)
            assertNull(holder.editor!!.fields.extra)
        }

    @Test fun `K4_E08 a regrant reading the same 달러선물 row again closes the confirmation asked under the first use`() {
        for (reconciled in listOf(true, false)) {
            rig { source, holder ->
                holder.askDelete(dollarKrx)
                val stale = holder.confirm!!
                assertTrue("premise: drawn under K1", holder.standing(stale))
                source.standing = regrant
                source.state.value = read(regrant, dollar, dollarKrx)
                assertFalse("the same id and pair read again under K2 is another generation", holder.standing(stale))
                if (reconciled) {
                    holder.reconcile()
                    assertNull("closed at the next reconcile", holder.confirm)
                }
                holder.delete(stale)
                assertNull(holder.confirm)
                assertEquals("the old callback deletes nothing", emptyList<Int>(), source.deletes)
                holder.askDelete(dollarKrx)
                val fresh = holder.confirm!!
                assertTrue("asked again under K2", holder.standing(fresh))
                holder.delete(fresh)
                assertNull(holder.confirm)
                assertEquals("one delete, from the confirmation asked under K2", listOf(dollarKrx.id), source.deletes)
            }
        }
        rig { source, holder ->
            source.withdrawAfterKrxRead = true
            holder.askDelete(dollarKrx)
            assertNull("no confirmation when the KRX use ends during capture", holder.confirm)
        }
        rig { source, holder ->
            holder.askDelete(dollar)
            val general = holder.confirm!!
            source.standing = regrant
            source.state.value = read(regrant, dollar, dollarKrx)
            assertTrue("a general row's confirmation is no KRX use's", holder.standing(general))
            holder.reconcile()
            assertSame(general, holder.confirm)
            holder.delete(general)
            assertEquals(listOf(dollar.id), source.deletes)
        }
    }

    @Test fun `K4_E09 a KRX use ending while the edit opening reads it again opens no sheet for a 달러선물 row`() =
        rig { source, holder ->
            source.withdrawAfterKrxRead = true
            holder.edit(dollarKrx)
            assertNull("no sheet when the KRX use ends between finding the row and making the opening", holder.editor)
        }
}
