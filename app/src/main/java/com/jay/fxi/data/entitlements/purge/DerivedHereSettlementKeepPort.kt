package com.jay.fxi.data.entitlements.purge

import com.jay.fxi.data.entitlements.PurgeResult
import com.jay.fxi.data.entitlements.PurgeScope
import com.jay.fxi.data.graph.FileGraphV2DiskStore
import com.jay.fxi.data.graph.GraphDataScope
import com.jay.fxi.data.graph.GraphRecorderPurge
import com.jay.fxi.data.graph.GraphRuntimeAssembly
import com.jay.fxi.data.graph.GraphV2DiskComponent
import com.jay.fxi.data.local.TopicLastKnownOwner
import com.jay.fxi.data.local.TopicLastKnownStore
import com.jay.fxi.data.remote.TopicSessionCoordinator
import com.jay.fxi.ui.premium.graph.GraphRuntimeRetirementPort
import com.jay.fxi.ui.premium.graph.GraphV2ScreenStateHolder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** The lifetime owner supplies this state under exclusion held through the target's answer. */
internal sealed interface SettlementOwner<out T> {
    /** Creation admission is closed, with no live instance or creation, installation or cleanup in progress. */
    data object ClosedAndAbsent : SettlementOwner<Nothing>
    data object Unconfirmed : SettlementOwner<Nothing>
    data class Installed<T>(val owner: T) : SettlementOwner<T>
}

internal class SettlementGraphOwners(
    val assembly: GraphRuntimeAssembly,
    holders: () -> Collection<GraphV2ScreenStateHolder>,
    val serialDispatcher: CoroutineDispatcher
) {
    val runtime = GraphRuntimeRetirementPort(assembly.coordinator, holders, serialDispatcher)
}

/**
 * Uses the actual writer stores. The graph and topic suppliers read their respective lifetime
 * owners without starting services. Installed owners stay owned until the call returns.
 * The runtime port must enumerate every holder from the same assembly on its serial dispatcher.
 */
internal class DerivedHereSettlementKeepPort(
    private val disk: FileGraphV2DiskStore,
    private val topicLastKnown: TopicLastKnownStore,
    private val graph: suspend () -> SettlementOwner<SettlementGraphOwners>,
    private val topicSession: suspend () -> SettlementOwner<TopicSessionCoordinator>,
    private val confirm: suspend () -> PurgeControlSnapshotRead?
) : SettlementKeepPort {
    override suspend fun retire(destination: KeepDestination, keep: SettlementKeep): PurgeResult {
        val fresh: suspend () -> Boolean = {
            val latest = try {
                confirm()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                null
            }
            currentCoroutineContext().ensureActive()
            latest?.let(keep::stillCurrent) == true
        }
        return try {
            when (destination) {
                KeepDestination.GRAPH_V2_GENERAL -> disk.retireOutside(GraphV2DiskComponent.GENERAL, keep, fresh)
                KeepDestination.GRAPH_V2_KRX -> disk.retireOutside(GraphV2DiskComponent.KRX, keep, fresh)
                KeepDestination.TOPIC_LAST_KNOWN -> retireTopicLastKnown(keep, fresh)
                KeepDestination.GRAPH_RECORDER -> when (val current = graph()) {
                    is SettlementOwner.Installed -> retireMemory(current.owner, keep, fresh)
                    SettlementOwner.ClosedAndAbsent -> checkedAbsence(fresh)
                    SettlementOwner.Unconfirmed -> PurgeResult.Deferred("Graph memory lifetime is unconfirmed")
                }
                KeepDestination.RUNTIME -> retireRuntime(keep, fresh)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Throwable) {
            PurgeResult.Failed(failure)
        }
    }

    private suspend fun retireTopicLastKnown(keep: SettlementKeep, fresh: suspend () -> Boolean): PurgeResult {
        if (keep.axis != PurgeScope.USER) return PurgeResult.Deferred("Topic last-known has no capability retirement")
        val owner = keep.currentOwnerUid?.let { TopicLastKnownOwner(it, keep.currentUserAccessEpoch) }
        val result = topicLastKnown.purgeAllExcept(owner, fresh) ?: return keepPremiseChanged()
        return if (result.remainingDisk || result.remainingPending) PurgeResult.Deferred("Topic last-known has a remainder")
        else PurgeResult.Completed
    }

    private suspend fun retireMemory(
        owners: SettlementGraphOwners,
        keep: SettlementKeep,
        fresh: suspend () -> Boolean
    ): PurgeResult = withContext(owners.serialDispatcher) {
        if (!fresh()) return@withContext keepPremiseChanged()
        val (recorder, sink, coordinator) = owners.assembly.let { Triple(it.recorder, it.sink, it.coordinator) }
        val remaining = if (keep.axis == PurgeScope.USER) {
            if (recorder.purge(keep::selectsUser) == GraphRecorderPurge.LIVE_SCOPE_SELECTED) {
                return@withContext PurgeResult.Deferred("Graph recorder has a live selected scope")
            }
            sink.purge(keep::selectsUser)
            coordinator.purgeRecoveryCaptures(keep::selectsUser)
            recorder.state.value.scope?.let(keep::selectsUser) == true ||
                sink.hasOutsideScopes(keep::selectsUser) || coordinator.hasOutsideRecoveryCaptures(keep::selectsUser)
        } else {
            val plan = recorder.captureKrxMemoryPurgePlan(keep)
                ?: return@withContext PurgeResult.Deferred("Graph recorder capability premise is unconfirmed")
            val outcome = recorder.purgeKrxMemory(plan) + sink.purgeKrxMemory(plan) +
                coordinator.purgeKrxRecoveryCaptures(plan)
            val remainder = recorder.hasOutsideOriginals(plan) || sink.hasOutsideOriginals(plan) ||
                coordinator.hasOutsideRecoveryCaptures(plan)
            outcome.unresolved || remainder
        }
        if (remaining) PurgeResult.Deferred("Graph memory has unresolved originals or a remainder") else PurgeResult.Completed
    }

    private suspend fun retireRuntime(keep: SettlementKeep, fresh: suspend () -> Boolean): PurgeResult {
        val session = when (val current = topicSession()) {
            is SettlementOwner.Installed -> current.owner.retireOutside(keep, fresh)
            SettlementOwner.ClosedAndAbsent -> checkedAbsence(fresh)
            SettlementOwner.Unconfirmed -> PurgeResult.Deferred("Topic session lifetime is unconfirmed")
        }
        if (session != PurgeResult.Completed) return session
        return when (val current = graph()) {
            is SettlementOwner.Installed -> current.owner.runtime.retireOutside(keep, fresh)
            SettlementOwner.ClosedAndAbsent -> checkedAbsence(fresh)
            SettlementOwner.Unconfirmed -> PurgeResult.Deferred("Graph runtime lifetime is unconfirmed")
        }
    }

    private suspend fun checkedAbsence(fresh: suspend () -> Boolean): PurgeResult =
        if (fresh()) PurgeResult.Completed else keepPremiseChanged()
}

internal fun SettlementKeep.selectsUser(scope: GraphDataScope): Boolean =
    currentOwnerUid == null || scope.uid != currentOwnerUid || scope.userAccessEpoch != currentUserAccessEpoch

internal fun keepPremiseChanged(): PurgeResult = PurgeResult.Deferred("Keep premise changed or unconfirmed")
