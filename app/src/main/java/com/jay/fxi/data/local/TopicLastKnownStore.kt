package com.jay.fxi.data.local

import android.content.Context
import android.os.SystemClock
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.jay.fxi.admission.DeletionGate
import com.jay.fxi.domain.model.RateSanity
import com.jay.fxi.domain.model.RateSourceSets
import com.jay.fxi.domain.model.TopicDollarIndex
import com.jay.fxi.domain.model.TopicQuote
import com.jay.fxi.domain.model.TopicRates
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.datetime.Instant
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

// Keep the literal beside the declaration: BackupRulesLedgerTest resolves same-file constants.
private const val TOPIC_LAST_KNOWN_NAME = "fxi_topic_last_known"
private const val WRITE_THROTTLE_MILLIS = 5_000L

private val Context.topicLastKnownDataStore: DataStore<Preferences> by preferencesDataStore(
    name = TOPIC_LAST_KNOWN_NAME
)

/** The user axis only; a KRX capability epoch must never enter this store. */
internal data class TopicLastKnownOwner(val uid: String, val userAccessEpoch: String) {
    init {
        require(uid.isNotBlank())
        require(userAccessEpoch.isNotBlank())
    }
}

/** One JSON string per `(uid, userAccessEpoch, kind)` preferences key. */
internal enum class TopicLastKnownKind { FX_USD, FX_JPY, FX_EUR, TETHER, DXY }

internal data class TopicLastKnownRetirement(
    val removedPending: Int,
    val removedDisk: Int,
    val remainingPending: Boolean,
    val remainingDisk: Boolean
)

internal fun interface TopicLastKnownClock {
    fun elapsedRealtimeMillis(): Long
}

@Serializable
private data class StoredTopicQuote(val source: String, val asset: String, val rate: Double, val at: String)

@Serializable
private data class StoredDollarIndex(val rate: Double, val at: String, val source: String)

private val lastKnownJson = Json { ignoreUnknownKeys = true }
private val lastKnownKeyPattern = Regex(
    "(topic_last_known_(?:[0-9a-f]{2})+_(?:[0-9a-f]{2})+)_(" +
        TopicLastKnownKind.entries.joinToString("|") { it.name } + ")"
)

/**
 * S3-R2 storage boundary. A caller must obtain a fresh server premium approval before [restore].
 * Restored prices are display seeds only, never ACK, delivery, freshness or silence evidence.
 *
 * Values are validated before writing and after reading. Offers coalesce by kind to a deadline
 * measured from the first offer; purge fences queued writes before deleting retired namespaces.
 * Hilt hands it to the topic runtime factory, whose sessions restore from it and offer adopted live rates;
 * the process owner starts that runtime; no purger registers this store yet.
 */
@Singleton
internal class TopicLastKnownStore internal constructor(
    private val dataStore: DataStore<Preferences>,
    private val clock: TopicLastKnownClock,
    private val throttleMillis: Long,
    private val scope: CoroutineScope
) {
    @Inject constructor(@ApplicationContext context: Context) : this(
        context.topicLastKnownDataStore,
        TopicLastKnownClock { SystemClock.elapsedRealtime() },
        WRITE_THROTTLE_MILLIS,
        CoroutineScope(SupervisorJob() + Dispatchers.IO)
    )

    private data class OwnerKind(val owner: TopicLastKnownOwner, val kind: TopicLastKnownKind)
    private data class PendingWrite(var json: String, val deadline: Long)

    private val stateLock = Any()
    private val writeMutex = Mutex()
    private val pending = mutableMapOf<OwnerKind, PendingWrite>()
    private val retiredNamespaces = mutableSetOf<String>()
    private val keptEpochByUid = mutableMapOf<String, String?>()
    private val seenNamespaces = mutableSetOf<String>()

    /** Called under [stateLock]; a purge fences even epochs with no key yet. */
    private fun isRetired(owner: TopicLastKnownOwner, namespace: String): Boolean =
        namespace in retiredNamespaces ||
            (keptEpochByUid.containsKey(owner.uid) && keptEpochByUid[owner.uid] != owner.userAccessEpoch)

    /** Empty [TopicRates] when absent; invalid entries must never become a display seed. */
    suspend fun restore(owner: TopicLastKnownOwner): TopicRates {
        // S10-9 L2: the seed journey counts display reads where they begin. Production leaves the observer unset.
        DeletionGate.process?.observe?.invoke("l2-read-topic ${owner.uid} ${owner.userAccessEpoch}")
        val namespace = namespace(owner)
        synchronized(stateLock) {
            if (isRetired(owner, namespace)) return TopicRates()
            seenNamespaces += namespace
        }

        val preferences = dataStore.data.first()
        val quotes = mutableListOf<TopicQuote>()
        for (kind in TopicLastKnownKind.entries) {
            val raw = preferences[key(owner, kind)] ?: continue
            if (kind == TopicLastKnownKind.DXY) continue
            val entries = try {
                lastKnownJson.decodeFromString<List<StoredTopicQuote>>(raw)
            } catch (_: SerializationException) {
                continue // The kind cannot be parsed; other kinds remain readable.
            } catch (_: IllegalArgumentException) {
                continue
            }
            entries.forEach { entry ->
                if (accepts(kind, entry.source, entry.asset, entry.rate)) {
                    val at = try { Instant.parse(entry.at) } catch (_: IllegalArgumentException) { null }
                    if (at != null) quotes += TopicQuote(entry.source, entry.asset, entry.rate, at)
                }
            }
        }

        val dollarIndex = preferences[key(owner, TopicLastKnownKind.DXY)]?.let { raw ->
            val entry = try {
                lastKnownJson.decodeFromString<StoredDollarIndex>(raw)
            } catch (_: SerializationException) {
                null
            } catch (_: IllegalArgumentException) {
                null
            }
            entry?.takeIf { RateSanity.isPlausible(it.rate) }?.let {
                val at = try { Instant.parse(it.at) } catch (_: IllegalArgumentException) { null }
                at?.let { time -> TopicDollarIndex(it.rate, time, it.source) }
            }
        }
        val rates = TopicRates(dollarIndex = dollarIndex).merge(quotes)
        return if (synchronized(stateLock) { isRetired(owner, namespace) }) TopicRates() else rates
    }

    /** Non-suspending ingress; implementation will coalesce changed values within five seconds. */
    fun offer(owner: TopicLastKnownOwner, rates: TopicRates) {
        val namespace = namespace(owner)
        val values = TopicLastKnownKind.entries.mapNotNull { kind ->
            jsonFor(kind, rates)?.let { kind to it }
        }
        synchronized(stateLock) {
            if (isRetired(owner, namespace)) return
            seenNamespaces += namespace
            val deadline = clock.elapsedRealtimeMillis() + throttleMillis
            values.forEach { (kind, json) ->
                val target = OwnerKind(owner, kind)
                val existing = pending[target]
                if (existing != null) {
                    existing.json = json
                } else {
                    pending[target] = PendingWrite(json, deadline)
                    scope.launch { flushAtDeadline(target) }
                }
            }
        }
    }

    /**
     * Fences concrete lifetimes observed by ingress or on disk. A new authorized epoch may use
     * this store afterward. The caller excludes new authority while the sweep is in progress.
     * A null result means a confirmation failed, possibly after the pending fence was installed.
     */
    suspend fun purgeAllExcept(
        current: TopicLastKnownOwner?,
        confirm: suspend () -> Boolean = { true }
    ): TopicLastKnownRetirement? = writeMutex.withLock {
        val keep = current?.let(::namespace)
        if (!confirm()) return@withLock null
        val removedPending = synchronized(stateLock) {
            val retired = pending.keys.filter { namespace(it.owner) != keep }
            val seen = seenNamespaces.filter { it != keep }
            retiredNamespaces += seen
            seenNamespaces.removeAll(seen.toSet())
            retired.forEach { pending.remove(it) }
            retired.size
        }

        var removedDisk = 0
        var confirmed = false
        val caller = currentCoroutineContext()
        // An accepted edit can outlive a cancelled await. Hold the sweep mutex until its answer.
        withContext(NonCancellable) {
            dataStore.edit { preferences ->
                val retired = outsideKeys(preferences, keep)
                caller.ensureActive()
                confirmed = confirm()
                caller.ensureActive()
                if (confirmed) {
                    synchronized(stateLock) { retiredNamespaces += retired.values }
                    retired.keys.forEach { preferences.remove(stringPreferencesKey(it)) }
                    removedDisk = retired.size
                }
            }
        }
        caller.ensureActive()
        if (!confirmed) return@withLock null
        val remainingDisk = outsideKeys(dataStore.data.first(), keep).isNotEmpty()
        val remainingPending = synchronized(stateLock) { pending.keys.any { namespace(it.owner) != keep } }
        TopicLastKnownRetirement(removedPending, removedDisk, remainingPending, remainingDisk)
    }

    private fun outsideKeys(preferences: Preferences, keep: String?): Map<String, String> = buildMap {
        for ((key, value) in preferences.asMap()) {
            val name = key.name
            val match = lastKnownKeyPattern.matchEntire(name)
                ?: error("Unclassified topic last-known key")
            check(value is String) { "Unreadable topic last-known key" }
            val namespace = match.groupValues[1]
            if (namespace != keep) put(name, namespace)
        }
    }

    /**
     * S3-P1: removes every namespace of [uid] except `(uid, keepEpoch)` — on disk and still pending — and answers whether
     * anything was there. Returns after disk removal; late offers and in-flight reads of retired epochs are fenced.
     */
    suspend fun purgeUser(uid: String, keepEpoch: String?): Boolean = writeMutex.withLock {
        require(uid.isNotBlank())
        val uidPrefix = "topic_last_known_${hex(uid)}_"
        val keepPrefix = keepEpoch?.let { "${uidPrefix}${hex(it)}_" }
        fun isRetiredKey(name: String): Boolean =
            name.startsWith(uidPrefix) && (keepPrefix == null || !name.startsWith(keepPrefix))

        val removedPending = synchronized(stateLock) {
            keptEpochByUid[uid] = keepEpoch
            val retired = pending.keys.filter { target ->
                target.owner.uid == uid && target.owner.userAccessEpoch != keepEpoch
            }
            retired.forEach { target ->
                retiredNamespaces += namespace(target.owner)
                pending.remove(target)
            }
            retired.isNotEmpty()
        }

        var removedDisk = false
        dataStore.edit { preferences ->
            val keys = preferences.asMap().keys.map { it.name }.filter(::isRetiredKey)
            synchronized(stateLock) {
                keys.forEach { name ->
                    val epochHex = name.removePrefix(uidPrefix).substringBefore('_')
                    retiredNamespaces += "$uidPrefix$epochHex"
                }
            }
            keys.forEach { name -> preferences.remove(stringPreferencesKey(name)) }
            removedDisk = keys.isNotEmpty()
            check(preferences.asMap().keys.none { isRetiredKey(it.name) }) {
                "retired topic last-known keys remain for owner"
            }
        }
        removedPending || removedDisk
    }

    private suspend fun flushAtDeadline(target: OwnerKind) {
        while (true) {
            val remaining = synchronized(stateLock) { pending[target]?.deadline?.minus(clock.elapsedRealtimeMillis()) }
                ?: return
            if (remaining <= 0) break
            delay(remaining)
        }
        writeMutex.withLock {
            val value = synchronized(stateLock) {
                val namespace = namespace(target.owner)
                if (isRetired(target.owner, namespace)) {
                    pending.remove(target)
                    null
                } else {
                    pending.remove(target)
                }
            } ?: return@withLock
            dataStore.edit { preferences ->
                val key = key(target.owner, target.kind)
                preferences[key] = value.json
            }
        }
    }

    private fun jsonFor(kind: TopicLastKnownKind, rates: TopicRates): String? {
        if (kind == TopicLastKnownKind.DXY) {
            val index = rates.dollarIndex?.takeIf { RateSanity.isPlausible(it.rate) } ?: return null
            return lastKnownJson.encodeToString(StoredDollarIndex(index.rate, index.at.toString(), index.source))
        }
        val entries = rates.quotes.mapNotNull { (key, quote) ->
            if (key != quote.key || !accepts(kind, quote.source, quote.asset, quote.rate)) null
            else StoredTopicQuote(quote.source, quote.asset, quote.rate, quote.at.toString())
        }
        return entries.takeIf { it.isNotEmpty() }?.let { lastKnownJson.encodeToString(it) }
    }

    private fun accepts(kind: TopicLastKnownKind, source: String, asset: String, rate: Double): Boolean {
        if (!RateSanity.isPlausible(rate)) return false
        return when (kind) {
            TopicLastKnownKind.FX_USD -> asset == "usd-krw" && source in RateSourceSets.FX_RATE_SOURCES
            TopicLastKnownKind.FX_JPY -> asset == "jpy-krw" && source in RateSourceSets.FX_RATE_SOURCES
            TopicLastKnownKind.FX_EUR -> asset == "eur-krw" && source in RateSourceSets.FX_RATE_SOURCES
            TopicLastKnownKind.TETHER -> asset == "usdt-krw" && source in RateSourceSets.EXCHANGES
            TopicLastKnownKind.DXY -> false
        }
    }

    private fun namespace(owner: TopicLastKnownOwner): String =
        "topic_last_known_${hex(owner.uid)}_${hex(owner.userAccessEpoch)}"

    private fun key(owner: TopicLastKnownOwner, kind: TopicLastKnownKind): Preferences.Key<String> =
        stringPreferencesKey("${namespace(owner)}_${kind.name}")

    private fun hex(value: String): String = buildString {
        val digits = "0123456789abcdef"
        value.toByteArray(Charsets.UTF_8).forEach { byte ->
            val unsigned = byte.toInt() and 0xff
            append(digits[unsigned ushr 4])
            append(digits[unsigned and 0x0f])
        }
    }
}
