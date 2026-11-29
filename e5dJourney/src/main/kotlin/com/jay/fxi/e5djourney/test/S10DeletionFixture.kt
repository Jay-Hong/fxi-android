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
        require(size in 0..8192)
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
        val attempt = nextAttempt.incrementAndGet()
        db.execSQL("INSERT INTO callers VALUES (?, ?)", arrayOf(attempt, caller))
        val uid = if (headers["authorization"] == "Bearer e5d-journey-token") "A" else null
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
                    val guarded = if (ordered) " WHERE NOT EXISTS (SELECT uid FROM deleted WHERE uid='A')" else ""
                    db.execSQL("INSERT OR REPLACE INTO devices SELECT 'A', ?" + guarded, arrayOf(body.getString("device_token")))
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
            "DELETE /api/user/me" -> {
                commit {
                    db.execSQL("DELETE FROM devices WHERE uid='A'")
                    db.execSQL("DELETE FROM server_rows WHERE uid='A'")
                    db.execSQL("INSERT OR IGNORE INTO deleted VALUES ('A')")
                }
                deletes.incrementAndGet()
                log(attempt, request, "response-204", uid, countA(), countA())
                reply("204 No Content")
            }
            else -> reply("404 Not Found")
        }
    }

    override fun close() {
        release.countDown()
        listener.close()
        workers.shutdown()
        check(workers.awaitTermination(30, TimeUnit.SECONDS))
        db.close()
    }
}
