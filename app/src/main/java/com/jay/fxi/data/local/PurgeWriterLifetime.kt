package com.jay.fxi.data.local

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.PreferencesSerializer
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.preferencesDataStoreFile
import com.jay.fxi.BuildConfig
import com.jay.fxi.admission.DeletionGate
import com.jay.fxi.admission.ReleaseAdmission
import com.jay.fxi.data.auth.AuthIdentityFence
import com.jay.fxi.shouldStartAppOwnedServices
import com.jay.fxi.data.entitlements.purge.PurgeRequest
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.NoSuchFileException
import java.nio.file.attribute.BasicFileAttributes
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okio.buffer
import okio.source

internal interface PreferenceWriter {
    fun accepts(owner: AuthIdentityFence): Boolean
    suspend fun <T> write(owner: AuthIdentityFence, body: suspend () -> T): T?
}

/** In-memory stores keep the producer's original cancellation and exception semantics. */
internal object DirectPreferenceWriter : PreferenceWriter {
    override fun accepts(owner: AuthIdentityFence): Boolean = true
    override suspend fun <T> write(owner: AuthIdentityFence, body: suspend () -> T): T = body()
}

/**
 * Serializes physical mutations of one file. Each queued operation carries its original auth fence.
 *
 * P3i-6c D5: [deletion] is the process's deletion gate, absent where no deletion read runs. A write waits for that read and
 * is then refused for the uid of a locked deletion, or for every uid while the state is unreadable; [accepts] answers true
 * before the read. A deletion operation's [close] refuses every generation of its uid until that operation's [release].
 */
internal class PurgeWriterLifetime(
    private val deletion: () -> DeletionGate? = ::processDeletionGate
) : PreferenceWriter {
    private val retiredThrough = HashMap<String, Long>()
    private val closures = HashMap<String, String>()
    private val released = HashSet<String>()
    private val writing = Mutex()

    // The gate's monitor is taken and left before this writer's own; the gate's release calls in under its monitor.
    override fun accepts(owner: AuthIdentityFence): Boolean =
        deletion()?.writerAdmits(owner.uid) != false && acceptsFence(owner)

    @Synchronized
    private fun acceptsFence(owner: AuthIdentityFence): Boolean =
        owner.uid !in closures && owner.authGeneration > (retiredThrough[owner.uid] ?: Long.MIN_VALUE)

    override suspend fun <T> write(owner: AuthIdentityFence, body: suspend () -> T): T? {
        deletion()?.awaitRead()
        return writing.withLock {
            currentCoroutineContext().ensureActive()
            if (!accepts(owner)) return@withLock null
            // Once a DataStore edit starts, await its own acknowledgement even if the UI goes away.
            withContext(NonCancellable) { body() }
        }
    }

    /**
     * P3i-6c D5: marks [uid] closed for [operationId], refusing every generation of it, and raises its threshold to
     * [generation]. Does not wait. A call for an operation already released closes nothing.
     */
    @Synchronized
    fun close(uid: String, operationId: String, generation: Long) {
        if (operationId in released) return
        retiredThrough[uid] = maxOf(retiredThrough[uid] ?: Long.MIN_VALUE, generation)
        closures[uid] = operationId
    }

    /**
     * P3i-6c D5: ends [operationId]'s own closure of [uid]. Generations through [generation], the current one at release, stay
     * refused; only a generation issued afterwards writes.
     */
    @Synchronized
    fun release(uid: String, operationId: String, generation: Long) {
        released += operationId
        if (closures[uid] != operationId) return
        closures.remove(uid)
        retiredThrough[uid] = maxOf(retiredThrough[uid] ?: Long.MIN_VALUE, generation)
    }

    suspend fun closeAndDrain(owner: AuthIdentityFence) {
        synchronized(this) {
            retiredThrough[owner.uid] = maxOf(retiredThrough[owner.uid] ?: Long.MIN_VALUE, owner.authGeneration)
        }
        // Any work that has not entered the edit is now refused, including jobs still in a producer queue.
        awaitWrites()
    }

    suspend fun awaitWrites() = writing.withLock { }
}

/** The installed gate, where this process reads the deletion state at all: its app-owned services start. */
internal fun processDeletionGate(): DeletionGate? = DeletionGate.process?.takeIf {
    shouldStartAppOwnedServices(ReleaseAdmission.isOpen, BuildConfig.BENCHMARK_NO_DATA_MODE)
}

/**
 * The settlement owner keeps a replacement login out until deletion and its persisted check finish.
 * A missing fence is reserved for cold recovery with no retiring writer in this process.
 */
internal class PreferencePurgeInputs<T>(
    val store: T,
    val drain: suspend (PurgeRequest) -> Unit,
    val readPersisted: suspend () -> Preferences
)

/** The delegate and disk reader get their backing file from one name and the application context. */
internal class PreferenceWriterFile(
    private val name: String,
    private val openDelegate: (Context) -> DataStore<Preferences>
) {
    val writers = PurgeWriterLifetime()
    private var binding: BoundPreferenceFile? = null

    fun open(context: Context): DataStore<Preferences> = bind(context).first.dataStore

    @Synchronized
    private fun bind(context: Context): Pair<BoundPreferenceFile, File> {
        val app = context.applicationContext
        val file = app.preferencesDataStoreFile(name).absoluteFile
        val bound = binding ?: BoundPreferenceFile(openDelegate(app), file, writers).also { binding = it }
        require(bound.file == file) { "Preference writer belongs to a different file or DataStore" }
        return bound to file
    }

    fun <T> inputs(
        context: Context,
        store: T,
        actualStore: DataStore<Preferences>,
        owner: AuthIdentityFence?
    ): PreferencePurgeInputs<T> {
        val (bound, file) = bind(context)
        return bound.inputs(store, actualStore, file, owner)
    }
}

internal class BoundPreferenceFile(
    val dataStore: DataStore<Preferences>,
    val file: File,
    private val writers: PurgeWriterLifetime
) {
    fun <T> inputs(
        store: T,
        actualStore: DataStore<Preferences>,
        expectedFile: File,
        owner: AuthIdentityFence?
    ): PreferencePurgeInputs<T> {
        require(actualStore === dataStore && expectedFile == file) { "Preference writer belongs to a different file or DataStore" }
        return PreferencePurgeInputs(
            store,
            drain = { request ->
                if (owner != null) {
                    require(owner.uid == request.namespace.ownerUid) { "Preference retirement owner mismatch" }
                    writers.closeAndDrain(owner)
                } else {
                    // Cold recovery has no retiring writer in this process. Still wait for any active edit.
                    writers.awaitWrites()
                }
            },
            readPersisted = { withContext(Dispatchers.IO) { readPreferenceFile(file) } }
        )
    }
}

internal suspend fun readPreferenceFile(file: File): Preferences {
    val attributes = try {
        Files.readAttributes(file.toPath(), BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
    } catch (_: NoSuchFileException) {
        return emptyPreferences()
    }
    require(attributes.isRegularFile) { "Preference target is not a regular file" }
    return file.source().buffer().use { PreferencesSerializer.readFrom(it) }
}
