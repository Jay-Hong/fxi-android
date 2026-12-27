package com.jay.fxi.budget

import java.io.PrintStream
import java.lang.reflect.Field
import java.lang.reflect.Modifier
import java.security.MessageDigest
import java.util.IdentityHashMap
import java.util.Locale
import java.util.concurrent.ExecutorService
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import java.util.concurrent.locks.LockSupport
import kotlinx.coroutines.Job

/**
 * F3d 증거 출력(범위 `KO/f3d_scope.r5.md`, 설계 `KO/f3d_design.r5.md`, 형식 v1).
 *
 * 실행 중에는 [stage]만 쓴다. [stage]는 예외를 원 흐름으로 넘기지 않고 suspend하지 않는다. J의 finally가
 * Fixture마다 [emit]을 한 번 부른다. [emit]은 승인된 인스턴스 필드의 반사 판독, 승인된 JDK 컨테이너의 비변경
 * 조회, 원자형의 `get`, 설계가 허용한 라이브러리 조회만 쓴다. 원 객체의 getter·toString·equals·hashCode는
 * 부르지 않는다. 모든 증거 행은 `MI/<site>/E <seq> <type> ...`이고 마지막 행은 `end` 또는 `partial`이다.
 */
internal object S64cMiDump {
    /** 증거 행 형식 판. 범위 r5 §2.3(106행)이 고정한 v1이다. V0 판정 장부의 반영은 v1 안의 후보 개정이다(V0 r2 ①). */
    const val VERSION = "v1"

    private const val G_OPEN = 1
    private const val G_CONFLICT = 2
    private const val G_ABNORMAL = 4
    private const val G_ERROR = 8
    private const val G_UNIT = 16
    private const val G_MAX = 0x0fffffff

    /** 설계 D2.7의 보고 관문. F의 `uncaught`가 [enter]·[exit]를, Dump만 [open]·[close]·[release]·[sample]을 쓴다. */
    internal class ReportGate {
        private val state = AtomicInteger(0)

        fun enter(): Boolean {
            while (true) {
                val s = state.get()
                if ((s ushr 4) == G_MAX) {
                    var n = s or G_ERROR
                    if (s and G_OPEN != 0) n = n or G_CONFLICT
                    if (n == s || state.compareAndSet(s, n)) return false
                    continue
                }
                var n = s + G_UNIT
                if (s and G_OPEN != 0) n = n or G_CONFLICT
                if (state.compareAndSet(s, n)) return true
            }
        }

        fun exit(entered: Boolean, normal: Boolean) {
            while (true) {
                val s = state.get()
                var n = s
                if (entered) n = if ((s ushr 4) == 0) n or G_ERROR else n - G_UNIT
                if (!normal) n = n or G_ABNORMAL
                if (n == s || state.compareAndSet(s, n)) return
            }
        }

        fun open(): Boolean = state.compareAndSet(0, G_OPEN)
        fun close(): Boolean = state.compareAndSet(G_OPEN, 0)

        /** 성공한 전이의 기대값(상위 32비트)과 결과 값(하위 32비트). */
        fun release(): Long {
            while (true) {
                val s = state.get()
                val n = s and (G_OPEN or G_CONFLICT).inv()
                if (state.compareAndSet(s, n)) return (s.toLong() shl 32) or (n.toLong() and 0xffffffffL)
            }
        }

        fun sample(): Int = state.get()
    }

    // ---- 판정 단계 기록(§2.5) -----------------------------------------------------------------------------

    internal class Mark(val stage: String, val event: String, val nanoTime: Long, val value: Any?)
    private class State { val marks = ArrayList<Mark>(); var lost = 0 }

    private val lock = Any()
    private val states = IdentityHashMap<Any, State>()
    private val orphan = AtomicInteger()

    /** 판정 단계 표식. 실패해도 원 흐름에 영향을 주지 않고 보존 실패 횟수만 남긴다. */
    fun stage(owner: Any, name: String, event: String, value: Any?) {
        try {
            val ns = System.nanoTime()
            synchronized(lock) {
                val s = states[owner] ?: State().also { states[owner] = it }
                try { s.marks.add(Mark(name, event, ns, value)) } catch (t: Throwable) { s.lost++ }
            }
        } catch (t: Throwable) {
            try { orphan.incrementAndGet() } catch (ignored: Throwable) { }
        }
    }

    /** 해당 Fixture의 증거를 한 번 출력한다. 완결이면 null, 아니면 정제한 Dump 실패다. 보관 상태는 항상 제거한다. */
    fun emit(f: S64cMiFixture, label: String): AssertionError? {
        var out: Writer? = null
        try {
            var marks: List<Mark> = emptyList()
            var lost = 0
            var present = false
            synchronized(lock) {
                val s = states[f]
                if (s != null) { marks = ArrayList(s.marks); lost = s.lost; present = true }
            }
            val pins = Reflect.get(f, "pins") ?: return AssertionError("UNVERIFIED/MI/dump/pins")
            val site = (Reflect.get(pins, "site") as S64cMiEvidence.Site).name
            if (site != label) return AssertionError("UNVERIFIED/MI/dump/label")
            val w = Writer(site, System.out)
            out = w
            Session(w, f, pins, marks, lost, present, orphan.get()).run()
            return w.close()
        } catch (t: Throwable) {
            if (t is InterruptedException) Thread.currentThread().interrupt()
            val code = Names.cls(t.javaClass.name) ?: "unnamed"
            try { out?.abort("emit", code) } catch (ignored: Throwable) { }
            return AssertionError("UNVERIFIED/MI/dump/$code")
        } finally {
            try { synchronized(lock) { states.remove(f) } } catch (ignored: Throwable) { }
        }
    }

    /**
     * 합성 시험 전용 진입점. Fixture 없이 주어진 뿌리만 같은 투영 규칙으로 순회한다. 실행 간 번호표를 공유하지 않는다.
     * [table]이 null이면 내장 투영표를 쓴다.
     */
    internal fun emitRoots(site: String, out: PrintStream, roots: List<Pair<String, Any?>>, table: String?): AssertionError? {
        val w = Writer(site, out)
        return try {
            w.line("begin", "$VERSION site=${Esc.tok(site)} synthetic=true")
            val t = if (table == null) Table.builtin() else Table.parse(table)
            val ctx = WalkContext(t, Ids(), RecorderSpaces.EMPTY, Facts.SYNTHETIC, Frozen(), null)
            val buf = Buf()
            val walk = Walk(buf, ctx)
            roots.forEach { (name, value) -> walk.root(name, value) }
            walk.drain()
            w.flush(buf)
            w.close()
        } catch (t: Throwable) {
            val code = Names.cls(t.javaClass.name) ?: "unnamed"
            try { w.abort("emit", code) } catch (ignored: Throwable) { }
            AssertionError("UNVERIFIED/MI/dump/$code")
        }
    }

    // ---- 출력 -------------------------------------------------------------------------------------------

    internal interface Sink {
        fun line(type: String, body: String)
        fun miss(what: String)
    }

    /** 행 수와 SHA-256은 begin부터 마지막 선행 증거 행까지, 접두 포함 각 행 + LF의 UTF-8 바이트열이다. */
    internal class Writer(val site: String, private val out: PrintStream) : Sink {
        private val md = MessageDigest.getInstance("SHA-256")
        private var seq = 0
        private var closed = false
        val missing = LinkedHashSet<String>()

        override fun line(type: String, body: String) {
            check(!closed)
            seq++
            val text = "MI/$site/E $seq $type" + (if (body.isEmpty()) "" else " $body")
            md.update((text + "\n").toByteArray(Charsets.UTF_8))
            out.println(text)
        }

        override fun miss(what: String) { missing += what }

        fun fail(ledger: String, stage: String, cls: String) {
            miss(ledger)
            line("fail", "${Esc.tok(ledger)} ${Esc.tok(stage)} ${Esc.tok(cls)}")
        }

        fun flush(b: Buf) {
            for (i in b.types.indices) line(b.types[i], b.bodies[i])
            missing += b.missing
        }

        /** 결측이 없으면 end, 있으면 partial. partial이면 정제한 실패를 돌려준다. 결측 목록은 최대 500개를 쓴다. */
        fun close(): AssertionError? {
            check(!closed)
            val count = seq
            val hex = Hex.of(md.digest())
            closed = true
            seq++
            return if (missing.isEmpty()) {
                out.println("MI/$site/E $seq end $count $hex")
                null
            } else {
                val shown = missing.take(500).joinToString(",") { Esc.tok(it) }
                val more = if (missing.size > 500) ",+" + (missing.size - 500) else ""
                out.println("MI/$site/E $seq partial $count $hex $shown$more")
                AssertionError("UNVERIFIED/MI/dump/partial")
            }
        }

        fun abort(where: String, cls: String) {
            if (closed) return
            fail(where, "emit", cls)
            close()
        }
    }

    /** 순회 결과를 순번 없이 모은다. 두 번 순회한 결과를 이 내용으로 비교한다. */
    internal class Buf : Sink {
        val types = ArrayList<String>()
        val bodies = ArrayList<String>()
        val missing = LinkedHashSet<String>()
        override fun line(type: String, body: String) { types += type; bodies += body }
        override fun miss(what: String) { missing += what }
        fun digest(): String {
            val md = MessageDigest.getInstance("SHA-256")
            for (i in types.indices) md.update((types[i] + " " + bodies[i] + "\n").toByteArray(Charsets.UTF_8))
            for (m in missing) md.update(("!" + m + "\n").toByteArray(Charsets.UTF_8))
            return Hex.of(md.digest())
        }
    }

    internal object Hex {
        private const val D = "0123456789abcdef"
        fun of(b: ByteArray): String {
            val s = StringBuilder(b.size * 2)
            for (x in b) { val v = x.toInt() and 0xff; s.append(D[v ushr 4]).append(D[v and 15]) }
            return s.toString()
        }
        fun u4(c: Int): String = String.format(Locale.ROOT, "%04X", c)
    }

    /**
     * 토큰 이스케이프. 0x21–0x7E 중 SPECIAL을 뺀 문자만 그대로 둔다. 공백·SPECIAL·그 밖의 문자는 UTF-16 단위별
     * `\uXXXX`다. 빈 문자열은 `\u` 하나다(뒤에 16진 네 자리가 없으므로 다른 이스케이프와 구별된다).
     */
    internal object Esc {
        private const val SPECIAL = "\\\"=,[]{}!#~?"
        private val reserved = Regex("""null|uninit|[osctf][0-9]+""")
        fun tok(s: String): String {
            if (s.isEmpty()) return "\\u"
            val b = StringBuilder(s.length + 8)
            for (c in s) {
                if (c.code in 0x21..0x7E && SPECIAL.indexOf(c) < 0) b.append(c)
                else b.append("\\u").append(Hex.u4(c.code))
            }
            return b.toString()
        }
        /** 원문 LIT·GRAM 토큰. 예약 토큰과 같은 모양이면 첫 문자를 이스케이프한다. */
        fun raw(s: String): String {
            val t = tok(s)
            return if (reserved.matches(t)) "\\u" + Hex.u4(t[0].code) + t.substring(1) else t
        }
    }

    /** 이름 문법. class·method·file 이름은 길이와 문자 집합을 검사하고 숨은 class 주소 접미사를 제거한다. */
    internal object Names {
        private val binary = Regex("""[A-Za-z_$][A-Za-z0-9_$]*(\.[A-Za-z_$][A-Za-z0-9_$]*)*""")
        private val method = Regex("""[A-Za-z_$<][A-Za-z0-9_$>\-]*""")
        private val file = Regex("""[A-Za-z0-9_$.\-]{1,120}""")
        fun cls(name: String?): String? {
            if (name == null) return null
            val n = name.substringBefore('/')
            return n.takeIf { it.length in 1..240 && binary.matches(it) }
        }
        fun of(o: Any): String = cls(o.javaClass.name) ?: "unnamed"
        fun method(name: String?): String? = name?.takeIf { it.length in 1..160 && method.matches(it) }
        fun file(name: String?): String? = name?.takeIf { file.matches(it) }
    }

    // ---- 반사 판독 ----------------------------------------------------------------------------------------

    internal object Reflect {
        // 필드 목록을 공유 캐시와 그 monitor 없이 부를 때마다 새로 읽는다. 원 장부 잠금 안(Freezer.freeze·Session.d713)에서도
        // 불리므로 Dump 쪽 monitor를 겹쳐 잡지 않기 위해서다(설계 r5 D3.1 "한 번에 한 잠금만 잡는다").
        // 이 함수에는 Dump 코드의 monitor가 없다. JDK 반사 내부는 잠금 부록 r1.1 §5 CL0-E의 전제를 따른다.

        /** 프로젝트 class(`com.jay.fxi.`) 사슬의 static이 아닌 선언 필드 전부(합성 포함). 위 class부터 나열한다. */
        fun fields(cls: Class<*>): List<Field> {
            val chain = generateSequence(cls) { it.superclass }.takeWhile { it.name.startsWith("com.jay.fxi.") }.toList()
            return chain.asReversed()
                .flatMap { c -> c.declaredFields.filter { !Modifier.isStatic(it.modifiers) } }
                .onEach { it.isAccessible = true }
        }

        fun field(cls: Class<*>, name: String): Field = fields(cls).single { it.name == name }
        fun get(o: Any, name: String): Any? = field(o.javaClass, name).get(o)
        fun has(cls: Class<*>, name: String): Boolean = fields(cls).count { it.name == name } == 1

        /** 원자형은 내용으로 바꾼다. 투영표의 방식은 내용을 서술한다. */
        fun unwrap(v: Any?): Any? = when (v) {
            is AtomicReference<*> -> v.get()
            is AtomicInteger -> v.get()
            is AtomicLong -> v.get()
            is AtomicBoolean -> v.get()
            else -> v
        }
    }

    // ---- 투영 방식 ----------------------------------------------------------------------------------------

    internal sealed class M {
        data class Num(val unit: String) : M()
        object Bool : M()
        object Enum : M()
        object Val : M()
        data class Lit(val set: String) : M()
        data class Gram(val name: String) : M()
        object Grant : M()
        data class Space(val name: String) : M()
        object Ref : M()
        object Exp : M()
        object Frame : M()
        object Thr : M()
        data class Omit(val why: String) : M()
        data class Coll(val elem: M) : M()
        data class Arr(val elem: M) : M()
        data class MapOf(val key: M, val value: M) : M()
        data class PairOf(val first: M, val second: M) : M()

        companion object {
            fun parse(s: String): M = P(s).let { p -> p.m().also { check(p.done()) { "table:$s" } } }
        }

        private class P(val s: String) {
            var i = 0
            fun done() = i == s.length
            fun word(): String {
                val st = i
                while (i < s.length && (s[i].isLetterOrDigit() || s[i] == '_' || s[i] == '-')) i++
                check(i > st) { "table:$s@$st" }
                return s.substring(st, i)
            }
            fun eat(c: Char) { check(i < s.length && s[i] == c) { "table:$s@$i" }; i++ }
            fun arg(): String { eat(':'); return word() }
            /** `NUM:recv:x`처럼 콜론이 이어지는 인자. */
            fun args(): String {
                val b = StringBuilder(arg())
                while (i < s.length && s[i] == ':') { i++; b.append(':').append(word()) }
                return b.toString()
            }
            fun m(): M = when (val w = word()) {
                "NUM" -> Num(args())
                "BOOL" -> Bool
                "ENUM" -> Enum
                "VAL" -> Val
                "LIT" -> Lit(arg())
                "GRAM" -> Gram(arg())
                "GRANT" -> Grant
                "SPACE" -> Space(arg())
                "REF" -> Ref
                "EXP" -> Exp
                "FRAME" -> Frame
                "THR" -> Thr
                "OMIT" -> Omit(arg())
                "L" -> { eat('['); val e = m(); eat(']'); Coll(e) }
                "A" -> { eat('['); val e = m(); eat(']'); Arr(e) }
                "K" -> { eat('{'); val k = m(); eat('='); val v = m(); eat('}'); MapOf(k, v) }
                "P" -> { eat('('); val a = m(); eat(','); val b = m(); eat(')'); PairOf(a, b) }
                else -> error("table:$w")
            }
        }
    }

    /**
     * 투영표 한 행. [nul]은 null의 뜻(`none`·`null`·`uninit`·`both`), [lock]은 판독 잠금 영역(`-`면 잠금 없음),
     * [basis]는 안정성 근거 원자 목록(`-`면 해당 없음)이다.
     */
    internal class Row(val field: String, val method: M, val nul: String, val lock: String, val basis: List<String>)

    internal class Table(val rows: Map<String, Map<String, Row>>) {
        fun of(cls: Class<*>): Map<String, Row>? = rows[cls.name]
        fun locked(cls: Class<*>, domain: String): List<Row> = of(cls)?.values?.filter { it.lock == domain } ?: emptyList()

        companion object {
            private var cached: Table? = null
            fun builtin(): Table = synchronized(this) { cached ?: parse(TableText.text()).also { cached = it } }

            /** `=<class>` 행 뒤에 `필드<TAB>방식<TAB>null뜻<TAB>잠금<TAB>근거` 행이 온다. */
            fun parse(text: String): Table {
                val by = LinkedHashMap<String, LinkedHashMap<String, Row>>()
                var cur: LinkedHashMap<String, Row>? = null
                for (raw in text.lineSequence()) {
                    val l = raw.trimEnd()
                    if (l.isEmpty() || l.startsWith("#")) continue
                    if (l.startsWith("=")) { cur = by.getOrPut(l.substring(1)) { LinkedHashMap() }; continue }
                    val c = l.split('\t')
                    check(c.size == 5 && cur != null) { "table:$l" }
                    check(c[2] in setOf("none", "null", "uninit", "both")) { "table:$l" }
                    check(cur.put(c[0], Row(c[0], M.parse(c[1]), c[2], c[3], if (c[4] == "-") emptyList() else c[4].split(','))) == null) { "table:$l" }
                }
                return Table(by)
            }
        }
    }


    // ---- 공통 예산 ----------------------------------------------------------------------------------------

    /** 설계 D2.2·D2.7의 공통 예산 2초. 종료 대기는 S4 몫 [S4_RESERVE]를 남기고 대상마다 [CAP]까지 쓴다. */
    internal class Budget {
        val limitNs = 2_000_000_000L
        private val start = System.nanoTime()
        fun usedNs(): Long = System.nanoTime() - start
        fun left(): Long = (limitNs - usedNs()).coerceAtLeast(0L)
        fun hostWait(): Long = minOf(CAP, (left() - S4_RESERVE).coerceAtLeast(0L))
        companion object {
            const val CAP = 400_000_000L
            const val S4_RESERVE = 500_000_000L
        }
    }

    /** Dump 실행 단위의 동일성 번호. 순회·S4·단계·refs가 함께 쓴다. */
    internal class Ids {
        private val ids = IdentityHashMap<Any, Int>()
        fun of(o: Any): Int = ids[o] ?: (ids.size + 1).also { ids[o] = it }
        fun known(o: Any): Int? = ids[o]
    }

    // ---- 기록 주체 종료(H1–H5) -----------------------------------------------------------------------------

    /**
     * 설계 D2.2 2·3단계. 승인된 호출은 `Job.isCompleted`, `ExecutorService.isTerminated`·`awaitTermination`뿐이다.
     * H4의 executor는 getter가 아니라 `ExecutorCoroutineDispatcherImpl`의 보관 필드로 읽는다(범위 r5:59, 설계 r5:85).
     * 라이브러리 필드는 인스턴스 필드 반사로만 읽고 형식이 다르면
     * `lib` 행에 남기며 해당 근거를 미확정으로 둔다. H6은 쓰지 않는다(기록 r4: D7-13으로 대체).
     */
    internal class Hosts(private val w: Sink, private val f: S64cMiFixture, private val ids: Ids, private val budget: Budget) {
        /** 대상 ID → 결과. */
        val results = LinkedHashMap<String, String>()
        private val waited = HashMap<String, Long>()
        /** 미생성으로 기록한 dispatcher. 판독 뒤 같은 필드를 다시 읽는다. */
        private val never = LinkedHashMap<String, Any>()

        private fun host(id: String, target: Any?, result: String, waitedNs: Long) {
            results[id] = result
            waited[id] = waitedNs
            w.line("host", "${Esc.tok(id)} ${if (target == null) "-" else "o" + ids.of(target)} $result waitedNs=$waitedNs")
        }

        /** 라이브러리 인스턴스 필드. 선언 class 이름과 필드 이름이 모두 맞고 형식 이름이 기대와 같을 때만 값을 준다. */
        private fun libField(target: Any, owner: String, name: String, type: (Class<*>) -> Boolean): Pair<Boolean, Any?> {
            val c = generateSequence(target.javaClass as Class<*>) { it.superclass }.firstOrNull { it.name == owner }
            val fl = c?.declaredFields?.singleOrNull { it.name == name && !Modifier.isStatic(it.modifiers) }
            if (fl == null) { w.line("lib", "${Esc.tok(owner)} ${Esc.tok(name)} missing"); return false to null }
            if (!type(fl.type)) { w.line("lib", "${Esc.tok(owner)} ${Esc.tok(name)} type"); return false to null }
            // 접근 설정과 판독의 실패는 그 대상의 판독 실패로 가둔다(V0 r2 ⑤). ok 행은 값을 얻은 뒤에만 낸다.
            val value = try {
                fl.isAccessible = true
                fl.get(target)
            } catch (t: Throwable) {
                if (t is InterruptedException) Thread.currentThread().interrupt()
                w.line("lib", "${Esc.tok(owner)} ${Esc.tok(name)} read ${Esc.tok(Names.of(t))}")
                return false to null
            }
            w.line("lib", "${Esc.tok(owner)} ${Esc.tok(name)} ok")
            return true to value
        }

        private fun await(id: String, owner: Any?, e: Any?) {
            if (e !is ExecutorService) { host(id, owner, if (e == null) "readFailed" else "type", 0); return }
            val start = System.nanoTime()
            val r = try {
                val cap = budget.hostWait()
                when {
                    e.isTerminated -> "terminated"
                    cap == 0L -> "budget"
                    e.awaitTermination(cap, TimeUnit.NANOSECONDS) -> "terminated"
                    else -> "timeout"
                }
            } catch (x: InterruptedException) {
                Thread.currentThread().interrupt(); "interrupted"
            } catch (x: Throwable) { "waitFailed" }
            host(id, e, r, System.nanoTime() - start)
        }

        /** 2단계: H2–H5. */
        fun executors() {
            val seen = IdentityHashMap<Any, String>()
            val clients = ArrayList<Pair<String, Any?>>()
            clients += "H2/http" to Reflect.get(f, "http")
            clients += "H2/ws" to Reflect.get(f, "ws")
            val m = Reflect.get(f, "m")
            val list = if (m == null) null else Reflect.get(m, "clients")
            if (list !is List<*> || !Containers.coll(list) || Containers.synced(list)) {
                host("H2/m", m, if (list == null) "readFailed" else "type", 0)
            } else Containers.items(list).forEachIndexed { i, c -> clients += "H2/m$i" to c }
            for ((id, client) in clients) {
                if (client == null) { host(id, null, "noClient", 0); continue }
                val (ok, d) = libField(client, "okhttp3.OkHttpClient", "dispatcher") { it.name == "okhttp3.Dispatcher" }
                if (!ok || d == null) { host(id, client, "readFailed", 0); continue }
                val prior = seen[d]
                if (prior != null) { host(id, d, "same:" + prior, 0); continue }
                seen[d] = id
                val (ok2, e) = libField(d, "okhttp3.Dispatcher", "executorServiceOrNull") { ExecutorService::class.java.isAssignableFrom(it) }
                when {
                    !ok2 -> host(id, d, "readFailed", 0)
                    e == null -> { never[id] = d; host(id, d, "neverCreated", 0) }
                    else -> await(id, d, e)
                }
            }
            val server = Reflect.get(f, "server")
            if (server == null) host("H3", null, "readFailed", 0) else {
                val (ok3, backend) = libField(server, "okhttp3.mockwebserver.MockWebServer", "taskRunnerBackend") {
                    it.name == "okhttp3.internal.concurrent.TaskRunner\$RealBackend"
                }
                val exec3 = if (ok3 && backend != null) libField(backend, "okhttp3.internal.concurrent.TaskRunner\$RealBackend", "executor") {
                    ExecutorService::class.java.isAssignableFrom(it)
                }.second else null
                await("H3", server, exec3)
            }
            val main = Reflect.get(f, "main")
            if (main == null || main.javaClass.name != H4_CLASS) host("H4", main, if (main == null) "readFailed" else "type", 0)
            else {
                val (ok4, e4) = libField(main, H4_CLASS, "executor") { it.name == "java.util.concurrent.Executor" }
                await("H4", main, if (ok4) e4 else null)
            }
            val queue = Reflect.get(f, "queue")
            if (queue == null) host("H5", null, "notApplicable", 0)
            else {
                val hold = Reflect.get(queue, "hold")
                await("H5", hold, if (hold == null) null else Reflect.get(hold, "executor"))
            }
        }

        /** 3단계: H1. 대기하지 않는다. */
        fun roots() {
            for (n in ROOT_JOBS) {
                val j = Reflect.get(f, n)
                if (j !is Job) host("H1/$n", j, "readFailed", 0)
                else host("H1/$n", j, if (j.isCompleted) "completed" else "active", 0)
            }
        }

        /** 판독 뒤 재확인. 대기하지 않는다. */
        fun recheck(): Map<String, String> {
            val now = LinkedHashMap<String, String>()
            for (n in ROOT_JOBS) {
                val j = Reflect.get(f, n)
                now["H1/$n"] = if (j is Job && j.isCompleted) "completed" else "active"
            }
            return now
        }

        /** 판독 뒤 재확인. 미생성 인정분은 H1이 여전히 완료이고 실행기가 여전히 없을 때만 유지한다. lib 행을 다시 쓰지 않는다. */
        fun neverPost(h1: Boolean): Boolean = never.isEmpty() || (h1 && never.values.all { d ->
            val fl = generateSequence(d.javaClass as Class<*>) { it.superclass }.firstOrNull { it.name == "okhttp3.Dispatcher" }
                ?.declaredFields?.singleOrNull { it.name == "executorServiceOrNull" && !Modifier.isStatic(it.modifiers) }
            fl != null && try { fl.isAccessible = true; fl.get(d) == null } catch (t: Throwable) { false }
        })

        fun budgetRow() = w.line("budget", "usedNs=${budget.usedNs()} limitNs=${budget.limitNs}")

        /** H 근거 판정. 미생성은 H1 전부 완료일 때만 종료 근거로 인정한다(이후 enqueue 주체 배제). */
        fun ok(h: String, h1: Boolean): Boolean {
            val sel = results.filterKeys { it == h || it.startsWith("$h/") }
            if (sel.isEmpty()) return false
            return sel.values.all { r -> accept(r, h1) }
        }

        private fun accept(r: String, h1: Boolean): Boolean = when {
            r == "terminated" || r == "completed" || r == "notApplicable" || r == "noClient" -> true
            r == "neverCreated" -> h1
            r.startsWith("same:") -> results[r.substringAfter("same:")]?.let { accept(it, h1) } ?: false
            else -> false
        }

        fun ids(h: String): String = results.keys.filter { it == h || it.startsWith("$h/") }.joinToString(",") { Esc.tok(it) }

        companion object {
            val ROOT_JOBS = listOf("binderJob", "runtimeJob", "issuerJob", "ioJob", "providerJob")
            const val H4_CLASS = "kotlinx.coroutines.ExecutorCoroutineDispatcherImpl"
        }
    }


    // ---- 잠금 아래 사본(D3) --------------------------------------------------------------------------------

    /** 잠금 안에서 만든 컨테이너 사본. 원 참조는 동일성 번호를 위해서만 둔다. */
    internal class CollCopy(val impl: String, val items: List<Any?>, val original: Any)
    internal class MapCopy(val impl: String, val entries: List<Pair<Any?, Any?>>, val original: Any)
    internal class PairCopy(val first: Any?, val second: Any?)
    /** 승인되지 않은 구현. 잠금 안에서 원 메서드를 부르지 않았다. */
    internal class Unapproved(val original: Any)

    internal object Containers {
        private val colls = setOf(
            "java.util.ArrayList", "java.util.LinkedList", "java.util.ArrayDeque",
            "java.util.HashSet", "java.util.LinkedHashSet", "java.util.TreeSet",
            "java.util.concurrent.CopyOnWriteArrayList", "java.util.concurrent.ConcurrentLinkedQueue",
            "java.util.concurrent.CopyOnWriteArraySet",
            "java.util.Arrays\$ArrayList",
            "java.util.Collections\$SingletonList", "java.util.Collections\$SingletonSet",
            "java.util.Collections\$EmptyList", "java.util.Collections\$EmptySet",
            "java.util.Collections\$UnmodifiableCollection", "java.util.Collections\$UnmodifiableList",
            "java.util.Collections\$UnmodifiableRandomAccessList", "java.util.Collections\$UnmodifiableSet",
            "java.util.Collections\$SynchronizedCollection", "java.util.Collections\$SynchronizedList",
            "java.util.Collections\$SynchronizedRandomAccessList", "java.util.Collections\$SynchronizedSet",
            "java.util.ImmutableCollections\$List12", "java.util.ImmutableCollections\$ListN",
            "java.util.ImmutableCollections\$Set12", "java.util.ImmutableCollections\$SetN",
            "kotlin.collections.EmptyList", "kotlin.collections.EmptySet",
            "kotlin.collections.builders.ListBuilder", "kotlin.collections.builders.SetBuilder"
        )
        private val maps = setOf(
            "java.util.HashMap", "java.util.LinkedHashMap", "java.util.IdentityHashMap", "java.util.TreeMap",
            "java.util.concurrent.ConcurrentHashMap",
            "java.util.Collections\$SingletonMap", "java.util.Collections\$EmptyMap",
            "java.util.Collections\$UnmodifiableMap", "java.util.Collections\$SynchronizedMap",
            "java.util.ImmutableCollections\$Map1", "java.util.ImmutableCollections\$MapN",
            "kotlin.collections.EmptyMap", "kotlin.collections.builders.MapBuilder"
        )
        /** 자기 monitor로 보호되는 Synchronized 감싸개. 그 monitor를 잡은 동안에만 순회한다. */
        private val synced = setOf(
            "java.util.Collections\$SynchronizedCollection", "java.util.Collections\$SynchronizedList",
            "java.util.Collections\$SynchronizedRandomAccessList", "java.util.Collections\$SynchronizedSet",
            "java.util.Collections\$SynchronizedMap"
        )
        fun coll(o: Any) = o.javaClass.name in colls
        fun map(o: Any) = o.javaClass.name in maps
        fun synced(o: Any) = o.javaClass.name in synced
        /** 순회는 비교자·hashCode·equals를 부르지 않는다. */
        fun items(o: Collection<*>): List<Any?> = ArrayList(o)
        fun entries(o: Map<*, *>): List<Pair<Any?, Any?>> = o.entries.map { it.key to it.value }
    }

    /** 동결 사본: 객체 → 필드 → 잠금 아래에서 얻은 값(컨테이너는 사본). */
    internal class Frozen {
        val values = IdentityHashMap<Any, HashMap<String, Any?>>()
        val domainOf = IdentityHashMap<Any, String>()
        /** 영역 → 잠금 상태(`taken`·`initialOnly`·`refused:<원인>`·`absent`·`failed:<class>`). */
        val status = LinkedHashMap<String, String>()
        val digests = LinkedHashMap<String, String>()
        fun has(o: Any, field: String) = values[o]?.containsKey(field) == true
        fun get(o: Any, field: String): Any? = values[o]?.get(field)
    }

    /**
     * 잠금 영역 하나. [roots]에서 출발해 투영표 잠금 이름이 [key]인 필드와 그 사본 원소만 따라간다. [id]는 출력·지문용
     * 이름이다(같은 잠금 이름의 monitor가 여럿이면 `body:<i>`처럼 다르다).
     */
    internal class Domain(val id: String, val monitor: Any, val roots: List<Any>, val selfField: Pair<Any, String>? = null, val key: String = id)

    /**
     * 설계 D3·D3.1. 한 번에 한 잠금만, Dump thread가 직접 잡는다. 잠금 안에서는 반사 판독과 승인 컨테이너의 사본만
     * 만들며 출력·다른 잠금·대기·원 callback 호출을 하지 않는다.
     */
    internal class Freezer(private val table: Table) {
        /** 잠금 안에서 영역을 동결한다. 결과 지문(16진)을 돌려준다. 예외는 호출자가 잠금 밖에서 기록한다. */
        fun freeze(d: Domain, into: Frozen): String {
            val local = IdentityHashMap<Any, HashMap<String, Any?>>()
            synchronized(d.monitor) {
                if (d.selfField != null) {
                    val (owner, name) = d.selfField
                    val v = Reflect.get(owner, name)
                    local[owner] = hashMapOf(name to copyContainer(Reflect.unwrap(v), null, d.key, ArrayDeque(), d.monitor))
                } else {
                    val q = ArrayDeque<Any>()
                    val seen = IdentityHashMap<Any, Boolean>()
                    d.roots.forEach { if (seen.put(it, true) == null) q.addLast(it) }
                    while (q.isNotEmpty()) {
                        val o = q.removeFirst()
                        val rows = table.locked(o.javaClass, d.key)
                        if (rows.isEmpty()) continue
                        val m = HashMap<String, Any?>()
                        val found = ArrayDeque<Any>()
                        for (r in rows) {
                            // 범위 §2.12 (a)의 S4 자료(issues)는 D2.7 시도 안에서만 복사한다(설계 r5:106). 일반 영역의
                            // 사본·지문에 넣으면 T 뒤의 변경이 일반 지문 차이로 잡힌다. 최초 동결과 재지문이 같은 규칙을 쓴다.
                            if ("S4" in r.basis) continue
                            m[r.field] = copy(Reflect.get(o, r.field), r.method, d.key, found, d.monitor)
                        }
                        local[o] = m
                        found.forEach { if (seen.put(it, true) == null) q.addLast(it) }
                    }
                }
            }
            for ((o, m) in local) {
                val prior = into.values[o]
                if (prior == null) { into.values[o] = m; into.domainOf[o] = d.id } else prior.putAll(m)
            }
            return Fp.of(local)
        }

        /** 사본 지문만 다시 계산한다(사후 대조용). 원 사본은 바꾸지 않는다. */
        fun refingerprint(d: Domain): String = freeze(d, Frozen())

        private fun copy(v: Any?, m: M, domain: String, found: ArrayDeque<Any>, held: Any): Any? {
            val u = Reflect.unwrap(v) ?: return null
            return when (m) {
                is M.Coll, is M.Arr, is M.MapOf, is M.PairOf -> copyContainer(u, m, domain, found, held)
                M.Exp -> { if (table.locked(u.javaClass, domain).isNotEmpty()) found.addLast(u); u }
                else -> u
            }
        }

        private fun copyContainer(u: Any?, m: M?, domain: String, found: ArrayDeque<Any>, held: Any): Any? {
            if (u == null) return null
            return when {
                m is M.PairOf && u is Pair<*, *> ->
                    PairCopy(copy(u.first, m.first, domain, found, held), copy(u.second, m.second, domain, found, held))
                Containers.synced(u) && u !== held -> Unapproved(u)
                u is Collection<*> && Containers.coll(u) -> {
                    val elem = (m as? M.Coll)?.elem
                    CollCopy(u.javaClass.name, Containers.items(u).map { if (elem == null) it else copy(it, elem, domain, found, held) }, u)
                }
                u is Map<*, *> && Containers.map(u) -> {
                    val km = (m as? M.MapOf)?.key
                    val vm = (m as? M.MapOf)?.value
                    MapCopy(u.javaClass.name, Containers.entries(u).map { (k, x) ->
                        (if (km == null) k else copy(k, km, domain, found, held)) to (if (vm == null) x else copy(x, vm, domain, found, held))
                    }, u)
                }
                u.javaClass.isArray && !u.javaClass.componentType.isPrimitive -> {
                    val elem = (m as? M.Arr)?.elem ?: (m as? M.Coll)?.elem
                    val n = java.lang.reflect.Array.getLength(u)
                    CollCopy(u.javaClass.name, (0 until n).map { i ->
                        val e = java.lang.reflect.Array.get(u, i)
                        if (elem == null) e else copy(e, elem, domain, found, held)
                    }, u)
                }
                u is Collection<*> || u is Map<*, *> -> Unapproved(u)
                else -> u
            }
        }
    }

    /** 지문: 객체는 동일성 해시, 수치·BOOL·문자는 값, 문자열은 동일성 해시와 길이다(내용을 해시에 넣지 않는다). */
    internal object Fp {
        fun of(local: IdentityHashMap<Any, HashMap<String, Any?>>): String {
            val md = MessageDigest.getInstance("SHA-256")
            val keys = local.keys.sortedWith(compareBy({ System.identityHashCode(it) }, { it.javaClass.name }))
            for (o in keys) {
                md.update(("o" + System.identityHashCode(o) + "\n").toByteArray())
                val m = local.getValue(o)
                for (k in m.keys.sorted()) md.update((k + "=" + one(m[k]) + "\n").toByteArray(Charsets.UTF_8))
            }
            return Hex.of(md.digest()).substring(0, 32)
        }

        fun one(v: Any?): String = when (v) {
            null -> "n"
            // 값 표현은 JDK box 형식만 쓴다. 그 밖의 Number 하위 형식은 원 객체의 toString을 부르지 않고 동일성으로 둔다.
            is Boolean, is Char, is Int, is Long, is Short, is Byte, is Double, is Float -> v.javaClass.simpleName + ":" + v
            is String -> "s" + System.identityHashCode(v) + "/" + v.length
            is CollCopy -> "C" + System.identityHashCode(v.original) + "[" + v.items.joinToString(",") { one(it) } + "]"
            is MapCopy -> "K" + System.identityHashCode(v.original) + "{" + v.entries.joinToString(",") { one(it.first) + "=" + one(it.second) } + "}"
            is PairCopy -> "P(" + one(v.first) + "," + one(v.second) + ")"
            is Unapproved -> "U" + System.identityHashCode(v.original)
            else -> "@" + System.identityHashCode(v)
        }
    }


    // ---- Recorder 값 공간(D4) ------------------------------------------------------------------------------

    /**
     * Recorder `values`·`refs`의 사본. uid·grant 원 키는 Dump 안에서만 비교하고 번호로만 쓴다. marker·stamp·binding·
     * contest 키는 승인된 구성요소 투영([canon])으로 비교값을 만든다. 사용자 equals·hashCode를 부르지 않는다.
     * [entries]는 동결 사본의 공간별 원 항목(키, Recorder 번호)이다. 키는 출력하지 않고 번호와 승인 투영만 낸다(범위 r5:174–176).
     */
    internal class RecorderSpaces(
        val uid: Map<String, Int>,
        val grant: Map<Long, Int>,
        val other: Map<String, Map<List<Any?>, Int>>,
        val lossy: Set<String>,
        val refs: List<Pair<Any, Int>>,
        val entries: Map<String, List<Pair<Any?, Int>>>
    ) {
        /** 공간별 Recorder 번호 집합. 키 형식과 무관하게 동결 사본의 모든 번호다. `NUM:recv:*` 소속 검사에 쓴다. */
        val numbers: Map<String, Set<Int>> = entries.mapValues { (_, l) -> l.mapTo(HashSet()) { it.second } }

        companion object {
            val EMPTY = RecorderSpaces(emptyMap(), emptyMap(), emptyMap(), emptySet(), emptyList(), emptyMap())
            private val KEYS = setOf(
                "com.jay.fxi.data.entitlements.EntitlementsIdentity",
                "com.jay.fxi.data.entitlements.KrxSendMarker",
                "com.jay.fxi.data.entitlements.KrxSessionStamp",
                "com.jay.fxi.data.entitlements.KrxContestKey"
            )

            /** 공간 이름 → 그 공간 키의 정확한 class(Recorder:57–61의 등록 함수 인자 형식). uid·grant는 String·Long이다. */
            val KEY_CLASS = mapOf(
                "marker" to "com.jay.fxi.data.entitlements.KrxSendMarker",
                "stamp" to "com.jay.fxi.data.entitlements.KrxSessionStamp",
                "binding" to "com.jay.fxi.data.entitlements.EntitlementsIdentity",
                "contest" to "com.jay.fxi.data.entitlements.KrxContestKey"
            )

            /** 값 동등성 비교값. data class의 모든 인스턴스 필드를 구성요소로 쓴다. 승인 밖 형식이면 null(대응 미확정). */
            fun canon(v: Any?, depth: Int = 0): List<Any?>? { return when (v) {
                null -> listOf("null")
                is String -> listOf("S", v)
                is Long -> listOf("J", v)
                is Int -> listOf("I", v)
                is Boolean -> listOf("Z", v)
                else -> if (depth < 3 && v.javaClass.name in KEYS) {
                    val out = ArrayList<Any?>()
                    out += v.javaClass.name
                    for (fl in Reflect.fields(v.javaClass)) out.add(canon(fl.get(v), depth + 1) ?: return null)
                    out
                } else null
            } }

            fun of(values: Any?, refs: Any?): RecorderSpaces? {
                if (values !is MapCopy || refs !is MapCopy) return null
                val uid = HashMap<String, Int>()
                val grant = HashMap<Long, Int>()
                val other = HashMap<String, HashMap<List<Any?>, Int>>()
                val lossy = LinkedHashSet<String>()
                val entries = LinkedHashMap<String, ArrayList<Pair<Any?, Int>>>()
                for ((space, inner) in values.entries) {
                    if (space !is String || inner !is MapCopy) return null
                    val list = entries.getOrPut(space) { ArrayList() }
                    for ((k, n) in inner.entries) {
                        if (n !is Int) return null
                        list += k to n
                        when (space) {
                            "uid" -> if (k is String) uid[k] = n else lossy += space
                            "grant" -> if (k is Long) grant[k] = n else lossy += space
                            "marker", "stamp", "binding", "contest" -> {
                                val c = if (k != null && k.javaClass.name == KEY_CLASS.getValue(space)) canon(k) else null
                                if (c == null) lossy += space else other.getOrPut(space) { HashMap() }[c] = n
                            }
                            else -> lossy += space
                        }
                    }
                }
                val r = ArrayList<Pair<Any, Int>>()
                for ((k, n) in refs.entries) { if (k == null || n !is Int) return null; r += k to n }
                return RecorderSpaces(uid, grant, other, lossy, r, entries)
            }
        }
    }

    // ---- 근거 판정 ----------------------------------------------------------------------------------------

    /**
     * 실행 단위 근거 원자의 판정 결과. 객체별 원자(R1·R2·ex:)는 순회에서 그 객체의 필드로 판정한다.
     * [synthetic]이면 모든 원자를 성립으로 본다(합성 시험의 형식 확인 전용).
     */
    internal class Facts(val atoms: Map<String, Boolean>, val synthetic: Boolean) {
        fun ok(a: String): Boolean = synthetic || atoms[a] == true
        companion object { val SYNTHETIC = Facts(emptyMap(), true) }
    }

    /** 근거 원자 → S 분류(투영 부록 §7 표. D7-13은 D8 기록 r4:49의 S2). */
    internal object Atoms {
        fun sOf(a: String): String = when (a) {
            "ctor", "seal" -> "S1"
            "K9", "Fcleaning", "D7-10", "R2", "R7" -> "S3"
            "S4" -> "S4"
            else -> "S2"
        }
    }

    // ---- S4 시도(D2.7) -------------------------------------------------------------------------------------

    /**
     * 정제 예외 사본. [ok]가 거짓이면 정확한 형식 또는 원인 코드 문법 확인에 실패한 것이고, 그 경우 접근자를 부르지 않아
     * [frames]·[cause]·[sup]이 비어 있다(잠금 부록 r1.1 §6 3항).
     */
    internal class ThrCopy(
        val ref: Throwable, val cls: String, val code: String, val frames: List<StackTraceElement>,
        val cause: Throwable?, val sup: List<Throwable>, val supCopies: List<ThrCopy>, val ok: Boolean
    )

    /**
     * 한 시도의 세 자료 사본. 자료마다 따로 읽어 한 자료의 실패가 나머지 사본을 지우지 않는다. [failed]는 판독·형식·문법
     * 확인에 실패한 자료 이름(`issues`·`first`·`stopped`), [bad]는 그 상세다. [failed]가 비어 있지 않으면 인정하지 않는다.
     */
    internal class S4Copy(
        val attempt: Int, val issues: List<String>?, val first: Throwable?, val firstCopy: ThrCopy?, val stop: Any?,
        val failed: Set<String>, val bad: List<String>
    )

    /** S4 결과. [accepted]가 거짓이면 [copy]는 미확정 회수본이고 [source]가 출처다. */
    internal class S4Data(val accepted: Boolean, val snapId: Int, val copy: S4Copy?, val source: String) {
        companion object { val NONE = S4Data(false, 0, null, "none") }
    }

    internal class S4(
        private val w: Sink, private val f: S64cMiFixture, private val budget: Budget, private val ids: Ids
    ) {
        private val rec = Reflect.get(f, "rec")!!
        private val recLock = Reflect.get(rec, "lock")!!
        @Suppress("UNCHECKED_CAST")
        private val issues = Reflect.get(rec, "issues") as List<String>
        @Suppress("UNCHECKED_CAST")
        private val first = Reflect.get(f, "first") as AtomicReference<Throwable?>
        @Suppress("UNCHECKED_CAST")
        private val stopped = Reflect.get(f, "stopped") as AtomicReference<Any?>

        private fun s(x: Int): String =
            "O${x and G_OPEN}C${(x and G_CONFLICT) ushr 1}A${(x and G_ABNORMAL) ushr 2}E${(x and G_ERROR) ushr 3}N${x ushr 4}"

        /**
         * 예산 종료 원인. 남은 예산이 0이면서 경과가 상한을 넘었으면 초과, 아니면 소진이다(설계 r5 D2.7 출력).
         * 잔여 판정에 쓴 사용량 표본 [used]로 정한다(V0 r2 ⑥).
         */
        private fun overCause(used: Long): String = if (used > budget.limitNs) "exceeded" else "exhausted"

        /**
         * [waited]는 이 시도의 OPEN 획득 전 대기(snap 0이면 그 대기 구간), [took]은 OPEN 획득부터 종료 전이까지다.
         * [took]이 null이면 시도가 없다는 뜻이다.
         */
        private fun snap(n: Int, result: String, pre: String, post: String, waited: Long, took: Long?, causes: List<String>) {
            w.line("snap", "$n $result pre=$pre post=$post waitedNs=$waited tookNs=${took ?: "-"} usedNs=${budget.usedNs()} cause=" +
                (if (causes.isEmpty()) "-" else causes.joinToString("+")))
        }

        fun run(): S4Data {
            val gate = Reflect.get(f, "reportGate") as? ReportGate
            if (gate == null) {
                snap(0, "failed", "-", "-", 0L, null, listOf("noGate"))
                return S4Data.NONE
            }
            var attempt = 0
            var last: S4Copy? = null
            var waitFirst = 0
            var haveWaitFirst = false
            var waitStart = System.nanoTime()
            while (true) {
                val x = gate.sample()
                if (!haveWaitFirst) { waitFirst = x; haveWaitFirst = true }
                val halted = x and (G_ABNORMAL or G_ERROR) != 0
                val intr = Thread.currentThread().isInterrupted
                val used = budget.usedNs()
                val left = (budget.limitNs - used).coerceAtLeast(0L)
                if (halted || intr || left == 0L) {
                    val causes = listOfNotNull(if (halted) "sticky" else null, if (intr) "interrupt" else null,
                        if (left == 0L) overCause(used) else null)
                    snap(0, if (halted) "halted" else if (intr) "interrupted" else "budget", s(waitFirst), s(x),
                        System.nanoTime() - waitStart, null, causes)
                    // snap 0이 있으면 근거 번호는 0이다(설계 r5:132). 회수 사본의 출처 시도 번호는 source에 남는다.
                    return unaccepted(0, last)
                }
                if (x != 0) { LockSupport.parkNanos(minOf(left, 1_000_000L)); continue }
                if (!gate.open()) continue
                attempt++
                val start = System.nanoTime()
                val waitedBeforeOpen = start - waitStart
                val pre = s(G_OPEN)
                var owned = true
                // 종료 전이(release·close) 직후 시각. tookNs = endedNs - start(부록 §8 snap).
                var endedNs = start
                var result = ""
                var post = ""
                val causes = ArrayList<String>()
                try {
                    val c = try { copyOnce(attempt) } catch (t: InterruptedException) {
                        Thread.currentThread().interrupt(); causes += "interruptedException"; null
                    } catch (t: Throwable) { causes += "read:" + Names.of(t); null }
                    if (c != null) last = c
                    val incomplete = c == null || c.failed.isNotEmpty()
                    val intr2 = Thread.currentThread().isInterrupted
                    val used2 = budget.usedNs()
                    val over = used2 >= budget.limitNs
                    val differ = c != null && fpDiffer
                    // 보고 충돌이 없는 사본 변화는 대응 확인 실패(4)다. 충돌이 있으면 닫기 실패로 6의 거부 규칙을 따른다.
                    val unexplained = differ && (gate.sample() and G_CONFLICT) == 0
                    if (incomplete || intr2 || over || unexplained) {
                        val r = gate.release(); owned = false
                        endedNs = System.nanoTime()
                        post = s((r ushr 32).toInt()) + "/" + s(r.toInt())
                        if (intr2) causes += "interrupt"
                        if (over) causes += overCause(used2)
                        if (incomplete) causes += "copy"
                        if (unexplained) causes += "fpDiffer"
                        result = when {
                            ((r ushr 32).toInt() and (G_ABNORMAL or G_ERROR)) != 0 -> { causes += "sticky"; "halted" }
                            intr2 -> "interrupted"
                            incomplete || unexplained -> "failed"
                            else -> "budget"
                        }
                    } else if (gate.close()) {
                        owned = false
                        val t = System.nanoTime()
                        endedNs = t
                        post = s(0) + "/" + s(gate.sample())
                        val intr3 = Thread.currentThread().isInterrupted
                        val over3 = budget.usedNs() > budget.limitNs
                        if (intr3) causes += "interrupt"
                        if (over3) causes += "exceeded"
                        if (differ) causes += "fpDiffer"
                        result = when {
                            intr3 -> "interrupted"
                            differ -> "failed"
                            over3 -> "budget"
                            else -> "accepted"
                        }
                        if (result == "accepted") {
                            snap(attempt, result, pre, post, waitedBeforeOpen, t - start, causes)
                            return S4Data(true, attempt, c, "t")
                        }
                    } else {
                        val r = gate.release(); owned = false
                        endedNs = System.nanoTime()
                        val old = (r ushr 32).toInt()
                        post = s(old) + "/" + s(r.toInt())
                        val intr4 = Thread.currentThread().isInterrupted
                        val used4 = budget.usedNs()
                        val over4 = used4 >= budget.limitNs
                        if (old and G_CONFLICT != 0) causes += "conflict"
                        if (differ) causes += "fpDiffer"
                        if (intr4) causes += "interrupt"
                        if (over4) causes += overCause(used4)
                        result = when {
                            old and (G_ABNORMAL or G_ERROR) != 0 -> { causes += "sticky"; "halted" }
                            intr4 -> "interrupted"
                            over4 -> "budget"
                            else -> "rejected"
                        }
                    }
                } finally {
                    if (owned) {
                        val r = gate.release()
                        if (post.isEmpty()) post = s(r.toInt())
                        if (result.isEmpty()) { result = "failed"; causes += "escape" }
                    }
                }
                snap(attempt, result, pre, post, waitedBeforeOpen, endedNs - start, causes)
                if (result != "rejected") return unaccepted(attempt, last)
                haveWaitFirst = false
                waitStart = System.nanoTime()
            }
        }

        private var fpDiffer = false

        /** 인정 시도가 없을 때: 마지막 시도의 사본 또는 시도 밖 회수. 서로 다른 시도의 자료를 합치지 않는다. */
        private fun unaccepted(attempt: Int, last: S4Copy?): S4Data {
            if (last != null) return S4Data(false, attempt, last, "attempt:${last.attempt}")
            if (Thread.currentThread().isInterrupted || budget.left() == 0L) return S4Data(false, attempt, null, "none")
            return try {
                S4Data(false, attempt, copyOnce(0), "outside")
            } catch (t: InterruptedException) {
                Thread.currentThread().interrupt(); S4Data(false, attempt, null, "none")
            } catch (t: Throwable) {
                w.line("fail", "S4 outside ${Esc.tok(Names.of(t))}")
                S4Data(false, attempt, null, "none")
            }
        }

        private class Read<T>(val ok: Boolean, val v: T?)

        /** 자료 하나의 판독. 실패는 그 자료만 [failed]에 넣고 나머지 판독을 계속한다. 인터럽트는 상태를 복원하고 실패로 둔다. */
        private inline fun <T> read(failed: MutableSet<String>, bad: MutableList<String>, item: String, block: () -> T): Read<T> =
            try { Read(true, block()) } catch (t: InterruptedException) {
                Thread.currentThread().interrupt(); failed += item; bad += "$item:interrupted"; Read(false, null)
            } catch (t: Throwable) { failed += item; bad += "$item:read:" + Names.of(t); Read(false, null) }

        /** 세 자료의 사본과 판독 전후 지문. 자료별로 따로 읽는다. 한 번에 한 잠금·monitor만 잡는다. */
        private fun copyOnce(n: Int): S4Copy {
            fpDiffer = false
            val tag = if (n == 0) "S4/outside" else "S4/$n"
            val failed = LinkedHashSet<String>()
            val bad = ArrayList<String>()
            val iss = read(failed, bad, "issues") { synchronized(recLock) { ArrayList(issues) } }
            val firstR = read(failed, bad, "first") { first.get() }
            val firstRef = firstR.v
            val tc = if (firstR.ok && firstRef != null) read(failed, bad, "first") { thrCopy(firstRef, true, failed, bad, "first") }.v else null
            val stopR = read(failed, bad, "stopped") { stopped.get() }
            val stopRef = stopR.v
            val issL = iss.v
            val issPost: Boolean? = if (issL == null) null
                else read(failed, bad, "issues") { synchronized(recLock) { issues.size == issL.size && issL.indices.all { issues[it] === issL[it] } } }.v
            val firstPostR = read(failed, bad, "first") { first.get() }
            val firstPost = firstPostR.v
            // suppressed 크기는 처음 읽은 같은 객체가 정확한 IllegalStateException이고 원인 코드 문법을 통과했을 때만 읽는다
            // (잠금 부록 r1.1 §6 3항, 설계 r5:162–170, V0 r2 ④). 새로 게시된 객체나 거부된 객체에는 접근자를 부르지 않는다.
            val supPost: Int? = if (firstPost != null && firstPost === firstRef && tc?.ok == true &&
                    "first" !in failed && firstPost.javaClass === IllegalStateException::class.java)
                read(failed, bad, "first") { firstPost.suppressed.size }.v else null
            val stopPostR = read(failed, bad, "stopped") { stopped.get() }
            val stopPost = stopPostR.v
            val issSame = issPost == true
            val firstSame = firstR.ok && firstPostR.ok && firstPost === firstRef && (tc == null || !tc.ok || supPost == tc.sup.size)
            val stopSame = stopR.ok && stopPostR.ok && stopPost === stopRef
            fun st(item: String, same: Boolean) = if (item in failed) "unread" else if (same) "same" else "differ"
            w.line("fp", "$tag issues pre=${issL?.size ?: "!"} post=${if (issPost == true) issL!!.size else if (issPost == null) "!" else "x"} ${st("issues", issSame)}")
            w.line("fp", "$tag first pre=${ref(firstRef, firstR.ok)}/${tc?.let { if (it.ok) it.sup.size.toString() else it.code } ?: "-"} " +
                "post=${ref(firstPost, firstPostR.ok)}/${supPost ?: "-"} ${st("first", firstSame)}")
            w.line("fp", "$tag stopped pre=${ref(stopRef, stopR.ok)} post=${ref(stopPost, stopPostR.ok)} ${st("stopped", stopSame)}")
            for (b in bad) w.line("fp", "$tag bad ${Esc.tok(b)}")
            // 지문 차이는 읽힌 자료끼리만 비교한다. 읽지 못한 자료는 failed로 시도를 인정하지 않는다.
            fpDiffer = ("issues" !in failed && !issSame) || ("first" !in failed && !firstSame) || ("stopped" !in failed && !stopSame)
            return S4Copy(n, issL, firstRef, tc, stopRef, failed, bad)
        }

        private fun ref(o: Any?, ok: Boolean) = if (!ok) "!" else if (o == null) "null" else "o" + ids.of(o)

        /**
         * 정제 예외 생성 경로(F noteFailure, F:241–252)의 자료만 읽는다. 정확한 형식을 먼저 확인하고, 그 뒤 원인 코드 문법을
         * 확인한다. 둘 중 하나라도 실패하면 접근자(stackTrace·cause·suppressed)를 부르지 않고 그 자료를 실패로 둔다.
         * `first`와 그 suppressed가 그 경로다.
         */
        private fun thrCopy(t: Throwable, deep: Boolean, failed: MutableSet<String>, bad: MutableList<String>, where: String): ThrCopy {
            val cls = Names.of(t)
            if (t.javaClass !== IllegalStateException::class.java) {
                failed += "first"; bad += "$where:type"
                return ThrCopy(t, cls, "!type", emptyList(), null, emptyList(), emptyList(), false)
            }
            val msg = t.message
            if (msg == null || !Vocab.grams.getValue("mi").matches(msg)) {
                failed += "first"; bad += "$where:gram"
                return ThrCopy(t, cls, "!gram", emptyList(), null, emptyList(), emptyList(), false)
            }
            val frames = t.stackTrace.toList()
            val cause = t.cause
            val sup = t.suppressed.toList()
            val supCopies = if (deep) sup.mapIndexed { i, x -> thrCopy(x, false, failed, bad, "$where.sup[$i]") } else emptyList()
            return ThrCopy(t, cls, Esc.raw(msg), frames, cause, sup, supCopies, true)
        }
    }


    // ---- 순회(D1.1) --------------------------------------------------------------------------------------

    internal class WalkContext(
        val table: Table, val ids: Ids, val spaces: RecorderSpaces, val facts: Facts, val frozen: Frozen, val s4: S4Data?
    ) {
        /** 일시 계수 표본(R5). 순회 지문에 넣지 않는다. */
        val side = ArrayList<String>()
        var fixture: Any? = null
        var recorder: Any? = null
    }

    /**
     * 객체는 동일성 번호 `o<n>`, 컬렉션·Map·배열·frame 목록은 출현별 `c<n>`, VAL은 내용별 `s<n>`, frame은 `f<n>`,
     * 예외는 동일성 번호를 쓰는 `t<n>`이다. 미확정 필드의 토큰 앞에는 `?`를 붙인다.
     */
    private const val DEVICE_TOKEN = "device_token"

    /** 판정 단계 중 enter·done이 짝을 이루는 것(F:750–765, J execute). reader는 enter만 둔다(F:748). */
    private val PAIRED = listOf("execute", "beforeSeal", "seal", "sealed", "prefixRead", "earlyEffect")

    /** Recorder 값 공간의 출력 순서(범위 r5:172). */
    private val SPACE_ORDER = listOf("uid", "grant", "marker", "stamp", "binding", "contest")

    /**
     * 동적 EXP 자리(투영 위치 → 허용 class). 위치는 `<전체 class 이름>.<필드>`에 Pair는 `.second`, 목록 원소는 `[i]`를 붙인다.
     * firsts 원소는 `rec.header.run to key`(Commands:598–610)의 key, Edge.cell은 Settlement:630–632의 snapshot이다.
     */
    private val DYNAMIC = mapOf(
        "com.jay.fxi.budget.S64cMiRecorder.firsts" to "com.jay.fxi.data.remote.KrxSubscriptionRetirement",
        "com.jay.fxi.budget.S64cMiSettlement\$Edge.cell" to "com.jay.fxi.domain.model.TopicSubscriptionSnapshot"
    )

    internal class Walk(private val w: Sink, private val ctx: WalkContext) {
        private val expanded = IdentityHashMap<Any, Boolean>()
        private val queue = ArrayDeque<Any>()
        private val strings = HashMap<String, Int>()
        private var containers = 0
        private val frames = HashMap<StackTraceElement, Int>()
        private val thrDone = IdentityHashMap<Any, Boolean>()
        private val unreg = HashMap<String, HashMap<Any, Int>>()
        /** 성립하지 않은 근거 원자. */
        val failedAtoms = LinkedHashSet<String>()

        private fun id(o: Any) = ctx.ids.of(o)

        fun root(name: String, value: Any?) {
            w.line("root", "${Esc.tok(name)} ${token(value, M.Exp, "root:$name", "null")}")
        }

        fun drain() {
            while (true) {
                val o = queue.removeFirstOrNull() ?: return
                body(o)
            }
        }

        private fun bad(where: String, v: Any): String {
            w.miss("type:$where")
            return "!type:" + Names.of(v)
        }

        fun token(v0: Any?, m: M, where: String, nul: String): String {
            val v = Reflect.unwrap(v0)
            if (v == null) return when (nul) {
                "uninit" -> "uninit"
                "none" -> { w.miss("null:$where"); "!null" }
                else -> "null"
            }
            return when (m) {
                is M.Num -> num(v, m.unit, where)
                M.Bool -> if (v is Boolean) v.toString() else bad(where, v)
                M.Enum -> if (v is kotlin.Enum<*>) enumTok(v) else bad(where, v)
                M.Val -> value(v, where)
                // 거부된 문자열은 원문 없이 VAL 번호·성질과 거부 표시를 낸다(설계 r5 D1.4, 45행).
                is M.Lit -> if (v is String && Vocab.lits.getValue(m.set).contains(v)) Esc.raw(v)
                    else if (v is String) { w.miss("lit:$where"); "!lit:" + value(v, where) } else bad(where, v)
                is M.Gram -> when {
                    // GRAM:class 출현의 값은 Class 객체다. 이름 문법을 거친 이름만 낸다(getName은 Class의 final 메서드).
                    v is Class<*> && m.name == "class" -> Names.cls(v.name)
                        ?.takeIf { Vocab.grams.getValue("class").matches(it) }?.let { Esc.raw(it) } ?: bad(where, v)
                    v is String && Vocab.grams.getValue(m.name).matches(v) -> Esc.raw(v)
                    v is String -> { w.miss("gram:$where"); "!gram:" + value(v, where) }
                    else -> bad(where, v)
                }
                M.Grant -> grant(v, where)
                is M.Space -> space(m.name, v, where)
                M.Ref -> "o" + id(v) + ":" + Names.of(v)
                M.Exp -> exp(v, where)
                M.Frame -> if (v is StackTraceElement) frame(v) else bad(where, v)
                M.Thr -> thr(v, where)
                is M.Omit -> "~" + m.why
                is M.Coll -> coll(v, m.elem, where)
                is M.Arr -> coll(v, m.elem, where)
                is M.MapOf -> map(v, m.key, m.value, where)
                is M.PairOf -> pair(v, m, where)
            }
        }

        private fun num(v: Any, unit: String, where: String): String = when {
            unit == "mono" -> "~mono"
            unit == "kdur" -> if (v is Long) kdur(v) else bad(where, v)
            unit.startsWith("recv:") -> recv(v, unit.removePrefix("recv:"), where)
            v is Int || v is Long || v is Short || v is Byte || v is Double || v is Float -> v.toString()
            else -> bad(where, v)
        }

        /**
         * Recorder 번호 필드(`NUM:recv:<공간>`). 그 번호가 동결 사본의 해당 공간에 있어야 한다(범위 r5:170 "기존 Recorder 대응이
         * 필수인 위치에서 연결을 확인할 수 없으면 증거 결측"). 서로 다른 출현 사이의 연결은 두 번호를 함께 내고 판독 규칙으로 본다.
         */
        private fun recv(v: Any, space: String, where: String): String {
            if (v !is Int) return bad(where, v)
            if (ctx.spaces.numbers[space]?.contains(v) == true) return v.toString()
            w.miss("recv:$where")
            return "!recv:$v"
        }

        /** kotlin.time.Duration의 rawValue: 최하위 비트 0이면 ns, 1이면 ms 단위의 값이 나머지 비트에 있다. */
        private fun kdur(r: Long): String = if ((r and 1L) == 0L) "${r shr 1}ns" else "${r shr 1}ms"

        /** 선언 enum class 이름(상수 본문이 있으면 익명 하위 class의 상위). `java.lang.Enum.getDeclaringClass`와 같은 규칙이다. */
        private fun enumTok(v: kotlin.Enum<*>): String {
            val c: Class<*> = v.javaClass.let { if (it.isEnum) it else it.superclass }
            return (Names.cls(c.name) ?: "unnamed") + "." + Esc.raw(v.name)
        }

        /** VAL: 내용별 번호와 승인된 성질(종류·길이·빈 값·공백)만 쓴다. 내용은 출력하지 않는다. */
        private fun value(v: Any, where: String): String {
            val (kind, key, len, blank) = when (v) {
                is String -> Quad("str", "s:" + v, v.length, v.isBlank().toString())
                is CharArray -> Quad("chars", "c:" + String(v), v.size, String(v).isBlank().toString())
                is ByteArray -> Quad("bytes", "b:" + Hex.of(MessageDigest.getInstance("SHA-256").digest(v)) + ":" + v.size, v.size, "-")
                // File은 VAL이 아니다. getPath는 범위 r5 §2.1 승인 목록 밖이라 Fixture.root는 REF로 둔다(A2-2).
                else -> return bad(where, v)
            }
            strings[key]?.let { return "s$it" }
            val n = strings.size + 1
            strings[key] = n
            w.line("S", "s$n kind=$kind len=$len empty=${len == 0} blank=$blank")
            return "s$n"
        }

        private class Quad(val a: String, val b: String, val c: Int, val d: String) {
            operator fun component1() = a
            operator fun component2() = b
            operator fun component3() = c
            operator fun component4() = d
        }

        /**
         * Recorder에 없는 키의 실행 내 번호(`u#<n>`). 새 번호를 처음 줄 때 `spaces unregistered=` 행을 한 번 낸다.
         * uid·grant는 번호만, 그 밖의 공간은 승인 구성요소(EXP)를 함께 낸다. 원 키는 Dump 안에서만 비교한다.
         */
        private fun unregistered(space: String, key: Any, obj: Any?): String {
            val t = unreg.getOrPut(space) { HashMap() }
            t[key]?.let { return "u#$it" }
            val n = t.size + 1
            t[key] = n
            val parts = if (obj == null) "-" else exp(obj, "unregistered:$space")
            w.line("spaces", "unregistered=$space number=u#$n parts=$parts")
            return "u#$n"
        }

        private fun grant(v: Any, where: String): String {
            val raw: Long = when {
                v is Long -> v
                v.javaClass.name == "com.jay.fxi.data.remote.TopicGrantToken" -> (Reflect.get(v, "value") as? Long) ?: return bad(where, v)
                else -> return bad(where, v)
            }
            ctx.spaces.grant[raw]?.let { return "#$it" }
            return unregistered("grant", raw, null)
        }

        private fun space(name: String, v: Any, where: String): String {
            if (name == "uid") {
                if (v !is String) return bad(where, v)
                ctx.spaces.uid[v]?.let { return "#$it" }
                return unregistered("uid", v, null)
            }
            // 공간마다 키 class가 하나다(Recorder:57–61). 다른 형식이면 대응을 시도하지 않는다.
            val expected = RecorderSpaces.KEY_CLASS[name] ?: return bad(where, v)
            if (v.javaClass.name != expected) return bad(where, v)
            if (name in ctx.spaces.lossy) { w.miss("space:$name"); return "!lossy" }
            val c = RecorderSpaces.canon(v) ?: run { w.miss("key:$where"); return "!key" }
            ctx.spaces.other[name]?.get(c)?.let { return "#$it" }
            return unregistered(name, c, v)
        }

        private fun exp(v: Any, where: String): String {
            when (v) {
                is String, is Boolean, is Number, is Char -> return bad(where, v)
                // 명시적 ENUM 출현은 token의 M.Enum 갈래가 맡는다. EXP 자리의 enum은 승인 밖 형식이다(A2-5).
                is kotlin.Enum<*> -> return bad(where, v)
                is Throwable -> { w.miss("thrInExp:$where"); return "o" + id(v) + ":" + Names.of(v) }
                is CollCopy, is MapCopy, is PairCopy, is Unapproved, is Collection<*>, is Map<*, *> -> return bad(where, v)
            }
            // 선언 형식이 Object인 두 동적 자리는 실제 형식을 하나로 고정한다(Commands:598–610, Settlement:630–632).
            DYNAMIC.entries.firstOrNull { (k, _) -> where == k || where.startsWith("$k[") }?.let { (_, cls) ->
                if (v.javaClass.name != cls) return bad(where, v)
            }
            if (ctx.table.of(v.javaClass) == null) {
                w.miss("class:" + Names.of(v))
                return "!unapproved:" + Names.of(v)
            }
            val n = id(v)
            if (expanded.put(v, true) == null) queue.addLast(v)
            return "o$n"
        }

        private fun body(o: Any) {
            val cls = Names.of(o)
            val rows = ctx.table.of(o.javaClass)!!
            val actual = Reflect.fields(o.javaClass)
            val names = actual.map { it.name }
            if (names.toSet() != rows.keys || names.size != rows.size) {
                w.miss("fields:$cls")
                w.line("O", "o${id(o)} $cls !fields")
                return
            }
            val parts = ArrayList<String>(rows.size)
            for (fl in actual) {
                val r = rows.getValue(fl.name)
                parts += Esc.tok(fl.name) + "=" + field(o, fl, r, cls)
            }
            w.line("O", "o${id(o)} $cls " + parts.joinToString(" "))
        }

        private fun field(o: Any, fl: Field, r: Row, cls: String): String {
            val where = cls + "." + r.field
            val m = r.method
            if (o === ctx.fixture && (r.field == "first" || r.field == "stopped")) return s4Field(r, where)
            if (o === ctx.recorder && r.field == "issues") return s4Field(r, where)
            // values·refs의 내용은 같은 동결 사본으로 spaces·refs 행에 낸다. 객체 행에는 사본 유무와 안정성만 둔다.
            if (o === ctx.recorder && (r.field == "values" || r.field == "refs")) {
                if (!ctx.frozen.has(o, r.field)) { w.miss("unfrozen:$where"); return "!unfrozen" }
                val tok = if (r.field == "values") "~space" else "~refs"
                return if (stable(o, r, ctx.frozen.get(o, r.field), true)) tok else "?$tok"
            }
            if (m is M.Omit) {
                if (m.why == "transient") transient(o, fl, where)
                return "~" + m.why
            }
            // R1은 값 판독 전에 한 번 판정한다(D8 기록 r4:40–42: completedNs를 먼저 읽고 그 뒤 normal을 읽는다).
            val r1Pre = "R1" !in r.basis || r1(o)
            val v: Any? = if (r.lock != "-") {
                if (!ctx.frozen.has(o, r.field)) { w.miss("unfrozen:$where"); return "!unfrozen" }
                ctx.frozen.get(o, r.field)
            } else try { fl.get(o) } catch (t: Throwable) { w.miss("read:$where"); return "!read:" + Names.of(t) }
            val stable = stable(o, r, v, r1Pre)
            if (m == M.Thr && !stable) { w.miss("monitor:$where"); return "?!monitor" }
            val t = try { token(v, m, where, r.nul) } catch (x: Throwable) { w.miss("read:$where"); "!read:" + Names.of(x) }
            return if (stable) t else "?$t"
        }

        /**
         * R5 일시 계수 표본(D8 기록 r4:112–123). 다섯 필드 모두 AtomicInteger이므로 Int가 아니면 표본을 미확정으로 둔다.
         * 시점 표본일 뿐 원 관측 창의 대체나 종료 증명이 아니다. 순회 지문에 넣지 않는다.
         */
        private fun transient(o: Any, fl: Field, where: String) {
            val (ok, s) = try {
                val x = Reflect.unwrap(fl.get(o))
                if (x is Int) true to x.toString() else false to "!type:" + (x?.let { Names.of(it) } ?: "null")
            } catch (t: Throwable) { false to "!read:" + Names.of(t) }
            if (!ok) w.miss("R5:$where")
            ctx.side += "basis ${Esc.tok(where)} o${id(o)} pre S3 ${if (ok) "ok" else "undetermined"} R5 value=${Esc.tok(s)},unit=count"
        }

        /** 근거 원자 전부가 성립할 때만 안정이다. 객체별 원자는 그 객체의 필드로 판정한다. [r1Pre]는 값 판독 전의 R1 판정이다. */
        private fun stable(o: Any, r: Row, v: Any?, r1Pre: Boolean): Boolean {
            var ok = ctx.facts.synthetic || r.lock != "rec" ||
                ctx.frozen.status["rec"] == "taken" ||
                (ctx.frozen.status["rec"] == "initialOnly" && "D7-13" !in r.basis)
            for (a in r.basis) {
                val pass = when (a) {
                    "R1" -> r1Pre
                    "R2" -> Reflect.unwrap(v) != null
                    "ex:bodyEnd" -> try { Reflect.get(o, "bodyEnd") != null } catch (t: Throwable) { false }
                    "ex:bodyEnded" -> try { Reflect.unwrap(Reflect.get(o, "bodyEnded")) == true } catch (t: Throwable) { false }
                    else -> ctx.facts.ok(a)
                }
                if (!pass) { ok = false; if (!ctx.facts.synthetic) { failedAtoms += a; w.miss("basis:$a") } }
            }
            return ok
        }

        private val r1Seen = IdentityHashMap<Any, Boolean>()

        /**
         * 기록 r4 R1(D8 r4:40–42). K9(cleaning == true, callbacks == 0)가 서야 한다. FIRST가 아니면 초기값이 안정이다.
         * FIRST면 completedNs를 먼저 읽고 non-null이면 D7-2로 안정이다. Attempt마다 판정 경로를 일시 계수와 같은 쪽에 한 번 남긴다.
         * 한 Walk 안에서 같은 Attempt의 두 필드는 첫 판정을 함께 쓴다(D8 기록 r4:42, V0 r2 ③). 두 번째 Walk는 따로 판정한다.
         */
        private fun r1(o: Any): Boolean {
            if (ctx.facts.synthetic) return true
            r1Seen[o]?.let { return it }
            val (ok, why) = if (!ctx.facts.ok("K9")) false to "K9" else try {
                val raw = Reflect.get(o, "raw")
                val src = (if (raw == null) null else Reflect.get(raw, "source")) as? kotlin.Enum<*>
                when {
                    raw == null -> false to "raw"
                    src == null -> false to "source"
                    src.name != "FIRST" -> true to "notFirst"
                    Reflect.get(o, "completedNs") != null -> true to "D7-2"
                    else -> false to "completedNs"
                }
            } catch (t: Throwable) { false to "read:" + Names.of(t) }
            r1Seen[o] = ok
            ctx.side += "basis R1 o${id(o)} pre ${Atoms.sOf("R1")} ${if (ok) "ok" else "undetermined"} R1 path=${Esc.tok(why)}"
            return ok
        }

        // ---- S4 자료의 투영 ----

        private fun s4Field(r: Row, where: String): String {
            val d = ctx.s4
            val c = d?.copy
            if (d == null || c == null) { w.miss("s4:$where"); return "!s4" }
            var ok = d.accepted
            for (a in r.basis) if (a != "S4" && !ctx.facts.ok(a)) { ok = false; failedAtoms += a; w.miss("basis:$a") }
            if (!d.accepted) w.miss("basis:S4")
            val item = if (r.field == "issues" || r.field == "first") r.field else "stopped"
            // 시도 사본에서 읽지 못한 자료는 그 자료만 결측이다. 나머지 자료의 사본은 그대로 낸다.
            val failed = item in c.failed
            if (failed) { ok = false; w.miss("s4read:$where") }
            val t = when (item) {
                "issues" -> c.issues?.let { coll(CollCopy("java.util.ArrayList", it, it), M.Gram("code"), where) } ?: "!s4read"
                "first" -> if (c.firstCopy != null) thrCopy(c.firstCopy) else if (failed) "!s4read" else "null"
                // 확보한 Stop 사본은 사후 판독이 실패해도 미확정 표시와 함께 낸다(설계 r5:151, V0 r2 ④).
                else -> if (c.stop != null) exp(c.stop, where) else if (failed) "!s4read" else "null"
            }
            return if (ok) t else "?$t"
        }

        private fun thrCopy(tc: ThrCopy): String {
            val n = id(tc.ref)
            if (thrDone.put(tc.ref, true) != null) return "t$n"
            if (!tc.ok) {
                // 형식 또는 원인 코드 문법 확인에 실패한 사본이다. 접근자를 부르지 않았으므로 나머지 칸은 비어 있다.
                w.miss("s4thr:t$n")
                w.line("T", "t$n ${tc.cls} code=${tc.code} cause=! sup=! frames=!")
                return "t$n"
            }
            val cause = tc.cause?.let { "o" + id(it) + ":" + Names.of(it) } ?: "null"
            val sup = if (tc.supCopies.size == tc.sup.size) tc.supCopies.map { thrCopy(it) }
                else tc.sup.map { "o" + id(it) + ":" + Names.of(it) }
            val fr = frameList(tc.frames)
            w.line("T", "t$n ${tc.cls} code=${tc.code} cause=$cause sup=[${sup.joinToString(",")}] frames=$fr")
            return "t$n"
        }

        /**
         * S4 밖 예외(I2Wire.failure·Single.sendFailure·RigHooks.miClockFailure). 승인 monitor 목록(설계 r5:162–170)은 S4의
         * Throwable뿐이므로 접근자(stackTrace·cause·suppressed·message)를 부르지 않는다. 동일성 번호와 정제 class 이름만 내고
         * 결측으로 둔다(잠금 부록 r1.1 §6 3항). 승인 확장은 F3d 범위 밖이다.
         */
        private fun thr(v: Any, where: String): String {
            if (v !is Throwable) return bad(where, v)
            w.miss("monitor:$where")
            return "!monitor:o" + id(v) + ":" + Names.of(v)
        }

        private fun frameList(fr: List<StackTraceElement>): String {
            val n = ++containers
            val body = fr.map { frame(it) }
            w.line("FL", "c$n size=${fr.size} [${body.joinToString(",")}]")
            return "c$n"
        }

        private fun frame(e: StackTraceElement): String {
            frames[e]?.let { return "f$it" }
            val n = frames.size + 1
            frames[e] = n
            val c = Names.cls(e.className) ?: "?"
            val m = Names.method(e.methodName) ?: "?"
            val file = Names.file(e.fileName) ?: "?"
            w.line("F", "f$n ${Esc.tok(c)} ${Esc.tok(m)} ${Esc.tok(file)} ${e.lineNumber}")
            return "f$n"
        }

        // ---- 컨테이너 ----

        private fun unapproved(v: Any, where: String): String {
            w.miss("impl:" + Names.of(v))
            return "!impl:" + Names.of(v)
        }

        private fun coll(v: Any, elem: M, where: String): String {
            val impl: String
            val items: List<Any?>
            when {
                v is CollCopy -> { impl = v.impl; items = v.items }
                v is Unapproved -> return unapproved(v.original, where)
                v is Collection<*> -> {
                    if (Containers.synced(v)) { w.miss("unfrozen:$where"); return "!unfrozen" }
                    if (!Containers.coll(v)) return unapproved(v, where)
                    impl = v.javaClass.name; items = Containers.items(v)
                }
                v.javaClass.isArray && !v.javaClass.componentType.isPrimitive -> {
                    impl = v.javaClass.name
                    items = (0 until java.lang.reflect.Array.getLength(v)).map { java.lang.reflect.Array.get(v, it) }
                    val n = ++containers
                    val body = items.mapIndexed { i, e -> token(e, elem, "$where[$i]", "null") }
                    w.line("A", "c$n ${Names.cls(impl) ?: "array"} size=${items.size} [${body.joinToString(",")}]")
                    return "c$n"
                }
                else -> return bad(where, v)
            }
            val n = ++containers
            val body = items.mapIndexed { i, e -> token(e, elem, "$where[$i]", "null") }
            w.line("C", "c$n ${Names.cls(impl) ?: "unnamed"} size=${items.size} [${body.joinToString(",")}]")
            return "c$n"
        }

        private fun map(v: Any, km: M, vm: M, where: String): String {
            val impl: String
            val entries: List<Pair<Any?, Any?>>
            when (v) {
                is MapCopy -> { impl = v.impl; entries = v.entries }
                is Unapproved -> return unapproved(v.original, where)
                is Map<*, *> -> {
                    if (Containers.synced(v)) { w.miss("unfrozen:$where"); return "!unfrozen" }
                    if (!Containers.map(v)) return unapproved(v, where)
                    impl = v.javaClass.name; entries = Containers.entries(v)
                }
                else -> return bad(where, v)
            }
            val n = ++containers
            val body = entries.mapIndexed { i, (k, x) ->
                val key = token(k, km, "$where{$i}", "null")
                // 기기 FCM 토큰 값은 VAL 번호도 남기지 않는다(범위의 출력 금지 항목). 값을 판독·투영하지 않는다.
                val value = if (km is M.Lit && km.set == "queryParam" && k == DEVICE_TOKEN) "~credential"
                    else token(x, vm, "$where[$i]", "null")
                "$key=$value"
            }
            w.line("K", "c$n ${Names.cls(impl) ?: "unnamed"} size=${entries.size} {" + body.joinToString(",") + "}")
            return "c$n"
        }

        private fun pair(v: Any, m: M.PairOf, where: String): String {
            val (a, b) = when (v) {
                is PairCopy -> v.first to v.second
                is Pair<*, *> -> v.first to v.second
                else -> return bad(where, v)
            }
            val n = ++containers
            w.line("C", "c$n kotlin.Pair size=2 [${token(a, m.first, "$where.first", "null")},${token(b, m.second, "$where.second", "null")}]")
            return "c$n"
        }

        // ---- 판정 단계 ----

        fun stages(marks: List<Mark>, lost: Int, present: Boolean, orphan: Int, originNs: Long) {
            for ((i, mk) in marks.withIndex()) {
                val v = mk.value
                val value = when (v) {
                    null -> "null"
                    is Throwable -> "t" + id(v)
                    is List<*> -> coll(v, M.Gram("code"), "stage:${mk.stage}")
                    else -> exp(v, "stage:${mk.stage}")
                }
                w.line("stage", "$i ${Esc.tok(mk.stage)} ${Esc.tok(mk.event)} ns=${mk.nanoTime - originNs} value=$value")
            }
            w.line("stage", "summary count=${marks.size} lost=$lost orphan=$orphan state=${if (present) "present" else "absent"}")
            if (lost != 0 || orphan != 0 || !present) w.miss("stage")
            checks(marks)
        }

        /**
         * 단계 표식의 상호 대조(A4-3). 같은 (단계, 사건)은 한 번뿐이다. 아래 단계에 done이 있으면 그보다 앞선 enter가 있다.
         * returned.done의 값은 Verdict이고 execute.done의 값과 같은 객체이며 그 뒤다. driver.read는 있어야 하며, 그 값이 null이면 attached가
         * 없고, Throwable이면 같은 객체의 attached가 뒤에 있고 S4 사본의 first와 같은 객체다(F:241–252는 first를 한 번만 정한다).
         * done이 없는 것은 실패 경로일 수 있으므로 결측이 아니다. 검사가 실패하면 결측으로 남긴다.
         */
        private fun checks(marks: List<Mark>) {
            val at = HashMap<String, Int>()
            var dup = 0
            for ((i, mk) in marks.withIndex()) if (at.put(mk.stage + "/" + mk.event, i) != null) dup++
            fun idx(st: String, ev: String) = at["$st/$ev"]
            fun value(st: String, ev: String) = idx(st, ev)?.let { marks[it].value }
            val order = PAIRED.filter { st -> idx(st, "done")?.let { d -> idx(st, "enter")?.let { it < d } != true } == true }
            val ret = idx("returned", "done")
            val returned = when {
                ret == null -> "-"
                value("returned", "done") is S64cMiEvidence.Verdict &&
                    idx("execute", "done").let { it != null && it < ret } && value("returned", "done") === value("execute", "done") -> "ok"
                else -> "bad"
            }
            val read = idx("driver", "read")
            val attached = idx("driver", "attached")
            val rv = value("driver", "read")
            val driver = when {
                read == null -> "absent"
                rv == null -> if (attached == null) "ok" else "bad"
                rv !is Throwable -> "bad"
                attached != null && attached > read && value("driver", "attached") === rv -> "ok"
                else -> "bad"
            }
            val c = ctx.s4?.copy
            val s4first = when {
                rv !is Throwable -> "-"
                c == null || "first" in c.failed -> "unread"
                c.first === rv -> "ok"
                else -> "bad"
            }
            w.line("stage", "checks dup=$dup order=${if (order.isEmpty()) "ok" else order.joinToString("+")} returned=$returned " +
                "driver=$driver s4first=$s4first")
            if (dup != 0) w.miss("stage:dup")
            for (st in order) w.miss("stage:order:$st")
            if (returned == "bad") w.miss("stage:returned")
            if (driver != "ok") w.miss("stage:driver")
            if (s4first == "bad") w.miss("stage:s4first")
        }

        /**
         * Recorder `values` 동결 사본의 공간별 항목(범위 r5:172–176). 공간마다 원소 수와 번호 검사(1..n 유일)를 내고, 항목마다
         * 번호, 키를 같은 Walk의 규칙으로 다시 투영한 결과, 승인 구성요소를 낸다. uid·grant는 번호만 낸다. 재투영이 같은
         * 번호로 돌아오지 않거나 번호가 어긋나면 결측이다. 출력은 번호 순서다.
         */
        fun spaces() {
            val sp = ctx.spaces
            for (name in SPACE_ORDER) {
                val list = sp.entries[name] ?: emptyList()
                val nums = list.map { it.second }
                val numbersOk = nums.toSet() == (1..list.size).toSet() && nums.size == list.size
                w.line("spaces", "table=$name size=${list.size} numbers=${if (numbersOk) "ok" else "bad"}")
                if (!numbersOk) w.miss("spaces:numbers:$name")
                for ((key, n) in list.sortedBy { it.second }) {
                    val where = "spaces:$name#$n"
                    val projected = when {
                        key == null -> { w.miss("null:$where"); "!null" }
                        name == "uid" -> if (key is String) space("uid", key, where) else bad(where, key)
                        name == "grant" -> if (key is Long) grant(key, where) else bad(where, key)
                        else -> space(name, key, where)
                    }
                    if (projected != "#$n") w.miss("spaces:map:$name")
                    // uid·grant는 KEY_CLASS에 없으므로 언제나 "-"다. 그 밖의 공간도 키 class가 그 공간의 class일 때만 낸다(V0 r2 ⑪).
                    val parts = if (key != null && key.javaClass.name == RecorderSpaces.KEY_CLASS[name])
                        exp(key, where) else "-"
                    w.line("spaces", "entry=$name number=$n key=$projected parts=$parts")
                }
            }
            for (name in sp.entries.keys) if (name !in SPACE_ORDER) {
                w.line("spaces", "table=!lit:${value(name, "spaces:unknown")} unknown")
                w.miss("spaces:unknown")
            }
        }
    }


    // ---- 실행별 세션(D2.2 판독 순서) ----------------------------------------------------------------------

    /**
     * 출력 순서: begin → host·lib → budget → 잠금 동결 상태(fp) → S4의 snap·fp → S4 basis → 판독 전 basis →
     * 순회(O·S·C·K·A·F·FL·T·root·stage·spaces) → 일시 계수·R1 basis → fp walk → spaces 요약·refs → 판독 뒤 fp →
     * 판독 뒤 basis → budget → end 또는 partial.
     */
    private class Session(
        val w: Writer, val f: S64cMiFixture, val pins: Any, val marks: List<Mark>, val lost: Int,
        val present: Boolean, val orphanAtStart: Int
    ) {
        private val ids = Ids()
        private val budget = Budget()
        private val table = Table.builtin()
        private var frozen = Frozen()
        private val freezer = Freezer(table)
        private val domains = LinkedHashMap<String, Domain>()
        private val atoms = LinkedHashMap<String, Boolean>()
        private val samples = LinkedHashMap<String, String>()
        private val owners = LinkedHashMap<String, Any?>()

        fun run() {
            ids.of(f)
            begin()

            // 2·3단계: 기록 주체 종료(H2–H5 대기, H1 표본).
            val hosts = Hosts(w, f, ids, budget)
            hosts.executors()
            hosts.roots()
            hosts.budgetRow()
            val h1 = hosts.ok("H1", false)
            for (h in HS) {
                atoms[h] = hosts.ok(h, h1)
                // G = H1∧…∧H5(설계 r5:122)의 원자 하나라도 서지 않으면 그 원자를 쓰는 필드가 없어도 결측이다(V0 r2 ⑤).
                if (atoms[h] != true) w.miss("basis:$h")
                samples[h] = hosts.results.filterKeys { it == h || it.startsWith("$h/") }.entries.joinToString(",") { "${it.key}=${it.value}" }
            }

            // 4단계: F 관문 표본.
            val cleaning = Reflect.get(f, "cleaning") == true
            val fcb = (Reflect.get(f, "callbacks") as AtomicInteger).get()
            atoms["Fcleaning"] = cleaning
            atoms["K9"] = cleaning && fcb == 0
            samples["Fcleaning"] = "cleaning=$cleaning"
            samples["K9"] = "cleaning=$cleaning,callbacks=$fcb"
            owners["Fcleaning"] = f
            owners["K9"] = f
            for (a in listOf("ctor", "D7-7", "D7-8", "D7-9")) { atoms[a] = true; owners[a] = f }

            // 5단계: 잠금 아래 사본. 한 번에 한 잠금.
            val rec = Reflect.get(f, "rec")!!
            owners["seal"] = rec
            take(Domain("rec", Reflect.get(rec, "lock")!!, listOf(rec)), true, "-")
            val slots = frozen.get(rec, "slots") as? CollCopy
            val kinds = slots?.items?.mapNotNull { s ->
                s?.let { Reflect.get(it, "event") }?.let { e -> (Reflect.get(e, "kind") as? kotlin.Enum<*>)?.name }
            } ?: emptyList()
            val sealed = frozen.has(rec, "sealedAt") && frozen.get(rec, "sealedAt") != null
            atoms["seal"] = sealed
            samples["seal"] = "sealedAt=" + (if (sealed) frozen.get(rec, "sealedAt").toString() else "null") +
                ",slots=" + (slots?.items?.size?.toString() ?: "!")
            // K1(D8 기록 r4:83): (i) F:743 도달(CLEANED·CLEANUP_THROW 사건 또는 sealedAt != null), (ii) 같은 Fixture의 단계 기록에서
            // F:748 reader 진입 또는 F:750 이후 단계 도달, (iii) 그 확인 뒤 first.get() == null. 단계 기록이 온전해야 (ii)를 쓴다.
            val reached743 = slots != null && (sealed || "CLEANED" in kinds || "CLEANUP_THROW" in kinds)
            val reachedReader = present && lost == 0 && orphanAtStart == 0 &&
                marks.any { it.event == "enter" && it.stage in K1_STAGES }
            val firstAbsent = (Reflect.get(f, "first") as AtomicReference<*>).get() == null
            val k1ev = reached743 && reachedReader && firstAbsent
            val cleanupEv = "CLEANUP" in kinds
            atoms["K1"] = k1ev
            owners["K1"] = f
            samples["K1"] = "reached743=$reached743,reachedReader=$reachedReader,firstAbsent=$firstAbsent,cleanupEvent=$cleanupEv"

            val sockets = Reflect.get(f, "sockets")!!
            val sockLock = Reflect.get(sockets, "lock")!!
            // 잠금 부록 r1.1:164·228: 획득 전에 관련 K1 종료와 volatile cleanup == true를 확인한다. 서지 않으면 잡지 않는다.
            // D7-13(D8 기록 r4:49)을 먼저 세우고 그 뒤 Sockets 사본을 얻는다(V0 r2 ②).
            val socketReady = k1ev && try {
                Reflect.get(sockets, "cleanup") == true
            } catch (t: Throwable) {
                if (t is InterruptedException) Thread.currentThread().interrupt()
                w.fail("sockets", "cleanupPre", Names.of(t))
                false
            }
            if (socketReady) {
                d713(sockets, sockLock)
            } else {
                owners["D7-13"] = sockets
                atoms["D7-13"] = false
                samples["D7-13"] = "cleanup=refused:" + (if (k1ev) "pre" else "K1") + ",active=unread,retries=0"
            }
            // 아직 rec 외의 영역을 동결하지 않았다. 재동결 사본과 지문을 별도 저장소에서 함께 만든다.
            if (atoms["D7-13"] != true) {
                w.miss("basis:D7-13")
            } else if (frozen.status["rec"] == "taken") {
                val initial = frozen
                val recDomain = domains.getValue("rec")
                frozen = Frozen()
                take(recDomain, true, "-")
                if (frozen.status["rec"] != "taken") {
                    // take가 이미 실패를 기록했다. 최초 사본과 그 지문을 회수용으로 보존한다.
                    frozen = initial
                    frozen.status["rec"] = "initialOnly"
                }
            }
            take(Domain("sockets", sockLock, listOf(sockets)), socketReady, "K1+socketCleanup")

            val peer = Reflect.get(f, "peer")
            if (peer == null) frozen.status["mi"] = "absent"
            else {
                val mi = Reflect.get(peer, "miLock")!!
                // 투영표는 ledgerLock 행을 mi 잠금으로 적었다. 두 잠금이 다른 객체면 그 전제가 깨지므로 잡지 않는다.
                if (Reflect.get(peer, "ledgerLock") !== mi) {
                    frozen.status["mi"] = "refused:ledgerLock"
                    w.fail("S64cI2Wire.ledgerLock", "identity", "differ")
                } else take(Domain("mi", mi, listOfNotNull(peer, Reflect.get(peer, "mi"))), true, "-")
            }
            val m = Reflect.get(f, "m")
            val sends = Reflect.get(f, "sends")
            for (o in listOfNotNull(m, peer, sends)) for (r in table.of(o.javaClass)?.values ?: emptyList()) {
                if (r.lock != "self") continue
                val list = Reflect.get(o, r.field)
                val id = Names.of(o).substringAfterLast('.') + "." + r.field + "(list)"
                if (list == null) { frozen.status[id] = "absent"; continue }
                val (cond, why) = when (id) {
                    "S64cI2Wire.requests(list)" -> (atoms["H3"] == true) to "H3"
                    // 잠금 부록 r1.1 C2(170행): cleaning == true를 먼저 확인하고 callbacks == 0·H1을 본다.
                    "S64cI2Measures.queries(list)" -> (cleaning && fcb == 0 && atoms["H1"] == true) to "cleaning+callbacks+H1"
                    else -> true to "-"
                }
                take(Domain(id, list, emptyList(), o to r.field, "self"), cond, why)
            }
            if (m != null) {
                val calls = Reflect.get(m, "calls")
                if (calls != null) take(Domain("linked", Reflect.get(calls, "lock")!!, listOf(calls)), true, "-")
                else frozen.status["linked"] = "absent"
            }
            if (sends != null) {
                val recorded = frozen.get(sends, "recorded") as? CollCopy
                if (recorded == null) frozen.status["body"] = "refused:recorded"
                else recorded.items.forEachIndexed { i, ex ->
                    if (ex != null) take(Domain("body:$i", Reflect.get(ex, "bodyEnded")!!, listOf(ex), null, "body"), true, "-")
                }
            }
            val audit = Reflect.get(f, "audit")!!
            take(Domain("audit", Reflect.get(audit, "lock")!!, listOf(audit)), k1ev && cleanupEv && cleaning && fcb == 0, "K1+CLEANUP+F")
            d710(audit)
            val trace = if (m == null) null else Reflect.get(m, "trace")
            if (trace == null) frozen.status["obs"] = "absent"
            else take(Domain("obs", Reflect.get(trace, "lock")!!, listOf(trace)), k1ev, "K1")
            val queue = Reflect.get(f, "queue")
            val hold = if (queue == null) null else Reflect.get(queue, "hold")
            if (hold == null) frozen.status["hold"] = if (queue == null) "absent" else "refused:hold"
            else take(Domain("hold", Reflect.get(hold, "lock")!!, listOf(hold, queue!!)), k1ev, "K1")
            d71(trace)
            r4(m, atoms["H1"] == true)
            r7(hold)
            for ((id, st) in frozen.status) w.line("fp", "lock:${Esc.tok(id)} pre=${frozen.digests[id] ?: "-"} ${Esc.tok(st)}")

            // 5단계 S4.
            val s4 = S4(w, f, budget, ids).run()
            atoms["S4"] = s4.accepted
            owners["S4"] = f
            samples["S4"] = "snap=${s4.snapId},source=${s4.source}"
            r3(queue, hold, kinds, s4)
            s4Basis(s4)

            // 판독 전 근거.
            for ((a, ok) in atoms) basis(a, "pre", ok)

            // 순회: 같은 사본·같은 번호표로 두 번 순회해 잠금 없는 판독의 변화를 검출한다.
            val spaces = recorderSpaces(rec)
            val ctx = WalkContext(table, ids, spaces, Facts(atoms, false), frozen, s4)
            ctx.fixture = f
            ctx.recorder = rec
            val originNs = Reflect.get(rec, "originNs") as Long
            // 두 순회는 각각 실패를 가둔다. 첫 순회의 사본은 두 번째 순회가 실패해도 보존한다(A5-10).
            val a = Buf()
            val okA = walk(a, ctx, originNs, "pre")
            val sideA = ArrayList(ctx.side)
            ctx.side.clear()
            val b = Buf()
            val okB = walk(b, ctx, originNs, "post")
            w.flush(a)
            for (line in sideA) w.line("basis", line.removePrefix("basis "))
            val da = a.digest()
            val db = b.digest()
            val same = okA && okB && da == db
            w.line("fp", "walk pre=${if (okA) da.substring(0, 32) else "!"} post=${if (okB) db.substring(0, 32) else "!"} " +
                if (same) "same" else "differ")
            if (!same) w.miss("fp:walk")

            // D4 값 공간과 refs.
            spacesRows(spaces)

            // 6단계: 판독 뒤 재확인.
            for ((id, d) in domains) {
                val pre = frozen.digests[id]
                val post = try { freezer.refingerprint(d) } catch (t: Throwable) {
                    if (t is InterruptedException) Thread.currentThread().interrupt()
                    "!" + Names.of(t)
                }
                w.line("fp", "lock:${Esc.tok(id)} pre=$pre post=${Esc.tok(post)} ${if (pre == post) "same" else "differ"}")
                if (pre != post) w.miss("fp:$id")
            }
            val h1Post = hosts.recheck().values.all { it == "completed" }
            val cleaningPost = Reflect.get(f, "cleaning") == true
            val fcbPost = (Reflect.get(f, "callbacks") as AtomicInteger).get()
            val activePost = (Reflect.get(sockets, "active") as AtomicInteger).get()
            val auditCbPost = (Reflect.get(audit, "callbacks") as AtomicInteger).get()
            samples["H1"] = "recheck=" + (if (h1Post) "completed" else "active")
            samples["H2"] = "neverCreatedRecheck"
            samples["K9"] = "cleaning=$cleaningPost,callbacks=$fcbPost"
            samples["D7-13"] = "active=$activePost"
            samples["D7-10"] = "callbacks=$auditCbPost"
            val post = linkedMapOf(
                "H1" to h1Post,
                "H2" to (atoms["H2"] == true && hosts.neverPost(h1Post)),
                "K9" to (cleaningPost && fcbPost == 0),
                "D7-13" to (atoms["D7-13"] == true && activePost == 0),
                "D7-10" to (atoms["D7-10"] == true && auditCbPost == 0)
            )
            for ((k, ok) in post) {
                basis(k, "post", ok)
                if (atoms[k] == true && !ok) w.miss("post:$k")
            }
            hosts.budgetRow()
            if (Thread.currentThread().isInterrupted) w.fail("dump", "interrupt", "set")
        }

        /** 한 번의 순회. 예외는 이 순회의 실패로 기록하고 거짓을 돌려준다. 그때까지의 [buf] 내용은 남는다. */
        private fun walk(buf: Buf, ctx: WalkContext, originNs: Long, which: String): Boolean = try {
            val walk = Walk(buf, ctx)
            walk.root("fixture", f)
            walk.drain()
            walk.stages(marks, lost, present, orphanAtStart, originNs)
            walk.drain()
            walk.spaces()
            walk.drain()
            true
        } catch (t: Throwable) {
            if (t is InterruptedException) Thread.currentThread().interrupt()
            w.fail("walk", which, Names.of(t))
            false
        }

        private fun begin() {
            val site = (Reflect.get(pins, "site") as S64cMiEvidence.Site).name
            val run = Reflect.get(pins, "run") as Int
            val hex = Vocab.grams.getValue("hex64")
            val parts = listOf("approval", "candidate", "plan").map { k ->
                val v = Reflect.get(pins, k) as String
                check(hex.matches(v)) { "pins:$k" }
                "$k=$v"
            }
            w.line("begin", "$VERSION site=${Esc.tok(site)} run=$run " + parts.joinToString(" "))
        }

        /** 조건이 설 때만 잠금 영역을 잡는다. 실패는 잠금 밖에서 기록하고 다음 영역으로 넘어간다. */
        private fun take(d: Domain, cond: Boolean, why: String) {
            if (!cond) { frozen.status[d.id] = "refused:$why"; w.miss("lock:${d.id}:$why"); return }
            try {
                frozen.digests[d.id] = freezer.freeze(d, frozen)
                frozen.status[d.id] = "taken"
                domains[d.id] = d
            } catch (t: Throwable) {
                if (t is InterruptedException) Thread.currentThread().interrupt()
                frozen.status[d.id] = "failed:" + Names.of(t)
                w.fail("lock:" + d.id, "copy", Names.of(t))
            }
        }

        /** 대상별 대기 마감. 대상마다 [Budget.CAP]과 S4 몫을 남긴 나머지 중 작은 쪽까지만 기다린다. */
        private fun deadline(): Long = System.nanoTime() + budget.hostWait()

        /** D7-13: Sockets 잠금 아래 cleanup == true, 잠금 해제 뒤 active == 0(마감 안 재판독). */
        private fun d713(sockets: Any, lock: Any) {
            owners["D7-13"] = sockets
            val cleanup = try { synchronized(lock) { Reflect.get(sockets, "cleanup") == true } } catch (t: Throwable) { false }
            val active = Reflect.get(sockets, "active") as AtomicInteger
            var a = active.get()
            var retries = 0
            val end = deadline()
            while (cleanup && a != 0 && System.nanoTime() < end && !Thread.currentThread().isInterrupted) {
                LockSupport.parkNanos(minOf(1_000_000L, budget.left()))
                a = active.get()
                retries++
            }
            atoms["D7-13"] = cleanup && a == 0
            // D8 기록 r4:49: 표본은 cleanup 값, active 값, 재판독 횟수다.
            samples["D7-13"] = "cleanup=$cleanup,active=$a,retries=$retries"
        }

        /** D7-10: Audit 잠금 아래 cleaning == true(사본), 잠금 해제 뒤 callbacks == 0. */
        private fun d710(audit: Any) {
            owners["D7-10"] = audit
            val taken = frozen.status["audit"] == "taken"
            val cleaning = taken && frozen.get(audit, "cleaning") == true
            val cb = (Reflect.get(audit, "callbacks") as AtomicInteger).get()
            atoms["D7-10"] = cleaning && cb == 0
            samples["D7-10"] = "lock=${frozen.status["audit"]},cleaning=$cleaning,callbacks=$cb"
        }

        /**
         * D7-1: jobs 사본의 entry마다 original 동일성, original.isCompleted, completionCallback, 그 Job 번호의
         * JOB_COMPLETION 사건 정확히 1건. 실패하면 마감 안에서 obs 영역을 다시 동결해 재판정한다.
         */
        private fun d71(trace: Any?) {
            owners["D7-1"] = trace
            if (trace == null || frozen.status["obs"] != "taken") {
                atoms["D7-1"] = false
                samples["D7-1"] = "lock=${frozen.status["obs"] ?: "absent"}"
                return
            }
            val end = deadline()
            var tries = 0
            while (true) {
                tries++
                val (ok, why) = d71Check(trace)
                if (ok || tries >= 20 || System.nanoTime() >= end || Thread.currentThread().isInterrupted) {
                    atoms["D7-1"] = ok
                    samples["D7-1"] = "tries=$tries,result=$why"
                    return
                }
                LockSupport.parkNanos(2_000_000L)
                val d = domains.getValue("obs")
                val fresh = Frozen()
                try { frozen.digests["obs"] = freezer.freeze(d, fresh) } catch (t: Throwable) {
                    if (t is InterruptedException) Thread.currentThread().interrupt()
                    atoms["D7-1"] = false
                    samples["D7-1"] = "tries=$tries,refreeze=${Names.of(t)}"
                    return
                }
                for ((o, v) in fresh.values) frozen.values[o] = v
            }
        }

        private fun d71Check(trace: Any): Pair<Boolean, String> {
            val jobs = frozen.get(trace, "jobs") as? MapCopy ?: return false to "jobs"
            val idm = frozen.get(trace, "ids") as? MapCopy ?: return false to "ids"
            val events = frozen.get(trace, "events") as? CollCopy ?: return false to "events"
            val byId = IdentityHashMap<Any, Int>()
            for ((k, v) in idm.entries) if (k != null && v is Int) byId[k] = v
            for ((k, wv) in jobs.entries) {
                if (k !is Job || wv == null) return false to "entry"
                if (Reflect.get(wv, "original") !== k) return false to "original"
                if (!k.isCompleted) return false to "active"
                if (Reflect.get(wv, "completionCallback") != true) return false to "callback"
                val id = byId[k] ?: return false to "unnumbered"
                val n = events.items.count { e ->
                    e != null && Reflect.get(e, "kind") == "JOB_COMPLETION" && Reflect.get(e, "subject") == id && Reflect.get(e, "job") == id
                }
                if (n != 1) return false to "events=$n"
            }
            return true to "jobs=${jobs.entries.size}"
        }

        /** R4(D7-12): H1 뒤 reservations·processed·abandoned 사본이 모두 비었다. */
        private fun r4(m: Any?, h1: Boolean) {
            owners["R4"] = m
            owners["D7-12"] = m
            if (m == null) {
                atoms["R4"] = false; atoms["D7-12"] = false
                samples["R4"] = "absent"; samples["D7-12"] = "absent"
                return
            }
            val sizes = listOf("reservations", "processed", "abandoned").map { n -> (frozen.get(m, n) as? CollCopy)?.items?.size }
            val ok = h1 && sizes.all { it == 0 }
            atoms["R4"] = ok
            atoms["D7-12"] = ok
            samples["R4"] = "h1=$h1,sizes=" + sizes.joinToString("/") { it?.toString() ?: "!" }
            samples["D7-12"] = samples.getValue("R4")
        }

        /** R7: LoopHold 잠금 아래 target == null(K1 증거가 있을 때만 그 잠금을 잡는다). I2가 아니면 해당 없음. */
        private fun r7(hold: Any?) {
            owners["R7"] = hold
            if (hold == null) { atoms["R7"] = true; samples["R7"] = "notApplicable"; return }
            val taken = frozen.status["hold"] == "taken"
            val target = frozen.get(hold, "target")
            val kept = frozen.get(hold, "kept")
            atoms["R7"] = taken && target == null
            samples["R7"] = "lock=${frozen.status["hold"]},target=${target != null},kept=${kept != null}"
        }

        /** R3: LoopHold·Queue 사본으로 Queue fault 경로의 종료를 판정한다. I2가 아니면 fault 경로가 없다. */
        private fun r3(queue: Any?, hold: Any?, kinds: List<String>, s4: S4Data) {
            owners["R3"] = queue
            if (queue == null) { atoms["R3"] = true; samples["R3"] = "notApplicable"; return }
            val h = if (hold != null && frozen.status["hold"] == "taken") hold else null
            val target = h?.let { frozen.get(it, "target") }
            val kept = h?.let { frozen.get(it, "kept") }
            val heldJob = h?.let { frozen.get(it, "heldJob") }
            val heldThread = h?.let { frozen.get(it, "heldThread") }
            val park = if (h != null) frozen.get(queue, "park") else null
            val firstNull = s4.accepted && s4.copy?.first == null
            val (ok, rule) = when {
                h == null -> false to "lock"
                target != null || kept != null -> false to "1"
                heldJob == null && heldThread == null -> true to "2"
                heldJob != null && park != null && "CLEANED" in kinds && firstNull -> true to "3"
                else -> false to "4"
            }
            atoms["R3"] = ok
            samples["R3"] = "rule=$rule,heldJob=${heldJob != null},park=${park != null},firstNull=$firstNull"
        }

        /** 범위 §2.12 (a) 세 자료의 basis 행과 (e) Stop 게시 미확인. */
        private fun s4Basis(s4: S4Data) {
            val tag = if (s4.accepted) "t S4 ok ${s4.snapId}" else "post S4 undetermined ${s4.snapId}"
            val rec = Reflect.get(f, "rec")!!
            for ((d, o) in listOf("S64cMiFixture.first" to f, "S64cMiFixture.stopped" to f, "S64cMiRecorder.issues" to rec)) {
                w.line("basis", "$d o${ids.of(o)} $tag source=${Esc.tok(s4.source)}")
            }
            val c = s4.copy
            // stopped를 읽지 못했으면 게시 여부 자체가 미확정이므로 stopUnpublished로 적지 않는다(V0 r2 ④).
            if (c != null && c.first != null && c.stop == null && "stopped" !in c.failed) {
                w.line("basis", "S64cMiFixture.stopped o${ids.of(f)} post S4 undetermined ${s4.snapId} stopUnpublished")
                w.miss("S4:stopUnpublished")
            }
            if (!s4.accepted) w.miss("basis:S4")
        }

        private fun basis(a: String, at: String, ok: Boolean) {
            val o = owners[a]
            val who = if (o == null) "-" else "o" + ids.of(o)
            w.line("basis", "${Esc.tok(a)} $who $at ${Atoms.sOf(a)} ${if (ok) "ok" else "undetermined"} ${Esc.tok(a)} ${Esc.tok(samples[a] ?: "-")}")
        }

        private fun recorderSpaces(rec: Any): RecorderSpaces {
            if (frozen.status["rec"] != "taken") {
                w.miss("spaces:rec")
                if (!frozen.has(rec, "values") || !frozen.has(rec, "refs"))
                    return RecorderSpaces.EMPTY
            }
            return RecorderSpaces.of(frozen.get(rec, "values"), frozen.get(rec, "refs"))
                ?: run { w.fail("S64cMiRecorder.values", "spaces", "shape"); RecorderSpaces.EMPTY }
        }

        private fun spacesRows(s: RecorderSpaces) {
            val other = OTHER.joinToString(" ") { "$it=${s.other[it]?.size ?: 0}" }
            w.line("spaces", "uid=${s.uid.size} grant=${s.grant.size} $other refs=${s.refs.size} lossy=[" +
                s.lossy.joinToString(",") { if (it in SPACE_ORDER) Esc.tok(it) else "!unknown" } + "]")
            if (s.lossy.isNotEmpty()) w.miss("spaces:lossy")
            for ((o, n) in s.refs) w.line("refs", "o${ids.of(o)} $n ${Names.of(o)}")
        }

        companion object {
            val HS = listOf("H1", "H2", "H3", "H4", "H5")
            /** D8 기록 r4:83 (ii)의 단계: F:748 reader와 F:750 이후 execute 내부 단계. */
            val K1_STAGES = setOf("reader", "beforeSeal", "seal", "sealed", "prefixRead", "earlyEffect")
            val OTHER = listOf("marker", "stamp", "binding", "contest")
        }
    }


    internal object Vocab {
        val grams: Map<String, Regex> = mapOf(
            "class" to Regex("""(?:[A-Za-z_${'$'}][A-Za-z0-9_${'$'}]{0,127}\.)+[A-Za-z_${'$'}][A-Za-z0-9_${'$'}]{0,127}|NoGrant|PremiumConfirmed|FreeConfirmed|Pending|Rejected|TopicSubscriptionSnapshot|indy"""),
            "code" to Regex("""(?:prefix:)?(?:(?:RECORD|MI|EFFECT|TRACE|HEADER|AUDIT|QUEUE|ACK|JOIN|END|CLEANUP|SEND|TIME|I1|I3|JOB|WIRE|HOLD|SETTLE|REST)(?:/[A-Za-z][A-Za-z0-9_]*(?:-[a-z][a-z0-9]*)*)+(?::[A-Za-z_${'$'}][A-Za-z0-9_${'$'}]*|:)?|contract\(MI-B-I1\):admitsAnswer/IDENTITY_LOST)|RECORD|MI|EFFECT|MI-B-I1|TRACE|HEADER|AUDIT|QUEUE|ACK|JOIN|END|CLEANUP|SEND|TIME|I1|I3|JOB|WIRE|HOLD|SETTLE|unprepared|site|owner|ledger|resend|gate|deadline|precondition\((?:K1j|D19|M1k|B04-I[123])\):[a-z0-9]+(?:-[a-z0-9]+)*(?::[a-z0-9]+(?:-[a-z0-9]+)*)*"""),
            "desc" to Regex("""\((?:\[*(?:[ZBCSIJFD]|L[A-Za-z_${'$'}][A-Za-z0-9_${'$'}]*(?:/[A-Za-z_${'$'}][A-Za-z0-9_${'$'}]*)*;))*\)(?:V|\[*(?:[ZBCSIJFD]|L[A-Za-z_${'$'}][A-Za-z0-9_${'$'}]*(?:/[A-Za-z_${'$'}][A-Za-z0-9_${'$'}]*)*;))"""),
            "eventKind" to Regex("""JOB_COMPLETION|QUERY_START|FETCH_ENTRY|FETCH_EXIT|FETCH_CANCEL_RETHROW|FETCH_FAILURE_RETHROW|IO_ENTRY|IO_RETURN|IO_EXIT|IO_CANCEL_RETHROW|IO_FAILURE_RETHROW|ISSUE_ENTRY|ISSUE_RETURN|ISSUE_EXIT|ISSUE_CANCEL_RETHROW|ISSUE_FAILURE_RETHROW|STORE_ORIGINAL_RECORD|RESERVATION_ORIGINAL_MARKER|RESERVATION_ORIGINAL_GRANT|RESERVATION_PROCESSED|BODY_READ_ENTER|BODY_READ_EXIT|BODY_CLOSE_EXIT|BODY_NORMAL_RELEASE|BODY_CLEANUP_RELEASE|CALL_CREATED|EXCHANGE_ALLOCATED|ORIGINAL_SOURCE_RESULT_(?:Answered|Unauthenticated)|STORE_RETURN_token_(?:true|false)_owner_(?:true|false)|PROBE_DELAY_REQUEST_-?[0-9]{1,10}|RESERVATION_ARITY3_ORDER_-?[0-9]{1,19}_P_(?:-?[0-9]{1,19}|null)|ACCESS_PUBLICATION_P_-?[0-9]{1,19}"""),
            "hex" to Regex("""[0-9a-f]{64}"""),
            "jar" to Regex("""[A-Za-z0-9][A-Za-z0-9._+-]{0,127}\.jar"""),
            "member" to Regex("""[A-Za-z_${'$'}][A-Za-z0-9_${'$'}-]{0,127}|<init>|<clinit>"""),
            "method" to Regex("""[A-Za-z_][A-Za-z0-9_]{0,127}|<init>|<clinit>"""),
            "op" to Regex("""subscribe|unsubscribe"""),
            "path" to Regex("""/ws|/api/(?:news|entitlements|register-device|notification-settings(?:/-?[0-9]{1,10})?|notification-logs|source-notification-settings(?:/-?[0-9]{1,10})?|source-notification-logs|comparison-alerts(?:/-?[0-9]{1,10})?|comparison-notification-logs|user/me/ordered|v2/(?:free/snapshot|topics/snapshot|graph/(?:catalog|tab)))"""),
            "topic" to Regex("""fx:(?:usd|jpy|eur)-krw|usdt:krw|dxy:spot|krx:usd-krw-futures"""),
            "mi" to Regex("""MI/(?:admissionDelegate|identityReturn|discardReturn|identityEntry|answerBefore|identityExit|resumeEffect|runtimeClock|sourceReturn|answerApply|earlyEffect|grantResult|publication|sourceEntry|beforeCall|cancelPath|queryStart|settlement|sourceExit|tabRelease|authority|bootstrap|coroutine|delegated|firstIdle|issuerEnd|issuerRun|tabReturn|assemble|pacClock|stimulus|wireSend|cleanup|command|discard|lastTab|prepare|renewal|userEnd|encode|issuer|audit|entry|first|grant|issue|sleep|base|live|pull|sent)/(?:[A-Za-z_${'$'}][A-Za-z0-9_${'$'}]{0,127}\.)+[A-Za-z_${'$'}][A-Za-z0-9_${'$'}]{0,127}"""),
            "hex64" to Regex("""[0-9a-f]{64}"""),
            "simpleClass" to Regex("""[A-Za-z_${'$'}][A-Za-z0-9_${'$'}]{0,127}"""),
            "slotState" to Regex("""BUFFERED|NOT_BUFFERED/[A-Za-z_${'$'}][A-Za-z0-9_${'$'}]{0,127}"""),
            "slotType" to Regex("""Transport\.[A-Za-z_${'$'}][A-Za-z0-9_${'$'}]{0,127}|[A-Za-z_${'$'}][A-Za-z0-9_${'$'}]{0,127}"""),
            "termDetail" to Regex("""-?[0-9]{1,10}|(?:[A-Za-z_${'$'}][A-Za-z0-9_${'$'}]{0,127}\.)+[A-Za-z_${'$'}][A-Za-z0-9_${'$'}]{0,127}""")
        )
        val lits: Map<String, Set<String>> = mapOf(
            "admissionStack" to setOf("liveFence2516", "authority2548", "admitsAnswer", "L3718", "admit", "settle", "drive"),
            "attemptSource" to setOf("FIRST", "RENEWAL", "RECOVERY", "MANUAL", "PERMIT"),
            "audit" to setOf("IMPLEMENTED", "INCOMPLETE"),
            "cancelStep" to setOf("X.cancel", "W.cancel", "end", "retireIdentity", "enforceLiveIdentity", "admitsAnswer", "L3718", "admit", "settle", "drive", "reconsider2686", "dispatch2147", "handle"),
            "commandPurpose" to setOf("FIRST_DELIVERY", "REVALIDATION", "LEASE_RENEWAL", "LEASE_RENEWAL_WITH_REVALIDATION"),
            "contestPhase" to setOf("NONE", "AWAITING", "HOLD", "OPEN"),
            "controlState" to setOf("IDLE", "PENDING", "ACKNOWLEDGED", "FAILED"),
            "deliveryOrigin" to setOf("NewContext"),
            "discardStack" to setOf("discard", "releaseKrxAttempt", "run429"),
            "endReason" to setOf("AUTHORITATIVE_LOSS", "CAPABILITY_REVOKED", "SIGNED_OUT", "IDENTITY_CHANGED", "UNVERIFIED_START", "SEALED"),
            "expiryField" to setOf("expiryTimer", "krxExpiryTimer"),
            "fieldsKey" to setOf("admitAnswer", "onAcknowledged"),
            "freeTab" to setOf("NEWS", "TETHER", "USD", "JPY", "EUR"),
            "holdTime" to setOf("NA", "BODY_READ_ENTER"),
            "intervalProof" to setOf("C806-815/T1040/T3981", "C816/T3708-3710/T3897", "C902/T3793/T2278/T2305"),
            "lineTable" to setOf("OFFLINE_REVIEWED"),
            "pathKey" to setOf("probe", "typed", "discard", "cancel", "live", "authority"),
            "phase" to setOf("entry", "assemble", "first", "renewal", "base", "stimulus", "command", "settlement", "audit"),
            "proofItem" to setOf("linesAndCalls", "noOtherResult", "ledgersAndContest", "allTimers", "allDelegates", "allResources"),
            "publicationReason" to setOf("QUERY", "REJECTION", "BINDING", "SIGNAL"),
            "queryOrigin" to setOf("CALLER", "SCHEDULED"),
            "queryParam" to setOf("tab", "period", "topic", "device_token", "asset", "limit", "diff_type", "currency", "fresh_premium", "hours"),
            "rangeName" to setOf("publication", "start", "identity", "fetch", "apply", "clock", "edge", "effect", "timer", "floor", "issuer", "exchange", "rest", "probe", "trace", "retirement", "feed", "grant", "kWrite", "grantResult", "sourceResult", "storeLoad", "registration", "reserve", "processed", "abandoned", "handover", "attempt", "discard", "decode", "commandTimer", "schedule", "approval", "body", "io"),
            "refreshIntent" to setOf("IF_STALE", "FORCE_ENTITLEMENTS", "FORCE_PREMIUM"),
            "rejectError" to setOf("krx_entitlement_required"),
            "rejectionError" to setOf("krx_entitlement_required", "topics_disabled", "topic_unavailable", "unknown_topic", "premium_required"),
            "resource" to setOf("QUERY", "FETCH", "IO", "BODY", "REST", "PROBE"),
            "resourceType" to setOf("QUERY", "FETCH", "IO", "BODY", "REST", "PROBE"),
            "retireDisposition" to setOf("OPEN_CONNECTION_BOUND", "LOCAL_CONNECTION_ENDED", "SUPERSEDED_BY_NEW_CAPTURE"),
            "retireWire" to setOf("SKIPPED_CLOSED", "SKIPPED_NEWER_CAPTURE", "ACCEPTED_UNCONFIRMED", "FAILED_FALSE", "FAILED_EXCEPTION"),
            "row" to setOf("B04-I1", "B04-I2", "B04-I3"),
            "setting" to setOf("coroutines", "dispatcher", "reader", "layout"),
            "space" to setOf("uid", "grant", "marker", "stamp", "binding", "contest"),
            "stackLabel" to setOf("admitsAnswer", "L3718", "admit", "settle", "drive", "X.cancel", "W.cancel", "end", "retireIdentity", "enforceLiveIdentity"),
            "stage" to setOf("encode", "client", "server"),
            "termCallback" to setOf("onClosed", "onFailure"),
            "transportStage" to setOf("NEW", "OPEN", "FINISHED"),
            "where" to setOf("admissionDelegate", "answerApply", "answerBefore", "assemble", "audit", "authority", "base", "beforeCall", "bootstrap", "cancelPath", "cleanup", "command", "coroutine", "delegated", "discard", "discardReturn", "earlyEffect", "encode", "entry", "first", "firstIdle", "grant", "grantResult", "identityEntry", "identityExit", "identityReturn", "issue", "issuer", "issuerEnd", "issuerRun", "lastTab", "live", "pacClock", "prepare", "publication", "pull", "queryStart", "renewal", "resumeEffect", "runtimeClock", "sent", "settlement", "sleep", "sourceEntry", "sourceExit", "sourceReturn", "stimulus", "tabRelease", "tabReturn", "userEnd", "wireSend"),
            "zone" to setOf("ws", "api")
        )
    }

    /** 내장 투영표(생성기 gen.r5.py 산출). 형식은 [Table.parse]. */
    internal object TableText {
        private const val T0 = "=com.jay.fxi.budget.S64cCallLink\nfetch\tEXP\tnull\t-\tctor\nissue\tEXP\tnull\t-\tctor\n=com.jay.fxi.budget.S64cFetchLink\nioJob\tREF\tuninit\t-\tH1,D7-8\nquery\tEXP\tnone\t-\tctor\ntrace\tEXP\tnone\t-\tctor\n=com.jay.fxi.budget.S64cI2Measures\nabandoned\tL[EXP]\tnone\tself\tR4\narmEntryMarker\tSPACE:marker\tnull\t-\tH1\narmReturnMarker\tSPACE:marker\tnull\t-\tH1\narms\tL[EXP]\tnone\tself\tH1\nbeforeBootstrap\tOMIT:lambda\tnone\t-\t-\nbootstrapEvent\tOMIT:lambda\tnone\t-\t-\ncalls\tEXP\tuninit\t-\tK1\nclients\tL[REF]\tnone\t-\tK1\nclocks\tL[EXP]\tnone\tself\tH1\nentryBarrier\tEXP\tnull\t-\tH1\ngates\tL[EXP]\tnone\tself\tH2\nidentityReads\tL[P(NUM:ms,BOOL)]\tnone\tself\tH1\njitters\tL[EXP]\tnone\tself\tH1\nloads\tL[EXP]\tnone\tself\tH1\nmi\tEXP\tnull\t-\tK1\nmiBodyMode\tOMIT:lambda\tnone\t-\t-\nnow\tOMIT:lambda\tnone\t-\t-\npac\tREF\tuninit\t-\tK1\nprocessed\tL[EXP]\tnone\tself\tH1\npublished\tL[EXP]\tnone\tself\tK1\nqueries\tL[EXP]\tnone\tself\tH1\nqueryObserver\tOMIT:lambda\tnull\t-\t-\nrecorder\tEXP\tnone\t-\tctor\nrejectionJobs\tK{REF=EXP}\tnone\tself\tH1\nreservations\tL[EXP]\tnone\tself\tH1\nrestoreCalls\tOMIT:lambda\tuninit\t-\t-\nrestoreCapturedQueries\tOMIT:lambda\tuninit\t-\t-\nrestorePublication\tOMIT:lambda\tboth\t-\t-\nrestoreQueries\tOMIT:lambda\tuninit\t-\t-\nreturnGate\tEXP\tnull\t-\tH1\nrow\tLIT:row\tnone\t-\tctor\nselectBody\tOMIT:lambda\tnone\t-\t-\nsourceInput\tOMIT:lambda\tnone\t-\t-\nsourceResults\tL[REF]\tnone\tself\tH1\ntrace\tEXP\tnone\t-\tctor\n=com.jay.fxi.budget.S64cI2Measures\$Arm\nat\tNUM:ms\tnone\t-\tctor\nattempt\tNUM:count\tnone\t-\tctor\njob\tREF\tnone\t-\tctor\npreviousFloor\tNUM:ms\tnull\t-\tctor\n=com.jay.fxi.budget.S64cI2Measures\$BodyGate\nbuffered\$delegate\tREF\tnone\t-\tctor\ncleanupRelease\tBOOL\tnone\t-\tK1\ncloseExited\tBOOL\tnone\t-\tH1,H2,D7-8\ndelegate\tREF\tnone\t-\tctor\nentered\tNUM:ms\tuninit\t-\tH1,D7-8\nioJob\tREF\tuninit\t-\tH1,D7-8\njoined\tEXP\tnone\t-\tctor\nmiBodyFailed\tBOOL\tnone\t-\tH1,H2,D7-8\nmiMode\tENUM\tnone\t-\tH2\nmiReleased\tBOOL\tnone\t-\tK1\nnormalRelease\tBOOL\tnone\t-\tK1\nreadExited\tBOOL\tnone\t-\tH1,H2,D7-8\nrelease\tOMIT:lock\tnone\t-\t-\nthis\$0\tREF\tnone\t-\tctor\ntimedOut\tBOOL\tnone\t-\tH1,H2,D7-8\n=com.jay.fxi.budget.S64cI2Measures\$ClockRead\nat\tNUM:ms\tnone\t-\tctor\njob\tREF\tnone\t-\tctor\nphase\tL[GRAM:method]\tnone\t-\tctor\n=com.jay.fxi.budget.S64cI2Measures\$EntryBarrier\nexpected\tEXP\tnone\t-\tctor\nhit\tBOOL\tnone\t-\tH1\nrelease\tREF\tnone\t-\tctor\n=com.jay.fxi.budget.S64cI2Measures\$Floor\nabsolute\tNUM:ms\tnull\t-\tctor\nat\tNUM:ms\tnone\t-\tctor\nattempt\tNUM:count\tnone\t-\tctor\nfired\tBOOL\tnone\t-\tctor\nintent\tENUM\tnull\t-\tctor\nowner\tSPACE:uid\tnull\t-\tctor\npending\tREF\tnull\t-\tctor\nrevision\tNUM:ord\tnone\t-\tctor\ntoken\tNUM:ord\tnull\t-\tctor\n=com.jay.fxi.budget.S64cI2Measures\$Load\nentered\tNUM:ms\tnone\t-\tctor\njob\tREF\tnone\t-\tctor\nmutexHeld\tBOOL\tnone\t-\tctor\nownerMatches\tBOOL\tnone\t-\tctor\nprobeEpoch\tNUM:ord\tnull\t-\tctor\nprovenance\tL[GRAM:method]\tnone\t-\tctor\nrecord\tEXP\tnone\t-\tctor\nrejection\tEXP\tnull\t-\tctor\nreturned\tNUM:ms\tnone\t-\tctor\nreturnedSame\tBOOL\tnone\t-\tH1\ntoken\tNUM:ord\tnull\t-\tctor\n=com.jay.fxi.budget.S64cI2Measures\$Reserved\narity\tNUM:count\tnone\t-\tctor\nat\tNUM:ms\tnone\t-\tctor\nreservation\tEXP\tnone\t-\tctor\n=com.jay.fxi.budget.S64cI2Measures\$ReturnGate\nexpected\tEXP\tnone\t-\tctor\nhit\tEXP\tnull\t-\tH1\nrelease\tREF\tnone\t-\tctor\n=com.jay.fxi.budget.S64cI2Measures\$Tick\nat\tNUM:ms\tnone\t-\tctor\nindex\tNUM:ord\tnone\t-\tctor\njob\tREF\tnone\t-\tctor\nnominal\tNUM:dms\tnone\t-\tctor\nvalue\tNUM:dms\tnone\t-\tctor\n=com.jay.fxi.budget.S64cI2Wire\nactives\tK{REF=K{GRAM:topic=EXP}}\tnone\tmi\tK1\nfailure\tTHR\tnull\t-\tH3,D7-7\njson\tREF\tnone\t-\tctor\nleaseSeconds\tNUM:ds\tnone\t-\tctor\nledgerLock\tOMIT:lock\tnone\t-\t-\nmi\tEXP\tnull\t-\tK1\nmiLock\tOMIT:lock\tnone\t-\t-\nnow\tOMIT:lambda\tnone\t-\t-\nowners\tK{EXP=ENUM}\tnone\tmi\tK1\nrequests\tL[EXP]\tnone\tself\tH3,D7-7\nsockets\tL[REF]\tnone\tself\tH3,D7-7\nvalidateAck\tOMIT:lambda\tnone\t-\t-\nversions\tK{REF=NUM:ord}\tnone\tmi\tK1\n=com.jay.fxi.budget.S64cI2Wire\$MiPort\nrecorder\tEXP\tnone\t-\tctor\nsingle\tEXP\tuninit\tmi\tK1\nthis\$0\tREF\tnone\t-\tctor\n=com.jay.fxi.budget.S64cI2Wire\$MiPort\$Single\nattempts\tNUM:count\tnone\t-\tK1\nfact\tEXP\tnone\t-\tctor\npending\tEXP\tnone\t-\tctor\nprepareStarted\tBOOL\tnone\tmi\tK1\nprepared\tEXP\tuninit\t-\tK1\nsendFailure\tTHR\tnull\t-\tK1\nstate\tENUM\tnone\t-\tK1\nstopReason\tGRAM:code\tnull\t-\tK1\nthis\$0\tREF\tnone\t-\tctor\n=com.jay.fxi.budget.S64cI2Wire\$MiPort\$Single\$Prepared\naccepted\tL[EXP]\tnone\t-\tctor\nack\tEXP\tnone\t-\tctor\npayload\tVAL\tnone\t-\tctor\nthis\$0\tREF\tnone\t-\tctor\nversion\tNUM:ord\tnone\t-\tctor\n=com.jay.fxi.budget.S64cI2Wire\$Pending\nanswered\tNUM:ms\tnull\t-\tK1\nat\tNUM:ms\tnone\t-\tctor\npayload\tVAL\tnull\t-\tK1\nrefused\tBOOL\tnone\t-\tK1\nrequest\tEXP\tnone\t-\tctor\nsocket\tREF\tnone\t-\tctor\n=com.jay.fxi.budget.S64cIssueLink\noriginalIssue\tREF\tnone\t-\tctor\noriginalLadderJob\tREF\tnone\t-\tctor\ntrace\tEXP\tnone\t-\tctor\n=com.jay.fxi.budget.S64cLinkedCalls\ncalls\tK{EXP=REF}\tnone\tlinked\tH1\nexchanges\tK{EXP=EXP}\tnone\tlinked\tH2\nexposeAllocation\tBOOL\tnone\t-\tctor\nfollowingInterceptor\tK{REF=EXP}\tnone\tlinked\tH2\nlock\tOMIT:lock\tnone\t-\t-\nordinals\tK{EXP=NUM:count}\tnone\tlinked\tH2\noriginal\tREF\tnone\t-\tctor\nrequireKrxIssue\tBOOL\tnone\t-\tctor\nrequireQueryTags\tBOOL\tnone\t-\tctor\ntrace\tEXP\tnone\t-\tctor\n=com.jay.fxi.budget.S64cLinkedCalls\$ExchangeLink\ncallLink\tEXP\tnone\t-\tctor\nexchange\tEXP\tnone\t-\tctor\nordinal\tNUM:ord\tnone\t-\tctor\noriginalCall\tREF\tnone\t-\tctor\nrequest\tREF\tnone\t-\tctor\n=com.jay.fxi.budget.S64cMiAdmission\narm\tEXP\tuninit\t-\tK1\nbeforeCells\tL[EXP]\tnone\t-\tK1\ncancelPath\tL[LIT:stackLabel]\tnone\t-\tctor\ncancellation\tL[FRAME]\tuninit\t-\tH1\nchecked\tBOOL\tnone\t-\tK1\ncommon\tL[LIT:stackLabel]\tnone\t-\tctor\neffects\tL[ENUM]\tnone\t-\tctor\nfirstDuty\tEXP\tnull\t-\tK1\nreads\tL[EXP]\tnone\t-\tK9\nreturns\tL[EXP]\tnone\t-\tK9\nrig\tREF\tuninit\t-\tK1\nsentCells\tL[EXP]\tnone\t-\tK1\nsite\tENUM\tnone\t-\tctor\nwatching\tBOOL\tnone\t-\tK1\nwitnessed\tEXP\tuninit\t-\tK9\n=com.jay.fxi.budget.S64cMiAdmission\$Arm\nattempt\tEXP\tnone\t-\tctor\nloop\tREF\tnone\t-\tctor\nnext\tEXP\tnone\t-\tctor\nsingle\tEXP\tnone\t-\tctor\nsnapshot\tEXP\tnone\t-\tctor\n=com.jay.fxi.budget.S64cMiAdmission\$Read\nauthority\tEXP\tnull\t-\tctor\ndecoded\tEXP\tnone\t-\tctor\nevent\tEXP\tnone\t-\tctor\nframes\tL[FRAME]\tnone\t-\tctor\nintact\tBOOL\tnone\t-\tctor\njob\tREF\tnone\t-\tctor\nlive\tEXP\tnull\t-\tctor\nprefix\tEXP\tnone\t-\tctor\nresumed\tEXP\tnone\t-\tctor\nthread\tREF\tnone\t-\tctor\n=com.jay.fxi.budget.S64cMiAudit\nallocations\tK{EXP=EXP}\tnone\taudit\tK9\nattached\tBOOL\tnone\taudit\tK1,D7-10\nbase\tEXP\tuninit\taudit\tK1\ncallbacks\tOMIT:transient\tnone\t-\t-\ncalls\tK{REF=EXP}\tnone\taudit\tK9\ncandidates\tL[EXP]\tnone\taudit\tK9\ncleaning\tBOOL\tnone\taudit\tK1\ncommandKinds\tL[ENUM]\tnone\t-\tctor\ndirect\tL[ENUM]\tnone\t-\tctor\ndone\tBOOL\tnone\taudit\tK9\nended\tK{EXP=BOOL}\tnone\taudit\tK9\nexternal\tK{ENUM=NUM:count}\tnone\taudit\tK1,D7-10\nfinished\tBOOL\tnone\taudit\tK1\nflows\tK{EXP=EXP}\tnone\taudit\tK9\nfresh\tEXP\tuninit\taudit\tK1\nfreshGrant\tGRANT\tboth\taudit\tK1,K9\nhidden\tL[ENUM]\tnone\t-\tctor\nlives\tK{EXP=EXP}\tnone\taudit\tK9\nlocal\tL[ENUM]\tnone\t-\tctor\nlock\tOMIT:lock\tnone\t-\t-\nmeasures\tEXP\tuninit\taudit\tK1\nnormal\tL[P(ENUM,EXP)]\tnone\taudit\tK1\noCallbacks\tK{REF=BOOL}\tnone\taudit\tK9,D7-1\noldGrant\tGRANT\tuninit\taudit\tK1\noriginal\tEXP\tuninit\taudit\tK1\nowner\tREF\tuninit\taudit\tK1\nprobeTicks\tK{REF=NUM:count}\tnone\taudit\tK9\npubs\tL[EXP]\tnone\taudit\tK9\nraw\tK{ENUM=NUM:count}\tnone\taudit\tK1,K9,D7-10\nreapprovalTimers\tK{REF=BOOL}\tnone\taudit\tK1\nrecorder\tEXP\tnone\t-\tctor\nreservations\tL[EXP]\tnone\taudit\tK9\nresourceTypes\tL[LIT:resourceType]\tnone\t-\tctor\nrestoreEnds\tOMIT:lambda\tnone\t-\t-\nresults\tK{EXP=EXP}\tnone\taudit\tK9\nreviewed\tEXP\tuninit\taudit\tK1\nstateRead\tBOOL\tnone\taudit\tK1\nwatched\tEXP\tuninit\taudit\tK1\n=com.jay.fxi.budget.S64cMiAudit\$AckPath\nack\tNUM:rec\tnone\t-\tctor\ncommand\tEXP\tnone\t-\tctor\norder\tEXP\tnone\t-\tctor\norigin\tEXP\tnone\t-\tctor\n=com.jay.fxi.budget.S64cMiAudit\$Arm\nattempt\tNUM:count\tnone\t-\tctor\nbound\tBOOL\tnone\taudit\tK1\njob\tREF\tnone\t-\tctor\nmark\tEXP\tnull\t-\tctor\nprevious\tREF\tnull\t-\tctor\npreviousFloor\tNUM:ms\tnull\t-\tctor\nrevision\tNUM:ord\tnone\t-\tctor\n=com.jay.fxi.budget.S64cMiAudit\$Flow\nallocation\tEXP\tuninit\taudit\tK9\ncaptured\tEXP\tuninit\taudit\tK9\nentered\tBOOL\tnone\taudit\tK9\nfetch\tEXP\tuninit\taudit\tK9\nfetchLife\tEXP\tuninit\taudit\tK9\nfetching\tBOOL\tnone\taudit\tK9\ninIo\tBOOL\tnone\taudit\tK9\nioLife\tEXP\tuninit\taudit\tK9\njoin\tEXP\tboth\taudit\tK9\nmarks\tL[EXP]\tnone\taudit\tK9\nquery\tEXP\tnull\t-\tctor\nreleased\tBOOL\tnone\taudit\tK9\nstart\tEXP\tnone\t-\tctor\n=com.jay.fxi.budget.S64cMiAudit\$Join\nallocation\tREF\tnone\t-\tctor\nexchange\tREF\tnone\t-\tctor\nfetch\tREF\tnone\t-\tctor\ngate\tREF\tnone\t-\tctor\nio\tREF\tnone\t-\tctor\nstart\tEXP\tnone\t-\tctor\ntag\tEXP\tnone\t-\tctor\n=com.jay.fxi.budget.S64cMiAudit\$Life\nbody\tEXP\tboth\taudit\tK9\ncallback\tBOOL\tnone\taudit\tK9\nclosed\tBOOL\tnone\taudit\tK9\nexchanges\tL[EXP]\tnone\taudit\tK9\nexited\tBOOL\tnone\taudit\tK9\nfact\tEXP\tnone\t-\tctor\ninWindow\tBOOL\tnone\t-\tctor\njob\tREF\tnone\t-\tctor\n=com.jay.fxi.budget.S64cMiAudit\$Published\nbound\tBOOL\tnone\taudit\tK1\njob\tREF\tnull\t-\tctor\nmark\tEXP\tnull\t-\tctor\nsnapshot\tEXP\tnone\t-\tctor\n=com.jay.fxi.budget.S64cMiAudit\$ReservationCall\narity\tNUM:count\tnone\t-\tctor\nentry\tNUM:ord\tnone\t-\tctor\ngrant\tGRANT\tnone\t-\tctor\nmarker\tSPACE:marker\tnull\t-\tctor\nresult\tEXP\tboth\taudit\tK9\nthrown\tGRAM:class\tboth\taudit\tK9\n=com.jay.fxi.budget.S64cMiAudit\$Rest\nfact\tEXP\tnone\t-\tctor\nissue\tREF\tuninit\taudit\tK9\ntopic\tGRAM:topic\tnone\t-\tctor\n=com.jay.fxi.budget.S64cMiAudit\$Review\nallDelegates\tBOOL\tnone\t-\tctor\nallResources\tBOOL\tnone\t-\tctor\nallTimers\tBOOL\tnone\t-\tctor\ncommand\tEXP\tnone\t-\tctor\nledgersAndContest\tBOOL\tnone\t-\tctor\nlinesAndCalls\tBOOL\tnone\t-\tctor\nnoOtherResult\tBOOL\tnone\t-\tctor\nsite\tENUM\tnone\t-\tctor\n=com.jay.fxi.budget.S64cMiAudit\$Start\nat\tNUM:ms\tnone\t-\tctor\njob\tREF\tnone\t-\tctor\nmode\tLIT:refreshIntent\tnone\t-\tctor\nonly\tBOOL\tnone\t-\tctor\norder\tNUM:ord\tnone\t-\tctor\norigin\tLIT:queryOrigin\tnone\t-\tctor\npac\tREF\tnone\t-\tctor\nsource\tREF\tnone\t-\tctor\n=com.jay.fxi.budget.S64cMiCommands\narms\tL[EXP]\tnone\t-\tK9\nattempts\tL[EXP]\tnone\t-\tK9\nbeforeFailure\tGRAM:class\tnull\t-\tK1\nclocks\tL[EXP]\tnone\t-\tH1\nconnects\tL[EXP]\tnone\t-\tH1\ndecoded\tL[EXP]\tnone\t-\tH2\ndiscards\tL[EXP]\tnone\t-\tK9\nencodings\tL[EXP]\tnone\t-\tK9\nf\tREF\tnone\t-\tctor\nfirst\tEXP\tuninit\t-\tK1\nfirstProblem\tGRAM:code\tboth\t-\tK1\nfirsts\tL[EXP]\tnone\t-\tK1\nfreshTiming\tEXP\tuninit\t-\tK1\ninstalled\tOMIT:lambda\tuninit\t-\t-\nobservedAuditEndNs\tNUM:ns\tuninit\t-\tK1\nobservedRenewalSentNs\tNUM:ns\tuninit\t-\tK9\noriginal\tEXP\tuninit\t-\tK1\noriginalSends\tL[EXP]\tnone\t-\tK9\noriginalTiming\tEXP\tuninit\t-\tK1\npins\tEXP\tnone\t-\tctor\nposts\tL[EXP]\tnone\t-\tK1\npreflight\tEXP\tuninit\t-\tK1\nrec\tEXP\tnone\t-\tctor\nrenewal\tEXP\tuninit\t-\tK1\nretirementReads\tL[K{EXP=EXP}]\tnone\t-\tK1,K9,H1,H5\nretirements\tK{EXP=EXP}\tnone\t-\tK1,K9,H1,H2\nsingle\tEXP\tuninit\t-\tK1\nsleeps\tL[EXP]\tnone\t-\tK9\nsockets\tEXP\tnone\t-\tctor\ntarget\tEXP\tuninit\t-\tK9\ntiming\tEXP\tnone\t-\tctor\ntopics\tL[GRAM:topic]\tnone\t-\tctor\ntrigger\tEXP\tuninit\t-\tK1,K9\n=com.jay.fxi.budget.S64cMiCommands\$Arm\nattempt\tEXP\tnone\t-\tctor\ndueNs\tNUM:ns\tnone\t-\tctor\nkrx\tBOOL\tnone\t-\tctor\ntimer\tEXP\tnone\t-\tctor\n=com.jay.fxi.budget.S64cMiCommands\$Attempt\ncapture\tREF\tuninit\t-\tK9\ncell\tREF\tuninit\t-\tK9\ncmd\tEXP\tuninit\t-\tK9\ncommand\tREF\tuninit\t-\tK9\ncompletedNs\tNUM:ns\tboth\t-\tR1\nfence\tEXP\tuninit\t-\tK9\nlive\tREF\tuninit\t-\tK9\nmark\tEXP\tnull\t-\tctor\nnormal\tBOOL\tnone\t-\tR1\norigin\tEXP\tuninit\t-\tK9\nowner\tREF\tnone\t-\tctor\nprepareNs\tNUM:ns\tnone\t-\tctor\nprobe\tEXP\tuninit\t-\tK9\nraw\tEXP\tnone\t-\tctor\nready\tBOOL\tnone\t-\tK9\nscope\tEXP\tnone\t-\tctor\nsentNs\tNUM:ns\tuninit\t-\tK9\nticket\tREF\tuninit\t-\tK9\ntransport\tREF\tuninit\t-\tK9\ntyped\tEXP\tuninit\t-\tK9\nwrapper\tREF\tuninit\t-\tK9\n=com.jay.fxi.budget.S64cMiCommands\$ClockRead\nat\tNUM:ms\tnone\t-\tctor\nframes\tL[FRAME]\tnone\t-\tctor\njob\tREF\tnull\t-\tctor\nns\tNUM:ns\tnone\t-\tctor\nthread\tREF\tnone\t-\tctor\ntyped\tBOOL\tnull\t-\tctor\n=com.jay.fxi.budget.S64cMiCommands\$Decoded\nclient\tREF\tnone\t-\tctor\nframe\tREF\tnone\t-\tctor\nns\tNUM:ns\tnone\t-\tctor\n=com.jay.fxi.budget.S64cMiCommands\$DiscardRead\nattempt\tEXP\tnone\t-\tctor\nfailed\tBOOL\tnone\t-\tH1\nframes\tL[FRAME]\tnone\t-\tctor\njob\tREF\tnull\t-\tctor\nns\tNUM:ns\tnone\t-\tctor\nreturnedNs\tNUM:ns\tboth\t-\tK9\n=com.jay.fxi.budget.S64cMiCommands\$Encoding\nid\tVAL\tnone\t-\tctor\njob\tREF\tnull\t-\tctor\nns\tNUM:ns\tnone\t-\tctor\nop\tGRAM:op\tnone\t-\tctor\nregister\tEXP\tnull\t-\tctor\nthread\tREF\tnone\t-\tctor\ntopics\tL[GRAM:topic]\tnone\t-\tctor\n=com.jay.fxi.budget.S64cMiCommands\$FirstPath\na\tEXP\tnone\t-\tctor\nframe\tEXP\tnone\t-\tctor\nlease\tVAL\tnone\t-\tctor\norder\tEXP\tnone\t-\tctor\npending\tEXP\tnone\t-\tctor\n=com.jay.fxi.budget.S64cMiCommands\$Sleep\nduration\tNUM:kdur\tnone\t-\tctor\njob\tREF\tnone\t-\tctor\nns\tNUM:ns\tnone\t-\tctor\n=com.jay.fxi.budget.S64cMiCommands\$Times\nackNs\tNUM:ns\tnone\t-\tctor\nconservativeLimitNs\tNUM:ns\tnone\t-\tctor\ndoneNs\tNUM:ns\tnone\t-\tctor\nfirstRegisterNs\tNUM:ns\tnone\t-\tctor\nfirstSentNs\tNUM:ns\tnone\t-\tctor\ngeneralAppliedNs\tNUM:ns\tnone\t-\tctor\ngeneralTimerNs\tNUM:ns\tnone\t-\tctor\nkrxAppliedNs\tNUM:ns\tnone\t-\tctor\nkrxTimerNs\tNUM:ns\tnone\t-\tctor\nrenewalDueNs\tNUM:ns\tnone\t-\tctor\n=com.jay.fxi.budget.S64cMiCommands\$TimingLedger\nthis\$0\tREF\tnone\t-\tctor\n=com.jay.fxi.budget.S64cMiDump\$ReportGate\nstate\tOMIT:gate\tnone\t-\t-\n=com.jay.fxi.budget.S64cMiEvidence\nevents\tL[EXP]\tnone\t-\tctor\nheader\tEXP\tnone\t-\tctor\nsite\tENUM\tnone\t-\tctor\n=com.jay.fxi.budget.S64cMiEvidence\$Ack\naccepted\tL[GRAM:topic]\tnone\t-\tctor\ndigest\tGRAM:hex\tnone\t-\tctor\nleases\tK{GRAM:topic=VAL}\tnone\t-\tctor\npending\tEXP\tnone\t-\tctor\nrejected\tK{GRAM:topic=LIT:rejectError}\tnone\t-\tctor\n=com.jay.fxi.budget.S64cMiEvidence\$Actor\nactive\tBOOL\tnone\t-\tctor\nconnection\tNUM:rec\tnull\t-\tctor\nended\tBOOL\tnone\t-\tctor\nforeground\tBOOL\tnone\t-\tctor\nloop\tEXP\tnone\t-\tctor\nreceivers\tNUM:ord\tnone\t-\tctor\nstopped\tBOOL\tnone\t-\tctor\n=com.jay.fxi.budget.S64cMiEvidence\$Admission\nactive\tBOOL\tnone\t-\tctor\ncmd\tEXP\tnone\t-\tctor\ncurrentLive\tNUM:rec\tnull\t-\tctor\nlost\tEXP\tnull\t-\tctor\nobservedFence\tEXP\tnull\t-\tctor\nrefused\tEXP\tnull\t-\tctor\nstack\tL[LIT:admissionStack]\tnone\t-\tctor\nvalue\tNUM:rec\tnone\t-\tctor\n=com.jay.fxi.budget.S64cMiEvidence\$Audit\ncounts\tK{ENUM=NUM:count}\tnone\t-\tctor\nresources\tK{LIT:resource=NUM:count}\tnone\t-\tctor\n=com.jay.fxi.budget.S64cMiEvidence\$Base\nbinding\tEXP\tnone\t-\tctor\nfenceRef\tNUM:rec\tnone\t-\tctor\norder\tNUM:ord\tnone\t-\tctor\nreceived\tK{GRAM:topic=NUM:ord}\tnone\t-\tctor\nrevision\tNUM:ord\tnone\t-\tctor\nuserEnd\tNUM:ord\tnone\t-\tctor\nview\tEXP\tnone\t-\tctor\n=com.jay.fxi.budget.S64cMiEvidence\$Binding\nepoch\tNUM:ord\tnone\t-\tctor\nfence\tEXP\tnone\t-\tctor\nid\tNUM:recv:binding\tnone\t-\tctor\npac\tNUM:rec\tnone\t-\tctor\nprobe\tNUM:ord\tnone\t-\tctor\n=com.jay.fxi.budget.S64cMiEvidence\$Cancel\ncell\tEXP\tnull\t-\tctor\ncmd\tEXP\tnull\t-\tctor\nended\tBOOL\tnone\t-\tctor\nlive\tNUM:rec\tnone\t-\tctor\nstack\tL[LIT:cancelStep]\tnone\t-\tctor\nwire\tEXP\tnone\t-\tctor\n=com.jay.fxi.budget.S64cMiEvidence\$Capture\nack\tNUM:rec\tnone\t-\tctor\nactive\tNUM:rec\tnone\t-\tctor\nmarker\tNUM:rec\tnone\t-\tctor\norigin\tEXP\tnone\t-\tctor\nreceipt\tNUM:rec\tnull\t-\tctor\nrequestId\tVAL\tnone\t-\tctor\nsessionEpoch\tNUM:id\tnone\t-\tctor\nsessionStamp\tNUM:recv:stamp\tnone\t-\tctor\n=com.jay.fxi.budget.S64cMiEvidence\$Cell\nconfirmed\tNUM:count\tnone\t-\tctor\ncontrol\tLIT:controlState\tnull\t-\tctor\nelement\tNUM:rec\tnull\t-\tctor\nref\tNUM:rec\tnone\t-\tctor\ntype\tGRAM:class\tnull\t-\tctor\n=com.jay.fxi.budget.S64cMiEvidence\$Command\nadmission\tNUM:rec\tnone\t-\tctor\nattempt\tNUM:rec\tnone\t-\tctor\ncommand\tNUM:rec\tnone\t-\tctor\nid\tNUM:id\tnone\t-\tctor\nmarker\tNUM:rec\tnone\t-\tctor\nowner\tNUM:rec\tnone\t-\tctor\nticket\tNUM:rec\tnone\t-\tctor\n=com.jay.fxi.budget.S64cMiEvidence\$Delivery\nallowed\tBOOL\tnull\t-\tctor\nend\tEXP\tnone\t-\tctor\nfence\tEXP\tnull\t-\tctor\nfenceRef\tNUM:rec\tnull\t-\tctor\norigin\tLIT:deliveryOrigin\tnull\t-\tctor\npull\tNUM:rec\tnone\t-\tctor\nrevision\tNUM:ord\tnone\t-\tctor\nsenders\tNUM:ord\tnull\t-\tctor\n=com.jay.fxi.budget.S64cMiEvidence\$Discard\ncell\tEXP\tnull\t-\tctor\ncmd\tEXP\tnone\t-\tctor\nstack\tL[LIT:discardStack]\tnone\t-\tctor\n=com.jay.fxi.budget.S64cMiEvidence\$Effect\ngrant\tNUM:recv:grant\tnone\t-\tctor\nmarker\tNUM:rec\tnull\t-\tctor\norder\tNUM:ord\tnull\t-\tctor\nreservation\tNUM:rec\tnull\t-\tctor\n=com.jay.fxi.budget.S64cMiEvidence\$Event\ndata\tEXP\tboth\t-\tctor\ngateAtSend\tEXP\tnull\t-\tctor\njob\tNUM:rec\tnull\t-\tctor\njobClass\tGRAM:class\tnull\t-\tctor\nkind\tENUM\tnone\t-\tctor\nns\tNUM:ns\tnone\t-\tctor\nphase\tENUM\tnone\t-\tctor\nrun\tNUM:id\tnone\t-\tctor\nseq\tNUM:seq\tnone\t-\tctor\nthread\tNUM:rec\tnone\t-\tctor\nuContJob\tNUM:rec\tnull\t-\tctor\n=com.jay.fxi.budget.S64cMiEvidence\$Fence\ng\tNUM:ord\tnone\t-\tctor\nuid\tNUM:recv:uid\tnone\t-\tctor\n=com.jay.fxi.budget.S64cMiEvidence\$First\nlease\tVAL\tnone\t-\tctor\norder\tEXP\tnone\t-\tctor\norigin\tEXP\tnone\t-\tctor\n=com.jay.fxi.budget.S64cMiEvidence\$Frame\nack\tEXP\tnone\t-\tctor\nframe\tNUM:rec\tnone\t-\tctor\ntext\tEXP\tnone\t-\tctor\nvalue\tNUM:rec\tnone\t-\tctor\n=com.jay.fxi.budget.S64cMiEvidence\$Gate\nalive\tBOOL\tnone\t-\tctor\nref\tNUM:rec\tnone\t-\tctor\nreleased\tBOOL\tnone\t-\tctor\ntimedOut\tBOOL\tnone\t-\tctor\n=com.jay.fxi.budget.S64cMiEvidence\$GeneralBase\nlive\tNUM:rec\tnone\t-\tctor\nreceived\tK{GRAM:topic=NUM:ord}\tnone\t-\tctor\n=com.jay.fxi.budget.S64cMiEvidence\$Header\naudit2_3\tLIT:audit\tnone\t-\tctor\ngeneral\tL[GRAM:topic]\tnone\t-\tctor\nholdTime\tLIT:holdTime\tnone\t-\tctor\nk\tGRAM:topic\tnone\t-\tctor\nlineTable\tLIT:lineTable\tnone\t-\tctor\npins\tL[ENUM]\tnone\t-\tctor\nrun\tNUM:id\tnone\t-\tctor\n=com.jay.fxi.budget.S64cMiEvidence\$JobState\ncancelled\tBOOL\tnone\t-\tctor\ncompleted\tBOOL\tnone\t-\tctor\n=com.jay.fxi.budget.S64cMiEvidence\$Kind\nphase\tENUM\tnone\t-\tctor\n=com.jay.fxi.budget.S64cMiEvidence\$Ledger\nlatest\tNUM:ord\tnull\t-\tctor\npending\tL[NUM:ord]\tnone\t-\tctor\n=com.jay.fxi.budget.S64cMiEvidence\$Link\nexchange\tNUM:rec\tnone\t-\tctor\nfetch\tNUM:rec\tnone\t-\tctor\ngate\tNUM:rec\tnone\t-\tctor\nio\tNUM:rec\tnone\t-\tctor\nquery\tNUM:rec\tnone\t-\tctor\ntag\tEXP\tnone\t-\tctor\n=com.jay.fxi.budget.S64cMiEvidence\$Loop\ninputs\tNUM:rec\tnone\t-\tctor\njob\tNUM:rec\tnone\t-\tctor\nrunnable\tNUM:rec\tnone\t-\tctor\nwaitIndex\tNUM:ord\tnone\t-\tctor\n=com.jay.fxi.budget.S64cMiEvidence\$Order\nid\tVAL\tnone\t-\tctor\noperation\tGRAM:op\tnone\t-\tctor\ntopics\tL[GRAM:topic]\tnone\t-\tctor\nwire\tEXP\tnone\t-\tctor\n=com.jay.fxi.budget.S64cMiEvidence\$Origin\nepoch\tNUM:id\tnone\t-\tctor\nfence\tEXP\tnone\t-\tctor\ngrant\tNUM:recv:grant\tnone\t-\tctor\nlive\tNUM:rec\tnone\t-\tctor\nmarkerValue\tNUM:recv:marker\tnone\t-\tctor\nn\tNUM:id\tnone\t-\tctor\npermit\tNUM:ord\tnone\t-\tctor\nstamp\tNUM:recv:stamp\tnone\t-\tctor\n=com.jay.fxi.budget.S64cMiEvidence\$Pending\norder\tEXP\tnone\t-\tctor\npending\tNUM:rec\tnone\t-\tctor\n=com.jay.fxi.budget.S64cMiEvidence\$Post\ncancelRequested\tBOOL\tnone\t-\tctor\ncell\tEXP\tnull\t-\tctor\nconnection\tNUM:rec\tnull\t-\tctor\nended\tBOOL\tnone\t-\tctor\nlive\tNUM:rec\tnone\t-\tctor\nlost\tEXP\tnull\t-\tctor\nrefused\tEXP\tnull\t-\tctor\nrequested\tNUM:rec\tnull\t-\tctor\nsocket\tNUM:rec\tnull\t-\tctor\nstage\tLIT:transportStage\tnone\t-\tctor\nticket\tNUM:rec\tnull\t-\tctor\n=com.jay.fxi.budget.S64cMiEvidence\$Publication\nack\tNUM:rec\tnull\t-\tctor\nbinding\tEXP\tnone\t-\tctor\nmarker\tNUM:rec\tnull\t-\tctor\nquery\tNUM:rec\tnull\t-\tctor\nreason\tLIT:publicationReason\tnone\t-\tctor\n=com.jay.fxi.budget.S64cMiEvidence\$Query\nbinding\tEXP\tnone\t-\tctor\nmode\tLIT:refreshIntent\tnone\t-\tctor\norder\tNUM:ord\tnone\t-\tctor\norigin\tLIT:queryOrigin\tnone\t-\tctor\nref\tNUM:rec\tnone\t-\tctor\n=com.jay.fxi.budget.S64cMiEvidence\$Queue\nclosed\tNUM:ord\tnone\t-\tctor\nconnection\tNUM:rec\tnull\t-\tctor\nended\tBOOL\tnone\t-\tctor\nlive\tNUM:rec\tnone\t-\tctor\nloop\tEXP\tnone\t-\tctor\nreceivers\tNUM:ord\tnone\t-\tctor\nsenders\tNUM:ord\tnone\t-\tctor\nslots\tL[EXP]\tnone\t-\tctor\n=com.jay.fxi.budget.S64cMiEvidence\$Reads\nafter\tEXP\tnone\t-\tctor\nbefore\tEXP\tnone\t-\tctor\n=com.jay.fxi.budget.S64cMiEvidence\$Ref\nid\tNUM:rec\tnone\t-\tctor\n=com.jay.fxi.budget.S64cMiEvidence\$Renewal\nackByNs\tNUM:ns\tnone\t-\tctor\ncmd\tEXP\tnone\t-\tctor\norder\tEXP\tnone\t-\tctor\norigin\tEXP\tnone\t-\tctor\npurpose\tLIT:commandPurpose\tnone\t-\tctor\nscopeRead\tNUM:rec\tnone\t-\tctor\nsource\tLIT:attemptSource\tnone\t-\tctor\n=com.jay.fxi.budget.S64cMiEvidence\$Resource\njob\tNUM:rec\tnone\t-\tctor\nref\tNUM:rec\tnone\t-\tctor\ntype\tLIT:resource\tnone\t-\tctor\n=com.jay.fxi.budget.S64cMiEvidence\$Retirement\ndisposition\tLIT:retireDisposition\tnone\t-\tctor\nid\tVAL\tnone\t-\tctor\nlease\tVAL\tnull\t-\tctor\nwire\tLIT:retireWire\tnone\t-\tctor\n=com.jay.fxi.budget.S64cMiEvidence\$Rx\ngeneration\tNUM:id\tnone\t-\tctor\nlive\tNUM:rec\tnone\t-\tctor\ntopic\tGRAM:topic\tnone\t-\tctor\n=com.jay.fxi.budget.S64cMiEvidence\$Settlement\nbinding\tEXP\tnone\t-\tctor\nbootstrapOwed\tNUM:rec\tnull\t-\tctor\ncapture\tEXP\tnone\t-\tctor\ninFlight\tL[NUM:ord]\tnone\t-\tctor\nladderActive\tBOOL\tnone\t-\tctor\nout\tNUM:count\tnone\t-\tctor\nowed\tNUM:rec\tnull\t-\tctor\npermitOwed\tNUM:rec\tnull\t-\tctor\npremium\tGRAM:class\tnone\t-\tctor\nregistered\tNUM:count\tnone\t-\tctor\nrestIssues\tNUM:count\tnone\t-\tctor\nstaged\tNUM:rec\tnull\t-\tctor\nunissued\tNUM:count\tnone\t-\tctor\nview\tEXP\tnone\t-\tctor\n=com.jay.fxi.budget.S64cMiEvidence\$Slot\nallowed\tBOOL\tnull\t-\tctor\nelement\tNUM:rec\tnone\t-\tctor\nfenceRef\tNUM:rec\tnull\t-\tctor\nframe\tNUM:rec\tnull\t-\tctor\nindex\tNUM:ord\tnone\t-\tctor\nn\tNUM:id\tnull\t-\tctor\noffset\tNUM:ord\tnone\t-\tctor\norigin\tGRAM:simpleClass\tnull\t-\tctor\nsegment\tNUM:rec\tnone\t-\tctor\nstate\tGRAM:slotState\tnone\t-\tctor\ntype\tGRAM:slotType\tnone\t-\tctor\nvalue\tNUM:rec\tnull\t-\tctor\n=com.jay.fxi.budget.S64cMiEvidence\$Tab\ncall\tNUM:ord\tnone\t-\tctor\nfence\tEXP\tnone\t-\tctor\nreleasedBy\tNUM:seq\tnull\t-\tctor\ntab\tLIT:freeTab\tnone\t-\tctor\n=com.jay.fxi.budget.S64cMiEvidence\$Tail\ninflight\tNUM:count\tnone\t-\tctor\nsenders\tNUM:ord\tnone\t-\tctor\nsinks\tNUM:count\tnone\t-\tctor\nstarts\tNUM:count\tnone\t-\tctor\n=com.jay.fxi.budget.S64cMiEvidence\$Terminal\ncallback\tLIT:termCallback\tnone\t-\tctor\ndetail\tGRAM:termDetail\tnone\t-\tctor\nendpoint\tNUM:rec\tnone\t-\tctor\n=com.jay.fxi.budget.S64cMiEvidence\$Text\ncall\tNUM:rec\tnone\t-\tctor\ndigest\tGRAM:hex\tnone\t-\tctor\nid\tVAL\tnone\t-\tctor\nwire\tEXP\tnone\t-\tctor\n=com.jay.fxi.budget.S64cMiEvidence\$UserEnd\nbinding\tNUM:recv:binding\tnone\t-\tctor\nreason\tLIT:endReason\tnone\t-\tctor\nserial\tNUM:ord\tnone\t-\tctor\nvalue\tNUM:rec\tnone\t-\tctor\n=com.jay.fxi.budget.S64cMiEvidence\$Verdict\nattempts\tNUM:count\tnone\t-\tctor\ncleanup\tENUM\tnull\t-\tctor\ncode\tGRAM:code\tnull\t-\tctor\ncurrent\tENUM\tnull\t-\tctor\nduty\tGRAM:code\tnull\t-\tctor\nsend\tENUM\tnone\t-\tctor\nseq\tNUM:seq\tnull\t-\tctor\nstatus\tENUM\tnone\t-\tctor\n=com.jay.fxi.budget.S64cMiEvidence\$View\nbinding\tNUM:recv:binding\tnone\t-\tctor\nfresh\tEXP\tnull\t-\tctor\nkey\tNUM:recv:contest\tnull\t-\tctor\nold\tEXP\tnone\t-\tctor\npermit\tNUM:ord\tnone\t-\tctor\nphase\tLIT:contestPhase\tnone\t-\tctor\nrejected\tNUM:ord\tnone\t-\tctor\nreopen\tNUM:rec\tnull\t-\tctor\nwithheld\tNUM:rec\tnull\t-\tctor\n=com.jay.fxi.budget.S64cMiEvidence\$Wire\ndelegate\tNUM:rec\tnone\t-\tctor\nserver\tNUM:rec\tnone\t-\tctor\nwrapper\tNUM:rec\tnone\t-\tctor\n=com.jay.fxi.budget.S64cMiFixture\nadmission\tEXP\tnull\t-\tctor\naudit\tEXP\tnone\t-\tctor\nauth\tEXP\tnone\t-\tctor\nbase\tEXP\tuninit\t-\tK1\nbinderJob\tREF\tnone\t-\tctor\ncallbacks\tOMIT:transient\tnone\t-\t-\ncleaning\tBOOL\tnone\t-\tK1\nclosed\tBOOL\tnone\t-\tK1\ncommands\tEXP\tnone\t-\tctor\ndetach\tOMIT:lambda\tuninit\t-\t-\ndispatcher\tREF\tnone\t-\tctor\nfirst\tTHR\tnull\t-\tK1,K9,H1,H5,S4\ngeneral\tL[GRAM:topic]\tnone\t-\tctor\ngrantResults\tL[EXP]\tnone\t-\tK9\ngrants\tL[EXP]\tnone\t-\tK9\nheader\tEXP\tnone\t-\tctor\nhooks\tEXP\tnone\t-\tctor\nhttp\tREF\tuninit\t-\tK1\nioJob\tREF\tnone\t-\tctor\nissuerJob\tREF\tnone\t-\tctor\njobs\tL[REF]\tnone\t-\tctor\nk\tGRAM:topic\tnone\t-\tctor\nlinked\tBOOL\tnone\t-\tK1\nm\tEXP\tnone\t-\tctor\nmain\tREF\tnone\t-\tctor\nmainSet\tBOOL\tnone\t-\tK1\nnotifications\tL[EXP]\tnone\t-\tK1\nonce\tBOOL\tnone\t-\tK1\norders\tREF\tnone\t-\tctor\npac\tEXP\tuninit\t-\tK1\npeer\tEXP\tnone\t-\tctor\nphase\tLIT:phase\tnone\t-\tK1\npins\tEXP\tnone\t-\tctor\nprovider\tREF\tuninit\t-\tK1\nproviderJob\tREF\tnone\t-\tctor\nqueue\tEXP\tnull\t-\tctor\nreader\tEXP\tuninit\t-\tK1\nrec\tEXP\tnone\t-\tctor\nreportGate\tOMIT:gate\tnone\t-\t-\nrests\tL[EXP]\tnone\t-\tK9\nreturns\tL[EXP]\tnone\t-\tK1\nroot\tREF\tnone\t-\tctor\nrotations\tL[EXP]\tnone\t-\tK1\nrow\tLIT:row\tnone\t-\tctor\nruntime\tREF\tuninit\t-\tK1\nruntimeJob\tREF\tnone\t-\tctor\nscenario\tEXP\tnone\t-\tctor\nscenarioStarted\tBOOL\tnone\t-\tK1\nselectedQuery\tEXP\tuninit\t-\tK9\nsends\tEXP\tnone\t-\tctor\nserial\tOMIT:threadLocal\tnone\t-\t-\nserver\tREF\tnone\t-\tctor\nserving\tBOOL\tnone\t-\tK1\nsettlement\tEXP\tnone\t-\tctor\nsettlementStarted\tBOOL\tnone\t-\tK1\nsink\tEXP\tnone\t-\tctor\nsockets\tEXP\tnone\t-\tctor\nstopped\tEXP\tnull\t-\tK1,K9,H1,H5,S4\nt0\tEXP\tuninit\t-\tK1\ntabs\tEXP\tnone\t-\tctor\nuncaught\tOMIT:lambda\tnone\t-\t-\nuses\tREF\tuninit\t-\tK1\nwithdrawal\tEXP\tnull\t-\tctor\nws\tREF\tuninit\t-\tK1\n=com.jay.fxi.budget.S64cMiFixture\$Auth\nidentity\tEXP\tnone\t-\tK1\nobservers\tOMIT:lambda\tnone\t-\t-\nthis\$0\tREF\tnone\t-\tctor\ntoken\tOMIT:credential\tnone\t-\t-\n=com.jay.fxi.budget.S64cMiFixture\$GrantRead\nallowed\tBOOL\tnull\t-\tctor\nfence\tEXP\tnull\t-\tctor\nns\tNUM:ns\tnone\t-\tctor\norigin\tREF\tnull\t-\tctor\nthread\tREF\tnone\t-\tctor\n=com.jay.fxi.budget.S64cMiFixture\$Rest\nenteredNs\tNUM:ns\tnone\t-\tctor\nepoch\tNUM:id\tnone\t-\tctor\nexitedNs\tNUM:ns\tuninit\t-\tK9\nissue\tREF\tnone\t-\tctor\njob\tREF\tnone\t-\tctor\noutcome\tREF\tboth\t-\tK9\ntopic\tGRAM:topic\tnone\t-\tctor\n=com.jay.fxi.budget.S64cMiFixture\$Stop\nattempts\tNUM:count\tnone\t-\tctor\nissues\tL[GRAM:code]\tnone\t-\tctor\nns\tNUM:ns\tnone\t-\tctor\nprefix\tEXP\tnone\t-\tctor\nreason\tGRAM:code\tnull\t-\tctor\nstate\tENUM\tnone\t-\tctor\nwhere\tLIT:where\tnone\t-\tctor\n=com.jay.fxi.budget.S64cMiFixture\$sink\$1\nthis\$0\tREF\tnone\t-\tctor\n=com.jay.fxi.budget.S64cMiFixture\$tabs\$1\nthis\$0\tREF\tnone\t-\tctor\nvalue\tENUM\tnone\t-\tctor\n=com.jay.fxi.budget.S64cMiPins\napproval\tGRAM:hex\tnone\t-\tctor\ncandidate\tGRAM:hex\tnone\t-\tctor\nfields\tK{LIT:fieldsKey=EXP}\tnone\t-\tK1\nimages\tK{GRAM:class=EXP}\tnone\t-\tK1\npaths\tK{LIT:pathKey=L[L[EXP]]}\tnone\t-\tK1\nplan\tGRAM:hex\tnone\t-\tctor\nreviews\tK{ENUM=GRAM:hex}\tnone\t-\tK1\nrun\tNUM:id\tnone\t-\tctor\nsettings\tK{LIT:setting=VAL}\tnone\t-\tK1\nsite\tENUM\tnone\t-\tctor\n=com.jay.fxi.budget.S64cMiPins\$Fields\nadmission\tGRAM:member\tnone\t-\tctor\nbefore\tGRAM:member\tnone\t-\tctor\ntype\tGRAM:class\tnone\t-\tctor\n=com.jay.fxi.budget.S64cMiPins\$Image\nbytes\tVAL\tnone\t-\tctor\ntype\tGRAM:class\tnone\t-\tctor\n=com.jay.fxi.budget.S64cMiPins\$Step\ndescriptor\tGRAM:desc\tnone\t-\tctor\nline\tNUM:line\tnone\t-\tctor\nmethod\tGRAM:member\tnone\t-\tctor\nopcode\tNUM:code\tnone\t-\tctor\nowner\tGRAM:class\tnone\t-\tctor\npcs\tL[NUM:pc]\tnone\t-\tctor\n=com.jay.fxi.budget.S64cMiQueue\naccess\tEXP\tuninit\t-\tK9\nackCell\tEXP\tuninit\t-\tK1\nafterSignal\tEXP\tuninit\t-\tK1\narmed\tEXP\tuninit\t-\tK1\natCancel\tEXP\tuninit\t-\tH1,H5\ncancellation\tL[FRAME]\tuninit\t-\tH1,H5\nchecked\tBOOL\tnone\t-\tK1\nconflicts\tL[REF]\tnone\t-\tK1,K9,H1,H5\ndelegated\tEXP\tuninit\t-\tK9\nfaults\tNUM:count\tnone\thold\tR3\nfirstIdleDone\tBOOL\tnone\t-\tK9\nfocus\tEXP\tuninit\t-\tK1\nfollow\tEXP\tuninit\t-\tK1\nfrozen\tBOOL\tnone\t-\tK1,H1,H5\nhold\tEXP\tnone\t-\tctor\nidle\tEXP\tuninit\t-\tK9\nidleFact\tEXP\tuninit\t-\tK9\nobserveLimit\tNUM:ns\tuninit\t-\tK1\npark\tEXP\tuninit\thold\tK1\npre\tEXP\tuninit\t-\tK1\nprobe\tEXP\tuninit\t-\tK9\npublication\tREF\tnone\t-\tctor\npublishedEnd\tEXP\tuninit\t-\tK9\npulling\tBOOL\tnone\t-\tH1,H5,D7-9\npulls\tL[EXP]\tnone\t-\tH1,H5,D7-9\nqueued\tEXP\tuninit\t-\tK1\nreader\tEXP\tuninit\t-\tK1\nrecheck\tEXP\tuninit\t-\tK1\nreleaseTab\tREF\tnone\t-\tctor\nrestoring\tBOOL\tnone\t-\tH1,H5\nresumed\tEXP\tuninit\t-\tK1\nrig\tREF\tuninit\t-\tK1\nseen\tEXP\tuninit\t-\tK1\nsignalJob\tREF\tuninit\t-\tK1\nsignalReturned\tBOOL\tnone\t-\tK1\nsite\tENUM\tnone\t-\tctor\ntabs\tL[EXP]\tnone\t-\tH1,H5\n=com.jay.fxi.budget.S64cMiQueue\$Arm\ndelivered\tEXP\tnone\t-\tctor\ngrants\tNUM:count\tnone\t-\tctor\nloop\tREF\tnone\t-\tctor\nnext\tEXP\tnone\t-\tctor\npulls\tNUM:count\tnone\t-\tctor\nsnapshot\tEXP\tnone\t-\tctor\ntabs\tNUM:count\tnone\t-\tctor\n=com.jay.fxi.budget.S64cMiQueue\$End\nevent\tEXP\tnone\t-\tctor\nfact\tEXP\tnone\t-\tctor\nsnapshot\tEXP\tnone\t-\tctor\n=com.jay.fxi.budget.S64cMiQueue\$LoopHold\nboundary\tOMIT:threadLocal\tnone\t-\t-\ncleanupReleases\tNUM:count\tnone\t-\tK1\nexecutor\tREF\tnone\t-\tctor\nfault\tOMIT:lambda\tuninit\t-\t-\nheldJob\tREF\tuninit\thold\tR7\nheldThread\tREF\tuninit\thold\tR7\nkept\tREF\tnull\thold\tR7\nlock\tOMIT:lock\tnone\t-\t-\nreleases\tNUM:count\tnone\t-\tK1\ntarget\tREF\tnull\thold\tR7\nthreads\tNUM:count\tnone\t-\tK1,H5\nworker\tREF\tuninit\t-\tK1\n=com.jay.fxi.budget.S64cMiQueue\$Park\nfact\tEXP\tnone\t-\tctor\ninputs\tREF\tnone\t-\tctor\niterator\tREF\tnone\t-\tctor\nloop\tREF\tnone\t-\tctor\nrunnable\tREF\tnone\t-\tctor\nwait\tNUM:ord\tnone\t-\tctor\n=com.jay.fxi.budget.S64cMiQueue\$Pull\naccess\tEXP\tnull\t-\tK9\nentered\tEXP\tnull\t-\tH1,H5,D7-9\nissuer\tEXP\tnull\t-\tK9\njob\tREF\tnone\t-\tctor\nrequested\tNUM:ns\tnone\t-\tctor\nresult\tEXP\tuninit\t-\tK9\nrevised\tEXP\tuninit\t-\tK9\nthread\tREF\tuninit\t-\tK9\nwithdrawal\tBOOL\tnone\t-\tctor\n=com.jay.fxi.budget.S64cMiQueue\$Reader\nbase\tGRAM:class\tnone\t-\tctor\nbuffered\tREF\tnone\t-\tctor\nchannel\tGRAM:class\tnone\t-\tctor\ndata\tOMIT:reflect\tnone\t-\t-\ndoneRcv\tREF\tnone\t-\tctor\nid\tOMIT:reflect\tnone\t-\t-\niterator\tGRAM:class\tnone\t-\tctor\nkt\tGRAM:class\tnone\t-\tctor\nlibrary\tGRAM:jar\tnone\t-\tctor\nmask\tNUM:mask\tnone\t-\tctor\nnextField\tOMIT:reflect\tnone\t-\t-\nnode\tGRAM:class\tnone\t-\tctor\nreceiveSegment\tOMIT:reflect\tnone\t-\t-\nreceiversField\tOMIT:reflect\tnone\t-\t-\nsegmentSize\tNUM:count\tnone\t-\tctor\nsegmentType\tGRAM:class\tnone\t-\tctor\nsendSegment\tOMIT:reflect\tnone\t-\t-\nsendersField\tOMIT:reflect\tnone\t-\t-\nshift\tNUM:bits\tnone\t-\tctor\nsymbol\tGRAM:class\tnone\t-\tctor\nsymbolName\tOMIT:reflect\tnone\t-\t-\n=com.jay.fxi.budget.S64cMiQueue\$Reader\$Cell\nelement\tREF\tnull\t-\tctor\nindex\tNUM:ord\tnone\t-\tctor\noffset\tNUM:ord\tnone\t-\tctor\nsegment\tREF\tnone\t-\tctor\nstate\tREF\tnull\t-\tctor\n=com.jay.fxi.budget.S64cMiQueue\$Restore\ncall\tNUM:ord\tnone\t-\tctor\njob\tREF\tnone\t-\tctor\nrelease\tEXP\tnull\t-\tH1,H5\nrequested\tEXP\tnull\t-\tH1,H5\nresult\tENUM\tuninit\t-\tK9\nreturned\tEXP\tnull\t-\tK9\nwaited\tBOOL\tnone\t-\tH1,H5\n=com.jay.fxi.budget.S64cMiRecorder\nfirsts\tL[P(NUM:id,EXP)]\tnone\trec\tK1,K9,H1,H2,H3,H5,D7-10,D7-13,R3\nheader\tEXP\tnone\t-\tseal,K1\nissues\tL[GRAM:code]\tnone\trec\tK1,K9,H1,H2,H3,H5,D7-10,D7-13,R3,S4\nlastNs\tNUM:ns\tnone\trec\tK1,K9,H1,H2,H3,H5,D7-10,D7-13,R3\nlock\tOMIT:lock\tnone\t-\t-\nnanoTime\tOMIT:lambda\tnone\t-\t-\nnextRef\tNUM:rec\tnone\trec\tK1,K9,H1,H2,H3,H5,D7-10,D7-13,R3\noriginNs\tNUM:mono\tnone\t-\tctor\nrefs\tK{REF=NUM:rec}\tnone\trec\tK1,K9,H1,H2,H3,H5,D7-10,D7-13,R3\nsamplingSendClock\tBOOL\tnone\trec\tK1,K9,H1,H2,H3,H5,D7-10,D7-13,R3\nsealedAt\tNUM:count\tuninit\trec\tseal,K1\nsite\tENUM\tnone\t-\tctor\nslots\tL[EXP]\tnone\trec\tseal\nvalues\tK{LIT:space=K{SPACE:byKey=NUM:recv:byKey}}\tnone\trec\tK1,K9,H1,H2,H3,H5,D7-10,D7-13,R3\n=com.jay.fxi.budget.S64cMiRecorder\$Mark\nindex\tNUM:ord\tnone\t-\tctor\nkind\tENUM\tnone\t-\tctor\n=com.jay.fxi.budget.S64cMiRecorder\$Slot\nbound\tBOOL\tnone\trec\tseal\ndata\tEXP\tboth\trec\tseal\nevent\tEXP\tnone\t-\tctor\nhandle\tEXP\tnull\trec\tseal\nmarked\tBOOL\tnone\t-\tctor\n=com.jay.fxi.budget.S64cMiSettlement\nanswers\tL[EXP]\tnone\t-\tK9\napplies\tL[EXP]\tnone\t-\tK9\napplyHook\tOMIT:lambda\tuninit\t-\t-\napprovalReads\tL[EXP]\tnone\t-\tK9\napprovedTimers\tL[REF]\tnone\t-\tK1\nbases\tL[EXP]\tnone\t-\tK1\nbeforeHook\tOMIT:lambda\tuninit\t-\t-\nbusy\tOMIT:transient\tnone\t-\t-\ncClass\tGRAM:class\tnone\t-\tctor\ncauses\tK{EXP=EXP}\tnone\t-\tK1\nconfirmed\tL[REF]\tnone\t-\tK1\ndeadlines\tL[P(EXP,EXP)]\tnone\t-\tK9\nedges\tL[EXP]\tnone\t-\tK9\nfeeds\tL[EXP]\tnone\t-\tK1\nfetches\tL[EXP]\tnone\t-\tK9\nfinalState\tEXP\tuninit\t-\tK1\nfirstQuery\tEXP\tuninit\t-\tK1\nfloors\tL[EXP]\tnone\t-\tK1\nhandovers\tL[P(EXP,EXP)]\tnone\t-\tK9\nidentities\tL[EXP]\tnone\t-\tK9\nincrements\tL[EXP]\tnone\t-\tK1\ninitial\tEXP\tuninit\t-\tK1\nintervals\tL[EXP]\tnone\t-\tK1\nissuerObserver\tREF\tnone\t-\tctor\nlast\tK{GRAM:topic=NUM:ord}\tnone\t-\tK1\noriginalExpiries\tK{LIT:expiryField=REF}\tuninit\t-\tK1\noriginalResources\tEXP\tuninit\t-\tK1\npacClass\tGRAM:class\tnone\t-\tctor\npath\tEXP\tuninit\t-\tK1\npremiums\tL[EXP]\tnone\t-\tK1\npromotions\tL[EXP]\tnone\t-\tK1\npublications\tL[EXP]\tnone\t-\tK9\nqueryHook\tOMIT:lambda\tuninit\t-\t-\nrejectionReads\tL[P(EXP,EXP)]\tnone\t-\tK9\nresources\tEXP\tuninit\t-\tK1\nrestores\tOMIT:lambda\tnone\t-\t-\nrig\tREF\tuninit\t-\tK1\nroots\tL[EXP]\tnone\t-\tK9\nrunning\tOMIT:transient\tnone\t-\t-\nscheduleReads\tL[EXP]\tnone\t-\tK9\nserial\tNUM:ord\tnone\t-\tK1,K9\nsettled\tEXP\tuninit\t-\tK1\n"
        private const val T1 = "starts\tL[EXP]\tnone\t-\tK9\nstopped\tBOOL\tnone\t-\tK1\nsupport\tL[EXP]\tnone\t-\tK1\ntClass\tGRAM:class\tnone\t-\tctor\ntimerReads\tL[EXP]\tnone\t-\tK1,K9\nwindow\tEXP\tuninit\t-\tK1\nwindowClosed\tBOOL\tnone\t-\tK1\nwrapped\tBOOL\tnone\t-\tK1\nwrites\tL[EXP]\tnone\t-\tK9\n=com.jay.fxi.budget.S64cMiSettlement\$Answer\nbefore\tEXP\tnone\t-\tctor\nfence\tEXP\tnone\t-\tctor\nidentity\tSPACE:binding\tnone\t-\tctor\norder\tNUM:ord\tnone\t-\tctor\noutcome\tREF\tnone\t-\tctor\n=com.jay.fxi.budget.S64cMiSettlement\$Apply\nactive\tBOOL\tnone\t-\tctor\nat\tEXP\tnone\t-\tctor\nintent\tENUM\tnone\t-\tctor\norder\tNUM:ord\tnone\t-\tctor\nprobe\tNUM:ord\tnone\t-\tctor\nsnapshot\tEXP\tnone\t-\tctor\n=com.jay.fxi.budget.S64cMiSettlement\$Cause\nfact\tEXP\tnone\t-\tctor\nquery\tEXP\tnull\t-\tctor\n=com.jay.fxi.budget.S64cMiSettlement\$Edge\nactive\tREF\tnull\t-\tctor\nat\tEXP\tnone\t-\tctor\nattempt\tEXP\tnone\t-\tctor\ncell\tEXP\tnull\t-\tctor\ndecoded\tEXP\tnone\t-\tctor\nmillis\tNUM:ms\tnone\t-\tctor\nstage\tENUM\tnone\t-\tctor\nstore\tEXP\tnone\t-\tctor\nticket\tREF\tnull\t-\tctor\n=com.jay.fxi.budget.S64cMiSettlement\$Feed\na\tEXP\tnone\t-\tctor\nat\tEXP\tnone\t-\tctor\nselected\tL[GRAM:topic]\tnone\t-\tctor\n=com.jay.fxi.budget.S64cMiSettlement\$Fetch\nenter\tEXP\tnone\t-\tctor\nexit\tEXP\tuninit\t-\tK9\nlink\tEXP\tnone\t-\tctor\npremium\tBOOL\tnone\t-\tctor\nresult\tREF\tboth\t-\tK9\n=com.jay.fxi.budget.S64cMiSettlement\$General\na\tEXP\tnone\t-\tctor\nat\tEXP\tnone\t-\tctor\nvalues\tK{GRAM:topic=NUM:ord}\tnone\t-\tctor\n=com.jay.fxi.budget.S64cMiSettlement\$Identity\nenter\tEXP\tnone\t-\tctor\nexit\tEXP\tuninit\t-\tK9\nresult\tSPACE:binding\tboth\t-\tK9\n=com.jay.fxi.budget.S64cMiSettlement\$Increment\nat\tEXP\tnone\t-\tctor\ngeneration\tNUM:ord\tnone\t-\tctor\nprevious\tNUM:ord\tnone\t-\tctor\ntopic\tGRAM:topic\tnone\t-\tctor\n=com.jay.fxi.budget.S64cMiSettlement\$Interval\nedge\tEXP\tnone\t-\tctor\nfrom\tEXP\tnone\t-\tctor\nkind\tENUM\tnone\t-\tctor\npath\tEXP\tnone\t-\tctor\nproof\tLIT:intervalProof\tnone\t-\tctor\nto\tEXP\tnone\t-\tctor\n=com.jay.fxi.budget.S64cMiSettlement\$Inventory\nbodies\tL[EXP]\tnone\t-\tctor\nexchanges\tL[EXP]\tnone\t-\tctor\nio\tL[REF]\tnone\t-\tctor\nlinks\tL[EXP]\tnone\t-\tctor\nprobes\tL[REF]\tnone\t-\tctor\nqueries\tL[EXP]\tnone\t-\tctor\nrests\tL[EXP]\tnone\t-\tctor\ntraceSize\tNUM:count\tnone\t-\tctor\n=com.jay.fxi.budget.S64cMiSettlement\$KWrite\nat\tEXP\tnone\t-\tctor\nepoch\tNUM:id\tnone\t-\tctor\nreceipt\tREF\tnull\t-\tctor\nrest\tEXP\tnull\t-\tctor\nrevision\tNUM:ord\tnone\t-\tctor\n=com.jay.fxi.budget.S64cMiSettlement\$Point\nframes\tL[FRAME]\tnone\t-\tctor\njob\tREF\tnull\t-\tctor\nns\tNUM:ns\tnone\t-\tctor\nseq\tNUM:ord\tnone\t-\tctor\nthread\tREF\tnone\t-\tctor\n=com.jay.fxi.budget.S64cMiSettlement\$Premium\nat\tEXP\tnone\t-\tctor\nfrom\tEXP\tnone\t-\tctor\nowner\tEXP\tnone\t-\tctor\nsnapshot\tEXP\tnone\t-\tctor\n=com.jay.fxi.budget.S64cMiSettlement\$Promotion\nactive\tREF\tnone\t-\tctor\nat\tEXP\tnone\t-\tctor\nepoch\tNUM:id\tnone\t-\tctor\npath\tEXP\tnone\t-\tctor\nreceipt\tREF\tnull\t-\tctor\nstamp\tSPACE:stamp\tnone\t-\tctor\n=com.jay.fxi.budget.S64cMiSettlement\$PublicRead\nat\tEXP\tnone\t-\tctor\ncontest\tEXP\tnone\t-\tctor\nprobe\tNUM:ord\tnone\t-\tctor\nraw\tEXP\tnone\t-\tctor\nregistered\tK{NUM:ord=REF}\tnone\t-\tctor\n=com.jay.fxi.budget.S64cMiSettlement\$Root\nbegin\tNUM:ns\tnone\t-\tctor\nended\tNUM:ns\tuninit\t-\tK9\nfailure\tGRAM:class\tboth\t-\tK9\njob\tREF\tnone\t-\tctor\n=com.jay.fxi.budget.S64cMiSettlement\$Schedule\nat\tEXP\tnone\t-\tctor\nattempt\tNUM:count\tnone\t-\tctor\nbinding\tEXP\tnone\t-\tctor\nfloor\tNUM:ms\tnull\t-\tctor\ninFlight\tL[NUM:ord]\tnone\t-\tctor\nmillis\tNUM:ms\tnone\t-\tctor\npending\tREF\tnull\t-\tctor\nrevision\tNUM:ord\tnone\t-\tctor\n=com.jay.fxi.budget.S64cMiSettlement\$Start\nat\tEXP\tnone\t-\tctor\nbinding\tEXP\tnone\t-\tctor\ncopy\tEXP\tnone\t-\tctor\nregistration\tREF\tnone\t-\tctor\nsnapshot\tEXP\tnone\t-\tctor\n=com.jay.fxi.budget.S64cMiSettlement\$State\nbinding\tEXP\tnone\t-\tctor\ncontest\tEXP\tnone\t-\tctor\nowed\tNUM:rec\tnull\t-\tctor\npremium\tGRAM:class\tnone\t-\tctor\nregistered\tL[NUM:ord]\tnone\t-\tctor\nsnapshot\tEXP\tnone\t-\tctor\ntimers\tEXP\tnone\t-\tctor\nview\tEXP\tnone\t-\tctor\n=com.jay.fxi.budget.S64cMiSettlement\$Support\nfirstSeq\tNUM:ord\tnone\t-\tctor\nids\tK{ENUM=GRAM:hex}\tnone\t-\tctor\nitem\tLIT:proofItem\tnone\t-\tctor\nlastSeq\tNUM:ord\tnone\t-\tctor\nranges\tK{LIT:rangeName=NUM:count}\tnone\t-\tctor\nthroughNs\tNUM:ns\tnone\t-\tctor\nverified\tBOOL\tnone\t-\tctor\n=com.jay.fxi.budget.S64cMiSettlement\$TimerRead\napproval\tREF\tnull\t-\tctor\ndeadline\tNUM:ms\tnull\t-\tctor\nhold\tREF\tnull\t-\tctor\nholdSeq\tNUM:ord\tnone\t-\tctor\nns\tNUM:ns\tnone\t-\tctor\nprobe\tNUM:ord\tnone\t-\tctor\n=com.jay.fxi.budget.S64cMiSettlement\$Window\napi\tNUM:count\tnone\t-\tctor\nat\tNUM:ns\tnone\t-\tctor\ncallbacks\tNUM:count\tnone\t-\tctor\nclocks\tNUM:count\tnone\t-\tctor\ndecoded\tNUM:count\tnone\t-\tctor\nedges\tNUM:count\tnone\t-\tctor\ngrantResults\tNUM:count\tnone\t-\tctor\ngrants\tNUM:count\tnone\t-\tctor\nloads\tNUM:count\tnone\t-\tctor\nobservations\tNUM:count\tnone\t-\tctor\npublications\tNUM:count\tnone\t-\tctor\nrequests\tNUM:count\tnone\t-\tctor\nrests\tNUM:count\tnone\t-\tctor\nseq\tNUM:ord\tnone\t-\tctor\nsignals\tNUM:count\tnone\t-\tctor\nwrites\tNUM:count\tnone\t-\tctor\n=com.jay.fxi.budget.S64cMiSockets\nactive\tOMIT:transient\tnone\t-\t-\ncancelFact\tOMIT:lambda\tnull\t-\t-\ncleanup\tBOOL\tnone\t-\tK1\nclients\tL[EXP]\tnone\tsockets\tK9,D7-13\nclosed\tBOOL\tnone\tsockets\tK1,D7-13\nclosing\tL[P(NUM:rec,NUM:code)]\tnone\tsockets\tK9,D7-13\ncontexts\tOMIT:threadLocal\tnone\t-\t-\ndecoded\tOMIT:lambda\tnull\t-\t-\ndelegated\tOMIT:lambda\tnull\t-\t-\nencodedMark\tEXP\tuninit\tsockets\tK9,D7-13\nencodes\tL[EXP]\tnone\tsockets\tK9,D7-13\nexpected\tVAL\tuninit\tsockets\tK9,D7-13\nfirst\tEXP\tuninit\tsockets\tK1,D7-13\njson\tREF\tnone\t-\tctor\nlock\tOMIT:lock\tnone\t-\t-\npeer\tEXP\tnone\t-\tctor\nport\tEXP\tnone\t-\tctor\nraw\tK{ENUM=NUM:count}\tnone\tsockets\tK1,K9,D7-13\nreceived\tL[EXP]\tnone\tsockets\tK9,D7-13\nrecorder\tEXP\tnone\t-\tctor\nregistered\tK{EXP=BOOL}\tnone\tsockets\tK9,D7-13\nsent\tL[EXP]\tnone\tsockets\tK9,D7-13\nserver\tREF\tuninit\tsockets\tK1,D7-13\nservers\tK{REF=BOOL}\tnone\tsockets\tK9,D7-13\nsingle\tEXP\tuninit\tsockets\tK1,D7-13\ntarget\tEXP\tuninit\tsockets\tK1,D7-13\nunanswered\tK{EXP=BOOL}\tnone\tsockets\tK1,D7-13\nunsubscribes\tK{EXP=L[LIT:stage]}\tnone\tsockets\tK9,D7-13\nwire\tEXP\tuninit\tsockets\tK1,D7-13\n=com.jay.fxi.budget.S64cMiSockets\$Attempt\nkey\tEXP\tnull\t-\tctor\nreported\tBOOL\tnone\tsockets\tK1,K9,D7-13\nresult\tBOOL\tuninit\tsockets\tK9,D7-13\nsubject\tREF\tnone\t-\tctor\n=com.jay.fxi.budget.S64cMiSockets\$Call\nclient\tREF\tnone\t-\tctor\ndigest\tGRAM:hex\tnone\t-\tctor\nframe\tREF\tuninit\tsockets\tK9,D7-13\nrequestId\tVAL\tnull\t-\tctor\nreturned\tBOOL\tnone\tsockets\tK9,D7-13\ntext\tEXP\tnull\tsockets\tK9,D7-13\n=com.jay.fxi.budget.S64cMiSockets\$Encoding\njob\tREF\tnull\t-\tctor\nkey\tEXP\tnone\t-\tctor\n=com.jay.fxi.budget.S64cMiSockets\$RecordingSocket\nactual\tREF\tuninit\tsockets\tR2\ncallback\tBOOL\tnone\tsockets\tK9,D7-13\ncallbackMark\tEXP\tnull\tsockets\tK9,D7-13\nfactoryMark\tEXP\tnull\tsockets\tK9,D7-13\nreturned\tBOOL\tnone\tsockets\tK9,D7-13\nthis\$0\tREF\tnone\t-\tctor\n=com.jay.fxi.budget.S64cMiSockets\$RequestKey\nid\tVAL\tnone\t-\tctor\noperation\tGRAM:op\tnone\t-\tctor\ntopics\tL[GRAM:topic]\tnone\t-\tctor\n=com.jay.fxi.budget.S64cMiWithdrawal\naccess\tEXP\tuninit\t-\tK9\narmed\tEXP\tuninit\t-\tK1\ncancellation\tL[FRAME]\tuninit\t-\tH1\nchecked\tBOOL\tnone\t-\tK1\nconflicts\tL[REF]\tnone\t-\tK1,K9,H1\ndelegated\tEXP\tuninit\t-\tK9\nfocus\tEXP\tuninit\t-\tK1\npublication\tREF\tnone\t-\tctor\npublishedEnd\tEXP\tuninit\t-\tK9\npulling\tBOOL\tnone\t-\tH1,D7-9\npulls\tL[EXP]\tnone\t-\tH1,D7-9\nreleaseTab\tREF\tnone\t-\tctor\nrestoring\tBOOL\tnone\t-\tH1\nrig\tREF\tuninit\t-\tK1\nseen\tEXP\tuninit\t-\tK1\nsignalJob\tREF\tuninit\t-\tK1\nsignalReturned\tBOOL\tnone\t-\tK1\nsite\tENUM\tnone\t-\tctor\ntabs\tL[EXP]\tnone\t-\tH1\n=com.jay.fxi.budget.S64cMiWithdrawal\$Arm\ndelivered\tEXP\tnone\t-\tctor\ngrants\tNUM:count\tnone\t-\tctor\nloop\tREF\tnone\t-\tctor\nnext\tEXP\tnone\t-\tctor\npulls\tNUM:count\tnone\t-\tctor\nsnapshot\tEXP\tnone\t-\tctor\ntabs\tNUM:count\tnone\t-\tctor\n=com.jay.fxi.budget.S64cMiWithdrawal\$End\nevent\tEXP\tnone\t-\tctor\nfact\tEXP\tnone\t-\tctor\nsnapshot\tEXP\tnone\t-\tctor\n=com.jay.fxi.budget.S64cMiWithdrawal\$Pull\naccess\tEXP\tnull\t-\tK9\nentered\tEXP\tnull\t-\tH1,D7-9\nissuer\tEXP\tnull\t-\tK9\njob\tREF\tnone\t-\tctor\nrequested\tNUM:ns\tnone\t-\tctor\nresult\tEXP\tuninit\t-\tK9\nrevised\tEXP\tuninit\t-\tK9\nthread\tREF\tuninit\t-\tK9\nwithdrawal\tBOOL\tnone\t-\tctor\n=com.jay.fxi.budget.S64cMiWithdrawal\$Restore\ncall\tNUM:ord\tnone\t-\tctor\njob\tREF\tnone\t-\tctor\nrelease\tEXP\tnull\t-\tH1\nrequested\tEXP\tnull\t-\tH1\nresult\tENUM\tuninit\t-\tK9\nreturned\tEXP\tnull\t-\tK9\nwaited\tBOOL\tnone\t-\tH1\n=com.jay.fxi.budget.S64cObservation\nerrors\tL[GRAM:code]\tnone\tobs\tK1,H1,H2\nevents\tL[EXP]\tnone\tobs\tK1,H1,H2,D7-1\nids\tK{REF=NUM:id}\tnone\tobs\tK1,H1,H2,D7-1\njobs\tK{REF=EXP}\tnone\tobs\tH1\nlock\tOMIT:lock\tnone\t-\t-\nmi\tEXP\tnull\t-\tK1\nnowMillis\tOMIT:lambda\tnone\t-\t-\npending\tK{REF=K{REF=EXP}}\tnone\tobs\tH1\nrow\tLIT:row\tnone\t-\tctor\nsequence\tNUM:ord\tnone\tobs\tK1,H1,H2,D7-1\n=com.jay.fxi.budget.S64cObservation\$Event\nat\tNUM:ms\tnone\t-\tctor\ncancelled\tBOOL\tnull\t-\tctor\ncompleted\tBOOL\tnull\t-\tctor\njob\tNUM:id\tnull\t-\tctor\nkind\tGRAM:eventKind\tnone\t-\tctor\nseq\tNUM:ord\tnone\t-\tctor\nsubject\tNUM:id\tnone\t-\tctor\n=com.jay.fxi.budget.S64cObservation\$JobWitness\ncompletionCallback\tBOOL\tnone\t-\tD7-1\noriginal\tREF\tnone\t-\tctor\n=com.jay.fxi.budget.S64cQueryStart\nintent\tENUM\tnone\t-\tctor\njob\tREF\tnone\t-\tctor\norder\tNUM:ord\tnone\t-\tctor\norigin\tENUM\tnone\t-\tctor\npac\tREF\tnone\t-\tctor\nreapprovalOnly\tBOOL\tnone\t-\tctor\nstartedAt\tNUM:ms\tnone\t-\tctor\n=com.jay.fxi.budget.S64cRigHooks\nbootstrap\tOMIT:lambda\tnone\t-\t-\ncontest\tEXP\tnone\t-\tctor\nissuer\tOMIT:lambda\tnone\t-\t-\njitter\tOMIT:lambda\tnone\t-\t-\nmiClockFailure\tTHR\tnull\t-\tH1\nobserveJobs\tBOOL\tnone\t-\tctor\nobserver\tREF\tnone\t-\tctor\npacReady\tOMIT:lambda\tnone\t-\t-\nrecheckClock\tOMIT:lambda\tnone\t-\t-\nservice\tOMIT:lambda\tnone\t-\t-\nsource\tOMIT:lambda\tnone\t-\t-\nstore\tOMIT:lambda\tnone\t-\t-\ntopicClock\tOMIT:lambda\tnone\t-\t-\n=com.jay.fxi.budget.SendRecorder\ninterceptor\tOMIT:lambda\tnone\t-\t-\nnowMillis\tOMIT:lambda\tnone\t-\t-\nonExchangeAllocated\tOMIT:lambda\tnull\t-\t-\nrecorded\tL[EXP]\tnone\tself\tH2\n=com.jay.fxi.budget.SendRecorder\$Exchange\nbodyEnd\tNUM:ms\tuninit\t-\tH1,H2,ex:bodyEnd\nbodyEnded\tBOOL\tnone\t-\tH1,H2,ex:bodyEnded\nend\tNUM:ms\tuninit\t-\tH2\nmiInstalled\tBOOL\tnone\tbody\tK9\nmiObserver\tOMIT:lambda\tnull\t-\t-\npath\tGRAM:path\tnone\t-\tctor\nquery\tK{LIT:queryParam=VAL}\tnone\t-\tctor\nstart\tNUM:ms\tnone\t-\tctor\nstatus\tNUM:code\tnull\t-\tH2\nzone\tLIT:zone\tnone\t-\tctor\n=com.jay.fxi.data.auth.AuthIdentity\nauthGeneration\tNUM:ord\tnone\t-\tctor\nuid\tSPACE:uid\tnone\t-\tctor\n=com.jay.fxi.data.auth.AuthIdentityFence\nauthGeneration\tNUM:ord\tnone\t-\tctor\nuid\tSPACE:uid\tnone\t-\tctor\n=com.jay.fxi.data.entitlements.AccessEpochRecord\nkrxCapabilityEpoch\tVAL\tnull\t-\tctor\nmayContainKrxData\tBOOL\tnone\t-\tctor\nmayContainPremiumData\tBOOL\tnone\t-\tctor\nownerUid\tSPACE:uid\tnull\t-\tctor\npendingPurges\tL[EXP]\tnone\t-\tctor\nteardownOwedFor\tSPACE:uid\tnull\t-\tctor\nuserAccessEpoch\tVAL\tnull\t-\tctor\n=com.jay.fxi.data.entitlements.AccessFence\nkrxCapabilityEpoch\tVAL\tnull\t-\tctor\nownerUid\tSPACE:uid\tnull\t-\tctor\nuserAccessEpoch\tVAL\tnull\t-\tctor\n=com.jay.fxi.data.entitlements.EntitlementsIdentity\nauthGeneration\tNUM:ord\tnone\t-\tctor\nownerUid\tSPACE:uid\tnone\t-\tctor\n=com.jay.fxi.data.entitlements.KrxBetaPac\ncheck\tREF\tnone\t-\tctor\ncoordinator\tREF\tnone\t-\tctor\ninstalledSwitch\tEXP\tnull\t-\tctor,K1\n=com.jay.fxi.data.entitlements.KrxContestKey\nbinding\tNUM:ord\tnone\t-\tctor\ndecisionGeneration\tNUM:ord\tnone\t-\tctor\nidentity\tSPACE:binding\tnull\t-\tctor\nuserAccessEpoch\tVAL\tnull\t-\tctor\n=com.jay.fxi.data.entitlements.KrxContestState\nbarrier\tNUM:ord\tnull\t-\tctor\nholdExpired\tBOOL\tnone\t-\tctor\nholdSeq\tNUM:ord\tnone\t-\tctor\nholdUntilMillis\tNUM:ms\tnull\t-\tctor\nlastStepAtMillis\tNUM:ms\tnull\t-\tctor\npermitSeq\tNUM:ord\tnone\t-\tctor\nphase\tENUM\tnone\t-\tctor\nstreak\tNUM:count\tnone\t-\tctor\n=com.jay.fxi.data.entitlements.KrxContestSwitch\nenabled\tBOOL\tnone\t-\tctor\n=com.jay.fxi.data.entitlements.KrxContestView\nkey\tSPACE:contest\tnull\t-\tctor\nreapproval\tEXP\tnone\t-\tctor\nrejectedPermit\tNUM:ord\tnone\t-\tctor\nreopenOwed\tEXP\tnull\t-\tctor\nstate\tEXP\tnone\t-\tctor\nwithheld\tEXP\tnull\t-\tctor\n=com.jay.fxi.data.entitlements.KrxReapprovalEvidence\ndebtFromRotationOnly\tBOOL\tnone\t-\tctor\nsuppressedTrueOrder\tNUM:ord\tnull\t-\tctor\ntruthfulOrder\tNUM:ord\tnull\t-\tctor\n=com.jay.fxi.data.entitlements.KrxReopenOwed\nkey\tSPACE:contest\tnone\t-\tctor\npermitSeq\tNUM:ord\tnone\t-\tctor\n=com.jay.fxi.data.entitlements.KrxSendAdmission\nadmitted\tBOOL\tnone\t-\tctor\nkrxSessionCapable\tBOOL\tnone\t-\tctor,H1\nkrxUse\tEXP\tnull\t-\tctor\nmarker\tSPACE:marker\tnone\t-\tctor\nsession\tSPACE:stamp\tnull\t-\tctor,H1\n=com.jay.fxi.data.entitlements.KrxSendMarker\nkrxCapabilityEpoch\tVAL\tnull\t-\tctor\npermitSeq\tNUM:ord\tnone\t-\tctor\n=com.jay.fxi.data.entitlements.KrxSessionStamp\ncapabilityInvalidations\tNUM:ord\tnone\t-\tctor\npermitSeq\tNUM:ord\tnone\t-\tctor\nrevision\tNUM:ord\tnone\t-\tctor\n=com.jay.fxi.data.entitlements.KrxUseLifetime\ncapabilityInvalidations\tNUM:ord\tnone\t-\tctor\nkrxCapabilityEpoch\tVAL\tnull\t-\tctor\nlifetime\tEXP\tnone\t-\tctor\n=com.jay.fxi.data.entitlements.KrxWithheld\nblockingOrders\tL[NUM:ord]\tnone\t-\tctor\nfromOrder\tNUM:ord\tnone\t-\tctor\n=com.jay.fxi.data.entitlements.PendingPurge\nkrxCapabilityEpoch\tVAL\tnull\t-\tctor\nownerUid\tSPACE:uid\tnull\t-\tctor\nscopes\tL[ENUM]\tnone\t-\tctor\nuserAccessEpoch\tVAL\tnull\t-\tctor\n=com.jay.fxi.data.entitlements.TopicAccessEnd\nbinding\tSPACE:binding\tnull\t-\tctor\nnamespace\tVAL\tnull\t-\tctor\nownerUid\tSPACE:uid\tnull\t-\tctor\nreason\tENUM\tnone\t-\tctor\nsequence\tNUM:ord\tnone\t-\tctor\n=com.jay.fxi.data.entitlements.TopicAccessFacts\nbinding\tSPACE:binding\tnull\t-\tctor\ncapabilityBlocks\tL[ENUM]\tnone\t-\tctor\ncapabilityContextUncertain\tBOOL\tnone\t-\tctor\ndecisionGeneration\tNUM:ord\tnone\t-\tctor\nissuedFor\tREF\tnull\t-\tctor\nrecordFence\tEXP\tnull\t-\tctor\nrecordUnconfirmed\tBOOL\tnone\t-\tctor\ntoken\tGRANT\tnull\t-\tctor\ntokenStanding\tBOOL\tnone\t-\tctor\nuserBlocks\tL[ENUM]\tnone\t-\tctor\nuserContextUncertain\tBOOL\tnone\t-\tctor\n=com.jay.fxi.data.entitlements.TopicAccessSnapshot\ncapabilityInvalidations\tNUM:ord\tnone\t-\tctor\nfacts\tEXP\tnone\t-\tctor\nkrxPermitSeq\tNUM:ord\tnone\t-\tctor\nlastCapabilityEnd\tEXP\tnull\t-\tctor\nlastUserEnd\tEXP\tnull\t-\tctor\nrevision\tNUM:ord\tnone\t-\tctor\nuserEndInvalidationsFloor\tNUM:ord\tnone\t-\tctor\nuserInvalidations\tNUM:ord\tnone\t-\tctor\n=com.jay.fxi.data.entitlements.TopicGrantResult\ncause\tREF\tnull\t-\tctor\nfence\tEXP\tnull\t-\tctor\nsnapshot\tEXP\tnone\t-\tctor\n=com.jay.fxi.data.entitlements.TopicRejectionReservation\ngrant\tGRANT\tnone\t-\tctor\nmarker\tSPACE:marker\tnull\t-\tctor\norder\tNUM:ord\tnone\t-\tctor\nowner\tREF\tnone\t-\tctor\nreasons\tL[ENUM]\tnone\t-\tctor\n=com.jay.fxi.data.remote.DecodedTopicFrame\$Acknowledgement\nvalue\tEXP\tnone\t-\tctor\n=com.jay.fxi.data.remote.KrxAttemptScope\nmanualTopics\tL[GRAM:topic]\tnone\t-\tctor\nread\tEXP\tnone\t-\tctor\nrequestId\tVAL\tnone\t-\tctor\nsource\tENUM\tnone\t-\tctor\ntopics\tL[GRAM:topic]\tnone\t-\tctor\nwatched\tL[GRAM:topic]\tnone\t-\tctor\n=com.jay.fxi.data.remote.KrxCommandAttempt\ncommandId\tNUM:id\tnone\t-\tctor\nconnectionGeneration\tNUM:id\tnone\t-\tctor\nconsumePermit\tNUM:ord\tnull\t-\tctor\ngeneralLifetime\tEXP\tnone\t-\tctor\ngrantEpoch\tNUM:id\tnone\t-\tctor\nkrxUse\tEXP\tnull\t-\tctor\nmanualTopics\tL[GRAM:topic]\tnone\t-\tctor\nmarker\tSPACE:marker\tnone\t-\tctor\npendingAckTopics\tL[GRAM:topic]\tnone\t-\tctor\nrequestId\tVAL\tnone\t-\tctor\nsource\tENUM\tnone\t-\tctor\nstamp\tSPACE:stamp\tnone\t-\tctor\ntopics\tL[GRAM:topic]\tnone\t-\tctor\nwatched\tL[GRAM:topic]\tnone\t-\tctor\n=com.jay.fxi.data.remote.KrxRetirementRecord\ndisposition\tENUM\tnone\t-\tctor\nlocal\tENUM\tnone\t-\tctor\nwire\tENUM\tnone\t-\tctor\n=com.jay.fxi.data.remote.KrxSubscriptionRetirement\nconnectionGeneration\tNUM:id\tnone\t-\tctor\nleaseId\tVAL\tnull\t-\tctor\nrequestId\tVAL\tnone\t-\tctor\n=com.jay.fxi.data.remote.OwnedTopicFocus\nidentity\tEXP\tnone\t-\tctor\ntab\tENUM\tnone\t-\tctor\n=com.jay.fxi.data.remote.TopicGrantToken\nvalue\tGRANT\tnone\t-\tctor\n=com.jay.fxi.data.remote.TopicSessionFence\ngrant\tGRANT\tnone\t-\tctor\nidentity\tEXP\tnone\t-\tctor\nuserAccessEpoch\tVAL\tnull\t-\tctor\n=com.jay.fxi.data.remote.TopicUseLifetime\ngrant\tGRANT\tnone\t-\tctor\ninvalidations\tNUM:ord\tnone\t-\tctor\n=com.jay.fxi.data.remote.dto.SubscriptionAck\nacceptedTopics\tL[EXP]\tnone\t-\tctor\nactiveSubscriptions\tL[EXP]\tnone\t-\tctor\noperation\tGRAM:op\tnone\t-\tctor\nrejectedTopics\tL[EXP]\tnone\t-\tctor\nremovedTopics\tL[GRAM:topic]\tnone\t-\tctor\nrequestId\tVAL\tnone\t-\tctor\n=com.jay.fxi.data.remote.dto.SubscriptionAckTopic\nleaseDurationSeconds\tNUM:ds\tnull\t-\tctor\nleaseId\tVAL\tnull\t-\tctor\ntopic\tGRAM:topic\tnone\t-\tctor\n=com.jay.fxi.data.remote.dto.SubscriptionRejection\nerror\tLIT:rejectionError\tnone\t-\tctor\ntopic\tGRAM:topic\tnone\t-\tctor\n=com.jay.fxi.data.remote.dto.TopicSubscribeRequest\nidToken\tOMIT:credential\tnull\t-\t-\nrequestId\tVAL\tnone\t-\tctor\ntopics\tL[GRAM:topic]\tnone\t-\tctor\ntype\tGRAM:op\tnone\t-\tctor\n=com.jay.fxi.domain.model.TopicSubscriptionSnapshot\nauthResolution\tENUM\tnone\t-\tctor\ncontrolState\tENUM\tnone\t-\tctor\ntopics\tK{GRAM:topic=EXP}\tnone\t-\tctor\nwholeFailure\tREF\tnull\t-\tctor\n=com.jay.fxi.domain.model.TopicSubscriptionState\nconfirmed\tBOOL\tnone\t-\tctor\ndeliveryState\tENUM\tnone\t-\tctor\ndesired\tBOOL\tnone\t-\tctor\nreceiveGeneration\tNUM:ord\tnone\t-\tctor\nrejection\tENUM\tnull\t-\tctor\nrevalidationAttempt\tNUM:count\tnone\t-\tctor\n"
        fun text(): String = T0 + T1
    }
}
