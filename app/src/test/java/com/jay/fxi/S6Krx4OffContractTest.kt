package com.jay.fxi

import com.jay.fxi.data.entitlements.KrxContestSwitch
import com.jay.fxi.data.remote.s64Cases
import com.jay.fxi.data.remote.TopicGraphInput
import java.io.File
import java.util.Base64
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class S6Krx4OffContractTest {
    @Test fun o41_realHeadColumnsEqualCandidateOff() {
        val envelope = frozen("O41","off_head_trace.json").jsonObject.getValue("variants").jsonObject.getValue(BuildConfig.BUILD_TYPE).jsonObject
        assertEquals("precondition(O41/frozen): schema",S6Krx4HeadProbe.SCHEMA,envelope.getValue("schema").jsonPrimitive.content)
        assertEquals("precondition(O41/frozen): archive HEAD",S6Krx4HeadProbe.HEAD,envelope.getValue("head").jsonPrimitive.content)
        assertEquals("precondition(O41/frozen): variant",BuildConfig.BUILD_TYPE,envelope.getValue("variant").jsonPrimitive.content)
        val raw = envelope.getValue("raw_columns").jsonObject; val columns = envelope.getValue("columns").jsonObject
        assertEquals("precondition(O41/frozen): all raw columns",S6Krx4HeadProbe.COLUMNS.toSet(),raw.keys)
        assertEquals("precondition(O41/frozen): all normalized columns",raw.keys,columns.keys)
        for (column in s64Cases("O41",S6Krx4HeadProbe.COLUMNS)) {
            val head = columns.getValue(column).jsonObject
            assertEquals("precondition(O41/$column): raw-to-alias binding",S6Krx4HeadProbe.normalize(raw.getValue(column)),head)
            lateinit var observed: S64HeadWorld
            val candidate = S6Krx4HeadProbe.normalize(S6Krx4HeadProbe.trace(column) { w,factory ->
                observed = w; factory.installKrxDesiredProducer(KrxContestSwitch.OFF)
            }).jsonObject
            assertEquals("precondition(O41/$column): common observation shape",head.keys,candidate.keys)
            for (name in head.keys) assertEquals("contract(O41): $column/$name",head.getValue(name),candidate.getValue(name))
            assertFalse("contract(O41): $column/OFF K memory zero",observed.runtime.display.value.rates.quotes.values.any { it.source == "krx" })
            assertFalse("contract(O41): $column/OFF K graph ingress zero",observed.graph.any { input -> when (input) {
                is TopicGraphInput.Observations -> input.topic == S64HeadWorld.K
                is TopicGraphInput.Continuity -> S64HeadWorld.K in input.topics
            } })
        }
    }

    @Test fun o42_probeProvenanceAndOldOffEvidenceStayIntact() {
        val cases = listOf("A1a-alias","TBO-rename","legacy-bytes","HEAD-API-only","provenance-binding","tamper-head","tamper-trace-hash","tamper-probe-hash","tamper-exit","candidate-API","trace-column","HEAD-tree","execution-tree","execution-manifest","XML")
        for (sub in s64Cases("O42",cases)) {
            val r = File("src/test/resources/krx/s64a")
            val candidate = File("src/test/java/com/jay/fxi/S6Krx4HeadProbe.kt").readBytes()
            val probe = historicalProbe(candidate)
            if (sub == "HEAD-API-only") {
                val altered = candidate.toString(Charsets.UTF_8).replaceFirst("sendSnapshot()", "sendSnapshotX()").toByteArray()
                assertFalse(candidate.contentEquals(altered))
                assertTrue("contract(O42): reject a changed delta", runCatching { historicalProbe(altered) }.isFailure)
                assertTrue("contract(O42): reject a changed hunk even without the outer lock",
                    runCatching { reverseFour(altered) }.isFailure)
                assertTrue(forbiddenProbe(candidate + "getDeclaredField".toByteArray()))
            }
            when (sub) {
                "A1a-alias" -> {
                    val a1a = File("src/test/java/com/jay/fxi/data/remote/A1aHeadTopicSessionCoordinator.kt").readText()
                    val alias = "\nimport com.jay.fxi.data.remote.A1aHeadTopicBootstrapOrder as TopicBootstrapOrder\n"
                    assertEquals("precondition(O42/A1a-alias): alias exactly once",1,Regex(Regex.escape(alias)).findAll(a1a).count())
                    assertEquals("contract(O42): A1a-alias/only permitted delta",File(r,"a1a_head_source.kt.txt").readText(),a1a.replaceFirst(alias,""))
                }
                "TBO-rename" -> {
                    val original = File(r,"a1a_head_bootstrap_order.kt.txt").readBytes()
                    assertEquals("contract(O42): TBO-rename/original SHA","03690d9e7a709d4da010495c5a8b6dce7e16970cc98ef173fa04c860bc042638",sha(original))
                    assertEquals("contract(O42): TBO-rename/object rename only",original.toString(Charsets.UTF_8),File("src/test/java/com/jay/fxi/data/remote/A1aHeadTopicBootstrapOrder.kt").readText().replace("object A1aHeadTopicBootstrapOrder {","object TopicBootstrapOrder {"))
                }
                "legacy-bytes" -> for ((path,hash) in inventory().getValue("legacy_evidence").jsonObject)
                    assertEquals("contract(O42): legacy-bytes/$path",hash.jsonPrimitive.content,sha(File(path).readBytes()))
                "HEAD-API-only" -> assertFalse("contract(O42): HEAD-API-only/no candidate APIs or reflection",forbiddenProbe(probe))
                else -> {
                    val wrapper = frozen("O42","off_head_trace.json").jsonObject.getValue("variants").jsonObject.getValue(BuildConfig.BUILD_TYPE)
                    val p = frozen("O42","off_head_trace.provenance.json").jsonObject.getValue("variants").jsonObject.getValue(BuildConfig.BUILD_TYPE).jsonObject
                    val trace = try { Base64.getDecoder().decode(p.getValue("trace_base64").jsonPrimitive.content) } catch (failure: Exception) {
                        throw AssertionError("precondition(O42/$sub): actual raw trace base64",failure)
                    }
                    assertEquals("precondition(O42/$sub): wrapper is exact raw envelope",wrapper,Json.parseToJsonElement(trace.toString(Charsets.UTF_8)))
                    assertTrue("precondition(O42/$sub): untampered HEAD provenance accepted",valid(p,probe,trace))
                    when (sub) {
                        "provenance-binding" -> assertTrue("contract(O42): provenance-binding/exact archive overlay raw XML trace",valid(p,probe,trace))
                        "candidate-API" -> {
                            val bad = probe + "\nfun candidateOnly() = installKrxDesiredProducer(other)".toByteArray()
                            val manifest = expectedManifest(bad)
                            assertFalse("contract(O42): candidate-API/rejected with refreshed hash",valid(JsonObject(p + mapOf(
                                "probe_sha256" to JsonPrimitive(sha(bad)),"execution_manifest" to manifest,
                                "execution_tree" to JsonPrimitive(sha(canonical(manifest).toString().toByteArray())))),bad,trace))
                        }
                        "trace-column" -> {
                            val e = wrapper.jsonObject; val columns = e.getValue("columns").jsonObject
                            val changed = JsonObject(e + ("columns" to JsonObject(columns - "USD"))).toString().toByteArray()
                            assertFalse("contract(O42): trace-column/rejected even with refreshed raw hash",valid(JsonObject(p + mapOf("trace_sha256" to JsonPrimitive(sha(changed)),"trace_base64" to JsonPrimitive(Base64.getEncoder().encodeToString(changed)))),probe,changed))
                        }
                        "execution-manifest" -> {
                            val manifest = p.getValue("execution_manifest").jsonObject
                            val files = manifest.getValue("files").jsonObject
                            val altered = JsonObject(manifest + ("files" to JsonObject(files + ("ANDROID_V2_PLAN.md" to JsonPrimitive("candidate-tree")))))
                            assertFalse("contract(O42): execution-manifest/candidate overlay rejected with refreshed hash",valid(JsonObject(p+mapOf("execution_manifest" to altered,"execution_tree" to JsonPrimitive(sha(canonical(altered).toString().toByteArray())))),probe,trace))
                        }
                        "XML" -> {
                            val xml = Base64.getDecoder().decode(p.getValue("xml_base64").jsonPrimitive.content).toString(Charsets.UTF_8)
                            val bad = xml.replace("failures=\"0\"","failures=\"1\"").toByteArray()
                            assertNotEquals("precondition(O42/XML): actual failure attribute changed",xml,bad.toString(Charsets.UTF_8))
                            assertFalse("contract(O42): XML/failed suite rejected with refreshed hash",valid(JsonObject(p + mapOf("xml_sha256" to JsonPrimitive(sha(bad)),"xml_base64" to JsonPrimitive(Base64.getEncoder().encodeToString(bad)))),probe,trace))
                        }
                        else -> {
                            val key = when (sub) { "tamper-head" -> "head_sha"; "tamper-trace-hash" -> "trace_sha256"; "tamper-probe-hash" -> "probe_sha256"; "tamper-exit" -> "exit"; "HEAD-tree" -> "head_tree"; else -> "execution_tree" }
                            assertFalse("contract(O42): $sub/rejected",valid(JsonObject(p + (key to JsonPrimitive("tampered"))),probe,trace))
                        }
                    }
                }
            }
        }
    }

    private fun historicalProbe(candidate: ByteArray): ByteArray {
        require(sha(candidate) == "9076f6ca46d659b9f967da583c245f14755d51bc0975a52466cf82ffc0df9557")
        require(!forbiddenProbe(candidate))
        return reverseFour(candidate).also {
            require(sha(it) == "584231e68f7303a2f7f3af50cc8b6f254c9ca3ab96cd0719daf7513d6575aef5")
            require(!forbiddenProbe(it))
        }
    }

    // W 1-based inclusive lines, in reverse order. Preserve LF and the final empty span.
    private fun reverseFour(candidate: ByteArray): ByteArray {
        var source = candidate.toString(Charsets.UTF_8)
        fun restore(first: Int, last: Int, expected: String, historical: String) {
            val rows = source.split('\n')
            require(last < rows.size)
            val block = rows.subList(first - 1, last).joinToString("\n", postfix = "\n")
            require(sha(block.toByteArray()) == expected)
            require(source.indexOf(block) == source.lastIndexOf(block) && block in source)
            source = source.replaceFirst(block, Base64.getDecoder().decode(historical).toString(Charsets.UTF_8))
        }
        restore(346, 352, "a1ce45c538f7c59615d1900ffe93344288565858213667a7ecaf7d167c4a1d18",
            "ICAgICAgICBuZXdCb290c3RyYXBGbG9vciA9IHsgZmxvb3JTdGF0ZSB9LCBuZXdTY29wZSA9IHsgcnVudGltZVNjb3BlIH0sCiAgICAgICAgZW5jb2RlID0geyByZXF1ZXN0IC0+IGVuY29kZWQgKz0gcmVxdWVzdDsgd2lyZUpzb24uZW5jb2RlVG9TdHJpbmcocmVxdWVzdCkgfSwKICAgICAgICBuZXdSZXF1ZXN0SWQgPSB7ICJyZXF1ZXN0LSR7KytzZXJpYWx9IiB9LCBqaXR0ZXIgPSB7IDAuMCB9LAogICAgICAgIGtyeFNlbmRSZWFkZXIgPSByZWFkZXIsIGtyeE1lbW9yeVNuYXBzaG90ID0geyBzbmFwc2hvdC5hbHNvIHsgbWVtb3J5UmVhZHMgKz0gaXQgfSB9CiAgICApCiAgICB2YWwgcnVudGltZTogVG9waWNSdW50aW1lCiAgICBpbml0IHsK")
        restore(313, 328, "497f884ab566cf25733192930e997e1c997a89b474a200580bcc524f78ea742d",
            "ICAgICAgICB2YWwgY2xpZW50ID0gQXV0aGVudGljYXRlZEFwaUNsaWVudChlbmRwb2ludCxBdXRoZW50aWNhdGVkVHJhbnNwb3J0KHByb3ZpZGVyKSB7IHRydWUgfSxKc29uIHsgaWdub3JlVW5rbm93bktleXMgPSB0cnVlIH0pCiAgICAgICAgcmV0dXJuIFRvcGljU25hcHNob3RCb290c3RyYXBTZXJ2aWNlKGNsaWVudCxkZWNvZGVyKS5ib290c3RyYXAoY2FsbC5vd25lcixjYWxsLnRvcGljLGNhbGwuYWRtaXR0ZWQpCiAgICB9CiAgICB2YWwgaXNzdWVyID0gUmVjb3JkaW5nVG9waWNHcmFudElzc3VlcihQcmVtaXVtQWNjZXNzVG9waWNHcmFudElzc3VlcihwYWMpKQogICAgcHJpdmF0ZSB2YWwgZmFjdG9yeSA9IFRvcGljUnVudGltZUZhY3RvcnkoCiAgICAgICAgd2ViU29ja2V0RmFjdG9yeSA9IHsgS3J4V2lyZSB7IHRleHQsIGFjY2VwdGVkIC0+CiAgICAgICAgICAgIHZhbCByZXF1ZXN0ID0gcnVuQ2F0Y2hpbmcgeyB3aXJlSnNvbi5kZWNvZGVGcm9tU3RyaW5nPFRvcGljU3Vic2NyaWJlUmVxdWVzdD4odGV4dCkgfS5nZXRPck51bGwoKQogICAgICAgICAgICBpZiAocmVxdWVzdCA9PSBudWxsKSBjb250cm9scyArPSB0ZXh0IHRvIGNsb2NrLm5vd01pbGxpcygpCiAgICAgICAgICAgIGVsc2UgeyBzZW5kcyArPSBUcmlwbGUocmVxdWVzdCxhY2NlcHRlZCxjbG9jay5ub3dNaWxsaXMoKSk7IG91dGdvaW5nRnJhbWVzICs9IEpzb24ucGFyc2VUb0pzb25FbGVtZW50KHRleHQpOyBzZW5kUHVibGljYXRpb25zICs9IHNuYXBzaG90IH0KICAgICAgICB9LmFsc28geyBpdC5mYWlsU2VuZHMgPSBmYWlsTmV4dFdpcmU7IGZhaWxOZXh0V2lyZSA9IDA7IHdpcmVzICs9IGl0IH0gfSwKICAgICAgICB3ZWJTb2NrZXRVcmwgPSAid3NzOi8vZml4dHVyZS5pbnZhbGlkL3dzIiwgZGVjb2RlID0gZGVjb2Rlcjo6ZGVjb2RlLAogICAgICAgIGJvb3RzdHJhcCA9IHsgb3duZXIsIHRvcGljLCBhZG1pdHRlZCAtPgo=")
        restore(210, 225, "06a7eaee6d4af5745a11636f9ca1760a1efac473e175959d5d37a84d8200a36e",
            "ICAgIHZhbCBoID0gUzY0SGVhZEhhcm5lc3MocGFydHMsIHBhY0ZhY3RvcnkuY3JlYXRlKHBhcnRzKSkKICAgIHZhbCBwYWMgZ2V0KCkgPSBoLmNvb3JkaW5hdG9yCiAgICB2YWwgc25hcHNob3QgZ2V0KCkgPSBwYWMuYWNjZXNzU25hcHNob3QKICAgIHZhciBpZGVudGl0eSA9IEF1dGhJZGVudGl0eUZlbmNlKCJ1c2VyLWEiLCAxKQogICAgcHJpdmF0ZSB2YXIgZmVuY2VDYWxsYmFjazogKChBdXRoSWRlbnRpdHlGZW5jZT8pIC0+IFVuaXQpPyA9IG51bGwKICAgIHByaXZhdGUgdmFyIHJlY292ZXJ5Q2FsbGJhY2s6ICgoQXV0aENyZWRlbnRpYWxSZWNvdmVyeSkgLT4gVW5pdCk/ID0gbnVsbAogICAgdmFsIHJlYWRzID0gbXV0YWJsZUxpc3RPZjxUb3BpY0FjY2Vzc1NuYXBzaG90PigpCiAgICB2YWwgbWVtb3J5UmVhZHMgPSBtdXRhYmxlTGlzdE9mPFRvcGljQWNjZXNzU25hcHNob3Q+KCkKICAgIHZhbCB1c2VzID0gU25hcHNob3RUb3BpY1VzZUF1dGhvcml0eSB7IHNuYXBzaG90LmFsc28geyBzeW5jaHJvbml6ZWQocmVhZHMpIHsgcmVhZHMgKz0gaXQgfSB9IH0KICAgIHZhbCByZWFkZXI6IEtyeFNlbmRSZWFkQXV0aG9yaXR5ID0gdXNlcwogICAgdmFsIHJ1bnRpbWVTY29wZSA9IENvcm91dGluZVNjb3BlKFN1cGVydmlzb3JKb2Ioam9iKSArIFN0YW5kYXJkVGVzdERpc3BhdGNoZXIodGVzdC50ZXN0U2NoZWR1bGVyKSkKICAgIHZhbCB0b2tlblNjb3BlID0gQ29yb3V0aW5lU2NvcGUoam9iICsgU3RhbmRhcmRUZXN0RGlzcGF0Y2hlcih0ZXN0LnRlc3RTY2hlZHVsZXIpKQo=")
        restore(191, 200, "387cac5d7dee18e7802d2e6946c35ab5a7a0aeac92eb7ca0485ced3ee9d6057b",
            "ICAgICAgICBzY29wZSA9IHAuc2NvcGUsIGNsb2NrID0gcC5jbG9jaywgbGl2ZUZlbmNlID0geyBwLnNvdXJjZS5saXZlRmVuY2UgfSwgb3JkZXJzID0gcC5vcmRlcnMsCiAgICAgICAgaml0dGVyID0gUHJvYmVKaXR0ZXIuTm9uZSwga3J4Q29udGVzdCA9IEtyeENvbnRlc3RTd2l0Y2guT0ZGKSB9LAogICAgY29uZmlndXJlOiAoUzY0SGVhZFdvcmxkLCBUb3BpY1J1bnRpbWVGYWN0b3J5KSAtPiBVbml0ID0geyBfLCBfIC0+IH0sCiAgICBwcml2YXRlIHZhbCBwYWNEaXNwYXRjaGVyOiBDb3JvdXRpbmVEaXNwYXRjaGVyPyA9IG51bGwKKSA6IEF1dG9DbG9zZWFibGUgewogICAgcHJpdmF0ZSB2YWwgam9iID0gU3VwZXJ2aXNvckpvYigpCiAgICBwcml2YXRlIHZhbCBwZXJzaXN0ZW5jZURpcmVjdG9yeSA9IEZpbGVzLmNyZWF0ZVRlbXBEaXJlY3RvcnkoInM2NGEtYWNjZXNzLSIpLnRvRmlsZSgpCg==")
        return source.toByteArray()
    }

    /** Canonical manifest hash binds every original tracked blob and the sole probe overlay. */
    private fun expectedManifest(probe: ByteArray): JsonObject = buildJsonObject {
        put("head",S6Krx4HeadProbe.HEAD); put("head_tree",inventory().getValue("head_tree"))
        put("variant",BuildConfig.BUILD_TYPE); put("schema",S6Krx4HeadProbe.SCHEMA)
        put("files",JsonObject(inventory().getValue("head_execution_files").jsonObject +
            ("app/src/test/java/com/jay/fxi/S6Krx4HeadProbe.kt" to JsonPrimitive(sha(probe)))))
    }
    private fun canonical(j: JsonElement): JsonElement = when (j) {
        is JsonObject -> JsonObject(j.toSortedMap().mapValues { canonical(it.value) })
        is JsonArray -> JsonArray(j.map(::canonical))
        else -> j
    }
    private fun forbiddenProbe(probe: ByteArray): Boolean = listOf("installKrxDesiredProducer","syncRuntimeKrxDesired","bootstrapShownBy","getDeclaredField","setField").any(probe.toString(Charsets.UTF_8)::contains)
    private fun valid(p: JsonObject,probe: ByteArray,trace: ByteArray): Boolean {
        val required = setOf("head_sha","head_tree","probe_sha256","variant","input_schema","command","exit","xml_sha256","trace_sha256","archive_source_sha256","execution_tree","xml_base64","trace_base64")
        if (!required.all { p[it] is JsonPrimitive && p[it]?.jsonPrimitive?.content?.isNotBlank() == true } || forbiddenProbe(probe)) return false
        val command = p.getValue("command").jsonPrimitive.content
        val task = mapOf("debug" to ":app:testDebugUnitTest","ciMinified" to ":app:testCiMinifiedUnitTest","benchmark" to ":app:testBenchmarkUnitTest","s5Benchmark" to ":app:testS5BenchmarkUnitTest")[BuildConfig.BUILD_TYPE] ?: return false
        val environment = p["environment"] as? JsonObject ?: return false
        val destination = environment["S6_4A_HEAD_TRACE_OUT"]?.jsonPrimitive?.content ?: return false
        if (!destination.startsWith("/") || !command.contains(task) || !command.contains("com.jay.fxi.S6Krx4HeadProbe.writeHeadTraceOnlyWhenRequested") || !command.contains(destination)) return false
        val manifest = p["execution_manifest"] as? JsonObject ?: return false
        val expected = expectedManifest(probe)
        if (manifest != expected || p.getValue("execution_tree").jsonPrimitive.content != sha(canonical(expected).toString().toByteArray())) return false
        val envelope = try { Json.parseToJsonElement(trace.toString(Charsets.UTF_8)).jsonObject } catch (_: Exception) { return false }
        if (envelope.keys != setOf("schema","head","variant","raw_columns","columns")) return false
        if (envelope["schema"]?.jsonPrimitive?.content != S6Krx4HeadProbe.SCHEMA || envelope["head"]?.jsonPrimitive?.content != S6Krx4HeadProbe.HEAD || envelope["variant"]?.jsonPrimitive?.content != BuildConfig.BUILD_TYPE) return false
        val raw = envelope["raw_columns"] as? JsonObject ?: return false
        val normalized = envelope["columns"] as? JsonObject ?: return false
        if (raw.keys != S6Krx4HeadProbe.COLUMNS.toSet() || normalized.keys != raw.keys || raw.any { (key,value) -> S6Krx4HeadProbe.normalize(value) != normalized[key] }) return false
        val xml = try { Base64.getDecoder().decode(p.getValue("xml_base64").jsonPrimitive.content) } catch (_: IllegalArgumentException) { return false }
        if (p.getValue("xml_sha256").jsonPrimitive.content != sha(xml)) return false
        val document = try {
            javax.xml.parsers.DocumentBuilderFactory.newInstance().apply { setFeature("http://apache.org/xml/features/disallow-doctype-decl",true) }
                .newDocumentBuilder().parse(java.io.ByteArrayInputStream(xml))
        } catch (_: Exception) { return false }
        val suite = document.documentElement
        if (suite.getAttribute("failures") != "0" || suite.getAttribute("errors") != "0" || suite.getAttribute("skipped") != "0") return false
        val cases = document.getElementsByTagName("testcase")
        if (cases.length != 1 || (cases.item(0) as org.w3c.dom.Element).let { it.getAttribute("classname") != "com.jay.fxi.S6Krx4HeadProbe" || it.getAttribute("name") != "writeHeadTraceOnlyWhenRequested" }) return false
        return p.getValue("head_sha").jsonPrimitive.content == S6Krx4HeadProbe.HEAD && p.getValue("head_tree") == inventory().getValue("head_tree") &&
            p.getValue("exit").jsonPrimitive.content == "0" && p.getValue("variant").jsonPrimitive.content == BuildConfig.BUILD_TYPE &&
            p.getValue("input_schema").jsonPrimitive.content == S6Krx4HeadProbe.SCHEMA && p.getValue("archive_source_sha256") == inventory().getValue("all_source_fingerprint") &&
            p.getValue("probe_sha256").jsonPrimitive.content == sha(probe) && p.getValue("trace_sha256").jsonPrimitive.content == sha(trace) &&
            p.getValue("trace_base64").jsonPrimitive.content == Base64.getEncoder().encodeToString(trace)
    }
    private fun inventory() = S6KrxReagreementContractTest.resource("source_inventory.json").jsonObject
    private fun sha(bytes: ByteArray) = S6KrxReagreementContractTest.sha(bytes)
    private fun frozen(id: String,name: String): JsonElement {
        val stream = javaClass.classLoader.getResourceAsStream("krx/s64a/$name")
        assertNotNull("precondition($id/archive): Claude-generated $name exists",stream)
        return stream!!.bufferedReader().use { Json.parseToJsonElement(it.readText()) }
    }
}
