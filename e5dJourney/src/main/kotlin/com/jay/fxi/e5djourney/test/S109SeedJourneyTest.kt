package com.jay.fxi.e5djourney.test

import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.uiautomator.By
import androidx.test.uiautomator.StaleObjectException
import androidx.test.uiautomator.UiObject2
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * S10-9 L2 seed (`R4c/S10/s10_9/l2_seed_design.astra.r1.from_log.md`, O3), rescoped by
 * `R4c/S10/s10_9/l2_restart_retirement.astra.r1.from_log.md`: a PID that used premium ends with a recovery intent per axis,
 * so the next start is not clean (`ANDROID_V2_PLAN.md` post-freeze 14). That start retires the namespace PID 1's seeds were
 * stored under; nothing of them is read or shown, and only live answers fill the screen after a fresh approval. Then the same
 * PID goes offline, and a PID that starts offline enters premium on its own once the network and the fixture answer again.
 * Showing a stored seed under `저장된 환율 · 최신 데이터 확인 중` is not this journey's: no start after a premium PID reaches it.
 *
 * 1. PID 1 (a cleared installation, the fixture's `u1`) reaches premium through the real paths; the topic last-known store
 *    and the GENERAL graph store write the seeds. They, and PID 1's recovery intent for each axis's epoch, are read back from
 *    the files as the app's own user, never through the stores' read paths. With no journal left, PID 1 stores three marks
 *    for the next PID: count display reads ([SEED_OBSERVE]), hold every live answer ([SEED_HOLD_LIVE]) and hold every
 *    entitlements request (D1's hold).
 * 2. PID 2: every held entitlements request is answered active, one at a time, and before each answer nothing is read or
 *    shown.
 * 3. PID 2 is approved for the same owner under a new epoch on both axes. Its first `allowed=true`, for `u1` as both binding
 *    and stored owner, follows in order the completed settlement pass, the fresh floor it set and a premium answer to a query
 *    started after that floor whose held request was released while its client still waited. PID 1's topic seed, graph files
 *    and intents are gone and no journal is left. The reads begin only after the coordinator published `allowed=true`, each for
 *    `u1` and the new epoch. With every topic snapshot, WebSocket acknowledgement and graph tab answer held, no price, chart or stored-price
 *    banner is shown; once released (well inside the client's timeouts) the live answers are sent and the live price and chart
 *    are shown. Judged after the release on the same record, nothing before the mark `release-live` wrote there before it let
 *    any held answer go was a live answer sent, the KB price or a chart published, and a holder published the USD chart after
 *    the live USD graph answer was sent. No screen of PID 2 carries the stored-price banner.
 * 4. The same PID in airplane mode shows the same price under `오프라인 모드`.
 * 5. PID 3 starts in airplane mode with every entitlements request cut (at least one is): it reaches `Pending` with nothing read or shown for
 *    [OFFLINE_WATCH_MILLIS]. Then the network comes back, the fixture answers active and connects again, and with no tap,
 *    refresh or relaunch the same PID enters premium through the coordinator's own retry, under an epoch other than PID 2's
 *    (PID 2 used premium too). That the network's return itself caused the retry is not observed. Judged afterwards on the
 *    whole record, neither the KB price nor a chart was published before PID 3's first `allowed=true`.
 *
 * Read counts are calls of the two stores' read methods (`l2-read-` points), not disk reads. The chart line is a premium graph
 * holder's publication (its `l2-chart` point, just before the holder publishes the final state it returns to the screen): each
 * holder's first one and every later change of whether it carries a chart, recorded as it is made, from the PID's start
 * (`installed`, before any Activity: [assertObservedFromStart]). The screen line is the premium consumer's published state,
 * recorded from `arm`: the consumer exists only once the topic owner has started, and its listener is given the consumer's
 * state when it is added, so a screen state published and replaced before `arm` is not in the record. The price row and chart
 * are also read on screen.
 */
@RunWith(AndroidJUnit4::class)
class S109SeedJourneyTest {
    private val run = E5dJourneyRun()
    private val preview = E5dJourneyPreview(run)
    private lateinit var nonce: String

    private data class Ticket(val ticket: Long, val ageMillis: Long, val order: Long, val premium: Boolean)

    /** PID 1's process and the two epochs its seeds and intents are under. */
    private data class Seeded(val process: JSONObject, val epoch: String, val capabilityEpoch: String)

    private fun seed(action: String): JSONObject = run.client.ack("seed", nonce) { putExtra("action", action) }

    private fun d1(action: String, args: android.content.Intent.() -> Unit = {}): JSONObject =
        run.client.ack("d1", nonce) { putExtra("action", action); args() }

    private fun access(): JSONObject = run.client.ack("access", nonce)

    private fun state(): String = access().getJSONObject("ownedAfter").getString("state")

    private fun inFlight(): Set<Long> =
        access().getJSONObject("diagnostics").getJSONArray("inFlightOrders").let { a -> List(a.length()) { a.getLong(it) }.toSet() }

    private fun lines() = E5dJourneyTraffic.parse(run.client.dump(nonce).lines)

    private fun shell(command: String) = run.device.executeShellCommand(command).trim()

    private fun until(label: String, timeoutMillis: Long = 60_000, predicate: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + timeoutMillis
        while (!predicate()) {
            check(SystemClock.elapsedRealtime() < deadline) {
                "$label — seed: ${runCatching { seed("inspect").toString() }.getOrDefault("?")}; " +
                    "access: ${runCatching { access().toString() }.getOrDefault("?")}; screen: ${run.describeScreen()}"
            }
            SystemClock.sleep(100)
        }
    }

    /** The running process: its discovery, after its activity is up (the control answers ACCESS only then). */
    private fun adopt(): JSONObject {
        // Right after a death the platform may still hand out the dead provider for a moment (DeadObjectException).
        val deadline = SystemClock.elapsedRealtime() + 20_000
        var found: JSONObject? = null
        while (found == null) {
            found = try {
                run.discover()
            } catch (refused: IllegalStateException) {
                val text = refused.message.orEmpty() + " " + refused.cause?.message.orEmpty()
                if (listOf("DeadObject", "no provider").none { it in text } || SystemClock.elapsedRealtime() > deadline) throw refused
                SystemClock.sleep(300)
                null
            }
        }
        nonce = found.getString("nonce")
        until("the process is ready") { runCatching { access() }.isSuccess }
        return found
    }

    /** A script run by the shell as the app's own user, in its data directory: its stdout, with nothing on stderr. */
    private fun asApp(script: String): String {
        check(Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) { "premise: the journey reads stderr (API 31+)" }
        val (out, input, err) = run.instrumentation.uiAutomation.executeShellCommandRwe("run-as ${E5dJourneyControlClient.PACKAGE} sh")
        ParcelFileDescriptor.AutoCloseOutputStream(input).use { it.write(script.toByteArray()) }
        val stdout = ParcelFileDescriptor.AutoCloseInputStream(out).use { it.readBytes().decodeToString() }
        val stderr = ParcelFileDescriptor.AutoCloseInputStream(err).use { it.readBytes().decodeToString() }
        assertEquals("premise: the shell wrote nothing to stderr", "", stderr)
        return stdout.trim()
    }

    private fun hex(value: String) = value.toByteArray(Charsets.UTF_8).joinToString("") { "%02x".format(it) }

    /** Whether [file] (relative to the data directory) holds [text], read as bytes by the app's own user. */
    private fun holds(file: String, text: String): Boolean {
        check(SAFE.matches(text)) { "premise: '$text' is safe inside single quotes" }
        return asApp("if [ -f '$file' ] && grep -a -q -F '$text' '$file'; then echo yes; else echo no; fi\n") == "yes"
    }

    /** Whether any file is left under [dir] (relative to the data directory), read by the app's own user. */
    private fun filesUnder(dir: String): Boolean {
        check(SAFE.matches(dir)) { "premise: '$dir' is safe inside single quotes" }
        return asApp("if [ -d '$dir' ] && [ -n \"\$(find '$dir' -type f)\" ]; then echo yes; else echo no; fi\n") == "yes"
    }

    private fun topicKey(epoch: String) = "topic_last_known_${hex(UID)}_${hex(epoch)}_FX_USD"

    private fun graphDir(epoch: String) = "$GRAPH_ROOT/${hex(UID)}/${hex(epoch)}"

    /** A recovery intent row as the access record stores it (`recovery_intent_v1`). */
    private fun intent(axis: String, target: String) = "\"ownerUid\":\"$UID\",\"axis\":\"$axis\",\"targetEpoch\":\"$target\""

    private fun texts(node: UiObject2): List<String> = listOfNotNull(node.text) + node.children.flatMap { texts(it) }

    /** The fixture's KB price drawn in its premium row. */
    private fun priceShown(): Boolean {
        repeat(3) {
            try {
                return run.device.findObject(By.res("premium_row_kb"))?.let { KB_PRICE in texts(it) } ?: false
            } catch (stale: StaleObjectException) {
                SystemClock.sleep(100)
            }
        }
        error("the KB row kept changing while it was read")
    }

    /** The graph host's chart, read where the app keeps it. */
    private fun graphExposed(): Boolean = run.client.ack("s105", nonce) { putExtra("action", "graph-use") }.getBoolean("exposed")

    private fun bannerShown(text: String) = run.onScreen(By.textContains(text)).isNotEmpty()

    private fun reads(answer: JSONObject = seed("inspect")): Map<String, Int> =
        answer.getJSONObject("reads").let { o -> o.keys().asSequence().associateWith { o.getInt(it) } }

    private fun held(): List<Ticket> = d1("inspect").getJSONArray("held").let { array ->
        List(array.length()) { i ->
            array.getJSONObject(i).let { Ticket(it.getLong("ticket"), it.getLong("ageMillis"), it.getLong("order"), it.getBoolean("premium")) }
        }
    }

    /** The chart lines in [record] whose holder published a chart. */
    private fun chartsShown(record: List<E5dJourneyTraffic.Line>): List<String> =
        record.filter { it.stream == "seed" && it.text.startsWith("chart ") && it.text.endsWith(" shown=true") }.map { "${it.sequence} ${it.text}" }

    /**
     * The chart record covers PID [pid] from before its first Activity: the seed was installed once, at the PID's start (the
     * chart observer with it), and every Activity was created after that. Otherwise an empty chart record would prove nothing.
     */
    private fun assertObservedFromStart(label: String, pid: Int) {
        val record = lines().filter { it.stream == "seed" }
        val trail = record.map { "${it.sequence} ${it.text}" }
        val installed = record.filter { it.text.startsWith("installed ") }
        assertEquals("$label: the seed was installed once, at its start: $trail", listOf("installed pid=$pid"), installed.map { it.text })
        val activities = record.filter { it.text.startsWith("activity ") }
        assertTrue("$label: an Activity was created: $trail", activities.isNotEmpty())
        assertTrue("$label: every Activity was created after the install: $trail", activities.all { it.sequence > installed.single().sequence })
    }

    /** Arms this PID's access, screen and D1 records; the screen listener is given the consumer's state when it is added. */
    private fun arm(label: String) {
        val armed = seed("arm")
        check(armed.getBoolean("armed") && armed.getBoolean("screenArmed")) { "premise: $label's records are armed: $armed" }
        d1("arm")
    }

    /** The lines of [record] before [sequence] where the premium screen published the KB price or a holder a chart. */
    private fun shownBefore(record: List<E5dJourneyTraffic.Line>, sequence: Int): List<String> {
        val early = record.filter { it.sequence < sequence }
        val priced = early.filter { it.stream == "seed" && it.text.startsWith("screen ") && "kb=$KB_RATE" in it.text }
        return priced.map { "${it.sequence} ${it.text}" } + chartsShown(early)
    }

    /** Nothing of the seed is read or shown, and no premium answer is in force. */
    private fun assertNothingShown(label: String) {
        assertNotEquals("$label: access", "PremiumConfirmed", state())
        assertEquals("$label: display reads", emptyMap<String, Int>(), reads())
        assertFalse("$label: a premium KB row on screen", run.device.hasObject(By.res("premium_row_kb")))
        assertFalse("$label: an adopted graph", graphExposed())
        val record = lines()
        val shown = record.filter { it.stream == "seed" && it.text.startsWith("screen ") && "kb=$KB_RATE" in it.text }
        assertEquals("$label: a published screen with the KB price", emptyList<String>(), shown.map { "${it.sequence} ${it.text}" })
        assertEquals("$label: a published chart", emptyList<String>(), chartsShown(record))
    }

    /**
     * The first allowed publication is for [UID] as both the binding and the stored owner, and follows in order the completed
     * settlement pass, the fresh floor it set and a premium answer to a query started after that floor, one of [aliveOrders]
     * (the queries whose held requests were released while their clients still waited).
     */
    private fun assertFreshApproval(label: String, aliveOrders: Set<Long>) {
        val record = lines()
        val allowed = record.firstOrNull { it.stream == "seed" && it.text.startsWith("access ") && " allowed=true " in it.text }
            ?: throw AssertionError("$label: no allowed publication")
        assertTrue("$label: the allowed publication is for $UID as binding and owner: ${allowed.text}",
            " uid=$UID " in allowed.text && " owner=$UID " in allowed.text)
        val before = record.filter { it.stream == "d1" && it.sequence < allowed.sequence }
        val trail = before.map { "${it.sequence} ${it.text}" }
        val completed = before.firstOrNull { it.text == "settlement pass Completed" }
            ?: throw AssertionError("$label: no completed settlement pass before ${allowed.sequence}: $trail")
        val floorLine = before.lastOrNull { it.sequence > completed.sequence && it.text.startsWith("fresh floor=") }
            ?: throw AssertionError("$label: no fresh floor after the completed pass: $trail")
        val floor = floorLine.text.removePrefix("fresh floor=").toLong()
        val answer = before.lastOrNull { it.sequence > floorLine.sequence && ANSWER_ACTIVE.matches(it.text) }
            ?: throw AssertionError("$label: no premium answer after the fresh floor: $trail")
        val order = answer.text.removePrefix("answer order=").substringBefore(' ').toLong()
        assertTrue("$label: the premium answer's query $order started after the floor $floor: $trail", order > floor)
        assertTrue("$label: the premium answer's query $order was released while its client waited $aliveOrders: $trail",
            order in aliveOrders)
    }

    /**
     * Every display read this PID recorded began after the coordinator published `allowed=true`, and each read and the
     * snapshot it saw are for [uid] and [epoch]. Returns the sequence of the first allowed publication.
     */
    private fun assertReadsAfterApproval(label: String, uid: String, epoch: String): Int {
        val record = lines().filter { it.stream == "seed" }
        val allowed = record.firstOrNull { it.text.startsWith("access ") && " allowed=true " in it.text }
        checkNotNull(allowed) { "$label: no allowed publication: ${record.map { it.text }}" }
        val readLines = record.filter { it.text.startsWith("read ") }
        assertTrue("$label: both stores were read: ${readLines.map { it.text }}",
            readLines.any { it.text.startsWith("read topic ") } && readLines.any { it.text.startsWith("read graph ") })
        for (read in readLines) {
            assertTrue("$label: read ${read.sequence} after the allowed publication ${allowed.sequence}: ${read.text}", read.sequence > allowed.sequence)
            val key = read.text.removePrefix("read ").substringBefore(" access=")
            assertTrue("$label: the read's key is $uid/$epoch: ${read.text}",
                key == "topic $uid $epoch" || key == "graph $uid $epoch usd 1d")
            assertTrue("$label: the read saw $uid, epoch $epoch, allowed: ${read.text}",
                " uid=$uid " in read.text && " epoch=$epoch " in read.text && " allowed=true " in read.text)
        }
        return allowed.sequence
    }

    @Before fun setup() {
        preview.endProcess()
        assertEquals("premise: the installation is cleared", "Success", shell("pm clear ${E5dJourneyControlClient.PACKAGE}"))
        assertEquals("premise: airplane mode is off", "0", shell("settings get global airplane_mode_on"))
    }

    @After fun cleanup() {
        try {
            runCatching { shell("cmd connectivity airplane-mode disable") }
            if (::nonce.isInitialized) runCatching { seed("clear"); d1("clear") }
            runCatching { preview.endProcess() }
            runCatching { shell("pm clear ${E5dJourneyControlClient.PACKAGE}") }
        } finally {
            run.close()
        }
    }

    @Test fun aRestartAfterPremiumRetiresTheSeedAndShowsOnlyLiveAfterTheFreshApproval_andOfflineStartsRecoverOnTheirOwn() {
        try {
            val seeded = writeSeed()
            Log.i(TAG, "PID 1 epoch=${seeded.epoch} capabilityEpoch=${seeded.capabilityEpoch}")
            val second = coldStart(seeded.process)
            val epoch = retired(seeded)
            offline()
            offlineStart(second, epoch)
        } catch (thrown: Throwable) {
            // Every line of the failing PID, before the cleanup ends it.
            if (::nonce.isInitialized) run.collect(nonce, thrown)
            throw thrown
        }
    }

    /** Scene 1: PID 1 writes both seeds through the real writers and leaves its intents, then stores the next PID's marks. */
    private fun writeSeed(): Seeded {
        run.launch()
        val first = adopt()
        until("PID 1: FreeConfirmed") { state() == "FreeConfirmed" }
        run.client.ack("answer", nonce) { putExtra("arg", "active") }
        run.client.ack("local-premium", nonce)
        until("PID 1: premium") { state() == "PremiumConfirmed" && preview.premiumShown() }
        until("PID 1: the fixture's KB price is drawn") { priceShown() }
        until("PID 1: the USD 1d graph is adopted") { graphExposed() }
        val owner = seed("inspect").getJSONObject("access")
        assertEquals("PID 1: the fixture's user", UID, owner.getString("uid"))
        val epoch = owner.getString("epoch")
        val capabilityEpoch = owner.getString("capabilityEpoch")
        until("PID 1: the topic seed is stored", 30_000) { holds(TOPIC_FILE, topicKey(epoch)) && holds(TOPIC_FILE, TOPIC_QUOTE) }
        val graphFile = "${graphDir(epoch)}/${hex("usd")}/1d.json"
        until("PID 1: the graph seed is stored", 30_000) { holds(graphFile, "\"uid\":\"$UID\",\"user_access_epoch\":\"$epoch\",\"tab\":\"usd\",\"period\":\"1d\"") }
        val journal = JSONObject(d1("inspect").getString("journal"))
        assertFalse("PID 1: no unsettled journal: $journal", journal.getBoolean("present"))
        // Premium use opened each axis under a stored recovery intent (post-freeze 14); a PID that ends now has not settled them.
        for ((axis, target) in listOf("USER" to epoch, "CAPABILITY" to capabilityEpoch)) {
            assertTrue("PID 1: a recovery intent for $axis $target is stored", holds(ACCESS_FILE, intent(axis, target)))
        }
        val marks = seed("prepare-cold")
        assertTrue("PID 1: the next PID's marks are stored: $marks", marks.getBoolean("observe") && marks.getBoolean("holdLive"))
        assertTrue("PID 1: the entitlements hold is stored", d1("inspect").getBoolean("holdEntitlements"))
        run.collect(nonce, null)
        preview.endProcess()
        return Seeded(first, epoch, capabilityEpoch)
    }

    /** Scene 2: PID 2 reads and shows nothing until a held answer opens access. Returns PID 2. */
    private fun coldStart(first: JSONObject): JSONObject {
        run.launch()
        val second = adopt()
        assertNotEquals("a new process", first.getInt("pid"), second.getInt("pid"))
        assertNotEquals(first.getString("nonce"), second.getString("nonce"))
        assertObservedFromStart("PID 2", second.getInt("pid"))
        arm("PID 2")
        assertNothingShown("PID 2 before any answer")
        run.client.ack("answer", nonce) { putExtra("arg", "active") }
        val answered = LinkedHashSet<Long>()
        val aliveOrders = LinkedHashSet<Long>()
        until("PID 2: premium after a held answer", 120_000) {
            if (state() == "PremiumConfirmed") return@until true
            val next = held().firstOrNull { it.ticket !in answered } ?: return@until false
            assertNothingShown("PID 2 before the answer to ${next.ticket}")
            val alive = next.order >= 0 && next.ageMillis < ALIVE_MILLIS && next.order in inFlight()
            val released = d1("release") { putExtra("ticket", next.ticket) }
            assertTrue("PID 2: released ${next.ticket}: $released", released.getBoolean("released"))
            answered += next.ticket
            if (alive) aliveOrders += next.order
            Log.i(TAG, "PID 2 answered $next alive=$alive $released")
            if (alive) until("PID 2: query ${next.order} has ended") { next.order !in inFlight() }
            false
        }
        assertFreshApproval("PID 2", aliveOrders)
        return second
    }

    /**
     * Scene 3: PID 1's unsettled end retired its namespace before PID 2's access opened. With every live answer held nothing of
     * the seed is read or shown; once released, the live answers fill the screen. Returns PID 2's approved epoch.
     */
    private fun retired(seeded: Seeded): String {
        until("PID 2: the premium Root") { preview.premiumShown() }
        val owner = seed("inspect").getJSONObject("access")
        assertEquals("PID 2: the same owner", UID, owner.getString("uid"))
        val epoch = owner.getString("epoch")
        assertNotEquals("PID 2: a new USER epoch", seeded.epoch, epoch)
        assertNotEquals("PID 2: a new CAPABILITY epoch", seeded.capabilityEpoch, owner.getString("capabilityEpoch"))
        // Every live path has a held answer and both stores were read before any answer is released.
        until("PID 2: both stores read and each live path held", ALIVE_MILLIS) {
            val record = lines().filter { it.stream == "seed" }
            val held = record.filter { it.text.startsWith("held ") }.map { it.text }
            HELD_PATHS.all { path -> held.any { path in it } } &&
                record.any { it.text.startsWith("read topic ") } && record.any { it.text.startsWith("read graph ") }
        }
        assertReadsAfterApproval("PID 2", UID, epoch)
        assertFalse("PID 2: no price drawn while live is held", priceShown())
        assertFalse("PID 2: no chart adopted while live is held", graphExposed())
        assertFalse("PID 2: no stored-price banner while live is held", bannerShown(REFRESHING))
        val before = lines()
        val sent = before.filter { line -> LIVE_SENT.any { it.matches("${line.stream} ${line.text}") } }
        assertEquals("PID 2: no live answer was sent while held", emptyList<String>(), sent.map { "${it.sequence} ${it.text}" })
        val shown = before.filter { it.stream == "seed" && it.text.startsWith("screen ") && "kb=$KB_RATE" in it.text }
        assertEquals("PID 2: a published screen with the KB price while held", emptyList<String>(), shown.map { "${it.sequence} ${it.text}" })
        assertEquals("PID 2: a published chart before the release", emptyList<String>(), chartsShown(before))
        val release = seed("release-live")
        Log.i(TAG, "PID 2 live release: $release")
        // A hold past this is past the client's own read timeout (15 s): the run cannot say which answer the client took.
        check(release.getLong("ageMillis") in 0 until ALIVE_MILLIS) { "premise (UNDECIDED): the live answers were held ${release.getLong("ageMillis")} ms" }
        val mark = before.last().sequence
        until("PID 2: the live answers are sent") {
            val after = lines().filter { it.sequence > mark }
            LIVE_SENT.all { rule -> after.any { rule.matches("${it.stream} ${it.text}") } }
        }
        // The release's boundary in the same record: the one mark `release-live` wrote before it let any held answer go.
        // `before` ended earlier than the release, so what lies between them is judged here, after the fact.
        val released = lines()
        val trail = released.map { "${it.sequence} ${it.text}" }
        val marks = released.filter { it.stream == "seed" && it.text.startsWith("release-live ") }
        assertEquals("PID 2: one release-live mark: $trail", 1, marks.size)
        val boundary = marks.single().sequence
        assertTrue("PID 2: the release-live mark follows the record read before the release: $trail", boundary > mark)
        val letGoEarly = released.filter { it.stream == "seed" && it.text.startsWith("released ") && it.sequence < boundary }
        assertEquals("PID 2: a held answer let go before the release-live mark", emptyList<String>(), letGoEarly.map { "${it.sequence} ${it.text}" })
        val sentEarly = released.filter { line -> line.sequence < boundary && LIVE_SENT.any { it.matches("${line.stream} ${line.text}") } }
        assertEquals("PID 2: a live answer sent before the release", emptyList<String>(), sentEarly.map { "${it.sequence} ${it.text}" })
        assertEquals("PID 2: the KB price or a chart published before the release", emptyList<String>(), shownBefore(released, boundary))
        until("PID 2: the live price is drawn") { priceShown() }
        until("PID 2: the live graph is adopted") { graphExposed() }
        until("PID 2: a holder published the USD chart after the live USD graph answer") {
            val record = lines()
            val answered = record.firstOrNull { it.sequence > boundary && USD_GRAPH_SENT.matches("${it.stream} ${it.text}") }
            answered != null && chartsShown(record.filter { it.sequence > answered.sequence }).any { " tab=usd " in it }
        }
        val screens = lines().filter { it.stream == "seed" && it.text.startsWith("screen ") }.map { it.text }
        assertTrue("PID 2: the published screen shows the live KB price: $screens", screens.any { " owner=$UID/" in it && "kb=$KB_RATE" in it })
        assertTrue("PID 2: no screen carries the stored-price banner: $screens", screens.none { "banner=$REFRESHING" in it })
        // The purge completed before PID 2's access opened; read after the release so the hold stays short.
        assertFalse("PID 2: PID 1's topic seed is purged", holds(TOPIC_FILE, topicKey(seeded.epoch)))
        assertFalse("PID 2: no graph file is left under PID 1's epoch", filesUnder(graphDir(seeded.epoch)))
        for ((axis, target) in listOf("USER" to seeded.epoch, "CAPABILITY" to seeded.capabilityEpoch)) {
            assertFalse("PID 2: PID 1's $axis intent is settled", holds(ACCESS_FILE, intent(axis, target)))
        }
        val journal = JSONObject(d1("inspect").getString("journal"))
        assertFalse("PID 2: no purge journal is left: $journal", journal.getBoolean("present"))
        return epoch
    }

    /** Scene 4: the approved PID in airplane mode keeps the same price under the offline banner. */
    private fun offline() {
        shell("cmd connectivity airplane-mode enable")
        until("airplane mode is on") { shell("settings get global airplane_mode_on") == "1" }
        until("PID 2: no default network") { !seed("inspect").getBoolean("network") }
        until("PID 2: the offline banner") { bannerShown(OFFLINE) }
        assertEquals("the same process", nonce, run.discover().getString("nonce"))
        assertTrue("PID 2 offline: the premium Root", preview.premiumShown())
        assertTrue("PID 2 offline: the same price", priceShown())
        shell("cmd connectivity airplane-mode disable")
        until("airplane mode is off") { shell("settings get global airplane_mode_on") == "0" }
        until("PID 2: the network is back") { seed("inspect").getBoolean("network") }
    }

    /**
     * Scene 5: PID 3 starts offline with entitlements cut, waits in Pending, and enters premium on its own afterwards, under an
     * epoch other than PID 2's [previousEpoch] (PID 2 used premium, so its end is not clean either).
     */
    private fun offlineStart(second: JSONObject, previousEpoch: String) {
        val marks = seed("prepare-offline")
        assertTrue("PID 2: the offline start's marks are stored: $marks", marks.getBoolean("observe") && marks.getBoolean("cut") && !marks.getBoolean("holdLive"))
        assertFalse("PID 2: no entitlements hold for PID 3", d1("inspect").getBoolean("holdEntitlements"))
        run.collect(nonce, null)
        shell("cmd connectivity airplane-mode enable")
        until("airplane mode is on") { shell("settings get global airplane_mode_on") == "1" }
        preview.endProcess()
        run.launch()
        val third = adopt()
        assertNotEquals("a new process", second.getInt("pid"), third.getInt("pid"))
        assertObservedFromStart("PID 3", third.getInt("pid"))
        arm("PID 3")
        assertFalse("PID 3: no default network", seed("inspect").getBoolean("network"))
        until("PID 3: Pending after the cut requests", 60_000) { state().startsWith("Pending(") }
        val watched = SystemClock.elapsedRealtime()
        while (SystemClock.elapsedRealtime() - watched < OFFLINE_WATCH_MILLIS) {
            assertNothingShown("PID 3 offline")
            SystemClock.sleep(500)
        }
        val cut = lines().count { it.stream == "http" && it.text.startsWith("GET /api/entitlements ") && it.text.endsWith(" -> cut") }
        Log.i(TAG, "PID 3: entitlements requests cut while offline: $cut")
        assertTrue("PID 3: at least one entitlement request was cut while offline", cut > 0)
        shell("cmd connectivity airplane-mode disable")
        until("airplane mode is off") { shell("settings get global airplane_mode_on") == "0" }
        until("PID 3: the network is back") { seed("inspect").getBoolean("network") }
        run.client.ack("answer", nonce) { putExtra("arg", "active") }
        val connected = preview.phase(nonce, "seed-connect")
        seed("connect")
        // No tap, refresh or relaunch from here: only the coordinator's own retry may bring premium.
        until("PID 3: premium through the coordinator's retry", 120_000) { state() == "PremiumConfirmed" }
        val after = lines().filter { it.sequence > connected }
        assertTrue("PID 3: a fresh premium request was answered active after the connect",
            after.any { it.stream == "http" && it.text == "GET /api/entitlements q=fresh_premium=true -> entitlements active rev=1" })
        assertTrue("PID 3: the coordinator took a premium active answer after the connect: ${after.filter { it.stream == "d1" }.map { it.text }}",
            after.any { it.stream == "d1" && ANSWER_ACTIVE.matches(it.text) })
        until("PID 3: the premium Root") { preview.premiumShown() }
        until("PID 3: the price is drawn") { priceShown() }
        assertEquals("the same process", third.getString("nonce"), run.discover().getString("nonce"))
        val owner = seed("inspect").getJSONObject("access")
        assertEquals("PID 3: the same owner", UID, owner.getString("uid"))
        val epoch = owner.getString("epoch")
        assertNotEquals("PID 3: a new USER epoch", previousEpoch, epoch)
        val allowedAt = assertReadsAfterApproval("PID 3", UID, epoch)
        // The offline watch read the record every 500 ms; this judges the whole start up to the approval, after the fact.
        assertEquals("PID 3: the KB price or a chart published before the first allowed publication",
            emptyList<String>(), shownBefore(lines(), allowedAt))
        run.collect(nonce, null)
    }

    private companion object {
        const val TAG = "S109Seed"
        const val UID = "u1"

        /** The fixture's KB rate (`snapshot-fx-usd-krw.json`) as the rate row draws it, and as the screen state holds it. */
        const val KB_PRICE = "1388.10"
        const val KB_RATE = "1388.1"

        const val TOPIC_FILE = "files/datastore/fxi_topic_last_known.preferences_pb"
        const val ACCESS_FILE = "files/datastore/fxi_access_epoch.preferences_pb"
        const val TOPIC_QUOTE = "\"source\":\"kb\",\"asset\":\"usd-krw\",\"rate\":1388.1"
        const val GRAPH_ROOT = "no_backup/graph_v2/general"

        const val REFRESHING = "저장된 환율 · 최신 데이터 확인 중"
        const val OFFLINE = "오프라인 모드"

        /** Well inside the app's 15 s read timeout: a request held this long still has its client waiting. */
        const val ALIVE_MILLIS = 12_000L

        /** How long the offline start is watched in Pending (R4's screen observation). */
        const val OFFLINE_WATCH_MILLIS = 15_000L

        /** Text the journey puts inside single quotes in a shell script. */
        val SAFE = Regex("""[A-Za-z0-9_.:,"/ -]+""")

        /** What the seed records holding: a topic snapshot, the WebSocket acknowledgement and the USD 1d graph tab. */
        val HELD_PATHS = listOf("GET /api/v2/topics/snapshot ", " ack request=", "GET /api/v2/graph/tab q=period=1d&tab=usd")

        /** The USD 1d graph tab answer as the fixture server records sending it. */
        val USD_GRAPH_SENT = Regex("""http GET /api/v2/graph/tab q=period=1d&tab=usd -> graph-tab usd 1d""")

        /** The live answers: none while held, each at least once after the release. */
        val LIVE_SENT = listOf(
            Regex("""http GET /api/v2/topics/snapshot .* -> topic-snapshot .*"""),
            Regex("""ws conn=\d+ send ack .* -> true"""),
            Regex("""ws conn=\d+ send snapshot .* -> true"""),
            USD_GRAPH_SENT
        )

        val ANSWER_ACTIVE = Regex("""answer order=\d+ intent=FORCE_PREMIUM active=true""")
    }
}
