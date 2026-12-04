package com.jay.fxi.service

import android.content.Context
import com.jay.fxi.data.entitlements.PurgeScope
import com.jay.fxi.data.entitlements.purge.PurgeManifest
import com.jay.fxi.data.entitlements.purge.PurgeRequest
import com.jay.fxi.data.entitlements.purge.TargetOutcome
import java.io.File
import java.io.IOException
import java.io.StringReader
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.NoSuchFileException
import java.nio.file.attribute.BasicFileAttributes
import javax.xml.parsers.DocumentBuilderFactory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.w3c.dom.Element
import org.xml.sax.InputSource
import org.xml.sax.helpers.DefaultHandler

internal const val PUSH_PREFS_NAME = "push_prefs"
internal const val PUSH_PREFS_TOKEN = "fcm_token"
internal const val PUSH_PREFS_INTENT = "should_register"

internal fun isPushPrefsScope(values: Map<String, *>): Boolean = values.all { (key, value) ->
    when (key) {
        PUSH_PREFS_TOKEN -> value is String
        PUSH_PREFS_INTENT -> value is Boolean
        else -> false
    }
}

/** The Android opener and the independent reader share the application context and the preferences name. */
internal class PushPrefsStorage(
    open: () -> android.content.SharedPreferences,
    private val file: File
) {
    constructor(context: Context) : this(
        { context.applicationContext.getSharedPreferences(PUSH_PREFS_NAME, Context.MODE_PRIVATE) },
        File(context.applicationContext.dataDir, "shared_prefs/$PUSH_PREFS_NAME.xml")
    )

    val prefs by lazy(open)
    private val writes = Mutex()
    private val purges = Mutex()
    private val lock = Any()
    private var generation = 0L
    private var closed = false

    fun capture(): Long? = synchronized(lock) { generation.takeUnless { closed } }

    suspend fun write(writer: Long?, body: () -> Unit) {
        if (writer == null) return
        writes.withLock {
            if (capture() == writer) withContext(NonCancellable + Dispatchers.IO) { body() }
        }
    }

    suspend fun purge(request: PurgeRequest): TargetOutcome {
        if (request.target != PurgeManifest.byId(PushPrefsPurgeAdapter.TARGET_ID) ||
            request.scope != PurgeScope.USER || PurgeScope.USER !in request.namespace.pending.scopes
        ) return TargetOutcome.Failed("request does not name the user push prefs target")
        return purges.withLock {
            synchronized(lock) {
                if (!closed) {
                    generation = Math.incrementExact(generation)
                    closed = true
                }
            }
            writes.withLock {
                PushPrefsPurgeAdapter(
                    { prefs },
                    { readPushPrefsStored(file) },
                    Dispatchers.IO,
                    verifyScope = { readPushPrefsFiles(file) }
                ).purge(request)
            }
        }
    }

    /**
     * P3i-6c D9a: both copies as the deletion terminal reads them, only while the writer is closed. Null while it is
     * open, since a key read then could be written again before the answer is used. Read errors propagate.
     */
    suspend fun readClosedForTerminal(): Map<String, Any>? = purges.withLock {
        if (!synchronized(lock) { closed }) return@withLock null
        withContext(Dispatchers.IO) { readPushPrefsFiles(file) }
    }

    /** The settlement owner calls this after journal and terminal work release device-wide exclusion. */
    suspend fun reopen() = purges.withLock {
        synchronized(lock) { closed = false }
    }
}

internal fun readPushPrefsStored(file: File): PushPrefsStored = try {
    if (readPushPrefsFiles(file).isEmpty()) PushPrefsStored.Empty
    else PushPrefsStored.Unconfirmed("push keys remain on disk")
} catch (_: Exception) {
    PushPrefsStored.Unconfirmed("push preferences could not be read")
}

/** Both copies can be read by Android. A recovery file is never inferred empty from the main file. */
internal fun readPushPrefsFiles(file: File): Map<String, Any> =
    readPushPrefsXml(file) + readPushPrefsXml(File(file.path + ".bak"))

private fun readPushPrefsXml(file: File): Map<String, Any> {
    val path = file.toPath()
    val attributes = try {
        Files.readAttributes(path, BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
    } catch (_: NoSuchFileException) {
        return emptyMap()
    }
    require(attributes.isRegularFile) { "Push preferences are not a regular file" }
    val xml = Charsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(Files.readAllBytes(path))).toString()
    require("<!DOCTYPE" !in xml) { "Unexpected declaration in push preferences" }
    val builder = DocumentBuilderFactory.newInstance().apply {
        isExpandEntityReferences = false
    }.newDocumentBuilder()
    builder.setEntityResolver { _, _ -> throw IOException("External resource in push preferences") }
    builder.setErrorHandler(DefaultHandler())
    val root = builder.parse(InputSource(StringReader(xml))).documentElement
    require(root.tagName == "map" && !root.hasAttributes()) { "Unexpected push preferences root" }
    val values = LinkedHashMap<String, Any>()
    for (i in 0 until root.childNodes.length) {
        val node = root.childNodes.item(i)
        if (node !is Element) {
            require(node.nodeType == org.w3c.dom.Node.TEXT_NODE && node.nodeValue.isBlank())
            continue
        }
        val key = node.getAttribute("name")
        val value: Any = when (node.tagName) {
            "string" -> {
                require(node.attributes.length == 1 && node.childNodes.let { children ->
                    (0 until children.length).all { children.item(it).nodeType == org.w3c.dom.Node.TEXT_NODE }
                })
                node.textContent
            }
            "boolean" -> {
                require(node.attributes.length == 2 && !node.hasChildNodes())
                when (node.getAttribute("value")) {
                    "true" -> true
                    "false" -> false
                    else -> error("Invalid push boolean")
                }
            }
            else -> error("Unsupported push preference type")
        }
        require(values.put(key, value) == null) { "Duplicate push preference" }
    }
    require(isPushPrefsScope(values)) { "Push preferences contain an unknown key or type" }
    return values
}
