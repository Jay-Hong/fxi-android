package com.jay.fxi.budget

import com.jay.fxi.budget.S64cMiEvidence.*
import kotlinx.coroutines.Job
import okhttp3.Request
import okhttp3.WebSocket
import okio.ByteString

/**
 * F2 합성 시험용 도구. 표본 사건열을 관측 API로 다시 기록할 때, 표본 사실이 가리키는 번호와
 * 기록기가 매기는 객체 번호가 같아지도록 객체를 미리 그 번호에 앉힌다. 실물 증거로 쓰지 않는다.
 */
internal object S64cMiRig {
    class Socket(var result: () -> Boolean = { true }) : WebSocket {
        val sent = mutableListOf<String>()
        override fun request(): Request = Request.Builder().url("http://localhost/").build()
        override fun queueSize(): Long = 0
        override fun send(text: String): Boolean { sent += text; return result() }
        override fun send(bytes: ByteString): Boolean = error("unused")
        override fun close(code: Int, reason: String?): Boolean = true
        override fun cancel() {}
    }

    /** 실행 스레드를 1번에 두고, [seats]를 번호 오름차순으로 정확히 그 번호에 앉힌다. */
    fun seat(rec: S64cMiRecorder, seats: Map<Int, Any>) {
        check(rec.ref(Thread.currentThread()) == 1) { "thread-first" }
        var next = 2
        for ((n, obj) in seats.toSortedMap()) {
            check(n >= next) { "seat-order/$n" }
            repeat(n - next) { rec.ref(Any()) }
            check(rec.ref(obj) == n) { "seat/$n" }
            next = n + 1
        }
    }

    /** 표본의 Event.job 번호마다 실제 Job 하나. */
    fun jobs(e: S64cMiEvidence): Map<Int, Job> =
        e.events.mapNotNull { it.job }.toSortedSet().associateWith { Job() }

    /** 표본 사건 [from, until)을 관측 API로 다시 기록한다. seq·ns·thread·job 번호는 기록기가 정한다. */
    fun replay(rec: S64cMiRecorder, e: S64cMiEvidence, jobs: Map<Int, Job>, from: Int = 0,
        until: Int = e.events.size, edit: (Event) -> Fact? = { it.data }) {
        for (ev in e.events.subList(from, until)) {
            rec.point(ev.kind, edit(ev), ev.job?.let { jobs.getValue(it) }, ev.gateAtSend)
        }
    }

    fun index(e: S64cMiEvidence, k: Kind): Int = e.events.indexOfFirst { it.kind == k }
}
