package com.jay.fxi.subscription

import android.content.Context
import com.jay.fxi.BuildConfig
import com.jay.fxi.admission.DeletionGate
import com.jay.fxi.data.auth.AuthIdentityFence
import com.jay.fxi.data.entitlements.ObligationState
import com.revenuecat.purchases.CustomerInfo
import com.revenuecat.purchases.LogLevel
import com.revenuecat.purchases.Purchases
import com.revenuecat.purchases.PurchasesConfiguration
import com.revenuecat.purchases.PurchasesError
import com.revenuecat.purchases.interfaces.LogInCallback
import com.revenuecat.purchases.interfaces.ReceiveCustomerInfoCallback
import com.revenuecat.purchases.interfaces.UpdatedCustomerInfoListener
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.coroutines.resume
import kotlin.coroutines.suspendCoroutine
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** RevenueCat's identity calls behind one boundary the JVM tests replace. Each start returns once the call is started. */
internal interface RevenueCatPort {
    /** Whether this build has a RevenueCat key at all; nothing is configured by asking. */
    fun enabled(): Boolean

    /** Installs the SDK's customer-info listener as a bare signal (it says nothing of whose result it is). */
    fun listen(onSignal: () -> Unit)

    /** Configures the SDK once when a key exists; false when this build has no key. Callable while the app is locked. */
    fun ensureConfigured(): Boolean

    /** RC's actual current user; call only after [ensureConfigured] returned true. */
    fun appUserId(): String

    fun isAnonymous(): Boolean

    /** Starts RC's login of [uid]; [done] receives its premium, or null when it failed. */
    fun logIn(uid: String, done: (Boolean?) -> Unit)

    /** Starts RC's logout; [done] receives whether RC reported it. */
    fun logOut(done: (Boolean) -> Unit)

    /** Starts a query of RC's current user; [done] receives its premium, or null when it failed. */
    fun premium(done: (Boolean?) -> Unit)
}

/** The RC user a result or transaction belongs to, and the identity transitions it had seen. */
internal class RevenueCatBinding(val uid: String, val epoch: Long)

/** A premium value RC reported, with the user and transition count it was reported for. */
internal class RevenueCatResult(val premium: Boolean, val binding: RevenueCatBinding)

/**
 * What a general RC call is bound to (contract amendment r3 §D): the deletion gate permit captured where the call was
 * scheduled, the auth owner it was scheduled for, and the caller's own test that its auth and session are still those.
 */
internal class RevenueCatCaller(
    private val permit: DeletionGate.Permit?,
    private val owner: AuthIdentityFence?,
    private val current: () -> Boolean
) {
    /** The permit bound to its owner, as the coroutine context the downstream gates read (push registration). */
    val context: CoroutineContext
        get() = permit?.let { bound -> owner?.let(bound::forOwner) ?: bound } ?: EmptyCoroutineContext

    /** Runs [action] under the gate's monitor while the permit and the caller are both current; null otherwise. */
    fun <T> admit(action: () -> T): T? {
        val bound = permit ?: return if (DeletionGate.admitted(null) && current()) action() else null
        return bound.gate.use(bound) { if (current()) action() else null }
    }

    companion object {
        /** Captured where the call is scheduled; null while the deletion gate refuses general effects. */
        fun capture(
            owner: AuthIdentityFence?,
            ticket: () -> DeletionGate.Permit? = { DeletionGate.ticket() },
            current: () -> Boolean
        ): RevenueCatCaller? = try {
            RevenueCatCaller(ticket(), owner, current)
        } catch (_: DeletionGate.Refused) {
            null
        }
    }
}

/**
 * The single owner of RevenueCat's identity (S10-6 design record r1 §RC, contract amendment r3 §D).
 *
 * The app's logIn and logOut, a re-query, a transaction's submission and the application of its result, and the
 * deletion finalizer's check and logout all run under one mutex. The mutex is kept until the SDK reports, even when the
 * caller is cancelled. A general call starts its SDK call only inside its caller's gate permit, so no call starts after a
 * deletion hold or for another auth or session; its result carries the RC user and transition count it was reported for,
 * and is applied only under the same mutex and permit while both are still current. A transition bumps the count
 * before its SDK call, so a binding taken earlier never passes again.
 */
@Singleton
internal class RevenueCatIdentity(private val port: RevenueCatPort) {
    @Inject constructor(@ApplicationContext context: Context) : this(SdkRevenueCatPort(context))

    private class Started<T>(val value: T)

    private val mutex = Mutex()
    // Transitions write under the mutex. A deferred probe may read without entering it.
    @Volatile private var epoch = 0L

    private suspend fun <T> owned(block: suspend () -> T): T = mutex.withLock { withContext(NonCancellable) { block() } }

    /** Starts [call] inside [caller]'s permit (bumping the transition count first when [transition]); null if refused. */
    private suspend fun <T> started(caller: RevenueCatCaller, transition: Boolean, call: ((T) -> Unit) -> Unit): Started<T>? =
        suspendCoroutine { continuation ->
            val began = caller.admit {
                if (transition) epoch++
                call { continuation.resume(Started(it)) }
                true
            }
            if (began == null) continuation.resume(null)
        }

    /** Whether this build has a RevenueCat key; the subscription features are off without one. */
    val enabled: Boolean get() = port.enabled()

    /** The SDK listener, as a re-query signal only (S10-6 design record §RC 1). */
    fun listen(onSignal: () -> Unit) = port.listen(onSignal)

    private fun boundTo(binding: RevenueCatBinding) =
        epoch == binding.epoch && port.ensureConfigured() && port.appUserId() == binding.uid

    /** Checks a deferred probe using the SDK identity already configured at transaction submission. */
    fun probeCurrent(binding: RevenueCatBinding, caller: RevenueCatCaller): Boolean = caller.admit {
        epoch == binding.epoch && port.appUserId() == binding.uid && epoch == binding.epoch
    } == true

    /** RC's login of [uid] for [caller]; its premium bound to [uid], or null when refused, without a key, or failed. */
    suspend fun logIn(uid: String, caller: RevenueCatCaller): RevenueCatResult? = owned {
        if (!port.ensureConfigured()) return@owned null
        val premium = started<Boolean?>(caller, transition = true) { done -> port.logIn(uid, done) }?.value
        if (premium == null || port.appUserId() != uid) null else RevenueCatResult(premium, RevenueCatBinding(uid, epoch))
    }

    /** RC's logout for [caller]; true when RC has no key, is anonymous, or reported it. False when refused or failed. */
    suspend fun logOut(caller: RevenueCatCaller): Boolean = owned {
        if (!port.ensureConfigured() || port.isAnonymous()) return@owned true
        started<Boolean>(caller, transition = true) { done -> port.logOut(done) }?.value ?: false
    }

    /** RC's logout only while RC's actual user is [uid]; true when nothing of [uid] remains logged in. */
    suspend fun logOutIfOwner(uid: String, caller: RevenueCatCaller): Boolean = owned {
        if (!port.ensureConfigured() || port.appUserId() != uid) return@owned true
        started<Boolean>(caller, transition = true) { done -> port.logOut(done) }?.value == true && port.appUserId() != uid
    }

    /** RC's premium for [uid], queried only while RC's actual user is [uid] and [caller] is current; null otherwise. */
    suspend fun premiumOf(uid: String, caller: RevenueCatCaller): RevenueCatResult? = owned {
        if (!port.ensureConfigured() || port.appUserId() != uid) return@owned null
        val binding = RevenueCatBinding(uid, epoch)
        val premium = started<Boolean?>(caller, transition = false) { done -> port.premium(done) }?.value
        premium?.let { RevenueCatResult(it, binding) }
    }

    /**
     * Starts a purchase or restore for RC's actual user [uid] inside [caller]'s permit, handing [start] the binding its
     * result must be applied under. Null, with nothing started, when RC is someone else or [caller] is refused.
     */
    suspend fun <T> submit(uid: String, caller: RevenueCatCaller, start: (RevenueCatBinding) -> T): T? = owned {
        if (!port.ensureConfigured() || port.appUserId() != uid) return@owned null
        val binding = RevenueCatBinding(uid, epoch)
        caller.admit { start(binding) }
    }

    /** Runs [effect] while [binding] and [caller] are both current; false, with nothing run, otherwise. */
    suspend fun apply(binding: RevenueCatBinding, caller: RevenueCatCaller, effect: () -> Unit): Boolean = owned {
        if (!boundTo(binding)) return@owned false
        caller.admit { effect(); true } ?: false
    }

    /**
     * The deletion finalizer's RC obligation for [owner] (contract r2 §4): RC is logged out of [owner], or RC's user was
     * observed to be someone else. Under the mutex no login of [owner] is in flight, so another user is a proof of absence.
     * A build without a key never had an RC identity. This is the deletion's own step: no gate permit is involved.
     */
    suspend fun retireOwner(owner: String): ObligationState = owned {
        when {
            !port.ensureConfigured() -> ObligationState.ABSENT
            port.appUserId() != owner -> ObligationState.ABSENT
            else -> {
                epoch++
                suspendCoroutine<Boolean> { continuation -> port.logOut { continuation.resume(it) } }
                if (port.appUserId() != owner) ObligationState.DONE else ObligationState.FAILED
            }
        }
    }
}

/** The SDK behind [RevenueCatPort]. The key comes from the build; configuration happens once, from either caller. */
internal class SdkRevenueCatPort(private val context: Context) : RevenueCatPort {
    override fun enabled(): Boolean = BuildConfig.REVENUECAT_API_KEY.isNotBlank()

    override fun listen(onSignal: () -> Unit) {
        if (configure(context)) Purchases.sharedInstance.updatedCustomerInfoListener = UpdatedCustomerInfoListener { onSignal() }
    }

    override fun ensureConfigured(): Boolean = configure(context)

    override fun appUserId(): String = Purchases.sharedInstance.appUserID

    override fun isAnonymous(): Boolean = Purchases.sharedInstance.isAnonymous

    override fun logIn(uid: String, done: (Boolean?) -> Unit) {
        Purchases.sharedInstance.logIn(uid, object : LogInCallback {
            override fun onReceived(customerInfo: CustomerInfo, created: Boolean) = done(premium(customerInfo))
            override fun onError(error: PurchasesError) = done(null)
        })
    }

    override fun logOut(done: (Boolean) -> Unit) {
        Purchases.sharedInstance.logOut(object : ReceiveCustomerInfoCallback {
            override fun onReceived(customerInfo: CustomerInfo) = done(true)
            override fun onError(error: PurchasesError) = done(false)
        })
    }

    override fun premium(done: (Boolean?) -> Unit) {
        Purchases.sharedInstance.getCustomerInfo(object : ReceiveCustomerInfoCallback {
            override fun onReceived(customerInfo: CustomerInfo) = done(premium(customerInfo))
            override fun onError(error: PurchasesError) = done(null)
        })
    }

    companion object {
        fun premium(info: CustomerInfo): Boolean =
            info.entitlements[SubscriptionManager.ENTITLEMENT_PREMIUM]?.isActive == true

        /** The app's only RevenueCat configuration: from service start, or from the deletion finalizer while locked. */
        @Synchronized
        fun configure(context: Context): Boolean {
            val key = BuildConfig.REVENUECAT_API_KEY
            if (key.isBlank()) return false
            if (!Purchases.isConfigured) {
                if (BuildConfig.DEBUG) Purchases.logLevel = LogLevel.DEBUG
                Purchases.configure(PurchasesConfiguration.Builder(context.applicationContext, key).build())
            }
            return true
        }
    }
}
