package com.jay.fxi.service

import android.content.Context
import android.os.SystemClock
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import android.util.Log
import android.util.Xml
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.jay.fxi.data.entitlements.PendingPurge
import com.jay.fxi.data.entitlements.PurgeNamespace
import com.jay.fxi.data.entitlements.PurgeScope
import com.jay.fxi.data.entitlements.purge.PurgeCause
import com.jay.fxi.data.entitlements.purge.PurgeManifest
import com.jay.fxi.data.entitlements.purge.PurgeRequest
import com.jay.fxi.data.entitlements.purge.TargetOutcome
import java.io.File
import java.io.StringReader
import java.nio.ByteBuffer
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.NoSuchFileException
import java.nio.file.attribute.BasicFileAttributes
import java.security.MessageDigest
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.xmlpull.v1.XmlPullParser

/**
 * S10-9 L1 P-13 (`R4c/S10/s10_9/p13_design.claude.r3.md`, scenes 1–3): the push preferences' real storage boundary on API 32,
 * with the app's own [PushPrefsStorage] and [PushPrefsPurgeAdapter] over Android's own SharedPreferences.
 *
 * Each case opens a new name in the device-protected storage, which the app's code does not use, so a new name is this test's
 * first load and a directory whose writes are refused touches nothing of the running app. Every judgment on disk reads both
 * copies apart from the production reader: present or not, their bytes, and the map Android's own pull parser reads from them.
 * Each case asserts its premises (the overlap, the refused write, the empty `all`, both copies) before its conclusion.
 */
@RunWith(AndroidJUnit4::class)
class P13PushPrefsStorageTest {
    private val de: Context = InstrumentationRegistry.getInstrumentation().targetContext.createDeviceProtectedStorageContext()
    private val made = mutableListOf<File>()
    private var lowered: Pair<String, Int>? = null

    /** The request the settlement makes for this target (the JVM tests' values, built directly). */
    private val request = PurgeRequest(
        target = checkNotNull(PurgeManifest.byId(PushPrefsPurgeAdapter.TARGET_ID)),
        scope = PurgeScope.USER,
        cause = PurgeCause.SIGN_OUT,
        namespace = PurgeNamespace(
            "uid-a", currentUserAccessEpoch = "u-new", currentKrxCapabilityEpoch = null,
            pending = PendingPurge(ownerUid = "uid-a", userAccessEpoch = "u-old", krxCapabilityEpoch = null, scopes = setOf(PurgeScope.USER))
        )
    )

    /**
     * A new name for [case] and its main file, by the rule the app's own storage uses (`shared_prefs/<name>.xml` under the data
     * directory; [whereAndroidStores] shows Android follows it here). The file and its recovery copy are removed afterwards.
     */
    private fun name(case: String): Pair<String, File> {
        val name = "p13_${case}_${System.nanoTime()}"
        val file = File(de.dataDir, "shared_prefs/$name.xml")
        made += file
        made += File(file.path + ".bak")
        return name to file
    }

    /**
     * Premises for every case: Android stores a name's file where [name] says (a probe it commits is read back there, which
     * also makes the directory), and the two readers this test judges by take only whole copies: [parse] only a whole map,
     * [read] only a regular file, and absent only for a path that is not there.
     */
    @Before fun whereAndroidStoresAndWhatTheReadersTake() {
        val (probe, file) = name("where")
        val stamp = "p13-${System.nanoTime()}"
        assertTrue("premise: the probe commits",
            de.getSharedPreferences(probe, Context.MODE_PRIVATE).edit().putString("probe", stamp).commit())
        assertEquals("premise: Android stored the probe where this test reads", mapOf("probe" to "string:$stamp"), read(file).map)

        assertEquals("premise: an empty map is read as one", emptyMap<String, String>(), parse("<map />".toByteArray()))
        for (bad in NOT_A_MAP) assertNull("premise: not a whole map: $bad", parse(bad.toByteArray()))
        val (_, dir) = name("dir")
        assertTrue("premise: a directory where a copy would be", dir.mkdir())
        val (_, broken) = name("broken")
        Os.symlink(File(dir.parentFile, "p13_missing_${System.nanoTime()}.xml").path, broken.path)
        val (_, linked) = name("linked")
        Os.symlink(file.path, linked.path)
        for (odd in listOf(dir, broken, linked)) {
            assertTrue("premise: $odd is neither absent nor a copy", runCatching { read(odd) }.isFailure)
        }
        assertFalse("premise: a path that is not there is absent", read(name("none").second).present)
    }

    private fun storage(name: String, file: File) = PushPrefsStorage({ de.getSharedPreferences(name, Context.MODE_PRIVATE) }, file)

    /** One stored copy: absent (null bytes), or its bytes and the map they parse to (null when they are not one). */
    private class Copy(val bytes: ByteArray?) {
        val present get() = bytes != null
        val map: Map<String, String>? = bytes?.let { parse(it) }
        val sha: String? = bytes?.let { b -> MessageDigest.getInstance("SHA-256").digest(b).joinToString("") { "%02x".format(it) } }

        /** Absent, or a whole map with no entries. */
        val absentOrEmpty get() = !present || map == emptyMap<String, String>()

        /** The push keys it holds; it must be absent or a whole map. */
        fun keys(label: String): Set<String> {
            check(!present || map != null) { "$label: a copy that is not a whole map: $this" }
            return map.orEmpty().keys.intersect(KEYS)
        }

        override fun toString() = if (bytes == null) "absent" else "sha=$sha map=$map"
    }

    /** The main file and its recovery copy, read now. */
    private fun copies(file: File) = read(file) to read(File(file.path + ".bak"))

    /** Absent only when the path is not there; a link or anything but a regular file fails, as the app's reader refuses it. */
    private fun read(file: File): Copy {
        val path = file.toPath()
        val attributes = try {
            Files.readAttributes(path, BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
        } catch (_: NoSuchFileException) {
            return Copy(null)
        }
        check(attributes.isRegularFile) { "neither absent nor a regular file: $file" }
        return Copy(Files.readAllBytes(path))
    }

    private fun until(label: String, timeoutMillis: Long = 30_000, predicate: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + timeoutMillis
        while (!predicate()) {
            check(SystemClock.elapsedRealtime() < deadline) { "timed out: $label" }
            SystemClock.sleep(5)
        }
    }

    @After fun cleanup() {
        lowered?.let { (path, mode) -> Os.chmod(path, mode) }
        for (file in made) file.delete()
    }

    /**
     * Scene 1: a purge that starts while the writer it closes has applied both keys that Android has not yet stored. The
     * purge removes them, and neither a write queued before it nor the old writer brings them back.
     */
    @Test fun aPurgeOverlappingAnUnwrittenApplyRemovesTheKeysForGood() = runBlocking {
        val (name, file) = name("overlap")
        val (slow, _) = name("slow")
        val (mark, markFile) = name("mark")
        val storage = storage(name, file)
        val initial = copies(file)
        assertFalse("premise: nothing is stored before the first load: $initial", initial.first.present || initial.second.present)
        // A large write queued first keeps the writes behind it from reaching the disk for a while.
        de.getSharedPreferences(slow, Context.MODE_PRIVATE).edit().putString("slow", "x".repeat(SLOW_CHARS)).apply()
        val old = checkNotNull(storage.capture())
        val applied = CountDownLatch(1)
        val release = CountDownLatch(1)
        val writer = launch(Dispatchers.IO) {
            storage.write(old) {
                storage.prefs.edit().putString(PUSH_PREFS_TOKEN, "p13-overlap").putBoolean(PUSH_PREFS_INTENT, true).apply()
                applied.countDown()
                check(release.await(60, TimeUnit.SECONDS)) { "the writer was never released" }
            }
        }
        val purge = try {
            assertTrue("premise: the writer applied both keys and is held", applied.await(30, TimeUnit.SECONDS))
            val purge = async(Dispatchers.IO) { storage.purge(request) }
            until("the purge closed the writer") { storage.capture() == null }
            val memory = storage.prefs.all.keys
            val overlap = copies(file)
            Log.i(TAG, "scene 1 while the writer is held: memory=$memory main=${overlap.first} bak=${overlap.second}")
            assertFalse("premise: the purge waits for the held writer", purge.isCompleted)
            assertEquals("premise: the instance holds both keys", KEYS, memory)
            assertEquals("premise: the main file holds neither key yet", emptySet<String>(), overlap.first.keys("main"))
            assertEquals("premise: the recovery copy holds neither key yet", emptySet<String>(), overlap.second.keys("bak"))
            purge
        } finally {
            release.countDown()
        }
        writer.join()
        val outcome = purge.await()
        val after = copies(file)
        Log.i(TAG, "scene 1 after the purge: $outcome main=${after.first} bak=${after.second}")
        assertEquals("the purge removed the keys", TargetOutcome.Removed, outcome)
        assertTrue("the main file is absent or an empty map: ${after.first}", after.first.absentOrEmpty)
        assertTrue("the recovery copy is absent or an empty map: ${after.second}", after.second.absentOrEmpty)
        assertEquals("the instance is empty", emptyMap<String, Any?>(), storage.prefs.all)

        // A write queued after everything before it: once it is stored, nothing queued earlier is still to come.
        val stamp = "p13-${System.nanoTime()}"
        de.getSharedPreferences(mark, Context.MODE_PRIVATE).edit().putString("mark", stamp).apply()
        until("the mark is stored") { read(markFile).map?.get("mark") == "string:$stamp" }
        val settled = copies(file)
        assertEquals("no queued write brought a key back to the main file", emptySet<String>(), settled.first.keys("main"))
        assertEquals("no queued write brought a key back to the recovery copy", emptySet<String>(), settled.second.keys("bak"))

        // The writer lifetime reopens with a new generation; the old one writes nothing.
        storage.reopen()
        val fresh = checkNotNull(storage.capture())
        assertNotEquals("premise: the reopened lifetime has a new generation", old, fresh)
        var ran = false
        storage.write(old) { ran = true }
        assertFalse("the old writer's body does not run", ran)
        val reopened = copies(file)
        assertEquals("the old writer brought no key back to the main file", emptySet<String>(), reopened.first.keys("main"))
        assertEquals("the old writer brought no key back to the recovery copy", emptySet<String>(), reopened.second.keys("bak"))
    }

    /**
     * Scene 2: Android refuses the clear's write. The memory is emptied while the disk keeps both keys; a retry with the
     * directory still refused and one after it is restored each settle only on an empty disk.
     */
    @Test fun bARefusedClearKeepsTheDiskAndARetrySettlesOnlyOnAnEmptyDisk() = runBlocking {
        val (name, file) = name("refused")
        val storage = storage(name, file)
        storage.write(storage.capture()) {
            check(storage.prefs.edit().putString(PUSH_PREFS_TOKEN, "p13-refused").putBoolean(PUSH_PREFS_INTENT, true).commit())
        }
        val written = copies(file)
        assertEquals("premise: both keys are stored", KEYS, written.first.keys("main"))
        assertFalse("premise: no recovery copy", written.second.present)
        val dir = checkNotNull(file.parentFile)
        val mode = Os.stat(dir.path).st_mode and PERMISSION_BITS
        try {
            Os.chmod(dir.path, mode and WRITE_BITS.inv())
            lowered = dir.path to mode
            val probe = File(dir, "p13_probe_${System.nanoTime()}")
            made += probe
            val refused = try {
                Os.close(Os.open(probe.path, OsConstants.O_CREAT or OsConstants.O_EXCL or OsConstants.O_WRONLY, OWNER_RW))
                null
            } catch (denied: ErrnoException) {
                denied.errno
            }
            assertEquals("premise: the directory refuses a new file of this UID", OsConstants.EACCES, refused)
            assertTrue("premise: the directory can still be read", dir.list() != null)

            val first = storage.purge(request)
            val afterFirst = copies(file)
            Log.i(TAG, "scene 2 ①: $first main=${afterFirst.first} bak=${afterFirst.second}")
            assertEquals("① the clear was not written", TargetOutcome.Failed("push prefs clear was not written"), first)
            assertEquals("premise: the instance is empty", emptyMap<String, Any?>(), storage.prefs.all)
            assertEquals("premise: the disk keeps its bytes", written.first.sha, afterFirst.first.sha)
            assertFalse("premise: no recovery copy", afterFirst.second.present)

            val second = storage.purge(request)
            val afterSecond = copies(file)
            Log.i(TAG, "scene 2 ②: $second main=${afterSecond.first} bak=${afterSecond.second}")
            assertTrue("② with the memory empty and the write refused: not settled", second is TargetOutcome.Failed)
            assertEquals("② the disk keeps its bytes", written.first.sha, afterSecond.first.sha)
            assertFalse("② no recovery copy", afterSecond.second.present)
        } finally {
            Os.chmod(dir.path, mode)
            lowered = null
        }
        assertEquals("premise: the directory's mode is restored", mode, Os.stat(dir.path).st_mode and PERMISSION_BITS)

        val third = storage.purge(request)
        val afterThird = copies(file)
        Log.i(TAG, "scene 2 ③: $third main=${afterThird.first} bak=${afterThird.second}")
        when (third) {
            TargetOutcome.Removed, TargetOutcome.NothingToRemove -> {
                assertTrue("③ settled: the main file is absent or an empty map", afterThird.first.absentOrEmpty)
                assertTrue("③ settled: the recovery copy is absent or an empty map", afterThird.second.absentOrEmpty)
            }
            is TargetOutcome.Failed -> {
                assertTrue("③ not settled for its storage: $third", third.reason.startsWith("push prefs clear not confirmed in storage"))
                assertEquals("③ not settled: the stored keys are kept", KEYS, afterThird.first.keys("main") + afterThird.second.keys("bak"))
            }
        }
    }

    /**
     * Scene 3: a corrupt file that Android loads as an empty map. The purge refuses it before any write, and Android's own
     * clear, which answers true and writes nothing, is no settlement either.
     */
    @Test fun cACorruptFileThatLoadsEmptyIsNeverSettled() = runBlocking {
        val (name, file) = name("corrupt")
        assertTrue("premise: Android made the preferences directory", checkNotNull(file.parentFile).isDirectory)
        Files.write(file.toPath(), TRUNCATED)
        val storage = storage(name, file)
        assertEquals("premise: the instance loads the corrupt file as empty", emptyMap<String, Any?>(), storage.prefs.all)
        val loaded = copies(file)
        assertArrayEquals("premise: the load left the corrupt bytes", TRUNCATED, loaded.first.bytes)
        assertNull("premise: the corrupt bytes are not a map", loaded.first.map)
        assertFalse("premise: no recovery copy", loaded.second.present)

        val outcome = storage.purge(request)
        val after = copies(file)
        Log.i(TAG, "scene 3: $outcome cause=${(outcome as? TargetOutcome.Failed)?.cause} main=${after.first} bak=${after.second}")
        assertTrue("the purge refuses the corrupt file: $outcome",
            outcome is TargetOutcome.Failed && outcome.reason == "push prefs clear failed" && outcome.cause != null)
        assertArrayEquals("the corrupt bytes are kept", TRUNCATED, after.first.bytes)
        assertFalse("no recovery copy", after.second.present)

        // The control: Android's clear on the same instance answers true and leaves the corrupt bytes; storage says unconfirmed.
        assertTrue("control: Android's clear answers true", storage.prefs.edit().clear().commit())
        val cleared = copies(file)
        assertArrayEquals("control: the corrupt bytes are still there", TRUNCATED, cleared.first.bytes)
        assertFalse("control: no recovery copy", cleared.second.present)
        val stored = readPushPrefsStored(file)
        assertTrue("control: storage is unconfirmed: $stored", stored is PushPrefsStored.Unconfirmed)
    }

    private companion object {
        const val TAG = "P13PushPrefs"
        val KEYS = setOf(PUSH_PREFS_TOKEN, PUSH_PREFS_INTENT)

        /** About 4 MB of characters for the write queued first. */
        const val SLOW_CHARS = 4_000_000

        /** The permission bits of a mode, its write bits, and an owner's read and write. */
        const val PERMISSION_BITS = 0b111_111_111_111
        const val WRITE_BITS = 0b010_010_010
        const val OWNER_RW = 0b110_000_000

        /** A file cut off inside its first entry. */
        val TRUNCATED = "<?xml version='1.0' encoding='utf-8' standalone='yes' ?>\n<map>\n    <string name=\"$PUSH_PREFS_TOKEN\">p13"
            .toByteArray()

        /** Bytes the readers must refuse (Sol commit reviews r1 and r2). */
        val NOT_A_MAP = listOf("<map>broken</map>", "<map unexpected=\"1\" />", "<map><!-- p13 --></map>",
            "<map><boolean name=\"a\" value=\"yes\" /></map>", "<map xmlns=\"urn:p13\" />", "<map xmlns=\"\" />",
            "<p:map xmlns:p=\"urn:p13\" />", "<?p13 probe?><map />")

        /**
         * A shared-preferences map as name → "type:value", or null for bytes that are not one whole map: strict UTF-8, no
         * comment, CDATA, declaration or processing instruction but a leading XML declaration, a root `<map>` with no
         * attributes (namespace processing off, so a namespace declaration counts as one, as in the app's reader), and inside
         * it only whitespace and `<string name>` / `<boolean name value>` entries. Read with Android's pull parser, apart from
         * the app's reader.
         */
        fun parse(bytes: ByteArray): Map<String, String>? = try {
            val text = Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString()
            check("<!" !in text && text.indexOf("<?", 1) < 0 && (!text.startsWith("<?") || text.startsWith("<?xml ")))
            val parser = Xml.newPullParser().apply {
                setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false)
                setInput(StringReader(text))
            }
            fun next(): Int {
                var event = parser.next()
                while (event == XmlPullParser.TEXT && parser.isWhitespace) event = parser.next()
                return event
            }
            check(next() == XmlPullParser.START_TAG && parser.name == "map" && parser.attributeCount == 0)
            val values = LinkedHashMap<String, String>()
            while (next() == XmlPullParser.START_TAG) {
                val key = checkNotNull(parser.getAttributeValue(null, "name"))
                val value = when (parser.name) {
                    "string" -> {
                        check(parser.attributeCount == 1)
                        "string:${parser.nextText()}"
                    }
                    "boolean" -> {
                        check(parser.attributeCount == 2)
                        val flag = checkNotNull(parser.getAttributeValue(null, "value"))
                        check((flag == "true" || flag == "false") && parser.next() == XmlPullParser.END_TAG)
                        "boolean:$flag"
                    }
                    else -> error("<${parser.name}>")
                }
                check(values.put(key, value) == null)
            }
            check(parser.eventType == XmlPullParser.END_TAG && parser.name == "map" && next() == XmlPullParser.END_DOCUMENT)
            values
        } catch (_: Exception) {
            null
        }
    }
}
