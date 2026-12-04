package com.jay.fxi.data.entitlements

import com.jay.fxi.data.entitlements.control.ControlStoreTestStorage
import com.jay.fxi.data.entitlements.control.controlTestTimeout
import com.jay.fxi.data.entitlements.control.runReleaseTest
import com.jay.fxi.data.entitlements.purge.PurgeControlSnapshotRead
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * P3i-6b: the confirmed read a settlement target makes while the access owner's exclusion is held
 * for it. The exclusion holds a lock that cannot be entered twice, so the target reads through the
 * exclusion instead of the owner's ordinary transaction.
 */
class ExclusionScopedReadContractTest {
    @get:Rule val folder = TemporaryFolder()

    private suspend fun <R> open(name: String, body: suspend (ControlStoreTestStorage) -> R): R {
        val r = ControlStoreTestStorage(File(folder.root, "$name.preferences_pb"))
        try { return body(r) } finally { r.close() }
    }

    /** Leaves the owner's read-back unconfirmed, so its next confirmed read has to write. */
    private suspend fun ControlStoreTestStorage.loseAWrite() {
        storage.after = true
        val lost = runCatching { owner.markMayContainData(true, false) }.exceptionOrNull()
        assertTrue("B6_SCOPED premise lost write", lost is IOException)
    }

    @Test fun B6_SCOPED_readsOnlyWhileHeld() = runReleaseTest {
        val outside = this
        open("held") { r ->
            r.seed()
            r.owner.bindOwner("A")
            assertNull("B6_SCOPED no exclusion", r.owner.confirmedReadUnderExclusion())
            val result = r.owner.underExclusion { latest ->
                assertNotNull("B6_SCOPED entry confirmed", latest)
                // A target answers from its own coroutine, as the session loop does.
                val again = controlTestTimeout("scoped read under exclusion") {
                    outside.async(Dispatchers.Default) { r.owner.confirmedReadUnderExclusion() }.await()
                }
                assertNotNull("B6_SCOPED read while held", again)
                assertEquals("B6_SCOPED same record", latest!!.control.original, again!!.control.original)
                PurgeResult.Completed
            }
            assertEquals("B6_SCOPED action result", PurgeResult.Completed, result)
            assertNull("B6_SCOPED after release", r.owner.confirmedReadUnderExclusion())
        }
    }

    @Test fun B6_SCOPED_releaseDrainsAndRefuses() = runReleaseTest {
        val outside = this
        open("drain") { r ->
            r.seed()
            r.owner.bindOwner("A")
            r.loseAWrite()
            r.storage.before = true
            val pause = ControlStoreTestStorage.Pause()
            val leaving = CompletableDeferred<Unit>()
            var inFlight: Deferred<PurgeControlSnapshotRead?>? = null
            // Everything below but the storage runs on this test's one thread, which fixes the order.
            val held = outside.async(start = CoroutineStart.UNDISPATCHED) {
                r.owner.underExclusion { latest ->
                    assertNull("B6_SCOPED entry unconfirmed", latest)
                    r.storage.pause = pause
                    inFlight = outside.async(start = CoroutineStart.UNDISPATCHED) { r.owner.confirmedReadUnderExclusion() }
                    controlTestTimeout("scoped write reached") { pause.reached.await() }
                    leaving.complete(Unit)
                    PurgeResult.Completed
                }
            }
            controlTestTimeout("action left") { leaving.await() }
            // The action ran on to its release without yielding, so it is parked there by now.
            assertFalse("B6_SCOPED release waits for the read in flight", held.isCompleted)
            val late = outside.async(start = CoroutineStart.UNDISPATCHED) { r.owner.confirmedReadUnderExclusion() }
            assertFalse("B6_SCOPED late read queued", late.isCompleted)
            pause.release.complete(Unit)
            assertNotNull("B6_SCOPED read in flight confirms", controlTestTimeout("read in flight") { inFlight!!.await() })
            assertEquals("B6_SCOPED exclusion returns", PurgeResult.Completed, controlTestTimeout("exclusion") { held.await() })
            assertNull("B6_SCOPED read after the drain refused", controlTestTimeout("late read") { late.await() })
        }
    }

    @Test fun B6_SCOPED_failedReadIsUnconfirmed() = runReleaseTest {
        open("failed") { r ->
            r.seed()
            r.owner.bindOwner("A")
            r.loseAWrite()
            r.storage.before = true
            val result = r.owner.underExclusion { latest ->
                assertNull("B6_SCOPED entry unconfirmed", latest)
                r.storage.before = true
                assertNull("B6_SCOPED failed read", r.owner.confirmedReadUnderExclusion())
                val writes = r.storage.writes
                assertNotNull("B6_SCOPED later read confirms", r.owner.confirmedReadUnderExclusion())
                assertEquals("B6_SCOPED confirmation wrote the barrier", writes + 1, r.storage.writes)
                assertNotNull("B6_SCOPED confirmed read repeats", r.owner.confirmedReadUnderExclusion())
                assertEquals("B6_SCOPED no second barrier", writes + 1, r.storage.writes)
                PurgeResult.Completed
            }
            assertEquals("B6_SCOPED action result", PurgeResult.Completed, result)
        }
    }
}
