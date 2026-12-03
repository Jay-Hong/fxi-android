package com.jay.fxi.data.local

import com.jay.fxi.data.entitlements.PurgeScope
import com.jay.fxi.data.entitlements.purge.PurgeManifest
import com.jay.fxi.data.entitlements.purge.PurgeRequest
import com.jay.fxi.data.entitlements.purge.PurgeTargetAdapter
import com.jay.fxi.data.entitlements.purge.TargetOutcome
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.NoSuchFileException
import java.nio.file.attribute.BasicFileAttributes

/**
 * Settles the retired v1 bank order for one user-axis purge (P3-i step 4).
 *
 * **Dormant.** Nothing in production holds one: the manifest still classifies the store as handed over,
 * which the purge decision keeps outstanding, and the start-time sweep in [LegacyStorePurge] stays the
 * only thing that deletes it. P3-i step 6 assembles this adapter with the others. A structure test pins
 * the zero-reference state.
 *
 * The store belongs to no UID: every start deletes it whatever the cause, so this adapter checks the axis
 * and the target and nothing about owner or epoch — it never deletes more than a start already does.
 *
 * Done means verified absent, by a read after the sweep. The sweep alone cannot say so: when the
 * start-time sweep removes the same file first, `File.delete` answers `false` and the sweep reports a
 * refusal for a file that is gone; and a directory it could not see looks exactly like one that is not
 * there. So the directory is listed again with the sweep's own rule, and a directory that will not list
 * counts as absent only when the file system answers that nothing is at that path. Anything else is a
 * failure and the obligation stays owed.
 *
 * [datastoreDir] must be absolute: a relative path would be resolved against whatever directory the
 * process happens to run in.
 */
internal class RetiredStoresPurgeAdapter(
    private val datastoreDir: File,
    private val io: CoroutineDispatcher,
    private val sweep: (File) -> RetiredStoreSweep = RetiredStores::purge
) : PurgeTargetAdapter {

    init {
        require(datastoreDir.isAbsolute) { "the datastore directory must be an absolute path: $datastoreDir" }
    }

    override suspend fun purge(request: PurgeRequest): TargetOutcome {
        val caller = currentCoroutineContext()
        caller.ensureActive()
        if (request.target != PurgeManifest.byId(TARGET_ID)) {
            return TargetOutcome.Failed("request does not name the retired bank order target")
        }
        if (request.scope != PurgeScope.USER || PurgeScope.USER !in request.namespace.pending.scopes) {
            return TargetOutcome.Failed("retired bank order purge requires the user axis")
        }
        return try {
            withContext(io) {
                val swept = sweep(datastoreDir)
                val left = remaining()
                when {
                    left != null ->
                        TargetOutcome.Failed("retired bank order not verified absent: $left (sweep refused ${swept.failed})")
                    swept.deleted.isNotEmpty() -> TargetOutcome.Removed
                    else -> TargetOutcome.NothingToRemove
                }
            }.also { caller.ensureActive() }
        } catch (failure: Throwable) {
            caller.ensureActive()
            TargetOutcome.Failed("retired bank order sweep failed", failure)
        }
    }

    /** `null` when nothing backing a retired store is left, otherwise what could not be ruled out. Reads only. */
    private fun remaining(): String? {
        val listed = datastoreDir.list()
            ?: return if (absent()) null else "cannot list ${datastoreDir.path}"
        val left = listed.filter(RetiredStores::isRetiredStoreFile)
        return if (left.isEmpty()) null else "still present: ${left.sorted()}"
    }

    /**
     * Whether nothing is at [datastoreDir], asked of the path itself without following a link. Only "no such
     * file" answers yes — which a missing parent also gives, and rightly: nothing can be under it. Any other
     * refusal is thrown and fails the purge.
     */
    private fun absent(): Boolean = try {
        Files.readAttributes(datastoreDir.toPath(), BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
        false
    } catch (missing: NoSuchFileException) {
        true
    }

    companion object {
        const val TARGET_ID = "datastore:fxi_bank_preferences"
    }
}
