package com.jay.fxi.ui.free

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.jay.fxi.domain.model.FreeTab
import com.jay.fxi.domain.model.NewsItem
import com.jay.fxi.domain.repository.NewsRepository
import com.jay.fxi.ui.viewmodel.NewsViewModel
import kotlinx.datetime.Clock
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Astra ② r3 P4: an article left open on 뉴스 belongs to the account that opened it. Recreated for the same account — a
 * rotation — it is open again; the next account's first 뉴스 page is the list. The route hands a new account an empty
 * selection first (`forOwner`), so the pager leaves and comes back, which is the path this takes.
 */
@RunWith(AndroidJUnit4::class)
class FreeNewsAccountStateDeviceTest {
    @get:Rule val rule = createComposeRule()

    private class OneArticle : NewsRepository {
        override suspend fun fetchNews(limit: Int, hours: Double) = listOf(ARTICLE)
        override suspend fun saveCache(items: List<NewsItem>) {}
        override suspend fun loadCache(): List<NewsItem>? = null
    }

    /**
     * No Hilt in these tests: `hiltViewModel()` reads the owner's own store when the owner offers no default factory, so a
     * view model put there first is the one the tab gets.
     */
    private val owner = object : ViewModelStoreOwner {
        override val viewModelStore = ViewModelStore()
    }

    private val state = mutableStateOf(FreeSnapshotUiState(uid = "u1", selectedTab = FreeTab.NEWS))

    @Before fun seedTheNewsViewModel() = rule.runOnUiThread {
        ViewModelProvider(owner.viewModelStore, object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T = NewsViewModel(OneArticle()) as T
        })[NewsViewModel::class.java]
        Unit
    }

    @After fun clearTheStore() = rule.runOnUiThread { owner.viewModelStore.clear() }

    /** The article's close button: [com.jay.fxi.ui.screen.NewsDetailOverlay] is the only "닫기" on the 뉴스 page. */
    private fun articleOpen() =
        rule.onAllNodes(hasContentDescription("닫기"), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()

    private fun listShown() = rule.onAllNodesWithText(ARTICLE.title).fetchSemanticsNodes().isNotEmpty()

    @Test fun openArticleRestoresForSameUidAndClosesForNewUid() {
        val restoration = StateRestorationTester(rule)
        restoration.setContent {
            CompositionLocalProvider(LocalViewModelStoreOwner provides owner) {
                FreeSnapshotScreen(
                    state = state.value,
                    onSelectTab = {},
                    onSelectPeriod = {},
                    onToggleSeries = {},
                    onApplyRowPreference = { _, _, _, _ -> },
                    onOpenSettings = {},
                    onSubscribe = {}
                )
            }
        }
        rule.waitUntil(TIMEOUT_MS) { listShown() }
        assertFalse("premise: no article is open yet", articleOpen())
        rule.onNodeWithText(ARTICLE.title).performClick()
        rule.waitUntil(TIMEOUT_MS) { articleOpen() }

        restoration.emulateSavedInstanceStateRestore()
        rule.waitUntil(TIMEOUT_MS) { articleOpen() }

        rule.runOnIdle { state.value = FreeSnapshotUiState(uid = "u2") }
        rule.waitForIdle()
        rule.runOnIdle { state.value = FreeSnapshotUiState(uid = "u2", selectedTab = FreeTab.NEWS) }
        rule.waitUntil(TIMEOUT_MS) { listShown() }
        assertFalse("the next account's 뉴스 is the list, not the article the last one left open", articleOpen())
    }

    private companion object {
        const val TIMEOUT_MS = 10_000L
        val ARTICLE = NewsItem("n1", "환율 기사", "https://example.invalid/n1", "src", "external_link", Clock.System.now())
    }
}
