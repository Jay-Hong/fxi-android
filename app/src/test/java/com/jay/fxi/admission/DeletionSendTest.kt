package com.jay.fxi.admission

import com.jay.fxi.data.auth.AccessOrderSequence
import com.jay.fxi.data.auth.AuthIdentity
import com.jay.fxi.data.auth.AuthIdentityFence
import com.jay.fxi.data.auth.AuthSnapshot
import com.jay.fxi.data.auth.AuthTokenProvider
import com.jay.fxi.data.auth.AuthTokenSource
import com.jay.fxi.data.entitlements.AuthObservation
import com.jay.fxi.data.entitlements.DeletionPhase
import com.jay.fxi.data.entitlements.DeletionRecord
import com.jay.fxi.data.entitlements.DeletionSnapshot
import com.jay.fxi.data.remote.DeletionSendTag
import com.jay.fxi.data.remote.TopicUseNetworkInterceptor
import java.io.IOException
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** S10-6: one handle and one right per saved attempt, consumed once under the gate's monitor; approvals open the lock. */
class DeletionSendTest {
    private val owner = AuthIdentityFence("A", 1)
    private val operation = "01234567-89ab-4def-8123-456789abcdef"
    private val url = "https://fixture.invalid/api/user/me/ordered"

    private fun record(revision: Long, attempt: Long, phase: DeletionPhase = DeletionPhase.REQUESTING_SERVER) =
        DeletionRecord(
            ownerUid = "A", ownerGeneration = 1, operationId = operation, phase = phase, revision = revision,
            createdUtcMillis = 0, updatedUtcMillis = 0, lastAuthUid = "A", observation = AuthObservation.OWNER,
            externalIdentityChange = false, lastExternalChangeRevision = null, serverAttempt = attempt,
            attemptGeneration = 1, sdkAttempt = if (phase >= DeletionPhase.FIREBASE_DELETE_IN_FLIGHT) 1 else 0,
            sdkPending = false, retirement = null, journalReference = null
        )

    private fun gateWith(record: DeletionRecord) = DeletionGate().apply { restored(DeletionSnapshot.Active(record)) }

    private fun issue(gate: DeletionGate, record: DeletionRecord, credential: Any, target: String = url): DeletionGate.DeletionSend {
        val handle = checkNotNull(gate.attempt(record, owner, target))
        check(gate.bindCredential(handle, credential, owner))
        return checkNotNull(gate.issueSend(handle))
    }

    @Test fun oneHandleAndOneRightPerSavedAttemptAndAnExactSingleConsumption() {
        val saved = record(revision = 2, attempt = 1)
        val gate = gateWith(saved)
        assertNull("no handle for an unsaved attempt", gate.attempt(record(revision = 1, attempt = 0), owner, url))
        assertNull("a copy of the saved Q with another UID", gate.attempt(saved.copy(ownerUid = "B", lastAuthUid = "B"),
            AuthIdentityFence("B", 1), url))
        val handle = checkNotNull(gate.attempt(saved, owner, url))
        assertNull("one handle per saved attempt", gate.attempt(saved, owner, url))
        val snapshot = AuthSnapshot("A", 1, "token")
        assertNull("no right for a credential never registered under the handle", gate.issueSend(handle))
        assertFalse("another fence cannot register", gate.bindCredential(handle, snapshot, AuthIdentityFence("A", 2)))
        assertTrue(gate.bindCredential(handle, snapshot, owner))
        assertFalse("one registration per handle", gate.bindCredential(handle, snapshot.copy(), owner))
        val right = checkNotNull(gate.issueSend(handle))
        assertNull("one right per handle", gate.issueSend(handle))
        assertFalse(gate.consume(right, owner, snapshot, "DELETE", "$url?x=1"))
        assertFalse(gate.consume(right, owner, snapshot, "POST", url))
        assertFalse(gate.consume(right, AuthIdentityFence("A", 2), snapshot, "DELETE", url))
        assertFalse("an equal but different credential object", gate.consume(right, owner, snapshot.copy(), "DELETE", url))
        assertTrue(gate.consume(right, owner, snapshot, "DELETE", url))
        assertFalse("never twice", gate.consume(right, owner, snapshot, "DELETE", url))
    }

    @Test fun revocationBeforeTheNextMarkAndALaterReflectedAttemptBothRefuseTheEarlierRight() {
        val first = record(revision = 2, attempt = 1)
        val gate = gateWith(first)
        val snapshot = AuthSnapshot("A", 1, "token")
        val early = issue(gate, first, snapshot)
        gate.revokeSends(operation)
        assertFalse("revoked before the next attempt is saved, still reflected", gate.consume(early, owner, snapshot, "DELETE", url))

        val other = gateWith(first)
        val stale = issue(other, first, snapshot)
        other.restored(DeletionSnapshot.Active(record(revision = 3, attempt = 2)))
        assertFalse("Active to Active: the earlier attempt never sends", other.consume(stale, owner, snapshot, "DELETE", url))
    }

    @Test fun releaseNeedsItsApprovalAndTheLatestConfirmedEmpty() {
        val deleted = record(revision = 6, attempt = 1, phase = DeletionPhase.FIREBASE_DELETED)
        val gate = gateWith(deleted)
        gate.restored(DeletionSnapshot.Empty)
        assertEquals("a locked operation is not opened by a bare empty", DeletionGate.Destination.Active, gate.state.value.destination)
        gate.restored(DeletionSnapshot.Active(deleted))
        val approval = checkNotNull(gate.approveFinalize(deleted))
        gate.restored(DeletionSnapshot.Empty, 100)
        gate.restored(DeletionSnapshot.IoFailure, 101)
        assertFalse("a later failure refuses the release", gate.releaseFinalized(approval))
        gate.restored(DeletionSnapshot.Empty, 100)
        assertEquals("an older order is ignored", DeletionGate.Destination.Recovery, gate.state.value.destination)
        gate.restored(DeletionSnapshot.Empty, 102)
        assertTrue(gate.releaseFinalized(approval))
        assertEquals(DeletionGate.Destination.Empty, gate.state.value.destination)
        assertNotNull(gate.capture())
    }

    @Test fun cancellationIsRefusedOnceARightExistsAndReleasesOnlyItsOwnHold() {
        val gate = DeletionGate().apply { restored(DeletionSnapshot.Empty) }
        val hold = checkNotNull(gate.hold(owner))
        val approval = checkNotNull(gate.approveCancel(operation, hold))
        gate.restored(DeletionSnapshot.Empty)
        assertFalse("another hold token is refused", gate.releaseCancelled(
            DeletionGate().let { other -> other.restored(DeletionSnapshot.Empty); checkNotNull(other.approveCancel(operation, null)) }))
        assertTrue(gate.releaseCancelled(approval))
        assertNotNull(gate.capture())

        val saved = record(revision = 2, attempt = 1)
        val sentGate = gateWith(saved)
        issue(sentGate, saved, Any())
        assertNull("a right exists: the request may leave", sentGate.approveCancel(operation, null))
    }

    @Test fun theLastNetworkCheckSendsTheRightOnceWithoutReplay() = runTest {
        val identity = AuthIdentity("A", 1)
        val source = object : AuthTokenSource {
            override fun currentIdentity() = identity
            override suspend fun fetchToken(identity: AuthIdentity, forceRefresh: Boolean) = "token"
        }
        val provider = AuthTokenProvider(source, backgroundScope, AccessOrderSequence())
        val client = OkHttpClient.Builder().addNetworkInterceptor(TopicUseNetworkInterceptor(provider))
            .retryOnConnectionFailure(false).followRedirects(false).build()
        val server = MockWebServer()
        try {
            server.enqueue(MockResponse().setResponseCode(401))
            server.start()
            val target = server.url("/api/user/me/ordered").toString()
            val saved = record(revision = 2, attempt = 1)
            val gate = gateWith(saved)
            val snapshot = AuthSnapshot("A", 1, "token")
            val right = issue(gate, saved, snapshot, target)
            fun send(): Int = client.newCall(Request.Builder().url(target).delete()
                .tag(DeletionSendTag::class.java, DeletionSendTag(right, snapshot))
                .tag(AuthIdentityFence::class.java, owner).build()).execute().use { it.code }
            assertEquals("a 401 is returned, not replayed", 401, send())
            assertEquals(1, server.requestCount)
            assertTrue(runCatching { send() }.exceptionOrNull() is IOException)
            assertEquals("the same right never reaches the server again", 1, server.requestCount)
        } finally {
            server.shutdown()
            client.connectionPool.evictAll()
        }
    }
}
