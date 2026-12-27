package com.jay.fxi.budget

import com.jay.fxi.budget.S64cMiEvidence.*
import com.jay.fxi.budget.S64cMiEvidence.Kind.*
import com.jay.fxi.budget.S64cMiEvidence.Site.*
import com.jay.fxi.budget.S64cMiEvidenceTest.Sample
import com.jay.fxi.data.entitlements.KrxSendMarker
import com.jay.fxi.data.entitlements.TopicRejectionLedger
import com.jay.fxi.data.remote.DecodedTopicFrame
import com.jay.fxi.data.remote.TopicFrameDecoder
import com.jay.fxi.data.remote.TopicGrantToken
import com.jay.fxi.data.remote.dto.TopicSubscribeRequest
import com.jay.fxi.data.entitlements.TopicGrantIssuer
import com.jay.fxi.data.entitlements.TopicRejectionReservation
import com.jay.fxi.domain.model.TopicRejectionReason
import kotlinx.coroutines.Job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test

/** F2a 기록기 합성 시험(R01–R05, R09). 실물 증거가 아니라 기록기와 판독기의 결속을 본다. */
class S64cMiRecorderTest {
    private val header = Sample(I1).header

    private fun ticks(step: Long = 1_000L): () -> Long { var t = 0L; return { t += step; t } }

    private fun recorder(site: Site = I1, h: Header = header) = S64cMiRecorder(site, h, 0L, ticks())

    /** 표본을 앉힌 객체 번호로 관측 API에 다시 기록한 기록기. [edit]은 기록 전에 사건 자료를 바꾼다. */
    private fun replayed(s: Sample, until: Kind? = null, edit: (Event) -> Fact? = { it.data }): S64cMiRecorder {
        val e = s.sample()
        val rec = S64cMiRecorder(s.site, s.header, 0L, ticks())
        val jobs = S64cMiRig.jobs(e)
        S64cMiRig.seat(rec, jobs)
        val end = until?.let { S64cMiRig.index(e, it) } ?: e.events.size
        for (ev in e.events.subList(0, end)) rec.point(ev.kind, edit(ev), ev.job?.let { jobs.getValue(it) }, ev.gateAtSend)
        return rec
    }

    @Test fun r01ClockAndSequence() {
        val clock = longArrayOf(100, 200, 150, 300)
        var i = 0
        val rec = S64cMiRecorder(I1, header, 100L) { clock[i++] }
        val events = listOf(rec.point(T0), rec.point(BASE), rec.point(PULL), rec.point(ISSUER))
        assertEquals(listOf(1, 2, 3, 4), events.map { it.seq })
        // 뒤로 간 시계는 고치지 않고 그대로 남기되 기록 문제로 표시한다.
        assertEquals(listOf(0L, 100L, 50L, 200L), events.map { it.ns })
        assertEquals(listOf("RECORD/clock"), rec.problems())
        val v = rec.verdict()
        assertEquals(Status.UNVERIFIED, v.status)
        assertEquals("RECORD", v.duty)
        assertEquals("RECORD/clock", v.code)
        assertNull(v.seq)
        assertEquals(listOf(1, 2, 3, 4), rec.seal().events.map { it.seq })
        // 같은 시각 두 건은 문제가 아니다.
        val same = S64cMiRecorder(I1, header, 0L) { 500L }
        assertEquals(listOf(500L, 500L), listOf(same.point(T0), same.point(BASE)).map { it.ns })
        assertTrue(same.problems().isEmpty())
        // 기준보다 앞선(음수) 시각은 기록 문제다.
        val early = S64cMiRecorder(I1, header, 10L) { 5L }
        assertEquals(-5L, early.point(T0).ns)
        assertEquals(listOf("RECORD/clock"), early.problems())
        // 시계 예외는 관측을 깨지 않고 직전 시각으로 남기며 기록 문제가 된다.
        var fail = false
        val thrown = S64cMiRecorder(I1, header, 0L) { if (fail) throw IllegalStateException("clock") else 700L }
        thrown.point(T0)
        fail = true
        val e = thrown.point(BASE)
        assertEquals(2, e.seq)
        assertEquals(700L, e.ns)
        assertEquals(listOf("RECORD/clockRead:IllegalStateException"), thrown.problems())
        assertEquals("RECORD/clockRead:IllegalStateException", thrown.verdict().code)
    }

    @Test fun r02ObjectReferencesAndValues() {
        val rec = recorder()
        val t1 = Thread("same")
        val t2 = Thread("same")
        assertEquals(1, rec.ref(t1))
        assertEquals(2, rec.ref(t2))
        assertEquals(1, rec.ref(t1))
        val a1 = String(charArrayOf('u'))
        val a2 = String(charArrayOf('u'))
        assertTrue(a1 == a2 && a1 !== a2)
        assertNotEquals(rec.ref(a1), rec.ref(a2))
        assertEquals(1, rec.uid(a1))
        assertEquals(1, rec.uid(a2))
        assertEquals(2, rec.uid("v"))
        assertEquals(1, rec.uid(a1))
        // 이 스레드가 사건의 스레드 번호로 처음 등록되면 공용 객체 번호를 이어 받는다.
        val e = rec.point(T0)
        assertEquals(5, e.thread)
        assertEquals(e.thread, rec.point(BASE).thread)
        val job = Job()
        val j = rec.point(QUERY, job = job)
        assertEquals(rec.ref(job), j.job)
        assertNull(j.jobClass)
        assertNull(j.uContJob)
        assertTrue(rec.problems().isEmpty())
    }

    @Test fun r03MarkBindAndSeal() {
        val rec = recorder()
        val m = rec.mark(PULL)
        rec.point(T0)
        val before = rec.prefix()
        assertNull(before.events[0].data)
        rec.bind(m, Ref(7))
        assertEquals(before.events[0].copy(data = Ref(7)), rec.prefix().events[0])
        assertNull(before.events[0].data)
        rec.bind(m, Ref(8))
        assertEquals(Ref(7), rec.prefix().events[0].data)
        val m2 = rec.mark(ISSUER)
        rec.bind(S64cMiRecorder.Mark(m2.index, PULL), Ref(9))
        // 같은 자리·같은 Kind라도 다른 기록기가 발급한 핸들로는 결속하지 못한다.
        val foreign = recorder()
        foreign.point(T0)
        foreign.point(T0)
        val fm = foreign.mark(ISSUER)
        assertEquals(m2.index, fm.index)
        rec.bind(fm, Ref(11))
        assertNull(rec.prefix().events[2].data)
        assertNotNull(rec.pointOnce("k", REVISED))
        assertNull(rec.pointOnce("k", REVISED))
        assertEquals(4, rec.prefix().events.size)
        val sealed = rec.seal()
        assertEquals(4, sealed.events.size)
        rec.bind(m2, Ref(10))
        rec.point(T0)
        assertEquals(4, rec.seal().events.size)
        assertNull(rec.seal().events[2].data)
        assertEquals(listOf("RECORD/rebind:PULL", "RECORD/mark", "RECORD/mark", "RECORD/unbound:ISSUER",
            "RECORD/afterSeal:ISSUER", "RECORD/afterSeal:T0"), rec.problems())
        assertEquals("RECORD/rebind:PULL", rec.verdict().code)
    }

    @Test fun r03CopiesStayFrozen() {
        // 호출자가 넘긴 컬렉션을 나중에 바꿔도 기록·반환한 사실은 바뀌지 않는다.
        val rec = recorder()
        val received = mutableMapOf("G1" to 1L)
        val returned = rec.point(GENERAL_BASE, GeneralBase(10, received))
        val topics = linkedSetOf("G1", "G2", "K")
        val m = rec.mark(PENDING)
        rec.bind(m, Pending(Sample(I1).order.copy(topics = topics), 39))
        received["G1"] = 2L
        topics += "X"
        val events = rec.prefix().events
        assertEquals(mapOf("G1" to 1L), (returned.data as GeneralBase).received)
        assertEquals(mapOf("G1" to 1L), (events[0].data as GeneralBase).received)
        assertEquals(setOf("G1", "G2", "K"), (events[1].data as Pending).order.topics)
        assertThrows(UnsupportedOperationException::class.java) {
            @Suppress("UNCHECKED_CAST")
            ((events[0].data as GeneralBase).received as MutableMap<String, Long>)["G1"] = 3L
        }
        assertThrows(UnsupportedOperationException::class.java) {
            @Suppress("UNCHECKED_CAST")
            (events as MutableList<Event>).clear()
        }
        // Header도 시작 시 고정하고, 종료 Header는 run·general·k를 바꾸지 못한다.
        val general = linkedSetOf("G1", "G2")
        val start = header.copy(general = general)
        val fixed = recorder(h = start)
        general += "G3"
        assertEquals(setOf("G1", "G2"), fixed.header.general)
        originalFinalHeader(recorder(), start)
        for (bad in listOf(header.copy(run = header.run + 1),
            header.copy(general = header.general + "G3"), header.copy(k = "X"))) {
            val guarded = recorder()
            assertEquals(header, guarded.seal(bad).header)
            assertEquals(listOf("RECORD/finalHeader"), guarded.problems())
        }
        val finalPins = linkedSetOf<Pin>()
        val accepted = header.copy(audit2_3 = "MISSING", pins = finalPins)
        val sealed = fixed.seal(accepted)
        finalPins += Pin.LOAD_SHA
        assertEquals("MISSING", sealed.header.audit2_3)
        assertTrue(sealed.header.pins.isEmpty())
        assertTrue(fixed.problems().isEmpty())
        assertTrue(rec.problems().isEmpty())
    }

    @Test fun r04TimeoutOwner() {
        val rec = recorder()
        runBlocking {
            val parent = checkNotNull(coroutineContext[Job])
            val e = withTimeout(60_000) { rec.point(TIMEOUT, job = coroutineContext[Job]) }
            assertEquals(S64cMiRecorder.TIMEOUT, e.jobClass)
            assertEquals(rec.ref(parent), e.uContJob)
            assertNotEquals(e.job, e.uContJob)
        }
        assertTrue(rec.problems().isEmpty())
    }

    @Test fun r05PrefixPreflight() {
        for (site in Site.entries) {
            val v = replayed(Sample(site), until = SEND).preflight()
            // 접두에 SEND가 없으면 판독기는 접두의 마지막 사건(=SEND 앞 사건 수)에서 멈춘다.
            val last = S64cMiRig.index(Sample(site).sample(), SEND)
            assertEquals("$site", Verdict(Status.UNVERIFIED, "SEND", "SEND/notTried", last, 0, Send.NOT_TRIED, null), v)
            assertTrue("$site", v.notTried())
        }
        val damaged = replayed(Sample(I2), until = SEND) {
            if (it.kind == ACCESS) (it.data as Delivery).copy(revision = 10) else it.data
        }.preflight()
        assertEquals("QUEUE/revision", damaged.code)
        assertEquals(Send.NOT_TRIED, damaged.send)
        val noisy = replayed(Sample(I1), until = SEND)
        noisy.problem("WIRE/test")
        assertEquals("WIRE/test", noisy.preflight().code)
        assertEquals("RECORD", noisy.preflight().duty)
        // 송신 전 판독은 미결속 자리와 봉인도 막는다(최종 판정 전 기록 문제가 아니어도).
        val unbound = replayed(Sample(I1), until = SEND)
        unbound.mark(RETIRE)
        assertTrue(unbound.problems().isEmpty())
        assertEquals("RECORD/unbound:RETIRE", unbound.preflight().code)
        val sealed = replayed(Sample(I1), until = SEND)
        sealed.seal()
        assertTrue(sealed.problems().isEmpty())
        assertEquals("RECORD/sealed", sealed.preflight().code)
        assertFalse(sealed.preflight().notTried())
    }

    @Test fun r09FullReplayReadsLikeSample() {
        for ((site, n) in listOf(I1 to 1, I2 to 0, I2 to 1, I2 to 3, I3 to 1)) {
            val s = Sample(site, n)
            val expected = s.sample().read()
            assertEquals("$site/$n", Status.PASS, expected.status)
            val rec = replayed(Sample(site, n))
            assertEquals("$site/$n", expected, rec.verdict())
            assertTrue("$site/$n", rec.problems().isEmpty())
        }
        val noBase = replayed(Sample(I3)) { if (it.kind == GENERAL_BASE) GeneralBase(10, mapOf("G1" to 0L, "G2" to 0L)) else it.data }
        assertEquals("SETTLE/generalBase", noBase.verdict().code)
    }
    private fun originalFinalHeader(fixed: S64cMiRecorder, start: Header) {
        fixed.seal(start.copy(k = "X"))
        assertEquals("K", fixed.header.k)
        assertEquals(listOf("RECORD/finalHeader"), fixed.problems())
    }

    private fun base(s: Sample) = Base(s.before, 8, 6, 11, 64, s.view, mapOf("G1" to 3L, "G2" to 4L))

    @Test fun r06OriginalQueryAndBody() {
        val rec = recorder(I2, Sample(I2).header)
        val query = Any()
        val duplicate = Any()
        val pac = Any()
        val owner = Job()
        val io = Job()
        fun start(subject: Any, coordinator: Any = pac, job: Job = owner, order: Long = 4L) =
            S64cMiAudit.Start(subject, coordinator, order, 7L, "CALLER", "FORCE_PREMIUM", false, job)
        val o = start(query)
        assertTrue(o.paired(start(duplicate)))
        assertFalse(o.paired(start(query)))
        assertFalse(o.paired(start(duplicate, Any())))
        assertFalse(o.paired(start(duplicate, job = Job())))
        assertFalse(o.paired(start(duplicate, order = 5L)))

        val fetch = Any()
        val allocated = Any()
        val exchange = SendRecorder.Exchange(1L, "/api/entitlements", emptyMap(), "api")
        val gate = Any()
        val tag = Fence(11, 7)
        val join = S64cMiAudit.Join(o, fetch, io, allocated, exchange, gate, tag)
        fun link(q: Any = query, f: Any = fetch, j: Job = io, a: Any = allocated, e: Any = exchange,
            g: Any = gate, fence: Fence = tag) = join.link(rec, q, f, j, a, e, g, fence)
        val marks = listOf(rec.mark(FETCH, owner), rec.mark(IO, io), rec.mark(EXCHANGE))
        val before = rec.prefix()
        val fact = checkNotNull(link())
        assertEquals(rec.ref(query), fact.query)
        assertNotEquals(rec.ref(duplicate), fact.query)
        assertNull(link(q = duplicate))
        assertNull(link(f = Any()))
        assertNull(link(j = Job()))
        assertNull(link(a = Any()))
        assertNull(link(e = Any()))
        assertNull(link(g = Any()))
        assertNull(link(fence = tag.copy(g = 6)))
        marks.forEach { rec.bind(it, fact) }
        assertEquals(before.events.map { it.copy(data = fact) }, rec.prefix().events)
        val seen = mutableListOf<Long?>()
        val undo = exchange.observeMiBodyEnd {
            seen += it.bodyEnd
            rec.point(BODY_END, fact, io)
        }
        assertThrows(IllegalStateException::class.java) { exchange.observeMiBodyEnd {} }
        exchange.endBody(8)
        exchange.endBody(9)
        undo()
        assertThrows(IllegalStateException::class.java) { exchange.observeMiBodyEnd {} }
        assertEquals(listOf(8L), seen)
        assertEquals(fact, rec.prefix().events.single { it.kind == BODY_END }.data)
        val late = SendRecorder.Exchange(1L, "/", emptyMap(), "api")
        late.endBody(10)
        assertThrows(IllegalStateException::class.java) { late.observeMiBodyEnd {} }
        assertTrue(rec.problems().isEmpty())
    }

    /** 기존 정상열에서 VIEW 직전에 원 hook의 실제 사실을 넣는다. 이 지점 뒤에는 seq를 참조하는 탭이 없다. */
    private fun withEffect(k: Kind, fact: Effect): Verdict {
        val s = Sample(I3)
        val e = s.sample()
        val rec = recorder(I3, s.header)
        val jobs = S64cMiRig.jobs(e)
        S64cMiRig.seat(rec, jobs)
        val index = S64cMiRig.index(e, VIEW)
        S64cMiRig.replay(rec, e, jobs, until = index)
        rec.point(k, fact)
        S64cMiRig.replay(rec, e, jobs, from = index)
        return rec.verdict()
    }

    @Test fun r07EffectsAndAttribution() {
        val s = Sample(I3)
        val rec = recorder(I3, s.header)
        val audit = S64cMiAudit(rec)
        val grant = TopicGrantToken(200)
        repeat(s.old.grant - 1) { rec.grant(TopicGrantToken(it.toLong())) }
        val marker = KrxSendMarker(null, 5)
        S64cMiRig.seat(rec, mapOf(s.cmd.marker to marker))
        audit.original(s.r, grant)
        val ledger = TopicRejectionLedger { 13L }
        val a = audit.reserveEnter(2, grant, null)
        audit.reserveThrow(a, IllegalArgumentException())
        val b = audit.reserveEnter(3, grant, marker)
        val reservation = ledger.reserve(grant, emptyList(), marker)
        audit.reserveReturn(b, reservation)
        audit.processing(reservation, Job())
        audit.abandoning(reservation)
        val old = Effect(s.old.grant, s.cmd.marker, null, null)
        for (k in listOf(HANDOVER, APPLY_ACK, COMMAND_FINISHED, ON_ACK)) audit.privateEffect(k, old)
        val effects = rec.prefix().events
        assertEquals(listOf(RESERVE2, RESERVE_THROW, RESERVE3, RESERVED, PROCESS, ABANDON, HANDOVER,
            APPLY_ACK, COMMAND_FINISHED, ON_ACK), effects.map { it.kind })
        assertSame(reservation, b.result)
        assertEquals(Effect(s.old.grant, s.cmd.marker, 13, rec.ref(reservation)), effects[3].data)
        for (e in effects) {
            val verdict = withEffect(e.kind, e.data as Effect)
            assertEquals(Status.FAIL, verdict.status)
            assertEquals("EFFECT/" + e.kind.name, verdict.code)
        }
        val owner = Job()
        owner.complete()
        // 표본 cmd.owner(38)는 원 command owner의 번호다. 지금까지 36(reservation)·37(processing Job)이 쓰였으므로 38을
        // 다른 객체로 먼저 채워 새 owner가 원 owner와 같은 번호를 받지 않게 한다. 번호 배정이 바뀌면 여기서 먼저 실패한다.
        assertEquals("표본 cmd.owner 번호는 새 owner가 아니다", s.cmd.owner, rec.ref(Any()))
        val cmd = Command(15, 71, 72, 91, 73, 74, rec.ref(owner))
        val path = S64cMiAudit.AckPath(cmd, s.order.copy(wire = Wire(101, 102, 103), id = "N"), s.fresh, 92)
        assertThrows(IllegalStateException::class.java) {
            audit.newFirst(path.copy(ack = 42), s.capture, owner)
        }
        audit.newFirst(path, s.capture, owner)
        val fresh = Effect(s.fresh.grant, cmd.marker, null, null)
        val legal = listOf(APPLY_ACK, ON_ACK, COMMAND_FINISHED)
        for (k in legal) audit.privateEffect(k, fresh, path)
        assertEquals(legal, audit.normalEffects().map { it.first })
        assertEquals(effects, rec.prefix().events)
        audit.privateEffect(HANDOVER, fresh, path)
        audit.privateEffect(ON_ACK, fresh, path.copy(ack = 42))
        assertEquals(listOf(HANDOVER, ON_ACK), rec.prefix().events.drop(effects.size).map { it.kind })
        for (kind in listOf(HANDOVER, ON_ACK, RESERVE3)) {
            val v = withEffect(kind, fresh)
            assertEquals(Status.UNVERIFIED, v.status)
            assertEquals("AUDIT/attribution", v.code)
        }
        assertTrue(rec.problems().isEmpty())
    }

    @Test fun r07IssuerDelegatesOnceAndPreservesFailure() {
        val rec = recorder()
        val audit = S64cMiAudit(rec)
        val m = S64cI2Measures("R07", { 0L }, SendRecorder { 0L })
        val undo = audit.attach(m)
        val grant = TopicGrantToken(9)
        val marker = KrxSendMarker(null, 3)
        val failure = IllegalArgumentException()
        val ledger = TopicRejectionLedger { 9L }
        val reservation = ledger.reserve(grant, emptyList(), marker)
        val calls = mutableListOf<String>()
        val real = object : TopicGrantIssuer {
            override val accessRevisions = kotlinx.coroutines.flow.MutableStateFlow(0L)
            override suspend fun topicGrantResult(): Nothing = error("unused")
            override fun reserveRejection(grant: TopicGrantToken,
                reasons: Collection<TopicRejectionReason>): TopicRejectionReservation {
                calls += "two"
                throw failure
            }
            override fun reserveRejection(grant: TopicGrantToken, reasons: Collection<TopicRejectionReason>,
                marker: KrxSendMarker?): TopicRejectionReservation {
                calls += "three"
                return reservation
            }
            override fun abandonRejection(reservation: TopicRejectionReservation) { calls += "abandon" }
            override suspend fun onTopicRejected(reservation: TopicRejectionReservation) { calls += "process" }
        }
        val issuer = m.hooks().issuer(real)
        assertSame(failure, assertThrows(IllegalArgumentException::class.java) {
            issuer.reserveRejection(grant, emptyList())
        })
        val result = issuer.reserveRejection(grant, emptyList(), marker)
        assertSame(reservation, result)
        runBlocking(S64cCurrentCoroutine()) { issuer.onTopicRejected(result) }
        issuer.abandonRejection(result)
        assertEquals(listOf("two", "three", "process", "abandon"), calls)
        assertSame(result, m.reservations.single().reservation)
        assertSame(result, m.processed.single())
        assertSame(result, m.abandoned.single())
        assertEquals(listOf(RESERVE2, RESERVE_THROW, RESERVE3, RESERVED, PROCESS, ABANDON),
            rec.prefix().events.map { it.kind })
        assertTrue(rec.problems().isEmpty())
        audit.beginCleanup()
        undo()
    }

    @Test fun r08IndependentInventoryAndCompletion() {
        val s = Sample(I1)
        val rec = recorder()
        val audit = S64cMiAudit(rec)
        val m = S64cI2Measures("R08", { 0L }, SendRecorder { 0L })
        val restore = audit.attach(m)
        assertThrows(IllegalStateException::class.java) { m.observeMi(audit) }
        audit.begin(base(s))
        val job = Job()
        m.trace.retain(job)
        val a = audit.opened("QUERY", Any(), job)
        val b = audit.opened("PROBE", job, job)
        assertEquals(a.job, b.job)
        assertTrue(rec.prefix().events.none { it.kind == COMPLETED })
        job.complete()
        assertEquals(listOf(a, b), rec.prefix().events.filter { it.kind == COMPLETED }.map { it.data })
        assertTrue(rec.problems().isEmpty())
        audit.completed(a, job)
        assertEquals(listOf("AUDIT/completion"), rec.problems())
        assertThrows(IllegalStateException::class.java) { audit.driverCounts(mapOf(ON_ACK to 0)) }
        audit.driverCounts(mapOf(RETIRE to 2))
        val counts = audit.finish(s.settled)
        assertEquals(2, counts.counts[RETIRE])
        assertTrue(rec.prefix().events.none { it.kind == RETIRE })
        assertFalse(ON_ACK in counts.counts)
        assertEquals(2, counts.counts[COMPLETED])
        assertEquals(1, counts.resources["QUERY"])
        assertEquals(1, counts.resources["PROBE"])
        assertEquals(listOf(SETTLED, AUDIT_END), rec.prefix().events.takeLast(2).map { it.kind })
        audit.beginCleanup()
        restore()

        // E의 coverage 대조도 실행 대상에 넣는다. 누락된 선택 사건·허위 0·계수 결측을 각각 구별한다.
        val clean = Sample(I2).sample()
        for (mode in 0..2) {
            val r = recorder(I2, clean.header)
            val jobs = S64cMiRig.jobs(clean)
            S64cMiRig.seat(r, jobs)
            for (event in clean.events) {
                if (mode == 0 && event.kind == DRIVER_SEEN) continue
                val data = if (mode == 0 && event.kind in setOf(TAB_RETURN, FOCUS)) {
                    val tab = event.data as Tab
                    tab.copy(releasedBy = checkNotNull(tab.releasedBy) - 1)
                } else if (event.kind == AUDIT_END) {
                    val value = event.data as Audit
                    when (mode) {
                        1 -> value.copy(counts = value.counts + (DRIVER_SEEN to 0))
                        2 -> value.copy(counts = value.counts - HANDOVER)
                        else -> value
                    }
                } else event.data
                r.point(event.kind, data, event.job?.let { jobs.getValue(it) }, event.gateAtSend)
            }
            assertEquals("AUDIT/coverage", r.verdict().code)
        }
    }

    @Test fun r10ThreeSitesThroughCommandAndMarks() {
        for (site in Site.entries) for (damaged in listOf(false, true)) {
            val s = Sample(site)
            val original = s.sample()
            val rec = recorder(site, s.header)
            val audit = S64cMiAudit(rec)
            val jobs = S64cMiRig.jobs(original)
            val owner = jobs.getValue(s.cmd.owner)
            S64cMiRig.seat(rec, jobs)
            val expected = original.copy(events = original.events.map { e ->
                if (!damaged) e else when {
                    site == I1 && e.kind == ADMISSION -> e.copy(data = s.admission.copy(value = 999))
                    site == I2 && e.kind == SIGNAL -> e.copy(data = s.gate.copy(released = true))
                    site == I3 && e.kind == SERVER_TERM -> e.copy(data = Terminal(999, "onFailure", "EOF"))
                    else -> e
                }
            })
            val marks = mutableListOf<Pair<S64cMiRecorder.Mark, Fact>>()
            for (e in expected.events) {
                val job = e.job?.let { jobs.getValue(it) }
                when (e.kind) {
                    JOB_WATCH -> audit.watchCommand(s.cmd, owner)
                    JOB_DONE -> owner.cancel()
                    JOB_STATE -> audit.commandState(owner)
                    BASE -> audit.begin(e.data as Base)
                    VIEW -> audit.view(e.data as View)
                    FETCH, IO, EXCHANGE -> marks += rec.mark(e.kind, job) to checkNotNull(e.data)
                    BODY_READ_ENTER, RETIRE -> {
                        marks.forEach { (mark, value) -> rec.bind(mark, value) }
                        marks.clear()
                        rec.point(e.kind, e.data, job)
                    }
                    else -> rec.point(e.kind, e.data, job, e.gateAtSend)
                }
            }
            assertTrue(rec.problems().isEmpty())
            val v = rec.verdict()
            assertEquals(expected.read(), v)
            if (!damaged) assertEquals(Status.PASS, v.status)
            else assertEquals(when (site) {
                I1 -> "I1/admission"
                I2 -> "HOLD/alive"
                I3 -> "I3/terminal"
            }, v.code)
        }
    }

    @Test fun r10SocketCallbackBeforeReturnAndDecodedIdentity() {
        val rec = recorder()
        val wire = S64cI2Wire({ 0L })
        val sockets = S64cMiSockets(rec, wire)
        val client = S64cMiRig.Socket()
        val server = S64cMiRig.Socket()
        val response = okhttp3.Response.Builder().request(client.request())
            .protocol(okhttp3.Protocol.HTTP_1_1).code(101).message("").build()
        val peer = sockets.serverListener()
        peer.onOpen(server, response)
        lateinit var callback: okhttp3.WebSocketListener
        val factory = sockets.factory(object : okhttp3.WebSocket.Factory {
            override fun newWebSocket(request: okhttp3.Request, listener: okhttp3.WebSocketListener): okhttp3.WebSocket {
                callback = listener
                listener.onOpen(client, response)
                return client
            }
        })
        val json = kotlinx.serialization.json.Json { ignoreUnknownKeys = true }
        val decoder = TopicFrameDecoder(json)
        var opened: okhttp3.WebSocket? = null
        var decoded: DecodedTopicFrame? = null
        val x = factory.newWebSocket(client.request(), object : okhttp3.WebSocketListener() {
            override fun onOpen(webSocket: okhttp3.WebSocket, response: okhttp3.Response) { opened = webSocket }
            override fun onMessage(webSocket: okhttp3.WebSocket, text: String) {
                assertSame(opened, webSocket)
                decoded = sockets.decode(decoder, text)
            }
        })
        assertSame(opened, x)
        val owner = Job()
        fun send(id: String): S64cI2Wire.Pending {
            val r = TopicSubscribeRequest("subscribe", id, null, listOf("K", "G1", "G2"))
            val payload = sockets.encode(r, owner) { json.encodeToString(TopicSubscribeRequest.serializer(), it) }
            assertTrue(x.send(payload))
            peer.onMessage(server, client.sent.last())
            return wire.all().single { it.request.requestId == id }
        }
        val first = send("F")
        val w = sockets.bindOriginal(first)
        assertEquals(Wire(rec.ref(x), rec.ref(client), rec.ref(server)), w)
        assertEquals(listOf(CALLBACK, FACTORY), rec.prefix().events.map { it.kind })
        assertTrue(rec.prefix().events.all { it.data == w })
        sockets.answerAuto(first, false)
        callback.onMessage(client, checkNotNull(first.payload))
        assertSame(decoded, sockets.firstAck(first).second)
        sockets.expectTarget("R")
        val s = Sample(I1)
        val target = send("R")
        val r = s.r.copy(order = s.order.copy(wire = w), cmd = s.cmd.copy(owner = rec.ref(owner)))
        sockets.bindTarget(target, r)
        assertNull(sockets.answerAuto(target, false))
        // 합성 listener 입력만 사용한다. 제품 deliver나 실물 서버는 없다.
        val ack = """{"type":"subscription_ack","request_id":"R","operation":"subscribe","accepted_topics":[{"topic":"G1"},{"topic":"G2"}],"rejected_topics":[{"topic":"K","error":"different"}],"removed_topics":[],"active_subscriptions":[{"topic":"K","lease_id":"changed"}]}"""
        callback.onMessage(client, ack)
        val events = rec.prefix().events
        val frame = events.single { it.kind == DECODE }.data as Frame
        val actual = decoded as DecodedTopicFrame.Acknowledgement
        assertEquals(rec.ref(actual), frame.frame)
        assertEquals(rec.ref(actual.value), frame.value)
        assertEquals("different", frame.ack.rejected["K"])
        assertEquals("changed", frame.ack.leases["K"])
        assertEquals(frame.text, events.single { it.kind == RECEIVE }.data)
        assertEquals(frame.text, events.single { it.kind == LISTENER_DONE }.data)
        assertEquals(listOf(ENCODE, CLIENT_SEND, PENDING, DETACH, RECEIVE, DECODE, LISTENER_DONE),
            events.drop(2).map { it.kind })
        assertTrue(rec.problems().isEmpty())
        server.result = { false }
        peer.onMessage(server, "ping")
        sockets.auditOtherSends()
        assertEquals(1, rec.prefix().events.count { it.kind == WIRE_ERROR })
    }
}
