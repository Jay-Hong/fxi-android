package com.jay.fxi.data.entitlements

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * S10-6 ②-B, the `/ordered` activation (decision `decision_android_ordered_scope.r1.md` §1–2): the main source set
 * constructs the account-deletion coordinator in one factory and provides it once, as an optional. The journey variant only
 * supplies fixture ports. Production orders on the server's `/ordered` route, signs out through the Firebase adapter, and has
 * no other account-deletion request: no general `deleteUser`, no legacy route.
 */
class AccountDeletionReleaseRoutingContractTest {
    private val src = File("src")
    private val module = "main/java/com/jay/fxi/di/AccountDeletionModule.kt"
    private val providesOptional =
        """@Provides(?:\s+@\w+)*\s+fun \w+\([^)]*\)\s*:\s*(?:java\.util\.)?Optional<(?:[\w.]+\.)?AccountDeletionCoordinator>"""

    /** Every Kotlin and Java file outside the test source sets, keyed by its path under src/, comments removed. */
    private fun production(): Map<String, String> = src.walkTopDown()
        .onEnter { it == src || it.parentFile != src || it.name !in setOf("test", "androidTest", "testProductionBindings", "testS5Benchmark") }
        .filter { it.isFile && (it.extension == "kt" || it.extension == "java") }
        .associate { file ->
            file.relativeTo(src).invariantSeparatorsPath to
                file.readText().replace(Regex("""/\*[\s\S]*?\*/"""), "").replace(Regex("""//[^\n]*"""), "")
        }

    private fun count(text: String, pattern: String) = Regex(pattern).findAll(text).count()

    @Test fun onlyTheMainFactoryConstructsTheCoordinator() {
        val sources = production()
        val declaration = "main/java/com/jay/fxi/data/entitlements/AccountDeletionCoordinator.kt"
        assertTrue("premise: the class is declared where expected",
            sources.getValue(declaration).contains("internal class AccountDeletionCoordinator("))
        val constructing = sources.filterKeys { it != declaration }
            .mapValues { (_, text) -> count(text, """\bAccountDeletionCoordinator\(""") }.filterValues { it > 0 }
        assertEquals(mapOf(module to 1), constructing)
    }

    @Test fun theApplicationGraphProvidesItOnceAsAnOptional() {
        val sources = production()
        assertEquals("one provider of the optional, in the module", mapOf(module to 1),
            sources.mapValues { (_, text) -> count(text, providesOptional) }.filterValues { it > 0 })
        assertEquals("no declared-only binding of it", emptySet<String>(), sources.filter { (_, text) ->
            Regex("""BindsOptionalOf\s+abstract fun accountDeletionCoordinator\(""").containsMatchIn(text)
        }.keys)
        // The empty branches return before the factory is touched; only the journey and the release build types reach it.
        val provider = sources.getValue(module).substringAfter("fun coordinator(").substringBefore("\n    }\n")
        val firstGet = provider.indexOf("factory.get()")
        assertTrue("premise: the provider reads the factory", firstGet > 0)
        assertTrue("D24 closed or the no-data benchmark: empty before the factory",
            provider.indexOf("if (!ReleaseAdmission.isOpen || BuildConfig.BENCHMARK_NO_DATA_MODE) return Optional.empty()") in 0 until firstGet)
        assertTrue("another build type: empty before the production factory call",
            provider.indexOf("if (BuildConfig.BUILD_TYPE !in RELEASE_BUILD_TYPES) return Optional.empty()") in 0 until
                provider.lastIndexOf("factory.get()"))
        assertTrue("the release build types",
            sources.getValue(module).contains("""private val RELEASE_BUILD_TYPES = setOf("release", "ciMinified")"""))
    }

    @Test fun theJourneySuppliesPortsOnly() {
        val journey = production().filterKeys { it.startsWith("e5dJourney/") }
        assertEquals("no journey provider of the coordinator", emptySet<String>(),
            journey.filter { (_, text) -> Regex(providesOptional).containsMatchIn(text) }.keys)
        assertEquals("one port-override provider", 1, count(
            journey.getValue("e5dJourney/java/com/jay/fxi/e5djourney/E5dJourneyDeletion.kt"),
            """@Provides(?:\s+@\w+)*\s+fun provideDeletionPortOverrides\("""))
    }

    @Test fun productionOrdersOnTheOrderedRouteAndHasNoOtherDeletionRequest() {
        val sources = production()
        val text = sources.getValue(module)
        assertEquals("the production ordering", 1, count(text,
            """DeletionServerOrdering \{ DeletionOrdering\(orderedServer = true, priorMutationsSettled = false\) \}"""))
        assertEquals("the production Firebase adapter", 1, count(text, """\bFirebaseDeletionAdapter\(firebase\.get\(\)\)"""))
        assertEquals("the attempt URL is the ordered route on the protected base", 1,
            count(text, """retrofit\.baseUrl\(\)\.resolve\(ORDERED_DELETE_PATH\)"""))
        val service = sources.getValue("main/java/com/jay/fxi/data/remote/AuthenticatedApiService.kt")
        assertTrue("the route", service.contains("""internal const val ORDERED_DELETE_PATH = "api/user/me/ordered""""))
        assertEquals("one DELETE of the account, on the ordered route", listOf("@DELETE(ORDERED_DELETE_PATH)"),
            Regex("""@DELETE\((?:ORDERED_DELETE_PATH|"api/user/me[^"]*")\)""").findAll(service).map { it.value }.toList())
        assertEquals("no general account deletion", emptyMap<String, Int>(),
            sources.mapValues { (_, t) -> count(t, """\bdeleteUser\(""") }.filterValues { it > 0 })
        assertEquals("the dedicated send is declared once and called by the coordinator only", mapOf(
            "main/java/com/jay/fxi/data/remote/AuthenticatedApiService.kt" to 1,
            "main/java/com/jay/fxi/data/entitlements/AccountDeletionCoordinator.kt" to 1
        ), sources.mapValues { (_, t) -> count(t, """\bdeleteUserForDeletion\(""") }.filterValues { it > 0 })
    }
}
