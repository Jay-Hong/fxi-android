package com.jay.fxi.di

import com.jay.fxi.data.entitlements.control.ControlObligationFixtures
import com.jay.fxi.data.entitlements.control.HoldRecoveryBoundary
import com.jay.fxi.data.entitlements.control.HoldRecoveryClosure
import com.jay.fxi.data.entitlements.control.HoldRecoveryProblem
import com.jay.fxi.data.entitlements.control.HoldRecoveryRuntime
import com.jay.fxi.data.entitlements.control.IdentityV1
import com.jay.fxi.data.entitlements.control.LifecycleBinding
import com.jay.fxi.data.entitlements.control.LifetimeId
import com.jay.fxi.data.entitlements.control.RejectionReason
import com.jay.fxi.data.entitlements.control.SettlementExecutor
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * P3i-6b unit 7: the evidence the settlement binding hands to the restart coordinator, and the premises
 * that evidence stands on.
 */
internal class SettlementBindingContractTest {
    private val executor = SettlementExecutor("A", 3, LifetimeId("new-life"))
    private val binding = LifecycleBinding(executor, IdentityV1("A", 2), 1, "binding-start")
    private fun node(json: String) = ControlObligationFixtures.node(json)

    private fun production(path: String) = File("src/main/java/com/jay/fxi/$path").readText()

    @Test fun B6_D1_sameTrackingIdAndMalformedIssuerEvidenceCannotRecover() {
        for (key in listOf("ownerTrackingLifetimeId", "originLifetimeId", "sessionId")) {
            val source = node("""{"id":"r","$key":"old-life","ownerUid":"A"}""")
            assertEquals("premise: $key alone names the issuer, whose caller and storage scope ended",
                HoldRecoveryClosure.AfterRestart(source, executor, "old-life", true, true), closureOfEndedIssuer(source, executor))
        }
        val malformed = mapOf(
            "no issuer key" to """{"id":"r","ownerUid":"A"}""",
            "two issuer keys" to """{"id":"r","sessionId":"old-life","originLifetimeId":"old-life"}""",
            "three issuer keys" to """{"id":"r","sessionId":"a","originLifetimeId":"b","ownerTrackingLifetimeId":"c"}""",
            "empty" to """{"id":"r","sessionId":""}""",
            "blank" to """{"id":"r","sessionId":"  "}""",
            "a number" to """{"id":"r","sessionId":7}""",
            "null" to """{"id":"r","sessionId":null}""",
            "an object" to """{"id":"r","sessionId":{"value":"old-life"}}"""
        )
        val recovered = malformed.filterValues { closureOfEndedIssuer(node(it), executor) != null }.keys

        val source = node("""{"id":"r","sessionId":"current-life","ownerUid":"A"}""")
        val closure = checkNotNull(closureOfEndedIssuer(source, executor))
        val runtime = HoldRecoveryRuntime(binding, 5, true, emptySet(), closure)
        assertNull("premise: the same evidence closes a hold issued under another tracking id",
            HoldRecoveryBoundary.closureProblem(source, closure, runtime, "other-life"))
        val same = HoldRecoveryBoundary.closureProblem(source, closure, runtime, "current-life")
        assertTrue("B6_D1 same tracking ID and malformed issuer evidence cannot recover, recovered=$recovered same=$same",
            recovered.isEmpty() &&
                same == HoldRecoveryProblem.Rejected(RejectionReason.InvalidRequest("BindingNotClosed")))
    }

    /** One process has one tracking lifetime of the access file: the premise of [closureOfEndedIssuer]. */
    @Test fun B6_D1_oneRestartCoordinatorPerProcess() {
        // Every source set a shipped or journey build compiles; the test source sets build their own on purpose.
        val shipped = checkNotNull(File("src").listFiles()).filter { it.isDirectory && !it.name.startsWith("test") && it.name != "androidTest" }
        assertTrue("premise: main is among the source sets read", shipped.any { it.name == "main" })
        val made = shipped.asSequence().flatMap { it.walkTopDown() }.filter { it.isFile && it.extension == "kt" }
            .flatMap { file -> Regex("""(?<![\w.])AccessRestartCoordinator\(""").findAll(file.readText()).map { file to it.range.first } }
            .filter { (file, at) -> !file.readText().substring(0, at).trimEnd().endsWith("class") }
            .toList()
        assertEquals("B6_D1 one construction site", listOf("SettlementModule.kt"), made.map { it.first.name })
        val (file, at) = made.single()
        val provider = file.readText().substring(0, at).substringAfterLast("@Provides")
        assertTrue("B6_D1 the construction site is a singleton provider",
            Regex("""^\s*@Singleton\s+fun provideAccessRestartCoordinator\(""").containsMatchIn(provider))
        val manifests = File("src").walkTopDown().filter { it.name == "AndroidManifest.xml" }.toList()
        assertTrue("premise: the manifests are read", manifests.any { it.path.replace('\\', '/').endsWith("src/main/AndroidManifest.xml") })
        assertEquals("B6_D1 the app is one process", emptyList<String>(),
            manifests.filter { "android:process" in it.readText() }.map { it.path })
    }

    /**
     * The restart coordinator may ask for the drain of a local hold only when no query is in flight and no
     * loss candidate is held. Both callers of its step must say so the same way.
     *
     * The first observation cannot meet a held candidate through the binder (its one consumer runs the
     * first observation to its end before anything that could bind), so this is held as text.
     */
    @Test fun B6_E1_bothStepCallersReportTheSameQuiescence() {
        val text = production("data/entitlements/PremiumAccessCoordinator.kt")
        val calls = Regex("""owner\.step\(""").findAll(text).map { arguments(text, it.range.last + 1) }.toList()
        assertEquals("premise: the two callers, the restart loop and the first identity", 2, calls.size)
        val quiescence = calls.map { it.getOrNull(3)?.replace(Regex("""\s+"""), " ")?.trim() }
        assertEquals("B6_E1 first identity with a retained loss candidate requests no drain, applies no recovery, and stays blocked",
            List(2) { "inFlightQueries.isEmpty() && lossCandidates.isEmpty()" }, quiescence)
        assertTrue("premise: each call has five arguments", calls.all { it.size == 5 })
    }

    /**
     * A process that is not admitted, or that carries no data, resolves nothing: the application returns
     * before it reads the deletion state, resolves a provider or starts a service, and the one dependency
     * it takes directly is built from the context and a scope alone.
     */
    @Test fun B6_OFF_ZERO_anUnadmittedOrNoDataStartResolvesNothing() {
        val app = production("FXiApplication.kt")
        val fields = Regex("""lateinit var (\w+): ([^\n]+)""").findAll(app).associate { it.groupValues[1] to it.groupValues[2].trim() }
        assertEquals("premise: the application's nine injected fields are read, got $fields", 9, fields.size)
        val direct = fields.filterValues { !it.startsWith("Provider<") }
        val create = app.substringAfter("override fun onCreate()")
        val closed = create.indexOf("if (!appOwnedServicesOpen)")
        val returned = create.indexOf("return", closed)
        assertTrue("premise: the closed branch and its return are found", closed >= 0 && returned > closed)
        val before = create.substring(0, returned)
        val reached = listOf(".get()", "readDeletionState(", "startConfirmedServices", "deletionGate.opened", "FirebaseApp",
            "startAppOwnedServices(").filter { it in before }
        val purge = production("data/local/RetiredStores.kt")
            .substringAfter("class LegacyStorePurge @Inject constructor(").substringBefore(") {")
        val taken = Regex(""":\s*([\w.]+)""").findAll(purge).map { it.groupValues[1] }.toList()
        assertTrue("B6_OFF_ZERO an unadmitted or no-data start opens no access file, resolves no provider and starts no service, " +
            "direct=$direct reached=$reached taken=$taken",
            direct == mapOf("legacyStorePurge" to "LegacyStorePurge") && reached.isEmpty() &&
                taken == listOf("Context", "CoroutineScope"))
    }

    /**
     * The ordinary start, the access binder first, runs once: on the first confirmed Empty, under the
     * gate's lock, and the settlement reads the same record store the application confirmed it from.
     */
    @Test fun B6_START_ONCE_theOrdinaryStartRunsOnceAfterAConfirmedEmpty() {
        val app = production("FXiApplication.kt")
        val uses = Regex("""\bstartConfirmedServices\b""").findAll(app).count()
        val opened = app.substringAfter("private fun onDeletionOpened()").substringBefore("override fun onCreate()")
        val order = listOf("synchronized(deletionGate)", "deletionGate.capture() != null", "startConfirmedServices?.let { start ->",
            "startConfirmedServices = null", "start()").map { opened.indexOf(it) }
        val create = app.substringAfter("override fun onCreate()")
        val assigned = create.indexOf("startConfirmedServices = {")
        val bound = create.indexOf("bindAccess = { authAccessBinder.get().start() }")
        val wired = create.indexOf("deletionGate.opened = ::onDeletionOpened")
        val read = create.indexOf("readDeletionState()")
        assertTrue("premise: the application reads the installation's record store",
            "DeletionRecordStore.forInstallation(this@FXiApplication, deletionAdmission.get())" in app)
        val store = production("di/SettlementModule.kt").substringAfter("fun provideDeletionRecordStore(").substringBefore("@Provides")
        assertTrue("B6_START_ONCE the ordinary start runs once after a confirmed Empty, uses=$uses order=$order " +
            "assigned=$assigned bound=$bound wired=$wired read=$read",
            uses == 4 && order.all { it >= 0 } && order == order.sorted() && order.toSet().size == order.size &&
                Regex("""authAccessBinder\.get\(\)""").findAll(app).count() == 1 &&
                assigned in 0 until bound && bound < wired && wired < read &&
                ": DeletionRecordStore = DeletionRecordStore.forInstallation(context, admission)" in store)
    }

    /** The top-level arguments of a call whose first argument starts at [start]. */
    private fun arguments(text: String, start: Int): List<String> {
        val out = mutableListOf<String>()
        var depth = 0
        var from = start
        var at = start
        while (true) {
            when (text[at]) {
                '(', '[', '{' -> depth++
                ')', ']', '}' -> {
                    if (depth == 0) { out += text.substring(from, at); return out }
                    depth--
                }
                ',' -> if (depth == 0) { out += text.substring(from, at); from = at + 1 }
            }
            at++
        }
    }
}
