package com.jay.fxi.ui.viewmodel

import androidx.lifecycle.viewModelScope
import com.jay.fxi.domain.model.NewsItem
import com.jay.fxi.domain.repository.NewsRepository
import com.jay.fxi.util.NewsConfig
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.datetime.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * P-14 (iOS `NewsViewModel.pullToRefresh`): pulling to refresh makes at most one request at a time, inside the cooldown none.
 * The request is shared with every other path that fetches, and reset() cancels it.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class NewsPullRefreshTest {
    private class GatedNews : NewsRepository {
        var fetches = 0
        var saves = 0
        var gate = CompletableDeferred<Unit>()
        var answer: List<NewsItem> = emptyList()
        override suspend fun fetchNews(limit: Int, hours: Double): List<NewsItem> {
            fetches++
            gate.await()
            return answer
        }
        override suspend fun saveCache(items: List<NewsItem>) { saves++ }
        override suspend fun loadCache(): List<NewsItem>? = null
    }

    private val article =
        NewsItem("n1", "환율 기사", "https://example.invalid/n1", "src", "external_link", Instant.parse("2026-12-11T00:00:00Z"))

    private fun withNews(block: suspend TestScope.(NewsViewModel, GatedNews) -> Unit) = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val repo = GatedNews()
        val vm = NewsViewModel(repo)
        try {
            testScheduler.runCurrent()
            block(vm, repo)
        } finally {
            // End what the test left running while Main is still the test's, so a failed assertion is what gets reported.
            vm.viewModelScope.cancel()
            testScheduler.runCurrent()
            Dispatchers.resetMain()
        }
    }

    /**
     * Main.immediate as the app has it: in place while on the main thread, otherwise in turn in the main queue — which is
     * how a reset() off the main thread hands a cancelled pull back.
     */
    private class MainQueue : CoroutineDispatcher() {
        private val queue = ArrayDeque<Runnable>()
        private var onMain = false
        override fun isDispatchNeeded(context: CoroutineContext) = !onMain
        override fun dispatch(context: CoroutineContext, block: Runnable) { queue.addLast(block) }
        fun onMainThread(block: () -> Unit) {
            onMain = true
            try { block() } finally { onMain = false }
        }
        fun drain() = onMainThread { while (queue.isNotEmpty()) queue.removeFirst().run() }
    }

    private fun withMainQueue(block: (NewsViewModel, GatedNews, MainQueue) -> Unit) {
        val main = MainQueue()
        Dispatchers.setMain(main)
        try {
            val repo = GatedNews()
            val vm = NewsViewModel(repo)
            main.drain()
            block(vm, repo, main)
        } finally {
            Dispatchers.resetMain()
        }
    }

    @Test fun `rapid pulls make one request, and the cooldown holds the next`() = withNews { vm, repo ->
        vm.refresh(isPremium = false)
        testScheduler.runCurrent()
        assertTrue("the spinner shows while the request runs", vm.isRefreshing.value)
        repeat(3) {
            vm.refresh(isPremium = false)
            vm.refresh(isPremium = true)
            testScheduler.runCurrent()
        }
        assertEquals("pulls while one is in flight add no request", 1, repo.fetches)
        repo.gate.complete(Unit)
        testScheduler.runCurrent()
        assertFalse("the spinner ends with the request", vm.isRefreshing.value)
        vm.refresh(isPremium = false)
        vm.refresh(isPremium = true)
        testScheduler.runCurrent()
        assertEquals("inside both cooldowns, no request", 1, repo.fetches)
        assertFalse(vm.isRefreshing.value)
    }

    @Test fun `reset ends a pull's spinner, and the next pull need not wait out the cooldown`() = withNews { vm, repo ->
        vm.refresh(isPremium = false)
        testScheduler.runCurrent()
        assertTrue(vm.isRefreshing.value)
        vm.reset()
        testScheduler.runCurrent()
        assertFalse(vm.isRefreshing.value)
        assertNull("the cancelled pull leaves no error behind", vm.error.value)
        repo.gate = CompletableDeferred<Unit>().also { it.complete(Unit) }
        vm.refresh(isPremium = false)
        testScheduler.runCurrent()
        assertEquals(2, repo.fetches)
        assertFalse(vm.isRefreshing.value)
    }

    @Test fun `a pull during the entry request waits for it instead of sending a second`() = withNews { vm, repo ->
        vm.onTabAppear(isPremium = false)
        testScheduler.runCurrent()
        assertEquals("the entry request is in flight", 1, repo.fetches)
        vm.refresh(isPremium = false)
        vm.retry(isPremium = false)
        testScheduler.runCurrent()
        assertEquals("pull and retry share the entry request", 1, repo.fetches)
        assertTrue("the pull shows its spinner while it waits", vm.isRefreshing.value)
        repo.gate.complete(Unit)
        testScheduler.runCurrent()
        assertFalse("the spinner ends with the shared request", vm.isRefreshing.value)
        assertEquals(1, repo.fetches)
        vm.onTabDisappear()
    }

    @Test fun `a request in flight at reset does not refill the list`() = withNews { vm, repo ->
        repo.answer = listOf(article)
        vm.onTabAppear(isPremium = false)
        testScheduler.runCurrent()
        assertEquals(1, repo.fetches)
        vm.reset()
        repo.gate.complete(Unit)
        testScheduler.runCurrent()
        assertTrue("its answer does not refill the list reset emptied", vm.newsItems.value.isEmpty())
        assertEquals("nor the disk cache", 0, repo.saves)
        assertNull(vm.error.value)
        vm.onTabDisappear()
    }

    @Test fun `a pull after reset keeps its spinner until its own request ends`() = withNews { vm, repo ->
        vm.refresh(isPremium = false)
        testScheduler.runCurrent()
        vm.reset()
        val second = CompletableDeferred<Unit>()
        repo.gate = second
        vm.refresh(isPremium = false)
        testScheduler.runCurrent()
        assertEquals("the reset request is gone, the new pull sends its own", 2, repo.fetches)
        assertTrue("the cancelled pull did not end the new one's spinner", vm.isRefreshing.value)
        second.complete(Unit)
        testScheduler.runCurrent()
        assertFalse(vm.isRefreshing.value)
    }

    @Test fun `a premium entry whose request reset cancelled does not start polling`() = withNews { vm, repo ->
        vm.onTabAppear(isPremium = true)
        testScheduler.runCurrent()
        assertEquals("the entry request is in flight", 1, repo.fetches)
        vm.reset()
        repo.gate.complete(Unit)
        testScheduler.runCurrent()
        testScheduler.advanceTimeBy(NewsConfig.POLLING_INTERVAL_LONG_MS + 1)
        testScheduler.runCurrent()
        assertEquals("reset stopped polling, and the cancelled entry did not restart it", 1, repo.fetches)
        vm.onTabDisappear()
    }

    @Test fun `a cancelled pull resuming behind a pull already started does not end its spinner`() =
        withMainQueue { vm, repo, main ->
            main.onMainThread { vm.refresh(isPremium = false) }
            assertEquals(1, repo.fetches)
            vm.reset()   // off the main thread: the cancelled pull resumes only when the main queue reaches it
            val second = CompletableDeferred<Unit>()
            repo.gate = second
            main.onMainThread { vm.refresh(isPremium = false) }   // a UI callback ahead of that resume in the queue
            assertEquals(2, repo.fetches)
            assertTrue(vm.isRefreshing.value)
            main.drain()
            assertTrue("the cancelled pull did not end the new one's spinner", vm.isRefreshing.value)
            second.complete(Unit)
            main.drain()
            assertFalse(vm.isRefreshing.value)
        }

    // S10-31: the list's pull waits on pullRefresh, and its arrow hides when that returns.

    @Test fun `pullRefresh inside the cooldown returns at once without a request`() = withNews { vm, repo ->
        repo.gate.complete(Unit)
        vm.refresh(isPremium = false)
        testScheduler.runCurrent()
        assertEquals(1, repo.fetches)
        val waiter = launch { vm.pullRefresh(isPremium = false) }
        testScheduler.runCurrent()
        assertTrue("a pull the cooldown skips returns at once", waiter.isCompleted)
        assertEquals("and sends nothing", 1, repo.fetches)
        assertFalse(vm.isRefreshing.value)
    }

    @Test fun `pullRefresh waits for the request it started and returns when it ends`() = withNews { vm, repo ->
        val waiter = launch { vm.pullRefresh(isPremium = false) }
        testScheduler.runCurrent()
        assertEquals(1, repo.fetches)
        assertFalse("still waiting while the request runs", waiter.isCompleted)
        repo.gate.complete(Unit)
        testScheduler.runCurrent()
        assertTrue(waiter.isCompleted)
        assertFalse(vm.isRefreshing.value)
    }

    @Test fun `pullRefresh during a pull joins it and returns when that pull ends`() = withNews { vm, repo ->
        vm.refresh(isPremium = false)
        testScheduler.runCurrent()
        val waiter = launch { vm.pullRefresh(isPremium = true) }
        testScheduler.runCurrent()
        assertEquals("joining adds no request", 1, repo.fetches)
        assertFalse(waiter.isCompleted)
        repo.gate.complete(Unit)
        testScheduler.runCurrent()
        assertTrue(waiter.isCompleted)
    }

    @Test fun `pullRefresh waits only on its own pull, not on one started after a reset`() = withNews { vm, repo ->
        val waiter = launch { vm.pullRefresh(isPremium = false) }
        testScheduler.runCurrent()
        assertFalse(waiter.isCompleted)
        vm.reset()
        repo.gate = CompletableDeferred()
        vm.refresh(isPremium = false)
        testScheduler.runCurrent()
        assertEquals("the new pull sends its own request", 2, repo.fetches)
        assertTrue("the waiter's own pull was cancelled, so it returned without waiting on the new one", waiter.isCompleted)
        assertTrue(vm.isRefreshing.value)
        repo.gate.complete(Unit)
        testScheduler.runCurrent()
        assertFalse(vm.isRefreshing.value)
    }

    @Test fun `a pull whose request answers at once ends its spinner`() = withMainQueue { vm, repo, main ->
        repo.gate.complete(Unit)
        main.onMainThread { vm.refresh(isPremium = false) }
        main.drain()
        assertEquals(1, repo.fetches)
        assertFalse("the spinner did not outlive a request that never suspended", vm.isRefreshing.value)
    }
}
