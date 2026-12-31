package com.jay.fxi.service

import com.jay.fxi.data.auth.AuthIdentityFence
import kotlin.random.Random
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * S1 (D21): the later tries of a registration that failed for now, as iOS PushNotificationService makes them: six in
 * all, 1, 2, 4, 8 and 16 seconds apart (±20%), never inside a wait the server stated.
 *
 * One registration is pending at a time. An evaluation that sees what the pending tries started from leaves them to go on; any
 * other — another session, a permission, premium or token change — takes over, and one overtaken while it was still being
 * answered starts none, unless it was refused and no tries are left to meet that refusal. Each try is a whole evaluation, so a
 * sign-out, a deletion or a lost grant in the meantime stops it at admission, and nothing here waits inside a lock.
 *
 * A refusal (403) is not decided until the server has been asked about premium afresh, and the server may put that question
 * off longer than the tries last. So the question outlives them: it is asked again when the server next confirms premium,
 * whoever asked, or when the same moment is evaluated again.
 */
internal class PushRegistrationRetry(
    private val scope: CoroutineScope,
    private val floorMillis: () -> Long,
    /** True once the server, asked after this call, has said that premium stands; false when it has not said so. */
    private val confirmPremium: suspend (AuthIdentityFence) -> Boolean,
    /** Moves each time the server confirms premium to a fresh question, whoever asked it. */
    private val confirmations: StateFlow<Long>,
    private val spread: (Long) -> Long = { (it * (0.8 + Random.nextDouble() * 0.4)).toLong() },
    private val reportFailure: () -> Unit = {}
) {
    // Guarded by this object's monitor; never held across a suspension.
    private var evaluations = 0L
    private var later: Job? = null
    private var laterSeen: Any? = null
    /** The tries are spent and only the server's word is awaited: an evaluation of the same moment may ask again. */
    private var laterOnlyWaits = false

    /**
     * [seen] is what this evaluation is about: its session and whatever else of the moment can change the answer. A token just
     * announced is [renewed]: the tries pending are not about it, whatever they saw.
     */
    suspend fun evaluate(
        owner: AuthIdentityFence?, seen: Any?, renewed: Boolean = false, attempt: suspend () -> RegisterOutcome?
    ): RegisterOutcome? {
        val evaluation = begin(seen, renewed) ?: return null
        val outcome = attempt()
        if (owner != null && outcome in TRIED_AGAIN) follow(evaluation, seen, outcome) { tryAgain(it, owner, outcome, attempt) }
        return outcome
    }

    @Synchronized
    private fun begin(seen: Any?, renewed: Boolean): Long? {
        if (!renewed && !laterOnlyWaits && later?.isActive == true && laterSeen == seen) return null
        later?.cancel()
        later = null
        return ++evaluations
    }

    @Synchronized
    private fun onlyWaits(evaluation: Long, waiting: Boolean) {
        if (evaluation == evaluations) laterOnlyWaits = waiting
    }

    @Synchronized
    private fun follow(evaluation: Long, seen: Any?, outcome: RegisterOutcome?, tries: suspend (Long) -> Unit) {
        // The registration remembers a refusal, so the tries pending meet an overtaken one's too. With none pending nobody would ask.
        if (evaluation != evaluations && (outcome != RegisterOutcome.POST_REFUSED || later?.isActive == true)) return
        // Only an overtaken one's can still be there: its question passes to the newer.
        later?.cancel()
        val current = evaluations
        laterSeen = seen
        laterOnlyWaits = false
        later = scope.launch {
            try {
                tries(current)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                reportFailure()
            }
        }
    }

    private suspend fun tryAgain(
        evaluation: Long, owner: AuthIdentityFence, first: RegisterOutcome?, attempt: suspend () -> RegisterOutcome?
    ) {
        var outcome = first
        var confirmed = false
        var waits = 0
        while (outcome in TRIED_AGAIN) {
            if (outcome == RegisterOutcome.POST_REFUSED) {
                // A 403 after the server confirmed premium afresh stands.
                if (confirmed) return
                val before = confirmations.value
                confirmed = confirmPremium(owner)
                if (!confirmed) {
                    // Put off or undecided: the question is repeated, not the POST.
                    if (waits < LATER_TRIES) {
                        withTimeoutOrNull(spread(1_000L shl waits++)) { confirmations.first { it != before } }
                    } else {
                        onlyWaits(evaluation, true)
                        confirmations.first { it != before }
                        onlyWaits(evaluation, false)
                    }
                    continue
                }
                // The one POST a confirmation allows, whichever try the refusal was.
                delay(floorMillis())
            } else {
                if (waits == LATER_TRIES) return
                delay(maxOf(spread(1_000L shl waits++), floorMillis()))
            }
            outcome = attempt()
        }
    }

    private companion object {
        const val LATER_TRIES = 5
        val TRIED_AGAIN = setOf(
            RegisterOutcome.POST_FAILED, RegisterOutcome.NO_TOKEN, RegisterOutcome.POST_REFUSED, RegisterOutcome.ACCESS_UNSETTLED,
            RegisterOutcome.LEDGER_UNAVAILABLE
        )
    }
}
