package com.jay.fxi.data.local

import com.jay.fxi.data.entitlements.PurgeScope
import com.jay.fxi.data.entitlements.control.SealSourceTripwire
import com.jay.fxi.data.entitlements.purge.DormantAdapterSourceChecks
import com.jay.fxi.PostS6ApprovedDelta
import com.jay.fxi.data.entitlements.purge.PurgeAdapterContract
import com.jay.fxi.data.entitlements.purge.PurgeCause
import com.jay.fxi.data.entitlements.purge.PurgeManifest
import com.jay.fxi.data.entitlements.purge.PurgeRequest
import com.jay.fxi.data.entitlements.purge.PurgeTarget
import com.jay.fxi.data.entitlements.purge.TargetOutcome
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ThreadContextElement
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import kotlin.coroutines.CoroutineContext
import java.nio.file.Files

/**
 * P3-i step 4: the retired v1 bank order settles as removed or verified absent, never as done while a
 * copy is still readable or the directory could not be seen. The source checks detect a change to the
 * reviewed retired writer and to the named direct references to it and to the adapter.
 */
class RetiredStoresSettlementContractTest {

    @get:Rule val folder = TemporaryFolder()

    private val base = "fxi_bank_preferences.preferences_pb"
    private val target: PurgeTarget = checkNotNull(PurgeManifest.byId(RetiredStoresPurgeAdapter.TARGET_ID))

    /** A fresh `datastore` directory, created unless [create] is false. */
    private fun dir(create: Boolean = true) = File(folder.newFolder(), "datastore").also { if (create) check(it.mkdir()) }
    private fun write(dir: File, name: String) = File(dir, name).also { it.writeText("x") }

    private fun request(
        scope: PurgeScope = PurgeScope.USER,
        axes: Set<PurgeScope> = setOf(PurgeScope.USER),
        owner: String? = "uid-a",
        epochs: Boolean = true,
        target: PurgeTarget = this.target,
        cause: PurgeCause = PurgeCause.SIGN_OUT
    ): PurgeRequest = PurgeAdapterContract.request(target, scope, axes, owner, epochs, cause)

    /** Counts sweeps and lets a test replace one call's answer; a `null` answer runs the real sweep. */
    private class Sweeps(private val replace: (call: Int, dir: File) -> RetiredStoreSweep? = { _, _ -> null }) {
        var calls = 0
        val sweep: (File) -> RetiredStoreSweep = { dir ->
            calls += 1
            replace(calls, dir) ?: RetiredStores.purge(dir)
        }
    }

    private fun purge(dir: File, sweeps: Sweeps? = null, request: PurgeRequest = request()): TargetOutcome =
        runBlocking { RetiredStoresPurgeAdapter(dir, Dispatchers.IO, sweeps?.sweep).purge(request) }

    private fun failure(outcome: TargetOutcome) = PurgeAdapterContract.failure(outcome)
    private fun chainHas(failure: Throwable?, type: Class<out Throwable>, message: String) =
        PurgeAdapterContract.chainHas(failure, type, message)

    @Test fun R01_theStoreAndItsSiblingsGoAndSettleAsRemoved() {
        val dir = dir()
        val files = listOf(base, "$base.tmp", "$base.lock").map { write(dir, it) }
        val kept = listOf("fxi_bank_preferences_v2.preferences_pb", "${base}2", "fxi_user_intent.preferences_pb").map { write(dir, it) }
        assertEquals(TargetOutcome.Removed, purge(dir))
        files.forEach { assertFalse(it.name, it.exists()) }
        kept.forEach { assertTrue(it.name, it.exists()) }
    }

    @Test fun R02_nothingThereSettlesAsNothingToRemove() {
        assertEquals(TargetOutcome.NothingToRemove, purge(dir(create = false)))
        assertEquals(TargetOutcome.NothingToRemove, purge(dir()))
        val withOthers = dir()
        val other = write(withOthers, "fxi_user_intent.preferences_pb")
        assertEquals(TargetOutcome.NothingToRemove, purge(withOthers))
        assertTrue(other.exists())
    }

    @Test fun R03_aRealRefusalFailsAndNamesTheFile() {
        val dir = dir()
        val stubborn = File(dir, base).also { check(it.mkdir()) }
        write(stubborn, "inside")
        val failed = failure(purge(dir))
        assertTrue(failed.reason, base in failed.reason)
        assertTrue(stubborn.exists())
    }

    @Test fun R04a_aPathThatWillNotListFails() {
        val notADirectory = File(folder.newFolder(), "datastore").also { it.writeText("x") }
        val failed = failure(purge(notADirectory))
        assertTrue(failed.reason, notADirectory.path in failed.reason)
    }

    @Test fun R04b_absenceTheParentCannotConfirmFails() {
        val parentIsAFile = File(folder.newFolder(), "files").also { it.writeText("x") }
        failure(purge(File(parentIsAFile, "datastore")))
    }

    /** A dangling `datastore` link is something at the path, not an absence, and is left alone. */
    @Test fun R04f_aDanglingLinkIsNotAbsent() {
        val parent = folder.newFolder()
        val link = File(parent, "datastore")
        Files.createSymbolicLink(link.toPath(), parent.toPath().resolve("missing"))
        failure(purge(link))
        assertTrue(Files.isSymbolicLink(link.toPath()))
    }

    /** "No such file" for the path is absence even when it is the parent that is missing: nothing can be under it. */
    @Test fun R04g_aMissingParentIsAbsence() {
        val missingParent = File(folder.newFolder(), "files")
        assertEquals(TargetOutcome.NothingToRemove, purge(File(missingParent, "datastore")))
    }

    /** On a case-insensitive host another spelling reaches the same file, which is there and does not list. */
    @Test fun R04d_aPathThatExistsUnderAnotherSpellingIsNotAbsent() {
        val parent = folder.newFolder()
        File(parent, "DataStore").writeText("x")
        val alias = File(parent, "datastore")
        val outcome = purge(alias)
        if (alias.exists()) failure(outcome) else assertEquals(TargetOutcome.NothingToRemove, outcome)
    }

    @Test fun R04c_aFirstListingFailureKeepsTheObligation() {
        val dir = dir()
        val positive = Sweeps()
        assertEquals("B6_PARENT_STABLE positive enumeration", TargetOutcome.NothingToRemove, purge(dir, positive))
        assertEquals("B6_PARENT_STABLE positive sweep", 1, positive.calls)
        val sweeps = Sweeps { _, d -> RetiredStoreSweep(unreadableDir = d.path) }
        failure(purge(dir, sweeps))
        assertEquals("B6_PARENT_STABLE unreadable sweep", 1, sweeps.calls)
    }

    @Test fun R05_aRefusalForAFileAnotherSweepRemovedIsVerifiedAbsent() {
        val spurious = Sweeps { _, _ -> RetiredStoreSweep(failed = listOf(base)) }
        assertEquals(TargetOutcome.NothingToRemove, purge(dir(), spurious))
        assertEquals(1, spurious.calls)
        val dir = dir()
        write(dir, "$base.tmp")
        val partial = Sweeps { _, d -> RetiredStores.purge(d).copy(failed = listOf(base)) }
        assertEquals(TargetOutcome.Removed, purge(dir, partial))
        assertEquals(1, partial.calls)
    }

    @Test fun R06a_aCallerCancelledFirstPropagatesAndTouchesNothing() {
        for (request in listOf(request(), request(target = checkNotNull(PurgeManifest.byId("prefs:push_prefs"))))) {
            val dir = dir()
            val kept = write(dir, base)
            val sweeps = Sweeps()
            var thrown: Throwable? = null
            runBlocking {
                launch {
                    coroutineContext.job.cancel()
                    thrown = runCatching { RetiredStoresPurgeAdapter(dir, Dispatchers.IO, sweeps.sweep).purge(request) }
                        .exceptionOrNull()
                }.join()
            }
            assertTrue("${request.target.id}: $thrown", thrown is CancellationException)
            assertEquals(0, sweeps.calls)
            assertTrue(kept.exists())
        }
    }

    @Test fun R06b_aCallerCancelledDuringTheSweepPropagatesWhateverTheSweepDid() {
        val after: List<() -> RetiredStoreSweep?> = listOf(
            { RetiredStoreSweep() },
            { throw IOException("disk") },
            { throw CancellationException("internal") }
        )
        // The caller on its own thread, and on the adapter's dispatcher, where `withContext` does not dispatch.
        for (sameDispatcher in listOf(false, true)) for ((index, then) in after.withIndex()) {
            val dir = dir()
            write(dir, base)
            lateinit var caller: Job
            val sweeps = Sweeps { _, _ -> caller.cancel(CancellationException("caller-$index")); then() }
            var result: Result<TargetOutcome>? = null
            runBlocking {
                launch(if (sameDispatcher) Dispatchers.IO else coroutineContext) {
                    caller = coroutineContext.job
                    result = runCatching { RetiredStoresPurgeAdapter(dir, Dispatchers.IO, sweeps.sweep).purge(request()) }
                }.join()
            }
            val thrown = checkNotNull(result).exceptionOrNull()
            assertTrue("case $index (same dispatcher $sameDispatcher): caller cancellation must propagate, got $result",
                thrown is CancellationException && chainHas(thrown, CancellationException::class.java, "caller-$index"))
        }
    }

    /**
     * A cancellation that lands after the `withContext` child completed, before its value reaches the caller: the child
     * saw nothing, so only the adapter's own check after the return can propagate it.
     */
    @Test fun R06d_cancellationAfterTheWithContextChildCompletesPropagates() {
        val dir = dir()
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
                result = runCatching { RetiredStoresPurgeAdapter(dir, Dispatchers.IO).purge(request()) }
            }.join()
        }
        val thrown = checkNotNull(result).exceptionOrNull()
        assertTrue(
            "caller cancellation at withContext return must propagate, got $result",
            thrown is CancellationException &&
                chainHas(thrown, CancellationException::class.java, "caller-after-child-completion")
        )
    }

    @Test fun R06c_anInternalCancellationWhileTheCallerIsActiveFails() {
        val sweeps = Sweeps { _, _ -> throw CancellationException("internal") }
        val failed = failure(purge(dir(), sweeps))
        assertTrue("${failed.cause}", chainHas(failed.cause, CancellationException::class.java, "internal"))
    }

    @Test fun R07_anExceptionFailsWithItsCause() {
        val sweeps = Sweeps { _, _ -> throw IOException("disk") }
        val failed = failure(purge(dir(), sweeps))
        assertEquals("retired bank order sweep failed", failed.reason)
        assertTrue("${failed.cause}", chainHas(failed.cause, IOException::class.java, "disk"))
    }

    @Test fun R08a_anotherTargetFailsAndDeletesNothing() {
        for (other in listOf(checkNotNull(PurgeManifest.byId("prefs:push_prefs")), target.copy(note = "forged"))) {
            val dir = dir()
            val kept = write(dir, base)
            val sweeps = Sweeps()
            failure(purge(dir, sweeps, request(target = other)))
            assertEquals(0, sweeps.calls)
            assertTrue(kept.exists())
        }
    }

    @Test fun R08b_theWrongAxisFailsAndDeletesNothing() {
        for (request in listOf(
            request(scope = PurgeScope.CAPABILITY, axes = setOf(PurgeScope.USER, PurgeScope.CAPABILITY)),
            request(scope = PurgeScope.USER, axes = setOf(PurgeScope.CAPABILITY))
        )) {
            val dir = dir()
            val kept = write(dir, base)
            val sweeps = Sweeps()
            failure(purge(dir, sweeps, request))
            assertEquals(0, sweeps.calls)
            assertTrue(kept.exists())
        }
    }

    @Test fun R08c_aUserRequestSettlesWithoutOwnerOrEpochWhateverElseIsOwedAndWhateverTheCause() {
        val requests = listOf(
            request(owner = null), request(epochs = false), request(owner = null, epochs = false),
            request(axes = setOf(PurgeScope.USER, PurgeScope.CAPABILITY)),
            // The shape a damaged legacy row decodes to: no owner, no epoch, both axes, cause unknown.
            request(axes = setOf(PurgeScope.USER, PurgeScope.CAPABILITY), owner = null, epochs = false, cause = PurgeCause.UNKNOWN)
        ) + PurgeCause.entries.map { request(cause = it) }
        for (request in requests) {
            val dir = dir()
            val gone = write(dir, base)
            assertEquals("${request.cause} ${request.namespace.pending}", TargetOutcome.Removed, purge(dir, request = request))
            assertFalse(gone.exists())
        }
    }

    @Test fun R09_aFileThatComesBackIsNotVerifiedAbsent() {
        for (name in listOf("$base.tmp", "$base.lock")) {
            val dir = dir()
            write(dir, base)
            val again = Sweeps { _, d -> RetiredStores.purge(d).also { write(d, name) } }
            val failed = failure(purge(dir, again))
            assertTrue(failed.reason, name in failed.reason)
            assertTrue(name, File(dir, name).exists())
            assertEquals(TargetOutcome.Removed, purge(dir))
        }
    }

    /** The adapter answers for one target; another retired store would make its sweep answer for that too. */
    @Test fun R10_theSweepCoversExactlyThisTarget() {
        assertEquals(listOf(RetiredStoresPurgeAdapter.TARGET_ID.substringAfter(':')), RetiredStores.NAMES)
    }

    @Test fun R11_aRelativeOrEmptyPathIsRefusedAtConstruction() {
        for (path in listOf("datastore", "")) {
            val thrown = runCatching { RetiredStoresPurgeAdapter(File(path), Dispatchers.IO) }.exceptionOrNull()
            assertTrue("'$path': $thrown", thrown is IllegalArgumentException)
        }
    }

    @Test fun b6RetiredParentCannotBeReinterpreted() {
        val original = dir()
        val replacement = dir()
        val link = File(folder.newFolder(), "datastore").toPath()
        Files.createSymbolicLink(link, original.toPath())
        write(original, base)
        assertEquals("B6_PARENT_STABLE positive linked sweep", TargetOutcome.Removed, purge(link.toFile()))
        assertFalse("B6_PARENT_STABLE positive linked deletion", File(original, base).exists())

        write(original, base)
        val untouched = write(replacement, base)
        val changed = Sweeps { _, pinned ->
            Files.delete(link)
            Files.createSymbolicLink(link, replacement.toPath())
            RetiredStores.purge(pinned)
        }
        val outcome = purge(link.toFile(), changed)
        assertTrue("B6_PARENT_STABLE replacement preserved", untouched.exists())
        assertTrue("B6_PARENT_STABLE replacement refused", outcome is TargetOutcome.Failed)
        assertEquals("B6_PARENT_STABLE selected parent enumerated once", 1, changed.calls)
    }

    @Test fun b6RetiredParentIdentityIncludesTheFileKey() {
        val original = dir()
        val moved = File(original.parentFile, "moved").toPath()
        write(original, base)
        val changed = Sweeps { _, selected ->
            RetiredStores.purge(selected).also {
                Files.move(original.toPath(), moved)
                Files.createDirectory(original.toPath())
            }
        }
        val outcome = purge(original, changed)
        assertTrue("B6_PARENT_STABLE same path with a different file key refused", outcome is TargetOutcome.Failed)
    }

    @Test fun b6RetiredParentChecksBracketTheSweepAndEnumeration() {
        val source = sources.getValue(main + "data/local/RetiredStores.kt")
        val expected = """
            val key = checkNotNull(before.fileKey()) { "cannot identify ${'$'}{directory.path}" }
            requireSameParent(original, key)
            val swept = testSweep?.invoke(original.toFile()) ?: RetiredStores.purge(original.toFile())
            check(swept.unreadableDir == null) { "cannot list ${'$'}{directory.path}" }
            requireSameParent(original, key)
            val left = Files.newDirectoryStream(original).use { entries ->
                entries.map { it.fileName.toString() }.filter(RetiredStores::isRetiredStoreFile).sorted()
            }
            requireSameParent(original, key)
            return Inspection(swept, left)
        """.trimIndent().prependIndent("        ")
        assertEquals("B6_PARENT_STABLE identity checks bracket sweep and enumeration", 1,
            source.split(expected).size - 1)
    }

    private val main = DormantAdapterSourceChecks.MAIN
    private val sources get() = DormantAdapterSourceChecks.sources
    private fun probe(symbol: String) = DormantAdapterSourceChecks.probe("com.jay.fxi.data.local", symbol)
    private fun code(input: Map<String, String>) = DormantAdapterSourceChecks.code(input)
    private fun refuses(table: Map<String, Map<String, Int>>, label: String, edit: (Map<String, String>) -> Map<String, String>) =
        DormantAdapterSourceChecks.refuses(table, label, edit)

    @Test fun W01_theRetiredWriterIsTheReviewedOneAndItsNamedReferencesAreCounted() {
        val manager = main + "data/local/BankPreferenceManager.kt"
        val viewModel = main + "ui/viewmodel/BankPreferenceViewModel.kt"
        val sheet = main + "ui/components/BankCustomizeSheet.kt"
        val retired = main + "data/local/RetiredStores.kt"
        val adapter = main + "data/local/RetiredStoresPurgeAdapter.kt"
        val manifest = main + "data/entitlements/purge/PurgeManifest.kt"
        val settlementOwner = main + "data/entitlements/DeletionSettlementOwner.kt"
        listOf("BankPreferenceManager", "BankPreferenceViewModel", "bankPreferenceDataStore", "RetiredStores").forEach(::probe)
        val table = mapOf(
            // The only instance is injected into a view model no screen asks for.
            "BankPreferenceManager" to mapOf(manager to 1, viewModel to 2, sheet to 2),
            "BankPreferenceViewModel" to mapOf(viewModel to 1),
            "bankPreferenceDataStore" to mapOf(manager to 3),
            // The store's name as a token, in code, strings or paths (`fxi_bank_preferences_v2` is another store).
            "fxi_bank_preferences" to mapOf(manager to 1, retired to 1, manifest to 1, adapter to 1, settlementOwner to 1),
            // Its name list, which a new store could otherwise be opened with.
            "RetiredStores" to mapOf(retired to 3, manifest to 1)
        )
        SealSourceTripwire.verify(code(sources), table)
        // The counts cannot see a writer made callable from elsewhere; the reviewed bytes of the retired writer can.
        val reviewedManager = "4c2a9243eb852aea88fb8912b3262ebee00dc88d91880396a7b94efb332b7328"
        fun bytesOf(text: String) = PostS6ApprovedDelta.sha(text.toByteArray(Charsets.UTF_8))
        assertEquals("the retired writer is the reviewed one", reviewedManager, bytesOf(sources.getValue(manager)))
        val opened = sources.getValue(manager).let { text ->
            check(text.split("    private fun save(").size == 2)
            text.replace("    private fun save(", "    fun save(")
        }
        SealSourceTripwire.verify(code(sources + (manager to opened)), table)
        assertFalse("a writer opened to other callers keeps every count and is not the reviewed one", bytesOf(opened) == reviewedManager)
        val sheetLines = sources.getValue(sheet).lines().map { it.trim() }
        assertEquals(1, sheetLines.count { it == "import com.jay.fxi.data.local.BankPreferenceManager" })
        assertEquals(1, sheetLines.count { it == "draftItems = BankPreferenceManager.defaultOrder" })

        val added = main + "data/local/Added.kt"
        refuses(table, "alias in a new file") {
            it + (added to "import com.jay.fxi.data.local.BankPreferenceManager as Prefs\nclass Added(p: Prefs)")
        }
        refuses(table, "another use in an allowed file") {
            it + (sheet to it.getValue(sheet) + "\nval m = BankPreferenceManager(context, json)")
        }
        refuses(table, "a new store opened with the name list") {
            it + (added to "private val Context.again by preferencesDataStore(name = RetiredStores.NAMES.single())")
        }
        refuses(table, "a direct file write") {
            it + (retired to it.getValue(retired) + "\nfun w(d: File) = File(d, \"fxi_bank_preferences.preferences_pb\").writeText(\"\")")
        }
        refuses(table, "a comment mention swapped for a use") {
            val text = it.getValue(retired)
            check(text.split("`BankPreferenceManager`").size == 2)
            it + (retired to text.replace("`BankPreferenceManager`", "the manager") + "\nval m = BankPreferenceManager(context, json)")
        }
    }

    @Test fun W02_theAdapterIsDormant() {
        val adapter = main + "data/local/RetiredStoresPurgeAdapter.kt"
        probe("RetiredStoresPurgeAdapter")
        val table = mapOf("RetiredStoresPurgeAdapter" to mapOf(adapter to 1, main + "data/local/RetiredStores.kt" to 2))
        SealSourceTripwire.verify(code(sources), table)
        val added = main + "di/Added.kt"
        refuses(table, "alias import") { it + (added to "import com.jay.fxi.data.local.RetiredStoresPurgeAdapter as A") }
        refuses(table, "constructor reference") { it + (added to "val f = ::RetiredStoresPurgeAdapter") }
        DormantAdapterSourceChecks.assertProductionPurgersAreThePlaceholder(
            user = request().namespace,
            capability = request(scope = PurgeScope.CAPABILITY, axes = setOf(PurgeScope.CAPABILITY)).namespace
        )
        DormantAdapterSourceChecks.assertNotWired(sources.getValue(adapter))
    }
}
