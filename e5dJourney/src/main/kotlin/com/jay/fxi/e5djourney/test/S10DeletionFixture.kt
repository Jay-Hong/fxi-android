package com.jay.fxi.e5djourney.test

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.os.SystemClock
import java.io.File
import java.util.UUID
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/** This ledger lives in the test APK and survives replacement of the target PID. */
internal class S10DeletionFixture(context: Context) : AutoCloseable {
    private val listener = ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"))
    private val workers = Executors.newCachedThreadPool()
    val port = listener.localPort
    val posts = AtomicInteger()
    val deletes = AtomicInteger()
    val received = CountDownLatch(1)
    val release = CountDownLatch(1)
    val committed = CountDownLatch(1)
    @Volatile var delayPost = false
    @Volatile var loseReply = false
    @Volatile var ordered = false

    /** S10-6: how the next account DELETE is answered, once; then back to [DeleteMode.COMMIT_204]. */
    /** STATUS_404 answers as a server without the ordered route (no SV-G) would: nothing is committed. */
    enum class DeleteMode { COMMIT_204, HOLD_THEN_503, STATUS_503, COMMIT_THEN_DROP, DROP_BEFORE_COMMIT, COMMIT_200, STATUS_401, STATUS_404 }
    @Volatile var nextDelete = DeleteMode.COMMIT_204
    val deleteReceived = java.util.concurrent.Semaphore(0)
    val deleteRelease = java.util.concurrent.Semaphore(0)
    val deaths = java.util.concurrent.LinkedBlockingQueue<org.json.JSONObject>()

    /** How `/api/s106/ordering` answers: the ledger's evidence, an absent endpoint, or a dropped call (S106 §2, §3). */
    enum class OrderingMode { ANSWER, ABSENT, DROP }
    @Volatile var orderingMode = OrderingMode.ANSWER
    /**
     * Restoration completes only when released while held; each one is recorded with the UID the app found. The hold, the
     * check of it and the registration of a held request share [restoreLock], so a request that saw the hold is always
     * registered before [releaseAllRestorations] can take the list, and none is left waiting past the test or [close].
     */
    private val restoreLock = Any()
    private var holdRestore = false
    /** One held restoration: who asked, for which local UID, and the handle that releases that request alone. */
    class RestoreArrival(val caller: String, val uid: String) {
        val release = CountDownLatch(1)
    }
    /** Each restoration that entered the hold, so a test releases exactly the request it observed. */
    val restoreArrivals = java.util.concurrent.LinkedBlockingQueue<RestoreArrival>()
    private val heldRestorations = ArrayList<RestoreArrival>()

    /** Holds every restoration that arrives from now on, until [releaseAllRestorations]. */
    fun holdRestorations() = synchronized(restoreLock) { holdRestore = true }

    /** Ends the hold and releases every request it still holds, under the lock their registration took. */
    fun releaseAllRestorations() {
        val held = synchronized(restoreLock) {
            holdRestore = false
            heldRestorations.toList().also { heldRestorations.clear() }
        }
        held.forEach { it.release.countDown() }
    }
    /** Ordering questions answered or refused, in any mode. */
    val orderingQueries = AtomicInteger()
    /** The SDK callback is delivered only when released while held. */
    @Volatile var holdCallback = false
    val callbackRelease = java.util.concurrent.Semaphore(0)
    /**
     * S10-9 L3 (`l3_design.astra.r1` §3): RevenueCat's remote side for this run — its current user, or null for RC not
     * configured (a build without a key, as every other run has it). Each logout is recorded with the user it left.
     */
    @Volatile var rcUser: String? = null
    private val rcLock = Any()
    private val directory = File(context.filesDir, "s10-deletion/${UUID.randomUUID()}")
    private val db: SQLiteDatabase
    private val nextAttempt = AtomicInteger()

    fun rows(): Set<String> = db.rawQuery("SELECT uid FROM devices", null).use { cursor ->
        buildSet { while (cursor.moveToNext()) add(cursor.getString(0)) }
    }

    fun hasDevice(uid: String, token: String): Boolean = android.database.DatabaseUtils.longForQuery(db,
        "SELECT count(*) FROM devices WHERE uid=? AND token=?", arrayOf(uid, token)) == 1L

    fun accountRows(): Set<String> = db.rawQuery("SELECT uid FROM server_rows", null).use { cursor ->
        buildSet { while (cursor.moveToNext()) add(cursor.getString(0)) }
    }

    private fun log(attempt: Int, methodPath: String, phase: String, uid: String?, before: Int, after: Int,
                    beforeRows: Int = countAccountA()) {
        db.execSQL("INSERT INTO requests(attempt, method_path, phase, uid, before_count, after_count, before_rows, after_rows, sentinel, b_rows, nanos) " +
            "VALUES (?, ?, ?, ?, ?, ?, ?, (SELECT count(*) FROM server_rows WHERE uid='A'), " +
            "(SELECT count(*) FROM devices WHERE uid='B'), (SELECT count(*) FROM server_rows WHERE uid='B'), ?)",
            arrayOf(attempt, methodPath, phase, uid, before, after, beforeRows, SystemClock.elapsedRealtimeNanos()))
    }

    fun checkpoint(pid: Int, nonce: String, stage: String, counters: String) {
        db.execSQL("INSERT INTO observations VALUES (?, ?, ?, ?, ?)",
            arrayOf(pid, nonce, stage, counters, SystemClock.elapsedRealtimeNanos()))
    }

    private fun countAccountA() = android.database.DatabaseUtils.longForQuery(db,
        "SELECT count(*) FROM server_rows WHERE uid='A'", null).toInt()

    private fun countA() = android.database.DatabaseUtils.longForQuery(db,
        "SELECT count(*) FROM devices WHERE uid='A'", null).toInt()

    // Only the test APK owns the entire synthetic server history for this run. A previous
    // process's received mutation needs its own terminal result, irrespective of PID or timeouts.
    fun priorMutationsSettled(currentNonce: String): Boolean = android.database.DatabaseUtils.longForQuery(db, """
        SELECT count(*) FROM requests AS r WHERE r.phase='received' AND r.uid='A'
        AND r.method_path='POST /api/register-device'
        AND r.attempt IN (SELECT attempt FROM callers WHERE nonce<>?)
        AND NOT EXISTS (SELECT 1 FROM requests AS t WHERE t.attempt=r.attempt AND t.phase='response-200')
    """.trimIndent(), arrayOf(currentNonce)) == 0L

    fun commits(): List<String> = db.rawQuery("SELECT method_path FROM requests WHERE phase='commit' ORDER BY seq", null).use {
        buildList { while (it.moveToNext()) add(it.getString(0)) }
    }

    init {
        check(directory.mkdirs())
        db = SQLiteDatabase.openOrCreateDatabase(File(directory, "ledger.sqlite"), null)
        db.execSQL("CREATE TABLE server_rows(uid TEXT PRIMARY KEY)")
        db.execSQL("INSERT INTO server_rows VALUES ('A'), ('B')")
        db.execSQL("CREATE TABLE devices(uid TEXT PRIMARY KEY, token TEXT)")
        db.execSQL("INSERT INTO devices VALUES ('B', 'sentinel')")
        db.execSQL("CREATE TABLE deleted(uid TEXT PRIMARY KEY)")
        db.execSQL("CREATE TABLE requests(seq INTEGER PRIMARY KEY, attempt INTEGER, method_path TEXT, phase TEXT, " +
            "uid TEXT, before_count INTEGER, after_count INTEGER, before_rows INTEGER, after_rows INTEGER, " +
            "sentinel INTEGER, b_rows INTEGER, nanos INTEGER)")
        db.execSQL("CREATE TABLE callers(attempt INTEGER PRIMARY KEY, nonce TEXT NOT NULL)")
        db.execSQL("CREATE TABLE observations(pid INTEGER, nonce TEXT, stage TEXT, counters TEXT, nanos INTEGER)")
        // S10-6: the SDK's remote side, the callbacks delivered, and the deaths each run asked for.
        db.execSQL("CREATE TABLE sdk(seq INTEGER PRIMARY KEY, uid TEXT, outcome TEXT, nonce TEXT, nanos INTEGER)")
        db.execSQL("CREATE TABLE callbacks(seq INTEGER PRIMARY KEY, uid TEXT, outcome TEXT, nonce TEXT, nanos INTEGER)")
        db.execSQL("CREATE TABLE firebase_deleted(uid TEXT PRIMARY KEY)")
        db.execSQL("CREATE TABLE deaths(seq INTEGER PRIMARY KEY, run TEXT, pid INTEGER, nonce TEXT, point TEXT, op TEXT, " +
            "phase TEXT, server_attempt INTEGER, sdk_attempt INTEGER, nanos INTEGER, report TEXT)")
        db.execSQL("CREATE TABLE restorations(seq INTEGER PRIMARY KEY, nonce TEXT, uid TEXT, deleted INTEGER, nanos INTEGER)")
        db.execSQL("CREATE TABLE signouts(seq INTEGER PRIMARY KEY, nonce TEXT, target TEXT, before_uid TEXT, after_uid TEXT, nanos INTEGER)")
        // S10-9 L3: RevenueCat's calls with the user before and after each, and each record a port was handed, as reported.
        db.execSQL("CREATE TABLE rc(seq INTEGER PRIMARY KEY, call TEXT, before_uid TEXT, after_uid TEXT, nonce TEXT, nanos INTEGER)")
        db.execSQL("CREATE TABLE seen(seq INTEGER PRIMARY KEY, kind TEXT, nonce TEXT, nanos INTEGER, report TEXT)")
        workers.execute {
            while (!listener.isClosed) {
                val socket = try { listener.accept() } catch (closed: java.net.SocketException) {
                    if (listener.isClosed) break else throw closed
                }
                workers.execute { socket.use(::serve) }
            }
        }
    }

    private fun serve(socket: Socket) {
        socket.soTimeout = 10000
        val input = socket.getInputStream().bufferedReader(Charsets.US_ASCII)
        val request = input.readLine()?.substringBeforeLast(" HTTP/") ?: return
        val headers = mutableMapOf<String, String>()
        while (true) {
            val line = input.readLine() ?: return
            if (line.isEmpty()) break
            headers[line.substringBefore(':').lowercase()] = line.substringAfter(':').trim()
        }
        val size = headers["content-length"]?.toInt() ?: 0
        // S10-9 L4 (dev r1): a death report now carries the four preference files twice (before the held answer's release and
        // after its return), past the 8 KiB this ledger first allowed.
        require(size in 0..65536)
        val payload = CharArray(size)
        var offset = 0
        while (offset < size) {
            val read = input.read(payload, offset, size - offset)
            if (read < 0) return
            offset += read
        }
        fun reply(code: String) {
            socket.getOutputStream().write("HTTP/1.1 $code\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
            socket.getOutputStream().flush()
        }
        val caller = headers["x-s105-process"] ?: return reply("400 Bad Request")
        if (request.startsWith("POST /api/s106/") || request.startsWith("GET /api/s106/")) return s106(request, String(payload), caller, socket)
        val attempt = nextAttempt.incrementAndGet()
        db.execSQL("INSERT INTO callers VALUES (?, ?)", arrayOf(attempt, caller))
        val uid = when (headers["authorization"]) {
            "Bearer e5d-journey-token" -> "A"
            "Bearer e5d-journey-token-b" -> "B"
            else -> null
        }
        val receivedCount = countA()
        log(attempt, request, "received", uid, receivedCount, receivedCount)
        if (uid == null) {
            log(attempt, request, "401", null, receivedCount, receivedCount)
            return reply("401 Unauthorized")
        }
        fun commit(change: () -> Unit) {
            db.beginTransaction()
            try {
                val before = countA()
                val beforeRows = countAccountA()
                change()
                log(attempt, request, "commit", uid, before, countA(), beforeRows)
                db.setTransactionSuccessful()
            } finally {
                db.endTransaction()
            }
        }
        when (request) {
            "POST /api/register-device" -> {
                val body = org.json.JSONObject(String(payload))
                require(body.getString("platform") == "android" && body.getString("device_token").isNotEmpty())
                val fixtureRotation = body.getString("device_token") == "s105-fixture-device-token"
                if (fixtureRotation) posts.incrementAndGet()
                val controlled = delayPost && fixtureRotation
                val dropped = controlled && loseReply
                if (controlled) received.countDown()
                if (dropped) {
                    log(attempt, request, "response-lost", uid, countA(), countA())
                    socket.close()
                }
                if (controlled) check(release.await(60, TimeUnit.SECONDS))
                commit {
                    // Bound to the bearer's account: a B registration writes B's row, and the tombstone guards that account.
                    if (ordered) {
                        db.execSQL("INSERT OR REPLACE INTO devices SELECT ?, ? WHERE NOT EXISTS (SELECT uid FROM deleted WHERE uid=?)",
                            arrayOf(uid, body.getString("device_token"), uid))
                    } else {
                        db.execSQL("INSERT OR REPLACE INTO devices SELECT ?, ?", arrayOf(uid, body.getString("device_token")))
                    }
                }
                if (controlled) committed.countDown()
                if (!dropped) {
                    log(attempt, request, "response-200", uid, countA(), countA())
                    reply("200 OK")
                }
            }
            "DELETE /api/register-device" -> {
                val token = String(payload)
                require(token.isNotBlank())
                commit { db.delete("devices", "uid=? AND token=?", arrayOf(uid, token)) }
                log(attempt, request, "response-204", uid, countA(), countA())
                reply("204 No Content")
            }
            "DELETE /api/user/me/ordered" -> {
                val mode = nextDelete
                nextDelete = DeleteMode.COMMIT_204
                deleteReceived.release()
                fun commitDelete() = commit {
                    db.execSQL("DELETE FROM devices WHERE uid=?", arrayOf(uid))
                    db.execSQL("DELETE FROM server_rows WHERE uid=?", arrayOf(uid))
                    db.execSQL("INSERT OR IGNORE INTO deleted VALUES (?)", arrayOf(uid))
                }
                when (mode) {
                    DeleteMode.HOLD_THEN_503 -> {
                        log(attempt, request, "held", uid, countA(), countA())
                        check(deleteRelease.tryAcquire(120, TimeUnit.SECONDS))
                        log(attempt, request, "response-503", uid, countA(), countA())
                        return reply("503 Service Unavailable")
                    }
                    DeleteMode.STATUS_503 -> {
                        log(attempt, request, "response-503", uid, countA(), countA())
                        return reply("503 Service Unavailable")
                    }
                    DeleteMode.DROP_BEFORE_COMMIT -> {
                        log(attempt, request, "dropped-before-commit", uid, countA(), countA())
                        return socket.close()
                    }
                    DeleteMode.STATUS_401 -> {
                        log(attempt, request, "401", uid, countA(), countA())
                        return reply("401 Unauthorized")
                    }
                    DeleteMode.STATUS_404 -> {
                        log(attempt, request, "response-404", uid, countA(), countA())
                        return reply("404 Not Found")
                    }
                    else -> Unit
                }
                commitDelete()
                deletes.incrementAndGet()
                when (mode) {
                    DeleteMode.COMMIT_THEN_DROP -> {
                        log(attempt, request, "response-lost", uid, countA(), countA())
                        socket.close()
                    }
                    DeleteMode.COMMIT_200 -> {
                        log(attempt, request, "response-200", uid, countA(), countA())
                        reply("200 OK")
                    }
                    else -> {
                        log(attempt, request, "response-204", uid, countA(), countA())
                        reply("204 No Content")
                    }
                }
            }
            else -> reply("404 Not Found")
        }
    }

    /** The account DELETEs that reached a commit: (attempt, rows of A before, after). */
    fun accountDeletes(): List<Triple<Int, Int, Int>> = db.rawQuery(
        "SELECT attempt, before_rows, after_rows FROM requests WHERE method_path='DELETE /api/user/me/ordered' AND phase='commit' ORDER BY seq",
        null).use { c -> buildList { while (c.moveToNext()) add(Triple(c.getInt(0), c.getInt(1), c.getInt(2))) } }

    fun deleteRequests(): Int = android.database.DatabaseUtils.longForQuery(db,
        "SELECT count(*) FROM requests WHERE method_path='DELETE /api/user/me/ordered' AND phase='received'", null).toInt()

    /** The account DELETEs in one PID's record ([lines]): the app's `http` lines for the ordered route or the legacy one. */
    fun accountDeletionWire(lines: List<String>): List<String> =
        E5dJourneyTraffic.server(lines, 0).filter { line ->
            line.stream == "http" && line.text.substringBefore(" q=").substringBefore(" -> ") in
                setOf("DELETE /api/user/me", "DELETE /api/user/me/ordered")
        }.map { it.text }

    /** Each received ordered DELETE: (attempt, the sending process's nonce), in order. */
    fun deleteCallers(): List<Pair<Int, String>> = db.rawQuery(
        "SELECT r.attempt, c.nonce FROM requests r JOIN callers c ON c.attempt=r.attempt " +
            "WHERE r.method_path='DELETE /api/user/me/ordered' AND r.phase='received' ORDER BY r.seq",
        null
    ).use { c -> buildList { while (c.moveToNext()) add(c.getInt(0) to c.getString(1)) } }

    fun sdkAttempts(): List<String> = db.rawQuery("SELECT uid || ':' || outcome FROM sdk ORDER BY seq", null).use { c ->
        buildList { while (c.moveToNext()) add(c.getString(0)) }
    }

    fun callbacks(): Int = android.database.DatabaseUtils.longForQuery(db, "SELECT count(*) FROM callbacks", null).toInt()

    /** Each restoration the app completed: (caller nonce, the local UID it found or "", whether that account was gone remotely). */
    fun restorations(): List<Triple<String, String, Boolean>> = db.rawQuery("SELECT nonce, uid, deleted FROM restorations ORDER BY seq", null)
        .use { c -> buildList { while (c.moveToNext()) add(Triple(c.getString(0), c.getString(1), c.getInt(2) == 1)) } }

    /** The account each received account DELETE was authorized as, in order (null for an unknown bearer). */
    fun deleteUids(): List<String?> = db.rawQuery(
        "SELECT uid FROM requests WHERE method_path='DELETE /api/user/me/ordered' AND phase='received' ORDER BY seq", null)
        .use { c -> buildList { while (c.moveToNext()) add(c.getString(0)) } }

    /** The deletion flow's sign-outs: (target, session before, session after). */
    fun signouts(): List<Triple<String, String, String>> = db.rawQuery(
        "SELECT target, before_uid, after_uid FROM signouts ORDER BY seq", null)
        .use { c -> buildList { while (c.moveToNext()) add(Triple(c.getString(0), c.getString(1), c.getString(2))) } }

    /** The stored death reports, in order. */
    fun deathReports(): List<org.json.JSONObject> = db.rawQuery("SELECT report FROM deaths ORDER BY seq", null)
        .use { c -> buildList { while (c.moveToNext()) add(org.json.JSONObject(c.getString(0))) } }

    /** The device token a server account holds, or null. */
    fun deviceOf(uid: String): String? = db.rawQuery("SELECT token FROM devices WHERE uid=?", arrayOf(uid))
        .use { c -> if (c.moveToNext()) c.getString(0) else null }

    /** One request path's history: (attempt, phase), in order. */
    fun phases(methodPath: String): List<Pair<Int, String>> = db.rawQuery(
        "SELECT attempt, phase FROM requests WHERE method_path=? ORDER BY seq", arrayOf(methodPath))
        .use { c -> buildList { while (c.moveToNext()) add(c.getInt(0) to c.getString(1)) } }

    fun remoteDeleted(uid: String): Boolean = android.database.DatabaseUtils.longForQuery(db,
        "SELECT count(*) FROM firebase_deleted WHERE uid=?", arrayOf(uid)) == 1L

    /** S10-9 L3: RevenueCat's calls in order, each as (call, user before, user after); a logout's after is RC's anonymous user. */
    fun rcCalls(): List<Triple<String, String, String>> = db.rawQuery("SELECT call, before_uid, after_uid FROM rc ORDER BY seq", null)
        .use { c -> buildList { while (c.moveToNext()) add(Triple(c.getString(0), c.getString(1), c.getString(2))) } }

    /** S10-9 L3: each record a port was handed ([kind] `resume` or `confirm`), with the caller's nonce, in order. */
    fun seen(kind: String): List<org.json.JSONObject> = db.rawQuery("SELECT nonce, report FROM seen WHERE kind=? ORDER BY seq", arrayOf(kind))
        .use { c -> buildList { while (c.moveToNext()) add(org.json.JSONObject(c.getString(1)).put("nonce", c.getString(0))) } }

    /** The S10-6 calls of the app's fixtures: SDK attempts, callbacks, the remote state and the death reports. */
    private fun s106(request: String, body: String, caller: String, socket: Socket) {
        fun reply(code: String, json: String = "{}") {
            val bytes = json.toByteArray()
            socket.getOutputStream().write(("HTTP/1.1 $code\r\nContent-Type: application/json\r\nContent-Length: ${bytes.size}\r\n" +
                "Connection: close\r\n\r\n").toByteArray() + bytes)
            socket.getOutputStream().flush()
        }
        val now = SystemClock.elapsedRealtimeNanos()
        when {
            request == "POST /api/s106/sdk" -> {
                val json = org.json.JSONObject(body)
                db.execSQL("INSERT INTO sdk(uid, outcome, nonce, nanos) VALUES (?, ?, ?, ?)",
                    arrayOf(json.getString("uid"), json.getString("outcome"), caller, now))
                if (json.getString("outcome") == "DELETED") {
                    db.execSQL("INSERT OR IGNORE INTO firebase_deleted VALUES (?)", arrayOf(json.getString("uid")))
                }
                reply("200 OK")
            }
            request == "GET /api/s106/ordering" -> when (orderingMode.also { orderingQueries.incrementAndGet() }) {
                OrderingMode.ANSWER -> reply("200 OK", org.json.JSONObject().put("ordered", ordered)
                    .put("priorSettled", priorMutationsSettled(caller)).toString())
                OrderingMode.ABSENT -> reply("404 Not Found")
                OrderingMode.DROP -> socket.close()
            }
            request.startsWith("GET /api/s106/restored?uid=") -> {
                val uid = request.substringAfter("uid=")
                val arrival = synchronized(restoreLock) {
                    if (!holdRestore) null else RestoreArrival(caller, uid).also { heldRestorations += it; restoreArrivals.put(it) }
                }
                if (arrival != null) check(arrival.release.await(120, TimeUnit.SECONDS))
                val gone = uid.isNotEmpty() && remoteDeleted(uid)
                db.execSQL("INSERT INTO restorations(nonce, uid, deleted, nanos) VALUES (?, ?, ?, ?)", arrayOf(caller, uid, if (gone) 1 else 0, now))
                reply("200 OK", org.json.JSONObject().put("deleted", gone).toString())
            }
            request == "POST /api/s106/signout" -> {
                val json = org.json.JSONObject(body)
                db.execSQL("INSERT INTO signouts(nonce, target, before_uid, after_uid, nanos) VALUES (?, ?, ?, ?, ?)",
                    arrayOf(caller, json.getString("target"), json.optString("before"), json.optString("after"), now))
                reply("200 OK")
            }
            request == "POST /api/s106/callback" -> {
                if (holdCallback) check(callbackRelease.tryAcquire(120, TimeUnit.SECONDS))
                val json = org.json.JSONObject(body)
                db.execSQL("INSERT INTO callbacks(uid, outcome, nonce, nanos) VALUES (?, ?, ?, ?)",
                    arrayOf(json.getString("uid"), json.getString("outcome"), caller, now))
                reply("200 OK")
            }
            request == "POST /api/s106/death" -> {
                val json = org.json.JSONObject(body)
                // S10-9 L3: a report is the sending process's own; one naming another process's nonce is refused, unstored.
                if (json.getString("nonce") != caller) return reply("409 Conflict")
                // The whole report is stored before the ACK; the queue only hands it to the waiting test.
                db.execSQL("INSERT INTO deaths(run, pid, nonce, point, op, phase, server_attempt, sdk_attempt, nanos, report) " +
                    "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)", arrayOf(json.optString("run"), json.getInt("pid"), json.getString("nonce"),
                    json.getString("point"), json.optString("op"), json.optString("phase"), json.optLong("serverAttempt"),
                    json.optLong("sdkAttempt"), now, body))
                deaths.put(json)
                reply("200 OK")
            }
            request == "GET /api/s106/rc" -> synchronized(rcLock) {
                val user = rcUser
                reply("200 OK", if (user == null) org.json.JSONObject().put("configured", false).toString()
                else org.json.JSONObject().put("configured", true).put("uid", user).put("anonymous", user == RC_ANONYMOUS).toString())
            }
            // RC's logout: recorded with the user it left, which becomes RC's anonymous user. Not configured has no user to leave.
            request == "POST /api/s106/rc/logout" -> synchronized(rcLock) {
                val before = rcUser ?: return@synchronized reply("409 Conflict")
                db.execSQL("INSERT INTO rc(call, before_uid, after_uid, nonce, nanos) VALUES ('logout', ?, ?, ?, ?)",
                    arrayOf(before, RC_ANONYMOUS, caller, now))
                rcUser = RC_ANONYMOUS
                reply("200 OK", org.json.JSONObject().put("ok", true).toString())
            }
            // Any other RC call: this build has no key, so none is expected; each is recorded to be counted.
            request == "POST /api/s106/rc/unexpected" -> synchronized(rcLock) {
                val call = org.json.JSONObject(body).getString("call")
                db.execSQL("INSERT INTO rc(call, before_uid, after_uid, nonce, nanos) VALUES (?, ?, ?, ?, ?)",
                    arrayOf(call, rcUser.orEmpty(), rcUser.orEmpty(), caller, now))
                reply("200 OK")
            }
            request == "POST /api/s106/seen" -> {
                db.execSQL("INSERT INTO seen(kind, nonce, nanos, report) VALUES (?, ?, ?, ?)",
                    arrayOf(org.json.JSONObject(body).getString("kind"), caller, now, body))
                reply("200 OK")
            }
            else -> reply("404 Not Found")
        }
    }

    companion object {
        /** RC's user after a logout, in RevenueCat's own anonymous form. */
        const val RC_ANONYMOUS = "\$RCAnonymousID:s106"
    }

    override fun close() {
        release.countDown()
        deleteRelease.release(16)
        releaseAllRestorations()
        callbackRelease.release(16)
        listener.close()
        workers.shutdown()
        check(workers.awaitTermination(30, TimeUnit.SECONDS))
        db.close()
    }
}
