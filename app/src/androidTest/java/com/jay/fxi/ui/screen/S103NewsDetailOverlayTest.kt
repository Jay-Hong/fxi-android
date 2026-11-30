package com.jay.fxi.ui.screen

import android.security.NetworkSecurityPolicy
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.webkit.WebView
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * S10-3: a KB article never reaches the in-app WebView, even from saved state, and the production network
 * policy keeps the former KB image host's cleartext exception closed. No network is used: the KB detail is
 * dismissed before any load, and the WebView control loads `about:blank`.
 */
@RunWith(AndroidJUnit4::class)
class S103NewsDetailOverlayTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private var maxWebViews = 0
    private val layoutWatch = ViewTreeObserver.OnGlobalLayoutListener { maxWebViews = maxOf(maxWebViews, webViews()) }

    @Before
    fun watchLayouts() {
        compose.runOnUiThread { compose.activity.window.decorView.viewTreeObserver.addOnGlobalLayoutListener(layoutWatch) }
    }

    @After
    fun stopWatching() {
        compose.runOnUiThread { compose.activity.window.decorView.viewTreeObserver.removeOnGlobalLayoutListener(layoutWatch) }
    }

    @Test
    fun restoredKbDetailDismissesBeforeCreatingWebView() {
        val tester = StateRestorationTester(compose)
        val webViewsAtDismiss = mutableListOf<Int>()
        var restoredUrl: String? = "unset"
        // Not snapshot state: the restored composition reads it once, so the overlay's first frame is the
        // restore itself rather than a later state change.
        var showDetail = false
        tester.setContent {
            var detailUrl by rememberSaveable { mutableStateOf<String?>(KB_URL) }
            if (showDetail) {
                detailUrl?.let { url ->
                    restoredUrl = url
                    NewsDetailOverlay(url = url, onDismiss = {
                        webViewsAtDismiss += webViews()
                        detailUrl = null
                    })
                }
            }
        }
        compose.runOnIdle { assertEquals("no WebView before the restore", 0, webViews()) }

        showDetail = true
        tester.emulateSavedInstanceStateRestore()
        compose.runOnIdle {
            assertEquals("the restored composition saw the saved KB URL", KB_URL, restoredUrl)
            assertEquals("KB detail dismissed once, with no WebView at that moment", listOf(0), webViewsAtDismiss)
            assertEquals("no WebView after the dismissal", 0, webViews())
            assertEquals("no WebView was laid out at any point", 0, maxWebViews)
        }
    }

    @Test
    fun ordinaryDetailCreatesItsWebViewAndStaysOpen() {
        var dismissals = 0
        compose.setContent { NewsDetailOverlay(url = "about:blank", onDismiss = { dismissals++ }) }

        compose.runOnIdle {
            assertEquals("ordinary detail is not dismissed", 0, dismissals)
            assertEquals("ordinary detail has one WebView", 1, webViews())
            assertTrue("the layout watch saw it", maxWebViews >= 1)
        }
    }

    @Test
    fun productionPolicyDisallowsCleartextForImageHostAndSubdomain() {
        val policy = NetworkSecurityPolicy.getInstance()
        assertFalse("former KB image host", policy.isCleartextTrafficPermitted("newsimage.einfomax.co.kr"))
        assertFalse("its subdomain", policy.isCleartextTrafficPermitted("img.newsimage.einfomax.co.kr"))
        assertFalse("the base policy", policy.isCleartextTrafficPermitted("news.example"))
    }

    private fun webViews(): Int = compose.activity.window.decorView.countWebViews()

    private fun View.countWebViews(): Int = when (this) {
        is WebView -> 1
        is ViewGroup -> (0 until childCount).sumOf { getChildAt(it).countWebViews() }
        else -> 0
    }

    private companion object {
        const val KB_URL = "https://fx.kbstar.com/quics?page=C110648&newsUniqNo=S103"
    }
}
