package com.jay.fxi.service

import com.jay.fxi.PostS6ApprovedDelta
import com.jay.fxi.S6Krx3bOffWiringContractTest
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * S7 E5b2a structure (s7e5b2_api_agreed.r1.md §2, R03, R07a): who may drive and what may be inside the new pieces.
 * - M: the monitor names no lifecycle observer, no token or registration machinery, and reaches the push facade only as
 *   `manager::reconcileRegistration` in its one `@Inject` delegation; the monitor type is named by the registry and itself.
 * - R: the reconciler is pure — no Android, Firebase or coordinator name — and the manager's token, rehydrate and
 *   reconcile paths go through it. Those paths and the direct registration share the same retry.
 * - G: the manager's eligibility passes a fresh capability read.
 * - E: the monitor's and the manager's production wiring and entry bodies, S1's tray clearing and later tries included.
 * Each lock has a mutation it is shown to catch, beside a control that it accepts.
 */
class S7E5B2AStructureTest {

    private companion object {
        val BASE = S6Krx3bOffWiringContractTest.BASE
        val MONITOR = BASE + "service/NotificationCapabilityMonitor.kt"
        val RECONCILER = BASE + "service/PushIntentReconciler.kt"
        val CAPABILITY = BASE + "service/NotificationCapability.kt"
        val MANAGER = BASE + "service/PushNotificationManager.kt"
        val SERVICE = BASE + "service/FXiMessagingService.kt"
        val REGISTRY = BASE + "data/alerts/AlertFamilyRefresherRegistry.kt"
        /** S7 E5b2b1 (errata r1 E4): the permission helper also names the monitor. */
        val HELPER = BASE + "ui/alert/NotificationPermissionAction.kt"
        /** The monitor members the helper may use: the display and the two result functions, never the foreground entry. */
        val HELPER_MONITOR_MEMBERS = setOf("state", "onRequestResult", "onAlreadyGranted")

        /** Every Kotlin production source of the scanned roots, comment-free with every literal kept; Java as written. */
        val code: Map<String, String> by lazy {
            S6Krx3bOffWiringContractTest.ROOTS.flatMap { root ->
                File(root).walkTopDown().filter { it.isFile && it.extension in setOf("kt", "java") }.toList()
            }.associate { f ->
                val text = f.readText()
                f.invariantSeparatorsPath to if (f.extension == "kt") PostS6ApprovedDelta.codeAndStrings(text) else text
            }
        }

        fun count(text: String, pattern: String): Int = Regex(pattern).findAll(text).count()
        fun files(code: Map<String, String>, pattern: String): Set<String> = Regex(pattern).let { r -> code.filterValues { r.containsMatchIn(it) }.keys }

        val MONITOR_FORBIDDEN = listOf(
            "lifecycle" to """\bProcessLifecycleOwner\b|\baddObserver\b|\bLifecycle\w*Observer\b|\brepeatOnLifecycle\b|\bLocalLifecycleOwner\b""",
            "token" to """\bFirebaseMessaging\w*|\bgetToken\b|\bonNewToken\b""",
            "registration" to """\bPushRegistrationCoordinator\b|\bPushRegistrationLedger\b|\bApiPushDeviceServer\b|\bregisterIfNeeded\b|\bshouldRegisterForPush\b|\bsetPushRegistrationIntent\b""",
            "family" to """\bAlertFamilyAdapter\b|\bAlertFamilyRefresherRegistry\b|\bBankAlertSettingsOwner\b""",
            "screen" to """@Composable\b|\bstartActivit(?:y|ies)\w*|\bIntent\b|\bActivityResult\w*""")

        val RECONCILER_FORBIDDEN = listOf(
            "android" to """\bandroid\.|\bandroidx\.|\bContext\b|\bLog\b""",
            "firebase" to """\bfirebase\b|\bFirebase\w*""",
            "coordinator" to """\bPushRegistrationCoordinator\b|\bPushRegistrationLedger\b|\bPushNotificationManager\b""")

        fun mVerdicts(code: Map<String, String>): List<String> {
            val v = mutableListOf<String>()
            val monitor = code[MONITOR] ?: return listOf("M-missing")
            MONITOR_FORBIDDEN.filter { (_, p) -> Regex(p).containsMatchIn(monitor) }.forEach { (tag, _) -> v += "M-name $tag" }
            if (count(monitor, """\bPushNotificationManager\b""") != 1 ||
                count(monitor, """\bmanager\s*::\s*reconcileRegistration\b""") != 1 ||
                count(monitor, """\bmanager\b""") != 2) v += "M-facade"
            val named = files(code, """\bNotificationCapabilityMonitor\b""")
            if (named != setOf(MONITOR, REGISTRY, HELPER)) v += "M-reach ${named.sorted()}"
            val helper = code[HELPER] ?: return v + "M-helper-missing"
            val members = Regex("""\bmonitor\s*(?:\.|::)\s*(\w+)""").findAll(helper).map { it.groupValues[1] }.toSet()
            if (members != HELPER_MONITOR_MEMBERS || count(helper, """\bonForeground\b""") != 0) v += "M-helper $members"
            return v
        }

        fun rVerdicts(code: Map<String, String>): List<String> {
            val v = mutableListOf<String>()
            val reconciler = code[RECONCILER] ?: return listOf("R-missing")
            RECONCILER_FORBIDDEN.filter { (_, p) -> Regex(p).containsMatchIn(reconciler) }.forEach { (tag, _) -> v += "R-name $tag" }
            val manager = code[MANAGER] ?: return v + "R-manager-missing"
            if (count(manager, """\bcoordinator\s*\.\s*register\s*\(""") != 2) v += "R-register-calls"
            if (count(manager, """register\s*=\s*\{\s*owner\s*,\s*token\s*->\s*coordinator\s*\.\s*register\s*\(\s*owner\s*,\s*knownToken\s*=\s*token\s*\)\s*\}""") != 1) v += "R-register-lambda"
            if (count(manager, """\bretry\.evaluate\(owner, observed\(owner\)(?:, renewed = true)?\)\s*\{\s*reconciler\(capturePushWriter\(\), owner\)\.reconcile\(owner\)\s*\}""") != 2 ||
                count(manager, """\breconcile\s*\(""") != 2) v += "R-reconcile-calls"
            if (count(manager, """\bretry\.evaluate\(owner, observed\(owner\)\)\s*\{\s*coordinator\.register\(owner\)\s*\}""") != 1 ||
                count(manager, """\bretry\s*\.\s*evaluate\s*\(""") != 3) v += "R-direct-retry"
            if (count(manager, """\bfun\s+rehydratePushTokenIfNeeded\s*\(\s*\)\s*\{\s*reconcileRegistration\s*\(\s*captureOwnerOrNull\s*\(\s*\)\s*\)\s*\}""") != 1) v += "R-rehydrate"
            if (count(manager, """\bsetPushRegistrationIntent\s*\(""") != 2) v += "R-direct-arm"
            return v
        }

        /** The manager's reconciler and the platform read, squashed: each lambda is part of the agreed wiring. */
        val RECONCILER_FORM = squash("""private fun reconciler(writer: Long?, capturedOwner: AuthIdentityFence?) = PushIntentReconciler(
            capability = { readNotificationCapability(context) },
            currentOwner = ::captureOwnerOrNull,
            premium = { premiumAccessCoordinator.state.value },
            held = { coordinator.isHeld },
            readIntent = { shouldRegisterForPush },
            writeIntent = { setPushRegistrationIntent(writer, capturedOwner, it) },
            register = { owner, token -> coordinator.register(owner, knownToken = token) }
        )""")
        val READ_FORM = squash("""internal fun readNotificationCapability(context: Context): NotificationCapability {
            val sdkInt = Build.VERSION.SDK_INT
            val runtimeGranted = sdkInt < Build.VERSION_CODES.TIRAMISU ||
                ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
            val appEnabled = NotificationManagerCompat.from(context).areNotificationsEnabled()
            val channelImportance = if (sdkInt >= Build.VERSION_CODES.O) {
                context.getSystemService(NotificationManager::class.java)
                    ?.getNotificationChannel(FXiMessagingService.CHANNEL_RATE_ALERTS)
                    ?.importance
            } else {
                null
            }
            return notificationCapabilityOf(sdkInt, runtimeGranted, appEnabled, channelImportance)
        }""")
        fun squash(text: String) = text.replace(Regex("""\s+"""), " ").trim()

        /** Gaps G07–G11: the monitor's production dependencies and the manager's entry bodies, squashed. */
        val MONITOR_INJECT_FORM = squash("""@Inject constructor(
            @ApplicationContext context: Context,
            manager: PushNotificationManager,
            coordinator: PremiumAccessCoordinator,
            tokens: AuthTokenProvider
        ) : this(
            { readNotificationCapability(context) },
            manager::reconcileRegistration,
            coordinator.state,
            tokens::currentIdentityFence,
            CoroutineScope(SupervisorJob() + Dispatchers.Main),
            { shouldStartAppOwnedServices(ReleaseAdmission.isOpen, BuildConfig.BENCHMARK_NO_DATA_MODE) },
            accessEnds = coordinator.accessEnds,
            clearTray = { context.getSystemService(NotificationManager::class.java).cancelAll() }
        )""")
        /**
         * S1 (D21): the later tries share the coordinator's stated wait and ask premium afresh for the session they are for;
         * only a confirmation lifts that session's refusal, and the server's later ones are heard too.
         */
        val RETRY_FORM = squash("""private val retry = PushRegistrationRetry(
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
            floorMillis = coordinator::floorMillis,
            confirmPremium = { owner ->
                premiumAccessCoordinator.askPremiumAfresh(owner).confirmed.also { if (it) coordinator.premiumConfirmed(owner) }
            },
            confirmations = premiumAccessCoordinator.premiumConfirmations,
            reportFailure = { Log.w(TAG, "registration retry failed") }
        )""")
        /** S1 (D21): what the coordinator reads as it admits a POST, the withdrawal that comes before the decided state included. */
        val COORDINATOR_FORM = squash("""private val coordinator = PushRegistrationCoordinator(
            ledger = ledger,
            server = ApiPushDeviceServer(apiService),
            currentFence = ::captureOwnerOrNull,
            eligible = { mayRegister(it) },
            deviceToken = ::currentDeviceToken,
            clearLegacyLocalState = {},
            accessStands = premiumAccessCoordinator::userAccessStands
        )""")
        val ENTRY_FORMS = listOf(
            "retry" to RETRY_FORM,
            "coordinator" to COORDINATOR_FORM,
            "observed" to squash("""private fun observed(owner: AuthIdentityFence?): Any =
                listOf(owner, readNotificationCapability(context), premiumAccessCoordinator.state.value)"""),
            "onNewToken" to squash("""suspend fun onNewToken() {
                if (!ReleaseAdmission.isOpen) return
                coordinator.tokenAnnounced()
                val owner = captureOwnerOrNull() ?: return
                val outcome = retry.evaluate(owner, observed(owner), renewed = true) {
                    reconciler(capturePushWriter(), owner).reconcile(owner)
                }
                Log.d(TAG, "Registration on token rotation: ${'$'}outcome")
            }"""),
            "registerIfNeeded" to squash("""suspend fun registerIfNeeded(owner: AuthIdentityFence) {
                if (!ReleaseAdmission.isOpen) return
                val outcome = retry.evaluate(owner, observed(owner)) { coordinator.register(owner) }
                Log.d(TAG, "Registration: ${'$'}outcome")
            }"""),
            "reconcileRegistration" to squash("""suspend fun reconcileRegistration(owner: AuthIdentityFence?) {
                if (!ReleaseAdmission.isOpen) return
                val outcome = retry.evaluate(owner, observed(owner)) { reconciler(capturePushWriter(), owner).reconcile(owner) }
                Log.d(TAG, "Registration on reconcile: ${'$'}outcome")
            }"""),
            "mayRegister" to squash("""private fun mayRegister(owner: AuthIdentityFence?): Boolean = pushRegistrationAllowed(
                owner, premiumAccessCoordinator.state.value, shouldRegisterForPush,
                capabilityGranted = readNotificationCapability(context) == NotificationCapability.GRANTED
            )"""),
            "setter" to squash("""internal suspend fun setPushRegistrationIntent(writer: Long?, owner: AuthIdentityFence?, value: Boolean) {
                if (!ReleaseAdmission.isOpen) return
                storage.write(writer) {
                    if (captureOwnerOrNull() == owner) prefs.edit().putBoolean(PUSH_PREFS_INTENT, value).commit()
                }
            }"""))

        /** The rotation reaches the manager inside the callback: up to its first suspension nothing waits for a worker. */
        val SERVICE_TOKEN_FORM = squash("""serviceScope.launch(permit.forOwner(owner), CoroutineStart.UNDISPATCHED) {
            try {
                if (!permit.current() || tokens.get().currentIdentityFence() != owner) return@launch
                gate.observe?.invoke("token-admitted")
                pushNotificationManagerProvider.get().onNewToken()
            } finally {
                completed()
            }
        }""")

        fun eVerdicts(code: Map<String, String>): List<String> {
            val v = mutableListOf<String>()
            if (squash(code[SERVICE].orEmpty()).split(SERVICE_TOKEN_FORM).size != 2) v += "E-service-token"
            if (squash(code[MONITOR].orEmpty()).split(MONITOR_INJECT_FORM).size != 2) v += "E-monitor-inject"
            val manager = squash(code[MANAGER].orEmpty())
            for ((tag, form) in ENTRY_FORMS) if (manager.split(form).size != 2) v += "E-$tag"
            for (name in listOf("onNewToken", "reconcileRegistration", "mayRegister", "setPushRegistrationIntent"))
                if (count(code[MANAGER].orEmpty(), """\bfun\s+$name\s*\(""") != 1) v += "E-$name-count"
            if (count(manager, """\bfun\s+registerIfNeeded\s*\(""") != 2) v += "E-registerIfNeeded-count"
            return v
        }

        fun wVerdicts(code: Map<String, String>): List<String> {
            val v = mutableListOf<String>()
            if (squash(code[MANAGER].orEmpty()).split(RECONCILER_FORM).size != 2) v += "W-reconciler"
            if (squash(code[CAPABILITY].orEmpty()).split(READ_FORM).size != 2) v += "W-read"
            return v
        }

        fun gVerdicts(code: Map<String, String>): List<String> {
            val manager = code[MANAGER] ?: return listOf("G-missing")
            val v = mutableListOf<String>()
            if (count(manager, """capabilityGranted\s*=\s*readNotificationCapability\s*\(\s*context\s*\)\s*==\s*NotificationCapability\s*\.\s*GRANTED""") != 1) v += "G-capability"
            if (count(manager, """\bhasNotificationPermission\b""") != 0) v += "G-second-reader"
            if (code[CAPABILITY] == null) v += "G-capability-file"
            return v
        }

        fun appended(path: String, extra: String) = code + (path to (code.getValue(path) + "\n" + extra))
        fun edited(path: String, pattern: String, replacement: String): Map<String, String> {
            val text = code.getValue(path)
            val regex = Regex(pattern)
            assertTrue("premise: $pattern is in $path", regex.containsMatchIn(text))
            return code + (path to regex.replaceFirst(text, replacement))
        }

        fun assertCaught(label: String, tag: String, verdicts: List<String>) =
            assertTrue("$label: expected $tag in $verdicts", verdicts.any { it.startsWith(tag) })
    }

    @Test fun `S7E5B2A_S01 the monitor reaches only the push facade's reconcile and is driven by the registry alone`() {
        assertEquals(emptyList<String>(), mVerdicts(code))
    }

    @Test fun `S7E5B2A_S02 the monitor lock catches an observer a token a registration a family a screen another facade use and another driver`() {
        for ((label, tree, tag) in listOf(
            Triple("an observer", appended(MONITOR, "fun s(l: androidx.lifecycle.Lifecycle, o: androidx.lifecycle.LifecycleEventObserver) = l.addObserver(o)"), "M-name lifecycle"),
            Triple("a token read", appended(MONITOR, "fun s() = com.google.firebase.messaging.FirebaseMessaging.getInstance()"), "M-name token"),
            Triple("a direct register", appended(MONITOR, "suspend fun s(m: PushNotificationManager) = m.registerIfNeeded()"), "M-name registration"),
            Triple("the intent flag", appended(MONITOR, "suspend fun s(m: PushNotificationManager) { m.setPushRegistrationIntent(null, null, true) }"), "M-name registration"),
            Triple("a family adapter", appended(MONITOR, "private val s: com.jay.fxi.data.alerts.AlertFamilyAdapter? = null"), "M-name family"),
            Triple("a screen", appended(MONITOR, "fun s(c: android.content.Context) = c.startActivity(android.content.Intent())"), "M-name screen"),
            Triple("another facade member", edited(MONITOR, """manager::reconcileRegistration""", "{ manager.rehydratePushTokenIfNeeded() }"), "M-facade"),
            Triple("another driver", appended(MANAGER, "private val s: NotificationCapabilityMonitor? = null"), "M-reach"),
            Triple("the helper drives the foreground", appended(HELPER, "private fun s(monitor: NotificationCapabilityMonitor) = monitor.onForeground()"), "M-helper"),
            Triple("the helper re-evaluates directly", edited(HELPER, """onAlreadyGranted = monitor::onAlreadyGranted""", "onAlreadyGranted = { monitor.onRequestResult(it); true }"), "M-helper"))) {
            assertCaught(label, tag, mVerdicts(tree))
        }
    }

    @Test fun `S7E5B2A_S03 the reconciler is pure and every registration goes through retry`() {
        assertEquals(emptyList<String>(), rVerdicts(code))
    }

    @Test fun `S7E5B2A_S04 the reconciler lock catches a platform name a bypassing register a direct arm and a rehydrate that skips it`() {
        for ((label, tree, tag) in listOf(
            Triple("a platform log", appended(RECONCILER, "private fun s() = android.util.Log.d(\"t\", \"m\")"), "R-name android"),
            Triple("the coordinator itself", appended(RECONCILER, "private val s: PushRegistrationCoordinator? = null"), "R-name coordinator"),
            Triple("a register outside the reconciler", appended(MANAGER, "suspend fun s(o: AuthIdentityFence) = coordinator.register(o)"), "R-register-calls"),
            Triple("a callback token", edited(MANAGER, """\.reconcile\(owner\)""", ".reconcile(owner, knownToken = token)"), "R-reconcile-calls"),
            Triple("a direct register tried once", edited(MANAGER, """retry\.evaluate\(owner, observed\(owner\)\) \{ (coordinator\.register\(owner\)) \}""", "$1"), "R-direct-retry"),
            Triple("a direct arm", appended(MANAGER, "suspend fun s() { setPushRegistrationIntent(capturePushWriter(), captureOwnerOrNull(), true) }"), "R-direct-arm"),
            Triple("a rehydrate that arms by itself", edited(MANAGER, """reconcileRegistration\s*\(\s*captureOwnerOrNull\s*\(\s*\)\s*\)\s*\}""",
                "setPushRegistrationIntent(capturePushWriter(), captureOwnerOrNull(), true); registerIfNeeded() }"), "R-rehydrate"))) {
            assertCaught(label, tag, rVerdicts(tree))
        }
    }

    @Test fun `S7E5B2A_S05 eligibility reads the capability fresh and the old reader is gone`() {
        assertEquals(emptyList<String>(), gVerdicts(code))
        assertCaught("a constant capability", "G-capability",
            gVerdicts(edited(MANAGER, """capabilityGranted\s*=\s*readNotificationCapability\s*\(\s*context\s*\)\s*==\s*NotificationCapability\s*\.\s*GRANTED""", "capabilityGranted = true")))
        assertCaught("a second reader", "G-second-reader", gVerdicts(appended(MANAGER, "private fun hasNotificationPermission() = true")))
    }

    @Test fun `S7E5B2A_S06 the manager wires the reconciler and the platform read exactly as agreed`() {
        assertEquals(emptyList<String>(), wVerdicts(code))
        for ((label, tree, tag) in listOf(
            Triple("a hold never seen", edited(MANAGER, """held\s*=\s*\{\s*coordinator\s*\.\s*isHeld\s*\}""", "held = { false }"), "W-reconciler"),
            Triple("no current owner", edited(MANAGER, """currentOwner\s*=\s*::captureOwnerOrNull""", "currentOwner = { null }"), "W-reconciler"),
            Triple("a cached capability", edited(MANAGER, """capability\s*=\s*\{\s*readNotificationCapability\s*\(\s*context\s*\)\s*\}""", "capability = { NotificationCapability.GRANTED }"), "W-reconciler"),
            Triple("the runtime boundary moved", edited(CAPABILITY, """sdkInt\s*<\s*Build\.VERSION_CODES\.TIRAMISU""", "sdkInt <= Build.VERSION_CODES.TIRAMISU"), "W-read"),
            Triple("another channel", edited(CAPABILITY, """FXiMessagingService\.CHANNEL_RATE_ALERTS""", "\"other\""), "W-read"))) {
            assertCaught(label, tag, wVerdicts(tree))
        }
    }

    @Test fun `S7E5B2A_GAP07 the monitor's production dependencies and the manager's entry bodies are the agreed ones`() {
        assertEquals(emptyList<String>(), eVerdicts(code))
    }

    @Test fun `S7E5B2A_GAP08 the entry lock catches another scope a fixed premium a dropped no-data gate a hidden branch an early return a short circuit a destructive setter and a missing guard`() {
        for ((label, tree, tag) in listOf(
            Triple("an IO scope", edited(MONITOR, """CoroutineScope\(SupervisorJob\(\) \+ Dispatchers\.Main\)""", "CoroutineScope(Job() + Dispatchers.IO)"), "E-monitor-inject"),
            Triple("a fixed premium", edited(MONITOR, """\bcoordinator\.state,""", "kotlinx.coroutines.flow.MutableStateFlow(com.jay.fxi.data.entitlements.OwnedPremiumAccess()),"), "E-monitor-inject"),
            Triple("no no-data gate", edited(MONITOR, """shouldStartAppOwnedServices\(ReleaseAdmission\.isOpen, BuildConfig\.BENCHMARK_NO_DATA_MODE\)""", "ReleaseAdmission.isOpen"), "E-monitor-inject"),
            Triple("a tray never cleared", edited(MONITOR, """\.cancelAll\(\)""", ".toString()"), "E-monitor-inject"),
            Triple("ends that are not seen", edited(MONITOR, """accessEnds = coordinator\.accessEnds""", "accessEnds = emptyFlow()"), "E-monitor-inject"),
            Triple("a token branch", edited(MANAGER, """Log\.d\(TAG, "Registration on token rotation""", "if (outcome != null) Log.d(TAG, \"Registration on token rotation"), "E-onNewToken"),
            Triple("a rotation tried once", edited(MANAGER, """retry\.evaluate\(owner, observed\(owner\), renewed = true\) \{\s*(reconciler\(capturePushWriter\(\), owner\)\.reconcile\(owner\))\s*\}""", "$1"), "E-onNewToken"),
            Triple("a direct register tried once", edited(MANAGER, """retry\.evaluate\(owner, observed\(owner\)\) \{ (coordinator\.register\(owner\)) \}""", "$1"), "E-registerIfNeeded"),
            Triple("a server wait nobody keeps", edited(MANAGER, """floorMillis = coordinator::floorMillis""", "floorMillis = { 0L }"), "E-retry"),
            Triple("a refusal nobody asks about", edited(MANAGER, """premiumAccessCoordinator\.askPremiumAfresh\(owner\)\.confirmed""", "true"), "E-retry"),
            Triple("a refusal lifted unconfirmed", edited(MANAGER, """if \(it\) coordinator\.premiumConfirmed\(owner\)""", "coordinator.premiumConfirmed(owner)"), "E-retry"),
            Triple("a later confirmation nobody hears", edited(MANAGER, """confirmations = premiumAccessCoordinator\.premiumConfirmations""", "confirmations = MutableStateFlow(0L)"), "E-retry"),
            Triple("a withdrawal not seen", edited(MANAGER, """,\s*accessStands = premiumAccessCoordinator::userAccessStands""", ""), "E-coordinator"),
            Triple("a rotation announced when a worker gets to it", edited(SERVICE, """, CoroutineStart\.UNDISPATCHED""", ""), "E-service-token"),
            Triple("a rotation never announced", edited(MANAGER, """coordinator\.tokenAnnounced\(\)""", ""), "E-onNewToken"),
            Triple("a grant that came back joins the old tries", edited(MANAGER, """readNotificationCapability\(context\), premiumAccessCoordinator\.state\.value\)""", "readNotificationCapability(context))"), "E-observed"),
            Triple("an early return", edited(MANAGER, """suspend fun reconcileRegistration\(owner: AuthIdentityFence\?\) \{""", "suspend fun reconcileRegistration(owner: AuthIdentityFence?) { if (owner != null) return;"), "E-reconcileRegistration"),
            Triple("a missing guard", edited(MANAGER, """(suspend fun reconcileRegistration\(owner: AuthIdentityFence\?\) \{\s*)if \(!ReleaseAdmission\.isOpen\) return""", "$1"), "E-reconcileRegistration"),
            Triple("a short circuit", edited(MANAGER, """Boolean = pushRegistrationAllowed\(""", "Boolean = true || pushRegistrationAllowed("), "E-mayRegister"),
            Triple("a destructive setter", edited(MANAGER, """prefs\.edit\(\)\.putBoolean\(PUSH_PREFS_INTENT, value\)\.commit\(\)""",
                "prefs.edit().putBoolean(PUSH_PREFS_INTENT, value).commit(); if (!value) FirebaseMessaging.getInstance().deleteToken()"), "E-setter"))) {
            assertCaught(label, tag, eVerdicts(tree))
        }
    }
}
