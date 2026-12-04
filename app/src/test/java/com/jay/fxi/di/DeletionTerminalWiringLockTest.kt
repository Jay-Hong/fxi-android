package com.jay.fxi.di

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * P3i-6c B6_FIVE (Sol commit r1 F2, plan r1 §1 (i)): the deletion terminal's live wiring, as the one provider of the settlement
 * owner writes it. The device journey's positives cannot tell these from lambdas that answer without doing the work, and the
 * owner's own tests pass doubles in their place, so the whole expression each passes is pinned here.
 */
internal class DeletionTerminalWiringLockTest {
    private val module = File("src/main/java/com/jay/fxi/di/SettlementModule.kt").readText()

    /** The code lines of `provideDeletionSettlementOwner`, from its declaration to the next provider; comment lines dropped. */
    private fun ownerProvider(): List<String> {
        val start = module.indexOf("fun provideDeletionSettlementOwner(")
        assertTrue("premise: the owner's provider is in SettlementModule", start >= 0)
        val end = module.indexOf("@Provides", start)
        assertTrue("premise: a provider follows it", end > start)
        return module.substring(start, end).lines().map { it.trim() }
            .filterNot { it.startsWith("//") || it.startsWith("*") || it.startsWith("/*") }
    }

    @Test fun B6_FIVE_theTerminalObligationsAreWiredToTheirLiveOwners() {
        val body = ownerProvider()
        for (line in listOf(
            "DeletionGate.process?.releasing = writers::release",
            "purgePush = { push.get().purgePushPreferences(it) },",
            "registration = { record -> push.get().settleDeleted(record) },",
            "cacheRemainder = { cache.settleTerminalRemainder() },"
        )) assertEquals("B6_FIVE wiring: $line", 1, body.count { it == line })
        for (name in listOf("releasing", "purgePush", "registration", "cacheRemainder"))
            assertEquals("B6_FIVE one assignment of $name", 1, body.count { Regex("""(^|\W)$name\s*=""").containsMatchIn(it) })
    }
}
