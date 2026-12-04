package com.jay.fxi.data.entitlements.purge

import com.jay.fxi.data.entitlements.PurgeResult
import com.jay.fxi.data.entitlements.PurgeScope
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * P3i-6b unit 7: what a journal row with a known retired namespace asks of the derived data and the runtime.
 *
 * Every case reads the record's real owner over a real file. The destinations and tuples expected are
 * written out here, not derived from the manifest, so a destination dropped there is also missing here.
 */
internal class KnownRowKeepSettlementContractTest {

    @get:Rule val folder = TemporaryFolder()
    private val opened = mutableListOf<P3i1Record>()

    @After fun close() = runBlocking { opened.forEach { it.store.close() } }

    private fun storage() = P3i1Record(File(folder.root, "record-${opened.size}.preferences_pb")).also { opened += it }

    private class Recording(val answer: (KeepDestination) -> PurgeResult = { PurgeResult.Completed }) : SettlementKeepPort {
        val calls = mutableListOf<Pair<KeepDestination, SettlementKeep>>()
        override suspend fun retire(destination: KeepDestination, keep: SettlementKeep): PurgeResult {
            calls += destination to keep
            return answer(destination)
        }
        val destinations: List<KeepDestination> get() = calls.map { it.first }
        val tuples: Set<List<Any?>> get() = calls.map { (_, keep) ->
            tuple(keep.index, keep.raw, keep.cause, keep.axis, keep.currentOwnerUid, keep.currentUserAccessEpoch,
                keep.currentCapabilityEpoch)
        }.toSet()
    }

    private companion object {
        /** Typed by hand: the common supertype of these values is not something to leave to inference. */
        fun tuple(index: Int, raw: String, cause: PurgeCause, axis: PurgeScope, owner: String?, user: String,
            capability: String?): List<Any?> = listOf<Any?>(index, raw, cause, axis, owner, user, capability)
    }

    private suspend fun line(record: P3i1Record, index: Int = 0) =
        PurgeSettlementEngine.work(P3i1Settle.confirmedRead(record.owner))[index].also {
            assertTrue("premise: line $index is a known row the engine does not hold, got $it", it.namespace != null && it.hold == null)
        }

    private fun settlement(record: P3i1Record, port: SettlementKeepPort) =
        KnownRowKeepSettlement(port) { P3i1Settle.confirmedRead(record.owner) }

    private val userDestinations = listOf(
        KeepDestination.GRAPH_RECORDER, KeepDestination.GRAPH_V2_GENERAL, KeepDestination.GRAPH_V2_KRX,
        KeepDestination.TOPIC_LAST_KNOWN, KeepDestination.RUNTIME
    )

    @Test fun B6_KNOWN_userRowKeepsTheCurrentTupleAtEveryUserDestinationRuntimeLast() = runBlocking {
        val row = "u-a|U0||USER|SIGN_OUT"
        val s = storage()
        PurgeSettlementContractTest.seed(s, owner = "u-a", user = "U1", capability = "C1", journal = row)
        val port = Recording()
        val answer = settlement(s, port).settle(line(s), PurgeScope.USER)
        assertEquals("B6_KNOWN user row: every derived destination of the axis, the runtime last", userDestinations, port.destinations)
        assertEquals("B6_KNOWN user row keeps the current tuple and no capability epoch",
            setOf(tuple(0, row, PurgeCause.SIGN_OUT, PurgeScope.USER, "u-a", "U1", null)), port.tuples)
        assertEquals("B6_KNOWN user row answer", PurgeResult.Completed, answer)
    }

    @Test fun B6_KNOWN_capabilityRowKeepsTheCurrentTupleAtEveryCapabilityDestinationRuntimeLast() = runBlocking {
        val row = "u-a||C0|CAPABILITY|CAPABILITY_REVOKE"
        val s = storage()
        PurgeSettlementContractTest.seed(s, owner = "u-a", user = "U1", capability = "C1", journal = row)
        val port = Recording()
        val answer = settlement(s, port).settle(line(s), PurgeScope.CAPABILITY)
        assertEquals("B6_KNOWN capability row: every derived destination of the axis, the runtime last",
            listOf(KeepDestination.GRAPH_RECORDER, KeepDestination.GRAPH_V2_KRX, KeepDestination.RUNTIME), port.destinations)
        assertEquals("B6_KNOWN capability row keeps the current tuple with its capability epoch",
            setOf(tuple(0, row, PurgeCause.CAPABILITY_REVOKE, PurgeScope.CAPABILITY, "u-a", "U1", "C1")), port.tuples)
        assertEquals("B6_KNOWN capability row answer", PurgeResult.Completed, answer)
    }

    @Test fun B6_KNOWN_rowOfAPastOwnerKeepsTheCurrentOwner() = runBlocking {
        val row = "u-a|U0||USER|IDENTITY_SWITCH"
        val s = storage()
        PurgeSettlementContractTest.seed(s, owner = "u-b", user = "U7", capability = "C7", journal = row)
        val port = Recording()
        val answer = settlement(s, port).settle(line(s), PurgeScope.USER)
        assertEquals("premise: the same destinations", userDestinations, port.destinations)
        assertEquals("B6_KNOWN known A row settled at current B keeps B",
            setOf(tuple(0, row, PurgeCause.IDENTITY_SWITCH, PurgeScope.USER, "u-b", "U7", null)), port.tuples)
        assertEquals(PurgeResult.Completed, answer)
    }

    /** An epoch of an axis the row does not cover, and a neighbour the build cannot read, hold nothing back. */
    @Test fun B6_KNOWN_anotherAxisOrANeighbourIsNoReasonToDefer() = runBlocking {
        val row = "u-a|U0||USER|SIGN_OUT"
        val s = storage()
        PurgeSettlementContractTest.seed(s, owner = "u-a", user = "U1", capability = null, journal = "$row\nu-a|U9||USER|NOPE")
        val read = PurgeSettlementEngine.work(P3i1Settle.confirmedRead(s.owner))
        assertTrue("premise: the neighbour is uninterpretable and the record has no capability epoch, got $read",
            read.size == 2 && read[1].hold == PurgeSettlementEngine.Hold.UNINTERPRETABLE)
        val port = Recording()
        val answer = settlement(s, port).settle(line(s), PurgeScope.USER)
        assertTrue("B6_KNOWN another axis or a neighbour is no reason to defer, answer=$answer asked=${port.destinations}",
            answer == PurgeResult.Completed && port.destinations == userDestinations &&
                port.tuples == setOf(tuple(0, row, PurgeCause.SIGN_OUT, PurgeScope.USER, "u-a", "U1", null)))
    }

    @Test fun B6_KNOWN_theWorstAnswerIsTheAnswerAndEveryDestinationIsStillAsked() = runBlocking {
        val s = storage()
        PurgeSettlementContractTest.seed(s, owner = "u-a", user = "U1", capability = "C1", journal = "u-a|U0||USER|SIGN_OUT")
        val unhandled = PurgeResult.Deferred("The runtime handoff is not handled")
        val runtime = Recording { if (it == KeepDestination.RUNTIME) unhandled else PurgeResult.Completed }
        assertEquals("B6_KNOWN an unhandled runtime is not completion", unhandled,
            settlement(s, runtime).settle(line(s), PurgeScope.USER))
        assertEquals("premise: the disk destinations were asked first", userDestinations, runtime.destinations)

        val failed = PurgeResult.Failed(IllegalStateException("disk"))
        val disk = Recording {
            when (it) {
                KeepDestination.GRAPH_V2_GENERAL -> failed
                KeepDestination.RUNTIME -> unhandled
                else -> PurgeResult.Completed
            }
        }
        assertEquals("B6_KNOWN a failure outranks a deferral", failed, settlement(s, disk).settle(line(s), PurgeScope.USER))
        assertEquals("B6_KNOWN a failure stops nothing: the rest is still asked", userDestinations, disk.destinations)
    }

    /** The keep is built from the record as it is now. A line worked from another record is not settled. */
    @Test fun B6_KNOWN_aLineThatIsNoLongerTheRecordsIsNotSettled() = runBlocking {
        val row = "u-a|U0||USER|SIGN_OUT"
        val s = storage()
        PurgeSettlementContractTest.seed(s, owner = "u-a", user = "U1", capability = "C1", journal = row)
        val before = line(s)
        val port = Recording()

        val otherAxis = settlement(s, port).settle(before, PurgeScope.CAPABILITY)
        assertTrue("B6_KNOWN an axis the row does not cover, got $otherAxis", otherAxis is PurgeResult.Deferred)

        val unconfirmed = KnownRowKeepSettlement(port) { null }.settle(before, PurgeScope.USER)
        assertTrue("B6_KNOWN no confirmed read, got $unconfirmed", unconfirmed is PurgeResult.Deferred)

        PurgeSettlementContractTest.seed(s, owner = "u-a", user = "U2", capability = "C1", journal = row)
        val moved = settlement(s, port).settle(before, PurgeScope.USER)
        assertTrue("B6_KNOWN the current epoch moved under the line, got $moved", moved is PurgeResult.Deferred)

        PurgeSettlementContractTest.seed(s, owner = "u-a", user = "U1", capability = "C1", journal = null)
        val gone = settlement(s, port).settle(before, PurgeScope.USER)
        assertTrue("B6_KNOWN the row left the journal, got $gone", gone is PurgeResult.Deferred)

        assertEquals("B6_KNOWN nothing is asked of any destination", emptyList<KeepDestination>(), port.destinations)

        PurgeSettlementContractTest.seed(s, owner = "u-a", user = "U1", capability = "C1", journal = row)
        assertEquals("control: the same line over the same record is settled", PurgeResult.Completed,
            settlement(s, port).settle(before, PurgeScope.USER))
    }
}
