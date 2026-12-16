package com.jay.fxi.data.alerts

import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import com.jay.fxi.data.auth.AuthIdentityFence
import com.jay.fxi.data.entitlements.*
import com.jay.fxi.data.remote.AuthenticatedEndpoint
import com.jay.fxi.data.remote.TopicGrantToken
import com.jay.fxi.data.remote.TopicSessionFence
import com.jay.fxi.data.repository.AuthBoundResult
import com.jay.fxi.domain.model.*
import com.jay.fxi.service.*
import javax.inject.Provider
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.datetime.Instant
import org.junit.Assert.*
import org.junit.Test
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.onSubscription
import kotlinx.coroutines.test.*

@OptIn(ExperimentalCoroutinesApi::class)
class K3bRegistryTapContractTest {
    private fun TestScope.owners(bank: Boolean = true): JourneyOwners {
        val process = object : LifecycleOwner {
            override val lifecycle = LifecycleRegistry.createUnsafe(this)
        }
        process.lifecycle.currentState = Lifecycle.State.STARTED
        return JourneyOwners(backgroundScope, AuthIdentityFence("A", 1), { testScheduler.currentTime }, process.lifecycle, bank)
    }

    private fun JourneyOwners.tap(fields: Map<String, Any?>, cold: Boolean = false,
                                  context: AlertTapContext = bus.pendingTapIntake().context()): AlertEvent.PendingTap {
        val extras = S6TypedTapExtras(fields)
        val intake = bus.pendingTapIntake()
        val result = if (cold) AlertTapEntry.intakeNew(extras, false, intake, context)
            else AlertTapEntry.intakeWarm(extras, intake, context)
        val carrier = AlertEvent.PendingTap((result as AlertTapCaptureResult.CAPTURED).ticket)
        if (cold) assertTrue(AlertTapEntry.forwardRoot(carrier, bus::forwardPendingTap) { assertEquals(carrier, it) })
        assertEquals(emptyMap<String, Any?>(), extras.values)
        return carrier
    }

    @Test fun realOwnersConsumeOnlyTheirFamilyOnce() = runTest {
        for (vmFirst in listOf(true, false)) {
            val r = owners()
            var vmCallbacks = 0
            fun attachVm() = backgroundScope.launch {
                var lease: AutoCloseable? = null
                try {
                    r.bus.events.onSubscription { lease = r.bus.registerPendingTapConsumer() }.collect { event ->
                        if (event is AlertEvent.PendingTap) r.bus.consumePendingTap(event) { vmCallbacks++; AlertTapReceipt.HANDLED }
                    }
                } finally { lease?.close() }
            }
            if (vmFirst) attachVm()
            runCurrent()
            val pending = r.tap(r.fields("rate_alert"), cold = true)
            runCurrent()
            assertEquals(1, r.bus.pendingTapReport().retainedNonKrx)
            r.registry.start()
            r.registry.start()
            if (!vmFirst) attachVm()
            runCurrent()
            assertEquals(1, r.resolves)
            assertEquals(0, r.bus.pendingTapReport().retainedNonKrx)
            r.reads.clear()
            r.bus.forwardPendingTap(pending)
            r.bus.emit(AlertEvent.RefreshNeeded)
            runCurrent()
            assertTrue(r.reads.isEmpty())
            for ((type, endpoint) in listOf("rate_alert" to "bank", "source_rate_alert" to "source",
                    "comparison_alert" to "comparison")) {
                for (cold in listOf(true, false)) {
                    val marks = mutableListOf<Boolean>()
                    r.beforeRead = { marks += r.marked(it, 7) }
                    r.reads.clear()
                    val fields = r.fields(type)
                    r.tap(fields, cold); runCurrent()
                    r.tap(fields + ("is_repeat" to "true"), cold)
                    runCurrent()
                    val oneTap = if (endpoint == "comparison") listOf(endpoint, "comparison[krx]") else listOf(endpoint)
                    assertEquals(oneTap + oneTap, r.reads)
                    assertEquals(List(oneTap.size) { true } + List(oneTap.size) { false }, marks)
                    for (change in listOf(fields - "is_repeat", fields + ("setting_id" to "99"), fields - "setting_id")) {
                        marks.clear(); r.reads.clear()
                        r.tap(change, cold); runCurrent()
                        assertEquals(oneTap, r.reads)
                        assertEquals(List(oneTap.size) { false }, marks)
                    }
                }
            }
            assertEquals(0, vmCallbacks)
        }
    }

    @Test fun vmOnlyRegistrationNeverPumpsPendingEvents() = runTest {
        val r = owners()
        var carriers = 0
        var callbacks = 0
        val lease = r.bus.registerPendingTapConsumer()
        backgroundScope.launch {
            r.bus.events.collect { event ->
                if (event is AlertEvent.PendingTap) carriers++
                r.bus.consumePendingTap(event) { callbacks++; AlertTapReceipt.HANDLED }
            }
        }
        runCurrent()
        r.tap(r.fields("rate_alert")); runCurrent()
        assertEquals(0, carriers)
        assertEquals(0, callbacks)
        assertEquals(1, r.bus.pendingTapReport().retainedNonKrx)
        lease.close()
    }

    @Test fun twoOutstandingIdsKeepTheirOwnMetadataAndRejectForeignRegistrationBeforeReading() = runTest {
        val identity = AuthIdentityFence("A", 1)
        var reads = 0
        val bus = AlertEventBus(PendingAlertTapOwner(), true, { true }, { reads++; TopicAccessSnapshot.INITIAL }, { identity })
        val intake = bus.pendingTapIntake()
        val tickets = listOf("false", "true").map { repeat ->
            val extras = S6TypedTapExtras(mapOf("type" to "rate_alert", "setting_id" to "7", "is_repeat" to repeat))
            AlertEvent.PendingTap((AlertTapEntry.intakeWarm(extras, intake, intake.context()) as AlertTapCaptureResult.CAPTURED).ticket)
        }
        val other = bus.registerPendingTapConsumer(setOf(AlertFamily.SOURCE))
        val bank = bus.registerPendingTapConsumer(setOf(AlertFamily.BANK))
        val seen = mutableListOf<String?>()
        for (ticket in tickets) {
            val before = reads
            assertEquals(AlertTapReceipt.REJECTED, bus.consumePendingTap(ticket, other) { error("wrong family") })
            assertEquals(before, reads)
            assertEquals(AlertTapReceipt.HANDLED, bus.consumePendingTap(ticket, bank) { seen += it.metadata.isRepeat; AlertTapReceipt.HANDLED })
        }
        assertEquals(listOf("false", "true"), seen)
        bank.close(); other.close()
    }

    @Test fun missingBankAdapterLeavesBankInCustody() = runTest {
        val r = owners(bank = false)
        val head = r.tap(r.fields("rate_alert"))
        r.registry.start()
        runCurrent()
        assertEquals(1, r.failures)
        r.reads.clear()
        r.tap(r.fields("source_rate_alert")); runCurrent()
        assertEquals(listOf("source"), r.reads)
        assertEquals(1, r.bus.pendingTapReport().retainedNonKrx)
        val old = r.bus.registerPendingTapConsumer(setOf(AlertFamily.BANK))
        val next = r.bus.registerPendingTapConsumer(setOf(AlertFamily.BANK))
        old.close()
        assertEquals(AlertTapReceipt.REJECTED, r.bus.consumePendingTap(head, old) { error("stale registration") })
        var captured: ClaimedAlertTap? = null
        assertEquals(AlertTapReceipt.HANDLED, r.bus.consumePendingTap(head, next) { captured = it; AlertTapReceipt.HANDLED })
        assertEquals("false", captured?.metadata?.isRepeat)
        next.close()
    }

    @Test fun bankReceiptFollowsSynchronousOwnerAcceptance() = runTest {
        val r = owners()
        r.registry.start(); runCurrent()
        val ctx = r.bus.pendingTapIntake().context()
        val tap = ClaimedAlertTap(AlertEvent.SettingTriggered(7), AlertTapMetadata(isRepeat = "false"), ctx, null)
        assertEquals(AlertTapReceipt.HANDLED, r.registry.deliverClaimedTap(tap))
        assertTrue(r.marked("bank", 7))
        r.reads.clear(); runCurrent()
        assertEquals(listOf("bank"), r.reads)
        r.reads.clear()
        assertEquals(AlertTapReceipt.HANDLED, r.registry.deliverClaimedTap(tap.copy(event = AlertEvent.RefreshNeeded)))
        assertFalse(r.marked("bank", 7)); runCurrent()
        assertEquals(listOf("bank"), r.reads)
    }

    @Test fun manualOnRevokedBankTapUsesNewGrantAfterFloor() = runTest {
        val r = owners()
        r.registry.start()
        runCurrent()
        r.reads.clear()
        val response = CompletableDeferred<Unit>()
        r.awaitResponse = { response.await() }
        val outcomes = mutableListOf<ManualRefreshOutcome>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            r.bank.manualOutcomes.collect { outcomes += it }
        }

        val original = checkNotNull(r.access.acquire())
        r.floor.record(AuthenticatedEndpoint.NOTIFICATION_SETTINGS, AlertRateLimitEvidence.of(emptyList(), 429, "5"))
        r.tap(r.fields("rate_alert"))
        runCurrent()
        assertTrue(r.marked("bank", 7))
        r.bank.manual()
        val waiting = r.bank.manualRefresh.value
        assertTrue(waiting.requested && !waiting.sending)
        assertTrue(r.reads.isEmpty())

        r.fence = r.fence.copy(grant = TopicGrantToken(8L))
        val record = r.record.copy(krxCapabilityEpoch = null)
        r.snapshot = r.granted.copy(revision = 2L, krxPermitSeq = 0L, capabilityInvalidations = 1L,
            facts = r.granted.facts.copy(token = r.fence.grant, recordFence = record,
                issuedFor = TopicGrantContext(r.binding, record, 2L)))
        r.revisions.value = r.snapshot.revision
        assertFalse(r.access.admits(original))
        assertEquals(r.fence, checkNotNull(r.access.acquire()).fence)
        advanceTimeBy(4_999)
        runCurrent()
        assertTrue(r.reads.isEmpty())

        advanceTimeBy(1)
        runCurrent()
        assertEquals(listOf("bank"), r.reads)
        val sending = r.bank.manualRefresh.value
        assertTrue(sending.requested && sending.sending)
        assertNull(sending.cooldownUntilMillis)
        assertTrue(outcomes.isEmpty())

        advanceTimeBy(250)
        response.complete(Unit)
        runCurrent()
        assertEquals(listOf(ManualRefreshOutcome.Succeeded), outcomes)
        val finished = r.bank.manualRefresh.value
        assertFalse(finished.requested)
        assertTrue(finished.coolingDown)
        assertEquals(testScheduler.currentTime + 3_000L, finished.cooldownUntilMillis)
        assertEquals(listOf("bank"), r.reads)
    }

    @Test fun ingressScopeCapsSourceAcrossGrantAndCapabilityLoss() = runTest {
        val r = owners()
        r.registry.start(); runCurrent()
        val full = r.bus.pendingTapIntake().context()
        r.snapshot = r.granted.copy(revision = 2L, krxPermitSeq = 0L)
        val tether = r.bus.pendingTapIntake().context()
        assertNull(tether.scope)
        assertNotNull(tether.generalLifetime)
        r.floor.record(AuthenticatedEndpoint.SOURCE_NOTIFICATION_SETTINGS,
            AlertRateLimitEvidence.of(emptyList(), 429, "5"))
        r.reads.clear()
        r.tap(r.fields("source_rate_alert"), context = tether); runCurrent()
        assertTrue(r.reads.isEmpty())
        r.snapshot = r.granted.copy(revision = 3L)
        advanceTimeBy(5_001); runCurrent()
        assertEquals(listOf("source?asset=usdt-krw", "source"), r.reads)
        val base = r.fields("source_rate_alert")
        for (exchange in listOf("upbit", "bithumb", "coinone", "korbit", "gopax")) {
            r.reads.clear()
            r.tap(base + ("source" to exchange), context = tether); runCurrent()
            assertEquals(listOf("source?asset=usdt-krw", "source"), r.reads)
        }
        val krx = base + mapOf("source" to "krx", "asset" to "usd-krw-futures", "setting_id" to "12")
        r.reads.clear()
        r.tap(krx, context = tether); r.tap(krx + ("asset" to "usdt-krw"), context = full); runCurrent()
        assertTrue(r.reads.isEmpty())
        r.tap(krx, context = full); runCurrent()
        assertEquals(listOf("source"), r.reads)
        r.snapshot = r.granted.copy(revision = 4L, krxPermitSeq = 0L, capabilityInvalidations = 1L)
        r.tap(base, context = full); r.tap(krx, context = full); runCurrent()
        assertEquals(listOf("source", "source?asset=usdt-krw"), r.reads)
        r.snapshot = r.granted.copy(revision = 5L, userInvalidations = 1L, capabilityInvalidations = 1L)
        r.tap(base, context = tether); runCurrent()
        assertEquals(2, r.reads.size)
    }

    private fun TestScope.captureColdTetherTap(r: JourneyOwners, repeat: String): AlertEvent.PendingTap {
        r.snapshot = r.granted.copy(krxPermitSeq = 0L)
        r.registry.start()
        runCurrent()
        assertNull(r.source.state.value.krx)
        r.reads.clear()

        val intake = r.bus.pendingTapIntake()
        val context = intake.context()
        assertNull(context.scope)
        val extras = S6TypedTapExtras(r.fields("source_rate_alert") + ("is_repeat" to repeat))
        val captured = AlertTapEntry.intakeNew(extras, false, intake, context) as AlertTapCaptureResult.CAPTURED
        return AlertEvent.PendingTap(captured.ticket)
    }

    private val regrantReads = listOf("source", "comparison[krx]")

    @Test fun queuedTetherTapKeepsTheAdmittedFuturesRow() = runTest {
        val r = owners()
        val ticket = captureColdTetherTap(r, repeat = "true")
        val full = CompletableDeferred<Unit>()
        val narrow = CompletableDeferred<Unit>()
        r.awaitResponse = { endpoint ->
            when (endpoint) {
                "source" -> full.await()
                "source?asset=usdt-krw" -> narrow.await()
                "comparison[krx]" -> Unit
                else -> error("Unexpected GET: $endpoint")
            }
        }
        r.snapshot = r.granted.copy(revision = 2L)
        r.revisions.value = 2L
        runCurrent()
        assertEquals(regrantReads, r.reads)
        assertTrue(AlertTapEntry.forwardRoot(ticket, r.bus::forwardPendingTap) {})
        runCurrent()
        assertEquals("the registry claimed the ticket during the ordinary GET", 0, r.bus.pendingTapReport().retainedNonKrx)
        assertEquals(regrantReads, r.reads)
        full.complete(Unit)
        runCurrent()
        val adopted = r.source.state.value
        assertNotNull(adopted.krx)
        assertTrue(adopted.settings.orEmpty().any { it.id == 12 })
        assertEquals(regrantReads + "source?asset=usdt-krw", r.reads)

        // Observe each publication, including a transient loss followed immediately by recovery.
        val visible = mutableListOf<Boolean>()
        val observer = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            r.source.state.collect { state ->
                visible += state.krx == adopted.krx && state.settings.orEmpty().any { it.id == 12 }
            }
        }
        narrow.complete(Unit)
        runCurrent()
        observer.cancel()
        assertTrue("the admitted futures row stayed visible in every state: $visible", visible.isNotEmpty() && visible.all { it })
        assertEquals(adopted, r.source.state.value)
        assertEquals(regrantReads + listOf("source?asset=usdt-krw", "source"), r.reads)
        val create = r.source.addAlert(SourceAlertDraft("upbit", AlertCondition.ABOVE, 1500.0, true, null))
        assertEquals("the full list still admits a create", SourceAlertSaveOutcome.Pending, create.outcome.value)
        r.source.reset() // Cancel the admitted write before the fixture's remote is entered.
    }

    private fun TestScope.forwardOnceTapAfterFullList(
        narrow: CompletableDeferred<Unit>,
        recovery: CompletableDeferred<Unit>
    ): JourneyOwners {
        val r = owners()
        val ticket = captureColdTetherTap(r, repeat = "false")
        r.snapshot = r.granted.copy(revision = 2L)
        r.revisions.value = 2L
        runCurrent()
        assertEquals(regrantReads, r.reads)
        assertNotNull(r.source.state.value.krx)
        val serverRow = r.source.state.value.settings.orEmpty().single { it.id == 7 }
        assertTrue(serverRow.isEnabled)
        assertFalse(serverRow.triggered)

        r.awaitResponse = { endpoint ->
            when (endpoint) {
                "source?asset=usdt-krw" -> narrow.await()
                "source" -> recovery.await()
                else -> error("Unexpected GET: $endpoint")
            }
        }
        assertTrue(AlertTapEntry.forwardRoot(ticket, r.bus::forwardPendingTap) {})
        runCurrent()
        assertTrue(r.marked("source", 7))
        assertEquals(regrantReads + "source?asset=usdt-krw", r.reads)
        r.source.ensure() // The mounted section sees a fresh list while the tap is in flight.
        return r
    }

    @Test fun skippedOnceTapUsesOneFullGetToRestoreTheRearmedRow() = runTest {
        val narrow = CompletableDeferred<Unit>()
        val recovery = CompletableDeferred<Unit>()
        val r = forwardOnceTapAfterFullList(narrow, recovery)
        narrow.complete(Unit)
        runCurrent()
        assertTrue(r.marked("source", 7))
        assertTrue(r.source.state.value.settings.orEmpty().any { it.id == 12 })
        recovery.complete(Unit)
        runCurrent()
        val row = r.source.state.value.settings.orEmpty().single { it.id == 7 }
        assertTrue(row.isEnabled)
        assertFalse(row.triggered)
        assertEquals(regrantReads + listOf("source?asset=usdt-krw", "source"), r.reads)
    }

    @Test fun manualOnSkippedTapReportsRecoveryFailure() = runTest {
        val narrow = CompletableDeferred<Unit>()
        val recovery = CompletableDeferred<Unit>()
        val r = forwardOnceTapAfterFullList(narrow, recovery)
        val outcomes = mutableListOf<ManualRefreshOutcome>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            r.source.manualOutcomes.collect { outcomes += it }
        }
        r.source.manual()
        narrow.complete(Unit)
        runCurrent()
        assertEquals(regrantReads + listOf("source?asset=usdt-krw", "source"), r.reads)
        assertManualRecoveryFailure(r, recovery, outcomes)
    }

    @Test fun manualOnRevokedKrxTapReportsRecoveryFailure() = runTest {
        val r = owners()
        r.registry.start()
        runCurrent()
        val recovery = CompletableDeferred<Unit>()
        r.reads.clear()
        r.awaitResponse = { recovery.await() }
        r.floor.record(AuthenticatedEndpoint.SOURCE_NOTIFICATION_SETTINGS,
            AlertRateLimitEvidence.of(emptyList(), 429, "5"))
        r.tap(r.fields("source_rate_alert", "12") + mapOf("source" to "krx", "asset" to "usd-krw-futures"))
        runCurrent()
        assertTrue(r.marked("source", 12))
        assertTrue(r.reads.isEmpty())

        val outcomes = mutableListOf<ManualRefreshOutcome>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            r.source.manualOutcomes.collect { outcomes += it }
        }
        r.source.manual()
        val waiting = r.source.manualRefresh.value
        assertTrue(waiting.requested && !waiting.sending)
        r.snapshot = r.granted.copy(revision = 2L, krxPermitSeq = 0L, capabilityInvalidations = 1L)
        r.revisions.value = r.snapshot.revision
        advanceTimeBy(4_999)
        runCurrent()
        assertNull(r.source.state.value.krx)
        assertTrue(r.reads.isEmpty())

        advanceTimeBy(1)
        runCurrent()
        assertEquals(listOf("source?asset=usdt-krw"), r.reads)
        assertManualRecoveryFailure(r, recovery, outcomes)
    }

    private fun TestScope.assertManualRecoveryFailure(
        r: JourneyOwners, recovery: CompletableDeferred<Unit>, outcomes: List<ManualRefreshOutcome>
    ) {
        assertTrue(outcomes.isEmpty())
        val pending = r.source.manualRefresh.value
        assertTrue(pending.requested && pending.sending)
        assertNull(pending.cooldownUntilMillis)

        advanceTimeBy(250)
        recovery.completeExceptionally(java.io.IOException("recovery GET failed"))
        runCurrent()
        assertEquals(listOf(ManualRefreshOutcome.Failed), outcomes)
        val finished = r.source.manualRefresh.value
        assertFalse(finished.requested)
        assertTrue(finished.coolingDown)
        assertEquals(testScheduler.currentTime + 5_000L, finished.cooldownUntilMillis)
    }

    @Test fun tetherTapWithOutstandingScopeChangeStartsOneOrdinaryFullGet() = runTest {
        for (publishDuringTap in listOf(false, true)) {
            val r = owners()
            r.snapshot = r.granted.copy(krxPermitSeq = 0L)
            r.registry.start()
            runCurrent()
            r.reads.clear()
            val narrow = CompletableDeferred<Unit>()
            r.awaitResponse = { if (it == "source?asset=usdt-krw") narrow.await() }
            r.tap(r.fields("source_rate_alert"))
            runCurrent()
            assertEquals(listOf("source?asset=usdt-krw"), r.reads)
            r.snapshot = r.granted.copy(revision = 2L)
            if (publishDuringTap) r.revisions.value = 2L
            runCurrent()
            assertNull(r.source.state.value.krx)
            narrow.complete(Unit)
            runCurrent()
            val expectedReads = if (publishDuringTap) listOf("source?asset=usdt-krw", "comparison[krx]", "source")
                else listOf("source?asset=usdt-krw", "source")
            assertEquals("one full source GET with or without an access notification", expectedReads, r.reads)
            assertNotNull(r.source.state.value.krx)
            assertTrue(r.source.state.value.settings.orEmpty().any { it.id == 12 })
        }
    }

    @Test fun entryPinBindsTheExactPathAndEveryByte() {
        val verifier = com.jay.fxi.PostS6ApprovedDelta
        val path = "src/main/java/com/jay/fxi/service/AlertTapEntry.kt"
        val empty = verifier.sha(byteArrayOf())
        val pins = verifier.CORE_EXCEPTIONS.filter { it.unitId == "S10-38" }
        assertEquals(listOf(path), pins.filter { it.krxLinesSha256 == empty }.map { it.path })
        val ledger = verifier.ledger()
        val actual = verifier.actualSources()
        assertEquals(emptyList<String>(), verifier.actualErrors(ledger, actual))
        val bytes = actual.getValue(path)
        val changed = bytes.toString(Charsets.UTF_8).replace("Typed boundary shared", "Typed boundary Shared")
        assertFalse(bytes.contentEquals(changed.toByteArray()))
        assertEquals(empty, verifier.krxLinesSha256(changed))
        assertEquals(listOf("actual-hash $path"), verifier.actualErrors(ledger, actual + (path to changed.toByteArray())))
        val bus = "src/main/java/com/jay/fxi/service/AlertEventBus.kt"
        val swapped = actual + mapOf(bus to bytes, path to actual.getValue(bus))
        val errors = verifier.actualErrors(ledger, swapped)
        assertTrue("actual-hash $path" in errors && "core-krx-lines $bus" in errors)
    }

    @Test fun typedComparisonAndPairDirection() = runTest {
        val r = owners()
        r.registry.start(); runCurrent()
        val server = r.fields("comparison_alert")
        val custom = server - "type" + ("notification_type" to "comparison_alert")
        val signed = server + mapOf("tab" to "tether", "diff_type" to "signed", "left_source" to "upbit",
            "left_asset" to "usdt-krw", "right_source" to "kb", "right_asset" to "usd-krw", "setting_id" to "8")
        for ((data, expected) in listOf(
            server to 1, (custom + ("setting_id" to -1)) to 1, custom to 0, (server + ("setting_id" to 7)) to 0,
            (server + ("setting_id" to null)) to 0, (server + ("setting_id" to "?")) to 1,
            (server + ("notification_type" to "rate_alert")) to 0, (server - "setting_id") to 1,
            signed to 1, (signed + mapOf("left_source" to "kb", "left_asset" to "usd-krw",
                "right_source" to "upbit", "right_asset" to "usdt-krw")) to 0,
            (server + mapOf("left_source" to "krx", "left_asset" to "usd-krw-futures")) to 0)) {
            r.reads.clear()
            r.tap(data + mapOf("title" to "krx", "body" to "quoted", "threshold" to "123")); runCurrent()
            val expectedReads = if (expected == 1) listOf("comparison", "comparison[krx]") else emptyList()
            assertEquals(data.toString(), expectedReads, r.reads)
        }
        val marksMinusOne = mutableListOf<Boolean>()
        r.beforeRead = { marksMinusOne += r.marked(it, -1) }
        val extras = S6TypedTapExtras(custom + ("setting_id" to -1) + ("other" to true))
        val decoded = AlertTapCodec.read(extras)
        assertEquals(-1, decoded.metadata.intSettingId)
        AlertTapEntry.intakeWarm(extras, r.bus.pendingTapIntake(), r.bus.pendingTapIntake().context())
        runCurrent()
        assertEquals(listOf(true, true), marksMinusOne)
        assertFalse(r.marked("comparison", -1))
        assertEquals(mapOf("other" to true), extras.values)
        val capture = AlertTapEntry.intakeWarm(extras, r.bus.pendingTapIntake(), r.bus.pendingTapIntake().context())
        assertEquals(AlertTapCaptureResult.NOT_ALERT, capture)
    }
}

/** Prove the epoch-free callback reached the actual bank owner by exercising its cache freshness. */
@OptIn(ExperimentalCoroutinesApi::class)
internal fun TestScope.verifyColdBankHandoff(bus: AlertEventBus, identity: AuthIdentityFence) {
    val process = object : LifecycleOwner {
        override val lifecycle = LifecycleRegistry.createUnsafe(this)
    }
    process.lifecycle.currentState = Lifecycle.State.STARTED
    val fixture = JourneyOwners(backgroundScope, identity, { testScheduler.currentTime }, process.lifecycle, existingBus = bus)
    fixture.bank.onForeground()
    runCurrent()
    fixture.bank.ensure(); runCurrent()
    assertEquals(listOf("bank"), fixture.reads)
    fixture.registry.start(); runCurrent()
    assertEquals(1, fixture.reads.count { it == "bank" })
    assertFalse(fixture.marked("bank", 7))
    assertEquals(0, bus.pendingTapReport().retainedNonKrx)
    fixture.bank.ensure(); runCurrent()
    assertEquals(2, fixture.reads.count { it == "bank" })
    fixture.bank.ensure(); runCurrent()
    assertEquals(2, fixture.reads.count { it == "bank" })
}

private class JourneyOwners(
    val scope: CoroutineScope,
    val identity: AuthIdentityFence,
    val now: () -> Long,
    val lifecycle: Lifecycle,
    var bankInstalled: Boolean = true,
    existingBus: AlertEventBus? = null,
    switchOn: Boolean = true
) {
    val binding = EntitlementsIdentity(identity.uid, identity.authGeneration)
    val record = AccessFence(identity.uid, "user-epoch", "capability-epoch")
    var fence = TopicSessionFence(identity, "user-epoch", TopicGrantToken(7L))
    val granted = TopicAccessSnapshot.INITIAL.copy(revision = 1L, krxPermitSeq = 1L,
        facts = TopicAccessFacts.NONE.copy(token = fence.grant, binding = binding, recordFence = record,
            issuedFor = TopicGrantContext(binding, record, 1L), tokenStanding = true,
            userBlocks = emptySet(), capabilityBlocks = emptySet()))
    var snapshot = granted
    val authority = SnapshotTopicUseAuthority { snapshot }
    val premium = MutableStateFlow(OwnedPremiumAccess(identity.uid, identity.authGeneration, PremiumAccessState.PremiumConfirmed))
    val revisions = MutableStateFlow(1L)
    val access = AlertSettingsAccess({ identity }, { fence }, authority, { premium.value }, { true }, { true },
        authority, KrxContestSwitch(switchOn))
    val floor = AlertRateLimitFloor(now)
    val bus = existingBus ?: AlertEventBus(PendingAlertTapOwner(), true, { true }, { snapshot }, { identity }, revisions, scope = scope)
    val reads = mutableListOf<String>()
    var beforeRead: (String) -> Unit = {}
    var awaitResponse: suspend (String) -> Unit = {}
    private val stamp = Instant.fromEpochMilliseconds(1L)
    private val bankRows = listOf(AlertSetting(7, identity.uid, "kb", "usd-krw", AlertCondition.ABOVE,
        1400.0, true, false, stamp, stamp, null, null))
    private val sourceRows = listOf("upbit", "bithumb", "coinone", "korbit", "gopax", "krx").mapIndexed { index, source ->
        SourceAlertSetting(7 + index, identity.uid, source, if (source == "krx") "usd-krw-futures" else "usdt-krw",
            AlertCondition.ABOVE, 1400.0, true, false, null, stamp, stamp, null)
    }
    private val comparisons = listOf(
        ComparisonAlertSetting(7, identity.uid, "usd", "kb", "usd-krw", "hana", "usd-krw", "absolute",
            "gte", 1.0, true, false, null, null, stamp, stamp),
        ComparisonAlertSetting(8, identity.uid, "tether", "upbit", "usdt-krw", "kb", "usd-krw", "signed",
            "gte", 1.0, true, false, null, null, stamp, stamp)
    ).let { it + it.first().copy(id = -1) }
    private suspend fun <T> read(endpoint: String, guard: () -> Boolean, rows: List<T>): AuthBoundResult<List<T>> {
        beforeRead(endpoint)
        check(guard())
        reads += endpoint
        awaitResponse(endpoint)
        return AuthBoundResult({}, Result.success(rows))
    }
    val bank = BankAlertSettingsOwner({ _, guard -> read("bank", guard, bankRows) }, access, floor, AlertRetryPolicy(),
        now, { 0.0 }, scope, { delay(it) }, premium, revisions, MutableStateFlow(false),
        { _, _, _, _ -> error("toggle") }, { _, _, _ -> error("delete") }, { _, _, _ -> error("create") },
        { _, _, _, _ -> error("edit") })
    val source = SourceAlertSettingsOwner({ _, guard -> read("source?asset=usdt-krw", guard, sourceRows.take(5)) },
        access, floor, AlertRetryPolicy(), now, { 0.0 }, scope, { delay(it) }, premium, revisions,
        { _, _, _ -> error("create") }, { _, _, _, _ -> error("edit") }, { _, _, _ -> error("delete") },
        getAllSettings = { _, guard -> read("source", guard, sourceRows) })
    val comparison = ComparisonAlertSettingsOwner({ use, guard ->
        read(if (use.krx == null) "comparison" else "comparison[krx]", guard, comparisons)
    },
        access, { identity }, premium, revisions, scope, { delay(it) }, { 0.0 }, post = { _, _, _ -> error("create") },
        put = { _, _, _, _ -> error("edit") }, remove = { _, _, _ -> error("delete") })
    var resolves = 0
    var failures = 0
    val registry = AlertFamilyRefresherRegistry(
        listOf({ check(bankInstalled); bank }, { source }, { comparison }), { lifecycle }, { error("posted tap handoff") },
        premium, { identity }, scope, reportFailure = { failures++ }, tapBus = Provider { resolves++; bus }, tapEnabled = true)

    fun marked(endpoint: String, id: Int): Boolean = when (endpoint.substringBefore('?')) {
        "bank" -> bank.state.value.settings.orEmpty().any { it.id == id && it.triggered && !it.isEnabled }
        "source" -> source.state.value.settings.orEmpty().any { it.id == id && it.triggered && !it.isEnabled }
        else -> comparison.state.value.adopted?.rows.orEmpty().any { it.id == id && it.triggered && !it.isEnabled }
    }

    fun fields(type: String, id: String = "7") = mutableMapOf("type" to type, "setting_id" to id, "is_repeat" to "false").apply {
        when (type) {
            "source_rate_alert" -> putAll(mapOf("source" to "upbit", "asset" to "usdt-krw"))
            "comparison_alert" -> putAll(mapOf("tab" to "usd", "diff_type" to "absolute", "left_source" to "hana",
                "left_asset" to "usd-krw", "right_source" to "kb", "right_asset" to "usd-krw"))
        }
    }
}
