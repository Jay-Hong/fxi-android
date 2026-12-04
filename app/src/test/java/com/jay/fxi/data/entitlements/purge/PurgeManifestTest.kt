package com.jay.fxi.data.entitlements.purge

import com.jay.fxi.data.entitlements.PurgeScope
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The manifest against the code it claims to describe.
 *
 * A surface that exists and is not listed is the failure this file exists to catch: the purger
 * reports on what the manifest knows, so an unlisted store is silently nobody's obligation. The
 * source of truth here is the app's own sources, walked at test time rather than copied into a
 * list that would drift.
 */
class PurgeManifestTest {

    private val mainSources = File("src/main/java/com/jay/fxi")

    private fun sources(): List<File> = mainSources.walkTopDown().filter { it.extension == "kt" }.toList()

    /** Every DataStore the app declares is classified. */
    @Test
    fun `every preferences datastore is in the manifest`() {
        val declared = Regex("""preferencesDataStore\(\s*(?:name\s*=\s*)?"?([A-Za-z0-9_]+)"?""")
            .findAll(sources().joinToString("\n") { it.readText() })
            .map { it.groupValues[1] }
            .toMutableSet()
        // Two stores name their file through a constant; resolve those the same way a reader would.
        val constants = Regex("""(?:private )?const val ([A-Z_]+)\s*=\s*"(fxi_[a-z_]+)"""")
            .findAll(sources().joinToString("\n") { it.readText() })
            .associate { it.groupValues[1] to it.groupValues[2] }
        val names = declared.map { constants[it] ?: it }.filter { it.startsWith("fxi_") }.toSet()

        // Positive control: the walk and the pattern must actually resolve the stores we know are
        // declared, or an empty result would let this test pass while seeing nothing.
        listOf(
            "fxi_access_epoch", "fxi_push_registration_ledger", "fxi_user_intent", "fxi_free_graph",
            "fxi_free_tab", "fxi_cache", "fxi_bank_preferences", "fxi_backupable_user_intent"
        ).forEach { assertTrue("선언을 못 찾았다: $it (정규식이 코드와 어긋났다)", it in names) }
        val listed = PurgeManifest.TARGETS.map { it.id }.toSet()
        names.forEach { name ->
            assertTrue(
                "manifest 에 없는 DataStore: $name",
                listed.any { it == "datastore:$name" || it.startsWith("datastore:$name#") }
            )
        }
    }

    /** Every SharedPreferences file the app opens is classified. */
    @Test
    fun `every shared preferences file is in the manifest`() {
        val open = Regex("""\bgetSharedPreferences\s*\(""")
        val argument = Regex("""\s*(?:"([A-Za-z0-9_]+)"|([A-Za-z_][A-Za-z0-9_]*))\s*,""")
        val constant = Regex("""(?m)^[ \t]*(?:(?:private|internal|public|protected)\s+)?const val ([A-Za-z_][A-Za-z0-9_]*)\s*=\s*"([A-Za-z0-9_]+)"[ \t]*(?://[^\r\n]*)?$""")
        val resolved = sources().flatMap { file ->
            val text = file.readText()
            val constants = constant.findAll(text).groupBy({ it.groupValues[1] }, { it.groupValues[2] })
            open.findAll(text).map { call ->
                val name = checkNotNull(argument.matchAt(text, call.range.last + 1)) {
                    "SharedPreferences 파일 이름을 읽을 수 없다: ${file.path}"
                }
                val (literal, identifier) = name.destructured
                literal.ifEmpty {
                    checkNotNull(constants[identifier]?.singleOrNull()) {
                        "SharedPreferences const val 을 확인할 수 없다: ${file.path}: $identifier"
                    }
                }
            }.toList()
        }.toSet()

        listOf("push_prefs", "alert_prefs", "free_snapshot").forEach {
            assertTrue("선언을 못 찾았다: $it (정규식이 코드와 어긋났다)", it in resolved)
        }
        val listed = PurgeManifest.TARGETS.map { it.id }.toSet()
        resolved.forEach { name ->
            assertTrue("manifest 에 없는 SharedPreferences: $name", "prefs:$name" in listed)
        }
    }

    /** Ids are unique, and every target says who deletes it. */
    @Test
    fun `targets are unique and attributed`() {
        val ids = PurgeManifest.TARGETS.map { it.id }
        assertEquals("중복 id", ids.size, ids.toSet().size)
        PurgeManifest.TARGETS.forEach {
            assertTrue("소유자 없음: ${it.id}", it.owner.isNotBlank())
            assertTrue("설명 없음: ${it.id}", it.note.isNotBlank())
        }
    }

    /**
     * The control plane is out of every axis.
     *
     * `ANDROID_V2_PLAN.md` §7 S1 says the journal, the registration ledger and the deletion state
     * are what protect the work; a purge that could reach them would erase its own instructions.
     */
    @Test
    fun `control plane and device state belong to no axis`() {
        PurgeManifest.TARGETS.filter { it.classification == PurgeClassification.NOT_USER_DATA }
            .forEach { assertEquals("축이 붙은 control plane: ${it.id}", emptySet<PurgeScope>(), it.scopes) }

        listOf(
            "datastore:fxi_access_epoch",
            "datastore:fxi_push_registration_ledger",
            "prefs:alert_prefs",
            "prefs:free_snapshot"
        ).forEach {
            assertEquals(
                "보존 대상이 아님: $it",
                PurgeClassification.NOT_USER_DATA,
                PurgeManifest.byId(it)?.classification
            )
        }
    }

    /**
     * The surfaces classified as this purger's own work are the S3 topic last-known store (S3-R2), the two S4 Graph V2
     * disk stores (B1a-2: general per UID and user epoch; KRX per UID, user and capability epoch) and the S4 session-memory
     * graph recorder (F2e: its state, its sink's queue and ledger and the request coordinator's registered captures).
     *
     * The topic and graph runtimes are still not wired (동결 후 13번); the stores and the recorder landed ahead of them, with
     * their deletion adapters not registered in production, so a purge stays Deferred. The memory target is a process holder,
     * not a storage surface, so the source walks above cannot see it; it is pinned here by name. Any other `DERIVED_HERE` entry
     * means either another runtime landed — and this test should be updated with it — or a legacy surface was quietly
     * reclassified.
     */
    @Test
    fun `the derived targets are the topic last-known store, the graph v2 stores and the graph recorder`() {
        assertEquals(
            setOf("datastore:fxi_topic_last_known", "file:graph_v2_general", "file:graph_v2_krx", "memory:graph_recorder"),
            PurgeManifest.TARGETS.filter { it.classification == PurgeClassification.DERIVED_HERE }.map { it.id }.toSet()
        )
    }

    /**
     * S4 B2b-1 (B2-M01): the graph selection store is the user's own intent - deleted only by an authorised account deletion,
     * on the user axis, by the adapter that answers for exactly this id.
     */
    @Test
    fun `the backupable intent store is an account deletion obligation on the user axis`() {
        val matching = PurgeManifest.TARGETS.filter { it.id == "datastore:fxi_backupable_user_intent" }
        assertEquals("정확히 한 항목", 1, matching.size)
        val target = matching.single()
        assertEquals(PurgeClassification.ACCOUNT_DELETION_ONLY, target.classification)
        assertEquals(setOf(PurgeScope.USER), target.scopes)
        assertEquals("account deletion obligation", target.owner)
        assertTrue(target.note.isNotBlank())
        assertEquals(target.id, GraphSelectionPurgeAdapter.TARGET_ID)
    }

    /**
     * S4 F2e (A3): the session-memory graph recorder is one derived target on the user axis alone, apart from the general disk
     * store, deleted by the adapter that answers for exactly this id.
     */
    @Test
    fun `the graph recorder memory target is derived on the user axis`() {
        val matching = PurgeManifest.TARGETS.filter { it.id == "memory:graph_recorder" }
        assertEquals("정확히 한 항목", 1, matching.size)
        val target = matching.single()
        assertEquals(PurgeClassification.DERIVED_HERE, target.classification)
        assertEquals("contract(G11): memory target USER+CAPABILITY", setOf(PurgeScope.USER, PurgeScope.CAPABILITY), target.scopes)
        assertEquals("S4", target.owner)
        assertTrue(target.note.isNotBlank())
        assertEquals(target.id, GraphRecorderPurgeAdapter.TARGET_ID)
    }

    /** The legacy surfaces keep the owners §9.1 gave them. */
    @Test
    fun `legacy surfaces keep their cutover owners`() {
        assertEquals("S3", PurgeManifest.byId("datastore:fxi_cache#rates")?.owner)
        assertEquals("S7", PurgeManifest.byId("datastore:fxi_cache#last_bank")?.owner)
        assertEquals("S4", PurgeManifest.byId("datastore:fxi_graph_preferences")?.owner)
        assertEquals("S4", PurgeManifest.byId("file:graph_cache")?.owner)
        assertEquals("S10", PurgeManifest.byId("file:news_cache")?.owner)
    }
}
