package com.jay.fxi.e5djourney.test

import android.content.Intent
import android.os.SystemClock
import androidx.test.uiautomator.By
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import java.util.concurrent.TimeUnit

class S105AdmissionJourneyTest {
    private val run = E5dJourneyRun()
    private val preview = E5dJourneyPreview(run)
    private val server = S10DeletionFixture(run.instrumentation.context)
    private lateinit var nonce: String

    private fun command(action: String, args: Intent.() -> Unit = {}): JSONObject =
        run.client.ack("s105", nonce) { putExtra("action", action); args() }.also { answer ->
            server.checkpoint(answer.getInt("pid"), nonce, action, answer.toString())
        }

    private fun until(label: String, predicate: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + 90000
        while (!predicate()) {
            check(SystemClock.elapsedRealtime() < deadline) { label }
            SystemClock.sleep(50)
        }
    }

    private fun restart(tap: Boolean = false, activity: Boolean = true) {
        val old = run.discover()
        val previousNonce = old.getString("nonce")
        run.client.ack("s105", previousNonce) { putExtra("action", "configure"); putExtra("port", server.port) }
        server.checkpoint(old.getInt("pid"), previousNonce, "before-stop",
            run.client.ack("s105", previousNonce) { putExtra("action", "inspect") }.toString())
        preview.endProcess()
        if (tap) this.tap() else if (activity) run.launch()
        val next = run.discover()
        assertNotEquals(old.getString("nonce"), next.getString("nonce"))
        assertNotEquals(old.getInt("pid"), next.getInt("pid"))
        nonce = next.getString("nonce")
        val restored = command("configure") { putExtra("port", server.port) }
        server.checkpoint(next.getInt("pid"), nonce, "restored", restored.toString())
    }

    @Before fun setup() {
        run.launch()
        nonce = run.discover().getString("nonce")
        command("resume")
        command("absent")
        restart()
        run.node(E5dJourneyPreview.FREE_ROOT_TAG, 30_000)
        until("confirmed absence starts the free producer") { command("inspect").optInt("free-apply") > 0 }
    }

    @After fun cleanup() {
        try {
            if (::nonce.isInitialized) {
                command("resume")
                command("absent")
                command("disconnect")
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
        assertTrue(command("probe").getBoolean("protected"))
        run.awaitRecord(nonce, "graph and socket positive control", 90_000) { lines ->
            E5dJourneyTraffic.server(lines, 0).let { traffic ->
                traffic.any { it.stream == "http" && it.text.startsWith("GET /api/v2/graph/tab ") } &&
                    traffic.any { it.stream == "ws" && "recv subscribe" in it.text }
            }
        }
    }

    private fun rotate(token: String = "s105-fixture-device-token") { command("token") { putExtra("token", token) } }
    private fun done(token: String = "s105-fixture-device-token") = command("inspect").optInt("done-$token")
    private fun drain(ordered: Boolean = false) { command("drain") { putExtra("ordered", ordered); putExtra("priorSettled", server.priorMutationsSettled(nonce)) } }
    private fun tap() {
        val context = run.instrumentation.context
        val launcher = checkNotNull(context.packageManager.getLaunchIntentForPackage(E5dJourneyControlClient.PACKAGE))
        context.startActivity(launcher.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            .putExtra("type", "rate_alert").putExtra("setting_id", "17"))
    }

    @Test fun heldRegistrationSettlesBeforeDelete() {
        premium()
        assertEquals(setOf("A", "B"), server.accountRows())
        val previousToken = "s105-prior-device-token"
        val completed = done(previousToken)
        rotate(previousToken)
        until("prior token registered for A") { done(previousToken) > completed && server.hasDevice("A", previousToken) }
        server.delayPost = true
        rotate()
        assertTrue(server.received.await(10, TimeUnit.SECONDS))
        assertFalse("prior token retired before delayed POST", server.hasDevice("A", previousToken))
        assertTrue(server.hasDevice("B", "sentinel"))
        command("hold")
        drain()
        assertTrue("S105_DELETE_BEFORE_POST_SETTLED", server.deletes.get() == 0)
        server.release.countDown()
        assertTrue(command("joined").getBoolean("allowed"))
        assertEquals(1, server.deletes.get())
        assertEquals(setOf("B"), server.accountRows())
        assertEquals(setOf("B"), server.rows())
    }

    @Test fun backgroundRotationDuringHoldAndFreshRotationAfterCancel() {
        premium()
        command("finish-activity")
        until("Activity destroyed") { !command("inspect").getBoolean("activity") }
        var completed = done()
        val beforeRotation = server.posts.get()
        rotate()
        until("normal background rotation") { done() > completed }
        val positive = server.posts.get()
        assertEquals(beforeRotation + 1, positive)
        command("hold")
        completed = done()
        rotate()
        until("held rotation evaluated") { done() > completed }
        assertTrue("S105_TOKEN_POST_WHILE_HELD", server.posts.get() == positive)
        assertFalse(command("inspect").getBoolean("activity"))
        command("cancel")
        completed = done()
        rotate()
        until("fresh rotation") { done() > completed }
        assertEquals(positive + 1, server.posts.get())
        run.launch()
        until("same UID normal Root") {
            preview.premiumShown() && command("inspect").getString("destination") == "Empty"
        }
    }

    @Test fun delayedRestoreOwnsColdAndWarmTap() {
        command("listen")
        tap()
        until("normal bus delivery") { command("inspect").optInt("tap-dispatch") == 1 }
        command("pause-next")
        restart(tap = true)
        until("cold reader parked") { command("inspect").optInt("read-waiting") == 1 }
        command("listen")
        tap()
        until("both intents reached the Activity") { command("inspect").optInt("tap-received") == 2 }
        command("settle-tap-dispatch")
        assertTrue("S105_TAP_BEFORE_RESTORE", command("inspect").optInt("tap-dispatch") == 0)
        assertEquals("tap intake before restore", 0, command("inspect").optInt("tap-intake"))
        command("resume")
        until("both intents delivered exactly once") { command("inspect").optInt("tap-dispatch") == 2 }
        assertEquals(2, command("inspect").optInt("tap-intake"))
        command("hold")
        run.waitText("계정 삭제 대기 중")
        val receivedWhileHeld = command("inspect").optInt("tap-received")
        tap()
        until("held tap reached the Activity before cancellation") {
            val state = command("inspect")
            state.getString("destination") == "Held" &&
                state.optInt("tap-received") == receivedWhileHeld + 1
        }
        command("cancel")
        run.node(E5dJourneyPreview.FREE_ROOT_TAG, 30_000)
        assertEquals(2, command("inspect").optInt("tap-intake"))
    }

    @Test fun delayedReaderPrecedesFreeProducer() {
        assertEquals(1, command("inspect").getInt("free-start"))
        command("pause-next")
        restart()
        until("read barrier") { command("inspect").optInt("read-waiting") == 1 }
        assertTrue("S105_FREE_STARTED_BEFORE_READ", command("inspect").optInt("free-start") == 0)
        until("Activity created while the reader is paused") { command("inspect").getBoolean("activity") }
        val paused = command("inspect")
        assertEquals(0, paused.optInt("read-result"))
        assertEquals(0, paused.optInt("root-content"))
        command("resume")
        until("fresh free snapshot") { command("inspect").optInt("free-apply") > 0 }
        val opened = command("inspect")
        assertEquals(1, opened.getInt("free-start"))
        assertEquals(1, opened.getInt("root-content"))
        val first = opened.getJSONObject("firstNanos")
        assertTrue(first.getLong("read-result") <= first.getLong("read-resumed"))
        assertTrue(first.getLong("read-resumed") <= first.getLong("free-start"))
        assertTrue(first.getLong("read-complete") <= first.getLong("root-content"))
    }

    @Test fun independentControlConfirmedEmptyRestoresFree() {
        command("seed-empty")
        restart()
        run.node(E5dJourneyPreview.FREE_ROOT_TAG, 30_000)
        until("free fetch control") { command("inspect").optInt("free-apply") > 0 }
        assertEquals("Empty", command("inspect").getString("destination"))
    }

    @Test fun independentControlCorruptFileAndBRemainIntact() {
        command("corrupt")
        val bytes = command("inspect").getString("source")
        restart()
        run.waitText("삭제 상태를 확인할 수 없습니다")
        assertEquals(bytes, command("inspect").getString("source"))
        assertTrue("B" in server.rows())
    }

    @Test fun coldSdkDeliveriesWaitForFirstEmptyWithoutAnActivity() {
        for (kind in listOf("message", "token")) {
            command("pause-next")
            restart(activity = false)
            val title = "S105 cold message"
            val before = command("inspect")
            assertFalse(before.getBoolean("activity"))
            assertEquals("Reading", before.getString("destination"))
            command("cold-delivery") {
                if (kind == "token") putExtra("token", "s105-cold-token") else {
                    putExtra("mid", java.util.UUID.randomUUID().toString())
                    putExtra("data", android.os.Bundle().apply {
                        putString("type", "rate_alert"); putString("title", title); putString("setting_id", "17")
                    })
                }
            }
            until("SDK worker reached the initial read") { command("inspect").optInt("service-$kind-wait") > 0 }
            command("resume")
            until("SDK delivery completed") { command("inspect").optInt("cold-sdk--1") == 1 }
            if (kind == "token") {
                until("the original owner evaluated the token") { command("inspect").optInt("token-admitted") > 0 }
            } else {
                until("cold notification posted") {
                    E5dJourneyNotifications(run).active(nonce).first.any { it.title == title }
                }
            }
            assertFalse(command("inspect").getBoolean("activity"))
        }
    }

    @Test fun expiredColdSdkDeliveryIsDiscardedWhenTheReaderEventuallyOpens() {
        command("pause-next")
        restart(activity = false)
        fun send(title: String) {
            command("cold-delivery") {
                putExtra("mid", java.util.UUID.randomUUID().toString())
                putExtra("data", android.os.Bundle().apply {
                    putString("type", "rate_alert"); putString("title", title); putString("setting_id", "17")
                })
            }
        }
        val title = "S105 expired cold delivery"
        send(title)
        until("message reached the parked read") { command("inspect").optInt("service-message-wait") == 1 }
        until("SDK worker timed out while the file reader is still parked") {
            val state = command("inspect")
            state.optInt("service-message-timeout") == 1 && state.optInt("cold-sdk--1") == 1
        }
        assertEquals("Reading", command("inspect").getString("destination"))
        command("resume")
        until("reader reopened without the expired input") { command("inspect").getString("destination") == "Empty" }
        val notifications = E5dJourneyNotifications(run)
        send("S105 fresh delivery")
        until("fresh message in the same process posted") {
            notifications.active(nonce).first.any { it.title == "S105 fresh delivery" }
        }
        assertFalse(notifications.active(nonce).first.any { it.title == title })
    }

    @Test fun graphLocalUseReadsTheMountedChartUntilHoldAtItsAccessCheck() {
        premium()
        until("live holder exposes protected graph data") {
            val control = command("graph-use")
            control.getBoolean("reached") && control.getBoolean("exposed")
        }
        val blocked = command("graph-use") { putExtra("hold", true) }
        assertTrue(blocked.getBoolean("reached"))
        assertFalse(blocked.getBoolean("exposed"))
        assertEquals("Held", command("inspect").getString("destination"))
        assertTrue("B" in server.rows())
    }

    @Test fun existingSocketSendAndDecodedFrameAreFencedAtDelivery() {
        premium()
        command("ws-bind")
        fun count(key: String) = command("inspect").optInt(key)
        val baseline = run.client.dump(nonce).upper
        command("ws-send")
        fun wire(lines: List<String>) = E5dJourneyTraffic.server(lines, baseline)
            .filter { it.stream == "ws" && it.text.endsWith("recv s105-probe") }
        run.awaitRecord(nonce, "probe reached the peer on the subscribed socket") { wire(it).size == 1 }
        command("ws-frame")
        until("real send and decoded peer frame accepted") {
            count("ws-send-accepted") == 1 && count("ws-frame-accepted") == 1
        }
        command("ws-park")
        try {
            command("ws-send")
            command("ws-frame")
            until("both existing-socket effects reached their boundary") {
                count("ws-send-arrived") == 2 && count("ws-frame-arrived") == 2
            }
            command("hold")
        } finally {
            command("ws-release")
        }
        until("both parked attempts completed") { count("ws-send-done") == 2 && count("ws-frame-done") == 2 }
        assertEquals(0, count("ws-barrier-timeout"))
        assertEquals(1, count("ws-send-accepted"))
        assertEquals(1, count("ws-frame-accepted"))
        assertEquals(1, wire(run.client.dump(nonce).lines).size)
        assertTrue("B" in server.rows())
    }

    @Test fun delayedFamilyNotificationsRespectHoldAtPublication() {
        premium()
        val notifications = E5dJourneyNotifications(run)
        for (type in listOf("source_rate_alert", "comparison_alert")) {
            for (held in listOf(false, true)) {
                val title = "S105 $type $held"
                val base = command("inspect")
                command("arm-banner") { putExtra("type", type); putExtra("hold", held) }
                run.client.ack("fcm", nonce) {
                    putExtra("mid", java.util.UUID.randomUUID().toString())
                    putExtra("data", android.os.Bundle().apply {
                        putString("type", type); putString("title", title); putString("is_repeat", "true")
                        if (type == "source_rate_alert") {
                            putString("setting_id", "102"); putString("source", "upbit"); putString("asset", "usdt-krw")
                        } else {
                            putString("setting_id", "103"); putString("tab", "usd"); putString("diff_type", "absolute")
                            putString("left_source", "kb"); putString("left_asset", "usd-krw")
                            putString("right_source", "hana"); putString("right_asset", "usd-krw")
                        }
                    })
                }
                val prefix = "banner-$type"
                until("delayed $type callback finished") {
                    command("inspect").optInt("$prefix-done") == base.optInt("$prefix-done") + 1
                }
                val result = command("inspect")
                assertEquals(base.optInt("$prefix-arrived") + 1, result.optInt("$prefix-arrived"))
                assertEquals(base.optInt("$prefix-entered") + (if (held) 0 else 1), result.optInt("$prefix-entered"))
                if (held) {
                    assertEquals("Held", result.getString("destination"))
                    assertFalse(notifications.active(nonce).first.any { it.title == title })
                } else {
                    until("hold completed after publication") { command("inspect").optInt("notify-$type-held") == 1 }
                    assertEquals(1, command("inspect").optInt("notify-$type-locked"))
                    until("positive $type system notification") { notifications.active(nonce).first.any { it.title == title } }
                }
                command("cancel")
                until("premium screen restored") { preview.premiumShown() }
            }
        }
    }

    @Test fun openSocketAndRestAndNotificationAreFencedUntilCancel() {
        premium()
        val admitted = command("probe")
        assertTrue(admitted.getBoolean("public"))
        assertTrue(admitted.getBoolean("protected"))
        fun banner(title: String, mid: String = java.util.UUID.randomUUID().toString()) {
            run.client.ack("fcm", nonce) {
                putExtra("mid", mid)
                putExtra("data", android.os.Bundle().apply {
                    putString("type", "rate_alert"); putString("setting_id", "17")
                    putString("title", title); putString("body", "fixture")
                })
            }
        }
        val notifications = E5dJourneyNotifications(run)
        banner("S105 control")
        until("normal notification posted") { notifications.active(nonce).first.any { it.title == "S105 control" } }
        val beforeHold = run.client.dump(nonce).upper
        command("hold")
        run.waitText("계정 삭제 대기 중")
        run.awaitRecord(nonce, "existing WS cancelled") { lines ->
            E5dJourneyTraffic.server(lines, beforeHold).any { it.stream == "ws" && ("fail" in it.text || "closed" in it.text) }
        }
        val baseline = E5dJourneyTraffic.server(run.client.dump(nonce).lines, 0).size
        val blocked = command("probe")
        assertFalse(blocked.getBoolean("public"))
        assertFalse(blocked.getBoolean("protected"))
        val heldMid = java.util.UUID.randomUUID().toString()
        banner("S105 held", heldMid)
        until("this message was refused during the hold") {
            val state = command("inspect")
            state.getString("destination") == "Held" && state.optInt("message-refused-$heldMid") == 1
        }
        assertFalse(notifications.active(nonce).first.any { it.title == "S105 held" })
        assertEquals(baseline, E5dJourneyTraffic.server(run.client.dump(nonce).lines, 0).size)
        val retired = run.client.dump(nonce).upper
        command("cancel")
        val fresh = command("probe")
        assertTrue(fresh.getBoolean("public"))
        assertTrue(fresh.getBoolean("protected"))
        run.awaitRecord(nonce, "fresh websocket after release", 90_000) { lines ->
            E5dJourneyTraffic.server(lines, retired).any { it.stream == "ws" && "open" in it.text }
        }
        assertTrue("B" in server.rows())
    }

    @Test fun deathDuringDrainRestoresEmptyWithoutDeleting() {
        premium()
        server.delayPost = true
        rotate()
        assertTrue(server.received.await(10, TimeUnit.SECONDS))
        command("hold")
        drain()
        assertEquals(0, server.deletes.get())
        restart()
        server.release.countDown()
        assertTrue(server.committed.await(10, TimeUnit.SECONDS))
        run.node(E5dJourneyPreview.FREE_ROOT_TAG, 30_000)
        assertEquals("Empty", command("inspect").getString("destination"))
        assertEquals(0, server.deletes.get())
        assertTrue("B" in server.rows())
    }

    @Test fun beforeQDeathThenSeededQDeath() {
        assertTrue(command("probe").getBoolean("public"))
        command("hold")
        restart()
        run.node(E5dJourneyPreview.FREE_ROOT_TAG, 30_000)
        assertEquals(0, server.deletes.get())
        command("seed-q")
        restart(tap = true)
        run.waitText("계정 삭제 대기 중")
        assertEquals(0, command("inspect").optInt("free-start"))
        assertEquals(0, command("inspect").optInt("tap-intake"))
        assertEquals(0, command("inspect").optInt("normal-root"))
        val active = command("probe")
        assertFalse(active.getBoolean("protected"))
        assertFalse(active.getBoolean("public"))
        assertEquals(setOf("B"), server.rows())
    }

    @Test fun corruptAndIoFailurePreserveSourceAndRetry() {
        val control = command("probe")
        assertTrue(control.getBoolean("public"))
        command("corrupt")
        val bytes = command("inspect").getString("source")
        repeat(2) {
            restart()
            run.waitText("삭제 상태를 확인할 수 없습니다")
            run.waitText("지원 안내")
            run.device.findObject(By.text("지원 안내")).click()
            run.waitText("fxi.app.kr@gmail.com")
            assertEquals(bytes, command("inspect").getString("source"))
            val baseline = E5dJourneyTraffic.server(run.client.dump(nonce).lines, 0).size
            val refused = command("probe")
            assertFalse(refused.getBoolean("public"))
            assertFalse(refused.getBoolean("protected"))
            assertEquals(baseline, E5dJourneyTraffic.server(run.client.dump(nonce).lines, 0).size)
            assertEquals(0, command("inspect").optInt("normal-root"))
            assertEquals(0, command("inspect").optInt("free-start"))
        }
        command("absent")
        command("io-failure")
        val reads = command("inspect").getInt("read-complete")
        command("retry")
        until("failed read completed") { command("inspect").getInt("read-complete") > reads }
        assertEquals("Recovery", command("inspect").getString("destination"))
        run.waitText("다시 읽기")
        command("absent")
        run.device.findObject(By.text("다시 읽기")).click()
        run.node(E5dJourneyPreview.FREE_ROOT_TAG, 30_000)
        command("io-failure")
        command("retry")
        run.waitText("삭제 상태를 확인할 수 없습니다")
        command("absent")
        command("seed-q")
        command("retry")
        run.waitText("계정 삭제 대기 중")
    }

    @Test fun ambiguousPostWithoutOrderProofCannotDelete() = lost(false, false)
    @Test fun orderedDeleteBeforeDelayedPostLeavesNoRow() = lost(true, false)
    @Test fun orderedPostBeforeDeleteLeavesNoRow() = lost(true, true)

    @Test fun newPidCannotSettleAnUnknownRegistration() {
        lost(false, false)
        restart()
        run.node(E5dJourneyPreview.FREE_ROOT_TAG, 30_000)
        command("hold")
        drain()
        assertFalse(command("joined").getBoolean("allowed"))
        assertEquals(0, server.deletes.get())
        assertEquals(setOf("A", "B"), server.rows())
    }

    private fun lost(ordered: Boolean, commitFirst: Boolean) {
        premium()
        server.delayPost = true
        server.loseReply = true
        server.ordered = ordered
        val before = done()
        rotate()
        assertTrue(server.received.await(10, TimeUnit.SECONDS))
        until("client has returned without knowing the commit") { done() > before }
        if (commitFirst) {
            server.release.countDown()
            assertTrue(server.committed.await(10, TimeUnit.SECONDS))
        }
        command("hold")
        drain(ordered)
        assertEquals(ordered, command("joined").getBoolean("allowed"))
        assertEquals(if (ordered) 1 else 0, server.deletes.get())
        server.release.countDown()
        assertTrue(server.committed.await(10, TimeUnit.SECONDS))
        val expectedRows = if (ordered) setOf("B") else setOf("A", "B")
        assertEquals(expectedRows, server.rows())
        assertEquals(expectedRows, server.accountRows())
        val post = "POST /api/register-device"
        val delete = "DELETE /api/user/me/ordered"
        val expected = when {
            !ordered -> listOf(post)
            commitFirst -> listOf(post, delete)
            else -> listOf(delete, post)
        }
        assertEquals(expected, server.commits().takeLast(expected.size))
    }
}
