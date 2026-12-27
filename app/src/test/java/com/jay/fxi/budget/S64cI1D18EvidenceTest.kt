package com.jay.fxi.budget

import com.jay.fxi.data.auth.AuthIdentityFence
import com.jay.fxi.data.graph.GraphKey
import com.jay.fxi.data.graph.GraphRequestSource
import com.jay.fxi.data.graph.GraphTabRecoveryDemand
import com.jay.fxi.data.remote.TopicGrantToken
import com.jay.fxi.data.remote.TopicSessionFence
import com.jay.fxi.data.remote.TopicUseLifetime
import com.jay.fxi.domain.model.GraphPeriod
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

/** Local fake evidence only; no Category, rig, transport, store or production owner. */
@OptIn(ExperimentalCoroutinesApi::class)
class S64cI1D18EvidenceTest {
    private class Primary : RuntimeException("fixture-primary")
    private class Secondary : RuntimeException("fixture-evidence")
    private val cycleCalls = listOf("first", "outside", "second", "last", "nanoTime")

    private class Fixture(private val scope: TestScope) {
        val primary = Primary()
        val clockError = Secondary()
        val fence = TopicSessionFence(AuthIdentityFence("fixture", 1L), "fixture", TopicGrantToken(7L))
        val lifetime = TopicUseLifetime(fence.grant, 0L)
        val source = GraphRequestSource(fence, lifetime)
        val context = Any()
        val key = GraphKey("usd", GraphPeriod.ONE_DAY)
        val one = SendRecorder.Exchange(0L, "/fixture/one", emptyMap(), "api").also { it.endBody(7L) }
        val two = SendRecorder.Exchange(0L, "/fixture/two", emptyMap(), "api").also { it.endBody(9L) }
        val calls = mutableListOf<String>()
        val returned = mutableListOf<Any>()
        val lines = mutableListOf<String>()
        var mainCalls = 0
        var externalCalls = 0
        var decisionCalls = 0
        var evidenceCalls = 0
        var lifecycleCalls = 0
        var failAt: Int? = null
        var evidenceFailAt: Int? = null
        var failure: Throwable = primary
        var lifecycleFailure: Throwable? = null
        var confirmed = false
        var t0 = 0L
        var deadline = 20_000_000_000L
        var timeBase = 0L
        var mainDelayAt: Map<Int, Long> = emptyMap()
        var mainValue: (Int, Boolean, S64cI1D18.MainRead) -> S64cI1D18.MainRead = { _, _, m -> m }
        var outsideValue: (Int, Boolean, S64cI1D18.ExternalRead) -> S64cI1D18.ExternalRead = { _, _, x -> x }
        var decisionValue: (Int, Long) -> Long = { _, now -> now }
        var sinkFailure: (String) -> Throwable? = { null }
        lateinit var observation: S64cI1D18
        private val originMillis = scope.testScheduler.currentTime
        private val now: Long get() = timeBase + (scope.testScheduler.currentTime - originMillis) * 1_000_000L

        private fun called(stage: String) {
            val at = calls.size
            calls += stage
            if (at == failAt) throw failure
        }

        // The sole construction/run site in this class. Callback counts are independent of the journal.
        suspend fun execute(): Throwable? {
            observation = S64cI1D18("C04", t0, deadline,
                readMain = {
                    val n = mainCalls++
                    called(if (n % 2 == 0) "first" else "second")
                    mainDelayAt[n]?.let { delay(it) }
                    val raw = S64cI1D18.MainRead(now, now, source, context, key,
                        if (confirmed) 1L else null, GraphTabRecoveryDemand.None, emptyMap(), emptyList())
                    mainValue(n / 2, n % 2 == 0, raw).also { returned += it }
                },
                readExternal = {
                    val n = externalCalls++
                    called(if (n % 2 == 0) "outside" else "last")
                    val raw = S64cI1D18.ExternalRead(fence, lifetime, listOf(one to one.bodyEnd, two to two.bodyEnd))
                    outsideValue(n / 2, n % 2 == 0, raw).also { returned += it }
                },
                nanoTime = {
                    val n = decisionCalls++
                    called("nanoTime")
                    decisionValue(n, now).also { returned += it }
                },
                evidenceNanoTime = {
                    val n = evidenceCalls++
                    if (n == evidenceFailAt) throw clockError
                    90_000_000_000L + n
                },
                emitLine = { line ->
                    lines += line
                    sinkFailure(line)?.let { throw it }
                })
            return try {
                observation.run {
                    lifecycleCalls++
                    lifecycleFailure?.let { throw it }
                    "S64C-I1 D18 row=C04 lifecycle=fixture"
                }
                null
            } catch (caught: Throwable) { caught }
        }
    }

    private fun assertValues(f: Fixture) {
        val successful = f.observation.reads.filter { it.succeeded }
        assertEquals(f.returned.size, successful.size)
        for ((value, item) in f.returned.zip(successful.map { it.value })) {
            if (value is Long) assertEquals(value, item) else assertSame(value, item)
        }
        for ((n, item) in f.observation.reads.withIndex()) assertEquals(n, item.sequence)
        for (item in successful) {
            assertNull(item.failure)
            when (val value = item.value) {
                is S64cI1D18.MainRead -> {
                    assertSame(f.source, value.source)
                    assertSame(f.key, value.key)
                    assertSame(f.context, value.context)
                    assertEquals(value.entered, value.ended)
                    assertTrue(value.tabs.isEmpty())
                    assertTrue(value.budgets.isEmpty())
                }
                is S64cI1D18.ExternalRead -> {
                    assertSame(f.fence, value.fence)
                    assertSame(f.lifetime, value.lifetime)
                    assertSame(f.one, value.bodies[0].first)
                    assertEquals(7L, value.bodies[0].second)
                    assertSame(f.two, value.bodies[1].first)
                    assertEquals(9L, value.bodies[1].second)
                }
            }
        }
    }

    private fun assertPrimary(f: Fixture, caught: Throwable?, successes: Int, stage: String, completed: Int) {
        assertSame(f.failure, caught)
        assertEquals(completed, f.observation.cycles.size)
        assertEquals(successes + 1, f.observation.reads.size)
        assertEquals(successes, f.observation.reads.count { it.succeeded })
        val failed = f.observation.reads.last()
        assertEquals(stage, failed.stage)
        assertSame(f.failure, failed.failure)
        assertNull(failed.value)
        assertFalse(failed.succeeded)
        assertEquals(90_000_000_000L + 2L * successes, failed.startedAt)
        assertEquals(90_000_000_001L + 2L * successes, failed.endedAt)
        val runFailure = f.observation.failures.first { it.failure === f.failure && it.stage == stage }
        assertEquals(90_000_000_002L + 2L * successes, runFailure.caughtAt)
        for ((n, item) in f.observation.reads.withIndex()) {
            assertEquals(90_000_000_000L + 2L * n, item.startedAt)
            assertEquals(90_000_000_001L + 2L * n, item.endedAt)
        }
        assertEquals(1, f.lifecycleCalls)
        assertEquals("lifecycle", f.observation.emissions.last().label)
        assertValues(f)
    }

    private fun isSummary(line: String) = line.startsWith("S64C-I1 D18 row=C04 branch=")
    private fun isFirstRead(line: String) = line.startsWith("S64C-I1 D18 read row=") && " seq=0 " in line
    private fun isLifecycle(line: String) = line == "S64C-I1 D18 row=C04 lifecycle=fixture"

    @Test fun partialCycleRetainsEverySuccessfulPrefix() = runTest {
        for (point in 0..4) {
            val f = Fixture(this).also { it.failAt = point }
            assertPrimary(f, f.execute(), point, cycleCalls[point], 0)
            assertEquals(cycleCalls.take(point + 1), f.calls)
            assertEquals("UNKNOWN", f.observation.branch)
            assertEquals("OBSERVATION_FAILURE", f.observation.classification)
            assertEquals(listOf("Primary"), f.observation.reasons)
            assertEquals(minOf(2, point / 2 + 1), f.mainCalls)
            assertEquals((point + 1) / 2, f.externalCalls)
            assertEquals(if (point == 4) 1 else 0, f.decisionCalls)
            assertEquals(listOf(f.primary), f.observation.failures.map { it.failure })
        }
    }

    @Test fun laterCycleFailureKeepsBranchAndCompletedCycles() = runTest {
        for (confirmed in listOf(false, true)) for (point in 0..4) {
            val f = Fixture(this).also { it.confirmed = confirmed; it.failAt = 5 + point }
            assertPrimary(f, f.execute(), 5 + point, cycleCalls[point], 1)
            assertEquals(cycleCalls + cycleCalls.take(point + 1), f.calls)
            assertEquals(if (confirmed) "CONFIRMED" else "U", f.observation.branch)
            assertEquals(if (confirmed) "OBSERVATION_FAILURE" else "UNDECIDABLE_AFTER_U", f.observation.classification)
            assertEquals(listOf("Primary"), f.observation.reasons)
            assertEquals(1, f.observation.reads.last().cycle)
        }
    }

    @Test fun decisionClockFailuresAreNotRetried() = runTest {
        val settle = Fixture(this).also {
            it.mainValue = { _, _, m -> m.copy(demand = GraphTabRecoveryDemand.Unreadable) }
            it.failAt = 5
        }
        assertPrimary(settle, settle.execute(), 5, "settle-nanoTime", 1)
        assertEquals(cycleCalls + "nanoTime", settle.calls)
        assertEquals(2, settle.decisionCalls)
        val quiet = Fixture(this).also { it.failAt = 10 }
        assertPrimary(quiet, quiet.execute(), 10, "quiet-nanoTime", 2)
        assertEquals(cycleCalls + cycleCalls + "nanoTime", quiet.calls)
        assertEquals(3, quiet.decisionCalls)
    }

    private fun oracleFixture(scope: TestScope, kind: String): Fixture = Fixture(scope).also { f ->
        f.mainValue = { cycle, _, m -> if (cycle != 1) m else when (kind) {
            "budget" -> m.copy(budgets = listOf(S64cI1D18.Budget(Any(), null, "usd", 1, 2, 3L, null, null)))
            "demand" -> m.copy(demand = GraphTabRecoveryDemand.Unreadable)
            "tabs" -> m.copy(tabs = mapOf(Any() to Any()))
            else -> m
        } }
        if (kind == "body") f.outsideValue = { cycle, _, x ->
            if (cycle == 1) x.copy(bodies = x.bodies.map { it.first to null }) else x
        }
        if (kind == "stable") f.outsideValue = { cycle, _, x ->
            if (cycle == 1) x.copy(fence = f.fence.copy(userAccessEpoch = "other")) else x
        }
    }

    private fun assertOracle(f: Fixture, caught: Throwable?, kind: String) {
        val reason = "contract(D18-ON-settle):C04/" + if (kind == "budget") "recoveryBudgets" else "settle-entry"
        assertTrue(caught is AssertionError)
        assertEquals(reason, caught?.message)
        assertEquals(listOf(reason), f.observation.reasons)
        assertEquals("U_VIOLATION", f.observation.classification)
        assertEquals(2, f.observation.cycles.size)
        assertEquals(10, f.observation.reads.size)
        assertTrue(f.observation.reads.all { it.succeeded })
        assertEquals(cycleCalls + cycleCalls, f.calls)
        val failure = f.observation.failures.first { it.stage == "oracle" }
        assertSame(caught, failure.failure)
        assertNotNull(failure.caughtAt)
    }

    @Test fun oracleFailureKeepsItsOriginalResponsibility() = runTest {
        for (kind in listOf("budget", "demand", "tabs", "body", "stable")) {
            val f = oracleFixture(this, kind)
            assertOracle(f, f.execute(), kind)
        }
    }

    @Test fun emissionFailuresAreSuppressedByIdentity() = runTest {
        // Six independent primary sites x three sink sites, then all three sinks together.
        for (point in 0..5) for (sink in 0..2) {
            val f = if (point == 5) oracleFixture(this, "budget") else Fixture(this).also { it.failAt = point }
            val secondary = Secondary()
            f.sinkFailure = { line -> if (when (sink) {
                0 -> isSummary(line); 1 -> isFirstRead(line); else -> isLifecycle(line)
            }) secondary else null }
            val caught = f.execute()
            if (point == 5) assertOracle(f, caught, "budget")
            else assertPrimary(f, caught, point, cycleCalls[point], 0)
            assertEquals(listOf(secondary), caught!!.suppressed.toList())
            assertSame(secondary, f.observation.emissions.single { it.failure != null }.failure)
            assertTrue(f.observation.emissions.any { it.label == "evidence-status" })
            assertEquals("lifecycle", f.observation.emissions.last().label)
        }
        val f = Fixture(this).also { it.failAt = 1 }
        val errors = List(3) { Secondary() }
        f.sinkFailure = { line -> when {
            isSummary(line) -> errors[0]; isFirstRead(line) -> errors[1]; isLifecycle(line) -> errors[2]; else -> null
        } }
        assertPrimary(f, f.execute(), 1, "outside", 0)
        assertEquals(errors, f.primary.suppressed.toList())
        // Formatting (not just sink I/O) may fail while printing a preserved budget field.
        val formatter = Secondary()
        val formatting = Fixture(this).also { fixture ->
            val badDeadline = object { override fun toString(): String = throw formatter }
            fixture.mainValue = { cycle, _, m -> if (cycle == 1)
                m.copy(budgets = listOf(S64cI1D18.Budget(Any(), null, "usd", 1, 2, badDeadline, null, null))) else m }
        }
        val original = formatting.execute()
        assertOracle(formatting, original, "budget")
        assertEquals(listOf(formatter), original!!.suppressed.toList())
        assertEquals(4, formatting.observation.emissions.count { it.failure === formatter })
        assertTrue(formatting.observation.emissions.last().succeeded)
    }

    @Test fun emissionFailureWithoutPrimaryBecomesFinal() = runTest {
        for (sink in 0..3) {
            val f = Fixture(this)
            val errors = List(3) { Secondary() }
            f.sinkFailure = { line -> when {
                (sink == 0 || sink == 3) && isSummary(line) -> errors[0]
                (sink == 1 || sink == 3) && isFirstRead(line) -> errors[1]
                (sink == 2 || sink == 3) && isLifecycle(line) -> errors[2]
                else -> null
            } }
            val caught = f.execute()
            assertSame(errors[if (sink == 3) 0 else sink], caught)
            assertEquals(if (sink == 3) errors.drop(1) else emptyList<Throwable>(), caught!!.suppressed.toList())
            assertEquals("U_OBSERVED_PENDING_LOSSLESS", f.observation.classification)
            assertEquals(listOf("PENDING_EVIDENCE:quiet-lossless-events-or-invariant"), f.observation.reasons)
            assertEquals(38, f.observation.cycles.size)
            assertEquals(225, f.observation.reads.size)
            assertEquals(1, f.lifecycleCalls)
            assertEquals("lifecycle", f.observation.emissions.last().label)
            assertValues(f)
        }
    }

    @Test fun lifecycleFormattingFailureIsBoundToPrimary() = runTest {
        for (withPrimary in listOf(false, true)) {
            val secondary = Secondary()
            val f = Fixture(this).also {
                if (withPrimary) it.failAt = 1
                it.lifecycleFailure = secondary
            }
            val caught = f.execute()
            assertSame(if (withPrimary) f.primary else secondary, caught)
            assertEquals(if (withPrimary) listOf(secondary) else emptyList<Throwable>(), caught!!.suppressed.toList())
            assertEquals(1, f.lifecycleCalls)
            assertEquals(0, f.lines.count(::isLifecycle))
            assertEquals("lifecycle", f.observation.emissions.last().label)
            assertSame(secondary, f.observation.emissions.last().failure)
            assertEquals(if (withPrimary) 0 else 38, f.observation.cycles.size)
        }
    }

    @Test fun evidenceClockFailureIsVisibleAndCannotReplacePrimary() = runTest {
        // start/end of a successful first read, start/failure of a failed outside read.
        for ((withPrimary, point) in listOf(false to 0, false to 1, true to 2, true to 3)) {
            val f = Fixture(this).also {
                if (withPrimary) it.failAt = 1
                it.evidenceFailAt = point
            }
            val caught = f.execute()
            assertSame(if (withPrimary) f.primary else f.clockError, caught)
            assertEquals(if (withPrimary) listOf(f.clockError) else emptyList<Throwable>(), caught!!.suppressed.toList())
            val entry = f.observation.reads[if (withPrimary) 1 else 0]
            if (point % 2 == 0) assertNull(entry.startedAt) else assertNull(entry.endedAt)
            val clockFailure = f.observation.failures.single { it.failure === f.clockError }
            assertTrue(clockFailure.stage.startsWith("evidence-clock/"))
            assertNull(clockFailure.caughtAt)
            assertEquals(if (withPrimary) cycleCalls.take(2) else normalCalls(), f.calls)
            assertValues(f)
        }
        val caughtClock = Fixture(this).also { it.failAt = 0; it.evidenceFailAt = 2 }
        assertSame(caughtClock.primary, caughtClock.execute())
        assertNull(caughtClock.observation.failures.first { it.stage == "first" }.caughtAt)
        assertEquals(listOf(caughtClock.clockError), caughtClock.primary.suppressed.toList())
        assertTrue(caughtClock.observation.failures.any { it.stage == "evidence-clock/run-failure" })
        val sink = Secondary()
        val emitClock = Fixture(this).also { f ->
            f.evidenceFailAt = 450 // after 225 successful reads, during failed summary emission
            f.sinkFailure = { if (isSummary(it)) sink else null }
        }
        assertSame(sink, emitClock.execute())
        assertEquals(listOf(emitClock.clockError), sink.suppressed.toList())
        assertTrue(emitClock.observation.failures.any { it.stage == "evidence-clock/emit/summary" && it.caughtAt == null })
        assertEquals(225, emitClock.observation.reads.size)
        assertEquals(normalCalls(), emitClock.calls)
    }

    @Test fun selfSuppressionAndRepeatedSecondaryAreSafe() = runTest {
        val self = Fixture(this).also { f -> f.failAt = 0; f.sinkFailure = { f.primary } }
        assertPrimary(self, self.execute(), 0, "first", 0)
        assertTrue(self.primary.suppressed.isEmpty())
        val repeated = Fixture(this).also { it.failAt = 1 }
        val secondary = Secondary()
        repeated.sinkFailure = { secondary }
        assertPrimary(repeated, repeated.execute(), 1, "outside", 0)
        assertEquals(listOf(secondary), repeated.primary.suppressed.toList())
        assertTrue(repeated.observation.emissions.all { it.failure === secondary })
    }

    private fun normalCalls(): List<String> = buildList {
        addAll(cycleCalls) // initial settled cycle
        addAll(cycleCalls) // independent oracle cycle, before delay
        repeat(35) { add("nanoTime"); addAll(cycleCalls) } // ceil(3500/100)
        addAll(cycleCalls) // separate end cycle
    }

    @Test fun normalOutputAndClassificationStayCompatible() = runTest {
        for (confirmed in listOf(false, true)) {
            val f = Fixture(this).also { it.confirmed = confirmed }
            assertNull(f.execute())
            val o = f.observation
            val branch = if (confirmed) "CONFIRMED" else "U"
            val result = if (confirmed) "CONFIRMED_OBSERVED" else "U_OBSERVED_PENDING_LOSSLESS"
            assertEquals(branch, o.branch)
            assertEquals(result, o.classification)
            assertEquals(listOf("PENDING_EVIDENCE:quiet-lossless-events-or-invariant"), o.reasons)
            assertEquals(38, o.cycles.size) // 1 + 1 + ceil(3500/100) + 1
            assertEquals(76, f.mainCalls)
            assertEquals(76, f.externalCalls)
            assertEquals(73, f.decisionCalls) // 38 completions + 35 quiet decisions
            assertEquals(normalCalls(), f.calls)
            assertEquals(225, o.reads.size) // 38*5 + 35
            assertEquals(450, f.evidenceCalls) // two stamps per successful read
            assertTrue(o.reads.all { it.succeeded && it.startedAt != null && it.endedAt != null })
            for ((n, item) in o.reads.withIndex()) {
                assertEquals(90_000_000_000L + 2L * n, item.startedAt)
                assertEquals(90_000_000_001L + 2L * n, item.endedAt)
            }
            for (cycle in o.cycles) assertNotSame(cycle.first, cycle.second)
            assertTrue(o.failures.isEmpty())
            assertTrue(o.emissions.all { it.succeeded && it.failure == null })
            assertEquals(0L, o.settledAt)
            assertEquals(3_500_000_000L, o.quietNominalEnd)
            assertEquals(o.quietNominalEnd, o.quietActualEnd)
            assertValues(f)
            val expected = mutableListOf("S64C-I1 D18 row=C04 branch=$branch final=$result t0=0 Drow=20000000000 Dsettle=10000000000 settledAt=0 nominal=3500000000 actual=3500000000 reasons=[PENDING_EVIDENCE:quiet-lossless-events-or-invariant]")
            val times = listOf(0L, 0L) + (1L..35L).map { it * 100_000_000L } + 3_500_000_000L
            for ((n, time) in times.withIndex()) {
                for (part in listOf("first", "second")) expected += "S64C-I1 D18 row=C04 cycle=$n part=$part a=$time b=$time source=1 context=2 key=3 online=$confirmed demand=None tabs=[] budgets=[]"
                expected += "S64C-I1 D18 row=C04 cycle=$n completed=$time stable=true outside=[(4, 7), (5, 9)] last=[(4, 7), (5, 9)]"
            }
            assertEquals(115, expected.size)
            assertEquals(expected, f.lines.filter { isSummary(it) || it.startsWith("S64C-I1 D18 row=C04 cycle=") })
            assertEquals(567, f.lines.size) // legacy115 + journal450 + status1 + lifecycle1
            assertEquals(1, f.lines.count(::isLifecycle))
        }
    }

    @Test fun boundariesAndCapKeepTheirOriginalVerdicts() = runTest {
        // Each pair changes only the named boundary by one ns.
        for (over in listOf(false, true)) {
            val settle = Fixture(this).also { it.timeBase = 10_000_000_000L + if (over) 1L else 0L }
            val caught = settle.execute()
            if (over) {
                assertEquals("contract(D18-ON-settle):C04/settle-deadline", caught?.message)
                assertEquals(1, settle.observation.cycles.size)
                assertEquals("U_VIOLATION", settle.observation.classification)
            } else assertNull(caught)
            val gap = Fixture(this).also {
                it.mainDelayAt = mapOf(2 to 250L)
                if (over) it.decisionValue = { n, now -> now + if (n >= 1) 1L else 0L }
            }
            val gapFailure = gap.execute()
            if (over) {
                assertEquals("observation(D18-ON-settle):C04/cycle-gap-over-250ms", gapFailure?.message)
                assertEquals("OBSERVATION_FAILURE", gap.observation.classification)
                assertEquals(2, gap.observation.cycles.size)
            } else assertNull(gapFailure)
            val row = Fixture(this).also { it.deadline = 3_500_000_000L - if (over) 1L else 0L }
            val rowFailure = row.execute()
            if (over) {
                assertEquals("contract(D18-ON-settle):C04/row-deadline", rowFailure?.message)
                assertEquals("U_VIOLATION", row.observation.classification)
                assertEquals(37, row.observation.cycles.size)
            } else assertNull(rowFailure)
        }
        for (kind in listOf("identity", "order", "unfinished", "settle-equal")) {
            val f = Fixture(this)
            when (kind) {
                "identity" -> {
                    val other = Any()
                    f.mainValue = { cycle, _, m -> if (cycle == 1) m.copy(context = other) else m }
                }
                "order" -> f.outsideValue = { cycle, _, x -> if (cycle == 1) x.copy(bodies = x.bodies.reversed()) else x }
                "unfinished" -> {
                    f.outsideValue = { _, _, x -> x.copy(bodies = x.bodies.map { it.first to null }) }
                    f.decisionValue = { n, _ -> if (n == 0) 0L else 10_000_000_000L }
                }
                else -> {
                    f.mainValue = { _, _, m -> m.copy(demand = GraphTabRecoveryDemand.Unreadable) }
                    f.decisionValue = { n, _ -> if (n == 0) 0L else 10_000_000_000L }
                }
            }
            val caught = f.execute()
            val suffix = if (kind == "identity" || kind == "order") "quiet-inventory-or-identity" else "settle-deadline"
            assertEquals("contract(D18-ON-settle):C04/$suffix", caught?.message)
            assertEquals("U_VIOLATION", f.observation.classification)
            assertEquals(if (suffix == "settle-deadline") 1 else 2, f.observation.cycles.size)
        }
        val cap = Fixture(this).also {
            it.mainValue = { _, _, m -> m.copy(demand = GraphTabRecoveryDemand.Unreadable) }
            it.decisionValue = { _, _ -> 0L }
        }
        assertEquals("observation(D18-ON-settle):C04/read-count-cap", cap.execute()?.message)
        assertEquals("OBSERVATION_FAILURE", cap.observation.classification)
        assertEquals(1000, cap.observation.cycles.size)
        assertEquals(2000, cap.mainCalls)
        assertEquals(2000, cap.externalCalls)
        assertEquals(2000, cap.decisionCalls)
        assertEquals(6000, cap.observation.reads.size)
        assertTrue(cap.observation.reads.all { it.succeeded })
        assertEquals("cycle-cap", cap.observation.failures.single().stage)
        assertEquals(1000, cap.observation.failures.single().cycle)
    }
}
