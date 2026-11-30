package com.jay.fxi.ui.screen

import android.app.Instrumentation
import android.content.ContextWrapper
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import com.jay.fxi.domain.model.NewsItem
import kotlinx.datetime.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/**
 * S10-3 phone smoke, run once on the real phone with `install -r` + `am instrument`; without the
 * `s103KbUrl` argument it is skipped, so CI and the emulator never run it.
 *
 * Asserts the KB tap starts exactly one VIEW intent for the original public KB link and that another app
 * comes to the foreground, and that the PDF tap still carries its original URI. Reported, not asserted:
 * whether the article answered (missing versus network failure), and which package took the KB link. A
 * chooser or an app link there leaves the browser handoff unverified, and the article's body and images
 * are not observed from this process.
 */
@RunWith(AndroidJUnit4::class)
class S103KbPhoneSmokeTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun kbArticleHandsOffToBrowserAndPdfKeepsOriginalIntent() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val arguments = InstrumentationRegistry.getArguments()
        val kbUrl = arguments.getString("s103KbUrl")
        assumeTrue("s103KbUrl not given: the phone smoke is not run", kbUrl != null)
        kbUrl!!
        val pdfUrl = arguments.getString("s103PdfUrl") ?: "https://rreport.einfomax.co.kr/s103/report.pdf"
        val report = Bundle()
        report.putString("s103_article", articleState(kbUrl))

        val pdfIntents = mutableListOf<Intent>()
        val capturing = object : ContextWrapper(compose.activity) {
            override fun startActivity(intent: Intent) = startActivity(intent, null)

            override fun startActivity(intent: Intent, options: Bundle?) {
                pdfIntents += Intent(intent)
            }
        }
        var kbPhase by mutableStateOf(false)
        compose.setContent {
            val pdf = article("pdf", PDF_TITLE, pdfUrl, "report_pdf")
            val kb = article("kb", KB_TITLE, kbUrl, "external_link")
            if (kbPhase) {
                NewsTabContent(
                    newsItems = listOf(kb), isLoading = false, error = null, refreshTrigger = 0, isPremium = true,
                    isTabVisible = true, isDetailOpen = false, onRetry = {}, onDetailOpen = { detailUrls += it },
                    admitKbArticle = { true }
                )
            } else {
                CompositionLocalProvider(LocalContext provides capturing) {
                    NewsTabContent(
                        newsItems = listOf(pdf), isLoading = false, error = null, refreshTrigger = 0, isPremium = true,
                        isTabVisible = true, isDetailOpen = false, onRetry = {}, onDetailOpen = { detailUrls += it },
                        admitKbArticle = { true }
                    )
                }
            }
        }

        compose.onNodeWithText(PDF_TITLE).performClick()
        compose.runOnIdle {
            assertEquals("PDF Intent count", 1, pdfIntents.size)
            assertEquals(Intent.ACTION_VIEW, pdfIntents.single().action)
            assertEquals("PDF keeps its original URI", pdfUrl, pdfIntents.single().dataString)
            kbPhase = true
        }

        val kbIntents = mutableListOf<Intent>()
        val monitor = object : Instrumentation.ActivityMonitor() {
            override fun onStartActivity(intent: Intent): Instrumentation.ActivityResult? {
                kbIntents += Intent(intent)
                return null
            }
        }
        instrumentation.addMonitor(monitor)
        val device = UiDevice.getInstance(instrumentation)
        val ownPackage = compose.activity.packageName
        try {
            compose.onNodeWithText(KB_TITLE).performClick()
            compose.runOnIdle {
                assertEquals("KB detail callback count", 0, detailUrls.size)
                assertEquals("KB VIEW intent count", 1, kbIntents.size)
                assertEquals(Intent.ACTION_VIEW, kbIntents.single().action)
                assertEquals(kbUrl, kbIntents.single().dataString)
            }
            val left = device.wait(Until.gone(By.pkg(ownPackage).depth(0)), HANDOFF_TIMEOUT_MS) == true
            val foreground = device.currentPackageName
            report.putInt("s103_kb_view_intents", kbIntents.size)
            report.putString("s103_kb_foreground_package", foreground)
            report.putBoolean("s103_kb_left_app", left)
            report.putString("s103_kb_handoff", handoffState(foreground))
            instrumentation.sendStatus(0, report)

            assertTrue("the app window was left", left)
            assertTrue("an external foreground package was observed",
                !foreground.isNullOrBlank() && foreground != ownPackage)
        } finally {
            instrumentation.removeMonitor(monitor)
        }
    }

    private val detailUrls = mutableListOf<String>()

    private fun articleState(link: String): String = try {
        val connection = URL(link).openConnection() as HttpURLConnection
        connection.connectTimeout = PROBE_TIMEOUT_MS
        connection.readTimeout = PROBE_TIMEOUT_MS
        connection.instanceFollowRedirects = false
        try {
            when (val code = connection.responseCode) {
                in 200..299 -> "reachable:$code"
                in 300..399 -> "redirect:$code"
                404, 410 -> "missing:$code"
                else -> "http:$code"
            }
        } finally {
            connection.disconnect()
        }
    } catch (error: IOException) {
        "network_failure:${error.javaClass.simpleName}"
    }

    private fun handoffState(foreground: String?): String = when {
        foreground == null -> "unverified:no_foreground"
        foreground == "android" || foreground.endsWith(".intentresolver") -> "unverified:chooser"
        else -> "unverified:external_package_only"
    }

    private fun article(id: String, title: String, link: String, contentType: String) = NewsItem(
        id = id,
        title = title,
        link = link,
        source = "S10-3 smoke",
        contentType = contentType,
        publishedAt = Instant.parse("2026-11-29T00:00:00Z")
    )

    private companion object {
        const val KB_TITLE = "S10-3 KB 기사"
        const val PDF_TITLE = "S10-3 보고서"
        const val HANDOFF_TIMEOUT_MS = 15_000L
        const val PROBE_TIMEOUT_MS = 10_000
    }
}
