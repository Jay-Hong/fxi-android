package com.jay.fxi.service

import android.content.SharedPreferences
import com.jay.fxi.data.entitlements.PurgeScope
import com.jay.fxi.data.entitlements.purge.PurgeManifest
import com.jay.fxi.data.entitlements.purge.PurgeRequest
import com.jay.fxi.data.entitlements.purge.PurgeTargetAdapter
import com.jay.fxi.data.entitlements.purge.TargetOutcome
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/**
 * What storage holds for the push registration preferences, read apart from the instance a clear went through.
 */
internal sealed interface PushPrefsStored {
    /** The same preferences target is confirmed empty or absent, accounting for any recovery copy a fresh load can use. */
    data object Empty : PushPrefsStored

    /** Keys are still stored, or storage could not be read or understood. */
    data class Unconfirmed(val reason: String) : PushPrefsStored
}

/**
 * Clears the dedicated push registration preferences for a USER purge request.
 * Checks the persisted scope before opening the file and the instance scope before editing.
 * A successful outcome requires a successful synchronous commit, an empty `all` snapshot from the
 * same instance, and [stored] answering that storage holds nothing. An empty initial snapshot still
 * takes the commit path, and neither the commit's answer nor the snapshot stands in for [stored]:
 * a file that loaded as empty and a commit that had nothing to write read the same as a clean one.
 *
 * The current app uses these preferences for a legacy token and a device-wide registration flag.
 * Registration also requires the current eligibility checks. The caller must serialize this clear
 * and the journal completion with push registration and local writers across session lifetimes,
 * and must supply [verifyScope] and [stored] for the same preferences name and storage location as [prefs],
 * independently of any in-memory preferences cache.
 *
 * The outcome covers this preferences target alone. The server registration ledger and the
 * terminal push obligation have separate settlement paths.
 */
internal class PushPrefsPurgeAdapter(
    private val prefs: () -> SharedPreferences,
    private val stored: () -> PushPrefsStored,
    private val io: CoroutineDispatcher,
    private val verifyScope: () -> Unit = {}
) : PurgeTargetAdapter {

    override suspend fun purge(request: PurgeRequest): TargetOutcome {
        val caller = currentCoroutineContext()
        caller.ensureActive()
        if (request.target != PurgeManifest.byId(TARGET_ID)) {
            return TargetOutcome.Failed("request does not name the push prefs target")
        }
        if (request.scope != PurgeScope.USER || PurgeScope.USER !in request.namespace.pending.scopes) {
            return TargetOutcome.Failed("push prefs purge requires the user axis")
        }
        return try {
            withContext(io) {
                verifyScope()
                val store = prefs()
                val before = store.all
                if (!isPushPrefsScope(before)) {
                    return@withContext TargetOutcome.Failed("push prefs contain an unknown key or type")
                }
                val had = before.isNotEmpty()
                if (!store.edit().clear().commit()) {
                    return@withContext TargetOutcome.Failed("push prefs clear was not written")
                }
                // S10-9 L3 scene 14: the clear is written, and nothing has read it back yet.
                com.jay.fxi.admission.DeletionGate.process?.observe?.invoke("s106-push-prefs-cleared ${request.cause} had=$had")
                val left = store.all.keys
                if (left.isNotEmpty()) {
                    return@withContext TargetOutcome.Failed("push prefs not verified empty: ${left.sorted()}")
                }
                when (val state = stored()) {
                    is PushPrefsStored.Unconfirmed ->
                        TargetOutcome.Failed("push prefs clear not confirmed in storage: ${state.reason}")
                    PushPrefsStored.Empty -> if (had) TargetOutcome.Removed else TargetOutcome.NothingToRemove
                }
            }.also { caller.ensureActive() }
        } catch (failure: Throwable) {
            caller.ensureActive()
            TargetOutcome.Failed("push prefs clear failed", failure)
        }
    }

    companion object {
        const val TARGET_ID = "prefs:push_prefs"
    }
}
