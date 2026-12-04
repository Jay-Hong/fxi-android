package com.jay.fxi.di

import android.content.Context
import android.os.SystemClock
import android.provider.Settings
import com.jay.fxi.admission.DeletionGate
import com.jay.fxi.data.auth.AuthFenceStream
import com.jay.fxi.data.auth.AuthGenerationSource
import com.jay.fxi.data.auth.AuthIdentityFence
import com.jay.fxi.data.entitlements.AccessPurgePort
import com.jay.fxi.data.entitlements.AccessRestartCoordinator
import com.jay.fxi.data.entitlements.DataStoreAccessEpochStore
import com.jay.fxi.data.entitlements.DeletionAdmissionStore
import com.jay.fxi.data.entitlements.DeletionPassOperation
import com.jay.fxi.data.entitlements.DeletionPreferenceInputs
import com.jay.fxi.data.entitlements.DeletionRecord
import com.jay.fxi.data.entitlements.DeletionRecordStore
import com.jay.fxi.data.entitlements.DeletionRetirementPort
import com.jay.fxi.data.entitlements.DeletionSettlementOwner
import com.jay.fxi.data.entitlements.DeletionSnapshot
import com.jay.fxi.data.entitlements.EpochIdGenerator
import com.jay.fxi.data.entitlements.SettlementWriterExclusion
import com.jay.fxi.data.entitlements.TerminalObligations
import com.jay.fxi.data.entitlements.control.BootReading
import com.jay.fxi.data.entitlements.control.BootReadingSource
import com.jay.fxi.data.entitlements.control.ControlNode
import com.jay.fxi.data.entitlements.control.FieldRead
import com.jay.fxi.data.entitlements.control.HoldRecoveryClosure
import com.jay.fxi.data.entitlements.control.SettlementExecutor
import com.jay.fxi.data.entitlements.purge.DerivedHereSettlementKeepPort
import com.jay.fxi.data.entitlements.purge.KnownRowKeepSettlement
import com.jay.fxi.data.entitlements.purge.SettlementKeepPort
import com.jay.fxi.data.entitlements.purge.SettlementPassHold
import com.jay.fxi.data.graph.FileGraphV2DiskStore
import com.jay.fxi.data.local.AppGraphCacheCutover
import com.jay.fxi.data.local.BackupableUserIntentStore
import com.jay.fxi.data.local.CacheService
import com.jay.fxi.data.local.CutoverSettlement
import com.jay.fxi.data.local.LastBankSelectionCutover
import com.jay.fxi.data.local.LegacyMigrationTarget
import com.jay.fxi.data.local.LegacyStorePurge
import com.jay.fxi.data.local.PurgeWriterLifetime
import com.jay.fxi.data.local.RatesCacheCutover
import com.jay.fxi.data.local.TopicLastKnownStore
import com.jay.fxi.data.local.freeGraphDeletionInputs
import com.jay.fxi.data.local.freeGraphWriters
import com.jay.fxi.data.local.freeTabDeletionInputs
import com.jay.fxi.data.local.freeTabWriters
import com.jay.fxi.data.local.graphSelectionWriters
import com.jay.fxi.data.local.userIntentDeletionInputs
import com.jay.fxi.data.local.userIntentWriters
import com.jay.fxi.data.remote.TopicRuntimeOwner
import com.jay.fxi.service.PushNotificationManager
import com.jay.fxi.subscription.RevenueCatIdentity
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import java.util.Optional
import javax.inject.Provider
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext

/**
 * P3i-6b: the settlement of the access journal, bound to the owners the app really runs.
 *
 * The access coordinator no longer settles a journal row itself. It asks its restart coordinator, which
 * asks the port given here, and that port is the settlement owner working on the same access store, the
 * same caches and the same topic runtime as everything else in the process.
 *
 * P3i-6c: the deletion terminal is bound too. The same owner is the pass, the terminal's obligations and the
 * deletion's retirement port; a pass with a deletion record closes the four preference writers for that
 * operation, and the gate's finalized release ends the closures. Opening account deletion in a production
 * build is not part of this module.
 */
@Module
@InstallIn(SingletonComponent::class)
internal object SettlementModule {

    /** The one record store of this installation, the same instance the application reads at start. */
    @Provides
    @Singleton
    fun provideDeletionRecordStore(
        @ApplicationContext context: Context,
        admission: DeletionAdmissionStore
    ): DeletionRecordStore = DeletionRecordStore.forInstallation(context, admission)

    /**
     * The topic runtime is asked for when a row is settled, not when this is built: the runtime depends
     * on the access coordinator, which depends on this.
     */
    @Provides
    @Singleton
    fun provideSettlementKeepPort(
        disk: FileGraphV2DiskStore,
        topicLastKnown: TopicLastKnownStore,
        runtime: Provider<TopicRuntimeOwner>,
        access: DataStoreAccessEpochStore
    ): SettlementKeepPort = DerivedHereSettlementKeepPort(
        disk = disk,
        topicLastKnown = topicLastKnown,
        graph = { runtime.get().settlementGraph(currentCoroutineContext()[DeletionPassOperation]?.operationId) },
        topicSession = { runtime.get().settlementSession(currentCoroutineContext()[DeletionPassOperation]?.operationId) },
        confirm = access::confirmedReadUnderExclusion
    )

    /**
     * P3i-6c: the one settlement owner of the process. Its pass, its terminal obligations and its retirement port are handed
     * out below from this instance; the releasing hook ends a finalized operation's writer closures under the gate's monitor.
     */
    @Provides
    @Singleton
    fun provideDeletionSettlementOwner(
        @ApplicationContext context: Context,
        access: DataStoreAccessEpochStore,
        records: DeletionRecordStore,
        ids: EpochIdGenerator,
        keep: SettlementKeepPort,
        graphSelection: BackupableUserIntentStore,
        cache: CacheService,
        rates: RatesCacheCutover,
        lastBank: LastBankSelectionCutover,
        graphCache: AppGraphCacheCutover,
        // The push manager depends on the access coordinator, so it is resolved when a pass first needs it.
        push: dagger.Lazy<PushNotificationManager>,
        retired: LegacyStorePurge,
        revenueCat: RevenueCatIdentity,
        generation: AuthGenerationSource
    ): DeletionSettlementOwner {
        val writers = DeletionPassWriters(
            listOf(graphSelectionWriters, userIntentWriters, freeGraphWriters, freeTabWriters), generation
        ) { DeletionGate.process }
        DeletionGate.process?.releasing = writers::release
        return DeletionSettlementOwner(
            owner = access,
            records = records,
            ids = ids,
            writers = writers,
            keep = keep,
            known = KnownRowKeepSettlement(keep, access::confirmedReadUnderExclusion)::settle,
            preferences = DeletionPreferenceInputs(
                graph = { graphSelection.deletionInputs(context, it) },
                userIntent = { context.userIntentDeletionInputs(it) },
                freeGraph = { context.freeGraphDeletionInputs(it) },
                freeTab = { context.freeTabDeletionInputs(it) }
            ),
            cutover = { target, cause, deletion ->
                when (target) {
                    "datastore:fxi_cache#rates" -> rates.settle(cache.retiredKeys, cause, deletion)
                    "datastore:fxi_cache#last_bank" -> lastBank.settle(cache.retiredKeys, cause, deletion)
                    "file:graph_cache" -> graphCache.settle(LegacyMigrationTarget.GRAPH_CACHE_FILES, cause, deletion)
                    "datastore:fxi_graph_preferences" ->
                        graphCache.settle(LegacyMigrationTarget.GRAPH_PREFERENCES, cause, deletion)
                    else -> CutoverSettlement.Failed(IllegalStateException("No cutover owns $target"))
                }
            },
            signals = setOf(rates.retrySignal, lastBank.retrySignal, graphCache.retrySignal),
            purgePush = { push.get().purgePushPreferences(it) },
            reopenPush = { push.get().reopenPushPreferenceWriters() },
            retiredBank = retired.deletionAdapter(Dispatchers.IO),
            // The push manager is resolved while a pass runs: a bound reference would resolve it while this is built.
            registration = { record -> push.get().settleDeleted(record) },
            cacheRemainder = { cache.settleTerminalRemainder() },
            retireOwner = revenueCat::retireOwner
        )
    }

    /** The pass. The journey's hold wraps it, and only it. */
    @Provides
    @Singleton
    fun provideAccessPurgePort(owner: DeletionSettlementOwner, hold: Optional<SettlementPassHold>): AccessPurgePort {
        val around = hold.orElse(null) ?: return owner
        return AccessPurgePort { around.around(owner::settle) }
    }

    @Provides
    fun provideTerminalObligations(owner: DeletionSettlementOwner): TerminalObligations = owner

    @Provides
    fun provideDeletionRetirementPort(owner: DeletionSettlementOwner): DeletionRetirementPort = owner

    /**
     * P3i-6c D5: the generation of the tracker that issued the fences, read through the fence stream so the two cannot differ.
     * The S5 fixture's tracker (frozen bytes) has none; that build creates no deletion record, so neither use below is reached.
     */
    @Provides
    fun provideAuthGenerationSource(fences: AuthFenceStream): AuthGenerationSource =
        fences as? AuthGenerationSource ?: AuthGenerationSource { error("This build's auth tracker has no generation") }

    /** The only place an [AccessRestartCoordinator] is made: one tracking lifetime of the access file per process. */
    @Provides
    @Singleton
    fun provideAccessRestartCoordinator(
        @ApplicationContext context: Context,
        access: DataStoreAccessEpochStore,
        purge: AccessPurgePort,
        admission: DeletionAdmissionStore
    ): AccessRestartCoordinator = AccessRestartCoordinator(
        owner = access,
        purge = purge,
        // Either reading says a deletion is not known to be absent. Without an installed gate the snapshot decides.
        deletionPending = {
            admission.deletionSnapshot.value != DeletionSnapshot.Empty ||
                DeletionGate.process?.let { it.capture() == null } == true
        },
        clock = BootReadingSource { bootReading(context) },
        drainLocal = ::drainedInThisProcess,
        previousClosure = ::closureOfEndedIssuer
    )
}

/** No build but the journey build holds a pass back; the journey binds one to look at the rows it seeds. */
@Module
@InstallIn(SingletonComponent::class)
internal abstract class SettlementBindingModule {
    @dagger.BindsOptionalOf
    abstract fun settlementPassHold(): SettlementPassHold
}

/**
 * P3i-6c D5: the four preference writers around a pass. An ordinary pass closes none and passes no fence. A pass with a
 * record — the gate's reflected Active record of its operation at SERVER_DELETED or later — marks all four closed for that
 * uid and operation at the current generation, then drains each, then passes no fence. [release] is the gate's releasing
 * hook: it ends that operation's closures at the generation current then.
 */
internal class DeletionPassWriters(
    private val writers: List<PurgeWriterLifetime>,
    private val generation: AuthGenerationSource,
    private val gate: () -> DeletionGate?
) : SettlementWriterExclusion {
    override suspend fun <T> withWritersClosed(record: DeletionRecord?, use: suspend (AuthIdentityFence?) -> T): T {
        if (record != null) {
            check(gate()?.reflectsDeleted(record.operationId) == true) { "The pass's record is not the gate's deleted record" }
            val at = generation.currentGeneration()
            writers.forEach { it.close(record.ownerUid, record.operationId, at) }
            writers.forEach { it.awaitWrites() }
        }
        return use(null)
    }

    fun release(uid: String, operationId: String) {
        val at = generation.currentGeneration()
        writers.forEach { it.release(uid, operationId, at) }
    }
}

/**
 * The boot the monotonic clock belongs to. Without a boot count the continuity of the clock is not
 * established, and the reading says so with a null id.
 */
private fun bootReading(context: Context): BootReading {
    val count = try {
        Settings.Global.getInt(context.contentResolver, Settings.Global.BOOT_COUNT)
    } catch (_: Settings.SettingNotFoundException) {
        null
    }
    return BootReading(count?.let { "boot-count:$it" }, SystemClock.elapsedRealtime())
}

/**
 * The drain of a hold this process issued.
 *
 * The access coordinator asks for it only after it saw, under its lock, no query in flight and no loss
 * candidate, and it uses the answer only if the same holds again at the same decision generation. So the
 * work registered at capture is the empty set and its entries are closed.
 *
 * This says nothing about data derived under the old grant; the settlement that follows answers for that.
 */
internal fun drainedInThisProcess(
    source: ControlNode,
    executor: SettlementExecutor,
    generation: Long
): HoldRecoveryClosure.SameProcess = HoldRecoveryClosure.SameProcess(
    source, executor, generation, entriesClosed = true, capturedWork = emptySet(), joinedWork = emptySet()
)

/**
 * The end of whoever issued a hold in an earlier process.
 *
 * The issuer is read from the hold itself: exactly one of the three id keys, holding a non-blank string.
 * This port is asked only about a hold this process did not issue, and the caller rejects an id equal to
 * the current one. One process has one tracking lifetime of the access file and the app is one process,
 * so a different id belongs to a process that is gone, and its caller and storage scope went with it.
 */
internal fun closureOfEndedIssuer(source: ControlNode, executor: SettlementExecutor): HoldRecoveryClosure.AfterRestart? {
    val key = ISSUER_KEYS.singleOrNull { it in source.names } ?: return null
    val issuer = (source.text(key) as? FieldRead.Present)?.value?.takeIf { it.isNotBlank() } ?: return null
    return HoldRecoveryClosure.AfterRestart(
        source, executor, issuer, previousCallerEnded = true, previousStorageScopeEnded = true
    )
}

private val ISSUER_KEYS = listOf("ownerTrackingLifetimeId", "originLifetimeId", "sessionId")
