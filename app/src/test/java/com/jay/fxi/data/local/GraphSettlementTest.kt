package com.jay.fxi.data.local

import com.jay.fxi.data.local.LegacyMigrationTarget.GRAPH_CACHE_FILES
import com.jay.fxi.data.local.LegacyMigrationTarget.GRAPH_PREFERENCES
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

internal class GraphSettlementTest : SettlementFiles() {
    private val base = "fxi_graph_preferences.preferences_pb"

    private fun File.put(name: String) = resolve(name).apply {
        parentFile!!.mkdirs()
        writeText(name)
    }

    @Test fun G01() = runBlocking {
        for (refused in listOf(GRAPH_PREFERENCES, GRAPH_CACHE_FILES)) {
            val dir = folder.newFolder(refused.name)
            val files = mapOf(GRAPH_CACHE_FILES to dir.put("graph_cache_x.json"), GRAPH_PREFERENCES to dir.put("datastore/$base"))
            val other = files.keys.single { it != refused }
            val journal = LocalMigrationJournal(store(refused.name))
            var refuse = true
            val migration = GraphCacheMigration(journal, dir, {}) { file -> (!refuse || file != files[refused]) && file.delete() }
            suspend fun settle(target: LegacyMigrationTarget) = migration.settleGraph(target, cause) { true }
            assertTrue("G01 isolates the refused target", settle(refused) is CutoverSettlement.Failed)
            assertTrue("G01 sibling still exists before its turn", files.getValue(other).exists())
            assertEquals("G01 sibling succeeds independently", CutoverSettlement.Removed, settle(other))
            assertEquals("G01 refusal leaves only its marker pending", LegacyMigrationStage.CONSUMER_CUTOVER, journal.stage(refused))
            assertEquals("G01 sibling records completion", LegacyMigrationStage.LEGACY_DELETED, journal.stage(other))
            refuse = false
            assertEquals("G01 resumes the refused target", CutoverSettlement.Removed, settle(refused))
            assertEquals("G01 retry commits its marker", LegacyMigrationStage.LEGACY_DELETED, journal.stage(refused))
        }
    }

    @Test fun G02() = runBlocking {
        val dir = folder.newFolder()
        val file = dir.put("graph_cache_again.json")
        val journal = journal()
        val migration = GraphCacheMigration(journal, dir, {}) {
            check(it.delete())
            it.writeText("again")
            true
        }
        assertTrue("G02 detects reappearance after deletion", migration.settleGraph(GRAPH_CACHE_FILES, cause) { true } is CutoverSettlement.Failed)
        assertEquals("G02 retains retry stage", LegacyMigrationStage.CONSUMER_CUTOVER, journal.stage(GRAPH_CACHE_FILES))
        assertEquals("G02 observed the recreated file", "again", file.readText())
    }

    @Test fun G03() = runBlocking {
        val root = folder.newFolder()
        val journal = journal()
        suspend fun inspect(dir: File, target: LegacyMigrationTarget) =
            GraphCacheMigration(journal, dir, {}).settleGraph(target, cause) { true }
        assertEquals("G03 parent confirms missing directory", CutoverSettlement.VerifiedAbsent, inspect(root, GRAPH_PREFERENCES))
        for (unreadable in 1..2) {
            val dir = object : File(root.path) {
                var listings = 0
                override fun listFiles(): Array<File>? = if (++listings == unreadable) null else super.listFiles()
            }
            assertTrue("G03 rejects unavailable enumeration", inspect(dir, GRAPH_CACHE_FILES) is CutoverSettlement.Failed)
        }
        val nonDirectory = root.put("plain")
        assertTrue("G03 unreadable parent cannot prove absence",
            inspect(nonDirectory, GRAPH_PREFERENCES) is CutoverSettlement.Failed)
    }

    @Test fun G04() = runBlocking {
        val dir = folder.newFolder()
        val sidecar = dir.put("datastore/$base.tmp")
        val cache = dir.put("graph_cache_unregistered.json")
        val kept = listOf("datastore/${base}2", "datastore/child/$base", "child/graph_cache_nested.json",
            "graph_cache_name.json.bak", "graph_v2_general.json", "news_cache.json").associate { name -> dir.put(name) to name }
        val migration = GraphCacheMigration(journal(), dir, {})
        val result = migration.settleGraph(GRAPH_PREFERENCES, cause) { true }
        assertEquals("G04 removes a sidecar without the base", CutoverSettlement.Removed, result)
        assertFalse("G04 sidecar is gone", sidecar.exists())
        assertTrue("G04 preferences preserve the cache sibling", cache.exists())
        assertEquals("G04 removes unregistered top-level cache", CutoverSettlement.Removed,
            migration.settleGraph(GRAPH_CACHE_FILES, cause) { true })
        assertFalse("G04 cache is gone", cache.exists())
        assertEquals("G04 preserves nearby and nested files", kept, kept.mapValues { it.key.readText() })
    }
}
