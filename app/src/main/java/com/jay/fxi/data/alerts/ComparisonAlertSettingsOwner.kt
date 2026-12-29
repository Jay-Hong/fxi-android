package com.jay.fxi.data.alerts

import com.jay.fxi.admission.DeletionGate
import com.jay.fxi.admission.ReleaseAdmission
import com.jay.fxi.data.auth.AuthIdentityChangedException
import com.jay.fxi.data.auth.AuthIdentityFence
import com.jay.fxi.data.auth.AuthTokenProvider
import com.jay.fxi.data.auth.AuthUnavailableException
import com.jay.fxi.data.entitlements.DeletionAdmissionStore
import com.jay.fxi.data.entitlements.KrxUseLifetime
import com.jay.fxi.data.entitlements.OwnedPremiumAccess
import com.jay.fxi.data.entitlements.PremiumAccessCoordinator
import com.jay.fxi.data.entitlements.confirmsPremiumFor
import com.jay.fxi.data.graph.GraphProtectedAdmission
import com.jay.fxi.data.remote.TopicUseWithheldException
import com.jay.fxi.data.remote.dto.ComparisonAlertRequest
import com.jay.fxi.data.remote.dto.ComparisonAlertUpdateRequest
import com.jay.fxi.data.remote.dto.RepeatIntervalChange
import com.jay.fxi.domain.model.RepeatInterval
import com.jay.fxi.data.repository.AlertRepository
import com.jay.fxi.data.repository.AlertRepositoryException
import com.jay.fxi.data.repository.AlertRepositoryFailureKind
import com.jay.fxi.data.repository.AuthBoundResult
import com.jay.fxi.domain.model.ComparisonAlertSetting
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.random.Random
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.select

/** K4 (S10-39): [krx] is the KRX use the adopted rows were read with; only then may they hold a 달러선물 row. */
internal data class ComparisonAlertSettingsState(
    val phase: AlertLoadPhase = AlertLoadPhase.Idle,
    val identity: AuthIdentityFence? = null,
    val adopted: ComparisonAlertRowPolicy.Adopted? = null,
    val krx: KrxUseLifetime? = null
)

internal data class ComparisonAlertPair(
    val tab: String,
    val diffType: String,
    val left: Pair<String, String>,
    val right: Pair<String, String>
) {
    fun supported(extension: ComparisonPairExtension? = null) = ComparisonAlertRowPolicy.admits(tab, diffType, left, right, extension)
    fun matches(other: ComparisonAlertPair) = tab == other.tab && diffType == other.diffType &&
        ((left == other.left && right == other.right) ||
            (diffType == "absolute" && left == other.right && right == other.left))
}

private fun ComparisonAlertSetting.pair() =
    ComparisonAlertPair(tab, diffType, leftSource to leftAsset, rightSource to rightAsset)

internal data class ComparisonAlertDraft(
    val pair: ComparisonAlertPair,
    val operator: String,
    val threshold: Double,
    val repeat: RepeatInterval?
) {
    fun supported(extension: ComparisonPairExtension? = null) = pair.supported(extension) && operator in setOf("gte", "lte") &&
        threshold.isFinite() &&
        (pair.diffType == "signed" || threshold >= 0)

    fun createRequest() = ComparisonAlertRequest(pair.tab, pair.left.first, pair.left.second,
        pair.right.first, pair.right.second, pair.diffType, operator, threshold, true, repeat?.seconds)

    fun updateRequest() = ComparisonAlertUpdateRequest(isEnabled = true, operator = operator, threshold = threshold,
        repeatIntervalSec = (repeat?.let { RepeatIntervalChange.Every(it) } ?: RepeatIntervalChange.Once).toJson())
}

internal enum class ComparisonAlertNotSentReason { NOT_READY, UNSUPPORTED, CAP, BUSY, UNADMITTED, BACKGROUND }

internal sealed interface ComparisonAlertOutcome {
    data object Pending : ComparisonAlertOutcome
    data class Saved(val row: ComparisonAlertSetting) : ComparisonAlertOutcome
    data class Deleted(val id: Int) : ComparisonAlertOutcome
    data class OldNotDeleted(val oldId: Int, val newRow: ComparisonAlertSetting, val failure: Throwable) : ComparisonAlertOutcome
    data class Failed(val failure: Throwable) : ComparisonAlertOutcome
    data class NotSent(val reason: ComparisonAlertNotSentReason) : ComparisonAlertOutcome
    data object Withdrawn : ComparisonAlertOutcome
}

internal class ComparisonAlertHandle {
    internal var completions = 0
        private set
    private val result = MutableStateFlow<ComparisonAlertOutcome>(ComparisonAlertOutcome.Pending)
    val outcome = result.asStateFlow()
    internal fun finish(value: ComparisonAlertOutcome) {
        if (result.value != ComparisonAlertOutcome.Pending) return
        completions++
        result.compareAndSet(ComparisonAlertOutcome.Pending, value)
    }
}

@Singleton
internal class ComparisonAlertSettingsOwner internal constructor(
    private val getSettings: suspend (AlertSettingsUse, () -> Boolean) -> AuthBoundResult<List<ComparisonAlertSetting>>,
    private val access: AlertSettingsAccess,
    private val eligibleIdentity: () -> AuthIdentityFence?,
    private val premium: StateFlow<OwnedPremiumAccess>,
    accessRevisions: StateFlow<Long>,
    private val scope: CoroutineScope,
    private val sleep: suspend (Long) -> Unit,
    private val jitter: () -> Double,
    private val post: suspend (AlertSettingsUse, ComparisonAlertRequest, () -> Boolean) -> AuthBoundResult<ComparisonAlertSetting>,
    private val put: suspend (AlertSettingsUse, Int, ComparisonAlertUpdateRequest, () -> Boolean) -> AuthBoundResult<ComparisonAlertSetting>,
    private val remove: suspend (AlertSettingsUse, Int, () -> Boolean) -> AuthBoundResult<Unit>
) : AlertLifecycleAdapter {
    @Inject constructor(
        repository: AlertRepository,
        access: AlertSettingsAccess,
        tokens: AuthTokenProvider,
        deletions: DeletionAdmissionStore,
        coordinator: PremiumAccessCoordinator
    ) : this(
        comparisonSettingsGet(repository), access,
        GraphProtectedAdmission(tokens::currentIdentityFence, deletions).let { protectedAdmission ->
            {
                tokens.currentIdentityFence()?.takeIf {
                    ReleaseAdmission.isOpen && protectedAdmission() && tokens.currentIdentityFence() == it
                }
            }
        },
        coordinator.state, coordinator.accessRevisions,
        CoroutineScope(SupervisorJob() + Dispatchers.Main), { delay(it) }, { Random.nextDouble(-0.2, 0.2) },
        comparisonCreate(repository), comparisonUpdate(repository), comparisonDelete(repository)
    )

    private val mutableState = MutableStateFlow(ComparisonAlertSettingsState())
    val state = mutableState.asStateFlow()
    internal var publications = 0L
        private set
    private fun publishState(next: ComparisonAlertSettingsState) {
        publications++
        mutableState.value = next
    }

    private val policy = AlertRetryPolicy()
    private var foreground = false
    private var session = permittedIdentity()
    internal var generation = 0L
        private set
    private var active: Chain? = null

    private sealed class Change(val id: Int? = null) {
        class Add(val draft: ComparisonAlertDraft) : Change()
        class Edit(id: Int, val origin: ComparisonAlertPair, val draft: ComparisonAlertDraft) : Change(id)
        class Toggle(id: Int, val enabled: Boolean) : Change(id)
        class Delete(id: Int) : Change(id)
    }

    private class Write(val change: Change, val use: AlertSettingsUse, val origin: ComparisonAlertPair?) {
        val handle = ComparisonAlertHandle()
        @Volatile var retired = false
        var newId: Int? = null
    }

    private var confirmed: ComparisonAlertRowPolicy.Adopted? = null
    /** K4: the KRX use [confirmed] was read with; null for a list read without KRX, which never holds a 달러선물 row. */
    private var confirmedKrx: KrxUseLifetime? = null
    /** K4: the KRX use the last GET started under; forgotten on a withdrawal and when the chain is abandoned. */
    private var lastFetchKrx: KrxUseLifetime? = null
    private val writes = ArrayDeque<Write>()
    private var worker: Job? = null
    private var readOwed = false
    private class DeliveryRead(val use: AlertSettingsUse, val tap: AlertTapRead? = null) {
        val chainUse = if (use.krx == null) use else AlertSettingsUse(use.identity, use.fence, use.lifetime)
        var previousGeneral: DeliveryRead? = null

        fun current() = tap?.current() != false
    }
    private var pendingDelivery: DeliveryRead? = null
    internal var writeRevision = 0L
        private set

    fun add(identity: AuthIdentityFence, draft: ComparisonAlertDraft) = submit(identity, Change.Add(draft))
    fun edit(identity: AuthIdentityFence, oldId: Int, originPair: ComparisonAlertPair, draft: ComparisonAlertDraft) =
        submit(identity, Change.Edit(oldId, originPair, draft))
    fun setEnabled(identity: AuthIdentityFence, id: Int, enabled: Boolean) = submit(identity, Change.Toggle(id, enabled))
    fun delete(identity: AuthIdentityFence, id: Int) = submit(identity, Change.Delete(id))

    private fun submit(identity: AuthIdentityFence, change: Change): ComparisonAlertHandle {
        fun reject(reason: ComparisonAlertNotSentReason) =
            ComparisonAlertHandle().also { it.finish(ComparisonAlertOutcome.NotSent(reason)) }
        updateSession()
        if (identity != session) return reject(ComparisonAlertNotSentReason.UNADMITTED)
        if (!foreground) return reject(ComparisonAlertNotSentReason.BACKGROUND)
        if (generalEnded()) withdrawUse()
        val rows = confirmed?.rows ?: return reject(ComparisonAlertNotSentReason.NOT_READY)
        val id = change.id
        if (id != null && writes.any { it.change.id == id || it.newId == id }) return reject(ComparisonAlertNotSentReason.BUSY)
        val origin = rows.firstOrNull { it.id == id }?.pair()
        if (id != null && origin == null) return reject(ComparisonAlertNotSentReason.NOT_READY)
        val structural = ComparisonAlertKrxPolicy.forKrx(krxOn)
        val acquired = access.acquire()
        when (change) {
            is Change.Add -> {
                if (!change.draft.supported(structural)) return reject(ComparisonAlertNotSentReason.UNSUPPORTED)
                // The cap counts every tab's rows: until the list is read in the scope a GET would use now, no tab adds.
                if (!scopeCurrent(acquired)) return reject(ComparisonAlertNotSentReason.NOT_READY)
                if (rows.size + writes.count { it.change is Change.Add } >= 30) return reject(ComparisonAlertNotSentReason.CAP)
            }
            is Change.Edit -> {
                if (!change.origin.supported(structural) || !change.draft.supported(structural) ||
                    change.origin.tab != change.draft.pair.tab || change.origin.diffType != change.draft.pair.diffType)
                    return reject(ComparisonAlertNotSentReason.UNSUPPORTED)
                if (origin?.matches(change.origin) != true) return reject(ComparisonAlertNotSentReason.NOT_READY)
            }
            else -> Unit
        }
        val general = acquired?.takeIf { it.identity == identity && access.admits(it) }
            ?: return reject(ComparisonAlertNotSentReason.UNADMITTED)
        val touchesKrx = when (change) {
            is Change.Add -> ComparisonAlertKrxPolicy.involves(change.draft.pair)
            is Change.Edit -> ComparisonAlertKrxPolicy.involves(change.origin) || ComparisonAlertKrxPolicy.involves(change.draft.pair)
            else -> origin?.let(ComparisonAlertKrxPolicy::involves) == true
        }
        // A write touching the 달러선물 leg runs only under a KRX use, and only under the very use the list was read with (by
        // value: a regrant is another generation, whose list is read before any write on its rows).
        val use = if (!touchesKrx) general
            else access.withAvailableKrx(general).takeIf { it.krx != null && it.krx == confirmedKrx }
                ?: return reject(ComparisonAlertNotSentReason.UNADMITTED)
        val write = Write(change, use, origin)
        writeRevision++
        if (active != null) {
            if (active?.ordinary == true) readOwed = true
            retireChain()
        }
        writes.addLast(write)
        if (change is Change.Toggle || change is Change.Delete) publish(identity)
        if (worker == null) startWorker()
        return write.handle
    }

    private fun startWorker() {
        worker = scope.launch(start = CoroutineStart.LAZY) { drainWrites() }
        worker?.start()
    }

    /** K4: whether this owner may ask about the 달러선물 leg at all. OFF reads no KRX access. */
    private val krxOn: Boolean get() = access.krxEnabled

    /** The KRX use a GET under [use] would read with now; null without one, and always while the switch is off. */
    private fun krxNow(use: AlertSettingsUse?): KrxUseLifetime? = if (krxOn) use?.let(access::withAvailableKrx)?.krx else null

    /**
     * Whether the adopted rows were read in the scope a GET under [use] (captured once by the caller) would use now: both
     * without KRX, or both under the same KRX use, compared by value, so a regrant is another generation not read yet.
     */
    private fun scopeCurrent(use: AlertSettingsUse? = if (krxOn) access.acquire() else null): Boolean = confirmedKrx == krxNow(use)

    /**
     * K4, on an access publication in the foreground: whether the list is owed a GET in the KRX scope a GET would use now.
     * Not when the last GET already started under that grant (it serves the grant, so no second full GET is asked for).
     */
    private fun krxScopeOwed(): Boolean {
        val wanted = krxNow(if (krxOn) access.acquire() else null)
        if (wanted == null) lastFetchKrx = null
        return confirmedKrx != wanted && (wanted == null || wanted != lastFetchKrx)
    }

    /**
     * K4: a KRX withdrawal with the general use still standing ends only what the KRX use carried: the adopted 달러선물 rows and
     * the KRX scope in one publication, and the writes under it. A running one is cancelled and the list is read again once
     * the queue drains (its request may have reached the server); the general writes behind it go on.
     */
    private fun endKrx() {
        val ended = writes.filter { it.use.krx != null && !access.admits(it.use) && access.admitsGeneral(it.use) }
        val rowsEnded = confirmedKrx?.let { !access.admitsKrx(it) } == true
        if (ended.isEmpty() && !rowsEnded) return
        if (rowsEnded) {
            confirmedKrx = null
            confirmed = confirmed?.let { adopted ->
                ComparisonAlertRowPolicy.Adopted(adopted.rows.filterNot { ComparisonAlertKrxPolicy.involves(it.pair()) })
            }
        }
        val running = writes.firstOrNull()?.takeIf { it in ended && worker != null }
        ended.forEach {
            it.retired = true
            writes.remove(it)
        }
        if (running != null) {
            readOwed = true
            val previousWorker = worker
            worker = null
            previousWorker?.cancel()
        }
        session?.takeIf { it == state.value.identity }?.let(::publish)
        ended.forEach { it.handle.finish(ComparisonAlertOutcome.Withdrawn) }
        if (running == null || worker != null) return
        if (writes.isNotEmpty()) startWorker() else if (readOwed) {
            readOwed = false
            authoritative()
        }
    }

    /** Whether a write's general use has ended, after [endKrx] took what only a KRX withdrawal ends. */
    private fun generalEnded(): Boolean {
        endKrx()
        return writes.any { !access.admits(it.use) }
    }

    private fun publish(identity: AuthIdentityFence) {
        val rows = confirmed ?: return
        val adopted = if (writes.none { it.change is Change.Toggle || it.change is Change.Delete }) rows
        else ComparisonAlertRowPolicy.Adopted(rows.rows.mapNotNull { row ->
            when (val pending = writes.firstOrNull { it.change.id == row.id }?.change) {
                is Change.Delete -> null
                is Change.Toggle -> row.copy(isEnabled = pending.enabled)
                else -> row
            }
        })
        publishState(ComparisonAlertSettingsState(AlertLoadPhase.Ready, identity, adopted, confirmedKrx))
    }

    private fun commitRows(identity: AuthIdentityFence, adopted: ComparisonAlertRowPolicy.Adopted) {
        confirmed = adopted
        publish(identity)
    }

    private fun applicable(write: Write): Boolean {
        if (write.retired || writes.firstOrNull() !== write) return false
        updateSession()
        if (write.retired) return false
        if (!access.admits(write.use)) {
            endKrx()
            if (!write.retired) withdrawUse()
        }
        return !write.retired
    }

    private suspend fun drainWrites() {
        while (writes.isNotEmpty()) {
            val write = writes.first()
            if (!applicable(write)) return
            val outcome = try {
                execute(write)
            } catch (cancelled: CancellationException) {
                if (applicable(write)) withdrawUse()
                throw cancelled
            } catch (failure: Exception) {
                ComparisonAlertOutcome.Failed(failure)
            }
            if (!applicable(write)) return
            val currentWorker = worker
            writes.removeFirst()
            write.retired = true
            publish(write.use.identity)
            write.handle.finish(outcome)
            if (worker !== currentWorker) return
        }
        worker = null
        if (readOwed) {
            readOwed = false
            authoritative()
        } else resumeDelivery()
    }

    private suspend fun execute(write: Write): ComparisonAlertOutcome {
        val use = write.use
        val guard = { !write.retired && access.admits(use) }
        val change = write.change
        val id = change.id
        fun targetValid() = confirmed?.rows?.any { it.id == id && write.origin?.matches(it.pair()) == true } == true
        if (id != null && !targetValid()) return ComparisonAlertOutcome.NotSent(ComparisonAlertNotSentReason.NOT_READY)
        val draft = when (change) {
            is Change.Add -> change.draft
            is Change.Edit -> change.draft
            else -> null
        }
        val create = change is Change.Add || (change is Change.Edit && !change.origin.matches(change.draft.pair))
        val newRow = if (change is Change.Delete) null else {
            val bound = if (create) post(use, requireNotNull(draft).createRequest(), guard) else {
                val request = if (change is Change.Toggle) ComparisonAlertUpdateRequest(isEnabled = change.enabled)
                    else requireNotNull(draft).updateRequest()
                put(use, requireNotNull(id), request, guard)
            }
            if (!applicable(write)) return ComparisonAlertOutcome.Withdrawn
            val row = bound.fold({ it }, { throw it })
            if (!applicable(write)) return ComparisonAlertOutcome.Withdrawn
            val pair = draft?.pair ?: requireNotNull(write.origin)
            val rows = requireNotNull(confirmed).rows
            val existing = rows.firstOrNull { it.id == row.id }
            if (row.userId != use.identity.uid || !row.pair().supported(ComparisonAlertKrxPolicy.forKrx(use.krx != null)) ||
                !pair.matches(row.pair()) ||
                (!create && row.id != id) || (create && row.id == id) ||
                (create && (row.operator != draft?.operator || row.threshold != draft?.threshold)) ||
                (existing != null && !pair.matches(existing.pair()))) {
                return ComparisonAlertOutcome.Failed(AlertRepositoryException("Invalid comparison alert response",
                    failureKind = AlertRepositoryFailureKind.DECODE))
            }
            // A list read without KRX never shows a 달러선물 row, even one a write on it would bring back after a withdrawal.
            if (confirmedKrx == null && ComparisonAlertKrxPolicy.involves(row.pair())) return ComparisonAlertOutcome.Withdrawn
            val next = if (existing == null) listOf(row) + rows else rows.map { if (it.id == row.id) row else it }
            write.newId = row.id
            commitRows(use.identity, ComparisonAlertRowPolicy.Adopted(next))
            if (!(create && change is Change.Edit)) return ComparisonAlertOutcome.Saved(row)
            row
        }
        if (!applicable(write) || !targetValid()) return ComparisonAlertOutcome.Withdrawn
        val oldId = requireNotNull(id)
        val failure = try {
            val bound = remove(use, oldId, guard)
            if (!applicable(write)) return ComparisonAlertOutcome.Withdrawn
            bound.fold({ null }, { it })
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            error
        }
        if (!applicable(write)) return ComparisonAlertOutcome.Withdrawn
        if (failure != null && (failure as? AlertRepositoryException)?.httpFailure?.statusCode != 404) {
            return if (newRow == null) ComparisonAlertOutcome.Failed(failure)
                else ComparisonAlertOutcome.OldNotDeleted(oldId, newRow, failure)
        }
        confirmed = ComparisonAlertRowPolicy.Adopted(requireNotNull(confirmed).rows.filterNot { it.id == oldId })
        return if (newRow == null) ComparisonAlertOutcome.Deleted(oldId) else ComparisonAlertOutcome.Saved(newRow)
    }

    private class Chain(val generation: Long, val identity: AuthIdentityFence, var use: AlertSettingsUse?) {
        var ordinary = true
        @Volatile var retired = false
        var fetching = false
        var dirty = false
        val hints = Channel<Unit>(Channel.CONFLATED)
        lateinit var job: Job
    }

    init {
        scope.launch { premium.collect { accessChanged() } }
        scope.launch { accessRevisions.collect { accessChanged() } }
    }

    private fun permittedIdentity() = eligibleIdentity()?.takeIf { premium.value.confirmsPremiumFor(it) }

    // A missing graph fence may be temporary, including during a background transition.
    // Account admission is independent of that fence and must also be checked in background.
    private fun updateSession(): Boolean {
        val next = permittedIdentity()
        if (next == session) return false
        session = next
        reset()
        return true
    }

    private fun accessChanged() {
        val changed = updateSession()
        val chain = active
        val use = chain?.use
        when {
            generalEnded() -> withdrawUse()
            changed && foreground && session != null -> ensure()
            use != null && !access.admits(use) -> withdrawUse()
            chain != null && use == null -> chain.hints.trySend(Unit)
            // K4: a grant over a list read without KRX asks for the list in the new scope, once; a withdrawal reads nothing.
            foreground && session != null && krxScopeOwed() -> authoritative()
        }
    }

    override fun onForeground(authoritative: Boolean) {
        foreground = true
        val wanted = if (!authoritative && krxOn && confirmed != null) krxNow(access.acquire()) else null
        val grantOwed = wanted != null && wanted != confirmedKrx && wanted != lastFetchKrx
        demand(force = authoritative || grantOwed)
    }

    override fun onBackground() {
        foreground = false
        abandon()
    }

    fun admitsDelivery(use: AlertSettingsUse) = access.admits(use)

    /** K4: whether the KRX use [krx] (the one [state] was read with) may still be drawn and acted on, checked now. */
    fun krxStands(krx: KrxUseLifetime) = access.admitsKrx(krx)

    fun onComparisonDelivery(pair: ComparisonAlertPair, id: Int?, repeat: String?, use: AlertSettingsUse): Boolean =
        acceptDelivery(pair, id, repeat, DeliveryRead(use))

    fun onComparisonTap(pair: ComparisonAlertPair, id: Int?, repeat: String?, use: AlertSettingsUse,
                        permit: DeletionGate.Permit?): Boolean =
        acceptDelivery(pair, id, repeat, DeliveryRead(use, AlertTapRead(use, permit)))

    private fun acceptDelivery(pair: ComparisonAlertPair, id: Int?, repeat: String?, ticket: DeliveryRead): Boolean {
        val use = ticket.use
        fun admitted() = ticket.current() && access.admits(use)
        var marked = false
        if (!pair.supported(ComparisonAlertKrxPolicy.forKrx(use.krx != null)) || !admitted()) return false
        updateSession()
        if (session != use.identity || !admitted()) return false
        val rows = confirmed?.rows
        if (repeat == "false" && id != null && rows != null && state.value.identity == use.identity &&
            writes.none { it.change.id == id || it.newId == id }) {
            val hit = rows.indexOfFirst { it.userId == use.identity.uid && it.id == id && pair.matches(it.pair()) }
            if (hit >= 0 && admitted()) {
                val next = rows.toMutableList()
                next[hit] = next[hit].copy(triggered = true, isEnabled = false)
                marked = true
                commitRows(use.identity, ComparisonAlertRowPolicy.Adopted(next))
            }
        }
        if (!admitted()) return marked && ticket.tap != null
        if (use.krx != null) {
            ticket.previousGeneral = pendingDelivery?.let { previous ->
                if (previous.use.krx == null) previous else previous.previousGeneral
            }
        }
        pendingDelivery = ticket
        resumeDelivery()
        return true
    }

    private fun liveDelivery(): DeliveryRead? {
        val ticket = pendingDelivery ?: return null
        if (ticket.current() && access.admits(ticket.use)) return ticket
        val previous = ticket.previousGeneral?.takeIf {
            access.admitsGeneral(ticket.use) && it.current() && access.admits(it.use)
        }
        pendingDelivery = previous
        return previous
    }

    private fun resumeDelivery() {
        val ticket = liveDelivery() ?: return
        if (!foreground || writes.isNotEmpty()) return
        val chain = active
        if (chain == null || chain.use?.let { !access.admits(it) } == true) {
            if (chain != null) retireChain()
            // With no list on screen the delivery's chain owes one, as in [demand]: its KRX use may end with nothing read.
            startChain(ticket.use.identity, ticket.chainUse, ordinary = !hasSnapshot(ticket.use.identity))
        } else if (chain.use == null) {
            chain.use = ticket.chainUse
            chain.hints.trySend(Unit)
        }
    }

    override fun onSync() = authoritative()
    fun ensure() = demand(force = false)
    fun authoritative() = demand(force = true)
    fun manual() = authoritative()

    fun reset() {
        pendingDelivery = null
        abandon(restoreSnapshot = false)
        confirmed = null
        confirmedKrx = null
        publishState(ComparisonAlertSettingsState())
    }

    // A use can end while the same account still has premium access to its last success.
    private fun withdrawUse() {
        liveDelivery()
        abandon()
        show(AlertLoadPhase.Idle)
        resumeDelivery()
    }

    private fun abandon(restoreSnapshot: Boolean = true) {
        lastFetchKrx = null
        generation++
        retireChain()
        readOwed = false
        val retired = writes.toList()
        retired.forEach { it.retired = true }
        writes.clear()
        val previousWorker = worker
        worker = null
        previousWorker?.cancel()
        if (retired.isNotEmpty()) {
            if (restoreSnapshot) session?.takeIf { it == state.value.identity }?.let(::publish)
            retired.forEach { it.handle.finish(ComparisonAlertOutcome.Withdrawn) }
        }
    }

    private fun retireChain() {
        val previous = active ?: return
        previous.retired = true
        active = null
        previous.job.cancel()
    }

    private fun demand(force: Boolean) {
        updateSession()
        val identity = session ?: return
        if (!foreground) return
        if (writes.isNotEmpty()) {
            if (generalEnded()) withdrawUse() else {
                if (force) readOwed = true
                return
            }
        }
        val chain = active
        if (chain != null) {
            if (chain.use?.let { !access.admits(it) } == true) {
                withdrawUse()
            } else {
                if (force || !hasSnapshot(identity)) chain.ordinary = true
                if (force && chain.fetching) chain.dirty = true
                return
            }
        }
        val ticket = liveDelivery()
        val ordinary = force || !hasSnapshot(identity)
        if (!ordinary && ticket == null) return
        val use = ticket?.chainUse ?: access.acquire()?.takeIf { it.identity == identity }
        startChain(identity, use, ordinary)
    }

    private fun startChain(identity: AuthIdentityFence, use: AlertSettingsUse?, ordinary: Boolean) {
        val next = Chain(generation, identity, use)
        next.ordinary = ordinary
        active = next
        next.job = scope.launch(start = CoroutineStart.LAZY) { runChain(next) }
        next.job.start()
    }

    private fun hasSnapshot(identity: AuthIdentityFence) =
        state.value.identity == identity && state.value.adopted != null

    private fun current(chain: Chain) =
        active === chain && chain.generation == generation && foreground && chain.job.isActive

    private suspend fun awaitUse(chain: Chain): AlertSettingsUse? {
        while (current(chain) && permittedIdentity() == chain.identity) {
            val use = chain.use ?: access.acquire()
            if (use != null && use.identity == chain.identity && access.admits(use)) {
                chain.use = use
                return use
            }
            if (chain.use != null) return null
            coroutineScope {
                val timer = async(start = CoroutineStart.UNDISPATCHED) { sleep(1_000) }
                try {
                    select<Unit> {
                        chain.hints.onReceive { }
                        timer.onAwait { }
                    }
                } finally {
                    timer.cancel()
                }
            }
        }
        return null
    }

    private suspend fun runChain(chain: Chain) {
        var attempted: DeliveryRead? = null
        var ordinaryAfterTap = false
        try {
            val use = awaitUse(chain) ?: return
            val guard = { !chain.retired && access.admits(use) }
            var attempt = 0
            while (current(chain) && guard()) {
                chain.dirty = false
                chain.fetching = true
                if (attempt == 0) show(AlertLoadPhase.Loading)
                val ticket = liveDelivery()
                if (ticket == null && !chain.ordinary) return
                val requestUse = ticket?.tap?.use ?: access.withAvailableKrx(ticket?.use ?: use)
                lastFetchKrx = requestUse.krx
                attempted = ticket
                val send = { guard() && ticket?.current() != false && access.admits(requestUse) }
                val revision = writeRevision
                val bound = fetch(requestUse, send)
                chain.fetching = false
                if (revision != writeRevision || !current(chain)) return
                // KRX withdrawn while the full GET ran: its whole answer is dropped, and the list goes on without KRX.
                val krxEnded = {
                    requestUse.krx != null && !access.admits(requestUse) && guard() && ticket?.current() != false &&
                        access.admitsGeneral(requestUse)
                }
                if (!send()) {
                    if (!krxEnded()) return
                    attempt = 0
                    continue
                }
                val result = try {
                    bound.fold({ Result.success(it) }, { Result.failure(it) })
                } catch (withheld: TopicUseWithheldException) {
                    // S10-47: the answer checks its use again as it is applied, so the same withdrawal can first show here.
                    if (!krxEnded()) throw withheld
                    attempt = 0
                    continue
                }
                val failure = result.exceptionOrNull()
                if (failure == null) {
                    if (pendingDelivery !== ticket) {
                        attempt = 0
                        continue
                    }
                    val rows = result.getOrThrow()
                    pendingDelivery = null
                    if (ticket?.tap != null && requestUse.krx == null) {
                        if (confirmedKrx?.let(access::admitsKrx) == true) {
                            ordinaryAfterTap = true
                            return
                        }
                        ordinaryAfterTap = chain.dirty || krxNow(requestUse) != null
                    }
                    val adopted = ComparisonAlertRowPolicy.adopt(use.identity.uid, rows,
                        ComparisonAlertKrxPolicy.forKrx(requestUse.krx != null))
                    confirmedKrx = requestUse.krx
                    commitRows(use.identity, adopted)
                    if (ordinaryAfterTap) return
                    if (!chain.dirty) return
                    attempt = 0
                } else {
                    when (val decision = policy.decide(classify(failure), attempt, jitter)) {
                        AlertRetryDecision.Silent, is AlertRetryDecision.Terminal -> {
                            if (pendingDelivery !== ticket) { attempt = 0; continue }   // S86_J5b parity: the later event keeps its own GET
                            // K4: a KRX use granted while this GET without it ran is owed the full GET in its scope, once: the
                            // next one carries it, and what that GET ends with is what the list shows.
                            if (ticket?.tap != null) {
                                // S10-47: a tap that already read under its KRX use is owed no other GET for that use.
                                val wanted = if (requestUse.krx == null) krxNow(requestUse) else null
                                ordinaryAfterTap = chain.dirty || (wanted != null && wanted != confirmedKrx)
                            } else if (requestUse.krx == null && krxNow(ticket?.use ?: use) != null) { attempt = 0; continue }
                            pendingDelivery = null
                            if (ordinaryAfterTap) return
                            if (decision is AlertRetryDecision.Terminal) show(AlertLoadPhase.TerminalError(decision.failure))
                            return
                        }
                        is AlertRetryDecision.Retry -> {
                            show(AlertLoadPhase.Retrying)
                            attempt++
                            sleep(decision.delayMillis)   // the next attempt absorbs the newer ticket
                        }
                    }
                }
            }
        } catch (_: AuthIdentityChangedException) {
            if (current(chain)) finishWithdrawn(chain)
        } catch (_: TopicUseWithheldException) {
            if (active === chain) show(AlertLoadPhase.Idle)
        } catch (cancelled: CancellationException) {
            if (active === chain) show(AlertLoadPhase.Idle)
            throw cancelled
        } finally {
            chain.retired = true
            if (active === chain) {
                active = null
                if (permittedIdentity() != chain.identity) {
                    reset()
                } else if (chain.use?.let { !access.admits(it) } == true) {
                    withdrawUse()
                } else if (foreground && (ordinaryAfterTap || (chain.ordinary && attempted?.tap?.current() == false))) {
                    authoritative()
                } else if (pendingDelivery != null && pendingDelivery !== attempted) {
                    // An earlier HTTP request may have ended under a superseded permit.
                    resumeDelivery()
                }
            }
        }
    }

    // This job already reached its exit. Withdrawal completes silently.
    private fun finishWithdrawn(chain: Chain) {
        chain.retired = true
        active = null
        reset()
    }

    private suspend fun fetch(use: AlertSettingsUse, guard: () -> Boolean): AuthBoundResult<List<ComparisonAlertSetting>> {
        return try {
            getSettings(use, guard)
        } catch (withheld: TopicUseWithheldException) {
            // K4 r1c: a send withheld because only the KRX half of [use] was withdrawn while the general use stands (a KRX use
            // withdrawn, or withdrawn and granted again, while a 401's refresh ran) is a failed GET, not the chain's end: runChain's
            // !send() branch drops it and reads on in the scope the use has now. Any other withholding ends the chain as before.
            if (access.admits(use) || !access.admitsGeneral(use)) throw withheld
            AuthBoundResult({}, Result.failure(withheld))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            AuthBoundResult({}, Result.failure(e))
        }
    }

    private fun show(phase: AlertLoadPhase) {
        if (state.value.adopted == null) publishState(state.value.copy(phase = phase))
    }

    private fun classify(failure: Throwable): AlertFetchFailure = when (failure) {
        is AlertRepositoryException -> failure.httpFailure?.let {
            AlertFetchFailure.Http(it.statusCode, AlertRetryAfter.parseSeconds(it.retryAfter))
        } ?: AlertFetchFailure.Repository(failure.failureKind)
        is AuthUnavailableException -> AlertFetchFailure.Repository(AlertRepositoryFailureKind.AUTH_UNAVAILABLE)
        is IOException -> AlertFetchFailure.Repository(AlertRepositoryFailureKind.NETWORK)
        else -> AlertFetchFailure.Repository(AlertRepositoryFailureKind.UNEXPECTED)
    }
}

internal fun comparisonSettingsGet(repository: AlertRepository):
    suspend (AlertSettingsUse, () -> Boolean) -> AuthBoundResult<List<ComparisonAlertSetting>> =
    { use, guard -> repository.getComparisonAlerts(use.identity, tab = null, useAdmitted = guard) }

internal fun comparisonCreate(repository: AlertRepository):
    suspend (AlertSettingsUse, ComparisonAlertRequest, () -> Boolean) -> AuthBoundResult<ComparisonAlertSetting> =
    { use, request, guard -> repository.createComparisonAlert(use.identity, request, useAdmitted = guard) }

internal fun comparisonUpdate(repository: AlertRepository):
    suspend (AlertSettingsUse, Int, ComparisonAlertUpdateRequest, () -> Boolean) -> AuthBoundResult<ComparisonAlertSetting> =
    { use, id, request, guard -> repository.updateComparisonAlert(use.identity, id, request, useAdmitted = guard) }

internal fun comparisonDelete(repository: AlertRepository):
    suspend (AlertSettingsUse, Int, () -> Boolean) -> AuthBoundResult<Unit> =
    { use, id, guard -> repository.deleteComparisonAlert(use.identity, id, useAdmitted = guard) }
