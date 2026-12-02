package com.jay.fxi.data.local

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import com.jay.fxi.data.entitlements.purge.PurgeCause
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

internal abstract class SettlementFiles {
    @get:Rule val folder = TemporaryFolder()
    private val jobs = mutableListOf<Job>()

    fun store(name: String, fixture: String? = null): DataStore<Preferences> {
        val file = File(folder.root, "$name.preferences_pb")
        if (fixture != null) {
            check(!file.exists())
            checkNotNull(javaClass.classLoader!!.getResourceAsStream(fixture)).use { input ->
                file.outputStream().use { input.copyTo(it) }
            }
        }
        val job = SupervisorJob().also { jobs += it }
        return PreferenceDataStoreFactory.create(scope = CoroutineScope(job + Dispatchers.IO)) { file }
    }

    suspend fun closeStores() {
        jobs.forEach { it.cancelAndJoin() }
        jobs.clear()
    }

    @After fun close() = runBlocking { closeStores() }

    fun cache() = store("fxi_cache", "fixtures/v122/fxi_cache.v122.preferences_pb")
    fun journal() = LocalMigrationJournal(store("journal"))
    suspend fun DataStore<Preferences>.values() = data.first().asMap().mapKeys { it.key.name }
    suspend fun LocalMigrationJournal.terminal(target: LegacyMigrationTarget) {
        check(detect(target) == MigrationAdvance.Advanced)
        check(cutover(target) {} == MigrationAdvance.Advanced)
        check(deleteLegacy(target) {} == MigrationAdvance.Advanced)
    }

    val cause = PurgeCause.SIGN_OUT
}

internal class RatesSettlementTest : SettlementFiles() {
    @Test fun R01() = runBlocking {
        val store = cache()
        val journal = journal()
        val runner = RatesCacheMigration(journal) { deleteLegacyRateKeys(store) }
        runner.run {}
        store.edit { it[LegacyRateCacheKeys.RATES] = "recreated" }
        suspend fun settle() = runner.settleRates(CacheService.RetiredKeys(store), cause) { error("terminal readiness") }
        assertEquals("R01 removes the recreated rate", CutoverSettlement.Removed, settle())
        assertEquals("R01 both rate names are absent", setOf("last_bank_usd-krw", "last_bank_jpy-krw"), store.values().keys)
        assertEquals("R01 repeats with fresh absence", CutoverSettlement.VerifiedAbsent, settle())
    }

    @Test fun R02() = runBlocking {
        val store = cache()
        store.edit { it[stringPreferencesKey("sentinel")] = "keep" }
        val runner = RatesCacheMigration(journal()) { deleteLegacyRateKeys(store) }
        assertEquals("R02 observes the captured rates", CutoverSettlement.Removed,
            runner.settleRates(CacheService.RetiredKeys(store), cause) { true })
        assertEquals("R02 preserves both banks and the sentinel",
            mapOf("last_bank_usd-krw" to "kb", "last_bank_jpy-krw" to "hana", "sentinel" to "keep"), store.values())
    }
}
