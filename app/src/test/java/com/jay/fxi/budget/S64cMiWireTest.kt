package com.jay.fxi.budget

import com.jay.fxi.budget.S64cMiEvidence.*
import com.jay.fxi.budget.S64cMiEvidence.Kind.*
import com.jay.fxi.budget.S64cMiEvidence.Site.*
import com.jay.fxi.budget.S64cMiEvidenceTest.Sample
import com.jay.fxi.data.remote.TopicCatalogue
import com.jay.fxi.data.remote.dto.SubscriptionAck
import com.jay.fxi.data.remote.dto.SubscriptionAckTopic
import com.jay.fxi.data.remote.dto.TopicSubscribeRequest
import org.junit.Assert.*
import org.junit.Test

/** F2a Wire 합성 시험(W01–W10). 단발 송신과 자동 응답 소유권만 본다. */
class S64cMiWireTest {
    private class Fx(site: Site = I1, validate: (SubscriptionAck) -> Unit = {}) {
        val s = Sample(site)
        val e = s.sample()
        var tick = 0L
        /** 서버 응답 시계([S64cI2Wire]의 now)와 기록기 시계를 각각 실패시킨다. */
        var nowFail = false
        var clockFail = false
        /** 기록기 시계가 돌려줄 다음 시각을 받는다. */
        var clockProbe: (Long) -> Unit = {}
        val wire = S64cI2Wire({ if (nowFail) throw IllegalStateException("now"); ++tick }, validateAck = validate)
        val socket = S64cMiRig.Socket()
        val first = add("F")
        val renewal = add("R")
        val rec = S64cMiRecorder(site, s.header, 0L, run {
            var t = 0L
            {
                clockProbe(t + 1_000L)
                if (clockFail) throw IllegalStateException("clock")
                t += 1_000L
                t
            }
        })
        val jobs = S64cMiRig.jobs(e)
        val port = wire.enableMi(rec)

        fun add(id: String, type: String = "subscribe", topics: List<String> = listOf("G1", "G2", "K")) =
            S64cI2Wire.Pending(socket, TopicSubscribeRequest(type, id, null, topics), 0L).also { wire.requests += it }

        /**
         * 앉힌 번호로 표본 접두를 기록하고, 표본의 DETACH 자리에서 실제 [S64cI2Wire.MiPort.detach]를 부른다.
         * FIRST의 K 임대는 이 Wire의 FIRST 응답이 실제로 설치한 값([firstLease])으로 둔다.
         */
        fun prefix(firstLease: String = "F-K", edit: (Event) -> Fact? = { it.data }): S64cI2Wire.MiPort.Single {
            S64cMiRig.seat(rec, jobs + mapOf(s.wire.server to socket, s.p.pending to renewal))
            val detachAt = S64cMiRig.index(e, DETACH)
            val replace: (Event) -> Fact? = { ev ->
                if (ev.kind == FIRST) (ev.data as First).copy(lease = firstLease) else edit(ev)
            }
            S64cMiRig.replay(rec, e, jobs, 0, detachAt, replace)
            val single = port.detach(renewal, s.order)
            S64cMiRig.replay(rec, e, jobs, detachAt + 1, S64cMiRig.index(e, SEND), replace)
            return single
        }

        /** 원 FIRST가 K 임대를 실제 장부에 올린다. */
        fun firstApproved() { assertNotNull(port.answerAuto(first, false)) }

        @Suppress("UNCHECKED_CAST")
        fun ledger(): Map<String, SubscriptionAckTopic> =
            (S64cAssembly.field(wire, "actives") as java.util.IdentityHashMap<Any, LinkedHashMap<String, SubscriptionAckTopic>>)[socket]
                .orEmpty().toMap()
    }

    @Test fun w01ApprovalUnchangedWithoutMi() {
        val wire = S64cI2Wire({ 7L })
        val socket = S64cMiRig.Socket()
        val p = S64cI2Wire.Pending(socket, TopicSubscribeRequest("subscribe", "A", null, listOf("fx:usd")), 0L)
        wire.requests += p
        assertEquals(7L, wire.answer(p, false))
        assertEquals(1, socket.sent.size)
        assertTrue(socket.sent[0].startsWith("""{"type":"subscription_ack","""))
        assertTrue(socket.sent[0].contains("A-fx:usd"))
        assertFalse(p.refused)
        assertEquals(7L, p.answered)
    }

    @Test fun w02RefusalAndRepeatUnchangedWithoutMi() {
        val wire = S64cI2Wire({ 3L })
        val socket = S64cMiRig.Socket()
        val p = S64cI2Wire.Pending(socket,
            TopicSubscribeRequest("subscribe", "B", null, listOf("fx:usd", TopicCatalogue.KRX_FUTURES)), 0L)
        wire.requests += p
        wire.answer(p, true)
        assertTrue(p.refused)
        assertTrue(socket.sent[0].contains("krx_entitlement_required"))
        wire.repeat(p)
        assertEquals(listOf(socket.sent[0], socket.sent[0]), socket.sent)
        assertThrows(IllegalStateException::class.java) { wire.answer(p, true) }
    }

    @Test fun w03FirstClaimWins() {
        val fx = Fx()
        assertEquals(S64cI2Wire.Owner.AVAILABLE, fx.port.owner(fx.renewal))
        assertTrue(fx.port.claim(fx.renewal))
        assertFalse(fx.port.claim(fx.renewal))
        assertNull(fx.port.answerAuto(fx.renewal, false))
        val failure = assertThrows(IllegalStateException::class.java) { fx.wire.answer(fx.renewal, false) }
        assertEquals("precondition(MI):answer-not-available/AUTO_CLAIMED", failure.message)
        assertTrue(fx.socket.sent.isEmpty())
        assertThrows(IllegalStateException::class.java) { fx.port.detach(fx.renewal, fx.s.order) }
        assertThrows(IllegalStateException::class.java) { fx.wire.enableMi(fx.rec) }
        // 자동 응답이 소유권을 먼저 잡은 뒤 외부 호출(검증기) 안에서 분리를 시도하면 거부된다.
        var hook: () -> Unit = {}
        val busy = Fx(validate = { if (it.requestId == "R") hook() })
        var inside: Throwable? = null
        hook = { inside = runCatching { busy.port.detach(busy.renewal, busy.s.order) }.exceptionOrNull() }
        assertNotNull(busy.port.answerAuto(busy.renewal, false))
        assertEquals("precondition(MI):not-available/AUTO_CLAIMED", inside?.message)
        assertEquals(S64cI2Wire.Owner.AUTO_FINISHED, busy.port.owner(busy.renewal))
        assertTrue(busy.rec.prefix().events.none { it.kind == DETACH })
        assertEquals(1, busy.socket.sent.size)
    }

    @Test fun w04DetachedGetsNoStaleAnswer() {
        val fx = Fx()
        fx.firstApproved()
        val inactiveFx = Fx()
        val inactive = inactiveFx.wire.MiPort(inactiveFx.rec)
        val expected = inactiveFx.s.order.copy(
            wire = inactiveFx.s.order.wire.copy(server = inactiveFx.rec.ref(inactiveFx.socket))
        )
        assertEquals("precondition(MI):inactive-port",
            assertThrows(IllegalStateException::class.java) {
                inactive.detach(inactiveFx.renewal, expected)
            }.message)
        assertEquals(S64cI2Wire.Owner.AVAILABLE, inactiveFx.port.owner(inactiveFx.renewal))
        assertTrue(inactiveFx.rec.prefix().events.none { it.kind == DETACH })
        val mismatch = fx.s.order.copy(id = "X")
        assertThrows(IllegalStateException::class.java) { fx.port.detach(fx.renewal, mismatch) }
        assertEquals(S64cI2Wire.Owner.AVAILABLE, fx.port.owner(fx.renewal))
        assertTrue(fx.rec.prefix().events.none { it.kind == DETACH })
        // DETACH는 소유권 전이 뒤에 기록한다: DETACH 시각을 읽는 시계 호출에서 이미 MI_DETACHED다.
        val ownerAt = mutableMapOf<Long, S64cI2Wire.Owner>()
        fx.clockProbe = { ns -> ownerAt[ns] = fx.port.owner(fx.renewal) }
        val single = fx.prefix()
        fx.clockProbe = {}
        assertEquals(S64cI2Wire.Owner.MI_DETACHED, fx.port.owner(fx.renewal))
        val detached = fx.rec.prefix().events.single { it.kind == DETACH }
        assertEquals(fx.s.p, detached.data)
        assertEquals(S64cI2Wire.Owner.MI_DETACHED, ownerAt[detached.ns])
        val sent = fx.socket.sent.size
        assertNull(fx.port.answerAuto(fx.renewal, true))
        val failure = assertThrows(IllegalStateException::class.java) { fx.wire.answer(fx.renewal, true) }
        assertEquals("precondition(MI):answer-not-available/MI_DETACHED", failure.message)
        assertEquals(sent, fx.socket.sent.size)
        assertNull(fx.renewal.answered)
        assertTrue(fx.port.remaining().none { it === fx.renewal })
        // 분리한 원 참조는 전체 요청 목록에 그대로 남는다.
        assertTrue(fx.wire.all().any { it === fx.renewal })
        assertThrows(IllegalStateException::class.java) { fx.port.detach(fx.renewal, fx.s.order) }
        assertEquals(Send.NOT_TRIED, single.state)
        // 같은 요청 id가 둘 등록돼 있으면 분리하지 않고 아무것도 바꾸지 않는다.
        val dup = Fx()
        dup.add("R")
        val d = assertThrows(IllegalStateException::class.java) { dup.port.detach(dup.renewal, dup.s.order) }
        assertEquals("precondition(MI):duplicate-request-id", d.message)
        assertEquals(S64cI2Wire.Owner.AVAILABLE, dup.port.owner(dup.renewal))
        assertTrue(dup.rec.prefix().events.none { it.kind == DETACH })
    }

    @Test fun w05PreparedAckKeepsFirstKLease() {
        var calls = 0
        val fx = Fx(validate = { calls++ })
        fx.firstApproved()
        val k = fx.ledger().getValue("K")
        val ledgerBefore = fx.ledger()
        val single = fx.prefix()
        val before = calls
        val ack = single.prepare()
        // 준비는 검증기를 한 번 부르고, 실제 장부와 원 Pending을 바꾸지 않는다.
        assertEquals(before + 1, calls)
        assertEquals(ledgerBefore, fx.ledger())
        assertNull(fx.renewal.answered)
        assertFalse(fx.renewal.refused)
        assertNull(fx.renewal.payload)
        assertEquals(fx.s.p, ack.pending)
        assertEquals(setOf("G1", "G2"), ack.accepted)
        assertEquals(mapOf("K" to "krx_entitlement_required"), ack.rejected)
        assertEquals(mapOf("K" to "F-K", "G1" to "R-G1", "G2" to "R-G2"), ack.leases)
        assertThrows(IllegalStateException::class.java) { single.prepare() }
        assertEquals(Send.TRUE, single.sendOnce(Long.MAX_VALUE, { null }, { true }))
        assertSame(k, fx.ledger().getValue("K"))
        assertEquals("R-G1", fx.ledger().getValue("G1").leaseId)
        assertEquals(S64cMiRecorder.digest(fx.socket.sent.last()), ack.digest)
        assertTrue(fx.socket.sent.last().startsWith("""{"type":"subscription_ack","""))
        val sentAck = kotlinx.serialization.json.Json { ignoreUnknownKeys = true }
            .decodeFromString(SubscriptionAck.serializer(), fx.socket.sent.last())
        val general = listOf(
            SubscriptionAckTopic("G1", "R-G1", 660L),
            SubscriptionAckTopic("G2", "R-G2", 660L)
        )
        assertTrue(sentAck.removedTopics.isEmpty())
        assertEquals(general, sentAck.acceptedTopics)
        assertEquals(general.size + 1, sentAck.activeSubscriptions.size)
        assertEquals((general + k).associateBy { it.topic }, sentAck.activeSubscriptions.associateBy { it.topic })
        assertEquals("R-G2", fx.ledger().getValue("G2").leaseId)
        assertTrue(fx.rec.problems().isEmpty())
        // 원 FIRST가 설치한 K 임대와 장부의 K가 다르면 준비하지 않는다.
        val moved = Fx()
        moved.firstApproved()
        val other = moved.prefix(firstLease = "other")
        val failure = assertThrows(IllegalStateException::class.java) { other.prepare() }
        assertEquals("precondition(MI):first-k-lease", failure.message)
        assertEquals(listOf("WIRE/prepare:IllegalStateException"), moved.rec.problems())
        assertEquals(Send.NOT_TRIED, other.sendOnce(Long.MAX_VALUE, { null }, { true }))
        assertEquals("unprepared", other.stopReason)
        // 실제 장부의 K가 다른 응답으로 교체된 경우도 준비하지 않는다.
        val replaced = Fx()
        replaced.firstApproved()
        assertNotNull(replaced.port.answerAuto(replaced.add("Z", topics = listOf("K")), false))
        assertEquals("Z-K", replaced.ledger().getValue("K").leaseId)
        val z = replaced.prefix()
        assertEquals("precondition(MI):first-k-lease",
            assertThrows(IllegalStateException::class.java) { z.prepare() }.message)
        assertEquals(Send.NOT_TRIED, z.sendOnce(Long.MAX_VALUE, { null }, { true }))
    }

    @Test fun w06HaltsBeforeAnyCall() {
        run {
            val fx = Fx()
            fx.firstApproved()
            val single = fx.prefix()
            assertEquals(Send.NOT_TRIED, single.sendOnce(Long.MAX_VALUE, { null }, { true }))
            assertEquals("unprepared", single.stopReason)
        }
        fun halted(site: Site = I1, limit: Long = Long.MAX_VALUE, before: () -> Boolean = { true },
            gate: (Fx) -> Gate? = { null }, between: (Fx) -> Unit = {},
            edit: (Event) -> Fact? = { it.data }, otherSends: Int = 0): String? {
            val fx = Fx(site)
            fx.firstApproved()
            val single = fx.prefix(edit = edit)
            single.prepare()
            between(fx)
            val sent = fx.socket.sent.size
            assertEquals(Send.NOT_TRIED, single.sendOnce(limit, { gate(fx) }, before))
            assertEquals(sent + otherSends, fx.socket.sent.size)
            assertEquals(0, single.attempts)
            assertNull(fx.renewal.answered)
            assertTrue(fx.rec.prefix().events.none { it.kind == SEND })
            return single.stopReason
        }
        assertEquals("deadline", halted(limit = 0L))
        // 기록된 ACK 기한(PREPARE·ENCODE의 Renewal)도 호출자 기한과 별개로 강제한다.
        assertEquals("deadline", halted(edit = { (it.data as? Renewal)?.copy(ackByNs = 1L) ?: it.data }))
        assertEquals("site", halted(before = { false }))
        assertEquals("site", halted(before = { throw IllegalStateException("site") }))
        assertEquals("ledger", halted(between = { assertNotNull(it.port.answerAuto(it.add("O", topics = listOf("G1")), false)) }))
        // 판독기 접두 실패(PENDING 요청 id 불일치)도 호출 전에 멈춘다.
        assertEquals("prefix:JOIN/requestId", halted(edit = {
            if (it.kind == PENDING) (it.data as Pending).let { p -> p.copy(order = p.order.copy(id = "X")) } else it.data
        }))
        assertEquals("prefix:WIRE/test", halted(between = { it.rec.problem("WIRE/test") }))
        // 첫 접두 판독 뒤 최종 허가 전에 접두를 깨는 사건이 끼어들면(기록 문제 없음) 잠금 안 재판독이 막는다.
        assertEquals("prefix:TRACE/PENDING", halted(gate = { it.rec.point(PENDING, it.s.p); null }))
        assertEquals("prefix:RECORD/sendClockReentry", halted(between = { fx ->
            fx.clockProbe = {
                fx.clockProbe = {}
                fx.rec.point(PENDING, fx.s.p)
            }
        }))
        for (priorProblem in listOf(null, "WIRE/test")) {
            val expectedProblem = priorProblem ?: "RECORD/sendClockReentry"
            val fx = Fx()
            fx.firstApproved()
            val single = fx.prefix()
            single.prepare()
            val sent = fx.socket.sent.size
            var nested: Send? = null
            fx.clockProbe = {
                fx.clockProbe = {}
                nested = single.sendOnce(Long.MAX_VALUE, {
                    priorProblem?.let { fx.rec.problem(it) }
                    null
                }, { true })
            }
            assertEquals(Send.NOT_TRIED, single.sendOnce(Long.MAX_VALUE, { null }, { true }))
            assertEquals(Send.NOT_TRIED, nested)
            assertEquals(0, single.attempts)
            assertEquals("prefix:$expectedProblem", single.stopReason)
            assertEquals(listOf(expectedProblem), fx.rec.problems())
            assertEquals(sent, fx.socket.sent.size)
            assertTrue(fx.rec.prefix().events.none { it.kind == SEND })
        }
        assertEquals("ledger", halted(otherSends = 1, between = { fx ->
            fx.clockProbe = {
                fx.clockProbe = {}
                assertNotNull(fx.port.answerAuto(fx.add("O", topics = listOf("G1")), false))
            }
        }))
        // I2·I3는 BODY_READ_ENTER의 살아 있는 gate와 정확히 같은 gate에서만 보낸다.
        assertEquals("gate", halted(I2))
        assertEquals("gate", halted(I2, gate = { it.s.gate.copy(alive = false) }))
        assertEquals("gate", halted(I3, gate = { it.s.gate.copy(timedOut = true) }))
        for (kind in listOf(TIMEOUT, RELEASE, BODY_END)) {
            assertEquals("gate", halted(I2, gate = { fx ->
                val body = fx.rec.prefix().events.single { it.kind == BODY_READ_ENTER }
                fx.rec.point(kind, if (kind == TIMEOUT) null else body.data)
                fx.s.gate
            }))
        }
        for (kind in listOf(RELEASE, BODY_END)) {
            assertEquals("gate", halted(I2, gate = { fx ->
                val link = fx.rec.prefix().events.single { it.kind == BODY_READ_ENTER }.data as Link
                fx.rec.point(kind, link.copy(gate = link.gate + 1))
                fx.s.gate
            }))
        }
        // I3에서도 Link가 없는 선행 종료 사건을 종류별로 거부한다.
        for (kind in listOf(TIMEOUT, RELEASE, BODY_END)) {
            assertEquals("gate", halted(I3, gate = { fx ->
                fx.rec.point(kind)
                fx.s.gate
            }))
        }
        assertEquals("gate", halted(I2, gate = { it.s.gate.copy(released = true) }))
        assertEquals("gate", halted(I2, gate = { it.s.gate.copy(ref = it.s.gate.ref + 1) }))
        run {
            val fx = Fx(I2)
            fx.firstApproved()
            val single = fx.prefix()
            single.prepare()
            assertEquals(Send.TRUE, single.sendOnce(Long.MAX_VALUE, { fx.s.gate }, { true }))
            assertEquals(fx.s.gate, fx.rec.prefix().events.single { it.kind == SEND }.gateAtSend)
            assertTrue(fx.rec.problems().isEmpty())
        }
        run {
            val fx = Fx()
            fx.firstApproved()
            val single = fx.prefix()
            single.prepare()
            single.sendOnce(Long.MAX_VALUE, { null }, { throw IllegalStateException("site") })
            assertEquals(listOf("WIRE/site:IllegalStateException"), fx.rec.problems())
        }
        // 접두 판독 뒤 최종 허가 전에 기록 상태가 봉인·미결속으로 바뀌어도 보내지 않는다.
        for (seal in listOf(false, true)) {
            val fx = Fx()
            fx.firstApproved()
            val single = fx.prefix()
            single.prepare()
            val sent = fx.socket.sent.size
            assertEquals(Send.NOT_TRIED, single.sendOnce(Long.MAX_VALUE, {
                if (seal) fx.rec.seal() else fx.rec.mark(RETIRE)
                null
            }, { true }))
            assertEquals(if (seal) "prefix:RECORD/sealed" else "prefix:RECORD/unbound:RETIRE", single.stopReason)
            assertEquals(0, single.attempts)
            assertEquals(sent, fx.socket.sent.size)
            assertTrue(fx.rec.prefix().events.none { it.kind == SEND })
        }
    }

    @Test fun w07TrueSendsOnceAndAnswers() {
        val fx = Fx()
        fx.firstApproved()
        val single = fx.prefix()
        single.prepare()
        val sent = fx.socket.sent.size
        assertEquals(Send.TRUE, single.sendOnce(Long.MAX_VALUE, { null }, { true }))
        assertEquals(sent + 1, fx.socket.sent.size)
        assertEquals(1, single.attempts)
        assertEquals(2L, fx.renewal.answered)
        assertTrue(fx.renewal.refused)
        assertEquals(fx.socket.sent.last(), fx.renewal.payload)
        assertEquals(listOf(SEND, SENT_TRUE, ANSWERED),
            fx.rec.prefix().events.dropWhile { it.kind != SEND }.map { it.kind })
        assertEquals(Send.TRUE, single.sendOnce(Long.MAX_VALUE, { null }, { true }))
        assertEquals(sent + 1, fx.socket.sent.size)
        assertEquals(listOf("WIRE/resend"), fx.rec.problems())
        assertNull(fx.port.answerAuto(fx.renewal, false))
        // 성공 뒤 직접 재전송 경로도 보내지 않는다.
        fx.wire.repeat(fx.renewal)
        assertEquals(sent + 1, fx.socket.sent.size)
        assertEquals(listOf("WIRE/resend", "WIRE/resend"), fx.rec.problems())
        // 송신 중 다른 응답이 같은 소켓 장부를 바꾸면 TRUE는 남기되 장부 경합을 기록한다.
        val race = Fx()
        race.firstApproved()
        val rs = race.prefix()
        rs.prepare()
        var inner = false
        race.socket.result = {
            if (!inner) {
                inner = true
                assertNotNull(race.port.answerAuto(race.add("O", topics = listOf("G1")), false))
            }
            true
        }
        assertEquals(Send.TRUE, rs.sendOnce(Long.MAX_VALUE, { null }, { true }))
        assertEquals(listOf("WIRE/ledger-race"), race.rec.problems())
        assertEquals("O-G1", race.ledger().getValue("G1").leaseId)
        // 응답 시각을 읽지 못해도 이미 확정한 TRUE는 남고, 기록 문제가 된다.
        val late = Fx()
        late.firstApproved()
        val one = late.prefix()
        one.prepare()
        late.nowFail = true
        assertEquals(Send.TRUE, one.sendOnce(Long.MAX_VALUE, { null }, { true }))
        assertEquals(Send.TRUE, one.state)
        assertNull(late.renewal.answered)
        assertTrue(late.renewal.refused)
        assertEquals(listOf("WIRE/answered-clock:IllegalStateException"), late.rec.problems())
        assertEquals(listOf(SEND, SENT_TRUE), late.rec.prefix().events.dropWhile { it.kind != SEND }.map { it.kind })
    }

    @Test fun w08FalseIsNotAnAnswer() {
        val fx = Fx()
        fx.firstApproved()
        val single = fx.prefix()
        single.prepare()
        val ledgerBefore = fx.ledger()
        val sent = fx.socket.sent.size
        fx.socket.result = { false }
        assertEquals(Send.FALSE, single.sendOnce(Long.MAX_VALUE, { null }, { true }))
        assertEquals(sent + 1, fx.socket.sent.size)
        assertNull(fx.renewal.answered)
        assertFalse(fx.renewal.refused)
        assertNull(fx.renewal.payload)
        assertEquals(ledgerBefore, fx.ledger())
        assertNull(fx.port.answerAuto(fx.renewal, false))
        assertEquals(sent + 1, fx.socket.sent.size)
        assertEquals(listOf(SEND, SENT_FALSE), fx.rec.prefix().events.dropWhile { it.kind != SEND }.map { it.kind })
        fx.socket.result = { true }
        assertEquals(Send.FALSE, single.sendOnce(Long.MAX_VALUE, { null }, { true }))
        assertEquals(sent + 1, fx.socket.sent.size)
        assertEquals(listOf("WIRE/resend"), fx.rec.problems())
    }

    @Test fun w09ThrowIsRecordedOnce() {
        val fx = Fx()
        fx.firstApproved()
        val single = fx.prefix()
        single.prepare()
        val ledgerBefore = fx.ledger()
        var during: Send? = null
        val boom = IllegalStateException("boom")
        fx.socket.result = { during = single.state; throw boom }
        assertEquals(Send.THROW, single.sendOnce(Long.MAX_VALUE, { null }, { true }))
        assertEquals(Send.IN_PROGRESS, during)
        assertSame(boom, single.sendFailure)
        assertEquals(1, single.attempts)
        assertNull(fx.renewal.answered)
        assertFalse(fx.renewal.refused)
        assertNull(fx.renewal.payload)
        assertEquals(ledgerBefore, fx.ledger())
        assertEquals(listOf(SEND, SEND_THROW), fx.rec.prefix().events.dropWhile { it.kind != SEND }.map { it.kind })
        val sent = fx.socket.sent.size
        assertEquals(Send.THROW, single.sendOnce(Long.MAX_VALUE, { null }, { true }))
        assertEquals(sent, fx.socket.sent.size)
        // 결과 사건 기록 중 시계가 실패해도 THROW는 보존되고 기록 문제가 된다.
        val bad = Fx()
        bad.firstApproved()
        val b = bad.prefix()
        b.prepare()
        var atRecord: Send? = null
        bad.socket.result = {
            bad.clockProbe = { atRecord = b.state }
            bad.clockFail = true
            throw boom
        }
        assertEquals(Send.THROW, b.sendOnce(Long.MAX_VALUE, { null }, { true }))
        assertEquals(Send.THROW, atRecord)
        assertEquals(listOf("RECORD/clockRead:IllegalStateException"), bad.rec.problems())
        assertEquals(listOf(SEND, SEND_THROW), bad.rec.prefix().events.dropWhile { it.kind != SEND }.map { it.kind })
    }

    @Test fun w10OtherFailuresStayVisible() {
        val fx = Fx()
        fx.firstApproved()
        fx.socket.result = { false }
        val other = fx.add("Q", topics = listOf("G1"))
        val failure = assertThrows(IllegalStateException::class.java) { fx.port.answerAuto(other, false) }
        assertEquals("precondition(I2):server-send-false", failure.message)
        assertEquals(S64cI2Wire.Owner.AUTO_FAILED, fx.port.owner(other))
        fx.socket.result = { true }
        val off = fx.add("U", type = "unsubscribe", topics = listOf("G2"))
        assertNotNull(fx.port.answerAuto(off, false))
        assertFalse("G2" in fx.ledger())
        assertTrue(fx.port.remaining().none { it === off })
        val bad = Fx { if (it.requestId == "R") throw IllegalArgumentException("ack") }
        bad.firstApproved()
        val single = bad.prefix()
        assertThrows(IllegalArgumentException::class.java) { single.prepare() }
        assertEquals(listOf("WIRE/prepare:IllegalArgumentException"), bad.rec.problems())
        assertEquals(Send.NOT_TRIED, single.sendOnce(Long.MAX_VALUE, { null }, { true }))
        assertEquals("unprepared", single.stopReason)
        val late = Fx(I3)
        late.firstApproved()
        val detached = late.prefix()
        detached.prepare()
        late.socket.result = { false }
        assertEquals(Send.FALSE, detached.sendOnce(Long.MAX_VALUE, { late.s.gate }, { true }))
        val ordinary = late.add("T", topics = listOf("G1"))
        val boom = IllegalArgumentException("ordinary send")
        late.socket.result = { throw boom }
        assertSame(boom, assertThrows(IllegalArgumentException::class.java) {
            late.port.answerAuto(ordinary, false)
        })
        assertEquals(S64cI2Wire.Owner.AUTO_FAILED, late.port.owner(ordinary))
        val after = late.socket.sent.size
        assertNull(late.port.answerAuto(ordinary, false))
        assertEquals(after, late.socket.sent.size)
    }
}
