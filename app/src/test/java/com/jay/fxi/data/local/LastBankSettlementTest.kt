package com.jay.fxi.data.local

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import java.io.IOException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

internal class LastBankSettlementTest : SettlementFiles() {
    @Test fun B01() = runBlocking {
        val real = cache()
        val diskError = IOException("terminal edit refused")
        var refuse = true
        val store = object : DataStore<Preferences> by real {
            override suspend fun updateData(transform: suspend (Preferences) -> Preferences): Preferences {
                if (refuse) throw diskError
                return real.updateData(transform)
            }
        }
        val journal = journal()
        val target = LegacyMigrationTarget.LAST_BANK_SELECTION
        journal.terminal(target)
        val runner = LastBankSelectionMigration(journal, {}, {})
        suspend fun settle() = runner.settleLastBank(CacheService.RetiredKeys(store), cause) { error("terminal readiness") }
        val result = settle()
        assertTrue("B01 surfaces the terminal edit failure", result is CutoverSettlement.Failed && result.cause === diskError)
        assertEquals("B01 retains the terminal marker", LegacyMigrationStage.LEGACY_DELETED, journal.stage(target))
        refuse = false
        assertEquals("B01 retries the physical removal", CutoverSettlement.Removed, settle())
    }

    @Test fun B02() = runBlocking {
        val store = cache()
        val user = store("fxi_user_intent")
        user.edit {
            it[stringPreferencesKey("last_selected_bank_owner_uid")] = "owner"
            it[stringPreferencesKey("last_selected_bank")] = "kept"
        }
        val preference = user.values()
        store.edit {
            it[intPreferencesKey("last_bank_unlisted")] = 17
            it[stringPreferencesKey("last_bank")] = "near"
            it[stringPreferencesKey("xlast_bank_usd-krw")] = "keep"
        }
        val before = store.values()
        val runner = LastBankSelectionMigration(journal(), {}, {})
        assertEquals("B02 observes the retired prefix", CutoverSettlement.Removed,
            runner.settleLastBank(CacheService.RetiredKeys(store), cause) { true })
        assertEquals("B02 removes every prefix key only", before - setOf("last_bank_usd-krw", "last_bank_jpy-krw", "last_bank_unlisted"),
            store.values())
        assertEquals("B02 preserves the v2 owner and preference", preference, user.values())
    }
}
