package com.jay.fxi.data.remote

import com.jay.fxi.data.auth.AccessOrderSequence
import com.jay.fxi.data.auth.AuthCredentialRecovery
import com.jay.fxi.data.auth.AuthIdentityChangedException
import com.jay.fxi.data.auth.AuthIdentityFence
import com.jay.fxi.data.auth.AuthSnapshot
import com.jay.fxi.data.auth.HttpExchangeEvidence
import com.jay.fxi.data.entitlements.KrxAttemptCheck
import com.jay.fxi.data.entitlements.KrxContestSwitch
import com.jay.fxi.data.entitlements.KrxSendAcquisition
import com.jay.fxi.data.entitlements.KrxSendAdmission
import com.jay.fxi.data.entitlements.KrxSendMarker
import com.jay.fxi.data.entitlements.KrxSendReadAuthority
import com.jay.fxi.data.entitlements.KrxSessionStamp
import com.jay.fxi.data.entitlements.KrxUseLifetime
import com.jay.fxi.data.entitlements.PurgeResult
import com.jay.fxi.data.entitlements.PurgeScope
import com.jay.fxi.data.entitlements.TopicAccessSnapshot
import com.jay.fxi.data.entitlements.admitsKrxUse
import com.jay.fxi.data.entitlements.krxConsumerGuard
import com.jay.fxi.data.entitlements.purge.KRX_MEMORY_KEY
import com.jay.fxi.data.entitlements.purge.KrxMemoryCause
import com.jay.fxi.data.entitlements.purge.KrxMemoryCleanupEvent
import com.jay.fxi.data.entitlements.purge.KrxMemoryCleanupResult
import com.jay.fxi.data.entitlements.purge.KrxMemoryScope
import com.jay.fxi.data.entitlements.purge.KrxMemorySelection
import com.jay.fxi.data.entitlements.purge.SettlementKeep
import com.jay.fxi.data.entitlements.purge.keepPremiseChanged
import com.jay.fxi.data.entitlements.purge.selectsUser
import com.jay.fxi.data.entitlements.purge.krxMemorySelections
import com.jay.fxi.data.graph.GraphDataScope
import com.jay.fxi.data.graph.KrxGraphCutoffSnapshot
import com.jay.fxi.data.graph.KrxGraphIngress
import com.jay.fxi.data.graph.KrxGraphPurgeDecision
import com.jay.fxi.data.graph.KrxGraphPurgeOutcome
import com.jay.fxi.data.graph.KrxGraphPurgePlan
import com.jay.fxi.data.graph.KrxGraphPurgeState
import com.jay.fxi.data.graph.KrxGraphStamp
import com.jay.fxi.data.graph.KrxGraphTopicResult
import com.jay.fxi.data.local.TopicLastKnownRestore
import com.jay.fxi.data.remote.dto.DxySpotEntry
import com.jay.fxi.data.remote.dto.DxyTopicMessage
import com.jay.fxi.data.remote.dto.TopicLease
import com.jay.fxi.data.remote.dto.TopicSourceEntry
import com.jay.fxi.data.remote.dto.TopicSubscribeRequest
import com.jay.fxi.data.remote.dto.toDollarIndex
import com.jay.fxi.data.remote.dto.toQuote
import com.jay.fxi.domain.model.FreeTab
import com.jay.fxi.domain.model.TopicAuthResolution
import com.jay.fxi.domain.model.TopicDeliveryState
import com.jay.fxi.domain.model.TopicLeaseInput
import com.jay.fxi.domain.model.TopicLeasePolicy
import com.jay.fxi.domain.model.TopicLeaseRegistry
import com.jay.fxi.domain.model.TopicPurgeScope
import com.jay.fxi.domain.model.TopicQuote
import com.jay.fxi.domain.model.TopicRates
import com.jay.fxi.domain.model.TopicReconnectPolicy
import com.jay.fxi.domain.model.TopicRejectionReason
import com.jay.fxi.domain.model.TopicRetryTrigger
import com.jay.fxi.domain.model.TopicSilenceArming
import com.jay.fxi.domain.model.TopicSilenceDecision
import com.jay.fxi.domain.model.TopicSilenceEvidence
import com.jay.fxi.domain.model.TopicSilencePolicy
import com.jay.fxi.domain.model.TopicSubscriptionSnapshot
import com.jay.fxi.domain.model.TopicSubscriptionState
import com.jay.fxi.domain.model.TopicSubscriptionStateStore
import com.jay.fxi.domain.model.TopicWholeRequestDecision
import com.jay.fxi.domain.model.TopicWholeRequestFailure
import java.util.concurrent.atomic.AtomicLong
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.yield

/** Which topics this build subscribes to, and the one it does not yet. */
object TopicCatalogue {
    const val TETHER = "usdt:krw"
    const val DXY = "dxy:spot"
    val FX = listOf("fx:usd-krw", "fx:jpy-krw", "fx:eur-krw")

    /**
     * The non-KRX base set a session asks for.
     *
     * The runtime's installed producer adds KRX only from an effective use in the same authority read.
     */
    val DESIRED: Set<String> = (FX + listOf(TETHER, DXY)).toSet()

    /** Named so S6 has one place to add it, and so nothing else reaches for the string. */
    const val KRX_FUTURES = "krx:usd-krw-futures"

    /**
     * Whether [topic] is the KRX one: the single predicate the session's KRX paths ask (S6-2b-1b design r5 §6.3, D-13) — the WebSocket
     * attempt that carries it, the REST issue that reads its marker, and the REST hand-over of its `unknown_topic`.
     */
    internal fun carriesKrx(topic: String): Boolean = topic == KRX_FUTURES
}

/**
 * Who the session is for, and which grant it is running under.
 *
 * Both halves, because they answer different questions and this slice needs both. [identity] is
 * the authenticated session — the same pair `confirmsPremiumFor` binds a premium grant to, so that
 * a *previous login of the same account* is not mistaken for the current one. [userAccessEpoch] is
 * the namespace id `AccessEpochStore` mints, an opaque string rather than a number; writing it as
 * a counter here would have been a second, disagreeing idea of the same value. Found by review.
 *
 * [grant] names the access decision the session was issued under. It is part of equality on
 * purpose: a fence that differs only in its grant is a **different session** here, so everything
 * a grant change does — ending the socket, clearing prices and the store, forgetting both refusal
 * latches, and reconnecting and re-asking bootstraps where the session may ask at all — follows
 * from a new grant too, including one caused by nothing more than a KRX capability rotation. That is the cost of carrying the grant at all; without it
 * a same-fence re-issue would leave the socket holding the old grant, and a refusal it later
 * carried back would be discarded as stale while the account was being refused now.
 *
 * One exception keeps what a grant change would otherwise reset (L-4e E5): a grant the issuer re-approved in the same context after a
 * refusal ([TopicGrantOrigin.Reapproval]) is still a different session for the socket, the prices and the store, but it takes over the
 * automatic reconnection budget instead of starting it again — otherwise `refused → re-approved` would reconnect at once forever.
 */
data class TopicSessionFence(
    val identity: AuthIdentityFence,
    val userAccessEpoch: String?,
    val grant: TopicGrantToken
)

/** The transport alone (R4-c C2): [OPEN] is a socket that opened, never a subscription, a delivery or a fresh price. */
enum class TopicConnectionDisplay { OFFLINE, DISCONNECTED, OPEN }

/** The account and the grant turn a display belongs to; [grantEpoch] tells a grant ended and given again from the one before. */
data class TopicDisplayOwner(val identity: AuthIdentityFence, val grantEpoch: Long)

/**
 * Where the automatic reconnection stands (R4-c C2+a). [Exhausted]: the session wants a connection but the automatic ladder has no
 * rung left — the state a manual retry is offered for. Never a delivery or freshness claim.
 */
sealed interface TopicRecoveryDisplay {
    data object None : TopicRecoveryDisplay
    data object Connecting : TopicRecoveryDisplay
    data class Reconnecting(val attempt: Int) : TopicRecoveryDisplay
    data object Exhausted : TopicRecoveryDisplay
}

/**
 * What a premium topic screen may show (R4-c C2): prices only while a grant owner holds them. [containsSeed] says some shown value is
 * a restored seed no live answer has replaced; it is never delivery, freshness or silence evidence. A screen reads "connected" from
 * [connection] alone, never from [rates] being non-empty.
 */
data class TopicDisplayState(
    val owner: TopicDisplayOwner?,
    val rates: TopicRates,
    val containsSeed: Boolean,
    val connection: TopicConnectionDisplay,
    val recovery: TopicRecoveryDisplay = TopicRecoveryDisplay.None,
    /** An accepted answer resolved the stored-price wait in this display round; never delivery, freshness or authentication. */
    val cachedRefreshResolved: Boolean = false,
    /** The owner's canonical topic facts at publication; empty when there is no owner. */
    val topicState: TopicSubscriptionSnapshot = TopicSubscriptionSnapshot(),
    /**
     * K1: present only while the shared switch is on and the latest access snapshot still admits this session's KRX use. A
     * consumer calls it again before drawing a KRX row, because a revocation need not wait for the next publication.
     */
    val rowAccess: (() -> Boolean)? = null,
    /** K1: the held KRX price was adopted under the use [rowAccess] names, not left over from an earlier one. */
    val rowQuoteCurrent: Boolean = false,
    /** K1: a valid tether delivery reached this grant (`TETHER_DELIVERY`); never a restored seed or a KRX-only frame. */
    val tetherReceived: Boolean = false
) {
    companion object {
        val NONE = TopicDisplayState(null, TopicRates(), false, TopicConnectionDisplay.OFFLINE)
    }
}

/**
 * The access decision a session runs under, as the entitlements side issued it.
 *
 * Opaque to this layer: nothing here mints, advances or interprets it. It rides on the fence and
 * comes back with a refusal, and the issuer decides what it still stands for.
 */
@JvmInline
value class TopicGrantToken(val value: Long)

/** Why a connection ended, which decides whether another one is opened. */
enum class TopicDisconnectCause {
    /** The socket dropped or the server closed it: the automatic ladder applies. */
    UNEXPECTED,

    /** This side asked, or there is nothing to connect for. No ladder. */
    DELIBERATE
}

/**
 * Everything that can move a session, arriving on one queue.
 *
 * A queue rather than a set of entry points, because every one of these mutates state that
 * [TopicSubscriptionStateStore] does not synchronise, and because the answer to most of them
 * depends on the connection generation they belong to. One consumer, one order, one place to
 * check the generation.
 */
private sealed interface SessionInput {
    /** The app came to the foreground, or went away from it. */
    data class Foreground(val value: Boolean) : SessionInput

    data class Online(val value: Boolean) : SessionInput

    /** Premium access, the grant it belongs to, and why that grant was issued. `null` fence means nobody is signed in. */
    data class Access(val allowed: Boolean, val fence: TopicSessionFence?, val origin: TopicGrantOrigin) : SessionInput

    /**
     * Ask the REST twin for one topic's snapshot.
     *
     * Posted rather than started where it is asked for, so the grant it binds to is read on the
     * loop. A caller reading `fence` from its own turn is reading it from a turn that may already
     * be over — and the whole point of binding is that the request carries the grant it was
     * decided under, not whichever one is current when the job happens to start.
     */
    data class BootstrapRequested(val topic: String) : SessionInput

    /**
     * The tab being shown, for the account whose restore or choice produced it (L-4f).
     *
     * [owner] is the identity captured when that work started, not the one current when it finished: a restore that outlived
     * a sign-out must not be able to speak for whoever signed in next.
     */
    data class Focus(val owner: AuthIdentityFence, val tab: FreeTab) : SessionInput

    /** The pacing wait for the next bootstrap ran out. Stale unless both numbers are still the session's. */
    data class BootstrapIssueDue(val grantEpoch: Long, val ticket: Long) : SessionInput

    /** A bootstrap's job ended, however it ended — including the paths that post no answer. */
    data class BootstrapSettled(val requestId: Long) : SessionInput

    /**
     * One REST bootstrap finished.
     *
     * Carries the **grant epoch it was issued under**, and no instant. The loop reads the clock
     * when it applies this, because that is when the answer became this session's; a stamp taken
     * inside the job would be when the HTTP call returned, and a queue that ran late would then
     * arm a window that had already partly elapsed.
     */
    data class BootstrapAnswered(
        val grantEpoch: Long,
        val topic: String,
        val outcome: TopicSnapshotOutcome,
        /** The use its issue acquired (L-4e E2a). A delivered snapshot is applied only while this is still admitted. */
        val lifetime: TopicUseLifetime,
        /** The KRX issue's send marker, kept across transport's 401 replay; absent for other topics or without a reader. */
        val marker: KrxSendMarker?,
        val krxIssueId: Long? = null
    ) : SessionInput

    /** A display seed returned to the grant that started its read. */
    data class RestoreAnswered(
        val grantEpoch: Long,
        val fence: TopicSessionFence,
        val outcome: TopicLastKnownRestore
    ) : SessionInput

    data class RestoreSettled(val requestId: Long) : SessionInput

    data class Transport(val generation: Long, val event: TopicTransportEvent) : SessionInput

    /**
     * A command returned an outcome.
     *
     * Separate from [CommandDone], which is the bookkeeping and runs however the command ended: a
     * cancelled one has no outcome, and saying so by simply not sending this is more honest than
     * inventing one.
     */
    data class CommandFinished(
        val generation: Long,
        val commandId: Long,
        val purpose: TopicCommandPurpose,
        val outcome: TopicCommandOutcome
    ) : SessionInput

    /**
     * A command is over, however it ended.
     *
     * Carries which one, because more than one can be running on a connection, and **not** the
     * outcome: nothing here reads it yet, and it cannot be carried out of a `finally` that also
     * runs for a cancellation. D14 is the slice that gives the outcome a reader.
     */
    data class CommandDone(val generation: Long, val commandId: Long) : SessionInput

    /**
     * A command stopped because the account moved out from under it.
     *
     * Its own input because it is not an outcome: the command throws rather than returning, so
     * without this the session heard nothing — the reference stayed set, the socket stayed open,
     * and it went on pinging for a grant that was gone. Found by review.
     */
    data class CommandIdentityChanged(val generation: Long) : SessionInput

    /** A timer fired for [generation]; stale ones are dropped rather than acted on. */
    data class ConnectOverdue(val generation: Long) : SessionInput

    data class PongOverdue(val generation: Long) : SessionInput

    /**
     * A keep-alive could not be sent at all.
     *
     * Its own input rather than [PongOverdue], because that one is now checked against the pong's
     * absolute deadline — and a ping that never left has no answer coming, so waiting the ten
     * seconds out would be waiting for a reply to a question never asked. Found by review, when
     * the deadline check silently swallowed this path.
     */
    data class KeepAliveUnsendable(val generation: Long) : SessionInput

    data class StableFor(val generation: Long) : SessionInput

    data class SubscribeDue(val generation: Long) : SessionInput

    /** The lease renewal's lead time has run out; the leases are due to be asked for again. */
    data class RenewalDue(val generation: Long) : SessionInput

    /**
     * D14's window may have run out.
     *
     * Carries a **window** ticket rather than a generation: the window outlives the connection it
     * was armed on, so filtering by generation would drop the events that matter most.
     */
    data class SilenceDue(val ticket: Long) : SessionInput

    /**
     * The connection's request channel is free again.
     *
     * A start that stood aside for another command is resumed from here rather than from a timer,
     * so there is one thing that wakes it.
     */
    data class ControlLaneFree(val generation: Long) : SessionInput

    /**
     * A lease's absolute deadline has arrived.
     *
     * Separate from [RenewalDue] because it is a different fact and has a different answer: one
     * says "ask again in time", the other says "the permission is gone". A renewal that failed or
     * never went out leaves this one to fire.
     */
    data class LeaseExpiryDue(val generation: Long) : SessionInput

    /**
     * A scheduled reconnection came due.
     *
     * Carries the reservation it belongs to. Cancelling the timer does not unpost an event it has
     * already queued, and without the ticket that stale event opened a second socket beside the
     * one a foreground transition had just made — leaving the first with nothing holding it, so
     * even `stop()` could not close it. Found by review.
     */
    data class ReconnectDue(val ticket: Long) : SessionInput

    /** A manual connection retry, carrying the display owner that offered it. */
    data class RetryConnection(val owner: TopicDisplayOwner) : SessionInput

    /** A tab retry belongs to the display owner that offered it, never to a later connection. */
    data class RetryTopics(val owner: TopicDisplayOwner, val tab: FreeTab) : SessionInput

    /**
     * A command found, at its send, that the access its connection's use serves no longer admits it (L-4e E2a).
     *
     * Posted rather than acted on for the same reason as [LeaseExpiryDue]: ending the connection from the command would cancel
     * its own coroutine. The handler checks the generation, so a dead connection cannot end a newer one.
     */
    data class AccessWithheldDue(val generation: Long) : SessionInput

    /** A deferred protected side effect asking to run under the session that attributed it (L-4e E2a). */
    class DeferredUse(val attribution: TopicUseAttribution, val action: () -> Unit) : SessionInput

    /** The issuer published a new access snapshot under the context this session already holds (L-4e E2b). */
    data object AccessRevised : SessionInput

    data object KrxWake : SessionInput
    data class KrxReprepare(val generation: Long, val commandId: Long, val ready: CompletableDeferred<Unit>) : SessionInput
    data class KrxLeaseExpired(val generation: Long) : SessionInput

    /** The token provider saw the signed-in identity acquire a usable credential again after a failure (L-4e E6b). */
    data class CredentialRecovered(val recovery: AuthCredentialRecovery) : SessionInput

    /** S4 CUT-CC2a: a topic graph-loss retirement, answered on the loop; its retirement collections are copies it owns. */
    class GraphLossPurge(
        val selects: (GraphDataScope) -> Boolean,
        val retirement: GraphLossRetirement,
        val reply: CompletableDeferred<GraphLossReceipt>
    ) : SessionInput

    class KeepRetirement(
        val keep: SettlementKeep,
        val confirm: suspend () -> Boolean,
        val caller: Job?,
        val reply: CompletableDeferred<PurgeResult>
    ) : SessionInput

    data object Stop : SessionInput
}

internal enum class GraphLossReceipt { Removed, CheckedEmpty, NotHandled }

/**
 * The one owner of a topic session: the socket, what is subscribed on it, and when to open another.
 *
 * `ANDROID_V2_PLAN.md §7 S3`, the coordinator axis. This slice owns the connection's lifetime,
 * the desired set, D3's reconnection ladder, keep-alive, and routing frames into the stores. It
 * does **not** own lease renewal or the persistent-silence policy; both need this to exist first
 * and both are ordered against it, so they arrive next with the seams already here — the
 * acknowledgement and its instant reach [onAcknowledged], and foreground handling already runs
 * before any ping or resubscribe.
 *
 * **Threading.** Everything happens on [scope], which the caller must make serial — a single
 * thread or a confined dispatcher. Nothing here locks, because the store it writes does not, and
 * two coordinators sharing a store is not a supported arrangement. Commands run as their own jobs
 * on that same scope so a command waiting out a deadline does not stop the session from reading
 * its socket, and their results come back through the queue like everything else.
 *
 * **Generations.** Every connection attempt has a number, and every timer, callback and command
 * carries the number it was created under. An answer from a generation that is no longer current
 * is dropped rather than applied — the alternative is a timer from a socket that closed two
 * reconnects ago deciding what the live one does.
 */
class TopicSessionCoordinator(
    private val scope: CoroutineScope,
    private val clock: TopicCommandClock,
    /** Opens a socket. Given the generation only so a test can tell the attempts apart. */
    private val connect: (generation: Long) -> TopicTransport,
    private val credentials: TopicCommandCredentials,
    /** The token provider's order (S1 recovery signal §3), handed to every command for its authentication ending (L-4e E6a). */
    private val orders: AccessOrderSequence,
    /**
     * The issuer's published access, as the session asks it (L-4e E2a): a new protected use acquires a lifetime from it, and every
     * send and application under that use asks whether it is still admitted. Thread-safe and side-effect free.
     */
    private val authority: TopicUseAuthority,
    /**
     * One REST snapshot for one topic, bound to the grant it was asked for.
     *
     * Takes an [AuthIdentityFence] rather than a whole [TopicSessionFence] because that is all the
     * transport can enforce: it re-checks uid and auth generation before the token is read and
     * again once the response is in hand, and knows nothing of `userAccessEpoch`. The half it
     * cannot see is refused here instead, by [SessionInput.BootstrapAnswered]'s epoch.
     *
     * [useAdmitted] is the use this call was issued under (L-4e E2a): the transport asks it before every send, and a refusal
     * ends the call with [TopicUseWithheldException].
     */
    private val bootstrap: suspend (owner: AuthIdentityFence, topic: String, useAdmitted: () -> Boolean) -> TopicSnapshotOutcome,
    private val store: TopicSubscriptionStateStore,
    private val encode: (TopicSubscribeRequest) -> String,
    private val newRequestId: () -> String,
    private val jitter: () -> Double,
    /**
     * Synchronous observation, not a pure getter. In production this reconciles Firebase's
     * current user with the auth tracker and may advance its generation.
     *
     * At a guarded apply boundary, a mismatch, including `null`, retires the current grant.
     * A cached Access input cannot replace that observation, and repeating it does not restore the grant.
     * L-4f also reads this to admit Focus inputs and retain focus during Access processing:
     * a stale Focus is dropped, while a missing or different live UID clears the held focus.
     * These focus checks do not themselves retire the grant.
     * Runtime wiring must therefore observe auth-generation changes
     * independently of bare-uid deduplication and obtain a valid grant for the current identity
     * before it supplies a new `Access` fence; `AuthAccessBinder` alone does not guarantee that.
     *
     * This is also not a global identity monitor: a timer or a command result can run before any
     * guarded data input observes the loss. A command's answer is read against it at application
     * (L-4c, [admitsAnswer]). It does not validate live access revocation or authorize deferred
     * callbacks — the refusal hand-over carries its connection's fence for the consumer to check, and
     * nothing here checks it. Those, and generation-aware grant recovery, remain prerequisites for
     * runtime wiring.
     */
    private val liveIdentity: () -> AuthIdentityFence?,
    /**
     * HTTP evidence observed before grant filtering, including identity-change failures.
     * Called only when at least one evidence field exists.
     *
     * Synchronous and non-throwing. The attached sink owns retry-floor recording;
     * [onBootstrapUndelivered] may later receive the same `Refused` outcome for its
     * owner-bound handling, but must not apply that response's retry floor again.
     * Runtime wiring must attach a floor owner before requests are enabled, and the
     * default below is only honest while nothing is wired.
     */
    private val onBootstrapHttpEvidence: (statusCode: Int?, retryAfter: String?) -> Unit =
        { _, _ -> },
    /**
     * The earliest instant, on [clock]'s timeline, a bootstrap may start (L-4f). Synchronous and non-throwing.
     *
     * Read, never written: the retry floor is recorded by whoever [onBootstrapHttpEvidence] hands the server's evidence to, and a
     * grant change does not reset it. Read before every logical call and again when a wait ends. It cannot space the sends of a
     * call that has already started and is waiting for its token, nor a replay inside the transport. The default is only honest
     * while nothing is wired.
     */
    private val bootstrapNotBeforeMillis: () -> Long = { 0L },
    /** The least time between logical calls after the shown tab's first batch; see [TopicBootstrapOrder.ISSUE_GAP]. */
    private val bootstrapIssueGap: Duration = TopicBootstrapOrder.ISSUE_GAP,
    /**
     * Refusals, handed over as they arrive rather than when the command finishes, with the fence
     * of the connection that was refused.
     *
     * That fence is the one the connection was opened under, not whatever is current when this
     * runs: a `premium_required` refusal ends the connection **before** this is called, and a
     * consumer has to be able to tell a refusal for the grant it still holds from a late one.
     * Carrying it is all this does — whether the refusal still applies is the consumer's
     * decision. The acknowledgement was admitted for application before its store writes and the
     * latch (L-4c); this call does not validate them again.
     */
    private val onRejected: (owner: TopicSessionFence, rejected: Map<String, TopicRejectionReason>) -> Unit =
        { _, _ -> },
    /**
     * Every acknowledgement admitted for application (L-4c), as it arrives — one refused at application is not handed over.
     *
     * Kept even though this slice uses only the refusals: the leases and the instant are what
     * S3k-2 renews against, and dropping them here would mean re-plumbing the seam that was the
     * point of handing an acknowledgement over early.
     *
     * Receiving one authorises nothing later. A consumer that acts on it afterwards goes through the session's own boundaries,
     * and a deferred protected side effect through [runIfStillOwned]; its attribution argument is added with that consumer (S3k-2).
     */
    private val onAcknowledgement: (TopicCommandAcknowledgement) -> Unit = {},
    /** A frame the decoder refused: its length and the exception's class name, and nothing else. */
    private val onUndecodable: (length: Int, failure: String) -> Unit = { _, _ -> },
    /**
     * The subscription state, whenever it changes.
     *
     * Sent from one place rather than paired with each write, and from the transitions a write can
     * be undone inside of — an expiry marks a topic degraded and then tears the connection down,
     * which puts it back to never-received in the same breath.
     */
    private val onTopicState: (TopicSubscriptionSnapshot) -> Unit = {},
    /**
     * A bootstrap answer that was **not** a snapshot, handed over with its evidence intact.
     *
     * This is a hand-off, not a recovery. Nothing here re-checks an entitlement, refreshes a
     * token or honours a retry floor — it carries the server's own answer out of the session so
     * that whoever owns those decisions can make them. Until something is attached, the effect of
     * every non-delivery is exactly what it was: nothing.
     *
     * **What each outcome is, and why this session has no seat for it.**
     *
     * | outcome | why it stops here |
     * |---|---|
     * | `Dormant` | endpoint-wide, and answered *before* authentication. The only named slot,
     *   `TopicRejectionReason.TOPICS_DISABLED`, is per-topic and reachable only through
     *   `applyAck` — writing it would assert an acknowledgement that never happened |
     * | `Unsupported` | GENERAL membership is the copied base; only the installed producer owns
     *   the current KRX bit. A store-only `setDesired(false, …)` cannot change that membership
     *   or stop [startBootstrap], and must not turn endpoint availability into a new policy |
     * | `Degraded` | `markDegraded` is reachable, but the value represents socket subscription
     *   delivery/lease state, including expiry, rather than REST endpoint availability |
     * | `TemporarilyUnavailable` | carries no retry input; this coordinator has no REST
     *   retry policy, and must not invent a floor from the socket protocol |
     * | `Refused` | an HTTP failure after the transport's conditional, at-most-once 401 replay.
     *   A first-response 403, 429 or 5xx also lands here. The preserved status and headers
     *   belong to the appropriate authentication, entitlement or retry owner |
     * | `Malformed` | a server contract violation. `onUndecodable` is the socket decoder's seam
     *   and takes a length and a class name, which is a different fact |
     * | `TimedOut` / `Unreachable` | the store's "gave up without a verdict" is keyed to a
     *   request ticket, and a ticket belongs to the socket's single control channel |
     *
     * **The attribution identifies who the outcome belongs to; it authorises nothing (L-4e E2a).**
     * This callback runs synchronously on the coordinator loop and must return promptly. The hand-over itself is control
     * flow, so a use that is no longer admitted does not stop it. A deferred protected side effect goes back through
     * [runIfStillOwned], which checks this session instance, its grant epoch and fence, both latches, the live identity
     * and the use's lifetime at the moment it runs.
     *
     * **Do not log the outcome whole.** `Unsupported` is a data class, so its default
     * `toString()` prints the server's supported-topic list — which, with a topic removed for
     * this user, *is* an entitlement. `Malformed`'s reason may contain body excerpts from decoder errors.
     */
    private val onBootstrapUndelivered:
        (attribution: TopicUseAttribution, topic: String, outcome: TopicSnapshotOutcome) -> Unit =
        { _, _, _ -> },
    desired: Set<String> = TopicCatalogue.DESIRED,
    /** Reads a display seed for a granted fence; null disables restore. */
    private val restoreSeed: (suspend (TopicSessionFence) -> TopicLastKnownRestore)? = null,
    /** Offers adopted live rates synchronously; the sink must return promptly. */
    private val offerLive: ((uid: String, userAccessEpoch: String, rates: TopicRates) -> Unit)? = null,
    /** Offers graph candidates before display merge; dormant until a consumer is explicitly attached. */
    private val graphSink: TopicGraphSink = DormantTopicGraphSink,
    /** UTC epoch milliseconds for graph continuity and loss facts, independent of monotonic deadlines. */
    private val wallClock: () -> Long = System::currentTimeMillis
) : TopicGrantSink {
    internal var krxAttemptBoundaryDecorator: ((KrxCommandAttemptBoundary) -> KrxCommandAttemptBoundary)? = null
    private val krxAccessSignals = AtomicLong(0L)
    private val krxPreparedSignals = mutableMapOf<String, Long>()
    private var stagedKrxBootstrapSignal = 0L
    private var krxReconciledSignal: Long? = null
    private var krxSessionCapabilityObserved = false
    private var consumedPermit: Long = 0L
    private var krxSession: KrxSessionStamp? = null
    private var krxEffectiveUse: KrxUseLifetime? = null
    private var krxPermitOwed: Long? = null
    private var krxPermitCommand: Pair<Long, Long>? = null
    private val krxLaddersStarted = mutableSetOf<Long>()
    private var krxBootstrapOwed: KrxBootstrapOwed? = null
    private var stagedKrxBootstrapRead: KrxSendAcquisition? = null
    private var krxLadderJob: Job? = null
    // Also completed when this grant's initial slot merges into an actual PERMIT issue or a WS receipt.
    private var krxInitialIssuedGrant: Long? = null
    private var krxWsReceipt: KrxCapture? = null
    private var krxSnapshotRevision = 0L
    private var nextKrxCapture = 0L
    private val krxRestIssues = mutableMapOf<Long, KrxRestIssue>()
    private val krxRetired = linkedMapOf<KrxSubscriptionRetirement, KrxRetirementRecord?>()
    internal val krxRetirementRecords: Map<KrxSubscriptionRetirement, KrxRetirementRecord?> get() = krxRetired.toMap()
    private val krxMemoryEvents = mutableListOf<KrxMemoryCleanupEvent>()
    internal val krxMemoryCleanupLog: List<KrxMemoryCleanupEvent> get() = krxMemoryEvents.toList()
    /** K1: one use and one snapshot provider compare equal, so a republication does not look like a new access. */
    private data class RowAccess(
        val use: KrxUseLifetime,
        val snapshot: () -> TopicAccessSnapshot
    ) : () -> Boolean {
        override fun invoke(): Boolean = snapshot().admitsKrxUse(use)
    }
    private var krxDisplayScope: KrxMemoryScope? = null
    private var krxLiveScope: KrxMemoryScope? = null
    // Canonical ACK provenance survives capture retirement and a session with no quotes.
    private var krxCanonicalScope: KrxMemoryScope? = null
    private var krxMemoryRevision: Long? = null
    private var krxMemoryUserEnd = 0L
    private var krxMemoryCapabilityEnd = 0L
    // Retirement and selected cleanup still name KRX after current membership has ended.
    private val krxTopic: String = TopicCatalogue.KRX_FUTURES

    private fun prepareKrxAttempt(live: Connection, commandId: Long, request: KrxAttemptScope): KrxCommandAttempt? {
        val stamp = request.read.session ?: return null
        if (!request.read.admitted || current(live.generation) !== live || live.controlOwner != commandId) return null
        // The installed producer already reconciled this exact admission at dispatch.
        if (!runtimeKrxDesiredEnabled) observeKrxRead(stamp, request.read.krxUse)
        val topics = request.topics.filterTo(linkedSetOf()) { !TopicCatalogue.carriesKrx(it) || request.read.krxUse != null }
        if (topics.isEmpty()) return null
        val hasKrx = topics.any(TopicCatalogue::carriesKrx)
        val attempt = KrxCommandAttempt(
            request.requestId, live.generation, commandId, grantEpoch, topics.toSet(), topics.toSet(),
            (request.watched intersect topics).toSet(), (request.manualTopics intersect topics).toSet(), request.source,
            live.lifetime, stamp, request.read.marker, request.read.krxUse,
            stamp.permitSeq.takeIf { hasKrx && request.source in setOf(KrxAttemptSource.FIRST, KrxAttemptSource.PERMIT) }
        )
        if (hasKrx) installKrxPending(live, attempt)
        return attempt
    }

    private fun checkKrxAttemptBeforeEncode(live: Connection, attempt: KrxCommandAttempt): KrxAttemptCheck {
        // Count received publication signals, including signals queued during onRequestStarted.
        // A publication after this comparison remains the N1-03 send window.
        val currentRevision = krxAccessSignals.get()
        if (krxPreparedSignals[attempt.requestId] != currentRevision) return KrxAttemptCheck.REPREPARE
        // The deliverer queues its pull. A snapshot may already have changed before that signal
        // reaches this session (N1-01/02); keep the WS metadata check for that gap.
        if (krxSendReader?.currentRevision() != attempt.stamp.revision) return KrxAttemptCheck.REPREPARE
        if (current(live.generation) !== live || attempt.grantEpoch != grantEpoch || live.controlOwner != attempt.commandId) {
            return KrxAttemptCheck.NOT_SENT
        }
        if (!enforceLiveIdentity(live.fence)) return KrxAttemptCheck.NOT_SENT
        if (!authority.admits(attempt.generalLifetime)) {
            post(SessionInput.AccessWithheldDue(live.generation))
            return KrxAttemptCheck.NOT_SENT
        }
        // FIRST's request scope was captured before its send read. A newly discovered KRX
        // must go through the existing reprepare loop, with its original GENERAL ownership.
        if (runtimeKrxDesiredEnabled && attempt.source == KrxAttemptSource.FIRST && attempt.topics != desired) {
            return KrxAttemptCheck.REPREPARE
        }
        if (live.leases.expiredAt(clock.nowMillis()).isNotEmpty()) {
            post(SessionInput.LeaseExpiryDue(live.generation))
            return KrxAttemptCheck.NOT_SENT
        }
        val manual = live.commands[attempt.commandId]?.manual
        if (manual != null && !manualAdmitted(live, manual.grantEpoch)) return KrxAttemptCheck.NOT_SENT
        return KrxAttemptCheck.READY
    }

    private fun onKrxAttemptSent(live: Connection, attempt: KrxCommandAttempt) {
        krxPreparedSignals.remove(attempt.requestId)
        attempt.consumePermit?.let { p ->
            consumedPermit = maxOf(consumedPermit, p)
            if (krxPermitOwed?.let { it <= p } == true) krxPermitOwed = null
        }
        markKrxPendingSent(live, attempt.requestId)
        supersedeKrxRetirements(live, attempt.requestId)
        if (attempt.consumePermit != null) {
            // capInv can refund a WS send, but never the automatic ladder already started for p.
            val receivedPermit = krxWsReceipt?.stamp?.permitSeq
            val wsSatisfied = runtimeKrxDesiredEnabled &&
                krxWsReceipt?.grantEpoch == grantEpoch && receivedPermit == attempt.consumePermit
            if (attempt.stamp.permitSeq !in krxLaddersStarted && !wsSatisfied) {
                val origin = if (!krxInitialSlotSatisfied()) KrxBootstrapOrigin.INITIAL_PLAN else KrxBootstrapOrigin.PERMIT
                krxBootstrapOwed = KrxBootstrapOwed(attempt.stamp.permitSeq, grantEpoch, origin, checkNotNull(attempt.krxUse))
            }
            post(SessionInput.KrxWake)
        }
    }

    private fun discardKrxAttempt(live: Connection, attempt: KrxCommandAttempt) {
        krxPreparedSignals.remove(attempt.requestId)
        val pending = live.krxPending ?: return
        if (pending.capture.requestId == attempt.requestId && !pending.sent) live.krxPending = null
    }

    /** Session-lifetime discovery latch; it grants no use and is never reset by reconnect or reapproval. */
    private fun observeKrxSessionCapability(capable: Boolean) {
        if (capable) krxSessionCapabilityObserved = true
    }

    /** Called only with metadata produced by the same publication as its effective use. */
    private fun observeKrxRead(stamp: KrxSessionStamp?, use: KrxUseLifetime?) {
        if (runtimeKrxDesiredEnabled) {
            syncRuntimeKrxDesired(stamp, use)
            return
        }
        if (stamp == null) return
        reconcileKrxSession(stamp, use != null)
        krxEffectiveUse = use
    }

    /** Only the ON producer enters here; metadata and use must belong to the same read. */
    private fun syncRuntimeKrxDesired(stamp: KrxSessionStamp?, use: KrxUseLifetime?) {
        if (!runtimeKrxDesiredEnabled) return
        if (stamp != null) {
            reconcileKrxSession(stamp, use != null)
        } else {
            retireKrxCapture(connection, KrxRetirementReason.CAPABILITY_WITHHELD)
            cancelKrxBootstraps()
            krxPermitCommand = null
        }
        krxEffectiveUse = use.takeIf { stamp != null }
        // Actual USER/CAP end selections only. AWAITING/HOLD may hide KRX while retaining its memory.
        // Original captures are retired and their jobs cancelled before selection and membership removal.
        reconcileKrxMemory()
        val include = stamp != null && use != null && access && fence != null &&
            fence != refusedFor && fence != identityLostFor
        if (include && krxTopic !in desired) {
            desired = baseDesired + krxTopic
            store.setDesired(true, krxTopic)
            // Before FIRST succeeds, a newly visible KRX can still fill this grant's initial REST slot.
            // After FIRST, only the successful PERMIT lane creates the automatic obligation.
            if (fannedOutForGrant == grantEpoch && connection?.firstSubscribeSent != true) {
                unissuedBootstraps += krxTopic
            }
        } else if (!include) {
            krxBootstrapOwed = null
            unissuedBootstraps.remove(krxTopic)
            requestedBootstraps.remove(krxTopic)
            if (krxTopic in desired) {
                desired = baseDesired
                store.setDesired(false, krxTopic)
            }
        }
    }

    private fun reconcileKrxSession(stamp: KrxSessionStamp, effective: Boolean) {
        val previous = krxSession
        val invalidated = previous != null && previous.capabilityInvalidations != stamp.capabilityInvalidations
        krxSession = stamp
        if (!effective || invalidated) {
            consumedPermit = minOf(consumedPermit, stamp.permitSeq - 1L)
            retireKrxCapture(connection, KrxRetirementReason.CAPABILITY_WITHHELD)
            cancelKrxBootstraps()
            krxPermitCommand = null
        }
        if (consumedPermit < stamp.permitSeq) krxPermitOwed = stamp.permitSeq
    }

    private fun reevaluateKrxPermit() {
        val stamp = krxSession ?: return
        val use = krxEffectiveUse ?: return
        val live = connection ?: return
        val topic = krxTopic
        if (topic !in desired) return
        if (!live.opened || !live.firstSubscribeStarted || live.ended || !sessionWanted()) return
        // Until a physical FIRST succeeds, that command (or its credential recovery) owns
        // the initial scope. A PERMIT must not take its lane after credential preparation fails.
        if (runtimeKrxDesiredEnabled && !live.firstSubscribeSent) return
        if (live.controlOwner != null || live.krxPending != null || store.snapshot.authResolution == TopicAuthResolution.FAILED) return
        if (live.renewalDeferred || live.revalidationDeferred || live.recoveryReopenDeferred || live.manualPending.isNotEmpty()) {
            post(SessionInput.ControlLaneFree(live.generation))
            return
        }
        if (consumedPermit >= stamp.permitSeq && krxPermitOwed != stamp.permitSeq) return
        val key = stamp.permitSeq to stamp.capabilityInvalidations
        if (krxPermitCommand == key || !enforceLiveIdentity(live.fence) || krxSendReader?.admitsKrx(use) != true) return
        if (enforceLeaseExpiry(live)) return
        krxPermitCommand = key
        startCommand(live, TopicCommandPurpose.LEASE_RENEWAL, krxSource = KrxAttemptSource.PERMIT) { setOf(topic) }
    }

    private data class KrxCapture(
        val order: Long,
        val connectionGeneration: Long,
        val commandId: Long,
        val requestId: String,
        val grantEpoch: Long,
        val stamp: KrxSessionStamp,
        val use: KrxUseLifetime,
        /** The original this capture was prepared for. It is known with or without a graph to stamp it. */
        val original: KrxMemoryScope,
        val graphStamp: KrxGraphStamp?
    )
    private class KrxPending(val capture: KrxCapture, var sent: Boolean = false, var masked: Boolean = false)
    private enum class KrxBootstrapOrigin { INITIAL_PLAN, PERMIT, EXPLICIT }
    private data class KrxBootstrapOwed(
        val permit: Long,
        val grantEpoch: Long,
        val origin: KrxBootstrapOrigin,
        val use: KrxUseLifetime
    )
    private data class KrxRestIssue(
        val requestId: Long,
        val grantEpoch: Long,
        val topic: String,
        val owner: TopicSessionFence,
        val stamp: KrxSessionStamp,
        val marker: KrxSendMarker,
        val use: KrxUseLifetime,
        val origin: KrxBootstrapOrigin,
        val issuedAtMillis: Long,
        val graphStamp: KrxGraphStamp?
    )
    private sealed interface KrxBootstrapPreparation {
        data class Ready(val issue: KrxRestIssue) : KrxBootstrapPreparation
        data object AlreadyStarted : KrxBootstrapPreparation
        data object SatisfiedByWs : KrxBootstrapPreparation
        data object Reprepare : KrxBootstrapPreparation
        data object Blocked : KrxBootstrapPreparation
    }
    private enum class KrxRetirementReason {
        CONTEXT_ENDED, CAPABILITY_WITHHELD, CAPTURE_INVALIDATED,
        CONNECTION_ENDED, ACK_REJECTED, ATTEMPT_ENDED, LEASE_EXPIRED
    }

    /** Captured before either pointer is cleared; promotion and end have intentional pointer gaps. */
    private data class KrxRetirementContext(
        val live: Connection,
        val ownsRegistry: Boolean,
        val ending: Boolean,
        val replacementRequestId: String?
    )

    private fun krxRetirementContext(
        live: Connection, capture: KrxCapture, leaseId: String?,
        replacement: KrxCapture? = null, ending: Boolean = false
    ): KrxRetirementContext {
        fun newer(candidate: KrxCapture?): KrxCapture? = candidate?.takeIf {
            it.order > capture.order && krxSendReader?.admitsKrx(it.use) == true
        }
        val successor = newer(replacement) ?: newer(live.krxPending?.takeIf { !it.masked }?.capture)
            ?: newer(live.krxActive)
        return KrxRetirementContext(live,
            ownsRegistry = successor == null && live.krxActive === capture && leaseId != null &&
                live.krxLeases.held[krxTopic]?.leaseId == leaseId,
            ending = ending, replacementRequestId = successor?.requestId)
    }

    private fun installKrxPending(live: Connection, attempt: KrxCommandAttempt) {
        val original = krxMemoryScope(live.fence, checkNotNull(attempt.krxUse), attempt.stamp)
        val replacement = KrxCapture(++nextKrxCapture, live.generation, attempt.commandId, attempt.requestId,
            attempt.grantEpoch, attempt.stamp, checkNotNull(attempt.krxUse), original, krxGraphIngress.capture(original))
        live.krxPending?.let { old ->
            check(old.capture.commandId == attempt.commandId) { "one KRX pending request per connection" }
            retireKrxPending(live, old, replacement = replacement)
        }
        live.krxPending = KrxPending(replacement)
        // Prepare already knows this original, even if the pending pointer is cleared before ACK.
        rememberKrxGraphSource(replacement.graphStamp, live.fence, replacement.grantEpoch, replacement.use.lifetime)
    }

    private fun markKrxPendingSent(live: Connection, requestId: String) {
        live.krxPending?.takeIf { it.capture.requestId == requestId }?.sent = true
    }

    private fun validKrxCapture(live: Connection, capture: KrxCapture): Boolean =
        current(live.generation) === live && capture.connectionGeneration == live.generation && capture.grantEpoch == grantEpoch &&
            fence == live.fence && capture.use.lifetime == live.lifetime && krxTopic in desired &&
            enforceLiveIdentity(live.fence) && krxSendReader?.admitsKrx(capture.use) == true

    private fun promoteKrxCapture(live: Connection, commandId: Long, requestId: String, accepted: Boolean) {
        val pending = live.krxPending?.takeIf { it.capture.commandId == commandId && it.capture.requestId == requestId } ?: return
        val promote = accepted && pending.sent && !pending.masked && validKrxCapture(live, pending.capture)
        // Reserve K2 while pending is still present. retireKrxActive captures this reservation before clearing K1.
        val old = live.krxActive
        val context = old?.let {
            krxRetirementContext(live, it, live.krxLeases.held[krxTopic]?.leaseId,
                replacement = pending.capture.takeIf { promote })
        }
        val pendingContext = krxRetirementContext(live, pending.capture, null)
        live.krxPending = null
        if (promote) {
            retireKrxActive(live, context)
            live.krxActive = pending.capture
            live.krxLeaseMasked = false
            supersedeKrxRetirements(live, pending.capture.requestId)
        } else {
            retireKrxPending(live, pending, prepared = pendingContext)
            if (!accepted) retireKrxActive(live)
        }
    }

    private fun retireKrxPending(
        live: Connection, pending: KrxPending, replacement: KrxCapture? = null, ending: Boolean = false,
        prepared: KrxRetirementContext? = null
    ) {
        val context = prepared ?: krxRetirementContext(live, pending.capture, null, replacement, ending)
        pending.masked = true
        if (pending.sent) requestKrxRetirement(pending.capture, null, context)
    }

    private fun requestKrxRetirement(capture: KrxCapture, leaseId: String?, context: KrxRetirementContext) {
        val request = KrxSubscriptionRetirement(capture.connectionGeneration, capture.requestId, leaseId)
        if (krxRetired.containsKey(request)) return
        krxRetired[request] = null
        retireKrxSubscription(request, context)
    }

    private fun retireKrxActive(live: Connection, prepared: KrxRetirementContext? = null, ending: Boolean = false) {
        val active = live.krxActive ?: return
        val lease = live.krxLeases.held[krxTopic]?.leaseId
        val context = prepared ?: krxRetirementContext(live, active, lease, ending = ending)
        live.krxActive = null
        live.krxLeaseMasked = true
        live.krxExpiryTimer?.cancel()
        live.krxRenewalTimer?.cancel()
        live.krxRenewalScope = emptySet()
        live.renewalScope = live.renewalScope.filterNotTo(linkedSetOf(), TopicCatalogue::carriesKrx)
        requestKrxRetirement(active, lease, context)
    }

    private fun retireKrxCapture(live: Connection?, reason: KrxRetirementReason) {
        live ?: return
        val ending = reason == KrxRetirementReason.CONNECTION_ENDED || reason == KrxRetirementReason.CONTEXT_ENDED
        // Ending intent is fixed before pending/active are changed, including end's !live.ended window.
        val activeContext = live.krxActive?.let {
            krxRetirementContext(live, it, live.krxLeases.held[krxTopic]?.leaseId, ending = ending)
        }
        live.krxPending?.let { pending ->
            retireKrxPending(live, pending, ending = ending)
            // A KRX-only permit relinquishes its lane; mixed commands retain their GENERAL ACK obligation.
            val owner = pending.capture.commandId
            val running = live.commands[owner]
            if (running?.krxSource == KrxAttemptSource.PERMIT) {
                running.job?.cancel()
                live.krxPending = null
                releaseControlLane(live, owner)
            }
        }
        retireKrxActive(live, activeContext, ending)
        if (ending) live.krxPending = null
    }

    private fun supersedeKrxRetirements(live: Connection, requestId: String) {
        if (krxSession == null || live.krxPending?.capture?.requestId != requestId && live.krxActive?.requestId != requestId) return
        krxRetired.entries.forEach { entry ->
            val record = entry.value
            if (entry.key.connectionGeneration == live.generation && entry.key.requestId != requestId &&
                record?.disposition == KrxRetirementDisposition.OPEN_CONNECTION_BOUND) {
                entry.setValue(record.copy(disposition = KrxRetirementDisposition.SUPERSEDED_BY_NEW_CAPTURE))
            }
        }
    }

    private fun endKrxRetirements(live: Connection) {
        krxRetired.entries.forEach { entry ->
            val record = entry.value
            if (entry.key.connectionGeneration == live.generation && record != null) {
                entry.setValue(record.copy(disposition = KrxRetirementDisposition.LOCAL_CONNECTION_ENDED))
            }
        }
    }

    private fun completeKrxRetirementOnLoop(tuple: KrxSubscriptionRetirement, context: KrxRetirementContext) {
        val live = context.live
        val local = if (context.ownsRegistry) {
            live.krxLeases.clear()
            KrxRetirementLocal.CLEARED_OLD
        } else KrxRetirementLocal.NO_OWNED_LOCAL
        val closed = context.ending || live.ended || !live.opened || current(tuple.connectionGeneration) !== live
        val newer = context.replacementRequestId != null
        val disposition = when {
            context.ending || live.ended -> KrxRetirementDisposition.LOCAL_CONNECTION_ENDED
            newer -> KrxRetirementDisposition.SUPERSEDED_BY_NEW_CAPTURE
            else -> KrxRetirementDisposition.OPEN_CONNECTION_BOUND
        }
        val wire = when {
            closed -> KrxRetirementWire.SKIPPED_CLOSED
            newer -> KrxRetirementWire.SKIPPED_NEWER_CAPTURE
            else -> {
                val request = TopicSubscribeRequest.unsubscribe(newRequestId(), listOf(krxTopic))
                try {
                    if (live.transport.send(encode(request))) KrxRetirementWire.ACCEPTED_UNCONFIRMED else KrxRetirementWire.FAILED_FALSE
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    KrxRetirementWire.FAILED_EXCEPTION
                }
            }
        }
        // Immutable result: neither a queue acceptance nor local end claims a server removal ACK.
        krxRetired[tuple] = KrxRetirementRecord(local, wire, disposition)
    }

    /** Filters the whole-connection ACK before CMD writes confirmed state. Refusals keep their original marker. */
    private fun admitKrxAcknowledgement(
        live: Connection, commandId: Long, requestId: String, active: Set<String>, leases: List<TopicLease>, sent: Set<String>
    ): Set<String> {
        if (krxSession == null) return active
        val topic = krxTopic
        if (topic !in desired) return active - topic
        val ownPending = live.krxPending?.capture?.let { it.commandId == commandId && it.requestId == requestId } == true
        if (ownPending) promoteKrxCapture(live, commandId, requestId, topic in active && topic in sent)
        val capture = live.krxActive
        // A GENERAL/old command's whole-connection restatement does not own K2's KRX registry.
        // It can neither re-install an old lease nor remove a newer one during its ACK wait.
        if (!ownPending && capture != null && validKrxCapture(live, capture) && !live.krxLeaseMasked &&
            topic in live.krxLeases.held) {
            return active + topic
        }
        val permitted = capture != null && validKrxCapture(live, capture) && topic in active
        if (!permitted) {
            retireKrxActive(live)
            return active - topic
        }
        val inputs = leases.filter { it.topic == topic }.map { TopicLeaseInput(it.topic, it.leaseId, it.durationSeconds) }
        val update = live.krxLeases.apply(clock.nowMillis(), inputs, leaseJitter())
        live.krxLeaseMasked = false
        live.krxRenewalScope = update.renewalScope
        live.krxExpiryTimer?.cancel()
        live.krxExpiryTimer = live.krxLeases.earliestExpiryMillis()?.let { deadline ->
            after((deadline - clock.nowMillis()).coerceAtLeast(0).milliseconds) { post(SessionInput.KrxLeaseExpired(live.generation)) }
        }
        live.krxRenewalTimer?.cancel()
        live.krxRenewalTimer = update.renewAfter?.let { wait -> after(wait) { post(SessionInput.RenewalDue(live.generation)) } }
        if (inputs.isEmpty() || live.krxLeases.expiredAt(clock.nowMillis()).isNotEmpty()) {
            retireKrxActive(live)
            return active - topic
        }
        return active
    }

    private fun acceptsKrx(live: Connection, capture: KrxCapture): Boolean {
        val topic = krxTopic
        if (!accepts(live, topic) || live.krxActive !== capture || !validKrxCapture(live, capture) || live.krxLeaseMasked) return false
        if (live.krxLeases.expiredAt(clock.nowMillis()).isNotEmpty()) {
            retireKrxCapture(live, KrxRetirementReason.LEASE_EXPIRED)
            return false
        }
        return topic in live.krxLeases.held
    }

    private fun krxQuotes(frame: DecodedTopicFrame.Krx): List<TopicQuote> =
        frame.value.data.allEntries.filter { it.source == "krx" && it.asset == "usd-krw-futures" }.mapNotNull { it.toQuote() }

    private fun receiveKrx(live: Connection, frame: DecodedTopicFrame.Krx) {
        val capture = live.krxActive ?: return
        if (!acceptsKrx(live, capture)) return
        val quotes = krxQuotes(frame)
        if (quotes.isEmpty()) return
        offerKrxGraphObservations(frame.value.topic, TopicGraphPath.WS,
            TopicUseAttribution(sessionKey, live.fence, capture.grantEpoch, capture.use.lifetime),
            live.generation, frame.value.data.allEntries, capture.graphStamp)
        adoptKrxQuotes(quotes, krxMemoryScope(live.fence, capture.use, capture.stamp))
        store.recordFrame(frame.value.topic)
        if (runtimeKrxDesiredEnabled) krxWsReceipt = capture
        krxSnapshotRevision++
        cancelKrxBootstraps()
        recordDelivery(TopicSilenceEvidence.OTHER, clock.nowMillis())
        resolveCachedRefresh(capture.use.lifetime)
    }

    private fun krxInitialSlotSatisfied(): Boolean =
        krxInitialIssuedGrant == grantEpoch ||
            (runtimeKrxDesiredEnabled && krxWsReceipt?.grantEpoch == grantEpoch)

    private fun issueKrxBootstrap(topic: String, origin: KrxBootstrapOrigin, startsLadder: Boolean): KrxBootstrapPreparation {
        val prepared = stagedKrxBootstrapRead
        val signal = if (prepared != null) stagedKrxBootstrapSignal else krxAccessSignals.get()
        stagedKrxBootstrapRead = null
        val owner = fence ?: return KrxBootstrapPreparation.Blocked
        val read = prepared ?: krxSendReader?.acquireWithKrx(owner) ?: return KrxBootstrapPreparation.Blocked
        // Staged reads were reconciled by the pump; retries acquire and reconcile their own publication.
        if (prepared == null) {
            observeKrxSessionCapability(read.krxSessionCapable)
            observeKrxRead(read.session, read.krxUse)
        }
        val stamp = read.session ?: return KrxBootstrapPreparation.Blocked
        krxReconciledSignal = signal
        val use = read.krxUse ?: return KrxBootstrapPreparation.Blocked
        if (!sessionWanted() || topic !in desired || !enforceLiveIdentity(owner)) return KrxBootstrapPreparation.Blocked
        // A publication can precede the deliverer's queued signal, just as at WS beforeEncode.
        if (krxAccessSignals.get() != signal || krxSendReader?.currentRevision() != stamp.revision) {
            krxReconciledSignal = null
            post(SessionInput.AccessRevised)
            return KrxBootstrapPreparation.Reprepare
        }
        val permit = stamp.permitSeq
        if (startsLadder && origin != KrxBootstrapOrigin.EXPLICIT) {
            val receivedPermit = krxWsReceipt?.stamp?.permitSeq
            if (runtimeKrxDesiredEnabled && krxWsReceipt?.grantEpoch == grantEpoch && receivedPermit == permit) {
                krxInitialIssuedGrant = grantEpoch
                if (krxBootstrapOwed?.let { it.grantEpoch == grantEpoch && it.permit == permit } == true) {
                    krxBootstrapOwed = null
                }
                return KrxBootstrapPreparation.SatisfiedByWs
            }
            if (origin == KrxBootstrapOrigin.PERMIT && krxBootstrapOwed?.permit != permit) {
                return KrxBootstrapPreparation.Blocked
            }
            // Initial plans belong to grants; permit ladders belong to p across grants.
            val alreadyStarted = when (origin) {
                KrxBootstrapOrigin.INITIAL_PLAN -> krxInitialSlotSatisfied()
                KrxBootstrapOrigin.PERMIT -> permit in krxLaddersStarted
                KrxBootstrapOrigin.EXPLICIT -> false
            }
            if (krxBootstrapOwed?.let { it.grantEpoch == grantEpoch && it.permit <= permit } == true) {
                krxBootstrapOwed = null
            }
            if (alreadyStarted) return KrxBootstrapPreparation.AlreadyStarted
            krxLaddersStarted.add(permit)
            // Either automatic origin fills the one initial slot for this grant at this
            // logical issue. A later initial plan for the same p joins this issue.
            krxInitialIssuedGrant = grantEpoch
        }
        val issue = KrxRestIssue(++nextBootstrapRequestId, grantEpoch, topic, owner, stamp, read.marker, use,
            origin, clock.nowMillis(), krxGraphIngress.capture(krxMemoryScope(owner, use, stamp)))
        rememberKrxGraphSource(issue.graphStamp, issue.owner, issue.grantEpoch, issue.use.lifetime)
        // This is the logical issue boundary, after floor, pacing and revision admission.
        if (startsLadder && origin == KrxBootstrapOrigin.INITIAL_PLAN) {
            consumedPermit = maxOf(consumedPermit, permit)
            // Before any FIRST left this connection, the initial REST issue covers the initial
            // permit obligation. A newer permit after a physical FIRST still owes its WS send.
            if (connection?.firstSubscribeSent != true && krxPermitOwed?.let { it <= consumedPermit } == true) {
                krxPermitOwed = null
            }
        }
        return KrxBootstrapPreparation.Ready(issue)
    }

    private fun krxIssueContextAdmitted(issue: KrxRestIssue): Boolean =
        !stopped && issue.grantEpoch == grantEpoch && access && issue.topic in desired &&
            fence?.let { it != refusedFor && it != identityLostFor && liveIdentity() == it.identity } == true

    private fun krxIssueAdmitted(issue: KrxRestIssue): Boolean =
        krxIssueContextAdmitted(issue) && authority.admits(issue.use.lifetime) &&
            krxSendReader?.admitsKrx(issue.use) == true

    private fun cancelKrxBootstraps() {
        krxLadderJob?.cancel()
        krxLadderJob = null
        bootstrapsOut.values.filter { TopicCatalogue.carriesKrx(it.topic) }.forEach { it.job.cancel() }
    }

    private fun startKrxBootstrap(issue: KrxRestIssue) {
        val owner = fence?.identity ?: return
        val topic = issue.topic
        val epoch = issue.grantEpoch
        val job = scope.launch {
            var currentIssue = issue
            var answerQueued = false
            var ladder = TopicBootstrapRetryPolicy.start(owner, krxSnapshotRevision, clock.nowMillis())
            try {
                while (true) {
                    if (!krxIssueContextAdmitted(currentIssue)) return@launch
                    // beforeAttempt reserves a number and replaces dueMillis with now.
                    // Keep this retry's original due across preparation yields and waits.
                    val retryDueMillis = ladder.dueMillis
                    when (val go = TopicBootstrapRetryPolicy.beforeAttempt(ladder, clock.nowMillis(), liveIdentity(),
                        krxSnapshotRevision, bootstrapNotBeforeMillis())) {
                        is TopicBootstrapGo.Stop -> return@launch
                        is TopicBootstrapGo.NotYet -> {
                            clock.sleep((go.dueMillis - clock.nowMillis()).coerceAtLeast(0).milliseconds)
                            continue
                        }
                        is TopicBootstrapGo.Issue -> ladder = go.ladder
                    }
                    if (ladder.attempt > 1) {
                        while (true) {
                            if (!krxIssueContextAdmitted(currentIssue) || liveIdentity() != ladder.owner ||
                                krxSnapshotRevision != ladder.startRevision
                            ) return@launch
                            // A GENERAL Retry-After may raise the shared floor during yield
                            // or sleep. Recheck without reserving another policy attempt.
                            val retryNotBefore = maxOf(retryDueMillis, bootstrapNotBeforeMillis())
                            val now = clock.nowMillis()
                            if (now < retryNotBefore) {
                                clock.sleep((retryNotBefore - now).milliseconds)
                                continue
                            }
                            when (val preparation = issueKrxBootstrap(topic, issue.origin, startsLadder = false)) {
                                is KrxBootstrapPreparation.Ready -> {
                                    currentIssue = preparation.issue
                                    ladder = ladder.copy(issuedAtMillis = currentIssue.issuedAtMillis)
                                    break
                                }
                                KrxBootstrapPreparation.Reprepare -> yield()
                                else -> return@launch
                            }
                        }
                        if (!krxIssueContextAdmitted(currentIssue)) return@launch
                    }
                    val captured = currentIssue
                    krxRestIssues[captured.requestId] = captured
                    val outcome = try {
                        bootstrap(owner, topic) {
                            // A 401 replay asks about this exact issue's use, never a replacement use.
                            captured.grantEpoch == grantEpoch && liveIdentity() == owner &&
                                authority.admits(captured.use.lifetime) && krxSendReader?.admitsKrx(captured.use) == true
                        }
                    } catch (withheld: TopicUseWithheldException) {
                        handOverEvidence(withheld.exchanges, null, null)
                        return@launch
                    } catch (moved: AuthIdentityChangedException) {
                        handOverEvidence(moved.exchanges, moved.statusCode, moved.retryAfter)
                        return@launch
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    }
                    (outcome as? TopicSnapshotOutcome.Refused)?.failure?.let { failure ->
                        onBootstrapHttpEvidence(failure.statusCode, failure.retryAfter)
                    }
                    val next = TopicBootstrapRetryPolicy.afterAttempt(ladder, outcome, clock.nowMillis(), liveIdentity(),
                        krxSnapshotRevision, bootstrapNotBeforeMillis(), krxIssueAdmitted(captured), jitter())
                    when (next) {
                        is TopicBootstrapNext.Retry -> {
                            krxRestIssues.remove(captured.requestId)
                            ladder = next.ladder
                        }
                        else -> {
                            answerQueued = true
                            post(SessionInput.BootstrapAnswered(epoch, topic, outcome, captured.use.lifetime,
                                captured.marker, captured.requestId))
                            return@launch
                        }
                    }
                }
            } finally {
                if (!answerQueued) krxRestIssues.remove(currentIssue.requestId)
                post(SessionInput.BootstrapSettled(issue.requestId))
            }
        }
        krxLadderJob = job
        bootstrapsOut[issue.requestId] = BootstrapOut(epoch, topic, job)
    }

    private fun applyKrxBootstrap(issue: KrxRestIssue, frame: DecodedTopicFrame.Krx) {
        if (!krxIssueAdmitted(issue) || clock.nowMillis() - issue.issuedAtMillis >= TopicBootstrapRetryPolicy.ATTEMPT_BUDGET_MILLIS) return
        val quotes = krxQuotes(frame)
        if (quotes.isEmpty()) return
        offerKrxGraphObservations(frame.value.topic, TopicGraphPath.REST_BOOTSTRAP,
            TopicUseAttribution(sessionKey, issue.owner, issue.grantEpoch, issue.use.lifetime),
            null, frame.value.data.allEntries, issue.graphStamp)
        adoptKrxQuotes(quotes, krxMemoryScope(issue.owner, issue.use, issue.stamp))
        krxSnapshotRevision++
        recordDelivery(TopicSilenceEvidence.OTHER, clock.nowMillis())
        resolveCachedRefresh(issue.use.lifetime)
    }
    private fun krxMemoryScope(owner: TopicSessionFence, use: KrxUseLifetime, stamp: KrxSessionStamp) =
        KrxMemoryScope(owner, use, stamp.revision, krxMemoryUserEnd, krxMemoryCapabilityEnd)

    private fun adoptKrxQuotes(quotes: List<TopicQuote>, original: KrxMemoryScope) {
        val displayed = _rates.value
        val adoptedDisplay = displayed.merge(quotes)
        if (krxAttests(displayed, adoptedDisplay, quotes)) krxDisplayScope = original
        _rates.value = adoptedDisplay
        val heldLive = liveRates
        val adoptedLive = heldLive.merge(quotes)
        if (krxAttests(heldLive, adoptedLive, quotes)) krxLiveScope = original
        liveRates = adoptedLive
    }

    /**
     * A new KRX quote was adopted, or this admitted answer repeats the held one exactly (K1). The repeat re-attests the held value
     * under this answer's use: otherwise a close price kept through a HOLD stays scoped to the earlier use, and the row K1 gates on
     * that scope stays hidden until the next trade, because [TopicRates.merge] keeps the earlier of two equal instants.
     */
    private fun krxAttests(held: TopicRates, adopted: TopicRates, quotes: List<TopicQuote>): Boolean {
        val now = adopted.quotes[KRX_MEMORY_KEY]
        return now !== held.quotes[KRX_MEMORY_KEY] || now != null && now in quotes
    }

    private fun reconcileKrxMemory() {
        // Discovery alone can still be p=0. Before a positive stamp this session owns no typed KRX data.
        val stamp = krxSession ?: return
        if (!krxConsumerGuard(stamp.permitSeq)) return
        val snapshot = krxMemorySnapshot?.invoke() ?: return
        if (krxMemoryRevision == snapshot.revision) return
        purgeKrxGraphLossOnLoop(KrxGraphPurgePlan.forSnapshot(snapshot, KrxGraphCutoffSnapshot(0L, emptyMap())))
        val live = connection
        val capture = live?.krxActive
        val activeScope = if (live != null && capture != null) krxMemoryScope(live.fence, capture.use, capture.stamp) else null
        val scopes = listOfNotNull(krxDisplayScope, krxLiveScope, krxCanonicalScope, activeScope).toSet()
        val unknown = hasUnscopedKrxRates()
        val selections = krxMemorySelections(snapshot, scopes, krxMemoryUserEnd, krxMemoryCapabilityEnd, unknown)
        selections.forEach(::applyKrxMemoryCleanup)
        krxMemoryUserEnd = maxOf(krxMemoryUserEnd, snapshot.lastUserEnd?.sequence ?: 0L)
        krxMemoryCapabilityEnd = maxOf(krxMemoryCapabilityEnd, snapshot.lastCapabilityEnd?.sequence ?: 0L)
        krxMemoryRevision = snapshot.revision
    }

    private fun hasUnscopedKrxRates(): Boolean =
        KRX_MEMORY_KEY in _rates.value.quotes && krxDisplayScope == null ||
            KRX_MEMORY_KEY in liveRates.quotes && krxLiveScope == null

    private fun applyKrxMemoryCleanup(selection: KrxMemorySelection) {
        var cleaned = false
        if (krxDisplayScope != null && krxDisplayScope in selection.scopes) {
            val held = _rates.value
            _rates.value = held.copy(quotes = held.quotes - KRX_MEMORY_KEY)
            krxDisplayScope = null
            cleaned = true
        }
        if (krxLiveScope != null && krxLiveScope in selection.scopes) {
            liveRates = liveRates.copy(quotes = liveRates.quotes - KRX_MEMORY_KEY)
            krxLiveScope = null
            cleaned = true
        }
        if (krxCanonicalScope != null && krxCanonicalScope in selection.scopes) {
            // Only the selected ACK's canonical state is ours; old rates cannot expire K2's state.
            // expire preserves canonical rejection, desired, receive generation and the GENERAL ticket.
            val topic = krxTopic
            val state = store.snapshot.stateFor(topic)
            if (state.confirmed || state.desired && state.deliveryState != TopicDeliveryState.DEGRADED) {
                store.expire(setOf(topic))
                cleaned = true
            }
            krxCanonicalScope = null
        }
        val result = when {
            selection.unresolved -> KrxMemoryCleanupResult.UNRESOLVED_SCOPE
            cleaned -> KrxMemoryCleanupResult.SESSION_MEMORY_CLEANED
            else -> KrxMemoryCleanupResult.NOTHING_SELECTED
        }
        krxMemoryEvents += KrxMemoryCleanupEvent(selection.cause, result)
    }

    private fun cleanupKrxUnavailable(live: Connection, acknowledged: KrxMemoryScope?) {
        if (krxSession == null || acknowledged == null || current(live.generation) !== live) return
        // The request's original scope, not the latest access snapshot or whichever capture happens to be active.
        val candidates = listOfNotNull(krxDisplayScope, krxLiveScope, krxCanonicalScope, acknowledged)
        val unresolved = hasUnscopedKrxRates() || candidates.any {
            it.owner.identity.uid.isBlank() || it.owner.userAccessEpoch.isNullOrBlank() ||
                it.use.krxCapabilityEpoch.isNullOrBlank()
        }
        fun sameNamespace(scope: KrxMemoryScope): Boolean =
            scope.owner.identity.uid.isNotBlank() && scope.owner.identity == acknowledged.owner.identity &&
                !scope.owner.userAccessEpoch.isNullOrBlank() && scope.owner.userAccessEpoch == acknowledged.owner.userAccessEpoch &&
                !scope.use.krxCapabilityEpoch.isNullOrBlank() && scope.use.krxCapabilityEpoch == acknowledged.use.krxCapabilityEpoch
        val selected = candidates.filterTo(linkedSetOf(), ::sameNamespace)
        applyKrxMemoryCleanup(KrxMemorySelection(KrxMemoryCause.TOPIC_UNAVAILABLE, selected, unresolved))
    }

    // SESSION is a selection marker; custom/NONE callbacks retain their original tuple-only meaning.
    private var krxRetirer: KrxSubscriptionRetirer = KrxSubscriptionRetirer.NONE
    private var krxMemorySnapshot: (() -> TopicAccessSnapshot)? = null
    private var krxGraphIngress: KrxGraphIngress = KrxGraphIngress.NONE
    private fun retireKrxSubscription(retirement: KrxSubscriptionRetirement, context: KrxRetirementContext) {
        if (krxRetirer === KrxSubscriptionRetirer.SESSION) completeKrxRetirementOnLoop(retirement, context)
        else krxRetirer.retire(retirement)
    }

    /** Immutable input copy; only an installed runtime producer can change the current KRX bit. */
    private val baseDesired: Set<String> = desired.toSet()
    private var desired: Set<String> = baseDesired
    private var krxDesiredSwitch: KrxContestSwitch? = null
    private val runtimeKrxDesiredEnabled: Boolean get() = krxDesiredSwitch?.enabled == true

    /** Installation is inert, including OFF: no snapshot, request, or coroutine is started here. */
    internal fun installKrxDesiredProducer(switch: KrxContestSwitch) {
        check(loop == null && !stopped) { "install KRX desired producer before start" }
        require(baseDesired == TopicCatalogue.DESIRED) { "runtime KRX producer requires the exact GENERAL base" }
        check(krxDesiredSwitch == null || krxDesiredSwitch === switch) { "KRX desired switch already installed" }
        krxDesiredSwitch = switch
    }

    /** This instance, as the attributions it hands out name it: another session's grant epoch can be the same number. */
    private val sessionKey = Any()

    /**
     * The KRX send read and the refusal channel that carries a send marker (S6-2b-1b design r5 §3, OD-B06 (a), D-8). Both types are
     * internal, so the public constructor cannot name them: only the internal one sets these, and they stay null otherwise.
     */
    private var krxSendReader: KrxSendReadAuthority? = null
    private var onRejectedWithMarker: ((TopicSessionFence, Map<String, TopicRejectionReason>, KrxSendMarker?) -> Unit)? = null

    /**
     * The public constructor with the KRX send read and the marker refusal channel added (S6-2b-1b design r5 §3, OD-B06 (a)).
     *
     * Every other parameter, its order and its default are the public constructor's, documented there. [krxSendReader] is required
     * (no default), so a call that does not name it always resolves to the public constructor; [onRejectedWithMarker] defaults to null,
     * the absent channel of D-8. A null [krxSendReader] is the reader-less session of E-07/E-35, the same as one built by the public
     * constructor: a KRX attempt reads `authority` alone and captures no marker. Reader and channel are separate: with a channel and no
     * reader, a WebSocket refusal still goes to the channel with marker = null, and a REST Unsupported is not handed to the issuer.
     * The additional internal krxRetirer dependency defaults to NONE; runtime selects SESSION for private synchronous retirement.
     */
    internal constructor(
        scope: CoroutineScope,
        clock: TopicCommandClock,
        connect: (generation: Long) -> TopicTransport,
        credentials: TopicCommandCredentials,
        orders: AccessOrderSequence,
        authority: TopicUseAuthority,
        bootstrap: suspend (owner: AuthIdentityFence, topic: String, useAdmitted: () -> Boolean) -> TopicSnapshotOutcome,
        store: TopicSubscriptionStateStore,
        encode: (TopicSubscribeRequest) -> String,
        newRequestId: () -> String,
        jitter: () -> Double,
        liveIdentity: () -> AuthIdentityFence?,
        onBootstrapHttpEvidence: (statusCode: Int?, retryAfter: String?) -> Unit = { _, _ -> },
        bootstrapNotBeforeMillis: () -> Long = { 0L },
        bootstrapIssueGap: Duration = TopicBootstrapOrder.ISSUE_GAP,
        onRejected: (owner: TopicSessionFence, rejected: Map<String, TopicRejectionReason>) -> Unit = { _, _ -> },
        onAcknowledgement: (TopicCommandAcknowledgement) -> Unit = {},
        onUndecodable: (length: Int, failure: String) -> Unit = { _, _ -> },
        onTopicState: (TopicSubscriptionSnapshot) -> Unit = {},
        onBootstrapUndelivered: (attribution: TopicUseAttribution, topic: String, outcome: TopicSnapshotOutcome) -> Unit =
            { _, _, _ -> },
        desired: Set<String> = TopicCatalogue.DESIRED,
        restoreSeed: (suspend (TopicSessionFence) -> TopicLastKnownRestore)? = null,
        offerLive: ((uid: String, userAccessEpoch: String, rates: TopicRates) -> Unit)? = null,
        graphSink: TopicGraphSink = DormantTopicGraphSink,
        wallClock: () -> Long = System::currentTimeMillis,
        krxSendReader: KrxSendReadAuthority?,
        onRejectedWithMarker: ((TopicSessionFence, Map<String, TopicRejectionReason>, KrxSendMarker?) -> Unit)? = null,
        krxRetirer: KrxSubscriptionRetirer = KrxSubscriptionRetirer.NONE,
        krxMemorySnapshot: (() -> TopicAccessSnapshot)? = null,
        krxGraphIngress: KrxGraphIngress = KrxGraphIngress.NONE
    ) : this(
        scope = scope,
        clock = clock,
        connect = connect,
        credentials = credentials,
        orders = orders,
        authority = authority,
        bootstrap = bootstrap,
        store = store,
        encode = encode,
        newRequestId = newRequestId,
        jitter = jitter,
        liveIdentity = liveIdentity,
        onBootstrapHttpEvidence = onBootstrapHttpEvidence,
        bootstrapNotBeforeMillis = bootstrapNotBeforeMillis,
        bootstrapIssueGap = bootstrapIssueGap,
        onRejected = onRejected,
        onAcknowledgement = onAcknowledgement,
        onUndecodable = onUndecodable,
        onTopicState = onTopicState,
        onBootstrapUndelivered = onBootstrapUndelivered,
        desired = desired,
        restoreSeed = restoreSeed,
        offerLive = offerLive,
        graphSink = graphSink,
        wallClock = wallClock
    ) {
        this.krxSendReader = krxSendReader
        this.onRejectedWithMarker = onRejectedWithMarker
        this.krxRetirer = krxRetirer
        this.krxMemorySnapshot = krxMemorySnapshot
        this.krxGraphIngress = krxGraphIngress
    }

    private class Connection(
        val generation: Long,
        val transport: TopicTransport,
        /** The grant this socket was opened for. Nothing is sent under any other. */
        val fence: TopicSessionFence,
        /** The use this socket was opened under (L-4e E2a). Every send and application on it asks whether it is still admitted. */
        val lifetime: TopicUseLifetime,
        /** Whether this was the session's first attempt at a socket, which subscribes at once. */
        val firstAttempt: Boolean,
        /** The graph authority captured when this socket's attempt started; never rebound to a later use. */
        val graphAuthority: TopicGraphAuthority?
    ) {
        var opened = false
        var ended = false
        var firstSubscribeStarted = false
        var firstSubscribeSent = false
        var krxPending: KrxPending? = null
        var krxActive: KrxCapture? = null
        val krxLeases = TopicLeaseRegistry()
        var krxLeaseMasked = true
        var krxRenewalScope: Set<String> = emptySet()
        var krxExpiryTimer: Job? = null
        var krxRenewalTimer: Job? = null
        /** Only a proving ACK clears a recorded authentication failure on this connection. */
        var graphAuthFailurePending = false
        var pongAnswered = false
        val timers = mutableListOf<Job>()

        /**
         * Every command running on this socket, by id.
         *
         * More than one, because a lease with no more than the renewal's lead time left on it is
         * due the moment it is acknowledged — while the first delivery is still waiting out its
         * forty-five seconds. (A `duration 0` is not that case: the server has declared that one
         * finished, and the expiry takes the connection.) Their answers are told apart by
         * `request_id`, which the commands check themselves.
         */
        val commands = linkedMapOf<Long, RunningCommand>()

        /** This connection's leases. Per connection, so ending one forgets them all. */
        val leases = TopicLeaseRegistry()

        /** What the next renewal should ask for, as of the last acknowledgement. */
        var renewalScope: Set<String> = emptySet()

        /**
         * The command holding the request channel, if any.
         *
         * The store keeps **one** open request — [TopicSubscriptionStateStore.beginRequest] hands
         * its ticket to the newest caller, and `applyAck` has no ticket guard at all — so a second
         * command sending while one is unanswered writes over the first one's verdict. Held from
         * registration, because the token wait and the retry cooldowns are inside the command.
         */
        var controlOwner: Long? = null

        /**
         * The revalidation whose result may still be applied.
         *
         * "Is one in progress" is not "is this the one that asked": a question answered by data
         * lets a second episode begin, and the first one's result arrives after it. Found by
         * review.
         */
        var revalidationOwner: Long? = null

        /** A renewal that stood aside for [controlOwner], resumed when it lets go. */
        var renewalDeferred = false

        /** An automatic question owing a lane wake; a held question awaiting authentication keeps this false. */
        var revalidationDeferred = false

        /** An actual D14 question not yet registered; FAILED waits for a proving ACK, without blocking recovery. */
        var heldSilenceQuestion: HeldSilenceQuestion? = null

        /** Unregistered manual intent; the registered command's targets never grow. */
        val manualPending = linkedSetOf<String>()

        /** Delivery result and abort ownership, independent of a topic's current delivery state. */
        val manualOwners = mutableMapOf<String, Long>()

        /**
         * The commands on this socket that ended on authentication and still owe something a credential recovery may reopen,
         * by command id (L-4e E6b). Each obligation is in at most one place: a record here or a running command. A command
         * that takes one over empties it here, and a record owing nothing is dropped.
         */
        val authEnded = linkedMapOf<Long, AuthEndedRecord>()

        /** The newest recovery for this socket's identity, kept until it reopens something or a newer one replaces it. */
        var recoveryCandidate: AuthCredentialRecovery? = null

        /** A reopen that stood aside for [controlOwner]. It carries no permission: every condition is asked again when it runs. */
        var recoveryReopenDeferred = false

        var renewalTimer: Job? = null
        var expiryTimer: Job? = null

        /** Both absolute, on the injected clock, so a wait that overslept is still late. */
        var connectDueAtMillis = 0L
        var pongDueAtMillis: Long? = null
    }

    private class HeldSilenceQuestion(
        val windowMillis: Long,
        var awaitingAuthenticationAck: Boolean
    )

    private class RunningCommand(
        val command: TopicSubscribeCommand,
        val purpose: TopicCommandPurpose,
        /**
         * Tether's receive generation read at this command's registration, when it carries a revalidation (L-4e E6b). The
         * command judges its question against this same number, and an authentication ending records it.
         */
        val revalidationEntry: Long?,
        val manual: ManualRetryContext? = null,
        val krxSource: KrxAttemptSource
    ) {
        var job: Job? = null

        /**
         * What this command takes over at registration (L-4e E6b §4), and still owes if it ends on authentication: that ending comes
         * before any acknowledgement of its own, and no other command's acknowledgement is applied while it holds the lane.
         */
        val takesFirstDelivery: Boolean get() = purpose == TopicCommandPurpose.FIRST_DELIVERY
        val takesRenewal: Boolean get() = purpose == TopicCommandPurpose.LEASE_RENEWAL ||
            purpose == TopicCommandPurpose.LEASE_RENEWAL_WITH_REVALIDATION
    }

    /** Fixed at registration; a recovery keeps the original entries and builds fresh delivery restoration state. */
    private class ManualRetryContext(
        val grantEpoch: Long,
        val targets: Set<String>,
        val entryReceiveGeneration: Map<String, Long>,
        val previousDelivery: Map<String, TopicSubscriptionState>,
        val automaticAbort: Set<String>
    ) {
        var awaitingAcknowledgement = true
    }

    private class AuthEndedManual(
        val grantEpoch: Long,
        val targets: MutableSet<String>,
        val entryReceiveGeneration: Map<String, Long>
    )

    /**
     * What an authentication ending left owed on its connection (L-4e E6b §2). Each obligation is settled on its own, and the
     * record goes once none is left. [tetherEntryGeneration] is present exactly while the ended command's revalidation is owed,
     * and is the reading that command was judged against.
     */
    private class AuthEndedRecord(
        val purpose: TopicCommandPurpose,
        val authEnd: TopicAuthEnd,
        var firstDeliveryRequired: Boolean,
        var renewalRequired: Boolean,
        var tetherEntryGeneration: Long?,
        val manual: AuthEndedManual?
    ) {
        val settled: Boolean get() = !firstDeliveryRequired && !renewalRequired && tetherEntryGeneration == null &&
            manual?.targets.isNullOrEmpty()
    }

    /**
     * A retirement the loop never handles is marked undelivered here, from whatever context undelivers it: one still queued when
     * the loop's ending cancels the channel, or one taken off it while the loop was being cancelled. Nothing else is done
     * there (S4 CUT-CC2a).
     */
    private val inputs = Channel<SessionInput>(
        capacity = Channel.UNLIMITED,
        onUndeliveredElement = { input ->
            when (input) {
                is SessionInput.GraphLossPurge -> input.reply.complete(GraphLossReceipt.NotHandled)
                is SessionInput.KeepRetirement -> input.reply.complete(keepNotHandled())
                is SessionInput.KrxReprepare -> input.ready.cancel()
                else -> Unit
            }
        }
    )

    /** Raised as the loop body's first statement, never lowered: a body that never ran has no `finally` to answer from. */
    @Volatile private var purgeOpen = false

    private val _rates = MutableStateFlow(TopicRates())
    private var liveRates = TopicRates()

    /** Everything the topics have said, under the strictly-newer rule. */
    val rates: StateFlow<TopicRates> = _rates.asStateFlow()

    private val _graphLoss = MutableStateFlow<TopicGraphLoss?>(null)
    /** Read and written only on the session's serial scope. Before any purge it holds exactly the former cumulative view. */
    private val graphLossLedger = TopicGraphLossLedger()
    private val graphLossPurgePlans = mutableListOf<KrxGraphPurgePlan>()
    private var unresolvedGraphLossCutoff: Long? = null
    private var lastGraphLossPurge: KrxGraphPurgeState? = null
    internal val krxGraphLossPurgeState: KrxGraphPurgeState? get() = lastGraphLossPurge
    private var graphSequence = 0L
    private var graphAuthority: TopicGraphAuthority? = null
    // Verified source/fact provenance survives without prices, after REST completion and WS retirement.
    private var graphKrxSource: TopicGraphAuthority? = null
    private var graphAuthorityHasEnded = false
    private var graphHandoverEnded = false
    private val graphPaths = setOf(TopicGraphPath.WS, TopicGraphPath.REST_BOOTSTRAP)
    private val graphDeliveryGaps = mutableSetOf<Pair<String, TopicGraphPath>>()

    /** Cumulative hand-over losses, independent of the graph sink's queue. */
    val graphLoss: StateFlow<TopicGraphLoss?> = _graphLoss.asStateFlow()

    /** S4 CUT-CC2b: the last publication; written on the serial scope only, read from any thread. */
    @Volatile private var permit: TopicGraphRecoveryPermit? = null
    /** Session-wide and never reset: it goes on through null publications, one step per change of meaning. */
    private var permitRevision = 0L
    private val _permitRevisions = MutableStateFlow(0L)

    /**
     * S4 CUT-CC2b: the session's P7 permit for automatic graph recovery — thread-safe, non-blocking and never throwing; null
     * while no fence is processed. Dormant: no production reader until CC4 wires it into the graph assembly.
     */
    internal val recoveryPermit: () -> TopicGraphRecoveryPermit? = { permit }

    /** Raised after each new publication is stored; a collector reads [recoveryPermit] for the latest one. */
    internal val recoveryPermitRevisions: StateFlow<Long> = _permitRevisions.asStateFlow()

    private val _display = MutableStateFlow(TopicDisplayState.NONE)
    private var displayPublicationDeferred = false

    /** The screen's read-only view; see [TopicDisplayState]. */
    val display: StateFlow<TopicDisplayState> = _display.asStateFlow()

    private var loop: Job? = null
    private var generation = 0L
    private var connection: Connection? = null
    private var reconnectJob: Job? = null
    private var reconnectTicket = 0L
    private var reconnectAttempt = 0
    private var recovery: TopicRecoveryDisplay = TopicRecoveryDisplay.None
    private var commandSerial = 0L
    private var stopped = false

    /** One session-wide release, cleared at display-round boundaries and bound to the accepted answer's existing use. */
    private var resolvedLifetime: TopicUseLifetime? = null

    /**
     * Which grant's authority is current, counted rather than compared.
     *
     * The case a fence comparison cannot see is [setAccess] withdrawing access while handing
     * back the **same** fence — a shape the public API permits and that nothing else here
     * handles. What the entitlements layer will actually send is not settled: its reducer rotates
     * the user epoch on an authoritative loss only when something protected existed, and this
     * coordinator has no production caller yet. So this is a contract the session keeps, not a
     * claim about `userAccessEpoch`. A number that only rises also cannot be re-entered, which is
     * what makes a withdrawal that is granted again still refuse the older answer.
     */
    private var grantEpoch = 0L

    /**
     * The grant whose automatic bootstrap plan has been created, or `null` before any plan exists.
     *
     * The counter **is** the reset: a grant whose authority ended raised it, so the next one
     * cannot match a number spent on the one before. There is no clearing code, and nothing to
     * forget to clear.
     *
     * `Long?` rather than `0L` is a readability choice, not a safety one — the two are
     * observationally identical here, because a fence only becomes non-null through the branch
     * that raises the counter, and [wanted] requires a non-null fence. It is written this way so
     * the equivalence does not have to be re-derived to read the line.
     */
    private var fannedOutForGrant: Long? = null

    /**
     * The REST bootstraps still out, by request, with the grant and topic each was issued for.
     *
     * Held for shutdown, which is the one moment the answers stop having anywhere to go. A grant
     * change does not cancel GENERAL calls — [grantEpoch] refuses those answers instead — which can leave
     * multiple requests running to the end of their budgets. An entry leaves on its own
     * [SessionInput.BootstrapSettled], by request id, so an older request finishing late cannot take
     * a newer one's entry with it. Touched only on the loop.
     */
    private val bootstrapsOut = HashMap<Long, BootstrapOut>()
    private var nextBootstrapRequestId = 0L

    private val restoresOut = HashMap<Long, Job>()
    private var nextRestoreRequestId = 0L

    private class BootstrapOut(val grantEpoch: Long, val topic: String, val job: Job)

    /** Whose shown tab this session knows, if any (L-4f). Kept per account, not per grant. */
    private sealed interface FocusState {
        data object Undetermined : FocusState
        data class Confirmed(val uid: String, val tab: FreeTab) : FocusState
    }

    private var focus: FocusState = FocusState.Undetermined

    /**
     * The topics still owed a bootstrap under [unissuedForGrant]: the grant's plan, and explicit requests waiting their turn.
     *
     * A set, and ordered only when one is taken: the next is whichever ranks first for the tab shown **then**, which is what
     * moves a newly shown tab's topics ahead and what folds an explicit request into the plan without a second list. Emptied
     * the moment the grant it belongs to ends.
     */
    private val unissuedBootstraps = LinkedHashSet<String>()
    private var unissuedForGrant: Long? = null

    /**
     * The topics owed only because a caller asked for them, bound to the same grant as [unissuedBootstraps] (L-4e E5). Under a
     * re-approved grant with no connection these are the only ones issued; taking one off takes it off both.
     */
    private val requestedBootstraps = HashSet<String>()

    /**
     * The grant epoch a refusal re-approval started, or null (L-4e E5). Under it the automatic reconnection budget carried over, the
     * first batch is not exempt from the gap, and automatic bootstraps wait for a connection this grant started.
     */
    private var reapprovedEpoch: Long? = null

    /** null until this grant first issues; thereafter, the remaining topics eligible for its initial batch. */
    private var bootstrapFirstBatch: Set<String>? = null
    private var lastBootstrapIssuedAtMillis: Long? = null
    private var bootstrapIssueTimer: Job? = null
    private var bootstrapIssueTicket = 0L

    /**
     * D14's window, and the two facts that decide it. **Session-scoped, not per connection.**
     *
     * A window is evidence that this grant's data was flowing, and swapping sockets does not
     * undo that — `TopicSilencePolicy` says they survive a plain reconnect and are cleared only by
     * a purge. Putting them on [Connection] would drop them at every [end].
     */
    private var silenceArmedUntilMillis: Long? = null
    private var silenceHandledWindowMillis: Long? = null
    private var tetherDelivered = false
    private var silenceTicket = 0L
    private var silenceTimer: Job? = null

    /**
     * Whether the effort to get a first delivery is still under way.
     *
     * Not "is a command object alive": the ladder, the connect and the resubscribe spread are all
     * part of the effort, and a silence answered during any of them would be answered twice. Set
     * when an attempt starts, cleared when that connection's first-delivery command ends.
     */
    private var firstDeliveryOutstanding = false

    /**
     * The newest recovery episode that reopened a command (L-4e E6b). Session-wide and never lowered, so a recovery reopens at
     * most one command whichever connection it arrives on.
     */
    private var consumedRecoveryEpisode = 0L

    /** What the last publication said, so an unchanged snapshot is not sent again. */
    private var publishedSnapshot: TopicSubscriptionSnapshot? = null

    /**
     * The grant this session has been told it may not have, if it has been told.
     *
     * Held against the fence rather than the connection: a `premium_required` is a fact about the
     * account, and a reconnection used to clear it because the flag lived on the socket. Found by
     * review.
     */
    private var refusedFor: TopicSessionFence? = null

    /**
     * The grant whose credential turned out to belong to somebody else.
     *
     * A different reason from [refusedFor] and worth keeping apart: that one is the server saying
     * this account may not have the data, this one is the account not being signed in any more.
     * Closing the connection alone was not enough — `wanted()` stayed true, so the next foreground
     * return or network flip opened another socket for the same dead grant. Found by review.
     */
    private var identityLostFor: TopicSessionFence? = null

    /**
     * Whether this session has *tried* to connect before.
     *
     * Three near-misses live in this one boolean, and it is none of them. Not "is the reconnection
     * budget fresh" — a network or foreground transition resets the budget, and keying the spread
     * on that made those reconnections look like first connections. Not "has a socket ever
     * opened" either: a first attempt that fails before `Opened` is still followed by a
     * reconnection, and that one needs spreading too. Recorded **before** `connect()`, so the
     * attempt that never returns a transport counts as one. Found by review, twice.
     */
    private var everAttempted = false
    private var foreground = false
    private var online = false
    private var access = false
    private var fence: TopicSessionFence? = null

    fun start() {
        if (loop != null) return
        loop = scope.launch {
            try {
                purgeOpen = true
                for (input in inputs) handle(input)
            } finally {
                // Reached when the scope is cancelled too. Cancelling the socket alone was not
                // enough: the store went on reading as confirmed on a connection that no longer
                // existed, which is the thing `end` exists to prevent. Found by review.
                stopped = true
                try {
                    shutDown()
                    publishDisplay()
                } finally {
                    // The ending's permit even when shutDown or the display throws — a sink's cancellation does not end
                    // the process, and nothing else would close an automatic permit then (S4 CUT-CC2b).
                    publishPermit()
                    // Every ending cancels the queue, not only Stop's close: each input still in it goes to the undelivered
                    // handler, which reports a retirement as undelivered, and a later post is refused instead of held (S4 CUT-CC2a).
                    inputs.cancel()
                }
            }
        }
    }

    fun setForeground(value: Boolean) = post(SessionInput.Foreground(value))

    /** A user's retry of an exhausted connection for [owner] (R4-c C2+a); anything else is ignored on the session's loop. */
    fun retryConnection(owner: TopicDisplayOwner) = post(SessionInput.RetryConnection(owner))

    fun retryTopics(owner: TopicDisplayOwner, tab: FreeTab) = post(SessionInput.RetryTopics(owner, tab))

    fun setOnline(value: Boolean) = post(SessionInput.Online(value))

    /**
     * The grant this session may run under, or its explicit end.
     *
     * A hold that keeps the context — and its release — is not sent here (L-4e E2b): `false` for the same fence ends the grant, so
     * the plan it asked for is made again when access returns, and a different fence is a different session. Holds go to
     * [accessRevised]. [origin] says whether a new grant re-approved the one this session holds in the same context (L-4e E5).
     */
    override fun setAccess(allowed: Boolean, fence: TopicSessionFence?, origin: TopicGrantOrigin) =
        post(SessionInput.Access(allowed, fence, origin))

    /**
     * The issuer published a new access snapshot under the context this session already holds (L-4e E2b).
     *
     * Not a context change and not an explicit end — those still come as [setAccess]. A deliverer calls this for the latest revision
     * it observes, including one whose hold it missed: the session asks its own questions again and changes only what they answer
     * differently. Repeating it is harmless, and it resets no budget — neither the reconnection ladder nor, under a re-approved grant,
     * the wait for a connection before automatic bootstraps (L-4e E5).
     */
    override fun accessRevised() {
        krxAccessSignals.incrementAndGet()
        post(SessionInput.AccessRevised)
    }

    /**
     * A credential recovery the token provider decided (S1 recovery signal), for this session to reopen what authentication ended
     * on its current connection — once per recovery episode, and only a command that ended before the recovery (L-4e E6b).
     *
     * Not a grant and not a trigger to connect: with no connection, or one for another identity, it is dropped. Safe from any thread.
     */
    fun onCredentialRecovered(recovery: AuthCredentialRecovery) = post(SessionInput.CredentialRecovered(recovery))

    /**
     * Asks the REST twin for [topic] once.
     *
     * Deliberately not "and keep it fresh": one answer, decided by whoever calls this. Whether the
     * session is in a state to ask at all is decided on the loop, not here.
     */
    fun requestBootstrap(topic: String) = post(SessionInput.BootstrapRequested(topic))

    /**
     * Which tab is shown, for [owner] — the identity captured when the restore or the choice that produced it began (L-4f).
     *
     * A bootstrap waits for this: nothing is issued before the shown tab is known. The provider owes one on every outcome of
     * the last-tab restore — the stored tab, or 달러 when there is none, it is unknown, or it cannot be read — and must not
     * publish a restore that was cancelled or replaced. Refused on the loop unless [owner] is exactly who is signed in now.
     */
    fun setFocus(owner: AuthIdentityFence, tab: FreeTab) = post(SessionInput.Focus(owner, tab))

    /**
     * Runs [action] on this session's scope if what [attribution] names still owns a protected use (L-4e E2a).
     *
     * Checked on the loop, in this order: the same session instance, the same grant epoch, access still granted to the same fence,
     * neither latch, the live identity, and the use's lifetime. [action] runs in that same turn or not at all; no answer is handed
     * back to act on later. It must return promptly and not throw — an exception ends the session as any loop failure does. Work it
     * starts asynchronously does not carry this admission with it, and each send or application of that work is checked again.
     */
    fun runIfStillOwned(attribution: TopicUseAttribution, action: () -> Unit) = post(SessionInput.DeferredUse(attribution, action))

    fun stop() = post(SessionInput.Stop)

    /**
     * S4 CUT-CC2a: retires topic graph losses on the session loop and answers whether records were removed; false can still mean
     * boundaries were installed or raised. A selector exception or a retirement the ledger rejects completes the answer with that
     * same exception and changes nothing. Before the loop body runs, after it ends, or when the request cannot be delivered, it
     * answers false without touching the ledger. The caller's own cancellation stays the caller's; a request already accepted
     * may still run. [selects] must return promptly and must not mutate the ledger or re-enter it, and the loop's own turn must
     * not wait for this answer. Dormant: no production caller until P3-i registers the topic purger.
     */
    internal suspend fun purgeGraphLoss(selects: (GraphDataScope) -> Boolean, retirement: GraphLossRetirement): Boolean =
        purgeGraphLossReceipt(selects, retirement) == GraphLossReceipt.Removed

    internal suspend fun purgeGraphLossReceipt(
        selects: (GraphDataScope) -> Boolean,
        retirement: GraphLossRetirement
    ): GraphLossReceipt {
        val request = SessionInput.GraphLossPurge(
            selects,
            GraphLossRetirement(retirement.retiredScopes.toSet(), retirement.endedUseFloors.toMap()),
            CompletableDeferred()
        )
        if (!purgeOpen || inputs.trySend(request).isFailure) return GraphLossReceipt.NotHandled
        return request.reply.await()
    }

    internal suspend fun retireOutside(keep: SettlementKeep, confirm: suspend () -> Boolean): PurgeResult {
        val caller = currentCoroutineContext()
        caller.ensureActive()
        val request = SessionInput.KeepRetirement(keep, confirm, caller[Job], CompletableDeferred())
        if (!purgeOpen || inputs.trySend(request).isFailure) return keepNotHandled()
        // The caller must hold writer exclusion until even an accepted, cancelled request has answered.
        val result = withContext(NonCancellable) { request.reply.await() }
        caller.ensureActive()
        return result
    }

    private fun keepNotHandled(): PurgeResult = PurgeResult.Deferred("Topic session did not handle keep retirement")

    private fun post(input: SessionInput) {
        inputs.trySend(input)
    }

    // ---- the loop -------------------------------------------------------------------------

    private suspend fun handle(input: SessionInput) {
        if (stopped) {
            // Drained after Stop: answered, not dropped, so no caller waits on a loop that has ended.
            if (input is SessionInput.GraphLossPurge) input.reply.complete(GraphLossReceipt.NotHandled)
            if (input is SessionInput.KeepRetirement) input.reply.complete(keepNotHandled())
            if (input is SessionInput.KrxReprepare) input.ready.cancel()
            return
        }
        if (input is SessionInput.KeepRetirement) {
            retireOutsideOnLoop(input)
            return
        }
        // Publish each loop turn only after all of its synchronous work has finished.
        // This also keeps a new Access owner from carrying the old prices and topic facts.
        displayPublicationDeferred = true
        try {
            retryKrxGraphLossOnLoop()
            dispatch(input)
            connection?.let { currentHeldSilenceQuestion(it) }
        } finally {
            displayPublicationDeferred = false
        }
        publishState()
    }

    private suspend fun dispatch(input: SessionInput) {
        when (input) {
            is SessionInput.Foreground -> {
                // Only a change. A platform that announces the same state twice must not be able
                // to reopen the reconnection budget by repeating itself. Found by review.
                if (foreground == input.value) return
                foreground = input.value
                // Only *coming back* is a trigger. Leaving used to run `reconsider` too, and a
                // reconsider with no connection cancels the backoff and opens at once — so going
                // to the background was a way to skip the ladder. Found by review.
                if (input.value) {
                    // Before anything else: a connection whose deadline passed while the app was
                    // away is not one to keep. The waits are relative and the clock is not, so
                    // coming back is where the difference shows — `reconsider` would otherwise
                    // see a live connection and return, keeping a socket whose pong was already
                    // overdue. Found by review.
                    connection?.let { live ->
                        // Leases first, and **returning** if one had lapsed. `ANDROID_V2_PLAN.md`
                        // says the expiry is forced before any ping or resubscribe, and iOS
                        // returns from its foreground handler when it finds one
                        // (`WebSocketService.swift` `willEnterForegroundNotification`). The
                        // reconnection is already on its way — `enforceLeaseExpiry` ends the
                        // connection, which schedules it on the ladder — and `reconsider` would
                        // replace that spread with every returning client connecting at once.
                        if (enforceLeaseExpiry(live)) return
                        if (expired(live)) end(live, TopicDisconnectCause.UNEXPECTED)
                    }
                    // Only after the lease question, and only on a connection that survived it:
                    // the window is read from a clock that counts sleep while the timer waiting
                    // for it is not, so coming back is where a window that ran out during the
                    // sleep is noticed.
                    if (connection != null) evaluateSilence()
                    reconsider(budgetIsFresh = true)
                }
            }

            is SessionInput.Online -> {
                if (online == input.value) return
                online = input.value
                reconsider(budgetIsFresh = input.value)
                // A grant that arrived while the network was down is asked for here, and a plan the
                // network interrupted carries on from here: `Access` already ran and could not.
                pumpBootstraps()
            }

            is SessionInput.Access -> {
                // The same grant, said again, is not a new trigger — repeating it during a
                // backoff used to open a socket immediately. Found by review.
                if (access == input.allowed && fence == input.fence) return
                val moved = fence != input.fence
                // A re-approval in the same context takes over the reconnection budget (L-4e E5 §3.1): a different grant, the same
                // account and namespace. Not required to name the grant held: deliveries coalesce, and a chain of re-approvals can
                // arrive as its last one — the deliverer has already told a skipped context change apart.
                val held = fence
                val inherits = input.allowed && input.origin is TopicGrantOrigin.Reapproval && moved &&
                    held != null && input.fence != null &&
                    input.fence.identity == held.identity && input.fence.userAccessEpoch == held.userAccessEpoch
                // An access withdrawal that hands back the same fence is invisible to a
                // comparison of fences, and it is still the transition after which an answer
                // authorised under that access is no longer this session's.
                val withdrawn = access && !input.allowed
                access = input.allowed
                fence = input.fence
                // Raised at **every** end of this grant's authority, which is a wider set than
                // the purge below: the values already on screen survive a plain withdrawal, and
                // an answer still in flight does not. Raised before the teardown so nothing
                // between here and the end of this branch can issue under the old number.
                //
                // GENERAL bootstraps in flight are deliberately **not** cancelled. Cancelling and
                // this counter are not alternatives — one frees a socket, the other refuses a
                // late answer, and only the second is a correctness question. What not cancelling
                // costs is real and bounded: a request whose grant is over runs to the end of its
                // ten-second budget before anyone stops paying for it.
                val endedGraphAuthority = when {
                    moved -> endGraphAuthority(TopicGraphEventReason.GRANT_REPLACED)
                    withdrawn -> endGraphAuthority(TopicGraphEventReason.GRANT_WITHDRAWN)
                    else -> null
                }
                if (moved || withdrawn) {
                    if (krxSession != null) {
                        retireKrxCapture(connection, KrxRetirementReason.CONTEXT_ENDED)
                        cancelKrxBootstraps()
                        krxBootstrapOwed = null
                        krxPermitCommand = null
                    }
                    syncRuntimeKrxDesired(null, null)
                    grantEpoch++
                    resetCachedRefresh()
                }
                reapprovedEpoch = grantEpoch.takeIf { inherits }
                if (moved) {
                    // A different grant is a different session. The socket was authenticated as
                    // the grant that is gone, so it goes with it — leaving it open would carry
                    // one account's subscription into another's session. What it received is not
                    // evidence for the new grant either, and its prices are not the new prices.
                    connection?.let { end(it, TopicDisconnectCause.DELIBERATE) }
                    cancelReconnect()
                    _rates.value = TopicRates()
                    liveRates = TopicRates()
                    krxDisplayScope = null
                    krxLiveScope = null
                    krxCanonicalScope = null
                    if (!inherits) everAttempted = false
                    // `setDesired(false)` is not enough: it keeps the receive generation, because
                    // a user losing interest in a topic has not unseen its frames. A grant change
                    // has — those frames were another session's.
                    store.purge(TopicPurgeScope.All)
                    endedGraphAuthority?.let {
                        offerGraphContinuity(TopicGraphEventKind.TOPIC_PURGED, TopicGraphEventReason.CANONICAL_TOPIC_STATE, it)
                    }
                    // The window is evidence about the grant that is gone, so it goes with it —
                    // the one place `TopicSilencePolicy` says clears these.
                    silenceArmedUntilMillis = null
                    silenceHandledWindowMillis = null
                    tetherDelivered = false
                    silenceTicket++
                }
                // The shown tab belongs to the account, not the grant: a grant arriving, ending or rotating
                // under the same account leaves it. It goes only when the account it was confirmed for is
                // no longer the one signed in — read from the account itself, since `moved` also fires on
                // a session's very first grant, which would drop a tab restored before it.
                (focus as? FocusState.Confirmed)?.let { held ->
                    if (liveIdentity()?.uid != held.uid) focus = FocusState.Undetermined
                }
                // A grant given again or changed starts its budget from zero here rather than inside `reconsider`, which returns
                // before it when the use is held (L-4e E2b): the connection a later release opens must still have its ladder.
                if (inherits) {
                    // On the ladder, whether or not a connection was ever attempted: nothing here is a fresh trigger.
                    if (connection == null && reconnectJob == null && wanted()) scheduleReconnect()
                } else {
                    if (input.allowed && input.fence != null) reconnectAttempt = 0
                    reconsider(budgetIsFresh = true)
                }
                // After the socket is decided, because reading order should follow the session's:
                // open the connection, then fill the screen while it negotiates. Nothing here
                // depends on that order — `reconsider` changes none of [wanted]'s inputs — and no
                // test tells the two placements apart.
                pumpBootstraps()
                if (input.allowed) input.fence?.let(::startRestore)
            }

            is SessionInput.BootstrapRequested -> requestBootstrapOnLoop(input.topic)

            is SessionInput.Focus -> {
                // Before anything is touched: an input that is not the signed-in account's — a restore
                // that outlived a sign-out, or an earlier session of the same account — is dropped
                // whole, and the tab, the plan and the latch stay as they were.
                if (liveIdentity() != input.owner) return
                focus = FocusState.Confirmed(input.owner.uid, input.tab)
                pumpBootstraps()
            }

            is SessionInput.BootstrapIssueDue -> {
                if (input.grantEpoch != grantEpoch || input.ticket != bootstrapIssueTicket) return
                bootstrapIssueTimer = null
                pumpBootstraps()
            }

            is SessionInput.BootstrapSettled -> {
                val settled = bootstrapsOut.remove(input.requestId)
                if (settled != null && settled.grantEpoch == grantEpoch && krxSession != null &&
                    TopicCatalogue.carriesKrx(settled.topic)
                ) {
                    if (krxLadderJob === settled.job) krxLadderJob = null
                    // An explicit in-flight call may have held an independent automatic obligation.
                    val requeue = if (runtimeKrxDesiredEnabled) {
                        settled.topic in desired && krxEffectiveUse != null &&
                            (!krxInitialSlotSatisfied() || krxBootstrapOwed != null || settled.topic in unissuedBootstraps)
                    } else {
                        // Fixed desired sessions keep the original initial/permit obligation,
                        // including a cancelled explicit call settling while the use is withheld.
                        krxInitialIssuedGrant != grantEpoch || krxBootstrapOwed != null
                    }
                    if (requeue) {
                        unissuedBootstraps += settled.topic
                        pumpBootstraps()
                    }
                }
            }

            is SessionInput.RestoreSettled -> restoresOut.remove(input.requestId)

            is SessionInput.RestoreAnswered -> {
                val seed = input.outcome as? TopicLastKnownRestore.Seed ?: return
                if (input.grantEpoch != grantEpoch) return
                // grantEpoch rises on every moved or withdrawn grant, so the same epoch is the same fence and access.
                val owner = input.fence
                // The provider is outside this session; a seed for another fence is not this grant's.
                if (seed.fence != owner) return
                if (owner == refusedFor || owner == identityLostFor) return
                if (!enforceLiveIdentity(owner)) return
                if (!authority.admits(seed.lifetime)) {
                    endGraphUse(seed.lifetime)
                    return
                }

                val held = _rates.value
                val missing = seed.rates.quotes.filterKeys { it !in held.quotes }
                val index = held.dollarIndex ?: seed.rates.dollarIndex
                if (missing.isNotEmpty() || index != held.dollarIndex) {
                    _rates.value = TopicRates(held.quotes + missing, index)
                }
            }

            is SessionInput.BootstrapAnswered -> {
                val krxIssue = input.krxIssueId?.let { krxRestIssues.remove(it) }
                // The grant it was authorised under, against the one this session is on now. The
                // transport already refused an answer whose account had moved; what it cannot see
                // is a fence that arrives unchanged across a transition — an access withdrawal
                // being the shape this session is handed.
                if (input.grantEpoch != grantEpoch) return
                // The grant this answer was issued under **is** the one held now: an equal epoch
                // is exactly the statement that nothing ended it in between. So this is not a
                // second reading of the fence, it is the first — and it is where the null goes,
                // because a session with nobody signed in has raised the counter on its way out.
                val owner = fence ?: return
                // The epoch above and the latches below only read state this loop was told
                // about. Observe the account itself before applying an answer whose identity may
                // have moved without an `Access` input.
                if (!enforceLiveIdentity(owner)) return
                // Two facts the counter cannot see, because neither arrives as a transition: the
                // server refusing this grant on the socket, and the credential turning out to be
                // somebody else's. The session has already stopped acting on the grant in both,
                // and an answer that raced either of them must not be what puts the data back.
                if (owner == refusedFor || owner == identityLostFor) return
                // GENERAL membership is the copied base. KRX data also checks its original
                // issue/use and current membership in applyKrxBootstrap, after control hand-over.
                val attribution = TopicUseAttribution(sessionKey, owner, grantEpoch, input.lifetime)
                val delivered = input.outcome as? TopicSnapshotOutcome.Delivered
                if (delivered == null) {
                    // KRX unknown_topic goes through the marker channel before observers, even if the general use was withdrawn.
                    // The public undelivered policy still observes it; it must not reserve this refusal a second time.
                    val marker = input.marker
                    if (input.outcome is TopicSnapshotOutcome.Unsupported && TopicCatalogue.carriesKrx(input.topic) &&
                        marker != null && krxConsumerGuard(marker.permitSeq)
                    ) {
                        onRejectedWithMarker?.invoke(attribution.owner,
                            mapOf(input.topic to TopicRejectionReason.KRX_ENTITLEMENT_REQUIRED), marker)
                    }
                    offerGraphRestUndelivered(input.topic, input.outcome, attribution, krxIssue?.graphStamp)
                    // A refusal or a failure is handed to its owner whatever the use came to: that is control flow (L-4e E2a).
                    return onBootstrapUndelivered(attribution, input.topic, input.outcome)
                }
                // The snapshot is protected data: applied only while the use its issue acquired is still admitted, however the
                // access came back in between.
                if (!authority.admits(input.lifetime)) {
                    endGraphUse(input.lifetime)
                    return
                }
                if (input.krxIssueId != null && krxIssue == null) return
                applyBootstrap(input.topic, delivered.frame, attribution, krxIssue)
            }

            is SessionInput.Transport ->
                current(input.generation)?.let { onTransportEvent(it, input.event) }

            // The deadline first, as at every other place a start can come from. A first delivery
            // hands its silence to the same revalidation D14 asks for, and this is the only one of
            // the four ways in that had no check of its own — the question would have gone out on
            // a connection whose permission had lapsed. It also keeps a revalidation's own result
            // from writing degraded onto a grant that is already over. Found by review.
            is SessionInput.CommandFinished -> current(input.generation)?.let { live ->
                if (enforceLeaseExpiry(live)) return@let
                // Read before the result is applied or the owner cleared (L-4e E6b §3): what the command still owed, and whether
                // its revalidation was still the one whose result counts. Nothing below asks the owner again.
                val running = live.commands[input.commandId]
                val ownsRevalidation = live.revalidationOwner == input.commandId
                val revalidates = input.purpose == TopicCommandPurpose.REVALIDATION ||
                    input.purpose == TopicCommandPurpose.LEASE_RENEWAL_WITH_REVALIDATION
                val authEnd = (input.outcome as? TopicCommandOutcome.Stopped)?.authEnd
                // finishManual releases these owners. Authentication records the subscribe still owed, including targets
                // that have received data since their original entry; that data settles only their delivery obligation.
                val manualTargets = if (authEnd != null && running?.manual != null) {
                    manualScope(live, input.commandId, running.manual)
                } else emptySet()
                if (!revalidates || ownsRevalidation) {
                    applyOutcome(live, input.purpose, input.outcome)
                }
                running?.manual?.let { finishManual(live, input.commandId, it, input.outcome) }
                if (ownsRevalidation) live.revalidationOwner = null
                if (authEnd != null && running != null) {
                    recordAuthEnded(live, input.commandId, running, authEnd, ownsRevalidation, manualTargets)
                }
                wakeHeldSilenceQuestion(live)
                reconsiderRecovery(live)
                if (krxSession != null) reevaluateKrxPermit()
            }

            is SessionInput.CommandDone -> current(input.generation)?.let { live ->
                val done = live.commands.remove(input.commandId)
                live.krxPending?.takeIf { it.capture.commandId == input.commandId }?.let {
                    retireKrxPending(live, it)
                    live.krxPending = null
                }
                if (done?.purpose == TopicCommandPurpose.FIRST_DELIVERY) {
                    firstDeliveryOutstanding = false
                }
                releaseControlLane(live, input.commandId)
                done?.manual?.let { finishManual(live, input.commandId, it, TopicCommandOutcome.Superseded) }
                // A revalidation that ended without a result — cancelled, so no `CommandFinished`
                // — would otherwise leave the topic revalidating for good, with its window already
                // spent and nothing left to ask again. Found by review.
                if (live.revalidationOwner == input.commandId) {
                    live.revalidationOwner = null
                    store.abortRevalidation(TopicCatalogue.TETHER)
                }
                // Nothing else of its own. Re-sending `desired − confirmed` here would hand a
                // terminal refusal or a spent budget a fresh one on the next lap, which is the
                // ceiling those two exist to be. A new command needs a new reason: a reconnection,
                // or a trigger the store's own retry rules allow. Found by review.
                // A credential recovery is such a reason, and only for an authentication ending
                // (L-4e E6b): this is where the ended command has left, so a recovery that already
                // arrived may reopen it now. It creates no recovery and no budget.
                wakeHeldSilenceQuestion(live)
                reconsiderRecovery(live)
                if (krxSession != null) reevaluateKrxPermit()
            }

            is SessionInput.CommandIdentityChanged -> current(input.generation)?.let { live ->
                // Deliberate, and no ladder: the socket was opened for a grant that is no longer
                // signed in, so there is nothing to reconnect *to* until an `Access` says who is.
                // The commands are left for `end` to cancel — this connection may be running a
                // renewal beside the one that threw. `retireIdentity` is that whole sequence, and
                // sharing it is what keeps a command's report and an apply-time mismatch from
                // being two different meanings of the same event.
                retireIdentity(live.fence)
            }

            is SessionInput.ConnectOverdue -> current(input.generation)?.let { live ->
                if (!live.opened && clock.nowMillis() >= live.connectDueAtMillis) {
                    end(live, TopicDisconnectCause.UNEXPECTED)
                }
            }

            is SessionInput.KeepAliveUnsendable -> current(input.generation)?.let {
                end(it, TopicDisconnectCause.UNEXPECTED)
            }

            is SessionInput.PongOverdue -> current(input.generation)?.let { live ->
                // Re-read against the clock rather than trusted to have slept the right amount:
                // the waits are relative and the clock counts deep sleep, so a wait that spanned
                // it comes back long past its deadline — and, before this, a pong that arrived in
                // that gap was accepted as though it were on time. Found by review.
                val due = live.pongDueAtMillis
                if (due == null || clock.nowMillis() >= due) end(live, TopicDisconnectCause.UNEXPECTED)
            }

            is SessionInput.StableFor -> current(input.generation)?.let { live ->
                // Thirty seconds of an open connection is what reopens the **automatic**
                // ladder. Not a frame — the server sends legacy `rates` to everyone the moment
                // they connect. A lifecycle transition reopens it too, but that is a different
                // trigger and `reconsider` owns it; "and only that" would be false.
                if (live.opened) reconnectAttempt = 0
            }

            is SessionInput.SubscribeDue ->
                current(input.generation)?.let { live -> subscribe(live) }

            // The deadline is checked first. A renewal timer that woke after the deadline it was
            // meant to beat — the clock counts sleep and the wait does not — would otherwise send
            // a subscribe for a permission that had already lapsed, and the answer would re-grant
            // it. Reproduced by review with a 181-second lease and a clock a second past it.
            is SessionInput.RenewalDue -> current(input.generation)?.let { live ->
                if (!enforceLeaseExpiry(live)) startRenewal(live)
            }

            // The deadline first, here as everywhere else a start can come from. A window that
            // ran out is not permission to ask on a subscription that also ran out.
            is SessionInput.SilenceDue -> {
                if (input.ticket != silenceTicket) return
                val live = connection
                if (live != null && enforceLeaseExpiry(live)) return
                evaluateSilence()
            }

            is SessionInput.ControlLaneFree -> current(input.generation)?.let { live ->
                if (enforceLeaseExpiry(live)) return@let
                if (live.renewalDeferred) startRenewal(live)
                if (live.revalidationDeferred) startRevalidation(live)
                // After the two it always resumed, and asking everything again (L-4e E6b).
                reconsiderRecovery(live)
                startPendingManual(live)
                if (krxSession != null) reevaluateKrxPermit()
            }

            is SessionInput.LeaseExpiryDue ->
                current(input.generation)?.let { live -> enforceLeaseExpiry(live) }

            is SessionInput.AccessWithheldDue ->
                current(input.generation)?.let { live ->
                    if (runtimeKrxDesiredEnabled) retireKrxCapture(live, KrxRetirementReason.CONTEXT_ENDED)
                    syncRuntimeKrxDesired(null, null)
                    if (krxSession != null) cancelKrxBootstraps()
                    end(live, TopicDisconnectCause.DELIBERATE)
                }

            is SessionInput.DeferredUse -> if (stillOwns(input.attribution)) input.action()

            SessionInput.AccessRevised -> reevaluateAccess()

            is SessionInput.KrxReprepare -> {
                if (current(input.generation)?.commands?.containsKey(input.commandId) == true) input.ready.complete(Unit)
                else input.ready.cancel()
            }

            SessionInput.KrxWake -> {
                val owed = krxBootstrapOwed
                if (owed != null && owed.grantEpoch == grantEpoch && krxSendReader?.admitsKrx(owed.use) == true) {
                    if (owed.permit !in krxLaddersStarted && krxTopic in desired) {
                        unissuedBootstraps += krxTopic
                        pumpBootstraps()
                    }
                }
                if (krxSession != null) reevaluateKrxPermit()
            }

            is SessionInput.KrxLeaseExpired -> current(input.generation)?.let { live ->
                if (!live.krxLeaseMasked && live.krxLeases.expiredAt(clock.nowMillis()).isNotEmpty()) {
                    retireKrxCapture(live, KrxRetirementReason.LEASE_EXPIRED)
                }
            }

            // Kept for the connection it names, then asked about (L-4e E6b §3). The pure comparison first; the live identity is
            // read only for a recovery that could be this connection's, and a move retires as at every other boundary.
            is SessionInput.CredentialRecovered -> connection?.let { live ->
                if (live.ended || input.recovery.fence != live.fence.identity) return@let
                if (!enforceLiveIdentity(live.fence)) return@let
                val held = live.recoveryCandidate
                if (held == null || input.recovery.recoveredOrder > held.recoveredOrder) {
                    live.recoveryCandidate = input.recovery
                }
                reconsiderRecovery(live)
            }

            is SessionInput.ReconnectDue -> {
                if (input.ticket != reconnectTicket) return
                reconnectJob = null
                if (wanted() && connection == null) {
                    open(TopicRecoveryDisplay.Reconnecting(reconnectAttempt))
                } else {
                    // The reservation is spent. A hold released before publication must not revive its Reconnecting display.
                    recovery = TopicRecoveryDisplay.None
                }
            }

            is SessionInput.RetryConnection -> {
                val held = fence ?: return
                if (input.owner.identity != held.identity || input.owner.grantEpoch != grantEpoch) return
                // Exhausted is written only with no connection or reservation and a spent ladder. Losing sessionWanted
                // clears it via cancelReconnect; resetting the ladder clears it before another input can be handled.
                if (recovery != TopicRecoveryDisplay.Exhausted) return
                if (!enforceLiveIdentity(held) || !wanted()) return
                reconnectAttempt = 0
                open()
            }

            is SessionInput.RetryTopics -> retryTopicsOnLoop(input.owner, input.tab)

            is SessionInput.GraphLossPurge -> purgeGraphLossOnLoop(input)
            is SessionInput.KeepRetirement -> error("Keep retirement is handled before normal input dispatch")

            SessionInput.Stop -> {
                // A flag, not only a cancellation. `Job.cancel()` takes effect at the next
                // suspension, and a queue that still has items lets `receive()` return them
                // without suspending — so a stopped session went on to process buffered inputs
                // and reconnect. Found by review.
                stopped = true
                shutDown(TopicGraphEventReason.STOPPED)
                inputs.close()
            }
        }
    }

    /** Whether either of this connection's absolute deadlines has already passed. */
    private fun expired(live: Connection): Boolean {
        val now = clock.nowMillis()
        if (!live.opened) return now >= live.connectDueAtMillis
        val pongDue = live.pongDueAtMillis ?: return false
        return !live.pongAnswered && now >= pongDue
    }

    /** The live connection, or `null` when [generation] belongs to one already gone. */
    private fun current(generation: Long): Connection? =
        connection?.takeIf { it.generation == generation && !it.ended }

    /**
     * Whether [owner] is still who is signed in, retiring the session's grant when it is not.
     *
     * The counter and the two latches all read state this loop was *told* about; this reads the
     * identity itself. Between the transport's own post-response check and the turn that applies
     * the answer, the account can move without an `Access` having been dequeued — and some moves
     * never produce one at all, because `AuthUidStream` carries a bare uid while `authGeneration`
     * also advances through `advanceGenerationBeforeSignIn()`, which the tracked sign-in path
     * calls before the Firebase operation.
     *
     * A mismatch retires rather than merely refuses: refusing frame after frame on a socket that
     * stays up starves the delivery evidence `receive` records and lets D14's silence window fire,
     * which would file an identity move as a topic going quiet.
     */
    private fun enforceLiveIdentity(owner: TopicSessionFence): Boolean {
        if (liveIdentity() == owner.identity) return true
        retireIdentity(owner)
        return false
    }

    /**
     * Whether a command's answer on [live] may be applied now (L-4c): the application boundary a data frame and a bootstrap
     * answer already have, for the answers a command writes itself.
     *
     * The pure checks first; then the live identity, which can advance its generation and so must not be driven by an answer
     * the connection or the latches already rule out; then the lease this connection holds, read at the one instant the
     * answer is applied and stamped at. An identity loss retires the grant and wins over an expiry seen at the same time.
     *
     * A `premium_required` refusal skips the lease, as it always came first: it latches the grant — which also stops a
     * bootstrap answer for it — and ends the connection before any lease or publication is looked at. Expiring the lease
     * first would drop that refusal, and with it the latch.
     *
     * [TopicAnswerDenial.ENDED_CONNECTION] and [TopicAnswerDenial.LATCHED] are defensive: an ended connection has already
     * cancelled its commands, and both latches end their connection as they are set.
     */
    private fun admitsAnswer(
        live: Connection,
        rejected: Map<String, TopicRejectionReason>,
        marker: KrxSendMarker?
    ): TopicAnswerAdmission {
        val still = current(live.generation) ?: return TopicAnswerAdmission.Denied(TopicAnswerDenial.ENDED_CONNECTION)
        if (still.fence == refusedFor || still.fence == identityLostFor) {
            return TopicAnswerAdmission.Denied(TopicAnswerDenial.LATCHED)
        }
        if (!enforceLiveIdentity(still.fence)) return TopicAnswerAdmission.Denied(TopicAnswerDenial.IDENTITY_LOST)
        // The use no longer admitted (L-4e E2a): what the answer refuses is still handed over — that is control flow, and a
        // premium refusal still latches — but nothing it grants is applied, and the connection ends.
        if (!authority.admits(still.lifetime)) {
            settleRefusal(still, rejected)
            endGraphUse(still.lifetime)
            end(still, TopicDisconnectCause.DELIBERATE)
            if (rejected.isNotEmpty()) {
                val channel = onRejectedWithMarker
                if (channel != null) channel(still.fence, rejected, marker) else onRejected(still.fence, rejected)
            }
            return TopicAnswerAdmission.Denied(TopicAnswerDenial.ACCESS_WITHHELD)
        }
        val refusesPremium = rejected.values.any { it == TopicRejectionReason.PREMIUM_REQUIRED }
        val atMillis = clock.nowMillis()
        if (!refusesPremium && enforceLeaseExpiry(still, atMillis)) {
            return TopicAnswerAdmission.Denied(TopicAnswerDenial.LEASE_EXPIRED)
        }
        return TopicAnswerAdmission.Admitted(atMillis)
    }

    /**
     * A `premium_required` refusal latches the grant [live] was opened for and ends it, before anyone outside is told.
     *
     * Shared by an admitted acknowledgement and by one refused because its use was withheld (L-4e E2a): the latch is what stops
     * the session asking again under a grant the server refused, whichever of the two carried the refusal.
     */
    private fun settleRefusal(live: Connection, rejected: Map<String, TopicRejectionReason>) {
        if (rejected.values.none { it == TopicRejectionReason.PREMIUM_REQUIRED }) return
        refusedFor = live.fence
        if (runtimeKrxDesiredEnabled) retireKrxCapture(live, KrxRetirementReason.CONTEXT_ENDED)
        syncRuntimeKrxDesired(null, null)
        if (krxSession != null) cancelKrxBootstraps()
        endGraphAuthority(TopicGraphEventReason.PREMIUM_REFUSED)
        end(live, TopicDisconnectCause.DELIBERATE)
        cancelReconnect()
    }

    /**
     * Retires the current grant after an observed identity loss.
     *
     * Callers run on the session's serial scope, either on the loop or in a command coroutine.
     * A bootstrap answer checks the current fence directly; connection inputs and command
     * admission pass `current()` before reaching this method. An `Access` replacing the fence
     * ends the old connection, so each caller holds the current session fence — a
     * `fence != owner` term would be a guard on a state that cannot arrive.
     *
     * The latch is what stops this grant being reopened; repeated retirement needs no further
     * cleanup, and `cancelReconnect` releases a pending timer *and* invalidates an event it has
     * already queued.
     */
    private fun retireIdentity(owner: TopicSessionFence) {
        if (identityLostFor == owner) return
        identityLostFor = owner
        if (runtimeKrxDesiredEnabled) retireKrxCapture(connection, KrxRetirementReason.CONTEXT_ENDED)
        syncRuntimeKrxDesired(null, null)
        if (krxSession != null) cancelKrxBootstraps()
        endGraphAuthority(TopicGraphEventReason.IDENTITY_RETIRED)
        connection?.takeIf { it.fence == owner }?.let {
            end(it, TopicDisconnectCause.DELIBERATE)
        }
        cancelReconnect()
    }

    /**
     * Whether a socket should be open at all.
     *
     * **Foreground is not one of the conditions**, deliberately. A rates screen that is merely
     * behind another app has not stopped wanting prices, and closing on every app switch buys a
     * reconnection — with its subscribe, its ACK and its delivery deadline — for each of them.
     * What foreground *is* for is the other direction. Coming back is a fresh trigger, so a
     * session that exhausted its ladder while away tries again — and it is also where a
     * connection that outlived one of its deadlines is noticed, because a socket that stopped
     * working while the app was suspended does **not** reliably announce itself as a dropped one.
     * Assuming it did is what left an expired connection standing. Found by review.
     */
    private fun wanted(): Boolean = sessionWanted() && useLifetime() != null

    /** [wanted] without the issuer: only what this session was told. Pure, so it cannot change inside one turn. */
    private fun sessionWanted(): Boolean =
        access && online && fence != null && desired.isNotEmpty() &&
            fence != refusedFor && fence != identityLostFor

    /**
     * A lifetime for a new protected use under the current fence, or null (L-4e E2a).
     *
     * New starts only. An existing connection or bootstrap keeps the lifetime it started with, and a new one succeeding does not
     * make that one valid again.
     */
    private fun useLifetime(): TopicUseLifetime? {
        val lifetime = if (runtimeKrxDesiredEnabled) {
            val signal = krxAccessSignals.get()
            val reader = krxSendReader
            val read = fence?.let { reader?.acquireWithKrx(it) }
            observeKrxSessionCapability(read?.krxSessionCapable == true)
            syncRuntimeKrxDesired(read?.session, read?.krxUse)
            krxReconciledSignal = signal
            // A reader-less legacy assembly still has its GENERAL authority; it cannot produce KRX metadata.
            if (reader == null) fence?.let(authority::acquire) else read?.lifetime
        } else fence?.let(authority::acquire)
        if (lifetime == null) endGraphAuthority(TopicGraphEventReason.USE_WITHHELD)
        return lifetime
    }

    /**
     * Whether a protected use under the session attributed to [attribution] may still run now (L-4e E2a).
     *
     * The session's own facts first, then the live identity — which can advance its generation, so it is not driven by an
     * attribution the pure checks already rule out — then the issuer.
     */
    private fun stillOwns(attribution: TopicUseAttribution): Boolean {
        if (attribution.sessionKey !== sessionKey) return false
        if (attribution.grantEpoch != grantEpoch) return false
        val owner = fence ?: return false
        if (!access || owner != attribution.owner) return false
        if (owner == refusedFor || owner == identityLostFor) return false
        if (!enforceLiveIdentity(owner)) return false
        val admitted = authority.admits(attribution.lifetime)
        if (!admitted) endGraphUse(attribution.lifetime)
        return admitted
    }

    /** Start once per new allowed Access; its answer is checked on the loop. */
    private fun startRestore(owner: TopicSessionFence) {
        val restore = restoreSeed ?: return
        // A refusal latch outlives a withdrawal of the same fence; reading its data would already be a protected use.
        if (owner == refusedFor || owner == identityLostFor) return
        val epoch = grantEpoch
        val requestId = ++nextRestoreRequestId
        val job = scope.launch {
            try {
                post(SessionInput.RestoreAnswered(epoch, owner, restore(owner)))
            } finally {
                post(SessionInput.RestoreSettled(requestId))
            }
        }
        restoresOut[requestId] = job
    }

    private fun reconsider(budgetIsFresh: Boolean) {
        if (!wanted()) {
            connection?.let { end(it, TopicDisconnectCause.DELIBERATE) }
            cancelReconnect()
            firstDeliveryOutstanding = false
            return
        }
        connection?.let { live ->
            // A connection keeps the use it opened under; a new start being possible does not make that one valid again.
            if (authority.admits(live.lifetime)) return
            endGraphUse(live.lifetime)
            end(live, TopicDisconnectCause.DELIBERATE)
        }
        // A lifecycle transition is a different trigger from the automatic ladder, and starts
        // again from zero — `TopicReconnectPolicy` says so, and a user who returns to a screen
        // should not inherit the exhaustion of a socket that failed while they were away.
        if (budgetIsFresh) reconnectAttempt = 0
        cancelReconnect()
        open()
    }

    /**
     * Asks again what an access revision under the same context may have changed, and changes only that (L-4e E2b).
     *
     * Not a lifecycle trigger: nothing pending is cancelled or brought forward, and no budget is reset.
     * - A connection whose use is no longer admitted ends, as at any other boundary.
     * - A new start that has become possible goes on the ladder, one rung reserved as any reconnection reserves it — a hold coming
     *   and going must not open a socket per flap. A re-approved grant uses the ladder even before the first actual attempt.
     *   Otherwise, a session that never attempted a connection opens at once: the held `Access` or `Online` already owed that start.
     * - The plan carries on under the same grant: only what is still owed is issued, each under its own new use.
     */
    private fun reevaluateAccess() {
        val live = connection
        val admitted = live?.let { authority.admits(it.lifetime) }
        // OFF adds no B pull. The A1 discovery hint also lets an enabled p=0 session
        // discover its first permit. Reconcile without a WS connection too: its REST
        // delay/token/body can still be live during reconnect backoff.
        val signal = krxAccessSignals.get()
        val owner = fence
        if (!runtimeKrxDesiredEnabled) reconcileKrxMemory()
        if ((runtimeKrxDesiredEnabled || krxSession != null || krxSessionCapabilityObserved) &&
            owner != null && krxReconciledSignal != signal
        ) {
            krxSendReader?.acquireWithKrx(owner)?.let {
                observeKrxSessionCapability(it.krxSessionCapable)
                observeKrxRead(it.session, it.krxUse)
            }
            krxReconciledSignal = signal
        }
        if (live != null && admitted == false) {
            endGraphUse(live.lifetime)
            end(live, TopicDisconnectCause.DELIBERATE)
        }
        if (connection == null && reconnectJob == null && wanted()) {
            if (everAttempted || reapprovedEpoch == grantEpoch) scheduleReconnect() else open()
        }
        pumpBootstraps()
        if (krxSession != null) reevaluateKrxPermit()
    }

    private fun open(recoveryState: TopicRecoveryDisplay = TopicRecoveryDisplay.Connecting) {
        // Acquired before anything is numbered or opened: a publication between `wanted()` and here does not open a socket.
        val lifetime = useLifetime() ?: run {
            // A retry already reset the ladder. A hold released before publication must not restore the old Exhausted display.
            recovery = TopicRecoveryDisplay.None
            return
        }
        openGraphAuthority(lifetime)
        recovery = recoveryState
        val number = ++generation
        val capturedGraphAuthority = graphAuthority
        resetCachedRefresh()
        val firstAttempt = !everAttempted
        everAttempted = true
        firstDeliveryOutstanding = true
        val transport = try {
            connect(number)
        } catch (refused: Throwable) {
            // `TopicTransport.open` reports a factory failure twice — a `Failed` event *and* the
            // exception it rethrows — and counting both would spend two rungs of the ladder for
            // one attempt. Only one of them can reach this session: the transport is never handed
            // back, so nothing collects its events, and the exception is the whole report.
            if (authority.admits(lifetime)) {
                offerGraphInterruption(
                    TopicGraphEventKind.CONNECTION_CREATION_FAILED,
                    null,
                    capturedGraphAuthority,
                    desired,
                    TopicGraphPath.WS,
                    number
                )
            }
            // Asked again rather than trusting the lifetime just acquired: the issuer can publish while `connect` runs.
            // If that answer withholds a start, a release before publication must not show the failed attempt still connecting.
            if (wanted()) scheduleReconnect() else recovery = TopicRecoveryDisplay.None
            return
        }
        val live = Connection(number, transport, fence ?: return, lifetime, firstAttempt, capturedGraphAuthority)
        connection = live
        live.timers += scope.launch {
            transport.events.collect { post(SessionInput.Transport(number, it)) }
        }
        live.connectDueAtMillis = clock.nowMillis() + CONNECT_TIMEOUT.inWholeMilliseconds
        live.timers += after(CONNECT_TIMEOUT) { post(SessionInput.ConnectOverdue(number)) }
        // Under a re-approved grant this connection is what lets automatic bootstraps go (L-4e E5): whatever path opened it.
        if (reapprovedEpoch == grantEpoch) pumpBootstraps()
    }

    private fun onTransportEvent(live: Connection, event: TopicTransportEvent) {
        when (event) {
            TopicTransportEvent.Opened -> {
                // A socket that opens after its own deadline is late, not open. Accepting it
                // silently disarmed the timeout, because that one only fires while `!opened`.
                // Found by review.
                if (clock.nowMillis() >= live.connectDueAtMillis) {
                    end(live, TopicDisconnectCause.UNEXPECTED)
                    return
                }
                live.opened = true
                recovery = TopicRecoveryDisplay.None
                live.timers += after(TopicReconnectPolicy.STABILITY_RESET) {
                    post(SessionInput.StableFor(live.generation))
                }
                // A first connection asks at once; a reconnection spreads, because every client
                // that lost the same server comes back at the same moment.
                val spread = if (live.firstAttempt) Duration.ZERO else resubscribeJitter()
                live.timers += after(spread) { post(SessionInput.SubscribeDue(live.generation)) }
                startKeepAlive(live)
            }

            is TopicTransportEvent.Received -> onFrame(live, event.frame)

            // The connection survives one frame it could not read (D11) — and the two things the
            // transport was careful to keep are handed on rather than ending here. What is left
            // out is the body and the exception's message, both of which quote the frame back;
            // what travels is how long it was and which exception class refused it. Found by
            // review.
            is TopicTransportEvent.Undecodable -> onUndecodable(event.length, event.failure)

            is TopicTransportEvent.Closed -> end(live, TopicDisconnectCause.UNEXPECTED)
            is TopicTransportEvent.Failed -> end(live, TopicDisconnectCause.UNEXPECTED)
        }
    }

    private fun onFrame(live: Connection, frame: DecodedTopicFrame) {
        when (frame) {
            // Handed to every running command, because the coordinator does not know whose
            // answer this is — each one checks the `request_id` against its own and ignores the
            // rest. One place makes that judgment, and it is the place that sent the request.
            is DecodedTopicFrame.Acknowledgement,
            is DecodedTopicFrame.RequestFailure ->
                live.commands.values.toList().forEach { it.command.deliver(frame) }

            is DecodedTopicFrame.Tether ->
                receive(live, TopicCatalogue.TETHER, frame.value.data.allEntries)

            is DecodedTopicFrame.Fx ->
                receive(live, frame.value.topic, frame.value.data.allEntries)

            is DecodedTopicFrame.Dxy -> receiveIndex(live, frame.value)

            // OFF keeps the original drop. ON requires a successfully sent, accepted capture;
            // an early frame is discarded without buffering or receive evidence.
            is DecodedTopicFrame.Krx -> if (krxSession != null) receiveKrx(live, frame)

            // Keep-alive only. The pong deadline is cleared by a pong, and not by any frame that
            // happens to arrive: a server that streams prices while its control plane is wedged
            // is exactly what the deadline is for.
            // A pong that arrives after its deadline is a late answer, not an answer. The
            // deadline is absolute, so sleep does not buy the peer more time to reply in.
            DecodedTopicFrame.Pong -> {
                val due = live.pongDueAtMillis
                if (due != null && clock.nowMillis() < due) live.pongAnswered = true
            }

            // The legacy payload (I1), and anything this build does not model.
            DecodedTopicFrame.NotTopic -> Unit
            is DecodedTopicFrame.Unsupported -> Unit
        }
    }

    /**
     * Whether a data frame for [topic] may be applied at all.
     *
     * iOS asks the same three questions before it touches a topic's data
     * (`WebSocketService.swift` `canAcceptTopicFrame`): is it wanted, was it refused, and did the
     * credential fail. The two that were missing here let a topic the server had already refused,
     * or one arriving after an `invalid_token`, count as delivery — the watchdog cannot tell that
     * frame from a good one.
     *
     * The lease is the fourth, and it is **this side's own question**: an expiry the client has
     * already reached is a permission it no longer believes in, whatever the socket keeps sending.
     * It is not a new behaviour — [enforceLeaseExpiry] is the same enforcement the expiry timer,
     * the foreground return, the renewal and the acknowledgement already reach; a frame is simply
     * another thing that can arrive first. iOS enforces from its timer and its foreground return
     * only, so this side notices the same fact sooner.
     *
     * **The two deadlines need not coincide.** The server filters expired leases before
     * publishing (`app/topic_dispatcher.py:280`), but it floors the duration it puts on the wire
     * (`:77`) while this side counts from when the acknowledgement is processed, and the deadline is
     * read from a clock that counts sleep while the timer waiting for it is a relative wait that
     * does not (`TopicRequestPolicy.kt:17-25`). Which side is ahead, and by how much, is not
     * something measured here.
     *
     * The rejection read here is the store's, and an acknowledgement listing the topic as active
     * clears it (`TopicSubscriptionState.kt:250`).
     */
    private fun accepts(live: Connection, topic: String): Boolean {
        if (topic !in desired) return false
        // After the cheap, pure check: `liveIdentity` reconciles Firebase with the auth tracker
        // and can advance its generation, so a frame this session was never going to consume
        // must not be what drives it.
        if (!enforceLiveIdentity(live.fence)) return false
        // Ended rather than refused, as an identity loss is: refusing frame after frame on a standing socket would starve the
        // delivery evidence and let D14 file a withheld use as a topic gone quiet (L-4e E2a).
        if (!authority.admits(live.lifetime)) {
            endGraphUse(live.lifetime)
            end(live, TopicDisconnectCause.DELIBERATE)
            return false
        }
        if (enforceLeaseExpiry(live)) return false
        val snapshot = store.snapshot
        if (snapshot.authResolution == TopicAuthResolution.FAILED) return false
        return snapshot.stateFor(topic).rejection == null
    }

    /**
     * A data frame becomes prices and, if any of it survived, one unit of receive evidence.
     *
     * The order matters and there is nothing suspending in the middle of it: sanitise, merge,
     * then record. A frame whose every entry failed validation is not a delivery — it is a
     * publisher fault that would otherwise satisfy the very watchdog meant to notice it. A frame
     * that merged nothing because everything in it was older **is** a delivery: the socket
     * answered, which is all the generation counts.
     */
    private fun receive(live: Connection, topic: String, entries: List<TopicSourceEntry>) {
        if (!accepts(live, topic)) return
        val validated = entries.mapNotNull { entry -> entry.toQuote()?.let { entry to it } }
        val quotes: List<TopicQuote> = validated.map { it.second }
        // No usable price, no delivery — whichever way the payload got that way. The narrow case
        // that decides it is a tether frame carrying only `usd_krw_futures`: D8 took that field
        // out of the DTO, so it is swallowed as an unknown key and what arrives here is
        // indistinguishable from an empty snapshot. `ANDROID_V2_PLAN.md` D14 says KRX must not
        // satisfy tether delivery, and since the two cannot be told apart, neither counts.
        // Found by review.
        if (quotes.isEmpty()) return
        offerGraphObservations(
            topic,
            TopicGraphPath.WS,
            TopicUseAttribution(sessionKey, live.fence, grantEpoch, live.lifetime),
            live.generation,
            graphQuoteCandidates(validated)
        )
        val held = _rates.value
        val merged = held.merge(quotes)
        _rates.value = merged
        offerAdopted(held, merged)
        store.recordFrame(topic)
        recordDelivery(evidenceFor(topic), clock.nowMillis())
        resolveCachedRefresh(live.lifetime)
    }

    private fun receiveIndex(live: Connection, message: DxyTopicMessage) {
        if (!accepts(live, TopicCatalogue.DXY)) return
        // The index has one slot rather than a list, so "everything failed validation" and
        // "nothing arrived" are the same frame here: either way there is no reading to record.
        val index = message.data.dxy.toDollarIndex() ?: return
        offerGraphObservations(
            TopicCatalogue.DXY,
            TopicGraphPath.WS,
            TopicUseAttribution(sessionKey, live.fence, grantEpoch, live.lifetime),
            live.generation,
            graphIndexCandidates(message.data.dxy)
        )
        val held = _rates.value
        val merged = held.merge(index)
        _rates.value = merged
        offerAdopted(held, merged)
        store.recordFrame(TopicCatalogue.DXY)
        resolveCachedRefresh(live.lifetime)
    }

    /** Keep wire order and both clocks; the KRX exclusion belongs only to observations. */
    private fun graphQuoteCandidates(validated: List<Pair<TopicSourceEntry, TopicQuote>>): List<TopicGraphCandidate> =
        validated.mapNotNull { (entry, _) ->
            if (entry.source == "krx" || entry.asset == "usd-krw-futures") null
            else TopicGraphCandidate.Quote(entry.source, entry.asset, entry.rate, entry.timestamp, entry.rateChangedAt)
        }

    /** Called only after the same entry passed toDollarIndex; retain its wire clock and supplier. */
    private fun graphIndexCandidates(entry: DxySpotEntry): List<TopicGraphCandidate> =
        listOf(TopicGraphCandidate.DollarIndex(entry.rate, entry.timestamp, entry.source))

    /** Only actual starts call this; wanted() probing never opens a graph authority. */
    private fun openGraphAuthority(lifetime: TopicUseLifetime) {
        graphAuthority?.let { opened ->
            if (opened.lifetime == lifetime) return
            // A different lifetime proves an intervening hold, even if its revision never reached the loop.
            endGraphAuthority(TopicGraphEventReason.USE_WITHHELD)
        }
        val owner = fence ?: return
        val captured = TopicGraphAuthority(sessionKey, owner, grantEpoch, lifetime)
        graphKrxSource = graphKrxSource?.takeIf {
            it.owner == owner && it.grantEpoch == grantEpoch && it.lifetime == lifetime
        }
        graphAuthority = captured
        graphDeliveryGaps.clear()
        desired.forEach { topic -> graphPaths.forEach { path -> graphDeliveryGaps += topic to path } }
        offerGraphContinuity(
            if (graphAuthorityHasEnded) TopicGraphEventKind.ACCESS_RESUMED else TopicGraphEventKind.INITIAL,
            null,
            captured
        )
    }

    /** Remember only an already-issued original; source/fact admission stays at the caller's boundary. */
    private fun rememberKrxGraphSource(
        stamp: KrxGraphStamp?,
        owner: TopicSessionFence,
        sourceGrantEpoch: Long,
        lifetime: TopicUseLifetime
    ) {
        if (stamp == null || stamp.scope.owner != owner || stamp.scope.use.lifetime != lifetime) return
        val held = graphKrxSource?.krxGraphStamp
        // Late old ACKs/completions cannot overwrite a later known source, including across lifetimes.
        if (held != null && stamp.issueSequence <= held.issueSequence) return
        graphKrxSource = TopicGraphAuthority(sessionKey, owner, sourceGrantEpoch, lifetime, stamp)
    }

    /** Select already-known sources only from the authority's original owner and use. */
    private fun originalKrxGraphStamp(original: TopicGraphAuthority, live: Connection?): KrxGraphStamp? {
        val ws = live?.takeIf {
            it.graphAuthority === original && it.fence == original.owner && it.lifetime == original.lifetime
        }?.krxActive?.takeIf { it.grantEpoch == original.grantEpoch }?.graphStamp
        val knownSource = graphKrxSource?.takeIf {
            it.owner == original.owner && it.grantEpoch == original.grantEpoch && it.lifetime == original.lifetime
        }?.krxGraphStamp
        return listOfNotNull(ws, knownSource).filter {
            it.scope.owner == original.owner && it.scope.use.lifetime == original.lifetime
        }.maxByOrNull { it.issueSequence }
    }

    /** Freeze known sources before releasing pointers; never acquire or infer a replacement use. */
    private fun withOriginalKrxGraphSource(original: TopicGraphAuthority): TopicGraphAuthority {
        val stamp = listOfNotNull(originalKrxGraphStamp(original, connection), original.krxGraphStamp).filter {
            it.scope.owner == original.owner && it.scope.use.lifetime == original.lifetime
        }.maxByOrNull { it.issueSequence } ?: return original
        return TopicGraphAuthority(original.sessionKey, original.owner, original.grantEpoch, original.lifetime, stamp)
    }

    private fun originalKrxGraphWsStamp(live: Connection, topics: Set<String>): KrxGraphStamp? {
        if (topics.none(TopicCatalogue::carriesKrx)) return null
        val original = live.graphAuthority ?: return null
        return originalKrxGraphStamp(original, live)
    }

    /** Close before offering: rejection or failure cannot keep the ended authority open. */
    private fun endGraphAuthority(reason: TopicGraphEventReason): TopicGraphAuthority? {
        val captured = withOriginalKrxGraphSource(graphAuthority ?: return null)
        graphAuthority = null
        if (graphKrxSource?.let {
                it.owner == captured.owner && it.grantEpoch == captured.grantEpoch && it.lifetime == captured.lifetime
            } == true) graphKrxSource = null
        graphAuthorityHasEnded = true
        offerGraphContinuity(TopicGraphEventKind.AUTHORITY_ENDED, reason, captured)
        return captured
    }

    /** A late denial of an old use cannot end the authority a newer use opened. */
    private fun endGraphUse(lifetime: TopicUseLifetime) {
        if (graphAuthority?.lifetime == lifetime) endGraphAuthority(TopicGraphEventReason.USE_WITHHELD)
    }

    private fun offerGraphContinuity(
        kind: TopicGraphEventKind,
        reason: TopicGraphEventReason?,
        authority: TopicGraphAuthority,
        topics: Set<String> = desired,
        paths: Set<TopicGraphPath> = graphPaths,
        connectionGeneration: Long? = null,
        payload: TopicGraphEventPayload? = null,
        krxGraphStamp: KrxGraphStamp? = authority.krxGraphStamp
    ) {
        // Only a fact's source may supply provenance; unknown authority is never filled from current captures.
        val original = if (krxGraphStamp == null || krxGraphStamp == authority.krxGraphStamp) authority
        else TopicGraphAuthority(authority.sessionKey, authority.owner, authority.grantEpoch,
            authority.lifetime, krxGraphStamp)
        offerGraphInput(
            TopicGraphInput.Continuity(
                ++graphSequence, kind, reason, topics.toSet(), paths.toSet(), original,
                connectionGeneration, wallClock(), payload
            )
        )
    }

    /** Open the affected pairs before offering; sink acceptance cannot decide continuity. */
    private fun offerGraphInterruption(
        kind: TopicGraphEventKind,
        reason: TopicGraphEventReason?,
        captured: TopicGraphAuthority?,
        topics: Set<String>,
        path: TopicGraphPath,
        connectionGeneration: Long?,
        payload: TopicGraphEventPayload? = null,
        krxGraphStamp: KrxGraphStamp? = captured?.krxGraphStamp
    ) {
        if (captured == null || graphAuthority !== captured) return
        topics.forEach { graphDeliveryGaps += it to path }
        offerGraphContinuity(kind, reason, captured, topics, setOf(path), connectionGeneration, payload, krxGraphStamp)
    }

    private fun offerGraphWsInterruption(
        live: Connection,
        reason: TopicGraphEventReason,
        topics: Set<String>,
        payload: TopicGraphEventPayload? = null,
        krxGraphStamp: KrxGraphStamp? = originalKrxGraphWsStamp(live, topics)
    ) {
        offerGraphInterruption(
            TopicGraphEventKind.DELIVERY_INTERRUPTED, reason, live.graphAuthority,
            topics, TopicGraphPath.WS, live.generation, payload, krxGraphStamp
        )
    }

    private fun offerGraphAcknowledgement(
        live: Connection,
        ack: TopicCommandAcknowledgement,
        before: TopicSubscriptionSnapshot,
        krxGraphStamp: KrxGraphStamp?
    ) {
        val captured = live.graphAuthority ?: return
        val after = store.snapshot
        val confirmed = after.topics.filterValues { it.confirmed }.keys.toSet()
        val removed = before.topics.filterValues { it.confirmed }.keys - confirmed
        val refusals = ack.rejected.filterKeys { topic ->
            !after.stateFor(topic).confirmed
        }.keys
        ((removed + refusals) intersect desired).forEach { graphDeliveryGaps += it to TopicGraphPath.WS }
        offerGraphContinuity(
            TopicGraphEventKind.ACK_ACTIVE_SET_CHANGED, null, captured,
            desired, setOf(TopicGraphPath.WS), live.generation,
            TopicGraphEventPayload.AckApplied(confirmed, ack.rejected.toMap()), krxGraphStamp
        )
        if (live.graphAuthFailurePending && ack.provesAuthentication) {
            live.graphAuthFailurePending = false
            offerGraphContinuity(
                TopicGraphEventKind.AUTH_RECOVERED, null, captured,
                desired, setOf(TopicGraphPath.WS), live.generation, krxGraphStamp = krxGraphStamp
            )
        }
    }

    private fun offerGraphAuthFailure(
        live: Connection,
        reason: TopicGraphEventReason,
        resolution: TopicAuthResolution
    ) {
        val captured = live.graphAuthority ?: return
        live.graphAuthFailurePending = true
        if (resolution == TopicAuthResolution.FAILED) {
            desired.forEach { graphDeliveryGaps += it to TopicGraphPath.WS }
        }
        offerGraphContinuity(
            TopicGraphEventKind.AUTH_FAILED, reason, captured,
            desired, setOf(TopicGraphPath.WS), live.generation,
            TopicGraphEventPayload.AuthFailure(resolution), originalKrxGraphWsStamp(live, desired)
        )
    }

    private fun offerGraphRestUndelivered(
        topic: String,
        outcome: TopicSnapshotOutcome,
        attribution: TopicUseAttribution,
        krxGraphStamp: KrxGraphStamp? = null
    ) {
        // Invalid KRX input creates no graph facts before S6-3. Its control callback still runs.
        if (krxSession != null && TopicCatalogue.carriesKrx(topic) && outcome is TopicSnapshotOutcome.Malformed) return
        rememberKrxGraphSource(krxGraphStamp, attribution.owner, attribution.grantEpoch, attribution.lifetime)
        val captured = graphAuthority ?: return
        if (!authority.admits(attribution.lifetime)) {
            endGraphUse(attribution.lifetime)
            return
        }
        val kind = when (outcome) {
            is TopicSnapshotOutcome.Delivered -> return
            TopicSnapshotOutcome.Dormant -> TopicGraphRestResultKind.DORMANT
            is TopicSnapshotOutcome.Unsupported -> TopicGraphRestResultKind.UNSUPPORTED
            TopicSnapshotOutcome.Degraded -> TopicGraphRestResultKind.DEGRADED
            TopicSnapshotOutcome.TemporarilyUnavailable -> TopicGraphRestResultKind.TEMPORARILY_UNAVAILABLE
            is TopicSnapshotOutcome.Refused -> TopicGraphRestResultKind.REFUSED
            is TopicSnapshotOutcome.Malformed -> TopicGraphRestResultKind.MALFORMED
            TopicSnapshotOutcome.TimedOut -> TopicGraphRestResultKind.TIMED_OUT
            is TopicSnapshotOutcome.Unreachable -> TopicGraphRestResultKind.UNREACHABLE
        }
        offerGraphInterruption(
            TopicGraphEventKind.DELIVERY_INTERRUPTED, TopicGraphEventReason.REST_UNDELIVERED,
            captured, setOf(topic), TopicGraphPath.REST_BOOTSTRAP, null,
            TopicGraphEventPayload.RestUndelivered(kind), krxGraphStamp
        )
    }

    private fun markSuspect(live: Connection, topic: String) {
        val before = store.snapshot.stateFor(topic).deliveryState
        store.markSuspect(topic)
        if (store.snapshot.stateFor(topic).deliveryState != before) {
            offerGraphWsInterruption(live, TopicGraphEventReason.DELIVERY_SUSPECT, setOf(topic))
        }
    }

    private fun markDegraded(live: Connection, topic: String) {
        store.markDegraded(topic)
        offerGraphWsInterruption(live, TopicGraphEventReason.DELIVERY_DEGRADED, setOf(topic))
    }

    private fun offerKrxGraphObservations(
        topic: String,
        path: TopicGraphPath,
        attribution: TopicUseAttribution,
        connectionGeneration: Long?,
        entries: List<TopicSourceEntry>,
        stamp: KrxGraphStamp?
    ) {
        if (stamp == null) return
        val candidates = entries.filter { it.source == "krx" && it.asset == "usd-krw-futures" && it.toQuote() != null }
            .map { TopicGraphCandidate.Quote(it.source, it.asset, it.rate, it.timestamp, it.rateChangedAt) }
        if (candidates.isEmpty()) return
        rememberKrxGraphSource(stamp, attribution.owner, attribution.grantEpoch, attribution.lifetime)
        if (graphDeliveryGaps.remove(topic to path)) {
            offerGraphContinuity(TopicGraphEventKind.DELIVERY_RESUMED, null,
                TopicGraphAuthority(attribution.sessionKey, attribution.owner, attribution.grantEpoch,
                    attribution.lifetime, stamp), setOf(topic), setOf(path), connectionGeneration)
        }
        offerGraphInput(TopicGraphInput.Observations(++graphSequence, topic, path, attribution,
            connectionGeneration, candidates, stamp))
    }

    private fun offerGraphObservations(
        topic: String,
        path: TopicGraphPath,
        attribution: TopicUseAttribution,
        connectionGeneration: Long?,
        candidates: List<TopicGraphCandidate>
    ) {
        if (candidates.isEmpty()) return
        // The input already passed its original admission. No new authority queries for graph hand-over.
        if (graphDeliveryGaps.remove(topic to path)) {
            offerGraphContinuity(
                TopicGraphEventKind.DELIVERY_RESUMED,
                null,
                TopicGraphAuthority(attribution.sessionKey, attribution.owner, attribution.grantEpoch, attribution.lifetime),
                setOf(topic),
                setOf(path),
                connectionGeneration
            )
        }
        offerGraphInput(TopicGraphInput.Observations(++graphSequence, topic, path, attribution, connectionGeneration, candidates))
    }

    /**
     * The ledger's own all-or-nothing purge, then the view it leaves (S4 CUT-CC2a). A selector exception or a rejected
     * retirement goes back to the caller and leaves the session running; the ledger has changed nothing.
     */
    private fun purgeGraphLossOnLoop(input: SessionInput.GraphLossPurge) {
        val removed = try {
            graphLossLedger.purge(input.selects, input.retirement)
        } catch (failure: Throwable) {
            input.reply.completeExceptionally(failure)
            return
        }
        _graphLoss.value = graphLossLedger.view
        input.reply.complete(if (removed) GraphLossReceipt.Removed else GraphLossReceipt.CheckedEmpty)
    }

    private suspend fun retireOutsideOnLoop(input: SessionInput.KeepRetirement) {
        try {
            val current = input.confirm()
            if (!current || input.caller?.isActive == false) {
                input.reply.complete(keepPremiseChanged())
                return
            }
            currentCoroutineContext().ensureActive()
            val keep = input.keep
            val user = keep.axis == PurgeScope.USER
            val plan = if (user) null else krxMemorySnapshot?.invoke()?.let { KrxGraphPurgePlan.forKeep(keep, it) }
            if (!user && plan == null) {
                input.reply.complete(PurgeResult.Deferred("Topic session capability premise is unconfirmed"))
                return
            }
            val scoped = retireOriginalsOutside(keep, plan)
            val lossCleared = if (plan == null) {
                val original = fence?.let { owner -> owner.userAccessEpoch?.let { GraphDataScope(owner.identity.uid, it) } }
                graphLossLedger.retireOutside(keep::selectsUser, original)
            } else {
                val loss = graphLossLedger.purgeKrxMemory(plan)
                !loss.unresolved && !graphLossLedger.hasOutsideOriginals(plan)
            }
            _graphLoss.value = graphLossLedger.view
            publishState()
            input.reply.complete(if (scoped && lossCleared) PurgeResult.Completed
                else PurgeResult.Deferred("Topic session has unresolved originals or loss"))
        } catch (cancelled: CancellationException) {
            input.reply.cancel(cancelled)
            throw cancelled
        } catch (failure: Throwable) {
            input.reply.complete(PurgeResult.Failed(failure))
        }
    }

    private fun retireOriginalsOutside(keep: SettlementKeep, plan: KrxGraphPurgePlan?): Boolean {
        var unresolved = hasUnscopedKrxRates() || (krxCanonicalScope == null && store.snapshot.stateFor(krxTopic).confirmed)
        fun selects(original: KrxMemoryScope): Boolean {
            val decision = if (plan != null) plan.classifyOriginal(original) else {
                val uid = original.owner.identity.uid
                val epoch = original.owner.userAccessEpoch
                when {
                    uid.isBlank() || epoch.isNullOrBlank() -> KrxGraphPurgeDecision.UNRESOLVED
                    keep.selectsUser(GraphDataScope(uid, epoch)) -> KrxGraphPurgeDecision.REMOVE
                    else -> KrxGraphPurgeDecision.KEEP
                }
            }
            if (decision == KrxGraphPurgeDecision.UNRESOLVED) unresolved = true
            return decision == KrxGraphPurgeDecision.REMOVE
        }
        val held = listOfNotNull(krxDisplayScope, krxLiveScope, krxCanonicalScope).filterTo(linkedSetOf(), ::selects)
        val live = connection
        if (live != null) {
            live.krxPending?.let { pending ->
                val capture = pending.capture
                if (selects(krxMemoryScope(live.fence, capture.use, capture.stamp))) {
                    retireKrxPending(live, pending)
                    live.krxPending = null
                    val running = live.commands[capture.commandId]
                    if (running?.krxSource == KrxAttemptSource.PERMIT) {
                        running.job?.cancel()
                        releaseControlLane(live, capture.commandId)
                    }
                }
            }
            live.krxActive?.let { capture ->
                if (selects(krxMemoryScope(live.fence, capture.use, capture.stamp))) retireKrxActive(live)
            }
        }
        krxWsReceipt?.let { receipt -> if (selects(receipt.original)) krxWsReceipt = null }
        fun selectsUse(use: KrxUseLifetime, stamp: KrxSessionStamp?): Boolean {
            val original = fence?.takeIf { it.grant == use.lifetime.grant }
            if (original != null && stamp != null) return selects(krxMemoryScope(original, use, stamp))
            unresolved = true
            return false
        }
        stagedKrxBootstrapRead?.let { read ->
            if (read.krxUse?.let { selectsUse(it, read.session) } == true) stagedKrxBootstrapRead = null
        }
        if (krxBootstrapOwed?.let { selectsUse(it.use, krxSession) } == true) krxBootstrapOwed = null
        if (krxEffectiveUse?.let { selectsUse(it, krxSession) } == true) {
            krxEffectiveUse = null
            cancelKrxBootstraps()
        }

        val retiredIssues = krxRestIssues.values.filter { selects(krxMemoryScope(it.owner, it.use, it.stamp)) }
        retiredIssues.forEach {
            krxRestIssues.remove(it.requestId)
            bootstrapsOut.remove(it.requestId)?.job?.cancel()
        }
        applyKrxMemoryCleanup(KrxMemorySelection(
            if (plan == null) KrxMemoryCause.USER_END else KrxMemoryCause.CAPABILITY_END, held, unresolved
        ))
        val remainder = listOfNotNull(krxDisplayScope, krxLiveScope, krxCanonicalScope).any(::selects)
        return !unresolved && !remainder
    }

    private fun purgeKrxGraphLossOnLoop(plan: KrxGraphPurgePlan) {
        if (graphLossPurgePlans.none { it.sameProof(plan) }) graphLossPurgePlans += plan
        retryKrxGraphLossOnLoop()
    }

    /** Retries only during a real loop turn, with the original immutable evidence and no supplier read. */
    private fun retryKrxGraphLossOnLoop() {
        if (graphLossPurgePlans.isEmpty()) return
        var outcome = KrxGraphPurgeOutcome(false, unresolvedGraphLossCutoff != null)
        var failure: Throwable? = null
        var accessRevision = 0L
        var cutoffRevision = unresolvedGraphLossCutoff ?: 0L
        val remaining = mutableListOf<KrxGraphPurgePlan>()
        for (plan in graphLossPurgePlans) {
            accessRevision = maxOf(accessRevision, plan.accessRevision)
            cutoffRevision = maxOf(cutoffRevision, plan.cutoffRevision)
            try {
                val result = graphLossLedger.purgeKrxMemory(plan)
                outcome += result
                _graphLoss.value = graphLossLedger.view
                if (result.unresolved) remaining += plan
            } catch (cancelled: CancellationException) {
                lastGraphLossPurge = KrxGraphPurgeState(accessRevision, cutoffRevision, outcome, cancelled)
                throw cancelled
            } catch (problem: Throwable) {
                remaining += plan
                if (failure == null) failure = problem
            }
        }
        graphLossPurgePlans.clear()
        graphLossPurgePlans.addAll(remaining)
        lastGraphLossPurge = KrxGraphPurgeState(accessRevision, cutoffRevision, outcome, failure)
    }

    /** Only the sink call is guarded: hand-over failure never decides price processing. */
    private fun offerGraphInput(input: TopicGraphInput) {
        val offer = try {
            graphSink.tryOffer(input)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            TopicGraphOffer.FAILED
        }
        when (offer) {
            TopicGraphOffer.ENQUEUED, TopicGraphOffer.DORMANT -> Unit
            TopicGraphOffer.FULL, TopicGraphOffer.CLOSED, TopicGraphOffer.FAILED -> {
                // S4 CUT-CC2a: before any purge every loss here is recorded — sequences only rise — so the view is the
                // former cumulative one, field for field.
                if (graphLossLedger.record(input, offer, wallClock())) _graphLoss.value = graphLossLedger.view
            }
        }
    }

    /** Keeps only live changes adopted by the display in this grant. */
    private fun offerAdopted(held: TopicRates, merged: TopicRates) {
        val changedQuotes = merged.quotes.filter { (key, quote) -> held.quotes[key] != quote }.values.toList()
        val changedIndex = merged.dollarIndex?.takeIf { it != held.dollarIndex }
        if (changedQuotes.isEmpty() && changedIndex == null) return

        liveRates = liveRates.merge(changedQuotes)
        if (changedIndex != null) liveRates = liveRates.merge(changedIndex)

        val owner = fence ?: return
        val epoch = owner.userAccessEpoch ?: return
        val persistent = if (krxSession == null) liveRates else
            liveRates.copy(quotes = liveRates.quotes.filterKeys { it.source != "krx" && it.asset != "usd-krw-futures" })
        offerLive?.invoke(owner.identity.uid, epoch, persistent)
    }

    // ---- subscribing ----------------------------------------------------------------------

    private fun retryTopicsOnLoop(owner: TopicDisplayOwner, tab: FreeTab) {
        val held = fence ?: return
        if (owner.identity != held.identity || owner.grantEpoch != grantEpoch) return
        val live = connection ?: return
        val eligible = store.snapshot.manualRetryTopics
        val shown = TopicBootstrapOrder.bootstrapShownBy(tab)
        val krx = krxTopic.takeIf {
            krxSession != null && krxEffectiveUse != null && (tab == FreeTab.USD || tab == FreeTab.TETHER)
        }
        val requested = (shown + listOfNotNull(krx)).filterTo(linkedSetOf()) { topic ->
            topic in desired && topic in eligible && !manualAcknowledgementOutstanding(live, topic)
        }
        if (requested.isEmpty()) return
        if (!manualAdmitted(live, owner.grantEpoch)) return
        live.manualPending += requested
        startPendingManual(live)
    }

    /** Uses the connection's original lifetime; a hold/release never grants this work a replacement use. */
    private fun manualAdmitted(live: Connection, expectedGrantEpoch: Long): Boolean {
        if (stopped || !scope.isActive || current(live.generation) !== live || !live.opened) return false
        if (expectedGrantEpoch != grantEpoch || live.fence != fence || !sessionWanted()) return false
        if (!enforceLiveIdentity(live.fence)) return false
        if (!authority.admits(live.lifetime)) {
            endGraphUse(live.lifetime)
            end(live, TopicDisconnectCause.DELIBERATE)
            return false
        }
        return !enforceLeaseExpiry(live)
    }

    private fun manualAcknowledgementOutstanding(live: Connection, topic: String): Boolean {
        val owner = live.manualOwners[topic] ?: return false
        return live.commands[owner]?.manual?.awaitingAcknowledgement == true
    }

    private fun startPendingManual(live: Connection) {
        if (live.manualPending.isEmpty() || !manualAdmitted(live, grantEpoch)) return
        // A free lane may still have an earlier start queued in ControlLaneFree. Inline input must observe that order too.
        if (live.controlOwner != null || live.renewalDeferred || live.revalidationDeferred) return
        reconsiderRecovery(live)
        if (live.controlOwner != null || live.renewalDeferred || live.revalidationDeferred || live.recoveryReopenDeferred) return
        if (!manualAdmitted(live, grantEpoch)) return

        val before = store.snapshot
        val eligible = before.manualRetryTopics
        val targets = live.manualPending.filterTo(linkedSetOf()) { topic ->
            topic in desired && topic in eligible && !manualAcknowledgementOutstanding(live, topic)
        }
        live.manualPending.clear()
        if (targets.isEmpty()) return
        val entries = targets.associateWith { before.stateFor(it).receiveGeneration }
        store.openRejectedTopics(TopicRetryTrigger.Manual, requestedTopics = targets)
        val manual = beginManual(live, targets, entries)
        startCommand(live, TopicCommandPurpose.REVALIDATION, manual = manual) { emptySet() }
    }

    /** Only still-owed delivery is moved; restoration belongs to this registration, never to an ended predecessor. */
    private fun beginManual(live: Connection, targets: Set<String>, entries: Map<String, Long>): ManualRetryContext {
        val opened = store.snapshot
        val delivery = targets.filterTo(mutableSetOf()) { opened.stateFor(it).receiveGeneration <= entries.getValue(it) }
        val inheritsAutomaticTether = live.revalidationOwner != null
        val previous = mutableMapOf<String, TopicSubscriptionState>()
        val automaticAbort = mutableSetOf<String>()
        delivery.forEach { topic ->
            val state = opened.stateFor(topic)
            when (state.deliveryState) {
                TopicDeliveryState.DEGRADED, TopicDeliveryState.SUSPECT -> previous[topic] = state
                TopicDeliveryState.REVALIDATING -> {
                    val predecessor = live.manualOwners[topic]?.let { live.commands[it]?.manual }
                    predecessor?.previousDelivery?.get(topic)?.let { previous[topic] = it }
                    if (predecessor?.automaticAbort?.contains(topic) == true ||
                        topic == TopicCatalogue.TETHER && inheritsAutomaticTether
                    ) {
                        automaticAbort += topic
                    }
                }
                else -> Unit
            }
        }
        store.beginManualRevalidation(delivery)
        return ManualRetryContext(grantEpoch, targets.toSet(), entries, previous.toMap(), automaticAbort.toSet())
    }

    /** Registered intent survives its own open/start transitions; only current authority, ownership and topic facts narrow it. */
    private fun manualScope(live: Connection, commandId: Long, manual: ManualRetryContext): Set<String> {
        if (!manualAdmitted(live, manual.grantEpoch)) return emptySet()
        val snapshot = store.snapshot
        return manual.targets.filterTo(linkedSetOf()) { topic ->
            val state = snapshot.stateFor(topic)
            live.manualOwners[topic] == commandId && topic in desired && state.desired && state.rejection == null
        }
    }

    /** Re-read at application: an enqueued silence or abort cannot overwrite a new receipt or a new episode. */
    private fun manualResultStillOwed(live: Connection, commandId: Long, manual: ManualRetryContext, topic: String): Boolean {
        if (live.manualOwners[topic] != commandId) return false
        val state = store.snapshot.stateFor(topic)
        val entry = manual.entryReceiveGeneration[topic]
        return topic in desired && state.desired && state.rejection == null &&
            (entry == null || state.receiveGeneration <= entry)
    }

    private fun applyManualAcknowledgement(
        live: Connection,
        commandId: Long,
        manual: ManualRetryContext,
        ack: TopicCommandAcknowledgement
    ) {
        manual.awaitingAcknowledgement = false
        // The command just passed answer admission, and nothing has suspended. Preserve its refusal/lease ordering.
        if (current(live.generation) !== live) return
        (manual.targets intersect ack.missing).forEach { topic ->
            if (manualResultStillOwed(live, commandId, manual, topic)) markDegraded(live, topic)
        }
        // Rejection and missing ACK results are final for these targets; a later batch may take them immediately.
        (manual.targets intersect (ack.rejected.keys + ack.missing)).forEach { topic ->
            if (live.manualOwners[topic] == commandId) live.manualOwners.remove(topic)
        }
    }

    private fun finishManual(live: Connection, commandId: Long, manual: ManualRetryContext, outcome: TopicCommandOutcome) {
        if (!manualAdmitted(live, manual.grantEpoch)) return
        val degraded = when (outcome) {
            is TopicCommandOutcome.Acknowledged -> outcome.silent
            is TopicCommandOutcome.Stopped -> if (outcome.reason == TopicWholeRequestDecision.Stop.Reason.BUDGET_SPENT) {
                manual.targets
            } else emptySet()
            else -> emptySet()
        }
        val abort = outcome !is TopicCommandOutcome.Acknowledged &&
            !(outcome is TopicCommandOutcome.Stopped && outcome.reason == TopicWholeRequestDecision.Stop.Reason.BUDGET_SPENT)
        manual.targets.forEach { topic ->
            if (manualResultStillOwed(live, commandId, manual, topic)) {
                when {
                    topic in degraded -> markDegraded(live, topic)
                    abort -> {
                        val previous = manual.previousDelivery[topic]
                        if (previous != null) store.restoreManualRevalidation(topic, previous)
                        else if (topic in manual.automaticAbort) store.abortRevalidation(topic)
                    }
                }
            }
            if (live.manualOwners[topic] == commandId) live.manualOwners.remove(topic)
        }
        // D14 can spend its window while this batch owns tether, even without a receipt after registration (B2-32).
        // Wake that same question after releasing ownership; a new, unexpired window does not recreate the old one.
        if (TopicCatalogue.TETHER in manual.entryReceiveGeneration) wakeHeldSilenceQuestion(live)
    }

    private fun subscribe(live: Connection) {
        if (live.commands.values.any { it.purpose == TopicCommandPurpose.FIRST_DELIVERY }) return
        desired.forEach { store.setDesired(true, it) }
        live.firstSubscribeStarted = true
        startCommand(live, TopicCommandPurpose.FIRST_DELIVERY) { desired }
    }

    /**
     * The renewal this connection's leases are due for.
     *
     * Narrowed to what is still wanted: a topic dropped from the desired set since the
     * acknowledgement is not one to re-authenticate. An empty result asks for nothing rather than
     * sending an empty subscribe.
     */
    private fun startRenewal(live: Connection) {
        if (live.renewalScope.intersect(desired).isEmpty()) {
            live.renewalDeferred = false
            return
        }
        if (live.controlOwner != null) {
            live.renewalDeferred = true
            return
        }
        live.renewalDeferred = false
        // The session never reads the outcome, so the purpose looks unobservable from here — and
        // is not: the command asks the injected clock for its delivery window, and the test
        // observes whether a renewal opens that window. That is what
        // `a renewal does not open a delivery window` holds. Found by review, after this comment
        // had claimed the opposite.
        startCommand(live, TopicCommandPurpose.LEASE_RENEWAL) { live.renewalScope intersect desired }
    }

    /**
     * Starts one command on this connection and gives it back through the queue.
     *
     * A **new** command every time, deliberately: re-running one that failed would hand it the
     * three attempts it has already spent, which is the ceiling those attempts exist to be.
     *
     * Registering is also taking over (L-4e E6b §4): the obligations this command carries leave every authentication-ending
     * record here, so a later ending of this one is recorded under its own id and order and an earlier ending is never reopened
     * for it. A command carrying a revalidation reads tether's receive generation once, now, and hands that same reading to the
     * command. [revalidationTopics] is the combined purpose's revalidation scope and nothing else's.
     */
    private fun startCommand(
        live: Connection,
        purpose: TopicCommandPurpose,
        revalidationTopics: () -> Set<String> = { emptySet() },
        manual: ManualRetryContext? = null,
        automaticRevalidation: Boolean = manual == null && (purpose == TopicCommandPurpose.REVALIDATION ||
            purpose == TopicCommandPurpose.LEASE_RENEWAL_WITH_REVALIDATION),
        krxSource: KrxAttemptSource = when {
            manual != null -> KrxAttemptSource.MANUAL
            purpose == TopicCommandPurpose.FIRST_DELIVERY -> KrxAttemptSource.FIRST
            else -> KrxAttemptSource.RENEWAL
        },
        topics: () -> Set<String>
    ) {
        val id = ++commandSerial
        val revalidates = automaticRevalidation
        val revalidationEntry = if (revalidates) store.snapshot.stateFor(TopicCatalogue.TETHER).receiveGeneration else null
        // The transport is captured here rather than read from the field at send time. A command
        // that outlived its connection would otherwise write to whichever socket is current, which
        // is a subscribe sent on a connection that never asked for it. Found by review.
        val transport = live.transport
        // Per command, read at each admission decision and consumed only by an admitted ACK.
        // A failure or refresh also asks for admission; the ACK's own call replaces that reading.
        var beforeAnswer: TopicSubscriptionSnapshot? = null
        // Reset by encode for every attempt, including a credential replay. Both use and marker belong to its one send read.
        var attemptRequest: TopicSubscribeRequest? = null
        var attemptAdmission: KrxSendAdmission? = null
        var typedAttempt: KrxCommandAttempt? = null
        var krxAcknowledgedScope: KrxMemoryScope? = null
        var krxAcknowledgedGraphStamp: KrxGraphStamp? = null
        var krxReadSignal = 0L
        val legacySend: (String) -> Boolean = { text ->
                val success = when {
                    typedAttempt?.requestId == attemptRequest?.requestId && typedAttempt != null -> transport.send(text)
                    // A manual scope can empty independently of the base obligation. Its admission still protects the
                    // whole send, including the live identity after the attempt-start publication.
                    manual != null && (!manualAdmitted(live, manual.grantEpoch) ||
                        topics().isEmpty() && revalidationTopics().isEmpty() && manualScope(live, id, manual).isEmpty()) -> false
                    // The use first (L-4e E2a): a withheld use is not a lease that ran out, and ending it must not start a ladder.
                    !run {
                        val read = if (runtimeKrxDesiredEnabled || attemptRequest?.topics?.any(TopicCatalogue::carriesKrx) == true) {
                            krxReadSignal = krxAccessSignals.get()
                            krxSendReader?.admitsWithKrx(live.lifetime)
                        } else null
                        observeKrxSessionCapability(read?.krxSessionCapable == true)
                        if (runtimeKrxDesiredEnabled) syncRuntimeKrxDesired(read?.session, read?.krxUse)
                        attemptAdmission = read
                        read?.admitted ?: authority.admits(live.lifetime)
                    } -> {
                        if (current(live.generation) === live) endGraphUse(live.lifetime)
                        post(SessionInput.AccessWithheldDue(live.generation))
                        false
                    }
                    live.leases.expiredAt(clock.nowMillis()).isNotEmpty() -> {
                        post(SessionInput.LeaseExpiryDue(live.generation))
                        false
                    }
                    else -> if (attemptAdmission?.session != null) false else transport.send(text)
                }
                if (success && purpose == TopicCommandPurpose.FIRST_DELIVERY) live.firstSubscribeSent = true
                success
            }
        val command = TopicSubscribeCommand(
            purpose = purpose,
            store = store,
            credentials = boundTo(live.fence),
            orders = orders,
            clock = clock,
            encode = { request ->
                attemptRequest = request
                if (typedAttempt?.requestId != request.requestId) {
                    typedAttempt = null
                    attemptAdmission = null
                }
                encode(request)
            },
            // Refuses the send and asks the loop to enforce the expiry. Ending the connection
            // from here would cancel this command's own coroutine, so the teardown stays with the
            // loop — but the discovery must not stay here: without the message the socket lives on
            // until the relative timer happens to wake, and this boundary is the one the three
            // starters cannot cover, because the deadline can pass between the decision and the
            // send. The handler checks the generation, so a dead connection cannot end a newer one.
            send = legacySend,
            newRequestId = newRequestId,
            jitter = jitter,
            scope = {
                if (current(live.generation) == null) emptySet()
                else topics()
            },
            onAcknowledged = { ack ->
                val before = checkNotNull(beforeAnswer)
                beforeAnswer = null
                onAcknowledged(live, id, ack, before, attemptAdmission?.marker, krxAcknowledgedScope, krxAcknowledgedGraphStamp)
            },
            onClassifiedFailure = { onClassifiedFailure(live) },
            onAuthRefreshUnusable = {
                offerGraphAuthFailure(live, TopicGraphEventReason.REFRESH_UNUSABLE, TopicAuthResolution.FAILED)
            },
            onRequestStarted = ::publishState,
            admitAnswer = { rejected ->
                admitsAnswer(live, rejected, attemptAdmission?.marker).also {
                    beforeAnswer = store.snapshot
                }
            },
            revalidationEntry = revalidationEntry?.let { mapOf(TopicCatalogue.TETHER to it) },
            revalidationScope = { if (current(live.generation) == null) emptySet() else revalidationTopics() },
            manualEntry = manual?.entryReceiveGeneration,
            manualScope = { if (manual == null) emptySet() else manualScope(live, id, manual) }
        )
        val running = RunningCommand(command, purpose, revalidationEntry, manual, krxSource)
        live.commands[id] = running
        if (krxSendReader != null) {
            command.installKrxCommandContext(krxSource, reprepare = {
                val ready = CompletableDeferred<Unit>()
                post(SessionInput.KrxReprepare(live.generation, id, ready))
                ready.await()
            }) { requestId, active, leases, sent ->
                val acknowledged = live.krxPending?.takeIf {
                    it.capture.commandId == id && it.capture.requestId == requestId && it.sent && !it.masked &&
                        validKrxCapture(live, it.capture)
                }?.capture
                krxAcknowledgedScope = acknowledged?.let { krxMemoryScope(live.fence, it.use, it.stamp) }
                krxAcknowledgedGraphStamp = acknowledged?.graphStamp
                acknowledged?.let {
                    rememberKrxGraphSource(it.graphStamp, live.fence, it.grantEpoch, it.use.lifetime)
                }
                admitKrxAcknowledgement(live, id, requestId, active, leases, sent)
            }
            val boundary = object : KrxCommandAttemptBoundary {
                override fun prepare(scope: KrxAttemptScope): KrxCommandAttempt? =
                    prepareKrxAttempt(live, id, scope).also {
                        typedAttempt = it
                        if (it != null) krxPreparedSignals[it.requestId] = krxReadSignal
                        attemptAdmission = scope.read
                    }
                override fun beforeEncode(attempt: KrxCommandAttempt): KrxAttemptCheck = checkKrxAttemptBeforeEncode(live, attempt)
                override fun sent(attempt: KrxCommandAttempt) = onKrxAttemptSent(live, attempt)
                override fun discard(attempt: KrxCommandAttempt) = discardKrxAttempt(live, attempt)
            }
            command.installKrxAttemptBoundary(krxAttemptBoundaryDecorator?.invoke(boundary) ?: boundary) { _, text ->
                val sent = legacySend(text)
                val read = attemptAdmission
                if (read?.session != null && read.admitted) KrxAttemptDispatch.Prepare(read) else KrxAttemptDispatch.Legacy(sent)
            }
        }
        live.controlOwner = id
        if (revalidates) {
            live.revalidationOwner = id
        }
        if (manual != null) {
            manual.targets.forEach { live.manualOwners[it] = id }
        }
        val takesManualTetherDelivery = manual?.let {
            TopicCatalogue.TETHER in it.targets &&
                store.snapshot.stateFor(TopicCatalogue.TETHER).receiveGeneration <= it.entryReceiveGeneration.getValue(TopicCatalogue.TETHER)
        } == true
        if (takesManualTetherDelivery) live.revalidationOwner = null
        // Registration hands off delivery, not merely a manual target's subscribe (B2-40). Authentication endings from here
        // belong to the registered command's existing record; they must not also leave an unregistered D14 question.
        if (revalidates || takesManualTetherDelivery) clearHeldSilenceQuestion(live)
        live.authEnded.values.forEach { record ->
            if (running.takesFirstDelivery) record.firstDeliveryRequired = false
            if (running.takesRenewal) record.renewalRequired = false
            if (revalidates || takesManualTetherDelivery) record.tetherEntryGeneration = null
            record.manual?.targets?.removeAll(manual?.targets.orEmpty())
        }
        live.authEnded.values.removeAll { it.settled }
        // `finally`, so a command that ends by cancellation is still taken off the connection. A
        // listener throwing `CancellationException` out of the acknowledgement callback used to
        // leave the entry behind for good: the socket stayed up, and every later control frame was
        // handed to a command whose unbounded inbox no longer had a reader. No test here catches
        // that — `an acknowledgement listener that throws leaves the session working` checks the
        // session, not the leftover.
        running.job = scope.launch {
            try {
                post(SessionInput.CommandFinished(live.generation, id, purpose, command.run()))
            } catch (moved: AuthIdentityChangedException) {
                post(SessionInput.CommandIdentityChanged(live.generation))
            } finally {
                post(SessionInput.CommandDone(live.generation, id))
            }
        }
    }

    /**
     * The credentials, refused unless they belong to the grant this socket was opened for.
     *
     * The provider answers with whoever is signed in *now*, and that is not necessarily who this
     * connection is for: a subscribe went out carrying `u1`'s token on a session opened for `u2`.
     * `AuthIdentityChangedException` is the right refusal — the command treats it as the
     * cancellation it is and does not retry around it. Found by review.
     */
    private fun boundTo(bound: TopicSessionFence) = object : TopicCommandCredentials {
        override suspend fun currentSnapshot(): AuthSnapshot =
            credentials.currentSnapshot().takeIf { it.fence == bound.identity }
                ?: throw AuthIdentityChangedException()

        override suspend fun refreshAfterUnauthorized(rejected: AuthSnapshot): AuthSnapshot? {
            // A `null` from the provider means the replay is unsafe, and the command answers that
            // with `AUTH_REPLAY_SPENT`. A credential for somebody *else* is a different thing and
            // must not be folded into it — `takeIf` did exactly that. Found by review.
            val refreshed = credentials.refreshAfterUnauthorized(rejected) ?: return null
            if (refreshed.fence != bound.identity) throw AuthIdentityChangedException()
            return refreshed
        }

        // A refusal is handed over only for this grant's identity; the provider checks the live one again under its own lock.
        override suspend fun recordRejected(credential: AuthSnapshot) {
            if (credential.fence != bound.identity) throw AuthIdentityChangedException()
            credentials.recordRejected(credential)
        }

        override suspend fun recordRejectionEvidence(credential: AuthSnapshot) {
            if (credential.fence != bound.identity) throw AuthIdentityChangedException()
            credentials.recordRejectionEvidence(credential)
        }
    }

    /**
     * A refusal is acted on now, not when the command's delivery deadline runs out.
     *
     * Forty-five seconds is how long the *other* topics have to arrive; it is not how long an
     * account should be shown prices it is not entitled to. `premium_required` also stops this
     * session asking again — the answer will not change while the grant does not.
     */
    private fun onAcknowledged(
        live: Connection,
        commandId: Long,
        ack: TopicCommandAcknowledgement,
        before: TopicSubscriptionSnapshot,
        marker: KrxSendMarker?,
        krxAcknowledgedScope: KrxMemoryScope?,
        krxAcknowledgedGraphStamp: KrxGraphStamp?
    ) {
        if (krxSession != null) {
            val topic = krxTopic
            // CMD has applied this ACK. Never infer provenance from a new snapshot or a later capture.
            // A GENERAL ACK can clear confirmed while delivery state remains; retain its original scope for cleanup/reset.
            if (krxAcknowledgedScope != null && (topic in ack.accepted || topic in ack.rejected)) {
                krxCanonicalScope = krxAcknowledgedScope
            }
            if (ack.rejected[topic] == TopicRejectionReason.TOPIC_UNAVAILABLE) {
                if (krxAcknowledgedScope != null && current(live.generation) === live) {
                    val cutoff = krxGraphIngress.topicUnavailable(krxAcknowledgedScope)
                    val plan = KrxGraphPurgePlan.forCutoff(cutoff)
                    if (plan != null) purgeKrxGraphLossOnLoop(plan)
                    else if (cutoff.result == KrxGraphTopicResult.UNRESOLVED) {
                        unresolvedGraphLossCutoff = cutoff.revision
                        val previous = lastGraphLossPurge
                        lastGraphLossPurge = KrxGraphPurgeState(previous?.accessRevision ?: krxMemoryRevision ?: 0L,
                            maxOf(previous?.cutoffRevision ?: 0L, cutoff.revision),
                            KrxGraphPurgeOutcome(false, true) + (previous?.outcome ?: KrxGraphPurgeOutcome(false, false)),
                            previous?.failure.takeIf { graphLossPurgePlans.isNotEmpty() })
                    }
                }
                cleanupKrxUnavailable(live, krxAcknowledgedScope)
            }
        }
        offerGraphAcknowledgement(live, ack, before, krxAcknowledgedGraphStamp)
        // The server answered, so the request channel is free — before the delivery wait, which
        // needs nothing another command wants.
        releaseControlLane(live, commandId)
        // The store already holds this answer: obsolete automatic delivery and refused manual targets are settled, for good.
        // Confirming another command's manual target does not answer that target's recorded subscribe.
        // A recorded first delivery needs nothing here — the only first delivery that can answer after one ended is the one a
        // recovery registered, which took it over.
        settleAuthEndedObligations(live)

        // Settled **before** anyone outside is told, and against the grant this connection was
        // opened for rather than whatever is current: a listener that throws must not be able to
        // leave the session still asking under an account that has been refused. Found by review.
        settleRefusal(live, ack.rejected)
        // Also before, and only while the connection is still standing: the leases belong to this
        // socket, and re-arming timers on one that has just been ended would schedule work for a
        // connection nobody is holding. A deadline that passed while this answer was in flight was
        // enforced **instead of** applying it, by the admission this acknowledgement already passed
        // (L-4c) — at one instant, the one it is stamped with. Judging it again here, at a later
        // reading of the clock, could find the deadline passed after the store had taken the answer
        // and publish that answer on the way to the teardown.
        current(live.generation)?.let { still -> applyLeases(still, ack) }
        live.commands[commandId]?.manual?.let { applyManualAcknowledgement(live, commandId, it, ack) }
        live.authEnded.values.removeAll { it.settled }
        if (current(live.generation) === live) {
            currentHeldSilenceQuestion(live)?.let { question ->
                if (ack.provesAuthentication) question.awaitingAuthenticationAck = false
            }
            // The lane was released before these flags could be set. Post an explicit wake after refusal, leases and manual
            // bookkeeping; registration stays in ControlLaneFree's renewal -> revalidation -> recovery -> manual order.
            wakeHeldSilenceQuestion(live)
        }
        resolveCachedRefresh(live.lifetime)
        if (krxSession != null) reevaluateKrxPermit()
        // Reported before the two observers below (L-4e E4a): the refusal is settled and its leases handled, and an observer that
        // throws must not keep the grant's refusal from the issuer. `live.fence`, not the session's current one: the refusal
        // above may already have ended this connection, and the grant it answered is the one this connection was opened under.
        if (ack.rejected.isNotEmpty()) {
            val channel = onRejectedWithMarker
            if (channel != null) channel(live.fence, ack.rejected, marker) else onRejected(live.fence, ack.rejected)
        }
        // The acknowledgement's own store writes happen inside the command, not on the loop, so
        // the turn-boundary publication would not carry them until something else arrives.
        publishState()

        onAcknowledgement(ack)
    }

    /** The command has applied a classified server failure, including any synchronous refresh transition. */
    private fun onClassifiedFailure(live: Connection) {
        val snapshot = store.snapshot
        // The callback may already see REFRESHING: InvalidToken passed through FAILED before beginAuthRefresh. A question
        // already waiting then needs an ACK even if that refresh later writes RESOLVED. A D14 raised during the refresh is
        // a later question and keeps the existing manual-ending rule (B2-32).
        if (snapshot.wholeFailure == TopicWholeRequestFailure.InvalidToken) {
            offerGraphAuthFailure(live, TopicGraphEventReason.INVALID_TOKEN, snapshot.authResolution)
            live.heldSilenceQuestion?.awaitingAuthenticationAck = true
            if (live.heldSilenceQuestion != null) live.revalidationDeferred = false
        }
        resolveCachedRefresh(live.lifetime)
        publishState()
    }

    // ---- leases -----------------------------------------------------------------------------

    /**
     * One acknowledgement's leases, and the two timers they set.
     *
     * Both are re-armed on **every** acknowledgement, including one carrying no leases at all —
     * that is the server saying there is nothing left to renew or to expire, and a timer from a
     * previous answer left running would act on a set that no longer exists.
     */
    private fun applyLeases(live: Connection, ack: TopicCommandAcknowledgement) {
        val update = live.leases.apply(
            acknowledgedAtMillis = ack.acknowledgedAtMillis,
            leases = ack.leases.filter { krxSession == null || !TopicCatalogue.carriesKrx(it.topic) }.map {
                TopicLeaseInput(it.topic, it.leaseId, it.durationSeconds)
            },
            jitter = leaseJitter()
        )
        live.renewalScope = update.renewalScope + live.krxRenewalScope
        // This answer is the current state of the leases, so what it schedules supersedes a
        // renewal that stood aside for the channel — otherwise the release that follows sends one
        // immediately, moments after the server granted a fresh lease.
        live.renewalDeferred = false
        // For the same reason no authentication ending owes a renewal any more (L-4e E6b §4), whether this answer schedules a new
        // one or, with no leases, none. A lease id reported again keeps its deadline.
        live.authEnded.values.forEach { it.renewalRequired = false }

        // Expiry first, the order iOS arms them in.
        //
        // A `duration 0` makes both come due at this instant, and the outcome is the expiry — by
        // whichever of them is answered first, because each ends the connection: the expiry
        // directly, and the renewal because its handler reads the deadline before it starts
        // anything. iOS lands in the same place and says so — "실제 서비스는 즉시 만료를
        // 집행하지만" — reaching the re-authentication only through an injected sleep that holds
        // the expiry back. The immediate re-authentication is the answer for a lease that is
        // *nearly* over, not for one the server has already declared finished.
        //
        // ⚠️ Under this session's one serial queue, swapping these two lines changes nothing
        // observable — mutation says so. That is a property of how the two are dispatched here,
        // not a guarantee to lean on: keep the order for the parity it states.
        live.expiryTimer?.cancel()
        live.expiryTimer = null
        live.leases.earliestExpiryMillis()?.let { deadline ->
            val wait = (deadline - clock.nowMillis()).coerceAtLeast(0)
            live.expiryTimer =
                after(wait.milliseconds) { post(SessionInput.LeaseExpiryDue(live.generation)) }
        }

        live.renewalTimer?.cancel()
        live.renewalTimer = null
        update.renewAfter?.let { wait ->
            live.renewalTimer = after(wait) { post(SessionInput.RenewalDue(live.generation)) }
        }
    }

    /**
     * Lets go of every lease whose deadline has arrived, and takes the connection with them.
     *
     * The same judgment for every caller — the timer, the foreground return, a renewal coming due,
     * a command's answer being admitted, and a data frame arriving — because the timer's wait is
     * relative and the deadline is not: an app suspended past the deadline has a timer that has
     * not fired yet, and whichever of the others runs first is where that is noticed.
     *
     * Ending the connection is what recovers: desired survives it, so the reconnection resubscribes
     * and the server issues new leases. Several deadlines arriving together still end it once,
     * because [end] is idempotent and the connection is gone after the first — which is also why
     * this needs no equivalent of iOS's `leaseExpiryReconnectIssuedGeneration`.
     */
    private fun enforceLeaseExpiry(live: Connection, nowMillis: Long = clock.nowMillis()): Boolean {
        val expired = live.leases.expiredAt(nowMillis)
        if (expired.isEmpty()) return false
        // Written and published before the teardown, which puts a still-wanted topic back to
        // never-received in the same turn. iOS does the same (`WebSocketService.swift:1383-1384`).
        store.expire(expired)
        // The teardown is owed whatever the observer does with the snapshot: this runs on a
        // command's coroutine as well as on the loop, and a listener throwing there would leave
        // the socket standing on a lease that has gone. Found by review.
        try {
            offerGraphWsInterruption(live, TopicGraphEventReason.LEASE_EXPIRED, expired intersect desired)
            publishIfChanged()
        } finally {
            end(live, TopicDisconnectCause.UNEXPECTED)
        }
        return true
    }

    // ---- the REST bootstrap ------------------------------------------------------------------

    /**
     * Plans this grant's bootstraps once, and issues what is owed as the pacing allows (L-4f, 동결 후 11번).
     *
     * **[wanted] and the shown tab come before the latch, and the order is the whole function.** A session that has an
     * account but no network, or no tab yet, reaches here — and burning the latch there would mean that grant is never asked
     * for at all. So the gates come first and the latch is spent only when the plan is actually made.
     *
     * **GENERAL once per grant, the shown tab's first; effective KRX last.** [TopicBootstrapOrder.plan] preserves the
     * GENERAL inventory. The installed producer owns KRX membership, and an accepted WS receipt can satisfy its automatic slot.
     *
     * **A plan outlives an interruption, not its grant.** Offline, or no longer wanted, the wait is dropped and what is owed
     * stays; the same grant coming back carries on where it stopped. The latch only ever guarded making the plan. A new grant
     * empties it: those topics are asked for again under the new one.
     */
    private fun pumpBootstraps() {
        if (unissuedForGrant != grantEpoch) {
            unissuedBootstraps.clear()
            requestedBootstraps.clear()
            unissuedForGrant = grantEpoch
            // A re-approved grant's first issue keeps the gap after the last one (L-4e E5): it is not a new plan's first batch.
            bootstrapFirstBatch = if (reapprovedEpoch == grantEpoch) emptySet() else null
        }
        val tab = shownTab()
        if (!wanted() || tab == null) {
            cancelBootstrapIssue()
            return
        }
        if (fannedOutForGrant != grantEpoch) {
            fannedOutForGrant = grantEpoch
            unissuedBootstraps += TopicBootstrapOrder.plan(tab, desired)
        }
        issueOwedBootstraps(tab)
    }

    /**
     * Starts owed bootstraps in rank order until the gap or the floor says wait, and then waits.
     *
     * Nothing owed is already out under this grant. The plan is made before anything of this grant starts, and taking a topic
     * off what is owed is what starts it; the one way back in while it is out is an explicit request, which joins the call
     * instead ([requestBootstrapOnLoop]).
     */
    private fun issueOwedBootstraps(tab: FreeTab) {
        val shown = TopicBootstrapOrder.bootstrapShownBy(tab).filter { it in desired }.toSet()
        while (true) {
            val rank = TopicBootstrapOrder.plan(tab, desired)
            // Under a re-approved grant, only a connection this grant started lets automatic bootstraps go (L-4e E5 §5-2); without
            // one, what a caller asked for still goes by the usual rules and the rest waits.
            val automatic = reapprovedEpoch != grantEpoch || connection?.fence == fence
            val candidates = if (automatic) unissuedBootstraps else unissuedBootstraps.filter { it in requestedBootstraps }
            val next = candidates.minByOrNull { rank.indexOf(it) } ?: return cancelBootstrapIssue()
            val batch = bootstrapFirstBatch
            val usesFirstBatch = batch == null || (next in batch && next in shown)
            val now = clock.nowMillis()
            val paced = lastBootstrapIssuedAtMillis
                ?.takeIf { !usesFirstBatch }
                ?.let { it + bootstrapIssueGap.inWholeMilliseconds }
                ?: now
            val notBefore = maxOf(paced, bootstrapNotBeforeMillis())
            if (notBefore > now) {
                scheduleBootstrapIssue((notBefore - now).milliseconds)
                return
            }
            // An automatic obligation can remain owed behind an explicit KRX call. Joining
            // that call is not another issue preparation or another payload read.
            if (krxSession != null && TopicCatalogue.carriesKrx(next) &&
                bootstrapsOut.values.any { it.grantEpoch == grantEpoch && it.topic == next && it.job.isActive }
            ) return cancelBootstrapIssue()
            // Each issue is its own start (L-4e E2a): acquired right before it is taken off what is owed, never carried over from
            // the issue before it, whose job was already enqueued. Refused, nothing is consumed and the plan waits.
            val readSignal = krxAccessSignals.get()
            val read = if (TopicCatalogue.carriesKrx(next)) {
                fence?.let { krxSendReader?.acquireWithKrx(it) }
            } else null
            observeKrxSessionCapability(read?.krxSessionCapable == true)
            if (read != null) {
                observeKrxRead(read.session, read.krxUse)
                if (runtimeKrxDesiredEnabled || read.session != null) krxReconciledSignal = readSignal
                if (runtimeKrxDesiredEnabled && next !in desired) continue
            }
            if (read?.session != null) {
                if (read.krxUse == null || read.lifetime == null) return cancelBootstrapIssue()
                val explicit = next in requestedBootstraps
                val initial = !krxInitialSlotSatisfied()
                val owed = krxBootstrapOwed?.takeIf { it.grantEpoch == grantEpoch }
                if (!explicit && !initial && owed == null) {
                    unissuedBootstraps.remove(next)
                    continue
                }
                if (bootstrapsOut.values.any { it.grantEpoch == grantEpoch && it.topic == next && it.job.isActive }) return cancelBootstrapIssue()
                val origin = when {
                    explicit -> KrxBootstrapOrigin.EXPLICIT
                    initial -> KrxBootstrapOrigin.INITIAL_PLAN
                    else -> checkNotNull(owed).origin
                }
                stagedKrxBootstrapRead = read
                stagedKrxBootstrapSignal = readSignal
                val issue = when (val preparation = issueKrxBootstrap(next, origin, startsLadder = true)) {
                    is KrxBootstrapPreparation.Ready -> preparation.issue
                    KrxBootstrapPreparation.AlreadyStarted, KrxBootstrapPreparation.SatisfiedByWs -> {
                        unissuedBootstraps.remove(next)
                        continue
                    }
                    else -> return cancelBootstrapIssue()
                }
                unissuedBootstraps.remove(next)
                requestedBootstraps.remove(next)
                if (origin == KrxBootstrapOrigin.EXPLICIT && (initial || owed != null)) {
                    unissuedBootstraps += next
                }
                bootstrapFirstBatch = if (usesFirstBatch) (batch ?: shown) - next else emptySet()
                lastBootstrapIssuedAtMillis = now
                startKrxBootstrap(issue)
                continue
            }
            val lifetime = if (read != null) {
                read.lifetime.also {
                    if (it == null) endGraphAuthority(TopicGraphEventReason.USE_WITHHELD)
                }
            } else useLifetime()
            if (lifetime == null) return cancelBootstrapIssue()
            openGraphAuthority(lifetime)
            unissuedBootstraps.remove(next)
            requestedBootstraps.remove(next)
            bootstrapFirstBatch = if (usesFirstBatch) (batch ?: shown) - next else emptySet()
            lastBootstrapIssuedAtMillis = now
            startBootstrap(next, lifetime, read?.marker)
        }
    }

    /**
     * An explicit request: owed like the plan's, and never started ahead of the shown tab being known.
     *
     * Dropped when the session may not ask at all, or for a topic it does not consume. Otherwise it joins a call already out
     * under this grant, or waits among what is owed — bound to this grant and gone with it — and takes its turn by rank.
     * Once a topic's call has completed, asking again is a new call; the latch that guards the plan does not guard this.
     */
    private fun requestBootstrapOnLoop(topic: String) {
        if (!wanted() || topic !in desired) return
        // Queue admission uses the last reconciled ON state; the logical issue below makes
        // its one fresh payload read before any HTTP work can start.
        if (TopicCatalogue.carriesKrx(topic) && krxSession != null && krxEffectiveUse == null) return
        // What is owed is already bound to the current grant here: the counter moves only in `Access`, which pumps in the
        // same turn, and the pump is what rebinds it.
        if (bootstrapsOut.values.any { it.grantEpoch == grantEpoch && it.topic == topic }) return
        unissuedBootstraps += topic
        requestedBootstraps += topic
        pumpBootstraps()
    }

    /** The shown tab, when it was confirmed for the account this session's grant is for; `null` is "not known yet". */
    private fun shownTab(): FreeTab? =
        (focus as? FocusState.Confirmed)?.takeIf { it.uid == fence?.identity?.uid }?.tab

    private fun scheduleBootstrapIssue(wait: Duration) {
        cancelBootstrapIssue()
        val epoch = grantEpoch
        val ticket = bootstrapIssueTicket
        bootstrapIssueTimer = after(wait) { post(SessionInput.BootstrapIssueDue(epoch, ticket)) }
    }

    /** Drops the pacing wait. The ticket moves too, so a wait that already posted its input is not acted on. */
    private fun cancelBootstrapIssue() {
        bootstrapIssueTimer?.cancel()
        bootstrapIssueTimer = null
        bootstrapIssueTicket++
    }

    /**
     * Issues one bootstrap for the grant that is current **now**.
     *
     * Both halves of the binding are taken here, on the loop, and both travel with the request.
     * The identity goes to the transport, which refuses the token before the send and the answer
     * after it if the account moved. The epoch comes back on the result, and refuses the one thing
     * the transport has no way to object to.
     *
     * [wanted] is the gate rather than a fence being present: a session that is offline, that has
     * been refused this grant, or whose credential turned out to be somebody else's should not be
     * spending a request. [desired] is the other half — a topic this build does not consume has no
     * reader for its answer.
     *
     * The job reports that it ended from `finally`, apart from its answer: the identity-change path posts no answer, and a
     * cancelled job posts none either, and both must still leave [bootstrapsOut].
     */
    private fun startBootstrap(topic: String, lifetime: TopicUseLifetime, marker: KrxSendMarker?) {
        // The session's own conditions only: the use was acquired in this turn and the topic already taken off what is owed, so
        // a live re-read here could only drop the topic silently.
        if (!sessionWanted() || topic !in desired) return
        val owner = fence?.identity ?: return
        val epoch = grantEpoch
        val requestId = ++nextBootstrapRequestId
        val job = scope.launch {
            try {
                val outcome = try {
                    bootstrap(owner, topic) { authority.admits(lifetime) }
                } catch (withheld: TopicUseWithheldException) {
                    // The use was withheld before a send (L-4e E2a): nothing was applied, and what the server had already said
                    // about retrying is still the floor owner's. No outcome — the issue is not asked again by itself.
                    handOverEvidence(withheld.exchanges, statusCode = null, retryAfter = null)
                    if (!stopped && epoch == grantEpoch) endGraphUse(lifetime)
                    return@launch
                } catch (moved: AuthIdentityChangedException) {
                    // The answer is refused, the rate limit is not: it was levied on the transport by
                    // address and outlives the credential that carried it. Handed over here, ahead of
                    // the grant filter, because that filter drops the whole outcome.
                    handOverEvidence(moved.exchanges, moved.statusCode, moved.retryAfter)
                    // This exception carries no topic verdict. Identity propagation and recovery
                    // need the runtime auth bridge — a bare-uid `Access` notification can miss the
                    // move — so do not turn it into a topic outcome the server never gave.
                    return@launch
                }
                // Same reason, on the path that returns instead of throwing: a `Refused` carries
                // the status and `Retry-After` the server did mean, and the grant filter would take
                // them down with the outcome. No guard — an HTTP failure always has a status.
                (outcome as? TopicSnapshotOutcome.Refused)?.failure?.let { failure ->
                    onBootstrapHttpEvidence(failure.statusCode, failure.retryAfter)
                }
                post(SessionInput.BootstrapAnswered(epoch, topic, outcome, lifetime, marker))
            } finally {
                post(SessionInput.BootstrapSettled(requestId))
            }
        }
        bootstrapsOut[requestId] = BootstrapOut(epoch, topic, job)
    }

    /**
     * HTTP evidence a refused call carries, handed to the floor owner once per response (L-4e E2a).
     *
     * A use-checked call carries every response it saw; when it did, the single status and `Retry-After` only repeat the last of
     * them and are not handed over again. Any other call carries at most that single pair, handed over as before.
     */
    private fun handOverEvidence(exchanges: List<HttpExchangeEvidence>, statusCode: Int?, retryAfter: String?) {
        if (exchanges.isNotEmpty()) {
            exchanges.forEach { onBootstrapHttpEvidence(it.statusCode, it.retryAfter) }
        } else if (statusCode != null || retryAfter != null) {
            onBootstrapHttpEvidence(statusCode, retryAfter)
        }
    }

    /**
     * Lets go of every bootstrap still out, and of everything still owed. Idempotent, and safe with none.
     *
     * Shutdown only. The session's scope outlives [stop], so without this a request issued a
     * moment before it would run to completion and answer into a closed queue.
     */
    private fun cancelBootstraps() {
        bootstrapsOut.values.forEach { it.job.cancel() }
        bootstrapsOut.clear()
        krxLadderJob = null
        krxRestIssues.clear()
        cancelBootstrapIssue()
        unissuedBootstraps.clear()
    }

    /**
     * A bootstrap answer becomes prices, and — for tether — one unit of delivery evidence.
     *
     * Deliberately **not** [receive]. That path is bound to a connection whose leases and
     * rejections it re-reads, and this answer has neither: it is authorised by the route's own
     * check, which is authentication, premium and the per-user KRX filter, so a 200 is a statement
     * about this account made after whatever the socket was told. A session with no socket at all
     * must be able to apply one, which is the case [accepts] cannot express.
     *
     * It is also deliberately not `recordFrame`. That counter is the socket's, and the
     * first-delivery watchdog reads it — a REST answer satisfying it would let a session that
     * never received a frame look like one that did. What a bootstrap does earn is D14's window,
     * which `TopicSilencePolicy` arms from either path.
     */
    private fun applyBootstrap(
        topic: String,
        frame: DecodedTopicFrame,
        attribution: TopicUseAttribution,
        krxIssue: KrxRestIssue? = null
    ) {
        when (frame) {
            is DecodedTopicFrame.Tether -> applyBootstrapEntries(topic, frame.value.data.allEntries, attribution)
            is DecodedTopicFrame.Fx -> applyBootstrapEntries(topic, frame.value.data.allEntries, attribution)

            // One slot rather than a list, so "everything failed validation" and "nothing arrived"
            // are the same answer here — and it arms nothing either way, exactly as the socket's
            // index path records no delivery.
            is DecodedTopicFrame.Dxy -> frame.value.data.dxy.toDollarIndex()?.let { index ->
                offerGraphObservations(
                    topic,
                    TopicGraphPath.REST_BOOTSTRAP,
                    attribution,
                    null,
                    graphIndexCandidates(frame.value.data.dxy)
                )
                val held = _rates.value
                val merged = held.merge(index)
                _rates.value = merged
                offerAdopted(held, merged)
                if (merged.dollarIndex != held.dollarIndex) resolveCachedRefresh(attribution.lifetime)
            }

            // Typed KRX results go through applyKrxBootstrap with their original issue. The
            // legacy reader-less/OFF branch keeps its original drop.
            is DecodedTopicFrame.Krx -> krxIssue?.let { applyKrxBootstrap(it, frame) }

            // The service refuses these before they can be an answer, because over one response a
            // non-answer is a failure rather than something to skip.
            is DecodedTopicFrame.Acknowledgement,
            is DecodedTopicFrame.RequestFailure,
            is DecodedTopicFrame.Unsupported,
            DecodedTopicFrame.Pong,
            DecodedTopicFrame.NotTopic -> Unit
        }
    }

    /**
     * The same order the socket's data path uses: sanitise, merge, then record.
     *
     * A payload leaving no usable price is not a delivery — after D8 an empty tether snapshot and
     * one carrying only `usd_krw_futures` are the same bytes here, and D14 forbids the second
     * satisfying tether delivery. A payload that merged **nothing because everything in it was
     * older** is still a delivery: the server answered, and that is what the window measures.
     */
    private fun applyBootstrapEntries(topic: String, entries: List<TopicSourceEntry>, attribution: TopicUseAttribution) {
        val validated = entries.mapNotNull { entry -> entry.toQuote()?.let { entry to it } }
        val quotes: List<TopicQuote> = validated.map { it.second }
        if (quotes.isEmpty()) return
        offerGraphObservations(topic, TopicGraphPath.REST_BOOTSTRAP, attribution, null, graphQuoteCandidates(validated))
        val held = _rates.value
        val merged = held.merge(quotes)
        _rates.value = merged
        offerAdopted(held, merged)
        recordDelivery(evidenceFor(topic), clock.nowMillis())
        resolveCachedRefresh(attribution.lifetime)
    }

    // ---- silence (D14) -----------------------------------------------------------------------

    /**
     * Which evidence a delivered payload is, whichever path it arrived on.
     *
     * One rule in one place. Only tether arms D14's window — FX has no time-based expiry at all,
     * and KRX is an optional group whose absence proves nothing — so a socket frame and a REST
     * answer have to classify identically. Two copies of this were two chances for them to stop.
     */
    private fun evidenceFor(topic: String): TopicSilenceEvidence =
        if (topic == TopicCatalogue.TETHER) {
            TopicSilenceEvidence.TETHER_DELIVERY
        } else {
            TopicSilenceEvidence.OTHER
        }

    /**
     * One delivery, classified by the path it came in on.
     *
     * The classification is the caller's because the two sinks are different: `recordFrame` counts
     * **socket** frames only, while this window is armed by a validated tether payload from either
     * the socket or the REST bootstrap (`TopicSilencePolicy:78-80`, `:97-98`). Deriving one from
     * the other would either lose the bootstrap or let it satisfy the first-delivery watchdog.
     * Both callers exist now: [receive] for the socket, [applyBootstrapEntries] for the REST twin,
     * and [evidenceFor] is the single rule they share.
     */
    private fun recordDelivery(evidence: TopicSilenceEvidence, receivedAtMillis: Long) {
        if (evidence == TopicSilenceEvidence.TETHER_DELIVERY) tetherDelivered = true
        val arming = TopicSilencePolicy.armAfter(evidence, receivedAtMillis)
        if (arming !is TopicSilenceArming.ArmAt) return
        // A validated tether delivery replaces this question's window on either path, including REST without recordFrame.
        connection?.let { clearHeldSilenceQuestion(it) }
        silenceArmedUntilMillis = arming.millis
        armSilenceTimer(arming.millis)
    }

    /**
     * Replaced on every delivery rather than watched by a poller.
     *
     * One coroutine per tether frame is the cost, next to decoding that same frame. The timer is a
     * **session** field: `end` cancels everything in [Connection.timers], and a window that
     * outlives its connection must not be cancelled with it.
     */
    private fun armSilenceTimer(deadlineMillis: Long) {
        silenceTimer?.cancel()
        val ticket = ++silenceTicket
        val wait = (deadlineMillis - clock.nowMillis()).coerceAtLeast(0)
        silenceTimer = after(wait.milliseconds) { post(SessionInput.SilenceDue(ticket)) }
    }

    /**
     * Asks [TopicSilencePolicy] what this silence is worth, and records the answer as spent.
     *
     * With no connection the first-delivery effort owns the silence: either one is being made, or
     * nothing is wanted and there is nothing to ask about. Either way this is not the owner.
     */
    private fun evaluateSilence() {
        val live = connection
        val decision = TopicSilencePolicy.decide(
            nowMillis = clock.nowMillis(),
            armedUntilMillis = silenceArmedUntilMillis,
            handledWindowMillis = silenceHandledWindowMillis,
            tetherDelivered = tetherDelivered,
            deliveryState = store.snapshot.stateFor(TopicCatalogue.TETHER).deliveryState,
            firstDeliveryOwnerActive = live == null || firstDeliveryOutstanding
        )
        // A withheld use is not a silence (L-4e E2a). Nothing on the socket has to arrive for this window to run out, so no frame
        // boundary ends the connection first; asked before anything is marked, and ended as a frame is. The live identity is read
        // only on this branch, where a move retires ahead of the hold as at the other boundaries. The window is still spent: the
        // next connection's first delivery owns this silence, and an unspent window would ask again once that effort and its
        // revalidation have ended.
        if (decision is TopicSilenceDecision.Revalidate && live != null && !authority.admits(live.lifetime)) {
            if (enforceLiveIdentity(live.fence)) {
                endGraphUse(live.lifetime)
                end(live, TopicDisconnectCause.DELIBERATE)
            }
            silenceHandledWindowMillis = silenceArmedUntilMillis
            return
        }
        if (decision.spendsWindow) silenceHandledWindowMillis = silenceArmedUntilMillis
        if (decision is TopicSilenceDecision.Revalidate && live != null) {
            markSuspect(live, TopicCatalogue.TETHER)
            val snapshot = store.snapshot
            val tether = snapshot.stateFor(TopicCatalogue.TETHER)
            if (
                TopicCatalogue.TETHER in desired && tether.desired && tether.confirmed &&
                tether.deliveryState == TopicDeliveryState.SUSPECT
            ) {
                live.heldSilenceQuestion = HeldSilenceQuestion(
                    windowMillis = checkNotNull(silenceArmedUntilMillis),
                    awaitingAuthenticationAck = snapshot.authResolution == TopicAuthResolution.FAILED
                )
            }
            startRevalidation(live)
        }
    }

    private fun clearHeldSilenceQuestion(live: Connection) {
        if (live.heldSilenceQuestion == null) return
        live.heldSilenceQuestion = null
        live.revalidationDeferred = false
    }

    /** Subscription loss or a replaced window settles the question permanently, before any later ACK can reopen it. */
    private fun currentHeldSilenceQuestion(live: Connection): HeldSilenceQuestion? {
        val question = live.heldSilenceQuestion ?: return null
        val snapshot = store.snapshot
        val tether = snapshot.stateFor(TopicCatalogue.TETHER)
        if (
            question.windowMillis != silenceArmedUntilMillis || question.windowMillis != silenceHandledWindowMillis ||
            TopicCatalogue.TETHER !in desired || !tether.desired || !tether.confirmed ||
            tether.deliveryState != TopicDeliveryState.SUSPECT
        ) {
            clearHeldSilenceQuestion(live)
            return null
        }
        if (snapshot.authResolution == TopicAuthResolution.FAILED) {
            question.awaitingAuthenticationAck = true
            live.revalidationDeferred = false
        }
        return question
    }

    private fun heldSilenceQuestionReady(live: Connection): Boolean {
        val question = currentHeldSilenceQuestion(live) ?: return false
        return !question.awaitingAuthenticationAck && store.snapshot.authResolution == TopicAuthResolution.RESOLVED &&
            live.manualOwners[TopicCatalogue.TETHER] == null
    }

    /** Only readiness reserves lane priority. FAILED and manual delivery ownership leave recovery and manual work unblocked. */
    private fun wakeHeldSilenceQuestion(live: Connection) {
        if (current(live.generation) !== live || live.heldSilenceQuestion == null) return
        live.revalidationDeferred = heldSilenceQuestionReady(live)
        if (live.revalidationDeferred) post(SessionInput.ControlLaneFree(live.generation))
    }

    /** D14's quiet question: tether only, and only if the store agrees to start one. */
    private fun startRevalidation(live: Connection) {
        if (live.heldSilenceQuestion != null) {
            // Reuse the start boundary that checks this connection, grant, live identity, original lifetime and hard expiry.
            if (!manualAdmitted(live, grantEpoch)) {
                clearHeldSilenceQuestion(live)
                return
            }
            if (!heldSilenceQuestionReady(live)) {
                live.revalidationDeferred = false
                return
            }
        }
        // Both direct and deferred starts pass here: a question that stood aside for the
        // request channel is resumed from `ControlLaneFree`, and the credential can have failed
        // while it waited.
        if (live.manualOwners.containsKey(TopicCatalogue.TETHER) || store.snapshot.authResolution == TopicAuthResolution.FAILED) {
            live.revalidationDeferred = false
            return
        }
        if (TopicCatalogue.TETHER !in desired) {
            live.revalidationDeferred = false
            return
        }
        if (live.controlOwner != null) {
            live.revalidationDeferred = true
            return
        }
        if (live.heldSilenceQuestion != null && live.renewalDeferred) {
            // A SilenceDue can precede the queued lane wake after its owner leaves. Preserve the waiting renewal's priority.
            live.revalidationDeferred = true
            post(SessionInput.ControlLaneFree(live.generation))
            return
        }
        live.revalidationDeferred = false
        if (!store.beginRevalidation(TopicCatalogue.TETHER)) return
        startCommand(live, TopicCommandPurpose.REVALIDATION) { setOf(TopicCatalogue.TETHER) }
    }

    /**
     * What a finished command means for the tether topic, by what it was asking.
     *
     * **A first delivery hands its silence over.** Its watchdog asked whether anything is arriving
     * and forty-five seconds said no; that is worth the one quiet question, and it is the same
     * question D14 asks — so it goes through the same door rather than a second one. Without this a
     * topic that never delivered is never asked about at all: the window is only armed by a
     * delivery, so `TopicSilencePolicy` holds it at `NEVER_DELIVERED` for ever.
     *
     * **A revalidation is the one that can degrade.** Degrading needs the acknowledgement *and* the
     * delivery deadline passing with nothing new — `TopicSilencePolicy` puts the second half on the
     * request's own deadlines — so an ending with no answer at all is not a failure of the topic
     * and is taken back instead. The store is asked whether this is still that revalidation: the
     * outcome is computed at the instant the deadline passes and applied a turn later, and a frame
     * whose input was queued before it is handled first, putting the topic back to healthy.
     *
     * **A renewal means nothing here.** It reports no silence at all, and reading its empty answer
     * as one would take back a revalidation that has only just begun.
     */
    private fun applyOutcome(
        live: Connection,
        purpose: TopicCommandPurpose,
        outcome: TopicCommandOutcome
    ) {
        val topic = TopicCatalogue.TETHER
        val silent = (outcome as? TopicCommandOutcome.Acknowledged)?.silent.orEmpty()
        when (purpose) {
            TopicCommandPurpose.FIRST_DELIVERY -> if (topic in silent) startRevalidation(live)

            // A combined command's result is its revalidation's (L-4e E6b); its leases were applied at the acknowledgement.
            TopicCommandPurpose.REVALIDATION,
            TopicCommandPurpose.LEASE_RENEWAL_WITH_REVALIDATION -> {
                if (
                    store.snapshot.stateFor(topic).deliveryState != TopicDeliveryState.REVALIDATING
                ) {
                    return
                }
                if (topic in silent) markDegraded(live, topic) else store.abortRevalidation(topic)
            }

            TopicCommandPurpose.LEASE_RENEWAL -> Unit
        }
    }

    /** Ordinary boundaries share one reading, with the display updated before the raw observer. */
    private fun publishState() {
        val next = store.snapshot
        publishDisplay(next)
        publishIfChanged(next)
    }

    /** One raw publication point; lease expiry also uses it before teardown, without a display. */
    private fun publishIfChanged(next: TopicSubscriptionSnapshot = store.snapshot) {
        if (next == publishedSnapshot) return
        publishedSnapshot = next
        onTopicState(next)
    }

    private fun resetCachedRefresh() {
        resolvedLifetime = null
    }

    /** A hold may have come and gone without its revision reaching this session. */
    private fun invalidateCachedRefresh() {
        resolvedLifetime?.let {
            if (!authority.admits(it)) {
                endGraphUse(it)
                resetCachedRefresh()
            }
        }
    }

    private fun resolveCachedRefresh(lifetime: TopicUseLifetime) {
        resolvedLifetime = lifetime
    }

    /**
     * S4 CUT-CC2b: publishes the P7 permit when its meaning changed (`cut_cc2_agreed.r2.md` §3). Reads session fields only —
     * no issuer, sink or display work — and does not throw. A re-approved grant is automatic only with a live Connection of
     * this fence; foreground is not a condition. The revision counts changes of meaning, null and back included.
     */
    private fun publishPermit() {
        val held = fence
        val next = held?.let { current ->
            val reapproved = reapprovedEpoch == grantEpoch
            val live = connection?.takeIf { !it.ended && it.fence == current }
            TopicGraphRecoveryPermit(
                sessionKey = sessionKey,
                revision = 0L,
                fence = current,
                grantEpoch = grantEpoch,
                reapproved = reapproved,
                connectionGeneration = live?.generation,
                connectionLifetime = live?.lifetime,
                automatic = !stopped && online && access && current != refusedFor && current != identityLostFor &&
                    (!reapproved || live != null)
            )
        }
        val published = permit
        val changed = if (next == null) published != null else published?.copy(revision = 0L) != next
        if (!changed) return
        permitRevision += 1
        permit = next?.copy(revision = permitRevision)
        _permitRevisions.value = permitRevision
    }

    /**
     * Derives the screen's view from the current grant, held prices and transport. Called after every handled input,
     * when a connection ends (including from command callbacks), and when the loop ends. A runtime stop may cancel
     * the scope before its Stop input is handled.
     */
    private fun publishDisplay(topicState: TopicSubscriptionSnapshot = store.snapshot) {
        if (displayPublicationDeferred) return
        // Before the display is derived, so a derivation that throws does not keep the permit back (S4 CUT-CC2b).
        publishPermit()
        val owner = fence?.takeIf { access && !stopped && it != refusedFor && it != identityLostFor }
            ?.let { TopicDisplayOwner(it.identity, grantEpoch) }
        val shown = if (owner == null) TopicRates() else _rates.value
        val containsSeed = owner != null && (
            shown.quotes.keys.any { it !in liveRates.quotes } ||
                (shown.dollarIndex != null && liveRates.dollarIndex == null)
            )
        val connectionState = when {
            !online -> TopicConnectionDisplay.OFFLINE
            connection?.let { it.opened && !it.ended } == true -> TopicConnectionDisplay.OPEN
            else -> TopicConnectionDisplay.DISCONNECTED
        }
        // A hold keeps prices and may keep a reserved rung, but offers no connection recovery while a new use is withheld.
        // This only filters the display: it neither cancels that reservation nor resets the ladder.
        // wanted() excludes every ownerless state except stop; shutDown clears recovery before stop is published.
        val shownRecovery = if (recovery != TopicRecoveryDisplay.None && wanted()) {
            recovery
        } else {
            TopicRecoveryDisplay.None
        }
        // A publication may precede the deliverer's AccessRevised input after a hold spent this use.
        invalidateCachedRefresh()
        val cachedRefreshResolved = owner != null && resolvedLifetime != null
        // K1: with the switch off the snapshot provider is not even called.
        val use = krxEffectiveUse
        val snapshot = krxMemorySnapshot
        val rowAccess = if (runtimeKrxDesiredEnabled && owner != null && use != null &&
            use.lifetime.grant == fence?.grant && snapshot != null
        ) RowAccess(use, snapshot).takeIf { it() } else null
        _display.value = TopicDisplayState(
            owner, shown, containsSeed, connectionState, shownRecovery, cachedRefreshResolved,
            if (owner == null) TopicSubscriptionSnapshot() else topicState,
            rowAccess = rowAccess,
            rowQuoteCurrent = rowAccess != null && krxDisplayScope?.let {
                it.owner == fence && it.use == rowAccess.use
            } == true,
            tetherReceived = rowAccess != null && tetherDelivered
        )
    }

    /** Lets go of the request channel, and wakes whatever stood aside for it. */
    private fun releaseControlLane(live: Connection, commandId: Long) {
        if (live.controlOwner != commandId) return
        live.controlOwner = null
        if (live.renewalDeferred || live.revalidationDeferred || live.recoveryReopenDeferred || live.manualPending.isNotEmpty()) {
            post(SessionInput.ControlLaneFree(live.generation))
        }
    }

    // ---- credential recovery (L-4e E6b) --------------------------------------------------------

    /**
     * What [running] still owed when authentication ended it, kept under its id and ending order.
     *
     * The revalidation only when [ownsRevalidation] was read before its result was applied, and only while still owed; nothing
     * when nothing is.
     */
    private fun recordAuthEnded(
        live: Connection,
        commandId: Long,
        running: RunningCommand,
        authEnd: TopicAuthEnd,
        ownsRevalidation: Boolean,
        manualTargets: Set<String>
    ) {
        val record = AuthEndedRecord(
            purpose = running.purpose,
            authEnd = authEnd,
            firstDeliveryRequired = running.takesFirstDelivery,
            renewalRequired = running.takesRenewal,
            tetherEntryGeneration = running.revalidationEntry?.takeIf { ownsRevalidation && revalidationOwed(it) },
            manual = running.manual?.takeIf { manualTargets.isNotEmpty() }?.let {
                AuthEndedManual(it.grantEpoch, manualTargets.toMutableSet(), it.entryReceiveGeneration)
            }
        )
        if (!record.settled) live.authEnded[commandId] = record
    }

    /**
     * Whether a tether revalidation judged from [entry] is still owed: nothing received since, and still a desired, confirmed,
     * unrefused subscription that has not been degraded.
     *
     * A HEALTHY that `abortRevalidation` wrote is not a receipt, and neither is a REST bootstrap: only the receive generation says.
     */
    private fun revalidationOwed(entry: Long): Boolean {
        val state = store.snapshot.stateFor(TopicCatalogue.TETHER)
        return TopicCatalogue.TETHER in desired && state.desired && state.confirmed && state.rejection == null &&
            state.deliveryState != TopicDeliveryState.DEGRADED && state.receiveGeneration <= entry
    }

    /** A receipt settles automatic delivery, but manual subscribe survives it and another command's confirming ACK. */
    private fun settleAuthEndedObligations(live: Connection) {
        val snapshot = store.snapshot
        live.authEnded.values.forEach { record ->
            record.tetherEntryGeneration?.let { if (!revalidationOwed(it)) record.tetherEntryGeneration = null }
            record.manual?.let { manual ->
                manual.targets.removeAll { topic ->
                    val state = snapshot.stateFor(topic)
                    manual.grantEpoch != grantEpoch || topic !in desired || !state.desired || state.rejection != null
                }
            }
        }
    }

    /**
     * Reopens, once, what authentication ended on [live] before its recovery, when everything still allows it (L-4e E6b §5).
     *
     * Only records whose command has left the connection count — one still here may be a replacement's predecessor that has
     * not finished — and only those that ended before the recovery was decided. A reopen that finds the lane held waits for
     * it and carries nothing: when it runs, all of this is asked again. Nothing registered, nothing consumed.
     */
    private fun reconsiderRecovery(live: Connection) {
        val recovery = live.recoveryCandidate ?: return
        if (current(live.generation) !== live) return
        if (recovery.episode <= consumedRecoveryEpisode) {
            live.recoveryCandidate = null
            live.recoveryReopenDeferred = false
            return
        }
        settleAuthEndedObligations(live)
        live.authEnded.values.removeAll { it.settled }
        val ended = live.authEnded.filter { (id, record) ->
            recovery.recoveredOrder > record.authEnd.endedOrder && id !in live.commands
        }.values
        if (ended.isEmpty()) {
            // A recovery can arrive before the ending it answers is recorded, so it is kept.
            live.recoveryReopenDeferred = false
            return
        }
        // The deadline first, then the session's own facts, then the live identity — which can advance its generation — and
        // then the issuer, as at the other boundaries. The connection's own use still admitted under the session's fence is
        // what [wanted] asks of a new one, and more: a new start is possible whenever that use still is.
        if (enforceLeaseExpiry(live)) return
        if (live.fence != fence || !sessionWanted()) return
        if (!enforceLiveIdentity(live.fence)) return
        if (!authority.admits(live.lifetime)) {
            endGraphUse(live.lifetime)
            return
        }
        // A lane that was just released can still owe a start: `releaseControlLane` only *posts*
        // `ControlLaneFree`. Calls from `CommandDone` and `CredentialRecovered` can run inline,
        // ahead of that queued input. Without the two flags here, a reopen registered
        // now takes the lane and the renewal that was waiting first is deferred again, inverting
        // the order the `ControlLaneFree` handler was written to keep (L-4e E6c). Neither flag can
        // stand with a free lane for long: a ready held D14 question posts its own wake, and a start
        // waiting for controlOwner is woken by the owner's release.
        if (live.controlOwner != null || live.renewalDeferred || live.revalidationDeferred) {
            live.recoveryReopenDeferred = true
            return
        }
        live.recoveryReopenDeferred = false
        reopenAfterRecovery(live, recovery, ended)
    }

    /**
     * One command, on one budget, for what [ended] owes (L-4e E6b §5).
     *
     * Automatic obligations choose the base purpose; any manual subscribe and delivery attach independently. Everything
     * that can refuse is asked before the store is touched, and the episode is consumed in the same turn the command is
     * registered, never without one. The store's authentication verdict is not
     * changed here: only an acknowledgement proves the credential.
     */
    private fun reopenAfterRecovery(live: Connection, recovery: AuthCredentialRecovery, ended: Collection<AuthEndedRecord>) {
        val firstDelivery = ended.any { it.firstDeliveryRequired }
        if (firstDelivery && live.commands.values.any { it.purpose == TopicCommandPurpose.FIRST_DELIVERY }) return
        val manualEntries = linkedMapOf<String, Long>()
        ended.forEach { record ->
            record.manual?.let { manual ->
                manual.targets.forEach { manualEntries[it] = manual.entryReceiveGeneration.getValue(it) }
            }
        }
        val manualTargets = manualEntries.keys.toSet()
        if (manualTargets.isNotEmpty() && !manualAdmitted(live, grantEpoch)) return
        val manualTetherDelivery = manualEntries[TopicCatalogue.TETHER]?.let {
            store.snapshot.stateFor(TopicCatalogue.TETHER).receiveGeneration <= it
        } == true
        val renewal = ended.any { it.renewalRequired }
        // A-only cannot take over the later automatic D. A manual D can, and retains manual state/ending semantics.
        val revalidation = ended.any { it.tetherEntryGeneration != null } && !manualTetherDelivery
        if (revalidation && live.revalidationOwner != null) return
        val firstDeliveryScope = {
            desired.filterTo(mutableSetOf()) { store.snapshot.stateFor(it).rejection == null }
        }
        val renewalScope = {
            (live.renewalScope intersect desired).filterTo(mutableSetOf()) { store.snapshot.stateFor(it).rejection == null }
        }
        if (manualTargets.isEmpty() && !revalidation &&
            !(firstDelivery && firstDeliveryScope().isNotEmpty()) && !(renewal && renewalScope().isNotEmpty())
        ) return
        // Owed, so tether is desired, confirmed and has not spoken; what is left to ask is whether it may start. HEALTHY — which is
        // what the ending's own result left — is marked suspect first; a HEALTHY topic has no attempt spent, so that mark is never
        // left behind by a start that then refuses. The FAILED start guard is not asked: this is the one path a verified recovery
        // reaches, and only an acknowledgement takes the verdict back.
        if (revalidation) {
            markSuspect(live, TopicCatalogue.TETHER)
            if (!store.beginRevalidation(TopicCatalogue.TETHER)) return
        }
        val manual = manualTargets.takeIf { it.isNotEmpty() }?.let { beginManual(live, it, manualEntries.toMap()) }
        val purpose = when {
            firstDelivery -> TopicCommandPurpose.FIRST_DELIVERY
            renewal && revalidation -> TopicCommandPurpose.LEASE_RENEWAL_WITH_REVALIDATION
            renewal -> TopicCommandPurpose.LEASE_RENEWAL
            else -> TopicCommandPurpose.REVALIDATION
        }
        val baseScope = {
            when (purpose) {
                TopicCommandPurpose.FIRST_DELIVERY -> firstDeliveryScope()
                TopicCommandPurpose.LEASE_RENEWAL, TopicCommandPurpose.LEASE_RENEWAL_WITH_REVALIDATION -> renewalScope()
                TopicCommandPurpose.REVALIDATION -> if (revalidation) owedTether() else emptySet()
            }
        }
        consumeRecovery(live, recovery)
        if (firstDelivery) firstDeliveryOutstanding = true
        startCommand(
            live,
            purpose,
            revalidationTopics = { if (revalidation) owedTether() else emptySet() },
            manual = manual,
            automaticRevalidation = revalidation,
            krxSource = KrxAttemptSource.RECOVERY,
            topics = baseScope
        )
    }

    /** Tether while its state still allows a revalidation question: desired and unrefused. */
    private fun owedTether(): Set<String> {
        val state = store.snapshot.stateFor(TopicCatalogue.TETHER)
        return if (TopicCatalogue.TETHER in desired && state.rejection == null) setOf(TopicCatalogue.TETHER) else emptySet()
    }

    private fun consumeRecovery(live: Connection, recovery: AuthCredentialRecovery) {
        consumedRecoveryEpisode = recovery.episode
        live.recoveryCandidate = null
        live.recoveryReopenDeferred = false
    }

    /** The draw the lease policy wants: whole seconds, `0..60`, and only ever subtracted. */
    private fun leaseJitter(): Long =
        (jitter().coerceIn(0.0, 1.0) * TopicLeasePolicy.JITTER_UPPER_BOUND).toLong()

    // ---- keep-alive and endings -------------------------------------------------------------

    private fun startKeepAlive(live: Connection) {
        live.timers += scope.launch {
            while (true) {
                clock.sleep(PING_INTERVAL)
                if (current(live.generation) == null) return@launch
                live.pongAnswered = false
                live.pongDueAtMillis = clock.nowMillis() + PONG_TIMEOUT.inWholeMilliseconds
                if (!live.transport.send(PING)) {
                    post(SessionInput.KeepAliveUnsendable(live.generation))
                    return@launch
                }
                clock.sleep(PONG_TIMEOUT)
                if (current(live.generation) == null) return@launch
                if (!live.pongAnswered) {
                    post(SessionInput.PongOverdue(live.generation))
                    return@launch
                }
            }
        }
    }

    private fun end(live: Connection, cause: TopicDisconnectCause) {
        if (live.ended) return
        val graphStamp = originalKrxGraphWsStamp(live, desired)
        if (krxSession != null) retireKrxCapture(live, KrxRetirementReason.CONNECTION_ENDED)
        live.krxExpiryTimer?.cancel()
        live.krxRenewalTimer?.cancel()
        endKrxRetirements(live)
        live.ended = true
        try {
            offerGraphWsInterruption(live, TopicGraphEventReason.WS_ENDED, desired, TopicGraphEventPayload.WsEnded(cause), graphStamp)
        } finally {
            clearHeldSilenceQuestion(live)
            live.manualPending.clear()
            live.manualOwners.clear()
            resetCachedRefresh()
            live.commands.values.forEach { it.job?.cancel() }
            live.renewalTimer?.cancel()
            live.expiryTimer?.cancel()
            live.timers.forEach(Job::cancel)
            live.transport.cancel()
            if (connection === live) connection = null
            // If an unopened connection ends while wanted() is false, a release before publication must not revive Connecting.
            recovery = TopicRecoveryDisplay.None

            // Desired survives a connection; everything the server told us about it does not. Called
            // at the *end* rather than at the next open, because between the two there is no
            // subscription — a topic still reading as confirmed there is confirmed on a dead socket.
            store.clearConnectionState()
            krxCanonicalScope = null

            if (cause == TopicDisconnectCause.UNEXPECTED && wanted()) scheduleReconnect()
            publishDisplay()
        }
    }

    private fun scheduleReconnect() {
        if (reconnectJob != null) return
        val next = TopicReconnectPolicy.nextAttempt(reconnectAttempt) ?: run {
            recovery = TopicRecoveryDisplay.Exhausted
            return
        }
        // Null only for a jitter outside [0, 1]; the production source is Random.nextDouble(), so this is not a state to display.
        val delay = TopicReconnectPolicy.delayFor(next, jitter()) ?: return
        reconnectAttempt = next
        recovery = TopicRecoveryDisplay.Reconnecting(next)
        val ticket = ++reconnectTicket
        reconnectJob = after(delay) { post(SessionInput.ReconnectDue(ticket)) }
    }

    /** Cancels the timer **and** invalidates anything it has already put on the queue. */
    /**
     * Everything this session holds, let go of once.
     *
     * Shared by `Stop` and by the loop ending for any other reason, so a cancelled scope leaves
     * the same state behind as an orderly stop rather than a socket-shaped hole.
     */
    private fun shutDown(reason: TopicGraphEventReason = TopicGraphEventReason.SCOPE_CANCELLED) {
        try {
            if (!graphHandoverEnded) {
                graphHandoverEnded = true
                val original = graphAuthority ?: TopicGraphAuthority(sessionKey, null, grantEpoch, null)
                val captured = withOriginalKrxGraphSource(original)
                graphAuthority = null
                graphKrxSource = null
                graphDeliveryGaps.clear()
                offerGraphContinuity(TopicGraphEventKind.HANDOVER_ENDED, reason, captured)
            }
        } finally {
            connection?.let { end(it, TopicDisconnectCause.DELIBERATE) }
            cancelReconnect()
            cancelBootstraps()
            restoresOut.values.forEach { it.cancel() }
            restoresOut.clear()
            silenceTimer?.cancel()
            silenceTimer = null
        }
    }

    private fun cancelReconnect() {
        reconnectJob?.cancel()
        reconnectJob = null
        reconnectTicket++
        // Also clears Exhausted on stop: wanted() itself does not test stopped (C2+a-01b).
        recovery = TopicRecoveryDisplay.None
    }

    private fun resubscribeJitter(): Duration =
        RESUBSCRIBE_JITTER_MAX * jitter().coerceIn(0.0, 1.0)

    private fun after(delay: Duration, body: () -> Unit): Job = scope.launch {
        clock.sleep(delay)
        body()
    }

    private companion object {
        /** iOS `connectionTimeout`. Separate from a command's ACK deadline: different failure. */
        val CONNECT_TIMEOUT = 15.seconds
        val PING_INTERVAL = 30.seconds
        val PONG_TIMEOUT = 10.seconds
        val RESUBSCRIBE_JITTER_MAX = 2.seconds
        const val PING = "ping"
    }
}

internal data class KrxSubscriptionRetirement(
    val connectionGeneration: Long,
    val requestId: String,
    val leaseId: String?
)
internal fun interface KrxSubscriptionRetirer {
    fun retire(retirement: KrxSubscriptionRetirement)

    companion object {
        val NONE: KrxSubscriptionRetirer = KrxSubscriptionRetirer { }
        val SESSION: KrxSubscriptionRetirer = KrxSubscriptionRetirer {
            error("SESSION must be dispatched by TopicSessionCoordinator")
        }
    }
}

internal data class KrxRetirementRecord(
    val local: KrxRetirementLocal,
    val wire: KrxRetirementWire,
    val disposition: KrxRetirementDisposition
)
internal enum class KrxRetirementLocal { CLEARED_OLD, NO_OWNED_LOCAL }
internal enum class KrxRetirementWire {
    SKIPPED_CLOSED, SKIPPED_NEWER_CAPTURE, ACCEPTED_UNCONFIRMED, FAILED_FALSE, FAILED_EXCEPTION
}
internal enum class KrxRetirementDisposition {
    OPEN_CONNECTION_BOUND, LOCAL_CONNECTION_ENDED, SUPERSEDED_BY_NEW_CAPTURE
}
