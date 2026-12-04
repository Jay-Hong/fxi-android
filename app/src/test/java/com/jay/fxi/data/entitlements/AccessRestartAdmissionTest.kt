package com.jay.fxi.data.entitlements

import com.jay.fxi.data.auth.AccessOrderSequence
import com.jay.fxi.data.auth.AuthIdentityFence
import com.jay.fxi.data.entitlements.control.*
import com.jay.fxi.data.entitlements.purge.*
import java.io.File
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class AccessRestartAdmissionTest {
    @get:Rule val folder = TemporaryFolder()
    private val uid = "A"

    private suspend fun <R> open(file: File, body: suspend (ControlStoreTestStorage) -> R): R {
        val r = ControlStoreTestStorage(file)
        try { return body(r) } finally { r.close() }
    }

    @Test fun B6_FRESH_requestStart() = runBlocking {
        withTimeout(30_000) {
            val file = File(folder.root, "admission.preferences_pb")
            open(file) { r ->
                r.seed()
                r.owner.bindOwner(uid)
                val identity = EntitlementsIdentity(uid, 1L)
                val calls = Channel<CompletableDeferred<Unit>>(Channel.UNLIMITED)
                val source = object : EntitlementsSource {
                    override suspend fun currentIdentity() = identity
                    override suspend fun fetch(freshPremium: Boolean): EntitlementsResult {
                        val release = CompletableDeferred<Unit>()
                        calls.send(release)
                        release.await()
                        return EntitlementsResult.Answered(identity, EntitlementsOutcome.StableActive(true))
                    }
                }
                val entered = CompletableDeferred<Unit>()
                val allowRemoval = CompletableDeferred<Unit>()
                val saved = CompletableDeferred<Unit>()
                val capabilityPass = CompletableDeferred<Unit>()
                val releaseCapability = CompletableDeferred<Unit>()
                var passes = 0
                val runtime = AccessRestartCoordinator(r.owner, AccessPurgePort {
                    passes++
                    if (passes == 1) {
                        entered.complete(Unit)
                        allowRemoval.await()
                    } else {
                        capabilityPass.complete(Unit)
                        releaseCapability.await()
                    }
                    val result = PurgeSettlementRunner(r.owner).runOnce { _, _ -> PurgeResult.Completed }
                    if ((result as? PurgeSettlementRunner.Result.Attempt)?.confirmation == PurgeSettlementEngine.Confirmation.SAVED) {
                        saved.complete(Unit)
                        PurgeResult.Completed
                    } else PurgeResult.Deferred("not saved")
                }, { false }, BootReadingSource { BootReading("boot", 1000L) }, { _, _, _ -> null }) { _, _ -> null }
                val process = CoroutineScope(SupervisorJob() + Dispatchers.Default)
                try {
                    val placeholder = UnimplementedScopePurger()
                    val access = PremiumAccessCoordinator(source, r.owner, placeholder, placeholder, process,
                        { System.nanoTime() / 1_000_000 }, liveFence = { AuthIdentityFence(uid, 1) },
                        orders = AccessOrderSequence(), restart = runtime)
                    access.onIdentityChanged(AuthIdentityFence(uid, 1))
                    calls.receive().complete(Unit)
                    while (access.topicGrant() == null) yield()
                    var uses = 0
                    suspend fun use() { if (access.topicGrant() != null) uses++ }
                    use()
                    assertEquals("B6_FRESH positive grant", 1, uses)
                    val floorInstalled = CompletableDeferred<Long>()
                    access.onFreshApprovalRequiredForTest = { floorInstalled.complete(it) }
                    val old = async { access.refresh(RefreshIntent.FORCE_PREMIUM) }
                    val oldReply = calls.receive()
                    r.owner.journalRetired(LossObligation(uid, PurgeScope.USER, "previous"), PurgeCause.UNKNOWN)
                    access.resumePendingPurges()
                    entered.await()
                    use()
                    assertEquals("B6_FRESH blocked with row", 1, uses)
                    allowRemoval.complete(Unit)
                    saved.await()
                    floorInstalled.await()
                    oldReply.complete(Unit)
                    old.await()
                    use()
                    assertEquals("B6_FRESH pre-settlement success", 1, uses)
                    calls.receive().complete(Unit)
                    while (access.topicGrant() == null) yield()
                    use()
                    assertEquals("B6_FRESH post-settlement success", 2, uses)
                    assertTrue("B6_C_ONLY positive capability", access.accessSnapshot.facts.capabilityAllowed)
                    r.owner.journalRetired(LossObligation(uid, PurgeScope.CAPABILITY, "previous-c"), PurgeCause.UNKNOWN)
                    access.resumePendingPurges()
                    capabilityPass.await()
                    use()
                    assertEquals("B6_C_ONLY GENERAL grant during removal", 3, uses)
                    assertFalse("B6_C_ONLY capability during removal", access.accessSnapshot.facts.capabilityAllowed)
                    releaseCapability.complete(Unit)
                    Unit
                } finally { process.coroutineContext[Job]!!.cancelAndJoin() }
            }
        }
    }

    @Test fun B6_DEFERRED_requiresSavedRemoval() = runBlocking {
        open(File(folder.root, "purge-port.preferences_pb")) { r ->
            r.seed()
            var answer: PurgeResult = PurgeResult.Completed
            var completions = 0
            val runtime = AccessRestartCoordinator(r.owner, AccessPurgePort { answer }, { false },
                BootReadingSource { BootReading("boot", 10) }, { _, _, _ -> null }) { _, _ -> null }
            if (runtime.purgePass()) completions++
            assertEquals("B6_DEFERRED positive completed", 1, completions)
            answer = PurgeResult.Deferred("work remains")
            if (runtime.purgePass()) completions++
            assertEquals("B6_DEFERRED held row", 1, completions)
        }
    }

    @Test fun B6_C_ONLY_generalSurvives() = runBlocking {
        val file = File(folder.root, "capability.preferences_pb")
        open(file) { r ->
            r.seed()
            val before = r.owner.bindOwner(uid)
            val runtime = AccessRestartCoordinator(r.owner, AccessPurgePort { PurgeResult.Deferred("held") },
                { false }, BootReadingSource { BootReading("boot", 10) }, { _, _, _ -> null }) { _, _ -> null }
            val fresh = FreshAccessAdmission()
            assertTrue("B6_C_ONLY positive intent", runtime.protect(before, PurgeScope.entries.toSet()))
            var uses = 0
            fun useGeneral() { if (fresh.eligible(PurgeScope.USER, 1)) uses++ }
            useGeneral()
            assertEquals("B6_C_ONLY positive use", 1, uses)
            val after = runtime.rotateAfterConfirmation(before, setOf(PurgeScope.CAPABILITY), 1, emptySet(), PurgeCause.CAPABILITY_REVOKE) {
                val disk = PurgeSettlementContractTest.disk(file)
                assertEquals("B6_C_ONLY controls precede rotation", before.krxCapabilityEpoch, disk[DataStoreAccessEpochStore.KRX_EPOCH])
                assertTrue("B6_C_ONLY seal durable before effect", disk[ControlStoreTestStorage.SEAL].orEmpty().contains("CAPABILITY"))
                assertTrue("B6_C_ONLY demand durable", disk[ControlStoreTestStorage.DEMAND].orEmpty().contains("FORCE_ENTITLEMENTS"))
                r.owner.beginRotation(false, true, PurgeCause.CAPABILITY_REVOKE)
            }
            fresh.close(after.pendingPurges.single().scopes)
            assertFalse("B6_C_ONLY capability blocked", fresh.eligible(PurgeScope.CAPABILITY, 1))
            useGeneral()
            assertEquals("B6_C_ONLY GENERAL during settlement", 2, uses)
            fresh.awaitFreshApproval(2)
            assertFalse("B6_FRESH old C order", fresh.eligible(PurgeScope.CAPABILITY, 1))
            assertTrue("B6_FRESH new C order", fresh.eligible(PurgeScope.CAPABILITY, 3))
            fresh.approve(PurgeScope.CAPABILITY, 3)
            assertFalse("B6_FRESH old C after approval", fresh.eligible(PurgeScope.CAPABILITY, 1))
            assertEquals("B6_C_ONLY namespace", before.userAccessEpoch, after.userAccessEpoch)
        }
    }
}
