package com.jay.fxi.data.entitlements.purge

import androidx.datastore.preferences.core.Preferences
import com.jay.fxi.data.local.BackupableUserIntentStore
import com.jay.fxi.data.local.GraphSelectionPreferencesCodec

/**
 * The caller must close admission and drain every writer of the retiring lifetime, and supply
 * a fresh persisted snapshot of the same file as [store] under that exclusion.
 */
internal class GraphSelectionDeletionPurge(
    private val store: BackupableUserIntentStore,
    private val drain: suspend (PurgeRequest) -> Unit,
    private val readPersisted: suspend () -> Preferences
) : DeletionPreferencePurge(GraphSelectionPurgeAdapter.TARGET_ID) {
    override suspend fun closeAndDrain(request: PurgeRequest) = drain(request)

    override suspend fun isAbsent(uid: String): Boolean {
        var absent = true
        for (key in readPersisted().asMap().keys) {
            if (!GraphSelectionPreferencesCodec.isGraphNamespace(key.name)) continue
            if (GraphSelectionPreferencesCodec.keyFromName(key.name).uid == uid) absent = false
        }
        return absent
    }

    override suspend fun remove(request: PurgeRequest, authorization: DeletionAuthorization): TargetOutcome =
        GraphSelectionPurgeAdapter(store) { authorization }.purge(request)
}
