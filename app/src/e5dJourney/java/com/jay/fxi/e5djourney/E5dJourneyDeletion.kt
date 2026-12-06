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
import kotlinx.coroutines.launch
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
        override fun retirement(real: DeletionRetirementPort): DeletionRetirementPort = S106ObservedRetirement(context, real)
        override fun obligations(real: TerminalObligations): TerminalObligations = S106ObservedObligations(context, real)
    }

    /**
     * S10-9 L3 (`l3_design.astra.r1` §3): the app's own RevenueCat identity owner, over the journey's port instead of the SDK's.
     * The settlement owner's `retireOwner` and the owner's mutex and checks are the app's; only RC's remote side is the ledger's.
     */
    @Provides
    @Singleton
    fun provideRevenueCatIdentity(@ApplicationContext context: Context): com.jay.fxi.subscription.RevenueCatIdentity =
        com.jay.fxi.subscription.RevenueCatIdentity(S106RevenueCat(context.applicationContext))
}

/**
 * S10-9 L3 §3: RevenueCat's remote side as the test APK's ledger holds it for the run — whether RC is configured, its user, and
 * each logout. This build has no key, so [enabled] is false as before and the subscription features stay off; only the
 * deletion's own retirement reaches RC. Only a run that turned the RC fixture on (`rc-fixture`, kept across its PIDs) asks the
 * ledger; every other run is RC without a key, as before. In a fixture run an unanswered read fails rather than reading as no key.
 */
internal class S106RevenueCat(private val context: Context) : com.jay.fxi.subscription.RevenueCatPort {
    private fun configured(): JSONObject? {
        if (!S106Control.prefs(context).getBoolean(S106Control.RC_FIXTURE, false)) return null
        val (status, body) = S106Control.ledger("GET", "/api/s106/rc", null)
        check(status == 200) { "S106 RC state unavailable: $status" }
        return JSONObject(body).also { check(it.getBoolean("configured")) { "S106 RC fixture without a user" } }
    }

    private fun unexpected(call: String) = S106Control.ledger("POST", "/api/s106/rc/unexpected", JSONObject().put("call", call))

    override fun enabled(): Boolean = false

    override fun listen(onSignal: () -> Unit) {
        unexpected("listen")
    }

    override fun ensureConfigured(): Boolean = configured() != null

    override fun appUserId(): String = checkNotNull(configured()) { "S106 RC is not configured" }.getString("uid")

    override fun isAnonymous(): Boolean = checkNotNull(configured()) { "S106 RC is not configured" }.getBoolean("anonymous")

    override fun logIn(uid: String, done: (Boolean?) -> Unit) {
        unexpected("login")
        done(null)
    }

    override fun logOut(done: (Boolean) -> Unit) {
        val (status, body) = S106Control.ledger("POST", "/api/s106/rc/logout", JSONObject())
        done(status == 200 && JSONObject(body).getBoolean("ok"))
    }

    override fun premium(done: (Boolean?) -> Unit) {
        unexpected("premium")
        done(null)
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
internal class S106ObservedRetirement(private val context: Context, private val delegate: DeletionRetirementPort) : DeletionRetirementPort {
    // S10-9 L3 §2: a reservation is counted by its successful return as well as by the coordinator's point before it.
    override suspend fun reserve(record: DeletionRecord): DeletionRecord? = delegate.reserve(record)?.also {
        com.jay.fxi.admission.DeletionGate.process?.observe?.invoke("s106-reserve-returned")
    }

    override suspend fun clearPredecessors(record: DeletionRecord): Boolean = delegate.clearPredecessors(record)

    override suspend fun resume(record: DeletionRecord): DeletionRecord? {
        if (record.retirement != null) {
            S106Control.resumed(record)
            S106Control.seen(context, "resume", record)
        }
        val resumed = delegate.resume(record)
        // S10-9 L3 scene 4: the rotation's first attribution, before the coordinator takes its next step.
        if (record.journalReference == null && resumed?.journalReference != null)
            com.jay.fxi.admission.DeletionGate.process?.observe?.invoke("s106-journal-confirmed")
        // S10-9 L3 scene 5 (design §4): what the resume left — the deletion's row restored before the pass runs again. After
        // the first attribution above, so its ledger POST does not come before the point scene 4 observes.
        if (record.retirement != null && resumed != null) S106Control.seen(context, "resume-returned", resumed)
        return resumed
    }
}

/**
 * P3i-6c (Sol 6c r1 ⑧ ⑩): the app's own terminal obligations, as the finalizer reads them. The owner's confirmation always runs,
 * so its effects on disk are the real ones; both its list and the reported one are kept for `inspect`. A run that keeps its D
 * names one obligation as unfinished (the stored `incomplete`): that one is reported PENDING whatever the owner confirmed.
 */
internal class S106ObservedObligations(private val context: Context, private val delegate: TerminalObligations) : TerminalObligations {
    override suspend fun confirm(record: DeletionRecord): List<Obligation> {
        // S10-9 L3 §4: the D this PID's finalizer read, kept outside the PID before anything is settled on it.
        S106Control.seen(context, "confirm", record)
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

    /** S10-9 L3 §3: set by `rc-fixture` for scenes 5–8 only; `configure` and `disable` clear it with the rest. */
    const val RC_FIXTURE = "rc-fixture"

    /** P3i-6c B6_FIVE N2: a key the push preferences never hold. */
    private const val PUSH_PREFS_PROBE = "e5d_unregistered_probe"

    /** P3i-6c B6_FIVE: a key in the cache store that no cutover owns. */
    private val CACHE_PROBE = androidx.datastore.preferences.core.stringPreferencesKey("e5d_unowned_probe")
    private val points = ConcurrentHashMap<String, AtomicInteger>()

    /**
     * S10-9 L3 §5: each published state of the deletion gate as an `s106-gate` record line, from the first `arm` in this PID on,
     * so a scene reads the dying PID's locked traffic from the gate's own move off Empty: the scene's mark comes before the
     * confirming tap, and a request that reaches the server between the two is the open app's. Unconfined: the line is written on
     * the publishing thread, in the publishing call unless that thread is already inside an unconfined resume (then right after
     * it). StateFlow conflates, so a scene takes the first line after its mark that is not Empty.
     */
    private val gateLines = java.util.concurrent.atomic.AtomicBoolean()

    private fun recordGate() {
        val gate = com.jay.fxi.admission.DeletionGate.process ?: return
        if (!gateLines.compareAndSet(false, true)) return
        CoroutineScope(Dispatchers.Unconfined).launch {
            gate.state.collect { E5dJourneyRecord.add("s106-gate", "${it.destination} ${it.revision}") }
        }
    }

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

    /**
     * S10-9 L3 §2 (scenes 1–2): one entitlement query `loss-hold` started on its own worker before the deletion, held after its
     * answer is classified and before the coordinator's apply takes its lock. The armed death releases it and waits, bounded,
     * for the worker's query to return; the apply entry's orders are recorded beside it.
     */
    private class LossProbe {
        val order = java.util.concurrent.atomic.AtomicLong(-1)
        @Volatile var uid: String? = null
        @Volatile var authGeneration = -1L
        @Volatile var outcome: String? = null
        @Volatile var epochsAtHold: JSONObject? = null
        val release = kotlinx.coroutines.CompletableDeferred<Unit>()
        val applied = java.util.concurrent.ConcurrentLinkedQueue<Long>()
        @Volatile var worker: kotlinx.coroutines.Job? = null
        @Volatile var released = false
        @Volatile var workerReturned = false
        @Volatile var waitedMillis = -1L
        @Volatile var beforeRelease: JSONObject? = null
        @Volatile var afterRelease: JSONObject? = null

        // Held once everything the hold records is set: [epochsAtHold] is written last.
        fun json(): JSONObject = JSONObject().put("order", order.get()).put("held", order.get() >= 0 && epochsAtHold != null)
            .put("beforeRelease", beforeRelease ?: JSONObject.NULL).put("afterRelease", afterRelease ?: JSONObject.NULL)
            .put("uid", uid ?: JSONObject.NULL).put("authGeneration", authGeneration).put("outcome", outcome ?: JSONObject.NULL)
            .put("epochsAtHold", epochsAtHold ?: JSONObject.NULL).put("applied", org.json.JSONArray(applied.toList()))
            .put("released", released).put("workerReturned", workerReturned).put("waitedMillis", waitedMillis)
    }

    /** Marks the coroutine `loss-hold` started, so the probe holds that query's answer and no other. */
    private class LossQuery : kotlin.coroutines.AbstractCoroutineContextElement(Key) {
        companion object Key : kotlin.coroutines.CoroutineContext.Key<LossQuery>
    }

    @Volatile private var loss: LossProbe? = null
    private val lossScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private fun holdLoss(context: Context, entry: E5dJourneyEntryPoint) {
        check(loss == null) { "S106 loss already started" }
        val probe = LossProbe().also { loss = it }
        val coordinator = entry.premiumAccessCoordinator()
        val previous = coordinator.onAnswerForTest
        coordinator.onAnswerForTest = { order, intent, active ->
            previous?.invoke(order, intent, active)
            // Only recorded: the callback runs under the coordinator's lock and returns at once.
            probe.applied += order
        }
        coordinator.beforeAnswerAppliedForTest = hold@{ order, fence, identity, outcome ->
            if (kotlinx.coroutines.currentCoroutineContext()[LossQuery] == null || !probe.order.compareAndSet(-1, order))
                return@hold
            probe.uid = identity.ownerUid
            probe.authGeneration = identity.authGeneration
            probe.outcome = outcome.javaClass.simpleName
            // The fence the query started under (design §2.2), not the disk when its answer came back: its owner and user epoch,
            // the two the scene asserts.
            probe.epochsAtHold = JSONObject().put("owner", fence.ownerUid ?: JSONObject.NULL)
                .put("user", fence.userAccessEpoch ?: JSONObject.NULL)
            if (outcome is com.jay.fxi.data.entitlements.EntitlementsOutcome.StableInactive) probe.release.await()
        }
        probe.worker = lossScope.launch(LossQuery()) {
            coordinator.refresh(com.jay.fxi.data.entitlements.RefreshIntent.FORCE_ENTITLEMENTS)
        }
    }

    /**
     * At the armed death: a held answer is released, and its worker's return waited for without any lock of the coordinator's.
     * A worker that ended by cancellation or failure did not return. The access file and journal are read just before the
     * release and after the return, so the scene can see that the stale answer changed neither.
     */
    private fun releaseLoss(context: Context) {
        val probe = loss ?: return
        if (probe.order.get() < 0 || probe.released) return
        probe.released = true
        probe.beforeRelease = lossState(context)
        val started = android.os.SystemClock.elapsedRealtime()
        probe.release.complete(Unit)
        val worker = probe.worker
        probe.workerReturned = worker != null && kotlinx.coroutines.runBlocking {
            kotlinx.coroutines.withTimeoutOrNull(LOSS_RETURN_MILLIS) { worker.join(); !worker.isCancelled }
        } == true
        probe.waitedMillis = android.os.SystemClock.elapsedRealtime() - started
        probe.afterRelease = lossState(context)
    }

    // S10-9 L4 (Astra design r1 A): the four preference files too, so the scene sees the release left the seeded names.
    private fun lossState(context: Context) = JSONObject().put("accessEpochs", accessEpochs(context)).put("purgeJournal", journal(context))
        .put("p7Files", JSONObject(p7Files(context)))

    private const val LOSS_RETURN_MILLIS = 20_000L

    /**
     * S10-9 L3 §5: copies this PID's `s106-wire` and `s106-gate` lines into the death report before the PID exits. Each wire
     * line carries the gate destination sampled when the line was recorded.
     */
    private fun serverLines() = org.json.JSONArray(E5dJourneyRecord.page(0, E5dJourneyRecord.LIMIT, null)?.lines.orEmpty()
        .filter { it.split('\t', limit = 5).getOrNull(2) in setOf("s106-wire", "s106-gate") })

    /** The record a retirement resume was handed, as the port received it (⑥). */
    fun resumed(record: DeletionRecord) {
        resumeInput = fields(record)
    }

    /**
     * S10-9 L3 §4: a record a port was handed in an S106 run, stored by the ledger with this PID before the port acts on it, so
     * a PID that goes on to Empty still shows which operation and revision it took up. Outside an S106 run nothing is sent.
     */
    fun seen(context: Context, kind: String, record: DeletionRecord) {
        if (!enabled(context)) return
        // Design §4: the journal and the push ledger as they stood when the port was handed the record.
        ledgerOrFail("POST", "/api/s106/seen", JSONObject().put("kind", kind).put("pid", android.os.Process.myPid())
            .put("record", fields(record)).put("purgeJournal", journal(context)).put("pushLedgerEntries", pushLedgerEntries(context)))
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
            // S10-9 L3 §4: the reference itself and the owner it retires.
            .put("reference", record.journalReference ?: JSONObject.NULL).put("ownerUid", record.ownerUid)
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
        // S10-9 L3 §2: a held answer reaches the owner in this PID before the death's evidence is read.
        releaseLoss(context)
        // The admission projection, not the writer: the observer never re-enters the store.
        val app = context.applicationContext as FXiApplication
        val record = (app.deletionAdmission.get().deletionSnapshot.value as? DeletionSnapshot.Active)?.record
        // S10-9 L3 scene 14: one read of the access file, so the journal, the epochs and the digest describe the same bytes.
        val access = readAccess(context)
        val report = fields(record).put("run", stored.getString("run", "")).put("pid", android.os.Process.myPid())
            .put("nonce", E5dJourneyRecord.nonce).put("point", key)
            .put("identity", identityNow(context) ?: JSONObject.NULL).put("purgeJournal", journal(access.snapshot))
            .put("accessEpochs", accessEpochs(access.snapshot))
            .put("accessFileSha256", access.bytes?.let { bytes ->
                java.security.MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
            } ?: JSONObject.NULL)
            // S10-9 L3: this PID's points so far, and the terminal targets' local state at the death.
            .put("points", JSONObject(points.mapValues { it.value.get() }))
            .put("pushLedgerEntries", pushLedgerEntries(context)).put("pushPrefsDisk", pushPrefsDisk(context))
            .put("cacheProbe", cacheProbe(context))
            // S10-9 L3 §2, §5: the held answer's delivery, and what this PID sent.
            .put("loss", loss?.json() ?: JSONObject.NULL).put("traffic", serverLines())
            .put("trafficOverflowed", E5dJourneyRecord.overflowed)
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
            "disable" -> {
                loss?.release?.complete(Unit)
                check(stored.edit().clear().commit())
            }
            "arm" -> {
                check(stored.edit().putString("armed", checkNotNull(extras.getString("point")))
                    .putString("run", extras.getString("run", ""))
                    .putBoolean("signout-on-death", extras.getBoolean("signOutOnDeath", false)).commit())
                recordGate()
            }
            "disarm" -> check(stored.edit().remove("armed").commit())
            "rc-fixture" -> check(stored.edit().putBoolean(RC_FIXTURE, true).commit())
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
            // S10-9 L3 scenes 1–2: an entitlement query of the current account, started on its own worker; its answer is held.
            "loss-hold" -> holdLoss(context, entry)
            // S10-9 L3 scenes 1–2: another cause's rotation through the real store, its settlement held, before the deletion
            // begins: the namespace the held query started in is retired by a row the deletion must not take as its own.
            "seed-revoke" -> kotlinx.coroutines.runBlocking {
                entry.settlementHold().hold()
                EntryAccessS106.accessEpochStore(context)
                    .beginRotation(true, false, com.jay.fxi.data.entitlements.purge.PurgeCause.PREMIUM_REVOKE)
            }
            // S10-9 L3 scene 14: the legacy token, a key and type the push preferences hold, written by Android's own commit.
            "push-prefs-seed" -> check(pushPrefs(context).edit().putString(com.jay.fxi.service.PUSH_PREFS_TOKEN, "s106-legacy").commit())
            // S10-9 L3 scenes 5–8: another account's own entry in the app's push registration ledger, through the app's ledger.
            "push-ledger-seed" -> check(kotlinx.coroutines.runBlocking {
                EntryAccessS106.preferences(context).pushLedger()
                    .recordMayExist(checkNotNull(extras.getString("uid")), checkNotNull(extras.getString("token")))
            } != null)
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
            "pushLedgerEntries" to pushLedgerEntries(context),
            "cacheProbe" to cacheProbe(context),
            // S10-9 L3 scenes 1–2: the held answer, as `loss-hold` started it.
            "loss" to loss?.json(),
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
     *
     * S10-9 L4 (Astra design r1 A): `skipBank` leaves the bank choice out; `bankAndSeries` writes the bank choice and the free
     * series alone, and only when the access file's owner is the same account (as `seriesOnly`). The order of the steps is kept.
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
        val seriesOnly = extras.getBoolean("seriesOnly", false)
        val bankAndSeries = extras.getBoolean("bankAndSeries", false)
        val skipBank = extras.getBoolean("skipBank", false)
        check(listOf(seriesOnly, bankAndSeries, skipBank).count { it } <= 1) { "S106 P-7: one write order at a time" }
        if (seriesOnly || bankAndSeries) {
            val accessOwner = kotlinx.coroutines.runBlocking { EntryAccessS106.accessEpochStore(context).load().ownerUid }
            check(accessOwner == uid) { "S106 P-7: the access file's owner is $accessOwner, not $uid" }
        }
        if (!seriesOnly && !bankAndSeries) {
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
        }
        if (!seriesOnly && !skipBank) {
            step("bank", "fxi_user_intent") { userIntentWriters.write(owner) { entry.lastSelectedBankStore().remember(uid, value) } != null }
        }
        if (!seriesOnly && !bankAndSeries) {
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

    /**
     * S10-9 L3: the push registration ledger's entries as stored, `uid:state:id:token hash` in id order (the token itself left
     * out; its SHA-256's first 12 hex digits tell one entry from a re-created one), read from its file without its DataStore. No
     * file is an empty list; a file that does not parse is named, never read as empty.
     */
    private fun pushLedgerEntries(context: Context): Any {
        val file = ledgerFiles(context).first
        if (!file.exists()) return org.json.JSONArray()
        val stored = runCatching { readPreferences(file).asMap() }.getOrElse { return "unreadable ${it.javaClass.simpleName}" }
        val entries = sortedMapOf<Long, MutableMap<String, String>>()
        for ((key, value) in stored) {
            val match = LEDGER_FIELD.matchEntire(key.name) ?: continue
            entries.getOrPut(match.groupValues[1].toLong()) { mutableMapOf() }[match.groupValues[2]] = value.toString()
        }
        fun tokenHash(token: String?) = token?.let {
            java.security.MessageDigest.getInstance("SHA-256").digest(it.toByteArray(Charsets.UTF_8))
                .joinToString("") { b -> "%02x".format(b) }.take(12)
        }
        return org.json.JSONArray(entries.map { (id, field) -> "${field["uid"]}:${field["state"]}:$id:${tokenHash(field["token"])}" })
    }

    private val LEDGER_FIELD = Regex("""entry\.([1-9][0-9]*)\.(uid|state|token)""")

    private fun cacheProbe(context: Context) = cacheFile(context).let { it.exists() && CACHE_PROBE in readPreferences(it) }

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

    /** The access-epoch store's file: its bytes as read once (null when absent) and the snapshot parsed from those bytes. */
    private class AccessRead(val bytes: ByteArray?, val snapshot: com.jay.fxi.data.entitlements.purge.PurgeControlSnapshotRead?)

    /** The access-epoch store's file as stored, read through the production snapshot reader (its DataStore is private to it). */
    private fun readAccess(context: Context): AccessRead {
        val file = context.applicationContext.preferencesDataStoreFile(com.jay.fxi.data.entitlements.ACCESS_EPOCH_STORE_NAME)
        if (!file.exists()) return AccessRead(null, null)
        val bytes = file.readBytes()
        val preferences = kotlinx.coroutines.runBlocking {
            androidx.datastore.preferences.core.PreferencesSerializer.readFrom(okio.Buffer().write(bytes))
        }
        return AccessRead(bytes, com.jay.fxi.data.entitlements.purge.PurgeControlSnapshotReader().read(preferences))
    }

    private fun accessFile(context: Context) = readAccess(context).snapshot

    fun accessEpochs(context: Context): JSONObject = accessEpochs(accessFile(context))

    /**
     * P3i-6c: the owner and live epochs of the access file, as the deletion's reservation observes them (no lock is taken, so a
     * death point may read it). `readable` is false when that observation has none.
     */
    private fun accessEpochs(read: com.jay.fxi.data.entitlements.purge.PurgeControlSnapshotRead?): JSONObject {
        val observed = read?.retirementObservation() ?: return JSONObject().put("readable", false)
        return JSONObject().put("readable", true).put("owner", observed.ownerUid ?: JSONObject.NULL)
            .put("user", observed.epochs.user).put("capability", observed.epochs.capability)
    }

    fun journal(context: Context): JSONObject = journal(accessFile(context))

    /**
     * S10-9 L4 (Astra design r1 B): the access file's stored recovery intents, as the production reader classifies its control
     * record: `control` names the classification, and `intents` lists each intent (an uninterpretable one by that word alone).
     * No lock is taken, so a death point may read it.
     */
    fun recoveryIntents(context: Context): Map<String, Any?> {
        val control = accessFile(context)?.control ?: return mapOf("control" to "absent", "intents" to emptyList<Any>())
        val supported = control as? com.jay.fxi.data.entitlements.control.ControlRecordRead.Supported
            ?: return mapOf("control" to control.javaClass.simpleName, "intents" to emptyList<Any>())
        val intents = supported.arrays[com.jay.fxi.data.entitlements.control.ControlKind.RECOVERY_INTENT]?.entries.orEmpty().map { entry ->
            val intent = (entry as? com.jay.fxi.data.entitlements.control.ControlEntryRead.Interpreted)?.value
                as? com.jay.fxi.data.entitlements.control.RecoveryIntentV1 ?: return@map "uninterpretable"
            mapOf("id" to intent.id, "sessionId" to intent.sessionId, "ownerUid" to intent.ownerUid, "axis" to intent.axis.name,
                "targetEpoch" to intent.targetEpoch)
        }
        return mapOf("control" to "Supported", "schemaVersion" to supported.schemaVersion, "intents" to intents)
    }

    /**
     * The access-epoch store's purge journal exactly as stored: its raw value, read through the production snapshot reader
     * from the store's own file (the store's DataStore is private to it), with the value's SHA-256 and its rows.
     */
    private fun journal(snapshot: com.jay.fxi.data.entitlements.purge.PurgeControlSnapshotRead?): JSONObject {
        val read = snapshot?.journal ?: return JSONObject().put("present", false)
        val present = read as? PurgeControlSnapshotRead.Journal.Present ?: return JSONObject().put("present", false)
            .put("kind", read.javaClass.simpleName)
        fun sha256(text: String) = java.security.MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
        return JSONObject().put("present", true).put("raw", present.raw)
            .put("sha256", sha256(present.raw))
            // S10-9 L3 §4: each stored row's SHA-256 in order, as a deletion record references its row.
            .put("rowHashes", org.json.JSONArray(present.raw.split('\n').map(::sha256)))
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
        // S10-9 L3: the push registration ledger the app's registration and its deletion terminal share.
        fun pushLedger(): com.jay.fxi.service.DataStorePushRegistrationLedger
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
