package com.jay.fxi.service

import android.content.SharedPreferences
import com.jay.fxi.data.entitlements.PurgeScope
import com.jay.fxi.data.entitlements.control.SealSourceTripwire
import com.jay.fxi.data.entitlements.purge.DormantAdapterSourceChecks
import com.jay.fxi.data.entitlements.purge.PurgeAdapterContract
import com.jay.fxi.data.entitlements.purge.PurgeCause
import com.jay.fxi.data.entitlements.purge.PurgeManifest
import com.jay.fxi.data.entitlements.purge.PurgeRequest
import com.jay.fxi.data.entitlements.purge.PurgeTarget
import com.jay.fxi.data.entitlements.purge.TargetOutcome
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ThreadContextElement
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.Rule
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.util.Collections
import java.util.concurrent.Executors
import kotlin.coroutines.CoroutineContext

/**
 * P3-i step 4, second half: the push registration preferences settle as removed or verified empty only
 * when the clearing's commit succeeded, the same instance reads empty and the storage check confirms it, and
 * the source checks pin named openers, writer forms and direct adapter references.
 */
class PushPrefsSettlementContractTest {

    @get:Rule val folder = TemporaryFolder()

    /** Named here, not through the adapter: a request for this target is what the adapter must accept. */
    private val target: PurgeTarget = checkNotNull(PurgeManifest.byId("prefs:push_prefs"))

    private fun request(
        scope: PurgeScope = PurgeScope.USER,
        axes: Set<PurgeScope> = setOf(PurgeScope.USER),
        owner: String? = "uid-a",
        epochs: Boolean = true,
        target: PurgeTarget = this.target,
        cause: PurgeCause = PurgeCause.SIGN_OUT
    ): PurgeRequest = PurgeAdapterContract.request(target, scope, axes, owner, epochs, cause)

    /**
     * What a restart would read, kept apart from the instance's memory. [check] is the adapter's storage check over it:
     * anything stored, or a file that cannot be read, is unconfirmed.
     */
    private class Storage(initial: Map<String, Any?> = emptyMap()) {
        val values = LinkedHashMap(initial)
        var unreadable: String? = null
        var onCheck: () -> Unit = {}
        var checks = 0
        val check: () -> PushPrefsStored = {
            checks += 1
            onCheck()
            val reason = unreadable
            when {
                reason != null -> PushPrefsStored.Unconfirmed(reason)
                values.isNotEmpty() -> PushPrefsStored.Unconfirmed("stored keys ${values.keys.sorted()}")
                else -> PushPrefsStored.Empty
            }
        }
    }

    /**
     * The file in memory, with the framework rules the adapter relies on: `all` is a copy, an edit is kept apart
     * until `commit` or `apply`, and both then reach memory. [at] runs before each step — `read`, `edit`, `clear`,
     * `commit` — and may throw. [onCommit] runs after the edit reached memory, may change [values], and answers for
     * storage; with [refuseBeforeMemory] the write is refused before memory changes. A commit reaches [storage] only
     * when it changed memory and storage accepted it: an accepted commit with no memory change returns true without writing.
     */
    private class MemoryPrefs(
        initial: Map<String, Any?> = emptyMap(),
        private val at: (String) -> Unit = {},
        private val refuseBeforeMemory: Boolean = false,
        val storage: Storage = Storage(initial),
        private val onCommit: (MutableMap<String, Any?>) -> Boolean = { true }
    ) : SharedPreferences {
        val values = LinkedHashMap(initial)
        var commits = 0
        var applies = 0

        override fun getAll(): MutableMap<String, *> {
            at("read")
            return LinkedHashMap(values)
        }

        override fun getString(key: String?, defValue: String?): String? = values[key] as String? ?: defValue
        @Suppress("UNCHECKED_CAST")
        override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? =
            values[key] as MutableSet<String>? ?: defValues
        override fun getInt(key: String?, defValue: Int): Int = values[key] as Int? ?: defValue
        override fun getLong(key: String?, defValue: Long): Long = values[key] as Long? ?: defValue
        override fun getFloat(key: String?, defValue: Float): Float = values[key] as Float? ?: defValue
        override fun getBoolean(key: String?, defValue: Boolean): Boolean = values[key] as Boolean? ?: defValue
        override fun contains(key: String?): Boolean = key in values
        override fun edit(): SharedPreferences.Editor {
            at("edit")
            return Edits()
        }
        override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
        override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit

        private inner class Edits : SharedPreferences.Editor {
            private var clearing = false
            private val puts = LinkedHashMap<String, Any?>()
            private val removed = mutableSetOf<String>()

            private fun put(key: String?, value: Any?): SharedPreferences.Editor = also { puts[checkNotNull(key)] = value }
            override fun putString(key: String?, value: String?) = put(key, value)
            override fun putStringSet(key: String?, values: MutableSet<String>?) = put(key, values)
            override fun putInt(key: String?, value: Int) = put(key, value)
            override fun putLong(key: String?, value: Long) = put(key, value)
            override fun putFloat(key: String?, value: Float) = put(key, value)
            override fun putBoolean(key: String?, value: Boolean) = put(key, value)
            override fun remove(key: String?): SharedPreferences.Editor = also { removed += checkNotNull(key) }
            override fun clear(): SharedPreferences.Editor {
                at("clear")
                return also { clearing = true }
            }

            /** Whether memory changed. */
            private fun land(): Boolean {
                val before = LinkedHashMap(values)
                if (clearing) values.clear()
                removed.forEach(values::remove)
                values.putAll(puts)
                return values != before
            }

            override fun commit(): Boolean {
                at("commit")
                commits += 1
                if (refuseBeforeMemory) return false
                val changed = land()
                val accepted = onCommit(values)
                if (accepted && changed) {
                    storage.values.clear()
                    storage.values.putAll(values)
                }
                return accepted
            }

            override fun apply() {
                applies += 1
                land()
            }
        }
    }

    /** Hands out [prefs] and counts how often it was asked for. */
    private class Opens(private val prefs: SharedPreferences) {
        var calls = 0
        val open: () -> SharedPreferences = { calls += 1; prefs }
    }

    private fun purge(prefs: MemoryPrefs, request: PurgeRequest = request(), opens: Opens = Opens(prefs)): TargetOutcome =
        runBlocking { PushPrefsPurgeAdapter(opens.open, prefs.storage.check, Dispatchers.IO).purge(request) }

    private fun failure(outcome: TargetOutcome) = PurgeAdapterContract.failure(outcome)
    private fun chainHas(failure: Throwable?, type: Class<out Throwable>, message: String) =
        PurgeAdapterContract.chainHas(failure, type, message)

    private fun settlesAsRemoved(initial: Map<String, Any?>) {
        val prefs = MemoryPrefs(initial)
        assertEquals(TargetOutcome.Removed, purge(prefs))
        assertEquals(emptyMap<String, Any?>(), prefs.values)
        assertEquals("one write through to storage", 1, prefs.commits)
        assertEquals("no asynchronous write", 0, prefs.applies)
        assertEquals("one storage check", 1, prefs.storage.checks)
        assertEquals(emptyMap<String, Any?>(), prefs.storage.values)
    }

    @Test fun A01_theIntentAndTheLegacyTokenGoAndSettleAsRemoved() =
        settlesAsRemoved(mapOf("fcm_token" to "t", "should_register" to true))

    @Test fun A02_theLegacyTokenAloneSettlesAsRemoved() = settlesAsRemoved(mapOf("fcm_token" to "t"))

    @Test fun A03_aRaisedIntentAloneSettlesAsRemoved() = settlesAsRemoved(mapOf("should_register" to true))

    /** What a sign-out leaves: the key is still there, so the file is not yet empty. */
    @Test fun A04_aLoweredIntentAloneIsStillRemoved() = settlesAsRemoved(mapOf("should_register" to false))

    @Test fun A05_anEmptyFileSettlesAsNothingToRemoveAndStillCommits() {
        val prefs = MemoryPrefs()
        assertEquals(TargetOutcome.NothingToRemove, purge(prefs))
        assertEquals("commit is called even for an empty file", 1, prefs.commits)
        assertEquals(0, prefs.applies)
        assertEquals("an empty file is checked in storage too", 1, prefs.storage.checks)
    }

    @Test fun A06_keysAndTypesNobodyKnowsKeepTheObligation() {
        settlesAsRemoved(mapOf("should_register" to true))
        val original = mapOf("other" to 3, "flag" to "true", "set" to mutableSetOf("a"))
        val prefs = MemoryPrefs(original)
        val outcome = purge(prefs)
        assertTrue("B6_PUSH_STORED unclassified memory refused", outcome is TargetOutcome.Failed)
        assertEquals("B6_PUSH_STORED unclassified memory commits", 0, prefs.commits)
        assertEquals("B6_PUSH_STORED unclassified memory retained", original, prefs.values)
    }

    @Test fun A07a_aWriteStorageRefusedFailsWhateverWasThereAndWhereverItFailed() {
        for (initial in listOf(emptyMap(), mapOf<String, Any?>("fcm_token" to "t", "should_register" to true))) {
            for (beforeMemory in listOf(true, false)) {
                val prefs = MemoryPrefs(initial, refuseBeforeMemory = beforeMemory, onCommit = { false })
                assertEquals("initial $initial, refused before memory $beforeMemory",
                    "push prefs clear was not written", failure(purge(prefs)).reason)
                assertEquals(1, prefs.commits)
                assertEquals(0, prefs.applies)
                assertEquals("storage checked after a refused write", 0, prefs.storage.checks)
            }
        }
    }

    /** Memory reads clear after the refused write; that must not be read as settled, and is not read at all. */
    @Test fun A07b_aRefusedWriteFailsThoughMemoryIsClearAndIsNotReadBack() {
        var reads = 0
        val prefs = MemoryPrefs(
            mapOf("should_register" to true),
            at = { step -> if (step == "read" && ++reads == 2) throw IOException("read back after a refused write") },
            onCommit = { false }
        )
        assertEquals("push prefs clear was not written", failure(purge(prefs)).reason)
        assertEquals(emptyMap<String, Any?>(), prefs.values)
        assertEquals("reads of the file", 1, reads)
        assertEquals("storage checked after a refused write", 0, prefs.storage.checks)
    }

    @Test fun A08_valuesWrittenBackBeforeTheReadFailAndAreNamedInOrder() {
        var rearm = true
        val prefs = MemoryPrefs(mapOf("should_register" to false), onCommit = { values ->
            if (rearm) {
                values["should_register"] = true
                values["fcm_token"] = "t"
            }
            true
        })
        assertEquals("push prefs not verified empty: [fcm_token, should_register]", failure(purge(prefs)).reason)
        assertEquals("what is left, as written back", listOf("should_register", "fcm_token"), prefs.values.keys.toList())
        assertEquals("storage checked while keys are left", 0, prefs.storage.checks)
        rearm = false
        assertEquals("the next attempt settles it", TargetOutcome.Removed, purge(prefs))
    }

    @Test fun A09a_anotherTargetFailsAndTheFileIsNotOpened() {
        for (other in listOf(checkNotNull(PurgeManifest.byId("datastore:fxi_bank_preferences")), target.copy(note = "forged"))) {
            val prefs = MemoryPrefs(mapOf("should_register" to true))
            val opens = Opens(prefs)
            assertEquals("request does not name the push prefs target", failure(purge(prefs, request(target = other), opens)).reason)
            assertEquals("file opened for ${other.id}", 0, opens.calls)
            assertEquals(0, prefs.commits)
            assertEquals(0, prefs.storage.checks)
            assertEquals(mapOf<String, Any?>("should_register" to true), prefs.values)
        }
    }

    @Test fun A09b_aRequestOnTheCapabilityAxisFailsAndTheFileIsNotOpened() {
        val prefs = MemoryPrefs(mapOf("should_register" to true))
        val opens = Opens(prefs)
        val request = request(scope = PurgeScope.CAPABILITY, axes = setOf(PurgeScope.USER, PurgeScope.CAPABILITY))
        assertEquals("push prefs purge requires the user axis", failure(purge(prefs, request, opens)).reason)
        assertEquals("file opened on the capability axis", 0, opens.calls)
    }

    @Test fun A09c_aNamespaceThatOwesNoUserPurgeFailsAndTheFileIsNotOpened() {
        val prefs = MemoryPrefs(mapOf("should_register" to true))
        val opens = Opens(prefs)
        val request = request(scope = PurgeScope.USER, axes = setOf(PurgeScope.CAPABILITY))
        assertEquals("push prefs purge requires the user axis", failure(purge(prefs, request, opens)).reason)
        assertEquals("file opened for a namespace that owes no user purge", 0, opens.calls)
    }

    @Test fun A13_aUserRequestSettlesWithoutOwnerOrEpochAndWhenBothAxesAreOwed() {
        for (request in listOf(
            request(owner = null), request(epochs = false), request(owner = null, epochs = false),
            request(axes = setOf(PurgeScope.USER, PurgeScope.CAPABILITY))
        )) {
            val prefs = MemoryPrefs(mapOf("should_register" to true))
            assertEquals("${request.namespace.pending}", TargetOutcome.Removed, purge(prefs, request))
            assertEquals(emptyMap<String, Any?>(), prefs.values)
        }
    }

    /** The cause is the engine's to judge; a valid USER request settles the same whatever it is. */
    @Test fun A13b_theCauseDoesNotChangeTheOutcome() {
        // The last is the shape a damaged legacy row decodes to: no owner, no epoch, both axes, cause unknown.
        val requests = PurgeCause.entries.map { request(cause = it) } +
            request(axes = setOf(PurgeScope.USER, PurgeScope.CAPABILITY), owner = null, epochs = false, cause = PurgeCause.UNKNOWN)
        for (request in requests) {
            val label = "${request.cause} ${request.namespace.pending}"
            val prefs = MemoryPrefs(mapOf("should_register" to true))
            assertEquals(label, TargetOutcome.Removed, purge(prefs, request))
            assertEquals(label, TargetOutcome.NothingToRemove, purge(prefs, request))
        }
    }

    @Test fun A10a_aCallerCancelledFirstPropagatesAndTheFileIsNotOpened() {
        for (request in listOf(request(), request(target = checkNotNull(PurgeManifest.byId("datastore:fxi_bank_preferences"))))) {
            val prefs = MemoryPrefs(mapOf("should_register" to true))
            val opens = Opens(prefs)
            var thrown: Throwable? = null
            runBlocking {
                launch {
                    coroutineContext.job.cancel()
                    thrown = runCatching { PushPrefsPurgeAdapter(opens.open, prefs.storage.check, Dispatchers.IO).purge(request) }
                        .exceptionOrNull()
                }.join()
            }
            assertTrue("${request.target.id}: a cancelled caller must see its cancellation, got $thrown", thrown is CancellationException)
            assertEquals("file opened for a cancelled caller", 0, opens.calls)
        }
    }

    @Test fun A10b_aCallerCancelledDuringTheWritePropagatesWhateverTheWriteDid() {
        val after: List<() -> Boolean> = listOf(
            { true },
            { throw IOException("disk") },
            { throw CancellationException("internal") }
        )
        // The caller on its own thread, and on the adapter's dispatcher, where `withContext` does not dispatch.
        for (sameDispatcher in listOf(false, true)) for ((index, then) in after.withIndex()) {
            lateinit var caller: Job
            val prefs = MemoryPrefs(mapOf("should_register" to true), onCommit = {
                caller.cancel(CancellationException("caller-$index"))
                then()
            })
            var result: Result<TargetOutcome>? = null
            runBlocking {
                launch(if (sameDispatcher) Dispatchers.IO else coroutineContext) {
                    caller = coroutineContext.job
                    result = runCatching { PushPrefsPurgeAdapter({ prefs }, prefs.storage.check, Dispatchers.IO).purge(request()) }
                }.join()
            }
            val thrown = checkNotNull(result).exceptionOrNull()
            assertTrue("case $index (same dispatcher $sameDispatcher): caller cancellation must propagate, got $result",
                thrown is CancellationException && chainHas(thrown, CancellationException::class.java, "caller-$index"))
        }
    }

    @Test fun A10c_anInternalCancellationWhileTheCallerIsActiveFails() {
        val prefs = MemoryPrefs(onCommit = { throw CancellationException("internal") })
        val failed = failure(purge(prefs))
        assertTrue("internal cancellation must be the failure's cause, got ${failed.cause}",
            chainHas(failed.cause, CancellationException::class.java, "internal"))
    }

    /**
     * A cancellation that lands after the `withContext` child completed, before its value reaches the caller: the child
     * saw nothing, so only the adapter's own check after the return can propagate it.
     */
    @Test fun A10d_cancellationAfterTheWithContextChildCompletesPropagates() {
        val cancelled = CancellationException("caller-after-child-completion")
        lateinit var caller: Job
        val cancelOnRestore = object : ThreadContextElement<Unit> {
            override val key = object : CoroutineContext.Key<ThreadContextElement<Unit>> {}

            override fun updateThreadContext(context: CoroutineContext) = Unit

            override fun restoreThreadContext(context: CoroutineContext, oldState: Unit) {
                val child = context[Job]
                if (child !== caller && child?.isCompleted == true) caller.cancel(cancelled)
            }
        }
        var result: Result<TargetOutcome>? = null
        runBlocking {
            launch(Dispatchers.IO + cancelOnRestore) {
                caller = coroutineContext.job
                result = runCatching {
                    PushPrefsPurgeAdapter({ MemoryPrefs() }, { PushPrefsStored.Empty }, Dispatchers.IO).purge(request())
                }
            }.join()
        }
        val thrown = checkNotNull(result).exceptionOrNull()
        assertTrue(
            "caller cancellation at withContext return must propagate, got $result",
            thrown is CancellationException &&
                chainHas(thrown, CancellationException::class.java, "caller-after-child-completion")
        )
    }

    @Test fun A11_anythingThrownAtAnyStepFailsWithItsCause() {
        for (step in listOf("open", "read", "edit", "clear", "commit", "read-back", "stored")) {
            for (thrown in listOf(IOException("disk-$step"), AssertionError("assert-$step"))) {
                var reads = 0
                val prefs = MemoryPrefs(mapOf("should_register" to true), at = { name ->
                    val now = if (name != "read") name else if (++reads == 1) "read" else "read-back"
                    if (now == step) throw thrown
                })
                prefs.storage.onCheck = { if (step == "stored") throw thrown }
                val open: () -> SharedPreferences = { if (step == "open") throw thrown else prefs }
                val failed = failure(runBlocking { PushPrefsPurgeAdapter(open, prefs.storage.check, Dispatchers.IO).purge(request()) })
                assertEquals("$step ${thrown.javaClass.simpleName}", "push prefs clear failed", failed.reason)
                assertTrue("$step: the thrown object itself is in the cause chain, got ${failed.cause}",
                    generateSequence(failed.cause) { it.cause }.any { it === thrown })
            }
        }
    }

    /**
     * A refused write that cleared memory leaves the next commit nothing to change, so it answers true without
     * writing. Only storage itself can say whether the old value is still there.
     */
    @Test fun A14_afterAWriteThatOnlyClearedMemoryOnlyConfirmedStorageSettles() {
        var refuse = true
        val old = mapOf<String, Any?>("should_register" to true)
        val prefs = MemoryPrefs(old, onCommit = { !refuse })
        val adapter = PushPrefsPurgeAdapter({ prefs }, prefs.storage.check, Dispatchers.IO)
        assertEquals("push prefs clear was not written", failure(runBlocking { adapter.purge(request()) }).reason)
        assertEquals("the failed attempt commits once", 1, prefs.commits)
        assertEquals(emptyMap<String, Any?>(), prefs.values)
        assertEquals("storage keeps what the refused write did not replace", old, prefs.storage.values)
        refuse = false
        assertEquals("the retry is not settled while storage holds the old value",
            "push prefs clear not confirmed in storage: stored keys [should_register]",
            failure(runBlocking { adapter.purge(request()) }).reason)
        assertEquals("the retry calls commit again", 2, prefs.commits)
        prefs.storage.values.clear()
        assertEquals("settled once storage is confirmed empty", TargetOutcome.NothingToRemove, runBlocking { adapter.purge(request()) })
        assertEquals(3, prefs.commits)
    }

    /** A file that loaded as empty — unread, or not understood — over keys that are still stored. */
    @Test fun A15_aFileThatReadsEmptyOverStoredKeysIsNotSettled() {
        val prefs = MemoryPrefs(storage = Storage(mapOf("fcm_token" to "t", "should_register" to true)))
        assertEquals("push prefs clear not confirmed in storage: stored keys [fcm_token, should_register]", failure(purge(prefs)).reason)
        assertEquals(1, prefs.commits)
        assertEquals(mapOf<String, Any?>("fcm_token" to "t", "should_register" to true), prefs.storage.values)
    }

    @Test fun A16_storageThatCannotBeReadIsNotSettled() {
        for (initial in listOf(emptyMap(), mapOf<String, Any?>("should_register" to true))) {
            val prefs = MemoryPrefs(initial)
            prefs.storage.unreadable = "unreadable file"
            assertEquals("initial $initial", "push prefs clear not confirmed in storage: unreadable file", failure(purge(prefs)).reason)
        }
    }

    @Test fun A12_everyStepOnTheFileRunsOnceInOrderOnTheGivenDispatcher() {
        var given: Thread? = null
        val executor = Executors.newSingleThreadExecutor { Thread(it).also { thread -> given = thread } }
        try {
            val seen = Collections.synchronizedList(mutableListOf<String>())
            // By identity: coroutine debugging renames the thread while a coroutine runs on it.
            fun note(step: String) { seen += "$step@${if (Thread.currentThread() === given) "given" else "elsewhere"}" }
            val prefs = MemoryPrefs(mapOf("should_register" to true), at = ::note)
            prefs.storage.onCheck = { note("stored") }
            val outcome = runBlocking {
                PushPrefsPurgeAdapter({ note("open"); prefs }, prefs.storage.check, executor.asCoroutineDispatcher()).purge(request())
            }
            assertEquals(TargetOutcome.Removed, outcome)
            assertEquals(
                "every step on the given dispatcher, in order",
                listOf("open", "read", "edit", "clear", "commit", "read", "stored").map { "$it@given" },
                seen.toList()
            )
        } finally {
            executor.shutdownNow()
        }
    }

    @Test fun b6PushStoredCopiesAndScope() = runBlocking {
        val known = """<map><boolean name="should_register" value="true" /></map>"""
        val empty = "<map />"
        val unknown = """<map><string name="foreign">preserve</string></map>"""
        val file = File(folder.root, "prefs.xml")
        val backup = File(folder.root, "prefs.xml.bak")
        var completed = 0
        suspend fun attempt(prefs: MemoryPrefs): TargetOutcome {
            val adapter = PushPrefsPurgeAdapter(
                { prefs }, { readPushPrefsStored(file) }, Dispatchers.IO,
                verifyScope = { readPushPrefsFiles(file) }
            )
            return adapter.purge(request()).also {
                if (it == TargetOutcome.NothingToRemove || it == TargetOutcome.Removed) completed++
            }
        }

        file.writeText(known)
        backup.writeText(known)
        val positive = MemoryPrefs(mapOf("should_register" to true), onCommit = {
            file.writeText(empty)
            check(backup.delete())
            true
        })
        assertEquals("B6_PUSH_STORED positive", TargetOutcome.Removed, attempt(positive))
        assertEquals("B6_PUSH_STORED positive completion", 1, completed)
        assertEquals("B6_PUSH_STORED positive commit", 1, positive.commits)

        for (case in listOf("residual recovery", "read failure", "corruption", "unclassified")) {
            file.writeText(if (case == "unclassified") unknown else known)
            val prefs = MemoryPrefs(mapOf("should_register" to true), onCommit = {
                file.writeText(if (case == "corruption") "<map>" else empty)
                when (case) {
                    "residual recovery" -> backup.writeText(known)
                    "read failure" -> check(backup.mkdir())
                }
                true
            })
            try {
                attempt(prefs)
                assertEquals("B6_PUSH_STORED $case completion", 1, completed)
                if (case == "unclassified") {
                    assertEquals("B6_PUSH_STORED $case commit", 0, prefs.commits)
                    assertEquals("B6_PUSH_STORED $case disk", unknown, file.readText())
                } else assertEquals("B6_PUSH_STORED $case commit", 1, prefs.commits)
            } finally {
                if (backup.exists()) check(backup.delete())
            }
        }
    }

    /** P3i-6c D9a: the deletion terminal reads both copies only while the writer is closed. */
    @Test fun d9aTerminalReadsThePrefsOnlyWhileTheWriterIsClosed() = runBlocking {
        val file = File(folder.root, "terminal.xml")
        file.writeText("""<map><boolean name="should_register" value="true" /></map>""")
        val prefs = MemoryPrefs(mapOf("should_register" to true), onCommit = {
            file.writeText("<map />")
            true
        })
        val storage = PushPrefsStorage({ prefs }, file)
        assertEquals("D9A_TERMINAL_READ open writer", null, storage.readClosedForTerminal())
        assertEquals("D9A_TERMINAL_READ purge", TargetOutcome.Removed, storage.purge(request()))
        assertEquals("D9A_TERMINAL_READ closed writer", emptyMap<String, Any>(), storage.readClosedForTerminal())
        storage.reopen()
        assertEquals("D9A_TERMINAL_READ reopened writer", null, storage.readClosedForTerminal())
    }

    @Test fun b6PushDeviceWriterDrainsAndOldCallbackStaysClosed() = runBlocking {
        val file = File(folder.root, "writer.xml")
        val flag = """<map><boolean name="should_register" value="true" /></map>"""
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val prefs = MemoryPrefs(mapOf("should_register" to true), onCommit = {
            file.writeText("<map />")
            true
        })
        val storage = PushPrefsStorage({ prefs }, file)
        val old = checkNotNull(storage.capture())
        var writes = 0
        val first = async {
            storage.write(old) {
                entered.complete(Unit)
                runBlocking { release.await() }
                file.writeText(flag)
                writes++
            }
        }
        entered.await()
        val purge = async(start = CoroutineStart.UNDISPATCHED) { storage.purge(request()) }
        try {
            assertTrue("B6_PUSH_STORED device writer drain pending", !purge.isCompleted && storage.capture() == null)
            release.complete(Unit)
            first.await()
            assertEquals("B6_PUSH_STORED device writer positive", 1, writes)
            assertEquals("B6_PUSH_STORED device purge", TargetOutcome.Removed, purge.await())

            storage.reopen()
            val fresh = checkNotNull(storage.capture())
            storage.write(fresh) {
                file.writeText(flag)
                writes++
            }
            assertEquals("B6_PUSH_STORED fresh device writer positive", 2, writes)
            storage.write(old) {
                file.writeText("<map />")
                writes++
            }
            assertEquals("B6_PUSH_STORED old device callback count", 2, writes)
            assertEquals("B6_PUSH_STORED fresh device value", flag, file.readText())
        } finally {
            release.complete(Unit)
        }
    }

    private val main = DormantAdapterSourceChecks.MAIN
    private val sources get() = DormantAdapterSourceChecks.sources
    private val manager = main + "service/PushNotificationManager.kt"
    private val storage = main + "service/PushPrefsStorage.kt"
    private val adapter = main + "service/PushPrefsPurgeAdapter.kt"
    private val manifest = main + "data/entitlements/purge/PurgeManifest.kt"
    private val settlementOwner = main + "data/entitlements/DeletionSettlementOwner.kt"

    private val alertViewModel = main + "ui/viewmodel/AlertViewModel.kt"
    private val journey = "e5dJourney/java/com/jay/fxi/e5djourney/"

    /** The file's name, its keys and its writers' entry points, in code or strings, wherever production has them. */
    private val names = mapOf(
        // Pin the count of each named opener, including calls that compute the file name. P3i-6c B6_FIVE N2 (Sol plan r1 §2):
        // the deletion journey opens its own s106 file and, to inject a key the purge refuses, this file through Android's commit.
        "getSharedPreferences" to mapOf(
            storage to 1, alertViewModel to 1, main + "ui/alert/NotificationPermissionAction.kt" to 1,
            main + "di/InstallSeedModule.kt" to 1, journey + "E5dJourneyControl.kt" to 3, journey + "E5dJourneyDeletion.kt" to 2
        ),
        "\"push_prefs\"" to mapOf(storage to 1),
        "\"prefs:push_prefs\"" to mapOf(manifest to 1, adapter to 1, settlementOwner to 2),
        "push_prefs" to mapOf(storage to 1, manifest to 1, adapter to 1, settlementOwner to 2),
        "fcm_token" to mapOf(storage to 1),
        "should_register" to mapOf(storage to 1, manifest to 1),
        // Declared and removed: the legacy token has no production writer. S10-9 P-13: the deletion journey writes it once with
        // apply(), as the previous build did, and dies right after. S10-9 L3 scene 14: it also commits it once, before a deletion
        // whose PID dies right after the purge's own clear of that key is committed.
        "PUSH_PREFS_TOKEN" to mapOf(manager to 1, storage to 2, journey + "E5dJourneyDeletion.kt" to 2),
        // Declared, read once, written by the setter and by the clearing.
        "PUSH_PREFS_INTENT" to mapOf(manager to 3, storage to 2),
        // Who may raise the flag or clear the file: a new caller changes what the purge has to be ordered against.
        "shouldRegisterForPush" to mapOf(manager to 5),
        "setPushRegistrationIntent" to mapOf(manager to 2, alertViewModel to 4),
        // `/ordered` activation: settings no longer clear it; the deletion terminal's purge does (DeletionTerminalWiringLockTest).
        "clearLocalRegistrationState" to mapOf(manager to 2, manifest to 1)
    )

    private fun count(text: String, pattern: String): Int = Regex(pattern).findAll(text).count()

    /** The file opener, facade and writes must each match their reviewed form exactly once. */
    private fun holdViolations(code: Map<String, String>): List<String> {
        val violations = mutableListOf<String>()
        val text = code.getValue(manager)
        val storageText = code.getValue(storage)
        fun squash(value: String) = value.replace(Regex("""\s+"""), "")
        fun exact(source: String, form: String) = squash(source).split(squash(form)).size == 2
        if (count(text, """\bprefs\b""") != 5) violations += "the manager names its file other than through its getter and three uses"
        if (!exact(text, """private val storage = PushPrefsStorage(context)
    private val prefs get() = storage.prefs

    val shouldRegisterForPush: Boolean""")) {
            violations += "the manager does more with the opened file than hold it"
        }
        if (!exact(storageText, """constructor(context: Context) : this(
        { context.applicationContext.getSharedPreferences(PUSH_PREFS_NAME, Context.MODE_PRIVATE) },
        File(context.applicationContext.dataDir, "shared_prefs/${'$'}PUSH_PREFS_NAME.xml")
    )

    val prefs by lazy(open)
    private val writes = Mutex()""") || count(storageText, """\bgetSharedPreferences\b""") != 1) {
            violations += "storage opens or holds the file differently"
        }
        if (!exact(text, """get() = ReleaseAdmission.isOpen && storage.capture() != null && prefs.getBoolean(PUSH_PREFS_INTENT, false)
            internal fun capturePushWriter(): Long? = storage.capture()""")) {
            violations += "the manager reads its file other than for the flag, absent meaning lowered"
        }
        if (!exact(text, """internal suspend fun setPushRegistrationIntent(writer: Long?, owner: AuthIdentityFence?, value: Boolean) {
        if (!ReleaseAdmission.isOpen) return
        storage.write(writer) {
            if (captureOwnerOrNull() == owner) prefs.edit().putBoolean(PUSH_PREFS_INTENT, value).commit()
        }
    }""")) violations += "the setter writes other than the flag within the captured lifetime"
        if (!exact(text, """internal suspend fun clearLocalRegistrationState(writer: Long?, owner: AuthIdentityFence) {
        storage.write(writer) {
            val live = captureOwnerOrNull()
            if (live == null || live == owner) {
                prefs.edit().remove(PUSH_PREFS_TOKEN).putBoolean(PUSH_PREFS_INTENT, false).commit()
            }
        }
    }""")) violations += "the clearing writes other than removing the token and lowering the flag within the captured lifetime"
        val keys = Regex("""\b(?:KEY_|PUSH_PREFS_)\w+""").findAll(text).map { it.value }.toSet()
        if (keys != setOf("PUSH_PREFS_TOKEN", "PUSH_PREFS_INTENT")) violations += "the file has keys other than the two a whole-file clear was judged for: ${keys.sorted()}"
        if (count(code.getValue(adapter), """\bgetSharedPreferences\b""") != 0) violations += "the adapter opens a file itself"
        return violations
    }

    private fun namesRefuse(label: String, edit: (Map<String, String>) -> Map<String, String>) =
        DormantAdapterSourceChecks.refuses(names, label, edit)

    private fun holdRefuses(expected: String, edit: (Map<String, String>) -> Map<String, String>) {
        val found = holdViolations(DormantAdapterSourceChecks.code(edit(sources)))
        assertTrue("expected a violation starting '$expected', got $found", found.any { it.startsWith(expected) })
    }

    @Test fun W01_theFileHasOnlyTheWritersAndKeysTheClearingWasJudgedFor() {
        listOf("PUSH_PREFS_TOKEN", "PUSH_PREFS_INTENT", "shouldRegisterForPush", "setPushRegistrationIntent", "clearLocalRegistrationState")
            .forEach { DormantAdapterSourceChecks.probe("com.jay.fxi.service", it) }
        val code = DormantAdapterSourceChecks.code(sources)
        assertEquals(emptyList<String>(), holdViolations(code))
        SealSourceTripwire.verify(code, names)

        val commented = sources + (manager to sources.getValue(manager) +
            "\n// \"push_prefs\" fcm_token PUSH_PREFS_TOKEN prefs.edit() PUSH_PREFS_THIRD shouldRegisterForPush clearLocalRegistrationState")
        SealSourceTripwire.verify(DormantAdapterSourceChecks.code(commented), names)
        assertEquals("a comment is not a use", emptyList<String>(), holdViolations(DormantAdapterSourceChecks.code(commented)))

        val added = main + "service/Added.kt"
        fun appended(path: String, text: String): (Map<String, String>) -> Map<String, String> = { it + (path to it.getValue(path) + "\n" + text) }
        fun replaced(path: String, old: String, new: String): (Map<String, String>) -> Map<String, String> = {
            val text = it.getValue(path)
            check(text.split(old).size == 2) { "expected exactly one '$old' in $path" }
            it + (path to text.replace(old, new))
        }
        namesRefuse("another opener of the file") { it + (added to "fun o(c: Context) = c.getSharedPreferences(\"push_prefs\", 0)") }
        namesRefuse("an opener under a name put together elsewhere") {
            it + (added to "private val PREFS_PUSH = \"push_\" + \"prefs\"\nfun o(c: Context) = c.getSharedPreferences(PREFS_PUSH, 0).edit { clear() }")
        }
        namesRefuse("the token key spelled out elsewhere") { it + (added to "const val K = \"fcm_token\"") }
        namesRefuse("a comment mention swapped for a use") {
            replaced(manager, "`fcm_token`", "the token")(it).let { edited -> edited + (manager to edited.getValue(manager) + "\nval again = \"fcm_token\"") }
        }
        namesRefuse("another caller raising the flag") { it + (added to "suspend fun arm(m: PushNotificationManager) = m.setPushRegistrationIntent(null, null, true)") }
        namesRefuse("another caller of the clearing") { it + (added to "suspend fun c(m: PushNotificationManager, owner: AuthIdentityFence) = m.clearLocalRegistrationState(null, owner)") }
        holdRefuses("the manager names its file", appended(manager, "val again = prefs"))
        holdRefuses("storage opens or holds the file differently", replaced(storage,
            "getSharedPreferences(PUSH_PREFS_NAME, Context.MODE_PRIVATE)",
            "getSharedPreferences(PUSH_PREFS_NAME, Context.MODE_PRIVATE).also { it.edit().putBoolean(\"other\", true).commit() }"))
        holdRefuses("the manager names its file", appended(manager, "fun r() = prefs.getBoolean(PUSH_PREFS_INTENT, true)"))
        holdRefuses("the manager reads its file",
            replaced(manager, "prefs.getBoolean(PUSH_PREFS_INTENT, false)", "prefs.getBoolean(PUSH_PREFS_INTENT, true)"))
        holdRefuses("the setter writes other than the flag", replaced(manager, ".putBoolean(PUSH_PREFS_INTENT, value)",
            ".putBoolean(PUSH_PREFS_INTENT, value).putString(\"other\", \"v\")"))
        holdRefuses("the clearing writes other than", replaced(manager, ".remove(PUSH_PREFS_TOKEN)", ".putString(PUSH_PREFS_TOKEN, \"t\")"))
        holdRefuses("the file has keys other than", appended(manager, "private const val PUSH_PREFS_THIRD = \"third\""))
        holdRefuses("the adapter opens a file itself", appended(adapter, "fun o(c: android.content.Context) = c.getSharedPreferences(TARGET_ID, 0)"))
    }

    @Test fun W02_theAdapterIsDormant() {
        DormantAdapterSourceChecks.probe("com.jay.fxi.service", "PushPrefsPurgeAdapter")
        val table = mapOf("PushPrefsPurgeAdapter" to mapOf(adapter to 1, main + "service/PushPrefsStorage.kt" to 2))
        SealSourceTripwire.verify(DormantAdapterSourceChecks.code(sources), table)
        val added = main + "di/Added.kt"
        DormantAdapterSourceChecks.refuses(table, "alias import") { it + (added to "import com.jay.fxi.service.PushPrefsPurgeAdapter as A") }
        DormantAdapterSourceChecks.refuses(table, "constructor reference") { it + (added to "val f = ::PushPrefsPurgeAdapter") }
        DormantAdapterSourceChecks.assertProductionPurgersAreThePlaceholder(
            user = request().namespace,
            capability = request(scope = PurgeScope.CAPABILITY, axes = setOf(PurgeScope.CAPABILITY)).namespace
        )
        DormantAdapterSourceChecks.assertNotWired(sources.getValue(adapter))
        DormantAdapterSourceChecks.assertNoReflectiveLookup()
    }
}
