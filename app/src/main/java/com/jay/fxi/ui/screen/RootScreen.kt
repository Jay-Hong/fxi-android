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
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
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

@EntryPoint
@InstallIn(SingletonComponent::class)
internal interface FirstScreenEntryPoint {
    fun firstScreenGate(): FirstScreenGate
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
    // S10-6: called unconditionally, before any destination branch, so no branch owns a slot of its own.
    val deletionCoordinator = rememberDeletionCoordinator(app)
    val deletionScope = rememberCoroutineScope()
    val firstScreen = remember { EntryPointAccessors.fromApplication(app, FirstScreenEntryPoint::class.java).firstScreenGate() }
    LaunchedEffect(deletionCoordinator, deletion.destination) {
        // The coordinator's re-check reads and attributes a kept cancellation or final clear.
        if (deletion.destination == DeletionGate.Destination.Recovery) deletionCoordinator?.recheck()
    }
    if (deletion.destination != DeletionGate.Destination.Reading && !deletion.destination.permitsRoot()) {
        SideEffect {
            firstScreen.end()
            onLockedRootSelected()
        }
    }
    when (deletion.destination) {
        DeletionGate.Destination.Reading -> return SplashScreen()
        DeletionGate.Destination.Active, DeletionGate.Destination.Held -> {
            AccountDeletionLockScreen(app, deletionCoordinator, deletion.destination)
            return
        }
        DeletionGate.Destination.Recovery -> {
            Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally) {
                Text("삭제 상태를 확인할 수 없습니다")
                TextButton(onClick = {
                    val coordinator = deletionCoordinator
                    if (coordinator == null) app.readDeletionState() else deletionScope.launch { coordinator.recheck() }
                }) { Text("다시 읽기") }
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
            firstScreen = firstScreen,
            deletionRevision = deletion.revision,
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

@EntryPoint
@InstallIn(SingletonComponent::class)
internal interface AccountDeletionEntryPoint {
    fun accountDeletionCoordinator(): java.util.Optional<com.jay.fxi.data.entitlements.AccountDeletionCoordinator>
}

/**
 * S10-6 lock surface for a held or active deletion (contract r2 §3). Its actions go to the deletion coordinator; a build
 * without one (the prepared release) shows the state and support only. Nothing here opens the gate or reaches Root.
 */
@Composable
private fun rememberDeletionCoordinator(app: FXiApplication) = remember {
    EntryPointAccessors.fromApplication(app, AccountDeletionEntryPoint::class.java).accountDeletionCoordinator().orElse(null)
}

private val NoDeletionNotice: kotlinx.coroutines.flow.StateFlow<com.jay.fxi.data.entitlements.DeletionNotice> =
    kotlinx.coroutines.flow.MutableStateFlow(com.jay.fxi.data.entitlements.DeletionNotice.None)

@Composable
private fun AccountDeletionLockScreen(
    app: FXiApplication,
    coordinator: com.jay.fxi.data.entitlements.AccountDeletionCoordinator?,
    destination: DeletionGate.Destination
) {
    val snapshot by app.deletionAdmission.get().deletionSnapshot.collectAsState()
    val record = (snapshot as? com.jay.fxi.data.entitlements.DeletionSnapshot.Active)?.record
    val notice by (coordinator?.notice ?: NoDeletionNotice).collectAsState()
    val confirmedEmpty = snapshot == com.jay.fxi.data.entitlements.DeletionSnapshot.Empty
    // Cancellable before the first saved send mark only; a tap racing the mark is decided by the coordinator.
    val canCancel = (destination == DeletionGate.Destination.Held && confirmedEmpty) ||
        (record?.phase == com.jay.fxi.data.entitlements.DeletionPhase.REQUESTING_SERVER && record.serverAttempt == 0L)
    val activity = androidx.activity.compose.LocalActivity.current
    val scope = rememberCoroutineScope()
    // A restored record resumes once; a confirmed empty while still locked is re-checked for a kept approval.
    LaunchedEffect(coordinator, record?.operationId, confirmedEmpty) {
        when {
            record != null -> coordinator?.resumeOnce()
            confirmedEmpty -> coordinator?.recheck()
        }
    }
    var supportShown by rememberSaveable { mutableStateOf(false) }
    Column(
        Modifier.fillMaxSize().background(Background).padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        val phase = record?.phase
        val message = when {
            phase == null -> "계정 삭제를 준비하고 있습니다"
            phase == com.jay.fxi.data.entitlements.DeletionPhase.REQUESTING_SERVER &&
                notice == com.jay.fxi.data.entitlements.DeletionNotice.ServerUnauthorized ->
                "인증이 만료되었습니다. 다시 로그인한 뒤 삭제를 다시 시도해주세요"
            phase == com.jay.fxi.data.entitlements.DeletionPhase.REQUESTING_SERVER && record.serverAttempt == 0L ->
                "계정 삭제 요청을 아직 보내지 않았습니다. 삭제를 다시 시도하거나 취소할 수 있습니다"
            phase == com.jay.fxi.data.entitlements.DeletionPhase.REQUESTING_SERVER ->
                "계정 삭제 요청의 결과를 확인하지 못했습니다. 삭제를 다시 시도해주세요"
            phase == com.jay.fxi.data.entitlements.DeletionPhase.FIREBASE_DELETED -> "계정 삭제를 마무리하고 있습니다"
            else -> "서버 데이터는 삭제되었으나 계정 삭제가 완료되지 않았습니다. 재인증 후 다시 시도해주세요."
        }
        // The S10-5 lock title, kept as this screen's heading in every phase.
        Text("계정 삭제 대기 중", color = PrimaryText, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
        Text(message, color = PrimaryText, fontSize = 16.sp, textAlign = TextAlign.Center)
        if (notice == com.jay.fxi.data.entitlements.DeletionNotice.Working) {
            CircularProgressIndicator(color = Primary, strokeWidth = 3.dp)
        } else if (coordinator != null) {
            when (phase) {
                null -> Unit
                com.jay.fxi.data.entitlements.DeletionPhase.REQUESTING_SERVER -> {
                    TextButton(onClick = coordinator::retryServer) { Text("삭제 다시 시도") }
                    if (activity != null) TextButton(onClick = { coordinator.reauthenticate(com.jay.fxi.data.auth.DeletionUiHost(activity)) }) { Text("다시 로그인") }
                }
                com.jay.fxi.data.entitlements.DeletionPhase.SERVER_DELETED,
                com.jay.fxi.data.entitlements.DeletionPhase.FIREBASE_DELETE_IN_FLIGHT -> {
                    TextButton(onClick = coordinator::finishFirebase) { Text("계정 삭제 마무리") }
                    if (activity != null) TextButton(onClick = { coordinator.reauthenticate(com.jay.fxi.data.auth.DeletionUiHost(activity)) }) { Text("재인증 후 다시 시도") }
                }
                com.jay.fxi.data.entitlements.DeletionPhase.FIREBASE_DELETED -> Unit
            }
            if (activity != null && notice == com.jay.fxi.data.entitlements.DeletionNotice.OwnerRequired &&
                phase != null && phase != com.jay.fxi.data.entitlements.DeletionPhase.FIREBASE_DELETED) {
                Text("삭제를 시작한 계정으로 다시 로그인해주세요", color = SecondaryText, fontSize = 13.sp)
                TextButton(onClick = {
                    coordinator.recoverOwner(com.jay.fxi.data.auth.DeletionUiHost(activity), com.jay.fxi.data.auth.RecoveryProvider.GOOGLE)
                }) { Text("Google로 로그인") }
                TextButton(onClick = {
                    coordinator.recoverOwner(com.jay.fxi.data.auth.DeletionUiHost(activity), com.jay.fxi.data.auth.RecoveryProvider.APPLE)
                }) { Text("Apple로 로그인") }
            }
        }
        // Outside the progress branch: the start publishes Working before its drain, while it is still cancellable.
        if (coordinator != null && canCancel) {
            TextButton(onClick = { scope.launch { coordinator.cancel() } }) { Text("취소") }
        }
        TextButton(onClick = { supportShown = !supportShown }) { Text("지원 안내") }
        if (supportShown) {
            Text(
                "앱 데이터를 유지한 채 fxi.app.kr@gmail.com으로 문의해 주세요. 삭제 상태가 확인되기 전에는 " +
                    "문의만으로 이 화면의 잠금이 풀리지 않습니다.",
                color = SecondaryText, fontSize = 13.sp, textAlign = TextAlign.Center
            )
        }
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
    firstScreen: FirstScreenGate,
    deletionRevision: Long,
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

    // S10-53: the process's first screen, and only that one, may keep the splash where the free surface would be.
    val localPremium by remember(subscriptionManager) {
        localPremiumPossible(subscriptionManager.isLoadingInitial, subscriptionManager.isPremium)
    }.collectAsStateWithLifecycle(
        readLocalPremiumPossible(subscriptionManager.isLoadingInitial, subscriptionManager.isPremium)
    )

    IdentityRecoveryHost(
        notice = recoveryNoticeFor(recovery),
        onRecheck = { holdId -> recheckScope.launch { rootViewModel.requestRecheck(holdId) } }
    ) {
        // The whole Root decision, in one pure call. `isLoadingInitial` has no part in it: a local purchase
        // flag is not an access answer, and waiting on one is what let a stale grant open the premium
        // surface. D23's `Resolving` has the free surface for its destination; only what is drawn there may wait, below.
        val destination = rootDestinationFor(authState, accessForSession)
        if (destination != RootDestination.Splash) SideEffect(onNormalRootSelected)
        // What is drawn for that free surface while the first answer is out (D23's first-screen exception).
        // It changes the drawing alone: the destination above, and everything told about it, stay the same.
        val firstPhase = firstScreenPhase(firstScreen, FirstScreenFacts(
            destination = destination,
            identity = rootViewModel.liveIdentity(),
            access = accessForSession,
            owned = ownedAccess,
            deletionRevision = deletionRevision,
            localPremiumPossible = localPremium,
            confirmedBefore = rootViewModel.premiumConfirmedBefore
        ))
        when (destination) {
            RootDestination.Splash -> SplashScreen()

            // No preview. `ANDROID_V2_PLAN.md` removes the signed-out sample surface outright.
            RootDestination.Login -> LoginScreen()

            RootDestination.FreeSnapshot -> {
                val user = (authState as? AuthState.SignedIn)?.user
                if (user == null || firstPhase is FirstScreenPhase.Waiting) {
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

/** The phase [facts] lead to, kept once drawn, and ended at its deadline with nothing else changing. */
@Composable
internal fun firstScreenPhase(gate: FirstScreenGate, facts: FirstScreenFacts): FirstScreenPhase {
    val phase = gate.next(facts)
    SideEffect { gate.settle(phase) }
    val deadline = (phase as? FirstScreenPhase.Waiting)?.deadline
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(gate, lifecycle, deadline) {
        if (deadline == null) return@LaunchedEffect
        // Started again on return, because a delay does not count the time the device slept.
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            gate.awaitDeadline(deadline)
            gate.end()
        }
    }
    return phase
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
