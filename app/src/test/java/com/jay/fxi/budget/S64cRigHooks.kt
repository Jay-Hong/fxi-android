package com.jay.fxi.budget

import com.jay.fxi.data.auth.AuthIdentityFence
import com.jay.fxi.data.entitlements.AccessEpochStore
import com.jay.fxi.data.entitlements.EntitlementsSource
import com.jay.fxi.data.entitlements.KrxContestSwitch
import com.jay.fxi.data.entitlements.PremiumAccessCoordinator
import com.jay.fxi.data.entitlements.ProbeJitter
import com.jay.fxi.data.entitlements.RecheckClock
import com.jay.fxi.data.entitlements.S64cD19On
import com.jay.fxi.data.entitlements.TopicGrantIssuer
import com.jay.fxi.data.remote.AuthenticatedApiService
import com.jay.fxi.data.remote.TopicCommandClock
import com.jay.fxi.data.remote.TopicSnapshotOutcome
import com.jay.fxi.data.remote.TopicUseAuthority
import com.jay.fxi.di.EntitlementsModule
import com.jay.fxi.domain.model.FreeTab
import com.jay.fxi.time.AppClock
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.EmptyCoroutineContext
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
    val pacReady: (PremiumAccessCoordinator) -> Unit = {},
    /** B12 βa ①a: 그래프 builder가 받을 스위치를 rig의 공유 스위치에서 고른다. 기본은 지금처럼 OFF다. */
    val graphSwitch: (KrxContestSwitch) -> KrxContestSwitch = { KrxContestSwitch.OFF },
    val graphClock: (AppClock) -> AppClock = { it },
    val graphAuthority: (TopicUseAuthority) -> TopicUseAuthority = { it },
    val initialTab: FreeTab = FreeTab.USD,
    /** B12 βa ②: 두 scope에 더할 요소. Job·dispatcher는 넣지 않는다. */
    val context: CoroutineContext = EmptyCoroutineContext,
    /** βb: rig가 어떻게 끝나든 정리 뒤에 부른다([finishing]). */
    val finished: () -> Unit = {}
) {
    companion object {
        /** βb: 앱의 공급자가 주는 바로 그 스위치로 PAC·구독·그래프를 잇고, 켬 발행 검사기를 단다. rig 하나에 한 번만 쓴다. */
        fun provided(): S64cRigHooks {
            val on = S64cD19On(EntitlementsModule.provideKrxContestSwitch())
            return S64cRigHooks(contest = on.sharedSwitch, graphSwitch = { it }, pacReady = on::bind, finished = {
                S64cAssembly.Cleanup().run {
                    attempt { on.verify() }
                    attempt { on.checker.assertHeld() }
                    finish()
                }
            })
        }
    }

    /** βb: [teardown] 뒤에 반드시 [finished]를 부른다. 먼저 난 실패를 그대로 던지고 나중 것은 그 아래에 붙인다. */
    inline fun finishing(teardown: () -> Unit) {
        val audit = S64cAssembly.Cleanup()
        try {
            teardown()
        } catch (failure: Throwable) {
            audit.first = failure
            throw failure
        } finally {
            audit.attempt(finished)
            audit.finish()
        }
    }

    private val observer = S64cCurrentCoroutine()
    fun scope(original: CoroutineScope): CoroutineScope =
        if (observeJobs) CoroutineScope(original.coroutineContext + observer + context) else original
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
