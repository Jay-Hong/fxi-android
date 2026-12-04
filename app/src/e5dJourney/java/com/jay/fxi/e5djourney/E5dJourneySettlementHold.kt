package com.jay.fxi.e5djourney

import com.jay.fxi.data.entitlements.PurgeResult
import com.jay.fxi.data.entitlements.purge.SettlementPassHold
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Keeps the purge journal rows a journey seeds unsettled until the journey has looked at them (§4 ⑩).
 *
 * The app settles its journal on its own. A journey that seeds two rows and then compares the journal's
 * bytes across a death needs those rows to stay, so it asks for the hold before it seeds.
 *
 * The mark is stored, not remembered: the next process holds from its first pass, and the journey's
 * `configure` and `disable`, which clear the store, release it. A held pass is not run and answers
 * [PurgeResult.Deferred], as a pass that settled nothing does.
 */
internal class E5dJourneySettlementHold(
    private val marked: () -> Boolean,
    private val mark: () -> Unit,
    /** P3i-6b D1: each pass's outcome, `Held` for one this hold answered. */
    private val observe: (String) -> Unit = {}
) : SettlementPassHold {
    // One pass at a time, so asking for the hold waits for the pass that is running.
    private val passes = Mutex()

    override suspend fun around(pass: suspend () -> PurgeResult): PurgeResult = passes.withLock {
        if (marked()) PurgeResult.Deferred("The journey holds the settlement of the purge journal").also { observe("Held") }
        else pass().also { observe(it.javaClass.simpleName) }
    }

    /** Returns once no pass is running and every later one is held. */
    suspend fun hold() = passes.withLock { mark() }
}
