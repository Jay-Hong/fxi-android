package com.jay.fxi.data.entitlements.purge

import com.jay.fxi.data.entitlements.PurgeScope
import com.jay.fxi.data.graph.GraphRuntimeAssembly
import com.jay.fxi.data.graph.GraphV2DiskComponent
import com.jay.fxi.data.graph.GraphV2DiskStore
import com.jay.fxi.data.graph.GraphV2PurgeAdapter
import com.jay.fxi.data.local.TopicLastKnownStore
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** The caller supplies the writer stores, the open assembly and its serial dispatcher. */
internal fun derivedHereAdapters(
    topic: TopicLastKnownStore,
    disk: GraphV2DiskStore,
    assembly: GraphRuntimeAssembly,
    serialDispatcher: CoroutineDispatcher
): Map<String, PurgeTargetAdapter> = mapOf(
    "datastore:fxi_topic_last_known" to TopicLastKnownPurgeAdapter(topic),
    "file:graph_v2_general" to GraphV2PurgeAdapter(disk, GraphV2DiskComponent.GENERAL),
    "file:graph_v2_krx" to GraphV2PurgeAdapter(disk, GraphV2DiskComponent.KRX),
    GraphRecorderPurgeAdapter.TARGET_ID to GraphRecorderPurgeAdapter(
        assembly.recorder, assembly.sink, assembly.coordinator, serialDispatcher
    )
).mapValues { (id, adapter) ->
    PurgeTargetAdapter { request ->
        val caller = currentCoroutineContext()
        caller.ensureActive()
        val namespace = request.namespace
        val pending = namespace.pending
        val needsUserEpoch = request.scope == PurgeScope.USER || adapter is GraphV2PurgeAdapter
        val result = try {
            when {
                request.target != PurgeManifest.byId(id) || request.scope !in request.target.scopes ||
                    request.scope !in pending.scopes -> TargetOutcome.Failed("Target or axis mismatch for $id")
                pending.ownerUid.isNullOrBlank() || namespace.ownerUid != pending.ownerUid ->
                    TargetOutcome.Failed("Missing or mismatched owner for $id")
                (needsUserEpoch && namespace.currentUserAccessEpoch.isNullOrBlank()) ||
                    (request.scope == PurgeScope.CAPABILITY && namespace.currentKrxCapabilityEpoch.isNullOrBlank()) ->
                    TargetOutcome.Failed("Missing current epoch for $id")
                else -> adapter.purge(request)
            }
        } catch (failure: Throwable) {
            caller.ensureActive()
            return@PurgeTargetAdapter TargetOutcome.Failed("Cleanup failed for $id", failure)
        }
        caller.ensureActive()
        result
    }
}
