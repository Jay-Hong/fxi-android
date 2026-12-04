package com.jay.fxi.data.remote

import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.ProcessLifecycleOwner
import com.jay.fxi.data.auth.AuthFenceStream
import com.jay.fxi.data.auth.AuthIdentityFence
import com.jay.fxi.data.auth.AuthTokenProvider
import com.jay.fxi.data.entitlements.purge.SettlementGraphOwners
import com.jay.fxi.data.entitlements.purge.SettlementOwner
import com.jay.fxi.data.graph.AppProcessGraphBuilder
import com.jay.fxi.data.graph.GraphRuntimeAssembly
import com.jay.fxi.data.graph.KrxGraphIngress
import com.jay.fxi.data.graph.LateBound
import com.jay.fxi.data.graph.ProcessGraphBuilder
import com.jay.fxi.data.graph.ProcessGraphParts
import com.jay.fxi.data.graph.ProcessGraphStarter
import com.jay.fxi.data.graph.reportGraphFailure
import com.jay.fxi.data.local.AppGraphCacheCutover
import com.jay.fxi.data.local.RateRowPreferenceStore
import com.jay.fxi.data.network.NetworkMonitor
import com.jay.fxi.ui.premium.PremiumTopicConsumer
import com.jay.fxi.ui.premium.graph.GraphScreenHost
import com.jay.fxi.ui.premium.graph.GraphV2ScreenStateHolder
import kotlin.coroutines.ContinuationInterceptor
import javax.inject.Inject
import javax.inject.Provider
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The process's foreground: on registration its current state, once, before observe() returns; after that each change, true
 * when it comes to the foreground and false when it leaves (S4 CUT-CC4b). Main thread.
 */
internal fun interface TopicForegroundStream {
    fun observe(onForeground: (Boolean) -> Unit)
}

/**
 * The process owner of one topic runtime and its Main consumer. Activity and route lifetimes do not stop either.
 */
@Singleton
internal class TopicRuntimeOwner internal constructor(
    private val factory: TopicRuntimeFactory,
    private val online: StateFlow<Boolean>,
    private val foreground: TopicForegroundStream,
    private val fences: AuthFenceStream,
    private val liveIdentity: () -> AuthIdentityFence?,
    private val rowPreferenceStore: RateRowPreferenceStore,
    private val main: CoroutineScope,
    /** S4 CUT-CC4b: builds the process graph inside start()'s graph boundary; null builds none. */
    private val graphBuilder: ProcessGraphBuilder? = null,
    /** S4 CUT-CC4b: where a recoverable graph failure is reported, once. */
    private val reportGraph: (Throwable) -> Unit = {},
    /** S4 CUT-CC5-2: how the screen host is made; the production host unless a test injects a failure. */
    private val newGraphHost: (CoroutineScope, (String) -> GraphV2ScreenStateHolder, (Throwable) -> Unit) -> GraphScreenHost =
        { scope, create, onFailure -> GraphScreenHost(scope, create, onFailure) },
    /** S4 CUT-CC5-4: resolves the process's graph cache migration once the host is installed; null launches none. */
    private val graphCutover: (() -> AppGraphCacheCutover)? = null
) {
    @Inject
    constructor(
        factory: TopicRuntimeFactory,
        networkMonitor: NetworkMonitor,
        authTokenProvider: AuthTokenProvider,
        fences: AuthFenceStream,
        rowPreferenceStore: RateRowPreferenceStore,
        graphBuilder: AppProcessGraphBuilder,
        graphCutover: Provider<AppGraphCacheCutover>
    ) : this(
        factory,
        networkMonitor.isConnected,
        ProcessTopicForegroundStream(),
        fences,
        authTokenProvider::currentIdentityFence,
        rowPreferenceStore,
        CoroutineScope(Dispatchers.Main + SupervisorJob()),
        graphBuilder,
        ::reportGraphFailure,
        graphCutover = graphCutover::get
    )

    private var attempted = false
    private var processConsumer: PremiumTopicConsumer? = null
    // S7-c F1: published by [ready], as processConsumer is.
    private var graphStartup: ProcessGraphStartup? = null
    private val graphHostState = MutableStateFlow<GraphScreenHost?>(null)

    /**
     * S4 CUT-CC5-2: the process's premium FX graph screen host, once the graph runtime has started and handed over its initial
     * inputs; null before, and for good when the graph was given up. Main.
     */
    val graphHost: StateFlow<GraphScreenHost?> = graphHostState.asStateFlow()
    // Written last on Main, read by the cache cutover on IO; also publishes the consumer reference.
    @Volatile private var ready = false

    /**
     * S7-c F1: the access fence the deliverer handed the graph's bridge — that bridge's own published value, read fresh, never
     * synthesized from issuer state. Null until [start] completed and the graph was installed (its screen host published and its
     * cache migration resolved), and for good when the graph was given up or retired before that: no decision gives the graph up
     * after its installation. Any thread.
     */
    val currentAccessFence: () -> TopicSessionFence? = { if (ready) graphStartup?.installedFence() else null }

    /**
     * On the Main thread, once per process: builds the process graph and its starter, creates the runtime with the graph's
     * sink and bridge, binds the runtime to the starter, starts the runtime and the consumer on [main], installs network,
     * foreground and identity forwarding, starts the graph, then records readiness (S4 CUT-CC4b, `cut_cc4b_agreed.r1.md` §2).
     * After the graph's publication the screen host is installed and published as [graphHost] (S4 CUT-CC5-2), then the graph
     * cache migration's readiness is marked and the migration launched (S4 CUT-CC5-4).
     * Online input stays false until the first foreground, whose callback passes the current [online] value directly. A graph
     * failure is reported once and gives up the graph alone; the topic goes on. A topic failure first secures the graph's
     * cleanup, then rethrows and leaves the owner not ready. Later calls do nothing.
     */
    fun start() {
        if (attempted) return
        attempted = true
        val graph = ProcessGraphStartup(graphBuilder, main, reportGraph, graphHostState, newGraphHost, graphCutover)
        graphStartup = graph
        graph.assemble()
        val runtime = try {
            factory.create(graph.sink, graph.grants, graph.krxGraphIngress)
        } catch (failure: Throwable) {
            graph.abandon(failure, graphFailure = false)
            throw failure
        }
        graph.bind(runtime)
        try {
            install(runtime, graph)
        } catch (failure: Throwable) {
            graph.abandon(failure, graphFailure = false)
            throw failure
        }
        graph.start()
        ready = true
    }

    private fun install(runtime: TopicRuntime, graph: ProcessGraphStartup) {
        runtime.start()
        val installed = PremiumTopicConsumer(
            display = runtime.display,
            focus = runtime.focus,
            liveIdentity = liveIdentity,
            rowPreferenceStore = rowPreferenceStore,
            selectTab = runtime::selectTab,
            retryConnection = runtime::retryConnection,
            retryTopics = runtime::retryTopics,
            scope = main
        )
        installed.start()
        processConsumer = installed
        // The collector and foreground callback run on Main. Once opened, this process gate stays open across backgrounding.
        var activated = false
        val gate = com.jay.fxi.admission.DeletionGate.process
        fun onlineNow() = activated && online.value && (gate == null || gate.capture() != null)
        gate?.let { main.launch { it.state.collect { runtime.setOnline(onlineNow()) } } }
        runtime.setOnline(false)
        main.launch { online.collect { runtime.setOnline(onlineNow()) } }
        foreground.observe { isForeground ->
            runtime.setForeground(isForeground)
            if (isForeground && !activated) {
                activated = true
                runtime.setOnline(onlineNow())
            }
            graph.onForeground(isForeground)
        }
        // AuthFenceStream can deliver while a source/coordinator lock is held. Enqueue only;
        // the non-immediate Main dispatcher reads live identity after the callback has returned.
        fences.observe { main.launch { installed.onIdentityChanged() } }
    }

    private val mainDispatcher: CoroutineDispatcher
        get() = checkNotNull(main.coroutineContext[ContinuationInterceptor] as? CoroutineDispatcher)

    internal suspend fun settlementSession(operationId: String? = null): SettlementOwner<TopicSessionCoordinator> =
        withContext(mainDispatcher) {
            graphStartup?.settlementSession() ?: neverStarted(operationId)
        }

    internal suspend fun settlementGraph(operationId: String? = null): SettlementOwner<SettlementGraphOwners> {
        val dispatcher = mainDispatcher
        return withContext(dispatcher) {
            graphStartup?.settlementGraph(dispatcher) ?: neverStarted(operationId)
        }
    }

    /**
     * P3i-6c §4, on Main under the gate monitor the start entry holds: with no graph startup, a pass of [operationId] whose
     * Active record the gate reflects at SERVER_DELETED or later has a runtime that cannot have started. The start entry opens
     * only on Empty, which that record reaches only by its finalizer's clear, after this pass's confirm returned. Otherwise
     * the absence is unconfirmed, as before.
     */
    private fun neverStarted(operationId: String?): SettlementOwner<Nothing> {
        val gate = com.jay.fxi.admission.DeletionGate.process
        if (operationId == null || gate == null) return SettlementOwner.Unconfirmed
        return synchronized(gate) {
            if (graphStartup == null && gate.reflectsDeleted(operationId)) SettlementOwner.ClosedAndAbsent
            else SettlementOwner.Unconfirmed
        }
    }

    /** The rate cache cutover's check: returns only after [start] completed, and throws [IllegalStateException] otherwise. */
    fun requireReady() {
        check(ready) { "Topic runtime and consumer are not ready" }
    }

    /** The process consumer, the same instance on every read; throws [IllegalStateException] before [start] completed. */
    val consumer: PremiumTopicConsumer get() {
        requireReady()
        return checkNotNull(processConsumer)
    }
}

/**
 * Registered by start() on Main. Each registration keeps its last delivered value and skips a repeat: ON_START and ON_STOP
 * deliver true and false, and right after addObserver the current state is delivered too, so the current value arrives once
 * before observe() returns even when the lifecycle's own replay is held back by a re-entrant registration (S4 CUT-CC4b).
 */
internal class ProcessTopicForegroundStream(
    private val lifecycle: () -> Lifecycle = { ProcessLifecycleOwner.get().lifecycle }
) : TopicForegroundStream {
    override fun observe(onForeground: (Boolean) -> Unit) {
        val observed = lifecycle()
        var last: Boolean? = null
        val deliver = { value: Boolean ->
            if (last != value) {
                last = value
                onForeground(value)
            }
        }
        observed.addObserver(LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> deliver(true)
                Lifecycle.Event.ON_STOP -> deliver(false)
                else -> Unit
            }
        })
        deliver(observed.currentState.isAtLeast(Lifecycle.State.STARTED))
    }
}

/**
 * S4 CUT-CC4b: one owner start's graph, on Main (`cut_cc4b_agreed.r1.md` §2). [assemble] builds the parts and the starter
 * that owns the assembly's cleanup from then on, constructed right after the parts with nothing between them that can fail
 * (a builder that throws has cleaned up after itself). [bind], [onForeground] and [start]
 * forward to the starter. A recoverable failure (an Exception other than a cancellation) at any of them gives up the graph:
 * [abandon] marks it given up at once, so no later boundary reaches the starter, and secures one ATOMIC cleanup job on [main]
 * that, non-cancellably, first waits for the runtime's graph detachment whether or not the starter was bound, then abandons
 * the starter, which closes the assembly. A detach failure is kept suppressed on the cause, which is reported once when it
 * is a graph failure — an Exception other than a cancellation at a graph boundary; the starter reports
 * what it cleans up. A cancellation, or an Error, at a boundary secures the same cleanup and is rethrown. A topic failure the
 * owner rethrows secures the same cleanup and is not reported; with no graph built, it does nothing at all.
 */
private class ProcessGraphStartup(
    private val builder: ProcessGraphBuilder?,
    private val main: CoroutineScope,
    private val report: (Throwable) -> Unit,
    private val graphHost: MutableStateFlow<GraphScreenHost?>,
    private val newGraphHost: (CoroutineScope, (String) -> GraphV2ScreenStateHolder, (Throwable) -> Unit) -> GraphScreenHost,
    private val graphCutover: (() -> AppGraphCacheCutover)?
) {
    private val permit = LateBound<() -> TopicGraphRecoveryPermit?>("graph permit")
    private val seed = LateBound<String>("install seed")
    private var assembly: GraphRuntimeAssembly? = null
    private var parts: ProcessGraphParts? = null
    private var starter: ProcessGraphStarter? = null
    private var runtime: TopicRuntime? = null
    private var abandoned = false
    // S7-c F1: written once on Main when the graph is installed; nothing after that write gives the graph up.
    @Volatile private var installedAssembly: GraphRuntimeAssembly? = null
    private var settlementOwners: SettlementGraphOwners? = null

    val sink: TopicGraphSink get() = assembly?.sink ?: DormantTopicGraphSink
    val grants: TopicGrantSink? get() = assembly?.fences
    val krxGraphIngress: KrxGraphIngress get() = assembly?.krxGraphIngress ?: KrxGraphIngress.NONE

    /** S7-c F1: the installed graph's bridge fence, read fresh; null before installation and for good after a give-up. */
    fun installedFence(): TopicSessionFence? = installedAssembly?.fences?.current?.invoke()

    fun settlementSession(): SettlementOwner<TopicSessionCoordinator> =
        runtime?.let { SettlementOwner.Installed(it.ownedSession) } ?: SettlementOwner.Unconfirmed

    fun settlementGraph(dispatcher: CoroutineDispatcher): SettlementOwner<SettlementGraphOwners> {
        // A builder that throws has cleaned up after itself, and the give-up closes creation: nothing of the graph exists.
        if (builder == null || (abandoned && assembly == null && starter == null)) return SettlementOwner.ClosedAndAbsent
        val installed = installedAssembly ?: return SettlementOwner.Unconfirmed
        val owners = settlementOwners ?: SettlementGraphOwners(
            installed, checkNotNull(graphHost.value)::retirementHolders, dispatcher
        ).also { settlementOwners = it }
        return SettlementOwner.Installed(owners)
    }

    fun assemble() = guard {
        val built = builder?.build(permit, seed, { starter?.timeEventTarget?.invoke() }, checkNotNull(main.coroutineContext[Job]))
            ?: return@guard
        assembly = built.assembly
        parts = built
        starter = ProcessGraphStarter(built.assembly, built.seeds, seed, permit, main, report = report)
    }

    fun bind(runtime: TopicRuntime) {
        this.runtime = runtime
        guard {
            starter?.bindRuntime(runtime.graphRecoveryPermit, runtime.graphRecoveryPermitRevisions, runtime::detachGraph)
        }
    }

    /** After the graph is given up the starter, finished, forwards nothing. */
    fun onForeground(foreground: Boolean) {
        starter?.onForeground(foreground)
    }

    /**
     * Starts the graph, then waits on [main] for its outcome: installs the screen host after the publication, and ends with
     * nothing installed when the graph was given up first (S4 CUT-CC5-2).
     */
    fun start() = guard {
        val starter = starter ?: return@guard
        starter.start()
        main.launch {
            try {
                // A graph given up before its publication ends this waiter with nothing installed.
                starter.awaitOutcome() ?: return@launch
            } catch (cancelled: CancellationException) {
                // Only the owner's Main scope can cancel this; a publication it races still gets the terminal cleanup.
                withContext(NonCancellable) { starter.retire(cancelled) }
                throw cancelled
            }
            install(starter)
        }
    }

    /**
     * S4 CUT-CC5-2/CC5-4: on Main right after the graph's publication, with no suspension: the host, then the starter's time
     * events to it, then the graph cache migration resolved, then the host's publication, then the migration's readiness
     * marked and the migration launched. Making the host and resolving the migration are the steps that can fail, both before
     * the publication: nothing is published, the time events go back to a no-op, and nothing is marked or launched; the
     * starter's retirement then runs the terminal cleanup — the runtime's graph detachment, the permit collector ended and
     * waited for, the assembly closed and waited for — non-cancellably, reporting an Exception other than a cancellation once;
     * a cancellation or an Error is rethrown unreported.
     */
    private suspend fun install(starter: ProcessGraphStarter) {
        val runtime = checkNotNull(runtime)
        val parts = checkNotNull(parts)
        val cutover = try {
            val host = newGraphHost(main, { tab -> parts.newHolder(tab, runtime.display, runtime.focus, main) }, report)
            starter.timeEventTarget = host::onTimeEvent
            graphCutover?.invoke().also { graphHost.value = host }
        } catch (failure: Throwable) {
            starter.timeEventTarget = {}
            withContext(NonCancellable) { starter.retire(failure) }
            if (failure is CancellationException || failure !is Exception) throw failure
            return
        }
        // Past the publication the graph has succeeded: nothing here is undone as a graph failure.
        installedAssembly = checkNotNull(assembly)
        cutover?.markReadyAndLaunch()
    }

    /**
     * Gives up the graph; idempotent. The cleanup runs on [main] even if the scope is cancelled before it dispatches. Only a
     * [graphFailure] that is an Exception other than a cancellation is reported.
     */
    fun abandon(cause: Throwable, graphFailure: Boolean = true) {
        if (abandoned) return
        abandoned = true
        val runtime = runtime
        // The starter is constructed right after the parts with nothing in between that can fail, so an assembly always has one.
        val starter = starter ?: run {
            // Nothing of the graph was built: nothing to detach (no graph connection was installed) or close.
            if (graphFailure && cause is Exception && cause !is CancellationException) runCatching { report(cause) }
            return
        }
        main.launch(start = CoroutineStart.ATOMIC) {
            withContext(NonCancellable) {
                runtime?.let { r -> runCatching { r.detachGraph() }.exceptionOrNull()?.let { cause.addSuppressed(it) } }
                starter.abandon(cause, report = graphFailure)
            }
        }
    }

    private inline fun guard(block: () -> Unit) {
        if (abandoned) return
        try {
            block()
        } catch (failure: Throwable) {
            abandon(failure)
            if (failure is CancellationException || failure !is Exception) throw failure
        }
    }
}
