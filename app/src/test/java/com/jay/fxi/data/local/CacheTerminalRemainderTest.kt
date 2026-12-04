package com.jay.fxi.data.local

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import com.jay.fxi.data.entitlements.ObligationState
import java.io.IOException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

/** P3i-6c D9b: the deletion terminal removes the fxi_cache keys no cutover owns and confirms it by a fresh read. */
internal class CacheTerminalRemainderTest : SettlementFiles() {
    @Test fun unownedKeysGoAndTheCutoverKeysStay() = runBlocking {
        val store = cache()
        val owned = store.values()
        store.edit {
            it[stringPreferencesKey("sentinel")] = "remove"
            it[booleanPreferencesKey("graph_selection_usd")] = true
            it[stringPreferencesKey("bank_last_usd-krw")] = "not the prefix"
        }
        assertEquals(ObligationState.DONE, CacheService.RetiredKeys(store).removeUnowned())
        assertEquals("rates, their timestamp and both banks stay", owned, store.values())
        assertEquals("a repeat finds nothing to remove", ObligationState.DONE, CacheService.RetiredKeys(store).removeUnowned())
        assertEquals(owned, store.values())
    }

    @Test fun anEmptyStoreIsDone() = runBlocking {
        val store = store("fxi_cache")
        assertEquals(ObligationState.DONE, CacheService.RetiredKeys(store).removeUnowned())
        assertEquals(emptyMap<String, Any>(), store.values())
    }

    @Test fun aKeyStillPresentAfterTheEditIsPending() = runBlocking {
        val real = cache()
        real.edit { it[stringPreferencesKey("sentinel")] = "kept" }
        val store = object : DataStore<Preferences> by real {
            override suspend fun updateData(transform: suspend (Preferences) -> Preferences): Preferences = real.data.first()
        }
        assertEquals(ObligationState.PENDING, CacheService.RetiredKeys(store).removeUnowned())
        assertEquals("kept", real.values()["sentinel"])
    }

    @Test fun aFailedEditOrReadThrows() = runBlocking {
        val real = cache()
        val editError = IOException("edit")
        val refusing = object : DataStore<Preferences> by real {
            override suspend fun updateData(transform: suspend (Preferences) -> Preferences): Preferences = throw editError
        }
        assertEquals("edit", runCatching { CacheService.RetiredKeys(refusing).removeUnowned() }.exceptionOrNull()?.message)
        val readError = IOException("read")
        val unreadable = object : DataStore<Preferences> by real {
            override val data: Flow<Preferences> = flow { throw readError }
        }
        assertEquals("read", runCatching { CacheService.RetiredKeys(unreadable).removeUnowned() }.exceptionOrNull()?.message)
    }
}
