package com.jay.fxi.data.local

import com.jay.fxi.data.entitlements.purge.PurgeCause
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

internal sealed interface CutoverSettlement {
    data object Removed : CutoverSettlement
    data object VerifiedAbsent : CutoverSettlement
    data class Failed(val cause: Throwable) : CutoverSettlement
    data class Deferred(val reason: String) : CutoverSettlement
}

private class ConsumerNotReady : Exception()

/** Called under the owning migration's mutex. The probe samples current consumer readiness without waiting. */
internal suspend fun LocalMigrationJournal.settleCutover(
    target: LegacyMigrationTarget,
    cause: PurgeCause,
    deletion: ConfirmedDeletionCutover?,
    ready: suspend () -> Boolean,
    sweep: suspend () -> Boolean
): CutoverSettlement {
    var removed: Boolean? = null
    try {
        currentCoroutineContext().ensureActive()
        val stage = stage(target)
        if (deletion != null) {
            check(deletion.permits(cause)) { "Deletion cutover is outside its confirmed USER row" }
            currentCoroutineContext().ensureActive()
            removed = sweep()
        } else {
            if (stage == null) check(detect(target) == MigrationAdvance.Advanced)
            if (stage == null || stage == LegacyMigrationStage.DETECTED) {
                check(cutover(target) {
                    if (!ready()) throw ConsumerNotReady()
                } == MigrationAdvance.Advanced)
            }

            if (stage == LegacyMigrationStage.LEGACY_DELETED) {
                removed = sweep()
            } else {
                check(deleteLegacy(target) {
                    removed = sweep()
                    currentCoroutineContext().ensureActive()
                } == MigrationAdvance.Advanced)
            }
        }
        currentCoroutineContext().ensureActive()
        return if (checkNotNull(removed)) CutoverSettlement.Removed else CutoverSettlement.VerifiedAbsent
    } catch (_: ConsumerNotReady) {
        currentCoroutineContext().ensureActive()
        return CutoverSettlement.Deferred("Consumer not ready for ${target.key} ($cause)")
    } catch (cancelled: CancellationException) {
        currentCoroutineContext().ensureActive()
        return CutoverSettlement.Failed(cancelled)
    } catch (failure: Exception) {
        currentCoroutineContext().ensureActive()
        return CutoverSettlement.Failed(failure)
    }
}
