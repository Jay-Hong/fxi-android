package com.jay.fxi.budget

import com.jay.fxi.data.auth.AuthIdentityFence
import com.jay.fxi.data.entitlements.AccessEpochStore
import com.jay.fxi.data.entitlements.EntitlementsSource
import com.jay.fxi.data.entitlements.KrxContestSwitch
import com.jay.fxi.data.entitlements.PremiumAccessCoordinator
import com.jay.fxi.data.entitlements.ProbeJitter
import com.jay.fxi.data.entitlements.RecheckClock
import com.jay.fxi.data.entitlements.TopicGrantIssuer
import com.jay.fxi.data.remote.AuthenticatedApiService
import com.jay.fxi.data.remote.TopicCommandClock
import com.jay.fxi.data.remote.TopicSnapshotOutcome
import kotlinx.coroutines.CoroutineScope
import retrofit2.Retrofit

internal typealias S64cBootstrap =
    suspend (AuthIdentityFence, String, () -> Boolean) -> TopicSnapshotOutcome

/**
 * I1/I2/I3 전용 adapter는 각자의 구간/파일에서 만든다. 기본값은 모두 원 객체/동작이다.
 * 관측을 켜면 scope에 공개 ThreadContextElement만 추가한다. 새 Job/dispatcher를 넣지 않는다.
 * store/clock/jitter adapter는 실제 값·원 record·delay를 보존해야 한다.
 */
internal class S64cRigHooks(
    val contest: KrxContestSwitch = KrxContestSwitch.OFF,
    val observeJobs: Boolean = false,
    val service: (Retrofit) -> AuthenticatedApiService = { it.create(AuthenticatedApiService::class.java) },
    val source: (EntitlementsSource) -> EntitlementsSource = { it },
    val store: (AccessEpochStore) -> AccessEpochStore = { it },
    val issuer: (TopicGrantIssuer) -> TopicGrantIssuer = { it },
    val bootstrap: (S64cBootstrap) -> S64cBootstrap = { it },
    val topicClock: (TopicCommandClock) -> TopicCommandClock = { it },
    val recheckClock: (RecheckClock) -> RecheckClock = { it },
    val jitter: (ProbeJitter) -> ProbeJitter = { it },
    val pacReady: (PremiumAccessCoordinator) -> Unit = {}
) {
    private val observer = S64cCurrentCoroutine()
    fun scope(original: CoroutineScope): CoroutineScope =
        if (observeJobs) CoroutineScope(original.coroutineContext + observer) else original
    @Volatile internal var miClockFailure: Throwable? = null
        private set

    internal fun miTopicClock(
        original: TopicCommandClock,
        observe: (Long, kotlinx.coroutines.Job?, Array<StackTraceElement>) -> Unit
    ): TopicCommandClock {
        val clock = topicClock(original)
        return object : TopicCommandClock by clock {
            override fun nowMillis(): Long {
                val at = clock.nowMillis()
                try {
                    observe(at, S64cCurrentCoroutine.job(), Thread.currentThread().stackTrace)
                } catch (failure: Throwable) {
                    miClockFailure = failure
                }
                return at
            }
        }
    }
}
