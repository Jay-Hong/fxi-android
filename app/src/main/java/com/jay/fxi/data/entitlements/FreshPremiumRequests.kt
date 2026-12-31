package com.jay.fxi.data.entitlements

import android.util.Log
import com.jay.fxi.data.auth.AuthIdentityFence
import javax.inject.Inject
import javax.inject.Provider
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch

/**
 * S1 (D23): a protected request answered 403, or a premium push was opened, so the server is asked afresh. Neither decides
 * anything by itself.
 *
 * The first request asks at once. Those of one session that come while it runs or within [QUIET_MILLIS] after it share one later
 * question, so a burst of refusals costs two and the last one is still answered. The question goes out only as the session it
 * names, and is kept while an earlier one is still out: that one may have been answered before the refusal.
 */
@Singleton
internal class FreshPremiumRequests internal constructor(
    private val scope: CoroutineScope,
    private val reportFailure: () -> Unit = {
        Log.w("FreshPremium", "fresh premium question failed")
        Unit
    },
    /** False when an earlier question was still out and this one was not asked. */
    private val ask: suspend (AuthIdentityFence) -> Boolean
) {
    /** A provider: the coordinator's own queries go through the client that reports refusals here. */
    @Inject constructor(coordinator: Provider<PremiumAccessCoordinator>) : this(
        CoroutineScope(SupervisorJob() + Dispatchers.Default),
        ask = { !coordinator.get().askPremiumAfresh(it).earlierStillOut }
    )

    private val lock = Any()
    private val waiting = linkedSetOf<AuthIdentityFence>()
    private var running = false

    fun request(owner: AuthIdentityFence) {
        synchronized(lock) {
            waiting += owner
            if (running) return
            running = true
        }
        scope.launch {
            while (true) {
                val next = synchronized(lock) {
                    waiting.toList().also {
                        waiting.clear()
                        if (it.isEmpty()) running = false
                    }
                }
                if (next.isEmpty()) break
                for (owner in next) {
                    try {
                        if (!ask(owner)) synchronized(lock) { waiting += owner }
                    } catch (_: CancellationException) {
                        // Only this scope's own end stops the asking; a session that moved on ends its question alone.
                        ensureActive()
                    } catch (_: Exception) {
                        reportFailure()
                    }
                }
                delay(QUIET_MILLIS)
            }
        }
    }

    companion object {
        const val QUIET_MILLIS = 10_000L
    }
}
