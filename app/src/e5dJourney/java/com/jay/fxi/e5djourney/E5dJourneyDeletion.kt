package com.jay.fxi.e5djourney

import android.content.Context
import android.os.Bundle
import androidx.datastore.preferences.preferencesDataStoreFile
import com.jay.fxi.data.local.freeGraphWriters
import com.jay.fxi.data.local.freeTabWriters
import com.jay.fxi.data.local.userIntentWriters
import okio.buffer
import okio.sink
import okio.source
import com.jay.fxi.FXiApplication
import com.jay.fxi.data.auth.DeletionAuthPort
import com.jay.fxi.data.auth.DeletionUiHost
import com.jay.fxi.data.auth.RecoveryProvider
import com.jay.fxi.data.auth.RecoverySignIn
import com.jay.fxi.data.auth.RestoredUser
import com.jay.fxi.data.auth.SdkOutcome
import com.jay.fxi.data.entitlements.AccountDeletionCoordinator
import com.jay.fxi.data.entitlements.DeletionOrdering
import com.jay.fxi.data.entitlements.DeletionRecord
import com.jay.fxi.data.entitlements.DeletionRetirementPort
import com.jay.fxi.data.entitlements.DeletionServerApi
import com.jay.fxi.data.entitlements.DeletionServerOrdering
import com.jay.fxi.data.entitlements.DeletionSnapshot
import com.jay.fxi.data.entitlements.Obligation
import com.jay.fxi.data.entitlements.ObligationState
import com.jay.fxi.data.entitlements.TerminalObligations
import com.jay.fxi.data.entitlements.purge.PurgeControlSnapshotRead
import com.jay.fxi.data.entitlements.referencedRow
import com.jay.fxi.data.entitlements.retirementObservation
import com.jay.fxi.di.DeletionPortOverrides
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.withContext
import org.json.JSONObject

/**
 * S10-6 ②-B (design record `s10_6_b2b_design.record.r1.md` §1–§3): the journey's fixture ports for the application's own
 * account-deletion coordinator (`di/AccountDeletionModule.kt`), which keeps the app's writer, process gate, auth fence, owned
 * auth transitions, authenticated transport and ordered route. Only the Firebase SDK and the ordering evidence are fixtures;
 * the server is the real transport, logged, answered by the test APK's ledger, which survives the replacement of this PID.
 *
 * P3i-6c (design r2 §4): the record store, the retirement port and the terminal obligations are the application graph's own —
 * the one settlement owner the app binds. The journey only observes them, and can name one obligation as unfinished.
 */
@Module
@InstallIn(SingletonComponent::class)
internal object E5dJourneyDeletionModule {
    @Provides
    @Singleton
    fun provideDeletionPortOverrides(
        @ApplicationContext context: Context,
        identity: E5dJourneyIdentity
    ): DeletionPortOverrides = object : DeletionPortOverrides {
        override val auth: DeletionAuthPort = S106DeletionAuth(context, identity)
        override val ordering: DeletionServerOrdering = S106Control.ordering(context)
        override fun server(real: DeletionServerApi): DeletionServerApi = S106LoggedServer(real)
        override fun retirement(real: DeletionRetirementPort): DeletionRetirementPort = S106ObservedRetirement(real)
        override fun obligations(real: TerminalObligations): TerminalObligations = S106ObservedObligations(context, real)
    }
}

/**
 * The production server port, unchanged, with every exception it raises logged for the journey's evidence: the coordinator
 * keeps a failed send as an unknown outcome and says nothing more, which is right for the product and blind for a run.
 */
internal class S106LoggedServer(private val delegate: DeletionServerApi) : DeletionServerApi {
    override suspend fun capture(attempt: com.jay.fxi.admission.DeletionGate.SendAttempt): Any = try {
        delegate.capture(attempt)
    } catch (failure: Exception) {
        android.util.Log.w("S106", "deletion capture failed", failure)
        E5dJourneyRecord.add("s106", "capture failed ${failure.javaClass.simpleName}: ${failure.message}")
        throw failure
    }

    override suspend fun delete(snapshot: Any, send: com.jay.fxi.admission.DeletionGate.DeletionSend): Int = try {
        delegate.delete(snapshot, send).also { E5dJourneyRecord.add("s106", "delete answered $it") }
    } catch (failure: Exception) {
        android.util.Log.w("S106", "deletion delete failed", failure)
        E5dJourneyRecord.add("s106", "delete failed ${failure.javaClass.simpleName}: ${failure.message}")
        throw failure
    }
}

/**
 * P3i-6c (Sol 6c r1 ⑥): the app's own retirement port. Each resume that carries a reservation is recorded as the port received
 * it, then handed on unchanged.
 */
internal class S106ObservedRetirement(private val delegate: DeletionRetirementPort) : DeletionRetirementPort {
    override suspend fun reserve(record: DeletionRecord): DeletionRecord? = delegate.reserve(record)

    override suspend fun clearPredecessors(record: DeletionRecord): Boolean = delegate.clearPredecessors(record)

    override suspend fun resume(record: DeletionRecord): DeletionRecord? {
        if (record.retirement != null) S106Control.resumed(record)
        return delegate.resume(record)
    }
}

/**
 * P3i-6c (Sol 6c r1 ⑧ ⑩): the app's own terminal obligations, as the finalizer reads them. The owner's confirmation always runs,
 * so its effects on disk are the real ones; both its list and the reported one are kept for `inspect`. A run that keeps its D
 * names one obligation as unfinished (the stored `incomplete`): that one is reported PENDING whatever the owner confirmed.
 */
internal class S106ObservedObligations(private val context: Context, private val delegate: TerminalObligations) : TerminalObligations {
    override suspend fun confirm(record: DeletionRecord): List<Obligation> {
        val confirmed = delegate.confirm(record)
        val held = S106Control.prefs(context).getString(S106Control.INCOMPLETE, null)?.takeIf { it.isNotEmpty() }
        val reported = if (held == null) confirmed
        else confirmed.filter { it.name != held } + Obligation(held, ObligationState.PENDING)
        S106Control.confirmed(confirmed, reported)
        return reported
    }
}

/**
 * The Firebase SDK seam of the deletion journey. The test sets each answer; the ledger records the remote side: an SDK
 * attempt, a remote account deletion, and whether the callback was delivered. A remote deletion signs the local user out.
 */
internal class S106DeletionAuth(private val context: Context, private val identity: E5dJourneyIdentity) : DeletionAuthPort {
    override suspend fun restored(): RestoredUser = withContext(Dispatchers.IO) {
        val uid = identity.currentUid()
        // Restoration completes when the ledger releases it, and is recorded with the UID it found, null included (§2).
        val remoteGone = S106Control.restoration(uid)
        when {
            uid == null -> RestoredUser.None
            // A local user whose remote account is gone is found out on restoration, as Firebase's own refresh would.
            remoteGone -> { identity.signOut(); RestoredUser.None }
            else -> RestoredUser.Present(uid)
        }
    }

    override suspend fun deleteCurrent(ownerUid: String): SdkOutcome = withContext(Dispatchers.IO) {
        if (identity.currentUid() != ownerUid) return@withContext SdkOutcome.OTHER
        val outcome = S106Control.sdkOutcome(context)
        S106Control.ledgerOrFail("POST", "/api/s106/sdk", JSONObject().put("uid", ownerUid).put("outcome", outcome.name))
        if (outcome == SdkOutcome.DELETED) {
            // The remote deletion is committed; a run armed here dies before the callback is delivered (⑧).
            S106Control.point(context, "s106-sdk-remote-committed")
            identity.signOut()
        }
        S106Control.ledgerOrFail("POST", "/api/s106/callback", JSONObject().put("uid", ownerUid).put("outcome", outcome.name))
        outcome
    }

    override suspend fun reauthenticate(host: DeletionUiHost, ownerUid: String): Boolean =
        identity.currentUid() == ownerUid && S106Control.prefs(context).getBoolean("reauth", true)

    override suspend fun signIn(host: DeletionUiHost, ownerUid: String, provider: RecoveryProvider): RecoverySignIn {
        if (identity.currentUid() == ownerUid) return RecoverySignIn.Owner(ownerUid)
        return when (S106Control.prefs(context).getString("signin", "owner")) {
            "other" -> { identity.signInAs(E5dJourneyIdentity.UID_B); RecoverySignIn.Other(E5dJourneyIdentity.UID_B) }
            "cancelled" -> RecoverySignIn.Cancelled
            else -> { identity.signInAs(ownerUid); RecoverySignIn.Owner(ownerUid) }
        }
    }

    override suspend fun signOut(ownerUid: String): Boolean = withContext(Dispatchers.IO) {
        val before = identity.currentUid()
        if (before == ownerUid) identity.signOut()
        val after = identity.currentUid()
        // The call's target and the session it actually ended, so a B session's sign-out is visible to the ledger (B row).
        S106Control.ledgerOrFail("POST", "/api/s106/signout", JSONObject().put("target", ownerUid)
            .put("before", before.orEmpty()).put("after", after.orEmpty()))
        after != ownerUid
    }
}

/**
 * The deletion journey's control: its persisted answers, the armed death point and the local session, all in the app's own
 * preferences so they survive a replaced PID, and the observer that dies at the armed point after the ledger's ACK.
 */
internal object S106Control {
    private const val PREFS = "s106"

    /** Set by `seed-journal`; while it is stored the app's own settlement pass is not run. */
    const val HOLD_SETTLEMENT = "hold-settlement"

    /**
     * P3i-6c: the terminal obligation this run reports as unfinished, so its D is kept (the deferred-D rows). `configure` names
     * one; `answer` with an empty value clears it for the rows that finish the deletion.
     */
    const val INCOMPLETE = "incomplete"
    private const val KEPT_D_OBLIGATION = "rc"

    /** P3i-6c B6_FIVE N2: a key the push preferences never hold. */
    private const val PUSH_PREFS_PROBE = "e5d_unregistered_probe"

    /** P3i-6c B6_FIVE: a key in the cache store that no cutover owns. */
    private val CACHE_PROBE = androidx.datastore.preferences.core.stringPreferencesKey("e5d_unowned_probe")
    private val points = ConcurrentHashMap<String, AtomicInteger>()

    fun prefs(context: Context) = context.applicationContext.getSharedPreferences(PREFS, 0)

    fun enabled(context: Context) = prefs(context).getBoolean("enabled", false)

    /** The local session to restore in an S106 run; null outside one (the identity keeps its signed-in seed). */
    fun localSession(context: Context): Pair<Boolean, String?> {
        val stored = prefs(context)
        if (!stored.getBoolean("enabled", false)) return false to null
        return true to stored.getString("identity", E5dJourneyIdentity.UID)?.takeIf { it.isNotEmpty() }
    }

    fun persister(context: Context): (String?) -> Unit = { uid ->
        check(prefs(context).edit().putString("identity", uid.orEmpty()).commit())
    }

    /**
     * The ordering evidence is the ledger's own: its actual tombstone guard and its account of prior mutations, asked at
     * each start and each send. No answer — an absent endpoint or a failed call — is no evidence (§2, §3).
     */
    @Suppress("UNUSED_PARAMETER")
    fun ordering(context: Context) = DeletionServerOrdering {
        val (status, body) = ledger("GET", "/api/s106/ordering", null)
        val evidence = if (status != 200) DeletionOrdering(orderedServer = false, priorMutationsSettled = false)
        else JSONObject(body).let { DeletionOrdering(it.getBoolean("ordered"), it.getBoolean("priorSettled")) }
        E5dJourneyRecord.add("s106", "ordering $status $evidence")
        evidence
    }

    fun sdkOutcome(context: Context): SdkOutcome =
        SdkOutcome.valueOf(prefs(context).getString("sdk", SdkOutcome.DELETED.name) ?: SdkOutcome.DELETED.name)

    /** One restoration, released and recorded by the ledger with the UID found (null included); true when its remote account is gone. */
    fun restoration(uid: String?): Boolean {
        val (status, body) = ledger("GET", "/api/s106/restored?uid=${uid.orEmpty()}", null)
        check(status == 200) { "S106 ledger unreachable on restoration" }
        return JSONObject(body).getBoolean("deleted")
    }

    @Volatile private var resumeInput: JSONObject? = null
    @Volatile private var obligations: JSONObject? = null

    /**
     * P3i-6c Q1: the preference write `pref-start` started, answered by `pref-joined` once it has finished. The provider takes
     * one command at a time, so no command waits for a write: one that waited for the first deletion read would hold back the
     * command that ends that read. [prefEditEntered] is set on the write body's first line.
     */
    @Volatile private var prefWrite: kotlinx.coroutines.Deferred<Boolean>? = null
    @Volatile private var prefEditEntered = false
    private val prefScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** The record a retirement resume was handed, as the port received it (⑥). */
    fun resumed(record: DeletionRecord) {
        resumeInput = fields(record)
    }

    /** The last terminal confirmation in this PID: the owner's list and the one reported to the finalizer, name to state. */
    fun confirmed(owner: List<Obligation>, reported: List<Obligation>) {
        fun named(list: List<Obligation>) = JSONObject().apply { list.forEach { put(it.name, it.state.name) } }
        obligations = JSONObject().put("owner", named(owner)).put("reported", named(reported))
    }

    /** The record evidence a death report and `inspect` share. */
    fun fields(record: DeletionRecord?): JSONObject {
        if (record == null) return JSONObject()
        val retirement = record.retirement
        return JSONObject().put("op", record.operationId).put("phase", record.phase.name).put("revision", record.revision)
            .put("serverAttempt", record.serverAttempt).put("sdkAttempt", record.sdkAttempt).put("sdkPending", record.sdkPending)
            .put("journalReference", record.journalReference != null).put("lastAuthUid", record.lastAuthUid)
            .put("observation", record.observation.name).put("externalIdentityChange", record.externalIdentityChange)
            .put("retirement", if (retirement == null) JSONObject.NULL else JSONObject()
                .put("beforeUser", retirement.before.user).put("beforeCapability", retirement.before.capability)
                .put("afterUser", retirement.after.user).put("afterCapability", retirement.after.capability))
    }

    fun ledgerOrFail(method: String, path: String, body: JSONObject?) {
        val (status, _) = ledger(method, path, body)
        check(status == 200) { "S106 ledger refused $method $path: $status" }
    }

    private val network = java.util.concurrent.Executors.newSingleThreadExecutor()

    /** One call to the test APK's ledger, on a worker thread whatever the caller's; (0, "") when unreachable. */
    fun ledger(method: String, path: String, body: JSONObject?): Pair<Int, String> = try {
        network.submit<Pair<Int, String>> { ledgerNow(method, path, body) }.get()
    } catch (failed: java.util.concurrent.ExecutionException) {
        // An unconfigured port is a failed call like any other: the caller decides what no answer means.
        0 to ""
    }

    private fun ledgerNow(method: String, path: String, body: JSONObject?): Pair<Int, String> {
        val port = S105Control.port
        require(port in 1..65535 && path.startsWith("/api/s106/"))
        val connection = java.net.URL("http://127.0.0.1:$port$path").openConnection() as java.net.HttpURLConnection
        return try {
            connection.requestMethod = method
            connection.connectTimeout = 5000
            connection.readTimeout = 20000
            connection.setRequestProperty("X-S105-Process", E5dJourneyRecord.nonce)
            if (body != null) {
                val bytes = body.toString().toByteArray()
                connection.doOutput = true
                connection.setFixedLengthStreamingMode(bytes.size)
                connection.outputStream.use { it.write(bytes) }
            }
            val code = connection.responseCode
            code to (if (code in 200..299) connection.inputStream.use { String(it.readBytes()) } else "")
        } catch (_: java.io.IOException) {
            0 to ""
        } finally {
            connection.disconnect()
        }
    }

    /** Wraps the gate's observer: every s106 point is counted, and the armed one dies after the ledger's ACK. */
    fun install(context: Context) {
        val gate = com.jay.fxi.admission.DeletionGate.process ?: return
        val previous = gate.observe
        gate.observe = { key ->
            previous?.invoke(key)
            if (key.startsWith("s106-")) point(context, key)
        }
    }

    fun point(context: Context, key: String) {
        points.getOrPut(key) { AtomicInteger() }.incrementAndGet()
        // The deletion's progress in this PID's record, in order with its http lines (the 404 journey reads it).
        when (key) {
            "s106-204", "s106-s-saved", "s106-sdk-remote-committed" -> E5dJourneyRecord.add("s106", key)
        }
        val stored = prefs(context)
        if (stored.getString("armed", null) != key) return
        // The admission projection, not the writer: the observer never re-enters the store.
        val app = context.applicationContext as FXiApplication
        val record = (app.deletionAdmission.get().deletionSnapshot.value as? DeletionSnapshot.Active)?.record
        val report = fields(record).put("run", stored.getString("run", "")).put("pid", android.os.Process.myPid())
            .put("nonce", E5dJourneyRecord.nonce).put("point", key)
            .put("identity", identityNow(context) ?: JSONObject.NULL).put("purgeJournal", journal(context))
            .put("accessEpochs", accessEpochs(context))
        if (record == null) report.put("op", JSONObject.NULL).put("phase", JSONObject.NULL)
        val (status, _) = ledger("POST", "/api/s106/death", report)
        // Without the ACK the run fails rather than dying unrecorded.
        check(status == 200) { "S106 death at $key not acknowledged: $status" }
        val edit = stored.edit().remove("armed")
        // The S+null control: the next PID restores no local user, as a lost Firebase session would.
        if (stored.getBoolean("signout-on-death", false)) edit.putString("identity", "").remove("signout-on-death")
        check(edit.commit())
        android.os.Process.killProcess(android.os.Process.myPid())
    }

    fun command(context: Context, extras: Bundle, entry: E5dJourneyEntryPoint): Map<String, Any?> {
        val stored = prefs(context)
        when (val action = extras.getString("action")) {
            "configure" -> check(stored.edit().clear().putBoolean("enabled", true)
                .putString("identity", extras.getString("identity", E5dJourneyIdentity.UID))
                .putString(INCOMPLETE, KEPT_D_OBLIGATION).commit())
            "disable" -> check(stored.edit().clear().commit())
            "arm" -> check(stored.edit().putString("armed", checkNotNull(extras.getString("point")))
                .putString("run", extras.getString("run", ""))
                .putBoolean("signout-on-death", extras.getBoolean("signOutOnDeath", false)).commit())
            "disarm" -> check(stored.edit().remove("armed").commit())
            // Two distinct, unfinished rows in the app's own purge journal, written by the real store (§4 ⑩).
            "seed-journal" -> kotlinx.coroutines.runBlocking {
                // Before the first row: a pass that is running ends, and none settles what is seeded next.
                entry.settlementHold().hold()
                val epochs = EntryAccessS106.accessEpochStore(context)
                // The user epoch's rotation, then the capability epoch's (positional: the fixture names no capability).
                epochs.beginRotation(true, false, com.jay.fxi.data.entitlements.purge.PurgeCause.UNKNOWN)
                epochs.beginRotation(false, true, com.jay.fxi.data.entitlements.purge.PurgeCause.UNKNOWN)
            }
            "answer" -> {
                val edit = stored.edit()
                extras.getString("sdk")?.let { edit.putString("sdk", SdkOutcome.valueOf(it).name) }
                extras.getString("signin")?.let { edit.putString("signin", it) }
                if (extras.containsKey("reauth")) edit.putBoolean("reauth", extras.getBoolean("reauth"))
                extras.getString(INCOMPLETE)?.let { edit.putString(INCOMPLETE, it) }
                check(edit.commit())
            }
            // A user's own rate-row preference through the app's per-UID store (B row): written for an explicit UID. P3i-6c Q1
            // (Sol commit r1 F1, plan r1): the write starts on this command's thread and runs until it first suspends; the command
            // does not wait for it.
            "pref-start" -> {
                check(prefWrite?.isCompleted != false) { "S106 preference write still pending" }
                val owner = checkNotNull(entry.tokens().currentIdentityFence())
                check(owner.uid == checkNotNull(extras.getString("uid")))
                val hidden = checkNotNull(extras.getString("hidden")).split(",").toSet()
                prefEditEntered = false
                prefWrite = prefScope.async(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
                    userIntentWriters.write(owner) {
                        prefEditEntered = true
                        EntryAccessS106.rateRows(context).remember(owner.uid,
                            com.jay.fxi.domain.model.RateRowList.FX_BANKS,
                            com.jay.fxi.domain.model.RateRowPreference(hidden = hidden))
                    } != null
                }
            }
            // The started write's answer, never waited for: `done` is false while it runs, else `written` says whether it wrote.
            "pref-joined" -> {
                val write = checkNotNull(prefWrite) { "No S106 preference write was started" }
                if (!write.isCompleted) return mapOf("done" to false, "pid" to android.os.Process.myPid())
                return mapOf("done" to true, "written" to kotlinx.coroutines.runBlocking { write.await() },
                    "pid" to android.os.Process.myPid())
            }
            // P3i-6c B6_FIVE N2 (Sol plan r1 §2): a key the push preferences never hold, written by Android's own commit through
            // the instance the app's push storage shares. The push purge refuses the file, so the record's original row stays.
            "push-prefs-probe" -> check(pushPrefs(context).edit().putString(PUSH_PREFS_PROBE, "e5d").commit())
            "push-prefs-unprobe" -> check(pushPrefs(context).edit().remove(PUSH_PREFS_PROBE).commit())
            // P3i-6c B6_FIVE N1 (Sol plan r1 §4): the push registration ledger made a file that holds nothing, which the ledger
            // reads as corrupt. Its bytes before, or that it had none, are kept beside it for the repair.
            "break-push-ledger" -> {
                val (ledger, bytes, absent) = ledgerFiles(context)
                check(!bytes.exists() && !absent.exists()) { "S106 push ledger already broken" }
                if (ledger.exists()) ledger.copyTo(bytes) else check(absent.createNewFile())
                checkNotNull(ledger.parentFile).mkdirs()
                ledger.writeBytes(ByteArray(0))
            }
            "repair-push-ledger" -> {
                val (ledger, bytes, absent) = ledgerFiles(context)
                when {
                    bytes.exists() -> { bytes.copyTo(ledger, overwrite = true); check(bytes.delete()) }
                    absent.exists() -> { check(ledger.delete()); check(absent.delete()) }
                    else -> error("S106 push ledger was not broken")
                }
            }
            "plant-cache-probe" -> plantCacheProbe(context)
            // A normal session of the given account (B row: B's own preference read before the A work).
            "session" -> entry.identity().signInAs(checkNotNull(extras.getString("uid")))
            // The same auth seam the coordinator uses, called once from here: its restoration (⑥ S+null) or its sign-out (B
            // row's positive control of the ledger's sign-out record).
            "restored" -> return mapOf("restored" to kotlinx.coroutines.runBlocking {
                S106DeletionAuth(context, entry.identity()).restored().javaClass.simpleName
            }, "pid" to android.os.Process.myPid())
            "auth-signout" -> kotlinx.coroutines.runBlocking {
                S106DeletionAuth(context, entry.identity()).signOut(checkNotNull(extras.getString("uid")))
            }
            // S10-9 P-7 (design r3): one account's own values in the four stores the account deletion purges per owner, each
            // written by the app's own store through its writer lifetime under the current fence. `seriesOnly` writes the free
            // series alone, and only when the access file's owner is the same account. Each write's file is read before and after.
            "p7-write" -> return p7Write(context, extras, entry)
            // S10-9 P-7: the four files as stored, without the rest of `inspect` (the upgrade reads them before its fresh answer).
            "p7-files" -> return mapOf("pid" to android.os.Process.myPid(), "p7Files" to p7Files(context))
            // S10-9 P-13 (design r3 scene 4): the previous build's apply() of the legacy token through the instance the app's push
            // storage shares, and this process's death on the same thread right after it returns. The journey's identifier, this
            // PID and the record's nonce are committed to the journey's own store first, so the death is told apart from others.
            "p13-apply-die" -> {
                check(stored.edit().putString("p13-died",
                    "${checkNotNull(extras.getString("id"))}|${android.os.Process.myPid()}|${E5dJourneyRecord.nonce}").commit())
                pushPrefs(context).edit().putString(com.jay.fxi.service.PUSH_PREFS_TOKEN, "p13-after-apply").apply()
                android.os.Process.killProcess(android.os.Process.myPid())
                error("S106 P-13: the process outlived its own kill")
            }
            "inspect" -> Unit
            else -> error("Unknown S106 command $action")
        }
        val app = context.applicationContext as FXiApplication
        val snapshot = app.deletionAdmission.get().deletionSnapshot.value
        val record = (snapshot as? DeletionSnapshot.Active)?.record
        val coordinator = EntryAccessS106.coordinator(context)
        val identity = entry.identity().currentUid()
        return mapOf(
            "pid" to android.os.Process.myPid(),
            "destination" to app.deletionGate.state.value.destination.name,
            "snapshot" to snapshot.javaClass.simpleName,
            "op" to record?.operationId, "phase" to record?.phase?.name, "revision" to record?.revision,
            "serverAttempt" to record?.serverAttempt, "sdkAttempt" to record?.sdkAttempt,
            "sdkPending" to record?.sdkPending, "reserved" to (record?.retirement != null),
            "journalReference" to (record?.journalReference != null),
            "record" to fields(record),
            "resumeInput" to resumeInput,
            "notice" to coordinator?.notice?.value?.javaClass?.simpleName,
            "identity" to identity,
            // The same account as each auth consumer sees it: the observation handle, the token source and the fence (B row).
            "observedUid" to entry.identity().currentUser()?.uid,
            "tokenUid" to entry.identity().currentIdentity()?.uid,
            "fenceUid" to entry.tokens().currentIdentityFence()?.uid,
            "points" to points.mapValues { it.value.get() },
            "purgeJournal" to journal(context),
            "accessOwner" to kotlinx.coroutines.runBlocking { EntryAccessS106.accessEpochStore(context).load().ownerUid },
            // P3i-6c (Sol 6c r1 ⑥ B): the access file's owner and live epochs, as a reservation reads them.
            "accessEpochs" to accessEpochs(context),
            "obligations" to obligations,
            // P3i-6c (Sol 6c r1 ⑩): whether the journal holds the row the record references; null when it references none.
            "originalRow" to record?.referencedRow()?.let { row ->
                (accessFile(context)?.journal as? PurgeControlSnapshotRead.Journal.Present)?.raw?.split('\n')?.contains(row) ?: false
            },
            // P3i-6c Q1: a write `pref-start` started that has not finished, and whether its body has begun.
            "prefPending" to (prefWrite?.isCompleted == false),
            "prefEditEntered" to prefEditEntered,
            // P3i-6c B6_FIVE: the injected push key and Android's recovery copy on disk, the ledger file, the cache key on disk.
            "pushPrefsDisk" to pushPrefsDisk(context),
            "pushLedger" to ledgerFiles(context).first.let { JSONObject().put("exists", it.exists()).put("size", it.length()) },
            "cacheProbe" to cacheFile(context).let { it.exists() && CACHE_PROBE in readPreferences(it) },
            // The current session's own rate-row preference, read through the same per-UID store the app reads (B row).
            "prefsUid" to identity,
            "prefsHidden" to identity?.let { uid -> kotlinx.coroutines.runBlocking {
                EntryAccessS106.rateRows(context).preferences(uid)[com.jay.fxi.domain.model.RateRowList.FX_BANKS]
                    ?.hidden?.sorted()?.joinToString(",")
            } }
        )
    }

    /** S10-9 P-7: the stores the account deletion purges per owner (`StoredPreferenceDeletionContractTest`'s four targets). */
    private val P7_FILES = listOf("fxi_backupable_user_intent", "fxi_user_intent", "fxi_free_tab", "fxi_free_graph")

    /**
     * One store's file as stored: its SHA-256 and each name with its value, a string as itself and any other type tagged with
     * its class. The bytes are read once. A file that does not parse fails the command; it is never read as an empty store.
     */
    private fun p7File(context: Context, name: String): Map<String, Any?> {
        val file = context.applicationContext.preferencesDataStoreFile(name)
        if (!file.exists()) return mapOf("present" to false)
        val bytes = file.readBytes()
        val stored = kotlinx.coroutines.runBlocking {
            androidx.datastore.preferences.core.PreferencesSerializer.readFrom(okio.Buffer().write(bytes))
        }
        val values = stored.asMap().entries.associate { (key, value) ->
            key.name to (value as? String ?: "${value.javaClass.simpleName}:$value")
        }
        val digest = java.security.MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
        return mapOf("present" to true, "sha256" to digest, "values" to values)
    }

    private fun p7Files(context: Context): Map<String, Any?> = P7_FILES.associateWith { p7File(context, it) }

    /**
     * S10-9 P-7: writes [extras]' `value` for its `uid`, which must be the current fence's account: a graph selection, a last
     * source, a rate-row axis, a bank choice and a free tab (`tab`), then the free series. Every value goes through the store the
     * app writes with and that store's writer lifetime; a write the lifetime refuses fails the command.
     */
    private fun p7Write(context: Context, extras: Bundle, entry: E5dJourneyEntryPoint): Map<String, Any?> {
        val uid = checkNotNull(extras.getString("uid"))
        val value = checkNotNull(extras.getString("value"))
        val owner = checkNotNull(entry.tokens().currentIdentityFence()) { "S106 P-7: no fence" }
        check(owner.uid == uid) { "S106 P-7: the fence is ${owner.uid}, not $uid" }
        val stores = EntryAccessS106.preferences(context)
        val steps = mutableListOf<Map<String, Any?>>()
        fun step(target: String, file: String, write: suspend () -> Boolean) {
            val before = p7File(context, file)
            check(kotlinx.coroutines.runBlocking { write() }) { "S106 P-7: $uid's $target was not written" }
            steps += mapOf("target" to target, "file" to file, "before" to before, "after" to p7File(context, file))
        }
        val usd = com.jay.fxi.domain.model.FreeTab.USD
        if (extras.getBoolean("seriesOnly", false)) {
            val accessOwner = kotlinx.coroutines.runBlocking { EntryAccessS106.accessEpochStore(context).load().ownerUid }
            check(accessOwner == uid) { "S106 P-7: the access file's owner is $accessOwner, not $uid" }
        } else {
            step("graph", "fxi_backupable_user_intent") {
                stores.graphSelections().writeGraphSelection(owner,
                    com.jay.fxi.data.local.GraphSelectionKey(uid, com.jay.fxi.data.local.GraphSelectionAudience.FREE, usd.storageValue),
                    com.jay.fxi.domain.model.GraphSeriesSelection(setOf(value), setOf(value))
                ) == com.jay.fxi.data.local.GraphSelectionWriteResult.Committed
            }
            step("source", "fxi_user_intent") { userIntentWriters.write(owner) { stores.lastSource().remember(uid, value) } != null }
            step("rate-row", "fxi_user_intent") {
                userIntentWriters.write(owner) {
                    stores.rateRowPreferenceStore().remember(uid, com.jay.fxi.domain.model.RateRowList.FX_BANKS,
                        com.jay.fxi.domain.model.RateRowPreference(hidden = setOf(value)))
                } != null
            }
            step("bank", "fxi_user_intent") { userIntentWriters.write(owner) { entry.lastSelectedBankStore().remember(uid, value) } != null }
            val tab = com.jay.fxi.domain.model.FreeTab.valueOf(checkNotNull(extras.getString("tab")))
            step("free-tab", "fxi_free_tab") { freeTabWriters.write(owner) { stores.freeTabs().remember(uid, tab) } != null }
        }
        step("free-series", "fxi_free_graph") {
            freeGraphWriters.write(owner) { stores.freeSeries().remember(uid, usd, setOf(value)) } != null
        }
        return mapOf("pid" to android.os.Process.myPid(), "uid" to uid, "steps" to steps)
    }

    private fun identityNow(context: Context): String? =
        dagger.hilt.android.EntryPointAccessors.fromApplication(context.applicationContext, E5dJourneyEntryPoint::class.java)
            .identity().currentUid()

    private fun pushPrefs(context: Context) =
        context.applicationContext.getSharedPreferences(com.jay.fxi.service.PUSH_PREFS_NAME, Context.MODE_PRIVATE)

    private fun pushPrefsDisk(context: Context): JSONObject {
        val main = java.io.File(context.applicationContext.dataDir, "shared_prefs/${com.jay.fxi.service.PUSH_PREFS_NAME}.xml")
        return JSONObject().put("probe", main.isFile && "name=\"$PUSH_PREFS_PROBE\"" in main.readText())
            .put("bak", java.io.File(main.path + ".bak").exists())
    }

    /** The push registration ledger's file, its kept bytes, and the mark that it had none. */
    private fun ledgerFiles(context: Context): Triple<java.io.File, java.io.File, java.io.File> {
        val app = context.applicationContext
        return Triple(app.preferencesDataStoreFile(com.jay.fxi.service.PUSH_REGISTRATION_LEDGER_NAME),
            java.io.File(app.noBackupFilesDir, "e5d_push_ledger.bytes"), java.io.File(app.noBackupFilesDir, "e5d_push_ledger.absent"))
    }

    /** The cache store's file. CacheService's DataStore is private to its file, and one file takes one DataStore per process. */
    private fun cacheFile(context: Context) = context.applicationContext.preferencesDataStoreFile("fxi_cache")

    private fun readPreferences(file: java.io.File) = kotlinx.coroutines.runBlocking {
        file.inputStream().use { input -> androidx.datastore.preferences.core.PreferencesSerializer.readFrom(input.source().buffer()) }
    }

    /**
     * P3i-6c B6_FIVE (Sol plan r1 §1 (v)): a key no cutover owns, added to the cache store's file by a held D's PID whose pass has
     * ended, just before that PID is replaced. Written as DataStore writes it: the stored preferences and the key, to a temporary
     * file renamed over the store's. The next PID reads the store from the file.
     */
    private fun plantCacheProbe(context: Context) {
        val file = cacheFile(context)
        check(file.parentFile?.isDirectory == true) { "S106 cache store directory missing" }
        val planted = (if (file.exists()) readPreferences(file) else androidx.datastore.preferences.core.emptyPreferences())
            .toMutablePreferences().apply { this[CACHE_PROBE] = "e5d" }
        val tmp = java.io.File(file.path + ".e5d.tmp")
        kotlinx.coroutines.runBlocking {
            java.io.FileOutputStream(tmp).use { out ->
                val sink = out.sink().buffer()
                androidx.datastore.preferences.core.PreferencesSerializer.writeTo(planted, sink)
                sink.flush()
                out.fd.sync()
            }
        }
        check(tmp.renameTo(file)) { "S106 cache key was not renamed into place" }
    }

    /** The access-epoch store's file as stored, read through the production snapshot reader (its DataStore is private to it). */
    private fun accessFile(context: Context): com.jay.fxi.data.entitlements.purge.PurgeControlSnapshotRead? {
        val file = context.applicationContext.preferencesDataStoreFile(com.jay.fxi.data.entitlements.ACCESS_EPOCH_STORE_NAME)
        if (!file.exists()) return null
        val preferences = kotlinx.coroutines.runBlocking {
            file.inputStream().use { input -> androidx.datastore.preferences.core.PreferencesSerializer.readFrom(input.source().buffer()) }
        }
        return com.jay.fxi.data.entitlements.purge.PurgeControlSnapshotReader().read(preferences)
    }

    /**
     * P3i-6c: the owner and live epochs of the access file, as the deletion's reservation observes them (no lock is taken, so a
     * death point may read it). `readable` is false when that observation has none.
     */
    fun accessEpochs(context: Context): JSONObject {
        val observed = accessFile(context)?.retirementObservation() ?: return JSONObject().put("readable", false)
        return JSONObject().put("readable", true).put("owner", observed.ownerUid ?: JSONObject.NULL)
            .put("user", observed.epochs.user).put("capability", observed.epochs.capability)
    }

    /**
     * The access-epoch store's purge journal exactly as stored: its raw value, read through the production snapshot reader
     * from the store's own file (the store's DataStore is private to it), with the value's SHA-256 and its rows.
     */
    fun journal(context: Context): JSONObject {
        val read = accessFile(context)?.journal ?: return JSONObject().put("present", false)
        val present = read as? PurgeControlSnapshotRead.Journal.Present ?: return JSONObject().put("present", false)
            .put("kind", read.javaClass.simpleName)
        val digest = java.security.MessageDigest.getInstance("SHA-256").digest(present.raw.toByteArray(Charsets.UTF_8))
        return JSONObject().put("present", true).put("raw", present.raw)
            .put("sha256", digest.joinToString("") { "%02x".format(it) })
            .put("rows", present.entries.size).put("distinct", present.entries.distinct().size)
            .put("entries", org.json.JSONArray(present.entries.map { entry ->
                when (entry) {
                    is com.jay.fxi.data.entitlements.purge.JournalEntry.Owed ->
                        JSONObject().put("owed", true).put("scopes", entry.pending.scopes.map { it.name }.sorted().joinToString(","))
                    else -> JSONObject().put("owed", false)
                }
            }))
    }
}

/** The coordinator as the application graph holds it (the same instance Settings and Root use). */
private object EntryAccessS106 {
    @dagger.hilt.EntryPoint
    @InstallIn(SingletonComponent::class)
    interface Access {
        fun accountDeletionCoordinator(): java.util.Optional<AccountDeletionCoordinator>
        fun accessEpochStore(): com.jay.fxi.data.entitlements.AccessEpochStore
        fun rateRowPreferenceStore(): com.jay.fxi.data.local.RateRowPreferenceStore
        // S10-9 P-7: the other stores the account deletion purges per owner, as the app's graph holds them.
        fun graphSelections(): com.jay.fxi.data.local.BackupableUserIntentStore
        fun lastSource(): com.jay.fxi.data.local.DataStoreLastSelectedSourceStore
        fun freeTabs(): com.jay.fxi.data.local.DataStoreFreeTabStore
        fun freeSeries(): com.jay.fxi.data.local.DataStoreFreeVisibleSeriesStore
    }

    fun preferences(context: Context): Access =
        dagger.hilt.android.EntryPointAccessors.fromApplication(context.applicationContext, Access::class.java)

    fun rateRows(context: Context): com.jay.fxi.data.local.RateRowPreferenceStore =
        dagger.hilt.android.EntryPointAccessors.fromApplication(context.applicationContext, Access::class.java)
            .rateRowPreferenceStore()

    fun accessEpochStore(context: Context): com.jay.fxi.data.entitlements.AccessEpochStore =
        dagger.hilt.android.EntryPointAccessors.fromApplication(context.applicationContext, Access::class.java)
            .accessEpochStore()

    fun coordinator(context: Context): AccountDeletionCoordinator? =
        dagger.hilt.android.EntryPointAccessors.fromApplication(context.applicationContext, Access::class.java)
            .accountDeletionCoordinator().orElse(null)
}
