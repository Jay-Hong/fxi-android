package com.jay.fxi

import com.jay.fxi.admission.ReleaseAdmission
import com.jay.fxi.data.auth.*
import com.jay.fxi.data.entitlements.*
import com.jay.fxi.data.graph.*
import com.jay.fxi.data.remote.*
import com.jay.fxi.di.EntitlementsModule
import com.jay.fxi.service.*
import java.io.File
import javax.inject.Provider
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class S6Krx3cOffContractTest {
    private fun marked(row: String, body: () -> Unit) {
        try { body() } catch (failure: Throwable) {
            if (failure is AssertionError && failure.message.orEmpty().startsWith("contract(")) throw failure
            throw AssertionError("contract($row): ${failure.message}", failure)
        }
    }
    private fun bytes(path: String, row: String): ByteArray = javaClass.classLoader!!.getResourceAsStream("krx/s63c/$path")?.use { it.readBytes() }
        ?: throw AssertionError("contract($row/resource): missing immutable clean0302 resource $path")
    private fun json(data: ByteArray, row: String): JsonObject = try { Json.parseToJsonElement(data.toString(Charsets.UTF_8)).jsonObject }
        catch (failure: Throwable) { throw AssertionError("contract($row/schema): malformed immutable resource", failure) }
    private fun provenance(path: String, output: ByteArray, row: String, probe: String, wrapper: String? = null): JsonObject {
        val p = json(bytes(path, row), row)
        assertEquals("contract($row/provenance): exact HEAD", S6PendingTap0302HeadProbe.HEAD, p["head_commit"]?.jsonPrimitive?.content)
        assertEquals("contract($row/provenance): exact0302 tree", S6Krx3cShellSourceContract.HEAD_TREE, p["tree"]?.jsonPrimitive?.content)
        assertEquals("contract($row/provenance): output SHA", S6Krx3cShellSourceContract.sha(output), p["output_sha256"]?.jsonPrimitive?.content)
        for (key in listOf("tree", "archive_sha256", "probe_source_sha256", "xml_sha256", "raw_output_sha256", "normalizer_sha256"))
            assertTrue("contract($row/provenance): $key recorded", p[key]?.jsonPrimitive?.content?.matches(Regex(if (key == "tree") "[0-9a-f]{40}" else "[0-9a-f]{64}")) == true)
        for (key in listOf("cwd", "jdk", "gradle", "sdk", "variant"))
            assertTrue("contract($row/provenance): $key recorded", p[key]?.jsonPrimitive?.content?.isNotBlank() == true)
        assertEquals("contract($row/provenance): successful HEAD execution", 0, p["rc"]?.jsonPrimitive?.int)
        assertTrue("contract($row/provenance): execution command recorded", p["command"]?.jsonArray?.isNotEmpty() == true)
        assertEquals("contract($row/provenance): same immutable probe source", S6Krx3cShellSourceContract.sha(
            if (row == "O04s") File(probe).readText().substringBefore("\n// S10-38 candidate checks.").toByteArray(Charsets.UTF_8)
            else File(probe).readBytes()), p["probe_source_sha256"]?.jsonPrimitive?.content)
        if (wrapper != null) assertEquals("contract($row/provenance): same immutable wrapper source", S6Krx3cShellSourceContract.sha(File(wrapper).readBytes()), p["wrapper_source_sha256"]?.jsonPrimitive?.content)
        return p
    }

    @Test fun o04g_clean0302GraphTraceEqualsConnectedOff() = marked("O04g") {
        val output = bytes("o04_graph_head_trace.json", "O04g")
        provenance("o04_graph_head_trace.provenance.json", output, "O04g", "src/test/java/com/jay/fxi/S6Krx3bO03HeadProbe.kt", "src/test/java/com/jay/fxi/S6Krx3cO04CaptureTest.kt")
        val frozen = json(output, "O04g")
        assertEquals("contract(O04g/schema): schema", JsonPrimitive(1), frozen["schema"])
        assertEquals("contract(O04g/head): HEAD", JsonPrimitive(S6PendingTap0302HeadProbe.HEAD), frozen["head"])
        val columns = frozen.getValue("columns").jsonObject
        assertEquals("contract(O04g/columns): exact17 graph columns", S6Krx3bO03HeadProbe.COLUMNS.toSet(), columns.keys)
        val approved = S1045GraphLabel.approved("O04g", columns)
        for (column in S6Krx3bO03HeadProbe.COLUMNS) {
            val same = S6Krx3bO03HeadProbe.trace(column)
            assertEquals("contract(O04g/$column): frozen actual HEAD equals candidate same probe", approved[column], same)
            assertEquals("contract(O04g/$column): connected candidate OFF equals HEAD", same, S6Krx3bO03HeadProbe.trace(column, ::connectedOffParts))
        }
    }

    @Test fun o04t_clean0302JvmTapTraceEqualsConnectedOff() = marked("O04t") {
        val output = bytes("o04_tap_head_trace.json", "O04t")
        val frozen = json(output, "O04t")
        assertEquals("contract(O04t/schema): schema", JsonPrimitive(1), frozen["schema"])
        assertEquals("contract(O04t/head): HEAD", JsonPrimitive(S6PendingTap0302HeadProbe.HEAD), frozen["head"])
        val profiles = frozen.getValue("profiles").jsonObject
        assertEquals("contract(O04t/profiles): both real D24 profiles mandatory", setOf("closed", "admitted"), profiles.keys)
        val prov = json(bytes("o04_tap_head_trace.provenance.json", "O04t"), "O04t")
        assertEquals("contract(O04t/provenance): bundle SHA", S6Krx3cShellSourceContract.sha(output), prov["output_sha256"]?.jsonPrimitive?.content)
        for (profile in listOf("closed", "admitted")) {
            val raw = bytes("o04_tap_${profile}.json", "O04t")
            val p = provenance("o04_tap_${profile}.provenance.json", raw, "O04t/$profile", "src/test/java/com/jay/fxi/service/S6PendingTap0302HeadProbe.kt")
            assertEquals("contract(O04t/$profile): runtime profile from real variant", profile, json(raw, "O04t")["d24_profile"]?.jsonPrimitive?.content)
            assertEquals("contract(O04t/$profile): bundle retains full raw trace", json(raw, "O04t"), profiles[profile])
            assertEquals("contract(O04t/$profile): provenance profile", profile, p["d24_profile"]?.jsonPrimitive?.content)
        }
        val profile = if (ReleaseAdmission.isOpen) "admitted" else "closed"
        val same = S6PendingTap0302HeadProbe.trace()
        assertEquals("contract(O04t/$profile): frozen HEAD equals candidate same probe", profiles[profile], same)
        var pac = 0; var auth = 0; var fences = 0
        fun connected() = AlertEventBus(KrxContestSwitch.OFF,
            Provider<PremiumAccessCoordinator> { pac++; throw AssertionError("contract(O04t/OFF): PAC provider resolved") },
            Provider<AuthTokenProvider> { auth++; throw AssertionError("contract(O04t/OFF): auth provider resolved") },
            Provider<AuthFenceStream> { fences++; throw AssertionError("contract(O04t/OFF): fence provider resolved") })
        assertEquals("contract(O04t/$profile): connected production OFF public runtime", same, S6PendingTap0302HeadProbe.trace(::connected))
        val bus = connected()
        assertFalse("contract(O04t/OFF): injected shared OFF getter", bus.pendingTapEnabled)
        assertEquals("contract(O04t/OFF): report has no owner activity", PendingTapPurgeReport(), bus.pendingTapReport())
        assertEquals("contract(O04t/OFF): PAC/auth/fence observer/metadata/settings/token additional resolution zero", listOf(0, 0, 0), listOf(pac, auth, fences))
    }

    @Test fun o04s_androidOffFragmentsMatchFrozenOrApprovedBytes() = verifyO04sBytes()

    internal fun verifyO04sBytes() = marked("O04s") {
        val indexBytes = bytes("off_shells/index.json", "O04s")
        provenance("off_shells/provenance.json", indexBytes, "O04s", "src/test/java/com/jay/fxi/S6Krx3cShellSourceContract.kt", "src/test/java/com/jay/fxi/S6Krx3cO04CaptureTest.kt")
        val index = json(indexBytes, "O04s")
        assertEquals("contract(O04s/schema): schema", JsonPrimitive(1), index["schema"])
        assertEquals("contract(O04s/head): exact0302", JsonPrimitive(S6PendingTap0302HeadProbe.HEAD), index["head"])
        assertEquals("contract(O04s/kind): static evidence never native runtime", JsonPrimitive("STATIC_ORIGINAL"), index["evidence_kind"])
        assertEquals("contract(O04s/full-source): exact0302 full-source SHA map", S6Krx3cShellSourceContract.HEAD_SOURCE_SHA,
            index.getValue("sources").jsonObject.mapValues { it.value.jsonPrimitive.content })
        val source = S6Krx3cShellSourceContract.load()
        val spans = S6Krx3cShellSourceContract.spans(source, true)
        assertEquals("contract(O04s/columns): four bodies plus five auxiliaries", spans.keys, index.getValue("spans").jsonObject.keys)
        // S7-E5c: the pinned approved list is checked before it is used; it names exactly the FCM builder, parser and clear spans.
        val (approvalErrors, approvals) = PostS6ApprovedDelta.o04sApproved(PostS6ApprovedDelta.o04sRaw())
        assertEquals("contract(O04s/approved): the S7-E5c span exception validates against its pin", emptyList<String>(), approvalErrors)
        assertEquals("contract(O04s/approved): exactly three spans", PostS6ApprovedDelta.O04S_SPANS, approvals!!.keys)
        for ((id, span) in spans) {
            val frozen = bytes("off_shells/$id.raw", "O04s/$id")
            val entry = index.getValue("spans").jsonObject.getValue(id).jsonObject
            assertEquals("contract(O04s/$id): source locator", span.source, entry["source"]?.jsonPrimitive?.content)
            assertEquals("contract(O04s/$id): raw length", frozen.size, entry["length"]?.jsonPrimitive?.int)
            assertEquals("contract(O04s/$id): immutable raw hash", S6Krx3cShellSourceContract.sha(frozen), entry["sha256"]?.jsonPrimitive?.content)
            assertTrue("contract(O04s/$id): original byte offset recorded", entry["offset"]?.jsonPrimitive?.int?.let { it >= 0 } == true)
            assertEquals("contract(O04s/$id): exact frozen bytes including indentation/comments/literals, or the S7-E5c approved bytes (parser requires the S7-E5c list pin, S8-6 without the insertion, and S9-5 in full)",
                emptyList<String>(), PostS6ApprovedDelta.o04sSpanErrors(id, frozen, entry["sha256"]?.jsonPrimitive?.content, span.raw, approvals))
        }
        val tricky = "fun boundary() { val text = \"}\"; val raw = \"\"\"{ }\"\"\"; /* { /* } */ } */ val c = '}' }"
        val actual = S6Krx3cShellSourceContract.function(tricky, "boundary").raw
        assertTrue("contract(O04s/lexer): literals and nested comments preserved raw", actual.contains("/* { /* } */ } */"))
        assertFalse("contract(O04s/negative): same raw comparison rejects conditional consume", spans.getValue("Root").raw == spans.getValue("Root").raw.replace("alertEventBus?.emit(event)", "if (alertEventBus?.emit(event) == true)"))
    }

    @Test fun o04s_onlyListedSpansMayChange_theParserNeedsItsPinnedPredecessorAndSuccessor_andEachRuleRefusesItsViolation() = verifyO04sNegativeControls()

    internal fun verifyO04sNegativeControls() = marked("O04s") {
        val index = json(bytes("off_shells/index.json", "O04s"), "O04s").getValue("spans").jsonObject
        val spans = S6Krx3cShellSourceContract.spans(S6Krx3cShellSourceContract.load(), true)
        val raw = PostS6ApprovedDelta.o04sRaw()
        val approvals = checkNotNull(PostS6ApprovedDelta.o04sApproved(raw).second)
        fun errors(id: String, frozen: ByteArray = bytes("off_shells/$id.raw", "O04s/$id"), actual: String = spans.getValue(id).raw,
            list: Map<String, PostS6ApprovedDelta.O04sApproval> = approvals) =
            PostS6ApprovedDelta.o04sSpanErrors(id, frozen, index.getValue(id).jsonObject["sha256"]?.jsonPrimitive?.content, actual, list)
        for (id in spans.keys) assertEquals("contract(O04s/control): $id passes unaltered", emptyList<String>(), errors(id))
        val parser = approvals.getValue("parser")
        val wrong = PostS6ApprovedDelta.O04sApproval(parser.frozenSha256, "0".repeat(64))
        assertEquals("contract(O04s/S8-6): wrong predecessor", listOf("o04s-predecessor parser"),
            errors("parser", list = approvals + ("parser" to wrong)))
        val actualParser = spans.getValue("parser").raw
        assertEquals("contract(O04s/S9-5): changed predecessor", listOf("o04s-predecessor parser"),
            errors("parser", actual = actualParser + " "))
        val addition = "        if (AlertFamilyRefresherRegistry.consumeComparisonTap(\n                AndroidAlertTapExtras(intent),\n                shouldStartAppOwnedServices(ReleaseAdmission.isOpen, BuildConfig.BENCHMARK_NO_DATA_MODE)\n            ) { alertFamiliesProvider.get() }) return null\n"
        val prior = actualParser.replaceFirst(addition, "")
        assertEquals("S8-6 alone", listOf("o04s-predecessor parser"), errors("parser", actual = prior))
        assertEquals("moved insertion", listOf("o04s-approved parser"), errors("parser", actual = prior + addition))
        assertEquals("contract(O04s/S8-6): successor under another id", listOf("o04s-approved clear"),
            errors("clear", actual = actualParser))
        assertEquals("contract(O04s/negative): an approved span with one more byte", listOf("o04s-approved FCM"), errors("FCM", actual = spans.getValue("FCM").raw + " "))
        assertEquals("contract(O04s/negative): an unapproved span changed", listOf("o04s-bytes cold"), errors("cold", actual = spans.getValue("cold").raw + " "))
        assertEquals("contract(O04s/negative): the frozen raw of an approved span altered", listOf("o04s-frozen parser"),
            errors("parser", frozen = bytes("off_shells/parser.raw", "O04s/parser") + byteArrayOf(32)))
        val tampered = raw.toString(Charsets.UTF_8).replace("\"unit\": \"S7-E5c\"", "\"unit\": \"S7-E5c \"").toByteArray()
        assertEquals("contract(O04s/negative): the approved list edited", null, PostS6ApprovedDelta.o04sApproved(tampered).second)
        assertTrue("contract(O04s/negative): the pin refuses it", "o04s-pin" in PostS6ApprovedDelta.o04sApproved(tampered).first)
        val root = Json.parseToJsonElement(raw.toString(Charsets.UTF_8)).jsonObject
        val extra = JsonObject(root + ("cold" to root.getValue("FCM"))).toString().toByteArray()
        assertTrue("contract(O04s/negative): an unlisted span id added", PostS6ApprovedDelta.o04sApproved(extra, null).first.any { it.startsWith("o04s-spans") })
        val otherUnit = JsonObject(root + ("FCM" to JsonObject(root.getValue("FCM").jsonObject + ("unit" to JsonPrimitive("S7-E5d"))))).toString().toByteArray()
        assertEquals("contract(O04s/negative): another unit", listOf("o04s-unit FCM"), PostS6ApprovedDelta.o04sApproved(otherUnit, null).first)
        val text = raw.toString(Charsets.UTF_8)
        val hash = checkNotNull(Regex("\"approved_sha256\": \"([0-9a-f]+)\"").find(text)).groups[1]!!
        val upper = text.replaceRange(hash.range, hash.value.uppercase())
        assertTrue("contract(O04s/negative): an upper-case hash", PostS6ApprovedDelta.o04sApproved(upper.toByteArray(), null).first.any { it.startsWith("o04s-hash-form") })
        val duplicate = raw.toString(Charsets.UTF_8).replaceFirst("\"unit\": \"S7-E5c\",", "\"unit\": \"S7-E5c\", \"unit\": \"S7-E5c\",").toByteArray()
        assertTrue("contract(O04s/negative): a duplicate key", PostS6ApprovedDelta.o04sApproved(duplicate, null).first.any { it.startsWith("o04s-duplicate-key") })
        assertEquals("contract(O04s/negative): an empty approved list gives the approved spans no pass", listOf("o04s-bytes clear"), errors("clear", list = emptyMap()))
    }

    /**
     * Gap G15 (`s7e5c_gaphunt.codex.r1.md` §3): the approved list's schema is closed, every negative on its own, and an approved
     * span's frozen raw is bound to the 0302 index independently of the list. Each altered input is checked without the pin.
     */
    @Test fun `S7E5C_G15 o04s schema is closed and the frozen index is independent`() = marked("O04s") {
        val raw = PostS6ApprovedDelta.o04sRaw()
        val root = Json.parseToJsonElement(raw.toString(Charsets.UTF_8)).jsonObject
        for (pin in listOf(PostS6ApprovedDelta.O04S_APPROVED_SHA256, null)) {
            val (found, approvals) = PostS6ApprovedDelta.o04sApproved(raw, pin)
            assertEquals("contract(O04s/control): the unaltered list validates (pin $pin)", emptyList<String>(), found)
            assertEquals("contract(O04s/control): exactly three spans (pin $pin)", PostS6ApprovedDelta.O04S_SPANS, approvals?.keys)
        }
        fun refused(label: String, altered: ByteArray, expected: List<String>) {
            val (found, approvals) = PostS6ApprovedDelta.o04sApproved(altered, null)
            assertEquals("contract(O04s/negative): $label", expected, found)
            assertEquals("contract(O04s/negative): $label gives no list", null, approvals)
        }
        fun encoded(json: JsonObject) = json.toString().toByteArray()
        val required = listOf("unit", "frozen_sha256", "approved_sha256")
        for (id in PostS6ApprovedDelta.O04S_SPANS) {
            val entry = root.getValue(id).jsonObject
            assertEquals("contract(O04s/control): $id has exactly the three keys", required.toSet(), entry.keys)
            refused("$id with an extra key", encoded(JsonObject(root + (id to JsonObject(entry + ("note" to JsonPrimitive("x")))))),
                listOf("o04s-entry $id"))
            for (key in required) refused("$id without $key", encoded(JsonObject(root + (id to JsonObject(entry - key)))), listOf("o04s-entry $id"))
            refused("$id not an object", encoded(JsonObject(root + (id to JsonPrimitive("S7-E5c")))), listOf("o04s-entry $id"))
            refused("$id span missing", encoded(JsonObject(root - id)), listOf("o04s-spans ${(PostS6ApprovedDelta.O04S_SPANS - id).sorted()}"))
            for (hashKey in listOf("frozen_sha256", "approved_sha256")) {
                val hash = entry.getValue(hashKey).jsonPrimitive.content
                for ((form, value) in listOf<Pair<String, JsonElement>>(
                    "short" to JsonPrimitive(hash.dropLast(1)), "long" to JsonPrimitive(hash + "0"),
                    "upper-case" to JsonPrimitive(hash.uppercase()), "a number" to JsonPrimitive(1), "null" to JsonNull
                )) refused("$id $hashKey $form", encoded(JsonObject(root + (id to JsonObject(entry + (hashKey to value))))), listOf("o04s-hash-form $id"))
            }
        }
        refused("no span at all", encoded(JsonObject(emptyMap())), listOf("o04s-spans []"))
        val text = raw.toString(Charsets.UTF_8)
        assertEquals("premise: one unit line per span", 3, Regex("\"unit\": \"S7-E5c\",").findAll(text).count())
        val escaped = text.replaceFirst("\"unit\": \"S7-E5c\",", "\"unit\": \"S7-E5c\", \"\\u0075nit\": \"S7-E5c\",")
        refused("an escaped duplicate key", escaped.toByteArray(), listOf("o04s-duplicate-key unit"))
        val approvals = checkNotNull(PostS6ApprovedDelta.o04sApproved(raw).second)
        val index = json(bytes("off_shells/index.json", "O04s"), "O04s").getValue("spans").jsonObject
        val spans = S6Krx3cShellSourceContract.spans(S6Krx3cShellSourceContract.load(), true)
        for (id in PostS6ApprovedDelta.O04S_SPANS) {
            val frozen = bytes("off_shells/$id.raw", "O04s/$id")
            val indexed = index.getValue(id).jsonObject["sha256"]?.jsonPrimitive?.content
            assertEquals("contract(O04s/control): $id frozen raw is the indexed one", S6Krx3cShellSourceContract.sha(frozen), indexed)
            assertEquals("contract(O04s/control): $id passes with its index", emptyList<String>(),
                PostS6ApprovedDelta.o04sSpanErrors(id, frozen, indexed, spans.getValue(id).raw, approvals))
            for (other in listOf("0".repeat(63) + "1", null)) assertEquals("contract(O04s/negative): $id with the index alone naming another raw ($other)",
                listOf("o04s-frozen $id"), PostS6ApprovedDelta.o04sSpanErrors(id, frozen, other, spans.getValue(id).raw, approvals))
        }
    }

    @Test fun o05_realSharedSwitchAndShellWiringAreExact() = marked("O05") {
        val module = File("src/main/java/com/jay/fxi/di/EntitlementsModule.kt").readText()
        assertSame("contract(O05/DI): provider returns the one ON object", KrxContestSwitch.ON, EntitlementsModule.provideKrxContestSwitch())
        val busSource = File("src/main/java/com/jay/fxi/service/AlertEventBus.kt").readText()
        val stripped = S6Krx3cShellSourceContract.mask(busSource, false)
        assertTrue("contract(O05/mode): getter reads only same injected switch", Regex("pendingTapEnabled\\s*:\\s*Boolean\\s+get\\(\\)\\s*=\\s*krxContestSwitch\\.enabled\\b").containsMatchIn(stripped))
        // The whole argument: a copy of the provider's switch is another switch.
        fun sharedArgument(text: String) = Regex("krxContest\\s*=\\s*provideKrxContestSwitch\\(\\)\\s*[,)]").containsMatchIn(S6Krx3cShellSourceContract.mask(text))
        assertTrue("contract(O05/DI): explicit shared PAC argument", sharedArgument(module))
        for (copied in listOf(".copy(enabled = false)", ".copy()")) assertFalse("contract(O05/DI-control): same scan rejects the provider's $copied",
            sharedArgument(module.replace("krxContest = provideKrxContestSwitch()", "krxContest = provideKrxContestSwitch()$copied")))
        fun independentSwitch(text: String) = Regex("(?<![A-Za-z_0-9])KrxContestSwitch\\s*\\(")
            .containsMatchIn(S6Krx3cShellSourceContract.mask(text))
        val providerControl = "fun provideKrxContestSwitch(): KrxContestSwitch = KrxContestSwitch.ON\n" +
            "val pac = provideKrxContestSwitch()"
        assertFalse("contract(O05/DI-control): provider declaration/call is not a constructor", independentSwitch(providerControl))
        assertFalse("contract(O05/DI-control): larger identifier is not a constructor", independentSwitch("val x = otherKrxContestSwitch(" + "true)"))
        assertTrue("contract(O05/DI-control): same scan detects inserted standalone constructor",
            independentSwitch(providerControl + "\nval injected = KrxContestSwitch(" + "true)"))
        assertTrue("contract(O05/DI-control): same scan detects qualified constructor",
            independentSwitch("val injected = com.jay.fxi.data.entitlements.KrxContestSwitch(enabled = " + "true)"))
        assertFalse("contract(O05/DI): the module builds no switch of its own", independentSwitch(module))
        assertTrue("contract(O05/DI-control): actual module plus constructor is rejected",
            independentSwitch(module + "\nval injected = KrxContestSwitch(" + "true)"))
        val rootControl = S6Krx3cShellArgumentContract.ROOT_ARGUMENT_CONTROL
        val warmControl = S6Krx3cShellArgumentContract.WARM_ARGUMENT_CONTROL
        assertTrue("contract(O05/root-arguments): API-locked positive control", S6Krx3cShellArgumentContract.rootArguments(rootControl))
        for ((column, changed) in listOf(
            "wrong-event" to rootControl.replace("forwardRoot(event,", "forwardRoot(otherEvent,"),
            "foreign-custody" to rootControl.replace("alertEventBus::forwardPendingTap", "otherBus::forwardPendingTap"),
            "constant-custody" to rootControl.replace("alertEventBus::forwardPendingTap", "{ true }"),
            "stale-current" to rootControl.replace("pendingAlertEvent?.value", "pendingEvent"),
            "wrong-current-ticket" to rootControl.replace("?.value, expected", "?.value, otherTicket"),
            "unconditional-slot" to rootControl.replace("if (AlertTapEntry.clearSlot(pendingAlertEvent?.value, expected) == null)", ""),
            "callback-outside-gate" to rootControl + "\nonPendingAlertEventConsumed()",
            "fake-comment-only" to "/* $rootControl */"))
            assertFalse("contract(O05/root-$column): same argument parser rejects wrong binding", S6Krx3cShellArgumentContract.rootArguments(changed))
        assertTrue("contract(O05/warm-arguments): API-locked positive control", S6Krx3cShellArgumentContract.warmArguments(warmControl))
        for ((column, changed) in listOf(
            "recaptured" to warmControl.replace("tapContext)", "intake.context())"),
            "wrong-extras" to warmControl.replace("Extras(intent)", "Extras(otherIntent)"),
            "wrong-bus" to warmControl.replace("alertEventBusProvider", "otherBusProvider"),
            "unbound-intake" to warmControl.replace("alertEventBusProvider.get().pendingTapIntake()", "otherIntake"),
            "swapped" to "AlertTapEntry.intakeWarm(alertEventBusProvider.get().pendingTapIntake(), AndroidAlertTapExtras(intent))"))
            assertFalse("contract(O05/warm-$column): same argument parser rejects wrong binding", S6Krx3cShellArgumentContract.warmArguments(changed))
        val sources = S6Krx3cShellSourceContract.load()
        val exactBindings = S6Krx3cShellArgumentContract.wiring(sources)
        val legacyWiring = S6Krx3cShellSourceContract.wiring(sources)
        // The stronger argument parser accepts either a bound method reference or its one-argument
        // lambda. It replaces only this legacy textual call-presence check, never another issue.
        val wiring = legacyWiring.filterNot { exactBindings && it == "Root uses custody dispatch and conditional slot operation" }
        assertEquals("contract(O05/shell): exact guards/calls/arguments/custody/order/bypass inventory", emptyList<String>(), wiring)
        assertTrue("contract(O05/shell-arguments): actual Root/warm bindings pass the same exact argument parser", exactBindings)
        val registry = File("src/main/java/com/jay/fxi/data/alerts/AlertFamilyRefresherRegistry.kt").readText()
        assertTrue("contract(O05): earliest context and installed registry collector",
            S6Krx3cShellSourceContract.frozenTapWiring(sources.getValue("MainActivity.kt"), registry))
        val warmPath = "MainActivity.kt"
        val warm = sources.getValue(warmPath)
        val bypass = sources + (warmPath to warm.replace("AlertTapEntry.intakeWarm", "alertEventBusProvider.get().emit"))
        assertTrue("contract(O05/μ35): same validator rejects native warm bypass", S6Krx3cShellSourceContract.wiring(bypass).isNotEmpty())
        val cancel = sources + (warmPath to warm.replace("handleNotificationIntent(intent, tapContext)", "handleNotificationIntent(intent, tapContext)\n        notificationManager.cancelAll()"))
        assertTrue("contract(O05/μ34): same validator rejects untapped tray cancellation", S6Krx3cShellSourceContract.wiring(cancel).isNotEmpty())
        for (call in listOf("intakeNew", "intakeWarm", "forwardRoot", "copyForegroundClassification")) {
            val mutated = sources.mapValues { it.value.replace("AlertTapEntry.$call", "FakeEntry.$call") }
            assertTrue("contract(O05/$call): token-only fake caller rejected", S6Krx3cShellSourceContract.wiring(mutated).isNotEmpty())
        }
        val consumer = File("src/main/java/com/jay/fxi/ui/viewmodel/AlertViewModel.kt").readText()
        assertTrue("contract(O05/consumer): actual consumer registration/receipt/finally detach", S6Krx3cShellSourceContract.consumer(consumer))
        assertFalse("contract(O05/consumer): null bank action cannot ACK", S6Krx3cShellSourceContract.consumer(consumer + "\nfun bad() { when (x) { null -> AlertTapReceipt.HANDLED } }"))
        val adapter = File("src/main/java/com/jay/fxi/service/AndroidAlertTapExtras.kt").readText()
        assertTrue("contract(O05/adapter): exact typed native mapping", S6Krx3cShellSourceContract.adapter(adapter))
        assertFalse("contract(O05/adapter): wrong getter argument rejected", S6Krx3cShellSourceContract.adapter(adapter.replace("getIntExtra(key, default)", "getIntExtra(\"wrong\", default)")))
        for (path in listOf("service/AlertTapEntry.kt", "service/PendingAlertTapOwner.kt")) {
            val source = S6Krx3cShellSourceContract.mask(File("src/main/java/com/jay/fxi/$path").readText())
            assertFalse("contract(O05/$path): pure decisions no native/repository/network dependencies", Regex("\\b(?:android|retrofit2|okhttp3|repository)\\b").containsMatchIn(source))
        }
        // Public noarg shape must keep compiling, and carrier has no payload field or direct bank action.
        AlertEventBus()
        val carrier = AlertEvent.PendingTap(AlertTapTicket("foreign", 1))
        assertNull("contract(O05/carrier): bankAction cannot unwrap opaque ticket", AlertPushRouting.bankAction(carrier))
        fun storedFields(type: Class<*>) = type.declaredFields
            .filter { !it.isSynthetic && !it.name.startsWith('$') }.map { it.name }.sorted()
        fun onlyTicket(type: Class<*>) = storedFields(type) == listOf("ticket")
        class TicketControl(val ticket: AlertTapTicket)
        class RawLeakControl(val ticket: AlertTapTicket, val raw: AlertEvent)
        class MetadataLeakControl(val ticket: AlertTapTicket, val metadata: AlertTapMetadata)
        assertTrue("contract(O05/carrier-control): same field scan accepts ticket-only class", onlyTicket(TicketControl::class.java))
        assertEquals("contract(O05/carrier-control): real raw field remains visible", listOf("raw", "ticket"), storedFields(RawLeakControl::class.java))
        assertFalse("contract(O05/carrier-control): same scan rejects added raw payload", onlyTicket(RawLeakControl::class.java))
        assertEquals("contract(O05/carrier-control): real metadata remains visible", listOf("metadata", "ticket"), storedFields(MetadataLeakControl::class.java))
        assertFalse("contract(O05/carrier-control): same scan rejects added metadata", onlyTicket(MetadataLeakControl::class.java))
        assertEquals("contract(O05/carrier): only ticket is stored", listOf("ticket"), storedFields(carrier.javaClass))
        KrxContestWiringContractTest().KW02_productionNeverEnablesTheContest()
        KrxContestWiringContractTest().KW11_theSnapshotIsSuppliedOnlyByThePublishedValue()
        KrxSessionWiringContractTest().z01_alphaProductionIsOff_withoutKrxProducer()
    }

    @Test fun o06_exactSourceInventoryRejectsExpansion() = marked("O06") {
        val actual = S6Krx3bOffWiringContractTest.sourceInventory()
        fun fingerprint(map: Map<String, String>): String {
            // Post-S6 (user decision s6freeze A): only exactly approved bytes are projected back; a changed one stays visible.
            val actualHashes = PostS6ApprovedDelta.project(map.mapValues { (_, text) -> S6Krx3cShellSourceContract.sha(text.toByteArray(Charsets.UTF_8)) })
            val legacyHashes = S64bFixtureDelta.normalizeForLegacyFingerprint(actualHashes)
            return S6Krx3cShellSourceContract.sha(legacyHashes.keys.filter { it !in (NORMAL + S6Krx3bOffWiringContractTest.S64A_DELTA) }.sorted()
                .joinToString("") { "$it\u0000${legacyHashes.getValue(it)}\n" }.toByteArray(Charsets.UTF_8))
        }
        val raw = actual.keys.associateWith { File(it).readText(Charsets.UTF_8) }
        PostS6ApprovedDelta.requireExact(PostS6ApprovedDelta.actualSources())
        assertTrue("contract(O06/normal): exact10 production files exist", NORMAL.all { it in actual })
        assertEquals("contract(O06/protected): exact349 unchanged production files", 349, S64bFixtureDelta.normalizeForLegacyFingerprint(PostS6ApprovedDelta.project(raw.mapValues { (_, text) -> S6Krx3cShellSourceContract.sha(text.toByteArray(Charsets.UTF_8)) })).keys.count { it !in (NORMAL + S6Krx3bOffWiringContractTest.S64A_DELTA) })
        assertEquals("contract(O06/raw): protected HEAD fingerprint", PROTECTED, fingerprint(raw))
        val protected = raw.keys.first { it !in (NORMAL + S6Krx3bOffWiringContractTest.S64A_DELTA + S64bFixtureDelta.ADDED + PostS6ApprovedDelta.ledger().final.keys) }
        assertNotEquals("contract(O06/μ32): same fingerprint rejects one protected-file bypass", PROTECTED, fingerprint(raw + (protected to raw.getValue(protected) + "\nval bypass = true\n")))
        assertNotEquals("contract(O06/new-file): allowed directory is not permission to add files", PROTECTED, fingerprint(raw + ("src/main/java/com/jay/fxi/service/Bypass.kt" to "val bypass = true")))
        S6Krx3bOffWiringContractTest().o08_sourceInventoriesRejectUnapprovedExpansion()
        S6KrxOffWiringContractTest().o06_sourceBoundary_isExactAndStillOff()
    }

    companion object {
        internal val NORMAL = listOf("MainActivity.kt", "ui/screen/RootScreen.kt", "service/AlertEventBus.kt", "service/AlertPushRouting.kt",
            "service/FXiMessagingService.kt", "ui/viewmodel/AlertViewModel.kt", "di/EntitlementsModule.kt", "service/PendingAlertTapOwner.kt",
            "service/AlertTapEntry.kt", "service/AndroidAlertTapExtras.kt").map { "src/main/java/com/jay/fxi/$it" }.toSet()
        internal const val PROTECTED = "a55c33da13481077da9c6ed63845bb34eae9f9718f3f61ec1c6f114b4a7b8992"
    }
    private fun connectedOffParts(g: O03HeadWorld): O03HeadParts = object : O03HeadParts {
        private val actual = g.assembly(g::graphSnapshot)
        private var captures = 0
        private var cutoffs = 0
        private val ingress = object : KrxGraphIngress {
            override fun capture(scope: com.jay.fxi.data.entitlements.purge.KrxMemoryScope) =
                actual.krxGraphIngress.capture(scope).also { captures++ }
            override fun topicUnavailable(original: com.jay.fxi.data.entitlements.purge.KrxMemoryScope?) =
                actual.krxGraphIngress.topicUnavailable(original).also { cutoffs++ }
        }
        override val fences get() = actual.fences
        override val accessGate get() = actual.gate
        override val record get() = actual.recorder
        override val requests get() = actual.coordinator
        override val inputSink get() = actual.sink
        private val input = DetachableTopicGraphSink(inputSink, ingress)
        override lateinit var runtime: TopicRuntime
        override fun startGraph(deferSink: Boolean) {
            if (!deferSink) actual.start()
            else { requests.start(); record.start() }
        }
        override fun startSession(leaseSeconds: Long) {
            runtime = g.session.runtimeFactory().create(input, fences, ingress)
            g.startSession(this, runtime, leaseSeconds)
        }
        override fun seededRequests() = g.seededRequests(this)
        override fun verifyOff() {
            g.eq("OFF source capture calls zero", 0, captures)
            g.eq("OFF D1 ingress calls zero", 0, cutoffs)
            g.eq("OFF gate cutoff revision zero", 0L, accessGate.krxGraphRevisions.value)
            g.yes("OFF has no original KRX sidecars", record.state.value.krxSeriesOwners.isEmpty() &&
                record.state.value.krxUntransferred.isEmpty() && record.state.value.pending.krxLost.isEmpty())
        }
        override suspend fun closeParts() = actual.close()
    }

}

/** O05-specific parser is separate from the immutable HEAD extractor/probe source. */
internal object S6Krx3cShellArgumentContract {
    private fun mask(source: String) = S6Krx3cShellSourceContract.mask(source)
    private fun close(source: String, open: Int, left: Char = '{', right: Char = '}') = S6Krx3cShellSourceContract.close(source, open, left, right)
    private fun compact(source: String) = S6Krx3cShellSourceContract.mask(source, false).replace(Regex("\\s+"), "")
    private fun calls(source: String, name: String) = Regex("\\b${Regex.escape(name)}\\s*\\(").findAll(mask(source)).count()
    /** Split only syntax boundaries; literal/comment text never supplies a call or argument. */
    private fun splitArguments(raw: String): List<String> {
        val code = mask(raw); val result = mutableListOf<String>(); var start = 0; var i = 0
        while (i < code.length) {
            when (code[i]) {
                '(' -> i = close(raw, i, '(', ')')
                '{' -> i = close(raw, i)
                '[' -> i = close(raw, i, '[', ']')
                ',' -> { result += raw.substring(start, i).trim(); start = i + 1 }
            }
            i++
        }
        val last = raw.substring(start).trim()
        if (last.isNotEmpty()) result += last
        return result
    }
    private fun arguments(body: String, callee: String, parameters: List<String>): Map<String, String>? {
        val code = mask(body)
        val found = Regex("(?<![A-Za-z_0-9.])${Regex.escape(callee)}\\s*\\(").findAll(code).toList()
        if (found.size != 1) return null
        val open = code.indexOf('(', found.single().range.first)
        val end = close(body, open, '(', ')')
        val supplied = splitArguments(body.substring(open + 1, end)).toMutableList()
        var trailing = end + 1
        while (trailing < code.length && code[trailing].isWhitespace()) trailing++
        if (code.getOrNull(trailing) == '{') supplied += parameters.last() + " = " + body.substring(trailing, close(body, trailing) + 1)
        val answer = linkedMapOf<String, String>(); var positional = 0
        for (arg in supplied) {
            val named = Regex("^([A-Za-z_][A-Za-z_0-9]*)\\s*=(?!=)").find(mask(arg))
            val name = if (named != null) named.groupValues[1] else parameters.getOrNull(positional++) ?: return null
            if (name !in parameters || name in answer) return null
            answer[name] = if (named == null) arg else arg.substring(named.range.last + 1).trim()
        }
        return answer.takeIf { it.keys == parameters.toSet() }
    }
    /** Resolve simple immutable local aliases only; mutable/duplicate/shadow bindings are rejected. */
    private fun resolve(expression: String, body: String, seen: Set<String> = emptySet()): String? {
        val expressionCode = compact(expression)
        if (!expressionCode.matches(Regex("[A-Za-z_][A-Za-z_0-9]*"))) return expressionCode
        if (expressionCode in seen) return null
        val matches = Regex("\\b(?:val|var)\\s+${Regex.escape(expressionCode)}\\s*=").findAll(mask(body)).toList()
        if (matches.isEmpty()) return expressionCode
        if (matches.size != 1 || !matches.single().value.trimStart().startsWith("val ")) return null
        val begin = matches.single().range.last + 1; val code = mask(body); var end = begin
        while (end < code.length) {
            if (code[end] == '\n' || code[end] == ';') break
            when (code[end]) {
                '(' -> end = close(body, end, '(', ')')
                '{' -> end = close(body, end)
                '[' -> end = close(body, end, '[', ']')
            }
            end++
        }
        return resolve(body.substring(begin, end).trim(), body, seen + expressionCode)
    }
    private fun lambda(expression: String): Pair<String, String>? {
        val code = mask(expression).trim()
        if (!code.startsWith('{') || !code.endsWith('}')) return null
        val raw = expression.trim().substring(1, expression.trim().length - 1)
        val head = Regex("^\\s*([A-Za-z_][A-Za-z_0-9]*)\\s*->").find(mask(raw))
        return if (head == null) "it" to raw else head.groupValues[1] to raw.substring(head.range.last + 1)
    }
    fun warmArguments(on: String): Boolean = try {
        val args = arguments(on, "AlertTapEntry.intakeWarm", listOf("extras", "intake", "context"))
        args != null && resolve(args.getValue("context"), on) == "tapContext" && resolve(args.getValue("extras"), on) == "AndroidAlertTapExtras(intent)" &&
            resolve(args.getValue("intake"), on).let { resolved ->
                resolved == "alertEventBusProvider.get().pendingTapIntake()" ||
                    // One immutable bus alias must resolve to the same injected singleton provider.
                    Regex("([A-Za-z_][A-Za-z_0-9]*)\\.pendingTapIntake\\(\\)").matchEntire(resolved.orEmpty())?.groupValues?.get(1)
                        ?.let { resolve(it, on) == "alertEventBusProvider.get()" } == true
            }
    } catch (_: IllegalArgumentException) { false } catch (_: IllegalStateException) { false }
    fun rootArguments(on: String): Boolean = try {
        val args = arguments(on, "AlertTapEntry.forwardRoot", listOf("event", "hasCustody", "consumeSlot"))
        if (args == null) false else {
            val event = resolve(args.getValue("event"), on)
            val custody = compact(args.getValue("hasCustody"))
            val custodyLambda = lambda(args.getValue("hasCustody"))
            val custodyExact = custody == "alertEventBus::forwardPendingTap" || custodyLambda?.let { (parameter, code) ->
                compact(code) == "alertEventBus.forwardPendingTap($parameter)"
            } == true
            val slot = lambda(args.getValue("consumeSlot"))
            val slotExact = slot?.let { (expected, code) ->
                val required = "if(AlertTapEntry.clearSlot(pendingAlertEvent?.value,$expected)==null)"
                val normalized = compact(code)
                normalized == required + "onPendingAlertEventConsumed()" || normalized == required + "{onPendingAlertEventConsumed()}"
            } == true
            (event == "pendingEvent" || event == "pendingEvent?:return@LaunchedEffect") && custodyExact && slotExact &&
                calls(on, "onPendingAlertEventConsumed") == 1 && calls(on, "clearSlot") == 1
        }
    } catch (_: IllegalArgumentException) { false } catch (_: IllegalStateException) { false }
    internal val ROOT_ARGUMENT_CONTROL = """
        val event = pendingEvent ?: return@LaunchedEffect
        AlertTapEntry.forwardRoot(event, hasCustody = alertEventBus::forwardPendingTap, consumeSlot = { expected ->
            if (AlertTapEntry.clearSlot(pendingAlertEvent?.value, expected) == null) onPendingAlertEventConsumed()
        })
    """.trimIndent()
    internal val WARM_ARGUMENT_CONTROL = """
        AlertTapEntry.intakeWarm(AndroidAlertTapExtras(intent), alertEventBusProvider.get().pendingTapIntake(), tapContext)
    """.trimIndent()


    fun wiring(sources: Map<String, String>): Boolean = try {
        fun on(body: String, root: Boolean): String {
            val guard = if (root) Regex("""if\s*\(\s*alertEventBus\?\.pendingTapEnabled\s*==\s*true\s*\)""")
                else Regex("""if\s*\(\s*krxContestSwitch\.enabled\s*\)""")
            val code = mask(body)
            val found = guard.findAll(code).toList()
            require(found.size == 1) { "one actual mode branch" }
            val open = code.indexOf('{', found.single().range.last)
            return body.substring(open + 1, close(body, open))
        }
        val warm = S6Krx3cShellSourceContract.function(sources.getValue("MainActivity.kt"), "handleNotificationIntent").raw
        val root = sources.getValue("ui/screen/RootScreen.kt")
        val effect = Regex("""LaunchedEffect\s*\(\s*pendingEvent\s*\)""").find(mask(root)) ?: error("actual pending effect absent")
        val open = mask(root).indexOf('{', effect.range.last)
        warmArguments(on(warm, false)) && rootArguments(on(root.substring(open + 1, close(root, open)), true))
    } catch (_: IllegalArgumentException) { false } catch (_: IllegalStateException) { false }
}
