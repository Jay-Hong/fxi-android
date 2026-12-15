package com.jay.fxi.ui.alert

import com.jay.fxi.data.alerts.AlertLoadPhase
import com.jay.fxi.data.alerts.ManualRefreshState
import com.jay.fxi.data.alerts.SourceAlertDraft
import com.jay.fxi.data.alerts.SourceAlertEdit
import com.jay.fxi.data.alerts.SourceAlertKrxPolicy
import com.jay.fxi.data.alerts.SourceAlertSaveOutcome
import com.jay.fxi.data.alerts.SourceAlertSaveRequest
import com.jay.fxi.data.alerts.SourceAlertSettingsState
import com.jay.fxi.data.auth.AuthIdentityFence
import com.jay.fxi.data.entitlements.KrxUseLifetime
import com.jay.fxi.data.local.SourceSelectionSnapshot
import com.jay.fxi.data.remote.TopicGrantToken
import com.jay.fxi.data.remote.TopicUseLifetime
import com.jay.fxi.domain.model.AlertCondition
import com.jay.fxi.domain.model.SourceAlertSetting
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * K3 (S10-37), the dollar tab's 달러선물 section holder (`R4c/polish_r7/k3/design.astra.r1` Q3): it never prepares, reads or
 * writes the remembered exchange; its rows exist only in a list read under the session's KRX use and are the 달러선물 pair only;
 * an add sends the pair's asset and the price as typed on the 0.1 grid.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SourceAlertSectionKrxK3Test {
    private val alice = AuthIdentityFence("user-a", 1)
    private val stamp = Instant.parse("2026-12-15T01:00:00Z")
    private val krxUse = KrxUseLifetime(TopicUseLifetime(TopicGrantToken(11), 0L), "K1", 0L)
    private val scopeUsd = SourceAlertTabScope.USD_KRX

    private fun row(id: Int, source: String, asset: String, threshold: Double = 1400.5) =
        SourceAlertSetting(id, "user-a", source, asset, AlertCondition.ABOVE, threshold, true, false, null, stamp, stamp, null)

    private fun krxRow(id: Int) = row(id, SourceAlertKrxPolicy.SOURCE, SourceAlertKrxPolicy.ASSET)

    /** Every call counted, the remembered-exchange reads included. */
    private class Source : SourceAlertSectionSource {
        override val settings = MutableStateFlow(SourceAlertSettingsState(AlertLoadPhase.Idle, null, null))
        override val manualRefresh = MutableStateFlow(ManualRefreshState())
        private val memory = MutableStateFlow<SourceSelectionSnapshot>(SourceSelectionSnapshot.None)
        var selectionReads = 0
        override val selection: StateFlow<SourceSelectionSnapshot> get() = memory.also { selectionReads++ }
        var prepares = 0
        val accepted = mutableListOf<String>()
        val adds = mutableListOf<SourceAlertDraft>()
        val handles = mutableListOf<SourceAlertSaveRequest>()
        override suspend fun prepareSelection(identity: AuthIdentityFence) { prepares++ }
        override fun acceptAddedSource(identity: AuthIdentityFence, sourceCode: String) { accepted += sourceCode }
        override fun ensure() = Unit
        override fun authoritative() = Unit
        override fun manual() = Unit
        override fun addAlert(draft: SourceAlertDraft) = SourceAlertSaveRequest().also { adds += draft; handles += it }
        override fun editAlert(id: Int, edit: SourceAlertEdit) = SourceAlertSaveRequest().also { handles += it }
        override fun setEnabled(id: Int, enabled: Boolean) = Unit
        override fun delete(id: Int) = Unit
    }

    private fun rig(body: suspend TestScope.(Source, SourceAlertSectionHolder) -> Unit) = runTest {
        val scope = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler))
        val source = Source()
        val holder = SourceAlertSectionHolder(
            source, alice, scopeUsd.sources, scope, isShown = { true },
            liveQuotes = { mapOf(SourceAlertKrxPolicy.SOURCE to 1401.3, "upbit" to 1500.0) },
            permission = { it() }, enableNotifications = {}, tabScope = scopeUsd
        )
        try {
            body(this, source, holder)
        } finally {
            scope.cancel()
        }
    }

    @Test fun `K3_S01 the 달러선물 add never touches the remembered exchange and sends the pair's asset and 0_1 price`() = rig { source, holder ->
        source.settings.value = SourceAlertSettingsState(AlertLoadPhase.Ready, listOf(row(1, "upbit", "usdt-krw")), alice, krxUse)
        holder.start(); runCurrent()
        holder.openAdd()
        assertNotNull("the add opens with no settled selection", holder.editor)
        val open = holder.editor!!
        assertEquals("the one source", SourceAlertKrxPolicy.SOURCE, open.input.source)
        holder.input(open, open.input.copy(thresholdText = "1400.1"))
        holder.submit(open)
        runCurrent()
        val draft = source.adds.single()
        assertEquals(SourceAlertKrxPolicy.SOURCE, draft.source)
        assertEquals(SourceAlertKrxPolicy.ASSET, draft.asset)
        assertEquals(1400.1, draft.threshold, 0.0)
        source.handles.single().finish(SourceAlertSaveOutcome.Saved(krxRow(7)))
        runCurrent()
        assertEquals("no prepare", 0, source.prepares)
        assertEquals("no read", 0, source.selectionReads)
        assertEquals("no write", emptyList<String>(), source.accepted)
    }

    @Test fun `K3_S02 without the KRX use there is no row and no add, and only the 달러선물 pair is a row`() = rig { source, holder ->
        val rows = listOf(row(1, "upbit", "usdt-krw"), krxRow(2))
        source.settings.value = SourceAlertSettingsState(AlertLoadPhase.Ready, rows, alice, null)
        holder.start(); runCurrent()
        holder.openAdd()
        assertNull("no KRX use: no add", holder.editor)
        holder.openEdit(krxRow(2))
        assertNull("no KRX use: no row", holder.editor)
        source.settings.value = SourceAlertSettingsState(AlertLoadPhase.Ready, rows, alice, krxUse)
        runCurrent()
        holder.openEdit(rows[0])
        assertNull("an exchange row is not this tab's", holder.editor)
        holder.openEdit(krxRow(2))
        assertNotNull("the 달러선물 row opens", holder.editor)
        assertEquals("and still no memory access", 0, source.selectionReads + source.prepares)
    }
}
