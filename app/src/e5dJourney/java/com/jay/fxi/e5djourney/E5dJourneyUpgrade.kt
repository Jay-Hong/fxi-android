package com.jay.fxi.e5djourney

import android.content.Context
import android.os.Bundle
import android.os.SystemClock
import androidx.datastore.preferences.preferencesDataStoreFile
import com.jay.fxi.data.entitlements.AccessDecisionGeneration
import com.jay.fxi.data.entitlements.PremiumAccessCoordinator
import com.jay.fxi.data.entitlements.RefreshIntent
import dagger.hilt.android.EntryPointAccessors
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import okio.buffer
import okio.source

/**
 * P3i-6b D1 (design r2 §17): the upgrade journey's two stored holds and what it reads.
 *
 * The journey writes the v1.2.2 cache and both marks into the app's storage before the app's first process, so the
 * first start already holds. The settlement mark is [S106Control.HOLD_SETTLEMENT], which [E5dJourneySettlementHold]
 * reads at every pass; the entitlements mark is [HOLD_ENTITLEMENTS] in the same store. While it is stored, the
 * fixture server takes each `/api/entitlements` request under a ticket and chooses its answer only when the journey
 * releases that ticket. A process death ends a held request with the process.
 *
 * Each ticket names the coordinator query that sent it. When a request arrives its query has started and not ended, so
 * its order is among the coordinator's in-flight orders, and every earlier held request has already named its own: the
 * one in-flight order not yet named is this request's. When there is not exactly one, the order is unknown (-1). The ticket
 * also keeps the binding epoch of the same reading, for the record. The name only chooses which request to release: a query
 * can end without its answer, so no reading rests on it.
 * `arm` installs two of the coordinator's observers, both called under its lock: one records each floor the settlement
 * sets, the other each answer the coordinator takes, with its query's start order and intent. Late and fresh are read from
 * those lines, in the order the coordinator saw them.
 *
 * Nothing here decides access: the holds only wait, and every reading is of the real stores and the real coordinator.
 */
internal object E5dJourneyUpgrade {
    const val HOLD_ENTITLEMENTS = "hold-entitlements"

    /** A held request the journey never releases is answered after this, past the client's own read timeout. */
    private const val HOLD_MILLIS = 60_000L

    /** The query parameter only a request that may grant premium sends. */
    private const val FRESH_PREMIUM = "fresh_premium=true"

    private class Held(val ticket: Long, val arrivedNanos: Long, val order: Long, val epoch: Long, val premium: Boolean) {
        val release = CountDownLatch(1)
    }

    private val tickets = AtomicLong()
    private val held = ConcurrentHashMap<Long, Held>()
    private val named = HashSet<Long>()
    private val floors = CopyOnWriteArrayList<Long>()
    private val passes = ConcurrentHashMap<String, AtomicInteger>()
    @Volatile private var lastPass: String? = null

    private fun coordinator(context: Context): PremiumAccessCoordinator =
        EntryPointAccessors.fromApplication(context.applicationContext, E5dJourneyEntryPoint::class.java).premiumAccessCoordinator()

    private fun holding(context: Context) = S106Control.prefs(context).getBoolean(HOLD_ENTITLEMENTS, false)

    /** The order of the query whose request is arriving now (-1 when it cannot be told apart) and the binding epoch read with it. */
    private fun orderOf(context: Context): Pair<Long, Long> = synchronized(named) {
        val diagnostics = runBlocking { coordinator(context).recheckDiagnostics() }
        (diagnostics.inFlightOrders.filterNot { it in named }.singleOrNull()?.also { named += it } ?: -1L) to diagnostics.bindingEpoch
    }

    /**
     * Called by the fixture server on the request's own thread before it chooses an entitlements answer. Returns the
     * ticket the request was held under, or null when nothing is held.
     */
    fun awaitEntitlement(context: Context, request: String): Long? {
        if (!holding(context)) return null
        // Taken before the reading below, which waits for the coordinator's lock: the age counts from the request's arrival.
        val arrived = SystemClock.elapsedRealtimeNanos()
        val (order, epoch) = orderOf(context)
        val entry = Held(tickets.incrementAndGet(), arrived, order, epoch, FRESH_PREMIUM in request)
        // Recorded first: every ticket inspect lists already has its line.
        E5dJourneyRecord.add("d1", "entitlements held ticket=${entry.ticket} order=${entry.order} epoch=${entry.epoch} $request")
        held[entry.ticket] = entry
        // A clear between the mark's read above and this insert released the map without this ticket.
        if (!holding(context)) entry.release.countDown()
        val released = entry.release.await(HOLD_MILLIS, TimeUnit.MILLISECONDS)
        held.remove(entry.ticket)
        E5dJourneyRecord.add("d1", "entitlements ${if (released) "released" else "abandoned"} ticket=${entry.ticket}")
        return entry.ticket
    }

    /** S10-9 P-12: the stored death point, and the record the PID that died there left for the next one. */
    const val ARMED = "d1-armed"
    const val DIED = "d1-died"

    /** How often each P-12 point was reached in this PID. */
    private val reached = ConcurrentHashMap<String, AtomicInteger>()

    /**
     * S10-9 P-12: every journal row this PID read at a P-12 point, once each, in the order first read. Every row this PID settled
     * is here: a removal is saved only while the record is still the one its plan read (the settlement engine's
     * `applyIfCurrent`), and the `p12-targets-run` point reads the journal between the two.
     */
    private val seen = LinkedHashSet<String>()

    private fun see(context: Context) {
        val journal = S106Control.journal(context)
        if (!journal.getBoolean("present")) return
        val rows = journal.getString("raw").split("\n").filter { it.isNotBlank() }
        synchronized(seen) { seen += rows }
    }

    private fun seenRows(): List<String> = synchronized(seen) { seen.toList() }

    /**
     * S10-9 P-12: wraps the gate's observer after S106's, from the control provider, before the app's start. Every `p12-` point
     * the app passes is counted here.
     */
    fun install(context: Context) {
        val gate = com.jay.fxi.admission.DeletionGate.process ?: return
        val previous = gate.observe
        gate.observe = { key ->
            previous?.invoke(key)
            if (key.startsWith("p12-")) point(context, key)
        }
    }

    /**
     * At the stored point ([ARMED]) the PID records where it died, the journal it left, the rows it read ([seen]) and the
     * server's lines of its record (the `http` and `ws` streams, which hold every request a use would send), stores both
     * holds for the next PID — so the journey arms and answers before that PID settles — and ends. Elsewhere it counts and
     * reads the journal.
     */
    private fun point(context: Context, key: String) {
        reached.getOrPut(key) { AtomicInteger() }.incrementAndGet()
        E5dJourneyRecord.add("d1", "point $key")
        see(context)
        val stored = S106Control.prefs(context)
        if (stored.getString(ARMED, null) != key) return
        val page = checkNotNull(E5dJourneyRecord.page(0, E5dJourneyRecord.LIMIT, null)) { "the record could not be read" }
        val server = page.lines.filter { it.split('\t', limit = 4).getOrNull(2) in setOf("http", "ws") }
        val died = org.json.JSONObject().put("point", key).put("pid", android.os.Process.myPid())
            .put("journal", S106Control.journal(context))
            .put("seen", org.json.JSONArray(seenRows()))
            .put("server", org.json.JSONArray(server))
            .put("overflowed", page.overflowed)
            // S10-9 L4 (Astra design r1 B): which PID and record, its `d1` lines in order, the floors set, and the access file's
            // epochs and recovery intents, all read from what is already stored (this may run under the coordinator's lock).
            .put("nonce", E5dJourneyRecord.nonce)
            .put("d1", org.json.JSONArray(page.lines.filter { it.split('\t', limit = 4).getOrNull(2) == "d1" }))
            .put("floors", org.json.JSONArray(floors.toList()))
            .put("accessEpochs", S106Control.accessEpochs(context))
            .put("recoveryIntents", org.json.JSONObject(S106Control.recoveryIntents(context)))
        check(stored.edit().remove(ARMED).putString(DIED, died.toString())
            .putBoolean(S106Control.HOLD_SETTLEMENT, true).putBoolean(HOLD_ENTITLEMENTS, true).commit())
        android.os.Process.killProcess(android.os.Process.myPid())
    }

    /** Every settlement pass's outcome, counted; a line only when the outcome differs from the pass before. */
    fun pass(kind: String) {
        passes.getOrPut(kind) { AtomicInteger() }.incrementAndGet()
        if (lastPass != kind) {
            lastPass = kind
            E5dJourneyRecord.add("d1", "settlement pass $kind")
        }
    }

    fun command(context: Context, extras: Bundle): Map<String, Any?> {
        when (val action = extras.getString("action")) {
            "inspect" -> Unit
            "arm" -> coordinator(context).apply {
                onFreshApprovalRequiredForTest = { floor ->
                    floors += floor
                    E5dJourneyRecord.add("d1", "fresh floor=$floor")
                    // P-12 ④: the last removal is saved and the fresh request has not started.
                    point(context, "p12-fresh-floor")
                }
                onAnswerForTest = { order, intent, active ->
                    E5dJourneyRecord.add("d1", "answer order=$order intent=$intent active=$active")
                }
                // S10-9 L4 (Astra design r1 B; Sol r1 (d): P-12 ④ PID 1 only): each query the coordinator starts from here
                // on, recorded only (under its lock).
                if (extras.getBoolean("observeQueryStart", false)) {
                    onQueryStartedForTest = { order, _, origin, intent, _ ->
                        E5dJourneyRecord.add("d1", "query started order=$order origin=$origin intent=$intent")
                    }
                }
            }
            // S10-9 L4 (Astra design r1 B), P-12 ④ only: this PID's protected premium request before the floor. One this PID
            // already sent and was answered is used; otherwise the binding's current decision generation is pinned and one
            // FORCE_PREMIUM refresh is asked for, once, on its own worker (a query already running for the owner answers for it).
            // It is never asked again: whether the request reached the server is read from the record (`preFloor`).
            "prepare-pre-floor-query" -> {
                check(prepared == null) { "d1: the pre-floor query was already prepared in this PID" }
                val coordinator = coordinator(context)
                val served = preFloorRequest() != null
                val facts = coordinator.accessSnapshot.facts
                val inFlight = runBlocking { coordinator.recheckDiagnostics() }.inFlightOrders
                E5dJourneyRecord.add("d1", "prepare served=$served inFlight=$inFlight generation=${facts.decisionGeneration} " +
                    "binding=${facts.binding?.ownerUid}")
                prepared = if (served) "served" else "asked"
                if (!served) {
                    val generation = AccessDecisionGeneration(facts.decisionGeneration)
                    prepareScope.launch {
                        coordinator.refresh(RefreshIntent.FORCE_PREMIUM, requireDecisionGeneration = generation)
                        E5dJourneyRecord.add("d1", "prepare refresh returned")
                    }
                }
            }
            "release" -> {
                val ticket = extras.getLong("ticket", -1)
                val target = held[ticket] ?: return mapOf("released" to false, "ticket" to ticket)
                val ageMillis = (SystemClock.elapsedRealtimeNanos() - target.arrivedNanos) / 1_000_000
                target.release.countDown()
                return mapOf("released" to true, "ticket" to ticket, "ageMillis" to ageMillis)
            }
            "release-settlement" -> {
                val release = {
                    check(S106Control.prefs(context).edit().remove(S106Control.HOLD_SETTLEMENT).commit())
                }
                // S10-9 L4 (Astra design r1 B): P-12 ④ releases only once this PID's protected request is on the record. Sol r1
                // (e): the release and its line share the record's lock, so no pass the release lets run records first.
                if (extras.getBoolean("requirePreFloorQuery", false)) {
                    val premise = preFloorPremise(context)
                    check(premise["met"] == true) { "d1: no settlement release before this PID's protected request: $premise" }
                    E5dJourneyRecord.addWith("d1") {
                        release()
                        Unit to "settlement released"
                    }
                } else {
                    release()
                }
            }
            "clear" -> {
                check(S106Control.prefs(context).edit().remove(HOLD_ENTITLEMENTS).remove(S106Control.HOLD_SETTLEMENT).commit())
                coordinator(context).onFreshApprovalRequiredForTest = null
                coordinator(context).onAnswerForTest = null
                coordinator(context).onQueryStartedForTest = null
                held.values.forEach { it.release.countDown() }
            }
            else -> throw IllegalArgumentException("d1: unknown action $action")
        }
        val now = SystemClock.elapsedRealtimeNanos()
        return mapOf(
            "holdEntitlements" to holding(context),
            "holdSettlement" to S106Control.prefs(context).getBoolean(S106Control.HOLD_SETTLEMENT, false),
            "held" to held.values.sortedBy { it.ticket }.map {
                mapOf("ticket" to it.ticket, "ageMillis" to (now - it.arrivedNanos) / 1_000_000, "order" to it.order,
                    "epoch" to it.epoch, "premium" to it.premium)
            },
            "tickets" to tickets.get(),
            "floors" to floors.toList(),
            "passes" to passes.entries.associate { it.key to it.value.get() },
            "journal" to S106Control.journal(context).toString(),
            "died" to S106Control.prefs(context).getString(DIED, ""),
            "reached" to reached.entries.associate { it.key to it.value.get() },
            "seen" to seenRows(),
            "accessFile" to context.applicationContext
                .preferencesDataStoreFile(com.jay.fxi.data.entitlements.ACCESS_EPOCH_STORE_NAME).exists(),
            "cache" to cache(context),
            // S10-9 L4: once P-12 ④ prepared its request in this PID, how and whether its premise now holds.
            "prepared" to prepared,
            "preFloor" to prepared?.let { preFloorPremise(context) }
        )
    }

    /** S10-9 L4 (Astra design r1 B): how this PID's pre-floor request was prepared ("served" or "asked"), null before. */
    @Volatile private var prepared: String? = null

    private val prepareScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    /** The fresh premium request answered free, as the fixture server records it. */
    private const val PRE_FLOOR_REQUEST = "GET /api/entitlements q=$FRESH_PREMIUM -> entitlements free"

    /** This PID's first such request in its record: the line's sequence and text. */
    private fun preFloorRequest(): Pair<Int, String>? = E5dJourneyRecord.page(0, E5dJourneyRecord.LIMIT, null)?.lines.orEmpty()
        .map { it.split('\t', limit = 5) }
        .firstOrNull { it.getOrNull(2) == "http" && it.getOrNull(4).orEmpty().startsWith(PRE_FLOOR_REQUEST) }
        ?.let { it[0].toInt() to it[4] }

    /**
     * S10-9 L4 (Astra design r1 B): P-12 ④'s premise in this PID. Its protected request reached the server and was answered,
     * and the access file holds exactly two recovery intents, one per axis, of one session, both the access file's owner's and
     * each naming that axis's current epoch.
     */
    private fun preFloorPremise(context: Context): Map<String, Any?> {
        val request = preFloorRequest()
        val epochs = S106Control.accessEpochs(context)
        val owner = epochs.opt("owner")?.takeUnless { it == org.json.JSONObject.NULL }?.toString()
        val read = S106Control.recoveryIntents(context)
        val intents = read["intents"] as List<*>
        val typed = intents.filterIsInstance<Map<*, *>>()
        val user = typed.filter { it["axis"] == "USER" }
        val capability = typed.filter { it["axis"] == "CAPABILITY" }
        val met = request != null && epochs.optBoolean("readable") && owner != null && typed.size == 2 && intents.size == 2 &&
            user.size == 1 && capability.size == 1 &&
            user.single()["ownerUid"] == owner && capability.single()["ownerUid"] == owner &&
            user.single()["targetEpoch"] == epochs.optString("user") &&
            capability.single()["targetEpoch"] == epochs.optString("capability") &&
            user.single()["sessionId"] == capability.single()["sessionId"]
        return mapOf("met" to met, "requestSequence" to request?.first, "request" to request?.second,
            "epochs" to mapOf("readable" to epochs.optBoolean("readable"), "owner" to owner,
                "user" to epochs.optString("user"), "capability" to epochs.optString("capability")),
            "control" to read["control"], "intents" to intents)
    }

    /** The legacy `fxi_cache` file as it is on disk: its bytes' digest and the names of the keys it holds. */
    private fun cache(context: Context): Map<String, Any?> {
        val file = context.applicationContext.preferencesDataStoreFile("fxi_cache")
        if (!file.exists()) return mapOf("present" to false)
        val bytes = file.readBytes()
        val keys = kotlinx.coroutines.runBlocking {
            bytes.inputStream().use { input ->
                androidx.datastore.preferences.core.PreferencesSerializer.readFrom(input.source().buffer())
            }
        }.asMap().keys.map { it.name }.sorted()
        val digest = java.security.MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
        return mapOf("present" to true, "bytes" to bytes.size, "sha256" to digest, "keys" to keys)
    }
}
