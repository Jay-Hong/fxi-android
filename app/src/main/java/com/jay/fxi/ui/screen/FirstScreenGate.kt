package com.jay.fxi.ui.screen

import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.jay.fxi.data.auth.AuthIdentityFence
import com.jay.fxi.data.entitlements.OwnedPremiumAccess
import com.jay.fxi.data.entitlements.PremiumAccessState
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged

/**
 * S10-53: how long this process's first screen may show the splash where the free surface would be, so a subscriber does
 * not see the free surface pass by while the server is asked (`ANDROID_V2_PLAN.md` D23, `Resolving`).
 *
 * Display only. It opens nothing: the premium surface still needs [PremiumAccessState.PremiumConfirmed], and
 * [rootDestinationFor] is unchanged. RevenueCat's local answer is read here for one thing, whether waiting is worth it.
 */
internal sealed interface FirstScreenPhase {
    /** No armed Root has been composed in this process. */
    data object Unstarted : FirstScreenPhase

    /** The first identity is still being restored. [owner] is the first live session seen, null until there is one. */
    data class Waiting(val deadline: Long, val deletionRevision: Long, val owner: AuthIdentityFence? = null) : FirstScreenPhase

    /** For the rest of the process. */
    data object Ended : FirstScreenPhase
}

/** What one composition of the armed Root reads. */
internal data class FirstScreenFacts(
    val destination: RootDestination,
    /** The live session, or null while there is no user. */
    val identity: AuthIdentityFence?,
    /** The access Root decided on, already checked against the live session. */
    val access: PremiumAccessState,
    /** The same access as published, with the session it is bound to. */
    val owned: OwnedPremiumAccess,
    val deletionRevision: Long,
    /** See [localPremiumPossible]. */
    val localPremiumPossible: Boolean,
    /** The server confirmed premium before this process had a Root, so its first answer is already in. Read at the start only. */
    val confirmedBefore: Boolean
)

/** The phase [facts] lead to at [now]. Pure; [FirstScreenPhase.Ended] is final. */
internal fun nextFirstScreenPhase(phase: FirstScreenPhase, facts: FirstScreenFacts, now: Long): FirstScreenPhase {
    val waiting = when (phase) {
        FirstScreenPhase.Ended -> return FirstScreenPhase.Ended
        is FirstScreenPhase.Waiting -> phase
        FirstScreenPhase.Unstarted ->
            if (facts.confirmedBefore) return FirstScreenPhase.Ended
            else FirstScreenPhase.Waiting(now + FIRST_SCREEN_LIMIT_MILLIS, facts.deletionRevision)
    }
    val bound = facts.owned.uid?.let { uid -> facts.owned.authGeneration?.let { AuthIdentityFence(uid, it) } }
    val owner = waiting.owner ?: facts.identity
    val stands = now < waiting.deadline &&
        facts.deletionRevision == waiting.deletionRevision &&
        // No user yet, or access not bound yet, ends nothing; another user or another session does.
        facts.identity == owner && (bound == null || bound == owner) &&
        when (facts.destination) {
            RootDestination.Splash -> true
            // A decision that moves access out of NoGrant ends it, a pending or undecided one included. A cached ACTIVE and
            // a grant still withheld leave NoGrant here and have another question owed, so neither ends it alone.
            RootDestination.FreeSnapshot -> facts.access == PremiumAccessState.NoGrant && facts.localPremiumPossible
            RootDestination.Login, RootDestination.Premium -> false
        }
    return if (stands) waiting.copy(owner = owner) else FirstScreenPhase.Ended
}

/** From the first armed Root, the time before there is a user included. */
internal const val FIRST_SCREEN_LIMIT_MILLIS = 3_000L

/**
 * Whether RevenueCat may still say premium: its first load is not over, or it is premium. Loading does not mean a request
 * is out; without a live session none is sent, so this alone may never turn false and the deadline is what bounds it.
 *
 * Within one session the manager publishes the flag before it clears [loading], and both are read again here in the
 * opposite order, so a finished load is never paired with the flag from before it.
 */
internal fun localPremiumPossible(loading: StateFlow<Boolean>, premium: StateFlow<Boolean>): Flow<Boolean> =
    combine(loading, premium) { _, _ -> readLocalPremiumPossible(loading, premium) }.distinctUntilChanged()

internal fun readLocalPremiumPossible(loading: StateFlow<Boolean>, premium: StateFlow<Boolean>): Boolean =
    loading.value || premium.value

/**
 * The process's one [FirstScreenPhase], in memory only, so a second Activity of the same process does not wait again.
 * Used on the main thread: a composition reads [next], and [settle] keeps it once that composition is applied.
 */
@Singleton
class FirstScreenGate internal constructor(private val now: () -> Long) {
    @Inject constructor() : this(SystemClock::elapsedRealtime)

    /** Snapshot state, so an end reaches every Root of the process, not only the one that came to it. */
    private var phase by mutableStateOf<FirstScreenPhase>(FirstScreenPhase.Unstarted)

    internal fun next(facts: FirstScreenFacts): FirstScreenPhase = nextFirstScreenPhase(phase, facts, now())

    /** An end is final, and a wait already kept is not restarted by another Root's: it only learns its owner. */
    internal fun settle(next: FirstScreenPhase) {
        val kept = phase
        phase = when {
            kept == FirstScreenPhase.Ended -> kept
            kept is FirstScreenPhase.Waiting && next is FirstScreenPhase.Waiting -> kept.copy(owner = kept.owner ?: next.owner)
            else -> next
        }
    }

    /** The deadline passed, or a deletion lock or recovery surface is shown. */
    internal fun end() {
        phase = FirstScreenPhase.Ended
    }

    /** Returns at [deadline]; a caller that was stopped meanwhile asks again and waits only what is left. */
    internal suspend fun awaitDeadline(deadline: Long) {
        while (true) {
            val left = deadline - now()
            if (left <= 0) return
            delay(left)
        }
    }
}
