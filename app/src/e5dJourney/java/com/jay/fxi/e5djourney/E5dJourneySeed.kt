package com.jay.fxi.e5djourney

import android.app.Activity
import android.app.Application
import android.content.Context
import android.net.ConnectivityManager
import android.os.Bundle
import android.os.SystemClock
import com.jay.fxi.data.entitlements.PremiumAccessCoordinator
import com.jay.fxi.data.entitlements.TopicAccessSnapshot
import com.jay.fxi.ui.premium.PremiumTopicScreenState
import dagger.hilt.android.EntryPointAccessors
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext

/**
 * S10-9 L2 seed journey. `prepare-cold` stores [OBSERVE], [HOLD_LIVE] and D1's entitlements hold for the next PID.
 * `prepare-offline` stores [OBSERVE] and [CUT] and removes both holds.
 *
 * With [OBSERVE] set, the control provider installs the gate observer before Application.onCreate. The two display
 * store entry points record each call with the coordinator's published access snapshot, or `unarmed` before `arm`.
 * At the graph holder's final publication point, the observer records the first chart presence for each holder and
 * subsequent changes. This includes publications the screen never adopts. Each Activity records its creation before
 * its first frame.
 *
 * [HOLD_LIVE] delays topic snapshot and USD graph tab responses and the queued WebSocket acknowledgement and snapshots.
 * A waiter resumes on release, clear or its [HOLD_MILLIS] timeout. The release command records its boundary before
 * removing the hold and opening the latch. [CUT] answers entitlements requests by closing the connection.
 *
 * `arm` attaches the access publication callback and the premium consumer's screen listener. Registration delivers the
 * current screen on Main. The record follows changes to banner, owner, tab and KB price from then on;
 * a screen state published and replaced before `arm` is not in the record.
 */
internal object E5dJourneySeed {
    const val OBSERVE = "seed-observe"
    const val HOLD_LIVE = "seed-hold-live"
    const val CUT = "seed-cut-entitlements"

    private const val HOLD_MILLIS = 60_000L

    @Volatile private var coordinator: PremiumAccessCoordinator? = null
    @Volatile private var stopScreen: (() -> Unit)? = null
    private var stopObserving: (() -> Unit)? = null
    // The control provider serializes commands, including retries of release-live.
    private var releaseMarked = false
    @Volatile private var lastScreen: String? = null
    @Volatile private var firstHeldNanos = 0L

    /** Opened once per PID by `release-live` or `clear`; nothing held after that waits. */
    private val live = CountDownLatch(1)
    private val held = AtomicInteger()
    private val reads = java.util.concurrent.ConcurrentHashMap<String, AtomicInteger>()

    /** WebSocket answers keep their arrival order: one thread, in order, held or not. */
    private val sender = Executors.newSingleThreadExecutor { Thread(it, "e5dj-seed-ws").apply { isDaemon = true } }

    private fun marked(context: Context, key: String) = S106Control.prefs(context).getBoolean(key, false)

    private fun describe(snapshot: TopicAccessSnapshot): String = snapshot.facts.let {
        "rev=${snapshot.revision} uid=${it.binding?.ownerUid} gen=${it.binding?.authGeneration} " +
            "owner=${it.recordFence?.ownerUid} epoch=${it.recordFence?.userAccessEpoch} allowed=${it.userAllowed} decision=${it.decisionGeneration}"
    }

    /** Called on Main by the control provider after the upgrade fixture has installed its observer. */
    fun install(context: Context) {
        if (!marked(context, OBSERVE) || stopObserving != null) return
        val gate = com.jay.fxi.admission.DeletionGate.process ?: return
        val previous = gate.observe
        val charts = mutableMapOf<String, ChartObservation>()
        val observer: (String) -> Unit = { key ->
            previous?.invoke(key)
            if (key.startsWith("l2-read-")) read(key.removePrefix("l2-read-"))
            if (key.startsWith("l2-chart ")) {
                val (holder, tab, shown) = key.removePrefix("l2-chart ").split(' ')
                val chart = charts.getOrPut(holder) { ChartObservation(charts.size + 1) }
                if (chart.shown != shown) {
                    chart.shown = shown
                    E5dJourneyRecord.add("seed", "chart holder=${chart.id} tab=$tab shown=$shown")
                }
            }
        }
        gate.observe = observer
        val app = context.applicationContext as Application
        app.registerActivityLifecycleCallbacks(activities)
        stopObserving = {
            app.unregisterActivityLifecycleCallbacks(activities)
            if (gate.observe === observer) gate.observe = previous
        }
        E5dJourneyRecord.add("seed", "installed pid=${android.os.Process.myPid()}")
    }

    private class ChartObservation(val id: Int, var shown: String? = null)

    private val activities = object : Application.ActivityLifecycleCallbacks {
        override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {
            E5dJourneyRecord.add("seed", "activity ${activity.javaClass.simpleName}")
        }

        override fun onActivityStarted(activity: Activity) = Unit
        override fun onActivityResumed(activity: Activity) = Unit
        override fun onActivityPaused(activity: Activity) = Unit
        override fun onActivityStopped(activity: Activity) = Unit
        override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
        override fun onActivityDestroyed(activity: Activity) = Unit
    }

    private fun read(what: String) {
        reads.getOrPut(what.substringBefore(' ')) { AtomicInteger() }.incrementAndGet()
        E5dJourneyRecord.add("seed", "read $what access=${coordinator?.accessSnapshot?.let(::describe) ?: "unarmed"}")
    }

    private fun waitLive(what: String) {
        val now = SystemClock.elapsedRealtimeNanos()
        if (held.getAndIncrement() == 0) firstHeldNanos = now
        val released = live.await(HOLD_MILLIS, TimeUnit.MILLISECONDS)
        E5dJourneyRecord.add("seed", "${if (released) "released" else "abandoned"} $what")
    }

    /** Called by the fixture server on the request's own thread before it answers a topic snapshot or graph tab request. */
    fun holdLive(context: Context, what: String) {
        if (!marked(context, HOLD_LIVE) || live.count == 0L) return
        E5dJourneyRecord.add("seed", "held $what")
        waitLive(what)
    }

    /**
     * Called by the fixture server for a WebSocket acknowledgement and the snapshots after it: run in arrival order on one
     * thread while this PID observes, held until `release-live` while [HOLD_LIVE] is stored; inline otherwise.
     */
    fun deferLive(context: Context, what: String, send: () -> Unit) {
        if (!marked(context, OBSERVE)) return send()
        val holding = marked(context, HOLD_LIVE) && live.count != 0L
        // Recorded before it waits: every held answer the journey counts already has its line.
        if (holding) E5dJourneyRecord.add("seed", "held $what")
        sender.execute {
            if (holding) waitLive(what)
            send()
        }
    }

    /** Called by the fixture server before it answers an entitlements request: true when the answer is a closed connection. */
    fun cut(context: Context): Boolean = marked(context, CUT)

    private fun onMain(block: () -> Unit) = runBlocking { withContext(Dispatchers.Main) { block() } }

    fun command(context: Context, extras: Bundle): Map<String, Any?> {
        when (val action = extras.getString("action")) {
            "inspect" -> Unit
            "arm" -> {
                val accessCoordinator = EntryPointAccessors
                    .fromApplication(context.applicationContext, E5dJourneyEntryPoint::class.java).premiumAccessCoordinator()
                if (coordinator == null) {
                    coordinator = accessCoordinator
                    accessCoordinator.onAccessPublishedForTest = { E5dJourneyRecord.add("seed", "access ${describe(it)}") }
                    E5dJourneyRecord.add("seed", "armed access ${describe(accessCoordinator.accessSnapshot)}")
                }
                if (stopScreen == null) onMain {
                    val app = context.applicationContext as com.jay.fxi.FXiApplication
                    val consumer = runCatching { app.topicRuntimeOwner.get().consumer }.getOrNull() ?: return@onMain
                    stopScreen = consumer.addScreenListener(::screen)
                }
            }
            "release-live" -> {
                if (!releaseMarked) {
                    E5dJourneyRecord.add("seed", "release-live held=${held.get()}")
                    releaseMarked = true
                }
                check(S106Control.prefs(context).edit().remove(HOLD_LIVE).commit())
                val ageMillis = if (held.get() == 0) -1L else (SystemClock.elapsedRealtimeNanos() - firstHeldNanos) / 1_000_000
                live.countDown()
                return mapOf("released" to true, "held" to held.get(), "ageMillis" to ageMillis)
            }
            "prepare-cold" -> check(S106Control.prefs(context).edit().putBoolean(OBSERVE, true).putBoolean(HOLD_LIVE, true)
                .putBoolean(E5dJourneyUpgrade.HOLD_ENTITLEMENTS, true).commit())
            "prepare-offline" -> check(S106Control.prefs(context).edit().putBoolean(OBSERVE, true).putBoolean(CUT, true)
                .remove(HOLD_LIVE).remove(E5dJourneyUpgrade.HOLD_ENTITLEMENTS).commit())
            "connect" -> check(S106Control.prefs(context).edit().remove(CUT).commit())
            "clear" -> {
                check(S106Control.prefs(context).edit().remove(OBSERVE).remove(HOLD_LIVE).remove(CUT).commit())
                live.countDown()
                coordinator?.onAccessPublishedForTest = null
                coordinator = null
                onMain {
                    stopScreen?.invoke()
                    stopScreen = null
                    lastScreen = null
                    stopObserving?.invoke()
                    stopObserving = null
                }
            }
            else -> throw IllegalArgumentException("seed: unknown action $action")
        }
        val network = context.getSystemService(ConnectivityManager::class.java).activeNetwork != null
        val published = EntryPointAccessors.fromApplication(context.applicationContext, E5dJourneyEntryPoint::class.java)
            .premiumAccessCoordinator().accessSnapshot.facts
        return mapOf(
            "observe" to marked(context, OBSERVE),
            "holdLive" to marked(context, HOLD_LIVE),
            "cut" to marked(context, CUT),
            "armed" to (coordinator != null),
            "screenArmed" to (stopScreen != null),
            "held" to held.get(),
            "heldAgeMillis" to if (held.get() == 0) -1L else (SystemClock.elapsedRealtimeNanos() - firstHeldNanos) / 1_000_000,
            "reads" to reads.entries.associate { it.key to it.value.get() },
            "network" to network,
            "screen" to lastScreen,
            // The capability axis's epoch is the fence's third field, read by position: no source of this flavor names that
            // axis's product (E5dJourneyStructureTest). A reordered fence fails the journey's capability intent check.
            "access" to mapOf("uid" to published.binding?.ownerUid, "epoch" to published.recordFence?.userAccessEpoch,
                "capabilityEpoch" to published.recordFence?.component3(), "allowed" to published.userAllowed)
        )
    }

    /** On Main, from the consumer: the initial projection and changes to its recorded fields. */
    private fun screen(state: PremiumTopicScreenState) {
        val ui = state.ui
        val line = "banner=${state.banner?.text} owner=${ui.owner?.identity?.uid}/${ui.owner?.grantEpoch} " +
            "tab=${ui.selectedTab} kb=${ui.alertQuotes["kb"]}"
        if (line == lastScreen) return
        lastScreen = line
        E5dJourneyRecord.add("seed", "screen $line")
    }

}
