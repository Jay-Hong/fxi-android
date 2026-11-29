package com.jay.fxi.ui.screen

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.jay.fxi.BuildConfig
import com.jay.fxi.R
import com.jay.fxi.FXiApplication
import com.jay.fxi.admission.DeletionGate
import androidx.compose.material3.TextButton
import androidx.compose.runtime.SideEffect
import com.jay.fxi.admission.ReleaseAdmission
import com.jay.fxi.data.auth.AuthIdentityFence
import com.jay.fxi.data.entitlements.PremiumAccessState
import com.jay.fxi.data.remote.TopicRuntimeOwner
import com.jay.fxi.domain.model.AuthState
import com.jay.fxi.ui.free.FreeSnapshotRoute
import com.jay.fxi.service.AlertEvent
import com.jay.fxi.service.AlertTapEntry
import com.jay.fxi.service.AlertEventBus
import com.jay.fxi.subscription.SubscriptionManager
import com.jay.fxi.ui.auth.AuthViewModel
import com.jay.fxi.ui.auth.LoginScreen
import com.jay.fxi.ui.premium.view.PremiumTopicRoute
import com.jay.fxi.ui.subscription.PaywallScreen
import com.jay.fxi.ui.theme.Background
import com.jay.fxi.ui.theme.Primary
import com.jay.fxi.ui.theme.PrimaryText
import com.jay.fxi.ui.theme.SecondaryText
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import javax.inject.Provider
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent

@EntryPoint
@InstallIn(SingletonComponent::class)
internal interface PremiumTopicOwnerEntryPoint {
    fun topicRuntimeOwner(): TopicRuntimeOwner
}

@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun RootScreen(
    subscriptionManagerProvider: Provider<SubscriptionManager>,
    pendingAlertEvent: StateFlow<AlertEvent?>? = null,
    onPendingAlertEventConsumed: () -> Unit = {},
    alertEventBusProvider: Provider<AlertEventBus>,
    onNormalRootSelected: (Long) -> Unit = {},
    slotIsCurrent: () -> Boolean = { true },
    onLockedRootSelected: () -> Unit = {},
) {
    if (!ReleaseAdmission.isOpen) {
        ReleaseUnavailableScreen()
        return
    }

    val app = LocalContext.current.applicationContext as FXiApplication
    val deletion by app.deletionGate.state.collectAsState()
    if (deletion.destination != DeletionGate.Destination.Reading && !deletion.destination.permitsRoot()) {
        SideEffect(onLockedRootSelected)
    }
    when (deletion.destination) {
        DeletionGate.Destination.Reading -> return SplashScreen()
        DeletionGate.Destination.Active, DeletionGate.Destination.Held -> {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { Text("계정 삭제 대기 중") }
            return
        }
        DeletionGate.Destination.Recovery -> {
            Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally) {
                Text("삭제 상태를 확인할 수 없습니다")
                TextButton(onClick = app::readDeletionState) { Text("다시 읽기") }
                var supportShown by rememberSaveable { mutableStateOf(false) }
                TextButton(onClick = { supportShown = !supportShown }) { Text("지원 안내") }
                if (supportShown) Text("앱 데이터를 유지한 채 fxi.app.kr@gmail.com으로 문의해 주세요.")
            }
            return
        }
        DeletionGate.Destination.Empty -> Unit
    }

    val armedBody = @Composable {
        ArmedRootScreen(
            slotIsCurrent = slotIsCurrent,
            onNormalRootSelected = {
                app.deletionGate.observe?.invoke("normal-root")
                onNormalRootSelected(deletion.revision)
            },
            subscriptionManager = subscriptionManagerProvider.get(),
            pendingAlertEvent = pendingAlertEvent,
            onPendingAlertEventConsumed = onPendingAlertEventConsumed,
            bus = alertEventBusProvider.get()
        )
    }
    val armed = @Composable {
        androidx.compose.runtime.key(deletion.revision) { armedBody() }
    }
    if (BuildConfig.SEMANTICS_RESOURCE_IDS) {
        // S5-4 slice 4b: the S5 fixture build type alone. Its benchmark selectors find test tags as resource ids.
        Box(Modifier.semantics { testTagsAsResourceId = true }) { armed() }
    } else {
        armed()
    }
}

private class RootTapDelivery(
    val bus: AlertEventBus,
    val slotIsCurrent: () -> Boolean,
    val permit: DeletionGate.Permit?
) {
    val pendingTapEnabled get() = bus.pendingTapEnabled
    fun forwardPendingTap(event: AlertEvent) = deliver { bus.forwardPendingTap(event) }
    fun emit(event: AlertEvent) = deliver { bus.emit(event) }
    private fun deliver(action: () -> Boolean): Boolean {
        val bound = permit ?: return false
        return bound.gate.use(bound) { slotIsCurrent() && action() } == true
    }
}

@Composable
private fun ArmedRootScreen(
    subscriptionManager: SubscriptionManager,
    onNormalRootSelected: () -> Unit,
    slotIsCurrent: () -> Boolean,
    pendingAlertEvent: StateFlow<AlertEvent?>? = null,
    onPendingAlertEventConsumed: () -> Unit = {},
    bus: AlertEventBus? = null,
    authViewModel: AuthViewModel = hiltViewModel(),
    rootViewModel: RootViewModel = hiltViewModel()
) {
    val authState by authViewModel.authState.collectAsStateWithLifecycle()
    val ownedAccess by rootViewModel.access.collectAsStateWithLifecycle()

    // A grant is only this session's if it was decided for this session. While the two flows are
    // out of step the safe reading is "no grant", which sends us to the free surface rather than
    // opening the premium one on somebody else's entitlement.
    val signedInUid = (authState as? AuthState.SignedIn)?.user?.uid
    val accessForSession = rootViewModel.accessForSession(signedInUid, ownedAccess)

    var showPaywall by rememberSaveable { mutableStateOf(false) }

    // Cold-start alert intent, once Compose is ready.
    val observedEvent by pendingAlertEvent?.collectAsStateWithLifecycle() ?: remember { mutableStateOf(null) }
    val alertEventBus = bus?.let { RootTapDelivery(it, slotIsCurrent, DeletionGate.process?.capture()) }
    val pendingEvent = observedEvent.takeIf { slotIsCurrent() }
    LaunchedEffect(pendingEvent) {
        if (alertEventBus?.pendingTapEnabled == true) {
            val event = pendingEvent ?: return@LaunchedEffect
            AlertTapEntry.forwardRoot(
                event = event,
                hasCustody = { candidate -> alertEventBus.forwardPendingTap(candidate) },
                consumeSlot = { expected ->
                    if (AlertTapEntry.clearSlot(pendingAlertEvent?.value, expected) == null) {
                        onPendingAlertEventConsumed()
                    }
                }
            )
        } else {
        val event = pendingEvent ?: return@LaunchedEffect
        alertEventBus?.emit(event)
        onPendingAlertEventConsumed()
    }
    }

    LaunchedEffect(authState) {
        if (authState !is AuthState.SignedIn) showPaywall = false
    }

    // The paywall closes on a server-confirmed grant and on nothing else. It used to close itself
    // on RevenueCat's local flag, which meant a restored purchase the server had not confirmed
    // dismissed it instantly — the decision now lives here alone.
    LaunchedEffect(accessForSession) {
        if (accessForSession == PremiumAccessState.PremiumConfirmed) showPaywall = false
    }

    // Drawn under the D24 gate only: `RootScreen` returns before reaching this function when the build
    // is not admitted, so the released-off surface stays free of any clickable node.
    val recovery by rootViewModel.identityRecovery.collectAsStateWithLifecycle()
    val recheckScope = rememberCoroutineScope()

    IdentityRecoveryHost(
        notice = recoveryNoticeFor(recovery),
        onRecheck = { holdId -> recheckScope.launch { rootViewModel.requestRecheck(holdId) } }
    ) {
        // The whole Root decision, in one pure call. `isLoadingInitial` is gone with it: D23 sends
        // `Resolving` to the free surface rather than to a spinner, because a local purchase flag is
        // not an access answer and waiting on one is what let a stale grant open the premium surface.
        val destination = rootDestinationFor(authState, accessForSession)
        if (destination != RootDestination.Splash) SideEffect(onNormalRootSelected)
        when (destination) {
            RootDestination.Splash -> SplashScreen()

            // No preview. `ANDROID_V2_PLAN.md` removes the signed-out sample surface outright.
            RootDestination.Login -> LoginScreen()

            RootDestination.FreeSnapshot -> {
                val user = (authState as? AuthState.SignedIn)?.user
                if (user == null) {
                    SplashScreen()
                } else {
                    Box(modifier = Modifier.fillMaxSize()) {
                        FreeSnapshotRoute(
                            uid = user.uid,
                            onSignOut = { authViewModel.signOut() },
                            onSubscribe = { showPaywall = true },
                            userInfo = user,
                            isActive = !showPaywall
                        )
                        if (showPaywall) {
                            // Absorb taps behind the paywall so the surface underneath stays inert,
                            // while leaving the paywall's own scrolling and buttons alone.
                            val interactionSource = remember { MutableInteractionSource() }
                            Box(modifier = Modifier.fillMaxSize()) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .clickable(
                                            interactionSource = interactionSource,
                                            indication = null,
                                            onClick = {}
                                        )
                                )
                                PaywallScreen(
                                    subscriptionManager = subscriptionManager,
                                    onClose = { showPaywall = false }
                                )
                            }
                        }
                    }
                }
            }

            RootDestination.Premium -> {
                val owner = EntryPointAccessors.fromApplication(
                    LocalContext.current.applicationContext,
                    PremiumTopicOwnerEntryPoint::class.java
                ).topicRuntimeOwner()
                // S4 CUT-CC5-3: the process graph screen host, once the graph runtime has started; null until then.
                val graphHost by owner.graphHost.collectAsState()
                PremiumTopicRoute(
                    consumer = owner.consumer,
                    identity = AuthIdentityFence(checkNotNull(ownedAccess.uid), checkNotNull(ownedAccess.authGeneration)),
                    isActive = true,
                    newsViewModel = hiltViewModel(),
                    userInfo = (authState as? AuthState.SignedIn)?.user,
                    onSignOut = { authViewModel.signOut() },
                    graphHost = graphHost
                )
            }
        }
    }
}

@Composable
private fun SplashScreen() {
    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .background(Background)
    ) {
        val offsetY = with(LocalDensity.current) {
            (maxHeight / 3.28f)
        }
        Image(
            painter = painterResource(id = R.drawable.ic_splash_icon),
            contentDescription = "FXi",
            modifier = Modifier
                .size(100.dp)
                .align(Alignment.TopCenter)
                .offset(y = offsetY - 50.dp)
        )
    }
}

@Composable
private fun FullScreenLoading(
    message: String
) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Background)
            .windowInsetsPadding(WindowInsets.statusBars),
        contentAlignment = Alignment.Center
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier.padding(24.dp)
        ) {
            CircularProgressIndicator(
                color = Primary,
                strokeWidth = 3.dp
            )
            Text(
                text = message,
                color = SecondaryText,
                fontSize = 13.sp,
                textAlign = TextAlign.Center
            )
        }
    }
}
