package com.jay.fxi.ui.premium.graph

import com.jay.fxi.data.entitlements.PurgeResult
import com.jay.fxi.data.entitlements.PurgeScope
import com.jay.fxi.data.entitlements.purge.SettlementKeep
import com.jay.fxi.data.entitlements.purge.keepPremiseChanged
import com.jay.fxi.data.entitlements.purge.selectsUser
import com.jay.fxi.data.graph.GraphCapabilityScope
import com.jay.fxi.data.graph.GraphDataScope
import com.jay.fxi.data.graph.GraphRuntimeRetirement
import com.jay.fxi.data.graph.GraphV2RequestCoordinator
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext

/**
 * S4 RT01-B3: the named retirement methods retire coordinator memory first, then the screen holders supplied by the
 * mount, in one block without suspension on [main]. LIVE_SCOPE_SELECTED returns without accessing
 * [holders]. Otherwise it walks a copy of the holder collection and returns the coordinator's result
 * unchanged. NOTHING_TO_REMOVE means only that the coordinator newly removed nothing; the holders'
 * publication still runs.
 *
 * Caller preconditions: coordinator and holders belong to the same assembly, and holders use its
 * main dispatcher, fence supplier, gate and recorder. Selected named epochs must have ended permanently
 * and must never be reused or republished; capability rotation must invalidate the old use lifetime.
 * Selectors must be pure and give the same answer for the same scope throughout the call.
 * None of these is checked here. RT01 fixtures (graphB301) verify the same-assembly and same-main
 * wiring for their own assembly only; epoch permanence, the lifetime invalidation and selector purity
 * remain obligations of the issuer and of the caller that supplies the selectors.
 *
 * Do not call from coordinator event processing, a sink consumer call or a holder callback: calls
 * already on [main] can run inline in [withContext], so those calls would reenter runtime mutation.
 * Exceptions propagate. A coordinator exception reaches no holder; a holder exception does not roll
 * back the coordinator or earlier holders. This port excludes topic graphLoss, recorder and sink purge.
 */
internal class GraphRuntimeRetirementPort(
    private val coordinator: GraphV2RequestCoordinator,
    private val holders: () -> Collection<GraphV2ScreenStateHolder>,
    private val main: CoroutineDispatcher
) {
    /** After the confirmed read, retire and republish in one turn on the mount's dispatcher. */
    suspend fun retireOutside(keep: SettlementKeep, confirm: suspend () -> Boolean): PurgeResult = withContext(main) {
        if (!confirm()) return@withContext keepPremiseChanged()
        // Listed after the confirmation returns, so a holder mounted while it was suspended is handed over too.
        // Nothing below suspends: no holder can mount between this list and the answer.
        val mounted = holders().toList()
        val user = keep.axis == PurgeScope.USER
        val result = if (user) coordinator.retireScopes(keep::selectsUser)
            else coordinator.retireCapabilityOutside(keep)
        if (result == GraphRuntimeRetirement.LIVE_SCOPE_SELECTED) {
            return@withContext PurgeResult.Deferred("Graph runtime has a live selected scope")
        }
        for (holder in mounted) {
            if (user) holder.retireScopes(keep::selectsUser)
            else holder.republishAfterCapabilityRetirement()
        }
        if (result == GraphRuntimeRetirement.UNRESOLVED_SCOPE) {
            PurgeResult.Deferred("Graph runtime has unresolved originals")
        } else PurgeResult.Completed
    }

    suspend fun retireScopes(selects: (GraphDataScope) -> Boolean): GraphRuntimeRetirement = withContext(main) {
        val result = coordinator.retireScopes(selects)
        if (result != GraphRuntimeRetirement.LIVE_SCOPE_SELECTED) {
            holders().toList().forEach { it.retireScopes(selects) }
        }
        result
    }

    suspend fun retireCapabilities(selects: (GraphCapabilityScope) -> Boolean): GraphRuntimeRetirement = withContext(main) {
        val result = coordinator.retireCapabilities(selects)
        if (result != GraphRuntimeRetirement.LIVE_SCOPE_SELECTED) {
            holders().toList().forEach { it.retireCapabilities() }
        }
        result
    }
}
