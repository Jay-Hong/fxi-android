package com.jay.fxi.budget

import com.jay.fxi.budget.S64cMiEvidence.*
import com.jay.fxi.budget.S64cMiEvidence.Kind.*
import com.jay.fxi.budget.S64cMiEvidence.Site.*
import com.jay.fxi.budget.S64cMiEvidence.Status.*
import org.junit.Assert.*
import org.junit.Test

class S64cMiEvidenceTest {
    internal class Sample(val site: Site, val repeats: Int = 1) {
        val header = Header(1, "OFFLINE_REVIEWED", if (site == I1) "NA" else "BODY_READ_ENTER",
            "IMPLEMENTED", Pin.entries.toSet(), setOf("G1", "G2"), "K")
        val old = Origin(10, 45, Fence(11, 6), 12, 3, 13, 5, 14)
        val fresh = Origin(20, 46, Fence(11, 7), 22, 4, 23, 6, 24)
        val wire = Wire(30, 31, 32)
        val order = Order(wire, "R", "subscribe", header.general + "K")
        val cmd = Command(8, 33, 34, 35, 36, 37, 38)
        val r = Renewal(order, old, cmd, 36, "LEASE_RENEWAL", "RENEWAL", 10_000_000_000L)
        val p = Pending(order, 39)
        val ack = Ack(p, "digest", header.general, mapOf("K" to "krx_entitlement_required"),
            mapOf("K" to "lease", "G1" to "a", "G2" to "b"))
        val text = Text(wire, "R", "digest", 40)
        val frame = Frame(text, 41, 42, ack)
        val cell = Cell(43, null, null, null, 0)
        val snap = Cell(43, 44, "TopicSubscriptionSnapshot", "IDLE", 0)
        val before = Binding(50, 51, 7, 8, old.fence)
        val after = Binding(50, 52, 8, 9, fresh.fence)
        val view = View(Ledger(null, emptySet()), null, 53, "OPEN", 5, 0, null, null, 51)
        val rotated = view.copy(fresh = view.old, key = 54, permit = 6, binding = 52)
        val query = Query(55, 12, after, "CALLER", "FORCE_PREMIUM")
        val link = Link(55, 56, 57, 58, 59, fresh.fence)
        val gate = Gate(59, true, false, false)
        val tab = Tab(2, fresh.fence, "USD", null)
        val loop = Loop(60, 61, 62, 99)
        val end = UserEnd(51, "IDENTITY_CHANGED", 7, 63)
        val delivery = Delivery(70, 9, end, null, 100)
        val front = Slot(100, 80, 4, 81, "Access", "BUFFERED", 64, false, "NewContext")
        val prefix = listOf(front) + (0..repeats).map {
            Slot(101L + it, 80, 5 + it, 82, "AccessRevised", "BUFFERED")
        }
        val pre = Queue(loop, 100, 102L + repeats, 0, prefix, 10, false, 10)
        val slot = Slot(pre.senders, 80, 6 + repeats, 83, "Transport.Received", "BUFFERED",
            n = old.n, frame = frame.frame, value = frame.value)
        val queued = pre.copy(senders = pre.senders + 1, slots = prefix + slot)
        val during = queued.copy(receivers = 101, slots = queued.slots.drop(1), ended = true)
        val idle = Actor(loop, queued.senders, true, false, true, true, null)
        val path = listOf("admitsAnswer", "L3718", "admit", "settle", "drive")
        val admission = Admission(cmd, 42, 10, null, null, true, listOf("liveFence2516") + path, fresh.fence)
        val actorPath = listOf("X.cancel", "W.cancel", "end", "reconsider2686", "dispatch2147", "handle")
        val capture = Capture(fresh, 90, 90, 23, 4, 91, "N", 92)
        val settled = Settlement(after, "PremiumConfirmed", capture, rotated, null, 0, emptySet(),
            0, 0, 0, null, null, null, false)
        val resources = listOf(Resource("QUERY", 55, 101), Resource("FETCH", 56, 102), Resource("IO", 57, 103),
            Resource("BODY", 59, 103), Resource("REST", 65, 104), Resource("PROBE", 66, 105))
        val log = mutableListOf<Event>()
        fun add(k: Kind, data: Fact? = null, job: Int? = null, thread: Int = 200) {
            val i = log.size + 1
            log += Event(i, i * 1000L, k, 1, thread, job, data,
                gateAtSend = if (k == SEND && site != I1) gate else null)
        }
        fun notifyNext() {
            add(NOTIFY, fresh.fence); add(NOTIFIED, fresh.fence)
            add(PUBLICATION, Publication(after, null, "BINDING", null, null))
            add(QUERY, query, 101)
            resources.forEach { add(RESOURCE, it, it.job) }
            add(FETCH, link, 102); add(IO, link, 103); add(EXCHANGE, link)
            if (site != I1) { add(BODY_READ_ENTER, link, 103); add(DRIVER_SEEN, link) }
        }
        fun withdraw() {
            add(USER_END, end); add(TAB_REQUEST, tab); add(TAB_WAIT, tab)
            add(PULL, Ref(70)); add(ISSUER, delivery)
            add(ACCESS, delivery.copy(fence = old.fence, senders = 101, fenceRef = 64, allowed = false, origin = "NewContext"))
            add(REVISED, delivery.copy(senders = 102))
            if (site == I3) return
            for (i in 1..repeats) {
                val read = delivery.copy(pull = 70 + i, senders = 101L + i)
                add(PULL, Ref(70 + i)); add(ISSUER, read, thread = 200 + i)
                add(REVISED, read.copy(senders = 102L + i), thread = 200 + i)
            }
            add(PRE, Reads(pre, pre)); add(RECHECK, Tail(pre.senders, repeats + 1, repeats + 2, 0))
        }
        fun cancel() {
            val identity = listOf("X.cancel", "W.cancel", "end", "retireIdentity", "enforceLiveIdentity") + path
            if (site == I1) add(CANCEL, Cancel(wire, 10, true, identity, cell, cmd), cmd.owner)
            else add(CANCEL, Cancel(wire, 10, true, actorPath), loop.job)
            if (site == I2) add(AT_CANCEL, Reads(during, during), loop.job)
            add(DELEGATE, wire)
            if (site == I3) add(SERVER_TERM, Terminal(32, "onFailure", "EOF"))
            add(DELEGATED, wire)
            val released = tab.copy(releasedBy = log.size)
            if (site == I3) add(CLIENT_TERM, Terminal(31, "onFailure", "SocketException"))
            if (site != I1) { add(TAB_RETURN, released); add(FOCUS, released) }
            add(DISCARD, Discard(cmd, listOf("discard", "releaseKrxAttempt", "run429"), if (site == I1) snap else null), 38)
            add(DISCARDED, cmd, 38); add(JOB_DONE, job = 38); add(JOB_STATE, JobState(true, true), 38)
            val post = Post(10, null, true, "FINISHED", true, null)
            add(POST, if (site == I1) post.copy(cell = snap, lost = old.fence, ticket = 37) else post)
        }
        fun record() {
            add(CONNECT, old); add(CALLBACK, wire); add(FACTORY, wire)
            add(FIRST, First(order.copy(id = "F"), old, "lease")); add(PREPARE, r); add(ENCODE, r)
            add(CLIENT_SEND, order); add(PENDING, p); add(SENT, cmd, 38); add(DETACH, p); add(JOB_WATCH, job = 38)
            if (site == I1) add(CELL_SENT, cell) else add(TAB_ARM, Ref(1))
            if (site == I2) add(PARK, loop)
            add(BASE, Base(before, 8, 6, 11, 64, view, mapOf("G1" to 3L, "G2" to 4L)))
            add(T0, fresh.fence)
            if (site == I1) add(CELL_BEFORE, cell) else {
                notifyNext(); withdraw()
                if (site == I3) cancel()
            }
            add(SEND, ack); add(if (site == I3) SENT_FALSE else SENT_TRUE, p)
            if (site != I3) {
                add(ANSWERED, p); add(RECEIVE, text); add(DECODE, frame); add(LISTENER_DONE, text)
            }
            if (site == I1) {
                add(ADMISSION, admission, 38); cancel(); notifyNext()
            } else {
                if (site == I2) add(QUEUED, Reads(queued, queued))
                add(SIGNAL, gate); add(SIGNAL_RETURN)
                if (site == I2) {
                    add(AFTER_SIGNAL, Reads(queued, queued)); add(RESUME, loop); cancel()
                    add(IDLE, idle); add(FOREGROUND, loop); add(FOLLOW, idle.copy(receivers = idle.receivers + 1, foreground = false))
                }
                add(RELEASE, link); add(BODY_END, link, 103)
            }
            add(RETIRE, Retirement("F", "lease", "SKIPPED_CLOSED", "LOCAL_CONNECTION_ENDED"))
            add(RETIRE, Retirement("R", null, "SKIPPED_CLOSED", "LOCAL_CONNECTION_ENDED"))
            add(PUBLICATION, Publication(after, 55, "QUERY", null, null)); add(VIEW, rotated)
            add(PREMIUM, fresh)
            add(CONNECT, fresh)
            add(GENERAL_BASE, GeneralBase(20, mapOf("G1" to 0L, "G2" to 0L)))
            add(GENERAL_RX, Rx(20, "G1", 1))
            add(GENERAL_RX, Rx(20, "G2", 1))
            add(CAPTURE, capture.copy(receipt = null)); add(RECEIPT, capture)
            resources.forEach { add(COMPLETED, it, it.job) }
            add(SETTLED, settled)
            add(AUDIT_END, Audit(Kind.entries.associateWith { k -> log.count { it.kind == k } },
                resources.groupingBy { it.type }.eachCount()))
            add(CLEANUP); add(CLEANED)
        }
        fun sample(): S64cMiEvidence { record(); return S64cMiEvidence(site, header, log.toList()) }
    }

    private fun S64cMiEvidence.edit(k: Kind, f: (Event) -> Event) =
        copy(events = events.map { if (it.kind == k) f(it) else it })
    private fun S64cMiEvidence.put(k: Kind, data: Fact) = edit(k) { it.copy(data = data) }
    private fun S64cMiEvidence.swap(k: Kind, replacement: Kind) =
        edit(k) { it.copy(kind = replacement, phase = replacement.phase) }
    private fun S64cMiEvidence.sequence(list: List<Event>): S64cMiEvidence {
        val release = list.indexOfFirst { it.kind == DELEGATED } + 1
        return copy(events = list.mapIndexed { i, e ->
            val data = when (e.kind) {
                TAB_RETURN, FOCUS -> (e.data as Tab).copy(releasedBy = release)
                AUDIT_END -> (e.data as Audit).copy(counts = Kind.entries.associateWith { k -> list.count { it.kind == k } })
                else -> e.data
            }
            e.copy(seq = i + 1, ns = (i + 1) * 1000L, data = data)
        })
    }
    private fun S64cMiEvidence.drop(k: Kind) = sequence(events.toMutableList().apply {
        removeAt(indexOfLast { it.kind == k })
    })
    private fun S64cMiEvidence.insert(k: Kind, before: Kind, data: Fact? = null) = sequence(events.toMutableList().apply {
        add(indexOfFirst { it.kind == before }, Event(0, 0, k, 1, 200, null, data))
    })
    private fun S64cMiEvidence.move(k: Kind, before: Kind) = sequence(events.toMutableList().apply {
        val e = removeAt(indexOfFirst { it.kind == k })
        add(indexOfFirst { it.kind == before }, e)
    })
    private fun S64cMiEvidence.abort() = copy(events = events.takeWhile { it.kind != SEND })
    private fun S64cMiEvidence.expect(code: String, status: Status = UNVERIFIED, result: Send? = null,
        owner: String = code.substringBefore('/')) {
        val v = read()
        assertEquals(code, status, v.status)
        assertEquals(code, owner, v.duty)
        assertEquals(code, code, v.code)
        assertTrue(code, events.any { it.seq == v.seq })
        assertNull(code, v.current)
        if (result != null) {
            assertEquals(code, result, v.send)
            assertEquals(code, if (result == Send.NOT_TRIED) 0 else 1, v.attempts)
        }
    }
    private fun S64cMiEvidence.pass() {
        assertEquals(Verdict(PASS, null, null, null, 1, if (site == I3) Send.FALSE else Send.TRUE,
            Phase.RETURN, if (site == I2) Current.INFERRED_NULL else null), read())
    }

    @Test fun normalAdmission() {
        val s = Sample(I1).sample()
        s.pass()
        s.edit(ADMISSION) { it.copy(job = 99, jobClass = "kotlinx.coroutines.TimeoutCoroutine", uContJob = 38) }.pass()
    }
    @Test fun normalQueue() {
        for (n in listOf(0, 1, 3)) Sample(I2, n).sample().pass()
    }
    @Test fun normalClosedWire() {
        val s = Sample(I3).sample()
        s.pass()
        s.move(CLIENT_TERM, SERVER_TERM).pass()
    }

    @Test fun originalRequestAndSend() {
        with(Sample(I1)) {
            val s = sample()
            s.put(PENDING, p.copy(order = order.copy(wire = wire.copy(server = 999)))).expect("JOIN/wire")
            s.put(PENDING, p.copy(order = order.copy(id = "X"))).expect("JOIN/requestId")
            s.put(ENCODE, r.copy(cmd = cmd.copy(marker = 999))).expect("JOIN/marker")
            s.put(SENT, cmd.copy(command = 999)).expect("JOIN/command")
            s.edit(JOB_WATCH) { it.copy(job = 999) }.expect("JOIN/job")
            s.insert(SEND, SENT_TRUE, ack).expect("SEND/duplicate", FAIL)
            s.drop(SENT_TRUE).expect("SEND/inProgress", result = Send.IN_PROGRESS)
            s.drop(JOB_DONE).expect("JOB/done")
            s.put(JOB_STATE, JobState(false, true)).expect("JOB/incomplete", FAIL)
            s.put(DECODE, frame.copy(text = text.copy(digest = "other"))).expect("ACK/binding")
        }
    }

    @Test fun effectsAndSettlement() {
        with(Sample(I3)) {
            val s = sample()
            for (k in listOf(RESERVE2, RESERVE3, RESERVED, RESERVE_THROW, PROCESS, ABANDON,
                HANDOVER, APPLY_ACK, COMMAND_FINISHED, ON_ACK)) {
                s.insert(k, VIEW, Effect(old.grant, cmd.marker, 1, 93)).expect("EFFECT/" + k.name, FAIL)
            }
            s.put(VIEW, rotated.copy(rejected = old.permit)).expect("EFFECT/contest", FAIL)
            s.put(VIEW, rotated.copy(old = Ledger(1, emptySet()))).expect("EFFECT/contest", FAIL)
            s.insert(QUERY, VIEW, query.copy(origin = "SCHEDULED", mode = "FORCE_ENTITLEMENTS")).expect("EFFECT/scheduled", FAIL)
            s.put(RECEIPT, capture.copy(marker = cmd.marker)).expect("SETTLE/contamination", FAIL)
            s.put(RECEIPT, capture.copy(receipt = 999)).expect("SETTLE/receipt", FAIL)
            s.put(SETTLED, settled.copy(registered = 1)).expect("SETTLE/residual", FAIL)
            s.drop(GENERAL_BASE).expect("SETTLE/generalBase")
            s.put(GENERAL_BASE, GeneralBase(10, mapOf("G1" to 0L, "G2" to 0L)))
                .expect("SETTLE/generalBase")
            s.put(GENERAL_BASE, GeneralBase(20, mapOf("G1" to 0L)))
                .expect("SETTLE/generalBase")
            s.put(GENERAL_BASE, GeneralBase(20, mapOf("G1" to 1L, "G2" to 0L)))
                .expect("SETTLE/general", FAIL)
            s.drop(GENERAL_RX).expect("SETTLE/generalMissing")
            s.drop(COMPLETED).expect("JOB/resource")
            s.insert(RECHECK_ARM, VIEW, Publication(after, 55, "REJECTION", 35, null)).expect("EFFECT/publication", FAIL)
            s.insert(UNSUBSCRIBE, VIEW).expect("WIRE/other", FAIL)
        }
    }

    @Test fun admissionVersusGuard() {
        with(Sample(I1)) {
            val s = sample()
            s.drop(ADMISSION).expect("I1/admission")
            s.put(ADMISSION, admission.copy(stack = admission.stack.dropLast(2))).expect("I1/admission")
            s.put(ADMISSION, admission.copy(lost = old.fence)).expect("I1/admission")
            s.edit(ADMISSION) { it.copy(job = 99, jobClass = "other", uContJob = 38) }.expect("I1/admission")
            val bypass = admission.copy(stack = listOf("authority2548") + path)
            s.put(ADMISSION, bypass).expect("contract(MI-B-I1):admitsAnswer/IDENTITY_LOST", FAIL, owner = "MI-B-I1")
            s.put(CELL_BEFORE, cell.copy(ref = 999)).expect("I1/cell")
            s.drop(DISCARDED).expect("I1/unwind")
            s.drop(CANCEL).expect("I1/cancel")
            s.edit(ADMISSION) { it.copy(run = 2) }.expect("TRACE/order")
            s.put(ADMISSION, admission.copy(currentLive = 999)).expect("I1/admission")
        }
    }

    @Test fun preflightStopsWithoutSending() {
        with(Sample(I2)) {
            val s = sample()
            val no = s.abort()
            fun badDelivery(change: (Delivery) -> Delivery) = no.edit(ISSUER) {
                val d = it.data as Delivery
                if (d.pull == 70) it else it.copy(data = change(d))
            }.expect("QUEUE/revision", result = Send.NOT_TRIED)
            badDelivery { it.copy(revision = 10) }
            badDelivery { it.copy(end = end.copy(value = 999)) }
            badDelivery { it.copy(fence = old.fence) }
            badDelivery { it.copy(senders = 103) }
            no.edit(REVISED) { if (it.thread == 201) it.copy(thread = 202) else it }.expect("QUEUE/revision", result = Send.NOT_TRIED)
            no.drop(REVISED).expect("QUEUE/revision", result = Send.NOT_TRIED)
            fun badAccess(change: (Delivery) -> Delivery) = no.edit(ACCESS) { it.copy(data = change(it.data as Delivery)) }
            badAccess { it.copy(revision = 10) }.expect("QUEUE/revision", result = Send.NOT_TRIED)
            badAccess { it.copy(end = end.copy(value = 999)) }.expect("QUEUE/revision", result = Send.NOT_TRIED)
            s.edit(ACCESS) { it.copy(data = (it.data as Delivery).copy(revision = 10)) }
                .expect("SEND/preViolation", FAIL, Send.TRUE)
            val unknown = pre.copy(slots = prefix.dropLast(1) + prefix.last().copy(type = "Other"))
            no.put(PRE, Reads(unknown, unknown)).expect("QUEUE/layout", result = Send.NOT_TRIED)
            no.put(PRE, Reads(pre, unknown)).expect("QUEUE/pre", result = Send.NOT_TRIED)
            val changed = s.put(RECHECK, Tail(104, 2, 3, 0))
            changed.abort().expect("QUEUE/recheck", result = Send.NOT_TRIED)
            changed.expect("SEND/preViolation", FAIL, Send.TRUE)
        }
    }

    @Test fun actualPostingAndConsumption() {
        with(Sample(I2)) {
            val s = sample()
            fun queuedWith(cells: List<Slot>, code: String) {
                val q = queued.copy(slots = cells, senders = queued.receivers + cells.size)
                s.put(QUEUED, Reads(q, q)).expect(code, result = Send.TRUE)
            }
            queuedWith(prefix + slot.copy(frame = 999), "QUEUE/frame")
            queuedWith(prefix + slot.copy(n = 46), "QUEUE/generation")
            queuedWith(prefix + prefix.last().copy(index = slot.index, offset = slot.offset) +
                slot.copy(index = slot.index + 1, offset = slot.offset + 1), "QUEUE/prefix")
            queuedWith(prefix.dropLast(1) + prefix.last().copy(state = "RESERVED") + slot, "QUEUE/prefix")
            queuedWith(prefix.dropLast(1) + prefix.last().copy(element = 999) + slot, "QUEUE/prefix")
            val moved = queued.copy(slots = prefix + slot.copy(element = 999))
            s.put(AFTER_SIGNAL, Reads(moved, moved)).expect("QUEUE/recheckAck", result = Send.TRUE)
            val other = during.copy(slots = moved.slots.drop(1))
            s.put(AT_CANCEL, Reads(other, other)).expect("QUEUE/cancelAck", result = Send.TRUE)
            s.move(IDLE, CANCEL).expect("QUEUE/order")
            s.put(IDLE, idle.copy(receivers = slot.index)).expect("QUEUE/consume")
            s.drop(FOLLOW).expect("QUEUE/follow")
            s.insert(LOOP_FAULT, FOLLOW).expect("QUEUE/invariant")
            s.insert(PULL, QUEUED, Ref(999)).expect("QUEUE/competition", result = Send.TRUE)
            s.copy(header = header.copy(pins = header.pins - Pin.FIFO)).expect("QUEUE/invariant")
        }
    }

    @Test fun closedWireIsNotAnAnswer() {
        with(Sample(I3)) {
            val s = sample()
            s.put(CANCEL, Cancel(wire, 10, true, actorPath.map { if (it == "reconsider2686") "reconsider2695" else it }))
                .expect("END/cause")
            s.drop(SERVER_TERM).expect("I3/terminal")
            s.move(CLIENT_TERM, SENT_FALSE).expect("I3/late")
            s.swap(SENT_FALSE, SENT_TRUE).expect("I3/true", result = Send.TRUE)
            s.swap(SENT_FALSE, SEND_THROW).expect("I3/throw", result = Send.THROW)
            s.insert(RECEIVE, SIGNAL, text).expect("I3/receive")
            s.insert(DECODE, SIGNAL, frame).expect("I3/decode")
            s.insert(ANSWERED, SIGNAL, p).expect("I3/answered")
            s.put(TAB_RETURN, tab.copy(releasedBy = 1)).expect("END/tab")
            s.drop(RETIRE).expect("WIRE/retirement")
            s.move(RETIRE, ACCESS).expect("WIRE/retirement")
            s.move(RETIRE, AUDIT_END).expect("WIRE/retirement")
            s.insert(COMPETING, CANCEL).expect("END/cause")
            s.insert(UNANSWERED, VIEW).expect("WIRE/other", FAIL)
            s.insert(WIRE_ERROR, VIEW).expect("WIRE/other", FAIL)
        }
    }

    @Test fun actualHoldTimeAndCoverage() {
        with(Sample(I3)) {
            val s = sample()
            s.drop(BODY_READ_ENTER).expect("HOLD/entry")
            s.put(BODY_READ_ENTER, link.copy(query = 999)).expect("HOLD/link")
            s.edit(SEND) { it.copy(gateAtSend = null) }.expect("HOLD/alive")
            s.put(SIGNAL, gate.copy(alive = false)).expect("HOLD/alive")
            s.insert(TIMEOUT, SIGNAL).expect("HOLD/alive")
            val baseNs = s.events.single { it.kind == T0 }.ns
            val signal = s.events.single { it.kind == SIGNAL }
            fun delay(delta: Long) = s.copy(events = s.events.map {
                if (it.seq < signal.seq) it else it.copy(ns = baseNs + delta + (it.ns - signal.ns))
            })
            delay(2_000_000_000L).pass()
            delay(2_000_000_001L).expect("TIME/signal", FAIL)
            s.copy(header = header.copy(lineTable = "UNCHECKED")).expect("HEADER/lines")
            s.copy(header = header.copy(holdTime = "DRIVER_UPPER_BOUND")).expect("HEADER/hold")
            s.copy(header = header.copy(audit2_3 = "NOT_IMPLEMENTED")).expect("AUDIT/missing")
            s.edit(AUDIT_END) { val a = it.data as Audit; it.copy(data = a.copy(counts = a.counts - RESERVE2)) }
                .expect("AUDIT/coverage")
            s.swap(CLEANED, CLEANUP_THROW).expect("CLEANUP/failed", FAIL)
            s.drop(CLEANED).expect("CLEANUP/missing")
        }
    }
}
