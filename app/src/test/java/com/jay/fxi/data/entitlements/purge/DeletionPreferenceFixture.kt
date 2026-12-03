package com.jay.fxi.data.entitlements.purge

import com.jay.fxi.data.auth.AuthIdentityFence
import com.jay.fxi.data.entitlements.*
import com.jay.fxi.data.local.*
import com.jay.fxi.domain.model.GraphSeriesSelection
import java.io.File
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.rules.TemporaryFolder

internal abstract class DeletionPreferenceFixture {
    @get:Rule val temp = TemporaryFolder()
    protected val owner = AuthIdentityFence("A", 1)
    protected val plan = DeletionRetirement(DeletionEpochs("u0", "c0"), DeletionEpochs("u1", "c1"))
    protected val row = "A|u0|c0|USER,CAPABILITY|ACCOUNT_DELETION"
    protected val graph = checkNotNull(PurgeManifest.byId(GraphSelectionPurgeAdapter.TARGET_ID))
    protected val other = checkNotNull(PurgeManifest.byId("datastore:fxi_user_intent"))
    protected val user = PurgeScope.USER
    protected val cap = PurgeScope.CAPABILITY
    protected val both = PurgeScope.entries.toSet()
    protected val ns = PurgeNamespace("A", "u1", "c1", plan.obligation("A").pending)
    protected val request = PurgeRequest(graph, user, PurgeCause.ACCOUNT_DELETION, ns)
    protected val graphFile by lazy { IntentStoreHarness(File(temp.root, "selection.preferences_pb")) }
    private val accessFile by lazy { File(temp.root, "access.preferences_pb") }
    private var accessRecord: P3i1Record? = null
    protected val accessOwner get() = checkNotNull(accessRecord)
    protected val serial = Mutex()
    private fun newRecords() = DeletionRecordStore({ temp.root }, DeletionAdmissionStore())
    protected var records = newRecords()
        private set
    protected var source = DeletionAuthorizationSource(records)
        private set
    protected lateinit var record: DeletionRecord

    @After fun close() = runBlocking {
        graphFile.close()
        accessRecord?.store?.close()
        Unit
    }

    protected suspend fun seed(text: String?, epochs: DeletionEpochs = plan.after, uid: String = owner.uid) = serial.withLock {
        PurgeSettlementContractTest.seed(accessOwner, uid, epochs.user, epochs.capability, text)
    }

    protected suspend fun observation(): RetirementObservation {
        val snapshot = P3i1Settle.confirmedRead(accessOwner.owner)
        val prefs = snapshot.control.original
        return RetirementObservation(prefs[DataStoreAccessEpochStore.OWNER_UID], DeletionEpochs(
            checkNotNull(prefs[DataStoreAccessEpochStore.USER_EPOCH]),
            checkNotNull(prefs[DataStoreAccessEpochStore.KRX_EPOCH])
        ), snapshot.journal)
    }

    protected val access = DeletionPreferenceAccess { use -> serial.withLock { use(observation()) } }

    protected suspend fun issue(
        raw: String = row, current: DeletionRecord = record, target: PurgeTarget = graph, axis: PurgeScope = user
    ) = serial.withLock {
        val observed = observation()
        source.issue(current, raw, axis, target.id) { observed }
    }

    protected suspend fun reissue(): DeletionAuthorizationSource.Ticket? = serial.withLock {
        val observed = observation()
        val raw = observed.confirmedRow(record.ownerUid, checkNotNull(record.retirement)) ?: return@withLock null
        source.issue(record, raw, user, graph.id) { observed }
    }

    protected suspend fun prepare(text: String = row) {
        accessRecord = P3i1Record(accessFile)
        seed(null, plan.before)
        records.read()
        val initial = checkNotNull(records.begin(owner))
        assertNull("requesting phase", issue(current = initial))
        val sent = checkNotNull(records.markSending(initial, owner))
        val deleted = checkNotNull(records.serverDeleted(sent, sent))
        val reserved = serial.withLock { checkNotNull(records.reserve(deleted, plan, observation())) }
        seed(text)
        record = serial.withLock { checkNotNull(records.confirmRotation(reserved, observation())) }
    }

    protected suspend fun restart() {
        accessOwner.store.close()
        accessRecord = P3i1Record(accessFile)
        records = newRecords()
        record = (records.read() as DeletionSnapshot.Active).record
        source = DeletionAuthorizationSource(records)
    }

    protected suspend fun journal() = PurgeSettlementContractTest.journal(accessOwner)

    protected suspend fun runTarget(
        work: DeletionPreferencePurge, ticket: DeletionAuthorizationSource.Ticket?, req: PurgeRequest = request,
        raw: String = row, locked: DeletionPreferenceAccess = access
    ) = work.executePreferencePurge(source, ticket, raw, req, locked)

    protected fun selection(id: String) = GraphSeriesSelection(setOf(id), setOf(id))
    protected fun key(uid: String, tab: String = "usd", audience: GraphSelectionAudience = GraphSelectionAudience.PREMIUM) =
        GraphSelectionKey(uid, audience, tab)

    protected suspend fun IntentStoreHarness.Opened.write(key: GraphSelectionKey) {
        assertEquals(GraphSelectionWriteResult.Committed, store.writeGraphSelection(key, selection(key.tab)))
    }
}
