package com.jay.fxi.data.entitlements.purge

import com.jay.fxi.PostS6ApprovedDelta
import com.jay.fxi.data.entitlements.PendingPurge
import com.jay.fxi.data.entitlements.PurgeNamespace
import com.jay.fxi.data.entitlements.PurgeResult
import com.jay.fxi.data.entitlements.PurgeScope
import com.jay.fxi.data.entitlements.UnimplementedScopePurger
import com.jay.fxi.data.entitlements.control.SealSourceTripwire
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import java.io.File

/** Requests and outcome reading shared by the settlement tests of purge adapters. */
internal object PurgeAdapterContract {

    fun request(
        target: PurgeTarget,
        scope: PurgeScope = PurgeScope.USER,
        axes: Set<PurgeScope> = setOf(PurgeScope.USER),
        owner: String? = "uid-a",
        epochs: Boolean = true,
        cause: PurgeCause = PurgeCause.SIGN_OUT
    ): PurgeRequest {
        val pending = PendingPurge(
            ownerUid = owner, userAccessEpoch = if (epochs) "u-old" else null, krxCapabilityEpoch = null, scopes = axes
        )
        return PurgeRequest(
            target = target,
            scope = scope,
            cause = cause,
            namespace = PurgeNamespace(
                owner, currentUserAccessEpoch = if (epochs) "u-new" else null, currentKrxCapabilityEpoch = null, pending = pending
            )
        )
    }

    fun failure(outcome: TargetOutcome): TargetOutcome.Failed {
        assertTrue("expected Failed, got $outcome", outcome is TargetOutcome.Failed)
        return outcome as TargetOutcome.Failed
    }

    fun chainHas(failure: Throwable?, type: Class<out Throwable>, message: String): Boolean =
        generateSequence(failure) { it.cause }.any { type.isInstance(it) && it.message == message }
}

/**
 * Source rules shared by the settlement tests of purge adapters that production must not reach yet:
 * exact occurrence tables over comment-free sources, and the check that an adapter is not wired.
 */
internal object DormantAdapterSourceChecks {

    const val MAIN = "main/java/com/jay/fxi/"

    val sources: Map<String, String> by lazy {
        SealSourceTripwire.read(
            SealSourceTripwire.sourceRoot(File(checkNotNull(System.getProperty("user.dir"))), System.getProperty("fxi.seal.sourceRoot"))
        )
    }

    /** Positive control: the token rule sees aliases and qualified uses, so a zero in a table means none exist. */
    fun probe(packageName: String, symbol: String) {
        for (text in listOf("import $packageName.$symbol as Alias", "typealias Alias = $symbol", "val k = $symbol::class")) {
            assertEquals(text, mapOf("probe" to 1), SealSourceTripwire.occurrences(mapOf("probe" to text), symbol))
        }
    }

    /** Comments removed, strings kept: a mention in a KDoc is not a use, and cannot hide one either. */
    fun code(input: Map<String, String>): Map<String, String> =
        input.mapValues { (_, text) -> PostS6ApprovedDelta.codeAndStrings(text) }

    /** Negative control: the same table refuses sources with [edit] applied. */
    fun refuses(table: Map<String, Map<String, Int>>, label: String, edit: (Map<String, String>) -> Map<String, String>) {
        val changed = code(edit(sources))
        assertTrue(label, runCatching { SealSourceTripwire.verify(changed, table) }.exceptionOrNull() is AssertionError)
    }

    /** The production purgers are still the placeholder, and the placeholder defers on both axes. */
    fun assertProductionPurgersAreThePlaceholder(user: PurgeNamespace, capability: PurgeNamespace) {
        // Comments and literals removed, and nothing between `= purger` and the next provider: a chained call is not the
        // placeholder, and the provider's text inside a string is not a provider.
        val module = PostS6ApprovedDelta.codeWithoutLiterals(sources.getValue(MAIN + "di/EntitlementsModule.kt"))
        val userProvider = Regex(
            """(?m)^[ \t]*fun\s+provideUserScopePurger\(purger:\s*UnimplementedScopePurger\):\s*UserScopePurger\s*=\s*purger\s*(?=@Provides)"""
        )
        val capabilityProvider = Regex(
            """(?m)^[ \t]*fun\s+provideCapabilityScopePurger\(\s*purger:\s*UnimplementedScopePurger\s*\):\s*CapabilityScopePurger\s*=\s*purger\s*(?=@Provides)"""
        )
        assertEquals("the user purger provider hands out the placeholder", 1, userProvider.findAll(module).count())
        assertEquals("the capability purger provider hands out the placeholder", 1, capabilityProvider.findAll(module).count())
        val placeholder = UnimplementedScopePurger()
        runBlocking {
            assertTrue("placeholder user purge stays Deferred", placeholder.purgeUserScope(user) is PurgeResult.Deferred)
            assertTrue(
                "placeholder capability purge stays Deferred",
                placeholder.purgeCapabilityScope(capability) is PurgeResult.Deferred
            )
        }
    }

    private val reflective =
        listOf("forName", "loadClass", "getField", "getDeclaredField", "getMethod", "getDeclaredMethod", "getDeclaredConstructor")

    private const val JOURNEY_START = "e5dJourney/java/com/jay/fxi/e5djourney/E5dJourneyStart.kt"

    /**
     * The lookups by name that were read and approved, by their whole line: four of platform internals in the S5 fixture
     * and one of an app class in the E5d journey. Each excuses its line once; deleting one needs no approval.
     */
    private val reviewedFixtureLookupLines = mapOf(
        "s5Benchmark/java/com/jay/fxi/s5fixture/S5PurityJournal.kt" to setOf(
            """val service = ActivityManager::class.java.getDeclaredMethod("getService").invoke(null)""",
            """val iface = Class.forName("android.app.IActivityManager")""",
            """val slice = iface.getMethod("getHistoricalProcessExitReasons", String::class.java,""",
            """val records = Class.forName("android.content.pm.ParceledListSlice").getMethod("getList").invoke(slice) as List<*>"""
        ),
        JOURNEY_START to setOf(
            """"unminified" to runCatching { Class.forName("com.jay.fxi.ui.free.FreeSnapshotScreenKt") }.isSuccess,"""
        )
    )

    /** Per lookup token, the files that use it on a line that was not approved. */
    fun reflectiveLookups(code: Map<String, String>): Map<String, List<String>> {
        val remaining = code.mapValues { (path, source) ->
            val reviewed = reviewedFixtureLookupLines[path].orEmpty().toMutableSet()
            source.lineSequence().filterNot { reviewed.remove(it.trim()) }.joinToString("\n")
        }
        return reflective.associateWith { token ->
            SealSourceTripwire.occurrences(remaining, token).keys.toList()
        }.filterValues { it.isNotEmpty() }
    }

    /** A token table cannot see a name assembled at run time, so nothing but the approved lines may look anything up by name. */
    fun assertNoReflectiveLookup() {
        assertEquals("unapproved lookups by name", emptyMap<String, List<String>>(), reflectiveLookups(code(sources)))
        val added = MAIN + "di/Added.kt"
        val split = sources + (added to "val c = Class.forName(\"com.jay.fxi.service.Push\" + \"PrefsPurgeAdapter\")")
        assertEquals("a class named in two pieces is seen", mapOf("forName" to listOf(added)), reflectiveLookups(code(split)))
        // From the approved line itself, not the file: the fixture may delete its lookup without this test failing.
        val approved = reviewedFixtureLookupLines.getValue(JOURNEY_START).single()
        val named = "Class.forName(\"com.jay.fxi.ui.free.FreeSnapshotScreenKt\")"
        check(approved.split(named).size == 2)
        assertEquals("an approved line is excused", emptyMap<String, List<String>>(),
            reflectiveLookups(code(sources + (JOURNEY_START to approved))))
        val renamed = approved.replace(named, "Class.forName(\"com.jay.fxi.service.Push\" + \"PrefsPurgeAdapter\")")
        assertEquals("an approved line with another name is not approved", mapOf("forName" to listOf(JOURNEY_START)),
            reflectiveLookups(code(sources + (JOURNEY_START to renamed))))
    }

    private const val DI_NAME = "(?:Provides|Binds|Inject|AssistedInject|Singleton|Module|InstallIn|EntryPoint)"
    private val di = Regex("""(?m)@(?:\w+:)?(?:[\w.]+\.)?$DI_NAME\b|@(?:\w+:)?\[[\s\S]*?\b$DI_NAME\b|^[ \t]*import[ \t]+[\w.]+\.$DI_NAME\b""")
    private val quotedIdentifier = Regex("""`(\w+)`""")
    private val dot = Regex("""\s*\.\s*""")

    /** Comments are not wiring; a string that looks like it counts as wiring, which is the safe direction. */
    fun wired(text: String): Boolean {
        val code = PostS6ApprovedDelta.codeAndStrings(text)
        val unquoted = quotedIdentifier.replace(code) { it.groupValues[1] }
        return di.containsMatchIn(dot.replace(unquoted, "."))
    }

    /** [adapterSource] carries no DI annotation, annotation alias or DI import — after the rule proves it sees them. */
    fun assertNotWired(adapterSource: String) {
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
        assertFalse("adapter has no DI annotation or annotation alias", wired(adapterSource))
    }
}
