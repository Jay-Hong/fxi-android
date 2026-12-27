package com.jay.fxi.data.remote

import com.jakewharton.retrofit2.converter.kotlinx.serialization.asConverterFactory
import com.jay.fxi.S64HeadPacFactory
import com.jay.fxi.S64HeadWorld
import com.jay.fxi.data.auth.AuthIdentity
import com.jay.fxi.data.auth.AuthIdentityFence
import com.jay.fxi.data.auth.AuthTokenProvider
import com.jay.fxi.data.auth.AuthTokenSource
import com.jay.fxi.data.entitlements.*
import com.jay.fxi.budget.KrxObligationTrace
import com.jay.fxi.budget.S64cAssembly
import com.jay.fxi.di.NetworkModule
import java.io.IOException
import java.util.Collections
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.Assert.*
import retrofit2.Retrofit

/** C5: 실제 HTTP/source/classifier·실 store fault·live-before-binding 입력. snapshot copy0. */
internal object S64cSamePermitRealTrace {
    private data class Publication(val sequence: Int, val at: Long, val snapshot: TopicAccessSnapshot,
        val logicalKey: List<Any?>, val storedView: Any?, val candidate: List<Any>)
    suspend fun run(test: TestScope): Unit = S64cAssembly.isolated { runIsolated(test) }

    private suspend fun runIsolated(test: TestScope) {
        val visible = AtomicBoolean(true)
        val responses = Collections.synchronizedList(mutableListOf<Pair<Long, Boolean>>())
        val server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                check(request.path?.startsWith("/api/entitlements") == true) { "precondition(D06-SAMEP):unexpected-endpoint" }
                val value = visible.get()
                responses += test.testScheduler.currentTime to value
                return MockResponse().setResponseCode(200).setBody("""{"premium_active":true,"krx_visible":$value}""")
            }
        }
        val fault = AtomicBoolean(false)
        val applyFailures = AtomicInteger()
        val recoveryFailures = AtomicInteger()
        val publications = Collections.synchronizedList(mutableListOf<Publication>())
        var beta: KrxBetaPac? = null
        val cleanup = S64cAssembly.Cleanup()
        var opened: S64HeadWorld? = null
        var started = false
        try {
            server.start()
            started = true
            S64cAssembly.requireNoGate()
            val world = S64HeadWorld(test, "D06-SAMEP/REAL_TRACE", pacFactory = S64HeadPacFactory { p ->
                val provider = AuthTokenProvider(object : AuthTokenSource {
                    override fun currentIdentity(): AuthIdentity? = p.source.identity?.let { AuthIdentity(it.ownerUid, it.authGeneration) }
                    override suspend fun fetchToken(identity: AuthIdentity, forceRefresh: Boolean) = "s64c-local-endpoint-token"
                }, processScope = p.scope, orders = p.orders)
                val json = NetworkModule.provideWireJson()
                val client = OkHttpClient.Builder().addInterceptor(AuthSnapshotInterceptor(provider)).build()
                val service = Retrofit.Builder().baseUrl(server.url("/")).client(client)
                    .addConverterFactory(json.asConverterFactory("application/json".toMediaType())).build()
                    .create(AuthenticatedApiService::class.java)
                val source = AuthenticatedEntitlementsSource(AuthenticatedApiClient(service,
                    AuthenticatedTransport(provider, admitted = { true }), json))
                val store = object : AccessEpochStore by p.store {
                    override suspend fun load(): AccessEpochRecord {
                        if (fault.get()) {
                            val frames = Throwable().stackTrace
                            if (frames.any { it.className.startsWith(PremiumAccessCoordinator::class.java.name) &&
                                    (it.methodName == "apply" || it.methodName.startsWith("apply\$")) }) {
                                applyFailures.incrementAndGet()
                                throw IOException("I1 C5 apply read failure")
                            }
                            if (frames.any { it.methodName.startsWith("candidateRecoveryRoundLocked") }) {
                                recoveryFailures.incrementAndGet()
                                throw IOException("I1 C5 recovery read failure")
                            }
                        }
                        return p.store.load()
                    }
                }
                krxBetaPac(source, store, p.purger, p.purger, p.scope, p.clock,
                    { p.source.liveFence }, p.orders).also { b ->
                    beta = b
                    b.check.observe { snapshot ->
                        val pac = b.coordinator
                        val key = listOf(KrxObligationTrace.field(pac, "probeEpoch"), snapshot.facts.binding,
                            snapshot.facts.recordFence?.userAccessEpoch, snapshot.facts.decisionGeneration)
                        val candidates = (KrxObligationTrace.field(pac, "lossCandidates") as Collection<*>).filterNotNull().toList()
                        publications += Publication(publications.size + 1, p.clock.elapsedMillis(), snapshot, key, pac.krxContestView, candidates)
                    }
                }.coordinator
            }, configure = { _, factory -> factory.installKrxDesiredProducer(checkNotNull(beta).sharedSwitch) })
            opened = world
            check(!world.pac.restoresControl)
            world.approve(true)
            S64cAssembly.requireNoGate()
            world.start(); world.open(); world.ackAll(); world.advance(3_000)
            val s0 = synchronized(publications) { publications.last { it.snapshot.facts.capabilityAllowed && it.snapshot.krxPermitSeq > 0 } }
            val oldFence = checkNotNull(world.pac.topicGrantResult().fence)
            assertTrue("precondition(D06-SAMEP):REAL_TRACE/original-standing", s0.snapshot.facts.tokenStanding && s0.snapshot.facts.userAllowed)
            fault.set(true); visible.set(false)
            world.pac.refresh(RefreshIntent.FORCE_ENTITLEMENTS)
            world.until("C5 apply fault and actual recovery retry", 5_000) { applyFailures.get() == 1 && recoveryFailures.get() > 0 }
            val s1 = synchronized(publications) { publications.lastOrNull {
                TopicAccessBlock.LOSS_CANDIDATE in it.snapshot.facts.capabilityBlocks && it.candidate.isNotEmpty()
            } } ?: throw AssertionError("precondition(D06-SAMEP):REAL_TRACE/query-loss-candidate")
            assertEquals("precondition(D06-SAMEP):REAL_TRACE/same-key-before-live", s0.logicalKey, s1.logicalKey)
            assertEquals("precondition(D06-SAMEP):REAL_TRACE/same-p-before-live", s0.snapshot.krxPermitSeq, s1.snapshot.krxPermitSeq)
            val beforeLive = synchronized(publications) { publications.size }
            world.changeLiveUidOnly(world.identity.uid)
            assertEquals("precondition(D06-SAMEP):REAL_TRACE/live-ahead-not-delivered", beforeLive, publications.size)
            world.until("C5 stale release before binder delivery", 10_000) {
                synchronized(publications) { publications.drop(beforeLive).any { it.snapshot.facts.capabilityAllowed } }
            }
            val s2 = synchronized(publications) { publications.drop(beforeLive).first { it.snapshot.facts.capabilityAllowed } }
            val first = "contract(D06-SAMEP):REAL_TRACE/query-candidate-stale-live-ahead"
            assertEquals(first, s0.logicalKey, s2.logicalKey)
            assertEquals(first, s0.snapshot.krxPermitSeq, s2.snapshot.krxPermitSeq)
            assertEquals(first, s0.snapshot.capabilityInvalidations + 1, s1.snapshot.capabilityInvalidations)
            assertEquals(first, s1.snapshot.capabilityInvalidations, s2.snapshot.capabilityInvalidations)
            assertTrue(first, s2.candidate.isEmpty())
            assertNotEquals("precondition(D06-SAMEP):REAL_TRACE/actual-live-mismatch", oldFence.identity, world.identity)
            assertEquals("precondition(D06-SAMEP):REAL_TRACE/binding-not-yet-delivered", oldFence.identity.authGeneration,
                s2.snapshot.facts.binding?.authGeneration)
            val beforeGuard = world.krxSends.size
            world.drain(); world.advance(100)
            assertEquals("contract(D06-SAMEP):REAL_TRACE/old-live-use-blocked", beforeGuard, world.krxSends.size)
            // 메모리 triple을 coherent-live one-resend나 ladder 변이 kill로 승격하지 않는다.
            fault.set(false); visible.set(true); world.deliverIdentity(); world.approve(true)
            world.finishAll()
            println("S64C-I1 SAMEP kind=REAL_TRACE first=$first http200=${responses.toList()} applyFault=${applyFailures.get()} recoveryFault=${recoveryFailures.get()} Kresend=NOT_A_COHERENT_LIVE_CLAIM")
        } catch (failure: Throwable) {
            cleanup.first = failure
            throw failure
        } finally {
            cleanup.attempt {
                for (p in synchronized(publications) { publications.toList() })
                    println("S64C-I1 SAMEP kind=REAL_TRACE seq=${p.sequence} at=${p.at} revision=${p.snapshot.revision} p=${p.snapshot.krxPermitSeq} ci=${p.snapshot.capabilityInvalidations} allowed=${p.snapshot.facts.capabilityAllowed} candidateCount=${p.candidate.size}")
            }
            cleanup.attempt { opened?.close() }
            cleanup.attempt {
                if (started) withContext(Dispatchers.IO + kotlinx.coroutines.NonCancellable) { server.shutdown() }
            }
            cleanup.attempt { beta?.let { check(it.coordinator.onAccessPublishedForTest === it.check) } }
            cleanup.attempt { beta?.let { it.check.assertHeld() } }
            cleanup.finish()
        }
    }
}
