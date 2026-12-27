package com.jay.fxi.budget

import java.io.File
import org.junit.Assert.*
import org.junit.Test

/** 순수 선택·소스 구조만 확인한다. rig, 서버, D18 cycle은 만들지 않는다. */
class S64cA2StructureTest {
    private fun source(name: String) = File("src/test/java/com/jay/fxi/budget/$name.kt").readText()
    private fun ordered(text: String, vararg tokens: String) {
        var start = 0
        for (token in tokens) {
            val at = text.indexOf(token, start)
            assertTrue(token, at >= start)
            start = at + token.length
        }
    }

    @Test fun selectionIsClosed() {
        for (row in listOf("C03", "C04", "C12")) for (v in listOf("normal", "m008", "m009")) {
            val selected = runCatching { S64cA2Selection.parse("$row.$v") }
            if (row == "C04" || v == "normal") assertEquals(row to v, selected.getOrThrow())
            else assertTrue(selected.isFailure)
        }
        for (s in listOf("", "C05.normal", "C04", "C04.m008 ", "C04.m009.m008", "C04.other"))
            assertTrue(runCatching { S64cA2Selection.parse(s) }.isFailure)
        assertEquals(3, S64cA2Selection.sources.values.toSet().size)
    }

    @Test fun originalOracleAndCommonRelease() {
        val d = source("S64cI1D18")
        ordered(d, "cycles += it", "onA2Cycle?.invoke", "private fun oracle", "/settle-entry",
            "/recoveryBudgets", "gap(previous, c)", "/quiet-inventory-or-identity", "oracle(c)",
            "while (!c.settled())", "settledAt = c.completed", "c = cycle()", "quietCheck(previous, c",
            "val end = cycle()", "quietCheck(previous, end", "quietActualEnd = end.completed")
        val probe = source("S64cA2")
        val release = probe.substringAfter("fun complete(").substringBefore("fun sample(")
        ordered(release, "count == 2", "released = System.nanoTime()", "gates[1].countDown()")
        assertFalse(release.contains("variant"))
        assertEquals(1, probe.split(".onRefreshRequested(force = true)").size - 1)
        assertEquals(1, probe.split(".topicUnavailable(stamp.scope)").size - 1)
        for (token in listOf(".captureKrxGraph(", ".purgeKrxMemoryNow(", ".setAccessible(", "Thread.sleep("))
            assertFalse(probe.contains(token))
    }

    @Test fun separateTaskAndOriginalSamples() {
        val gradle = File("build.gradle.kts").readText()
        ordered(gradle, "name != \"testS64cA2\"", "excludeTestsMatching(\"*.S64cA2MeasurementTest\")",
            "Test>(\"testS64cA2\")", "includeTestsMatching(\"com.jay.fxi.budget.S64cA2MeasurementTest.fresh\")")
        val host = source("PremiumGraphCutoverAcceptanceTest")
        ordered(host, "fun d18_u10AndB05KeepTheirOriginalMeaning()", "listOf(\"C03\", \"C04\", \"C05\", \"C12\")",
            "\"C05\" -> s64cC05()", "fun S6BetaOnRig.s64cD18Prelude", "val t0 = System.nanoTime()",
            "probe.force(", "awaitA2(probe, 2", "observation.run {", "probe.audit(")
        assertFalse(source("S64cA2MeasurementTest").contains("@Category"))
    }

    @Test fun separateMiBoundaryTask() {
        val gradle = File("build.gradle.kts").readText()
        val exclude = """
            tasks.withType<org.gradle.api.tasks.testing.Test>().configureEach {
                if (name != "testS64cMiBoundary") filter.excludeTestsMatching("*.S64cMiBoundaryTest")
            }
        """.trimIndent()
        val selection = """
            val s64cMiBoundaryMethod = providers.gradleProperty("s64cMiBoundary").orNull?.takeIf {
                it in setOf(
                    "closedRenewalWireRejectsSingleSend",
                    "decodedRenewalDroppedByEndedGeneration",
                    "renewalAckDeniedByLiveIdentity"
                )
            }
        """.trimIndent()
        ordered(gradle, exclude, selection, "val s64cMiBoundaryCase = s64cMiBoundaryMethod ?: \"invalid\"",
            "\"test-results/s64cMiBoundary/\$s64cMiBoundaryCase\"",
            "\"reports/tests/s64cMiBoundary/\$s64cMiBoundaryCase\"",
            "\"test-results-binary/s64cMiBoundary/\$s64cMiBoundaryCase\"",
            "tasks.register(\"preflightS64cMiBoundary\")", "require(s64cMiBoundaryMethod != null)",
            "listOf(s64cMiBoundaryXml, s64cMiBoundaryHtml, s64cMiBoundaryBinary)", "LinkOption.NOFOLLOW_LINKS",
            "Test>(\"testS64cMiBoundary\")", "dependsOn(preflightS64cMiBoundary,",
            "filter.includeTestsMatching(\"com.jay.fxi.budget.S64cMiBoundaryTest.\$s64cMiBoundaryCase\")",
            "filter.isFailOnNoMatchingTests = true", "reports.junitXml.outputLocation.set(s64cMiBoundaryXml)",
            "reports.html.outputLocation.set(s64cMiBoundaryHtml)", "binaryResultsDirectory.set(s64cMiBoundaryBinary)",
            "outputs.upToDateWhen { false }", "outputs.doNotCacheIf(\"fresh MI boundary evidence\") { true }")
    }
}
