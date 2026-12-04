package com.jay.fxi.data.local

import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.onSubscription

/** A launch and its job completion are retry signals. The journal and storage determine completion. */
internal class CutoverRetrySignal {
    private val counter = AtomicLong()
    private val changes = MutableSharedFlow<Unit>(extraBufferCapacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)

    val revision: Long get() = counter.get()

    /** Capture [revision] before the settlement pass, then await it here if the pass deferred. */
    suspend fun awaitChange(observed: Long) {
        changes.onSubscription {
            if (revision != observed) emit(Unit)
        }.first { revision != observed }
    }

    /** Once normal launch has been requested, sample the actual consumer readiness. */
    internal suspend fun probe(requireReady: suspend () -> Unit): Boolean {
        if (revision == 0L) return false
        requireReady()
        return true
    }

    internal fun watch(job: Job) {
        publish()
        job.invokeOnCompletion { publish() }
    }

    private fun publish() {
        counter.incrementAndGet()
        changes.tryEmit(Unit)
    }
}
