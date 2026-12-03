package com.jay.fxi.data.local

import com.jay.fxi.PostS6ApprovedDelta
import com.jay.fxi.data.entitlements.PendingPurge
import com.jay.fxi.data.entitlements.PurgeNamespace
import com.jay.fxi.data.entitlements.PurgeResult
import com.jay.fxi.data.entitlements.PurgeScope
import com.jay.fxi.data.entitlements.UnimplementedScopePurger
import com.jay.fxi.data.entitlements.control.SealSourceTripwire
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
 * copy is still readable or the directory could not be seen, and nothing in production can write it back
 * or reach the adapter yet.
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
        target: PurgeTarget = this.target
    ): PurgeRequest {
        val pending = PendingPurge(
            ownerUid = owner, userAccessEpoch = if (epochs) "u-old" else null, krxCapabilityEpoch = null, scopes = axes
        )
        return PurgeRequest(
            target = target,
            scope = scope,
            cause = PurgeCause.SIGN_OUT,
            namespace = PurgeNamespace(
                owner, currentUserAccessEpoch = if (epochs) "u-new" else null, currentKrxCapabilityEpoch = null, pending = pending
            )
        )
    }

    /** Counts sweeps and lets a test replace one call's answer; a `null` answer runs the real sweep. */
    private class Sweeps(private val replace: (call: Int, dir: File) -> RetiredStoreSweep? = { _, _ -> null }) {
        var calls = 0
        val sweep: (File) -> RetiredStoreSweep = { dir ->
            calls += 1
            replace(calls, dir) ?: RetiredStores.purge(dir)
        }
    }

    private fun purge(dir: File, sweeps: Sweeps = Sweeps(), request: PurgeRequest = request()): TargetOutcome =
        runBlocking { RetiredStoresPurgeAdapter(dir, Dispatchers.IO, sweeps.sweep).purge(request) }

    private fun failure(outcome: TargetOutcome): TargetOutcome.Failed {
        assertTrue("expected Failed, got $outcome", outcome is TargetOutcome.Failed)
        return outcome as TargetOutcome.Failed
    }

    private fun chainHas(failure: Throwable?, type: Class<out Throwable>, message: String) =
        generateSequence(failure) { it.cause }.any { type.isInstance(it) && it.message == message }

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

    @Test fun R04c_aFirstListingThatFailedButNowSeesNothingIsVerifiedAbsent() {
        val dir = dir()
        val sweeps = Sweeps { _, d -> RetiredStoreSweep(unreadableDir = d.path) }
        assertEquals(TargetOutcome.NothingToRemove, purge(dir, sweeps))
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

    @Test fun R08c_noOwnerAndNoEpochStillSettle() {
        for (request in listOf(request(owner = null), request(epochs = false))) {
            val dir = dir()
            val gone = write(dir, base)
            assertEquals(TargetOutcome.Removed, purge(dir, request = request))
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

    private val main = "main/java/com/jay/fxi/"
    private val sources by lazy {
        SealSourceTripwire.read(
            SealSourceTripwire.sourceRoot(File(checkNotNull(System.getProperty("user.dir"))), System.getProperty("fxi.seal.sourceRoot"))
        )
    }

    /** Positive control: the token rule sees aliases and qualified uses, so a zero below means none exist. */
    private fun probe(symbol: String) {
        for (text in listOf("import com.jay.fxi.data.local.$symbol as Alias", "typealias Alias = $symbol", "val k = $symbol::class")) {
            assertEquals(text, mapOf("probe" to 1), SealSourceTripwire.occurrences(mapOf("probe" to text), symbol))
        }
    }

    /** Comments removed, strings kept: a mention in a KDoc is not a use, and cannot hide one either. */
    private fun code(input: Map<String, String>) = input.mapValues { (_, text) -> PostS6ApprovedDelta.codeAndStrings(text) }

    /** Negative control: the same table refuses sources with [edit] applied. */
    private fun refuses(table: Map<String, Map<String, Int>>, label: String, edit: (Map<String, String>) -> Map<String, String>) {
        val changed = code(edit(sources))
        assertTrue(label, runCatching { SealSourceTripwire.verify(changed, table) }.exceptionOrNull() is AssertionError)
    }

    @Test fun W01_nothingInProductionCanWriteTheRetiredStoreBack() {
        val manager = main + "data/local/BankPreferenceManager.kt"
        val viewModel = main + "ui/viewmodel/BankPreferenceViewModel.kt"
        val sheet = main + "ui/components/BankCustomizeSheet.kt"
        val retired = main + "data/local/RetiredStores.kt"
        val adapter = main + "data/local/RetiredStoresPurgeAdapter.kt"
        val manifest = main + "data/entitlements/purge/PurgeManifest.kt"
        listOf("BankPreferenceManager", "BankPreferenceViewModel", "bankPreferenceDataStore", "RetiredStores").forEach(::probe)
        val table = mapOf(
            // The only instance is injected into a view model no screen asks for.
            "BankPreferenceManager" to mapOf(manager to 1, viewModel to 2, sheet to 2),
            "BankPreferenceViewModel" to mapOf(viewModel to 1),
            "bankPreferenceDataStore" to mapOf(manager to 3),
            // The store's name as a token, in code, strings or paths (`fxi_bank_preferences_v2` is another store).
            "fxi_bank_preferences" to mapOf(manager to 1, retired to 1, manifest to 1, adapter to 1),
            // Its name list, which a new store could otherwise be opened with.
            "RetiredStores" to mapOf(retired to 2, adapter to 2, manifest to 1)
        )
        SealSourceTripwire.verify(code(sources), table)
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
        val table = mapOf("RetiredStoresPurgeAdapter" to mapOf(adapter to 1))
        SealSourceTripwire.verify(code(sources), table)
        val added = main + "di/Added.kt"
        refuses(table, "alias import") { it + (added to "import com.jay.fxi.data.local.RetiredStoresPurgeAdapter as A") }
        refuses(table, "constructor reference") { it + (added to "val f = ::RetiredStoresPurgeAdapter") }
        val module = sources.getValue(main + "di/EntitlementsModule.kt").replace(Regex("""\s+"""), " ")
        assertTrue("provideUserScopePurger(purger: UnimplementedScopePurger): UserScopePurger = purger" in module)
        assertTrue("provideCapabilityScopePurger( purger: UnimplementedScopePurger ): CapabilityScopePurger = purger" in module)
        val placeholder = UnimplementedScopePurger()
        runBlocking {
            assertTrue("placeholder user purge stays Deferred", placeholder.purgeUserScope(request().namespace) is PurgeResult.Deferred)
            val capability = request(scope = PurgeScope.CAPABILITY, axes = setOf(PurgeScope.CAPABILITY))
            assertTrue(
                "placeholder capability purge stays Deferred",
                placeholder.purgeCapabilityScope(capability.namespace) is PurgeResult.Deferred
            )
        }
        val diName = "(?:Provides|Binds|Inject|AssistedInject|Singleton|Module|InstallIn|EntryPoint)"
        val di = Regex("""(?m)@(?:\w+:)?(?:[\w.]+\.)?$diName\b|@(?:\w+:)?\[[\s\S]*?\b$diName\b|^[ \t]*import[ \t]+[\w.]+\.$diName\b""")
        val quotedIdentifier = Regex("""`(\w+)`""")
        val dot = Regex("""\s*\.\s*""")
        // Comments are not wiring; a string that looks like it fails this test, which is the safe direction.
        fun wired(text: String): Boolean {
            val code = PostS6ApprovedDelta.codeAndStrings(text)
            val unquoted = quotedIdentifier.replace(code) { it.groupValues[1] }
            return di.containsMatchIn(dot.replace(unquoted, "."))
        }
        for (sample in listOf(
            "@dagger.Provides fun x() = 1", "@Singleton class X", "import javax.inject.Inject as I",
            "@field:Inject lateinit var x: X", "@[Inject] class X", "@set:[Inject] var x: X",
            "@javax.inject.`Inject` constructor()",
            "@javax.inject./* qualifier */Inject constructor()",
            "@[Suppress(\"]\") javax.inject.Inject] constructor()",
            "@javax.inject.\n    Inject constructor()"
        )) {
            assertTrue(sample, wired(sample))
        }
        assertFalse("a KDoc mention is not wiring", wired("/** Wire later with @Inject. */\nclass X"))
        assertFalse("adapter has no DI annotation or annotation alias", wired(sources.getValue(adapter)))
    }
}
