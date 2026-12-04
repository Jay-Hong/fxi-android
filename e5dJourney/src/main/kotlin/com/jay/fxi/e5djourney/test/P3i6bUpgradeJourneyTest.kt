package com.jay.fxi.e5djourney.test

import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.util.Base64
import android.util.Log
import androidx.test.uiautomator.By
import androidx.test.uiautomator.StaleObjectException
import androidx.test.uiautomator.UiObject2
import java.security.MessageDigest
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * P3i-6b D1 (design r2 §17, the one new device journey): an upgrade from v1.2.2 through the release-like start path.
 *
 * Before the app's first process the journey writes the v1.2.2 cache capture (354 bytes, `d91a05a9…`; the bytes of
 * `app/src/test/resources/fixtures/v122/fxi_cache.v122.preferences_pb`, provenance in its manifest) into a cleared
 * installation, with no access-epoch file, as that app left it. It also stores two holds: the app's settlement passes are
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

    private fun adopt() {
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
        // The control answers ACCESS and ANSWER only once the activity is up ("not-ready" before).
        until("the process is ready") { runCatching { run.client.ack("access", nonce) }.isSuccess }
    }

    /** A script run by the shell as the app's own user, in its data directory; its stdout and stderr, each read to its end. */
    private fun asApp(script: String): Pair<String, String> {
        check(Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) { "premise: the seed reads stderr (API 31+)" }
        val (out, input, err) = run.instrumentation.uiAutomation.executeShellCommandRwe("run-as ${E5dJourneyControlClient.PACKAGE} sh")
        ParcelFileDescriptor.AutoCloseOutputStream(input).use { it.write(script.toByteArray()) }
        val stdout = ParcelFileDescriptor.AutoCloseInputStream(out).use { it.readBytes().decodeToString() }
        val stderr = ParcelFileDescriptor.AutoCloseInputStream(err).use { it.readBytes().decodeToString() }
        return stdout to stderr
    }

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

    @Before fun setup() {
        val bytes = Base64.decode(V122_BASE64, Base64.NO_WRAP)
        assertEquals("premise: the v1.2.2 capture", 354 to V122_SHA256, bytes.size to sha256(bytes))
        preview.endProcess()
        assertEquals("premise: the installation is cleared", "Success", run.device.executeShellCommand("pm clear ${E5dJourneyControlClient.PACKAGE}").trim())
        assertTrue("premise: no app process before the upgrade's first start", noProcess())
        // No heredoc: the shell's temporary file for one goes to /data/local, which the app's user cannot write.
        val (written, errors) = asApp("""
            set -e
            mkdir -p files/datastore shared_prefs
            echo '$V122_BASE64' | base64 -d > files/datastore/fxi_cache.preferences_pb
            printf '%s\n' '<?xml version="1.0" encoding="utf-8" standalone="yes" ?>' '<map>' \
                '<boolean name="hold-settlement" value="true" />' '<boolean name="hold-entitlements" value="true" />' \
                '</map>' > shared_prefs/s106.xml
            sha256sum files/datastore/fxi_cache.preferences_pb
            ls files/datastore
            echo seeded
        """.trimIndent() + "\n")
        Log.i(TAG, "seed: $written; stderr: $errors")
        assertEquals("premise: the seed wrote nothing to stderr", "", errors)
        assertTrue("premise: the capture's bytes are in place: $written", written.contains("$V122_SHA256  files/datastore/fxi_cache.preferences_pb"))
        assertEquals("premise: only the cache is in the datastore directory: $written",
            listOf("fxi_cache.preferences_pb", "seeded"), written.lines().drop(1).filter { it.isNotBlank() })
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
        preview.endProcess()

        // --- PID 2: the same storage -----------------------------------------------------------------------------------
        run.launch()
        adopt()
        val second = run.discover()
        assertNotEquals("a new process", first.getInt("pid"), second.getInt("pid"))
        assertNotEquals(first.getString("nonce"), second.getString("nonce"))
        val restored = inspect()
        Log.i(TAG, "PID 2 at its start: $restored; ${access()}")
        // PID 2 may add rows of its own behind them; the rows PID 1 left are kept as they were.
        val rows = raw.getString("raw").split("\n")
        assertEquals("PID 2: PID 1's journal rows survive", rows, journal(restored).optString("raw").split("\n").take(rows.size))
        d1("arm")
        run.client.ack("answer", nonce) { putExtra("arg", "active") }
        // A premium request sent while the settlement is held, if the app sends one: its late answer is the negative check.
        val waited = SystemClock.elapsedRealtime()
        while (held().none { it.premium } && SystemClock.elapsedRealtime() - waited < PREMIUM_WAIT_MILLIS) SystemClock.sleep(100)
        Log.i(TAG, "PID 2 before the settlement is released: ${inspect()}; ${access()}")
        assertNoUse("PID 2 with the obligation")
        d1("release-settlement")
        val releasedAt = SystemClock.elapsedRealtime()

        // Requests from before the floor are answered and open nothing; the fresh one is a premium request started after it.
        val answered = LinkedHashMap<Long, Ticket>()
        var fresh: Ticket? = null
        until("PID 2: a fresh premium request is held after the settlement's floor", 120_000) {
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
                        val label = when {
                            floor == null -> "before any floor"
                            ticket.order > floor -> "after the floor $floor, asking no premium decision"
                            else -> "from before the floor $floor"
                        }
                        answerHeld(ticket, label)
                    }
                }
                answered[ticket.ticket] = ticket
            }
            fresh != null
        }
        val candidate = checkNotNull(fresh)
        // Late is read from the coordinator's own lines, not from which request the journey released: a premium active answer
        // it took after a floor above that answer's query was set. Both lines are written under its lock, in the order it saw.
        val record = lines()
        val setFloors = floorsSet(record)
        val late = answersOf(record).filter { a ->
            a.intent == PREMIUM_INTENT && a.active && setFloors.any { (floor, at) -> floor > a.order && at < a.sequence }
        }
        val settled = inspect()
        val settledJournal = journal(settled)
        Log.i(TAG, "PID 2 with the fresh request held: $settled; ${access()}; answered=${answered.values} late=$late floors=$setFloors")
        assertTrue("PID 2: the access file is there", settled.getBoolean("accessFile"))
        assertFalse("PID 2: the journal is settled: $settledJournal", settledJournal.getBoolean("present"))
        assertEquals("PID 2: the journal is read as absent: $settledJournal", "Absent", settledJournal.optString("kind"))
        assertTrue("PID 2: a settlement pass completed: $settled", settled.getJSONObject("passes").optInt("Completed") > 0)
        // The start's own migrations may already have emptied the cache in PID 1; this is the upgrade's end state, not the settlement's.
        assertTrue("PID 2: none of the v1.2.2 cache keys is left: ${cache(settled)}", keys(cache(settled)).intersect(V122_KEYS).isEmpty())
        assertNoUse("with the fresh request held")
        // The negative control is in hand before the positive is tried, so a failure of one is not read as the other.
        assertTrue("premise: the coordinator took a premium active answer after a floor above its query was set, and it opened " +
            "nothing: answers=${answersOf(record)} floors=$setFloors", late.isNotEmpty())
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
        run.reveal(CHART)
        run.collect(nonce, null)
    }

    private fun sha256(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private companion object {
        const val TAG = "P3i6bUpgrade"
        const val V122_SHA256 = "d91a05a9f16aaf63f35b8474859315cd03d6443e7aeaa77b8bb20ebc5ed78bb2"
        val V122_KEYS = setOf("rates", "rates_timestamp", "last_bank_usd-krw", "last_bank_jpy-krw")

        /** The capture's bytes, base64 (`fixtures/v122/fxi_cache.v122.preferences_pb`). */
        const val V122_BASE64 = "CosCCgVyYXRlcxKBAir+AVt7ImN1cnJlbmN5IjoidXNkLWtydyIsImJhbmsiOiJrYiIsInJhdGUiOjE0NjUuNSwidGltZXN0YW1wIjoiMjAyNi0wMS0xNVQwMzowMDowMFoifSx7ImN1cnJlbmN5IjoidXNkLWtydyIsImJhbmsiOiJoYW5hIiwicmF0ZSI6MTQ2Ni4wLCJ0aW1lc3RhbXAiOiIyMDI2LTAxLTE1VDAzOjAwOjAwWiJ9LHsiY3VycmVuY3kiOiJqcHkta3J3IiwiYmFuayI6ImtiIiwicmF0ZSI6OTQyLjMsInRpbWVzdGFtcCI6IjIwMjYtMDEtMTVUMDM6MDA6MDBaIn1dChoKD3JhdGVzX3RpbWVzdGFtcBIHIMjB7biPNAoZChFsYXN0X2JhbmtfdXNkLWtydxIEKgJrYgobChFsYXN0X2JhbmtfanB5LWtydxIGKgRoYW5h"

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
