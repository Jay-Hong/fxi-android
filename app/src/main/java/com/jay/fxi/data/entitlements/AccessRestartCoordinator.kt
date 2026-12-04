package com.jay.fxi.data.entitlements

import com.jay.fxi.data.entitlements.control.*
import com.jay.fxi.data.entitlements.purge.PurgeCause
import com.jay.fxi.data.entitlements.purge.PurgeControlConfirmedRead
import kotlinx.coroutines.sync.Mutex

/** Completed means that the occurrence plan's removal was confirmed saved. */
internal fun interface AccessPurgePort {
    suspend fun settle(): PurgeResult
}

/** The coordinator mutex owns these orders. A new settlement invalidates every older start on its axis. */
internal class FreshAccessAdmission {
    private val awaiting = mutableMapOf<PurgeScope, Long?>()
    private val minimumStart = mutableMapOf<PurgeScope, Long>()

    fun close(axes: Set<PurgeScope>) {
        axes.forEach { awaiting[it] = null }
    }

    fun awaitFreshApproval(order: Long) {
        for (axis in awaiting.keys.toList()) if (awaiting[axis] == null) {
            awaiting[axis] = order
            minimumStart[axis] = order
        }
    }

    fun eligible(axis: PurgeScope, order: Long): Boolean =
        (axis !in awaiting || awaiting[axis] != null) && order > (minimumStart[axis] ?: Long.MIN_VALUE)

    fun approve(axis: PurgeScope, order: Long) {
        if (eligible(axis, order)) awaiting.remove(axis)
    }

    fun blocked(axis: PurgeScope): Boolean = axis in awaiting
    fun needsSettlement(): Boolean = awaiting.any { it.value == null }
}

/** Step decisions and command refs belong to one access coordinator. Purge work and lifetime drains run outside its mutex. */
internal class AccessRestartCoordinator(
    private val owner: DataStoreAccessEpochStore,
    private val purge: AccessPurgePort,
    private val deletionPending: () -> Boolean,
    private val clock: BootReadingSource,
    private val drainLocal: suspend (ControlNode, SettlementExecutor, Long) -> HoldRecoveryClosure.SameProcess?,
    private val previousClosure: (ControlNode, SettlementExecutor) -> HoldRecoveryClosure.AfterRestart?
) {
    @Volatile private var removalUnconfirmed = false

    suspend fun purgePass(): Boolean {
        removalUnconfirmed = true
        val saved = purge.settle() == PurgeResult.Completed
        if (saved) removalUnconfirmed = false
        return saved
    }

    private val controls = ControlRecordStore(owner, bootReadingSource = clock)
    private val read = PurgeControlConfirmedRead(owner)
    private val runner = ControlRestartRunner(read, controls)
    // Archived holds already carry the issuing origin and intents carry the issuing session.
    // Use the owner's tracking lifetime for both so the process owner can identify the scope to prove closed.
    private val origin = LifetimeId(controls.trackingLifetimeId.value)
    private val orders = LifecycleOrderSource(origin)
    private val session = controls.newSessionId()
    private var bindingSession = controls.newSessionId()
    private val localSources = mutableSetOf<String>()
    private val endedIntents = mutableSetOf<String>()
    private var uncertainAddition: CommandRef? = null
    private var releasing: CommandRef? = null

    /** Preserve the same generic command across response loss, including during evidence release. */
    private suspend fun saveAddition(ref: CommandRef): ControlStoreResult.Confirmed? {
        uncertainAddition = ref
        val result = controls.execute(ref)
        if (result !is ControlStoreResult.Unconfirmed) uncertainAddition = null
        if (result !is ControlStoreResult.Confirmed) return null
        uncertainAddition = null
        releasing = ref
        return result.takeIf { finishRelease() }
    }

    private suspend fun finishRelease(): Boolean {
        val ref = releasing ?: return true
        when (controls.releaseAfterConsumption(ref)) {
            is ControlCommandReleaseResult.Released, is ControlCommandReleaseResult.AlreadyReleased -> releasing = null
            else -> return false
        }
        return true
    }

    private suspend fun finishAdds(): Boolean {
        if (!finishRelease()) return false
        val ref = uncertainAddition ?: return true
        return saveAddition(ref) != null
    }
    private val activeIntents = mutableMapOf<PurgeScope, RecoveryIntentV1>()

    private data class PendingCommand(
        val ref: CommandRef,
        val context: AttemptContext,
        val step: RestartStep,
        val rotation: Boolean,
        var confirmed: Boolean = false,
        val nullCause: PurgeCause? = null,
        val nullBefore: AccessEpochRecord? = null
    )

    private var pending: PendingCommand? = null
    private val nullLandings = mutableMapOf<NullTargetSeal, Pair<AccessEpochRecord, AccessEpochRecord>>()

    fun consumeNullLandings(ledger: LossSealLedger) {
        for ((seal, records) in nullLandings) ledger.releaseByRotation(seal, records.first, records.second)
        nullLandings.clear()
    }

    private class Drain(val source: ControlNode, val executor: SettlementExecutor, val generation: Long) {
        @Volatile var proof: HoldRecoveryClosure.SameProcess? = null
    }

    private val drainLock = Mutex()
    @Volatile private var drain: Drain? = null

    /** The coordinator calls this after releasing its mutex. An old result belongs only to its captured request. */
    suspend fun drainIfRequested() {
        val request = drain ?: return
        if (request.proof != null || !drainLock.tryLock()) return
        try {
            if (drain === request && request.proof == null)
                request.proof = drainLocal(request.source, request.executor, request.generation)
        } finally { drainLock.unlock() }
    }

    private fun localProof(source: ControlNode, executor: SettlementExecutor, generation: Long): HoldRecoveryClosure.SameProcess? {
        var request = drain
        if (request == null || request.source.toPayloadEntry() != source.toPayloadEntry() ||
            request.executor != executor || request.generation != generation) {
            request = Drain(source, executor, generation)
            drain = request
        }
        return request.proof
    }

    fun forgetBinding() {
        bindingSession = controls.newSessionId()
        drain = null
        endedIntents.addAll(localSources)
        activeIntents.clear()
        // Query finally removes the registration, including after an identity change.
    }

    /** Called with admission closed to the retired work. No command or snapshot survives an owner change. */
    suspend fun step(identity: RestartIdentity, binding: Long, generation: Long?, quiescent: Boolean,
        decisionGeneration: Long = binding): RestartStep {
        if (deletionPending()) return RestartStep.IdentityFirst(RestartIdentity.DELETION_PENDING)
        val stopped = RestartStep.ReRead
        if (!finishAdds()) return stopped
        val latest = owner.load()
        activeIntents.entries.removeAll { (axis, value) ->
            value.ownerUid != latest.ownerUid || value.targetEpoch != LossObligations.epochOf(latest, axis)
        }
        if (pending != null) {
            val command = checkNotNull(pending)
            if (!quiescent) return stopped
            val closureGeneration = command.context.intentRecovery?.generation ?: command.context.holdRecovery?.generation
            if ((command.context.binding != binding || (closureGeneration != null && closureGeneration != decisionGeneration)) && !command.confirmed) {
                if (!confirm(command, previous = true)) return stopped
            }
            if (!finish(command)) return stopped
        }
        if (identity == RestartIdentity.SAME_UID) {
            val snapshot = (read.read() as? RestartRead.Confirmed)?.snapshot ?: return stopped
            val control = snapshot.control as? ControlRecordRead.Supported
            if (control != null && control.schemaVersion == 2 && !control.blocksProtectedAdmission) {
                val previous = (control.metadata as ControlMetadataRead.V2).evidence.entries
                    .filterIsInstance<ControlEvidenceEntryRead.Interpreted>().firstOrNull {
                        it.value is AppliedEvidence.Settlement || it.value is AppliedEvidence.Lifecycle
                    }
                if (previous != null) {
                    if (!quiescent || !reclaim(previous, control, binding, latest.ownerUid)) return stopped
                    return RestartStep.ReclaimPreviousLifetimeEvidence
                }
            }
        }
        val initial = runner.run(identity, activeIntents.values.mapTo(mutableSetOf()) { it.id })
        if (initial !is RestartRunResult.Handoff) return stopped
        return when (val step = initial.step) {
            RestartStep.RecoverIntent, RestartStep.RecoverHold, RestartStep.SettleSeal -> {
                if (!quiescent) return stopped
                val snap = (read.read() as? RestartRead.Confirmed)?.snapshot ?: return stopped
                val record = snap.control as? ControlRecordRead.Supported ?: return stopped
                if (ControlLifecycleBoundary.rawProblem(record.original) != null) return stopped
                val raw = record.original
                val before = FenceV1(raw[DataStoreAccessEpochStore.OWNER_UID], raw[DataStoreAccessEpochStore.USER_EPOCH],
                    raw[DataStoreAccessEpochStore.KRX_EPOCH])
                val executor = SettlementExecutor(before.ownerUid, binding, origin)
                val ctx = AttemptContext(before.ownerUid, binding, origin, signOutOpen = false, identityPersistencePending = false)
                val cmd = when (step) {
                    RestartStep.SettleSeal -> {
                        val rows = record.rows(ControlKind.SEAL)
                        val row = rows.firstOrNull { (it.value as SealV1).settlement == null } ?: return stopped
                        val seal = row.value as SealV1
                        val same = seal.key.ownerUid == before.ownerUid
                        val order = orders.issue(binding) ?: return stopped
                        val demand = SettlementDemand(before.ownerUid, binding, EventOrderV1(origin, order.value),
                            if (seal.key.axis == PurgeScope.USER) RefreshIntent.FORCE_PREMIUM else RefreshIntent.FORCE_ENTITLEMENTS)
                        val current = same && seal.key.epoch == before.epoch(seal.key.axis)
                        val rotation = current && seal.kind == SealTargetKind.NAMESPACE
                        val ref = when {
                            rotation -> controls.prepareRotation(listOf(row.original), before, origin, demand)
                            seal.kind == SealTargetKind.NAMESPACE ->
                                controls.prepareRetiredNamespaceSettlement(row.original, before, executor, demand.takeIf { same })
                            same -> controls.prepareCurrentNullSettlement(listOf(row.original), record, before, executor, demand)
                            else -> controls.prepareRetiredNullSettlement(listOf(row.original), before, executor)
                        }
                        PendingCommand(ref, ctx, step, rotation)
                    }
                    else -> {
                        val intent = step == RestartStep.RecoverIntent
                        val kind = if (intent) ControlKind.RECOVERY_INTENT else ControlKind.HOLD
                        val source = record.rows(kind).firstOrNull { row ->
                            activeIntents.values.none { it == row.value }
                        }?.original ?: return stopped
                        val live = LifecycleBinding(executor, before.ownerUid?.let { uid -> generation?.let { IdentityV1(uid, it) } },
                            binding, bindingSession)
                        // The coordinator has closed the source and verified that no registered request remains.
                        val sourceId = (ControlSchema.read(kind, source) ?: return stopped).id
                        val closure = if (sourceId in localSources)
                            localProof(source, executor, decisionGeneration) ?: return stopped
                        else previousClosure(source, executor) ?: return stopped
                        val joined = (closure as? HoldRecoveryClosure.SameProcess)?.joinedWork.orEmpty()
                        val runtime = HoldRecoveryRuntime(live, decisionGeneration, true, joined, closure)
                        if (intent) PendingCommand(controls.prepareRecoverIntent(RecoverIntentInput(source, before, live, closure), orders),
                            ctx.copy(intentRecovery = runtime), step, false)
                        else {
                            val guard = record.rows(ControlKind.DEMAND).singleOrNull { it.value is ScheduleGuardV1 }?.original
                            PendingCommand(controls.prepareRecoverHold(RecoverHoldInput(source, guard, before, live, closure, clock.read()), orders),
                                ctx.copy(holdRecovery = runtime), step, false)
                        }
                    }
                }
                pending = cmd
                if (finish(cmd)) step else stopped
            }
            RestartStep.AwaitFreshApproval -> if (removalUnconfirmed) RestartStep.Purge else step
            else -> step
        }
    }

    private suspend fun reclaim(row: ControlEvidenceEntryRead.Interpreted, record: ControlRecordRead.Supported,
        binding: Long, ownerUid: String?): Boolean {
        val applied = row.value
        val tracker = controls.trackingLifetimeId
        if (applied.ownerTrackingLifetimeId == tracker.value) return false
        val executor = SettlementExecutor(ownerUid, binding, origin)
        val ended = previousClosure(row.original, executor) ?: return false
        if (ended.source != row.original || ended.executor != executor ||
            ended.previousTrackingLifetimeId != applied.ownerTrackingLifetimeId ||
            !ended.previousCallerEnded || !ended.previousStorageScopeEnded) return false
        val item = when (applied) {
            is AppliedEvidence.Settlement -> {
                val seals = record.rows(ControlKind.SEAL).associateBy { it.value.id }
                PreviousEvidenceSelection.Item.Settlement(applied.commandId, row.original,
                    applied.sealIds.map { seals[it]?.original ?: return false })
            }
            is AppliedEvidence.Lifecycle -> PreviousEvidenceSelection.Item.Lifecycle(applied.commandId, row.original)
            else -> return false
        }
        val closure = PreviousReclamationClosure(setOf(applied.commandId), tracker, session, binding, binding,
            emptySet(), emptySet(), emptySet(), true, true, ended.previousStorageScopeEnded, true)
        return controls.reclaimPreviousSettlementOrLifecycleEvidence(PreviousEvidenceSelection(listOf(item)), closure) is
            PreviousEvidenceReclamationResult.Reclaimed
    }

    private suspend fun confirm(command: PendingCommand, previous: Boolean): Boolean {
        val cause = command.nullCause
        val result = when {
            cause != null -> controls.runLiveNull(command.ref, command.context, cause, previous)
            previous -> controls.confirmPrevious(command.ref)
            else -> controls.execute(command.ref, command.context)
        }
        if (result !is ControlStoreResult.Confirmed) return false
        command.nullBefore?.let { before ->
            val input = (command.ref.body as ControlCommandBody.RotateAndSettleCurrentNull).input
            val after = owner.load()
            if (FenceV1(after.ownerUid, after.userAccessEpoch, after.krxCapabilityEpoch) != input.after) return false
            for (axis in input.axes) nullLandings[NullTargetSeal(before.ownerUid, axis)] = before to after
        }
        command.confirmed = true
        return true
    }

    private suspend fun finish(command: PendingCommand): Boolean {
        val ref = command.ref
        if (!command.confirmed && !confirm(command, previous = false)) return false
        // No request receives this ref. The saved demand and journal own the follow-up.
        val generation = command.context.binding
        val closure = TerminationClosure(ref, ref.ownerTrackingLifetimeId, ref.id, generation, generation, true,
            emptySet(), emptySet(), emptySet(), true, session)
        val consumed = RotationConsumption(true, true)
        val result = when {
            ref.lifecycleState == ControlCommandLifecycle.TERMINATION_PENDING -> controls.retryTermination(ref, closure)
            command.rotation -> controls.completeAfterConsumption(ref, closure, consumed)
            command.step == RestartStep.SettleSeal -> controls.completeSettlementAfterConsumption(ref, closure, consumed)
            else -> controls.completeLifecycleAfterConsumption(ref, closure, consumed)
        }
        if (result !is ControlCompletionResult.Completed && result !is ControlCompletionResult.AlreadyTerminated) return false
        pending = null
        drain = null
        return true
    }

    private fun ControlRecordRead.Supported.rows(kind: ControlKind) =
        arrays.getValue(kind).entries.filterIsInstance<ControlEntryRead.Interpreted>()

    private val registered = mutableMapOf<Long, LifecycleQueryRegistration>()

    private val journalAtStart = mutableMapOf<Long, Map<PurgeScope, Long>>()

    fun endQuery(order: Long) {
        registered.remove(order)
        journalAtStart.remove(order)
    }

    suspend fun journalChangesSinceStart(order: Long): Set<PurgeScope> {
        val start = journalAtStart[order] ?: return PurgeScope.entries.toSet()
        val current = owner.queryJournalOrders()
        return PurgeScope.entries.filterTo(mutableSetOf()) { start[it] != current[it] }
    }

    suspend fun registerQuery(order: Long, fence: AccessFence, identity: EntitlementsIdentity?, generation: Long,
        binding: Long, intent: RefreshIntent, invalidations: Long): Boolean {
        if (pending != null || deletionPending()) return false
        val stamp = owner.queryJournalOrders()
        val auth = identity?.let { IdentityV1(it.ownerUid, it.authGeneration) } ?: return false
        if (auth.ownerUid != fence.ownerUid) return false
        val control = (read.read() as? RestartRead.Confirmed)?.snapshot?.control as? ControlRecordRead.Supported ?: return false
        val rows = control.rows(ControlKind.DEMAND)
        val guards = rows.mapNotNull { it.value as? ScheduleGuardV1 }
        if (guards.size > 1) return false
        val guard = guards.singleOrNull()
        if (guard?.floor?.let { (it.remainingAt(clock.read()) ?: Long.MAX_VALUE) > 0 } == true) return false
        val live = LifecycleBinding(SettlementExecutor(fence.ownerUid, binding, origin), auth, binding, bindingSession)
        val old = rows.filter { row ->
            val demand = row.value as? DemandV1
            demand != null && demand.ownerUid == fence.ownerUid && (demand.binding != binding || demand.raisedAt.origin != origin)
        }.map { it.original }
        val oldAuth = guard?.auth
        if (oldAuth != null && !DemandAuthBoundary.scope(oldAuth, live)) {
            if (registered.isNotEmpty()) return false
            val closure = LifecycleBindingClosure(oldAuth, true, emptySet(), emptySet(), generation)
            val ctx = AttemptContext(fence.ownerUid, binding, origin, false, false,
                demandAuth = DemandAuthRuntime(live, auth, generation, closure = closure))
            val ref = controls.prepareEndAuthBinding(rows.single { it.value == guard }.original, old, live, closure, live, orders)
            if (!executeLifecycle(ref, ctx)) return false
        } else if (old.isNotEmpty()) {
            val ctx = AttemptContext(fence.ownerUid, binding, origin, false, false,
                demandAuth = DemandAuthRuntime(live, auth, generation))
            if (!executeLifecycle(controls.prepareRebindRequests(old, live, orders), ctx)) return false
        }
        val start = orders.issue(binding) ?: return false
        val query = StartedQueryV1(FenceV1(fence.ownerUid, fence.userAccessEpoch, fence.krxCapabilityEpoch), generation,
            auth, EventOrderV1(origin, start.value), binding, intent, invalidations)
        registered[order] = LifecycleQueryRegistration(order.toString(), query)
        journalAtStart[order] = stamp
        return true
    }

    suspend fun consumeApproval(order: Long, identity: EntitlementsIdentity, outcome: EntitlementsOutcome.StableActive): Boolean {
        if (journalChangesSinceStart(order).isNotEmpty()) return false
        val reg = registered[order] ?: return false
        val query = reg.started
        val auth = IdentityV1(identity.ownerUid, identity.authGeneration)
        val read = (read.read() as? RestartRead.Confirmed)?.snapshot?.control as? ControlRecordRead.Supported ?: return false
        val rows = read.rows(ControlKind.DEMAND)
        val owed = rows.filter { (it.value as? DemandV1)?.ownerUid == identity.ownerUid && it.value is DemandV1 }
        if (owed.isEmpty()) return true
        if (owed.any { !DemandAuthBoundary.request(it.value as DemandV1, query) }) return false
        val live = LifecycleBinding(SettlementExecutor(identity.ownerUid, query.binding, origin), auth, query.binding, bindingSession)
        val now = clock.read()
        val decision = AcceptedQueryDecision(reg, LifecycleQuerySource.REGISTERED_QUERY, auth, query.fence, query.generation,
            query.fence, query.generation, outcome, LifecycleReapproval.APPROVED, now, now, origin)
        val ctx = AttemptContext(identity.ownerUid, query.binding, origin, false, false,
            demandAuth = DemandAuthRuntime(live, auth, query.generation, registered.values.toList()))
        val guard = rows.singleOrNull { it.value is ScheduleGuardV1 }?.original
        return executeLifecycle(controls.prepareSettleQuery(owed.map { it.original }, guard, null, live, decision, orders), ctx)
    }

    private suspend fun executeLifecycle(ref: CommandRef, ctx: AttemptContext): Boolean {
        if (pending != null) return false
        val command = PendingCommand(ref, ctx, RestartStep.AwaitFreshApproval, false)
        pending = command
        return finish(command)
    }

    /** Confirm loss provenance before the first rotation. Restart can finish an interrupted retirement from its seals. */
    suspend fun rotateAfterConfirmation(record: AccessEpochRecord, axes: Set<PurgeScope>, binding: Long,
        historicalNull: Set<PurgeScope>, cause: PurgeCause, rotate: suspend (Set<PurgeScope>) -> AccessEpochRecord): AccessEpochRecord {
        check(pending == null) { "An earlier control command still owns its rotation" }
        check(beforeLoss(record, axes, binding, historicalNull)) { "Unconfirmed loss controls" }
        if (historicalNull.isEmpty()) return rotate(axes)
        val control = (read.read() as? RestartRead.Confirmed)?.snapshot?.control as? ControlRecordRead.Supported
            ?: error("Unconfirmed null seals")
        val before = FenceV1(record.ownerUid, record.userAccessEpoch, record.krxCapabilityEpoch)
        check(ControlLifecycleBoundary.fence(control.original, before))
        val targets = historicalNull.map { axis ->
            control.rows(ControlKind.SEAL).single {
                val seal = it.value as SealV1
                seal.key == SealKey(record.ownerUid, axis, null) && seal.settlement == null
            }.original
        }
        val executor = SettlementExecutor(record.ownerUid, binding, origin)
        val order = checkNotNull(orders.issue(binding))
        val intent = if (PurgeScope.USER in historicalNull) RefreshIntent.FORCE_PREMIUM else RefreshIntent.FORCE_ENTITLEMENTS
        val demand = SettlementDemand(record.ownerUid, binding, EventOrderV1(origin, order.value), intent)
        val ref = controls.prepareCurrentNullSettlement(targets, control, before, executor, demand)
        val command = PendingCommand(ref, AttemptContext(record.ownerUid, binding, origin, false, false),
            RestartStep.SettleSeal, rotation = false, nullCause = cause, nullBefore = record)
        pending = command
        check(finish(command)) { "Null retirement awaits durable confirmation" }
        val remaining = axes - historicalNull
        return if (remaining.isEmpty()) owner.load() else rotate(remaining)
    }

    private suspend fun beforeLoss(record: AccessEpochRecord, axes: Set<PurgeScope>, binding: Long,
        historicalNull: Set<PurgeScope>): Boolean {
        if (!finishAdds()) return false
        val observed = (read.read() as? RestartRead.Confirmed)?.snapshot?.control as? ControlRecordRead.Supported ?: return false
        val fence = FenceV1(record.ownerUid, record.userAccessEpoch, record.krxCapabilityEpoch)
        if (observed.schemaVersion != 2 || observed.blocksProtectedAdmission ||
            !ControlLifecycleBoundary.fence(observed.original, fence)) return false
        val seals = observed.rows(ControlKind.SEAL).map { it.value as SealV1 }
        val missing = axes.filter { axis ->
            seals.none { it.key == SealKey(record.ownerUid, axis, fence.epoch(axis).takeUnless { axis in historicalNull }) && it.settlement == null }
        }
        val intent = if (PurgeScope.USER in axes) RefreshIntent.FORCE_PREMIUM else RefreshIntent.FORCE_ENTITLEMENTS
        val mutations = missing.map { axis ->
            controls.addition(ControlKind.SEAL) { id ->
                val epoch = fence.epoch(axis).takeUnless { axis in historicalNull }
                set("id", ControlScalar.Text(id))
                set("kind", ControlScalar.Text(if (epoch == null) "NULL_NAMESPACE" else "NAMESPACE"))
                set("ownerUid", record.ownerUid?.let(ControlScalar::Text) ?: ControlScalar.Null)
                set("axis", ControlScalar.Text(axis.name))
                if (epoch != null) set("epoch", ControlScalar.Text(epoch))
            }
        }.toMutableList()
        if (observed.rows(ControlKind.DEMAND).mapNotNull { it.value as? DemandV1 }.none {
                it.ownerUid == record.ownerUid && it.binding == binding && it.raisedAt.origin == origin && it.intent >= intent
            }) {
            val order = orders.issue(binding) ?: return false
            mutations += controls.addition(ControlKind.DEMAND) { id ->
                set("id", ControlScalar.Text(id))
                set("kind", ControlScalar.Text("REQUEST"))
                set("ownerUid", record.ownerUid?.let(ControlScalar::Text) ?: ControlScalar.Null)
                set("binding", ControlScalar.Integer(binding))
                set("originLifetimeId", ControlScalar.Text(origin.value))
                set("intent", ControlScalar.Text(intent.name))
                set("raisedAt", ControlScalar.Integer(order.value))
            }
        }
        if (mutations.isEmpty()) return true
        val ref = controls.prepare(*mutations.toTypedArray())
        val result = saveAddition(ref) ?: return false
        return ControlLifecycleBoundary.fence(result.snapshot.record.original, fence)
    }

    fun prepareHold(binding: Long, axes: Set<PurgeScope>, outcome: EntitlementsOutcome,
        provenance: ControlBuilder.() -> Unit): CommandRef {
        val capture = clock.read()
        val action = controls.addition(ControlKind.HOLD) { id ->
            set("id", ControlScalar.Text(id))
            set("originLifetimeId", ControlScalar.Text(origin.value))
            set("binding", ControlScalar.Integer(binding))
            set("axes", ControlScalar.Names(axes.map { it.name }))
            objectField("outcome") {
                val kind = when (outcome) {
                    is EntitlementsOutcome.StableActive -> HoldOutcomeKind.STABLE_ACTIVE
                    is EntitlementsOutcome.StableInactive -> HoldOutcomeKind.STABLE_INACTIVE
                    is EntitlementsOutcome.Pending -> HoldOutcomeKind.PENDING
                    EntitlementsOutcome.PremiumRequired -> HoldOutcomeKind.PREMIUM_REQUIRED
                    EntitlementsOutcome.KrxEntitlementRequired -> HoldOutcomeKind.KRX_ENTITLEMENT_REQUIRED
                    is EntitlementsOutcome.Indeterminate -> error("indeterminate outcome has no retirement")
                }
                set("kind", ControlScalar.Text(kind.name))
                val visible = when (outcome) {
                    is EntitlementsOutcome.StableActive -> outcome.krxVisible
                    is EntitlementsOutcome.StableInactive -> outcome.krxVisible
                    is EntitlementsOutcome.Pending -> outcome.krxVisible
                    else -> null
                }
                if (visible != null) set("krxVisible", ControlScalar.Flag(visible))
                if (outcome is EntitlementsOutcome.Pending) set("retryAfterSeconds",
                    outcome.retryAfterSeconds?.toLong()?.let(ControlScalar::Integer) ?: ControlScalar.Null)
            }
            objectField("provenance", provenance)
            val wait = (outcome as? EntitlementsOutcome.Pending)?.retryAfterSeconds?.toLong()
            if (wait != null) objectField("floor") {
                set("anchorBootId", capture.bootId?.let(ControlScalar::Text) ?: ControlScalar.Null)
                set("anchorElapsedMillis", ControlScalar.Integer(capture.elapsedMillis))
                set("waitMillis", ControlScalar.Integer(Math.multiplyExact(wait, 1000L)))
                set("originLifetimeId", ControlScalar.Text(origin.value))
            }
        }
        localSources += (action as ControlMutation.Add).proposedId
        return controls.prepare(action)
    }

    suspend fun confirmHold(command: CommandRef): Boolean {
        if (releasing === command) return finishRelease()
        if (uncertainAddition !== command && !finishAdds()) return false
        if (command.lifecycleState == ControlCommandLifecycle.RELEASED) return true
        return saveAddition(command) != null
    }

    /** Require the exact intent to be present in a confirmed record before issuing protected work. */
    suspend fun protect(record: AccessEpochRecord, axes: Set<PurgeScope>, starting: Boolean = false): Boolean {
        if (deletionPending() || !finishAdds()) return false
        val snapshot = (read.read() as? RestartRead.Confirmed)?.snapshot ?: return false
        val control = snapshot.control as? ControlRecordRead.Supported ?: return false
        val fence = FenceV1(record.ownerUid, record.userAccessEpoch, record.krxCapabilityEpoch)
        if (control.schemaVersion != 2 || control.blocksProtectedAdmission ||
            ControlLifecycleBoundary.rawProblem(control.original) != null ||
            !ControlLifecycleBoundary.fence(control.original, fence)) return false
        if (axes.any { fence.epoch(it) == null }) return false
        val evidence = (control.metadata as ControlMetadataRead.V2).evidence.entries
        if (snapshot.journal is com.jay.fxi.data.entitlements.purge.PurgeControlSnapshotRead.Journal.WrongType) return false
        if (!starting && snapshot.journal is com.jay.fxi.data.entitlements.purge.PurgeControlSnapshotRead.Journal.Present) {
            val entries = snapshot.journal as com.jay.fxi.data.entitlements.purge.PurgeControlSnapshotRead.Journal.Present
            if (entries.entries.any { row -> row !is com.jay.fxi.data.entitlements.purge.JournalEntry.Owed ||
                    row.pending.scopes.any { it in axes } }) return false
        }
        if (control.rows(ControlKind.SEAL).any { (it.value as SealV1).key.axis in axes } ||
            control.rows(ControlKind.HOLD).any { (it.value as RestoredHold).axes.any { axis -> axis in axes } }) return false
        for (axis in axes) {
            val epoch = fence.epoch(axis)
            val exact = control.rows(ControlKind.RECOVERY_INTENT).map { it.value as RecoveryIntentV1 }.singleOrNull {
                it.id !in endedIntents && it.sessionId == origin.value && it.ownerUid == record.ownerUid && it.axis == axis && it.targetEpoch == epoch
            }
            if (control.rows(ControlKind.RECOVERY_INTENT).any {
                    val intent = it.value as RecoveryIntentV1
                    intent.axis == axis && intent != exact
                }) return false
            if (exact != null) {
                activeIntents[axis] = exact
                continue
            }
            if (evidence.isNotEmpty()) return false
            val action = controls.addition(ControlKind.RECOVERY_INTENT) { id ->
                set("id", ControlScalar.Text(id))
                set("sessionId", ControlScalar.Text(origin.value))
                set("ownerUid", record.ownerUid?.let(ControlScalar::Text) ?: ControlScalar.Null)
                set("axis", ControlScalar.Text(axis.name))
                set("targetEpoch", epoch?.let(ControlScalar::Text) ?: ControlScalar.Null)
            }
            val ref = controls.prepare(action)
            localSources += (action as ControlMutation.Add).proposedId
            val saved = saveAddition(ref) ?: return false
            val adopted = saved.snapshot.record.rows(ControlKind.RECOVERY_INTENT).map { it.value as RecoveryIntentV1 }.singleOrNull {
                it.id in saved.effectiveIds && it.id !in endedIntents && it.sessionId == origin.value && it.ownerUid == record.ownerUid && it.axis == axis && it.targetEpoch == epoch
            } ?: return false
            activeIntents[axis] = adopted
        }
        return true
    }
}
