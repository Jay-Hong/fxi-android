package com.jay.fxi.ui.free

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.jay.fxi.PostS6ApprovedDelta
import com.jay.fxi.data.auth.AccessOrderSequence
import com.jay.fxi.data.auth.AuthFenceStream
import com.jay.fxi.data.auth.AuthIdentity
import com.jay.fxi.data.auth.AuthIdentityFence
import com.jay.fxi.data.auth.AuthSnapshot
import com.jay.fxi.data.auth.AuthTokenProvider
import com.jay.fxi.data.auth.AuthTokenSource
import com.jay.fxi.data.entitlements.AuthUidStream
import com.jay.fxi.data.entitlements.SnapshotTopicUseAuthority
import com.jay.fxi.data.entitlements.TopicAccessSnapshot
import com.jay.fxi.data.free.AuthenticatedFreeSnapshotService
import com.jay.fxi.data.free.FreeSnapshotScheduler
import com.jay.fxi.data.graph.GraphKey
import com.jay.fxi.data.graph.GraphOwnerSource
import com.jay.fxi.data.graph.GraphRecorder
import com.jay.fxi.data.graph.GraphRuntimeAssembly
import com.jay.fxi.data.graph.GraphTopicInputConsumer
import com.jay.fxi.data.graph.GraphV2Fetching
import com.jay.fxi.data.local.FreeTabStore
import com.jay.fxi.data.local.FreeVisibleSeriesStore
import com.jay.fxi.data.local.RateRowPreferenceStore
import com.jay.fxi.di.FreeSnapshotSchedulerModule
import com.jay.fxi.domain.model.FreeGraph
import com.jay.fxi.domain.model.FreeGraphPoint
import com.jay.fxi.domain.model.FreeGraphSeries
import com.jay.fxi.domain.model.FreeRate
import com.jay.fxi.domain.model.FreeSnapshot
import com.jay.fxi.domain.model.FreeTab
import com.jay.fxi.domain.model.RateRowList
import com.jay.fxi.domain.model.RateRowPreference
import com.jay.fxi.domain.repository.FreeSnapshotFetching
import com.jay.fxi.time.SystemAppClock
import com.jay.fxi.ui.graph.LinePoint
import java.io.File
import java.lang.reflect.AnnotatedElement
import java.lang.reflect.Constructor
import java.lang.reflect.Modifier
import java.util.zip.ZipFile
import javax.inject.Inject
import javax.inject.Provider
import javax.inject.Singleton
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.datetime.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * S4-4a T25 assembly (iOS `:273`, design `s44a_design.astra.r1` §5): the free route takes its graph data only from the snapshot
 * scheduler. FreeSnapshotViewModelTest u3/u4 hold the behaviour with a VM they build by hand; this test holds the wiring the
 * app actually assembles, in one check of three connections.
 *
 * This test covers the three wiring connections in design §5. It checks the reviewed route and its
 * collector, the injected VM's retained scheduler state and activity callbacks, and the graph data
 * it publishes for one bound user and active selection. It also checks the provider's scheduler
 * inputs and outgoing references from the four free supply roots up to the documented process boundary.
 * The live-side control checks recorder construction ownership in the indexed main output and recorder
 * identity in the coordinator and sink of the two dormant assemblies described below. Behaviour tests
 * own event delivery, seed reads, presentation across other states and selections, and fetch counts.
 * External callback registration, writers of shared state and other assembly input combinations are
 * outside this check. This test pins the reviewed route, VM, application and both free snapshot DI modules.
 *
 * 1. The reviewed route bytes fix which VM supplies the collected state. Among the route's constant-pool
 *    member references whose member name contains `collectAsState`, the set is exactly the singleton
 *    containing Compose's expected StateFlow collector reference. Across all supply classes, no matching
 *    reference has an owner in the indexed main output. Hilt's generated BindsModule must declare one
 *    method taking this VM and returning ViewModel. Reflection checks the injected constructor's resolved
 *    generic parameter types. The source check matches the reviewed delegation. The VM and its superclass chain
 *    must have no declared fields or methods annotated with javax.inject.Inject or jakarta.inject.Inject.
 *    This leaves Dagger no VM members to inject after construction. The test directly calls the constructor
 *    used by the Hilt binding with fixture inputs and checks the retained readState and both activity callbacks
 *    against the supplied scheduler. As the route does, it subscribes to uiState before binding u1. Binding
 *    reads the injected identity and connects the fence feed. The subscription must receive the key
 *    used for activation, then the scheduler's fresh USD snapshot for u1 with its graph observation.
 * 2. The reviewed application bytes fix the unqualified scheduler request and its start call. The final VM
 *    digest fixes the javax.inject.Inject constructor, its unqualified scheduler parameter and its delegation.
 *    The reviewed scheduler module installs the unqualified provider in SingletonComponent. Reflection checks
 *    the provider's @Singleton annotation. In the production Hilt hierarchy, the app and VM requests therefore
 *    resolve to one scheduler per SingletonComponent instance.
 *    The provider passes the fetcher, uid stream, token fence and install seed to the scheduler. The reviewed data module
 *    bytes fix the unqualified FreeSnapshotFetching binding to AuthenticatedFreeSnapshotService in SingletonComponent.
 *    Reflection checks that this service class is final, so the binding cannot supply a subclass with a different fetch.
 *    Replacing the AuthenticatedApiClient or FreeSnapshotSanitizer input binding, or using an explicit provider to
 *    construct the service itself with those inputs, is outside this wiring check.
 *    From the route, VM and both free snapshot DI modules, the walk follows class entries and decoded type names in the main
 *    output. Outside the process boundary, missing `com/jay/fxi/` class entries fail and other missing names in that namespace
 *    must be main typealiases. Supply classes must be free of the listed live graph names. At the entry file they may name only its
 *    admission predicate as a member, and may name no nested class. Its reviewed source bytes fix the predicate and
 *    file initialization.
 *    The walk follows outgoing class references. Reading a callback or shared mutable state does not by itself
 *    lead the walk to the code that registered the callback or wrote the state.
 * 3. In the indexed main output, GraphRuntimeAssembly is the only class with a member reference to
 *    the GraphRecorder constructor. The test builds two dormant assemblies, one with default callbacks
 *    and one with explicit recoveryPermit and timeEvent functions. In each assembly the coordinator and
 *    sink must each have at least one matching declared instance field. A field matches if its declared
 *    type is assignable to GraphTopicInputConsumer or its value is a GraphRecorder. Every matching field
 *    must hold that assembly's recorder by identity. The same byte reader sees the live graph types in
 *    the positive controls.
 *
 * Source spelling checks strip comments and string literals. Source digests cover the original bytes.
 */
class FreeSnapshotWiringContractTest {

    @Test
    fun freeRouteUsesOnlyTheSnapshotSchedulerForGraphData() {
        // 1. route -> Hilt VM -> scheduler
        val routeBytes = File(MAIN + "ui/free/FreeSnapshotRoute.kt").readBytes()
        assertEquals("the reviewed route collects uiState from the Hilt VM",
            "296eea13245bead6497602a3085282058776d8e86d0a4a028238ea6fd09903cf",
            PostS6ApprovedDelta.sha(routeBytes))
        val route = strip(routeBytes.toString(Charsets.UTF_8))
        assertTrue("the route reads the Hilt VM", "val viewModel: FreeSnapshotViewModel = hiltViewModel()" in route)
        assertTrue("the route collects that VM's uiState", "viewModel.uiState.collectAsState()" in route)
        val vmClass = FreeSnapshotViewModel::class.java
        val hiltBindingCount = try {
            Class.forName(
                "com.jay.fxi.ui.free.FreeSnapshotViewModel_HiltModules\$BindsModule",
                false,
                vmClass.classLoader
            ).declaredMethods.count { method ->
                method.parameterTypes.toList() == listOf(vmClass) && method.returnType == ViewModel::class.java
            }
        } catch (_: ClassNotFoundException) {
            0
        }
        assertEquals("Hilt generates one ViewModel binding for FreeSnapshotViewModel", 1, hiltBindingCount)
        val inject = FreeSnapshotViewModel::class.java.declaredConstructors.filter { it.isAnnotationPresent(Inject::class.java) }
        assertEquals("one @Inject constructor", 1, inject.size)
        val injectedConstructor = inject.single()
        assertEquals(
            "the @Inject constructor's resolved parameter types",
            listOf(
                "com.jay.fxi.data.free.FreeSnapshotScheduler",
                "com.jay.fxi.data.local.FreeTabStore",
                "com.jay.fxi.data.local.FreeVisibleSeriesStore",
                "com.jay.fxi.data.local.RateRowPreferenceStore",
                "javax.inject.Provider<com.jay.fxi.data.auth.AuthTokenProvider>",
                "javax.inject.Provider<com.jay.fxi.ui.free.FreeSettingsFenceFeed>"
            ),
            injectedConstructor.genericParameterTypes.map { it.typeName }
        )
        val vmBytes = File(MAIN + "ui/free/FreeSnapshotViewModel.kt").readBytes()
        val vm = strip(vmBytes.toString(Charsets.UTF_8)).replace(Regex("""\s+"""), " ")
        val delegation = Regex("""@Inject internal constructor\(([^)]*)\) : this\(\s*scheduler\.readState,\s*(?:com\.jay\.fxi\.ui\.free\.)?FreeSnapshotActivityCoordinator\(scheduler::onActivated, scheduler::onDeactivated\),\s*tabStore,\s*seriesStore,\s*rowStore,""")
        val delegations = delegation.findAll(vm).toList()
        assertEquals("graph data and activation are delegated from the scheduler, once", 1, delegations.size)
        val schedulerParameter = delegations.single().groupValues[1].substringBefore(',')
        assertTrue("the injected VM requests the unqualified scheduler", '@' !in schedulerParameter)
        assertNoInjectedVmMembers(vmClass)
        assertInjectedSchedulerWiring(injectedConstructor)

        // 2. provider -> scheduler from the snapshot sources; nothing of the live graph path is reachable
        val provider = FreeSnapshotSchedulerModule::class.java.declaredMethods.filter { it.name.startsWith("provideFreeSnapshotScheduler") }
        assertEquals("one scheduler provider", 1, provider.size)
        assertEquals("the scheduler provider's inputs", listOf(
            "com.jay.fxi.domain.repository.FreeSnapshotFetching",
            "com.jay.fxi.data.entitlements.AuthUidStream",
            "com.jay.fxi.data.auth.AuthTokenProvider",
            "com.jay.fxi.data.free.InstallSeedSource"
        ), provider.single().genericParameterTypes.map { it.typeName })
        assertEquals("it provides the scheduler", "com.jay.fxi.data.free.FreeSnapshotScheduler", provider.single().returnType.name)
        assertTrue("the app and VM share the @Singleton scheduler provider",
            provider.single().isAnnotationPresent(Singleton::class.java))
        val moduleBytes = File(MAIN + "di/FreeSnapshotSchedulerModule.kt").readBytes()
        assertEquals("the reviewed module installs the unqualified scheduler provider in SingletonComponent",
            "57327c0d28b9de67659999abde44245692a7aa8e035e76bc43ff8e04df79addc",
            PostS6ApprovedDelta.sha(moduleBytes))
        val factory = strip(moduleBytes.toString(Charsets.UTF_8)).replace(Regex("""\s+"""), " ")
        assertTrue("the provider passes the snapshot fetcher, uid stream and token fence to the scheduler",
            "= FreeSnapshotScheduler( fetcher = fetcher, uidStream = uidStream, authFence = tokenProvider::currentIdentityFence," in factory)
        assertTrue("the provider passes the install seed to the scheduler",
            Regex("""installId = freeSchedulerInstallId\(seeds\)\s*,?\s*\)""").containsMatchIn(factory))
        val dataModuleBytes = File(MAIN + "di/FreeSnapshotDataModule.kt").readBytes()
        assertEquals("the reviewed data module binds the unqualified fetcher to the authenticated service in SingletonComponent",
            "f6770732d1bdb87b169ecf21e6d4854695ccd1d16bf8a6211d98b90259c69445",
            PostS6ApprovedDelta.sha(dataModuleBytes))
        val binding = strip(dataModuleBytes.toString(Charsets.UTF_8)).replace(Regex("""\s+"""), " ")
        assertTrue("Hilt binds the authenticated snapshot fetcher",
            "@Binds @Singleton abstract fun bindFreeSnapshotFetching(service: AuthenticatedFreeSnapshotService): FreeSnapshotFetching" in binding)
        assertTrue("the authenticated snapshot service bound as the fetcher must be final",
            Modifier.isFinal(AuthenticatedFreeSnapshotService::class.java.modifiers))
        val main = mainClasses(location(FreeSnapshotViewModel::class.java))
        val walk = reachableClasses(main, listOf(
            "com/jay/fxi/ui/free/FreeSnapshotRouteKt", "com/jay/fxi/ui/free/FreeSnapshotViewModel",
            "com/jay/fxi/di/FreeSnapshotSchedulerModule", "com/jay/fxi/di/FreeSnapshotDataModule"
        ))
        val supply = walk.classes
        assertEquals("every app name the walk finds without a class file is a typealias declared in main sources",
            emptyList<String>(), (walk.unresolved - mainTypealiases()).toList())
        assertTrue("premise: the walk follows a class name outside [A-Za-z0-9_\$/] (a Compose lambda's `-`)",
            supply.any { !Regex("""[A-Za-z0-9_$/]+""").matches(it) })
        assertTrue("premise: the walk follows the VM and the provider into the scheduler, its activation and its fetcher",
            listOf("com/jay/fxi/data/free/FreeSnapshotScheduler", "com/jay/fxi/ui/free/FreeSnapshotActivityCoordinator",
                "com/jay/fxi/data/free/AuthenticatedFreeSnapshotService").all { it in supply })
        assertTrue("premise: the walk leaves the free packages (the fetcher's interface) and stops at the process boundary",
            "com/jay/fxi/domain/repository/FreeSnapshotFetching" in supply && PROCESS_BOUNDARY !in supply)
        assertEquals("the supply classes enter the process entry file only through its admission predicate",
            setOf("$PROCESS_BOUNDARY.shouldStartAppOwnedServices(ZZ)Z"),
            supply.flatMap { name -> constantPool(main.getValue(name)).memberRefs.filter { it.substringBefore('.').substringBefore('$') == PROCESS_BOUNDARY } }.toSet())
        assertEquals("no supply class names a class nested in the process entry file", emptyList<String>(),
            supply.filter { name -> appNames(constantPool(main.getValue(name)), main.keys).any { it.startsWith("$PROCESS_BOUNDARY\$") } })
        assertEquals(
            "the process entry source retains the reviewed admission predicate and has no file-class initializer",
            "241a290d6378459597a91e6d06ef83086ff2b035c9e25c568ff562557d6849f7",
            PostS6ApprovedDelta.sha(File(MAIN + "FXiApplication.kt").readBytes())
        )
        report("supply_classes.txt" to supply.sorted())
        assertEquals("free route and graph data supply classes naming the live graph path", emptyList<String>(),
            supply.filter { name ->
                val text = classText(main, name)
                LIVE_PATH_NAMES.any { it in text }
            }.sorted())
        val collects = supply.associateWith { name ->
            constantPool(main.getValue(name)).memberRefs.filter { "collectAsState" in it.substringAfter('.').substringBefore('(') }.toSet()
        }
        assertEquals("the route's `collectAsState` is Compose's StateFlow collector", setOf(COMPOSE_COLLECT_AS_STATE),
            collects.getValue("com/jay/fxi/ui/free/FreeSnapshotRouteKt"))
        assertEquals("no supply class calls an app function named like `collectAsState`", emptyList<String>(),
            collects.flatMap { (name, refs) -> refs.filter { it.substringBefore('.') in main }.map { "$name: $it" } })

        // 3. positive control: the recorder is made in the runtime assembly and shared by its coordinator and sink
        val constructorOwners = main.filterValues { bytes ->
            constantPool(bytes).memberRefs.any { it.startsWith("com/jay/fxi/data/graph/GraphRecorder.<init>(") }
        }.keys.sorted()
        assertEquals("the production recorder is constructed only in the runtime assembly, however the source spells it",
            listOf("com/jay/fxi/data/graph/GraphRuntimeAssembly"), constructorOwners)
        assertAssemblyRecorderSharing()
        val assemblyText = classText(main, "com/jay/fxi/data/graph/GraphRuntimeAssembly")
        assertTrue("positive control: the same reader sees the recorder, its sink and the coordinator in the assembly",
            listOf("com/jay/fxi/data/graph/GraphRecorder", "com/jay/fxi/data/graph/GraphRecorderTopicSink",
                "com/jay/fxi/data/graph/GraphV2RequestCoordinator").all { it in assemblyText })
        assertTrue("positive control: the production process graph builder implements the listed interface and builds the assembly",
            classText(main, "com/jay/fxi/data/graph/AppProcessGraphBuilder").let {
                "com/jay/fxi/data/graph/ProcessGraphBuilder" in it && "com/jay/fxi/data/graph/GraphRuntimeAssembly" in it
            })
        assertEquals("the reviewed VM requests the unqualified scheduler in its injected constructor",
            "5e6b8b519aa69a6633a44d3f8890d67fe9993732392975c59d697bb99256bce3",
            PostS6ApprovedDelta.sha(vmBytes))
    }

    private fun assertNoInjectedVmMembers(vmClass: Class<*>) {
        fun hasInject(member: AnnotatedElement): Boolean = member.declaredAnnotations.any {
            val name = it.annotationClass.java.name
            name == "javax.inject.Inject" || name == "jakarta.inject.Inject"
        }

        val sites = mutableListOf<String>()
        for (owner in generateSequence<Class<*>>(vmClass) { it.superclass }) {
            for (field in owner.declaredFields.filter(::hasInject)) sites.add("${owner.name}.${field.name}")
            for (method in owner.declaredMethods.filter(::hasInject)) sites.add("${owner.name}.${method.name}()")
        }
        assertEquals("Dagger has no VM members to inject after construction", emptyList<String>(), sites.sorted())
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    private fun assertInjectedSchedulerWiring(injectedConstructor: Constructor<*>) = runTest {
        val main = StandardTestDispatcher(testScheduler)
        val scope = CoroutineScope(SupervisorJob(coroutineContext.job) + main)
        Dispatchers.setMain(main)
        try {
            val owner = AuthIdentityFence("u1", 1L)
            var identityRead = false
            val source = object : AuthTokenSource {
                override fun currentIdentity(): AuthIdentity {
                    identityRead = true
                    return owner.identity
                }

                override suspend fun fetchToken(identity: AuthIdentity, forceRefresh: Boolean): String =
                    error("binding the VM requested a credential")
            }
            val tokens = AuthTokenProvider(source, processScope = scope, orders = AccessOrderSequence())
            var fenceObserved = false
            val feed = FreeSettingsFenceFeed(AuthFenceStream { fenceObserved = true })

            val basis = Instant.parse("2026-09-06T02:30:00Z")
            val point = FreeGraphPoint(basis, 1432.75, null, null)
            val series = FreeGraphSeries("investing.usd", listOf(point))
            val snapshot = FreeSnapshot(
                tab = "usd", period = FreeSnapshotUiState.DEFAULT_PERIOD,
                asOf = basis, generatedAt = basis, refreshNotBefore = basis + 1.hours,
                rate = FreeRate.Flat("usd-krw", emptyList()), graph = FreeGraph(null, listOf(series))
            )
            val scheduler = FreeSnapshotScheduler(
                fetcher = FreeSnapshotFetching { tab, period ->
                    // Other periods can warm in the background. Only the selected key receives data.
                    if (tab == snapshot.tab && period == snapshot.period) snapshot else awaitCancellation()
                },
                uidStream = AuthUidStream { it(owner.uid) },
                authFence = { owner },
                scope = scope,
                clock = { basis },
                installId = { "test-install" }
            )
            val vm = injectedConstructor.newInstance(
                scheduler, ReadOnlyStores, ReadOnlyStores, ReadOnlyStores,
                Provider<AuthTokenProvider> { tokens }, Provider<FreeSettingsFenceFeed> { feed }
            ) as FreeSnapshotViewModel
            try {
                fun field(owner: Any, name: String): Any? =
                    owner.javaClass.getDeclaredField(name).apply { isAccessible = true }.get(owner)

                assertSame("the injected VM retains the scheduler's readState",
                    scheduler.readState, field(vm, "readState"))
                val coordinator = vm.activityCoordinator
                assertEquals("the injected VM activates the supplied scheduler",
                    scheduler::onActivated, field(coordinator, "onActivated"))
                assertEquals("the injected VM deactivates the supplied scheduler",
                    scheduler::onDeactivated, field(coordinator, "onDeactivated"))

                scheduler.start()
                var observed: FreeSnapshotUiState? = null
                scope.launch { vm.uiState.collect { observed = it } }
                testScheduler.runCurrent()
                assertNotNull("the route subscription receives its first state before bind", observed)

                vm.bind(owner.uid)
                testScheduler.runCurrent()
                assertTrue("binding reads the injected identity", identityRead)
                assertTrue("binding connects the injected fence feed", fenceObserved)
                val key = requireNotNull(observed?.forOwner(owner.uid)?.dataKey) {
                    "the pre-bind subscription must receive the bound owner's dataKey"
                }
                coordinator.update(owner.uid, key.tab, key.period, isForeground = true, isActive = true)
                testScheduler.runCurrent()

                val reads = scheduler.readState.value
                assertEquals(owner.uid, reads.uid)
                assertEquals("the scheduler received the fixture snapshot", snapshot, reads.entries[key]?.snapshot)
                val shown = requireNotNull(observed).forOwner(owner.uid)
                assertEquals("the injected VM shows the scheduler's fresh snapshot",
                    FreeSnapshotAvailability.FRESH, shown.availability)
                assertEquals("the injected VM shows the snapshot's graph observation",
                    LinePoint(point.timestamp, point.rate), shown.graph?.bySeries?.get(series.seriesId)?.lastObservation)
            } finally {
                try {
                    vm.activityCoordinator.dispose()
                } finally {
                    vm.viewModelScope.coroutineContext.job.cancelAndJoin()
                }
            }
        } finally {
            try {
                scope.coroutineContext.job.cancelAndJoin()
            } finally {
                Dispatchers.resetMain()
            }
        }
    }

    private object ReadOnlyStores : FreeTabStore, FreeVisibleSeriesStore, RateRowPreferenceStore {
        override suspend fun lastTab(uid: String): FreeTab = FreeTab.USD
        override suspend fun visibleSeries(uid: String): Map<FreeTab, Set<String>> = emptyMap()
        override suspend fun preferences(uid: String): Map<RateRowList, RateRowPreference> = emptyMap()

        override suspend fun remember(uid: String, tab: FreeTab): Unit = unexpectedWrite()
        override suspend fun remember(uid: String, tab: FreeTab, seriesIds: Set<String>): Unit = unexpectedWrite()
        override suspend fun remember(uid: String, list: RateRowList, preference: RateRowPreference): Unit = unexpectedWrite()

        private fun unexpectedWrite(): Nothing = error("binding the VM wrote preferences")
    }

    /** Construct, inspect and close each dormant assembly on the same serial test dispatcher. */
    private fun assertAssemblyRecorderSharing() {
        val main = StandardTestDispatcher()
        runTest(main) {
            val snapshot = TopicAccessSnapshot.INITIAL
            val revisions = MutableStateFlow(snapshot.revision)
            val uses = SnapshotTopicUseAuthority { snapshot }
            val fetcher = object : GraphV2Fetching {
                override suspend fun catalog(owner: AuthSnapshot, useAdmitted: () -> Boolean): Nothing =
                    error("dormant assembly requested a catalog")

                override suspend fun tab(owner: AuthSnapshot, key: GraphKey, useAdmitted: () -> Boolean): Nothing =
                    error("dormant assembly requested a tab")
            }
            val owners = object : GraphOwnerSource {
                override fun currentIdentity(): AuthIdentityFence? = null
                override suspend fun capture(expected: AuthIdentityFence): Nothing = error("dormant assembly requested auth")
            }

            suspend fun checkSharing(assembly: GraphRuntimeAssembly, fixture: String) {
                try {
                    assertRecorderFields(assembly.coordinator, assembly.recorder, fixture)
                    assertRecorderFields(assembly.sink, assembly.recorder, fixture)
                } finally {
                    assembly.close()
                }
            }

            val defaultAssembly = GraphRuntimeAssembly(
                accessSnapshot = { snapshot },
                accessRevisions = revisions,
                liveIdentity = { null },
                uses = uses,
                protectedAdmission = { false },
                fetcher = fetcher,
                owners = owners,
                cachePorts = { null },
                main = main,
                parent = coroutineContext.job,
                clock = SystemAppClock,
                rateLimitJitter = { Duration.ZERO },
                onEventFailure = { throw it }
            )
            checkSharing(defaultAssembly, "default callbacks")

            val explicitAssembly = GraphRuntimeAssembly(
                accessSnapshot = { snapshot },
                accessRevisions = revisions,
                liveIdentity = { null },
                uses = uses,
                protectedAdmission = { false },
                fetcher = fetcher,
                owners = owners,
                cachePorts = { null },
                main = main,
                parent = coroutineContext.job,
                clock = SystemAppClock,
                rateLimitJitter = { Duration.ZERO },
                onEventFailure = { throw it },
                recoveryPermit = { null },
                timeEvent = {}
            )
            checkSharing(explicitAssembly, "explicit recoveryPermit and timeEvent")
        }
    }

    /** Check every matching declared instance field against this assembly's recorder by identity. */
    private fun assertRecorderFields(component: Any, expected: GraphRecorder, fixture: String) {
        val owner = component.javaClass
        val fields = owner.declaredFields.filterNot { Modifier.isStatic(it.modifiers) }
        val consumerType = GraphTopicInputConsumer::class.java
        var found = false
        for (field in fields) {
            field.isAccessible = true
            val value = field.get(component)
            if (consumerType.isAssignableFrom(field.type) || value is GraphRecorder) {
                assertSame("$fixture: ${owner.simpleName}.${field.name} shares the assembly recorder", expected, value)
                found = true
            }
        }
        assertTrue("$fixture: ${owner.simpleName} stores the assembly recorder", found)
    }

    private companion object {
        /**
         * Constant-pool names of the live graph path: the recorder (with its reducer, state, purge and sink), the runtime
         * assembly, the request coordinator, the process graph builder (the interface and its Hilt-constructed production
         * implementation, whose name does not share the interface's prefix) and the premium graph host, holder, presenter, live
         * projection and retirement port. A name is matched as a prefix, so nested and same-prefixed classes count too.
         */
        val LIVE_PATH_NAMES = listOf(
            "com/jay/fxi/data/graph/GraphRecorder", "com/jay/fxi/data/graph/GraphRuntimeAssembly",
            "com/jay/fxi/data/graph/GraphV2RequestCoordinator", "com/jay/fxi/data/graph/ProcessGraphBuilder",
            "com/jay/fxi/data/graph/AppProcessGraphBuilder",
            "com/jay/fxi/ui/premium/graph/GraphScreenHost", "com/jay/fxi/ui/premium/graph/GraphV2ScreenStateHolder",
            "com/jay/fxi/ui/premium/graph/GraphV2ScreenPresenter", "com/jay/fxi/ui/premium/graph/GraphV2LiveProjection",
            "com/jay/fxi/ui/premium/graph/GraphRuntimeRetirementPort"
        )

        // Preserve the missing-class and typealias checks even for names absent from the main output.
        private val PROJECT_NAME = Regex("""com/jay/fxi/[^.;\[<>()\s]+""")
        private val NAME_TOKEN = Regex("""[^.;\[<>()\s]+""")
        // Look ahead at each L, including inside a bound or immediately after a primitive parameter.
        private val OBJECT_TYPE = Regex("""(?=L([^.;\[<>]+)[.;<])""")

        /**
         * The process entry file (`FXiApplication.kt`'s top-level functions: the app-owned service start and the messaging
         * service's alert notification). Through it the messaging service, its alert refreshers and the topic runtime owner —
         * and from there the process graph builder — are reachable, as from any process root. The free VM reaches it through
         * the purge writer's process-start check (`PurgeWriterLifetime`), whose one reference into it is
         * `shouldStartAppOwnedServices(Boolean, Boolean)`; the test requires that to be the only member reference any supply
         * class makes into this file and pins the approved source bytes for the predicate and file initialization.
         */
        const val PROCESS_BOUNDARY = "com/jay/fxi/FXiApplicationKt"

        /** Compose's `StateFlow<T>.collectAsState()` as the compiled route calls it. */
        const val COMPOSE_COLLECT_AS_STATE = "androidx/compose/runtime/SnapshotStateKt.collectAsState(" +
            "Lkotlinx/coroutines/flow/StateFlow;Lkotlin/coroutines/CoroutineContext;Landroidx/compose/runtime/Composer;II)" +
            "Landroidx/compose/runtime/State;"

        /** Walk outgoing references backed by main class files, stopping at the process entry file and its nested names. */
        fun reachableClasses(main: Map<String, ByteArray>, roots: List<String>): Walk {
            val seen = linkedSetOf<String>()
            val unresolved = sortedSetOf<String>()
            val queue = ArrayDeque(roots)
            while (queue.isNotEmpty()) {
                val name = queue.removeFirst()
                if (!seen.add(name)) continue
                val pool = constantPool(main.getValue(name))
                for (ref in appNames(pool, main.keys)) {
                    if (ref.substringBefore('$') == PROCESS_BOUNDARY) continue
                    if (ref !in main) {
                        check(ref !in pool.classNames) {
                            "missing class file for $ref (CONSTANT_Class in $name)"
                        }
                        unresolved += ref
                    } else if (ref !in seen) {
                        queue.add(ref)
                    }
                }
            }
            return Walk(seen, unresolved)
        }

        class Walk(val classes: Set<String>, val unresolved: Set<String>)

        /** Take whole class entries (including array element types), name tokens and JVM object types in decoded
         * strings. Root membership identifies production classes. Keep project-namespace candidates for the missing-file check.
         */
        private fun appNames(pool: ConstantPool, main: Set<String>): Set<String> = buildSet {
            pool.classNames.filterTo(this) { it in main || it.startsWith("com/jay/fxi/") }
            for (text in pool.strings) {
                PROJECT_NAME.findAll(text).forEach { add(it.value) }
                NAME_TOKEN.findAll(text).map { it.value }.filterTo(this) { it in main }
                OBJECT_TYPE.findAll(text).map { it.groupValues[1] }.filterTo(this) { it in main }
            }
        }

        /** Returns `package/Name` entries for typealias declarations matched by the regex in `.kt` files under [MAIN]. */
        fun mainTypealiases(): Set<String> = mainCode().values.flatMapTo(mutableSetOf()) { text ->
            val pkg = Regex("""^\s*package\s+([\w.]+)""", RegexOption.MULTILINE).find(text)?.groupValues?.get(1).orEmpty()
            Regex("""\btypealias\s+(\w+)""").findAll(text).map { pkg.replace('.', '/') + "/" + it.groupValues[1] }.toList()
        }

        const val MAIN = "src/main/java/com/jay/fxi/"

        /** Index every class file in the VM's main output by its JVM internal name, for both directory and jar builds. */
        private fun mainClasses(root: File): Map<String, ByteArray> =
            if (root.isDirectory) {
                root.walkTopDown().filter { it.isFile && it.extension == "class" }.associate {
                    it.relativeTo(root).invariantSeparatorsPath.removeSuffix(".class") to it.readBytes()
                }
            } else ZipFile(root).use { zip ->
                zip.entries().asSequence().filter { !it.isDirectory && it.name.endsWith(".class") }.associate {
                    it.name.removeSuffix(".class") to zip.getInputStream(it).use { stream -> stream.readBytes() }
                }
            }

        /** A class file's bytes as Latin-1 text, so constant-pool UTF-8 names can be searched. */
        fun classText(main: Map<String, ByteArray>, name: String): String = String(main.getValue(name), Charsets.ISO_8859_1)

        /**
         * A class file's constant pool (JVMS §4.4): its decoded UTF-8 strings (`readUTF` reads modified UTF-8, so a name is read
         * whole), `owner.name descriptor` of every field, method and interface method reference, and the
         * classes its class entries name (an array entry by its element class). A method handle or an invokedynamic bootstrap
         * points at one of these references, so a function reference is listed as well as a call.
         */
        class ConstantPool(
            val strings: List<String>,
            val memberRefs: Set<String>,
            val classNames: Set<String>
        )

        fun constantPool(bytes: ByteArray): ConstantPool {
            val input = java.io.DataInputStream(bytes.inputStream())
            check(input.readInt() == 0xCAFEBABE.toInt()) { "not a class file" }
            input.readUnsignedShort(); input.readUnsignedShort()
            val count = input.readUnsignedShort()
            val utf8 = arrayOfNulls<String>(count)
            val classes = IntArray(count)
            val pairs = arrayOfNulls<IntArray>(count)
            val members = mutableListOf<Int>()
            var i = 1
            while (i < count) {
                when (val tag = input.readUnsignedByte()) {
                    1 -> utf8[i] = input.readUTF()
                    3, 4 -> input.readInt()
                    5, 6 -> { input.readLong(); i++ }
                    7 -> classes[i] = input.readUnsignedShort()
                    8, 16, 19, 20 -> input.readUnsignedShort()
                    9, 10, 11 -> { pairs[i] = intArrayOf(input.readUnsignedShort(), input.readUnsignedShort()); members += i }
                    12, 17, 18 -> pairs[i] = intArrayOf(input.readUnsignedShort(), input.readUnsignedShort())
                    15 -> { input.readUnsignedByte(); input.readUnsignedShort() }
                    else -> error("constant pool tag $tag at $i")
                }
                i++
            }
            val classNames = classes.asSequence()
                .filter { it != 0 }
                .map { checkNotNull(utf8[it]) }
                .mapNotNull { name ->
                    when {
                        !name.startsWith("[") -> name
                        name.endsWith(";") -> name.trimStart('[').removePrefix("L").removeSuffix(";")
                        else -> null // primitive array
                    }
                }
                .toSet()
            return ConstantPool(utf8.filterNotNull(), members.map { member ->
                val (owner, nameAndType) = checkNotNull(pairs[member])
                val (name, descriptor) = checkNotNull(pairs[nameAndType])
                "${utf8[classes[owner]]}.${utf8[name]}${utf8[descriptor]}"
            }.toSet(), classNames)
        }

        fun report(vararg files: Pair<String, List<String>>) {
            val out = File("build/free_snapshot_wiring_report")
            out.mkdirs()
            for ((name, lines) in files) File(out, name).writeText(lines.joinToString("\n") + "\n")
        }

        fun location(c: Class<*>): File = File(checkNotNull(c.protectionDomain?.codeSource).location.toURI())

        fun mainCode(): Map<String, String> = File(MAIN).walkTopDown().filter { it.isFile && it.extension == "kt" }
            .associate { it.relativeTo(File(MAIN)).invariantSeparatorsPath to strip(it.readText()) }

        /** Kotlin source with comments (nested block comments included) removed and string and char literals emptied. */
        fun strip(text: String): String {
            val out = StringBuilder()
            var i = 0
            while (i < text.length) {
                when {
                    text.startsWith("//", i) -> { while (i < text.length && text[i] != '\n') i++ }
                    text.startsWith("/*", i) -> {
                        var depth = 0
                        while (i < text.length) {
                            if (text.startsWith("/*", i)) { depth++; i += 2 }
                            else if (text.startsWith("*/", i)) { depth--; i += 2; if (depth == 0) break }
                            else i++
                        }
                    }
                    text.startsWith("\"\"\"", i) -> {
                        val end = text.indexOf("\"\"\"", i + 3)
                        i = if (end < 0) text.length else end + 3
                        while (i < text.length && text[i] == '"') i++
                        out.append("\"\"")
                    }
                    text[i] == '"' || text[i] == '\'' -> {
                        val quote = text[i]; i++
                        while (i < text.length && text[i] != quote) { if (text[i] == '\\') i++; i++ }
                        i++
                        out.append(quote).append(quote)
                    }
                    else -> { out.append(text[i]); i++ }
                }
            }
            return out.toString()
        }
    }
}
