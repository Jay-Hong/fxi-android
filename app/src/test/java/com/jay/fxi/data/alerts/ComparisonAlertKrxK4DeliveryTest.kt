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
import com.jay.fxi.domain.model.ComparisonAlertSetting
import com.jay.fxi.service.AlertTapExtraKind
import com.jay.fxi.service.AlertTapExtras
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
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * K4 (S10-39), a 달러선물 `comparison_alert` in the foreground (`R4c/polish_r7/k4/design.astra.r1` Q5), with the real FCM goldens
 * (`absolute-once`: 달러선물↔하나 on the dollar tab; `signed-repeat`: 업비트−달러선물 kimchi). OFF refuses them before the
 * registry is resolved, as before K4. ON each is handled only under the session's KRX use captured before the Main queue; a
 * withdrawal or a regrant on that queue, or before the banner's own check, marks, reads and publishes nothing. The tap stays
 * the general parser's (the ON tap is a later unit).
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ComparisonAlertKrxK4DeliveryTest {
    private val alice = AuthIdentityFence("user-a", 1)
    private val grantA = TopicGrantToken(11)
    private val krx = ComparisonAlertKrxPolicy.LEG
    private val absolute = "comparison-alert-absolute-once"
    private val signed = "comparison-alert-signed-repeat"

    private fun snapshotOf(krx: Boolean, epoch: String = "K1") = TopicAccessSnapshot.INITIAL.copy(
        revision = 1L,
        facts = TopicAccessFacts.NONE.copy(
            token = grantA, tokenStanding = true, userBlocks = emptySet(),
            capabilityBlocks = if (krx) emptySet() else setOf(TopicAccessBlock.NOT_GRANTED),
            recordFence = AccessFence(alice.uid, "U1", epoch)
        ),
        krxPermitSeq = if (krx) 1L else 0L
    )

    private fun golden(name: String): Map<String, String> {
        val json = Json.parseToJsonElement(requireNotNull(javaClass.getResource("/contracts/v2/fcm/$name.json")).readText()).jsonObject
        return json.getValue("data").jsonObject.mapValues { it.value.jsonPrimitive.content }
    }

    private fun row(id: Int, tab: String, kind: String, left: Pair<String, String>, right: Pair<String, String>, repeat: Int? = null) =
        ComparisonAlertSetting(id, alice.uid, tab, left.first, left.second, right.first, right.second, kind, "gte", 8.0, true, false,
            repeat, null, Instant.fromEpochMilliseconds(0), null)

    /** The goldens' own settings, and a general dollar-tab row the golden's pair names once its 달러선물 leg is a bank. */
    private val dollar = row(103, "usd", "absolute", krx, "hana" to "usd-krw")
    private val kimchi = row(106, "tether", "signed", "upbit" to "usdt-krw", krx, repeat = 60)
    private val general = row(107, "usd", "absolute", "kb" to "usd-krw", "hana" to "usd-krw")
    private fun generalPush() = golden(absolute) + mapOf("left_source" to "kb", "left_asset" to "usd-krw", "setting_id" to "107")

    private class Process : LifecycleOwner {
        val registry: LifecycleRegistry = LifecycleRegistry.createUnsafe(this)
        override val lifecycle: Lifecycle get() = registry
    }

    private class Extras(initial: Map<String, Any?>) : AlertTapExtras {
        val values = initial.toMutableMap()
        override fun readInt(key: String, default: Int): Int = (values[key] as? Int) ?: default
        override fun readString(key: String): String? = values[key] as? String
        override fun kind(key: String): AlertTapExtraKind = when {
            !values.containsKey(key) -> AlertTapExtraKind.MISSING
            values[key] == null -> AlertTapExtraKind.NULL
            values[key] is String -> AlertTapExtraKind.STRING
            values[key] is Int -> AlertTapExtraKind.INT
            else -> AlertTapExtraKind.OTHER
        }
        override fun remove(key: String) { values.remove(key) }
    }

    private inner class Rig(val test: TestScope, switchOn: Boolean) {
        var snapshot = snapshotOf(krx = true)
        private val authority = SnapshotTopicUseAuthority { snapshot }
        val premium = MutableStateFlow(OwnedPremiumAccess(alice.uid, alice.authGeneration, PremiumAccessState.PremiumConfirmed))
        val revisions = MutableStateFlow(0L)
        val access = AlertSettingsAccess(
            { alice }, { TopicSessionFence(alice, "epoch-1", grantA) }, authority, { premium.value }, { true },
            GraphProtectedAdmission({ alice }, DeletionAdmissionStore()), authority, KrxContestSwitch(switchOn)
        )
        private val job = SupervisorJob()
        private val dispatcher = StandardTestDispatcher(test.testScheduler)
        val gets = mutableListOf<Pair<AlertSettingsUse, CompletableDeferred<AuthBoundResult<List<ComparisonAlertSetting>>>>>()
        val comparison = ComparisonAlertSettingsOwner(
            { use, _ -> CompletableDeferred<AuthBoundResult<List<ComparisonAlertSetting>>>().also { gets += use to it }.await() },
            access, { alice }, premium, revisions, CoroutineScope(job + dispatcher), { delay(it) }, { 0.0 },
            post = { _, _, _ -> error("no create") }, put = { _, _, _, _ -> error("no edit") }, remove = { _, _, _ -> error("no delete") }
        )
        var deferPosts = false
        val posted = mutableListOf<() -> Unit>()
        var resolves = 0
        var failures = 0
        val predicates = mutableListOf<() -> Boolean>()
        private val process = Process().also { it.registry.currentState = Lifecycle.State.STARTED }
        val registry = AlertFamilyRefresherRegistry(
            families = listOf<() -> AlertLifecycleAdapter>({ comparison }),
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
        fun answer(vararg rows: ComparisonAlertSetting) {
            gets.last().second.complete(AuthBoundResult({}, Result.success(rows.toList())))
            settle()
        }
        fun loaded() {
            registry.start(); settle()
            answer(dollar, kimchi, general)
        }
        fun deliver(data: Map<String, String>) {
            AlertFamilyRefresherRegistry.deliverComparisonPush(data, { resolves++; registry }) { predicates += it }
            settle()
        }
        fun flags(id: Int) = comparison.state.value.adopted?.rows?.singleOrNull { it.id == id }?.let { it.triggered to it.isEnabled }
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

    @Test fun `K4_D01 OFF refuses both 달러선물 goldens before the registry is resolved`() = runTest {
        rig(this, switchOn = false) {
            assertEquals("premise: OFF adopted the general row only", listOf(general), comparison.state.value.adopted?.rows)
            deliver(golden(absolute))
            deliver(golden(signed))
            assertEquals("not resolved", 0, resolves)
            assertEquals("nothing published", 0, predicates.size)
            assertEquals("nothing read", 1, gets.size)
            deliver(generalPush())
            assertEquals("a general alert still goes", 1, predicates.size)
            assertEquals(true to false, flags(107))
        }
    }

    @Test fun `K4_D02 ON the absolute-once golden marks its row, reads under the KRX use and publishes once`() = runTest {
        rig(this) {
            assertNotNull("premise: the list was read under KRX", gets[0].first.krx)
            assertEquals(false to true, flags(103))
            deliver(golden(absolute))
            assertEquals("marked", true to false, flags(103))
            assertEquals("one read", 2, gets.size)
            assertNotNull("under the captured KRX use", gets[1].first.krx)
            assertEquals("one publication", 1, predicates.size)
            assertTrue("its check holds now", predicates.single()())
            snapshot = snapshotOf(krx = false)
            assertFalse("and fails once the KRX use is withdrawn, the general use still standing", predicates.single()())
            snapshot = snapshotOf(krx = true, epoch = "K2")
            assertFalse("and stays failed after an immediate regrant", predicates.single()())
        }
    }

    @Test fun `K4_D03 ON the signed-repeat golden marks nothing, reads once and publishes once`() = runTest {
        rig(this) {
            deliver(golden(signed))
            assertEquals("a repeat is not marked", false to true, flags(106))
            assertEquals("one read", 2, gets.size)
            assertEquals(1, predicates.size)
            assertTrue(predicates.single()())
        }
    }

    @Test fun `K4_D04 a withdrawal or a regrant on the Main queue marks, reads and publishes nothing`() = runTest {
        for (next in listOf(snapshotOf(krx = false), snapshotOf(krx = true, epoch = "K2"))) rig(this) {
            deferPosts = true
            deliver(golden(absolute))
            assertEquals("queued", 1, posted.size)
            snapshot = next
            posted.removeAt(0)(); settle()
            assertEquals("not marked", false to true, flags(103))
            assertEquals("not published", 0, predicates.size)
            assertEquals("not read", 1, gets.size)
        }
    }

    @Test fun `K4_D05 with no KRX use at intake nothing is queued, and a general alert goes on`() = runTest {
        rig(this) {
            snapshot = snapshotOf(krx = false)
            deferPosts = true
            deliver(golden(signed))
            assertEquals("nothing queued", 0, posted.size)
            deferPosts = false
            deliver(generalPush())
            assertEquals("the general alert is published", 1, predicates.size)
            assertTrue(predicates.single()())
        }
    }

    @Test fun `K4_D06 ON the tap of a 달러선물 golden stays the general parser's and only clears its extras`() = runTest {
        rig(this) {
            for (name in listOf(absolute, signed)) {
                val extras = Extras(golden(name))
                assertTrue(AlertFamilyRefresherRegistry.consumeComparisonTap(extras, true) { resolves++; registry })
                assertTrue("its keys are cleared", AlertFamilyRefresherRegistry.COMPARISON_PAIR_KEYS.none { it in extras.values })
            }
            assertEquals("not resolved", 0, resolves)
            assertEquals(listOf(1, 0), listOf(gets.size, predicates.size))
            assertNull(comparison.state.value.adopted?.rows?.singleOrNull { it.triggered })
        }
    }
}
