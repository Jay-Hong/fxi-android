package com.jay.fxi.subscription

import android.util.Log
import com.jay.fxi.service.PushNotificationManager
import com.revenuecat.purchases.CustomerInfo
import com.revenuecat.purchases.Offerings
import com.revenuecat.purchases.Package
import com.revenuecat.purchases.PackageType
import com.revenuecat.purchases.Purchases
import com.revenuecat.purchases.PurchasesError
import com.revenuecat.purchases.PurchasesException
import com.revenuecat.purchases.interfaces.ReceiveOfferingsCallback
import com.revenuecat.purchases.models.Period
import com.jay.fxi.admission.DeletionGate
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import java.util.concurrent.atomic.AtomicLong
import com.jay.fxi.data.entitlements.PremiumAccessCoordinator
import com.jay.fxi.data.entitlements.confirmsPremiumFor
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** A purchase or restore captured at the user's tap: the gate permit, the signed-in uid and the session. */
internal class TransactionRequest(val uid: String, val caller: RevenueCatCaller)

/** What a submitted purchase or restore's result must be applied under (see [SubscriptionManager.applyTransaction]). */
internal class TransactionBinding(val caller: RevenueCatCaller, val revenueCat: RevenueCatBinding)

@Singleton
class SubscriptionManager internal constructor(
    /** The push manager's rehydrate, run in the session's permit and owner context. */
    private val rehydratePush: suspend () -> Unit,
    /** The access coordinator's local premium signal with its inherited admission and lifetime check. */
    private val localPremiumSignal: (kotlin.coroutines.CoroutineContext, (() -> Boolean)?) -> Unit,
    private val identity: RevenueCatIdentity,
    currentFence: () -> com.jay.fxi.data.auth.AuthIdentityFence?,
    private val ticket: () -> DeletionGate.Permit?,
    /** RC work scheduled by auth changes, the SDK listener and transaction callbacks; each is bound when scheduled. */
    private val revenueCatWork: CoroutineScope,
    private val log: (String, Throwable?) -> Unit
) {
    @Inject internal constructor(
        pushNotificationManager: PushNotificationManager,
        premiumAccessCoordinator: PremiumAccessCoordinator,
        identity: RevenueCatIdentity,
        authTokenProvider: com.jay.fxi.data.auth.AuthTokenProvider
    ) : this(
        rehydratePush = { pushNotificationManager.rehydratePushTokenIfNeeded() },
        localPremiumSignal = premiumAccessCoordinator::onLocalPremiumSignal,
        identity = identity,
        currentFence = authTokenProvider::currentIdentityFence,
        ticket = { DeletionGate.ticket() },
        revenueCatWork = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate),
        log = { message, error -> if (error != null) Log.e(TAG, message, error) else Log.d(TAG, message) }
    )

    /**
     * A local purchase or restore reported an **active** entitlement.
     *
     * Forwarded as a signal only — the server stays the authority. This does not touch
     * [isPremium]; RevenueCat's own listener remains its only writer.
     */
    /**
     * Whether the *server* has confirmed premium for [uid], right now.
     *
     * Owner-bound on purpose. Checking the state alone let one account's confirmed grant authorise
     * another account's token registration whenever an auth callback for the second arrived before
     * the first user's grant had been cleared.
     */
    fun onLocalPremiumSignal() {
        localPremiumSignal(kotlin.coroutines.EmptyCoroutineContext, null)
    }

    internal fun onLocalPremiumSignal(binding: TransactionBinding) {
        val stillCurrent = { identity.probeCurrent(binding.revenueCat, binding.caller) }
        val context = binding.caller.context
        val permit = context[DeletionGate.Permit]
        localPremiumSignal(if (permit == null) context else permit.withSendCheck(stillCurrent), stillCurrent)
    }

    // ── 기존 State ──

    private val _isPremium = MutableStateFlow(false)
    val isPremium: StateFlow<Boolean> = _isPremium.asStateFlow()

    private val _isLoadingInitial = MutableStateFlow(true)
    val isLoadingInitial: StateFlow<Boolean> = _isLoadingInitial.asStateFlow()

    /**
     * The signed-in session, its uid and the auth fence it began with; late callbacks of another session are ignored and
     * every RC call is bound to it (S10-6 §RC 2).
     */
    private val sessions = RevenueCatSessions(currentFence, ticket)

    // ── Offerings State (iOS SubscriptionManager 파리티) ──

    private val _offerings = MutableStateFlow<Offerings?>(null)
    val offerings: StateFlow<Offerings?> = _offerings.asStateFlow()

    private val _offeringsError = MutableStateFlow<String?>(null)
    val offeringsError: StateFlow<String?> = _offeringsError.asStateFlow()

    private val _isLoadingOfferings = MutableStateFlow(false)
    val isLoadingOfferings: StateFlow<Boolean> = _isLoadingOfferings.asStateFlow()

    private val _trialDurationText = MutableStateFlow<String?>(null)
    val trialDurationText: StateFlow<String?> = _trialDurationText.asStateFlow()

    /** sign-out 등으로 인한 stale 업데이트 방지용 generation */
    private val offeringsGeneration = AtomicLong(0)

    /**
     * loadOfferings() 중복 호출 합침용 in-flight 핸들.
     * - Compose에서 preload(Preview) + Paywall 진입이 겹쳐도 1회만 호출되도록 한다.
     */
    private val offeringsLock = Any()
    private var offeringsInFlight: CompletableDeferred<Unit>? = null

    // ── 패키지 헬퍼 ──

    val annualPackage: Package?
        get() = _offerings.value?.current?.availablePackages
            ?.firstOrNull { it.packageType == PackageType.ANNUAL }

    val monthlyPackage: Package?
        get() = _offerings.value?.current?.availablePackages
            ?.firstOrNull { it.packageType == PackageType.MONTHLY }

    init {
        if (isRevenueCatConfigured()) {
            // The listener cannot say which user or session its result belongs to: it is only a signal to re-query the
            // current session's own user (S10-6 design record §RC 1).
            identity.listen { requery() }
        } else {
            _isLoadingInitial.value = false
        }
    }

    private fun requery() {
        // While a deletion holds or locks the gate nothing is re-queried; the next Empty revision re-runs the login.
        val (uid, caller) = sessions.capture() ?: return
        revenueCatWork.launch {
            val result = identity.premiumOf(uid, caller) ?: return@launch
            identity.apply(result.binding, caller) { _isPremium.value = result.premium }
        }
    }

    /**
     * Starts [uid]'s session and RevenueCat login, bound to the gate permit, the uid and the session at this point
     * (contract amendment r3 §D). While a deletion holds or locks the gate nothing is scheduled; the auth screen re-runs
     * this at the next Empty revision.
     */
    fun startRevenueCatSession(uid: String) {
        if (!isRevenueCatConfigured()) return
        val permit = try {
            ticket()
        } catch (_: DeletionGate.Refused) {
            return
        }
        val session = beginAuthSession(uid)
        // The registration's first notice and a reopened gate may observe the same user at the same revision: one login.
        val caller = sessions.loginCaller(uid, permit) ?: return
        revenueCatWork.launch {
            val result = try {
                identity.logIn(uid, caller)
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (e: Exception) {
                log("RevenueCat login failed", e)
                null
            }
            onAuthCompleted(result, session, caller)
        }
    }

    /**
     * RevenueCat's logout for the sign-out just observed: bound to the gate permit and to that signed-out session, so a
     * sign-in that follows it is never logged out. Call it after [onAuthSignedOut].
     */
    fun endRevenueCatSession() {
        if (!isRevenueCatConfigured()) return
        val caller = sessions.signedOutCaller() ?: return
        revenueCatWork.launch {
            try {
                if (!identity.logOut(caller)) log("RevenueCat logout refused or failed", null)
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (e: Exception) {
                log("RevenueCat logout failed", e)
            }
        }
    }

    /**
     * 인증 완료 후 구독 상태를 확정한다.
     * @param loggedIn RevenueCat logIn이 이 세션의 uid에 대해 보고한 결과. null이면 RC의 실제 사용자가 이 세션의
     *   uid일 때만 [caller]로 재조회한다.
     * @param session beginAuthSession()으로 받은 세션 토큰. 현재 세션이 아니면 no-op.
     * @param caller 이 세션의 RC 작업이 결속된 허가. 결과는 그 허가와 RC 결속이 모두 현재일 때만 반영한다.
     */
    internal suspend fun onAuthCompleted(
        loggedIn: RevenueCatResult? = null,
        session: Long? = null,
        caller: RevenueCatCaller? = null
    ) {
        if (!isRevenueCatConfigured()) {
            _isLoadingInitial.value = false
            return
        }

        val expectedSession = session
        if (expectedSession != null && expectedSession != sessions.current) {
            log("Ignore stale onAuthCompleted(session=$expectedSession, current=${sessions.current})", null)
            return
        }
        if (!sessions.isActive) {
            log("Ignore onAuthCompleted while signed out", null)
            return
        }

        try {
            val uid = sessions.currentUid ?: return
            val bound = caller ?: return
            val result = loggedIn ?: identity.premiumOf(uid, bound) ?: return

            // onAuthCompleted 도중 sign-out / 다른 계정 로그인 / 삭제 hold 등이 발생하면 결과를 버린다.
            if (!identity.apply(result.binding, bound) { _isPremium.value = result.premium }) return

            // The local flag is a *prompt* to try, never the authority. I7 makes RevenueCat a
            // purchase signal; the plan puts FCM registration at zero while access is unconfirmed
            // or refused. Whether a registration is allowed is decided against the identity that is
            // actually captured, inside the push manager — deciding it here for a uid this class
            // happens to be holding is what let one account's grant authorise another's device.
            // The session's own permit and owner travel with it: the registration's own check refuses it when either
            // is no longer current (S10-6 §RC 2).
            if (result.premium) withContext(bound.context) { rehydratePush() }
        } catch (e: Exception) {
            log("Failed to load subscription", e)
        } finally {
            caller?.admit { _isLoadingInitial.value = false }
        }
    }

    /**
     * RevenueCat logIn()을 호출하기 전에 세션을 시작한다.
     * - 이 세션 토큰을 logIn 콜백에서 onAuthCompleted로 전달해야 late callback race를 막을 수 있다.
     */
    fun beginAuthSession(uid: String): Long {
        if (!isRevenueCatConfigured()) return 0L

        val begun = sessions.begin(uid)
        if (!begun.fresh) return begun.session
        val session = begun.session

        // 계정 전환/재로그인 시 이전 상태가 잠깐 남지 않도록 로딩 상태로 전환
        _isPremium.value = false
        _isLoadingInitial.value = true

        return session
    }

    fun onAuthSignedOut() {
        sessions.signOut() // in-flight 콜백 무효화
        _isPremium.value = false
        _isLoadingInitial.value = true

        // offerings 관련 상태 초기화
        offeringsGeneration.incrementAndGet()
        _offerings.value = null
        _offeringsError.value = null
        _isLoadingOfferings.value = false
        _trialDurationText.value = null
    }

    // ── Offerings 로드 (iOS loadOfferings() 파리티) ──

    /**
     * offerings를 로드한다. 이미 로딩 중이면 진행 중인 요청의 완료를 대기한다.
     * - 중복 호출 합침 (iOS의 offeringsTask 공유 패턴과 동일)
     * - PaywallScreen 이 표시 직전에 사용
     */
    suspend fun loadOfferings(force: Boolean = false) {
        if (!isRevenueCatConfigured()) {
            _offeringsError.value = "구독 기능이 비활성화되어 있습니다."
            return
        }

        // 이미 offerings가 있으면, 기본은 no-op (Paywall/Preview 진입마다 로딩 화면 깜빡임 방지)
        if (!force && _offerings.value != null) {
            return
        }

        while (true) {
            // 1) 이미 진행 중이면 완료까지 await 후, 필요 시 재시도
            val existing: CompletableDeferred<Unit>? = synchronized(offeringsLock) { offeringsInFlight }
            if (existing != null) {
                existing.await()

                // await 이후 상태가 채워졌으면 종료
                if (_offerings.value != null) return
                // force=false면 에러도 상태로 인정(화면에서 에러 UI 표시)
                if (!force && _offeringsError.value != null) return
                // force=true면 에러 상태에서도 재시도 가능
                continue
            }

            // 2) 리더 선점
            val inFlight = CompletableDeferred<Unit>()
            val isLeader = synchronized(offeringsLock) {
                if (offeringsInFlight == null) {
                    offeringsInFlight = inFlight
                    true
                } else {
                    false
                }
            }
            if (!isLeader) continue

            val currentGen = offeringsGeneration.get()

            _isLoadingOfferings.value = true
            _offeringsError.value = null

            try {
                val loadedOfferings = getOfferingsSuspend()

                // sign-out 등으로 generation이 바뀌면 결과를 반영하지 않는다.
                if (offeringsGeneration.get() != currentGen) return

                _offerings.value = loadedOfferings
                _offeringsError.value = null

                // 무료 체험 기간 텍스트 업데이트 (보수적: freePhase 존재 여부만 확인)
                val annual = loadedOfferings.current?.availablePackages
                    ?.firstOrNull { it.packageType == PackageType.ANNUAL }
                val freePhase = annual?.product?.defaultOption?.freePhase
                _trialDurationText.value = freePhase?.billingPeriod?.let { formatTrialPeriod(it) }
            } catch (e: Exception) {
                // sign-out 등으로 generation이 바뀌면 에러도 반영하지 않는다.
                if (offeringsGeneration.get() == currentGen) {
                    _offeringsError.value = e.message ?: "구독 정보를 불러올 수 없습니다."
                    log("Offerings 로드 실패", e)
                }
            } finally {
                if (offeringsGeneration.get() == currentGen) {
                    _isLoadingOfferings.value = false
                }
                synchronized(offeringsLock) {
                    if (offeringsInFlight === inFlight) {
                        offeringsInFlight = null
                    }
                }
                inFlight.complete(Unit)
            }
            return
        }
    }

    // ── Debug: Google Play ↔ RevenueCat 강제 동기화 (디버깅/테스트용) ──

    /** Google Play 상태를 RevenueCat에 강제 동기화 (submitted and applied like a transaction) */
    suspend fun forceSyncPurchases() {
        val request = transactionRequest() ?: return
        try {
            forceSyncSubmitted(request)
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (e: Exception) {
            log("Force sync failed", e)
        }
    }

    private suspend fun forceSyncSubmitted(request: TransactionRequest) {
        val synced = CompletableDeferred<CustomerInfo?>()
        val binding = submitTransaction(request) { binding ->
            Purchases.sharedInstance.syncPurchases(
                object : com.revenuecat.purchases.interfaces.SyncPurchasesCallback {
                    override fun onSuccess(customerInfo: CustomerInfo) { synced.complete(customerInfo) }
                    override fun onError(error: PurchasesError) {
                        log("Force sync failed: $error", null)
                        synced.complete(null)
                    }
                }
            )
            binding
        } ?: return
        val info = synced.await() ?: return
        identity.apply(binding.revenueCat, binding.caller) {
            _isPremium.value = info.entitlements[ENTITLEMENT_PREMIUM]?.isActive == true
            log("Force sync result: isPremium=${_isPremium.value}", null)
        }
    }

    // ── Helpers ──

    fun isRevenueCatConfigured(): Boolean = identity.enabled

    /**
     * A purchase or restore captured at the user's tap, before any wait (S10-6 design record §RC 2, 6): the gate
     * permit, the signed-in uid and its session. Null refuses it: no session, or a deletion holds or locks the gate.
     */
    internal fun transactionRequest(): TransactionRequest? {
        if (!isRevenueCatConfigured()) return null
        val (uid, caller) = sessions.capture() ?: return null
        return TransactionRequest(uid, caller)
    }

    /**
     * Starts [start] once, under the RC mutex and the gate permit, while RC's actual user is the request's uid and its
     * session is current; it receives the binding its result must be applied under. Null, with nothing started, otherwise.
     */
    internal suspend fun <T> submitTransaction(request: TransactionRequest, start: (TransactionBinding) -> T): T? =
        identity.submit(request.uid, request.caller) { revenueCat -> start(TransactionBinding(request.caller, revenueCat)) }

    /**
     * Applies a submitted transaction's result: [effect] runs only while its binding is current (no RC transition, the
     * same RC user and session, the same gate revision); otherwise only [onDiscarded] runs, to end the screen's progress.
     */
    internal fun applyTransaction(binding: TransactionBinding, onDiscarded: () -> Unit, effect: () -> Unit) {
        revenueCatWork.launch {
            if (!identity.apply(binding.revenueCat, binding.caller, effect)) onDiscarded()
        }
    }

    /** freePhase Period → "N일" / "N개월" 등 텍스트 변환 */
    private fun formatTrialPeriod(period: Period): String? {
        val value = period.value
        if (value <= 0) return null
        return when (period.unit) {
            Period.Unit.DAY -> "${value}일"
            Period.Unit.WEEK -> "${value * 7}일"
            Period.Unit.MONTH -> "${value}개월"
            Period.Unit.YEAR -> "${value}년"
            else -> null
        }
    }

    private suspend fun getOfferingsSuspend(): Offerings =
        suspendCancellableCoroutine { cont ->
            Purchases.sharedInstance.getOfferings(
                object : ReceiveOfferingsCallback {
                    override fun onReceived(offerings: Offerings) {
                        cont.resume(offerings)
                    }

                    override fun onError(error: PurchasesError) {
                        cont.resumeWithException(PurchasesException(error))
                    }
                }
            )
        }

    companion object {
        private const val TAG = "SubscriptionManager"
        internal const val ENTITLEMENT_PREMIUM = "premium"
    }
}
