package com.jay.fxi

import com.jay.fxi.admission.DeletionGate
import com.jay.fxi.data.entitlements.DeletionPublicationSink
import com.jay.fxi.data.entitlements.DeletionRecordStore
import com.jay.fxi.data.entitlements.DeletionAdmissionStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.media.AudioAttributes
import android.media.RingtoneManager
import android.os.Build
import android.util.Log
import com.google.firebase.FirebaseApp
import com.google.firebase.crashlytics.FirebaseCrashlytics
import com.jay.fxi.admission.ReleaseAdmission
import com.jay.fxi.data.alerts.AlertFamilyRefresherRegistry
import com.jay.fxi.service.FXiMessagingService
import com.jay.fxi.data.entitlements.AuthAccessBinder
import com.jay.fxi.data.free.FreeSnapshotScheduler
import com.jay.fxi.data.free.InstallSeedPrefetch
import com.jay.fxi.data.local.LastBankSelectionCutover
import com.jay.fxi.data.local.LegacyStorePurge
import com.jay.fxi.data.local.RatesCacheCutover
import com.jay.fxi.data.remote.TopicRuntimeOwner
import dagger.hilt.android.HiltAndroidApp
import javax.inject.Inject
import javax.inject.Provider

/** A delayed family callback acquires the original delivery's monitor for the whole publication. */
internal fun FXiMessagingService.showAlertNotification(
    message: FXiMessagingService.ReceivedAlert,
    type: String,
    familyAdmitted: () -> Boolean = { true }
) {
    val gate = message.permit.gate
    gate.effects?.before("banner", type)
    val entered = gate.use(message.permit) {
        showAlertNotification(message, type, familyAdmitted, message.permit)
    }
    gate.effects?.after("banner", type, entered != null)
}

internal fun shouldStartAppOwnedServices(
    releaseAdmissionOpen: Boolean,
    benchmarkNoData: Boolean
): Boolean = releaseAdmissionOpen && !benchmarkNoData

internal fun shouldEnableCrashlytics(
    debug: Boolean,
    benchmarkNoData: Boolean,
    releaseAdmissionOpen: Boolean,
    crashCollectionAllowed: Boolean
): Boolean = crashCollectionAllowed && !debug && shouldStartAppOwnedServices(releaseAdmissionOpen, benchmarkNoData)

/**
 * Everything an admitted process starts, in one place that can be called without an `Application`.
 *
 * Written as a function taking the eight starts rather than as statements in `onCreate`,
 * because some of them are silent when they do not happen. A missing [bindAccess] or
 * [startFreeSnapshots] shows up as an app that never signs in or never refreshes; a missing
 * [purgeRetiredStores] looks exactly like a phone that had nothing left to delete, and a missing
 * [prefetchInstallSeed] only moves the seed read to the scheduler's first use. Grouping them
 * makes the quiet ones fail the same way as the loud ones — all eight run, or the list is wrong and
 * `FXiApplicationStartTest` says so.
 */
internal fun startAppOwnedServices(
    bindAccess: () -> Unit,
    prefetchInstallSeed: () -> Unit,
    startFreeSnapshots: () -> Unit,
    startTopicOwner: () -> Unit,
    launchRateMigration: () -> Unit,
    startAlertFamilies: () -> Unit,
    launchLastBankMigration: () -> Unit,
    purgeRetiredStores: () -> Unit
) {
    // The single process-wide auth -> access-state funnel. Identity only: it binds the owner and
    // retries a journalled purge, and issues no entitlement query of its own.
    bindAccess()

    // Reads the install seed ahead on IO and returns at once (S4 CUT-CC1); creates it on a fresh install.
    prefetchInstallSeed()

    // The single owner of every free-snapshot refresh. Starting it only binds identity and arms
    // deadlines; nothing is fetched until a screen says which tab is on show.
    startFreeSnapshots()

    // Install the process consumer and all inputs before the rate cache cutover may delete v1 keys.
    startTopicOwner()
    launchRateMigration()
    startAlertFamilies()
    launchLastBankMigration()

    // Deletes the v1 stores this build has replaced (`ANDROID_V2_PLAN.md §7 S1.5`). Nothing waits on it
    // and nothing v2 reads what it removes, so it goes last and answers to no one.
    purgeRetiredStores()
}

@HiltAndroidApp
class FXiApplication : Application() {

    /**
     * A [Provider], so the binder — and the `FirebaseAuth` it observes — is not constructed during
     * member injection, which runs before the explicit [FirebaseApp.initializeApp] below. A
     * non-admitted process never resolves it at all.
     */
    @Inject
    lateinit var authAccessBinder: Provider<AuthAccessBinder>

    /** A [Provider] for the same reason: it observes `FirebaseAuth`. */
    @Inject
    lateinit var freeSnapshotScheduler: Provider<FreeSnapshotScheduler>

    /** A [Provider]: its failure report resolves Crashlytics, so it is resolved after admission and Firebase. */
    @Inject
    internal lateinit var installSeedPrefetch: Provider<InstallSeedPrefetch>

    /** Resolve only after admission and Firebase initialization, like the other identity owners. */
    @Inject
    internal lateinit var topicRuntimeOwner: Provider<TopicRuntimeOwner>

    @Inject
    internal lateinit var ratesCacheCutover: Provider<RatesCacheCutover>

    @Inject
    internal lateinit var alertFamilies: Provider<AlertFamilyRefresherRegistry>

    @Inject
    internal lateinit var lastBankSelectionCutover: Provider<LastBankSelectionCutover>

    /**
     * Not a [Provider]: it holds a context and a scope and observes nothing, so constructing it
     * during member injection costs nothing and orders nothing against Firebase.
     */
    @Inject
    lateinit var legacyStorePurge: LegacyStorePurge

    internal val deletionGate = DeletionGate.install()
    @Inject internal lateinit var deletionAdmission: Provider<DeletionAdmissionStore>
    private val startup = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var readJob: Job? = null
    private var startConfirmedServices: (() -> Unit)? = null

    internal fun readDeletionState() {
        if (readJob?.isActive == true) return
        readJob = startup.launch {
            deletionGate.observe?.invoke("read-start")
            deletionGate.beforeRead?.invoke()
            val result = withContext(Dispatchers.IO) {
                // S10-6: the writer's own ordered publication, failures included; null only when no publication was made.
                val sink = DeletionPublicationSink()
                try {
                    withContext(sink) {
                        DeletionRecordStore.forInstallation(this@FXiApplication, deletionAdmission.get()).read()
                    }
                } catch (cancelled: kotlinx.coroutines.CancellationException) {
                    throw cancelled
                } catch (failure: RuntimeException) {
                    Log.w(TAG, "Deletion state could not be read", failure)
                }
                deletionGate.observe?.invoke("read-result")
                // The projection itself may be what failed: the ordered failure is published to the gate either way.
                sink.last ?: DeletionRecordStore.publishUnavailable(runCatching { deletionAdmission.get() }.getOrNull())
            }
            deletionGate.observe?.invoke("read-resumed")
            deletionGate.restored(result.snapshot, result.sequence)
            deletionGate.observe?.invoke("read-complete")
        }
    }

    /** The confirmed services start on the first move to Empty: a normal read, or an approved deletion release. */
    private fun onDeletionOpened() {
        startup.launch {
            synchronized(deletionGate) {
                if (deletionGate.capture() != null) {
                    startConfirmedServices?.let { start ->
                        startConfirmedServices = null
                        start()
                    }
                }
            }
        }
    }

    override fun onCreate() {
        deletionGate.observe?.invoke("application-start")
        super.onCreate()

        val releaseAdmissionOpen = ReleaseAdmission.isOpen
        val appOwnedServicesOpen = shouldStartAppOwnedServices(
            releaseAdmissionOpen = releaseAdmissionOpen,
            benchmarkNoData = BuildConfig.BENCHMARK_NO_DATA_MODE
        )
        if (!appOwnedServicesOpen) {
            Log.i(TAG, "D24-OFF/no-data process: app-owned services remain disabled.")
            return
        }

        // Firebase's own provider/transport is outside the app data-plane zero assertion,
        // but explicit collection is still opened only for an admitted application.
        FirebaseApp.initializeApp(this)
        startConfirmedServices = {
            startAppOwnedServices(
                bindAccess = { authAccessBinder.get().start() },
                prefetchInstallSeed = { installSeedPrefetch.get().launch() },
                startFreeSnapshots = { freeSnapshotScheduler.get().start() },
                startTopicOwner = { topicRuntimeOwner.get().start() },
                launchRateMigration = { ratesCacheCutover.get().launch() },
                startAlertFamilies = { alertFamilies.get().start() },
                launchLastBankMigration = { lastBankSelectionCutover.get().launch() },
                purgeRetiredStores = { legacyStorePurge.start() }
            )

            FirebaseCrashlytics.getInstance().apply {
                setCrashlyticsCollectionEnabled(
                    shouldEnableCrashlytics(
                        debug = BuildConfig.DEBUG,
                        benchmarkNoData = BuildConfig.BENCHMARK_NO_DATA_MODE,
                        releaseAdmissionOpen = releaseAdmissionOpen,
                        crashCollectionAllowed = BuildConfig.CRASH_COLLECTION_ALLOWED
                    )
                )
            }

            // App-owned local notification surface.
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val channel = NotificationChannel(
                    FXiMessagingService.CHANNEL_RATE_ALERTS,
                    "환율 알림",
                    NotificationManager.IMPORTANCE_HIGH
                ).apply {
                    description = "환율 목표 도달 시 알림"
                    enableVibration(true)
                    vibrationPattern = longArrayOf(0, 250, 200, 250)
                    setSound(
                        RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION),
                        AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_NOTIFICATION)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                            .build()
                    )
                }
                getSystemService(NotificationManager::class.java)?.createNotificationChannel(channel)
            }

            // App-owned subscription transport. The deletion finalizer may already have configured it while locked;
            // configuration happens once either way (S10-6 design record §RC 5).
            if (!com.jay.fxi.subscription.SdkRevenueCatPort.configure(this)) {
                Log.w(TAG, "RevenueCat API key is missing. Subscription features will be disabled.")
            }
        }
        deletionGate.opened = ::onDeletionOpened
        readDeletionState()
    }

    companion object {
        private const val TAG = "FXiApplication"
    }
}
