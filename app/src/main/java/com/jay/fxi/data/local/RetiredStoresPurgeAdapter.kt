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

/** Settles retired bank files through the same stable parent used by startup. */
internal class RetiredStoresPurgeAdapter(
    private val parent: RetiredStoreParent,
    private val io: CoroutineDispatcher,
    private val sweep: ((File) -> RetiredStoreSweep)? = null
) : PurgeTargetAdapter {

    constructor(datastoreDir: File, io: CoroutineDispatcher, sweep: ((File) -> RetiredStoreSweep)? = null) :
        this(RetiredStoreParent(datastoreDir), io, sweep)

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
                val (swept, left) = parent.sweepAndInspect(sweep)
                when {
                    left.isNotEmpty() ->
                        TargetOutcome.Failed("retired bank order not verified absent: $left (sweep refused ${swept.failed})")
                    swept.deleted.isNotEmpty() -> TargetOutcome.Removed
                    else -> TargetOutcome.NothingToRemove
                }
            }.also { caller.ensureActive() }
        } catch (failure: Throwable) {
            caller.ensureActive()
            val reason = failure.message?.takeIf { it.startsWith("cannot list ") } ?: "retired bank order sweep failed"
            TargetOutcome.Failed(reason, failure)
        }
    }

    companion object {
        const val TARGET_ID = "datastore:fxi_bank_preferences"
    }
}
