package com.jay.fxi.data.entitlements

import com.jay.fxi.data.auth.AuthIdentityFence
import java.io.File
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** S10-6 writer transitions: the reserved operation, the finalizer's clear and the ordered publication. */
class DeletionRecordStoreS106Test {
    @get:Rule val temp = TemporaryFolder()
    private val owner = AuthIdentityFence("A", 1)
    private val op = "01234567-89ab-4def-8123-456789abcdef"
    private val otherOp = "fedcba98-7654-4321-8fed-cba987654321"
    private val store by lazy { DeletionRecordStore({ temp.root }, DeletionAdmissionStore()) }

    @Test fun theReservedOperationIsCreatedOnceAndJoinedButNeverReplaced() = runBlocking {
        store.read()
        val q = checkNotNull(store.begin(owner, op))
        assertEquals(op, q.operationId)
        assertEquals("a re-read after an uncertain save joins the same operation", q, store.begin(owner, op))
        assertNull("the same UID's other operation", store.begin(owner, otherOp))
        assertNull("another UID", store.begin(AuthIdentityFence("B", 2), op))
        val reopened = DeletionRecordStore({ temp.root }, DeletionAdmissionStore()).read()
        assertEquals(DeletionSnapshot.Active(q), reopened)
        val marked = checkNotNull(store.markSending(q, owner))
        assertNull("a sent operation is not joined as a new start", store.begin(owner, op))
        assertEquals(1L, marked.serverAttempt)
    }

    @Test fun onlyTheExactDeletedRecordIsCleared() = runBlocking {
        store.read()
        val q = checkNotNull(store.begin(owner, op))
        assertFalse(store.finalizeEmpty(q))
        val marked = checkNotNull(store.markSending(q, owner))
        val s = checkNotNull(store.serverDeleted(marked, marked))
        val f = checkNotNull(store.startSdk(s, owner))
        val d = checkNotNull(store.sdkResult(f, f, true))
        assertFalse("an earlier revision", store.finalizeEmpty(f.copy(phase = DeletionPhase.FIREBASE_DELETED, sdkPending = false)))
        val later = checkNotNull(store.observe(d, restored = true, uid = null))
        assertFalse("a later revision of the same operation", store.finalizeEmpty(d))
        assertTrue(store.finalizeEmpty(later))
        assertEquals(DeletionSnapshot.Empty, store.read())
        assertEquals("a reopened writer reads the clear", DeletionSnapshot.Empty,
            DeletionRecordStore({ temp.root }, DeletionAdmissionStore()).read())
    }

    @Test fun B6_REAPPEND_revisionRemainsLockedThroughUse() = runBlocking {
        store.read()
        val q = checkNotNull(store.begin(owner, op))
        val entered = kotlinx.coroutines.CompletableDeferred<Unit>()
        val release = kotlinx.coroutines.CompletableDeferred<Unit>()
        kotlinx.coroutines.coroutineScope {
            val first = async {
                store.withCurrent(q) { entered.complete(Unit); release.await(); true }
            }
            entered.await()
            val next = async(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) { store.markSending(q, owner) }
            try {
                assertFalse("B6_REAPPEND revision waits", next.isCompleted)
            } finally { release.complete(Unit) }
            assertTrue("B6_REAPPEND exact read", first.await())
            val updated = checkNotNull(next.await())
            var calls = 0
            assertTrue("B6_REAPPEND new revision", store.withCurrent(updated) { calls++; true })
            assertFalse("B6_REAPPEND stale revision", store.withCurrent(q) { calls++; true })
            assertEquals("B6_REAPPEND stale callback count", 1, calls)
        }
    }

    @Test fun everyPublicationIsOrderedIncludingFailures() = runBlocking {
        val (_, first) = store.published { read() }
        val (q, second) = store.published { begin(owner, op) }
        checkNotNull(q)
        File(temp.root, "account_deletion/v1.pb").writeBytes(byteArrayOf(0, 3, 1))
        val (_, third) = store.published { read() }
        assertTrue(first.sequence < second.sequence && second.sequence < third.sequence)
        assertEquals(DeletionSnapshot.Active(q), second.snapshot)
        assertTrue(third.snapshot is DeletionSnapshot.Corrupt)
    }
}
