package com.jay.fxi.data.alerts

import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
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
import com.jay.fxi.data.remote.TopicGrantToken
import com.jay.fxi.data.remote.TopicSessionFence
import com.jay.fxi.data.repository.AuthBoundResult
import com.jay.fxi.domain.model.AlertCondition
import com.jay.fxi.domain.model.SourceAlertSetting
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * K3 (S10-37), a 달러선물 `source_rate_alert` (`R4c/polish_r7/k3/design.astra.r1` Q4·Q6, foreground half): OFF refuses it before
 * the registry is resolved, as before K3; ON it is handled only under the session's KRX use captured at intake, and a withdrawal
 * on the Main queue or before the banner's own check marks and publishes nothing. An exchange alert is unchanged by the KRX use.
 * K3a r2: so does a withdrawal followed by the same UID's regrant on the Main queue, and it reads nothing either.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SourceAlertKrxK3DeliveryTest {
    private val alice = AuthIdentityFence("user-a", 1)
    private val grantA = TopicGrantToken(11)
    private val stamp = Instant.parse("2026-12-15T01:00:00Z")

    private fun snapshotOf(krx: Boolean, epoch: String = "K1") = TopicAccessSnapshot.INITIAL.copy(
        revision = 1L,
        facts = TopicAccessFacts.NONE.copy(
            token = grantA, tokenStanding = true, userBlocks = emptySet(),
            capabilityBlocks = if (krx) emptySet() else setOf(TopicAccessBlock.NOT_GRANTED),
            recordFence = AccessFence(alice.uid, "U1", epoch)
        ),
        krxPermitSeq = if (krx) 1L else 0L
    )

    private fun row(id: Int, source: String, asset: String) =
        SourceAlertSetting(id, "user-a", source, asset, AlertCondition.ABOVE, 1400.5, true, false, null, stamp, stamp, null)

    private val upbit = row(102, "upbit", "usdt-krw")
    private val krx = row(2, SourceAlertKrxPolicy.SOURCE, SourceAlertKrxPolicy.ASSET)

    private fun push(source: String, asset: String, id: Int) = mapOf(
        "type" to AlertFamilyRefresherRegistry.SOURCE_RATE_ALERT, "source" to source, "asset" to asset,
        "setting_id" to id.toString(), "is_repeat" to "false"
    )

    private class Process : LifecycleOwner {
        val registry: LifecycleRegistry = LifecycleRegistry.createUnsafe(this)
        override val lifecycle: Lifecycle get() = registry
    }

    private inner class Rig(val test: TestScope, switchOn: Boolean) {
        var snapshot = snapshotOf(krx = true)
        private val authority = SnapshotTopicUseAuthority { snapshot }
        val premium = MutableStateFlow(OwnedPremiumAccess(alice.uid, alice.authGeneration, PremiumAccessState.PremiumConfirmed))
        val access = AlertSettingsAccess(
            { alice }, { TopicSessionFence(alice, "epoch-1", grantA) }, authority, { premium.value }, { true },
            GraphProtectedAdmission({ alice }, DeletionAdmissionStore()), authority, KrxContestSwitch(switchOn)
        )
        private val job = SupervisorJob()
        private val dispatcher = StandardTestDispatcher(test.testScheduler)
        val gets = mutableListOf<CompletableDeferred<AuthBoundResult<List<SourceAlertSetting>>>>()
        private val get: suspend (AuthIdentityFence, () -> Boolean) -> AuthBoundResult<List<SourceAlertSetting>> =
            { _, _ -> CompletableDeferred<AuthBoundResult<List<SourceAlertSetting>>>().also { gets += it }.await() }
        val source = SourceAlertSettingsOwner(
            get, access, AlertRateLimitFloor({ test.testScheduler.currentTime }), AlertRetryPolicy(),
            { test.testScheduler.currentTime }, { 0.0 }, CoroutineScope(job + dispatcher), { delay(it) }, premium, MutableStateFlow(0L),
            { _, _, _ -> error("no create") }, { _, _, _, _ -> error("no edit") }, { _, _, _ -> error("no delete") }, 1_000L,
            getAllSettings = get
        )
        var deferPosts = false
        val posted = mutableListOf<() -> Unit>()
        var resolves = 0
        var failures = 0
        val predicates = mutableListOf<() -> Boolean>()
        private val process = Process().also { it.registry.currentState = Lifecycle.State.STARTED }
        val registry = AlertFamilyRefresherRegistry(
            families = listOf<() -> AlertLifecycleAdapter>({ source }),
            lifecycle = { process.registry },
            postToMain = { action -> if (deferPosts) posted += action else action(); Unit },
            premium = premium,
            liveIdentity = { alice },
            scope = CoroutineScope(job + dispatcher),
            reportFailure = { failures++ },
            captureSourceUse = { access.acquire() },
            attachSourceKrx = access::withAvailableKrx
        )

        fun settle() = test.runCurrent()
        fun answer(vararg rows: SourceAlertSetting) {
            gets.single { !it.isCompleted }.complete(AuthBoundResult({}, Result.success(rows.toList())))
            settle()
        }
        fun loaded() {
            registry.start(); settle()
            answer(upbit, krx)
        }
        fun deliver(data: Map<String, String>) {
            AlertFamilyRefresherRegistry.deliverSourcePush(data, { resolves++; registry }) { predicates += it }
            settle()
        }
        fun marked(id: Int) = source.state.value.settings?.single { it.id == id }?.triggered
        fun close() = job.cancel()
    }

    /** [AlertFamilyRefresherRegistry.krxDelivery] is the process's; each test sets it and always puts it back OFF. */
    private fun rig(test: TestScope, switchOn: Boolean = true, body: Rig.() -> Unit) {
        AlertFamilyRefresherRegistry.krxDelivery = switchOn
        val r = Rig(test, switchOn)
        try {
            r.loaded()
            r.body()
            assertEquals("no adapter failure", 0, r.failures)
        } finally {
            r.close()
            AlertFamilyRefresherRegistry.krxDelivery = false
        }
    }

    @Test fun `K3_D01 OFF refuses a 달러선물 alert before the registry is resolved`() = runTest {
        rig(this, switchOn = false) {
            deliver(push(krx.source, krx.asset, krx.id))
            assertEquals("not resolved", 0, resolves)
            assertEquals("nothing published", 0, predicates.size)
            deliver(push(upbit.source, upbit.asset, upbit.id))
            assertEquals("an exchange alert still goes", 1, predicates.size)
        }
    }

    @Test fun `K3_D02 ON an admitted 달러선물 once alert marks its row and publishes once, under the KRX use`() = runTest {
        rig(this) {
            assertEquals("premise: the 달러선물 row was read under KRX", false, marked(krx.id))
            deliver(push(krx.source, krx.asset, krx.id))
            assertEquals("marked", true, marked(krx.id))
            assertEquals("one publication", 1, predicates.size)
            assertTrue("its check holds now", predicates.single()())
            snapshot = snapshotOf(krx = false)
            assertFalse("and fails once the KRX use is withdrawn, the general use still standing", predicates.single()())
        }
    }

    @Test fun `K3_D03 a withdrawal on the Main queue marks and publishes nothing`() = runTest {
        rig(this) {
            deferPosts = true
            deliver(push(krx.source, krx.asset, krx.id))
            assertEquals("queued", 1, posted.size)
            snapshot = snapshotOf(krx = false)
            posted.removeAt(0)(); settle()
            assertEquals("not marked", false, marked(krx.id))
            assertEquals("not published", 0, predicates.size)
        }
    }

    @Test fun `K3_D05 a withdrawal and the same UID's regrant on the Main queue mark nothing, publish nothing and read nothing`() = runTest {
        rig(this) {
            deferPosts = true
            deliver(push(krx.source, krx.asset, krx.id))
            assertEquals("queued", 1, posted.size)
            val reads = gets.size
            // Withdrawn and granted again under another record epoch: the event's captured KRX use is the old generation's.
            snapshot = snapshotOf(krx = true, epoch = "K2")
            posted.removeAt(0)(); settle()
            assertEquals("not marked", false, marked(krx.id))
            assertEquals("not published", 0, predicates.size)
            assertEquals("no GET for the old event", reads, gets.size)
        }
    }

    @Test fun `K3_D04 with no KRX use at intake nothing is queued, and an exchange alert goes on without one`() = runTest {
        rig(this) {
            snapshot = snapshotOf(krx = false)
            deferPosts = true
            deliver(push(krx.source, krx.asset, krx.id))
            assertEquals("nothing queued", 0, posted.size)
            deferPosts = false
            deliver(push(upbit.source, upbit.asset, upbit.id))
            assertEquals("the exchange alert is published", 1, predicates.size)
            assertTrue(predicates.single()())
        }
    }
}
