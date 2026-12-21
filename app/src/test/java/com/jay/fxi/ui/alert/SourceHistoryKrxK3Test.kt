package com.jay.fxi.ui.alert

import com.jay.fxi.data.alerts.AlertRateLimitEvidence
import com.jay.fxi.data.alerts.AlertRateLimitFloor
import com.jay.fxi.data.alerts.AlertSettingsAccess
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
import com.jay.fxi.data.remote.AuthenticatedEndpoint
import com.jay.fxi.data.remote.TopicDisplayOwner
import com.jay.fxi.data.remote.TopicGrantToken
import com.jay.fxi.data.remote.TopicSessionFence
import com.jay.fxi.data.remote.dto.SourceAlertHistoryItem
import com.jay.fxi.data.repository.AuthBoundResult
import com.jay.fxi.domain.model.AlertCondition
import kotlin.coroutines.Continuation
import kotlin.coroutines.suspendCoroutine
import kotlinx.coroutines.CancellationException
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
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * K3 (S10-37), the 달러선물 history (`R4c/polish_r7/k3/design.astra.r1` Q3·Q6): over the production [SettingsSourceHistoryAccess]
 * with its KRX flag, a real [AlertSettingsAccess] and snapshot authority, the session reads `usd-krw-futures` at its open, retry
 * and pull alike and keeps only the 달러선물 rows; with the switch OFF or no KRX use nothing is read; a KRX withdrawal in flight
 * leaves nothing to draw. The tether scope is unchanged (`SourceHistoryStateHolderTest`).
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SourceHistoryKrxK3Test {
    private val alice = AuthIdentityFence("user-a", 1)
    private val grant = TopicGrantToken(11)
    private val t = Instant.parse("2026-12-15T01:00:00Z")
    private val logs = AuthenticatedEndpoint.SOURCE_NOTIFICATION_LOGS

    private fun item(id: Int, source: String = "krx", asset: String = "usd-krw-futures", threshold: Double = 1400.1, rate: Double = 1400.3) =
        SourceAlertHistoryItem(id, id + 100, source, asset, AlertCondition.ABOVE, threshold, rate, t)

    private fun snapshotOf(krx: Boolean) = TopicAccessSnapshot.INITIAL.copy(
        revision = 1L,
        facts = TopicAccessFacts.NONE.copy(
            token = grant, tokenStanding = true, userBlocks = emptySet(),
            capabilityBlocks = if (krx) emptySet() else setOf(TopicAccessBlock.NOT_GRANTED),
            recordFence = AccessFence(alice.uid, "U1", "K1")
        ),
        krxPermitSeq = if (krx) 1L else 0L
    )

    private class Call(val asset: String, val guard: () -> Boolean) {
        @Volatile var continuation: Continuation<AuthBoundResult<List<SourceAlertHistoryItem>>>? = null
        fun resume(with: Result<AuthBoundResult<List<SourceAlertHistoryItem>>>) {
            val waiting = checkNotNull(continuation) { "the read is not waiting" }
            continuation = null
            waiting.resumeWith(with)
        }
    }

    private inner class Rig(val test: TestScope, switchOn: Boolean, krx: Boolean) {
        var snapshot = snapshotOf(krx)
        val display = TopicDisplayOwner(alice, 1L)
        val floor = AlertRateLimitFloor { test.testScheduler.currentTime }
        val calls = mutableListOf<Call>()
        private val job = SupervisorJob()
        private val scope = CoroutineScope(job + StandardTestDispatcher(test.testScheduler))
        private val authority = SnapshotTopicUseAuthority { snapshot }
        private val access = AlertSettingsAccess(
            { alice }, { TopicSessionFence(alice, "epoch-1", grant) }, authority,
            { OwnedPremiumAccess(alice.uid, alice.authGeneration, PremiumAccessState.PremiumConfirmed) }, { true },
            GraphProtectedAdmission({ alice }, DeletionAdmissionStore()), authority, KrxContestSwitch(switchOn)
        )
        val holder = SourceHistoryStateHolder(
            SettingsSourceHistoryAccess.krx(access) { display },
            SourceHistoryRead { _, a, g -> Call(a, g).also { calls += it }.let { c -> suspendCoroutine { c.continuation = it } } },
            object : SourceHistoryFloor {
                override fun remainingMillis() = floor.remainingMillis(logs)
                override fun record(evidence: AlertRateLimitEvidence) = floor.record(logs, evidence)
            },
            scope, { delay(it) }, tabScope = SourceAlertTabScope.USD_KRX
        )

        fun settle() = test.runCurrent()
        fun body() = holder.currentState()?.body
        fun answer(items: List<SourceAlertHistoryItem>) {
            calls.last().resume(Result.success(AuthBoundResult({}, Result.success(items), null)))
            settle()
        }
        fun close() {
            calls.filter { it.continuation != null }.forEach { it.resume(Result.failure(CancellationException("rig closed"))) }
            job.cancel()
            test.runCurrent()
        }
    }

    private fun rig(test: TestScope, switchOn: Boolean = true, krx: Boolean = true, block: Rig.() -> Unit) {
        val r = Rig(test, switchOn, krx)
        try {
            block(r)
        } finally {
            r.close()
        }
    }

    @Test fun `K3_H01 the session reads usd-krw-futures at the open, retry and pull, and keeps only the 달러선물 rows`() = runTest {
        rig(this) {
            holder.open(display); settle()
            assertEquals("one read for the 달러선물 asset", listOf("usd-krw-futures"), calls.map { it.asset })
            assertTrue(calls[0].guard())
            answer(listOf(item(1), item(2, "upbit", "usdt-krw"), item(3, "krx", "usdt-krw"), item(4, "upbit", "usd-krw-futures"), item(5)))
            val loaded = body() as SourceHistoryBody.Loaded
            assertEquals("the 달러선물 rows only, in order", listOf(1, 5), loaded.items.map { it.id })
            holder.refresh(); settle()
            assertEquals("a pull reads the same asset", listOf("usd-krw-futures", "usd-krw-futures"), calls.map { it.asset })
            calls.last().resume(Result.success(AuthBoundResult({}, Result.failure(com.jay.fxi.data.repository.AlertRepositoryException("x")), null)))
            settle()
            assertTrue("a failure", body() is SourceHistoryBody.Failed)
            holder.retry(); settle()
            assertEquals("a retry reads the same asset", List(3) { "usd-krw-futures" }, calls.map { it.asset })
        }
    }

    @Test fun `K3_H02 with the switch OFF or no KRX use nothing is read`() = runTest {
        rig(this, switchOn = false) {
            holder.open(display); settle()
            assertEquals("OFF: no read", 0, calls.size)
        }
        rig(this, krx = false) {
            holder.open(display); settle()
            assertEquals("no KRX use: no read", 0, calls.size)
        }
    }

    @Test fun `K3_H03 a KRX withdrawal in flight refuses the read and leaves nothing to draw`() = runTest {
        rig(this) {
            holder.open(display); settle()
            snapshot = snapshotOf(krx = false)
            assertFalse("the read's guard refuses", calls[0].guard())
            answer(listOf(item(1)))
            assertNull("nothing to draw", holder.currentState())
        }
    }

    @Test fun `K3_H04 a 달러선물 row is named 달러선물 and keeps two decimals`() {
        val row = sourceHistoryRow(item(1, threshold = 1400.1, rate = 1400.3))
        assertEquals("달러선물", row.exchangeName)
        assertEquals("krx", row.source)
        assertEquals("1400.30", row.triggeredRate)
        assertEquals(BankHistoryConditionText("1400.10", "△", "이상"), row.condition)
        assertEquals("an exchange row is named as before", "업비트", sourceHistoryRow(item(2, "upbit", "usdt-krw")).exchangeName)
    }
}
