package com.jay.fxi.e5djourney.test

import android.content.Intent
import android.os.SystemClock
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Direction
import androidx.test.uiautomator.UiObject2
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * S10-7 (design record `s10_7_design.agreed.record.r1.md` §5, pre-implementation record `s10_7_impl_pre.agreed.record.r1.md`):
 * the free settings in the real app, from the free header's settings button. The journey binds the deletion coordinator, so the
 * free profile shows account deletion and its second confirmation reaches the coordinator for the owner the settings were
 * opened for; the app's own sign-out ends on the journey identity through the bound port. Same ledger and setup as S10-6.
 *
 * D1 entry, policy and return; D3 cancels and the two positive paths; D4 another account and the overlap with preview and
 * paywall. D2 (permission and rating rows per caller) is the component test S107SettingsPolicyTest. S10-8 adds D5: one system
 * Back at a time takes only the top layer (plan record `s10_8_plan.agreed.record.r1.md`).
 */
class S107FreeSettingsJourneyTest {
    private val run = E5dJourneyRun()
    private val server = S10DeletionFixture(run.instrumentation.context)
    private val preview = E5dJourneyPreview(run)
    private lateinit var nonce: String

    private fun s105(action: String, args: Intent.() -> Unit = {}): JSONObject =
        run.client.ack("s105", nonce) { putExtra("action", action); args() }

    private fun s106(action: String, args: Intent.() -> Unit = {}): JSONObject =
        run.client.ack("s106", nonce) { putExtra("action", action); args() }.also { answer ->
            server.checkpoint(answer.getInt("pid"), nonce, "s107 $action", answer.toString())
        }

    private fun inspect() = s106("inspect")

    private fun until(label: String, timeoutMillis: Long = 60_000, predicate: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + timeoutMillis
        while (!predicate()) {
            check(SystemClock.elapsedRealtime() < deadline) {
                "$label — last: ${runCatching { inspect().toString() }.getOrDefault("?")}; screen: ${run.describeScreen()}"
            }
            SystemClock.sleep(100)
        }
    }

    private fun shown(text: String) = run.onScreen(By.text(text)).isNotEmpty()

    /** As S106: right after a process ends the platform may still hand out the dead provider for a moment. */
    private fun adopt() {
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

    /** S106's setup: the ledger's ordering on, a stored session for the owner, then a fresh process of the same installation. */
    @Before fun setup() {
        server.ordered = true
        run.launch()
        adopt()
        s105("resume")
        s105("absent")
        s106("configure") { putExtra("identity", OWNER) }
        preview.endProcess()
        run.launch()
        adopt()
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

    private fun openFreeSettings() {
        run.node(FREE_SETTINGS, 30_000).click()
        run.waitText(SETTINGS_MAIN_MARKER)
    }

    private fun openFreeProfile() {
        openFreeSettings()
        run.tapText(DISPLAY_NAME, 20_000)
        run.waitText("계정")
    }

    /** A dialog's button: the node with [text] on the same row as the dialog's "취소" (the row behind it may say the same). */
    private fun dialogButton(text: String): UiObject2 {
        val cancel = run.onScreen(By.text("취소")).single()
        val row = cancel.visibleBounds.centerY()
        return run.onScreen(By.text(text)).single { kotlin.math.abs(it.visibleBounds.centerY() - row) < cancel.visibleBounds.height() }
    }

    private fun lockShown() = until("the lock screen") { shown("계정 삭제 대기 중") || run.onScreen(By.textContains("계정 삭제 대기 중")).isNotEmpty() }

    @Test fun s107D1theFreeSettingsOpenFromTheHeaderWithTheFreePolicyAndReturnToTheSameTabAndPlace() {
        preview.choose(other = "달러", target = "엔화")
        val before = run.reveal(By.res(E5dJourneyPreview.TOGGLE), E5dJourneyPreview.TOGGLE).visibleBounds.top
        openFreeSettings()
        assertTrue("no rating row in the free settings", run.onScreen(By.text("앱 평가하기")).isEmpty())
        assertTrue("no permission row in the free settings", run.onScreen(By.res(NOTIFICATION_ROW)).isEmpty())
        run.tapText(DISPLAY_NAME, 20_000)
        run.waitText("계정")
        assertTrue("sign-out in the profile", shown("로그아웃"))
        run.reveal(By.text("계정삭제"), "계정삭제", Direction.DOWN)
        run.onScreen(By.desc("뒤로")).first().click()
        run.waitText(SETTINGS_MAIN_MARKER)
        run.tapText("닫기")
        run.waitGoneText(SETTINGS_MAIN_MARKER)
        // The place first: pageShown scrolls the heading back into view, which would move the toggle.
        assertEquals("the page kept its place", before, run.onScreen(By.res(E5dJourneyPreview.TOGGLE)).single().visibleBounds.top)
        preview.pageShown("엔화")

        run.reveal(By.res(GRAPH_EXPAND), GRAPH_EXPAND, Direction.UP).click()
        until("fullscreen") { run.absent(FREE_SETTINGS) && !run.absent(GRAPH_CLOSE) }
        run.node(GRAPH_CLOSE, 20_000).click()
        run.node(FREE_SETTINGS, 20_000)
        assertTrue("settings stayed closed", !shown(SETTINGS_MAIN_MARKER))
    }

    @Test fun s107D3cancelsHaveNoEffectAndTheSecondConfirmationLocksTheSameOwner() {
        openFreeProfile()
        run.tapText("로그아웃")
        run.waitText(LOGOUT_QUESTION)
        run.tapText("취소")
        run.waitGoneText(LOGOUT_QUESTION)
        noEffectAfter("the sign-out cancel")
        run.reveal(By.text("계정삭제"), "계정삭제", Direction.DOWN).click()
        run.waitText(FIRST_QUESTION_PREFIX)
        run.tapText("취소")
        run.waitGoneText(FIRST_QUESTION_PREFIX)
        noEffectAfter("the first deletion cancel")
        assertTrue("no second confirmation after the first cancel", !shown(SECOND_QUESTION))
        run.reveal(By.text("계정삭제"), "계정삭제", Direction.DOWN).click()
        run.tapText("계속")
        run.waitText(SECOND_QUESTION)
        run.tapText("취소")
        run.waitGoneText(SECOND_QUESTION)
        // Device mutant ⑤'s designated assertions: "no lock after the cancels", then "no DELETE after the cancels".
        noEffectAfter("the cancels")

        run.reveal(By.text("계정삭제"), "계정삭제", Direction.DOWN).click()
        run.tapText("계속")
        run.waitText(SECOND_QUESTION)
        assertTrue(server.accountDeletionWire(run.client.dump(nonce).lines).isEmpty())
        dialogButton("삭제").click()
        lockShown()
        until("server and Firebase deletion for the owner") { inspect().optString("phase") == "FIREBASE_DELETED" }
        val delete = "DELETE /api/user/me/ordered"
        val (attempt, before, after) = server.accountDeletes().single()
        assertEquals(1 to 0, before to after)
        assertEquals(listOf("A"), server.deleteUids())
        assertEquals(listOf(attempt to nonce), server.deleteCallers())
        assertEquals(listOf(attempt to "received", attempt to "commit", attempt to "response-204"), server.phases(delete))
        assertEquals(listOf("$delete -> external 204"), server.accountDeletionWire(run.client.dump(nonce).lines))
        assertEquals(setOf("B"), server.accountRows())
        assertEquals("sentinel", server.deviceOf("B"))
        assertEquals(listOf("$OWNER:DELETED"), server.sdkAttempts())
    }

    @Test fun s107D3theConfirmedSignOutEndsOnTheJourneyIdentityAndReachesLogin() {
        openFreeProfile()
        run.tapText("로그아웃")
        run.waitText(LOGOUT_QUESTION)
        dialogButton("로그아웃").click()
        run.waitText(LOGIN_MARKER, 30_000)
        until("signed out") { inspect().optString("fenceUid").let { it.isEmpty() || it == "null" } }
        assertEquals("no DELETE", 0, server.deleteRequests())
    }

    @Test fun s107D4anotherAccountClosesTheOpenSettingsAndNothingOverlapsWithPreviewOrPaywall() {
        openFreeProfile()
        run.tapText("로그아웃")
        run.waitText(LOGOUT_QUESTION)
        s106("session") { putExtra("uid", OTHER) }
        until("A's settings and dialog are gone without a tap") {
            !shown(LOGOUT_QUESTION) && !shown(SETTINGS_MAIN_MARKER) && !shown("계정")
        }
        run.node(E5dJourneyPreview.FREE_ROOT_TAG, 30_000)
        assertEquals("B is the owner and was not signed out", OTHER, inspect().optString("fenceUid"))
        SystemClock.sleep(2_000)
        assertTrue("settings did not come back", !shown(SETTINGS_MAIN_MARKER))

        // Settings cannot open over a preview: the settings button's own place, taken before the preview opens and tapped once
        // it is up, opens nothing.
        val openButton = revealPreviewOpen()
        val gear = run.node(FREE_SETTINGS, 20_000).visibleCenter
        openButton.click()
        preview.sheet()
        assertTrue("gear tap was injected during preview", run.device.click(gear.x, gear.y))
        SystemClock.sleep(1_000)
        assertTrue("no settings over the preview", !shown(SETTINGS_MAIN_MARKER))
        // The tap may have landed on the sheet itself (a field takes the keyboard first): back out until the sheet is gone.
        repeat(3) {
            if (preview.sheetOrNull() != null) {
                run.device.pressBack()
                SystemClock.sleep(500)
            }
        }
        preview.sheetGone()

        // preview → paywall → back: the settings stay closed.
        preview.open()
        run.tapText(E5dJourneyPreview.CTA_TEXT)
        until("paywall") { preview.paywallShown() }
        preview.closePaywall()
        run.node(E5dJourneyPreview.FREE_ROOT_TAG, 30_000)
        SystemClock.sleep(1_000)
        assertTrue("no settings after the paywall", !shown(SETTINGS_MAIN_MARKER))

        // Settings open: the page's own preview and subscribe buttons, tapped at their places, reach nothing under the settings.
        tapUnderSettings("the preview open button") { revealPreviewOpen() }
        tapUnderSettings("the subscribe button") { run.node(SUBSCRIBE_TAG, 20_000) }

        // B signed out by the fixture while B's sign-out confirmation is open, then signed in again: the login screen takes the
        // confirmation away, and the free screen after it has nothing open.
        openFreeProfile()
        run.tapText("로그아웃")
        run.waitText(LOGOUT_QUESTION)
        run.client.ack("sign-out", nonce)
        run.waitText(LOGIN_MARKER, 30_000)
        assertTrue("the confirmation went with the sign-out", !shown(LOGOUT_QUESTION))
        s106("session") { putExtra("uid", OTHER) }
        run.node(E5dJourneyPreview.FREE_ROOT_TAG, 30_000)
        assertEquals("B is signed in again", OTHER, inspect().optString("fenceUid"))
        SystemClock.sleep(2_000)
        assertTrue("no settings after signing in again", !shown(SETTINGS_MAIN_MARKER) && !shown("계정"))
        assertTrue("no confirmation after signing in again", !shown(LOGOUT_QUESTION))
    }

    /**
     * S10-8 (plan `s10_8_plan.codex.r1.from_log.md` §3): one system Back at a time takes only the top layer. In the sign-out
     * confirmation it takes the dialog only and leaves the same owner's profile; on the settings' main page it closes the
     * settings and leaves the free page where it was, its bank preview entry expanded, with neither a preview nor a paywall
     * open; in a preview sheet with the keyboard closed it takes the sheet only, opening neither the settings nor a paywall.
     */
    @Test fun s108D5oneSystemBackTakesOnlyTheTopLayer() {
        preview.choose(other = "달러", target = "엔화")
        revealPreviewOpen()
        val before = run.onScreen(By.res(E5dJourneyPreview.OPEN)).single().visibleBounds.top

        openFreeProfile()
        run.tapText("로그아웃")
        run.waitText(LOGOUT_QUESTION)
        run.device.pressBack()
        run.waitGoneText(LOGOUT_QUESTION)
        SystemClock.sleep(1_000)
        assertTrue("Back took the dialog only: the profile is still shown", shown("계정") && shown("로그아웃"))
        assertEquals("the same owner after the dialog's Back", OWNER, inspect().optString("fenceUid"))

        run.onScreen(By.desc("뒤로")).first().click()
        run.waitText(SETTINGS_MAIN_MARKER)
        run.device.pressBack()
        run.waitGoneText(SETTINGS_MAIN_MARKER)
        SystemClock.sleep(1_000)
        assertEquals("Back on the settings left the page in its place", before,
            run.onScreen(By.res(E5dJourneyPreview.OPEN)).single().visibleBounds.top)
        assertTrue("no preview after the settings' Back", preview.sheetOrNull() == null)
        assertTrue("no paywall after the settings' Back", !preview.paywallShown())

        preview.pageShown("엔화")
        run.reveal(E5dJourneyPreview.OPEN).click()
        preview.sheet()
        run.waitText(E5dJourneyPreview.CTA_TEXT)
        assertTrue("premise: the keyboard is closed in the sheet", !imeShown())
        run.device.pressBack()
        run.waitGoneText(E5dJourneyPreview.CTA_TEXT)
        preview.sheetGone()
        SystemClock.sleep(1_000)
        assertTrue("the preview stayed closed after one Back",
            !shown(E5dJourneyPreview.CTA_TEXT) && preview.sheetOrNull() == null)
        assertTrue("no settings after the sheet's Back", !shown(SETTINGS_MAIN_MARKER))
        assertTrue("no paywall after the sheet's Back", !preview.paywallShown())
        preview.pageShown("엔화")
    }

    /** Whether the input method window is shown, from the system's own record (`mInputShown` in `dumpsys input_method`). */
    private fun imeShown(): Boolean {
        val dump = run.device.executeShellCommand("dumpsys input_method")
        val shown = Regex("""mInputShown=(true|false)""").find(dump) ?: error("premise: no mInputShown in dumpsys input_method")
        return shown.groupValues[1] == "true"
    }

    /** No effect of a cancel, checked before the next action: no lock screen, no DELETE, the same owner. */
    private fun noEffectAfter(what: String) {
        SystemClock.sleep(2_000)
        assertTrue("no lock after $what", run.onScreen(By.textContains("계정 삭제 대기 중")).isEmpty())
        assertEquals("no DELETE after $what", 0, server.deleteRequests())
        assertEquals("still the owner after $what", OWNER, inspect().optString("fenceUid"))
    }

    /** The bank preview's open button, its section expanded if needed (as [E5dJourneyPreview.open] does), not pressed. */
    private fun revealPreviewOpen(): UiObject2 {
        run.reveal(E5dJourneyPreview.TOGGLE)
        val expanded = runCatching {
            run.reveal(By.res(E5dJourneyPreview.OPEN), E5dJourneyPreview.OPEN, maxScrolls = 2, bothWays = false)
        }.isSuccess
        if (!expanded) {
            run.reveal(E5dJourneyPreview.TOGGLE).click()
            run.device.waitForIdle()
        }
        return run.reveal(E5dJourneyPreview.OPEN)
    }

    /** The settings window: the root above their main page's marker (the settings sheet is a window of its own). */
    private fun settingsWindow(): UiObject2 {
        var node: UiObject2 = run.onScreen(By.text(SETTINGS_MAIN_MARKER)).first()
        while (true) node = node.parent ?: return node
    }

    /**
     * Takes a place on the page's own button [reveal] brings into view, opens the settings over it and taps that place: the
     * settings stay open, and neither the preview nor the paywall opens. The place must lie on the settings' background, not on
     * one of their own controls (a tap there would test that control, and some leave the app), so the points of the button are
     * tried in turn and, if every one is covered, the page is moved a little and the button taken again. None found fails.
     */
    private fun tapUnderSettings(what: String, reveal: () -> UiObject2) {
        for (attempt in 0 until 6) {
            val b = reveal().visibleBounds
            val points = listOf(b.top + 6, b.centerY(), b.bottom - 6).flatMap { y ->
                listOf(b.left + 12, b.centerX(), b.right - 12).map { x -> x to y }
            }.filter { (x, y) -> b.contains(x, y) }.distinct()
            openFreeSettings()
            val window = settingsWindow()
            val controls = listOf(By.clickable(true), By.checkable(true), By.longClickable(true))
                .flatMap { window.findObjects(it) }.map { it.visibleBounds }
            val place = points.firstOrNull { (x, y) -> controls.none { it.contains(x, y) } }
            if (place != null) {
                assertTrue("tap was injected for $what under the settings", run.device.click(place.first, place.second))
                SystemClock.sleep(1_500)
                assertTrue("the settings stay open over $what", shown(SETTINGS_MAIN_MARKER))
                assertTrue("no preview from $what under the settings", preview.sheetOrNull() == null)
                assertTrue("no paywall from $what under the settings", !preview.paywallShown())
                run.tapText("닫기")
                run.waitGoneText(SETTINGS_MAIN_MARKER)
                return
            }
            run.tapText("닫기")
            run.waitGoneText(SETTINGS_MAIN_MARKER)
            val w = run.device.displayWidth
            val h = run.device.displayHeight
            if (attempt % 2 == 0) run.device.swipe(w / 2, h * 3 / 5, w / 2, h * 2 / 5, 30)
            else run.device.swipe(w / 2, h * 2 / 5, w / 2, h * 3 / 5, 30)
            run.device.waitForIdle()
        }
        error("$what: every place tried lies under a settings control. 화면: ${run.describeScreen()}")
    }

    private companion object {
        const val OWNER = "u1"
        const val OTHER = "u2"
        const val DISPLAY_NAME = "E5d journey"
        const val FREE_SETTINGS = "free-settings"
        const val NOTIFICATION_ROW = "settings-notification-row"
        /** The settings' main page: its general section. */
        const val SETTINGS_MAIN_MARKER = "앱 정보"
        const val LOGOUT_QUESTION = "정말 로그아웃하시겠습니까?"
        const val FIRST_QUESTION_PREFIX = "계정을 삭제하면 모든 데이터가 영구적으로 삭제됩니다. 이 작업은 되돌릴 수 없습니다."
        const val SECOND_QUESTION = "정말 삭제하시겠습니까?"
        const val LOGIN_MARKER = "Google로 계속하기"
        /** The free pager's floating subscribe capsule (`FreeSnapshotTags.SUBSCRIBE`); its title names a trial if one is offered. */
        const val SUBSCRIBE_TAG = "free-subscribe"
        /** The free chart's fullscreen button and the fullscreen's close (`FreeSnapshotTags.GRAPH_EXPAND`, `GRAPH_CLOSE`). */
        const val GRAPH_EXPAND = "free-graph-expand"
        const val GRAPH_CLOSE = "free-graph-close"
    }
}
