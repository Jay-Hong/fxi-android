package com.jay.fxi.ui.free

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import com.jay.fxi.data.auth.AuthFenceStream
import com.jay.fxi.data.auth.AuthIdentityFence
import com.jay.fxi.data.auth.AuthTokenProvider
import com.jay.fxi.domain.model.UserInfo
import com.jay.fxi.subscription.SubscriptionManager
import com.jay.fxi.ui.auth.AuthViewModel
import com.jay.fxi.ui.settings.SettingsDeletion
import com.jay.fxi.ui.settings.SettingsScreen
import com.jay.fxi.ui.theme.Background
import com.jay.fxi.ui.theme.PrimaryText
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * S10-7: what the free settings read, resolved only when the settings button is pressed. The free route is in the cold-start
 * window, so nothing here is resolved while it first composes.
 */
@EntryPoint
@InstallIn(SingletonComponent::class)
internal interface FreeSettingsEntryPoint {
    fun authTokenProvider(): AuthTokenProvider
    fun fenceFeed(): FreeSettingsFenceFeed
}

/** P-1: the process's one subscription manager, for the floating subscribe bar's trial wording. */
@EntryPoint
@InstallIn(SingletonComponent::class)
internal interface FreeSubscribeEntryPoint {
    fun subscriptionManager(): SubscriptionManager
}

/** S10-7: a fence the stream delivered; [FreeSettingsFenceFeed.fences] starts with none, which is not a sign-out. */
internal class DeliveredFence(val fence: AuthIdentityFence?)

/**
 * S10-7 (Sol pre r1 Q3): the fence stream, for the free settings, connected once per process on first use. The stream cannot be
 * unsubscribed, so the settings never subscribe themselves: while open they collect this. It carries uid, generation and
 * sign-out changes alike (the user observation does not announce a generation-only change). Its listener only stores the value.
 */
@Singleton
internal class FreeSettingsFenceFeed @Inject constructor(private val stream: AuthFenceStream) {
    private val connected = AtomicBoolean(false)
    private val state = MutableStateFlow<DeliveredFence?>(null)

    val fences: StateFlow<DeliveredFence?>
        get() {
            if (connected.compareAndSet(false, true)) stream.observe { state.value = DeliveredFence(it) }
            return state.asStateFlow()
        }
}

/** S10-7: one opening of the free settings, for the owner it was opened for. */
internal class FreeSettingsSession(val owner: AuthIdentityFence)

/** S10-7: the owner the free settings may open for right now, or null. */
internal fun freeSettingsOwner(
    isActive: Boolean,
    routeUid: String,
    userInfo: UserInfo?,
    current: AuthIdentityFence?
): AuthIdentityFence? = current?.takeIf { isActive && it.uid == routeUid && userInfo?.uid == routeUid }

/**
 * S10-7 (design record `s10_7_design.agreed.record.r1.md` §3): the free settings' owner boundary, outside Compose.
 *
 * At most one [session] is open, bound to the owner the settings were opened for. A confirmation from a session takes effect
 * only through [admit]: that session must still be the open one, the route active and its owner the current one at that moment;
 * otherwise the session is closed and nothing happens. An observed identity change, the route going inactive (the paywall) or
 * a different owner closes the session for good, so returning never reopens it.
 */
internal class FreeSettingsOwnerGate(private val currentFence: () -> AuthIdentityFence?) {
    var session: FreeSettingsSession? by mutableStateOf(null)
        private set

    /** Opens a session for the current owner; false (and nothing opened) unless [freeSettingsOwner] gives one. */
    fun open(isActive: Boolean, routeUid: String, userInfo: UserInfo?): Boolean {
        if (session != null) return false
        val owner = freeSettingsOwner(isActive, routeUid, userInfo, currentFence()) ?: return false
        session = FreeSettingsSession(owner)
        return true
    }

    /** Closes [opened] if it is still the open session. */
    fun close(opened: FreeSettingsSession? = session) {
        if (opened != null && session === opened) session = null
    }

    /** Whether a confirmation from [opened] may take effect now; closes [opened] when it may not. */
    fun admit(opened: FreeSettingsSession, isActive: Boolean): Boolean {
        val admitted = session === opened && isActive && currentFence() == opened.owner
        if (!admitted) close(opened)
        return admitted
    }

    /** A fence the stream delivered while [opened] was open: anything but its owner closes it. */
    fun onFence(opened: FreeSettingsSession, delivered: DeliveredFence?) {
        if (delivered != null && session === opened && delivered.fence != opened.owner) close(opened)
    }

    /** The route's activity: going inactive (the paywall) closes the session, and becoming active again opens nothing. */
    fun onActive(isActive: Boolean) {
        if (!isActive) close()
    }

    /** [delegate], with the session closed before it runs: what the route hands any paywall through. */
    fun closingBefore(delegate: () -> Unit): () -> Unit = {
        close()
        delegate()
    }
}

/**
 * Root retains ownership of auth/access and overlays; no premium services are resolved here.
 *
 * S10-7: the route also hosts the free settings, opened from the header's settings button (`FreeSnapshotTags.SETTINGS`).
 * Sign-out and the deletion's second confirmation go through [FreeSettingsOwnerGate.admit] and then carry the opened owner on:
 * [AuthViewModel.signOut] with that owner, and [SettingsDeletion.Coordinated] for it. [onSignOut] is no longer called here: the
 * header has no sign-out, and an owner-bound sign-out needs the owner, which Root's callback cannot carry. Root (a protected
 * path) still passes it, so the parameter stays.
 */
@Composable
fun FreeSnapshotRoute(
    uid: String,
    @Suppress("UNUSED_PARAMETER") onSignOut: () -> Unit,
    onSubscribe: () -> Unit,
    userInfo: UserInfo? = null,
    isActive: Boolean = true,
    modifier: Modifier = Modifier,
    settingsContent: @Composable (
        userInfo: UserInfo?, onSignOut: () -> Unit, onDismiss: () -> Unit, deletion: SettingsDeletion
    ) -> Unit = { u, s, d, del ->
        SettingsScreen(
            userInfo = u, onSignOut = s, showRatingOption = false, onDismiss = d,
            showNotificationRow = false, deletion = del
        )
    }
) {
    require(uid.isNotBlank())
    val viewModel: FreeSnapshotViewModel = hiltViewModel()
    // Plain `collectAsState`, deliberately. The lifecycle-aware collector stops while the process
    // is stopped, which leaves this value behind whatever the view model did in the meantime — and
    // the resume is exactly when the activation below is recomputed. The upstream is a
    // `MutableStateFlow` in the same process, so collecting it while stopped costs nothing.
    val state by viewModel.uiState.collectAsState()
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val shown = state.forOwner(uid)

    LaunchedEffect(viewModel, uid) { viewModel.bind(uid) }

    // The one activation owner for the whole surface. Everything that can change what should be
    // running — the settled tab, the period, the paywall, the process going to the background —
    // arrives here and nowhere else, so no two callers can disagree about what is active.
    // `dataKey` is null on 뉴스 and until the stored selection lands, and both mean "run nothing".
    //
    // Foreground is read as Compose state rather than from a lifecycle callback, which makes this
    // single effect the only writer. A callback cannot be that writer: it fires on resume and reads
    // whatever the composition last held, so a selection that changed while stopped would have it
    // reactivating the tab from before the pause.
    val coordinator = viewModel.activityCoordinator
    val lifecycleState by lifecycle.currentStateAsState()
    val foreground = lifecycleState.isAtLeast(Lifecycle.State.STARTED)
    LaunchedEffect(coordinator, uid, shown.dataKey, isActive, foreground) {
        coordinator.update(
            uid = uid,
            tab = shown.dataKey?.tab,
            period = shown.dataKey?.period ?: FreeSnapshotUiState.DEFAULT_PERIOD,
            isForeground = foreground,
            isActive = isActive
        )
    }
    DisposableEffect(coordinator, uid) { onDispose { coordinator.dispose() } }

    // S10-7: the free settings. Keyed on the route's owner, so another uid starts with nothing open. The entry point is
    // resolved lazily, at the first press of the settings button.
    val appContext = LocalContext.current.applicationContext
    val entry = remember(appContext) {
        lazy { EntryPointAccessors.fromApplication(appContext, FreeSettingsEntryPoint::class.java) }
    }
    val gate = remember(uid) { FreeSettingsOwnerGate { entry.value.authTokenProvider().currentIdentityFence() } }
    // P-1: the floating subscribe bar names the trial when Play offers one. The annual package's free phase is already filtered
    // by this Play account's eligibility, so null — none offered, or the offerings not loaded yet — reads 프리미엄 구독하기.
    // Loading is a no-op once offerings are held; a sign-out clears them, so it is keyed on the uid.
    val subscriptions = remember(appContext) {
        EntryPointAccessors.fromApplication(appContext, FreeSubscribeEntryPoint::class.java).subscriptionManager()
    }
    val trialDuration by subscriptions.trialDurationText.collectAsState()
    LaunchedEffect(subscriptions, uid) { subscriptions.loadOfferings() }
    val activeNow by rememberUpdatedState(isActive)
    val userInfoNow by rememberUpdatedState(userInfo)
    val ownUserInfo = userInfo?.takeIf { it.uid == uid }
    // The paywall (inactive) or a profile for another uid ends the opening for good, so coming back never reopens it.
    LaunchedEffect(gate, isActive, ownUserInfo == null) { gate.onActive(isActive && ownUserInfo != null) }
    // A replaced gate (another uid) or a route leaving the composition closes what it had open, so a confirmation kept from it
    // finds nothing to admit.
    DisposableEffect(gate) { onDispose { gate.close() } }

    Box(modifier) {
        FreeSnapshotScreen(
            state = shown,
            userInfo = ownUserInfo,
            onSelectTab = viewModel::selectTab,
            onSelectPeriod = viewModel::selectPeriod,
            onToggleSeries = viewModel::toggleSeries,
            onApplyRowPreference = viewModel::applyRowPreference,
            onOpenSettings = { gate.open(activeNow, uid, userInfoNow) },
            // Settings are closed before any paywall is handed over.
            onSubscribe = gate.closingBefore(onSubscribe),
            trialDuration = trialDuration,
            onResetRowPreference = { list, defaults, order, hidden ->
                viewModel.applyRowPreference(list, defaults, order, hidden, reset = true)
            }
        )
        val opened = gate.session
        if (opened != null && isActive && ownUserInfo != null) {
            key(opened) {
                // Root's own instance: the same ViewModelStoreOwner and the default key.
                val authViewModel: AuthViewModel = hiltViewModel()
                // Observed only while open: uid, generation and sign-out, from the process's one connection to the stream.
                LaunchedEffect(opened) { entry.value.fenceFeed().fences.collect { gate.onFence(opened, it) } }
                BackHandler { gate.close(opened) }
                Surface(Modifier.fillMaxSize(), color = Background, contentColor = PrimaryText) {
                    settingsContent(
                        ownUserInfo,
                        { if (gate.admit(opened, activeNow)) authViewModel.signOut(opened.owner) },
                        { gate.close(opened) },
                        SettingsDeletion.Coordinated(
                            owner = opened.owner,
                            stillValid = { gate.admit(opened, activeNow) },
                            onInvalid = { gate.close(opened) }
                        )
                    )
                }
            }
        }
    }
}
