package com.jay.fxi.data.remote

import com.jay.fxi.data.entitlements.PurgeResult
import com.jay.fxi.data.entitlements.PurgeScope
import com.jay.fxi.data.entitlements.TopicAccessSnapshot
import com.jay.fxi.data.entitlements.purge.KrxMemoryScope
import com.jay.fxi.data.entitlements.purge.P3i1Settle
import com.jay.fxi.data.entitlements.purge.PurgeCause
import com.jay.fxi.data.entitlements.purge.SettlementKeep
import com.jay.fxi.data.entitlements.purge.selectsUser
import com.jay.fxi.data.graph.GraphDataScope
import com.jay.fxi.data.remote.S6KrxCleanupRig.Companion.field
import com.jay.fxi.data.remote.S6KrxCleanupRig.Companion.setField
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * P3i-6b: the KRX receipt a session keeps from its socket is retired by the original it was captured for.
 *
 * The session here is the one the runtime factory assembles with the KRX producer on and no graph to stamp a
 * capture, so its receipt carries no graph stamp. That is the runtime's state while its graph is dormant.
 */
@OptIn(ExperimentalCoroutinesApi::class)
internal class KrxWsReceiptRetirementContractTest {

    private class Held(val receipt: Any, val original: KrxMemoryScope, val user: String, val capability: String)

    private suspend fun live(rig: S6Krx4Rig): Held {
        rig.start()
        rig.acceptKrx()
        assertTrue("premise: the live session shows a KRX quote", krxShown(rig))
        val session = rig.world.runtime.ownedSession
        val receipt = checkNotNull(field(session, "krxWsReceipt")) { "premise: the session holds a WS receipt" }
        assertNull("premise: the receipt has no graph stamp", field(receipt, "graphStamp"))
        val original = field(receipt, "original") as KrxMemoryScope
        val record = rig.world.h.parts.store.load()
        val user = checkNotNull(record.userAccessEpoch) { "premise: a user epoch is recorded" }
        val capability = checkNotNull(record.krxCapabilityEpoch) { "premise: a capability epoch is recorded" }
        assertEquals("premise: the receipt's owner is the recorded one", rig.world.identity.uid, original.owner.identity.uid)
        assertEquals("premise: the receipt's user epoch is the recorded one", user, original.owner.userAccessEpoch)
        assertEquals("premise: the receipt's capability epoch is the recorded one", capability, original.use.krxCapabilityEpoch)
        return Held(receipt, original, user, capability)
    }

    private fun krxShown(rig: S6Krx4Rig) = rig.display.rates.quotes.values.any { it.source == "krx" }
    private fun receipt(rig: S6Krx4Rig) = field(rig.world.runtime.ownedSession, "krxWsReceipt")

    /** The session reads a keep's axis and the namespace it keeps. The journal row it stands for is not read there. */
    private suspend fun keep(rig: S6Krx4Rig, axis: PurgeScope, user: String, capability: String): SettlementKeep {
        val source = P3i1Settle.confirmedRead(rig.world.h.parts.store)
        return SettlementKeep(source, 0, "", PurgeCause.UNKNOWN, axis, rig.world.identity.uid, user, capability)
    }

    private fun TestScope.retire(rig: S6Krx4Rig, keep: SettlementKeep): PurgeResult {
        val answer = async { rig.world.runtime.ownedSession.retireOutside(keep) { true } }
        runCurrent()
        assertTrue("premise: the session answered on its loop", answer.isCompleted)
        return answer.getCompleted()
    }

    @Test fun B6_RECEIPT_userAxisRetiresAnUnstampedReceipt() = runTest {
        val rig = S6Krx4Rig(this, "B6_RECEIPT", "user")
        try {
            val held = live(rig)
            val keep = keep(rig, PurgeScope.USER, "${held.user}-next", held.capability)
            assertEquals("B6_RECEIPT USER retired", PurgeResult.Completed, retire(rig, keep))
            assertNull("B6_RECEIPT USER receipt left with its namespace", receipt(rig))
            assertFalse("B6_RECEIPT USER quote gone", krxShown(rig))
        } finally { rig.close() }
    }

    @Test fun B6_RECEIPT_keptNamespaceLeavesTheUnstampedReceipt() = runTest {
        val rig = S6Krx4Rig(this, "B6_RECEIPT", "kept")
        try {
            val held = live(rig)
            val user = keep(rig, PurgeScope.USER, held.user, held.capability)
            assertFalse("premise: the keep holds the receipt's user namespace",
                user.selectsUser(GraphDataScope(held.original.owner.identity.uid, held.user)))
            assertEquals("B6_RECEIPT kept USER owes nothing", PurgeResult.Completed, retire(rig, user))
            assertSame("B6_RECEIPT kept USER receipt survives", held.receipt, receipt(rig))
            val capability = keep(rig, PurgeScope.CAPABILITY, held.user, held.capability)
            assertEquals("B6_RECEIPT kept CAPABILITY owes nothing", PurgeResult.Completed, retire(rig, capability))
            assertSame("B6_RECEIPT kept CAPABILITY receipt survives", held.receipt, receipt(rig))
            assertTrue("B6_RECEIPT kept quote survives", krxShown(rig))
        } finally { rig.close() }
    }

    @Test fun B6_RECEIPT_capabilityAxisDefersThenRetiresAnUnstampedReceipt() = runTest {
        val rig = S6Krx4Rig(this, "B6_RECEIPT", "capability")
        try {
            val held = live(rig)
            val session = rig.world.runtime.ownedSession
            val nextC = "${held.capability}-next"
            val keep = keep(rig, PurgeScope.CAPABILITY, held.user, nextC)
            val recordFence = checkNotNull(rig.snapshot.facts.recordFence)
            var revision = held.original.acquiredRevision
            // Dependency assembly only: the access publication the session confirms its capability premise from.
            val publication: () -> TopicAccessSnapshot = {
                val now = rig.snapshot
                now.copy(revision = revision, facts = now.facts.copy(recordFence = recordFence.copy(krxCapabilityEpoch = nextC)))
            }
            setField(session, "krxMemorySnapshot", publication)
            // A confirmation no newer than the acquisition cannot retire the original.
            assertTrue("B6_RECEIPT CAPABILITY old confirmation defers", retire(rig, keep) is PurgeResult.Deferred)
            assertSame("B6_RECEIPT CAPABILITY deferred receipt survives", held.receipt, receipt(rig))
            revision = held.original.acquiredRevision + 1
            assertEquals("B6_RECEIPT CAPABILITY newer confirmation retires", PurgeResult.Completed, retire(rig, keep))
            assertNull("B6_RECEIPT CAPABILITY receipt left with its namespace", receipt(rig))
            assertFalse("B6_RECEIPT CAPABILITY quote gone", krxShown(rig))
        } finally { rig.close() }
    }
}
