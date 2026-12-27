package com.jay.fxi.budget

import com.jay.fxi.budget.S64cMiEvidence.Current
import com.jay.fxi.budget.S64cMiEvidence.Kind
import com.jay.fxi.budget.S64cMiEvidence.Phase
import com.jay.fxi.budget.S64cMiEvidence.Renewal
import com.jay.fxi.budget.S64cMiEvidence.Send
import com.jay.fxi.budget.S64cMiEvidence.Status
import com.jay.fxi.budget.S64cMiEvidence.Verdict
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import org.junit.Test

class S64cMiBoundaryTest {
    @Test
    fun closedRenewalWireRejectsSingleSend() {
        var root: File? = null
        var fixture: S64cMiFixture? = null
        var failure: AssertionError? = null; var dumped: AssertionError? = null
        var where = "directory"
        try {
            val dir = Files.createTempDirectory("s64c-mi-i3-").toFile()
            root = dir
            where = "ports"
            val scenario = S64cMiWithdrawal()
            val settlement = S64cMiSettlement()
            where = "start"
            val f = S64cMiFixture.create(dir, scenario, settlement)
            fixture = f
            where = "execute"
            val verdict = runBlocking { S64cMiDump.stage(f, "execute", "enter", null); f.execute().also { S64cMiDump.stage(f, "execute", "done", it) } }.also { S64cMiDump.stage(f, "returned", "done", it) }
            where = "verdict"
            failure = assertion(f, verdict)
        } catch (t: Throwable) {
            val startCode = if (where == "start" && t is IllegalStateException) {
                t.message?.takeIf {
                    it.matches(Regex("""UNVERIFIED/MI/start/[\p{javaJavaIdentifierPart}.]+"""))
                }
            } else null
            failure = if (startCode == null) {
                safe("UNVERIFIED/MI/$where", t)
            } else {
                AssertionError(startCode).also { it.stackTrace = t.stackTrace }
            }
        } finally {
            val f = fixture
            if (f != null) {
                f.failure.also { S64cMiDump.stage(f, "driver", "read", it) }?.let { driver ->
                    val first = failure ?: AssertionError("UNVERIFIED/MI/driver")
                    // Fixture.noteFailure가 만든 정제된 예외와 후속 정리 실패만 첨부한다.
                    first.addSuppressed(driver); S64cMiDump.stage(f, "driver", "attached", driver)
                    failure = first
                }
                dumped = try { S64cMiDump.emit(f, "I3") } catch (t: Throwable) { safe("UNVERIFIED/MI/dump", t) }; try {
                    report(f)
                } catch (t: Throwable) {
                    failure = append(failure, safe("UNVERIFIED/MI/report", t))
                }
            }
            try {
                root?.let { check(it.deleteRecursively()) }
            } catch (t: Throwable) {
                val code = if (failure == null) "FAIL/CLEANUP/failed" else "MI/directoryCleanup"
                failure = append(failure, safe(code, t))
            }
        }
        dumped?.let { failure = append(failure, it) }; failure?.let { throw it }
    }

    @Test
    fun decodedRenewalDroppedByEndedGeneration() {
        var root: File? = null
        var fixture: S64cMiFixture? = null
        var failure: AssertionError? = null; var dumped: AssertionError? = null
        var where = "directory"
        try {
            val dir = Files.createTempDirectory("s64c-mi-i2-").toFile()
            root = dir
            where = "ports"
            val scenario = S64cMiQueue()
            val settlement = S64cMiSettlement()
            where = "start"
            val f = S64cMiFixture.create(dir, scenario, settlement)
            fixture = f
            where = "execute"
            val verdict = runBlocking { S64cMiDump.stage(f, "execute", "enter", null); f.execute().also { S64cMiDump.stage(f, "execute", "done", it) } }.also { S64cMiDump.stage(f, "returned", "done", it) }
            where = "verdict"
            failure = queueAssertion(f, verdict)
        } catch (t: Throwable) {
            val startCode = if (where == "start" && t is IllegalStateException) {
                t.message?.takeIf {
                    it.matches(Regex("""UNVERIFIED/MI/start/[\p{javaJavaIdentifierPart}.]+"""))
                }
            } else null
            failure = if (startCode == null) {
                safe("UNVERIFIED/MI/$where", t)
            } else {
                AssertionError(startCode).also { first ->
                    first.stackTrace = t.stackTrace
                    // Fixture.create가 붙인 큐 종료 실패만 정제된 이름으로 옮긴다.
                    for (next in t.suppressed) {
                        val code = next.message
                        if (next is IllegalStateException && code != null &&
                            code.matches(Regex("""MI/queue/[\p{javaJavaIdentifierPart}.]+"""))) {
                            first.addSuppressed(AssertionError(code).also { it.stackTrace = next.stackTrace })
                        }
                    }
                }
            }
        } finally {
            val f = fixture
            if (f != null) {
                f.failure.also { S64cMiDump.stage(f, "driver", "read", it) }?.let { driver ->
                    val first = failure ?: AssertionError("UNVERIFIED/MI/driver")
                    // Fixture.noteFailure가 만든 정제된 예외와 후속 정리 실패만 첨부한다.
                    first.addSuppressed(driver); S64cMiDump.stage(f, "driver", "attached", driver)
                    failure = first
                }
                dumped = try { S64cMiDump.emit(f, "I2") } catch (t: Throwable) { safe("UNVERIFIED/MI/dump", t) }; try {
                    report(f, "I2")
                } catch (t: Throwable) {
                    failure = append(failure, safe("UNVERIFIED/MI/report", t))
                }
            }
            try {
                root?.let { check(it.deleteRecursively()) }
            } catch (t: Throwable) {
                val code = if (failure == null) "FAIL/CLEANUP/failed" else "MI/directoryCleanup"
                failure = append(failure, safe(code, t))
            }
        }
        dumped?.let { failure = append(failure, it) }; failure?.let { throw it }
    }

    private fun safe(where: String, t: Throwable) =
        AssertionError("$where/" + t.javaClass.name).also { it.stackTrace = t.stackTrace }

    private fun append(first: AssertionError?, next: AssertionError): AssertionError =
        first?.also { it.addSuppressed(next) } ?: next

    private fun assertion(f: S64cMiFixture, v: Verdict): AssertionError? {
        if (v.status == Status.PASS) {
            return if (v.attempts == 1 && v.send == Send.FALSE && v.cleanup == Phase.RETURN &&
                f.commands.sendAttempts == 1 && f.commands.sendState == Send.FALSE &&
                f.failure == null && f.rec.problems().isEmpty()) null
            else AssertionError("UNVERIFIED/MI/inconsistentPass")
        }
        val label = if (v.status == Status.FAIL) "FAIL" else "UNVERIFIED"
        return AssertionError("$label duty=${v.duty} code=${v.code} seq=${v.seq} " +
            "attempts=${v.attempts} send=${v.send.name} cleanup=${v.cleanup?.name}")
    }

    /** ②의 PASS는 원 ACK를 받은 한 번의 true 송신과 판정기가 추론한 current=null을 요구한다. */
    private fun queueAssertion(f: S64cMiFixture, v: Verdict): AssertionError? {
        if (v.status == Status.PASS) {
            return if (v.attempts == 1 && v.send == Send.TRUE && v.current == Current.INFERRED_NULL &&
                v.cleanup == Phase.RETURN && f.commands.sendAttempts == 1 && f.commands.sendState == Send.TRUE &&
                f.failure == null && f.rec.problems().isEmpty()) null
            else AssertionError("UNVERIFIED/MI/inconsistentPass")
        }
        val label = if (v.status == Status.FAIL) "FAIL" else "UNVERIFIED"
        return AssertionError("$label duty=${v.duty} code=${v.code} seq=${v.seq} " +
            "attempts=${v.attempts} send=${v.send.name} cleanup=${v.cleanup?.name}")
    }

    private fun report(f: S64cMiFixture, label: String = "I3") {
        val t = f.commands.timing
        fun times(name: String, x: S64cMiCommands.Times?) {
            println("MI/$label $name registerNs=${x?.firstRegisterNs} sentNs=${x?.firstSentNs} " +
                "ackNs=${x?.ackNs} doneNs=${x?.doneNs} generalAppliedNs=${x?.generalAppliedNs} " +
                "krxAppliedNs=${x?.krxAppliedNs} generalTimerNs=${x?.generalTimerNs} " +
                "krxTimerNs=${x?.krxTimerNs} renewalDueNs=${x?.renewalDueNs} limitNs=${x?.conservativeLimitNs}")
        }
        times("original", t.original)
        times("fresh", t.fresh)
        val events = f.rec.prefix().events
        fun ns(kind: Kind) = events.singleOrNull { it.kind == kind }?.ns
        val renewal = events.singleOrNull { it.kind == Kind.PREPARE }?.data as? Renewal
        println("MI/$label ackByNs=${renewal?.ackByNs} t0Ns=${ns(Kind.T0)} holdNs=${ns(Kind.BODY_READ_ENTER)} " +
            "sendNs=${ns(Kind.SEND)} falseNs=${ns(Kind.SENT_FALSE)} signalNs=${ns(Kind.SIGNAL)} " +
            "releaseNs=${ns(Kind.RELEASE)} bodyEndNs=${ns(Kind.BODY_END)}")
        val stop = f.stop
        val reader = f.reader
        println("MI/$label run=${f.pins.run} approval=${f.pins.approval} candidate=${f.pins.candidate} plan=${f.pins.plan} " +
            "renewalSentNs=${t.renewalSentNs} auditEndNs=${t.auditEndNs} marginNs=${t.marginNs} " +
            "attempts=${f.commands.sendAttempts} send=${f.commands.sendState.name} " +
            "reason=${f.commands.stopReason} stop=${stop?.where} stopNs=${stop?.ns} stopAttempts=${stop?.attempts} stopState=${stop?.state?.name} " +
            "reader=${reader?.status?.name} duty=${reader?.duty} code=${reader?.code} seq=${reader?.seq}")
        if (label == "I2") println("MI/I2 parkNs=${ns(Kind.PARK)} preNs=${ns(Kind.PRE)} recheckNs=${ns(Kind.RECHECK)} " +
            "trueNs=${ns(Kind.SENT_TRUE)} doneNs=${ns(Kind.LISTENER_DONE)} queuedNs=${ns(Kind.QUEUED)} " +
            "afterNs=${ns(Kind.AFTER_SIGNAL)} resumeNs=${ns(Kind.RESUME)} cancelNs=${ns(Kind.AT_CANCEL)} " +
            "idleNs=${ns(Kind.IDLE)} foregroundNs=${ns(Kind.FOREGROUND)} followNs=${ns(Kind.FOLLOW)} " +
            "faultNs=${ns(Kind.LOOP_FAULT)}")
    }

    @Test
    fun renewalAckDeniedByLiveIdentity() {
        var root: File? = null
        var fixture: S64cMiFixture? = null
        var failure: AssertionError? = null; var dumped: AssertionError? = null
        var where = "directory"
        try {
            val dir = Files.createTempDirectory("s64c-mi-i1-").toFile()
            root = dir
            where = "ports"
            val scenario = S64cMiAdmission()
            val settlement = S64cMiSettlement()
            where = "start"
            val f = S64cMiFixture.create(dir, scenario, settlement)
            fixture = f
            where = "execute"
            val verdict = runBlocking { S64cMiDump.stage(f, "execute", "enter", null); f.execute().also { S64cMiDump.stage(f, "execute", "done", it) } }.also { S64cMiDump.stage(f, "returned", "done", it) }
            where = "verdict"
            failure = admissionAssertion(f, verdict)
        } catch (t: Throwable) {
            val startCode = if (where == "start" && t is IllegalStateException) {
                t.message?.takeIf {
                    it.matches(Regex("""UNVERIFIED/MI/start/[\p{javaJavaIdentifierPart}.]+"""))
                }
            } else null
            failure = if (startCode == null) {
                safe("UNVERIFIED/MI/$where", t)
            } else {
                AssertionError(startCode).also { it.stackTrace = t.stackTrace }
            }
        } finally {
            val f = fixture
            if (f != null) {
                val prior = (f.scenario as S64cMiAdmission).firstDuty
                if (prior != null) {
                    // 첫 책임을 먼저 보존하고, 봉인 판정(기록 손상 포함)과 정리 결과를 함께 남긴다.
                    val first = AssertionError("FAIL duty=${prior.duty} code=${prior.code} seq=${prior.seq} " +
                        "attempts=${prior.attempts} send=${prior.send.name} prefix=true")
                    failure?.let { first.addSuppressed(it) }
                    failure = first
                }
                f.failure.also { S64cMiDump.stage(f, "driver", "read", it) }?.let { driver ->
                    val first = failure ?: AssertionError("UNVERIFIED/MI/driver")
                    // Fixture.noteFailure가 만든 정제된 예외와 후속 정리 실패만 첨부한다.
                    first.addSuppressed(driver); S64cMiDump.stage(f, "driver", "attached", driver)
                    failure = first
                }
                dumped = try { S64cMiDump.emit(f, "I1") } catch (t: Throwable) { safe("UNVERIFIED/MI/dump", t) }; try {
                    report(f, "I1")
                    val events = f.rec.prefix().events
                    fun ns(k: Kind) = events.singleOrNull { it.kind == k }?.ns
                    println("MI/I1 trueNs=${ns(Kind.SENT_TRUE)} decodeNs=${ns(Kind.DECODE)} " +
                        "listenerNs=${ns(Kind.LISTENER_DONE)} admissionNs=${ns(Kind.ADMISSION)} " +
                        "cancelNs=${ns(Kind.CANCEL)} discardNs=${ns(Kind.DISCARD)} postNs=${ns(Kind.POST)} " +
                        "notifyNs=${ns(Kind.NOTIFY)} issues=${f.rec.problems().size}")
                } catch (t: Throwable) {
                    failure = append(failure, safe("UNVERIFIED/MI/report", t))
                }
            }
            try {
                root?.let { check(it.deleteRecursively()) }
            } catch (t: Throwable) {
                val code = if (failure == null) "FAIL/CLEANUP/failed" else "MI/directoryCleanup"
                failure = append(failure, safe(code, t))
            }
        }
        dumped?.let { failure = append(failure, it) }; failure?.let { throw it }
    }

    private fun admissionAssertion(f: S64cMiFixture, v: Verdict): AssertionError? {
        if (v.status == Status.PASS) {
            return if (v.attempts == 1 && v.send == Send.TRUE && v.current == null && v.cleanup == Phase.RETURN &&
                f.commands.sendAttempts == 1 && f.commands.sendState == Send.TRUE &&
                f.failure == null && f.rec.problems().isEmpty()) null
            else AssertionError("UNVERIFIED/MI/inconsistentPass")
        }
        val label = if (v.status == Status.FAIL) "FAIL" else "UNVERIFIED"
        return AssertionError("$label duty=${v.duty} code=${v.code} seq=${v.seq} " +
            "attempts=${v.attempts} send=${v.send.name} cleanup=${v.cleanup?.name}")
    }
}
