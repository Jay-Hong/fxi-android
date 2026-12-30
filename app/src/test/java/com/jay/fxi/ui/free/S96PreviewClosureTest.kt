package com.jay.fxi.ui.free

import com.jay.fxi.BuildConfig
import java.io.File
import java.security.MessageDigest
import org.junit.Test

class S96PreviewClosureTest {

    private fun location(c: Class<*>): File = File(c.protectionDomain.codeSource.location.toURI())
    private val main = location(FreeComparisonAlertPreviewSession::class.java)
    private val testKotlin = location(S7E5DClassClosure::class.java)
    private val testJava = location(S7E5DClosureRecordFixture::class.java)
    private val closure = S7E5DClassClosure(listOf(main, testKotlin, testJava))

    private fun rootsOf(sources: List<String>): List<String> = sources.flatMap { path ->
        closure.classesOf("com/jay/fxi/" + path.substringBeforeLast('/'), path.substringAfterLast('/'))
    }

    private fun check(message: String, ok: Boolean) {
        if (!ok) throw AssertionError(message)
    }

    @Test
    fun C01() {
        val perSource = PREVIEW_SOURCES.associateWith { path ->
            closure.classesOf("com/jay/fxi/" + path.substringBeforeLast('/'), path.substringAfterLast('/'))
        }
        val missing = closure.classesOf("com/jay/fxi/ui/free", "S87NoSuchSource.kt")
        val roots = rootsOf(PREVIEW_SOURCES)
        val reached = closure.close(roots).appClasses
        val sheet = perSource.getValue("ui/free/FreeComparisonAlertPreviewSheet.kt")
        val host = perSource.getValue("ui/free/FreeComparisonAlertPreviewSession.kt")
        check("모든 소스의 합성 루트", perSource.values.all { it.isNotEmpty() } && missing.isEmpty() &&
            sheet.any { it.substringAfterLast('/').startsWith("FreeComparisonAlertPreviewSheetKt\$") && it in roots && it in reached } &&
            host.any { "requestHide\$" in it && it in roots && it in reached })
    }

    @Test
    fun C02() {
        val fixtures = closure.classesOf("com/jay/fxi/ui/free", "S87PreviewClosureTest.kt")
        for (name in listOf("S87FixtureEditor", "S87FixtureMemory", "S87FixtureSaveable", "S87FixtureNotify", "S87FixtureReflect", "S87FixtureHistory", "S87FixtureRegistry",
            "S87FixtureLauncher", "S87FixtureIo", "S87FixtureStoreWrite", "S87FixtureOwner", "S87FixtureRegister", "S87FixtureToken", "S87FixtureHilt")) {
            val root = fixtures.filter { it.endsWith("/$name") }
            if (root.size != 1) throw AssertionError("premise: fixture $name 의 class $root")
            val hits = forbidden(closure.close(root))
            val needle = when (name) {
                "S87FixtureEditor" -> "/SourceAlertEditor"
                "S87FixtureMemory" -> "/LastSelectedSourceStore"
                "S87FixtureSaveable" -> "androidx/compose/runtime/saveable/"
                "S87FixtureNotify" -> "android/app/NotificationManager.notify"
                "S87FixtureHistory" -> "BankHistory"
                "S87FixtureRegistry" -> "androidx/savedstate/"
                "S87FixtureLauncher" -> "androidx/activity/result/ActivityResultLauncher.launch"
                "S87FixtureIo" -> "java/nio/file/Files.readAllBytes"
                "S87FixtureStoreWrite" -> "/LastSelectedSourceStore"
                "S87FixtureOwner" -> "/SourceAlertSettingsOwner"
                "S87FixtureRegister" -> "/PushNotificationManager"
                "S87FixtureToken" -> "com/google/firebase/messaging/FirebaseMessaging.getToken"
                "S87FixtureHilt" -> "dagger/hilt/"
                else -> "java/lang/Class.forName"
            }
            if (hits.none { needle in it }) throw AssertionError("premise: $name $needle")
        }
        val preview = closure.close(rootsOf(PREVIEW_SOURCES))
        val extraFixtures = mapOf("S96TopicProbe" to "/TopicRates", "S96OwnerProbe" to "/ComparisonAlertSettingsOwner")
        for ((name, needle) in extraFixtures) {
            val probe = closure.close(listOf("com/jay/fxi/ui/free/$name"))
            check("premise: $name", forbidden(probe).any { needle in it })
        }
        val more = forbidden(closure.close(listOf("com/jay/fxi/ui/free/S96IndirectProbe")))
        for (needle in listOf("/WebSocketClientKt", "okhttp3/", "GraphV2SeedMode", "FreeSnapshotScheduler",
            "FreeSnapshotActivityCoordinator", "ComparisonAlertSectionSource", "ComparisonAlertHandle",
            "androidx/datastore/core/DataStore.getData",
            "ComparisonAlertHistorySession", "AlertFamilyRefresherRegistry", "NotificationPermissionOs", "/NotificationCapability")) {
            check("premise: 금지 대상 $needle", more.any { needle in it })
        }
        for (owner in listOf("ui/alert/ComparisonAlertSectionHolder", "ui/alert/ComparisonOpening",
            "data/repository/AlertRepository", "data/alerts/AlertSettingsAccess", "data/remote/TopicRuntime")) {
            check("premise: 금지 class $owner", "com/jay/fxi/$owner" in more)
        }
        val hits = forbidden(preview)
        if (hits.isNotEmpty()) throw AssertionError("무료 클로저의 금지 능력\n$hits")
        check("검토된 callback sites", digestCallbacks(preview) == reviewed()["closure_callbacks.txt"])
    }

    @Test
    fun C03_reportMatchesReviewedDigest() {
        val result = closure.close(rootsOf(PREVIEW_SOURCES))
        val sources = result.appClasses.mapNotNull { result.sourceOf[it] }.toSortedSet()
            .associateWith { path -> sourceFile(path)?.let { sha256(it.readBytes()) } ?: "no-source" }
        val report = mapOf(
            "roots.txt" to lines(rootsOf(PREVIEW_SOURCES)),
            "closure_app_classes.txt" to lines(result.appClasses),
            "closure_uses.txt" to lines(result.uses.map { it.toString() }),
            "closure_callbacks.txt" to callbacks(result),
            "closure_sources.txt" to lines(sources.map { (path, sha) -> "$sha  $path" }),
            "closure_versions.txt" to "${sha256(File(VERSION_CATALOG).readBytes())}  gradle/libs.versions.toml\n",
            "unresolved_and_writes.txt" to lines(result.unresolved + result.staticWrites)
        )
        val out = File("build/s96_closure_report/${BuildConfig.BUILD_TYPE}")
        out.mkdirs()
        report.forEach { (name, value) -> File(out,name).writeText(value, Charsets.UTF_8) }
        check("미해결 또는 static write: ${result.unresolved} ${result.staticWrites}", result.unresolved.isEmpty() && result.staticWrites.isEmpty())
        check("누락 source: $sources", result.sourceOf.keys == result.appClasses && "no-source" !in sources.values &&
            "com/jay/fxi/data/alerts/ComparisonAlertSettingsOwner.kt" in sources)
        val observed = report.mapValues { (file, _) -> sha256(File(out,file).readBytes()) }
        if (observed != reviewed()) throw AssertionError("검토된 클로저 보고서 digest\n${BuildConfig.BUILD_TYPE}: $observed")
    }

    private fun lines(values: Collection<String>) = values.sorted().joinToString("\n", postfix = "\n")
    private fun callbacks(result: S7E5DClassClosure.Result) =
        lines(result.callbackSites.map { "${it.owner}.${it.method} ${it.target}" })
    private fun digestCallbacks(result: S7E5DClassClosure.Result) = sha256(callbacks(result).toByteArray())
    private fun reviewed() = REVIEWED.getValue(BuildConfig.BUILD_TYPE)

    private fun forbidden(result: S7E5DClassClosure.Result) =
        result.appClasses.filter { it != "com/jay/fxi/domain/model/TopicQuoteKey" &&
            (FORBIDDEN_APP.containsMatchIn(it) || ("ComparisonAlertHistory" in it && "/data/remote/dto/" !in it)) } +
            result.uses.map { it.toString() }.filter { FORBIDDEN_USE.containsMatchIn(it) }

    private fun sourceFile(path: String): File? = listOf("src/main/java/$path", "src/main/kotlin/$path").map(::File).firstOrNull { it.isFile }

    private fun sha256(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private companion object {
        val PREVIEW_SOURCES = listOf(
            "ui/free/FreeComparisonAlertPreviewQuotes.kt",
            "ui/free/FreeComparisonAlertPreviewSession.kt",
            "ui/free/FreeComparisonAlertPreviewSection.kt",
            "ui/free/FreeComparisonAlertPreviewSheet.kt",
            "ui/alert/ComparisonAlertDraftRules.kt",
            "ui/alert/ComparisonAlertEditorSheet.kt",
            "ui/alert/ComparisonSourceGrid.kt",
            "ui/components/SubscribeCTA.kt"
        )
        const val VERSION_CATALOG = "../gradle/libs.versions.toml"

        // Per-file digests of the reports reviewed on 2026-11-27 (R4c/S9/s9_6_impl/closure_r2/review.wf1.md), on 2026-12-11 for
        // S10-22 (R4c/polish_r1/seal_r1/s96_review.r2.md), on 2026-12-12 for S10-25 (R4c/polish_r2/seal_r2a/s96_review.r1.md, sources
        // re-pinned by R4c/polish_r2/seal_r2a2/s96_review.r2.md, R4c/polish_r2/seal_r2a3/s96_review.r3.md and
        // R4c/polish_r2/seal_r2a4/s96_review.r4.md) and for S10-26 (R4c/polish_r2/seal_r2b/s96_review.r1.md, sources re-pinned by
        // R4c/polish_r2/seal_r2b3/s96_review.r2.md), and on 2026-12-13 for S10-27 (R4c/polish_r3/seal_r3/s96_review.r1.md),
        // for S10-28 (R4c/digitalx/seal_dx2/s96_review.r1.md) and for S10-29 (R4c/polish_r4/seal_r4b/s96_review.r1.md), and on
        // 2026-12-14 for S10-31 (R4c/polish_r6/seal_r6a/s96_review.r1.md) and for S10-32 (R4c/polish_r7/seal_r7b/s96_review.r2.md),
        // and on 2026-12-15 for S10-34 (R4c/polish_r7/s1034/seal_r8a/s96_review.r1.md) and for S10-37
        // (R4c/polish_r7/k3/seal_r1/s96_review.r1.md), and on 2026-12-16 for S10-38
        // (R4c/polish_r7/k3b/seal_r3/s96_review.r1.md) and for S10-39
        // (R4c/polish_r7/k4/seal_r6/s96_review.r1.md), and on 2026-12-19 for S10-40
        // (R4c/release_f/paid_sections/seal_s1040_r1/s96_review.r1.md), and on 2026-12-30 for S10-47
        // (R4c/release_h/krx_on/b14_s1047_s96_r1/s96_review.r1.md) and for S10-48
        // (R4c/release_h/krx_on/b14_s1048_closure_r1/closure_review.r1.md).
        // The seven BankAlertEditorFieldsKt callback sites, and the eight of the threshold stepper composables (ThresholdStepKt)
        // those fields call, come in at class granularity through the premium sheet's drag handle and are not executed on the
        // free path. The stepper's pure policy and engine (ThresholdStepPolicy, ThresholdStepEngine) are executed on it since
        // S10-25: the comparison −/＋ step with them. A change to those files or to the bank owner file also changes these pins.
        // From S10-32 the comparison body's repeat card comes from AlertSheetSharedPartsKt, the parts every alert sheet shares
        // (no callback site), and its notice still from the tether fields (SourceAlertFieldsKt, from S10-31). That class
        // brings in, at class granularity, the tether grid and threshold code, SourceAlertDraftRules and the value type
        // SourceAlertEditorInput. The free comparison path calls SourceAlertDraftRules.addRepeatDescription and addRepeatBanner
        // (the comparison fields' repeat lines), while the tether grid, tether threshold code and SourceAlertEditorInput are
        // included at class granularity; the file has no callback site.
        val REVIEWED: Map<String, Map<String, String>> = mapOf(
            "debug" to mapOf(
                "roots.txt" to "4b1f40d817d21afba2ca5ae479bd537734b0342cbbf941c68fc52e7d856d9996",
                "closure_app_classes.txt" to "c7172b7dcfaf1a70f2cfd0d7817fcb176f4ff9b945a77da91c398145f6167d82",
                "closure_uses.txt" to "195b4a12edcb9b2f661110363c6fdc527a4b856c76e684685225e127c6f4314e",
                "closure_callbacks.txt" to "7ea28c7a7b6f152f66de7eb2da510144e8f9a1603810754e6808b55b8219a3df",
                "closure_sources.txt" to "cfe875569c83003a10a5f3af2fb7ad6a23cd68f21c1e8684c2b2b4f1b850bb55",
                "closure_versions.txt" to "7491fa63d0dab9261842f9b8f7d51e95f5191e381f25a717707614134a3a4faa",
                "unresolved_and_writes.txt" to "01ba4719c80b6fe911b091a7c05124b64eeece964e09c058ef8f9805daca546b"
            ),
            "ciMinified" to mapOf(
                "roots.txt" to "4b1f40d817d21afba2ca5ae479bd537734b0342cbbf941c68fc52e7d856d9996",
                "closure_app_classes.txt" to "c7172b7dcfaf1a70f2cfd0d7817fcb176f4ff9b945a77da91c398145f6167d82",
                "closure_uses.txt" to "c5e89e6414281c93b25e5d00d4b0c357f915cd5cb214c745a1e943f6db632f45",
                "closure_callbacks.txt" to "7ea28c7a7b6f152f66de7eb2da510144e8f9a1603810754e6808b55b8219a3df",
                "closure_sources.txt" to "cfe875569c83003a10a5f3af2fb7ad6a23cd68f21c1e8684c2b2b4f1b850bb55",
                "closure_versions.txt" to "7491fa63d0dab9261842f9b8f7d51e95f5191e381f25a717707614134a3a4faa",
                "unresolved_and_writes.txt" to "01ba4719c80b6fe911b091a7c05124b64eeece964e09c058ef8f9805daca546b"
            ),
            "benchmark" to mapOf(
                "roots.txt" to "4b1f40d817d21afba2ca5ae479bd537734b0342cbbf941c68fc52e7d856d9996",
                "closure_app_classes.txt" to "c7172b7dcfaf1a70f2cfd0d7817fcb176f4ff9b945a77da91c398145f6167d82",
                "closure_uses.txt" to "c5e89e6414281c93b25e5d00d4b0c357f915cd5cb214c745a1e943f6db632f45",
                "closure_callbacks.txt" to "7ea28c7a7b6f152f66de7eb2da510144e8f9a1603810754e6808b55b8219a3df",
                "closure_sources.txt" to "cfe875569c83003a10a5f3af2fb7ad6a23cd68f21c1e8684c2b2b4f1b850bb55",
                "closure_versions.txt" to "7491fa63d0dab9261842f9b8f7d51e95f5191e381f25a717707614134a3a4faa",
                "unresolved_and_writes.txt" to "01ba4719c80b6fe911b091a7c05124b64eeece964e09c058ef8f9805daca546b"
            ),
            "s5Benchmark" to mapOf(
                "roots.txt" to "4b1f40d817d21afba2ca5ae479bd537734b0342cbbf941c68fc52e7d856d9996",
                "closure_app_classes.txt" to "c7172b7dcfaf1a70f2cfd0d7817fcb176f4ff9b945a77da91c398145f6167d82",
                "closure_uses.txt" to "c5e89e6414281c93b25e5d00d4b0c357f915cd5cb214c745a1e943f6db632f45",
                "closure_callbacks.txt" to "7ea28c7a7b6f152f66de7eb2da510144e8f9a1603810754e6808b55b8219a3df",
                "closure_sources.txt" to "cfe875569c83003a10a5f3af2fb7ad6a23cd68f21c1e8684c2b2b4f1b850bb55",
                "closure_versions.txt" to "7491fa63d0dab9261842f9b8f7d51e95f5191e381f25a717707614134a3a4faa",
                "unresolved_and_writes.txt" to "01ba4719c80b6fe911b091a7c05124b64eeece964e09c058ef8f9805daca546b"
            )
        )

        val FORBIDDEN_APP = Regex(
            """/SourceAlertEditor(?![A-Za-z])|SourceAlertEditorSheet|SourceAlertEditorMode|SourceAlertEditorCheck|SourceAlertSection|""" +
                """SourceAlertSubmit|data/alerts/SourceAlertDraft(?![A-Za-z])|SourceAlertEdit(?![A-Za-z])|SourceAlertSaveOutcome|""" +
                """SourceAlertSettingsOwner|SourceHistory|LastSelectedSource|LastSelectedBank|LastBankSelection|BankHistory|BankAlertSettingsOwner|AlertRepository|""" +
                """AlertSettingsAccess|AlertFamily|NotificationPermission|NotificationCapability|PushNotification|PushRegistration|""" +
                """ComparisonAlertSettingsOwner|ComparisonAlertHandle|ComparisonAlertSectionSource|ComparisonAlertSectionHolder|ComparisonOpening|PushIntent|Topic|WebSocket|GraphV2|FreeSnapshotScheduler|FreeSnapshotActivityCoordinator|DataStore|""" +
                """SubscriptionManager|PremiumAccess|AuthenticatedApi|data/remote/(?!dto/)|data/local/"""
        )

        val FORBIDDEN_USE = Regex(
            """androidx/compose/runtime/saveable/|androidx/lifecycle/SavedStateHandle|androidx/datastore/|android/app/NotificationManager|""" +
                """androidx/core/app/NotificationManagerCompat|android/content/Context\.|android/content/SharedPreferences|""" +
                """java/lang/Class\.forName|java/lang/reflect/|kotlin/reflect/|com/google/firebase/|dagger/|""" +
                """androidx/savedstate/|androidx/activity/result/|androidx/room/|android/database/|android/content/ContentResolver|""" +
                """android/(?:app/Activity|content/ContextWrapper)\.(?:getSystemService|requestPermissions|getSharedPreferences|openFile)|""" +
                """androidx/core/app/ActivityCompat\.requestPermissions|android/os/(?:Bundle|Parcel)\.write|android/os/Bundle\.put|""" +
                """java/lang/Class\.(?:getDeclared|getMethod|getField|newInstance)|java/nio/(?:file|channels)/|java/io/|""" +
                """kotlin/io/|android/system/Os\.|okhttp3/|retrofit2/|okio/|androidx/hilt/|java/net/"""
        )
    }
}

private object S96TopicProbe {
    fun read(topic: com.jay.fxi.domain.model.TopicRates) = topic.quotes
}

private object S96OwnerProbe {
    fun read(owner: com.jay.fxi.data.alerts.ComparisonAlertSettingsOwner) = owner.ensure()
}

private object S96IndirectProbe {
    fun socket() = com.jay.fxi.data.remote.buildWebSocketClient()
    fun graph(): Any = com.jay.fxi.data.graph.GraphV2SeedMode.FillEmpty
    fun snapshot(value: com.jay.fxi.data.free.FreeSnapshotScheduler) = value.start()
    fun coordinator(value: FreeSnapshotActivityCoordinator) = value.dispose()
    fun section(value: com.jay.fxi.ui.alert.ComparisonAlertSectionSource) = value.ensure()
    fun handle(value: com.jay.fxi.data.alerts.ComparisonAlertHandle) = value.outcome
    fun history(value: com.jay.fxi.ui.alert.ComparisonAlertHistorySession) = value.refresh()
    fun holder(value: com.jay.fxi.ui.alert.ComparisonAlertSectionHolder) = value.expanded
    fun opening(value: com.jay.fxi.ui.alert.ComparisonOpening) = value.pending
    fun repository(value: com.jay.fxi.data.repository.AlertRepository) = value.captureOwnerOrNull()
    fun access(value: com.jay.fxi.data.alerts.AlertSettingsAccess) = value.acquire()
    fun store(value: androidx.datastore.core.DataStore<String>) = value.data
    fun runtime(value: com.jay.fxi.data.remote.TopicRuntime) = value.start()
    fun registry(value: com.jay.fxi.data.alerts.AlertFamilyRefresherRegistry) = value.onSyncAlerts()
    fun readCapability(context: android.content.Context) = com.jay.fxi.service.readNotificationCapability(context)
    fun capability(value: com.jay.fxi.ui.alert.NotificationPermissionOs) = value.read()
}
