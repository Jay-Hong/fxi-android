package com.jay.fxi.data.entitlements

import android.content.Context
import androidx.datastore.core.CorruptionException
import androidx.datastore.core.DataStoreFactory
import androidx.datastore.core.FileStorage
import androidx.datastore.core.Serializer
import androidx.datastore.core.Storage
import androidx.datastore.preferences.core.PreferencesSerializer
import androidx.datastore.preferences.core.preferencesOf
import androidx.datastore.preferences.core.stringPreferencesKey
import com.jay.fxi.data.auth.AuthIdentityFence
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.attribute.BasicFileAttributes
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okio.Buffer
import okio.buffer
import okio.sink

@Serializable
internal data class DeletionFile(val schemaVersion: Int, val record: DeletionRecord?)

internal object DeletionFileSerializer : Serializer<DeletionFile> {
    private val entry = stringPreferencesKey("deletion")
    override val defaultValue = DeletionFile(1, null)

    private fun checked(payload: String): String {
        val hash = java.security.MessageDigest.getInstance("SHA-256").digest(payload.toByteArray(Charsets.UTF_8))
        return hash.joinToString("") { "%02x".format(it) } + "\n" + payload
    }

    override suspend fun readFrom(input: InputStream): DeletionFile {
        val bytes = input.readBytes()
        val prefs = PreferencesSerializer.readFrom(Buffer().write(bytes))
        if (prefs.asMap().keys != setOf(entry)) throw CorruptionException("missing or extra deletion fields")
        val value = prefs.asMap()[entry] as? String ?: throw CorruptionException("invalid deletion field")
        val payload = value.substringAfter('\n', "")
        if (value != checked(payload)) throw CorruptionException("deletion checksum mismatch")
        try {
            val version = Json.parseToJsonElement(payload).jsonObject["schemaVersion"]?.jsonPrimitive?.intOrNull
            if (version != 1) throw CorruptionException("unsupported deletion version: $version")
            val file = Json.decodeFromString<DeletionFile>(payload)
            val canonical = Buffer()
            PreferencesSerializer.writeTo(preferencesOf(entry to checked(Json.encodeToString(file))), canonical)
            if (!bytes.contentEquals(canonical.readByteArray())) throw CorruptionException("noncanonical deletion file")
            return file
        } catch (bad: IllegalArgumentException) {
            throw CorruptionException("invalid deletion record", bad)
        } catch (bad: IllegalStateException) {
            throw CorruptionException("invalid deletion fields", bad)
        }
    }

    override suspend fun writeTo(t: DeletionFile, output: OutputStream) {
        val sink = output.sink().buffer()
        PreferencesSerializer.writeTo(preferencesOf(entry to checked(Json.encodeToString(t))), sink)
        sink.flush()
    }
}

private fun fileStorage(file: File): Storage<DeletionFile> = FileStorage(DeletionFileSerializer) { file }

/** One confirmed publication and its process-wide order. Every gate reflection carries the pair it was given. */
internal data class DeletionPublication(val snapshot: DeletionSnapshot, val sequence: Long)

/**
 * Receives the publication made inside the writer's serial section by the store call it wraps. Installed in the
 * caller's coroutine context, so the existing call signatures are unchanged; a call that publishes nothing leaves
 * the previous publication of the process.
 */
internal class DeletionPublicationSink : kotlin.coroutines.AbstractCoroutineContextElement(Key) {
    companion object Key : kotlin.coroutines.CoroutineContext.Key<DeletionPublicationSink>
    @Volatile var last: DeletionPublication? = null
        internal set
}

internal class DeletionRecordStore(
    private val noBackupRoot: () -> File,
    private val admission: DeletionProjection,
    private val storage: (File) -> Storage<DeletionFile> = ::fileStorage
) {
    companion object {
        private val mutex = Mutex()
        private var processOwner: DeletionRecordStore? = null

        // Guarded by [mutex]: the order of every publication made in this process.
        private var sequence = 0L
        private var lastPublication = DeletionPublication(DeletionSnapshot.Closed, 0)

        @Synchronized
        fun forInstallation(context: Context, admission: DeletionProjection): DeletionRecordStore {
            val current = processOwner
            if (current != null) {
                check(current.admission === admission)
                return current
            }
            val app = context.applicationContext
            return openInstallation(app, admission).also { processOwner = it }
        }

        /**
         * A failure before the writer could run (the installation's store could not be opened): published in order, like
         * the writer's own failures, so every gate reflection stays sequenced.
         */
        internal suspend fun publishUnavailable(admission: DeletionProjection?): DeletionPublication =
            withContext(Dispatchers.IO) {
                mutex.withLock {
                    sequence = Math.addExact(sequence, 1L)
                    admission?.publishConfirmed(DeletionSnapshot.IoFailure)
                    DeletionPublication(DeletionSnapshot.IoFailure, sequence).also { lastPublication = it }
                }
            }

        internal fun openInstallation(
            context: Context,
            admission: DeletionProjection,
            storage: (File) -> Storage<DeletionFile> = ::fileStorage
        ) = DeletionRecordStore({ context.noBackupFilesDir }, admission, storage)
    }

    private fun file() = File(noBackupRoot(), "account_deletion/v1.pb")

    /** Enumerating the accessible parent distinguishes confirmed absence from failed metadata access. */
    private suspend fun disk(file: File): DeletionFile {
        val dir = file.parentFile!!.toPath()
        val root = dir.parent
        fun contains(parent: java.nio.file.Path, name: java.nio.file.Path) =
            Files.newDirectoryStream(parent).use { entries -> entries.any { it.fileName == name } }
        if (!contains(root, dir.fileName)) return DeletionFileSerializer.defaultValue
        val attrs = Files.readAttributes(dir, BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
        if (!attrs.isDirectory) throw IOException("invalid deletion directory")
        val path = file.toPath()
        if (!contains(dir, path.fileName)) return DeletionFileSerializer.defaultValue
        if (!Files.readAttributes(path, BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS).isRegularFile) {
            throw IOException("invalid deletion file")
        }
        return Files.newInputStream(path, LinkOption.NOFOLLOW_LINKS).use { DeletionFileSerializer.readFrom(it) }
    }

    private fun publish(file: DeletionFile) {
        publishLocked(file.record?.let { DeletionSnapshot.Active(it) } ?: DeletionSnapshot.Empty)
    }

    /** Called with [mutex] held: the projection and the ordered publication move together. */
    private fun publishLocked(snapshot: DeletionSnapshot) {
        sequence = Math.addExact(sequence, 1L)
        admission.publishConfirmed(snapshot)
        lastPublication = DeletionPublication(snapshot, sequence)
    }

    private suspend fun <T> serialized(block: suspend () -> T): T? {
        val sink = kotlinx.coroutines.currentCoroutineContext()[DeletionPublicationSink]
        return withContext(Dispatchers.IO) {
            mutex.withLock {
                try {
                    block()
                } catch (bad: CorruptionException) {
                    publishLocked(DeletionSnapshot.Corrupt(bad.message ?: "invalid deletion file"))
                    null
                } catch (failure: IOException) {
                    publishLocked(DeletionSnapshot.IoFailure)
                    null
                } catch (failure: java.nio.file.DirectoryIteratorException) {
                    publishLocked(DeletionSnapshot.IoFailure)
                    null
                } catch (failure: SecurityException) {
                    publishLocked(DeletionSnapshot.IoFailure)
                    null
                } catch (cancelled: CancellationException) {
                    publishLocked(DeletionSnapshot.IoFailure)
                    throw cancelled
                } catch (failure: RuntimeException) {
                    publishLocked(DeletionSnapshot.IoFailure)
                    throw failure
                } finally {
                    sink?.last = lastPublication
                }
            }
        }
    }

    /**
     * A read whose result and gate reflection are one ordered publication, failures included: the caller decides on
     * [DeletionPublication.snapshot], never on a projection read afterwards.
     */
    internal suspend fun readPublished(): DeletionPublication {
        val sink = DeletionPublicationSink()
        try {
            withContext(sink) { read() }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: RuntimeException) {
            // The writer published the failure in order before rethrowing; the sink holds it.
        }
        return sink.last ?: publishUnavailable(admission)
    }

    /** Runs [call] and returns its value with the publication its own serial section made (or the latest one). */
    internal suspend fun <T> published(call: suspend DeletionRecordStore.() -> T): Pair<T, DeletionPublication> {
        val sink = DeletionPublicationSink()
        val value = withContext(sink) { call() }
        return value to checkNotNull(sink.last)
    }

    suspend fun read(): DeletionSnapshot {
        serialized { publish(disk(file())) }
        return admission.deletionSnapshot.value
    }

    private fun confirmed() = when (admission.deletionSnapshot.value) {
        DeletionSnapshot.Empty, is DeletionSnapshot.Active -> true
        else -> false
    }

    /** Open a fresh FileStorage connection under the single writer, including after uncertain commits. */
    private suspend fun <T> update(change: (DeletionRecord?) -> Pair<DeletionRecord?, T?>): T? = serialized {
        if (!confirmed()) return@serialized null
        val path = file()
        val before = disk(path)
        val job = SupervisorJob()
        try {
            val data = DataStoreFactory.create(storage = storage(path), scope = CoroutineScope(Dispatchers.IO + job))
            var result: T? = null
            val committed = data.updateData { latest ->
                if (latest != before) throw IOException("deletion file changed during update")
                val (next, answer) = change(latest.record)
                result = answer
                DeletionFile(1, next)
            }
            val reopened = disk(path)
            if (committed != reopened) throw IOException("deletion commit unconfirmed")
            publish(reopened)
            result
        } finally {
            withContext(NonCancellable) { job.cancelAndJoin() }
        }
    }

    /** The S10-4/S10-5 isolated seed: a fresh operation, or the owner's existing record. */
    suspend fun begin(owner: AuthIdentityFence): DeletionRecord? = update { active ->
        if (active != null) active to active.takeIf { it.ownerUid == owner.uid }
        else newRecord(owner, UUID.randomUUID().toString()).let { it to it }
    }

    /**
     * S10-6: the operation reserved before the first suspension. An empty file gets exactly that operation; the same
     * owner's unsent request of that operation is returned as it is (a re-read after an uncertain save joins it); any
     * other record — another UID, the same UID's other operation, or a request already marked sending — is refused.
     */
    suspend fun begin(owner: AuthIdentityFence, operationId: String): DeletionRecord? {
        require(UUID.fromString(operationId).toString() == operationId)
        return update { active ->
            when {
                active == null -> newRecord(owner, operationId).let { it to it }
                active.ownerUid == owner.uid && active.operationId == operationId &&
                    active.phase == DeletionPhase.REQUESTING_SERVER && active.serverAttempt == 0L -> active to active
                else -> active to null
            }
        }
    }

    private fun newRecord(owner: AuthIdentityFence, operationId: String): DeletionRecord {
        val now = System.currentTimeMillis()
        return DeletionRecord(owner.uid, owner.authGeneration, operationId,
            DeletionPhase.REQUESTING_SERVER, 1, now, now, owner.uid, AuthObservation.OWNER, false, null,
            0, owner.authGeneration, 0, false, null, null)
    }

    /**
     * The finalizer's one write: the exact FIREBASE_DELETED record (UID, operation and revision) becomes empty. Any
     * other current record — a later revision, another operation or phase — is left as it is.
     */
    suspend fun finalizeEmpty(expected: DeletionRecord): Boolean = update { current ->
        val clear = current == expected && expected.phase == DeletionPhase.FIREBASE_DELETED
        (if (clear) null else current) to clear
    } == true

    private suspend fun advance(expected: DeletionRecord, change: (DeletionRecord) -> DeletionRecord?): DeletionRecord? =
        update { current ->
            val next = if (current == expected) change(expected.copy(revision = Math.addExact(expected.revision, 1L),
                updatedUtcMillis = System.currentTimeMillis())) else null
            (next ?: current) to next
        }

    suspend fun markSending(expected: DeletionRecord, fence: AuthIdentityFence) = advance(expected) {
        if (it.phase != DeletionPhase.REQUESTING_SERVER || fence.uid != it.ownerUid) null
        else it.copy(serverAttempt = Math.addExact(it.serverAttempt, 1L), attemptGeneration = fence.authGeneration)
    }

    suspend fun cancelBeforeSend(expected: DeletionRecord, fence: AuthIdentityFence): Boolean = update { current ->
        val release = current == expected && expected.phase == DeletionPhase.REQUESTING_SERVER &&
            expected.ownerUid == fence.uid && expected.serverAttempt == 0L
        (if (release) null else current) to release
    } == true

    /** A 204 belongs to the captured attempt, even if another UID is now on screen. */
    suspend fun serverDeleted(expected: DeletionRecord, sent: DeletionRecord) = advance(expected) {
        if (it.phase == DeletionPhase.REQUESTING_SERVER && sent.phase == it.phase &&
            sent.ownerUid == it.ownerUid && sent.operationId == it.operationId && sent.serverAttempt > 0 &&
            sent.serverAttempt == it.serverAttempt && sent.attemptGeneration == it.attemptGeneration) {
            it.copy(phase = DeletionPhase.SERVER_DELETED)
        } else null
    }

    /** Called inside the auth owner's serial section, before an external sign-out or replacement. */
    suspend fun observe(expected: DeletionRecord, restored: Boolean, uid: String?, externalSignOut: Boolean = false) =
        advance(expected) {
            val kind = when {
                !restored -> AuthObservation.RESTORING
                uid == null -> AuthObservation.RESTORED_NULL
                uid == it.ownerUid -> AuthObservation.OWNER
                else -> AuthObservation.OTHER
            }
            val changed = externalSignOut || kind == AuthObservation.OTHER
            it.copy(observation = kind, lastAuthUid = uid?.takeIf { restored } ?: it.lastAuthUid,
                externalIdentityChange = it.externalIdentityChange || changed,
                lastExternalChangeRevision = if (changed) it.revision else it.lastExternalChangeRevision)
        }

    suspend fun startSdk(expected: DeletionRecord, fence: AuthIdentityFence) = advance(expected) {
        if (it.phase !in setOf(DeletionPhase.SERVER_DELETED, DeletionPhase.FIREBASE_DELETE_IN_FLIGHT) ||
            fence.uid != it.ownerUid) null
        else it.copy(phase = DeletionPhase.FIREBASE_DELETE_IN_FLIGHT, sdkAttempt = Math.addExact(it.sdkAttempt, 1L),
            attemptGeneration = fence.authGeneration, sdkPending = true, externalIdentityChange = false,
            observation = AuthObservation.OWNER, lastAuthUid = fence.uid)
    }

    suspend fun sdkResult(expected: DeletionRecord, attempt: DeletionRecord, deleted: Boolean) = advance(expected) {
        if (!it.sdkPending || !attempt.sdkPending || attempt.operationId != it.operationId ||
            attempt.ownerUid != it.ownerUid || attempt.sdkAttempt != it.sdkAttempt ||
            attempt.attemptGeneration != it.attemptGeneration) null
        else it.copy(sdkPending = false, phase = if (deleted) DeletionPhase.FIREBASE_DELETED else it.phase)
    }

    suspend fun confirmRestoredNull(expected: DeletionRecord) = advance(expected) {
        if (!it.sdkPending || it.observation != AuthObservation.RESTORED_NULL ||
            it.lastAuthUid != it.ownerUid || it.externalIdentityChange) null
        else it.copy(sdkPending = false, phase = DeletionPhase.FIREBASE_DELETED)
    }

    /** The access owner supplies its observations inside its own serial section (access lock, then deletion lock). */
    suspend fun reserve(expected: DeletionRecord, plan: DeletionRetirement, before: RetirementObservation) = advance(expected) {
        if (it.phase != DeletionPhase.SERVER_DELETED || it.retirement != null ||
            !before.canReserve(it.ownerUid, plan)) null
        else it.copy(retirement = plan)
    }

    suspend fun confirmRotation(expected: DeletionRecord, after: RetirementObservation) = advance(expected) {
        val plan = it.retirement
        if (plan == null || it.journalReference != null) null
        else after.confirmedRow(it.ownerUid, plan)?.let { row -> it.copy(journalReference = journalReference(row)) }
    }

    internal suspend fun withCurrent(expected: DeletionRecord, use: suspend () -> Boolean): Boolean = serialized {
        if (!confirmed()) return@serialized false
        val actual = disk(file())
        publish(actual)
        actual.record == expected && use()
    } == true
}
