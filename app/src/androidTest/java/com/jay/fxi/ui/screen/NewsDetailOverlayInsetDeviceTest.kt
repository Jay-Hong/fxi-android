package com.jay.fxi.ui.screen

import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.inspector.WindowInspector
import android.webkit.WebView
import androidx.activity.ComponentActivity
import androidx.activity.enableEdgeToEdge
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * UI polish ② (뉴스): the article page ends above the navigation bar, as iOS keeps its web view inside the safe area and lets only
 * the background run under the bars. Both hosts: the free 뉴스 tab's full-window dialog (`FreeNewsTab`) and the premium screen,
 * drawn edge to edge in the activity (`PremiumTopicRoute`).
 */
@SdkSuppress(minSdkVersion = 30) // WindowInsets.getInsets(Type) and isVisible(Type); WindowInspector needs only 29
@RunWith(AndroidJUnit4::class)
class NewsDetailOverlayInsetDeviceTest {

    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    /**
     * The one web view on screen: where it ends, and where its window's navigation bar starts (both on screen). Read on the main
     * thread, judged here: a failed check on the main thread would take the process down, not fail the test.
     */
    private fun webAgainstBar(): Pair<Int, Int> {
        compose.waitForIdle()
        var webs = 0
        var nav = -1
        var navShown = false
        var webShown = false
        var webWidth = 0
        var webHeight = 0
        var webBottom = 0
        var barTop = 0
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            // Every web view in a focused window, so that two in one window count as two.
            fun find(v: View): Sequence<WebView> = sequence {
                if (v is WebView) yield(v)
                if (v is ViewGroup) for (index in 0 until v.childCount) yieldAll(find(v.getChildAt(index)))
            }
            val hits = WindowInspector.getGlobalWindowViews().asSequence()
                .filter { it.hasWindowFocus() }
                .flatMap { root -> find(root).map { root to it } }
                .toList()
            webs = hits.size
            val (root, web) = hits.singleOrNull() ?: return@runOnMainSync
            val insets = root.rootWindowInsets ?: return@runOnMainSync
            nav = insets.getInsets(WindowInsets.Type.navigationBars()).bottom
            navShown = insets.isVisible(WindowInsets.Type.navigationBars())
            webShown = web.isShown
            val webAt = IntArray(2).also { web.getLocationOnScreen(it) }
            val rootAt = IntArray(2).also { root.getLocationOnScreen(it) }
            webWidth = web.width
            webHeight = web.height
            webBottom = webAt[1] + web.height
            barTop = rootAt[1] + root.height - nav
        }
        check(webs == 1) { "premise: 초점 창의 웹 화면 하나 $webs" }
        check(navShown && nav > 0) { "premise: 아래 내비게이션 막대가 보이고 창에 걸친다 $navShown $nav" }
        check(webShown && webWidth > 0 && webHeight > 0) { "premise: 웹 화면이 보이게 놓였다" }
        return webBottom to barTop
    }

    @Test fun freeNewsDialogEndsAboveTheNavigationBar() {
        compose.setContent {
            Dialog(onDismissRequest = {}, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
                NewsDetailOverlay(url = "about:blank", onDismiss = {})
            }
        }
        val (web, bar) = webAgainstBar()
        check(web <= bar) { "무료 뉴스 기사가 내비게이션 막대 아래로 ${web - bar}px 들어간다" }
    }

    @Test fun edgeToEdgeScreenEndsAboveTheNavigationBar() {
        compose.runOnUiThread { compose.activity.enableEdgeToEdge() }
        compose.setContent { NewsDetailOverlay(url = "about:blank", onDismiss = {}) }
        val (web, bar) = webAgainstBar()
        check(web <= bar) { "유료 화면의 뉴스 기사가 내비게이션 막대 아래로 ${web - bar}px 들어간다" }
    }
}
