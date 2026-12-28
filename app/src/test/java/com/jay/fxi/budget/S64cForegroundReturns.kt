package com.jay.fxi.budget

import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import com.jay.fxi.data.auth.AuthIdentityFence
import com.jay.fxi.data.entitlements.EntitlementsIdentity
import com.jay.fxi.data.entitlements.ForegroundReturnStream
import com.jay.fxi.data.entitlements.KrxContestState
import com.jay.fxi.data.entitlements.PremiumAccessCoordinator
import com.jay.fxi.data.entitlements.ProcessForegroundReturns
import com.jay.fxi.data.entitlements.RefreshIntent
import com.jay.fxi.data.entitlements.TopicRejectionReservation
import com.jay.fxi.data.remote.ProcessTopicForegroundStream
import com.jay.fxi.data.remote.TopicForegroundStream
import java.util.Collections
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.sync.Mutex

/**
 * D5 where real sends are counted. The process's lifecycle is this one, and the production streams tell its starts and stops to
 * the binder and to the topic owner alike. Seen besides: when the identity consumer reached a return, what stood when the
 * coordinator decided about it, and what each lock hold left behind: the demand, the queries running and the KRX contest. The
 * coordinator's lock is the original one, and all of it is read while a caller of its own holds that lock.
 */
internal class S64cForegroundReturns(private val now: () -> Long) : LifecycleOwner {
    /** A start or a stop as the production stream told it, and the identity live right before it was passed on. */
    class Edge(val at: Long, val foreground: Boolean, val live: AuthIdentityFence?)

    data class Demand(val binding: Long, val intent: RefreshIntent, val raisedAt: Long, val reapprovalOnly: Boolean)
    data class Running(val binding: Long, val intent: RefreshIntent)

    /** What decides a return, as it stood [at] the moment the lock was taken for it. Queries and demands share one order. */
    class Standing(
        val at: Long, val lastQueryAt: Long?, val notBefore: Long?, val inFlight: Map<Long, Running>, val demand: Demand?,
        val authStopped: Boolean, val admitted: Boolean, val binding: Long, val bound: EntitlementsIdentity?,
        val live: AuthIdentityFence?, val contest: KrxContestState?
    ) {
        /** Nothing but the debounce, [inFlight], [demand] and the identity could stand in a return's way. */
        val unstopped: Boolean get() = admitted && !authStopped && (notBefore == null || notBefore <= at)
        val nothingOwed: Boolean get() = inFlight.isEmpty() && demand == null
        val sinceLastQuery: Long get() = at - checkNotNull(lastQueryAt)

        /** Whether the bound and the live identity both are the one a return was raised under. */
        fun standsAs(signalled: AuthIdentityFence?): Boolean =
            signalled != null && live == signalled && bound == EntitlementsIdentity(signalled.uid, signalled.authGeneration)

        override fun toString() = "at=$at lastQueryAt=$lastQueryAt notBefore=$notBefore inFlight=$inFlight demand=$demand " +
            "authStopped=$authStopped admitted=$admitted binding=$binding contest=$contest"
    }

    /** A [demand] new when a hold was over. Whose job held it says where it comes from: a [refusal]'s, or a query's still [running]. */
    class Raised(val at: Long, val demand: Demand, val refusal: TopicRejectionReservation?, val job: Job, val running: Set<Long>) {
        fun by(queries: List<S64cQueryStart>): Long? = queries.singleOrNull { it.job === job && it.order in running }?.order
        fun sourceKnown(queries: List<S64cQueryStart>): Boolean = (refusal == null) != (by(queries) == null)
    }

    /** The contest's [state] changed in the hold that was [taken] and [left] at these times: so not before the one, nor after the other. */
    class Contest(val taken: Long, val left: Long, val state: KrxContestState?)

    private val registry = LifecycleRegistry.createUnsafe(this).apply { currentState = Lifecycle.State.CREATED }
    override val lifecycle: Lifecycle get() = registry

    val edges: MutableList<Edge> = Collections.synchronizedList(mutableListOf())
    val consumed: MutableList<Standing> = Collections.synchronizedList(mutableListOf())
    val judged: MutableList<Standing> = Collections.synchronizedList(mutableListOf())
    val raised: MutableList<Raised> = Collections.synchronizedList(mutableListOf())
    /** By query: what was owed as it started, or null. */
    val owedAtStart: MutableMap<Long, Demand?> = Collections.synchronizedMap(linkedMapOf())
    val contests: MutableList<Contest> = Collections.synchronizedList(mutableListOf())
    private val beforeEncodeAt = Collections.synchronizedMap(mutableMapOf<String, Long>())
    /** The first thing that could not be read. */
    @Volatile var failure: Throwable? = null
        private set

    // Written under the coordinator's lock only, as [failure] is.
    private var taken = 0L
    private var holder: Job? = null
    private var running: Set<Long> = emptySet()
    private var owed: Demand? = null
    private var contest: KrxContestState? = null

    /** The process starts and stops: on Main, as the platform tells it. */
    fun start() = registry.handleLifecycleEvent(Lifecycle.Event.ON_START)
    fun stop() = registry.handleLifecycleEvent(Lifecycle.Event.ON_STOP)

    fun raisedSnapshot(): List<Raised> = synchronized(raised) { raised.toList() }

    fun beforeKrxEncode(requestId: String) {
        beforeEncodeAt.putIfAbsent(requestId, now())
    }

    /** The send lies between the encoding check and the sent callback. */
    fun sendWindow(requestId: String, sentAt: Long): LongRange? =
        beforeEncodeAt[requestId]?.let { it..sentAt }?.takeUnless { it.isEmpty() }

    /** The topic owner's [foreground] follows this lifecycle too. */
    fun drive(foreground: MutableStateFlow<Boolean>) = ProcessTopicForegroundStream { lifecycle }.observe { foreground.value = it }

    fun stream(pac: PremiumAccessCoordinator): ForegroundReturnStream = ProcessForegroundReturns(
        TopicForegroundStream { onForeground ->
            ProcessTopicForegroundStream { lifecycle }.observe { edges += Edge(now(), it, pac.liveIdentity()); onForeground(it) }
        }
    )

    /** Before anything asks the coordinator anything. [refusalOf] is the refusal a job is handing over, if that is what it does. */
    fun attach(pac: PremiumAccessCoordinator, refusalOf: (Job) -> TopicRejectionReservation?) {
        val field = PremiumAccessCoordinator::class.java.getDeclaredField("mutex").apply { isAccessible = true }
        val original = field.get(pac) as Mutex
        check(!original.isLocked) { "precondition(D5):observed-before-the-first-use" }
        field.set(pac, object : Mutex by original {
            override suspend fun lock(owner: Any?) {
                // Before the wait: a caller resumed out of it is no longer on the stack.
                val callers = Throwable().stackTrace.filter { it.className == PremiumAccessCoordinator::class.java.name }
                    .map { it.methodName.substringBefore('$') }
                original.lock(owner)
                // Nothing here waits, and a caller that is not told it has the lock does not keep it.
                try {
                    taken = now()
                    holder = currentCoroutineContext()[Job]
                    when {
                        "probeEpochNow" in callers -> consumed += standing(pac)
                        "refreshOnForegroundReturn" in callers -> judged += standing(pac)
                    }
                } catch (unread: Throwable) {
                    failure = failure ?: unread
                    original.unlock(owner)
                    throw unread
                }
            }

            override fun unlock(owner: Any?) {
                val unread = runCatching { left(pac, refusalOf) }.exceptionOrNull()
                // Kept while the lock still is, so that no later one comes first.
                failure = failure ?: unread
                original.unlock(owner)
                if (unread != null) throw unread
            }
        })
    }

    private fun peek(owner: Any, name: String): Any? = S64cAssembly.field(owner, name)
    private fun ask(pac: PremiumAccessCoordinator, name: String): Any? =
        PremiumAccessCoordinator::class.java.getDeclaredMethod(name).apply { isAccessible = true }.invoke(pac)

    private fun demandOf(pac: PremiumAccessCoordinator): Demand? = peek(pac, "recheckDemand")?.let {
        Demand(peek(it, "binding") as Long, peek(it, "intent") as RefreshIntent, peek(it, "raisedAt") as Long, peek(it, "reapprovalOnly") as Boolean)
    }

    private fun inFlight(pac: PremiumAccessCoordinator): Map<Long, Running> =
        (peek(pac, "inFlightQueries") as Map<*, *>).entries.associate { (order, query) ->
            order as Long to Running(peek(checkNotNull(query), "binding") as Long, peek(query, "intent") as RefreshIntent)
        }

    /** The schedule's own two times are only ever written by a holder of the coordinator's lock, which is held here. */
    private fun standing(pac: PremiumAccessCoordinator): Standing {
        val schedule = checkNotNull(peek(pac, "schedule"))
        return Standing(
            now(), peek(schedule, "lastQueryAtMillis") as Long?, peek(schedule, "earliestAllowedAtMillis") as Long?, inFlight(pac),
            demandOf(pac), peek(pac, "authStopped") as Boolean, ask(pac, "accessAdmittedLocked") as Boolean,
            peek(pac, "probeEpoch") as Long, ask(pac, "boundIdentityLocked") as EntitlementsIdentity?, pac.liveIdentity(),
            pac.krxContestView?.state
        )
    }

    /** What the hold now ending changed. */
    private fun left(pac: PremiumAccessCoordinator, refusalOf: (Job) -> TopicRejectionReservation?) {
        val at = now()
        val queries = inFlight(pac).keys
        val demand = demandOf(pac)
        val state = pac.krxContestView?.state
        if (demand != null && demand != owed) {
            val job = checkNotNull(holder)
            raised += Raised(at, demand, refusalOf(job), job, running + queries)
        }
        for (order in queries - running) owedAtStart[order] = demand
        if (state != contest) contests += Contest(taken, at, state)
        running = queries
        owed = demand
        contest = state
    }
}
