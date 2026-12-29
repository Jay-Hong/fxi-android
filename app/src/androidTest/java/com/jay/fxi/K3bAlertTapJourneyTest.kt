package com.jay.fxi

import android.content.Intent
import com.jay.fxi.admission.DeletionGate
import com.jay.fxi.data.alerts.AlertFamilyRefresherRegistry
import com.jay.fxi.data.entitlements.DeletionSnapshot
import com.jay.fxi.data.entitlements.TopicAccessSnapshot
import com.jay.fxi.domain.model.FreeTab
import com.jay.fxi.service.AlertEvent
import javax.inject.Provider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class K3bAlertTapJourneyTest : K3bTapActivityFixture() {
    override val enabled = true
    override fun registry(r: JourneyOwners) = AlertFamilyRefresherRegistry(r.families, { r.lifecycle },
        { error("posted tap handoff") }, r.premium, { r.identity }, r.scope, reportFailure = { r.failures++ },
        tapBus = Provider { r.resolves++; r.bus }, tapEnabled = true)

    // S10-47: a 달러선물 comparison tap reads the whole list at once under the captured KRX use; a general one is owed that list after.
    private fun expectedTapReads(endpoint: String?): List<String> = when (endpoint) {
        "comparison" -> listOf("comparison", "comparison")
        "comparison[krx]" -> listOf("comparison")
        else -> listOfNotNull(endpoint)
    }

    @Test fun coldAndWarmServerAndPostedNotificationKeepTabAndDeliverOneRead() {
        val cases = listOf(
            owners.fields("rate_alert") to "bank", owners.fields("source_rate_alert") to "source",
            (owners.fields("source_rate_alert", "12") + mapOf("source" to "krx", "asset" to "usd-krw-futures")) to "source",
            owners.fields("comparison_alert") to "comparison",
            owners.futuresComparison(kimchi = false) to "comparison[krx]", owners.futuresComparison(kimchi = true) to "comparison[krx]")
        for (cold in listOf(false, true)) for (appNotification in listOf(false, true)) for ((fields, endpoint) in cases) {
            if (main { current == null }) start()
            until("fixture on screen") { main { current != null && consumer.currentState().ui.owner != null } }
            val tab = if (cold) FreeTab.EUR else FreeTab.JPY
            choose(tab)
            if (cold) closeActivity()
            val pending = if (appNotification) posted(fields) else null
            val id = fields.getValue("setting_id").toInt()
            fun exercise(send: () -> Unit): Boolean {
                val marks = mutableListOf<Boolean>()
                val (previous, warmBefore) = main {
                    owners.reads.clear()
                    owners.beforeRead = { marks += owners.marked(it, id) }
                    intakes to newIntents
                }
                val notifications = bannerIds()
                val selection = selected.get()
                val remembered = writes.get()
                send()
                val expected = expectedTapReads(endpoint)
                until("tap reached its family owner ($fields, cold=$cold, appNotification=$appNotification)") {
                    main { owners.reads.size >= expected.size && owners.inFlight == 0 }
                }
                instrumentation.waitForIdleSync()
                main {
                    assertEquals(previous + 1, intakes)
                    assertEquals(expected, owners.reads)
                    assertEquals(List(expected.size) { true }, marks)
                    assertEquals(tab, consumer.currentState().ui.selectedTab)
                    assertEquals(0, owners.bus.pendingTapReport().let { it.retainedNonKrx + it.retainedKrx })
                }
                assertEquals(tab, runBlocking { tabs.lastTab(owners.identity.uid) })
                assertEquals(selection, selected.get())
                assertEquals(remembered, writes.get())
                assertTrue(bannerIds().subtract(notifications).isEmpty())
                return main { newIntents > warmBefore }
            }
            main { recordRawArrival = pending != null && !cold; rawArrival = null }
            val reachedWarm = exercise { if (pending == null) start(fields) else pending.send() }
            if (!cold && pending != null && !reachedWarm) {
                // CLEAR_TOP on a standard-mode Activity can recreate it. Deliver the OS-received typed
                // payload once more with SINGLE_TOP and require a real onNewIntent on the live Activity.
                val received = main { Intent(checkNotNull(rawArrival)) }.addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
                assertTrue(exercise { app.startActivity(received) })
            } else assertEquals(!cold, reachedWarm)
            main { recordRawArrival = false }
        }
    }

    @Test fun noTapRepeatAndMissingIdsHaveIndependentEffects() {
        for (cold in listOf(true, false)) {
            val tab = if (cold) FreeTab.EUR else FreeTab.JPY
            choose(tab)
            fun send(input: Map<String, String>?, endpoint: String?, row: Int = 7) {
                if (cold) closeActivity()
                val marks = mutableListOf<Boolean>()
                val (oldRoots, oldWarm, oldIntakes) = main {
                    owners.reads.clear()
                    owners.beforeRead = { marks += owners.marked(it, row) }
                    Triple(rootSelections, newIntents, intakes)
                }
                val before = bannerIds()
                val selections = selected.get()
                val remembers = writes.get()
                start(input.orEmpty())
                val expected = expectedTapReads(endpoint)
                until("delivery or no-tap control settled") { main {
                    (if (cold) rootSelections > oldRoots else newIntents > oldWarm) &&
                        owners.reads.size >= expected.size && owners.inFlight == 0
                } }
                instrumentation.waitForIdleSync()
                main {
                    assertEquals(oldIntakes + if (endpoint == null) 0 else 1, intakes)
                    assertEquals(expected, owners.reads)
                    assertEquals(List(expected.size) { false }, marks)
                    assertEquals(tab, consumer.currentState().ui.selectedTab)
                }
                assertEquals(tab, runBlocking { tabs.lastTab(owners.identity.uid) })
                assertEquals(selections, selected.get())
                assertEquals(remembers, writes.get())
                assertTrue(bannerIds().subtract(before).isEmpty())
            }
            send(null, null)
            for ((type, family) in listOf("rate_alert" to "bank", "source_rate_alert" to "source",
                    "comparison_alert" to "comparison")) {
                val fields = owners.fields(type)
                for (input in listOf(fields + ("is_repeat" to "true"), fields - "is_repeat",
                        fields + ("setting_id" to "99"), fields - "setting_id")) send(input, family)
            }
            for ((row, kimchi) in listOf(12 to false, 13 to true)) {
                val fields = owners.futuresComparison(kimchi)
                for (input in listOf(fields + ("is_repeat" to "true"), fields - "is_repeat",
                        fields + ("setting_id" to "99"), fields - "setting_id")) send(input, "comparison[krx]", row)
            }
        }
    }

    @Test fun firstReadingAndEmptyWaitingForRootPreserveEarliestUse() {
        val fields = owners.fields("source_rate_alert", "12") + mapOf("source" to "krx", "asset" to "usd-krw-futures")
        for (reading in listOf(true, false)) {
            closeActivity()
            val priorRoots = main {
                owners.reads.clear()
                owners.snapshot = if (reading) owners.granted else TopicAccessSnapshot.INITIAL
                readsOfBus = 0
                if (reading) gate.restored(DeletionSnapshot.Closed)
                atRoot = { owners.snapshot = owners.granted }
                rootSelections
            }
            start(fields)
            if (reading) {
                until("activity received the pre-read intent") { main { current?.intent?.hasExtra("type") == false } }
                main {
                    assertEquals(0, readsOfBus)
                    gate.restored(DeletionSnapshot.Empty)
                }
            }
            until("root drained the deferred copy") { main { rootSelections > priorRoots && current?.pendingAlertEvent?.value == null &&
                owners.bus.pendingTapReport().unknownContext == (if (reading) 1 else 2) } }
            instrumentation.waitForIdleSync()
            main {
                assertEquals(if (reading) 0 else 1, readsAtRoot)
                assertTrue(owners.reads.isEmpty())
                assertEquals(if (reading) 1 else 2, owners.bus.pendingTapReport().unknownContext)
                atRoot = null
            }
            // The root already drained this input. Recreating and replaying its cleared Intent must do nothing.
            val original = main { Intent(checkNotNull(current).intent) }
            val intakeBefore = main { intakes }
            val resumed = main { val n = resumes; current!!.recreate(); n }
            until("restored activity resumed") { main { resumes > resumed } }
            main { assertTrue(owners.reads.isEmpty()) }
            assertEquals(intakeBefore, main { intakes })
            assertFalse(original.hasExtra("type"))
            app.startActivity(original.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP))
            instrumentation.waitForIdleSync()
            main { assertTrue(owners.reads.isEmpty()) }
        }
    }

    @Test fun rotationRestoresPendingBankTapAndDeliversOnce() = rotateWithPendingBankTap(changeOwner = false)

    @Test fun rotationDropsPendingBankTapAfterOwnerGenerationChanges() = rotateWithPendingBankTap(changeOwner = true)

    private fun rotateWithPendingBankTap(changeOwner: Boolean) {
        closeActivity()
        val deliveries = mutableListOf<AlertEvent.PendingTap>()
        val intakesBefore = main {
            owners.reads.clear()
            // Admit cold intake, then hold forwarding for as long as the first Activity has a ticket.
            owners.admitBus = { current?.pendingAlertEvent?.value == null }
            scope.launch(Dispatchers.Main.immediate) {
                owners.bus.events.collect { if (it is AlertEvent.PendingTap) deliveries.add(it) }
            }
            intakes
        }
        start(owners.fields("rate_alert"))
        until("cold bank ticket is waiting for its root") { main { current?.pendingAlertEvent?.value is AlertEvent.PendingTap } }

        val slotsBeforeComposition = mutableListOf<Pair<Long?, AlertEvent?>>()
        val (revision, ticket, rootsBefore) = main {
            val first = checkNotNull(current)
            val pending = first.pendingAlertEvent.value as AlertEvent.PendingTap
            val admittedRevision = checkNotNull(gate.capture()).revision
            assertEquals(intakesBefore + 1, intakes)
            assertEquals(1, owners.bus.pendingTapReport().retainedNonKrx)
            assertTrue(deliveries.isEmpty())
            assertTrue(owners.reads.isEmpty())
            assertEquals(owners.identity, tokens.currentIdentityFence())
            if (changeOwner) {
                assertTrue(tokens.advanceGenerationBeforeSignIn())
                val next = checkNotNull(tokens.currentIdentityFence())
                assertEquals(owners.identity.uid, next.uid)
                assertTrue(next.authGeneration > owners.identity.authGeneration)
            }
            atRoot = {
                val recreated = checkNotNull(current)
                if (recreated !== first) {
                    slotsBeforeComposition.add(gate.capture()?.revision to recreated.pendingAlertEvent.value)
                    owners.admitBus = { true }
                }
            }
            val roots = rootSelections
            first.recreate()
            Triple(admittedRevision, pending, roots)
        }
        until("new Activity observed before its root composes") { main { slotsBeforeComposition.isNotEmpty() } }
        main {
            val (restoredRevision, restored) = slotsBeforeComposition.single()
            assertEquals(revision, restoredRevision)
            if (changeOwner) assertNull(restored) else assertSame(ticket, restored)
        }
        until("recreated root settled") { main {
            rootSelections > rootsBefore && current?.pendingAlertEvent?.value == null &&
                (changeOwner || deliveries.isNotEmpty() && owners.reads.isNotEmpty()) && owners.inFlight == 0
        } }
        instrumentation.waitForIdleSync()
        main {
            assertEquals(intakesBefore + 1, intakes)
            assertEquals(if (changeOwner) emptyList() else listOf(ticket), deliveries)
            assertEquals(if (changeOwner) emptyList() else listOf("bank"), owners.reads)
            if (!changeOwner) assertEquals(0, owners.bus.pendingTapReport().retainedNonKrx)
            atRoot = null
        }
    }

}

/** Two separate instrumentation invocations exercise the application provider before its first store read. */
class K3bFirstProcessReadingTest : K3bTapActivityFixture() {
    override val enabled = true
    @org.junit.Before override fun prepare() {
        org.junit.Assume.assumeTrue(BuildConfig.BUILD_TYPE == "e5dJourney" && android.os.Build.VERSION.SDK_INT >= 29)
    }

    @Test fun firstProcessReadCannotBorrowRootGrant() {
        val phase = androidx.test.platform.app.InstrumentationRegistry.getArguments().getString("k3bColdPhase")
        org.junit.Assume.assumeTrue(phase == "arm" || phase == "verify")
        val prefs = app.getSharedPreferences("s105", 0)
        val startedAt = android.os.Process.getStartElapsedRealtime()
        if (phase == "arm") {
            assertTrue(prefs.edit().putLong("k3bArmedAt", startedAt).putBoolean("pause", true).commit())
            return
        }
        val type = Class.forName("com.jay.fxi.e5djourney.E5dJourneyEntryPoint")
        val graph = dagger.hilt.android.EntryPointAccessors.fromApplication(app, type)
        val control = Class.forName("com.jay.fxi.e5djourney.S105Control")
        fun releaseReader() {
            control.getMethod("command", android.content.Context::class.java, android.os.Bundle::class.java, type)
                .invoke(control.getField("INSTANCE").get(null), app, android.os.Bundle().apply { putString("action", "resume") }, graph)
        }
        try {
            assertTrue(prefs.contains("k3bArmedAt") && prefs.getLong("k3bArmedAt", startedAt) < startedAt)
            assertNotNull(gate.beforeRead)
            assertEquals(DeletionGate.State(DeletionGate.Destination.Reading, 0L), gate.state.value)
            tokens = type.getMethod("tokens").invoke(graph) as com.jay.fxi.data.auth.AuthTokenProvider
            val owner = checkNotNull(tokens.currentIdentityFence())
            app.registerActivityLifecycleCallbacks(callbacks)
            cleanup.addFirst { app.unregisterActivityLifecycleCallbacks(callbacks) }
            main {
                val previous = gate.observe
                gate.observe = { point ->
                    previous?.invoke(point)
                    when (point) {
                        "tap-received" -> {
                            val activity = checkNotNull(current)
                            activity.krxContestSwitch = switch
                            activity.tokens = Provider { tokens }
                            activity.alertEventBusProvider = Provider {
                                readsOfBus++
                                check(gate.state.value.destination == DeletionGate.Destination.Empty)
                                owners.bus
                            }
                        }
                        "root-content" -> {
                            val process = object : androidx.lifecycle.LifecycleOwner {
                                override val lifecycle = androidx.lifecycle.LifecycleRegistry.createUnsafe(this)
                            }
                            process.lifecycle.currentState = androidx.lifecycle.Lifecycle.State.CREATED
                            owners = JourneyOwners(scope, owner, android.os.SystemClock::elapsedRealtime, process.lifecycle, true, tokens)
                            owners.registry = AlertFamilyRefresherRegistry(owners.families, { owners.lifecycle },
                                { error("posted tap") }, owners.premium, { owner }, scope,
                                tapBus = Provider { owners.bus }, tapEnabled = true)
                            owners.registry.start()
                        }
                        "tap-intake" -> intakes++
                        "normal-root" -> rootSelections++
                    }
                }
                cleanup.addFirst { gate.observe = previous }
            }
            start(mapOf("type" to "source_rate_alert", "source" to "krx", "asset" to "usd-krw-futures", "setting_id" to "12"))
            until("first process intent was queued during Reading") { main { current?.intent?.hasExtra("type") == false } }
            assertEquals(0, main { readsOfBus })
            assertEquals(0, main { intakes })
            releaseReader()
            until("first real Root forwarded original ticket") { main {
                rootSelections > 0 && intakes == 1 && owners.bus.pendingTapReport().unknownContext == 1 &&
                    current?.pendingAlertEvent?.value == null
            } }
            main {
                assertNotNull(owners.bus.pendingTapIntake().context().scope)
                assertTrue(owners.wire.isEmpty())
            }
        } finally {
            if (prefs.getBoolean("pause", false)) releaseReader()
            prefs.edit().remove("k3bArmedAt").commit()
        }
    }
}
