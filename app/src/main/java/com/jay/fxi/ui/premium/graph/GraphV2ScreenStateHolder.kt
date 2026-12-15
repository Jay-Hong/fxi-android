package com.jay.fxi.ui.premium.graph

import com.jay.fxi.admission.DeletionGate
import com.jay.fxi.data.auth.AuthIdentityFence
import com.jay.fxi.data.graph.GraphDataScope
import com.jay.fxi.data.graph.GraphKey
import com.jay.fxi.data.graph.GraphObservationSeriesKey
import com.jay.fxi.data.graph.GraphRecorder
import com.jay.fxi.data.graph.GraphRecoverableState
import com.jay.fxi.data.graph.GraphRequestSource
import com.jay.fxi.data.graph.GraphRequestState
import com.jay.fxi.data.graph.GraphSelectionApplyResult
import com.jay.fxi.data.graph.GraphSelectionBinding
import com.jay.fxi.data.graph.GraphSelectionPublication
import com.jay.fxi.data.graph.GraphSelectionRestoreResult
import com.jay.fxi.data.graph.GraphSeriesSelectionSession
import com.jay.fxi.data.graph.GraphV2AccessGate
import com.jay.fxi.data.graph.GraphV2Domain
import com.jay.fxi.data.graph.GraphV2RequestCoordinator
import com.jay.fxi.data.local.GraphSelectionAudience
import com.jay.fxi.data.local.GraphSelectionReadResult
import com.jay.fxi.data.remote.OwnedTopicFocus
import com.jay.fxi.data.remote.TopicDisplayOwner
import com.jay.fxi.data.remote.TopicDisplayState
import com.jay.fxi.data.remote.TopicSessionFence
import com.jay.fxi.data.remote.TopicUseAuthority
import com.jay.fxi.data.remote.TopicUseLifetime
import com.jay.fxi.domain.model.FreeGraph
import com.jay.fxi.domain.model.GraphPeriod
import com.jay.fxi.domain.model.GraphPeriodSupport
import com.jay.fxi.domain.model.GraphSelectionChange
import com.jay.fxi.domain.model.GraphSelectionUniverse
import com.jay.fxi.domain.model.GraphSeriesSelection
import com.jay.fxi.domain.model.GraphSeriesSelectionPolicy
import com.jay.fxi.time.AppClock
import com.jay.fxi.time.SystemAppClock
import com.jay.fxi.ui.graph.GraphPreparedBuilder
import com.jay.fxi.ui.graph.GraphSeriesStyle
import com.jay.fxi.ui.graph.GraphSeriesStyles
import com.jay.fxi.ui.graph.PreparedGraph
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.datetime.Instant

internal enum class GraphV2Surface { INLINE, FULLSCREEN }

internal enum class GraphV2SelectionStatus {
    UNBOUND, AWAITING_RESTORE, INITIALIZING, READY, CONFIRMING, UNREADABLE
}

internal enum class GraphV2Notice { SAVE_NOT_COMMITTED }

internal data class GraphV2SeriesToggle(
    val seriesId: String,
    val style: GraphSeriesStyle,
    val selected: Boolean,
    val enabled: Boolean,
    val axisGroup: String
)

@ConsistentCopyVisibility
internal data class GraphV2UiToken internal constructor(
    val owner: TopicDisplayOwner,
    val fence: TopicSessionFence,
    val lifetime: TopicUseLifetime,
    val binding: GraphSelectionBinding,
    val tab: String,
    val period: GraphPeriod,
    val screenGeneration: Long,
    val surface: GraphV2Surface,
    val surfaceGeneration: Long
)

internal data class GraphV2ScreenState(
    val tab: String,
    val activePeriod: GraphPeriod,
    val periods: List<GraphPeriod>,
    val content: GraphV2Content,
    val selectionStatus: GraphV2SelectionStatus,
    val selection: GraphSeriesSelection?,
    val toggles: List<GraphV2SeriesToggle>,
    val chart: GraphV2ChartModel?,
    val refreshing: Boolean,
    val requestFailure: Throwable?,
    val notice: GraphV2Notice?,
    val fullscreenOpen: Boolean,
    val inlineToken: GraphV2UiToken?,
    val fullscreenToken: GraphV2UiToken?
)

internal data class GraphV2PreparationKey(
    val contextGeneration: Long,
    val tab: String,
    val period: GraphPeriod,
    val graph: FreeGraph
)

/**
 * The host starts and owns the shared request coordinator.
 * The host also owns the optional recorder; this holder neither starts nor closes it.
 * Recorder state is only a change signal; publications read its data through [GraphRecorder.exposed].
 * Lifecycle, rendering and workers use the same serial dispatcher as the selection session and coordinator.
 * A renderer observes [state] for invalidation and reads [currentState] immediately before drawing.
 */
internal class GraphV2ScreenStateHolder(
    private val tab: String,
    private val coordinator: GraphV2RequestCoordinator,
    private val selectionSession: GraphSeriesSelectionSession,
    private val liveIdentity: () -> AuthIdentityFence?,
    private val display: StateFlow<TopicDisplayState>,
    private val focus: StateFlow<OwnedTopicFocus?>,
    private val currentAccessFence: () -> TopicSessionFence?,
    private val uses: TopicUseAuthority,
    private val gate: GraphV2AccessGate,
    private val accessRevisions: StateFlow<Long>,
    scope: CoroutineScope,
    dispatcher: CoroutineDispatcher,
    private val live: StateFlow<Map<GraphObservationSeriesKey, GraphRecoverableState>> = MutableStateFlow(emptyMap()),
    private val clock: AppClock = SystemAppClock,
    private val recorder: GraphRecorder? = null,
    private val prepare: (FreeGraph, GraphPeriod) -> PreparedGraph = GraphPreparedBuilder::build,
    /**
     * S10-36 D17: the shared KRX contest switch. Only an enabled tether holder keeps a KRX visibility baseline per selection
     * binding and, when a confirmed exposure flips it, saves the hana/KRX pair reset and the initialization in one write.
     * Exposure itself never reads this value.
     */
    d17Enabled: Boolean = false
) {
    init {
        require(tab in setOf("usd", "jpy", "eur", "tether")) { "Premium graph tab required" }
    }

    private val d17 = d17Enabled && tab == "tether"

    private data class Context(
        val owner: TopicDisplayOwner,
        val fence: TopicSessionFence,
        val lifetime: TopicUseLifetime,
        val binding: GraphSelectionBinding
    )

    private data class Activation(val context: Context, val key: GraphKey)

    private data class Exposure(
        val graph: FreeGraph,
        val universe: GraphSelectionUniverse,
        val krxVisible: Boolean
    )

    private data class InitializationKey(
        val token: GraphV2UiToken,
        val exposure: Exposure
    )

    private data class WriteOperation(
        val id: Long,
        val token: GraphV2UiToken,
        val contextGeneration: Long,
        val initialization: InitializationKey? = null
    )

    private data class RestoreOperation(val id: Long, val binding: GraphSelectionBinding, val confirming: Boolean)

    /** S10-36 D17: one flip of a binding's baseline, attempted at [key]; [key]'s exposure holds the target visibility. */
    private data class FlipKey(val binding: GraphSelectionBinding, val fromVisible: Boolean, val key: InitializationKey)

    /** S10-36 D17: a started flip write. */
    private class FlipOperation(val flip: FlipKey, val token: GraphV2UiToken, val contextGeneration: Long) {
        /** What the write would save; an uncertain outcome counts as saved only if a confirmed read holds it. */
        var candidate: GraphSeriesSelection? = null
    }

    private data class LivePublication(
        val prepared: PreparedGraph,
        val now: Instant
    )

    private enum class Revision { RENDER, CONTEXT_CHANGED }

    // The session worker is a sibling, not a child of this Job: close must let its started I/O finish.
    private val holderJob = SupervisorJob(scope.coroutineContext[kotlinx.coroutines.Job])
    private val holderScope = CoroutineScope(scope.coroutineContext + holderJob + dispatcher)
    private val revisions = Channel<Revision>(Channel.UNLIMITED)
    private var started = false
    private var closed = false
    private val closeCompleted = CompletableDeferred<Unit>()
    private var boundOnce = false
    private var boundIdentity: AuthIdentityFence? = null
    private var binding: GraphSelectionBinding? = null
    private var activeOwner: TopicDisplayOwner? = null
    /**
     * S4 CUT-CC5-1: the owner the route last asked to activate, kept apart from access: an activation whose context could not
     * be acquired yet is re-evaluated after each identity rebind and display, focus or access change, and becomes active only
     * once the live checks pass. Cleared by [onDeactivated] and [close].
     */
    private var requestedOwner: TopicDisplayOwner? = null
    private var context: Context? = null
    private var activation: Activation? = null
    private var activePeriod = GraphPeriod.ONE_DAY
    private var screenGeneration = 0L
    private var contextGeneration = 0L
    private var fullscreenGeneration = 0L
    private var fullscreenOpen = false
    private var preparationKey: GraphV2PreparationKey? = null
    private var preparedKrxCapabilityEpoch: String? = null
    private var preparedKrxRevision = 0L
    private var prepared: PreparedGraph? = null
    private var inlineVisible = false
    private var fullscreenVisible = false
    private var livePublication: LivePublication? = null
    private var livePublishJob: Job? = null
    private var initializationAttempt: InitializationKey? = null
    private var initializing: WriteOperation? = null
    private var restoring: RestoreOperation? = null
    /**
     * S10-36 D17: the KRX visibility last saved for a binding. Kept across deactivation, tab and period changes; a real rebind
     * and close clear it. The first confirmed exposure of a binding only records it.
     */
    private var krxBaseline: Pair<GraphSelectionBinding, Boolean>? = null
    /** S10-36 D17: the binding's one flip write in flight; it outlives screen and context changes until its result settles. */
    private var flipping: FlipOperation? = null
    /** S10-36 D17: an uncertain flip write, settled by the next confirmed restore of its binding. */
    private var flipUncertain: FlipOperation? = null
    /** S10-36 D17: an attempted flip; unsaved, the same flip (new quotes included) waits for a confirmed restore or a new screen. */
    private var flipAttempt: FlipKey? = null
    /** S10-36 D17: the uncertain publication of a flip whose read-back the queue refused; it waits for the retry, not a signal. */
    private var refusedRestore: GraphSelectionPublication.WriteUncertain? = null
    // A toggle or initialization can finish while a refused flip is waiting for a retry.
    private var writeNotice = false
    private var flipNotice = false
    private val notice: GraphV2Notice?
        get() = if (writeNotice || flipNotice) GraphV2Notice.SAVE_NOT_COMMITTED else null
    private var operationId = 0L
    private val mutableState = MutableStateFlow(emptyState(GraphV2Content.INACTIVE))
    val state: StateFlow<GraphV2ScreenState> = mutableState.asStateFlow()

    fun start() {
        if (started || closed) return
        started = true
        synchronizeBinding()
        holderScope.launch {
            for (revision in revisions) reconcile(notifyCoordinator = revision == Revision.CONTEXT_CHANGED)
        }
        observe(display, contextChanged = true)
        observe(focus, contextChanged = true)
        observe(accessRevisions, contextChanged = true)
        observe(coordinator.state)
        observe(selectionSession.publication)
        holderScope.launch {
            gate.krxGraphRevisions.collect { revision ->
                // Skip only the initial zero. A late start must still process an already-installed cutoff.
                if (revision != preparedKrxRevision) {
                    preparedKrxRevision = revision
                    clearPreparation()
                    currentState()
                    signal()
                }
            }
        }
        holderScope.launch {
            if (recorder != null) {
                recorder.state.collect { scheduleLivePublication() }
            } else {
                live.collect { scheduleLivePublication() }
            }
        }
        signal()
    }

    private fun <T> observe(flow: StateFlow<T>, contextChanged: Boolean = false) {
        holderScope.launch { flow.collect { if (contextChanged) onContextChanged() else signal() } }
    }

    /** Auth callbacks may be delivered while identity is being read; enqueue without reading here. */
    fun onContextChanged() {
        revisions.trySend(Revision.CONTEXT_CHANGED)
    }

    fun currentState(): GraphV2ScreenState = currentState(publish = false)

    private fun currentState(publish: Boolean): GraphV2ScreenState {
        val cutoffRevision = gate.krxGraphRevisions.value
        if (cutoffRevision != preparedKrxRevision) {
            preparedKrxRevision = cutoffRevision
            clearPreparation()
        }
        val capturedContext = context
        val capturedAccess = capturedContext?.let { gate.bindWithConfiguration(it.fence, it.lifetime) }
        val candidate = render(publish)
        // Re-read live sources after exposure and preparation, immediately before publication.
        val current = context
        val admitted = if (current != null && !isCurrent(current)) {
            retireContext()
            emptyState(if (activeOwner == null || closed) GraphV2Content.INACTIVE else GraphV2Content.BLOCKED)
        } else if (current != null && gate.bindWithConfiguration(current.fence, current.lifetime) != capturedAccess) {
            clearPreparation()
            clearSurfaceReports()
            fullscreenOpen = false
            signal()
            emptyState(GraphV2Content.BLOCKED)
        } else candidate
        // This must follow the final access bind too: preparation or a supplier can install D1.
        val safe = if (gate.krxGraphRevisions.value != cutoffRevision) {
            clearPreparation()
            signal()
            emptyState(if (activeOwner == null || closed) GraphV2Content.INACTIVE else GraphV2Content.BLOCKED)
        } else admitted
        // S10-9 L2: the seed journey records chart presence at publication. Production leaves the observer unset.
        DeletionGate.process?.observe?.invoke("l2-chart ${System.identityHashCode(this)}:${System.identityHashCode(holderJob)} ${safe.tab} ${safe.chart != null}")
        mutableState.value = safe
        return safe
    }

    fun onActivated(owner: TopicDisplayOwner) {
        if (!started || closed) return
        requestedOwner = owner
        currentState()
        val next = acquireContext(owner)
        if (next == null) {
            // Kept as a request, reconciled later; whatever was active before is released now.
            activeOwner = null
            retireContext()
            releaseActivation()
            currentState()
            return
        }
        activeOwner = owner
        if (context != next) {
            retireContext()
            context = next
        }
        activateKey(next)
        currentState()
        signal()
    }

    fun onDeactivated() {
        if (closed) return
        requestedOwner = null
        activeOwner = null
        retireContext()
        releaseActivation()
        currentState()
    }

    fun selectPeriod(token: GraphV2UiToken, period: GraphPeriod) {
        if (!accepts(token)) return
        val current = checkNotNull(context)
        val catalog = requestState(current)?.catalog
        if (GraphV2Domain.support(catalog, tab, period) == GraphPeriodSupport.Unsupported || period == activePeriod) return
        activePeriod = period
        advanceScreen(closeFullscreen = false)
        activateKey(current)
        currentState()
        signal()
    }

    fun toggleSeries(token: GraphV2UiToken, seriesId: String) {
        if (!accepts(token)) return
        val now = currentState()
        if (now.selectionStatus != GraphV2SelectionStatus.READY || now.toggles.none { it.seriesId == seriesId && it.enabled }) return
        val operation = WriteOperation(nextOperationId(), token, contextGeneration)
        holderScope.launch {
            val result = selectionSession.apply(token.binding) { current ->
                // This executes in the session's queue, after any earlier save has finished.
                if (!accepts(token)) return@apply GraphSelectionChange.Rejected("Graph context retired")
                val exposed = expose(checkNotNull(context))
                    ?: return@apply GraphSelectionChange.Rejected("Graph is not exposed")
                if (pendingFlip(exposed)) return@apply GraphSelectionChange.Rejected("KRX flip pending")
                if (current == null || GraphSeriesSelectionPolicy.initialize(current, tab, exposed.universe, exposed.krxVisible)
                    is GraphSelectionChange.Replace) return@apply GraphSelectionChange.Rejected("Selection is not initialized")
                GraphSeriesSelectionPolicy.toggle(
                    current, tab, seriesId, exposed.graph.series.map { it.seriesId }.toSet(), exposed.krxVisible
                )
            }
            completeWrite(operation, result)
        }
    }

    fun enterFullscreen(token: GraphV2UiToken) {
        if (!accepts(token) || fullscreenOpen) return
        fullscreenGeneration = Math.incrementExact(fullscreenGeneration)
        fullscreenOpen = true
        currentState()
    }

    fun exitFullscreen(token: GraphV2UiToken) {
        if (token.surface != GraphV2Surface.FULLSCREEN || !accepts(token)) return
        fullscreenGeneration = Math.incrementExact(fullscreenGeneration)
        fullscreenOpen = false
        fullscreenVisible = false
        if (!surfaceVisible()) dropLivePublication()
        currentState()
    }

    fun setSurfaceVisible(token: GraphV2UiToken, visible: Boolean) {
        if (!accepts(token)) return
        val wasVisible = surfaceVisible()
        when (token.surface) {
            GraphV2Surface.INLINE -> inlineVisible = visible
            GraphV2Surface.FULLSCREEN -> fullscreenVisible = visible
        }
        val isVisible = surfaceVisible()
        if (!wasVisible && isVisible) publishCurrentLive()
        else if (wasVisible && !isVisible) {
            dropLivePublication()
            currentState()
        }
    }

    fun onTimeEvent() {
        publishCurrentLive()
    }

    private fun surfaceVisible(): Boolean = inlineVisible || fullscreenVisible

    private fun clearSurfaceReports() {
        inlineVisible = false
        fullscreenVisible = false
    }

    private fun cancelLivePublication() {
        livePublishJob?.cancel()
        livePublishJob = null
    }

    private fun dropLivePublication() {
        cancelLivePublication()
        livePublication = null
    }

    private fun scheduleLivePublication() {
        val screen = currentState()
        if (!surfaceVisible() || screen.chart == null || livePublishJob != null) return
        livePublishJob = holderScope.launch {
            delay(350L)
            livePublishJob = null
            publishCurrentLive()
        }
    }

    private fun publishCurrentLive() {
        currentState(publish = true)
    }

    private fun publishLive(current: Context, key: GraphV2PreparationKey, rest: () -> PreparedGraph) {
        cancelLivePublication()
        val now = clock.now()
        val scope = GraphDataScope(current.binding.identity.uid, checkNotNull(current.fence.userAccessEpoch))
        val source = if (recorder != null) {
            recorder.exposed(current.fence, current.lifetime)
        } else {
            live.value
        }
        livePublication = LivePublication(
            projectGraphV2Live(key.graph, rest, key.period, scope, source, now, prepare), now
        )
    }

    fun retrySelection(token: GraphV2UiToken) {
        if (!accepts(token) || restoring != null || initializing != null || flipping != null) return
        initializationAttempt = null
        restore(token.binding, confirming = true)
        currentState()
    }

    /**
     * S4 RT01-B3: on [dispatcher], after the coordinator's USER retirement, including NOTHING_TO_REMOVE.
     * The selected epochs must have ended permanently. [selects] must be pure. Only the current context's
     * non-null scope is evaluated, at most once and before any change; a selector exception leaves this
     * holder unchanged. A selected context retires explicitly. After a normal evaluation the current state is
     * always published, selected or not and with or without a context. Activation release and reacquisition
     * stay with the next reconcile; this call neither rebinds the selection session nor reacquires a context.
     */
    internal fun retireScopes(selects: (GraphDataScope) -> Boolean) {
        val current = context
        val selected = current?.let(::scopeOf)?.let(selects) == true
        if (selected) retireContext()
        currentState()
    }

    /**
     * S4 RT01-B3: on [dispatcher], after the coordinator's CAPABILITY retirement, including NOTHING_TO_REMOVE.
     * Publishes the current state without forcing a context retirement. An invalid lifetime retires lazily.
     * A context that stays current is not retired and keeps its period; it keeps its fullscreen and chart only
     * while the gate admits it, since a gate refusal (a closed protected admission, for one) publishes BLOCKED
     * and closes the fullscreen as any render does.
     */
    internal fun retireCapabilities() {
        currentState()
    }

    internal fun republishAfterCapabilityRetirement() {
        clearPreparation()
        publishCurrentLive()
    }

    private fun scopeOf(context: Context): GraphDataScope? =
        context.fence.userAccessEpoch?.let { GraphDataScope(context.binding.identity.uid, it) }

    suspend fun close() {
        if (closed) {
            closeCompleted.await()
            return
        }
        closed = true
        requestedOwner = null
        activeOwner = null
        clearKrxBaseline()
        retireContext()
        releaseActivation()
        currentState()
        try {
            selectionSession.close()
            closeCompleted.complete(Unit)
        } catch (failure: Throwable) {
            closeCompleted.completeExceptionally(failure)
            throw failure
        } finally {
            revisions.close()
            holderJob.cancel()
        }
    }

    private fun signal() {
        if (started && !closed) revisions.trySend(Revision.RENDER)
    }

    private fun reconcile(notifyCoordinator: Boolean) {
        if (closed) return
        val previous = context
        currentState() // Discard the old screen before any bind or coordinator command.
        val identityChanged = !boundOnce || boundIdentity != liveIdentity()
        synchronizeBinding()
        if (activeOwner != null && (notifyCoordinator || identityChanged || previous != context || context == null)) {
            coordinator.onContextChanged()
        }
        val owner = activeOwner ?: requestedOwner
        if (owner != null && context == null) {
            context = acquireContext(owner)?.also { activeOwner = owner }
        }
        val current = context
        if (current == null) releaseActivation() else activateKey(current)
        if (current != null) {
            val publication = selectionSession.publication.value as? GraphSelectionPublication.WriteUncertain
            // The binding can outlive its display owner; recover under the current context, not a retired callback.
            if (restoring == null && publication != null && publication !== refusedRestore) {
                restore(current.binding, confirming = true)
            }
            initialize(current)
        }
        currentState()
    }

    private fun synchronizeBinding() {
        val identity = liveIdentity()
        if (boundOnce && identity == boundIdentity) return
        retireContext()
        clearKrxBaseline()
        boundOnce = true
        boundIdentity = identity
        restoring = null
        binding = selectionSession.bind(identity)?.also {
            require(it.key.audience == GraphSelectionAudience.PREMIUM && it.key.tab == tab) {
                "Selection session must belong to this premium graph tab"
            }
        }
        writeNotice = false
        binding?.let { restore(it, confirming = false) }
    }

    private fun acquireContext(owner: TopicDisplayOwner): Context? {
        val current = context
        if (current != null && current.owner == owner && isCurrent(current)) {
            return current.takeIf { gate.bindWithConfiguration(it.fence, it.lifetime) != null }
        }
        val identity = liveIdentity() ?: return null
        val fence = currentAccessFence() ?: return null
        val binding = binding ?: return null
        if (owner != display.value.owner || owner.identity != identity || fence.identity != identity ||
            binding.identity != identity || publicationBinding() != binding ||
            focus.value?.let { it.identity == identity && it.tab.serverTab == tab } != true) return null
        val lifetime = uses.acquire(fence) ?: return null
        if (gate.bindWithConfiguration(fence, lifetime) == null) return null
        return Context(owner, fence, lifetime, binding).takeIf { isLive(it) }
    }

    private fun isLive(candidate: Context): Boolean =
        liveIdentity() == candidate.binding.identity && display.value.owner == candidate.owner &&
            currentAccessFence() == candidate.fence && focus.value?.let {
                it.identity == candidate.binding.identity && it.tab.serverTab == tab
            } == true && binding == candidate.binding && publicationBinding() == candidate.binding &&
            uses.admits(candidate.lifetime)

    private fun isCurrent(candidate: Context): Boolean =
        !closed && started && activeOwner == candidate.owner && context == candidate && isLive(candidate)

    private fun publicationBinding(): GraphSelectionBinding? = when (val publication = selectionSession.publication.value) {
        GraphSelectionPublication.Unbound -> null
        is GraphSelectionPublication.AwaitingRestore -> publication.binding
        is GraphSelectionPublication.Restored -> publication.binding
        is GraphSelectionPublication.WriteUncertain -> publication.binding
    }

    private fun retireContext() {
        clearSurfaceReports()
        val previous = context
        if (previous != null) {
            context = null
            activePeriod = GraphPeriod.ONE_DAY
            contextGeneration = Math.incrementExact(contextGeneration)
            advanceScreen()
        } else {
            clearPreparation()
            fullscreenOpen = false
        }
        signal()
    }

    private fun advanceScreen(closeFullscreen: Boolean = true) {
        screenGeneration = Math.incrementExact(screenGeneration)
        if (closeFullscreen) fullscreenOpen = false
        clearPreparation()
        initializationAttempt = null
        flipAttempt = null
        initializing = null
        writeNotice = false
        flipNotice = false
    }

    /** S10-36 D17: a rebind or close forgets the baseline and stops following any flip write of the old binding. */
    private fun clearKrxBaseline() {
        krxBaseline = null
        flipping = null
        flipUncertain = null
        flipAttempt = null
        refusedRestore = null
        flipNotice = false
    }

    private fun clearPreparation() {
        dropLivePublication()
        preparationKey = null
        preparedKrxCapabilityEpoch = null
        prepared = null
    }

    private fun activateKey(current: Context) {
        val next = Activation(current, GraphKey(tab, activePeriod))
        if (activation == next) return
        activation = next
        coordinator.onActivated(next.key)
    }

    private fun releaseActivation() {
        if (activation == null) return
        activation = null
        coordinator.onDeactivated()
    }

    private fun requestState(current: Context): GraphRequestState? {
        val snapshot = coordinator.state.value
        val epoch = current.fence.userAccessEpoch ?: return null
        if (snapshot.dataScope != GraphDataScope(current.binding.identity.uid, epoch)) return null
        // Old failures/catalog must not be attributed to a new auth/fence/use before the request loop catches up.
        if (snapshot.source != GraphRequestSource(current.fence, current.lifetime)) return null
        return snapshot
    }

    private fun expose(current: Context): Exposure? {
        if (!isCurrent(current)) return null
        val access = gate.bindWithConfiguration(current.fence, current.lifetime) ?: return null
        val catalog = requestState(current)?.catalog
        if (GraphV2Domain.support(catalog, tab, activePeriod) == GraphPeriodSupport.Unsupported) return null
        val entry = coordinator.protectedEntry(GraphKey(tab, activePeriod)) ?: return null
        val registry = catalog?.tabs?.get(tab)?.periods?.get(activePeriod)
        val krxVisible = access.captured.krxCapabilityEpoch != null
        val allowed = registry?.allSeries?.toSet()
        val graph = entry.tab.graph.copy(series = entry.tab.graph.series.filter {
            (allowed == null || it.seriesId in allowed) && (krxVisible || !it.seriesId.startsWith("krx."))
        })
        val universe = when {
            catalog == null -> GraphSelectionUniverse.CatalogUnavailable(graph.series.map { it.seriesId }.toSet())
            registry != null -> GraphSelectionUniverse.Catalog(registry.allSeries.toSet(), registry.defaultVisible.toSet())
            else -> GraphSelectionUniverse.Unsupported
        }
        return Exposure(graph, universe, krxVisible).takeIf {
            isCurrent(current) && gate.bindWithConfiguration(current.fence, current.lifetime) == access
        }
    }

    private fun confirmedRead(): GraphSelectionReadResult? {
        val publication = selectionSession.publication.value as? GraphSelectionPublication.Restored ?: return null
        return publication.read.takeIf { publication.binding == binding }
    }

    private fun selection(read: GraphSelectionReadResult): GraphSeriesSelection? = when (read) {
        GraphSelectionReadResult.Absent -> null
        is GraphSelectionReadResult.Present -> read.record.selection
        is GraphSelectionReadResult.Unreadable -> null
    }

    private fun selectionStatus(exposure: Exposure? = null): GraphV2SelectionStatus {
        if (binding == null || publicationBinding() != binding) return GraphV2SelectionStatus.UNBOUND
        // S10-36 D17: a refused read-back of the flip's uncertain write shows that it could not be confirmed, with the retry.
        if (restoring == null && refusedRestore != null && selectionSession.publication.value === refusedRestore) {
            return GraphV2SelectionStatus.UNREADABLE
        }
        if (restoring?.binding == binding && restoring?.confirming == true ||
            selectionSession.publication.value is GraphSelectionPublication.WriteUncertain) return GraphV2SelectionStatus.CONFIRMING
        val read = confirmedRead() ?: return GraphV2SelectionStatus.AWAITING_RESTORE
        if (read is GraphSelectionReadResult.Unreadable) return GraphV2SelectionStatus.UNREADABLE
        if (initializing != null) return GraphV2SelectionStatus.INITIALIZING
        // S10-36 D17: a stored selection is not shown as ready before its KRX flip is saved.
        if (exposure != null && pendingFlip(exposure)) return GraphV2SelectionStatus.INITIALIZING
        // A failed initialize leaves the confirmed selection uninitialized.
        if (exposure != null &&
            GraphSeriesSelectionPolicy.initialize(selection(read), tab, exposure.universe, exposure.krxVisible)
            is GraphSelectionChange.Replace) return GraphV2SelectionStatus.INITIALIZING
        return GraphV2SelectionStatus.READY
    }

    /** S10-36 D17: a confirmed exposure whose baseline is unrecorded or different, or whose flip write is unsettled. Read only. */
    private fun pendingFlip(exposure: Exposure): Boolean {
        if (!d17) return false
        if (flipping != null || flipUncertain != null) return true
        val baseline = krxBaseline?.takeIf { it.first == binding } ?: return true
        return baseline.second != exposure.krxVisible
    }

    /** S10-36 D17: whether this flip was already attempted at [key]'s screen and visibility; new quotes are the same flip. */
    private fun attemptedFlip(key: InitializationKey, fromVisible: Boolean): Boolean =
        flipAttempt?.let {
            it.key.token == key.token && it.fromVisible == fromVisible &&
                it.key.exposure.krxVisible == key.exposure.krxVisible
        } == true

    /** Whether [initialize] would still start or record something for [key]: an unscheduled flip or initialization. */
    private fun initializationDue(key: InitializationKey): Boolean {
        if (d17) {
            if (flipping != null || flipUncertain != null) return false
            val baseline = krxBaseline?.takeIf { it.first == key.token.binding } ?: return true
            if (baseline.second != key.exposure.krxVisible) {
                return !attemptedFlip(key, baseline.second)
            }
        }
        return initializationAttempt != key
    }

    private fun initialize(current: Context) {
        if (!isCurrent(current) || initializing != null || restoring != null) return
        val read = confirmedRead() ?: return
        if (read is GraphSelectionReadResult.Unreadable) return
        val exposure = expose(current) ?: return
        val key = InitializationKey(token(current, GraphV2Surface.INLINE), exposure)
        if (d17) {
            // One flip write per binding; its result reconciles again.
            if (flipping != null || flipUncertain != null) return
            val baseline = krxBaseline?.takeIf { it.first == current.binding }
            if (baseline == null) {
                // The binding's first confirmed exposure only records the baseline; the ordinary initialization follows.
                krxBaseline = current.binding to exposure.krxVisible
            } else if (baseline.second != exposure.krxVisible) {
                if (!attemptedFlip(key, baseline.second)) startFlip(current, FlipKey(current.binding, baseline.second, key))
                return
            } else {
                // The visibility is back at the baseline: an unsaved flip no longer waits, nor does its notice.
                flipAttempt = null
                flipNotice = false
            }
        }
        if (initializationAttempt == key) return
        val change = GraphSeriesSelectionPolicy.initialize(selection(read), tab, exposure.universe, exposure.krxVisible)
        if (change !is GraphSelectionChange.Replace) return
        initializationAttempt = key
        val operation = WriteOperation(nextOperationId(), key.token, contextGeneration, key)
        initializing = operation
        holderScope.launch {
            val result = selectionSession.apply(current.binding) { selection ->
                if (!accepts(key.token)) return@apply GraphSelectionChange.Rejected("Graph context retired")
                val exposed = expose(current)
                if (exposed != key.exposure) return@apply GraphSelectionChange.Unchanged
                GraphSeriesSelectionPolicy.initialize(selection, tab, exposed.universe, exposed.krxVisible)
            }
            completeWrite(operation, result)
        }
    }

    /**
     * S10-36 D17: resets the tether hana/KRX pair of the selection the queue hands over and initializes that result, as one
     * write. Every recheck failure is Rejected, so Unchanged always means an evaluated flip that needed no write.
     */
    private fun startFlip(current: Context, flip: FlipKey) {
        flipAttempt = flip
        val operation = FlipOperation(flip, flip.key.token, contextGeneration)
        flipping = operation
        holderScope.launch {
            val result = selectionSession.apply(current.binding) { selection ->
                if (!accepts(flip.key.token)) return@apply GraphSelectionChange.Rejected("Graph context retired")
                val exposed = expose(current)
                if (exposed != flip.key.exposure) return@apply GraphSelectionChange.Rejected("Graph exposure changed")
                if (krxBaseline != (flip.binding to flip.fromVisible)) return@apply GraphSelectionChange.Rejected("KRX baseline changed")
                val reset = GraphSeriesSelectionPolicy.resetKrxPairOnFlip(selection, tab, flip.fromVisible, exposed.krxVisible)
                val base = (reset as? GraphSelectionChange.Replace)?.selection ?: selection
                // Without a catalog the reset alone may stand; the catalog's later initialization adds the defaults.
                val next = (GraphSeriesSelectionPolicy.initialize(base, tab, exposed.universe, exposed.krxVisible)
                    as? GraphSelectionChange.Replace)?.selection ?: base
                operation.candidate = next
                if (next == null || next == selection) GraphSelectionChange.Unchanged else GraphSelectionChange.Replace(next)
            }
            completeFlip(operation, result)
        }
    }

    private fun completeFlip(operation: FlipOperation, result: GraphSelectionApplyResult) {
        // A rebind or close stopped following this write; its binding's baseline is gone.
        if (flipping !== operation) return
        flipping = null
        when (result) {
            GraphSelectionApplyResult.Committed, GraphSelectionApplyResult.Unchanged -> settleSavedFlip(operation)
            is GraphSelectionApplyResult.Uncertain -> flipUncertain = operation
            // The baseline stays; the same flip waits for a confirmed restore (a retry).
            is GraphSelectionApplyResult.NotCommitted -> setFlipNotice(operation, true)
            is GraphSelectionApplyResult.Rejected -> if (flipAttempt == operation.flip) flipAttempt = null
            // A queue refusal reports the unsaved flip while this attempt still waits for a retry.
            GraphSelectionApplyResult.StaleBinding -> if (flipAttempt == operation.flip) setFlipNotice(operation, true)
            GraphSelectionApplyResult.NotReady -> Unit
        }
        currentState()
        signal()
    }

    private fun setFlipNotice(operation: FlipOperation, unsaved: Boolean) {
        if (ownsCurrentContext(operation.token, operation.contextGeneration)) flipNotice = unsaved
    }

    /** Settle the binding's baseline and the owning screen's flip notice before publishing the saved result. */
    private fun settleSavedFlip(operation: FlipOperation) {
        val flip = operation.flip
        if (krxBaseline == (flip.binding to flip.fromVisible)) {
            krxBaseline = flip.binding to flip.key.exposure.krxVisible
            setFlipNotice(operation, false)
        }
    }

    /** S10-36 D17: a confirmed read of an uncertain flip's binding settles it: saved only if it holds the flip's candidate. */
    private fun settleUncertainFlip(binding: GraphSelectionBinding, stored: GraphSeriesSelection?) {
        val operation = flipUncertain?.takeIf { it.flip.binding == binding } ?: return
        flipUncertain = null
        if (stored == operation.candidate) settleSavedFlip(operation)
    }

    private fun completeWrite(operation: WriteOperation, result: GraphSelectionApplyResult) {
        if (initializing == operation) initializing = null
        currentState()
        if (!ownsCurrentContext(operation.token, operation.contextGeneration)) return
        when (result) {
            is GraphSelectionApplyResult.NotCommitted -> writeNotice = true
            GraphSelectionApplyResult.Committed -> writeNotice = false
            else -> Unit
        }
        currentState()
        signal()
    }

    private fun ownsCurrentContext(token: GraphV2UiToken, generation: Long): Boolean {
        val current = context ?: return false
        // A started save belongs to the logical owner, even when its period or fullscreen callback has since expired.
        // Retired owner/use callbacks must not update a replacement context.
        return isCurrent(current) && generation == contextGeneration &&
            token.owner == current.owner && token.fence == current.fence && token.lifetime == current.lifetime &&
            token.binding == current.binding && token.tab == tab
    }

    private fun restore(binding: GraphSelectionBinding, confirming: Boolean) {
        val operation = RestoreOperation(nextOperationId(), binding, confirming)
        restoring = operation
        holderScope.launch {
            val result = selectionSession.restore(binding)
            if (closed || this@GraphV2ScreenStateHolder.binding != binding || restoring != operation) return@launch
            restoring = null
            if (result is GraphSelectionRestoreResult.Applied && result.read !is GraphSelectionReadResult.Unreadable) {
                initializationAttempt = null
                flipAttempt = null
                settleUncertainFlip(binding, selection(result.read))
            }
            if (result is GraphSelectionRestoreResult.Applied) refusedRestore = null
            // S10-36 D17: a refused read-back of the flip's uncertain write is not tried again by the next signal.
            if (result == GraphSelectionRestoreResult.StaleBinding && confirming && flipUncertain?.flip?.binding == binding) {
                refusedRestore = selectionSession.publication.value as? GraphSelectionPublication.WriteUncertain
            }
            currentState()
            signal()
        }
    }

    private fun nextOperationId(): Long {
        operationId = Math.incrementExact(operationId)
        return operationId
    }

    private fun token(current: Context, surface: GraphV2Surface) = GraphV2UiToken(
        current.owner, current.fence, current.lifetime, current.binding, tab, activePeriod,
        screenGeneration, surface, if (surface == GraphV2Surface.INLINE) 0L else fullscreenGeneration
    )

    private fun accepts(candidate: GraphV2UiToken): Boolean {
        currentState()
        val current = context ?: return false
        if (!isCurrent(current) || gate.bindWithConfiguration(current.fence, current.lifetime) == null) return false
        if (candidate.surface == GraphV2Surface.FULLSCREEN && !fullscreenOpen) return false
        return candidate == token(current, candidate.surface)
    }

    private fun render(publish: Boolean): GraphV2ScreenState {
        if (!started || closed || activeOwner == null) return emptyState(GraphV2Content.INACTIVE)
        val current = context ?: return emptyState(GraphV2Content.BLOCKED)
        val access = gate.bindWithConfiguration(current.fence, current.lifetime)
        if (access == null) {
            clearPreparation()
            clearSurfaceReports()
            fullscreenOpen = false
            return emptyState(GraphV2Content.BLOCKED)
        }
        val snapshot = requestState(current)
        // Android intentionally offers only this tab's catalog periods; null alone falls back to all four.
        val periods = GraphV2Domain.periods(snapshot?.catalog, tab)
        val inline = token(current, GraphV2Surface.INLINE)
        val fullscreen = if (fullscreenOpen) token(current, GraphV2Surface.FULLSCREEN) else null
        val key = GraphKey(tab, activePeriod)
        val exposure = if (activePeriod in periods) expose(current) else null
        val nextPreparation = exposure?.let { GraphV2PreparationKey(screenGeneration, tab, activePeriod, it.graph) }
        // This precedes READY: a pending selection write must not retain an old KRX preparation or publication.
        if (preparationKey?.graph?.series?.any { it.seriesId.startsWith("krx.") } == true &&
            (preparedKrxCapabilityEpoch != access.captured.krxCapabilityEpoch || preparationKey != nextPreparation)) {
            clearPreparation()
        }
        val status = selectionStatus(exposure)
        val confirmed = if (status == GraphV2SelectionStatus.READY) confirmedRead()?.let {
            selection(it) ?: GraphSeriesSelection(emptySet(), emptySet())
        } else null
        val inFlight = key in snapshot?.inFlight.orEmpty()
        val failure = snapshot?.failures?.get(key)
        val chart = if (exposure != null && confirmed != null) {
            val next = checkNotNull(nextPreparation)
            val changed = preparationKey != next
            if (changed) {
                prepared = null
                preparationKey = next
                preparedKrxCapabilityEpoch = access.captured.krxCapabilityEpoch
            }
            // The REST build is computed only when read, then kept for this key; a 1d projection reads none.
            val rest = { prepared ?: prepare(next.graph, next.period).also { prepared = it } }
            if (surfaceVisible() && (changed || publish)) {
                // Outside 1d the REST build is the projection's base: finish it before the clock and evidence reads.
                if (next.period != GraphPeriod.ONE_DAY) rest()
                publishLive(current, next, rest)
            }
            val published = livePublication
            val built = published?.prepared ?: rest()
            GraphV2ChartModel(built,
                GraphSeriesSelectionPolicy.renderedIds(confirmed, built.bySeries.keys, exposure.krxVisible), published?.now)
        } else {
            if (exposure == null) clearPreparation()
            null
        }
        val toggles = exposure?.graph?.series.orEmpty().map {
            GraphV2SeriesToggle(it.seriesId, GraphSeriesStyles.of(it.seriesId, it.label),
                confirmed?.visibleSeriesIds?.contains(it.seriesId) == true, status == GraphV2SelectionStatus.READY,
                requireNotNull(it.axisGroup))
        }
        val content = when {
            activePeriod !in periods -> GraphV2Content.UNSUPPORTED
            exposure == null -> if (!inFlight && failure != null) GraphV2Content.ERROR else GraphV2Content.LOADING
            chart == null -> GraphV2Content.SELECTION_PENDING
            else -> GraphV2ScreenPresenter.content(chart.prepared, chart.renderedIds)
        }
        // A failed attempt stays pending without continually scheduling the same blocked initialization.
        if (status == GraphV2SelectionStatus.INITIALIZING && initializing == null && restoring == null && exposure != null &&
            initializationDue(InitializationKey(inline, exposure))) signal()
        return GraphV2ScreenState(tab, activePeriod, periods, content, status, confirmed, toggles, chart,
            exposure != null && inFlight, failure, notice, fullscreenOpen, inline, fullscreen)
    }

    private fun emptyState(content: GraphV2Content) = GraphV2ScreenState(
        tab, activePeriod, emptyList(), content, selectionStatus(), null, emptyList(), null,
        false, null, notice, false, null, null
    )
}
