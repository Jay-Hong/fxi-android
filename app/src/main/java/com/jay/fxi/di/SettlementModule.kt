package com.jay.fxi.di

import android.content.Context
import android.os.SystemClock
import android.provider.Settings
import com.jay.fxi.admission.DeletionGate
import com.jay.fxi.data.auth.AuthIdentityFence
import com.jay.fxi.data.entitlements.AccessPurgePort
import com.jay.fxi.data.entitlements.AccessRestartCoordinator
import com.jay.fxi.data.entitlements.DataStoreAccessEpochStore
import com.jay.fxi.data.entitlements.DeletionAdmissionStore
import com.jay.fxi.data.entitlements.DeletionPreferenceInputs
import com.jay.fxi.data.entitlements.DeletionRecord
import com.jay.fxi.data.entitlements.DeletionRecordStore
import com.jay.fxi.data.entitlements.DeletionSettlementOwner
import com.jay.fxi.data.entitlements.DeletionSnapshot
import com.jay.fxi.data.entitlements.EpochIdGenerator
import com.jay.fxi.data.entitlements.ObligationState
import com.jay.fxi.data.entitlements.SettlementWriterExclusion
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
import com.jay.fxi.data.local.RatesCacheCutover
import com.jay.fxi.data.local.TopicLastKnownStore
import com.jay.fxi.data.local.freeGraphDeletionInputs
import com.jay.fxi.data.local.freeTabDeletionInputs
import com.jay.fxi.data.local.userIntentDeletionInputs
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

/**
 * P3i-6b: the settlement of the access journal, bound to the owners the app really runs.
 *
 * The access coordinator no longer settles a journal row itself. It asks its restart coordinator, which
 * asks the port given here, and that port is the settlement owner working on the same access store, the
 * same caches and the same topic runtime as everything else in the process.
 *
 * Only the ordinary pass is bound. A row caused by an account deletion stays held: the pass runs without
 * a deletion record, and no build but the journey build can create one. Binding the deletion terminal
 * (the writers of every generation, the push and cache obligations) is a later unit.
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
        graph = { runtime.get().settlementGraph() },
        topicSession = { runtime.get().settlementSession() },
        confirm = access::confirmedReadUnderExclusion
    )

    /**
     * The settlement owner is built here and handed out as the pass only, so nothing can reach its
     * deletion terminal in a build that has not bound one.
     */
    @Provides
    @Singleton
    fun provideAccessPurgePort(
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
        hold: Optional<SettlementPassHold>
    ): AccessPurgePort {
        val owner = DeletionSettlementOwner(
            owner = access,
            records = records,
            ids = ids,
            writers = OrdinaryPassWriters,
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
            // Deletion terminal obligations: unbound in this unit, and unreachable without a deletion record.
            registration = { ObligationState.PENDING },
            cacheRemainder = { ObligationState.PENDING },
            retireOwner = revenueCat::retireOwner
        )
        val around = hold.orElse(null) ?: return owner
        return AccessPurgePort { around.around(owner::settle) }
    }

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
 * The ordinary pass touches none of the four preference writers, so it closes none and passes no fence.
 * A deletion record cannot arrive here: the deletion terminal is not bound in this unit.
 */
private object OrdinaryPassWriters : SettlementWriterExclusion {
    override suspend fun <T> withWritersClosed(record: DeletionRecord?, use: suspend (AuthIdentityFence?) -> T): T {
        check(record == null) { "The deletion terminal is not bound" }
        return use(null)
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
