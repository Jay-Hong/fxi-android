package com.jay.fxi.e5djourney.test

import android.content.Intent
import android.os.SystemClock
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
        // One setting: the ledger's tombstone guard is what the app's ordering evidence reports (Sol ②-B r1 §3).
        server.ordered = true
        run.launch()
        adopt()
        s105("resume")
        s105("absent")
        s106("configure") { putExtra("identity", "u1") }
        restart()
        run.waitText(E5dJourneyPreview.SCREEN_TITLE)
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
        until("premium grant") {
            run.client.ack("access", nonce).getJSONObject("ownedAfter").getString("state") == "PremiumConfirmed"
        }
    }

    /** Settings' two confirmations, as the user taps them; the lock screen takes over. */
    private fun startFromSettings(withPremium: Boolean = true) {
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
        run.tapText("삭제")
    }

    /** The same two confirmations from the free header's settings (S10-7), for an owner the app does not admit to premium. */
    private fun startFromFreeSettings() {
        run.node(FREE_SETTINGS, 30_000).click()
        run.waitText(SETTINGS_MAIN_MARKER)
        run.tapText("E5d journey", 20_000)
        run.waitText("계정")
        run.reveal(By.text("계정삭제"), "계정삭제", Direction.DOWN)
        run.tapText("계정삭제")
        run.tapText("계속")
        run.tapText("삭제")
    }

    /** Arms [point] in this PID; the answer's PID and the control nonce are what the death must match. */
    private fun arm(point: String, signOutOnDeath: Boolean = false) {
        armed = s106("arm") { putExtra("point", point); putExtra("run", runId); putExtra("signOutOnDeath", signOutOnDeath) }
            .put("nonce", nonce)
    }

    /**
     * The death at [point], tied to the PID that was armed (or, when [diesInNextPid], to a later one), to the ledger's stored
     * report, and to a new PID and nonce once the same installation is started again.
     */
    private fun relaunchAfterDeath(point: String, diesInNextPid: Boolean = false): JSONObject {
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
            run.device.executeShellCommand("pidof ${E5dJourneyControlClient.PACKAGE}").trim() != death.getInt("pid").toString()
        }
        // The new process first (a launch sent while the dead task is still being removed can be dropped), then its screen.
        adopt()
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
        run.waitText(E5dJourneyPreview.SCREEN_TITLE)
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
        run.waitText(E5dJourneyPreview.SCREEN_TITLE)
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
        run.waitText(E5dJourneyPreview.SCREEN_TITLE)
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
        startFromSettings(withPremium = false)
        val death = if (point != null) relaunchAfterDeath(point) else null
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
        startFromSettings()
        val death = relaunchAfterDeath("s106-204")
        assertEquals("the commit removed A", setOf("B"), server.accountRows())
        restoredUncertainQ(death, deletesBefore = 1)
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
        arm("s106-s-saved")
        startFromSettings()
        val death = relaunchAfterDeath("s106-s-saved")
        assertEquals("no reservation at the death", JSONObject.NULL, death.opt("retirement") ?: JSONObject.NULL)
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
        untilShown("계정 삭제 마무리")
        SystemClock.sleep(2_000)
        assertTrue("no SDK call before the finishing CTA", server.sdkAttempts().isEmpty())
        run.tapText("계정 삭제 마무리")
        untilPhase("FIREBASE_DELETED")
        val after = inspect()
        assertEquals("still one reservation", 1, points(after).optInt("s106-s-saved"))
        assertEquals(epochs(record), epochs(checkNotNull(obj(after, "record")).getJSONObject("retirement")))
        assertEquals(epochs(record), epochs(checkNotNull(obj(after, "resumeInput")).getJSONObject("retirement")))
        assertEquals(listOf("u1:DELETED"), server.sdkAttempts())
    }

    @Test fun aDeathAfterTheReservationResumesTheExistingOneWithoutReservingAgain() {
        arm("s106-reserved")
        startFromSettings()
        val death = relaunchAfterDeath("s106-reserved")
        val reserved = epochs(death.getJSONObject("retirement"))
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
        untilShown("계정 삭제 마무리")
        SystemClock.sleep(2_000)
        assertTrue("no SDK call before the finishing CTA", server.sdkAttempts().isEmpty())
        run.tapText("계정 삭제 마무리")
        untilPhase("FIREBASE_DELETED")
        val after = inspect()
        assertEquals("the existing reservation, not a new one", 0, points(after).optInt("s106-s-saved"))
        assertEquals(listOf("u1:DELETED"), server.sdkAttempts())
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
        startFromSettings()
        val death = relaunchAfterDeath("s106-sdk-failure-saved")
        lockShown()
        until("restored F") { inspect().optString("phase") == "FIREBASE_DELETE_IN_FLIGHT" }
        assertEquals(death.getString("op"), inspect().getString("op"))
        untilShown("서버 데이터는 삭제되었으나")
        SystemClock.sleep(2_000)
        assertEquals("no DELETE resent", 1, server.deleteRequests())
        assertEquals(listOf("u1:NETWORK"), server.sdkAttempts())
        s106("answer") { putExtra("sdk", "DELETED") }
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
        until("the restored F is settled", 60_000) {
            inspect().let { it.optString("phase") == "FIREBASE_DELETED" || it.optString("notice") == "OwnerRequired" }
        }
        val answer = inspect()
        assertLiteral("S106_REMOTE_SUCCESS_NOT_RESUMED", "FIREBASE_DELETED", answer.optString("phase"))
        assertEquals(death.getString("op"), answer.getString("op"))
        // The new PID's one restoration found the local A gone remotely: restored null.
        assertEquals(listOf(Triple(nonce, "u1", true)), server.restorations().filter { it.first == nonce })
        assertEquals("no second SDK call", listOf("u1:DELETED"), server.sdkAttempts())
        assertNull(answer.opt("identity")?.takeUnless { it == JSONObject.NULL })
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
        startFromSettings()
        lockShown()
        untilPhase("FIREBASE_DELETED")
        until("the deferred clear is reached") { points().optInt("s106-terminal-deferred") > 0 }
        val answer = inspect()
        assertEquals("Active", answer.getString("destination"))
        assertEquals(1, server.accountDeletes().size)
        assertEquals(listOf("u1:DELETED"), server.sdkAttempts())
        assertEquals("no finalizer sign-out", 0, points(answer).optInt("s106-final-sign-out-entered"))
        assertEquals("no final clear", 0, points(answer).optInt("s106-finalize-entered"))
        assertEquals("B is intact", setOf("B"), server.accountRows())
    }

    @Test fun theDeferredDeletedRecordKeepsTheAppsOwnPurgeJournalByteForByteAcrossTheDeath() {
        // Positive control in this normal PID: the root and the free service are counted where they run.
        until("the normal root and free service run", 30_000) {
            s105("inspect").let { it.optInt("normal-root") > 0 && it.optInt("free-start") > 0 }
        }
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
        assertFalse("no normal root", shown(E5dJourneyPreview.SCREEN_TITLE))
        assertEquals("no final sign-out", 0, points(after).optInt("s106-final-sign-out-entered"))
        assertEquals("no final clear", 0, points(after).optInt("s106-finalize-entered"))
        val journalAfter = journal(after)
        assertEquals("the journal's bytes", beforeJournal.getString("raw"), journalAfter.getString("raw"))
        assertEquals(beforeJournal.getString("sha256"), journalAfter.getString("sha256"))
        val counts = s105("inspect")
        assertEquals("no normal root entered", 0, counts.optInt("normal-root"))
        assertEquals("no free service started", 0, counts.optInt("free-start"))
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
        s106("pref-write") { putExtra("uid", "u2"); putExtra("hidden", "hana") }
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
    }

    private companion object {
        const val FIXTURE_TOKEN = "s105-fixture-device-token"
        const val POST = "POST /api/register-device"
        const val DELETE = "DELETE /api/user/me"

        /** The free header's settings button and a row only the settings' main screen shows (as in S107). */
        const val FREE_SETTINGS = "free-settings"
        const val SETTINGS_MAIN_MARKER = "앱 정보"
    }
}
