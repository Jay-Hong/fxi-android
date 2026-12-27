package com.jay.fxi.budget

import com.jay.fxi.data.entitlements.KrxContestSwitch
import com.jay.fxi.data.entitlements.PremiumAccessCoordinator
import com.jay.fxi.data.entitlements.SnapshotTopicUseAuthority
import com.jay.fxi.data.entitlements.TopicAccessSnapshot
import com.jay.fxi.data.remote.TopicRuntime
import com.jay.fxi.data.remote.TopicRuntimeFactory
import com.jay.fxi.data.remote.TopicRuntimeOwner
import com.jay.fxi.data.remote.TopicSessionCoordinator
import kotlinx.coroutines.cancelAndJoin
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue

/** 읽기 전용. 호출자가 실제 runtime 직렬 dispatcher를 소유해야 한다. */
internal object S64cAssembly {
    fun requireNoGate() {
        check(com.jay.fxi.admission.DeletionGate.process == null) {
            "precondition(S64C):unexpected-process-deletion-gate"
        }
    }

    // No replacement Job or dispatcher. Keep the first failure, including cancellation.
    class Cleanup(var first: Throwable? = null) {
        inline fun attempt(action: () -> Unit) {
            try { action() } catch (next: Throwable) {
                val original = first
                if (original == null) first = next
                else if (original !== next && original.suppressed.none { it === next }) original.addSuppressed(next)
            }
        }
        fun finish() { first?.let { throw it } }
    }

    inline fun <T> isolated(body: () -> T): T {
        requireNoGate()
        val failures = Cleanup()
        try { return body() }
        catch (failure: Throwable) { failures.first = failure; throw failure }
        finally {
            failures.attempt { requireNoGate() }
            failures.finish()
        }
    }

    fun field(target: Any, name: String): Any? {
        val field = generateSequence(target.javaClass as Class<*>?) { it.superclass }
            .mapNotNull { c -> c.declaredFields.singleOrNull { it.name == name } }.firstOrNull()
            ?: throw AssertionError("precondition(ASM):missing-field/${target.javaClass.simpleName}/$name")
        field.isAccessible = true
        return field.get(target)
    }

    /** P9 경로: 기존 bound callback의 receiver만 읽으며 runtime을 새로 만들지 않는다. */
    fun ownerSession(owner: TopicRuntimeOwner): TopicSessionCoordinator {
        val select = checkNotNull(field(owner.consumer, "selectTab"))
        val runtime = field(select, "receiver")
        assertTrue("precondition(ASM): original bound runtime", runtime is TopicRuntime)
        return field(checkNotNull(runtime), "session") as TopicSessionCoordinator
    }

    fun assertPublication(rig: String, expected: TopicAccessSnapshot, actual: TopicAccessSnapshot) {
        assertSame("contract(ASM):$rig:snapshot", expected, actual)
    }

    fun assertConnected(
        rig: String,
        factory: TopicRuntimeFactory,
        session: TopicSessionCoordinator,
        pac: PremiumAccessCoordinator,
        authority: SnapshotTopicUseAuthority
    ) {
        requireNoGate()
        val prefix = "contract(ASM):$rig:"
        val shared = field(pac, "krxContest") as KrxContestSwitch
        assertSame(prefix + "switch", shared, field(factory, "krxDesiredSwitch"))
        assertSame(prefix + "reader", authority, field(factory, "authority"))
        assertSame(prefix + "reader", authority, field(factory, "krxSendReader"))
        @Suppress("UNCHECKED_CAST")
        val supplied = field(factory, "krxMemorySnapshot") as (() -> TopicAccessSnapshot)?
        assertNotNull(prefix + "snapshot", supplied)

        // create→TSC 전달 누락과 잘못된 non-null producer switch는 L1 첫 책임이 다르다.
        val producer = field(session, "krxDesiredSwitch")
        assertNotNull(prefix + "tsc", producer)
        assertSame(prefix + "switch", shared, producer)
        assertSame(prefix + "tsc", authority, field(session, "authority"))
        assertSame(prefix + "tsc", authority, field(session, "krxSendReader"))
        assertSame(prefix + "tsc", supplied, field(session, "krxMemorySnapshot"))

        // PAC는 다른 dispatcher를 쓴다. 전후 publication 불변을 요구하며 원자 판독이라 부르지 않는다.
        val before = pac.accessSnapshot
        val fromFactory = checkNotNull(supplied).invoke()
        @Suppress("UNCHECKED_CAST")
        val fromSession = (field(session, "krxMemorySnapshot") as () -> TopicAccessSnapshot).invoke()
        val after = pac.accessSnapshot
        assertSame("precondition(ASM):$rig:stable-publication-checkpoint", before, after)
        assertPublication(rig, before, fromFactory)
        assertSame(prefix + "tsc", before, fromSession)
    }
}

/** A second real PAC, with private in-memory dependencies and an owned lifetime.
 * Binding publishes through PAC; no copy of the primary's snapshot and no HTTP/credential path.
 * Only the four assembly subcases create it. Its captured publication lives until after rig finish.
 */
internal class S64cOtherPacPublication private constructor() {
    companion object {
        suspend fun create(): S64cOtherPacPublication {
            val other = S64cOtherPacPublication()
            try {
                check(other.coordinator.onIdentityChanged(other.identity) is com.jay.fxi.data.entitlements.IdentityStep.Applied) {
                    "precondition(ASM):other-pac-binding-not-applied"
                }
                other.original = other.coordinator.accessSnapshot
                check(other.original !== TopicAccessSnapshot.INITIAL) {
                    "precondition(ASM):other-pac-publication-not-created"
                }
                check(other.queryCalls.get() == 0 && other.root.children.none()) {
                    "precondition(ASM):other-pac-unexpected-work"
                }
                return other
            } catch (failure: Throwable) {
                other.close()
                throw failure
            }
        }
    }

    private val root = kotlinx.coroutines.SupervisorJob()
    private val identity = com.jay.fxi.data.auth.AuthIdentityFence("s64c-other-pac", 1L)
    private val queryCalls = java.util.concurrent.atomic.AtomicInteger()
    private val source = object : com.jay.fxi.data.entitlements.EntitlementsSource {
        override suspend fun currentIdentity() =
            com.jay.fxi.data.entitlements.EntitlementsIdentity(identity.uid, identity.authGeneration)
        override suspend fun fetch(freshPremium: Boolean): com.jay.fxi.data.entitlements.EntitlementsResult {
            queryCalls.incrementAndGet()
            throw AssertionError("precondition(ASM):other-pac-query-forbidden")
        }
    }
    private val store = object : com.jay.fxi.data.entitlements.AccessEpochStore {
        private var record = com.jay.fxi.data.entitlements.AccessEpochRecord()
        private val ids = com.jay.fxi.data.entitlements.EpochIdGenerator.Random
        override suspend fun load() = record
        override suspend fun bindOwner(uid: String) =
            com.jay.fxi.data.entitlements.AccessEpochTransitions.bindOwner(record, uid, ids).also { record = it }
        override suspend fun signOut() =
            com.jay.fxi.data.entitlements.AccessEpochTransitions.signOut(record, ids).also { record = it }
        override suspend fun retireUnverifiedStart() =
            com.jay.fxi.data.entitlements.AccessEpochTransitions.retireUnverifiedStart(record, ids).also { record = it }
        override suspend fun beginSignOut(uid: String) =
            com.jay.fxi.data.entitlements.AccessEpochTransitions.beginSignOut(record, uid).also { record = it }
        override suspend fun beginRotation(rotateUser: Boolean, rotateKrx: Boolean) =
            com.jay.fxi.data.entitlements.AccessEpochTransitions.rotate(record, rotateUser, rotateKrx, ids).also { record = it }
        override suspend fun completePurges(completed: Collection<com.jay.fxi.data.entitlements.PendingPurge>) =
            com.jay.fxi.data.entitlements.AccessEpochTransitions.completePurges(record, completed).also { record = it }
        override suspend fun journalRetired(obligation: com.jay.fxi.data.entitlements.LossObligation) =
            com.jay.fxi.data.entitlements.AccessEpochTransitions.journalRetired(record, obligation).also { record = it }
        override suspend fun markMayContainData(premium: Boolean, krx: Boolean) =
            com.jay.fxi.data.entitlements.AccessEpochTransitions.markMayContainData(record, premium, krx).also { record = it }
    }
    val coordinator = PremiumAccessCoordinator(
        source = source,
        store = store,
        userPurger = com.jay.fxi.data.entitlements.UserScopePurger { com.jay.fxi.data.entitlements.PurgeResult.Completed },
        capabilityPurger = com.jay.fxi.data.entitlements.CapabilityScopePurger { com.jay.fxi.data.entitlements.PurgeResult.Completed },
        scope = kotlinx.coroutines.CoroutineScope(root + kotlinx.coroutines.Dispatchers.Default),
        clock = com.jay.fxi.data.entitlements.RecheckClock { System.nanoTime() / 1_000_000L },
        jitter = com.jay.fxi.data.entitlements.ProbeJitter.None,
        liveFence = { identity },
        orders = com.jay.fxi.data.auth.AccessOrderSequence()
    )
    private lateinit var original: TopicAccessSnapshot
    @Volatile private var closed = false
    val isClosed: Boolean get() = closed && root.isCompleted

    fun snapshot(): TopicAccessSnapshot {
        check(!closed) { "precondition(ASM):other-pac-already-closed" }
        return original
    }

    suspend fun close() = kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
        root.cancelAndJoin()
        closed = true
        check(root.children.none() && queryCalls.get() == 0) { "precondition(ASM):other-pac-cleanup" }
    }
}

/** Local corpus only; this does not stand in for the four original assembly rows. */
class S64cOtherPacPublicationTest {
    @org.junit.Test
    fun publicationsKeepProvenanceAndLifetime() = kotlinx.coroutines.runBlocking {
        val primary = S64cOtherPacPublication.create()
        var other: S64cOtherPacPublication? = null
        try {
            val foreign = S64cOtherPacPublication.create().also { other = it }
            org.junit.Assert.assertNotSame(primary.coordinator, foreign.coordinator)
            val expected = primary.snapshot()
            org.junit.Assert.assertSame(expected, primary.coordinator.accessSnapshot)
            org.junit.Assert.assertSame(foreign.snapshot(), foreign.coordinator.accessSnapshot)
            org.junit.Assert.assertNotSame(expected, foreign.snapshot())
            S64cAssembly.assertPublication("local", expected, primary.snapshot())
            val rejected = try {
                S64cAssembly.assertPublication("local", expected, foreign.snapshot())
                null
            } catch (failure: AssertionError) { failure }
            check(rejected?.message?.startsWith("contract(ASM):local:snapshot") == true) {
                "contract(ASM):local:foreign-publication-not-rejected"
            }
            foreign.close()
            check(foreign.isClosed)
            val afterClose = try { foreign.snapshot(); false } catch (failure: IllegalStateException) {
                failure.message == "precondition(ASM):other-pac-already-closed"
            }
            check(afterClose) { "contract(ASM):local:closed-publication-readable" }
        } finally {
            try { other?.close() } finally { primary.close() }
        }
        check(primary.isClosed && other?.isClosed == true)
        println("S64C-I40 S3 corpus=GREEN scope=local-only G1=NOT_RUN")
    }
}
