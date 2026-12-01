package com.jay.fxi.data.entitlements

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * S10-6 ②-B (design record §3 "0 확인", Sol ②-B r1): outside the journey variant no build constructs the account-deletion
 * coordinator. The application graph only declares it optional, so release and the other variants keep the existing
 * Settings path and the new flow's Q and DELETE stay at zero there.
 */
class AccountDeletionReleaseRoutingContractTest {
    private val src = File("src")

    /** Every Kotlin and Java file outside the test source sets, keyed by its path under src/, comments removed. */
    private fun production(): Map<String, String> = src.walkTopDown()
        .onEnter { it == src || it.parentFile != src || it.name !in setOf("test", "androidTest", "testProductionBindings", "testS5Benchmark") }
        .filter { it.isFile && (it.extension == "kt" || it.extension == "java") }
        .associate { file ->
            file.relativeTo(src).invariantSeparatorsPath to
                file.readText().replace(Regex("""/\*[\s\S]*?\*/"""), "").replace(Regex("""//[^\n]*"""), "")
        }

    @Test fun onlyTheJourneyVariantConstructsTheCoordinator() {
        val sources = production()
        val declaration = "main/java/com/jay/fxi/data/entitlements/AccountDeletionCoordinator.kt"
        assertTrue("premise: the class is declared where expected",
            sources.getValue(declaration).contains("internal class AccountDeletionCoordinator("))
        val constructing = sources.filter { (path, text) ->
            path != declaration && Regex("""\bAccountDeletionCoordinator\(""").containsMatchIn(text)
        }.keys
        assertEquals(setOf("e5dJourney/java/com/jay/fxi/e5djourney/E5dJourneyDeletion.kt"), constructing)
    }

    @Test fun theApplicationGraphOnlyDeclaresItOptional() {
        val module = production().getValue("main/java/com/jay/fxi/di/EntitlementsModule.kt")
        assertTrue(Regex("""@dagger\.BindsOptionalOf\s+abstract fun accountDeletionCoordinator\(\)""").containsMatchIn(module))
    }
}
