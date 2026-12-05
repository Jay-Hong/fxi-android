package com.jay.fxi

import com.jay.fxi.data.entitlements.control.SealSourceTripwire
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * P3i-6b D11. The S6 scenes were accepted without a restart coordinator, and the probe that builds them is frozen
 * evidence (O42 binds its bytes), so a scene's coordinator is built on the scene's real store with none. The product
 * cannot do that: its one coordinator is built where the restart coordinator is a dependency that cannot be absent.
 *
 * Raw-source trip-wires, not a Kotlin parser. They fix where the product builds its coordinator and with what, that no
 * scene builder wraps a scene's store, and who asks for the restart composition. What the rig's coordinator was actually
 * built with is checked when the rig is built, in [com.jay.fxi.data.remote.S6Krx4Rig].
 */
class S6SceneStoreStructureLockTest {

    private val module = "main/java/com/jay/fxi/di/EntitlementsModule.kt"
    private val probe = "test/java/com/jay/fxi/S6Krx4HeadProbe.kt"
    private val rig = "test/java/com/jay/fxi/data/remote/S6Krx4Rig.kt"
    private val k1x = "test/java/com/jay/fxi/data/remote/S6KrxK1xFollowupHostContractTest.kt"
    private val benchmark = "testS5Benchmark/java/com/jay/fxi/s5fixture/S6FixtureSessionBridge.kt"
    private val composition = "test/java/com/jay/fxi/di/SettlementRealOwnerContractTest.kt"
    private val self = "test/java/com/jay/fxi/S6SceneStoreStructureLockTest.kt"

    /** Every Kotlin file of every source set, by its path under `app/src`. This file is left out. */
    private val all: Map<String, String> = run {
        val root = SealSourceTripwire.locate(File(checkNotNull(System.getProperty("user.dir"))))
        val sets = root.listFiles().orEmpty().filter { it.isDirectory }
        sets.flatMap { set -> listOf(File(set, "java"), File(set, "kotlin")) }.filter { it.isDirectory }
            .flatMap { dir -> dir.walkTopDown().filter { it.isFile && it.extension in setOf("kt", "java") }.toList() }
            .associate { it.relativeTo(root).invariantSeparatorsPath to it.readText() }
            .filterKeys { it != self }
            .also { check(listOf(module, probe, rig, k1x, benchmark, composition).all(it::containsKey)) { "premise: the sources were read" } }
    }

    /** The source sets that are compiled into an app, and the ones that only test it. */
    private val product = all.filterKeys { !it.startsWith("test") && !it.startsWith("androidTest/") }
    private val tests = all - product.keys

    /** The files that build a scene's coordinator. */
    private val builders = tests.filterValues { "S64HeadPacFactory" in it || "S64HeadParts" in it }

    /** The trimmed lines that contain [text], by file, in file order. */
    private fun lines(text: String, among: Map<String, String>): Map<String, List<String>> =
        among.mapValues { (_, source) -> source.lines().map { it.trim() }.filter { text in it } }.filterValues { it.isNotEmpty() }

    @Test fun D11_theProductBuildsItsOneCoordinatorWithARestartCoordinatorThatCannotBeAbsent() {
        assertEquals("premise: the product and the test source sets are both read", setOf(true, false),
            all.keys.map { it in product }.toSet())
        assertEquals(mapOf(module to listOf(
            "internal fun providePremiumAccessCoordinator(",
            "): PremiumAccessCoordinator = PremiumAccessCoordinator("
        )), lines("PremiumAccessCoordinator(", product))
        val construction = Regex("""\bPremiumAccessCoordinator\s*\(|::\s*PremiumAccessCoordinator\b|\bPremiumAccessCoordinator\s+as\b|""" +
            """\btypealias\s+\w+\s*=\s*(?:[\w.]+\.)?PremiumAccessCoordinator\b""")
        assertEquals("the product constructs, references or aliases the coordinator once", mapOf(module to 1),
            product.mapValues { (_, s) -> construction.findAll(PostS6ApprovedDelta.codeWithoutLiterals(s)).count() }
                .filterValues { it > 0 })
        check(Regex("""\brestart\s*=\s*restart\s*,?\s*\)""").containsMatchIn(
            PostS6ApprovedDelta.codeWithoutLiterals(product.getValue(module)))) { "the module hands its restart coordinator as is" }
        assertEquals(listOf("restart: AccessRestartCoordinator", "restart = restart"),
            lines("restart", product.filterKeys { it == module }).getValue(module)
                .filterNot { it.startsWith("//") || it.startsWith("*") })
    }

    @Test fun D11_noSceneBuilderWrapsAScenesStoreButTheLoadGate() {
        assertEquals(setOf(probe, rig, k1x, benchmark), builders.keys)
        assertEquals(mapOf(k1x to listOf(
            "lateinit var loads: K1jLoadGate",
            "loads = K1jLoadGate(p.store)",
            "private class K1jLoadGate(private val delegate: AccessEpochStore) : AccessEpochStore by delegate {"
        )), lines("K1jLoadGate", tests))
        assertEquals(mapOf(
            k1x to listOf("private class K1jLoadGate(private val delegate: AccessEpochStore) : AccessEpochStore by delegate {")
        ), lines("AccessEpochStore by", builders))
        for (path in listOf(rig, benchmark)) {
            val code = PostS6ApprovedDelta.codeWithoutLiterals(builders.getValue(path))
            // Patterns, not literals: the contest wiring lock (KW15) reads the factory's call text in any test source as a call.
            check(Regex("""krxBetaPac\(p\.source,\s*p\.store,""").containsMatchIn(code) &&
                Regex("""PremiumAccessCoordinator\(source = p\.source,\s*store = p\.store,""").containsMatchIn(code)) {
                "$path builds its coordinators on the scene's own store"
            }
        }
        check(Regex("""krxBetaPac\(source,\s*loads,\s*p\.purger,\s*p\.purger,\s*p\.scope,\s*p\.clock,\s*\{\s*p\.source\.liveFence\s*\},\s*p\.orders\s*\)""")
            .containsMatchIn(builders.getValue(k1x))) { "the load gate's host hands its coordinator the gate and nothing else" }
    }

    @Test fun D11_onlyTheRigMakesARestartCoordinatorAndOnlyWhenAsked() {
        // The probe, the load gate's host and the benchmark bridge hand their coordinators none.
        assertEquals(mapOf(rig to listOf(
            "private fun s64Restart(p: com.jay.fxi.S64HeadParts, purge: S64LatePurge) = AccessRestartCoordinator(p.store, purge, { false },"
        )), lines("AccessRestartCoordinator(", builders))
        assertEquals(mapOf(rig to listOf(
            "val restart = if (restores) s64Restart(p, S64LatePurge(p.store).also { purge = it }) else null",
            "{ p.source.liveFence }, p.orders, restart = restart).also { beta = it }.coordinator",
            "jitter = ProbeJitter.None, krxContest = KrxContestSwitch.OFF, restart = restart)"
        )), lines("restart =", builders))
    }

    @Test fun D11_onlyTheRestartCompositionAsksAndTheRigChecksWhatItGot() {
        assertEquals("every rig is built with these arguments", mapOf(
            composition to listOf("""test, "B6_REAL_OWNER", sub, restores = true"""),
            rig to listOf("this, id, subcase, on, tab, worker"),
            "test/java/com/jay/fxi/data/remote/KrxWsReceiptRetirementContractTest.kt" to
                listOf("user", "kept", "capability").map { """this, "B6_RECEIPT", "$it"""" }
        ), tests.mapValues { (_, source) ->
            Regex("""\bS6Krx4Rig\s*\(([^()]*)\)""").findAll(PostS6ApprovedDelta.codeAndStrings(source))
                .map { it.groupValues[1].replace(Regex("""\s+"""), " ").trim() }
                .filterNot { it.startsWith("test: TestScope,") }.toList()
        }.filterValues { it.isNotEmpty() })
        // The default is the scene's: a rig asks for the restart composition by name or does not get it.
        assertEquals(mapOf(rig to listOf("restores: Boolean = false) : AutoCloseable {")), lines("restores: Boolean =", tests))
        // The cutover acceptance's RT01 rows (S10-9 L2) check that their production-composition issuer has one.
        assertEquals(mapOf(
            rig to listOf("check(world.pac.restoresControl == restores) {"),
            composition to listOf(
                "assertTrue(\"premise: this coordinator is on the real store, with a restart coordinator\", rig.pac.restoresControl)"),
            "test/java/com/jay/fxi/budget/PremiumGraphCutoverAcceptanceTest.kt" to List(4) {
                "assertTrue(\"\$label premise: the issuer has the restart coordinator\", rig.coordinator.restoresControl)"
            }
        ), lines("restoresControl", tests))
    }
}
