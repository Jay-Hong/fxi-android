package com.jay.fxi.admission

import com.jay.fxi.data.auth.AuthIdentityFence
import com.jay.fxi.data.entitlements.DeletionSnapshot
import com.jay.fxi.service.AlertTapEntry
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import com.jay.fxi.data.free.FreeSnapshotScheduler
import com.jay.fxi.data.entitlements.AuthUidStream
import com.jay.fxi.domain.model.FreeGraph
import com.jay.fxi.domain.model.FreeRate
import com.jay.fxi.domain.model.FreeSnapshot
import com.jay.fxi.domain.model.GraphPeriod
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import java.util.concurrent.locks.LockSupport
import kotlinx.datetime.Instant
import org.junit.Assert.*
import org.junit.Test
import okhttp3.RequestBody.Companion.toRequestBody

class DeletionGateTest {
    private val gate = DeletionGate()
    private val a = AuthIdentityFence("A", 1)
    private val b = AuthIdentityFence("B", 2)

    @Test fun readingAndFailureRetireDeferredTapAndRequireConfirmedEmpty() {
        val first = AlertTapEntry.intakeRevision(gate.state.value)
        assertNull(gate.capture())
        gate.restored(DeletionSnapshot.Corrupt("checksum"))
        assertNull(AlertTapEntry.intakeRevision(gate.state.value))
        gate.restored(DeletionSnapshot.IoFailure)
        assertNull(gate.capture())
        gate.restored(DeletionSnapshot.Empty)
        val positive = checkNotNull(gate.capture())
        assertNotEquals(first, positive.revision)
        assertEquals(positive.revision, AlertTapEntry.intakeRevision(gate.state.value))
    }

    @Test fun holdCancelsSocketAndSameUidReleaseNeverReadmitsAnOldTicket() = runTest {
        gate.restored(DeletionSnapshot.Empty)
        val old = gate.capture()!!
        var cancels = 0
        assertTrue(gate.attachSocket(old) { cancels++ })
        val hold = gate.hold(a)!!
        assertEquals(1, cancels)
        assertNull(gate.use(old) { fail("retired apply") })
        assertFalse(gate.cancelUnsentHold(hold, b) { DeletionSnapshot.Empty })
        assertFalse(gate.cancelUnsentHold(hold, AuthIdentityFence("A", 3)) { DeletionSnapshot.Empty })
        assertTrue(gate.cancelUnsentHold(hold, a) { DeletionSnapshot.Empty })
        assertNull(gate.use(old) { fail("replayed apply") })
        assertEquals(true, gate.use(gate.capture()!!) { true })
    }

    @Test fun lostMutationCannotProceedJustBecauseClientHasReturned() = runTest {
        for (ordered in listOf(false, true)) {
            val instance = DeletionGate()
            instance.restored(DeletionSnapshot.Empty)
            instance.enter(instance.capture()!!)
            instance.finish(unknownOwner = "A")
            val hold = instance.hold(a)!!
            assertEquals(ordered, instance.drain(hold, a, ordered, priorMutationsSettled = true))
        }
    }

    @Test fun cancelledDrainCannotClaimSuccessorAndRetiredSendIsDenied() = runTest {
        gate.restored(DeletionSnapshot.Empty)
        val permit = gate.capture()!!
        gate.enter(permit)
        val first = gate.hold(a)!!
        val late = async(start = CoroutineStart.UNDISPATCHED) { gate.drain(first, a, priorMutationsSettled = true) }
        assertFalse(late.isCompleted)
        assertTrue(gate.cancelUnsentHold(first, a) { DeletionSnapshot.Empty })
        val next = gate.hold(a)!!
        gate.finish()
        assertFalse(late.await())
        assertFalse(gate.cancelUnsentHold(first, a) { DeletionSnapshot.Empty })
        assertTrue(runCatching { gate.enter(permit) }.exceptionOrNull() is DeletionGate.Refused)
        assertFalse(gate.drain(next, a, priorMutationsSettled = false))
        assertTrue(gate.drain(next, a, priorMutationsSettled = true))
        assertFalse(gate.cancelUnsentHold(next, a) { DeletionSnapshot.Empty })
    }
    @Test fun revokedHoldReadsDiskBeforeReopeningAndRejectsActiveOrFailedProof() = runTest {
        val active = DeletionSnapshot.Active(com.jay.fxi.data.entitlements.DeletionRecord(
            ownerUid = "A", ownerGeneration = 1, operationId = "01234567-89ab-4def-8123-456789abcdef",
            phase = com.jay.fxi.data.entitlements.DeletionPhase.REQUESTING_SERVER,
            revision = 1, createdUtcMillis = 0, updatedUtcMillis = 0, lastAuthUid = "A",
            observation = com.jay.fxi.data.entitlements.AuthObservation.OWNER, externalIdentityChange = false,
            lastExternalChangeRevision = null, serverAttempt = 0, attemptGeneration = 1,
            sdkAttempt = 0, sdkPending = false, retirement = null, journalReference = null))
        for (answer in listOf(DeletionSnapshot.Empty, DeletionSnapshot.IoFailure, active)) {
            val local = DeletionGate().apply { restored(DeletionSnapshot.Empty) }
            val token = local.hold(a)!!
            val read = kotlinx.coroutines.CompletableDeferred<DeletionSnapshot>()
            val cancel = async(start = CoroutineStart.UNDISPATCHED) { local.cancelUnsentHold(token, a) { read.await() } }
            assertNull(local.capture())
            assertFalse(local.drain(token, a, priorMutationsSettled = true))
            read.complete(answer)
            assertEquals(answer == DeletionSnapshot.Empty, cancel.await())
            assertEquals(answer == DeletionSnapshot.Empty, local.capture() != null)
        }
    }

    private fun mutationClient(scope: CoroutineScope, identity: () -> com.jay.fxi.data.auth.AuthIdentity): okhttp3.OkHttpClient {
        val source = object : com.jay.fxi.data.auth.AuthTokenSource {
            override fun currentIdentity() = identity()
            override suspend fun fetchToken(identity: com.jay.fxi.data.auth.AuthIdentity, forceRefresh: Boolean) = "fixture"
        }
        val provider = com.jay.fxi.data.auth.AuthTokenProvider(source, scope, com.jay.fxi.data.auth.AccessOrderSequence())
        val interceptor = com.jay.fxi.data.remote.TopicUseNetworkInterceptor(provider)
        return okhttp3.OkHttpClient.Builder().addNetworkInterceptor(interceptor).retryOnConnectionFailure(false).build()
    }

    @Test fun mutationDrainUsesUpstreamCompletionEvidence() = runTest {
        val client = mutationClient(backgroundScope) { com.jay.fxi.data.auth.AuthIdentity("A", 1) }
        val server = okhttp3.mockwebserver.MockWebServer()
        try {
            server.start()
            val devicePath = "/api/register-device?device_token=old"
            val absent = """{"detail":"Device not found"}"""
            suspend fun checkMutation(
                status: Int?, body: String, terminal: Boolean,
                method: String = if (status == 404) "DELETE" else "POST",
                path: String = if (status == 404) devicePath else "/api/alert-settings",
                gzip: Boolean = false
            ) {
                val local = DeletionGate().apply { restored(DeletionSnapshot.Empty) }
                val response = okhttp3.mockwebserver.MockResponse()
                if (status == null) {
                    response.setSocketPolicy(okhttp3.mockwebserver.SocketPolicy.DISCONNECT_AFTER_REQUEST)
                } else {
                    response.setResponseCode(status)
                    if (gzip) {
                        val bytes = java.io.ByteArrayOutputStream()
                        java.util.zip.GZIPOutputStream(bytes).use { it.write(body.toByteArray(Charsets.UTF_8)) }
                        response.setHeader("Content-Encoding", "gzip")
                            .setBody(okio.Buffer().write(bytes.toByteArray()))
                    } else if (body.isNotEmpty()) response.setBody(body)
                }
                server.enqueue(response)
                val request = okhttp3.Request.Builder().url(server.url(path))
                    .method(method, if (method == "POST") "{}".toRequestBody() else null)
                    .tag(DeletionGate.Permit::class.java, local.capture()!!)
                    .tag(AuthIdentityFence::class.java, a).build()
                val result = runCatching {
                    client.newCall(request).execute().use { it.code to it.body?.string().orEmpty() }
                }
                val observed = server.takeRequest(5, TimeUnit.SECONDS)
                assertEquals(method, observed?.method)
                assertEquals(path, observed?.path)
                if (status == null) assertTrue(result.exceptionOrNull() is java.io.IOException)
                else assertEquals(status to body, result.getOrThrow())
                val token = local.hold(a)!!
                assertEquals("$method $path response=$status length=${body.length}", terminal,
                    local.drain(token, a, priorMutationsSettled = true))
                if (!terminal) assertTrue(local.drain(token, a, orderedServer = true, priorMutationsSettled = true))
            }
            for ((status, body, terminal) in listOf(
                Triple(200, "", true), Triple(201, "", true), Triple(204, "", true),
                Triple(404, absent, true), Triple(404, "", false),
                Triple(404, """{"detail":"Setting not found"}""", false),
                Triple(202, "", false), Triple(409, "", false), Triple(429, "", false),
                Triple(500, "", false), Triple(502, "", false), Triple(503, "", false),
                Triple(504, "", false), Triple(null, "", false)
            )) {
                checkMutation(status, body, terminal)
            }
            checkMutation(404, absent, false, path = "/api/alert-settings")
            checkMutation(404, absent, false, method = "POST")
            checkMutation(404, absent.padEnd(4096), true)
            checkMutation(404, absent.padEnd(4096) + "!", false)
            checkMutation(404, absent, true, gzip = true)
            checkMutation(404, absent.padEnd(4096), true, gzip = true)
            checkMutation(404, absent.padEnd(4096) + "!", false, gzip = true)
        } finally {
            server.shutdown()
            client.connectionPool.evictAll()
        }
    }

    @Test fun alertMutationGrantAndOwnerFenceSurviveNeitherHoldNorAtoBtoA() = runTest {
        val identity = AtomicReference(com.jay.fxi.data.auth.AuthIdentity("A", 1))
        val client = mutationClient(backgroundScope, identity::get)
        val arrived = java.util.concurrent.CountDownLatch(1)
        val reply = java.util.concurrent.CountDownLatch(1)
        val loseReply = java.util.concurrent.atomic.AtomicBoolean()
        val server = okhttp3.mockwebserver.MockWebServer()
        server.dispatcher = object : okhttp3.mockwebserver.Dispatcher() {
            override fun dispatch(request: okhttp3.mockwebserver.RecordedRequest): okhttp3.mockwebserver.MockResponse {
                arrived.countDown()
                check(reply.await(5, java.util.concurrent.TimeUnit.SECONDS))
                if (loseReply.get()) return okhttp3.mockwebserver.MockResponse().setSocketPolicy(okhttp3.mockwebserver.SocketPolicy.DISCONNECT_AFTER_REQUEST)
                return okhttp3.mockwebserver.MockResponse().setResponseCode(204)
            }
        }
        gate.restored(DeletionSnapshot.Empty)
        val first = gate.capture()!!
        fun post(permit: DeletionGate.Permit, fence: AuthIdentityFence): Int {
            val request = okhttp3.Request.Builder().url(server.url("/api/alert-settings"))
                .post("{}".toRequestBody()).tag(DeletionGate.Permit::class.java, permit)
                .tag(AuthIdentityFence::class.java, fence).build()
            return client.newCall(request).execute().use { it.code }
        }
        try {
            server.start()
            val active = async(kotlinx.coroutines.Dispatchers.IO) { post(first, a) }
            assertTrue(arrived.await(5, java.util.concurrent.TimeUnit.SECONDS))
            val hold = gate.hold(a)!!
            val drain = async(start = CoroutineStart.UNDISPATCHED) { gate.drain(hold, a, priorMutationsSettled = true) }
            assertFalse(drain.isCompleted)
            assertTrue(runCatching { post(first, a) }.isFailure)
            assertEquals(1, server.requestCount)
            assertTrue(gate.cancelUnsentHold(hold, a) { DeletionSnapshot.Empty })
            identity.set(com.jay.fxi.data.auth.AuthIdentity("B", 2))
            assertTrue(runCatching { post(gate.capture()!!, a) }.isFailure)
            identity.set(com.jay.fxi.data.auth.AuthIdentity("A", 3))
            assertTrue(runCatching { post(first, a) }.isFailure)
            assertEquals(1, server.requestCount)
            reply.countDown()
            assertEquals(204, active.await())
            assertFalse(drain.await())
            assertEquals(204, post(gate.capture()!!, AuthIdentityFence("A", 3)))
            assertEquals(2, server.requestCount)
            loseReply.set(true)
            val latest = AuthIdentityFence("A", 3)
            assertTrue(runCatching { post(gate.capture()!!, latest) }.isFailure)
            val ambiguous = gate.hold(latest)!!
            assertFalse(gate.drain(ambiguous, latest, priorMutationsSettled = true))
            assertTrue(gate.drain(ambiguous, latest, orderedServer = true, priorMutationsSettled = true))
        } finally {
            reply.countDown()
            server.shutdown()
            client.connectionPool.evictAll()
        }
    }
    @Test fun cancelReadDuringIdentityChangeRetiresOnlyTheRevokedHold() = runTest {
        gate.restored(DeletionSnapshot.Empty)
        var owner = a
        val first = gate.hold(a) { owner }!!
        val read = CompletableDeferred<DeletionSnapshot>()
        val cancel = async(start = CoroutineStart.UNDISPATCHED) { gate.cancelUnsentHold(first, a) { read.await() } }
        owner = b
        assertNull(gate.capture())
        read.complete(DeletionSnapshot.Empty)
        assertFalse(cancel.await())
        assertNotNull(gate.capture())
        val successor = gate.hold(b) { owner }!!
        assertFalse(gate.cancelUnsentHold(first, a) { error("revoked token read") })
        assertFalse(gate.drain(first, a, priorMutationsSettled = true))
        assertTrue(gate.drain(successor, b, priorMutationsSettled = true))
    }

    @Test fun pendingFreeSnapshotCannotFollowAtoBtoA() = runTest { pendingFreeSnapshot(changeOwner = true) }

    @Test fun identityEventWaitingAtHoldBoundarySurvivesReleaseWithoutAnotherIdentityEvent() = runBlocking {
        gate.restored(DeletionSnapshot.Empty)
        val owner = AtomicReference(a)
        val worker = AtomicReference<Thread>()
        val dispatcher = Executors.newSingleThreadExecutor { task ->
            Thread(task, "free-identity-consumer").also(worker::set)
        }.asCoroutineDispatcher()
        val job = SupervisorJob()
        val watchNextEvent = AtomicBoolean()
        val arrived = CountDownLatch(1)
        val fetched = CompletableDeferred<AuthIdentityFence>()
        val now = Instant.parse("2026-09-06T02:31:00Z")
        val scheduler = FreeSnapshotScheduler(
            fetcher = { _, _ -> fetched.complete(owner.get()); kotlinx.coroutines.awaitCancellation() },
            uidStream = AuthUidStream { }, authFence = owner::get,
            scope = CoroutineScope(job + dispatcher + gate.capture()!!),
            clock = { if (watchNextEvent.getAndSet(false)) arrived.countDown(); now },
            installId = { "fixture" }
        )
        try {
            scheduler.start()
            scheduler.onIdentityChanged(a.uid)
            withTimeout(5_000L) { scheduler.readState.first { it.uid == a.uid } }
            withContext(dispatcher) { } // Finish the initial identity and tick on the serial consumer.
            val hold = synchronized(gate) {
                owner.set(b)
                watchNextEvent.set(true)
                scheduler.onIdentityChanged(b.uid)
                assertTrue("B event reached handle", arrived.await(5, TimeUnit.SECONDS))
                val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
                while (worker.get().state != Thread.State.BLOCKED && System.nanoTime() < deadline) {
                    LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(1))
                }
                assertEquals("consumer is waiting for the gate", Thread.State.BLOCKED, worker.get().state)
                checkNotNull(gate.hold(b, owner::get))
            }
            withContext(dispatcher) { } // B's event has returned while Held.
            assertFalse(fetched.isCompleted)
            assertTrue(gate.cancelUnsentHold(hold, b) { DeletionSnapshot.Empty })
            scheduler.onActivated("usd", GraphPeriod.THREE_MONTHS)
            assertEquals(b, withTimeout(5_000L) { fetched.await() })
            assertEquals(b.uid, scheduler.readState.value.uid)
        } finally {
            job.cancelAndJoin()
            dispatcher.close()
        }
    }

    @Test fun retiredFree429FencesFreshFetchUntilDeviceRetryFloorExpires() = runTest {
        gate.restored(DeletionSnapshot.Empty)
        var now = Instant.parse("2026-09-06T02:31:00Z")
        var requests = 0
        val reply = CompletableDeferred<Unit>()
        val scheduler = FreeSnapshotScheduler(
            fetcher = { _, _ ->
                if (++requests == 1) {
                    reply.await()
                    throw com.jay.fxi.data.auth.AuthIdentityChangedException(statusCode = 429, retryAfter = "900")
                }
                kotlinx.coroutines.awaitCancellation()
            },
            uidStream = AuthUidStream { }, authFence = { a },
            scope = CoroutineScope(backgroundScope.coroutineContext + gate.capture()!!),
            clock = { now }, installId = { check(!Thread.holdsLock(gate)); "fixture" }
        )
        fun activate() {
            scheduler.onActivated("usd", GraphPeriod.THREE_MONTHS)
            testScheduler.runCurrent()
        }
        scheduler.start()
        scheduler.onIdentityChanged(a.uid)
        activate()
        val before = requests
        assertTrue(before >= 1)
        val token = gate.hold(a) { a }!!
        reply.complete(Unit)
        testScheduler.runCurrent()
        assertTrue(gate.cancelUnsentHold(token, a) { DeletionSnapshot.Empty })
        now = Instant.parse("2026-09-06T02:45:59Z")
        activate()
        assertEquals(before, requests)
        assertTrue(scheduler.readState.value.entries.isEmpty())
        now = Instant.parse("2026-09-06T02:46:31Z")
        activate()
        assertTrue(requests > before)
    }

    @Test fun sameOwnerCancelAllowsOnlyANewFreeFetch() = runTest { pendingFreeSnapshot(changeOwner = false) }

    private suspend fun kotlinx.coroutines.test.TestScope.pendingFreeSnapshot(changeOwner: Boolean) {
        gate.restored(DeletionSnapshot.Empty)
        val clock = Instant.parse("2026-09-06T02:31:00Z")
        val replies = mutableListOf<CompletableDeferred<Unit>>()
        var owner = a
        val scheduler = FreeSnapshotScheduler(
            fetcher = { tab, period ->
                CompletableDeferred<Unit>().also { replies.add(it) }.await()
                FreeSnapshot(tab = tab, period = period, asOf = clock, generatedAt = clock,
                    refreshNotBefore = Instant.parse("2026-09-07T02:31:00Z"),
                    rate = FreeRate.Flat("usd-krw", emptyList()), graph = FreeGraph(null, emptyList()))
            },
            uidStream = AuthUidStream { }, authFence = { owner },
            scope = CoroutineScope(backgroundScope.coroutineContext + gate.capture()!!),
            clock = { clock }, installId = { check(!Thread.holdsLock(gate)); "fixture" }
        )
        fun activate() { scheduler.onIdentityChanged(owner.uid); scheduler.onActivated("usd", GraphPeriod.THREE_MONTHS) }
        scheduler.start()
        activate()
        testScheduler.runCurrent()
        assertTrue(replies.isNotEmpty())
        val oldCount = replies.size
        val hold = gate.hold(a) { owner }!!
        if (changeOwner) owner = b
        activate()
        replies.forEach { it.complete(Unit) }
        testScheduler.runCurrent()
        assertTrue(scheduler.readState.value.entries.isEmpty())
        assertEquals(oldCount, replies.size)
        if (changeOwner) {
            owner = AuthIdentityFence("A", 3)
            assertFalse(gate.cancelUnsentHold(hold, a) { DeletionSnapshot.Empty })
            assertNull(gate.capture())
            return
        }
        assertTrue(gate.cancelUnsentHold(hold, a) { DeletionSnapshot.Empty })
        activate()
        testScheduler.runCurrent()
        assertTrue(replies.size > oldCount)
        replies.drop(oldCount).forEach { it.complete(Unit) }
        testScheduler.runCurrent()
        assertEquals("A", scheduler.readState.value.uid)
        assertTrue(scheduler.readState.value.entries.isNotEmpty())
    }
}
