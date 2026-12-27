package com.jay.fxi.budget

import com.jay.fxi.data.entitlements.TopicAccessSnapshot
import com.jay.fxi.data.remote.AuthenticatedApiClient
import com.jay.fxi.data.remote.TopicCatalogue
import com.jay.fxi.data.remote.TopicSessionFence
import kotlinx.coroutines.*

/** 행의 실제 helper를 호출하는 fresh script. 정상 release와 실패 cleanup은 별개다. */
internal class S64cI1D19Driver(
    val kit: S64cI1D19Fixture, private val host: Host,
    private val all: () -> List<SendRecorder.Exchange>, private val received: () -> List<String>,
    private val negative: Boolean
) {
    class Host(val approve: suspend () -> Unit, val start: suspend () -> Unit,
        val snapshot: () -> TopicAccessSnapshot, val sample: suspend () -> KrxObligationTrace.Sample,
        val fence: suspend () -> TopicSessionFence, val transition: suspend (String) -> Unit,
        val tokenProvider: () -> Unit, val api: AuthenticatedApiClient,
        val helper: suspend (Long) -> Unit, val finish: suspend () -> Unit, val captureMark: suspend () -> Unit = {}, val isClosed: () -> Boolean = { false })
    private val c = kit.case
    // G1: only the locked A03 input adds an observer of the real original Job.
    // This callback neither reads nor writes the subject cancellation/completion trace.
    private class OriginalToken(val entry: KrxObligationTrace.Entry) {
        // The original issue uses the same PGCAT clock as kit.now(). Its budget
        // starts no later than service.bootstrap(), so this bound cannot extend
        // the original credential-inclusive REST attempt deadline.
        val attemptDeadline = (KrxObligationTrace.field(entry.issue, "issuedAtMillis") as Long) +
            com.jay.fxi.data.remote.TopicBootstrapRetryPolicy.ATTEMPT_BUDGET_MILLIS
        val completion = CompletableDeferred<Boolean>()
        init {
            entry.job.invokeOnCompletion { cause -> completion.complete(cause is CancellationException) }
        }
    }
    private var originalToken: OriginalToken? = null
    private val k = TopicCatalogue.KRX_FUTURES
    private val g = TopicCatalogue.DESIRED
    private val start = kit.now()
    val deadline = start + 30_000L
    private var baseline: List<SendRecorder.Exchange> = emptyList()
    private var since = start
    private var totalG = 1
    private var expectedK = 0
    private var currentExpected: TopicAccessSnapshot? = null
    private var receiptObserver: ((KrxObligationTrace.Sample) -> Unit)? = null
    private var windowK = 0
    private suspend fun wait(label: String, limit: Long = minOf(deadline, kit.now() + 10_000L), p: suspend () -> Boolean) {
        while (!p()) {
            if (kit.now() >= limit) throw AssertionError("precondition(D19):${c.id}/$label")
            delay(20)
        }
    }
    private fun snapshots() = all().filter { it.path == "/api/v2/topics/snapshot" }
    private fun inWindow(): List<SendRecorder.Exchange> = s64cI1WindowInventory(snapshots(), baseline, since, c.target.startsWith("N"))
    suspend fun predicate(): Boolean {
        val window = inWindow()
        val expected = g + if ((if (c.target.startsWith("N")) windowK else expectedK) > 0) setOf(k) else emptySet()
        val topics = window.mapNotNull { it.param("topic") }.toSet()
        if (!s64cI1ExactInventory(topics, expected)) {
            if (topics.any { it !in expected }) throw AssertionError(c.first)
            return kit.predicate(false)
        }
        val counts = snapshots().mapNotNull { it.param("topic") }.groupingBy { it }.eachCount()
        if (g.any { (counts[it] ?: 0) > totalG } || (counts[k] ?: 0) > expectedK) throw AssertionError(c.first)
        if (g.any { counts[it] != totalG } || (counts[k] ?: 0) != expectedK) return kit.predicate(false)
        val entitlements = all().filter { it.path == "/api/entitlements" }
        if (entitlements.size > kit.expectedEntitlements || entitlements.any { it.status != null && it.status != 200 })
            throw AssertionError("precondition(D19):unplanned-entitlements-or-replay")
        if (entitlements.size != kit.expectedEntitlements) return kit.predicate(false)
        if (c.kind == "W-token" && kit.trace.all().none { it.job.isCancelled && it.cancelled && it.done.done })
            return kit.predicate(false)
        val s = host.sample()
        receiptObserver?.invoke(s)
        val expectedSnapshot = currentExpected ?: host.snapshot()
        val terminal = kit.trace.terminal(s, expectedSnapshot, all())
        val value = terminal && all().filter { it.zone == "api" }.all {
            if (it.param("topic") == k) kit.trace.physicalKBodyEnded(it) else it.bodyEnd != null
        } &&
            received().sorted() == all().map { it.key }.sorted()
        return kit.predicate(value)
    }
    suspend fun barrier() {
        while (!predicate()) {
            if (kit.now() > deadline) throw AssertionError("precondition(D19):${c.id}/helper-deadline")
            delay(20)
        }
    }
    private fun freezeExpected(phase: String, expected: TopicAccessSnapshot = host.snapshot()) {
        currentExpected = expected
        println("S64C-I1 D19 row=${c.id} phase=$phase expected=$expected")
    }
    private suspend fun initialExpected() {
        var selected: TopicAccessSnapshot? = null
        // owner.start 반환은 grant 발행 완료가 아니다. capture와 독립인 발행/owner 경계에서 고정한다.
        wait("initial-published-grant") {
            val s = host.sample()
            val expected = host.snapshot()
            (expected.facts.token != null && expected.facts.tokenStanding && expected.facts.userAllowed &&
                s.fence?.grant == expected.facts.token).also { if (it) selected = expected }
        }
        freezeExpected("INITIAL", checkNotNull(selected))
    }
    private fun input(capture: Any): S64cI1D19Fixture.Input {
        val id = KrxObligationTrace.field(capture, "requestId")
        return kit.inputsCopy().single { it.request.requestId == id && it.request.type == "subscribe" && k in it.request.topics }
    }
    private suspend fun receipt() {
        val expected = checkNotNull(currentExpected)
        val limit = minOf(deadline, kit.now() + 2_000)
        var selected: KrxObligationTrace.Sample? = null
        wait("current-active-capture", limit) {
            host.sample().let { s ->
                kit.trace.captureMatches(s, s.active, expected).also { if (it) selected = s }
            }
        }
        val original = checkNotNull(selected)
        val capture = checkNotNull(original.active)
        var observed = false
        fun observe(s: KrxObligationTrace.Sample): Boolean {
            val matches = s.connection === original.connection && s.receipt === capture && kit.trace.receipt(s, expected)
            if (matches && !observed) {
                observed = true
                kit.trace.observation.event("CURRENT_RECEIPT_WITNESS", s)
            }
            return matches
        }
        check(receiptObserver == null) { "precondition(D19):overlapping-receipt-observer" }
        // helper의 종결 sample은 첫 close 이전의 동일한 양성 증거다. 별도 poll과 경합시키지 않는다.
        receiptObserver = { observe(it) }
        try {
            check(input(capture).socket.send(S64cI1D19Fixture.frame(k))) { "precondition(D19):frame-send" }
            wait("current-non-null-receipt", limit) { observed || observe(host.sample()) }
        } finally {
            receiptObserver = null
        }
    }
    private suspend fun freshW() {
        kit.automaticAck = false
        // INITIAL/NEW에서 고정한 이 leg의 기대값을 ACK/empty/receipt까지 유지한다.
        val expected = checkNotNull(currentExpected)
        var selected: KrxObligationTrace.Sample? = null
        wait("pending-FIRST") {
            host.sample().let { s ->
                (s.pendingSent && !s.pendingMasked && s.active == null &&
                    kit.trace.captureMatches(s, s.pendingCapture, expected) &&
                    kit.inputsCopy().any { it.request.requestId == KrxObligationTrace.field(checkNotNull(s.pendingCapture), "requestId") }
                ).also { if (it) selected = s }
            }
        }
        val sample = checkNotNull(selected)
        val capture = checkNotNull(sample.pendingCapture)
        val input = input(capture)
        // 재승인 뒤에도 이전 receipt 포인터는 남는다. 현재 capture 수락과 포인터 초기화를 혼동하지 않는다.
        val beforeReceipt = sample.receipt
        check(beforeReceipt !== capture && !kit.trace.receipt(sample, expected)) { "precondition(D19):W-not-yet-received" }
        check(k in sample.plan || sample.owed != null) { "precondition(D19):pending-unissued-positive" }
        kit.trace.observation.event("W_PENDING_CAPTURE", capture)
        beforeReceipt?.let { kit.trace.observation.event("W_RETAINED_RECEIPT", it) }
        check(input.socket.send(S64cI1D19Fixture.frame(k)))
        delay(50)
        val beforeAck = host.sample()
        check(beforeAck.connection === sample.connection && beforeAck.pendingCapture === capture &&
            beforeAck.active == null && beforeAck.receipt === beforeReceipt) { "precondition(D19):pre-ACK-frame-rejected" }
        kit.answer(input)
        wait("active-capture", minOf(deadline, kit.now() + 1_000)) {
            val s = host.sample()
            s.connection === sample.connection && s.active === capture && kit.trace.captureMatches(s, s.active, expected)
        }
        check(input.socket.send(S64cI1D19Fixture.frame(k, empty = true)))
        delay(50)
        val empty = host.sample()
        check(empty.connection === sample.connection && empty.active === capture &&
            empty.receipt === beforeReceipt && !kit.trace.receipt(empty, expected)) { "precondition(D19):empty-frame-rejected" }
        kit.automaticAck = true
    }
    private suspend fun joinOriginalToken(limit: Long) {
        val original = originalToken ?: return
        val entry = original.entry
        val expected = checkNotNull(currentExpected)
        // A03 independent completion uses its local checkpoint; release has a separate watchdog.
        val completedByCancellation = withTimeoutOrNull(maxOf(1L, limit - kit.now())) {
            entry.job.join()
            original.completion.await()
        }
        check(completedByCancellation == true && entry.job.isCompleted && entry.job.isCancelled && kit.now() <= limit) {
            "precondition(D19):${c.id}/independent-original-token-completion"
        }
        check(entry.outcome == null && entry.failed == null) {
            "precondition(D19):${c.id}/original-token-service-did-not-return"
        }
        // The original coroutine and its synchronous completion handlers run on the serial
        // runtime dispatcher. sample() crosses that dispatcher after the independent join.
        // Pending BootstrapSettled input may still need an actor turn; poll only raw columns.
        wait("independent-token-other-conjuncts", limit) {
            val s = host.sample()
            val physical = all()
            val topics = physical.filter { it.path == "/api/v2/topics/snapshot" }
            val entitlement = physical.filter { it.path == "/api/entitlements" }
            val retained = kit.trace.all()
            s.residualZero && kit.trace.receipt(s, expected) &&
                retained.size == 1 && retained.single() === entry &&
                retained.all { it.job.isCompleted } &&
                topics.size == g.size && topics.mapNotNull { it.param("topic") }.toSet() == g &&
                g.all { topic -> topics.count { it.param("topic") == topic } == 1 } &&
                entitlement.size == kit.expectedEntitlements && entitlement.all { it.status == 200 } &&
                physical.filter { it.zone == "api" }.all { it.bodyEnd != null } &&
                received().sorted() == physical.map { it.key }.sorted()
        }
        check(kit.now() <= limit) { "precondition(D19):${c.id}/independent-token-checkpoint-deadline" }
        check(!kit.cleanupStarted && !kit.firstClose.get()) {
            "precondition(D19):${c.id}/independent-token-before-cleanup"
        }
        val recorded = entry.cancelled && entry.done.original === entry.job && entry.done.done
        kit.trace.observation.event("INDEPENDENT_TOKEN_JOB_JOIN", entry.issue, entry.job)
        println("S64C-I40 G1 id=m010 originalJob=completed-cancelled otherAND=1 trace=$recorded cleanup=0")
        // A missing subject record has this exact locked first, never a helper timeout.
        if (!recorded) throw AssertionError(c.first)
    }

    private suspend fun joinOriginalBody(limit: Long) {
        val physical = checkNotNull(kit.physicalK)
        val entry = physical.original
        val expected = checkNotNull(currentExpected)
        val completed = withTimeoutOrNull(maxOf(1L, limit - kit.now())) {
            entry.job.join()
            physical.completion.await()
        }
        check(completed == true && entry.job.isCompleted && entry.job.isCancelled &&
            entry.outcome == null && entry.failed == null) {
            "precondition(D19):m013/independent-original-body-job-completion"
        }
        // Cross the original serial runtime dispatcher; never infer these from the
        // subject physical-body predicate or from a delay duration.
        wait("m013-independent-other-AND", limit) {
            val s = host.sample()
            val raw = all()
            val topics = raw.filter { it.path == "/api/v2/topics/snapshot" }
            val entitlement = raw.filter { it.path == "/api/entitlements" }
            val retained = kit.trace.all()
            check(physical.heldExchange().bodyEnd == null) { "precondition(D19):m013/held-until-release" }
            s.residualZero && kit.trace.receipt(s, expected) &&
                retained.size == 1 && retained.single() === entry && entry.cancelled && entry.done.done &&
                entry.done.original === entry.job && retained.all { it.job.isCompleted } &&
                topics.size == g.size + 1 && topics.mapNotNull { it.param("topic") }.toSet() == g + k &&
                g.all { topic -> topics.count { it.param("topic") == topic } == 1 } &&
                topics.single { it.param("topic") == k } === physical.heldExchange() &&
                entitlement.size == kit.expectedEntitlements && entitlement.all { it.status == 200 } &&
                raw.filter { it.zone == "api" && it.param("topic") != k }.all { it.bodyEnd != null } &&
                received().sorted() == raw.map { it.key }.sorted() && physical.cancelRequested(physical.heldExchange())
        }
        physical.ready()
    }

    suspend fun run() = supervisorScope {
        var primary: Throwable? = null
        var waiter: Deferred<Unit>? = null
        try {
            val old = c.kind in setOf("old-grant-terminal", "same-grant-old-permit-terminal")
            val needsNew = c.target.startsWith("N")
            val initialR = old && !needsNew || c.kind == "R" && !needsNew || c.target == "N11" || needsNew && c.kind == "old-grant-terminal"
            val initialW = kit.contestOn && !initialR && (needsNew || c.kind in setOf("W", "unexpected-extra-topic"))
            kit.automaticAck = !initialW
            kit.holdBody = !needsNew && c.kind == "K-body-only-held"
            kit.retryResponse = initialR || !needsNew && c.kind == "R"
            if (!needsNew && c.kind == "W-token") host.tokenProvider()
            host.approve(); host.start()
            initialExpected()
            if (initialW) freshW()
            if (initialR) {
                wait("original-retry-sleep") { kit.trace.all().any { it.job.isActive && it.job in kit.sleeps } }
                check(snapshots().count { it.param("topic") == k } == 1) { "precondition(D19):R-exact-one-send" }
                expectedK = 1
            }
            wait("original-G-complete") { g.all { topic -> snapshots().any { it.param("topic") == topic && it.bodyEnd != null } } }
            host.captureMark()
            var oldEntries = if (old && !needsNew) kit.trace.all().toList() else emptyList()
            if (needsNew) {
                if (initialW) {
                    receipt()
                    wait("old-W-terminal") { kit.trace.terminal(host.sample(), checkNotNull(currentExpected), all()) }
                }
                baseline = snapshots().toList(); since = kit.now(); kit.newSince = since; totalG = 2
                kit.retryResponse = c.kind in setOf("R", "same-grant-old-permit-terminal")
                kit.automaticAck = c.kind != "W" && c.kind != "unexpected-extra-topic"
                kit.holdBody = c.kind == "K-body-only-held"
                if (c.kind == "W-token") host.tokenProvider()
                if (c.kind == "old-grant-terminal") {
                    oldEntries = kit.trace.all().toList()
                    kit.holdEntry = true
                }
                val previous = checkNotNull(currentExpected)
                val previousSession = host.sample()
                host.transition(c.target)
                freezeExpected("NEW")
                if (kit.contestOn) {
                    check(currentExpected!!.facts.token != previous.facts.token) { "precondition(D19):NEW-different-grant" }
                    wait("new-session-owner") {
                        val s = host.sample()
                        s.fence?.grant == currentExpected!!.facts.token && s.epoch > previousSession.epoch &&
                            s.connection != null && s.connection !== previousSession.connection
                    }
                }
                if (kit.contestOn && c.target != "N11" && c.kind in setOf("W", "unexpected-extra-topic")) freshW()
                wait("new-G") { g.all { topic -> inWindow().any { it.param("topic") == topic && it.bodyEnd != null } } }
                if (c.kind == "R" || c.kind == "same-grant-old-permit-terminal") {
                    wait("new-grant-original-p-retry") { kit.trace.all().any {
                        it.job.isActive && it.job in kit.sleeps && it.fence.grant == currentExpected!!.facts.token &&
                            it.stamp.permitSeq == currentExpected!!.krxPermitSeq
                    } }
                    expectedK += 1; windowK = 1
                }
            }
            if (old) {
                if (c.kind == "same-grant-old-permit-terminal" && needsNew) oldEntries = kit.trace.all().toList()
                kit.holdEntry = true
                if (!needsNew || c.kind == "same-grant-old-permit-terminal") {
                    if (!needsNew) { baseline = snapshots().toList(); since = kit.now(); kit.newSince = since }
                    val previous = host.snapshot()
                    val previousSession = host.sample()
                    host.transition(if (c.kind == "old-grant-terminal") "OLD_GRANT" else "OLD_PERMIT")
                    if (c.kind == "old-grant-terminal") totalG = 2
                    else {
                        val next = host.snapshot()
                        check(next.facts.token == previous.facts.token && next.krxPermitSeq > previous.krxPermitSeq &&
                            next.capabilityInvalidations == previous.capabilityInvalidations + 1 &&
                            host.sample().connection === previousSession.connection) { "precondition(D19):same-grant-new-permit" }
                    }
                }
                freezeExpected("OLD_TERMINAL_SUCCESSOR")
                wait("old-terminal-new-original-entry") {
                    oldEntries.isNotEmpty() && oldEntries.all { it.done.done } && kit.trace.all().any { e ->
                        oldEntries.none { it === e } && e.job.isActive && e.fence.grant == currentExpected!!.facts.token &&
                            e.stamp.permitSeq == currentExpected!!.krxPermitSeq &&
                            e.stamp.capabilityInvalidations == currentExpected!!.capabilityInvalidations
                    }
                }
                check(snapshots().count { it.param("topic") == k } == expectedK) { "precondition(D19):single-authorized-K-phase" }
            }
            if (c.kind == "W-token") wait("actual-token-wait") { kit.tokenEntered && kit.trace.all().any {
                it.job.isActive && it.fence.grant == currentExpected!!.facts.token && it.stamp.permitSeq == currentExpected!!.krxPermitSeq
            } }
            if (c.id == "PGCAT.A03.W-token") {
                val expected = checkNotNull(currentExpected)
                val entry = kit.trace.all().single { it.job.isActive &&
                    it.outcome == null && it.failed == null &&
                    it.fence.grant == expected.facts.token && it.stamp.permitSeq == expected.krxPermitSeq &&
                    it.stamp.capabilityInvalidations == expected.capabilityInvalidations }
                originalToken = OriginalToken(entry)
            }
            if (c.kind == "K-body-only-held") {
                wait("original-K-client-body-held") { kit.readEntered.get() && snapshots().any { it.param("topic") == k && it.bodyEnd == null } }
                expectedK += 1; if (needsNew) windowK = 1
            }
            val heldExpected = checkNotNull(currentExpected)
            val endsHidden = c.target in setOf("M02", "M05", "S01")
            kit.physicalK?.let { physical ->
                val held = snapshots().single { it.param("topic") == k && it.bodyEnd == null }
                val original = kit.trace.all().single { it.job.isActive && it.fence.grant == heldExpected.facts.token &&
                    it.stamp.permitSeq == heldExpected.krxPermitSeq &&
                    it.stamp.capabilityInvalidations == heldExpected.capabilityInvalidations }
                physical.bindHeld(held, original)
            }
            if (c.kind == "K-body-only-held" && !endsHidden) receipt()
            if (endsHidden) {
                if (c.kind == "unexpected-extra-topic") receipt()
                host.transition("HIDDEN_ONLY")
            }
            if (c.kind == "K-body-only-held") {
                // H-only는 원 H 취소를 사용한다. 나머지는 현재 receipt/cancel 뒤에도 body만 held여야 한다.
                val held = snapshots().single { it.param("topic") == k && it.bodyEnd == null }
                wait("cancelled-original-K-body-still-held", minOf(deadline, kit.now() +
                    if (kit.physicalK != null) 10_000L else 2_000L)) {
                    check(held.bodyEnd == null) { "precondition(D19):original-K-body-ended-before-release" }
                    kit.trace.all().any {
                        it.fence.grant == heldExpected.facts.token && it.stamp.permitSeq == heldExpected.krxPermitSeq &&
                            it.stamp.capabilityInvalidations == heldExpected.capabilityInvalidations && it.job.isCancelled
                    }
                }
            }
            // E02 preparation has a local checkpoint budget; it is not the release watchdog.
            kit.physicalK?.let { joinOriginalBody(minOf(deadline, kit.now() + 10_000L)) }
            freezeExpected("HELPER")
            if (c.kind in setOf("W", "unexpected-extra-topic") && kit.contestOn && c.target != "N11") {
                val expected = checkNotNull(currentExpected)
                check(kit.trace.all().none { it.fence.grant == expected.facts.token && it.stamp.permitSeq == expected.krxPermitSeq }) {
                    "precondition(D19):W-original-service-entry-must-be-zero"
                }
            }
            if (negative) {
                if (kit.contestOn && c.target != "N11" && !endsHidden) receipt()
                wait("control-inventory-before-extra") { predicate() }
                val response = host.api.getTopicSnapshot(host.api.captureSnapshot(), S64cI1D19Fixture.X)
                check(response.statusCode == 200) { "precondition(D19):extra-original-HTTP200" }
                wait("extra-body-positive") { snapshots().count { it.param("topic") == S64cI1D19Fixture.X && it.bodyEnd != null } == 1 }
                val failure = try { host.helper(deadline); null } catch (f: AssertionError) { f }
                check(failure?.message == c.first) { "${c.first}:extra-inventory-checker-not-rejected" }
                println("S64C-I1 D19 id=${c.id} leg=negative expectedFailure=${c.first}")
                return@supervisorScope
            }
            if (!kit.contestOn || c.target == "N11" || endsHidden && c.kind == "R") {
                host.helper(deadline)
                check(predicate()) { c.first }
                return@supervisorScope
            }
            if (c.target in setOf("A02", "C02")) {
                val failure = try { host.helper(deadline); null } catch (f: AssertionError) { f }
                check(failure?.message == c.first) { "${c.first}:pending-synchronous-checker-success" }
            } else {
                waiter = async {
                    try { host.helper(deadline) }
                    catch (failure: Throwable) {
                        kit.physicalK?.rowFailed(failure)
                        throw failure
                    }
                }
                val physical = kit.physicalK
                if (physical != null) {
                    // This is an event handshake, not an assumed scheduling interval.
                    // A true barrier read is rejected by the raw row observer before
                    // this await can permit any normal body release.
                    val rowDecisionDeadline = minOf(deadline, kit.now() + 10_000L)
                    withTimeout(maxOf(1L, rowDecisionDeadline - kit.now())) { physical.rowDecision.await() }
                    check(!checkNotNull(waiter).isCompleted) { "precondition(D19):m013/blocked-row-still-pending" }
                } else {
                    wait("actual-helper-predicate-read") { kit.predicateRead.isCompleted }
                    check(!checkNotNull(waiter).isCompleted) { "${c.first}:pending-helper-success" }
                }
            }
            if (kit.contestOn && c.target != "N11" && !endsHidden && c.kind != "K-body-only-held") receipt()
            val tokenCheckpoint = originalToken?.let { minOf(deadline, kit.now() + 10_000L, it.attemptDeadline) }
            if (tokenCheckpoint != null) joinOriginalToken(tokenCheckpoint)
            kit.releaseNormally()
            // A03 and E02 reach release only after the original attempt has completed
            // and the current receipt has been accepted. No live attempt/ACK deadline
            // remains to restart; Drow still bounds this post-release watchdog.
            val releaseDeadline = minOf(deadline, kit.now() + 2_000L)
            withTimeout(maxOf(1L, releaseDeadline - kit.now())) {
                if (waiter != null) checkNotNull(waiter).await()
                else {
                    // 동기 checker는 기다리지 않는다. 원 release 기한 안에서 Z 종결을 먼저 관측한다.
                    // pending 실패 검사는 위에서 유지하고, 종결 뒤에도 같은 실제 helper를 다시 호출한다.
                    while (!predicate()) delay(20)
                    host.helper(releaseDeadline)
                }
            }
            check(kit.now() <= deadline) { "precondition(D19):${c.id}/Drow" }
            check(if (host.isClosed()) kit.lastPredicate else predicate()) { c.first }
            println("S64C-I1 D19 id=${c.id} leg=control helper=returned-before-cleanup allG=$totalG allK=$expectedK")
        } catch (failure: Throwable) { primary = failure; throw failure }
        finally {
            val cleanup = S64cAssembly.Cleanup(primary)
            cleanup.attempt { kit.beginCleanup() }
            cleanup.attempt { waiter?.cancelAndJoin() }
            cleanup.attempt { host.finish() }
            cleanup.attempt { kit.physicalK?.closeAfterHttp() }
            cleanup.attempt { kit.trace.dump() }
            cleanup.finish()
        }
    }
}
