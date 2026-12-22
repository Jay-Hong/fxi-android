package com.jay.fxi

import java.io.File
import java.nio.file.Files
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Claude-owned contract of the post-S6 approved delta (user decision `R4c/S7/user_decision_s6freeze_A.r1.md`, design
 * `s6freeze.codex.r1.md` §4.4). Every negative first sees the unaltered input validate, then changes one thing and requires the
 * validator's own error for it — never a GREEN that was red already.
 */
class PostS6ApprovedDeltaContractTest {
    private val base = S6Krx3bOffWiringContractTest.BASE
    private val api = base + "data/remote/AuthenticatedApiService.kt"
    private val repo = base + "data/repository/AlertRepository.kt"
    private val access = base + "data/repository/BankHistoryAccess.kt"
    private val s7b = listOf("BankHistoryRow.kt", "BankHistorySheet.kt", "BankHistoryStateHolder.kt").map { base + "ui/alert/$it" }.toSet()
    private val owner = base + "data/remote/TopicRuntimeOwner.kt"
    private val s7cChanged = setOf(owner, base + "ui/premium/view/PremiumTopicRoute.kt", base + "ui/settings/SettingsViewModel.kt",
        base + "ui/premium/PremiumTopicConsumer.kt", base + "ui/premium/view/PremiumTopicScreen.kt")
    private val s7cAdded = setOf(base + "data/repository/DeletionAdmissionRevisions.kt", base + "ui/alert/BankHistoryEntry.kt")
    private val messaging = base + "service/FXiMessagingService.kt"
    private val application = base + "FXiApplication.kt"
    /** S7-N1's changes to paths no unit before it changed; its api and repo changes continue S7-a's chain. */
    private val n1Changed = setOf(application, messaging)
    private val n1Added = listOf("AlertLoadPhase.kt", "AlertRetryPolicy.kt", "AlertRateLimitFloor.kt", "AlertSettingsAccess.kt",
        "AlertFamilyRefresherRegistry.kt", "BankAlertSettingsOwner.kt").map { base + "data/alerts/$it" }.toSet()
    private val bankOwner = base + "data/alerts/BankAlertSettingsOwner.kt"
    private val route = base + "ui/premium/view/PremiumTopicRoute.kt"
    private val alertSection = base + "ui/alert/AlertSection.kt"
    /** S7-E5a1's change to a path no unit before it changed; its owner change continues S7-N1's addition, its route change S7-c's chain. */
    private val e5a1Changed = setOf(alertSection)
    private val e5a1Added = setOf(base + "ui/alert/BankAlertSection.kt")
    private val transport = base + "data/remote/AuthenticatedTransport.kt"
    private val bankSection = base + "ui/alert/BankAlertSection.kt"
    private val e5a2Changed = setOf(transport, api, repo, bankOwner, alertSection, bankSection)
    private val activity = base + "MainActivity.kt"
    private val registry = base + "data/alerts/AlertFamilyRefresherRegistry.kt"
    private val e5cChanged = setOf(messaging, activity, registry, bankOwner)
    private val inventory = S64bFixtureDelta.inventoryBytes()
    private val s64b = S64bResourceBytes.delta()
    private val pin104 = "b2f1ef8c40dcef67f510b841e42fd8b00f587da991c77a5e7974ef7e31ac733b"
    private val raw104: ByteArray = (PostS6ApprovedDelta.raw().toString(Charsets.UTF_8)
        .substringBeforeLast(",\n    {\n      \"id\": \"S10-5\"") + "\n  ]\n}\n").toByteArray()
    private val raw: ByteArray get() = raw104
    private val json = Json.parseToJsonElement(raw.toString(Charsets.UTF_8)).jsonObject

    private fun errors(input: JsonObject, pin: String? = null) =
        PostS6ApprovedDelta.parse(input.toString().toByteArray(), inventory, s64b, pin).first
    private fun errorsRaw(input: String, pin: String? = null) = PostS6ApprovedDelta.parse(input.toByteArray(), inventory, s64b, pin).first

    private fun unit(index: Int = 0) = json.getValue("units").jsonArray[index].jsonObject
    private fun withUnits(vararg units: JsonObject) = JsonObject(json + ("units" to JsonArray(units.toList())))
    private fun JsonObject.with(key: String, value: kotlinx.serialization.json.JsonElement) = JsonObject(this + (key to value))
    private fun changedEntry(from: String, to: String) = JsonObject(mapOf("from" to JsonPrimitive(from), "to" to JsonPrimitive(to)))
    private val someHash = "0".repeat(63) + "1"
    private val productBase: Map<String, String> =
        Json.parseToJsonElement(s64b.toString(Charsets.UTF_8)).jsonObject.getValue("product_base").jsonObject.mapValues { it.value.jsonPrimitive.content }

    @org.junit.Before fun theUnalteredInputMustBeGreen() {
        val current = PostS6ApprovedDelta.ledger()
        assertEquals(emptyList<String>(), PostS6ApprovedDelta.actualErrors(current, PostS6ApprovedDelta.actualSources()))
        val (found, parsed) = PostS6ApprovedDelta.parse(raw, inventory, s64b, pin104)
        assertEquals("precondition: approved manifest", emptyList<String>(), found)
        assertEquals("precondition: approved actual sources", emptyList<String>(),
            PostS6ApprovedDelta.actualErrors(checkNotNull(parsed), sources104))
    }

    @Test fun P01_theApprovedLedgerValidates_andMatchesTheActualSourcesExactly() {
        val current = ledger105
        assertEquals(ledger104.final.keys + s105Changed.keys + gatePath, current.final.keys)
        assertEquals(ledger104.added + gatePath, current.added)
        assertEquals(ledger104.changed + (s105Changed.keys - ledger104.added), current.changed)
        assertEquals(PostS6ApprovedDelta.APPROVED_SHA256, PostS6ApprovedDelta.sha(PostS6ApprovedDelta.raw()))
        assertEquals("the pin is the manifest's bytes", pin104, PostS6ApprovedDelta.sha(raw))
        val ledger = ledger104
        assertEquals("the folded ledger contains exactly the expected production paths through S10-4",
            setOf(api, repo, access) + s7b + s7cChanged + s7cAdded + n1Changed + n1Added + e5a1Changed + e5a1Added + transport + activity +
                pushManager + pushCoordinator + e5b2aAdded + settingsScreen + e5b2b1Added + alertSheet + e5b3aAdded + e5b3bNew +
                rateRowStore + e5b4aAdded + cacheService + e5b4bAdded + e5dNew + e5dAdded + s83Added + s84aAdded + s84bAdded + s85bAdded +
                s87AddedPaths + s91Policy + s92aOwner + s92bSection + (s93Added.keys + s94bAdded.keys + s96Added.keys + s104Added.keys) +
                (s101Changed.keys + s104Changed.keys),
            ledger.final.keys)
        assertEquals(setOf(api, repo) + s7cChanged + n1Changed + e5a1Changed + transport + activity + pushManager + pushCoordinator +
            settingsScreen + alertSheet + e5b3bNew + rateRowStore + cacheService + e5dNew + (s101Changed.keys + s104Changed.keys), ledger.changed)
        assertEquals(setOf(access) + s7b + s7cAdded + n1Added + e5a1Added + e5b2aAdded + e5b2b1Added + e5b3aAdded + e5b4aAdded + e5b4bAdded + e5dAdded +
            s83Added + s84aAdded + s84bAdded + s85bAdded + s87AddedPaths + s91Policy + s92aOwner + s92bSection + (s93Added.keys + s94bAdded.keys + s96Added.keys + s104Added.keys), ledger.added)
        assertEquals("history hashes", mapOf(api to productBase.getValue(api), repo to productBase.getValue(repo), access to null) +
            s7b.associateWith { null } + s7cChanged.associateWith { productBase.getValue(it) } + s7cAdded.associateWith { null } +
            n1Changed.associateWith { productBase.getValue(it) } + n1Added.associateWith { null } +
            e5a1Changed.associateWith { productBase.getValue(it) } + e5a1Added.associateWith { null } +
            mapOf(transport to productBase.getValue(transport), activity to productBase.getValue(activity)) +
            mapOf(pushManager to productBase.getValue(pushManager), pushCoordinator to productBase.getValue(pushCoordinator)) +
            e5b2aAdded.associateWith { null } + mapOf(settingsScreen to productBase.getValue(settingsScreen)) +
            e5b2b1Added.associateWith { null } + mapOf(alertSheet to productBase.getValue(alertSheet)) +
            e5b3aAdded.associateWith { null } + e5b3bNew.associateWith { productBase.getValue(it) } +
            mapOf(rateRowStore to productBase.getValue(rateRowStore)) + e5b4aAdded.associateWith { null } +
            mapOf(cacheService to productBase.getValue(cacheService)) + e5b4bAdded.associateWith { null } +
            e5dNew.associateWith { productBase.getValue(it) } + e5dAdded.associateWith { null } + s83Added.associateWith { null } +
            s84aAdded.associateWith { null } + s84bAdded.associateWith { null } + s85bAdded.associateWith { null } +
            (s87AddedPaths + s91Policy + s92aOwner + s92bSection + (s93Added.keys + s94bAdded.keys + s96Added.keys + s104Added.keys)).associateWith { null } +
             (s101Changed.keys + s104Changed.keys).associateWith { productBase.getValue(it) }, ledger.original)
        assertEquals(emptyList<String>(), PostS6ApprovedDelta.actualErrors(ledger, sources104))
        val bytes = sources104
        val actual = bytes.mapValues { PostS6ApprovedDelta.sha(it.value) }
        val changes = s85b.getValue("changed").jsonObject
        for (path in s85bChanged.keys - route - presenter) {
            assertEquals("$path has the current file's bytes", actual.getValue(path), ledger.final.getValue(path))
            assertEquals("$path ends with the S8-5b to", changes.getValue(path).jsonObject.str("to"), ledger.final.getValue(path))
            assertEquals("$path ends with the S8-5b from", changes.getValue(path).jsonObject.str("from"),
                ledger.lastFrom.getValue(path))
        }
        assertEquals("the bank owner has the current file's bytes", actual.getValue(s85cOwner), ledger.final.getValue(s85cOwner))
        assertEquals("the bank owner ends with the S8-5c from", s85c.getValue("changed").jsonObject.getValue(s85cOwner).jsonObject.str("from"),
            ledger.lastFrom.getValue(s85cOwner))
        for (path in s86Changed.keys - registry - s95Changed.keys) {
            assertEquals("$path has the current file's bytes", actual.getValue(path), ledger.final.getValue(path))
            assertEquals("$path ends with the S8-6 from", s86.getValue("changed").jsonObject.getValue(path).jsonObject.str("from"),
                ledger.lastFrom.getValue(path))
        }
        for (path in s87Changed.keys - s96Changed.keys) {
            assertEquals("$path has the current file's bytes", actual.getValue(path), ledger.final.getValue(path))
            assertEquals("$path ends with the S8-7 from", s87Entry(path).str("from"), ledger.lastFrom.getValue(path))
        }
        for (path in s87AddedPaths) {
            assertEquals("$path has the current file's bytes", actual.getValue(path), ledger.final.getValue(path))
            assertEquals("$path has no history before S8-7", null, ledger.lastFrom[path])
        }
        for ((path, link) in s91Changed) {
            assertEquals("$path ends with the S9-1 from", link.str("from"), ledger.lastFrom.getValue(path))
            assertEquals("$path ends with the S9-1 to", link.str("to"), ledger.final.getValue(path))
        }
        assertEquals(s91PolicySha, ledger.final.getValue(s91Policy))
        assertEquals(null, ledger.lastFrom.getValue(s91Policy))
        val latestChanges = s92bChanged + s93Changed + s94aChanged + s94bChanged + s94cChanged + s95Changed + s96Changed + s101Changed + s104Changed
        for ((path, link) in latestChanges) {
            assertEquals("$path latest predecessor", link.str("from"), ledger.lastFrom.getValue(path))
            assertEquals("$path latest approved bytes", link.str("to"), ledger.final.getValue(path))
        }
        for ((path, hash) in (s93Added + s94bAdded) - s94cChanged.keys) {
            assertEquals(hash, ledger.final.getValue(path))
            assertEquals(null, ledger.lastFrom.getValue(path))
        }
        val expectedLastFrom = mutableMapOf<String, String?>()
        for (index in 0 until 27) {
            val prior = unit(index)
            for ((path, link) in prior.getValue("changed").jsonObject) expectedLastFrom[path] = link.jsonObject.str("from")
            for (path in prior.getValue("added").jsonObject.keys) expectedLastFrom[path] = null
        }
        for ((path, link) in latestChanges) expectedLastFrom[path] = link.str("from")
        for (path in (s93Added.keys + s94bAdded.keys + s96Added.keys + s104Added.keys) - s94cChanged.keys) expectedLastFrom[path] = null
        assertEquals("the complete lastFrom map through S10-4", expectedLastFrom, ledger.lastFrom)
        for (path in latestChanges.keys + (s93Added.keys + s94bAdded.keys + s96Added.keys + s104Added.keys)) {
            assertEquals("$path at altered bytes stays visible", someHash,
                PostS6ApprovedDelta.project(actual + (path to someHash), ledger).getValue(path))
        }
        for (path in s94bChanged.keys + s94bAdded.keys) {
            assertEquals(listOf("missing $path"), PostS6ApprovedDelta.actualErrors(ledger, bytes - path))
            val altered = bytes.getValue(path) + byteArrayOf(32)
            assertEquals(listOf("actual-hash $path"), PostS6ApprovedDelta.actualErrors(ledger, bytes + (path to altered)))
            assertEquals("actual bytes for $path", ledger.final.getValue(path), actual[path])
        }
        val projected = PostS6ApprovedDelta.project(actual, ledger)
        assertEquals("changed paths go back to their history", productBase.getValue(api), projected[api])
        assertEquals(productBase.getValue(repo), projected[repo])
        for (path in s7cChanged) assertEquals("S7-c $path goes back to its history", productBase.getValue(path), projected[path])
        for (path in n1Changed) assertEquals("S7-N1 $path goes back to its history", productBase.getValue(path), projected[path])
        for (path in e5a1Changed) assertEquals("S7-E5a1 $path goes back to its history", productBase.getValue(path), projected[path])
        assertEquals("S7-E5a2's transport goes back to its history", productBase.getValue(transport), projected[transport])
        assertEquals("S7-E5c's activity goes back to its history", productBase.getValue(activity), projected[activity])
        for (path in listOf(pushManager, pushCoordinator)) assertEquals("S7-E5b2a $path goes back to its history", productBase.getValue(path), projected[path])
        assertEquals("S7-E5b2b1's settings screen goes back to its history", productBase.getValue(settingsScreen), projected[settingsScreen])
        assertEquals("S7-E5b3a's sheet goes back to its history", productBase.getValue(alertSheet), projected[alertSheet])
        for (path in e5b3bNew) assertEquals("S7-E5b3b $path goes back to its history", productBase.getValue(path), projected[path])
        assertEquals("S7-E5b4a's rate row store goes back to its history", productBase.getValue(rateRowStore), projected[rateRowStore])
        assertEquals("S7-E5b4b's cache service goes back to its history", productBase.getValue(cacheService), projected[cacheService])
        for (path in e5dNew) assertEquals("S7-E5d $path goes back to its history", productBase.getValue(path), projected[path])
        assertEquals("the service goes back to its first history through both of its links", productBase.getValue(messaging), projected[messaging])
        assertFalse("the approved additions are dropped from the history view",
            (setOf(access) + s7b + s7cAdded + n1Added + e5a1Added + e5b2aAdded + e5b2b1Added + e5b3aAdded + e5b4aAdded + e5b4bAdded + e5dAdded +
                s83Added + s84aAdded + s84bAdded + s85bAdded + s87AddedPaths + s91Policy + s92aOwner + s92bSection + (s93Added.keys + s94bAdded.keys + s96Added.keys + s104Added.keys)).any { it in projected })
        val moved = setOf(api, repo, access) + s7b + s7cChanged + s7cAdded + n1Changed + n1Added + e5a1Changed + e5a1Added + transport + activity +
            pushManager + pushCoordinator + e5b2aAdded + settingsScreen + e5b2b1Added + alertSheet + e5b3aAdded + e5b3bNew +
            rateRowStore + e5b4aAdded + cacheService + e5b4bAdded + e5dNew + e5dAdded + s83Added + s84aAdded + s84bAdded + s85bAdded +
            s87AddedPaths + s91Policy + s92aOwner + s92bSection + (s93Added.keys + s94bAdded.keys + s96Added.keys + s104Added.keys) + (s101Changed.keys + s104Changed.keys)
        assertEquals("nothing else moves", actual - moved,
            projected - (setOf(api, repo) + s7cChanged + n1Changed + e5a1Changed + transport + activity + pushManager + pushCoordinator +
                settingsScreen + alertSheet + e5b3bNew + rateRowStore + cacheService + e5dNew + (s101Changed.keys + s104Changed.keys)))
    }

    @Test fun N01_theApprovalPinBindsTheManifestBytes() {
        assertEquals(emptyList<String>(), errorsRaw(raw.toString(Charsets.UTF_8), pin104))
        val edited = raw.toString(Charsets.UTF_8).replace("\"note\": \"", "\"note\": \" ")
        check(edited != raw.toString(Charsets.UTF_8))
        assertEquals("a reformatted note alone", listOf("approval-pin"), errorsRaw(edited, pin104))
    }

    @Test fun N02_rawJsonDuplicatesMalformedAndTrailingInputAreRefused() {
        val text = raw.toString(Charsets.UTF_8)
        val duplicated = text.replace("\"id\": \"S7-a\",", "\"id\": \"S7-a\", \"id\": \"S7-a\",")
        check(duplicated != text)
        assertEquals(listOf("duplicate-key id"), errorsRaw(duplicated))
        val escapedDuplicate = text.replace("\"id\": \"S7-a\",", "\"id\": \"S7-a\", \"\\u0069d\": \"S7-a\",")
        check(escapedDuplicate != text)
        assertEquals(listOf("duplicate-key id"), errorsRaw(escapedDuplicate))
        assertTrue("malformed", errorsRaw(text.dropLast(3)).single().startsWith("raw-json"))
        assertTrue("trailing", errorsRaw(text + "{}").single().startsWith("raw-json"))
        assertEquals("not an object", listOf("raw-json not an object"), errorsRaw("[]"))
    }

    @Test fun N03_theShapeIsExact() {
        assertEquals(emptyList<String>(), errors(json))
        assertTrue(errors(JsonObject(json + ("extra" to JsonPrimitive(1)))).single().startsWith("keys"))
        assertEquals("a missing note fails the key set and the note", 2, errors(JsonObject(json - "note")).count { it.startsWith("keys") || it == "note" })
        assertEquals(listOf("schema"), errors(json.with("schema", JsonPrimitive("1"))))
        assertEquals(listOf("schema"), errors(json.with("schema", JsonPrimitive(2))))
        assertEquals(listOf("note"), errors(json.with("note", JsonPrimitive(3))))
        assertEquals(listOf("unit-0 keys"), errors(withUnits(JsonObject(unit() + ("extra" to JsonPrimitive(1))))))
        assertEquals(listOf("unit-parent S7-a"), errors(withUnits(unit().with("source_parent", JsonPrimitive("abc")))))
        assertEquals(listOf("unit-approval S7-a"), errors(withUnits(unit().with("approval_record_sha256", JsonPrimitive("abc")))))
        assertEquals(listOf("units-empty"), errors(withUnits()))
        assertEquals(listOf("unit-empty S7-a"), errors(withUnits(unit().with("changed", JsonObject(emptyMap())).with("added", JsonObject(emptyMap())))))
    }

    @Test fun N04_theBasePinsAreTheFrozenHistory() {
        val b = json.getValue("base").jsonObject
        assertEquals(listOf("base-inventory"), errors(json.with("base", b.with("source_inventory_sha256", JsonPrimitive(someHash)))))
        assertEquals(listOf("base-s64b"), errors(json.with("base", b.with("s64b_delta_sha256", JsonPrimitive(someHash)))))
        assertEquals(listOf("base-commit"), errors(json.with("base", b.with("product_commit", JsonPrimitive("cf8fb85")))))
        assertEquals("the actual inventory bytes are pinned too", listOf("base-inventory"),
            PostS6ApprovedDelta.parse(raw, inventory + byteArrayOf(10), s64b, null).first)
    }

    @Test fun N05_aChangeChainsFromTheHistoryAndFromTheUnitBeforeIt() {
        val changed = unit().getValue("changed").jsonObject
        val forged = changed + (api to changedEntry(someHash, changed.getValue(api).jsonObject.getValue("to").jsonPrimitive.content))
        assertTrue(errors(withUnits(unit().with("changed", JsonObject(forged)))).contains("from $api"))
        // A second unit continues from the first unit's `to`; its own `to` is reviewed as its next `from`.
        val firstTo = changed.getValue(api).jsonObject.getValue("to").jsonPrimitive.content
        val next = JsonObject(mapOf("id" to JsonPrimitive("S7-b"), "source_parent" to JsonPrimitive("1".repeat(40)),
            "approval_record_sha256" to JsonPrimitive(someHash),
            "changed" to JsonObject(mapOf(api to changedEntry(firstTo, someHash))), "added" to JsonObject(emptyMap())))
        // S7-N1 recorded the review of S7-a's api `to` (its own `from`), so that link passes; the next unreviewed link does not.
        assertTrue("premise: S7-a's api `to` is reviewed", firstTo in PostS6ApprovedDelta.NO_KRX_REVIEWED)
        assertEquals("a chained `from` whose review is recorded passes", emptyList<String>(), errors(withUnits(unit(), next)))
        val after = next.with("id", JsonPrimitive("S7-x"))
            .with("changed", JsonObject(mapOf(api to changedEntry(someHash, "0".repeat(63) + "2"))))
        assertEquals("a chained `from` is not reviewed until its review is recorded", listOf("krx-before-unreviewed $api"),
            errors(withUnits(unit(), next, after)))
        val skipping = next.with("changed", JsonObject(mapOf(api to changedEntry(productBase.getValue(api), someHash))))
        assertTrue("skipping the unit before is refused", errors(withUnits(unit(), skipping)).contains("from $api"))
        assertEquals("duplicate unit id", listOf("unit-id 1"), errors(withUnits(unit(), next.with("id", JsonPrimitive("S7-a")))).filter { it.startsWith("unit-id") })
    }

    @Test fun N06_anUnreviewedBeforeContentIsRefused() {
        val path = base + "domain/model/Bank.kt"
        val entry = JsonObject(mapOf(path to changedEntry(productBase.getValue(path), someHash)))
        assertEquals(listOf("krx-before-unreviewed $path"), errors(withUnits(unit().with("changed", entry).with("added", JsonObject(emptyMap())))))
    }

    @Test fun N07_s6SurfacesAreForbiddenWhateverTheirTokens() {
        val paths = listOf(base + "data/remote/DetachableGraphSinks.kt",
            base + "data/remote/TopicRuntime.kt", base + "data/entitlements/PremiumAccessCoordinator.kt",
            base + "di/EntitlementsModule.kt", base + "MainActivity.kt", base + "data/graph/GraphRecorder.kt", base + "data/auth/AuthTokenProvider.kt")
        for (path in paths) {
            val from = productBase[path] ?: error("history has $path")
            val entry = JsonObject(mapOf(path to changedEntry(from, someHash)))
            assertTrue("$path forbidden", errors(withUnits(unit().with("changed", entry).with("added", JsonObject(emptyMap())))).contains("forbidden $path"))
        }
        val added = base + "data/entitlements/Bypass.kt"
        assertTrue(errors(withUnits(unit().with("added", JsonObject(mapOf(added to JsonPrimitive(someHash)))))).contains("forbidden $added"))
    }

    @Test fun N08_pathFormsOutsideTheProductionKotlinRootAreRefused() {
        for (path in listOf("/abs/$access", base + "data/../data/repository/X.kt", base + "./X.kt", base + "data//X.kt",
                base.replace('/', '\\') + "X.kt", "src/test/java/com/jay/fxi/X.kt", base + "X.java", base + "X\u0000.kt",
                // S7 E5d-J: the accessor root is the one other root, and only that one.
                "src/debug/java/com/jay/fxi/X.kt", "src/e5dJourney/java/com/jay/fxi/X.kt", "src/e5dHooksDefault/kotlin/com/jay/fxi/X.kt")) {
            val result = errors(withUnits(unit().with("added", JsonObject(mapOf(path to JsonPrimitive(someHash))))))
            assertTrue("$path: $result", result.contains("path-form $path"))
        }
    }

    @Test fun N09_overlapExistingAndMissingAreRefused() {
        val added = unit().getValue("added").jsonObject
        assertTrue(errors(withUnits(unit().with("added", JsonObject(added + (api to JsonPrimitive(someHash)))))).any { it.startsWith("overlap") })
        val existing = base + "domain/model/Bank.kt"
        assertTrue(errors(withUnits(unit().with("added", JsonObject(added + (existing to JsonPrimitive(someHash)))))).contains("added-existing $existing"))
        val missing = base + "data/repository/Nowhere.kt"
        val changed = unit().getValue("changed").jsonObject + (missing to changedEntry(someHash, someHash))
        assertTrue(errors(withUnits(unit().with("changed", JsonObject(changed)))).contains("changed-missing $missing"))
    }

    @Test fun A01_theActualSourcesMustCarryExactlyTheApprovedBytes() {
        val ledger = ledger104
        val actual = sources104
        assertEquals(emptyList<String>(), PostS6ApprovedDelta.actualErrors(ledger, actual))
        for (path in ledger.final.keys) {
            assertEquals(listOf("actual-hash $path"),
                PostS6ApprovedDelta.actualErrors(ledger, actual + (path to actual.getValue(path) + byteArrayOf(10))))
            assertEquals(listOf("missing $path"), PostS6ApprovedDelta.actualErrors(ledger, actual - path))
        }
        for (path in ledger.changed) {
            val revertedHash = checkNotNull(ledger.original[path])
            val hashesAtHistory = actual.mapValues { PostS6ApprovedDelta.sha(it.value) } + (path to revertedHash)
            assertEquals("projection alone is not exact validation", revertedHash,
                PostS6ApprovedDelta.project(hashesAtHistory, ledger)[path])
        }
        // The projection never hides a change that is not exactly approved.
        val hashes = actual.mapValues { PostS6ApprovedDelta.sha(it.value) }
        val altered = hashes + (repo to someHash) + (access to someHash) + (base + "service/Bypass.kt" to someHash)
        val projected = PostS6ApprovedDelta.project(altered, ledger)
        assertEquals("an altered approved file stays visible", someHash, projected[repo])
        assertEquals("an approved addition at other bytes stays visible", someHash, projected[access])
        assertEquals("an unlisted file stays visible", someHash, projected[base + "service/Bypass.kt"])
    }

    @Test fun A02_aKrxReferenceInCodeOrStringsIsRefused_commentsAreNot() {
        val actual = sources104
        val cases = listOf(
            "an identifier" to "\nval k: KrxSendMarker? = null\n",
            "code after a raw string ending with four quotes" to
                "\nval raw = \"\"\"\"x\"\"\"\"; val next = \"//\"; val hidden: com.jay.fxi.data.entitlements.KrxSendMarker? = null\n",
            "a template expression with a nested string" to
                "\nval text = \"${'$'}{\"//\"}\"; val hidden: KrxSendMarker? = null\n",
            "a Unicode-escaped topic" to
                "\nval topic = \"\\u006b\\u0072\\u0078:usd-krw-futures\"\n",
            "code after a CR-terminated line comment" to
                "\n// note\rval hidden: KrxSendMarker? = null\n",
            "code after a string with an escaped quote and //" to
                "\nval s = \"a\\\"//\"; val hidden: KrxSendMarker? = null\n",
            "code after a char literal holding a double quote" to
                "\nval c = '\"'; val hidden: KrxSendMarker? = null\n",
            "code after a raw string whose template holds //" to
                "\nval r = \"\"\"${'$'}{\"//\"}\"\"\"; val hidden: KrxSendMarker? = null\n",
            "code after a line comment holding a quote" to
                "\n// say \"hi\nval hidden: KrxSendMarker? = null\n",
            "a constant" to "\nconst val KRX_TOPIC = 1\n",
            "a string" to "\nval t = \"krx:usd-krw-futures\"\n",
            "a string after //" to "\nval u = \"https://x.example/krx\"\n",
            "a raw string" to "\nval r = \"\"\"\n krx \n\"\"\"\n",
            "an import alias" to "\nimport com.jay.fxi.data.entitlements.KrxSendMarker as Marker\n"
        )
        for ((label, addition) in cases) {
            val bytes = actual.getValue(access) + addition.toByteArray()
            // The ledger agrees with the altered bytes, so only the KRX rule can refuse them.
            val ledger = PostS6ApprovedDelta.Ledger(mapOf(access to null), mapOf(access to PostS6ApprovedDelta.sha(bytes)))
            assertEquals(label, listOf("krx-reference $access"), PostS6ApprovedDelta.actualErrors(ledger, actual + (access to bytes)))
        }
        for ((label, addition) in listOf("a line comment" to "\n// KRX note\n", "a nested block comment" to "\n/* outer /* KRX */ still */\n",
                "a kdoc" to "\n/** krx */\n",
                "a block comment holding a quote" to "\n/* \" KRX */\n")) {
            val bytes = actual.getValue(access) + addition.toByteArray()
            val ledger = PostS6ApprovedDelta.Ledger(mapOf(access to null), mapOf(access to PostS6ApprovedDelta.sha(bytes)))
            assertEquals("$label is not a reference", emptyList<String>(), PostS6ApprovedDelta.actualErrors(ledger, actual + (access to bytes)))
        }
        assertTrue("positive control: the shared files mention KRX in comments",
            String(actual.getValue(api)).contains("KRX") && String(actual.getValue(repo)).contains("KRX"))
    }

    @Test fun N10_aGreenTwoUnitChainRejectsReordering() {
        val apiBefore = productBase.getValue(api)
        val intermediate = productBase.getValue(repo)
        val first = unit()
            .with("changed", JsonObject(mapOf(api to changedEntry(apiBefore, intermediate))))
            .with("added", JsonObject(emptyMap()))
        val second = unit()
            .with("id", JsonPrimitive("S7-next"))
            .with("changed", JsonObject(mapOf(api to changedEntry(intermediate, someHash))))
            .with("added", JsonObject(emptyMap()))
        val valid = withUnits(first, second)
        val (found, folded) = PostS6ApprovedDelta.parse(valid.toString().toByteArray(), inventory, s64b, null)
        assertEquals("precondition: the synthetic chain is green", emptyList<String>(), found)
        val ledger = checkNotNull(folded)
        assertEquals(apiBefore, ledger.original[api])
        assertEquals(someHash, ledger.final[api])
        assertTrue(errors(withUnits(second, first)).contains("from $api"))
    }

    @Test fun N11_matchingActualAndManifestCannotReplaceTheApprovalPin() {
        val actual = sources104
        val approved = ledger104
        val alteredBytes = actual.getValue(access) + byteArrayOf(10)
        val changedRaw = raw.toString(Charsets.UTF_8)
            .replace(approved.final.getValue(access), PostS6ApprovedDelta.sha(alteredBytes)).toByteArray()
        check(!raw.contentEquals(changedRaw))
        val (withoutPin, alteredLedger) = PostS6ApprovedDelta.parse(changedRaw, inventory, s64b, null)
        assertEquals("precondition: only the approval pin is violated", emptyList<String>(), withoutPin)
        assertEquals(emptyList<String>(),
            PostS6ApprovedDelta.actualErrors(checkNotNull(alteredLedger), actual + (access to alteredBytes)))
        assertEquals(listOf("approval-pin"),
            PostS6ApprovedDelta.parse(changedRaw, inventory, s64b, pin104).first)
    }

    /** R1: each D20 history branch checks the approved overlay itself, so running it alone cannot accept a missing addition. */
    @Test fun A04_eachD20HistoryBranchAloneRefusesAMissingApprovedAddition() {
        val inventoryJson = Json.parseToJsonElement(inventory.toString(Charsets.UTF_8)).jsonObject
        val delta = S64bFixtureDelta.load()
        val actual = PostS6ApprovedDelta.actualSources()
        val d20 = S6KrxReagreementContractTest()
        for (sub in listOf("source", "protected337", "protected349", "product-base")) {
            d20.assertActual(sub, inventoryJson, delta, actual)
            val refused = runCatching { d20.assertActual(sub, inventoryJson, delta, actual - access) }.exceptionOrNull()
            assertTrue("$sub alone refuses a missing approved addition: $refused",
                refused is AssertionError && refused.message.orEmpty().contains("approved post-S6 changes are exactly present"))
        }
    }

    @Test fun A03_anAliasOrSpecialFileIsRefused() {
        // Canonical: on macOS the temp root itself sits behind /var -> /private/var, which is not the alias under test.
        val root = Files.createTempDirectory("post-s6").toFile().canonicalFile
        try {
            val actual = sources104
            val ledger = ledger104
            for (path in ledger.final.keys) File(root, path).apply { parentFile.mkdirs() }.writeBytes(actual.getValue(path))
            assertEquals(emptyList<String>(), PostS6ApprovedDelta.actualErrors(ledger, actual, root))
            val target = File(root, "elsewhere.kt").apply { writeBytes(actual.getValue(access)) }
            File(root, access).delete()
            Files.createSymbolicLink(File(root, access).toPath(), target.toPath())
            assertEquals(listOf("alias $access"), PostS6ApprovedDelta.actualErrors(ledger, actual, root))
            Files.delete(File(root, access).toPath())
            Files.createDirectory(File(root, access).toPath())
            assertEquals("a directory cannot be a regular source", listOf("alias $access"),
                PostS6ApprovedDelta.actualErrors(ledger, actual, root))
        } finally {
            root.deleteRecursively()
        }
    }

    // ---- S7-c F1 core exception (`R4c/S7/s7c_api_proposal.claude.r2.md` §3) ----------------------------------------------

    private val s7c get() = unit(2)
    private val ownerEntry get() = s7c.getValue("changed").jsonObject.getValue(owner).jsonObject
    private fun JsonObject.str(key: String) = getValue(key).jsonPrimitive.content
    private fun s7cWithOwner(entry: JsonObject) =
        s7c.with("changed", JsonObject(s7c.getValue("changed").jsonObject + (owner to entry)))
    private fun unitsWithS7c(changedS7c: JsonObject) = withUnits(unit(0), unit(1), changedS7c)

    @Test fun E01_theExactCoreExceptionValidates_andItsKrxLinesAreTheReviewedOnes() {
        val core = PostS6ApprovedDelta.CORE_EXCEPTIONS.single { it.unitId == "S7-c" && it.path == owner }
        assertEquals("premise: the third unit is S7-c", "S7-c", s7c.str("id"))
        assertEquals(listOf(core.unitId, core.sourceParent, core.approvalRecordSha256, core.path, core.from, core.to),
            listOf(s7c.str("id"), s7c.str("source_parent"), s7c.str("approval_record_sha256"), owner, ownerEntry.str("from"), ownerEntry.str("to")))
        assertEquals("the reviewed KRX lines of the history bytes", "234ddcf3be22830a470b42544091ab75bed096e27e420f9dee5158bc1f307260", core.krxLinesSha256)
        assertEquals("the final bytes keep them", core.krxLinesSha256, PostS6ApprovedDelta.krxLinesSha256(File(owner).readText()))
        assertEquals(emptyList<String>(), errors(json94c))
        for (path in s7cChanged - owner) assertTrue("$path's history is reviewed KRX-free", productBase.getValue(path) in PostS6ApprovedDelta.NO_KRX_REVIEWED)
        assertFalse("the owner's history is not on the KRX-free list", core.from in PostS6ApprovedDelta.NO_KRX_REVIEWED)
    }

    @Test fun E02_E03_anotherToOrFromIsForbidden() {
        val to = errors(unitsWithS7c(s7cWithOwner(changedEntry(ownerEntry.str("from"), someHash))))
        assertTrue("another to: $to", to.containsAll(listOf("forbidden $owner", "krx-before-unreviewed $owner")))
        val from = errors(unitsWithS7c(s7cWithOwner(changedEntry(someHash, ownerEntry.str("to")))))
        assertTrue("another from: $from", from.containsAll(listOf("forbidden $owner", "from $owner", "krx-before-unreviewed $owner")))
    }

    @Test fun E04_E05_theSameBytesUnderAnotherPathOrAsAnAdditionAreForbidden() {
        val runtime = base + "data/remote/TopicRuntime.kt"
        val moved = s7c.with("changed", JsonObject(s7c.getValue("changed").jsonObject - owner + (runtime to ownerEntry)))
        assertTrue(errors(unitsWithS7c(moved)).contains("forbidden $runtime"))
        val other = base + "data/remote/TopicRuntimeOwnerCopy.kt"
        val asAdded = s7c.with("added", JsonObject(s7c.getValue("added").jsonObject + (other to JsonPrimitive(ownerEntry.str("to")))))
        assertTrue(errors(unitsWithS7c(asAdded)).contains("forbidden $other"))
        val ownerAdded = s7c.with("changed", JsonObject(s7c.getValue("changed").jsonObject - owner))
            .with("added", JsonObject(s7c.getValue("added").jsonObject + (owner to JsonPrimitive(ownerEntry.str("to")))))
        assertTrue("the owner itself as an addition", errors(unitsWithS7c(ownerAdded)).contains("forbidden $owner"))
    }

    @Test fun E06_theExceptionPathsKrxLinesArePinned() {
        val ledger = ledger94c
        val actual = sources94c
        val text = actual.getValue(owner).toString(Charsets.UTF_8)
        assertTrue("premise", "graph.krxGraphIngress)" in text)
        val edited = text.replace("graph.krxGraphIngress)", "graph.krxGraphIngress )").toByteArray()
        assertEquals("a KRX line edited", listOf("actual-hash $owner", "core-krx-lines $owner"),
            PostS6ApprovedDelta.actualErrors(ledger, actual + (owner to edited)))
        val more = (text + "\nprivate val krxBypass = 1\n").toByteArray()
        assertEquals("a KRX line added", listOf("actual-hash $owner", "core-krx-lines $owner"),
            PostS6ApprovedDelta.actualErrors(ledger, actual + (owner to more)))
        val plain = (text + "\n// a comment with krx in it\n").toByteArray()
        assertEquals("any other byte", listOf("actual-hash $owner"), PostS6ApprovedDelta.actualErrors(ledger, actual + (owner to plain)))
    }

    @Test fun E08_theExceptionBelongsToItsOneUnit() {
        assertTrue("another id", errors(unitsWithS7c(s7c.with("id", JsonPrimitive("S7-x")))).contains("forbidden $owner"))
        assertTrue("another parent", errors(unitsWithS7c(s7c.with("source_parent", JsonPrimitive("1".repeat(40))))).contains("forbidden $owner"))
        assertTrue("another approval", errors(unitsWithS7c(s7c.with("approval_record_sha256", JsonPrimitive(someHash)))).contains("forbidden $owner"))
        // Moved whole into the unit before: S7-b's provenance, the same path and bytes.
        val s7b = unit(1).with("changed", JsonObject(mapOf(owner to ownerEntry)))
        val rest = s7c.with("changed", JsonObject(s7c.getValue("changed").jsonObject - owner))
        assertTrue("moved to S7-b", errors(withUnits(unit(0), s7b, rest)).contains("forbidden $owner"))
    }

    @Test fun E09_aLaterUnitCannotContinueTheExceptionAndAnotherPairGetsNoKrxPass() {
        val next = JsonObject(mapOf("id" to JsonPrimitive("S7-d"), "source_parent" to JsonPrimitive("1".repeat(40)),
            "approval_record_sha256" to JsonPrimitive(someHash),
            "changed" to JsonObject(mapOf(owner to changedEntry(ownerEntry.str("to"), someHash))), "added" to JsonObject(emptyMap())))
        assertTrue(errors(withUnits(unit(0), unit(1), s7c, next)).contains("forbidden $owner"))
        val actual = sources94c
        val other = PostS6ApprovedDelta.Ledger(mapOf(owner to ownerEntry.str("from")), mapOf(owner to PostS6ApprovedDelta.sha(actual.getValue(owner) + byteArrayOf(10))))
        assertEquals("another final for the owner is KRX-checked as any path", listOf("krx-reference $owner"),
            PostS6ApprovedDelta.actualErrors(other, actual + (owner to actual.getValue(owner) + byteArrayOf(10))))
        // The approved final over another history (only a hand-built ledger reaches it): no KRX pass either.
        val otherFrom = PostS6ApprovedDelta.Ledger(mapOf(owner to someHash), mapOf(owner to ownerEntry.str("to")))
        assertEquals("another history for the owner is KRX-checked as any path", listOf("krx-reference $owner"),
            PostS6ApprovedDelta.actualErrors(otherFrom, actual))
    }

    // ---- S7-N1 core exception (`R4c/S7/s7n1/s7n1_scope.confirmed.r1.md`, user decision E1) ---------------------------------

    private val n1 get() = unit(3)
    private val n1Approval = "1ecc6234c4d4aebb9d6a51b90984404f7758a2e28549590f3e3d6911717ed838"
    private val messagingEntry get() = n1.getValue("changed").jsonObject.getValue(messaging).jsonObject
    private fun n1WithMessaging(entry: JsonObject) =
        n1.with("changed", JsonObject(n1.getValue("changed").jsonObject + (messaging to entry)))
    private fun unitsWithN1(changedN1: JsonObject) = withUnits(unit(0), unit(1), unit(2), changedN1)

    @Test fun E11_theN1CoreExceptionValidates_andItsKrxLinesAreTheReviewedOnes() {
        val separatelyCheckedUnits = setOf("S10-5", "S10-6", "P3i-3", "P3i-6a", "P3i-6b", "P3i-6c", "Ordered-Activation",
            "S10-9-P12", "S10-9-L2", "S10-9-L3", "S10-21", "S10-31", "S10-35", "S10-36", "S10-37", "S10-38", "S10-39", "S10-40", "S10-41", "S10-42", "S10-43", "S10-44")
        assertEquals("the exceptions in unit order: S7-E5c continues the service and first changes the activity, S8-6 continues both",
            listOf("S7-c" to owner, "S7-N1" to messaging, "S7-E5a2" to transport, "S7-E5c" to messaging, "S7-E5c" to activity,
                "S8-6" to messaging, "S8-6" to activity, "S9-5" to messaging, "S9-5" to activity,
                "S10-4" to s104Changed.keys.single()),
            PostS6ApprovedDelta.CORE_EXCEPTIONS.filter { it.unitId !in separatelyCheckedUnits }.map { it.unitId to it.path })
        val core = PostS6ApprovedDelta.CORE_EXCEPTIONS.single { it.unitId == "S7-N1" && it.path == messaging }
        assertEquals("premise: the fourth unit is S7-N1", "S7-N1", n1.str("id"))
        assertEquals("its parent is the reviewed HEAD and its record the scope confirmation",
            listOf("0540526510b14447e171b4cc3522cdda00246b7f", n1Approval), listOf(n1.str("source_parent"), n1.str("approval_record_sha256")))
        assertEquals(listOf(core.unitId, core.sourceParent, core.approvalRecordSha256, core.path, core.from, core.to),
            listOf(n1.str("id"), n1.str("source_parent"), n1.str("approval_record_sha256"), messaging, messagingEntry.str("from"),
                messagingEntry.str("to")))
        assertEquals("the service's history is its product base", productBase.getValue(messaging), core.from)
        assertEquals("the reviewed KRX lines of the history bytes", "08e142a551e0e47752a09853de243aa65b727b5863c75171d1cb7157ece13d02",
            core.krxLinesSha256)
        assertEquals("the final bytes keep them", core.krxLinesSha256, PostS6ApprovedDelta.krxLinesSha256(File(messaging).readText()))
        assertTrue("premise: the service is a forbidden S6 surface", messaging in PostS6ApprovedDelta.FORBIDDEN_PATHS)
        assertEquals(emptyList<String>(), errors(json94c))
        val changed = n1.getValue("changed").jsonObject
        assertEquals("the unit's exact changes", setOf(api, repo) + n1Changed, changed.keys)
        assertEquals("and additions", n1Added, n1.getValue("added").jsonObject.keys)
        val s7a = unit(0).getValue("changed").jsonObject
        for (path in setOf(api, repo)) assertEquals("$path continues S7-a's chain", s7a.getValue(path).jsonObject.str("to"),
            changed.getValue(path).jsonObject.str("from"))
        assertEquals("the application's history is its product base", productBase.getValue(application),
            changed.getValue(application).jsonObject.str("from"))
        for (path in setOf(api, repo, application)) assertTrue("$path's bytes before S7-N1 are reviewed KRX-free",
            changed.getValue(path).jsonObject.str("from") in PostS6ApprovedDelta.NO_KRX_REVIEWED)
        assertFalse("the service's history is not on the KRX-free list", core.from in PostS6ApprovedDelta.NO_KRX_REVIEWED)
    }

    @Test fun E12_anotherToOrFromForTheServiceIsForbidden() {
        val to = errors(unitsWithN1(n1WithMessaging(changedEntry(messagingEntry.str("from"), someHash))))
        assertTrue("another to: $to", to.containsAll(listOf("forbidden $messaging", "krx-before-unreviewed $messaging")))
        val from = errors(unitsWithN1(n1WithMessaging(changedEntry(someHash, messagingEntry.str("to")))))
        assertTrue("another from: $from", from.containsAll(listOf("forbidden $messaging", "from $messaging", "krx-before-unreviewed $messaging")))
    }

    @Test fun E13_theServiceExceptionBelongsToItsOneUnit_andTheTwoExceptionsDoNotCross() {
        for ((label, other) in listOf(
            "another id" to n1.with("id", JsonPrimitive("S7-N2")),
            "another parent" to n1.with("source_parent", JsonPrimitive("1".repeat(40))),
            "another approval" to n1.with("approval_record_sha256", JsonPrimitive(someHash)),
            "S7-c's approval" to n1.with("approval_record_sha256", JsonPrimitive(s7c.str("approval_record_sha256")))
        )) {
            val found = errors(unitsWithN1(other))
            assertTrue("$label: $found", found.containsAll(listOf("forbidden $messaging", "krx-before-unreviewed $messaging")))
        }
        // Moved whole into S7-c: S7-c's provenance, the same path and bytes.
        val intoS7c = s7c.with("changed", JsonObject(s7c.getValue("changed").jsonObject + (messaging to messagingEntry)))
        val rest = n1.with("changed", JsonObject(n1.getValue("changed").jsonObject - messaging))
        assertTrue("moved to S7-c", errors(withUnits(unit(0), unit(1), intoS7c, rest)).contains("forbidden $messaging"))
        // S7-c's owner continued under S7-N1's provenance.
        val ownerTo = s7c.getValue("changed").jsonObject.getValue(owner).jsonObject.str("to")
        val ownerInN1 = n1.with("changed", JsonObject(n1.getValue("changed").jsonObject + (owner to changedEntry(ownerTo, someHash))))
        assertTrue("the owner under S7-N1", errors(unitsWithN1(ownerInN1)).contains("forbidden $owner"))
    }

    @Test fun E14_theServicesKrxLinesArePinned() {
        val ledger = ledger94c
        val actual = sources94c
        val text = actual.getValue(messaging).toString(Charsets.UTF_8)
        assertTrue("premise", "if (krxContestSwitch.enabled) {" in text)
        val edited = text.replace("if (krxContestSwitch.enabled) {", "if (krxContestSwitch.enabled ) {").toByteArray()
        assertEquals("a KRX line edited", listOf("actual-hash $messaging", "core-krx-lines $messaging"),
            PostS6ApprovedDelta.actualErrors(ledger, actual + (messaging to edited)))
        val more = (text + "\nprivate val krxBypass = 1\n").toByteArray()
        assertEquals("a KRX line added", listOf("actual-hash $messaging", "core-krx-lines $messaging"),
            PostS6ApprovedDelta.actualErrors(ledger, actual + (messaging to more)))
        val plain = (text + "\n// a comment with krx in it\n").toByteArray()
        assertEquals("any other byte", listOf("actual-hash $messaging"), PostS6ApprovedDelta.actualErrors(ledger, actual + (messaging to plain)))
    }

    // ---- S7-E5a1 read-only bank section (`R4c/S7/s7e5/s7e5a1_scope.confirmed.r1.md`, user decision E5; no core exception) -------

    private val e5a1 get() = unit(4)

    @Test fun E21_theE5a1UnitIsExact_continuesTheChains_andNeedsNoCoreException() {
        assertEquals("premise: the fifth unit is S7-E5a1", "S7-E5a1", e5a1.str("id"))
        assertEquals("its parent is the S7-N1 commit", "530b4333211f81ddbd0fe8924ec9e4ad98e57d15", e5a1.str("source_parent"))
        assertEquals("its record is the scope confirmation", "16f5ddf3f1a9277a5a70fda336b8d4afc9aa7d09e308a65563ff72f10ddcbf48", e5a1.str("approval_record_sha256"))
        val changed = e5a1.getValue("changed").jsonObject
        assertEquals("the unit's exact changes", setOf(bankOwner, route) + e5a1Changed, changed.keys)
        assertEquals("and additions", e5a1Added, e5a1.getValue("added").jsonObject.keys)
        assertEquals("the owner continues S7-N1's addition", n1.getValue("added").jsonObject.getValue(bankOwner).jsonPrimitive.content,
            changed.getValue(bankOwner).jsonObject.str("from"))
        assertEquals("the route continues S7-c's chain", s7c.getValue("changed").jsonObject.getValue(route).jsonObject.str("to"),
            changed.getValue(route).jsonObject.str("from"))
        assertEquals("the section's history is its product base", productBase.getValue(alertSection),
            changed.getValue(alertSection).jsonObject.str("from"))
        for (path in changed.keys) {
            assertTrue("$path's bytes before S7-E5a1 are reviewed KRX-free", changed.getValue(path).jsonObject.str("from") in PostS6ApprovedDelta.NO_KRX_REVIEWED)
            assertFalse("$path is no forbidden S6 surface", path in PostS6ApprovedDelta.FORBIDDEN_PATHS)
        }
        for (path in e5a1Added) assertFalse("$path is no forbidden S6 surface", path in PostS6ApprovedDelta.FORBIDDEN_PATHS)
        assertTrue("no exception belongs to it", PostS6ApprovedDelta.CORE_EXCEPTIONS.none { it.unitId == "S7-E5a1" })
        assertEquals(emptyList<String>(), errors(json94c))
        // The same unit with the section's history left unreviewed is refused.
        val unreviewed = e5a1.with("changed", JsonObject(changed + (alertSection to changedEntry(someHash, changed.getValue(alertSection).jsonObject.str("to")))))
        assertTrue(errors(withUnits(unit(0), unit(1), unit(2), unit(3), unreviewed)).contains("from $alertSection"))
    }

    @Test fun E15_aLaterUnitCannotContinueTheServiceException_andAnotherHistoryGetsNoKrxPass() {
        val next = JsonObject(mapOf("id" to JsonPrimitive("S7-N2"), "source_parent" to JsonPrimitive("1".repeat(40)),
            "approval_record_sha256" to JsonPrimitive(n1Approval),
            "changed" to JsonObject(mapOf(messaging to changedEntry(messagingEntry.str("to"), someHash))), "added" to JsonObject(emptyMap())))
        assertTrue(errors(withUnits(unit(0), unit(1), unit(2), n1, next)).contains("forbidden $messaging"))
        val actual = sources94c
        val otherFrom = PostS6ApprovedDelta.Ledger(mapOf(messaging to someHash), mapOf(messaging to ledger94c.final.getValue(messaging)))
        assertEquals("another history for the service is KRX-checked as any path", listOf("krx-reference $messaging"),
            PostS6ApprovedDelta.actualErrors(otherFrom, actual))
    }

    // ---- S7-E5a2 bank row toggle and delete (`R4c/S7/s7e5/s7e5a2_scope.confirmed.r1.md`, user decision G1) ---------------------

    private val e5a2 get() = unit(5)
    private val e5a2Approval = "16ae21627bfd6cfdad0cfb9d2a2d6aedb0fe443c6566ead1caf8519440a91128"
    private val transportEntry get() = e5a2.getValue("changed").jsonObject.getValue(transport).jsonObject
    private fun e5a2WithTransport(entry: JsonObject) =
        e5a2.with("changed", JsonObject(e5a2.getValue("changed").jsonObject + (transport to entry)))
    private fun unitsWithE5a2(changedE5a2: JsonObject) = withUnits(unit(0), unit(1), unit(2), unit(3), unit(4), changedE5a2)

    @Test fun E31_theE5a2UnitIsExact_andContinuesEveryChain() {
        assertEquals("premise: the sixth unit is S7-E5a2", "S7-E5a2", e5a2.str("id"))
        assertEquals("its parent is the S7-E5a1 commit and its record the scope confirmation",
            listOf("9f30832d1a14f08940619c35ce79f6fbdf136505", e5a2Approval), listOf(e5a2.str("source_parent"), e5a2.str("approval_record_sha256")))
        val changed = e5a2.getValue("changed").jsonObject
        assertEquals("the unit's exact changes", e5a2Changed, changed.keys)
        assertEquals("and no additions", emptySet<String>(), e5a2.getValue("added").jsonObject.keys)
        val n1c = n1.getValue("changed").jsonObject
        val e5a1c = e5a1.getValue("changed").jsonObject
        for (path in setOf(api, repo)) assertEquals("$path continues S7-N1's chain", n1c.getValue(path).jsonObject.str("to"),
            changed.getValue(path).jsonObject.str("from"))
        for (path in setOf(bankOwner, alertSection)) assertEquals("$path continues S7-E5a1's chain", e5a1c.getValue(path).jsonObject.str("to"),
            changed.getValue(path).jsonObject.str("from"))
        assertEquals("the holder continues S7-E5a1's addition", e5a1.getValue("added").jsonObject.getValue(bankSection).jsonPrimitive.content,
            changed.getValue(bankSection).jsonObject.str("from"))
        assertEquals("the transport's history is its product base", productBase.getValue(transport), transportEntry.str("from"))
        for (path in changed.keys - transport) {
            assertTrue("$path's bytes before S7-E5a2 are reviewed KRX-free", changed.getValue(path).jsonObject.str("from") in PostS6ApprovedDelta.NO_KRX_REVIEWED)
            assertFalse("$path is no forbidden S6 surface", path in PostS6ApprovedDelta.FORBIDDEN_PATHS ||
                PostS6ApprovedDelta.FORBIDDEN_PREFIXES.any { path.startsWith(it) })
        }
        assertEquals(emptyList<String>(), errors(json94c))
        val unreviewed = e5a2.with("changed", JsonObject(changed + (bankOwner to changedEntry(someHash, changed.getValue(bankOwner).jsonObject.str("to")))))
        assertTrue(errors(unitsWithE5a2(unreviewed)).containsAll(listOf("from $bankOwner", "krx-before-unreviewed $bankOwner")))
    }

    @Test fun E32_theTransportCoreExceptionValidates_andPinsNoKrxLines() {
        val core = PostS6ApprovedDelta.CORE_EXCEPTIONS.single { it.unitId == "S7-E5a2" }
        assertEquals(listOf(core.unitId, core.sourceParent, core.approvalRecordSha256, core.path, core.from, core.to),
            listOf(e5a2.str("id"), e5a2.str("source_parent"), e5a2.str("approval_record_sha256"), transport, transportEntry.str("from"),
                transportEntry.str("to")))
        assertTrue("premise: the transport is a forbidden S6 prefix", PostS6ApprovedDelta.FORBIDDEN_PREFIXES.any { transport.startsWith(it) })
        assertEquals("the transport names no KRX: its pinned lines are the empty text", PostS6ApprovedDelta.sha(ByteArray(0)), core.krxLinesSha256)
        assertEquals("the final bytes keep that", core.krxLinesSha256, PostS6ApprovedDelta.krxLinesSha256(File(transport).readText()))
        assertFalse("the transport's history is not on the KRX-free list", core.from in PostS6ApprovedDelta.NO_KRX_REVIEWED)
        val ledger = ledger94c
        val actual = sources94c
        val more = (actual.getValue(transport).toString(Charsets.UTF_8) + "\nprivate val krxBypass = 1\n").toByteArray()
        assertEquals("a KRX line added", listOf("actual-hash $transport", "core-krx-lines $transport"),
            PostS6ApprovedDelta.actualErrors(ledger, actual + (transport to more)))
    }

    @Test fun E33_anotherToOrFromForTheTransportIsForbidden() {
        val to = errors(unitsWithE5a2(e5a2WithTransport(changedEntry(transportEntry.str("from"), someHash))))
        assertTrue("another to: $to", to.containsAll(listOf("forbidden $transport", "krx-before-unreviewed $transport")))
        val from = errors(unitsWithE5a2(e5a2WithTransport(changedEntry(someHash, transportEntry.str("to")))))
        assertTrue("another from: $from", from.containsAll(listOf("forbidden $transport", "from $transport", "krx-before-unreviewed $transport")))
    }

    @Test fun E34_theTransportExceptionBelongsToItsOneUnit_andNoExceptionCrosses() {
        for ((label, other) in listOf(
            "another id" to e5a2.with("id", JsonPrimitive("S7-E5a3")),
            "another parent" to e5a2.with("source_parent", JsonPrimitive("1".repeat(40))),
            "another approval" to e5a2.with("approval_record_sha256", JsonPrimitive(someHash)),
            "S7-N1's approval" to e5a2.with("approval_record_sha256", JsonPrimitive(n1Approval))
        )) {
            val found = errors(unitsWithE5a2(other))
            assertTrue("$label: $found", found.containsAll(listOf("forbidden $transport", "krx-before-unreviewed $transport")))
        }
        val intoE5a1 = e5a1.with("changed", JsonObject(e5a1.getValue("changed").jsonObject + (transport to transportEntry)))
        val rest = e5a2.with("changed", JsonObject(e5a2.getValue("changed").jsonObject - transport))
        assertTrue("moved to S7-E5a1", errors(withUnits(unit(0), unit(1), unit(2), unit(3), intoE5a1, rest)).contains("forbidden $transport"))
        val messagingTo = n1.getValue("changed").jsonObject.getValue(messaging).jsonObject.str("to")
        val serviceInE5a2 = e5a2.with("changed", JsonObject(e5a2.getValue("changed").jsonObject + (messaging to changedEntry(messagingTo, someHash))))
        assertTrue("the service under S7-E5a2", errors(unitsWithE5a2(serviceInE5a2)).contains("forbidden $messaging"))
    }

    @Test fun E35_aLaterUnitCannotContinueTheTransportException() {
        val next = JsonObject(mapOf("id" to JsonPrimitive("S7-E5a3"), "source_parent" to JsonPrimitive("1".repeat(40)),
            "approval_record_sha256" to JsonPrimitive(e5a2Approval),
            "changed" to JsonObject(mapOf(transport to changedEntry(transportEntry.str("to"), someHash))), "added" to JsonObject(emptyMap())))
        assertTrue(errors(withUnits(unit(0), unit(1), unit(2), unit(3), unit(4), e5a2, next)).contains("forbidden $transport"))
        val actual = sources94c
        val otherFrom = PostS6ApprovedDelta.Ledger(mapOf(transport to someHash), mapOf(transport to transportEntry.str("to")))
        val more = actual.getValue(transport) + "\nprivate val krxBypass = 1\n".toByteArray()
        assertEquals("another history for the transport gets no exception: a KRX line is checked as on any path",
            listOf("actual-hash $transport", "krx-reference $transport"), PostS6ApprovedDelta.actualErrors(otherFrom, actual + (transport to more)))
    }

    // ---- S7-E5c bank push/tap (`R4c/S7/s7e5/s7e5c_exact_proposal.claude.r3.md`, user decision D1/D2 with its errata) ---------

    private val e5c get() = unit(6)
    private val e5cApproval = "d92df63aa74097d2342511c0ecdeda141c20fbd973f321b3ede5f5a94c3f017e"
    private val e5cParent = "e06fbb0202ce9af0da72d4f52640b233d711c8c5"
    private fun e5cEntry(path: String) = e5c.getValue("changed").jsonObject.getValue(path).jsonObject
    private fun e5cWith(path: String, entry: JsonObject) = e5c.with("changed", JsonObject(e5c.getValue("changed").jsonObject + (path to entry)))
    private fun unitsWithE5c(changedE5c: JsonObject) = withUnits(unit(0), unit(1), unit(2), unit(3), unit(4), unit(5), changedE5c)
    private val e5cCores get() = PostS6ApprovedDelta.CORE_EXCEPTIONS.filter { it.unitId == "S7-E5c" }

    @Test fun E41_theE5cUnitIsExact_andContinuesEveryChain() {
        assertEquals("premise: the seventh unit is S7-E5c", "S7-E5c", e5c.str("id"))
        assertEquals("its parent is the S7-E5a2 commit and its record the agreed exact design",
            listOf(e5cParent, e5cApproval), listOf(e5c.str("source_parent"), e5c.str("approval_record_sha256")))
        val changed = e5c.getValue("changed").jsonObject
        assertEquals("the unit's exact changes", e5cChanged, changed.keys)
        assertEquals("and no additions", emptySet<String>(), e5c.getValue("added").jsonObject.keys)
        assertEquals("the service continues S7-N1's link", messagingEntry.str("to"), e5cEntry(messaging).str("from"))
        assertEquals("the activity's history is its product base", productBase.getValue(activity), e5cEntry(activity).str("from"))
        assertEquals("the registry continues S7-N1's addition", n1.getValue("added").jsonObject.getValue(registry).jsonPrimitive.content,
            e5cEntry(registry).str("from"))
        assertEquals("the owner continues S7-E5a2's chain", e5a2.getValue("changed").jsonObject.getValue(bankOwner).jsonObject.str("to"),
            e5cEntry(bankOwner).str("from"))
        for (path in setOf(registry, bankOwner)) {
            assertTrue("$path's bytes before S7-E5c are reviewed KRX-free", e5cEntry(path).str("from") in PostS6ApprovedDelta.NO_KRX_REVIEWED)
            assertFalse("$path is no forbidden S6 surface", path in PostS6ApprovedDelta.FORBIDDEN_PATHS ||
                PostS6ApprovedDelta.FORBIDDEN_PREFIXES.any { path.startsWith(it) })
        }
        assertEquals(emptyList<String>(), errors(json94c))
    }

    @Test fun E42_theTwoE5cExceptionsValidate_andTheKrxCheckUsesEachPathsRealLastFrom() {
        assertEquals("two exceptions, the service and the activity", listOf(messaging, activity), e5cCores.map { it.path })
        for (core in e5cCores) {
            val entry = e5cEntry(core.path)
            assertEquals(listOf(core.sourceParent, core.approvalRecordSha256, core.from, core.to),
                listOf(e5cParent, e5cApproval, entry.str("from"), entry.str("to")))
            assertTrue("premise: ${core.path} is a forbidden S6 surface", core.path in PostS6ApprovedDelta.FORBIDDEN_PATHS)
            assertFalse("${core.path}'s history before S7-E5c is not on the KRX-free list", core.from in PostS6ApprovedDelta.NO_KRX_REVIEWED)
            assertEquals("the final bytes keep the pinned KRX lines", core.krxLinesSha256, PostS6ApprovedDelta.krxLinesSha256(sourcesS1037.getValue(core.path).toString(Charsets.UTF_8)))
        }
        val n1Core = PostS6ApprovedDelta.CORE_EXCEPTIONS.single { it.unitId == "S7-N1" }
        assertEquals("the service's two links pin the same KRX lines", n1Core.krxLinesSha256, e5cCores.first { it.path == messaging }.krxLinesSha256)
        assertEquals("the activity's reviewed KRX lines", "e61ab21d19206fde24d0b2a8d74e0e75def7397c1ac1d3be33f8514b07b725aa",
            e5cCores.first { it.path == activity }.krxLinesSha256)
        val ledger = ledger94c
        // S8-6 continues both paths from S7-E5c's to through its own CoreException; the history origin is unchanged.
        val s86Core = { path: String -> PostS6ApprovedDelta.CORE_EXCEPTIONS.single { it.unitId == "S8-6" && it.path == path } }
        assertEquals("the service's last from is S8-6's real from (S7-E5c's to), its original the product base",
            listOf(e5cCores.first { it.path == messaging }.to, s86Core(messaging).from, productBase.getValue(messaging)),
            listOf(ledger.lastFrom[messaging], ledger.lastFrom[messaging], ledger.original[messaging]))
        assertEquals("the activity's last from is S8-6's real from (S7-E5c's to), its original the product base",
            listOf(e5cCores.first { it.path == activity }.to, s86Core(activity).from, productBase.getValue(activity)),
            listOf(ledger.lastFrom[activity], ledger.lastFrom[activity], ledger.original[activity]))
        val lastRegistryChange = json94c.getValue("units").jsonArray.map { it.jsonObject }.last { registry in it.getValue("changed").jsonObject }
        assertEquals("an added path's last from is its last change's from",
            lastRegistryChange.getValue("changed").jsonObject.getValue(registry).jsonObject.str("from"), ledger.lastFrom[registry])
        assertEquals("and it stays an addition in history", null, ledger.original[registry])
        assertEquals(emptyList<String>(), PostS6ApprovedDelta.actualErrors(ledger, sources94c))
        // The cumulative original→final pair is no exception: a hand-built ledger that names it gets no KRX pass.
        // The checkout's final bytes (S8-6's to, after S7-E5c's link) under the cumulative pair: only the KRX rule can refuse it.
        val cumulative = PostS6ApprovedDelta.Ledger(mapOf(messaging to productBase.getValue(messaging)), mapOf(messaging to ledger.final.getValue(messaging)))
        assertEquals("the synthetic pair is KRX-checked as any path", listOf("krx-reference $messaging"),
            PostS6ApprovedDelta.actualErrors(cumulative, sources94c))
    }

    @Test fun E43_aMissingOrUnapprovedPredecessorLinkFailsTheWholeLedger() {
        val n1WithoutService = n1.with("changed", JsonObject(n1.getValue("changed").jsonObject - messaging))
        val dropped = PostS6ApprovedDelta.parse(withUnits(unit(0), unit(1), unit(2), n1WithoutService, unit(4), unit(5), e5c).toString().toByteArray(),
            inventory, s64b, null)
        assertTrue("the E5c link no longer continues anything: ${dropped.first}", dropped.first.contains("from $messaging"))
        assertEquals("and there is no ledger", null, dropped.second)
        val wrongApproval = n1.with("approval_record_sha256", JsonPrimitive(someHash))
        val broken = PostS6ApprovedDelta.parse(withUnits(unit(0), unit(1), unit(2), wrongApproval, unit(4), unit(5), e5c).toString().toByteArray(),
            inventory, s64b, null)
        assertTrue("the predecessor's own exception fails though the last pair matches: ${broken.first}",
            broken.first.contains("forbidden $messaging"))
        assertEquals("and there is no ledger", null, broken.second)
    }

    @Test fun E44_eachE5cExceptionBelongsToItsOneUnitParentPathAndTo() {
        val elsewhere = (PostS6ApprovedDelta.FORBIDDEN_PATHS - ledger94c.final.keys).sorted().first()
        for (path in listOf(messaging, activity)) {
            val entry = e5cEntry(path)
            for ((label, other) in listOf(
                "another id" to e5c.with("id", JsonPrimitive("S7-E5d")),
                "another parent" to e5c.with("source_parent", JsonPrimitive("1".repeat(40))),
                "another approval" to e5c.with("approval_record_sha256", JsonPrimitive(someHash)),
                "S7-E5a2's approval" to e5c.with("approval_record_sha256", JsonPrimitive(e5a2Approval)),
                "another to" to e5cWith(path, changedEntry(entry.str("from"), someHash))
            )) {
                val found = errors(unitsWithE5c(other))
                assertTrue("$path $label: $found", found.contains("forbidden $path"))
            }
            val rest = e5c.getValue("changed").jsonObject - path
            val moved = e5c.with("changed", JsonObject(rest + (elsewhere to entry)))
            assertTrue("$path moved to $elsewhere", errors(unitsWithE5c(moved)).contains("forbidden $elsewhere"))
            val asAddition = e5c.with("changed", JsonObject(rest)).with("added", JsonObject(mapOf(path to JsonPrimitive(entry.str("to")))))
            assertTrue("$path as an addition", errors(unitsWithE5c(asAddition)).contains("forbidden $path"))
        }
    }

    @Test fun E45_theE5cPathsKrxLinesArePinned_andAnyOtherByteIsAnActualHash() {
        val ledger = ledger94c
        val actual = sources94c
        for (path in listOf(messaging, activity)) {
            val text = actual.getValue(path).toString(Charsets.UTF_8)
            assertTrue("premise: $path has a KRX line", "if (krxContestSwitch.enabled) {" in text)
            val edited = text.replaceFirst("if (krxContestSwitch.enabled) {", "if (krxContestSwitch.enabled ) {").toByteArray()
            assertEquals("$path: a KRX line edited", listOf("actual-hash $path", "core-krx-lines $path"),
                PostS6ApprovedDelta.actualErrors(ledger, actual + (path to edited)))
            val more = (text + "\nprivate val krxBypass = 1\n").toByteArray()
            assertEquals("$path: a KRX line added", listOf("actual-hash $path", "core-krx-lines $path"),
                PostS6ApprovedDelta.actualErrors(ledger, actual + (path to more)))
            val plain = (text + "\n// a comment with krx in it\n").toByteArray()
            assertEquals("$path: any other byte", listOf("actual-hash $path"), PostS6ApprovedDelta.actualErrors(ledger, actual + (path to plain)))
        }
    }

    @Test fun E46_aLaterUnitCannotContinueTheE5cExceptions() {
        for (path in listOf(messaging, activity)) {
            val next = JsonObject(mapOf("id" to JsonPrimitive("S7-E5d"), "source_parent" to JsonPrimitive("1".repeat(40)),
                "approval_record_sha256" to JsonPrimitive(e5cApproval),
                "changed" to JsonObject(mapOf(path to changedEntry(e5cEntry(path).str("to"), someHash))), "added" to JsonObject(emptyMap())))
            assertTrue("$path", errors(withUnits(unit(0), unit(1), unit(2), unit(3), unit(4), unit(5), e5c, next)).contains("forbidden $path"))
        }
    }

    /**
     * Gap G14 (`s7e5c_gaphunt.codex.r1.md` §3): each E5c exception binds its from. Only that one entry's from changes, the rest of
     * the unit and every other unit stay as approved; the forbidden rule must fire for it on its own, beside the chain errors.
     */
    @Test fun `S7E5C_G14_E47 each E5c exception from alone is forbidden`() {
        val (control, controlLedger) = PostS6ApprovedDelta.parse(unitsWithE5c(e5c).toString().toByteArray(), inventory, s64b, null)
        assertEquals("premise: the unaltered E5c unit validates", emptyList<String>(), control)
        assertTrue("premise: and folds a ledger", controlLedger != null)
        for (path in listOf(messaging, activity)) {
            val entry = e5cEntry(path)
            assertTrue("premise: $path is a forbidden S6 surface", path in PostS6ApprovedDelta.FORBIDDEN_PATHS)
            val (found, ledger) = PostS6ApprovedDelta.parse(
                unitsWithE5c(e5cWith(path, changedEntry(someHash, entry.str("to")))).toString().toByteArray(), inventory, s64b, null)
            assertEquals("$path another from alone: forbidden, the broken link and the unreviewed history, and nothing else",
                listOf("forbidden $path", "from $path", "krx-before-unreviewed $path"), found)
            assertEquals("$path another from alone: no ledger", null, ledger)
        }
    }

    // ---- S7-E5b1: the owner's create and edit (s7e5b1_api_agreed.r1.md), one KRX-free changed path, no exception ----

    private val e5b1 get() = unit(7)
    private val e5b1Approval = "987b55d2c712b8d9ca4d6db74321a85f08da1886a4a0c9c41b3335781d753354"
    private val e5b1Parent = "222c520ad1105bdad2317d1c28ecf3d03dca79da"
    private fun unitsWithE5b1(changedE5b1: JsonObject) = withUnits(unit(0), unit(1), unit(2), unit(3), unit(4), unit(5), unit(6), changedE5b1)

    @Test fun E48_theE5b1UnitIsExact_andContinuesTheOwnersChain() {
        assertEquals("premise: the eighth unit is S7-E5b1", "S7-E5b1", e5b1.str("id"))
        assertEquals("its parent is the S7-E5c commit and its record the agreed API",
            listOf(e5b1Parent, e5b1Approval), listOf(e5b1.str("source_parent"), e5b1.str("approval_record_sha256")))
        val changed = e5b1.getValue("changed").jsonObject
        assertEquals("only the owner changes", setOf(bankOwner), changed.keys)
        assertEquals("and nothing is added", emptySet<String>(), e5b1.getValue("added").jsonObject.keys)
        val entry = changed.getValue(bankOwner).jsonObject
        assertEquals("the owner continues S7-E5c's chain", e5cEntry(bankOwner).str("to"), entry.str("from"))
        assertTrue("the owner's bytes before S7-E5b1 are reviewed KRX-free", entry.str("from") in PostS6ApprovedDelta.NO_KRX_REVIEWED)
        assertFalse("the owner is no forbidden S6 surface", bankOwner in PostS6ApprovedDelta.FORBIDDEN_PATHS ||
            PostS6ApprovedDelta.FORBIDDEN_PREFIXES.any { bankOwner.startsWith(it) })
        assertTrue("no core exception belongs to S7-E5b1", PostS6ApprovedDelta.CORE_EXCEPTIONS.none { it.unitId == "S7-E5b1" })
        assertEquals(emptyList<String>(), errors(json94c))
    }

    @Test fun E49_theE5b1UnitRefusesAnotherFromAndAnyForbiddenPath() {
        val entry = e5b1.getValue("changed").jsonObject.getValue(bankOwner).jsonObject
        val (control, controlLedger) = PostS6ApprovedDelta.parse(unitsWithE5b1(e5b1).toString().toByteArray(), inventory, s64b, null)
        assertEquals("premise: the unaltered E5b1 unit validates", emptyList<String>(), control)
        assertTrue("premise: and folds a ledger", controlLedger != null)
        val unreviewed = e5b1.with("changed", JsonObject(mapOf(bankOwner to changedEntry(someHash, entry.str("to")))))
        assertEquals("another from: the broken link and the unreviewed history",
            listOf("from $bankOwner", "krx-before-unreviewed $bankOwner"),
            PostS6ApprovedDelta.parse(unitsWithE5b1(unreviewed).toString().toByteArray(), inventory, s64b, null).first)
        val messagingTo = e5cEntry(messaging).str("to")
        val forbidden = e5b1.with("changed", JsonObject(mapOf(bankOwner to entry, messaging to changedEntry(messagingTo, someHash))))
        assertTrue("a forbidden path without its own exception",
            PostS6ApprovedDelta.parse(unitsWithE5b1(forbidden).toString().toByteArray(), inventory, s64b, null).first.contains("forbidden $messaging"))
    }

    // ---- S7-E5b2a: capability, D21 reconcile and the registry hook (s7e5b2_api_agreed.r1.md), three KRX-free changes and three additions ----

    private val e5b2a get() = unit(8)
    private val e5b2aApproval = "645ed19342712dc6587d9ac963d56fd89f5c70a04101840c20fb4bee4befbbd8"
    private val e5b2aParent = "a350518724e22a275e2bafd0f0158a47b16d8d81"
    private val pushManager = base + "service/PushNotificationManager.kt"
    private val pushCoordinator = base + "service/PushRegistrationCoordinator.kt"
    private val e5b2aChanged = setOf(registry, pushManager, pushCoordinator)
    private val e5b2aAdded = listOf("NotificationCapability.kt", "NotificationCapabilityMonitor.kt", "PushIntentReconciler.kt").map { base + "service/$it" }.toSet()
    private fun unitsWithE5b2a(changedE5b2a: JsonObject) =
        withUnits(unit(0), unit(1), unit(2), unit(3), unit(4), unit(5), unit(6), unit(7), changedE5b2a)

    @Test fun E50_theE5b2aUnitIsExact_andContinuesTheRegistrysChain() {
        assertEquals("premise: the ninth unit is S7-E5b2a", "S7-E5b2a", e5b2a.str("id"))
        assertEquals("its parent is the S7-E5b1 commit and its record the agreed API",
            listOf(e5b2aParent, e5b2aApproval), listOf(e5b2a.str("source_parent"), e5b2a.str("approval_record_sha256")))
        val changed = e5b2a.getValue("changed").jsonObject
        assertEquals("the registry and the two push files change", e5b2aChanged, changed.keys)
        assertEquals("and three files are added", e5b2aAdded, e5b2a.getValue("added").jsonObject.keys)
        assertEquals("the registry continues S7-E5c's chain", e5cEntry(registry).str("to"), changed.getValue(registry).jsonObject.str("from"))
        for ((path, entry) in changed) {
            assertTrue("$path: the bytes before S7-E5b2a are reviewed KRX-free", entry.jsonObject.str("from") in PostS6ApprovedDelta.NO_KRX_REVIEWED)
            assertFalse("$path is no forbidden S6 surface", path in PostS6ApprovedDelta.FORBIDDEN_PATHS ||
                PostS6ApprovedDelta.FORBIDDEN_PREFIXES.any { path.startsWith(it) })
        }
        for (path in e5b2aAdded) assertFalse("$path is no forbidden S6 surface", path in PostS6ApprovedDelta.FORBIDDEN_PATHS ||
            PostS6ApprovedDelta.FORBIDDEN_PREFIXES.any { path.startsWith(it) })
        assertTrue("no core exception belongs to S7-E5b2a", PostS6ApprovedDelta.CORE_EXCEPTIONS.none { it.unitId == "S7-E5b2a" })
        assertEquals(emptyList<String>(), errors(json94c))
    }

    @Test fun E51_theE5b2aUnitRefusesAnotherFromAnUnreviewedOneAndAForbiddenAddition() {
        val changed = e5b2a.getValue("changed").jsonObject
        val (control, controlLedger) = PostS6ApprovedDelta.parse(unitsWithE5b2a(e5b2a).toString().toByteArray(), inventory, s64b, null)
        assertEquals("premise: the unaltered E5b2a unit validates", emptyList<String>(), control)
        assertTrue("premise: and folds a ledger", controlLedger != null)
        val registryTo = changed.getValue(registry).jsonObject.str("to")
        val broken = e5b2a.with("changed", JsonObject(changed + (registry to changedEntry(someHash, registryTo))))
        assertEquals("another from on the registry: the broken link and the unreviewed history",
            listOf("from $registry", "krx-before-unreviewed $registry"),
            PostS6ApprovedDelta.parse(unitsWithE5b2a(broken).toString().toByteArray(), inventory, s64b, null).first)
        val forbiddenAdd = base + "data/entitlements/S7E5b2aProbe.kt"
        val withForbidden = e5b2a.with("added", JsonObject(e5b2a.getValue("added").jsonObject + (forbiddenAdd to JsonPrimitive(someHash))))
        assertTrue("an addition under a forbidden prefix",
            PostS6ApprovedDelta.parse(unitsWithE5b2a(withForbidden).toString().toByteArray(), inventory, s64b, null).first.contains("forbidden $forbiddenAdd"))
    }

    // ---- S7-E5b2b1: the permission helper and the settings row (s7e5b2b_start_agreed.r1.md, errata r2 E5), one KRX-free change and one addition ----

    private val e5b2b1 get() = unit(9)
    private val e5b2b1Approval = "daf92b86237e40f079c01b8525b3f2b185b71d74c603e114c83b6fa6f17742a0"
    private val e5b2b1Parent = "ca543affdbd859a01b0a08ea0e856226398de4af"
    private val settingsScreen = base + "ui/settings/SettingsScreen.kt"
    private val e5b2b1Added = setOf(base + "ui/alert/NotificationPermissionAction.kt")
    private fun unitsWithE5b2b1(changedE5b2b1: JsonObject) =
        withUnits(unit(0), unit(1), unit(2), unit(3), unit(4), unit(5), unit(6), unit(7), unit(8), changedE5b2b1)

    @Test fun E52_theE5b2b1UnitIsExact_andStartsTheSettingsScreensChain() {
        assertEquals("premise: the tenth unit is S7-E5b2b1", "S7-E5b2b1", e5b2b1.str("id"))
        assertEquals("its parent is the S7-E5b2a commit and its record the agreed start decisions",
            listOf(e5b2b1Parent, e5b2b1Approval), listOf(e5b2b1.str("source_parent"), e5b2b1.str("approval_record_sha256")))
        val changed = e5b2b1.getValue("changed").jsonObject
        assertEquals("only the settings screen changes", setOf(settingsScreen), changed.keys)
        assertEquals("and the helper is added", e5b2b1Added, e5b2b1.getValue("added").jsonObject.keys)
        assertEquals("the settings screen starts from its product base", productBase.getValue(settingsScreen),
            changed.getValue(settingsScreen).jsonObject.str("from"))
        assertTrue("the bytes before S7-E5b2b1 are reviewed KRX-free", changed.getValue(settingsScreen).jsonObject.str("from") in PostS6ApprovedDelta.NO_KRX_REVIEWED)
        for (path in changed.keys + e5b2b1Added) assertFalse("$path is no forbidden S6 surface", path in PostS6ApprovedDelta.FORBIDDEN_PATHS ||
            PostS6ApprovedDelta.FORBIDDEN_PREFIXES.any { path.startsWith(it) })
        assertTrue("no core exception belongs to S7-E5b2b1", PostS6ApprovedDelta.CORE_EXCEPTIONS.none { it.unitId == "S7-E5b2b1" })
        assertEquals(emptyList<String>(), errors(json94c))
    }

    @Test fun E53_theE5b2b1UnitRefusesAnotherFromAnUnreviewedOneAndAForbiddenAddition() {
        val changed = e5b2b1.getValue("changed").jsonObject
        val (control, controlLedger) = PostS6ApprovedDelta.parse(unitsWithE5b2b1(e5b2b1).toString().toByteArray(), inventory, s64b, null)
        assertEquals("premise: the unaltered E5b2b1 unit validates", emptyList<String>(), control)
        assertTrue("premise: and folds a ledger", controlLedger != null)
        val settingsTo = changed.getValue(settingsScreen).jsonObject.str("to")
        val broken = e5b2b1.with("changed", JsonObject(changed + (settingsScreen to changedEntry(someHash, settingsTo))))
        assertEquals("another from on the settings screen: the broken link and the unreviewed history",
            listOf("from $settingsScreen", "krx-before-unreviewed $settingsScreen"),
            PostS6ApprovedDelta.parse(unitsWithE5b2b1(broken).toString().toByteArray(), inventory, s64b, null).first)
        val forbiddenAdd = base + "data/entitlements/S7E5b2b1Probe.kt"
        val withForbidden = e5b2b1.with("added", JsonObject(e5b2b1.getValue("added").jsonObject + (forbiddenAdd to JsonPrimitive(someHash))))
        assertTrue("an addition under a forbidden prefix",
            PostS6ApprovedDelta.parse(unitsWithE5b2b1(withForbidden).toString().toByteArray(), inventory, s64b, null).first.contains("forbidden $forbiddenAdd"))
    }

    // ---- S7-E5b2b2: the section's prompt and banner and the holder's helper call (s7e5b2b_start_agreed.r1.md D1, errata r2 E5), two KRX-free changes ----

    private val e5b2b2 get() = unit(10)
    private val e5b2b2Parent = "876a3cf3b27fda1b62e770c8b8428f592726465b"
    private val e5b2b2Changed = setOf(alertSection, bankSection)
    private fun unitsWithE5b2b2(changedE5b2b2: JsonObject) =
        withUnits(unit(0), unit(1), unit(2), unit(3), unit(4), unit(5), unit(6), unit(7), unit(8), unit(9), changedE5b2b2)

    @Test fun E54_theE5b2b2UnitIsExact_andContinuesTheSectionsChains() {
        assertEquals("premise: the eleventh unit is S7-E5b2b2", "S7-E5b2b2", e5b2b2.str("id"))
        assertEquals("its parent is the S7-E5b2b1 commit and its record the agreed start decisions",
            listOf(e5b2b2Parent, e5b2b1Approval), listOf(e5b2b2.str("source_parent"), e5b2b2.str("approval_record_sha256")))
        val changed = e5b2b2.getValue("changed").jsonObject
        assertEquals("the section and its holder change", e5b2b2Changed, changed.keys)
        assertEquals("and nothing is added", emptySet<String>(), e5b2b2.getValue("added").jsonObject.keys)
        val e5a2c = e5a2.getValue("changed").jsonObject
        for (path in e5b2b2Changed) {
            assertEquals("$path continues S7-E5a2's chain", e5a2c.getValue(path).jsonObject.str("to"), changed.getValue(path).jsonObject.str("from"))
            assertTrue("$path: the bytes before S7-E5b2b2 are reviewed KRX-free", changed.getValue(path).jsonObject.str("from") in PostS6ApprovedDelta.NO_KRX_REVIEWED)
            assertFalse("$path is no forbidden S6 surface", path in PostS6ApprovedDelta.FORBIDDEN_PATHS ||
                PostS6ApprovedDelta.FORBIDDEN_PREFIXES.any { path.startsWith(it) })
        }
        assertTrue("no unit between S7-E5a2 and S7-E5b2b2 changes them", (6..9).none { i -> unit(i).getValue("changed").jsonObject.keys.any { it in e5b2b2Changed } })
        assertTrue("no core exception belongs to S7-E5b2b2", PostS6ApprovedDelta.CORE_EXCEPTIONS.none { it.unitId == "S7-E5b2b2" })
        assertEquals(emptyList<String>(), errors(json94c))
    }

    @Test fun E55_theE5b2b2UnitRefusesAnotherFromAnUnreviewedOneAndAForbiddenAddition() {
        val changed = e5b2b2.getValue("changed").jsonObject
        val (control, controlLedger) = PostS6ApprovedDelta.parse(unitsWithE5b2b2(e5b2b2).toString().toByteArray(), inventory, s64b, null)
        assertEquals("premise: the unaltered E5b2b2 unit validates", emptyList<String>(), control)
        assertTrue("premise: and folds a ledger", controlLedger != null)
        for (path in e5b2b2Changed) {
            val to = changed.getValue(path).jsonObject.str("to")
            val broken = e5b2b2.with("changed", JsonObject(changed + (path to changedEntry(someHash, to))))
            assertEquals("another from on $path: the broken link and the unreviewed history",
                listOf("from $path", "krx-before-unreviewed $path"),
                PostS6ApprovedDelta.parse(unitsWithE5b2b2(broken).toString().toByteArray(), inventory, s64b, null).first)
        }
        val forbiddenAdd = base + "data/entitlements/S7E5b2b2Probe.kt"
        val withForbidden = e5b2b2.with("added", JsonObject(e5b2b2.getValue("added").jsonObject + (forbiddenAdd to JsonPrimitive(someHash))))
        assertTrue("an addition under a forbidden prefix",
            PostS6ApprovedDelta.parse(unitsWithE5b2b2(withForbidden).toString().toByteArray(), inventory, s64b, null).first.contains("forbidden $forbiddenAdd"))
    }

    // ---- S7-E5b3a: the bank alert editor's model and sheet (s7e5b3_api_agreed.r1.md D1–D3, D8), one KRX-free change and one addition ----

    private val e5b3a get() = unit(11)
    private val e5b3aApproval = "065d153a639ff036bd8fc09438c4f6d6c497048f8e1223f72871f3273b18c496"
    private val e5b3aParent = "668d073f8506f1eb2e0c558442870e8d973fb51c"
    private val alertSheet = base + "ui/alert/AlertAddSheet.kt"
    private val e5b3aAdded = setOf(base + "ui/alert/BankAlertEditor.kt")
    private fun unitsWithE5b3a(changedE5b3a: JsonObject) =
        withUnits(unit(0), unit(1), unit(2), unit(3), unit(4), unit(5), unit(6), unit(7), unit(8), unit(9), unit(10), changedE5b3a)

    @Test fun E56_theE5b3aUnitIsExact_andStartsTheSheetsChain() {
        assertEquals("premise: the twelfth unit is S7-E5b3a", "S7-E5b3a", e5b3a.str("id"))
        assertEquals("its parent is the S7-E5b2b2 commit and its record the agreed E5b3 API",
            listOf(e5b3aParent, e5b3aApproval), listOf(e5b3a.str("source_parent"), e5b3a.str("approval_record_sha256")))
        val changed = e5b3a.getValue("changed").jsonObject
        assertEquals("only the sheet changes", setOf(alertSheet), changed.keys)
        assertEquals("and the editor model is added", e5b3aAdded, e5b3a.getValue("added").jsonObject.keys)
        assertEquals("the sheet starts from its product base", productBase.getValue(alertSheet), changed.getValue(alertSheet).jsonObject.str("from"))
        assertTrue("no earlier unit touches the sheet", (0..10).none { i -> alertSheet in unit(i).getValue("changed").jsonObject.keys })
        assertTrue("the bytes before S7-E5b3a are reviewed KRX-free", changed.getValue(alertSheet).jsonObject.str("from") in PostS6ApprovedDelta.NO_KRX_REVIEWED)
        for (path in changed.keys + e5b3aAdded) assertFalse("$path is no forbidden S6 surface", path in PostS6ApprovedDelta.FORBIDDEN_PATHS ||
            PostS6ApprovedDelta.FORBIDDEN_PREFIXES.any { path.startsWith(it) })
        assertTrue("no core exception belongs to S7-E5b3a", PostS6ApprovedDelta.CORE_EXCEPTIONS.none { it.unitId == "S7-E5b3a" })
        assertEquals(emptyList<String>(), errors(json94c))
    }

    @Test fun E57_theE5b3aUnitRefusesAnotherFromAnUnreviewedOneAndAForbiddenAddition() {
        val changed = e5b3a.getValue("changed").jsonObject
        val (control, controlLedger) = PostS6ApprovedDelta.parse(unitsWithE5b3a(e5b3a).toString().toByteArray(), inventory, s64b, null)
        assertEquals("premise: the unaltered E5b3a unit validates", emptyList<String>(), control)
        assertTrue("premise: and folds a ledger", controlLedger != null)
        val sheetTo = changed.getValue(alertSheet).jsonObject.str("to")
        val broken = e5b3a.with("changed", JsonObject(changed + (alertSheet to changedEntry(someHash, sheetTo))))
        assertEquals("another from on the sheet: the broken link and the unreviewed history",
            listOf("from $alertSheet", "krx-before-unreviewed $alertSheet"),
            PostS6ApprovedDelta.parse(unitsWithE5b3a(broken).toString().toByteArray(), inventory, s64b, null).first)
        val forbiddenAdd = base + "data/entitlements/S7E5b3aProbe.kt"
        val withForbidden = e5b3a.with("added", JsonObject(e5b3a.getValue("added").jsonObject + (forbiddenAdd to JsonPrimitive(someHash))))
        assertTrue("an addition under a forbidden prefix",
            PostS6ApprovedDelta.parse(unitsWithE5b3a(withForbidden).toString().toByteArray(), inventory, s64b, null).first.contains("forbidden $forbiddenAdd"))
    }

    // ---- S7-E5b3b: the alert quotes and the section's editor entry (s7e5b3_api_agreed.r1.md D4, D5, D8), five KRX-free changes ----

    private val e5b3b get() = unit(12)
    private val e5b3bParent = "963835d6b9aac869a2face4c6b583558376af569"
    private val presenter = base + "ui/premium/PremiumTopicPresenter.kt"
    private val uiState = base + "ui/premium/PremiumTopicUiState.kt"
    private val e5b3bNew = setOf(presenter, uiState)
    private val e5b3bChanged = setOf(alertSection, bankSection, presenter, uiState, route)
    private fun unitsWithE5b3b(changedE5b3b: JsonObject) =
        withUnits(unit(0), unit(1), unit(2), unit(3), unit(4), unit(5), unit(6), unit(7), unit(8), unit(9), unit(10), unit(11), changedE5b3b)

    @Test fun E58_theE5b3bUnitIsExact_andContinuesEveryChain() {
        assertEquals("premise: the thirteenth unit is S7-E5b3b", "S7-E5b3b", e5b3b.str("id"))
        assertEquals("its parent is the S7-E5b3a commit and its record the agreed E5b3 API",
            listOf(e5b3bParent, e5b3aApproval), listOf(e5b3b.str("source_parent"), e5b3b.str("approval_record_sha256")))
        val changed = e5b3b.getValue("changed").jsonObject
        assertEquals("the section, its holder, the presenter, the ui state and the route change", e5b3bChanged, changed.keys)
        assertEquals("and nothing is added", emptySet<String>(), e5b3b.getValue("added").jsonObject.keys)
        val earlier = (0..11).map { unit(it) }
        for (path in e5b3bChanged) {
            val previous = earlier.lastOrNull { path in it.getValue("changed").jsonObject.keys || path in it.getValue("added").jsonObject.keys }
            val expected = when {
                previous == null -> productBase.getValue(path)
                path in previous.getValue("changed").jsonObject.keys -> previous.getValue("changed").jsonObject.getValue(path).jsonObject.str("to")
                else -> previous.getValue("added").jsonObject.getValue(path).jsonPrimitive.content
            }
            assertEquals("$path continues its chain", expected, changed.getValue(path).jsonObject.str("from"))
            assertTrue("$path: the bytes before S7-E5b3b are reviewed KRX-free", changed.getValue(path).jsonObject.str("from") in PostS6ApprovedDelta.NO_KRX_REVIEWED)
            assertFalse("$path is no forbidden S6 surface", path in PostS6ApprovedDelta.FORBIDDEN_PATHS ||
                PostS6ApprovedDelta.FORBIDDEN_PREFIXES.any { path.startsWith(it) })
        }
        for (path in e5b3bNew) assertTrue("$path enters the ledger here", earlier.none { path in it.getValue("changed").jsonObject.keys })
        assertTrue("no core exception belongs to S7-E5b3b", PostS6ApprovedDelta.CORE_EXCEPTIONS.none { it.unitId == "S7-E5b3b" })
        assertEquals(emptyList<String>(), errors(json94c))
    }

    @Test fun E59_theE5b3bUnitRefusesAnotherFromAnUnreviewedOneAndAForbiddenAddition() {
        val changed = e5b3b.getValue("changed").jsonObject
        val (control, controlLedger) = PostS6ApprovedDelta.parse(unitsWithE5b3b(e5b3b).toString().toByteArray(), inventory, s64b, null)
        assertEquals("premise: the unaltered E5b3b unit validates", emptyList<String>(), control)
        assertTrue("premise: and folds a ledger", controlLedger != null)
        for (path in e5b3bChanged) {
            val to = changed.getValue(path).jsonObject.str("to")
            val broken = e5b3b.with("changed", JsonObject(changed + (path to changedEntry(someHash, to))))
            assertEquals("another from on $path: the broken link and the unreviewed history",
                listOf("from $path", "krx-before-unreviewed $path"),
                PostS6ApprovedDelta.parse(unitsWithE5b3b(broken).toString().toByteArray(), inventory, s64b, null).first)
        }
        val forbiddenAdd = base + "data/entitlements/S7E5b3bProbe.kt"
        val withForbidden = e5b3b.with("added", JsonObject(e5b3b.getValue("added").jsonObject + (forbiddenAdd to JsonPrimitive(someHash))))
        assertTrue("an addition under a forbidden prefix",
            PostS6ApprovedDelta.parse(unitsWithE5b3b(withForbidden).toString().toByteArray(), inventory, s64b, null).first.contains("forbidden $forbiddenAdd"))
    }

    // ---- S7-E5b4a: the shared user-intent DataStore and the dormant last-bank store (s7e5b4_api_agreed.r1.md §2.1), one KRX-free change and two additions ----

    private val e5b4a get() = unit(13)
    private val e5b4aParent = "82e28ffa1dad0468caa233b38b8d80f1b10991c3"
    private val e5b4aApproval = "7a96b3cab73c17d01f0356bde25c372b732a1849cb812aa0283bd3a5dca00cd2"
    private val rateRowStore = base + "data/local/RateRowPreferenceStore.kt"
    private val e5b4aAdded = setOf(base + "data/local/UserIntentDataStore.kt", base + "data/local/LastSelectedBankStore.kt")
    private fun unitsWithE5b4a(changedE5b4a: JsonObject) =
        withUnits(unit(0), unit(1), unit(2), unit(3), unit(4), unit(5), unit(6), unit(7), unit(8), unit(9), unit(10), unit(11), unit(12), changedE5b4a)

    @Test fun E60_theE5b4aUnitIsExact_andStartsTheRateRowStoresChain() {
        assertEquals("premise: the fourteenth unit is S7-E5b4a", "S7-E5b4a", e5b4a.str("id"))
        assertEquals("its parent is the S7-E5b3b commit and its record the agreed E5b4 API",
            listOf(e5b4aParent, e5b4aApproval), listOf(e5b4a.str("source_parent"), e5b4a.str("approval_record_sha256")))
        val changed = e5b4a.getValue("changed").jsonObject
        assertEquals("only the rate row store changes", setOf(rateRowStore), changed.keys)
        assertEquals("and the shared delegate and the bank store are added", e5b4aAdded, e5b4a.getValue("added").jsonObject.keys)
        assertEquals("the rate row store starts from its product base", productBase.getValue(rateRowStore), changed.getValue(rateRowStore).jsonObject.str("from"))
        assertTrue("no earlier unit touches the rate row store", (0..12).none { i -> rateRowStore in unit(i).getValue("changed").jsonObject.keys })
        for (path in e5b4aAdded) {
            assertFalse("$path is new to the product", path in productBase)
            assertTrue("$path enters the ledger here", (0..12).none { i -> path in unit(i).getValue("changed").jsonObject.keys || path in unit(i).getValue("added").jsonObject.keys })
        }
        assertTrue("the bytes before S7-E5b4a are reviewed KRX-free", changed.getValue(rateRowStore).jsonObject.str("from") in PostS6ApprovedDelta.NO_KRX_REVIEWED)
        for (path in changed.keys + e5b4aAdded) assertFalse("$path is no forbidden S6 surface", path in PostS6ApprovedDelta.FORBIDDEN_PATHS ||
            PostS6ApprovedDelta.FORBIDDEN_PREFIXES.any { path.startsWith(it) })
        assertTrue("no core exception belongs to S7-E5b4a", PostS6ApprovedDelta.CORE_EXCEPTIONS.none { it.unitId == "S7-E5b4a" })
        assertEquals(emptyList<String>(), errors(json94c))
    }

    @Test fun E61_theE5b4aUnitRefusesAnotherFromAnUnreviewedOneAndAForbiddenAddition() {
        val changed = e5b4a.getValue("changed").jsonObject
        val (control, controlLedger) = PostS6ApprovedDelta.parse(unitsWithE5b4a(e5b4a).toString().toByteArray(), inventory, s64b, null)
        assertEquals("premise: the unaltered E5b4a unit validates", emptyList<String>(), control)
        assertTrue("premise: and folds a ledger", controlLedger != null)
        val storeTo = changed.getValue(rateRowStore).jsonObject.str("to")
        val broken = e5b4a.with("changed", JsonObject(changed + (rateRowStore to changedEntry(someHash, storeTo))))
        assertEquals("another from on the rate row store: the broken link and the unreviewed history",
            listOf("from $rateRowStore", "krx-before-unreviewed $rateRowStore"),
            PostS6ApprovedDelta.parse(unitsWithE5b4a(broken).toString().toByteArray(), inventory, s64b, null).first)
        val existing = e5b4a.with("added", JsonObject(e5b4a.getValue("added").jsonObject + (rateRowStore to JsonPrimitive(someHash))))
        assertTrue("the changed store cannot also be added",
            PostS6ApprovedDelta.parse(unitsWithE5b4a(existing).toString().toByteArray(), inventory, s64b, null).first.any { it.startsWith("overlap") })
        val forbiddenAdd = base + "data/local/TopicLastKnownS7E5b4aProbe.kt"
        val withForbidden = e5b4a.with("added", JsonObject(e5b4a.getValue("added").jsonObject + (forbiddenAdd to JsonPrimitive(someHash))))
        assertTrue("an addition under a forbidden prefix of the same folder",
            PostS6ApprovedDelta.parse(unitsWithE5b4a(withForbidden).toString().toByteArray(), inventory, s64b, null).first.contains("forbidden $forbiddenAdd"))
    }

    // ---- S7-E5b4b: the memory, its wiring and the legacy migration (s7e5b4_api_agreed.r1.md §2.2–§2.6), six KRX-free changes and two additions ----

    private val e5b4b get() = unit(14)
    /** The S7-E5b4a commit. A placeholder in the reference tree; the land rebinds it to the real commit. */
    private val e5b4bParent = "426e4079876b7a0e7805baabea8da6c43fcc791b"
    private val cacheService = base + "data/local/CacheService.kt"
    private val e5b4bChanged = setOf(application, bankOwner, cacheService, alertSheet, base + "ui/alert/BankAlertEditor.kt", bankSection)
    private val e5b4bAdded = setOf(base + "data/local/LastSelectedBankMemory.kt", base + "data/local/LastBankSelectionMigration.kt")
    private fun unitsWithE5b4b(changedE5b4b: JsonObject) =
        withUnits(unit(0), unit(1), unit(2), unit(3), unit(4), unit(5), unit(6), unit(7), unit(8), unit(9), unit(10), unit(11), unit(12), unit(13), changedE5b4b)

    @Test fun E62_theE5b4bUnitIsExact_andContinuesEveryChain() {
        assertEquals("premise: the fifteenth unit is S7-E5b4b", "S7-E5b4b", e5b4b.str("id"))
        assertEquals("its parent is the S7-E5b4a commit and its record the agreed E5b4 API",
            listOf(e5b4bParent, e5b4aApproval), listOf(e5b4b.str("source_parent"), e5b4b.str("approval_record_sha256")))
        val changed = e5b4b.getValue("changed").jsonObject
        assertEquals("the application, the owner, the cache, the sheet, the editor model and the holder change", e5b4bChanged, changed.keys)
        assertEquals("and the memory and the migration are added", e5b4bAdded, e5b4b.getValue("added").jsonObject.keys)
        val earlier = (0..13).map { unit(it) }
        for (path in e5b4bChanged) {
            val previous = earlier.lastOrNull { path in it.getValue("changed").jsonObject.keys || path in it.getValue("added").jsonObject.keys }
            val expected = when {
                previous == null -> productBase.getValue(path)
                path in previous.getValue("changed").jsonObject.keys -> previous.getValue("changed").jsonObject.getValue(path).jsonObject.str("to")
                else -> previous.getValue("added").jsonObject.getValue(path).jsonPrimitive.content
            }
            assertEquals("$path continues its chain", expected, changed.getValue(path).jsonObject.str("from"))
            assertTrue("$path: the bytes before S7-E5b4b are reviewed KRX-free", changed.getValue(path).jsonObject.str("from") in PostS6ApprovedDelta.NO_KRX_REVIEWED)
            assertFalse("$path is no forbidden S6 surface", path in PostS6ApprovedDelta.FORBIDDEN_PATHS ||
                PostS6ApprovedDelta.FORBIDDEN_PREFIXES.any { path.startsWith(it) })
        }
        for (path in e5b4bAdded) {
            assertFalse("$path is new to the product", path in productBase)
            assertTrue("$path enters the ledger here", earlier.none { path in it.getValue("changed").jsonObject.keys || path in it.getValue("added").jsonObject.keys })
            assertFalse("$path is no forbidden S6 surface", path in PostS6ApprovedDelta.FORBIDDEN_PATHS ||
                PostS6ApprovedDelta.FORBIDDEN_PREFIXES.any { path.startsWith(it) })
        }
        assertTrue("cacheService enters the ledger here", earlier.none { cacheService in it.getValue("changed").jsonObject.keys })
        assertTrue("no core exception belongs to S7-E5b4b", PostS6ApprovedDelta.CORE_EXCEPTIONS.none { it.unitId == "S7-E5b4b" })
        assertEquals(emptyList<String>(), errors(json94c))
    }

    @Test fun E63_theE5b4bUnitRefusesAnotherFromAnUnreviewedOneAndAForbiddenAddition() {
        val changed = e5b4b.getValue("changed").jsonObject
        val (control, controlLedger) = PostS6ApprovedDelta.parse(unitsWithE5b4b(e5b4b).toString().toByteArray(), inventory, s64b, null)
        assertEquals("premise: the unaltered E5b4b unit validates", emptyList<String>(), control)
        assertTrue("premise: and folds a ledger", controlLedger != null)
        for (path in e5b4bChanged) {
            val to = changed.getValue(path).jsonObject.str("to")
            val broken = e5b4b.with("changed", JsonObject(changed + (path to changedEntry(someHash, to))))
            assertEquals("another from on $path: the broken link and the unreviewed history",
                listOf("from $path", "krx-before-unreviewed $path"),
                PostS6ApprovedDelta.parse(unitsWithE5b4b(broken).toString().toByteArray(), inventory, s64b, null).first)
        }
        val forbiddenAdd = base + "data/local/GraphSelectionS7E5b4bProbe.kt"
        val withForbidden = e5b4b.with("added", JsonObject(e5b4b.getValue("added").jsonObject + (forbiddenAdd to JsonPrimitive(someHash))))
        assertTrue("an addition under a forbidden prefix of the same folder",
            PostS6ApprovedDelta.parse(unitsWithE5b4b(withForbidden).toString().toByteArray(), inventory, s64b, null).first.contains("forbidden $forbiddenAdd"))
    }

    // ---- S7-E5d: the bank family's free alert preview (s7e5d_api_agreed.r1.md), three KRX-free changes and five additions ----

    private val e5d get() = unit(15)
    /** The S7-E5b4b commit. A placeholder in the reference tree; the land rebinds it to the real commit. */
    private val e5dParent = "069e29ff9bd3b27432105f28aeb5b8ad70f4dea6"
    private val e5dApproval = "d798497cda9f1d32850991a1dfa4b74bb14b2a1e8e7c36eb6d925b74f14c2439"
    /** The two free files enter the ledger here; the sheet continues its chain from S7-E5b4b. */
    private val e5dNew = setOf(base + "ui/free/FreeSnapshotScreen.kt", base + "ui/free/FreeSnapshotUiState.kt")
    private val e5dChanged = e5dNew + alertSheet
    private val e5dAdded = setOf(base + "ui/free/FreeAlertPreviewSession.kt", base + "ui/free/FreeBankAlertPreviewSheet.kt",
        base + "ui/free/FreeBankAlertPreviewSection.kt", base + "ui/components/SubscribeCTA.kt", base + "ui/alert/BankAlertEditorFields.kt",
        "src/e5dHooksDefault/java/com/jay/fxi/ui/free/PreviewHostHooksDefault.kt")
    private fun unitsWithE5d(changedE5d: JsonObject) = withUnits(*((0..14).map { unit(it) } + changedE5d).toTypedArray())

    @Test fun E64_theE5dUnitIsExact_andContinuesEveryChain() {
        assertEquals("premise: the sixteenth unit is S7-E5d", "S7-E5d", e5d.str("id"))
        assertEquals("its parent is the S7-E5b4b commit and its record the agreed E5d API",
            listOf(e5dParent, e5dApproval), listOf(e5d.str("source_parent"), e5d.str("approval_record_sha256")))
        val changed = e5d.getValue("changed").jsonObject
        assertEquals("the free screen, its state and the premium sheet change", e5dChanged, changed.keys)
        assertEquals("and the preview's five files and the hooks' no-op accessor are added", e5dAdded, e5d.getValue("added").jsonObject.keys)
        val earlier = (0..14).map { unit(it) }
        for (path in e5dChanged) {
            val previous = earlier.lastOrNull { path in it.getValue("changed").jsonObject.keys || path in it.getValue("added").jsonObject.keys }
            val expected = when {
                previous == null -> productBase.getValue(path)
                path in previous.getValue("changed").jsonObject.keys -> previous.getValue("changed").jsonObject.getValue(path).jsonObject.str("to")
                else -> previous.getValue("added").jsonObject.getValue(path).jsonPrimitive.content
            }
            assertEquals("$path continues its chain", expected, changed.getValue(path).jsonObject.str("from"))
            assertTrue("$path: the bytes before S7-E5d are reviewed KRX-free", changed.getValue(path).jsonObject.str("from") in PostS6ApprovedDelta.NO_KRX_REVIEWED)
            assertFalse("$path is no forbidden S6 surface", path in PostS6ApprovedDelta.FORBIDDEN_PATHS ||
                PostS6ApprovedDelta.FORBIDDEN_PREFIXES.any { path.startsWith(it) })
        }
        for (path in e5dNew) assertTrue("$path enters the ledger here", earlier.none { path in it.getValue("changed").jsonObject.keys })
        for (path in e5dAdded) {
            assertFalse("$path is new to the product", path in productBase)
            assertTrue("$path enters the ledger here", earlier.none { path in it.getValue("changed").jsonObject.keys || path in it.getValue("added").jsonObject.keys })
            assertFalse("$path is no forbidden S6 surface", path in PostS6ApprovedDelta.FORBIDDEN_PATHS ||
                PostS6ApprovedDelta.FORBIDDEN_PREFIXES.any { path.startsWith(it) })
        }
        assertTrue("no core exception belongs to S7-E5d", PostS6ApprovedDelta.CORE_EXCEPTIONS.none { it.unitId == "S7-E5d" })
        assertEquals(emptyList<String>(), errors(json94c))
    }

    @Test fun E65_theE5dUnitRefusesAnotherFromAnUnreviewedOneAndAForbiddenAddition() {
        val changed = e5d.getValue("changed").jsonObject
        val (control, controlLedger) = PostS6ApprovedDelta.parse(unitsWithE5d(e5d).toString().toByteArray(), inventory, s64b, null)
        assertEquals("premise: the unaltered E5d unit validates", emptyList<String>(), control)
        assertTrue("premise: and folds a ledger", controlLedger != null)
        for (path in e5dChanged) {
            val to = changed.getValue(path).jsonObject.str("to")
            val broken = e5d.with("changed", JsonObject(changed + (path to changedEntry(someHash, to))))
            assertEquals("another from on $path: the broken link and the unreviewed history",
                listOf("from $path", "krx-before-unreviewed $path"),
                PostS6ApprovedDelta.parse(unitsWithE5d(broken).toString().toByteArray(), inventory, s64b, null).first)
        }
        val forbiddenAdd = base + "data/local/GraphSelectionS7E5dProbe.kt"
        val withForbidden = e5d.with("added", JsonObject(e5d.getValue("added").jsonObject + (forbiddenAdd to JsonPrimitive(someHash))))
        assertTrue("an addition under a forbidden prefix of the same folder",
            PostS6ApprovedDelta.parse(unitsWithE5d(withForbidden).toString().toByteArray(), inventory, s64b, null).first.contains("forbidden $forbiddenAdd"))
    }

    // ---- S8-2: the source family's five wire calls (s8_2_contract.agreed.r1.md), two KRX-free changes and no addition ----

    private val s82 get() = unit(16)
    /** The S7-U3a2 commit this unit branches from. */
    private val s82Parent = "dc0a7db1d21807e659bfa5a298d4025f9ed5bc69"
    /** The S7·S8 decision record whose decision 4 delegates the exchange × usdt-krw general paths to an exact-state review. */
    private val s82Approval = "fa7f5916ee94f501b905a4f7ff2bbb5a767c3888e202e37a429669f6e82739e2"
    private val s82Changed = setOf(api, repo)
    private fun unitsWithS82(changedS82: JsonObject) = withUnits(*((0..15).map { unit(it) } + changedS82).toTypedArray())

    @Test fun E66_theS82UnitIsExact_andContinuesBothChains() {
        assertEquals("premise: the seventeenth unit is S8-2", "S8-2", s82.str("id"))
        assertEquals("its parent is the S7-U3a2 commit and its record the agreed S7·S8 decisions",
            listOf(s82Parent, s82Approval), listOf(s82.str("source_parent"), s82.str("approval_record_sha256")))
        val changed = s82.getValue("changed").jsonObject
        assertEquals("the authenticated api service and the alert repository change", s82Changed, changed.keys)
        assertEquals("and nothing is added", emptySet<String>(), s82.getValue("added").jsonObject.keys)
        val earlier = (0..15).map { unit(it) }
        for (path in s82Changed) {
            val previous = earlier.lastOrNull { path in it.getValue("changed").jsonObject.keys || path in it.getValue("added").jsonObject.keys }
            assertTrue("premise: an earlier unit changed $path", previous != null && path in previous.getValue("changed").jsonObject.keys)
            assertEquals("$path continues its chain", checkNotNull(previous).getValue("changed").jsonObject.getValue(path).jsonObject.str("to"),
                changed.getValue(path).jsonObject.str("from"))
            assertTrue("$path: the bytes before S8-2 are reviewed KRX-free", changed.getValue(path).jsonObject.str("from") in PostS6ApprovedDelta.NO_KRX_REVIEWED)
            assertFalse("$path is no forbidden S6 surface", path in PostS6ApprovedDelta.FORBIDDEN_PATHS ||
                PostS6ApprovedDelta.FORBIDDEN_PREFIXES.any { path.startsWith(it) })
        }
        assertTrue("no core exception belongs to S8-2", PostS6ApprovedDelta.CORE_EXCEPTIONS.none { it.unitId == "S8-2" })
        assertEquals(emptyList<String>(), errors(json94c))
    }

    @Test fun E67_theS82UnitRefusesAnotherFromAnUnreviewedOneAndAForbiddenAddition() {
        val changed = s82.getValue("changed").jsonObject
        val (control, controlLedger) = PostS6ApprovedDelta.parse(unitsWithS82(s82).toString().toByteArray(), inventory, s64b, null)
        assertEquals("premise: the unaltered S8-2 unit validates", emptyList<String>(), control)
        assertTrue("premise: and folds a ledger", controlLedger != null)
        for (path in s82Changed) {
            val to = changed.getValue(path).jsonObject.str("to")
            val broken = s82.with("changed", JsonObject(changed + (path to changedEntry(someHash, to))))
            assertEquals("another from on $path: the broken link and the unreviewed history",
                listOf("from $path", "krx-before-unreviewed $path"),
                PostS6ApprovedDelta.parse(unitsWithS82(broken).toString().toByteArray(), inventory, s64b, null).first)
        }
        val forbiddenAdd = base + "data/remote/TopicS82Probe.kt"
        val withForbidden = s82.with("added", JsonObject(s82.getValue("added").jsonObject + (forbiddenAdd to JsonPrimitive(someHash))))
        assertTrue("an addition under a forbidden prefix of the same folder",
            PostS6ApprovedDelta.parse(unitsWithS82(withForbidden).toString().toByteArray(), inventory, s64b, null).first.contains("forbidden $forbiddenAdd"))
    }

    // ---- S8-3: the source settings owner and its row policy (s8_3_contract agreed), one KRX-free change and two additions ----

    private val s83 get() = unit(17)
    /** The S8-2 commit this unit branches from. */
    private val s83Parent = "a142ca2264fbf4c9987ceae9389ba62a7b94f2b6"
    private val s83Changed = setOf(registry)
    private val s83Added = setOf(base + "data/alerts/SourceAlertSettingsOwner.kt", base + "data/alerts/SourceAlertRowPolicy.kt")
    private fun unitsWithS83(changedS83: JsonObject) = withUnits(*((0..16).map { unit(it) } + changedS83).toTypedArray())

    @Test fun E68_theS83UnitIsExact_andContinuesTheRegistryChain() {
        assertEquals("premise: the eighteenth unit is S8-3", "S8-3", s83.str("id"))
        assertEquals("its parent is the S8-2 commit and its record the agreed S7·S8 decisions",
            listOf(s83Parent, s82Approval), listOf(s83.str("source_parent"), s83.str("approval_record_sha256")))
        val changed = s83.getValue("changed").jsonObject
        assertEquals("the registry changes", s83Changed, changed.keys)
        assertEquals("and the source owner and its row policy are added", s83Added, s83.getValue("added").jsonObject.keys)
        val earlier = (0..16).map { unit(it) }
        for (path in s83Changed) {
            val previous = earlier.lastOrNull { path in it.getValue("changed").jsonObject.keys || path in it.getValue("added").jsonObject.keys }
            assertTrue("premise: an earlier unit changed $path", previous != null && path in previous.getValue("changed").jsonObject.keys)
            assertEquals("$path continues its chain", checkNotNull(previous).getValue("changed").jsonObject.getValue(path).jsonObject.str("to"),
                changed.getValue(path).jsonObject.str("from"))
            assertTrue("$path: the bytes before S8-3 are reviewed KRX-free", changed.getValue(path).jsonObject.str("from") in PostS6ApprovedDelta.NO_KRX_REVIEWED)
            assertFalse("$path is no forbidden S6 surface", path in PostS6ApprovedDelta.FORBIDDEN_PATHS ||
                PostS6ApprovedDelta.FORBIDDEN_PREFIXES.any { path.startsWith(it) })
        }
        for (path in s83Added) {
            assertFalse("$path is new to the product", path in productBase)
            assertTrue("$path enters the ledger here", earlier.none { path in it.getValue("changed").jsonObject.keys || path in it.getValue("added").jsonObject.keys })
            assertFalse("$path is no forbidden S6 surface", path in PostS6ApprovedDelta.FORBIDDEN_PATHS ||
                PostS6ApprovedDelta.FORBIDDEN_PREFIXES.any { path.startsWith(it) })
        }
        assertTrue("no core exception belongs to S8-3", PostS6ApprovedDelta.CORE_EXCEPTIONS.none { it.unitId == "S8-3" })
        assertEquals(emptyList<String>(), errors(json94c))
    }

    @Test fun E69_theS83UnitRefusesAnotherFromAnUnreviewedOneAndAForbiddenAddition() {
        val changed = s83.getValue("changed").jsonObject
        val (control, controlLedger) = PostS6ApprovedDelta.parse(unitsWithS83(s83).toString().toByteArray(), inventory, s64b, null)
        assertEquals("premise: the unaltered S8-3 unit validates", emptyList<String>(), control)
        assertTrue("premise: and folds a ledger", controlLedger != null)
        for (path in s83Changed) {
            val to = changed.getValue(path).jsonObject.str("to")
            val broken = s83.with("changed", JsonObject(changed + (path to changedEntry(someHash, to))))
            assertEquals("another from on $path: the broken link and the unreviewed history",
                listOf("from $path", "krx-before-unreviewed $path"),
                PostS6ApprovedDelta.parse(unitsWithS83(broken).toString().toByteArray(), inventory, s64b, null).first)
        }
        val forbiddenAdd = base + "data/entitlements/S83Probe.kt"
        val withForbidden = s83.with("added", JsonObject(s83.getValue("added").jsonObject + (forbiddenAdd to JsonPrimitive(someHash))))
        assertTrue("an addition under a forbidden prefix",
            PostS6ApprovedDelta.parse(unitsWithS83(withForbidden).toString().toByteArray(), inventory, s64b, null).first.contains("forbidden $forbiddenAdd"))
    }

    // ---- S8-4a: the tether tab's read section (s8_4a_contract agreed), two KRX-free changes and one addition ------------------

    private val s84a get() = unit(18)
    /** The S8-3 commit this unit branches from. */
    private val s84aParent = "b8b191e548dc4429cfe0f6c57dfd3679bdc20f04"
    private val s84aChanged = setOf(registry, route)
    private val s84aAdded = setOf(base + "ui/alert/SourceAlertSection.kt")
    private fun unitsWithS84a(changedS84a: JsonObject) = withUnits(*((0..17).map { unit(it) } + changedS84a).toTypedArray())

    @Test fun E70_theS84aUnitIsExact_andContinuesTheRegistryAndRouteChains() {
        assertEquals("premise: the nineteenth unit is S8-4a", "S8-4a", s84a.str("id"))
        assertEquals("its parent is the S8-3 commit and its record the agreed S7·S8 decisions",
            listOf(s84aParent, s82Approval), listOf(s84a.str("source_parent"), s84a.str("approval_record_sha256")))
        val changed = s84a.getValue("changed").jsonObject
        assertEquals("the registry and the route change", s84aChanged, changed.keys)
        assertEquals("and the tether section is added", s84aAdded, s84a.getValue("added").jsonObject.keys)
        val earlier = (0..17).map { unit(it) }
        for (path in s84aChanged) {
            val previous = earlier.lastOrNull { path in it.getValue("changed").jsonObject.keys || path in it.getValue("added").jsonObject.keys }
            assertTrue("premise: an earlier unit changed $path", previous != null && path in previous.getValue("changed").jsonObject.keys)
            assertEquals("$path continues its chain", checkNotNull(previous).getValue("changed").jsonObject.getValue(path).jsonObject.str("to"),
                changed.getValue(path).jsonObject.str("from"))
            assertTrue("$path: the bytes before S8-4a are reviewed KRX-free", changed.getValue(path).jsonObject.str("from") in PostS6ApprovedDelta.NO_KRX_REVIEWED)
            assertFalse("$path is no forbidden S6 surface", path in PostS6ApprovedDelta.FORBIDDEN_PATHS ||
                PostS6ApprovedDelta.FORBIDDEN_PREFIXES.any { path.startsWith(it) })
        }
        for (path in s84aAdded) {
            assertFalse("$path is new to the product", path in productBase)
            assertTrue("$path enters the ledger here", earlier.none { path in it.getValue("changed").jsonObject.keys || path in it.getValue("added").jsonObject.keys })
            assertFalse("$path is no forbidden S6 surface", path in PostS6ApprovedDelta.FORBIDDEN_PATHS ||
                PostS6ApprovedDelta.FORBIDDEN_PREFIXES.any { path.startsWith(it) })
        }
        assertTrue("no core exception belongs to S8-4a", PostS6ApprovedDelta.CORE_EXCEPTIONS.none { it.unitId == "S8-4a" })
        assertEquals(emptyList<String>(), errors(json94c))
    }

    @Test fun E71_theS84aUnitRefusesAnotherFromAnUnreviewedOneAndAForbiddenAddition() {
        val changed = s84a.getValue("changed").jsonObject
        val (control, controlLedger) = PostS6ApprovedDelta.parse(unitsWithS84a(s84a).toString().toByteArray(), inventory, s64b, null)
        assertEquals("premise: the unaltered S8-4a unit validates", emptyList<String>(), control)
        assertTrue("premise: and folds a ledger", controlLedger != null)
        for (path in s84aChanged) {
            val to = changed.getValue(path).jsonObject.str("to")
            val broken = s84a.with("changed", JsonObject(changed + (path to changedEntry(someHash, to))))
            assertEquals("another from on $path: the broken link and the unreviewed history",
                listOf("from $path", "krx-before-unreviewed $path"),
                PostS6ApprovedDelta.parse(unitsWithS84a(broken).toString().toByteArray(), inventory, s64b, null).first)
        }
        val forbiddenAdd = base + "data/entitlements/S84aProbe.kt"
        val withForbidden = s84a.with("added", JsonObject(s84a.getValue("added").jsonObject + (forbiddenAdd to JsonPrimitive(someHash))))
        assertTrue("an addition under a forbidden prefix",
            PostS6ApprovedDelta.parse(unitsWithS84a(withForbidden).toString().toByteArray(), inventory, s64b, null).first.contains("forbidden $forbiddenAdd"))
    }

    // ---- S8-4b: the tether tab's history session (s8_4b_contract agreed), one KRX-free change and three additions ----------

    private val s84b get() = unit(19)
    /** The S8-4a commit this unit branches from. */
    private val s84bParent = "d87bbd551047432d97f323a2a0b1a832b8789b0b"
    private val s84bChanged = setOf(route)
    private val s84bAdded = setOf("SourceHistoryEntry.kt", "SourceHistoryStateHolder.kt", "SourceHistorySheet.kt").map { base + "ui/alert/$it" }.toSet()
    private fun unitsWithS84b(changedS84b: JsonObject) = withUnits(*((0..18).map { unit(it) } + changedS84b).toTypedArray())

    @Test fun E72_theS84bUnitIsExact_andContinuesTheRouteChain() {
        assertEquals("premise: the twentieth unit is S8-4b", "S8-4b", s84b.str("id"))
        assertEquals("its parent is the S8-4a commit and its record the agreed S7·S8 decisions",
            listOf(s84bParent, s82Approval), listOf(s84b.str("source_parent"), s84b.str("approval_record_sha256")))
        val changed = s84b.getValue("changed").jsonObject
        assertEquals("the route changes", s84bChanged, changed.keys)
        assertEquals("and the history's three files are added", s84bAdded, s84b.getValue("added").jsonObject.keys)
        val earlier = (0..18).map { unit(it) }
        for (path in s84bChanged) {
            val previous = earlier.lastOrNull { path in it.getValue("changed").jsonObject.keys || path in it.getValue("added").jsonObject.keys }
            assertTrue("premise: an earlier unit changed $path", previous != null && path in previous.getValue("changed").jsonObject.keys)
            assertEquals("$path continues its chain from S8-4a", checkNotNull(previous).getValue("changed").jsonObject.getValue(path).jsonObject.str("to"),
                changed.getValue(path).jsonObject.str("from"))
            assertEquals("the previous change is S8-4a's", "S8-4a", previous.str("id"))
            assertTrue("$path: the bytes before S8-4b are reviewed KRX-free", changed.getValue(path).jsonObject.str("from") in PostS6ApprovedDelta.NO_KRX_REVIEWED)
            assertFalse("$path is no forbidden S6 surface", path in PostS6ApprovedDelta.FORBIDDEN_PATHS ||
                PostS6ApprovedDelta.FORBIDDEN_PREFIXES.any { path.startsWith(it) })
        }
        for (path in s84bAdded) {
            assertFalse("$path is new to the product", path in productBase)
            assertTrue("$path enters the ledger here", earlier.none { path in it.getValue("changed").jsonObject.keys || path in it.getValue("added").jsonObject.keys })
            assertFalse("$path is no forbidden S6 surface", path in PostS6ApprovedDelta.FORBIDDEN_PATHS ||
                PostS6ApprovedDelta.FORBIDDEN_PREFIXES.any { path.startsWith(it) })
        }
        assertTrue("no core exception belongs to S8-4b", PostS6ApprovedDelta.CORE_EXCEPTIONS.none { it.unitId == "S8-4b" })
        assertEquals(emptyList<String>(), errors(json94c))
    }

    @Test fun E73_theS84bUnitRefusesABrokenFromAForbiddenAdditionAndAnAlteredAddition() {
        val changed = s84b.getValue("changed").jsonObject
        val (control, controlLedger) = PostS6ApprovedDelta.parse(unitsWithS84b(s84b).toString().toByteArray(), inventory, s64b, null)
        assertEquals("premise: the unaltered S8-4b unit validates", emptyList<String>(), control)
        assertTrue("premise: and folds a ledger", controlLedger != null)
        for (path in s84bChanged) {
            val to = changed.getValue(path).jsonObject.str("to")
            val broken = s84b.with("changed", JsonObject(changed + (path to changedEntry(someHash, to))))
            assertEquals("another from on $path: the broken link and the unreviewed history",
                listOf("from $path", "krx-before-unreviewed $path"),
                PostS6ApprovedDelta.parse(unitsWithS84b(broken).toString().toByteArray(), inventory, s64b, null).first)
        }
        val forbiddenAdd = base + "data/entitlements/S84bProbe.kt"
        val withForbidden = s84b.with("added", JsonObject(s84b.getValue("added").jsonObject + (forbiddenAdd to JsonPrimitive(someHash))))
        assertTrue("an addition under a forbidden prefix",
            PostS6ApprovedDelta.parse(unitsWithS84b(withForbidden).toString().toByteArray(), inventory, s64b, null).first.contains("forbidden $forbiddenAdd"))
        val ledger = ledger94c
        val actual = sources94c
        for (path in s84bAdded) {
            assertEquals("$path at other bytes is refused", listOf("actual-hash $path"),
                PostS6ApprovedDelta.actualErrors(ledger, actual + (path to actual.getValue(path) + byteArrayOf(10))))
            assertEquals("$path missing is refused", listOf("missing $path"), PostS6ApprovedDelta.actualErrors(ledger, actual - path))
        }
    }

    // ---- S8-5a: the exchange family's four writes (s8_5a_contract agreed), S8-3's two additions changed again, no addition ----

    private val s85a get() = unit(20)
    /** The S8-4b commit this unit branches from. */
    private val s85aParent = "34763f87aea977bc6e9fc2fa3bdf59c4f7785049"
    private val s85aChanged = setOf("SourceAlertSettingsOwner.kt", "SourceAlertRowPolicy.kt").map { base + "data/alerts/$it" }.toSet()
    private fun unitsWithS85a(changedS85a: JsonObject) = withUnits(*((0..19).map { unit(it) } + changedS85a).toTypedArray())

    @Test fun E74_theS85aUnitIsExact_andContinuesTheS83AdditionsChains() {
        assertEquals("premise: the twenty-first unit is S8-5a", "S8-5a", s85a.str("id"))
        assertEquals("its parent is the S8-4b commit and its record the agreed S7·S8 decisions",
            listOf(s85aParent, s82Approval), listOf(s85a.str("source_parent"), s85a.str("approval_record_sha256")))
        val changed = s85a.getValue("changed").jsonObject
        assertEquals("the source owner and its row policy change", s85aChanged, changed.keys)
        assertEquals("and nothing is added", emptySet<String>(), s85a.getValue("added").jsonObject.keys)
        val earlier = (0..19).map { unit(it) }
        for (path in s85aChanged) {
            val previous = earlier.lastOrNull { path in it.getValue("changed").jsonObject.keys || path in it.getValue("added").jsonObject.keys }
            assertTrue("premise: S8-3 added $path", previous != null && previous.str("id") == "S8-3" && path in previous.getValue("added").jsonObject.keys)
            assertEquals("$path continues from S8-3's addition", checkNotNull(previous).getValue("added").jsonObject.getValue(path).jsonPrimitive.content,
                changed.getValue(path).jsonObject.str("from"))
            assertTrue("$path: the bytes before S8-5a are reviewed KRX-free", changed.getValue(path).jsonObject.str("from") in PostS6ApprovedDelta.NO_KRX_REVIEWED)
            assertFalse("$path is no forbidden S6 surface", path in PostS6ApprovedDelta.FORBIDDEN_PATHS ||
                PostS6ApprovedDelta.FORBIDDEN_PREFIXES.any { path.startsWith(it) })
        }
        assertTrue("no core exception belongs to S8-5a", PostS6ApprovedDelta.CORE_EXCEPTIONS.none { it.unitId == "S8-5a" })
        assertEquals(emptyList<String>(), errors(json94c))
    }

    @Test fun E75_theS85aUnitRefusesABrokenFromAForbiddenAdditionAndAlteredBytes() {
        val changed = s85a.getValue("changed").jsonObject
        val (control, controlLedger) = PostS6ApprovedDelta.parse(unitsWithS85a(s85a).toString().toByteArray(), inventory, s64b, null)
        assertEquals("premise: the unaltered S8-5a unit validates", emptyList<String>(), control)
        assertTrue("premise: and folds a ledger", controlLedger != null)
        for (path in s85aChanged) {
            val to = changed.getValue(path).jsonObject.str("to")
            val broken = s85a.with("changed", JsonObject(changed + (path to changedEntry(someHash, to))))
            assertEquals("another from on $path: the broken link and the unreviewed history",
                listOf("from $path", "krx-before-unreviewed $path"),
                PostS6ApprovedDelta.parse(unitsWithS85a(broken).toString().toByteArray(), inventory, s64b, null).first)
        }
        val forbiddenAdd = base + "data/entitlements/S85aProbe.kt"
        val withForbidden = s85a.with("added", JsonObject(s85a.getValue("added").jsonObject + (forbiddenAdd to JsonPrimitive(someHash))))
        assertTrue("an addition under a forbidden prefix",
            PostS6ApprovedDelta.parse(unitsWithS85a(withForbidden).toString().toByteArray(), inventory, s64b, null).first.contains("forbidden $forbiddenAdd"))
        val ledger = ledger94c
        val actual = sources94c
        for (path in s85aChanged) {
            assertEquals("$path at other bytes is refused", listOf("actual-hash $path"),
                PostS6ApprovedDelta.actualErrors(ledger, actual + (path to actual.getValue(path) + byteArrayOf(10))))
            assertEquals("$path missing is refused", listOf("missing $path"), PostS6ApprovedDelta.actualErrors(ledger, actual - path))
        }
    }

    // ---- S8-5b: the tether alert editor and row controls (s8_5b_contract agreed), four earlier files changed again, three added ----

    private val s85b get() = unit(21)
    /** The S8-5a commit this unit branches from. */
    private val s85bParent = "889dde0babdc6ad2c749d78a2d5e9cb3226a87b3"
    /** Each changed path and the unit that last wrote it before S8-5b. */
    private val s85bChanged = mapOf(
        base + "ui/alert/SourceAlertSection.kt" to "S8-4a",
        base + "ui/premium/view/PremiumTopicRoute.kt" to "S8-4b",
        base + "ui/premium/view/PremiumTopicScreen.kt" to "S7-c",
        base + "ui/premium/PremiumTopicPresenter.kt" to "S7-E5b3b")
    private val s85bAdded = setOf(base + "ui/alert/SourceAlertEditor.kt", base + "ui/alert/SourceAlertEditorSheet.kt",
        base + "data/local/LastSelectedSourceMemory.kt")
    private fun unitsWithS85b(changedS85b: JsonObject) = withUnits(*((0..20).map { unit(it) } + changedS85b).toTypedArray())

    @Test fun E76_theS85bUnitIsExact_andContinuesEachChainFromItsLastWriter() {
        assertEquals("premise: the twenty-second unit is S8-5b", "S8-5b", s85b.str("id"))
        assertEquals("its parent is the S8-5a commit and its record the agreed S7·S8 decisions",
            listOf(s85bParent, s82Approval), listOf(s85b.str("source_parent"), s85b.str("approval_record_sha256")))
        val changed = s85b.getValue("changed").jsonObject
        assertEquals("the section, the route, the screen and the presenter change", s85bChanged.keys, changed.keys)
        assertEquals("and the editor, its sheet and the source memory are added", s85bAdded, s85b.getValue("added").jsonObject.keys)
        val earlier = (0..20).map { unit(it) }
        for ((path, writer) in s85bChanged) {
            val previous = earlier.lastOrNull { path in it.getValue("changed").jsonObject.keys || path in it.getValue("added").jsonObject.keys }
            assertEquals("premise: $writer last wrote $path", writer, previous?.str("id"))
            val previousTo = if (path in checkNotNull(previous).getValue("changed").jsonObject.keys)
                previous.getValue("changed").jsonObject.getValue(path).jsonObject.str("to")
            else previous.getValue("added").jsonObject.getValue(path).jsonPrimitive.content
            assertEquals("$path continues from $writer", previousTo, changed.getValue(path).jsonObject.str("from"))
            assertTrue("$path: the bytes before S8-5b are reviewed KRX-free", changed.getValue(path).jsonObject.str("from") in PostS6ApprovedDelta.NO_KRX_REVIEWED)
            assertFalse("$path is no forbidden S6 surface", path in PostS6ApprovedDelta.FORBIDDEN_PATHS ||
                PostS6ApprovedDelta.FORBIDDEN_PREFIXES.any { path.startsWith(it) })
        }
        for (path in s85bAdded) {
            assertFalse("$path is new to the product", path in productBase)
            assertTrue("$path enters the ledger here", earlier.none { path in it.getValue("changed").jsonObject.keys || path in it.getValue("added").jsonObject.keys })
            assertFalse("$path is no forbidden S6 surface", path in PostS6ApprovedDelta.FORBIDDEN_PATHS ||
                PostS6ApprovedDelta.FORBIDDEN_PREFIXES.any { path.startsWith(it) })
        }
        assertTrue("no core exception belongs to S8-5b", PostS6ApprovedDelta.CORE_EXCEPTIONS.none { it.unitId == "S8-5b" })
        assertEquals(emptyList<String>(), errors(json94c))
    }

    @Test fun E77_theS85bUnitRefusesABrokenFromAForbiddenAdditionAndAlteredBytes() {
        val changed = s85b.getValue("changed").jsonObject
        val (control, controlLedger) = PostS6ApprovedDelta.parse(unitsWithS85b(s85b).toString().toByteArray(), inventory, s64b, null)
        assertEquals("premise: the unaltered S8-5b unit validates", emptyList<String>(), control)
        assertTrue("premise: and folds a ledger", controlLedger != null)
        for (path in s85bChanged.keys) {
            val to = changed.getValue(path).jsonObject.str("to")
            val broken = s85b.with("changed", JsonObject(changed + (path to changedEntry(someHash, to))))
            assertEquals("another from on $path: the broken link and the unreviewed history",
                listOf("from $path", "krx-before-unreviewed $path"),
                PostS6ApprovedDelta.parse(unitsWithS85b(broken).toString().toByteArray(), inventory, s64b, null).first)
        }
        val forbiddenAdd = base + "data/entitlements/S85bProbe.kt"
        val withForbidden = s85b.with("added", JsonObject(s85b.getValue("added").jsonObject + (forbiddenAdd to JsonPrimitive(someHash))))
        assertTrue("an addition under a forbidden prefix",
            PostS6ApprovedDelta.parse(unitsWithS85b(withForbidden).toString().toByteArray(), inventory, s64b, null).first.contains("forbidden $forbiddenAdd"))
        val ledger = ledger94c
        val actual = sources94c
        val presenter = base + "ui/premium/PremiumTopicPresenter.kt"
        val withoutPresenter = s85b.with("changed", JsonObject(changed - presenter))
        // Every later unit stays, so the omitted presenter is the only path the checkout no longer matches.
        val later = (22 until json94c.getValue("units").jsonArray.size).map { unit(it) }
        val (omissionErrors, omissionLedger) = PostS6ApprovedDelta.parse(
            withUnits(*((0..20).map { unit(it) } + withoutPresenter + later).toTypedArray()).toString().toByteArray(), inventory, s64b, null)
        assertEquals(listOf("from $presenter"), omissionErrors)
        assertNull(omissionLedger)
        val prefix = withUnits(*((0..20).map { unit(it) } + withoutPresenter + (22..29).map { unit(it) }).toTypedArray())
        val (prefixErrors, foldedPrefix) = PostS6ApprovedDelta.parse(prefix.toString().toByteArray(), inventory, s64b, null)
        assertEquals(emptyList<String>(), prefixErrors)
        assertEquals("the omitted presenter no longer matches the checkout", listOf("actual-hash $presenter"),
            PostS6ApprovedDelta.actualErrors(checkNotNull(foldedPrefix), s94aSources(actual)))

        val priorUnit = (0..20).map { unit(it) }.single { it.str("id") == "S7-E5b3b" }
        val priorFrom = priorUnit.getValue("changed").jsonObject.getValue(presenter).jsonObject.str("from")
        val currentEntry = changed.getValue(presenter).jsonObject
        assertTrue("the earlier presenter from was reviewed", priorFrom in PostS6ApprovedDelta.NO_KRX_REVIEWED)
        assertFalse("the earlier from differs from the required predecessor", priorFrom == currentEntry.str("from"))
        val reused = s85b.with("changed", JsonObject(changed +
            (presenter to changedEntry(priorFrom, currentEntry.str("to")))))
        assertEquals("a reviewed but stale presenter from breaks only the chain", listOf("from $presenter"),
            errors(unitsWithS85b(reused)))

        for (path in s85bChanged.keys + s85bAdded) {
            assertEquals("$path at other bytes is refused", listOf("actual-hash $path"),
                PostS6ApprovedDelta.actualErrors(ledger, actual + (path to actual.getValue(path) + byteArrayOf(10))))
            assertEquals("$path missing is refused", listOf("missing $path"), PostS6ApprovedDelta.actualErrors(ledger, actual - path))
        }
    }

    // ---- S8-5c: a bank toggle's acceptance outdates an older GET (s8_5c_scope agreed), the bank owner changed again, no addition ----

    private val s85c get() = unit(22)
    /** The S8-5b commit this unit branches from. */
    private val s85cParent = "707c3c4e3264163fea8552404aa1cc26b98915c6"
    /** R4c/S8/s8_5c_scope.agreed.record.r1.md, the Claude·Codex scope agreement under the S6 freeze decision A §4. */
    private val s85cApproval = "8932b861e56a63c32bbbcdcfc018e6ce9859b2d30e802bef9934e4a1d06b7bbc"
    private val s85cOwner = base + "data/alerts/BankAlertSettingsOwner.kt"
    private fun unitsWithS85c(changedS85c: JsonObject) = withUnits(*((0..21).map { unit(it) } + changedS85c).toTypedArray())

    @Test fun E78_theS85cUnitIsExact_andContinuesTheBankOwnerFromItsLastWriter() {
        assertEquals("premise: the twenty-third unit is S8-5c", "S8-5c", s85c.str("id"))
        assertEquals("its parent is the S8-5b commit and its record the agreed S8-5c scope",
            listOf(s85cParent, s85cApproval), listOf(s85c.str("source_parent"), s85c.str("approval_record_sha256")))
        val changed = s85c.getValue("changed").jsonObject
        assertEquals("only the bank owner changes", setOf(s85cOwner), changed.keys)
        assertEquals("and nothing is added", emptySet<String>(), s85c.getValue("added").jsonObject.keys)
        val earlier = (0..21).map { unit(it) }
        val previous = earlier.lastOrNull { s85cOwner in it.getValue("changed").jsonObject.keys || s85cOwner in it.getValue("added").jsonObject.keys }
        assertEquals("premise: S7-E5b4b last wrote the bank owner", "S7-E5b4b", previous?.str("id"))
        assertEquals("the bank owner continues from S7-E5b4b", checkNotNull(previous).getValue("changed").jsonObject.getValue(s85cOwner).jsonObject.str("to"),
            changed.getValue(s85cOwner).jsonObject.str("from"))
        assertTrue("the bytes before S8-5c are reviewed KRX-free", changed.getValue(s85cOwner).jsonObject.str("from") in PostS6ApprovedDelta.NO_KRX_REVIEWED)
        assertFalse("the bank owner is no forbidden S6 surface", s85cOwner in PostS6ApprovedDelta.FORBIDDEN_PATHS ||
            PostS6ApprovedDelta.FORBIDDEN_PREFIXES.any { s85cOwner.startsWith(it) })
        assertTrue("no core exception belongs to S8-5c", PostS6ApprovedDelta.CORE_EXCEPTIONS.none { it.unitId == "S8-5c" })
        assertEquals(emptyList<String>(), errors(json94c))
    }

    @Test fun E79_theS85cUnitRefusesABrokenOrStaleFromAForbiddenAdditionAnOmissionAndAlteredBytes() {
        val changed = s85c.getValue("changed").jsonObject
        val (control, controlLedger) = PostS6ApprovedDelta.parse(unitsWithS85c(s85c).toString().toByteArray(), inventory, s64b, null)
        assertEquals("premise: the unaltered S8-5c unit validates", emptyList<String>(), control)
        assertTrue("premise: and folds a ledger", controlLedger != null)
        val to = changed.getValue(s85cOwner).jsonObject.str("to")
        val broken = s85c.with("changed", JsonObject(changed + (s85cOwner to changedEntry(someHash, to))))
        assertEquals("another from on the bank owner: the broken link and the unreviewed history",
            listOf("from $s85cOwner", "krx-before-unreviewed $s85cOwner"),
            PostS6ApprovedDelta.parse(unitsWithS85c(broken).toString().toByteArray(), inventory, s64b, null).first)

        val priorFrom = (0..21).map { unit(it) }.single { it.str("id") == "S7-E5b4b" }
            .getValue("changed").jsonObject.getValue(s85cOwner).jsonObject.str("from")
        assertTrue("the earlier bank owner from was reviewed", priorFrom in PostS6ApprovedDelta.NO_KRX_REVIEWED)
        assertFalse("the earlier from differs from the required predecessor", priorFrom == changed.getValue(s85cOwner).jsonObject.str("from"))
        val reused = s85c.with("changed", JsonObject(changed + (s85cOwner to changedEntry(priorFrom, to))))
        assertEquals("a reviewed but stale bank owner from breaks only the chain", listOf("from $s85cOwner"), errors(unitsWithS85c(reused)))

        val forbiddenAdd = base + "data/entitlements/S85cProbe.kt"
        val withForbidden = s85c.with("added", JsonObject(s85c.getValue("added").jsonObject + (forbiddenAdd to JsonPrimitive(someHash))))
        assertTrue("an addition under a forbidden prefix",
            PostS6ApprovedDelta.parse(unitsWithS85c(withForbidden).toString().toByteArray(), inventory, s64b, null).first.contains("forbidden $forbiddenAdd"))

        val actual = sources94c
        assertEquals("a unit without its change is refused", listOf("unit-empty S8-5c"),
            errors(unitsWithS85c(s85c.with("changed", JsonObject(emptyMap())))))
        val (omissionErrors, omissionLedger) = PostS6ApprovedDelta.parse(
            withUnits(*((0..21).map { unit(it) } + (23 until json94c.getValue("units").jsonArray.size).map { unit(it) }).toTypedArray())
                .toString().toByteArray(), inventory, s64b, null)
        assertEquals("omitting the unit, later units kept, leaves a well-formed history", emptyList<String>(), omissionErrors)
        assertEquals("the omitted bank owner no longer matches the checkout", listOf("actual-hash $s85cOwner"),
            PostS6ApprovedDelta.actualErrors(checkNotNull(omissionLedger), actual))

        val ledger = ledger94c
        assertEquals("the bank owner at other bytes is refused", listOf("actual-hash $s85cOwner"),
            PostS6ApprovedDelta.actualErrors(ledger, actual + (s85cOwner to actual.getValue(s85cOwner) + byteArrayOf(10))))
        assertEquals("the bank owner missing is refused", listOf("missing $s85cOwner"), PostS6ApprovedDelta.actualErrors(ledger, actual - s85cOwner))
    }

    // ---- S8-6: the exchange source push and the KRX-switch-OFF tap (R4c/S8/user_decision_s8_6.r1.md), two protected links ----

    private val s86 get() = unit(23)
    /** The S8-5c commit this unit branches from. */
    private val s86Parent = "6d85e9ec25711eab2b839d39f2e429db019f8e81"
    /** R4c/S8/user_decision_s8_6.r1.md: the user's decision delegated to Claude·Codex, both A, binding decision 4's protected diff. */
    private val s86Approval = "2b73b32b65a5b9df5f685a7a014e61211c3af90c3f6e9ec2f0a112d483417875"
    /** Each changed path and the unit that last wrote it before S8-6. */
    private val s86Changed = mapOf(messaging to "S7-E5c", activity to "S7-E5c", registry to "S8-4a",
        base + "data/alerts/SourceAlertSettingsOwner.kt" to "S8-5a")
    private val s86Protected = setOf(messaging, activity)
    private val s86Cores get() = PostS6ApprovedDelta.CORE_EXCEPTIONS.filter { it.unitId == "S8-6" }
    private fun s86Entry(path: String) = s86.getValue("changed").jsonObject.getValue(path).jsonObject
    private fun s86With(path: String, entry: JsonObject) = s86.with("changed", JsonObject(s86.getValue("changed").jsonObject + (path to entry)))
    private fun unitsWithS86(changedS86: JsonObject) = withUnits(*((0..22).map { unit(it) } + changedS86).toTypedArray())

    @Test fun E80_theS86UnitIsExact_continuesEachChain_andItsTwoProtectedLinksAreItsOwnExceptions() {
        assertEquals("premise: the twenty-fourth unit is S8-6", "S8-6", s86.str("id"))
        assertEquals("its parent is the S8-5c commit and its record the delegated decision",
            listOf(s86Parent, s86Approval), listOf(s86.str("source_parent"), s86.str("approval_record_sha256")))
        assertEquals("the service, the activity, the registry and the source owner change", s86Changed.keys, s86.getValue("changed").jsonObject.keys)
        assertEquals("and nothing is added", emptySet<String>(), s86.getValue("added").jsonObject.keys)
        val earlier = (0..22).map { unit(it) }
        for ((path, writer) in s86Changed) {
            val previous = earlier.lastOrNull { path in it.getValue("changed").jsonObject.keys || path in it.getValue("added").jsonObject.keys }
            assertEquals("premise: $writer last wrote $path", writer, previous?.str("id"))
            assertEquals("$path continues from $writer", checkNotNull(previous).getValue("changed").jsonObject.getValue(path).jsonObject.str("to"),
                s86Entry(path).str("from"))
        }
        for (path in s86Changed.keys - s86Protected) {
            assertTrue("$path: the bytes before S8-6 are reviewed KRX-free", s86Entry(path).str("from") in PostS6ApprovedDelta.NO_KRX_REVIEWED)
            assertFalse("$path is no forbidden S6 surface", path in PostS6ApprovedDelta.FORBIDDEN_PATHS ||
                PostS6ApprovedDelta.FORBIDDEN_PREFIXES.any { path.startsWith(it) })
        }
        assertEquals("two exceptions, the service and the activity", listOf(messaging, activity), s86Cores.map { it.path })
        for (core in s86Cores) {
            val entry = s86Entry(core.path)
            assertEquals("${core.path}: the exception is this unit's exact link", listOf(s86Parent, s86Approval, entry.str("from"), entry.str("to")),
                listOf(core.sourceParent, core.approvalRecordSha256, core.from, core.to))
            assertTrue("premise: ${core.path} is a forbidden S6 surface", core.path in PostS6ApprovedDelta.FORBIDDEN_PATHS)
            assertEquals("${core.path}: the KRX lines are S7-E5c's, unchanged",
                PostS6ApprovedDelta.CORE_EXCEPTIONS.single { it.unitId == "S7-E5c" && it.path == core.path }.krxLinesSha256, core.krxLinesSha256)
            assertEquals("${core.path}: the final bytes keep the pinned KRX lines", core.krxLinesSha256,
                PostS6ApprovedDelta.krxLinesSha256(sourcesS1037.getValue(core.path).toString(Charsets.UTF_8)))
        }
        assertEquals(emptyList<String>(), errors(json94c))
    }

    // Edits use zero-based, half-open ranges of UTF-8 source lines.
    private fun ByteArray.restoreLines(edits: MutableList<String>.() -> Unit): ByteArray {
        val lines = toString(Charsets.UTF_8).split('\n').toMutableList()
        lines.edits()
        return lines.joinToString("\n").toByteArray()
    }
    private fun MutableList<String>.replaceLines(start: Int, end: Int, vararg original: String) {
        subList(start, end).clear()
        addAll(start, original.asList())
    }

    // Reconstruct the approved prefix from the checkout without requiring Git history in a shallow CI checkout.
    // Each edit restores a zero-based, half-open line range to its text in 6d85e9ec. The clean control
    // verifies every reconstructed byte against the parsed prefix before introducing the four successors.
    private fun s86ParentSources(actual: Map<String, ByteArray>): Map<String, ByteArray> {
        val before = actual.toMutableMap()
        fun restore(path: String, edits: MutableList<String>.() -> Unit) {
            before[path] = actual.getValue(path).restoreLines(edits)
        }
        restore(activity) {
            replaceLines(117, 121)
        }
        restore(registry) {
            replaceLines(197, 241)
            replaceLines(147, 163)
            replaceLines(82, 91)
            replaceLines(74, 75,
                "        listOf({ bank.get() }, { source.get() }),")
            replaceLines(69, 70)
            replaceLines(63, 65,
                "    private val foregroundHooks: List<() -> Unit> = emptyList()")
            replaceLines(44, 51)
            replaceLines(14, 19)
        }
        restore(base + "data/alerts/SourceAlertSettingsOwner.kt") {
            replaceLines(1227, 1228,
                "            val use = access.acquire()")
            replaceLines(1208, 1209)
            replaceLines(1200, 1201)
            replaceLines(1141, 1150)
            replaceLines(1124, 1125)
            replaceLines(1107, 1111)
            replaceLines(1070, 1072,
                "    private fun begin(automatic: Boolean, manual: Boolean) {",
                "        val chain = Chain(generation, automatic, manual)")
            replaceLines(401, 435)
            replaceLines(389, 390)
            replaceLines(384, 385)
            replaceLines(358, 359)
            replaceLines(340, 341,
                "        val chain = active")
            replaceLines(320, 321,
                "        val chain = active")
            replaceLines(314, 315,
                "        val success = lastSuccessAt",
                "        if (reconcileOwed == null && mutableState.value.settings != null && success != null && remaining(addDelay(success, 30_000)) > 0) return")
            replaceLines(306, 311,
                "        active?.let {")
            replaceLines(293, 304)
            replaceLines(258, 260,
                "    private class Chain(val generation: Long, var automatic: Boolean, var manual: Boolean) {")
            replaceLines(159, 161)
        }
        restore(api) {
            replaceLines(373, 374,
                "        transport.executeRead(owner) { service.getComparisonNotificationLogs(it, tab, diffType, limit) }")
            replaceLines(370, 372,
                "        limit: Int")
            replaceLines(356, 362,
                "    suspend fun deleteComparisonAlert(owner: AuthSnapshot, id: Int): AuthenticatedHttpResponse<Unit> =",
                "        transport.executeMutation(owner) { service.deleteComparisonAlert(it, id) }")
            replaceLines(352, 353,
                "        transport.executeMutation(owner) { service.updateComparisonAlert(it, id, request) }")
            replaceLines(349, 351,
                "        request: ComparisonAlertUpdateRequest")
            replaceLines(337, 343,
                "    suspend fun createComparisonAlert(owner: AuthSnapshot, request: ComparisonAlertRequest): AuthenticatedHttpResponse<ComparisonAlertSetting> =",
                "        transport.executeMutation(owner) { service.createComparisonAlert(it, request) }")
            replaceLines(324, 334,
                "    suspend fun getComparisonAlerts(owner: AuthSnapshot, tab: String?): AuthenticatedHttpResponse<ComparisonAlertsResponse> =",
                "        transport.executeRead(owner) { service.getComparisonAlerts(it, tab) }")
        }
        restore(repo) {
            replaceLines(311, 312,
                "            requireCurrent = { apiService.requireCurrent(owner) },")
            replaceLines(283, 284,
                "                requireCurrent = { apiService.requireCurrent(owner) },")
            replaceLines(272, 277)
            replaceLines(269, 270)
            replaceLines(253, 254,
                "        return safeApiCall(owner, { evidence }) { snapshot ->")
            replaceLines(248, 249)
            replaceLines(172, 182,
                "        limit: Int = 100",
                "    ): AuthBoundResult<List<ComparisonAlertHistoryItem>> = safeApiCall(owner) { snapshot ->",
                "        apiService.getComparisonNotificationLogs(snapshot, tab, diffType, limit)",
                "            .requireBody(\"GET /api/comparison-notification-logs\")",
                "            .logs")
            replaceLines(157, 166,
                "    /** Idempotent on the server: an already deleted alert also succeeds. */",
                "    suspend fun deleteComparisonAlert(owner: AuthIdentityFence, id: Int): AuthBoundResult<Unit> =",
                "        safeApiCall(owner) { snapshot ->",
                "            val response = apiService.deleteComparisonAlert(snapshot, id)",
                "            response.failure?.let { throw AuthenticatedApiException(it) }",
                "        }")
            replaceLines(146, 156,
                "    suspend fun updateComparisonAlert(owner: AuthIdentityFence, id: Int, request: ComparisonAlertUpdateRequest): AuthBoundResult<ComparisonAlertSetting> =",
                "        safeApiCall(owner) { snapshot ->",
                "            apiService.updateComparisonAlert(snapshot, id, request)",
                "                .requireBody(\"PUT /api/comparison-alerts/{id}\")",
                "        }")
            replaceLines(135, 144,
                "    suspend fun createComparisonAlert(owner: AuthIdentityFence, request: ComparisonAlertRequest): AuthBoundResult<ComparisonAlertSetting> =",
                "        safeApiCall(owner) { snapshot ->",
                "            apiService.createComparisonAlert(snapshot, request)",
                "                .requireBody(\"POST /api/comparison-alerts\")",
                "        }")
            replaceLines(133, 134)
            replaceLines(117, 130,
                "    /** Comparison / kimchi-premium alerts; [tab] null is every tab. */",
                "    suspend fun getComparisonAlerts(owner: AuthIdentityFence, tab: String? = null): AuthBoundResult<List<ComparisonAlertSetting>> =",
                "        safeApiCall(owner) { snapshot ->",
                "            apiService.getComparisonAlerts(snapshot, tab)")
        }
        restore(messaging) {
            replaceLines(124, 125,
                "        notificationManager.notify(notificationId, notification)")
            replaceLines(107, 108)
            replaceLines(101, 104)
            replaceLines(86, 88,
                "    private fun showAlertNotification(message: RemoteMessage, type: String) {",
                "        if (!ReleaseAdmission.isOpen) return")
            replaceLines(57, 65)
        }
        restore(base + "ui/alert/SourceAlertEditor.kt") {
            replaceLines(256, 257,
                "    private fun usableQuote(quote: Double?): Double? = quote?.takeIf { it.isFinite() && it > 0 }")
            replaceLines(254, 255,
                "    fun formatThreshold(value: Double): String = BigDecimal.valueOf(value).setScale(0, RoundingMode.HALF_UP).toPlainString()")
            replaceLines(247, 248,
                "            \"조건 충족 동안 \${interval.everyLabel} 발송\",")
            replaceLines(242, 243,
                "            ?: return SourceAlertRepeatTexts(\"한번만\", \"조건 충족 시 1회만 발송\", \"알림은 1회 발송 후 자동으로 꺼집니다\", false)")
            replaceLines(111, 112,
                "    fun range(quote: Double?): ClosedFloatingPointRange<Double>? {",
                "        val q = usableQuote(quote) ?: return null",
                "        val lower = floor(q * 0.5 / 10.0 + 0.5) * 10.0",
                "        val upper = floor(q * 1.5 / 10.0 + 0.5) * 10.0",
                "        return if (lower.isFinite() && upper.isFinite()) lower..upper else null",
                "    }")
            replaceLines(107, 109,
                "    ): SourceAlertEditorInput = input.copy(",
                "        source = source,",
                "        thresholdText = if (mode == SourceAlertEditorMode.Add) {",
                "            usableQuote(quotes[source])?.let(::formatThreshold) ?: input.thresholdText",
                "        } else {",
                "            input.thresholdText",
                "        }",
                "    )")
            replaceLines(92, 93,
                "        SourceAlertEditorMode.Add -> {",
                "            val source = remembered?.takeIf { it in sources } ?: sources.first()",
                "            SourceAlertEditorInput(",
                "                source = source,",
                "                condition = AlertCondition.BELOW,",
                "                thresholdText = usableQuote(quotes[source])?.let(::formatThreshold).orEmpty(),",
                "                repeat = RepeatIntervalChange.Once",
                "            )",
                "        }")
            replaceLines(13, 13,
                "import kotlin.math.floor")
        }
        restore(base + "ui/free/FreeSnapshotScreen.kt") {
            replaceLines(424, 428)
            replaceLines(325, 327)
            replaceLines(283, 284)
            replaceLines(277, 278)
            replaceLines(263, 264)
            replaceLines(257, 258)
            replaceLines(192, 193)
            replaceLines(169, 176,
                "            FreeSnapshotTabs(selected, state, pageState, onSelectTab, onSelectPeriod, onToggleSeries,",
                "                onApplyRowPreference, onExpand = { fullscreen = true }, onSubscribe = onSubscribe, onOpenPreview = openPreview,",
                "                onPage = hooks::onPage)")
        }
        restore(base + "ui/free/FreeSnapshotUiState.kt") {
            replaceLines(166, 168)
            replaceLines(160, 161)
            replaceLines(98, 106,
                "    val previewAsOf: Instant? = null")
        }
        restore(route) {
            replaceLines(273, 281)
            replaceLines(236, 240)
            replaceLines(223, 224,
                "                        { tab, _ ->")
            replaceLines(82, 84,
                "    sourceHistoryWiring: SourceHistoryWiringFactory = ProductionSourceHistoryWiring")
            replaceLines(25, 28)
        }
        return before
    }

    @Test fun E81_theS86UnitRefusesAnotherLinkForAProtectedPath_aBrokenGeneralFrom_andAlteredBytes() {
        val (control, controlLedger) = PostS6ApprovedDelta.parse(unitsWithS86(s86).toString().toByteArray(), inventory, s64b, null)
        assertEquals("premise: the unaltered S8-6 unit validates", emptyList<String>(), control)
        assertTrue("premise: and folds a ledger", controlLedger != null)
        for (path in s86Protected) {
            val entry = s86Entry(path)
            for ((label, other) in listOf(
                "another id" to s86.with("id", JsonPrimitive("S8-7")),
                "another parent" to s86.with("source_parent", JsonPrimitive("1".repeat(40))),
                "another approval" to s86.with("approval_record_sha256", JsonPrimitive(someHash)),
                "another to" to s86With(path, changedEntry(entry.str("from"), someHash))
            )) {
                assertTrue("$path $label", errors(unitsWithS86(other)).contains("forbidden $path"))
            }
        }
        for (path in s86Changed.keys - s86Protected) {
            val broken = s86With(path, changedEntry(someHash, s86Entry(path).str("to")))
            assertEquals("another from on $path: the broken link and the unreviewed history",
                listOf("from $path", "krx-before-unreviewed $path"), errors(unitsWithS86(broken)))
        }
        val forbiddenAdd = base + "data/entitlements/S86Probe.kt"
        val withForbidden = s86.with("added", JsonObject(mapOf(forbiddenAdd to JsonPrimitive(someHash))))
        assertTrue("an addition under a forbidden prefix", errors(unitsWithS86(withForbidden)).contains("forbidden $forbiddenAdd"))
        val ledger = ledger94c
        val actual = sources94c
        val later = (24 until json94c.getValue("units").jsonArray.size).map { unit(it) }
        val (omissionErrors, omissionLedger) = PostS6ApprovedDelta.parse(
            withUnits(*((0..22).map { unit(it) } + later).toTypedArray()).toString().toByteArray(), inventory, s64b, null)
        assertEquals("S9-2b cannot follow the S8-4a registry without S8-6", listOf("from $registry"), omissionErrors)
        assertEquals(null, omissionLedger)

        val prefix = withUnits(*(0..22).map { unit(it) }.toTypedArray())
        val (prefixErrors, prefixLedger) = PostS6ApprovedDelta.parse(prefix.toString().toByteArray(), inventory, s64b, null)
        assertEquals(emptyList<String>(), prefixErrors)
        val laterAdditions = later.flatMap { it.getValue("added").jsonObject.keys }
        val before = s86ParentSources(s92bSources(actual) - laterAdditions.toSet())
        val historical = checkNotNull(prefixLedger)
        assertEquals(emptyList<String>(), PostS6ApprovedDelta.actualErrors(historical, before))
        val successors = s86Changed.keys.associateWith { path ->
            // S9-2b appended one provider to the S8-6 registry constructor and its refresher list.
            val bytes = if (path == registry) actual.getValue(path).toString(Charsets.UTF_8)
                .replace("        comparison: Provider<ComparisonAlertSettingsOwner>,\n", "")
                .replace(", { comparison.get() }", "").toByteArray() else actual.getValue(path)
            assertEquals("S8-6 successor bytes for $path", s86Entry(path).str("to"), PostS6ApprovedDelta.sha(bytes))
            bytes
        }
        assertEquals("only the four S8-6 successors differ from the clean prefix", s86Changed.keys.map { "actual-hash $it" }.sorted(),
            PostS6ApprovedDelta.actualErrors(historical, before + successors).sorted())
        for (path in s86Changed.keys) {
            assertEquals("$path at other bytes is refused", listOf("actual-hash $path"),
                PostS6ApprovedDelta.actualErrors(ledger, actual + (path to actual.getValue(path) + byteArrayOf(10))))
            assertEquals("$path missing is refused", listOf("missing $path"), PostS6ApprovedDelta.actualErrors(ledger, actual - path))
        }
    }

    // ---- S8-7: the tether free preview (R4c/S8/s8_7_contract.codex.r2.md §6), general paths only ----

    private val s87 get() = unit(24)
    /** The lint-heap commit this unit branches from; its product bytes are 7664be9d's. */
    private val s87Parent = "ab128e88c236318349b6013c6c012f6cf994a1ff"
    /** R4c/S8/s8_7_contract.agreed.record.r1.md: the agreed S8-7 contract record. */
    private val s87Approval = "2e1e22643378664d28a433e0f226c0bf6a69ee11770994e6a3cd2df7f2efa82c"
    /** Each changed path, the unit that last wrote it before S8-7, and its reviewed base bytes. */
    private val s87Changed = mapOf(
        base + "ui/free/FreeSnapshotScreen.kt" to ("S7-E5d" to "dc444dc627f2e53c27737e6ca85714ae29ffe7a6ab980a2068aa838e9c9f856c"),
        base + "ui/free/FreeSnapshotUiState.kt" to ("S7-E5d" to "2abfc0fb3cbd73a73d053d9bcf127e51e61e0919fb660a8abf2e60527295d28a"),
        base + "ui/alert/SourceAlertEditor.kt" to ("S8-5b" to "2987b0935ff8abcb34404634e67b168185eb66d2816287c8d40bcf8d18c08af5")
    )
    private val s87Added get() = s87.getValue("added").jsonObject.mapValues { it.value.jsonPrimitive.content }
    private val s87AddedPaths = setOf(base + "ui/alert/SourceAlertDraftRules.kt", base + "ui/free/FreeSourceAlertPreviewQuotes.kt",
        base + "ui/free/FreeSourceAlertPreviewSession.kt", base + "ui/free/FreeSourceAlertPreviewSection.kt", base + "ui/free/FreeSourceAlertPreviewSheet.kt")
    private fun s87Entry(path: String) = s87.getValue("changed").jsonObject.getValue(path).jsonObject
    private fun s87With(path: String, entry: JsonObject) = s87.with("changed", JsonObject(s87.getValue("changed").jsonObject + (path to entry)))
    private fun withUnitAt(index: Int, replacement: JsonObject) = json94c.with("units",
        JsonArray(json94c.getValue("units").jsonArray.mapIndexed { i, original -> if (i == index) replacement else original }))

    private fun s87Check(ok: Boolean) {
        if (!ok) throw AssertionError("S8-7 단위의 정확한 이력")
    }

    @Test fun E82_theS87UnitIsExactAndContinuesThreeChains() {
        s87Check(s87.str("id") == "S8-7")
        val earlier = (0..23).map { unit(it) }
        val actual = sources94c.mapValues { PostS6ApprovedDelta.sha(it.value) }
        var ok = listOf(s87Parent, s87Approval) == listOf(s87.str("source_parent"), s87.str("approval_record_sha256")) &&
            s87.getValue("changed").jsonObject.keys == s87Changed.keys && s87Added.keys == s87AddedPaths
        for ((path, writerAndFrom) in s87Changed) {
            val (writer, from) = writerAndFrom
            val previous = earlier.lastOrNull { path in it.getValue("changed").jsonObject.keys || path in it.getValue("added").jsonObject.keys }
            val previousTo = previous?.let { u ->
                u.getValue("changed").jsonObject[path]?.jsonObject?.str("to") ?: u.getValue("added").jsonObject[path]?.jsonPrimitive?.content
            }
            ok = ok && previous?.str("id") == writer && previousTo == from && s87Entry(path).str("from") == from &&
                from in PostS6ApprovedDelta.NO_KRX_REVIEWED && s87Entry(path).str("to") == actual[path]
        }
        for ((path, hash) in s87Added) {
            ok = ok && hash == actual[path] && earlier.none { u -> path in u.getValue("changed").jsonObject.keys || path in u.getValue("added").jsonObject.keys } &&
                path !in productBase
        }
        for (path in s87Changed.keys + s87Added.keys) {
            ok = ok && path !in PostS6ApprovedDelta.FORBIDDEN_PATHS && PostS6ApprovedDelta.FORBIDDEN_PREFIXES.none { path.startsWith(it) } &&
                PostS6ApprovedDelta.CORE_EXCEPTIONS.none { it.unitId == "S8-7" || it.path == path }
        }
        s87Check(ok && errors(json94c).isEmpty())
    }

    @Test fun E83_theS87UnitRefusesBrokenLinksAndBytes() {
        val (control, controlLedger) = PostS6ApprovedDelta.parse(withUnitAt(24, s87).toString().toByteArray(), inventory, s64b, null)
        assertEquals("premise: the unaltered S8-7 unit validates", emptyList<String>(), control)
        assertTrue("premise: and folds a ledger", controlLedger != null)
        val results = mutableListOf<Boolean>()
        for (path in s87Changed.keys) {
            val unknown = PostS6ApprovedDelta.sha("S8-7 unreviewed $path".toByteArray())
            val unreviewed = s87With(path, changedEntry(unknown, s87Entry(path).str("to")))
            results += errors(withUnitAt(24, unreviewed)) == listOf("from $path", "krx-before-unreviewed $path")
            val stale = s87With(path, changedEntry(PostS6ApprovedDelta.NO_KRX_REVIEWED.first { it != s87Entry(path).str("from") }, s87Entry(path).str("to")))
            results += errors(withUnitAt(24, stale)) == listOf("from $path")
        }
        val forbiddenAdd = base + "data/entitlements/S87Probe.kt"
        results += errors(withUnitAt(24, s87.with("added", JsonObject(s87.getValue("added").jsonObject + (forbiddenAdd to JsonPrimitive(someHash)))))) ==
            listOf("forbidden $forbiddenAdd")
        val ledger = ledger94c
        val actual = sources94c
        for (path in s87Changed.keys + s87Added.keys) {
            results += PostS6ApprovedDelta.actualErrors(ledger, actual + (path to actual.getValue(path) + byteArrayOf(10))) == listOf("actual-hash $path")
            results += PostS6ApprovedDelta.actualErrors(ledger, actual - path) == listOf("missing $path")
        }
        for (path in s87Changed.keys) {
            val without = s87.with("changed", JsonObject(s87.getValue("changed").jsonObject - path))
            val (e, l) = PostS6ApprovedDelta.parse(withUnitAt(24, without).toString().toByteArray(), inventory, s64b, null)
            results += e.isEmpty() && l != null && PostS6ApprovedDelta.actualErrors(l, actual) == listOf("actual-hash $path")
        }
        for (path in s87Added.keys) {
            val without = s87.with("added", JsonObject(s87.getValue("added").jsonObject - path))
            val (e, l) = PostS6ApprovedDelta.parse(withUnitAt(24, without).toString().toByteArray(), inventory, s64b, null)
            results += e.isEmpty() && l != null && path !in l.final &&
                path in PostS6ApprovedDelta.project(actual.mapValues { PostS6ApprovedDelta.sha(it.value) }, l) &&
                without.getValue("added").jsonObject.keys != s87AddedPaths
        }
        for (path in s87Changed.keys + s87AddedPaths) {
            val injected = actual.getValue(path) + "\nprivate const val s87Probe = \"KRX\"\n".toByteArray()
            val hash = PostS6ApprovedDelta.sha(injected)
            val unit = if (path in s87Changed) s87With(path, changedEntry(s87Entry(path).str("from"), hash))
                else s87.with("added", JsonObject(s87.getValue("added").jsonObject + (path to JsonPrimitive(hash))))
            val (errors, changedLedger) = PostS6ApprovedDelta.parse(withUnitAt(24, unit).toString().toByteArray(), inventory, s64b, null)
            results += errors.isEmpty() && changedLedger != null &&
                PostS6ApprovedDelta.actualErrors(changedLedger, actual + (path to injected)) == listOf("krx-reference $path")
        }
        if (results.any { !it }) throw AssertionError("S8-7 변조 검출")
    }

    // ---- S9-1: the comparison alert row policy and its two S8-2 predecessors ----

    private val s91 get() = unit(25)
    private val s91Parent = "478c0e4b111d1f8adfca4dbe1f2e7293d129fcda"
    private val s91Approval = "c2c4030998b1c8ee0ddbedff00763df77e7a0528b873e17afdcb4b3e7f3533e6"
    private val s91Policy = base + "data/alerts/ComparisonAlertRowPolicy.kt"
    private val s91PolicySha = "36f0f92224b68abc6c60099c207476fe81239514efb844a6e1a378df602f8c17"
    private val s91Changed = mapOf(
        api to changedEntry("a633deadf8c122233a639cca17c453ffdacf1f1b4a9af368fce01bfaec865072",
            "dd9f854309a40311c689f7fb594f0c339f0eba8cf9eac64555524b6a3c434205"),
        repo to changedEntry("73c7ec4b1158b5934f42ef20b03cf61164f6f5ee538f6aed62ebe91d8edf801b",
            "dc30ca264c7b3dce7aec3fd92d0a66b998e90902ae41b4d66ec239664f8c501d")
    )

    @Test fun E84_theS91UnitIsExactAndContinuesBothS82Chains() {
        assertEquals("the twenty-sixth unit", "S9-1", json94c.getValue("units").jsonArray.getOrNull(25)?.jsonObject?.str("id"))
        assertEquals(s91Parent, s91.str("source_parent"))
        assertEquals(s91Approval, s91.str("approval_record_sha256"))
        assertEquals(JsonObject(s91Changed), s91.getValue("changed"))
        assertEquals(JsonObject(mapOf(s91Policy to JsonPrimitive(s91PolicySha))), s91.getValue("added"))

        val earlier = (0 until 25).map { unit(it) }
        for ((path, link) in s91Changed) {
            val previous = earlier.last { path in it.getValue("changed").jsonObject || path in it.getValue("added").jsonObject }
            assertEquals("$path last changed in S8-2", "S8-2", previous.str("id"))
            assertEquals("$path continues from S8-2", previous.getValue("changed").jsonObject.getValue(path).jsonObject.str("to"), link.str("from"))
            assertTrue("$path has a reviewed predecessor", link.str("from") in PostS6ApprovedDelta.NO_KRX_REVIEWED)
        }
        assertTrue("S9-1 has no core exception", PostS6ApprovedDelta.CORE_EXCEPTIONS.none { it.unitId == "S9-1" })
    }

    @Test fun E85_theS91UnitRefusesAlteredApprovalLinksPathsAndPin() {
        assertEquals("the mutation control contains S9-1", "S9-1", json94c.getValue("units").jsonArray.getOrNull(25)?.jsonObject?.str("id"))
        // errors(JsonObject) serializes compact JSON. Pin the identical serialization of the clean control.
        val controlPin = PostS6ApprovedDelta.sha(json94c.toString().toByteArray())
        assertEquals(emptyList<String>(), errors(withUnitAt(25, s91), controlPin))
        for ((field, value) in listOf("source_parent" to "1".repeat(40), "approval_record_sha256" to someHash)) {
            assertEquals("another $field", listOf("approval-pin"),
                errors(withUnitAt(25, s91.with(field, JsonPrimitive(value))), controlPin))
        }

        val changed = s91.getValue("changed").jsonObject
        for ((path, link) in changed) {
            val from = link.jsonObject.str("from")
            val flipped = (from.take(2).toInt(16) xor 1).toString(16).padStart(2, '0') + from.drop(2)
            val broken = changed.with(path, link.jsonObject.with("from", JsonPrimitive(flipped)))
            assertEquals("one byte changed in the predecessor of $path", listOf("from $path", "krx-before-unreviewed $path"),
                errors(withUnitAt(25, s91.with("changed", broken))))
        }

        val added = s91.getValue("added").jsonObject
        val omitted = s91.with("added", JsonObject(added - s91Policy))
        assertEquals("omitting the policy breaks the approval pin", listOf("approval-pin"), errors(withUnitAt(25, omitted), controlPin))
        val forbidden = base + "data/entitlements/S91Probe.kt"
        val extra = s91.with("added", added.with(forbidden, JsonPrimitive(someHash)))
        assertEquals("an extra forbidden addition", listOf("forbidden $forbidden"), errors(withUnitAt(25, extra)))
        assertEquals("approved bytes with a wrong pin", listOf("approval-pin"), errorsRaw(raw94c.toString(Charsets.UTF_8), someHash))
    }

    // ---- S9-2a: the comparison alert settings owner ----

    private val s92a get() = unit(26)
    private val s92aOwner = base + "data/alerts/ComparisonAlertSettingsOwner.kt"
    private val s92aOwnerSha = "5a031537637ff67b4bf3d0a38b0fc453ac1fb0479156278ce0148e5f3f72ce46"

    @Test fun E86_theS92aUnitIsExactAndAddsOnlyTheComparisonOwner() {
        assertEquals("the twenty-seventh unit", "S9-2a", json94c.getValue("units").jsonArray.getOrNull(26)?.jsonObject?.str("id"))
        assertEquals("666cbd456dc0ab922e2d2c97cb6c747333ebd80e", s92a.str("source_parent"))
        // Both units are bound to the agreed S9-0 scope record.
        assertEquals(s91Approval, s92a.str("approval_record_sha256"))
        assertEquals(JsonObject(emptyMap()), s92a.getValue("changed"))
        assertEquals(JsonObject(mapOf(s92aOwner to JsonPrimitive(s92aOwnerSha))), s92a.getValue("added"))
        assertFalse("the owner has no product-base predecessor", s92aOwner in productBase)
        assertTrue("the owner first appears in S9-2a", (0 until 26).map { unit(it) }.none {
            s92aOwner in it.getValue("changed").jsonObject || s92aOwner in it.getValue("added").jsonObject
        })
        assertTrue("S9-2a has no core exception", PostS6ApprovedDelta.CORE_EXCEPTIONS.none { it.unitId == "S9-2a" })
    }

    @Test fun E87_theS92aUnitRefusesAlteredApprovalPathsOwnerBytesAndPin() {
        assertEquals("the mutation control contains S9-2a", "S9-2a", json94c.getValue("units").jsonArray.getOrNull(26)?.jsonObject?.str("id"))
        val controlPin = PostS6ApprovedDelta.sha(json94c.toString().toByteArray())
        assertEquals(emptyList<String>(), errors(withUnitAt(26, s92a), controlPin))
        val goRecordSha = "cfef6db4ded5eadcbdc87f21f619e69b73a37a4f5162268e2653dff258d23617"
        for ((field, value) in listOf("source_parent" to s91Parent, "approval_record_sha256" to goRecordSha)) {
            assertEquals("another $field", listOf("approval-pin"),
                errors(withUnitAt(26, s92a.with(field, JsonPrimitive(value))), controlPin))
        }

        val added = s92a.getValue("added").jsonObject
        val omitted = s92a.with("added", JsonObject(added - s92aOwner))
        val prefix = (0 until 26).map { unit(it) }
        assertEquals(listOf("unit-empty S9-2a"), errors(withUnits(*(prefix + omitted).toTypedArray())))
        assertEquals(listOf("unit-empty S9-2a", "changed-missing $s92aOwner"), errors(withUnitAt(26, omitted)))
        assertEquals(listOf("changed-missing $s92aOwner"), errors(withUnits(*((0 until 30).filter { it != 26 }
            .map { unit(it) }).toTypedArray())))
        val forbidden = base + "data/entitlements/S92aProbe.kt"
        val extra = s92a.with("added", added.with(forbidden, JsonPrimitive(someHash)))
        assertEquals("an extra forbidden addition", listOf("forbidden $forbidden"), errors(withUnitAt(26, extra)))

        val actual = sources94c
        val altered = actual.getValue(s92aOwner).copyOf()
        altered[0] = (altered[0].toInt() xor 1).toByte()
        assertEquals("one changed byte in the owner", listOf("actual-hash $s92aOwner"),
            PostS6ApprovedDelta.actualErrors(ledger94c, actual + (s92aOwner to altered)))
        assertEquals("approved bytes with a wrong pin", listOf("approval-pin"), errorsRaw(raw94c.toString(Charsets.UTF_8), someHash))
    }

    private val s92bSection = base + "ui/alert/ComparisonAlertSection.kt"
    private val s92bSectionSha = "2779633563f2c1ff023f3b54dbc20d60196619ac5d41b691a3c08f1cac51098d"
    private val s92bChanged = mapOf(
        registry to changedEntry("3ad2ca3c709ccbbd05297a32c072bcd1e2fde4130fd5d978a69847c608e20697",
            "725efe217ce9592a34dff062aee6ee6861d06cb5cff4451b03727798ba73d41e"),
        route to changedEntry("d3974388047316c6fa64b5d118f819a91a7793b010a6380d87e888c517dea752",
            "8875b3961e2baa49c0400123aeea0ea476acdc7d34f72d1071a72d15586382d2")
    )
    private val expectedS92b = JsonObject(mapOf(
        "id" to JsonPrimitive("S9-2b"),
        "source_parent" to JsonPrimitive("70c903a0d47af92b980a038c150794bc6f4057b8"),
        "approval_record_sha256" to JsonPrimitive(s91Approval),
        "changed" to JsonObject(s92bChanged),
        "added" to JsonObject(mapOf(s92bSection to JsonPrimitive(s92bSectionSha)))
    ))

    // Undo only the S9-3 hunks for tests of historical bytes in a shallow checkout.
    private fun s93Sources(latest: Map<String, ByteArray>): Map<String, ByteArray> {
        val actual = s94aSources(latest)
        val before = actual.toMutableMap()
        before[s92aOwner] = actual.getValue(s92aOwner).restoreLines {
            replaceLines(567, 579)
            replaceLines(550, 551,
                "        if (state.value.adopted == null) mutableState.value = state.value.copy(phase = phase)")
            replaceLines(494, 495,
                "                    mutableState.value = ComparisonAlertSettingsState(AlertLoadPhase.Ready, use.identity, adopted)")
            replaceLines(488, 489,
                "                if (!current(chain) || !guard()) return")
            replaceLines(485, 486)
            replaceLines(424, 430)
            replaceLines(399, 414)
            replaceLines(397, 398,
                "    private fun abandon() {")
            replaceLines(386, 389,
                "        abandon()",
                "        mutableState.value = ComparisonAlertSettingsState()")
            replaceLines(363, 364)
            replaceLines(153, 332)
            replaceLines(140, 147)
            replaceLines(134, 136,
                "        CoroutineScope(SupervisorJob() + Dispatchers.Main), { delay(it) }, { Random.nextDouble(-0.2, 0.2) }")
            replaceLines(113, 117,
                "    private val jitter: () -> Double")
            replaceLines(49, 104)
            replaceLines(13, 17)
        }
        assertEquals(s92aOwnerSha, PostS6ApprovedDelta.sha(before.getValue(s92aOwner)))
        return before
    }

    private fun s92bSources(latest: Map<String, ByteArray>): Map<String, ByteArray> {
        val actual = s93Sources(latest)
        val before = (actual - s93Added.keys).toMutableMap()
        before[s92bSection] = actual.getValue(s92bSection).restoreLines {
            replaceLines(282, 286)
            replaceLines(264, 265,
                "private fun ComparisonCard(kind: String, tab: String, body: ComparisonSectionBody, refresh: () -> Unit) {")
            replaceLines(250, 259)
            replaceLines(248, 249,
                "        ComparisonCard(kind, serverTab, body) {")
            replaceLines(240, 241)
            replaceLines(217, 231,
                "        val mount = remember { ComparisonSectionMount({ current() }, { epoch++ }) }")
            replaceLines(207, 209,
                "    shown: () -> Boolean, listen: (() -> Unit) -> (() -> Unit)")
            replaceLines(197, 198,
                "    ComparisonSectionMountContent(tab, kind, owner, sourceFactory, current) { end ->")
            replaceLines(193, 194,
                "    sourceFactory: ComparisonAlertSectionSourceFactory, isShown: () -> Boolean")
            replaceLines(35, 36)
            replaceLines(16, 17)
        }
        before[route] = actual.getValue(route).restoreLines {
            replaceLines(281, 282,
                "                                            tab, \"absolute\", owner, consumer, comparisonAlertSectionSourceFactory,")
            replaceLines(277, 278,
                "                                            tab, \"signed\", owner, consumer, comparisonAlertSectionSourceFactory,")
            replaceLines(241, 242,
                "                                    tab, \"absolute\", owner, consumer, comparisonAlertSectionSourceFactory,")
            replaceLines(85, 87,
                "    comparisonAlertSectionSourceFactory: ComparisonAlertSectionSourceFactory = ProductionComparisonAlertSectionSourceFactory")
            replaceLines(25, 27)
        }
        return before
    }

    private fun throughS92b(replacement: JsonObject) = withUnits(*((0 until 27).map { unit(it) } + replacement).toTypedArray())

    @Test fun E88_theS92bUnitIsExactAndContinuesTheReviewedRegistryAndRoute() {
        val earlier = (0 until 27).map { unit(it) }
        assertEquals("S9-2a", earlier.last().str("id"))
        assertEquals("the twenty-eighth unit and all of its fields", expectedS92b, unit(27))
        for ((path, writer) in mapOf(registry to "S8-6", route to "S8-5b")) {
            val previous = earlier.last { path in it.getValue("changed").jsonObject || path in it.getValue("added").jsonObject }
            assertEquals("$path last writer", writer, previous.str("id"))
            val from = s92bChanged.getValue(path).str("from")
            assertEquals("$path last approved bytes", from, previous.getValue("changed").jsonObject.getValue(path).jsonObject.str("to"))
            assertTrue("$path predecessor reviewed", from in PostS6ApprovedDelta.NO_KRX_REVIEWED)
        }
        assertFalse(s92bSection in productBase)
        assertTrue(earlier.none { s92bSection in it.getValue("changed").jsonObject || s92bSection in it.getValue("added").jsonObject })
        assertTrue(PostS6ApprovedDelta.CORE_EXCEPTIONS.none { it.unitId == "S9-2b" })
        val actual = s92bSources(sources94c)
        for ((path, hash) in s92bChanged.mapValues { it.value.str("to") } + (s92bSection to s92bSectionSha)) {
            assertFalse(path in PostS6ApprovedDelta.FORBIDDEN_PATHS || PostS6ApprovedDelta.FORBIDDEN_PREFIXES.any { path.startsWith(it) })
            assertEquals("$path S9-2b prefix bytes", hash, PostS6ApprovedDelta.sha(actual.getValue(path)))
        }
    }

    @Test fun E89_theS92bUnitRefusesAlteredLinksPathsBytesApprovalAndPin() {
        val approved = unit(27)
        assertEquals("clean mutation control", expectedS92b, approved)
        val changed = approved.getValue("changed").jsonObject
        val added = approved.getValue("added").jsonObject
        fun parse(replacement: JsonObject) = PostS6ApprovedDelta.parse(
            throughS92b(replacement).toString().toByteArray(), inventory, s64b, null)
        fun validLedger(replacement: JsonObject): PostS6ApprovedDelta.Ledger {
            val (found, folded) = parse(replacement)
            assertEquals(emptyList<String>(), found)
            return checkNotNull(folded)
        }
        fun rejected(replacement: JsonObject, vararg expected: String) {
            val (found, folded) = parse(replacement)
            assertEquals(expected.toList(), found)
            assertEquals(null, folded)
        }

        val ledger = validLedger(approved)
        val actual = s92bSources(sources94c)
        assertEquals(emptyList<String>(), PostS6ApprovedDelta.actualErrors(ledger, actual))
        for ((path, prior) in mapOf(registry to s86, route to s85b)) {
            val stale = prior.getValue("changed").jsonObject.getValue(path).jsonObject.str("from")
            val link = changed.getValue(path).jsonObject
            fun withFrom(value: String) = approved.with("changed", changed.with(path, link.with("from", JsonPrimitive(value))))
            rejected(withFrom(stale), "from $path")
            rejected(withFrom(someHash), "from $path", "krx-before-unreviewed $path")
        }

        val registryTo = changed.getValue(registry).jsonObject.getValue("to")
        val overlap = approved.with("added", added.with(registry, registryTo))
        rejected(overlap, "overlap [$registry]", "added-existing $registry")
        rejected(overlap.with("changed", JsonObject(changed - registry)), "added-existing $registry")
        val asChange = changed.with(s92bSection, changedEntry(s92bChanged.getValue(route).str("from"), s92bSectionSha))
        rejected(approved.with("changed", asChange).with("added", JsonObject(emptyMap())), "changed-missing $s92bSection")
        val compact = throughS92b(approved).toString()
        val sectionKey = JsonPrimitive(s92bSection).toString()
        val duplicate = compact.replace(sectionKey, "$sectionKey:\"$s92bSectionSha\",$sectionKey")
        assertEquals(listOf("duplicate-key $s92bSection"), errorsRaw(duplicate))

        // These variants satisfy the generic schema. The independent exact unit in E88 binds their meaning.
        val extra = base + "ui/alert/S92bProbe.kt"
        for (other in listOf(
            approved.with("source_parent", JsonPrimitive(s91Parent)),
            approved.with("approval_record_sha256", JsonPrimitive(someHash)),
            approved.with("added", JsonObject(emptyMap())),
            approved.with("added", added.with(extra, JsonPrimitive(someHash)))
        )) {
            val folded = validLedger(other)
            assertFalse("E88 refuses this well-formed replacement", expectedS92b == other)
            val expectedErrors = if (extra in folded.final) listOf("missing $extra") else emptyList()
            assertEquals(expectedErrors, PostS6ApprovedDelta.actualErrors(folded, actual))
        }
        rejected(approved.with("added", added.with(activity, registryTo)), "forbidden $activity", "added-existing $activity")
        val forbidden = base + "data/entitlements/S92bProbe.kt"
        rejected(approved.with("added", added.with(forbidden, registryTo)), "forbidden $forbidden")

        for (path in s92bChanged.keys + s92bSection) {
            assertEquals(listOf("missing $path"), PostS6ApprovedDelta.actualErrors(ledger, actual - path))
            val bytes = actual.getValue(path)
            val altered = bytes.copyOf()
            altered[0] = (altered[0].toInt() xor 1).toByte()
            assertEquals(listOf("actual-hash $path"), PostS6ApprovedDelta.actualErrors(ledger, actual + (path to altered)))
            val injected = bytes + "\nprivate const val probe = \"KRX\"\n".toByteArray()
            val hash = JsonPrimitive(PostS6ApprovedDelta.sha(injected))
            val matching = if (path == s92bSection) approved.with("added", added.with(path, hash))
                else approved.with("changed", changed.with(path, changed.getValue(path).jsonObject.with("to", hash)))
            val folded = validLedger(matching)
            assertEquals(listOf("actual-hash $path"), PostS6ApprovedDelta.actualErrors(folded, actual))
            assertEquals(listOf("krx-reference $path"), PostS6ApprovedDelta.actualErrors(folded, actual + (path to injected)))
        }
        assertEquals(listOf("approval-pin"), errorsRaw(raw94c.toString(Charsets.UTF_8) + " ", pin94c))
    }

    private val s93Session = base + "ui/alert/ComparisonAlertHistorySession.kt"
    private val s93Sheet = base + "ui/alert/ComparisonAlertHistorySheet.kt"
    private val s93Changed = mapOf(
        s92bSection to changedEntry(s92bSectionSha, "1fe4649659dfe6638901e32bbe4f6f6313ea97650214d884a5314fe34e506a99"),
        route to changedEntry(s92bChanged.getValue(route).str("to"), "167b01c0e2280475d7053b629b80f9080af85b575edf8eaa7510c4496e734d07")
    )
    private val s93Added = mapOf(
        s93Session to "847bd61ea117ebf825a4ab212140cf0548494a13c92e3566143e42f6e3cf911b",
        s93Sheet to "e62bffeafe43d58898109c0fbcbf47e618da83d3518e629ee59be863add1b9b9"
    )
    private val expectedS93 = JsonObject(mapOf(
        "id" to JsonPrimitive("S9-3"),
        "source_parent" to JsonPrimitive("f94795eff152bf39bc9bd94c287c78fabf468024"),
        "approval_record_sha256" to JsonPrimitive(s91Approval),
        "changed" to JsonObject(s93Changed),
        "added" to JsonObject(s93Added.mapValues { JsonPrimitive(it.value) })
    ))

    @Test fun E90_theS93UnitIsExactAndContinuesTheS92bSectionAndRoute() {
        assertEquals("the twenty-ninth unit and all its fields", expectedS93, unit(28))
        val earlier = (0 until 28).map { unit(it) }
        for ((path, link) in s93Changed) {
            val writer = earlier.last { path in it.getValue("added").jsonObject || path in it.getValue("changed").jsonObject }
            assertEquals("$path previous writer", "S9-2b", writer.str("id"))
            val predecessor = if (path == s92bSection) writer.getValue("added").jsonObject.str(path)
                else writer.getValue("changed").jsonObject.getValue(path).jsonObject.str("to")
            assertEquals("$path last approved bytes", link.str("from"), predecessor)
            assertTrue("$path reviewed predecessor", predecessor in PostS6ApprovedDelta.NO_KRX_REVIEWED)
        }
        for (path in s93Added.keys) {
            assertFalse(path in productBase)
            assertTrue("$path is new in S9-3", earlier.none { path in it.getValue("added").jsonObject || path in it.getValue("changed").jsonObject })
        }
        val actual = s93Sources(sources94c)
        for ((path, hash) in s93Changed.mapValues { it.value.str("to") } + s93Added) {
            assertFalse(path in PostS6ApprovedDelta.FORBIDDEN_PATHS || PostS6ApprovedDelta.FORBIDDEN_PREFIXES.any { path.startsWith(it) })
            // S10-3 changes the S9-3 route again, Ordered-Activation the S9-3 session and S10-22 the S9-3 history sheet, so their
            // S9-3 bytes are reviewed predecessors as well.
            assertEquals(path == s92bSection || path == route || path == s93Session || path == s93Sheet,
                hash in PostS6ApprovedDelta.NO_KRX_REVIEWED)
            if (path == route) assertEquals(hash, s103Changed.getValue(path).str("from"))
            if (path == s93Session) assertEquals(hash, orderedChanged.getValue(path).str("from"))
            if (path == s93Sheet) assertEquals(hash, s1022Reviewed.getValue(path).str("from"))
            if (path == s92bSection) assertEquals(hash, unit(30).getValue("changed").jsonObject.getValue(path).jsonObject.str("from"))
            assertEquals("$path S9-3 final bytes", hash, PostS6ApprovedDelta.sha(actual.getValue(path)))
            assertFalse(PostS6ApprovedDelta.CORE_EXCEPTIONS.any { it.unitId == "S9-3" || (it.path == path && !(path == route && it.unitId == "S10-37") &&
                !((path == s92bSection || path == s93Session || path == s93Sheet) && it.unitId == "S10-39") &&
                !((path == route || path == s92bSection) && it.unitId == "S10-40") &&
                !((path == s92bSection || path == s93Sheet) && it.unitId == "S10-43") &&
                !(path == s92bSection && it.unitId == "S10-44")) })
        }
    }

    @Test fun E91_theS93UnitRefusesAlteredHistoryPathsBytesApprovalAndPin() {
        val approved = unit(28)
        assertEquals("clean S9-3 mutation control", expectedS93, approved)
        val changed = approved.getValue("changed").jsonObject
        val added = approved.getValue("added").jsonObject
        val prefix = withUnits(*(0..28).map { unit(it) }.toTypedArray())
        fun at(index: Int, replacement: JsonObject) =
            withUnits(*(0..28).map { if (it == index) replacement else unit(it) }.toTypedArray())
        val noSection = approved.with("changed", JsonObject(changed - s92bSection))
        assertEquals(listOf("from $s92bSection"), errors(withUnitAt(28, noSection)))
        fun parse(input: JsonObject) = PostS6ApprovedDelta.parse(input.toString().toByteArray(), inventory, s64b, null)
        fun rejected(input: JsonObject, vararg expected: String) {
            val (found, folded) = parse(input)
            assertEquals(expected.sorted(), found.sorted())
            assertEquals(null, folded)
        }
        fun validLedger(input: JsonObject): PostS6ApprovedDelta.Ledger {
            val (found, folded) = parse(input)
            assertEquals(emptyList<String>(), found)
            return checkNotNull(folded)
        }
        val actual = s93Sources(sources94c)
        val ledger = validLedger(prefix)
        assertEquals(emptyList<String>(), PostS6ApprovedDelta.actualErrors(ledger, actual))

        val withoutB = prefix.with("units", JsonArray(prefix.getValue("units").jsonArray.filterIndexed { i, _ -> i != 27 }))
        rejected(withoutB, "from $route", "changed-missing $s92bSection")
        rejected(at(27, unit(27).with("added", JsonObject(emptyMap()))), "changed-missing $s92bSection")
        for ((path, link) in s93Changed) {
            fun withFrom(from: String) = at(28, approved.with("changed", changed.with(path, link.with("from", JsonPrimitive(from)))))
            rejected(withFrom(s92bChanged.getValue(route).str("from")), "from $path")
            rejected(withFrom(someHash), "from $path", "krx-before-unreviewed $path")
            val asAdded = approved.with("added", added.with(path, link.getValue("to")))
            rejected(at(28, asAdded), "overlap [$path]", "added-existing $path")
            rejected(at(28, asAdded.with("changed", JsonObject(changed - path))), "added-existing $path")
        }
        for ((path, hash) in s93Added) {
            val asChange = changed.with(path, changedEntry(s92bSectionSha, hash))
            rejected(at(28, approved.with("changed", asChange).with("added", JsonObject(added - path))), "changed-missing $path")
        }
        val key = JsonPrimitive(s93Session).toString()
        val duplicate = prefix.toString().replace(key, "$key:\"$someHash\",$key")
        assertEquals(listOf("duplicate-key $s93Session"), errorsRaw(duplicate))
        val forbidden = base + "data/entitlements/S93Probe.kt"
        fun withExtra(path: String) = approved.with("added", added.with(path, JsonPrimitive(someHash)))
        rejected(at(28, withExtra(activity)), "forbidden $activity", "added-existing $activity")
        rejected(at(28, withExtra(forbidden)), "forbidden $forbidden")

        val compactPin = PostS6ApprovedDelta.sha(prefix.toString().toByteArray())
        assertEquals(emptyList<String>(), errors(prefix, compactPin))
        for ((field, value) in mapOf("source_parent" to s91Parent, "approval_record_sha256" to someHash)) {
            val other = approved.with(field, JsonPrimitive(value))
            assertFalse("$field differs from the approved record", other == expectedS93)
            val input = at(28, other)
            validLedger(input)
            assertEquals(listOf("approval-pin"), errors(input, compactPin))
        }
        val extra = base + "ui/alert/S93Probe.kt"
        val extraUnit = withExtra(extra)
        assertFalse(extraUnit.getValue("added").jsonObject.keys == s93Added.keys)
        assertEquals(listOf("missing $extra"), PostS6ApprovedDelta.actualErrors(validLedger(at(28, extraUnit)), actual))

        for (path in s93Changed.keys + s93Added.keys) {
            val isChange = path in s93Changed
            val field = if (isChange) "changed" else "added"
            val entries = approved.getValue(field).jsonObject
            val omitted = approved.with(field, JsonObject(entries - path))
            val folded = validLedger(at(28, omitted))
            assertFalse(omitted.getValue(field).jsonObject.keys == (if (isChange) s93Changed.keys else s93Added.keys))
            if (isChange) assertEquals(listOf("actual-hash $path"), PostS6ApprovedDelta.actualErrors(folded, actual))
            else assertFalse(path in folded.final)

            assertEquals(listOf("missing $path"), PostS6ApprovedDelta.actualErrors(ledger, actual - path))
            val bytes = actual.getValue(path)
            val altered = bytes.copyOf()
            altered[0] = (altered[0].toInt() xor 1).toByte()
            assertEquals(listOf("actual-hash $path"), PostS6ApprovedDelta.actualErrors(ledger, actual + (path to altered)))
            val injected = bytes + "\nprivate const val probe = \"KRX\"\n".toByteArray()
            val hash = JsonPrimitive(PostS6ApprovedDelta.sha(injected))
            val entry = if (isChange) entries.getValue(path).jsonObject.with("to", hash) else hash
            val matching = approved.with(field, entries.with(path, entry))
            assertEquals(listOf("krx-reference $path"), PostS6ApprovedDelta.actualErrors(
                validLedger(at(28, matching)), actual + (path to injected)))
        }
        assertEquals(listOf("approval-pin"), errorsRaw(raw94c.toString(Charsets.UTF_8) + " ", pin94c))
    }

    private val s94aTo = "ad409a548f678d3eca93bf250f49a6b3ae8831d25e22fa224bf619cc5c560d31"
    private val s94aChanged = mapOf(s92aOwner to changedEntry(s92aOwnerSha, s94aTo))
    private val expectedS94a = JsonObject(mapOf(
        "id" to JsonPrimitive("S9-4a"),
        "source_parent" to JsonPrimitive("3added6b5b64c3cf650432dfa1660935d1d87966"),
        "approval_record_sha256" to JsonPrimitive(s91Approval),
        "changed" to JsonObject(s94aChanged),
        "added" to JsonObject(emptyMap())
    ))

    @Test fun E92_exactComparisonOwnerSuccessor() {
        assertEquals(30, json94c.getValue("units").jsonArray.take(30).size)
        assertEquals(expectedS94a, unit(29))
        val previous = (0 until 29).map { unit(it) }.last {
            s92aOwner in it.getValue("added").jsonObject || s92aOwner in it.getValue("changed").jsonObject
        }
        assertEquals("S9-2a", previous.str("id"))
        assertEquals(s92aOwnerSha, previous.getValue("added").jsonObject.str(s92aOwner))
        assertTrue(s92aOwnerSha in PostS6ApprovedDelta.NO_KRX_REVIEWED)
        assertFalse(s92aOwner in PostS6ApprovedDelta.FORBIDDEN_PATHS ||
            PostS6ApprovedDelta.FORBIDDEN_PREFIXES.any { s92aOwner.startsWith(it) })
        assertTrue(PostS6ApprovedDelta.CORE_EXCEPTIONS.none { it.unitId == "S9-4a" || (it.path == s92aOwner && it.unitId != "S10-39") })
        val actual = sources94c
        assertEquals(s94aTo, PostS6ApprovedDelta.sha(actual.getValue(s92aOwner)))
        assertEquals(pin94c, PostS6ApprovedDelta.sha(raw94c))
        assertEquals(emptyList<String>(), PostS6ApprovedDelta.actualErrors(ledger94c, actual))
    }

    @Test fun E93_refusesInvalidComparisonOwnerSuccessors() {
        val approved = unit(29)
        assertEquals(expectedS94a, approved)
        fun rejected(input: String, vararg expected: String, pin: String? = null) {
            val (found, folded) = PostS6ApprovedDelta.parse(input.toByteArray(), inventory, s64b, pin)
            assertEquals(expected.toList(), found)
            assertNull(folded)
        }
        fun ledger(input: JsonObject): PostS6ApprovedDelta.Ledger {
            val (found, folded) = PostS6ApprovedDelta.parse(input.toString().toByteArray(), inventory, s64b, null)
            assertEquals(emptyList<String>(), found)
            return checkNotNull(folded)
        }
        fun change(from: String = s92aOwnerSha, to: String = s94aTo) =
            approved.with("changed", JsonObject(mapOf(s92aOwner to changedEntry(from, to))))
        fun full(unit: JsonObject) = withUnitAt(29, unit).toString()
        rejected(full(change(s92bSectionSha)), "from $s92aOwner")
        rejected(full(change(someHash)), "from $s92aOwner", "krx-before-unreviewed $s92aOwner")
        val overlap = approved.with("added", JsonObject(mapOf(s92aOwner to JsonPrimitive(s94aTo))))
        rejected(full(overlap), "overlap [$s92aOwner]", "added-existing $s92aOwner")
        rejected(full(overlap.with("changed", JsonObject(emptyMap()))), "added-existing $s92aOwner")
        rejected(full(approved.with("changed", JsonObject(emptyMap()))), "unit-empty S9-4a")

        val actual = sources94c
        val prefix = withUnits(*(0 until 29).map { unit(it) }.toTypedArray())
        fun actualErrors(ledger: PostS6ApprovedDelta.Ledger, bytes: Map<String, ByteArray>) =
            PostS6ApprovedDelta.actualErrors(ledger, bytes)
        assertEquals(listOf("actual-hash $s92aOwner"), actualErrors(ledger(prefix), s94aSources(actual)))
        val key = JsonPrimitive(s92aOwner).toString()
        val rawText = raw94c.toString(Charsets.UTF_8)
        val lastKey = rawText.lastIndexOf(key)
        rejected(rawText.replaceRange(lastKey, lastKey, "$key:{},"),
            "duplicate-key $s92aOwner")
        val forbidden = base + "data/entitlements/S94aProbe.kt"
        fun extra(path: String) = approved.with("added", JsonObject(mapOf(path to JsonPrimitive(s94aTo))))
        rejected(full(extra(forbidden)), "forbidden $forbidden")
        rejected(full(extra(activity)), "forbidden $activity", "added-existing $activity")
        val clean = ledger(json94c)
        assertEquals(listOf("missing $s92aOwner"), actualErrors(clean, actual - s92aOwner))
        val bytes = actual.getValue(s92aOwner)
        val altered = bytes.copyOf().also { it[0] = (it[0].toInt() xor 1).toByte() }
        assertEquals(listOf("actual-hash $s92aOwner"), actualErrors(clean, actual + (s92aOwner to altered)))
        val injected = bytes + "\nprivate const val probe = \"KRX\"\n".toByteArray()
        val matching = withUnitAt(29, change(to = PostS6ApprovedDelta.sha(injected)))
        assertEquals(listOf("krx-reference $s92aOwner"), actualErrors(ledger(matching), actual + (s92aOwner to injected)))

        val compactPin = PostS6ApprovedDelta.sha(json94c.toString().toByteArray())
        assertEquals(emptyList<String>(), errors(json94c, compactPin))
        for (other in listOf(extra(base + "ui/alert/S94aProbe.kt"), approved.with("source_parent", JsonPrimitive(s91Parent)),
            approved.with("approval_record_sha256", JsonPrimitive(someHash)))) {
            ledger(withUnitAt(29, other))
            assertFalse(expectedS94a == other)
            rejected(full(other), "approval-pin", pin = compactPin)
        }
        rejected(rawText + " ", "approval-pin", pin = pin94c)
    }
    private fun s94aSources(actual: Map<String, ByteArray>): Map<String, ByteArray> {
        val before = (actual - s94bAdded.keys).toMutableMap()
        before[s92bSection] = actual.getValue(s92bSection).restoreLines {
            replaceLines(392, 395)
            replaceLines(388, 390,
                "        Switch(checked = row.isEnabled, onCheckedChange = null, modifier = Modifier.semantics {",
                "            role = Role.Switch",
                "            toggleableState = ToggleableState(row.isEnabled)")
            replaceLines(378, 381,
                "            .clearAndSetSemantics { contentDescription = text.description }) {")
            replaceLines(373, 374,
                "private fun ComparisonRow(row: ComparisonAlertSetting) {")
            replaceLines(362, 367)
            replaceLines(360, 361,
                "                    ComparisonRow(row)")
            replaceLines(337, 338,
                "            IconButton({ expanded = !expanded }, Modifier.testTag(\"comparison-\$kind-expand\")) {")
            replaceLines(318, 319,
                "        Row(verticalAlignment = Alignment.CenterVertically) {")
            replaceLines(311, 314,
                "private fun ComparisonCard(kind: String, tab: String, body: ComparisonSectionBody, open: () -> Unit, refresh: () -> Unit) {",
                "    var expanded by remember { mutableStateOf(true) }")
            replaceLines(287, 297)
            replaceLines(284, 286,
                "        ComparisonCard(kind, serverTab, body, open) {")
            replaceLines(276, 277)
            replaceLines(258, 259,
                "                if (session == null) {")
            replaceLines(243, 256,
                "        val mount = remember { ComparisonSectionMount({ current() }, { session?.close(); epoch++ }) }")
            replaceLines(229, 231,
                "    shown: () -> Boolean, historyWiring: ComparisonAlertHistoryWiringFactory = ProductionComparisonAlertHistoryWiring,")
            replaceLines(208, 220,
                "    ComparisonSectionMountContent(tab, kind, owner, sourceFactory, current, historyWiring) { end ->")
            replaceLines(111, 115)
            replaceLines(96, 100)
            replaceLines(55, 55,
                "import androidx.compose.ui.semantics.toggleableState",
                "import androidx.compose.ui.state.ToggleableState")
            replaceLines(53, 53,
                "import androidx.compose.ui.semantics.role")
            replaceLines(51, 51,
                "import androidx.compose.ui.semantics.Role")
            replaceLines(3, 10)
        }
        assertEquals(s94bChanged.getValue(s92bSection).str("from"), PostS6ApprovedDelta.sha(before.getValue(s92bSection)))
        before[presenter] = actual.getValue(presenter).restoreLines {
            replaceLines(83, 85,
                "            alertQuotes = alertQuotes")
            replaceLines(53, 61)
            replaceLines(6, 7)
        }
        assertEquals(s94bChanged.getValue(presenter).str("from"), PostS6ApprovedDelta.sha(before.getValue(presenter)))
        before[uiState] = actual.getValue(uiState).restoreLines {
            replaceLines(32, 34,
                "    val alertQuotes: Map<String, Double> = emptyMap()")
            replaceLines(6, 7)
        }
        assertEquals(s94bChanged.getValue(uiState).str("from"), PostS6ApprovedDelta.sha(before.getValue(uiState)))
        return before
    }

    private val s94bChanged = mapOf(
        s92bSection to changedEntry("1fe4649659dfe6638901e32bbe4f6f6313ea97650214d884a5314fe34e506a99", "b56f116bc5f9577531ad33fde3ea913854e681af221000e793eebe77bf0e3323"),
        presenter to changedEntry("bbb56f0fc17058c8ae954ca229615ff1dfb882cb3a25319e760a98ab843e11e3", "68680ded6837eaf057573f4ac8ec4c1795eeeba2ad55bfca549ebbb0dd3e1781"),
        uiState to changedEntry("961722112329f27cf5d7a344226b96747df2f77c3d253fdc4e0e548e5e60993f", "64c424571a3669e6c8a5e7c9a6241831c04cbedc17b947cce9cb9fb18b66d44e")
    )
    private val s94bAdded = mapOf(
        base + "ui/alert/ComparisonAlertDraftRules.kt" to "9a9e8f0f8807c7a0c989f4630ca55d67515c30fd08b45dd3587fec5eda91e895",
        base + "ui/alert/ComparisonAlertEditor.kt" to "ee3c7aeff7214a8d85eb8dbdfd4a4241d1fcd5f4a87dcfd77837209afbfc07e7",
        base + "ui/alert/ComparisonAlertEditorSheet.kt" to "2920fb11ccbbd70cbec0c3d14d17aef07e70572d24fadfc6d155694508cb09b0"
    )

    private val expectedS94b get() = JsonObject(mapOf(
        "id" to JsonPrimitive("S9-4b"),
        "source_parent" to JsonPrimitive("4a292277dd7428f9077b4e18221995db9f44d8bf"),
        "approval_record_sha256" to JsonPrimitive(s91Approval),
        "changed" to JsonObject(s94bChanged), "added" to JsonObject(s94bAdded.mapValues { JsonPrimitive(it.value) })
    ))

    private val pin94b = "ac2a937046d2ca9557a90dd73a2932cd153684ae0d56b608e5f9ff22fd42aa47"
    private fun prefix94b(last: JsonObject = unit(30)) = withUnits(*((0..29).map { unit(it) } + last).toTypedArray())
    private fun raw94b() = raw94c.toString(Charsets.UTF_8).substringBeforeLast(",\n    {\n      \"id\": \"S9-4c\"") + "\n  ]\n}\n"

    private val rules94c = base + "ui/alert/ComparisonAlertDraftRules.kt"
    private val sheet94c = base + "ui/alert/ComparisonAlertEditorSheet.kt"
    private val s94cChanged = mapOf(
        rules94c to changedEntry("9a9e8f0f8807c7a0c989f4630ca55d67515c30fd08b45dd3587fec5eda91e895", "2a61e8830192b77e699d9d0688150154795e3a53fdadf69fbf6e18c23b01c823"),
        sheet94c to changedEntry("2920fb11ccbbd70cbec0c3d14d17aef07e70572d24fadfc6d155694508cb09b0", "debcd3d6010c015af92f007dc47806f16d602f979e7509c95455164a603faca2"),
    )
    private val expectedS94c get() = JsonObject(mapOf(
        "id" to JsonPrimitive("S9-4c"),
        "source_parent" to JsonPrimitive("67c3bf29f8777c3f8223ac290b83d280bc458045"),
        "approval_record_sha256" to JsonPrimitive(s91Approval),
        "changed" to JsonObject(s94cChanged), "added" to JsonObject(emptyMap())
    ))

    private fun s94bSources(actual: Map<String, ByteArray>): Map<String, ByteArray> {
        val before = actual.toMutableMap()
        before[sheet94c] = actual.getValue(sheet94c).restoreLines {
            replaceLines(195, 210,
                "private fun ComparisonMenu(label: String, enabled: Boolean, options: List<String>, disabled: Int, chosen: String? = null, pick: (Int) -> Unit) {",
                "    var open by remember { mutableStateOf(false) }",
                "    Box {",
                "        TextButton(onClick = { open = true }, enabled = enabled) { Text(label) }",
                "        DropdownMenu(expanded = open && enabled, onDismissRequest = { open = false }) {",
                "            options.forEachIndexed { index, option ->",
                "                DropdownMenuItem(text = { Text(option) }, enabled = index != disabled,",
                "                    modifier = Modifier.semantics { selected = chosen == option },",
                "                    onClick = { open = false; pick(index) })")
            replaceLines(192, 192,
                "    fields.summary?.let { Text(it) }")
            replaceLines(160, 190,
                "    Row(verticalAlignment = Alignment.CenterVertically) {",
                "        Text(\"반복\")",
                "        ComparisonMenu(fields.repeatLabel, enabled, if (unknown) options + fields.repeatLabel else options,",
                "            disabled = if (unknown) options.size else -1, chosen = fields.repeatLabel) { index ->",
                "            change { state, _ -> state.copy(repeatSeconds = RepeatInterval.entries.getOrNull(index - 1)?.seconds) }")
            replaceLines(156, 158,
                "    if (fields.wide) Text(\"비정상 급등락 감지용 넓은 범위(±1000)입니다. 시트를 닫으면 기본(±100)으로 돌아갑니다.\")",
                "    fields.current(quotes).forEach { Text(it) }")
            replaceLines(155, 155,
                "    Row(verticalAlignment = Alignment.CenterVertically) {",
                "        ComparisonStepButton(\"−\", enabled) { n -> change { state, _ -> state.step(-1, n) } }",
                "        Text(fields.fieldText, Modifier.testTag(\"comparison-value\"), color = when {",
                "            fields.signed && fields.threshold > 0 -> PositiveColor",
                "            fields.signed && fields.threshold < 0 -> NegativeColor",
                "            else -> MaterialTheme.colorScheme.onSurface",
                "        })",
                "        ComparisonStepButton(\"＋\", enabled) { n -> change { state, _ -> state.step(1, n) } }",
                "    }")
            replaceLines(126, 153,
                "    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {",
                "        for ((value, label) in listOf(\"gte\" to \"△ 이상\", \"lte\" to \"▽ 이하\")) {",
                "            TextButton(onClick = { change { state, live -> state.condition(value, live) } }, enabled = enabled,",
                "                modifier = Modifier.semantics { selected = fields.operator == value }) { Text(label) }")
            replaceLines(108, 124,
                "            if (fields.wide) Text(\"넓은 범위 ±1000\")",
                "            ComparisonMenu(\"⋮\", enabled, listOf(if (fields.wide) \"넓은 범위 사용 중 (±1000)\" else \"넓은 범위 설정\"),",
                "                disabled = if (fields.wide) 0 else -1) { change { state, live -> state.widen(live) } }")
            replaceLines(103, 107,
                "    Row(verticalAlignment = Alignment.CenterVertically) {",
                "        Text(fields.heading)")
            replaceLines(100, 100,
                "                repeat(5 - chunk.size) { Spacer(Modifier.weight(1f)) }")
            replaceLines(98, 99)
            replaceLines(86, 97,
                "        for (chunk in fields.candidates(right).chunked(5)) {",
                "            Row(Modifier.fillMaxWidth()) {",
                "                for (leg in chunk) {",
                "                    val picked = leg in fields.selection",
                "                    Column(Modifier.weight(1f).testTag(\"comparison-pick-\${leg.first}\").clickable(enabled = enabled) {",
                "                        change { state, live -> state.select(leg, right, live) }",
                "                    }.semantics { selected = picked }.padding(vertical = 8.dp), horizontalAlignment = Alignment.CenterHorizontally) {",
                "                        Text(comparisonName(leg.first), color = if (picked) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface)",
                "                        fields.caption(leg, quotes)?.let { Text(it, style = MaterialTheme.typography.labelSmall) }")
            replaceLines(62, 84,
                "    change: ((ComparisonFields, ComparisonQuotes) -> ComparisonFields) -> Unit) {",
                "    if (!fields.signed) Text(fields.guidance)")
            replaceLines(54, 55,
                "                ComparisonAlertEditorFields(fields, quotes, !pending, change)")
            replaceLines(53, 53,
                "            message?.let { Text(it, Modifier.testTag(\"comparison-message\")) }")
            replaceLines(44, 45)
            replaceLines(31, 32,
                "import com.jay.fxi.ui.theme.NegativeColor",
                "import com.jay.fxi.ui.theme.PositiveColor")
            replaceLines(29, 30)
            replaceLines(21, 28)
            replaceLines(18, 19)
            replaceLines(6, 7)
            replaceLines(2, 5)
        }
        assertEquals(s94bAdded.getValue(sheet94c), PostS6ApprovedDelta.sha(before.getValue(sheet94c)))
        before[rules94c] = actual.getValue(rules94c).restoreLines {
            replaceLines(127, 128,
                "    private fun difference(quotes: ComparisonQuotes): Double? {")
            replaceLines(83, 105)
            replaceLines(45, 52)
        }
        assertEquals(s94bAdded.getValue(rules94c), PostS6ApprovedDelta.sha(before.getValue(rules94c)))
        return before
    }

    @Test fun E94_exactComparisonEditorSuccessor() {
        assertEquals(31, prefix94b().getValue("units").jsonArray.size)
        assertEquals(expectedS94b, prefix94b().getValue("units").jsonArray.last().jsonObject)
        val actual = s94bSources(sources94c)
        val history = (0..29).map { unit(it) }
        for ((path, writer) in mapOf(s92bSection to "S9-3", presenter to "S8-5b", uiState to "S7-E5b3b")) {
            val last = history.last { path in it.getValue("changed").jsonObject || path in it.getValue("added").jsonObject }
            assertEquals(writer, last.str("id"))
            val from = s94bChanged.getValue(path).str("from")
            assertEquals(from, last.getValue("changed").jsonObject.getValue(path).jsonObject.str("to"))
            assertTrue(from in PostS6ApprovedDelta.NO_KRX_REVIEWED)
        }
        for (path in s94bAdded.keys) {
            assertFalse(path in productBase)
            assertTrue(history.none { path in it.getValue("added").jsonObject || path in it.getValue("changed").jsonObject })
        }
        for ((path, digest) in s94bChanged.mapValues { it.value.str("to") } + s94bAdded) {
            assertEquals(digest, PostS6ApprovedDelta.sha(actual.getValue(path)))
            assertFalse(PostS6ApprovedDelta.FORBIDDEN_PREFIXES.any { path.startsWith(it) } || path in PostS6ApprovedDelta.FORBIDDEN_PATHS)
            assertFalse(PostS6ApprovedDelta.CORE_EXCEPTIONS.any { it.unitId == "S9-4b" || (it.path == path &&
                !(path == presenter && it.unitId == "S10-35") &&
                !((path == presenter || path == uiState) && it.unitId == "S10-37") &&
                !((path == presenter || path == uiState || path == s92bSection ||
                    path == base + "ui/alert/ComparisonAlertEditor.kt") && it.unitId == "S10-39") &&
                !(path == s92bSection && it.unitId == "S10-40") &&
                !((path == presenter || path == uiState) && it.unitId == "S10-41") &&
                !(path == s92bSection && it.unitId == "S10-43") &&
                !(path == s92bSection && it.unitId == "S10-44")) })
        }
        assertEquals(prefix94b(), Json.parseToJsonElement(raw94b()))
        val historical = PostS6ApprovedDelta.parse(raw94b().toByteArray(), inventory, s64b, pin94b)
        assertEquals(emptyList<String>(), historical.first)
        assertEquals(emptyList<String>(), PostS6ApprovedDelta.actualErrors(checkNotNull(historical.second), actual))
    }

    @Test fun E95_refusesInvalidComparisonEditorSuccessors() {
        val approved = prefix94b().getValue("units").jsonArray.last().jsonObject
        val changed = approved.getValue("changed").jsonObject
        val added = approved.getValue("added").jsonObject
        val actual = s94bSources(sources94c)
        fun parsed(input: JsonObject) = PostS6ApprovedDelta.parse(input.toString().toByteArray(), inventory, s64b, null)
        fun rejected(unit: JsonObject, vararg messages: String) {
            val (errors, ledger) = parsed(prefix94b(unit))
            assertEquals(messages.toList(), errors)
            assertNull(ledger)
        }
        fun folded(input: JsonObject): PostS6ApprovedDelta.Ledger {
            val (errors, ledger) = parsed(input)
            assertEquals(emptyList<String>(), errors)
            return checkNotNull(ledger)
        }
        fun changedSection(from: String) = approved.with("changed", changed.with(s92bSection,
            changedEntry(from, changed.getValue(s92bSection).jsonObject.str("to"))))
        rejected(changedSection(s92bSectionSha), "from $s92bSection")
        rejected(changedSection(someHash), "from $s92bSection", "krx-before-unreviewed $s92bSection")
        val overlap = approved.with("added", added.with(s92bSection, changed.getValue(s92bSection).jsonObject.getValue("to")))
        rejected(overlap, "overlap [$s92bSection]", "added-existing $s92bSection")
        rejected(overlap.with("changed", JsonObject(changed - s92bSection)), "added-existing $s92bSection")
        val ledger = folded(prefix94b())
        val project = actual.mapValues { PostS6ApprovedDelta.sha(it.value) }
        for (path in changed.keys + added.keys) {
            val isChange = path in changed
            val key = if (isChange) "changed" else "added"
            val entries = approved.getValue(key).jsonObject
            val omitted = approved.with(key, JsonObject(entries - path))
            val shorter = folded(prefix94b(omitted))
            if (isChange) {
                assertEquals(listOf("actual-hash $path"), PostS6ApprovedDelta.actualErrors(shorter, actual))
            } else {
                fun moved(from: String) = omitted.with("changed", changed.with(path, changedEntry(from, s94bAdded.getValue(path))))
                rejected(moved(s92bSectionSha), "changed-missing $path")
                rejected(moved(someHash), "changed-missing $path", "krx-before-unreviewed $path")
                assertFalse(omitted.getValue(key).jsonObject.keys == s94bAdded.keys)
                assertEquals(project[path], PostS6ApprovedDelta.project(project, shorter)[path])
                assertFalse(path in PostS6ApprovedDelta.project(project, ledger))
            }
            val bytes = actual.getValue(path)
            assertEquals(listOf("missing $path"), PostS6ApprovedDelta.actualErrors(ledger, actual - path))
            assertEquals(listOf("actual-hash $path"), PostS6ApprovedDelta.actualErrors(ledger, actual + (path to (bytes + byteArrayOf(32)))))
            val injected = bytes + "\nprivate const val probe = \"KRX\"\n".toByteArray()
            val sha = JsonPrimitive(PostS6ApprovedDelta.sha(injected))
            val entry = if (isChange) entries.getValue(path).jsonObject.with("to", sha) else sha
            val matching = folded(prefix94b(approved.with(key, entries.with(path, entry))))
            assertEquals(listOf("krx-reference $path"), PostS6ApprovedDelta.actualErrors(matching, actual + (path to injected)))
        }
        val prefix = withUnits(*(0..29).map { unit(it) }.toTypedArray())
        assertEquals(s94bChanged.keys.map { "actual-hash $it" }.sorted(), PostS6ApprovedDelta.actualErrors(folded(prefix), actual).sorted())
        val forbidden = base + "data/entitlements/S94bProbe.kt"
        fun extra(path: String) = approved.with("added", added.with(path, JsonPrimitive(someHash)))
        rejected(extra(forbidden), "forbidden $forbidden")
        rejected(extra(activity), "forbidden $activity", "added-existing $activity")
        val rawText = raw94b()
        val key = JsonPrimitive(s94bAdded.keys.first()).toString()
        val index = rawText.lastIndexOf(key)
        val duplicate = rawText.replaceRange(index, index, "$key:\"$someHash\",")
        val duplicateResult = PostS6ApprovedDelta.parse(duplicate.toByteArray(), inventory, s64b, null)
        assertEquals(listOf("duplicate-key ${s94bAdded.keys.first()}"), duplicateResult.first)
        assertNull(duplicateResult.second)
        val pin = PostS6ApprovedDelta.sha(prefix94b().toString().toByteArray())
        for (other in listOf(extra(base + "ui/alert/S94bProbe.kt"), approved.with("source_parent", JsonPrimitive(s91Parent)),
            approved.with("approval_record_sha256", JsonPrimitive(someHash)))) {
            val input = prefix94b(other)
            folded(input)
            assertFalse(expectedS94b == other)
            assertEquals(listOf("approval-pin"), errors(input, pin))
        }
        val spaced = rawText + " "
        assertEquals(listOf("approval-pin"), errorsRaw(spaced, pin94b))
    }

    @Test fun E96_exactComparisonFieldsSuccessor() {
        assertEquals(32, json94c.getValue("units").jsonArray.size)
        assertEquals(expectedS94b, unit(30))
        val actualUnit = unit(31)
        assertEquals(expectedS94c, actualUnit)
        val actual = sources94c
        for ((path, link) in s94cChanged) {
            assertEquals(link.str("from"), unit(30).getValue("added").jsonObject.str(path))
            assertTrue(link.str("from") in PostS6ApprovedDelta.NO_KRX_REVIEWED)
            assertEquals(link.str("to"), PostS6ApprovedDelta.sha(actual.getValue(path)))
            assertFalse(path in PostS6ApprovedDelta.FORBIDDEN_PATHS || PostS6ApprovedDelta.FORBIDDEN_PREFIXES.any { path.startsWith(it) })
            assertTrue(PostS6ApprovedDelta.CORE_EXCEPTIONS.none { it.path == path || it.unitId == "S9-4c" })
        }
        assertEquals(pin94c, PostS6ApprovedDelta.sha(raw94c))
        assertEquals(emptyList<String>(), PostS6ApprovedDelta.actualErrors(ledger94c, actual))
    }

    @Test fun E97_refusesInvalidComparisonFieldsSuccessors() {
        val approved = unit(31)
        val actual = sources94c
        val changed = approved.getValue("changed").jsonObject
        val ledger = ledger94c
        fun input(other: JsonObject) = withUnitAt(31, other)
        fun rejected(text: String, vararg expected: String, pin: String? = null) {
            val (found, folded) = PostS6ApprovedDelta.parse(text.toByteArray(), inventory, s64b, pin)
            assertEquals(expected.toList(), found)
            assertNull(folded)
        }
        fun folded(input: JsonObject): PostS6ApprovedDelta.Ledger {
            val (found, parsed) = PostS6ApprovedDelta.parse(input.toString().toByteArray(), inventory, s64b, null)
            assertEquals(emptyList<String>(), found)
            return checkNotNull(parsed)
        }
        for ((path, entry) in changed) {
            val link = entry.jsonObject
            fun change(field: String, value: String) = input(approved.with("changed",
                changed.with(path, link.with(field, JsonPrimitive(value)))))
            rejected(change("from", s92bSectionSha).toString(), "from $path")
            rejected(change("from", someHash).toString(), "from $path", "krx-before-unreviewed $path")
            val overlap = approved.with("added", JsonObject(mapOf(path to link.getValue("to"))))
            rejected(input(overlap).toString(), "overlap [$path]", "added-existing $path")
            val remaining = JsonObject(changed - path)
            rejected(input(overlap.with("changed", remaining)).toString(), "added-existing $path")
            val omitted = folded(input(approved.with("changed", remaining)))
            assertEquals(listOf("actual-hash $path"), PostS6ApprovedDelta.actualErrors(omitted, actual))
            assertEquals(listOf("missing $path"), PostS6ApprovedDelta.actualErrors(ledger, actual - path))
            val bytes = actual.getValue(path)
            assertEquals(listOf("actual-hash $path"), PostS6ApprovedDelta.actualErrors(ledger, actual + (path to (bytes + byteArrayOf(32)))))
            for (probe in listOf("val KRX = 1", "val probe = \"KRX\"")) {
                val mixed = bytes + "\nprivate $probe\n".toByteArray()
                val matching = folded(change("to", PostS6ApprovedDelta.sha(mixed)))
                assertEquals(listOf("krx-reference $path"), PostS6ApprovedDelta.actualErrors(matching, actual + (path to mixed)))
            }
            val key = JsonPrimitive(path).toString()
            val rawText = raw94c.toString(Charsets.UTF_8)
            val index = rawText.lastIndexOf(key)
            assertTrue(index > rawText.indexOf("\"S9-4c\""))
            rejected(rawText.replaceRange(index, index, "$key:{},"), "duplicate-key $path")
        }
        assertEquals(changed.keys.map { "actual-hash $it" }.sorted(),
            PostS6ApprovedDelta.actualErrors(folded(prefix94b()), actual).sorted())
        val forbidden = base + "data/entitlements/S94cProbe.kt"
        fun extra(path: String) = approved.with("added", JsonObject(mapOf(path to JsonPrimitive(someHash))))
        rejected(input(extra(forbidden)).toString(), "forbidden $forbidden")
        val rawText = raw94c.toString(Charsets.UTF_8)
        val start = rawText.lastIndexOf("\"id\": \"S9-4c\"")
        assertTrue(start >= 0)
        val tail = rawText.substring(start)
        val extraPath = base + "ui/alert/S94cProbe.kt"
        for ((other, altered) in listOf(
            approved.with("source_parent", JsonPrimitive(s91Parent)) to tail.replace(approved.str("source_parent"), s91Parent),
            approved.with("approval_record_sha256", JsonPrimitive(someHash)) to tail.replace(s91Approval, someHash),
            extra(extraPath) to tail.replace("\"added\": {}", "\"added\": {\"$extraPath\":\"$someHash\"}"))) {
            val candidate = rawText.take(start) + altered
            assertEquals(input(other), Json.parseToJsonElement(candidate))
            folded(input(other))
            assertFalse(expectedS94c == other)
            rejected(candidate, "approval-pin", pin = pin94c)
        }
        rejected(raw94c.toString(Charsets.UTF_8) + " ", "approval-pin", pin = pin94c)
    }

    private val pin95 = "ea125c8abd3fd05687665babde695af81ca97f9e7576603af14275f3feae1efa"
    private val raw95 by lazy {
        (raw96.toString(Charsets.UTF_8).substringBeforeLast(",\n    {\n      \"id\": \"S9-6\"") + "\n  ]\n}\n").toByteArray()
            .also { assertEquals(pin95, PostS6ApprovedDelta.sha(it)) }
    }
    private val json95 by lazy { Json.parseToJsonElement(raw95.toString(Charsets.UTF_8)).jsonObject }
    private val ledger95 by lazy { checkNotNull(PostS6ApprovedDelta.parse(raw95, inventory, s64b, pin95).second) }

    private val pin94c = "37d9695ccd118eb4b652108d7a2e3e09951ae37e474b5b60985bdf756a895eeb"
    private val raw94c by lazy {
        (raw95.toString(Charsets.UTF_8).substringBeforeLast(",\n    {\n      \"id\": \"S9-5\"") + "\n  ]\n}\n").toByteArray()
            .also { assertEquals(pin94c, PostS6ApprovedDelta.sha(it)) }
    }
    private val json94c by lazy { Json.parseToJsonElement(raw94c.toString(Charsets.UTF_8)).jsonObject }
    private val ledger94c by lazy { checkNotNull(PostS6ApprovedDelta.parse(raw94c, inventory, s64b, pin94c).second) }

    private val s95Changed get() = mapOf(
        messaging to changedEntry("3ab46e30fff43339bd09c4a5cde8fc0c0d429cfde93065d9fa086ac07a0a575a", "12c554dfd36ef3daf44886f5db88113b18d0bd207d21a45084471720d148c058"),
        activity to changedEntry("3328908334f4388686891812483df4fe7ba3d043aa7b6f969850c6d670230de5", "17bcaee7748430831b3d4f9e3962bb131444d2c56f7831b80d9117cfa16fb9fb"),
        registry to changedEntry("725efe217ce9592a34dff062aee6ee6861d06cb5cff4451b03727798ba73d41e", "78e003910ff65d0428a8a6ab511f4affcb722432bd2493ffe141a2500f2f9a18"),
        s92aOwner to changedEntry("ad409a548f678d3eca93bf250f49a6b3ae8831d25e22fa224bf619cc5c560d31", "84ef50acffc7f83ed7198a64add70c24324736bb6d393c72dbb4cc951d1f9eb5")
    )
    private val sources94c by lazy {
        val files = sources95.toMutableMap()
        fun restore(path: String, vararg substitutions: Pair<String, String>) {
            var text = files.getValue(path).toString(Charsets.UTF_8)
            for ((current, previous) in substitutions) {
                val offset = text.indexOf(current)
                assertTrue("unique S9-5 successor at $path", offset >= 0 && offset == text.lastIndexOf(current))
                text = text.replaceRange(offset, offset + current.length, previous)
            }
            files[path] = text.toByteArray().also {
                assertEquals(s95Changed.getValue(path).str("from"), PostS6ApprovedDelta.sha(it))
            }
        }
        restore(messaging,
            """
                |        } else if (type == AlertFamilyRefresherRegistry.COMPARISON_ALERT) {
                |            for (key in AlertFamilyRefresherRegistry.COMPARISON_PAIR_KEYS) {
                |                message.data[key]?.let { intent.putExtra(key, it) }
                |            }
                |
            """.trimMargin() to "",
            """
                |        if (message.data["type"] == AlertFamilyRefresherRegistry.COMPARISON_ALERT ||
                |            message.data["notification_type"] == AlertFamilyRefresherRegistry.COMPARISON_ALERT) {
                |            if (shouldStartAppOwnedServices(ReleaseAdmission.isOpen, BuildConfig.BENCHMARK_NO_DATA_MODE)) {
                |                AlertFamilyRefresherRegistry.deliverComparisonPush(message.data, { alertFamiliesProvider.get() }) { admitted ->
                |                    showAlertNotification(message, AlertFamilyRefresherRegistry.COMPARISON_ALERT, admitted)
                |                }
                |            }
                |            return
                |        }
                |
            """.trimMargin() to ""
        )
        restore(activity,
            """
                |        if (AlertFamilyRefresherRegistry.consumeComparisonTap(
                |                AndroidAlertTapExtras(intent),
                |                shouldStartAppOwnedServices(ReleaseAdmission.isOpen, BuildConfig.BENCHMARK_NO_DATA_MODE)
                |            ) { alertFamiliesProvider.get() }) return null
                |
            """.trimMargin() to ""
        )
        restore(registry,
            """
                |        const val COMPARISON_ALERT = "comparison_alert"
                |        val COMPARISON_PAIR_KEYS = listOf("tab", "diff_type", "left_source", "left_asset", "right_source", "right_asset")
                |
                |        private fun comparisonPair(field: (String) -> String?): ComparisonAlertPair? {
                |            val tab = field("tab") ?: return null
                |            val kind = field("diff_type") ?: return null
                |            val left = (field("left_source") ?: return null) to (field("left_asset") ?: return null)
                |            val right = (field("right_source") ?: return null) to (field("right_asset") ?: return null)
                |            return ComparisonAlertPair(tab, kind, left, right).takeIf { it.supported() }
                |        }
                |
                |        fun deliverComparisonPush(
                |            data: Map<String, String>, resolve: () -> AlertFamilyRefresherRegistry, publish: (() -> Boolean) -> Unit
                |        ) {
                |            if (data["type"] != COMPARISON_ALERT || data["notification_type"]?.let { it != COMPARISON_ALERT } == true) return
                |            val pair = comparisonPair(data::get) ?: return
                |            try {
                |                resolve().deliverComparison(pair, data["setting_id"]?.toIntOrNull(), data["is_repeat"], publish)
                |            } catch (failure: Exception) {
                |                Log.w(TAG, "comparison alert delivery failed")
                |            }
                |        }
                |
                |        fun consumeComparisonTap(extras: AlertTapExtras, gateOpen: Boolean, resolve: () -> AlertFamilyRefresherRegistry): Boolean {
                |            fun string(key: String) = if (extras.kind(key) == AlertTapExtraKind.STRING) extras.readString(key) else null
                |            val custom = string(AlertTapCodec.CUSTOM_TYPE)
                |            val server = string(AlertTapCodec.SERVER_TYPE)
                |            if (custom != COMPARISON_ALERT && server != COMPARISON_ALERT) return false
                |            val idKey = AlertTapCodec.CUSTOM_ID
                |            val pair: ComparisonAlertPair
                |            val id: Int?
                |            val repeat: String?
                |            try {
                |                if (!gateOpen) return true
                |                if (extras.kind(AlertTapCodec.CUSTOM_TYPE) != AlertTapExtraKind.MISSING && custom != COMPARISON_ALERT) return true
                |                if (extras.kind(AlertTapCodec.SERVER_TYPE) != AlertTapExtraKind.MISSING && server != COMPARISON_ALERT) return true
                |                pair = comparisonPair(::string) ?: return true
                |                id = when (extras.kind(idKey)) {
                |                    AlertTapExtraKind.MISSING -> null
                |                    AlertTapExtraKind.INT -> if (custom != null) extras.readInt(idKey, -1) else return true
                |                    AlertTapExtraKind.STRING -> if (server != null) string(idKey)?.toIntOrNull() else return true
                |                    else -> return true
                |                }
                |                repeat = string("is_repeat")
                |            } finally {
                |                for (key in COMPARISON_PAIR_KEYS + listOf(AlertTapCodec.CUSTOM_TYPE, AlertTapCodec.SERVER_TYPE,
                |                        idKey, "is_repeat", "source", "asset", "title", "body", "left_rate", "right_rate",
                |                        "left_observed_at", "right_observed_at", "threshold", "operator", "spread")) extras.remove(key)
                |            }
                |            try {
                |                resolve().deliverComparison(pair, id, repeat, null)
                |            } catch (failure: Exception) {
                |                Log.w(TAG, "comparison alert tap delivery failed")
                |            }
                |            return true
                |        }
                |
            """.trimMargin() to "",
            """
                |    private fun deliverComparison(pair: ComparisonAlertPair, id: Int?, repeat: String?, publish: ((() -> Boolean) -> Unit)?) {
                |        if (!pair.supported()) return
                |        val use = captureSourceUse() ?: return
                |        val deliver: () -> Unit = action@{
                |            try {
                |                val owner = adapters.filterIsInstance<ComparisonAlertSettingsOwner>().singleOrNull() ?: return@action
                |                if (publish != null && foreground != true) return@action
                |                if (!owner.onComparisonDelivery(pair, id, repeat, use)) return@action
                |                if (publish != null && owner.admitsDelivery(use)) publish { foreground == true && owner.admitsDelivery(use) }
                |            } catch (failure: Exception) {
                |                reportFailure()
                |            }
                |        }
                |        if (publish == null) deliver() else postToMain(deliver)
                |    }
                |
                |
            """.trimMargin() to ""
        )
        restore(s92aOwner,
            """
                |                val ticket = liveDelivery()
                |                if (ticket == null && !chain.ordinary) return
                |                val requestUse = ticket?.use ?: use
                |                val send = { guard() && access.admits(requestUse) }
                |                val revision = writeRevision
                |                val bound = fetch(requestUse, send)
                |                chain.fetching = false
                |                if (revision != writeRevision || !current(chain) || !send()) return
                |                val result = bound.fold({ Result.success(it) }, { Result.failure(it) })
                |                val failure = result.exceptionOrNull()
                |                if (failure == null) {
                |                    if (pendingDelivery !== ticket) {
                |                        attempt = 0
                |                        continue
                |                    }
                |                    val rows = result.getOrThrow()
                |                    pendingDelivery = null
                |                    val adopted = ComparisonAlertRowPolicy.adopt(use.identity.uid, rows)
                |                    commitRows(use.identity, adopted)
                |                    if (!chain.dirty) return
                |                    attempt = 0
                |                } else {
                |                    when (val decision = policy.decide(classify(failure), attempt, jitter)) {
                |                        AlertRetryDecision.Silent, is AlertRetryDecision.Terminal -> {
                |                            if (pendingDelivery !== ticket) { attempt = 0; continue }   // S86_J5b parity: the later event keeps its own GET
                |                            pendingDelivery = null
                |                            if (decision is AlertRetryDecision.Terminal) show(AlertLoadPhase.TerminalError(decision.failure))
                |                            return
                |                        }
                |                        is AlertRetryDecision.Retry -> {
                |                            show(AlertLoadPhase.Retrying)
                |                            attempt++
                |                            sleep(decision.delayMillis)   // the next attempt absorbs the newer ticket
                |
            """.trimMargin() to """
                |                val revision = writeRevision
                |                val bound = fetch(use, guard)
                |                chain.fetching = false
                |                if (revision != writeRevision || !current(chain) || !guard()) return
                |                val result = bound.fold({ Result.success(it) }, { Result.failure(it) })
                |                val failure = result.exceptionOrNull()
                |                if (failure == null) {
                |                    val rows = result.getOrThrow()
                |                    val adopted = ComparisonAlertRowPolicy.adopt(use.identity.uid, rows)
                |                    commitRows(use.identity, adopted)
                |                    if (!chain.dirty) return
                |                    attempt = 0
                |                } else {
                |                    when (val decision = policy.decide(classify(failure), attempt, jitter)) {
                |                        AlertRetryDecision.Silent -> return
                |                        is AlertRetryDecision.Terminal -> {
                |                            show(AlertLoadPhase.TerminalError(decision.failure))
                |                            return
                |                        }
                |                        is AlertRetryDecision.Retry -> {
                |                            show(AlertLoadPhase.Retrying)
                |                            attempt++
                |                            sleep(decision.delayMillis)
                |
            """.trimMargin(),
            """
                |                if (force || !hasSnapshot(identity)) chain.ordinary = true
                |                if (force && chain.fetching) chain.dirty = true
                |                return
                |            }
                |        }
                |        val ticket = liveDelivery()
                |        val ordinary = force || !hasSnapshot(identity)
                |        if (!ordinary && ticket == null) return
                |        val use = ticket?.use ?: access.acquire()?.takeIf { it.identity == identity }
                |        startChain(identity, use, ordinary)
                |    }
                |
                |    private fun startChain(identity: AuthIdentityFence, use: AlertSettingsUse?, ordinary: Boolean) {
                |        val next = Chain(generation, identity, use)
                |        next.ordinary = ordinary
                |
            """.trimMargin() to """
                |                if (force && chain.fetching) chain.dirty = true
                |                return
                |            }
                |        }
                |        if (!force && hasSnapshot(identity)) return
                |        val use = access.acquire()?.takeIf { it.identity == identity }
                |        val next = Chain(generation, identity, use)
                |
            """.trimMargin(),
            "        liveDelivery()\n        abandon()\n        show(AlertLoadPhase.Idle)\n        resumeDelivery()\n" to "        abandon()\n        show(AlertLoadPhase.Idle)\n",
            """
                |    fun admitsDelivery(use: AlertSettingsUse) = access.admits(use)
                |
                |    fun onComparisonDelivery(pair: ComparisonAlertPair, id: Int?, repeat: String?, use: AlertSettingsUse): Boolean {
                |        if (!pair.supported() || !access.admits(use)) return false
                |        updateSession()
                |        if (session != use.identity || !access.admits(use)) return false
                |        val rows = confirmed?.rows
                |        if (repeat == "false" && id != null && rows != null && state.value.identity == use.identity &&
                |            writes.none { it.change.id == id || it.newId == id }) {
                |            val hit = rows.indexOfFirst { it.userId == use.identity.uid && it.id == id && pair.matches(it.pair()) }
                |            if (hit >= 0 && access.admits(use)) {
                |                val next = rows.toMutableList()
                |                next[hit] = next[hit].copy(triggered = true, isEnabled = false)
                |                commitRows(use.identity, ComparisonAlertRowPolicy.Adopted(next))
                |            }
                |        }
                |        if (!access.admits(use)) return false
                |        pendingDelivery = DeliveryRead(use)
                |        resumeDelivery()
                |        return true
                |    }
                |
                |    private fun liveDelivery(): DeliveryRead? {
                |        val ticket = pendingDelivery ?: return null
                |        if (access.admits(ticket.use)) return ticket
                |        pendingDelivery = null
                |        return null
                |    }
                |
                |    private fun resumeDelivery() {
                |        val ticket = liveDelivery() ?: return
                |        if (!foreground || writes.isNotEmpty()) return
                |        val chain = active
                |        if (chain == null || chain.use?.let { !access.admits(it) } == true) {
                |            if (chain != null) retireChain()
                |            startChain(ticket.use.identity, ticket.use, ordinary = false)
                |        } else if (chain.use == null) {
                |            chain.use = ticket.use
                |            chain.hints.trySend(Unit)
                |        }
                |    }
                |
                |    override fun onSync() = authoritative()
                |    fun ensure() = demand(force = false)
                |    fun authoritative() = demand(force = true)
                |    fun manual() = authoritative()
                |
                |    fun reset() {
                |        pendingDelivery = null
                |
            """.trimMargin() to """
                |    override fun onSync() = authoritative()
                |    fun ensure() = demand(force = false)
                |    fun authoritative() = demand(force = true)
                |    fun manual() = authoritative()
                |
                |    fun reset() {
                |
            """.trimMargin(),
            "        var ordinary = true\n" to "",
            "        } else resumeDelivery()\n" to "        }\n",
            "            if (active?.ordinary == true) readOwed = true\n" to "            readOwed = true\n",
            "    private class DeliveryRead(val use: AlertSettingsUse)\n    private var pendingDelivery: DeliveryRead? = null\n" to ""
        )
        assertEquals(emptyList<String>(), PostS6ApprovedDelta.actualErrors(ledger94c, files))
        files
    }

    private val decisionPin = "68b080a31e1bd19ab399f2eaa33e094bf21555860ee89cd92f0b9d26049be8cf"
    private fun decisionMatches(bytes: ByteArray?): Boolean {
        if (bytes == null || PostS6ApprovedDelta.sha(bytes) != decisionPin) return false
        val text = bytes.toString(Charsets.UTF_8)
        val cores = PostS6ApprovedDelta.CORE_EXCEPTIONS.filter { it.unitId == "S9-5" }
        return text.contains("## 3. 결정: A") && cores.size == 2 && cores.all { core ->
            core.sourceParent == "bf98a3c7ecd6db981885f73632d222eadb75e565" && text.contains("기준 parent는 "+core.sourceParent) &&
                core.approvalRecordSha256 == s91Approval && text.contains(
                    "| `"+core.path.removePrefix(base)+"` | " + (if (core.path == messaging) "F1·F2" else "M1") +
                        ". CoreException | "+core.from+" | "+core.to+" | "+core.krxLinesSha256+" |")
        } && text.contains("후임 89266e5fea2e4994d71b86ce7735e8193837ec486779b1ef5687bc87d7796c9b(1644 B)")
    }

    private fun decisionBytes() = javaClass.getResourceAsStream("/krx/post_s6/s95_protected_decision.md")?.use { it.readBytes() }

    @Test fun S95_F01_exactBytes() {
        S6Krx3cOffContractTest().verifyO04sBytes()
        assertEquals(emptyList<String>(),PostS6ApprovedDelta.actualErrors(ledger95,sources95))
        assertEquals(33, json95.getValue("units").jsonArray.size)
        assertEquals("S9-4c", unit95(31).str("id"))
        assertEquals(JsonObject(mapOf("id" to JsonPrimitive("S9-5"), "source_parent" to JsonPrimitive("bf98a3c7ecd6db981885f73632d222eadb75e565"),
            "approval_record_sha256" to JsonPrimitive(s91Approval), "changed" to JsonObject(s95Changed),
            "added" to JsonObject(emptyMap()))), unit95(32))
        assertTrue("S9-5 protected decision", decisionMatches(decisionBytes()))
        assertEquals(emptyList<String>(), PostS6ApprovedDelta.actualErrors(ledger94c, sources94c))
        val cores = PostS6ApprovedDelta.CORE_EXCEPTIONS.filter { it.unitId == "S9-5" }
        assertEquals(listOf(messaging, activity), cores.map { it.path })
        for (core in cores) {
            assertEquals(s95Changed.getValue(core.path), changedEntry(core.from, core.to))
            assertEquals(core.krxLinesSha256, PostS6ApprovedDelta.krxLinesSha256(sourcesS1037.getValue(core.path).toString(Charsets.UTF_8)))
        }
    }

    @Test fun S95_F02_rejectMutations() {
        S6Krx3cOffContractTest().verifyO04sNegativeControls()
        val shell = S6Krx3cShellSourceContract.load()
        val servicePath = "service/FXiMessagingService.kt"
        val source = shell.getValue(servicePath)
        val copier = "AlertTapEntry.copyForegroundClassification(message.data, AndroidAlertTapExtras(intent))"
        assertEquals(1, Regex(Regex.escape(copier)).findAll(source).count())
        val detached = source.replace(copier, "Unit")
        for (anchor in listOf("val intent = Intent(this,", "val notification = NotificationCompat.Builder(")) {
            assertEquals(1, Regex(Regex.escape(anchor)).findAll(detached).count())
            val moved = detached.replace(anchor, "$copier\n        $anchor")
            assertTrue("FCM copier after original builder before PendingIntent" in
                S6Krx3cShellSourceContract.wiring(shell + (servicePath to moved)))
        }
        val bytes = checkNotNull(decisionBytes())
        assertFalse(decisionMatches(null))
        assertFalse(decisionMatches(bytes + byteArrayOf(32)))
        assertFalse(decisionMatches(bytes.toString(Charsets.UTF_8).replace("## 3. 결정: A", "## 3. 결정: B").toByteArray()))
        assertEquals(listOf("approval-pin"), errorsRaw(raw95.toString(Charsets.UTF_8) + " ", pin95))
        val actual = sources95
        val ledger = ledger95
        val approved = unit95(32)
        fun candidate(last: JsonObject) = withUnits(*((0..31).map { unit95(it) } + last).toTypedArray())
        for (field in listOf("id", "source_parent", "approval_record_sha256")) {
            val other = approved.with(field, JsonPrimitive(when (field) {
                "id" -> "S9-other"
                "source_parent" -> s91Parent
                else -> someHash
            }))
            for (path in listOf(messaging, activity)) assertTrue("forbidden $path" in errors(candidate(other)))
        }
        for ((path, link) in s95Changed) {
            val altered = actual.getValue(path) + byteArrayOf(32)
            assertEquals(listOf("actual-hash $path"), PostS6ApprovedDelta.actualErrors(ledger, actual + (path to altered)))
            val changed = approved.getValue("changed").jsonObject
            fun change(field: String, hash: String) = candidate(approved.with("changed", changed.with(path, link.with(field, JsonPrimitive(hash)))))
            assertTrue("from $path" in errors(change("from", someHash)))
            val omitted = candidate(approved.with("changed", JsonObject(changed - path)))
            val previous = checkNotNull(PostS6ApprovedDelta.parse(omitted.toString().toByteArray(), inventory, s64b, null).second)
            assertEquals(listOf("actual-hash $path"), PostS6ApprovedDelta.actualErrors(previous, actual))
            if (path in listOf(messaging, activity)) assertTrue("forbidden $path" in errors(change("to", someHash)))
            else {
                val mixed = actual.getValue(path) + "\nval KRX = 1\n".toByteArray()
                val matching = change("to", PostS6ApprovedDelta.sha(mixed))
                val parsed = checkNotNull(PostS6ApprovedDelta.parse(matching.toString().toByteArray(), inventory, s64b, null).second)
                assertEquals(listOf("krx-reference $path"), PostS6ApprovedDelta.actualErrors(parsed, actual + (path to mixed)))
            }
        }
    }

    private fun unit95(index: Int) = json95.getValue("units").jsonArray[index].jsonObject
    private val s96Changed get() = mapOf(
        base + "ui/free/FreeSnapshotScreen.kt" to changedEntry("8fa175579559f8132f7a7ed82cfed5987dd5c1422429a4b19b8a2d6856dddb93", "45df86ccc37fb7892c39de8b6aef220056a1d0a4c59bad3d73e14ace0d38af9a"),
        base + "ui/free/FreeSnapshotUiState.kt" to changedEntry("f79454aa0551794e89d2443500bd554695c0aecc319735a4816007e19b91ebf0", "39c5d0fc3262cfeef349ca857c46ab5ac931cff3505ce56cb4763fa447d92543")
    )
    private val s96Added get() = mapOf(
        base + "ui/free/FreeComparisonAlertPreviewQuotes.kt" to "da1a5226d0b8eea796678c715d00440fa0d86e0b18d3621e3af29345f00730ed",
        base + "ui/free/FreeComparisonAlertPreviewSession.kt" to "f16ae86bd4d238ca4539b8b6113e2e25f71992cf12a2d2adf365319fd5b0317e",
        base + "ui/free/FreeComparisonAlertPreviewSection.kt" to "42c1d4104b1ee68ab016398174c34c4f55ebc724f687f1b662c880365bfc3d08",
        base + "ui/free/FreeComparisonAlertPreviewSheet.kt" to "4ead13bde9dd321fc5555c4c3ec910945e57267be81fca6f42997c8265eeeb5c"
    )

    private val expectedS96 get() = JsonObject(mapOf("id" to JsonPrimitive("S9-6"),
        "source_parent" to JsonPrimitive("de83d86ace6becdcac39d1d553c2060531eca1e8"), "approval_record_sha256" to JsonPrimitive(s91Approval),
        "changed" to JsonObject(s96Changed), "added" to JsonObject(s96Added.mapValues { JsonPrimitive(it.value) })))

    private val sources95 by lazy {
        val files = sources96.toMutableMap()
        for ((path, digest) in s96Added) assertEquals(digest, PostS6ApprovedDelta.sha(files.remove(path)!!))
        fun restore(path: String, vararg edits: Pair<String,String>) {
            var text = files.getValue(path).toString(Charsets.UTF_8)
            assertEquals(s96Changed.getValue(path).str("to"), PostS6ApprovedDelta.sha(text.toByteArray()))
            for ((after,before) in edits) {
                val index = text.indexOf(after)
                assertTrue("unique successor $path", index >= 0 && text.lastIndexOf(after) == index)
                text = text.replaceRange(index,index + after.length,before)
            }
            files[path] = text.toByteArray().also { assertEquals(s96Changed.getValue(path).str("from"), PostS6ApprovedDelta.sha(it)) }
        }
        restore(base + "ui/free/FreeSnapshotScreen.kt",
            "            FreeSourceAlertPreviewHost(uid = state.uid, activeTab = selected, onSubscribe = onSubscribe) { openSourcePreview ->\n                FreeComparisonAlertPreviewHost(uid = state.uid, activeTab = selected, onSubscribe = onSubscribe) { openComparisonPreview ->\n                    FreeSnapshotTabs(selected, state, pageState, onSelectTab, onSelectPeriod, onToggleSeries,\n                        onApplyRowPreference, onExpand = { fullscreen = true }, onSubscribe = onSubscribe,\n                        onOpenComparisonPreview = openComparisonPreview,\n                        onOpenSourcePreview = openSourcePreview, onOpenPreview = openPreview,\n                        onPage = hooks::onPage)\n                }\n            }\n" to "            FreeSourceAlertPreviewHost(uid = state.uid, activeTab = selected, onSubscribe = onSubscribe) { openSourcePreview ->\n                FreeSnapshotTabs(selected, state, pageState, onSelectTab, onSelectPeriod, onToggleSeries,\n                    onApplyRowPreference, onExpand = { fullscreen = true }, onSubscribe = onSubscribe,\n                    onOpenSourcePreview = openSourcePreview, onOpenPreview = openPreview,\n                    onPage = hooks::onPage)\n            }\n",
            "    onSubscribe: () -> Unit,\n    onOpenComparisonPreview: FreeComparisonAlertPreviewOpener,\n    onOpenSourcePreview: FreeSourceAlertPreviewOpener,\n" to "    onSubscribe: () -> Unit,\n    onOpenSourcePreview: FreeSourceAlertPreviewOpener,\n",
            "                onSubscribe = onSubscribe,\n                onOpenComparisonPreview = { kind -> if (tab == selected) onOpenComparisonPreview.open(tab, kind, state.comparisonPreviewQuotes, state.comparisonPreviewAsOf) },\n                onOpenSourcePreview = { if (tab == selected) onOpenSourcePreview.open(tab, state.sourcePreviewQuotes, state.sourcePreviewAsOf) },\n" to "                onSubscribe = onSubscribe,\n                onOpenSourcePreview = { if (tab == selected) onOpenSourcePreview.open(tab, state.sourcePreviewQuotes, state.sourcePreviewAsOf) },\n",
            "    onSubscribe: () -> Unit,\n    onOpenComparisonPreview: (String) -> Unit,\n    onOpenSourcePreview: () -> Unit,\n" to "    onSubscribe: () -> Unit,\n    onOpenSourcePreview: () -> Unit,\n",
            "    // fact about this screen being on screen, not about the user's data.\n    var comparisonExpanded by remember { mutableStateOf(false) }\n    var kimchiExpanded by remember { mutableStateOf(false) }\n    var editing by rememberSaveable { mutableStateOf<RateRowList?>(null) }\n" to "    // fact about this screen being on screen, not about the user's data.\n    var editing by rememberSaveable { mutableStateOf<RateRowList?>(null) }\n",
            "            item { FreeBankAlertPreviewSection(expanded = previewExpanded, onToggle = { previewExpanded = !previewExpanded }, onOpen = onOpenPreview) }\n            item { FreeComparisonAlertPreviewSection(tab = tab, kind = COMPARISON_PREVIEW_ABSOLUTE, expanded = comparisonExpanded, onToggle = { comparisonExpanded = !comparisonExpanded }, onOpen = onOpenComparisonPreview) }\n        }\n" to "            item { FreeBankAlertPreviewSection(expanded = previewExpanded, onToggle = { previewExpanded = !previewExpanded }, onOpen = onOpenPreview) }\n        }\n",
            "            item { FreeSourceAlertPreviewSection(expanded = sourcePreviewExpanded, onToggle = { sourcePreviewExpanded = !sourcePreviewExpanded }, onOpen = onOpenSourcePreview) }\n            item { FreeComparisonAlertPreviewSection(tab = tab, kind = COMPARISON_PREVIEW_SIGNED, expanded = kimchiExpanded, onToggle = { kimchiExpanded = !kimchiExpanded }, onOpen = onOpenComparisonPreview) }\n            item { FreeComparisonAlertPreviewSection(tab = tab, kind = COMPARISON_PREVIEW_ABSOLUTE, expanded = comparisonExpanded, onToggle = { comparisonExpanded = !comparisonExpanded }, onOpen = onOpenComparisonPreview) }\n        }\n" to "            item { FreeSourceAlertPreviewSection(expanded = sourcePreviewExpanded, onToggle = { sourcePreviewExpanded = !sourcePreviewExpanded }, onOpen = onOpenSourcePreview) }\n        }\n"
        )
        restore(base + "ui/free/FreeSnapshotUiState.kt",
            "    /** The as_of of the snapshot [sourcePreviewQuotes] came from, kept with it even when no exchange in it is allowed. */\n    val sourcePreviewAsOf: Instant? = null,\n    val comparisonPreviewQuotes: Map<Pair<String, String>, Double> = emptyMap(),\n    val comparisonPreviewAsOf: Instant? = null\n) {\n" to "    /** The as_of of the snapshot [sourcePreviewQuotes] came from, kept with it even when no exchange in it is allowed. */\n    val sourcePreviewAsOf: Instant? = null\n) {\n",
            "            val tether = (entry.snapshot.rate as? FreeRate.Grouped)?.takeIf { tab == FreeTab.TETHER }\n            val comparison = comparisonPreviewBasis(tab, entry.snapshot.rate, entry.snapshot.asOf)\n            return state.copy(\n                comparisonPreviewQuotes = comparison.first,\n                comparisonPreviewAsOf = comparison.second,\n                rateSections = sections(entry.snapshot.rate, rowPreferences),\n" to "            val tether = (entry.snapshot.rate as? FreeRate.Grouped)?.takeIf { tab == FreeTab.TETHER }\n            return state.copy(\n                rateSections = sections(entry.snapshot.rate, rowPreferences),\n"
        )
        assertEquals(emptyList<String>(),PostS6ApprovedDelta.actualErrors(ledger95,files))
        files
    }

    private fun prefix96(last: JsonObject = expectedS96) =
        json96.with("units", JsonArray((0..32).map { unit96(it) } + last))
    @Test fun S96_F01_exactFreeComparisonSuccessor() {
        assertEquals(34,json96.getValue("units").jsonArray.size)
        assertEquals(listOf("S9-4b","S9-4c","S9-5","S9-6"),(30..33).map { unit96(it).str("id") })
        assertEquals(expectedS96,unit96(33))
        val ledger = ledger96
        val actual = sources96
        val hashes = actual.mapValues { PostS6ApprovedDelta.sha(it.value) }
        val projected = PostS6ApprovedDelta.project(hashes,ledger)
        for ((path,sha) in s96Changed.mapValues { it.value.str("to") } + s96Added) {
            assertEquals(sha,hashes[path])
            assertFalse(path in PostS6ApprovedDelta.FORBIDDEN_PATHS || PostS6ApprovedDelta.FORBIDDEN_PREFIXES.any { path.startsWith(it) })
            assertFalse(PostS6ApprovedDelta.CORE_EXCEPTIONS.any { it.path == path || it.unitId == "S9-6" })
            val prior = (0..32).map { unit96(it) }.lastOrNull { path in it.getValue("changed").jsonObject || path in it.getValue("added").jsonObject }
            if (path in s96Changed) {
                assertEquals("S8-7",prior?.str("id"))
                val from = s96Changed.getValue(path).str("from")
                val reviewedPredecessor = unit96(24).getValue("changed").jsonObject.getValue(path).jsonObject
                assertEquals(reviewedPredecessor.str("to"),from)
                assertEquals(from,ledger.lastFrom[path])
                assertEquals(productBase.getValue(path),ledger.original[path])
                assertEquals(productBase.getValue(path),projected[path])
            } else {
                assertNull(prior)
                assertFalse(path in productBase || path in projected)
                assertNull(ledger.original.getValue(path))
                assertNull(ledger.lastFrom.getValue(path))
            }
        }
        assertEquals(emptyList<String>(),PostS6ApprovedDelta.actualErrors(ledger,actual))
        assertEquals(pin96, PostS6ApprovedDelta.sha(raw96))
        assertEquals(emptyList<String>(),PostS6ApprovedDelta.actualErrors(ledger95,sources95))
    }
    @Test fun S96_F02_refusesInvalidFreeComparisonSuccessors() {
        val approved = unit96(33)
        val changed = approved.getValue("changed").jsonObject
        val added = approved.getValue("added").jsonObject
        val actual = sources96
        fun parsed(input: JsonObject) = PostS6ApprovedDelta.parse(input.toString().toByteArray(), inventory, s64b, null)
        fun rejected(unit: JsonObject, vararg messages: String) {
            val (errors, ledger) = parsed(prefix96(unit))
            assertEquals(messages.toList(), errors)
            assertNull(ledger)
        }
        fun folded(input: JsonObject): PostS6ApprovedDelta.Ledger {
            val (errors, ledger) = parsed(input)
            assertEquals(emptyList<String>(), errors)
            return checkNotNull(ledger)
        }
        for ((path,entry) in changed) {
            val hash = entry.jsonObject.str("to")
            fun link(from: String) = approved.with("changed",changed.with(path,changedEntry(from,hash)))
            val different = parsed(prefix96(link(s92bSectionSha)))
            if (different.first != listOf("from $path")) throw AssertionError("검토된 다른 from의 오류 목록\n${different.first}")
            assertNull(different.second)
            rejected(link(someHash),"from $path","krx-before-unreviewed $path")
            val overlap = approved.with("added",added.with(path,JsonPrimitive(hash)))
            rejected(overlap,"overlap [$path]","added-existing $path")
            rejected(overlap.with("changed",JsonObject(changed - path)),"added-existing $path")
            val predecessor = unit96(24)
            val older = predecessor.with("changed",JsonObject(predecessor.getValue("changed").jsonObject - path))
            val history = json96.with("units",JsonArray(json96.getValue("units").jsonArray.mapIndexed { index, u -> if (index == 24) older else u }))
            val broken = parsed(history)
            assertEquals(listOf("from $path"),broken.first)
            assertNull(broken.second)
        }
        val ledger = folded(prefix96())
        val priorAdded = ledger95.added
        assertEquals(s96Added.keys, ledger.added - priorAdded)
        val project = actual.mapValues { PostS6ApprovedDelta.sha(it.value) }
        for (path in changed.keys + added.keys) {
            val isChange = path in changed
            val key = if (isChange) "changed" else "added"
            val entries = approved.getValue(key).jsonObject
            val omitted = approved.with(key, JsonObject(entries - path))
            val shorter = folded(prefix96(omitted))
            if (isChange) {
                assertEquals(listOf("actual-hash $path"), PostS6ApprovedDelta.actualErrors(shorter, actual))
            } else {
                fun moved(from: String) = omitted.with("changed", changed.with(path, changedEntry(from, s96Added.getValue(path))))
                rejected(moved(s92bSectionSha), "changed-missing $path")
                rejected(moved(someHash), "changed-missing $path", "krx-before-unreviewed $path")
                assertEquals(s96Added.keys - path, shorter.added - priorAdded)
                assertEquals(project[path], PostS6ApprovedDelta.project(project, shorter)[path])
                assertFalse(path in PostS6ApprovedDelta.project(project, ledger))
            }
            val bytes = actual.getValue(path)
            assertEquals(listOf("missing $path"), PostS6ApprovedDelta.actualErrors(ledger, actual - path))
            assertEquals(listOf("actual-hash $path"), PostS6ApprovedDelta.actualErrors(ledger, actual + (path to (bytes + byteArrayOf(32)))))
            for (probe in listOf("private const val s96Probe = \"KRX\"", "val s96KRX = 1")) {
                val injected = bytes + "\n$probe\n".toByteArray()
                val sha = JsonPrimitive(PostS6ApprovedDelta.sha(injected))
                val entry = if (isChange) entries.getValue(path).jsonObject.with("to", sha) else sha
                val matching = folded(prefix96(approved.with(key, entries.with(path, entry))))
                val found = PostS6ApprovedDelta.actualErrors(matching,actual + (path to injected))
                if (found != listOf("krx-reference $path")) throw AssertionError("일치 SHA의 금지 문자열 오류 목록\n$found")
            }
            assertFalse(PostS6ApprovedDelta.codeAndStrings("// KRX").contains("KRX"))
        }
        val prefix = json96.with("units", JsonArray((0..32).map { unit96(it) }))
        assertEquals(s96Changed.keys.map { "actual-hash $it" }.sorted(), PostS6ApprovedDelta.actualErrors(folded(prefix), actual).sorted())
        val forbidden = base + "data/entitlements/S96Probe.kt"
        fun extra(path: String) = approved.with("added", added.with(path, JsonPrimitive(someHash)))
        rejected(extra(forbidden), "forbidden $forbidden")
        rejected(extra(activity), "forbidden $activity", "added-existing $activity")
        val rawText = raw96.toString(Charsets.UTF_8)
        val key = JsonPrimitive(s96Added.keys.first()).toString()
        val index = rawText.lastIndexOf(key)
        val duplicate = rawText.replaceRange(index, index, "$key:\"$someHash\",")
        val duplicateResult = PostS6ApprovedDelta.parse(duplicate.toByteArray(), inventory, s64b, null)
        assertEquals(listOf("duplicate-key ${s96Added.keys.first()}"), duplicateResult.first)
        assertNull(duplicateResult.second)
        val pin = pin96
        assertEquals(emptyList<String>(), errorsRaw(rawText, pin))
        val start = rawText.lastIndexOf("\"id\": \"S9-6\"")
        assertTrue("premise: S9-6 꼬리", start >= 0)
        val tail = rawText.substring(start)
        val extraPath = base + "ui/alert/S96Probe.kt"
        for ((other, altered) in listOf(
            extra(extraPath) to tail.replace("\"added\": {", "\"added\": {\"$extraPath\":\"$someHash\","),
            approved.with("source_parent", JsonPrimitive(s91Parent)) to tail.replace(approved.str("source_parent"), s91Parent),
            approved.with("approval_record_sha256", JsonPrimitive(someHash)) to tail.replace(approved.str("approval_record_sha256"), someHash)
        )) {
            val candidate = rawText.take(start) + altered
            assertEquals(prefix96(other), Json.parseToJsonElement(candidate))
            assertEquals(emptyList<String>(), errorsRaw(candidate))
            assertEquals(listOf("approval-pin"), errorsRaw(candidate, pin))
        }
        val spaced = rawText + " "
        assertEquals(listOf("approval-pin"), errorsRaw(spaced, pin96))
    }

    private val s101Changed get() = mapOf(
        base + "domain/model/NewsItem.kt" to changedEntry(
            "3eea71278290171ee6fd02d970aaf22403a07e4ce66fa8898187e25bd028884f",
            "b2c10ffca09d6e3bb189dbb87cd22c102c272fb40b4728a6f6884183d251ac4d"
        ),
        base + "ui/screen/NewsTabContent.kt" to changedEntry(
            "ef251c0dd3c1c33040e0254b9e14a3c1eb03bcced14e1a230f19ad7f1333827f",
            "b2964add71afb78fe5b988e994da414588d2481c648ac9b6fd17e522bc7aba2a"
        )
    )

    private val expectedS101 get() = JsonObject(mapOf(
        "id" to JsonPrimitive("S10-1"),
        "source_parent" to JsonPrimitive("84c710d1b6d76ab8f56c04120a71f51ae617fa69"),
        "approval_record_sha256" to JsonPrimitive("3cb46222283dd95946fff5bf708672f63588cd43e363e624c7daf675824daa54"),
        "changed" to JsonObject(s101Changed),
        "added" to JsonObject(emptyMap())
    ))

    private val pin96 = "f1e0fc95a17b6814c0c48aae24f759c2f6caf6551c49e1e80ac1331babf1377e"
    private val raw96 by lazy {
        (raw101.toString(Charsets.UTF_8).substringBeforeLast(",\n    {\n      \"id\": \"S10-1\"") + "\n  ]\n}\n")
            .toByteArray(Charsets.UTF_8)
            .also { assertEquals(pin96, PostS6ApprovedDelta.sha(it)) }
    }
    private val json96 by lazy { Json.parseToJsonElement(raw96.toString(Charsets.UTF_8)).jsonObject }
    private val ledger96 by lazy {
        val (found, ledger) = PostS6ApprovedDelta.parse(raw96, inventory, s64b, pin96)
        assertEquals(emptyList<String>(), found)
        checkNotNull(ledger)
    }
    private fun unit96(index: Int) = json96.getValue("units").jsonArray[index].jsonObject

    private val sources96 by lazy {
        val files = sources101.toMutableMap()
        fun restore(path: String, vararg edits: Pair<String, String>) {
            val link = s101Changed.getValue(path)
            var text = files.getValue(path).toString(Charsets.UTF_8)
            assertEquals(link.str("to"), PostS6ApprovedDelta.sha(text.toByteArray(Charsets.UTF_8)))
            for ((after, before) in edits) {
                val index = text.indexOf(after)
                assertTrue("unique successor $path", index >= 0 && index == text.lastIndexOf(after))
                text = text.replaceRange(index, index + after.length, before)
            }
            files[path] = text.toByteArray(Charsets.UTF_8).also {
                assertEquals(link.str("from"), PostS6ApprovedDelta.sha(it))
            }
        }
        restore(base + "domain/model/NewsItem.kt",
            """
            |            val host = try { Uri.parse(url).host } catch (_: Exception) { null }
            |            return isPremiumNewsHost(host)
            """.trimMargin() to """
            |            val host = try { Uri.parse(url).host } catch (_: Exception) { null } ?: return false
            |            return host in PREMIUM_HOSTS
            """.trimMargin(),
            """
            |    }
            |}
            |
            |internal fun isPremiumNewsHost(host: String?): Boolean {
            |    if (host.isNullOrEmpty()) return false
            |    val foldedHost = buildString(host.length) {
            |        for (char in host) {
            |            append(if (char in 'A'..'Z') char.lowercaseChar() else char)
            |        }
            |    }
            |    return foldedHost == "fx.kbstar.com" || foldedHost == "rreport.einfomax.co.kr"
            |}
            |
            |@Serializable
            |data class NewsMetadata
            """.trimMargin() to """
            |    }
            |
            |    companion object {
            |        private val PREMIUM_HOSTS = setOf(
            |            "fx.kbstar.com",
            |            "rreport.einfomax.co.kr"
            |        )
            |    }
            |}
            |
            |@Serializable
            |data class NewsMetadata
            """.trimMargin()
        )
        restore(base + "ui/screen/NewsTabContent.kt",
            """
            |internal sealed interface NewsListState {
            |    data object Loading : NewsListState
            |    data class Error(val message: String) : NewsListState
            |    data object Empty : NewsListState
            |    data class Content(
            |        val visibleItems: List<NewsItem>,
            |        val showSubscriptionBanner: Boolean
            |    ) : NewsListState
            |}
            |
            |internal fun resolveNewsListState(
            |    newsItems: List<NewsItem>,
            |    visibleItems: List<NewsItem>,
            |    isLoading: Boolean,
            |    error: String?,
            |    isPremium: Boolean
            |): NewsListState = when {
            |    newsItems.isNotEmpty() -> NewsListState.Content(visibleItems, showSubscriptionBanner = !isPremium)
            |    isLoading -> NewsListState.Loading
            |    error != null -> NewsListState.Error(error)
            |    else -> NewsListState.Empty
            |}
            """.trimMargin() + "\n\n" to "",
            "    val contentState = resolveNewsListState(newsItems, visibleItems, isLoading, error, isPremium)\n" to "",
            """
            |        when (contentState) {
            |            NewsListState.Loading -> {
            """.trimMargin() to """
            |        when {
            |            isLoading && visibleItems.isEmpty() -> {
            """.trimMargin(),
            "            is NewsListState.Error -> {" to "            error != null && visibleItems.isEmpty() -> {",
            "                    Text(contentState.message, color = SecondaryText, fontSize = 12.sp)" to "                    Text(error, color = SecondaryText, fontSize = 12.sp)",
            "            NewsListState.Empty -> {" to "            visibleItems.isEmpty() -> {",
            """
            |            is NewsListState.Content -> {
            |                LazyColumn(
            """.trimMargin() to """
            |            else -> {
            |                LazyColumn(
            """.trimMargin(),
            "                    if (contentState.showSubscriptionBanner) {" to "                    if (!isPremium) {",
            "                    items(contentState.visibleItems, key = { it.id }) { item ->" to "                    items(visibleItems, key = { it.id }) { item ->",
            "구독 시 뉴스속보·환율 보고서 보기" to "구독 시 최신 뉴스·아침 보고서 전체 보기"
        )
        assertEquals(emptyList<String>(), PostS6ApprovedDelta.actualErrors(ledger96, files))
        files
    }

    @Test fun S101_F01_exactNewsListSuccessor() {
        assertEquals(35, json101.getValue("units").jsonArray.size)
        assertEquals(listOf("S9-6", "S10-1"), (33..34).map { unit101(it).str("id") })
        assertEquals(expectedS101, unit101(34))
        val ledger = ledger101
        val actual = sources101
        val hashes = actual.mapValues { PostS6ApprovedDelta.sha(it.value) }
        val projected = PostS6ApprovedDelta.project(hashes, ledger)
        assertEquals(s101Changed.keys, ledger.final.keys - ledger96.final.keys)
        assertEquals(ledger96.added, ledger.added)
        for ((path, link) in s101Changed) {
            val from = link.str("from")
            val to = link.str("to")
            assertEquals(to, hashes.getValue(path))
            assertEquals(to, ledger.final.getValue(path))
            assertFalse(path in PostS6ApprovedDelta.FORBIDDEN_PATHS ||
                PostS6ApprovedDelta.FORBIDDEN_PREFIXES.any { path.startsWith(it) })
            assertFalse(PostS6ApprovedDelta.CORE_EXCEPTIONS.any { it.path == path || it.unitId == "S10-1" })
            assertEquals(from, productBase.getValue(path))
            assertEquals(from, ledger.original.getValue(path))
            assertEquals(from, ledger.lastFrom.getValue(path))
            assertEquals(from, projected.getValue(path))
        }
        assertEquals(emptyList<String>(), PostS6ApprovedDelta.actualErrors(ledger, actual))
        assertEquals(pin101, PostS6ApprovedDelta.sha(raw101))
        assertEquals(emptyList<String>(), PostS6ApprovedDelta.actualErrors(ledger96, sources96))
    }

    @Test fun S101_F02_refusesUnapprovedNewsListSuccessors() {
        val approved = unit101(34)
        val pin = pin101
        val rawText = raw101.toString(Charsets.UTF_8)
        assertEquals(emptyList<String>(), errorsRaw(rawText, pin))
        val start = rawText.lastIndexOf("\"id\": \"S10-1\"")
        assertTrue("premise: S10-1 꼬리", start >= 0)
        val tail = rawText.substring(start)
        val extraAdded = JsonObject(mapOf(base + "ui/alert/S101Probe.kt" to JsonPrimitive(someHash)))
        val priorUnits = json96.getValue("units").jsonArray
        for ((other, altered) in listOf(
            approved.with("added", extraAdded) to tail.replace("\"added\": {}", "\"added\": $extraAdded"),
            approved.with("source_parent", JsonPrimitive(s91Parent)) to tail.replace(approved.str("source_parent"), s91Parent),
            approved.with("approval_record_sha256", JsonPrimitive(someHash)) to tail.replace(approved.str("approval_record_sha256"), someHash)
        )) {
            val candidate = rawText.take(start) + altered
            assertEquals(json96.with("units", JsonArray(priorUnits + other)), Json.parseToJsonElement(candidate))
            assertEquals(emptyList<String>(), errorsRaw(candidate))
            assertEquals(listOf("approval-pin"), errorsRaw(candidate, pin))
        }
        assertEquals(listOf("approval-pin"), errorsRaw(rawText + " ", pin))
    }

    private val pin101 = "57a09adf977a3010e963293f0642be3346138c171a912b0414d9e335c207423c"
    private val raw101 by lazy {
        (raw.toString(Charsets.UTF_8).substringBeforeLast(",\n    {\n      \"id\": \"S10-4\"") + "\n  ]\n}\n")
            .toByteArray().also { assertEquals(pin101, PostS6ApprovedDelta.sha(it)) }
    }
    private val json101 by lazy { Json.parseToJsonElement(raw101.toString(Charsets.UTF_8)).jsonObject }
    private fun unit101(index: Int) = json101.getValue("units").jsonArray[index].jsonObject
    private val ledger101 by lazy {
        val (found, ledger) = PostS6ApprovedDelta.parse(raw101, inventory, s64b, pin101)
        assertEquals(emptyList<String>(), found)
        checkNotNull(ledger)
    }
    private val s104Changed get() = mapOf(
        base + "data/entitlements/DeletionAdmissionStore.kt" to changedEntry(
            "56b34434ce4653c29e21e1e3bdb4059f444032e1ffd840f8ff4fe56b5144c1fd",
            "9d0e2246a94ed0132901679bbca5323427af5d1037ba5249b08ce467461a94e8"
        )
    )
    private val s104Added get() = mapOf(
        base + "data/entitlements/DeletionRecordStore.kt" to "93f105f3194cc5e07c7da27d5412c045853d54a520fbf2e9a784fdc6a8bc594b",
        base + "data/entitlements/DeletionRecord.kt" to "8133dea4f91e9e1b29796362a4e08337d444ca8f4130de92fb3eef9cb2581d42",
        base + "data/entitlements/DeletionAuthorizationSource.kt" to "d8d8e6d6bc42088098759f2e13a6a35286980a49fcaf1b3f4acae33d9effb71f"
    )
    private val sources101 by lazy {
        val files = sources104.toMutableMap()
        for ((path, hash) in s104Added) assertEquals(hash, PostS6ApprovedDelta.sha(checkNotNull(files.remove(path))))
        val path = s104Changed.keys.single()
        val successor = files.getValue(path)
        assertEquals(s104Changed.getValue(path).str("to"), PostS6ApprovedDelta.sha(successor))
        val text = successor.toString(Charsets.UTF_8)
        val start = text.indexOf("    // The durable reader starts closed")
        val end = text.indexOf("    private val published =", start)
        assertTrue(start >= 0 && end > start)
        val restored = text.removeRange(start, end).replace(" : DeletionProjection {", " {")
            .replace(Regex("""import kotlinx\.coroutines\.flow\.[^\n]+\n"""), "")
        files[path] = restored.toByteArray().also {
            assertEquals(s104Changed.getValue(path).str("from"), PostS6ApprovedDelta.sha(it))
        }
        assertEquals(emptyList<String>(), PostS6ApprovedDelta.actualErrors(ledger101, files))
        files
    }

    private val s104Decision = "1631bccffedeab2d3efa0ed24182d0d319f773fe39c96028798aee756ffa1cdb"
    private val expectedS104 get() = JsonObject(mapOf(
        "id" to JsonPrimitive("S10-4"),
        "source_parent" to JsonPrimitive("2d93e723b4cfa2489f39b8f67d337075117bc480"),
        "approval_record_sha256" to JsonPrimitive("3cb46222283dd95946fff5bf708672f63588cd43e363e624c7daf675824daa54"),
        "changed" to JsonObject(s104Changed),
        "added" to JsonObject(s104Added.mapValues { JsonPrimitive(it.value) })
    ))

    private fun ending104(last: JsonObject): JsonObject =
        json101.with("units", JsonArray(json101.getValue("units").jsonArray + last))

    @Test fun S104_F01_exactDeletionSourcesAndSeparateDecision() {
        assertEquals(36, json.getValue("units").jsonArray.size)
        assertEquals(json, ending104(expectedS104))
        assertEquals(expectedS104, unit(35))
        val core = PostS6ApprovedDelta.CORE_EXCEPTIONS.single { it.unitId == "S10-4" }
        val path = s104Changed.keys.single()
        val link = s104Changed.getValue(path)
        assertEquals(listOf(path, link.str("from"), link.str("to"), expectedS104.str("source_parent"), s104Decision),
            listOf(core.path, core.from, core.to, core.sourceParent, core.approvalRecordSha256))
        val actual = sources104
        for (bytes in listOf(sources101.getValue(path), actual.getValue(path))) {
            assertFalse(Regex("(?i)krx").containsMatchIn(bytes.toString(Charsets.UTF_8)))
            assertEquals(core.krxLinesSha256, PostS6ApprovedDelta.krxLinesSha256(bytes.toString(Charsets.UTF_8)))
        }
        assertEquals("e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855", core.krxLinesSha256)
        val ledger = ledger104
        assertEquals(s104Added.keys, ledger.added - ledger101.added)
        assertEquals(s104Changed.keys, ledger.changed - ledger101.changed)
        assertEquals(emptyList<String>(), PostS6ApprovedDelta.actualErrors(ledger, actual))
        for ((added, hash) in s104Added) {
            assertFalse(added in sources101)
            assertEquals(hash, PostS6ApprovedDelta.sha(actual.getValue(added)))
        }
        assertEquals(pin104, PostS6ApprovedDelta.sha(raw))
    }

    @Test fun S104_F02_tailAndWhitespaceRequireExactApprovalPin() {
        val text = raw.toString(Charsets.UTF_8)
        val pin = pin104
        assertEquals(emptyList<String>(), errorsRaw(text, pin))
        val start = text.lastIndexOf("\"id\": \"S10-4\"")
        assertTrue(start >= 0)
        val tail = text.substring(start)
        val probe = base + "ui/alert/S104Probe.kt"
        val changedAdded = expectedS104.getValue("added").jsonObject.with(probe, JsonPrimitive(someHash))
        val edits = listOf(
            expectedS104.with("added", changedAdded) to tail.replace("\"added\": {", "\"added\": {\"$probe\":\"$someHash\","),
            expectedS104.with("source_parent", JsonPrimitive(s91Parent)) to tail.replace(expectedS104.str("source_parent"), s91Parent),
            expectedS104.with("approval_record_sha256", JsonPrimitive(someHash)) to tail.replace(expectedS104.str("approval_record_sha256"), someHash)
        )
        for ((last, altered) in edits) {
            val candidate = text.take(start) + altered
            assertEquals(ending104(last), Json.parseToJsonElement(candidate))
            assertEquals("approval-pin", errorsRaw(candidate, pin).first())
        }
        assertEquals(listOf("approval-pin"), errorsRaw(text + " ", pin))
    }

    @Test fun S104_addedExceptionsMatchOnlyTheFirstExactEntry() {
        val approved = expectedS104.with("changed", JsonObject(emptyMap()))
        fun only(path: String, hash: String) = approved.with("added", JsonObject(mapOf(path to JsonPrimitive(hash))))
        val rules = PostS6ApprovedDelta.ADDED_EXCEPTIONS.filter { it.unitId == "S10-4" }
        assertEquals(s104Added.keys, rules.map { it.path }.toSet())
        for ((path, hash) in s104Added) {
            val last = only(path, hash)
            val rule = rules.single { it.path == path }
            assertEquals(s104Decision, rule.approvalRecordSha256)
            assertTrue(rule.matches("S10-4", last, path, hash, false))
            assertFalse(rule.matches("S10-4", last, path, hash, true))
            assertFalse(rule.copy(approvalRecordSha256 = someHash).matches("S10-4", last, path, hash, false))
            assertEquals(emptyList<String>(), errors(ending104(last)))
            for (altered in listOf(
                last.with("id", JsonPrimitive("S10-other")),
                last.with("source_parent", JsonPrimitive(s91Parent)),
                last.with("approval_record_sha256", JsonPrimitive(someHash)),
                last.with("approval_record_sha256", JsonPrimitive(s104Decision)),
                only(path, someHash)
            )) assertEquals(listOf("forbidden $path"), errors(ending104(altered)))
            val different = base + "data/entitlements/S104Unapproved.kt"
            assertEquals(listOf("forbidden $different"), errors(ending104(only(different, hash))))
            val existing = s104Changed.keys.single()
            assertEquals(listOf("forbidden $existing", "added-existing $existing"), errors(ending104(only(existing, hash))))
            val extra = last.getValue("added").jsonObject.with(different, JsonPrimitive(hash))
            assertEquals(listOf("forbidden $different"), errors(ending104(last.with("added", extra))))
        }
    }

    private val s105Changed get() = mapOf(
        base + "MainActivity.kt" to changedEntry(
            "17bcaee7748430831b3d4f9e3962bb131444d2c56f7831b80d9117cfa16fb9fb",
            "7c5fe6265cb5efc227816d56a9cb7eb048e8c465fdce0285787bd4ebed089fa1"),
        base + "di/NetworkModule.kt" to changedEntry(
            "90529ef377f69cd6a038858b0be5ff4bdac1219b8fb120200ed162e7eb0ed69e",
            "7db407309bd6ab93f51af289f21d37173d87d8e9fff9f6033af7dd13a597eeed"),
        base + "data/remote/AuthenticatedTransport.kt" to changedEntry(
            "9699188899118ce692c3ee583ad69b521d08b240493dc2e41f744e09bb331023",
            "520879460eef899040ee679a75d09e19f21f689d20719027ddd484a1cb840224"),
        base + "data/remote/TopicTransport.kt" to changedEntry(
            "52ef5a41abb12866b29d02002d6084260c3d377217c0c86bcabd61b6f8e9fee4",
            "6c6d2cd983adec7a87634c08aa17844f2be62cbb87822d2a2a21017a662675ef"),
        base + "data/remote/TopicRuntimeOwner.kt" to changedEntry(
            "aef67386a820bc7db734ff786cabb3817a9394108bba468965b0c4c8069777f3",
            "6d59050226db832f59653c97cf53898c3721fccd54681b20dffacb10d0a55277"),
        base + "data/graph/ProcessGraphStarter.kt" to changedEntry(
            "e2293fa185e6ef640a7a6dfb47190928d0a5ee78797cd1972629282a321ff099",
            "4a98946bc3b7979c6b8fde209d063d6976a0cf8fed86ddbf51b877866ddb8e44"),
        base + "data/graph/GraphProtectedAdmission.kt" to changedEntry(
            "684f8509bc45cd0e87cb83eb56248ae328d827b3fd8b4a0b2eb0bdbcc27f69a3",
            "e65f7c4ccde53d1e56feb8ce1d4561ce4fc181870b1df69ce4316da64df204da"),
        base + "service/FXiMessagingService.kt" to changedEntry(
            "12c554dfd36ef3daf44886f5db88113b18d0bd207d21a45084471720d148c058",
            "d30377d73f23538bfd6bd59df3731fcd5aafd5f8e91955d7555c2179a0c27099"),
        base + "service/AlertTapEntry.kt" to changedEntry(
            "459367b76b76a030600c6e07ab59dfc3a5c122899e2ab7b1229066582c7d053c",
            "6f92cb2a92bb83fa2dc655e1840559ec0cb07a7e0fefd3a366af4b3d2c431c1e"),
        base + "service/PendingAlertTapOwner.kt" to changedEntry(
            "cd672aab82b903805dd47fb9b8d3f497dd46bf78538799fcc04445347730443e",
            "da01e932bcd45dbca4f82cd61aed6a4786e49f2397d8b50aae55f119dc6e9518"),
        base + "ui/screen/RootScreen.kt" to changedEntry(
            "28f2a6758378f4b705336fe3a11cdf5cdaa53d5f44f4d408a545bb4f59577005",
            "7bd4d6e36d168759badce84baad552b2aecb2b6406ce592aab626bb640825406"),
        base + "FXiApplication.kt" to changedEntry(
            "8e244f23412709efac8ac035a7be19bb5e682c8a12756cb6094e0b501a514afe",
            "25d793c1589ed2cfd2b7b0b4fb156043cdd7584463e3d1dfa3b277611e47bc22"),
        base + "service/PushRegistrationCoordinator.kt" to changedEntry(
            "aea18bcb284d8a2d39746348328b5668efa09f4167bdd7aab65d70b22c0b868e",
            "d423d71a6028c2985fa3b06f477060d562fee8549043fa627e7c08e7ed060a98"),
        base + "data/free/FreeSnapshotScheduler.kt" to changedEntry(
            "ad52c9ee1bcb093a480839e546f101090fa45d0402127ba25a13e1d6e8e6445f",
            "1282d73651c58e8397f60bf0d80aa9cb01f49ac3ad39c7a4509f6a6a4f94ad73"),
        base + "ui/screen/RootDestination.kt" to changedEntry(
            "105c98c697ce201c20533a4bea59f2a5187c27500c0d92880dbf85a1f3490bf4",
            "d7d47aac2b9b8779c72e4ab43c7954d89e1fc23c112807012f1083b036f1864c"),
        base + "ui/screen/RootViewModel.kt" to changedEntry(
            "0eb8280796c309a6f90b9ecf8433aa80f208fcc7ecfea16cf0c78793a283f3cc",
            "0a1e22c599c6a3aa266acacbfdcb336f3309cabd3a28c6f4ece404b2e22a3093")
    )
    private val gatePath = base + "admission/DeletionGate.kt"
    private val gateSha = "73fc06666c9fc6e437d58b45ebb14907efacec914f86cfe9105d980aed3c31a7"
    private val ledger104 by lazy { checkNotNull(PostS6ApprovedDelta.parse(raw104, inventory, s64b, pin104).second) }
    private val sources104 by lazy {
        val files = sources105.toMutableMap()
        assertEquals(gateSha, PostS6ApprovedDelta.sha(checkNotNull(files.remove(gatePath))))
        fun restore(path: String, edits: MutableList<String>.() -> Unit) {
            val link = s105Changed.getValue(base + path)
            val bytes = files.getValue(base + path)
            assertEquals(link.str("to"), PostS6ApprovedDelta.sha(bytes))
            files[base + path] = bytes.restoreLines(edits).also { assertEquals(link.str("from"), PostS6ApprovedDelta.sha(it)) }
        }
        restore("MainActivity.kt") {
            replaceLines(166, 167, "        handleNotificationIntent(intent)")
            replaceLines(149, 156)
            replaceLines(141, 143)
            replaceLines(139, 140)
            replaceLines(124, 138, "        if (ReleaseAdmission.isOpen && savedInstanceState == null) {",
                "            parsePendingAlertEvent(intent)")
            replaceLines(116, 117, "        installSplashScreen()")
            replaceLines(62, 115)
            replaceLines(37, 43)
            replaceLines(33, 35)
            replaceLines(29, 30)
            replaceLines(2, 8)
        }
        restore("di/NetworkModule.kt") {
            replaceLines(171, 172, "            .client(okHttpClient)")
            replaceLines(76, 84)
            replaceLines(30, 37)
            replaceLines(25, 26)
            replaceLines(22, 23)
            replaceLines(2, 3)
        }
        restore("data/remote/AuthenticatedTransport.kt") {
            replaceLines(418, 422, "            call(AuthRequestTag(snapshot, use))")
            replaceLines(410, 411)
            replaceLines(407, 409, "        call: suspend (AuthRequestTag) -> Response<T>")
            replaceLines(400, 402, "        return tokenProvider.currentSnapshot()")
            replaceLines(395, 396, "        return executeBound(snapshot, use, call)")
            replaceLines(380, 381)
            replaceLines(374, 375)
            replaceLines(369, 370, "        return snapshot")
            replaceLines(365, 366)
            replaceLines(349, 350, "        val replay = executeBound(replayable, context?.let { TopicUseTag(replayable, REPLAY_SEND, it) }, call)")
            replaceLines(332, 333, "        val firstResponse = executeBound(firstSnapshot, context?.let { TopicUseTag(firstSnapshot, FIRST_SEND, it) }, call)")
            replaceLines(330, 331)
            replaceLines(283, 313)
            replaceLines(180, 226)
            replaceLines(177, 178, "        val response = chain.proceed(request)")
            replaceLines(169, 170, "        val use = request.tag(TopicUseTag::class.java) ?: return chain.proceed(request)")
            replaceLines(146, 148)
            replaceLines(29, 31, "internal class AuthRequestTag(val snapshot: AuthSnapshot, val use: TopicUseTag? = null) {")
            replaceLines(19, 21)
            replaceLines(16, 17)
            replaceLines(2, 3)
        }
        restore("data/remote/TopicTransport.kt") {
            replaceLines(286, 293, "            outbox.trySend(event)")
            replaceLines(267, 271, "            if (adopt(webSocket)) outbox.trySend(TopicTransportEvent.Opened)")
            replaceLines(261, 262)
            replaceLines(252, 255, "    private fun end(cancelled: Boolean = false, terminal: Boolean = false): WebSocket? =",
                "        synchronized(lock) {")
            replaceLines(174, 179, "        return open?.send(text) ?: false")
            replaceLines(160, 161, "        adopt(opened)")
            replaceLines(143, 152, "            factory.newWebSocket(request, listener)")
            replaceLines(128, 135)
            replaceLines(2, 3)
        }
        restore("data/remote/TopicRuntimeOwner.kt") {
            replaceLines(171, 172, "                runtime.setOnline(online.value)")
            replaceLines(166, 167, "        main.launch { online.collect { runtime.setOnline(activated && it) } }")
            replaceLines(162, 165)
        }
        restore("data/graph/ProcessGraphStarter.kt") {
            replaceLines(103, 117, "                seed.set(seeds.current ?: seeds.get())",
                "                // A seed already in memory suspends nothing: the one check that a cancellation before the first dispatch meets.",
                "                currentCoroutineContext().ensureActive()",
                "                check(assembly.start()) { \"The graph assembly did not start\" }")
            replaceLines(15, 16)
        }
        restore("data/graph/GraphProtectedAdmission.kt") {
            replaceLines(26, 32, "    override fun invoke(): Boolean = liveIdentity()?.let { !deletions.blocks(it.uid) } ?: false")
        }
        restore("service/FXiMessagingService.kt") {
            replaceLines(231, 232)
            replaceLines(225, 226)
            replaceLines(176, 185, "    private fun showAlertNotification(message: RemoteMessage, type: String, admitted: () -> Boolean = { true }) {")
            replaceLines(166, 167, "    private fun parseNotificationContent(message: RemoteMessage): Pair<String, String> {")
            replaceLines(130, 134, "        super.onMessageReceived(message)")
            replaceLines(122, 129, "    override fun onMessageReceived(message: RemoteMessage) {")
            replaceLines(112, 119, "            pushNotificationManagerProvider.get().onNewToken(token)")
            replaceLines(96, 108, "        serviceScope.launch {")
            replaceLines(46, 91)
            replaceLines(43, 45)
            replaceLines(22, 23)
            replaceLines(14, 16)
            replaceLines(7, 11)
            replaceLines(5, 6)
        }
        restore("service/AlertTapEntry.kt") {
            replaceLines(75, 82)
        }
        restore("service/PendingAlertTapOwner.kt") {
            replaceLines(597, 599, "            action(claim.event)")
            replaceLines(237, 241, "        entries[ticket] = Entry(ticket, event, frozen, context)")
            replaceLines(195, 196)
            replaceLines(173, 174)
        }
        restore("ui/screen/RootScreen.kt") {
            replaceLines(227, 230, "        when (rootDestinationFor(authState, accessForSession)) {")
            replaceLines(182, 185, "    val pendingEvent by pendingAlertEvent?.collectAsStateWithLifecycle() ?: remember { mutableStateOf(null) }")
            replaceLines(166, 167, "    alertEventBus: AlertEventBus? = null,")
            replaceLines(162, 164)
            replaceLines(145, 159)
            replaceLines(133, 136)
            replaceLines(131, 132, "            alertEventBus = alertEventBusProvider.get()")
            replaceLines(123, 128)
            replaceLines(96, 122, "    val armed = @Composable {")
            replaceLines(87, 90)
            replaceLines(44, 48)
        }
        restore("FXiApplication.kt") {
            replaceLines(257, 258, "",
                "        // App-owned subscription transport.",
                "        val revenueCatApiKey = BuildConfig.REVENUECAT_API_KEY",
                "        if (revenueCatApiKey.isNotBlank()) {",
                "            if (BuildConfig.DEBUG) {",
                "                Purchases.logLevel = LogLevel.DEBUG",
                "            }",
                "            Purchases.configure(",
                "                PurchasesConfiguration.Builder(this, revenueCatApiKey).build()",
                "            )",
                "        } else {",
                "            Log.w(TAG, \"RevenueCat API key is missing. Subscription features will be disabled.\")",
                "        }")
            replaceLines(222, 256, "            getSystemService(NotificationManager::class.java)?.createNotificationChannel(channel)")
            replaceLines(212, 220, "        startAppOwnedServices(",
                "            bindAccess = { authAccessBinder.get().start() },",
                "            prefetchInstallSeed = { installSeedPrefetch.get().launch() },",
                "            startFreeSnapshots = { freeSnapshotScheduler.get().start() },",
                "            startTopicOwner = { topicRuntimeOwner.get().start() },",
                "            launchRateMigration = { ratesCacheCutover.get().launch() },",
                "            startAlertFamilies = { alertFamilies.get().start() },",
                "            launchLastBankMigration = { lastBankSelectionCutover.get().launch() },",
                "            purgeRetiredStores = { legacyStorePurge.start() }",
                "        )",
                "",
                "        FirebaseCrashlytics.getInstance().apply {",
                "            setCrashlyticsCollectionEnabled(",
                "                shouldEnableCrashlytics(",
                "                    debug = BuildConfig.DEBUG,",
                "                    benchmarkNoData = BuildConfig.BENCHMARK_NO_DATA_MODE,",
                "                    releaseAdmissionOpen = releaseAdmissionOpen,",
                "                    crashCollectionAllowed = BuildConfig.CRASH_COLLECTION_ALLOWED",
                "                )",
                "            )",
                "        }",
                "",
                "        // App-owned local notification surface.",
                "        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {",
                "            val channel = NotificationChannel(",
                "                FXiMessagingService.CHANNEL_RATE_ALERTS,",
                "                \"환율 알림\",",
                "                NotificationManager.IMPORTANCE_HIGH",
                "            ).apply {",
                "                description = \"환율 목표 도달 시 알림\"",
                "                enableVibration(true)",
                "                vibrationPattern = longArrayOf(0, 250, 200, 250)",
                "                setSound(",
                "                    RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION),",
                "                    AudioAttributes.Builder()",
                "                        .setUsage(AudioAttributes.USAGE_NOTIFICATION)",
                "                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)",
                "                        .build()")
            replaceLines(200, 211)
            replaceLines(184, 185)
            replaceLines(146, 183)
            replaceLines(37, 51)
            replaceLines(2, 12)
        }
        restore("service/PushRegistrationCoordinator.kt") {
            replaceLines(187, 207)
            replaceLines(172, 179)
            replaceLines(169, 170, "            return if (call.register(token)) RegisterOutcome.REGISTERED else RegisterOutcome.POST_FAILED")
            replaceLines(166, 167)
            replaceLines(149, 150, "        network.withLock {")
            replaceLines(142, 143, "        network.withLock {")
            replaceLines(126, 137)
            replaceLines(119, 120, "        get() = synchronized(lock) { holds > 0 }")
            replaceLines(94, 108)
            replaceLines(4, 6)
            replaceLines(2, 3)
        }
        restore("data/free/FreeSnapshotScheduler.kt") {
            replaceLines(436, 437, "            installId = installId(),")
            replaceLines(413, 414)
            replaceLines(364, 366)
            replaceLines(362, 363)
            replaceLines(357, 358)
            replaceLines(356, 356, "        val failureJitter = FreeSnapshotSchedulePolicy.jitterFor(installId(), event.key.tab)")
            replaceLines(342, 343, "    private fun onFetchFinished(event: Event.FetchFinished, now: Instant) {")
            replaceLines(333, 334, "            inbox.trySend(Event.FetchFinished(requestId, key, fence, result))")
            replaceLines(325, 326, "        scope.launch {")
            replaceLines(321, 323)
            replaceLines(258, 259, "            is Event.FetchFinished -> onFetchFinished(event, now)")
            replaceLines(209, 236)
            replaceLines(186, 187, "        inbox.trySend(Event.Activate(FreeSnapshotKey(tab, period)))")
            replaceLines(157, 159)
            replaceLines(155, 156)
            replaceLines(117, 119)
            replaceLines(103, 104)
            replaceLines(84, 85, "        data class Activate(val key: FreeSnapshotKey) : Event")
            replaceLines(2, 4)
        }
        restore("ui/screen/RootDestination.kt") {
            replaceLines(56, 64)
        }
        restore("ui/screen/RootViewModel.kt") {
            replaceLines(57, 60)
        }
        assertEquals(emptyList<String>(), PostS6ApprovedDelta.actualErrors(ledger104, files))
        files
    }

    private val expected105 get() = expectedS104.with("id", JsonPrimitive("S10-5"))
        .with("source_parent", JsonPrimitive(PostS6ApprovedDelta.S105_PARENT))
        .with("changed", JsonObject(s105Changed))
        .with("added", JsonObject(mapOf(gatePath to JsonPrimitive(gateSha))))

    @Test fun S105_F01_exactManifestAndLedger() {
        val latest = json105
        assertEquals(json.with("units", JsonArray(json.getValue("units").jsonArray + expected105)), latest)
        assertEquals(expected105, latest.getValue("units").jsonArray.last())
        val ledger = ledger105
        assertEquals(ledger104.original + s105Changed.keys.associateWith { path ->
            if (path in ledger104.original) ledger104.original[path] else s105Changed.getValue(path).str("from")
        } + (gatePath to null), ledger.original)
        assertEquals(ledger104.final + s105Changed.mapValues { it.value.str("to") } + (gatePath to gateSha), ledger.final)
        assertEquals(ledger104.lastFrom + s105Changed.mapValues { it.value.str("from") } + (gatePath to null), ledger.lastFrom)
    }

    @Test fun S105_F02_pinFailsFirstForEveryChangedTail() {
        val text = raw105.toString(Charsets.UTF_8)
        val start = text.lastIndexOf("\"id\": \"S10-5\"")
        assertTrue(start >= 0)
        val prefix = text.take(start)
        val tail = text.drop(start)
        for (value in listOf("S10-5", gatePath, gateSha, expected105.str("source_parent"), expected105.str("approval_record_sha256")) + s105Changed.keys +
            s105Changed.values.flatMap { listOf(it.str("from"), it.str("to")) }) {
            assertTrue(value in tail)
            assertEquals("approval-pin", errorsRaw(prefix + tail.replace(value, someHash), pin105).first())
        }
        assertEquals(listOf("approval-pin"), errorsRaw(text + " ", pin105))
    }

    @Test fun S105_pathExceptionsRequireBothRecordsAndTheExactParentAndLink() {
        val last = expected105
        val rules = PostS6ApprovedDelta.CORE_EXCEPTIONS.filter { it.unitId == "S10-5" }
        val forbidden = setOf(
            base + "MainActivity.kt",
            base + "di/NetworkModule.kt",
            base + "data/remote/AuthenticatedTransport.kt",
            base + "data/remote/TopicTransport.kt",
            base + "data/remote/TopicRuntimeOwner.kt",
            base + "data/graph/ProcessGraphStarter.kt",
            base + "data/graph/GraphProtectedAdmission.kt",
            base + "service/FXiMessagingService.kt",
            base + "service/AlertTapEntry.kt",
            base + "service/PendingAlertTapOwner.kt",
            base + "ui/screen/RootScreen.kt"
        )
        assertEquals(forbidden, rules.map { it.path }.toSet())
        fun validate(tail: JsonObject) = errors(json.with("units", JsonArray(json.getValue("units").jsonArray + tail)))
        assertEquals(emptyList<String>(), validate(last))
        for (rule in rules) {
            val entry = s105Changed.getValue(rule.path)
            assertEquals(listOf(entry.str("from"), entry.str("to"), PostS6ApprovedDelta.S105_PARENT, s104Decision),
                listOf(rule.from, rule.to, rule.sourceParent, rule.approvalRecordSha256))
            assertEquals(rule.krxLinesSha256, PostS6ApprovedDelta.krxLinesSha256(sources104.getValue(rule.path).toString(Charsets.UTF_8)))
            for (field in listOf("from", "to")) {
                val changed = last.getValue("changed").jsonObject.with(rule.path, entry.with(field, JsonPrimitive(someHash)))
                assertTrue("forbidden ${rule.path}" in validate(last.with("changed", changed)))
            }
            for (changed in listOf(last.with("id", JsonPrimitive("S10-other")),
                last.with("source_parent", JsonPrimitive(s91Parent)), last.with("approval_record_sha256", JsonPrimitive(s104Decision)))) {
                assertTrue("forbidden ${rule.path}" in validate(changed))
            }
        }
        val added = PostS6ApprovedDelta.ADDED_EXCEPTIONS.single { it.unitId == "S10-5" }
        assertTrue(added.matches("S10-5", last, gatePath, gateSha, false))
        assertFalse(added.matches("S10-5", last, gatePath, gateSha, true))
        assertFalse(added.matches("S10-4", last, gatePath, gateSha, false))
        assertFalse(added.matches("S10-5", last, gatePath, someHash, false))
        assertFalse(added.matches("S10-5", last, gatePath + "x", gateSha, false))
        assertFalse(added.copy(approvalRecordSha256 = last.str("approval_record_sha256")).matches("S10-5", last, gatePath, gateSha, false))
    }

    // --- S10-6: the account deletion's coordinator, its send right, writer, recovery and probe bindings -------------------
    private val s106Changed get() = mapOf(
        base + "FXiApplication.kt" to changedEntry(
            "25d793c1589ed2cfd2b7b0b4fb156043cdd7584463e3d1dfa3b277611e47bc22",
            "241a290d6378459597a91e6d06ef83086ff2b035c9e25c568ff562557d6849f7"),
        base + "admission/DeletionGate.kt" to changedEntry(
            "73fc06666c9fc6e437d58b45ebb14907efacec914f86cfe9105d980aed3c31a7",
            "6fcc983c7d03c3052c022a00fda2d2d0fcaef1ad07f9133eb9c2b23e170ebef6"),
        base + "data/auth/AuthTransitionCoordinator.kt" to changedEntry(
            "245cd648ab1d15f9e322044447a23d6d5b98860921dde82febcaae9ae7cde438",
            "98318387eb5e5167244c6a512c91bc0b5f967b336a86e5c6d055158cd4613d04"),
        base + "data/entitlements/DeletionRecordStore.kt" to changedEntry(
            "93f105f3194cc5e07c7da27d5412c045853d54a520fbf2e9a784fdc6a8bc594b",
            "d7c908c49f4679251da9b9bdc668f7dafb945911f589d9479f8c450752e0091f"),
        base + "data/entitlements/PremiumAccessCoordinator.kt" to changedEntry(
            "088c15c2aa8dab7b170b554a5f57340a93277b63604001230008b9cd6f4e68eb",
            "a71ec0ba6e7434b8329d117ba925aa966dea58ed250090e59c42c2547d2f4934"),
        base + "data/remote/AuthenticatedApiService.kt" to changedEntry(
            "dd9f854309a40311c689f7fb594f0c339f0eba8cf9eac64555524b6a3c434205",
            "bd2d30eb91775148716e22eb7f280f4bfe8419e10058e1607eba0c1cd0e642c5"),
        base + "data/remote/AuthenticatedTransport.kt" to changedEntry(
            "520879460eef899040ee679a75d09e19f21f689d20719027ddd484a1cb840224",
            "6447a42f2597287cb70f2c813c7fb0870ee819bf8e6f8342aa3e2b88c8e0ef1f"),
        base + "di/EntitlementsModule.kt" to changedEntry(
            "8bfe2ea01f750365f437ce57ce5e6a4aa4155eaf0bb3a75b5da26b1c9eb2a73a",
            "9537ca1da7ccb3baf965a9eedc9344c742ca8f49a61a1a20cf3da35588475086"),
        base + "di/NetworkModule.kt" to changedEntry(
            "7db407309bd6ab93f51af289f21d37173d87d8e9fff9f6033af7dd13a597eeed",
            "f334caaa8c667fc52bb86dbaa260d19425b7b7f5e7292c22a3e4b37cebd9c47c"),
        base + "service/PushRegistrationCoordinator.kt" to changedEntry(
            "d423d71a6028c2985fa3b06f477060d562fee8549043fa627e7c08e7ed060a98",
            "b4bb09e8fef53920cb52c16a2776cc100855ad5fe9516f475a38ef79ce259d4e"),
        base + "subscription/SubscriptionManager.kt" to changedEntry(
            "26eba5b9e456bc50802d51b97285e3aa5b5aa10574446d31cfeb35abc4a3fa9c",
            "d3e25022f67ee10b08b78b81a1707d172974d76434b5bf1057f16e27f659485a"),
        base + "ui/auth/AuthViewModel.kt" to changedEntry(
            "a84b67419386caf045d4736697730d30a46f6357ebf6201180c496f8c4c7e17b",
            "6a96f3e97c5affcbab3a1d005b8ab993349e16cc6d0644c73426765e6c468092"),
        base + "ui/screen/RootScreen.kt" to changedEntry(
            "7bd4d6e36d168759badce84baad552b2aecb2b6406ce592aab626bb640825406",
            "6b401e9fc4a00a42dd7309a59540122684b4617728739dd3814971dbfa27e23d"),
        base + "ui/settings/SettingsViewModel.kt" to changedEntry(
            "45598d09a869ebfa3b36e89dbbefccec78781266fd3c27fed90b9da002e08281",
            "5bad97a61b69832c6157b8e616047b46c4072e8ca520497b311349fcd46b25eb"),
        base + "ui/subscription/PaywallScreen.kt" to changedEntry(
            "736a9c5d010079726c19a46ff50e79d4bc16c3959cfc1632c677fc0a8a9ff62f",
            "e0ef94fb2496652b49a0dd533fdf8aa97f9b3520a87b2934b431677fef229591")
    )
    private val s106Added get() = mapOf(
        base + "data/auth/FirebaseDeletionAdapter.kt" to "1fe8b99ddee5d946d83683abd8a3a8e098d45c9cad8c56ec6345a2352c8dec78",
        base + "data/entitlements/AccountDeletionCoordinator.kt" to "f6b13a0032d91006e93d066b66632f4ecf566b160c46cae469208b66cc0ec403",
        base + "data/entitlements/DeletionFinalizer.kt" to "1328905f8cc128e46dca7965b1b72bd8e5b38ba401a3a3ad5ba193d95c938958",
        base + "subscription/RevenueCatIdentity.kt" to "a5928b0afbceec41dd421564c88fe61ff3c5a4435993bc2a605d23fc34bc76df",
        base + "subscription/RevenueCatSessions.kt" to "f95c7a2db406c75281f0b224c98e06ccb78018fdecea54f0b2ff6b92172cc349"
    )
    /** S10-6's forbidden changes and the decision record each names: the S10-456 decision or S10-6's appendix. */
    private val s106Forbidden get() = mapOf(
        base + "ui/screen/RootScreen.kt" to s104Decision,
        base + "data/auth/AuthTransitionCoordinator.kt" to s104Decision,
        base + "di/EntitlementsModule.kt" to s104Decision,
        base + "admission/DeletionGate.kt" to PostS6ApprovedDelta.S106_APPENDIX,
        base + "data/remote/AuthenticatedTransport.kt" to PostS6ApprovedDelta.S106_APPENDIX,
        base + "data/entitlements/DeletionRecordStore.kt" to PostS6ApprovedDelta.S106_APPENDIX,
        base + "data/entitlements/PremiumAccessCoordinator.kt" to PostS6ApprovedDelta.S106_APPENDIX,
        base + "di/NetworkModule.kt" to PostS6ApprovedDelta.S106_APPENDIX
    )
    private val s106AddedForbidden = setOf(base + "data/auth/FirebaseDeletionAdapter.kt",
        base + "data/entitlements/AccountDeletionCoordinator.kt", base + "data/entitlements/DeletionFinalizer.kt")
    private val pin103 = "2261a80fbf89b393a575d3b269b726bf4a50c512edb17f0f7097632b76066868"
    private val raw103: ByteArray by lazy {
        (PostS6ApprovedDelta.raw().toString(Charsets.UTF_8).substringBeforeLast(",\n    {\n      \"id\": \"S10-6\"") + "\n  ]\n}\n")
            .toByteArray().also { assertEquals(pin103, PostS6ApprovedDelta.sha(it)) }
    }
    private val json103 by lazy { Json.parseToJsonElement(raw103.toString(Charsets.UTF_8)).jsonObject }
    private val ledger103 by lazy {
        val (found, ledger) = PostS6ApprovedDelta.parse(raw103, inventory, s64b, pin103)
        assertEquals(emptyList<String>(), found)
        checkNotNull(ledger)
    }

    /** The sources as S10-3 landed them: S10-6's additions removed and each change taken back to its from bytes. */
    private val sources103 by lazy {
        val files = sources106.toMutableMap()
        for ((path, hash) in s106Added) assertEquals(hash, PostS6ApprovedDelta.sha(checkNotNull(files.remove(path)) { "missing $path" }))
        fun restore(path: String, edits: MutableList<String>.() -> Unit) {
            val link = s106Changed.getValue(base + path)
            val bytes = files.getValue(base + path)
            assertEquals(link.str("to"), PostS6ApprovedDelta.sha(bytes))
            files[base + path] = bytes.restoreLines(edits).also { assertEquals(link.str("from"), PostS6ApprovedDelta.sha(it)) }
        }
        restore("FXiApplication.kt") {
            replaceLines(257, 258)
            replaceLines(251, 254, "            // App-owned subscription transport.", "            val revenueCatApiKey = BuildConfig.REVENUECAT_API_KEY", "            if (revenueCatApiKey.isNotBlank()) {", "                if (BuildConfig.DEBUG) {", "                    Purchases.logLevel = LogLevel.DEBUG", "                }", "                Purchases.configure(", "                    PurchasesConfiguration.Builder(this, revenueCatApiKey).build()", "                )", "            } else {")
            replaceLines(187, 187, "            deletionGate.observe?.invoke(\"read-complete\")")
            replaceLines(180, 180, "                deletionGate.restored(result)")
            replaceLines(171, 179)
            replaceLines(167, 169, "                snapshot")
            replaceLines(165, 165, "                    DeletionSnapshot.IoFailure")
            replaceLines(155, 161, "                val snapshot = try {", "                    DeletionRecordStore.forInstallation(this@FXiApplication, deletionAdmission.get()).read()")
            replaceLines(24, 24, "import com.revenuecat.purchases.LogLevel", "import com.revenuecat.purchases.Purchases", "import com.revenuecat.purchases.PurchasesConfiguration")
            replaceLines(6, 6, "import com.jay.fxi.data.entitlements.DeletionSnapshot")
            replaceLines(3, 4)
        }
        restore("admission/DeletionGate.kt") {
            replaceLines(257, 402)
            replaceLines(246, 248)
            replaceLines(228, 229, "        if (!isCurrent(permit)) throw Refused()")
            replaceLines(221, 223)
            replaceLines(208, 220, "            restored(confirmed)", "            sameOwner && confirmed == DeletionSnapshot.Empty")
            replaceLines(203, 205, "        return synchronized(this) {")
            replaceLines(197, 198, "                    restored(DeletionSnapshot.IoFailure)")
            replaceLines(194, 195)
            replaceLines(171, 186, "    /** Revocation precedes the disk read. A parked drain can never claim a revoked token. */", "    suspend fun cancelUnsentHold(token: Hold, owner: AuthIdentityFence, read: suspend () -> DeletionSnapshot): Boolean {")
            replaceLines(139, 140)
            replaceLines(132, 133, "        if (old.destination == next) return")
            replaceLines(129, 131, "    private fun move(next: Destination) {")
            replaceLines(126, 127, "        move(next)")
            replaceLines(118, 123, "            DeletionSnapshot.Empty -> if (hold == null) Destination.Empty else Destination.Held")
            replaceLines(115, 116)
            replaceLines(108, 114)
            replaceLines(93, 107, "    @Synchronized")
            replaceLines(82, 88)
            replaceLines(49, 76)
            replaceLines(43, 45, "        fun forOwner(fence: AuthIdentityFence) = Permit(gate, revision, fence)")
            replaceLines(35, 41, "    class Permit(val gate: DeletionGate, val revision: Long, val owner: AuthIdentityFence? = null) : AbstractCoroutineContextElement(Key) {")
            replaceLines(29, 32)
            replaceLines(7, 9)
            replaceLines(3, 5)
        }
        restore("data/auth/AuthTransitionCoordinator.kt") {
            replaceLines(82, 92, "                    before()", "                    block()")
            replaceLines(52, 72, "    private suspend fun <T> handOff(before: () -> Unit, block: suspend () -> T): T {")
            replaceLines(18, 20, "    private val beforeTrackedTransition: () -> Unit = {}")
        }
        restore("data/entitlements/DeletionRecordStore.kt") {
            replaceLines(281, 297)
            replaceLines(261, 278, "        else {", "            val now = System.currentTimeMillis()", "            val record = DeletionRecord(owner.uid, owner.authGeneration, UUID.randomUUID().toString(),", "                DeletionPhase.REQUESTING_SERVER, 1, now, now, owner.uid, AuthObservation.OWNER, false, null,", "                0, owner.authGeneration, 0, false, null, null)", "            record to record")
            replaceLines(258, 259)
            replaceLines(201, 224)
            replaceLines(160, 197, "        admission.publishConfirmed(file.record?.let { DeletionSnapshot.Active(it) } ?: DeletionSnapshot.Empty)", "    }", "", "    private suspend fun <T> serialized(block: suspend () -> T): T? = withContext(Dispatchers.IO) {", "        mutex.withLock {", "            try {", "                block()", "            } catch (bad: CorruptionException) {", "                admission.publishConfirmed(DeletionSnapshot.Corrupt(bad.message ?: \"invalid deletion file\"))", "                null", "            } catch (failure: IOException) {", "                admission.publishConfirmed(DeletionSnapshot.IoFailure)", "                null", "            } catch (failure: java.nio.file.DirectoryIteratorException) {", "                admission.publishConfirmed(DeletionSnapshot.IoFailure)", "                null", "            } catch (failure: SecurityException) {", "                admission.publishConfirmed(DeletionSnapshot.IoFailure)", "                null", "            } catch (cancelled: CancellationException) {", "                admission.publishConfirmed(DeletionSnapshot.IoFailure)", "                throw cancelled", "            } catch (failure: RuntimeException) {", "                admission.publishConfirmed(DeletionSnapshot.IoFailure)", "                throw failure")
            replaceLines(120, 133)
            replaceLines(105, 109)
            replaceLines(82, 96)
        }
        restore("data/entitlements/PremiumAccessCoordinator.kt") {
            replaceLines(3429, 3432, "                return when (source.currentIdentity()) {")
            replaceLines(3423, 3426, "                if (started.generation != decisionGeneration || record.fence() != started.fence) return CandidateCheck.Stale")
            replaceLines(3339, 3341, "                started.generation != decisionGeneration ||")
            replaceLines(2220, 2230)
            replaceLines(2175, 2181, "                // The same requirement retried, not a new one.", "                raiseDemandLocked(retry.intent, independent = false)", "                armRecheckLocked(retry)")
            replaceLines(2135, 2136)
            replaceLines(2101, 2102)
            replaceLines(2097, 2098)
            replaceLines(2093, 2094, "            if (!accessAdmittedLocked()) return")
            replaceLines(2078, 2080, "        started: StartedQuery")
            replaceLines(2056, 2058, "        val userInvalidations: Long")
            replaceLines(1849, 1851, "        return context == standing.context &&")
            replaceLines(1705, 1706, "                apply(intent, result.outcome, answeredAs = null, started = started)")
            replaceLines(1701, 1702, "                apply(intent, result.outcome, result.identity, started)")
            replaceLines(1683, 1684)
            replaceLines(1676, 1682, "    private suspend fun fetchAndApply(intent: RefreshIntent, started: StartedQuery, token: () -> Long?) {")
            replaceLines(1663, 1664, "            fetchAndApply(queryIntent, started) { token }")
            replaceLines(1657, 1659, "                record.fence(), decisionGeneration, boundIdentityLocked(), order, probeEpoch, queryIntent, userAccessInvalidations")
            replaceLines(1639, 1640)
            replaceLines(1627, 1629)
            replaceLines(1599, 1600, "            if (!accessAdmittedLocked()) return")
            replaceLines(1592, 1594, "        requireProbeEpoch: Long? = null")
            replaceLines(1489, 1490, "    private data class ProbeRun(val owner: String, val epoch: Long)")
            replaceLines(1465, 1466, "        probeRunningForOwner = null")
            replaceLines(1457, 1458, "                    if (probeEpoch == run.epoch && probeRunningForOwner == run.owner) {", "                        probeRunningForOwner = null", "                    }")
            replaceLines(1445, 1450, "                    // The epoch travels with the call: the check above only narrows the window,", "                    // it does not close it.", "                    else -> refresh(RefreshIntent.FORCE_PREMIUM, requireProbeEpoch = run.epoch)")
            replaceLines(1444, 1444, "                    // Goal reached, or the server said no in a way a local true cannot reopen.")
            replaceLines(1441, 1443, "                if (mutex.withLock { probeEpoch != run.epoch }) return")
            replaceLines(1432, 1437, "            if (owner != live.ownerUid) return", "            // A later signal joins the running budget rather than restarting it, so repeated", "            // billing callbacks cannot extend the window indefinitely.", "            if (probeRunningForOwner == owner) return", "            probeRunningForOwner = owner", "            ProbeRun(owner, probeEpoch)")
            replaceLines(1429, 1430, "            if (!accessAdmittedLocked()) return")
            replaceLines(1420, 1421, "    private suspend fun runPropagationProbe() {")
            replaceLines(1415, 1416, "     * `Retry-After` is refused and folded into the queued retry. Passing")
            replaceLines(1401, 1408, "    fun onLocalPremiumSignal() {", "        scope.launch { runPropagationProbe() }")
            replaceLines(320, 322, "    /** The owner a probe is currently running for, or null. Single-flight, iOS parity. */", "    private var probeRunningForOwner: String? = null")
        }
        restore("data/remote/AuthenticatedApiService.kt") {
            replaceLines(469, 484)
        }
        restore("data/remote/AuthenticatedTransport.kt") {
            replaceLines(413, 447)
            replaceLines(345, 346, "        val permit = permitFor(firstSnapshot)")
            replaceLines(324, 325)
            replaceLines(319, 322, "    private fun permitFor(snapshot: AuthSnapshot): DeletionGate.Permit? {", "        val permit = DeletionGate.ticket() ?: return null", "        if (permit.revision != captureRevision || captures.none { it.get() === snapshot }) {")
            replaceLines(311, 312)
            replaceLines(190, 197)
            replaceLines(153, 154)
            replaceLines(35, 40)
            replaceLines(30, 31, "    val permit: DeletionGate.Permit? = null) {")
        }
        restore("di/EntitlementsModule.kt") {
            replaceLines(162, 174)
        }
        restore("di/NetworkModule.kt") {
            replaceLines(33, 36)
        }
        restore("service/PushRegistrationCoordinator.kt") {
            replaceLines(105, 110)
        }
        restore("subscription/SubscriptionManager.kt") {
            replaceLines(464, 465, "        private const val ENTITLEMENT_PREMIUM = \"premium\"")
            replaceLines(462, 462, "    private suspend fun Purchases.getCustomerInfoSuspend(): CustomerInfo =", "        suspendCancellableCoroutine { cont ->", "            getCustomerInfo(", "                object : ReceiveCustomerInfoCallback {", "                    override fun onReceived(customerInfo: CustomerInfo) {", "                        cont.resume(customerInfo)", "                    }", "", "                    override fun onError(error: PurchasesError) {", "                        cont.resumeWithException(PurchasesException(error))", "                    }", "                }", "            )", "        }", "")
            replaceLines(405, 433, "    fun isRevenueCatConfigured(): Boolean = BuildConfig.REVENUECAT_API_KEY.isNotBlank()")
            replaceLines(401, 402)
            replaceLines(394, 400)
            replaceLines(389, 391, "                        cont.resumeWithException(PurchasesException(error))")
            replaceLines(387, 388, "                    override fun onSuccess(customerInfo: CustomerInfo) {", "                        cont.resume(customerInfo)", "                    }", "")
            replaceLines(382, 385, "    private suspend fun syncPurchasesSuspend(): CustomerInfo =", "        suspendCancellableCoroutine { cont ->")
            replaceLines(378, 379, "            Log.e(TAG, \"Force sync failed\", e)")
            replaceLines(374, 377, "            val info = syncPurchasesSuspend()", "            _isPremium.value = info.entitlements[ENTITLEMENT_PREMIUM]?.isActive == true", "            Log.d(TAG, \"Force sync result: isPremium=\${_isPremium.value}\")")
            replaceLines(372, 373, "        if (!isRevenueCatConfigured()) return")
            replaceLines(370, 371, "    /** Google Play 상태를 RevenueCat에 강제 동기화 */")
            replaceLines(351, 352, "                    Log.e(TAG, \"Offerings 로드 실패\", e)")
            replaceLines(272, 273, "        authSession.incrementAndGet() // in-flight 콜백 무효화", "        authUid.set(null)", "        isAuthActive.set(false)")
            replaceLines(260, 263, "        val existingUid = authUid.get()", "        if (isAuthActive.get() && existingUid == uid) {", "            return authSession.get()", "        }", "", "        val session = authSession.incrementAndGet()", "        authUid.set(uid)", "        isAuthActive.set(true)")
            replaceLines(249, 250, "            if (expectedSession == null || expectedSession == authSession.get()) {", "                _isLoadingInitial.value = false", "            }")
            replaceLines(247, 248, "            Log.e(TAG, \"Failed to load subscription\", e)")
            replaceLines(243, 246, "            if (_isPremium.value) pushNotificationManager.rehydratePushTokenIfNeeded()")
            replaceLines(235, 237, "            _isPremium.value = info.entitlements[ENTITLEMENT_PREMIUM]?.isActive == true")
            replaceLines(231, 234, "            val info = customerInfo ?: Purchases.sharedInstance.getCustomerInfoSuspend()", "", "            // onAuthCompleted 도중 sign-out / 다른 계정 로그인 등이 발생하면 결과를 버린다.", "            if (expectedSession != null && expectedSession != authSession.get()) return", "            if (!isAuthActive.get()) return")
            replaceLines(225, 227, "        if (!isAuthActive.get()) {", "            Log.d(TAG, \"Ignore onAuthCompleted while signed out\")")
            replaceLines(221, 223, "        if (expectedSession != null && expectedSession != authSession.get()) {", "            Log.d(TAG, \"Ignore stale onAuthCompleted(session=\$expectedSession, current=\${authSession.get()})\")")
            replaceLines(210, 215, "    suspend fun onAuthCompleted(customerInfo: CustomerInfo? = null, session: Long? = null) {")
            replaceLines(208, 209)
            replaceLines(205, 207, "     * @param customerInfo logIn() 콜백에서 이미 받은 CustomerInfo. null이면 서버에서 재조회.")
            replaceLines(148, 203)
            replaceLines(140, 143, "            Purchases.sharedInstance.updatedCustomerInfoListener = UpdatedCustomerInfoListener { info ->", "                if (!isAuthActive.get()) return@UpdatedCustomerInfoListener", "                _isPremium.value = info.entitlements[ENTITLEMENT_PREMIUM]?.isActive == true", "            }")
            replaceLines(98, 103, "    /** sign-out 이후 늦게 도착한 customerInfo 업데이트로 premium이 되살아나는 것을 방지 */", "    private val isAuthActive = AtomicBoolean(false)", "", "    /** auth session(generation). 늦게 도착한 콜백이 현재 세션이 아니면 무시한다. */", "    private val authSession = AtomicLong(0)", "    private val authUid = AtomicReference<String?>(null)")
            replaceLines(80, 88, "        premiumAccessCoordinator.onLocalPremiumSignal()")
            replaceLines(51, 65)
            replaceLines(39, 50, "class SubscriptionManager @Inject constructor(", "    private val pushNotificationManager: PushNotificationManager,", "    private val premiumAccessCoordinator: PremiumAccessCoordinator")
            replaceLines(32, 38)
            replaceLines(25, 25, "import java.util.concurrent.atomic.AtomicReference")
            replaceLines(24, 24, "import java.util.concurrent.atomic.AtomicBoolean")
            replaceLines(15, 20)
            replaceLines(13, 14)
            replaceLines(12, 12, "import com.revenuecat.purchases.interfaces.UpdatedCustomerInfoListener")
            replaceLines(11, 11, "import com.revenuecat.purchases.interfaces.ReceiveCustomerInfoCallback")
            replaceLines(3, 3, "import com.jay.fxi.BuildConfig")
        }
        restore("ui/auth/AuthViewModel.kt") {
            replaceLines(329, 351)
            replaceLines(289, 298, "                unregister = { captured -> withTimeoutOrNull(unregisterDeadlineMillis) { unregister(captured) } },", "                invalidate = invalidate,")
            replaceLines(272, 276)
            replaceLines(250, 269, "    unregisterDeadlineMillis: Long = UNREGISTER_DEADLINE_MILLIS")
            replaceLines(228, 228, "", "    companion object {", "        private const val TAG = \"Auth\"", "    }")
            replaceLines(113, 119)
            replaceLines(105, 111)
            replaceLines(98, 100)
            replaceLines(97, 97, "                if (BuildConfig.REVENUECAT_API_KEY.isNotBlank()) {", "                    if (!Purchases.sharedInstance.isAnonymous) {", "                        try {", "                            Purchases.sharedInstance.logOut(", "                                object : ReceiveCustomerInfoCallback {", "                                    override fun onReceived(customerInfo: com.revenuecat.purchases.CustomerInfo) {", "                                        Log.d(TAG, \"RevenueCat logout success\")", "                                    }", "", "                                    override fun onError(error: PurchasesError) {", "                                        Log.e(TAG, \"RevenueCat logout failed: \$error\")", "                                    }", "                                }", "                            )", "                        } catch (e: Exception) {", "                            Log.e(TAG, \"RevenueCat logout failed\", e)", "                        }", "                    }", "                }", "")
            replaceLines(74, 77, "                    val session = subscriptionManager.beginAuthSession(user.uid)", "                    try {", "                        Purchases.sharedInstance.logIn(", "                            user.uid,", "                            object : LogInCallback {", "                                override fun onReceived(customerInfo: com.revenuecat.purchases.CustomerInfo, created: Boolean) {", "                                    Log.d(TAG, \"RevenueCat login success, created=\$created\")", "                                    viewModelScope.launch { subscriptionManager.onAuthCompleted(customerInfo, session) }", "                                }", "", "                                override fun onError(error: PurchasesError) {", "                                    Log.e(TAG, \"RevenueCat login failed: \$error\")", "                                    viewModelScope.launch { subscriptionManager.onAuthCompleted(session = session) }", "                                }", "                            }", "                        )", "                    } catch (e: Exception) {", "                        Log.e(TAG, \"RevenueCat login failed\", e)", "                        subscriptionManager.onAuthCompleted(session = session)", "                    }")
            replaceLines(40, 41)
            replaceLines(31, 31, "import com.revenuecat.purchases.Purchases", "import com.revenuecat.purchases.PurchasesError", "import com.revenuecat.purchases.interfaces.LogInCallback", "import com.revenuecat.purchases.interfaces.ReceiveCustomerInfoCallback")
            replaceLines(3, 3, "import android.util.Log")
        }
        restore("ui/screen/RootScreen.kt") {
            replaceLines(155, 259)
            replaceLines(118, 122, "                TextButton(onClick = app::readDeletionState) { Text(\"다시 읽기\") }")
            replaceLines(111, 112, "            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { Text(\"계정 삭제 대기 중\") }")
            replaceLines(98, 105)
        }
        restore("ui/settings/SettingsViewModel.kt") {
            replaceLines(218, 218, "                    } catch (cancelled: CancellationException) {", "                        throw cancelled", "                    } catch (e: Exception) {", "                        apiService.requireCurrent(deletionIntent)", "                        Log.w(TAG, \"RevenueCat logout failed\", e)")
            replaceLines(207, 217, "                    try {", "                        if (!Purchases.sharedInstance.isAnonymous) {", "                            Purchases.sharedInstance.logOut(", "                                object : ReceiveCustomerInfoCallback {", "                                    override fun onReceived(customerInfo: com.revenuecat.purchases.CustomerInfo) {", "                                        Log.d(TAG, \"RevenueCat logout success\")", "                                    }", "                                    override fun onError(error: PurchasesError) {", "                                        Log.w(TAG, \"RevenueCat logout failed: \$error\")", "                                    }", "                                }", "                            )")
            replaceLines(132, 144)
            replaceLines(100, 104)
            replaceLines(27, 27, "import com.revenuecat.purchases.Purchases", "import com.revenuecat.purchases.PurchasesError", "import com.revenuecat.purchases.interfaces.ReceiveCustomerInfoCallback")
        }
        restore("ui/subscription/PaywallScreen.kt") {
            replaceLines(325, 326, "                    androidx.compose.material3.TextButton(onClick = { showError = false }) {")
            replaceLines(323, 324, "                text = { Text(errorMessage ?: \"\") },")
            replaceLines(321, 322, "                onDismissRequest = { showError = false },")
            replaceLines(319, 320, "        if (showError && errorMessage != null) {")
            replaceLines(292, 294, "                        }", "                    )")
            replaceLines(288, 291, "                            override fun onError(error: PurchasesError) {", "                                isPurchasing = false", "                                errorMessage = userFriendlyErrorMessage(error)", "                                showError = true")
            replaceLines(287, 287, "                                // premium true → 자동 dismiss", "                            }")
            replaceLines(280, 286, "                    isPurchasing = true", "                    errorMessage = null", "", "                    Purchases.sharedInstance.restorePurchases(", "                        object : ReceiveCustomerInfoCallback {", "                            override fun onReceived(customerInfo: com.revenuecat.purchases.CustomerInfo) {", "                                isPurchasing = false", "                                val premium = customerInfo.entitlements[\"premium\"]?.isActive == true", "                                // A completed restore is not the same as \"found an active", "                                // subscription\" — only the active case is worth re-querying for.", "                                if (premium) subscriptionManager.onLocalPremiumSignal()", "                                if (!premium) {", "                                    errorMessage = \"복원할 구독이 없습니다\"", "                                    showError = true")
            replaceLines(254, 256, "                        }", "                    )")
            replaceLines(250, 252, "                            override fun onError(error: PurchasesError, userCancelled: Boolean) {", "                                isPurchasing = false", "                                if (!userCancelled) {", "                                    errorMessage = userFriendlyErrorMessage(error)", "                                    showError = true")
            replaceLines(249, 249, "                                // premium true → RootScreen의 isPremium 변화로 자동 dismiss", "                            }")
            replaceLines(237, 248, "                    isPurchasing = true", "                    errorMessage = null", "", "                    Purchases.sharedInstance.purchase(", "                        PurchaseParams.Builder(act, pkg).build(),", "                        object : PurchaseCallback {", "                            override fun onCompleted(", "                                storeTransaction: com.revenuecat.purchases.models.StoreTransaction,", "                                customerInfo: com.revenuecat.purchases.CustomerInfo", "                            ) {", "                                isPurchasing = false", "                                val premium = customerInfo.entitlements[\"premium\"]?.isActive == true", "                                // Signal only. The server decides; this just opens the re-query", "                                // window its caches may need. Non-suspend, so no scope is needed.", "                                if (premium) subscriptionManager.onLocalPremiumSignal()", "                                if (!premium) {", "                                    errorMessage = \"결제가 처리 중입니다. 잠시 후 앱을 다시 시작해주세요.\"", "                                    showError = true")
            replaceLines(151, 159, "    var isPurchasing by remember { mutableStateOf(false) }", "    var errorMessage by remember { mutableStateOf<String?>(null) }", "    var showError by remember { mutableStateOf(false) }")
            replaceLines(85, 134)
            replaceLines(76, 79)
            replaceLines(34, 35)
        }
        assertEquals(emptyList<String>(), PostS6ApprovedDelta.actualErrors(ledger103, files))
        files
    }

    private val expected106 get() = expectedS104.with("id", JsonPrimitive("S10-6"))
        .with("source_parent", JsonPrimitive(PostS6ApprovedDelta.S106_PARENT))
        .with("changed", JsonObject(s106Changed))
        .with("added", JsonObject(s106Added.mapValues { JsonPrimitive(it.value) }))

    @Test fun S106_F01_exactManifestLedgerAndSources() {
        val latest = json106
        assertEquals(json103.with("units", JsonArray(json103.getValue("units").jsonArray + expected106)), latest)
        assertEquals(expected106, latest.getValue("units").jsonArray.last())
        val ledger = ledger106
        assertEquals(ledger103.original + (s106Changed.keys - ledger103.original.keys).associateWith { s106Changed.getValue(it).str("from") } +
            s106Added.keys.associateWith { null }, ledger.original)
        assertEquals(ledger103.final + s106Changed.mapValues { it.value.str("to") } + s106Added, ledger.final)
        assertEquals(ledger103.lastFrom + s106Changed.mapValues { it.value.str("from") } + s106Added.keys.associateWith { null }, ledger.lastFrom)
        assertEquals(ledger103.added + s106Added.keys, ledger.added)
        val actual = sources106
        assertEquals(emptyList<String>(), PostS6ApprovedDelta.actualErrors(ledger, actual))
        assertEquals(pin106, PostS6ApprovedDelta.sha(raw106))
        fun forbidden(path: String) = path in PostS6ApprovedDelta.FORBIDDEN_PATHS || PostS6ApprovedDelta.FORBIDDEN_PREFIXES.any { path.startsWith(it) }
        for ((path, link) in s106Changed) {
            assertEquals(link.str("to"), PostS6ApprovedDelta.sha(actual.getValue(path)))
            assertEquals(ledger103.final[path] ?: productBase.getValue(path), link.str("from"))
            assertEquals(path, path in s106Forbidden, forbidden(path))
            if (!forbidden(path)) {
                assertTrue(path, link.str("from") in PostS6ApprovedDelta.NO_KRX_REVIEWED)
                assertFalse(PostS6ApprovedDelta.CORE_EXCEPTIONS.any { it.path == path && it.unitId == "S10-6" })
                for (bytes in listOf(sources103.getValue(path), actual.getValue(path))) {
                    assertFalse(path, Regex("(?i)krx").containsMatchIn(PostS6ApprovedDelta.codeAndStrings(bytes.toString(Charsets.UTF_8))))
                }
            }
        }
        for ((path, hash) in s106Added) {
            assertEquals(hash, PostS6ApprovedDelta.sha(actual.getValue(path)))
            assertFalse(path in sources103)
            assertEquals(path, path in s106AddedForbidden, forbidden(path))
            assertFalse(path, Regex("(?i)krx").containsMatchIn(PostS6ApprovedDelta.codeAndStrings(actual.getValue(path).toString(Charsets.UTF_8))))
        }
        assertEquals(emptyList<String>(), PostS6ApprovedDelta.actualErrors(ledger103, sources103))
    }

    @Test fun S106_F02_pinFailsFirstForEveryChangedTail() {
        val text = raw106.toString(Charsets.UTF_8)
        assertEquals(emptyList<String>(), errorsRaw(text, pin106))
        val start = text.lastIndexOf("\"id\": \"S10-6\"")
        assertTrue(start >= 0)
        val prefix = text.take(start)
        val tail = text.drop(start)
        for (value in listOf("S10-6", PostS6ApprovedDelta.S106_PARENT, expected106.str("approval_record_sha256")) + s106Changed.keys +
            s106Added.keys + s106Changed.values.flatMap { listOf(it.str("from"), it.str("to")) } + s106Added.values) {
            assertTrue(value in tail)
            assertEquals("approval-pin", errorsRaw(prefix + tail.replace(value, someHash), pin106).first())
        }
        assertEquals(listOf("approval-pin"), errorsRaw(text + " ", pin106))
    }

    @Test fun S106_pathExceptionsBindTheirRecordTheExactParentAndLink() {
        val last = expected106
        val rules = PostS6ApprovedDelta.CORE_EXCEPTIONS.filter { it.unitId == "S10-6" }
        assertEquals(s106Forbidden, rules.associate { it.path to it.approvalRecordSha256 })
        fun validate(tail: JsonObject) = errors(json103.with("units", JsonArray(json103.getValue("units").jsonArray + tail)))
        assertEquals(emptyList<String>(), validate(last))
        // The appendix approves its listed paths only: the Gate's exact link carried onto an out-of-list forbidden path is
        // refused by the path check itself (a from mismatch may be reported as well).
        val outside = base + "MainActivity.kt"
        val gateLink = s106Changed.getValue(base + "admission/DeletionGate.kt")
        assertTrue("forbidden $outside" in validate(last.with("changed",
            JsonObject(last.getValue("changed").jsonObject + (outside to gateLink)))))
        val actual = sources106
        for (rule in rules) {
            val entry = s106Changed.getValue(rule.path)
            assertEquals(listOf(entry.str("from"), entry.str("to"), PostS6ApprovedDelta.S106_PARENT), listOf(rule.from, rule.to, rule.sourceParent))
            for (bytes in listOf(sources103.getValue(rule.path), actual.getValue(rule.path))) {
                assertEquals("the KRX lines are unchanged", rule.krxLinesSha256, PostS6ApprovedDelta.krxLinesSha256(bytes.toString(Charsets.UTF_8)))
            }
            for (field in listOf("from", "to")) {
                val changed = last.getValue("changed").jsonObject.with(rule.path, entry.with(field, JsonPrimitive(someHash)))
                assertTrue("forbidden ${rule.path}" in validate(last.with("changed", changed)))
            }
            for (changed in listOf(last.with("id", JsonPrimitive("S10-other")), last.with("source_parent", JsonPrimitive(s91Parent)),
                last.with("approval_record_sha256", JsonPrimitive(s104Decision)))) {
                assertTrue("forbidden ${rule.path}" in validate(changed))
            }
        }
        val added = PostS6ApprovedDelta.ADDED_EXCEPTIONS.filter { it.unitId == "S10-6" }
        assertEquals(s106AddedForbidden, added.map { it.path }.toSet())
        for (rule in added) {
            assertEquals(s104Decision, rule.approvalRecordSha256)
            assertEquals(s106Added.getValue(rule.path), rule.to)
            assertTrue(rule.matches("S10-6", last, rule.path, rule.to, false))
            assertFalse(rule.matches("S10-6", last, rule.path, rule.to, true))
            assertFalse(rule.matches("S10-5", last, rule.path, rule.to, false))
            assertFalse(rule.matches("S10-6", last, rule.path, someHash, false))
            assertFalse(rule.copy(approvalRecordSha256 = last.str("approval_record_sha256")).matches("S10-6", last, rule.path, rule.to, false))
        }
        // The appendix is S10-6's own: the same record under the earlier unit is refused.
        val earlier = PostS6ApprovedDelta.ADDED_EXCEPTIONS.single { it.unitId == "S10-5" }
        assertTrue(earlier.matches("S10-5", expected105, earlier.path, earlier.to, false))
        assertFalse(earlier.copy(approvalRecordSha256 = PostS6ApprovedDelta.S106_APPENDIX)
            .matches("S10-5", expected105, earlier.path, earlier.to, false))
    }

    private val s103Parent = "c2d0c4ed04792611a18846a17e8fe29a285f972c"
    private val s103Changed get() = mapOf(
        base + "domain/model/NewsItem.kt" to changedEntry(
            "b2c10ffca09d6e3bb189dbb87cd22c102c272fb40b4728a6f6884183d251ac4d",
            "5b856d000eebefb1c65e776ac9a4969d34516f14453cf1217f5687421fcfc53b"),
        base + "ui/screen/NewsTabContent.kt" to changedEntry(
            "b2964add71afb78fe5b988e994da414588d2481c648ac9b6fd17e522bc7aba2a",
            "d5db71291df29385f4a87844ea36fa4ff1651a0b5c3f891a0fe2889c4228fb06"),
        base + "ui/screen/NewsDetailOverlay.kt" to changedEntry(
            "f5782d59ef9d2397281c30c14bc3975fe1281d823693344b0f13560b603a9ad3",
            "ff594943fadadae6239df47f6c108cf99c0bd31df1b6a83e715f26720d74aa68"),
        base + "ui/free/FreeNewsTab.kt" to changedEntry(
            "7f94fd1d98ba258f899ff0c513fd316e27375b1bcebe98a289cfde3ad7cf287c",
            "05000f9728a59db2cbe2f3d8e1e7fe10c710ec158e76b3fc9096445ba2c0bff3"),
        base + "ui/premium/view/PremiumTopicRoute.kt" to changedEntry(
            "167b01c0e2280475d7053b629b80f9080af85b575edf8eaa7510c4496e734d07",
            "264fde2d4f414b1bb074a6cda87df2705e572dd578e29c8034448d2f192250ce")
    )
    private val pin105 = "180b42147a589427ee443a29362f4612d77d664b3c964193befe104707ef1425"
    private val raw105: ByteArray by lazy {
        (PostS6ApprovedDelta.raw().toString(Charsets.UTF_8).substringBeforeLast(",\n    {\n      \"id\": \"S10-3\"") + "\n  ]\n}\n")
            .toByteArray().also { assertEquals(pin105, PostS6ApprovedDelta.sha(it)) }
    }
    private val json105 by lazy { Json.parseToJsonElement(raw105.toString(Charsets.UTF_8)).jsonObject }
    private val ledger105 by lazy {
        val (found, ledger) = PostS6ApprovedDelta.parse(raw105, inventory, s64b, pin105)
        assertEquals(emptyList<String>(), found)
        checkNotNull(ledger)
    }
    private val sources105 by lazy {
        val files = sources103.toMutableMap()
        fun restore(path: String, edits: MutableList<String>.() -> Unit) {
            val link = s103Changed.getValue(base + path)
            val bytes = files.getValue(base + path)
            assertEquals(link.str("to"), PostS6ApprovedDelta.sha(bytes))
            files[base + path] = bytes.restoreLines(edits).also { assertEquals(link.str("from"), PostS6ApprovedDelta.sha(it)) }
        }
        restore("domain/model/NewsItem.kt") {
            replaceLines(126, 126, "    return foldedHost == \"fx.kbstar.com\" || foldedHost == \"rreport.einfomax.co.kr\"")
            replaceLines(89, 122, "    if (host.isNullOrEmpty()) return false", "    val foldedHost = buildString(host.length) {")
            replaceLines(85, 88)
            replaceLines(39, 40, "        get() = resolvedContentType == NewsContentType.REPORT_PDF")
            replaceLines(37, 38)
            replaceLines(9, 11)
        }
        restore("ui/screen/NewsTabContent.kt") {
            replaceLines(256, 259, "                                } else {", "                                    onDetailOpen(link)")
            replaceLines(252, 254, "                                if (item.shouldOpenExternally) {", "                                    context.startActivity(")
            replaceLines(123, 126, "    onDetailOpen: (String) -> Unit")
            replaceLines(86, 107)
            replaceLines(49, 53)
            replaceLines(47, 48)
            replaceLines(2, 4)
        }
        restore("ui/screen/NewsDetailOverlay.kt") {
            replaceLines(207, 207, "// KB 배너 제거 + 공유 버튼 숨김 JS", "// 배너: iOS와 동일 selector", "// 공유: Android WebView에서 동작하지 않는 공유 기능 제거 (broken path 차단)", "private const val KB_BANNER_REMOVAL_JS = \"\"\"", "(function() {", "    function hideElements() {", "        var sels = [", "            '.header-mo.mo-device-only-header', '.wrap-header-top', '.header-banner',", "            '.wrap-share', '.butn-share', '#mobilePop'", "        ];", "        sels.forEach(function(s) {", "            document.querySelectorAll(s).forEach(function(el) { el.style.display = 'none'; });", "        });", "    }", "    hideElements();", "    var obs = new MutationObserver(function() { hideElements(); });", "    if (document.body) {", "        obs.observe(document.body, { childList: true, subtree: true });", "    }", "})();", "\"\"\"", "", "")
            replaceLines(158, 158, "                        // KB 호스트도 iOS처럼 직접 URL 로드 (loadDataWithBaseURL 제거)", "                        // 배너 제거는 onPageFinished에서 JS 주입으로 처리")
            replaceLines(131, 131, "", "                                // KB 호스트: 배너 제거 JS 주입", "                                if (isKBHost) {", "                                    view?.evaluateJavascript(KB_BANNER_REMOVAL_JS, null)", "                                }")
            replaceLines(118, 119, "                        // KB 호스트: HTTPS 페이지 내 HTTP 이미지(newsimage.einfomax.co.kr) 허용", "                        if (isKBHost) {", "                            settings.mixedContentMode = android.webkit.WebSettings.MIXED_CONTENT_ALWAYS_ALLOW", "                        }")
            replaceLines(81, 81, "    val isKBHost = remember(parsedUri) { parsedUri.host == \"fx.kbstar.com\" }")
            replaceLines(66, 77)
            replaceLines(56, 59, " * - KB 호스트에서만 앱 배너 제거 JS 주입")
            replaceLines(39, 40)
            replaceLines(35, 36)
            replaceLines(6, 7)
        }
        restore("ui/free/FreeNewsTab.kt") {
            replaceLines(54, 57, "            onDetailOpen = { detailUrl = it }")
        }
        restore("ui/premium/view/PremiumTopicRoute.kt") {
            replaceLines(221, 223, "                            }")
        }
        assertEquals(emptyList<String>(), PostS6ApprovedDelta.actualErrors(ledger105, files))
        files
    }

    private val expected103 get() = expectedS104.with("id", JsonPrimitive("S10-3"))
        .with("source_parent", JsonPrimitive(s103Parent))
        .with("changed", JsonObject(s103Changed))
        .with("added", JsonObject(emptyMap()))

    @Test fun S103_F01_exactNewsSuccessorsAndLedger() {
        val latest = json103
        assertEquals(json105.with("units", JsonArray(json105.getValue("units").jsonArray + expected103)), latest)
        assertEquals(expected103, latest.getValue("units").jsonArray.last())
        val ledger = ledger103
        assertEquals(ledger105.original + (s103Changed.keys - ledger105.original.keys).associateWith { s103Changed.getValue(it).str("from") },
            ledger.original)
        assertEquals(ledger105.final + s103Changed.mapValues { it.value.str("to") }, ledger.final)
        assertEquals(ledger105.lastFrom + s103Changed.mapValues { it.value.str("from") }, ledger.lastFrom)
        assertEquals(ledger105.added, ledger.added)
        val actual = sources103
        assertEquals(emptyList<String>(), PostS6ApprovedDelta.actualErrors(ledger, actual))
        for ((path, link) in s103Changed) {
            assertEquals(link.str("to"), PostS6ApprovedDelta.sha(actual.getValue(path)))
            assertEquals(ledger105.final[path] ?: productBase.getValue(path), link.str("from"))
            assertFalse(path in PostS6ApprovedDelta.FORBIDDEN_PATHS || PostS6ApprovedDelta.FORBIDDEN_PREFIXES.any { path.startsWith(it) })
            assertTrue(link.str("from") in PostS6ApprovedDelta.NO_KRX_REVIEWED)
            assertFalse(PostS6ApprovedDelta.CORE_EXCEPTIONS.any { it.path == path &&
                !(path == route && (it.unitId == "S10-37" || it.unitId == "S10-40")) })
            for (bytes in listOf(sources105.getValue(path), actual.getValue(path))) {
                assertFalse(Regex("(?i)krx").containsMatchIn(bytes.toString(Charsets.UTF_8)))
            }
        }
        assertFalse(PostS6ApprovedDelta.CORE_EXCEPTIONS.any { it.unitId == "S10-3" })
        assertFalse(PostS6ApprovedDelta.ADDED_EXCEPTIONS.any { it.unitId == "S10-3" })
        assertEquals(pin103, PostS6ApprovedDelta.sha(raw103))
        assertEquals(emptyList<String>(), PostS6ApprovedDelta.actualErrors(ledger105, sources105))
    }

    @Test fun S103_F02_pinFailsFirstForEveryChangedTail() {
        val text = raw103.toString(Charsets.UTF_8)
        assertEquals(emptyList<String>(), errorsRaw(text, pin103))
        val start = text.lastIndexOf("\"id\": \"S10-3\"")
        assertTrue(start >= 0)
        val prefix = text.take(start)
        val tail = text.drop(start)
        for (value in listOf("S10-3", s103Parent, expected103.str("approval_record_sha256")) + s103Changed.keys +
            s103Changed.values.flatMap { listOf(it.str("from"), it.str("to")) }) {
            assertTrue(value in tail)
            assertEquals("approval-pin", errorsRaw(prefix + tail.replace(value, someHash), pin103).first())
        }
        assertEquals(listOf("approval-pin"), errorsRaw(text + " ", pin103))
    }

    // --- S10-7: the free settings' entry, policy, owner gate and coordinated deletion; the app's own sign-out port ---------
    private val s107Changed get() = mapOf(
        base + "ui/auth/AuthViewModel.kt" to changedEntry(
            "6a96f3e97c5affcbab3a1d005b8ab993349e16cc6d0644c73426765e6c468092",
            "a54148623de5d9d2c81e39ba49d8249d8a27ba72592a6815fdfd31a9573a888d"),
        base + "ui/free/FreeSnapshotRoute.kt" to changedEntry(
            "dc307960d21fa48f7e0ca450fefc0cc59447c2d1fd7541e0f8c00c018e12f11c",
            "50837949e8310efa8103b7ae085d5b233eba50b696a1521eb8c3b68dcae0fb8c"),
        base + "ui/free/FreeSnapshotScreen.kt" to changedEntry(
            "45df86ccc37fb7892c39de8b6aef220056a1d0a4c59bad3d73e14ace0d38af9a",
            "56897ea9ee73cd8b0f024c4dc84de65f891253601151a54b3d5532592e011540"),
        base + "ui/settings/SettingsScreen.kt" to changedEntry(
            "9ab5c15f8a78e83f834e3d1837147f5b511522825ef7c7c00dce7555bca7b063",
            "9c19961a2bf7ccbd1408eb9e1a7fb5d1742560735ad5b7a5cdc94fe28cc4764c"),
        base + "ui/settings/SettingsViewModel.kt" to changedEntry(
            "5bad97a61b69832c6157b8e616047b46c4072e8ca520497b311349fcd46b25eb",
            "ab0c6778fc65624c912151059f7a1a730ff77e9e0e58a24870af62449a575894")
    )
    private val s107Added get() = mapOf(
        base + "ui/auth/AuthSdkSignOut.kt" to "53576a32c7f77ca351b9a1355acbe5e15dbc68d4e5338c40c4e2e795890b2a29"
    )
    private val pin106 = "2202da5de8056c218a2b10e52a2b8cc28d235139589c4738166c24c1de8ea71c"
    private val raw106: ByteArray by lazy {
        (PostS6ApprovedDelta.raw().toString(Charsets.UTF_8).substringBeforeLast(",\n    {\n      \"id\": \"S10-7\"") + "\n  ]\n}\n")
            .toByteArray().also { assertEquals(pin106, PostS6ApprovedDelta.sha(it)) }
    }
    private val json106 by lazy { Json.parseToJsonElement(raw106.toString(Charsets.UTF_8)).jsonObject }
    private val ledger106 by lazy {
        val (found, ledger) = PostS6ApprovedDelta.parse(raw106, inventory, s64b, pin106)
        assertEquals(emptyList<String>(), found)
        checkNotNull(ledger)
    }

    /** The sources as S10-6 landed them: S10-7's addition removed and each change taken back to its from bytes. */
    private val sources106 by lazy {
        val files = sources107.toMutableMap()
        for ((path, hash) in s107Added) assertEquals(hash, PostS6ApprovedDelta.sha(checkNotNull(files.remove(path)) { "missing $path" }))
        fun restore(path: String, edits: MutableList<String>.() -> Unit) {
            val link = s107Changed.getValue(base + path)
            val bytes = files.getValue(base + path)
            assertEquals(link.str("to"), PostS6ApprovedDelta.sha(bytes))
            files[base + path] = bytes.restoreLines(edits).also { assertEquals(link.str("from"), PostS6ApprovedDelta.sha(it)) }
        }
        restore("ui/auth/AuthViewModel.kt") {
            replaceLines(249, 256)
            replaceLines(226, 231, "                signOut = { auth.signOut() }")
            replaceLines(204, 218)
            replaceLines(56, 59, "    private val premiumAccessCoordinator: PremiumAccessCoordinator")
        }
        restore("ui/free/FreeSnapshotRoute.kt") {
            replaceLines(194, 245, "    FreeSnapshotScreen(", "        state = shown,", "        userInfo = userInfo?.takeIf { it.uid == uid },", "        onSelectTab = viewModel::selectTab,", "        onSelectPeriod = viewModel::selectPeriod,", "        onToggleSeries = viewModel::toggleSeries,", "        onApplyRowPreference = viewModel::applyRowPreference,", "        onSignOut = onSignOut,", "        onSubscribe = onSubscribe,", "        modifier = modifier", "    )")
            replaceLines(149, 158, "    modifier: Modifier = Modifier")
            replaceLines(145, 146, "    onSignOut: () -> Unit,")
            replaceLines(42, 142, "/** Root retains ownership of auth/access and overlays; no premium services are resolved here. */")
            replaceLines(26, 41)
            replaceLines(22, 25)
            replaceLines(17, 18)
            replaceLines(11, 16)
            replaceLines(2, 6)
        }
        restore("ui/free/FreeSnapshotScreen.kt") {
            replaceLines(679, 685)
            replaceLines(159, 162, "            TextButton(onClick = onSignOut) { Text(\"로그아웃\") }")
            replaceLines(95, 96, "    onSignOut: () -> Unit,")
            replaceLines(82, 88, "/** Renders sanitized hourly data only. No live tail, request status inference, or premium VM. */")
            replaceLines(60, 61)
            replaceLines(40, 42)
            replaceLines(35, 37)
        }
        restore("ui/settings/SettingsScreen.kt") {
            replaceLines(496, 497, "                    if (serverDeletedButFirebaseFailed) {")
            replaceLines(472, 483, "                        SectionDivider()", "                        SettingsRow(", "                            icon = Icons.Filled.PersonOff,", "                            iconColor = SecondaryText,", "                            label = \"계정삭제\",", "                            labelColor = SecondaryText,", "                            onClick = { if (!isDeleting) onDeleteAccount() }", "                        )")
            replaceLines(437, 438, "    onDeleteAccount: () -> Unit")
            replaceLines(435, 436, "    serverDeletedButFirebaseFailed: Boolean,")
            replaceLines(356, 360, "        val notificationAction = rememberNotificationPermissionAction()", "        if (notificationAction.needsAction) {")
            replaceLines(336, 338, "    onNavigatePrivacyPolicy: () -> Unit")
            replaceLines(310, 313, "                    if (activity != null) {", "                        settingsViewModel.deleteAccount(activity)", "                    }")
            replaceLines(236, 241, "                        onDeleteAccount = { deleteConfirmStep = 1 }")
            replaceLines(234, 235, "                        serverDeletedButFirebaseFailed = serverDeletedButFirebaseFailed,")
            replaceLines(215, 216)
            replaceLines(172, 174)
            replaceLines(160, 164)
            replaceLines(110, 158)
        }
        restore("ui/settings/SettingsViewModel.kt") {
            replaceLines(125, 146)
        }
        assertEquals(emptyList<String>(), PostS6ApprovedDelta.actualErrors(ledger106, files))
        files
    }

    private val expected107 get() = expectedS104.with("id", JsonPrimitive("S10-7"))
        .with("source_parent", JsonPrimitive(PostS6ApprovedDelta.S107_PARENT))
        .with("changed", JsonObject(s107Changed))
        .with("added", JsonObject(s107Added.mapValues { JsonPrimitive(it.value) }))

    @Test fun S107_F01_exactManifestLedgerAndSources() {
        val latest = json107
        assertEquals(json106.with("units", JsonArray(json106.getValue("units").jsonArray + expected107)), latest)
        assertEquals(expected107, latest.getValue("units").jsonArray.last())
        val ledger = ledger107
        assertEquals(ledger106.original + (s107Changed.keys - ledger106.original.keys).associateWith { s107Changed.getValue(it).str("from") } +
            s107Added.keys.associateWith { null }, ledger.original)
        assertEquals(ledger106.final + s107Changed.mapValues { it.value.str("to") } + s107Added, ledger.final)
        assertEquals(ledger106.lastFrom + s107Changed.mapValues { it.value.str("from") } + s107Added.keys.associateWith { null }, ledger.lastFrom)
        assertEquals(ledger106.added + s107Added.keys, ledger.added)
        val actual = sources107
        assertEquals(emptyList<String>(), PostS6ApprovedDelta.actualErrors(ledger, actual))
        assertEquals(pin107, PostS6ApprovedDelta.sha(raw107))
        fun forbidden(path: String) = path in PostS6ApprovedDelta.FORBIDDEN_PATHS || PostS6ApprovedDelta.FORBIDDEN_PREFIXES.any { path.startsWith(it) }
        for ((path, link) in s107Changed) {
            assertEquals(link.str("to"), PostS6ApprovedDelta.sha(actual.getValue(path)))
            assertEquals(ledger106.final[path] ?: productBase.getValue(path), link.str("from"))
            assertFalse(path, forbidden(path))
            assertTrue(path, link.str("from") in PostS6ApprovedDelta.NO_KRX_REVIEWED)
            assertFalse(path, PostS6ApprovedDelta.CORE_EXCEPTIONS.any { it.path == path })
            for (bytes in listOf(sources106.getValue(path), actual.getValue(path))) {
                assertFalse(path, Regex("(?i)krx").containsMatchIn(bytes.toString(Charsets.UTF_8)))
            }
        }
        for ((path, hash) in s107Added) {
            assertEquals(hash, PostS6ApprovedDelta.sha(actual.getValue(path)))
            assertFalse(path in sources106)
            assertFalse(path, forbidden(path))
            assertFalse(path, Regex("(?i)krx").containsMatchIn(actual.getValue(path).toString(Charsets.UTF_8)))
        }
        assertFalse(PostS6ApprovedDelta.CORE_EXCEPTIONS.any { it.unitId == "S10-7" })
        assertFalse(PostS6ApprovedDelta.ADDED_EXCEPTIONS.any { it.unitId == "S10-7" })
        assertEquals(emptyList<String>(), PostS6ApprovedDelta.actualErrors(ledger106, sources106))
    }

    @Test fun S107_F02_pinFailsFirstForEveryChangedTail() {
        val text = raw107.toString(Charsets.UTF_8)
        assertEquals(emptyList<String>(), errorsRaw(text, pin107))
        val start = text.lastIndexOf("\"id\": \"S10-7\"")
        assertTrue(start >= 0)
        val prefix = text.take(start)
        val tail = text.drop(start)
        for (value in listOf("S10-7", PostS6ApprovedDelta.S107_PARENT, expected107.str("approval_record_sha256")) + s107Changed.keys +
            s107Added.keys + s107Changed.values.flatMap { listOf(it.str("from"), it.str("to")) } + s107Added.values) {
            assertTrue(value in tail)
            assertEquals("approval-pin", errorsRaw(prefix + tail.replace(value, someHash), pin107).first())
        }
        assertEquals(listOf("approval-pin"), errorsRaw(text + " ", pin107))
    }

    // --- P3i-1: the dormant purge settlement engine, the first forbidden addition with pinned KRX lines ----------------
    // Scope decision R4c/S10/p3i/decision_p3i1_s6_added_krx.r1.md (Claude + Astra, under S6 freeze condition 4).
    private val p3i1Engine = base + "data/entitlements/purge/PurgeSettlementEngine.kt"
    private val p3i1Added get() = mapOf(p3i1Engine to "ddb010bc315e84c4c6023646df6e59585956feb1f6167d3990e9138f086b9e91")
    private val p3i1KrxLines = "0b5b33a769c80a55a53f93911c465d14a83d27d12982db1ea8eefaf4754674f2"
    private val p3i1Decision = "75690094c9475a39b35dda6bfd43563d28ad375d0a19c8abd026c62fc37530b8"
    private val pin107 = "14192c8c7aab73003d16c70dd07ccffdf84f846b1a0723042f05d38d1526b19a"
    private val raw107: ByteArray by lazy {
        (PostS6ApprovedDelta.raw().toString(Charsets.UTF_8).substringBeforeLast(",\n    {\n      \"id\": \"P3i-1\"") + "\n  ]\n}\n")
            .toByteArray().also { assertEquals(pin107, PostS6ApprovedDelta.sha(it)) }
    }
    private val json107 by lazy { Json.parseToJsonElement(raw107.toString(Charsets.UTF_8)).jsonObject }
    private val ledger107 by lazy {
        val (found, ledger) = PostS6ApprovedDelta.parse(raw107, inventory, s64b, pin107)
        assertEquals(emptyList<String>(), found)
        checkNotNull(ledger)
    }

    /** The sources as S10-7 landed them (S10-8 changed tests only): P3i-1's one addition removed. */
    private val sources107 by lazy {
        val files = sourcesP3i1.toMutableMap()
        for ((path, hash) in p3i1Added) assertEquals(hash, PostS6ApprovedDelta.sha(checkNotNull(files.remove(path)) { "missing $path" }))
        assertEquals(emptyList<String>(), PostS6ApprovedDelta.actualErrors(ledger107, files))
        files
    }

    private val expectedP3i1 get() = JsonObject(mapOf(
        "id" to JsonPrimitive("P3i-1"),
        "source_parent" to JsonPrimitive(PostS6ApprovedDelta.P3I1_PARENT),
        "approval_record_sha256" to JsonPrimitive(p3i1Decision),
        "changed" to JsonObject(emptyMap()),
        "added" to JsonObject(p3i1Added.mapValues { JsonPrimitive(it.value) })))

    @Test fun P3I1_F01_exactManifestLedgerAndSources() {
        val latest = jsonP3i1
        assertEquals(json107.with("units", JsonArray(json107.getValue("units").jsonArray + expectedP3i1)), latest)
        assertEquals(expectedP3i1, latest.getValue("units").jsonArray.last())
        val ledger = ledgerP3i1
        assertEquals(ledger107.original + p3i1Added.keys.associateWith { null }, ledger.original)
        assertEquals(ledger107.final + p3i1Added, ledger.final)
        assertEquals(ledger107.lastFrom + p3i1Added.keys.associateWith { null }, ledger.lastFrom)
        assertEquals(ledger107.added + p3i1Added.keys, ledger.added)
        assertEquals("P3I1: only the engine's link carries pinned KRX lines", setOf(p3i1Engine), ledger.lastAddedKrx.keys)
        assertTrue("P3I1: nothing before it did", ledger107.lastAddedKrx.isEmpty())
        val actual = sourcesP3i1
        assertEquals(emptyList<String>(), PostS6ApprovedDelta.actualErrors(ledger, actual))
        assertEquals(pinP3i1, PostS6ApprovedDelta.sha(rawP3i1))
        val text = actual.getValue(p3i1Engine).toString(Charsets.UTF_8)
        assertEquals(p3i1Added.getValue(p3i1Engine), PostS6ApprovedDelta.sha(actual.getValue(p3i1Engine)))
        assertEquals(p3i1KrxLines, PostS6ApprovedDelta.krxLinesSha256(text))
        assertTrue("P3I1 premise: the engine does name KRX", Regex("(?i)krx").containsMatchIn(PostS6ApprovedDelta.codeAndStrings(text)))
        assertFalse(p3i1Engine in sources107)
        assertTrue("P3I1 premise: a forbidden path", PostS6ApprovedDelta.FORBIDDEN_PREFIXES.any { p3i1Engine.startsWith(it) })
        val exception = PostS6ApprovedDelta.ADDED_EXCEPTIONS.single { it.unitId == "P3i-1" }
        assertEquals(listOf(PostS6ApprovedDelta.P3I1_PARENT, p3i1Decision, p3i1Engine, p3i1Added.getValue(p3i1Engine), p3i1KrxLines),
            listOf(exception.sourceParent, exception.approvalRecordSha256, exception.path, exception.to, exception.krxLinesSha256))
        assertEquals(exception, ledger.lastAddedKrx.getValue(p3i1Engine))
        assertFalse(PostS6ApprovedDelta.CORE_EXCEPTIONS.any { it.unitId == "P3i-1" })
    }

    @Test fun P3I1_F02_pinFailsFirstForEveryChangedTail() {
        val text = rawP3i1.toString(Charsets.UTF_8)
        assertEquals(emptyList<String>(), errorsRaw(text, pinP3i1))
        val start = text.lastIndexOf("\"id\": \"P3i-1\"")
        assertTrue(start >= 0)
        val prefix = text.take(start)
        val tail = text.drop(start)
        for (value in listOf("P3i-1", PostS6ApprovedDelta.P3I1_PARENT, p3i1Decision) + p3i1Added.keys + p3i1Added.values) {
            assertTrue(value in tail)
            assertEquals("approval-pin", errorsRaw(prefix + tail.replace(value, someHash), pinP3i1).first())
        }
        assertEquals(listOf("approval-pin"), errorsRaw(text + " ", pinP3i1))
    }

    @Test fun P3I1_F03_withoutTheFilePinEachFieldStillBindsTheException() {
        val text = rawP3i1.toString(Charsets.UTF_8)
        assertEquals(emptyList<String>(), errorsRaw(text))
        val start = text.lastIndexOf("\"id\": \"P3i-1\"")
        val prefix = text.take(start)
        val tail = text.drop(start)
        for ((label, edited) in listOf(
            "unit" to tail.replace("\"id\": \"P3i-1\"", "\"id\": \"P3i-2\""),
            "parent" to tail.replace(PostS6ApprovedDelta.P3I1_PARENT, "0".repeat(39) + "1"),
            "approval" to tail.replace(p3i1Decision, someHash),
            "to" to tail.replace(p3i1Added.getValue(p3i1Engine), someHash),
            "path" to tail.replace(p3i1Engine, base + "data/entitlements/purge/PurgeSettlementEngine2.kt")
        )) {
            val errors = errorsRaw(prefix + edited)
            assertTrue("P3I1: a different $label is not excepted, got $errors", errors.any { it.startsWith("forbidden ") })
        }
        val existing = base + "data/entitlements/DeletionRecord.kt"
        assertTrue("P3I1 premise: an existing path", existing in ledgerP3i1.final)
        assertTrue(errorsRaw(prefix + tail.replace(p3i1Engine, existing)).contains("added-existing $existing"))
    }

    @Test fun P3I1_F04_thePinnedLinesAreCheckedApartFromTheFileHash() {
        val ledger = ledgerP3i1
        val actual = sourcesP3i1
        val engine = actual.getValue(p3i1Engine).toString(Charsets.UTF_8)
        fun errors(text: String) = PostS6ApprovedDelta.actualErrors(ledger, actual + (p3i1Engine to text.toByteArray()))
        val key = "\"krx_capability_epoch\""
        assertTrue("P3I1 premise: the key line", engine.contains(key))
        for ((label, text) in listOf(
            "a KRX code line changed" to engine.replace(key, "\"krx_capability_epoch_v2\""),
            "a KRX code line removed" to engine.lines().filterNot { it.contains(key) }.joinToString("\n"),
            "a KRX string line added" to engine + "\nprivate const val P3I1_PROBE = \"krx\"\n"
        )) assertEquals("P3I1: $label", listOf("actual-hash $p3i1Engine", "added-krx-lines $p3i1Engine"), errors(text))
        for ((label, text) in listOf(
            "a code change without KRX" to engine.replace("\"read_barrier\"", "\"read_barrier_v2\""),
            "a KRX word in a comment only" to engine + "\n// krx\n"
        )) assertEquals("P3I1: $label", listOf("actual-hash $p3i1Engine"), errors(text))
        val plain = base + "data/entitlements/DeletionRecord.kt"
        val withKrx = actual.getValue(plain).toString(Charsets.UTF_8) + "\nprivate const val P3I1_PROBE = \"krx\"\n"
        assertEquals("P3I1: an addition without a pin stays KRX-free", listOf("actual-hash $plain", "krx-reference $plain"),
            PostS6ApprovedDelta.actualErrors(ledger, actual + (plain to withKrx.toByteArray())))
        val superseded = PostS6ApprovedDelta.Ledger(ledger.original, ledger.final, ledger.lastFrom + (p3i1Engine to someHash),
            ledger.lastAddedKrx)
        assertEquals("P3I1: the pin binds only while the addition is the path's last link", listOf("krx-reference $p3i1Engine"),
            PostS6ApprovedDelta.actualErrors(superseded, actual))
    }

    // P3i-2 settles the legacy local caches in one land on top of P3i-1.
    private val p3i2Changed get() = mapOf(
        base + "data/local/CacheService.kt" to changedEntry(
            "16c70a58612eb218e256cba9af338503783325070e52dcdef80ecd410a6b9dca",
            "02820fd4c0b411a46160a8ff19f573b7d970165ed85a43c33fe82e8832113ef3"),
        base + "data/local/GraphCacheMigration.kt" to changedEntry(
            "7f9af54c77279d2f7c36a187eba40f14195f072b9e8c45b11a15d31a31cd16c5",
            "35e9424af960b6a9f61c1bcc519573bdb6e5ce0e03f249e8d2451397749fe2cf"),
        base + "data/local/LastBankSelectionMigration.kt" to changedEntry(
            "406880ab25ebfdc0ab2263e1180731698521697bf21a40b7a95178c939e1ac58",
            "a63aa30e498729f2fbc5062fd2f8d1b66a4511c76af5eb4ca997cc1909d6af88"),
        base + "data/local/RatesCacheMigration.kt" to changedEntry(
            "6768b018b58cb809a9d3c30a34d6ffb617dcc23739755c7e3f5da59f709972d8",
            "534ad86ef6239b92500b3feb3b02a6f40004bc5b2d25a41fe1b91e9e4ef37c15")
    )
    private val p3i2Added get() = mapOf(
        base + "data/local/CutoverSettlement.kt" to "2add4ed40d37e0fb72775e67e2a6ed134d23a6995e8611ed550dd632540ed13f",
        base + "data/local/NewsCacheRetention.kt" to "c7b346f517deec2f71e79e3634ddb0bbed424564a9219456fd011a8a8ae46d3d"
    )

    private val pinP3i1 = "83aea94a0adb5cfd1847704e55a9fc6d5619096dea4572baead52ca8a26857f6"
    private val rawP3i1 by lazy {
        (PostS6ApprovedDelta.raw().toString(Charsets.UTF_8).substringBeforeLast(",\n    {\n      \"id\": \"P3i-2\"") + "\n  ]\n}\n")
            .toByteArray().also { assertEquals(pinP3i1, PostS6ApprovedDelta.sha(it)) }
    }
    private val jsonP3i1 by lazy { Json.parseToJsonElement(rawP3i1.toString(Charsets.UTF_8)).jsonObject }
    private val ledgerP3i1 by lazy {
        val (found, ledger) = PostS6ApprovedDelta.parse(rawP3i1, inventory, s64b, pinP3i1)
        assertEquals(emptyList<String>(), found)
        checkNotNull(ledger)
    }

    /** Reconstruct P3i-1 from the verified successors using the parent lines at e33e2752. */
    private val sourcesP3i1 by lazy {
        val files = sourcesP3i2.toMutableMap()
        for ((path, hash) in p3i2Added) {
            assertEquals(path, hash, PostS6ApprovedDelta.sha(checkNotNull(files.remove(path)) { "missing $path" }))
        }
        fun restore(relative: String, edits: MutableList<String>.() -> Unit) {
            val path = base + relative
            val link = p3i2Changed.getValue(path)
            val bytes = files.getValue(path)
            assertEquals(path, link.str("to"), PostS6ApprovedDelta.sha(bytes))
            files[path] = bytes.restoreLines(edits).also { assertEquals(path, link.str("from"), PostS6ApprovedDelta.sha(it)) }
        }
        restore("data/local/CacheService.kt") {
            replaceLines(44, 66)
        }
        restore("data/local/GraphCacheMigration.kt") {
            replaceLines(154, 160)
            replaceLines(151, 152, "        val remaining = dir.listFiles()?.map { it.name }?.filter(matches)")
            replaceLines(138, 145, "        if (!dir.exists()) return GraphLegacySweep()", "        val present = dir.listFiles() ?: return GraphLegacySweep(unreadableDir = dir.path)")
            replaceLines(131, 132, "    private fun sweep(target: LegacyMigrationTarget): GraphLegacySweep {")
            replaceLines(89, 99)
            replaceLines(2, 3)
        }
        restore("data/local/LastBankSelectionMigration.kt") {
            replaceLines(24, 27)
            replaceLines(4, 5)
        }
        restore("data/local/RatesCacheMigration.kt") {
            replaceLines(35, 38)
            replaceLines(7, 8)
        }
        assertEquals(emptyList<String>(), PostS6ApprovedDelta.actualErrors(ledgerP3i1, files))
        files
    }

    private val pinP3i2 = "319b83a627a62585cc72b94e3ae45af441340e09f2d2cf799802e37c24dcbcd7"
    private val rawP3i2 by lazy {
        (PostS6ApprovedDelta.raw().toString(Charsets.UTF_8).substringBeforeLast(",\n    {\n      \"id\": \"P3i-3\"") + "\n  ]\n}\n")
            .toByteArray().also { assertEquals(pinP3i2, PostS6ApprovedDelta.sha(it)) }
    }
    private val jsonP3i2 by lazy { Json.parseToJsonElement(rawP3i2.toString(Charsets.UTF_8)).jsonObject }
    private val ledgerP3i2 by lazy {
        val (found, ledger) = PostS6ApprovedDelta.parse(rawP3i2, inventory, s64b, pinP3i2)
        assertEquals(emptyList<String>(), found)
        checkNotNull(ledger)
    }

    @Test fun P3I2_F01_exactManifestLedgerAndSources() {
        val latest = jsonP3i2
        val expected = JsonObject(mapOf(
            "id" to JsonPrimitive("P3i-2"),
            "source_parent" to JsonPrimitive(PostS6ApprovedDelta.P3I2_PARENT),
            "approval_record_sha256" to JsonPrimitive(PostS6ApprovedDelta.P3I2_DECISION),
            "changed" to JsonObject(p3i2Changed),
            "added" to JsonObject(p3i2Added.mapValues { JsonPrimitive(it.value) })))
        assertEquals(jsonP3i1.with("units", JsonArray(jsonP3i1.getValue("units").jsonArray + expected)), latest)
        assertEquals(pinP3i2, PostS6ApprovedDelta.sha(rawP3i2))

        val before = ledgerP3i1
        val ledger = ledgerP3i2
        val from = p3i2Changed.mapValues { it.value.str("from") }
        val finalHashes = p3i2Changed.mapValues { it.value.str("to") } + p3i2Added
        val newPaths = p3i2Added.keys.associateWith { null }
        assertEquals(before.original + (from - before.original.keys) + newPaths, ledger.original)
        assertEquals(before.final + finalHashes, ledger.final)
        assertEquals(before.lastFrom + from + newPaths, ledger.lastFrom)
        assertEquals(before.added + p3i2Added.keys, ledger.added)
        assertEquals(before.lastAddedKrx, ledger.lastAddedKrx)
        assertFalse(PostS6ApprovedDelta.CORE_EXCEPTIONS.any { it.unitId == "P3i-2" })
        assertFalse(PostS6ApprovedDelta.ADDED_EXCEPTIONS.any { it.unitId == "P3i-2" })

        val actual = sourcesP3i2
        assertEquals(emptyList<String>(), PostS6ApprovedDelta.actualErrors(ledger, actual))
        val krx = Regex("(?i)krx")
        for ((path, hash) in from) {
            val parentBytes = sourcesP3i1.getValue(path)
            assertEquals(path, hash, PostS6ApprovedDelta.sha(parentBytes))
            assertTrue(path, hash in PostS6ApprovedDelta.NO_KRX_REVIEWED)
            assertFalse(path, krx.containsMatchIn(parentBytes.toString(Charsets.UTF_8)))
        }
        for ((path, hash) in finalHashes) {
            assertFalse(path, path in PostS6ApprovedDelta.FORBIDDEN_PATHS || PostS6ApprovedDelta.FORBIDDEN_PREFIXES.any { path.startsWith(it) })
            val bytes = actual.getValue(path)
            assertEquals(path, hash, PostS6ApprovedDelta.sha(bytes))
            assertFalse(path, krx.containsMatchIn(PostS6ApprovedDelta.codeAndStrings(bytes.toString(Charsets.UTF_8))))
        }
    }

    @Test fun P3I2_F02_pinFailsFirstForEveryChangedTail() {
        val text = rawP3i2.toString(Charsets.UTF_8)
        val pin = pinP3i2
        assertEquals(emptyList<String>(), errorsRaw(text, pin))
        val start = text.lastIndexOf("\"id\": \"P3i-2\"")
        assertTrue(start >= 0)
        val prefix = text.take(start)
        val tail = text.drop(start)
        val fields = listOf("P3i-2", PostS6ApprovedDelta.P3I2_PARENT, PostS6ApprovedDelta.P3I2_DECISION) +
            p3i2Changed.keys + p3i2Changed.values.flatMap { listOf(it.str("from"), it.str("to")) } + p3i2Added.keys + p3i2Added.values
        for (field in fields) {
            assertTrue(field, field in tail)
            assertEquals(field, "approval-pin", errorsRaw(prefix + tail.replace(field, someHash), pin).first())
        }
        assertEquals(listOf("approval-pin"), errorsRaw(text + " ", pin))
    }

    @Test fun P3I2_F03_contaminatedSourcesAreRejectedAndStayVisible() {
        val actual = sourcesP3i2
        val ledger = ledgerP3i2
        assertEquals(emptyList<String>(), PostS6ApprovedDelta.actualErrors(ledger, actual))
        for (path in p3i2Changed.keys + p3i2Added.keys) {
            val bytes = actual.getValue(path) + "\nprivate const val P3I2_PROBE = \"krx\"\n".toByteArray()
            assertEquals(path, listOf("actual-hash $path", "krx-reference $path"),
                PostS6ApprovedDelta.actualErrors(ledger, actual + (path to bytes)))
            val hash = PostS6ApprovedDelta.sha(bytes)
            assertEquals(path, hash, PostS6ApprovedDelta.project(mapOf(path to hash), ledger)[path])
        }
    }

    // P3i-3 approves the dormant registration and two exact changes to S6 core paths.
    private val p3i3Registry = base + "data/entitlements/purge/DerivedHereAdapters.kt"
    private val p3i3Manifest = base + "data/entitlements/purge/PurgeManifest.kt"
    private val p3i3Session = base + "data/remote/TopicSessionCoordinator.kt"
    private val p3i3RegistryHash = "66b666e8a9e2f934c49d5c0ea6a38adfe64c9b93110708917729883ec99bae11"
    private val p3i3KrxPins = mapOf(
        p3i3Registry to "3d9b9dea2fd4cf05ad93f7dff168c10f916fdcd60b66b9282b8f1382470b1e58",
        p3i3Manifest to "fae192d5611381d98365749407ccf3b6e9482717a72bf023c688d92effbd8b96",
        p3i3Session to "690b22bfe66f49caf36fcb7577443c3aa83d7e19deaee6dfbc26015c5497219f"
    )
    private val p3i3Changed = mapOf(
        p3i3Manifest to changedEntry(
            "40a2dcf92bfe6710cd0cf652957f11d016ab36133d25cb2d465bd7db6af19dc6",
            "5401f578256f4cade294c18d0a8578819e067e6e07ad2ca310bd0a22c92e2920"),
        p3i3Session to changedEntry(
            "318580988673345564a64ea08480256d57a7074c8574e1686519ec935c1736ff",
            "aacc1f52e4d42b8912f4348465f713657ea70c070fb377d8ea06b2768e5a989a")
    )
    private val expectedP3i3 get() = JsonObject(mapOf(
        "id" to JsonPrimitive("P3i-3"),
        "source_parent" to JsonPrimitive(PostS6ApprovedDelta.P3I3_PARENT),
        "approval_record_sha256" to JsonPrimitive(PostS6ApprovedDelta.P3I3_DECISION),
        "changed" to JsonObject(p3i3Changed),
        "added" to JsonObject(mapOf(p3i3Registry to JsonPrimitive(p3i3RegistryHash)))))

    /** Reconstruct P3i-2 from the verified successors using the parent lines at 7cccafd2. */
    private val sourcesP3i2 by lazy {
        val files = sourcesP3i3.toMutableMap()
        assertEquals(p3i3RegistryHash, PostS6ApprovedDelta.sha(checkNotNull(files.remove(p3i3Registry))))
        fun restore(path: String, edits: MutableList<String>.() -> Unit) {
            val link = p3i3Changed.getValue(path)
            val bytes = files.getValue(path)
            assertEquals(path, link.str("to"), PostS6ApprovedDelta.sha(bytes))
            files[path] = bytes.restoreLines(edits).also { assertEquals(path, link.str("from"), PostS6ApprovedDelta.sha(it)) }
        }
        restore(p3i3Manifest) {
            replaceLines(218, 219, "            note = \"FX/Tether/DXY display seeds per UID and user epoch; deletion adapter TODO(S3-R2), so purge remains Deferred\"")
            replaceLines(84, 86, " * The S3 topic last-known store is classified as `DERIVED_HERE`, but its deletion adapter is not", " * wired. A user-axis purge therefore remains Deferred until that adapter exists; see", " * [com.jay.fxi.data.entitlements.purge.ManifestScopePurger].")
        }
        restore(p3i3Session) {
            replaceLines(3187, 3188, "        input.reply.complete(removed)")
            replaceLines(1933, 1934, "            if (input is SessionInput.GraphLossPurge) input.reply.complete(false)")
            replaceLines(1920, 1921, "        if (!purgeOpen || inputs.trySend(request).isFailure) return false")
            replaceLines(1908, 1915, "    internal suspend fun purgeGraphLoss(selects: (GraphDataScope) -> Boolean, retirement: GraphLossRetirement): Boolean {")
            replaceLines(1824, 1825, "                    // handler, which answers a retirement false, and a later post is refused instead of held (S4 CUT-CC2a).")
            replaceLines(1590, 1591, "                is SessionInput.GraphLossPurge -> input.reply.complete(false)")
            replaceLines(1582, 1583, "     * A retirement the loop never handles is answered false here, from whatever context undelivers it: one still queued when")
            replaceLines(380, 382)
            replaceLines(375, 376, "        val reply: CompletableDeferred<Boolean>")
        }
        assertEquals(emptyList<String>(), PostS6ApprovedDelta.actualErrors(ledgerP3i2, files))
        files
    }

    @Test fun P3I3_F01_exactManifestLedgerAndSources() {
        val raw = rawP3i3
        val latest = jsonP3i3
        assertEquals(jsonP3i2.with("units", JsonArray(jsonP3i2.getValue("units").jsonArray + expectedP3i3)), latest)
        assertEquals(pinP3i3, PostS6ApprovedDelta.sha(raw))

        val before = ledgerP3i2
        val ledger = ledgerP3i3
        val from = p3i3Changed.mapValues { it.value.str("from") }
        val finalHashes = p3i3Changed.mapValues { it.value.str("to") } + (p3i3Registry to p3i3RegistryHash)
        assertEquals(before.original + from + (p3i3Registry to null), ledger.original)
        assertEquals(before.final + finalHashes, ledger.final)
        assertEquals(before.lastFrom + from + (p3i3Registry to null), ledger.lastFrom)
        assertEquals(before.changed + p3i3Changed.keys, ledger.changed)
        assertEquals(before.added + p3i3Registry, ledger.added)
        val added = PostS6ApprovedDelta.AddedException(
            "P3i-3", PostS6ApprovedDelta.P3I3_PARENT, PostS6ApprovedDelta.P3I3_DECISION,
            p3i3Registry, p3i3RegistryHash, p3i3KrxPins.getValue(p3i3Registry))
        assertEquals(added, PostS6ApprovedDelta.ADDED_EXCEPTIONS.single { it.unitId == "P3i-3" })
        assertEquals(before.lastAddedKrx + (p3i3Registry to added), ledger.lastAddedKrx)
        // P3i-6b pins further additions; its own section counts every unit's.
        assertEquals(ledger.lastAddedKrx.values.toSet(),
            PostS6ApprovedDelta.ADDED_EXCEPTIONS.filter { it.krxLinesSha256 != null && it.unitId != "P3i-6b" && it.unitId != "S10-37" && it.unitId != "S10-39" }.toSet())

        val core = PostS6ApprovedDelta.CORE_EXCEPTIONS.filter { it.unitId == "P3i-3" }
        assertEquals(p3i3Changed.keys.sorted(), core.map { it.path }.sorted())
        for (rule in core) {
            val link = p3i3Changed.getValue(rule.path)
            assertEquals(listOf(PostS6ApprovedDelta.P3I3_PARENT, PostS6ApprovedDelta.P3I3_DECISION,
                link.str("from"), link.str("to"), p3i3KrxPins.getValue(rule.path)),
                listOf(rule.sourceParent, rule.approvalRecordSha256, rule.from, rule.to, rule.krxLinesSha256))
        }

        val actual = sourcesP3i3
        assertEquals(emptyList<String>(), PostS6ApprovedDelta.actualErrors(ledger, actual))
        assertFalse(p3i3Registry in sourcesP3i2)
        val krx = Regex("(?i)krx")
        fun krxLines(bytes: ByteArray) =
            PostS6ApprovedDelta.codeAndStrings(bytes.toString(Charsets.UTF_8)).split("\n").filter { krx.containsMatchIn(it) }
        val counts = mapOf(p3i3Registry to 2, p3i3Manifest to 2, p3i3Session to 660)
        for ((path, hash) in finalHashes) {
            val bytes = actual.getValue(path)
            assertEquals(path, hash, PostS6ApprovedDelta.sha(bytes))
            assertEquals(path, p3i3KrxPins.getValue(path), PostS6ApprovedDelta.krxLinesSha256(bytes.toString(Charsets.UTF_8)))
            val lines = krxLines(bytes)
            assertEquals(path, counts.getValue(path), lines.size)
            if (path in from) {
                val parent = sourcesP3i2.getValue(path)
                assertEquals(path, from.getValue(path), PostS6ApprovedDelta.sha(parent))
                assertEquals(path, lines, krxLines(parent))
            }
        }
        assertEquals(from, PostS6ApprovedDelta.project(finalHashes, ledger))
    }

    @Test fun P3I3_F02_pinFailsFirstForEveryChangedTail() {
        val text = rawP3i3.toString(Charsets.UTF_8)
        val pin = pinP3i3
        assertEquals(emptyList<String>(), errorsRaw(text, pin))
        val start = text.lastIndexOf("\"id\": \"P3i-3\"")
        assertTrue(start >= 0)
        val prefix = text.take(start)
        val tail = text.drop(start)
        val fields = listOf("P3i-3", PostS6ApprovedDelta.P3I3_PARENT, PostS6ApprovedDelta.P3I3_DECISION) +
            p3i3Changed.keys + p3i3Changed.values.flatMap { listOf(it.str("from"), it.str("to")) } + listOf(p3i3Registry, p3i3RegistryHash)
        for (field in fields) {
            assertTrue(field, field in tail)
            assertEquals(field, "approval-pin", errorsRaw(prefix + tail.replace(field, someHash), pin).firstOrNull())
        }
        assertEquals(listOf("approval-pin"), errorsRaw(text + " ", pin))
    }

    @Test fun P3I3_F03_theRegistryKrxLinesArePinnedApartFromTheFileHash() {
        val ledger = ledgerP3i3
        val actual = sourcesP3i3
        val registry = actual.getValue(p3i3Registry).toString(Charsets.UTF_8)
        val token = "\"file:graph_v2_krx\""
        assertTrue(token in registry)
        val altered = registry.replace(token, "\"file:graph_v2_krx_probe\"").toByteArray()
        val hash = PostS6ApprovedDelta.sha(altered)
        val alteredSources = actual + (p3i3Registry to altered)
        assertEquals(listOf("actual-hash $p3i3Registry", "added-krx-lines $p3i3Registry"),
            PostS6ApprovedDelta.actualErrors(ledger, alteredSources))

        val replacedTo = rawP3i3.toString(Charsets.UTF_8).replace(p3i3RegistryHash, hash)
        assertEquals(listOf("forbidden $p3i3Registry"), errorsRaw(replacedTo))
        val newFinal = ledger.final + (p3i3Registry to hash)
        val unapproved = PostS6ApprovedDelta.Ledger(ledger.original, newFinal, ledger.lastFrom, ledger.lastAddedKrx)
        assertEquals(listOf("krx-reference $p3i3Registry"), PostS6ApprovedDelta.actualErrors(unapproved, alteredSources))

        // Supply the matching file hash at both lookup points to exercise the KRX line check by itself.
        val rule = ledger.lastAddedKrx.getValue(p3i3Registry).copy(to = hash)
        val matchingTo = PostS6ApprovedDelta.Ledger(ledger.original, newFinal, ledger.lastFrom, ledger.lastAddedKrx + (p3i3Registry to rule))
        assertEquals(listOf("added-krx-lines $p3i3Registry"), PostS6ApprovedDelta.actualErrors(matchingTo, alteredSources))
        val commentOnly = (registry + "\n// krx\n").toByteArray()
        assertEquals(listOf("actual-hash $p3i3Registry"),
            PostS6ApprovedDelta.actualErrors(ledger, actual + (p3i3Registry to commentOnly)))
    }

    @Test fun P3I3_F04_contaminatedSourcesAreRejectedAndStayVisible() {
        val actual = sourcesP3i3
        val ledger = ledgerP3i3
        assertEquals(emptyList<String>(), PostS6ApprovedDelta.actualErrors(ledger, actual))
        for ((path, lineError) in mapOf(p3i3Manifest to "core-krx-lines", p3i3Session to "core-krx-lines",
            p3i3Registry to "added-krx-lines")) {
            val bytes = actual.getValue(path) + "\nprivate const val P3I3_PROBE = \"krx\"\n".toByteArray()
            assertEquals(path, listOf("actual-hash $path", "$lineError $path"),
                PostS6ApprovedDelta.actualErrors(ledger, actual + (path to bytes)))
            val hash = PostS6ApprovedDelta.sha(bytes)
            assertEquals(mapOf(path to hash), PostS6ApprovedDelta.project(mapOf(path to hash), ledger))
        }
    }

    @Test fun P3I3_F05_pathExceptionsRequireExactUnitAndLinks() {
        val unit = expectedP3i3
        fun validate(tail: JsonObject) = errors(jsonP3i2.with("units", JsonArray(jsonP3i2.getValue("units").jsonArray + tail)))
        assertEquals(emptyList<String>(), validate(unit))
        for ((field, replacement) in mapOf("id" to "P3i-probe", "source_parent" to "0".repeat(39) + "1",
            "approval_record_sha256" to someHash)) {
            val found = validate(unit.with(field, JsonPrimitive(replacement)))
            for (path in p3i3Changed.keys + p3i3Registry) assertTrue("$field: $found", "forbidden $path" in found)
        }

        val changed = unit.getValue("changed").jsonObject
        for ((path, link) in p3i3Changed) {
            for (field in listOf("from", "to")) {
                val altered = changed.with(path, link.with(field, JsonPrimitive(someHash)))
                assertTrue("$path $field", "forbidden $path" in validate(unit.with("changed", altered)))
            }
            val moved = path.removeSuffix(".kt") + "Probe.kt"
            val movedChanged = JsonObject(changed - path + (moved to link))
            assertTrue(moved, "forbidden $moved" in validate(unit.with("changed", movedChanged)))
        }
        val moved = p3i3Registry.removeSuffix(".kt") + "Probe.kt"
        val movedAdded = JsonObject(mapOf(moved to JsonPrimitive(p3i3RegistryHash)))
        assertEquals(listOf("forbidden $moved"), validate(unit.with("added", movedAdded)))
    }

    // P3i-4 settles the retired v1 bank order: one change and one addition, both outside the forbidden scope.
    private val p3i4Retired = base + "data/local/RetiredStores.kt"
    private val p3i4Adapter = base + "data/local/RetiredStoresPurgeAdapter.kt"
    private val p3i4AdapterHash = "98cc89bbbd5461e41ddb759e12b51d6183605a96d4a23cfa0e5befea3e34dbf0"
    private val p3i4Changed = mapOf(
        p3i4Retired to changedEntry(
            "fa136d33ac8c826c7bdf50efca1c0735c07c571be12ea2261955139a9b033c0a",
            "ff2a71eb73eb2d077011a19519cbfe6d10792ca85acb2e0d439637afef1fabf1")
    )
    private val expectedP3i4 get() = JsonObject(mapOf(
        "id" to JsonPrimitive("P3i-4"),
        "source_parent" to JsonPrimitive(PostS6ApprovedDelta.P3I4_PARENT),
        "approval_record_sha256" to JsonPrimitive(PostS6ApprovedDelta.P3I4_DECISION),
        "changed" to JsonObject(p3i4Changed),
        "added" to JsonObject(mapOf(p3i4Adapter to JsonPrimitive(p3i4AdapterHash)))))

    private val pinP3i3 = "ca1bb674a99570cfbb1aa630131b57963ffd86236dbc0670d1a6ed8c3b0764e8"
    private val rawP3i3 by lazy {
        (rawP3i4.toString(Charsets.UTF_8).substringBeforeLast(",\n    {\n      \"id\": \"P3i-4\"") + "\n  ]\n}\n")
            .toByteArray().also { assertEquals(pinP3i3, PostS6ApprovedDelta.sha(it)) }
    }
    private val jsonP3i3 by lazy { Json.parseToJsonElement(rawP3i3.toString(Charsets.UTF_8)).jsonObject }
    private val ledgerP3i3 by lazy {
        val (found, ledger) = PostS6ApprovedDelta.parse(rawP3i3, inventory, s64b, pinP3i3)
        assertEquals(emptyList<String>(), found)
        checkNotNull(ledger)
    }

    /** Reconstruct P3i-3 from the checkout: drop the adapter and restore the sweep's inline matching rule. */
    private val sourcesP3i3 by lazy {
        val files = sourcesP3i4.toMutableMap()
        assertEquals(p3i4AdapterHash, PostS6ApprovedDelta.sha(checkNotNull(files.remove(p3i4Adapter))))
        val link = p3i4Changed.getValue(p3i4Retired)
        val bytes = files.getValue(p3i4Retired)
        assertEquals(p3i4Retired, link.str("to"), PostS6ApprovedDelta.sha(bytes))
        files[p3i4Retired] = bytes.restoreLines {
            replaceLines(67, 75)
            replaceLines(62, 63, "            val base = \"\$name.preferences_pb\"",
                "            present.filter { it.name == base || it.name.startsWith(\"\$base.\") }")
        }.also { assertEquals(p3i4Retired, link.str("from"), PostS6ApprovedDelta.sha(it)) }
        assertEquals(emptyList<String>(), PostS6ApprovedDelta.actualErrors(ledgerP3i3, files))
        files
    }

    @Test fun P3I4_F01_exactManifestLedgerAndSources() {
        val raw = rawP3i4
        val latest = jsonP3i4
        assertEquals(jsonP3i3.with("units", JsonArray(jsonP3i3.getValue("units").jsonArray + expectedP3i4)), latest)
        assertEquals(pinP3i4, PostS6ApprovedDelta.sha(raw))

        val before = ledgerP3i3
        val ledger = ledgerP3i4
        val from = p3i4Changed.mapValues { it.value.str("from") }
        val finalHashes = p3i4Changed.mapValues { it.value.str("to") } + (p3i4Adapter to p3i4AdapterHash)
        assertFalse("P3I4 premise: a first change", p3i4Retired in before.original)
        assertEquals(before.original + from + (p3i4Adapter to null), ledger.original)
        assertEquals(before.final + finalHashes, ledger.final)
        assertEquals(before.lastFrom + from + (p3i4Adapter to null), ledger.lastFrom)
        assertEquals(before.changed + p3i4Changed.keys, ledger.changed)
        assertEquals(before.added + p3i4Adapter, ledger.added)
        assertEquals(before.lastAddedKrx, ledger.lastAddedKrx)
        assertFalse(PostS6ApprovedDelta.CORE_EXCEPTIONS.any { it.unitId == "P3i-4" })
        assertFalse(PostS6ApprovedDelta.ADDED_EXCEPTIONS.any { it.unitId == "P3i-4" })

        val actual = sourcesP3i4
        assertEquals(emptyList<String>(), PostS6ApprovedDelta.actualErrors(ledger, actual))
        assertFalse(p3i4Adapter in sourcesP3i3)
        val krx = Regex("(?i)krx")
        for ((path, hash) in from) {
            val parent = sourcesP3i3.getValue(path)
            assertEquals(path, hash, PostS6ApprovedDelta.sha(parent))
            assertTrue(path, hash in PostS6ApprovedDelta.NO_KRX_REVIEWED)
            assertFalse(path, krx.containsMatchIn(parent.toString(Charsets.UTF_8)))
        }
        for ((path, hash) in finalHashes) {
            assertFalse(path, path in PostS6ApprovedDelta.FORBIDDEN_PATHS || PostS6ApprovedDelta.FORBIDDEN_PREFIXES.any { path.startsWith(it) })
            val bytes = actual.getValue(path)
            assertEquals(path, hash, PostS6ApprovedDelta.sha(bytes))
            assertFalse(path, krx.containsMatchIn(PostS6ApprovedDelta.codeAndStrings(bytes.toString(Charsets.UTF_8))))
        }
        assertEquals(from, PostS6ApprovedDelta.project(finalHashes, ledger))
    }

    @Test fun P3I4_F02_pinFailsFirstForEveryChangedTail() {
        val text = rawP3i4.toString(Charsets.UTF_8)
        val pin = pinP3i4
        assertEquals(emptyList<String>(), errorsRaw(text, pin))
        val start = text.lastIndexOf("\"id\": \"P3i-4\"")
        assertTrue(start >= 0)
        val prefix = text.take(start)
        val tail = text.drop(start)
        val fields = listOf("P3i-4", PostS6ApprovedDelta.P3I4_PARENT, PostS6ApprovedDelta.P3I4_DECISION) +
            p3i4Changed.keys + p3i4Changed.values.flatMap { listOf(it.str("from"), it.str("to")) } + listOf(p3i4Adapter, p3i4AdapterHash)
        for (field in fields) {
            assertTrue(field, field in tail)
            assertEquals(field, "approval-pin", errorsRaw(prefix + tail.replace(field, someHash), pin).firstOrNull())
        }
        assertEquals(listOf("approval-pin"), errorsRaw(text + " ", pin))
    }

    @Test fun P3I4_F03_contaminatedSourcesAreRejectedAndStayVisible() {
        val actual = sourcesP3i4
        val ledger = ledgerP3i4
        assertEquals(emptyList<String>(), PostS6ApprovedDelta.actualErrors(ledger, actual))
        for (path in p3i4Changed.keys + p3i4Adapter) {
            val bytes = actual.getValue(path) + "\nprivate const val P3I4_PROBE = \"krx\"\n".toByteArray()
            assertEquals(path, listOf("actual-hash $path", "krx-reference $path"),
                PostS6ApprovedDelta.actualErrors(ledger, actual + (path to bytes)))
            val hash = PostS6ApprovedDelta.sha(bytes)
            assertEquals(path, hash, PostS6ApprovedDelta.project(mapOf(path to hash), ledger)[path])
        }
    }

    // P3i-4b settles the push registration preferences: one addition outside the forbidden scope, nothing changed.
    private val p3i4bAdapter = base + "service/PushPrefsPurgeAdapter.kt"
    private val p3i4bAdapterHash = "9e157043f659fab43dcb319cf7913a5da7a76d80e13140d93b112f571fc8c52e"
    private val expectedP3i4b get() = JsonObject(mapOf(
        "id" to JsonPrimitive("P3i-4b"),
        "source_parent" to JsonPrimitive(PostS6ApprovedDelta.P3I4B_PARENT),
        "approval_record_sha256" to JsonPrimitive(PostS6ApprovedDelta.P3I4B_DECISION),
        "changed" to JsonObject(emptyMap()),
        "added" to JsonObject(mapOf(p3i4bAdapter to JsonPrimitive(p3i4bAdapterHash)))))

    private val pinP3i4 = "dfa852bd648c12427c26b1a01fed13e9f5e0884fabf9c9f4a24b79e3109ec710"
    private val rawP3i4 by lazy {
        (rawP3i4b.toString(Charsets.UTF_8).substringBeforeLast(",\n    {\n      \"id\": \"P3i-4b\"") + "\n  ]\n}\n")
            .toByteArray().also { assertEquals(pinP3i4, PostS6ApprovedDelta.sha(it)) }
    }
    private val jsonP3i4 by lazy { Json.parseToJsonElement(rawP3i4.toString(Charsets.UTF_8)).jsonObject }
    private val ledgerP3i4 by lazy {
        val (found, ledger) = PostS6ApprovedDelta.parse(rawP3i4, inventory, s64b, pinP3i4)
        assertEquals(emptyList<String>(), found)
        checkNotNull(ledger)
    }

    /** Reconstruct P3i-4 from the checkout: drop the push prefs adapter, the unit's only file. */
    private val sourcesP3i4 by lazy {
        val files = sourcesP3i4b.toMutableMap()
        assertEquals(p3i4bAdapterHash, PostS6ApprovedDelta.sha(checkNotNull(files.remove(p3i4bAdapter))))
        assertEquals(emptyList<String>(), PostS6ApprovedDelta.actualErrors(ledgerP3i4, files))
        files
    }

    @Test fun P3I4B_F01_exactManifestLedgerAndSources() {
        val raw = rawP3i4b
        val latest = jsonP3i4b
        assertEquals(jsonP3i4.with("units", JsonArray(jsonP3i4.getValue("units").jsonArray + expectedP3i4b)), latest)
        assertEquals(pinP3i4b, PostS6ApprovedDelta.sha(raw))

        val before = ledgerP3i4
        val ledger = ledgerP3i4b
        assertFalse("P3I4B premise: a new path", p3i4bAdapter in before.final)
        assertEquals(before.original + (p3i4bAdapter to null), ledger.original)
        assertEquals(before.final + (p3i4bAdapter to p3i4bAdapterHash), ledger.final)
        assertEquals(before.lastFrom + (p3i4bAdapter to null), ledger.lastFrom)
        assertEquals(before.changed, ledger.changed)
        assertEquals(before.added + p3i4bAdapter, ledger.added)
        assertEquals(before.lastAddedKrx, ledger.lastAddedKrx)
        assertFalse(PostS6ApprovedDelta.CORE_EXCEPTIONS.any { it.unitId == "P3i-4b" })
        assertFalse(PostS6ApprovedDelta.ADDED_EXCEPTIONS.any { it.unitId == "P3i-4b" })

        val actual = sourcesP3i4b
        assertEquals(emptyList<String>(), PostS6ApprovedDelta.actualErrors(ledger, actual))
        assertFalse(p3i4bAdapter in sourcesP3i4)
        assertEquals(actual.keys - p3i4bAdapter, sourcesP3i4.keys)
        assertFalse(p3i4bAdapter in PostS6ApprovedDelta.FORBIDDEN_PATHS ||
            PostS6ApprovedDelta.FORBIDDEN_PREFIXES.any { p3i4bAdapter.startsWith(it) })
        val bytes = actual.getValue(p3i4bAdapter)
        assertEquals(p3i4bAdapterHash, PostS6ApprovedDelta.sha(bytes))
        assertFalse("no KRX at all, comments included", Regex("(?i)krx").containsMatchIn(bytes.toString(Charsets.UTF_8)))
        assertEquals(emptyMap<String, String>(), PostS6ApprovedDelta.project(mapOf(p3i4bAdapter to p3i4bAdapterHash), ledger))
    }

    @Test fun P3I4B_F02_pinFailsFirstForEveryChangedTail() {
        val text = rawP3i4b.toString(Charsets.UTF_8)
        val pin = pinP3i4b
        assertEquals(emptyList<String>(), errorsRaw(text, pin))
        val start = text.lastIndexOf("\"id\": \"P3i-4b\"")
        assertTrue(start >= 0)
        val prefix = text.take(start)
        val tail = text.drop(start)
        val fields = listOf("P3i-4b", PostS6ApprovedDelta.P3I4B_PARENT, PostS6ApprovedDelta.P3I4B_DECISION, p3i4bAdapter, p3i4bAdapterHash)
        for (field in fields) {
            assertTrue(field, field in tail)
            assertEquals(field, "approval-pin", errorsRaw(prefix + tail.replace(field, someHash), pin).firstOrNull())
        }
        assertEquals(listOf("approval-pin"), errorsRaw(text + " ", pin))
    }

    @Test fun P3I4B_F03_contaminatedSourcesAreRejectedAndStayVisible() {
        val actual = sourcesP3i4b
        val ledger = ledgerP3i4b
        assertEquals(emptyList<String>(), PostS6ApprovedDelta.actualErrors(ledger, actual))
        val bytes = actual.getValue(p3i4bAdapter) + "\nprivate const val P3I4B_PROBE = \"krx\"\n".toByteArray()
        assertEquals(listOf("actual-hash $p3i4bAdapter", "krx-reference $p3i4bAdapter"),
            PostS6ApprovedDelta.actualErrors(ledger, actual + (p3i4bAdapter to bytes)))
        val hash = PostS6ApprovedDelta.sha(bytes)
        assertEquals(hash, PostS6ApprovedDelta.project(mapOf(p3i4bAdapter to hash), ledger)[p3i4bAdapter])
    }
    // P3i-5a adds the deletion preference boundary: one addition under the forbidden prefix data/entitlements/, carried by
    // an exact path exception that pins no KRX lines. Nothing changed.
    private val p3i5aBoundary = base + "data/entitlements/purge/DeletionPreferencePurge.kt"
    private val p3i5aBoundaryHash = "94e44efb50ff3942a7a3031db9c634ebcb675bb827fa61953ec42635c142deb1"
    private val expectedP3i5a get() = JsonObject(mapOf(
        "id" to JsonPrimitive("P3i-5a"),
        "source_parent" to JsonPrimitive(PostS6ApprovedDelta.P3I5A_PARENT),
        "approval_record_sha256" to JsonPrimitive(PostS6ApprovedDelta.P3I5A_DECISION),
        "changed" to JsonObject(emptyMap()),
        "added" to JsonObject(mapOf(p3i5aBoundary to JsonPrimitive(p3i5aBoundaryHash)))))

    private val pinP3i4b = "913d5a8276874d1b211e2119208e32a674527f47350ed5450e7ebf5fefdc8535"
    private val rawP3i4b by lazy {
        (rawP3i5a.toString(Charsets.UTF_8).substringBeforeLast(",\n    {\n      \"id\": \"P3i-5a\"") + "\n  ]\n}\n")
            .toByteArray().also { assertEquals(pinP3i4b, PostS6ApprovedDelta.sha(it)) }
    }
    private val jsonP3i4b by lazy { Json.parseToJsonElement(rawP3i4b.toString(Charsets.UTF_8)).jsonObject }
    private val ledgerP3i4b by lazy {
        val (found, ledger) = PostS6ApprovedDelta.parse(rawP3i4b, inventory, s64b, pinP3i4b)
        assertEquals(emptyList<String>(), found)
        checkNotNull(ledger)
    }

    /** Reconstruct P3i-4b from the checkout: drop the deletion preference boundary, the unit's only file. */
    private val sourcesP3i4b by lazy {
        val files = sourcesP3i5a.toMutableMap()
        assertEquals(p3i5aBoundaryHash, PostS6ApprovedDelta.sha(checkNotNull(files.remove(p3i5aBoundary))))
        assertEquals(emptyList<String>(), PostS6ApprovedDelta.actualErrors(ledgerP3i4b, files))
        files
    }

    @Test fun P3I5A_F01_exactManifestLedgerAndSources() {
        val raw = rawP3i5a
        val latest = jsonP3i5a
        assertEquals(jsonP3i4b.with("units", JsonArray(jsonP3i4b.getValue("units").jsonArray + expectedP3i5a)), latest)
        assertEquals(pinP3i5a, PostS6ApprovedDelta.sha(raw))

        val before = ledgerP3i4b
        val ledger = ledgerP3i5a
        assertFalse("P3I5A premise: a new path", p3i5aBoundary in before.final)
        assertEquals(before.original + (p3i5aBoundary to null), ledger.original)
        assertEquals(before.final + (p3i5aBoundary to p3i5aBoundaryHash), ledger.final)
        assertEquals(before.lastFrom + (p3i5aBoundary to null), ledger.lastFrom)
        assertEquals(before.changed, ledger.changed)
        assertEquals(before.added + p3i5aBoundary, ledger.added)
        assertEquals("P3I5A: the exception pins no KRX lines", before.lastAddedKrx, ledger.lastAddedKrx)
        assertTrue("P3I5A premise: under a forbidden prefix, not a listed path",
            p3i5aBoundary !in PostS6ApprovedDelta.FORBIDDEN_PATHS &&
                PostS6ApprovedDelta.FORBIDDEN_PREFIXES.any { p3i5aBoundary.startsWith(it) })
        val exception = PostS6ApprovedDelta.ADDED_EXCEPTIONS.single { it.unitId == "P3i-5a" }
        assertEquals(
            listOf(PostS6ApprovedDelta.P3I5A_PARENT, PostS6ApprovedDelta.P3I5A_DECISION, p3i5aBoundary, p3i5aBoundaryHash, null),
            listOf(exception.sourceParent, exception.approvalRecordSha256, exception.path, exception.to, exception.krxLinesSha256))
        assertFalse(PostS6ApprovedDelta.CORE_EXCEPTIONS.any { it.unitId == "P3i-5a" })

        val actual = sourcesP3i5a
        assertEquals(emptyList<String>(), PostS6ApprovedDelta.actualErrors(ledger, actual))
        assertFalse(p3i5aBoundary in sourcesP3i4b)
        assertEquals(actual.keys - p3i5aBoundary, sourcesP3i4b.keys)
        val bytes = actual.getValue(p3i5aBoundary)
        assertEquals(p3i5aBoundaryHash, PostS6ApprovedDelta.sha(bytes))
        assertFalse("no KRX at all, comments included", Regex("(?i)krx").containsMatchIn(bytes.toString(Charsets.UTF_8)))
        assertEquals(emptyMap<String, String>(), PostS6ApprovedDelta.project(mapOf(p3i5aBoundary to p3i5aBoundaryHash), ledger))
    }

    @Test fun P3I5A_F02_pinFailsFirstForEveryChangedTail() {
        val text = rawP3i5a.toString(Charsets.UTF_8)
        val pin = pinP3i5a
        assertEquals(emptyList<String>(), errorsRaw(text, pin))
        val start = text.lastIndexOf("\"id\": \"P3i-5a\"")
        assertTrue(start >= 0)
        val prefix = text.take(start)
        val tail = text.drop(start)
        val fields = listOf("P3i-5a", PostS6ApprovedDelta.P3I5A_PARENT, PostS6ApprovedDelta.P3I5A_DECISION, p3i5aBoundary, p3i5aBoundaryHash)
        for (field in fields) {
            assertTrue(field, field in tail)
            assertEquals(field, "approval-pin", errorsRaw(prefix + tail.replace(field, someHash), pin).firstOrNull())
        }
        assertEquals(listOf("approval-pin"), errorsRaw(text + " ", pin))
    }

    @Test fun P3I5A_F03_withoutTheFilePinEachFieldStillBindsTheException() {
        val text = rawP3i5a.toString(Charsets.UTF_8)
        assertEquals(emptyList<String>(), errorsRaw(text))
        val start = text.lastIndexOf("\"id\": \"P3i-5a\"")
        assertTrue(start >= 0)
        val prefix = text.take(start)
        val tail = text.drop(start)
        val moved = base + "data/entitlements/purge/DeletionPreferencePurge2.kt"
        for ((label, edit) in listOf(
            "unit" to ("\"id\": \"P3i-5a\"" to "\"id\": \"P3i-5a-probe\""),
            "parent" to (PostS6ApprovedDelta.P3I5A_PARENT to "0".repeat(39) + "1"),
            "approval" to (PostS6ApprovedDelta.P3I5A_DECISION to someHash),
            "to" to (p3i5aBoundaryHash to someHash),
            "path" to (p3i5aBoundary to moved)
        )) {
            assertEquals("P3I5A premise: $label occurs once in the unit", 2, tail.split(edit.first).size)
            val errors = errorsRaw(prefix + tail.replace(edit.first, edit.second))
            val path = if (label == "path") moved else p3i5aBoundary
            assertTrue("P3I5A: a different $label is not excepted, got $errors", "forbidden $path" in errors)
        }
        val existing = base + "data/entitlements/DeletionRecord.kt"
        assertTrue("P3I5A premise: an existing path", existing in ledgerP3i4b.final)
        assertTrue(errorsRaw(prefix + tail.replace(p3i5aBoundary, existing)).contains("added-existing $existing"))
        // With all five values right, the exception still covers a new path only.
        val exception = PostS6ApprovedDelta.ADDED_EXCEPTIONS.single { it.unitId == "P3i-5a" }
        assertTrue(exception.matches("P3i-5a", expectedP3i5a, p3i5aBoundary, p3i5aBoundaryHash, existed = false))
        assertFalse(exception.matches("P3i-5a", expectedP3i5a, p3i5aBoundary, p3i5aBoundaryHash, existed = true))
    }

    @Test fun P3I5A_F04_contaminatedSourcesAreRejectedAndStayVisible() {
        val actual = sourcesP3i5a
        val ledger = ledgerP3i5a
        assertEquals(emptyList<String>(), PostS6ApprovedDelta.actualErrors(ledger, actual))
        val bytes = actual.getValue(p3i5aBoundary) + "\nprivate const val P3I5A_PROBE = \"krx\"\n".toByteArray()
        assertEquals("P3I5A: an exception without pinned lines keeps the file KRX-free",
            listOf("actual-hash $p3i5aBoundary", "krx-reference $p3i5aBoundary"),
            PostS6ApprovedDelta.actualErrors(ledger, actual + (p3i5aBoundary to bytes)))
        val hash = PostS6ApprovedDelta.sha(bytes)
        assertEquals(hash, PostS6ApprovedDelta.project(mapOf(p3i5aBoundary to hash), ledger)[p3i5aBoundary])
    }
    // P3i-5b adds the stored-preference deletions: two additions under the forbidden prefix data/entitlements/, each carried
    // by its own exact path exception that pins no KRX lines. Nothing changed.
    private val p3i5bGraph = base + "data/entitlements/purge/GraphSelectionDeletionPurge.kt"
    private val p3i5bOwned = base + "data/entitlements/purge/OwnedPreferenceDeletionPurge.kt"
    private val p3i5bAdded get() = mapOf(
        p3i5bGraph to "64f740ce0776342c7df3c7de5e0287a4e12012918663861538718c0d453cdc55",
        p3i5bOwned to "bfe45be0dc85e7aead3f583d4292a10657be67c55f0eb9c9773b44f785b880fc")
    private val expectedP3i5b get() = JsonObject(mapOf(
        "id" to JsonPrimitive("P3i-5b"),
        "source_parent" to JsonPrimitive(PostS6ApprovedDelta.P3I5B_PARENT),
        "approval_record_sha256" to JsonPrimitive(PostS6ApprovedDelta.P3I5B_DECISION),
        "changed" to JsonObject(emptyMap()),
        "added" to JsonObject(p3i5bAdded.mapValues { JsonPrimitive(it.value) })))

    private val pinP3i5a = "4d8b631b1a45d1f278ae2235fc1ec26c0e125f10c353be9c8c8299ba2b11aeda"
    private val rawP3i5a by lazy {
        (rawP3i5b.toString(Charsets.UTF_8).substringBeforeLast(",\n    {\n      \"id\": \"P3i-5b\"") + "\n  ]\n}\n")
            .toByteArray().also { assertEquals(pinP3i5a, PostS6ApprovedDelta.sha(it)) }
    }
    private val jsonP3i5a by lazy { Json.parseToJsonElement(rawP3i5a.toString(Charsets.UTF_8)).jsonObject }
    private val ledgerP3i5a by lazy {
        val (found, ledger) = PostS6ApprovedDelta.parse(rawP3i5a, inventory, s64b, pinP3i5a)
        assertEquals(emptyList<String>(), found)
        checkNotNull(ledger)
    }

    /** Reconstruct P3i-5a from the checkout: drop the two deletion files, the unit's only files. */
    private val sourcesP3i5a by lazy {
        val files = sourcesP3i5b.toMutableMap()
        for ((path, hash) in p3i5bAdded) assertEquals(path, hash, PostS6ApprovedDelta.sha(checkNotNull(files.remove(path)) { "missing $path" }))
        assertEquals(emptyList<String>(), PostS6ApprovedDelta.actualErrors(ledgerP3i5a, files))
        files
    }

    @Test fun P3I5B_F01_exactManifestLedgerAndSources() {
        val raw = rawP3i5b
        val latest = jsonP3i5b
        assertEquals(jsonP3i5a.with("units", JsonArray(jsonP3i5a.getValue("units").jsonArray + expectedP3i5b)), latest)
        assertEquals(pinP3i5b, PostS6ApprovedDelta.sha(raw))

        val before = ledgerP3i5a
        val ledger = ledgerP3i5b
        for (path in p3i5bAdded.keys) assertFalse("P3I5B premise: a new path $path", path in before.final)
        assertEquals(before.original + p3i5bAdded.keys.associateWith { null }, ledger.original)
        assertEquals(before.final + p3i5bAdded, ledger.final)
        assertEquals(before.lastFrom + p3i5bAdded.keys.associateWith { null }, ledger.lastFrom)
        assertEquals(before.changed, ledger.changed)
        assertEquals(before.added + p3i5bAdded.keys, ledger.added)
        assertEquals("P3I5B: neither exception pins KRX lines", before.lastAddedKrx, ledger.lastAddedKrx)
        val exceptions = PostS6ApprovedDelta.ADDED_EXCEPTIONS.filter { it.unitId == "P3i-5b" }
        assertEquals("P3I5B: two exceptions", 2, exceptions.size)
        assertEquals("P3I5B: one exception per added path", p3i5bAdded.keys, exceptions.map { it.path }.toSet())
        for (exception in exceptions) {
            assertTrue("P3I5B premise: under a forbidden prefix, not a listed path: ${exception.path}",
                exception.path !in PostS6ApprovedDelta.FORBIDDEN_PATHS &&
                    PostS6ApprovedDelta.FORBIDDEN_PREFIXES.any { exception.path.startsWith(it) })
            assertEquals(exception.path,
                listOf(PostS6ApprovedDelta.P3I5B_PARENT, PostS6ApprovedDelta.P3I5B_DECISION, p3i5bAdded.getValue(exception.path), null),
                listOf(exception.sourceParent, exception.approvalRecordSha256, exception.to, exception.krxLinesSha256))
        }
        assertFalse(PostS6ApprovedDelta.CORE_EXCEPTIONS.any { it.unitId == "P3i-5b" })

        val actual = sourcesP3i5b
        assertEquals(emptyList<String>(), PostS6ApprovedDelta.actualErrors(ledger, actual))
        assertEquals(actual.keys - p3i5bAdded.keys, sourcesP3i5a.keys)
        for ((path, hash) in p3i5bAdded) {
            val bytes = actual.getValue(path)
            assertEquals(path, hash, PostS6ApprovedDelta.sha(bytes))
            assertFalse("no KRX at all, comments included: $path", Regex("(?i)krx").containsMatchIn(bytes.toString(Charsets.UTF_8)))
        }
        // Both files leave the projection only at their exact hashes; either one off its hash stays visible.
        assertEquals(emptyMap<String, String>(), PostS6ApprovedDelta.project(p3i5bAdded, ledger))
        for (path in p3i5bAdded.keys) {
            assertEquals(path, mapOf(path to someHash), PostS6ApprovedDelta.project(p3i5bAdded + (path to someHash), ledger))
        }
    }

    @Test fun P3I5B_F02_pinFailsFirstForEveryChangedTail() {
        val text = rawP3i5b.toString(Charsets.UTF_8)
        val pin = pinP3i5b
        assertEquals(emptyList<String>(), errorsRaw(text, pin))
        val start = text.lastIndexOf("\"id\": \"P3i-5b\"")
        assertTrue(start >= 0)
        val prefix = text.take(start)
        val tail = text.drop(start)
        val fields = listOf("P3i-5b", PostS6ApprovedDelta.P3I5B_PARENT, PostS6ApprovedDelta.P3I5B_DECISION) +
            p3i5bAdded.keys + p3i5bAdded.values
        for (field in fields) {
            assertTrue(field, field in tail)
            assertEquals(field, "approval-pin", errorsRaw(prefix + tail.replace(field, someHash), pin).firstOrNull())
        }
        assertEquals(listOf("approval-pin"), errorsRaw(text + " ", pin))
    }

    @Test fun P3I5B_F03_withoutTheFilePinEachFieldStillBindsBothExceptions() {
        val text = rawP3i5b.toString(Charsets.UTF_8)
        assertEquals(emptyList<String>(), errorsRaw(text))
        val start = text.lastIndexOf("\"id\": \"P3i-5b\"")
        assertTrue(start >= 0)
        val prefix = text.take(start)
        val tail = text.drop(start)
        fun edited(label: String, old: String, new: String): List<String> {
            assertEquals("P3I5B premise: $label occurs once in the unit", 2, tail.split(old).size)
            return errorsRaw(prefix + tail.replace(old, new))
        }
        // The unit's three shared fields bind both exceptions at once.
        for ((label, edit) in listOf(
            "unit" to ("\"id\": \"P3i-5b\"" to "\"id\": \"P3i-5b-probe\""),
            "parent" to (PostS6ApprovedDelta.P3I5B_PARENT to "0".repeat(39) + "1"),
            "approval" to (PostS6ApprovedDelta.P3I5B_DECISION to someHash)
        )) {
            val errors = edited(label, edit.first, edit.second)
            for (path in p3i5bAdded.keys) assertTrue("P3I5B: a different $label is not excepted for $path, got $errors", "forbidden $path" in errors)
        }
        // A path's own hash and name bind its exception only: the other file stays excepted.
        for ((path, hash) in p3i5bAdded) {
            val other = p3i5bAdded.keys.single { it != path }
            val wrongHash = edited("hash of $path", hash, someHash)
            assertTrue("P3I5B: another hash for $path, got $wrongHash", "forbidden $path" in wrongHash)
            assertFalse("P3I5B: $other keeps its exception, got $wrongHash", "forbidden $other" in wrongHash)
            val moved = path.removeSuffix(".kt") + "2.kt"
            val wrongPath = edited("path $path", path, moved)
            assertTrue("P3I5B: a moved $path, got $wrongPath", "forbidden $moved" in wrongPath)
            assertFalse("P3I5B: $other keeps its exception, got $wrongPath", "forbidden $other" in wrongPath)
            val exception = PostS6ApprovedDelta.ADDED_EXCEPTIONS.single { it.unitId == "P3i-5b" && it.path == path }
            assertTrue(path, exception.matches("P3i-5b", expectedP3i5b, path, hash, existed = false))
            assertFalse("P3I5B: a new path only: $path", exception.matches("P3i-5b", expectedP3i5b, path, hash, existed = true))
            assertFalse("P3I5B: one exception does not cover the other file",
                exception.matches("P3i-5b", expectedP3i5b, other, p3i5bAdded.getValue(other), existed = false))
        }
        // Each file at the other's hash: neither is excepted.
        val (hashGraph, hashOwned) = p3i5bAdded.getValue(p3i5bGraph) to p3i5bAdded.getValue(p3i5bOwned)
        val swapped = tail.replace(hashGraph, "#swap#").replace(hashOwned, hashGraph).replace("#swap#", hashOwned)
        val swappedErrors = errorsRaw(prefix + swapped)
        for (path in p3i5bAdded.keys) assertTrue("P3I5B: swapped hashes, got $swappedErrors", "forbidden $path" in swappedErrors)
        val existing = base + "data/entitlements/DeletionRecord.kt"
        assertTrue("P3I5B premise: an existing path", existing in ledgerP3i5a.final)
        assertTrue(errorsRaw(prefix + tail.replace(p3i5bGraph, existing)).contains("added-existing $existing"))
    }

    @Test fun P3I5B_F04_contaminatedSourcesAreRejectedAndStayVisible() {
        val actual = sourcesP3i5b
        val ledger = ledgerP3i5b
        assertEquals(emptyList<String>(), PostS6ApprovedDelta.actualErrors(ledger, actual))
        for (path in p3i5bAdded.keys) {
            val bytes = actual.getValue(path) + "\nprivate const val P3I5B_PROBE = \"krx\"\n".toByteArray()
            assertEquals("P3I5B: an exception without pinned lines keeps $path KRX-free",
                listOf("actual-hash $path", "krx-reference $path"),
                PostS6ApprovedDelta.actualErrors(ledger, actual + (path to bytes)))
            val hash = PostS6ApprovedDelta.sha(bytes)
            assertEquals(path, hash, PostS6ApprovedDelta.project(mapOf(path to hash), ledger)[path])
        }
    }

    @Test fun P3I5B_F05_aLedgerNamingOneOfTheTwoFilesFailsThePinAndLeavesTheOtherVisible() {
        val text = rawP3i5b.toString(Charsets.UTF_8)
        val pin = pinP3i5b
        val graphLine = "        \"$p3i5bGraph\": \"${p3i5bAdded.getValue(p3i5bGraph)}\",\n"
        val ownedLine = ",\n        \"$p3i5bOwned\": \"${p3i5bAdded.getValue(p3i5bOwned)}\""
        for ((missing, line) in listOf(p3i5bGraph to graphLine, p3i5bOwned to ownedLine)) {
            assertEquals("P3I5B premise: the entry of $missing occurs once", 2, text.split(line).size)
            val shorter = text.replace(line, "")
            assertEquals("P3I5B: one file short is another ledger: $missing", "approval-pin", errorsRaw(shorter, pin).firstOrNull())
            // Without the file pin the shorter ledger parses, and the file it does not name stays in the projection.
            val (found, ledger) = PostS6ApprovedDelta.parse(shorter.toByteArray(), inventory, s64b, null)
            assertEquals(missing, emptyList<String>(), found)
            assertEquals(missing, mapOf(missing to p3i5bAdded.getValue(missing)),
                PostS6ApprovedDelta.project(p3i5bAdded, checkNotNull(ledger)))
        }
    }
    // P3i-6a adds the dormant settlement runner and corrects the engine's dormancy paragraph: one addition under the forbidden
    // prefix data/entitlements/, carried by an exact path exception that pins no KRX lines, and one KDoc change to the engine,
    // carried by an exact core exception that keeps the KRX lines P3i-1 pinned.
    private val p3i6aRunner = base + "data/entitlements/purge/PurgeSettlementRunner.kt"
    private val p3i6aRunnerHash = "2d1766c0aa272d7dfee4ca5dd7c75ecc5ff550318c6c257d653e2db308fc3ce0"
    private val p3i6aEngineKrx = "0b5b33a769c80a55a53f93911c465d14a83d27d12982db1ea8eefaf4754674f2"
    private val p3i6aChanged get() = mapOf(p3i1Engine to changedEntry(
        "ddb010bc315e84c4c6023646df6e59585956feb1f6167d3990e9138f086b9e91",
        "4e9bcf1d067deab9eec7d6c299be15a4ce9cb42aea48ccee711ec31179787ad0"))
    private val expectedP3i6a get() = JsonObject(mapOf(
        "id" to JsonPrimitive("P3i-6a"),
        "source_parent" to JsonPrimitive(PostS6ApprovedDelta.P3I6A_PARENT),
        "approval_record_sha256" to JsonPrimitive(PostS6ApprovedDelta.P3I6A_DECISION),
        "changed" to JsonObject(p3i6aChanged),
        "added" to JsonObject(mapOf(p3i6aRunner to JsonPrimitive(p3i6aRunnerHash)))))

    private val pinP3i5b = "48c4b50f5316faf89890480bf49e8f97a864bde95871afb0c1e820b0bae0dfe0"
    private val rawP3i5b by lazy {
        (rawP3i6a.toString(Charsets.UTF_8).substringBeforeLast(",\n    {\n      \"id\": \"P3i-6a\"") + "\n  ]\n}\n")
            .toByteArray().also { assertEquals(pinP3i5b, PostS6ApprovedDelta.sha(it)) }
    }
    private val jsonP3i5b by lazy { Json.parseToJsonElement(rawP3i5b.toString(Charsets.UTF_8)).jsonObject }
    private val ledgerP3i5b by lazy {
        val (found, ledger) = PostS6ApprovedDelta.parse(rawP3i5b, inventory, s64b, pinP3i5b)
        assertEquals(emptyList<String>(), found)
        checkNotNull(ledger)
    }

    /** Reconstruct P3i-5b from the checkout: drop the settlement runner and restore the engine's dormancy paragraph at cb49c643. */
    private val sourcesP3i5b by lazy {
        val files = sourcesP3i6a.toMutableMap()
        assertEquals(p3i6aRunnerHash, PostS6ApprovedDelta.sha(checkNotNull(files.remove(p3i6aRunner))))
        val link = p3i6aChanged.getValue(p3i1Engine)
        val bytes = files.getValue(p3i1Engine)
        assertEquals(p3i1Engine, link.str("to"), PostS6ApprovedDelta.sha(bytes))
        files[p3i1Engine] = bytes.restoreLines {
            replaceLines(12, 16,
                " * **Dormant.** Nothing in production calls this: the access-epoch record keeps its typed four-field",
                " * `completePurges`, which rewrites every remaining line in the old shape, until P3-i step 6 wires this",
                " * engine together with the writer, restart restore, the real purgers and protected admission. A",
                " * structure test pins the zero-caller state.")
        }.also { assertEquals(p3i1Engine, link.str("from"), PostS6ApprovedDelta.sha(it)) }
        assertEquals(emptyList<String>(), PostS6ApprovedDelta.actualErrors(ledgerP3i5b, files))
        files
    }

    @Test fun P3I6A_F01_exactManifestLedgerAndSources() {
        val raw = rawP3i6a
        val latest = jsonP3i6a
        assertEquals(jsonP3i5b.with("units", JsonArray(jsonP3i5b.getValue("units").jsonArray + expectedP3i6a)), latest)
        assertEquals(pinP3i6a, PostS6ApprovedDelta.sha(raw))

        val before = ledgerP3i5b
        val ledger = ledgerP3i6a
        val from = p3i6aChanged.mapValues { it.value.str("from") }
        val finalHashes = p3i6aChanged.mapValues { it.value.str("to") } + (p3i6aRunner to p3i6aRunnerHash)
        assertFalse("P3I6A premise: a new path", p3i6aRunner in before.final)
        assertEquals("P3I6A premise: the engine was at its P3i-1 addition", from.getValue(p3i1Engine), before.final.getValue(p3i1Engine))
        assertTrue("P3I6A premise: and that addition was its last link", p3i1Engine in before.lastFrom && before.lastFrom[p3i1Engine] == null)
        assertEquals("P3I6A premise: with its KRX lines pinned", p3i6aEngineKrx, before.lastAddedKrx.getValue(p3i1Engine).krxLinesSha256)
        assertEquals("P3I6A: the engine stays an added path of this ledger", before.original + (p3i6aRunner to null), ledger.original)
        assertEquals(before.final + finalHashes, ledger.final)
        assertEquals(before.lastFrom + from + (p3i6aRunner to null), ledger.lastFrom)
        assertEquals(before.changed, ledger.changed)
        assertEquals(before.added + p3i6aRunner, ledger.added)
        assertEquals("P3I6A: the engine's pin leaves its addition; the runner's exception pins no KRX lines",
            before.lastAddedKrx - p3i1Engine, ledger.lastAddedKrx)
        for (path in listOf(p3i6aRunner, p3i1Engine)) {
            assertTrue("P3I6A premise: under a forbidden prefix, not a listed path: $path",
                path !in PostS6ApprovedDelta.FORBIDDEN_PATHS && PostS6ApprovedDelta.FORBIDDEN_PREFIXES.any { path.startsWith(it) })
        }
        val added = PostS6ApprovedDelta.ADDED_EXCEPTIONS.single { it.unitId == "P3i-6a" }
        assertEquals(
            listOf(PostS6ApprovedDelta.P3I6A_PARENT, PostS6ApprovedDelta.P3I6A_DECISION, p3i6aRunner, p3i6aRunnerHash, null),
            listOf(added.sourceParent, added.approvalRecordSha256, added.path, added.to, added.krxLinesSha256))
        val core = PostS6ApprovedDelta.CORE_EXCEPTIONS.single { it.unitId == "P3i-6a" }
        assertEquals(
            listOf(PostS6ApprovedDelta.P3I6A_PARENT, PostS6ApprovedDelta.P3I6A_DECISION, p3i1Engine, from.getValue(p3i1Engine),
                finalHashes.getValue(p3i1Engine), p3i6aEngineKrx),
            listOf(core.sourceParent, core.approvalRecordSha256, core.path, core.from, core.to, core.krxLinesSha256))

        val actual = sourcesP3i6a
        assertEquals(emptyList<String>(), PostS6ApprovedDelta.actualErrors(ledger, actual))
        assertFalse(p3i6aRunner in sourcesP3i5b)
        assertEquals(actual.keys - p3i6aRunner, sourcesP3i5b.keys)
        val runner = actual.getValue(p3i6aRunner)
        assertEquals(p3i6aRunnerHash, PostS6ApprovedDelta.sha(runner))
        assertFalse("no KRX at all, comments included", Regex("(?i)krx").containsMatchIn(runner.toString(Charsets.UTF_8)))
        val krx = Regex("(?i)krx")
        fun krxLines(bytes: ByteArray) =
            PostS6ApprovedDelta.codeAndStrings(bytes.toString(Charsets.UTF_8)).split("\n").filter { krx.containsMatchIn(it) }
        val engine = actual.getValue(p3i1Engine)
        val parent = sourcesP3i5b.getValue(p3i1Engine)
        assertEquals(finalHashes.getValue(p3i1Engine), PostS6ApprovedDelta.sha(engine))
        assertEquals(from.getValue(p3i1Engine), PostS6ApprovedDelta.sha(parent))
        assertEquals(p3i6aEngineKrx, PostS6ApprovedDelta.krxLinesSha256(engine.toString(Charsets.UTF_8)))
        assertTrue("P3I6A premise: the engine names KRX outside comments", krxLines(engine).isNotEmpty())
        assertEquals("P3I6A: the change leaves every KRX line as it was", krxLines(parent), krxLines(engine))
        assertEquals("P3I6A: both paths were added after the freeze, so neither goes back to a history hash",
            emptyMap<String, String>(), PostS6ApprovedDelta.project(finalHashes, ledger))
    }

    @Test fun P3I6A_F02_pinFailsFirstForEveryChangedTail() {
        val text = rawP3i6a.toString(Charsets.UTF_8)
        val pin = pinP3i6a
        assertEquals(emptyList<String>(), errorsRaw(text, pin))
        val start = text.lastIndexOf("\"id\": \"P3i-6a\"")
        assertTrue(start >= 0)
        val prefix = text.take(start)
        val tail = text.drop(start)
        val fields = listOf("P3i-6a", PostS6ApprovedDelta.P3I6A_PARENT, PostS6ApprovedDelta.P3I6A_DECISION) +
            p3i6aChanged.keys + p3i6aChanged.values.flatMap { listOf(it.str("from"), it.str("to")) } + listOf(p3i6aRunner, p3i6aRunnerHash)
        for (field in fields) {
            assertTrue(field, field in tail)
            assertEquals(field, "approval-pin", errorsRaw(prefix + tail.replace(field, someHash), pin).firstOrNull())
        }
        assertEquals(listOf("approval-pin"), errorsRaw(text + " ", pin))
    }

    @Test fun P3I6A_F03_withoutTheFilePinEachFieldStillBindsBothExceptions() {
        val text = rawP3i6a.toString(Charsets.UTF_8)
        assertEquals(emptyList<String>(), errorsRaw(text))
        val start = text.lastIndexOf("\"id\": \"P3i-6a\"")
        assertTrue(start >= 0)
        val prefix = text.take(start)
        val tail = text.drop(start)
        val link = p3i6aChanged.getValue(p3i1Engine)
        val movedRunner = base + "data/entitlements/purge/PurgeSettlementRunner2.kt"
        val movedEngine = base + "data/entitlements/purge/PurgeSettlementEngine2.kt"
        for ((label, edit) in listOf(
            "unit" to ("\"id\": \"P3i-6a\"" to "\"id\": \"P3i-6a-probe\""),
            "parent" to (PostS6ApprovedDelta.P3I6A_PARENT to "0".repeat(39) + "1"),
            "approval" to (PostS6ApprovedDelta.P3I6A_DECISION to someHash)
        )) {
            assertEquals("P3I6A premise: $label occurs once in the unit", 2, tail.split(edit.first).size)
            val errors = errorsRaw(prefix + tail.replace(edit.first, edit.second))
            for (path in listOf(p3i1Engine, p3i6aRunner)) {
                assertTrue("P3I6A: a different $label is not excepted for $path, got $errors", "forbidden $path" in errors)
            }
        }
        for ((label, edit, path) in listOf(
            Triple("runner to", p3i6aRunnerHash to someHash, p3i6aRunner),
            Triple("runner path", p3i6aRunner to movedRunner, movedRunner),
            Triple("engine from", link.str("from") to someHash, p3i1Engine),
            Triple("engine to", link.str("to") to someHash, p3i1Engine),
            Triple("engine path", p3i1Engine to movedEngine, movedEngine)
        )) {
            assertEquals("P3I6A premise: $label occurs once in the unit", 2, tail.split(edit.first).size)
            val errors = errorsRaw(prefix + tail.replace(edit.first, edit.second))
            assertTrue("P3I6A: a different $label is not excepted, got $errors", "forbidden $path" in errors)
        }
        val existing = base + "data/entitlements/DeletionRecord.kt"
        assertTrue("P3I6A premise: an existing path", existing in ledgerP3i5b.final)
        assertTrue(errorsRaw(prefix + tail.replace(p3i6aRunner, existing)).contains("added-existing $existing"))
        // With all five values right, the addition's exception still covers a new path only.
        val exception = PostS6ApprovedDelta.ADDED_EXCEPTIONS.single { it.unitId == "P3i-6a" }
        assertTrue(exception.matches("P3i-6a", expectedP3i6a, p3i6aRunner, p3i6aRunnerHash, existed = false))
        assertFalse(exception.matches("P3i-6a", expectedP3i6a, p3i6aRunner, p3i6aRunnerHash, existed = true))
    }

    @Test fun P3I6A_F04_contaminatedSourcesAreRejectedAndStayVisible() {
        val actual = sourcesP3i6a
        val ledger = ledgerP3i6a
        assertEquals(emptyList<String>(), PostS6ApprovedDelta.actualErrors(ledger, actual))
        for ((path, lineError) in mapOf(p3i6aRunner to "krx-reference", p3i1Engine to "core-krx-lines")) {
            val bytes = actual.getValue(path) + "\nprivate const val P3I6A_PROBE = \"krx\"\n".toByteArray()
            assertEquals(path, listOf("actual-hash $path", "$lineError $path"),
                PostS6ApprovedDelta.actualErrors(ledger, actual + (path to bytes)))
            val hash = PostS6ApprovedDelta.sha(bytes)
            assertEquals(path, mapOf(path to hash), PostS6ApprovedDelta.project(mapOf(path to hash), ledger))
        }
    }

    @Test fun P3I6A_F05_theEnginePinnedLinesFollowTheCoreException() {
        val ledger = ledgerP3i6a
        val actual = sourcesP3i6a
        val engine = actual.getValue(p3i1Engine).toString(Charsets.UTF_8)
        fun errors(text: String) = PostS6ApprovedDelta.actualErrors(ledger, actual + (p3i1Engine to text.toByteArray()))
        val key = "\"krx_capability_epoch\""
        assertTrue("P3I6A premise: the key line", engine.contains(key))
        for ((label, text) in listOf(
            "a KRX code line changed" to engine.replace(key, "\"krx_capability_epoch_v2\""),
            "a KRX code line removed" to engine.lines().filterNot { it.contains(key) }.joinToString("\n"),
            "a KRX string line added" to engine + "\nprivate const val P3I6A_PROBE = \"krx\"\n"
        )) assertEquals("P3I6A: $label", listOf("actual-hash $p3i1Engine", "core-krx-lines $p3i1Engine"), errors(text))
        val plainCode = "\"read_barrier\""
        assertTrue("P3I6A premise: a code line without KRX", engine.contains(plainCode))
        for ((label, text) in listOf(
            "a code change without KRX" to engine.replace(plainCode, "\"read_barrier_v2\""),
            "a KRX word in a comment only" to engine + "\n// krx\n"
        )) assertEquals("P3I6A: $label", listOf("actual-hash $p3i1Engine"), errors(text))
        // Without this unit's exact from/to pair no rule vouches for the engine's KRX lines: P3i-1's addition is no longer its last link.
        val otherFrom = PostS6ApprovedDelta.Ledger(ledger.original, ledger.final, ledger.lastFrom + (p3i1Engine to someHash),
            ledger.lastAddedKrx)
        assertEquals("P3I6A: the pin binds through the exact last link only", listOf("krx-reference $p3i1Engine"),
            PostS6ApprovedDelta.actualErrors(otherFrom, actual))
        // The same holds for the pair's other half and for the path: a file at another final hash, or another path at the engine's exact pair.
        val otherToBytes = engine.replace(plainCode, "\"read_barrier_v2\"").toByteArray()
        val otherToHash = PostS6ApprovedDelta.sha(otherToBytes)
        assertFalse(otherToHash == ledger.final.getValue(p3i1Engine))
        val otherTo = PostS6ApprovedDelta.Ledger(ledger.original, ledger.final + (p3i1Engine to otherToHash), ledger.lastFrom,
            ledger.lastAddedKrx)
        assertEquals("P3I6A: another final hash does not carry the core pin", listOf("krx-reference $p3i1Engine"),
            PostS6ApprovedDelta.actualErrors(otherTo, actual + (p3i1Engine to otherToBytes)))
        val otherPath = PostS6ApprovedDelta.Ledger(mapOf(p3i6aRunner to null), mapOf(p3i6aRunner to ledger.final.getValue(p3i1Engine)),
            mapOf(p3i6aRunner to ledger.lastFrom.getValue(p3i1Engine)))
        assertEquals("P3I6A: the exact pair does not carry the core pin to another path", listOf("krx-reference $p3i6aRunner"),
            PostS6ApprovedDelta.actualErrors(otherPath, mapOf(p3i6aRunner to actual.getValue(p3i1Engine))))
    }
    // P3i-6b wires the settlement into production (S6 scope decision R4c/S10/p3i/decision_p3i6b_s6_scope.r4.md).
    // 36 changes touch forbidden S6 surfaces: one exact core exception each, with its comment-free KRX lines pinned; 14 of
    // them change those lines. 24 changes lie outside the forbidden scope and start from reviewed KRX-free bytes. 7
    // additions lie under a forbidden prefix: one exact path exception each, 5 of them with pinned KRX lines. 4 additions
    // lie outside it.
    private class P3i6bCore(val path: String, val from: String, val to: String, val krx: String)
    private val p3i6bCores = listOf(
        P3i6bCore(base + "data/entitlements/AccessEpochStore.kt",
            "99b30f7f09d2ea48eab90bb0db89acd0039d69b2007938fd91f286af37d13caa",
            "5e673896f90e53846318fd6aafbdb27e99729adc51fe72ad6e344f1942f9d9cc",
            "2f15f82b021312951ffc56c16d9ad69b99488c7df60dade68579b90e7a1ec45e"),
        P3i6bCore(base + "data/entitlements/AccountDeletionCoordinator.kt",
            "f6b13a0032d91006e93d066b66632f4ecf566b160c46cae469208b66cc0ec403",
            "9f5c80a065e9946b747b30c8c78c8b491e860246231f644719ce1e448cec982d",
            "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855"),
        P3i6bCore(base + "data/entitlements/AuthAccessBinder.kt",
            "c1c29faf3b21825dedc3eb501c3ec10749a9a31126797c49d6be77ce7c7f899d",
            "a05425c45e3f47bde66d204d700df8878c35dbb41fa8c0aed99d7da93958f72c",
            "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855"),
        P3i6bCore(base + "data/entitlements/DataStoreAccessEpochStore.kt",
            "e351c4da9442753aab7f4f22213e547a70277240898b2d6edb29d8d67c910db9",
            "52fcc81f7a70660794e349075c43769f224ad392dade607bc5bfcf0a6323c51b",
            "213340a8faf61f1cf4507ac00fdf9013c4a6c103b2128058d3ee30675ffb698a"),
        P3i6bCore(base + "data/entitlements/DeletionAuthorizationSource.kt",
            "d8d8e6d6bc42088098759f2e13a6a35286980a49fcaf1b3f4acae33d9effb71f",
            "9d472a345f2cd6e4e0ce686f7888cf2bccb90bc167fb00c1da039ac65978fea5",
            "7cc7d402fe1d1241d586cce0d7d9d8428276e2a6d7d25416e10436799b5282ff"),
        P3i6bCore(base + "data/entitlements/PremiumAccessCoordinator.kt",
            "a71ec0ba6e7434b8329d117ba925aa966dea58ed250090e59c42c2547d2f4934",
            "0adbb20e77991b7ac2320ec4d70c71ce6e3187c35a50c813d3b2e44d56225cc5",
            "0a4a00eb92147d5229c916e0220191a6b6c3bbfd8e260f0b20a0e484cadf8052"),
        P3i6bCore(base + "data/entitlements/control/ControlLifecycle.kt",
            "453f62c7572e7232044614fc72b771f4e424856f4b8c0136cb5eac294a4bced8",
            "d0d72c4573702465b309ea1cfd46ec5464966f302dddae6ea5b0629cc55c000b",
            "23c7cc104f6a47273f44f3300126c5d8fbbe4e80f931fe6b38034655bf98ba61"),
        P3i6bCore(base + "data/entitlements/control/ControlRecordStore.kt",
            "03166d5003b55821969d9dc83c33d9131b3af8468c6c4549da06daebc520d995",
            "72f0750d627f44ef1015c9bf408a6966be67888f687e74fa173dce3f37f16621",
            "4f2d9e82f098e766009f3b7886a07b03d6efedf84b855614f4bd21e9a4a153e6"),
        P3i6bCore(base + "data/entitlements/control/ControlRestartModel.kt",
            "4f34b1633239f49b1e4d1a737e586ad135d2af275946a7171bf78c6cd3cd5658",
            "a8e05797cb9181ef85e64ef44b9b46000ca28b8e24d066ebf3cfd9ec7d8f45d4",
            "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855"),
        P3i6bCore(base + "data/entitlements/control/ControlRestartRunner.kt",
            "a4f8ebf11b07a6976a34f02971c64ddda9d09933413a16c1aedbbe15ab2a051c",
            "ed9ae7fd5acaf4ce050e0d61b34cc565cf7c9a3736266d516a0dc559e3218653",
            "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855"),
        P3i6bCore(base + "data/entitlements/control/CurrentNullSettlementTransition.kt",
            "097b2001c956e7cd76521a0d852ab6e0d584daff4e7207dc695209e8923625b8",
            "d7cd3e5025054cb539d64cadba254ffc2a2f7cabdbccf0fda01501f1a4c05e76",
            "0c392a418ac1da8a4dd698cf8628816d28db0fe1be94392b741272ecdf90cfd3"),
        P3i6bCore(base + "data/entitlements/control/NamespaceSettlementTransition.kt",
            "4d91b38b71684a986c2d6f4968a9dcf952978cd8c67998897767a8f5d6ab8687",
            "ef6a85219ebd078cd4a1045125d46ba58bc4545c792fefc67f0ae793680b72dd",
            "a6a17cd9ffceee81e928105aff5cd6af2b4bff78b3173c4c7b9b379f46177aca"),
        P3i6bCore(base + "data/entitlements/control/RecoverHoldTransition.kt",
            "4de546bdcc99662e9e94462dc6d640cebb4a0719532746ef3c7ff75c93d657be",
            "b4f75868e2ee972d61b8a8267de438aed0d085bc44acca34843b30bb2231ee6c",
            "18c1be13f18837461cc3e05b3b90d95180e0b5a18c98005ae096b16e6346dc76"),
        P3i6bCore(base + "data/entitlements/control/RecoverIntentTransition.kt",
            "d79c51294b90c4e3103d0d399976c57b2c4094d65f9b6c3beea57cc65f3c8ae4",
            "5ed4205b200c595b0a7a75c7093316bc3058f245229fef106f150336eac429e1",
            "ee4b72088114ef9644d0f76b69961b763cc0a368f5971ee8ee13254cf551060d"),
        P3i6bCore(base + "data/entitlements/control/RecoverSchemaAbsentLegacy.kt",
            "6193459fbffff344f221f3f3fad94ad4dcdaa8130dd2bea2d62de9d073dd2388",
            "9796f120c72d63cb518e655e9968a460243bacfddbcaa7e2028d9ada6b7ba0be",
            "d5d8d525e0543a8e0f8b86c734a76fad2e7bab1fa3f1b0e34c3d48305016e866"),
        P3i6bCore(base + "data/entitlements/control/RetiredNamespaceSettlementTransition.kt",
            "9234e8c5fc9f9993d137ca6e7b5cb97c1104dfec40414881162c9874e6a007c8",
            "5f990c48cb02c55c1342d10ba0d0ce9c06776b2f5640916cdd783b4697a41a55",
            "96bf657628a0503e396160e50f532bda53a762dede46f45d5ba88eedd5310200"),
        P3i6bCore(base + "data/entitlements/control/RetiredNullSettlementTransition.kt",
            "afe9d48f748de1f79d374234aaeb5444feedcd568e8b38464a9be1324c1cc386",
            "20a59335b6aa2d1180bd384a92a91e114d625135b5a52163b62ab580878ae93d",
            "79f0aaeca4272d74ba281fe17f4dcb028a29ff98d6a26965bb8e4a9f4a73fea1"),
        P3i6bCore(base + "data/entitlements/purge/PurgeControlSnapshotReader.kt",
            "36dba039b6780f246cf4f17cf8cdbb0437513a5025abd37ae2e45187d040f5ba",
            "e36367a29031313438c18a37cb704dfd030fc0d15cb8c70a3aff76cd1b12e41b",
            "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855"),
        P3i6bCore(base + "data/entitlements/purge/PurgeJournalCodec.kt",
            "9194f2f81d2431f689e7a026071e2604cfdfbdcf8b24097fd542d7aaf88ff711",
            "97adf21694caa0a3c39b32bfb99cdf9117241edbea53f47624540149ac3530fb",
            "076ad79f2692b0f430ecadc62518b6da3b81bcdf75efb6e494946718ead1022c"),
        P3i6bCore(base + "data/entitlements/purge/PurgeSettlementEngine.kt",
            "4e9bcf1d067deab9eec7d6c299be15a4ce9cb42aea48ccee711ec31179787ad0",
            "13b74340af9e33a2dabb403e0b4b73061ecda16f7a93701e437fb9f76a17e592",
            "859add1ccdc1ba6b4cbd221b60a4dce14c379a310e84a3554d2b4628d4f6fcea"),
        P3i6bCore(base + "data/graph/GraphRecorder.kt",
            "1bb584fbbc938c41643832a869d005e8e0c9f4f308e962d48d9e6bdb05e428bc",
            "fd9e7f0544f2747219c5188798c3083e2a7e0625f941f2201f4214c9075a5580",
            "0d94ed1d788474fb7db9bbb0631458c74407f070bb6efba806c022f922f26e3e"),
        P3i6bCore(base + "data/graph/GraphRecorderTopicSink.kt",
            "64d41199863e7dc9a3f93f63f8b6e5ffc834797a291110db8055abc3723ad46d",
            "b7d602896c7486e79cd8c7be0a9080399f9377e54ec0b43c06ae34db56318ba2",
            "e3b85e89f7a1111929eeac2e60eade2db50625d17f5087bbf307db6668fd41a1"),
        P3i6bCore(base + "data/graph/GraphSeriesSelectionSession.kt",
            "75e770fedc161fc6eb554be8a06b74cb13f87126e8c493b8b087157c5cf03161",
            "5b5513298fe75e3514f40cf51e31a9c316348cf711f376c2fef622fe948cf5d8",
            "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855"),
        P3i6bCore(base + "data/graph/GraphV2DiskStore.kt",
            "1c5972f7d0652c98ad2d6d303bd747dfc8fb34a704fe82d947b76aa176861a94",
            "5455e33f275ad2a6202730167d9a1f0283b5431cab8b7c641292725c265300a0",
            "16c9da79d5d200d5f2367bd942cb33422692b88aaa2e31dd5a5f3a409338e7e6"),
        P3i6bCore(base + "data/graph/GraphV2RequestCoordinator.kt",
            "fe78ef8c7256134cabf971537c5a3cca9eae0fa5b56e1cefecc2471c72be31e9",
            "c2e8ebfac476213f60402a5cebc78e235ee7df3ca0778b5dbbc3f8e6aefb21ee",
            "7cbd662553dc7cf795a9973385f1f07acfd532f20afd86830646c16e70299edb"),
        P3i6bCore(base + "data/graph/KrxGraphMemoryPurge.kt",
            "fa27bedb89675c972eb58fd8a3e0fc4d354f737e8d4b230c3f3ded59f7dd30f3",
            "867ac6590bdc4c25c663573b8750b5a35836d6aa4384b8e4c779c2e0d8415659",
            "58cf7a1cd4a76faca4d6635bb42612472a5d51bb50cd2e2d977a51703202863b"),
        P3i6bCore(base + "data/graph/ProcessGraphBuilder.kt",
            "2b5391786f22f0d9ab7c77c2959b6654acd80e425296dfcdc1d4914ebbd63b69",
            "bdabcc24a3b8212c87df1e2ba41f0bf510fd9a18ec9050d187c0f3600401df20",
            "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855"),
        P3i6bCore(base + "data/local/TopicLastKnownStore.kt",
            "15fb04e2f573f3525c5e8368c40d01231acc7a6fa9d3cd29f81e0b33fda7f61f",
            "dbba24fff35877443d85f32d22e37d3ff0ebcc95fdcd15046e56362ed48e2dd6",
            "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855"),
        P3i6bCore(base + "data/remote/TopicFocusProvider.kt",
            "a31bb3c78061a9ee7a40ad12a4d217c5c6061f3053de860f3935bfada911ef0b",
            "54326b353068e22957479ac220f16487ea34e68403651eb196ebb6bb8fac642c",
            "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855"),
        P3i6bCore(base + "data/remote/TopicGraphLossLedger.kt",
            "00e3ddc6688c4ba30f3a1487bb387eb9c8b3a26b9a9ee9d2565159a5825b77db",
            "f8e6a7d712377857fcc37d1ce49592c6584e2163ef2e4b6dd5efefd39572d4f0",
            "29a1759417e3aba83848901c9390c0591826a7c5b49a99b48ff46b10c1490eb8"),
        P3i6bCore(base + "data/remote/TopicRuntime.kt",
            "9868dd2899829d33ef748b83f9e4f3a9eedc4772610be5f935c08a559d715fcc",
            "740673ecef1046dfdf82f5b1b7bf800b76c01ca2a4be4b6201236e3d86da9863",
            "02691d175f058f252fe15f7b3d480d75384d64a932b6613fd96c1335c2e8701d"),
        P3i6bCore(base + "data/remote/TopicRuntimeOwner.kt",
            "6d59050226db832f59653c97cf53898c3721fccd54681b20dffacb10d0a55277",
            "87b4030ec0d5cebe051b678b3aa80b0dc6a82be97bbd265634fed3330ce92c9d",
            "234ddcf3be22830a470b42544091ab75bed096e27e420f9dee5158bc1f307260"),
        P3i6bCore(base + "data/remote/TopicSessionCoordinator.kt",
            "aacc1f52e4d42b8912f4348465f713657ea70c070fb377d8ea06b2768e5a989a",
            "8bd20b9fbba46c61f595d9ead83a4253f7dd4ed1bcb843b5b50f41e69bdd572a",
            "733d7f18a8ab5b98d2c8d4571c319a57ce20e482b130148892f83f1eccdb0500"),
        P3i6bCore(base + "di/EntitlementsModule.kt",
            "9537ca1da7ccb3baf965a9eedc9344c742ca8f49a61a1a20cf3da35588475086",
            "b55a39608f33c923b1112653a22bc8908685df8a92b7bc466917a8bae2d25db9",
            "5f4c513bf47f5f3d8275f977cacf867009fd00d2dddd8ccb64411734c13aaa62"),
        P3i6bCore(base + "ui/premium/graph/GraphV2ScreenStateHolder.kt",
            "dbe6b0279924e9116924ea1bbc0e63604db863ccc1d8ec79c5cbfeba4a4fdc02",
            "9ea384bbd12059e5550ef1be1957e417b4ed41c2055db47e9d1540db47237dc2",
            "bcb9b80cb17402ca6336edb2a5fc13c230378b17b5ed99e237e3004c7f7b024d"),
        P3i6bCore(base + "ui/viewmodel/AlertViewModel.kt",
            "a1442a693dbccf8a087946ff9a212e90ed84dd412d850c592608711fedac4c83",
            "df235779cba4b6ab2d3870d107e42482a81bf477c838fb359665c95d93e6ac22",
            "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855"))
    private val p3i6bReviewed get() = mapOf(
        base + "data/local/AppGraphCacheCutover.kt" to changedEntry(
            "96ebf0196863ace66910288433e568bf75007bad70cd1e64cce5d2871c278c89",
            "f3351d2e84aad20f510c39f3a7fe2c472859124882e12efc047a1e07fce725e5"),
        base + "data/local/BackupableUserIntentStore.kt" to changedEntry(
            "58745555b764413ab9f1f09329522189764fc251be527df488ffc72920c42fe7",
            "f64c9ec886048bb6ee968861a0d03d6a008f5a3f5e097f1cab76bebb4c365b2a"),
        base + "data/local/CutoverSettlement.kt" to changedEntry(
            "2add4ed40d37e0fb72775e67e2a6ed134d23a6995e8611ed550dd632540ed13f",
            "0832f9e65dac578dbcdcafc0a534a468a47617797a62cc1e6e2d9597207697b1"),
        base + "data/local/FreeTabStore.kt" to changedEntry(
            "213f424b1fca8f3358b4e3adc80e3aa978fe50d3eb9b02e00d064e1c3c63e851",
            "f51b273e47d8db0b0a6ffe06568fcd684f0cff29a7e565c45acc91169a92026c"),
        base + "data/local/FreeVisibleSeriesStore.kt" to changedEntry(
            "b85b4b509606bb7d5f4cdf257dc805e97fd7ddc5e44e4496d4091fc304fd7d66",
            "b7aaa6823a3e487c1875001135619ff35faed11957962fb04c6dcc30bab6ace5"),
        base + "data/local/GraphCacheCutover.kt" to changedEntry(
            "b5b133eb93784ada9a4c6ded31ed96c8d432ead50866cf85da94ca9acb7fd3ed",
            "2ef5d65609a3221370158a7c21ac55a43d213613a35ee02577a8f11494e4898a"),
        base + "data/local/GraphCacheMigration.kt" to changedEntry(
            "35e9424af960b6a9f61c1bcc519573bdb6e5ce0e03f249e8d2451397749fe2cf",
            "d0ea99bbf98e88e32b052140abb2eb84d8e315c9ff43130b444a1cc1d39f2f60"),
        base + "data/local/LastBankSelectionMigration.kt" to changedEntry(
            "a63aa30e498729f2fbc5062fd2f8d1b66a4511c76af5eb4ca997cc1909d6af88",
            "69a6cff25e2a59dfd876487c9fcbcee4c10310515a936525e05fecdb273b3def"),
        base + "data/local/LastSelectedBankMemory.kt" to changedEntry(
            "b5dd999b5500e206ad6e1d3f639c5946043fd4bca11ffce5701594b5173a34f2",
            "3c15a5e1024842e1f3db8baac88ff0ccc12736ca868f20e3c392b2299fc942ee"),
        base + "data/local/LastSelectedSourceMemory.kt" to changedEntry(
            "1162b4659959380c8ad42c451c0013746f54e9f6da77e2dfedbf3fc799815618",
            "78cd5caed4cc3291fa54e482bd8ca1fc7324fd31666b4e0c97204055a0d34d90"),
        base + "data/local/RatesCacheCutover.kt" to changedEntry(
            "933e8fac4225325ee643829d981215d5b6cb2b74f3dfeaba82e08bb52fb82bc5",
            "85f97675195d250d56722dbd6f927ec95f27e336c2ea597a3f013278e721c335"),
        base + "data/local/RatesCacheMigration.kt" to changedEntry(
            "534ad86ef6239b92500b3feb3b02a6f40004bc5b2d25a41fe1b91e9e4ef37c15",
            "7ab258534309aba2a1cb18ca8c1c441b71afd3c697218b8a2f9579a15141e721"),
        base + "data/local/RetiredStores.kt" to changedEntry(
            "ff2a71eb73eb2d077011a19519cbfe6d10792ca85acb2e0d439637afef1fabf1",
            "cd9279170490297d861ac4dd2bb5b3ab9e09b3ab25fbb9bb3f11c26d9d351768"),
        base + "data/local/RetiredStoresPurgeAdapter.kt" to changedEntry(
            "98cc89bbbd5461e41ddb759e12b51d6183605a96d4a23cfa0e5befea3e34dbf0",
            "e29788c417ac983fdcde2637091cf461d17030dc62e9730014aa67fae3dda3b0"),
        base + "data/local/UserIntentDataStore.kt" to changedEntry(
            "62ac2ff61a956667ff0f30b35220879373e6ac6de281bafd124208a9a36e49d0",
            "b8a47c8a990284ed19560e648cd82d45445c092eaca24153ecb792024d6650ff"),
        base + "service/PushIntentReconciler.kt" to changedEntry(
            "a53e5a2887f76941e856fd29aed965442370217246e1a85bf986cf127bed7c55",
            "2c100ee38107aa6a6ffefca6b4e113b99b2d8d8e8bce92b71dadcd35ff7a3ee1"),
        base + "service/PushNotificationManager.kt" to changedEntry(
            "1d8281c7c964a0763a48a0c43ea0a8d6fd2efed997cb4dc3f150275b74ae1c1c",
            "81a3dfba10b304c2254ecaaef601a81cb389fc636e3f7bb0f7e2a37ccd4c26ae"),
        base + "service/PushPrefsPurgeAdapter.kt" to changedEntry(
            "9e157043f659fab43dcb319cf7913a5da7a76d80e13140d93b112f571fc8c52e",
            "91665a4fb0cc69f82216559788454143ba48af494c13faf6444d5fc855efbaa1"),
        base + "service/PushRegistrationCoordinator.kt" to changedEntry(
            "b4bb09e8fef53920cb52c16a2776cc100855ad5fe9516f475a38ef79ce259d4e",
            "13a3f06d23c41e2e2c70f0c0f1e1ac5d33b6d92dc12a7929c8fe22fa8b1496cd"),
        base + "ui/free/FreeSnapshotViewModel.kt" to changedEntry(
            "606e9609a6590e7dffa0363c7d4a17a52bb56a53766d0bb87eb55a849798e15a",
            "7464569f35eb2f4b7d1066651e8224084fae1711fe3f22a89edd82901b3ddc88"),
        base + "ui/premium/PremiumTopicConsumer.kt" to changedEntry(
            "7fb88070921dc6b8530d39510e8e553b60e30098ddb1404abfa1801c27c1ee16",
            "5c23277a9c093ecfb5edfe7ee7964e7d7a460ba7c4e5af2f76150fe515f3a9fa"),
        base + "ui/premium/graph/GraphRuntimeRetirementPort.kt" to changedEntry(
            "611ce92838167706902c5a6ef89d673ed79a1040146cc96ec442fa8d210c65cd",
            "bebfabc5a33fc0e2e367237ef5159c1d86df29b5be73750ed3154cea897d0c7f"),
        base + "ui/premium/graph/GraphScreenHost.kt" to changedEntry(
            "5c38278473f6f3c2ab26ee91970f216b5f5f5e085a12f1a800ada59f9321ddd4",
            "a11bb134441ac3b96fcc14e63bb57d7f07050d2f13ca530b2df1a46324ece8f8"),
        base + "ui/settings/SettingsViewModel.kt" to changedEntry(
            "ab0c6778fc65624c912151059f7a1a730ff77e9e0e58a24870af62449a575894",
            "57fce7ebb45f9c256bb57d85317ce0324217747ad25ccedb4cbd1130c311ce84"))
    /** Added under a forbidden prefix: the file's hash and its pinned KRX lines, null when it names no KRX outside comments. */
    private val p3i6bAddedExcepted = mapOf<String, Pair<String, String?>>(
        base + "data/entitlements/AccessRestartCoordinator.kt" to ("febd1314e69b086d5ff6402ee12f3f2c617f8c5b5990b9b270015eb39903b5f8" to
            "e9edbe66e8ce4fcb5e43cfee5e1490bbd9c86624cdc443f8c1e8943782b9170e"),
        base + "data/entitlements/DeletionSettlementOwner.kt" to ("c9f20ae06370f7f163c53cb3cdfaf95e711d45e8cb10cbb50865beed888c0428" to
            "3772be9ab977e8660ac08b120e0638770dfa71d033dd4a53c8a030f2c89c689c"),
        base + "data/entitlements/purge/DerivedHereSettlementKeepPort.kt" to ("84a0111187d54e4d73e436df22823a9b4e890c9eab890961ca79216b39d2b864" to
            "769b5b04de341e0549f155a8b2c99efa6df9f97fa6e903b63998c4b7bc65b7c9"),
        base + "data/entitlements/purge/KnownRowKeepSettlement.kt" to ("a2ad79174866d40a0d379d395f64c5ff3babe1f78b9fbd446bd23622962e49d9" to
            "7b6e269a107746727bdcb831829f4aa246e79f718c4db954e391717572f956c4"),
        base + "data/entitlements/purge/SettlementAxisExecutor.kt" to ("b43ea13b9dd35f4e3e7f9843aae030c2d995e1102703206616ba0ea419a3caa6" to
            "6759275cfba227a866cad8b3b4c8d844e1970b825d0d5c93f21508d85291cfff"),
        base + "data/entitlements/purge/SettlementPassHold.kt" to ("07e60e36b14827b26704290b7c79cadba0dd9ac75489eaeb3b04e018c88fffe0" to
            null),
        base + "di/SettlementModule.kt" to ("8cbbeaf8c5c32d085adfb8e47af8ba213852b239277a3549b0c856cb8ce38764" to
            null))
    private val p3i6bAddedPlain = mapOf(
        base + "data/local/ConfirmedDeletionCutover.kt" to
            "34d03ed42054710d70e5ea6761c26ff7fa155919019d30d423898386fe3ec164",
        base + "data/local/CutoverRetrySignal.kt" to
            "b557ba59165cb342d48d8dbbc092d26aeb14dc07afd7f5e87ed3995ccbb84ebc",
        base + "data/local/PurgeWriterLifetime.kt" to
            "4c683bde3fc2d886f63cd9ca641a89ea9a6aea4842c8a49ce71d6412a462d1c0",
        base + "service/PushPrefsStorage.kt" to
            "5f16cdfb72d16859729eb78b591522e9690c08a2bcace7acd401f88fef53c703")
    /** The core paths whose comment-free KRX lines differ from their parent's. */
    private val p3i6bKrxLinesChanged = setOf(
        base + "data/entitlements/AccessEpochStore.kt",
        base + "data/entitlements/DataStoreAccessEpochStore.kt",
        base + "data/entitlements/DeletionAuthorizationSource.kt",
        base + "data/entitlements/PremiumAccessCoordinator.kt",
        base + "data/entitlements/control/RecoverHoldTransition.kt",
        base + "data/entitlements/purge/PurgeSettlementEngine.kt",
        base + "data/graph/GraphRecorder.kt",
        base + "data/graph/GraphRecorderTopicSink.kt",
        base + "data/graph/GraphV2DiskStore.kt",
        base + "data/graph/GraphV2RequestCoordinator.kt",
        base + "data/graph/KrxGraphMemoryPurge.kt",
        base + "data/remote/TopicGraphLossLedger.kt",
        base + "data/remote/TopicSessionCoordinator.kt",
        base + "di/EntitlementsModule.kt")
    private val p3i6bChanged get() = p3i6bCores.associate { it.path to changedEntry(it.from, it.to) } + p3i6bReviewed
    private val p3i6bAdded get() = p3i6bAddedExcepted.mapValues { it.value.first } + p3i6bAddedPlain
    private val p3i6bExcepted get() = p3i6bCores.map { it.path } + p3i6bAddedExcepted.keys
    private val expectedP3i6b get() = JsonObject(mapOf(
        "id" to JsonPrimitive("P3i-6b"),
        "source_parent" to JsonPrimitive(PostS6ApprovedDelta.P3I6B_PARENT),
        "approval_record_sha256" to JsonPrimitive(PostS6ApprovedDelta.P3I6B_DECISION),
        "changed" to JsonObject(p3i6bChanged),
        "added" to JsonObject(p3i6bAdded.mapValues { JsonPrimitive(it.value) })))

    private val pinP3i6a = "c0128db17d38b615c762ffeee02031e2478e69021c0f417dd598f3e8c41607d3"
    private val rawP3i6a by lazy {
        (rawP3i6b.toString(Charsets.UTF_8).substringBeforeLast(",\n    {\n      \"id\": \"P3i-6b\"") + "\n  ]\n}\n")
            .toByteArray().also { assertEquals(pinP3i6a, PostS6ApprovedDelta.sha(it)) }
    }
    private val jsonP3i6a by lazy { Json.parseToJsonElement(rawP3i6a.toString(Charsets.UTF_8)).jsonObject }
    private val ledgerP3i6a by lazy {
        val (found, ledger) = PostS6ApprovedDelta.parse(rawP3i6a, inventory, s64b, pinP3i6a)
        assertEquals(emptyList<String>(), found)
        checkNotNull(ledger)
    }

    /**
     * `krx/post_s6/p3i6b_parent_lines.json`: for each path this unit changed, the line ranges that differ from its parent and the
     * lines they held there, last range first (zero-based, half-open ranges of the current UTF-8 source lines). The restored bytes
     * are checked against the unit's `from`, so the resource vouches for nothing by itself.
     */
    private val p3i6bParentLines by lazy {
        val stream = checkNotNull(javaClass.getResourceAsStream("/krx/post_s6/p3i6b_parent_lines.json")) { "premise: the parent lines exist" }
        val json = stream.use { Json.parseToJsonElement(it.readBytes().toString(Charsets.UTF_8)).jsonObject }
        assertEquals(setOf("schema", "parent", "files"), json.keys)
        assertEquals(JsonPrimitive(1), json["schema"])
        assertEquals(PostS6ApprovedDelta.P3I6B_PARENT, json.str("parent"))
        json.getValue("files").jsonObject.mapValues { (_, edits) ->
            edits.jsonArray.map { edit ->
                val (start, end, lines) = edit.jsonArray
                Triple(start.jsonPrimitive.content.toInt(), end.jsonPrimitive.content.toInt(), lines.jsonArray.map { it.jsonPrimitive.content })
            }
        }
    }

    /** Reconstruct P3i-6a from the checkout: drop this unit's additions and restore each changed file's lines at 18a72816. */
    private val sourcesP3i6a by lazy {
        val files = sourcesP3i6b.toMutableMap()
        for ((path, hash) in p3i6bAdded) assertEquals(path, hash, PostS6ApprovedDelta.sha(checkNotNull(files.remove(path)) { "missing $path" }))
        assertEquals("P3I6B premise: parent lines for exactly the changed paths", p3i6bChanged.keys, p3i6bParentLines.keys)
        for ((path, entry) in p3i6bChanged) {
            val bytes = files.getValue(path)
            assertEquals(path, entry.str("to"), PostS6ApprovedDelta.sha(bytes))
            files[path] = bytes.restoreLines {
                for ((start, end, original) in p3i6bParentLines.getValue(path)) replaceLines(start, end, *original.toTypedArray())
            }.also { assertEquals(path, entry.str("from"), PostS6ApprovedDelta.sha(it)) }
        }
        assertEquals(emptyList<String>(), PostS6ApprovedDelta.actualErrors(ledgerP3i6a, files))
        files
    }

    @Test fun P3I6B_F01_exactManifestLedgerAndSources() {
        val raw = rawP3i6b
        val latest = jsonP3i6b
        assertEquals(jsonP3i6a.with("units", JsonArray(jsonP3i6a.getValue("units").jsonArray + expectedP3i6b)), latest)
        assertEquals(pinP3i6b, PostS6ApprovedDelta.sha(raw))

        val before = ledgerP3i6a
        val ledger = ledgerP3i6b
        val from = p3i6bChanged.mapValues { it.value.str("from") }
        val to = p3i6bChanged.mapValues { it.value.str("to") }
        val pinnedAdditions = p3i6bAddedExcepted.filterValues { it.second != null }
        assertEquals("P3I6B premise: 60 changed and 11 added paths, none in both", 60 + 11, (p3i6bChanged.keys + p3i6bAdded.keys).size)
        assertEquals("P3I6B premise: one row per core path", 36, p3i6bCores.map { it.path }.toSet().size)
        assertEquals("P3I6B premise: the other tables", listOf(24, 7, 5, 4, 14),
            listOf(p3i6bReviewed.size, p3i6bAddedExcepted.size, pinnedAdditions.size, p3i6bAddedPlain.size, p3i6bKrxLinesChanged.size))
        for (path in p3i6bAdded.keys) assertFalse("P3I6B premise: a new path $path", path in before.final)
        val firstLinks = from.filterKeys { it !in before.original }
        assertEquals("P3I6B premise: the paths this unit changes for the first time since the freeze", 38, firstLinks.size)
        for ((path, hash) in from - firstLinks.keys) assertEquals("P3I6B premise: $path continues from its last link", hash, before.final[path])
        assertEquals(before.original + firstLinks + p3i6bAdded.keys.associateWith { null }, ledger.original)
        assertEquals(before.final + to + p3i6bAdded, ledger.final)
        assertEquals(before.lastFrom + from + p3i6bAdded.keys.associateWith { null }, ledger.lastFrom)
        assertEquals(before.changed + firstLinks.keys, ledger.changed)
        assertEquals(before.added + p3i6bAdded.keys, ledger.added)
        assertEquals("P3I6B: a changed path leaves its addition's pin; this unit's pinned additions join",
            (before.lastAddedKrx - from.keys).mapValues { it.value.krxLinesSha256 } + pinnedAdditions.mapValues { it.value.second },
            ledger.lastAddedKrx.mapValues { it.value.krxLinesSha256 })
        assertEquals("P3I6B: the pinned additions are P3i-1's, P3i-3's and this unit's", mapOf("P3i-1" to 1, "P3i-3" to 1, "P3i-6b" to 5),
            PostS6ApprovedDelta.ADDED_EXCEPTIONS.filter { it.krxLinesSha256 != null && it.unitId != "S10-37" && it.unitId != "S10-39" }.groupingBy { it.unitId }.eachCount())

        fun forbidden(path: String) = path in PostS6ApprovedDelta.FORBIDDEN_PATHS || PostS6ApprovedDelta.FORBIDDEN_PREFIXES.any { path.startsWith(it) }
        for (path in p3i6bExcepted) assertTrue("P3I6B premise: a forbidden S6 surface: $path", forbidden(path))
        for (path in p3i6bAddedExcepted.keys) assertFalse("P3I6B premise: under a prefix, not a listed path: $path", path in PostS6ApprovedDelta.FORBIDDEN_PATHS)
        for (path in p3i6bReviewed.keys + p3i6bAddedPlain.keys) assertFalse("P3I6B premise: outside the forbidden scope: $path", forbidden(path))
        for ((path, entry) in p3i6bReviewed) {
            assertTrue("$path: the bytes before P3i-6b are reviewed KRX-free", entry.str("from") in PostS6ApprovedDelta.NO_KRX_REVIEWED)
        }
        for (core in p3i6bCores) {
            assertFalse("${core.path}: an excepted path's parent is not on the KRX-free list", core.from in PostS6ApprovedDelta.NO_KRX_REVIEWED)
        }
        val cores = PostS6ApprovedDelta.CORE_EXCEPTIONS.filter { it.unitId == "P3i-6b" }
        assertEquals("P3I6B: one core exception per forbidden change", p3i6bCores.size, cores.size)
        assertEquals(
            p3i6bCores.associate { it.path to listOf(PostS6ApprovedDelta.P3I6B_PARENT, PostS6ApprovedDelta.P3I6B_DECISION, it.from, it.to, it.krx) },
            cores.associate { it.path to listOf(it.sourceParent, it.approvalRecordSha256, it.from, it.to, it.krxLinesSha256) })
        val additions = PostS6ApprovedDelta.ADDED_EXCEPTIONS.filter { it.unitId == "P3i-6b" }
        assertEquals("P3I6B: one path exception per forbidden addition", p3i6bAddedExcepted.size, additions.size)
        assertEquals(
            p3i6bAddedExcepted.mapValues { listOf(PostS6ApprovedDelta.P3I6B_PARENT, PostS6ApprovedDelta.P3I6B_DECISION, it.value.first, it.value.second) },
            additions.associate { it.path to listOf(it.sourceParent, it.approvalRecordSha256, it.to, it.krxLinesSha256) })

        val actual = sourcesP3i6b
        assertEquals(emptyList<String>(), PostS6ApprovedDelta.actualErrors(ledger, actual))
        val parents = sourcesP3i6a
        assertEquals(actual.keys - p3i6bAdded.keys, parents.keys)
        val krx = Regex("(?i)krx")
        fun text(files: Map<String, ByteArray>, path: String) = files.getValue(path).toString(Charsets.UTF_8)
        fun namesKrx(source: String) = krx.containsMatchIn(PostS6ApprovedDelta.codeAndStrings(source))
        for (core in p3i6bCores) {
            assertEquals(core.path, core.to, PostS6ApprovedDelta.sha(actual.getValue(core.path)))
            assertEquals(core.path, core.from, PostS6ApprovedDelta.sha(parents.getValue(core.path)))
            assertEquals(core.path, core.krx, PostS6ApprovedDelta.krxLinesSha256(text(actual, core.path)))
            assertEquals("P3I6B: ${core.path} changes its KRX lines exactly when the decision lists it", core.path in p3i6bKrxLinesChanged,
                PostS6ApprovedDelta.krxLinesSha256(text(parents, core.path)) != core.krx)
        }
        assertTrue("P3I6B premise: the listed paths are core paths", p3i6bCores.map { it.path }.containsAll(p3i6bKrxLinesChanged))
        for (path in p3i6bReviewed.keys) {
            assertFalse("P3I6B: $path named no KRX outside comments", namesKrx(text(parents, path)))
            assertFalse("P3I6B: $path names no KRX outside comments", namesKrx(text(actual, path)))
        }
        for ((path, added) in p3i6bAddedExcepted) {
            val (hash, pin) = added
            assertEquals(path, hash, PostS6ApprovedDelta.sha(actual.getValue(path)))
            if (pin == null) assertFalse("P3I6B: $path names no KRX outside comments", namesKrx(text(actual, path)))
            else {
                assertTrue("P3I6B premise: $path names KRX outside comments", namesKrx(text(actual, path)))
                assertEquals(path, pin, PostS6ApprovedDelta.krxLinesSha256(text(actual, path)))
            }
        }
        for ((path, hash) in p3i6bAddedPlain) {
            assertEquals(path, hash, PostS6ApprovedDelta.sha(actual.getValue(path)))
            assertFalse("P3I6B: $path names no KRX outside comments", namesKrx(text(actual, path)))
        }
        assertEquals("P3I6B: a history path at its final bytes goes back to its history hash; a path added after the freeze is dropped",
            ledger.original.filterKeys { it in p3i6bChanged || it in p3i6bAdded }.mapNotNull { (path, hash) -> hash?.let { path to it } }.toMap(),
            PostS6ApprovedDelta.project(to + p3i6bAdded, ledger))
    }

    @Test fun P3I6B_F02_pinFailsFirstForEveryChangedTail() {
        val text = rawP3i6b.toString(Charsets.UTF_8)
        val pin = pinP3i6b
        assertEquals(emptyList<String>(), errorsRaw(text, pin))
        val start = text.lastIndexOf("\"id\": \"P3i-6b\"")
        assertTrue(start >= 0)
        val prefix = text.take(start)
        val tail = text.drop(start)
        val fields = listOf("P3i-6b", PostS6ApprovedDelta.P3I6B_PARENT, PostS6ApprovedDelta.P3I6B_DECISION) +
            p3i6bChanged.keys + p3i6bChanged.values.flatMap { listOf(it.str("from"), it.str("to")) } + p3i6bAdded.keys + p3i6bAdded.values
        for (field in fields) {
            assertTrue(field, field in tail)
            assertEquals(field, "approval-pin", errorsRaw(prefix + tail.replace(field, someHash), pin).firstOrNull())
        }
        assertEquals(listOf("approval-pin"), errorsRaw(text + " ", pin))
    }

    @Test fun P3I6B_F03_withoutTheFilePinEachFieldStillBindsItsException() {
        val text = rawP3i6b.toString(Charsets.UTF_8)
        assertEquals(emptyList<String>(), errorsRaw(text))
        val start = text.lastIndexOf("\"id\": \"P3i-6b\"")
        assertTrue(start >= 0)
        val prefix = text.take(start)
        val tail = text.drop(start)
        fun edited(label: String, old: String, new: String): List<String> {
            assertEquals("P3I6B premise: $label occurs once in the unit", 2, tail.split(old).size)
            return errorsRaw(prefix + tail.replace(old, new))
        }
        for ((label, edit) in listOf(
            "unit" to ("\"id\": \"P3i-6b\"" to "\"id\": \"P3i-6b-probe\""),
            "parent" to (PostS6ApprovedDelta.P3I6B_PARENT to "0".repeat(39) + "1"),
            "approval" to (PostS6ApprovedDelta.P3I6B_DECISION to someHash)
        )) {
            val errors = edited(label, edit.first, edit.second)
            for (path in p3i6bExcepted) assertTrue("P3I6B: a different $label is not excepted for $path", "forbidden $path" in errors)
        }
        fun moved(path: String) = path.removeSuffix(".kt") + "Probe.kt"
        for (core in p3i6bCores) {
            for ((label, old) in listOf("from" to core.from, "to" to core.to)) {
                val errors = edited("${core.path} $label", old, someHash)
                assertTrue("P3I6B: a different $label is not excepted for ${core.path}, got $errors", "forbidden ${core.path}" in errors)
            }
            val errors = edited("${core.path} path", "\"${core.path}\"", "\"${moved(core.path)}\"")
            assertTrue("P3I6B: the exception does not follow ${core.path} to another path, got $errors",
                "krx-before-unreviewed ${moved(core.path)}" in errors)
        }
        for ((path, entry) in p3i6bReviewed) {
            val errors = edited("$path from", entry.str("from"), someHash)
            assertTrue("P3I6B: $path may not start from unreviewed bytes, got $errors", "krx-before-unreviewed $path" in errors)
        }
        val existing = base + "data/entitlements/DeletionRecord.kt"
        assertTrue("P3I6B premise: an existing path this unit leaves alone", existing in ledgerP3i6a.final && existing !in p3i6bChanged)
        for ((path, added) in p3i6bAddedExcepted) {
            val hash = added.first
            assertTrue("P3I6B: a different hash is not excepted for $path", "forbidden $path" in edited("$path hash", hash, someHash))
            assertTrue("P3I6B: the exception does not follow $path to another path",
                "forbidden ${moved(path)}" in edited("$path path", "\"$path\"", "\"${moved(path)}\""))
            assertTrue("P3I6B: $path may not replace an existing path",
                "added-existing $existing" in edited("$path as existing", "\"$path\"", "\"$existing\""))
            val exception = PostS6ApprovedDelta.ADDED_EXCEPTIONS.single { it.unitId == "P3i-6b" && it.path == path }
            assertTrue(path, exception.matches("P3i-6b", expectedP3i6b, path, hash, existed = false))
            assertFalse("P3I6B: a new path only: $path", exception.matches("P3i-6b", expectedP3i6b, path, hash, existed = true))
        }
    }

    @Test fun P3I6B_F04_contaminatedSourcesAreRejectedAndStayVisible() {
        val actual = sourcesP3i6b
        val ledger = ledgerP3i6b
        assertEquals(emptyList<String>(), PostS6ApprovedDelta.actualErrors(ledger, actual))
        val lineError = p3i6bCores.associate { it.path to "core-krx-lines" } +
            p3i6bAddedExcepted.mapValues { if (it.value.second != null) "added-krx-lines" else "krx-reference" } +
            (p3i6bReviewed.keys + p3i6bAddedPlain.keys).associateWith { "krx-reference" }
        assertEquals(p3i6bChanged.keys + p3i6bAdded.keys, lineError.keys)
        for ((path, error) in lineError) {
            val bytes = actual.getValue(path) + "\nprivate const val P3I6B_PROBE = \"krx\"\n".toByteArray()
            assertEquals(path, listOf("actual-hash $path", "$error $path"), PostS6ApprovedDelta.actualErrors(ledger, actual + (path to bytes)))
            val hash = PostS6ApprovedDelta.sha(bytes)
            assertEquals(path, mapOf(path to hash), PostS6ApprovedDelta.project(mapOf(path to hash), ledger))
        }
    }

    @Test fun P3I6B_F05_thePinnedLinesFollowTheExactLastLink() {
        val ledger = ledgerP3i6b
        val actual = sourcesP3i6b
        val krx = Regex("(?i)krx")
        fun namesKrx(path: String) = krx.containsMatchIn(PostS6ApprovedDelta.codeAndStrings(actual.getValue(path).toString(Charsets.UTF_8)))
        val pinnedAdditions = p3i6bAddedExcepted.filterValues { it.second != null }.keys
        for (path in p3i6bCores.map { it.path } + pinnedAdditions) {
            val comment = actual.getValue(path) + "\n// krx\n".toByteArray()
            assertEquals("P3I6B: a KRX word in a comment only: $path", listOf("actual-hash $path"),
                PostS6ApprovedDelta.actualErrors(ledger, actual + (path to comment)))
        }
        // Without this unit's exact from/to pair no rule vouches for a core path's KRX lines.
        for (core in p3i6bCores) {
            val otherFrom = PostS6ApprovedDelta.Ledger(ledger.original, ledger.final, ledger.lastFrom + (core.path to someHash), ledger.lastAddedKrx)
            assertEquals("P3I6B: the pin binds through the exact last link only: ${core.path}",
                if (namesKrx(core.path)) listOf("krx-reference ${core.path}") else emptyList(),
                PostS6ApprovedDelta.actualErrors(otherFrom, actual))
        }
        // Without its exception as the last link, a pinned addition falls back to the KRX-free rule.
        for (path in pinnedAdditions) {
            val unpinned = PostS6ApprovedDelta.Ledger(ledger.original, ledger.final, ledger.lastFrom, ledger.lastAddedKrx - path)
            assertEquals("P3I6B: the pin binds through the addition's exception only: $path", listOf("krx-reference $path"),
                PostS6ApprovedDelta.actualErrors(unpinned, actual))
            val later = PostS6ApprovedDelta.Ledger(ledger.original, ledger.final, ledger.lastFrom + (path to someHash), ledger.lastAddedKrx)
            assertEquals("P3I6B: a later link ends the addition's pin: $path", listOf("krx-reference $path"),
                PostS6ApprovedDelta.actualErrors(later, actual))
        }
        assertTrue("P3I6B premise: some core path names no KRX, so its pinned lines are the empty text",
            p3i6bCores.any { !namesKrx(it.path) && it.krx == PostS6ApprovedDelta.sha(ByteArray(0)) })
    }
    // P3i-6c binds the deletion terminal (S6 scope decision R4c/S10/p3i/decision_p3i6c_s6_scope.r1.md).
    // 5 changes touch forbidden S6 surfaces: one exact core exception each, with its comment-free KRX lines pinned;
    // 0 of them change those lines. 6 changes lie outside the forbidden scope and start from
    // reviewed KRX-free bytes. No path is added.
    private class P3i6cCore(val path: String, val from: String, val to: String, val krx: String)
    private val p3i6cCores = listOf(
        P3i6cCore(base + "admission/DeletionGate.kt",
            "6fcc983c7d03c3052c022a00fda2d2d0fcaef1ad07f9133eb9c2b23e170ebef6",
            "99bca694ba613cdfe890746d698716bfcb84ee42d5f2af02e136c64296293d48",
            "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855"),
        P3i6cCore(base + "data/auth/FirebaseAuthTokenSource.kt",
            "8871b96c1a343ec844efaeb5c1835c242ea6060ab9ad8de2b57a754dfe32ddac",
            "3e4e3be28ff216496c24626ce1b355cc15de74eb58bc860ab5586f9e111efe90",
            "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855"),
        P3i6cCore(base + "data/entitlements/DeletionSettlementOwner.kt",
            "c9f20ae06370f7f163c53cb3cdfaf95e711d45e8cb10cbb50865beed888c0428",
            "ce3b7fa6d254457288e19d155633d61a3aa6a9428f21f44dd14f4f1041d03838",
            "3772be9ab977e8660ac08b120e0638770dfa71d033dd4a53c8a030f2c89c689c"),
        P3i6cCore(base + "data/remote/TopicRuntimeOwner.kt",
            "87b4030ec0d5cebe051b678b3aa80b0dc6a82be97bbd265634fed3330ce92c9d",
            "5d2f6d3cd148332860c71db1a4fffa68a59d656c8173e6353951f136f0e5eaba",
            "234ddcf3be22830a470b42544091ab75bed096e27e420f9dee5158bc1f307260"),
        P3i6cCore(base + "di/SettlementModule.kt",
            "8cbbeaf8c5c32d085adfb8e47af8ba213852b239277a3549b0c856cb8ce38764",
            "f0befb42f2ec5e1200a4ff441efa8a57c79512095de8f34547b4ab66ed9425b6",
            "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855"))
    private val p3i6cReviewed get() = mapOf<String, JsonObject>(
        base + "data/local/BackupableUserIntentStore.kt" to changedEntry(
            "f64c9ec886048bb6ee968861a0d03d6a008f5a3f5e097f1cab76bebb4c365b2a",
            "53b2d0f3eeaede960fc042415bbda3918d5f640944553fc8ad2e359724571dea"),
        base + "data/local/CacheService.kt" to changedEntry(
            "02820fd4c0b411a46160a8ff19f573b7d970165ed85a43c33fe82e8832113ef3",
            "ec9d06d8d116cc7779719da54e0163bd1d92e14789e3c00d12a309b192dda6e2"),
        base + "data/local/PurgeWriterLifetime.kt" to changedEntry(
            "4c683bde3fc2d886f63cd9ca641a89ea9a6aea4842c8a49ce71d6412a462d1c0",
            "4c0b9e2d26092de0b71d17b47e09e7e6e68baaa1fd04170dfbf2cce16f517641"),
        base + "service/PushNotificationManager.kt" to changedEntry(
            "81a3dfba10b304c2254ecaaef601a81cb389fc636e3f7bb0f7e2a37ccd4c26ae",
            "3c4f6a9c15f9bfa060ace7a0e571ad81f3c27694f86e53bf892c9407fd82bedb"),
        base + "service/PushPrefsStorage.kt" to changedEntry(
            "5f16cdfb72d16859729eb78b591522e9690c08a2bcace7acd401f88fef53c703",
            "1167b8387b3020059d00b7fc531557c2a9af4e638cef60aada8d6ca1ad9a50c1"),
        base + "service/PushRegistrationCoordinator.kt" to changedEntry(
            "13a3f06d23c41e2e2c70f0c0f1e1ac5d33b6d92dc12a7929c8fe22fa8b1496cd",
            "77f896c2cb0a47681286ee05b66fa49f02077bb112df4f5d94b4c8c42c474f31"))
    /** Added under a forbidden prefix: the file's hash and its pinned KRX lines, null when it names no KRX outside comments. */
    private val p3i6cAddedExcepted = mapOf<String, Pair<String, String?>>(
)
    private val p3i6cAddedPlain = mapOf<String, String>(
)
    /** The core paths whose comment-free KRX lines differ from their parent's. */
    private val p3i6cKrxLinesChanged = setOf<String>(
)
    private val p3i6cChanged get() = p3i6cCores.associate { it.path to changedEntry(it.from, it.to) } + p3i6cReviewed
    private val p3i6cAdded get() = p3i6cAddedExcepted.mapValues { it.value.first } + p3i6cAddedPlain
    private val p3i6cExcepted get() = p3i6cCores.map { it.path } + p3i6cAddedExcepted.keys
    private val expectedP3i6c get() = JsonObject(mapOf(
        "id" to JsonPrimitive("P3i-6c"),
        "source_parent" to JsonPrimitive(PostS6ApprovedDelta.P3I6C_PARENT),
        "approval_record_sha256" to JsonPrimitive(PostS6ApprovedDelta.P3I6C_DECISION),
        "changed" to JsonObject(p3i6cChanged),
        "added" to JsonObject(p3i6cAdded.mapValues { JsonPrimitive(it.value) })))

    private val pinP3i6b = "6c3ebb333bf11cc3f5407fcd4f3edfbbe9d264c06f7de5e7795fdb64390db221"
    private val rawP3i6b by lazy {
        (rawP3i6c.toString(Charsets.UTF_8).substringBeforeLast(",\n    {\n      \"id\": \"P3i-6c\"") + "\n  ]\n}\n")
            .toByteArray().also { assertEquals(pinP3i6b, PostS6ApprovedDelta.sha(it)) }
    }
    private val jsonP3i6b by lazy { Json.parseToJsonElement(rawP3i6b.toString(Charsets.UTF_8)).jsonObject }
    private val ledgerP3i6b by lazy {
        val (found, ledger) = PostS6ApprovedDelta.parse(rawP3i6b, inventory, s64b, pinP3i6b)
        assertEquals(emptyList<String>(), found)
        checkNotNull(ledger)
    }

    /**
     * `krx/post_s6/p3i6c_parent_lines.json`: for each path this unit changed, the line ranges that differ from its parent and the
     * lines they held there, last range first (zero-based, half-open ranges of the current UTF-8 source lines). The restored bytes
     * are checked against the unit's `from`, so the resource vouches for nothing by itself.
     */
    private val p3i6cParentLines by lazy {
        val stream = checkNotNull(javaClass.getResourceAsStream("/krx/post_s6/p3i6c_parent_lines.json")) { "premise: the parent lines exist" }
        val json = stream.use { Json.parseToJsonElement(it.readBytes().toString(Charsets.UTF_8)).jsonObject }
        assertEquals(setOf("schema", "parent", "files"), json.keys)
        assertEquals(JsonPrimitive(1), json["schema"])
        assertEquals(PostS6ApprovedDelta.P3I6C_PARENT, json.str("parent"))
        json.getValue("files").jsonObject.mapValues { (_, edits) ->
            edits.jsonArray.map { edit ->
                val (start, end, lines) = edit.jsonArray
                Triple(start.jsonPrimitive.content.toInt(), end.jsonPrimitive.content.toInt(), lines.jsonArray.map { it.jsonPrimitive.content })
            }
        }
    }

    /** Reconstruct P3i-6b from the checkout: drop this unit's additions and restore each changed file's lines at 6c8164e6. */
    private val sourcesP3i6b by lazy {
        val files = sourcesP3i6c.toMutableMap()
        for ((path, hash) in p3i6cAdded) assertEquals(path, hash, PostS6ApprovedDelta.sha(checkNotNull(files.remove(path)) { "missing $path" }))
        assertEquals("P3I6C premise: parent lines for exactly the changed paths", p3i6cChanged.keys, p3i6cParentLines.keys)
        for ((path, entry) in p3i6cChanged) {
            val bytes = files.getValue(path)
            assertEquals(path, entry.str("to"), PostS6ApprovedDelta.sha(bytes))
            files[path] = bytes.restoreLines {
                for ((start, end, original) in p3i6cParentLines.getValue(path)) replaceLines(start, end, *original.toTypedArray())
            }.also { assertEquals(path, entry.str("from"), PostS6ApprovedDelta.sha(it)) }
        }
        assertEquals(emptyList<String>(), PostS6ApprovedDelta.actualErrors(ledgerP3i6b, files))
        files
    }

    @Test fun P3I6C_F01_exactManifestLedgerAndSources() {
        val raw = rawP3i6c
        val latest = jsonP3i6c
        assertEquals(jsonP3i6b.with("units", JsonArray(jsonP3i6b.getValue("units").jsonArray + expectedP3i6c)), latest)
        assertEquals(pinP3i6c, PostS6ApprovedDelta.sha(raw))

        val before = ledgerP3i6b
        val ledger = ledgerP3i6c
        val from = p3i6cChanged.mapValues { it.value.str("from") }
        val to = p3i6cChanged.mapValues { it.value.str("to") }
        val pinnedAdditions = p3i6cAddedExcepted.filterValues { it.second != null }
        assertEquals("P3I6C premise: 11 changed and 0 added paths, none in both", 11 + 0, (p3i6cChanged.keys + p3i6cAdded.keys).size)
        assertEquals("P3I6C premise: one row per core path", 5, p3i6cCores.map { it.path }.toSet().size)
        assertEquals("P3I6C premise: the other tables", listOf(6, 0, 0, 0, 0),
            listOf(p3i6cReviewed.size, p3i6cAddedExcepted.size, pinnedAdditions.size, p3i6cAddedPlain.size, p3i6cKrxLinesChanged.size))
        for (path in p3i6cAdded.keys) assertFalse("P3I6C premise: a new path $path", path in before.final)
        val firstLinks = from.filterKeys { it !in before.original }
        assertEquals("P3I6C premise: the paths this unit changes for the first time since the freeze", 1, firstLinks.size)
        for ((path, hash) in from - firstLinks.keys) assertEquals("P3I6C premise: $path continues from its last link", hash, before.final[path])
        assertEquals(before.original + firstLinks + p3i6cAdded.keys.associateWith { null }, ledger.original)
        assertEquals(before.final + to + p3i6cAdded, ledger.final)
        assertEquals(before.lastFrom + from + p3i6cAdded.keys.associateWith { null }, ledger.lastFrom)
        assertEquals(before.changed + firstLinks.keys, ledger.changed)
        assertEquals(before.added + p3i6cAdded.keys, ledger.added)
        assertEquals("P3I6C: a changed path leaves its addition's pin; this unit's pinned additions join",
            (before.lastAddedKrx - from.keys).mapValues { it.value.krxLinesSha256 } + pinnedAdditions.mapValues { it.value.second },
            ledger.lastAddedKrx.mapValues { it.value.krxLinesSha256 })
        assertEquals("P3I6C: the pinned additions are P3i-1's, P3i-3's and P3i-6b's; this unit pins none", mapOf("P3i-1" to 1, "P3i-3" to 1, "P3i-6b" to 5),
            PostS6ApprovedDelta.ADDED_EXCEPTIONS.filter { it.krxLinesSha256 != null && it.unitId != "S10-37" && it.unitId != "S10-39" }.groupingBy { it.unitId }.eachCount())

        fun forbidden(path: String) = path in PostS6ApprovedDelta.FORBIDDEN_PATHS || PostS6ApprovedDelta.FORBIDDEN_PREFIXES.any { path.startsWith(it) }
        for (path in p3i6cExcepted) assertTrue("P3I6C premise: a forbidden S6 surface: $path", forbidden(path))
        for (path in p3i6cAddedExcepted.keys) assertFalse("P3I6C premise: under a prefix, not a listed path: $path", path in PostS6ApprovedDelta.FORBIDDEN_PATHS)
        for (path in p3i6cReviewed.keys + p3i6cAddedPlain.keys) assertFalse("P3I6C premise: outside the forbidden scope: $path", forbidden(path))
        for ((path, entry) in p3i6cReviewed) {
            assertTrue("$path: the bytes before P3i-6c are reviewed KRX-free", entry.str("from") in PostS6ApprovedDelta.NO_KRX_REVIEWED)
        }
        for (core in p3i6cCores) {
            assertFalse("${core.path}: an excepted path's parent is not on the KRX-free list", core.from in PostS6ApprovedDelta.NO_KRX_REVIEWED)
        }
        val cores = PostS6ApprovedDelta.CORE_EXCEPTIONS.filter { it.unitId == "P3i-6c" }
        assertEquals("P3I6C: one core exception per forbidden change", p3i6cCores.size, cores.size)
        assertEquals(
            p3i6cCores.associate { it.path to listOf(PostS6ApprovedDelta.P3I6C_PARENT, PostS6ApprovedDelta.P3I6C_DECISION, it.from, it.to, it.krx) },
            cores.associate { it.path to listOf(it.sourceParent, it.approvalRecordSha256, it.from, it.to, it.krxLinesSha256) })
        val additions = PostS6ApprovedDelta.ADDED_EXCEPTIONS.filter { it.unitId == "P3i-6c" }
        assertEquals("P3I6C: one path exception per forbidden addition", p3i6cAddedExcepted.size, additions.size)
        assertEquals(
            p3i6cAddedExcepted.mapValues { listOf(PostS6ApprovedDelta.P3I6C_PARENT, PostS6ApprovedDelta.P3I6C_DECISION, it.value.first, it.value.second) },
            additions.associate { it.path to listOf(it.sourceParent, it.approvalRecordSha256, it.to, it.krxLinesSha256) })

        val actual = sourcesP3i6c
        assertEquals(emptyList<String>(), PostS6ApprovedDelta.actualErrors(ledger, actual))
        val parents = sourcesP3i6b
        assertEquals(actual.keys - p3i6cAdded.keys, parents.keys)
        val krx = Regex("(?i)krx")
        fun text(files: Map<String, ByteArray>, path: String) = files.getValue(path).toString(Charsets.UTF_8)
        fun namesKrx(source: String) = krx.containsMatchIn(PostS6ApprovedDelta.codeAndStrings(source))
        for (core in p3i6cCores) {
            assertEquals(core.path, core.to, PostS6ApprovedDelta.sha(actual.getValue(core.path)))
            assertEquals(core.path, core.from, PostS6ApprovedDelta.sha(parents.getValue(core.path)))
            assertEquals(core.path, core.krx, PostS6ApprovedDelta.krxLinesSha256(text(actual, core.path)))
            assertEquals("P3I6C: ${core.path} changes its KRX lines exactly when the decision lists it", core.path in p3i6cKrxLinesChanged,
                PostS6ApprovedDelta.krxLinesSha256(text(parents, core.path)) != core.krx)
        }
        assertTrue("P3I6C premise: the listed paths are core paths", p3i6cCores.map { it.path }.containsAll(p3i6cKrxLinesChanged))
        for (path in p3i6cReviewed.keys) {
            assertFalse("P3I6C: $path named no KRX outside comments", namesKrx(text(parents, path)))
            assertFalse("P3I6C: $path names no KRX outside comments", namesKrx(text(actual, path)))
        }
        for ((path, added) in p3i6cAddedExcepted) {
            val (hash, pin) = added
            assertEquals(path, hash, PostS6ApprovedDelta.sha(actual.getValue(path)))
            if (pin == null) assertFalse("P3I6C: $path names no KRX outside comments", namesKrx(text(actual, path)))
            else {
                assertTrue("P3I6C premise: $path names KRX outside comments", namesKrx(text(actual, path)))
                assertEquals(path, pin, PostS6ApprovedDelta.krxLinesSha256(text(actual, path)))
            }
        }
        for ((path, hash) in p3i6cAddedPlain) {
            assertEquals(path, hash, PostS6ApprovedDelta.sha(actual.getValue(path)))
            assertFalse("P3I6C: $path names no KRX outside comments", namesKrx(text(actual, path)))
        }
        assertEquals("P3I6C: a history path at its final bytes goes back to its history hash; a path added after the freeze is dropped",
            ledger.original.filterKeys { it in p3i6cChanged || it in p3i6cAdded }.mapNotNull { (path, hash) -> hash?.let { path to it } }.toMap(),
            PostS6ApprovedDelta.project(to + p3i6cAdded, ledger))
    }

    @Test fun P3I6C_F02_pinFailsFirstForEveryChangedTail() {
        val text = rawP3i6c.toString(Charsets.UTF_8)
        val pin = pinP3i6c
        assertEquals(emptyList<String>(), errorsRaw(text, pin))
        val start = text.lastIndexOf("\"id\": \"P3i-6c\"")
        assertTrue(start >= 0)
        val prefix = text.take(start)
        val tail = text.drop(start)
        val fields = listOf("P3i-6c", PostS6ApprovedDelta.P3I6C_PARENT, PostS6ApprovedDelta.P3I6C_DECISION) +
            p3i6cChanged.keys + p3i6cChanged.values.flatMap { listOf(it.str("from"), it.str("to")) } + p3i6cAdded.keys + p3i6cAdded.values
        for (field in fields) {
            assertTrue(field, field in tail)
            assertEquals(field, "approval-pin", errorsRaw(prefix + tail.replace(field, someHash), pin).firstOrNull())
        }
        assertEquals(listOf("approval-pin"), errorsRaw(text + " ", pin))
    }

    @Test fun P3I6C_F03_withoutTheFilePinEachFieldStillBindsItsException() {
        val text = rawP3i6c.toString(Charsets.UTF_8)
        assertEquals(emptyList<String>(), errorsRaw(text))
        val start = text.lastIndexOf("\"id\": \"P3i-6c\"")
        assertTrue(start >= 0)
        val prefix = text.take(start)
        val tail = text.drop(start)
        fun edited(label: String, old: String, new: String): List<String> {
            assertEquals("P3I6C premise: $label occurs once in the unit", 2, tail.split(old).size)
            return errorsRaw(prefix + tail.replace(old, new))
        }
        for ((label, edit) in listOf(
            "unit" to ("\"id\": \"P3i-6c\"" to "\"id\": \"P3i-6c-probe\""),
            "parent" to (PostS6ApprovedDelta.P3I6C_PARENT to "0".repeat(39) + "1"),
            "approval" to (PostS6ApprovedDelta.P3I6C_DECISION to someHash)
        )) {
            val errors = edited(label, edit.first, edit.second)
            for (path in p3i6cExcepted) assertTrue("P3I6C: a different $label is not excepted for $path", "forbidden $path" in errors)
        }
        fun moved(path: String) = path.removeSuffix(".kt") + "Probe.kt"
        for (core in p3i6cCores) {
            for ((label, old) in listOf("from" to core.from, "to" to core.to)) {
                val errors = edited("${core.path} $label", old, someHash)
                assertTrue("P3I6C: a different $label is not excepted for ${core.path}, got $errors", "forbidden ${core.path}" in errors)
            }
            val errors = edited("${core.path} path", "\"${core.path}\"", "\"${moved(core.path)}\"")
            assertTrue("P3I6C: the exception does not follow ${core.path} to another path, got $errors",
                "krx-before-unreviewed ${moved(core.path)}" in errors)
        }
        for ((path, entry) in p3i6cReviewed) {
            val errors = edited("$path from", entry.str("from"), someHash)
            assertTrue("P3I6C: $path may not start from unreviewed bytes, got $errors", "krx-before-unreviewed $path" in errors)
        }
        val existing = base + "data/entitlements/DeletionRecord.kt"
        assertTrue("P3I6C premise: an existing path this unit leaves alone", existing in ledgerP3i6b.final && existing !in p3i6cChanged)
        for ((path, added) in p3i6cAddedExcepted) {
            val hash = added.first
            assertTrue("P3I6C: a different hash is not excepted for $path", "forbidden $path" in edited("$path hash", hash, someHash))
            assertTrue("P3I6C: the exception does not follow $path to another path",
                "forbidden ${moved(path)}" in edited("$path path", "\"$path\"", "\"${moved(path)}\""))
            assertTrue("P3I6C: $path may not replace an existing path",
                "added-existing $existing" in edited("$path as existing", "\"$path\"", "\"$existing\""))
            val exception = PostS6ApprovedDelta.ADDED_EXCEPTIONS.single { it.unitId == "P3i-6c" && it.path == path }
            assertTrue(path, exception.matches("P3i-6c", expectedP3i6c, path, hash, existed = false))
            assertFalse("P3I6C: a new path only: $path", exception.matches("P3i-6c", expectedP3i6c, path, hash, existed = true))
        }
    }

    @Test fun P3I6C_F04_contaminatedSourcesAreRejectedAndStayVisible() {
        val actual = sourcesP3i6c
        val ledger = ledgerP3i6c
        assertEquals(emptyList<String>(), PostS6ApprovedDelta.actualErrors(ledger, actual))
        val lineError = p3i6cCores.associate { it.path to "core-krx-lines" } +
            p3i6cAddedExcepted.mapValues { if (it.value.second != null) "added-krx-lines" else "krx-reference" } +
            (p3i6cReviewed.keys + p3i6cAddedPlain.keys).associateWith { "krx-reference" }
        assertEquals(p3i6cChanged.keys + p3i6cAdded.keys, lineError.keys)
        for ((path, error) in lineError) {
            val bytes = actual.getValue(path) + "\nprivate const val P3I6C_PROBE = \"krx\"\n".toByteArray()
            assertEquals(path, listOf("actual-hash $path", "$error $path"), PostS6ApprovedDelta.actualErrors(ledger, actual + (path to bytes)))
            val hash = PostS6ApprovedDelta.sha(bytes)
            assertEquals(path, mapOf(path to hash), PostS6ApprovedDelta.project(mapOf(path to hash), ledger))
        }
    }

    @Test fun P3I6C_F05_thePinnedLinesFollowTheExactLastLink() {
        val ledger = ledgerP3i6c
        val actual = sourcesP3i6c
        val krx = Regex("(?i)krx")
        fun namesKrx(path: String) = krx.containsMatchIn(PostS6ApprovedDelta.codeAndStrings(actual.getValue(path).toString(Charsets.UTF_8)))
        val pinnedAdditions = p3i6cAddedExcepted.filterValues { it.second != null }.keys
        for (path in p3i6cCores.map { it.path } + pinnedAdditions) {
            val comment = actual.getValue(path) + "\n// krx\n".toByteArray()
            assertEquals("P3I6C: a KRX word in a comment only: $path", listOf("actual-hash $path"),
                PostS6ApprovedDelta.actualErrors(ledger, actual + (path to comment)))
        }
        // Without this unit's exact from/to pair no rule vouches for a core path's KRX lines.
        for (core in p3i6cCores) {
            val otherFrom = PostS6ApprovedDelta.Ledger(ledger.original, ledger.final, ledger.lastFrom + (core.path to someHash), ledger.lastAddedKrx)
            assertEquals("P3I6C: the pin binds through the exact last link only: ${core.path}",
                if (namesKrx(core.path)) listOf("krx-reference ${core.path}") else emptyList(),
                PostS6ApprovedDelta.actualErrors(otherFrom, actual))
        }
        // Without its exception as the last link, a pinned addition falls back to the KRX-free rule.
        for (path in pinnedAdditions) {
            val unpinned = PostS6ApprovedDelta.Ledger(ledger.original, ledger.final, ledger.lastFrom, ledger.lastAddedKrx - path)
            assertEquals("P3I6C: the pin binds through the addition's exception only: $path", listOf("krx-reference $path"),
                PostS6ApprovedDelta.actualErrors(unpinned, actual))
            val later = PostS6ApprovedDelta.Ledger(ledger.original, ledger.final, ledger.lastFrom + (path to someHash), ledger.lastAddedKrx)
            assertEquals("P3I6C: a later link ends the addition's pin: $path", listOf("krx-reference $path"),
                PostS6ApprovedDelta.actualErrors(later, actual))
        }
        assertTrue("P3I6C premise: some core path names no KRX, so its pinned lines are the empty text",
            p3i6cCores.any { !namesKrx(it.path) && it.krx == PostS6ApprovedDelta.sha(ByteArray(0)) })
    }
    // The `/ordered` activation opens account deletion in the release builds (S6 scope decision R4c/S10/deletion_open/decision_ordered_s6_scope.r2.md).
    // 2 changes touch forbidden S6 surfaces: one exact core exception each, with its comment-free KRX lines pinned;
    // 0 of them change those lines. 9 changes lie outside the forbidden scope and start from
    // reviewed KRX-free bytes. 1 additions lie under a forbidden prefix, 0 outside it.
    private class OrderedCore(val path: String, val from: String, val to: String, val krx: String)
    private val orderedCores = listOf(
        P3i6cCore(base + "data/entitlements/AccountDeletionCoordinator.kt",
            "9f5c80a065e9946b747b30c8c78c8b491e860246231f644719ce1e448cec982d",
            "4ddb3535963cdd2fdc2b2b069aaa231388220facaff5baec763c11b00cfac63e",
            "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855"),
        P3i6cCore(base + "di/EntitlementsModule.kt",
            "b55a39608f33c923b1112653a22bc8908685df8a92b7bc466917a8bae2d25db9",
            "bef9b1b6773fb4d02849268906c417bd86c12d0140ce097f1254c115bc7709be",
            "5f4c513bf47f5f3d8275f977cacf867009fd00d2dddd8ccb64411734c13aaa62"))
    private val orderedReviewed get() = mapOf<String, JsonObject>(
        base + "data/remote/AuthenticatedApiService.kt" to changedEntry(
            "bd2d30eb91775148716e22eb7f280f4bfe8419e10058e1607eba0c1cd0e642c5",
            "500e8d93f1163c301878df1f7db17b1ce03b1ccabde8e2f6a73edb3770a0133e"),
        base + "data/remote/AuthenticatedHttpResponse.kt" to changedEntry(
            "dd4758ba986f9df35339ef3813d86ae4cfdbc672dd29928caf259209d132f0b7",
            "f1cb7ef7b16803a3495230ea2123dbfba3f35e2390016e7ea3984897df7db8b5"),
        base + "data/repository/DeletionAdmissionRevisions.kt" to changedEntry(
            "b1f04816a7476c073eefc692dd76d5fefe27165bdb46b7f291b49f4f27c91434",
            "ac5544b2588f6e5d40632344679e8afd2d9aa43098b4939d6cc5819052d41de5"),
        base + "ui/alert/BankHistoryEntry.kt" to changedEntry(
            "6d4034c847d240ea5bf4874f343925794737b77c1f523a2b16113ace76496377",
            "9a363edc8aa22765e676b5a8ba5535f8c48d26535e26fc2b54c0566bb0af8f6c"),
        base + "ui/alert/ComparisonAlertHistorySession.kt" to changedEntry(
            "847bd61ea117ebf825a4ab212140cf0548494a13c92e3566143e42f6e3cf911b",
            "123526bee7a4cfa8c993bb5bf6e2b1a7f2b20728f456d94b757b71752981f186"),
        base + "ui/alert/SourceHistoryEntry.kt" to changedEntry(
            "cd7ed1124eee385dd923381c3b239e33876fe0061ffb96be408af60415ae0e89",
            "f1622a226e9d88bae255ad6ea1f168b0199cd37e34a5d4a4b7089fc26bf0f32b"),
        base + "ui/premium/view/PremiumTopicRoute.kt" to changedEntry(
            "264fde2d4f414b1bb074a6cda87df2705e572dd578e29c8034448d2f192250ce",
            "5b40e6094ce9f7f2980cefd11eee9f544380fb0fa3db3fc38d0d7be69437a7d0"),
        base + "ui/settings/SettingsScreen.kt" to changedEntry(
            "9c19961a2bf7ccbd1408eb9e1a7fb5d1742560735ad5b7a5cdc94fe28cc4764c",
            "3c6bf44b0fb1b4b57449389a21e282229d4a92f5dcb978f71eaa9c6edbc67627"),
        base + "ui/settings/SettingsViewModel.kt" to changedEntry(
            "57fce7ebb45f9c256bb57d85317ce0324217747ad25ccedb4cbd1130c311ce84",
            "c2d29cba5297d37ea33625e2ab6d7a684021c28f86656fa552e13866a7dba030"))
    /** Added under a forbidden prefix: the file's hash and its pinned KRX lines, null when it names no KRX outside comments. */
    private val orderedAddedExcepted = mapOf<String, Pair<String, String?>>(
        base + "di/AccountDeletionModule.kt" to ("c91a5c16a161abb0c646f2300cc5d7a47288124fded63e23047979ced1dcbb32" to null))
    private val orderedAddedPlain = mapOf<String, String>(
)
    /** The core paths whose comment-free KRX lines differ from their parent's. */
    private val orderedKrxLinesChanged = setOf<String>(
)
    private val orderedChanged get() = orderedCores.associate { it.path to changedEntry(it.from, it.to) } + orderedReviewed
    private val orderedAdded get() = orderedAddedExcepted.mapValues { it.value.first } + orderedAddedPlain
    private val orderedExcepted get() = orderedCores.map { it.path } + orderedAddedExcepted.keys
    private val expectedOrdered get() = JsonObject(mapOf(
        "id" to JsonPrimitive("Ordered-Activation"),
        "source_parent" to JsonPrimitive(PostS6ApprovedDelta.ORDERED_PARENT),
        "approval_record_sha256" to JsonPrimitive(PostS6ApprovedDelta.ORDERED_DECISION),
        "changed" to JsonObject(orderedChanged),
        "added" to JsonObject(orderedAdded.mapValues { JsonPrimitive(it.value) })))

    private val pinP3i6c = "eac0425001d32ea630a8d535ed0a4d2fb14a6a84cdab70ae2d3ca9e7e6c9126c"
    private val rawP3i6c by lazy {
        (rawOrdered.toString(Charsets.UTF_8).substringBeforeLast(",\n    {\n      \"id\": \"Ordered-Activation\"") + "\n  ]\n}\n")
            .toByteArray().also { assertEquals(pinP3i6c, PostS6ApprovedDelta.sha(it)) }
    }
    private val jsonP3i6c by lazy { Json.parseToJsonElement(rawP3i6c.toString(Charsets.UTF_8)).jsonObject }
    private val ledgerP3i6c by lazy {
        val (found, ledger) = PostS6ApprovedDelta.parse(rawP3i6c, inventory, s64b, pinP3i6c)
        assertEquals(emptyList<String>(), found)
        checkNotNull(ledger)
    }

    /**
     * `krx/post_s6/ordered_parent_lines.json`: for each path this unit changed, the line ranges that differ from its parent and the
     * lines they held there, last range first (zero-based, half-open ranges of the current UTF-8 source lines). The restored bytes
     * are checked against the unit's `from`, so the resource vouches for nothing by itself.
     */
    private val orderedParentLines by lazy {
        val stream = checkNotNull(javaClass.getResourceAsStream("/krx/post_s6/ordered_parent_lines.json")) { "premise: the parent lines exist" }
        val json = stream.use { Json.parseToJsonElement(it.readBytes().toString(Charsets.UTF_8)).jsonObject }
        assertEquals(setOf("schema", "parent", "files"), json.keys)
        assertEquals(JsonPrimitive(1), json["schema"])
        assertEquals(PostS6ApprovedDelta.ORDERED_PARENT, json.str("parent"))
        json.getValue("files").jsonObject.mapValues { (_, edits) ->
            edits.jsonArray.map { edit ->
                val (start, end, lines) = edit.jsonArray
                Triple(start.jsonPrimitive.content.toInt(), end.jsonPrimitive.content.toInt(), lines.jsonArray.map { it.jsonPrimitive.content })
            }
        }
    }

    /** Reconstruct P3i-6c from the checkout: drop this unit's additions and restore each changed file's lines at 6d483c69. */
    private val sourcesP3i6c by lazy {
        val files = sourcesOrdered.toMutableMap()
        for ((path, hash) in orderedAdded) assertEquals(path, hash, PostS6ApprovedDelta.sha(checkNotNull(files.remove(path)) { "missing $path" }))
        assertEquals("ORDERED premise: parent lines for exactly the changed paths", orderedChanged.keys, orderedParentLines.keys)
        for ((path, entry) in orderedChanged) {
            val bytes = files.getValue(path)
            assertEquals(path, entry.str("to"), PostS6ApprovedDelta.sha(bytes))
            files[path] = bytes.restoreLines {
                for ((start, end, original) in orderedParentLines.getValue(path)) replaceLines(start, end, *original.toTypedArray())
            }.also { assertEquals(path, entry.str("from"), PostS6ApprovedDelta.sha(it)) }
        }
        assertEquals(emptyList<String>(), PostS6ApprovedDelta.actualErrors(ledgerP3i6c, files))
        files
    }

    @Test fun ORDERED_F01_exactManifestLedgerAndSources() {
        val raw = rawOrdered
        val latest = jsonOrdered
        assertEquals(jsonP3i6c.with("units", JsonArray(jsonP3i6c.getValue("units").jsonArray + expectedOrdered)), latest)
        assertEquals(pinOrdered, PostS6ApprovedDelta.sha(raw))

        val before = ledgerP3i6c
        val ledger = ledgerOrdered
        val from = orderedChanged.mapValues { it.value.str("from") }
        val to = orderedChanged.mapValues { it.value.str("to") }
        val pinnedAdditions = orderedAddedExcepted.filterValues { it.second != null }
        assertEquals("ORDERED premise: 11 changed and 1 added paths, none in both", 11 + 1, (orderedChanged.keys + orderedAdded.keys).size)
        assertEquals("ORDERED premise: one row per core path", 2, orderedCores.map { it.path }.toSet().size)
        assertEquals("ORDERED premise: the other tables", listOf(9, 1, 0, 0, 0),
            listOf(orderedReviewed.size, orderedAddedExcepted.size, pinnedAdditions.size, orderedAddedPlain.size, orderedKrxLinesChanged.size))
        for (path in orderedAdded.keys) assertFalse("ORDERED premise: a new path $path", path in before.final)
        val firstLinks = from.filterKeys { it !in before.original }
        assertEquals("ORDERED premise: the paths this unit changes for the first time since the freeze", 1, firstLinks.size)
        for ((path, hash) in from - firstLinks.keys) assertEquals("ORDERED premise: $path continues from its last link", hash, before.final[path])
        assertEquals(before.original + firstLinks + orderedAdded.keys.associateWith { null }, ledger.original)
        assertEquals(before.final + to + orderedAdded, ledger.final)
        assertEquals(before.lastFrom + from + orderedAdded.keys.associateWith { null }, ledger.lastFrom)
        assertEquals(before.changed + firstLinks.keys, ledger.changed)
        assertEquals(before.added + orderedAdded.keys, ledger.added)
        assertEquals("ORDERED: a changed path leaves its addition's pin; this unit's pinned additions join",
            (before.lastAddedKrx - from.keys).mapValues { it.value.krxLinesSha256 } + pinnedAdditions.mapValues { it.value.second },
            ledger.lastAddedKrx.mapValues { it.value.krxLinesSha256 })
        assertEquals("ORDERED: the pinned additions are P3i-1's, P3i-3's and P3i-6b's; P3i-6c and this unit pin none", mapOf("P3i-1" to 1, "P3i-3" to 1, "P3i-6b" to 5),
            PostS6ApprovedDelta.ADDED_EXCEPTIONS.filter { it.krxLinesSha256 != null && it.unitId != "S10-37" && it.unitId != "S10-39" }.groupingBy { it.unitId }.eachCount())

        fun forbidden(path: String) = path in PostS6ApprovedDelta.FORBIDDEN_PATHS || PostS6ApprovedDelta.FORBIDDEN_PREFIXES.any { path.startsWith(it) }
        for (path in orderedExcepted) assertTrue("ORDERED premise: a forbidden S6 surface: $path", forbidden(path))
        for (path in orderedAddedExcepted.keys) assertFalse("ORDERED premise: under a prefix, not a listed path: $path", path in PostS6ApprovedDelta.FORBIDDEN_PATHS)
        for (path in orderedReviewed.keys + orderedAddedPlain.keys) assertFalse("ORDERED premise: outside the forbidden scope: $path", forbidden(path))
        for ((path, entry) in orderedReviewed) {
            assertTrue("$path: the bytes before Ordered-Activation are reviewed KRX-free", entry.str("from") in PostS6ApprovedDelta.NO_KRX_REVIEWED)
        }
        for (core in orderedCores) {
            assertFalse("${core.path}: an excepted path's parent is not on the KRX-free list", core.from in PostS6ApprovedDelta.NO_KRX_REVIEWED)
        }
        val cores = PostS6ApprovedDelta.CORE_EXCEPTIONS.filter { it.unitId == "Ordered-Activation" }
        assertEquals("ORDERED: one core exception per forbidden change", orderedCores.size, cores.size)
        assertEquals(
            orderedCores.associate { it.path to listOf(PostS6ApprovedDelta.ORDERED_PARENT, PostS6ApprovedDelta.ORDERED_DECISION, it.from, it.to, it.krx) },
            cores.associate { it.path to listOf(it.sourceParent, it.approvalRecordSha256, it.from, it.to, it.krxLinesSha256) })
        val additions = PostS6ApprovedDelta.ADDED_EXCEPTIONS.filter { it.unitId == "Ordered-Activation" }
        assertEquals("ORDERED: one path exception per forbidden addition", orderedAddedExcepted.size, additions.size)
        assertEquals(
            orderedAddedExcepted.mapValues { listOf(PostS6ApprovedDelta.ORDERED_PARENT, PostS6ApprovedDelta.ORDERED_DECISION, it.value.first, it.value.second) },
            additions.associate { it.path to listOf(it.sourceParent, it.approvalRecordSha256, it.to, it.krxLinesSha256) })

        val actual = sourcesOrdered
        assertEquals(emptyList<String>(), PostS6ApprovedDelta.actualErrors(ledger, actual))
        val parents = sourcesP3i6c
        assertEquals(actual.keys - orderedAdded.keys, parents.keys)
        val krx = Regex("(?i)krx")
        fun text(files: Map<String, ByteArray>, path: String) = files.getValue(path).toString(Charsets.UTF_8)
        fun namesKrx(source: String) = krx.containsMatchIn(PostS6ApprovedDelta.codeAndStrings(source))
        for (core in orderedCores) {
            assertEquals(core.path, core.to, PostS6ApprovedDelta.sha(actual.getValue(core.path)))
            assertEquals(core.path, core.from, PostS6ApprovedDelta.sha(parents.getValue(core.path)))
            assertEquals(core.path, core.krx, PostS6ApprovedDelta.krxLinesSha256(text(actual, core.path)))
            assertEquals("ORDERED: ${core.path} changes its KRX lines exactly when the decision lists it", core.path in orderedKrxLinesChanged,
                PostS6ApprovedDelta.krxLinesSha256(text(parents, core.path)) != core.krx)
        }
        assertTrue("ORDERED premise: the listed paths are core paths", orderedCores.map { it.path }.containsAll(orderedKrxLinesChanged))
        for (path in orderedReviewed.keys) {
            assertFalse("ORDERED: $path named no KRX outside comments", namesKrx(text(parents, path)))
            assertFalse("ORDERED: $path names no KRX outside comments", namesKrx(text(actual, path)))
        }
        for ((path, added) in orderedAddedExcepted) {
            val (hash, pin) = added
            assertEquals(path, hash, PostS6ApprovedDelta.sha(actual.getValue(path)))
            if (pin == null) assertFalse("ORDERED: $path names no KRX outside comments", namesKrx(text(actual, path)))
            else {
                assertTrue("ORDERED premise: $path names KRX outside comments", namesKrx(text(actual, path)))
                assertEquals(path, pin, PostS6ApprovedDelta.krxLinesSha256(text(actual, path)))
            }
        }
        for ((path, hash) in orderedAddedPlain) {
            assertEquals(path, hash, PostS6ApprovedDelta.sha(actual.getValue(path)))
            assertFalse("ORDERED: $path names no KRX outside comments", namesKrx(text(actual, path)))
        }
        assertEquals("ORDERED: a history path at its final bytes goes back to its history hash; a path added after the freeze is dropped",
            ledger.original.filterKeys { it in orderedChanged || it in orderedAdded }.mapNotNull { (path, hash) -> hash?.let { path to it } }.toMap(),
            PostS6ApprovedDelta.project(to + orderedAdded, ledger))
    }

    @Test fun ORDERED_F02_pinFailsFirstForEveryChangedTail() {
        val text = rawOrdered.toString(Charsets.UTF_8)
        val pin = pinOrdered
        assertEquals(emptyList<String>(), errorsRaw(text, pin))
        val start = text.lastIndexOf("\"id\": \"Ordered-Activation\"")
        assertTrue(start >= 0)
        val prefix = text.take(start)
        val tail = text.drop(start)
        val fields = listOf("Ordered-Activation", PostS6ApprovedDelta.ORDERED_PARENT, PostS6ApprovedDelta.ORDERED_DECISION) +
            orderedChanged.keys + orderedChanged.values.flatMap { listOf(it.str("from"), it.str("to")) } + orderedAdded.keys + orderedAdded.values
        for (field in fields) {
            assertTrue(field, field in tail)
            assertEquals(field, "approval-pin", errorsRaw(prefix + tail.replace(field, someHash), pin).firstOrNull())
        }
        assertEquals(listOf("approval-pin"), errorsRaw(text + " ", pin))
    }

    @Test fun ORDERED_F03_withoutTheFilePinEachFieldStillBindsItsException() {
        val text = rawOrdered.toString(Charsets.UTF_8)
        assertEquals(emptyList<String>(), errorsRaw(text))
        val start = text.lastIndexOf("\"id\": \"Ordered-Activation\"")
        assertTrue(start >= 0)
        val prefix = text.take(start)
        val tail = text.drop(start)
        fun edited(label: String, old: String, new: String): List<String> {
            assertEquals("ORDERED premise: $label occurs once in the unit", 2, tail.split(old).size)
            return errorsRaw(prefix + tail.replace(old, new))
        }
        for ((label, edit) in listOf(
            "unit" to ("\"id\": \"Ordered-Activation\"" to "\"id\": \"Ordered-Activation-probe\""),
            "parent" to (PostS6ApprovedDelta.ORDERED_PARENT to "0".repeat(39) + "1"),
            "approval" to (PostS6ApprovedDelta.ORDERED_DECISION to someHash)
        )) {
            val errors = edited(label, edit.first, edit.second)
            for (path in orderedExcepted) assertTrue("ORDERED: a different $label is not excepted for $path", "forbidden $path" in errors)
        }
        fun moved(path: String) = path.removeSuffix(".kt") + "Probe.kt"
        for (core in orderedCores) {
            for ((label, old) in listOf("from" to core.from, "to" to core.to)) {
                val errors = edited("${core.path} $label", old, someHash)
                assertTrue("ORDERED: a different $label is not excepted for ${core.path}, got $errors", "forbidden ${core.path}" in errors)
            }
            val errors = edited("${core.path} path", "\"${core.path}\"", "\"${moved(core.path)}\"")
            assertTrue("ORDERED: the exception does not follow ${core.path} to another path, got $errors",
                "krx-before-unreviewed ${moved(core.path)}" in errors)
        }
        for ((path, entry) in orderedReviewed) {
            val errors = edited("$path from", entry.str("from"), someHash)
            assertTrue("ORDERED: $path may not start from unreviewed bytes, got $errors", "krx-before-unreviewed $path" in errors)
        }
        val existing = base + "data/entitlements/DeletionRecord.kt"
        assertTrue("ORDERED premise: an existing path this unit leaves alone", existing in ledgerP3i6c.final && existing !in orderedChanged)
        for ((path, added) in orderedAddedExcepted) {
            val hash = added.first
            assertTrue("ORDERED: a different hash is not excepted for $path", "forbidden $path" in edited("$path hash", hash, someHash))
            assertTrue("ORDERED: the exception does not follow $path to another path",
                "forbidden ${moved(path)}" in edited("$path path", "\"$path\"", "\"${moved(path)}\""))
            assertTrue("ORDERED: $path may not replace an existing path",
                "added-existing $existing" in edited("$path as existing", "\"$path\"", "\"$existing\""))
            val exception = PostS6ApprovedDelta.ADDED_EXCEPTIONS.single { it.unitId == "Ordered-Activation" && it.path == path }
            assertTrue(path, exception.matches("Ordered-Activation", expectedOrdered, path, hash, existed = false))
            assertFalse("ORDERED: a new path only: $path", exception.matches("Ordered-Activation", expectedOrdered, path, hash, existed = true))
        }
    }

    @Test fun ORDERED_F04_contaminatedSourcesAreRejectedAndStayVisible() {
        val actual = sourcesOrdered
        val ledger = ledgerOrdered
        assertEquals(emptyList<String>(), PostS6ApprovedDelta.actualErrors(ledger, actual))
        val lineError = orderedCores.associate { it.path to "core-krx-lines" } +
            orderedAddedExcepted.mapValues { if (it.value.second != null) "added-krx-lines" else "krx-reference" } +
            (orderedReviewed.keys + orderedAddedPlain.keys).associateWith { "krx-reference" }
        assertEquals(orderedChanged.keys + orderedAdded.keys, lineError.keys)
        for ((path, error) in lineError) {
            val bytes = actual.getValue(path) + "\nprivate const val ORDERED_PROBE = \"krx\"\n".toByteArray()
            assertEquals(path, listOf("actual-hash $path", "$error $path"), PostS6ApprovedDelta.actualErrors(ledger, actual + (path to bytes)))
            val hash = PostS6ApprovedDelta.sha(bytes)
            assertEquals(path, mapOf(path to hash), PostS6ApprovedDelta.project(mapOf(path to hash), ledger))
        }
    }

    @Test fun ORDERED_F05_thePinnedLinesFollowTheExactLastLink() {
        val ledger = ledgerOrdered
        val actual = sourcesOrdered
        val krx = Regex("(?i)krx")
        fun namesKrx(path: String) = krx.containsMatchIn(PostS6ApprovedDelta.codeAndStrings(actual.getValue(path).toString(Charsets.UTF_8)))
        val pinnedAdditions = orderedAddedExcepted.filterValues { it.second != null }.keys
        for (path in orderedCores.map { it.path } + pinnedAdditions) {
            val comment = actual.getValue(path) + "\n// krx\n".toByteArray()
            assertEquals("ORDERED: a KRX word in a comment only: $path", listOf("actual-hash $path"),
                PostS6ApprovedDelta.actualErrors(ledger, actual + (path to comment)))
        }
        // Without this unit's exact from/to pair no rule vouches for a core path's KRX lines.
        for (core in orderedCores) {
            val otherFrom = PostS6ApprovedDelta.Ledger(ledger.original, ledger.final, ledger.lastFrom + (core.path to someHash), ledger.lastAddedKrx)
            assertEquals("ORDERED: the pin binds through the exact last link only: ${core.path}",
                if (namesKrx(core.path)) listOf("krx-reference ${core.path}") else emptyList(),
                PostS6ApprovedDelta.actualErrors(otherFrom, actual))
        }
        // Without its exception as the last link, a pinned addition falls back to the KRX-free rule.
        for (path in pinnedAdditions) {
            val unpinned = PostS6ApprovedDelta.Ledger(ledger.original, ledger.final, ledger.lastFrom, ledger.lastAddedKrx - path)
            assertEquals("ORDERED: the pin binds through the addition's exception only: $path", listOf("krx-reference $path"),
                PostS6ApprovedDelta.actualErrors(unpinned, actual))
            val later = PostS6ApprovedDelta.Ledger(ledger.original, ledger.final, ledger.lastFrom + (path to someHash), ledger.lastAddedKrx)
            assertEquals("ORDERED: a later link ends the addition's pin: $path", listOf("krx-reference $path"),
                PostS6ApprovedDelta.actualErrors(later, actual))
        }
        assertTrue("ORDERED premise: some core path names no KRX, so its pinned lines are the empty text",
            orderedCores.any { !namesKrx(it.path) && it.krx == PostS6ApprovedDelta.sha(ByteArray(0)) })
    }
    // S10-9 P-12 adds the upgrade journey's death points (S6 scope decision R4c/S10/s10_9/decision_p12_s6_scope.r1.md).
    // 2 changes touch forbidden S6 surfaces: one exact core exception each, with its comment-free KRX lines pinned;
    // 0 of them change those lines. 0 changes lie outside the forbidden scope and start from
    // reviewed KRX-free bytes. No path is added.
    private class P12Core(val path: String, val from: String, val to: String, val krx: String)
    private val p12Cores = listOf(
        P12Core(base + "data/entitlements/control/ControlRestartRunner.kt",
            "ed9ae7fd5acaf4ce050e0d61b34cc565cf7c9a3736266d516a0dc559e3218653",
            "042a0e71ea9635b0681635840cc7961a6fdfbdc148bcbe91ada6e482e8a91cff",
            "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855"),
        P12Core(base + "data/entitlements/purge/PurgeSettlementRunner.kt",
            "2d1766c0aa272d7dfee4ca5dd7c75ecc5ff550318c6c257d653e2db308fc3ce0",
            "9734de8ce6be2105516bbc51e7d674757dfdfe075ca8bffe920b6c1dc3282ca0",
            "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855"))
    private val p12Reviewed get() = mapOf<String, JsonObject>(
)
    /** Added under a forbidden prefix: the file's hash and its pinned KRX lines, null when it names no KRX outside comments. */
    private val p12AddedExcepted = mapOf<String, Pair<String, String?>>(
)
    private val p12AddedPlain = mapOf<String, String>(
)
    /** The core paths whose comment-free KRX lines differ from their parent's. */
    private val p12KrxLinesChanged = setOf<String>(
)
    private val p12Changed get() = p12Cores.associate { it.path to changedEntry(it.from, it.to) } + p12Reviewed
    private val p12Added get() = p12AddedExcepted.mapValues { it.value.first } + p12AddedPlain
    private val p12Excepted get() = p12Cores.map { it.path } + p12AddedExcepted.keys
    private val expectedP12 get() = JsonObject(mapOf(
        "id" to JsonPrimitive("S10-9-P12"),
        "source_parent" to JsonPrimitive(PostS6ApprovedDelta.P12_PARENT),
        "approval_record_sha256" to JsonPrimitive(PostS6ApprovedDelta.P12_DECISION),
        "changed" to JsonObject(p12Changed),
        "added" to JsonObject(p12Added.mapValues { JsonPrimitive(it.value) })))

    private val pinOrdered = "f46f782484674f29cc7f49e078c23db54abdd591328fe424fde13c6cd33b1eec"
    private val rawOrdered by lazy {
        (rawP12.toString(Charsets.UTF_8).substringBeforeLast(",\n    {\n      \"id\": \"S10-9-P12\"") + "\n  ]\n}\n")
            .toByteArray().also { assertEquals(pinOrdered, PostS6ApprovedDelta.sha(it)) }
    }
    private val jsonOrdered by lazy { Json.parseToJsonElement(rawOrdered.toString(Charsets.UTF_8)).jsonObject }
    private val ledgerOrdered by lazy {
        val (found, ledger) = PostS6ApprovedDelta.parse(rawOrdered, inventory, s64b, pinOrdered)
        assertEquals(emptyList<String>(), found)
        checkNotNull(ledger)
    }

    /**
     * `krx/post_s6/p12_parent_lines.json`: for each path this unit changed, the line ranges that differ from its parent and the
     * lines they held there, last range first (zero-based, half-open ranges of the current UTF-8 source lines). The restored bytes
     * are checked against the unit's `from`, so the resource vouches for nothing by itself.
     */
    private val p12ParentLines by lazy {
        val stream = checkNotNull(javaClass.getResourceAsStream("/krx/post_s6/p12_parent_lines.json")) { "premise: the parent lines exist" }
        val json = stream.use { Json.parseToJsonElement(it.readBytes().toString(Charsets.UTF_8)).jsonObject }
        assertEquals(setOf("schema", "parent", "files"), json.keys)
        assertEquals(JsonPrimitive(1), json["schema"])
        assertEquals(PostS6ApprovedDelta.P12_PARENT, json.str("parent"))
        json.getValue("files").jsonObject.mapValues { (_, edits) ->
            edits.jsonArray.map { edit ->
                val (start, end, lines) = edit.jsonArray
                Triple(start.jsonPrimitive.content.toInt(), end.jsonPrimitive.content.toInt(), lines.jsonArray.map { it.jsonPrimitive.content })
            }
        }
    }

    /** Reconstruct Ordered-Activation from the checkout: drop this unit's additions and restore each changed file's lines at 2bc34a0e. */
    private val sourcesOrdered by lazy {
        val files = sourcesP12.toMutableMap()
        for ((path, hash) in p12Added) assertEquals(path, hash, PostS6ApprovedDelta.sha(checkNotNull(files.remove(path)) { "missing $path" }))
        assertEquals("P12 premise: parent lines for exactly the changed paths", p12Changed.keys, p12ParentLines.keys)
        for ((path, entry) in p12Changed) {
            val bytes = files.getValue(path)
            assertEquals(path, entry.str("to"), PostS6ApprovedDelta.sha(bytes))
            files[path] = bytes.restoreLines {
                for ((start, end, original) in p12ParentLines.getValue(path)) replaceLines(start, end, *original.toTypedArray())
            }.also { assertEquals(path, entry.str("from"), PostS6ApprovedDelta.sha(it)) }
        }
        assertEquals(emptyList<String>(), PostS6ApprovedDelta.actualErrors(ledgerOrdered, files))
        files
    }

    @Test fun P12_F01_exactManifestLedgerAndSources() {
        val raw = rawP12
        val latest = jsonP12
        assertEquals(jsonOrdered.with("units", JsonArray(jsonOrdered.getValue("units").jsonArray + expectedP12)), latest)
        assertEquals(pinP12, PostS6ApprovedDelta.sha(raw))

        val before = ledgerOrdered
        val ledger = ledgerP12
        val from = p12Changed.mapValues { it.value.str("from") }
        val to = p12Changed.mapValues { it.value.str("to") }
        val pinnedAdditions = p12AddedExcepted.filterValues { it.second != null }
        assertEquals("P12 premise: 2 changed and 0 added paths, none in both", 2 + 0, (p12Changed.keys + p12Added.keys).size)
        assertEquals("P12 premise: one row per core path", 2, p12Cores.map { it.path }.toSet().size)
        assertEquals("P12 premise: the other tables", listOf(0, 0, 0, 0, 0),
            listOf(p12Reviewed.size, p12AddedExcepted.size, pinnedAdditions.size, p12AddedPlain.size, p12KrxLinesChanged.size))
        for (path in p12Added.keys) assertFalse("P12 premise: a new path $path", path in before.final)
        val firstLinks = from.filterKeys { it !in before.original }
        assertEquals("P12 premise: the paths this unit changes for the first time since the freeze", 0, firstLinks.size)
        for ((path, hash) in from - firstLinks.keys) assertEquals("P12 premise: $path continues from its last link", hash, before.final[path])
        assertEquals(before.original + firstLinks + p12Added.keys.associateWith { null }, ledger.original)
        assertEquals(before.final + to + p12Added, ledger.final)
        assertEquals(before.lastFrom + from + p12Added.keys.associateWith { null }, ledger.lastFrom)
        assertEquals(before.changed + firstLinks.keys, ledger.changed)
        assertEquals(before.added + p12Added.keys, ledger.added)
        assertEquals("P12: a changed path leaves its addition's pin; this unit's pinned additions join",
            (before.lastAddedKrx - from.keys).mapValues { it.value.krxLinesSha256 } + pinnedAdditions.mapValues { it.value.second },
            ledger.lastAddedKrx.mapValues { it.value.krxLinesSha256 })
        assertEquals("P12: the pinned additions are P3i-1's, P3i-3's and P3i-6b's; P3i-6c, Ordered-Activation and this unit pin none", mapOf("P3i-1" to 1, "P3i-3" to 1, "P3i-6b" to 5),
            PostS6ApprovedDelta.ADDED_EXCEPTIONS.filter { it.krxLinesSha256 != null && it.unitId != "S10-37" && it.unitId != "S10-39" }.groupingBy { it.unitId }.eachCount())

        fun forbidden(path: String) = path in PostS6ApprovedDelta.FORBIDDEN_PATHS || PostS6ApprovedDelta.FORBIDDEN_PREFIXES.any { path.startsWith(it) }
        for (path in p12Excepted) assertTrue("P12 premise: a forbidden S6 surface: $path", forbidden(path))
        for (path in p12AddedExcepted.keys) assertFalse("P12 premise: under a prefix, not a listed path: $path", path in PostS6ApprovedDelta.FORBIDDEN_PATHS)
        for (path in p12Reviewed.keys + p12AddedPlain.keys) assertFalse("P12 premise: outside the forbidden scope: $path", forbidden(path))
        for ((path, entry) in p12Reviewed) {
            assertTrue("$path: the bytes before S10-9-P12 are reviewed KRX-free", entry.str("from") in PostS6ApprovedDelta.NO_KRX_REVIEWED)
        }
        for (core in p12Cores) {
            assertFalse("${core.path}: an excepted path's parent is not on the KRX-free list", core.from in PostS6ApprovedDelta.NO_KRX_REVIEWED)
        }
        val cores = PostS6ApprovedDelta.CORE_EXCEPTIONS.filter { it.unitId == "S10-9-P12" }
        assertEquals("P12: one core exception per forbidden change", p12Cores.size, cores.size)
        assertEquals(
            p12Cores.associate { it.path to listOf(PostS6ApprovedDelta.P12_PARENT, PostS6ApprovedDelta.P12_DECISION, it.from, it.to, it.krx) },
            cores.associate { it.path to listOf(it.sourceParent, it.approvalRecordSha256, it.from, it.to, it.krxLinesSha256) })
        val additions = PostS6ApprovedDelta.ADDED_EXCEPTIONS.filter { it.unitId == "S10-9-P12" }
        assertEquals("P12: one path exception per forbidden addition", p12AddedExcepted.size, additions.size)
        assertEquals(
            p12AddedExcepted.mapValues { listOf(PostS6ApprovedDelta.P12_PARENT, PostS6ApprovedDelta.P12_DECISION, it.value.first, it.value.second) },
            additions.associate { it.path to listOf(it.sourceParent, it.approvalRecordSha256, it.to, it.krxLinesSha256) })

        val actual = sourcesP12
        assertEquals(emptyList<String>(), PostS6ApprovedDelta.actualErrors(ledger, actual))
        val parents = sourcesOrdered
        assertEquals(actual.keys - p12Added.keys, parents.keys)
        val krx = Regex("(?i)krx")
        fun text(files: Map<String, ByteArray>, path: String) = files.getValue(path).toString(Charsets.UTF_8)
        fun namesKrx(source: String) = krx.containsMatchIn(PostS6ApprovedDelta.codeAndStrings(source))
        for (core in p12Cores) {
            assertEquals(core.path, core.to, PostS6ApprovedDelta.sha(actual.getValue(core.path)))
            assertEquals(core.path, core.from, PostS6ApprovedDelta.sha(parents.getValue(core.path)))
            assertEquals(core.path, core.krx, PostS6ApprovedDelta.krxLinesSha256(text(actual, core.path)))
            assertEquals("P12: ${core.path} changes its KRX lines exactly when the decision lists it", core.path in p12KrxLinesChanged,
                PostS6ApprovedDelta.krxLinesSha256(text(parents, core.path)) != core.krx)
        }
        assertTrue("P12 premise: the listed paths are core paths", p12Cores.map { it.path }.containsAll(p12KrxLinesChanged))
        for (path in p12Reviewed.keys) {
            assertFalse("P12: $path named no KRX outside comments", namesKrx(text(parents, path)))
            assertFalse("P12: $path names no KRX outside comments", namesKrx(text(actual, path)))
        }
        for ((path, added) in p12AddedExcepted) {
            val (hash, pin) = added
            assertEquals(path, hash, PostS6ApprovedDelta.sha(actual.getValue(path)))
            if (pin == null) assertFalse("P12: $path names no KRX outside comments", namesKrx(text(actual, path)))
            else {
                assertTrue("P12 premise: $path names KRX outside comments", namesKrx(text(actual, path)))
                assertEquals(path, pin, PostS6ApprovedDelta.krxLinesSha256(text(actual, path)))
            }
        }
        for ((path, hash) in p12AddedPlain) {
            assertEquals(path, hash, PostS6ApprovedDelta.sha(actual.getValue(path)))
            assertFalse("P12: $path names no KRX outside comments", namesKrx(text(actual, path)))
        }
        assertEquals("P12: a history path at its final bytes goes back to its history hash; a path added after the freeze is dropped",
            ledger.original.filterKeys { it in p12Changed || it in p12Added }.mapNotNull { (path, hash) -> hash?.let { path to it } }.toMap(),
            PostS6ApprovedDelta.project(to + p12Added, ledger))
    }

    @Test fun P12_F02_pinFailsFirstForEveryChangedTail() {
        val text = rawP12.toString(Charsets.UTF_8)
        val pin = pinP12
        assertEquals(emptyList<String>(), errorsRaw(text, pin))
        val start = text.lastIndexOf("\"id\": \"S10-9-P12\"")
        assertTrue(start >= 0)
        val prefix = text.take(start)
        val tail = text.drop(start)
        val fields = listOf("S10-9-P12", PostS6ApprovedDelta.P12_PARENT, PostS6ApprovedDelta.P12_DECISION) +
            p12Changed.keys + p12Changed.values.flatMap { listOf(it.str("from"), it.str("to")) } + p12Added.keys + p12Added.values
        for (field in fields) {
            assertTrue(field, field in tail)
            assertEquals(field, "approval-pin", errorsRaw(prefix + tail.replace(field, someHash), pin).firstOrNull())
        }
        assertEquals(listOf("approval-pin"), errorsRaw(text + " ", pin))
    }

    @Test fun P12_F03_withoutTheFilePinEachFieldStillBindsItsException() {
        val text = rawP12.toString(Charsets.UTF_8)
        assertEquals(emptyList<String>(), errorsRaw(text))
        val start = text.lastIndexOf("\"id\": \"S10-9-P12\"")
        assertTrue(start >= 0)
        val prefix = text.take(start)
        val tail = text.drop(start)
        fun edited(label: String, old: String, new: String): List<String> {
            assertEquals("P12 premise: $label occurs once in the unit", 2, tail.split(old).size)
            return errorsRaw(prefix + tail.replace(old, new))
        }
        for ((label, edit) in listOf(
            "unit" to ("\"id\": \"S10-9-P12\"" to "\"id\": \"S10-9-P12-probe\""),
            "parent" to (PostS6ApprovedDelta.P12_PARENT to "0".repeat(39) + "1"),
            "approval" to (PostS6ApprovedDelta.P12_DECISION to someHash)
        )) {
            val errors = edited(label, edit.first, edit.second)
            for (path in p12Excepted) assertTrue("P12: a different $label is not excepted for $path", "forbidden $path" in errors)
        }
        fun moved(path: String) = path.removeSuffix(".kt") + "Probe.kt"
        for (core in p12Cores) {
            for ((label, old) in listOf("from" to core.from, "to" to core.to)) {
                val errors = edited("${core.path} $label", old, someHash)
                assertTrue("P12: a different $label is not excepted for ${core.path}, got $errors", "forbidden ${core.path}" in errors)
            }
            val errors = edited("${core.path} path", "\"${core.path}\"", "\"${moved(core.path)}\"")
            assertTrue("P12: the exception does not follow ${core.path} to another path, got $errors",
                "krx-before-unreviewed ${moved(core.path)}" in errors)
        }
        for ((path, entry) in p12Reviewed) {
            val errors = edited("$path from", entry.str("from"), someHash)
            assertTrue("P12: $path may not start from unreviewed bytes, got $errors", "krx-before-unreviewed $path" in errors)
        }
        val existing = base + "data/entitlements/DeletionRecord.kt"
        assertTrue("P12 premise: an existing path this unit leaves alone", existing in ledgerOrdered.final && existing !in p12Changed)
        for ((path, added) in p12AddedExcepted) {
            val hash = added.first
            assertTrue("P12: a different hash is not excepted for $path", "forbidden $path" in edited("$path hash", hash, someHash))
            assertTrue("P12: the exception does not follow $path to another path",
                "forbidden ${moved(path)}" in edited("$path path", "\"$path\"", "\"${moved(path)}\""))
            assertTrue("P12: $path may not replace an existing path",
                "added-existing $existing" in edited("$path as existing", "\"$path\"", "\"$existing\""))
            val exception = PostS6ApprovedDelta.ADDED_EXCEPTIONS.single { it.unitId == "S10-9-P12" && it.path == path }
            assertTrue(path, exception.matches("S10-9-P12", expectedP12, path, hash, existed = false))
            assertFalse("P12: a new path only: $path", exception.matches("S10-9-P12", expectedP12, path, hash, existed = true))
        }
    }

    @Test fun P12_F04_contaminatedSourcesAreRejectedAndStayVisible() {
        val actual = sourcesP12
        val ledger = ledgerP12
        assertEquals(emptyList<String>(), PostS6ApprovedDelta.actualErrors(ledger, actual))
        val lineError = p12Cores.associate { it.path to "core-krx-lines" } +
            p12AddedExcepted.mapValues { if (it.value.second != null) "added-krx-lines" else "krx-reference" } +
            (p12Reviewed.keys + p12AddedPlain.keys).associateWith { "krx-reference" }
        assertEquals(p12Changed.keys + p12Added.keys, lineError.keys)
        for ((path, error) in lineError) {
            val bytes = actual.getValue(path) + "\nprivate const val P12_PROBE = \"krx\"\n".toByteArray()
            assertEquals(path, listOf("actual-hash $path", "$error $path"), PostS6ApprovedDelta.actualErrors(ledger, actual + (path to bytes)))
            val hash = PostS6ApprovedDelta.sha(bytes)
            assertEquals(path, mapOf(path to hash), PostS6ApprovedDelta.project(mapOf(path to hash), ledger))
        }
    }

    @Test fun P12_F05_thePinnedLinesFollowTheExactLastLink() {
        val ledger = ledgerP12
        val actual = sourcesP12
        val krx = Regex("(?i)krx")
        fun namesKrx(path: String) = krx.containsMatchIn(PostS6ApprovedDelta.codeAndStrings(actual.getValue(path).toString(Charsets.UTF_8)))
        val pinnedAdditions = p12AddedExcepted.filterValues { it.second != null }.keys
        for (path in p12Cores.map { it.path } + pinnedAdditions) {
            val comment = actual.getValue(path) + "\n// krx\n".toByteArray()
            assertEquals("P12: a KRX word in a comment only: $path", listOf("actual-hash $path"),
                PostS6ApprovedDelta.actualErrors(ledger, actual + (path to comment)))
        }
        // Without this unit's exact from/to pair no rule vouches for a core path's KRX lines.
        for (core in p12Cores) {
            val otherFrom = PostS6ApprovedDelta.Ledger(ledger.original, ledger.final, ledger.lastFrom + (core.path to someHash), ledger.lastAddedKrx)
            assertEquals("P12: the pin binds through the exact last link only: ${core.path}",
                if (namesKrx(core.path)) listOf("krx-reference ${core.path}") else emptyList(),
                PostS6ApprovedDelta.actualErrors(otherFrom, actual))
        }
        // Without its exception as the last link, a pinned addition falls back to the KRX-free rule.
        for (path in pinnedAdditions) {
            val unpinned = PostS6ApprovedDelta.Ledger(ledger.original, ledger.final, ledger.lastFrom, ledger.lastAddedKrx - path)
            assertEquals("P12: the pin binds through the addition's exception only: $path", listOf("krx-reference $path"),
                PostS6ApprovedDelta.actualErrors(unpinned, actual))
            val later = PostS6ApprovedDelta.Ledger(ledger.original, ledger.final, ledger.lastFrom + (path to someHash), ledger.lastAddedKrx)
            assertEquals("P12: a later link ends the addition's pin: $path", listOf("krx-reference $path"),
                PostS6ApprovedDelta.actualErrors(later, actual))
        }
        assertTrue("P12 premise: some core path names no KRX, so its pinned lines are the empty text",
            p12Cores.any { !namesKrx(it.path) && it.krx == PostS6ApprovedDelta.sha(ByteArray(0)) })
    }
    // S10-9 L2 adds the seed journey's display-read observations (S6 scope decision R4c/S10/s10_9/decision_l2_s6_scope.r2.md).
    // 3 changes touch forbidden S6 surfaces: one exact core exception each, with its comment-free KRX lines pinned;
    // 0 of them change those lines. 0 changes lie outside the forbidden scope and start from
    // reviewed KRX-free bytes. No path is added.
    private class L2Core(val path: String, val from: String, val to: String, val krx: String)
    private val l2Cores = listOf(
        L2Core(base + "data/graph/GraphV2DiskStore.kt",
            "5455e33f275ad2a6202730167d9a1f0283b5431cab8b7c641292725c265300a0",
            "d5f7c3724d56da88e563fef240bf3302775877de7da86a3222677e82727f0427",
            "16c9da79d5d200d5f2367bd942cb33422692b88aaa2e31dd5a5f3a409338e7e6"),
        L2Core(base + "data/local/TopicLastKnownStore.kt",
            "dbba24fff35877443d85f32d22e37d3ff0ebcc95fdcd15046e56362ed48e2dd6",
            "a31eda1072d7344420e629d94d8ccd0aeaa095430ddd2f2679a03944b5bd848d",
            "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855"),
        L2Core(base + "ui/premium/graph/GraphV2ScreenStateHolder.kt",
            "9ea384bbd12059e5550ef1be1957e417b4ed41c2055db47e9d1540db47237dc2",
            "a5fea5421878da75a9ff34212a0ad74d40c8eb4436d023b6875bae565723eec9",
            "bcb9b80cb17402ca6336edb2a5fc13c230378b17b5ed99e237e3004c7f7b024d"))
    private val l2Reviewed get() = mapOf<String, JsonObject>(
)
    /** Added under a forbidden prefix: the file's hash and its pinned KRX lines, null when it names no KRX outside comments. */
    private val l2AddedExcepted = mapOf<String, Pair<String, String?>>(
)
    private val l2AddedPlain = mapOf<String, String>(
)
    /** The core paths whose comment-free KRX lines differ from their parent's. */
    private val l2KrxLinesChanged = setOf<String>(
)
    private val l2Changed get() = l2Cores.associate { it.path to changedEntry(it.from, it.to) } + l2Reviewed
    private val l2Added get() = l2AddedExcepted.mapValues { it.value.first } + l2AddedPlain
    private val l2Excepted get() = l2Cores.map { it.path } + l2AddedExcepted.keys
    private val expectedL2 get() = JsonObject(mapOf(
        "id" to JsonPrimitive("S10-9-L2"),
        "source_parent" to JsonPrimitive(PostS6ApprovedDelta.L2_PARENT),
        "approval_record_sha256" to JsonPrimitive(PostS6ApprovedDelta.L2_DECISION),
        "changed" to JsonObject(l2Changed),
        "added" to JsonObject(l2Added.mapValues { JsonPrimitive(it.value) })))

    private val pinP12 = "f7847c7f3de6b895582e3d02ab40984dbf1a09280810340ceb80d317a66aecfe"
    private val rawP12 by lazy {
        (rawL2.toString(Charsets.UTF_8).substringBeforeLast(",\n    {\n      \"id\": \"S10-9-L2\"") + "\n  ]\n}\n")
            .toByteArray().also { assertEquals(pinP12, PostS6ApprovedDelta.sha(it)) }
    }
    private val jsonP12 by lazy { Json.parseToJsonElement(rawP12.toString(Charsets.UTF_8)).jsonObject }
    private val ledgerP12 by lazy {
        val (found, ledger) = PostS6ApprovedDelta.parse(rawP12, inventory, s64b, pinP12)
        assertEquals(emptyList<String>(), found)
        checkNotNull(ledger)
    }

    /**
     * `krx/post_s6/l2_parent_lines.json`: for each path this unit changed, the line ranges that differ from its parent and the
     * lines they held there, last range first (zero-based, half-open ranges of the current UTF-8 source lines). The restored bytes
     * are checked against the unit's `from`, so the resource vouches for nothing by itself.
     */
    private val l2ParentLines by lazy {
        val stream = checkNotNull(javaClass.getResourceAsStream("/krx/post_s6/l2_parent_lines.json")) { "premise: the parent lines exist" }
        val json = stream.use { Json.parseToJsonElement(it.readBytes().toString(Charsets.UTF_8)).jsonObject }
        assertEquals(setOf("schema", "parent", "files"), json.keys)
        assertEquals(JsonPrimitive(1), json["schema"])
        assertEquals(PostS6ApprovedDelta.L2_PARENT, json.str("parent"))
        json.getValue("files").jsonObject.mapValues { (_, edits) ->
            edits.jsonArray.map { edit ->
                val (start, end, lines) = edit.jsonArray
                Triple(start.jsonPrimitive.content.toInt(), end.jsonPrimitive.content.toInt(), lines.jsonArray.map { it.jsonPrimitive.content })
            }
        }
    }

    /** Reconstruct S10-9-P12 from the checkout: drop this unit's additions and restore each changed file's lines at b8cf0091. */
    private val sourcesP12 by lazy {
        val files = sourcesL2.toMutableMap()
        for ((path, hash) in l2Added) assertEquals(path, hash, PostS6ApprovedDelta.sha(checkNotNull(files.remove(path)) { "missing $path" }))
        assertEquals("L2 premise: parent lines for exactly the changed paths", l2Changed.keys, l2ParentLines.keys)
        for ((path, entry) in l2Changed) {
            val bytes = files.getValue(path)
            assertEquals(path, entry.str("to"), PostS6ApprovedDelta.sha(bytes))
            files[path] = bytes.restoreLines {
                for ((start, end, original) in l2ParentLines.getValue(path)) replaceLines(start, end, *original.toTypedArray())
            }.also { assertEquals(path, entry.str("from"), PostS6ApprovedDelta.sha(it)) }
        }
        assertEquals(emptyList<String>(), PostS6ApprovedDelta.actualErrors(ledgerP12, files))
        files
    }

    @Test fun L2_F01_exactManifestLedgerAndSources() {
        val raw = rawL2
        val latest = jsonL2
        assertEquals(jsonP12.with("units", JsonArray(jsonP12.getValue("units").jsonArray + expectedL2)), latest)
        assertEquals(pinL2, PostS6ApprovedDelta.sha(raw))

        val before = ledgerP12
        val ledger = ledgerL2
        val from = l2Changed.mapValues { it.value.str("from") }
        val to = l2Changed.mapValues { it.value.str("to") }
        val pinnedAdditions = l2AddedExcepted.filterValues { it.second != null }
        assertEquals("L2 premise: 3 changed and 0 added paths, none in both", 3 + 0, (l2Changed.keys + l2Added.keys).size)
        assertEquals("L2 premise: one row per core path", 3, l2Cores.map { it.path }.toSet().size)
        assertEquals("L2 premise: the other tables", listOf(0, 0, 0, 0, 0),
            listOf(l2Reviewed.size, l2AddedExcepted.size, pinnedAdditions.size, l2AddedPlain.size, l2KrxLinesChanged.size))
        for (path in l2Added.keys) assertFalse("L2 premise: a new path $path", path in before.final)
        val firstLinks = from.filterKeys { it !in before.original }
        assertEquals("L2 premise: the paths this unit changes for the first time since the freeze", 0, firstLinks.size)
        for ((path, hash) in from - firstLinks.keys) assertEquals("L2 premise: $path continues from its last link", hash, before.final[path])
        assertEquals(before.original + firstLinks + l2Added.keys.associateWith { null }, ledger.original)
        assertEquals(before.final + to + l2Added, ledger.final)
        assertEquals(before.lastFrom + from + l2Added.keys.associateWith { null }, ledger.lastFrom)
        assertEquals(before.changed + firstLinks.keys, ledger.changed)
        assertEquals(before.added + l2Added.keys, ledger.added)
        assertEquals("L2: a changed path leaves its addition's pin; this unit's pinned additions join",
            (before.lastAddedKrx - from.keys).mapValues { it.value.krxLinesSha256 } + pinnedAdditions.mapValues { it.value.second },
            ledger.lastAddedKrx.mapValues { it.value.krxLinesSha256 })
        assertEquals("L2: the pinned additions are P3i-1's, P3i-3's and P3i-6b's; P3i-6c, Ordered-Activation, S10-9-P12 and this unit pin none", mapOf("P3i-1" to 1, "P3i-3" to 1, "P3i-6b" to 5),
            PostS6ApprovedDelta.ADDED_EXCEPTIONS.filter { it.krxLinesSha256 != null && it.unitId != "S10-37" && it.unitId != "S10-39" }.groupingBy { it.unitId }.eachCount())

        fun forbidden(path: String) = path in PostS6ApprovedDelta.FORBIDDEN_PATHS || PostS6ApprovedDelta.FORBIDDEN_PREFIXES.any { path.startsWith(it) }
        for (path in l2Excepted) assertTrue("L2 premise: a forbidden S6 surface: $path", forbidden(path))
        for (path in l2AddedExcepted.keys) assertFalse("L2 premise: under a prefix, not a listed path: $path", path in PostS6ApprovedDelta.FORBIDDEN_PATHS)
        for (path in l2Reviewed.keys + l2AddedPlain.keys) assertFalse("L2 premise: outside the forbidden scope: $path", forbidden(path))
        for ((path, entry) in l2Reviewed) {
            assertTrue("$path: the bytes before S10-9-L2 are reviewed KRX-free", entry.str("from") in PostS6ApprovedDelta.NO_KRX_REVIEWED)
        }
        for (core in l2Cores) {
            assertFalse("${core.path}: an excepted path's parent is not on the KRX-free list", core.from in PostS6ApprovedDelta.NO_KRX_REVIEWED)
        }
        val cores = PostS6ApprovedDelta.CORE_EXCEPTIONS.filter { it.unitId == "S10-9-L2" }
        assertEquals("L2: one core exception per forbidden change", l2Cores.size, cores.size)
        assertEquals(
            l2Cores.associate { it.path to listOf(PostS6ApprovedDelta.L2_PARENT, PostS6ApprovedDelta.L2_DECISION, it.from, it.to, it.krx) },
            cores.associate { it.path to listOf(it.sourceParent, it.approvalRecordSha256, it.from, it.to, it.krxLinesSha256) })
        val additions = PostS6ApprovedDelta.ADDED_EXCEPTIONS.filter { it.unitId == "S10-9-L2" }
        assertEquals("L2: one path exception per forbidden addition", l2AddedExcepted.size, additions.size)
        assertEquals(
            l2AddedExcepted.mapValues { listOf(PostS6ApprovedDelta.L2_PARENT, PostS6ApprovedDelta.L2_DECISION, it.value.first, it.value.second) },
            additions.associate { it.path to listOf(it.sourceParent, it.approvalRecordSha256, it.to, it.krxLinesSha256) })

        val actual = sourcesL2
        assertEquals(emptyList<String>(), PostS6ApprovedDelta.actualErrors(ledger, actual))
        val parents = sourcesP12
        assertEquals(actual.keys - l2Added.keys, parents.keys)
        val krx = Regex("(?i)krx")
        fun text(files: Map<String, ByteArray>, path: String) = files.getValue(path).toString(Charsets.UTF_8)
        fun namesKrx(source: String) = krx.containsMatchIn(PostS6ApprovedDelta.codeAndStrings(source))
        for (core in l2Cores) {
            assertEquals(core.path, core.to, PostS6ApprovedDelta.sha(actual.getValue(core.path)))
            assertEquals(core.path, core.from, PostS6ApprovedDelta.sha(parents.getValue(core.path)))
            assertEquals(core.path, core.krx, PostS6ApprovedDelta.krxLinesSha256(text(actual, core.path)))
            assertEquals("L2: ${core.path} changes its KRX lines exactly when the decision lists it", core.path in l2KrxLinesChanged,
                PostS6ApprovedDelta.krxLinesSha256(text(parents, core.path)) != core.krx)
        }
        assertTrue("L2 premise: the listed paths are core paths", l2Cores.map { it.path }.containsAll(l2KrxLinesChanged))
        for (path in l2Reviewed.keys) {
            assertFalse("L2: $path named no KRX outside comments", namesKrx(text(parents, path)))
            assertFalse("L2: $path names no KRX outside comments", namesKrx(text(actual, path)))
        }
        for ((path, added) in l2AddedExcepted) {
            val (hash, pin) = added
            assertEquals(path, hash, PostS6ApprovedDelta.sha(actual.getValue(path)))
            if (pin == null) assertFalse("L2: $path names no KRX outside comments", namesKrx(text(actual, path)))
            else {
                assertTrue("L2 premise: $path names KRX outside comments", namesKrx(text(actual, path)))
                assertEquals(path, pin, PostS6ApprovedDelta.krxLinesSha256(text(actual, path)))
            }
        }
        for ((path, hash) in l2AddedPlain) {
            assertEquals(path, hash, PostS6ApprovedDelta.sha(actual.getValue(path)))
            assertFalse("L2: $path names no KRX outside comments", namesKrx(text(actual, path)))
        }
        assertEquals("L2: a history path at its final bytes goes back to its history hash; a path added after the freeze is dropped",
            ledger.original.filterKeys { it in l2Changed || it in l2Added }.mapNotNull { (path, hash) -> hash?.let { path to it } }.toMap(),
            PostS6ApprovedDelta.project(to + l2Added, ledger))
    }

    @Test fun L2_F02_pinFailsFirstForEveryChangedTail() {
        val text = rawL2.toString(Charsets.UTF_8)
        val pin = pinL2
        assertEquals(emptyList<String>(), errorsRaw(text, pin))
        val start = text.lastIndexOf("\"id\": \"S10-9-L2\"")
        assertTrue(start >= 0)
        val prefix = text.take(start)
        val tail = text.drop(start)
        val fields = listOf("S10-9-L2", PostS6ApprovedDelta.L2_PARENT, PostS6ApprovedDelta.L2_DECISION) +
            l2Changed.keys + l2Changed.values.flatMap { listOf(it.str("from"), it.str("to")) } + l2Added.keys + l2Added.values
        for (field in fields) {
            assertTrue(field, field in tail)
            assertEquals(field, "approval-pin", errorsRaw(prefix + tail.replace(field, someHash), pin).firstOrNull())
        }
        assertEquals(listOf("approval-pin"), errorsRaw(text + " ", pin))
    }

    @Test fun L2_F03_withoutTheFilePinEachFieldStillBindsItsException() {
        val text = rawL2.toString(Charsets.UTF_8)
        assertEquals(emptyList<String>(), errorsRaw(text))
        val start = text.lastIndexOf("\"id\": \"S10-9-L2\"")
        assertTrue(start >= 0)
        val prefix = text.take(start)
        val tail = text.drop(start)
        fun edited(label: String, old: String, new: String): List<String> {
            assertEquals("L2 premise: $label occurs once in the unit", 2, tail.split(old).size)
            return errorsRaw(prefix + tail.replace(old, new))
        }
        for ((label, edit) in listOf(
            "unit" to ("\"id\": \"S10-9-L2\"" to "\"id\": \"S10-9-L2-probe\""),
            "parent" to (PostS6ApprovedDelta.L2_PARENT to "0".repeat(39) + "1"),
            "approval" to (PostS6ApprovedDelta.L2_DECISION to someHash)
        )) {
            val errors = edited(label, edit.first, edit.second)
            for (path in l2Excepted) assertTrue("L2: a different $label is not excepted for $path", "forbidden $path" in errors)
        }
        fun moved(path: String) = path.removeSuffix(".kt") + "Probe.kt"
        for (core in l2Cores) {
            for ((label, old) in listOf("from" to core.from, "to" to core.to)) {
                val errors = edited("${core.path} $label", old, someHash)
                assertTrue("L2: a different $label is not excepted for ${core.path}, got $errors", "forbidden ${core.path}" in errors)
            }
            val errors = edited("${core.path} path", "\"${core.path}\"", "\"${moved(core.path)}\"")
            assertTrue("L2: the exception does not follow ${core.path} to another path, got $errors",
                "krx-before-unreviewed ${moved(core.path)}" in errors)
        }
        for ((path, entry) in l2Reviewed) {
            val errors = edited("$path from", entry.str("from"), someHash)
            assertTrue("L2: $path may not start from unreviewed bytes, got $errors", "krx-before-unreviewed $path" in errors)
        }
        val existing = base + "data/entitlements/DeletionRecord.kt"
        assertTrue("L2 premise: an existing path this unit leaves alone", existing in ledgerP12.final && existing !in l2Changed)
        for ((path, added) in l2AddedExcepted) {
            val hash = added.first
            assertTrue("L2: a different hash is not excepted for $path", "forbidden $path" in edited("$path hash", hash, someHash))
            assertTrue("L2: the exception does not follow $path to another path",
                "forbidden ${moved(path)}" in edited("$path path", "\"$path\"", "\"${moved(path)}\""))
            assertTrue("L2: $path may not replace an existing path",
                "added-existing $existing" in edited("$path as existing", "\"$path\"", "\"$existing\""))
            val exception = PostS6ApprovedDelta.ADDED_EXCEPTIONS.single { it.unitId == "S10-9-L2" && it.path == path }
            assertTrue(path, exception.matches("S10-9-L2", expectedL2, path, hash, existed = false))
            assertFalse("L2: a new path only: $path", exception.matches("S10-9-L2", expectedL2, path, hash, existed = true))
        }
    }

    @Test fun L2_F04_contaminatedSourcesAreRejectedAndStayVisible() {
        val actual = sourcesL2
        val ledger = ledgerL2
        assertEquals(emptyList<String>(), PostS6ApprovedDelta.actualErrors(ledger, actual))
        val lineError = l2Cores.associate { it.path to "core-krx-lines" } +
            l2AddedExcepted.mapValues { if (it.value.second != null) "added-krx-lines" else "krx-reference" } +
            (l2Reviewed.keys + l2AddedPlain.keys).associateWith { "krx-reference" }
        assertEquals(l2Changed.keys + l2Added.keys, lineError.keys)
        for ((path, error) in lineError) {
            val bytes = actual.getValue(path) + "\nprivate const val L2_PROBE = \"krx\"\n".toByteArray()
            assertEquals(path, listOf("actual-hash $path", "$error $path"), PostS6ApprovedDelta.actualErrors(ledger, actual + (path to bytes)))
            val hash = PostS6ApprovedDelta.sha(bytes)
            assertEquals(path, mapOf(path to hash), PostS6ApprovedDelta.project(mapOf(path to hash), ledger))
        }
    }

    @Test fun L2_F05_thePinnedLinesFollowTheExactLastLink() {
        val ledger = ledgerL2
        val actual = sourcesL2
        val krx = Regex("(?i)krx")
        fun namesKrx(path: String) = krx.containsMatchIn(PostS6ApprovedDelta.codeAndStrings(actual.getValue(path).toString(Charsets.UTF_8)))
        val pinnedAdditions = l2AddedExcepted.filterValues { it.second != null }.keys
        for (path in l2Cores.map { it.path } + pinnedAdditions) {
            val comment = actual.getValue(path) + "\n// krx\n".toByteArray()
            assertEquals("L2: a KRX word in a comment only: $path", listOf("actual-hash $path"),
                PostS6ApprovedDelta.actualErrors(ledger, actual + (path to comment)))
        }
        // Without this unit's exact from/to pair no rule vouches for a core path's KRX lines.
        for (core in l2Cores) {
            val otherFrom = PostS6ApprovedDelta.Ledger(ledger.original, ledger.final, ledger.lastFrom + (core.path to someHash), ledger.lastAddedKrx)
            assertEquals("L2: the pin binds through the exact last link only: ${core.path}",
                if (namesKrx(core.path)) listOf("krx-reference ${core.path}") else emptyList(),
                PostS6ApprovedDelta.actualErrors(otherFrom, actual))
        }
        // Without its exception as the last link, a pinned addition falls back to the KRX-free rule.
        for (path in pinnedAdditions) {
            val unpinned = PostS6ApprovedDelta.Ledger(ledger.original, ledger.final, ledger.lastFrom, ledger.lastAddedKrx - path)
            assertEquals("L2: the pin binds through the addition's exception only: $path", listOf("krx-reference $path"),
                PostS6ApprovedDelta.actualErrors(unpinned, actual))
            val later = PostS6ApprovedDelta.Ledger(ledger.original, ledger.final, ledger.lastFrom + (path to someHash), ledger.lastAddedKrx)
            assertEquals("L2: a later link ends the addition's pin: $path", listOf("krx-reference $path"),
                PostS6ApprovedDelta.actualErrors(later, actual))
        }
        assertTrue("L2 premise: some core path names no KRX, so its pinned lines are the empty text",
            l2Cores.any { !namesKrx(it.path) && it.krx == PostS6ApprovedDelta.sha(ByteArray(0)) })
    }
    // S10-9 L3 adds the deletion recovery journey's death points and held entitlement loss (S6 scope decision R4c/S10/s10_9/decision_l3_s6_scope.r7.md).
    // 2 changes touch forbidden S6 surfaces: one exact core exception each, with its comment-free KRX lines pinned;
    // 0 of them change those lines. 1 change lies outside the forbidden scope and starts from
    // reviewed KRX-free bytes. No path is added.
    private class L3Core(val path: String, val from: String, val to: String, val krx: String)
    private val l3Cores = listOf(
        L2Core(base + "data/entitlements/DeletionSettlementOwner.kt",
            "ce3b7fa6d254457288e19d155633d61a3aa6a9428f21f44dd14f4f1041d03838",
            "87ab87da26984a0f1e2a32d2dc2178fdcec1e1ea91691d0b0acaad1594c49d33",
            "3772be9ab977e8660ac08b120e0638770dfa71d033dd4a53c8a030f2c89c689c"),
        L2Core(base + "data/entitlements/PremiumAccessCoordinator.kt",
            "0adbb20e77991b7ac2320ec4d70c71ce6e3187c35a50c813d3b2e44d56225cc5",
            "823a7403a7c67f372c86bbe1c58ec9123fec8814d233e1b2e63648893168e74a",
            "0a4a00eb92147d5229c916e0220191a6b6c3bbfd8e260f0b20a0e484cadf8052"))
    private val l3Reviewed get() = mapOf<String, JsonObject>(
        base + "service/PushPrefsPurgeAdapter.kt" to changedEntry(
            "91665a4fb0cc69f82216559788454143ba48af494c13faf6444d5fc855efbaa1",
            "bf19eb7e2bc487a93bfc595b88d9c3198a1d188261b858c258df14e52ea587d3"))
    /** Added under a forbidden prefix: the file's hash and its pinned KRX lines, null when it names no KRX outside comments. */
    private val l3AddedExcepted = mapOf<String, Pair<String, String?>>(
)
    private val l3AddedPlain = mapOf<String, String>(
)
    /** The core paths whose comment-free KRX lines differ from their parent's. */
    private val l3KrxLinesChanged = setOf<String>(
)
    private val l3Changed get() = l3Cores.associate { it.path to changedEntry(it.from, it.to) } + l3Reviewed
    private val l3Added get() = l3AddedExcepted.mapValues { it.value.first } + l3AddedPlain
    private val l3Excepted get() = l3Cores.map { it.path } + l3AddedExcepted.keys
    private val expectedL3 get() = JsonObject(mapOf(
        "id" to JsonPrimitive("S10-9-L3"),
        "source_parent" to JsonPrimitive(PostS6ApprovedDelta.L3_PARENT),
        "approval_record_sha256" to JsonPrimitive(PostS6ApprovedDelta.L3_DECISION),
        "changed" to JsonObject(l3Changed),
        "added" to JsonObject(l3Added.mapValues { JsonPrimitive(it.value) })))

    private val pinL2 = "f97ee4caaea5d5514c2730acd3cc7eb4a79b86818b1e0638ae55e36d0a77da93"
    private val rawL2 by lazy {
        (rawL3.toString(Charsets.UTF_8).substringBeforeLast(",\n    {\n      \"id\": \"S10-9-L3\"") + "\n  ]\n}\n")
            .toByteArray().also { assertEquals(pinL2, PostS6ApprovedDelta.sha(it)) }
    }
    private val jsonL2 by lazy { Json.parseToJsonElement(rawL2.toString(Charsets.UTF_8)).jsonObject }
    private val ledgerL2 by lazy {
        val (found, ledger) = PostS6ApprovedDelta.parse(rawL2, inventory, s64b, pinL2)
        assertEquals(emptyList<String>(), found)
        checkNotNull(ledger)
    }

    /**
     * `krx/post_s6/l3_parent_lines.json`: for each path this unit changed, the line ranges that differ from its parent and the
     * lines they held there, last range first (zero-based, half-open ranges of the current UTF-8 source lines). The restored bytes
     * are checked against the unit's `from`, so the resource vouches for nothing by itself.
     */
    private val l3ParentLines by lazy {
        val stream = checkNotNull(javaClass.getResourceAsStream("/krx/post_s6/l3_parent_lines.json")) { "premise: the parent lines exist" }
        val json = stream.use { Json.parseToJsonElement(it.readBytes().toString(Charsets.UTF_8)).jsonObject }
        assertEquals(setOf("schema", "parent", "files"), json.keys)
        assertEquals(JsonPrimitive(1), json["schema"])
        assertEquals(PostS6ApprovedDelta.L3_PARENT, json.str("parent"))
        json.getValue("files").jsonObject.mapValues { (_, edits) ->
            edits.jsonArray.map { edit ->
                val (start, end, lines) = edit.jsonArray
                Triple(start.jsonPrimitive.content.toInt(), end.jsonPrimitive.content.toInt(), lines.jsonArray.map { it.jsonPrimitive.content })
            }
        }
    }

    /** Reconstruct S10-9-L2 from the checkout: drop this unit's additions and restore each changed file's lines at 7ff1e0fd. */
    private val sourcesL2 by lazy {
        val files = sourcesL3.toMutableMap()
        for ((path, hash) in l3Added) assertEquals(path, hash, PostS6ApprovedDelta.sha(checkNotNull(files.remove(path)) { "missing $path" }))
        assertEquals("L3 premise: parent lines for exactly the changed paths", l3Changed.keys, l3ParentLines.keys)
        for ((path, entry) in l3Changed) {
            val bytes = files.getValue(path)
            assertEquals(path, entry.str("to"), PostS6ApprovedDelta.sha(bytes))
            files[path] = bytes.restoreLines {
                for ((start, end, original) in l3ParentLines.getValue(path)) replaceLines(start, end, *original.toTypedArray())
            }.also { assertEquals(path, entry.str("from"), PostS6ApprovedDelta.sha(it)) }
        }
        assertEquals(emptyList<String>(), PostS6ApprovedDelta.actualErrors(ledgerL2, files))
        files
    }

    @Test fun L3_F01_exactManifestLedgerAndSources() {
        val raw = rawL3
        val latest = Json.parseToJsonElement(raw.toString(Charsets.UTF_8)).jsonObject
        assertEquals(jsonL2.with("units", JsonArray(jsonL2.getValue("units").jsonArray + expectedL3)), latest)
        assertEquals(pinL3, PostS6ApprovedDelta.sha(raw))

        val before = ledgerL2
        val ledger = ledgerL3
        val from = l3Changed.mapValues { it.value.str("from") }
        val to = l3Changed.mapValues { it.value.str("to") }
        val pinnedAdditions = l3AddedExcepted.filterValues { it.second != null }
        assertEquals("L3 premise: 3 changed and 0 added paths, none in both", 3 + 0, (l3Changed.keys + l3Added.keys).size)
        assertEquals("L3 premise: one row per core path", 2, l3Cores.map { it.path }.toSet().size)
        assertEquals("L3 premise: the other tables", listOf(1, 0, 0, 0, 0),
            listOf(l3Reviewed.size, l3AddedExcepted.size, pinnedAdditions.size, l3AddedPlain.size, l3KrxLinesChanged.size))
        for (path in l3Added.keys) assertFalse("L3 premise: a new path $path", path in before.final)
        val firstLinks = from.filterKeys { it !in before.original }
        assertEquals("L3 premise: the paths this unit changes for the first time since the freeze", 0, firstLinks.size)
        for ((path, hash) in from - firstLinks.keys) assertEquals("L3 premise: $path continues from its last link", hash, before.final[path])
        assertEquals(before.original + firstLinks + l3Added.keys.associateWith { null }, ledger.original)
        assertEquals(before.final + to + l3Added, ledger.final)
        assertEquals(before.lastFrom + from + l3Added.keys.associateWith { null }, ledger.lastFrom)
        assertEquals(before.changed + firstLinks.keys, ledger.changed)
        assertEquals(before.added + l3Added.keys, ledger.added)
        assertEquals("L3: a changed path leaves its addition's pin; this unit's pinned additions join",
            (before.lastAddedKrx - from.keys).mapValues { it.value.krxLinesSha256 } + pinnedAdditions.mapValues { it.value.second },
            ledger.lastAddedKrx.mapValues { it.value.krxLinesSha256 })
        assertEquals("L3: the pinned additions are P3i-1's, P3i-3's and P3i-6b's; P3i-6c, Ordered-Activation, S10-9-P12, S10-9-L2 and this unit pin none", mapOf("P3i-1" to 1, "P3i-3" to 1, "P3i-6b" to 5),
            PostS6ApprovedDelta.ADDED_EXCEPTIONS.filter { it.krxLinesSha256 != null && it.unitId != "S10-37" && it.unitId != "S10-39" }.groupingBy { it.unitId }.eachCount())

        fun forbidden(path: String) = path in PostS6ApprovedDelta.FORBIDDEN_PATHS || PostS6ApprovedDelta.FORBIDDEN_PREFIXES.any { path.startsWith(it) }
        for (path in l3Excepted) assertTrue("L3 premise: a forbidden S6 surface: $path", forbidden(path))
        for (path in l3AddedExcepted.keys) assertFalse("L3 premise: under a prefix, not a listed path: $path", path in PostS6ApprovedDelta.FORBIDDEN_PATHS)
        for (path in l3Reviewed.keys + l3AddedPlain.keys) assertFalse("L3 premise: outside the forbidden scope: $path", forbidden(path))
        for ((path, entry) in l3Reviewed) {
            assertTrue("$path: the bytes before S10-9-L3 are reviewed KRX-free", entry.str("from") in PostS6ApprovedDelta.NO_KRX_REVIEWED)
        }
        for (core in l3Cores) {
            assertFalse("${core.path}: an excepted path's parent is not on the KRX-free list", core.from in PostS6ApprovedDelta.NO_KRX_REVIEWED)
        }
        val cores = PostS6ApprovedDelta.CORE_EXCEPTIONS.filter { it.unitId == "S10-9-L3" }
        assertEquals("L3: one core exception per forbidden change", l3Cores.size, cores.size)
        assertEquals(
            l3Cores.associate { it.path to listOf(PostS6ApprovedDelta.L3_PARENT, PostS6ApprovedDelta.L3_DECISION, it.from, it.to, it.krx) },
            cores.associate { it.path to listOf(it.sourceParent, it.approvalRecordSha256, it.from, it.to, it.krxLinesSha256) })
        val additions = PostS6ApprovedDelta.ADDED_EXCEPTIONS.filter { it.unitId == "S10-9-L3" }
        assertEquals("L3: one path exception per forbidden addition", l3AddedExcepted.size, additions.size)
        assertEquals(
            l3AddedExcepted.mapValues { listOf(PostS6ApprovedDelta.L3_PARENT, PostS6ApprovedDelta.L3_DECISION, it.value.first, it.value.second) },
            additions.associate { it.path to listOf(it.sourceParent, it.approvalRecordSha256, it.to, it.krxLinesSha256) })

        val actual = sourcesL3
        assertEquals(emptyList<String>(), PostS6ApprovedDelta.actualErrors(ledger, actual))
        val parents = sourcesL2
        assertEquals(actual.keys - l3Added.keys, parents.keys)
        val krx = Regex("(?i)krx")
        fun text(files: Map<String, ByteArray>, path: String) = files.getValue(path).toString(Charsets.UTF_8)
        fun namesKrx(source: String) = krx.containsMatchIn(PostS6ApprovedDelta.codeAndStrings(source))
        for (core in l3Cores) {
            assertEquals(core.path, core.to, PostS6ApprovedDelta.sha(actual.getValue(core.path)))
            assertEquals(core.path, core.from, PostS6ApprovedDelta.sha(parents.getValue(core.path)))
            assertEquals(core.path, core.krx, PostS6ApprovedDelta.krxLinesSha256(text(actual, core.path)))
            assertEquals("L3: ${core.path} changes its KRX lines exactly when the decision lists it", core.path in l3KrxLinesChanged,
                PostS6ApprovedDelta.krxLinesSha256(text(parents, core.path)) != core.krx)
        }
        assertTrue("L3 premise: the listed paths are core paths", l3Cores.map { it.path }.containsAll(l3KrxLinesChanged))
        for (path in l3Reviewed.keys) {
            assertFalse("L3: $path named no KRX outside comments", namesKrx(text(parents, path)))
            assertFalse("L3: $path names no KRX outside comments", namesKrx(text(actual, path)))
        }
        for ((path, added) in l3AddedExcepted) {
            val (hash, pin) = added
            assertEquals(path, hash, PostS6ApprovedDelta.sha(actual.getValue(path)))
            if (pin == null) assertFalse("L3: $path names no KRX outside comments", namesKrx(text(actual, path)))
            else {
                assertTrue("L3 premise: $path names KRX outside comments", namesKrx(text(actual, path)))
                assertEquals(path, pin, PostS6ApprovedDelta.krxLinesSha256(text(actual, path)))
            }
        }
        for ((path, hash) in l3AddedPlain) {
            assertEquals(path, hash, PostS6ApprovedDelta.sha(actual.getValue(path)))
            assertFalse("L3: $path names no KRX outside comments", namesKrx(text(actual, path)))
        }
        assertEquals("L3: a history path at its final bytes goes back to its history hash; a path added after the freeze is dropped",
            ledger.original.filterKeys { it in l3Changed || it in l3Added }.mapNotNull { (path, hash) -> hash?.let { path to it } }.toMap(),
            PostS6ApprovedDelta.project(to + l3Added, ledger))
    }

    @Test fun L3_F02_pinFailsFirstForEveryChangedTail() {
        val text = rawL3.toString(Charsets.UTF_8)
        val pin = pinL3
        assertEquals(emptyList<String>(), errorsRaw(text, pin))
        val start = text.lastIndexOf("\"id\": \"S10-9-L3\"")
        assertTrue(start >= 0)
        val prefix = text.take(start)
        val tail = text.drop(start)
        val fields = listOf("S10-9-L3", PostS6ApprovedDelta.L3_PARENT, PostS6ApprovedDelta.L3_DECISION) +
            l3Changed.keys + l3Changed.values.flatMap { listOf(it.str("from"), it.str("to")) } + l3Added.keys + l3Added.values
        for (field in fields) {
            assertTrue(field, field in tail)
            assertEquals(field, "approval-pin", errorsRaw(prefix + tail.replace(field, someHash), pin).firstOrNull())
        }
        assertEquals(listOf("approval-pin"), errorsRaw(text + " ", pin))
    }

    @Test fun L3_F03_withoutTheFilePinEachFieldStillBindsItsException() {
        val text = rawL3.toString(Charsets.UTF_8)
        assertEquals(emptyList<String>(), errorsRaw(text))
        val start = text.lastIndexOf("\"id\": \"S10-9-L3\"")
        assertTrue(start >= 0)
        val prefix = text.take(start)
        val tail = text.drop(start)
        fun edited(label: String, old: String, new: String): List<String> {
            assertEquals("L3 premise: $label occurs once in the unit", 2, tail.split(old).size)
            return errorsRaw(prefix + tail.replace(old, new))
        }
        for ((label, edit) in listOf(
            "unit" to ("\"id\": \"S10-9-L3\"" to "\"id\": \"S10-9-L3-probe\""),
            "parent" to (PostS6ApprovedDelta.L3_PARENT to "0".repeat(39) + "1"),
            "approval" to (PostS6ApprovedDelta.L3_DECISION to someHash)
        )) {
            val errors = edited(label, edit.first, edit.second)
            for (path in l3Excepted) assertTrue("L3: a different $label is not excepted for $path", "forbidden $path" in errors)
        }
        fun moved(path: String) = path.removeSuffix(".kt") + "Probe.kt"
        for (core in l3Cores) {
            for ((label, old) in listOf("from" to core.from, "to" to core.to)) {
                val errors = edited("${core.path} $label", old, someHash)
                assertTrue("L3: a different $label is not excepted for ${core.path}, got $errors", "forbidden ${core.path}" in errors)
            }
            val errors = edited("${core.path} path", "\"${core.path}\"", "\"${moved(core.path)}\"")
            assertTrue("L3: the exception does not follow ${core.path} to another path, got $errors",
                "krx-before-unreviewed ${moved(core.path)}" in errors)
        }
        for ((path, entry) in l3Reviewed) {
            val errors = edited("$path from", entry.str("from"), someHash)
            assertTrue("L3: $path may not start from unreviewed bytes, got $errors", "krx-before-unreviewed $path" in errors)
        }
        val existing = base + "data/entitlements/DeletionRecord.kt"
        assertTrue("L3 premise: an existing path this unit leaves alone", existing in ledgerL2.final && existing !in l3Changed)
        for ((path, added) in l3AddedExcepted) {
            val hash = added.first
            assertTrue("L3: a different hash is not excepted for $path", "forbidden $path" in edited("$path hash", hash, someHash))
            assertTrue("L3: the exception does not follow $path to another path",
                "forbidden ${moved(path)}" in edited("$path path", "\"$path\"", "\"${moved(path)}\""))
            assertTrue("L3: $path may not replace an existing path",
                "added-existing $existing" in edited("$path as existing", "\"$path\"", "\"$existing\""))
            val exception = PostS6ApprovedDelta.ADDED_EXCEPTIONS.single { it.unitId == "S10-9-L3" && it.path == path }
            assertTrue(path, exception.matches("S10-9-L3", expectedL3, path, hash, existed = false))
            assertFalse("L3: a new path only: $path", exception.matches("S10-9-L3", expectedL3, path, hash, existed = true))
        }
    }

    @Test fun L3_F04_contaminatedSourcesAreRejectedAndStayVisible() {
        val actual = sourcesL3
        val ledger = ledgerL3
        assertEquals(emptyList<String>(), PostS6ApprovedDelta.actualErrors(ledger, actual))
        val lineError = l3Cores.associate { it.path to "core-krx-lines" } +
            l3AddedExcepted.mapValues { if (it.value.second != null) "added-krx-lines" else "krx-reference" } +
            (l3Reviewed.keys + l3AddedPlain.keys).associateWith { "krx-reference" }
        assertEquals(l3Changed.keys + l3Added.keys, lineError.keys)
        for ((path, error) in lineError) {
            val bytes = actual.getValue(path) + "\nprivate const val L3_PROBE = \"krx\"\n".toByteArray()
            assertEquals(path, listOf("actual-hash $path", "$error $path"), PostS6ApprovedDelta.actualErrors(ledger, actual + (path to bytes)))
            val hash = PostS6ApprovedDelta.sha(bytes)
            assertEquals(path, mapOf(path to hash), PostS6ApprovedDelta.project(mapOf(path to hash), ledger))
        }
    }

    @Test fun L3_F05_thePinnedLinesFollowTheExactLastLink() {
        val ledger = ledgerL3
        val actual = sourcesL3
        val krx = Regex("(?i)krx")
        fun namesKrx(path: String) = krx.containsMatchIn(PostS6ApprovedDelta.codeAndStrings(actual.getValue(path).toString(Charsets.UTF_8)))
        val pinnedAdditions = l3AddedExcepted.filterValues { it.second != null }.keys
        for (path in l3Cores.map { it.path } + pinnedAdditions) {
            val comment = actual.getValue(path) + "\n// krx\n".toByteArray()
            assertEquals("L3: a KRX word in a comment only: $path", listOf("actual-hash $path"),
                PostS6ApprovedDelta.actualErrors(ledger, actual + (path to comment)))
        }
        // Without this unit's exact from/to pair no rule vouches for a core path's KRX lines.
        for (core in l3Cores) {
            val otherFrom = PostS6ApprovedDelta.Ledger(ledger.original, ledger.final, ledger.lastFrom + (core.path to someHash), ledger.lastAddedKrx)
            assertEquals("L3: the pin binds through the exact last link only: ${core.path}",
                if (namesKrx(core.path)) listOf("krx-reference ${core.path}") else emptyList(),
                PostS6ApprovedDelta.actualErrors(otherFrom, actual))
        }
        // Without its exception as the last link, a pinned addition falls back to the KRX-free rule.
        for (path in pinnedAdditions) {
            val unpinned = PostS6ApprovedDelta.Ledger(ledger.original, ledger.final, ledger.lastFrom, ledger.lastAddedKrx - path)
            assertEquals("L3: the pin binds through the addition's exception only: $path", listOf("krx-reference $path"),
                PostS6ApprovedDelta.actualErrors(unpinned, actual))
            val later = PostS6ApprovedDelta.Ledger(ledger.original, ledger.final, ledger.lastFrom + (path to someHash), ledger.lastAddedKrx)
            assertEquals("L3: a later link ends the addition's pin: $path", listOf("krx-reference $path"),
                PostS6ApprovedDelta.actualErrors(later, actual))
        }
        assertTrue("L3 premise: every core path names KRX outside comments, so none of its pins is the empty text",
            l3Cores.all { namesKrx(it.path) && it.krx != PostS6ApprovedDelta.sha(ByteArray(0)) })
    }

    // S10-16 makes the free bank and tether preview sheets' headers a Row, close first and the title weighted, so neither
    // covers the other at large font (S6 scope decision R4c/S10/s10_9/release_review/decision_s1016_s6_scope.r1.md).
    // 0 changes touch forbidden S6 surfaces. 2 changes lie outside the forbidden scope and start from reviewed KRX-free bytes.
    // No path is added.
    private val s1016Reviewed get() = mapOf<String, JsonObject>(
        base + "ui/free/FreeBankAlertPreviewSheet.kt" to changedEntry(
            "a1777c1ba25d6c0e48bbdfbfa2da58b3f543fa9081a720f233e0753745677b3b",
            "274241827957ae292253c326f6c303c5e6d60f046f622afea4060b701f691fa1"),
        base + "ui/free/FreeSourceAlertPreviewSheet.kt" to changedEntry(
            "2d5b4941ab19f5b26ce88f38cc7de9032ce81f655afc373fbf4d885fe9f27920",
            "819580efbd4e220730cd988cc8c7031e3a2815b58f1eee25bdbc632072950420"))
    private val expectedS1016 get() = JsonObject(mapOf(
        "id" to JsonPrimitive("S10-16"),
        "source_parent" to JsonPrimitive(PostS6ApprovedDelta.S1016_PARENT),
        "approval_record_sha256" to JsonPrimitive(PostS6ApprovedDelta.S1016_DECISION),
        "changed" to JsonObject(s1016Reviewed),
        "added" to JsonObject(emptyMap())))

    private val pinL3 = "d5e1404739909c030d6544fcb8cfebbf3a8cbf3a68720f1aa66660831e08e447"
    private val rawL3 by lazy {
        (rawS1016.toString(Charsets.UTF_8).substringBeforeLast(",\n    {\n      \"id\": \"S10-16\"") + "\n  ]\n}\n")
            .toByteArray().also { assertEquals(pinL3, PostS6ApprovedDelta.sha(it)) }
    }
    private val jsonL3 by lazy { Json.parseToJsonElement(rawL3.toString(Charsets.UTF_8)).jsonObject }
    private val ledgerL3 by lazy {
        val (found, ledger) = PostS6ApprovedDelta.parse(rawL3, inventory, s64b, pinL3)
        assertEquals(emptyList<String>(), found)
        checkNotNull(ledger)
    }

    /**
     * `krx/post_s6/s1016_parent_lines.json`: for each path this unit changed, the line ranges that differ from its parent and
     * the lines they held there, last range first (zero-based, half-open ranges of the current UTF-8 source lines). The restored
     * bytes are checked against the unit's `from`, so the resource vouches for nothing by itself.
     */
    private val s1016ParentLines by lazy {
        val stream = checkNotNull(javaClass.getResourceAsStream("/krx/post_s6/s1016_parent_lines.json")) { "premise: the parent lines exist" }
        val json = stream.use { Json.parseToJsonElement(it.readBytes().toString(Charsets.UTF_8)).jsonObject }
        assertEquals(setOf("schema", "parent", "files"), json.keys)
        assertEquals(JsonPrimitive(1), json["schema"])
        assertEquals(PostS6ApprovedDelta.S1016_PARENT, json.str("parent"))
        json.getValue("files").jsonObject.mapValues { (_, edits) ->
            edits.jsonArray.map { edit ->
                val (start, end, lines) = edit.jsonArray
                Triple(start.jsonPrimitive.content.toInt(), end.jsonPrimitive.content.toInt(), lines.jsonArray.map { it.jsonPrimitive.content })
            }
        }
    }

    /** Reconstruct S10-9-L3 from the checkout: restore each changed file's lines at cc7fc8db. */
    private val sourcesL3 by lazy {
        val files = sourcesS1016.toMutableMap()
        assertEquals("S10-16 premise: parent lines for exactly the changed paths", s1016Reviewed.keys, s1016ParentLines.keys)
        for ((path, entry) in s1016Reviewed) {
            val bytes = files.getValue(path)
            assertEquals(path, entry.str("to"), PostS6ApprovedDelta.sha(bytes))
            files[path] = bytes.restoreLines {
                for ((start, end, original) in s1016ParentLines.getValue(path)) replaceLines(start, end, *original.toTypedArray())
            }.also { assertEquals(path, entry.str("from"), PostS6ApprovedDelta.sha(it)) }
        }
        assertEquals(emptyList<String>(), PostS6ApprovedDelta.actualErrors(ledgerL3, files))
        files
    }

    @Test fun S1016_F01_exactManifestLedgerAndSources() {
        val raw = rawS1016
        val latest = Json.parseToJsonElement(raw.toString(Charsets.UTF_8)).jsonObject
        assertEquals(jsonL3.with("units", JsonArray(jsonL3.getValue("units").jsonArray + expectedS1016)), latest)
        assertEquals(pinS1016, PostS6ApprovedDelta.sha(raw))

        val before = ledgerL3
        val ledger = ledgerS1016
        val from = s1016Reviewed.mapValues { it.value.str("from") }
        val to = s1016Reviewed.mapValues { it.value.str("to") }
        assertEquals("S10-16 premise: 2 changed paths", 2, s1016Reviewed.size)
        assertTrue("S10-16 premise: both paths were added after the freeze", before.added.containsAll(s1016Reviewed.keys))
        for ((path, hash) in from) assertEquals("S10-16 premise: $path continues from its last link", hash, before.final[path])
        assertEquals(before.original, ledger.original)
        assertEquals(before.final + to, ledger.final)
        assertEquals(before.lastFrom + from, ledger.lastFrom)
        assertEquals(before.changed, ledger.changed)
        assertEquals(before.added, ledger.added)
        assertEquals("S10-16: neither path carries a pinned addition", before.lastAddedKrx, ledger.lastAddedKrx)

        fun forbidden(path: String) = path in PostS6ApprovedDelta.FORBIDDEN_PATHS || PostS6ApprovedDelta.FORBIDDEN_PREFIXES.any { path.startsWith(it) }
        for ((path, entry) in s1016Reviewed) {
            assertFalse("S10-16 premise: outside the forbidden scope: $path", forbidden(path))
            assertTrue("$path: the bytes before S10-16 are reviewed KRX-free", entry.str("from") in PostS6ApprovedDelta.NO_KRX_REVIEWED)
        }
        assertTrue("S10-16: no core exception", PostS6ApprovedDelta.CORE_EXCEPTIONS.none { it.unitId == "S10-16" })
        assertTrue("S10-16: no path exception", PostS6ApprovedDelta.ADDED_EXCEPTIONS.none { it.unitId == "S10-16" })

        val actual = sourcesS1016
        assertEquals(emptyList<String>(), PostS6ApprovedDelta.actualErrors(ledger, actual))
        val parents = sourcesL3
        assertEquals(actual.keys, parents.keys)
        val krx = Regex("(?i)krx")
        for (path in s1016Reviewed.keys) {
            assertFalse("S10-16: $path named no KRX, comments included", krx.containsMatchIn(parents.getValue(path).toString(Charsets.UTF_8)))
            assertFalse("S10-16: $path names no KRX, comments included", krx.containsMatchIn(actual.getValue(path).toString(Charsets.UTF_8)))
        }
        assertEquals("S10-16: a path added after the freeze is dropped from the history projection",
            emptyMap<String, String>(), PostS6ApprovedDelta.project(to, ledger))
    }

    @Test fun S1016_F02_pinFailsFirstForEveryChangedTail() {
        val text = rawS1016.toString(Charsets.UTF_8)
        val pin = pinS1016
        assertEquals(emptyList<String>(), errorsRaw(text, pin))
        val start = text.lastIndexOf("\"id\": \"S10-16\"")
        assertTrue(start >= 0)
        val prefix = text.take(start)
        val tail = text.drop(start)
        val fields = listOf("S10-16", PostS6ApprovedDelta.S1016_PARENT, PostS6ApprovedDelta.S1016_DECISION) +
            s1016Reviewed.keys + s1016Reviewed.values.flatMap { listOf(it.str("from"), it.str("to")) }
        for (field in fields) {
            assertTrue(field, field in tail)
            assertEquals(field, "approval-pin", errorsRaw(prefix + tail.replace(field, someHash), pin).firstOrNull())
        }
        assertEquals(listOf("approval-pin"), errorsRaw(text + " ", pin))
    }

    @Test fun S1016_F03_withoutTheFilePinEachChangeStillNeedsItsReviewedLastLink() {
        val text = rawS1016.toString(Charsets.UTF_8)
        assertEquals(emptyList<String>(), errorsRaw(text))
        val start = text.lastIndexOf("\"id\": \"S10-16\"")
        assertTrue(start >= 0)
        val prefix = text.take(start)
        val tail = text.drop(start)
        fun edited(label: String, old: String, new: String): List<String> {
            assertEquals("S10-16 premise: $label occurs once in the unit", 2, tail.split(old).size)
            return errorsRaw(prefix + tail.replace(old, new))
        }
        for ((path, entry) in s1016Reviewed) {
            val errors = edited("$path from", entry.str("from"), someHash)
            assertTrue("S10-16: $path must continue from its last link, got $errors", "from $path" in errors)
            assertTrue("S10-16: $path may not start from unreviewed bytes, got $errors", "krx-before-unreviewed $path" in errors)
        }
        // With no forbidden path the unit carries no exception: its id, parent and record are bound by the file pin alone.
        for ((label, edit) in listOf(
            "unit" to ("\"id\": \"S10-16\"" to "\"id\": \"S10-16-probe\""),
            "parent" to (PostS6ApprovedDelta.S1016_PARENT to "0".repeat(39) + "1"),
            "approval" to (PostS6ApprovedDelta.S1016_DECISION to someHash)
        )) {
            assertEquals("S10-16: a different $label alone is caught by the pin only", emptyList<String>(), edited(label, edit.first, edit.second))
        }
    }

    @Test fun S1016_F04_contaminatedSourcesAreRejectedAndStayVisible() {
        val actual = sourcesS1016
        val ledger = ledgerS1016
        assertEquals(emptyList<String>(), PostS6ApprovedDelta.actualErrors(ledger, actual))
        for (path in s1016Reviewed.keys) {
            val bytes = actual.getValue(path) + "\nprivate const val S1016_PROBE = \"krx\"\n".toByteArray()
            assertEquals(path, listOf("actual-hash $path", "krx-reference $path"), PostS6ApprovedDelta.actualErrors(ledger, actual + (path to bytes)))
            val comment = actual.getValue(path) + "\n// krx\n".toByteArray()
            assertEquals("S10-16: a KRX word in a comment only: $path", listOf("actual-hash $path"),
                PostS6ApprovedDelta.actualErrors(ledger, actual + (path to comment)))
            val hash = PostS6ApprovedDelta.sha(bytes)
            assertEquals(path, mapOf(path to hash), PostS6ApprovedDelta.project(mapOf(path to hash), ledger))
        }
    }

    // S10-20 gives the rate row's two timestamp lines a 14sp line height and the Paywall's outer Box the navigation bar inset,
    // so the time line is not clipped and the privacy link clears the system buttons (S6 scope decision
    // R4c/S10/s10_9/release_review/decision_s1020_s6_scope.r1.md). 0 changes touch forbidden S6 surfaces. 2 changes lie outside
    // the forbidden scope and start from reviewed KRX-free bytes; the rate row's is its first change since the freeze. No path
    // is added.
    private val s1020RateRow = base + "ui/rates/view/RateBarRow.kt"
    private val s1020Paywall = base + "ui/subscription/PaywallScreen.kt"
    private val s1020Reviewed get() = mapOf<String, JsonObject>(
        s1020RateRow to changedEntry(
            "41e8a6c62fdc4094db70421aaffda18ff392c5dd12ce5f42833779b78ac13973",
            "ab04aaf9a2f2ba27fa5bffa9ed471c682b3243a1ceef0d2b6c1959d5bac69aa6"),
        s1020Paywall to changedEntry(
            "e0ef94fb2496652b49a0dd533fdf8aa97f9b3520a87b2934b431677fef229591",
            "22a3e1e2226400e87b4b5e3d399f76ba2f7149c83477579f9b12c8d6b398a63d"))
    private val expectedS1020 get() = JsonObject(mapOf(
        "id" to JsonPrimitive("S10-20"),
        "source_parent" to JsonPrimitive(PostS6ApprovedDelta.S1020_PARENT),
        "approval_record_sha256" to JsonPrimitive(PostS6ApprovedDelta.S1020_DECISION),
        "changed" to JsonObject(s1020Reviewed),
        "added" to JsonObject(emptyMap())))

    private val pinS1016 = "be3469f9ea616b224a4a04db12b8072fec91c688e5200672e619a3ac0e1c1d8f"
    private val rawS1016 by lazy {
        (rawS1020.toString(Charsets.UTF_8).substringBeforeLast(",\n    {\n      \"id\": \"S10-20\"") + "\n  ]\n}\n")
            .toByteArray().also { assertEquals(pinS1016, PostS6ApprovedDelta.sha(it)) }
    }
    private val jsonS1016 by lazy { Json.parseToJsonElement(rawS1016.toString(Charsets.UTF_8)).jsonObject }
    private val ledgerS1016 by lazy {
        val (found, ledger) = PostS6ApprovedDelta.parse(rawS1016, inventory, s64b, pinS1016)
        assertEquals(emptyList<String>(), found)
        checkNotNull(ledger)
    }

    /**
     * `krx/post_s6/s1020_parent_lines.json`: for each path this unit changed, the line ranges that differ from its parent and
     * the lines they held there, last range first (zero-based, half-open ranges of the current UTF-8 source lines). The restored
     * bytes are checked against the unit's `from`, so the resource vouches for nothing by itself.
     */
    private val s1020ParentLines by lazy {
        val stream = checkNotNull(javaClass.getResourceAsStream("/krx/post_s6/s1020_parent_lines.json")) { "premise: the parent lines exist" }
        val json = stream.use { Json.parseToJsonElement(it.readBytes().toString(Charsets.UTF_8)).jsonObject }
        assertEquals(setOf("schema", "parent", "files"), json.keys)
        assertEquals(JsonPrimitive(1), json["schema"])
        assertEquals(PostS6ApprovedDelta.S1020_PARENT, json.str("parent"))
        json.getValue("files").jsonObject.mapValues { (_, edits) ->
            edits.jsonArray.map { edit ->
                val (start, end, lines) = edit.jsonArray
                Triple(start.jsonPrimitive.content.toInt(), end.jsonPrimitive.content.toInt(), lines.jsonArray.map { it.jsonPrimitive.content })
            }
        }
    }

    /** Reconstruct S10-16 from the checkout: restore each changed file's lines at 28567ec9. */
    private val sourcesS1016 by lazy {
        val files = sourcesS1020.toMutableMap()
        assertEquals("S10-20 premise: parent lines for exactly the changed paths", s1020Reviewed.keys, s1020ParentLines.keys)
        for ((path, entry) in s1020Reviewed) {
            val bytes = files.getValue(path)
            assertEquals(path, entry.str("to"), PostS6ApprovedDelta.sha(bytes))
            files[path] = bytes.restoreLines {
                for ((start, end, original) in s1020ParentLines.getValue(path)) replaceLines(start, end, *original.toTypedArray())
            }.also { assertEquals(path, entry.str("from"), PostS6ApprovedDelta.sha(it)) }
        }
        assertEquals(emptyList<String>(), PostS6ApprovedDelta.actualErrors(ledgerS1016, files))
        files
    }

    @Test fun S1020_F01_exactManifestLedgerAndSources() {
        val raw = rawS1020
        val latest = jsonS1020
        assertEquals(jsonS1016.with("units", JsonArray(jsonS1016.getValue("units").jsonArray + expectedS1020)), latest)
        assertEquals(pinS1020, PostS6ApprovedDelta.sha(raw))

        val before = ledgerS1016
        val ledger = ledgerS1020
        val from = s1020Reviewed.mapValues { it.value.str("from") }
        val to = s1020Reviewed.mapValues { it.value.str("to") }
        assertEquals("S10-20 premise: 2 changed paths", 2, s1020Reviewed.size)
        val firstLinks = from.filterKeys { it !in before.original }
        assertEquals("S10-20 premise: only the rate row is changed for the first time since the freeze", setOf(s1020RateRow), firstLinks.keys)
        assertEquals("S10-20 premise: the rate row starts from its S64b product base", productBase.getValue(s1020RateRow), from.getValue(s1020RateRow))
        assertFalse("S10-20 premise: the rate row was never changed or added before", s1020RateRow in before.final)
        assertTrue("S10-20 premise: the Paywall was changed before, never added", s1020Paywall in before.changed)
        for ((path, hash) in from - firstLinks.keys) assertEquals("S10-20 premise: $path continues from its last link", hash, before.final[path])
        assertEquals(before.original + firstLinks, ledger.original)
        assertEquals(before.final + to, ledger.final)
        assertEquals(before.lastFrom + from, ledger.lastFrom)
        assertEquals(before.changed + firstLinks.keys, ledger.changed)
        assertEquals(before.added, ledger.added)
        assertTrue("S10-20 premise: neither path's last link was a pinned addition", from.keys.none { it in before.lastAddedKrx })
        assertEquals("S10-20: neither path carries a pinned addition", before.lastAddedKrx, ledger.lastAddedKrx)

        fun forbidden(path: String) = path in PostS6ApprovedDelta.FORBIDDEN_PATHS || PostS6ApprovedDelta.FORBIDDEN_PREFIXES.any { path.startsWith(it) }
        for ((path, entry) in s1020Reviewed) {
            assertFalse("S10-20 premise: outside the forbidden scope: $path", forbidden(path))
            assertTrue("$path: the bytes before S10-20 are reviewed KRX-free", entry.str("from") in PostS6ApprovedDelta.NO_KRX_REVIEWED)
        }
        assertTrue("S10-20: no core exception", PostS6ApprovedDelta.CORE_EXCEPTIONS.none { it.unitId == "S10-20" })
        assertTrue("S10-20: no path exception", PostS6ApprovedDelta.ADDED_EXCEPTIONS.none { it.unitId == "S10-20" })

        val actual = sourcesS1020
        assertEquals(emptyList<String>(), PostS6ApprovedDelta.actualErrors(ledger, actual))
        val parents = sourcesS1016
        assertEquals(actual.keys, parents.keys)
        val krx = Regex("(?i)krx")
        for (path in s1020Reviewed.keys) {
            assertFalse("S10-20: $path named no KRX, comments included", krx.containsMatchIn(parents.getValue(path).toString(Charsets.UTF_8)))
            assertFalse("S10-20: $path names no KRX, comments included", krx.containsMatchIn(actual.getValue(path).toString(Charsets.UTF_8)))
        }
        assertEquals("S10-20: both paths existed at the freeze, so the history projection returns their product base",
            s1020Reviewed.keys.associateWith { productBase.getValue(it) }, PostS6ApprovedDelta.project(to, ledger))
    }

    @Test fun S1020_F02_pinFailsFirstForEveryChangedTail() {
        val text = rawS1020.toString(Charsets.UTF_8)
        val pin = pinS1020
        assertEquals(emptyList<String>(), errorsRaw(text, pin))
        val start = text.lastIndexOf("\"id\": \"S10-20\"")
        assertTrue(start >= 0)
        val prefix = text.take(start)
        val tail = text.drop(start)
        val fields = listOf("S10-20", PostS6ApprovedDelta.S1020_PARENT, PostS6ApprovedDelta.S1020_DECISION) +
            s1020Reviewed.keys + s1020Reviewed.values.flatMap { listOf(it.str("from"), it.str("to")) }
        for (field in fields) {
            assertTrue(field, field in tail)
            assertEquals(field, "approval-pin", errorsRaw(prefix + tail.replace(field, someHash), pin).firstOrNull())
        }
        assertEquals(listOf("approval-pin"), errorsRaw(text + " ", pin))
    }

    @Test fun S1020_F03_withoutTheFilePinEachChangeStillNeedsItsReviewedLastLink() {
        val text = rawS1020.toString(Charsets.UTF_8)
        assertEquals(emptyList<String>(), errorsRaw(text))
        val start = text.lastIndexOf("\"id\": \"S10-20\"")
        assertTrue(start >= 0)
        val prefix = text.take(start)
        val tail = text.drop(start)
        fun edited(label: String, old: String, new: String): List<String> {
            assertEquals("S10-20 premise: $label occurs once in the unit", 2, tail.split(old).size)
            return errorsRaw(prefix + tail.replace(old, new))
        }
        for ((path, entry) in s1020Reviewed) {
            val errors = edited("$path from", entry.str("from"), someHash)
            assertTrue("S10-20: $path must continue from its last link, got $errors", "from $path" in errors)
            assertTrue("S10-20: $path may not start from unreviewed bytes, got $errors", "krx-before-unreviewed $path" in errors)
        }
        // With no forbidden path the unit carries no exception: its id, parent and record are bound by the file pin alone.
        for ((label, edit) in listOf(
            "unit" to ("\"id\": \"S10-20\"" to "\"id\": \"S10-20-probe\""),
            "parent" to (PostS6ApprovedDelta.S1020_PARENT to "0".repeat(39) + "1"),
            "approval" to (PostS6ApprovedDelta.S1020_DECISION to someHash)
        )) {
            assertEquals("S10-20: a different $label alone is caught by the pin only", emptyList<String>(), edited(label, edit.first, edit.second))
        }
    }

    @Test fun S1020_F04_contaminatedSourcesAreRejectedAndStayVisible() {
        val actual = sourcesS1020
        val ledger = ledgerS1020
        assertEquals(emptyList<String>(), PostS6ApprovedDelta.actualErrors(ledger, actual))
        for (path in s1020Reviewed.keys) {
            val bytes = actual.getValue(path) + "\nprivate const val S1020_PROBE = \"krx\"\n".toByteArray()
            assertEquals(path, listOf("actual-hash $path", "krx-reference $path"), PostS6ApprovedDelta.actualErrors(ledger, actual + (path to bytes)))
            val comment = actual.getValue(path) + "\n// krx\n".toByteArray()
            assertEquals("S10-20: a KRX word in a comment only: $path", listOf("actual-hash $path"),
                PostS6ApprovedDelta.actualErrors(ledger, actual + (path to comment)))
            val hash = PostS6ApprovedDelta.sha(bytes)
            assertEquals(path, mapOf(path to hash), PostS6ApprovedDelta.project(mapOf(path to hash), ledger))
        }
    }

    // S10-21 lets a sign-out recovery run wait for the settlement worker its cleanup is left to, instead of ending as a failed
    // cleanup that leaves the attempt recovering (S6 scope decision R4c/S10/s10_9/release_review/decision_s1021_s6_scope.r1.md).
    // 3 changes touch forbidden S6 surfaces: one exact core exception each, with its comment-free KRX lines pinned; 0 of them
    // change those lines. The sign-out attempt's change is its first since the freeze. No other path changes; no path is added.
    private class S1021Core(val path: String, val from: String, val to: String, val krx: String)
    private val s1021Attempt = base + "data/entitlements/SignOutAttempt.kt"
    private val s1021Cores = listOf(
        S1021Core(base + "data/entitlements/AuthAccessBinder.kt",
            "a05425c45e3f47bde66d204d700df8878c35dbb41fa8c0aed99d7da93958f72c",
            "e4366c4ddc512defe89fe38de2433acf55792e7c1114101ba3ce2c784e230a9b",
            "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855"),
        S1021Core(base + "data/entitlements/PremiumAccessCoordinator.kt",
            "823a7403a7c67f372c86bbe1c58ec9123fec8814d233e1b2e63648893168e74a",
            "086ba7c9dc1acf90274dc7eb4aec3092e66dab41e8fdffc67060d19d902335b7",
            "0a4a00eb92147d5229c916e0220191a6b6c3bbfd8e260f0b20a0e484cadf8052"),
        S1021Core(base + "data/entitlements/SignOutAttempt.kt",
            "2e22497752c16108073f7571a21000044f66717e8c9a866ad9427b3eefce34e2",
            "c94fdc28f22d545536a9b1c1180011ded91c74165d44cc2bd1805f3f338efb8a",
            "0212024257659f57a0136e830bd25d92e8716df53e1e182920035b73a2dad9ac"))
    private val s1021Changed get() = s1021Cores.associate { it.path to changedEntry(it.from, it.to) }
    private val expectedS1021 get() = JsonObject(mapOf(
        "id" to JsonPrimitive("S10-21"),
        "source_parent" to JsonPrimitive(PostS6ApprovedDelta.S1021_PARENT),
        "approval_record_sha256" to JsonPrimitive(PostS6ApprovedDelta.S1021_DECISION),
        "changed" to JsonObject(s1021Changed),
        "added" to JsonObject(emptyMap())))

    private val pinS1020 = "d761e098c3121acdb43e9732c78764a61c46d0f1006a05a83bc635681bc2c75c"
    private val rawS1020 by lazy {
        (rawS1021.toString(Charsets.UTF_8).substringBeforeLast(",\n    {\n      \"id\": \"S10-21\"") + "\n  ]\n}\n")
            .toByteArray().also { assertEquals(pinS1020, PostS6ApprovedDelta.sha(it)) }
    }
    private val jsonS1020 by lazy { Json.parseToJsonElement(rawS1020.toString(Charsets.UTF_8)).jsonObject }
    private val ledgerS1020 by lazy {
        val (found, ledger) = PostS6ApprovedDelta.parse(rawS1020, inventory, s64b, pinS1020)
        assertEquals(emptyList<String>(), found)
        checkNotNull(ledger)
    }

    /**
     * `krx/post_s6/s1021_parent_lines.json`: for each path this unit changed, the line ranges that differ from its parent and
     * the lines they held there, last range first (zero-based, half-open ranges of the current UTF-8 source lines). The restored
     * bytes are checked against the unit's `from`, so the resource vouches for nothing by itself.
     */
    private val s1021ParentLines by lazy {
        val stream = checkNotNull(javaClass.getResourceAsStream("/krx/post_s6/s1021_parent_lines.json")) { "premise: the parent lines exist" }
        val json = stream.use { Json.parseToJsonElement(it.readBytes().toString(Charsets.UTF_8)).jsonObject }
        assertEquals(setOf("schema", "parent", "files"), json.keys)
        assertEquals(JsonPrimitive(1), json["schema"])
        assertEquals(PostS6ApprovedDelta.S1021_PARENT, json.str("parent"))
        json.getValue("files").jsonObject.mapValues { (_, edits) ->
            edits.jsonArray.map { edit ->
                val (start, end, lines) = edit.jsonArray
                Triple(start.jsonPrimitive.content.toInt(), end.jsonPrimitive.content.toInt(), lines.jsonArray.map { it.jsonPrimitive.content })
            }
        }
    }

    /** Reconstruct S10-20 from the checkout: restore each changed file's lines at 996f091d. */
    private val sourcesS1020 by lazy {
        val files = sourcesS1021.toMutableMap()
        assertEquals("S10-21 premise: parent lines for exactly the changed paths", s1021Changed.keys, s1021ParentLines.keys)
        for ((path, entry) in s1021Changed) {
            val bytes = files.getValue(path)
            assertEquals(path, entry.str("to"), PostS6ApprovedDelta.sha(bytes))
            files[path] = bytes.restoreLines {
                for ((start, end, original) in s1021ParentLines.getValue(path)) replaceLines(start, end, *original.toTypedArray())
            }.also { assertEquals(path, entry.str("from"), PostS6ApprovedDelta.sha(it)) }
        }
        assertEquals(emptyList<String>(), PostS6ApprovedDelta.actualErrors(ledgerS1020, files))
        files
    }

    @Test fun S1021_F01_exactManifestLedgerAndSources() {
        val raw = rawS1021
        val latest = jsonS1021
        assertEquals(jsonS1020.with("units", JsonArray(jsonS1020.getValue("units").jsonArray + expectedS1021)), latest)
        assertEquals(pinS1021, PostS6ApprovedDelta.sha(raw))

        val before = ledgerS1020
        val ledger = ledgerS1021
        val from = s1021Changed.mapValues { it.value.str("from") }
        val to = s1021Changed.mapValues { it.value.str("to") }
        assertEquals("S10-21 premise: 3 changed paths, one core row each", 3, s1021Cores.map { it.path }.toSet().size)
        val firstLinks = from.filterKeys { it !in before.original }
        assertEquals("S10-21 premise: only the sign-out attempt is changed for the first time since the freeze", setOf(s1021Attempt), firstLinks.keys)
        assertEquals("S10-21 premise: the sign-out attempt starts from its S64b product base", productBase.getValue(s1021Attempt), from.getValue(s1021Attempt))
        assertFalse("S10-21 premise: the sign-out attempt was never changed or added before", s1021Attempt in before.final)
        for ((path, hash) in from - firstLinks.keys) assertEquals("S10-21 premise: $path continues from its last link", hash, before.final[path])
        assertEquals(before.original + firstLinks, ledger.original)
        assertEquals(before.final + to, ledger.final)
        assertEquals(before.lastFrom + from, ledger.lastFrom)
        assertEquals(before.changed + firstLinks.keys, ledger.changed)
        assertEquals(before.added, ledger.added)
        assertTrue("S10-21 premise: no path's last link was a pinned addition", from.keys.none { it in before.lastAddedKrx })
        assertEquals("S10-21: no path carries a pinned addition", before.lastAddedKrx, ledger.lastAddedKrx)

        fun forbidden(path: String) = path in PostS6ApprovedDelta.FORBIDDEN_PATHS || PostS6ApprovedDelta.FORBIDDEN_PREFIXES.any { path.startsWith(it) }
        for (core in s1021Cores) {
            assertTrue("S10-21 premise: a forbidden S6 surface: ${core.path}", forbidden(core.path))
            assertFalse("${core.path}: an excepted path's parent is not on the KRX-free list", core.from in PostS6ApprovedDelta.NO_KRX_REVIEWED)
        }
        val cores = PostS6ApprovedDelta.CORE_EXCEPTIONS.filter { it.unitId == "S10-21" }
        assertEquals("S10-21: one core exception per forbidden change", s1021Cores.size, cores.size)
        assertEquals(
            s1021Cores.associate { it.path to listOf(PostS6ApprovedDelta.S1021_PARENT, PostS6ApprovedDelta.S1021_DECISION, it.from, it.to, it.krx) },
            cores.associate { it.path to listOf(it.sourceParent, it.approvalRecordSha256, it.from, it.to, it.krxLinesSha256) })
        assertTrue("S10-21: no path exception", PostS6ApprovedDelta.ADDED_EXCEPTIONS.none { it.unitId == "S10-21" })

        val actual = sourcesS1021
        assertEquals(emptyList<String>(), PostS6ApprovedDelta.actualErrors(ledger, actual))
        val parents = sourcesS1020
        assertEquals(actual.keys, parents.keys)
        fun text(files: Map<String, ByteArray>, path: String) = files.getValue(path).toString(Charsets.UTF_8)
        for (core in s1021Cores) {
            assertEquals(core.path, core.to, PostS6ApprovedDelta.sha(actual.getValue(core.path)))
            assertEquals(core.path, core.from, PostS6ApprovedDelta.sha(parents.getValue(core.path)))
            assertEquals(core.path, core.krx, PostS6ApprovedDelta.krxLinesSha256(text(actual, core.path)))
            assertEquals("S10-21: ${core.path} keeps its parent's KRX lines", core.krx, PostS6ApprovedDelta.krxLinesSha256(text(parents, core.path)))
        }
        assertEquals("S10-21: a history path at its final bytes goes back to its history hash",
            ledger.original.filterKeys { it in s1021Changed }.mapNotNull { (path, hash) -> hash?.let { path to it } }.toMap(),
            PostS6ApprovedDelta.project(to, ledger))
    }

    @Test fun S1021_F02_pinFailsFirstForEveryChangedTail() {
        val text = rawS1021.toString(Charsets.UTF_8)
        val pin = pinS1021
        assertEquals(emptyList<String>(), errorsRaw(text, pin))
        val start = text.lastIndexOf("\"id\": \"S10-21\"")
        assertTrue(start >= 0)
        val prefix = text.take(start)
        val tail = text.drop(start)
        val fields = listOf("S10-21", PostS6ApprovedDelta.S1021_PARENT, PostS6ApprovedDelta.S1021_DECISION) +
            s1021Changed.keys + s1021Changed.values.flatMap { listOf(it.str("from"), it.str("to")) }
        for (field in fields) {
            assertTrue(field, field in tail)
            assertEquals(field, "approval-pin", errorsRaw(prefix + tail.replace(field, someHash), pin).firstOrNull())
        }
        assertEquals(listOf("approval-pin"), errorsRaw(text + " ", pin))
    }

    @Test fun S1021_F03_withoutTheFilePinEachFieldStillBindsItsException() {
        val text = rawS1021.toString(Charsets.UTF_8)
        assertEquals(emptyList<String>(), errorsRaw(text))
        val start = text.lastIndexOf("\"id\": \"S10-21\"")
        assertTrue(start >= 0)
        val prefix = text.take(start)
        val tail = text.drop(start)
        fun edited(label: String, old: String, new: String): List<String> {
            assertEquals("S10-21 premise: $label occurs once in the unit", 2, tail.split(old).size)
            return errorsRaw(prefix + tail.replace(old, new))
        }
        for ((label, edit) in listOf(
            "unit" to ("\"id\": \"S10-21\"" to "\"id\": \"S10-21-probe\""),
            "parent" to (PostS6ApprovedDelta.S1021_PARENT to "0".repeat(39) + "1"),
            "approval" to (PostS6ApprovedDelta.S1021_DECISION to someHash)
        )) {
            val errors = edited(label, edit.first, edit.second)
            for (core in s1021Cores) assertTrue("S10-21: a different $label is not excepted for ${core.path}", "forbidden ${core.path}" in errors)
        }
        fun moved(path: String) = path.removeSuffix(".kt") + "Probe.kt"
        for (core in s1021Cores) {
            for ((label, old) in listOf("from" to core.from, "to" to core.to)) {
                val errors = edited("${core.path} $label", old, someHash)
                assertTrue("S10-21: a different $label is not excepted for ${core.path}, got $errors", "forbidden ${core.path}" in errors)
            }
            val errors = edited("${core.path} path", "\"${core.path}\"", "\"${moved(core.path)}\"")
            assertTrue("S10-21: the exception does not follow ${core.path} to another path, got $errors",
                "krx-before-unreviewed ${moved(core.path)}" in errors)
        }
    }

    @Test fun S1021_F04_contaminatedSourcesAreRejectedAndStayVisible() {
        val actual = sourcesS1021
        val ledger = ledgerS1021
        assertEquals(emptyList<String>(), PostS6ApprovedDelta.actualErrors(ledger, actual))
        for (core in s1021Cores) {
            val path = core.path
            val bytes = actual.getValue(path) + "\nprivate const val S1021_PROBE = \"krx\"\n".toByteArray()
            assertEquals(path, listOf("actual-hash $path", "core-krx-lines $path"), PostS6ApprovedDelta.actualErrors(ledger, actual + (path to bytes)))
            val hash = PostS6ApprovedDelta.sha(bytes)
            assertEquals(path, mapOf(path to hash), PostS6ApprovedDelta.project(mapOf(path to hash), ledger))
        }
    }

    @Test fun S1021_F05_thePinnedLinesFollowTheExactLastLink() {
        val ledger = ledgerS1021
        val actual = sourcesS1021
        val krx = Regex("(?i)krx")
        fun namesKrx(path: String) = krx.containsMatchIn(PostS6ApprovedDelta.codeAndStrings(actual.getValue(path).toString(Charsets.UTF_8)))
        for (core in s1021Cores) {
            val comment = actual.getValue(core.path) + "\n// krx\n".toByteArray()
            assertEquals("S10-21: a KRX word in a comment only: ${core.path}", listOf("actual-hash ${core.path}"),
                PostS6ApprovedDelta.actualErrors(ledger, actual + (core.path to comment)))
        }
        // Without this unit's exact from/to pair no rule vouches for a core path's KRX lines.
        for (core in s1021Cores) {
            val otherFrom = PostS6ApprovedDelta.Ledger(ledger.original, ledger.final, ledger.lastFrom + (core.path to someHash), ledger.lastAddedKrx)
            assertEquals("S10-21: the pin binds through the exact last link only: ${core.path}",
                if (namesKrx(core.path)) listOf("krx-reference ${core.path}") else emptyList(),
                PostS6ApprovedDelta.actualErrors(otherFrom, actual))
        }
        assertEquals("S10-21 premise: the binder alone names no KRX outside comments, so its pinned lines are the empty text",
            listOf(base + "data/entitlements/AuthAccessBinder.kt"),
            s1021Cores.filter { !namesKrx(it.path) && it.krx == PostS6ApprovedDelta.sha(ByteArray(0)) }.map { it.path })
    }

    // S10-22 is the UI polish r1's first commit (units 1 and 2: exchange logos, the alert threshold stepper, the first screen,
    // the rates header and the fullscreen table; S6 scope decision R4c/S10/s10_9/release_review/decision_s1022_s6_scope.r4.md). 0 changes touch forbidden S6 surfaces.
    // 29 changes lie outside the forbidden scope and start from reviewed bytes whose comment-free text names no KRX; 4 of them
    // are first changes since the freeze. 3 paths are added outside the forbidden scope, naming no KRX outside comments.
    private val s1022Reviewed get() = mapOf<String, JsonObject>(
        base + "data/free/FreeSnapshotScheduler.kt" to changedEntry(
            "1282d73651c58e8397f60bf0d80aa9cb01f49ac3ad39c7a4509f6a6a4f94ad73",
            "8ceed37a179f1c41f58519ee79c916ed256e238ebc5506debe5d00aaf472c0a0"),
        base + "domain/model/Exchange.kt" to changedEntry(
            "c24c3ca38173e8fb39aeb7740206ca5b7e680bdcd3e942ba5a3b0dfaed3b724a",
            "b901ed65f20853650b4e9a6146396770de1fd9316219143674c6af7150fce5a7"),
        base + "ui/alert/BankAlertEditor.kt" to changedEntry(
            "84b0c31bdbb3103457329a437b13d36d892dbcc60224bc0fd7d2b532e97b83c3",
            "6afac745ffc2b94bfe566aaf2ab4cce5fab99264ab245a632ed3f74ad0a6a681"),
        base + "ui/alert/BankAlertEditorFields.kt" to changedEntry(
            "b48e48328c69942c070060a4d8a9d883111c34fa52af0c3ac156909908c1d3f9",
            "b6e57dc5d699e76e4b5d80bffe6db66cbd3f8e3608767b9f6577655d394fe82a"),
        base + "ui/alert/ComparisonAlertEditorSheet.kt" to changedEntry(
            "debcd3d6010c015af92f007dc47806f16d602f979e7509c95455164a603faca2",
            "5b6ef95fc7e15e41ac846d579a14770c9d592ba01dbdaf2e5df792bb9368c510"),
        base + "ui/alert/ComparisonAlertHistorySheet.kt" to changedEntry(
            "e62bffeafe43d58898109c0fbcbf47e618da83d3518e629ee59be863add1b9b9",
            "75e88450879ed1147a3ad6fdc0f76164c4c95917b54a6b8c7a02c474474fc0eb"),
        base + "ui/alert/ComparisonAlertSection.kt" to changedEntry(
            "b56f116bc5f9577531ad33fde3ea913854e681af221000e793eebe77bf0e3323",
            "7d8c290750dafca78fb7892e015546fc3728bf89c7c2d517742cc232a971cedd"),
        base + "ui/alert/SourceAlertDraftRules.kt" to changedEntry(
            "bbfecea42956210adbc86827707fabcd6bd6db4330cc81efb506cf3d6bf0062f",
            "8cb6045a7b08ff8f389d533ad97eab0867c844b77c66749d2c07296238ac7df3"),
        base + "ui/alert/SourceAlertEditor.kt" to changedEntry(
            "6d89e5a1be45da7921210cd2da1ea668a18d0dab881db9fea9ae719168e95dae",
            "81f724fd23856dd6d84ac67ff0dc845782621ab554771e388c1dabb888cf1400"),
        base + "ui/alert/SourceAlertEditorSheet.kt" to changedEntry(
            "4ef62dc34bd50148a89e35f49b6812b6dcc04dc8b0db0653c5ad5e86e603afbe",
            "1ccce0ac4c4b0625f91fda7782f7d3cb74b52ff655026bfe57c45b40acd04b3f"),
        base + "ui/alert/SourceAlertSection.kt" to changedEntry(
            "a930e7b0a178886735669e7694fb6f4d0638aab52cf6b2b2f499296c5680a518",
            "9233a7446b158944afb156aa599c789f923bbbbccf01569615507b532d07b42a"),
        base + "ui/alert/SourceHistorySheet.kt" to changedEntry(
            "40bd6d148a5f1c62a67abea6253b6e77bf94d02f5fef84a7f2d4f9390756f281",
            "95a59a53d4b6d09410da4b413ec82c30fcdf7a7679b51a982502d86bc9803abd"),
        base + "ui/free/FreeNewsTab.kt" to changedEntry(
            "05000f9728a59db2cbe2f3d8e1e7fe10c710ec158e76b3fc9096445ba2c0bff3",
            "372fa21e47e75443d84cc20fb2d90b81a0db23ca4ce87629f9c300448c3f5542"),
        base + "ui/free/FreeSnapshotRoute.kt" to changedEntry(
            "50837949e8310efa8103b7ae085d5b233eba50b696a1521eb8c3b68dcae0fb8c",
            "296eea13245bead6497602a3085282058776d8e86d0a4a028238ea6fd09903cf"),
        base + "ui/free/FreeSnapshotScreen.kt" to changedEntry(
            "56897ea9ee73cd8b0f024c4dc84de65f891253601151a54b3d5532592e011540",
            "756e9bf01e27d2d8785891219df8f4bdc04b4bfb9471c411fe9da251d555487c"),
        base + "ui/free/FreeSnapshotUiState.kt" to changedEntry(
            "39c5d0fc3262cfeef349ca857c46ab5ac931cff3505ce56cb4763fa447d92543",
            "00469b023341326066597d454b65aba253bac5e9bdeb0480959d5bfb73ac237c"),
        base + "ui/free/FreeSnapshotViewModel.kt" to changedEntry(
            "7464569f35eb2f4b7d1066651e8224084fae1711fe3f22a89edd82901b3ddc88",
            "5e6b8b519aa69a6633a44d3f8890d67fe9993732392975c59d697bb99256bce3"),
        base + "ui/free/FreeSourceAlertPreviewSheet.kt" to changedEntry(
            "819580efbd4e220730cd988cc8c7031e3a2815b58f1eee25bdbc632072950420",
            "81b6490b07102c1020a7c3e6f33ddf73f60d4b37548081e1972525fe5c029189"),
        base + "ui/premium/PremiumTopicConsumer.kt" to changedEntry(
            "5c23277a9c093ecfb5edfe7ee7964e7d7a460ba7c4e5af2f76150fe515f3a9fa",
            "79e4bdfbb383da56e36f3a363a537e03cfa30d333b2c948a4b1cf2053455d2e8"),
        base + "ui/premium/PremiumTopicPresenter.kt" to changedEntry(
            "68680ded6837eaf057573f4ac8ec4c1795eeeba2ad55bfca549ebbb0dd3e1781",
            "f86730a10541d2dac388056e95b1402a465f379ea2013fc46ad9688ebddb044d"),
        base + "ui/premium/PremiumTopicUiState.kt" to changedEntry(
            "64c424571a3669e6c8a5e7c9a6241831c04cbedc17b947cce9cb9fb18b66d44e",
            "13057667519618504520b336c0c0fb5cf835256e72bbe356b3dcb9b970b4c94c"),
        base + "ui/premium/view/PremiumTopicRoute.kt" to changedEntry(
            "5b40e6094ce9f7f2980cefd11eee9f544380fb0fa3db3fc38d0d7be69437a7d0",
            "c262599a18ba3de7a04360ef645741ea09b0a7d46dd4090c52a600711cad1558"),
        base + "ui/premium/view/PremiumTopicScreen.kt" to changedEntry(
            "1007c309541f92a1ca978044d096dae0b3dced2187a264414fac559b4bde1e12",
            "7654bc0d60adfa61ec0354271ab3dcdccb88fd03afda5a3a4d8e17dcc649214f"),
        base + "ui/premium/view/PremiumTopicTags.kt" to changedEntry(
            "1462b6f4c313c1f5c82c6ed742ca34d88ea168df2697a83d45419358c3f918aa",
            "0cbda46455410eb57d80d7470f6fd5f8653b23ca505a7960d5136aad14d7e22d"),
        base + "ui/rates/view/RateBarRow.kt" to changedEntry(
            "ab04aaf9a2f2ba27fa5bffa9ed471c682b3243a1ceef0d2b6c1959d5bac69aa6",
            "2cd0304a21afe415ad8c720d89812dd5869f940cec4b6b6899d32f2a9ae03edd"),
        base + "ui/rates/view/RateRowCustomizeSheet.kt" to changedEntry(
            "64a3bd0365266a70e6b0b515c8adf814f1a8cc1ad80fac70bd79bc980b4bfd4e",
            "a26df17dcb69e88ec1e3e7fe14657496f663e1e0ff6cf87fbb7a8999d3bd4316"),
        base + "ui/screen/NewsDetailOverlay.kt" to changedEntry(
            "ff594943fadadae6239df47f6c108cf99c0bd31df1b6a83e715f26720d74aa68",
            "4e83035d8e5b5b8355e44813a52849ac1d8c1ca8458b514d0cc7bcccb4452a1c"),
        base + "ui/screen/NewsTabContent.kt" to changedEntry(
            "d5db71291df29385f4a87844ea36fa4ff1651a0b5c3f891a0fe2889c4228fb06",
            "550caa6ce6a08911af60b05d141231242231b0c389a01318ab7a8f6239c45ad0"),
        base + "ui/viewmodel/NewsViewModel.kt" to changedEntry(
            "6bd706bfff9b47ff24ce7b75e5766fa44174fea6eec74e9e7b8ab4a76ac55018",
            "80549366a8d37041949f55304bee6dc4b9a83a546c8ec7021cd51e6ea8fef60b"))
    private val s1022Added get() = mapOf<String, String>(
        base + "ui/alert/ThresholdStep.kt" to "273d112611445c0551e3668630eb0e5a612750b47fc9bbb4853bd560889fec5f",
        base + "ui/components/SourceIcon.kt" to "d78e088388acdd96149d45a81907b9fedc0f8824042e838c0c762c4702075470",
        base + "ui/rates/view/RateTableHeader.kt" to "a9432e2d65c6acfad6a24bde3669035a53123856946ae3e0fbc7699328656988")
    private val s1022FirstLinks = setOf(
        base + "domain/model/Exchange.kt",
        base + "ui/premium/view/PremiumTopicTags.kt",
        base + "ui/rates/view/RateRowCustomizeSheet.kt",
        base + "ui/viewmodel/NewsViewModel.kt")
    private val expectedS1022 get() = JsonObject(mapOf(
        "id" to JsonPrimitive("S10-22"),
        "source_parent" to JsonPrimitive(PostS6ApprovedDelta.S1022_PARENT),
        "approval_record_sha256" to JsonPrimitive(PostS6ApprovedDelta.S1022_DECISION),
        "changed" to JsonObject(s1022Reviewed),
        "added" to JsonObject(s1022Added.mapValues { JsonPrimitive(it.value) })))

    private val pinS1021 = "ea45900fcd139f83dc714bf90e4e7639caee105377ccbcb9538cd7b47770a8b9"
    private val rawS1021 by lazy {
        (rawS1022.toString(Charsets.UTF_8).substringBeforeLast(",\n    {\n      \"id\": \"S10-22\"") + "\n  ]\n}\n")
            .toByteArray().also { assertEquals(pinS1021, PostS6ApprovedDelta.sha(it)) }
    }
    private val jsonS1021 by lazy { Json.parseToJsonElement(rawS1021.toString(Charsets.UTF_8)).jsonObject }
    private val ledgerS1021 by lazy {
        val (found, ledger) = PostS6ApprovedDelta.parse(rawS1021, inventory, s64b, pinS1021)
        assertEquals(emptyList<String>(), found)
        checkNotNull(ledger)
    }

    /**
     * `krx/post_s6/s1022_parent_lines.json`: for each path this unit changed, the line ranges that differ from its parent and
     * the lines they held there, last range first (zero-based, half-open ranges of the current UTF-8 source lines). The restored
     * bytes are checked against the unit's `from`, so the resource vouches for nothing by itself.
     */
    private val s1022ParentLines by lazy {
        val stream = checkNotNull(javaClass.getResourceAsStream("/krx/post_s6/s1022_parent_lines.json")) { "premise: the parent lines exist" }
        val json = stream.use { Json.parseToJsonElement(it.readBytes().toString(Charsets.UTF_8)).jsonObject }
        assertEquals(setOf("schema", "parent", "files"), json.keys)
        assertEquals(JsonPrimitive(1), json["schema"])
        assertEquals(PostS6ApprovedDelta.S1022_PARENT, json.str("parent"))
        json.getValue("files").jsonObject.mapValues { (_, edits) ->
            edits.jsonArray.map { edit ->
                val (start, end, lines) = edit.jsonArray
                Triple(start.jsonPrimitive.content.toInt(), end.jsonPrimitive.content.toInt(), lines.jsonArray.map { it.jsonPrimitive.content })
            }
        }
    }

    /** Reconstruct S10-21 from the checkout: drop this unit's additions and restore each changed file's lines at 06201a50. */
    private val sourcesS1021 by lazy {
        val files = sourcesS1022.toMutableMap()
        for ((path, hash) in s1022Added) assertEquals(path, hash, PostS6ApprovedDelta.sha(checkNotNull(files.remove(path)) { "missing $path" }))
        assertEquals("S10-22 premise: parent lines for exactly the changed paths", s1022Reviewed.keys, s1022ParentLines.keys)
        for ((path, entry) in s1022Reviewed) {
            val bytes = files.getValue(path)
            assertEquals(path, entry.str("to"), PostS6ApprovedDelta.sha(bytes))
            files[path] = bytes.restoreLines {
                for ((start, end, original) in s1022ParentLines.getValue(path)) replaceLines(start, end, *original.toTypedArray())
            }.also { assertEquals(path, entry.str("from"), PostS6ApprovedDelta.sha(it)) }
        }
        assertEquals(emptyList<String>(), PostS6ApprovedDelta.actualErrors(ledgerS1021, files))
        files
    }

    private fun s1022NamesKrx(bytes: ByteArray) =
        Regex("(?i)krx").containsMatchIn(PostS6ApprovedDelta.codeAndStrings(bytes.toString(Charsets.UTF_8)))

    @Test fun S1022_F01_exactManifestLedgerAndSources() {
        val raw = rawS1022
        val latest = jsonS1022
        assertEquals(jsonS1021.with("units", JsonArray(jsonS1021.getValue("units").jsonArray + expectedS1022)), latest)
        assertEquals(pinS1022, PostS6ApprovedDelta.sha(raw))

        val before = ledgerS1021
        val ledger = ledgerS1022
        val from = s1022Reviewed.mapValues { it.value.str("from") }
        val to = s1022Reviewed.mapValues { it.value.str("to") }
        assertEquals("S10-22 premise: 29 changed paths and 3 added ones", listOf(29, 3), listOf(s1022Reviewed.size, s1022Added.size))
        assertTrue("S10-22 premise: no path both changed and added", (s1022Reviewed.keys intersect s1022Added.keys).isEmpty())
        val firstLinks = from.filterKeys { it !in before.original }
        assertEquals("S10-22 premise: the paths changed for the first time since the freeze", s1022FirstLinks, firstLinks.keys)
        for ((path, hash) in firstLinks) {
            assertEquals("S10-22 premise: $path starts from its S64b product base", productBase.getValue(path), hash)
            assertFalse("S10-22 premise: $path was never changed or added before", path in before.final)
        }
        for ((path, hash) in from - firstLinks.keys) assertEquals("S10-22 premise: $path continues from its last link", hash, before.final[path])
        for (path in s1022Added.keys) {
            assertFalse("S10-22 premise: $path did not exist at the freeze", path in productBase)
            assertFalse("S10-22 premise: $path was never changed or added before", path in before.final)
        }
        val addedNull: Map<String, String?> = s1022Added.mapValues { null }
        assertEquals(before.original + firstLinks + addedNull, ledger.original)
        assertEquals(before.final + to + s1022Added, ledger.final)
        assertEquals(before.lastFrom + from + addedNull, ledger.lastFrom)
        assertEquals(before.changed + firstLinks.keys, ledger.changed)
        assertEquals(before.added + s1022Added.keys, ledger.added)
        assertTrue("S10-22 premise: no changed path's last link was a pinned addition", from.keys.none { it in before.lastAddedKrx })
        assertEquals("S10-22: no path carries a pinned addition", before.lastAddedKrx, ledger.lastAddedKrx)

        fun forbidden(path: String) = path in PostS6ApprovedDelta.FORBIDDEN_PATHS || PostS6ApprovedDelta.FORBIDDEN_PREFIXES.any { path.startsWith(it) }
        for ((path, entry) in s1022Reviewed) {
            assertFalse("S10-22 premise: outside the forbidden scope: $path", forbidden(path))
            assertTrue("$path: the bytes before S10-22 are reviewed KRX-free", entry.str("from") in PostS6ApprovedDelta.NO_KRX_REVIEWED)
        }
        for (path in s1022Added.keys) assertFalse("S10-22 premise: outside the forbidden scope: $path", forbidden(path))
        assertTrue("S10-22: no core exception", PostS6ApprovedDelta.CORE_EXCEPTIONS.none { it.unitId == "S10-22" })
        assertTrue("S10-22: no path exception", PostS6ApprovedDelta.ADDED_EXCEPTIONS.none { it.unitId == "S10-22" })

        val actual = sourcesS1022
        assertEquals(emptyList<String>(), PostS6ApprovedDelta.actualErrors(ledger, actual))
        val parents = sourcesS1021
        assertEquals(actual.keys - s1022Added.keys, parents.keys)
        for (path in s1022Reviewed.keys) {
            assertFalse("S10-22: $path named no KRX outside comments", s1022NamesKrx(parents.getValue(path)))
            assertFalse("S10-22: $path names no KRX outside comments", s1022NamesKrx(actual.getValue(path)))
        }
        for (path in s1022Added.keys) assertFalse("S10-22: added $path names no KRX outside comments", s1022NamesKrx(actual.getValue(path)))
        assertEquals("S10-22: a history path at its final bytes goes back to its history hash; an added path is dropped",
            ledger.original.filterKeys { it in s1022Reviewed || it in s1022Added }
                .mapNotNull { (path, hash) -> hash?.let { path to it } }.toMap(),
            PostS6ApprovedDelta.project(to + s1022Added, ledger))
    }

    @Test fun S1022_F02_pinFailsFirstForEveryChangedTail() {
        val text = rawS1022.toString(Charsets.UTF_8)
        val pin = pinS1022
        assertEquals(emptyList<String>(), errorsRaw(text, pin))
        val start = text.lastIndexOf("\"id\": \"S10-22\"")
        assertTrue(start >= 0)
        val prefix = text.take(start)
        val tail = text.drop(start)
        val fields = listOf("S10-22", PostS6ApprovedDelta.S1022_PARENT, PostS6ApprovedDelta.S1022_DECISION) +
            s1022Reviewed.keys + s1022Reviewed.values.flatMap { listOf(it.str("from"), it.str("to")) } + s1022Added.keys + s1022Added.values
        for (field in fields) {
            assertTrue(field, field in tail)
            assertEquals(field, "approval-pin", errorsRaw(prefix + tail.replace(field, someHash), pin).firstOrNull())
        }
        assertEquals(listOf("approval-pin"), errorsRaw(text + " ", pin))
    }

    @Test fun S1022_F03_withoutTheFilePinEachChangeStillNeedsItsReviewedLastLink() {
        val text = rawS1022.toString(Charsets.UTF_8)
        assertEquals(emptyList<String>(), errorsRaw(text))
        val start = text.lastIndexOf("\"id\": \"S10-22\"")
        assertTrue(start >= 0)
        val prefix = text.take(start)
        val tail = text.drop(start)
        fun edited(label: String, old: String, new: String): List<String> {
            assertEquals("S10-22 premise: $label occurs once in the unit", 2, tail.split(old).size)
            return errorsRaw(prefix + tail.replace(old, new))
        }
        for ((path, entry) in s1022Reviewed) {
            val errors = edited("$path from", entry.str("from"), someHash)
            assertTrue("S10-22: $path must continue from its last link, got $errors", "from $path" in errors)
            assertTrue("S10-22: $path may not start from unreviewed bytes, got $errors", "krx-before-unreviewed $path" in errors)
        }
        // With no forbidden path the unit carries no exception: its id, parent, record and added hashes are bound by the file pin
        // alone, and the added bytes by the actual sources (F04).
        for ((label, edit) in listOf(
            "unit" to ("\"id\": \"S10-22\"" to "\"id\": \"S10-22-probe\""),
            "parent" to (PostS6ApprovedDelta.S1022_PARENT to "0".repeat(39) + "1"),
            "approval" to (PostS6ApprovedDelta.S1022_DECISION to someHash)
        ) + s1022Added.map { (path, hash) -> "$path hash" to (hash to someHash) }) {
            assertEquals("S10-22: a different $label alone is caught by the pin only", emptyList<String>(), edited(label, edit.first, edit.second))
        }
    }

    @Test fun S1022_F04_contaminatedSourcesAreRejectedAndStayVisible() {
        val actual = sourcesS1022
        val ledger = ledgerS1022
        assertEquals(emptyList<String>(), PostS6ApprovedDelta.actualErrors(ledger, actual))
        for (path in s1022Reviewed.keys + s1022Added.keys) {
            val bytes = actual.getValue(path) + "\nprivate const val S1022_PROBE = \"krx\"\n".toByteArray()
            assertEquals(path, listOf("actual-hash $path", "krx-reference $path"), PostS6ApprovedDelta.actualErrors(ledger, actual + (path to bytes)))
            val comment = actual.getValue(path) + "\n// krx\n".toByteArray()
            assertEquals("S10-22: a KRX word in a comment only: $path", listOf("actual-hash $path"),
                PostS6ApprovedDelta.actualErrors(ledger, actual + (path to comment)))
            val hash = PostS6ApprovedDelta.sha(bytes)
            assertEquals(path, mapOf(path to hash), PostS6ApprovedDelta.project(mapOf(path to hash), ledger))
        }
    }

    // S10-23 is the UI polish r1's second commit (unit 3: the graph — its switches, period bar, band, double-tap glide and
    // fullscreen; S6 scope decision R4c/S10/s10_9/release_review/decision_s1023_s6_scope.r1.md). 0 changes touch forbidden S6 surfaces.
    // 11 changes lie outside the forbidden scope and start from reviewed bytes whose comment-free text names no KRX; 7 of them
    // are first changes since the freeze. 3 paths are added outside the forbidden scope, naming no KRX outside comments.
    private val s1023Reviewed get() = mapOf<String, JsonObject>(
        base + "ui/components/PeriodTabBar.kt" to changedEntry(
            "171e9ec8645ea15297a32476a588291b01554d6908ff7887d13e6658363f864a",
            "d40039c1058e82dddceb332acb15fc64517a292155d53a0800e5c31ac910059c"),
        base + "ui/free/FreeSnapshotScreen.kt" to changedEntry(
            "756e9bf01e27d2d8785891219df8f4bdc04b4bfb9471c411fe9da251d555487c",
            "e3aefff9596f5ad468bf655bc3176e2e0a35f1aacc1979672428c3e8ba6d2280"),
        base + "ui/free/FreeSnapshotUiState.kt" to changedEntry(
            "00469b023341326066597d454b65aba253bac5e9bdeb0480959d5bfb73ac237c",
            "9d007d3c888f0e80097fa87be62dfe22badaa5ad3fee6a4e7641fbc58442f8e1"),
        base + "ui/free/FreeSnapshotViewModel.kt" to changedEntry(
            "5e6b8b519aa69a6633a44d3f8890d67fe9993732392975c59d697bb99256bce3",
            "dd687cb0b25fd5500502ea882f1f2e64754cfcc9d7242de3d0be6039b37ef711"),
        base + "ui/graph/GraphChart.kt" to changedEntry(
            "5d6721783c1f021871299fecc394b294180af2e57f59eea83f48b0dd241d2996",
            "05c7ace0765a1ebf34f565921c1fcfd405c78ac4ac190f7c6ba416114ca56a2d"),
        base + "ui/graph/GraphGestures.kt" to changedEntry(
            "8a1531779227daaf2a451aa7b9d5664008b8f56cda03d4f961ee4646c9e39d2c",
            "deb04f4d27fda13bfdc2c9196e10a2ad7955f3cf923fb949cad28314dd2c27c5"),
        base + "ui/graph/GraphProjection.kt" to changedEntry(
            "e3696c5cc180347eca534366e65f88b31b13a08b03bde6b3ae23f0ee3d183395",
            "a7ccf26f25df3378fe6dea1280079833b56d233509e8493272f78b68b44cf273"),
        base + "ui/premium/graph/GraphV2SurfaceOwner.kt" to changedEntry(
            "d245faf487f197088a23b407f9ee4d1df4b6a2e0d294eeb84d83f7fbb8a7a737",
            "66679db5c502e55584bac6c5aaf30128f6b550f7b790ef186353798d85627107"),
        base + "ui/premium/graph/GraphV2ToggleHeader.kt" to changedEntry(
            "6344219cc50c3b4b9c3f62c162955e4b4e7350afa1edae78f7df675499f4e82f",
            "7a23c2017baed828cb0c5c971387396575a65004af2d8bb825bb59b3851cf329"),
        base + "ui/premium/graph/GraphV2UiTags.kt" to changedEntry(
            "71fb1f43d39b109fd52d12f9f96ba64ea5c0a5c57c5be642005419807aadac9d",
            "60d5bf06ceff89a1f9148df4531751b5e8c18f3f002b5e656bfb3ef93ddbcae2"),
        base + "ui/rates/view/RateTableHeader.kt" to changedEntry(
            "a9432e2d65c6acfad6a24bde3669035a53123856946ae3e0fbc7699328656988",
            "00009265e25f5cccfeb97a895a58c4a0c009323e4af95fb1c39e33b4ca3d9646"))
    private val s1023Added get() = mapOf<String, String>(
        base + "ui/graph/GraphGlide.kt" to "3e492d1e62e6d5590232101524e561002ef3cf39a797b99fd40c4c8821e93e42",
        base + "ui/graph/GraphToggleGroups.kt" to "0940bb6e54851366211f3e07f93636aa2ecac2edcd1688979dff45d2ce5ca362",
        base + "ui/graph/GraphToggleRow.kt" to "53eac8a98153c68f5e9c081dec52cd8466208b0b253a3ef70e3fac5088091a3b")
    private val s1023FirstLinks = setOf(
        base + "ui/components/PeriodTabBar.kt",
        base + "ui/graph/GraphChart.kt",
        base + "ui/graph/GraphGestures.kt",
        base + "ui/graph/GraphProjection.kt",
        base + "ui/premium/graph/GraphV2SurfaceOwner.kt",
        base + "ui/premium/graph/GraphV2ToggleHeader.kt",
        base + "ui/premium/graph/GraphV2UiTags.kt")
    private val expectedS1023 get() = JsonObject(mapOf(
        "id" to JsonPrimitive("S10-23"),
        "source_parent" to JsonPrimitive(PostS6ApprovedDelta.S1023_PARENT),
        "approval_record_sha256" to JsonPrimitive(PostS6ApprovedDelta.S1023_DECISION),
        "changed" to JsonObject(s1023Reviewed),
        "added" to JsonObject(s1023Added.mapValues { JsonPrimitive(it.value) })))

    private val pinS1022 = "ef4cf05bd9b9bfae07a84f88b5cc455f21fa9f8a4cda0a642b6b0af96506ce8e"
    private val rawS1022 by lazy {
        (rawS1023.toString(Charsets.UTF_8).substringBeforeLast(",\n    {\n      \"id\": \"S10-23\"") + "\n  ]\n}\n")
            .toByteArray().also { assertEquals(pinS1022, PostS6ApprovedDelta.sha(it)) }
    }
    private val jsonS1022 by lazy { Json.parseToJsonElement(rawS1022.toString(Charsets.UTF_8)).jsonObject }
    private val ledgerS1022 by lazy {
        val (found, ledger) = PostS6ApprovedDelta.parse(rawS1022, inventory, s64b, pinS1022)
        assertEquals(emptyList<String>(), found)
        checkNotNull(ledger)
    }

    /**
     * `krx/post_s6/s1023_parent_lines.json`: for each path this unit changed, the line ranges that differ from its parent and
     * the lines they held there, last range first (zero-based, half-open ranges of the current UTF-8 source lines). The restored
     * bytes are checked against the unit's `from`, so the resource vouches for nothing by itself.
     */
    private val s1023ParentLines by lazy {
        val stream = checkNotNull(javaClass.getResourceAsStream("/krx/post_s6/s1023_parent_lines.json")) { "premise: the parent lines exist" }
        val json = stream.use { Json.parseToJsonElement(it.readBytes().toString(Charsets.UTF_8)).jsonObject }
        assertEquals(setOf("schema", "parent", "files"), json.keys)
        assertEquals(JsonPrimitive(1), json["schema"])
        assertEquals(PostS6ApprovedDelta.S1023_PARENT, json.str("parent"))
        json.getValue("files").jsonObject.mapValues { (_, edits) ->
            edits.jsonArray.map { edit ->
                val (start, end, lines) = edit.jsonArray
                Triple(start.jsonPrimitive.content.toInt(), end.jsonPrimitive.content.toInt(), lines.jsonArray.map { it.jsonPrimitive.content })
            }
        }
    }

    /** Reconstruct S10-22 from the checkout: drop this unit's additions and restore each changed file's lines at f7b74c45. */
    private val sourcesS1022 by lazy {
        val files = sourcesS1023.toMutableMap()
        for ((path, hash) in s1023Added) assertEquals(path, hash, PostS6ApprovedDelta.sha(checkNotNull(files.remove(path)) { "missing $path" }))
        assertEquals("S10-23 premise: parent lines for exactly the changed paths", s1023Reviewed.keys, s1023ParentLines.keys)
        for ((path, entry) in s1023Reviewed) {
            val bytes = files.getValue(path)
            assertEquals(path, entry.str("to"), PostS6ApprovedDelta.sha(bytes))
            files[path] = bytes.restoreLines {
                for ((start, end, original) in s1023ParentLines.getValue(path)) replaceLines(start, end, *original.toTypedArray())
            }.also { assertEquals(path, entry.str("from"), PostS6ApprovedDelta.sha(it)) }
        }
        assertEquals(emptyList<String>(), PostS6ApprovedDelta.actualErrors(ledgerS1022, files))
        files
    }

    private fun s1023NamesKrx(bytes: ByteArray) =
        Regex("(?i)krx").containsMatchIn(PostS6ApprovedDelta.codeAndStrings(bytes.toString(Charsets.UTF_8)))

    @Test fun S1023_F01_exactManifestLedgerAndSources() {
        val raw = rawS1023
        val latest = jsonS1023
        assertEquals(jsonS1022.with("units", JsonArray(jsonS1022.getValue("units").jsonArray + expectedS1023)), latest)
        assertEquals(pinS1023, PostS6ApprovedDelta.sha(raw))

        val before = ledgerS1022
        val ledger = ledgerS1023
        val from = s1023Reviewed.mapValues { it.value.str("from") }
        val to = s1023Reviewed.mapValues { it.value.str("to") }
        assertEquals("S10-23 premise: 11 changed paths and 3 added ones", listOf(11, 3), listOf(s1023Reviewed.size, s1023Added.size))
        assertTrue("S10-23 premise: no path both changed and added", (s1023Reviewed.keys intersect s1023Added.keys).isEmpty())
        val firstLinks = from.filterKeys { it !in before.original }
        assertEquals("S10-23 premise: the paths changed for the first time since the freeze", s1023FirstLinks, firstLinks.keys)
        for ((path, hash) in firstLinks) {
            assertEquals("S10-23 premise: $path starts from its S64b product base", productBase.getValue(path), hash)
            assertFalse("S10-23 premise: $path was never changed or added before", path in before.final)
        }
        for ((path, hash) in from - firstLinks.keys) assertEquals("S10-23 premise: $path continues from its last link", hash, before.final[path])
        for (path in s1023Added.keys) {
            assertFalse("S10-23 premise: $path did not exist at the freeze", path in productBase)
            assertFalse("S10-23 premise: $path was never changed or added before", path in before.final)
        }
        val addedNull: Map<String, String?> = s1023Added.mapValues { null }
        assertEquals(before.original + firstLinks + addedNull, ledger.original)
        assertEquals(before.final + to + s1023Added, ledger.final)
        assertEquals(before.lastFrom + from + addedNull, ledger.lastFrom)
        assertEquals(before.changed + firstLinks.keys, ledger.changed)
        assertEquals(before.added + s1023Added.keys, ledger.added)
        assertTrue("S10-23 premise: no changed path's last link was a pinned addition", from.keys.none { it in before.lastAddedKrx })
        assertEquals("S10-23: no path carries a pinned addition", before.lastAddedKrx, ledger.lastAddedKrx)

        fun forbidden(path: String) = path in PostS6ApprovedDelta.FORBIDDEN_PATHS || PostS6ApprovedDelta.FORBIDDEN_PREFIXES.any { path.startsWith(it) }
        for ((path, entry) in s1023Reviewed) {
            assertFalse("S10-23 premise: outside the forbidden scope: $path", forbidden(path))
            assertTrue("$path: the bytes before S10-23 are reviewed KRX-free", entry.str("from") in PostS6ApprovedDelta.NO_KRX_REVIEWED)
        }
        for (path in s1023Added.keys) assertFalse("S10-23 premise: outside the forbidden scope: $path", forbidden(path))
        assertTrue("S10-23: no core exception", PostS6ApprovedDelta.CORE_EXCEPTIONS.none { it.unitId == "S10-23" })
        assertTrue("S10-23: no path exception", PostS6ApprovedDelta.ADDED_EXCEPTIONS.none { it.unitId == "S10-23" })

        val actual = sourcesS1023
        assertEquals(emptyList<String>(), PostS6ApprovedDelta.actualErrors(ledger, actual))
        val parents = sourcesS1022
        assertEquals(actual.keys - s1023Added.keys, parents.keys)
        for (path in s1023Reviewed.keys) {
            assertFalse("S10-23: $path named no KRX outside comments", s1023NamesKrx(parents.getValue(path)))
            assertFalse("S10-23: $path names no KRX outside comments", s1023NamesKrx(actual.getValue(path)))
        }
        for (path in s1023Added.keys) assertFalse("S10-23: added $path names no KRX outside comments", s1023NamesKrx(actual.getValue(path)))
        assertEquals("S10-23: a history path at its final bytes goes back to its history hash; an added path is dropped",
            ledger.original.filterKeys { it in s1023Reviewed || it in s1023Added }
                .mapNotNull { (path, hash) -> hash?.let { path to it } }.toMap(),
            PostS6ApprovedDelta.project(to + s1023Added, ledger))
    }

    @Test fun S1023_F02_pinFailsFirstForEveryChangedTail() {
        val text = rawS1023.toString(Charsets.UTF_8)
        val pin = pinS1023
        assertEquals(emptyList<String>(), errorsRaw(text, pin))
        val start = text.lastIndexOf("\"id\": \"S10-23\"")
        assertTrue(start >= 0)
        val prefix = text.take(start)
        val tail = text.drop(start)
        val fields = listOf("S10-23", PostS6ApprovedDelta.S1023_PARENT, PostS6ApprovedDelta.S1023_DECISION) +
            s1023Reviewed.keys + s1023Reviewed.values.flatMap { listOf(it.str("from"), it.str("to")) } + s1023Added.keys + s1023Added.values
        for (field in fields) {
            assertTrue(field, field in tail)
            assertEquals(field, "approval-pin", errorsRaw(prefix + tail.replace(field, someHash), pin).firstOrNull())
        }
        assertEquals(listOf("approval-pin"), errorsRaw(text + " ", pin))
    }

    @Test fun S1023_F03_withoutTheFilePinEachChangeStillNeedsItsReviewedLastLink() {
        val text = rawS1023.toString(Charsets.UTF_8)
        assertEquals(emptyList<String>(), errorsRaw(text))
        val start = text.lastIndexOf("\"id\": \"S10-23\"")
        assertTrue(start >= 0)
        val prefix = text.take(start)
        val tail = text.drop(start)
        fun edited(label: String, old: String, new: String): List<String> {
            assertEquals("S10-23 premise: $label occurs once in the unit", 2, tail.split(old).size)
            return errorsRaw(prefix + tail.replace(old, new))
        }
        for ((path, entry) in s1023Reviewed) {
            val errors = edited("$path from", entry.str("from"), someHash)
            assertTrue("S10-23: $path must continue from its last link, got $errors", "from $path" in errors)
            assertTrue("S10-23: $path may not start from unreviewed bytes, got $errors", "krx-before-unreviewed $path" in errors)
        }
        // With no forbidden path the unit carries no exception: its id, parent, record and added hashes are bound by the file pin
        // alone, and the added bytes by the actual sources (F04).
        for ((label, edit) in listOf(
            "unit" to ("\"id\": \"S10-23\"" to "\"id\": \"S10-23-probe\""),
            "parent" to (PostS6ApprovedDelta.S1023_PARENT to "0".repeat(39) + "1"),
            "approval" to (PostS6ApprovedDelta.S1023_DECISION to someHash)
        ) + s1023Added.map { (path, hash) -> "$path hash" to (hash to someHash) }) {
            assertEquals("S10-23: a different $label alone is caught by the pin only", emptyList<String>(), edited(label, edit.first, edit.second))
        }
    }

    @Test fun S1023_F04_contaminatedSourcesAreRejectedAndStayVisible() {
        val actual = sourcesS1023
        val ledger = ledgerS1023
        assertEquals(emptyList<String>(), PostS6ApprovedDelta.actualErrors(ledger, actual))
        for (path in s1023Reviewed.keys + s1023Added.keys) {
            val bytes = actual.getValue(path) + "\nprivate const val S1023_PROBE = \"krx\"\n".toByteArray()
            assertEquals(path, listOf("actual-hash $path", "krx-reference $path"), PostS6ApprovedDelta.actualErrors(ledger, actual + (path to bytes)))
            val comment = actual.getValue(path) + "\n// krx\n".toByteArray()
            assertEquals("S10-23: a KRX word in a comment only: $path", listOf("actual-hash $path"),
                PostS6ApprovedDelta.actualErrors(ledger, actual + (path to comment)))
            val hash = PostS6ApprovedDelta.sha(bytes)
            assertEquals(path, mapOf(path to hash), PostS6ApprovedDelta.project(mapOf(path to hash), ledger))
        }
    }

    // S10-24 is the UI polish r1's third commit (unit 5: payment and terms — the paywall's notices, benefit rows, restore
    // without products and back order, and the app info bank list; S6 scope decision R4c/S10/s10_9/release_review/decision_s1024_s6_scope.r1.md). 0 changes touch forbidden S6
    // surfaces.
    // 2 changes lie outside the forbidden scope and start from reviewed bytes whose comment-free text names no KRX; 0 of them
    // are first changes since the freeze. 0 paths are added outside the forbidden scope, naming no KRX outside comments.
    private val s1024Reviewed get() = mapOf<String, JsonObject>(
        base + "ui/settings/SettingsScreen.kt" to changedEntry(
            "3c6bf44b0fb1b4b57449389a21e282229d4a92f5dcb978f71eaa9c6edbc67627",
            "71a7004a1085906213ceba837cda27331446ece2d1445c9bd1aacb0b0acdf0b1"),
        base + "ui/subscription/PaywallScreen.kt" to changedEntry(
            "22a3e1e2226400e87b4b5e3d399f76ba2f7149c83477579f9b12c8d6b398a63d",
            "33f12c476c5a0cdc896ba5a767f88ceae1d85eb13b3415bcd16ce5c4cb41ffb8"))
    private val s1024Added get() = mapOf<String, String>(
)
    private val s1024FirstLinks = setOf<String>(
)
    private val expectedS1024 get() = JsonObject(mapOf(
        "id" to JsonPrimitive("S10-24"),
        "source_parent" to JsonPrimitive(PostS6ApprovedDelta.S1024_PARENT),
        "approval_record_sha256" to JsonPrimitive(PostS6ApprovedDelta.S1024_DECISION),
        "changed" to JsonObject(s1024Reviewed),
        "added" to JsonObject(s1024Added.mapValues { JsonPrimitive(it.value) })))

    private val pinS1023 = "2fcd5775f3c0e429a93e9bacc9097f7575d2468b50210fa640443f73b79c1177"
    private val rawS1023 by lazy {
        (rawS1024.toString(Charsets.UTF_8).substringBeforeLast(",\n    {\n      \"id\": \"S10-24\"") + "\n  ]\n}\n")
            .toByteArray().also { assertEquals(pinS1023, PostS6ApprovedDelta.sha(it)) }
    }
    private val jsonS1023 by lazy { Json.parseToJsonElement(rawS1023.toString(Charsets.UTF_8)).jsonObject }
    private val ledgerS1023 by lazy {
        val (found, ledger) = PostS6ApprovedDelta.parse(rawS1023, inventory, s64b, pinS1023)
        assertEquals(emptyList<String>(), found)
        checkNotNull(ledger)
    }

    /**
     * `krx/post_s6/s1024_parent_lines.json`: for each path this unit changed, the line ranges that differ from its parent and
     * the lines they held there, last range first (zero-based, half-open ranges of the current UTF-8 source lines). The restored
     * bytes are checked against the unit's `from`, so the resource vouches for nothing by itself.
     */
    private val s1024ParentLines by lazy {
        val stream = checkNotNull(javaClass.getResourceAsStream("/krx/post_s6/s1024_parent_lines.json")) { "premise: the parent lines exist" }
        val json = stream.use { Json.parseToJsonElement(it.readBytes().toString(Charsets.UTF_8)).jsonObject }
        assertEquals(setOf("schema", "parent", "files"), json.keys)
        assertEquals(JsonPrimitive(1), json["schema"])
        assertEquals(PostS6ApprovedDelta.S1024_PARENT, json.str("parent"))
        json.getValue("files").jsonObject.mapValues { (_, edits) ->
            edits.jsonArray.map { edit ->
                val (start, end, lines) = edit.jsonArray
                Triple(start.jsonPrimitive.content.toInt(), end.jsonPrimitive.content.toInt(), lines.jsonArray.map { it.jsonPrimitive.content })
            }
        }
    }

    /** Reconstruct S10-23 from the checkout: drop this unit's additions and restore each changed file's lines at 913b31df. */
    private val sourcesS1023 by lazy {
        val files = sourcesS1024.toMutableMap()
        for ((path, hash) in s1024Added) assertEquals(path, hash, PostS6ApprovedDelta.sha(checkNotNull(files.remove(path)) { "missing $path" }))
        assertEquals("S10-24 premise: parent lines for exactly the changed paths", s1024Reviewed.keys, s1024ParentLines.keys)
        for ((path, entry) in s1024Reviewed) {
            val bytes = files.getValue(path)
            assertEquals(path, entry.str("to"), PostS6ApprovedDelta.sha(bytes))
            files[path] = bytes.restoreLines {
                for ((start, end, original) in s1024ParentLines.getValue(path)) replaceLines(start, end, *original.toTypedArray())
            }.also { assertEquals(path, entry.str("from"), PostS6ApprovedDelta.sha(it)) }
        }
        assertEquals(emptyList<String>(), PostS6ApprovedDelta.actualErrors(ledgerS1023, files))
        files
    }

    private fun s1024NamesKrx(bytes: ByteArray) =
        Regex("(?i)krx").containsMatchIn(PostS6ApprovedDelta.codeAndStrings(bytes.toString(Charsets.UTF_8)))

    @Test fun S1024_F01_exactManifestLedgerAndSources() {
        val raw = rawS1024
        val latest = jsonS1024
        assertEquals(jsonS1023.with("units", JsonArray(jsonS1023.getValue("units").jsonArray + expectedS1024)), latest)
        assertEquals(pinS1024, PostS6ApprovedDelta.sha(raw))

        val before = ledgerS1023
        val ledger = ledgerS1024
        val from = s1024Reviewed.mapValues { it.value.str("from") }
        val to = s1024Reviewed.mapValues { it.value.str("to") }
        assertEquals("S10-24 premise: 2 changed paths and 0 added ones", listOf(2, 0), listOf(s1024Reviewed.size, s1024Added.size))
        assertTrue("S10-24 premise: no path both changed and added", (s1024Reviewed.keys intersect s1024Added.keys).isEmpty())
        val firstLinks = from.filterKeys { it !in before.original }
        assertEquals("S10-24 premise: the paths changed for the first time since the freeze", s1024FirstLinks, firstLinks.keys)
        for ((path, hash) in firstLinks) {
            assertEquals("S10-24 premise: $path starts from its S64b product base", productBase.getValue(path), hash)
            assertFalse("S10-24 premise: $path was never changed or added before", path in before.final)
        }
        for ((path, hash) in from - firstLinks.keys) assertEquals("S10-24 premise: $path continues from its last link", hash, before.final[path])
        for (path in s1024Added.keys) {
            assertFalse("S10-24 premise: $path did not exist at the freeze", path in productBase)
            assertFalse("S10-24 premise: $path was never changed or added before", path in before.final)
        }
        val addedNull: Map<String, String?> = s1024Added.mapValues { null }
        assertEquals(before.original + firstLinks + addedNull, ledger.original)
        assertEquals(before.final + to + s1024Added, ledger.final)
        assertEquals(before.lastFrom + from + addedNull, ledger.lastFrom)
        assertEquals(before.changed + firstLinks.keys, ledger.changed)
        assertEquals(before.added + s1024Added.keys, ledger.added)
        assertTrue("S10-24 premise: no changed path's last link was a pinned addition", from.keys.none { it in before.lastAddedKrx })
        assertEquals("S10-24: no path carries a pinned addition", before.lastAddedKrx, ledger.lastAddedKrx)

        fun forbidden(path: String) = path in PostS6ApprovedDelta.FORBIDDEN_PATHS || PostS6ApprovedDelta.FORBIDDEN_PREFIXES.any { path.startsWith(it) }
        for ((path, entry) in s1024Reviewed) {
            assertFalse("S10-24 premise: outside the forbidden scope: $path", forbidden(path))
            assertTrue("$path: the bytes before S10-24 are reviewed KRX-free", entry.str("from") in PostS6ApprovedDelta.NO_KRX_REVIEWED)
        }
        for (path in s1024Added.keys) assertFalse("S10-24 premise: outside the forbidden scope: $path", forbidden(path))
        assertTrue("S10-24: no core exception", PostS6ApprovedDelta.CORE_EXCEPTIONS.none { it.unitId == "S10-24" })
        assertTrue("S10-24: no path exception", PostS6ApprovedDelta.ADDED_EXCEPTIONS.none { it.unitId == "S10-24" })

        val actual = sourcesS1024
        assertEquals(emptyList<String>(), PostS6ApprovedDelta.actualErrors(ledger, actual))
        val parents = sourcesS1023
        assertEquals(actual.keys - s1024Added.keys, parents.keys)
        for (path in s1024Reviewed.keys) {
            assertFalse("S10-24: $path named no KRX outside comments", s1024NamesKrx(parents.getValue(path)))
            assertFalse("S10-24: $path names no KRX outside comments", s1024NamesKrx(actual.getValue(path)))
        }
        for (path in s1024Added.keys) assertFalse("S10-24: added $path names no KRX outside comments", s1024NamesKrx(actual.getValue(path)))
        assertEquals("S10-24: a history path at its final bytes goes back to its history hash; an added path is dropped",
            ledger.original.filterKeys { it in s1024Reviewed || it in s1024Added }
                .mapNotNull { (path, hash) -> hash?.let { path to it } }.toMap(),
            PostS6ApprovedDelta.project(to + s1024Added, ledger))
    }

    @Test fun S1024_F02_pinFailsFirstForEveryChangedTail() {
        val text = rawS1024.toString(Charsets.UTF_8)
        val pin = pinS1024
        assertEquals(emptyList<String>(), errorsRaw(text, pin))
        val start = text.lastIndexOf("\"id\": \"S10-24\"")
        assertTrue(start >= 0)
        val prefix = text.take(start)
        val tail = text.drop(start)
        val fields = listOf("S10-24", PostS6ApprovedDelta.S1024_PARENT, PostS6ApprovedDelta.S1024_DECISION) +
            s1024Reviewed.keys + s1024Reviewed.values.flatMap { listOf(it.str("from"), it.str("to")) } + s1024Added.keys + s1024Added.values
        for (field in fields) {
            assertTrue(field, field in tail)
            assertEquals(field, "approval-pin", errorsRaw(prefix + tail.replace(field, someHash), pin).firstOrNull())
        }
        assertEquals(listOf("approval-pin"), errorsRaw(text + " ", pin))
    }

    @Test fun S1024_F03_withoutTheFilePinEachChangeStillNeedsItsReviewedLastLink() {
        val text = rawS1024.toString(Charsets.UTF_8)
        assertEquals(emptyList<String>(), errorsRaw(text))
        val start = text.lastIndexOf("\"id\": \"S10-24\"")
        assertTrue(start >= 0)
        val prefix = text.take(start)
        val tail = text.drop(start)
        fun edited(label: String, old: String, new: String): List<String> {
            assertEquals("S10-24 premise: $label occurs once in the unit", 2, tail.split(old).size)
            return errorsRaw(prefix + tail.replace(old, new))
        }
        for ((path, entry) in s1024Reviewed) {
            val errors = edited("$path from", entry.str("from"), someHash)
            assertTrue("S10-24: $path must continue from its last link, got $errors", "from $path" in errors)
            assertTrue("S10-24: $path may not start from unreviewed bytes, got $errors", "krx-before-unreviewed $path" in errors)
        }
        // With no forbidden path the unit carries no exception: its id, parent, record and added hashes are bound by the file pin
        // alone, and the added bytes by the actual sources (F04).
        for ((label, edit) in listOf(
            "unit" to ("\"id\": \"S10-24\"" to "\"id\": \"S10-24-probe\""),
            "parent" to (PostS6ApprovedDelta.S1024_PARENT to "0".repeat(39) + "1"),
            "approval" to (PostS6ApprovedDelta.S1024_DECISION to someHash)
        ) + s1024Added.map { (path, hash) -> "$path hash" to (hash to someHash) }) {
            assertEquals("S10-24: a different $label alone is caught by the pin only", emptyList<String>(), edited(label, edit.first, edit.second))
        }
    }

    @Test fun S1024_F04_contaminatedSourcesAreRejectedAndStayVisible() {
        val actual = sourcesS1024
        val ledger = ledgerS1024
        assertEquals(emptyList<String>(), PostS6ApprovedDelta.actualErrors(ledger, actual))
        for (path in s1024Reviewed.keys + s1024Added.keys) {
            val bytes = actual.getValue(path) + "\nprivate const val S1024_PROBE = \"krx\"\n".toByteArray()
            assertEquals(path, listOf("actual-hash $path", "krx-reference $path"), PostS6ApprovedDelta.actualErrors(ledger, actual + (path to bytes)))
            val comment = actual.getValue(path) + "\n// krx\n".toByteArray()
            assertEquals("S10-24: a KRX word in a comment only: $path", listOf("actual-hash $path"),
                PostS6ApprovedDelta.actualErrors(ledger, actual + (path to comment)))
            val hash = PostS6ApprovedDelta.sha(bytes)
            assertEquals(path, mapOf(path to hash), PostS6ApprovedDelta.project(mapOf(path to hash), ledger))
        }
    }

    // S10-25 is the UI polish r2's first commit (the free header lines, the graph switches, the kimchi and comparison
    // steppers and the settings icon; S6 scope decision R4c/S10/s10_9/release_review/decision_s1025_s6_scope.r1.md). 0 changes touch forbidden S6 surfaces.
    // 6 changes lie outside the forbidden scope and start from reviewed bytes whose comment-free text names no KRX; 0 of them
    // are first changes since the freeze. 0 paths are added outside the forbidden scope, naming no KRX outside comments.
    private val s1025Reviewed get() = mapOf<String, JsonObject>(
        base + "ui/alert/ComparisonAlertDraftRules.kt" to changedEntry(
            "2a61e8830192b77e699d9d0688150154795e3a53fdadf69fbf6e18c23b01c823",
            "f40709c8f1d0c54bc7d80900fe88a35e0aae3726b7890bc8878f839ffffb265c"),
        base + "ui/alert/ComparisonAlertEditorSheet.kt" to changedEntry(
            "5b6ef95fc7e15e41ac846d579a14770c9d592ba01dbdaf2e5df792bb9368c510",
            "d4d936a5c4121d3dc445f9ed872bd63c7ca9d2cffecd78a21c5dbf219dd8f4d7"),
        base + "ui/alert/ThresholdStep.kt" to changedEntry(
            "273d112611445c0551e3668630eb0e5a612750b47fc9bbb4853bd560889fec5f",
            "a240371dffe67a506eeeeb097df7c1f1b5ebc28b3090cc779bb0eacd55cb2c4f"),
        base + "ui/free/FreeSnapshotScreen.kt" to changedEntry(
            "e3aefff9596f5ad468bf655bc3176e2e0a35f1aacc1979672428c3e8ba6d2280",
            "f539935da982fd00366a39db95ab218fc859cc618b6fcb16bea1aeac0142b546"),
        base + "ui/graph/GraphToggleRow.kt" to changedEntry(
            "53eac8a98153c68f5e9c081dec52cd8466208b0b253a3ef70e3fac5088091a3b",
            "3615ad2570d5c3add5d09be2df50ad957ae631aef597ebfeb186064c53356953"),
        base + "ui/premium/view/PremiumTopicScreen.kt" to changedEntry(
            "7654bc0d60adfa61ec0354271ab3dcdccb88fd03afda5a3a4d8e17dcc649214f",
            "0fa8be18ad1d0c1bae84e8b9b2f12dbc26085e0720b189c13dc1dd2c88aea9ac"))
    private val s1025Added get() = mapOf<String, String>(
)
    private val s1025FirstLinks = setOf<String>(
)
    private val expectedS1025 get() = JsonObject(mapOf(
        "id" to JsonPrimitive("S10-25"),
        "source_parent" to JsonPrimitive(PostS6ApprovedDelta.S1025_PARENT),
        "approval_record_sha256" to JsonPrimitive(PostS6ApprovedDelta.S1025_DECISION),
        "changed" to JsonObject(s1025Reviewed),
        "added" to JsonObject(s1025Added.mapValues { JsonPrimitive(it.value) })))

    private val pinS1024 = "ae54371f3015dbbe1aa0f2eccd6aaa34963e766432427e530ac3c08b4159cd9b"
    private val rawS1024 by lazy {
        (rawS1025.toString(Charsets.UTF_8).substringBeforeLast(",\n    {\n      \"id\": \"S10-25\"") + "\n  ]\n}\n")
            .toByteArray().also { assertEquals(pinS1024, PostS6ApprovedDelta.sha(it)) }
    }
    private val jsonS1024 by lazy { Json.parseToJsonElement(rawS1024.toString(Charsets.UTF_8)).jsonObject }
    private val ledgerS1024 by lazy {
        val (found, ledger) = PostS6ApprovedDelta.parse(rawS1024, inventory, s64b, pinS1024)
        assertEquals(emptyList<String>(), found)
        checkNotNull(ledger)
    }

    /**
     * `krx/post_s6/s1025_parent_lines.json`: for each path this unit changed, the line ranges that differ from its parent and
     * the lines they held there, last range first (zero-based, half-open ranges of the current UTF-8 source lines). The restored
     * bytes are checked against the unit's `from`, so the resource vouches for nothing by itself.
     */
    private val s1025ParentLines by lazy {
        val stream = checkNotNull(javaClass.getResourceAsStream("/krx/post_s6/s1025_parent_lines.json")) { "premise: the parent lines exist" }
        val json = stream.use { Json.parseToJsonElement(it.readBytes().toString(Charsets.UTF_8)).jsonObject }
        assertEquals(setOf("schema", "parent", "files"), json.keys)
        assertEquals(JsonPrimitive(1), json["schema"])
        assertEquals(PostS6ApprovedDelta.S1025_PARENT, json.str("parent"))
        json.getValue("files").jsonObject.mapValues { (_, edits) ->
            edits.jsonArray.map { edit ->
                val (start, end, lines) = edit.jsonArray
                Triple(start.jsonPrimitive.content.toInt(), end.jsonPrimitive.content.toInt(), lines.jsonArray.map { it.jsonPrimitive.content })
            }
        }
    }

    /** Reconstruct S10-24 from the checkout: drop this unit's additions and restore each changed file's lines at a25cbd4f. */
    private val sourcesS1024 by lazy {
        val files = sourcesS1025.toMutableMap()
        for ((path, hash) in s1025Added) assertEquals(path, hash, PostS6ApprovedDelta.sha(checkNotNull(files.remove(path)) { "missing $path" }))
        assertEquals("S10-25 premise: parent lines for exactly the changed paths", s1025Reviewed.keys, s1025ParentLines.keys)
        for ((path, entry) in s1025Reviewed) {
            val bytes = files.getValue(path)
            assertEquals(path, entry.str("to"), PostS6ApprovedDelta.sha(bytes))
            files[path] = bytes.restoreLines {
                for ((start, end, original) in s1025ParentLines.getValue(path)) replaceLines(start, end, *original.toTypedArray())
            }.also { assertEquals(path, entry.str("from"), PostS6ApprovedDelta.sha(it)) }
        }
        assertEquals(emptyList<String>(), PostS6ApprovedDelta.actualErrors(ledgerS1024, files))
        files
    }

    private fun s1025NamesKrx(bytes: ByteArray) =
        Regex("(?i)krx").containsMatchIn(PostS6ApprovedDelta.codeAndStrings(bytes.toString(Charsets.UTF_8)))

    @Test fun S1025_F01_exactManifestLedgerAndSources() {
        val raw = rawS1025
        val latest = jsonS1025
        assertEquals(jsonS1024.with("units", JsonArray(jsonS1024.getValue("units").jsonArray + expectedS1025)), latest)
        assertEquals(pinS1025, PostS6ApprovedDelta.sha(raw))

        val before = ledgerS1024
        val ledger = ledgerS1025
        val from = s1025Reviewed.mapValues { it.value.str("from") }
        val to = s1025Reviewed.mapValues { it.value.str("to") }
        assertEquals("S10-25 premise: 6 changed paths and 0 added ones", listOf(6, 0), listOf(s1025Reviewed.size, s1025Added.size))
        assertTrue("S10-25 premise: no path both changed and added", (s1025Reviewed.keys intersect s1025Added.keys).isEmpty())
        val firstLinks = from.filterKeys { it !in before.original }
        assertEquals("S10-25 premise: the paths changed for the first time since the freeze", s1025FirstLinks, firstLinks.keys)
        for ((path, hash) in firstLinks) {
            assertEquals("S10-25 premise: $path starts from its S64b product base", productBase.getValue(path), hash)
            assertFalse("S10-25 premise: $path was never changed or added before", path in before.final)
        }
        for ((path, hash) in from - firstLinks.keys) assertEquals("S10-25 premise: $path continues from its last link", hash, before.final[path])
        for (path in s1025Added.keys) {
            assertFalse("S10-25 premise: $path did not exist at the freeze", path in productBase)
            assertFalse("S10-25 premise: $path was never changed or added before", path in before.final)
        }
        val addedNull: Map<String, String?> = s1025Added.mapValues { null }
        assertEquals(before.original + firstLinks + addedNull, ledger.original)
        assertEquals(before.final + to + s1025Added, ledger.final)
        assertEquals(before.lastFrom + from + addedNull, ledger.lastFrom)
        assertEquals(before.changed + firstLinks.keys, ledger.changed)
        assertEquals(before.added + s1025Added.keys, ledger.added)
        assertTrue("S10-25 premise: no changed path's last link was a pinned addition", from.keys.none { it in before.lastAddedKrx })
        assertEquals("S10-25: no path carries a pinned addition", before.lastAddedKrx, ledger.lastAddedKrx)

        fun forbidden(path: String) = path in PostS6ApprovedDelta.FORBIDDEN_PATHS || PostS6ApprovedDelta.FORBIDDEN_PREFIXES.any { path.startsWith(it) }
        for ((path, entry) in s1025Reviewed) {
            assertFalse("S10-25 premise: outside the forbidden scope: $path", forbidden(path))
            assertTrue("$path: the bytes before S10-25 are reviewed KRX-free", entry.str("from") in PostS6ApprovedDelta.NO_KRX_REVIEWED)
        }
        for (path in s1025Added.keys) assertFalse("S10-25 premise: outside the forbidden scope: $path", forbidden(path))
        assertTrue("S10-25: no core exception", PostS6ApprovedDelta.CORE_EXCEPTIONS.none { it.unitId == "S10-25" })
        assertTrue("S10-25: no path exception", PostS6ApprovedDelta.ADDED_EXCEPTIONS.none { it.unitId == "S10-25" })

        val actual = sourcesS1025
        assertEquals(emptyList<String>(), PostS6ApprovedDelta.actualErrors(ledger, actual))
        val parents = sourcesS1024
        assertEquals(actual.keys - s1025Added.keys, parents.keys)
        for (path in s1025Reviewed.keys) {
            assertFalse("S10-25: $path named no KRX outside comments", s1025NamesKrx(parents.getValue(path)))
            assertFalse("S10-25: $path names no KRX outside comments", s1025NamesKrx(actual.getValue(path)))
        }
        for (path in s1025Added.keys) assertFalse("S10-25: added $path names no KRX outside comments", s1025NamesKrx(actual.getValue(path)))
        assertEquals("S10-25: a history path at its final bytes goes back to its history hash; an added path is dropped",
            ledger.original.filterKeys { it in s1025Reviewed || it in s1025Added }
                .mapNotNull { (path, hash) -> hash?.let { path to it } }.toMap(),
            PostS6ApprovedDelta.project(to + s1025Added, ledger))
    }

    @Test fun S1025_F02_pinFailsFirstForEveryChangedTail() {
        val text = rawS1025.toString(Charsets.UTF_8)
        val pin = pinS1025
        assertEquals(emptyList<String>(), errorsRaw(text, pin))
        val start = text.lastIndexOf("\"id\": \"S10-25\"")
        assertTrue(start >= 0)
        val prefix = text.take(start)
        val tail = text.drop(start)
        val fields = listOf("S10-25", PostS6ApprovedDelta.S1025_PARENT, PostS6ApprovedDelta.S1025_DECISION) +
            s1025Reviewed.keys + s1025Reviewed.values.flatMap { listOf(it.str("from"), it.str("to")) } + s1025Added.keys + s1025Added.values
        for (field in fields) {
            assertTrue(field, field in tail)
            assertEquals(field, "approval-pin", errorsRaw(prefix + tail.replace(field, someHash), pin).firstOrNull())
        }
        assertEquals(listOf("approval-pin"), errorsRaw(text + " ", pin))
    }

    @Test fun S1025_F03_withoutTheFilePinEachChangeStillNeedsItsReviewedLastLink() {
        val text = rawS1025.toString(Charsets.UTF_8)
        assertEquals(emptyList<String>(), errorsRaw(text))
        val start = text.lastIndexOf("\"id\": \"S10-25\"")
        assertTrue(start >= 0)
        val prefix = text.take(start)
        val tail = text.drop(start)
        fun edited(label: String, old: String, new: String): List<String> {
            assertEquals("S10-25 premise: $label occurs once in the unit", 2, tail.split(old).size)
            return errorsRaw(prefix + tail.replace(old, new))
        }
        for ((path, entry) in s1025Reviewed) {
            val errors = edited("$path from", entry.str("from"), someHash)
            assertTrue("S10-25: $path must continue from its last link, got $errors", "from $path" in errors)
            assertTrue("S10-25: $path may not start from unreviewed bytes, got $errors", "krx-before-unreviewed $path" in errors)
        }
        // With no forbidden path the unit carries no exception: its id, parent, record and added hashes are bound by the file pin
        // alone, and the added bytes by the actual sources (F04).
        for ((label, edit) in listOf(
            "unit" to ("\"id\": \"S10-25\"" to "\"id\": \"S10-25-probe\""),
            "parent" to (PostS6ApprovedDelta.S1025_PARENT to "0".repeat(39) + "1"),
            "approval" to (PostS6ApprovedDelta.S1025_DECISION to someHash)
        ) + s1025Added.map { (path, hash) -> "$path hash" to (hash to someHash) }) {
            assertEquals("S10-25: a different $label alone is caught by the pin only", emptyList<String>(), edited(label, edit.first, edit.second))
        }
    }

    @Test fun S1025_F04_contaminatedSourcesAreRejectedAndStayVisible() {
        val actual = sourcesS1025
        val ledger = ledgerS1025
        assertEquals(emptyList<String>(), PostS6ApprovedDelta.actualErrors(ledger, actual))
        for (path in s1025Reviewed.keys + s1025Added.keys) {
            val bytes = actual.getValue(path) + "\nprivate const val S1025_PROBE = \"krx\"\n".toByteArray()
            assertEquals(path, listOf("actual-hash $path", "krx-reference $path"), PostS6ApprovedDelta.actualErrors(ledger, actual + (path to bytes)))
            val comment = actual.getValue(path) + "\n// krx\n".toByteArray()
            assertEquals("S10-25: a KRX word in a comment only: $path", listOf("actual-hash $path"),
                PostS6ApprovedDelta.actualErrors(ledger, actual + (path to comment)))
            val hash = PostS6ApprovedDelta.sha(bytes)
            assertEquals(path, mapOf(path to hash), PostS6ApprovedDelta.project(mapOf(path to hash), ledger))
        }
    }

    // S10-26 is the UI polish r2's second commit (the tether alert sheets: header, exchange grid, helper lines, repeat
    // menu and note; S6 scope decision R4c/S10/s10_9/release_review/decision_s1026_s6_scope.r1.md). 0 changes touch forbidden S6 surfaces.
    // 6 changes lie outside the forbidden scope and start from reviewed bytes whose comment-free text names no KRX; 0 of them
    // are first changes since the freeze. 1 paths are added outside the forbidden scope, naming no KRX outside comments.
    private val s1026Reviewed get() = mapOf<String, JsonObject>(
        base + "domain/model/Exchange.kt" to changedEntry(
            "b901ed65f20853650b4e9a6146396770de1fd9316219143674c6af7150fce5a7",
            "edb9e67ec44b32c9c0e7b28b24d4a6619befb5aa9c5f235c5c72ec140b85444b"),
        base + "ui/alert/SourceAlertDraftRules.kt" to changedEntry(
            "8cb6045a7b08ff8f389d533ad97eab0867c844b77c66749d2c07296238ac7df3",
            "fa5baa1e6c74ff7ccfc20b598d873b98504d23e1a66da06108b2046fd0f88fe6"),
        base + "ui/alert/SourceAlertEditor.kt" to changedEntry(
            "81f724fd23856dd6d84ac67ff0dc845782621ab554771e388c1dabb888cf1400",
            "5a607829e5e16bc423b42f90feb2ac93f7630d4f775f7d64a1bb58a5063faf09"),
        base + "ui/alert/SourceAlertEditorSheet.kt" to changedEntry(
            "1ccce0ac4c4b0625f91fda7782f7d3cb74b52ff655026bfe57c45b40acd04b3f",
            "6f773e07a186d5572b875597a6799af53496c264fc1330badd0c859fcb067eb8"),
        base + "ui/components/SourceIcon.kt" to changedEntry(
            "d78e088388acdd96149d45a81907b9fedc0f8824042e838c0c762c4702075470",
            "31ab20a88244cb389fdf4282ac2167ab18ac10621e0abe6ac8919f514e7d60b8"),
        base + "ui/free/FreeSourceAlertPreviewSheet.kt" to changedEntry(
            "81b6490b07102c1020a7c3e6f33ddf73f60d4b37548081e1972525fe5c029189",
            "d9665475fbcd509bb0ff9e538604858420744fe060452079ac8b59830b7cb5a2"))
    private val s1026Added get() = mapOf<String, String>(
        base + "ui/alert/SourceAlertFields.kt" to "21123c98a3831ebab093cf71b550377de5d828f2c230d8a1ad652549197c3154")
    private val s1026FirstLinks = setOf<String>(
)
    private val expectedS1026 get() = JsonObject(mapOf(
        "id" to JsonPrimitive("S10-26"),
        "source_parent" to JsonPrimitive(PostS6ApprovedDelta.S1026_PARENT),
        "approval_record_sha256" to JsonPrimitive(PostS6ApprovedDelta.S1026_DECISION),
        "changed" to JsonObject(s1026Reviewed),
        "added" to JsonObject(s1026Added.mapValues { JsonPrimitive(it.value) })))

    private val pinS1025 = "0c211bf792212e9ea848c2f63d8dc0685a53682cd9399fc4e42c78d01f7aa076"
    private val rawS1025 by lazy {
        (rawS1026.toString(Charsets.UTF_8).substringBeforeLast(",\n    {\n      \"id\": \"S10-26\"") + "\n  ]\n}\n")
            .toByteArray().also { assertEquals(pinS1025, PostS6ApprovedDelta.sha(it)) }
    }
    private val jsonS1025 by lazy { Json.parseToJsonElement(rawS1025.toString(Charsets.UTF_8)).jsonObject }
    private val ledgerS1025 by lazy {
        val (found, ledger) = PostS6ApprovedDelta.parse(rawS1025, inventory, s64b, pinS1025)
        assertEquals(emptyList<String>(), found)
        checkNotNull(ledger)
    }

    /**
     * `krx/post_s6/s1026_parent_lines.json`: for each path this unit changed, the line ranges that differ from its parent and
     * the lines they held there, last range first (zero-based, half-open ranges of the current UTF-8 source lines). The restored
     * bytes are checked against the unit's `from`, so the resource vouches for nothing by itself.
     */
    private val s1026ParentLines by lazy {
        val stream = checkNotNull(javaClass.getResourceAsStream("/krx/post_s6/s1026_parent_lines.json")) { "premise: the parent lines exist" }
        val json = stream.use { Json.parseToJsonElement(it.readBytes().toString(Charsets.UTF_8)).jsonObject }
        assertEquals(setOf("schema", "parent", "files"), json.keys)
        assertEquals(JsonPrimitive(1), json["schema"])
        assertEquals(PostS6ApprovedDelta.S1026_PARENT, json.str("parent"))
        json.getValue("files").jsonObject.mapValues { (_, edits) ->
            edits.jsonArray.map { edit ->
                val (start, end, lines) = edit.jsonArray
                Triple(start.jsonPrimitive.content.toInt(), end.jsonPrimitive.content.toInt(), lines.jsonArray.map { it.jsonPrimitive.content })
            }
        }
    }

    /** Reconstruct S10-25 from the checkout: drop this unit's additions and restore each changed file's lines at 2fc351fa. */
    private val sourcesS1025 by lazy {
        val files = sourcesS1026.toMutableMap()
        for ((path, hash) in s1026Added) assertEquals(path, hash, PostS6ApprovedDelta.sha(checkNotNull(files.remove(path)) { "missing $path" }))
        assertEquals("S10-26 premise: parent lines for exactly the changed paths", s1026Reviewed.keys, s1026ParentLines.keys)
        for ((path, entry) in s1026Reviewed) {
            val bytes = files.getValue(path)
            assertEquals(path, entry.str("to"), PostS6ApprovedDelta.sha(bytes))
            files[path] = bytes.restoreLines {
                for ((start, end, original) in s1026ParentLines.getValue(path)) replaceLines(start, end, *original.toTypedArray())
            }.also { assertEquals(path, entry.str("from"), PostS6ApprovedDelta.sha(it)) }
        }
        assertEquals(emptyList<String>(), PostS6ApprovedDelta.actualErrors(ledgerS1025, files))
        files
    }

    private fun s1026NamesKrx(bytes: ByteArray) =
        Regex("(?i)krx").containsMatchIn(PostS6ApprovedDelta.codeAndStrings(bytes.toString(Charsets.UTF_8)))

    @Test fun S1026_F01_exactManifestLedgerAndSources() {
        val raw = rawS1026
        val latest = jsonS1026
        assertEquals(jsonS1025.with("units", JsonArray(jsonS1025.getValue("units").jsonArray + expectedS1026)), latest)
        assertEquals(pinS1026, PostS6ApprovedDelta.sha(raw))

        val before = ledgerS1025
        val ledger = ledgerS1026
        val from = s1026Reviewed.mapValues { it.value.str("from") }
        val to = s1026Reviewed.mapValues { it.value.str("to") }
        assertEquals("S10-26 premise: 6 changed paths and 1 added ones", listOf(6, 1), listOf(s1026Reviewed.size, s1026Added.size))
        assertTrue("S10-26 premise: no path both changed and added", (s1026Reviewed.keys intersect s1026Added.keys).isEmpty())
        val firstLinks = from.filterKeys { it !in before.original }
        assertEquals("S10-26 premise: the paths changed for the first time since the freeze", s1026FirstLinks, firstLinks.keys)
        for ((path, hash) in firstLinks) {
            assertEquals("S10-26 premise: $path starts from its S64b product base", productBase.getValue(path), hash)
            assertFalse("S10-26 premise: $path was never changed or added before", path in before.final)
        }
        for ((path, hash) in from - firstLinks.keys) assertEquals("S10-26 premise: $path continues from its last link", hash, before.final[path])
        for (path in s1026Added.keys) {
            assertFalse("S10-26 premise: $path did not exist at the freeze", path in productBase)
            assertFalse("S10-26 premise: $path was never changed or added before", path in before.final)
        }
        val addedNull: Map<String, String?> = s1026Added.mapValues { null }
        assertEquals(before.original + firstLinks + addedNull, ledger.original)
        assertEquals(before.final + to + s1026Added, ledger.final)
        assertEquals(before.lastFrom + from + addedNull, ledger.lastFrom)
        assertEquals(before.changed + firstLinks.keys, ledger.changed)
        assertEquals(before.added + s1026Added.keys, ledger.added)
        assertTrue("S10-26 premise: no changed path's last link was a pinned addition", from.keys.none { it in before.lastAddedKrx })
        assertEquals("S10-26: no path carries a pinned addition", before.lastAddedKrx, ledger.lastAddedKrx)

        fun forbidden(path: String) = path in PostS6ApprovedDelta.FORBIDDEN_PATHS || PostS6ApprovedDelta.FORBIDDEN_PREFIXES.any { path.startsWith(it) }
        for ((path, entry) in s1026Reviewed) {
            assertFalse("S10-26 premise: outside the forbidden scope: $path", forbidden(path))
            assertTrue("$path: the bytes before S10-26 are reviewed KRX-free", entry.str("from") in PostS6ApprovedDelta.NO_KRX_REVIEWED)
        }
        for (path in s1026Added.keys) assertFalse("S10-26 premise: outside the forbidden scope: $path", forbidden(path))
        assertTrue("S10-26: no core exception", PostS6ApprovedDelta.CORE_EXCEPTIONS.none { it.unitId == "S10-26" })
        assertTrue("S10-26: no path exception", PostS6ApprovedDelta.ADDED_EXCEPTIONS.none { it.unitId == "S10-26" })

        val actual = sourcesS1026
        assertEquals(emptyList<String>(), PostS6ApprovedDelta.actualErrors(ledger, actual))
        val parents = sourcesS1025
        assertEquals(actual.keys - s1026Added.keys, parents.keys)
        for (path in s1026Reviewed.keys) {
            assertFalse("S10-26: $path named no KRX outside comments", s1026NamesKrx(parents.getValue(path)))
            assertFalse("S10-26: $path names no KRX outside comments", s1026NamesKrx(actual.getValue(path)))
        }
        for (path in s1026Added.keys) assertFalse("S10-26: added $path names no KRX outside comments", s1026NamesKrx(actual.getValue(path)))
        assertEquals("S10-26: a history path at its final bytes goes back to its history hash; an added path is dropped",
            ledger.original.filterKeys { it in s1026Reviewed || it in s1026Added }
                .mapNotNull { (path, hash) -> hash?.let { path to it } }.toMap(),
            PostS6ApprovedDelta.project(to + s1026Added, ledger))
    }

    @Test fun S1026_F02_pinFailsFirstForEveryChangedTail() {
        val text = rawS1026.toString(Charsets.UTF_8)
        val pin = pinS1026
        assertEquals(emptyList<String>(), errorsRaw(text, pin))
        val start = text.lastIndexOf("\"id\": \"S10-26\"")
        assertTrue(start >= 0)
        val prefix = text.take(start)
        val tail = text.drop(start)
        val fields = listOf("S10-26", PostS6ApprovedDelta.S1026_PARENT, PostS6ApprovedDelta.S1026_DECISION) +
            s1026Reviewed.keys + s1026Reviewed.values.flatMap { listOf(it.str("from"), it.str("to")) } + s1026Added.keys + s1026Added.values
        for (field in fields) {
            assertTrue(field, field in tail)
            assertEquals(field, "approval-pin", errorsRaw(prefix + tail.replace(field, someHash), pin).firstOrNull())
        }
        assertEquals(listOf("approval-pin"), errorsRaw(text + " ", pin))
    }

    @Test fun S1026_F03_withoutTheFilePinEachChangeStillNeedsItsReviewedLastLink() {
        val text = rawS1026.toString(Charsets.UTF_8)
        assertEquals(emptyList<String>(), errorsRaw(text))
        val start = text.lastIndexOf("\"id\": \"S10-26\"")
        assertTrue(start >= 0)
        val prefix = text.take(start)
        val tail = text.drop(start)
        fun edited(label: String, old: String, new: String): List<String> {
            assertEquals("S10-26 premise: $label occurs once in the unit", 2, tail.split(old).size)
            return errorsRaw(prefix + tail.replace(old, new))
        }
        for ((path, entry) in s1026Reviewed) {
            val errors = edited("$path from", entry.str("from"), someHash)
            assertTrue("S10-26: $path must continue from its last link, got $errors", "from $path" in errors)
            assertTrue("S10-26: $path may not start from unreviewed bytes, got $errors", "krx-before-unreviewed $path" in errors)
        }
        // With no forbidden path the unit carries no exception: its id, parent, record and added hashes are bound by the file pin
        // alone, and the added bytes by the actual sources (F04).
        for ((label, edit) in listOf(
            "unit" to ("\"id\": \"S10-26\"" to "\"id\": \"S10-26-probe\""),
            "parent" to (PostS6ApprovedDelta.S1026_PARENT to "0".repeat(39) + "1"),
            "approval" to (PostS6ApprovedDelta.S1026_DECISION to someHash)
        ) + s1026Added.map { (path, hash) -> "$path hash" to (hash to someHash) }) {
            assertEquals("S10-26: a different $label alone is caught by the pin only", emptyList<String>(), edited(label, edit.first, edit.second))
        }
    }

    @Test fun S1026_F04_contaminatedSourcesAreRejectedAndStayVisible() {
        val actual = sourcesS1026
        val ledger = ledgerS1026
        assertEquals(emptyList<String>(), PostS6ApprovedDelta.actualErrors(ledger, actual))
        for (path in s1026Reviewed.keys + s1026Added.keys) {
            val bytes = actual.getValue(path) + "\nprivate const val S1026_PROBE = \"krx\"\n".toByteArray()
            assertEquals(path, listOf("actual-hash $path", "krx-reference $path"), PostS6ApprovedDelta.actualErrors(ledger, actual + (path to bytes)))
            val comment = actual.getValue(path) + "\n// krx\n".toByteArray()
            assertEquals("S10-26: a KRX word in a comment only: $path", listOf("actual-hash $path"),
                PostS6ApprovedDelta.actualErrors(ledger, actual + (path to comment)))
            val hash = PostS6ApprovedDelta.sha(bytes)
            assertEquals(path, mapOf(path to hash), PostS6ApprovedDelta.project(mapOf(path to hash), ledger))
        }
    }

    // S10-27 is the UI polish r3's commit (the rate bar sizes, figure fit and reference label, the graph switch chips
    // and the tab, period and table title sizes; S6 scope decision R4c/S10/s10_9/release_review/decision_s1027_s6_scope.r1.md). 0 changes touch forbidden S6 surfaces.
    // 7 changes lie outside the forbidden scope and start from reviewed bytes whose comment-free text names no KRX; 1 of them
    // are first changes since the freeze. 1 paths are added outside the forbidden scope, naming no KRX outside comments.
    private val s1027Reviewed get() = mapOf<String, JsonObject>(
        base + "ui/components/PeriodTabBar.kt" to changedEntry(
            "d40039c1058e82dddceb332acb15fc64517a292155d53a0800e5c31ac910059c",
            "cc6a0f24d9220b5f8d5f38a1771ee2cbe492c97d7e43c6361e3aac0a7fee766f"),
        base + "ui/free/FreeSnapshotScreen.kt" to changedEntry(
            "f539935da982fd00366a39db95ab218fc859cc618b6fcb16bea1aeac0142b546",
            "6b5663ed231839f86c3d1749041c5c4879388664d5d66e4624fe89276dd27c48"),
        base + "ui/graph/GraphToggleRow.kt" to changedEntry(
            "3615ad2570d5c3add5d09be2df50ad957ae631aef597ebfeb186064c53356953",
            "ae95c959be9f6c8cf030a3fcb0712c164452bfe740553d606bcda37c032d5b59"),
        base + "ui/premium/view/PremiumTopicScreen.kt" to changedEntry(
            "0fa8be18ad1d0c1bae84e8b9b2f12dbc26085e0720b189c13dc1dd2c88aea9ac",
            "905a200d081e123c1324e79d4598ac5027b53fd8d175b4c5e287b3a237a2e878"),
        base + "ui/rates/view/RateBarRow.kt" to changedEntry(
            "2cd0304a21afe415ad8c720d89812dd5869f940cec4b6b6899d32f2a9ae03edd",
            "b2186e6c8d613358340fef00d26b84f7ba322b5cacd8ead6d24b592e35f9e69a"),
        base + "ui/rates/view/RateTableHeader.kt" to changedEntry(
            "00009265e25f5cccfeb97a895a58c4a0c009323e4af95fb1c39e33b4ca3d9646",
            "7cd2f19fba06bbe2a0e9ad7a1889ad2fa8216c420b1de12ed3d2ba4e9cadce82"),
        base + "ui/theme/RateLayoutMetrics.kt" to changedEntry(
            "0f2e76ebf54abad2043a4281f4d94813c87d5f5eb09877e46f4c8f21aff651f3",
            "38c9a1c5ea36244561905cacdcae27c7a3e87bb0958560ef4db188ba3a40872d"))
    private val s1027Added get() = mapOf<String, String>(
        base + "ui/rates/RateFigureFit.kt" to "26cd6464d6fa2ec362579f972f74fe3e15e3bcb263edd34ce349a512f8980680")
    private val s1027FirstLinks = setOf<String>(
        base + "ui/theme/RateLayoutMetrics.kt")
    private val expectedS1027 get() = JsonObject(mapOf(
        "id" to JsonPrimitive("S10-27"),
        "source_parent" to JsonPrimitive(PostS6ApprovedDelta.S1027_PARENT),
        "approval_record_sha256" to JsonPrimitive(PostS6ApprovedDelta.S1027_DECISION),
        "changed" to JsonObject(s1027Reviewed),
        "added" to JsonObject(s1027Added.mapValues { JsonPrimitive(it.value) })))

    private val pinS1026 = "7ac727a43aa9b46d936156fc3831fad402df3e2185563429c65787c77a8ac368"
    private val rawS1026 by lazy {
        (rawS1027.toString(Charsets.UTF_8).substringBeforeLast(",\n    {\n      \"id\": \"S10-27\"") + "\n  ]\n}\n")
            .toByteArray().also { assertEquals(pinS1026, PostS6ApprovedDelta.sha(it)) }
    }
    private val jsonS1026 by lazy { Json.parseToJsonElement(rawS1026.toString(Charsets.UTF_8)).jsonObject }
    private val ledgerS1026 by lazy {
        val (found, ledger) = PostS6ApprovedDelta.parse(rawS1026, inventory, s64b, pinS1026)
        assertEquals(emptyList<String>(), found)
        checkNotNull(ledger)
    }

    /**
     * `krx/post_s6/s1027_parent_lines.json`: for each path this unit changed, the line ranges that differ from its parent and
     * the lines they held there, last range first (zero-based, half-open ranges of the current UTF-8 source lines). The restored
     * bytes are checked against the unit's `from`, so the resource vouches for nothing by itself.
     */
    private val s1027ParentLines by lazy {
        val stream = checkNotNull(javaClass.getResourceAsStream("/krx/post_s6/s1027_parent_lines.json")) { "premise: the parent lines exist" }
        val json = stream.use { Json.parseToJsonElement(it.readBytes().toString(Charsets.UTF_8)).jsonObject }
        assertEquals(setOf("schema", "parent", "files"), json.keys)
        assertEquals(JsonPrimitive(1), json["schema"])
        assertEquals(PostS6ApprovedDelta.S1027_PARENT, json.str("parent"))
        json.getValue("files").jsonObject.mapValues { (_, edits) ->
            edits.jsonArray.map { edit ->
                val (start, end, lines) = edit.jsonArray
                Triple(start.jsonPrimitive.content.toInt(), end.jsonPrimitive.content.toInt(), lines.jsonArray.map { it.jsonPrimitive.content })
            }
        }
    }

    /** Reconstruct S10-26 from the checkout: drop this unit's additions and restore each changed file's lines at ec4ffc25. */
    private val sourcesS1026 by lazy {
        val files = sourcesS1027.toMutableMap()
        for ((path, hash) in s1027Added) assertEquals(path, hash, PostS6ApprovedDelta.sha(checkNotNull(files.remove(path)) { "missing $path" }))
        assertEquals("S10-27 premise: parent lines for exactly the changed paths", s1027Reviewed.keys, s1027ParentLines.keys)
        for ((path, entry) in s1027Reviewed) {
            val bytes = files.getValue(path)
            assertEquals(path, entry.str("to"), PostS6ApprovedDelta.sha(bytes))
            files[path] = bytes.restoreLines {
                for ((start, end, original) in s1027ParentLines.getValue(path)) replaceLines(start, end, *original.toTypedArray())
            }.also { assertEquals(path, entry.str("from"), PostS6ApprovedDelta.sha(it)) }
        }
        assertEquals(emptyList<String>(), PostS6ApprovedDelta.actualErrors(ledgerS1026, files))
        files
    }

    private fun s1027NamesKrx(bytes: ByteArray) =
        Regex("(?i)krx").containsMatchIn(PostS6ApprovedDelta.codeAndStrings(bytes.toString(Charsets.UTF_8)))

    @Test fun S1027_F01_exactManifestLedgerAndSources() {
        val raw = rawS1027
        val latest = jsonS1027
        assertEquals(jsonS1026.with("units", JsonArray(jsonS1026.getValue("units").jsonArray + expectedS1027)), latest)
        assertEquals(pinS1027, PostS6ApprovedDelta.sha(raw))

        val before = ledgerS1026
        val ledger = ledgerS1027
        val from = s1027Reviewed.mapValues { it.value.str("from") }
        val to = s1027Reviewed.mapValues { it.value.str("to") }
        assertEquals("S10-27 premise: 7 changed paths and 1 added ones", listOf(7, 1), listOf(s1027Reviewed.size, s1027Added.size))
        assertTrue("S10-27 premise: no path both changed and added", (s1027Reviewed.keys intersect s1027Added.keys).isEmpty())
        val firstLinks = from.filterKeys { it !in before.original }
        assertEquals("S10-27 premise: the paths changed for the first time since the freeze", s1027FirstLinks, firstLinks.keys)
        for ((path, hash) in firstLinks) {
            assertEquals("S10-27 premise: $path starts from its S64b product base", productBase.getValue(path), hash)
            assertFalse("S10-27 premise: $path was never changed or added before", path in before.final)
        }
        for ((path, hash) in from - firstLinks.keys) assertEquals("S10-27 premise: $path continues from its last link", hash, before.final[path])
        for (path in s1027Added.keys) {
            assertFalse("S10-27 premise: $path did not exist at the freeze", path in productBase)
            assertFalse("S10-27 premise: $path was never changed or added before", path in before.final)
        }
        val addedNull: Map<String, String?> = s1027Added.mapValues { null }
        assertEquals(before.original + firstLinks + addedNull, ledger.original)
        assertEquals(before.final + to + s1027Added, ledger.final)
        assertEquals(before.lastFrom + from + addedNull, ledger.lastFrom)
        assertEquals(before.changed + firstLinks.keys, ledger.changed)
        assertEquals(before.added + s1027Added.keys, ledger.added)
        assertTrue("S10-27 premise: no changed path's last link was a pinned addition", from.keys.none { it in before.lastAddedKrx })
        assertEquals("S10-27: no path carries a pinned addition", before.lastAddedKrx, ledger.lastAddedKrx)

        fun forbidden(path: String) = path in PostS6ApprovedDelta.FORBIDDEN_PATHS || PostS6ApprovedDelta.FORBIDDEN_PREFIXES.any { path.startsWith(it) }
        for ((path, entry) in s1027Reviewed) {
            assertFalse("S10-27 premise: outside the forbidden scope: $path", forbidden(path))
            assertTrue("$path: the bytes before S10-27 are reviewed KRX-free", entry.str("from") in PostS6ApprovedDelta.NO_KRX_REVIEWED)
        }
        for (path in s1027Added.keys) assertFalse("S10-27 premise: outside the forbidden scope: $path", forbidden(path))
        assertTrue("S10-27: no core exception", PostS6ApprovedDelta.CORE_EXCEPTIONS.none { it.unitId == "S10-27" })
        assertTrue("S10-27: no path exception", PostS6ApprovedDelta.ADDED_EXCEPTIONS.none { it.unitId == "S10-27" })

        val actual = sourcesS1027
        assertEquals(emptyList<String>(), PostS6ApprovedDelta.actualErrors(ledger, actual))
        val parents = sourcesS1026
        assertEquals(actual.keys - s1027Added.keys, parents.keys)
        for (path in s1027Reviewed.keys) {
            assertFalse("S10-27: $path named no KRX outside comments", s1027NamesKrx(parents.getValue(path)))
            assertFalse("S10-27: $path names no KRX outside comments", s1027NamesKrx(actual.getValue(path)))
        }
        for (path in s1027Added.keys) assertFalse("S10-27: added $path names no KRX outside comments", s1027NamesKrx(actual.getValue(path)))
        assertEquals("S10-27: a history path at its final bytes goes back to its history hash; an added path is dropped",
            ledger.original.filterKeys { it in s1027Reviewed || it in s1027Added }
                .mapNotNull { (path, hash) -> hash?.let { path to it } }.toMap(),
            PostS6ApprovedDelta.project(to + s1027Added, ledger))
    }

    @Test fun S1027_F02_pinFailsFirstForEveryChangedTail() {
        val text = rawS1027.toString(Charsets.UTF_8)
        val pin = pinS1027
        assertEquals(emptyList<String>(), errorsRaw(text, pin))
        val start = text.lastIndexOf("\"id\": \"S10-27\"")
        assertTrue(start >= 0)
        val prefix = text.take(start)
        val tail = text.drop(start)
        val fields = listOf("S10-27", PostS6ApprovedDelta.S1027_PARENT, PostS6ApprovedDelta.S1027_DECISION) +
            s1027Reviewed.keys + s1027Reviewed.values.flatMap { listOf(it.str("from"), it.str("to")) } + s1027Added.keys + s1027Added.values
        for (field in fields) {
            assertTrue(field, field in tail)
            assertEquals(field, "approval-pin", errorsRaw(prefix + tail.replace(field, someHash), pin).firstOrNull())
        }
        assertEquals(listOf("approval-pin"), errorsRaw(text + " ", pin))
    }

    @Test fun S1027_F03_withoutTheFilePinEachChangeStillNeedsItsReviewedLastLink() {
        val text = rawS1027.toString(Charsets.UTF_8)
        assertEquals(emptyList<String>(), errorsRaw(text))
        val start = text.lastIndexOf("\"id\": \"S10-27\"")
        assertTrue(start >= 0)
        val prefix = text.take(start)
        val tail = text.drop(start)
        fun edited(label: String, old: String, new: String): List<String> {
            assertEquals("S10-27 premise: $label occurs once in the unit", 2, tail.split(old).size)
            return errorsRaw(prefix + tail.replace(old, new))
        }
        for ((path, entry) in s1027Reviewed) {
            val errors = edited("$path from", entry.str("from"), someHash)
            assertTrue("S10-27: $path must continue from its last link, got $errors", "from $path" in errors)
            assertTrue("S10-27: $path may not start from unreviewed bytes, got $errors", "krx-before-unreviewed $path" in errors)
        }
        // With no forbidden path the unit carries no exception: its id, parent, record and added hashes are bound by the file pin
        // alone, and the added bytes by the actual sources (F04).
        for ((label, edit) in listOf(
            "unit" to ("\"id\": \"S10-27\"" to "\"id\": \"S10-27-probe\""),
            "parent" to (PostS6ApprovedDelta.S1027_PARENT to "0".repeat(39) + "1"),
            "approval" to (PostS6ApprovedDelta.S1027_DECISION to someHash)
        ) + s1027Added.map { (path, hash) -> "$path hash" to (hash to someHash) }) {
            assertEquals("S10-27: a different $label alone is caught by the pin only", emptyList<String>(), edited(label, edit.first, edit.second))
        }
    }

    @Test fun S1027_F04_contaminatedSourcesAreRejectedAndStayVisible() {
        val actual = sourcesS1027
        val ledger = ledgerS1027
        assertEquals(emptyList<String>(), PostS6ApprovedDelta.actualErrors(ledger, actual))
        for (path in s1027Reviewed.keys + s1027Added.keys) {
            val bytes = actual.getValue(path) + "\nprivate const val S1027_PROBE = \"krx\"\n".toByteArray()
            assertEquals(path, listOf("actual-hash $path", "krx-reference $path"), PostS6ApprovedDelta.actualErrors(ledger, actual + (path to bytes)))
            val comment = actual.getValue(path) + "\n// krx\n".toByteArray()
            assertEquals("S10-27: a KRX word in a comment only: $path", listOf("actual-hash $path"),
                PostS6ApprovedDelta.actualErrors(ledger, actual + (path to comment)))
            val hash = PostS6ApprovedDelta.sha(bytes)
            assertEquals(path, mapOf(path to hash), PostS6ApprovedDelta.project(mapOf(path to hash), ledger))
        }
    }

    // S10-28 is the DigitalX rename (코빗 shown as 디지털엑스, its graph switch as 엑스 and read in full; S6 scope
    // decision R4c/S10/s10_9/release_review/decision_s1028_s6_scope.r1.md). 0 changes touch forbidden S6 surfaces.
    // 7 changes lie outside the forbidden scope and start from reviewed bytes whose comment-free text names no KRX; 1 of them
    // are first changes since the freeze. 1 paths are added outside the forbidden scope, naming no KRX outside comments.
    private val s1028Reviewed get() = mapOf<String, JsonObject>(
        base + "domain/model/Exchange.kt" to changedEntry(
            "edb9e67ec44b32c9c0e7b28b24d4a6619befb5aa9c5f235c5c72ec140b85444b",
            "f2abae853266c8b13d07ef308fbc1142d1212dcdfd7fb8559572e72262787ee8"),
        base + "ui/alert/SourceAlertSection.kt" to changedEntry(
            "9233a7446b158944afb156aa599c789f923bbbbccf01569615507b532d07b42a",
            "32393861d185004aba6585c292b3b5cc62d2bb7bb5982fc01c4dd6dd8c3d3cfb"),
        base + "ui/free/FreeSnapshotScreen.kt" to changedEntry(
            "6b5663ed231839f86c3d1749041c5c4879388664d5d66e4624fe89276dd27c48",
            "13efd7803137afc6e951c620363b451b832dcbf0cce33861101e8337b8079496"),
        base + "ui/graph/GraphSeriesStyle.kt" to changedEntry(
            "6d17b704939a48cecfdbef7f5e3deacdf6b3a65062e2f4703be2571ae2cf17dc",
            "728459d6b57f85c6ba31b4f1a59b356036d033e0bf1db233d5672b1a84c91eb7"),
        base + "ui/graph/GraphToggleRow.kt" to changedEntry(
            "ae95c959be9f6c8cf030a3fcb0712c164452bfe740553d606bcda37c032d5b59",
            "9f1de998a979c63176d111dae8f160777f5e19a0089b8eaf52efbeb4685e4f19"),
        base + "ui/premium/graph/GraphV2ToggleHeader.kt" to changedEntry(
            "7a23c2017baed828cb0c5c971387396575a65004af2d8bb825bb59b3851cf329",
            "a45d763c7e12d8a4d75f63bc3f668f88b7dadf584f5b12b709173cd8f272fa1a"),
        base + "ui/rates/view/RateBarRow.kt" to changedEntry(
            "b2186e6c8d613358340fef00d26b84f7ba322b5cacd8ead6d24b592e35f9e69a",
            "6c74a4954978c3e36cb352770c3038c54a29e3ffc6209fb049e98211d3c320f0"))
    private val s1028Added get() = mapOf<String, String>(
        base + "ui/components/OneLineFitText.kt" to "9df3b28d4d3c5ba3260de96701fbc915fe8b2b2f14f34a5fb40c98401c7c1845")
    private val s1028FirstLinks = setOf<String>(
        base + "ui/graph/GraphSeriesStyle.kt")
    private val expectedS1028 get() = JsonObject(mapOf(
        "id" to JsonPrimitive("S10-28"),
        "source_parent" to JsonPrimitive(PostS6ApprovedDelta.S1028_PARENT),
        "approval_record_sha256" to JsonPrimitive(PostS6ApprovedDelta.S1028_DECISION),
        "changed" to JsonObject(s1028Reviewed),
        "added" to JsonObject(s1028Added.mapValues { JsonPrimitive(it.value) })))

    private val pinS1027 = "bf963aa60c1bf5fcdb867ebf4d5759336c65a4ef522ae9df3975deb805a1100c"
    private val rawS1027 by lazy {
        (rawS1028.toString(Charsets.UTF_8).substringBeforeLast(",\n    {\n      \"id\": \"S10-28\"") + "\n  ]\n}\n")
            .toByteArray().also { assertEquals(pinS1027, PostS6ApprovedDelta.sha(it)) }
    }
    private val jsonS1027 by lazy { Json.parseToJsonElement(rawS1027.toString(Charsets.UTF_8)).jsonObject }
    private val ledgerS1027 by lazy {
        val (found, ledger) = PostS6ApprovedDelta.parse(rawS1027, inventory, s64b, pinS1027)
        assertEquals(emptyList<String>(), found)
        checkNotNull(ledger)
    }

    /**
     * `krx/post_s6/s1028_parent_lines.json`: for each path this unit changed, the line ranges that differ from its parent and
     * the lines they held there, last range first (zero-based, half-open ranges of the current UTF-8 source lines). The restored
     * bytes are checked against the unit's `from`, so the resource vouches for nothing by itself.
     */
    private val s1028ParentLines by lazy {
        val stream = checkNotNull(javaClass.getResourceAsStream("/krx/post_s6/s1028_parent_lines.json")) { "premise: the parent lines exist" }
        val json = stream.use { Json.parseToJsonElement(it.readBytes().toString(Charsets.UTF_8)).jsonObject }
        assertEquals(setOf("schema", "parent", "files"), json.keys)
        assertEquals(JsonPrimitive(1), json["schema"])
        assertEquals(PostS6ApprovedDelta.S1028_PARENT, json.str("parent"))
        json.getValue("files").jsonObject.mapValues { (_, edits) ->
            edits.jsonArray.map { edit ->
                val (start, end, lines) = edit.jsonArray
                Triple(start.jsonPrimitive.content.toInt(), end.jsonPrimitive.content.toInt(), lines.jsonArray.map { it.jsonPrimitive.content })
            }
        }
    }

    /** Reconstruct S10-27 from the checkout: drop this unit's additions and restore each changed file's lines at 3c6f2589. */
    private val sourcesS1027 by lazy {
        val files = sourcesS1028.toMutableMap()
        for ((path, hash) in s1028Added) assertEquals(path, hash, PostS6ApprovedDelta.sha(checkNotNull(files.remove(path)) { "missing $path" }))
        assertEquals("S10-28 premise: parent lines for exactly the changed paths", s1028Reviewed.keys, s1028ParentLines.keys)
        for ((path, entry) in s1028Reviewed) {
            val bytes = files.getValue(path)
            assertEquals(path, entry.str("to"), PostS6ApprovedDelta.sha(bytes))
            files[path] = bytes.restoreLines {
                for ((start, end, original) in s1028ParentLines.getValue(path)) replaceLines(start, end, *original.toTypedArray())
            }.also { assertEquals(path, entry.str("from"), PostS6ApprovedDelta.sha(it)) }
        }
        assertEquals(emptyList<String>(), PostS6ApprovedDelta.actualErrors(ledgerS1027, files))
        files
    }

    private fun s1028NamesKrx(bytes: ByteArray) =
        Regex("(?i)krx").containsMatchIn(PostS6ApprovedDelta.codeAndStrings(bytes.toString(Charsets.UTF_8)))

    @Test fun S1028_F01_exactManifestLedgerAndSources() {
        val raw = rawS1028
        val latest = jsonS1028
        assertEquals(jsonS1027.with("units", JsonArray(jsonS1027.getValue("units").jsonArray + expectedS1028)), latest)
        assertEquals(pinS1028, PostS6ApprovedDelta.sha(raw))

        val before = ledgerS1027
        val ledger = ledgerS1028
        val from = s1028Reviewed.mapValues { it.value.str("from") }
        val to = s1028Reviewed.mapValues { it.value.str("to") }
        assertEquals("S10-28 premise: 7 changed paths and 1 added ones", listOf(7, 1), listOf(s1028Reviewed.size, s1028Added.size))
        assertTrue("S10-28 premise: no path both changed and added", (s1028Reviewed.keys intersect s1028Added.keys).isEmpty())
        val firstLinks = from.filterKeys { it !in before.original }
        assertEquals("S10-28 premise: the paths changed for the first time since the freeze", s1028FirstLinks, firstLinks.keys)
        for ((path, hash) in firstLinks) {
            assertEquals("S10-28 premise: $path starts from its S64b product base", productBase.getValue(path), hash)
            assertFalse("S10-28 premise: $path was never changed or added before", path in before.final)
        }
        for ((path, hash) in from - firstLinks.keys) assertEquals("S10-28 premise: $path continues from its last link", hash, before.final[path])
        for (path in s1028Added.keys) {
            assertFalse("S10-28 premise: $path did not exist at the freeze", path in productBase)
            assertFalse("S10-28 premise: $path was never changed or added before", path in before.final)
        }
        val addedNull: Map<String, String?> = s1028Added.mapValues { null }
        assertEquals(before.original + firstLinks + addedNull, ledger.original)
        assertEquals(before.final + to + s1028Added, ledger.final)
        assertEquals(before.lastFrom + from + addedNull, ledger.lastFrom)
        assertEquals(before.changed + firstLinks.keys, ledger.changed)
        assertEquals(before.added + s1028Added.keys, ledger.added)
        assertTrue("S10-28 premise: no changed path's last link was a pinned addition", from.keys.none { it in before.lastAddedKrx })
        assertEquals("S10-28: no path carries a pinned addition", before.lastAddedKrx, ledger.lastAddedKrx)

        fun forbidden(path: String) = path in PostS6ApprovedDelta.FORBIDDEN_PATHS || PostS6ApprovedDelta.FORBIDDEN_PREFIXES.any { path.startsWith(it) }
        for ((path, entry) in s1028Reviewed) {
            assertFalse("S10-28 premise: outside the forbidden scope: $path", forbidden(path))
            assertTrue("$path: the bytes before S10-28 are reviewed KRX-free", entry.str("from") in PostS6ApprovedDelta.NO_KRX_REVIEWED)
        }
        for (path in s1028Added.keys) assertFalse("S10-28 premise: outside the forbidden scope: $path", forbidden(path))
        assertTrue("S10-28: no core exception", PostS6ApprovedDelta.CORE_EXCEPTIONS.none { it.unitId == "S10-28" })
        assertTrue("S10-28: no path exception", PostS6ApprovedDelta.ADDED_EXCEPTIONS.none { it.unitId == "S10-28" })

        val actual = sourcesS1028
        assertEquals(emptyList<String>(), PostS6ApprovedDelta.actualErrors(ledger, actual))
        val parents = sourcesS1027
        assertEquals(actual.keys - s1028Added.keys, parents.keys)
        for (path in s1028Reviewed.keys) {
            assertFalse("S10-28: $path named no KRX outside comments", s1028NamesKrx(parents.getValue(path)))
            assertFalse("S10-28: $path names no KRX outside comments", s1028NamesKrx(actual.getValue(path)))
        }
        for (path in s1028Added.keys) assertFalse("S10-28: added $path names no KRX outside comments", s1028NamesKrx(actual.getValue(path)))
        assertEquals("S10-28: a history path at its final bytes goes back to its history hash; an added path is dropped",
            ledger.original.filterKeys { it in s1028Reviewed || it in s1028Added }
                .mapNotNull { (path, hash) -> hash?.let { path to it } }.toMap(),
            PostS6ApprovedDelta.project(to + s1028Added, ledger))
    }

    @Test fun S1028_F02_pinFailsFirstForEveryChangedTail() {
        val text = rawS1028.toString(Charsets.UTF_8)
        val pin = pinS1028
        assertEquals(emptyList<String>(), errorsRaw(text, pin))
        val start = text.lastIndexOf("\"id\": \"S10-28\"")
        assertTrue(start >= 0)
        val prefix = text.take(start)
        val tail = text.drop(start)
        val fields = listOf("S10-28", PostS6ApprovedDelta.S1028_PARENT, PostS6ApprovedDelta.S1028_DECISION) +
            s1028Reviewed.keys + s1028Reviewed.values.flatMap { listOf(it.str("from"), it.str("to")) } + s1028Added.keys + s1028Added.values
        for (field in fields) {
            assertTrue(field, field in tail)
            assertEquals(field, "approval-pin", errorsRaw(prefix + tail.replace(field, someHash), pin).firstOrNull())
        }
        assertEquals(listOf("approval-pin"), errorsRaw(text + " ", pin))
    }

    @Test fun S1028_F03_withoutTheFilePinEachChangeStillNeedsItsReviewedLastLink() {
        val text = rawS1028.toString(Charsets.UTF_8)
        assertEquals(emptyList<String>(), errorsRaw(text))
        val start = text.lastIndexOf("\"id\": \"S10-28\"")
        assertTrue(start >= 0)
        val prefix = text.take(start)
        val tail = text.drop(start)
        fun edited(label: String, old: String, new: String): List<String> {
            assertEquals("S10-28 premise: $label occurs once in the unit", 2, tail.split(old).size)
            return errorsRaw(prefix + tail.replace(old, new))
        }
        for ((path, entry) in s1028Reviewed) {
            val errors = edited("$path from", entry.str("from"), someHash)
            assertTrue("S10-28: $path must continue from its last link, got $errors", "from $path" in errors)
            assertTrue("S10-28: $path may not start from unreviewed bytes, got $errors", "krx-before-unreviewed $path" in errors)
        }
        // With no forbidden path the unit carries no exception: its id, parent, record and added hashes are bound by the file pin
        // alone, and the added bytes by the actual sources (F04).
        for ((label, edit) in listOf(
            "unit" to ("\"id\": \"S10-28\"" to "\"id\": \"S10-28-probe\""),
            "parent" to (PostS6ApprovedDelta.S1028_PARENT to "0".repeat(39) + "1"),
            "approval" to (PostS6ApprovedDelta.S1028_DECISION to someHash)
        ) + s1028Added.map { (path, hash) -> "$path hash" to (hash to someHash) }) {
            assertEquals("S10-28: a different $label alone is caught by the pin only", emptyList<String>(), edited(label, edit.first, edit.second))
        }
    }

    @Test fun S1028_F04_contaminatedSourcesAreRejectedAndStayVisible() {
        val actual = sourcesS1028
        val ledger = ledgerS1028
        assertEquals(emptyList<String>(), PostS6ApprovedDelta.actualErrors(ledger, actual))
        for (path in s1028Reviewed.keys + s1028Added.keys) {
            val bytes = actual.getValue(path) + "\nprivate const val S1028_PROBE = \"krx\"\n".toByteArray()
            assertEquals(path, listOf("actual-hash $path", "krx-reference $path"), PostS6ApprovedDelta.actualErrors(ledger, actual + (path to bytes)))
            val comment = actual.getValue(path) + "\n// krx\n".toByteArray()
            assertEquals("S10-28: a KRX word in a comment only: $path", listOf("actual-hash $path"),
                PostS6ApprovedDelta.actualErrors(ledger, actual + (path to comment)))
            val hash = PostS6ApprovedDelta.sha(bytes)
            assertEquals(path, mapOf(path to hash), PostS6ApprovedDelta.project(mapOf(path to hash), ledger))
        }
    }

    // S10-29 is the UI polish r4's commit (the free alert teasers' badge, notice and add button, the subscription
    // footer, the comparison and kimchi editor; S6 scope decision R4c/S10/s10_9/release_review/decision_s1029_s6_scope.r1.md). 0 changes touch forbidden S6 surfaces.
    // 9 changes lie outside the forbidden scope and start from reviewed bytes whose comment-free text names no KRX; 0 of them
    // are first changes since the freeze. 3 paths are added outside the forbidden scope, naming no KRX outside comments.
    private val s1029Reviewed get() = mapOf<String, JsonObject>(
        base + "ui/alert/ComparisonAlertEditorSheet.kt" to changedEntry(
            "d4d936a5c4121d3dc445f9ed872bd63c7ca9d2cffecd78a21c5dbf219dd8f4d7",
            "db8809cb95866a78c67f1b6a073a43953eb7860652b48730ddb899208e3749d3"),
        base + "ui/components/OneLineFitText.kt" to changedEntry(
            "9df3b28d4d3c5ba3260de96701fbc915fe8b2b2f14f34a5fb40c98401c7c1845",
            "2d7881858a056cc3c8be4ea3c7c07414298fe80d6382be0ca0bf2613462c6867"),
        base + "ui/components/SubscribeCTA.kt" to changedEntry(
            "b02f26a37d539d474cbbd6412145e98ec510f85bb74f87ddf8b8a2ec2a152dfb",
            "021037d2ec6e904c780b85698202a5ebcdb0e185dc5f0a86748f587e4970d1e2"),
        base + "ui/free/FreeBankAlertPreviewSection.kt" to changedEntry(
            "7a9945fd453d226c1ad872544ba0884958e4ad2d2cccacde632383e9c39036c3",
            "97889e9f6a6ab00a90f09ad39714c49aa98384eb026ca284a374cd4dca409757"),
        base + "ui/free/FreeBankAlertPreviewSheet.kt" to changedEntry(
            "274241827957ae292253c326f6c303c5e6d60f046f622afea4060b701f691fa1",
            "37c606ccf6b5744a91db8fe047a205094f1c3aca6585d5ea15939d6931dc56ef"),
        base + "ui/free/FreeComparisonAlertPreviewSection.kt" to changedEntry(
            "42c1d4104b1ee68ab016398174c34c4f55ebc724f687f1b662c880365bfc3d08",
            "c3714a668ab91c13a966ca6fcf9c8f4a8891411f6f92463686eed3b356d03cd9"),
        base + "ui/free/FreeComparisonAlertPreviewSheet.kt" to changedEntry(
            "4ead13bde9dd321fc5555c4c3ec910945e57267be81fca6f42997c8265eeeb5c",
            "5e584d92dcfbb028c9a8ec2ef53f416d4fd5a5b4346ae9a1a96c8ec5d0d27161"),
        base + "ui/free/FreeSourceAlertPreviewSection.kt" to changedEntry(
            "a17618878308af0ea8cf55cc064cb2d74fe951bd526f8922c25ae0256b7cdb99",
            "51435e2c486d0951b35e0181faf6639dd7a1e9549e5aa9db97bab6dc6c355d0b"),
        base + "ui/free/FreeSourceAlertPreviewSheet.kt" to changedEntry(
            "d9665475fbcd509bb0ff9e538604858420744fe060452079ac8b59830b7cb5a2",
            "b454aedcb659271dd421a4637aa45226d3c29894141b45dacb6515126a1c0997"))
    private val s1029Added get() = mapOf<String, String>(
        base + "ui/alert/ComparisonSourceGrid.kt" to "326349b5a2ad8c0d9678c1aac412c61ccb4ff40104fbba1db3a52d2d3bbc26b5",
        base + "ui/components/OneLineHeight.kt" to "88e5d8453d35ea9ae12459f3fe69338c4dc3e204682df53f9d4f23fa5b527c08",
        base + "ui/free/FreePreviewText.kt" to "53a6d5052ed74d144c48ecea871fdae460f99383d199483bef0ed46936065d1a")
    private val s1029FirstLinks = setOf<String>(
)
    private val expectedS1029 get() = JsonObject(mapOf(
        "id" to JsonPrimitive("S10-29"),
        "source_parent" to JsonPrimitive(PostS6ApprovedDelta.S1029_PARENT),
        "approval_record_sha256" to JsonPrimitive(PostS6ApprovedDelta.S1029_DECISION),
        "changed" to JsonObject(s1029Reviewed),
        "added" to JsonObject(s1029Added.mapValues { JsonPrimitive(it.value) })))

    private val pinS1028 = "fd93ae0de4d34c24c43cd4b039662573ea9f4aa8f28b932001e97eb6a4311c49"
    private val rawS1028 by lazy {
        (rawS1029.toString(Charsets.UTF_8).substringBeforeLast(",\n    {\n      \"id\": \"S10-29\"") + "\n  ]\n}\n")
            .toByteArray().also { assertEquals(pinS1028, PostS6ApprovedDelta.sha(it)) }
    }
    private val jsonS1028 by lazy { Json.parseToJsonElement(rawS1028.toString(Charsets.UTF_8)).jsonObject }
    private val ledgerS1028 by lazy {
        val (found, ledger) = PostS6ApprovedDelta.parse(rawS1028, inventory, s64b, pinS1028)
        assertEquals(emptyList<String>(), found)
        checkNotNull(ledger)
    }

    /**
     * `krx/post_s6/s1029_parent_lines.json`: for each path this unit changed, the line ranges that differ from its parent and
     * the lines they held there, last range first (zero-based, half-open ranges of the current UTF-8 source lines). The restored
     * bytes are checked against the unit's `from`, so the resource vouches for nothing by itself.
     */
    private val s1029ParentLines by lazy {
        val stream = checkNotNull(javaClass.getResourceAsStream("/krx/post_s6/s1029_parent_lines.json")) { "premise: the parent lines exist" }
        val json = stream.use { Json.parseToJsonElement(it.readBytes().toString(Charsets.UTF_8)).jsonObject }
        assertEquals(setOf("schema", "parent", "files"), json.keys)
        assertEquals(JsonPrimitive(1), json["schema"])
        assertEquals(PostS6ApprovedDelta.S1029_PARENT, json.str("parent"))
        json.getValue("files").jsonObject.mapValues { (_, edits) ->
            edits.jsonArray.map { edit ->
                val (start, end, lines) = edit.jsonArray
                Triple(start.jsonPrimitive.content.toInt(), end.jsonPrimitive.content.toInt(), lines.jsonArray.map { it.jsonPrimitive.content })
            }
        }
    }

    /** Reconstruct S10-28 from the checkout: drop this unit's additions and restore each changed file's lines at 7f19cb33. */
    private val sourcesS1028 by lazy {
        val files = sourcesS1029.toMutableMap()
        for ((path, hash) in s1029Added) assertEquals(path, hash, PostS6ApprovedDelta.sha(checkNotNull(files.remove(path)) { "missing $path" }))
        assertEquals("S10-29 premise: parent lines for exactly the changed paths", s1029Reviewed.keys, s1029ParentLines.keys)
        for ((path, entry) in s1029Reviewed) {
            val bytes = files.getValue(path)
            assertEquals(path, entry.str("to"), PostS6ApprovedDelta.sha(bytes))
            files[path] = bytes.restoreLines {
                for ((start, end, original) in s1029ParentLines.getValue(path)) replaceLines(start, end, *original.toTypedArray())
            }.also { assertEquals(path, entry.str("from"), PostS6ApprovedDelta.sha(it)) }
        }
        assertEquals(emptyList<String>(), PostS6ApprovedDelta.actualErrors(ledgerS1028, files))
        files
    }

    private fun s1029NamesKrx(bytes: ByteArray) =
        Regex("(?i)krx").containsMatchIn(PostS6ApprovedDelta.codeAndStrings(bytes.toString(Charsets.UTF_8)))

    @Test fun S1029_F01_exactManifestLedgerAndSources() {
        val raw = rawS1029
        val latest = jsonS1029
        assertEquals(jsonS1028.with("units", JsonArray(jsonS1028.getValue("units").jsonArray + expectedS1029)), latest)
        assertEquals(pinS1029, PostS6ApprovedDelta.sha(raw))

        val before = ledgerS1028
        val ledger = ledgerS1029
        val from = s1029Reviewed.mapValues { it.value.str("from") }
        val to = s1029Reviewed.mapValues { it.value.str("to") }
        assertEquals("S10-29 premise: 9 changed paths and 3 added ones", listOf(9, 3), listOf(s1029Reviewed.size, s1029Added.size))
        assertTrue("S10-29 premise: no path both changed and added", (s1029Reviewed.keys intersect s1029Added.keys).isEmpty())
        val firstLinks = from.filterKeys { it !in before.original }
        assertEquals("S10-29 premise: the paths changed for the first time since the freeze", s1029FirstLinks, firstLinks.keys)
        for ((path, hash) in firstLinks) {
            assertEquals("S10-29 premise: $path starts from its S64b product base", productBase.getValue(path), hash)
            assertFalse("S10-29 premise: $path was never changed or added before", path in before.final)
        }
        for ((path, hash) in from - firstLinks.keys) assertEquals("S10-29 premise: $path continues from its last link", hash, before.final[path])
        for (path in s1029Added.keys) {
            assertFalse("S10-29 premise: $path did not exist at the freeze", path in productBase)
            assertFalse("S10-29 premise: $path was never changed or added before", path in before.final)
        }
        val addedNull: Map<String, String?> = s1029Added.mapValues { null }
        assertEquals(before.original + firstLinks + addedNull, ledger.original)
        assertEquals(before.final + to + s1029Added, ledger.final)
        assertEquals(before.lastFrom + from + addedNull, ledger.lastFrom)
        assertEquals(before.changed + firstLinks.keys, ledger.changed)
        assertEquals(before.added + s1029Added.keys, ledger.added)
        assertTrue("S10-29 premise: no changed path's last link was a pinned addition", from.keys.none { it in before.lastAddedKrx })
        assertEquals("S10-29: no path carries a pinned addition", before.lastAddedKrx, ledger.lastAddedKrx)

        fun forbidden(path: String) = path in PostS6ApprovedDelta.FORBIDDEN_PATHS || PostS6ApprovedDelta.FORBIDDEN_PREFIXES.any { path.startsWith(it) }
        for ((path, entry) in s1029Reviewed) {
            assertFalse("S10-29 premise: outside the forbidden scope: $path", forbidden(path))
            assertTrue("$path: the bytes before S10-29 are reviewed KRX-free", entry.str("from") in PostS6ApprovedDelta.NO_KRX_REVIEWED)
        }
        for (path in s1029Added.keys) assertFalse("S10-29 premise: outside the forbidden scope: $path", forbidden(path))
        assertTrue("S10-29: no core exception", PostS6ApprovedDelta.CORE_EXCEPTIONS.none { it.unitId == "S10-29" })
        assertTrue("S10-29: no path exception", PostS6ApprovedDelta.ADDED_EXCEPTIONS.none { it.unitId == "S10-29" })

        val actual = sourcesS1029
        assertEquals(emptyList<String>(), PostS6ApprovedDelta.actualErrors(ledger, actual))
        val parents = sourcesS1028
        assertEquals(actual.keys - s1029Added.keys, parents.keys)
        for (path in s1029Reviewed.keys) {
            assertFalse("S10-29: $path named no KRX outside comments", s1029NamesKrx(parents.getValue(path)))
            assertFalse("S10-29: $path names no KRX outside comments", s1029NamesKrx(actual.getValue(path)))
        }
        for (path in s1029Added.keys) assertFalse("S10-29: added $path names no KRX outside comments", s1029NamesKrx(actual.getValue(path)))
        assertEquals("S10-29: a history path at its final bytes goes back to its history hash; an added path is dropped",
            ledger.original.filterKeys { it in s1029Reviewed || it in s1029Added }
                .mapNotNull { (path, hash) -> hash?.let { path to it } }.toMap(),
            PostS6ApprovedDelta.project(to + s1029Added, ledger))
    }

    @Test fun S1029_F02_pinFailsFirstForEveryChangedTail() {
        val text = rawS1029.toString(Charsets.UTF_8)
        val pin = pinS1029
        assertEquals(emptyList<String>(), errorsRaw(text, pin))
        val start = text.lastIndexOf("\"id\": \"S10-29\"")
        assertTrue(start >= 0)
        val prefix = text.take(start)
        val tail = text.drop(start)
        val fields = listOf("S10-29", PostS6ApprovedDelta.S1029_PARENT, PostS6ApprovedDelta.S1029_DECISION) +
            s1029Reviewed.keys + s1029Reviewed.values.flatMap { listOf(it.str("from"), it.str("to")) } + s1029Added.keys + s1029Added.values
        for (field in fields) {
            assertTrue(field, field in tail)
            assertEquals(field, "approval-pin", errorsRaw(prefix + tail.replace(field, someHash), pin).firstOrNull())
        }
        assertEquals(listOf("approval-pin"), errorsRaw(text + " ", pin))
    }

    @Test fun S1029_F03_withoutTheFilePinEachChangeStillNeedsItsReviewedLastLink() {
        val text = rawS1029.toString(Charsets.UTF_8)
        assertEquals(emptyList<String>(), errorsRaw(text))
        val start = text.lastIndexOf("\"id\": \"S10-29\"")
        assertTrue(start >= 0)
        val prefix = text.take(start)
        val tail = text.drop(start)
        fun edited(label: String, old: String, new: String): List<String> {
            assertEquals("S10-29 premise: $label occurs once in the unit", 2, tail.split(old).size)
            return errorsRaw(prefix + tail.replace(old, new))
        }
        for ((path, entry) in s1029Reviewed) {
            val errors = edited("$path from", entry.str("from"), someHash)
            assertTrue("S10-29: $path must continue from its last link, got $errors", "from $path" in errors)
            assertTrue("S10-29: $path may not start from unreviewed bytes, got $errors", "krx-before-unreviewed $path" in errors)
        }
        // With no forbidden path the unit carries no exception: its id, parent, record and added hashes are bound by the file pin
        // alone, and the added bytes by the actual sources (F04).
        for ((label, edit) in listOf(
            "unit" to ("\"id\": \"S10-29\"" to "\"id\": \"S10-29-probe\""),
            "parent" to (PostS6ApprovedDelta.S1029_PARENT to "0".repeat(39) + "1"),
            "approval" to (PostS6ApprovedDelta.S1029_DECISION to someHash)
        ) + s1029Added.map { (path, hash) -> "$path hash" to (hash to someHash) }) {
            assertEquals("S10-29: a different $label alone is caught by the pin only", emptyList<String>(), edited(label, edit.first, edit.second))
        }
    }

    @Test fun S1029_F04_contaminatedSourcesAreRejectedAndStayVisible() {
        val actual = sourcesS1029
        val ledger = ledgerS1029
        assertEquals(emptyList<String>(), PostS6ApprovedDelta.actualErrors(ledger, actual))
        for (path in s1029Reviewed.keys + s1029Added.keys) {
            val bytes = actual.getValue(path) + "\nprivate const val S1029_PROBE = \"krx\"\n".toByteArray()
            assertEquals(path, listOf("actual-hash $path", "krx-reference $path"), PostS6ApprovedDelta.actualErrors(ledger, actual + (path to bytes)))
            val comment = actual.getValue(path) + "\n// krx\n".toByteArray()
            assertEquals("S10-29: a KRX word in a comment only: $path", listOf("actual-hash $path"),
                PostS6ApprovedDelta.actualErrors(ledger, actual + (path to comment)))
            val hash = PostS6ApprovedDelta.sha(bytes)
            assertEquals(path, mapOf(path to hash), PostS6ApprovedDelta.project(mapOf(path to hash), ledger))
        }
    }

    // S10-30 is the UI polish r5's commit (the rates fullscreen centred under its header, Citi left out of the free
    // bank rows, the order sheet's hint and reset, no 원 after the tether alert price; S6 scope decision R4c/S10/s10_9/release_review/decision_s1030_s6_scope.r1.md).
    // 0 changes touch forbidden S6 surfaces.
    // 13 changes lie outside the forbidden scope and start from reviewed bytes whose comment-free text names no KRX; 2 of them
    // are first changes since the freeze. 0 paths are added outside the forbidden scope, naming no KRX outside comments.
    private val s1030Reviewed get() = mapOf<String, JsonObject>(
        base + "domain/model/RateRowRoster.kt" to changedEntry(
            "ce32b452e71b7074aafa7c03279959f5191d4d23ff31249d66e39b29e36d4a9c",
            "0b6ac169232990f5f0727870198bdf919262731ae7489ac634ed9c7989c3c7ca"),
        base + "ui/alert/SourceAlertFields.kt" to changedEntry(
            "21123c98a3831ebab093cf71b550377de5d828f2c230d8a1ad652549197c3154",
            "b5fba2ed1a5d958bf54d655b060f05133e9c9d60635354994ebc265b6755ff86"),
        base + "ui/free/FreeSnapshotRoute.kt" to changedEntry(
            "296eea13245bead6497602a3085282058776d8e86d0a4a028238ea6fd09903cf",
            "8d9b6098930e797200e31e2a0c7c632a72e02cf3fb4afea4fa460b4c655d828a"),
        base + "ui/free/FreeSnapshotScreen.kt" to changedEntry(
            "13efd7803137afc6e951c620363b451b832dcbf0cce33861101e8337b8079496",
            "3c4e64436a8dc4baaf564130abdba4c782215df195ee8a102d2f6f0514f4a49f"),
        base + "ui/free/FreeSnapshotUiState.kt" to changedEntry(
            "9d007d3c888f0e80097fa87be62dfe22badaa5ad3fee6a4e7641fbc58442f8e1",
            "b2c1239316a0feb0fb106c4869b678c5535c5c78c49e3c496d6a9315aee33338"),
        base + "ui/free/FreeSnapshotViewModel.kt" to changedEntry(
            "dd687cb0b25fd5500502ea882f1f2e64754cfcc9d7242de3d0be6039b37ef711",
            "9a1ee1ed59c31a9ae66ba16a2ac04e9059c954ae9bdff49bdda7eae58e24a11e"),
        base + "ui/premium/PremiumTopicConsumer.kt" to changedEntry(
            "79e4bdfbb383da56e36f3a363a537e03cfa30d333b2c948a4b1cf2053455d2e8",
            "6ade4553675a693548ae5d00a496e95f27e7d5120ded418e6fe61a832cbcdfaf"),
        base + "ui/premium/PremiumTopicPresenter.kt" to changedEntry(
            "f86730a10541d2dac388056e95b1402a465f379ea2013fc46ad9688ebddb044d",
            "a383cfe69f287743632906df404362fd5b2496a29844ffcdce3143391dd84554"),
        base + "ui/premium/view/PremiumTopicRoute.kt" to changedEntry(
            "c262599a18ba3de7a04360ef645741ea09b0a7d46dd4090c52a600711cad1558",
            "639b5b2d9815986693b1de22c4fa71a9c4f112aa219b49c799fa6fe2d2e2d2a5"),
        base + "ui/premium/view/PremiumTopicScreen.kt" to changedEntry(
            "905a200d081e123c1324e79d4598ac5027b53fd8d175b4c5e287b3a237a2e878",
            "05d7113ebd7a459cb0bd7606679e4b926f2f168cbe0eee49c14f6da47b60e569"),
        base + "ui/rates/RateRowSources.kt" to changedEntry(
            "994381785ee84aa5755bb08dfe8575d0493b57ae3a4f349f21ba4507ce6a63c0",
            "5f307ed9a783743850eab083360289961419e79cd00096feba544ab94f486daf"),
        base + "ui/rates/view/RateRowCustomizeSheet.kt" to changedEntry(
            "a26df17dcb69e88ec1e3e7fe14657496f663e1e0ff6cf87fbb7a8999d3bd4316",
            "ec0e1ae1993a5aad482a5a24d4189efc640c5cb500cdd54436be7c72c0d8e3d0"),
        base + "ui/settings/SettingsScreen.kt" to changedEntry(
            "71a7004a1085906213ceba837cda27331446ece2d1445c9bd1aacb0b0acdf0b1",
            "a86eb5d415ac4b493c98d4563c77fdea098bf050a9e5191f161dcf30494c5764"))
    private val s1030Added get() = mapOf<String, String>(
)
    private val s1030FirstLinks = setOf<String>(
        base + "domain/model/RateRowRoster.kt",
        base + "ui/rates/RateRowSources.kt")
    private val expectedS1030 get() = JsonObject(mapOf(
        "id" to JsonPrimitive("S10-30"),
        "source_parent" to JsonPrimitive(PostS6ApprovedDelta.S1030_PARENT),
        "approval_record_sha256" to JsonPrimitive(PostS6ApprovedDelta.S1030_DECISION),
        "changed" to JsonObject(s1030Reviewed),
        "added" to JsonObject(s1030Added.mapValues { JsonPrimitive(it.value) })))

    private val pinS1029 = "06f3446e6ab0efae5f7b998507ca6fb9a3ef7f2bddf1eaf9173c75df926a05fa"
    private val rawS1029 by lazy {
        (rawS1030.toString(Charsets.UTF_8).substringBeforeLast(",\n    {\n      \"id\": \"S10-30\"") + "\n  ]\n}\n")
            .toByteArray().also { assertEquals(pinS1029, PostS6ApprovedDelta.sha(it)) }
    }
    private val jsonS1029 by lazy { Json.parseToJsonElement(rawS1029.toString(Charsets.UTF_8)).jsonObject }
    private val ledgerS1029 by lazy {
        val (found, ledger) = PostS6ApprovedDelta.parse(rawS1029, inventory, s64b, pinS1029)
        assertEquals(emptyList<String>(), found)
        checkNotNull(ledger)
    }

    /**
     * `krx/post_s6/s1030_parent_lines.json`: for each path this unit changed, the line ranges that differ from its parent and
     * the lines they held there, last range first (zero-based, half-open ranges of the current UTF-8 source lines). The restored
     * bytes are checked against the unit's `from`, so the resource vouches for nothing by itself.
     */
    private val s1030ParentLines by lazy {
        val stream = checkNotNull(javaClass.getResourceAsStream("/krx/post_s6/s1030_parent_lines.json")) { "premise: the parent lines exist" }
        val json = stream.use { Json.parseToJsonElement(it.readBytes().toString(Charsets.UTF_8)).jsonObject }
        assertEquals(setOf("schema", "parent", "files"), json.keys)
        assertEquals(JsonPrimitive(1), json["schema"])
        assertEquals(PostS6ApprovedDelta.S1030_PARENT, json.str("parent"))
        json.getValue("files").jsonObject.mapValues { (_, edits) ->
            edits.jsonArray.map { edit ->
                val (start, end, lines) = edit.jsonArray
                Triple(start.jsonPrimitive.content.toInt(), end.jsonPrimitive.content.toInt(), lines.jsonArray.map { it.jsonPrimitive.content })
            }
        }
    }

    /** Reconstruct S10-29 from the checkout: drop this unit's additions and restore each changed file's lines at 1a5794e7. */
    private val sourcesS1029 by lazy {
        val files = sourcesS1030.toMutableMap()
        for ((path, hash) in s1030Added) assertEquals(path, hash, PostS6ApprovedDelta.sha(checkNotNull(files.remove(path)) { "missing $path" }))
        assertEquals("S10-30 premise: parent lines for exactly the changed paths", s1030Reviewed.keys, s1030ParentLines.keys)
        for ((path, entry) in s1030Reviewed) {
            val bytes = files.getValue(path)
            assertEquals(path, entry.str("to"), PostS6ApprovedDelta.sha(bytes))
            files[path] = bytes.restoreLines {
                for ((start, end, original) in s1030ParentLines.getValue(path)) replaceLines(start, end, *original.toTypedArray())
            }.also { assertEquals(path, entry.str("from"), PostS6ApprovedDelta.sha(it)) }
        }
        assertEquals(emptyList<String>(), PostS6ApprovedDelta.actualErrors(ledgerS1029, files))
        files
    }

    private fun s1030NamesKrx(bytes: ByteArray) =
        Regex("(?i)krx").containsMatchIn(PostS6ApprovedDelta.codeAndStrings(bytes.toString(Charsets.UTF_8)))

    @Test fun S1030_F01_exactManifestLedgerAndSources() {
        val raw = rawS1030
        val latest = jsonS1030
        assertEquals(jsonS1029.with("units", JsonArray(jsonS1029.getValue("units").jsonArray + expectedS1030)), latest)
        assertEquals(pinS1030, PostS6ApprovedDelta.sha(raw))

        val before = ledgerS1029
        val ledger = ledgerS1030
        val from = s1030Reviewed.mapValues { it.value.str("from") }
        val to = s1030Reviewed.mapValues { it.value.str("to") }
        assertEquals("S10-30 premise: 13 changed paths and 0 added ones", listOf(13, 0), listOf(s1030Reviewed.size, s1030Added.size))
        assertTrue("S10-30 premise: no path both changed and added", (s1030Reviewed.keys intersect s1030Added.keys).isEmpty())
        val firstLinks = from.filterKeys { it !in before.original }
        assertEquals("S10-30 premise: the paths changed for the first time since the freeze", s1030FirstLinks, firstLinks.keys)
        for ((path, hash) in firstLinks) {
            assertEquals("S10-30 premise: $path starts from its S64b product base", productBase.getValue(path), hash)
            assertFalse("S10-30 premise: $path was never changed or added before", path in before.final)
        }
        for ((path, hash) in from - firstLinks.keys) assertEquals("S10-30 premise: $path continues from its last link", hash, before.final[path])
        for (path in s1030Added.keys) {
            assertFalse("S10-30 premise: $path did not exist at the freeze", path in productBase)
            assertFalse("S10-30 premise: $path was never changed or added before", path in before.final)
        }
        val addedNull: Map<String, String?> = s1030Added.mapValues { null }
        assertEquals(before.original + firstLinks + addedNull, ledger.original)
        assertEquals(before.final + to + s1030Added, ledger.final)
        assertEquals(before.lastFrom + from + addedNull, ledger.lastFrom)
        assertEquals(before.changed + firstLinks.keys, ledger.changed)
        assertEquals(before.added + s1030Added.keys, ledger.added)
        assertTrue("S10-30 premise: no changed path's last link was a pinned addition", from.keys.none { it in before.lastAddedKrx })
        assertEquals("S10-30: no path carries a pinned addition", before.lastAddedKrx, ledger.lastAddedKrx)

        fun forbidden(path: String) = path in PostS6ApprovedDelta.FORBIDDEN_PATHS || PostS6ApprovedDelta.FORBIDDEN_PREFIXES.any { path.startsWith(it) }
        for ((path, entry) in s1030Reviewed) {
            assertFalse("S10-30 premise: outside the forbidden scope: $path", forbidden(path))
            assertTrue("$path: the bytes before S10-30 are reviewed KRX-free", entry.str("from") in PostS6ApprovedDelta.NO_KRX_REVIEWED)
        }
        for (path in s1030Added.keys) assertFalse("S10-30 premise: outside the forbidden scope: $path", forbidden(path))
        assertTrue("S10-30: no core exception", PostS6ApprovedDelta.CORE_EXCEPTIONS.none { it.unitId == "S10-30" })
        assertTrue("S10-30: no path exception", PostS6ApprovedDelta.ADDED_EXCEPTIONS.none { it.unitId == "S10-30" })

        val actual = sourcesS1030
        assertEquals(emptyList<String>(), PostS6ApprovedDelta.actualErrors(ledger, actual))
        val parents = sourcesS1029
        assertEquals(actual.keys - s1030Added.keys, parents.keys)
        for (path in s1030Reviewed.keys) {
            assertFalse("S10-30: $path named no KRX outside comments", s1030NamesKrx(parents.getValue(path)))
            assertFalse("S10-30: $path names no KRX outside comments", s1030NamesKrx(actual.getValue(path)))
        }
        for (path in s1030Added.keys) assertFalse("S10-30: added $path names no KRX outside comments", s1030NamesKrx(actual.getValue(path)))
        assertEquals("S10-30: a history path at its final bytes goes back to its history hash; an added path is dropped",
            ledger.original.filterKeys { it in s1030Reviewed || it in s1030Added }
                .mapNotNull { (path, hash) -> hash?.let { path to it } }.toMap(),
            PostS6ApprovedDelta.project(to + s1030Added, ledger))
    }

    @Test fun S1030_F02_pinFailsFirstForEveryChangedTail() {
        val text = rawS1030.toString(Charsets.UTF_8)
        val pin = pinS1030
        assertEquals(emptyList<String>(), errorsRaw(text, pin))
        val start = text.lastIndexOf("\"id\": \"S10-30\"")
        assertTrue(start >= 0)
        val prefix = text.take(start)
        val tail = text.drop(start)
        val fields = listOf("S10-30", PostS6ApprovedDelta.S1030_PARENT, PostS6ApprovedDelta.S1030_DECISION) +
            s1030Reviewed.keys + s1030Reviewed.values.flatMap { listOf(it.str("from"), it.str("to")) } + s1030Added.keys + s1030Added.values
        for (field in fields) {
            assertTrue(field, field in tail)
            assertEquals(field, "approval-pin", errorsRaw(prefix + tail.replace(field, someHash), pin).firstOrNull())
        }
        assertEquals(listOf("approval-pin"), errorsRaw(text + " ", pin))
    }

    @Test fun S1030_F03_withoutTheFilePinEachChangeStillNeedsItsReviewedLastLink() {
        val text = rawS1030.toString(Charsets.UTF_8)
        assertEquals(emptyList<String>(), errorsRaw(text))
        val start = text.lastIndexOf("\"id\": \"S10-30\"")
        assertTrue(start >= 0)
        val prefix = text.take(start)
        val tail = text.drop(start)
        fun edited(label: String, old: String, new: String): List<String> {
            assertEquals("S10-30 premise: $label occurs once in the unit", 2, tail.split(old).size)
            return errorsRaw(prefix + tail.replace(old, new))
        }
        for ((path, entry) in s1030Reviewed) {
            val errors = edited("$path from", entry.str("from"), someHash)
            assertTrue("S10-30: $path must continue from its last link, got $errors", "from $path" in errors)
            assertTrue("S10-30: $path may not start from unreviewed bytes, got $errors", "krx-before-unreviewed $path" in errors)
        }
        // With no forbidden path the unit carries no exception: its id, parent, record and added hashes are bound by the file pin
        // alone, and the added bytes by the actual sources (F04).
        for ((label, edit) in listOf(
            "unit" to ("\"id\": \"S10-30\"" to "\"id\": \"S10-30-probe\""),
            "parent" to (PostS6ApprovedDelta.S1030_PARENT to "0".repeat(39) + "1"),
            "approval" to (PostS6ApprovedDelta.S1030_DECISION to someHash)
        ) + s1030Added.map { (path, hash) -> "$path hash" to (hash to someHash) }) {
            assertEquals("S10-30: a different $label alone is caught by the pin only", emptyList<String>(), edited(label, edit.first, edit.second))
        }
    }

    @Test fun S1030_F04_contaminatedSourcesAreRejectedAndStayVisible() {
        val actual = sourcesS1030
        val ledger = ledgerS1030
        assertEquals(emptyList<String>(), PostS6ApprovedDelta.actualErrors(ledger, actual))
        for (path in s1030Reviewed.keys + s1030Added.keys) {
            val bytes = actual.getValue(path) + "\nprivate const val S1030_PROBE = \"krx\"\n".toByteArray()
            assertEquals(path, listOf("actual-hash $path", "krx-reference $path"), PostS6ApprovedDelta.actualErrors(ledger, actual + (path to bytes)))
            val comment = actual.getValue(path) + "\n// krx\n".toByteArray()
            assertEquals("S10-30: a KRX word in a comment only: $path", listOf("actual-hash $path"),
                PostS6ApprovedDelta.actualErrors(ledger, actual + (path to comment)))
            val hash = PostS6ApprovedDelta.sha(bytes)
            assertEquals(path, mapOf(path to hash), PostS6ApprovedDelta.project(mapOf(path to hash), ledger))
        }
    }

    // S10-31 is the UI polish r6's commit (the alert sheets' centred titles and 52dp threshold rows, the comparison sheets'
    // repeat description and info banner, the news pull indicator that always goes back, the font scale capped at 1.1 in every
    // FXi window; S6 scope decision R4c/S10/s10_9/release_review/decision_s1031_s6_scope.r1.md).
    // 1 change touches a forbidden S6 surface: MainActivity.kt, its fifth link, under one exact core exception with its
    // comment-free KRX lines pinned; the change leaves those lines as they were.
    // 16 other changes lie outside the forbidden scope and start from reviewed bytes whose comment-free text names no KRX; 1 of
    // them are first changes since the freeze. 1 paths are added outside the forbidden scope, naming no KRX outside comments.
    private class S1031Core(val path: String, val from: String, val to: String, val krx: String)
    private val s1031Core = S1031Core(base + "MainActivity.kt",
        "7c5fe6265cb5efc227816d56a9cb7eb048e8c465fdce0285787bd4ebed089fa1",
        "00942fe7305f0f010d713045d45dc4d89ad951d7c2b9deb5ca1c1b7fd9aa3a96",
        "e61ab21d19206fde24d0b2a8d74e0e75def7397c1ac1d3be33f8514b07b725aa")
    private val s1031Reviewed get() = mapOf<String, JsonObject>(
        base + "ui/alert/BankAlertEditorFields.kt" to changedEntry(
            "b6e57dc5d699e76e4b5d80bffe6db66cbd3f8e3608767b9f6577655d394fe82a",
            "2fe249a100ea1fbbbc62c2d580de1aa3a31fc24ab630302cf36f3299fbcc89e6"),
        base + "ui/alert/ComparisonAlertDraftRules.kt" to changedEntry(
            "f40709c8f1d0c54bc7d80900fe88a35e0aae3726b7890bc8878f839ffffb265c",
            "80ac49d02f9354f93af8057abe4b3a085074210c18ecb268f0a84c94fe1e0593"),
        base + "ui/alert/ComparisonAlertEditor.kt" to changedEntry(
            "ee3c7aeff7214a8d85eb8dbdfd4a4241d1fcd5f4a87dcfd77837209afbfc07e7",
            "57f40c4e59f43dbee4a1799471a921c97396a490184f72375e2ca5a7160ae914"),
        base + "ui/alert/ComparisonAlertEditorSheet.kt" to changedEntry(
            "db8809cb95866a78c67f1b6a073a43953eb7860652b48730ddb899208e3749d3",
            "291c5eb4f8ae89988f095a08bb02f17b050278d46f65d1440ac963b15de1aba2"),
        base + "ui/alert/ComparisonAlertSection.kt" to changedEntry(
            "7d8c290750dafca78fb7892e015546fc3728bf89c7c2d517742cc232a971cedd",
            "c18da35c476ff6969abcabb27ad0bd30ba54ab8283eab40b5e72e04b49b5cbbb"),
        base + "ui/alert/SourceAlertFields.kt" to changedEntry(
            "b5fba2ed1a5d958bf54d655b060f05133e9c9d60635354994ebc265b6755ff86",
            "f2f5234d0b00558f3b6d25dc6ff944efac9b81edf6d9a1359e7208c2944607e7"),
        base + "ui/alert/ThresholdStep.kt" to changedEntry(
            "a240371dffe67a506eeeeb097df7c1f1b5ebc28b3090cc779bb0eacd55cb2c4f",
            "d1aaaf7dede0aebbb5ce72605b33dd201db73047cfbaf6d8a40099bfe9300bb6"),
        base + "ui/components/SubscribeCTA.kt" to changedEntry(
            "021037d2ec6e904c780b85698202a5ebcdb0e185dc5f0a86748f587e4970d1e2",
            "a8486bb254c76b7d952e817e2a82f087107850f7ed50c83afb63055a3da455b4"),
        base + "ui/free/FreeBankAlertPreviewSheet.kt" to changedEntry(
            "37c606ccf6b5744a91db8fe047a205094f1c3aca6585d5ea15939d6931dc56ef",
            "a2b9af061ccf51f73cececbaa2a65484303f89a5b9377eaa7ef01bf0358eae97"),
        base + "ui/free/FreeComparisonAlertPreviewSheet.kt" to changedEntry(
            "5e584d92dcfbb028c9a8ec2ef53f416d4fd5a5b4346ae9a1a96c8ec5d0d27161",
            "93305cf4f2b52e9cd18c0ceb8d230a711aef8e4015a669895ef1ccdd1d1ce43f"),
        base + "ui/free/FreeNewsTab.kt" to changedEntry(
            "372fa21e47e75443d84cc20fb2d90b81a0db23ca4ce87629f9c300448c3f5542",
            "e6c22fc4d50c18a7dad2a764a31eea56febf2b71f5ef46b158af2449c9274a71"),
        base + "ui/free/FreeSourceAlertPreviewSheet.kt" to changedEntry(
            "b454aedcb659271dd421a4637aa45226d3c29894141b45dacb6515126a1c0997",
            "c95316451e4de7fd97ed05396d3ad1ff5619009ed7b2579a9e00318f6c4e3533"),
        base + "ui/premium/view/PremiumTopicRoute.kt" to changedEntry(
            "639b5b2d9815986693b1de22c4fa71a9c4f112aa219b49c799fa6fe2d2e2d2a5",
            "0f87933e979714af1ed894e6aed10fc5dfc410b204c6ba29a1a86f2e0f21f3be"),
        base + "ui/screen/NewsTabContent.kt" to changedEntry(
            "550caa6ce6a08911af60b05d141231242231b0c389a01318ab7a8f6239c45ad0",
            "197052cd72babc01175f1d0e4bbc3eb3f872871281a0734414f30ebcf45b2d67"),
        base + "ui/theme/Theme.kt" to changedEntry(
            "d331879bcf3b0846d165cebe9a83ebfe34dba3291c1cac1f357ac7810d634a21",
            "5a87005852e523f6e2ddc1bb599142fd8bcb15eea1f0d0d8946c639e86dcfa9f"),
        base + "ui/viewmodel/NewsViewModel.kt" to changedEntry(
            "80549366a8d37041949f55304bee6dc4b9a83a546c8ec7021cd51e6ea8fef60b",
            "a421e8e66d5bcd0a0f8fb2095746d8691e8f8bdeb77c997e82d410218a7ec225"))
    private val s1031Changed get() = s1031Reviewed + (s1031Core.path to changedEntry(s1031Core.from, s1031Core.to))
    private val s1031Added get() = mapOf<String, String>(
        base + "ui/free/PreviewSheetTitleBar.kt" to "14d3e64a231e143e4d6a99aef9bff656d6dcb3a61e38cda244301ac366b3b659")
    private val s1031FirstLinks = setOf<String>(
        base + "ui/theme/Theme.kt")
    private val expectedS1031 get() = JsonObject(mapOf(
        "id" to JsonPrimitive("S10-31"),
        "source_parent" to JsonPrimitive(PostS6ApprovedDelta.S1031_PARENT),
        "approval_record_sha256" to JsonPrimitive(PostS6ApprovedDelta.S1031_DECISION),
        "changed" to JsonObject(s1031Changed),
        "added" to JsonObject(s1031Added.mapValues { JsonPrimitive(it.value) })))

    private val pinS1030 = "9de3969fe546046bb4649639f5976fdc4f82a1a44a0db0bd626c18af48645e0d"
    private val rawS1030 by lazy {
        (rawS1031.toString(Charsets.UTF_8).substringBeforeLast(",\n    {\n      \"id\": \"S10-31\"") + "\n  ]\n}\n")
            .toByteArray().also { assertEquals(pinS1030, PostS6ApprovedDelta.sha(it)) }
    }
    private val jsonS1030 by lazy { Json.parseToJsonElement(rawS1030.toString(Charsets.UTF_8)).jsonObject }
    private val ledgerS1030 by lazy {
        val (found, ledger) = PostS6ApprovedDelta.parse(rawS1030, inventory, s64b, pinS1030)
        assertEquals(emptyList<String>(), found)
        checkNotNull(ledger)
    }

    /**
     * `krx/post_s6/s1031_parent_lines.json`: for each path this unit changed, the line ranges that differ from its parent and
     * the lines they held there, last range first (zero-based, half-open ranges of the current UTF-8 source lines). The restored
     * bytes are checked against the unit's `from`, so the resource vouches for nothing by itself.
     */
    private val s1031ParentLines by lazy {
        val stream = checkNotNull(javaClass.getResourceAsStream("/krx/post_s6/s1031_parent_lines.json")) { "premise: the parent lines exist" }
        val json = stream.use { Json.parseToJsonElement(it.readBytes().toString(Charsets.UTF_8)).jsonObject }
        assertEquals(setOf("schema", "parent", "files"), json.keys)
        assertEquals(JsonPrimitive(1), json["schema"])
        assertEquals(PostS6ApprovedDelta.S1031_PARENT, json.str("parent"))
        json.getValue("files").jsonObject.mapValues { (_, edits) ->
            edits.jsonArray.map { edit ->
                val (start, end, lines) = edit.jsonArray
                Triple(start.jsonPrimitive.content.toInt(), end.jsonPrimitive.content.toInt(), lines.jsonArray.map { it.jsonPrimitive.content })
            }
        }
    }

    /** Reconstruct S10-30 from the checkout: drop this unit's additions and restore each changed file's lines at 8f83ed24. */
    private val sourcesS1030 by lazy {
        val files = sourcesS1031.toMutableMap()
        for ((path, hash) in s1031Added) assertEquals(path, hash, PostS6ApprovedDelta.sha(checkNotNull(files.remove(path)) { "missing $path" }))
        assertEquals("S10-31 premise: parent lines for exactly the changed paths", s1031Changed.keys, s1031ParentLines.keys)
        for ((path, entry) in s1031Changed) {
            val bytes = files.getValue(path)
            assertEquals(path, entry.str("to"), PostS6ApprovedDelta.sha(bytes))
            files[path] = bytes.restoreLines {
                for ((start, end, original) in s1031ParentLines.getValue(path)) replaceLines(start, end, *original.toTypedArray())
            }.also { assertEquals(path, entry.str("from"), PostS6ApprovedDelta.sha(it)) }
        }
        assertEquals(emptyList<String>(), PostS6ApprovedDelta.actualErrors(ledgerS1030, files))
        files
    }

    private fun s1031NamesKrx(bytes: ByteArray) =
        Regex("(?i)krx").containsMatchIn(PostS6ApprovedDelta.codeAndStrings(bytes.toString(Charsets.UTF_8)))

    @Test fun S1031_F01_exactManifestLedgerAndSources() {
        val raw = rawS1031
        val latest = jsonS1031
        assertEquals(jsonS1030.with("units", JsonArray(jsonS1030.getValue("units").jsonArray + expectedS1031)), latest)
        assertEquals(pinS1031, PostS6ApprovedDelta.sha(raw))

        val before = ledgerS1030
        val ledger = ledgerS1031
        val core = s1031Core
        val from = s1031Changed.mapValues { it.value.str("from") }
        val to = s1031Changed.mapValues { it.value.str("to") }
        assertEquals("S10-31 premise: 16 reviewed changes, 1 core change and 1 added paths", listOf(16, 1, 1),
            listOf(s1031Reviewed.size, s1031Changed.size - s1031Reviewed.size, s1031Added.size))
        assertFalse("S10-31 premise: the core is not among the reviewed changes", core.path in s1031Reviewed)
        assertTrue("S10-31 premise: no path both changed and added", (s1031Changed.keys intersect s1031Added.keys).isEmpty())
        val firstLinks = from.filterKeys { it !in before.original }
        assertEquals("S10-31 premise: the paths changed for the first time since the freeze", s1031FirstLinks, firstLinks.keys)
        for ((path, hash) in firstLinks) {
            assertEquals("S10-31 premise: $path starts from its S64b product base", productBase.getValue(path), hash)
            assertFalse("S10-31 premise: $path was never changed or added before", path in before.final)
        }
        for ((path, hash) in from - firstLinks.keys) assertEquals("S10-31 premise: $path continues from its last link", hash, before.final[path])
        assertTrue("S10-31 premise: MainActivity.kt continues an earlier link", core.path in before.changed && core.path !in firstLinks)
        for (path in s1031Added.keys) {
            assertFalse("S10-31 premise: $path did not exist at the freeze", path in productBase)
            assertFalse("S10-31 premise: $path was never changed or added before", path in before.final)
        }
        val addedNull: Map<String, String?> = s1031Added.mapValues { null }
        assertEquals(before.original + firstLinks + addedNull, ledger.original)
        assertEquals(before.final + to + s1031Added, ledger.final)
        assertEquals(before.lastFrom + from + addedNull, ledger.lastFrom)
        assertEquals(before.changed + firstLinks.keys, ledger.changed)
        assertEquals(before.added + s1031Added.keys, ledger.added)
        assertTrue("S10-31 premise: no changed path's last link was a pinned addition", from.keys.none { it in before.lastAddedKrx })
        assertEquals("S10-31: no path carries a pinned addition", before.lastAddedKrx, ledger.lastAddedKrx)

        fun forbidden(path: String) = path in PostS6ApprovedDelta.FORBIDDEN_PATHS || PostS6ApprovedDelta.FORBIDDEN_PREFIXES.any { path.startsWith(it) }
        for ((path, entry) in s1031Reviewed) {
            assertFalse("S10-31 premise: outside the forbidden scope: $path", forbidden(path))
            assertTrue("$path: the bytes before S10-31 are reviewed KRX-free", entry.str("from") in PostS6ApprovedDelta.NO_KRX_REVIEWED)
        }
        for (path in s1031Added.keys) assertFalse("S10-31 premise: outside the forbidden scope: $path", forbidden(path))
        assertTrue("S10-31 premise: a forbidden S6 surface: ${core.path}", forbidden(core.path))
        assertFalse("${core.path}: an excepted path's parent is not on the KRX-free list", core.from in PostS6ApprovedDelta.NO_KRX_REVIEWED)
        assertEquals("S10-31: one core exception, for MainActivity.kt alone",
            listOf(listOf(PostS6ApprovedDelta.S1031_PARENT, PostS6ApprovedDelta.S1031_DECISION, core.path, core.from, core.to, core.krx)),
            PostS6ApprovedDelta.CORE_EXCEPTIONS.filter { it.unitId == "S10-31" }
                .map { listOf(it.sourceParent, it.approvalRecordSha256, it.path, it.from, it.to, it.krxLinesSha256) })
        assertTrue("S10-31: no path exception", PostS6ApprovedDelta.ADDED_EXCEPTIONS.none { it.unitId == "S10-31" })

        val actual = sourcesS1031
        assertEquals(emptyList<String>(), PostS6ApprovedDelta.actualErrors(ledger, actual))
        val parents = sourcesS1030
        assertEquals(actual.keys - s1031Added.keys, parents.keys)
        for (path in s1031Reviewed.keys) {
            assertFalse("S10-31: $path named no KRX outside comments", s1031NamesKrx(parents.getValue(path)))
            assertFalse("S10-31: $path names no KRX outside comments", s1031NamesKrx(actual.getValue(path)))
        }
        for (path in s1031Added.keys) assertFalse("S10-31: added $path names no KRX outside comments", s1031NamesKrx(actual.getValue(path)))
        fun text(files: Map<String, ByteArray>, path: String) = files.getValue(path).toString(Charsets.UTF_8)
        assertEquals(core.path, core.to, PostS6ApprovedDelta.sha(actual.getValue(core.path)))
        assertEquals(core.path, core.from, PostS6ApprovedDelta.sha(parents.getValue(core.path)))
        assertEquals(core.path, core.krx, PostS6ApprovedDelta.krxLinesSha256(text(actual, core.path)))
        assertEquals("S10-31: ${core.path} keeps its parent's KRX lines", core.krx, PostS6ApprovedDelta.krxLinesSha256(text(parents, core.path)))
        assertEquals("S10-31: a history path at its final bytes goes back to its history hash; an added path is dropped",
            ledger.original.filterKeys { it in s1031Changed || it in s1031Added }
                .mapNotNull { (path, hash) -> hash?.let { path to it } }.toMap(),
            PostS6ApprovedDelta.project(to + s1031Added, ledger))
    }

    @Test fun S1031_F02_pinFailsFirstForEveryChangedTail() {
        val text = rawS1031.toString(Charsets.UTF_8)
        val pin = pinS1031
        assertEquals(emptyList<String>(), errorsRaw(text, pin))
        val start = text.lastIndexOf("\"id\": \"S10-31\"")
        assertTrue(start >= 0)
        val prefix = text.take(start)
        val tail = text.drop(start)
        val fields = listOf("S10-31", PostS6ApprovedDelta.S1031_PARENT, PostS6ApprovedDelta.S1031_DECISION) +
            s1031Changed.keys + s1031Changed.values.flatMap { listOf(it.str("from"), it.str("to")) } + s1031Added.keys + s1031Added.values
        for (field in fields) {
            assertTrue(field, field in tail)
            assertEquals(field, "approval-pin", errorsRaw(prefix + tail.replace(field, someHash), pin).firstOrNull())
        }
        assertEquals(listOf("approval-pin"), errorsRaw(text + " ", pin))
    }

    @Test fun S1031_F03_withoutTheFilePinEachFieldStillBindsItsRule() {
        val text = rawS1031.toString(Charsets.UTF_8)
        assertEquals(emptyList<String>(), errorsRaw(text))
        val start = text.lastIndexOf("\"id\": \"S10-31\"")
        assertTrue(start >= 0)
        val prefix = text.take(start)
        val tail = text.drop(start)
        val core = s1031Core
        fun edited(label: String, old: String, new: String): List<String> {
            assertEquals("S10-31 premise: $label occurs once in the unit", 2, tail.split(old).size)
            return errorsRaw(prefix + tail.replace(old, new))
        }
        for ((path, entry) in s1031Reviewed) {
            val errors = edited("$path from", entry.str("from"), someHash)
            assertTrue("S10-31: $path must continue from its last link, got $errors", "from $path" in errors)
            assertTrue("S10-31: $path may not start from unreviewed bytes, got $errors", "krx-before-unreviewed $path" in errors)
        }
        // The unit's id, parent and record bind the core exception; the reviewed changes and the added hashes are bound by the
        // file pin alone there, and the added bytes by the actual sources (F04).
        for ((label, edit) in listOf(
            "unit" to ("\"id\": \"S10-31\"" to "\"id\": \"S10-31-probe\""),
            "parent" to (PostS6ApprovedDelta.S1031_PARENT to "0".repeat(39) + "1"),
            "approval" to (PostS6ApprovedDelta.S1031_DECISION to someHash)
        )) {
            val errors = edited(label, edit.first, edit.second)
            assertTrue("S10-31: a different $label is not excepted for ${core.path}, got $errors", "forbidden ${core.path}" in errors)
            assertTrue("S10-31: a different $label touches only the core, got $errors", errors.all { it.endsWith(" ${core.path}") })
        }
        for ((path, hash) in s1031Added) {
            assertEquals("S10-31: a different $path hash alone is caught by the pin only", emptyList<String>(), edited("$path hash", hash, someHash))
        }
        for ((label, old) in listOf("from" to core.from, "to" to core.to)) {
            val errors = edited("${core.path} $label", old, someHash)
            assertTrue("S10-31: a different $label is not excepted for ${core.path}, got $errors", "forbidden ${core.path}" in errors)
        }
        val moved = core.path.removeSuffix(".kt") + "Probe.kt"
        val errors = edited("${core.path} path", "\"${core.path}\"", "\"$moved\"")
        assertTrue("S10-31: the exception does not follow ${core.path} to another path, got $errors", "krx-before-unreviewed $moved" in errors)
    }

    @Test fun S1031_F04_contaminatedSourcesAreRejectedAndStayVisible() {
        val actual = sourcesS1031
        val ledger = ledgerS1031
        assertEquals(emptyList<String>(), PostS6ApprovedDelta.actualErrors(ledger, actual))
        val core = s1031Core.path
        for (path in s1031Reviewed.keys + s1031Added.keys + core) {
            val bytes = actual.getValue(path) + "\nprivate const val S1031_PROBE = \"krx\"\n".toByteArray()
            val rule = if (path == core) "core-krx-lines $path" else "krx-reference $path"
            assertEquals(path, listOf("actual-hash $path", rule), PostS6ApprovedDelta.actualErrors(ledger, actual + (path to bytes)))
            val comment = actual.getValue(path) + "\n// krx\n".toByteArray()
            assertEquals("S10-31: a KRX word in a comment only: $path", listOf("actual-hash $path"),
                PostS6ApprovedDelta.actualErrors(ledger, actual + (path to comment)))
            val hash = PostS6ApprovedDelta.sha(bytes)
            assertEquals(path, mapOf(path to hash), PostS6ApprovedDelta.project(mapOf(path to hash), ledger))
        }
    }

    @Test fun S1031_F05_thePinnedLinesFollowTheExactLastLink() {
        val ledger = ledgerS1031
        val actual = sourcesS1031
        val core = s1031Core
        assertTrue("S10-31 premise: MainActivity.kt names KRX outside comments", s1031NamesKrx(actual.getValue(core.path)))
        assertFalse("S10-31 premise: its pinned KRX lines are not the empty text", core.krx == PostS6ApprovedDelta.sha(ByteArray(0)))
        // Without this unit's exact last link no rule vouches for the core's KRX lines.
        val otherFrom = PostS6ApprovedDelta.Ledger(ledger.original, ledger.final, ledger.lastFrom + (core.path to someHash), ledger.lastAddedKrx)
        assertEquals("S10-31: the pin binds through the exact last link only", listOf("krx-reference ${core.path}"),
            PostS6ApprovedDelta.actualErrors(otherFrom, actual))
        val otherTo = PostS6ApprovedDelta.Ledger(ledger.original, ledger.final + (core.path to someHash), ledger.lastFrom, ledger.lastAddedKrx)
        assertTrue("S10-31: another final for the core is not excepted, got ${PostS6ApprovedDelta.actualErrors(otherTo, actual)}",
            "krx-reference ${core.path}" in PostS6ApprovedDelta.actualErrors(otherTo, actual))
    }

    // S10-32 is the UI polish r7's commit (the bank alert sheet's repeat card and note rows drawn by the parts the
    // tether, comparison and kimchi sheets use, moved to AlertSheetSharedParts.kt; S6 scope decision R4c/S10/s10_9/release_review/decision_s1032_s6_scope.r3.md).
    // 0 changes touch forbidden S6 surfaces.
    // 2 changes lie outside the forbidden scope and start from reviewed bytes whose comment-free text names no KRX; 0 of them
    // are first changes since the freeze. 1 paths are added outside the forbidden scope, naming no KRX outside comments.
    private val s1032Reviewed get() = mapOf<String, JsonObject>(
        base + "ui/alert/BankAlertEditorFields.kt" to changedEntry(
            "2fe249a100ea1fbbbc62c2d580de1aa3a31fc24ab630302cf36f3299fbcc89e6",
            "b006eb6a6310cbe79fb6604e0eadb426ed8c78544ffb2c0e44c8422b7935d90c"),
        base + "ui/alert/SourceAlertFields.kt" to changedEntry(
            "f2f5234d0b00558f3b6d25dc6ff944efac9b81edf6d9a1359e7208c2944607e7",
            "042a5c9c490536a30469cd9afa9b8433c67535f526cdc2b8ad46d9895fd6ddff"))
    private val s1032Added get() = mapOf<String, String>(
        base + "ui/alert/AlertSheetSharedParts.kt" to "419caed6e6049402597bfe170b970da08c56d13d5547f96480a0f198e619b65c")
    private val s1032FirstLinks = setOf<String>(
)
    private val expectedS1032 get() = JsonObject(mapOf(
        "id" to JsonPrimitive("S10-32"),
        "source_parent" to JsonPrimitive(PostS6ApprovedDelta.S1032_PARENT),
        "approval_record_sha256" to JsonPrimitive(PostS6ApprovedDelta.S1032_DECISION),
        "changed" to JsonObject(s1032Reviewed),
        "added" to JsonObject(s1032Added.mapValues { JsonPrimitive(it.value) })))

    private val pinS1031 = "cf1093bec238fbd82f0cb6750a202320e4fa4dbddaded362a2398b8c8dc0d7e0"
    private val rawS1031 by lazy {
        (rawS1032.toString(Charsets.UTF_8).substringBeforeLast(",\n    {\n      \"id\": \"S10-32\"") + "\n  ]\n}\n")
            .toByteArray().also { assertEquals(pinS1031, PostS6ApprovedDelta.sha(it)) }
    }
    private val jsonS1031 by lazy { Json.parseToJsonElement(rawS1031.toString(Charsets.UTF_8)).jsonObject }
    private val ledgerS1031 by lazy {
        val (found, ledger) = PostS6ApprovedDelta.parse(rawS1031, inventory, s64b, pinS1031)
        assertEquals(emptyList<String>(), found)
        checkNotNull(ledger)
    }

    /**
     * `krx/post_s6/s1032_parent_lines.json`: for each path this unit changed, the line ranges that differ from its parent and
     * the lines they held there, last range first (zero-based, half-open ranges of the current UTF-8 source lines). The restored
     * bytes are checked against the unit's `from`, so the resource vouches for nothing by itself.
     */
    private val s1032ParentLines by lazy {
        val stream = checkNotNull(javaClass.getResourceAsStream("/krx/post_s6/s1032_parent_lines.json")) { "premise: the parent lines exist" }
        val json = stream.use { Json.parseToJsonElement(it.readBytes().toString(Charsets.UTF_8)).jsonObject }
        assertEquals(setOf("schema", "parent", "files"), json.keys)
        assertEquals(JsonPrimitive(1), json["schema"])
        assertEquals(PostS6ApprovedDelta.S1032_PARENT, json.str("parent"))
        json.getValue("files").jsonObject.mapValues { (_, edits) ->
            edits.jsonArray.map { edit ->
                val (start, end, lines) = edit.jsonArray
                Triple(start.jsonPrimitive.content.toInt(), end.jsonPrimitive.content.toInt(), lines.jsonArray.map { it.jsonPrimitive.content })
            }
        }
    }

    /** Reconstruct S10-31 from the checkout: drop this unit's additions and restore each changed file's lines at e420fab4. */
    private val sourcesS1031 by lazy {
        val files = sourcesS1032.toMutableMap()
        for ((path, hash) in s1032Added) assertEquals(path, hash, PostS6ApprovedDelta.sha(checkNotNull(files.remove(path)) { "missing $path" }))
        assertEquals("S10-32 premise: parent lines for exactly the changed paths", s1032Reviewed.keys, s1032ParentLines.keys)
        for ((path, entry) in s1032Reviewed) {
            val bytes = files.getValue(path)
            assertEquals(path, entry.str("to"), PostS6ApprovedDelta.sha(bytes))
            files[path] = bytes.restoreLines {
                for ((start, end, original) in s1032ParentLines.getValue(path)) replaceLines(start, end, *original.toTypedArray())
            }.also { assertEquals(path, entry.str("from"), PostS6ApprovedDelta.sha(it)) }
        }
        assertEquals(emptyList<String>(), PostS6ApprovedDelta.actualErrors(ledgerS1031, files))
        files
    }

    private fun s1032NamesKrx(bytes: ByteArray) =
        Regex("(?i)krx").containsMatchIn(PostS6ApprovedDelta.codeAndStrings(bytes.toString(Charsets.UTF_8)))

    @Test fun S1032_F01_exactManifestLedgerAndSources() {
        val raw = rawS1032
        val latest = jsonS1032
        assertEquals(jsonS1031.with("units", JsonArray(jsonS1031.getValue("units").jsonArray + expectedS1032)), latest)
        assertEquals(pinS1032, PostS6ApprovedDelta.sha(raw))

        val before = ledgerS1031
        val ledger = ledgerS1032
        val from = s1032Reviewed.mapValues { it.value.str("from") }
        val to = s1032Reviewed.mapValues { it.value.str("to") }
        assertEquals("S10-32 premise: 2 changed paths and 1 added ones", listOf(2, 1), listOf(s1032Reviewed.size, s1032Added.size))
        assertTrue("S10-32 premise: no path both changed and added", (s1032Reviewed.keys intersect s1032Added.keys).isEmpty())
        val firstLinks = from.filterKeys { it !in before.original }
        assertEquals("S10-32 premise: the paths changed for the first time since the freeze", s1032FirstLinks, firstLinks.keys)
        for ((path, hash) in firstLinks) {
            assertEquals("S10-32 premise: $path starts from its S64b product base", productBase.getValue(path), hash)
            assertFalse("S10-32 premise: $path was never changed or added before", path in before.final)
        }
        for ((path, hash) in from - firstLinks.keys) assertEquals("S10-32 premise: $path continues from its last link", hash, before.final[path])
        for (path in s1032Added.keys) {
            assertFalse("S10-32 premise: $path did not exist at the freeze", path in productBase)
            assertFalse("S10-32 premise: $path was never changed or added before", path in before.final)
        }
        val addedNull: Map<String, String?> = s1032Added.mapValues { null }
        assertEquals(before.original + firstLinks + addedNull, ledger.original)
        assertEquals(before.final + to + s1032Added, ledger.final)
        assertEquals(before.lastFrom + from + addedNull, ledger.lastFrom)
        assertEquals(before.changed + firstLinks.keys, ledger.changed)
        assertEquals(before.added + s1032Added.keys, ledger.added)
        assertTrue("S10-32 premise: no changed path's last link was a pinned addition", from.keys.none { it in before.lastAddedKrx })
        assertEquals("S10-32: no path carries a pinned addition", before.lastAddedKrx, ledger.lastAddedKrx)

        fun forbidden(path: String) = path in PostS6ApprovedDelta.FORBIDDEN_PATHS || PostS6ApprovedDelta.FORBIDDEN_PREFIXES.any { path.startsWith(it) }
        for ((path, entry) in s1032Reviewed) {
            assertFalse("S10-32 premise: outside the forbidden scope: $path", forbidden(path))
            assertTrue("$path: the bytes before S10-32 are reviewed KRX-free", entry.str("from") in PostS6ApprovedDelta.NO_KRX_REVIEWED)
        }
        for (path in s1032Added.keys) assertFalse("S10-32 premise: outside the forbidden scope: $path", forbidden(path))
        assertTrue("S10-32: no core exception", PostS6ApprovedDelta.CORE_EXCEPTIONS.none { it.unitId == "S10-32" })
        assertTrue("S10-32: no path exception", PostS6ApprovedDelta.ADDED_EXCEPTIONS.none { it.unitId == "S10-32" })

        val actual = sourcesS1032
        assertEquals(emptyList<String>(), PostS6ApprovedDelta.actualErrors(ledger, actual))
        val parents = sourcesS1031
        assertEquals(actual.keys - s1032Added.keys, parents.keys)
        for (path in s1032Reviewed.keys) {
            assertFalse("S10-32: $path named no KRX outside comments", s1032NamesKrx(parents.getValue(path)))
            assertFalse("S10-32: $path names no KRX outside comments", s1032NamesKrx(actual.getValue(path)))
        }
        for (path in s1032Added.keys) assertFalse("S10-32: added $path names no KRX outside comments", s1032NamesKrx(actual.getValue(path)))
        assertEquals("S10-32: a history path at its final bytes goes back to its history hash; an added path is dropped",
            ledger.original.filterKeys { it in s1032Reviewed || it in s1032Added }
                .mapNotNull { (path, hash) -> hash?.let { path to it } }.toMap(),
            PostS6ApprovedDelta.project(to + s1032Added, ledger))
    }

    @Test fun S1032_F02_pinFailsFirstForEveryChangedTail() {
        val text = rawS1032.toString(Charsets.UTF_8)
        val pin = pinS1032
        assertEquals(emptyList<String>(), errorsRaw(text, pin))
        val start = text.lastIndexOf("\"id\": \"S10-32\"")
        assertTrue(start >= 0)
        val prefix = text.take(start)
        val tail = text.drop(start)
        val fields = listOf("S10-32", PostS6ApprovedDelta.S1032_PARENT, PostS6ApprovedDelta.S1032_DECISION) +
            s1032Reviewed.keys + s1032Reviewed.values.flatMap { listOf(it.str("from"), it.str("to")) } + s1032Added.keys + s1032Added.values
        for (field in fields) {
            assertTrue(field, field in tail)
            assertEquals(field, "approval-pin", errorsRaw(prefix + tail.replace(field, someHash), pin).firstOrNull())
        }
        assertEquals(listOf("approval-pin"), errorsRaw(text + " ", pin))
    }

    @Test fun S1032_F03_withoutTheFilePinEachChangeStillNeedsItsReviewedLastLink() {
        val text = rawS1032.toString(Charsets.UTF_8)
        assertEquals(emptyList<String>(), errorsRaw(text))
        val start = text.lastIndexOf("\"id\": \"S10-32\"")
        assertTrue(start >= 0)
        val prefix = text.take(start)
        val tail = text.drop(start)
        fun edited(label: String, old: String, new: String): List<String> {
            assertEquals("S10-32 premise: $label occurs once in the unit", 2, tail.split(old).size)
            return errorsRaw(prefix + tail.replace(old, new))
        }
        for ((path, entry) in s1032Reviewed) {
            val errors = edited("$path from", entry.str("from"), someHash)
            assertTrue("S10-32: $path must continue from its last link, got $errors", "from $path" in errors)
            assertTrue("S10-32: $path may not start from unreviewed bytes, got $errors", "krx-before-unreviewed $path" in errors)
        }
        // With no forbidden path the unit carries no exception: its id, parent, record and added hashes are bound by the file pin
        // alone, and the added bytes by the actual sources (F04).
        for ((label, edit) in listOf(
            "unit" to ("\"id\": \"S10-32\"" to "\"id\": \"S10-32-probe\""),
            "parent" to (PostS6ApprovedDelta.S1032_PARENT to "0".repeat(39) + "1"),
            "approval" to (PostS6ApprovedDelta.S1032_DECISION to someHash)
        ) + s1032Added.map { (path, hash) -> "$path hash" to (hash to someHash) }) {
            assertEquals("S10-32: a different $label alone is caught by the pin only", emptyList<String>(), edited(label, edit.first, edit.second))
        }
    }

    @Test fun S1032_F04_contaminatedSourcesAreRejectedAndStayVisible() {
        val actual = sourcesS1032
        val ledger = ledgerS1032
        assertEquals(emptyList<String>(), PostS6ApprovedDelta.actualErrors(ledger, actual))
        for (path in s1032Reviewed.keys + s1032Added.keys) {
            val bytes = actual.getValue(path) + "\nprivate const val S1032_PROBE = \"krx\"\n".toByteArray()
            assertEquals(path, listOf("actual-hash $path", "krx-reference $path"), PostS6ApprovedDelta.actualErrors(ledger, actual + (path to bytes)))
            val comment = actual.getValue(path) + "\n// krx\n".toByteArray()
            assertEquals("S10-32: a KRX word in a comment only: $path", listOf("actual-hash $path"),
                PostS6ApprovedDelta.actualErrors(ledger, actual + (path to comment)))
            val hash = PostS6ApprovedDelta.sha(bytes)
            assertEquals(path, mapOf(path to hash), PostS6ApprovedDelta.project(mapOf(path to hash), ledger))
        }
    }

    // S10-34 is the UI polish r8's commit (the bank and tether alert sheets' threshold row puts the condition button
    // under the field when the window leaves the field too narrow for 8888.88; S6 scope decision R4c/S10/s10_9/release_review/decision_s1034_s6_scope.r1.md).
    // 0 changes touch forbidden S6 surfaces.
    // 3 changes lie outside the forbidden scope and start from reviewed bytes whose comment-free text names no KRX; 0 of them
    // are first changes since the freeze. 0 paths are added outside the forbidden scope, naming no KRX outside comments.
    private val s1034Reviewed get() = mapOf<String, JsonObject>(
        base + "ui/alert/BankAlertEditorFields.kt" to changedEntry(
            "b006eb6a6310cbe79fb6604e0eadb426ed8c78544ffb2c0e44c8422b7935d90c",
            "d2e3d449bffaab608449c8b4c0c4340a7bb8944b90143c1343baac1a3677d04e"),
        base + "ui/alert/SourceAlertFields.kt" to changedEntry(
            "042a5c9c490536a30469cd9afa9b8433c67535f526cdc2b8ad46d9895fd6ddff",
            "8aaf8de8ae21f6f28dd126a628e8a3beafe2bebd66aa9b0515b20dd9063b07bf"),
        base + "ui/alert/ThresholdStep.kt" to changedEntry(
            "d1aaaf7dede0aebbb5ce72605b33dd201db73047cfbaf6d8a40099bfe9300bb6",
            "fe78a520f6d1336f3fd42018418300ad1c98fa1a8d885e3a259d43df119e5436"))
    private val s1034Added get() = mapOf<String, String>(
)
    private val s1034FirstLinks = setOf<String>(
)
    private val expectedS1034 get() = JsonObject(mapOf(
        "id" to JsonPrimitive("S10-34"),
        "source_parent" to JsonPrimitive(PostS6ApprovedDelta.S1034_PARENT),
        "approval_record_sha256" to JsonPrimitive(PostS6ApprovedDelta.S1034_DECISION),
        "changed" to JsonObject(s1034Reviewed),
        "added" to JsonObject(s1034Added.mapValues { JsonPrimitive(it.value) })))

    private val pinS1032 = "24bc4eb5d895aef2686238998d74521cb9d469778985da4e275313633e994bb5"
    private val rawS1032 by lazy {
        (rawS1034.toString(Charsets.UTF_8).substringBeforeLast(",\n    {\n      \"id\": \"S10-34\"") + "\n  ]\n}\n")
            .toByteArray().also { assertEquals(pinS1032, PostS6ApprovedDelta.sha(it)) }
    }
    private val jsonS1032 by lazy { Json.parseToJsonElement(rawS1032.toString(Charsets.UTF_8)).jsonObject }
    private val ledgerS1032 by lazy {
        val (found, ledger) = PostS6ApprovedDelta.parse(rawS1032, inventory, s64b, pinS1032)
        assertEquals(emptyList<String>(), found)
        checkNotNull(ledger)
    }

    /**
     * `krx/post_s6/s1034_parent_lines.json`: for each path this unit changed, the line ranges that differ from its parent and
     * the lines they held there, last range first (zero-based, half-open ranges of the current UTF-8 source lines). The restored
     * bytes are checked against the unit's `from`, so the resource vouches for nothing by itself.
     */
    private val s1034ParentLines by lazy {
        val stream = checkNotNull(javaClass.getResourceAsStream("/krx/post_s6/s1034_parent_lines.json")) { "premise: the parent lines exist" }
        val json = stream.use { Json.parseToJsonElement(it.readBytes().toString(Charsets.UTF_8)).jsonObject }
        assertEquals(setOf("schema", "parent", "files"), json.keys)
        assertEquals(JsonPrimitive(1), json["schema"])
        assertEquals(PostS6ApprovedDelta.S1034_PARENT, json.str("parent"))
        json.getValue("files").jsonObject.mapValues { (_, edits) ->
            edits.jsonArray.map { edit ->
                val (start, end, lines) = edit.jsonArray
                Triple(start.jsonPrimitive.content.toInt(), end.jsonPrimitive.content.toInt(), lines.jsonArray.map { it.jsonPrimitive.content })
            }
        }
    }

    /** Reconstruct S10-32 from the checkout: drop this unit's additions and restore each changed file's lines at 07be1d52. */
    private val sourcesS1032 by lazy {
        val files = sourcesS1034.toMutableMap()
        for ((path, hash) in s1034Added) assertEquals(path, hash, PostS6ApprovedDelta.sha(checkNotNull(files.remove(path)) { "missing $path" }))
        assertEquals("S10-34 premise: parent lines for exactly the changed paths", s1034Reviewed.keys, s1034ParentLines.keys)
        for ((path, entry) in s1034Reviewed) {
            val bytes = files.getValue(path)
            assertEquals(path, entry.str("to"), PostS6ApprovedDelta.sha(bytes))
            files[path] = bytes.restoreLines {
                for ((start, end, original) in s1034ParentLines.getValue(path)) replaceLines(start, end, *original.toTypedArray())
            }.also { assertEquals(path, entry.str("from"), PostS6ApprovedDelta.sha(it)) }
        }
        assertEquals(emptyList<String>(), PostS6ApprovedDelta.actualErrors(ledgerS1032, files))
        files
    }

    private fun s1034NamesKrx(bytes: ByteArray) =
        Regex("(?i)krx").containsMatchIn(PostS6ApprovedDelta.codeAndStrings(bytes.toString(Charsets.UTF_8)))

    @Test fun S1034_F01_exactManifestLedgerAndSources() {
        val raw = rawS1034
        val latest = jsonS1034
        assertEquals(jsonS1032.with("units", JsonArray(jsonS1032.getValue("units").jsonArray + expectedS1034)), latest)
        assertEquals(pinS1034, PostS6ApprovedDelta.sha(raw))

        val before = ledgerS1032
        val ledger = ledgerS1034
        val from = s1034Reviewed.mapValues { it.value.str("from") }
        val to = s1034Reviewed.mapValues { it.value.str("to") }
        assertEquals("S10-34 premise: 3 changed paths and 0 added ones", listOf(3, 0), listOf(s1034Reviewed.size, s1034Added.size))
        assertTrue("S10-34 premise: no path both changed and added", (s1034Reviewed.keys intersect s1034Added.keys).isEmpty())
        val firstLinks = from.filterKeys { it !in before.original }
        assertEquals("S10-34 premise: the paths changed for the first time since the freeze", s1034FirstLinks, firstLinks.keys)
        for ((path, hash) in firstLinks) {
            assertEquals("S10-34 premise: $path starts from its S64b product base", productBase.getValue(path), hash)
            assertFalse("S10-34 premise: $path was never changed or added before", path in before.final)
        }
        for ((path, hash) in from - firstLinks.keys) assertEquals("S10-34 premise: $path continues from its last link", hash, before.final[path])
        for (path in s1034Added.keys) {
            assertFalse("S10-34 premise: $path did not exist at the freeze", path in productBase)
            assertFalse("S10-34 premise: $path was never changed or added before", path in before.final)
        }
        val addedNull: Map<String, String?> = s1034Added.mapValues { null }
        assertEquals(before.original + firstLinks + addedNull, ledger.original)
        assertEquals(before.final + to + s1034Added, ledger.final)
        assertEquals(before.lastFrom + from + addedNull, ledger.lastFrom)
        assertEquals(before.changed + firstLinks.keys, ledger.changed)
        assertEquals(before.added + s1034Added.keys, ledger.added)
        assertTrue("S10-34 premise: no changed path's last link was a pinned addition", from.keys.none { it in before.lastAddedKrx })
        assertEquals("S10-34: no path carries a pinned addition", before.lastAddedKrx, ledger.lastAddedKrx)

        fun forbidden(path: String) = path in PostS6ApprovedDelta.FORBIDDEN_PATHS || PostS6ApprovedDelta.FORBIDDEN_PREFIXES.any { path.startsWith(it) }
        for ((path, entry) in s1034Reviewed) {
            assertFalse("S10-34 premise: outside the forbidden scope: $path", forbidden(path))
            assertTrue("$path: the bytes before S10-34 are reviewed KRX-free", entry.str("from") in PostS6ApprovedDelta.NO_KRX_REVIEWED)
        }
        for (path in s1034Added.keys) assertFalse("S10-34 premise: outside the forbidden scope: $path", forbidden(path))
        assertTrue("S10-34: no core exception", PostS6ApprovedDelta.CORE_EXCEPTIONS.none { it.unitId == "S10-34" })
        assertTrue("S10-34: no path exception", PostS6ApprovedDelta.ADDED_EXCEPTIONS.none { it.unitId == "S10-34" })

        val actual = sourcesS1034
        assertEquals(emptyList<String>(), PostS6ApprovedDelta.actualErrors(ledger, actual))
        val parents = sourcesS1032
        assertEquals(actual.keys - s1034Added.keys, parents.keys)
        for (path in s1034Reviewed.keys) {
            assertFalse("S10-34: $path named no KRX outside comments", s1034NamesKrx(parents.getValue(path)))
            assertFalse("S10-34: $path names no KRX outside comments", s1034NamesKrx(actual.getValue(path)))
        }
        for (path in s1034Added.keys) assertFalse("S10-34: added $path names no KRX outside comments", s1034NamesKrx(actual.getValue(path)))
        assertEquals("S10-34: a history path at its final bytes goes back to its history hash; an added path is dropped",
            ledger.original.filterKeys { it in s1034Reviewed || it in s1034Added }
                .mapNotNull { (path, hash) -> hash?.let { path to it } }.toMap(),
            PostS6ApprovedDelta.project(to + s1034Added, ledger))
    }

    @Test fun S1034_F02_pinFailsFirstForEveryChangedTail() {
        val text = rawS1034.toString(Charsets.UTF_8)
        val pin = pinS1034
        assertEquals(emptyList<String>(), errorsRaw(text, pin))
        val start = text.lastIndexOf("\"id\": \"S10-34\"")
        assertTrue(start >= 0)
        val prefix = text.take(start)
        val tail = text.drop(start)
        val fields = listOf("S10-34", PostS6ApprovedDelta.S1034_PARENT, PostS6ApprovedDelta.S1034_DECISION) +
            s1034Reviewed.keys + s1034Reviewed.values.flatMap { listOf(it.str("from"), it.str("to")) } + s1034Added.keys + s1034Added.values
        for (field in fields) {
            assertTrue(field, field in tail)
            assertEquals(field, "approval-pin", errorsRaw(prefix + tail.replace(field, someHash), pin).firstOrNull())
        }
        assertEquals(listOf("approval-pin"), errorsRaw(text + " ", pin))
    }

    @Test fun S1034_F03_withoutTheFilePinEachChangeStillNeedsItsReviewedLastLink() {
        val text = rawS1034.toString(Charsets.UTF_8)
        assertEquals(emptyList<String>(), errorsRaw(text))
        val start = text.lastIndexOf("\"id\": \"S10-34\"")
        assertTrue(start >= 0)
        val prefix = text.take(start)
        val tail = text.drop(start)
        fun edited(label: String, old: String, new: String): List<String> {
            assertEquals("S10-34 premise: $label occurs once in the unit", 2, tail.split(old).size)
            return errorsRaw(prefix + tail.replace(old, new))
        }
        for ((path, entry) in s1034Reviewed) {
            val errors = edited("$path from", entry.str("from"), someHash)
            assertTrue("S10-34: $path must continue from its last link, got $errors", "from $path" in errors)
            assertTrue("S10-34: $path may not start from unreviewed bytes, got $errors", "krx-before-unreviewed $path" in errors)
        }
        // With no forbidden path the unit carries no exception: its id, parent, record and added hashes are bound by the file pin
        // alone, and the added bytes by the actual sources (F04).
        for ((label, edit) in listOf(
            "unit" to ("\"id\": \"S10-34\"" to "\"id\": \"S10-34-probe\""),
            "parent" to (PostS6ApprovedDelta.S1034_PARENT to "0".repeat(39) + "1"),
            "approval" to (PostS6ApprovedDelta.S1034_DECISION to someHash)
        ) + s1034Added.map { (path, hash) -> "$path hash" to (hash to someHash) }) {
            assertEquals("S10-34: a different $label alone is caught by the pin only", emptyList<String>(), edited(label, edit.first, edit.second))
        }
    }

    @Test fun S1034_F04_contaminatedSourcesAreRejectedAndStayVisible() {
        val actual = sourcesS1034
        val ledger = ledgerS1034
        assertEquals(emptyList<String>(), PostS6ApprovedDelta.actualErrors(ledger, actual))
        for (path in s1034Reviewed.keys + s1034Added.keys) {
            val bytes = actual.getValue(path) + "\nprivate const val S1034_PROBE = \"krx\"\n".toByteArray()
            assertEquals(path, listOf("actual-hash $path", "krx-reference $path"), PostS6ApprovedDelta.actualErrors(ledger, actual + (path to bytes)))
            val comment = actual.getValue(path) + "\n// krx\n".toByteArray()
            assertEquals("S10-34: a KRX word in a comment only: $path", listOf("actual-hash $path"),
                PostS6ApprovedDelta.actualErrors(ledger, actual + (path to comment)))
            val hash = PostS6ApprovedDelta.sha(bytes)
            assertEquals(path, mapOf(path to hash), PostS6ApprovedDelta.project(mapOf(path to hash), ledger))
        }
    }

    // S10-35 is the KRX K1 commit (the 달러선물 row in the premium dollar and tether tables and their order sheets, shown only
    // while the shared switch is on and the latest access snapshot still admits this session's KRX use; user approval
    // 2026-12-15; S6 scope decision R4c/S10/s10_9/release_review/decision_s1035_s6_scope.r1.md).
    // 6 changes carry one exact core exception each with their comment-free KRX lines pinned: the forbidden S6 surface
    // TopicSessionCoordinator.kt and 5 paths outside the forbidden scope that name KRX outside comments after this unit; the
    // lines change in 6 of them. 2 other changes lie outside the forbidden scope and start from reviewed bytes whose
    // comment-free text names no KRX; 1 of all 8 changes are first changes since the freeze. No path is added.
    private class S1035Core(val path: String, val forbidden: Boolean, val fromReviewed: Boolean, val from: String, val to: String,
        val krxBefore: String, val krx: String)
    private val s1035Cores = listOf(
        S1035Core(base + "data/remote/TopicSessionCoordinator.kt", forbidden = true, fromReviewed = false,
            "8bd20b9fbba46c61f595d9ead83a4253f7dd4ed1bcb843b5b50f41e69bdd572a",
            "c59512fb7b5ca97da105d97d6b87fb6b26bdb84404d55c5b456f6a87f240daca",
            "733d7f18a8ab5b98d2c8d4571c319a57ce20e482b130148892f83f1eccdb0500",
            "218e51febc45122541127179961df0a7fc1a1baa9031cf7f2a7e71009fefc6a0"),
        S1035Core(base + "domain/model/RateRowRoster.kt", forbidden = false, fromReviewed = false,
            "0b6ac169232990f5f0727870198bdf919262731ae7489ac634ed9c7989c3c7ca",
            "5b6787d626d98b9573f5759b31fbc718d6eb86a5d8199a9874eec2caaaa84bbf",
            "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855",
            "d848671827d59bed671c923bbc061bb5f3a77e110e96630322dd1731229d6c37"),
        S1035Core(base + "ui/premium/PremiumTopicConsumer.kt", forbidden = false, fromReviewed = false,
            "6ade4553675a693548ae5d00a496e95f27e7d5120ded418e6fe61a832cbcdfaf",
            "44e19f45ae109b9f7538d373732bb15a9792afe5c20fb3a6191ca98034d6bcf7",
            "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855",
            "e938b00925a5c76098b1b76e3ce5bd0cf51e3fd367226b205feb56207c771af5"),
        S1035Core(base + "ui/premium/PremiumTopicPresenter.kt", forbidden = false, fromReviewed = false,
            "a383cfe69f287743632906df404362fd5b2496a29844ffcdce3143391dd84554",
            "4c6cf17ce972dae197380f16db89c435a622b434fe4f8f181a012b2bb649496e",
            "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855",
            "85f91b130084d07c1bc22847eb11f74eaf7ce8f4f66ddafbff8d3e7982eac95c"),
        S1035Core(base + "ui/premium/view/PremiumTopicScreen.kt", forbidden = false, fromReviewed = false,
            "05d7113ebd7a459cb0bd7606679e4b926f2f168cbe0eee49c14f6da47b60e569",
            "677f8b7bbd4ecce41043e5a0966fbd69cacf3909e69c0ad24f1e4eafafdfaac4",
            "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855",
            "8eeee50d344f940c79296b8b38d9a261e68697691a92468ccd9606af2be4a098"),
        S1035Core(base + "ui/rates/KrxRateRowProjection.kt", forbidden = false, fromReviewed = false,
            "998d433859125d8dd0c3093b38d03eee2a2cd98a2138c3a112a1684bd10d4597",
            "9704adc4857d7e75422eba7726a99892f365c3ec7e5da2692eb70aff4f6f5e26",
            "ff517383d410d5f2047f11d85207e5dcb1ba5f92ff14a79998ef447fc0bd57b6",
            "588c1929cc1457f08e20d75df3b454ec07aaa2cc84c3fbd9640dc9040ac9556e"))
    private val s1035Reviewed get() = mapOf<String, JsonObject>(
        base + "ui/premium/PremiumTopicUiState.kt" to changedEntry(
            "13057667519618504520b336c0c0fb5cf835256e72bbe356b3dcb9b970b4c94c",
            "2fc5b0e6d3c068e5bb61a83a55513d94c21760f95db72b5ed61c117fb3093058"),
        base + "ui/premium/view/PremiumTopicRoute.kt" to changedEntry(
            "0f87933e979714af1ed894e6aed10fc5dfc410b204c6ba29a1a86f2e0f21f3be",
            "7f5035c7e0dd4477cc52427c62c87f48bbdea19f02f22136c90d9bb8d5fc06b1"))
    private val s1035Changed get() = s1035Reviewed + s1035Cores.associate { it.path to changedEntry(it.from, it.to) }
    private val s1035FirstLinks = setOf<String>(
        base + "ui/rates/KrxRateRowProjection.kt")
    private val expectedS1035 get() = JsonObject(mapOf(
        "id" to JsonPrimitive("S10-35"),
        "source_parent" to JsonPrimitive(PostS6ApprovedDelta.S1035_PARENT),
        "approval_record_sha256" to JsonPrimitive(PostS6ApprovedDelta.S1035_DECISION),
        "changed" to JsonObject(s1035Changed),
        "added" to JsonObject(emptyMap())))

    private val pinS1034 = "b241d76f99cd224d9d3526d34011480968a9372c3a582dcb32cdabf7daa373e2"
    private val rawS1034 by lazy {
        (rawS1035.toString(Charsets.UTF_8).substringBeforeLast(",\n    {\n      \"id\": \"S10-35\"") + "\n  ]\n}\n")
            .toByteArray().also { assertEquals(pinS1034, PostS6ApprovedDelta.sha(it)) }
    }
    private val jsonS1034 by lazy { Json.parseToJsonElement(rawS1034.toString(Charsets.UTF_8)).jsonObject }
    private val ledgerS1034 by lazy {
        val (found, ledger) = PostS6ApprovedDelta.parse(rawS1034, inventory, s64b, pinS1034)
        assertEquals(emptyList<String>(), found)
        checkNotNull(ledger)
    }

    /**
     * `krx/post_s6/s1035_parent_lines.json`: for each path this unit changed, the line ranges that differ from its parent and
     * the lines they held there, last range first (zero-based, half-open ranges of the current UTF-8 source lines). The restored
     * bytes are checked against the unit's `from`, so the resource vouches for nothing by itself.
     */
    private val s1035ParentLines by lazy {
        val stream = checkNotNull(javaClass.getResourceAsStream("/krx/post_s6/s1035_parent_lines.json")) { "premise: the parent lines exist" }
        val json = stream.use { Json.parseToJsonElement(it.readBytes().toString(Charsets.UTF_8)).jsonObject }
        assertEquals(setOf("schema", "parent", "files"), json.keys)
        assertEquals(JsonPrimitive(1), json["schema"])
        assertEquals(PostS6ApprovedDelta.S1035_PARENT, json.str("parent"))
        json.getValue("files").jsonObject.mapValues { (_, edits) ->
            edits.jsonArray.map { edit ->
                val (start, end, lines) = edit.jsonArray
                Triple(start.jsonPrimitive.content.toInt(), end.jsonPrimitive.content.toInt(), lines.jsonArray.map { it.jsonPrimitive.content })
            }
        }
    }

    /** Reconstruct S10-34 from the checkout: restore each changed file's lines at df97668b. */
    private val sourcesS1034 by lazy {
        val files = sourcesS1035.toMutableMap()
        assertEquals("S10-35 premise: parent lines for exactly the changed paths", s1035Changed.keys, s1035ParentLines.keys)
        for ((path, entry) in s1035Changed) {
            val bytes = files.getValue(path)
            assertEquals(path, entry.str("to"), PostS6ApprovedDelta.sha(bytes))
            files[path] = bytes.restoreLines {
                for ((start, end, original) in s1035ParentLines.getValue(path)) replaceLines(start, end, *original.toTypedArray())
            }.also { assertEquals(path, entry.str("from"), PostS6ApprovedDelta.sha(it)) }
        }
        assertEquals(emptyList<String>(), PostS6ApprovedDelta.actualErrors(ledgerS1034, files))
        files
    }

    private fun s1035NamesKrx(bytes: ByteArray) =
        Regex("(?i)krx").containsMatchIn(PostS6ApprovedDelta.codeAndStrings(bytes.toString(Charsets.UTF_8)))

    private fun s1035Forbidden(path: String) =
        path in PostS6ApprovedDelta.FORBIDDEN_PATHS || PostS6ApprovedDelta.FORBIDDEN_PREFIXES.any { path.startsWith(it) }

    /** What a core path is left with when its exception no longer matches: a forbidden path, and a parent off the KRX-free list. */
    private fun s1035Lost(core: S1035Core) = listOfNotNull(
        "forbidden ${core.path}".takeIf { core.forbidden },
        "krx-before-unreviewed ${core.path}".takeIf { !core.fromReviewed })

    @Test fun S1035_F01_exactManifestLedgerAndSources() {
        val raw = rawS1035
        val latest = jsonS1035
        assertEquals(jsonS1034.with("units", JsonArray(jsonS1034.getValue("units").jsonArray + expectedS1035)), latest)
        assertEquals(pinS1035, PostS6ApprovedDelta.sha(raw))

        val before = ledgerS1034
        val ledger = ledgerS1035
        val from = s1035Changed.mapValues { it.value.str("from") }
        val to = s1035Changed.mapValues { it.value.str("to") }
        assertEquals("S10-35 premise: 2 reviewed changes and 6 core changes, one row per path", listOf(2, 6, 8),
            listOf(s1035Reviewed.size, s1035Cores.map { it.path }.toSet().size, s1035Changed.size))
        assertTrue("S10-35 premise: no core is among the reviewed changes", s1035Cores.none { it.path in s1035Reviewed })
        val firstLinks = from.filterKeys { it !in before.original }
        assertEquals("S10-35 premise: the paths changed for the first time since the freeze", s1035FirstLinks, firstLinks.keys)
        for ((path, hash) in firstLinks) {
            assertEquals("S10-35 premise: $path starts from its S64b product base", productBase.getValue(path), hash)
            assertFalse("S10-35 premise: $path was never changed or added before", path in before.final)
        }
        for ((path, hash) in from - firstLinks.keys) assertEquals("S10-35 premise: $path continues from its last link", hash, before.final[path])
        assertEquals(before.original + firstLinks, ledger.original)
        assertEquals(before.final + to, ledger.final)
        assertEquals(before.lastFrom + from, ledger.lastFrom)
        assertEquals(before.changed + firstLinks.keys, ledger.changed)
        assertEquals(before.added, ledger.added)
        assertTrue("S10-35 premise: no changed path's last link was a pinned addition", from.keys.none { it in before.lastAddedKrx })
        assertEquals("S10-35: no path carries a pinned addition", before.lastAddedKrx, ledger.lastAddedKrx)

        for ((path, entry) in s1035Reviewed) {
            assertFalse("S10-35 premise: outside the forbidden scope: $path", s1035Forbidden(path))
            assertTrue("$path: the bytes before S10-35 are reviewed KRX-free", entry.str("from") in PostS6ApprovedDelta.NO_KRX_REVIEWED)
        }
        assertEquals("S10-35 premise: TopicSessionCoordinator.kt is the one forbidden S6 surface",
            listOf(base + "data/remote/TopicSessionCoordinator.kt"), s1035Cores.filter { s1035Forbidden(it.path) }.map { it.path })
        for (core in s1035Cores) {
            assertEquals("S10-35 premise: ${core.path} is forbidden", core.forbidden, s1035Forbidden(core.path))
            assertEquals("S10-35 premise: ${core.path}'s parent on the KRX-free list", core.fromReviewed,
                core.from in PostS6ApprovedDelta.NO_KRX_REVIEWED)
        }
        val cores = PostS6ApprovedDelta.CORE_EXCEPTIONS.filter { it.unitId == "S10-35" }
        assertEquals("S10-35: one core exception per core change", s1035Cores.size, cores.size)
        assertEquals(
            s1035Cores.associate { it.path to listOf(PostS6ApprovedDelta.S1035_PARENT, PostS6ApprovedDelta.S1035_DECISION, it.from, it.to, it.krx) },
            cores.associate { it.path to listOf(it.sourceParent, it.approvalRecordSha256, it.from, it.to, it.krxLinesSha256) })
        assertTrue("S10-35: no path exception", PostS6ApprovedDelta.ADDED_EXCEPTIONS.none { it.unitId == "S10-35" })

        val actual = sourcesS1035
        assertEquals(emptyList<String>(), PostS6ApprovedDelta.actualErrors(ledger, actual))
        val parents = sourcesS1034
        assertEquals(actual.keys, parents.keys)
        for (path in s1035Reviewed.keys) {
            assertFalse("S10-35: $path named no KRX outside comments", s1035NamesKrx(parents.getValue(path)))
            assertFalse("S10-35: $path names no KRX outside comments", s1035NamesKrx(actual.getValue(path)))
        }
        fun text(files: Map<String, ByteArray>, path: String) = files.getValue(path).toString(Charsets.UTF_8)
        for (core in s1035Cores) {
            assertEquals(core.path, core.to, PostS6ApprovedDelta.sha(actual.getValue(core.path)))
            assertEquals(core.path, core.from, PostS6ApprovedDelta.sha(parents.getValue(core.path)))
            assertEquals(core.path, core.krx, PostS6ApprovedDelta.krxLinesSha256(text(actual, core.path)))
            assertEquals(core.path, core.krxBefore, PostS6ApprovedDelta.krxLinesSha256(text(parents, core.path)))
            assertTrue("S10-35: ${core.path} names KRX outside comments", s1035NamesKrx(actual.getValue(core.path)))
            assertEquals("S10-35: ${core.path}'s parent named KRX outside comments exactly when its pinned lines were not empty",
                core.krxBefore != PostS6ApprovedDelta.sha(ByteArray(0)), s1035NamesKrx(parents.getValue(core.path)))
            if (core.fromReviewed) assertFalse("S10-35: a parent on the KRX-free list named no KRX: ${core.path}",
                s1035NamesKrx(parents.getValue(core.path)))
        }
        assertEquals("S10-35: the KRX lines change in 6 of the 6 cores", 6, s1035Cores.count { it.krx != it.krxBefore })
        assertEquals("S10-35: a history path at its final bytes goes back to its history hash",
            ledger.original.filterKeys { it in s1035Changed }.mapNotNull { (path, hash) -> hash?.let { path to it } }.toMap(),
            PostS6ApprovedDelta.project(to, ledger))
    }

    @Test fun S1035_F02_pinFailsFirstForEveryChangedTail() {
        val text = rawS1035.toString(Charsets.UTF_8)
        val pin = pinS1035
        assertEquals(emptyList<String>(), errorsRaw(text, pin))
        val start = text.lastIndexOf("\"id\": \"S10-35\"")
        assertTrue(start >= 0)
        val prefix = text.take(start)
        val tail = text.drop(start)
        val fields = listOf("S10-35", PostS6ApprovedDelta.S1035_PARENT, PostS6ApprovedDelta.S1035_DECISION) +
            s1035Changed.keys + s1035Changed.values.flatMap { listOf(it.str("from"), it.str("to")) }
        for (field in fields) {
            assertTrue(field, field in tail)
            assertEquals(field, "approval-pin", errorsRaw(prefix + tail.replace(field, someHash), pin).firstOrNull())
        }
        assertEquals(listOf("approval-pin"), errorsRaw(text + " ", pin))
    }

    @Test fun S1035_F03_withoutTheFilePinEachFieldStillBindsItsRule() {
        val text = rawS1035.toString(Charsets.UTF_8)
        assertEquals(emptyList<String>(), errorsRaw(text))
        val start = text.lastIndexOf("\"id\": \"S10-35\"")
        assertTrue(start >= 0)
        val prefix = text.take(start)
        val tail = text.drop(start)
        fun edited(label: String, old: String, new: String): List<String> {
            assertEquals("S10-35 premise: $label occurs once in the unit", 2, tail.split(old).size)
            return errorsRaw(prefix + tail.replace(old, new))
        }
        assertTrue("S10-35 premise: the forbidden core is lost on any unit-wide edit", s1035Cores.any { it.forbidden })
        for ((path, entry) in s1035Reviewed) {
            val errors = edited("$path from", entry.str("from"), someHash)
            assertTrue("S10-35: $path must continue from its last link, got $errors", "from $path" in errors)
            assertTrue("S10-35: $path may not start from unreviewed bytes, got $errors", "krx-before-unreviewed $path" in errors)
        }
        // The unit's id, parent and record bind every core exception at once; the reviewed changes are bound by the file pin alone.
        for ((label, edit) in listOf(
            "unit" to ("\"id\": \"S10-35\"" to "\"id\": \"S10-35-probe\""),
            "parent" to (PostS6ApprovedDelta.S1035_PARENT to "0".repeat(39) + "1"),
            "approval" to (PostS6ApprovedDelta.S1035_DECISION to someHash)
        )) {
            assertEquals("S10-35: a different $label loses every core exception and nothing else",
                s1035Cores.flatMap { s1035Lost(it) }.toSet(), edited(label, edit.first, edit.second).toSet())
        }
        val actual = sourcesS1035
        fun moved(path: String) = path.removeSuffix(".kt") + "Probe.kt"
        for (core in s1035Cores) {
            val fromErrors = edited("${core.path} from", core.from, someHash)
            assertTrue("S10-35: ${core.path} must continue from its last link, got $fromErrors", "from ${core.path}" in fromErrors)
            assertTrue("S10-35: ${core.path} without its exact from is unreviewed, got $fromErrors",
                "krx-before-unreviewed ${core.path}" in fromErrors)
            val toErrors = edited("${core.path} to", core.to, someHash)
            assertEquals("S10-35: a different to loses ${core.path}'s exception and nothing else", s1035Lost(core).toSet(), toErrors.toSet())
            if (toErrors.isEmpty()) {
                // A parent on the KRX-free list: the manifest parses, and the actual sources still see the KRX lines.
                val (_, other) = PostS6ApprovedDelta.parse((prefix + tail.replace(core.to, someHash)).toByteArray(), inventory, s64b, null)
                assertEquals("S10-35: ${core.path} at another final is KRX-checked as any path",
                    listOf("actual-hash ${core.path}", "krx-reference ${core.path}"),
                    PostS6ApprovedDelta.actualErrors(checkNotNull(other), actual))
            }
            val pathErrors = edited("${core.path} path", "\"${core.path}\"", "\"${moved(core.path)}\"")
            assertTrue("S10-35: the exception does not follow ${core.path} to another path, got $pathErrors",
                "changed-missing ${moved(core.path)}" in pathErrors)
            if (!core.fromReviewed) assertTrue("S10-35: the moved ${core.path} starts from unreviewed bytes, got $pathErrors",
                "krx-before-unreviewed ${moved(core.path)}" in pathErrors)
        }
    }

    @Test fun S1035_F04_contaminatedSourcesAreRejectedAndStayVisible() {
        val actual = sourcesS1035
        val ledger = ledgerS1035
        assertEquals(emptyList<String>(), PostS6ApprovedDelta.actualErrors(ledger, actual))
        val cores = s1035Cores.map { it.path }.toSet()
        for (path in s1035Reviewed.keys + cores) {
            val bytes = actual.getValue(path) + "\nprivate const val S1035_PROBE = \"krx\"\n".toByteArray()
            val rule = if (path in cores) "core-krx-lines $path" else "krx-reference $path"
            assertEquals(path, listOf("actual-hash $path", rule), PostS6ApprovedDelta.actualErrors(ledger, actual + (path to bytes)))
            val comment = actual.getValue(path) + "\n// krx\n".toByteArray()
            assertEquals("S10-35: a KRX word in a comment only: $path", listOf("actual-hash $path"),
                PostS6ApprovedDelta.actualErrors(ledger, actual + (path to comment)))
            val hash = PostS6ApprovedDelta.sha(bytes)
            assertEquals(path, mapOf(path to hash), PostS6ApprovedDelta.project(mapOf(path to hash), ledger))
        }
    }

    @Test fun S1035_F05_thePinnedLinesFollowTheExactLastLink() {
        val ledger = ledgerS1035
        val actual = sourcesS1035
        for (core in s1035Cores) {
            assertFalse("S10-35 premise: ${core.path}'s pinned KRX lines are not the empty text", core.krx == PostS6ApprovedDelta.sha(ByteArray(0)))
            // Without this unit's exact last link no rule vouches for the core's KRX lines.
            val otherFrom = PostS6ApprovedDelta.Ledger(ledger.original, ledger.final, ledger.lastFrom + (core.path to someHash), ledger.lastAddedKrx)
            assertEquals("S10-35: the pin binds through the exact last link only: ${core.path}", listOf("krx-reference ${core.path}"),
                PostS6ApprovedDelta.actualErrors(otherFrom, actual))
            val otherTo = PostS6ApprovedDelta.Ledger(ledger.original, ledger.final + (core.path to someHash), ledger.lastFrom, ledger.lastAddedKrx)
            val errors = PostS6ApprovedDelta.actualErrors(otherTo, actual)
            assertTrue("S10-35: another final for ${core.path} is not excepted, got $errors", "krx-reference ${core.path}" in errors)
        }
    }

    // S10-36 is the KRX K2 commit (the tether graph's 달러선물 series: while the shared switch is on, a flip of the series'
    // exposure resets the stored KRX pair once, in the write that initialises the selection; Claude·Codex under the user's
    // delegation of 2026-12-15; S6 scope decision R4c/S10/s10_9/release_review/decision_s1036_s6_scope.r1.md).
    // 2 changes carry one exact core exception each with their comment-free KRX lines pinned: the forbidden S6 surfaces
    // GraphV2ScreenStateHolder.kt and ProcessGraphBuilder.kt, both continuing from their last link; the lines change in 2
    // of them. These 2 changes are the whole unit: no other path changes and no path is added.
    private class S1036Core(val path: String, val forbidden: Boolean, val fromReviewed: Boolean, val from: String, val to: String,
        val krxBefore: String, val krx: String)
    private val s1036Cores = listOf(
        S1036Core(base + "data/graph/ProcessGraphBuilder.kt", forbidden = true, fromReviewed = false,
            "bdabcc24a3b8212c87df1e2ba41f0bf510fd9a18ec9050d187c0f3600401df20",
            "995d7fb2c27023d2d3967400e80d0ece9737bc4dbc9d838c03ef905eef35d69c",
            "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855",
            "e85a0e385ef289d620dfc6c305009730ac07f240ee97400d34d9f78d477a5a67"),
        S1036Core(base + "ui/premium/graph/GraphV2ScreenStateHolder.kt", forbidden = true, fromReviewed = false,
            "a5fea5421878da75a9ff34212a0ad74d40c8eb4436d023b6875bae565723eec9",
            "242b7d15e46f9bc46a4c5c33f7e24185c4a92d26aabfcdd1af26a863b18f484f",
            "bcb9b80cb17402ca6336edb2a5fc13c230378b17b5ed99e237e3004c7f7b024d",
            "0cc76856995f7c47517e05bd36c6e3b4840f0bd76d7c4f23e78d916e5de67f4b"))
    private val s1036Changed get() = s1036Cores.associate { it.path to changedEntry(it.from, it.to) }
    private val expectedS1036 get() = JsonObject(mapOf(
        "id" to JsonPrimitive("S10-36"),
        "source_parent" to JsonPrimitive(PostS6ApprovedDelta.S1036_PARENT),
        "approval_record_sha256" to JsonPrimitive(PostS6ApprovedDelta.S1036_DECISION),
        "changed" to JsonObject(s1036Changed),
        "added" to JsonObject(emptyMap())))

    private val pinS1035 = "85437611a1077a5dd5c7c9cd03ca52c488b2194e9e8ef234d6063dd7a55e17bd"
    private val rawS1035 by lazy {
        (rawS1036.toString(Charsets.UTF_8).substringBeforeLast(",\n    {\n      \"id\": \"S10-36\"") + "\n  ]\n}\n")
            .toByteArray().also { assertEquals(pinS1035, PostS6ApprovedDelta.sha(it)) }
    }
    private val jsonS1035 by lazy { Json.parseToJsonElement(rawS1035.toString(Charsets.UTF_8)).jsonObject }
    private val ledgerS1035 by lazy {
        val (found, ledger) = PostS6ApprovedDelta.parse(rawS1035, inventory, s64b, pinS1035)
        assertEquals(emptyList<String>(), found)
        checkNotNull(ledger)
    }

    /**
     * `krx/post_s6/s1036_parent_lines.json`: for each path this unit changed, the line ranges that differ from its parent and
     * the lines they held there, last range first (zero-based, half-open ranges of the current UTF-8 source lines). The restored
     * bytes are checked against the unit's `from`, so the resource vouches for nothing by itself.
     */
    private val s1036ParentLines by lazy {
        val stream = checkNotNull(javaClass.getResourceAsStream("/krx/post_s6/s1036_parent_lines.json")) { "premise: the parent lines exist" }
        val json = stream.use { Json.parseToJsonElement(it.readBytes().toString(Charsets.UTF_8)).jsonObject }
        assertEquals(setOf("schema", "parent", "files"), json.keys)
        assertEquals(JsonPrimitive(1), json["schema"])
        assertEquals(PostS6ApprovedDelta.S1036_PARENT, json.str("parent"))
        json.getValue("files").jsonObject.mapValues { (_, edits) ->
            edits.jsonArray.map { edit ->
                val (start, end, lines) = edit.jsonArray
                Triple(start.jsonPrimitive.content.toInt(), end.jsonPrimitive.content.toInt(), lines.jsonArray.map { it.jsonPrimitive.content })
            }
        }
    }

    /** Reconstruct S10-35 from the checkout: restore each changed file's lines at 6c0a4832. */
    private val sourcesS1035 by lazy {
        val files = sourcesS1036.toMutableMap()
        assertEquals("S10-36 premise: parent lines for exactly the changed paths", s1036Changed.keys, s1036ParentLines.keys)
        for ((path, entry) in s1036Changed) {
            val bytes = files.getValue(path)
            assertEquals(path, entry.str("to"), PostS6ApprovedDelta.sha(bytes))
            files[path] = bytes.restoreLines {
                for ((start, end, original) in s1036ParentLines.getValue(path)) replaceLines(start, end, *original.toTypedArray())
            }.also { assertEquals(path, entry.str("from"), PostS6ApprovedDelta.sha(it)) }
        }
        assertEquals(emptyList<String>(), PostS6ApprovedDelta.actualErrors(ledgerS1035, files))
        files
    }

    private fun s1036NamesKrx(bytes: ByteArray) =
        Regex("(?i)krx").containsMatchIn(PostS6ApprovedDelta.codeAndStrings(bytes.toString(Charsets.UTF_8)))

    private fun s1036Forbidden(path: String) =
        path in PostS6ApprovedDelta.FORBIDDEN_PATHS || PostS6ApprovedDelta.FORBIDDEN_PREFIXES.any { path.startsWith(it) }

    /** What a core path is left with when its exception no longer matches: a forbidden path, and a parent off the KRX-free list. */
    private fun s1036Lost(core: S1036Core) = listOfNotNull(
        "forbidden ${core.path}".takeIf { core.forbidden },
        "krx-before-unreviewed ${core.path}".takeIf { !core.fromReviewed })

    @Test fun S1036_F01_exactManifestLedgerAndSources() {
        val raw = rawS1036
        val latest = jsonS1036
        assertEquals(jsonS1035.with("units", JsonArray(jsonS1035.getValue("units").jsonArray + expectedS1036)), latest)
        assertEquals(pinS1036, PostS6ApprovedDelta.sha(raw))

        val before = ledgerS1035
        val ledger = ledgerS1036
        val from = s1036Changed.mapValues { it.value.str("from") }
        val to = s1036Changed.mapValues { it.value.str("to") }
        assertEquals("S10-36 premise: 2 core changes, one row per path, and no other change", listOf(2, 2),
            listOf(s1036Cores.map { it.path }.toSet().size, s1036Changed.size))
        assertEquals("S10-36 premise: no path is changed for the first time since the freeze", emptySet<String>(),
            from.keys.filter { it !in before.original }.toSet())
        for ((path, hash) in from) assertEquals("S10-36 premise: $path continues from its last link", hash, before.final[path])
        assertEquals(before.original, ledger.original)
        assertEquals(before.final + to, ledger.final)
        assertEquals(before.lastFrom + from, ledger.lastFrom)
        assertEquals(before.changed, ledger.changed)
        assertEquals(before.added, ledger.added)
        assertTrue("S10-36 premise: no changed path's last link was a pinned addition", from.keys.none { it in before.lastAddedKrx })
        assertEquals("S10-36: no path carries a pinned addition", before.lastAddedKrx, ledger.lastAddedKrx)

        assertEquals("S10-36 premise: the cores are the forbidden S6 surfaces GraphV2ScreenStateHolder.kt and ProcessGraphBuilder.kt",
            setOf(base + "ui/premium/graph/GraphV2ScreenStateHolder.kt", base + "data/graph/ProcessGraphBuilder.kt"),
            s1036Cores.filter { s1036Forbidden(it.path) }.map { it.path }.toSet())
        for (core in s1036Cores) {
            assertEquals("S10-36 premise: ${core.path} is forbidden", core.forbidden, s1036Forbidden(core.path))
            assertEquals("S10-36 premise: ${core.path}'s parent on the KRX-free list", core.fromReviewed,
                core.from in PostS6ApprovedDelta.NO_KRX_REVIEWED)
        }
        val cores = PostS6ApprovedDelta.CORE_EXCEPTIONS.filter { it.unitId == "S10-36" }
        assertEquals("S10-36: one core exception per core change", s1036Cores.size, cores.size)
        assertEquals(
            s1036Cores.associate { it.path to listOf(PostS6ApprovedDelta.S1036_PARENT, PostS6ApprovedDelta.S1036_DECISION, it.from, it.to, it.krx) },
            cores.associate { it.path to listOf(it.sourceParent, it.approvalRecordSha256, it.from, it.to, it.krxLinesSha256) })
        assertTrue("S10-36: no path exception", PostS6ApprovedDelta.ADDED_EXCEPTIONS.none { it.unitId == "S10-36" })

        val actual = sourcesS1036
        assertEquals(emptyList<String>(), PostS6ApprovedDelta.actualErrors(ledger, actual))
        val parents = sourcesS1035
        assertEquals(actual.keys, parents.keys)
        assertEquals("S10-36: the reconstructed S10-35 sources differ from the checkout in the cores only", s1036Changed.keys,
            actual.filter { (path, bytes) -> !bytes.contentEquals(parents.getValue(path)) }.keys)
        fun text(files: Map<String, ByteArray>, path: String) = files.getValue(path).toString(Charsets.UTF_8)
        for (core in s1036Cores) {
            assertEquals(core.path, core.to, PostS6ApprovedDelta.sha(actual.getValue(core.path)))
            assertEquals(core.path, core.from, PostS6ApprovedDelta.sha(parents.getValue(core.path)))
            assertEquals(core.path, core.krx, PostS6ApprovedDelta.krxLinesSha256(text(actual, core.path)))
            assertEquals(core.path, core.krxBefore, PostS6ApprovedDelta.krxLinesSha256(text(parents, core.path)))
            assertTrue("S10-36: ${core.path} names KRX outside comments", s1036NamesKrx(actual.getValue(core.path)))
            assertEquals("S10-36: ${core.path}'s parent named KRX outside comments exactly when its pinned lines were not empty",
                core.krxBefore != PostS6ApprovedDelta.sha(ByteArray(0)), s1036NamesKrx(parents.getValue(core.path)))
            if (core.fromReviewed) assertFalse("S10-36: a parent on the KRX-free list named no KRX: ${core.path}",
                s1036NamesKrx(parents.getValue(core.path)))
        }
        assertEquals("S10-36: the KRX lines change in 2 of the 2 cores", 2, s1036Cores.count { it.krx != it.krxBefore })
        assertEquals("S10-36: a history path at its final bytes goes back to its history hash",
            ledger.original.filterKeys { it in s1036Changed }.mapNotNull { (path, hash) -> hash?.let { path to it } }.toMap(),
            PostS6ApprovedDelta.project(to, ledger))
    }

    @Test fun S1036_F02_pinFailsFirstForEveryChangedTail() {
        val text = rawS1036.toString(Charsets.UTF_8)
        val pin = pinS1036
        assertEquals(emptyList<String>(), errorsRaw(text, pin))
        val start = text.lastIndexOf("\"id\": \"S10-36\"")
        assertTrue(start >= 0)
        val prefix = text.take(start)
        val tail = text.drop(start)
        val fields = listOf("S10-36", PostS6ApprovedDelta.S1036_PARENT, PostS6ApprovedDelta.S1036_DECISION) +
            s1036Changed.keys + s1036Changed.values.flatMap { listOf(it.str("from"), it.str("to")) }
        for (field in fields) {
            assertTrue(field, field in tail)
            assertEquals(field, "approval-pin", errorsRaw(prefix + tail.replace(field, someHash), pin).firstOrNull())
        }
        assertEquals(listOf("approval-pin"), errorsRaw(text + " ", pin))
    }

    @Test fun S1036_F03_withoutTheFilePinEachFieldStillBindsItsRule() {
        val text = rawS1036.toString(Charsets.UTF_8)
        assertEquals(emptyList<String>(), errorsRaw(text))
        val start = text.lastIndexOf("\"id\": \"S10-36\"")
        assertTrue(start >= 0)
        val prefix = text.take(start)
        val tail = text.drop(start)
        fun edited(label: String, old: String, new: String): List<String> {
            assertEquals("S10-36 premise: $label occurs once in the unit", 2, tail.split(old).size)
            return errorsRaw(prefix + tail.replace(old, new))
        }
        assertTrue("S10-36 premise: a forbidden core is lost on any unit-wide edit", s1036Cores.any { it.forbidden })
        // The unit's id, parent and record bind every core exception at once.
        for ((label, edit) in listOf(
            "unit" to ("\"id\": \"S10-36\"" to "\"id\": \"S10-36-probe\""),
            "parent" to (PostS6ApprovedDelta.S1036_PARENT to "0".repeat(39) + "1"),
            "approval" to (PostS6ApprovedDelta.S1036_DECISION to someHash)
        )) {
            assertEquals("S10-36: a different $label loses every core exception and nothing else",
                s1036Cores.flatMap { s1036Lost(it) }.toSet(), edited(label, edit.first, edit.second).toSet())
        }
        val actual = sourcesS1036
        fun moved(path: String) = path.removeSuffix(".kt") + "Probe.kt"
        for (core in s1036Cores) {
            val fromErrors = edited("${core.path} from", core.from, someHash)
            assertTrue("S10-36: ${core.path} must continue from its last link, got $fromErrors", "from ${core.path}" in fromErrors)
            assertTrue("S10-36: ${core.path} without its exact from is unreviewed, got $fromErrors",
                "krx-before-unreviewed ${core.path}" in fromErrors)
            val toErrors = edited("${core.path} to", core.to, someHash)
            assertEquals("S10-36: a different to loses ${core.path}'s exception and nothing else", s1036Lost(core).toSet(), toErrors.toSet())
            if (toErrors.isEmpty()) {
                // A parent on the KRX-free list: the manifest parses, and the actual sources still see the KRX lines.
                val (_, other) = PostS6ApprovedDelta.parse((prefix + tail.replace(core.to, someHash)).toByteArray(), inventory, s64b, null)
                assertEquals("S10-36: ${core.path} at another final is KRX-checked as any path",
                    listOf("actual-hash ${core.path}", "krx-reference ${core.path}"),
                    PostS6ApprovedDelta.actualErrors(checkNotNull(other), actual))
            }
            val pathErrors = edited("${core.path} path", "\"${core.path}\"", "\"${moved(core.path)}\"")
            assertTrue("S10-36: the exception does not follow ${core.path} to another path, got $pathErrors",
                "changed-missing ${moved(core.path)}" in pathErrors)
            if (!core.fromReviewed) assertTrue("S10-36: the moved ${core.path} starts from unreviewed bytes, got $pathErrors",
                "krx-before-unreviewed ${moved(core.path)}" in pathErrors)
        }
    }

    @Test fun S1036_F04_contaminatedSourcesAreRejectedAndStayVisible() {
        val actual = sourcesS1036
        val ledger = ledgerS1036
        assertEquals(emptyList<String>(), PostS6ApprovedDelta.actualErrors(ledger, actual))
        for (path in s1036Cores.map { it.path }) {
            val bytes = actual.getValue(path) + "\nprivate const val S1036_PROBE = \"krx\"\n".toByteArray()
            assertEquals(path, listOf("actual-hash $path", "core-krx-lines $path"),
                PostS6ApprovedDelta.actualErrors(ledger, actual + (path to bytes)))
            val comment = actual.getValue(path) + "\n// krx\n".toByteArray()
            assertEquals("S10-36: a KRX word in a comment only: $path", listOf("actual-hash $path"),
                PostS6ApprovedDelta.actualErrors(ledger, actual + (path to comment)))
            val hash = PostS6ApprovedDelta.sha(bytes)
            assertEquals(path, mapOf(path to hash), PostS6ApprovedDelta.project(mapOf(path to hash), ledger))
        }
    }

    @Test fun S1036_F05_thePinnedLinesFollowTheExactLastLink() {
        val ledger = ledgerS1036
        val actual = sourcesS1036
        for (core in s1036Cores) {
            assertFalse("S10-36 premise: ${core.path}'s pinned KRX lines are not the empty text", core.krx == PostS6ApprovedDelta.sha(ByteArray(0)))
            // Without this unit's exact last link no rule vouches for the core's KRX lines.
            val otherFrom = PostS6ApprovedDelta.Ledger(ledger.original, ledger.final, ledger.lastFrom + (core.path to someHash), ledger.lastAddedKrx)
            assertEquals("S10-36: the pin binds through the exact last link only: ${core.path}", listOf("krx-reference ${core.path}"),
                PostS6ApprovedDelta.actualErrors(otherFrom, actual))
            val otherTo = PostS6ApprovedDelta.Ledger(ledger.original, ledger.final + (core.path to someHash), ledger.lastFrom, ledger.lastAddedKrx)
            val errors = PostS6ApprovedDelta.actualErrors(otherTo, actual)
            assertTrue("S10-36: another final for ${core.path} is not excepted, got $errors", "krx-reference ${core.path}" in errors)
        }
    }

    // S10-37 is the K3a dollar futures alert unit (S6 scope decision R4c/S10/s10_9/release_review/decision_s1037_s6_scope.r1.md).
    // All sixteen paths are outside the forbidden S6 scope. Changed and added links have distinct KRX rules.
    private class S1037Core(val path: String, val forbidden: Boolean, val fromReviewed: Boolean, val from: String, val to: String,
        val krxBefore: String, val krx: String)
    private val s1037Cores = listOf(
        S1037Core(base + "data/alerts/AlertFamilyRefresherRegistry.kt", forbidden = false, fromReviewed = false,
            "78e003910ff65d0428a8a6ab511f4affcb722432bd2493ffe141a2500f2f9a18",
            "18bbb0b124929ac671fc323019a85a9e3cae5ecd351eb42256813cc04bce079b",
            "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855",
            "1c6dc884fdaff42ebd89d7cea38cd4b2e9840f1a05d8820e90316f18935bd88a"),
        S1037Core(base + "data/alerts/AlertSettingsAccess.kt", forbidden = false, fromReviewed = false,
            "6086ddcd3ce4ab3abaa86987e0d48244c017c4ca4a4100ac8b280c022e3bd7b9",
            "2d032e0c68d63baf755168634c265ff7c7fe7876794832ccf40c8c636d6bb649",
            "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855",
            "c3dd417be23697dce834ac32957ee43edbb62def0455592d7356e363f13ec543"),
        S1037Core(base + "data/alerts/SourceAlertSettingsOwner.kt", forbidden = false, fromReviewed = false,
            "5add3283e50cce62bd14a3d5a97a5623d73bc4d20411eebfad6ed99ed818cbf8",
            "82a146010db9f1ecdc0b43cf274e36d70a985dfe90794102f098835671765836",
            "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855",
            "ee7d8cd2bcfd3b79470577c969979d17a4979f740e600efde96f750ab6b29b9d"),
        S1037Core(base + "ui/alert/SourceAlertSection.kt", forbidden = false, fromReviewed = false,
            "32393861d185004aba6585c292b3b5cc62d2bb7bb5982fc01c4dd6dd8c3d3cfb",
            "d9a1a86655b1a8adbd2880e80de0b6e6e1a427177ee0b1dafe79bd4c6cc3e8ab",
            "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855",
            "383cf880bebbd0364d1d559ec1f001ab5d2143b76b32e49bb58de8359bd3ffe9"),
        S1037Core(base + "ui/alert/SourceHistoryEntry.kt", forbidden = false, fromReviewed = false,
            "f1622a226e9d88bae255ad6ea1f168b0199cd37e34a5d4a4b7089fc26bf0f32b",
            "f4d667efb26964d622cf475465c809bbe018a83ddd84d38a2dd22cbd18626e2c",
            "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855",
            "7590472850f88ff2dbb2612a6d39a7d4088b27f9b646657b8474a0c45fc88435"),
        S1037Core(base + "ui/alert/SourceHistorySheet.kt", forbidden = false, fromReviewed = false,
            "95a59a53d4b6d09410da4b413ec82c30fcdf7a7679b51a982502d86bc9803abd",
            "54a0857df120eb1ad3ef928dc07747362b9c89bb67a2c95081ae16d748cc2053",
            "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855",
            "a39d90d77f5168d52764ff830a6d48343fa27eb8577bb8cb32f526539c22c7c4"),
        S1037Core(base + "ui/premium/PremiumTopicPresenter.kt", forbidden = false, fromReviewed = false,
            "4c6cf17ce972dae197380f16db89c435a622b434fe4f8f181a012b2bb649496e",
            "082dd782b687198a627a856e830f3b31692fe1e3cc8c16e35fe92fbdcb874b11",
            "85f91b130084d07c1bc22847eb11f74eaf7ce8f4f66ddafbff8d3e7982eac95c",
            "2f778bb6d1eece826c44f5599e36dadfc5fe540bf2c7d88d2cf92f5b6ff901b7"),
        S1037Core(base + "ui/premium/PremiumTopicUiState.kt", forbidden = false, fromReviewed = false,
            "2fc5b0e6d3c068e5bb61a83a55513d94c21760f95db72b5ed61c117fb3093058",
            "15e5354f817329628ca57e476696e6f8aa84d498cb3a769c82ebb0b7dea8d488",
            "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855",
            "91707d2d74555d99872c45c1797d0ab47c5139bf7fde961338e0b01720018e50"),
        S1037Core(base + "ui/premium/view/PremiumTopicRoute.kt", forbidden = false, fromReviewed = false,
            "7f5035c7e0dd4477cc52427c62c87f48bbdea19f02f22136c90d9bb8d5fc06b1",
            "02b4f17f52c541035477310a2c43c35f841a4cdf89da69d653088aaae1028f5f",
            "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855",
            "6b5e42cf9d8546b05d689318d8bceee984df1cc996b43d3bf248c2c891ff4980"))
    private val s1037Reviewed get() = mapOf<String, JsonObject>(
        base + "ui/alert/SourceAlertDraftRules.kt" to changedEntry(
            "fa5baa1e6c74ff7ccfc20b598d873b98504d23e1a66da06108b2046fd0f88fe6",
            "0e7da1d44f087d915ab3e3835a1ac0480ae995eda6255c5558e9bdc0596bfd8d"),
        base + "ui/alert/SourceAlertEditor.kt" to changedEntry(
            "5a607829e5e16bc423b42f90feb2ac93f7630d4f775f7d64a1bb58a5063faf09",
            "77ddfba451d416711740d6915be00e37d2f955a871570d6faaa58aef991aed06"),
        base + "ui/alert/SourceAlertEditorSheet.kt" to changedEntry(
            "6f773e07a186d5572b875597a6799af53496c264fc1330badd0c859fcb067eb8",
            "99ec6c97f70c32e2cd51ac9af1b55746fa428c2b02d5a59786fc6e87001e4204"),
        base + "ui/alert/SourceAlertFields.kt" to changedEntry(
            "8aaf8de8ae21f6f28dd126a628e8a3beafe2bebd66aa9b0515b20dd9063b07bf",
            "8cab884b8628e1774b24a9c8fb062f391b5d06b71d0f9f158f2fe093160fe410"),
        base + "ui/alert/SourceHistoryStateHolder.kt" to changedEntry(
            "5eb61a0f41dfec633c19dd62bda5cd9ace7557a1ba2f97a92bd2c88d8380cfbf",
            "e6fcbb743073938138b84f9a31cafc20745b1fe044f6a210b8fc2dfea4b204b3"))
    private val s1037Changed get() = s1037Reviewed + s1037Cores.associate { it.path to changedEntry(it.from, it.to) }
    private val s1037FirstLinks = setOf<String>(
)
    private val s1037AddedRules = listOf(
        PostS6ApprovedDelta.AddedException("S10-37", PostS6ApprovedDelta.S1037_PARENT,
            PostS6ApprovedDelta.S1037_DECISION, base + "data/alerts/SourceAlertKrxPolicy.kt",
            "09ecb84f3be3529ef169618ce59ce2561701f0db13d8dedcf04c3c81e49e9f48", "083b9b35ff6cbdb40b701b0a4cce224e1d7b7777d2865a87274cd8fc83fb8c8f"),
        PostS6ApprovedDelta.AddedException("S10-37", PostS6ApprovedDelta.S1037_PARENT,
            PostS6ApprovedDelta.S1037_DECISION, base + "ui/alert/SourceAlertTabScope.kt",
            "9f307867a4c3ab68a9cb21fdfb277b7d4f87451f2002722f31479f70ac4d8397", "f5da746b10e5e040a9dec537d867dcbc25bfd647f6d71812d72d0f32e1cebd01"))
    private val s1037Added = s1037AddedRules.associate { it.path to it.to }
    private val expectedS1037 get() = JsonObject(mapOf(
        "id" to JsonPrimitive("S10-37"),
        "source_parent" to JsonPrimitive(PostS6ApprovedDelta.S1037_PARENT),
        "approval_record_sha256" to JsonPrimitive(PostS6ApprovedDelta.S1037_DECISION),
        "changed" to JsonObject(s1037Changed),
        "added" to JsonObject(s1037Added.mapValues { JsonPrimitive(it.value) })))

    private val pinS1036 = "bf2767eb08daa7315ce11d14ba17068ae255b511d08be0c0ab162a785eace01e"
    private val rawS1036 by lazy {
        (rawS1037.toString(Charsets.UTF_8).substringBeforeLast(",\n    {\n      \"id\": \"S10-37\"") + "\n  ]\n}\n")
            .toByteArray().also { assertEquals(pinS1036, PostS6ApprovedDelta.sha(it)) }
    }
    private val jsonS1036 by lazy { Json.parseToJsonElement(rawS1036.toString(Charsets.UTF_8)).jsonObject }
    private val ledgerS1036 by lazy {
        val (found, ledger) = PostS6ApprovedDelta.parse(rawS1036, inventory, s64b, pinS1036)
        assertEquals(emptyList<String>(), found)
        checkNotNull(ledger)
    }

    /**
     * `krx/post_s6/s1037_parent_lines.json`: for each path this unit changed, the line ranges that differ from its parent and
     * the lines they held there, last range first (zero-based, half-open ranges of the current UTF-8 source lines). The restored
     * bytes are checked against the unit's `from`, so the resource vouches for nothing by itself.
     */
    private val s1037ParentLines by lazy {
        val stream = checkNotNull(javaClass.getResourceAsStream("/krx/post_s6/s1037_parent_lines.json")) { "premise: the parent lines exist" }
        val json = stream.use { Json.parseToJsonElement(it.readBytes().toString(Charsets.UTF_8)).jsonObject }
        assertEquals(setOf("schema", "parent", "files"), json.keys)
        assertEquals(JsonPrimitive(1), json["schema"])
        assertEquals(PostS6ApprovedDelta.S1037_PARENT, json.str("parent"))
        json.getValue("files").jsonObject.mapValues { (_, edits) ->
            edits.jsonArray.map { edit ->
                val (start, end, lines) = edit.jsonArray
                Triple(start.jsonPrimitive.content.toInt(), end.jsonPrimitive.content.toInt(), lines.jsonArray.map { it.jsonPrimitive.content })
            }
        }
    }

    /** Reconstruct S10-36 at bdeb13dd: verify and drop both additions, then restore every changed path. */
    private val sourcesS1036 by lazy {
        val files = sourcesS1037.toMutableMap()
        for ((path, hash) in s1037Added) {
            val added = checkNotNull(files.remove(path)) { "missing $path" }
            assertEquals(path, hash, PostS6ApprovedDelta.sha(added))
        }
        assertEquals("S10-37 premise: parent lines for exactly the changed paths", s1037Changed.keys, s1037ParentLines.keys)
        for ((path, entry) in s1037Changed) {
            val bytes = files.getValue(path)
            assertEquals(path, entry.str("to"), PostS6ApprovedDelta.sha(bytes))
            files[path] = bytes.restoreLines {
                for ((start, end, original) in s1037ParentLines.getValue(path)) replaceLines(start, end, *original.toTypedArray())
            }.also { assertEquals(path, entry.str("from"), PostS6ApprovedDelta.sha(it)) }
        }
        assertEquals(emptyList<String>(), PostS6ApprovedDelta.actualErrors(ledgerS1036, files))
        files
    }

    private fun s1037NamesKrx(bytes: ByteArray) =
        Regex("(?i)krx").containsMatchIn(PostS6ApprovedDelta.codeAndStrings(bytes.toString(Charsets.UTF_8)))

    private fun s1037Forbidden(path: String) =
        path in PostS6ApprovedDelta.FORBIDDEN_PATHS || PostS6ApprovedDelta.FORBIDDEN_PREFIXES.any { path.startsWith(it) }

    private fun s1037Lost(core: S1037Core) =
        listOfNotNull("krx-before-unreviewed ${core.path}".takeIf { !core.fromReviewed })

    @Test fun S1037_F01_exactManifestLedgerAndSources() {
        val raw = rawS1037
        val latest = jsonS1037
        assertEquals(jsonS1036.with("units", JsonArray(jsonS1036.getValue("units").jsonArray + expectedS1037)), latest)
        assertEquals(pinS1037, PostS6ApprovedDelta.sha(raw))

        val before = ledgerS1036
        val ledger = ledgerS1037
        val from = s1037Changed.mapValues { it.value.str("from") }
        val to = s1037Changed.mapValues { it.value.str("to") }
        assertEquals("S10-37 premise: 5 reviewed changes and 9 core changes, one row per path", listOf(5, 9, 14),
            listOf(s1037Reviewed.size, s1037Cores.map { it.path }.toSet().size, s1037Changed.size))
        assertTrue("S10-37 premise: no core is among the reviewed changes", s1037Cores.none { it.path in s1037Reviewed })
        val firstLinks = from.filterKeys { it !in before.original }
        assertEquals("S10-37 premise: the paths changed for the first time since the freeze", s1037FirstLinks, firstLinks.keys)
        for ((path, hash) in firstLinks) {
            assertEquals("S10-37 premise: $path starts from its S64b product base", productBase.getValue(path), hash)
            assertFalse("S10-37 premise: $path was never changed or added before", path in before.final)
        }
        for ((path, hash) in from - firstLinks.keys) assertEquals("S10-37 premise: $path continues from its last link", hash, before.final[path])
        val absent = s1037Added.mapValues { null }
        for (path in s1037Added.keys) {
            assertFalse(path, path in before.final || path in productBase || path in s1037Changed)
            assertFalse(path, s1037Forbidden(path))
        }
        assertEquals(before.original + firstLinks + absent, ledger.original)
        assertEquals(before.final + to + s1037Added, ledger.final)
        assertEquals(before.lastFrom + from + absent, ledger.lastFrom)
        assertEquals(before.changed + firstLinks.keys, ledger.changed)
        assertEquals(before.added + s1037Added.keys, ledger.added)
        val additions = PostS6ApprovedDelta.ADDED_EXCEPTIONS.filter { it.unitId == "S10-37" }
        assertEquals(2, s1037Added.size)
        assertEquals(s1037AddedRules.toSet(), additions.toSet())
        assertEquals((before.lastAddedKrx - from.keys) + s1037AddedRules.associateBy { it.path }, ledger.lastAddedKrx)
        val presenterPath = base + "ui/premium/PremiumTopicPresenter.kt"
        val priorPresenter = PostS6ApprovedDelta.CORE_EXCEPTIONS.single { it.unitId == "S10-35" && it.path == presenterPath }
        assertEquals(priorPresenter.to, from.getValue(presenterPath))
        assertEquals(priorPresenter.krxLinesSha256, s1037Cores.single { it.path == presenterPath }.krxBefore)

        for ((path, entry) in s1037Reviewed) {
            assertFalse("S10-37 premise: outside the forbidden scope: $path", s1037Forbidden(path))
            assertTrue("$path: the bytes before S10-37 are reviewed KRX-free", entry.str("from") in PostS6ApprovedDelta.NO_KRX_REVIEWED)
        }
        assertTrue("S10-37 cores are outside the forbidden scope", s1037Cores.none { s1037Forbidden(it.path) })
        for (core in s1037Cores) {
            assertEquals("S10-37 premise: ${core.path} is forbidden", core.forbidden, s1037Forbidden(core.path))
            assertEquals("S10-37 premise: ${core.path}'s parent on the KRX-free list", core.fromReviewed,
                core.from in PostS6ApprovedDelta.NO_KRX_REVIEWED)
        }
        val cores = PostS6ApprovedDelta.CORE_EXCEPTIONS.filter { it.unitId == "S10-37" }
        assertEquals("S10-37: one core exception per core change", s1037Cores.size, cores.size)
        assertEquals(
            s1037Cores.associate { it.path to listOf(PostS6ApprovedDelta.S1037_PARENT, PostS6ApprovedDelta.S1037_DECISION, it.from, it.to, it.krx) },
            cores.associate { it.path to listOf(it.sourceParent, it.approvalRecordSha256, it.from, it.to, it.krxLinesSha256) })

        val actual = sourcesS1037
        assertEquals(emptyList<String>(), PostS6ApprovedDelta.actualErrors(ledger, actual))
        val parents = sourcesS1036
        assertEquals(actual.keys - s1037Added.keys, parents.keys)
        assertEquals(s1037Changed.keys, parents.filter { (path, bytes) -> !bytes.contentEquals(actual.getValue(path)) }.keys)
        for (path in s1037Reviewed.keys) {
            assertFalse("S10-37: $path named no KRX outside comments", s1037NamesKrx(parents.getValue(path)))
            assertFalse("S10-37: $path names no KRX outside comments", s1037NamesKrx(actual.getValue(path)))
        }
        fun text(files: Map<String, ByteArray>, path: String) = files.getValue(path).toString(Charsets.UTF_8)
        for (a in s1037AddedRules) {
            assertEquals(a.path, a.to, PostS6ApprovedDelta.sha(actual.getValue(a.path)))
            assertTrue(a.path, s1037NamesKrx(actual.getValue(a.path)))
            assertEquals(a.path, a.krxLinesSha256, PostS6ApprovedDelta.krxLinesSha256(text(actual, a.path)))
        }
        for (core in s1037Cores) {
            assertEquals(core.path, core.to, PostS6ApprovedDelta.sha(actual.getValue(core.path)))
            assertEquals(core.path, core.from, PostS6ApprovedDelta.sha(parents.getValue(core.path)))
            assertEquals(core.path, core.krx, PostS6ApprovedDelta.krxLinesSha256(text(actual, core.path)))
            assertEquals(core.path, core.krxBefore, PostS6ApprovedDelta.krxLinesSha256(text(parents, core.path)))
            assertTrue("S10-37: ${core.path} names KRX outside comments", s1037NamesKrx(actual.getValue(core.path)))
            assertEquals("S10-37: ${core.path}'s parent named KRX outside comments exactly when its pinned lines were not empty",
                core.krxBefore != PostS6ApprovedDelta.sha(ByteArray(0)), s1037NamesKrx(parents.getValue(core.path)))
            if (core.fromReviewed) assertFalse("S10-37: a parent on the KRX-free list named no KRX: ${core.path}",
                s1037NamesKrx(parents.getValue(core.path)))
        }
        assertEquals("S10-37: the KRX lines change in 9 of the 9 cores", 9, s1037Cores.count { it.krx != it.krxBefore })
        assertEquals("S10-37: a history path at its final bytes goes back to its history hash",
            ledger.original.filterKeys { it in s1037Changed }.mapNotNull { (path, hash) -> hash?.let { path to it } }.toMap(),
            PostS6ApprovedDelta.project(to + s1037Added, ledger))
    }

    @Test fun S1037_F02_pinFailsFirstForEveryChangedTail() {
        val text = rawS1037.toString(Charsets.UTF_8)
        val pin = pinS1037
        assertEquals(emptyList<String>(), errorsRaw(text, pin))
        val start = text.lastIndexOf("\"id\": \"S10-37\"")
        assertTrue(start >= 0)
        val prefix = text.take(start)
        val tail = text.drop(start)
        val fields = listOf("S10-37", PostS6ApprovedDelta.S1037_PARENT, PostS6ApprovedDelta.S1037_DECISION) +
            s1037Changed.keys + s1037Changed.values.flatMap { listOf(it.str("from"), it.str("to")) } + s1037Added.keys + s1037Added.values
        for (field in fields) {
            assertTrue(field, field in tail)
            assertEquals(field, "approval-pin", errorsRaw(prefix + tail.replace(field, someHash), pin).firstOrNull())
        }
        assertEquals(listOf("approval-pin"), errorsRaw(text + " ", pin))
    }

    @Test fun S1037_F03_withoutTheFilePinEachFieldStillBindsItsRule() {
        val text = rawS1037.toString(Charsets.UTF_8)
        assertEquals(emptyList<String>(), errorsRaw(text))
        val start = text.lastIndexOf("\"id\": \"S10-37\"")
        assertTrue(start >= 0)
        val prefix = text.take(start)
        val tail = text.drop(start)
        fun edited(label: String, old: String, new: String): List<String> {
            assertEquals("S10-37 premise: $label occurs once in the unit", 2, tail.split(old).size)
            return errorsRaw(prefix + tail.replace(old, new))
        }
        for ((path, entry) in s1037Reviewed) {
            val errors = edited("$path from", entry.str("from"), someHash)
            assertTrue("S10-37: $path must continue from its last link, got $errors", "from $path" in errors)
            assertTrue("S10-37: $path may not start from unreviewed bytes, got $errors", "krx-before-unreviewed $path" in errors)
        }
        for ((label, edit) in listOf(
            "unit" to ("\"id\": \"S10-37\"" to "\"id\": \"S10-37-probe\""),
            "parent" to (PostS6ApprovedDelta.S1037_PARENT to "0".repeat(39) + "1"),
            "approval" to (PostS6ApprovedDelta.S1037_DECISION to someHash)
        )) {
            assertEquals("S10-37: a different $label exposes each unreviewed core predecessor during parse",
                s1037Cores.flatMap { s1037Lost(it) }.toSet(), edited(label, edit.first, edit.second).toSet())
        }
        val actual = sourcesS1037
        fun moved(path: String) = path.removeSuffix(".kt") + "Probe.kt"
        for (core in s1037Cores) {
            val fromErrors = edited("${core.path} from", core.from, someHash)
            assertTrue("S10-37: ${core.path} must continue from its last link, got $fromErrors", "from ${core.path}" in fromErrors)
            assertTrue("S10-37: ${core.path} without its exact from is unreviewed, got $fromErrors",
                "krx-before-unreviewed ${core.path}" in fromErrors)
            val toErrors = edited("${core.path} to", core.to, someHash)
            assertEquals("S10-37: a different to loses ${core.path}'s exception and nothing else", s1037Lost(core).toSet(), toErrors.toSet())
            if (toErrors.isEmpty()) {
                // A parent on the KRX-free list: the manifest parses, and the actual sources still see the KRX lines.
                val (_, other) = PostS6ApprovedDelta.parse((prefix + tail.replace(core.to, someHash)).toByteArray(), inventory, s64b, null)
                assertEquals("S10-37: ${core.path} at another final is KRX-checked as any path",
                    listOf("actual-hash ${core.path}", "krx-reference ${core.path}"),
                    PostS6ApprovedDelta.actualErrors(checkNotNull(other), actual))
            }
            val pathErrors = edited("${core.path} path", "\"${core.path}\"", "\"${moved(core.path)}\"")
            assertTrue("S10-37: the exception does not follow ${core.path} to another path, got $pathErrors",
                "changed-missing ${moved(core.path)}" in pathErrors)
            if (!core.fromReviewed) assertTrue("S10-37: the moved ${core.path} starts from unreviewed bytes, got $pathErrors",
                "krx-before-unreviewed ${moved(core.path)}" in pathErrors)
        }
    }

    @Test fun S1037_F04_contaminatedSourcesAreRejectedAndStayVisible() {
        val actual = sourcesS1037
        val ledger = ledgerS1037
        assertEquals(emptyList<String>(), PostS6ApprovedDelta.actualErrors(ledger, actual))
        val cores = s1037Cores.map { it.path }.toSet()
        for (path in s1037Changed.keys + s1037Added.keys) {
            val bytes = actual.getValue(path) + "\nprivate const val S1037_PROBE = \"krx\"\n".toByteArray()
            val rule = when (path) {
                in cores -> "core-krx-lines $path"
                in s1037Added -> "added-krx-lines $path"
                else -> "krx-reference $path"
            }
            assertEquals(path, listOf("actual-hash $path", rule), PostS6ApprovedDelta.actualErrors(ledger, actual + (path to bytes)))
            val comment = actual.getValue(path) + "\n// krx\n".toByteArray()
            assertEquals("S10-37: a KRX word in a comment only: $path", listOf("actual-hash $path"),
                PostS6ApprovedDelta.actualErrors(ledger, actual + (path to comment)))
            val hash = PostS6ApprovedDelta.sha(bytes)
            assertEquals(path, mapOf(path to hash), PostS6ApprovedDelta.project(mapOf(path to hash), ledger))
        }
    }

    @Test fun S1037_F05_thePinnedLinesFollowTheExactLastLink() {
        val ledger = ledgerS1037
        val actual = sourcesS1037
        for (core in s1037Cores) {
            assertFalse("S10-37 premise: ${core.path}'s pinned KRX lines are not the empty text", core.krx == PostS6ApprovedDelta.sha(ByteArray(0)))
            // Without this unit's exact last link no rule vouches for the core's KRX lines.
            val otherFrom = PostS6ApprovedDelta.Ledger(ledger.original, ledger.final, ledger.lastFrom + (core.path to someHash), ledger.lastAddedKrx)
            assertEquals("S10-37: the pin binds through the exact last link only: ${core.path}", listOf("krx-reference ${core.path}"),
                PostS6ApprovedDelta.actualErrors(otherFrom, actual))
            val otherTo = PostS6ApprovedDelta.Ledger(ledger.original, ledger.final + (core.path to someHash), ledger.lastFrom, ledger.lastAddedKrx)
            val errors = PostS6ApprovedDelta.actualErrors(otherTo, actual)
            assertTrue("S10-37: another final for ${core.path} is not excepted, got $errors", "krx-reference ${core.path}" in errors)
        }
    }

    @Test fun S1037_F06_addedPinsBindOnlyToTheirOwnNewLink() {
        val ledger = ledgerS1037
        val actual = sourcesS1037
        for (rule in s1037AddedRules) {
            val path = rule.path
            assertTrue(rule.matches("S10-37", expectedS1037, path, rule.to, existed = false))
            assertFalse(rule.matches("S10-37", expectedS1037, path, rule.to, existed = true))
            assertFalse(rule.matches("S10-37-probe", expectedS1037, path, rule.to, existed = false))
            assertFalse(rule.matches("S10-37", expectedS1037.with("source_parent", JsonPrimitive("1".repeat(40))), path, rule.to, false))
            assertFalse(rule.matches("S10-37", expectedS1037.with("approval_record_sha256", JsonPrimitive(someHash)), path, rule.to, false))
            assertFalse(rule.matches("S10-37", expectedS1037, path + "Probe", rule.to, false))
            val different = expectedS1037.with("added", expectedS1037.getValue("added").jsonObject.with(path, JsonPrimitive(someHash)))
            val manifest = jsonS1036.with("units", JsonArray(jsonS1036.getValue("units").jsonArray + different))
            val (found, other) = PostS6ApprovedDelta.parse(manifest.toString().toByteArray(), inventory, s64b, null)
            assertEquals(emptyList<String>(), found)
            val changed = checkNotNull(other)
            assertEquals(ledger.lastAddedKrx - path, changed.lastAddedKrx)
            assertEquals(listOf("actual-hash $path", "krx-reference $path"), PostS6ApprovedDelta.actualErrors(changed, actual))
            val superseded = PostS6ApprovedDelta.Ledger(ledger.original, ledger.final, ledger.lastFrom + (path to someHash), ledger.lastAddedKrx)
            assertEquals(listOf("krx-reference $path"), PostS6ApprovedDelta.actualErrors(superseded, actual))
        }
    }

    // S10-38 is the K3b notification tap unit (S6 scope decision R4c/S10/s10_9/release_review/decision_s1038_s6_scope.r3.md).
    private class S1038Core(val path: String, val forbidden: Boolean, val fromReviewed: Boolean, val from: String, val to: String,
        val krxBefore: String, val krx: String)
    private val s1038Cores = listOf(
        S1038Core(base + "MainActivity.kt", forbidden = true, fromReviewed = false,
            "00942fe7305f0f010d713045d45dc4d89ad951d7c2b9deb5ca1c1b7fd9aa3a96",
            "f646f08d1cc55797e6712d02a41c7de498b05cabb15aa9451f080deaf7533690",
            "e61ab21d19206fde24d0b2a8d74e0e75def7397c1ac1d3be33f8514b07b725aa",
            "188e41881a3860382a8ecf83131994721ffee0835a8e81b648007614f268a064"),
        S1038Core(base + "data/alerts/AlertFamilyRefresherRegistry.kt", forbidden = false, fromReviewed = false,
            "18bbb0b124929ac671fc323019a85a9e3cae5ecd351eb42256813cc04bce079b",
            "d410f17548a67b1972a34c9e60aa70d38c09836c4f0f7e96924d2cff46dd87cf",
            "1c6dc884fdaff42ebd89d7cea38cd4b2e9840f1a05d8820e90316f18935bd88a",
            "5eeb315067c9b97e3eef19f4467fe5760033b0688667b306da0f6ca5847c5464"),
        S1038Core(base + "data/alerts/SourceAlertSettingsOwner.kt", forbidden = false, fromReviewed = false,
            "82a146010db9f1ecdc0b43cf274e36d70a985dfe90794102f098835671765836",
            "267ffb877dc4f2630296207a14622c729d36710e4065a2738960d250aa3f3edf",
            "ee7d8cd2bcfd3b79470577c969979d17a4979f740e600efde96f750ab6b29b9d",
            "39d26155ee8e5a484816a9945a52f6e4b50fc846f4feab82c2bb1c74dccef693"),
        S1038Core(base + "service/AlertEventBus.kt", forbidden = true, fromReviewed = false,
            "134978c796ec28e29e3e0c4e8fd92c67e10d221f9198efbeee0fdfd5f2335f39",
            "c1c011c6846adb3492aea28d8dddc8678269404c251b962fcd4b9e5f41d30ce4",
            "08d1f94f6d8d18839dd6d55b183d3dcbe8cd3e57527b5293d3f259a5e5f7a18b",
            "08d1f94f6d8d18839dd6d55b183d3dcbe8cd3e57527b5293d3f259a5e5f7a18b"),
        S1038Core(base + "service/AlertTapEntry.kt", forbidden = true, fromReviewed = false,
            "6f92cb2a92bb83fa2dc655e1840559ec0cb07a7e0fefd3a366af4b3d2c431c1e",
            "ac3a2cf6e006d050c3d71935f24892cf07424e13ff88a7192067fc1a6ebdebb4",
            "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855",
            "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855"),
        S1038Core(base + "service/PendingAlertTapOwner.kt", forbidden = true, fromReviewed = false,
            "da01e932bcd45dbca4f82cd61aed6a4786e49f2397d8b50aae55f119dc6e9518",
            "2acb10765fe80e7798c22a334190b1eb461f02fdf241e2d0e17688ce444148cd",
            "9aa495285aafceb68f74758be938c5cca9ceb52220f51acfe8c9c903761fb094",
            "35ead33dd696a014fb9d544ea9eb36a782e3484861cb3a3981ab488bcd7696d2"))
    private val s1038Reviewed get() = mapOf<String, JsonObject>(
        base + "data/alerts/BankAlertSettingsOwner.kt" to changedEntry(
            "c1b861daa1e4458198210d69cb7b6dc42b677de509a6b7a759a1625bc705ede5",
            "9cb2f0b600725e88081b0cc3e794156bdc99c963799600741415383df160dac9"),
        base + "data/alerts/ComparisonAlertSettingsOwner.kt" to changedEntry(
            "84ef50acffc7f83ed7198a64add70c24324736bb6d393c72dbb4cc951d1f9eb5",
            "0d41dd0d431935d5940ea3a4bf33ee8e1567f9c13b63b7d6c39b5ffd11cb281f"))
    private val s1038Changed get() = s1038Reviewed + s1038Cores.associate { it.path to changedEntry(it.from, it.to) }
    private val s1038FirstLinks = setOf<String>(
        base + "service/AlertEventBus.kt")
    private val expectedS1038 get() = JsonObject(mapOf(
        "id" to JsonPrimitive("S10-38"),
        "source_parent" to JsonPrimitive(PostS6ApprovedDelta.S1038_PARENT),
        "approval_record_sha256" to JsonPrimitive(PostS6ApprovedDelta.S1038_DECISION),
        "changed" to JsonObject(s1038Changed),
        "added" to JsonObject(emptyMap())))

    private val pinS1037 = "1106f1a457cb6c78336c3da903657c76efd5418bf432b2b9283de075b2b7339f"
    private val rawS1037 by lazy {
        (rawS1038.toString(Charsets.UTF_8).substringBeforeLast(",\n    {\n      \"id\": \"S10-38\"") + "\n  ]\n}\n")
            .toByteArray().also { assertEquals(pinS1037, PostS6ApprovedDelta.sha(it)) }
    }
    private val jsonS1037 by lazy { Json.parseToJsonElement(rawS1037.toString(Charsets.UTF_8)).jsonObject }
    private val ledgerS1037 by lazy {
        val (found, ledger) = PostS6ApprovedDelta.parse(rawS1037, inventory, s64b, pinS1037)
        assertEquals(emptyList<String>(), found)
        checkNotNull(ledger)
    }

    /**
     * `krx/post_s6/s1038_parent_lines.json`: for each path this unit changed, the line ranges that differ from its parent and
     * the lines they held there, last range first (zero-based, half-open ranges of the current UTF-8 source lines). The restored
     * bytes are checked against the unit's `from`, so the resource vouches for nothing by itself.
     */
    private val s1038ParentLines by lazy {
        val stream = checkNotNull(javaClass.getResourceAsStream("/krx/post_s6/s1038_parent_lines.json")) { "premise: the parent lines exist" }
        val json = stream.use { Json.parseToJsonElement(it.readBytes().toString(Charsets.UTF_8)).jsonObject }
        assertEquals(setOf("schema", "parent", "files"), json.keys)
        assertEquals(JsonPrimitive(1), json["schema"])
        assertEquals(PostS6ApprovedDelta.S1038_PARENT, json.str("parent"))
        json.getValue("files").jsonObject.mapValues { (_, edits) ->
            edits.jsonArray.map { edit ->
                val (start, end, lines) = edit.jsonArray
                Triple(start.jsonPrimitive.content.toInt(), end.jsonPrimitive.content.toInt(), lines.jsonArray.map { it.jsonPrimitive.content })
            }
        }
    }

    /** Reconstruct S10-37 at 6911ab92, checking both complete byte hashes on every link. */
    private val sourcesS1037 by lazy {
        val files = sourcesS1038.toMutableMap()
        assertEquals("S10-38 premise: parent lines for exactly the changed paths", s1038Changed.keys, s1038ParentLines.keys)
        for ((path, entry) in s1038Changed) {
            val bytes = files.getValue(path)
            assertEquals(path, entry.str("to"), PostS6ApprovedDelta.sha(bytes))
            files[path] = bytes.restoreLines {
                for ((start, end, original) in s1038ParentLines.getValue(path)) replaceLines(start, end, *original.toTypedArray())
            }.also { assertEquals(path, entry.str("from"), PostS6ApprovedDelta.sha(it)) }
        }
        assertEquals(emptyList<String>(), PostS6ApprovedDelta.actualErrors(ledgerS1037, files))
        files
    }

    private fun s1038NamesKrx(bytes: ByteArray) =
        Regex("(?i)krx").containsMatchIn(PostS6ApprovedDelta.codeAndStrings(bytes.toString(Charsets.UTF_8)))

    private fun s1038Forbidden(path: String) =
        path in PostS6ApprovedDelta.FORBIDDEN_PATHS || PostS6ApprovedDelta.FORBIDDEN_PREFIXES.any { path.startsWith(it) }

    private fun s1038Lost(core: S1038Core) = listOfNotNull(
        "forbidden ${core.path}".takeIf { core.forbidden },
        "krx-before-unreviewed ${core.path}".takeIf { !core.fromReviewed })

    @Test fun S1038_F01_exactManifestLedgerAndSources() {
        val raw = rawS1038
        val latest = jsonS1038
        assertEquals(jsonS1037.with("units", JsonArray(jsonS1037.getValue("units").jsonArray + expectedS1038)), latest)
        assertEquals(pinS1038, PostS6ApprovedDelta.sha(raw))

        val before = ledgerS1037
        val ledger = ledgerS1038
        val from = s1038Changed.mapValues { it.value.str("from") }
        val to = s1038Changed.mapValues { it.value.str("to") }
        assertEquals("S10-38 premise: 2 reviewed changes and 6 core changes, one row per path", listOf(2, 6, 8),
            listOf(s1038Reviewed.size, s1038Cores.map { it.path }.toSet().size, s1038Changed.size))
        assertTrue("S10-38 premise: no core is among the reviewed changes", s1038Cores.none { it.path in s1038Reviewed })
        val firstLinks = from.filterKeys { it !in before.original }
        assertEquals("S10-38 premise: the paths changed for the first time since the freeze", s1038FirstLinks, firstLinks.keys)
        for ((path, hash) in firstLinks) {
            assertEquals("S10-38 premise: $path starts from its S64b product base", productBase.getValue(path), hash)
            val frozen = Json.parseToJsonElement(inventory.toString(Charsets.UTF_8)).jsonObject
            assertEquals(path, hash, frozen.getValue("source_files").jsonObject.str(path))
            assertFalse("S10-38 premise: $path was never changed or added before", path in before.final)
        }
        for ((path, hash) in from - firstLinks.keys) assertEquals("S10-38 premise: $path continues from its last link", hash, before.final[path])
        assertEquals(before.original + firstLinks, ledger.original)
        assertEquals(before.final + to, ledger.final)
        assertEquals(before.lastFrom + from, ledger.lastFrom)
        assertEquals(before.changed + firstLinks.keys, ledger.changed)
        assertEquals(before.added, ledger.added)
        assertTrue(PostS6ApprovedDelta.ADDED_EXCEPTIONS.none { it.unitId == "S10-38" })
        assertEquals(before.lastAddedKrx - from.keys, ledger.lastAddedKrx)
        val priorCores = PostS6ApprovedDelta.CORE_EXCEPTIONS.filter { it.unitId == "S10-37" }
        val continued = setOf(registry, base + "data/alerts/SourceAlertSettingsOwner.kt")
        for (path in continued) {
            val prior = priorCores.single { it.path == path }
            val next = s1038Cores.single { it.path == path }
            assertEquals(path, listOf(prior.to, prior.krxLinesSha256), listOf(next.from, next.krxBefore))
        }

        for ((path, entry) in s1038Reviewed) {
            assertFalse("S10-38 premise: outside the forbidden scope: $path", s1038Forbidden(path))
            assertTrue("$path: the bytes before S10-38 are reviewed KRX-free", entry.str("from") in PostS6ApprovedDelta.NO_KRX_REVIEWED)
        }
        val forbiddenPaths = setOf(activity, base + "service/AlertTapEntry.kt", base + "service/AlertEventBus.kt",
            base + "service/PendingAlertTapOwner.kt")
        assertEquals(forbiddenPaths + continued, s1038Cores.map { it.path }.toSet())
        assertEquals(forbiddenPaths, s1038Cores.filter { s1038Forbidden(it.path) }.map { it.path }.toSet())
        for (core in s1038Cores) {
            assertEquals("S10-38 premise: ${core.path} is forbidden", core.forbidden, s1038Forbidden(core.path))
            assertEquals("S10-38 premise: ${core.path}'s parent on the KRX-free list", core.fromReviewed,
                core.from in PostS6ApprovedDelta.NO_KRX_REVIEWED)
        }
        val cores = PostS6ApprovedDelta.CORE_EXCEPTIONS.filter { it.unitId == "S10-38" }
        assertEquals("S10-38: one core exception per core change", s1038Cores.size, cores.size)
        assertEquals(
            s1038Cores.associate { it.path to listOf(PostS6ApprovedDelta.S1038_PARENT, PostS6ApprovedDelta.S1038_DECISION, it.from, it.to, it.krx) },
            cores.associate { it.path to listOf(it.sourceParent, it.approvalRecordSha256, it.from, it.to, it.krxLinesSha256) })

        val actual = sourcesS1038
        assertEquals(emptyList<String>(), PostS6ApprovedDelta.actualErrors(ledger, actual))
        val parents = sourcesS1037
        assertEquals(actual.keys, parents.keys)
        assertEquals(s1038Changed.keys, parents.filter { (path, bytes) -> !bytes.contentEquals(actual.getValue(path)) }.keys)
        for (path in s1038Reviewed.keys) {
            assertFalse("S10-38: $path named no KRX outside comments", s1038NamesKrx(parents.getValue(path)))
            assertFalse("S10-38: $path names no KRX outside comments", s1038NamesKrx(actual.getValue(path)))
        }
        fun text(files: Map<String, ByteArray>, path: String) = files.getValue(path).toString(Charsets.UTF_8)
        for (core in s1038Cores) {
            assertEquals(core.path, core.to, PostS6ApprovedDelta.sha(actual.getValue(core.path)))
            assertEquals(core.path, core.from, PostS6ApprovedDelta.sha(parents.getValue(core.path)))
            assertEquals(core.path, core.krx, PostS6ApprovedDelta.krxLinesSha256(text(actual, core.path)))
            assertEquals(core.path, core.krxBefore, PostS6ApprovedDelta.krxLinesSha256(text(parents, core.path)))
            val emptyEntry = core.path == base + "service/AlertTapEntry.kt" && s1038Forbidden(core.path)
            for ((files, pin) in listOf(actual to core.krx, parents to core.krxBefore)) {
                assertEquals(core.path, emptyEntry, pin == PostS6ApprovedDelta.sha(ByteArray(0)))
                assertEquals(core.path, !emptyEntry, s1038NamesKrx(files.getValue(core.path)))
            }
            if (core.fromReviewed) assertFalse("S10-38: a parent on the KRX-free list named no KRX: ${core.path}",
                s1038NamesKrx(parents.getValue(core.path)))
        }
        assertEquals("S10-38: the KRX lines change in 4 of the 6 cores", 4, s1038Cores.count { it.krx != it.krxBefore })
        assertEquals("S10-38: a history path at its final bytes goes back to its history hash",
            ledger.original.filterKeys { it in s1038Changed }.mapNotNull { (path, hash) -> hash?.let { path to it } }.toMap(),
            PostS6ApprovedDelta.project(to, ledger))
    }

    @Test fun S1038_F02_pinFailsFirstForEveryChangedTail() {
        val text = rawS1038.toString(Charsets.UTF_8)
        val pin = pinS1038
        assertEquals(emptyList<String>(), errorsRaw(text, pin))
        val start = text.lastIndexOf("\"id\": \"S10-38\"")
        assertTrue(start >= 0)
        val prefix = text.take(start)
        val tail = text.drop(start)
        val fields = listOf("S10-38", PostS6ApprovedDelta.S1038_PARENT, PostS6ApprovedDelta.S1038_DECISION) +
            s1038Changed.keys + s1038Changed.values.flatMap { listOf(it.str("from"), it.str("to")) }
        for (field in fields) {
            assertTrue(field, field in tail)
            assertEquals(field, "approval-pin", errorsRaw(prefix + tail.replace(field, someHash), pin).firstOrNull())
        }
        assertEquals(listOf("approval-pin"), errorsRaw(text + " ", pin))
    }

    @Test fun S1038_F03_withoutTheFilePinEachFieldStillBindsItsRule() {
        fun checkUnit(tail: JsonObject): List<String> {
            val units = jsonS1037.getValue("units").jsonArray + tail
            return errors(jsonS1037.with("units", JsonArray(units)))
        }
        fun field(path: String, name: String, hash: String): JsonObject =
            expectedS1038.with("changed", JsonObject(s1038Changed + (path to s1038Changed.getValue(path).with(name, JsonPrimitive(hash)))))
        assertEquals(emptyList<String>(), checkUnit(expectedS1038))
        for ((name, value) in mapOf("id" to "S10-38-probe", "source_parent" to "1".repeat(40), "approval_record_sha256" to someHash)) {
            assertEquals(name, s1038Cores.flatMap { s1038Lost(it) }.toSet(), checkUnit(expectedS1038.with(name, JsonPrimitive(value))).toSet())
        }
        for (path in s1038Reviewed.keys) {
            assertEquals(path, setOf("from $path", "krx-before-unreviewed $path"), checkUnit(field(path, "from", someHash)).toSet())
        }
        for (core in s1038Cores) {
            val path = core.path
            val forbidden = listOfNotNull("forbidden $path".takeIf { core.forbidden })
            assertEquals(path, (forbidden + listOf("from $path", "krx-before-unreviewed $path")).toSet(),
                checkUnit(field(path, "from", someHash)).toSet())
            assertEquals(path, s1038Lost(core).toSet(), checkUnit(field(path, "to", someHash)).toSet())
            val moved = path.removeSuffix(".kt") + "Probe.kt"
            val entries = (s1038Changed - path) + (moved to s1038Changed.getValue(path))
            assertTrue(path, "changed-missing $moved" in checkUnit(expectedS1038.with("changed", JsonObject(entries))))
        }
    }

    @Test fun S1038_F04_contaminatedSourcesAreRejectedAndStayVisible() {
        val actual = sourcesS1038
        val ledger = ledgerS1038
        assertEquals(emptyList<String>(), PostS6ApprovedDelta.actualErrors(ledger, actual))
        val cores = s1038Cores.map { it.path }.toSet()
        for (path in s1038Changed.keys) {
            val bytes = actual.getValue(path) + "\nprivate const val S1038_PROBE = \"krx\"\n".toByteArray()
            val rule = if (path in cores) "core-krx-lines $path" else "krx-reference $path"
            assertEquals(path, listOf("actual-hash $path", rule), PostS6ApprovedDelta.actualErrors(ledger, actual + (path to bytes)))
            val comment = actual.getValue(path) + "\n// krx\n".toByteArray()
            assertEquals("S10-38: a KRX word in a comment only: $path", listOf("actual-hash $path"),
                PostS6ApprovedDelta.actualErrors(ledger, actual + (path to comment)))
            val hash = PostS6ApprovedDelta.sha(bytes)
            assertEquals(path, mapOf(path to hash), PostS6ApprovedDelta.project(mapOf(path to hash), ledger))
        }
    }

    @Test fun S1038_F05_thePinnedLinesFollowTheExactLastLink() {
        val ledger = ledgerS1038
        val actual = sourcesS1038
        for (core in s1038Cores) {
            val namesKrx = core.path != base + "service/AlertTapEntry.kt"
            val unpinned = listOfNotNull("krx-reference ${core.path}".takeIf { namesKrx })
            // actualErrors inspects bytes. For empty Entry, parse enforces the forbidden link (F03/F06).
            val otherFrom = PostS6ApprovedDelta.Ledger(ledger.original, ledger.final, ledger.lastFrom + (core.path to someHash), ledger.lastAddedKrx)
            assertEquals(core.path, unpinned, PostS6ApprovedDelta.actualErrors(otherFrom, actual))
            val otherTo = PostS6ApprovedDelta.Ledger(ledger.original, ledger.final + (core.path to someHash), ledger.lastFrom, ledger.lastAddedKrx)
            assertEquals(core.path, listOf("actual-hash ${core.path}") + unpinned, PostS6ApprovedDelta.actualErrors(otherTo, actual))
        }
    }

    @Test fun S1038_F06_emptyEntryPinCannotMoveOrAuthorizeDifferentBytes() {
        val entry = base + "service/AlertTapEntry.kt"
        val bus = base + "service/AlertEventBus.kt"
        val empty = PostS6ApprovedDelta.sha(ByteArray(0))
        val rules = PostS6ApprovedDelta.CORE_EXCEPTIONS.filter { it.unitId == "S10-38" && it.krxLinesSha256 == empty }
        assertEquals(listOf(entry), rules.map { it.path })
        assertTrue(entry in PostS6ApprovedDelta.FORBIDDEN_PATHS)
        val link = s1038Changed.getValue(entry)
        fun rejected(path: String, replacement: JsonObject): Set<String> {
            val changed = JsonObject(s1038Changed + (path to replacement))
            val units = jsonS1037.getValue("units").jsonArray + expectedS1038.with("changed", changed)
            return errors(jsonS1037.with("units", JsonArray(units))).toSet()
        }
        assertTrue("forbidden $bus" in rejected(bus, link))
        val comment = "// byte probe\n".toByteArray()
        val old = PostS6ApprovedDelta.sha(sourcesS1037.getValue(entry) + comment)
        val new = PostS6ApprovedDelta.sha(sourcesS1038.getValue(entry) + comment)
        val badFrom = rejected(entry, link.with("from", JsonPrimitive(old)))
        assertTrue("forbidden $entry" in badFrom && "from $entry" in badFrom)
        assertTrue("forbidden $entry" in rejected(entry, link.with("to", JsonPrimitive(new))))
    }

    // S10-39 is the K4 comparison and kimchi alert unit (S6 scope decision R4c/S10/s10_9/release_review/decision_s1039_s6_scope.r5.md).
    // All fourteen paths are outside the forbidden S6 scope. Changed and added links have distinct KRX rules.
    private class S1039Core(val path: String, val forbidden: Boolean, val fromReviewed: Boolean, val from: String, val to: String,
        val krxBefore: String, val krx: String)
    private val s1039Cores = listOf(
        S1039Core(base + "data/alerts/AlertFamilyRefresherRegistry.kt", forbidden = false, fromReviewed = false,
            "d410f17548a67b1972a34c9e60aa70d38c09836c4f0f7e96924d2cff46dd87cf",
            "310e047908e2ce05a455c7b536d886d11ceecb4eaeec1b241a7df6690a552641",
            "5eeb315067c9b97e3eef19f4467fe5760033b0688667b306da0f6ca5847c5464",
            "2407a376decb0c730d291de1f75f671ac95d90f6bb9285c1d4a2807757c916e6"),
        S1039Core(base + "data/alerts/ComparisonAlertSettingsOwner.kt", forbidden = false, fromReviewed = false,
            "0d41dd0d431935d5940ea3a4bf33ee8e1567f9c13b63b7d6c39b5ffd11cb281f",
            "15ae7e6a8a4d048fdf9a4513eee6061b06a9bd14ba0e60265ad2e2fcd909aa68",
            "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855",
            "a3e317dd5cd87a6a5ee5073d8440fcc4b0297b4cbaf214a72aeb5d9a1003beab"),
        S1039Core(base + "ui/alert/ComparisonAlertEditor.kt", forbidden = false, fromReviewed = false,
            "57f40c4e59f43dbee4a1799471a921c97396a490184f72375e2ca5a7160ae914",
            "52cb49f6db8d7fe6e09bd58ff8428f85638bfd5e620b8e45b4f7b7cb65263101",
            "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855",
            "89999158e8a923f097b701c5cf1a62065e446c09ebdae720ecdba68e97c63884"),
        S1039Core(base + "ui/alert/ComparisonAlertHistorySession.kt", forbidden = false, fromReviewed = false,
            "123526bee7a4cfa8c993bb5bf6e2b1a7f2b20728f456d94b757b71752981f186",
            "20c55eb422a5a6c0c45557f554448b00694193ef8a406d736d215e7a6d478a5e",
            "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855",
            "db87a13f6e138660142e63ac3dc4745ec6211e1e60ebfffe34e0320b8170a1e3"),
        S1039Core(base + "ui/alert/ComparisonAlertHistorySheet.kt", forbidden = false, fromReviewed = false,
            "75e88450879ed1147a3ad6fdc0f76164c4c95917b54a6b8c7a02c474474fc0eb",
            "c536fc052065c942441919d5fd9e8128ce85d997f29653f04314b6750eea357f",
            "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855",
            "200f06ed9a87e85dd5b67ea176787a261eb505deb51fe442c8509335e48edc83"),
        S1039Core(base + "ui/alert/ComparisonAlertSection.kt", forbidden = false, fromReviewed = false,
            "c18da35c476ff6969abcabb27ad0bd30ba54ab8283eab40b5e72e04b49b5cbbb",
            "dd374a217f70d8cbf6d750b9e6ed5b38c2d265b9062e2d802153d91e2874f28d",
            "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855",
            "9bc6df9a1ba7c38838ba651a8b5aa0a5eccf02c327d5f3dfa33908835664cfd8"),
        S1039Core(base + "ui/premium/PremiumTopicPresenter.kt", forbidden = false, fromReviewed = false,
            "082dd782b687198a627a856e830f3b31692fe1e3cc8c16e35fe92fbdcb874b11",
            "102efd2069d89185828157772f3a24a2b9a541b866c4812fb06d52a223f5b209",
            "2f778bb6d1eece826c44f5599e36dadfc5fe540bf2c7d88d2cf92f5b6ff901b7",
            "16f9fae4465a42375435e3f8c11baf16f2f54290c7f46784e612d3edf56d43b4"),
        S1039Core(base + "ui/premium/PremiumTopicUiState.kt", forbidden = false, fromReviewed = false,
            "15e5354f817329628ca57e476696e6f8aa84d498cb3a769c82ebb0b7dea8d488",
            "4fb7e57a33b45f0bf2214a996003fcb7bd9485e927dc22e608b3bb0b796b3e76",
            "91707d2d74555d99872c45c1797d0ab47c5139bf7fde961338e0b01720018e50",
            "dcb582ee501cd52e952e8925d260a695488543adde31dbe55e97b8bccec33b02"))
    private val s1039Reviewed get() = mapOf<String, JsonObject>(
        base + "data/alerts/ComparisonAlertRowPolicy.kt" to changedEntry(
            "36f0f92224b68abc6c60099c207476fe81239514efb844a6e1a378df602f8c17",
            "93aa0a8925b64cf8ce069a3c04cd047f06ce521bd3c37f7defae77106f88fd35"),
        base + "ui/alert/ComparisonAlertDraftRules.kt" to changedEntry(
            "80ac49d02f9354f93af8057abe4b3a085074210c18ecb268f0a84c94fe1e0593",
            "0b155db0fa23d460087ca9f1b443b92d66dfbf23c1d09102f8a2db04da0414f2"),
        base + "ui/alert/ComparisonAlertEditorSheet.kt" to changedEntry(
            "291c5eb4f8ae89988f095a08bb02f17b050278d46f65d1440ac963b15de1aba2",
            "e23572fed97276a7ed7dbd684c953ca04c4862e3b0f7d6c9307f475b960e8f80"),
        base + "ui/alert/ComparisonSourceGrid.kt" to changedEntry(
            "326349b5a2ad8c0d9678c1aac412c61ccb4ff40104fbba1db3a52d2d3bbc26b5",
            "31506c33b647f0ab3470aa0a82b5610f7da0d406172dd1cf63ce66816d10c54b"))
    private val s1039Changed get() = s1039Reviewed + s1039Cores.associate { it.path to changedEntry(it.from, it.to) }
    private val s1039FirstLinks = setOf<String>(
)
    private val s1039AddedRules = listOf(
        PostS6ApprovedDelta.AddedException("S10-39", PostS6ApprovedDelta.S1039_PARENT,
            PostS6ApprovedDelta.S1039_DECISION, base + "data/alerts/ComparisonAlertKrxPolicy.kt",
            "f640e17cc88d2b991b9044c1731855fd070cc64a401af5208e5aed30d9fdfe20", "59e9578ae79cb8960b0f413501cdd54e83fb27ca9aba5df557fa04c434653b58"),
        PostS6ApprovedDelta.AddedException("S10-39", PostS6ApprovedDelta.S1039_PARENT,
            PostS6ApprovedDelta.S1039_DECISION, base + "ui/alert/ComparisonKrxDisplay.kt",
            "89293c480bd22376b24a3f148b9df53d65f68babf929d4b91223365a7a3c6114", "cd547d24ebcd9eccb899113da8d5350d26f4eda1b0003f548810d8abaf3a46f1"))
    private val s1039Added = s1039AddedRules.associate { it.path to it.to }
    private val expectedS1039 get() = JsonObject(mapOf(
        "id" to JsonPrimitive("S10-39"),
        "source_parent" to JsonPrimitive(PostS6ApprovedDelta.S1039_PARENT),
        "approval_record_sha256" to JsonPrimitive(PostS6ApprovedDelta.S1039_DECISION),
        "changed" to JsonObject(s1039Changed),
        "added" to JsonObject(s1039Added.mapValues { JsonPrimitive(it.value) })))

    private val pinS1038 = "695310524d938cba79cdb34e75870bd569d899d71c5330b6c767547e0be02a07"
    private val rawS1038 by lazy {
        (rawS1039.toString(Charsets.UTF_8).substringBeforeLast(",\n    {\n      \"id\": \"S10-39\"") + "\n  ]\n}\n")
            .toByteArray().also { assertEquals(pinS1038, PostS6ApprovedDelta.sha(it)) }
    }
    private val jsonS1038 by lazy { Json.parseToJsonElement(rawS1038.toString(Charsets.UTF_8)).jsonObject }
    private val ledgerS1038 by lazy {
        val (found, ledger) = PostS6ApprovedDelta.parse(rawS1038, inventory, s64b, pinS1038)
        assertEquals(emptyList<String>(), found)
        checkNotNull(ledger)
    }

    /**
     * `krx/post_s6/s1039_parent_lines.json`: for each path this unit changed, the line ranges that differ from its parent and
     * the lines they held there, last range first (zero-based, half-open ranges of the current UTF-8 source lines). The restored
     * bytes are checked against the unit's `from`, so the resource vouches for nothing by itself.
     */
    private val s1039ParentLines by lazy {
        val stream = checkNotNull(javaClass.getResourceAsStream("/krx/post_s6/s1039_parent_lines.json")) { "premise: the parent lines exist" }
        val json = stream.use { Json.parseToJsonElement(it.readBytes().toString(Charsets.UTF_8)).jsonObject }
        assertEquals(setOf("schema", "parent", "files"), json.keys)
        assertEquals(JsonPrimitive(1), json["schema"])
        assertEquals(PostS6ApprovedDelta.S1039_PARENT, json.str("parent"))
        json.getValue("files").jsonObject.mapValues { (_, edits) ->
            edits.jsonArray.map { edit ->
                val (start, end, lines) = edit.jsonArray
                Triple(start.jsonPrimitive.content.toInt(), end.jsonPrimitive.content.toInt(), lines.jsonArray.map { it.jsonPrimitive.content })
            }
        }
    }

    /** Reconstruct S10-38 at e8980ea8: verify and drop both additions, then restore every changed path. */
    private val sourcesS1038 by lazy {
        val files = sourcesS1039.toMutableMap()
        for ((path, hash) in s1039Added) {
            val added = checkNotNull(files.remove(path)) { "missing $path" }
            assertEquals(path, hash, PostS6ApprovedDelta.sha(added))
        }
        assertEquals("S10-39 premise: parent lines for exactly the changed paths", s1039Changed.keys, s1039ParentLines.keys)
        for ((path, entry) in s1039Changed) {
            val bytes = files.getValue(path)
            assertEquals(path, entry.str("to"), PostS6ApprovedDelta.sha(bytes))
            files[path] = bytes.restoreLines {
                for ((start, end, original) in s1039ParentLines.getValue(path)) replaceLines(start, end, *original.toTypedArray())
            }.also { assertEquals(path, entry.str("from"), PostS6ApprovedDelta.sha(it)) }
        }
        assertEquals(emptyList<String>(), PostS6ApprovedDelta.actualErrors(ledgerS1038, files))
        files
    }

    private fun s1039NamesKrx(bytes: ByteArray) =
        Regex("(?i)krx").containsMatchIn(PostS6ApprovedDelta.codeAndStrings(bytes.toString(Charsets.UTF_8)))

    private fun s1039Forbidden(path: String) =
        path in PostS6ApprovedDelta.FORBIDDEN_PATHS || PostS6ApprovedDelta.FORBIDDEN_PREFIXES.any { path.startsWith(it) }

    private fun s1039Lost(core: S1039Core) =
        listOfNotNull("krx-before-unreviewed ${core.path}".takeIf { !core.fromReviewed })

    @Test fun S1039_F01_exactManifestLedgerAndSources() {
        val raw = rawS1039
        val latest = jsonS1039
        assertEquals(jsonS1038.with("units", JsonArray(jsonS1038.getValue("units").jsonArray + expectedS1039)), latest)
        assertEquals(pinS1039, PostS6ApprovedDelta.sha(raw))

        val before = ledgerS1038
        val ledger = ledgerS1039
        val from = s1039Changed.mapValues { it.value.str("from") }
        val to = s1039Changed.mapValues { it.value.str("to") }
        assertEquals("S10-39 premise: 4 reviewed changes and 8 core changes, one row per path", listOf(4, 8, 12),
            listOf(s1039Reviewed.size, s1039Cores.map { it.path }.toSet().size, s1039Changed.size))
        assertTrue("S10-39 premise: no core is among the reviewed changes", s1039Cores.none { it.path in s1039Reviewed })
        val firstLinks = from.filterKeys { it !in before.original }
        assertEquals("S10-39 premise: the paths changed for the first time since the freeze", s1039FirstLinks, firstLinks.keys)
        for ((path, hash) in firstLinks) {
            assertEquals("S10-39 premise: $path starts from its S64b product base", productBase.getValue(path), hash)
            val frozen = Json.parseToJsonElement(inventory.toString(Charsets.UTF_8)).jsonObject
            assertEquals(path, hash, frozen.getValue("source_files").jsonObject.str(path))
            assertFalse("S10-39 premise: $path was never changed or added before", path in before.final)
        }
        for ((path, hash) in from - firstLinks.keys) assertEquals("S10-39 premise: $path continues from its last link", hash, before.final[path])
        val absent = s1039Added.mapValues { null }
        for (path in s1039Added.keys) {
            assertFalse(path, path in before.final || path in productBase || path in s1039Changed)
            assertFalse(path, s1039Forbidden(path))
        }
        assertEquals(before.original + firstLinks + absent, ledger.original)
        assertEquals(before.final + to + s1039Added, ledger.final)
        assertEquals(before.lastFrom + from + absent, ledger.lastFrom)
        assertEquals(before.changed + firstLinks.keys, ledger.changed)
        assertEquals(before.added + s1039Added.keys, ledger.added)
        val additions = PostS6ApprovedDelta.ADDED_EXCEPTIONS.filter { it.unitId == "S10-39" }
        assertEquals(2, s1039Added.size)
        assertEquals(s1039AddedRules.toSet(), additions.toSet())
        assertEquals((before.lastAddedKrx - from.keys) + s1039AddedRules.associateBy { it.path }, ledger.lastAddedKrx)
        val owner38 = s1038Reviewed.getValue(s92aOwner)
        val owner39 = s1039Cores.single { it.path == s92aOwner }
        assertTrue(owner38.str("from") in PostS6ApprovedDelta.NO_KRX_REVIEWED)
        assertFalse(PostS6ApprovedDelta.CORE_EXCEPTIONS.any { it.unitId == "S10-38" && it.path == s92aOwner })
        assertEquals(owner38.str("to"), owner39.from)
        assertEquals(PostS6ApprovedDelta.sha(ByteArray(0)), owner39.krxBefore)
        // The registry continues its S10-38 core, the presenter and UI state their S10-37 cores.
        val continued = mapOf(registry to "S10-38", base + "ui/premium/PremiumTopicPresenter.kt" to "S10-37",
            base + "ui/premium/PremiumTopicUiState.kt" to "S10-37")
        for ((path, unit) in continued) {
            val prior = PostS6ApprovedDelta.CORE_EXCEPTIONS.single { it.unitId == unit && it.path == path }
            val next = s1039Cores.single { it.path == path }
            assertEquals(path, listOf(prior.to, prior.krxLinesSha256), listOf(next.from, next.krxBefore))
        }

        for ((path, entry) in s1039Reviewed) {
            assertFalse("S10-39 premise: outside the forbidden scope: $path", s1039Forbidden(path))
            assertTrue("$path: the bytes before S10-39 are reviewed KRX-free", entry.str("from") in PostS6ApprovedDelta.NO_KRX_REVIEWED)
        }
        assertTrue("S10-39 cores are outside the forbidden scope", s1039Cores.none { s1039Forbidden(it.path) })
        for (core in s1039Cores) {
            assertEquals("S10-39 premise: ${core.path} is forbidden", core.forbidden, s1039Forbidden(core.path))
            assertEquals("S10-39 premise: ${core.path}'s parent on the KRX-free list", core.fromReviewed,
                core.from in PostS6ApprovedDelta.NO_KRX_REVIEWED)
        }
        val cores = PostS6ApprovedDelta.CORE_EXCEPTIONS.filter { it.unitId == "S10-39" }
        assertEquals("S10-39: one core exception per core change", s1039Cores.size, cores.size)
        assertEquals(
            s1039Cores.associate { it.path to listOf(PostS6ApprovedDelta.S1039_PARENT, PostS6ApprovedDelta.S1039_DECISION, it.from, it.to, it.krx) },
            cores.associate { it.path to listOf(it.sourceParent, it.approvalRecordSha256, it.from, it.to, it.krxLinesSha256) })

        val actual = sourcesS1039
        assertEquals(emptyList<String>(), PostS6ApprovedDelta.actualErrors(ledger, actual))
        val parents = sourcesS1038
        assertEquals(actual.keys - s1039Added.keys, parents.keys)
        assertEquals(s1039Changed.keys, parents.filter { (path, bytes) -> !bytes.contentEquals(actual.getValue(path)) }.keys)
        for (path in s1039Reviewed.keys) {
            assertFalse("S10-39: $path named no KRX outside comments", s1039NamesKrx(parents.getValue(path)))
            assertFalse("S10-39: $path names no KRX outside comments", s1039NamesKrx(actual.getValue(path)))
        }
        fun text(files: Map<String, ByteArray>, path: String) = files.getValue(path).toString(Charsets.UTF_8)
        for (a in s1039AddedRules) {
            assertEquals(a.path, a.to, PostS6ApprovedDelta.sha(actual.getValue(a.path)))
            assertTrue(a.path, s1039NamesKrx(actual.getValue(a.path)))
            assertEquals(a.path, a.krxLinesSha256, PostS6ApprovedDelta.krxLinesSha256(text(actual, a.path)))
        }
        for (core in s1039Cores) {
            assertEquals(core.path, core.to, PostS6ApprovedDelta.sha(actual.getValue(core.path)))
            assertEquals(core.path, core.from, PostS6ApprovedDelta.sha(parents.getValue(core.path)))
            assertEquals(core.path, core.krx, PostS6ApprovedDelta.krxLinesSha256(text(actual, core.path)))
            assertEquals(core.path, core.krxBefore, PostS6ApprovedDelta.krxLinesSha256(text(parents, core.path)))
            assertTrue("S10-39: ${core.path} names KRX outside comments", s1039NamesKrx(actual.getValue(core.path)))
            assertEquals("S10-39: ${core.path}'s parent named KRX outside comments exactly when its pinned lines were not empty",
                core.krxBefore != PostS6ApprovedDelta.sha(ByteArray(0)), s1039NamesKrx(parents.getValue(core.path)))
            if (core.fromReviewed) assertFalse("S10-39: a parent on the KRX-free list named no KRX: ${core.path}",
                s1039NamesKrx(parents.getValue(core.path)))
        }
        assertEquals("S10-39: the KRX lines change in 8 of the 8 cores", 8, s1039Cores.count { it.krx != it.krxBefore })
        assertEquals("S10-39: a history path at its final bytes goes back to its history hash",
            ledger.original.filterKeys { it in s1039Changed }.mapNotNull { (path, hash) -> hash?.let { path to it } }.toMap(),
            PostS6ApprovedDelta.project(to + s1039Added, ledger))
    }

    @Test fun S1039_F02_pinFailsFirstForEveryChangedTail() {
        val text = rawS1039.toString(Charsets.UTF_8)
        val pin = pinS1039
        assertEquals(emptyList<String>(), errorsRaw(text, pin))
        val start = text.lastIndexOf("\"id\": \"S10-39\"")
        assertTrue(start >= 0)
        val prefix = text.take(start)
        val tail = text.drop(start)
        val fields = listOf("S10-39", PostS6ApprovedDelta.S1039_PARENT, PostS6ApprovedDelta.S1039_DECISION) +
            s1039Changed.keys + s1039Changed.values.flatMap { listOf(it.str("from"), it.str("to")) } + s1039Added.keys + s1039Added.values
        for (field in fields) {
            assertTrue(field, field in tail)
            assertEquals(field, "approval-pin", errorsRaw(prefix + tail.replace(field, someHash), pin).firstOrNull())
        }
        assertEquals(listOf("approval-pin"), errorsRaw(text + " ", pin))
    }

    @Test fun S1039_F03_withoutTheFilePinEachFieldStillBindsItsRule() {
        val text = rawS1039.toString(Charsets.UTF_8)
        assertEquals(emptyList<String>(), errorsRaw(text))
        val start = text.lastIndexOf("\"id\": \"S10-39\"")
        assertTrue(start >= 0)
        val prefix = text.take(start)
        val tail = text.drop(start)
        fun edited(label: String, old: String, new: String): List<String> {
            assertEquals("S10-39 premise: $label occurs once in the unit", 2, tail.split(old).size)
            return errorsRaw(prefix + tail.replace(old, new))
        }
        for ((path, entry) in s1039Reviewed) {
            val errors = edited("$path from", entry.str("from"), someHash)
            assertTrue("S10-39: $path must continue from its last link, got $errors", "from $path" in errors)
            assertTrue("S10-39: $path may not start from unreviewed bytes, got $errors", "krx-before-unreviewed $path" in errors)
        }
        for ((label, edit) in listOf(
            "unit" to ("\"id\": \"S10-39\"" to "\"id\": \"S10-39-probe\""),
            "parent" to (PostS6ApprovedDelta.S1039_PARENT to "0".repeat(39) + "1"),
            "approval" to (PostS6ApprovedDelta.S1039_DECISION to someHash)
        )) {
            assertEquals("S10-39: a different $label exposes each unreviewed core predecessor during parse",
                s1039Cores.flatMap { s1039Lost(it) }.toSet(), edited(label, edit.first, edit.second).toSet())
        }
        val actual = sourcesS1039
        fun moved(path: String) = path.removeSuffix(".kt") + "Probe.kt"
        for (core in s1039Cores) {
            val fromErrors = edited("${core.path} from", core.from, someHash)
            assertTrue("S10-39: ${core.path} must continue from its last link, got $fromErrors", "from ${core.path}" in fromErrors)
            assertTrue("S10-39: ${core.path} without its exact from is unreviewed, got $fromErrors",
                "krx-before-unreviewed ${core.path}" in fromErrors)
            val toErrors = edited("${core.path} to", core.to, someHash)
            assertEquals("S10-39: a different to loses ${core.path}'s exception and nothing else", s1039Lost(core).toSet(), toErrors.toSet())
            if (toErrors.isEmpty()) {
                // A parent on the KRX-free list: the manifest parses, and the actual sources still see the KRX lines.
                val (_, other) = PostS6ApprovedDelta.parse((prefix + tail.replace(core.to, someHash)).toByteArray(), inventory, s64b, null)
                assertEquals("S10-39: ${core.path} at another final is KRX-checked as any path",
                    listOf("actual-hash ${core.path}", "krx-reference ${core.path}"),
                    PostS6ApprovedDelta.actualErrors(checkNotNull(other), actual))
            }
            val pathErrors = edited("${core.path} path", "\"${core.path}\"", "\"${moved(core.path)}\"")
            assertTrue("S10-39: the exception does not follow ${core.path} to another path, got $pathErrors",
                "changed-missing ${moved(core.path)}" in pathErrors)
            if (!core.fromReviewed) assertTrue("S10-39: the moved ${core.path} starts from unreviewed bytes, got $pathErrors",
                "krx-before-unreviewed ${moved(core.path)}" in pathErrors)
        }
    }

    @Test fun S1039_F04_contaminatedSourcesAreRejectedAndStayVisible() {
        val actual = sourcesS1039
        val ledger = ledgerS1039
        assertEquals(emptyList<String>(), PostS6ApprovedDelta.actualErrors(ledger, actual))
        val cores = s1039Cores.map { it.path }.toSet()
        for (path in s1039Changed.keys + s1039Added.keys) {
            val bytes = actual.getValue(path) + "\nprivate const val S1039_PROBE = \"krx\"\n".toByteArray()
            val rule = when (path) {
                in cores -> "core-krx-lines $path"
                in s1039Added -> "added-krx-lines $path"
                else -> "krx-reference $path"
            }
            assertEquals(path, listOf("actual-hash $path", rule), PostS6ApprovedDelta.actualErrors(ledger, actual + (path to bytes)))
            val comment = actual.getValue(path) + "\n// krx\n".toByteArray()
            assertEquals("S10-39: a KRX word in a comment only: $path", listOf("actual-hash $path"),
                PostS6ApprovedDelta.actualErrors(ledger, actual + (path to comment)))
            val hash = PostS6ApprovedDelta.sha(bytes)
            assertEquals(path, mapOf(path to hash), PostS6ApprovedDelta.project(mapOf(path to hash), ledger))
        }
    }

    @Test fun S1039_F05_thePinnedLinesFollowTheExactLastLink() {
        val ledger = ledgerS1039
        val actual = sourcesS1039
        for (core in s1039Cores) {
            assertFalse("S10-39 premise: ${core.path}'s pinned KRX lines are not the empty text", core.krx == PostS6ApprovedDelta.sha(ByteArray(0)))
            // Without this unit's exact last link no rule vouches for the core's KRX lines.
            val otherFrom = PostS6ApprovedDelta.Ledger(ledger.original, ledger.final, ledger.lastFrom + (core.path to someHash), ledger.lastAddedKrx)
            assertEquals("S10-39: the pin binds through the exact last link only: ${core.path}", listOf("krx-reference ${core.path}"),
                PostS6ApprovedDelta.actualErrors(otherFrom, actual))
            val otherTo = PostS6ApprovedDelta.Ledger(ledger.original, ledger.final + (core.path to someHash), ledger.lastFrom, ledger.lastAddedKrx)
            val errors = PostS6ApprovedDelta.actualErrors(otherTo, actual)
            assertTrue("S10-39: another final for ${core.path} is not excepted, got $errors", "krx-reference ${core.path}" in errors)
        }
    }

    @Test fun S1039_F06_addedPinsBindOnlyToTheirOwnNewLink() {
        val ledger = ledgerS1039
        val actual = sourcesS1039
        for (rule in s1039AddedRules) {
            val path = rule.path
            assertTrue(rule.matches("S10-39", expectedS1039, path, rule.to, existed = false))
            assertFalse(rule.matches("S10-39", expectedS1039, path, rule.to, existed = true))
            assertFalse(rule.matches("S10-39-probe", expectedS1039, path, rule.to, existed = false))
            assertFalse(rule.matches("S10-39", expectedS1039.with("source_parent", JsonPrimitive("1".repeat(40))), path, rule.to, false))
            assertFalse(rule.matches("S10-39", expectedS1039.with("approval_record_sha256", JsonPrimitive(someHash)), path, rule.to, false))
            assertFalse(rule.matches("S10-39", expectedS1039, path + "Probe", rule.to, false))
            val different = expectedS1039.with("added", expectedS1039.getValue("added").jsonObject.with(path, JsonPrimitive(someHash)))
            val manifest = jsonS1038.with("units", JsonArray(jsonS1038.getValue("units").jsonArray + different))
            val (found, other) = PostS6ApprovedDelta.parse(manifest.toString().toByteArray(), inventory, s64b, null)
            assertEquals(emptyList<String>(), found)
            val changed = checkNotNull(other)
            assertEquals(ledger.lastAddedKrx - path, changed.lastAddedKrx)
            assertEquals(listOf("actual-hash $path", "krx-reference $path"), PostS6ApprovedDelta.actualErrors(changed, actual))
            val superseded = PostS6ApprovedDelta.Ledger(ledger.original, ledger.final, ledger.lastFrom + (path to someHash), ledger.lastAddedKrx)
            assertEquals(listOf("krx-reference $path"), PostS6ApprovedDelta.actualErrors(superseded, actual))
        }
    }

    // S10-40 is the paid alert card rework unit (S6 scope decision R4c/S10/s10_9/release_review/decision_s1040_s6_scope.r1.md).
    // All eleven paths are outside the forbidden S6 scope. Five cores continue their last core links; the addition names no KRX.
    private class S1040Core(val path: String, val forbidden: Boolean, val fromReviewed: Boolean, val from: String, val to: String,
        val krxBefore: String, val krx: String)
    private val s1040Cores = listOf(
        S1040Core(base + "ui/alert/ComparisonAlertSection.kt", forbidden = false, fromReviewed = false,
            "dd374a217f70d8cbf6d750b9e6ed5b38c2d265b9062e2d802153d91e2874f28d",
            "ee1bda75886db84caea187bafd0aa3c020c5b088e9ab952bcd6a08110b547989",
            "9bc6df9a1ba7c38838ba651a8b5aa0a5eccf02c327d5f3dfa33908835664cfd8",
            "77754fbca1c3672db5fb4fee96ad54b3db90e153d2191447aff94bc574e890da"),
        S1040Core(base + "ui/alert/SourceAlertSection.kt", forbidden = false, fromReviewed = false,
            "d9a1a86655b1a8adbd2880e80de0b6e6e1a427177ee0b1dafe79bd4c6cc3e8ab",
            "e235197c19e3980d56f80ee4536a8c592c2a11939f8e6de0f06522005dc218fe",
            "383cf880bebbd0364d1d559ec1f001ab5d2143b76b32e49bb58de8359bd3ffe9",
            "383cf880bebbd0364d1d559ec1f001ab5d2143b76b32e49bb58de8359bd3ffe9"),
        S1040Core(base + "ui/alert/SourceHistoryEntry.kt", forbidden = false, fromReviewed = false,
            "f4d667efb26964d622cf475465c809bbe018a83ddd84d38a2dd22cbd18626e2c",
            "49b3b9a38f6c855e510271a5f3d3b3fb36dd3f58e6ea79a7594ff84370dfb2d1",
            "7590472850f88ff2dbb2612a6d39a7d4088b27f9b646657b8474a0c45fc88435",
            "7590472850f88ff2dbb2612a6d39a7d4088b27f9b646657b8474a0c45fc88435"),
        S1040Core(base + "ui/premium/view/PremiumTopicRoute.kt", forbidden = false, fromReviewed = false,
            "02b4f17f52c541035477310a2c43c35f841a4cdf89da69d653088aaae1028f5f",
            "66f523a5d0783845ed04e7793767733b5fd68078ac6d0afb9dfffec778382a80",
            "6b5e42cf9d8546b05d689318d8bceee984df1cc996b43d3bf248c2c891ff4980",
            "6b5e42cf9d8546b05d689318d8bceee984df1cc996b43d3bf248c2c891ff4980"),
        S1040Core(base + "ui/premium/view/PremiumTopicScreen.kt", forbidden = false, fromReviewed = false,
            "677f8b7bbd4ecce41043e5a0966fbd69cacf3909e69c0ad24f1e4eafafdfaac4",
            "2bd7d841bc6fdf2d7214235c32e595e4dcf5e3bbcd5fcb2f147bf55be2f19db1",
            "8eeee50d344f940c79296b8b38d9a261e68697691a92468ccd9606af2be4a098",
            "8eeee50d344f940c79296b8b38d9a261e68697691a92468ccd9606af2be4a098"))
    private val s1040Reviewed get() = mapOf<String, JsonObject>(
        base + "ui/alert/AlertSection.kt" to changedEntry(
            "ed11e2689dc2135485b556a79ea82ff1da7957fcb579c9c4a60159c103712cad",
            "60ac4d80a64de4eaa035234000a4b451a9a1295c345e5ae42bcb8212b6015c3f"),
        base + "ui/alert/BankAlertSection.kt" to changedEntry(
            "8f5065fb39c923516cdf325e40df2652d83b2b11b7d7380c0fe60daf5d02777d",
            "1dce132b52fe2c2d0e03e46a4195cfaf307cc28be5490aa1bb809943cff1b2b6"),
        base + "ui/alert/BankHistoryEntry.kt" to changedEntry(
            "9a363edc8aa22765e676b5a8ba5535f8c48d26535e26fc2b54c0566bb0af8f6c",
            "d8505149867abd71199b2c744d28b86812ef8def117d1a19b91a9a9f8cb79dde"),
        base + "ui/alert/ComparisonAlertEditorSheet.kt" to changedEntry(
            "e23572fed97276a7ed7dbd684c953ca04c4862e3b0f7d6c9307f475b960e8f80",
            "019c29b07965dbc2014748efce332df558e4b1ee82a082403731accf65c9832f"),
        base + "ui/alert/SourceAlertEditorSheet.kt" to changedEntry(
            "99ec6c97f70c32e2cd51ac9af1b55746fa428c2b02d5a59786fc6e87001e4204",
            "35a8f38cf32bb1e2009e104ef3afdc38d4b218143871bec2e1ff4a65120f8a17"))
    private val s1040Changed get() = s1040Reviewed + s1040Cores.associate { it.path to changedEntry(it.from, it.to) }
    private val s1040FirstLinks = setOf<String>(
)
    private val s1040Added get() = mapOf<String, String>(
        base + "ui/alert/AlertCardParts.kt" to "5c7624f0067ffa824577a515ad5f798d4695f90cec5bb779d787ce48664dcf49")
    private val expectedS1040 get() = JsonObject(mapOf(
        "id" to JsonPrimitive("S10-40"),
        "source_parent" to JsonPrimitive(PostS6ApprovedDelta.S1040_PARENT),
        "approval_record_sha256" to JsonPrimitive(PostS6ApprovedDelta.S1040_DECISION),
        "changed" to JsonObject(s1040Changed),
        "added" to JsonObject(s1040Added.mapValues { JsonPrimitive(it.value) })))

    private val pinS1039 = "2299d8ef3558fcbb689230414c358f724633a6aa844df9597427882599b83f13"
    private val rawS1039 by lazy {
        (rawS1040.toString(Charsets.UTF_8).substringBeforeLast(",\n    {\n      \"id\": \"S10-40\"") + "\n  ]\n}\n")
            .toByteArray().also { assertEquals(pinS1039, PostS6ApprovedDelta.sha(it)) }
    }
    private val jsonS1039 by lazy { Json.parseToJsonElement(rawS1039.toString(Charsets.UTF_8)).jsonObject }
    private val ledgerS1039 by lazy {
        val (found, ledger) = PostS6ApprovedDelta.parse(rawS1039, inventory, s64b, pinS1039)
        assertEquals(emptyList<String>(), found)
        checkNotNull(ledger)
    }

    /**
     * `krx/post_s6/s1040_parent_lines.json`: for each path this unit changed, the line ranges that differ from its parent and
     * the lines they held there, last range first (zero-based, half-open ranges of the current UTF-8 source lines). The restored
     * bytes are checked against the unit's `from`, so the resource vouches for nothing by itself.
     */
    private val s1040ParentLines by lazy {
        val stream = checkNotNull(javaClass.getResourceAsStream("/krx/post_s6/s1040_parent_lines.json")) { "premise: the parent lines exist" }
        val json = stream.use { Json.parseToJsonElement(it.readBytes().toString(Charsets.UTF_8)).jsonObject }
        assertEquals(setOf("schema", "parent", "files"), json.keys)
        assertEquals(JsonPrimitive(1), json["schema"])
        assertEquals(PostS6ApprovedDelta.S1040_PARENT, json.str("parent"))
        json.getValue("files").jsonObject.mapValues { (_, edits) ->
            edits.jsonArray.map { edit ->
                val (start, end, lines) = edit.jsonArray
                Triple(start.jsonPrimitive.content.toInt(), end.jsonPrimitive.content.toInt(), lines.jsonArray.map { it.jsonPrimitive.content })
            }
        }
    }

    /** Reconstruct S10-39 at b2a90a9e: verify and drop the addition, then restore every changed path. */
    private val sourcesS1039 by lazy {
        val files = sourcesS1040.toMutableMap()
        for ((path, hash) in s1040Added) {
            val added = checkNotNull(files.remove(path)) { "missing $path" }
            assertEquals(path, hash, PostS6ApprovedDelta.sha(added))
        }
        assertEquals("S10-40 premise: parent lines for exactly the changed paths", s1040Changed.keys, s1040ParentLines.keys)
        for ((path, entry) in s1040Changed) {
            val bytes = files.getValue(path)
            assertEquals(path, entry.str("to"), PostS6ApprovedDelta.sha(bytes))
            files[path] = bytes.restoreLines {
                for ((start, end, original) in s1040ParentLines.getValue(path)) replaceLines(start, end, *original.toTypedArray())
            }.also { assertEquals(path, entry.str("from"), PostS6ApprovedDelta.sha(it)) }
        }
        assertEquals(emptyList<String>(), PostS6ApprovedDelta.actualErrors(ledgerS1039, files))
        files
    }

    private fun s1040NamesKrx(bytes: ByteArray) =
        Regex("(?i)krx").containsMatchIn(PostS6ApprovedDelta.codeAndStrings(bytes.toString(Charsets.UTF_8)))

    private fun s1040Forbidden(path: String) =
        path in PostS6ApprovedDelta.FORBIDDEN_PATHS || PostS6ApprovedDelta.FORBIDDEN_PREFIXES.any { path.startsWith(it) }

    private fun s1040Lost(core: S1040Core) =
        listOfNotNull("krx-before-unreviewed ${core.path}".takeIf { !core.fromReviewed })

    @Test fun S1040_F01_exactManifestLedgerAndSources() {
        val raw = rawS1040
        val latest = jsonS1040
        assertEquals(jsonS1039.with("units", JsonArray(jsonS1039.getValue("units").jsonArray + expectedS1040)), latest)
        assertEquals(pinS1040, PostS6ApprovedDelta.sha(raw))

        val before = ledgerS1039
        val ledger = ledgerS1040
        val from = s1040Changed.mapValues { it.value.str("from") }
        val to = s1040Changed.mapValues { it.value.str("to") }
        assertEquals("S10-40 premise: 5 reviewed changes, 5 core changes and 1 addition, one row per path",
            listOf(5, 5, 10, 1), listOf(s1040Reviewed.size, s1040Cores.map { it.path }.toSet().size, s1040Changed.size, s1040Added.size))
        assertTrue("S10-40 premise: no core is among the reviewed changes", s1040Cores.none { it.path in s1040Reviewed })
        val firstLinks = from.filterKeys { it !in before.original }
        assertEquals("S10-40 premise: the paths changed for the first time since the freeze", s1040FirstLinks, firstLinks.keys)
        for ((path, hash) in firstLinks) {
            assertEquals("S10-40 premise: $path starts from its S64b product base", productBase.getValue(path), hash)
            val frozen = Json.parseToJsonElement(inventory.toString(Charsets.UTF_8)).jsonObject
            assertEquals(path, hash, frozen.getValue("source_files").jsonObject.str(path))
            assertFalse("S10-40 premise: $path was never changed or added before", path in before.final)
        }
        for ((path, hash) in from - firstLinks.keys) assertEquals("S10-40 premise: $path continues from its last link", hash, before.final[path])
        val absent = s1040Added.mapValues { null }
        for (path in s1040Added.keys) {
            assertFalse(path, path in before.final || path in productBase || path in s1040Changed)
            assertFalse(path, s1040Forbidden(path))
            assertFalse("S10-40: $path is not in the S6 inventory", path in Json.parseToJsonElement(
                inventory.toString(Charsets.UTF_8)).jsonObject.getValue("source_files").jsonObject)
        }
        assertEquals(before.original + firstLinks + absent, ledger.original)
        assertEquals(before.final + to + s1040Added, ledger.final)
        assertEquals(before.lastFrom + from + absent, ledger.lastFrom)
        assertEquals(before.changed + firstLinks.keys, ledger.changed)
        assertEquals(before.added + s1040Added.keys, ledger.added)
        // The addition is plain (S10-32 precedent): no path exception, no pinned KRX lines, and no changed path was a pinned addition.
        assertTrue("S10-40: no path exception", PostS6ApprovedDelta.ADDED_EXCEPTIONS.none { it.unitId == "S10-40" })
        assertTrue("S10-40 premise: no changed path's last link was a pinned addition", from.keys.none { it in before.lastAddedKrx })
        assertEquals("S10-40: no path carries a pinned addition", before.lastAddedKrx, ledger.lastAddedKrx)
        // Every core continues its last core: the comparison section S10-39's, the source section, source history entry and
        // route S10-37's, the screen S10-35's.
        val continued = mapOf(s92bSection to "S10-39", base + "ui/alert/SourceAlertSection.kt" to "S10-37",
            base + "ui/alert/SourceHistoryEntry.kt" to "S10-37", route to "S10-37",
            base + "ui/premium/view/PremiumTopicScreen.kt" to "S10-35")
        assertEquals("S10-40 premise: the continued cores are the cores", s1040Cores.map { it.path }.toSet(), continued.keys)
        for ((path, unit) in continued) {
            val prior = PostS6ApprovedDelta.CORE_EXCEPTIONS.single { it.unitId == unit && it.path == path }
            val next = s1040Cores.single { it.path == path }
            assertEquals(path, listOf(prior.to, prior.krxLinesSha256), listOf(next.from, next.krxBefore))
        }

        for ((path, entry) in s1040Reviewed) {
            assertFalse("S10-40 premise: outside the forbidden scope: $path", s1040Forbidden(path))
            assertTrue("$path: the bytes before S10-40 are reviewed KRX-free", entry.str("from") in PostS6ApprovedDelta.NO_KRX_REVIEWED)
        }
        assertTrue("S10-40 cores are outside the forbidden scope", s1040Cores.none { s1040Forbidden(it.path) })
        for (core in s1040Cores) {
            assertEquals("S10-40 premise: ${core.path} is forbidden", core.forbidden, s1040Forbidden(core.path))
            assertEquals("S10-40 premise: ${core.path}'s parent on the KRX-free list", core.fromReviewed,
                core.from in PostS6ApprovedDelta.NO_KRX_REVIEWED)
        }
        val cores = PostS6ApprovedDelta.CORE_EXCEPTIONS.filter { it.unitId == "S10-40" }
        assertEquals("S10-40: one core exception per core change", s1040Cores.size, cores.size)
        assertEquals(
            s1040Cores.associate { it.path to listOf(PostS6ApprovedDelta.S1040_PARENT, PostS6ApprovedDelta.S1040_DECISION, it.from, it.to, it.krx) },
            cores.associate { it.path to listOf(it.sourceParent, it.approvalRecordSha256, it.from, it.to, it.krxLinesSha256) })

        val actual = sourcesS1040
        assertEquals(emptyList<String>(), PostS6ApprovedDelta.actualErrors(ledger, actual))
        val parents = sourcesS1039
        assertEquals(actual.keys - s1040Added.keys, parents.keys)
        assertEquals(s1040Changed.keys, parents.filter { (path, bytes) -> !bytes.contentEquals(actual.getValue(path)) }.keys)
        for (path in s1040Reviewed.keys) {
            assertFalse("S10-40: $path named no KRX outside comments", s1040NamesKrx(parents.getValue(path)))
            assertFalse("S10-40: $path names no KRX outside comments", s1040NamesKrx(actual.getValue(path)))
        }
        for ((path, hash) in s1040Added) {
            assertEquals(path, hash, PostS6ApprovedDelta.sha(actual.getValue(path)))
            assertFalse("S10-40: added $path names no KRX outside comments", s1040NamesKrx(actual.getValue(path)))
        }
        fun text(files: Map<String, ByteArray>, path: String) = files.getValue(path).toString(Charsets.UTF_8)
        for (core in s1040Cores) {
            assertEquals(core.path, core.to, PostS6ApprovedDelta.sha(actual.getValue(core.path)))
            assertEquals(core.path, core.from, PostS6ApprovedDelta.sha(parents.getValue(core.path)))
            assertEquals(core.path, core.krx, PostS6ApprovedDelta.krxLinesSha256(text(actual, core.path)))
            assertEquals(core.path, core.krxBefore, PostS6ApprovedDelta.krxLinesSha256(text(parents, core.path)))
            assertTrue("S10-40: ${core.path} names KRX outside comments", s1040NamesKrx(actual.getValue(core.path)))
            assertEquals("S10-40: ${core.path}'s parent named KRX outside comments exactly when its pinned lines were not empty",
                core.krxBefore != PostS6ApprovedDelta.sha(ByteArray(0)), s1040NamesKrx(parents.getValue(core.path)))
            if (core.fromReviewed) assertFalse("S10-40: a parent on the KRX-free list named no KRX: ${core.path}",
                s1040NamesKrx(parents.getValue(core.path)))
        }
        assertEquals("S10-40: the KRX lines change in 1 of the 5 cores", 1, s1040Cores.count { it.krx != it.krxBefore })
        assertEquals("S10-40: a history path at its final bytes goes back to its history hash; the added path is dropped",
            ledger.original.filterKeys { it in s1040Changed }.mapNotNull { (path, hash) -> hash?.let { path to it } }.toMap(),
            PostS6ApprovedDelta.project(to + s1040Added, ledger))
        // Last (r3), so a zero-decision rehearsal runs every assertion above and fails only here.
        assertFalse("S10-40: the decision is not the rehearsal placeholder", PostS6ApprovedDelta.S1040_DECISION == "0".repeat(64))
    }

    @Test fun S1040_F02_pinFailsFirstForEveryChangedTail() {
        val text = rawS1040.toString(Charsets.UTF_8)
        val pin = pinS1040
        assertEquals(emptyList<String>(), errorsRaw(text, pin))
        val start = text.lastIndexOf("\"id\": \"S10-40\"")
        assertTrue(start >= 0)
        val prefix = text.take(start)
        val tail = text.drop(start)
        val fields = listOf("S10-40", PostS6ApprovedDelta.S1040_PARENT, PostS6ApprovedDelta.S1040_DECISION) +
            s1040Changed.keys + s1040Changed.values.flatMap { listOf(it.str("from"), it.str("to")) } + s1040Added.keys + s1040Added.values
        for (field in fields) {
            assertTrue(field, field in tail)
            assertEquals(field, "approval-pin", errorsRaw(prefix + tail.replace(field, someHash), pin).firstOrNull())
        }
        assertEquals(listOf("approval-pin"), errorsRaw(text + " ", pin))
    }

    @Test fun S1040_F03_withoutTheFilePinEachFieldStillBindsItsRule() {
        val text = rawS1040.toString(Charsets.UTF_8)
        assertEquals(emptyList<String>(), errorsRaw(text))
        val start = text.lastIndexOf("\"id\": \"S10-40\"")
        assertTrue(start >= 0)
        val prefix = text.take(start)
        val tail = text.drop(start)
        fun edited(label: String, old: String, new: String): List<String> {
            assertEquals("S10-40 premise: $label occurs once in the unit", 2, tail.split(old).size)
            return errorsRaw(prefix + tail.replace(old, new))
        }
        for ((path, entry) in s1040Reviewed) {
            val errors = edited("$path from", entry.str("from"), someHash)
            assertTrue("S10-40: $path must continue from its last link, got $errors", "from $path" in errors)
            assertTrue("S10-40: $path may not start from unreviewed bytes, got $errors", "krx-before-unreviewed $path" in errors)
        }
        for ((label, edit) in listOf(
            "unit" to ("\"id\": \"S10-40\"" to "\"id\": \"S10-40-probe\""),
            "parent" to (PostS6ApprovedDelta.S1040_PARENT to "0".repeat(39) + "1"),
            "approval" to (PostS6ApprovedDelta.S1040_DECISION to someHash)
        )) {
            assertEquals("S10-40: a different $label exposes each unreviewed core predecessor during parse",
                s1040Cores.flatMap { s1040Lost(it) }.toSet(), edited(label, edit.first, edit.second).toSet())
        }
        // The addition carries no exception: its hash is bound by the file pin alone, its bytes by the actual sources (F04).
        for ((path, hash) in s1040Added) {
            assertEquals("S10-40: a different $path hash alone is caught by the pin only", emptyList<String>(),
                edited("$path hash", hash, someHash))
        }
        val actual = sourcesS1040
        fun moved(path: String) = path.removeSuffix(".kt") + "Probe.kt"
        for (core in s1040Cores) {
            val fromErrors = edited("${core.path} from", core.from, someHash)
            assertTrue("S10-40: ${core.path} must continue from its last link, got $fromErrors", "from ${core.path}" in fromErrors)
            assertTrue("S10-40: ${core.path} without its exact from is unreviewed, got $fromErrors",
                "krx-before-unreviewed ${core.path}" in fromErrors)
            val toErrors = edited("${core.path} to", core.to, someHash)
            assertEquals("S10-40: a different to loses ${core.path}'s exception and nothing else", s1040Lost(core).toSet(), toErrors.toSet())
            if (toErrors.isEmpty()) {
                // A parent on the KRX-free list: the manifest parses, and the actual sources still see the KRX lines.
                val (_, other) = PostS6ApprovedDelta.parse((prefix + tail.replace(core.to, someHash)).toByteArray(), inventory, s64b, null)
                assertEquals("S10-40: ${core.path} at another final is KRX-checked as any path",
                    listOf("actual-hash ${core.path}", "krx-reference ${core.path}"),
                    PostS6ApprovedDelta.actualErrors(checkNotNull(other), actual))
            }
            val pathErrors = edited("${core.path} path", "\"${core.path}\"", "\"${moved(core.path)}\"")
            assertTrue("S10-40: the exception does not follow ${core.path} to another path, got $pathErrors",
                "changed-missing ${moved(core.path)}" in pathErrors)
            if (!core.fromReviewed) assertTrue("S10-40: the moved ${core.path} starts from unreviewed bytes, got $pathErrors",
                "krx-before-unreviewed ${moved(core.path)}" in pathErrors)
        }
    }

    @Test fun S1040_F04_contaminatedSourcesAreRejectedAndStayVisible() {
        val actual = sourcesS1040
        val ledger = ledgerS1040
        assertEquals(emptyList<String>(), PostS6ApprovedDelta.actualErrors(ledger, actual))
        val cores = s1040Cores.map { it.path }.toSet()
        for (path in s1040Changed.keys + s1040Added.keys) {
            val bytes = actual.getValue(path) + "\nprivate const val S1040_PROBE = \"krx\"\n".toByteArray()
            // No pinned addition: the added path, like each reviewed path, is checked as any path.
            val rule = if (path in cores) "core-krx-lines $path" else "krx-reference $path"
            assertEquals(path, listOf("actual-hash $path", rule), PostS6ApprovedDelta.actualErrors(ledger, actual + (path to bytes)))
            val comment = actual.getValue(path) + "\n// krx\n".toByteArray()
            assertEquals("S10-40: a KRX word in a comment only: $path", listOf("actual-hash $path"),
                PostS6ApprovedDelta.actualErrors(ledger, actual + (path to comment)))
            val hash = PostS6ApprovedDelta.sha(bytes)
            assertEquals(path, mapOf(path to hash), PostS6ApprovedDelta.project(mapOf(path to hash), ledger))
        }
    }

    @Test fun S1040_F05_thePinnedLinesFollowTheExactLastLink() {
        val ledger = ledgerS1040
        val actual = sourcesS1040
        for (core in s1040Cores) {
            assertFalse("S10-40 premise: ${core.path}'s pinned KRX lines are not the empty text", core.krx == PostS6ApprovedDelta.sha(ByteArray(0)))
            // Without this unit's exact last link no rule vouches for the core's KRX lines.
            val otherFrom = PostS6ApprovedDelta.Ledger(ledger.original, ledger.final, ledger.lastFrom + (core.path to someHash), ledger.lastAddedKrx)
            assertEquals("S10-40: the pin binds through the exact last link only: ${core.path}", listOf("krx-reference ${core.path}"),
                PostS6ApprovedDelta.actualErrors(otherFrom, actual))
            val otherTo = PostS6ApprovedDelta.Ledger(ledger.original, ledger.final + (core.path to someHash), ledger.lastFrom, ledger.lastAddedKrx)
            val errors = PostS6ApprovedDelta.actualErrors(otherTo, actual)
            assertTrue("S10-40: another final for ${core.path} is not excepted, got $errors", "krx-reference ${core.path}" in errors)
        }
    }

    // S10-41 excludes the dollar index from the table timestamp (S6 scope decision R4c/S10/s10_9/release_review/decision_s1041_s6_scope.r1.md).
    // Both paths continue S10-39 with unchanged KRX lines.
    private class S1041Core(val path: String, val from: String, val to: String, val krxBefore: String, val krx: String)
    private val s1041Cores = listOf(
        S1041Core(base + "ui/premium/PremiumTopicPresenter.kt",
            "102efd2069d89185828157772f3a24a2b9a541b866c4812fb06d52a223f5b209",
            "e29e5d63d2bddc31b2fdd479b2adfedea4c7f6d062b2a6daf54fd3abc9b6c4b5",
            "16f9fae4465a42375435e3f8c11baf16f2f54290c7f46784e612d3edf56d43b4",
            "16f9fae4465a42375435e3f8c11baf16f2f54290c7f46784e612d3edf56d43b4"),
        S1041Core(base + "ui/premium/PremiumTopicUiState.kt",
            "4fb7e57a33b45f0bf2214a996003fcb7bd9485e927dc22e608b3bb0b796b3e76",
            "07e2ca905b659dcea5ca8efaa71565790f1d9ceb72bd48da265b9f859dab8e2a",
            "dcb582ee501cd52e952e8925d260a695488543adde31dbe55e97b8bccec33b02",
            "dcb582ee501cd52e952e8925d260a695488543adde31dbe55e97b8bccec33b02"))
    private val s1041Changed get() = s1041Cores.associate { it.path to changedEntry(it.from, it.to) }
    private val expectedS1041 get() = JsonObject(mapOf(
        "id" to JsonPrimitive("S10-41"),
        "source_parent" to JsonPrimitive(PostS6ApprovedDelta.S1041_PARENT),
        "approval_record_sha256" to JsonPrimitive(PostS6ApprovedDelta.S1041_DECISION),
        "changed" to JsonObject(s1041Changed),
        "added" to JsonObject(emptyMap())))

    private val pinS1040 = "97ee11a19c19c6b23273500ff68bae4cdf60d3570c731db8fd98a3e20de71724"
    private val rawS1040 by lazy {
        (rawS1041.toString(Charsets.UTF_8).substringBeforeLast(",\n    {\n      \"id\": \"S10-41\"") + "\n  ]\n}\n")
            .toByteArray().also { assertEquals(pinS1040, PostS6ApprovedDelta.sha(it)) }
    }
    private val jsonS1040 by lazy { Json.parseToJsonElement(rawS1040.toString(Charsets.UTF_8)).jsonObject }
    private val ledgerS1040 by lazy {
        val (found, ledger) = PostS6ApprovedDelta.parse(rawS1040, inventory, s64b, pinS1040)
        assertEquals(emptyList<String>(), found)
        checkNotNull(ledger)
    }

    /**
     * `krx/post_s6/s1041_parent_lines.json`: for each path this unit changed, the line ranges that differ from its parent and
     * the lines they held there, last range first (zero-based, half-open ranges of the current UTF-8 source lines). The restored
     * bytes are checked against the unit's `from`, so the resource vouches for nothing by itself.
     */
    private val s1041ParentLines by lazy {
        val stream = checkNotNull(javaClass.getResourceAsStream("/krx/post_s6/s1041_parent_lines.json")) { "premise: the parent lines exist" }
        val json = stream.use { Json.parseToJsonElement(it.readBytes().toString(Charsets.UTF_8)).jsonObject }
        assertEquals(setOf("schema", "parent", "files"), json.keys)
        assertEquals(JsonPrimitive(1), json["schema"])
        assertEquals(PostS6ApprovedDelta.S1041_PARENT, json.str("parent"))
        json.getValue("files").jsonObject.mapValues { (_, edits) ->
            edits.jsonArray.map { edit ->
                val (start, end, lines) = edit.jsonArray
                Triple(start.jsonPrimitive.content.toInt(), end.jsonPrimitive.content.toInt(), lines.jsonArray.map { it.jsonPrimitive.content })
            }
        }
    }

    /** Restore S10-40 source bytes at f447f377 using exactly the two changed ranges. */
    private val sourcesS1040 by lazy {
        val files = sourcesS1041.toMutableMap()
        assertEquals("S10-41 premise: parent lines for exactly the changed paths", s1041Changed.keys, s1041ParentLines.keys)
        val ranges = s1041ParentLines.mapValues { (_, edits) ->
            val (start, end, original) = edits.single()
            assertEquals(end - start, original.size)
            start to end
        }
        assertEquals(mapOf(presenter to (100 to 101), uiState to (22 to 24)), ranges)
        for ((path, entry) in s1041Changed) {
            val bytes = files.getValue(path)
            assertEquals(path, entry.str("to"), PostS6ApprovedDelta.sha(bytes))
            files[path] = bytes.restoreLines {
                for ((start, end, original) in s1041ParentLines.getValue(path)) replaceLines(start, end, *original.toTypedArray())
            }.also { assertEquals(path, entry.str("from"), PostS6ApprovedDelta.sha(it)) }
        }
        assertEquals(emptyList<String>(), PostS6ApprovedDelta.actualErrors(ledgerS1040, files))
        files
    }

    private fun s1041NamesKrx(bytes: ByteArray) =
        Regex("(?i)krx").containsMatchIn(PostS6ApprovedDelta.codeAndStrings(bytes.toString(Charsets.UTF_8)))

    private fun s1041Forbidden(path: String) =
        path in PostS6ApprovedDelta.FORBIDDEN_PATHS || PostS6ApprovedDelta.FORBIDDEN_PREFIXES.any { path.startsWith(it) }

    @Test fun S1041_F01_exactManifestLedgerAndSources() {
        val raw = rawS1041
        val latest = jsonS1041
        assertEquals(jsonS1040.with("units", JsonArray(jsonS1040.getValue("units").jsonArray + expectedS1041)), latest)
        assertEquals(pinS1041, PostS6ApprovedDelta.sha(raw))

        val before = ledgerS1040
        val ledger = ledgerS1041
        val from = s1041Changed.mapValues { it.value.str("from") }
        val to = s1041Changed.mapValues { it.value.str("to") }
        assertEquals(2, s1041Cores.size)
        assertEquals(setOf(presenter, uiState), s1041Changed.keys)
        assertTrue(before.changed.containsAll(from.keys))
        assertEquals(before.original, ledger.original)
        assertEquals(before.final + to, ledger.final)
        assertEquals(before.lastFrom + from, ledger.lastFrom)
        assertEquals(before.changed, ledger.changed)
        assertEquals(before.added, ledger.added)
        assertEquals(before.lastAddedKrx, ledger.lastAddedKrx)
        assertTrue(PostS6ApprovedDelta.ADDED_EXCEPTIONS.none { it.unitId == "S10-41" })
        for (core in s1041Cores) {
            val path = core.path
            assertFalse(path, s1041Forbidden(path))
            assertFalse(path, core.from in PostS6ApprovedDelta.NO_KRX_REVIEWED)
            assertFalse(path, path in before.lastAddedKrx)
            assertEquals(path, before.final.getValue(path), core.from)
            val previous = jsonS1040.getValue("units").jsonArray.map { it.jsonObject }.last {
                path in it.getValue("changed").jsonObject || path in it.getValue("added").jsonObject
            }
            assertEquals(path, "S10-39", previous.str("id"))
            val prior = PostS6ApprovedDelta.CORE_EXCEPTIONS.single { it.unitId == "S10-39" && it.path == path }
            assertEquals(path, listOf(prior.to, prior.krxLinesSha256), listOf(core.from, core.krxBefore))
            assertEquals(path, core.krxBefore, core.krx)
        }
        val cores = PostS6ApprovedDelta.CORE_EXCEPTIONS.filter { it.unitId == "S10-41" }
        assertEquals("S10-41: one core exception per core change", s1041Cores.size, cores.size)
        assertEquals(
            s1041Cores.associate { it.path to listOf(PostS6ApprovedDelta.S1041_PARENT, PostS6ApprovedDelta.S1041_DECISION, it.from, it.to, it.krx) },
            cores.associate { it.path to listOf(it.sourceParent, it.approvalRecordSha256, it.from, it.to, it.krxLinesSha256) })

        val actual = sourcesS1041
        assertEquals(emptyList<String>(), PostS6ApprovedDelta.actualErrors(ledger, actual))
        val parents = sourcesS1040
        assertEquals(actual.keys, parents.keys)
        assertEquals(s1041Changed.keys, parents.filter { (path, bytes) -> !bytes.contentEquals(actual.getValue(path)) }.keys)
        fun text(files: Map<String, ByteArray>, path: String) = files.getValue(path).toString(Charsets.UTF_8)
        for (core in s1041Cores) {
            assertEquals(core.path, core.to, PostS6ApprovedDelta.sha(actual.getValue(core.path)))
            assertEquals(core.path, core.from, PostS6ApprovedDelta.sha(parents.getValue(core.path)))
            assertEquals(core.path, core.krx, PostS6ApprovedDelta.krxLinesSha256(text(actual, core.path)))
            assertEquals(core.path, core.krxBefore, PostS6ApprovedDelta.krxLinesSha256(text(parents, core.path)))
            assertTrue("S10-41: ${core.path} names KRX outside comments", s1041NamesKrx(actual.getValue(core.path)))
            assertTrue(core.path, s1041NamesKrx(parents.getValue(core.path)))
        }
        assertEquals(to.mapValues { ledger.original.getValue(it.key)!! }, PostS6ApprovedDelta.project(to, ledger))
        // Keep this last so rehearsal exercises every other assertion first.
        assertFalse("S10-41: the decision is not the rehearsal placeholder", PostS6ApprovedDelta.S1041_DECISION == "0".repeat(64))
    }

    @Test fun S1041_F02_pinFailsFirstForEveryChangedTail() {
        val text = rawS1041.toString(Charsets.UTF_8)
        val pin = pinS1041
        assertEquals(emptyList<String>(), errorsRaw(text, pin))
        val start = text.lastIndexOf("\"id\": \"S10-41\"")
        assertTrue(start >= 0)
        val prefix = text.take(start)
        val tail = text.drop(start)
        val fields = listOf("S10-41", PostS6ApprovedDelta.S1041_PARENT, PostS6ApprovedDelta.S1041_DECISION) +
            s1041Changed.keys + s1041Changed.values.flatMap { listOf(it.str("from"), it.str("to")) }
        for (field in fields) {
            assertTrue(field, field in tail)
            assertEquals(field, "approval-pin", errorsRaw(prefix + tail.replace(field, someHash), pin).firstOrNull())
        }
        assertEquals(listOf("approval-pin"), errorsRaw(text + " ", pin))
    }

    @Test fun S1041_F03_withoutTheFilePinEachFieldStillBindsItsRule() {
        val text = rawS1041.toString(Charsets.UTF_8)
        assertEquals(emptyList<String>(), errorsRaw(text))
        val start = text.lastIndexOf("\"id\": \"S10-41\"")
        assertTrue(start >= 0)
        val prefix = text.take(start)
        val tail = text.drop(start)
        fun edited(label: String, old: String, new: String): List<String> {
            assertEquals("S10-41 premise: $label occurs once in the unit", 2, tail.split(old).size)
            return errorsRaw(prefix + tail.replace(old, new))
        }
        for ((label, edit) in listOf(
            "unit" to ("\"id\": \"S10-41\"" to "\"id\": \"S10-41-probe\""),
            "parent" to (PostS6ApprovedDelta.S1041_PARENT to "0".repeat(39) + "1"),
            "approval" to (PostS6ApprovedDelta.S1041_DECISION to someHash)
        )) {
            assertEquals(label, s1041Cores.map { "krx-before-unreviewed ${it.path}" }.toSet(),
                edited(label, edit.first, edit.second).toSet())
        }
        for (core in s1041Cores) {
            val path = core.path
            val lost = "krx-before-unreviewed $path"
            assertEquals(path, listOf("from $path", lost), edited("$path from", core.from, someHash))
            assertEquals(path, listOf(lost), edited("$path to", core.to, someHash))
            val moved = path.removeSuffix(".kt") + "Probe.kt"
            assertEquals(path, listOf("changed-missing $moved", "krx-before-unreviewed $moved"),
                edited("$path path", "\"$path\"", "\"$moved\""))
        }
    }

    @Test fun S1041_F04_contaminatedSourcesAreRejectedAndStayVisible() {
        val actual = sourcesS1041
        val ledger = ledgerS1041
        assertEquals(emptyList<String>(), PostS6ApprovedDelta.actualErrors(ledger, actual))
        for (path in s1041Changed.keys) {
            val original = actual.getValue(path)
            val moved = path.removeSuffix(".kt") + "Probe.kt"
            assertFalse(moved in actual)
            assertEquals(path, listOf("missing $path"), PostS6ApprovedDelta.actualErrors(ledger, actual - path))
            assertEquals(path, listOf("missing $path"), PostS6ApprovedDelta.actualErrors(ledger, (actual - path) + (moved to original)))
            val bytes = original + "\nprivate const val S1041_PROBE = \"krx\"\n".toByteArray()
            assertEquals(path, listOf("actual-hash $path", "core-krx-lines $path"),
                PostS6ApprovedDelta.actualErrors(ledger, actual + (path to bytes)))
            val comment = actual.getValue(path) + "\n// krx\n".toByteArray()
            assertEquals("S10-41: a KRX word in a comment only: $path", listOf("actual-hash $path"),
                PostS6ApprovedDelta.actualErrors(ledger, actual + (path to comment)))
            val hash = PostS6ApprovedDelta.sha(bytes)
            assertEquals(path, mapOf(path to hash), PostS6ApprovedDelta.project(mapOf(path to hash), ledger))
        }
    }

    @Test fun S1041_F05_thePinnedLinesFollowTheExactLastLink() {
        val ledger = ledgerS1041
        val actual = sourcesS1041
        for (core in s1041Cores) {
            assertFalse("S10-41 premise: ${core.path}'s pinned KRX lines are not the empty text", core.krx == PostS6ApprovedDelta.sha(ByteArray(0)))
            // Without this unit's exact last link no rule vouches for the core's KRX lines.
            val otherFrom = PostS6ApprovedDelta.Ledger(ledger.original, ledger.final, ledger.lastFrom + (core.path to someHash), ledger.lastAddedKrx)
            assertEquals("S10-41: the pin binds through the exact last link only: ${core.path}", listOf("krx-reference ${core.path}"),
                PostS6ApprovedDelta.actualErrors(otherFrom, actual))
            val otherTo = PostS6ApprovedDelta.Ledger(ledger.original, ledger.final + (core.path to someHash), ledger.lastFrom, ledger.lastAddedKrx)
            assertEquals(core.path, listOf("actual-hash ${core.path}", "krx-reference ${core.path}"),
                PostS6ApprovedDelta.actualErrors(otherTo, actual))
            // project checks final hashes. The exact lastFrom is enforced by actualErrors above.
            val hashes = mapOf(core.path to core.to)
            assertEquals(mapOf(core.path to ledger.original.getValue(core.path)!!), PostS6ApprovedDelta.project(hashes, ledger))
            assertEquals(hashes, PostS6ApprovedDelta.project(hashes, otherTo))
            val changed = mapOf(core.path to someHash)
            assertEquals(changed, PostS6ApprovedDelta.project(changed, ledger))
        }
    }

    // S10-42 adds the ciMinified-only C4 diagnostic to the coordinator (S6 scope decision R4c/S10/s10_9/release_review/decision_s1042_s6_scope.r3.md).
    // The path continues S10-21 inside the forbidden scope with unchanged KRX lines.
    private class S1042Core(val path: String, val from: String, val to: String, val krxBefore: String, val krx: String) {
        val forbidden = true
        val fromReviewed = false
    }
    private val s1042Cores = listOf(
        S1042Core(base + "data/entitlements/PremiumAccessCoordinator.kt",
            "086ba7c9dc1acf90274dc7eb4aec3092e66dab41e8fdffc67060d19d902335b7",
            "1e5d6afc0004197e9cdc92eb8fe1cd0302cda2c6a3b95e19ebd23dc252d1e7ce",
            "0a4a00eb92147d5229c916e0220191a6b6c3bbfd8e260f0b20a0e484cadf8052",
            "0a4a00eb92147d5229c916e0220191a6b6c3bbfd8e260f0b20a0e484cadf8052"))
    private val s1042Coordinator = base + "data/entitlements/PremiumAccessCoordinator.kt"
    private val s1042Changed get() = s1042Cores.associate { it.path to changedEntry(it.from, it.to) }
    private val expectedS1042 get() = JsonObject(mapOf(
        "id" to JsonPrimitive("S10-42"),
        "source_parent" to JsonPrimitive(PostS6ApprovedDelta.S1042_PARENT),
        "approval_record_sha256" to JsonPrimitive(PostS6ApprovedDelta.S1042_DECISION),
        "changed" to JsonObject(s1042Changed),
        "added" to JsonObject(emptyMap())))

    private val pinS1041 = "89f3679996c28949c8996403a0b3939f6cce4ff9cf85f174cb9d73435d52a8ee"
    private val rawS1041 by lazy {
        (rawS1042.toString(Charsets.UTF_8).substringBeforeLast(",\n    {\n      \"id\": \"S10-42\"") + "\n  ]\n}\n")
            .toByteArray().also { assertEquals(pinS1041, PostS6ApprovedDelta.sha(it)) }
    }
    private val jsonS1041 by lazy { Json.parseToJsonElement(rawS1041.toString(Charsets.UTF_8)).jsonObject }
    private val ledgerS1041 by lazy {
        val (found, ledger) = PostS6ApprovedDelta.parse(rawS1041, inventory, s64b, pinS1041)
        assertEquals(emptyList<String>(), found)
        checkNotNull(ledger)
    }

    /**
     * `krx/post_s6/s1042_parent_lines.json`: for each path this unit changed, the line ranges that differ from its parent and
     * the lines they held there, last range first (zero-based, half-open ranges of the current UTF-8 source lines). The restored
     * bytes are checked against the unit's `from`, so the resource vouches for nothing by itself.
     */
    private val s1042ParentLines by lazy {
        val stream = checkNotNull(javaClass.getResourceAsStream("/krx/post_s6/s1042_parent_lines.json")) { "premise: the parent lines exist" }
        val json = stream.use { Json.parseToJsonElement(it.readBytes().toString(Charsets.UTF_8)).jsonObject }
        assertEquals(setOf("schema", "parent", "files"), json.keys)
        assertEquals(JsonPrimitive(1), json["schema"])
        assertEquals(PostS6ApprovedDelta.S1042_PARENT, json.str("parent"))
        json.getValue("files").jsonObject.mapValues { (_, edits) ->
            edits.jsonArray.map { edit ->
                val (start, end, lines) = edit.jsonArray
                Triple(start.jsonPrimitive.content.toInt(), end.jsonPrimitive.content.toInt(), lines.jsonArray.map { it.jsonPrimitive.content })
            }
        }
    }

    /** Restore S10-41 source bytes at 037320ee using exactly the eight changed ranges. */
    private val sourcesS1041 by lazy {
        val files = sourcesS1042.toMutableMap()
        assertEquals("S10-42 premise: parent lines for exactly the changed paths", s1042Changed.keys, s1042ParentLines.keys)
        val ranges = s1042ParentLines.mapValues { (_, edits) -> edits.map { (start, end, original) -> Triple(start, end, original.size) } }
        assertEquals(mapOf(s1042Coordinator to listOf(
            Triple(3712, 3717, 1), Triple(2618, 2640, 0), Triple(2592, 2595, 0), Triple(2531, 2532, 0),
            Triple(2260, 2262, 1), Triple(2090, 2092, 1), Triple(130, 131, 0), Triple(2, 4, 0))), ranges)
        for ((path, entry) in s1042Changed) {
            val bytes = files.getValue(path)
            assertEquals(path, entry.str("to"), PostS6ApprovedDelta.sha(bytes))
            files[path] = bytes.restoreLines {
                for ((start, end, original) in s1042ParentLines.getValue(path)) replaceLines(start, end, *original.toTypedArray())
            }.also { assertEquals(path, entry.str("from"), PostS6ApprovedDelta.sha(it)) }
        }
        assertEquals(emptyList<String>(), PostS6ApprovedDelta.actualErrors(ledgerS1041, files))
        files
    }

    private fun s1042NamesKrx(bytes: ByteArray) =
        Regex("(?i)krx").containsMatchIn(PostS6ApprovedDelta.codeAndStrings(bytes.toString(Charsets.UTF_8)))

    private fun s1042Forbidden(path: String) =
        path in PostS6ApprovedDelta.FORBIDDEN_PATHS || PostS6ApprovedDelta.FORBIDDEN_PREFIXES.any { path.startsWith(it) }

    private fun s1042Lost(core: S1042Core) = listOfNotNull(
        "forbidden ${core.path}".takeIf { core.forbidden },
        "krx-before-unreviewed ${core.path}".takeIf { !core.fromReviewed })

    @Test fun S1042_F01_exactManifestLedgerAndSources() {
        val raw = rawS1042
        val latest = jsonS1042
        assertEquals(jsonS1041.with("units", JsonArray(jsonS1041.getValue("units").jsonArray + expectedS1042)), latest)
        assertEquals(pinS1042, PostS6ApprovedDelta.sha(raw))

        val before = ledgerS1041
        val ledger = ledgerS1042
        val from = s1042Changed.mapValues { it.value.str("from") }
        val to = s1042Changed.mapValues { it.value.str("to") }
        assertEquals(1, s1042Cores.size)
        assertEquals(setOf(s1042Coordinator), s1042Changed.keys)
        assertTrue(before.changed.containsAll(from.keys))
        assertEquals(before.original, ledger.original)
        assertEquals(before.final + to, ledger.final)
        assertEquals(before.lastFrom + from, ledger.lastFrom)
        assertEquals(before.changed, ledger.changed)
        assertEquals(before.added, ledger.added)
        assertEquals(before.lastAddedKrx, ledger.lastAddedKrx)
        assertTrue(PostS6ApprovedDelta.ADDED_EXCEPTIONS.none { it.unitId == "S10-42" })
        for (core in s1042Cores) {
            val path = core.path
            assertTrue(path, s1042Forbidden(path))
            assertEquals(path, core.forbidden, s1042Forbidden(path))
            assertFalse(path, core.from in PostS6ApprovedDelta.NO_KRX_REVIEWED)
            assertFalse(path, path in before.lastAddedKrx)
            assertEquals(path, before.final.getValue(path), core.from)
            val previous = jsonS1041.getValue("units").jsonArray.map { it.jsonObject }.last {
                path in it.getValue("changed").jsonObject || path in it.getValue("added").jsonObject
            }
            assertEquals(path, "S10-21", previous.str("id"))
            val prior = PostS6ApprovedDelta.CORE_EXCEPTIONS.single { it.unitId == "S10-21" && it.path == path }
            assertEquals(path, listOf(prior.to, prior.krxLinesSha256), listOf(core.from, core.krxBefore))
            assertEquals(path, core.krxBefore, core.krx)
        }
        val cores = PostS6ApprovedDelta.CORE_EXCEPTIONS.filter { it.unitId == "S10-42" }
        assertEquals("S10-42: one core exception per core change", s1042Cores.size, cores.size)
        assertEquals(
            s1042Cores.associate { it.path to listOf(PostS6ApprovedDelta.S1042_PARENT, PostS6ApprovedDelta.S1042_DECISION, it.from, it.to, it.krx) },
            cores.associate { it.path to listOf(it.sourceParent, it.approvalRecordSha256, it.from, it.to, it.krxLinesSha256) })

        val actual = sourcesS1042
        assertEquals(emptyList<String>(), PostS6ApprovedDelta.actualErrors(ledger, actual))
        val parents = sourcesS1041
        assertEquals(actual.keys, parents.keys)
        assertEquals(s1042Changed.keys, parents.filter { (path, bytes) -> !bytes.contentEquals(actual.getValue(path)) }.keys)
        fun text(files: Map<String, ByteArray>, path: String) = files.getValue(path).toString(Charsets.UTF_8)
        for (core in s1042Cores) {
            assertEquals(core.path, core.to, PostS6ApprovedDelta.sha(actual.getValue(core.path)))
            assertEquals(core.path, core.from, PostS6ApprovedDelta.sha(parents.getValue(core.path)))
            assertEquals(core.path, core.krx, PostS6ApprovedDelta.krxLinesSha256(text(actual, core.path)))
            assertEquals(core.path, core.krxBefore, PostS6ApprovedDelta.krxLinesSha256(text(parents, core.path)))
            assertTrue("S10-42: ${core.path} names KRX outside comments", s1042NamesKrx(actual.getValue(core.path)))
            assertTrue(core.path, s1042NamesKrx(parents.getValue(core.path)))
        }
        assertEquals(to.mapValues { ledger.original.getValue(it.key)!! }, PostS6ApprovedDelta.project(to, ledger))
        // Keep this last so rehearsal exercises every other assertion first.
        assertFalse("S10-42: the decision is not the rehearsal placeholder", PostS6ApprovedDelta.S1042_DECISION == "0".repeat(64))
    }

    @Test fun S1042_F02_pinFailsFirstForEveryChangedTail() {
        val text = rawS1042.toString(Charsets.UTF_8)
        val pin = pinS1042
        assertEquals(emptyList<String>(), errorsRaw(text, pin))
        val start = text.lastIndexOf("\"id\": \"S10-42\"")
        assertTrue(start >= 0)
        val prefix = text.take(start)
        val tail = text.drop(start)
        val fields = listOf("S10-42", PostS6ApprovedDelta.S1042_PARENT, PostS6ApprovedDelta.S1042_DECISION) +
            s1042Changed.keys + s1042Changed.values.flatMap { listOf(it.str("from"), it.str("to")) }
        for (field in fields) {
            assertTrue(field, field in tail)
            assertEquals(field, "approval-pin", errorsRaw(prefix + tail.replace(field, someHash), pin).firstOrNull())
        }
        assertEquals(listOf("approval-pin"), errorsRaw(text + " ", pin))
    }

    @Test fun S1042_F03_withoutTheFilePinEachFieldStillBindsItsRule() {
        val text = rawS1042.toString(Charsets.UTF_8)
        assertEquals(emptyList<String>(), errorsRaw(text))
        val start = text.lastIndexOf("\"id\": \"S10-42\"")
        assertTrue(start >= 0)
        val prefix = text.take(start)
        val tail = text.drop(start)
        fun edited(label: String, old: String, new: String): List<String> {
            assertEquals("S10-42 premise: $label occurs once in the unit", 2, tail.split(old).size)
            return errorsRaw(prefix + tail.replace(old, new))
        }
        for ((label, edit) in listOf(
            "unit" to ("\"id\": \"S10-42\"" to "\"id\": \"S10-42-probe\""),
            "parent" to (PostS6ApprovedDelta.S1042_PARENT to "0".repeat(39) + "1"),
            "approval" to (PostS6ApprovedDelta.S1042_DECISION to someHash)
        )) {
            assertEquals(label, s1042Cores.flatMap { s1042Lost(it) }.toSet(),
                edited(label, edit.first, edit.second).toSet())
        }
        for (core in s1042Cores) {
            val path = core.path
            val lost = s1042Lost(core)
            assertEquals(path, (listOf("from $path") + lost).toSet(), edited("$path from", core.from, someHash).toSet())
            assertEquals(path, lost.toSet(), edited("$path to", core.to, someHash).toSet())
            val moved = path.removeSuffix(".kt") + "Probe.kt"
            assertEquals(path, setOf("changed-missing $moved", "forbidden $moved", "krx-before-unreviewed $moved"),
                edited("$path path", "\"$path\"", "\"$moved\"").toSet())
        }
    }

    @Test fun S1042_F04_contaminatedSourcesAreRejectedAndStayVisible() {
        val actual = sourcesS1042
        val ledger = ledgerS1042
        assertEquals(emptyList<String>(), PostS6ApprovedDelta.actualErrors(ledger, actual))
        for (path in s1042Changed.keys) {
            val original = actual.getValue(path)
            val moved = path.removeSuffix(".kt") + "Probe.kt"
            assertFalse(moved in actual)
            assertEquals(path, listOf("missing $path"), PostS6ApprovedDelta.actualErrors(ledger, actual - path))
            assertEquals(path, listOf("missing $path"), PostS6ApprovedDelta.actualErrors(ledger, (actual - path) + (moved to original)))
            val bytes = original + "\nprivate const val S1042_PROBE = \"krx\"\n".toByteArray()
            assertEquals(path, listOf("actual-hash $path", "core-krx-lines $path"),
                PostS6ApprovedDelta.actualErrors(ledger, actual + (path to bytes)))
            val comment = actual.getValue(path) + "\n// krx\n".toByteArray()
            assertEquals("S10-42: a KRX word in a comment only: $path", listOf("actual-hash $path"),
                PostS6ApprovedDelta.actualErrors(ledger, actual + (path to comment)))
            val hash = PostS6ApprovedDelta.sha(bytes)
            assertEquals(path, mapOf(path to hash), PostS6ApprovedDelta.project(mapOf(path to hash), ledger))
        }
    }

    @Test fun S1042_F05_thePinnedLinesFollowTheExactLastLink() {
        val ledger = ledgerS1042
        val actual = sourcesS1042
        for (core in s1042Cores) {
            assertFalse("S10-42 premise: ${core.path}'s pinned KRX lines are not the empty text", core.krx == PostS6ApprovedDelta.sha(ByteArray(0)))
            // Without this unit's exact last link no rule vouches for the core's KRX lines.
            val otherFrom = PostS6ApprovedDelta.Ledger(ledger.original, ledger.final, ledger.lastFrom + (core.path to someHash), ledger.lastAddedKrx)
            assertEquals("S10-42: the pin binds through the exact last link only: ${core.path}", listOf("krx-reference ${core.path}"),
                PostS6ApprovedDelta.actualErrors(otherFrom, actual))
            val otherTo = PostS6ApprovedDelta.Ledger(ledger.original, ledger.final + (core.path to someHash), ledger.lastFrom, ledger.lastAddedKrx)
            assertEquals(core.path, listOf("actual-hash ${core.path}", "krx-reference ${core.path}"),
                PostS6ApprovedDelta.actualErrors(otherTo, actual))
            // project checks final hashes. The exact lastFrom is enforced by actualErrors above.
            val hashes = mapOf(core.path to core.to)
            assertEquals(mapOf(core.path to ledger.original.getValue(core.path)!!), PostS6ApprovedDelta.project(hashes, ledger))
            assertEquals(hashes, PostS6ApprovedDelta.project(hashes, otherTo))
            val changed = mapOf(core.path to someHash)
            assertEquals(changed, PostS6ApprovedDelta.project(changed, ledger))
        }
    }

    // S10-43 is the paid alert row spacing and iOS-sized history sheet unit (S6 scope decision R4c/S10/s10_9/release_review/decision_s1043_s6_scope.r2.md).
    // All six paths are outside the forbidden S6 scope. Four cores continue their last core links with unchanged KRX lines;
    // two ordinary links start at reviewed KRX-free bytes. No addition.
    private class S1043Core(val path: String, val forbidden: Boolean, val fromReviewed: Boolean, val from: String, val to: String,
        val krxBefore: String, val krx: String)
    private val s1043Cores = listOf(
        S1043Core(base + "ui/alert/ComparisonAlertHistorySheet.kt", forbidden = false, fromReviewed = false,
            "c536fc052065c942441919d5fd9e8128ce85d997f29653f04314b6750eea357f",
            "19cde7ef33cd82274ca36489d063825cca7e22ae78b2e1e61e83bfa31906739c",
            "200f06ed9a87e85dd5b67ea176787a261eb505deb51fe442c8509335e48edc83",
            "200f06ed9a87e85dd5b67ea176787a261eb505deb51fe442c8509335e48edc83"),
        S1043Core(base + "ui/alert/ComparisonAlertSection.kt", forbidden = false, fromReviewed = false,
            "ee1bda75886db84caea187bafd0aa3c020c5b088e9ab952bcd6a08110b547989",
            "ecb480d408ef383090f5186d6fb6f05073430e0672814744d233e323eee28270",
            "77754fbca1c3672db5fb4fee96ad54b3db90e153d2191447aff94bc574e890da",
            "77754fbca1c3672db5fb4fee96ad54b3db90e153d2191447aff94bc574e890da"),
        S1043Core(base + "ui/alert/SourceAlertSection.kt", forbidden = false, fromReviewed = false,
            "e235197c19e3980d56f80ee4536a8c592c2a11939f8e6de0f06522005dc218fe",
            "b94b63b438c8c57f94bbbb6798f3c79d5656a8544d82e14bd5958024119a1354",
            "383cf880bebbd0364d1d559ec1f001ab5d2143b76b32e49bb58de8359bd3ffe9",
            "383cf880bebbd0364d1d559ec1f001ab5d2143b76b32e49bb58de8359bd3ffe9"),
        S1043Core(base + "ui/alert/SourceHistorySheet.kt", forbidden = false, fromReviewed = false,
            "54a0857df120eb1ad3ef928dc07747362b9c89bb67a2c95081ae16d748cc2053",
            "b3c6ddb6019ade0bf63fe21bcb54a2b4555204c825d6e4d5e46ed82748854b03",
            "a39d90d77f5168d52764ff830a6d48343fa27eb8577bb8cb32f526539c22c7c4",
            "a39d90d77f5168d52764ff830a6d48343fa27eb8577bb8cb32f526539c22c7c4"))
    private val s1043Reviewed get() = mapOf<String, JsonObject>(
        base + "ui/alert/AlertSection.kt" to changedEntry(
            "60ac4d80a64de4eaa035234000a4b451a9a1295c345e5ae42bcb8212b6015c3f",
            "f028a2cd157cbfb838ea4526e3ef24964a9433d64f09558a4f8a5fc41b0825e0"),
        base + "ui/alert/BankHistorySheet.kt" to changedEntry(
            "5391a4a07e138dcd2a44472d3124355e2539bc84f41d77523f6c4bd5b94564c1",
            "5500134b7d7cc4d0c2437f1576f65a7291a52ae2b8f02633c135ce9644960f87"))
    private val s1043Changed get() = s1043Reviewed + s1043Cores.associate { it.path to changedEntry(it.from, it.to) }
    private val expectedS1043 get() = JsonObject(mapOf(
        "id" to JsonPrimitive("S10-43"),
        "source_parent" to JsonPrimitive(PostS6ApprovedDelta.S1043_PARENT),
        "approval_record_sha256" to JsonPrimitive(PostS6ApprovedDelta.S1043_DECISION),
        "changed" to JsonObject(s1043Changed),
        "added" to JsonObject(emptyMap())))

    private val pinS1042 = "1cc949257df2f0ff10fb32579550052a3dbd77bdac95e50d2a0a88bc8d9fe6eb"
    private val rawS1042 by lazy {
        (rawS1043.toString(Charsets.UTF_8).substringBeforeLast(",\n    {\n      \"id\": \"S10-43\"") + "\n  ]\n}\n")
            .toByteArray().also { assertEquals(pinS1042, PostS6ApprovedDelta.sha(it)) }
    }
    private val jsonS1042 by lazy { Json.parseToJsonElement(rawS1042.toString(Charsets.UTF_8)).jsonObject }
    private val ledgerS1042 by lazy {
        val (found, ledger) = PostS6ApprovedDelta.parse(rawS1042, inventory, s64b, pinS1042)
        assertEquals(emptyList<String>(), found)
        checkNotNull(ledger)
    }

    /**
     * `krx/post_s6/s1043_parent_lines.json`: for each path this unit changed, the line ranges that differ from its parent and
     * the lines they held there, last range first (zero-based, half-open ranges of the current UTF-8 source lines). The restored
     * bytes are checked against the unit's `from`, so the resource vouches for nothing by itself.
     */
    private val s1043ParentLines by lazy {
        val stream = checkNotNull(javaClass.getResourceAsStream("/krx/post_s6/s1043_parent_lines.json")) { "premise: the parent lines exist" }
        val json = stream.use { Json.parseToJsonElement(it.readBytes().toString(Charsets.UTF_8)).jsonObject }
        assertEquals(setOf("schema", "parent", "files"), json.keys)
        assertEquals(JsonPrimitive(1), json["schema"])
        assertEquals(PostS6ApprovedDelta.S1043_PARENT, json.str("parent"))
        json.getValue("files").jsonObject.mapValues { (_, edits) ->
            edits.jsonArray.map { edit ->
                val (start, end, lines) = edit.jsonArray
                Triple(start.jsonPrimitive.content.toInt(), end.jsonPrimitive.content.toInt(), lines.jsonArray.map { it.jsonPrimitive.content })
            }
        }
    }

    /** Reconstruct S10-42 at 1cc24002: restore every changed path. */
    private val sourcesS1042 by lazy {
        val files = sourcesS1043.toMutableMap()
        assertEquals("S10-43 premise: parent lines for exactly the changed paths", s1043Changed.keys, s1043ParentLines.keys)
        for ((path, entry) in s1043Changed) {
            val bytes = files.getValue(path)
            assertEquals(path, entry.str("to"), PostS6ApprovedDelta.sha(bytes))
            files[path] = bytes.restoreLines {
                for ((start, end, original) in s1043ParentLines.getValue(path)) replaceLines(start, end, *original.toTypedArray())
            }.also { assertEquals(path, entry.str("from"), PostS6ApprovedDelta.sha(it)) }
        }
        assertEquals(emptyList<String>(), PostS6ApprovedDelta.actualErrors(ledgerS1042, files))
        files
    }

    private fun s1043NamesKrx(bytes: ByteArray) =
        Regex("(?i)krx").containsMatchIn(PostS6ApprovedDelta.codeAndStrings(bytes.toString(Charsets.UTF_8)))

    private fun s1043Forbidden(path: String) =
        path in PostS6ApprovedDelta.FORBIDDEN_PATHS || PostS6ApprovedDelta.FORBIDDEN_PREFIXES.any { path.startsWith(it) }

    private fun s1043Lost(core: S1043Core) =
        listOfNotNull("krx-before-unreviewed ${core.path}".takeIf { !core.fromReviewed })

    @Test fun S1043_F01_exactManifestLedgerAndSources() {
        val raw = rawS1043
        val latest = jsonS1043
        assertEquals(jsonS1042.with("units", JsonArray(jsonS1042.getValue("units").jsonArray + expectedS1043)), latest)
        assertEquals(pinS1043, PostS6ApprovedDelta.sha(raw))

        val before = ledgerS1042
        val ledger = ledgerS1043
        val from = s1043Changed.mapValues { it.value.str("from") }
        val to = s1043Changed.mapValues { it.value.str("to") }
        assertEquals("S10-43 premise: 2 reviewed changes and 4 core changes, one row per path",
            listOf(2, 4, 6), listOf(s1043Reviewed.size, s1043Cores.map { it.path }.toSet().size, s1043Changed.size))
        assertTrue("S10-43 premise: no core is among the reviewed changes", s1043Cores.none { it.path in s1043Reviewed })
        // Every path continues its last link: none is new, none is a first change since the freeze.
        for ((path, hash) in from) {
            assertTrue("S10-43 premise: $path has a ledger history", path in before.original)
            assertEquals("S10-43 premise: $path continues from its last link", hash, before.final[path])
        }
        assertTrue("S10-43 premise: no changed path's last link was a pinned addition", from.keys.none { it in before.lastAddedKrx })
        assertEquals(before.original, ledger.original)
        assertEquals(before.final + to, ledger.final)
        assertEquals(before.lastFrom + from, ledger.lastFrom)
        assertEquals(before.changed, ledger.changed)
        assertEquals(before.added, ledger.added)
        assertEquals("S10-43: no path carries a pinned addition", before.lastAddedKrx, ledger.lastAddedKrx)
        assertTrue("S10-43: no path exception", PostS6ApprovedDelta.ADDED_EXCEPTIONS.none { it.unitId == "S10-43" })
        // Every core continues its last core: the two sections S10-40's, the comparison history sheet S10-39's and the tether
        // history sheet S10-37's.
        val continued = mapOf(
            base + "ui/alert/ComparisonAlertHistorySheet.kt" to "S10-39",
            base + "ui/alert/ComparisonAlertSection.kt" to "S10-40",
            base + "ui/alert/SourceAlertSection.kt" to "S10-40",
            base + "ui/alert/SourceHistorySheet.kt" to "S10-37")
        assertEquals("S10-43 premise: the continued cores are the cores", s1043Cores.map { it.path }.toSet(), continued.keys)
        for ((path, unit) in continued) {
            val prior = PostS6ApprovedDelta.CORE_EXCEPTIONS.single { it.unitId == unit && it.path == path }
            val next = s1043Cores.single { it.path == path }
            assertEquals(path, listOf(prior.to, prior.krxLinesSha256), listOf(next.from, next.krxBefore))
        }

        for ((path, entry) in s1043Reviewed) {
            assertFalse("S10-43 premise: outside the forbidden scope: $path", s1043Forbidden(path))
            assertTrue("$path: the bytes before S10-43 are reviewed KRX-free", entry.str("from") in PostS6ApprovedDelta.NO_KRX_REVIEWED)
            assertTrue("S10-43: no core exception names $path", PostS6ApprovedDelta.CORE_EXCEPTIONS.none { it.path == path })
        }
        assertTrue("S10-43 cores are outside the forbidden scope", s1043Cores.none { s1043Forbidden(it.path) })
        for (core in s1043Cores) {
            assertEquals("S10-43 premise: ${core.path} is forbidden", core.forbidden, s1043Forbidden(core.path))
            assertEquals("S10-43 premise: ${core.path}'s parent on the KRX-free list", core.fromReviewed,
                core.from in PostS6ApprovedDelta.NO_KRX_REVIEWED)
        }
        val cores = PostS6ApprovedDelta.CORE_EXCEPTIONS.filter { it.unitId == "S10-43" }
        assertEquals("S10-43: one core exception per core change", s1043Cores.size, cores.size)
        assertEquals(
            s1043Cores.associate { it.path to listOf(PostS6ApprovedDelta.S1043_PARENT, PostS6ApprovedDelta.S1043_DECISION, it.from, it.to, it.krx) },
            cores.associate { it.path to listOf(it.sourceParent, it.approvalRecordSha256, it.from, it.to, it.krxLinesSha256) })

        val actual = sourcesS1043
        assertEquals(emptyList<String>(), PostS6ApprovedDelta.actualErrors(ledger, actual))
        val parents = sourcesS1042
        assertEquals(actual.keys, parents.keys)
        assertEquals(s1043Changed.keys, parents.filter { (path, bytes) -> !bytes.contentEquals(actual.getValue(path)) }.keys)
        for (path in s1043Reviewed.keys) {
            assertFalse("S10-43: $path named no KRX outside comments", s1043NamesKrx(parents.getValue(path)))
            assertFalse("S10-43: $path names no KRX outside comments", s1043NamesKrx(actual.getValue(path)))
        }
        fun text(files: Map<String, ByteArray>, path: String) = files.getValue(path).toString(Charsets.UTF_8)
        for (core in s1043Cores) {
            assertEquals(core.path, core.to, PostS6ApprovedDelta.sha(actual.getValue(core.path)))
            assertEquals(core.path, core.from, PostS6ApprovedDelta.sha(parents.getValue(core.path)))
            assertEquals(core.path, core.krx, PostS6ApprovedDelta.krxLinesSha256(text(actual, core.path)))
            assertEquals(core.path, core.krxBefore, PostS6ApprovedDelta.krxLinesSha256(text(parents, core.path)))
            assertTrue("S10-43: ${core.path} names KRX outside comments", s1043NamesKrx(actual.getValue(core.path)))
            assertTrue("S10-43: ${core.path}'s parent named KRX outside comments", s1043NamesKrx(parents.getValue(core.path)))
        }
        assertEquals("S10-43: no core's KRX lines change", 0, s1043Cores.count { it.krx != it.krxBefore })
        assertEquals("S10-43: a history path at its final bytes goes back to its history hash; an added path at its final bytes is dropped",
            ledger.original.filterKeys { it in s1043Changed }.mapNotNull { (path, hash) -> hash?.let { path to it } }.toMap(),
            PostS6ApprovedDelta.project(to, ledger))
        // Last, so a zero-decision rehearsal runs every assertion above and fails only here.
        assertFalse("S10-43: the decision is not the rehearsal placeholder", PostS6ApprovedDelta.S1043_DECISION == "0".repeat(64))
    }

    @Test fun S1043_F02_pinFailsFirstForEveryChangedTail() {
        val text = rawS1043.toString(Charsets.UTF_8)
        val pin = pinS1043
        assertEquals(emptyList<String>(), errorsRaw(text, pin))
        val start = text.lastIndexOf("\"id\": \"S10-43\"")
        assertTrue(start >= 0)
        val prefix = text.take(start)
        val tail = text.drop(start)
        val fields = listOf("S10-43", PostS6ApprovedDelta.S1043_PARENT, PostS6ApprovedDelta.S1043_DECISION) +
            s1043Changed.keys + s1043Changed.values.flatMap { listOf(it.str("from"), it.str("to")) }
        for (field in fields) {
            assertTrue(field, field in tail)
            assertEquals(field, "approval-pin", errorsRaw(prefix + tail.replace(field, someHash), pin).firstOrNull())
        }
        assertEquals(listOf("approval-pin"), errorsRaw(text + " ", pin))
    }

    @Test fun S1043_F03_withoutTheFilePinEachFieldStillBindsItsRule() {
        val text = rawS1043.toString(Charsets.UTF_8)
        assertEquals(emptyList<String>(), errorsRaw(text))
        val start = text.lastIndexOf("\"id\": \"S10-43\"")
        assertTrue(start >= 0)
        val prefix = text.take(start)
        val tail = text.drop(start)
        fun edited(label: String, old: String, new: String): List<String> {
            assertEquals("S10-43 premise: $label occurs once in the unit", 2, tail.split(old).size)
            return errorsRaw(prefix + tail.replace(old, new))
        }
        for ((path, entry) in s1043Reviewed) {
            val errors = edited("$path from", entry.str("from"), someHash)
            assertTrue("S10-43: $path must continue from its last link, got $errors", "from $path" in errors)
            assertTrue("S10-43: $path may not start from unreviewed bytes, got $errors", "krx-before-unreviewed $path" in errors)
        }
        for ((label, edit) in listOf(
            "unit" to ("\"id\": \"S10-43\"" to "\"id\": \"S10-43-probe\""),
            "parent" to (PostS6ApprovedDelta.S1043_PARENT to "0".repeat(39) + "1"),
            "approval" to (PostS6ApprovedDelta.S1043_DECISION to someHash)
        )) {
            assertEquals("S10-43: a different $label exposes each unreviewed core predecessor during parse",
                s1043Cores.flatMap { s1043Lost(it) }.toSet(), edited(label, edit.first, edit.second).toSet())
        }
        val actual = sourcesS1043
        fun moved(path: String) = path.removeSuffix(".kt") + "Probe.kt"
        for (core in s1043Cores) {
            val fromErrors = edited("${core.path} from", core.from, someHash)
            assertTrue("S10-43: ${core.path} must continue from its last link, got $fromErrors", "from ${core.path}" in fromErrors)
            assertTrue("S10-43: ${core.path} without its exact from is unreviewed, got $fromErrors",
                "krx-before-unreviewed ${core.path}" in fromErrors)
            val toErrors = edited("${core.path} to", core.to, someHash)
            assertEquals("S10-43: a different to loses ${core.path}'s exception and nothing else", s1043Lost(core).toSet(), toErrors.toSet())
            if (toErrors.isEmpty()) {
                // A parent on the KRX-free list: the manifest parses, and the actual sources still see the KRX lines.
                val (_, other) = PostS6ApprovedDelta.parse((prefix + tail.replace(core.to, someHash)).toByteArray(), inventory, s64b, null)
                assertEquals("S10-43: ${core.path} at another final is KRX-checked as any path",
                    listOf("actual-hash ${core.path}", "krx-reference ${core.path}"),
                    PostS6ApprovedDelta.actualErrors(checkNotNull(other), actual))
            }
            val pathErrors = edited("${core.path} path", "\"${core.path}\"", "\"${moved(core.path)}\"")
            assertTrue("S10-43: the exception does not follow ${core.path} to another path, got $pathErrors",
                "changed-missing ${moved(core.path)}" in pathErrors)
            if (!core.fromReviewed) assertTrue("S10-43: the moved ${core.path} starts from unreviewed bytes, got $pathErrors",
                "krx-before-unreviewed ${moved(core.path)}" in pathErrors)
        }
    }

    @Test fun S1043_F04_contaminatedSourcesAreRejectedAndStayVisible() {
        val actual = sourcesS1043
        val ledger = ledgerS1043
        assertEquals(emptyList<String>(), PostS6ApprovedDelta.actualErrors(ledger, actual))
        val cores = s1043Cores.map { it.path }.toSet()
        for (path in s1043Changed.keys) {
            val bytes = actual.getValue(path) + "\nprivate const val S1043_PROBE = \"krx\"\n".toByteArray()
            val rule = if (path in cores) "core-krx-lines $path" else "krx-reference $path"
            assertEquals(path, listOf("actual-hash $path", rule), PostS6ApprovedDelta.actualErrors(ledger, actual + (path to bytes)))
            val comment = actual.getValue(path) + "\n// krx\n".toByteArray()
            assertEquals("S10-43: a KRX word in a comment only: $path", listOf("actual-hash $path"),
                PostS6ApprovedDelta.actualErrors(ledger, actual + (path to comment)))
            val hash = PostS6ApprovedDelta.sha(bytes)
            assertEquals(path, mapOf(path to hash), PostS6ApprovedDelta.project(mapOf(path to hash), ledger))
        }
    }

    @Test fun S1043_F05_thePinnedLinesFollowTheExactLastLink() {
        val ledger = ledgerS1043
        val actual = sourcesS1043
        for (core in s1043Cores) {
            assertFalse("S10-43 premise: ${core.path}'s pinned KRX lines are not the empty text", core.krx == PostS6ApprovedDelta.sha(ByteArray(0)))
            // Without this unit's exact last link no rule vouches for the core's KRX lines.
            val otherFrom = PostS6ApprovedDelta.Ledger(ledger.original, ledger.final, ledger.lastFrom + (core.path to someHash), ledger.lastAddedKrx)
            assertEquals("S10-43: the pin binds through the exact last link only: ${core.path}", listOf("krx-reference ${core.path}"),
                PostS6ApprovedDelta.actualErrors(otherFrom, actual))
            val otherTo = PostS6ApprovedDelta.Ledger(ledger.original, ledger.final + (core.path to someHash), ledger.lastFrom, ledger.lastAddedKrx)
            val errors = PostS6ApprovedDelta.actualErrors(otherTo, actual)
            assertTrue("S10-43: another final for ${core.path} is not excepted, got $errors", "krx-reference ${core.path}" in errors)
        }
    }

    // S10-44 is the paid alert row height unit (S6 scope decision R4c/S10/s10_9/release_review/decision_s1044_s6_scope.r2.md).
    // Both paths are outside the forbidden S6 scope. Two cores continue their S10-43 core links with unchanged KRX lines;
    // no ordinary change and no addition.
    private class S1044Core(val path: String, val forbidden: Boolean, val fromReviewed: Boolean, val from: String, val to: String,
        val krxBefore: String, val krx: String)
    private val s1044Cores = listOf(
        S1044Core(base + "ui/alert/ComparisonAlertSection.kt", forbidden = false, fromReviewed = false,
            "ecb480d408ef383090f5186d6fb6f05073430e0672814744d233e323eee28270",
            "6487fc44831c060217d4e7168c3440a7cac2a953a563aae9616025d97edc34c4",
            "77754fbca1c3672db5fb4fee96ad54b3db90e153d2191447aff94bc574e890da",
            "77754fbca1c3672db5fb4fee96ad54b3db90e153d2191447aff94bc574e890da"),
        S1044Core(base + "ui/alert/SourceAlertSection.kt", forbidden = false, fromReviewed = false,
            "b94b63b438c8c57f94bbbb6798f3c79d5656a8544d82e14bd5958024119a1354",
            "29fa5a9b3b9329bd31e9094f2d13a4934a90ab313ebda9a6a1e373083a0e5b8c",
            "383cf880bebbd0364d1d559ec1f001ab5d2143b76b32e49bb58de8359bd3ffe9",
            "383cf880bebbd0364d1d559ec1f001ab5d2143b76b32e49bb58de8359bd3ffe9"))
    private val s1044Reviewed get() = mapOf<String, JsonObject>(
)
    private val s1044Changed get() = s1044Reviewed + s1044Cores.associate { it.path to changedEntry(it.from, it.to) }
    private val expectedS1044 get() = JsonObject(mapOf(
        "id" to JsonPrimitive("S10-44"),
        "source_parent" to JsonPrimitive(PostS6ApprovedDelta.S1044_PARENT),
        "approval_record_sha256" to JsonPrimitive(PostS6ApprovedDelta.S1044_DECISION),
        "changed" to JsonObject(s1044Changed),
        "added" to JsonObject(emptyMap())))

    private val pinS1043 = "f972538abb1d2ad9f66bb04d4853b993d9ec39febd78f03ce737e2f127497975"
    private val rawS1043 by lazy {
        (PostS6ApprovedDelta.raw().toString(Charsets.UTF_8).substringBeforeLast(",\n    {\n      \"id\": \"S10-44\"") + "\n  ]\n}\n")
            .toByteArray().also { assertEquals(pinS1043, PostS6ApprovedDelta.sha(it)) }
    }
    private val jsonS1043 by lazy { Json.parseToJsonElement(rawS1043.toString(Charsets.UTF_8)).jsonObject }
    private val ledgerS1043 by lazy {
        val (found, ledger) = PostS6ApprovedDelta.parse(rawS1043, inventory, s64b, pinS1043)
        assertEquals(emptyList<String>(), found)
        checkNotNull(ledger)
    }

    /**
     * `krx/post_s6/s1044_parent_lines.json`: for each path this unit changed, the line ranges that differ from its parent and
     * the lines they held there, last range first (zero-based, half-open ranges of the current UTF-8 source lines). The restored
     * bytes are checked against the unit's `from`, so the resource vouches for nothing by itself.
     */
    private val s1044ParentLines by lazy {
        val stream = checkNotNull(javaClass.getResourceAsStream("/krx/post_s6/s1044_parent_lines.json")) { "premise: the parent lines exist" }
        val json = stream.use { Json.parseToJsonElement(it.readBytes().toString(Charsets.UTF_8)).jsonObject }
        assertEquals(setOf("schema", "parent", "files"), json.keys)
        assertEquals(JsonPrimitive(1), json["schema"])
        assertEquals(PostS6ApprovedDelta.S1044_PARENT, json.str("parent"))
        json.getValue("files").jsonObject.mapValues { (_, edits) ->
            edits.jsonArray.map { edit ->
                val (start, end, lines) = edit.jsonArray
                Triple(start.jsonPrimitive.content.toInt(), end.jsonPrimitive.content.toInt(), lines.jsonArray.map { it.jsonPrimitive.content })
            }
        }
    }

    /** Reconstruct S10-43 at b7daee6e: restore every changed path. */
    private val sourcesS1043 by lazy {
        val files = PostS6ApprovedDelta.actualSources().toMutableMap()
        assertEquals("S10-44 premise: parent lines for exactly the changed paths", s1044Changed.keys, s1044ParentLines.keys)
        for ((path, entry) in s1044Changed) {
            val bytes = files.getValue(path)
            assertEquals(path, entry.str("to"), PostS6ApprovedDelta.sha(bytes))
            files[path] = bytes.restoreLines {
                for ((start, end, original) in s1044ParentLines.getValue(path)) replaceLines(start, end, *original.toTypedArray())
            }.also { assertEquals(path, entry.str("from"), PostS6ApprovedDelta.sha(it)) }
        }
        assertEquals(emptyList<String>(), PostS6ApprovedDelta.actualErrors(ledgerS1043, files))
        files
    }

    private fun s1044NamesKrx(bytes: ByteArray) =
        Regex("(?i)krx").containsMatchIn(PostS6ApprovedDelta.codeAndStrings(bytes.toString(Charsets.UTF_8)))

    private fun s1044Forbidden(path: String) =
        path in PostS6ApprovedDelta.FORBIDDEN_PATHS || PostS6ApprovedDelta.FORBIDDEN_PREFIXES.any { path.startsWith(it) }

    private fun s1044Lost(core: S1044Core) =
        listOfNotNull("krx-before-unreviewed ${core.path}".takeIf { !core.fromReviewed })

    @Test fun S1044_F01_exactManifestLedgerAndSources() {
        val raw = PostS6ApprovedDelta.raw()
        val latest = Json.parseToJsonElement(raw.toString(Charsets.UTF_8)).jsonObject
        assertEquals(jsonS1043.with("units", JsonArray(jsonS1043.getValue("units").jsonArray + expectedS1044)), latest)
        assertEquals(PostS6ApprovedDelta.APPROVED_SHA256, PostS6ApprovedDelta.sha(raw))

        val before = ledgerS1043
        val ledger = PostS6ApprovedDelta.ledger()
        val from = s1044Changed.mapValues { it.value.str("from") }
        val to = s1044Changed.mapValues { it.value.str("to") }
        assertEquals("S10-44 premise: 0 reviewed changes and 2 core changes, one row per path",
            listOf(0, 2, 2), listOf(s1044Reviewed.size, s1044Cores.map { it.path }.toSet().size, s1044Changed.size))
        assertTrue("S10-44 premise: no core is among the reviewed changes", s1044Cores.none { it.path in s1044Reviewed })
        // Every path continues its last link: none is new, none is a first change since the freeze.
        for ((path, hash) in from) {
            assertTrue("S10-44 premise: $path has a ledger history", path in before.original)
            assertEquals("S10-44 premise: $path continues from its last link", hash, before.final[path])
        }
        assertTrue("S10-44 premise: no changed path's last link was a pinned addition", from.keys.none { it in before.lastAddedKrx })
        assertEquals(before.original, ledger.original)
        assertEquals(before.final + to, ledger.final)
        assertEquals(before.lastFrom + from, ledger.lastFrom)
        assertEquals(before.changed, ledger.changed)
        assertEquals(before.added, ledger.added)
        assertEquals("S10-44: no path carries a pinned addition", before.lastAddedKrx, ledger.lastAddedKrx)
        assertTrue("S10-44: no path exception", PostS6ApprovedDelta.ADDED_EXCEPTIONS.none { it.unitId == "S10-44" })
        // Every core continues its last core: both sections S10-43's.
        val continued = mapOf(
            base + "ui/alert/ComparisonAlertSection.kt" to "S10-43",
            base + "ui/alert/SourceAlertSection.kt" to "S10-43")
        assertEquals("S10-44 premise: the continued cores are the cores", s1044Cores.map { it.path }.toSet(), continued.keys)
        for ((path, unit) in continued) {
            val prior = PostS6ApprovedDelta.CORE_EXCEPTIONS.single { it.unitId == unit && it.path == path }
            val next = s1044Cores.single { it.path == path }
            assertEquals(path, listOf(prior.to, prior.krxLinesSha256), listOf(next.from, next.krxBefore))
        }

        for ((path, entry) in s1044Reviewed) {
            assertFalse("S10-44 premise: outside the forbidden scope: $path", s1044Forbidden(path))
            assertTrue("$path: the bytes before S10-44 are reviewed KRX-free", entry.str("from") in PostS6ApprovedDelta.NO_KRX_REVIEWED)
            assertTrue("S10-44: no core exception names $path", PostS6ApprovedDelta.CORE_EXCEPTIONS.none { it.path == path })
        }
        assertTrue("S10-44 cores are outside the forbidden scope", s1044Cores.none { s1044Forbidden(it.path) })
        for (core in s1044Cores) {
            assertEquals("S10-44 premise: ${core.path} is forbidden", core.forbidden, s1044Forbidden(core.path))
            assertEquals("S10-44 premise: ${core.path}'s parent on the KRX-free list", core.fromReviewed,
                core.from in PostS6ApprovedDelta.NO_KRX_REVIEWED)
        }
        val cores = PostS6ApprovedDelta.CORE_EXCEPTIONS.filter { it.unitId == "S10-44" }
        assertEquals("S10-44: one core exception per core change", s1044Cores.size, cores.size)
        assertEquals(
            s1044Cores.associate { it.path to listOf(PostS6ApprovedDelta.S1044_PARENT, PostS6ApprovedDelta.S1044_DECISION, it.from, it.to, it.krx) },
            cores.associate { it.path to listOf(it.sourceParent, it.approvalRecordSha256, it.from, it.to, it.krxLinesSha256) })

        val actual = PostS6ApprovedDelta.actualSources()
        assertEquals(emptyList<String>(), PostS6ApprovedDelta.actualErrors(ledger, actual))
        val parents = sourcesS1043
        assertEquals(actual.keys, parents.keys)
        assertEquals(s1044Changed.keys, parents.filter { (path, bytes) -> !bytes.contentEquals(actual.getValue(path)) }.keys)
        for (path in s1044Reviewed.keys) {
            assertFalse("S10-44: $path named no KRX outside comments", s1044NamesKrx(parents.getValue(path)))
            assertFalse("S10-44: $path names no KRX outside comments", s1044NamesKrx(actual.getValue(path)))
        }
        fun text(files: Map<String, ByteArray>, path: String) = files.getValue(path).toString(Charsets.UTF_8)
        for (core in s1044Cores) {
            assertEquals(core.path, core.to, PostS6ApprovedDelta.sha(actual.getValue(core.path)))
            assertEquals(core.path, core.from, PostS6ApprovedDelta.sha(parents.getValue(core.path)))
            assertEquals(core.path, core.krx, PostS6ApprovedDelta.krxLinesSha256(text(actual, core.path)))
            assertEquals(core.path, core.krxBefore, PostS6ApprovedDelta.krxLinesSha256(text(parents, core.path)))
            assertTrue("S10-44: ${core.path} names KRX outside comments", s1044NamesKrx(actual.getValue(core.path)))
            assertTrue("S10-44: ${core.path}'s parent named KRX outside comments", s1044NamesKrx(parents.getValue(core.path)))
        }
        assertEquals("S10-44: no core's KRX lines change", 0, s1044Cores.count { it.krx != it.krxBefore })
        assertEquals("S10-44: a history path at its final bytes goes back to its history hash; an added path at its final bytes is dropped",
            ledger.original.filterKeys { it in s1044Changed }.mapNotNull { (path, hash) -> hash?.let { path to it } }.toMap(),
            PostS6ApprovedDelta.project(to, ledger))
        // Last, so a zero-decision rehearsal runs every assertion above and fails only here.
        assertFalse("S10-44: the decision is not the rehearsal placeholder", PostS6ApprovedDelta.S1044_DECISION == "0".repeat(64))
    }

    @Test fun S1044_F02_pinFailsFirstForEveryChangedTail() {
        val text = PostS6ApprovedDelta.raw().toString(Charsets.UTF_8)
        val pin = PostS6ApprovedDelta.APPROVED_SHA256
        assertEquals(emptyList<String>(), errorsRaw(text, pin))
        val start = text.lastIndexOf("\"id\": \"S10-44\"")
        assertTrue(start >= 0)
        val prefix = text.take(start)
        val tail = text.drop(start)
        val fields = listOf("S10-44", PostS6ApprovedDelta.S1044_PARENT, PostS6ApprovedDelta.S1044_DECISION) +
            s1044Changed.keys + s1044Changed.values.flatMap { listOf(it.str("from"), it.str("to")) }
        for (field in fields) {
            assertTrue(field, field in tail)
            assertEquals(field, "approval-pin", errorsRaw(prefix + tail.replace(field, someHash), pin).firstOrNull())
        }
        assertEquals(listOf("approval-pin"), errorsRaw(text + " ", pin))
    }

    @Test fun S1044_F03_withoutTheFilePinEachFieldStillBindsItsRule() {
        val text = PostS6ApprovedDelta.raw().toString(Charsets.UTF_8)
        assertEquals(emptyList<String>(), errorsRaw(text))
        val start = text.lastIndexOf("\"id\": \"S10-44\"")
        assertTrue(start >= 0)
        val prefix = text.take(start)
        val tail = text.drop(start)
        fun edited(label: String, old: String, new: String): List<String> {
            assertEquals("S10-44 premise: $label occurs once in the unit", 2, tail.split(old).size)
            return errorsRaw(prefix + tail.replace(old, new))
        }
        for ((path, entry) in s1044Reviewed) {
            val errors = edited("$path from", entry.str("from"), someHash)
            assertTrue("S10-44: $path must continue from its last link, got $errors", "from $path" in errors)
            assertTrue("S10-44: $path may not start from unreviewed bytes, got $errors", "krx-before-unreviewed $path" in errors)
        }
        for ((label, edit) in listOf(
            "unit" to ("\"id\": \"S10-44\"" to "\"id\": \"S10-44-probe\""),
            "parent" to (PostS6ApprovedDelta.S1044_PARENT to "0".repeat(39) + "1"),
            "approval" to (PostS6ApprovedDelta.S1044_DECISION to someHash)
        )) {
            assertEquals("S10-44: a different $label exposes each unreviewed core predecessor during parse",
                s1044Cores.flatMap { s1044Lost(it) }.toSet(), edited(label, edit.first, edit.second).toSet())
        }
        val actual = PostS6ApprovedDelta.actualSources()
        fun moved(path: String) = path.removeSuffix(".kt") + "Probe.kt"
        for (core in s1044Cores) {
            val fromErrors = edited("${core.path} from", core.from, someHash)
            assertTrue("S10-44: ${core.path} must continue from its last link, got $fromErrors", "from ${core.path}" in fromErrors)
            assertTrue("S10-44: ${core.path} without its exact from is unreviewed, got $fromErrors",
                "krx-before-unreviewed ${core.path}" in fromErrors)
            val toErrors = edited("${core.path} to", core.to, someHash)
            assertEquals("S10-44: a different to loses ${core.path}'s exception and nothing else", s1044Lost(core).toSet(), toErrors.toSet())
            if (toErrors.isEmpty()) {
                // A parent on the KRX-free list: the manifest parses, and the actual sources still see the KRX lines.
                val (_, other) = PostS6ApprovedDelta.parse((prefix + tail.replace(core.to, someHash)).toByteArray(), inventory, s64b, null)
                assertEquals("S10-44: ${core.path} at another final is KRX-checked as any path",
                    listOf("actual-hash ${core.path}", "krx-reference ${core.path}"),
                    PostS6ApprovedDelta.actualErrors(checkNotNull(other), actual))
            }
            val pathErrors = edited("${core.path} path", "\"${core.path}\"", "\"${moved(core.path)}\"")
            assertTrue("S10-44: the exception does not follow ${core.path} to another path, got $pathErrors",
                "changed-missing ${moved(core.path)}" in pathErrors)
            if (!core.fromReviewed) assertTrue("S10-44: the moved ${core.path} starts from unreviewed bytes, got $pathErrors",
                "krx-before-unreviewed ${moved(core.path)}" in pathErrors)
        }
    }

    @Test fun S1044_F04_contaminatedSourcesAreRejectedAndStayVisible() {
        val actual = PostS6ApprovedDelta.actualSources()
        val ledger = PostS6ApprovedDelta.ledger()
        assertEquals(emptyList<String>(), PostS6ApprovedDelta.actualErrors(ledger, actual))
        val cores = s1044Cores.map { it.path }.toSet()
        for (path in s1044Changed.keys) {
            val bytes = actual.getValue(path) + "\nprivate const val S1044_PROBE = \"krx\"\n".toByteArray()
            val rule = if (path in cores) "core-krx-lines $path" else "krx-reference $path"
            assertEquals(path, listOf("actual-hash $path", rule), PostS6ApprovedDelta.actualErrors(ledger, actual + (path to bytes)))
            val comment = actual.getValue(path) + "\n// krx\n".toByteArray()
            assertEquals("S10-44: a KRX word in a comment only: $path", listOf("actual-hash $path"),
                PostS6ApprovedDelta.actualErrors(ledger, actual + (path to comment)))
            val hash = PostS6ApprovedDelta.sha(bytes)
            assertEquals(path, mapOf(path to hash), PostS6ApprovedDelta.project(mapOf(path to hash), ledger))
        }
    }

    @Test fun S1044_F05_thePinnedLinesFollowTheExactLastLink() {
        val ledger = PostS6ApprovedDelta.ledger()
        val actual = PostS6ApprovedDelta.actualSources()
        for (core in s1044Cores) {
            assertFalse("S10-44 premise: ${core.path}'s pinned KRX lines are not the empty text", core.krx == PostS6ApprovedDelta.sha(ByteArray(0)))
            // Without this unit's exact last link no rule vouches for the core's KRX lines.
            val otherFrom = PostS6ApprovedDelta.Ledger(ledger.original, ledger.final, ledger.lastFrom + (core.path to someHash), ledger.lastAddedKrx)
            assertEquals("S10-44: the pin binds through the exact last link only: ${core.path}", listOf("krx-reference ${core.path}"),
                PostS6ApprovedDelta.actualErrors(otherFrom, actual))
            val otherTo = PostS6ApprovedDelta.Ledger(ledger.original, ledger.final + (core.path to someHash), ledger.lastFrom, ledger.lastAddedKrx)
            val errors = PostS6ApprovedDelta.actualErrors(otherTo, actual)
            assertTrue("S10-44: another final for ${core.path} is not excepted, got $errors", "krx-reference ${core.path}" in errors)
        }
    }
}
