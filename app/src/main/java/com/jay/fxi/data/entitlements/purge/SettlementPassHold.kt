package com.jay.fxi.data.entitlements.purge

import com.jay.fxi.data.entitlements.PurgeResult

/**
 * Lets a build stand between the access coordinator and a settlement pass.
 *
 * No production build binds one: the pass then runs as it is asked for. The journey build binds one so a
 * journey that seeds journal rows can keep them unsettled until it has looked at them.
 */
internal fun interface SettlementPassHold {
    /**
     * Runs [pass] and returns its answer, or answers without running it.
     *
     * An answer given without running [pass] must not be [PurgeResult.Completed]: nothing was settled.
     */
    suspend fun around(pass: suspend () -> PurgeResult): PurgeResult
}
