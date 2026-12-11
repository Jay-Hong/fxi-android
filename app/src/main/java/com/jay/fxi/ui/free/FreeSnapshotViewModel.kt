package com.jay.fxi.ui.free

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.jay.fxi.data.auth.AuthIdentityFence
import com.jay.fxi.data.auth.AuthTokenProvider
import com.jay.fxi.data.free.FreeSnapshotEntry
import com.jay.fxi.data.free.FreeSnapshotKey
import com.jay.fxi.data.free.FreeSnapshotReadState
import com.jay.fxi.data.free.FreeSnapshotSchedulePolicy
import com.jay.fxi.data.free.FreeSnapshotScheduler
import com.jay.fxi.data.local.DirectPreferenceWriter
import com.jay.fxi.data.local.FreeTabStore
import com.jay.fxi.data.local.FreeVisibleSeriesStore
import com.jay.fxi.data.local.PreferenceWriter
import com.jay.fxi.data.local.RateRowPreferenceStore
import com.jay.fxi.data.local.freeGraphWriters
import com.jay.fxi.data.local.freeTabWriters
import com.jay.fxi.data.local.userIntentWriters
import com.jay.fxi.domain.model.FreeSeriesVisibility
import com.jay.fxi.domain.model.FreeTab
import com.jay.fxi.domain.model.GraphPeriod
import com.jay.fxi.domain.model.RateRowList
import com.jay.fxi.domain.model.RateRowPreference
import com.jay.fxi.domain.model.RateRowRoster
import dagger.hilt.android.lifecycle.HiltViewModel
import java.io.IOException
import javax.inject.Inject
import javax.inject.Provider
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.datetime.Clock
import kotlinx.datetime.Instant

@HiltViewModel
class FreeSnapshotViewModel internal constructor(
    private val readState: StateFlow<FreeSnapshotReadState>,
    val activityCoordinator: FreeSnapshotActivityCoordinator,
    private val tabStore: FreeTabStore,
    private val seriesStore: FreeVisibleSeriesStore,
    private val rowStore: RateRowPreferenceStore,
    private val tabWriter: PreferenceWriter,
    private val seriesWriter: PreferenceWriter,
    private val rowWriter: PreferenceWriter,
    private val currentIdentity: (String) -> AuthIdentityFence? = { AuthIdentityFence(it, 0L) },
    private val identityChanges: (() -> StateFlow<DeliveredFence?>)? = null,
    /** Read only for a held answer's freshness: the scheduler's own clock is the same `Clock.System`. */
    private val clock: () -> Instant = Clock.System::now
) : ViewModel() {
    @Inject internal constructor(
        scheduler: FreeSnapshotScheduler,
        tabStore: FreeTabStore,
        seriesStore: FreeVisibleSeriesStore,
        rowStore: RateRowPreferenceStore,
        tokens: Provider<AuthTokenProvider>,
        fences: Provider<FreeSettingsFenceFeed>
    ) : this(
        scheduler.readState,
        FreeSnapshotActivityCoordinator(scheduler::onActivated, scheduler::onDeactivated),
        tabStore,
        seriesStore,
        rowStore,
        freeTabWriters,
        freeGraphWriters,
        userIntentWriters,
        { uid -> tokens.get().currentIdentityFence()?.takeIf { it.uid == uid } },
        { fences.get().fences }
    )

    internal constructor(
        scheduler: FreeSnapshotScheduler,
        tabStore: FreeTabStore,
        seriesStore: FreeVisibleSeriesStore,
        rowStore: RateRowPreferenceStore
    ) : this(
        scheduler.readState,
        FreeSnapshotActivityCoordinator(scheduler::onActivated, scheduler::onDeactivated),
        tabStore,
        seriesStore,
        rowStore,
        DirectPreferenceWriter,
        DirectPreferenceWriter,
        DirectPreferenceWriter
    )

    private var requestedUid: String? = null
    private var observingIdentity = false
    private var bindRevision = 0L
    private var identity: AuthIdentityFence? = null
    private val uid: String? get() = identity?.uid
    private var tab: FreeTab? = null
    /**
     * P-24: each tab's last chosen period, for the owner in [identity] only (iOS keeps one `activePeriod` in each tab's view model
     * of its `FreeSnapshotViewModelStore`). Absent means the default; a choice on one tab leaves the others where they were.
     */
    private val periods = HashMap<FreeTab, GraphPeriod>()

    /** Only tabs chosen for. Absent means the tab's default; present-and-empty means all-off. */
    private var storedSeries: Map<FreeTab, Set<String>> = emptyMap()

    /** Only lists chosen for, and each axis of those independently. Absent means the defaults. */
    private var storedRows: Map<RateRowList, RateRowPreference> = emptyMap()

    /**
     * The answer each tab's table was last shown from (P-68), for the owner in [identity] only, which a period that has not
     * landed keeps on screen. Per tab and kept across tab switches, as iOS keeps a `lastLoaded` in each tab's view model.
     * Kept with its slot ([FreeSnapshotEntry.slotId]) and only while that slot is: a cleared cache does not come back.
     */
    private val shownSnapshots = HashMap<FreeTab, FreeSnapshotEntry>()

    /**
     * Republishes when a held answer crosses a freshness mark, as iOS `rescheduleExpiry` wakes for its sticky load. The
     * scheduler wakes for the answers it caches, and a held one may already have been replaced in its slot.
     */
    private var heldDeadline: Job? = null
    private val _uiState = MutableStateFlow(FreeSnapshotUiState())
    val uiState: StateFlow<FreeSnapshotUiState> = _uiState.asStateFlow()

    init {
        viewModelScope.launch { readState.collect { publish() } }
    }

    /**
     * Adopt [uid] and reopen where it left off.
     *
     * Nothing is published with a selection until the stored one has been read, so the surface
     * never activates 달러 on its way to a user whose tab is 테더. Until then it shows the same
     * neutral state it shows before any snapshot lands, which is what it would be showing anyway.
     */
    suspend fun bind(uid: String) {
        require(uid.isNotBlank())
        requestedUid = uid
        restoreIdentity(uid)
        if (!observingIdentity && identityChanges != null) {
            observingIdentity = true
            viewModelScope.launch {
                identityChanges.invoke().collectLatest { change ->
                    if (change != null) requestedUid?.let { restoreIdentity(it) }
                }
            }
        }
    }

    private suspend fun restoreIdentity(uid: String) {
        val owner = currentIdentity(uid)
        if (owner != null && identity == owner) return
        val revision = ++bindRevision
        // Drop the previous owner first: a suspension follows, and their values must not render
        // for even one frame under someone else's identity.
        identity = null
        this.tab = null
        periods.clear()
        shownSnapshots.clear()
        heldDeadline?.cancel()
        heldDeadline = null
        _uiState.value = FreeSnapshotUiState()
        if (owner == null) return
        val restored = try {
            tabStore.lastTab(uid)
        } catch (_: IOException) {
            // A preference file that cannot be read is a reason to open on 달러, not a reason for
            // the only surface a free user has to fail to open at all.
            FreeTab.INITIAL
        }
        // Read whole, once, so a tab switch afterwards needs no suspension of its own.
        val series = try {
            seriesStore.visibleSeries(uid)
        } catch (_: IOException) {
            emptyMap()
        }
        // Same reason as the series: read whole, once, so no later interaction has to suspend.
        val rows = try {
            rowStore.preferences(uid)
        } catch (_: IOException) {
            emptyMap()
        }
        if (revision != bindRevision || requestedUid != uid || currentIdentity(uid) != owner) return
        identity = owner
        this.tab = restored
        periods.clear()
        this.storedSeries = series
        this.storedRows = rows
        publish()
    }

    /** Called by the surface for each settled selection. Persisting it is this class's business. */
    fun selectTab(tab: FreeTab) {
        val owner = identity ?: return
        if (!tabWriter.accepts(owner)) return
        if (this.tab == tab) return
        this.tab = tab
        publish()
        viewModelScope.launch {
            try {
                tabWriter.write(owner) {
                    if (currentIdentity(owner.uid) == owner) tabStore.remember(owner.uid, tab)
                }
            } catch (_: IOException) {
                // Losing the restore point is not worth taking the surface down for.
            }
        }
    }

    /**
     * Show or hide one series on the selected tab.
     *
     * After the owner and data-tab checks, [FreeSeriesVisibility.toggle] always adds or removes the
     * requested id. The result therefore differs from the current set and is persisted as an
     * explicit choice.
     */
    fun toggleSeries(seriesId: String) {
        val owner = identity ?: return
        if (!seriesWriter.accepts(owner)) return
        val selected = tab?.takeIf { it.isData } ?: return
        val current = FreeSeriesVisibility.resolve(selected, storedSeries[selected])
        val next = FreeSeriesVisibility.toggle(selected, current, seriesId)
        storedSeries = storedSeries + (selected to next)
        publish()
        viewModelScope.launch {
            try {
                seriesWriter.write(owner) {
                    if (currentIdentity(owner.uid) == owner) seriesStore.remember(owner.uid, selected, next)
                }
            } catch (_: IOException) {
                // Losing the choice is not worth taking the surface down for.
            }
        }
    }

    /**
     * Adopt what the sheet came back with, for one list.
     *
     * **Only the codes that arrived are the sheet's to speak for.** A payload that carried three
     * banks says nothing about the seventh, so the seventh's stored place and visibility are kept
     * rather than dropped — otherwise opening the sheet on a thin day and pressing 완료 would
     * quietly forget every choice the user made about a source that happened to be absent.
     *
     * An axis the user has not touched stays absent. Recording the arrival order as though it were
     * chosen would freeze the list and send every source the server adds later to the end.
     */
    fun applyRowPreference(
        list: RateRowList,
        seeded: List<String>,
        order: List<String>,
        hidden: Set<String>
    ) {
        val owner = identity ?: return
        if (!rowWriter.accepts(owner)) return
        val arrived = order.toSet()
        val stored = storedRows[list]
        val defaults = RateRowRoster.hiddenByDefault(list)

        // A code that did not arrive keeps its seat; the sheet's answer is poured into the rest.
        //
        // Seats are held by position, so a source that is off the air today comes back where its
        // neighbours remember it. Everything the sheet showed — codes the stored order has never
        // seen included — is poured into the seats left over, in the order the user arranged, and
        // whatever does not fit follows at the end. An earlier version poured only the codes that
        // already had a seat and appended the rest, which sent a new source the user had just
        // dragged to the front straight back to the end. Found by review.
        //
        // Either way the codes that were on screen keep the order the user gave them.
        val mergedOrder = stored?.order?.let { previous ->
            val pouring = ArrayDeque(order)
            previous.map { if (it in arrived) pouring.removeFirstOrNull() else it }
                .filterNotNull() + pouring
        } ?: order

        val mergedHidden = (stored?.hidden ?: defaults).filterNot { it in arrived }.toSet() + hidden

        val next = RateRowPreference(
            // An order the user did not give is not recorded. Writing the arrival order down
            // because they happened to hide something would freeze the list, and every source the
            // server adds afterwards would land at the end for good.
            order = if (order == seeded) stored?.order else mergedOrder,
            hidden = mergedHidden
        )
        storedRows = storedRows + (list to next)
        publish()
        viewModelScope.launch {
            try {
                rowWriter.write(owner) {
                    if (currentIdentity(owner.uid) == owner) rowStore.remember(owner.uid, list, next)
                }
            } catch (_: IOException) {
                // Losing the choice is not worth taking the surface down for.
            }
        }
    }

    fun selectPeriod(period: GraphPeriod) {
        val selected = tab ?: return
        if (uid == null || periodOf(selected) == period) return
        periods[selected] = period
        publish()
    }

    private fun periodOf(tab: FreeTab): GraphPeriod = periods[tab] ?: FreeSnapshotUiState.DEFAULT_PERIOD

    /** Synchronous, so a previous UID or selection never survives until the next emission. */
    private fun publish() {
        heldDeadline?.cancel()
        heldDeadline = null
        val owner = uid ?: return
        val selected = tab ?: return
        val read = readState.value
        val now = clock()
        // An answer is held only while the slot it came from is: once the cache is emptied it is gone, even if this reads
        // nothing but the refill (a StateFlow may skip the empty cache), and its deadline goes with it.
        shownSnapshots.values.removeAll { shown ->
            read.uid != owner ||
                read.entries[FreeSnapshotKey(shown.snapshot.tab, shown.snapshot.period)]?.slotId != shown.slotId
        }
        val held = shownSnapshots[selected]?.let { shown ->
            shown.copy(freshness = FreeSnapshotSchedulePolicy.freshnessOf(shown.snapshot.asOf, now))
        }
        val state = FreeSnapshotUiState.from(
            owner, selected, periodOf(selected), read,
            FreeSeriesVisibility.resolve(selected, storedSeries[selected]),
            storedRows, held
        )
        val key = state.dataKey
        // Only the selected period's own live answer builds a chart, so a chart is exactly "this period's table is shown".
        if (state.graph != null && key != null) {
            read.entries[key]?.let { shownSnapshots[selected] = it }
        } else if (held != null && key != null && read.uid == owner && key !in read.entries) {
            FreeSnapshotSchedulePolicy.nextFreshnessDeadline(held.snapshot.asOf, now)?.let { deadline ->
                heldDeadline = viewModelScope.launch {
                    delay(deadline - now)
                    heldDeadline = null
                    publish()
                }
            }
        }
        _uiState.value = state
    }

    override fun onCleared() {
        activityCoordinator.dispose()
    }
}
