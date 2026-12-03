package com.jay.fxi.data.entitlements.purge

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import com.jay.fxi.domain.model.FreeTab
import com.jay.fxi.domain.model.RateRowList

/**
 * The caller must close admission and drain all work that can change this store, including
 * reads with write side effects. The caller must read the same file as the writer and report
 * read failures. A confirmed never-created file can be supplied as empty preferences.
 */
internal class OwnedPreferenceDeletionPurge private constructor(
    id: String,
    private val store: DataStore<Preferences>,
    private val drain: suspend (PurgeRequest) -> Unit,
    private val readPersisted: suspend () -> Preferences,
    private val select: (Preferences, String) -> List<String>
) : DeletionPreferencePurge(id) {
    override suspend fun closeAndDrain(request: PurgeRequest) = drain(request)

    override suspend fun isAbsent(uid: String) = select(readPersisted(), uid).isEmpty()

    override suspend fun remove(request: PurgeRequest, authorization: DeletionAuthorization): TargetOutcome {
        var removed = false
        store.edit { current ->
            val names = select(current, authorization.ownerUid)
            for (name in names) current.remove(stringPreferencesKey(name))
            removed = names.isNotEmpty()
        }
        return if (removed) TargetOutcome.Removed else TargetOutcome.NothingToRemove
    }

    companion object {
        fun forUserIntent(store: DataStore<Preferences>, drain: suspend (PurgeRequest) -> Unit, readPersisted: suspend () -> Preferences) =
            OwnedPreferenceDeletionPurge("datastore:fxi_user_intent", store, drain, readPersisted, ::userIntentKeys)

        fun forFreeGraph(store: DataStore<Preferences>, drain: suspend (PurgeRequest) -> Unit, readPersisted: suspend () -> Preferences) =
            OwnedPreferenceDeletionPurge("datastore:fxi_free_graph", store, drain, readPersisted, ::freeGraphKeys)

        fun forFreeTab(store: DataStore<Preferences>, drain: suspend (PurgeRequest) -> Unit, readPersisted: suspend () -> Preferences) =
            OwnedPreferenceDeletionPurge("datastore:fxi_free_tab", store, drain, readPersisted, ::freeTabKeys)
    }
}

private const val RATE_OWNER = "rate_row_owner_uid"
private const val BANK_OWNER = "last_selected_bank_owner_uid"
private const val BANK = "last_selected_bank"
private const val SOURCE = "last_selected_source_uid_"
private const val OWNER = "owner_uid"
private const val TAB = "last_tab"
private const val TAB_PREFIX = "last_tab_uid_"
private val rateAxes = RateRowList.entries.flatMap { list ->
    listOf("rate_row_order_${list.storageValue}", "rate_row_hidden_${list.storageValue}")
}.toSet()
private val series = FreeTab.entries.map { tab -> "visible_series_${tab.storageValue}" }.toSet()

private fun Preferences.strings(): Map<String, String> = asMap().entries.associate { (key, value) ->
    require(value is String) { "Unexpected preference type" }
    key.name to value
}

private fun Map<String, String>.owner(key: String): String? = get(key)?.also {
    require(it.isNotBlank()) { "Blank preference owner" }
}

private fun userIntentKeys(snapshot: Preferences, uid: String): List<String> {
    val values = snapshot.strings()
    val rateOwner = values.owner(RATE_OWNER)
    val bankOwner = values.owner(BANK_OWNER)
    require((bankOwner != null) == (BANK in values)) { "Incomplete bank preference" }
    return values.keys.filter { name ->
        when {
            name == RATE_OWNER -> rateOwner == uid
            name in rateAxes -> {
                requireNotNull(rateOwner) { "Missing rate row owner" }
                rateOwner == uid
            }
            name == BANK_OWNER || name == BANK -> bankOwner == uid
            name.startsWith(SOURCE) -> {
                val sourceUid = name.removePrefix(SOURCE)
                require(sourceUid.isNotBlank()) { "Missing source owner" }
                sourceUid == uid
            }
            else -> error("Unknown user intent preference")
        }
    }
}

private fun freeGraphKeys(snapshot: Preferences, uid: String): List<String> {
    val values = snapshot.strings()
    val owner = values.owner(OWNER)
    require(values.isEmpty() || owner != null) { "Missing series owner" }
    require(values.keys.all { it == OWNER || it in series }) { "Unknown series preference" }
    return if (owner == uid) values.keys.toList() else emptyList()
}

private fun freeTabKeys(snapshot: Preferences, uid: String): List<String> {
    require(uid.isNotBlank() && uid.encodeToByteArray().decodeToString() == uid) { "Invalid requested tab owner" }
    val values = snapshot.strings()
    val owner = values.owner(OWNER)
    require((owner != null) == (TAB in values)) { "Incomplete legacy tab preference" }
    return values.keys.filter { name ->
        when {
            name == OWNER || name == TAB -> owner == uid
            name.startsWith(TAB_PREFIX) -> tabOwner(name.removePrefix(TAB_PREFIX)) == uid
            else -> error("Unknown tab preference")
        }
    }
}

private fun tabOwner(hex: String): String {
    require(hex.isNotEmpty() && hex.length % 2 == 0 && hex.all { it in '0'..'9' || it in 'a'..'f' }) {
        "Invalid tab owner encoding"
    }
    val bytes = ByteArray(hex.length / 2) { index -> hex.substring(2 * index, 2 * index + 2).toInt(16).toByte() }
    val owner = bytes.decodeToString(throwOnInvalidSequence = true)
    require(owner.isNotBlank() && owner.encodeToByteArray().contentEquals(bytes)) { "Invalid tab owner" }
    return owner
}
