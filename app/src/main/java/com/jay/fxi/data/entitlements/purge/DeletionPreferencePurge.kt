package com.jay.fxi.data.entitlements.purge

import com.jay.fxi.data.entitlements.DeletionAuthorizationSource
import com.jay.fxi.data.entitlements.PurgeNamespace
import com.jay.fxi.data.entitlements.PurgeScope
import com.jay.fxi.data.entitlements.RetirementObservation
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/**
 * Under the access owner's serial section, read a fresh observation and invoke use exactly once. Hold the section until
 * use returns and propagate failures.
 */
internal fun interface DeletionPreferenceAccess {
    suspend fun withCurrentObservation(use: suspend (RetirementObservation) -> Unit)
}

/** A storage owner fixes its manifest ID when defining its drain, deletion and read-only absence check. */
internal abstract class DeletionPreferencePurge(private val targetId: String) {
    /** Close admission for the retiring lifetime and await every accepted writer that can still change this target. */
    protected abstract suspend fun closeAndDrain(request: PurgeRequest)

    /**
     * Read the complete owned namespace without writing. Return true only for confirmed absence and false only for
     * confirmed presence. Throw if ownership or storage cannot be read.
     */
    protected abstract suspend fun isAbsent(uid: String): Boolean

    protected abstract suspend fun remove(request: PurgeRequest, authorization: DeletionAuthorization): TargetOutcome

    internal suspend fun executePreferencePurge(
        source: DeletionAuthorizationSource,
        ticket: DeletionAuthorizationSource.Ticket?,
        raw: String,
        request: PurgeRequest,
        access: DeletionPreferenceAccess
    ): TargetOutcome? {
        val caller = currentCoroutineContext()
        caller.ensureActive()
        if (ticket == null || ticket.row != raw || ticket.targetId != targetId || ticket.scope != PurgeScope.USER) return null
        val canonical = PurgeManifest.byId(targetId) ?: return null
        val record = ticket.record
        val retirement = record.retirement ?: return null
        val obligation = retirement.obligation(record.ownerUid)
        val namespace = PurgeNamespace(record.ownerUid, retirement.after.user, retirement.after.capability, obligation.pending)
        val expected = PurgeRequest(canonical, ticket.scope, obligation.cause, namespace)
        if (canonical.classification != PurgeClassification.ACCOUNT_DELETION_ONLY ||
            request != expected) return null

        fun checkAfterReturn() = caller.ensureActive()
        fun failed(reason: String, cause: Throwable): TargetOutcome.Failed {
            caller.ensureActive()
            return TargetOutcome.Failed(reason, cause)
        }
        return try {
            closeAndDrain(expected)
            var result: TargetOutcome? = null
            access.withCurrentObservation { observed ->
                var outcome: TargetOutcome? = null
                val consumed = source.consume(ticket, { observed }) {
                    // Keep target I/O failures inside apply. The record store handles its own I/O errors separately.
                    outcome = try {
                        caller.ensureActive()
                        if (isAbsent(record.ownerUid)) TargetOutcome.NothingToRemove else {
                            val authorization = DeletionAuthorization(record.ownerUid, record.operationId, true)
                            caller.ensureActive()
                            val removed = remove(expected, authorization)
                            checkAfterReturn()
                            if (removed is TargetOutcome.Failed || isAbsent(record.ownerUid)) removed
                            else TargetOutcome.Failed("Preference deletion did not confirm absence")
                        }
                    } catch (failure: Throwable) {
                        failed("Preference storage failed", failure)
                    }
                }
                result = if (consumed) outcome else null
            }
            checkAfterReturn()
            result
        } catch (failure: Throwable) {
            failed("Preference purge failed", failure)
        }
    }
}
