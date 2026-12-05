package com.jay.fxi.data.repository

import android.content.Context
import com.jay.fxi.FXiApplication
import com.jay.fxi.admission.DeletionGate
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

/**
 * The process deletion gate's publication revision, read only. It moves on every gate publication — the first disk read, a
 * hold, a cancellation, the final release — so the history entries recheck on each. A trigger to recheck, never a decision:
 * whoever rechecks reads the gate and the store again.
 */
@Singleton
internal class DeletionAdmissionRevisions(gate: DeletionGate) {
    @Inject constructor(@ApplicationContext context: Context) : this((context.applicationContext as FXiApplication).deletionGate)

    val revisions: Flow<Long> = gate.state.map { it.revision }
}
