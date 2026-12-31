package com.jay.fxi

import com.jay.fxi.data.remote.*
import com.jay.fxi.data.auth.*
import com.jay.fxi.data.entitlements.*
import com.jay.fxi.data.local.*
import com.jay.fxi.di.ServerEndpoints
import java.io.File
import java.security.MessageDigest
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runTest

/** Source expectations are frozen HEAD inventory plus contracts.r2 §4.1/§5, never candidate-learned. */
@OptIn(ExperimentalCoroutinesApi::class)
class S6KrxReagreementContractTest {
    @Test fun d20_sourceAndPublicApiBoundariesAreExact() {
        val cases = listOf("source","protected337","protected349","TSC-installer","Factory-installer","bootstrap-callers","new-file-bypass","allowed-file-bypass","provider-OFF","typed-sync","shared-switch-identity","Factory-reject-replacement","compile-constructors/trailing-lambda",
            // S6-4b D20 follow-up (s6_4b_contracts.r4.md §7): the exact fixture delta and its validator's negatives.
            "delta-format","product-base","delta-fifth-file","delta-outside","delta-traversal","delta-overlap","delta-main","delta-from-forged","delta-added-existing","delta-base",
            "delta-stage1-modules","delta-stage1-journal","delta-stage1-preserved",
            "delta-main-byte","delta-unlisted-fixture-byte","delta-actual-not-to-routes","delta-actual-not-to-server",
            "delta-unlisted-fixture-path","delta-alias","delta-duplicate-key",
            "delta-actual-not-to-modules","delta-actual-not-added-journal","delta-missing-journal337","delta-missing-journal349")
        for (sub in s64Cases("D20",cases)) {
            println("D20/legacy selected=$sub")
            val inventory = resource("source_inventory.json").jsonObject
            val expected = inventory.getValue("source_files").jsonObject
            val roots = inventory.getValue("roots").jsonArray.map { it.jsonPrimitive.content }
            // S7 E5d-J: a production root added after the S6 freeze is read as well, so the post-S6 ledger's approved additions there
            // are seen; the frozen inventory's own roots, counts and files are checked exactly as frozen.
            val scanned = roots + S6Krx3bOffWiringContractTest.ROOTS.filter { it !in roots }
            val actual = scanned.flatMap { File(it).walkTopDown().filter { f -> f.isFile && f.extension == "kt" }.toList() }.associate { it.invariantSeparatorsPath to it.readBytes() }
            assertEquals("precondition(D20/$sub): five populated archive roots",listOf(350,3,7,1,1),inventory.getValue("root_counts").jsonArray.map { it.jsonPrimitive.int })
            val delta = S64bFixtureDelta.load()
            val code = actual.mapValues { KrxSessionSourceContract.strip(it.value.toString(Charsets.UTF_8)) }
            val base = "src/main/java/com/jay/fxi/"; val rtPath = base + "data/remote/TopicRuntime.kt"
            val rt = code.getValue(rtPath); val tsc = code.getValue(base+"data/remote/TopicSessionCoordinator.kt"); val tbo = code.getValue(base+"data/remote/TopicBootstrapOrder.kt")
            fun count(pattern: String,text: String) = Regex(pattern).findAll(text).count()
            // Receiver-aware: declarations are excluded; unqualified/this calls are Factory calls only in RT.
            fun calls(sources: Map<String,String>): Map<String,Int> {
                val result = linkedMapOf<String,Int>()
                val pattern = Regex("""(?:(\b[A-Za-z_]\w*)\s*\.)?\binstallKrxDesiredProducer\s*\(""")
                for ((path,text) in sources) for (m in pattern.findAll(text)) {
                    if (Regex("""\bfun\s*$""").containsMatchIn(text.substring(0,m.range.first))) continue
                    val receiver = m.groupValues[1].ifEmpty { "<implicit>" }
                    val key = "$path::$receiver"; result[key] = (result[key] ?: 0) + 1
                }
                return result
            }
            if (sub in setOf("delta-main-byte", "delta-unlisted-fixture-byte", "delta-actual-not-to-routes",
                    "delta-actual-not-to-server", "delta-unlisted-fixture-path", "delta-actual-not-to-modules",
                    "delta-actual-not-added-journal", "delta-missing-journal337", "delta-missing-journal349")) {
                val fixture = "src/s5Benchmark/java/com/jay/fxi/s5fixture/"
                val path = when (sub) {
                    "delta-main-byte" -> "src/main/java/com/jay/fxi/di/EntitlementsModule.kt"
                    "delta-unlisted-fixture-byte" -> fixture + "S5FixtureIdentity.kt"
                    "delta-actual-not-to-modules" -> fixture + "S5FixtureModules.kt"
                    "delta-actual-not-added-journal", "delta-missing-journal337", "delta-missing-journal349" -> fixture + "S5PurityJournal.kt"
                    "delta-actual-not-to-routes" -> fixture + "S5FixtureRoutes.kt"
                    "delta-actual-not-to-server" -> fixture + "S5FixtureServer.kt"
                    else -> fixture + "S64bUnlistedFixture.kt"
                }
                val validator = when (sub) {
                    "delta-unlisted-fixture-path" -> "source"
                    "delta-actual-not-to-routes", "delta-actual-not-to-server", "delta-actual-not-to-modules",
                    "delta-actual-not-added-journal", "delta-missing-journal337" -> "protected337"
                    "delta-missing-journal349" -> "protected349"
                    else -> "product-base"
                }
                // An existing baseline RED must never make a negative pass. In particular, HEAD's
                // placeholder-to delta cannot establish either actual!=to negative's premise.
                val baselines = if (sub.startsWith("delta-actual-not-") || sub.startsWith("delta-missing-journal"))
                    listOf("source", "product-base", "protected337", "protected349") else listOf(validator)
                for (baseline in baselines) try {
                    assertActual(baseline, inventory, delta, actual)
                } catch (failure: AssertionError) {
                    throw AssertionError("precondition(D20/$sub): GREEN $baseline actual/delta required; ${failure.message}", failure)
                }
                if (sub == "delta-unlisted-fixture-path")
                    assertFalse("precondition(D20/$sub): injected path is absent", path in actual)
                val altered = if (sub.startsWith("delta-missing-journal")) actual - path else actual + (path to if (sub == "delta-unlisted-fixture-path")
                    "// unlisted fixture input\n".toByteArray() else actual.getValue(path) + byteArrayOf(10))
                val validators = if (sub.startsWith("delta-actual-not-")) listOf("protected337", "protected349") else listOf(validator)
                for (check in validators) {
                    var rejected: AssertionError? = null
                    try { assertActual(check, inventory, delta, altered) }
                    catch (failure: AssertionError) { rejected = failure }
                    assertNotNull("contract(D20): $sub/the validator rejects invalid actual input ($check)", rejected)
                    println("D20/$sub validator=$check injectedPath=$path rejection=${rejected?.message}")
                }
                continue
            }
            if (sub == "delta-alias" || sub == "delta-duplicate-key") {
                val baseline = S64bFixtureDelta.rawErrors(S64bFixtureDelta.inventoryBytes(), inventory, delta.raw)
                assertEquals("precondition(D20/$sub): GREEN raw delta format", emptyList<String>(), baseline)
                val path = S64bFixtureDelta.CHANGED.first()
                val changed = delta.json.getValue("changed").jsonObject
                val raw = if (sub == "delta-alias") {
                    val alias = path.substringBeforeLast('/') + "/./" + path.substringAfterLast('/')
                    JsonObject(delta.json + ("changed" to JsonObject(changed - path + (alias to changed.getValue(path))))).toString()
                } else {
                    val members = changed.entries.flatMap { (key, entry) ->
                        val member = "${JsonPrimitive(key)}:$entry"
                        if (key == path) listOf(member, member) else listOf(member)
                    }.joinToString(",")
                    JsonObject(delta.json - "changed").toString().dropLast(1) + ",\"changed\":{$members}}"
                }
                val found = S64bFixtureDelta.rawErrors(S64bFixtureDelta.inventoryBytes(), inventory, raw)
                assertTrue("contract(D20): $sub/the validator rejects the invalid delta: $found", found.isNotEmpty())
                println("D20/$sub expectedDiagnostic=${if (sub == "delta-alias") "path-form" else "duplicate-key"} actualDiagnostics=$found")
                continue
            }
            when (sub) {
                // S6-4b: the frozen path set plus exactly the delta's added path; nothing learned from the candidate.
                "source" -> assertActual(sub, inventory, delta, actual)
                "protected337", "protected349" -> assertActual(sub, inventory, delta, actual)
                "delta-format" -> assertEquals("contract(D20): delta-format/the agreed delta validates against the frozen inventory",
                    emptyList<String>(),S64bFixtureDelta.rawErrors(S64bFixtureDelta.inventoryBytes(), inventory, delta.raw))
                "product-base" -> assertActual(sub, inventory, delta, actual)
                "delta-fifth-file","delta-outside","delta-traversal","delta-overlap","delta-main","delta-from-forged","delta-added-existing","delta-base",
                "delta-stage1-modules","delta-stage1-journal" -> {
                    val stage1 = sub.startsWith("delta-stage1-")
                    val input = if (stage1) S64bFixtureDelta.stage1().json else delta.json
                    val (altered, expectedError) = S64bFixtureDelta.negative(sub, input, inventory)
                    val found = S64bFixtureDelta.errors(S64bFixtureDelta.inventoryBytes(),inventory,altered, stage1)
                    assertTrue("contract(D20): $sub/the validator rejects the invalid delta: $found", found.isNotEmpty())
                    println("D20/$sub expectedDiagnostic=$expectedError actualDiagnostics=$found")
                }
                "delta-stage1-preserved" -> {
                    val stage1 = S64bFixtureDelta.stage1()
                    assertEquals("contract(D20): delta-stage1-preserved/original stage1 validates", emptyList<String>(),
                        S64bFixtureDelta.errors(S64bFixtureDelta.inventoryBytes(), inventory, stage1.json, true))
                    val routes = S64bFixtureDelta.CHANGED.first { it.endsWith("S5FixtureRoutes.kt") }
                    assertEquals("contract(D20): delta-stage1-preserved/unchanged Routes to", stage1.changedTo(routes), delta.changedTo(routes))
                    assertEquals("contract(D20): delta-stage1-preserved/product base retains approved 4a bytes",
                        stage1.productBase() - S64bFixtureDelta.MODULES, delta.productBase())
                }
                "TSC-installer" -> {
                    assertEquals("contract(D20): TSC-installer/receiver sites",mapOf("$rtPath::session" to 1),calls(code).filterKeys { it.endsWith("::session") })
                    assertEquals("contract(D20): TSC-installer/create call once",1,count("""session\.installKrxDesiredProducer\s*\(""",KrxSessionSourceContract.function(rt,"create")))
                    assertTrue("contract(D20): TSC-installer/exact signature",Regex("""internal\s+fun\s+installKrxDesiredProducer\s*\(\s*switch\s*:\s*KrxContestSwitch\s*\)""").containsMatchIn(tsc))
                }
                "Factory-installer" -> {
                    assertEquals("contract(D20): Factory-installer/receiver sites",mapOf("$rtPath::session" to 1,"$rtPath::<implicit>" to 1),calls(code))
                    val di = Regex("""@Inject\s+constructor\s*\([^)]*sharedSwitch\s*:\s*KrxContestSwitch\s*,?\s*\)\s*:\s*this\s*\([^)]*\)\s*\{\s*installKrxDesiredProducer\(sharedSwitch\)\s*}""")
                    assertTrue("contract(D20): Factory-installer/new DI sole settings caller",di.containsMatchIn(rt))
                    assertTrue("contract(D20): Factory-installer/exact signature",Regex("""internal\s+fun\s+installKrxDesiredProducer\s*\(\s*switch\s*:\s*KrxContestSwitch\s*\)""").containsMatchIn(rt))
                }
                "shared-switch-identity" -> {
                    assertFalse("contract(D20): shared-switch-identity/new switch instances forbidden",Regex("""\bKrxContestSwitch\s*\(""").containsMatchIn(rt+tsc))
                    assertTrue("contract(D20): shared-switch-identity/DI passes exact object",Regex("""\binstallKrxDesiredProducer\s*\(\s*sharedSwitch\s*\)""").containsMatchIn(rt))
                }
                "Factory-reject-replacement" -> runTest {
                    var failure: Throwable? = null; var invoked = false
                    val w = S64HeadWorld(this,"D20/Factory-reject-replacement",configure = { _,factory ->
                        factory.installKrxDesiredProducer(KrxContestSwitch.OFF)
                        failure = runCatching { factory.installKrxDesiredProducer(KrxContestSwitch(false)) }.exceptionOrNull()
                        invoked = true
                    })
                    try {
                        assertTrue("precondition(D20/Factory-reject-replacement): real pre-create settings invoked",invoked)
                        assertTrue("contract(D20): Factory-reject-replacement/equal-value different object rejected",failure is IllegalStateException || failure is IllegalArgumentException)
                    } finally { w.close() }
                }
                "typed-sync" -> assertTrue("contract(D20): typed-sync/private same-read signature",Regex("""private\s+fun\s+syncRuntimeKrxDesired\s*\(\s*stamp\s*:\s*KrxSessionStamp\?\s*,\s*use\s*:\s*KrxUseLifetime\?\s*\)""").containsMatchIn(tsc))
                "bootstrap-callers" -> {
                    assertEquals("contract(D20): bootstrap-callers/exact total",2,count("""TopicBootstrapOrder\.bootstrapShownBy\s*\(""",tsc))
                    for (name in listOf("retryTopicsOnLoop","issueOwedBootstraps")) assertEquals("contract(D20): bootstrap-callers/$name",1,count("""TopicBootstrapOrder\.bootstrapShownBy\s*\(""",KrxSessionSourceContract.function(tsc,name)))
                    assertEquals("contract(D20): bootstrap-callers/TBO K once",1,count("""\bKRX_FUTURES\b""",tbo))
                }
                "new-file-bypass" -> {
                    val postS6 = PostS6ApprovedDelta.ledger()
                    val expectedPaths = expected.keys + S64bFixtureDelta.ADDED + postS6.added
                    assertActual("source", inventory, delta, actual)
                    assertEquals("precondition(D20/new-file-bypass): exact combined path set", expectedPaths, actual.keys)
                    val normalCalls = calls(code)
                    assertEquals("precondition(D20/new-file-bypass): actual receiver sites",
                        mapOf("$rtPath::session" to 1, "$rtPath::<implicit>" to 1), normalCalls)
                    val bypassPath = base + "data/remote/Bypass.kt"
                    assertFalse("precondition(D20/new-file-bypass): new path is absent", bypassPath in actual)
                    val altered = code + (bypassPath to "fun x() { factory.installKrxDesiredProducer(other) }")
                    assertNotEquals("contract(D20): new-file-bypass/receiver scan detects", normalCalls, calls(altered))
                    assertNotEquals("contract(D20): new-file-bypass/path scan detects", expectedPaths, altered.keys)
                    for (path in postS6.added) {
                        val injected = code + (path to code.getValue(path) + "\nfun x() { factory.installKrxDesiredProducer(other) }\n")
                        assertNotEquals("contract(D20): approved added path stays in actual caller scan/$path",
                            normalCalls, calls(injected))
                    }
                }
                "allowed-file-bypass" -> assertNotEquals("contract(D20): allowed-file-bypass/receiver scan detects",calls(code),calls(code + (rtPath to rt+"\nfun bad() { session.installKrxDesiredProducer(other) }")))
                "provider-OFF" -> assertTrue("contract(D20): provider-OFF/singleton is the one ON object since S6-2b-2β",Regex("""fun\s+provideKrxContestSwitch\(\)\s*:\s*KrxContestSwitch\s*=\s*KrxContestSwitch\.ON\b""").containsMatchIn(code.getValue(base+"di/EntitlementsModule.kt")))
                else -> {
                    for ((name,headParameters) in inventory.getValue("head_constructor_parameters").jsonObject) {
                        val text = code.getValue(base+"data/remote/$name")
                        val actualParameters = constructorParameters(text).filterNot { it.contains("sharedSwitch:KrxContestSwitch") }
                        assertEquals("contract(D20): compile-constructors/trailing-lambda/$name exact preserved parameters and defaults",headParameters.jsonArray.map { it.jsonPrimitive.content },actualParameters)
                    }
                }
            }
        }
    }
    /** Local D18 overlay evidence; the original 37 D20 subcases above remain selected unchanged. */
    @Test fun d20_d18EvidenceCallersAreExact() {
        val baseline = S64cD18CallerOverlay.load()
        assertEquals("precondition(D20/D18-local): exact approved callers baseline", emptyList<String>(),
            S64cD18CallerOverlay.errors(baseline))
        println("D20/D18-local positive=1 scope=local-only full-D20=PENDING")
        val negatives = S64cD18CallerOverlay.negatives()
        assertEquals("contract(D20/D18-local): frozen negative fixture count", 23, negatives.size)
        for (fixture in negatives) {
            // A pre-existing RED baseline must never make an injected negative pass.
            assertEquals("precondition(D20/D18-local/${fixture.name}): GREEN same-validator baseline",
                emptyList<String>(), S64cD18CallerOverlay.errors(baseline))
            val changed = fixture.alter(baseline)
            assertTrue("precondition(D20/D18-local/${fixture.name}): fixture changes its input",
                changed.raw != baseline.raw || changed.paths != baseline.paths ||
                    changed.sources.keys != baseline.sources.keys || changed.sources.any { (path, bytes) ->
                        baseline.sources[path]?.contentEquals(bytes) != true
                    })
            val errors = S64cD18CallerOverlay.errors(changed)
            assertTrue("contract(D20/D18-local/${fixture.name}): exact rejection/${fixture.expected}: $errors",
                fixture.expected in errors)
            if (fixture.name == "04-new-observer" || fixture.name == "05-new-installer") {
                assertTrue("contract(D20/D18-local/${fixture.name}): discovery also rejects a new path", "test-path-set" in errors)
            }
            println("D20/D18-local negative=${fixture.name} expected=${fixture.expected} actual=$errors")
        }
    }

    /** Full changed-caller boundary; legacy37 and D18-local1/23 retain their own methods. */
    @Test fun d20_changedTestCallersAreExact() {
        val baseline = S64cD20CallerOverlay.load()
        assertEquals("precondition(D20/full): exact independently approved baseline", emptyList<String>(),
            S64cD20CallerOverlay.errors(baseline))
        val approved = Json.parseToJsonElement(baseline.raw).jsonObject
        println("D20/full positive=1 callers=" + baseline.sources.size + " baseline=" + baseline.baseline.size +
            " paths=" + baseline.paths.size + " stages=" + approved.getValue("stage_chain").jsonArray.size +
            " sites=" + approved.getValue("sites").jsonArray.size)
        val fixtures = S64cD20CallerOverlay.negatives()
        assertEquals("contract(D20/full): independent negative count", 14, fixtures.size)
        assertEquals("contract(D20/full): unique negative names", fixtures.size, fixtures.map { it.name }.toSet().size)
        for (fixture in fixtures) {
            assertEquals("precondition(D20/full/${fixture.name}): GREEN same-validator baseline",
                emptyList<String>(), S64cD20CallerOverlay.errors(baseline))
            val altered = fixture.alter(baseline)
            assertTrue("precondition(D20/full/${fixture.name}): altered independent input",
                S64cD20CallerOverlay.differs(baseline, altered))
            val errors = S64cD20CallerOverlay.errors(altered)
            assertTrue("contract(D20/full/${fixture.name}): exact rejection/${fixture.expected}: $errors",
                fixture.expected in errors)
            println("D20/full negative=${fixture.name} expected=${fixture.expected} actual=${JsonArray(errors.map { JsonPrimitive(it) })}")
        }
    }

    /** The same actual-input validator serves the preserved positives and the independent negatives. */
    /** Internal so the post-S6 contract can call one branch alone (s6delta_review.codex.r1.md R1). */
    internal fun assertActual(sub: String, inventory: JsonObject, delta: S64bFixtureDelta.Delta, actual: Map<String, ByteArray>) {
        val expected = inventory.getValue("source_files").jsonObject
        // Post-S6 (user decision s6freeze A): history checks read exactly approved bytes back as history; others stay as they are.
        val postS6 = PostS6ApprovedDelta.ledger()
        assertEquals("contract(D20): approved post-S6 changes are exactly present", emptyList<String>(),
            PostS6ApprovedDelta.actualErrors(postS6, actual))
        val projected = PostS6ApprovedDelta.project(actual.mapValues { sha(it.value) }, postS6)
        when (sub) {
            "source" -> {
                assertEquals("contract(D20): source/exact frozen paths plus the 4b added journal and approved post-S6 additions",
                    expected.keys + S64bFixtureDelta.ADDED + postS6.added,actual.keys)
                for (path in actual.keys) {
                    val file = File(path)
                    assertTrue("contract(D20): source/no source aliases or special files/$path",
                        java.nio.file.Files.isRegularFile(file.toPath(), java.nio.file.LinkOption.NOFOLLOW_LINKS) &&
                            file.canonicalFile == file.absoluteFile.normalize())
                }
            }
            "protected337", "protected349" -> {
                assertEquals("contract(D20): $sub/frozen protected count", if (sub == "protected337") 337 else 349,
                    inventory.getValue(sub).jsonObject.getValue("protected").jsonObject.size)
                assertEquals("contract(D20): $sub/exact added protection", setOf("src/s5Benchmark/java/com/jay/fxi/s5fixture/S5PurityJournal.kt"), S64bFixtureDelta.ADDED)
                for ((path,hash) in inventory.getValue(sub).jsonObject.getValue("protected").jsonObject) {
                    val want = if (path in S64bFixtureDelta.CHANGED) delta.changedTo(path) else hash.jsonPrimitive.content
                    assertEquals("contract(D20): $sub/$path/raw HEAD bytes or the agreed 4b delta",want,projected[path])
                }
                for (path in S64bFixtureDelta.ADDED)
                    assertEquals("contract(D20): $sub/$path/the added journal is protected at its agreed bytes",delta.added(path),actual[path]?.let(::sha))
            }
            "product-base" -> {
                for ((path,hash) in delta.productBase()) assertEquals("contract(D20): product-base/$path/bytes equal the 4b base",hash,projected[path])
                assertEquals("contract(D20): product-base/covers every frozen path outside the delta",expected.keys - S64bFixtureDelta.CHANGED,delta.productBase().keys)
            }
            else -> error("unregistered actual validator $sub")
        }
    }

    private fun constructorParameters(text: String): List<String> = Regex("""\bconstructor\s*\(|\bclass\s+TopicSessionCoordinator\s*\(""").findAll(text).map { head ->
        var depth = 1; var end = head.range.last + 1; val start = end
        while (depth > 0 && end < text.length) { when (text[end++]) { '(' -> depth++; ')' -> depth-- } }
        check(depth == 0) { "precondition(D20/compile-constructors): constructor closes" }
        text.substring(start,end-1).replace(Regex("""\s+"""),"").trimEnd(',')
    }.toList()
    @Suppress("unused")
    private fun compileFactoryConstructors(tokenProvider: AuthTokenProvider, orders: AccessOrderSequence,
        fences: AuthFenceStream, recoveries: AuthCredentialRecoveryStream, coordinator: PremiumAccessCoordinator,
        bootstrapService: TopicSnapshotBootstrapService, decoder: TopicFrameDecoder, tabs: FreeTabStore,
        json: Json, lastKnown: TopicLastKnownStore, authority: KrxSendReadAuthority, endpoints: ServerEndpoints,
        sharedSwitch: KrxContestSwitch): Pair<TopicRuntimeFactory, TopicRuntimeFactory> =
        TopicRuntimeFactory(tokenProvider, orders, fences, recoveries, coordinator, bootstrapService, decoder, tabs, json,
            lastKnown, authority, endpoints) to
        TopicRuntimeFactory(tokenProvider, orders, fences, recoveries, coordinator, bootstrapService, decoder, tabs, json,
            lastKnown, authority, endpoints, sharedSwitch)

    @Suppress("unused")
    private fun compileTscTrailingLambda(scope: kotlinx.coroutines.CoroutineScope, clock: TopicCommandClock,
        connect: (Long) -> TopicTransport, credentials: TopicCommandCredentials, orders: AccessOrderSequence,
        authority: TopicUseAuthority, bootstrap: suspend (AuthIdentityFence, String, () -> Boolean) -> TopicSnapshotOutcome,
        store: com.jay.fxi.domain.model.TopicSubscriptionStateStore,
        encode: (com.jay.fxi.data.remote.dto.TopicSubscribeRequest) -> String, newId: () -> String,
        jitter: () -> Double, liveIdentity: () -> AuthIdentityFence?): TopicSessionCoordinator =
        TopicSessionCoordinator(scope, clock, connect, credentials, orders, authority, bootstrap, store, encode, newId, jitter, liveIdentity) { 1_000_000L }

    companion object {
        internal fun resource(name: String): JsonElement {
            val stream = S6KrxReagreementContractTest::class.java.classLoader.getResourceAsStream("krx/s64a/$name")
            assertNotNull("precondition(D20/resource): krx/s64a/$name exists", stream)
            return stream!!.bufferedReader(Charsets.UTF_8).use { Json.parseToJsonElement(it.readText()) }
        }
        internal fun sha(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
    }
}

/** S6-4b-2 cumulative D20 stage 2; frozen inventory and the preserved stage1 revision remain immutable. */
internal object S64bFixtureDelta {
    private const val DIR = "src/s5Benchmark/java/com/jay/fxi/s5fixture/"
    const val MODULES = DIR + "S5FixtureModules.kt"
    val STAGE1_CHANGED = setOf(DIR + "S5FixtureRoutes.kt", DIR + "S5FixtureServer.kt")
    val CHANGED = STAGE1_CHANGED + MODULES
    val ADDED = setOf(DIR + "S5PurityJournal.kt")
    private val HEX = Regex("^[0-9a-f]{64}$")

    class Delta(val json: JsonObject, val raw: String = json.toString()) {
        fun changedTo(path: String) = json.getValue("changed").jsonObject.getValue(path).jsonObject.getValue("to").jsonPrimitive.content
        fun added(path: String) = json.getValue("added").jsonObject.getValue(path).jsonPrimitive.content
        fun productBase(): Map<String, String> = json.getValue("product_base").jsonObject.mapValues { it.value.jsonPrimitive.content }
    }

    fun load(): Delta {
        val stream = S64bFixtureDelta::class.java.classLoader.getResourceAsStream("krx/s64b/fixture_delta.json")
        assertNotNull("precondition(D20/delta): krx/s64b/fixture_delta.json exists", stream)
        val raw = stream!!.bufferedReader(Charsets.UTF_8).use { it.readText() }
        return Delta(Json.parseToJsonElement(raw).jsonObject, raw)
    }

    fun stage1(): Delta {
        val stream = S64bFixtureDelta::class.java.classLoader.getResourceAsStream("krx/s64b/fixture_delta.stage1.json")
        assertNotNull("precondition(D20/stage1): approved original preserved", stream)
        val raw = stream!!.bufferedReader(Charsets.UTF_8).use { it.readText() }
        return Delta(Json.parseToJsonElement(raw).jsonObject, raw)
    }

    fun inventoryBytes(): ByteArray {
        val stream = S64bFixtureDelta::class.java.classLoader.getResourceAsStream("krx/s64a/source_inventory.json")
        assertNotNull("precondition(D20/delta): frozen inventory exists", stream)
        return stream!!.use { it.readBytes() }
    }

    /** Only an exact approved 4b to hash is projected back to its frozen from hash for legacy fingerprints. */
    fun normalizeForLegacyFingerprint(actualHashes: Map<String, String>): Map<String, String> {
        val frozenBytes = inventoryBytes()
        val frozen = Json.parseToJsonElement(frozenBytes.toString(Charsets.UTF_8)).jsonObject
        val delta = load()
        assertEquals("precondition(S64b/legacy-fingerprint): delta base, exact paths and from match the frozen inventory",
            emptyList<String>(), errors(frozenBytes, frozen, delta.json))
        assertTrue("contract(S64b/legacy-fingerprint): added journal exists", ADDED.all { it in actualHashes })
        // Omit only the exact approved added bytes from the historical fingerprint.
        // A missing/altered journal stays visible to the independent actual/protection checks.
        return actualHashes.filterNot { (path, hash) -> path in ADDED && hash == delta.added(path) }
            .mapValues { (path, actualHash) ->
            if (path in CHANGED && actualHash == delta.changedTo(path))
                delta.json.getValue("changed").jsonObject.getValue(path).jsonObject.getValue("from").jsonPrimitive.content
            else actualHash
        }
    }

    private fun normalized(path: String) = path.isNotEmpty() && !path.startsWith("/") && '\\' !in path &&
        path.split('/').none { it.isEmpty() || it == "." || it == ".." }

    /** Error codes, empty when the delta is exactly the agreed shape. */
    fun errors(inventoryBytes: ByteArray, inventory: JsonObject, delta: JsonObject, stage1: Boolean = false): List<String> {
        val out = mutableListOf<String>()
        if (delta.keys != setOf("schema", "note", "base", "changed", "added", "product_base")) out += "keys ${delta.keys}"
        if (delta["schema"]?.jsonPrimitive?.content != "1") out += "schema"
        if (delta["base"]?.jsonPrimitive?.content != S6KrxReagreementContractTest.sha(inventoryBytes)) out += "base"
        val frozen = inventory.getValue("source_files").jsonObject
        val changed = delta["changed"]?.jsonObject ?: JsonObject(emptyMap())
        val added = delta["added"]?.jsonObject ?: JsonObject(emptyMap())
        for (path in changed.keys + added.keys) if (!normalized(path)) out += "path-form $path"
        if (changed.keys != if (stage1) STAGE1_CHANGED else CHANGED) out += "changed-keys ${changed.keys}"
        if (added.keys != if (stage1) emptySet<String>() else ADDED) out += "added-keys ${added.keys}"
        if ((changed.keys intersect added.keys).isNotEmpty()) out += "overlap ${changed.keys intersect added.keys}"
        for (path in added.keys) if (path in frozen) out += "added-existing $path"
        for ((path, entry) in changed) {
            val e = entry.jsonObject
            if (e.keys != setOf("from", "to")) out += "changed-entry $path"
            if (e["from"]?.jsonPrimitive?.content != frozen[path]?.jsonPrimitive?.content) out += "from $path"
            if (e["to"]?.jsonPrimitive?.content?.matches(HEX) != true) out += "hash-form $path"
        }
        for ((path, hash) in added) if (!hash.jsonPrimitive.content.matches(HEX)) out += "hash-form $path"
        return out
    }

    /** Scan raw object member names before converting this validator input to JsonObject. */
    fun rawErrors(inventoryBytes: ByteArray, inventory: JsonObject, raw: String): List<String> = try {
        val duplicates = RawKeys(raw).scan()
        if (duplicates.isNotEmpty()) duplicates.map { "duplicate-key $it" }
        else errors(inventoryBytes, inventory, Json.parseToJsonElement(raw).jsonObject)
    } catch (invalid: IllegalArgumentException) {
        listOf("raw-json ${invalid.message}")
    }

    internal class RawKeys(private val raw: String) {
        private var at = 0
        private val duplicates = mutableListOf<String>()
        private fun space() { while (at < raw.length && raw[at] in " \t\r\n") at++ }
        private fun take(c: Char): Boolean {
            space()
            if (at >= raw.length || raw[at] != c) return false
            at++
            return true
        }
        private fun string(): String {
            space()
            val start = at
            require(at < raw.length && raw[at++] == '"') { "object key/string expected" }
            while (at < raw.length) {
                when (raw[at++]) {
                    '\\' -> { require(at < raw.length); at++ }
                    '"' -> return Json.parseToJsonElement(raw.substring(start, at)).jsonPrimitive.content
                }
            }
            throw IllegalArgumentException("unterminated string")
        }
        private fun value() {
            space()
            require(at < raw.length) { "value expected" }
            when (raw[at]) {
                '{' -> {
                    at++
                    val keys = mutableSetOf<String>()
                    if (take('}')) return
                    do {
                        val key = string()
                        if (!keys.add(key)) duplicates += key
                        require(take(':')) { "colon expected" }
                        value()
                        if (take('}')) return
                    } while (take(','))
                    throw IllegalArgumentException("object delimiter expected")
                }
                '[' -> {
                    at++
                    if (take(']')) return
                    do { value(); if (take(']')) return } while (take(','))
                    throw IllegalArgumentException("array delimiter expected")
                }
                '"' -> { string() }
                else -> {
                    val start = at
                    while (at < raw.length && raw[at] !in ",]} \t\r\n") at++
                    require(at > start) { "scalar expected" }
                    val scalar = Json.parseToJsonElement(raw.substring(start, at))
                    require(scalar is JsonPrimitive) { "scalar expected" }
                }
            }
        }
        fun scan(): List<String> {
            value(); space()
            require(at == raw.length) { "trailing raw JSON" }
            return duplicates
        }
    }

    /** The altered delta for one negative and the error code the validator must report for it. */
    fun negative(sub: String, delta: JsonObject, inventory: JsonObject): Pair<JsonObject, String> {
        fun with(key: String, value: JsonObject) = JsonObject(delta + (key to value))
        val changed = delta.getValue("changed").jsonObject
        val added = delta.getValue("added").jsonObject
        val anyChanged = changed.values.first()
        val existing = inventory.getValue("source_files").jsonObject.keys.first { it.startsWith("src/main/") }
        val anyHash = JsonPrimitive("0".repeat(64))
        return when (sub) {
            "delta-fifth-file" -> with("changed", JsonObject(changed + (DIR + "S5FixtureIdentity.kt" to anyChanged))) to "changed-keys"
            "delta-outside" -> with("added", JsonObject(added + ("src/s5Benchmark/java/com/jay/fxi/Other.kt" to anyHash))) to "added-keys"
            "delta-traversal" -> with("added", JsonObject(mapOf("src/s5Benchmark/java/com/jay/fxi/s5fixture/../../../../main/X.kt" to anyHash))) to "path-form"
            "delta-overlap" -> with("added", JsonObject(added + (CHANGED.first() to anyHash))) to "overlap"
            "delta-main" -> with("changed", JsonObject(changed + (existing to anyChanged))) to "changed-keys"
            "delta-from-forged" -> with("changed", JsonObject(changed.mapValues { (path, e) ->
                if (path == CHANGED.first()) JsonObject(e.jsonObject + ("from" to JsonPrimitive("f".repeat(64)))) else e })) to "from"
            "delta-added-existing" -> with("added", JsonObject(added + (existing to anyHash))) to "added-existing"
            "delta-stage1-modules" -> with("changed", JsonObject(changed + (DIR + "S5FixtureModules.kt" to anyChanged))) to "changed-keys"
            "delta-stage1-journal" -> with("added", JsonObject(added + (DIR + "S5PurityJournal.kt" to anyHash))) to "added-keys"
            "delta-base" -> JsonObject(delta + ("base" to JsonPrimitive("e".repeat(64)))) to "base"
            else -> error("unregistered D20 delta negative $sub")
        }
    }
}

/**
 * A frozen local overlay, independent of the 4b deltas. All accepted bytes and regions are
 * approval inputs below; no expectation is derived from a file at validation time.
 * This is an exact-byte allowlist, not a Kotlin resolver. Any unapproved spelling, including
 * aliases, function references and forwarding, is rejected even when its semantics are unknown.
 * Existing non-overlay test bytes remain outside this local claim; only their path set is frozen.
 */
internal object S64cD18CallerOverlay {
    const val D18 = "app/src/test/java/com/jay/fxi/budget/S64cI1D18.kt"
    const val PGCAT = "app/src/test/java/com/jay/fxi/budget/PremiumGraphCutoverAcceptanceTest.kt"
    const val UNIT = "app/src/test/java/com/jay/fxi/budget/S64cI1D18EvidenceTest.kt"
    const val RESOURCE = "krx/s64c/d18_evidence_callers.s1051.r1.json"
    private const val NEW = "app/src/test/java/com/jay/fxi/budget/UnapprovedD18.kt"
    private const val approvedRawSha = "b62cfef2b7cc7bb11a4fb0804b944461861c3e27d1ab1ede17a78e686fc4ec50"
    private const val approvedPathSha = "8295dd6410d02d164298224b04f937422fd233ff0ae263355df69dc5bc892061"
    private val approvedFrom = mapOf(
        PGCAT to "407a31e0a5c68b49e32722b7e3c4c40984ecf9d20abb5c2eaa46fe4adfdd0576"
    )
    private val approvedTo = mapOf(
        PGCAT to "a09a2339398551e9865365e1663233a0939ec9705bec8b0d22dbd8bc7bcc0773",
        D18 to "f32c0a1c2bbbd32bbcd6c8de472c6b412e1a4fa092133cae6341cdb75ce3e409",
        UNIT to "da9f81c264a305c4ecaae83ea0487f18a30615bddaee64d5ed3d40d14b4ea1b5",
        "app/src/test/java/com/jay/fxi/budget/S64cA2.kt" to "38fc2ecc26ec86c941a13801ea78779adc7de336d183850831fcb25b5db73a99",
        "app/src/test/java/com/jay/fxi/budget/S64cA2MeasurementTest.kt" to "87ae25233138235dbb3a0cd88efc0bea4ca44929b6f0f0fe970f32ead2e82aa6",
        "app/src/test/java/com/jay/fxi/budget/S64cA2StructureTest.kt" to "e54660333e02464e83ad406eacbc31d0ab757d41c6bdd96f2f954baf8ea629be"
    )
    private val approvedSites = Json.parseToJsonElement("""[{"path":"app/src/test/java/com/jay/fxi/budget/S64cI1D18.kt","symbol":"S64cI1D18.readMain","enclosing":"cycle","receiver":"callback","count":1,"begin":"    private suspend fun cycle(): Cycle {","end":"    private fun reject(","code":"read(\"first\") { readMain() }","region_sha256":"e06c20fe8de06509024f9d0e2870574b3db12cc87126da1b68038df247149fc6"},{"path":"app/src/test/java/com/jay/fxi/budget/S64cI1D18.kt","symbol":"S64cI1D18.readExternal","enclosing":"cycle","receiver":"callback","count":1,"begin":"    private suspend fun cycle(): Cycle {","end":"    private fun reject(","code":"read(\"outside\") { readExternal() }","region_sha256":"e06c20fe8de06509024f9d0e2870574b3db12cc87126da1b68038df247149fc6"},{"path":"app/src/test/java/com/jay/fxi/budget/S64cI1D18.kt","symbol":"S64cI1D18.readMain","enclosing":"cycle","receiver":"callback","count":1,"begin":"    private suspend fun cycle(): Cycle {","end":"    private fun reject(","code":"read(\"second\") { readMain() }","region_sha256":"e06c20fe8de06509024f9d0e2870574b3db12cc87126da1b68038df247149fc6"},{"path":"app/src/test/java/com/jay/fxi/budget/S64cI1D18.kt","symbol":"S64cI1D18.readExternal","enclosing":"cycle","receiver":"callback","count":1,"begin":"    private suspend fun cycle(): Cycle {","end":"    private fun reject(","code":"read(\"last\") { readExternal() }","region_sha256":"e06c20fe8de06509024f9d0e2870574b3db12cc87126da1b68038df247149fc6"},{"path":"app/src/test/java/com/jay/fxi/budget/S64cI1D18.kt","symbol":"S64cI1D18.nanoTime","enclosing":"cycle","receiver":"callback","count":1,"begin":"    private suspend fun cycle(): Cycle {","end":"    private fun reject(","code":"read(\"nanoTime\") { nanoTime() }","region_sha256":"e06c20fe8de06509024f9d0e2870574b3db12cc87126da1b68038df247149fc6"},{"path":"app/src/test/java/com/jay/fxi/budget/S64cI1D18.kt","symbol":"S64cI1D18.nanoTime","enclosing":"run/settle","receiver":"callback","count":1,"begin":"    suspend fun run(lifecycleLine: (() -> String)? = null) {","end":"    private fun dump() {","code":"read(\"settle-nanoTime\") { nanoTime() }","region_sha256":"220859f69c21ee0e247365f80fc6690f1d4ac91a0c0cd71330fd6d21b494457e"},{"path":"app/src/test/java/com/jay/fxi/budget/S64cI1D18.kt","symbol":"S64cI1D18.nanoTime","enclosing":"run/quiet","receiver":"callback","count":1,"begin":"    suspend fun run(lifecycleLine: (() -> String)? = null) {","end":"    private fun dump() {","code":"read(\"quiet-nanoTime\") { nanoTime() }","region_sha256":"220859f69c21ee0e247365f80fc6690f1d4ac91a0c0cd71330fd6d21b494457e"},{"path":"app/src/test/java/com/jay/fxi/budget/S64cI1D18.kt","symbol":"S64cI1D18.evidenceNanoTime","enclosing":"stamp","receiver":"callback","count":1,"begin":"    private fun stamp(stage: String): Long? = try {","end":"    // inline lambda","code":"evidenceNanoTime()","region_sha256":"80baa76089a54675911c364210b46e92b260834cfff62ff5feb5a99ab9a6cdbf"},{"path":"app/src/test/java/com/jay/fxi/budget/S64cI1D18.kt","symbol":"S64cI1D18.emitLine","enclosing":"emit","receiver":"callback","count":1,"begin":"    private fun emit(label: String, format: () -> String) {","end":"    private val ids","code":"emitLine(format())","region_sha256":"2a65e7a667f1106efebfbb4d7e333b6352fc49befe493f35911e6084edc18794"},{"path":"app/src/test/java/com/jay/fxi/budget/S64cI1D18.kt","symbol":"S64cI1D18.lifecycleLine","enclosing":"run/finally","receiver":"emit","count":1,"begin":"    suspend fun run(lifecycleLine: (() -> String)? = null) {","end":"    private fun dump() {","code":"if (lifecycleLine != null) emit(\"lifecycle\", lifecycleLine)","region_sha256":"220859f69c21ee0e247365f80fc6690f1d4ac91a0c0cd71330fd6d21b494457e"},{"path":"app/src/test/java/com/jay/fxi/budget/PremiumGraphCutoverAcceptanceTest.kt","symbol":"com.jay.fxi.budget.S64cI1D18.<init>","enclosing":"S6BetaOnRig.s64cD18Prelude","receiver":"constructor","count":1,"begin":"    private suspend fun S6BetaOnRig.s64cD18Prelude(row: String, deadline: Long) {","end":"    // S64C-I1 END","code":"S64cI1D18(row, t0, drow, ::read, ::external)","region_sha256":"c15cce448f397667983a96dab93f99fbf5ef6ddcc4c9bab1363160c5be495bef"},{"path":"app/src/test/java/com/jay/fxi/budget/PremiumGraphCutoverAcceptanceTest.kt","symbol":"com.jay.fxi.budget.S64cI1D18.run","enclosing":"S6BetaOnRig.s64cD18Prelude","receiver":"observation","count":1,"begin":"    private suspend fun S6BetaOnRig.s64cD18Prelude(row: String, deadline: Long) {","end":"    // S64C-I1 END","code":"observation.run { \"S64C-I1 D18 row=\u0024row lifecycle=\u0024{sends.timeline()}\" }","region_sha256":"c15cce448f397667983a96dab93f99fbf5ef6ddcc4c9bab1363160c5be495bef"},{"path":"app/src/test/java/com/jay/fxi/budget/PremiumGraphCutoverAcceptanceTest.kt","symbol":"com.jay.fxi.budget.S64cI1D18.MainRead.<init>","enclosing":"s64cD18Prelude/read","receiver":"constructor","count":1,"begin":"    private suspend fun S6BetaOnRig.s64cD18Prelude(row: String, deadline: Long) {","end":"    // S64C-I1 END","code":"S64cI1D18.MainRead(a, System.nanoTime(), source, context, key, entry.online200At, demand, tabsCopy, budgets)","region_sha256":"c15cce448f397667983a96dab93f99fbf5ef6ddcc4c9bab1363160c5be495bef"},{"path":"app/src/test/java/com/jay/fxi/budget/PremiumGraphCutoverAcceptanceTest.kt","symbol":"com.jay.fxi.budget.S64cI1D18.ExternalRead.<init>","enclosing":"s64cD18Prelude/external","receiver":"constructor","count":1,"begin":"    private suspend fun S6BetaOnRig.s64cD18Prelude(row: String, deadline: Long) {","end":"    // S64C-I1 END","code":"S64cI1D18.ExternalRead(fence, lifetime, exchanges.map { it to it.bodyEnd })","region_sha256":"c15cce448f397667983a96dab93f99fbf5ef6ddcc4c9bab1363160c5be495bef"},{"path":"app/src/test/java/com/jay/fxi/budget/S64cI1D18EvidenceTest.kt","symbol":"com.jay.fxi.budget.S64cI1D18.<init>","enclosing":"Fixture.execute","receiver":"constructor","count":1,"begin":"        suspend fun execute(): Throwable? {","end":"    private fun assertValues(","code":"S64cI1D18(\"C04\", t0, deadline,","region_sha256":"67dbd23498a01a89ab6ffbe308c614ff176b89e6c90d609cdf0ccb16397b65fa"},{"path":"app/src/test/java/com/jay/fxi/budget/S64cI1D18EvidenceTest.kt","symbol":"com.jay.fxi.budget.S64cI1D18.run","enclosing":"Fixture.execute","receiver":"observation","count":1,"begin":"        suspend fun execute(): Throwable? {","end":"    private fun assertValues(","code":"observation.run {","region_sha256":"67dbd23498a01a89ab6ffbe308c614ff176b89e6c90d609cdf0ccb16397b65fa"},{"path":"app/src/test/java/com/jay/fxi/budget/S64cI1D18EvidenceTest.kt","symbol":"com.jay.fxi.budget.S64cI1D18.MainRead.<init>","enclosing":"Fixture.execute/readMain","receiver":"constructor","count":1,"begin":"        suspend fun execute(): Throwable? {","end":"    private fun assertValues(","code":"S64cI1D18.MainRead(now, now, source, context, key,","region_sha256":"67dbd23498a01a89ab6ffbe308c614ff176b89e6c90d609cdf0ccb16397b65fa"},{"path":"app/src/test/java/com/jay/fxi/budget/S64cI1D18EvidenceTest.kt","symbol":"com.jay.fxi.budget.S64cI1D18.ExternalRead.<init>","enclosing":"Fixture.execute/readExternal","receiver":"constructor","count":1,"begin":"        suspend fun execute(): Throwable? {","end":"    private fun assertValues(","code":"S64cI1D18.ExternalRead(fence, lifetime, listOf(one to one.bodyEnd, two to two.bodyEnd))","region_sha256":"67dbd23498a01a89ab6ffbe308c614ff176b89e6c90d609cdf0ccb16397b65fa"},{"path":"app/src/test/java/com/jay/fxi/budget/S64cI1D18EvidenceTest.kt","symbol":"com.jay.fxi.data.graph.GraphRequestSource.<init>","enclosing":"Fixture/init","receiver":"constructor","count":1,"begin":"    private class Fixture(private val scope: TestScope) {","end":"        private fun called(stage: String) {","code":"GraphRequestSource(fence, lifetime)","region_sha256":"5cd15f2e78efec82b41658ded2c363e14c29e554d8df4b8db692af797ea6e176"},{"path":"app/src/test/java/com/jay/fxi/budget/S64cI1D18EvidenceTest.kt","symbol":"com.jay.fxi.budget.SendRecorder.Exchange.endBody","enclosing":"Fixture/init/one","receiver":"it","count":1,"begin":"    private class Fixture(private val scope: TestScope) {","end":"        private fun called(stage: String) {","code":"SendRecorder.Exchange(0L, \"/fixture/one\", emptyMap(), \"api\").also { it.endBody(7L) }","region_sha256":"5cd15f2e78efec82b41658ded2c363e14c29e554d8df4b8db692af797ea6e176"},{"path":"app/src/test/java/com/jay/fxi/budget/S64cI1D18EvidenceTest.kt","symbol":"com.jay.fxi.budget.SendRecorder.Exchange.endBody","enclosing":"Fixture/init/two","receiver":"it","count":1,"begin":"    private class Fixture(private val scope: TestScope) {","end":"        private fun called(stage: String) {","code":"SendRecorder.Exchange(0L, \"/fixture/two\", emptyMap(), \"api\").also { it.endBody(9L) }","region_sha256":"5cd15f2e78efec82b41658ded2c363e14c29e554d8df4b8db692af797ea6e176"},{"path":"app/src/test/java/com/jay/fxi/budget/S64cI1D18.kt","symbol":"onA2Cycle?.invoke","enclosing":"private suspend fun cycle(): Cycle {","receiver":"A2","count":1,"begin":"    private suspend fun cycle(): Cycle {","end":"    private fun reject(","code":"onA2Cycle?.invoke(cycles.size, it)","region_sha256":"e06c20fe8de06509024f9d0e2870574b3db12cc87126da1b68038df247149fc6"},{"path":"app/src/test/java/com/jay/fxi/budget/PremiumGraphCutoverAcceptanceTest.kt","symbol":"a2?.sample","enclosing":"private suspend fun S6BetaOnRig.s64cD18Prelude(row: String, deadline: Long) {","receiver":"A2","count":1,"begin":"    private suspend fun S6BetaOnRig.s64cD18Prelude(row: String, deadline: Long) {","end":"    // S64C-I1 END","code":"a2?.sample(assembly, coordinator.accessSnapshot, graph())","region_sha256":"c15cce448f397667983a96dab93f99fbf5ef6ddcc4c9bab1363160c5be495bef"},{"path":"app/src/test/java/com/jay/fxi/budget/PremiumGraphCutoverAcceptanceTest.kt","symbol":"probe.audit","enclosing":"private suspend fun S6BetaOnRig.s64cD18Prelude(row: String, deadline: Long) {","receiver":"A2","count":1,"begin":"    private suspend fun S6BetaOnRig.s64cD18Prelude(row: String, deadline: Long) {","end":"    // S64C-I1 END","code":"probe.audit(observation, first, assembly, coordinator.accessSnapshot, graph())","region_sha256":"c15cce448f397667983a96dab93f99fbf5ef6ddcc4c9bab1363160c5be495bef"},{"path":"app/src/test/java/com/jay/fxi/budget/S64cA2.kt","symbol":"a.krxGraphIngress.topicUnavailable","enclosing":"fun sent(","receiver":"A2","count":1,"begin":"    fun sent(","end":"    fun ready(","code":"a.krxGraphIngress.topicUnavailable(stamp.scope)","region_sha256":"adf0c419d5b2dd51d3f21ea6cd93a2950757d6430f3cea1695302592fd1450b0"},{"path":"app/src/test/java/com/jay/fxi/budget/S64cA2.kt","symbol":"a.coordinator.onRefreshRequested","enclosing":"fun force(","receiver":"A2","count":1,"begin":"    fun force(","end":"    fun complete(","code":"a.coordinator.onRefreshRequested(force = true)","region_sha256":"8da1a0275230badb93a39509d879789c562665b746f1802ef5679b5e1a717460"},{"path":"app/src/test/java/com/jay/fxi/budget/S64cA2.kt","symbol":"gates[1].countDown","enclosing":"fun complete(","receiver":"A2","count":1,"begin":"    fun complete(","end":"    fun sample(","code":"gates[1].countDown()","region_sha256":"b035547bd8af2226301dc9db081c0b94d78beb943bcb52214e9a5e1e94fce32b"},{"path":"app/src/test/java/com/jay/fxi/budget/S64cA2MeasurementTest.kt","symbol":"PremiumGraphCutoverAcceptanceTest","enclosing":"@Test fun fresh()","receiver":"A2","count":1,"begin":"    @Test fun fresh()","end":"internal object S64cA2Selection","code":"PremiumGraphCutoverAcceptanceTest().runA2(S64cA2(row, variant))","region_sha256":"b1b6af1d66726b95e42cd8479d6357628341c6bfcb9b1de5efba15fcc6d73082"}]""").jsonArray

    data class Input(val raw: String, val sources: Map<String, ByteArray>, val paths: Set<String>)
    data class Negative(val name: String, val expected: String, val alter: (Input) -> Input)

    private fun sha(bytes: ByteArray) = S6KrxReagreementContractTest.sha(bytes)
    private fun normalized(path: String) = path.isNotEmpty() && !path.startsWith('/') && '\\' !in path &&
        path.split('/').none { it.isEmpty() || it == "." || it == ".." }
    private fun compact(text: String) = text.filterNot { it.isWhitespace() }
    private fun occurrences(text: String, token: String): Int {
        require(token.isNotEmpty())
        var at = 0
        var total = 0
        while (true) {
            val next = text.indexOf(token, at)
            if (next < 0) return total
            total++
            at = next + token.length
        }
    }

    private fun file(path: String): File = if (File("src/test/java").isDirectory)
        File(path.removePrefix("app/")) else File(path)

    private fun regular(file: File) {
        require(java.nio.file.Files.isRegularFile(file.toPath(), java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
            "precondition(D20/D18-local): regular source required"
        }
        require(file.canonicalFile == file.absoluteFile.normalize()) {
            "precondition(D20/D18-local): canonical source required"
        }
    }

    fun load(): Input {
        val stream = S64cD18CallerOverlay::class.java.classLoader.getResourceAsStream(RESOURCE)
        requireNotNull(stream) { "precondition(D20/D18-local): overlay resource exists" }
        val raw = stream.bufferedReader(Charsets.UTF_8).use { it.readText() }
        val sources = approvedTo.keys.associateWith { path ->
            val source = file(path)
            regular(source)
            source.readBytes()
        }
        val root = file("app/src/test/java")
        require(root.isDirectory) { "precondition(D20/D18-local): test root exists" }
        // Names only: this does not inspect or grant approval to other existing test bytes.
        val paths = root.walkTopDown().onEnter { directory ->
            require(!java.nio.file.Files.isSymbolicLink(directory.toPath())) {
                "precondition(D20/D18-local): symlink directory forbidden"
            }
            true
        }.filter { it.isFile && it.extension == "kt" }.map { source ->
            regular(source)
            "app/src/test/java/" + source.relativeTo(root).invariantSeparatorsPath
        }.toSet()
        return Input(raw, sources, paths)
    }

    /** Same validator for the actual positive, every negative's premise, and every altered input. */
    fun errors(input: Input): List<String> {
        val out = mutableListOf<String>()
        if (sha(input.raw.toByteArray(Charsets.UTF_8)) != approvedRawSha) out += "raw-hash"
        val json = try {
            val duplicates = RawMembers(input.raw).scan()
            if (duplicates.isNotEmpty()) out += "duplicate-key"
            Json.parseToJsonElement(input.raw).jsonObject
        } catch (invalid: IllegalArgumentException) {
            out += "raw-json/${invalid.javaClass.simpleName}"
            return out
        }
        try {
            if (json.keys != setOf("schema", "scope", "changed", "added", "test_paths_sha256", "sites")) out += "keys"
            if (json["schema"]?.jsonPrimitive?.content != "1") out += "schema"
            if (json["scope"]?.jsonPrimitive?.content != "D18-local-only") out += "scope"
            val changed = json.getValue("changed").jsonObject
            val added = json.getValue("added").jsonObject
            if (changed.keys != setOf(PGCAT)) out += "changed-keys"
            if (added.keys != setOf(D18, UNIT, "app/src/test/java/com/jay/fxi/budget/S64cA2.kt", "app/src/test/java/com/jay/fxi/budget/S64cA2MeasurementTest.kt", "app/src/test/java/com/jay/fxi/budget/S64cA2StructureTest.kt")) out += "added-keys"
            if ((changed.keys intersect added.keys).isNotEmpty()) out += "overlap"
            for ((section, entries) in listOf("changed" to changed, "added" to added)) for ((path, element) in entries) {
                if (!normalized(path)) out += "path-form"
                if (section == "added" && path in approvedFrom) out += "added-existing"
                val entry = element.jsonObject
                if (entry.keys != setOf("from", "to")) out += "entry-keys"
                val from = entry["from"]?.jsonPrimitive?.content
                val to = entry["to"]?.jsonPrimitive?.content
                val expectedFrom = if (path in setOf(D18, UNIT, "app/src/test/java/com/jay/fxi/budget/S64cA2.kt", "app/src/test/java/com/jay/fxi/budget/S64cA2MeasurementTest.kt", "app/src/test/java/com/jay/fxi/budget/S64cA2StructureTest.kt") && section == "added") "ABSENT" else approvedFrom[path]
                if (from != expectedFrom || expectedFrom == null) out += "from"
                if (to != approvedTo[path]) out += "to-not-approved"
                if (to != input.sources[path]?.let(::sha)) out += "source-to"
            }
            if (json["sites"]?.jsonArray != approvedSites) out += "site-manifest"
            if (json["test_paths_sha256"]?.jsonPrimitive?.content != approvedPathSha) out += "path-manifest"
        } catch (invalid: IllegalArgumentException) { out += "manifest-shape" }
          catch (invalid: NoSuchElementException) { out += "manifest-missing" }
          catch (invalid: IllegalStateException) { out += "manifest-type" }
        if (input.sources.keys != approvedTo.keys) out += "source-keys"
        if (input.paths.any { !normalized(it) }) out += "path-form"
        if (!input.paths.containsAll(approvedTo.keys)) out += "path-missing"
        val pathBytes = (input.paths.sorted().joinToString("\n") + "\n").toByteArray(Charsets.UTF_8)
        if (sha(pathBytes) != approvedPathSha) out += "test-path-set"
        // The independent approvedTo check also applies when an attacker rewrites manifest.to.
        for ((path, bytes) in input.sources) if (approvedTo[path] != sha(bytes)) out += "unapproved-syntax-or-bytes/$path"
        for (siteElement in approvedSites) {
            val site = siteElement.jsonObject
            fun field(name: String) = site.getValue(name).jsonPrimitive.content
            val path = field("path")
            val text = input.sources[path]?.toString(Charsets.UTF_8)
            if (text == null) { out += "site-source"; continue }
            val begin = field("begin"); val end = field("end")
            val start = text.indexOf(begin)
            if (start < 0 || text.indexOf(begin, start + begin.length) >= 0) { out += "site-anchor"; continue }
            val finish = text.indexOf(end, start + begin.length)
            if (finish < 0) { out += "site-anchor"; continue }
            val region = compact(text.substring(start, finish))
            if (sha(region.toByteArray(Charsets.UTF_8)) != field("region_sha256")) out += "site-region"
            if (occurrences(region, compact(field("code"))) != field("count").toInt()) out += "site-count"
        }
        val d18 = input.sources[D18]?.toString(Charsets.UTF_8)?.let(::compact).orEmpty()
        for ((token, count) in listOf("readMain()" to 2, "readExternal()" to 2,
                "nanoTime()" to 3, "evidenceNanoTime()" to 1, "emitLine(format())" to 1))
            if (occurrences(d18, token) != count) out += "callback-count/$token"
        for (path in listOf(PGCAT, UNIT)) {
            val text = input.sources[path]?.toString(Charsets.UTF_8)?.let(::compact).orEmpty()
            if (occurrences(text, "S64cI1D18(") != 1 || occurrences(text, "observation.run{") != 1) out += "observer-count"
        }
        val unit = input.sources[UNIT]?.toString(Charsets.UTF_8).orEmpty()
        for (token in listOf("installKrxDesiredProducer", ".load(", ".pull(", "capture("))
            if (token in unit) out += "unit-forbidden/$token"
        return out.distinct()
    }

    private fun source(input: Input, path: String, transform: (String) -> String): Input =
        input.copy(sources = input.sources + (path to transform(input.sources.getValue(path).toString(Charsets.UTF_8)).toByteArray(Charsets.UTF_8)))
    private fun append(input: Input, path: String, code: String) = source(input, path) { it + "\n" + code + "\n" }
    private fun manifest(input: Input, transform: (JsonObject) -> JsonObject) =
        input.copy(raw = transform(Json.parseToJsonElement(input.raw).jsonObject).toString())
    private fun entry(input: Input, section: String, path: String, field: String, value: String) = manifest(input) { json ->
        val entries = json.getValue(section).jsonObject
        val old = entries.getValue(path).jsonObject
        JsonObject(json + (section to JsonObject(entries + (path to JsonObject(old + (field to JsonPrimitive(value)))))))
    }
    private fun newSource(input: Input, code: String): Input {
        require(NEW !in input.paths && NEW !in input.sources) { "precondition(D20/D18-local): unregistered fixture path absent" }
        return input.copy(sources = input.sources + (NEW to code.toByteArray(Charsets.UTF_8)), paths = input.paths + NEW)
    }

    // 15 logical responsibilities, split into 23 independent negative fixtures.
    fun negatives(): List<Negative> = listOf(
        Negative("01-extra-readMain", "callback-count/readMain()") { input ->
            source(input, D18) { it.replaceFirst("        val first = read(\"first\")", "        readMain()\n        val first = read(\"first\")") }
        },
        Negative("02-pgcat-installer", "unapproved-syntax-or-bytes/$PGCAT") { append(it, PGCAT, "fun bad() { factory.installKrxDesiredProducer(other) }") },
        Negative("03a-unit-store", "unit-forbidden/.load(") { append(it, UNIT, "fun bad() { store.load() }") },
        Negative("03b-unit-grant", "unit-forbidden/.pull(") { append(it, UNIT, "fun bad() { grants.pull() }") },
        Negative("03c-unit-capture", "unit-forbidden/capture(") { append(it, UNIT, "fun bad() { owner.capture(identity) }") },
        // Match runtime discovery: reject the new observer path without reading its bytes.
        Negative("04-new-observer", "test-path-set") { input ->
            newSource(input, "fun bad() = S64cI1D18(row, t0, end, main, external)").copy(sources = input.sources)
        },
        Negative("05-new-installer", "source-keys") { newSource(it, "fun bad() { factory.installKrxDesiredProducer(other) }") },
        Negative("06-alias-installer", "unapproved-syntax-or-bytes/$UNIT") { input ->
            source(input, UNIT) {
                it.replaceFirst("package com.jay.fxi.budget\n", "package com.jay.fxi.budget\n\nimport fake.installKrxDesiredProducer as disguised\n") +
                    "\nfun bad() { factory.disguised(other) }\n"
            }
        },
        Negative("07a-qualified-installer", "unapproved-syntax-or-bytes/$UNIT") { append(it, UNIT, "fun bad() { com.jay.fxi.fake.factory.installKrxDesiredProducer(other) }") },
        Negative("07b-other-receiver", "unapproved-syntax-or-bytes/$UNIT") { append(it, UNIT, "fun bad() { differentReceiver.installKrxDesiredProducer(other) }") },
        Negative("08a-reference", "unapproved-syntax-or-bytes/$UNIT") { append(it, UNIT, "val bad = factory::installKrxDesiredProducer") },
        Negative("08b-forwarding", "unapproved-syntax-or-bytes/$UNIT") { append(it, UNIT, "fun forward(f: () -> Unit) = f(); fun bad() = forward { factory.installKrxDesiredProducer(other) }") },
        Negative("09-bytes-not-to", "source-to") { append(it, D18, "// unapproved bytes") },
        Negative("10-forged-to", "raw-hash") { input ->
            val altered = append(input, D18, "// unapproved bytes")
            entry(altered, "added", D18, "to", sha(altered.sources.getValue(D18)))
        },
        Negative("11-forged-from", "from") { entry(it, "changed", PGCAT, "from", "f".repeat(64)) },
        Negative("12a-added-existing", "added-existing") { input -> manifest(input) { json ->
            val added = json.getValue("added").jsonObject
            JsonObject(json + ("added" to JsonObject(added + (PGCAT to JsonObject(mapOf("from" to JsonPrimitive("ABSENT"), "to" to JsonPrimitive(approvedTo.getValue(PGCAT))))))))
        } },
        Negative("12b-fourth-entry", "added-keys") { input -> manifest(input) { json ->
            val added = json.getValue("added").jsonObject
            val forged = JsonObject(mapOf("from" to JsonPrimitive("ABSENT"), "to" to JsonPrimitive("0".repeat(64))))
            JsonObject(json + ("added" to JsonObject(added + (NEW to forged))))
        } },
        Negative("13a-traversal", "path-form") { input -> manifest(input) { json ->
            val added = json.getValue("added").jsonObject
            JsonObject(json + ("added" to JsonObject(mapOf("app/src/test/java/../UnapprovedD18.kt" to added.getValue(UNIT)))))
        } },
        Negative("13b-dot-alias", "path-form") { input -> manifest(input) { json ->
            val added = json.getValue("added").jsonObject
            JsonObject(json + ("added" to JsonObject(mapOf(UNIT.replace("/budget/", "/budget/./") to added.getValue(UNIT)))))
        } },
        Negative("14-duplicate-key", "duplicate-key") { input ->
            input.copy(raw = input.raw.replaceFirst("\"schema\": 1,", "\"schema\": 1, \"schema\": 1,"))
        },
        Negative("15a-missing-site", "site-count") { input -> source(input, D18) {
            it.replaceFirst("read(\"first\") { readMain() }", "read(\"first\") { throw IllegalStateException() }")
        } },
        Negative("15b-moved-function", "site-count") { input ->
            val altered = source(input, D18) { it.replaceFirst("read(\"first\") { readMain() }", "read(\"first\") { throw IllegalStateException() }") }
            append(altered, D18, "suspend fun moved() { read(\"first\") { readMain() } }")
        },
        Negative("15c-moved-site", "site-region") { input -> source(input, D18) {
            it.replaceFirst("read(\"first\") { readMain() }", "TEMP_D18_FIRST")
                .replaceFirst("read(\"second\") { readMain() }", "read(\"first\") { readMain() }")
                .replaceFirst("TEMP_D18_FIRST", "read(\"second\") { readMain() }")
        } }
    )

    /** Duplicate names are checked in raw JSON before JsonObject can discard earlier members. */
    internal class RawMembers(private val raw: String) {
        private var at = 0
        private val duplicates = mutableListOf<String>()
        private fun space() { while (at < raw.length && raw[at] in " \t\r\n") at++ }
        private fun take(c: Char): Boolean {
            space()
            if (at >= raw.length || raw[at] != c) return false
            at++
            return true
        }
        private fun string(): String {
            space()
            val start = at
            require(at < raw.length && raw[at++] == '"')
            while (at < raw.length) when (raw[at++]) {
                '\\' -> { require(at < raw.length); at++ }
                '"' -> return Json.parseToJsonElement(raw.substring(start, at)).jsonPrimitive.content
            }
            throw IllegalArgumentException("unterminated string")
        }
        private fun value() {
            space()
            require(at < raw.length)
            when (raw[at]) {
                '{' -> {
                    at++
                    val keys = mutableSetOf<String>()
                    if (take('}')) return
                    do {
                        val key = string()
                        if (!keys.add(key)) duplicates += key
                        require(take(':'))
                        value()
                        if (take('}')) return
                    } while (take(','))
                    throw IllegalArgumentException("object delimiter")
                }
                '[' -> {
                    at++
                    if (take(']')) return
                    do { value(); if (take(']')) return } while (take(','))
                    throw IllegalArgumentException("array delimiter")
                }
                '"' -> { string() }
                else -> {
                    val start = at
                    while (at < raw.length && raw[at] !in ",]} \t\r\n") at++
                    require(at > start)
                    require(Json.parseToJsonElement(raw.substring(start, at)) is JsonPrimitive)
                }
            }
        }
        fun scan(): List<String> {
            value(); space()
            require(at == raw.length)
            return duplicates
        }
    }
}

/** Frozen preapproved full caller input. Scanner bytes are guarded externally, avoiding self hash cycles.
 * No expectation is learned from the actual source. Regions are exact UTF-16 source intervals of
 * independently recorded domain expressions; this is deliberately not a general Kotlin resolver.
 */
internal object S64cD20CallerOverlay {
    private const val RESOURCE = "krx/s64c/d20_test_callers.s1051.r1.json"
    private const val approvedRawSha = "5056ae12fe728b385689ccf95d547d7a97d9be56d092bd7933444c573fc53186"
    private const val approvedPathSha = "8295dd6410d02d164298224b04f937422fd233ff0ae263355df69dc5bc892061"
    private const val scannerPath = "app/src/test/java/com/jay/fxi/S6KrxReagreementContractTest.kt"
    private val approvedTo = mapOf(
        "app/src/test/java/com/jay/fxi/KrxContestWiringContractTest.kt" to "b59a03e2aaaaeffc5e9ad0f0e6f4df82866fbfeb12952795fad1977d8a5d26f6",
        "app/src/test/java/com/jay/fxi/S6Krx4HeadProbe.kt" to "9076f6ca46d659b9f967da583c245f14755d51bc0975a52466cf82ffc0df9557",
        "app/src/test/java/com/jay/fxi/S6Krx4OffContractTest.kt" to "416687d01f4cb0dba4fe79f078c9b402ef158ba7020547de9934e52bd63320b7",
        "app/src/test/java/com/jay/fxi/S6SceneStoreStructureLockTest.kt" to "fe64c7ce5ffa5ad92248e58de9b3dc3f4891177fd94180edc48dbb8c38ec8b25",
        "app/src/test/java/com/jay/fxi/budget/ColdStartBudget.kt" to "724f11eba32304206f47c24c42b46c84864e1cf351fc6f478aa8a0710fc3506d",
        "app/src/test/java/com/jay/fxi/budget/PremiumGraphColdStartBudgetTest.kt" to "ddfb1a47250b31da0eb8f16e258e5b31283ccd911b5a42baf63a0ed9a1c5641e",
        "app/src/test/java/com/jay/fxi/budget/PremiumGraphCutoverAcceptanceTest.kt" to "a09a2339398551e9865365e1663233a0939ec9705bec8b0d22dbd8bc7bcc0773",
        "app/src/test/java/com/jay/fxi/data/entitlements/KrxBetaPacRig.kt" to "009ea837da4fe760193aec327e5a99823eaed2c2eada26634e2cee220f5c6336",
        "app/src/test/java/com/jay/fxi/data/remote/KrxSessionIntegrationRig.kt" to "b9db265ff5ed33a92b5dfc35b1d9f912d97f5a5754c3395f0727d52283460052",
        "app/src/test/java/com/jay/fxi/data/remote/S6Krx4Rig.kt" to "49b5ec7f951210ce0a43f20591bb01059424becc7a46d1f9b7e1d413d373caf0",
        "app/src/test/java/com/jay/fxi/data/remote/S6KrxDesiredProducerContractTest.kt" to "d3bcbad28728774a1c1f83348bfb4ab774c7f00ccc5484ae636ad722d697fd8d",
        "app/src/test/java/com/jay/fxi/budget/C02K1Followup.kt" to "b3c70801c36eae4333f39ce15c1884cb1ec48bb568fb44f852b5c1512430ef09",
        "app/src/test/java/com/jay/fxi/budget/KrxObligationTrace.kt" to "472675c2dee99d297d58a42ad9441566a8474d8e66805a17efb2f15c15d41e4d",
        "app/src/test/java/com/jay/fxi/budget/S64cAssembly.kt" to "34f6bba9b183986dcdb59d049db34d72fa615771c52586c942490b1b6f6e3cd9",
        "app/src/test/java/com/jay/fxi/budget/S64cI1D18.kt" to "f32c0a1c2bbbd32bbcd6c8de472c6b412e1a4fa092133cae6341cdb75ce3e409",
        "app/src/test/java/com/jay/fxi/budget/S64cI1D18EvidenceTest.kt" to "da9f81c264a305c4ecaae83ea0487f18a30615bddaee64d5ed3d40d14b4ea1b5",
        "app/src/test/java/com/jay/fxi/budget/S64cI1D19Cases.kt" to "10018154fbbd873d39da82df51b7de87e529dd49fa7a0d9db182b8b5f7bc7ecb",
        "app/src/test/java/com/jay/fxi/budget/S64cI1D19Driver.kt" to "b816249ad5af9a6508a04df131e2cf64777c16db204453b4ccfdd2430f37df7c",
        "app/src/test/java/com/jay/fxi/budget/S64cI1D19Fixture.kt" to "8c09c41dfa317c5c91442e8bb3566f30728bcf10d419a789bfe695bcebd96819",
        "app/src/test/java/com/jay/fxi/budget/S64cI2Measures.kt" to "26e9284a803a1e8392dcb87980b1914b03be6eeb382429aa8807048278f6a31a",
        "app/src/test/java/com/jay/fxi/budget/S64cI2Wire.kt" to "ae29556191f2c3aebfe8a1a2f8b7d4ded208f2e6d93071122fd74e39fd23bdd2",
        "app/src/test/java/com/jay/fxi/budget/S64cLinkedHttp.kt" to "e9d324514bf7b36cd225325a68d1d2bf3c81100978516d35e856b5a3bba286f8",
        "app/src/test/java/com/jay/fxi/budget/S64cObservation.kt" to "e6d4466b268c802dfadc113c22fb54b534647fd0927f14a714f6a839842deaaf",
        "app/src/test/java/com/jay/fxi/budget/S64cRRows.kt" to "52b363d436c2e8fcc2171662bcffcc88bf3585ae06d9cabdf87972f645226697",
        "app/src/test/java/com/jay/fxi/budget/S64cRigHooks.kt" to "97d5ab4b6d8332cc58ee01774688f7d700790d5acc2d30672e78d7fa0e679dd1",
        "app/src/test/java/com/jay/fxi/data/remote/S64cSamePermitInput.kt" to "143c6fada80549bb11f67f2a5b0f76a5ca7fcdd5e9a88fa4d96180c284502593",
        "app/src/test/java/com/jay/fxi/data/remote/S64cSamePermitRealTrace.kt" to "9cf2dca6280847418bb3847448fc1c6eb4e33223869bac44a1381ca028b1be6b",
        "app/src/test/java/com/jay/fxi/budget/S64cA2.kt" to "38fc2ecc26ec86c941a13801ea78779adc7de336d183850831fcb25b5db73a99",
        "app/src/test/java/com/jay/fxi/budget/S64cA2MeasurementTest.kt" to "87ae25233138235dbb3a0cd88efc0bea4ca44929b6f0f0fe970f32ead2e82aa6",
        "app/src/test/java/com/jay/fxi/budget/S64cA2StructureTest.kt" to "e54660333e02464e83ad406eacbc31d0ab757d41c6bdd96f2f954baf8ea629be",
        "app/src/test/java/com/jay/fxi/budget/S64cMiAdmission.kt" to "1e3a0b0e23d0a4b50ac7645fabbf37637d360b5f5e003c9be474bb38d46de0fc",
        "app/src/test/java/com/jay/fxi/budget/S64cMiAudit.kt" to "6ffc2940cac1c7386cae5a012a8fad5c25d89b9391324fb6b93ff7bfb2633233",
        "app/src/test/java/com/jay/fxi/budget/S64cMiBoundaryTest.kt" to "ace9002c9dd256c8311650e24f49ce553415d3221c5f7319d8b08dc36b0e8cfb",
        "app/src/test/java/com/jay/fxi/budget/S64cMiCommands.kt" to "a04070310f84b81aef800dfc8104a470a42c6a73eeb385e4bdc783f808dbf387",
        "app/src/test/java/com/jay/fxi/budget/S64cMiDump.kt" to "b51d759da104f62137a0784a7ee801942ead0d22dfaf75cd6dd9a1ec77f87ce6",
        "app/src/test/java/com/jay/fxi/budget/S64cMiEvidence.kt" to "8e93373900415265cd17b57046c3946baf94b88039e8538e9e5b7a0a926fc2dc",
        "app/src/test/java/com/jay/fxi/budget/S64cMiEvidenceTest.kt" to "1aa5f480a73474b80503089371d7a860a5e49db524ca9511194a4f90bee767bb",
        "app/src/test/java/com/jay/fxi/budget/S64cMiFixture.kt" to "1fa29fa08be061902d610388bc01e97f41b17fe0735ff638dcb1fe833aef7969",
        "app/src/test/java/com/jay/fxi/budget/S64cMiPins.kt" to "7a165320c037a967e471d4e8cbaccbd9160002425297372b9c11facd58cb5755",
        "app/src/test/java/com/jay/fxi/budget/S64cMiQueue.kt" to "ea0d520eee215390885aacd386d7c6d9ef1092ac56c37b2974caa70ea9a63ad3",
        "app/src/test/java/com/jay/fxi/budget/S64cMiRecorder.kt" to "35696eab3710c7bca7a296b069bd0c41427ec25dab70851b9a917cc18e2c6b2a",
        "app/src/test/java/com/jay/fxi/budget/S64cMiRecorderTest.kt" to "9e4a14812296979847514c924164b6d2016b56474d559fed45aff376b66dd205",
        "app/src/test/java/com/jay/fxi/budget/S64cMiRig.kt" to "84af319d26cc8c2e11afbaa788ccb2b3518255d80c3bfac7d4c78b838bd4f9b3",
        "app/src/test/java/com/jay/fxi/budget/S64cMiSettlement.kt" to "1c6bdaf1be37f4bc29c1da4e07952b2da3a95ae7c9d6950ccb90a5dda436e219",
        "app/src/test/java/com/jay/fxi/budget/S64cMiSockets.kt" to "57b57e250900628675eea536fdf6aa88e5ebf408b8ac934fe509538fc7c8122f",
        "app/src/test/java/com/jay/fxi/budget/S64cMiWireTest.kt" to "cb801c9200680bc32bab3140359744976b1e9e5c3bd98e3a2c6edac127bd3074",
        "app/src/test/java/com/jay/fxi/budget/S64cMiWithdrawal.kt" to "d586b68acc06a2f6986549c315d859dc5c6968047380f945da8ade9093846c58",
        "app/src/test/java/com/jay/fxi/data/entitlements/RecheckP1Test.kt" to "a808a9461b37ab37ed3502ed0a1e0b53a0e89e35175eced07a4cbcdd2a1916c7",
        "app/src/test/java/com/jay/fxi/budget/S64cForegroundReturns.kt" to "8d5bb4c7e163425a50e62904d29537de46ba0a850523580b5592324b20470fef",
        "app/src/test/java/com/jay/fxi/budget/S64cW09.kt" to "12c2b797829340817f1a4726faf147d69e4a6b7ecc856d78f1ffb4a0be014170",
        "app/src/test/java/com/jay/fxi/budget/S64cW09Faults.kt" to "d51eb9b6295c11df6531ef9d2790f57aba6c60949e700c78e28c5b5c27768390",
        "app/src/test/java/com/jay/fxi/budget/S64cW09LeaseTest.kt" to "1e3ba910cbdf902deb828d781620242b079c8160d4ffefa2a1f786cc9c213732",
        "app/src/test/java/com/jay/fxi/budget/S64cW09Long.kt" to "e4112d80c7ead486eed9e7be5e1e72601ce5bea1297ba0448c31b821986c2caf",
        "app/src/test/java/com/jay/fxi/budget/W09Evidence.kt" to "aa84c06e57640d0b944aa3b8d6daac8105aefd5cdd13af605477fa37a4111698",
        "app/src/test/java/com/jay/fxi/budget/W09EvidenceTest.kt" to "bb96227c1a514fa7cce6b2cc9da91fe1405beb47a65850a5456bcde0a0feeec2",
        "app/src/test/java/com/jay/fxi/data/entitlements/ForegroundReturnTest.kt" to "f24d69e435f5a2f2da9ee9352290b44d47884ad609a7bd31ae77929d8cd7c990",
        "app/src/test/java/com/jay/fxi/data/remote/ForegroundReturnKrxTest.kt" to "f56c89109a5ac845ac2fdef1f1625434e57a200a41317b987b72be6d38eaf57e",
        "app/src/test/java/com/jay/fxi/data/remote/KrxTimedSession.kt" to "97e04bd0870077dc11e67ab3dec6dd76a2a0f2f46fddb4ac6bd72925c8f81b2b"
    )
    private val approvedFrom = mapOf(
        "app/src/test/java/com/jay/fxi/KrxContestWiringContractTest.kt" to "60097657431fb491b3097e936655d87a7d46fc55f08cbae849f51256c2ebf5ff",
        "app/src/test/java/com/jay/fxi/S6Krx4HeadProbe.kt" to "584231e68f7303a2f7f3af50cc8b6f254c9ca3ab96cd0719daf7513d6575aef5",
        "app/src/test/java/com/jay/fxi/S6Krx4OffContractTest.kt" to "34a57cc801aabee7945b8f2cc88b63420dd2636917a4929a2aedbb143f6c60be",
        "app/src/test/java/com/jay/fxi/S6SceneStoreStructureLockTest.kt" to "f1d8abf10e01e4439310d96216810c08278ff86c66e0af247e86fb68bdff24a7",
        "app/src/test/java/com/jay/fxi/budget/ColdStartBudget.kt" to "25370ebbd380dd43fd7917503a37774edf67ed9ff7c1dae5caa35765242cef36",
        "app/src/test/java/com/jay/fxi/budget/PremiumGraphColdStartBudgetTest.kt" to "33a0d2b2e3f8da7f00d5e9743836666ce4952591e9542ba87382ae39e9461bca",
        "app/src/test/java/com/jay/fxi/budget/PremiumGraphCutoverAcceptanceTest.kt" to "407a31e0a5c68b49e32722b7e3c4c40984ecf9d20abb5c2eaa46fe4adfdd0576",
        "app/src/test/java/com/jay/fxi/data/entitlements/KrxBetaPacRig.kt" to "10a1d5a1316ea876825c3558306b8353b50bd420df18a87d735e004235ff4a1e",
        "app/src/test/java/com/jay/fxi/data/remote/KrxSessionIntegrationRig.kt" to "8a3d92956e9c585f1ef93677fd42eb5670ed548314d1ef0651d741e83b143343",
        "app/src/test/java/com/jay/fxi/data/remote/S6Krx4Rig.kt" to "d14af2a2ae0c7b059001ce1d86029331f1912541c1fdb15de5928eade1980e4f",
        "app/src/test/java/com/jay/fxi/data/remote/S6KrxDesiredProducerContractTest.kt" to "46eaf68d5f53703209fe376a2370d545a7488713a2ae9e5e5268735320a76b08",
        "app/src/test/java/com/jay/fxi/budget/C02K1Followup.kt" to "ABSENT",
        "app/src/test/java/com/jay/fxi/budget/KrxObligationTrace.kt" to "ABSENT",
        "app/src/test/java/com/jay/fxi/budget/S64cAssembly.kt" to "ABSENT",
        "app/src/test/java/com/jay/fxi/budget/S64cI1D18.kt" to "ABSENT",
        "app/src/test/java/com/jay/fxi/budget/S64cI1D18EvidenceTest.kt" to "ABSENT",
        "app/src/test/java/com/jay/fxi/budget/S64cI1D19Cases.kt" to "ABSENT",
        "app/src/test/java/com/jay/fxi/budget/S64cI1D19Driver.kt" to "ABSENT",
        "app/src/test/java/com/jay/fxi/budget/S64cI1D19Fixture.kt" to "ABSENT",
        "app/src/test/java/com/jay/fxi/budget/S64cI2Measures.kt" to "ABSENT",
        "app/src/test/java/com/jay/fxi/budget/S64cI2Wire.kt" to "ABSENT",
        "app/src/test/java/com/jay/fxi/budget/S64cLinkedHttp.kt" to "ABSENT",
        "app/src/test/java/com/jay/fxi/budget/S64cObservation.kt" to "ABSENT",
        "app/src/test/java/com/jay/fxi/budget/S64cRRows.kt" to "ABSENT",
        "app/src/test/java/com/jay/fxi/budget/S64cRigHooks.kt" to "ABSENT",
        "app/src/test/java/com/jay/fxi/data/remote/S64cSamePermitInput.kt" to "ABSENT",
        "app/src/test/java/com/jay/fxi/data/remote/S64cSamePermitRealTrace.kt" to "ABSENT",
        "app/src/test/java/com/jay/fxi/budget/S64cA2.kt" to "ABSENT",
        "app/src/test/java/com/jay/fxi/budget/S64cA2MeasurementTest.kt" to "ABSENT",
        "app/src/test/java/com/jay/fxi/budget/S64cA2StructureTest.kt" to "ABSENT",
        "app/src/test/java/com/jay/fxi/budget/S64cMiAdmission.kt" to "ABSENT",
        "app/src/test/java/com/jay/fxi/budget/S64cMiAudit.kt" to "ABSENT",
        "app/src/test/java/com/jay/fxi/budget/S64cMiBoundaryTest.kt" to "ABSENT",
        "app/src/test/java/com/jay/fxi/budget/S64cMiCommands.kt" to "ABSENT",
        "app/src/test/java/com/jay/fxi/budget/S64cMiDump.kt" to "ABSENT",
        "app/src/test/java/com/jay/fxi/budget/S64cMiEvidence.kt" to "ABSENT",
        "app/src/test/java/com/jay/fxi/budget/S64cMiEvidenceTest.kt" to "ABSENT",
        "app/src/test/java/com/jay/fxi/budget/S64cMiFixture.kt" to "ABSENT",
        "app/src/test/java/com/jay/fxi/budget/S64cMiPins.kt" to "ABSENT",
        "app/src/test/java/com/jay/fxi/budget/S64cMiQueue.kt" to "ABSENT",
        "app/src/test/java/com/jay/fxi/budget/S64cMiRecorder.kt" to "ABSENT",
        "app/src/test/java/com/jay/fxi/budget/S64cMiRecorderTest.kt" to "ABSENT",
        "app/src/test/java/com/jay/fxi/budget/S64cMiRig.kt" to "ABSENT",
        "app/src/test/java/com/jay/fxi/budget/S64cMiSettlement.kt" to "ABSENT",
        "app/src/test/java/com/jay/fxi/budget/S64cMiSockets.kt" to "ABSENT",
        "app/src/test/java/com/jay/fxi/budget/S64cMiWireTest.kt" to "ABSENT",
        "app/src/test/java/com/jay/fxi/budget/S64cMiWithdrawal.kt" to "ABSENT",
        "app/src/test/java/com/jay/fxi/data/entitlements/RecheckP1Test.kt" to "ABSENT",
        "app/src/test/java/com/jay/fxi/budget/S64cForegroundReturns.kt" to "ABSENT",
        "app/src/test/java/com/jay/fxi/budget/S64cW09.kt" to "ABSENT",
        "app/src/test/java/com/jay/fxi/budget/S64cW09Faults.kt" to "ABSENT",
        "app/src/test/java/com/jay/fxi/budget/S64cW09LeaseTest.kt" to "ABSENT",
        "app/src/test/java/com/jay/fxi/budget/S64cW09Long.kt" to "ABSENT",
        "app/src/test/java/com/jay/fxi/budget/W09Evidence.kt" to "ABSENT",
        "app/src/test/java/com/jay/fxi/budget/W09EvidenceTest.kt" to "ABSENT",
        "app/src/test/java/com/jay/fxi/data/entitlements/ForegroundReturnTest.kt" to "ABSENT",
        "app/src/test/java/com/jay/fxi/data/remote/ForegroundReturnKrxTest.kt" to "ABSENT",
        "app/src/test/java/com/jay/fxi/data/remote/KrxTimedSession.kt" to "ABSENT"
    )
    private val approvedSectionSha = mapOf(
        "sites" to "b86e6ff20e5b56548a49a31f1c3d95e011f7896477216d5e4f8ff205279d81e3",
        "counts" to "af2df88eeebb0f6a197f6906b59627c8e03c03fff65ca8e65f15d45d87ea336e",
        "stage_chain" to "4f05fe5e93ef6a09b7686ccd2e75b98523a13923ec9dc3f56ece1438ee36ec82",
        "head_overlay" to "b2868e2851d56cc96037ad3674b4db35d76c6b5f6d17d9371858db4bbf263aaf",
        "non_target_baseline" to "d2b06304c06e2e0be461e74edaf06934fb034a8cf7bc68855e524e0429705826",
        "target_paths" to "cc32e5946633d98f6af295f354c79554497e0fe910757fa131f14be7580d78c5",
        "scanner" to "5ee1cb79af113e2d478264c366ab4b2bca618a5d4192d8aaaf540dc99120a101",
        "final_delta" to "30e98d2eae0bbdcf255679976ec25f2cef6ee5987c1fa3d38bc32cae6528ccf8"
    )
    private val approvedCounts = Json.parseToJsonElement("""[{"path":"app/src/test/java/com/jay/fxi/budget/PremiumGraphColdStartBudgetTest.kt","pattern":"\\binstallKrxDesiredProducer\\s*\\(","count":2,"diagnostic":"installer-count/PGCSB"},{"path":"app/src/test/java/com/jay/fxi/budget/PremiumGraphCutoverAcceptanceTest.kt","pattern":"\\binstallKrxDesiredProducer\\s*\\(","count":2,"diagnostic":"installer-count/PGCAT"},{"path":"app/src/test/java/com/jay/fxi/data/remote/S6Krx4Rig.kt","pattern":"\\binstallKrxDesiredProducer\\s*\\(","count":1,"diagnostic":"installer-count/Rig"},{"path":"app/src/test/java/com/jay/fxi/data/remote/S64cSamePermitRealTrace.kt","pattern":"\\binstallKrxDesiredProducer\\s*\\(","count":1,"diagnostic":"installer-count/RealTrace"},{"path":"app/src/test/java/com/jay/fxi/budget/S64cI2Measures.kt","pattern":"\\breal\\s*\\.\\s*load\\s*\\(","count":1,"diagnostic":"store-call-count"},{"path":"app/src/test/java/com/jay/fxi/budget/S64cI2Measures.kt","pattern":"\\breal\\s*\\.\\s*fetch\\s*\\(","count":1,"diagnostic":"source-call-count/I2"},{"path":"app/src/test/java/com/jay/fxi/budget/S64cI2Measures.kt","pattern":"\\breal\\s*\\.\\s*reserveRejection\\s*\\(","count":2,"diagnostic":"reserve-call-count/I2"},{"path":"app/src/test/java/com/jay/fxi/budget/S64cI2Measures.kt","pattern":"\\breal\\s*\\.\\s*abandonRejection\\s*\\(","count":1,"diagnostic":"abandon-call-count/I2"},{"path":"app/src/test/java/com/jay/fxi/budget/S64cI2Measures.kt","pattern":"\\breal\\s*\\.\\s*onTopicRejected\\s*\\(","count":1,"diagnostic":"rejection-call-count/I2"},{"path":"app/src/test/java/com/jay/fxi/budget/S64cRRows.kt","pattern":"\\boriginal\\s*\\.\\s*topicGrantResult\\s*\\(","count":1,"diagnostic":"grant-pull-count/R"},{"path":"app/src/test/java/com/jay/fxi/budget/S64cRRows.kt","pattern":"\\boriginal\\s*\\.\\s*reserveRejection\\s*\\(","count":2,"diagnostic":"reserve-call-count/R"},{"path":"app/src/test/java/com/jay/fxi/budget/S64cRRows.kt","pattern":"\\boriginal\\s*\\.\\s*abandonRejection\\s*\\(","count":1,"diagnostic":"abandon-call-count/R"},{"path":"app/src/test/java/com/jay/fxi/budget/S64cRRows.kt","pattern":"\\boriginal\\s*\\.\\s*onTopicRejected\\s*\\(","count":1,"diagnostic":"rejection-call-count/R"},{"path":"app/src/test/java/com/jay/fxi/budget/S64cLinkedHttp.kt","pattern":"\\boriginal\\s*\\.\\s*newCall\\s*\\(","count":2,"diagnostic":"http-call-count"},{"path":"app/src/test/java/com/jay/fxi/budget/S64cObservation.kt","pattern":"\\boriginal\\s*\\.\\s*fetch\\s*\\(","count":1,"diagnostic":"source-call-count/observation"},{"path":"app/src/test/java/com/jay/fxi/data/remote/S64cSamePermitInput.kt","pattern":"\\bchecker\\.observe\\s*\\{","count":1,"diagnostic":"H-boundary-00"},{"path":"app/src/test/java/com/jay/fxi/data/remote/S6Krx4Rig.kt","pattern":"\\bit\\.check\\.assertHeld\\s*\\(","count":1,"diagnostic":"H-boundary-01"},{"path":"app/src/test/java/com/jay/fxi/budget/PremiumGraphColdStartBudgetTest.kt","pattern":"\\bs64cI1D19Barrier\\(","count":4,"diagnostic":"H-boundary-02"},{"path":"app/src/test/java/com/jay/fxi/budget/PremiumGraphCutoverAcceptanceTest.kt","pattern":"\\bDeletionGate\\.install\\s*\\(","count":1,"diagnostic":"H-boundary-03"},{"path":"app/src/test/java/com/jay/fxi/budget/PremiumGraphCutoverAcceptanceTest.kt","pattern":"\\.set\\(null, priorGate\\)","count":1,"diagnostic":"H-boundary-04"},{"path":"app/src/test/java/com/jay/fxi/budget/PremiumGraphCutoverAcceptanceTest.kt","pattern":"\\bDeletionGate\\.process\\b","count":2,"diagnostic":"H-boundary-05"},{"path":"app/src/test/java/com/jay/fxi/budget/PremiumGraphCutoverAcceptanceTest.kt","pattern":"\\bS64cAssembly\\.isolated\\s*\\{","count":22,"diagnostic":"H-boundary-06"},{"path":"app/src/test/java/com/jay/fxi/budget/PremiumGraphColdStartBudgetTest.kt","pattern":"\\bS64cAssembly\\.isolated\\s*\\{","count":1,"diagnostic":"H-boundary-07"},{"path":"app/src/test/java/com/jay/fxi/data/remote/S6KrxDesiredProducerContractTest.kt","pattern":"\\bS64cAssembly\\.isolated\\s*\\{","count":1,"diagnostic":"H-boundary-08"},{"path":"app/src/test/java/com/jay/fxi/data/remote/S64cSamePermitRealTrace.kt","pattern":"\\bS64cAssembly\\.isolated\\s*\\{","count":1,"diagnostic":"H-boundary-09"},{"path":"app/src/test/java/com/jay/fxi/budget/S64cAssembly.kt","pattern":"\\brequireNoGate\\s*\\(","count":4,"diagnostic":"H-boundary-10"},{"path":"app/src/test/java/com/jay/fxi/budget/PremiumGraphCutoverAcceptanceTest.kt","pattern":"\\bS64cAssembly\\.requireNoGate\\s*\\(","count":2,"diagnostic":"H-boundary-11"},{"path":"app/src/test/java/com/jay/fxi/budget/PremiumGraphColdStartBudgetTest.kt","pattern":"\\bS64cAssembly\\.requireNoGate\\s*\\(","count":2,"diagnostic":"H-boundary-12"},{"path":"app/src/test/java/com/jay/fxi/data/remote/S6KrxDesiredProducerContractTest.kt","pattern":"\\bS64cAssembly\\.requireNoGate\\s*\\(","count":1,"diagnostic":"H-boundary-13"},{"path":"app/src/test/java/com/jay/fxi/data/remote/S64cSamePermitRealTrace.kt","pattern":"\\bS64cAssembly\\.requireNoGate\\s*\\(","count":2,"diagnostic":"H-boundary-14"},{"path":"app/src/test/java/com/jay/fxi/budget/PremiumGraphCutoverAcceptanceTest.kt","pattern":"\\bkit\\.checkedRow\\s*\\{","count":1,"diagnostic":"H-boundary-15"},{"path":"app/src/test/java/com/jay/fxi/budget/PremiumGraphColdStartBudgetTest.kt","pattern":"\\bkit\\.checkedRow\\s*\\{","count":1,"diagnostic":"H-boundary-16"},{"path":"app/src/test/java/com/jay/fxi/budget/PremiumGraphCutoverAcceptanceTest.kt","pattern":"\\bS64cAssembly\\.assertConnected\\s*\\(","count":2,"diagnostic":"H-boundary-17"},{"path":"app/src/test/java/com/jay/fxi/budget/PremiumGraphColdStartBudgetTest.kt","pattern":"\\bS64cAssembly\\.assertConnected\\s*\\(","count":2,"diagnostic":"H-boundary-18"},{"path":"app/src/test/java/com/jay/fxi/budget/PremiumGraphCutoverAcceptanceTest.kt","pattern":"\\bpac\\.check\\.assertHeld\\s*\\(","count":1,"diagnostic":"H-boundary-19"},{"path":"app/src/test/java/com/jay/fxi/budget/PremiumGraphColdStartBudgetTest.kt","pattern":"\\bpac\\.check\\.assertHeld\\s*\\(","count":1,"diagnostic":"H-boundary-20"},{"path":"app/src/test/java/com/jay/fxi/data/entitlements/KrxBetaPacRig.kt","pattern":"\\bonAccessPublishedForTest\\s*=(?!=)","count":2,"diagnostic":"H-boundary-21"},{"path":"app/src/test/java/com/jay/fxi/budget/S64cI1D19Fixture.kt","pattern":"\\bissued\\.bind\\s*\\(","count":1,"diagnostic":"H-boundary-22"},{"path":"app/src/test/java/com/jay/fxi/budget/S64cI1D19Fixture.kt","pattern":"\\.assertHeld\\s*\\(","count":2,"diagnostic":"H-boundary-23"},{"path":"app/src/test/java/com/jay/fxi/data/remote/S64cSamePermitRealTrace.kt","pattern":"\\bit\\.check\\.assertHeld\\s*\\(","count":1,"diagnostic":"H-boundary-24"},{"path":"app/src/test/java/com/jay/fxi/data/remote/S64cSamePermitRealTrace.kt","pattern":"\\bb\\.check\\.observe\\s*\\{","count":1,"diagnostic":"H-boundary-25"},{"path":"app/src/test/java/com/jay/fxi/budget/S64cI2Measures.kt","pattern":"\\bchecker\\.observe\\s*\\{","count":1,"diagnostic":"H-boundary-26"},{"path":"app/src/test/java/com/jay/fxi/budget/S64cI2Measures.kt","pattern":"\\bobserving = false","count":1,"diagnostic":"H-boundary-27"},{"path":"app/src/test/java/com/jay/fxi/budget/PremiumGraphCutoverAcceptanceTest.kt","pattern":"\\bm\\.restorePublications\\s*\\(","count":1,"diagnostic":"H-boundary-28"},{"path":"app/src/test/java/com/jay/fxi/budget/S64cI1D19Driver.kt","pattern":"\\bkit\\.beginCleanup\\(","count":1,"diagnostic":"H-boundary-29"},{"path":"app/src/test/java/com/jay/fxi/budget/S64cI1D19Driver.kt","pattern":"\\bhost\\.finish\\(","count":1,"diagnostic":"H-boundary-30"},{"path":"app/src/test/java/com/jay/fxi/budget/S64cI1D19Driver.kt","pattern":"\\.closeAfterHttp\\(","count":1,"diagnostic":"H-boundary-31"},{"path":"app/src/test/java/com/jay/fxi/budget/S64cI1D19Driver.kt","pattern":"\\.physicalKBodyEnded\\(","count":1,"diagnostic":"H-boundary-32"},{"path":"app/src/test/java/com/jay/fxi/budget/PremiumGraphCutoverAcceptanceTest.kt","pattern":"\\bs64cI1D19Barrier\\(","count":6,"diagnostic":"H-boundary-33"},{"path":"app/src/test/java/com/jay/fxi/KrxContestWiringContractTest.kt","pattern":"\\bchecked4c\\(raw\\)","count":1,"diagnostic":"H-boundary-34"},{"path":"app/src/test/java/com/jay/fxi/S6Krx4OffContractTest.kt","pattern":"\\breverseFour\\(candidate\\)","count":1,"diagnostic":"H-boundary-35"},{"path":"app/src/test/java/com/jay/fxi/budget/S64cA2.kt","pattern":"\\.topicUnavailable\\s*\\(","count":1,"diagnostic":"A2-51"},{"path":"app/src/test/java/com/jay/fxi/budget/S64cA2.kt","pattern":"\\.onRefreshRequested\\s*\\(","count":1,"diagnostic":"A2-52"},{"path":"app/src/test/java/com/jay/fxi/budget/S64cA2.kt","pattern":"\\.(captureKrxGraph|purgeKrxMemoryNow|openCycle)\\s*\\(","count":0,"diagnostic":"A2-53"},{"path":"app/src/test/java/com/jay/fxi/budget/S64cA2.kt","pattern":"gates\\[1\\]\\.countDown\\(","count":1,"diagnostic":"A2-54"},{"path":"app/src/test/java/com/jay/fxi/budget/S64cI1D18.kt","pattern":"onA2Cycle\\?\\.invoke\\(","count":1,"diagnostic":"A2-55"},{"path":"app/src/test/java/com/jay/fxi/budget/S64cA2MeasurementTest.kt","pattern":"\\.runA2\\(","count":1,"diagnostic":"A2-56"},{"path":"app/src/test/java/com/jay/fxi/budget/PremiumGraphCutoverAcceptanceTest.kt","pattern":"\\.armA2\\(it,","count":2,"diagnostic":"A2-57"}]""").jsonArray
    private val approvedChanged = approvedFrom.filterValues { it != "ABSENT" }.keys
    private val approvedAdded = approvedFrom.filterValues { it == "ABSENT" }.keys
    private const val PGCSB = "app/src/test/java/com/jay/fxi/budget/PremiumGraphColdStartBudgetTest.kt"
    private const val I2 = "app/src/test/java/com/jay/fxi/budget/S64cI2Measures.kt"
    private const val CATEGORY = "app/src/test/java/com/jay/fxi/budget/C02K1Followup.kt"
    private const val BASELINE = "app/src/test/java/com/jay/fxi/C4StructureLedgerTest.kt"
    private const val NEW = "app/src/test/java/com/jay/fxi/budget/UnapprovedD20.kt"

    data class Input(val raw: String, val sources: Map<String, ByteArray>, val paths: Set<String>,
        val baseline: Map<String, ByteArray>)
    data class Negative(val name: String, val expected: String, val alter: (Input) -> Input)
    private fun sha(bytes: ByteArray) = S6KrxReagreementContractTest.sha(bytes)
    private fun sha(text: String) = sha(text.toByteArray(Charsets.UTF_8))
    private fun normalized(path: String) = path.isNotEmpty() && !path.startsWith('/') && '\\' !in path &&
        path.split('/').none { it.isEmpty() || it == "." || it == ".." }
    private fun file(path: String): File = if (File("src/test/java").isDirectory)
        File(path.removePrefix("app/")) else File(path)
    private fun regular(source: File) {
        require(java.nio.file.Files.isRegularFile(source.toPath(), java.nio.file.LinkOption.NOFOLLOW_LINKS) &&
            source.canonicalFile == source.absoluteFile.normalize()) { "precondition(D20/full): canonical regular source" }
    }
    private fun bytes(path: String): ByteArray {
        require(normalized(path) && path.startsWith("app/src/test/java/") && path.endsWith(".kt"))
        return file(path).also(::regular).readBytes()
    }
    fun load(): Input {
        val stream = S64cD20CallerOverlay::class.java.classLoader.getResourceAsStream(RESOURCE)
        requireNotNull(stream) { "precondition(D20/full): frozen resource required" }
        val raw = stream.bufferedReader(Charsets.UTF_8).use { it.readText() }
        // Validate before using any resource path to read bytes.
        require(sha(raw) == approvedRawSha) { "precondition(D20/full): raw approval input hash" }
        val expected = Json.parseToJsonElement(raw).jsonObject.getValue("non_target_baseline").jsonObject
        val root = file("app/src/test/java")
        require(root.isDirectory && !java.nio.file.Files.isSymbolicLink(root.toPath()))
        val paths = root.walkTopDown().onEnter { directory ->
            require(!java.nio.file.Files.isSymbolicLink(directory.toPath())) { "precondition(D20/full): directory alias" }
            true
        }.filter { it.isFile && it.extension == "kt" }.map { source ->
            regular(source)
            "app/src/test/java/" + source.relativeTo(root).invariantSeparatorsPath
        }.toSet()
        return Input(raw, approvedTo.keys.associateWith(::bytes), paths, expected.keys.associateWith(::bytes))
    }
    private fun occurrences(text: String, token: String): Int {
        require(token.isNotEmpty())
        var at = 0
        var count = 0
        while (true) {
            val next = text.indexOf(token, at)
            if (next < 0) return count
            count++
            at = next + token.length
        }
    }
    /** Same validator for positive, every GREEN premise, and each independent negative. */
    fun errors(input: Input): List<String> {
        val out = mutableListOf<String>()
        if (sha(input.raw) != approvedRawSha) out += "raw-hash"
        val json = try {
            if (S64cD18CallerOverlay.RawMembers(input.raw).scan().isNotEmpty()) out += "duplicate-key"
            Json.parseToJsonElement(input.raw).jsonObject
        } catch (invalid: IllegalArgumentException) {
            return (out + "raw-json").distinct()
        }
        try {
            if (json.keys != setOf("schema", "scope", "head", "changed", "added", "scanner", "target_paths",
                    "test_paths_sha256", "non_target_baseline", "stage_chain", "head_overlay", "sites", "counts", "final_delta", "site_scope")) out += "keys"
            if (json.getValue("schema").jsonPrimitive.int != 1 ||
                json.getValue("scope").jsonPrimitive.content != "D20-final-callers-exact" ||
                json.getValue("head").jsonPrimitive.content != "1cc240027b8510895c65290aa31c4dc578cde68a") out += "base"
            for ((section, expected) in approvedSectionSha) {
                if (sha(json.getValue(section).toString()) != expected) out += when (section) {
                    "stage_chain", "head_overlay" -> "stage-chain"
                    "sites" -> "site-manifest"
                    "non_target_baseline" -> "baseline-manifest"
                    else -> "manifest/$section"
                }
            }
            val changed = json.getValue("changed").jsonObject
            val added = json.getValue("added").jsonObject
            if (changed.keys != approvedChanged) out += "changed-keys"
            if (added.keys != approvedAdded) out += "added-keys"
            if ((changed.keys intersect added.keys).isNotEmpty()) out += "overlap"
            for ((kind, entries) in listOf("changed" to changed, "added" to added)) for ((path, value) in entries) {
                if (!normalized(path)) out += "path-form"
                if (kind == "added" && path in approvedChanged) out += "added-existing"
                val entry = value.jsonObject
                if (entry.keys != setOf("from", "to")) out += "entry-keys"
                if (entry.getValue("from").jsonPrimitive.content != approvedFrom[path]) out += "head-from"
                if (entry.getValue("to").jsonPrimitive.content != approvedTo[path]) out += "to-not-approved"
                if (entry.getValue("to").jsonPrimitive.content != input.sources[path]?.let { sha(it) }) out += "source-to"
            }
            val targets = json.getValue("target_paths").jsonArray.map { it.jsonPrimitive.content }.toSet()
            if (targets != approvedTo.keys + scannerPath) out += "target-keys"
            val baseline = json.getValue("non_target_baseline").jsonObject
            if (baseline.size != 815 || (baseline.keys intersect targets).isNotEmpty() ||
                input.baseline.keys != baseline.keys || baseline.any { (path, value) ->
                    value.jsonPrimitive.content != input.baseline[path]?.let { sha(it) }
                }) out += "unchanged-baseline"
            if (json.getValue("test_paths_sha256").jsonPrimitive.content != approvedPathSha) out += "path-manifest"
            for (element in json.getValue("sites").jsonArray) {
                val site = element.jsonObject
                fun field(name: String) = site.getValue(name).jsonPrimitive.content
                val text = input.sources[field("path")]?.toString(Charsets.UTF_8)
                if (text == null) { out += "site-source"; continue }
                val a = field("start_utf16").toInt(); val b = field("end_utf16").toInt()
                val ra = field("region_start_utf16").toInt(); val rb = field("region_end_utf16").toInt()
                if (a < 0 || b < a || b > text.length || text.substring(a, b) != field("expression")) out += "site-expression"
                if (ra < 0 || rb < ra || rb > text.length) { out += "site-region"; continue }
                val region = text.substring(ra, rb)
                if (sha(region) != field("region_sha256")) out += "site-region"
                if (occurrences(region, field("expression")) != field("static_count_in_region").toInt()) out += "site-count"
            }
        } catch (invalid: IllegalArgumentException) { out += "manifest-shape" }
          catch (invalid: NoSuchElementException) { out += "manifest-missing" }
          catch (invalid: IllegalStateException) { out += "manifest-type" }
        if (input.sources.keys != approvedTo.keys) out += "source-keys"
        if (input.paths.any { !normalized(it) }) out += "path-form"
        if (!input.paths.containsAll(approvedTo.keys + scannerPath)) out += "path-missing"
        if (sha(input.paths.sorted().joinToString("\n") + "\n") != approvedPathSha) out += "test-path-set"
        // A forged manifest.to never changes this independent expected map.
        for ((path, bytes) in input.sources) if (approvedTo[path] != sha(bytes)) out += "unapproved-bytes/$path"
        for (element in approvedCounts) {
            val spec = element.jsonObject
            val path = spec.getValue("path").jsonPrimitive.content
            val text = input.sources[path]?.toString(Charsets.UTF_8).orEmpty()
            if (Regex(spec.getValue("pattern").jsonPrimitive.content).findAll(text).count() !=
                    spec.getValue("count").jsonPrimitive.int) out += spec.getValue("diagnostic").jsonPrimitive.content
        }
        // The locked Category has no invocation expressions, including initializers.
        if (Regex("""\b[A-Za-z_]\w*\s*\(""").containsMatchIn(input.sources[CATEGORY]?.toString(Charsets.UTF_8).orEmpty())) out += "zero-call"
        return out.distinct()
    }
    fun differs(a: Input, b: Input): Boolean = a.raw != b.raw || a.paths != b.paths ||
        a.sources.keys != b.sources.keys || a.baseline.keys != b.baseline.keys ||
        a.sources.any { (p, bytes) -> b.sources[p]?.contentEquals(bytes) != true } ||
        a.baseline.any { (p, bytes) -> b.baseline[p]?.contentEquals(bytes) != true }
    private fun source(input: Input, path: String, transform: (String) -> String) =
        input.copy(sources = input.sources + (path to transform(input.sources.getValue(path).toString(Charsets.UTF_8)).toByteArray(Charsets.UTF_8)))
    private fun append(input: Input, path: String, code: String) = source(input, path) { it + "\n" + code + "\n" }
    private fun manifest(input: Input, transform: (JsonObject) -> JsonObject) =
        input.copy(raw = transform(Json.parseToJsonElement(input.raw).jsonObject).toString())
    private fun entry(input: Input, kind: String, path: String, field: String, value: String) = manifest(input) { json ->
        val members = json.getValue(kind).jsonObject
        val old = members.getValue(path).jsonObject
        JsonObject(json + (kind to JsonObject(members + (path to JsonObject(old + (field to JsonPrimitive(value)))))))
    }
    // These independent input edits are literals. They do not copy expectations out of errors().
    fun negatives(): List<Negative> = listOf(
        Negative("N01-extra-installer-other-function", "installer-count/PGCSB") {
            append(it, PGCSB, "fun forbiddenD20() { factory.installKrxDesiredProducer(other) }")
        },
        Negative("N02-moved-installer", "site-expression") { input ->
            val moved = source(input, PGCSB) { it.replaceFirst("factory.installKrxDesiredProducer(s64cHooks.contest)", "Unit") }
            append(moved, PGCSB, "fun movedD20() { factory.installKrxDesiredProducer(s64cHooks.contest) }")
        },
        Negative("N03-installer-receiver-argument", "site-expression") { input ->
            source(input, PGCSB) { it.replaceFirst("factory.installKrxDesiredProducer(s64cHooks.contest)", "other.installKrxDesiredProducer(otherSwitch)") }
        },
        Negative("N04-extra-store-load", "store-call-count") { input ->
            source(input, I2) { it.replaceFirst("val record = real.load()", "val extra = real.load(); val record = real.load()") }
        },
        Negative("N05-category-initializer-call", "zero-call") { append(it, CATEGORY, "val forbiddenD20 = acquire()") },
        Negative("N06-new-test-path", "test-path-set") { input ->
            require(NEW !in input.paths)
            input.copy(paths = input.paths + NEW)
        },
        Negative("N07-dot-alias-path", "path-form") { input -> manifest(input) { json ->
            val entries = json.getValue("changed").jsonObject
            JsonObject(json + ("changed" to JsonObject(entries - PGCSB + (PGCSB.replace("/budget/", "/budget/./") to entries.getValue(PGCSB)))))
        } },
        Negative("N08-raw-duplicate-key", "duplicate-key") {
            it.copy(raw = it.raw.replaceFirst("\"schema\": 1,", "\"schema\": 1, \"schema\": 1,"))
        },
        Negative("N09-forged-head-from", "head-from") { entry(it, "changed", PGCSB, "from", "f".repeat(64)) },
        Negative("N10-wrong-c1-predecessor", "stage-chain") { input -> manifest(input) { json ->
            val chain = json.getValue("stage_chain").jsonArray.toMutableList()
            val c1 = chain[1].jsonObject
            val rows = c1.getValue("changes").jsonArray.toMutableList()
            rows[0] = JsonObject(rows[0].jsonObject + ("from" to JsonPrimitive("ABSENT")))
            chain[1] = JsonObject(c1 + ("changes" to JsonArray(rows)))
            JsonObject(json + ("stage_chain" to JsonArray(chain)))
        } },
        Negative("N11-source-and-to-forged", "to-not-approved") { input ->
            val altered = append(input, PGCSB, "// forged normal bytes")
            entry(altered, "changed", PGCSB, "to", sha(altered.sources.getValue(PGCSB)))
        },
        Negative("N12-missing-caller-input", "source-keys") { it.copy(sources = it.sources - I2) },
        Negative("N13-existing-nontarget-bytes", "unchanged-baseline") { input ->
            input.copy(baseline = input.baseline + (BASELINE to (input.baseline.getValue(BASELINE) + byteArrayOf(10))))
        },
        Negative("N14-added-existing-overlap", "overlap") { input -> manifest(input) { json ->
            val added = json.getValue("added").jsonObject
            val forged = JsonObject(mapOf("from" to JsonPrimitive("ABSENT"), "to" to JsonPrimitive(approvedTo.getValue(PGCSB))))
            JsonObject(json + ("added" to JsonObject(added + (PGCSB to forged))))
        } }
    )
}
