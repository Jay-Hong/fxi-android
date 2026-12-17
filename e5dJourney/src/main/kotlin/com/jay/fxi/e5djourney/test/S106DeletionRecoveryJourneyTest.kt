package com.jay.fxi.e5djourney.test

import android.content.Intent
import android.os.SystemClock
import android.util.Log
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Direction
import androidx.test.uiautomator.Until
import java.util.UUID
import java.util.concurrent.TimeUnit
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * S10-6 ②-B (`s10_6_b2b_design.record.r1.md` §4, §6; Sol ②-B r1): the account deletion from Settings through the app's own
 * coordinator, writer, gate and authenticated transport, against the test APK's ledger, with the app's PID replaced at named
 * points. Each death is the armed PID's own, after the ledger stored its report and acknowledged it; the next PID is the
 * same installation. The ledger's tombstone guard and the ordering evidence the app asks for are the same setting.
 */
class S106DeletionRecoveryJourneyTest {
    private val run = E5dJourneyRun()
    private val server = S10DeletionFixture(run.instrumentation.context)
    private val preview = E5dJourneyPreview(run)
    private val runId = UUID.randomUUID().toString()
    private lateinit var nonce: String
    private var armed: JSONObject? = null

    /** S10-9 L3 §5: a record sequence before the dying PID's confirming tap (`markLock`); its lock begins after it. */
    private var lockMark = 0

    private fun s105(action: String, args: Intent.() -> Unit = {}): JSONObject =
        run.client.ack("s105", nonce) { putExtra("action", action); args() }

    private fun s106(action: String, args: Intent.() -> Unit = {}): JSONObject =
        run.client.ack("s106", nonce) { putExtra("action", action); args() }.also { answer ->
            server.checkpoint(answer.getInt("pid"), nonce, "s106 $action", answer.toString())
        }

    private fun inspect() = s106("inspect")

    private fun until(label: String, timeoutMillis: Long = 90_000, predicate: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + timeoutMillis
        while (!predicate()) {
            check(SystemClock.elapsedRealtime() < deadline) {
                // The first word stays the label; what the app last reported follows.
                "$label — last: ${runCatching { inspect().toString() }.getOrDefault("?")}; screen: ${run.describeScreen()}"
            }
            SystemClock.sleep(100)
        }
    }

    private fun untilPhase(phase: String, label: String = "phase $phase") = until(label) { inspect().optString("phase") == phase }

    private fun adopt() {
        // Right after a death the platform may still hand out the dead provider for a moment (DeadObjectException).
        val deadline = SystemClock.elapsedRealtime() + 20_000
        var found: JSONObject? = null
        while (found == null) {
            found = try {
                run.discover()
            } catch (refused: IllegalStateException) {
                val text = refused.message.orEmpty() + " " + refused.cause?.message.orEmpty()
                val transient = listOf("DeadObject", "no provider").any { it in text }
                if (!transient || SystemClock.elapsedRealtime() > deadline) throw refused
                SystemClock.sleep(300)
                null
            }
        }
        nonce = found.getString("nonce")
        s105("configure") { putExtra("port", server.port) }
    }

    /** The lock screen, waited for; on a miss the failure names what the screen showed instead. */
    private fun lockShown() = until("the lock screen") { run.onScreen(By.textContains("계정 삭제 대기 중")).isNotEmpty() }

    /** Ends this PID from outside and starts the same installation again (setup only, never a death under test). */
    private fun restart() {
        preview.endProcess()
        run.launch()
        adopt()
    }

    @Before fun setup() {
        // P3i-6c: a deletion's state is its record and the app's own access file together, and a scene that ends inside a
        // deletion leaves its rotation row in that file. Every scene starts from a cleared installation, as the upgrade
        // journey does (P3i6bUpgradeJourneyTest.setup).
        preview.endProcess()
        assertEquals("premise: the installation is cleared", "Success",
            run.device.executeShellCommand("pm clear ${E5dJourneyControlClient.PACKAGE}").trim())
        // One setting: the ledger's tombstone guard is what the app's ordering evidence reports (Sol ②-B r1 §3).
        server.ordered = true
        run.launch()
        adopt()
        s105("resume")
        s105("absent")
        s106("configure") { putExtra("identity", "u1") }
        restart()
        run.node(E5dJourneyPreview.FREE_ROOT_TAG, 30_000)
    }

    @After fun cleanup() {
        try {
            if (::nonce.isInitialized) runCatching {
                s105("absent")
                s106("disable")
                s105("disconnect")
                preview.endProcess()
            }
        } finally {
            server.close()
            run.close()
        }
    }

    private fun premium() {
        run.client.ack("answer", nonce) { putExtra("arg", "active") }
        run.client.ack("local-premium", nonce)
        // S10-9 L4 (Astra design r1 q1): A's own grant (every S106 deletion is A's, the configured identity).
        until("A's premium grant") {
            run.client.ack("access", nonce).getJSONObject("ownedAfter").let {
                it.optString("uid") == "u1" && it.getString("state") == "PremiumConfirmed"
            }
        }
    }

    /** Settings' two confirmations, as the user taps them; the lock screen takes over. */
    private fun startFromSettings(withPremium: Boolean = true, beforeConfirmation: () -> Unit = {}) {
        if (withPremium) premium()
        // S10-7 (Sol pre r1 Q2): the free header has its own "설정" button now; the premium one is waited for and tapped by its
        // marker, so a tap during the switch cannot land on the free settings.
        val premiumSettings = By.res(E5dJourneyPreview.PREMIUM_MARKER)
        assertTrue("premium settings entry", run.device.wait(Until.hasObject(premiumSettings), 30_000))
        run.device.findObject(premiumSettings).click()
        // The account rows live on the profile's own screen ("계정"), opened from the profile card.
        run.tapText("E5d journey", 20_000)
        run.waitText("계정")
        run.reveal(By.text("계정삭제"), "계정삭제", Direction.DOWN)
        run.tapText("계정삭제")
        run.tapText("계속")
        beforeConfirmation()
        run.tapText("삭제")
    }

    /** The same two confirmations from the free header's settings (S10-7), for an owner the app does not admit to premium. */
    private fun startFromFreeSettings(beforeConfirmation: () -> Unit = {}) {
        run.node(FREE_SETTINGS, 30_000).click()
        run.waitText(SETTINGS_MAIN_MARKER)
        run.tapText("E5d journey", 20_000)
        run.waitText("계정")
        run.reveal(By.text("계정삭제"), "계정삭제", Direction.DOWN)
        run.tapText("계정삭제")
        run.tapText("계속")
        beforeConfirmation()
        run.tapText("삭제")
    }

    /** Arms [point] in this PID; the answer's PID and the control nonce are what the death must match. */
    private fun arm(point: String, signOutOnDeath: Boolean = false) {
        armed = s106("arm") { putExtra("point", point); putExtra("run", runId); putExtra("signOutOnDeath", signOutOnDeath) }
            .put("nonce", nonce)
    }

    /**
     * The death at [point], tied to the PID that was armed (or, when [diesInNextPid], to a later one), to the ledger's stored
     * report, and to a new PID and nonce once the same installation is started again. [beforeLaunch] runs with no app process;
     * [beforeActivity] runs in the new PID before its activity is launched, so before `RootScreen` starts the deletion's resume.
     */
    private fun relaunchAfterDeath(
        point: String, diesInNextPid: Boolean = false, beforeActivity: () -> Unit = {}, beforeLaunch: () -> Unit = {}
    ): JSONObject {
        val death = checkNotNull(server.deaths.poll(120, TimeUnit.SECONDS)) {
            "no death reported at $point — last: ${runCatching { inspect().toString() }.getOrDefault("?")}; " +
                "deletes=${server.deleteRequests()} sdk=${server.sdkAttempts()}; screen: ${run.describeScreen()}"
        }
        assertEquals(point, death.getString("point"))
        assertEquals(runId, death.getString("run"))
        val arming = checkNotNull(armed)
        if (diesInNextPid) {
            assertNotEquals("a later PID died", arming.getInt("pid"), death.getInt("pid"))
            assertNotEquals(arming.getString("nonce"), death.getString("nonce"))
        } else {
            assertEquals("the armed PID died", arming.getInt("pid"), death.getInt("pid"))
            assertEquals(arming.getString("nonce"), death.getString("nonce"))
        }
        // Both parsed from the one POST body the ledger stored before its ACK.
        assertEquals("the ledger stored the report it acknowledged", death.toString(), server.deathReports().single().toString())
        until("the dead PID is gone") {
            // `pidof` may answer more than one PID; the dead one must be among none of them.
            run.device.executeShellCommand("pidof ${E5dJourneyControlClient.PACKAGE}").trim().split(Regex("\\s+"))
                .none { it.toIntOrNull() == death.getInt("pid") }
        }
        beforeLaunch()
        // The new process first (a launch sent while the dead task is still being removed can be dropped), then its screen.
        adopt()
        beforeActivity()
        run.launch()
        assertNotEquals("a new nonce", death.getString("nonce"), nonce)
        assertNotEquals("a new PID", death.getInt("pid"), inspect().getInt("pid"))
        armed = null
        return death
    }

    private fun points(answer: JSONObject = inspect()) = answer.optJSONObject("points") ?: JSONObject()

    /** A contract literal's state assertion, thrown as a plain AssertionError so the device battery reads it first. */
    private fun assertLiteral(literal: String, expected: String, actual: String) =
        assertTrue("$literal expected:<$expected> but was:<$actual>", expected == actual)

    /** A nested object the control channel carries as its JSON text; the ledger keeps it as an object. */
    private fun obj(answer: JSONObject, key: String): JSONObject? =
        answer.opt(key)?.takeUnless { it == JSONObject.NULL }?.let { it as? JSONObject ?: JSONObject(it.toString()) }

    private fun journal(answer: JSONObject = inspect()): JSONObject = checkNotNull(obj(answer, "purgeJournal"))

    private fun epochs(retirement: JSONObject) =
        listOf("beforeUser", "beforeCapability", "afterUser", "afterCapability").map { retirement.getString(it) }

    /** P3i-6c: the access file's owner and live epochs, as the deletion's reservation reads them (inspect's or a death's). */
    private fun access(answer: JSONObject): JSONObject = checkNotNull(obj(answer, "accessEpochs")).also {
        assertTrue("the access file is readable: $it", it.getBoolean("readable"))
    }

    private fun live(answer: JSONObject) = access(answer).let { listOf(it.getString("user"), it.getString("capability")) }

    /** P3i-6c: this run finishes its deletion — no terminal obligation is reported unfinished (the deferred-D rows keep one). */
    private fun finishing() = s106("answer") { putExtra("incomplete", "") }

    /**
     * P3i-6c Q1 (Sol plan r1 §3): a preference write started through the control provider, then its answer polled; the provider
     * never waits for a write. True when it was written.
     */
    private fun writePref(uid: String, hidden: String): Boolean {
        s106("pref-start") { putExtra("uid", uid); putExtra("hidden", hidden) }
        var joined = JSONObject()
        until("$uid's preference write is answered") { s106("pref-joined").also { joined = it }.getBoolean("done") }
        return joined.getBoolean("written")
    }

    /** P3i-6c B6_FIVE: the push key on disk and whether Android left a recovery copy. */
    private fun pushPrefsDisk(answer: JSONObject) = checkNotNull(obj(answer, "pushPrefsDisk")).let {
        listOf(it.getBoolean("probe"), it.getBoolean("bak"))
    }

    /** P3i-6c B6_FIVE: this PID's terminal confirmation has run and its deferral's notice is shown. */
    private fun deferredWithConfirmation(label: String): JSONObject {
        var answer = JSONObject()
        until(label) {
            inspect().also { answer = it }.let { obj(it, "obligations") != null && it.optString("notice") == "CleanupPending" }
        }
        return answer
    }

    /** The gate and the published snapshot are both Empty. */
    private fun confirmedEmpty(answer: JSONObject = inspect()) =
        answer.getString("destination") == "Empty" && answer.getString("snapshot") == "Empty"

    /** P3i-6c B6_FIVE: the app's own owner confirmed all five, as this PID's last terminal confirmation reported them. */
    private fun assertFiveSettled(answer: JSONObject) {
        val owner = checkNotNull(obj(answer, "obligations")) { "no terminal confirmation in this PID" }.getJSONObject("owner")
        for (name in listOf("user-purge", "capability-purge", "push", "cache", "rc"))
            assertTrue("$name settled: $owner", owner.optString(name) in setOf("DONE", "ABSENT"))
    }

    private fun shown(text: String) = run.onScreen(By.textContains(text)).isNotEmpty()

    private fun untilShown(text: String) = until("on screen: $text") { shown(text) }

    private fun done(token: String) = s105("inspect").optInt("done-$token")

    /** A's own device token registered through the app, the positive control every later device count is read against. */
    private fun registerA(): String {
        val token = "s106-a-token"
        s105("token") { putExtra("token", token) }
        until("A's token registered") { server.deviceOf("A") == token }
        return token
    }

    /** A push registration POST held by the ledger before it commits: the deletion's drain has a mutation to wait for. */
    private fun holdARegistration() {
        server.delayPost = true
        s105("token") { putExtra("token", FIXTURE_TOKEN) }
        assertTrue("the registration POST reached the ledger", server.received.await(10, TimeUnit.SECONDS))
    }

    /** The restored REQUESTING_SERVER record of [death]'s operation, after a send was marked: no cancel, nothing sent. */
    private fun restoredUncertainQ(death: JSONObject, deletesBefore: Int): JSONObject {
        lockShown()
        untilShown("결과를 확인하지 못했습니다")
        val restored = inspect()
        assertEquals("REQUESTING_SERVER", restored.getString("phase"))
        assertEquals(death.getString("op"), restored.getString("op"))
        assertTrue(restored.getInt("serverAttempt") > 0)
        assertFalse("no cancel once a send was marked", shown("취소"))
        SystemClock.sleep(2_000)
        assertEquals("no automatic send after the restart", deletesBefore, server.deleteRequests())
        return restored
    }

    /** The retry of a restored Q after a commit: a 0-row DELETE the ledger answered 204, observed by the app and saved as S. */
    private fun retryIsAZeroRowDeleteToServerDeleted(death: JSONObject) {
        run.tapText("삭제 다시 시도")
        untilPhase("FIREBASE_DELETED")
        val commits = server.accountDeletes()
        assertEquals(listOf(1 to 0, 0 to 0), commits.map { it.second to it.third })
        assertTrue("the ledger answered the retry 204", server.phases(DELETE).contains(commits[1].first to "response-204"))
        val after = inspect()
        assertEquals("the app observed that 204", 1, points(after).optInt("s106-204"))
        assertEquals("and saved S before going on", 1, points(after).optInt("s106-s-saved"))
        assertEquals(death.getString("op"), after.getString("op"))
    }

    // --- ① drain ---------------------------------------------------------------------------------------------------

    @Test fun aDeathAtTheDrainedPointRestoresEmptyAndSendsNothing() {
        arm("s106-drained")
        startFromSettings()
        relaunchAfterDeath("s106-drained")
        run.node(E5dJourneyPreview.FREE_ROOT_TAG, 30_000)
        until("confirmed empty") { inspect().let { it.getString("destination") == "Empty" && it.getString("snapshot") == "Empty" } }
        SystemClock.sleep(2_000)
        assertFalse("the normal root", shown("계정 삭제 대기 중"))
        assertEquals(0, server.deleteRequests())
        assertTrue(server.sdkAttempts().isEmpty())
        assertEquals(setOf("A", "B"), server.accountRows())
    }

    @Test fun aDeathWhileTheDrainWaitsOnAnUnsettledPostRestoresEmpty() {
        premium()
        holdARegistration()
        arm("s106-drain-waiting")
        startFromSettings(withPremium = false)
        relaunchAfterDeath("s106-drain-waiting")
        server.release.countDown()
        assertTrue("the held POST committed", server.committed.await(10, TimeUnit.SECONDS))
        run.node(E5dJourneyPreview.FREE_ROOT_TAG, 30_000)
        until("confirmed empty") { inspect().let { it.getString("destination") == "Empty" && it.getString("snapshot") == "Empty" } }
        SystemClock.sleep(2_000)
        val answer = inspect()
        assertEquals("no Q in the new PID", 0, points(answer).optInt("s106-q-saved"))
        assertEquals(0, server.deleteRequests())
        assertTrue(server.sdkAttempts().isEmpty())
        assertEquals(setOf("A", "B"), server.accountRows())
        assertEquals("the released POST registered A", FIXTURE_TOKEN, server.deviceOf("A"))
    }

    /** §3 POST before DELETE: the drain waits for the POST; the DELETE then removes what it registered. */
    @Test fun theDrainHoldsQAndTheDeleteUntilTheUnsettledPostSettles() {
        premium()
        holdARegistration()
        startFromSettings(withPremium = false)
        lockShown()
        until("the drain waits") { points().optInt("s106-drain-waiting") > 0 }
        SystemClock.sleep(2_000)
        val waiting = inspect()
        assertEquals("no Q before the POST settles", "Empty", waiting.getString("snapshot"))
        assertEquals(0, points(waiting).optInt("s106-q-saved"))
        assertEquals(0, points(waiting).optInt("s106-drained"))
        assertEquals(0, server.deleteRequests())
        server.release.countDown()
        untilPhase("FIREBASE_DELETED")
        val done = inspect()
        assertEquals("one Q, the reserved operation's", 1, points(done).optInt("s106-q-saved"))
        assertEquals(1, server.accountDeletes().size)
        assertEquals(listOf(POST, DELETE), server.commits().takeLast(2))
        assertEquals(setOf("B"), server.accountRows())
        assertNull("A's device is gone", server.deviceOf("A"))
    }

    /** §3 DELETE before a late POST: a POST whose reply was lost settles the drain; the guard keeps the late commit out. */
    @Test fun aDeleteOrderedBeforeALatePostLeavesNoDeviceForA() {
        premium()
        server.delayPost = true
        server.loseReply = true
        val before = done(FIXTURE_TOKEN)
        s105("token") { putExtra("token", FIXTURE_TOKEN) }
        assertTrue(server.received.await(10, TimeUnit.SECONDS))
        until("the client returned without knowing the commit") { done(FIXTURE_TOKEN) > before }
        startFromSettings(withPremium = false)
        untilPhase("FIREBASE_DELETED")
        server.release.countDown()
        assertTrue(server.committed.await(10, TimeUnit.SECONDS))
        assertEquals(listOf(DELETE, POST), server.commits().takeLast(2))
        assertEquals(setOf("B"), server.accountRows())
        assertNull("the late POST left no device for A", server.deviceOf("A"))
    }

    /** §2/§3 no evidence: an absent ordering endpoint and a failed call each refuse the start; with evidence it proceeds. */
    @Test fun withoutOrderingEvidenceTheStartBeginsAndSendsNothing() {
        for (mode in listOf(S10DeletionFixture.OrderingMode.ABSENT, S10DeletionFixture.OrderingMode.DROP)) {
            server.orderingMode = mode
            startFromSettings()
            until("the start is refused ($mode)") { inspect().optString("notice") == "StartRefused" }
            val refused = inspect()
            assertEquals("Empty", refused.getString("snapshot"))
            assertEquals("no begin", 0, points(refused).optInt("s106-drained"))
            assertEquals(0, points(refused).optInt("s106-q-saved"))
            assertEquals(0, server.deleteRequests())
            assertTrue(server.sdkAttempts().isEmpty())
            assertFalse("not the old settings path", shown("로그인 상태가 아닙니다"))
            restart()
            // The control answers only once the new process's activity is up (S10-7 regression run, DROP iteration: "not-ready"
            // 0.9 s after the restart). Which screen comes up is not this test's concern, so it waits on that readiness through
            // the read-only access reading that premium() also polls.
            until("the restarted process is ready") { runCatching { run.client.ack("access", nonce) }.isSuccess }
        }
        // Positive control: the same start with the ledger's evidence begins and deletes.
        server.orderingMode = S10DeletionFixture.OrderingMode.ANSWER
        startFromSettings()
        untilPhase("FIREBASE_DELETED")
        assertEquals(1, server.accountDeletes().size)
    }

    // --- ② Q -------------------------------------------------------------------------------------------------------

    @Test fun aDeathAfterQIsSavedSendsNothingUntilTheRetry() {
        arm("s106-q-saved")
        startFromSettings()
        val death = relaunchAfterDeath("s106-q-saved")
        assertEquals("REQUESTING_SERVER", death.getString("phase"))
        lockShown()
        val restored = inspect()
        assertEquals("REQUESTING_SERVER", restored.getString("phase"))
        assertEquals(death.getString("op"), restored.getString("op"))
        assertEquals(0, restored.getInt("serverAttempt"))
        SystemClock.sleep(2_000)
        assertEquals("no automatic DELETE after the restart", 0, server.deleteRequests())
        // Without ordering evidence the retry of the restored Q is refused too, before anything is marked or sent. Each refusal
        // starts from a restored Q the coordinator reports as uncertain, so the next StartRefused can only be that retry's.
        for (mode in listOf(S10DeletionFixture.OrderingMode.ABSENT, S10DeletionFixture.OrderingMode.DROP)) {
            if (mode == S10DeletionFixture.OrderingMode.DROP) {
                restart()
                lockShown()
            }
            until("a restored uncertain Q before the $mode retry") {
                inspect().let { it.optString("notice") == "ServerUncertain" && it.optString("phase") == "REQUESTING_SERVER" }
            }
            val before = inspect()
            assertEquals(death.getString("op"), before.getString("op"))
            assertEquals(0, before.getInt("serverAttempt"))
            server.orderingMode = mode
            val asked = server.orderingQueries.get()
            run.tapText("삭제 다시 시도")
            until("the retry is refused ($mode)") {
                server.orderingQueries.get() > asked && inspect().optString("notice") == "StartRefused"
            }
            val refused = inspect()
            assertEquals(death.getString("op"), refused.getString("op"))
            assertEquals(0, refused.getInt("serverAttempt"))
            assertEquals("nothing marked", 0, points(refused).optInt("s106-marked"))
            assertEquals(0, server.deleteRequests())
            assertTrue(server.sdkAttempts().isEmpty())
        }
        server.orderingMode = S10DeletionFixture.OrderingMode.ANSWER
        run.tapText("삭제 다시 시도")
        untilPhase("FIREBASE_DELETED")
        assertEquals("the first DELETE, of the same operation", 1, server.deleteRequests())
        assertEquals(1, server.accountDeletes().size)
        assertEquals(death.getString("op"), inspect().getString("op"))
    }

    @Test fun aDeathAfterQIsSavedCanBeCancelledToTheNormalRoot() {
        arm("s106-q-saved")
        startFromSettings()
        val death = relaunchAfterDeath("s106-q-saved")
        lockShown()
        untilShown("아직 보내지 않았습니다")
        val restored = inspect()
        assertEquals(death.getString("op"), restored.getString("op"))
        assertEquals(0, restored.getInt("serverAttempt"))
        assertEquals(0, server.deleteRequests())
        run.tapText("취소")
        until("confirmed empty") { inspect().let { it.getString("destination") == "Empty" && it.getString("snapshot") == "Empty" } }
        run.node(E5dJourneyPreview.FREE_ROOT_TAG, 30_000)
        assertEquals("the same A", "u1", inspect().optString("identity"))
        // The producer is open again: a new registration of the same A reaches the ledger and commits.
        premium()
        registerA()
        assertTrue(server.phases(POST).any { it.second == "commit" })
        assertEquals(0, server.deleteRequests())
        assertEquals(setOf("A", "B"), server.accountRows())
    }

    @Test fun aDeathAfterTheSendIsMarkedRestoresQWithoutCancelOrAutomaticSend() {
        arm("s106-marked")
        startFromSettings()
        val death = relaunchAfterDeath("s106-marked")
        assertEquals(0, server.deleteRequests())
        restoredUncertainQ(death, deletesBefore = 0)
        run.tapText("삭제 다시 시도")
        untilPhase("FIREBASE_DELETED")
        assertEquals(1, server.accountDeletes().size)
        assertEquals(death.getString("op"), inspect().getString("op"))
    }

    @Test fun aHeldDeletionCancelledBeforeTheDrainSettlesNeverBegins() {
        premium()
        holdARegistration()
        startFromSettings(withPremium = false)
        lockShown()
        until("the drain waits") { points().optInt("s106-drain-waiting") > 0 }
        run.tapText("취소")
        until("confirmed empty") { inspect().getString("destination") == "Empty" }
        server.release.countDown()
        assertTrue("the held POST committed", server.committed.await(10, TimeUnit.SECONDS))
        SystemClock.sleep(2_000)
        val after = inspect()
        assertEquals("Empty", after.getString("snapshot"))
        assertEquals("no begin after the late drain", 0, points(after).optInt("s106-drained"))
        assertEquals(0, points(after).optInt("s106-q-saved"))
        assertEquals(0, server.deleteRequests())
        assertEquals(setOf("A", "B"), server.accountRows())
        assertEquals("the same producer registered A once open", FIXTURE_TOKEN, server.deviceOf("A"))
    }

    // --- ③–⑤ server outcomes -----------------------------------------------------------------------------------------

    private fun failedSendKeepsTheAccount(mode: S10DeletionFixture.DeleteMode, point: String?) {
        premium()
        val token = registerA()
        server.nextDelete = mode
        if (point != null) arm(point)
        startFromSettings(withPremium = false, beforeConfirmation = ::markLock)
        val death = if (point != null) relaunchAfterDeath(point) else null
        // S10-9 L3 scenes 9–10 (design §5): nothing general from the lock's start to the death.
        if (death != null)
            assertEquals("the dying PID sent nothing general while locked", emptyList<String>(), generalTrafficAfterLock(death))
        if (mode == S10DeletionFixture.DeleteMode.HOLD_THEN_503) server.deleteRelease.release()
        if (death == null) {
            lockShown()
            untilShown("결과를 확인하지 못했습니다")
        }
        val first = server.phases(DELETE).first().first
        assertFalse("the failed attempt committed nothing", server.phases(DELETE).contains(first to "commit"))
        assertEquals(setOf("A", "B"), server.accountRows())
        assertEquals("A's device kept", token, server.deviceOf("A"))
        val q = if (death != null) restoredUncertainQ(death, deletesBefore = 1) else inspect()
        // Design §5: and nothing general from the new PID's start to the user's retry.
        if (death != null) assertEquals("nothing general sent while locked", emptyList<String>(), generalTrafficSinceStart())
        run.tapText("삭제 다시 시도")
        untilPhase("FIREBASE_DELETED")
        assertEquals("the retry is the first deletion", listOf(1 to 0), server.accountDeletes().map { it.second to it.third })
        assertNull("A's device is gone", server.deviceOf("A"))
        assertEquals(q.getString("op"), inspect().getString("op"))
    }

    @Test fun aDeathAfterAReadTimeoutKeepsTheAccountAndTheRetryIsTheFirstDeletion() =
        failedSendKeepsTheAccount(S10DeletionFixture.DeleteMode.HOLD_THEN_503, "s106-timeout-observed")

    @Test fun aDeathAfterA5xxKeepsTheAccountAndTheRetryIsTheFirstDeletion() =
        failedSendKeepsTheAccount(S10DeletionFixture.DeleteMode.STATUS_503, "s106-5xx-observed")

    @Test fun aDropBeforeTheCommitKeepsQAndTheRetryIsTheFirstDeletion() =
        failedSendKeepsTheAccount(S10DeletionFixture.DeleteMode.DROP_BEFORE_COMMIT, null)

    /**
     * `/ordered` activation (decision `decision_android_ordered_scope.r1.md` §1, §3-7): a server without SV-G answers the
     * ordered route 404. The app keeps Q and the account; the next PID (an ordinary end and start, not a death under test)
     * restores the same Q and sends nothing. A retry without a session or from another account sends nothing, and neither
     * does the owner's return by itself; the owner's retry is the first deletion, answered 204 and attributed to that send.
     */
    @Test fun aServerWithoutTheOrderedRouteAnswers404AndTheNextPidKeepsQUntilTheOwnersRetry() {
        premium()
        val token = registerA()
        server.nextDelete = S10DeletionFixture.DeleteMode.STATUS_404
        startFromSettings(withPremium = false)
        lockShown()
        // A marked Q shows its wording while the request is still out; the notice says when the 404 was handled.
        until("the app handled the 404") { inspect().optString("notice") == "ServerUncertain" }
        untilShown("결과를 확인하지 못했습니다")
        val q = inspect()
        val firstNonce = nonce
        val first = server.deleteCallers().single().first
        val firstWire = listOf("$DELETE -> external 404")
        assertEquals(listOf(first to firstNonce), server.deleteCallers())
        assertEquals(listOf(first to "received", first to "response-404"), server.phases(DELETE))

        fun assertUnchangedQ(expectedWire: List<String>) {
            val current = inspect()
            assertEquals("REQUESTING_SERVER", current.getString("phase"))
            assertEquals(q.getString("op"), current.getString("op"))
            assertEquals(1, current.getInt("serverAttempt"))
            assertEquals(0, current.getInt("sdkAttempt"))
            assertEquals(0, points(current).optInt("s106-s-saved"))
            assertFalse("no cancel after a marked send", shown("취소"))
            assertEquals(expectedWire, server.accountDeletionWire(run.client.dump(nonce).lines))
            assertEquals(listOf("A"), server.deleteUids())
            assertTrue(server.accountDeletes().isEmpty())
            assertTrue(server.sdkAttempts().isEmpty())
            assertEquals(0, server.callbacks())
            assertEquals(setOf("A", "B"), server.accountRows())
            assertEquals(token, server.deviceOf("A"))
            assertEquals("sentinel", server.deviceOf("B"))
        }

        assertUnchangedQ(firstWire)
        restart()
        val restored = restoredUncertainQ(q, deletesBefore = 1)
        assertNotEquals(q.getInt("pid"), restored.getInt("pid"))
        assertNotEquals(firstNonce, nonce)
        assertUnchangedQ(emptyList())

        s106("auth-signout") { putExtra("uid", "u1") }
        until("no active fence") { inspect().isNull("fenceUid") }
        run.tapText("삭제 다시 시도")
        until("the stale retry requires the owner") { inspect().optString("notice") == "OwnerRequired" }
        assertUnchangedQ(emptyList())

        s106("session") { putExtra("uid", "u2") }
        until("B's fence") { inspect().optString("fenceUid") == "u2" }
        run.tapText("삭제 다시 시도")
        SystemClock.sleep(2_000)
        assertUnchangedQ(emptyList())

        s106("session") { putExtra("uid", "u1") }
        until("A's fence") { inspect().optString("fenceUid") == "u1" }
        SystemClock.sleep(2_000)
        assertUnchangedQ(emptyList())
        run.tapText("삭제 다시 시도")
        untilPhase("FIREBASE_DELETED")
        val (retry, before, after) = server.accountDeletes().single()
        assertEquals(1 to 0, before to after)
        assertEquals(listOf(first to firstNonce, retry to nonce), server.deleteCallers())
        assertEquals(listOf("A", "A"), server.deleteUids())
        assertEquals(listOf("received", "commit", "response-204"),
            server.phases(DELETE).filter { it.first == retry }.map { it.second })
        assertNull("A's device is gone", server.deviceOf("A"))
        assertEquals(setOf("B"), server.accountRows())
        assertEquals("sentinel", server.deviceOf("B"))
        val finished = inspect()
        assertEquals(q.getString("op"), finished.getString("op"))
        assertEquals(2, finished.getInt("serverAttempt"))
        assertEquals(listOf("u1:DELETED"), server.sdkAttempts())
        assertEquals(1, server.callbacks())
        val lines = run.client.dump(nonce).lines
        assertEquals(listOf("$DELETE -> external 204"), server.accountDeletionWire(lines))
        val progress = listOf("s106-204", "s106-s-saved", "s106-sdk-remote-committed")
        assertEquals(progress, E5dJourneyTraffic.parse(lines)
            .filter { it.stream == "s106" && it.text in progress }.map { it.text })
    }

    @Test fun aLostReplyAfterTheCommitKeepsQAndOnlyTheRetrySendsAZeroRowDelete() {
        server.nextDelete = S10DeletionFixture.DeleteMode.COMMIT_THEN_DROP
        arm("s106-reply-lost")
        startFromSettings()
        val death = relaunchAfterDeath("s106-reply-lost")
        lockShown()
        val restored = inspect()
        assertLiteral("S106_LOST_REPLY_UNLOCKED", "REQUESTING_SERVER", restored.optString("phase"))
        assertEquals(death.getString("op"), restored.getString("op"))
        assertTrue(restored.getInt("serverAttempt") > 0)
        assertTrue("no cancel after a possible commit", run.onScreen(By.text("취소")).isEmpty())
        SystemClock.sleep(2_000)
        assertEquals("no automatic retry", 1, server.deleteRequests())
        val first = server.phases(DELETE).first().first
        assertTrue("the first attempt committed and its reply was lost",
            server.phases(DELETE).containsAll(listOf(first to "commit", first to "response-lost")))
        retryIsAZeroRowDeleteToServerDeleted(death)
    }

    @Test fun aDeathAfterA204RestoresQAndTheRetryReachesServerDeletedThroughAZeroRowDelete() {
        arm("s106-204")
        startFromSettings(beforeConfirmation = ::markLock)
        val death = relaunchAfterDeath("s106-204")
        // S10-9 L3 scene 11 (design §5): nothing general from the lock's start to the death, nor in the new PID before the retry.
        assertEquals("the dying PID sent nothing general while locked", emptyList<String>(), generalTrafficAfterLock(death))
        assertEquals("the commit removed A", setOf("B"), server.accountRows())
        restoredUncertainQ(death, deletesBefore = 1)
        assertEquals("nothing general sent while locked", emptyList<String>(), generalTrafficSinceStart())
        retryIsAZeroRowDeleteToServerDeleted(death)
        assertEquals(listOf("u1:DELETED"), server.sdkAttempts())
    }

    @Test fun aNon204SuccessKeepsQAndTheRetryIsAZeroRowDelete() {
        server.nextDelete = S10DeletionFixture.DeleteMode.COMMIT_200
        startFromSettings()
        lockShown()
        untilShown("결과를 확인하지 못했습니다")
        val q = inspect()
        assertEquals("REQUESTING_SERVER", q.getString("phase"))
        assertFalse(shown("취소"))
        assertTrue("the ledger answered 200", server.phases(DELETE).any { it.second == "response-200" })
        run.tapText("삭제 다시 시도")
        untilPhase("FIREBASE_DELETED")
        assertEquals(listOf(1 to 0, 0 to 0), server.accountDeletes().map { it.second to it.third })
        assertEquals(q.getString("op"), inspect().getString("op"))
    }

    // --- ⑥ retirement ------------------------------------------------------------------------------------------------

    @Test fun aDeathBeforeTheReservationResumesTheSameOperationAndReservesOnce() {
        // S10-9 L4 (Astra design r1 A): A's and B's own preferences, seeded before the held answer.
        val seeded = seedPreferences()
        // S10-9 L3 scene 1 (design §2): A's answer held before apply is released here, at S, in the PID that dies.
        val held = heldLoss()
        arm("s106-s-saved")
        startFromAdmittedSettings(seeded)
        val death = relaunchAfterDeath("s106-s-saved")
        assertLossDelivered(held, death, seeded)
        assertEquals("the dying PID sent nothing general while locked", emptyList<String>(), generalTrafficAfterLock(death))
        assertEquals("no reservation returned before the death", 0, points(death).optInt("s106-reserve-returned"))
        assertEquals("no reservation at the death", JSONObject.NULL, death.opt("retirement") ?: JSONObject.NULL)
        // P3i-6c (Sol 6c r1 ⑥): the access file the reservation will read is A's at the death.
        assertEquals("u1", access(death).getString("owner"))
        lockShown()
        // The restoration continues what needs no user: the reservation is made here, once, and resumed (coordinator resume()).
        until("restored S, reserved and resumed") {
            inspect().let { it.optString("phase") == "SERVER_DELETED" && it.optBoolean("reserved") && it.optBoolean("journalReference") }
        }
        val restored = inspect()
        assertEquals(death.getString("op"), restored.getString("op"))
        assertEquals("one reservation in the new PID", 1, points(restored).optInt("s106-s-saved"))
        val record = checkNotNull(obj(restored, "record")).getJSONObject("retirement")
        val input = checkNotNull(obj(restored, "resumeInput")).getJSONObject("retirement")
        assertEquals("the resume was handed the reservation the record carries", epochs(record), epochs(input))
        // The app's own owner reserved from A's epochs in the access file and rotated that file once, to the reserved ones.
        assertEquals("the reservation starts from A's epochs at the death", live(death), epochs(record).take(2))
        assertEquals("the access file rotated to the reserved epochs", epochs(record).drop(2), live(restored))
        assertEquals("still A's access file", "u1", access(restored).getString("owner"))
        assertEquals("one reservation returned in the new PID", 1, points(restored).optInt("s106-reserve-returned"))
        assertPrecursorNotAdopted(held, restored)
        untilShown("계정 삭제 마무리")
        SystemClock.sleep(2_000)
        assertTrue("no SDK call before the finishing CTA", server.sdkAttempts().isEmpty())
        assertEquals("nothing general sent while locked", emptyList<String>(), generalTrafficSinceStart())
        assertSeededBeforeTheFinish(seeded)
        run.tapText("계정 삭제 마무리")
        val after = untilFinalClear()
        assertEquals("still one reservation", 1, points(after).optInt("s106-s-saved"))
        assertEquals("still one returned", 1, points(after).optInt("s106-reserve-returned"))
        // L4 q2: the record is gone once cleared; the D the terminal confirmation was first handed carries its four epochs.
        assertEquals(epochs(record), epochs(firstSeen("confirm").getJSONObject("retirement")))
        assertEquals(epochs(record), epochs(checkNotNull(obj(after, "resumeInput")).getJSONObject("retirement")))
        assertEquals(listOf("u1:DELETED"), server.sdkAttempts())
        assertOnlyTheOwnersPreferencesRemoved(seeded, "scene 1")
    }

    @Test fun aDeathAfterTheReservationResumesTheExistingOneWithoutReservingAgain() {
        // S10-9 L4 (Astra design r1 A): A's and B's own preferences, seeded before the held answer.
        val seeded = seedPreferences()
        // S10-9 L3 scene 2 (design §2): A's answer held before apply is released here, after the reservation, in the dying PID.
        val held = heldLoss()
        arm("s106-reserved")
        startFromAdmittedSettings(seeded)
        val death = relaunchAfterDeath("s106-reserved")
        assertLossDelivered(held, death, seeded)
        assertEquals("the dying PID sent nothing general while locked", emptyList<String>(), generalTrafficAfterLock(death))
        assertEquals("the dying PID's one reservation returned", 1, points(death).optInt("s106-reserve-returned"))
        val reserved = epochs(death.getJSONObject("retirement"))
        // P3i-6c (Sol 6c r1 ⑥): the reservation was made from A's epochs in the access file, not yet rotated at the death.
        assertEquals("u1", access(death).getString("owner"))
        assertEquals("not rotated at the death", reserved.take(2), live(death))
        lockShown()
        // The saved reservation is resumed by the restoration itself; no new one is made.
        until("restored S, resumed") {
            inspect().let { it.optString("phase") == "SERVER_DELETED" && it.optBoolean("reserved") && it.optBoolean("journalReference") }
        }
        val restored = inspect()
        assertEquals(death.getString("op"), restored.getString("op"))
        assertEquals("no new reservation in the new PID", 0, points(restored).optInt("s106-s-saved"))
        assertEquals("the record keeps the reservation's four epochs",
            reserved, epochs(checkNotNull(obj(restored, "record")).getJSONObject("retirement")))
        assertEquals("the resume was handed the same four",
            reserved, epochs(checkNotNull(obj(restored, "resumeInput")).getJSONObject("retirement")))
        assertEquals("the access file rotated to the reserved epochs", reserved.drop(2), live(restored))
        assertEquals("no reservation returned in the new PID", 0, points(restored).optInt("s106-reserve-returned"))
        assertPrecursorNotAdopted(held, restored)
        untilShown("계정 삭제 마무리")
        SystemClock.sleep(2_000)
        assertTrue("no SDK call before the finishing CTA", server.sdkAttempts().isEmpty())
        assertEquals("nothing general sent while locked", emptyList<String>(), generalTrafficSinceStart())
        assertSeededBeforeTheFinish(seeded)
        run.tapText("계정 삭제 마무리")
        val after = untilFinalClear()
        assertEquals("the existing reservation, not a new one", 0, points(after).optInt("s106-s-saved"))
        assertEquals("none returned either", 0, points(after).optInt("s106-reserve-returned"))
        assertEquals("the D the terminal confirmation was first handed keeps the reservation",
            reserved, epochs(firstSeen("confirm").getJSONObject("retirement")))
        assertEquals(listOf("u1:DELETED"), server.sdkAttempts())
        assertOnlyTheOwnersPreferencesRemoved(seeded, "scene 2")
    }

    @Test fun aServerDeletedRecordRestoredWithoutAUserStaysServerDeletedUntilTheOwnerReturns() {
        arm("s106-s-saved", signOutOnDeath = true)
        startFromSettings()
        val death = relaunchAfterDeath("s106-s-saved")
        lockShown()
        // Either outcome ends the wait, so a terminal S is reported by the contract's literal rather than by a timeout.
        until("the restored S is settled") {
            inspect().let { it.optString("notice") == "FirebaseIncomplete" || it.optString("phase") == "FIREBASE_DELETED" }
        }
        val restored = inspect()
        assertLiteral("S106_PRE_SDK_NULL_TERMINAL", "SERVER_DELETED", restored.optString("phase"))
        assertEquals(death.getString("op"), restored.getString("op"))
        assertNull("restored without a user", restored.opt("identity")?.takeUnless { it == JSONObject.NULL })
        // The journey auth seam's own restoration, asked once here (resume()'s S branch does not ask it): none, recorded as such.
        assertEquals("None", s106("restored").getString("restored"))
        assertEquals(listOf("" to false), server.restorations().filter { it.first == nonce }.map { it.second to it.third })
        untilShown("서버 데이터는 삭제되었으나")
        assertTrue("no SDK call without the owner", server.sdkAttempts().isEmpty())
        run.tapText("계정 삭제 마무리")
        run.tapText("Google로 로그인", 20_000)
        until("the owner is back") { inspect().optString("identity") == "u1" }
        run.tapText("계정 삭제 마무리", 20_000)
        untilPhase("FIREBASE_DELETED")
        assertEquals(listOf("u1:DELETED"), server.sdkAttempts())
    }

    // --- ⑦–⑨ the Firebase phase --------------------------------------------------------------------------------------

    @Test fun aDeathAfterTheSdkAttemptIsSavedCallsTheSdkOnceFromTheFinishingCta() {
        arm("s106-f-saved")
        startFromSettings()
        val death = relaunchAfterDeath("s106-f-saved")
        assertEquals("FIREBASE_DELETE_IN_FLIGHT", death.getString("phase"))
        assertTrue("the attempt was saved pending", death.getBoolean("sdkPending"))
        assertTrue("no SDK call before the death", server.sdkAttempts().isEmpty())
        lockShown()
        until("restored F") { inspect().optString("phase") == "FIREBASE_DELETE_IN_FLIGHT" }
        assertEquals(death.getString("op"), inspect().getString("op"))
        untilShown("계정 삭제 마무리")
        SystemClock.sleep(2_000)
        assertTrue(server.sdkAttempts().isEmpty())
        run.tapText("계정 삭제 마무리")
        untilPhase("FIREBASE_DELETED")
        assertEquals(listOf("u1:DELETED"), server.sdkAttempts())
        assertEquals(1, server.deleteRequests())
    }

    @Test fun aDeathAfterAnSdkFailureIsSavedKeepsFAndResumesWithTheSameOwner() {
        s106("answer") { putExtra("sdk", "NETWORK") }
        arm("s106-sdk-failure-saved")
        startFromSettings(beforeConfirmation = ::markLock)
        val death = relaunchAfterDeath("s106-sdk-failure-saved")
        // S10-9 L3 scene 12 (design §5): nothing general from the lock's start to the death.
        assertEquals("the dying PID sent nothing general while locked", emptyList<String>(), generalTrafficAfterLock(death))
        lockShown()
        until("restored F") { inspect().optString("phase") == "FIREBASE_DELETE_IN_FLIGHT" }
        assertEquals(death.getString("op"), inspect().getString("op"))
        untilShown("서버 데이터는 삭제되었으나")
        SystemClock.sleep(2_000)
        assertEquals("no DELETE resent", 1, server.deleteRequests())
        assertEquals(listOf("u1:NETWORK"), server.sdkAttempts())
        s106("answer") { putExtra("sdk", "DELETED") }
        // Read last, right before the CTA the user is allowed to press.
        assertEquals("nothing general sent while locked", emptyList<String>(), generalTrafficSinceStart())
        run.tapText("계정 삭제 마무리")
        untilPhase("FIREBASE_DELETED")
        assertEquals(listOf("u1:NETWORK", "u1:DELETED"), server.sdkAttempts())
        assertEquals(1, server.deleteRequests())
    }

    @Test fun aDeathAfterACancelledReauthenticationKeepsFAndResumesWithTheSameOwner() {
        s106("answer") { putExtra("sdk", "RECENT_LOGIN"); putExtra("reauth", false) }
        startFromSettings()
        until("the RECENT_LOGIN attempt is saved") { points().optInt("s106-sdk-failure-saved") > 0 }
        arm("s106-reauth-cancelled")
        run.tapText("재인증 후 다시 시도")
        val death = relaunchAfterDeath("s106-reauth-cancelled")
        assertEquals("FIREBASE_DELETE_IN_FLIGHT", death.getString("phase"))
        lockShown()
        until("restored F") { inspect().optString("phase") == "FIREBASE_DELETE_IN_FLIGHT" }
        assertEquals(death.getString("op"), inspect().getString("op"))
        untilShown("서버 데이터는 삭제되었으나")
        assertEquals("no DELETE resent", 1, server.deleteRequests())
        assertEquals(listOf("u1:RECENT_LOGIN"), server.sdkAttempts())
        s106("answer") { putExtra("sdk", "DELETED"); putExtra("reauth", true) }
        run.tapText("재인증 후 다시 시도")
        untilPhase("FIREBASE_DELETED")
        assertEquals(listOf("u1:RECENT_LOGIN", "u1:DELETED"), server.sdkAttempts())
        assertEquals(1, server.deleteRequests())
    }

    @Test fun aRemoteSuccessWithoutItsCallbackIsResumedToDeletedByTheNextProcess() {
        // P3i-6c (Sol 6c r1 ⑧): this row finishes the restored D on the app's own owner.
        finishing()
        arm("s106-sdk-remote-committed")
        startFromSettings()
        // The next PID's restoration is held: nothing may be inferred before it completes.
        server.holdRestorations()
        try {
            aHeldRestorationResolvesToDeleted()
        } finally {
            // One release for the test's end, on the lock the registration took; close() takes the same path.
            server.releaseAllRestorations()
        }
    }

    private fun aHeldRestorationResolvesToDeleted() {
        val death = relaunchAfterDeath("s106-sdk-remote-committed")
        val arrived = checkNotNull(server.restoreArrivals.poll(60, TimeUnit.SECONDS)) { "the new PID's restoration never arrived" }
        assertEquals("the new PID's restoration of A is held", nonce to "u1", arrived.caller to arrived.uid)
        val held = inspect()
        assertEquals("still F while restoration is pending", "FIREBASE_DELETE_IN_FLIGHT", held.optString("phase"))
        assertEquals(death.getString("op"), held.getString("op"))
        assertTrue("no restoration completed yet", server.restorations().none { it.first == nonce })
        // Only the observed request is released; the hold stays on for any other.
        arrived.release.countDown()
        // At the death: F with its SDK attempt pending, the last UID A, no external identity change.
        assertEquals("FIREBASE_DELETE_IN_FLIGHT", death.getString("phase"))
        assertTrue(death.getBoolean("sdkPending"))
        assertEquals("u1", death.getString("lastAuthUid"))
        assertFalse(death.getBoolean("externalIdentityChange"))
        assertTrue("the remote deletion committed", server.remoteDeleted("u1"))
        assertEquals("the callback was never delivered", 0, server.callbacks())
        // D is saved by this PID's inference, then finished at once, so the saved D is read from its observation point.
        until("the restored F is settled", 60_000) {
            inspect().let { points(it).optInt("s106-d-saved") > 0 || it.optString("notice") == "OwnerRequired" }
        }
        val answer = inspect()
        assertLiteral("S106_REMOTE_SUCCESS_NOT_RESUMED", "1", points(answer).optInt("s106-d-saved").toString())
        assertEquals("the dead PID's one deletion", 1, server.accountDeletes().size)
        // The new PID's one restoration found the local A gone remotely: restored null.
        assertEquals(listOf(Triple(nonce, "u1", true)), server.restorations().filter { it.first == nonce })
        assertEquals("no second SDK call", listOf("u1:DELETED"), server.sdkAttempts())
        assertNull(answer.opt("identity")?.takeUnless { it == JSONObject.NULL })
        // P3i-6c (design r2 B6_FIVE, §4): the restored D is finished in this PID, before any topic or graph started here — the
        // app's owner confirms all five, the absent owner is signed out once inside the lease, and the record is cleared once.
        until("the final clear", 60_000) { confirmedEmpty() }
        val cleared = inspect()
        assertFiveSettled(cleared)
        assertEquals("one final sign-out", 1, points(cleared).optInt("s106-final-sign-out-entered"))
        assertEquals("one final clear", 1, points(cleared).optInt("s106-finalize-entered"))
        assertEquals("no deferral", 0, points(cleared).optInt("s106-terminal-deferred"))
        // The deleted owner is signed out: the login screen, not the normal root.
        run.waitText(LOGIN_MARKER, 30_000)
    }

    @Test fun aDeathAfterTheSdkReturnedResumesFromTheSavedAttemptToDeleted() {
        arm("s106-sdk-returned")
        startFromSettings()
        val death = relaunchAfterDeath("s106-sdk-returned")
        assertEquals("the callback was delivered", 1, server.callbacks())
        assertEquals("F on disk at the death", "FIREBASE_DELETE_IN_FLIGHT", death.getString("phase"))
        assertTrue(death.getBoolean("sdkPending"))
        until("resumed to D", 60_000) { inspect().optString("phase") == "FIREBASE_DELETED" }
        assertEquals(death.getString("op"), inspect().getString("op"))
        assertEquals("no second SDK call", listOf("u1:DELETED"), server.sdkAttempts())
        assertEquals(1, server.deleteRequests())
    }

    @Test fun aDeathRightAfterTheDeletedRecordIsSavedKeepsTheDeferredLockAndNeverClears() {
        arm("s106-d-saved")
        startFromSettings()
        val death = relaunchAfterDeath("s106-d-saved")
        assertEquals("D at the death", "FIREBASE_DELETED", death.getString("phase"))
        // Either outcome ends the wait, so a clear is reported by the contract's literal rather than by a timeout.
        until("the restored D is settled") {
            inspect().let { points(it).optInt("s106-terminal-deferred") > 0 || it.getString("snapshot") == "Empty" }
        }
        val answer = inspect()
        assertLiteral("S106_DEFERRED_RECORD_CLEARED", "FIREBASE_DELETED", answer.optString("phase"))
        assertEquals("the same D", death.getString("op"), answer.getString("op"))
        assertEquals(death.getLong("revision"), answer.getLong("revision"))
        lockShown()
        assertEquals("Active", answer.getString("destination"))
        assertEquals(0, points(answer).optInt("s106-finalize-entered"))
        assertEquals(1, server.accountDeletes().size)
        assertEquals(listOf("u1:DELETED"), server.sdkAttempts())
    }

    @Test fun disabledKeepsTheFirebasePhaseAndTheSameUsersNotFoundReachesDeleted() {
        s106("answer") { putExtra("sdk", "DISABLED") }
        startFromSettings()
        // Either saved result ends the wait, so a DISABLED taken as deleted is reported by the contract's literal.
        until("the DISABLED attempt is saved") {
            points().let { it.optInt("s106-sdk-failure-saved") > 0 || it.optInt("s106-d-saved") > 0 }
        }
        assertLiteral("S106_DISABLED_TERMINAL", "FIREBASE_DELETE_IN_FLIGHT", inspect().optString("phase"))
        s106("answer") { putExtra("sdk", "USER_NOT_FOUND") }
        run.tapText("계정 삭제 마무리")
        untilPhase("FIREBASE_DELETED")
        assertEquals(listOf("u1:DISABLED", "u1:USER_NOT_FOUND"), server.sdkAttempts())
        assertEquals(1, server.accountDeletes().size)
    }

    @Test fun anSdkTokenExpiryKeepsFUntilTheSameOwnerFinishes() {
        s106("answer") { putExtra("sdk", "TOKEN_EXPIRED") }
        startFromSettings()
        until("the TOKEN_EXPIRED attempt is saved") { points().optInt("s106-sdk-failure-saved") > 0 }
        assertEquals("FIREBASE_DELETE_IN_FLIGHT", inspect().getString("phase"))
        untilShown("서버 데이터는 삭제되었으나")
        s106("answer") { putExtra("sdk", "DELETED") }
        run.tapText("계정 삭제 마무리")
        untilPhase("FIREBASE_DELETED")
        assertEquals(listOf("u1:TOKEN_EXPIRED", "u1:DELETED"), server.sdkAttempts())
    }

    // --- ⑩ the deferred D --------------------------------------------------------------------------------------------

    @Test fun settingsConfirmationRunsOnceToTheDeferredDeletedRecord() {
        startFromSettings {
            // The second dialog's title (waitText matches by containment, so "삭제" alone would match the row behind it).
            run.waitText("정말 삭제하시겠습니까?")
            assertTrue(server.accountDeletionWire(run.client.dump(nonce).lines).isEmpty())
        }
        lockShown()
        untilPhase("FIREBASE_DELETED")
        until("the deferred clear is reached") { points().optInt("s106-terminal-deferred") > 0 }
        val answer = inspect()
        assertEquals("Active", answer.getString("destination"))
        val (attempt, before, after) = server.accountDeletes().single()
        assertEquals(1 to 0, before to after)
        assertEquals(listOf("A"), server.deleteUids())
        assertEquals(listOf(attempt to nonce), server.deleteCallers())
        assertEquals(listOf(attempt to "received", attempt to "commit", attempt to "response-204"), server.phases(DELETE))
        assertEquals(listOf("$DELETE -> external 204"), server.accountDeletionWire(run.client.dump(nonce).lines))
        assertEquals(listOf("u1:DELETED"), server.sdkAttempts())
        assertEquals("no finalizer sign-out", 0, points(answer).optInt("s106-final-sign-out-entered"))
        assertEquals("no final clear", 0, points(answer).optInt("s106-finalize-entered"))
        assertEquals("B is intact", setOf("B"), server.accountRows())
    }

    /**
     * P3i-6c (design r2 B6_FIVE): with no obligation held, the same confirmation finishes the deletion on the app's own owner —
     * the five settled, one final sign-out, one clear, the normal root back, B intact. Then the same account signs in again and
     * writes, and so does another one: the finalized release ended the deletion's writer closures (D5).
     */
    @Test fun settingsConfirmationFinishesTheDeletionOnceAndALaterSessionWrites() {
        finishing()
        startFromSettings()
        // The deletion runs on to its final clear, so the lock screen may already be gone when it is looked for: not waited.
        until("the final clear") { confirmedEmpty() }
        val answer = inspect()
        assertEquals(1, points(answer).optInt("s106-d-saved"))
        assertFiveSettled(answer)
        assertEquals("one final sign-out", 1, points(answer).optInt("s106-final-sign-out-entered"))
        assertEquals("one final clear", 1, points(answer).optInt("s106-finalize-entered"))
        assertEquals("no deferral", 0, points(answer).optInt("s106-terminal-deferred"))
        assertEquals(1, server.accountDeletes().size)
        assertEquals(listOf("u1:DELETED"), server.sdkAttempts())
        assertEquals("B is intact", setOf("B"), server.accountRows())
        run.waitText(LOGIN_MARKER, 30_000)
        for ((uid, hidden) in listOf("u1" to "kb", "u2" to "hana")) {
            s106("session") { putExtra("uid", uid) }
            until("$uid signed in") { inspect().optString("fenceUid") == uid }
            assertTrue("$uid's write was admitted", writePref(uid, hidden))
            assertEquals("$uid's write landed", uid to hidden, inspect().let { it.optString("prefsUid") to it.optString("prefsHidden") })
        }
    }

    /**
     * S10-9 P-7b (`R4c/S10/s10_9/p7_design.claude.r3.md`): A and B each write their own values through the app's stores and
     * writer lifetimes, then A writes the free series again. A's deletion from the free settings (the premium bank section would
     * read A's bank choice and so remove B's) settles all five, and each store then holds exactly what it held at the
     * confirmation less the names A owned then: A's free series and A's names beside B's go, B's names and B's rate-row and bank
     * choices stay.
     */
    @Test fun aDeletionRemovesOnlyItsOwnersPreferencesAndKeepsAnotherAccounts() {
        finishing()
        val owners = P7PreferenceOwners()
        owners.writeInOrder({ action, args -> s106(action, args) }) { label, predicate -> until(label, predicate = predicate) }
        var confirmed: Map<String, Map<String, String>> = emptyMap()
        startFromFreeSettings {
            run.waitText("정말 삭제하시겠습니까?")
            confirmed = P7PreferenceOwners.files(s106("p7-files").getJSONObject("p7Files"))
        }
        owners.assertAsWritten("at the confirmation", confirmed)
        owners.assertBothPresent("at the confirmation", confirmed, P7PreferenceOwners.A, P7PreferenceOwners.B,
            sideBySide = setOf(P7PreferenceOwners.GRAPH, P7PreferenceOwners.OTHER, P7PreferenceOwners.FREE_TAB),
            otherFile = P7PreferenceOwners.OTHER, ownerTargets = setOf("source"), otherTargets = setOf("source", "rate-row", "bank"))
        // The deletion runs on to its final clear, so the lock screen may already be gone when it is looked for: not waited.
        until("the final clear") { confirmedEmpty() }
        val answer = inspect()
        assertFiveSettled(answer)
        assertEquals("one final clear", 1, points(answer).optInt("s106-finalize-entered"))
        assertEquals(1, server.accountDeletes().size)
        assertEquals(listOf("A"), server.deleteUids())
        assertEquals(listOf("u1:DELETED"), server.sdkAttempts())
        val after = P7PreferenceOwners.files(s106("p7-files").getJSONObject("p7Files"))
        val owned = confirmed.mapValues { (file, values) -> owners.owned(P7PreferenceOwners.A, file, values) }
        Log.i("S106P7", "P-7b at the confirmation: $confirmed; A's names then: $owned; after the final clear: $after")
        val expected = confirmed.mapValues { (file, values) -> values - owned.getValue(file) }
        assertEquals("each store holds what it held at the confirmation less A's names then", expected, after)
    }

    /**
     * P3i-6c Q1 (Sol commit r1 F1, plan r1 §3): a preference write that starts before the first deletion read waits for that
     * read without entering its edit, and once the read reflects its owner's own record the write is refused, still without
     * entering it. The write runs off the provider's command lock, so the command that ends the read is still taken.
     */
    @Test fun aWriteBeforeTheFirstDeletionReadWaitsAndTheRecordsOwnerIsRefused() {
        val before = inspect()
        assertEquals("premise: u1 is signed in", "u1", before.optString("fenceUid"))
        val hiddenBefore = before.optString("prefsHidden")
        // u1's Q, written by the app's own record store.
        s105("seed-q")
        s105("pause-next")
        restart()
        until("the first deletion read is parked") { s105("inspect").optInt("read-waiting") == 1 }
        assertEquals("premise: the read has not been reflected", "Reading", s105("inspect").getString("destination"))
        assertEquals("premise: the same owner's fence", "u1", inspect().optString("fenceUid"))
        s106("pref-start") { putExtra("uid", "u1"); putExtra("hidden", "kb") }
        // The write ran on the command's own thread until it first suspended. Before the read the writer admits every uid, so a
        // write that did not wait for the read would already be inside its edit.
        inspect().let {
            assertTrue("S106_WRITE_BEFORE_READ: the write waits for the first deletion read", it.getBoolean("prefPending"))
            assertFalse("S106_WRITE_BEFORE_READ: its edit has not begun", it.getBoolean("prefEditEntered"))
        }
        s105("resume")
        until("the read reflects u1's record") { s105("inspect").getString("destination") == "Active" }
        var joined = JSONObject()
        until("the write is answered") { s106("pref-joined").also { joined = it }.getBoolean("done") }
        assertFalse("the record's owner is refused after the read", joined.getBoolean("written"))
        val after = inspect()
        assertFalse("the refused write never entered its edit", after.getBoolean("prefEditEntered"))
        assertEquals("u1's preference is unchanged", hiddenBefore, after.optString("prefsHidden"))
    }

    /**
     * P3i-6c B6_FIVE negatives on the app's own owner and storage (Sol commit r1 F2, plan r1 §1, §2, §4). A held D's next PIDs
     * are kept by the app's own failures alone, each repaired in turn on the same D:
     * - N2: an unregistered key in the push preferences makes the push purge fail, so the record's original row is not removed
     *   and the owner confirms nothing;
     * - N1: a push registration ledger that exists but holds nothing makes the push obligation FAILED while the other four
     *   settle, and the cache obligation removes a key no cutover owns from disk;
     * - repaired, the next PID settles all five and finishes once.
     */
    @Test fun theAppsOwnFailuresKeepTheDeletedRecordUntilEachIsRepaired() {
        startFromSettings()
        lockShown()
        untilPhase("FIREBASE_DELETED")
        val held = deferredWithConfirmation("the held D's deferral")
        val op = held.getString("op")
        val revision = held.getLong("revision")
        // From here no obligation is reported unfinished: only the app's own failures keep the D.
        finishing()
        assertEquals("premise: no push key yet", listOf(false, false), pushPrefsDisk(held))
        s106("push-prefs-probe")
        assertEquals("premise: the key is on disk, without a recovery copy", listOf(true, false), pushPrefsDisk(inspect()))
        restart()
        lockShown()
        val n2 = deferredWithConfirmation("N2's deferral")
        assertEquals("FIREBASE_DELETED", n2.getString("phase"))
        assertEquals("the same D", op, n2.getString("op"))
        assertEquals(revision, n2.getLong("revision"))
        assertEquals("Active", n2.getString("destination"))
        assertEquals("B6_FIVE_N2: the owner's executed confirmation is empty", 0,
            checkNotNull(obj(n2, "obligations")).getJSONObject("owner").length())
        assertEquals("B6_FIVE_N2: the record's original row stays journalled", true, n2.opt("originalRow"))
        assertEquals("the key is still on disk, without a recovery copy", listOf(true, false), pushPrefsDisk(n2))
        assertEquals("no final sign-out", 0, points(n2).optInt("s106-final-sign-out-entered"))
        assertEquals("no final clear", 0, points(n2).optInt("s106-finalize-entered"))
        // This PID's pass has ended. N1 and the cache key are injected first, then N2 is repaired.
        s106("break-push-ledger")
        s106("plant-cache-probe")
        s106("push-prefs-unprobe")
        val boundary = inspect()
        assertEquals("premise: the ledger file holds nothing", true to 0L,
            checkNotNull(obj(boundary, "pushLedger")).let { it.getBoolean("exists") to it.getLong("size") })
        assertTrue("premise: the unowned cache key is on disk", boundary.getBoolean("cacheProbe"))
        assertEquals("premise: the push key is gone", listOf(false, false), pushPrefsDisk(boundary))
        assertEquals("premise: still the same D", op, boundary.getString("op"))
        restart()
        lockShown()
        val n1 = deferredWithConfirmation("N1's deferral")
        assertEquals("FIREBASE_DELETED", n1.getString("phase"))
        assertEquals("the same D", op, n1.getString("op"))
        assertEquals(revision, n1.getLong("revision"))
        assertEquals("Active", n1.getString("destination"))
        assertEquals("the record's original row was settled out", false, n1.opt("originalRow"))
        val owner = checkNotNull(obj(n1, "obligations")).getJSONObject("owner")
        assertEquals("B6_FIVE_N1: the push obligation failed on the ledger: $owner", "FAILED", owner.optString("push"))
        // Sol commit r2 §3: the cache remainder answers DONE or PENDING (CacheService.removeUnowned), so DONE is pinned; ABSENT
        // would be a remainder that reports nothing to do after removing the planted key.
        assertEquals("B6_FIVE cache: the remainder was settled", "DONE", owner.optString("cache"))
        for (name in listOf("user-purge", "capability-purge", "rc"))
            assertTrue("$name settled: $owner", owner.optString(name) in setOf("DONE", "ABSENT"))
        assertFalse("B6_FIVE cache: the unowned key was removed from disk", n1.getBoolean("cacheProbe"))
        assertEquals("no final sign-out", 0, points(n1).optInt("s106-final-sign-out-entered"))
        assertEquals("no final clear", 0, points(n1).optInt("s106-finalize-entered"))
        s106("repair-push-ledger")
        restart()
        until("the final clear", 60_000) { confirmedEmpty() }
        val done = inspect()
        assertFiveSettled(done)
        assertEquals("one final sign-out", 1, points(done).optInt("s106-final-sign-out-entered"))
        assertEquals("one final clear", 1, points(done).optInt("s106-finalize-entered"))
        assertEquals(1, server.accountDeletes().size)
        assertEquals("B is intact", setOf("B"), server.accountRows())
        run.waitText(LOGIN_MARKER, 30_000)
    }

    @Test fun theDeferredDeletedRecordKeepsTheAppsOwnPurgeJournalByteForByteAcrossTheDeath() {
        // Positive control in this normal PID: the root and the free service are counted where they run.
        until("the normal root and free service run", 30_000) {
            s105("inspect").let { it.optInt("normal-root") > 0 && it.optInt("free-start") > 0 }
        }
        // The free Root's own tag seen in this test before the negative check below can mean anything.
        run.node(E5dJourneyPreview.FREE_ROOT_TAG, 30_000)
        s106("seed-journal")
        val seeded = journal()
        assertTrue("premise: the real store journalled the seeded rows", seeded.optBoolean("present") && seeded.getInt("rows") >= 2)
        assertEquals("premise: distinct rows", seeded.getInt("rows"), seeded.getInt("distinct"))
        val entries = seeded.getJSONArray("entries")
        val n = entries.length()
        assertEquals("the seeded USER row, unfinished", listOf(true, "USER"),
            entries.getJSONObject(n - 2).let { listOf(it.getBoolean("owed"), it.getString("scopes")) })
        assertEquals("the seeded CAPABILITY row, unfinished", listOf(true, "CAPABILITY"),
            entries.getJSONObject(n - 1).let { listOf(it.getBoolean("owed"), it.getString("scopes")) })
        // The seeded rows are owed and their settlement is held, so the app does not admit this owner to premium (P3i-6b): the
        // deletion starts from the free settings, where such an owner reaches it.
        startFromFreeSettings()
        untilPhase("FIREBASE_DELETED")
        until("the first deferral") { points().optInt("s106-terminal-deferred") > 0 }
        // The SDK's sign-out is the access owner's own teardown and may journal its rows; wait until the journal is still.
        var last = journal().optString("sha256")
        var still = 0
        until("the journal has settled") {
            SystemClock.sleep(1_000)
            val now = journal().optString("sha256")
            still = if (now == last) still + 1 else 0
            last = now
            still >= 3
        }
        val before = inspect()
        val beforeJournal = journal(before)
        // P3i-6c (Sol 6c r1 ⑩): on disk, the deletion's own owner reserved, rotated its row in and settled it out under the
        // terminal confirmation; the seeded rows, an obligation of A's that only the held ordinary pass settles, are untouched.
        assertTrue("reserved and rotated", before.getBoolean("reserved") && before.getBoolean("journalReference"))
        assertEquals("the record's own row was settled out", false, before.opt("originalRow"))
        assertTrue("the seeded rows are still there", beforeJournal.getString("raw").contains(seeded.getString("raw")))
        // The next PID restores this D and finalizes it again; it dies at the deferral (no adopt: it is meant to die).
        arm("s106-terminal-deferred")
        preview.endProcess()
        run.launch()
        val death = relaunchAfterDeath("s106-terminal-deferred", diesInNextPid = true)
        val atDeath = journal(death)
        for (stage in listOf(atDeath to "at the death", journal() to "after the restart")) {
            val (seen, label) = stage
            assertEquals("journal present $label", true, seen.getBoolean("present"))
            assertEquals("journal bytes $label", beforeJournal.getString("raw"), seen.getString("raw"))
            assertEquals("journal SHA-256 $label", beforeJournal.getString("sha256"), seen.getString("sha256"))
            assertEquals("journal rows $label", beforeJournal.getInt("rows"), seen.getInt("rows"))
        }
        assertEquals("FIREBASE_DELETED", death.getString("phase"))
        assertEquals("the same D at the death", before.getString("op"), death.getString("op"))
        assertEquals(before.getLong("revision"), death.getLong("revision"))
        lockShown()
        // The observation point runs before the coordinator sets its notice: wait for a snapshot that has both.
        var after = JSONObject()
        until("the next PID's deferral and its notice") {
            inspect().also { after = it }.let { points(it).optInt("s106-terminal-deferred") > 0 && it.optString("notice") == "CleanupPending" }
        }
        assertEquals("FIREBASE_DELETED", after.getString("phase"))
        assertEquals("the same D after the restart", before.getString("op"), after.getString("op"))
        assertEquals(before.getLong("revision"), after.getLong("revision"))
        assertEquals("Active", after.getString("destination"))
        assertEquals("the deferred clear, not a completion", "CleanupPending", after.optString("notice"))
        untilShown("계정 삭제를 마무리하고 있습니다")
        assertTrue("no normal root", run.absent(E5dJourneyPreview.FREE_ROOT_TAG))
        assertEquals("no final sign-out", 0, points(after).optInt("s106-final-sign-out-entered"))
        assertEquals("no final clear", 0, points(after).optInt("s106-finalize-entered"))
        val journalAfter = journal(after)
        assertEquals("the journal's bytes", beforeJournal.getString("raw"), journalAfter.getString("raw"))
        assertEquals(beforeJournal.getString("sha256"), journalAfter.getString("sha256"))
        val counts = s105("inspect")
        assertEquals("no normal root entered", 0, counts.optInt("normal-root"))
        assertEquals("no free service started", 0, counts.optInt("free-start"))
    }

    // --- S10-9 L3: the rotation, its attribution, the terminal obligations (`l3_design.astra.r1.from_log.md`) ---------------

    /** The push registration ledger's entries (`uid:state`, id order), from inspect's text or a death report's array. */
    private fun ledgerEntries(answer: JSONObject): List<String> {
        val value = answer.get("pushLedgerEntries")
        val array = value as? org.json.JSONArray ?: value.toString().let {
            check(it.startsWith("[")) { "the push ledger did not read: $it" }
            org.json.JSONArray(it)
        }
        return List(array.length()) { array.getString(it) }
    }

    private fun sha256(text: String) = java.security.MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8))
        .joinToString("") { "%02x".format(it) }

    /** Nonempty journal rows whose SHA-256 differs from the deletion's reference ([attributed]), in stored order. */
    private fun otherRows(journal: JSONObject, attributed: String) =
        journal.getString("raw").split('\n').filter { it.isNotEmpty() && sha256(it) != attributed }

    /**
     * Scene 4: [rows] start with [kept] byte for byte and in order. Each later row must be in [allowed]: a single-axis UNKNOWN
     * row for an epoch a seed row retired for A on that axis. Its owner, epochs and scopes must be absent as a tuple from all
     * earlier rows, matching the exact-obligation check in `RetiredNamespaceSettlementTransition.buildCandidate`.
     */
    private fun assertKeptRows(label: String, kept: List<String>, allowed: Set<String>, rows: List<String>) {
        assertEquals("$label: the kept rows' bytes and order in $rows", kept, rows.take(kept.size))
        val obligations = kept.map { it.split('|').take(4).joinToString("|") }.toMutableSet()
        for (row in rows.drop(kept.size)) {
            assertTrue("$label: one new settlement row for A's previously retired axis: $row",
                row in allowed && obligations.add(row.substringBeforeLast('|')))
        }
    }

    /**
     * Each stored journal row's SHA-256, in order: a record's reference is its row's. A journal key removed with its last row
     * has none; any other absence (an unreadable value, no access file) fails.
     */
    private fun rowHashes(journal: JSONObject): List<String> {
        if (!journal.getBoolean("present")) {
            assertEquals("the journal key is absent: $journal", "Absent", journal.getString("kind"))
            return emptyList()
        }
        val hashes = journal.getJSONArray("rowHashes")
        return List(hashes.length()) { hashes.getString(it) }
    }

    /** A record's reference, or null. */
    private fun reference(record: JSONObject): String? = record.opt("reference")?.takeUnless { it == JSONObject.NULL }?.toString()

    /**
     * Design §5: what a locked PID may not send — any API call but the deletion's own DELETE, or a WebSocket opened, subscribed
     * or sent on. A socket's closing lines and keep-alive are allowed.
     */
    private fun generalTraffic(lines: List<E5dJourneyTraffic.Line>): List<String> = lines.mapNotNull { line ->
        val (_, protocol, text) = line.text.split(' ', limit = 3)
        val forbidden = when (protocol) {
            "http" -> text !in DELETION_WIRE
            "ws" -> LOCKED_WS_FORBIDDEN.matches(text)
            else -> error("unknown wire protocol: ${line.text}")
        }
        if (forbidden) "$protocol $text" else null
    }

    /**
     * The `s106-wire` lines after sequence [from]. Each carries the gate destination sampled when the line was recorded.
     */
    private fun wireLines(lines: List<String>, from: Int) =
        E5dJourneyTraffic.parse(lines).filter { it.stream == "s106-wire" && it.sequence > from }

    /** Design §5: this PID's record from its start; called before the user's own action in a locked PID. */
    private fun generalTrafficSinceStart() = generalTraffic(wireLines(run.client.dump(nonce).lines, 0))

    /**
     * Design §5: checks the dead PID's wire lines after [lockMark]. The first non-Empty `s106-gate` line after the mark is
     * required. A wire line counts if its sampled destination is non-Empty or its sequence follows that gate line.
     */
    private fun generalTrafficAfterLock(death: JSONObject): List<String> {
        check(lockMark > 0) { "the lock's start was not marked" }
        assertFalse("the dying PID's record overflowed", death.getBoolean("trafficOverflowed"))
        val traffic = death.getJSONArray("traffic").let { a -> List(a.length()) { a.getString(it) } }
        val locked = checkNotNull(E5dJourneyTraffic.parse(traffic)
            .firstOrNull { it.stream == "s106-gate" && it.sequence > lockMark && !it.text.startsWith("Empty ") }) {
            "the dying PID's gate did not leave Empty after the mark $lockMark: $traffic"
        }
        return generalTraffic(wireLines(traffic, lockMark).filter {
            it.sequence > locked.sequence || !it.text.startsWith("Empty ")
        })
    }

    /** Design §5: a record mark before the confirming tap; the dying PID's lock is read from the gate's first move after it. */
    private fun markLock() {
        lockMark = preview.phase(nonce, "s106-lock")
    }

    /** Design §2 (scenes 1–2): A's held answer and the other cause's row that retired the namespace it started in. */
    private class HeldLoss(val order: Long, val precursorRow: String)

    /**
     * Design §2: A is admitted to premium, an entitlement query of A's is started on its own worker and held once its answer is
     * classified StableInactive, then another cause's rotation is written through the real store with settlement held.
     */
    private fun heldLoss(): HeldLoss {
        premium()
        run.client.ack("answer", nonce) { putExtra("arg", "free") }
        s106("loss-hold")
        var held = JSONObject()
        until("A's answer is held before apply") { obj(inspect().also { held = it }, "loss")?.optBoolean("held") == true }
        val loss = checkNotNull(obj(held, "loss"))
        assertEquals("the held answer is classified StableInactive: $loss", "StableInactive", loss.optString("outcome"))
        assertEquals("A's own answer", "u1", loss.getString("uid"))
        assertTrue("A's auth generation was recorded: $loss", loss.getLong("authGeneration") >= 0)
        assertTrue("held before any apply: $loss", loss.getJSONArray("applied").length() == 0)
        // The fence the query started under (design §2.2): A's namespace.
        val start = checkNotNull(obj(loss, "epochsAtHold"))
        assertEquals("the held query started in A's namespace: $start", "u1", start.getString("owner"))
        val before = journal().optString("raw").split('\n').filter { it.isNotEmpty() }
        s106("seed-revoke")
        val after = journal().optString("raw").split('\n').filter { it.isNotEmpty() }
        val added = after.filter { it !in before }
        assertEquals("premise: the rotation wrote one row: $added", 1, added.size)
        // The seeded row (`uid|beforeUser|beforeCapability|scopes|cause`) retired exactly the user epoch the query started in.
        val seededFields = added.single().split('|')
        assertEquals("premise: the rotation is A's: ${added.single()}", "u1", seededFields[0])
        assertEquals("premise: the rotation is the other cause's: ${added.single()}", "PREMIUM_REVOKE", seededFields[4])
        assertEquals("premise: the rotation retired the held query's start epoch: ${added.single()}",
            start.getString("user"), seededFields[1])
        assertNotEquals("premise: the rotation moved the access file past the held query's start",
            start.getString("user"), access(inspect()).getString("user"))
        return HeldLoss(loss.getLong("order"), added.single())
    }

    /** Design §2: the held answer was released by this death and reached apply in the same PID before the ACK. */
    private fun assertLossDelivered(held: HeldLoss, death: JSONObject, seeded: Seeded) {
        val loss = checkNotNull(obj(death, "loss")) { "no held answer in the death report" }
        assertEquals("the held query: $loss", held.order, loss.getLong("order"))
        assertTrue("released by the armed death: $loss", loss.getBoolean("released"))
        val applied = loss.getJSONArray("applied").let { a -> List(a.length()) { a.getLong(it) } }
        assertTrue("the same order reached apply: $loss", held.order in applied)
        assertTrue("the worker's query returned before the ACK: $loss", loss.getBoolean("workerReturned"))
        // Design §2: the stale answer changed neither the access file nor the journal (its namespace had retired).
        val before = checkNotNull(obj(loss, "beforeRelease")) { "no state before the release: $loss" }
        val after = checkNotNull(obj(loss, "afterRelease")) { "no state after the release: $loss" }
        assertEquals("the access file across the release", access(before).toString(), access(after).toString())
        assertEquals("the journal across the release", journal(before).toString(), journal(after).toString())
        // S10-9 L4 (Astra design r1 A, (i)): each preference store as seeded, just before the release and after the return.
        assertEquals("each store as seeded just before the release", seeded.files, P7PreferenceOwners.files(checkNotNull(obj(before, "p7Files"))))
        assertEquals("each store as seeded after the worker returned", seeded.files, P7PreferenceOwners.files(checkNotNull(obj(after, "p7Files"))))
    }

    /** S10-9 L4 (Astra design r1 A): the preferences A and B wrote, who last wrote each name, and the four files then. */
    private class Seeded(val owners: P7PreferenceOwners, val files: Map<String, Map<String, String>>)

    private fun p7Files() = P7PreferenceOwners.files(s106("p7-files").getJSONObject("p7Files"))

    /**
     * S10-9 L4 (Astra design r1 A): A's, B's, then A's own values through the app's stores, A the bank choice's last owner (the
     * premium settings' bank section reads A's choice, and a read for another owner clears it). A owns names in all four stores
     * and B in three; in the user's other choices A's are its source and bank, B's its source and rate rows.
     */
    private fun seedPreferences(): Seeded {
        val owners = P7PreferenceOwners()
        owners.writeInOrder({ action, args -> s106(action, args) }, bankLast = true) { label, predicate -> until(label, predicate = predicate) }
        val files = p7Files()
        owners.assertAsWritten("as seeded", files)
        owners.assertBothPresent("as seeded", files, P7PreferenceOwners.A, P7PreferenceOwners.B,
            sideBySide = setOf(P7PreferenceOwners.GRAPH, P7PreferenceOwners.OTHER, P7PreferenceOwners.FREE_TAB),
            otherFile = P7PreferenceOwners.OTHER, ownerTargets = setOf("source", "bank"), otherTargets = setOf("source", "rate-row"))
        return Seeded(owners, files)
    }

    /**
     * S10-9 L4 (Astra design r1 A, (ii) and q2): in the restored PID, before the finishing CTA, each store is still as seeded;
     * then this run finishes its deletion (set here, not earlier, so the D is not cleared before the scene has read it).
     */
    private fun assertSeededBeforeTheFinish(seeded: Seeded) {
        assertEquals("each store as seeded just before the finishing CTA", seeded.files, p7Files())
        finishing()
    }

    /** S10-9 L4 (Astra design r1 q2): one D saved in this PID, then the one final clear with all five settled. */
    private fun untilFinalClear(): JSONObject {
        var answer = JSONObject()
        until("the final clear") { confirmedEmpty(inspect().also { answer = it }) }
        assertEquals("one D saved in this PID", 1, points(answer).optInt("s106-d-saved"))
        assertEquals("one final clear", 1, points(answer).optInt("s106-finalize-entered"))
        assertFiveSettled(answer)
        assertEquals(1, server.accountDeletes().size)
        assertEquals(listOf("A"), server.deleteUids())
        return answer
    }

    /** S10-9 L4 (Astra design r1 A, (iii)): after the final clear each store holds what was seeded less A's names. */
    private fun assertOnlyTheOwnersPreferencesRemoved(seeded: Seeded, label: String) {
        val after = p7Files()
        val owned = seeded.files.mapValues { (file, values) -> seeded.owners.owned(P7PreferenceOwners.A, file, values) }
        Log.i("S106L4", "$label pid=${inspect().getInt("pid")} nonce=$nonce seeded: ${seeded.files}; A's names: $owned; after the final clear: $after")
        assertEquals("each store holds what was seeded less A's names", seeded.files.mapValues { (file, values) -> values - owned.getValue(file) }, after)
    }

    /** Design §2: the other cause's row is not the deletion's reference (hashed as the app hashes a referenced row). */
    private fun assertPrecursorNotAdopted(held: HeldLoss, answer: JSONObject) {
        val record = checkNotNull(obj(answer, "record"))
        val hash = java.security.MessageDigest.getInstance("SHA-256").digest(held.precursorRow.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
        val attributed = checkNotNull(reference(record)) { "the deletion attributed no row" }
        assertNotEquals("the other cause's row is not the deletion's reference", hash, attributed)
        assertTrue("the reference names a row of the journal", attributed in rowHashes(journal(answer)))
    }

    /**
     * Design §2: the deletion starts from whichever settings the app admits A to after the other cause's rotation. S10-9 L4
     * (Astra design r1 A, (0)): at the confirmation each store is still as seeded; a difference here is a failure to prepare the
     * input, never taken up by reading the expectation again.
     */
    private fun startFromAdmittedSettings(seeded: Seeded) {
        val confirmation = {
            run.waitText("정말 삭제하시겠습니까?")
            assertEquals("input: each store as seeded at the confirmation", seeded.files, p7Files())
            markLock()
        }
        val premiumNow = run.client.ack("access", nonce).getJSONObject("ownedAfter").getString("state") == "PremiumConfirmed"
        if (premiumNow) startFromSettings(withPremium = false, beforeConfirmation = confirmation)
        else startFromFreeSettings(beforeConfirmation = confirmation)
    }

    /** The first record this PID (by its nonce) handed to [kind]'s port, as the ledger stored it before the port acted. */
    private fun firstSeen(kind: String): JSONObject = firstSeenReport(kind).getJSONObject("record")

    /** The whole of that first report: the record with the journal and push ledger as they stood when it was handed. */
    private fun firstSeenReport(kind: String): JSONObject =
        checkNotNull(server.seen(kind).firstOrNull { it.getString("nonce") == nonce }) { "this PID handed no record to $kind" }

    /**
     * Scene 3 (design §1, §4): the death right after this PID's transaction wrote the reservation's rotation, before its row is
     * attributed. The next PID takes up the same reservation without writing it again and attributes the row the dead PID
     * appended, once.
     */
    @Test fun aDeathAfterTheRotationIsWrittenAttributesTheSameRowWithoutRotatingAgain() {
        arm("s106-rotation-saved")
        startFromSettings()
        val death = relaunchAfterDeath("s106-rotation-saved")
        val reserved = epochs(death.getJSONObject("retirement"))
        assertNull("not attributed at the death", reference(death))
        assertEquals("u1", access(death).getString("owner"))
        assertEquals("the access file holds the reserved epochs at the death", reserved.drop(2), live(death))
        val deathRows = rowHashes(journal(death))
        lockShown()
        until("restored S, attributed") {
            inspect().let { it.optString("phase") == "SERVER_DELETED" && it.optBoolean("journalReference") }
        }
        val restored = inspect()
        assertEquals(death.getString("op"), restored.getString("op"))
        val first = firstSeen("resume")
        assertEquals("the first resume took up the same operation", death.getString("op"), first.getString("op"))
        assertNull("unattributed when it was handed", reference(first))
        assertEquals("with the same reservation", reserved, epochs(first.getJSONObject("retirement")))
        assertEquals("no rotation written in this PID", 0, points(restored).optInt("s106-rotation-saved"))
        assertEquals("no reservation in this PID", 0, points(restored).optInt("s106-s-saved"))
        val record = checkNotNull(obj(restored, "record"))
        assertEquals(reserved, epochs(record.getJSONObject("retirement")))
        assertEquals("still the reserved epochs", reserved.drop(2), live(restored))
        val attributed = checkNotNull(reference(record))
        assertEquals("the row the dead PID appended last", listOf(attributed), deathRows.takeLast(1))
        assertEquals("once in the journal at the death", 1, deathRows.count { it == attributed })
        // The row as the deletion's contract writes it: A, the reservation's `before` epochs, both scopes, the deletion's cause.
        val expectedRow = listOf("u1", reserved[0], reserved[1], "CAPABILITY,USER", "ACCOUNT_DELETION").joinToString("|")
        assertEquals("the attributed row is the deletion's own", sha256(expectedRow), attributed)
        assertEquals("that row once at the death", 1, journal(death).getString("raw").split('\n').count { it == expectedRow })
        val rows = rowHashes(journal(restored))
        assertEquals("the same rows in the same order: no row added, removed or moved", deathRows, rows)
        untilShown("계정 삭제 마무리")
        SystemClock.sleep(2_000)
        assertTrue("no SDK call before the finishing CTA", server.sdkAttempts().isEmpty())
        run.tapText("계정 삭제 마무리")
        untilPhase("FIREBASE_DELETED")
        assertEquals("the same reference", attributed, reference(checkNotNull(obj(inspect(), "record"))))
        assertEquals(listOf("u1:DELETED"), server.sdkAttempts())
        assertEquals(1, server.accountDeletes().size)
    }

    /**
     * Scene 4 (design §1, §4): the death right after the row's first attribution, with another cause's rows beside it and A's
     * and B's own preferences. The next PID is handed the attributed record from its first resume; the other rows keep their
     * bytes and order on both sides of the attribution, and the deletion removes A's preferences and keeps B's.
     */
    @Test fun aDeathAtTheFirstAttributionKeepsTheReferenceAndTheOtherRows() {
        val owners = P7PreferenceOwners()
        owners.writeInOrder({ action, args -> s106(action, args) }) { label, predicate -> until(label, predicate = predicate) }
        s106("seed-journal")
        val seeded = journal()
        assertTrue("premise: the real store journalled the seeded rows", seeded.optBoolean("present") && seeded.getInt("rows") >= 2)
        val seededRows = seeded.getString("raw")
        arm("s106-journal-confirmed")
        var confirmed: Map<String, Map<String, String>> = emptyMap()
        // The seeded rows are owed and held, so this owner reaches the deletion from the free settings (as the journal row does).
        startFromFreeSettings {
            run.waitText("정말 삭제하시겠습니까?")
            confirmed = P7PreferenceOwners.files(s106("p7-files").getJSONObject("p7Files"))
        }
        owners.assertAsWritten("at the confirmation", confirmed)
        owners.assertBothPresent("at the confirmation", confirmed, P7PreferenceOwners.A, P7PreferenceOwners.B,
            sideBySide = setOf(P7PreferenceOwners.GRAPH, P7PreferenceOwners.OTHER, P7PreferenceOwners.FREE_TAB),
            otherFile = P7PreferenceOwners.OTHER, ownerTargets = setOf("source"), otherTargets = setOf("source", "rate-row", "bank"))
        val death = relaunchAfterDeath("s106-journal-confirmed")
        val attributed = checkNotNull(reference(death)) { "not attributed at the death: $death" }
        val reserved = epochs(death.getJSONObject("retirement"))
        val atDeath = journal(death)
        assertEquals("the reference is its row's, once", 1, rowHashes(atDeath).count { it == attributed })
        val seededList = seededRows.split('\n').filter { it.isNotEmpty() }
        val allowed = seededList.flatMap { row ->
            val f = row.split('|')
            if (f[0] != P7PreferenceOwners.A) emptyList()
            else {
                val scopes = f[3].split(',')
                listOfNotNull(
                    f[1].takeIf { it.isNotEmpty() && "USER" in scopes }?.let { "${f[0]}|$it||USER|UNKNOWN" },
                    f[2].takeIf { it.isNotEmpty() && "CAPABILITY" in scopes }?.let { "${f[0]}||$it|CAPABILITY|UNKNOWN" }
                )
            }
        }.toSet()
        val others = otherRows(atDeath, attributed)
        assertKeptRows("at the death", seededList, allowed, others)
        lockShown()
        until("restored S, attributed") {
            inspect().let { it.optString("phase") == "SERVER_DELETED" && it.optBoolean("journalReference") }
        }
        val first = firstSeen("resume")
        assertEquals(death.getString("op"), first.getString("op"))
        assertEquals("the first resume was handed the same reference", attributed, reference(first))
        assertEquals("and the same reservation", reserved, epochs(first.getJSONObject("retirement")))
        val atResume = journal(firstSeenReport("resume"))
        assertEquals("the same row once at the first resume", 1, rowHashes(atResume).count { it == attributed })
        val othersAtResume = otherRows(atResume, attributed)
        assertKeptRows("at the first resume", others, allowed, othersAtResume)
        assertEquals("no first attribution in this PID", 0, points().optInt("s106-journal-confirmed"))
        assertEquals("no rotation in this PID", 0, points().optInt("s106-rotation-saved"))
        untilShown("계정 삭제 마무리")
        SystemClock.sleep(2_000)
        assertTrue("no SDK call before the finishing CTA", server.sdkAttempts().isEmpty())
        run.tapText("계정 삭제 마무리")
        untilPhase("FIREBASE_DELETED")
        until("the deferral") { points().optInt("s106-terminal-deferred") > 0 }
        val deferred = inspect()
        assertEquals("the same reference at the deferral", attributed, reference(checkNotNull(obj(deferred, "record"))))
        assertKeptRows("after", othersAtResume, allowed, otherRows(journal(deferred), attributed))
        val after = P7PreferenceOwners.files(s106("p7-files").getJSONObject("p7Files"))
        val owned = confirmed.mapValues { (file, values) -> owners.owned(P7PreferenceOwners.A, file, values) }
        Log.i("S106L3", "scene 4 at the confirmation: $confirmed; A's names then: $owned; at the deferral: $after")
        assertEquals("each store holds what it held at the confirmation less A's names then",
            confirmed.mapValues { (file, values) -> values - owned.getValue(file) }, after)
    }

    /** Scenes 5–8: what the held D's last PID left for the measured one. */
    private class TerminalBoundary(
        val op: String, val revision: Long, val reference: String, val ledger: List<String>, val posts: Int, val deviceDeletes: Int
    )

    /**
     * Scenes 5–8 (design §4): the measured pass's inputs, prepared and then checked together before it starts — B's own
     * preference and push ledger entry, A's registration, RC's user A, and a D the app's own push purge holds (an unregistered
     * push key keeps the original row, so no terminal effect happens while this is prepared); then, in that held PID whose pass
     * has ended, an unowned cache key, the push key removed and nothing reported unfinished.
     */
    private fun heldTerminalBoundary(): TerminalBoundary {
        server.rcUser = "u1"
        s106("rc-fixture")
        s106("session") { putExtra("uid", "u2") }
        until("a normal B session") { inspect().optString("fenceUid") == "u2" }
        assertTrue("B's write was admitted", writePref("u2", "hana"))
        s106("push-ledger-seed") { putExtra("uid", "u2"); putExtra("token", "s106-b-token") }
        s106("session") { putExtra("uid", "u1") }
        until("back to A") { inspect().optString("fenceUid") == "u1" }
        // A's registration is admitted only for a premium A, as in every other scene that registers A.
        premium()
        registerA()
        s106("push-prefs-probe")
        startFromSettings()
        lockShown()
        untilPhase("FIREBASE_DELETED")
        val held = deferredWithConfirmation("the held D's deferral")
        assertEquals("premise: the held pass confirmed nothing", 0,
            checkNotNull(obj(held, "obligations")).getJSONObject("owner").length())
        assertEquals("premise: the record's original row stays", true, held.opt("originalRow"))
        s106("plant-cache-probe")
        s106("push-prefs-unprobe")
        finishing()
        val boundary = inspect()
        val ledger = ledgerEntries(boundary)
        assertTrue("premise: A's entry: $ledger", ledger.any { it.startsWith("u1:") })
        assertTrue("premise: B's own entry: $ledger", ledger.any { it.startsWith("u2:") })
        assertTrue("premise: the unowned cache key is on disk", boundary.getBoolean("cacheProbe"))
        assertEquals("premise: no push key", listOf(false, false), pushPrefsDisk(boundary))
        assertEquals("premise: RC's user is A", "u1", server.rcUser)
        assertTrue("premise: nothing was asked of RC", server.rcCalls().isEmpty())
        assertEquals("premise: the same D", held.getString("op"), boundary.getString("op"))
        val record = checkNotNull(obj(boundary, "record"))
        return TerminalBoundary(boundary.getString("op"), boundary.getLong("revision"), checkNotNull(reference(record)), ledger,
            server.phases(POST).size, server.phases(DEVICE_DELETE).size)
    }

    /**
     * Arms [point] for the next PID, which takes up the held D, runs its pass and dies at [point]. That PID is found and armed
     * again before its activity starts the pass (`RootScreen`'s resume), so the death must be that very PID's.
     */
    private fun terminalDeath(point: String, beforeLaunch: () -> Unit = {}): JSONObject {
        arm(point)
        preview.endProcess()
        adopt()
        arm(point)
        run.launch()
        return relaunchAfterDeath(point, beforeLaunch = beforeLaunch)
    }

    /** The death took place on the held D, after its pass removed the original row. */
    private fun assertDeathOnTheHeldD(death: JSONObject, boundary: TerminalBoundary) {
        assertEquals("FIREBASE_DELETED", death.getString("phase"))
        assertEquals("the held D", boundary.op, death.getString("op"))
        assertEquals(boundary.revision, death.getLong("revision"))
        assertEquals(boundary.reference, reference(death))
        assertFalse("the pass removed the original row", rowHashes(journal(death)).contains(boundary.reference))
    }

    /**
     * The next PID finishes the same D (design §4): its first confirmation took that D up, all five settle (RC as [rc]), one
     * sign-out and one clear; RC was logged out of A once in all; A's push entries are settled and B's kept; the terminal sent
     * no registration and no device DELETE; B's own preference is intact.
     */
    private fun recoveredTerminal(boundary: TerminalBoundary, rc: String) {
        until("the final clear", 60_000) { confirmedEmpty() }
        val done = inspect()
        val first = firstSeen("confirm")
        assertEquals("this PID's first confirmation took up the same D", listOf<Any?>(boundary.op, boundary.revision, boundary.reference),
            listOf<Any?>(first.getString("op"), first.getLong("revision"), reference(first)))
        assertFiveSettled(done)
        assertEquals("rc in this PID", rc, checkNotNull(obj(done, "obligations")).getJSONObject("owner").optString("rc"))
        assertEquals("one final sign-out", 1, points(done).optInt("s106-final-sign-out-entered"))
        assertEquals("its target A, already absent locally", listOf(Triple("u1", "", "")), server.signouts())
        assertEquals("one final clear", 1, points(done).optInt("s106-finalize-entered"))
        assertEquals("RC was logged out of A once in all",
            listOf(Triple("logout", "u1", S10DeletionFixture.RC_ANONYMOUS)), server.rcCalls())
        assertEquals("A's entries settled, B's kept", boundary.ledger.filterNot { it.startsWith("u1:") }, ledgerEntries(done))
        assertFalse("the unowned cache key is gone", done.getBoolean("cacheProbe"))
        assertEquals(1, server.accountDeletes().size)
        assertEquals(listOf("u1:DELETED"), server.sdkAttempts())
        run.waitText(LOGIN_MARKER, 30_000)
        assertEquals("no registration sent since the boundary", boundary.posts, server.phases(POST).size)
        assertEquals("no device DELETE since the boundary", boundary.deviceDeletes, server.phases(DEVICE_DELETE).size)
        s106("session") { putExtra("uid", "u2") }
        until("B signed in after the deletion") { inspect().optString("fenceUid") == "u2" }
        assertEquals("B's preference", "u2" to "hana", inspect().let { it.optString("prefsUid") to it.optString("prefsHidden") })
    }

    /** Scene 5: dead before the push obligation; A's entry and the cache key are still there and RC was not asked. */
    @Test fun aDeathBeforeThePushObligationLeavesTheNextPidToSettleAllFive() {
        val boundary = heldTerminalBoundary()
        val death = terminalDeath("s106-terminal-push")
        assertDeathOnTheHeldD(death, boundary)
        assertEquals("A's entry is still there", boundary.ledger, ledgerEntries(death))
        assertTrue("the cache key is still there", death.getBoolean("cacheProbe"))
        assertTrue("nothing asked of RC", server.rcCalls().isEmpty())
        recoveredTerminal(boundary, rc = "DONE")
        // Design §4: the next PID found the row removed and its resume put the same bytes back before the pass ran again.
        assertEquals("the row is gone at the next PID's resume", 0,
            rowHashes(journal(firstSeenReport("resume"))).count { it == boundary.reference })
        assertEquals("the resume restored it once", 1,
            rowHashes(journal(firstSeenReport("resume-returned"))).count { it == boundary.reference })
    }

    /**
     * Scene 6: dead before the cache obligation, after the push one answered DONE; A's entries are gone, B's kept, and the push
     * preferences read apart from the app, before the next PID starts, are empty.
     */
    @Test fun aDeathBeforeTheCacheObligationKeepsTheSettledPushForTheNextPid() {
        val boundary = heldTerminalBoundary()
        var copies: Pair<ByteArray?, ByteArray?> = null to null
        val death = terminalDeath("s106-terminal-cache push=DONE") { copies = run.pushCopies() }
        assertDeathOnTheHeldD(death, boundary)
        assertEquals("A's entries settled, B's kept", boundary.ledger.filterNot { it.startsWith("u1:") }, ledgerEntries(death))
        val (main, bak) = copies
        assertNull("no recovery copy", bak)
        assertTrue("the push preferences are empty: ${main?.decodeToString()}", main == null || prefsMap(main) == emptyMap<String, String>())
        assertTrue("the cache key is still there", death.getBoolean("cacheProbe"))
        assertTrue("nothing asked of RC", server.rcCalls().isEmpty())
        recoveredTerminal(boundary, rc = "DONE")
        assertEquals("the next PID's first D: A's entries gone, B's the same entry", boundary.ledger.filterNot { it.startsWith("u1:") },
            ledgerEntries(firstSeenReport("confirm")))
    }

    /** Scene 7: dead before the RC obligation, after the cache one answered DONE; RC's user is still A and was never asked. */
    @Test fun aDeathBeforeTheRcObligationLeavesTheNextPidToRetireAOnce() {
        val boundary = heldTerminalBoundary()
        val death = terminalDeath("s106-terminal-rc cache=DONE")
        assertDeathOnTheHeldD(death, boundary)
        assertEquals(boundary.ledger.filterNot { it.startsWith("u1:") }, ledgerEntries(death))
        assertFalse("the cache key was removed", death.getBoolean("cacheProbe"))
        assertTrue("no RC logout before the death", server.rcCalls().isEmpty())
        assertEquals("RC's user is still A", "u1", server.rcUser)
        recoveredTerminal(boundary, rc = "DONE")
    }

    /**
     * Scene 8: dead right after RC's retirement returned DONE, before the plan is checked again: one logout, A to anonymous, and
     * no final sign-out or clear yet. The next PID finds RC's A absent and logs out no more.
     */
    @Test fun aDeathAfterRcReturnedKeepsItsOneLogoutAndTheNextPidFindsAAbsent() {
        val boundary = heldTerminalBoundary()
        val death = terminalDeath("s106-terminal-rc-returned rc=DONE")
        assertDeathOnTheHeldD(death, boundary)
        assertEquals("one logout, A to anonymous", listOf(Triple("logout", "u1", S10DeletionFixture.RC_ANONYMOUS)), server.rcCalls())
        assertEquals(S10DeletionFixture.RC_ANONYMOUS, server.rcUser)
        assertEquals(boundary.ledger.filterNot { it.startsWith("u1:") }, ledgerEntries(death))
        assertFalse("the cache key was removed", death.getBoolean("cacheProbe"))
        assertEquals("no final sign-out before the death", 0, points(death).optInt("s106-final-sign-out-entered"))
        assertEquals("no final clear before the death", 0, points(death).optInt("s106-finalize-entered"))
        recoveredTerminal(boundary, rc = "ABSENT")
    }

    /**
     * Scene 13 (design §5): with nothing reported unfinished, the death right after D is saved. The next PID resumes the same D
     * by itself to its final clear: no second server or SDK deletion, all five settled, one sign-out and one clear.
     */
    @Test fun aDeathRightAfterAFinishingDeletedRecordIsSavedClearsItOnceInTheNextPid() {
        finishing()
        arm("s106-d-saved")
        startFromSettings()
        val death = relaunchAfterDeath("s106-d-saved")
        assertEquals("D at the death", "FIREBASE_DELETED", death.getString("phase"))
        until("the final clear", 60_000) { confirmedEmpty() }
        val done = inspect()
        val first = firstSeen("confirm")
        assertEquals("this PID's first confirmation took up the same D", listOf<Any?>(death.getString("op"), death.getLong("revision")),
            listOf<Any?>(first.getString("op"), first.getLong("revision")))
        assertFiveSettled(done)
        assertEquals("one final sign-out", 1, points(done).optInt("s106-final-sign-out-entered"))
        assertEquals("its target A, already absent locally", listOf(Triple("u1", "", "")), server.signouts())
        assertEquals("one final clear", 1, points(done).optInt("s106-finalize-entered"))
        assertEquals("no deferral", 0, points(done).optInt("s106-terminal-deferred"))
        assertEquals("no second account deletion", 1, server.deleteRequests())
        assertEquals(1, server.accountDeletes().size)
        assertEquals("no second SDK call", listOf("u1:DELETED"), server.sdkAttempts())
        assertNull("signed out", done.opt("identity")?.takeUnless { it == JSONObject.NULL })
        run.waitText(LOGIN_MARKER, 30_000)
        assertTrue("still Empty when read again", confirmedEmpty())
    }

    /**
     * Scene 14 (design §1, §5): the death right after the push preferences' clear is committed, before anything read it back.
     * Before the next PID starts, the two files are read apart from the app and the clear is what is stored; the next PID's
     * purge finds nothing to remove, and it settles the same D with nothing revived.
     */
    @Test fun aDeathRightAfterThePushPreferencesClearIsCommittedRevivesNothing() {
        finishing()
        s106("push-prefs-seed")
        val (seededMain, seededBak) = run.pushCopies()
        assertEquals("premise: the legacy token is stored", "string:s106-legacy",
            prefsMap(checkNotNull(seededMain) { "premise: the push preferences file" })?.get(PUSH_TOKEN_KEY))
        assertNull("premise: no recovery copy", seededBak)
        val point = "s106-push-prefs-cleared ACCOUNT_DELETION had=true"
        arm(point)
        startFromSettings()
        var copies: Pair<ByteArray?, ByteArray?> = null to null
        var accessCopy = ""
        var firstPidCopies: Pair<ByteArray?, ByteArray?> = null to null
        val death = relaunchAfterDeath(point, beforeActivity = {
            // The next PID's provider is up and its activity not yet launched: no resume has read or settled anything.
            firstPidCopies = run.pushCopies()
        }) {
            // Read apart from the app: no process of it at all, not merely not the dead one.
            assertEquals("no app process before the copies", "",
                run.device.executeShellCommand("pidof ${E5dJourneyControlClient.PACKAGE}").trim())
            copies = run.pushCopies()
            accessCopy = run.readAsApp(listOf("files/datastore/fxi_access_epoch.preferences_pb")).single()
        }
        assertEquals("FIREBASE_DELETED", death.getString("phase"))
        val attributed = checkNotNull(reference(death)) { "not attributed at the death: $death" }
        assertEquals("the original row is still there", 1, rowHashes(journal(death)).count { it == attributed })
        // The access file on disk before the next PID is the one whose journal the death reported, byte for byte.
        assertTrue("the access file is a regular file before the next PID: $accessCopy", accessCopy.startsWith("present "))
        val accessBytes = android.util.Base64.decode(accessCopy.removePrefix("present "), android.util.Base64.NO_WRAP)
        assertEquals("the access file before the next PID is the death's", death.getString("accessFileSha256"),
            java.security.MessageDigest.getInstance("SHA-256").digest(accessBytes).joinToString("") { "%02x".format(it) })
        val (main, bak) = copies
        assertNull("no recovery copy at the death", bak)
        assertTrue("the clear is what is stored: ${main?.decodeToString()}", main == null || prefsMap(main) == emptyMap<String, String>())
        val (firstMain, firstBak) = firstPidCopies
        assertNull("no recovery copy when the next PID started", firstBak)
        assertTrue("the clear is what the next PID found first: ${firstMain?.decodeToString()}",
            firstMain == null || prefsMap(firstMain) == emptyMap<String, String>())
        until("the final clear", 60_000) { confirmedEmpty() }
        val done = inspect()
        val first = firstSeen("confirm")
        assertEquals("this PID's first confirmation took up the same D",
            listOf<Any?>(death.getString("op"), death.getLong("revision"), attributed),
            listOf<Any?>(first.getString("op"), first.getLong("revision"), reference(first)))
        assertEquals("this PID's purge found the clear", 0, points(done).optInt(point))
        journal(done).let { left ->
            if (left.optBoolean("present")) assertEquals("the deletion's row is settled away", 0, rowHashes(left).count { it == attributed })
            else assertTrue("no journal, not an unreadable one or no access file: $left", left.getString("kind") == "Absent")
        }
        assertTrue("and ran: ${points(done)}", points(done).optInt("s106-push-prefs-cleared ACCOUNT_DELETION had=false") > 0)
        assertFiveSettled(done)
        assertEquals("one final clear", 1, points(done).optInt("s106-finalize-entered"))
        assertEquals(1, server.accountDeletes().size)
        assertEquals(listOf("u1:DELETED"), server.sdkAttempts())
        val (mainAfter, bakAfter) = run.pushCopies()
        assertNull("no recovery copy after", bakAfter)
        assertTrue("nothing revived: ${mainAfter?.decodeToString()}", mainAfter == null || prefsMap(mainAfter) == emptyMap<String, String>())
    }

    // --- acceptance rows -----------------------------------------------------------------------------------------------

    @Test fun anUnauthorizedDeleteThenACancelledReauthKeepsQForTheAbsentOwnerUntilTheyReturn() {
        server.nextDelete = S10DeletionFixture.DeleteMode.STATUS_401
        s106("answer") { putExtra("reauth", false) }
        startFromSettings()
        untilShown("인증이 만료되었습니다")
        assertEquals("the ledger refused the first DELETE", listOf("401"),
            server.phases(DELETE).filter { it.second == "401" }.map { it.second })
        arm("s106-reauth-cancelled", signOutOnDeath = true)
        run.tapText("다시 로그인")
        val death = relaunchAfterDeath("s106-reauth-cancelled")
        lockShown()
        val restored = inspect()
        assertEquals("REQUESTING_SERVER", restored.getString("phase"))
        assertEquals(death.getString("op"), restored.getString("op"))
        assertNull("the owner is absent", restored.opt("identity")?.takeUnless { it == JSONObject.NULL })
        run.tapText("지원 안내")
        untilShown("문의만으로 이 화면의 잠금이 풀리지 않습니다")
        assertFalse("no cancel", shown("취소"))
        SystemClock.sleep(2_000)
        assertEquals("no automatic DELETE", 1, server.deleteRequests())
        assertTrue(server.sdkAttempts().isEmpty())
        // Control: the owner returns and the same operation is retried; that retry is the DELETE that commits.
        s106("answer") { putExtra("reauth", true) }
        run.tapText("삭제 다시 시도")
        run.tapText("Google로 로그인", 20_000)
        until("the owner is back") { inspect().optString("identity") == "u1" }
        run.tapText("삭제 다시 시도", 20_000)
        untilPhase("FIREBASE_DELETED")
        assertEquals(death.getString("op"), inspect().getString("op"))
        assertEquals(2, server.deleteRequests())
        assertEquals(listOf(1 to 0), server.accountDeletes().map { it.second to it.third })
    }

    /** B's identity as every auth consumer sees it, and B's own preference read through the app's per-UID store. */
    private fun bIntact(label: String) {
        val answer = inspect()
        assertEquals("$label: session", "u2", answer.optString("identity"))
        assertEquals("$label: observation", "u2", answer.optString("observedUid"))
        assertEquals("$label: token source", "u2", answer.optString("tokenUid"))
        assertEquals("$label: fence", "u2", answer.optString("fenceUid"))
        assertEquals("$label: B's preference", "u2" to "hana", answer.optString("prefsUid") to answer.optString("prefsHidden"))
    }

    @Test fun anotherAccountSignedInForTheRecoveryIsRestoredBesideTheOperationAndNeverTouched() {
        // B's own preference before any A work, read in a normal B session. The app's store keeps one owner's choices
        // (a later owner replaces them), so A's read of the same store must come back empty: a read bound to the wrong UID
        // would show B's value to A, or B's value would be gone.
        // Positive control of the ledger's sign-out record: the same auth seam signs A out once, and A comes back.
        s106("auth-signout") { putExtra("uid", "u1") }
        assertEquals(Triple("u1", "u1", ""), server.signouts().last())
        s106("session") { putExtra("uid", "u1") }
        until("A is back") { inspect().optString("fenceUid") == "u1" }
        val signoutsBefore = server.signouts().size
        // The app's store takes a preference only from its signed-in owner (P3i-6b), so B writes it in B's own session.
        s106("session") { putExtra("uid", "u2") }
        until("a normal B session") { inspect().optString("fenceUid") == "u2" }
        assertTrue("B's write was admitted", writePref("u2", "hana"))
        bIntact("normal B session")
        s106("session") { putExtra("uid", "u1") }
        until("back to A") { inspect().optString("fenceUid") == "u1" }
        inspect().let { a ->
            assertEquals("u1", a.optString("prefsUid"))
            assertTrue("A's read shows none of B's choices", a.opt("prefsHidden").let { it == null || it == JSONObject.NULL })
        }
        val bDevice = server.deviceOf("B")
        arm("s106-s-saved", signOutOnDeath = true)
        startFromSettings()
        val death = relaunchAfterDeath("s106-s-saved")
        // P3i-6c (Sol 6c r1 B): the access file is A's at the death; the reservation reads it, not a session's answer.
        assertEquals("u1", access(death).getString("owner"))
        lockShown()
        s106("answer") { putExtra("signin", "other") }
        run.tapText("계정 삭제 마무리")
        run.tapText("Google로 로그인", 20_000)
        until("B is signed in") { inspect().optString("fenceUid") == "u2" }
        bIntact("after Other(B)")
        restart()
        lockShown()
        val restored = inspect()
        assertEquals(death.getString("op"), restored.getString("op"))
        assertEquals("SERVER_DELETED", restored.getString("phase"))
        until("B restored") { inspect().optString("fenceUid") == "u2" }
        bIntact("after the PID replacement")
        SystemClock.sleep(2_000)
        assertTrue("B's row", "B" in server.accountRows())
        assertEquals("B's device", bDevice, server.deviceOf("B"))
        assertEquals("no DELETE as B", listOf<String?>("A"), server.deleteUids())
        assertTrue("no SDK delete", server.sdkAttempts().isEmpty())
        assertTrue("no sign-out of B", server.signouts().drop(signoutsBefore)
            .none { it.first == "u2" || (it.second == "u2" && it.third != "u2") })
        bIntact("before the owner's recovery")
        // Control: the owner's explicit recovery finishes the same operation.
        s106("answer") { putExtra("signin", "owner") }
        run.tapText("계정 삭제 마무리")
        run.tapText("Google로 로그인", 20_000)
        until("the owner is back") { inspect().optString("identity") == "u1" }
        run.tapText("계정 삭제 마무리", 20_000)
        untilPhase("FIREBASE_DELETED")
        assertEquals(listOf("u1:DELETED"), server.sdkAttempts())
        assertEquals(bDevice, server.deviceOf("B"))
        // P3i-6c (Sol 6c r1 B): A's reservation came from A's epochs in the access file at the death, and its rotation stays A's
        // beside B's session; A's terminal settlement kept B's session and B's own preference.
        until("A's terminal confirmation ran") { points().optInt("s106-terminal-deferred") > 0 }
        val terminal = inspect()
        val plan = epochs(checkNotNull(obj(terminal, "record")).getJSONObject("retirement"))
        assertEquals("from A's epochs at the death", live(death), plan.take(2))
        assertEquals("rotated to the reserved ones", plan.drop(2), live(terminal))
        assertEquals("A's access file", "u1", access(terminal).getString("owner"))
        s106("session") { putExtra("uid", "u2") }
        until("B again") { inspect().optString("fenceUid") == "u2" }
        bIntact("after A's terminal settlement")
    }

    private companion object {
        const val FIXTURE_TOKEN = "s105-fixture-device-token"
        const val POST = "POST /api/register-device"
        const val DELETE = "DELETE /api/user/me/ordered"
        const val DEVICE_DELETE = "DELETE /api/register-device"

        /** S10-9 L3 §5: the account deletion's own requests, the one kind of API call a locked PID makes. */
        val DELETION_WIRE = setOf("DELETE /api/user/me", DELETE)

        /** S10-9 L3 §5: a WebSocket opened, subscribed or sent on (its closing lines and keep-alive are allowed). */
        val LOCKED_WS_FORBIDDEN = Regex("""conn=\d+ (open|recv subscribe .*|send (?!pong -> ).*|recv UNEXPECTED .*)""")

        /** The push preferences' legacy token key (the app's `PUSH_PREFS_TOKEN`). */
        const val PUSH_TOKEN_KEY = "fcm_token"

        /** The free header's settings button and a row only the settings' main screen shows (as in S107). */
        const val FREE_SETTINGS = "free-settings"
        const val SETTINGS_MAIN_MARKER = "앱 정보"

        /** The login screen's button (as in S107): where a finished deletion leaves its signed-out owner. */
        const val LOGIN_MARKER = "Google로 계속하기"
    }
}
