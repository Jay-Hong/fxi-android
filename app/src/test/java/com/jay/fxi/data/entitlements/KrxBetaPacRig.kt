package com.jay.fxi.data.entitlements

import com.jay.fxi.data.auth.AccessOrderSequence
import com.jay.fxi.data.auth.AuthIdentityFence
import kotlinx.coroutines.CoroutineScope

/** β r2 §8.1: callers own every real dependency and fault; this factory only enables and checks PAC. */
internal data class KrxBetaPac(
    val coordinator: PremiumAccessCoordinator,
    val check: KrxOnPublicationCheck
) {
    private var installedSwitch: KrxContestSwitch? = null
    val sharedSwitch: KrxContestSwitch get() = checkNotNull(installedSwitch)
    constructor(coordinator: PremiumAccessCoordinator, check: KrxOnPublicationCheck, sharedSwitch: KrxContestSwitch) :
        this(coordinator, check) { installedSwitch = sharedSwitch }
}

internal fun krxBetaPac(
    source: EntitlementsSource,
    store: AccessEpochStore,
    userPurger: UserScopePurger,
    capabilityPurger: CapabilityScopePurger,
    scope: CoroutineScope,
    clock: RecheckClock,
    liveFence: () -> AuthIdentityFence?,
    orders: AccessOrderSequence,
    jitter: ProbeJitter = ProbeJitter.None,
    persistenceRetryDelayMillis: Long = 1_000L,
    beforeRecheckSettled: suspend (Long, Long) -> Unit = { _, _ -> },
    onLossReapprovalScheduled: (RefreshIntent, Long) -> Unit = { _, _ -> },
    beforeRejectionRecheckArmed: suspend () -> Unit = {},
    restart: AccessRestartCoordinator? = null,
    /** The switch the caller's other parts hold; without one, this PAC has its own. */
    provided: KrxContestSwitch? = null
): KrxBetaPac {
    val check = KrxOnPublicationCheck()
    val sharedSwitch = (provided ?: KrxContestSwitch(true)).also { require(it.enabled) }
    val coordinator = PremiumAccessCoordinator(
        source = source, store = store, userPurger = userPurger, capabilityPurger = capabilityPurger,
        scope = scope, clock = clock, liveFence = liveFence, orders = orders, jitter = jitter,
        persistenceRetryDelayMillis = persistenceRetryDelayMillis,
        beforeRecheckSettled = beforeRecheckSettled,
        onLossReapprovalScheduled = onLossReapprovalScheduled,
        beforeRejectionRecheckArmed = beforeRejectionRecheckArmed,
        krxContest = sharedSwitch,
        restart = restart
    )
    coordinator.onAccessPublishedForTest = check
    return KrxBetaPac(coordinator, check, sharedSwitch)
}

/** D19 일반 rig가 PAC를 직접 조립할 때만 발급한다. 한 행에 한 번만 연결한다. */
internal class S64cD19On(val sharedSwitch: KrxContestSwitch = KrxContestSwitch(true)) {
    init { require(sharedSwitch.enabled) }
    val checker = KrxOnPublicationCheck()
    private var installed: PremiumAccessCoordinator? = null

    fun bind(pac: PremiumAccessCoordinator) {
        check(installed == null && pac.onAccessPublishedForTest == null)
        checkNotNull(pac.krxContestView)
        check(com.jay.fxi.budget.S64cAssembly.field(pac, "krxContest") === sharedSwitch)
        pac.onAccessPublishedForTest = checker
        installed = pac
    }

    fun verify() {
        check(checkNotNull(installed).onAccessPublishedForTest === checker)
    }
}
