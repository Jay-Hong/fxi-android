package com.jay.fxi.data.alerts

import com.jay.fxi.admission.ReleaseAdmission
import com.jay.fxi.data.auth.AuthIdentityFence
import com.jay.fxi.data.auth.AuthTokenProvider
import com.jay.fxi.data.entitlements.DeletionAdmissionStore
import com.jay.fxi.data.entitlements.KrxContestSwitch
import com.jay.fxi.data.entitlements.KrxSendReadAuthority
import com.jay.fxi.data.entitlements.KrxUseLifetime
import com.jay.fxi.data.entitlements.OwnedPremiumAccess
import com.jay.fxi.data.entitlements.PremiumAccessCoordinator
import com.jay.fxi.data.entitlements.confirmsPremiumFor
import com.jay.fxi.data.graph.GraphProtectedAdmission
import com.jay.fxi.data.remote.TopicRuntimeOwner
import com.jay.fxi.data.remote.TopicSessionFence
import com.jay.fxi.data.remote.TopicUseAuthority
import com.jay.fxi.data.remote.TopicUseLifetime
import javax.inject.Inject
import javax.inject.Singleton

/**
 * One protected alert use. K3 (S10-37): [krx] non-null makes it a use that also carries the 달러선물 pair; such a use is admitted
 * only while that same KRX use is ([AlertSettingsAccess.admits]), so every guard that already reads this use also stops at a KRX
 * withdrawal. Bank and comparison uses never carry one.
 */
internal class AlertSettingsUse internal constructor(
    val identity: AuthIdentityFence,
    internal val fence: TopicSessionFence,
    internal val lifetime: TopicUseLifetime,
    internal val krx: KrxUseLifetime? = null
)

@Singleton
internal class AlertSettingsAccess internal constructor(
    private val liveIdentity: () -> AuthIdentityFence?,
    private val currentAccessFence: () -> TopicSessionFence?,
    private val uses: TopicUseAuthority,
    private val premium: () -> OwnedPremiumAccess,
    private val releaseAdmission: () -> Boolean,
    private val protectedAdmission: () -> Boolean,
    private val krxUses: KrxSendReadAuthority? = null,
    private val krxSwitch: KrxContestSwitch = KrxContestSwitch.OFF
) {
    @Inject constructor(
        tokens: AuthTokenProvider,
        topic: TopicRuntimeOwner,
        uses: KrxSendReadAuthority,
        coordinator: PremiumAccessCoordinator,
        deletions: DeletionAdmissionStore,
        krxSwitch: KrxContestSwitch
    ) : this(
        tokens::currentIdentityFence,
        topic.currentAccessFence,
        uses,
        { coordinator.state.value },
        { ReleaseAdmission.isOpen },
        GraphProtectedAdmission(tokens::currentIdentityFence, deletions),
        uses,
        krxSwitch
    )

    /** Whether the 달러선물 pair may be asked about at all. OFF answers before any KRX access is read. */
    val krxEnabled: Boolean get() = krxSwitch.enabled

    /** Main. The graph may publish its fence later, or give it up for this process. */
    fun acquire(): AlertSettingsUse? {
        val identity = liveIdentity() ?: return null
        val fence = currentAccessFence() ?: return null
        val lifetime = uses.acquire(fence) ?: return null
        return AlertSettingsUse(identity, fence, lifetime).takeIf(::admits)
    }

    /** Any thread, non-blocking. A fresh acquire cannot validate a previously captured lifetime. */
    fun admits(use: AlertSettingsUse): Boolean = admitsGeneral(use) && (use.krx == null || admitsKrx(use.krx))

    /** Whether the KRX half [krx] may still happen now: the switch on and the latest snapshot admitting that same KRX use. */
    fun admitsKrx(krx: KrxUseLifetime): Boolean = krxSwitch.enabled && krxUses?.admitsKrx(krx) == true

    /** [admits] without the KRX half: whether the general use (the exchange pairs) may still happen now. */
    fun admitsGeneral(use: AlertSettingsUse): Boolean =
        releaseAdmission() && liveIdentity() == use.identity && use.fence.identity == use.identity &&
            currentAccessFence() == use.fence && uses.admits(use.lifetime) &&
            premium().confirmsPremiumFor(use.identity) && protectedAdmission()

    /**
     * [use] carrying the KRX use its own lifetime has now, or [use] unchanged when the switch is off (no KRX read), when [use]
     * already carries one, or when this snapshot gives none. Never a new general lifetime.
     */
    fun withAvailableKrx(use: AlertSettingsUse): AlertSettingsUse {
        if (!krxSwitch.enabled || use.krx != null) return use
        val authority = krxUses ?: return use
        val krx = authority.admitsWithKrx(use.lifetime).krxUse?.takeIf(authority::admitsKrx) ?: return use
        return AlertSettingsUse(use.identity, use.fence, use.lifetime, krx).takeIf(::admits) ?: use
    }
}
