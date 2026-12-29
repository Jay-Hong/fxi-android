package com.jay.fxi.data.alerts

import com.jay.fxi.data.auth.AuthIdentityFence
import com.jay.fxi.data.entitlements.AccessFence
import com.jay.fxi.data.entitlements.DeletionAdmissionStore
import com.jay.fxi.data.entitlements.KrxContestSwitch
import com.jay.fxi.data.entitlements.KrxSendReadAuthority
import com.jay.fxi.data.entitlements.KrxUseLifetime
import com.jay.fxi.data.entitlements.OwnedPremiumAccess
import com.jay.fxi.data.entitlements.PremiumAccessState
import com.jay.fxi.data.entitlements.SnapshotTopicUseAuthority
import com.jay.fxi.data.entitlements.TopicAccessBlock
import com.jay.fxi.data.entitlements.TopicAccessFacts
import com.jay.fxi.data.entitlements.TopicAccessSnapshot
import com.jay.fxi.data.graph.GraphProtectedAdmission
import com.jay.fxi.data.remote.AuthenticatedFailureKind
import com.jay.fxi.data.remote.AuthenticatedHttpFailure
import com.jay.fxi.data.remote.TopicGrantToken
import com.jay.fxi.data.remote.TopicSessionFence
import com.jay.fxi.data.remote.TopicUseLifetime
import com.jay.fxi.data.remote.dto.ComparisonAlertRequest
import com.jay.fxi.data.remote.dto.ComparisonAlertUpdateRequest
import com.jay.fxi.data.repository.AuthBoundResult
import com.jay.fxi.data.repository.mapAlertHttpFailure
import com.jay.fxi.domain.model.ComparisonAlertSetting
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.datetime.Instant
import okhttp3.Headers.Companion.headersOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * K4 (S10-39): the comparison owner with the 달러선물 leg. One full GET (`tab = null`) reads the list in the widest scope its
 * use has; only a list read under a KRX use holds a 달러선물 row, and that row is written only under that very use (by value,
 * so a regrant is another generation). A KRX withdrawal ends the 달러선물 rows and their writes and reads nothing; the general
 * rows and writes go on. OFF reads no KRX access at all. A grant while a GET without KRX runs is owed the full GET in the
 * new scope however that GET ends (r2).
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ComparisonAlertKrxK4OwnerTest {
    private val alice = AuthIdentityFence("user-a", 1)
    private val grantA = TopicGrantToken(11)
    private val krx = ComparisonAlertKrxPolicy.LEG

    private fun confirmed(id: AuthIdentityFence) = OwnedPremiumAccess(id.uid, id.authGeneration, PremiumAccessState.PremiumConfirmed)

    /** The general use standing; [krx] adds an effective capability under record epoch [epoch]. */
    private fun snapshotOf(krx: Boolean, epoch: String = "K1") = TopicAccessSnapshot.INITIAL.copy(
        revision = 1L,
        facts = TopicAccessFacts.NONE.copy(
            token = grantA, tokenStanding = true, userBlocks = emptySet(),
            capabilityBlocks = if (krx) emptySet() else setOf(TopicAccessBlock.NOT_GRANTED),
            recordFence = AccessFence(alice.uid, "U1", epoch)
        ),
        krxPermitSeq = if (krx) 1L else 0L
    )

    private fun row(id: Int, tab: String, kind: String, left: Pair<String, String>, right: Pair<String, String>,
        uid: String = alice.uid, threshold: Double = 2.0) = ComparisonAlertSetting(id, uid, tab, left.first, left.second,
        right.first, right.second, kind, "gte", threshold, true, false, null, null, Instant.fromEpochMilliseconds(0), null)

    private val kbUsd = "kb" to "usd-krw"
    private val hanaUsd = "hana" to "usd-krw"
    private val upbit = "upbit" to "usdt-krw"
    private val bithumb = "bithumb" to "usdt-krw"
    private fun usdGeneral(id: Int) = row(id, "usd", "absolute", kbUsd, hanaUsd)
    private fun usdKrx(id: Int) = row(id, "usd", "absolute", krx, kbUsd)
    private fun kimchiKrx(id: Int) = row(id, "tether", "signed", upbit, krx)
    private fun kimchiGeneral(id: Int) = row(id, "tether", "signed", upbit, "investing" to "usd-krw")

    private fun draft(tab: String, kind: String, left: Pair<String, String>, right: Pair<String, String>, threshold: Double = 3.0) =
        ComparisonAlertDraft(ComparisonAlertPair(tab, kind, left, right), "gte", threshold, null)

    /** The real snapshot authority, counting every KRX read so OFF can be shown to ask none. */
    private class CountingAuthority(private val base: SnapshotTopicUseAuthority) : KrxSendReadAuthority by base {
        var krxReads = 0
        override fun acquireKrx(fence: TopicSessionFence) = base.acquireKrx(fence).also { krxReads++ }
        override fun admitsKrx(use: KrxUseLifetime) = base.admitsKrx(use).also { krxReads++ }
        override fun admitsWithKrx(lifetime: TopicUseLifetime) = base.admitsWithKrx(lifetime).also { krxReads++ }
        override fun acquireWithKrx(fence: TopicSessionFence) = base.acquireWithKrx(fence).also { krxReads++ }
    }

    private class Get(val use: AlertSettingsUse) {
        val answer = CompletableDeferred<AuthBoundResult<List<ComparisonAlertSetting>>>()
    }

    private class Post(val use: AlertSettingsUse, val request: ComparisonAlertRequest) {
        val answer = CompletableDeferred<AuthBoundResult<ComparisonAlertSetting>>()
    }

    private class Put(val use: AlertSettingsUse, val id: Int, val request: ComparisonAlertUpdateRequest) {
        val answer = CompletableDeferred<AuthBoundResult<ComparisonAlertSetting>>()
    }

    private class Remove(val use: AlertSettingsUse, val id: Int) {
        val answer = CompletableDeferred<AuthBoundResult<Unit>>()
    }

    private fun <T> ok(value: T) = AuthBoundResult({}, Result.success(value), null)

    private inner class Rig(val test: TestScope, switchOn: Boolean, krxOn: Boolean) {
        var snapshot: TopicAccessSnapshot = snapshotOf(krxOn)
        val authority = CountingAuthority(SnapshotTopicUseAuthority { snapshot })
        val premium = MutableStateFlow(confirmed(alice))
        val revisions = MutableStateFlow(0L)
        val access = AlertSettingsAccess(
            { alice }, { TopicSessionFence(alice, "epoch-1", grantA) }, authority, { premium.value }, { true },
            GraphProtectedAdmission({ alice }, DeletionAdmissionStore()), authority, KrxContestSwitch(switchOn)
        )
        val gets = mutableListOf<Get>()
        val posts = mutableListOf<Post>()
        val puts = mutableListOf<Put>()
        val removes = mutableListOf<Remove>()
        private val job = SupervisorJob()
        val owner = ComparisonAlertSettingsOwner(
            { use, _ -> Get(use).also { gets += it }.let { withContext(NonCancellable) { it.answer.await() } } },
            access, { alice }, premium, revisions, CoroutineScope(job + StandardTestDispatcher(test.testScheduler)),
            { delay(it) }, { 0.0 },
            post = { use, request, _ -> Post(use, request).also { posts += it }.let { withContext(NonCancellable) { it.answer.await() } } },
            put = { use, id, request, _ -> Put(use, id, request).also { puts += it }.let { withContext(NonCancellable) { it.answer.await() } } },
            remove = { use, id, _ -> Remove(use, id).also { removes += it }.let { withContext(NonCancellable) { it.answer.await() } } }
        )

        val rows: List<ComparisonAlertSetting>? get() = owner.state.value.adopted?.rows
        fun settle() = test.runCurrent()
        fun foreground() {
            owner.onForeground(false)
            settle()
        }
        fun answer(index: Int, vararg list: ComparisonAlertSetting) {
            check(gets[index].answer.complete(ok(list.toList()))) { "GET $index was already answered" }
            settle()
        }
        fun fail(index: Int, status: Int) {
            val failure = mapAlertHttpFailure(AuthenticatedHttpFailure(status, headersOf(), ByteArray(0), null, null,
                AuthenticatedFailureKind.UNKNOWN_AUTHORIZATION))
            check(gets[index].answer.complete(AuthBoundResult({}, Result.failure(failure), null))) { "GET $index was already answered" }
            settle()
        }
        fun publish(next: TopicAccessSnapshot) {
            snapshot = next
            revisions.value++
            settle()
        }
        fun outcome(handle: ComparisonAlertHandle) = handle.outcome.value
        fun close() = job.cancel()
    }

    private fun rig(test: TestScope, switchOn: Boolean = true, krx: Boolean = true, body: Rig.() -> Unit) {
        val r = Rig(test, switchOn, krx)
        try {
            r.body()
        } finally {
            r.close()
        }
    }

    private fun notSent(reason: ComparisonAlertNotSentReason) = ComparisonAlertOutcome.NotSent(reason)

    @Test fun `K4_O01 OFF reads no KRX, adopts no 달러선물 row and refuses its write`() = runTest {
        rig(this, switchOn = false) {
            foreground()
            assertEquals("one GET", 1, gets.size)
            assertNull("under the general use", gets[0].use.krx)
            answer(0, usdGeneral(1), usdKrx(2), kimchiKrx(3), kimchiGeneral(4))
            assertEquals("the general rows only", listOf(usdGeneral(1), kimchiGeneral(4)), rows)
            assertNull(owner.state.value.krx)
            assertEquals(notSent(ComparisonAlertNotSentReason.UNSUPPORTED),
                outcome(owner.add(alice, draft("usd", "absolute", krx, kbUsd))))
            publish(snapshotOf(krx = true, epoch = "K2"))
            assertEquals("an access publication reads nothing more", 1, gets.size)
            assertEquals("nothing sent", 0, posts.size)
            owner.onBackground()
            publish(snapshotOf(krx = true, epoch = "K3"))
            foreground()
            assertEquals("OFF resumes with its general list", 1, gets.size)
            assertEquals("and no KRX access was read at all", 0, authority.krxReads)
        }
    }

    @Test fun `K4_O02 ON reads once under the KRX use and adopts the two 달러선물 slots only`() = runTest {
        rig(this) {
            foreground()
            assertEquals("one GET", 1, gets.size)
            assertNotNull("under the KRX use", gets[0].use.krx)
            val use = gets[0].use
            answer(0, usdGeneral(1), usdKrx(2), kimchiKrx(3),
                row(4, "tether", "signed", krx, upbit), row(5, "tether", "absolute", upbit, krx),
                row(6, "jpy", "absolute", krx, "kb" to "jpy-krw"), usdKrx(7).copy(userId = "user-b"),
                row(8, "usd", "absolute", kbUsd, krx), usdKrx(9), usdKrx(9).copy(threshold = 9.9))
            assertEquals("both orders of the dollar difference and the kimchi counter; reversed kimchi, tether absolute, jpy, " +
                "another UID and both rows of a repeated id adopted 0",
                listOf(usdGeneral(1), usdKrx(2), kimchiKrx(3), row(8, "usd", "absolute", kbUsd, krx)), rows)
            assertEquals(use.krx, owner.state.value.krx)
        }
    }

    @Test fun `K4_O03 a withdrawal ends the 달러선물 rows and their writes, and the general rows and writes go on`() = runTest {
        rig(this) {
            foreground()
            answer(0, usdGeneral(1), usdKrx(2), kimchiKrx(3))
            val krxPut = owner.setEnabled(alice, 2, false)
            settle()
            assertEquals("the KRX toggle under the KRX use", 1, puts.size)
            assertNotNull(puts[0].use.krx)
            publish(snapshotOf(krx = false, epoch = "K1"))
            assertEquals("the general row stays, in one publication", listOf(usdGeneral(1)), rows)
            assertNull(owner.state.value.krx)
            assertEquals("its running write ends", ComparisonAlertOutcome.Withdrawn, outcome(krxPut))
            assertEquals("the cancelled write may have reached the server: one GET, in the general scope", 2, gets.size)
            assertNull(gets[1].use.krx)
            answer(1, usdGeneral(1), usdKrx(2), kimchiKrx(3))
            assertEquals("a general answer adopts the general rows only", listOf(usdGeneral(1)), rows)
            assertEquals(notSent(ComparisonAlertNotSentReason.NOT_READY), outcome(owner.delete(alice, 3)))
            assertEquals(notSent(ComparisonAlertNotSentReason.UNADMITTED),
                outcome(owner.add(alice, draft("usd", "absolute", krx, kbUsd))))
            val general = owner.setEnabled(alice, 1, false)
            settle()
            assertEquals("the general write goes on under the general use", 2, puts.size)
            assertNull(puts[1].use.krx)
            assertEquals(1, puts[1].id)
            check(puts[1].answer.complete(ok(usdGeneral(1).copy(isEnabled = false))))
            settle()
            assertEquals(ComparisonAlertOutcome.Saved(usdGeneral(1).copy(isEnabled = false)), outcome(general))
            assertEquals("no DELETE and no POST", 0, removes.size + posts.size)
        }
    }

    @Test fun `K4_O04 after a regrant no 달러선물 write and no add runs until the new generation's list is read`() = runTest {
        rig(this) {
            foreground()
            answer(0, usdGeneral(1), usdKrx(2))
            val first = owner.state.value.krx
            snapshot = snapshotOf(krx = true, epoch = "K2")
            assertEquals("before the collector the submit itself ends the old generation: no add in either scope",
                notSent(ComparisonAlertNotSentReason.NOT_READY),
                outcome(owner.add(alice, draft("usd", "absolute", kbUsd, "shinhan" to "usd-krw"))))
            assertEquals("the old 달러선물 row is gone", listOf(usdGeneral(1)), rows)
            assertNull(owner.state.value.krx)
            assertEquals(notSent(ComparisonAlertNotSentReason.NOT_READY), outcome(owner.add(alice, draft("usd", "absolute", krx, hanaUsd))))
            assertEquals("the old generation's row is not written", notSent(ComparisonAlertNotSentReason.NOT_READY),
                outcome(owner.setEnabled(alice, 2, false)))
            settle()
            assertEquals(0, puts.size + posts.size)
            assertEquals("no GET before the publication", 1, gets.size)
            revisions.value++
            settle()
            assertEquals("one GET in the new scope", 2, gets.size)
            assertNotNull(gets[1].use.krx)
            assertNotEquals(first, gets[1].use.krx)
            answer(1, usdGeneral(1), usdKrx(2))
            assertEquals(gets[1].use.krx, owner.state.value.krx)
            owner.delete(alice, 2)
            settle()
            assertEquals("the new generation's row is written under it", 1, removes.size)
            assertEquals(gets[1].use.krx, removes[0].use.krx)
        }
    }

    @Test fun `K4_O05 a replacing edit that posted does not delete the old row once KRX is withdrawn`() = runTest {
        rig(this) {
            foreground()
            answer(0, usdGeneral(1), usdKrx(2))
            val handle = owner.edit(alice, 2, ComparisonAlertPair("usd", "absolute", krx, kbUsd),
                draft("usd", "absolute", krx, hanaUsd))
            settle()
            assertEquals("POST first, under the KRX use", 1, posts.size)
            assertNotNull(posts[0].use.krx)
            check(posts[0].answer.complete(ok(usdKrx(5).copy(rightSource = "hana", threshold = 3.0))))
            publish(snapshotOf(krx = false))
            assertEquals("the old row is not deleted under the ended use", 0, removes.size)
            assertEquals(ComparisonAlertOutcome.Withdrawn, outcome(handle))
            assertEquals("only the general row stays", listOf(usdGeneral(1)), rows)
            assertEquals("the POST reached the server: the list is read again, in the general scope", 2, gets.size)
            assertNull(gets[1].use.krx)
        }
    }

    @Test fun `K4_O06 the cap counts the 달러선물 rows across tabs and leaves the existing rows editable`() = runTest {
        rig(this) {
            foreground()
            val list = (1..27).map(::usdGeneral) + usdKrx(28) + kimchiKrx(29)
            answer(0, *list.toTypedArray())
            val first = owner.add(alice, draft("tether", "signed", bithumb, krx))
            val second = owner.add(alice, draft("usd", "absolute", kbUsd, "shinhan" to "usd-krw"))
            settle()
            assertEquals("one of two adds at 29 is reserved", 1, posts.size)
            assertEquals(notSent(ComparisonAlertNotSentReason.CAP), outcome(second))
            assertEquals(ComparisonAlertOutcome.Pending, outcome(first))
            check(posts[0].answer.complete(ok(row(30, "tether", "signed", bithumb, krx, threshold = 3.0))))
            settle()
            assertEquals(30, rows?.size)
            owner.setEnabled(alice, 28, false)
            settle()
            assertEquals("an existing 달러선물 row is still written at 30", 1, puts.size)
            assertNotNull(puts[0].use.krx)
        }
    }

    @Test fun `K4_O07 an edit between a 달러선물 pair and a general one runs under the KRX use, either way`() = runTest {
        rig(this) {
            foreground()
            answer(0, usdGeneral(1), usdKrx(2))
            val away = owner.edit(alice, 2, ComparisonAlertPair("usd", "absolute", krx, kbUsd),
                draft("usd", "absolute", kbUsd, "shinhan" to "usd-krw"))
            settle()
            assertEquals("the replacing POST", 1, posts.size)
            assertNotNull("leaving the 달러선물 pair: the original pair puts the edit under the KRX use", posts[0].use.krx)
            publish(snapshotOf(krx = false))
            assertEquals(ComparisonAlertOutcome.Withdrawn, outcome(away))
            assertEquals("no DELETE of the old row", 0, removes.size)
        }
        rig(this) {
            foreground()
            answer(0, usdGeneral(1), usdKrx(2))
            owner.edit(alice, 1, ComparisonAlertPair("usd", "absolute", kbUsd, hanaUsd), draft("usd", "absolute", kbUsd, krx))
            settle()
            assertEquals("the replacing POST", 1, posts.size)
            assertNotNull("taking the 달러선물 pair", posts[0].use.krx)
        }
    }

    @Test fun `K4_O08 a replacing edit on a 달러선물 row deletes the old row under the very KRX use it posted with`() = runTest {
        rig(this) {
            foreground()
            answer(0, usdGeneral(1), usdKrx(2))
            val handle = owner.edit(alice, 2, ComparisonAlertPair("usd", "absolute", krx, kbUsd),
                draft("usd", "absolute", krx, hanaUsd))
            settle()
            assertEquals(1, posts.size)
            val saved = usdKrx(5).copy(rightSource = "hana", threshold = 3.0)
            check(posts[0].answer.complete(ok(saved)))
            settle()
            assertEquals("then the DELETE of the old row", listOf(2), removes.map { it.id })
            assertNotNull(removes[0].use.krx)
            assertEquals("under the use the POST ran with", posts[0].use.krx, removes[0].use.krx)
            check(removes[0].answer.complete(ok(Unit)))
            settle()
            assertEquals(ComparisonAlertOutcome.Saved(saved), outcome(handle))
            assertEquals(listOf(5, 1), rows?.map { it.id })
        }
    }

    @Test fun `K4_O09 a grant while a GET without KRX runs is owed the full GET however that GET ends, and its end is what the list shows`() = runTest {
        for (prior in listOf(true, false)) for (lastFails in listOf(false, true)) rig(this, krx = false) {
            val case = "prior=$prior lastFails=$lastFails"
            foreground()
            if (prior) {
                answer(0, usdGeneral(1))
                owner.authoritative() // the section's refresh: a second GET without KRX
                settle()
            }
            val first = gets.size - 1
            assertEquals("premise: only GETs without KRX, the last in flight ($case)", List(first + 1) { null }, gets.map { it.use.krx })
            publish(snapshotOf(krx = true, epoch = "K2"))
            assertEquals("the grant waits for the GET in flight ($case)", first + 1, gets.size)
            fail(first, 403)
            assertEquals("its end starts the full GET ($case)", first + 2, gets.size)
            assertNotNull("in the KRX scope ($case)", gets[first + 1].use.krx)
            if (lastFails) {
                fail(first + 1, 403)
                assertNull(owner.state.value.krx)
                if (prior) assertEquals("the list read before stays, with no 달러선물 row ($case)", listOf(usdGeneral(1)), rows)
                else assertTrue("the full GET's failure is what the list shows ($case)",
                    owner.state.value.phase is AlertLoadPhase.TerminalError)
            } else {
                answer(first + 1, usdGeneral(1), usdKrx(2))
                assertEquals(gets[first + 1].use.krx, owner.state.value.krx)
                assertEquals("the 달러선물 row ($case)", listOf(usdGeneral(1), usdKrx(2)), rows)
            }
            assertEquals("and no GET follows ($case)", first + 2, gets.size)
        }

        rig(this, krx = false) {
            foreground()
            assertEquals("premise: one GET without KRX in flight", listOf(null), gets.map { it.use.krx })
            // The 403 is handled before the access collector receives the grant's publication.
            snapshot = snapshotOf(krx = true, epoch = "K2")
            fail(0, 403)
            assertEquals("the 403 starts the full GET", 2, gets.size)
            assertEquals("K2", gets[1].use.krx?.krxCapabilityEpoch)
            revisions.value++
            settle()
            answer(1, usdGeneral(1), usdKrx(2))
            assertEquals("K2", owner.state.value.krx?.krxCapabilityEpoch)
            assertEquals("the 달러선물 row", listOf(usdGeneral(1), usdKrx(2)), rows)
            assertEquals("one full GET serves the grant", 2, gets.size)
        }
    }

    // K4 재기반 r3 (resolve.astra.r2.log): krxGrantDuringTapBackoffGetsOneFullReadAfterRetryPermitExpires.
    // A KRX grant arriving while a tap's GET waits out a 503 backoff only records an ordinary demand; the retry keeps the
    // tap's first use. When that retry's answer is dropped because the tap's permit ended, the chain still owes the grant
    // one full GET in the KRX scope, with no further event.
    @Test fun `K4_O10 a KRX grant during a tap's retry backoff gets one full GET once the tap's permit has ended`() = runTest {
        rig(this, krx = false) {
            foreground()
            answer(0, usdGeneral(1))
            val original = usdGeneral(1)
            val pair = ComparisonAlertPair(original.tab, original.diffType, original.rightSource to original.rightAsset,
                original.leftSource to original.leftAsset)
            val use = checkNotNull(access.acquire())
            val gate = com.jay.fxi.admission.DeletionGate(); gate.restored(com.jay.fxi.data.entitlements.DeletionSnapshot.Empty)
            val permit = checkNotNull(gate.capture())
            assertTrue(owner.onComparisonTap(pair, null, null, use, permit)); settle()
            assertEquals("premise: the tap's GET, without KRX", 2, gets.size)
            assertNull(gets[1].use.krx)
            fail(1, 503)
            assertEquals("premise: the 503 waits out its backoff", 2, gets.size)
            publish(snapshotOf(krx = true, epoch = "K2"))
            assertEquals("the grant starts no GET during the backoff", 2, gets.size)
            test.testScheduler.advanceUntilIdle()
            assertEquals("the retry runs", 3, gets.size)
            assertNull("and keeps the tap's first use", gets[2].use.krx)
            gate.restored(com.jay.fxi.data.entitlements.DeletionSnapshot.Closed)
            answer(2, usdGeneral(9))
            assertEquals("the expired tap's answer is not adopted", listOf(usdGeneral(1)), rows)
            assertEquals("one full GET follows with no further event", 4, gets.size)
            assertEquals("K2", gets[3].use.krx?.krxCapabilityEpoch)
            answer(3, usdGeneral(1), usdKrx(2))
            assertEquals(listOf(usdGeneral(1), usdKrx(2)), rows)
            test.testScheduler.advanceUntilIdle()
            assertEquals("and no GET follows", 4, gets.size)
        }
    }

    @Test fun `K4_O11 resume reads a grant interrupted in flight or published in background`() = runTest {
        for (grantInBackground in listOf(false, true)) rig(this, krx = false) {
            foreground()
            answer(0, usdGeneral(1))
            if (grantInBackground) owner.onBackground()
            publish(snapshotOf(krx = true, epoch = "K2"))
            if (!grantInBackground) {
                assertEquals(2, gets.size)
                assertEquals("K2", gets[1].use.krx?.krxCapabilityEpoch)
                owner.onBackground()
            }
            val next = if (grantInBackground) 1 else 2
            assertEquals(next, gets.size)
            foreground()
            assertEquals(next + 1, gets.size)
            assertEquals("K2", gets[next].use.krx?.krxCapabilityEpoch)
            assertEquals(listOf(usdGeneral(1)), rows)
            answer(next, usdGeneral(1), usdKrx(2))
            if (!grantInBackground) answer(1, usdGeneral(9))
            assertEquals(gets[next].use.krx, owner.state.value.krx)
            assertEquals(listOf(usdGeneral(1), usdKrx(2)), rows)
            owner.onBackground()
            foreground()
            assertEquals("the confirmed grant stays fresh across resume", next + 1, gets.size)
        }
    }

    @Test fun `K4_O12 a terminal full read retries once on the next foreground`() = runTest {
        rig(this, krx = false) {
            foreground()
            answer(0, usdGeneral(1))
            publish(snapshotOf(krx = true, epoch = "K2"))
            assertEquals("K2", gets[1].use.krx?.krxCapabilityEpoch)
            fail(1, 403)
            owner.ensure()
            revisions.value++
            settle()
            assertEquals("the same foreground does not retry the grant", 2, gets.size)
            assertNull(owner.state.value.krx)
            assertEquals(listOf(usdGeneral(1)), rows)
            owner.onBackground()
            foreground()
            assertEquals(3, gets.size)
            assertEquals("K2", gets[2].use.krx?.krxCapabilityEpoch)
            answer(2, usdGeneral(1), usdKrx(2))
            assertEquals(gets[2].use.krx, owner.state.value.krx)
            assertEquals(listOf(usdGeneral(1), usdKrx(2)), rows)
            assertEquals(3, gets.size)
        }
    }

    private fun Rig.pushFutures(): AlertSettingsUse {
        val use = access.withAvailableKrx(checkNotNull(access.acquire()))
        checkNotNull(use.krx)
        val pair = ComparisonAlertPair("usd", "absolute", krx, kbUsd)
        assertTrue(owner.onComparisonDelivery(pair, null, null, use))
        settle()
        return use
    }

    @Test fun `K4_O13 KRX delivery preserves sync cold demand and a rotated grant`() = runTest {
        for (entry in listOf("sync", "await-use", "rotation", "push-only")) {
            for (collectorFirst in listOf(true, false)) rig(this) {
                if (entry == "await-use") {
                    snapshot = snapshot.copy(facts = snapshot.facts.copy(tokenStanding = false))
                    foreground()
                    assertTrue(gets.isEmpty())
                    // The delivery supplies the waiting chain before its timer or a publication.
                    snapshot = snapshotOf(krx = true)
                } else {
                    foreground()
                    answer(0, usdGeneral(1), usdKrx(2))
                }

                val i = gets.size
                val ticket = pushFutures()
                assertEquals(i + 1, gets.size)
                assertTrue(gets[i].use === ticket)
                if (entry == "sync") owner.onSync()

                val rotated = entry == "rotation"
                val next = snapshotOf(krx = rotated, epoch = "K2")
                if (collectorFirst) publish(next) else snapshot = next
                answer(i, usdGeneral(90), usdKrx(91))
                if (!collectorFirst) {
                    revisions.value++
                    settle()
                }

                if (entry == "push-only") {
                    assertEquals("withdrawal alone owes no GET", i + 1, gets.size)
                    assertEquals(listOf(usdGeneral(1)), rows)
                } else {
                    assertEquals("one replacement GET: $entry/$collectorFirst", i + 2, gets.size)
                    if (entry == "await-use") assertNull(rows)
                    else assertEquals(listOf(usdGeneral(1)), rows)
                    assertEquals(if (rotated) "K2" else null, gets[i + 1].use.krx?.krxCapabilityEpoch)
                    answer(i + 1, usdGeneral(3), usdKrx(4))
                    val expected = if (rotated) listOf(usdGeneral(3), usdKrx(4)) else listOf(usdGeneral(3))
                    assertEquals(expected, rows)
                    assertEquals(i + 2, gets.size)
                }
            }
        }
    }

    @Test fun `K4_O14 a general toggle saves and its deferred sync survives KRX withdrawal`() = runTest {
        for ((sync, withdrawDuringPut) in listOf(false to true, true to true, true to false)) rig(this) {
            foreground()
            answer(0, usdGeneral(1), usdKrx(2))
            val ticket = pushFutures()
            assertTrue(gets[1].use === ticket)
            if (sync) owner.onSync()

            val handle = owner.setEnabled(alice, 1, false)
            settle()
            assertEquals(1, puts.single().id)
            assertNull(puts.single().use.krx)
            answer(1, usdGeneral(90)) // late answer from the chain retired by submit
            if (withdrawDuringPut) publish(snapshotOf(krx = false))
            assertEquals(ComparisonAlertOutcome.Pending, outcome(handle))

            val saved = usdGeneral(1).copy(isEnabled = false)
            check(puts.single().answer.complete(ok(saved)))
            settle()
            assertEquals(ComparisonAlertOutcome.Saved(saved), outcome(handle))
            assertEquals(1, handle.completions)

            if (!sync) {
                assertEquals(2, gets.size)
                assertEquals(listOf(saved), rows)
            } else {
                assertEquals(3, gets.size)
                if (!withdrawDuringPut) {
                    // drainWrites -> authoritative -> demand starts with the still-live K1 ticket.
                    assertTrue(gets[2].use === ticket)
                    publish(snapshotOf(krx = false))
                    answer(2, usdGeneral(91), usdKrx(92))
                }
                val i = if (withdrawDuringPut) 2 else 3
                assertEquals(i + 1, gets.size)
                assertNull(gets[i].use.krx)
                assertEquals(listOf(saved), rows)
                answer(i, usdGeneral(3), usdKrx(4))
                assertEquals(listOf(usdGeneral(3)), rows)
                assertEquals(i + 1, gets.size)
            }
        }
    }

    @Test fun `K4_O15 superseding KRX pushes retain only a still admitted general delivery`() = runTest {
        for (mode in listOf("push", "tap", "expired-before", "expired-during")) rig(this) {
            foreground()
            answer(0, usdGeneral(1), usdKrx(2))
            val original = checkNotNull(access.acquire())
            val pair = ComparisonAlertPair("usd", "absolute", kbUsd, hanaUsd)
            val gate = com.jay.fxi.admission.DeletionGate()
            gate.restored(com.jay.fxi.data.entitlements.DeletionSnapshot.Empty)
            if (mode == "push") {
                assertTrue(owner.onComparisonDelivery(pair, null, null, original))
            } else {
                assertTrue(owner.onComparisonTap(pair, null, null, original, checkNotNull(gate.capture())))
            }
            settle()
            assertEquals(2, gets.size)
            if (mode == "push") assertNotNull(gets[1].use.krx)
            else assertTrue(gets[1].use === original)

            pushFutures()
            val latest = pushFutures()
            assertEquals(2, gets.size)
            answer(1, usdGeneral(90))
            assertEquals(listOf(usdGeneral(1), usdKrx(2)), rows)
            assertEquals(3, gets.size)
            assertTrue(gets[2].use === latest)
            publish(snapshotOf(krx = false))
            if (mode == "expired-before") gate.restored(com.jay.fxi.data.entitlements.DeletionSnapshot.Closed)
            answer(2, usdGeneral(91), usdKrx(92))
            assertEquals(listOf(usdGeneral(1)), rows)

            if (mode == "expired-before") {
                assertEquals("expired permit starts no replacement", 3, gets.size)
            } else {
                assertEquals(4, gets.size)
                assertTrue("exact original use", gets[3].use === original)
                if (mode == "expired-during") gate.restored(com.jay.fxi.data.entitlements.DeletionSnapshot.Closed)
                answer(3, usdGeneral(3), usdKrx(4))
                val expected = if (mode == "expired-during") usdGeneral(1) else usdGeneral(3)
                assertEquals(listOf(expected), rows)
                assertEquals(4, gets.size)
            }
        }
    }

    @Test fun `K4_O16 withdrawal restarts the queued general PUT before the owed GET`() = runTest {
        rig(this) {
            foreground()
            answer(0, usdGeneral(1), usdKrx(2))
            val futures = owner.setEnabled(alice, 2, false)
            settle()
            val general = owner.setEnabled(alice, 1, false)
            settle()
            assertEquals(listOf(2), puts.map { it.id })
            assertNotNull(puts[0].use.krx)

            publish(snapshotOf(krx = false))
            assertEquals(ComparisonAlertOutcome.Withdrawn, outcome(futures))
            assertEquals(ComparisonAlertOutcome.Pending, outcome(general))
            assertEquals(listOf(2, 1), puts.map { it.id })
            assertNull(puts[1].use.krx)
            check(puts[0].answer.complete(ok(usdKrx(2).copy(isEnabled = false))))
            settle()
            assertEquals(1, gets.size)

            val saved = usdGeneral(1).copy(isEnabled = false)
            check(puts[1].answer.complete(ok(saved)))
            settle()
            assertEquals(ComparisonAlertOutcome.Saved(saved), outcome(general))
            assertEquals(1, futures.completions)
            assertEquals(1, general.completions)
            assertEquals(2, gets.size)
            assertNull(gets[1].use.krx)
            answer(1, saved, usdKrx(2))
            assertEquals(listOf(saved), rows)
            assertEquals(2, gets.size)
        }
    }

    @Test fun `K4_O17 an edit into the futures pair waits for the list read under the current KRX use`() = runTest {
        rig(this, krx = false) {
            foreground()
            answer(0, usdGeneral(1))
            assertNull(owner.state.value.krx)

            val origin = ComparisonAlertPair("usd", "absolute", kbUsd, hanaUsd)
            val target = draft("usd", "absolute", kbUsd, krx)
            snapshot = snapshotOf(krx = true, epoch = "K2")
            val k2 = checkNotNull(access.withAvailableKrx(checkNotNull(access.acquire())).krx)
            assertEquals("K2", k2.krxCapabilityEpoch)

            val refused = owner.edit(alice, 1, origin, target)
            val immediate = outcome(refused)
            settle()
            assertEquals(0, posts.size + puts.size + removes.size)
            assertEquals(notSent(ComparisonAlertNotSentReason.UNADMITTED), immediate)
            assertEquals(1, gets.size)

            publish(snapshot)
            assertEquals(2, gets.size)
            assertEquals(k2, gets[1].use.krx)
            assertEquals(
                notSent(ComparisonAlertNotSentReason.UNADMITTED),
                outcome(owner.edit(alice, 1, origin, target))
            )

            answer(1, usdGeneral(1))
            val accepted = owner.edit(alice, 1, origin, target)
            settle()
            val post = posts.single()
            assertEquals(k2, post.use.krx)

            val saved = usdKrx(2).copy(threshold = target.threshold)
            check(post.answer.complete(ok(saved)))
            settle()
            val remove = removes.single()
            assertEquals(1, remove.id)
            check(remove.answer.complete(ok(Unit)))
            settle()
            assertEquals(ComparisonAlertOutcome.Saved(saved), outcome(accepted))
        }
    }

    @Test fun `K4_O18 krxStands reads the current grant before the owner collects its publication`() = runTest {
        rig(this) {
            foreground()
            answer(0, usdGeneral(1), usdKrx(2))
            val read = checkNotNull(owner.state.value.krx)
            assertTrue(owner.krxStands(read))

            snapshot = snapshotOf(krx = false)
            assertEquals(read, owner.state.value.krx)
            assertEquals(listOf(usdGeneral(1), usdKrx(2)), rows)
            assertEquals(false, owner.krxStands(read))

            snapshot = snapshotOf(krx = true, epoch = "K2")
            val current = checkNotNull(access.withAvailableKrx(checkNotNull(access.acquire())).krx)
            assertNotEquals(read, current)
            assertTrue(owner.krxStands(current))
            assertEquals(false, owner.krxStands(read))
        }
    }

    @Test fun `K4_O19 a withdrawal forgets the last GET so the same KRX use is read once on return`() = runTest {
        rig(this) {
            foreground()
            val first = checkNotNull(gets.single().use.krx)
            answer(0, usdGeneral(1), usdKrx(2))

            publish(snapshotOf(krx = false))
            assertNull(owner.state.value.krx)
            assertEquals(listOf(usdGeneral(1)), rows)
            assertEquals(1, gets.size)

            publish(snapshotOf(krx = true))
            assertEquals(first, access.withAvailableKrx(checkNotNull(access.acquire())).krx)
            assertEquals(2, gets.size)
            assertEquals(first, gets[1].use.krx)

            publish(snapshot)
            assertEquals(2, gets.size)
            answer(1, usdGeneral(1), usdKrx(2))
            assertEquals(first, owner.state.value.krx)
            assertEquals(listOf(usdGeneral(1), usdKrx(2)), rows)
            assertEquals(2, gets.size)
        }
    }

    /** S10-47: a 달러선물 tap on the dollar tab, under the KRX use a tap would capture now. */
    private fun Rig.tapFutures(permit: com.jay.fxi.admission.DeletionGate.Permit? = null): AlertSettingsUse {
        val use = checkNotNull(access.acquire()?.let(access::withAvailableKrx))
        checkNotNull(use.krx)
        assertTrue(owner.onComparisonTap(ComparisonAlertPair("usd", "absolute", krx, kbUsd), null, null, use, permit))
        settle()
        return use
    }

    /** The repository's answer: it checks the use it was sent under again as it is applied, after [first]. */
    private fun Rig.answerApplying(index: Int, vararg list: ComparisonAlertSetting, first: () -> Unit) {
        val use = gets[index].use
        check(gets[index].answer.complete(AuthBoundResult({
            first()
            if (!access.admits(use)) throw com.jay.fxi.data.remote.TopicUseWithheldException(emptyList())
        }, Result.success(list.toList()), null))) { "GET $index was already answered" }
        settle()
    }

    @Test fun `K4_O20 a 달러선물 read that began with no list still ends with one after its KRX use ends`() = runTest {
        for (entry in listOf("tap", "push")) for (step in listOf("response", "retry", "applying"))
            for (granted in listOf(false, true)) for (collectorFirst in listOf(true, false)) rig(this) {
                val label = "$entry/$step granted=$granted collectorFirst=$collectorFirst"
                foreground()
                fail(0, 403)
                assertEquals("premise: no list", AlertLoadPhase.TerminalError(AlertLoadFailure.Forbidden), owner.state.value.phase)
                assertNull(rows)
                val use = if (entry == "tap") tapFutures() else pushFutures()
                assertEquals(2, gets.size)
                assertTrue("under the delivery's use", gets[1].use === use)
                if (step == "retry") fail(1, 503)
                val next = snapshotOf(krx = granted, epoch = "K2")
                fun end() = if (collectorFirst) publish(next) else snapshot = next
                when (step) {
                    "response" -> { end(); answer(1, usdGeneral(90), usdKrx(91)) }
                    "retry" -> { end(); test.testScheduler.advanceUntilIdle() }
                    else -> answerApplying(1, usdGeneral(90), usdKrx(91)) { snapshot = next }
                }
                if (step == "applying" || !collectorFirst) {
                    revisions.value++
                    settle()
                }
                assertEquals("one GET for the list still missing: $label", 3, gets.size)
                assertEquals(label, if (granted) "K2" else null, gets[2].use.krx?.krxCapabilityEpoch)
                assertNull("nothing of the ended use: $label", rows)
                answer(2, usdGeneral(3), usdKrx(4))
                assertEquals(label, if (granted) listOf(usdGeneral(3), usdKrx(4)) else listOf(usdGeneral(3)), rows)
                test.testScheduler.advanceUntilIdle()
                assertEquals("and no GET follows: $label", 3, gets.size)
            }
    }

    @Test fun `K4_O21 a KRX use ending as its answer is applied keeps what was asked meanwhile, and only that`() = runTest {
        for (entry in listOf("tap", "push")) for (asked in listOf("nothing", "sync", "general-tap")) rig(this) {
            val label = "$entry/$asked"
            foreground()
            answer(0, usdGeneral(1), usdKrx(2))
            val gate = com.jay.fxi.admission.DeletionGate()
            gate.restored(com.jay.fxi.data.entitlements.DeletionSnapshot.Empty)
            val general = checkNotNull(access.acquire())
            if (asked == "general-tap") {
                assertTrue(owner.onComparisonTap(ComparisonAlertPair("usd", "absolute", kbUsd, hanaUsd), null, null, general,
                    checkNotNull(gate.capture())))
                settle()
            }
            val use = if (entry == "tap") tapFutures() else pushFutures()
            if (asked == "general-tap") answer(1, usdGeneral(80))   // superseded: the 달러선물 GET follows
            val i = gets.lastIndex
            assertTrue("premise: $label", gets[i].use === use)
            if (asked == "sync") owner.onSync()
            answerApplying(i, usdGeneral(90), usdKrx(91)) { snapshot = snapshotOf(krx = false) }
            revisions.value++
            settle()
            assertEquals("nothing of the ended use: $label", listOf(usdGeneral(1)), rows)
            if (asked == "nothing") {
                assertEquals("a withdrawal alone owes no GET: $label", i + 1, gets.size)
            } else {
                assertEquals("one GET for what was asked: $label", i + 2, gets.size)
                assertNull(gets[i + 1].use.krx)
                if (asked == "general-tap") assertTrue("the general tap's own use", gets[i + 1].use === general)
                answer(i + 1, usdGeneral(3), usdKrx(4))
                assertEquals(label, listOf(usdGeneral(3)), rows)
            }
            test.testScheduler.advanceUntilIdle()
            assertEquals("and no GET follows: $label", if (asked == "nothing") i + 1 else i + 2, gets.size)
        }
    }

    @Test fun `K4_O22 a general use ending as the answer is applied ends the read as before`() = runTest {
        for (entry in listOf("tap", "push")) rig(this) {
            foreground()
            fail(0, 403)
            if (entry == "tap") tapFutures() else pushFutures()
            answerApplying(1, usdGeneral(90), usdKrx(91)) {
                snapshot = snapshot.copy(facts = snapshot.facts.copy(tokenStanding = false), krxPermitSeq = 0L)
            }
            assertNull(rows)
            assertEquals("no GET without a general use: $entry", 2, gets.size)
            assertEquals(AlertLoadPhase.Idle, owner.state.value.phase)
        }
    }

    @Test fun `K4_O23 a 달러선물 tap whose own GET fails for good asks no second one under the same use`() = runTest {
        for (listed in listOf(false, true)) for (ending in listOf("forbidden", "exhausted", "forbidden-sync")) rig(this, krx = !listed) {
            val label = "listed=$listed $ending"
            foreground()
            if (listed) {
                answer(0, usdGeneral(1))
                // Granted, and the tap comes before the owner collects the publication: the list was read without KRX.
                snapshot = snapshotOf(krx = true)
            } else fail(0, 403)
            val use = tapFutures()
            assertEquals(2, gets.size)
            assertTrue("premise: $label", gets[1].use === use)
            if (ending == "exhausted") {
                while (gets.last().answer.isActive) {
                    check(gets.size < 10) { "the tap's retries never end: $label" }
                    fail(gets.lastIndex, 503)
                    test.testScheduler.advanceUntilIdle()
                }
                assertTrue("premise: retried under the tap's use", gets.size > 2 && gets.drop(1).all { it.use === use })
                assertEquals("the same failure under one use: $label", 1 + 1 + AlertRetryPolicy().maxRetries, gets.size)
            } else {
                if (ending == "forbidden-sync") owner.onSync()
                fail(1, 403)
                test.testScheduler.advanceUntilIdle()
                assertEquals("a GET only for what was asked meanwhile: $label", if (ending == "forbidden") 2 else 3, gets.size)
            }
            val asked = gets.size   // before the sync's answer, so a GET started by that answer counts too
            if (ending == "forbidden-sync") {
                assertEquals("in the scope that stands: $label", use.krx, gets[2].use.krx)
                answer(2, usdGeneral(5), usdKrx(6))
                assertEquals(label, listOf(usdGeneral(5), usdKrx(6)), rows)
                assertEquals(label, AlertLoadPhase.Ready, owner.state.value.phase)
            } else {
                assertEquals(label, if (listed) listOf(usdGeneral(1)) else null, rows)
                if (!listed) assertTrue("the failure is shown: $label", owner.state.value.phase is AlertLoadPhase.TerminalError)
            }
            publish(snapshot)   // the grant's own publication, collected late
            test.testScheduler.advanceUntilIdle()
            assertEquals("no other GET under the same use: $label", asked, gets.size)
        }
    }
}
