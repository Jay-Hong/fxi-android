package com.jay.fxi.data.entitlements

import androidx.datastore.preferences.core.edit
import com.jay.fxi.data.auth.AuthIdentityFence
import com.jay.fxi.data.entitlements.control.BootReading
import com.jay.fxi.data.entitlements.control.BootReadingSource
import com.jay.fxi.data.entitlements.control.ControlRecordKeys
import com.jay.fxi.data.entitlements.control.ControlStoreTestStorage
import com.jay.fxi.data.remote.C4MemoryPrefs
import java.util.concurrent.ConcurrentLinkedQueue
import kotlin.coroutines.Continuation
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.intrinsics.suspendCoroutineUninterceptedOrReturn
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Delay
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.InternalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** B05-P1. DT1과 달리 예약 결과 자체를 단언한다. 모든 시간 경계는 같은 가상 시계다. */
@OptIn(ExperimentalCoroutinesApi::class, InternalCoroutinesApi::class)
class RecheckP1Test {
    @Test fun P1_T1_firedBeforeEnsure() = trial { immediate(fireFirst = true) }

    @Test fun P1_T1u_unfiredControl() = trial { immediate(fireFirst = false) }

    @Test fun P1_T2_firedEntitlementsTakesPremiumBeforeRegistration() = trial {
        joinAtFloor(withCaller = false)
    }

    @Test fun P1_T3_registeredOwnerIsReplacedDuringEnsure() = trial {
        val q1 = reject(fireFirst = false)
        step()
        assertFetch(q1, fe, t0)
        val before = arm()
        assertTrue(before.fired && q1.isActive)
        val query = checkNotNull(inFlight().values.single())
        assertEquals(fe, query.field("intent"))
        assertSame(before.job, query.field("scheduledJob"))

        // 새 거절은 자체적으로 schedule을 호출한다. 그 효과를 배제하고 PAC의 합류와 ensure만 실행한다.
        pacMutex.withLock {
            pac.javaClass.getDeclaredMethod(
                "raiseDemandLocked", RefreshIntent::class.java, Boolean::class.javaPrimitiveType,
                Boolean::class.javaPrimitiveType
            ).apply { isAccessible = true }.invoke(pac, fp, true, false)
            assertEquals(fp, demand().field("intent"))
            assertTrue(q1.isActive)
            assertEquals(before.rev, sch.revision)
            suspendCoroutineUninterceptedOrReturn<Unit> { continuation ->
                pac.javaClass.getDeclaredMethod("ensureDemandArmedLocked", Continuation::class.java)
                    .apply { isAccessible = true }.invoke(pac, continuation)
            }
            // 아직 PAC 잠금 안이다. Q1의 finally나 다음 dispatch가 교체를 대신할 수 없다.
            assertEquals(before.rev + 1, sch.revision)
            assertTrue(q1.isCancelled)
            assertSame(query, inFlight().values.single())
            assertFalse(body.isCompleted)
            assertEquals(fp, arm().intent)
        }
        assertRetry(q1, before, fp, previous = 1, due = t0 + 5_000L)
    }

    @Test fun P1_T4_weakerCallerDoesNotOwnFiredTimer() = trial {
        joinAtFloor(withCaller = true)
    }

    @Test fun P1_T5_cancelAfterRetentionBeforeRegistration() = trial {
        val q1 = reject(fireFirst = true)
        val before = arm()
        val owed = demand()
        pauseSettlement = true
        q1.cancel()
        step()
        assertTrue(q1.isCancelled)
        assertTrue(starts.isEmpty() && inFlight().isEmpty() && h.source.calls.size == baseline)
        assertDetached(before, owed)
        releaseSettlement.complete(Unit)
        assertRetry(q1, before, fe, previous = 0, due = t0 + 5_000L)
    }

    @Test fun P1_T6_unregisteredQueryRearmsOnceAtSettlement() = trial {
        val q1 = reject(fireFirst = false)
        step()
        assertFetch(q1, fe, t0)
        val before = arm()
        val owed = demand()
        pauseSettlement = true
        // 다른 인증 세션으로 답한 전송만 폐기한다. PAC의 binding과 demand는 바뀌지 않는다.
        step(750)
        val original = h.source.identity
        h.source.identity = EntitlementsIdentity(KrxHarnessDefaults.OWNER, 2L)
        body.complete(active)
        step()
        h.source.identity = original
        assertTrue(q1.isActive)
        assertDetached(before, owed)
        assertEquals(0, pac.recheckDiagnostics().registeredQueryCount)
        assertEquals(1, starts.size)
        releaseSettlement.complete(Unit)
        // 수정 전 SCH :80–87,247–259에서 max(t0, 종료 시각 t0+750 + attempt2의 5_000)이다.
        assertRetry(q1, before, fe, previous = 1, due = t0 + 5_750L)
    }

    @Test fun P1_T7_newRefusalsReplaceFiredThenUnfiredTimer() = trial(on = false) {
        val q1 = reject(fireFirst = false)
        step()
        assertFetch(q1, fe, t0)
        val rev = sch.revision
        val grant = h.issueGrant()
        h.rejectKrx(grant)
        val q2 = checkNotNull(arm().job)
        assertTrue(q1.isCancelled && q2.isActive)
        // 수정 전 SCH :80–87,247–259의 max(기존 floor, now + backoff)는 D2 +5초, D3 +10초다.
        assertEquals(2, arm().attempt)
        assertEquals(t0 + 5_000L, arm().floor)
        h.rejectKrx(grant)
        val q3 = checkNotNull(arm().job)
        assertTrue(q2.isCancelled && q3.isActive)
        assertEquals(rev + 2, sch.revision)
        assertEquals(3, arm().attempt)
        assertEquals(t0 + 10_000L, arm().floor)
        holdNext()
        step(9_999)
        assertTrue(q1.isCompleted && q2.isCompleted)
        assertEquals(1, starts.size)
        step(1)
        assertFetch(q3, fe, t0 + 10_000L, previous = 1)
    }

    @Test fun P1_T8_scopeEndDoesNotRearmAtSettlement() = trial {
        val q1 = reject(fireFirst = false)
        val before = arm()
        val owed = demand()
        parent.cancel()
        step()
        assertTrue(parent.isCompleted && q1.isCancelled)
        assertDetached(before, owed)
        step(60_000)
        assertEquals(before.rev, sch.revision)
        assertNull(arm().job)
        assertEquals(baseline, h.source.calls.size)
    }

    @Test fun P1_T9_restartRefusalsLeaveDemandForNextSettlement() = runTest {
        // 실제 restart의 첫 승인 요청에서 protect, 다음 요청에서 registerQuery만 거절한다.
        val prefs = C4MemoryPrefs()
        prefs.edit { row ->
            row[ControlStoreTestStorage.SCHEMA] = 2
            for (key in ControlRecordKeys.required(2)) row[ControlRecordKeys.payload(key)] = "[]"
        }
        var epoch = 0
        val owner = DataStoreAccessEpochStore(prefs, EpochIdGenerator { "epoch-${epoch++}" })
        val fence = AuthIdentityFence(KrxHarnessDefaults.OWNER, 1L)
        owner.bindOwner(fence.uid)
        val parent = SupervisorJob()
        val gate = CompletableDeferred<EntitlementsOutcome>()
        var checking = false
        var checks = 0
        val restart = AccessRestartCoordinator(
            owner, AccessPurgePort { error("unexpected purge on a clean binding") },
            deletionPending = {
                if (checking) checks++
                checking && (checks == 1 || checks == 3)
            },
            clock = BootReadingSource { BootReading("boot", testScheduler.currentTime) },
            drainLocal = { _, _, _ -> null }, previousClosure = { _, _ -> null }
        )
        val settled = mutableListOf<Long>()
        lateinit var beta: KrxBetaPac
        val h = krxHarness(parent, KrxHarnessFactory { p ->
            krxBetaPac(
                p.source, owner, p.purger, p.purger, p.scope, p.clock, { fence }, p.orders,
                beforeRecheckSettled = { _, rev -> settled += rev }, restart = restart
            ).also { beta = it }.coordinator
        })
        var failure: Throwable? = null
        try {
            val pac = h.coordinator
            val sch = h.recheckSchedule()
            fun registered() = restart.field("registered") as Map<*, *>
            fun journal() = restart.field("journalAtStart") as Map<*, *>
            h.source.gates.addLast(gate)
            pac.onFreshApprovalRequiredForTest = { checking = true }
            pac.onIdentityChanged(fence).applied()
            val initial = sch.revision
            // 수정 전 SCH :80–87,247–259에서 즉시 Q1 뒤 D2는 5초, D3는 다시 10초다.
            for ((index, at) in listOf(0L, 5_000L).withIndex()) {
                step(at - testScheduler.currentTime)
                assertEquals(1 + 2 * index, checks)
                assertTrue(registered().isEmpty() && journal().isEmpty() && h.source.calls.isEmpty())
                val diag = pac.recheckDiagnostics()
                assertEquals(0, diag.registeredQueryCount)
                assertEquals(fp, diag.owedIntent)
                assertEquals(initial + index + 1, settled.last())
                assertEquals(index + 1, settled.size)
                assertEquals(settled.last() + 1, sch.revision)
                assertTrue(sch.isArmed)
            }
            step(9_999)
            assertTrue(h.source.calls.isEmpty())
            step(1)
            assertEquals(5, checks)
            assertEquals(3, sch.readPrivate("consecutiveAttempts"))
            val call = h.source.calls.single()
            assertTrue(call.freshPremium)
            assertEquals(15_000L, call.atMillis)
            val order = pac.recheckDiagnostics().inFlightOrders.single()
            assertEquals(setOf(order), registered().keys)
            assertEquals(setOf(order), journal().keys)
            checking = false
            gate.complete(active)
            step()
            assertTrue(registered().isEmpty() && journal().isEmpty())
            assertEquals(0, pac.recheckDiagnostics().registeredQueryCount)
            assertNull(pac.recheckDiagnostics().owedIntent)
            assertFalse(sch.isArmed)
            assertEquals(PremiumAccessState.PremiumConfirmed, pac.state.value.state)
            assertEquals(3, settled.size)
        } catch (failed: Throwable) {
            failure = failed
        } finally {
            try {
                gate.complete(active)
                parent.cancel()
                step()
                assertTrue(parent.isCompleted)
            } catch (failed: Throwable) {
                failure = retainFailure(failure, failed)
            } finally {
                try {
                    beta.check.assertHeld()
                } catch (failed: Throwable) {
                    failure = retainFailure(failure, failed)
                }
            }
        }
        failure?.let { throw it }
    }

    @Test fun P1_T10_offImmediateEscalationKeepsFiredPremiumTimer() = trial(on = false) {
        assertNull(pac.krxContestView)
        h.source.gates.addLast(CompletableDeferred<EntitlementsOutcome>().also {
            it.complete(EntitlementsOutcome.Indeterminate(IndeterminateReason.UNTYPED_FORBIDDEN))
        })
        h.source.gates.addLast(body)
        val q1 = observeArm(fireFirst = true, intent = fp) { pac.refresh(fe) }
        assertEquals(QueryOrigin.CALLER, starts.first().origin)
        assertEquals(fe, starts.first().intent)
        step()
        assertFetch(q1, fp, t0, previous = 1)
        assertNull(pac.krxContestView)
    }

    @Test fun P1_T11_floorBlockedCallerFoldsWithoutMovingDeadline() = trial {
        // SCH.shouldQuery는 SCHEDULED에 항상 true다. deferUntilFloor 뒤 ensure를 부르는 쪽은 CALLER다.
        h.undecidedRejection()
        val before = arm()
        val q1 = checkNotNull(before.job)
        h.source.gates.addLast(body)
        step(4_999)
        pac.refresh(fp)
        // 수정 전 SCH :80–87,247–259에서 attempt1은 max(거절 5초, 0), :213–220의 fold는 증가 0이다.
        assertEquals(1, arm().attempt)
        assertEquals(t0 + 5_000L, arm().floor)
        assertEquals(before.copy(intent = fp), arm())
        assertEquals(fp, pac.recheckDiagnostics().owedIntent)
        assertTrue(starts.isEmpty())
        step(1)
        assertFetch(q1, fp, t0 + 5_000L)
    }

    private fun trial(on: Boolean = true, block: suspend Trial.() -> Unit) = runTest {
        val trial = Trial(this, on)
        var failure: Throwable? = null
        try {
            trial.prepare()
            trial.block()
        } catch (failed: Throwable) {
            failure = failed
        } finally {
            try {
                trial.close()
            } catch (failed: Throwable) {
                failure = retainFailure(failure, failed)
            } finally {
                try {
                    trial.beta?.let { it.check.assertHeld() }
                } catch (failed: Throwable) {
                    failure = retainFailure(failure, failed)
                }
            }
        }
        failure?.let { throw it }
    }

    private fun retainFailure(first: Throwable?, later: Throwable): Throwable {
        if (first == null) return later
        if (first !== later) first.addSuppressed(later)
        return first
    }

    private data class Arm(
        val job: Job?, val rev: Long, val attempt: Int, val floor: Long?, val intent: RefreshIntent?, val fired: Boolean
    )

    private data class Start(val order: Long, val at: Long, val origin: QueryOrigin, val intent: RefreshIntent)

    private class Trial(private val test: TestScope, private val on: Boolean) {
        val parent = SupervisorJob()
        val body = CompletableDeferred<EntitlementsOutcome>()
        val releaseSettlement = CompletableDeferred<Unit>()
        var pauseSettlement = false
        private val gates = mutableListOf(body)
        private val faults = ConcurrentLinkedQueue<Throwable>()
        private val workers = mutableListOf<Thread>()
        private val fetchJobs = mutableListOf<Job?>()
        val starts = mutableListOf<Start>()
        private val settled = mutableListOf<Pair<Long, Long>>()
        private val caller = Thread.currentThread()
        private val lane = Lane(StandardTestDispatcher(test.testScheduler))
        private var crossFloor = false
        @Volatile private var watching = false
        private var fire = false
        private var slices = 0
        private var arms = 0
        private var first: Arm? = null
        private var firstDemand: Any? = null
        private var binding = 0L
        var t0 = 0L
        var baseline = 0

        var beta: KrxBetaPac? = null
            private set

        val h: KrxHarness = test.krxHarness(parent, KrxHarnessFactory { p ->
            val traced = object : EntitlementsSource by p.source {
                override suspend fun fetch(freshPremium: Boolean): EntitlementsResult {
                    fetchJobs += currentCoroutineContext()[Job]
                    return p.source.fetch(freshPremium)
                }
            }
            val scope = CoroutineScope(p.scope.coroutineContext + lane)
            val clock = RecheckClock { p.clock.elapsedMillis().also { clockRead() } }
            val beforeSettled: suspend (Long, Long) -> Unit = { b, rev ->
                settled += b to rev
                if (pauseSettlement) releaseSettlement.await()
            }
            if (on) {
                krxBetaPac(
                    traced, p.store, p.purger, p.purger, scope, clock, { p.source.liveFence }, p.orders,
                    beforeRecheckSettled = beforeSettled
                ).also { beta = it }.coordinator
            } else {
                PremiumAccessCoordinator(
                    traced, p.store, p.purger, p.purger, scope, clock, jitter = ProbeJitter.None, liveFence = { p.source.liveFence },
                    orders = p.orders, beforeRecheckSettled = beforeSettled
                )
            }
        }, onBackgroundFailure = { faults.add(it) })
        val pac get() = h.coordinator
        val sch get() = h.recheckSchedule()
        val pacMutex get() = pac.field("mutex") as Mutex
        private val schLocked get() = (sch.readPrivate("mutex") as Mutex).isLocked
        fun inFlight() = pac.field("inFlightQueries") as Map<*, *>
        fun demand() = checkNotNull(h.recheckDemandSnapshot())
        fun arm() = Arm(
            sch.readPrivate("pending") as Job?, sch.revision, sch.readPrivate("consecutiveAttempts") as Int,
            sch.readPrivate("earliestAllowedAtMillis") as Long?, sch.readPrivate("pendingIntent") as RefreshIntent?,
            sch.readPrivate("pendingFired") as Boolean
        )

        suspend fun prepare() {
            h.grantedKrxVisible()
            binding = pac.recheckDiagnostics().bindingEpoch
            t0 = test.testScheduler.currentTime
            baseline = h.source.calls.size
            check(baseline > 0 && baseline == fetchJobs.size && h.source.gates.isEmpty())
            check(arm().job == null && arm().attempt == 0 && (arm().floor ?: t0) <= t0)
            check(h.recheckDemandSnapshot() == null && inFlight().isEmpty() && parent.children.none())
            check((pac.krxContestView != null) == on)
            pac.onQueryStartedForTest = { order, at, origin, intent, only ->
                if (only || !inFlight().containsKey(order)) faults.add(AssertionError("unexpected registration $order"))
                starts += Start(order, at, origin, intent)
            }
        }

        fun holdNext() {
            val gate = CompletableDeferred<EntitlementsOutcome>()
            gates += gate
            h.source.gates.addLast(gate)
        }

        fun step(millis: Long = 0) {
            test.step(millis)
            noFaults()
        }

        private fun noFaults() {
            faults.peek()?.let { throw AssertionError("P1 dispatcher or background failure", it) }
        }

        private fun clockRead() {
            if (Thread.currentThread() !== caller) return
            if (crossFloor) {
                crossFloor = false
                // CALLER가 queryAt을 읽은 직후 선점된 순서다. 반환값은 읽은 시각, Q1은 1ms 뒤 만기다.
                check(pacMutex.isLocked && !schLocked && !arm().fired && arm().intent == fe)
                val before = arm()
                test.step(1)
                check(pacMutex.isLocked && !schLocked && arm() == before.copy(fired = true))
                check(before.job?.isActive == true && starts.none { it.origin == QueryOrigin.SCHEDULED })
                check(demand().field("intent") == fe)
            }
            // DT1과 같이 SCH.schedule의 attempt 증가 뒤, revision 대입 전 clock만 센다.
            if (watching && schLocked) arms++
        }

        /** DT1 F는 Q1이 SCH와 PAC에서 차례로 정지하도록 두 Runnable만 실행한다. U는 둘 다 큐에 둔다. */
        private inner class Lane(private val queue: TestDispatcher) : CoroutineDispatcher(), Delay by queue {
            override fun isDispatchNeeded(context: CoroutineContext) = true

            override fun dispatch(context: CoroutineContext, block: Runnable) {
                var handedOff = false
                if (watching && Thread.currentThread() === caller && arms == 1 && faults.isEmpty()) {
                    try {
                        val job = checkNotNull(context[Job])
                        if (first == null) {
                            check(pacMutex.isLocked && schLocked && job.isActive && parent.children.any { it === job })
                            check(arm().job == null && !arm().fired)
                            first = arm().copy(job = job)
                            firstDemand = demand()
                        }
                        if (fire && slices < 2) {
                            val original = checkNotNull(first)
                            check(job === original.job && job.isActive && pacMutex.isLocked)
                            if (slices == 0) check(schLocked && arm().job == null) else check(arm() == original)
                            val worker = Thread({
                                try {
                                    block.run()
                                } catch (t: Throwable) {
                                    faults.add(t)
                                }
                            }, "P1-Q1-${slices + 1}").apply { isDaemon = true }
                            workers += worker
                            worker.start()
                            handedOff = true
                            worker.join(3_000L)
                            check(!worker.isAlive && job.isActive && pacMutex.isLocked && firstDemand === demand())
                            check(starts.none { it.origin == QueryOrigin.SCHEDULED } && settled.isEmpty())
                            if (slices == 0) {
                                check(schLocked && arm().job == null && !arm().fired)
                            } else {
                                check(!schLocked && arm() == original.copy(fired = true))
                                check(inFlight().keys == starts.map { it.order }.toSet())
                            }
                            slices++
                        }
                    } catch (t: Throwable) {
                        faults.add(t)
                    }
                }
                if (!handedOff) queue.dispatch(context, block)
            }
        }

        suspend fun observeArm(fireFirst: Boolean, intent: RefreshIntent, action: suspend () -> Unit): Job {
            val rev0 = sch.revision
            fire = fireFirst
            watching = true
            try {
                action()
            } finally {
                watching = false
            }
            noFaults()
            assertEquals(if (fireFirst) 2 else 0, slices)
            val original = checkNotNull(first)
            val q1 = checkNotNull(original.job)
            assertEquals(1, arms)
            assertEquals(rev0 + 1, original.rev)
            assertEquals(1, original.attempt)
            assertEquals(t0, original.floor)
            assertEquals(intent, original.intent)
            assertEquals(original.copy(fired = fireFirst), arm())
            assertEquals(0L, checkNotNull(arm().floor) - checkNotNull(original.floor))
            assertSame(q1, arm().job)
            assertTrue(q1.isActive)
            assertFalse(q1.isCancelled)
            assertSame(firstDemand, demand())
            assertEquals(binding, demand().field("binding"))
            assertEquals(intent, demand().field("intent"))
            assertEquals(false, demand().field("reapprovalOnly"))
            assertTrue(settled.isEmpty())
            return q1
        }

        suspend fun reject(fireFirst: Boolean): Job {
            val grant = h.issueGrant()
            val marker = pac.krxContestView?.let { view ->
                check(view.state.phase == KrxContestPhase.OPEN && view.state.permitSeq > view.rejectedPermit)
                KrxSendMarker(checkNotNull(h.store.record.krxCapabilityEpoch), view.state.permitSeq)
            }
            val reservation = pac.reserveRejection(grant, KrxHarnessDefaults.KRX_REFUSAL, marker)
            h.source.gates.addLast(body)
            val q1 = observeArm(fireFirst, fe) { pac.onTopicRejected(reservation) }
            assertTrue(inFlight().isEmpty() && starts.isEmpty() && h.source.calls.size == baseline)
            assertTrue((demand().field("raisedAt") as Long) > reservation.order)
            assertEquals(reservation.order, pac.rejectionView(grant).latestCurrent)
            if (on) assertEquals(reservation.order, checkNotNull(pac.krxContestView).state.barrier)
            return q1
        }

        suspend fun immediate(fireFirst: Boolean) {
            val q1 = reject(fireFirst)
            val original = checkNotNull(first)
            // 수정 전 SCH :80–87,247–259의 최초 attempt1 backoff는 0이며 FE 최소 지연도 0이다.
            for (offset in listOf(0L, 2_000L, 4_999L, 5_000L)) {
                step(t0 + offset - test.testScheduler.currentTime)
                assertEquals(t0 + offset, test.testScheduler.currentTime)
                assertEquals(original.copy(fired = true), arm())
                assertFalse(q1.isCompleted || body.isCompleted)
                assertSame(firstDemand, demand())
                assertTrue(settled.isEmpty())
                assertFetch(q1, fe, t0)
                val diag = pac.recheckDiagnostics()
                assertEquals(binding, diag.bindingEpoch)
                assertEquals(fe, diag.owedIntent)
                assertEquals(listOf(starts.single().order), diag.inFlightOrders)
                assertTrue(starts.single().order > (demand().field("raisedAt") as Long))
            }
        }

        suspend fun joinAtFloor(withCaller: Boolean) {
            val r = if (withCaller) {
                holdNext()
                h.parts.scope.launch(start = CoroutineStart.UNDISPATCHED) { pac.refresh(fe) }.also {
                    assertTrue(it.isActive)
                    assertEquals(QueryOrigin.CALLER, starts.single().origin)
                    assertEquals(fe, starts.single().intent)
                    assertEquals(binding, checkNotNull(inFlight().values.single()).field("binding"))
                }
            } else null
            h.undecidedRejection()
            val before = arm()
            val q1 = checkNotNull(before.job)
            assertEquals(fe, before.intent)
            // 수정 전 SCH :80–87,247–259에서 첫 H1′은 max(5_000, attempt1의 0)이다.
            assertEquals(1, before.attempt)
            assertEquals(t0 + 5_000L, before.floor)
            h.source.gates.addLast(body)
            step(4_999)
            crossFloor = true
            pac.refresh(fp)
            assertFalse(crossFloor)
            assertEquals(fp, demand().field("intent"))
            assertEquals(before.copy(intent = fp, fired = true), arm())
            assertSame(q1, arm().job)
            assertTrue(q1.isActive && !q1.isCancelled)
            assertEquals(if (withCaller) 1 else 0, inFlight().size)
            step()
            assertFetch(q1, fp, t0 + 5_000L, previous = if (withCaller) 1 else 0)
            assertEquals(starts.map { it.order }.toSet(), inFlight().keys)
            if (r != null) {
                assertTrue(r.isActive)
                assertSame(r, fetchJobs[baseline])
                assertNull(checkNotNull(inFlight()[starts.first().order]).field("scheduledJob"))
            }
            assertTrue(starts.last().order > (demand().field("raisedAt") as Long))
            step(5_000)
            assertEquals(1, starts.count { it.origin == QueryOrigin.SCHEDULED })
            assertEquals(1, h.source.calls.drop(baseline).count { it.freshPremium })
            assertTrue(settled.isEmpty())
        }

        fun assertFetch(job: Job, intent: RefreshIntent, at: Long, previous: Int = 0) {
            assertEquals(previous + 1, starts.size)
            val start = starts.last()
            assertEquals(QueryOrigin.SCHEDULED, start.origin)
            assertEquals(intent, start.intent)
            assertEquals(at, start.at)
            val registration = checkNotNull(inFlight()[start.order])
            assertEquals(binding, registration.field("binding"))
            assertEquals(intent, registration.field("intent"))
            assertEquals(baseline + previous + 1, h.source.calls.size)
            assertEquals(at, h.source.calls.last().atMillis)
            assertEquals(intent == fp, h.source.calls.last().freshPremium)
            assertEquals(h.source.calls.size, fetchJobs.size)
            assertSame(job, fetchJobs.last())
            assertSame(job, arm().job)
            assertTrue(job.isActive && arm().fired)
        }

        fun assertDetached(before: Arm, owed: Any) {
            assertEquals(listOf(binding to before.rev), settled)
            assertSame(owed, demand())
            assertTrue(inFlight().isEmpty())
            assertEquals(before.copy(job = null, fired = false), arm())
        }

        fun assertRetry(q1: Job, before: Arm, intent: RefreshIntent, previous: Int, due: Long) {
            step()
            assertEquals(previous, starts.size)
            val after = arm()
            val q2 = checkNotNull(after.job)
            assertTrue(q1.isCompleted && q2.isActive && !after.fired)
            assertNotSame(q1, q2)
            assertEquals(listOf(binding to before.rev), settled)
            assertTrue(inFlight().isEmpty())
            assertEquals(before.rev + 1, after.rev)
            assertEquals(1, after.attempt - before.attempt)
            // 수정 전 SCH :80–87,247–259에서 attempt2는 max(기존 floor, now + max(0, 5_000))이다.
            assertEquals(2, after.attempt)
            assertEquals(due, after.floor)
            assertEquals(intent, after.intent)
            if (h.source.gates.isEmpty()) holdNext()
            step(4_999)
            assertEquals(previous, starts.size)
            assertEquals(after, arm())
            step(1)
            assertFetch(q2, intent, due, previous)
            step(10_000)
            assertEquals(after.copy(fired = true), arm())
            assertEquals(previous + 1, starts.size)
            assertEquals(1, settled.size)
        }

        fun close() {
            watching = false
            crossFloor = false
            releaseSettlement.complete(Unit)
            parent.cancel()
            gates.forEach { it.complete(active) }
            h.source.gates.clear()
            for (worker in workers) {
                if (worker.isAlive) {
                    worker.interrupt()
                    worker.join(3_000L)
                }
                check(!worker.isAlive)
            }
            test.step()
            pac.onQueryStartedForTest = null
            noFaults()
            check(parent.isCompleted && parent.children.none())
            check(!pacMutex.isLocked && !schLocked && inFlight().isEmpty() && arm().job == null)
        }
    }

    private companion object {
        val fe = RefreshIntent.FORCE_ENTITLEMENTS
        val fp = RefreshIntent.FORCE_PREMIUM
        val active = EntitlementsOutcome.StableActive(krxVisible = true)

        fun Any.field(name: String): Any? =
            javaClass.getDeclaredField(name).apply { isAccessible = true }.get(this)
    }
}
