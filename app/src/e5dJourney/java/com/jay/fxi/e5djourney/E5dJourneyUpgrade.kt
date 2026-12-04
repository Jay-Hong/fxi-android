package com.jay.fxi.e5djourney

import android.content.Context
import android.os.Bundle
import android.os.SystemClock
import androidx.datastore.preferences.preferencesDataStoreFile
import com.jay.fxi.data.entitlements.PremiumAccessCoordinator
import dagger.hilt.android.EntryPointAccessors
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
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
                }
                onAnswerForTest = { order, intent, active ->
                    E5dJourneyRecord.add("d1", "answer order=$order intent=$intent active=$active")
                }
            }
            "release" -> {
                val ticket = extras.getLong("ticket", -1)
                val target = held[ticket] ?: return mapOf("released" to false, "ticket" to ticket)
                val ageMillis = (SystemClock.elapsedRealtimeNanos() - target.arrivedNanos) / 1_000_000
                target.release.countDown()
                return mapOf("released" to true, "ticket" to ticket, "ageMillis" to ageMillis)
            }
            "release-settlement" -> check(S106Control.prefs(context).edit().remove(S106Control.HOLD_SETTLEMENT).commit())
            "clear" -> {
                check(S106Control.prefs(context).edit().remove(HOLD_ENTITLEMENTS).remove(S106Control.HOLD_SETTLEMENT).commit())
                coordinator(context).onFreshApprovalRequiredForTest = null
                coordinator(context).onAnswerForTest = null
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
            "accessFile" to context.applicationContext
                .preferencesDataStoreFile(com.jay.fxi.data.entitlements.ACCESS_EPOCH_STORE_NAME).exists(),
            "cache" to cache(context)
        )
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
