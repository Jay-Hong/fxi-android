package com.jay.fxi.budget

import com.jay.fxi.data.graph.GraphKey
import com.jay.fxi.data.graph.GraphRequestSource
import com.jay.fxi.data.graph.GraphTabRecoveryDemand
import com.jay.fxi.data.remote.TopicSessionFence
import com.jay.fxi.data.remote.TopicUseLifetime
import java.util.IdentityHashMap
import kotlinx.coroutines.delay

/** I1 전용. 운영 상태 쓰기·store read·grant pull·새 capture를 하지 않는 a3 판독기. */
internal class S64cI1D18(
    private val row: String,
    val t0: Long,
    private val rowDeadline: Long,
    private val readMain: suspend () -> MainRead,
    private val readExternal: () -> ExternalRead,
    private val nanoTime: () -> Long = System::nanoTime,
    private val evidenceNanoTime: () -> Long = System::nanoTime,
    private val emitLine: (String) -> Unit = { line ->
        val out = System.out
        out.println(line)
        if (out.checkError()) throw java.io.IOException("evidence(D18):stdout-error")
    }
) {
    data class Budget(val key: Any, val scope: Any?, val tab: String, val rounds: Int,
        val rung: Int, val deadline: Any?, val stop: Any?, val round: Any?)
    data class MainRead(
        val entered: Long, val ended: Long, val source: GraphRequestSource,
        val context: Any, val key: GraphKey, val online200At: Any?,
        val demand: GraphTabRecoveryDemand, val tabs: Map<Any, Any>, val budgets: List<Budget>
    ) {
        // 변이는 이 predicate의 conjunct 하나에만 적용한다. oracle은 아래에서 따로 판독한다.
        fun settled(): Boolean = demand == GraphTabRecoveryDemand.None && tabs.isEmpty() && budgets.isEmpty()
    }
    data class ExternalRead(val fence: TopicSessionFence, val lifetime: TopicUseLifetime,
        val bodies: List<Pair<SendRecorder.Exchange, Long?>>)
    data class Cycle(val first: MainRead, val outside: ExternalRead, val second: MainRead,
        val lastOutside: ExternalRead, val completed: Long, val stable: Boolean) {
        val a: Long get() = first.entered
        fun settled(): Boolean = stable && first.settled() && second.settled() &&
            outside.bodies.all { it.second != null } && lastOutside.bodies.all { it.second != null }
    }
    val cycles = mutableListOf<Cycle>()
    data class ReadEvidence(val sequence: Int, val cycle: Int?, val stage: String,
        var startedAt: Long? = null, var endedAt: Long? = null,
        var value: Any? = null, var succeeded: Boolean = false, var failure: Throwable? = null)
    data class FailureEvidence(val cycle: Int?, val stage: String, val caughtAt: Long?,
        val failure: Throwable)
    data class EmissionEvidence(val label: String, var succeeded: Boolean = false,
        var failure: Throwable? = null)
    val reads = mutableListOf<ReadEvidence>()
    val failures = mutableListOf<FailureEvidence>()
    val emissions = mutableListOf<EmissionEvidence>()
    private val evidenceErrors = mutableListOf<Throwable>()
    private var currentCycle: Int? = null
    private var currentStage = "run-entry"

    private fun remember(failure: Throwable) {
        if (evidenceErrors.none { it === failure }) evidenceErrors += failure
    }
    private fun stamp(stage: String): Long? = try {
        evidenceNanoTime()
    } catch (failure: Throwable) {
        failures += FailureEvidence(currentCycle, "evidence-clock/$stage", null, failure)
        remember(failure)
        null
    }
    // inline lambda는 suspend 호출을 원 호출자의 suspend 문맥에서 그대로 실행한다.
    private inline fun <T> read(stage: String, action: () -> T): T {
        currentStage = stage
        val item = ReadEvidence(reads.size, currentCycle, stage)
        reads += item
        item.startedAt = stamp("$stage/start")
        try {
            val value = action()
            item.value = value
            item.succeeded = true
            item.endedAt = stamp("$stage/end")
            return value
        } catch (failure: Throwable) {
            item.failure = failure
            item.endedAt = stamp("$stage/failure")
            throw failure
        }
    }
    private fun emit(label: String, format: () -> String) {
        val item = EmissionEvidence(label)
        emissions += item
        try {
            emitLine(format())
            item.succeeded = true
        } catch (failure: Throwable) {
            item.failure = failure
            remember(failure)
            failures += FailureEvidence(currentCycle, "emit/$label", stamp("emit/$label"), failure)
        }
    }
    private val ids = IdentityHashMap<Any, Int>()
    private fun id(value: Any): Int = ids[value] ?: (ids.size + 1).also { ids[value] = it }
    var branch = "UNKNOWN"
        private set
    var classification = "PRECONDITION"
        private set
    val reasons = mutableListOf<String>()
    var settledAt: Long? = null
        private set
    var quietNominalEnd: Long? = null
        private set
    var quietActualEnd: Long? = null
        private set
    val settleDeadline = minOf(rowDeadline, t0 + 10_000_000_000L)

    private fun sameBodies(a: ExternalRead, b: ExternalRead): Boolean =
        a.bodies.size == b.bodies.size && a.bodies.zip(b.bodies).all { (x, y) -> x.first === y.first }
    private fun sameIdentity(a: MainRead, b: MainRead): Boolean =
        a.source == b.source && a.context == b.context && a.key == b.key
    private fun linked(a: MainRead, b: ExternalRead): Boolean =
        a.source.fence == b.fence && a.source.lifetime == b.lifetime
    private suspend fun cycle(): Cycle {
        currentCycle = cycles.size
        currentStage = "cycle-cap"
        if (cycles.size >= 1000) reject("OBSERVATION_FAILURE", "observation(D18-ON-settle):$row/read-count-cap")
        val first = read("first") { readMain() }
        val outside = read("outside") { readExternal() }
        val second = read("second") { readMain() }
        val last = read("last") { readExternal() }
        val b = read("nanoTime") { nanoTime() }
        currentStage = "cycle-stability"
        return Cycle(first, outside, second, last, b,
            sameIdentity(first, second) && linked(first, outside) && linked(second, last) &&
                outside.fence == last.fence && outside.lifetime == last.lifetime && sameBodies(outside, last))
            .also { cycles += it; onA2Cycle?.invoke(cycles.size, it) }
    }
    private fun reject(kind: String, first: String): Nothing {
        classification = kind
        reasons += first
        throw AssertionError(first)
    }
    private fun gap(previous: Cycle, current: Cycle) {
        currentStage = "gap"
        if (current.completed - previous.a > 250_000_000L)
            reject("OBSERVATION_FAILURE", "observation(D18-ON-settle):$row/cycle-gap-over-250ms")
    }
    private fun oracle(c: Cycle) {
        currentStage = "oracle"
        // 독립 Main/외부 cycle이며 settled()를 재사용하지 않는다. 빈 map과 실제 budget 필드를 보존한다.
        if (!c.stable || c.first.demand != GraphTabRecoveryDemand.None ||
            c.second.demand != GraphTabRecoveryDemand.None || c.first.tabs.isNotEmpty() ||
            c.second.tabs.isNotEmpty() || c.outside.bodies.any { it.second == null } ||
            c.lastOutside.bodies.any { it.second == null })
            reject("U_VIOLATION", "contract(D18-ON-settle):$row/settle-entry")
        if (c.first.budgets.isNotEmpty() || c.second.budgets.isNotEmpty())
            reject("U_VIOLATION", "contract(D18-ON-settle):$row/recoveryBudgets")
    }
    private fun quietCheck(previous: Cycle, c: Cycle, baseline: ExternalRead, initial: MainRead) {
        gap(previous, c)
        currentStage = "quiet-inventory-or-identity"
        if (!sameBodies(baseline, c.outside) || !sameBodies(baseline, c.lastOutside) ||
            !sameIdentity(initial, c.first) || !sameIdentity(initial, c.second))
            reject("U_VIOLATION", "contract(D18-ON-settle):$row/quiet-inventory-or-identity")
        oracle(c)
        currentStage = "row-deadline"
        if (c.completed > rowDeadline)
            reject("U_VIOLATION", "contract(D18-ON-settle):$row/row-deadline")
    }
    suspend fun run(lifecycleLine: (() -> String)? = null) {
        var primary: Throwable? = null
        try {
            var c = cycle()
            branch = if (c.first.online200At == null) "U" else "CONFIRMED"
            currentStage = "settle-predicate"
            while (!c.settled()) {
                if (read("settle-nanoTime") { nanoTime() } >= settleDeadline)
                    reject("U_VIOLATION", "contract(D18-ON-settle):$row/settle-deadline")
                currentStage = "settle-delay"
                delay(20)
                c = cycle()
                currentStage = "settle-predicate"
            }
            currentStage = "settle-deadline"
            if (c.completed > settleDeadline)
                reject("U_VIOLATION", "contract(D18-ON-settle):$row/settle-deadline")
            settledAt = c.completed
            val baseline = c.lastOutside
            val initial = c.second
            val nominal = c.completed + 3_500_000_000L
            quietNominalEnd = nominal
            // 첫 quiet 대기 이전에 predicate 밖의 별도 oracle cycle을 읽는다.
            var previous = c
            c = cycle()
            quietCheck(previous, c, baseline, initial)
            previous = c
            while (c.completed < nominal) {
                val left = nominal - read("quiet-nanoTime") { nanoTime() }
                currentStage = "quiet-delay"
                if (left > 0) delay(minOf(100L, (left + 999_999L) / 1_000_000L))
                c = cycle()
                quietCheck(previous, c, baseline, initial)
                previous = c
            }
            // nominal을 처음 넘긴 cycle 뒤 별도 quiet-end cycle. baseline/기한 재설정0.
            val end = cycle()
            quietCheck(previous, end, baseline, initial)
            quietActualEnd = end.completed
            classification = if (branch == "U") "U_OBSERVED_PENDING_LOSSLESS" else "CONFIRMED_OBSERVED"
            reasons += "PENDING_EVIDENCE:quiet-lossless-events-or-invariant"
        } catch (failure: Throwable) {
            primary = failure
            failures += FailureEvidence(currentCycle, currentStage, stamp("run-failure"), failure)
            if (reasons.isEmpty()) {
                classification = if (branch == "U") "UNDECIDABLE_AFTER_U" else "OBSERVATION_FAILURE"
                reasons += failure.javaClass.simpleName
            }
            throw failure
        } finally {
            try {
                dump()
            } catch (secondary: Throwable) {
                // 개별 줄 밖의 배출 준비 실패도 원 실패를 덮지 않는다.
                remember(secondary)
                failures += FailureEvidence(currentCycle, "dump", stamp("dump-failure"), secondary)
            }
            if (lifecycleLine != null) emit("lifecycle", lifecycleLine)
            val finalFailure = primary ?: evidenceErrors.firstOrNull()
            if (finalFailure != null) {
                for (secondary in evidenceErrors)
                    if (secondary !== finalFailure && finalFailure.suppressed.none { it === secondary })
                        finalFailure.addSuppressed(secondary)
                if (primary == null) throw finalFailure
            }
        }
    }

    var onA2Cycle: ((Int, Cycle) -> Unit)? = null

    private fun dump() {
        // 원 객체/credential은 메모리에만 보존. 출력은 row-local ID·시각·구조화 값뿐이다.
        emit("summary") { "S64C-I1 D18 row=$row branch=$branch final=$classification t0=$t0 Drow=$rowDeadline Dsettle=$settleDeadline settledAt=$settledAt nominal=$quietNominalEnd actual=$quietActualEnd reasons=$reasons" }
        for ((n, x) in cycles.withIndex()) {
            for ((part, m) in listOf("first" to x.first, "second" to x.second)) {
                emit("cycle/$n/$part") { "S64C-I1 D18 row=$row cycle=$n part=$part a=${m.entered} b=${m.ended} source=${id(m.source)} context=${id(m.context)} key=${id(m.key)} online=${m.online200At != null} demand=${m.demand} tabs=${m.tabs.keys.map(::id)} budgets=${m.budgets.map { listOf(id(it.key), it.scope?.let(::id), it.tab, it.rounds, it.rung, it.deadline, it.stop?.javaClass?.simpleName, it.round?.let(::id)) }}" }
            }
            emit("cycle/$n/end") { "S64C-I1 D18 row=$row cycle=$n completed=${x.completed} stable=${x.stable} outside=${x.outside.bodies.map { id(it.first) to it.second }} last=${x.lastOutside.bodies.map { id(it.first) to it.second }}" }
        }
        for (x in reads) {
            val status = if (x.succeeded) "SUCCESS" else if (x.failure != null) "FAILURE" else "IN_PROGRESS"
            emit("read/${x.sequence}/status") { "S64C-I1 D18 read row=$row cycle=${x.cycle} seq=${x.sequence} stage=${x.stage} started=${x.startedAt} ended=${x.endedAt} status=$status errorType=${x.failure?.javaClass?.name}" }
            when (val value = x.value) {
                is MainRead -> emit("read/${x.sequence}/main") { "S64C-I1 D18 read-main row=$row cycle=${x.cycle} seq=${x.sequence} a=${value.entered} b=${value.ended} source=${id(value.source)} context=${id(value.context)} key=${id(value.key)} online=${value.online200At != null} demand=${value.demand} tabs=${value.tabs.keys.map(::id)} budgets=${value.budgets.map { listOf(id(it.key), it.scope?.let(::id), it.tab, it.rounds, it.rung, it.deadline, it.stop?.javaClass?.simpleName, it.round?.let(::id)) }}" }
                is ExternalRead -> emit("read/${x.sequence}/external") { "S64C-I1 D18 read-external row=$row cycle=${x.cycle} seq=${x.sequence} fence=${id(value.fence)} lifetime=${id(value.lifetime)} bodies=${value.bodies.map { id(it.first) to it.second }}" }
                is Long -> emit("read/${x.sequence}/nanoTime") { "S64C-I1 D18 read-nanoTime row=$row cycle=${x.cycle} seq=${x.sequence} value=$value" }
            }
        }
        // emit 자체가 failures를 추가할 수 있으므로 고정 사본을 순회한다.
        for ((n, x) in failures.toList().withIndex())
            emit("failure/$n") { "S64C-I1 D18 failure row=$row cycle=${x.cycle} stage=${x.stage} caught=${x.caughtAt} errorType=${x.failure.javaClass.name}" }
        emit("evidence-status") { "S64C-I1 D18 evidence row=$row reads=${reads.size} cycles=${cycles.size} errors=${evidenceErrors.size} emissionFailures=${emissions.count { it.failure != null }}" }
    }
}
