package com.jay.fxi.e5djourney.test

import android.os.Build
import android.os.DeadObjectException
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.util.Base64
import android.util.Log
import android.util.Xml
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.StaleObjectException
import androidx.test.uiautomator.UiObject2
import java.io.StringReader
import java.nio.ByteBuffer
import java.security.MessageDigest
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.xmlpull.v1.XmlPullParser

/**
 * P3i-6b D1 (design r2 §17, the one new device journey): an upgrade from v1.2.2 through the release-like start path.
 *
 * Before the app's first process the journey writes the v1.2.2 capture of every app-owned store ([V122_FILES]: S10-9 L1,
 * written by that app's own writers on API 32 with networking off; provenance in
 * `R4c/S10/s10_9/l1_capture/manifest.r1.json`) into a cleared installation, with no access-epoch file, as that app left
 * it. The settled PID 2 must have retired the rate and last-bank keys, both graph cache files, the graph and bank
 * preference stores and the legacy push registration, and kept the news cache and the permission flag byte for byte;
 * the legacy push token never comes back, not even after the fresh approval. It also stores two holds: the app's settlement passes are
 * answered without running, and every `/api/entitlements` request is held at the fixture server until the journey releases
 * its ticket. Each ticket carries the query order the fixture read when the request arrived; the journey uses that reading
 * to choose what to release and to find the coordinator's answer to the fresh request, and the reading stays an estimate.
 * The late check does not use it: the journey reads the floors the settlement sets and the answers the coordinator takes
 * from the coordinator's own lines, written under its lock.
 *
 * - PID 1 shows no use while the obligation stands, and dies while a held request's query is still alive in the client.
 * - PID 2 opens the same storage. The journey turns the answer active and releases the settlement. Every held request whose
 *   query started before the settlement's floor is answered, and none opens use; the coordinator takes at least one premium
 *   active answer to a query below a floor it had already set. The fresh request is a premium request whose query started
 *   after every floor set before the coordinator took its answer; only that answer opens graph reads and rendering, price
 *   adoption and the real requests.
 *
 * A request killed with PID 1 cannot answer late; the late answer's negative check is made in PID 2, which is alive.
 *
 * S10-9 §3-2 adds the same capture with no signed-in user from the very first start ([bV122UpgradeWithNoUserShowsOnlyTheLogin]).
 */
class P3i6bUpgradeJourneyTest {
    private val run = E5dJourneyRun()
    private val preview = E5dJourneyPreview(run)
    private lateinit var nonce: String

    /**
     * A request held at the fixture server: how long it has waited, the coordinator query that sent it (-1 when the fixture
     * could not tell), the binding epoch read with that query and whether it asks for a fresh premium decision.
     */
    private data class Ticket(val ticket: Long, val ageMillis: Long, val order: Long, val epoch: Long, val premium: Boolean)

    private fun d1(action: String, args: android.content.Intent.() -> Unit = {}): JSONObject =
        run.client.ack("d1", nonce) { putExtra("action", action); args() }

    private fun inspect() = d1("inspect")

    private fun journal(answer: JSONObject = inspect()) = JSONObject(answer.getString("journal"))

    private fun access(): JSONObject = run.client.ack("access", nonce)

    private fun state(): String = access().getJSONObject("ownedAfter").getString("state")

    /** The coordinator's queries that have started and not ended. */
    private fun inFlight(): Set<Long> =
        access().getJSONObject("diagnostics").getJSONArray("inFlightOrders").let { a -> List(a.length()) { a.getLong(it) }.toSet() }

    private fun lines() = E5dJourneyTraffic.parse(run.client.dump(nonce).lines)

    /** Each floor the settlement set, with the record sequence it was set at. */
    private fun floorsSet(record: List<E5dJourneyTraffic.Line> = lines()): List<Pair<Long, Int>> =
        record.filter { it.stream == "d1" && it.text.startsWith(FLOOR) }.map { it.text.removePrefix(FLOOR).toLong() to it.sequence }

    /** An answer the coordinator took under its lock: its query's start order and intent, whether it was active. */
    private data class Answer(val sequence: Int, val order: Long, val intent: String, val active: Boolean)

    private fun answersOf(record: List<E5dJourneyTraffic.Line>): List<Answer> = record.mapNotNull { line ->
        if (line.stream != "d1") return@mapNotNull null
        ANSWER.matchEntire(line.text)?.destructured?.let { (order, intent, active) ->
            Answer(line.sequence, order.toLong(), intent, active.toBooleanStrict())
        }
    }

    private fun until(label: String, timeoutMillis: Long = 60_000, predicate: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + timeoutMillis
        while (!predicate()) {
            check(SystemClock.elapsedRealtime() < deadline) {
                "$label — last: ${runCatching { inspect().toString() }.getOrDefault("?")}; " +
                    "access: ${runCatching { access().getJSONObject("diagnostics").toString() }.getOrDefault("?")}; " +
                    "screen: ${run.describeScreen()}"
            }
            SystemClock.sleep(100)
        }
    }

    /** Takes the running process's nonce; with [awaitReady], also waits until its activity is up. */
    private fun adopt(awaitReady: Boolean = true) {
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
        if (awaitReady) awaitReady()
    }

    // The control answers ACCESS and ANSWER only once the activity is up ("not-ready" before).
    private fun awaitReady() = until("the process is ready") { runCatching { run.client.ack("access", nonce) }.isSuccess }

    /** A script run by the shell as the app's own user, in its data directory; its stdout and stderr, each read to its end. */
    private fun asApp(script: String): Pair<String, String> = run.asApp(script)

    private fun noProcess() = run.device.executeShellCommand("pidof ${E5dJourneyControlClient.PACKAGE}").isBlank()

    // --- what counts as use --------------------------------------------------------------------------------------------

    /** Server lines that match [rules]: by default every line only a premium owner's use sends. */
    private fun useLines(from: Int = 0, rules: List<Regex> = NO_USE) =
        E5dJourneyTraffic.server(run.client.dump(nonce).lines, from).filter { line -> rules.any { it.matches("${line.stream} ${line.text}") } }

    private fun texts(node: UiObject2): List<String> = listOfNotNull(node.text) + node.children.flatMap { texts(it) }

    /** The fixture's KB price drawn in its premium row: the topic answer adopted and shown. */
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
    private fun graphExposed(): Boolean =
        run.client.ack("s105", nonce) { putExtra("action", "graph-use") }.getBoolean("exposed")

    private fun assertNoUse(label: String) {
        assertNotEquals("$label: access", "PremiumConfirmed", state())
        assertEquals("$label: requests of use", emptyList<String>(), useLines().map { "${it.sequence} ${it.stream} ${it.text}" })
        assertFalse("$label: a premium KB row on screen", run.device.hasObject(By.res("premium_row_kb")))
        assertFalse("$label: an adopted graph", graphExposed())
    }

    private fun held(answer: JSONObject = inspect()): List<Ticket> = answer.getJSONArray("held").let { array ->
        List(array.length()) { i ->
            array.getJSONObject(i).let { o ->
                Ticket(o.getLong("ticket"), o.getLong("ageMillis"), o.getLong("order"), o.getLong("epoch"), o.getBoolean("premium"))
            }
        }
    }

    private fun floors(answer: JSONObject = inspect()): List<Long> =
        answer.getJSONArray("floors").let { array -> List(array.length()) { array.getLong(it) } }

    /** The client still waits for [ticket]'s answer: its query has not ended, well inside the client's read timeout. */
    private fun alive(ticket: Ticket) = ticket.order >= 0 && ticket.ageMillis < ALIVE_MILLIS && ticket.order in inFlight()

    /**
     * Releases [ticket] with the active answer. When its query is alive, waits until the answer is served and the query has
     * ended, and gives the answer time to take effect. Then nothing may be in use.
     */
    private fun answerHeld(ticket: Ticket, label: String) {
        val live = alive(ticket)
        val released = d1("release") { putExtra("ticket", ticket.ticket) }
        assertTrue("$label: released ${ticket.ticket}: $released", released.getBoolean("released"))
        if (live) {
            until("$label: the answer to ${ticket.ticket} is served") {
                lines().any { it.stream == "http" && it.text.endsWith(" -> entitlements active rev=1 ticket=${ticket.ticket}") }
            }
            until("$label: query ${ticket.order} has ended") { ticket.order !in inFlight() }
            SystemClock.sleep(ANSWER_SETTLE_MILLIS)
        }
        Log.i(TAG, "$label: $ticket live=$live $released")
        assertNoUse("$label: after the answer to ${ticket.ticket}")
    }

    private fun cache(answer: JSONObject = inspect()) = answer.getJSONObject("cache")

    private fun keys(cache: JSONObject): Set<String> =
        cache.optJSONArray("keys")?.let { a -> List(a.length()) { a.getString(it) }.toSet() } ?: emptySet()

    /** The app's stored files as the app's own user sees them: each relative path under `files/` and `shared_prefs/`, with its SHA-256. */
    private fun stored(): Map<String, String> {
        val (out, errors) = asApp("""
            for f in files/* files/datastore/* shared_prefs/*; do if [ -f "${'$'}f" ]; then sha256sum "${'$'}f"; fi; done
            echo listed
        """.trimIndent() + "\n")
        assertEquals("the listing wrote nothing to stderr", "", errors)
        val lines = out.lines().filter { it.isNotBlank() }
        assertEquals("the listing finished: $out", "listed", lines.lastOrNull())
        return lines.dropLast(1).associate { line -> line.split("  ", limit = 2).let { (digest, path) -> path to digest } }
    }

    /** A stored shared-preferences file's text, or null when it is not there. */
    private fun prefsText(name: String): String? {
        val (out, errors) = asApp("if [ -f shared_prefs/$name.xml ]; then cat shared_prefs/$name.xml; else echo absent; fi\n")
        assertEquals("reading $name wrote nothing to stderr", "", errors)
        return out.takeUnless { it.trim() == "absent" }
    }

    /** The legacy v1 stores that the settled upgrade retires, as file names in [stored]. */
    private fun retiredLeft(files: Map<String, String>) = files.keys.filter { path ->
        path.startsWith("files/graph_cache_") || path.startsWith("files/datastore/fxi_graph_preferences") ||
            path.startsWith("files/datastore/fxi_bank_preferences")
    }

    /**
     * Writes the journey's own control store (`shared_prefs/s106.xml`) with [entries], each one XML element, before any app
     * process reads it. No heredoc: the shell's temporary file for one goes to /data/local, which the app's user cannot write.
     */
    private fun writeControl(vararg entries: String) {
        assertTrue("premise: no app process reads the control store while it is written", noProcess())
        val (written, errors) = asApp(listOf("set -e", "mkdir -p shared_prefs",
            "printf '%s\\n' '<?xml version=\"1.0\" encoding=\"utf-8\" standalone=\"yes\" ?>' '<map>' " +
                entries.joinToString(" ") { "'$it'" } + " '</map>' > shared_prefs/s106.xml",
            "echo written"
        ).joinToString("\n", postfix = "\n"))
        assertEquals("premise: the control store was written with nothing on stderr: $written", "" to "written", errors to written.trim())
    }

    @Before fun setup() {
        for (file in V122_FILES) {
            assertEquals("premise: the v1.2.2 capture of ${file.path}", file.sha256, sha256(Base64.decode(file.base64, Base64.NO_WRAP)))
        }
        preview.endProcess()
        assertEquals("premise: the installation is cleared", "Success", run.device.executeShellCommand("pm clear ${E5dJourneyControlClient.PACKAGE}").trim())
        assertTrue("premise: no app process before the upgrade's first start", noProcess())
        val (written, errors) = asApp((listOf("set -e", "mkdir -p files/datastore shared_prefs") +
            V122_FILES.map { "echo '${it.base64}' | base64 -d > ${it.path}" } + "echo seeded").joinToString("\n", postfix = "\n"))
        Log.i(TAG, "seed: $written; stderr: $errors")
        assertEquals("premise: the seed wrote nothing to stderr", "", errors)
        assertEquals("premise: the seed finished: $written", "seeded", written.trim())
        val seeded = stored()
        assertEquals("premise: the capture's bytes are in place, and nothing else of the app's: $seeded",
            V122_FILES.associate { it.path to it.sha256 }, seeded)
        assertTrue("premise: still no app process after the seed", noProcess())
    }

    @After fun cleanup() {
        try {
            if (::nonce.isInitialized) runCatching {
                d1("clear")
                preview.endProcess()
            }
            runCatching { run.device.executeShellCommand("pm clear ${E5dJourneyControlClient.PACKAGE}") }
        } finally {
            run.close()
        }
    }

    @Test fun aV122UpgradeOpensUseOnlyWithAFreshApprovalAfterTheSettlement() {
        val candidate = upgradeToSettled()
        openWithFresh(candidate)
        run.reveal(CHART)
        run.collect(nonce, null)
    }

    /**
     * The upgrade from the seeded storage up to PID 2's settled end state, with the fresh request held: PID 1 dies with the
     * obligation journalled, PID 2 settles it and the late answers open nothing. Returns the fresh request.
     *
     * [restart] ends PID 1 while a held request's query is alive and brings PID 2 up on the same storage; [beforeRelease] runs in
     * PID 2 once its journal rows are checked, before anything is armed or released (S10-9 P-13, design r3 scene 4).
     */
    private fun upgradeToSettled(
        restart: () -> Unit = {
            preview.endProcess()
            run.launch()
            adopt()
        },
        beforeRelease: () -> Unit = {}
    ): Ticket {
        writeControl(HOLD_SETTLEMENT, HOLD_ENTITLEMENTS)
        // --- PID 1: the first start after the upgrade ------------------------------------------------------------------
        run.launch()
        adopt()
        val first = run.discover()
        until("PID 1: an entitlements request is held") { held().isNotEmpty() }
        until("PID 1: a settlement pass was held") { inspect().getJSONObject("passes").optInt("Held") > 0 }
        val before = inspect()
        val raw = journal(before)
        Log.i(TAG, "PID 1 before the death: $before; ${access()}")
        assertTrue("PID 1: the access file was written", before.getBoolean("accessFile"))
        assertTrue("PID 1: an obligation is journalled: $raw", raw.getBoolean("present") && raw.getInt("rows") >= 1)
        assertEquals("PID 1: no pass ran", setOf("Held"), before.getJSONObject("passes").keys().asSequence().toSet())
        assertNoUse("PID 1 with the obligation")
        run.collect(nonce, null)
        // The process dies while the client still waits for a held answer: the call ends with the process, not on its own.
        until("PID 1: a held request whose query is alive") { held().any { alive(it) } }

        // --- PID 2: the same storage -----------------------------------------------------------------------------------
        restart()
        val second = run.discover()
        assertNotEquals("a new process", first.getInt("pid"), second.getInt("pid"))
        assertNotEquals(first.getString("nonce"), second.getString("nonce"))
        val restored = inspect()
        Log.i(TAG, "PID 2 at its start: $restored; ${access()}")
        // PID 2 may add rows of its own behind them; the rows PID 1 left are kept as they were.
        val rows = raw.getString("raw").split("\n")
        assertEquals("PID 2: PID 1's journal rows survive", rows, journal(restored).optString("raw").split("\n").take(rows.size))
        beforeRelease()
        d1("arm")
        run.client.ack("answer", nonce) { putExtra("arg", "active") }
        // A premium request sent while the settlement is held, if the app sends one: its late answer is the negative check.
        val waited = SystemClock.elapsedRealtime()
        while (held().none { it.premium } && SystemClock.elapsedRealtime() - waited < PREMIUM_WAIT_MILLIS) SystemClock.sleep(100)
        Log.i(TAG, "PID 2 before the settlement is released: ${inspect()}; ${access()}")
        assertNoUse("PID 2 with the obligation")
        d1("release-settlement")
        val (candidate, answered) = awaitFresh("PID 2", SystemClock.elapsedRealtime())
        // Late is read from the coordinator's own lines, not from which request the journey released: a premium active answer
        // it took after a floor above that answer's query was set. Both lines are written under its lock, in the order it saw.
        val record = lines()
        val setFloors = floorsSet(record)
        val late = answersOf(record).filter { a ->
            a.intent == PREMIUM_INTENT && a.active && setFloors.any { (floor, at) -> floor > a.order && at < a.sequence }
        }
        Log.i(TAG, "PID 2 with the fresh request held: ${inspect()}; ${access()}; answered=$answered late=$late floors=$setFloors")
        assertSettled("PID 2")
        // The negative control is in hand before the positive is tried, so a failure of one is not read as the other.
        assertTrue("premise: the coordinator took a premium active answer after a floor above its query was set, and it opened " +
            "nothing: answers=${answersOf(record)} floors=$setFloors", late.isNotEmpty())
        return candidate
    }

    /**
     * After the settlement is released: answers every held request that may not be the fresh one, each opening nothing, until
     * a premium request whose query started after the settlement's floor is held. Returns it and the requests answered.
     */
    private fun awaitFresh(label: String, releasedAt: Long): Pair<Ticket, Collection<Ticket>> {
        // Requests from before the floor are answered and open nothing; the fresh one is a premium request started after it.
        val answered = LinkedHashMap<Long, Ticket>()
        var fresh: Ticket? = null
        until("$label: a fresh premium request is held after the settlement's floor", 120_000) {
            val now = inspect()
            val floor = floors(now).maxOrNull()
            for (ticket in held(now)) {
                if (ticket.ticket in answered) continue
                // Every reading below rests on the query a request names; one the fixture could not tell apart ends the journey.
                check(ticket.order >= 0) { "a held request whose query is unknown, the floor at $floor: $ticket" }
                when {
                    floor != null && ticket.order > floor && ticket.premium -> {
                        if (fresh == null) fresh = ticket
                        continue
                    }
                    // A held request may keep the settlement from running; with no floor in time it is answered all the same.
                    floor == null && SystemClock.elapsedRealtime() - releasedAt < FLOOR_WAIT_MILLIS -> continue
                    else -> {
                        val why = when {
                            floor == null -> "before any floor"
                            ticket.order > floor -> "after the floor $floor, asking no premium decision"
                            else -> "from before the floor $floor"
                        }
                        answerHeld(ticket, "$label: $why")
                    }
                }
                answered[ticket.ticket] = ticket
            }
            fresh != null
        }
        return checkNotNull(fresh) to answered.values
    }

    /** The settled end state while the fresh request is held: the upgrade's stores retired or kept, and nothing in use. */
    private fun assertSettled(label: String) {
        val settled = inspect()
        val settledJournal = journal(settled)
        assertTrue("$label: the access file is there", settled.getBoolean("accessFile"))
        assertFalse("$label: the journal is settled: $settledJournal", settledJournal.getBoolean("present"))
        assertEquals("$label: the journal is read as absent: $settledJournal", "Absent", settledJournal.optString("kind"))
        assertTrue("$label: a settlement pass completed: $settled", settled.getJSONObject("passes").optInt("Completed") > 0)
        // The start's own migrations may already have emptied the cache in PID 1; this is the upgrade's end state, not the settlement's.
        assertTrue("$label: none of the v1.2.2 cache keys is left: ${cache(settled)}", keys(cache(settled)).intersect(V122_KEYS).isEmpty())
        val kept = stored()
        Log.i(TAG, "$label settled stores: $kept; push_prefs: ${prefsText("push_prefs")}")
        assertEquals("$label: the graph caches and the graph and bank preference stores are gone: $kept", emptyList<String>(), retiredLeft(kept))
        for (path in KEPT) {
            assertEquals("$label: $path is kept as v1.2.2 wrote it", V122_FILES.single { it.path == path }.sha256, kept[path])
        }
        val settledPush = prefsText("push_prefs")
        assertTrue("$label: the legacy push registration is settled before any fresh approval: $settledPush",
            settledPush == null || PREFS_ENTRY.find(settledPush) == null)
        assertNoUse("$label: with the fresh request held")
    }

    /** Releases the fresh request: only its answer, taken after the release, opens use, and every floor set before is below it. */
    private fun openWithFresh(candidate: Ticket) {
        val lastFloor = floors().max()
        val current = held().single { it.ticket == candidate.ticket }
        assertTrue("the fresh request's query started after the last floor $lastFloor: $current", current.order > lastFloor)
        assertTrue("the fresh request's query is alive: $current", alive(current))

        // Only the fresh request's answer opens use.
        val beforeFresh = lines().last().sequence
        val released = d1("release") { putExtra("ticket", candidate.ticket) }
        assertTrue("released the fresh request: $released", released.getBoolean("released"))
        until("premium after the fresh answer") { state() == "PremiumConfirmed" }
        until("the requests of use") {
            val use = useLines(beforeFresh, USE)
            USE.all { rule -> use.any { rule.matches("${it.stream} ${it.text}") } }
        }
        val taken = lines()
        // One answer to the fresh query, taken after the release: the released request's query cannot be answered before it.
        val freshAnswer = checkNotNull(
            answersOf(taken).singleOrNull { it.order == candidate.order }?.takeIf { it.sequence > beforeFresh }
        ) { "the coordinator took the fresh request's answer once, after the release at $beforeFresh: ${answersOf(taken)}" }
        assertTrue("the fresh answer is premium and active: $freshAnswer", freshAnswer.intent == PREMIUM_INTENT && freshAnswer.active)
        assertTrue("the first request of use follows the coordinator's taking of the fresh answer",
            useLines().first().sequence > freshAnswer.sequence)
        assertTrue("every floor set before the coordinator took the fresh answer is below its query: ${floorsSet(taken)}",
            floorsSet(taken).filter { (_, at) -> at < freshAnswer.sequence }.all { (floor, _) -> floor < candidate.order })
        until("the fixture's KB price is drawn") { priceShown() }
        until("the graph is adopted") { graphExposed() }
        val floorsThroughPositive = floorsSet()
        assertTrue("the fresh request's query is above every floor recorded through the positive checks: $floorsThroughPositive",
            floorsThroughPositive.all { (floor, _) -> floor < candidate.order })
        val reopened = stored()
        assertEquals("after the fresh approval: no retired store came back: $reopened", emptyList<String>(), retiredLeft(reopened))
        assertEquals("after the fresh approval: the permission flag is kept", V122_FILES.single { it.path == ALERT_PREFS }.sha256, reopened[ALERT_PREFS])
        val reopenedPush = prefsText("push_prefs")
        assertFalse("after the fresh approval: the legacy push token never comes back: $reopenedPush",
            reopenedPush?.contains(LEGACY_TOKEN) == true)
    }

    /**
     * S10-9 §3-2: the same v1.2.2 capture with no signed-in user from the very first start. The journey's identity is fixed
     * before that start, as a restored local session with no user (`S106Control.localSession`); a first PID that starts signed
     * in and then signs out is not this case. Nothing is held, and the fixture would answer an entitlements request as active:
     * only the login screen is shown, and nothing is used.
     */
    @Test fun bV122UpgradeWithNoUserShowsOnlyTheLogin() {
        writeControl("""<boolean name="enabled" value="true" />""", """<string name="identity"></string>""")
        run.launch()
        adopt()
        run.client.ack("answer", nonce) { putExtra("arg", "active") }
        run.waitText(LOGIN_MARKER, 30_000)
        SystemClock.sleep(NO_USER_WATCH_MILLIS)
        Log.i(TAG, "no user: ${inspect()}; ${access()}; stores: ${stored()}")
        assertTrue("still only the login screen", run.device.hasObject(By.textContains(LOGIN_MARKER)))
        assertNoUse("with no signed-in user")
        assertEquals("no entitlements request without a user", emptyList<String>(),
            lines().filter { "/api/entitlements" in it.text }.map { "${it.sequence} ${it.stream} ${it.text}" })
        run.collect(nonce, null)
    }

    // --- S10-9 P-12: four deaths of the upgrade's first settlement ----------------------------------------------------------

    /** The control store's entry that arms [point] for the next PID that reaches it. */
    private fun armed(point: String) = """<string name="d1-armed">$point</string>"""

    private fun reached(answer: JSONObject = inspect()) = answer.optJSONObject("reached") ?: JSONObject()

    private fun passHeld() = inspect().getJSONObject("passes").optInt("Held") > 0

    /** The rows that owe both axes at once: the recovery edit's row (each later retirement owes one axis). */
    private fun bothAxesRows(answer: JSONObject = inspect()) = journal(answer).optJSONArray("entries")
        ?.let { entries -> (0 until entries.length()).count { entries.getJSONObject(it).getString("scopes") == "CAPABILITY,USER" } } ?: 0

    /**
     * Each epoch the journal retires in more than one row, as "AXIS epoch". A row is `owner|user epoch|KRX epoch|scopes`, then
     * `|cause` in the current shape (`PurgeJournalCodec`), and retires an epoch only on an axis among its scopes; empty means no
     * epoch is retired twice.
     */
    private fun epochsRetiredTwice(answer: JSONObject = inspect()): List<String> = rowsOf(journal(answer).optString("raw"))
        .flatMap { retires(obligation(it)) }.groupingBy { it }.eachCount().filterValues { it > 1 }.keys.toList()

    private fun strings(array: JSONArray): List<String> = List(array.length()) { array.getString(it) }

    private fun rowsOf(raw: String) = raw.split("\n").filter { it.isNotBlank() }

    /**
     * A row's obligation: its owner, user epoch, KRX epoch and scopes. The cause is left out: a row of the shape written before
     * causes existed has none (`PurgeJournalCodec`), and the same purge owed again under another cause owes the same thing.
     */
    private fun obligation(row: String) = row.split("|").take(4).joinToString("|")

    /** The epochs [obligation] retires, as "AXIS epoch": an epoch only on an axis among its scopes. */
    private fun retires(obligation: String): List<String> = obligation.split("|").let { fields ->
        val scopes = fields.getOrElse(3) { "" }.split(",")
        listOfNotNull(
            fields.getOrNull(1)?.takeIf { it.isNotEmpty() && "USER" in scopes }?.let { "USER $it" },
            fields.getOrNull(2)?.takeIf { it.isNotEmpty() && "CAPABILITY" in scopes }?.let { "CAPABILITY $it" }
        )
    }

    /**
     * §3 "중복 은퇴 0" across the death: the obligations the dead PID read (at each P-12 point and in the journal it left) and
     * those the next PID read up to now. An obligation the dead PID removed may not come back, and no epoch
     * may be retired by two obligations. Every settled row is counted: the `p12-targets-run` point reads the journal a saved
     * removal's plan read.
     */
    private fun assertRetiredOnceAcrossTheDeath(died: JSONObject, label: String) {
        val left = rowsOf(died.getJSONObject("journal").optString("raw")).map(::obligation).toSet()
        val before = strings(died.getJSONArray("seen")).map(::obligation).toSet() + left
        val now = inspect()
        val after = (strings(now.getJSONArray("seen")) + rowsOf(journal(now).optString("raw"))).map(::obligation).toSet()
        assertEquals("$label: no obligation the dead PID removed comes back: before=$before after=$after",
            emptySet<String>(), (before - left).intersect(after))
        assertEquals("$label: no epoch is retired by two obligations across the death: before=$before after=$after",
            emptySet<String>(), (before + after).flatMap(::retires).groupingBy { it }.eachCount().filterValues { it > 1 }.keys)
    }

    /** The dead PID's server lines (its record's `http` and `ws` streams), as it stored them when it died. */
    private fun deathServer(died: JSONObject): List<E5dJourneyTraffic.Line> {
        assertFalse("the dying PID's record was complete: $died", died.getBoolean("overflowed"))
        return E5dJourneyTraffic.server(strings(died.getJSONArray("server")), 0)
    }

    /** The dying PID sent no request that only a premium owner's use sends ([NO_USE]), up to its death. */
    private fun assertDeathUsedNothing(died: JSONObject, label: String) {
        val used = deathServer(died).filter { line -> NO_USE.any { it.matches("${line.stream} ${line.text}") } }
        assertEquals("$label: requests of use in the dying PID", emptyList<String>(), used.map { "${it.sequence} ${it.stream} ${it.text}" })
    }

    /**
     * Waits until the PID armed at [point] has died there by its own hand, starts the next PID on the same storage and returns
     * the death's record as that PID reads it. The dying PID stored both holds, so the next one settles nothing until released.
     */
    private fun relaunchAfterDeath(point: String): JSONObject {
        var dead = -1
        until("a PID died at $point", 120_000) {
            dead = DIED_PID.find(prefsText("s106").orEmpty())?.groupValues?.get(1)?.toInt() ?: -1
            dead > 0 && run.device.executeShellCommand("pidof ${E5dJourneyControlClient.PACKAGE}").trim() != dead.toString()
        }
        // The new process first (a launch sent while the dead task is still being removed can be dropped), then its screen.
        adopt(awaitReady = false)
        run.launch()
        awaitReady()
        val now = inspect()
        Log.i(TAG, "died at $point; the next PID at its start: $now; ${access()}")
        assertNotEquals("a new PID after the death", dead, now.getInt("pid"))
        val died = JSONObject(now.getString("died"))
        assertEquals("the death's point", point, died.getString("point"))
        assertEquals("the death's PID", dead, died.getInt("pid"))
        return died
    }

    /**
     * The next PID, from its held settlement to use opened by the fresh request alone. Once it has settled, every obligation
     * read in either life is checked against the dead PID's ([assertRetiredOnceAcrossTheDeath]).
     */
    private fun settleAndOpen(label: String, died: JSONObject) {
        d1("arm")
        run.client.ack("answer", nonce) { putExtra("arg", "active") }
        assertNoUse("$label: with the settlement held")
        assertEquals("$label: retires no epoch twice with the settlement held: ${journal()}", emptyList<String>(), epochsRetiredTwice())
        d1("release-settlement")
        val (candidate, answered) = awaitFresh(label, SystemClock.elapsedRealtime())
        Log.i(TAG, "$label with the fresh request held: ${inspect()}; answered=$answered floors=${floorsSet()}")
        assertSettled(label)
        assertRetiredOnceAcrossTheDeath(died, label)
        openWithFresh(candidate)
        run.collect(nonce, null)
    }

    /** P-12 ①: a death just before the recovery edit. The next PID makes that edit once, one row owing both axes. */
    @Test fun cDeathBeforeTheRecoveryEditRecoversOnceInTheNextPid() {
        writeControl(HOLD_SETTLEMENT, HOLD_ENTITLEMENTS, armed(RECOVERY_EDIT))
        run.launch()
        val died = relaunchAfterDeath(RECOVERY_EDIT)
        assertFalse("nothing was journalled at the death: $died", died.getJSONObject("journal").getBoolean("present"))
        assertDeathUsedNothing(died, "① PID 1")
        until("① PID 2: a settlement pass is held") { passHeld() }
        val restored = inspect()
        val first = journal(restored).getJSONArray("entries").getJSONObject(0)
        assertEquals("① PID 2: its first row owes both axes: ${journal(restored)}", "CAPABILITY,USER", first.getString("scopes"))
        assertEquals("① PID 2 made the recovery edit once: ${reached(restored)}", 1, reached(restored).optInt(RECOVERY_SAVED))
        assertEquals("① PID 2: one row owes both axes: ${journal(restored)}", 1, bothAxesRows(restored))
        assertEquals("① PID 2 retires no epoch twice: ${journal(restored)}", emptyList<String>(), epochsRetiredTwice(restored))
        settleAndOpen("① PID 2", died)
    }

    /** P-12 ②: a death just after the recovery edit is confirmed saved. The next PID keeps that row and makes no second edit. */
    @Test fun dDeathAfterTheRecoveryEditIsSavedMakesNoSecondEdit() {
        writeControl(HOLD_SETTLEMENT, HOLD_ENTITLEMENTS, armed(RECOVERY_SAVED))
        run.launch()
        val died = relaunchAfterDeath(RECOVERY_SAVED)
        val left = died.getJSONObject("journal")
        assertTrue("one row was journalled at the death: $left", left.getBoolean("present") && left.getInt("rows") == 1)
        assertDeathUsedNothing(died, "② PID 1")
        until("② PID 2: a settlement pass is held") { passHeld() }
        val restored = inspect()
        // The next PID may journal rows behind it, one axis each; the edit's row is kept as it was and is the only one owing
        // both axes.
        assertEquals("② PID 2 keeps the edit's row: ${journal(restored)}", left.getString("raw"),
            journal(restored).getString("raw").split("\n").first())
        assertEquals("② PID 2 made no recovery edit: ${reached(restored)}", 0, reached(restored).optInt(RECOVERY_EDIT))
        assertEquals("② PID 2: one row owes both axes: ${journal(restored)}", 1, bothAxesRows(restored))
        assertEquals("② PID 2 retires no epoch twice: ${journal(restored)}", emptyList<String>(), epochsRetiredTwice(restored))
        settleAndOpen("② PID 2", died)
    }

    /** P-12 ③: a death after the targets ran, before their rows' removal is saved. The next PID settles the rows left. */
    @Test fun eDeathAfterTheTargetsRanSettlesTheRowsInTheNextPid() {
        writeControl(HOLD_SETTLEMENT, HOLD_ENTITLEMENTS, armed(TARGETS_RUN))
        run.launch()
        adopt()
        until("③ PID 1: a settlement pass is held") { passHeld() }
        d1("release-settlement")
        val died = relaunchAfterDeath(TARGETS_RUN)
        val left = died.getJSONObject("journal")
        assertTrue("the rows were still journalled at the death: $left", left.getBoolean("present"))
        assertDeathUsedNothing(died, "③ PID 1")
        until("③ PID 2: a settlement pass is held") { passHeld() }
        val rows = left.getString("raw").split("\n")
        val restored = inspect()
        assertEquals("③ PID 2 keeps the rows the death left", rows, journal(restored).getString("raw").split("\n").take(rows.size))
        assertEquals("③ PID 2 retires no epoch twice: ${journal(restored)}", emptyList<String>(), epochsRetiredTwice(restored))
        val stores = stored()
        assertEquals("③ the targets ran before the death: $stores", emptyList<String>(), retiredLeft(stores))
        settleAndOpen("③ PID 2", died)
    }

    /**
     * P-12 ④: a death after the last removal is saved and the settlement's floor is set, before the request that floor calls
     * for is raised. The dying PID used nothing up to its death, and the removed row stays removed in the next PID.
     *
     * The next PID has rows to settle: each protected query the dying PID started first stored a recovery intent per axis
     * (`AccessRestartCoordinator.protect`), and a later lifetime retires each one as a row owing that axis
     * (`RecoverIntentTransition`). The dying PID's entitlements request is the premise. So that PID settles under the stored
     * hold, its fresh floor is set after the journey arms, and use opens only on a fresh approval.
     */
    @Test fun fDeathBeforeTheFreshRequestOpensNothingBeforeAFreshApproval() {
        writeControl(HOLD_SETTLEMENT, armed(FRESH_FLOOR))
        run.launch()
        adopt()
        until("④ PID 1: a settlement pass is held") { passHeld() }
        assertNoUse("④ PID 1 with the obligation")
        d1("arm") { putExtra("observeQueryStart", true) }
        // S10-9 L4 (Astra design r1 B): the premise, this PID's protected request before the floor, holds before the release.
        // A development run may pause first, so the held pass is seen well before the request is prepared.
        val pause = InstrumentationRegistry.getArguments().getString(PREPARE_PAUSE)?.toLong() ?: 0L
        if (pause > 0) SystemClock.sleep(pause)
        val prepared = d1("prepare-pre-floor-query").getString("prepared")
        val premise = untilPreFloorPremise()
        Log.i(TAG, "④ PID 1 premise ($prepared, pause $pause ms): $premise; d1: ${d1Lines()}")
        // The release itself refuses unless the same premise holds in this PID.
        // Sol r1 (e): the death may come before the release's answer; the death report must then be the prepared PID's.
        val dyingNonce = nonce
        try {
            d1("release-settlement") { putExtra("requirePreFloorQuery", true) }
        } catch (failure: IllegalStateException) {
            if (failure.cause !is DeadObjectException) throw failure
        }
        val died = relaunchAfterDeath(FRESH_FLOOR)
        assertEquals("④ the death report belongs to the prepared PID", dyingNonce, died.getString("nonce"))
        assertPremiseBeforeTheDeath(premise, died)
        val left = died.getJSONObject("journal")
        assertFalse("the removal was saved before the death: $left", left.getBoolean("present"))
        assertTrue("④ PID 1 read the row it removed: $died",
            strings(died.getJSONArray("seen")).any { it.split("|").getOrNull(3) == "CAPABILITY,USER" })
        assertDeathUsedNothing(died, "④ PID 1")
        assertTrue("premise: the dying PID sent an entitlements request: ${deathServer(died).map { it.text }}",
            deathServer(died).any { it.stream == "http" && "/api/entitlements" in it.text })
        until("④ PID 2: a settlement pass is held") { passHeld() }
        // S10-9 L4 (Astra design r1 B): each intent of the dying PID is retired here as its owner's row owing that axis alone.
        val retired = intentRows(premise)
        until("④ PID 2: the dying PID's intents are retired as rows") {
            rowsOf(journal().optString("raw")).map(::obligation).let { rows -> retired.all { it in rows } }
        }
        val restored = inspect()
        val rows = rowsOf(journal(restored).optString("raw")).map(::obligation)
        for (row in retired) assertEquals("④ PID 2: $row once: ${journal(restored)}", 1, rows.count { it == row })
        assertEquals("④ PID 2: the removed row stays removed: ${journal(restored)}", 0, bothAxesRows(restored))
        assertEquals("④ PID 2 made no recovery edit: ${reached(restored)}", 0, reached(restored).optInt(RECOVERY_EDIT))
        assertEquals("④ PID 2 retires no epoch twice: ${journal(restored)}", emptyList<String>(), epochsRetiredTwice(restored))
        settleAndOpen("④ PID 2", died)
    }

    /** This PID's `d1` lines in its record, as "sequence text". */
    private fun d1Lines(): List<String> = lines().filter { it.stream == "d1" }.map { "${it.sequence} ${it.text}" }

    /**
     * S10-9 L4 (Astra design r1 B): waits until this PID's protected request is on its record and both of its recovery intents
     * are stored (the fixture's `preFloor`). A timeout shows this PID's `d1` lines, its access diagnostics and the premise.
     */
    private fun untilPreFloorPremise(): JSONObject {
        val deadline = SystemClock.elapsedRealtime() + PRE_FLOOR_MILLIS
        while (true) {
            val premise = inspect().getJSONObject("preFloor")
            if (premise.getBoolean("met")) return premise
            check(SystemClock.elapsedRealtime() < deadline) {
                "④ PID 1: no protected request before the floor — premise: $premise; d1: ${runCatching { d1Lines() }.getOrDefault(emptyList())}; " +
                    "access: ${runCatching { access().toString() }.getOrDefault("?")}; screen: ${run.describeScreen()}"
            }
            SystemClock.sleep(100)
        }
    }

    /** The dying PID's two intents as the rows a later lifetime retires them by: owner, user epoch, KRX epoch, one scope. */
    private fun intentRows(premise: JSONObject): List<String> {
        val intents = premise.getJSONArray("intents").let { a -> List(a.length()) { a.getJSONObject(it) } }
        return intents.map { intent ->
            val epoch = intent.getString("targetEpoch")
            when (val axis = intent.getString("axis")) {
                "USER" -> "${intent.getString("ownerUid")}|$epoch||USER"
                "CAPABILITY" -> "${intent.getString("ownerUid")}||$epoch|CAPABILITY"
                else -> error("unknown axis $axis")
            }
        }
    }

    /**
     * S10-9 L4 (Astra design r1 B): the dying PID's record orders its protected request before the settlement's release and that
     * before the floor it died at; the same two intents were stored at its death, and its record is the one the premise read.
     */
    private fun assertPremiseBeforeTheDeath(premise: JSONObject, died: JSONObject) {
        val d1 = strings(died.getJSONArray("d1")).map { it.split('\t', limit = 5) }.map { it[0].toInt() to it[4] }
        val request = premise.getInt("requestSequence")
        assertTrue("④ the premise's request is the dying PID's: $died",
            strings(died.getJSONArray("server")).any { it.split('\t', limit = 5).let { f -> f[0].toInt() == request && f[4] == premise.getString("request") } })
        val released = d1.single { it.second == "settlement released" }.first
        val floor = d1.first { it.second.startsWith(FLOOR) }
        val point = d1.single { it.second == "point $FRESH_FLOOR" }.first
        assertTrue("④ request $request < release $released < floor ${floor.first} < death $point: $d1",
            request < released && released < floor.first && floor.first < point)
        assertEquals("④ the dying PID's floors: $died", listOf(floor.second.removePrefix(FLOOR)), strings(died.getJSONArray("floors")))
        assertEquals("④ the intents at the death are the premise's", premise.getJSONArray("intents").toString(),
            died.getJSONObject("recoveryIntents").getJSONArray("intents").toString())
        Log.i(TAG, "④ the dying PID ${died.getInt("pid")} (${died.getString("nonce")}): request $request, release $released, " +
            "floor ${floor.first}, death $point; intents ${died.getJSONObject("recoveryIntents")}; epochs ${died.getJSONObject("accessEpochs")}")
    }

    // --- S10-9 P-7a: each account's own preferences through the upgrade's recovery --------------------------------------------

    private fun s106(action: String, args: android.content.Intent.() -> Unit = {}): JSONObject =
        run.client.ack("s106", nonce) { putExtra("action", action); args() }

    private fun p7Files(): JSONObject = s106("p7-files").getJSONObject("p7Files")

    /** Where a DataStore file of the app is stored, as [stored] lists it. */
    private fun datastorePath(store: String) = "files/datastore/$store.preferences_pb"

    /**
     * S10-9 P-7a (`R4c/S10/s10_9/p7_design.claude.r3.md`): A's and B's own values in the four stores the account deletion purges
     * per owner, written by this app's own stores and writer lifetimes in a cleared installation, are seeded beside the v1.2.2
     * capture before the upgrade's first PID. The upgrade's recovery settles its obligation and removes nothing of either account:
     * read before the fresh answer, each store holds exactly what was seeded, and free graph's last owner is A.
     */
    @Test fun gV122UpgradeKeepsEachAccountsOwnPreferencesThroughTheRecovery() {
        // --- the derived input: this app's own writers, in a cleared installation ------------------------------------------
        preview.endProcess()
        assertEquals("premise: the installation is cleared", "Success", run.device.executeShellCommand("pm clear ${E5dJourneyControlClient.PACKAGE}").trim())
        run.launch()
        adopt()
        val owners = P7PreferenceOwners()
        owners.writeInOrder({ action, args -> s106(action, args) }) { label, predicate -> until(label, predicate = predicate) }
        val written = p7Files()
        val seeded = P7PreferenceOwners.files(written)
        owners.assertAsWritten("the derived input", seeded)
        owners.assertBothPresent("the derived input", seeded, P7PreferenceOwners.A, P7PreferenceOwners.B,
            sideBySide = setOf(P7PreferenceOwners.GRAPH, P7PreferenceOwners.OTHER, P7PreferenceOwners.FREE_TAB),
            otherFile = P7PreferenceOwners.OTHER, ownerTargets = setOf("source"), otherTargets = setOf("source", "rate-row", "bank"))
        val freeGraph = seeded.getValue(P7PreferenceOwners.FREE_GRAPH)
        assertEquals("the derived input: free graph's last owner is A", freeGraph.keys,
            owners.owned(P7PreferenceOwners.A, P7PreferenceOwners.FREE_GRAPH, freeGraph))
        preview.endProcess()
        assertTrue("premise: no app process while the derived bytes are read", noProcess())
        val (read, readErrors) = asApp((P7PreferenceOwners.STORES.map { "base64 -w 0 ${datastorePath(it)}; echo" } + "echo read")
            .joinToString("\n", postfix = "\n"))
        assertEquals("the derived bytes were read with nothing on stderr", "", readErrors)
        val lines = read.lines().filter { it.isNotBlank() }
        assertEquals("the derived bytes were read to the end: $read", "read", lines.lastOrNull())
        val derived = P7PreferenceOwners.STORES.zip(lines.dropLast(1)).map { (store, base64) ->
            V122File(datastorePath(store), sha256(Base64.decode(base64, Base64.NO_WRAP)), base64).also {
                assertEquals("the bytes of $store are the ones the last read parsed", written.getJSONObject(store).getString("sha256"), it.sha256)
            }
        }
        assertEquals("one file per store", P7PreferenceOwners.STORES.size, derived.size)

        // --- the seed: the v1.2.2 capture and the derived files, before the upgrade's first PID ----------------------------
        assertEquals("premise: the installation is cleared", "Success", run.device.executeShellCommand("pm clear ${E5dJourneyControlClient.PACKAGE}").trim())
        assertTrue("premise: no app process before the upgrade's first start", noProcess())
        val seeds = V122_FILES + derived
        val (seededOut, seedErrors) = asApp((listOf("set -e", "mkdir -p files/datastore shared_prefs") +
            seeds.map { "echo '${it.base64}' | base64 -d > ${it.path}" } + "echo seeded").joinToString("\n", postfix = "\n"))
        assertEquals("premise: the seed wrote nothing to stderr", "", seedErrors)
        assertEquals("premise: the seed finished: $seededOut", "seeded", seededOut.trim())
        val files = stored()
        Log.i(TAG, "P-7a seed: v1.2.2 ${V122_FILES.map { it.path to it.sha256 }}; derived ${derived.map { it.path to it.sha256 }}")
        assertEquals("premise: the v1.2.2 capture's 8 files and the 4 derived ones are in place, and nothing else of the app's: $files",
            seeds.associate { it.path to it.sha256 }, files)
        assertTrue("premise: no access file before the first PID", files.keys.none { ACCESS_FILE in it })

        // --- the upgrade, up to PID 2 settled with the fresh request held ------------------------------------------------
        upgradeToSettled()
        val kept = p7Files()
        Log.i(TAG, "P-7a after the settlement, before the fresh answer: $kept")
        assertEquals("P-7a: each store holds exactly what was seeded, A's and B's", seeded, P7PreferenceOwners.files(kept))
        run.collect(nonce, null)
    }

    // --- S10-9 P-13: the previous build's apply() and a death right after it -------------------------------------------------

    private fun readAsApp(paths: List<String>): List<String> = run.readAsApp(paths)

    private fun pushCopies(): Pair<ByteArray?, ByteArray?> = run.pushCopies()

    /**
     * Premises for the two readers h judges by, before any app process: [prefsMap] takes only a whole map, and [readAsApp]
     * reads only a regular file and calls absent only a path that is not there; a copy under a parent the app cannot search
     * is `unread`, not absent. The probes sit in the app's data directory outside `files/` and `shared_prefs/`, and are
     * removed before the upgrade starts.
     */
    private fun assertTheReadersTakeOnlyWholeCopies() {
        assertEquals("premise: an empty map is read as one", emptyMap<String, String>(), prefsMap("<map />".toByteArray()))
        for (bad in NOT_A_MAP) assertNull("premise: not a whole map: $bad", prefsMap(bad.toByteArray()))
        val (made, madeErrors) = asApp(listOf("set -e", "mkdir $PROBE", "mkdir $PROBE/dir.xml", "ln -s missing.xml $PROBE/broken.xml",
            "printf '<map />' > $PROBE/file.xml", "ln -s file.xml $PROBE/linked.xml", "mkdir $PROBE/locked",
            "printf '<map />' > $PROBE/locked/file.xml", "chmod 000 $PROBE/locked", "echo made").joinToString("\n", postfix = "\n"))
        assertEquals("premise: the probes were made: $made", "" to "made", madeErrors to made.trim())
        assertEquals("premise: only a regular file is read, only a path that is not there is absent, and a path that " +
            "cannot be looked up is unread",
            listOf("other", "other", "other", "absent", "present " + Base64.encodeToString("<map />".toByteArray(), Base64.NO_WRAP),
                "unread"),
            readAsApp(listOf("dir.xml", "broken.xml", "linked.xml", "none.xml", "file.xml", "locked/file.xml").map { "$PROBE/$it" }))
        val (removed, removeErrors) = asApp("chmod 700 $PROBE/locked && rm -r $PROBE && echo removed\n")
        assertEquals("premise: the probes were removed: $removed", "" to "removed", removeErrors to removed.trim())
    }

    private fun describe(copy: ByteArray?) = if (copy == null) "absent" else "sha=${sha256(copy)} map=${prefsMap(copy)}"

    /** Absent, or a whole map with no entries. */
    private fun absentOrEmpty(copy: ByteArray?) = copy == null || prefsMap(copy) == emptyMap<String, String>()

    private fun assertBothAbsentOrEmpty(label: String) {
        val (main, bak) = pushCopies()
        Log.i(TAG, "$label: push main=${describe(main)} bak=${describe(bak)}")
        assertTrue("$label: the push main file is absent or an empty map: ${describe(main)}", absentOrEmpty(main))
        assertTrue("$label: the push recovery copy is absent or an empty map: ${describe(bak)}", absentOrEmpty(bak))
    }

    /**
     * S10-9 P-13 scene 4 (`R4c/S10/s10_9/p13_design.claude.r3.md`): PID 1 writes the legacy token with `apply()`, as the
     * previous build did, and dies on the same thread right after it returns. Before PID 2 starts, both copies are one of the
     * three states that death can leave; PID 2 settles what it reads, both copies are then absent or empty, and they stay so
     * through PID 2's end and PID 3's start, with the fresh answer held throughout.
     */
    @Test fun hAnApplyRightBeforeTheDeathIsSettledFromWhatTheNextPidReads() {
        assertTheReadersTakeOnlyWholeCopies()
        upgradeToSettled(restart = {
            val dying = inspect()
            val (main, bak) = pushCopies()
            val seeded = V122_FILES.single { it.path == PUSH_MAIN }.sha256
            Log.i(TAG, "P-13 before the death: main=${describe(main)} bak=${describe(bak)} seeded=$seeded")
            assertTrue("premise: no push recovery copy before the death", bak == null)
            val b = checkNotNull(main) { "premise: the push file is there before the death" }
            val bMap = checkNotNull(prefsMap(b)) { "premise: the push file is a whole map before the death" }
            assertEquals("premise: it holds the legacy token", "string:$LEGACY_TOKEN", bMap[PUSH_TOKEN])

            val id = "p13-${SystemClock.elapsedRealtimeNanos()}"
            val death = runCatching { s106("p13-apply-die") { putExtra("id", id) } }.exceptionOrNull()
            assertTrue("the call ended with the process's death and nothing else: $death",
                death is IllegalStateException && death.cause is DeadObjectException)
            // Shell reads only: a provider call would start PID 2.
            val deadline = SystemClock.elapsedRealtime() + 20_000
            while (!noProcess()) {
                check(SystemClock.elapsedRealtime() < deadline) { "PID 1 outlived its kill" }
                SystemClock.sleep(100)
            }
            val record = P13_DIED.find(prefsText("s106").orEmpty())?.groupValues?.get(1)
            assertEquals("the death is the one this call asked for, in PID 1", "$id|${dying.getInt("pid")}|$nonce", record)

            val (left, leftBak) = pushCopies()
            val reached = bMap + (PUSH_TOKEN to "string:$P13_VALUE")
            val state = when {
                leftBak == null && left != null && left.contentEquals(b) -> "가: not on disk"
                leftBak == null && left != null && prefsMap(left) == reached -> "나: on disk"
                leftBak != null && leftBak.contentEquals(b) -> "다: the recovery copy is B"
                else -> null
            }
            Log.i(TAG, "P-13 after the death, before PID 2: main=${describe(left)} bak=${describe(leftBak)} state=$state")
            assertTrue("the death left one of the three states: main=${describe(left)} bak=${describe(leftBak)}", state != null)

            // A death by its own hand: the new process first, then its screen (as relaunchAfterDeath).
            adopt(awaitReady = false)
            run.launch()
            awaitReady()
        }, beforeRelease = {
            until("P-13 PID 2: a settlement pass is held") { passHeld() }
            val (main, bak) = pushCopies()
            Log.i(TAG, "P-13 PID 2 with the pass held: main=${describe(main)} bak=${describe(bak)}")
            // Design r3 §0: an input the production reader cannot read ends the journey here, unjudged.
            assertTrue("P-13 PID 2 reads every copy as a whole map: main=${describe(main)} bak=${describe(bak)}",
                listOfNotNull(main, bak).all { prefsMap(it) != null })
            assertTrue("P-13 PID 2 has a push key to settle: main=${describe(main)} bak=${describe(bak)}",
                listOfNotNull(main, bak).any { checkNotNull(prefsMap(it)).containsKey(PUSH_TOKEN) })
        })
        assertBothAbsentOrEmpty("P-13 PID 2 settled, the fresh answer held")
        preview.endProcess()
        assertTrue("premise: no app process before PID 3", noProcess())
        assertBothAbsentOrEmpty("P-13 before PID 3")
        run.launch()
        adopt()
        assertBothAbsentOrEmpty("P-13 PID 3 at its start, the fresh answer held")
        run.collect(nonce, null)
    }

    private fun sha256(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    /** One stored file of the v1.2.2 capture: where the app keeps it, its SHA-256 and its bytes in base64. */
    private class V122File(val path: String, val sha256: String, val base64: String)

    private companion object {
        const val TAG = "P3i6bUpgrade"
        val V122_KEYS = setOf("rates", "rates_timestamp", "last_bank_usd-krw", "last_bank_jpy-krw")

        /** The S10-9 L1 capture (`R4c/S10/s10_9/l1_capture/manifest.r1.json`, each file's writer, size and SHA-256 there). */
        val V122_FILES = listOf(
            V122File("files/datastore/fxi_cache.preferences_pb", "3bc2163aee40f61617d176bc4c6f1954654324e987e2ce79e1071fa68698ba89",
                "CosCCgVyYXRlcxKBAir+AVt7ImN1cnJlbmN5IjoidXNkLWtydyIsImJhbmsiOiJrYiIsInJhdGUiOjE0NjUuNSwidGltZXN0YW1wIjoiMjAyNi0wMS0xNVQwMzowMDowMFoifSx7ImN1cnJlbmN5IjoidXNkLWtydyIsImJhbmsiOiJoYW5hIiwicmF0ZSI6MTQ2Ni4wLCJ0aW1lc3RhbXAiOiIyMDI2LTAxLTE1VDAzOjAwOjAwWiJ9LHsiY3VycmVuY3kiOiJqcHkta3J3IiwiYmFuayI6ImtiIiwicmF0ZSI6OTQyLjMsInRpbWVzdGFtcCI6IjIwMjYtMDEtMTVUMDM6MDA6MDBaIn1dChoKD3JhdGVzX3RpbWVzdGFtcBIHILXSoJ6kNAoZChFsYXN0X2JhbmtfdXNkLWtydxIEKgJrYgobChFsYXN0X2JhbmtfanB5LWtydxIGKgRoYW5h"),
            V122File("files/datastore/fxi_graph_preferences.preferences_pb", "0007739383eb00457ec00289eb56b47ea6b43ed446b63fd6dbb3846dba6f238e",
                "CigKEHNlbGVjdGVkX3NvdXJjZXMSFCoSWyJpbnZlc3RpbmciLCJrYiJdChEKC2R4eV92aXNpYmxlEgIIAQ=="),
            V122File("files/datastore/fxi_bank_preferences.preferences_pb", "1e21447801a2ad052c977023a7812dfd1a9130232ac59c6c1aa47f5d81db3031",
                "CogDCg1vcmRlcmVkX2JhbmtzEvYCKvMCW3siYmFua0NvZGUiOiJrYiIsImlzVmlzaWJsZSI6dHJ1ZX0seyJiYW5rQ29kZSI6ImludmVzdGluZyIsImlzVmlzaWJsZSI6dHJ1ZX0seyJiYW5rQ29kZSI6ImhhbmEiLCJpc1Zpc2libGUiOnRydWV9LHsiYmFua0NvZGUiOiJzaGluaGFuIiwiaXNWaXNpYmxlIjp0cnVlfSx7ImJhbmtDb2RlIjoid29vcmkiLCJpc1Zpc2libGUiOnRydWV9LHsiYmFua0NvZGUiOiJpYmsiLCJpc1Zpc2libGUiOnRydWV9LHsiYmFua0NvZGUiOiJuaCIsImlzVmlzaWJsZSI6dHJ1ZX0seyJiYW5rQ29kZSI6InNjIiwiaXNWaXNpYmxlIjp0cnVlfSx7ImJhbmtDb2RlIjoiYnMiLCJpc1Zpc2libGUiOnRydWV9LHsiYmFua0NvZGUiOiJjaXRpIiwiaXNWaXNpYmxlIjp0cnVlfV0="),
            V122File("files/graph_cache_v1_usd-krw.json", "c64bbb14b64d2fcb217d25f88ca3268ae374bc416287ac0adc335da0b1f7424b",
                "eyJpbnZlc3RpbmciOlt7ImJ1Y2tldF90cyI6MTc2ODQ0MjQwMCwibWF4IjoxNDY2LjIsIm1pbiI6MTQ2NC44LCJjbG9zZSI6MTQ2NS40fSx7ImJ1Y2tldF90cyI6MTc2ODQ0MzAwMCwibWF4IjoxNDY2LjAsIm1pbiI6MTQ2NS4xLCJjbG9zZSI6MTQ2NS42fV0sImtiIjpbeyJidWNrZXRfdHMiOjE3Njg0NDI0MDAsIm1heCI6MTQ2Ny4wLCJtaW4iOjE0NjYuMCwiY2xvc2UiOjE0NjYuNX1dfQ=="),
            V122File("files/graph_cache_v1_usd-krw_3m.json", "c50aef3545f78ea48f7e3309fa0c8e6c77231dcafb03a591a2a14e7e4527543e",
                "eyJzb3VyY2VzIjp7ImludmVzdGluZyI6W3siYnVja2V0X3RzIjoxNzYwNDg2NDAwLCJtYXgiOjE0MjAuMCwibWluIjoxNDEwLjAsImNsb3NlIjoxNDE1LjB9LHsiYnVja2V0X3RzIjoxNzY4NDM1MjAwLCJtYXgiOjE0NzAuMCwibWluIjoxNDYwLjAsImNsb3NlIjoxNDY1LjB9XX0sImZyZXNobmVzc0RhdGUiOiIyMDI2LTAxLTE1VDAzOjAwOjAwWiJ9"),
            V122File("files/news_cache.json", "31fb4934d96d1ec333a7a3f00255f743f61f678f569b655ee804887f912d5039",
                "W3siaWQiOiJ2MTIyLWZyZWUiLCJ0aXRsZSI6InYxMjIgZnJlZSBpdGVtIiwibGluayI6Imh0dHBzOi8vbmV3cy5laW5mb21heC5jby5rci9uZXdzL2FydGljbGVWaWV3Lmh0bWw/aWR4bm89MTIyMDAxIiwic291cmNlIjoi7Jew7ZWp7J247Y+s66el7IqkIiwiY29udGVudF90eXBlIjoiZXh0ZXJuYWxfbGluayIsInB1Ymxpc2hlZF9hdCI6IjIwMjYtMDEtMTVUMDM6MDA6MDBaIn0seyJpZCI6InYxMjItcHJlbWl1bSIsInRpdGxlIjoidjEyMiBwcmVtaXVtIGl0ZW0iLCJsaW5rIjoiaHR0cHM6Ly9meC5rYnN0YXIuY29tL25ld3MvMTIyMDAyIiwic291cmNlIjoiS0IiLCJjb250ZW50X3R5cGUiOiJleHRlcm5hbF9saW5rIiwicHVibGlzaGVkX2F0IjoiMjAyNi0wMS0xNVQwMzowMDowMFoifV0="),
            V122File("shared_prefs/push_prefs.xml", "a24eaa8c6c2471b2332bc3ff4e73bcd6bb56b79e2dcd755aa564cd70d4aeceae",
                "PD94bWwgdmVyc2lvbj0nMS4wJyBlbmNvZGluZz0ndXRmLTgnIHN0YW5kYWxvbmU9J3llcycgPz4KPG1hcD4KICAgIDxzdHJpbmcgbmFtZT0iZmNtX3Rva2VuIj52MTIyLWNhcHR1cmUtZmNtLXRva2VuPC9zdHJpbmc+CiAgICA8Ym9vbGVhbiBuYW1lPSJzaG91bGRfcmVnaXN0ZXIiIHZhbHVlPSJ0cnVlIiAvPgo8L21hcD4K"),
            V122File("shared_prefs/alert_prefs.xml", "6f077919124bfae430efa12e3c0c66c4f8d93f48b1d03f695c5100c2691a54dd",
                "PD94bWwgdmVyc2lvbj0nMS4wJyBlbmNvZGluZz0ndXRmLTgnIHN0YW5kYWxvbmU9J3llcycgPz4KPG1hcD4KICAgIDxib29sZWFuIG5hbWU9Imhhc19yZXF1ZXN0ZWRfbm90aWZpY2F0aW9uX3Blcm1pc3Npb24iIHZhbHVlPSJ0cnVlIiAvPgo8L21hcD4K")
        )

        const val ALERT_PREFS = "shared_prefs/alert_prefs.xml"

        /** The access-epoch store's file name (`ACCESS_EPOCH_STORE_NAME`): the upgrade's first PID finds none. */
        const val ACCESS_FILE = "fxi_access_epoch"

        /** The journey's holds: the app's settlement passes are answered without running, and entitlements requests wait. */
        const val HOLD_SETTLEMENT = """<boolean name="hold-settlement" value="true" />"""
        const val HOLD_ENTITLEMENTS = """<boolean name="hold-entitlements" value="true" />"""

        /** The login screen's button: what a start with no user shows. */
        const val LOGIN_MARKER = "Google로 계속하기"

        /** How long the start with no user is watched, after the login screen is up, for any use. */
        const val NO_USER_WATCH_MILLIS = 10_000L

        /** S10-9 P-12's death points, as the app passes them to the gate's observer (`E5dJourneyUpgrade.install`). */
        const val RECOVERY_EDIT = "p12-recovery-edit"
        const val RECOVERY_SAVED = "p12-recovery-saved"
        const val TARGETS_RUN = "p12-targets-run"
        const val FRESH_FLOOR = "p12-fresh-floor"

        /** S10-9 L4: the instrumentation argument that pauses P-12 ④ before it prepares its request (development runs only). */
        const val PREPARE_PAUSE = "p12PreparePauseMillis"

        /** S10-9 L4: how long P-12 ④ waits for its protected request and both intents before it fails. */
        const val PRE_FLOOR_MILLIS = 30_000L

        /** The dead PID in the death's record, as the control store keeps it (XML-escaped JSON). */
        val DIED_PID = Regex("""name="d1-died">[^<]*?&quot;pid&quot;:(\d+)""")

        /** What the upgrade keeps byte for byte: the news cache (until a fresh answer replaces it) and the permission flag. */
        val KEPT = listOf("files/news_cache.json", ALERT_PREFS)

        /** The synthetic token the v1.2.2 capture stored as its FCM registration. */
        const val LEGACY_TOKEN = "v122-capture-fcm-token"

        /** Any stored entry of a shared-preferences file. */
        val PREFS_ENTRY = Regex("""<(string|boolean|int|long|float|set) name=""")

        /** S10-9 P-13: the push preferences file, its token's name and the value the dying PID applies (`E5dJourneyDeletion`). */
        const val PUSH_MAIN = PUSH_PREFS_MAIN
        const val PUSH_TOKEN = "fcm_token"
        const val P13_VALUE = "p13-after-apply"

        /** The dying command's record in the control store: the journey's identifier, the PID and the record's nonce. */
        val P13_DIED = Regex("""name="p13-died">([^<]*)</string>""")

        /** The readers' probe directory, in the app's data directory outside what the app or [stored] reads. */
        const val PROBE = "p13_probe"

        /** Bytes the readers must refuse (Sol commit reviews r1 and r2). */
        val NOT_A_MAP = listOf("<map>broken</map>", "<map unexpected=\"1\" />", "<map><!-- p13 --></map>",
            "<map><boolean name=\"a\" value=\"yes\" /></map>", "<map xmlns=\"urn:p13\" />", "<map xmlns=\"\" />",
            "<p:map xmlns:p=\"urn:p13\" />", "<?p13 probe?><map />")

        /** Well inside the app's 15 s read timeout: a request held this long still has its client waiting. */
        const val ALIVE_MILLIS = 12_000L

        /** How long PID 2 waits, with the settlement held, for a premium request to hold. */
        const val PREMIUM_WAIT_MILLIS = 30_000L

        /** How long held requests wait for a floor before they are answered without one. */
        const val FLOOR_WAIT_MILLIS = 8_000L

        /** How long an answer is given to take effect before the absence of use is read. */
        const val ANSWER_SETTLE_MILLIS = 3_000L

        /** The fixture's KB rate (`snapshot-fx-usd-krw.json`, 1388.1) as the rate row draws it. */
        const val KB_PRICE = "1388.10"

        const val CHART = "graph_v2:inline:chart"

        /** The fixture's record of a floor the settlement set. */
        const val FLOOR = "fresh floor="

        /** The fixture's record of an answer the coordinator took. */
        val ANSWER = Regex("""answer order=(\d+) intent=(\w+) active=(true|false)""")

        /** The only intent that may grant premium. */
        const val PREMIUM_INTENT = "FORCE_PREMIUM"

        /** What the fresh answer must open: protected topic reads, socket topics and graph tab reads. */
        val USE = listOf(
            Regex("""http GET /api/v2/topics/snapshot .*"""),
            Regex("""ws .*send snapshot .*"""),
            Regex("""http GET /api/v2/graph/tab .*""")
        )

        /** What nothing but a premium owner sends: [USE], the premium graph catalog and a socket subscription. */
        val NO_USE = USE + listOf(Regex("""http GET /api/v2/graph/catalog .*"""), Regex("""ws .*recv subscribe .*"""))
    }
}

/** S10-9 P-13: the push preferences file, as the app's own user reads it (shared with S10-9 L3 scene 14). */
internal const val PUSH_PREFS_MAIN = "shared_prefs/push_prefs.xml"

/** A script run as the app's own user, before or between its processes: (stdout, stderr). */
internal fun E5dJourneyRun.asApp(script: String): Pair<String, String> {
    check(Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) { "premise: the seed reads stderr (API 31+)" }
    val (out, input, err) = instrumentation.uiAutomation.executeShellCommandRwe("run-as ${E5dJourneyControlClient.PACKAGE} sh")
    ParcelFileDescriptor.AutoCloseOutputStream(input).use { it.write(script.toByteArray()) }
    val stdout = ParcelFileDescriptor.AutoCloseInputStream(out).use { it.readBytes().decodeToString() }
    val stderr = ParcelFileDescriptor.AutoCloseInputStream(err).use { it.readBytes().decodeToString() }
    return stdout to stderr
}

/**
 * Each path as the app's own user sees it, without following a link: `present <base64>` for a regular file, `other`
 * for a link or anything else, `absent` only when looking the path itself up answers "No such file or directory"
 * (ENOENT), and `unread` when it answers anything else, such as a parent that cannot be searched. Only `absent` and
 * `present` are copies; [pushCopies] fails on the rest.
 */
internal fun E5dJourneyRun.readAsApp(paths: List<String>): List<String> {
    val (out, errors) = asApp(paths.joinToString("\n", postfix = "\necho read\n") { path ->
        "if [ -L $path ]; then echo other; elif [ -f $path ]; then printf 'present '; base64 -w 0 $path; echo; " +
            "elif [ -e $path ]; then echo other; " +
            "else case \"$(ls -d $path 2>&1)\" in *'No such file or directory') echo absent;; *) echo unread;; esac; fi"
    })
    assertEquals("reading $paths wrote nothing to stderr", "", errors)
    val lines = out.split("\n")
    assertEquals("$paths were read to the end: $out", listOf("read", ""), lines.drop(paths.size))
    return lines.take(paths.size)
}

/** The push preferences' main file and recovery copy: each absent (null) or its bytes; anything else fails. */
internal fun E5dJourneyRun.pushCopies(): Pair<ByteArray?, ByteArray?> {
    fun copy(line: String): ByteArray? = when {
        line == "absent" -> null
        line.startsWith("present ") -> Base64.decode(line.removePrefix("present "), Base64.NO_WRAP)
        else -> error("a push copy that is neither absent nor a regular file: $line")
    }
    val (main, bak) = readAsApp(listOf(PUSH_PREFS_MAIN, "$PUSH_PREFS_MAIN.bak"))
    return copy(main) to copy(bak)
}

/**
 * A shared-preferences map as name → "type:value", or null for bytes that are not one whole map: strict UTF-8, no
 * comment, CDATA, declaration or processing instruction but a leading XML declaration, a root `<map>` with no
 * attributes (namespace processing off, so a namespace declaration counts as one, as in the app's reader), and inside
 * it only whitespace and `<string name>` / `<boolean name value>` entries. Read with Android's pull parser, apart from
 * the app's reader.
 */
internal fun prefsMap(bytes: ByteArray): Map<String, String>? = try {
    val text = Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString()
    check("<!" !in text && text.indexOf("<?", 1) < 0 && (!text.startsWith("<?") || text.startsWith("<?xml ")))
    val parser = Xml.newPullParser().apply {
        setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false)
        setInput(StringReader(text))
    }
    fun next(): Int {
        var event = parser.next()
        while (event == XmlPullParser.TEXT && parser.isWhitespace) event = parser.next()
        return event
    }
    check(next() == XmlPullParser.START_TAG && parser.name == "map" && parser.attributeCount == 0)
    val values = LinkedHashMap<String, String>()
    while (next() == XmlPullParser.START_TAG) {
        val key = checkNotNull(parser.getAttributeValue(null, "name"))
        val value = when (parser.name) {
            "string" -> {
                check(parser.attributeCount == 1)
                "string:${parser.nextText()}"
            }
            "boolean" -> {
                check(parser.attributeCount == 2)
                val flag = checkNotNull(parser.getAttributeValue(null, "value"))
                check((flag == "true" || flag == "false") && parser.next() == XmlPullParser.END_TAG)
                "boolean:$flag"
            }
            else -> error("<${parser.name}>")
        }
        check(values.put(key, value) == null)
    }
    check(parser.eventType == XmlPullParser.END_TAG && parser.name == "map" && next() == XmlPullParser.END_DOCUMENT)
    values
} catch (_: Exception) {
    null
}
