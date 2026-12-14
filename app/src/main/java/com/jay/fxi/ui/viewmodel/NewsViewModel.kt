package com.jay.fxi.ui.viewmodel

import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.jay.fxi.domain.model.NewsItem
import com.jay.fxi.domain.repository.NewsRepository
import com.jay.fxi.util.NewsConfig
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.datetime.Instant
import javax.inject.Inject

/**
 * 뉴스 데이터 관리 (iOS NewsViewModel 패리티)
 *
 * - 구독자: 캐시 즉시 표시 + SWR + adaptive polling (2분/5분)
 * - 비구독자: 캐시 즉시 표시 + 탭 진입 시 1회 fetch (5분 쿨다운)
 */
@HiltViewModel
class NewsViewModel @Inject constructor(
    private val newsRepository: NewsRepository
) : ViewModel() {

    private val _newsItems = MutableStateFlow<List<NewsItem>>(emptyList())
    val newsItems: StateFlow<List<NewsItem>> = _newsItems.asStateFlow()

    private val _isLoading = MutableStateFlow(false)
    val isLoading: StateFlow<Boolean> = _isLoading.asStateFlow()

    private val _error = MutableStateFlow<String?>(null)
    val error: StateFlow<String?> = _error.asStateFlow()

    private val _refreshTrigger = MutableStateFlow(0)
    val refreshTrigger: StateFlow<Int> = _refreshTrigger.asStateFlow()

    /** A pull-to-refresh fetch is in flight: what the pull indicator shows. */
    private val _isRefreshing = MutableStateFlow(false)
    val isRefreshing: StateFlow<Boolean> = _isRefreshing.asStateFlow()

    private var isNewsTabActive = false
    private var lastFetchAt: Long? = null
    private var lastNewestArticleDate: Instant? = null
    private var adaptiveIntervalMs: Long = NewsConfig.POLLING_INTERVAL_LONG_MS

    private var pollingJob: Job? = null
    private var pullJob: Job? = null

    /**
     * The one request in flight, whoever asked for it. Entry, pull, retry, the foreground return and polling all wait on it
     * rather than start their own: the cooldown only counts from a finished request, so without this a pull during the
     * entry request sent a second one, and whichever answered last wrote the list and the disk cache, and set the polling
     * interval from a second look at the same newest article.
     */
    private var fetchJob: Job? = null
    private var timeRefreshJob: Job? = null

    companion object {
        private const val TAG = "NewsViewModel"
    }

    init {
        loadCache()
    }

    // ── Tab Lifecycle ──

    fun onTabAppear(isPremium: Boolean) {
        isNewsTabActive = true

        if (_newsItems.value.isEmpty()) {
            loadCache()
        }
        if (_newsItems.value.isEmpty()) {
            _isLoading.value = true
        }

        startTimeRefreshTimer()

        viewModelScope.launch {
            fetchIfCooldownPassed(isPremium)
            if (isPremium) startPolling()
        }
    }

    fun onTabDisappear() {
        isNewsTabActive = false
        stopPolling()
        stopTimeRefreshTimer()
    }

    /**
     * 수동 재시도 (error 상태에서 "다시 시도" 버튼)
     */
    fun retry(isPremium: Boolean) {
        val cooldown = if (isPremium) NewsConfig.SUBSCRIBER_COOLDOWN_MS else NewsConfig.NON_SUBSCRIBER_COOLDOWN_MS
        if (!hasCooldownPassed(cooldown)) return
        viewModelScope.launch { fetchShared() }
    }

    /**
     * 당겨서 새로고침 (P-14, iOS `pullToRefresh`). 무료·유료별 요청 간격이 지나지 않았으면 아무 요청도 하지 않고, 진행 중인
     * 요청이 있으면(앞선 당김이든 진입·재시도·복귀·폴링이든) 그 요청을 기다린다 — 연달아 당겨도 요청은 하나다.
     */
    fun refresh(isPremium: Boolean) {
        pull(isPremium)
    }

    /**
     * S10-31: [refresh], then waits for the pull it started or joined. A pull the cooldown skips returns at once. The list's
     * indicator hides when this returns — the M3 box hides it only when `isRefreshing` changes, which a skipped pull never does.
     */
    suspend fun pullRefresh(isPremium: Boolean) {
        pull(isPremium)?.join()
    }

    /** The pull [refresh] started or joined, or null when the cooldown skipped it — the job itself, so a [reset] that clears
     *  [pullJob] meanwhile cannot change what [pullRefresh] waits on. */
    private fun pull(isPremium: Boolean): Job? {
        pullJob?.takeIf { it.isActive }?.let { return it }
        val cooldown = if (isPremium) NewsConfig.SUBSCRIBER_COOLDOWN_MS else NewsConfig.NON_SUBSCRIBER_COOLDOWN_MS
        if (!hasCooldownPassed(cooldown)) return null
        // Lazy, so pullJob names this pull before its body can run: a request that answers without suspending ends it at once.
        val job = viewModelScope.launch(start = CoroutineStart.LAZY) {
            _isRefreshing.value = true
            try {
                fetchShared()
            } finally {
                // Only the current pull ends the spinner. One that reset() cancelled resumes through the main queue, and a
                // pull started on the main thread meanwhile runs at once, ahead of it.
                if (pullJob === coroutineContext[Job]) _isRefreshing.value = false
            }
        }
        pullJob = job
        job.start()
        return job
    }

    /**
     * 포그라운드 복귀 시 호출 (구독자 전용)
     */
    fun onForegroundResume(isPremium: Boolean) {
        if (!isNewsTabActive || !isPremium) return
        viewModelScope.launch { fetchIfCooldownPassed(isPremium = true) }
    }

    /**
     * 상태 초기화 (로그아웃/구독만료 시)
     */
    fun reset() {
        _newsItems.value = emptyList()
        _error.value = null
        _isLoading.value = false
        lastFetchAt = null
        lastNewestArticleDate = null
        pullJob?.cancel()
        pullJob = null
        _isRefreshing.value = false
        // reset() empties the list: the request in flight must not refill it, or the disk cache, when it answers.
        fetchJob?.cancel()
        fetchJob = null
        stopPolling()
        stopTimeRefreshTimer()
    }

    // ── Polling (구독자 전용) ──

    private fun startPolling() {
        stopPolling()
        pollingJob = viewModelScope.launch {
            while (isNewsTabActive) {
                delay(adaptiveIntervalMs)
                if (!isNewsTabActive) break
                fetchShared()
            }
        }
    }

    private fun stopPolling() {
        pollingJob?.cancel()
        pollingJob = null
    }

    // ── Time Refresh Timer ──

    private fun startTimeRefreshTimer() {
        stopTimeRefreshTimer()
        timeRefreshJob = viewModelScope.launch {
            while (isNewsTabActive) {
                delay(NewsConfig.TIME_REFRESH_INTERVAL_MS)
                if (!isNewsTabActive) break
                _refreshTrigger.value += 1
            }
        }
    }

    private fun stopTimeRefreshTimer() {
        timeRefreshJob?.cancel()
        timeRefreshJob = null
    }

    // ── Fetch Logic ──

    private suspend fun fetchIfCooldownPassed(isPremium: Boolean) {
        val cooldown = if (isPremium) NewsConfig.SUBSCRIBER_COOLDOWN_MS else NewsConfig.NON_SUBSCRIBER_COOLDOWN_MS
        if (!hasCooldownPassed(cooldown)) {
            _isLoading.value = false
            return
        }
        fetchShared()
    }

    /**
     * Waits for the request in flight, starting one if there is none. A waiter that is cancelled leaves it running for the
     * others: it is the view model's, not the waiter's. If the request itself is cancelled, so is the waiter: join()
     * returns normally then, and the entry would go on to start polling after reset() stopped it.
     */
    private suspend fun fetchShared() {
        val job = fetchJob?.takeIf { it.isActive } ?: viewModelScope.launch { fetchAndUpdate() }.also { fetchJob = it }
        job.join()
        if (job.isCancelled) throw CancellationException("Shared news request cancelled")
    }

    private suspend fun fetchAndUpdate() {
        try {
            val items = newsRepository.fetchNews()
            lastFetchAt = System.currentTimeMillis()
            _error.value = null

            // adaptive interval: 최신 기사 published_at 비교
            val newestDate = items.firstOrNull()?.publishedAt
            adaptiveIntervalMs = if (newestDate != null && newestDate != lastNewestArticleDate) {
                NewsConfig.POLLING_INTERVAL_SHORT_MS
            } else {
                NewsConfig.POLLING_INTERVAL_LONG_MS
            }
            lastNewestArticleDate = newestDate

            _newsItems.value = items
            _isLoading.value = false
            newsRepository.saveCache(items)
        } catch (e: CancellationException) {
            // A cancelled fetch (reset, or the view model going away) is not a failure: it must not leave an error behind.
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "News fetch failed", e)
            _isLoading.value = false
            if (_newsItems.value.isEmpty()) {
                _error.value = e.message ?: "뉴스를 불러올 수 없습니다"
            }
        }
    }

    // ── Cache ──

    private fun loadCache() {
        viewModelScope.launch {
            newsRepository.loadCache()?.let { cached ->
                if (_newsItems.value.isEmpty()) {
                    _newsItems.value = cached
                }
            }
        }
    }

    // ── Helpers ──

    private fun hasCooldownPassed(cooldownMs: Long): Boolean {
        val last = lastFetchAt ?: return true
        return System.currentTimeMillis() - last >= cooldownMs
    }
}
