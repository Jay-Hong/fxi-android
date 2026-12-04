package com.jay.fxi.e5djourney

import android.content.Context
import android.os.Bundle
import androidx.datastore.preferences.preferencesDataStoreFile
import com.jay.fxi.data.local.userIntentWriters
import okio.buffer
import okio.source
import com.jay.fxi.FXiApplication
import com.jay.fxi.data.auth.AuthTokenProvider
import com.jay.fxi.data.auth.AuthTransitionCoordinator
import com.jay.fxi.data.auth.DeletionAuthPort
import com.jay.fxi.data.auth.DeletionUiHost
import com.jay.fxi.data.auth.RecoveryProvider
import com.jay.fxi.data.auth.RecoverySignIn
import com.jay.fxi.data.auth.RestoredUser
import com.jay.fxi.data.auth.SdkOutcome
import com.jay.fxi.data.entitlements.AccountDeletionCoordinator
import com.jay.fxi.data.entitlements.AuthenticatedDeletionServer
import com.jay.fxi.data.entitlements.DeletionEpochs
import com.jay.fxi.data.entitlements.DeletionFinalizer
import com.jay.fxi.data.entitlements.DeletionOrdering
import com.jay.fxi.data.entitlements.DeletionRecord
import com.jay.fxi.data.entitlements.DeletionRecordStore
import com.jay.fxi.data.entitlements.DeletionRetirement
import com.jay.fxi.data.entitlements.DeletionRetirementPort
import com.jay.fxi.data.entitlements.DeletionServerApi
import com.jay.fxi.data.entitlements.DeletionServerOrdering
import com.jay.fxi.data.entitlements.DeletionSnapshot
import com.jay.fxi.data.entitlements.OwnedAuthTransitions
import com.jay.fxi.data.entitlements.RetirementObservation
import com.jay.fxi.data.entitlements.TerminalObligations
import com.jay.fxi.data.entitlements.purge.PurgeControlSnapshotRead
import com.jay.fxi.data.entitlements.purge.PurgeJournalCodec
import com.jay.fxi.data.remote.AuthenticatedApiClient
import com.jay.fxi.di.ServerEndpoints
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
import kotlinx.coroutines.withContext
import org.json.JSONObject

/**
 * S10-6 ②-B (design record `s10_6_b2b_design.record.r1.md` §1–§3): the journey's account-deletion coordinator, on the app's
 * own writer, process gate, auth fence, owned auth transitions and authenticated transport. Only the server, the Firebase SDK
 * and the retirement owner are fixtures, answered by the test APK's ledger, which survives the replacement of this PID.
 */
@Module
@InstallIn(SingletonComponent::class)
internal object E5dJourneyDeletionModule {
    @Provides
    @Singleton
    fun provideAccountDeletionCoordinator(
        @ApplicationContext context: Context,
        tokens: AuthTokenProvider,
        api: AuthenticatedApiClient,
        transitions: AuthTransitionCoordinator,
        endpoints: ServerEndpoints,
        identity: E5dJourneyIdentity
    ): AccountDeletionCoordinator {
        val app = context.applicationContext as FXiApplication
        val gate = app.deletionGate
        // The application's own admission projection, the one its writer publishes into.
        val store = DeletionRecordStore.forInstallation(context, app.deletionAdmission.get())
        val owned = object : OwnedAuthTransitions {
            override suspend fun <T> run(block: suspend () -> T): T = transitions.withOwnedTransition(block)
        }
        val auth = S106DeletionAuth(context, identity)
        val finalizer = DeletionFinalizer(store, gate, TerminalObligations.UNSETTLED, owned, auth)
        return AccountDeletionCoordinator(store, gate, tokens::currentIdentityFence, S106LoggedServer(AuthenticatedDeletionServer(api)), auth,
            owned, S106Control.ordering(context), S106Retirement(store), finalizer,
            endpoints.restBaseUrl.trimEnd('/') + "/api/user/me", CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate))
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

/** The fixed retirement plan the fixture owner reserves; the real owner arrives with P3-i (②-B record §3). */
internal class S106Retirement(private val store: DeletionRecordStore) : DeletionRetirementPort {
    private val plan = DeletionRetirement(DeletionEpochs("s106-u1", "s106-c1"), DeletionEpochs("s106-u2", "s106-c2"))

    private fun before(uid: String) = RetirementObservation(uid, plan.before, PurgeControlSnapshotRead.Journal.Absent)

    /** The rotation confirmed for the reservation the record itself carries, never a plan re-derived here (Sol ②-B r1 ⑥). */
    private fun after(uid: String, reserved: DeletionRetirement): RetirementObservation {
        val row = PurgeJournalCodec.encode(reserved.obligation(uid))
        return RetirementObservation(uid, reserved.after, PurgeControlSnapshotRead.Journal.Present(row, listOf(PurgeJournalCodec.decode(row))))
    }

    override suspend fun reserve(record: DeletionRecord): DeletionRecord? = store.reserve(record, plan, before(record.ownerUid))

    override suspend fun resume(record: DeletionRecord): DeletionRecord? {
        val reserved = record.retirement ?: return record
        if (record.journalReference != null) return record
        S106Control.resumed(record)
        return store.confirmRotation(record, after(record.ownerUid, reserved))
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

    /** The record a retirement resume was handed, as the port received it (⑥). */
    fun resumed(record: DeletionRecord) {
        resumeInput = fields(record)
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
        val stored = prefs(context)
        if (stored.getString("armed", null) != key) return
        // The admission projection, not the writer: the observer never re-enters the store.
        val app = context.applicationContext as FXiApplication
        val record = (app.deletionAdmission.get().deletionSnapshot.value as? DeletionSnapshot.Active)?.record
        val report = fields(record).put("run", stored.getString("run", "")).put("pid", android.os.Process.myPid())
            .put("nonce", E5dJourneyRecord.nonce).put("point", key)
            .put("identity", identityNow(context) ?: JSONObject.NULL).put("purgeJournal", journal(context))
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
                .putString("identity", extras.getString("identity", E5dJourneyIdentity.UID)).commit())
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
                check(edit.commit())
            }
            // A user's own rate-row preference through the app's per-UID store (B row): written for an explicit UID.
            "pref-write" -> kotlinx.coroutines.runBlocking {
                val owner = checkNotNull(entry.tokens().currentIdentityFence())
                check(owner.uid == checkNotNull(extras.getString("uid")))
                checkNotNull(userIntentWriters.write(owner) {
                    EntryAccessS106.rateRows(context).remember(owner.uid,
                        com.jay.fxi.domain.model.RateRowList.FX_BANKS,
                        com.jay.fxi.domain.model.RateRowPreference(hidden = checkNotNull(extras.getString("hidden")).split(",").toSet()))
                }) { "Journey rate-row lifetime retired" }
            }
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
            // The current session's own rate-row preference, read through the same per-UID store the app reads (B row).
            "prefsUid" to identity,
            "prefsHidden" to identity?.let { uid -> kotlinx.coroutines.runBlocking {
                EntryAccessS106.rateRows(context).preferences(uid)[com.jay.fxi.domain.model.RateRowList.FX_BANKS]
                    ?.hidden?.sorted()?.joinToString(",")
            } }
        )
    }

    private fun identityNow(context: Context): String? =
        dagger.hilt.android.EntryPointAccessors.fromApplication(context.applicationContext, E5dJourneyEntryPoint::class.java)
            .identity().currentUid()

    /**
     * The access-epoch store's purge journal exactly as stored: its raw value, read through the production snapshot reader
     * from the store's own file (the store's DataStore is private to it), with the value's SHA-256 and its rows.
     */
    fun journal(context: Context): JSONObject {
        val file = context.applicationContext.preferencesDataStoreFile(com.jay.fxi.data.entitlements.ACCESS_EPOCH_STORE_NAME)
        if (!file.exists()) return JSONObject().put("present", false)
        val preferences = kotlinx.coroutines.runBlocking {
            file.inputStream().use { input -> androidx.datastore.preferences.core.PreferencesSerializer.readFrom(input.source().buffer()) }
        }
        val read = com.jay.fxi.data.entitlements.purge.PurgeControlSnapshotReader().read(preferences).journal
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
    }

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
