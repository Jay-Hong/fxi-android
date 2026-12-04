package com.jay.fxi.data.entitlements.purge

import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.PreferencesSerializer
import androidx.datastore.preferences.core.byteArrayPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.mutablePreferencesOf
import androidx.datastore.preferences.core.stringPreferencesKey
import com.jay.fxi.data.entitlements.CapabilityScopePurger
import com.jay.fxi.data.entitlements.DataStoreAccessEpochStore
import com.jay.fxi.data.entitlements.PurgeNamespace
import com.jay.fxi.data.entitlements.PurgeResult
import com.jay.fxi.data.entitlements.PurgeScope
import com.jay.fxi.data.entitlements.RecordTransactionDecision
import com.jay.fxi.data.entitlements.UnimplementedScopePurger
import com.jay.fxi.data.entitlements.UserScopePurger
import com.jay.fxi.data.entitlements.control.ControlRecordKeys
import com.jay.fxi.data.entitlements.control.ControlStoreTestStorage
import com.jay.fxi.data.entitlements.control.RestartRead
import com.jay.fxi.data.entitlements.control.SealSourceTripwire
import com.jay.fxi.data.entitlements.purge.PurgeSettlementEngine.Apply
import com.jay.fxi.data.entitlements.purge.PurgeSettlementEngine.AxisResult
import com.jay.fxi.data.entitlements.purge.PurgeSettlementEngine.Confirmation
import com.jay.fxi.data.entitlements.purge.PurgeSettlementEngine.Hold
import com.jay.fxi.data.entitlements.purge.PurgeSettlementEngine.LineWork
import com.jay.fxi.data.entitlements.purge.PurgeSettlementEngine.Plan
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okio.buffer
import okio.source
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * The common settlement contract (P3-i step 1, design P3i-1 r1·r2, agreement record r1, implementation review r1).
 *
 * Every row drives the dormant [PurgeSettlementEngine] through the shared [P3i1Settle] driver against the
 * record's real owner over a real file, except J06's premise table, which feeds the engine snapshots directly.
 * Expected journals are written out here as literal text, not derived from the engine, so a removal that is
 * wrong in the engine cannot also be wrong in the expectation. Settlement inputs carry a readable schema-2
 * control state; a record still owed recovery is R4LegacySettlementContractTest's.
 */
class PurgeSettlementContractTest {

    @get:Rule val folder = TemporaryFolder()
    private val opened = mutableListOf<P3i1Record>()

    @After fun close() = runBlocking { opened.forEach { it.store.close() } }

    private fun storage(name: String = "record-${opened.size}") =
        P3i1Record(File(folder.root, "$name.preferences_pb")).also { opened += it }

    /** Closes [record]'s owner and opens a new one over the same file: a restart. */
    private suspend fun reopen(record: P3i1Record): P3i1Record {
        record.store.close()
        return P3i1Record(record.file).also { opened += it }
    }

    private val derivedUser = PurgeTarget("test:derived-user", PurgeClassification.DERIVED_HERE, setOf(PurgeScope.USER), "test", "")
    private val derivedCapability =
        PurgeTarget("test:derived-capability", PurgeClassification.DERIVED_HERE, setOf(PurgeScope.CAPABILITY), "test", "")
    private val userPreference =
        PurgeTarget("test:user-preference", PurgeClassification.ACCOUNT_DELETION_ONLY, setOf(PurgeScope.USER), "test", "")

    @Test fun S01_settlementCallersAndUnwiredEngine() {
        val root = SealSourceTripwire.sourceRoot(File(checkNotNull(System.getProperty("user.dir"))), System.getProperty("fxi.seal.sourceRoot"))
        val sources = SealSourceTripwire.read(root)
        val declaration = "main/java/com/jay/fxi/data/entitlements/purge/PurgeSettlementEngine.kt"
        assertTrue("S01 premise: the walk sees the engine", declaration in sources)
        assertTrue("S01 premise: the walk sees other production code", sources.keys.any { it.endsWith("ManifestScopePurger.kt") })
        val callers = sources.filter { (path, text) -> path != declaration && Regex("\\bPurgeSettlementEngine\\b").containsMatchIn(text) }.keys
        assertEquals("S01: settlement engine callers",
            setOf(declaration.replace("PurgeSettlementEngine", "PurgeSettlementRunner"),
                declaration.replace("PurgeSettlementEngine", "SettlementAxisExecutor"),
                declaration.replace("PurgeSettlementEngine", "KnownRowKeepSettlement"),
                "main/java/com/jay/fxi/data/local/ConfirmedDeletionCutover.kt",
                "main/java/com/jay/fxi/data/entitlements/DeletionSettlementOwner.kt"), callers)
        val engine = sources.getValue(declaration)
        for (wiring in listOf("@Inject", "@Provides", "@Module", "@Binds", "transactRecord", "updateData", "purgeUserScope", "purgeCapabilityScope"))
            assertFalse("S01: the engine decides only; found $wiring", engine.contains(wiring))
    }

    @Test fun J01_eachLineCarriesItsOwnCause_evenWhenTheObligationIsTheSame() = settle {
        val s = storage()
        val lines = listOf("u-a|U0||USER", "u-a|U0||USER|SIGN_OUT", "u-a|U0||USER|ACCOUNT_DELETION")
        seed(s, owner = "u-a", user = "U1", capability = "C1", journal = lines.joinToString("\n"))
        val derived = Recording()
        val preference = Recording()
        val run = P3i1Settle.once(s.owner, P3i1Settle.manifest(
            mapOf(derivedUser.id to derived, userPreference.id to preference), listOf(derivedUser, userPreference)))

        assertEquals("J01: every request names the cause of the line it came from",
            listOf(Triple(PurgeCause.UNKNOWN, PurgeScope.USER, derivedUser.id),
                Triple(PurgeCause.SIGN_OUT, PurgeScope.USER, derivedUser.id),
                Triple(PurgeCause.ACCOUNT_DELETION, PurgeScope.USER, derivedUser.id)),
            derived.seen.map { Triple(it.cause, it.scope, it.target.id) })
        assertEquals("J01: answers are attributed to position and exact text",
            lines.mapIndexed { i, raw -> Triple(i, raw, PurgeScope.USER) }, run.results.map { Triple(it.index, it.raw, it.axis) })
        assertEquals("J01: no unauthorised deletion reaches the user's own preferences", 0, preference.seen.size)
        assertEquals("J01: only the deletion line stays owed", "u-a|U0||USER|ACCOUNT_DELETION", journal(s))
    }

    @Test fun J02_oneTargetsSuccessDoesNotSettleAnotherTargetsObligation() = settle {
        val s = storage()
        val line = "u-a||C0|CAPABILITY|CAPABILITY_REVOKE"
        seed(s, owner = "u-a", user = "U1", capability = "C1", journal = line)
        val recorder = Recording()
        val run = P3i1Settle.once(s.owner, P3i1Settle.manifest(mapOf("memory:graph_recorder" to recorder)))
        assertEquals("J02 premise: the registered target ran", 1, recorder.seen.size)
        assertTrue("J02: a manifest target with no adapter keeps the axis owed, got ${run.results}",
            run.results.single().result is PurgeResult.Deferred)
        assertEquals("J02: nothing removed", line, journal(s))

        val t = storage()
        seed(t, owner = "u-a", user = "U1", capability = "C1", journal = line)
        val positive = P3i1Settle.once(t.owner, P3i1Settle.manifest(mapOf("memory:graph_recorder" to Recording(), "file:graph_v2_krx" to Recording())))
        assertEquals("J02 control: every applicable target answered", PurgeResult.Completed, positive.results.single().result)
        assertNull("J02 control: the last line removes the key", journal(t))

        val u = storage()
        seed(u, owner = "u-a", user = "U1", capability = "C1", journal = "u-a|U0||USER|SIGN_OUT")
        val topic = P3i1Settle.once(u.owner, P3i1Settle.manifest(mapOf("datastore:fxi_topic_last_known" to Recording())))
        assertTrue("J02: the full USER manifest stays owed when only topic succeeds", topic.results.single().result is PurgeResult.Deferred)
        assertEquals("J02: nothing removed", "u-a|U0||USER|SIGN_OUT", journal(u))
    }

    @Test fun J03_aFailureOutranksADeferral() = settle {
        val s = storage()
        val line = "u-a||C0|CAPABILITY|CAPABILITY_REVOKE"
        seed(s, owner = "u-a", user = "U1", capability = "C1", journal = line)
        val run = P3i1Settle.once(s.owner, P3i1Settle.manifest(
            mapOf("memory:graph_recorder" to Recording { TargetOutcome.Failed("boom") })))
        val result = run.results.single().result
        assertTrue("J03: failure is reported over the missing adapter, got $result",
            result is PurgeResult.Failed && (result.cause as PurgeTargetsFailedException).targets == listOf("memory:graph_recorder: boom"))
        assertEquals("J03: nothing removed", line, journal(s))
    }

    @Test fun J04_aLineIsRemovedOnlyWhenEveryAxisItNamesCompleted() = settle {
        val s = storage()
        val line = "u-a|U0|C0|CAPABILITY,USER|SIGN_OUT"
        seed(s, owner = "u-a", user = "U1", capability = "C1", journal = line)
        val user = Recording()
        val run = P3i1Settle.once(s.owner, P3i1Settle.manifest(mapOf(derivedUser.id to user), listOf(derivedUser, derivedCapability)))
        assertEquals("J04 premise: one call per axis", 1, user.seen.size)
        assertEquals("J04 premise: USER completed, CAPABILITY still owed",
            listOf(PurgeScope.CAPABILITY to false, PurgeScope.USER to true),
            run.results.map { it.axis to (it.result == PurgeResult.Completed) })
        assertEquals("J04: a half-settled line is not removed", Plan.NothingToSave, run.plan)
        assertEquals("J04: nothing removed", line, journal(s))

        val t = storage()
        seed(t, owner = "u-a", user = "U1", capability = "C1", journal = line)
        P3i1Settle.once(t.owner, P3i1Settle.manifest(
            mapOf(derivedUser.id to Recording(), derivedCapability.id to Recording()), listOf(derivedUser, derivedCapability)))
        assertNull("J04 control: both axes completed, the line is removed", journal(t))
    }

    @Test fun J05_onlyTheSettledOccurrenceGoes_everyOtherLineKeepsItsTextAndPlace() = settle {
        val s = storage()
        val lines = listOf(
            "from|a|later|build|with|fields",
            "u-a|U0||USER|SIGN_OUT",
            "u-a|U0||USER|SIGN_OUT",
            "u-a|U0||USER|PREMIUM_REVOKE",
            "u-a|U9||USER",
            "u-a|U0",
            "u-a|U0||",
            "u-a|U0||USER,USER",
            "u-a|U0||FOO",
            "u-a|U0||USER|NOPE",
            "u-a|U0||USER,USER|SIGN_OUT"
        )
        seed(s, owner = "u-a", user = "U1", capability = "C1", journal = lines.joinToString("\n"))
        val derived = Recording { if (seen.size == 1) TargetOutcome.Removed else TargetOutcome.Failed("kept") }
        val run = P3i1Settle.once(s.owner, P3i1Settle.manifest(mapOf(derivedUser.id to derived), listOf(derivedUser)))
        assertEquals("J05: what each line is", listOf(
            Hold.UNINTERPRETABLE, null, null, null, null,
            Hold.DAMAGED, Hold.DAMAGED, Hold.DAMAGED, Hold.DAMAGED,
            Hold.UNINTERPRETABLE, Hold.UNINTERPRETABLE), run.work.map { it.hold })
        assertEquals("J05: only worked lines reach a target", 4, derived.seen.size)
        assertEquals("J05 premise: exactly the first occurrence settled", listOf(1), (run.plan as Plan.Remove).indices)
        val expected = (lines.take(1) + lines.drop(2)).joinToString("\n")
        assertEquals("J05: the disk journal is the expected text, byte for byte", expected.toByteArray(Charsets.UTF_8).toList(),
            checkNotNull(journal(s)).toByteArray(Charsets.UTF_8).toList())
        assertEquals("J05: SAVED", Confirmation.SAVED, run.confirmation)
    }

    @Test fun J06_aPlanFromAnOlderSnapshotIsNeverWritten() = settle {
        val s = storage()
        seed(s, owner = "u-a", user = "U1", capability = "C1", journal = "u-a|U0||USER")
        val onlyU0 = Recording { if (it.namespace.pending.userAccessEpoch == "U0") TargetOutcome.Removed else TargetOutcome.Failed("not this one") }
        val writesBefore = intArrayOf(0)
        val run = P3i1Settle.once(s.owner, P3i1Settle.manifest(mapOf(derivedUser.id to onlyU0), listOf(derivedUser)), beforeApply = {
            s.owner.beginRotation(rotateUser = true, rotateKrx = false)
            writesBefore[0] = s.store.storage.writes
        })
        assertEquals("J06: the stale plan is refused", Apply.Stale, run.applied)
        assertEquals("J06: refusing writes nothing", writesBefore[0], s.store.storage.writes)
        assertEquals("J06: the line another writer added is kept", "u-a|U0||USER\nu-a|U1||USER|UNKNOWN", journal(s))
        assertEquals("J06: a refused plan is not saved", Confirmation.UNCONFIRMED, run.confirmation)

        P3i1Settle.once(s.owner, P3i1Settle.manifest(mapOf(derivedUser.id to onlyU0), listOf(derivedUser)))
        assertEquals("J06: planning again from the new snapshot settles only what completed", "u-a|U1||USER|UNKNOWN", journal(s))

        val t = storage()
        seed(t, owner = "u-a", user = "U1", capability = "C1", journal = "u-a|U0||USER|SIGN_OUT")
        val writes = intArrayOf(0)
        val raced = P3i1Settle.once(t.owner, P3i1Settle.manifest(mapOf(derivedUser.id to Recording()), listOf(derivedUser)), beforeApply = {
            t.store.data.edit { it.remove(JOURNAL) }
            writes[0] = t.store.storage.writes
        })
        assertEquals("J06: another writer's removal makes the plan stale", Apply.Stale, raced.applied)
        assertEquals("J06: this driver writes nothing", writes[0], t.store.storage.writes)
        assertEquals("J06: a removal that was not this plan's is not saved", Confirmation.UNCONFIRMED, raced.confirmation)
        assertNull("J06 premise: the other writer's removal is what the disk shows", journal(t))
    }

    @Test fun J06_thePremiseIsTheWholeRecordButTheOwnersBarrier() {
        val base = record(owner = "u-a", user = "U1", capability = "C1", journal = "u-a|U0||USER|SIGN_OUT\nu-a|U9||USER") {
            it[BLOB] = byteArrayOf(1, 2, 3)
        }
        val read = PurgeControlSnapshotReader().read(base)
        val line = PurgeSettlementEngine.work(read)[0]
        val plan = PurgeSettlementEngine.plan(read, listOf(AxisResult(read, 0, line.raw, PurgeScope.USER, PurgeResult.Completed)))
            as Plan.Remove
        val expected = "u-a|U9||USER"

        fun written(latest: Preferences) = (PurgeSettlementEngine.applyIfCurrent(plan, latest) as Apply.Write).candidate
        val barrier = base.toMutablePreferences().apply { this[BARRIER] = 7L }
        assertEquals("J06: the owner's barrier is not a premise", 7L, written(barrier)[BARRIER])
        assertEquals(expected, written(barrier)[JOURNAL])
        assertEquals(Confirmation.SAVED, PurgeSettlementEngine.confirm(plan, written(barrier)))
        val sameBytes = base.toMutablePreferences().apply { this[BLOB] = byteArrayOf(1, 2, 3) }
        assertEquals("J06: equal bytes in another array are the same value", Confirmation.SAVED,
            PurgeSettlementEngine.confirm(plan, written(sameBytes)))

        for ((label, change) in listOf<Pair<String, (MutablePreferences) -> Unit>>(
            "one byte" to { it[BLOB] = byteArrayOf(1, 2, 4) },
            "owner" to { it[DataStoreAccessEpochStore.OWNER_UID] = "u-b" },
            "current epoch" to { it[DataStoreAccessEpochStore.USER_EPOCH] = "U2" },
            "control payload" to { it[ControlRecordKeys.payload(ControlRecordKeys.required(2).first())] = "[ ]" }
        )) {
            val latest = base.toMutablePreferences().apply(change)
            assertEquals("J06: $label is a premise", Apply.Stale, PurgeSettlementEngine.applyIfCurrent(plan, latest))
            val observed = latest.toMutablePreferences().apply { this[JOURNAL] = expected }
            assertEquals("J06: $label differing is not this plan's removal", Confirmation.UNCONFIRMED,
                PurgeSettlementEngine.confirm(plan, observed))
        }

        val single = record(owner = "u-a", user = "U1", capability = "C1", journal = "u-a|U0||USER|SIGN_OUT")
        val singleRead = PurgeControlSnapshotReader().read(single)
        val last = PurgeSettlementEngine.plan(singleRead,
            listOf(AxisResult(singleRead, 0, "u-a|U0||USER|SIGN_OUT", PurgeScope.USER, PurgeResult.Completed))) as Plan.Remove
        assertNull("J06: the last line removes the key", (PurgeSettlementEngine.applyIfCurrent(last, single) as Apply.Write).candidate[JOURNAL])
        assertEquals(Confirmation.SAVED, PurgeSettlementEngine.confirm(last, single.toMutablePreferences().apply { remove(JOURNAL) }))
        assertEquals("J06: an empty journal is not an absent one", Confirmation.UNCONFIRMED,
            PurgeSettlementEngine.confirm(last, single.toMutablePreferences().apply { this[JOURNAL] = "" }))
        val wrongType = single.toMutablePreferences().apply { remove(JOURNAL); this[longPreferencesKey(JOURNAL.name)] = 1L }
        assertEquals("J06: a journal of the wrong type is not an absent one", Confirmation.UNCONFIRMED,
            PurgeSettlementEngine.confirm(last, wrongType))
        assertEquals("J06: no read, nothing confirmed", Confirmation.UNCONFIRMED, PurgeSettlementEngine.confirm(last, null))
    }

    @Test fun J06_answersFromAnotherSnapshotAreNotThisSnapshots() {
        val text = "u-a|U0||USER|SIGN_OUT"
        val a = PurgeControlSnapshotReader().read(record(owner = "u-a", user = "U1", capability = "C1", journal = text))
        val b = PurgeControlSnapshotReader().read(record(owner = "u-a", user = "U1", capability = "C1", journal = text))
        fun answer(source: PurgeControlSnapshotRead, raw: String = text, axis: PurgeScope = PurgeScope.USER) =
            AxisResult(source, 0, raw, axis, PurgeResult.Completed)
        assertTrue("J06 control: its own answer settles it", PurgeSettlementEngine.plan(b, listOf(answer(b))) is Plan.Remove)
        assertEquals("J06: the same text and place answered from another read", Plan.NothingToSave,
            PurgeSettlementEngine.plan(b, listOf(answer(a))))
        assertEquals("J06: no answer", Plan.NothingToSave, PurgeSettlementEngine.plan(b, emptyList()))
        assertEquals("J06: the same axis twice", Plan.NothingToSave, PurgeSettlementEngine.plan(b, listOf(answer(b), answer(b))))
        assertEquals("J06: other text", Plan.NothingToSave, PurgeSettlementEngine.plan(b, listOf(answer(b, raw = "u-a|U0||USER"))))
        assertEquals("J06: another axis", Plan.NothingToSave, PurgeSettlementEngine.plan(b, listOf(answer(b, axis = PurgeScope.CAPABILITY))))
    }

    @Test fun J07_cancellationReachesTheCaller_andTheLineSurvives() = settle {
        val s = storage()
        val line = "u-a|U0||USER|SIGN_OUT"
        seed(s, owner = "u-a", user = "U1", capability = "C1", journal = line)
        val thrown = runCatching {
            P3i1Settle.once(s.owner, P3i1Settle.manifest(mapOf(derivedUser.id to Recording { throw CancellationException("caller left") }), listOf(derivedUser)))
        }.exceptionOrNull()
        assertTrue("J07: the cancellation propagates, got $thrown", thrown is CancellationException)
        assertEquals("J07: nothing removed", line, journal(s))
        val restarted = P3i1Settle.confirmedRead(reopen(s).owner)
        assertEquals("J07: a new owner reads the same line", line, (restarted.journal as PurgeControlSnapshotRead.Journal.Present).raw)

        val t = storage()
        seed(t, owner = "u-a", user = "U1", capability = "C1", journal = line)
        val failed = P3i1Settle.once(t.owner, P3i1Settle.manifest(mapOf(derivedUser.id to Recording { throw IllegalStateException("io") }), listOf(derivedUser)))
        assertTrue("J07 control: an ordinary exception is a failure", failed.results.single().result is PurgeResult.Failed)
        assertEquals("J07 control: nothing removed", line, journal(t))
    }

    @Test fun J08_keepAndKnownRetirementsRespectTheLiveNamespace() = settle {
        for (raw in listOf("|U0||USER|SIGN_OUT", "u-a|||USER|SIGN_OUT")) {
            val record = storage()
            seed(record, owner = "u-a", user = "U1", capability = "C1", journal = raw)
            val read = P3i1Settle.confirmedRead(record.owner)
            val line = PurgeSettlementEngine.work(read).single()
            assertNull("J08: $raw eligible", line.hold)
            assertNull("J08: $raw has no known retirement", line.namespace)
            val keep = line.keepByAxis.getValue(PurgeScope.USER)
            assertTrue("J08: $raw uses the same read", keep.source === read)
            assertEquals("J08: $raw keeps current namespace", "u-a" to "U1", keep.currentOwnerUid to keep.currentUserAccessEpoch)
            assertEquals("J08: $raw keeps original cause", PurgeCause.SIGN_OUT, keep.cause)
        }

        for ((label, line, hold) in listOf(
            Triple("the live capability epoch", "u-a||C1|CAPABILITY|CAPABILITY_REVOKE", Hold.LIVE_NAMESPACE),
            Triple("one of two axes live", "u-a|U0|C1|CAPABILITY,USER|SIGN_OUT", Hold.LIVE_NAMESPACE)
        )) {
            val t = storage()
            seed(t, owner = "u-a", user = "U1", capability = "C1", journal = line)
            val seen = Recording()
            val held = P3i1Settle.once(t.owner, P3i1Settle.manifest(mapOf(derivedUser.id to seen, derivedCapability.id to seen),
                listOf(derivedUser, derivedCapability)))
            assertEquals("J08: $label", hold, held.work.single().hold)
            assertEquals("J08: $label is not purged", 0, seen.seen.size)
            assertEquals("J08: $label is kept", line, journal(t))
        }

        val noLive = storage()
        seed(noLive, owner = "u-a", user = null, capability = "C1", journal = "u-a|U0||USER|SIGN_OUT")
        assertEquals("J08: no current epoch to keep", Hold.CURRENT_EPOCH_UNREADABLE,
            P3i1Settle.once(noLive.owner, P3i1Settle.manifest(mapOf(derivedUser.id to Recording()), listOf(derivedUser))).work.single().hold)

        val mistyped = storage()
        seed(mistyped, owner = "u-a", user = null, capability = "C1", journal = "u-a|U0||USER|SIGN_OUT") {
            it[intPreferencesKey(DataStoreAccessEpochStore.USER_EPOCH.name)] = 1
        }
        assertEquals("J08: a current epoch of the wrong type", Hold.CURRENT_EPOCH_UNREADABLE,
            P3i1Settle.once(mistyped.owner, P3i1Settle.manifest(mapOf(derivedUser.id to Recording()), listOf(derivedUser))).work.single().hold)

        val other = storage()
        seed(other, owner = "u-a", user = "U1", capability = "C1", journal = "u-b|U0||USER|SIGN_OUT")
        val worked = Recording()
        val positive = P3i1Settle.once(other.owner, P3i1Settle.manifest(mapOf(derivedUser.id to worked), listOf(derivedUser)))
        val namespace = checkNotNull(positive.work.single().namespace)
        assertEquals("J08 control: a past owner keeps their own name", listOf("u-b", "u-b"),
            listOf(namespace.ownerUid, namespace.pending.ownerUid))
        assertEquals("J08 control: and the live epoch to keep is this record's", "U1", namespace.currentUserAccessEpoch)
        assertEquals("J08 control: worked", 1, worked.seen.size)
        assertNull("J08 control: settled", journal(other))
    }

    @Test fun J09_aDeferralIsNotCompletion_evenWhenNothingFailed() = settle {
        val s = storage()
        val line = "u-a|U0|C0|CAPABILITY,USER|SIGN_OUT"
        seed(s, owner = "u-a", user = "U1", capability = "C1", journal = line)
        val placeholder = UnimplementedScopePurger()
        val run = P3i1Settle.once(s.owner, P3i1Settle.Purgers { placeholder to placeholder })
        assertEquals("J09 premise: both axes were asked", listOf(PurgeScope.CAPABILITY, PurgeScope.USER), run.results.map { it.axis })
        assertTrue("J09 premise: both axes deferred", run.results.all { it.result is PurgeResult.Deferred })
        assertTrue("J09 premise: the resume Boolean (!failed) would say true", run.results.none { it.result is PurgeResult.Failed })
        assertEquals("J09: no removal is planned", Plan.NothingToSave, run.plan)
        assertEquals("J09: nothing removed", line, journal(s))
    }

    private fun settle(block: suspend () -> Unit) = runBlocking { withTimeout(60_000) { block() } }

    private class Recording(private val answer: Recording.(PurgeRequest) -> TargetOutcome = { TargetOutcome.Removed }) : PurgeTargetAdapter {
        val seen = mutableListOf<PurgeRequest>()
        override suspend fun purge(request: PurgeRequest): TargetOutcome {
            seen += request
            return answer(request)
        }
    }

    companion object {
        internal val JOURNAL = stringPreferencesKey("pending_purge_journal")
        private val BARRIER = longPreferencesKey("read_barrier")
        private val BLOB = byteArrayPreferencesKey("p3i1_unrelated_bytes")

        /** Writes the readable schema-2 control state that settlement needs: the schema and six empty arrays. */
        internal fun MutablePreferences.readableControl() {
            this[intPreferencesKey(ControlRecordKeys.SCHEMA)] = 2
            for (key in ControlRecordKeys.required(2)) this[ControlRecordKeys.payload(key)] = "[]"
        }

        private fun MutablePreferences.namespace(owner: String?, user: String?, capability: String?, journal: String?) {
            if (owner != null) this[DataStoreAccessEpochStore.OWNER_UID] = owner
            if (user != null) this[DataStoreAccessEpochStore.USER_EPOCH] = user
            if (capability != null) this[DataStoreAccessEpochStore.KRX_EPOCH] = capability
            if (journal != null) this[JOURNAL] = journal
        }

        /** A settlement input: the namespace and journal over a readable schema-2 control state. */
        internal suspend fun seed(
            s: P3i1Record,
            owner: String?,
            user: String?,
            capability: String?,
            journal: String?,
            extra: (MutablePreferences) -> Unit = {}
        ) {
            s.store.data.edit {
                it.clear()
                it.readableControl()
                it.namespace(owner, user, capability, journal)
                extra(it)
            }
        }

        private fun record(owner: String?, user: String?, capability: String?, journal: String?, extra: (MutablePreferences) -> Unit = {}) =
            mutablePreferencesOf().apply { readableControl(); namespace(owner, user, capability, journal); extra(this) }.toPreferences()

        /** The journal as the file holds it, read without the store. */
        internal suspend fun journal(s: P3i1Record): String? = disk(s.file)[JOURNAL]

        internal suspend fun disk(file: File): Preferences =
            file.source().buffer().use { PreferencesSerializer.readFrom(it) }
    }
}

/** One record file and the test storage over it: the real owner, the control store and injectable faults. */
internal class P3i1Record(val file: File) {
    val store = ControlStoreTestStorage(file)
    val owner: DataStoreAccessEpochStore get() = store.owner
}

/**
 * Test driver for the settlement sequence used by [PurgeSettlementRunner] in P3-i step 6a.
 * It confirms a snapshot with the record's owner, runs eligible axes, and builds a plan. It applies
 * removal plans inside the owner's transaction and confirms non-stale removals from the transaction's
 * snapshot or, after a save [IOException], from a fresh owner-confirmed read. The driver requires a
 * confirmed initial read. The runner returns [PurgeSettlementRunner.Result.Unconfirmed] if that read is unconfirmed.
 */
internal object P3i1Settle {
    data class Run(
        val work: List<LineWork>,
        val results: List<AxisResult>,
        val plan: Plan,
        val applied: Apply?,
        val confirmation: Confirmation?
    )

    fun interface Purgers {
        fun forLine(line: LineWork): Pair<UserScopePurger, CapabilityScopePurger>
    }

    fun manifest(
        adapters: Map<String, PurgeTargetAdapter>,
        manifest: List<PurgeTarget> = PurgeManifest.TARGETS,
        authorizationFor: (PurgeNamespace) -> DeletionAuthorization? = { null }
    ) = Purgers { line ->
        ManifestScopePurger(adapters, manifest, causeOf = { checkNotNull(line.cause) }, authorizationFor = authorizationFor).let { it to it }
    }

    suspend fun confirmedRead(owner: DataStoreAccessEpochStore): PurgeControlSnapshotRead {
        val confirmed = PurgeControlConfirmedRead(owner).read()
        return (confirmed as? RestartRead.Confirmed ?: error("premise: the owner confirmed the snapshot, got $confirmed")).snapshot
    }

    suspend fun once(
        owner: DataStoreAccessEpochStore,
        purgers: Purgers,
        beforeApply: suspend () -> Unit = {},
        beforeReread: suspend () -> Unit = {}
    ): Run {
        val read = confirmedRead(owner)
        val work = PurgeSettlementEngine.work(read)
        val results = mutableListOf<AxisResult>()
        for (line in work) {
            if (line.hold != null) continue
            // This driver supplies only known-retirement purgers. Unanswered keep axes stay owed.
            val namespace = line.namespace
            if (namespace == null) {
                check(line.axes.isNotEmpty() && line.keepByAxis.keys == line.axes) { "Missing retirement or keep for ${line.raw}" }
                continue
            }
            val (user, capability) = purgers.forLine(line)
            for (axis in line.axes.sortedBy { it.name }) {
                val result = when (axis) {
                    PurgeScope.USER -> user.purgeUserScope(namespace)
                    PurgeScope.CAPABILITY -> capability.purgeCapabilityScope(namespace)
                }
                results += AxisResult(read, line.index, line.raw, axis, result)
            }
        }
        val plan = PurgeSettlementEngine.plan(read, results)
        if (plan !is Plan.Remove) return Run(work, results, plan, null, null)
        beforeApply()
        var applied: Apply? = null
        val observed: Preferences? = try {
            val transaction = owner.transactRecord { latest ->
                when (val decision = PurgeSettlementEngine.applyIfCurrent(plan, latest)) {
                    is Apply.Write -> RecordTransactionDecision.Confirm<Apply>(decision.candidate, decision)
                    Apply.Stale -> RecordTransactionDecision.Observe<Apply>(decision)
                }
            }
            applied = transaction.value
            transaction.snapshot
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: IOException) {
            beforeReread()
            reread(owner)
        }
        val confirmation = when (applied) {
            Apply.Stale -> Confirmation.UNCONFIRMED
            else -> PurgeSettlementEngine.confirm(plan, observed)
        }
        return Run(work, results, plan, applied, confirmation)
    }

    suspend fun reread(owner: DataStoreAccessEpochStore): Preferences? =
        (PurgeControlConfirmedRead(owner).read() as? RestartRead.Confirmed)?.snapshot?.control?.original
}
