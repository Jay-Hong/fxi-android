package com.jay.fxi.budget

import com.jay.fxi.budget.S64cMiEvidence.Pin
import com.jay.fxi.budget.S64cMiEvidence.Site
import com.jay.fxi.data.remote.TopicSubscribeCommand
import java.io.DataInputStream
import java.io.File
import java.lang.reflect.Modifier
import java.security.MessageDigest
import kotlin.coroutines.Continuation
import kotlinx.coroutines.Job

/** V1 문서 자체의 승인은 외부 계획의 책임이다. worker는 한 파일의 한 사본만 사용한다. */
internal class S64cMiPins private constructor(
    val site: Site, val run: Int, val approval: String, val candidate: String, val plan: String
) {
    companion object {
        private const val ENV = "S64C_MI_PINS"
        private const val REMOTE = "com.jay.fxi.data.remote."
        private const val ENT = "com.jay.fxi.data.entitlements."
        private const val BT = "com.jay.fxi.budget."
        private const val T = REMOTE + "TopicSessionCoordinator"
        private const val C = REMOTE + "TopicSubscribeCommand"
        private const val SOCKETS = BT + "S64cMiSockets"
        private const val ATTEMPT = BT + "S64cMiCommands\$AttemptRecorder"
        private const val TIMEOUT = "kotlinx.coroutines.TimeoutCoroutine"
        private const val REF = "kotlin.jvm.internal.Ref\$ObjectRef"
        private val common = setOf(Pin.LOAD_SHA, Pin.LINES, Pin.CALL_SITES, Pin.LAMBDA_BRIDGE, Pin.CAPTURE)
        private val hex = Regex("[0-9a-f]{64}")
        private val channel = setOf("channels.BufferedChannel", "channels.ChannelSegment",
            "channels.BufferedChannelKt", "channels.BufferedChannel\$BufferedChannelIterator",
            "internal.Segment", "internal.ConcurrentLinkedListNode", "internal.Symbol")
            .map { "kotlinx.coroutines.$it" }

        private fun sha(bytes: ByteArray) = MessageDigest.getInstance("SHA-256")
            .digest(bytes).joinToString("") { "%02x".format(it) }

        /** 절대 경로의 basename도 승인 문서의 SHA여야 한다. 누락·불일치는 fixture 생성 전 실패한다. */
        fun load(site: Site): S64cMiPins = try {
            val file = File(checkNotNull(System.getenv(ENV)))
            check(file.isAbsolute && file.extension == "mi" && hex.matches(file.nameWithoutExtension))
            check(file.isFile && file.canonicalFile == file && file.length() in 1L..1048576L)
            val bytes = file.inputStream().use { it.readNBytes(1_048_577) }
            check(bytes.size in 1..1_048_576)
            val digest = sha(bytes)
            check(file.name == "$digest.mi" && bytes.last() == 10.toByte())
            check(bytes.all { it.toInt() in 32..126 || it.toInt() in 9..10 })
            val rows = bytes.toString(Charsets.US_ASCII).dropLast(1).split('\n').map { line ->
                line.split('\t').also { row -> check(row.none { it.isBlank() || it.trim() != it }) }
            }
            val h = rows.first()
            check(h.size == 6 && h[0] == "MI-V2" && h[1] == site.name && h[2].toInt() > 0)
            val runtime = listOf("java.vendor", "java.runtime.name", "java.runtime.version", "java.vm.name", "java.vm.version", "os.arch").joinToString("|") { checkNotNull(System.getProperty(it)) }
            check(h[3] == runtime && hex.matches(h[4]) && hex.matches(h[5]))
            S64cMiPins(site, h[2].toInt(), digest, h[4], h[5]).apply { read(rows.drop(1)) }
        } catch (t: Throwable) {
            throw IllegalStateException("UNVERIFIED/PINS/input").also { it.stackTrace = t.stackTrace }
        }
    }

    private class Image(val type: Class<*>, val bytes: ByteArray)
    private data class CallTarget(val owner: String?, val name: String, val descriptor: String,
        val bootstrap: Int? = null)
    private class Step(val owner: String, val method: String, val descriptor: String,
        val pcs: List<Int>, val opcode: Int, val line: Int) {
        val isResume get() = line == -1
        fun matches(frame: StackTraceElement) = frame.className == owner &&
            frame.methodName == method && frame.lineNumber == line
    }
    private class Fields(val type: String, val admission: String, val before: String)
    private val images = linkedMapOf<String, Image>()
    private val paths = linkedMapOf<String, MutableList<List<Step>>>()
    private val fields = linkedMapOf<String, Fields>()
    private val reviews = linkedMapOf<Pin, String>()
    private val settings = linkedMapOf<String, String>()
    val reviewed get() = reviews.keys.toSet()
    fun reviewId(key: Pin): String = reviews.getValue(key)
    fun setting(key: String): String = settings.getValue(key)
    fun type(name: String): Class<*> = images.getValue(name).type
    fun requireClass(actual: Class<*>) { check(type(actual.name) === actual) }

    private fun read(rows: List<List<String>>) {
        val steps = linkedMapOf<String, Step>()
        val used = mutableSetOf<String>()
        for (r in rows) when (r[0]) {
            "CLASS" -> {
                check(r.size == 4 && r[1] !in images && hex.matches(r[3]))
                val name = r[1]
                val c = Class.forName(name, false, javaClass.classLoader)
                val domain = checkNotNull(c.protectionDomain)
                val location = checkNotNull(checkNotNull(domain.codeSource).location)
                check(c.name == name && location.protocol == "file" && location.toExternalForm() == r[2])
                val resource = name.replace('.', '/') + ".class"
                val url = checkNotNull(c.getResource("/$resource"))
                val expected = if (r[2].endsWith("/")) r[2] + resource else "jar:" + r[2] + "!/" + resource
                check(url.toExternalForm() == expected)
                check(checkNotNull(c.classLoader).getResources(resource).toList().single().toExternalForm() == expected)
                val bytes = url.openStream().use { it.readBytes() }
                check(sha(bytes) == r[3])
                images[name] = Image(c, bytes)
            }
            "STEP", "RESUME" -> {
                check(r.size == 8 && r[1] !in steps)
                val resume = r[0] == "RESUME"
                if (resume) {
                    check(r[3] == "invokeSuspend" && r[4] == "(Ljava/lang/Object;)Ljava/lang/Object;")
                    check(r[7] == "NO_LNT")
                }
                val pcs = r[5].split(',').map { it.toInt() }
                check(pcs.first() >= 0 && (!resume || pcs.size == 1))
                for (i in 1 until pcs.size) check(pcs[i - 1] < pcs[i])
                val line = if (resume) -1 else r[7].toInt().also { check(it > 0) }
                val step = Step(r[2], r[3], r[4], pcs, r[6].toInt(), line)
                check(step.opcode in 182..186)
                steps[r[1]] = step
            }
            "FIELDS" -> {
                check(r.size == 5 && r[1] in setOf("admitAnswer", "onAcknowledged") && r[1] !in fields)
                check(r[3] != r[4])
                fields[r[1]] = Fields(r[2], r[3], r[4])
            }
            "REVIEW" -> {
                check(r.size == 3 && hex.matches(r[2]))
                check(reviews.put(Pin.valueOf(r[1]), r[2]) == null)
            }
            "SET" -> check(r.size == 3 && settings.put(r[1], r[2]) == null)
            "PATH" -> check(r.size >= 4)
            else -> error("PINS/row")
        }
        check(reviews.keys == if (site == Site.I2) Pin.entries.toSet() else common)
        val mandatory = setOf(T, C, REMOTE + "TopicTransport", REMOTE + "TopicRuntime",
            REMOTE + "TopicRuntimeFactory", REMOTE + "TopicFrameDecoder", ENT + "TopicGrantDeliverer",
            ENT + "PremiumAccessCoordinator", ENT + "SnapshotTopicUseAuthority",
            SOCKETS, SOCKETS + "\$RecordingSocket", SOCKETS + "\$ClientListener", SOCKETS + "\$ServerListener",
            ATTEMPT, TIMEOUT, REF, "kotlinx.coroutines.internal.ScopeCoroutine",
            BT + "S64cMiFixture", BT + "S64cMiCommands", BT + "S64cMiPins", BT + "S64cMiSettlement",
            BT + "S64cMiFixture\$LiveReader", BT + "S64cMiFixture\$SnapshotReader",
            BT + "S64cMiRecorder", BT + "S64cMiAudit", BT + "S64cI2Wire", BT + "S64cMiEvidence",
            BT + "S64cMiReader", BT + "S64cRigHooks")
        check(images.keys.containsAll(mandatory) && fields.size == 2)
        check(images.keys.any { it.startsWith(C + "\$awaitAnswer\$") })
        check(images.keys.any { it.startsWith(T + "\$startCommand\$") })
        check(images.keys.any { it.startsWith(BT + "S64cMiFixture\$startRuntime\$") })
        if (site == Site.I2) {
            check(images.keys.containsAll(channel))
            for (key in listOf("coroutines", "dispatcher", "reader", "layout")) setting(key)
            type(setting("dispatcher"))
            type(setting("reader"))
        }
        for (f in fields.values) if (f.type != "indy") type(f.type)
        val resumeTargets = mutableMapOf<Step, CallTarget>()
        for (r in rows.filter { it[0] == "PATH" }) {
            val path = r.drop(2).map { used += it; steps.getValue(it) }
            for ((i, step) in path.withIndex()) if (step.isResume) {
                check(r[1] == "discard" || (site == Site.I1 && r[1] in setOf("live", "authority", "cancel")))
                check(i > 0 && i == path.lastIndex - 1 && path.last().isResumeWith())
                val inner = path[i - 1]
                check(!inner.isResume)
                val target = CallTarget(inner.owner.replace('.', '/'), inner.method, inner.descriptor)
                check(resumeTargets.getOrPut(step) { target } == target)
            }
            val alternatives = paths.getOrPut(r[1]) { mutableListOf() }
            check(alternatives.none { other ->
                other.zip(path).all { (a, b) -> a.owner == b.owner && a.method == b.method && a.line == b.line }
            })
            alternatives += path
        }
        check(steps.keys == used)
        for ((name, group) in steps.values.groupBy { it.owner }) {
            checkCode(images.getValue(name).bytes, group, resumeTargets)
        }
        val commonPaths = setOf("probe", "typed", "discard", "cancel")
        check(paths.keys == if (site == Site.I1) commonPaths + setOf("live", "authority") else commonPaths)
        if (site == Site.I1) {
            for (key in listOf("live", "authority", "cancel")) for (p in paths.getValue(key)) {
                val at = p.indexOfFirst { it.owner == T && it.method == "admitsAnswer" }
                check(at > 0 && p[at].line == (if (key == "authority") 2548 else 2545))
                if (key == "live") check(p[at - 1].at(T, "enforceLiveIdentity", 2516))
                if (key == "authority") check(p[at - 1].at(ENT + "SnapshotTopicUseAuthority", "admits", 180))
                val admit = p.indexOfFirst { it.at(C, "admit", 413) }
                check(admit > at + 1 && p.subList(at + 1, admit).count { it.line == 3718 } == 1)
                check(p.size == admit + 6)
                check(p[admit + 1].at(C, "settle", 805) && p[admit + 2].at(C, "drive", 565))
                check(p[admit + 3].at(C, "access\$drive", 262))
                check(p[admit + 4].isResume && p[admit + 4].owner == C + "\$drive\$1")
                check(p.last().isResumeWith())
            }
        }
        for (key in listOf("probe", "typed")) for (p in paths.getValue(key)) {
            check(p.first().owner.startsWith(BT + "S64cRigHooks\$") && p.first().method == "nowMillis")
            check(p[1].at(C, "register", 723))
            val drive = if (key == "typed") 2 else 3
            if (drive == 3) check(p[2].owner == C && p[2].method == "register\$default")
            check(p[drive].at(C, "drive", if (drive == 2) 520 else 499))
        }
        for (p in paths.getValue("discard")) {
            check(p.size == 5 && p[0].owner == ATTEMPT && p[0].method == "discard")
            check(p[1].at(C, "releaseKrxAttempt", 351) && p[2].at(C, "run", 429))
            check(p[3].method == "invokeSuspend")
            if (p[3].isResume) check(p[3].owner == C + "\$run\$1")
            else {
                val prefix = T + "\$startCommand\$"
                check(p[3].owner.startsWith(prefix) && p[3].owner.removePrefix(prefix).matches(Regex("[0-9]+")))
            }
            check(p[4].isResumeWith())
        }
        for (p in paths.getValue("cancel")) {
            check(p[0].owner == SOCKETS + "\$RecordingSocket" && p[0].method == "cancel")
            check(p[1].at(REMOTE + "TopicTransport", "cancel", 206) && p[2].at(T, "end", 4928))
            if (site == Site.I1) {
                check(p[3].at(T, "retireIdentity", 2604) && p[4].at(T, "enforceLiveIdentity", 2517))
                check(p[5].at(T, "admitsAnswer", 2545))
            } else {
                check(p[3].at(T, "reconsider", 2686) && p[4].at(T, "dispatch", 2147) && p[5].at(T, "handle", 2008))
                val i = if (p[6].owner == T && p[6].method == "access\$handle") 7 else 6
                check(p.size == i + 2 && p[i].method == "invokeSuspend" && p[i].owner == T + "\$start\$1")
                check(p.last().isResumeWith())
            }
        }
    }

    private fun Step.isResumeWith() =
        owner == "kotlin.coroutines.jvm.internal.BaseContinuationImpl" && method == "resumeWith"

    private fun Step.at(c: String, m: String, n: Int) = owner == c && method == m && line == n

    private fun instructionStarts(code: ByteArray): Set<Int> {
        val bytes = java.nio.ByteBuffer.wrap(code)
        val starts = mutableSetOf<Int>()
        var pc = 0
        while (pc < code.size) {
            starts += pc
            val opcode = code[pc].toInt() and 255
            val next = when (opcode) {
                16, 18, in 21..25, in 54..58, 169, 188 -> pc + 2L
                17, 19, 20, 132, in 153..168, in 178..184, 187, 189, 192, 193, 198, 199 -> pc + 3L
                197 -> pc + 4L
                185, 186, 200, 201 -> pc + 5L
                170, 171 -> {
                    val start = (pc + 4) and -4
                    if (opcode == 170) {
                        val count = bytes.getInt(start + 8).toLong() - bytes.getInt(start + 4) + 1
                        check(count > 0)
                        start + 12L + 4L * count
                    } else {
                        val count = bytes.getInt(start + 4)
                        check(count >= 0)
                        start + 8L + 8L * count
                    }
                }
                196 -> when (code[pc + 1].toInt() and 255) {
                    132 -> pc + 6L
                    in 21..25, in 54..58, 169 -> pc + 4L
                    else -> error("PINS/wide")
                }
                in 0..201 -> pc + 1L
                else -> error("PINS/opcode")
            }
            check(next in (pc + 1L)..code.size.toLong())
            pc = next.toInt()
        }
        return starts
    }

    /** 같은 메서드의 호출 대상을 CP 번호가 아닌 값으로 비교한다. 복제의 제어 흐름·동등성은 F3p-B와 V1에서 확인한다. */
    private fun checkCode(bytes: ByteArray, wanted: List<Step>, resumeTargets: Map<Step, CallTarget>) {
        val input = DataInputStream(bytes.inputStream())
        fun DataInputStream.u2() = readUnsignedShort()
        fun DataInputStream.skipExact(n: Int) { check(n >= 0 && skipBytes(n) == n) }
        check(input.readInt() == 0xcafebabe.toInt())
        input.skipExact(4)
        val utf = arrayOfNulls<String>(input.u2())
        val tags = IntArray(utf.size)
        val first = IntArray(utf.size)
        val second = IntArray(utf.size)
        var i = 1
        while (i < utf.size) {
            tags[i] = input.readUnsignedByte()
            when (tags[i]) {
                1 -> utf[i] = input.readUTF()
                7 -> first[i] = input.u2()
                10, 11, 12, 18 -> {
                    first[i] = input.u2()
                    second[i] = input.u2()
                }
                3, 4, 9, 17 -> input.skipExact(4)
                5, 6 -> {
                    check(i + 1 < utf.size)
                    input.skipExact(8)
                    i++
                }
                8, 16, 19, 20 -> input.skipExact(2)
                15 -> input.skipExact(3)
                else -> error("PINS/cp")
            }
            i++
        }
        fun target(op: Int, ref: Int): CallTarget {
            val tag = tags[ref]
            check(when (op) {
                182 -> tag == 10
                183, 184 -> tag == 10 || tag == 11
                185 -> tag == 11
                186 -> tag == 18
                else -> false
            })
            val nt = second[ref]
            check(tags[nt] == 12)
            val name = checkNotNull(utf[first[nt]])
            val desc = checkNotNull(utf[second[nt]])
            // 동일 class 안에서 indy는 BootstrapMethods 인덱스와 호출부 이름·descriptor로 식별한다.
            val ownerOrBootstrap = first[ref]
            if (tag == 18) return CallTarget(null, name, desc, ownerOrBootstrap)
            check(tags[ownerOrBootstrap] == 7)
            return CallTarget(checkNotNull(utf[first[ownerOrBootstrap]]), name, desc)
        }
        input.skipExact(6)
        input.skipExact(input.u2() * 2)
        repeat(input.u2()) {
            input.skipExact(6)
            repeat(input.u2()) { input.u2(); input.skipExact(input.readInt()) }
        }
        val found = mutableSetOf<Step>()
        repeat(input.u2()) {
            input.u2()
            val method = utf[input.u2()]
            val descriptor = utf[input.u2()]
            val required = wanted.filter { it.method == method && it.descriptor == descriptor }
            repeat(input.u2()) {
                val name = utf[input.u2()]
                val size = input.readInt()
                if (name != "Code" || required.isEmpty()) input.skipExact(size)
                else {
                    check(size in 0..input.available())
                    val body = DataInputStream(input.readNBytes(size).inputStream())
                    body.skipExact(4)
                    val length = body.readInt()
                    check(length in 1..65535 && length <= body.available())
                    val code = body.readNBytes(length)
                    val starts = instructionStarts(code)
                    val operands = java.nio.ByteBuffer.wrap(code)
                    val calls = mutableMapOf<Int, CallTarget>()
                    for (pc in starts) {
                        val op = code[pc].toInt() and 255
                        if (op in 182..186) calls[pc] = target(op, operands.getShort(pc + 1).toInt() and 65535)
                    }
                    body.skipExact(8 * body.u2())
                    // Kotlin 산출물은 같은 시작 BCI에 서로 다른 행을 붙이기도 한다(이 빌드의 C.register BCI 28: 725·726).
                    // 모두 모으고, 승인 STEP을 지배하는 시작 BCI의 행이 정확히 하나일 때만 인정한다.
                    val lines = java.util.TreeMap<Int, MutableSet<Int>>()
                    var hasLnt = false
                    repeat(body.u2()) {
                        val attr = utf[body.u2()]
                        val n = body.readInt()
                        if (attr != "LineNumberTable") body.skipExact(n)
                        else {
                            hasLnt = true
                            check(n in 2..body.available())
                            val table = DataInputStream(body.readNBytes(n).inputStream())
                            val count = table.u2()
                            check(n == 2 + 4 * count)
                            repeat(count) {
                                val pc = table.u2()
                                val line = table.u2()
                                check(pc in starts)
                                lines.getOrPut(pc) { mutableSetOf() }.add(line)
                            }
                        }
                    }
                    check(body.available() == 0)
                    for (step in required) {
                        if (step.isResume) check(!hasLnt)
                        for (pc in step.pcs) {
                            check(pc in starts && (code[pc].toInt() and 255) == step.opcode)
                        }
                        val expected = if (step.isResume) resumeTargets.getValue(step)
                            else calls.getValue(step.pcs.first())
                        val line = setOf(step.line)
                        // 전수 검색은 opcode로 좁히지 않는다. RESUME은 행과 무관하게 메서드 전체에서 유일해야 한다.
                        val matching = calls.filter { (pc, call) ->
                            call == expected && (step.isResume || lines.floorEntry(pc)?.value?.contains(step.line) == true)
                        }.keys
                        check(matching == step.pcs.toSet())
                        if (!step.isResume) check(step.pcs.all { lines.floorEntry(it)?.value == line })
                        check(found.add(step))
                    }
                }
            }
        }
        repeat(input.u2()) {
            checkNotNull(utf[input.u2()])
            input.skipExact(input.readInt())
        }
        check(input.available() == 0 && found.size == wanted.size)
    }

    /** 한 스택의 시작에서만 대조한다. Thread.getStackTrace 외의 프레임은 건너뛰지 않는다. */
    fun path(key: String, frames: Array<StackTraceElement>): List<StackTraceElement> {
        val actual = frames.toList().let {
            if (it.first().className == "java.lang.Thread" && it.first().methodName == "getStackTrace") it.drop(1) else it
        }
        val match = paths.getValue(key).single { p ->
            actual.size >= p.size && p.indices.all { p[it].matches(actual[it]) }
        }
        return actual.take(match.size)
    }

    fun register(frames: Array<StackTraceElement>): Boolean? {
        if (frames.none { it.className == C && it.methodName == "register" }) return null
        val typed = frames.any { it.className == C && it.methodName == "drive" && it.lineNumber == 520 }
        path(if (typed) "typed" else "probe", frames)
        return typed
    }

    fun discard(frames: Array<StackTraceElement>): List<String> {
        path("discard", frames)
        return listOf("discard", "releaseKrxAttempt", "run429")
    }

    fun requireOwner(observed: Job?, owner: Job) {
        if (observed === owner) return
        val child = checkNotNull(observed)
        check(child.javaClass === type(TIMEOUT))
        val continuation = S64cAssembly.field(child, "uCont") as Continuation<*>
        requireClass(continuation.javaClass)
        check(continuation.context[Job] === owner)
    }

    /** 같은 admission을 잡는 두 함수의 캡처를 직접 읽는다. 생성된 indy 이름의 실행별 번호로 고르지 않는다. */
    fun beforeCell(command: TopicSubscribeCommand, admission: Any): Any {
        requireClass(command.javaClass)
        fun refs(fn: Any) = fn.javaClass.declaredFields.filterNot { Modifier.isStatic(it.modifiers) }
            .mapNotNull { S64cAssembly.field(fn, it.name) }.filter { it.javaClass === type(REF) }
        fun captured(name: String): Pair<Any, Any> {
            val fn = checkNotNull(S64cAssembly.field(command, name))
            val spec = fields.getValue(name)
            val c = fn.javaClass
            if (spec.type == "indy") {
                check(c.isSynthetic && c.name.startsWith(T + "\$\$Lambda") &&
                    Class::class.java.getMethod("isHidden").invoke(c) == true &&
                    Class::class.java.getMethod("getNestHost").invoke(c) === type(T))
            } else check(c === type(spec.type))
            val read = checkNotNull(S64cAssembly.field(fn, spec.admission))
            val before = checkNotNull(S64cAssembly.field(fn, spec.before))
            check(read !== before && read.javaClass === type(REF) && before.javaClass === type(REF))
            check(S64cAssembly.field(read, "element") === admission)
            return read to before
        }
        val a = captured("admitAnswer")
        val b = captured("onAcknowledged")
        check(a.first === b.first && a.second === b.second)
        val left = refs(checkNotNull(S64cAssembly.field(command, "admitAnswer")))
        val right = refs(checkNotNull(S64cAssembly.field(command, "onAcknowledged")))
        val other = command.javaClass.declaredFields.filterNot { Modifier.isStatic(it.modifiers) || it.name in fields }
            .mapNotNull { S64cAssembly.field(command, it.name) as? Function<*> }.flatMap { refs(it) }
        val unique = left.filter { v -> right.any { it === v } && other.none { it === v } }
        check(unique.single() === a.second && other.any { it === a.first })
        return a.second
    }
}
