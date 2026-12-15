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
import com.jay.fxi.data.remote.dto.SourceAlertSettingRequest
import com.jay.fxi.data.remote.dto.SourceAlertSettingUpdateRequest
import com.jay.fxi.data.repository.AuthBoundResult
import com.jay.fxi.data.repository.mapAlertHttpFailure
import com.jay.fxi.domain.model.AlertCondition
import com.jay.fxi.domain.model.SourceAlertSetting
import com.jay.fxi.ui.alert.SourceAlertSectionState
import com.jay.fxi.ui.alert.SourceAlertTabScope
import com.jay.fxi.ui.alert.sourceAlertSectionState
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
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
 * K3 (S10-37), the source owner's 달러선물 scope (`R4c/polish_r7/k3/design.astra.r1` Q3·Q6): with the shared switch OFF nothing
 * about KRX is read or sent and the exchange GET is unchanged; ON, one GET without an asset is sent only under a use carrying the
 * session's KRX use, and only then is the 달러선물 pair adopted; a withdrawal removes those rows and the scope, a grant asks again,
 * and a full answer whose KRX use was withdrawn in flight is dropped whole. Writes carry the pair's asset and its 0.1 price, and
 * the one family cap counts both tabs' rows. K3a r2 (`R4c/polish_r7/k3/impl.astra.r1`): the KRX use is compared by value, so a
 * regrant is another generation whose list must be read before any create or 달러선물 write; a full GET's terminal failure reaches
 * the dollar tab; and a request whose KRX use was withdrawn and granted again is not resent. K3a r3
 * (`R4c/polish_r7/k3/impl.astra.r2`): a grant while a GET without KRX runs is owed the full GET however that GET ends, and a
 * header refresh's failed full GET is the dollar tab's error.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SourceAlertKrxK3OwnerTest {
    private val alice = AuthIdentityFence("user-a", 1)
    private val grantA = TopicGrantToken(11)
    private val stamp = Instant.parse("2026-12-15T01:00:00Z")
    private val krxPair = SourceAlertKrxPolicy.SOURCE to SourceAlertKrxPolicy.ASSET

    private fun confirmed(id: AuthIdentityFence) = OwnedPremiumAccess(id.uid, id.authGeneration, PremiumAccessState.PremiumConfirmed)

    /** The general use standing; [krx] adds an effective capability under record epoch [epoch]. */
    private fun snapshotOf(krx: Boolean, epoch: String = "K1", invalidations: Long = 0L) = TopicAccessSnapshot.INITIAL.copy(
        revision = 1L,
        facts = TopicAccessFacts.NONE.copy(
            token = grantA, tokenStanding = true, userBlocks = emptySet(),
            capabilityBlocks = if (krx) emptySet() else setOf(TopicAccessBlock.NOT_GRANTED),
            recordFence = AccessFence(alice.uid, "U1", epoch)
        ),
        krxPermitSeq = if (krx) 1L else 0L,
        capabilityInvalidations = invalidations
    )

    private fun row(id: Int, source: String, asset: String = "usdt-krw", uid: String = "user-a", threshold: Double = 1400.0 + id) =
        SourceAlertSetting(id, uid, source, asset, AlertCondition.ABOVE, threshold, true, false, null, stamp, stamp, null)

    private fun krxRow(id: Int, threshold: Double = 1400.5) = row(id, krxPair.first, krxPair.second, threshold = threshold)

    /** The real snapshot authority, counting every KRX read so OFF can be shown to ask none. */
    private class CountingAuthority(private val base: SnapshotTopicUseAuthority) : KrxSendReadAuthority by base {
        var krxReads = 0
        override fun acquireKrx(fence: TopicSessionFence) = base.acquireKrx(fence).also { krxReads++ }
        override fun admitsKrx(use: KrxUseLifetime) = base.admitsKrx(use).also { krxReads++ }
        override fun admitsWithKrx(lifetime: TopicUseLifetime) = base.admitsWithKrx(lifetime).also { krxReads++ }
        override fun acquireWithKrx(fence: TopicSessionFence) = base.acquireWithKrx(fence).also { krxReads++ }
    }

    private class Get(val all: Boolean) {
        val answer = CompletableDeferred<AuthBoundResult<List<SourceAlertSetting>>>()
    }

    private class Create(val request: SourceAlertSettingRequest, val admitted: () -> Boolean) {
        val answer = CompletableDeferred<AuthBoundResult<SourceAlertSetting>>()
    }

    private class Edit(val id: Int, val request: SourceAlertSettingUpdateRequest) {
        val answer = CompletableDeferred<AuthBoundResult<SourceAlertSetting>>()
    }

    private fun ok(vararg rows: SourceAlertSetting) = AuthBoundResult({}, Result.success(rows.toList()), null)

    /** The server's definite rejection (HTTP 400): it changed nothing. */
    private fun rejected() = AuthBoundResult<Unit>({}, Result.failure(mapAlertHttpFailure(
        AuthenticatedHttpFailure(400, headersOf(), ByteArray(0), null, null, AuthenticatedFailureKind.OTHER_HTTP))), null)

    private inner class Rig(val test: TestScope, switchOn: Boolean, krx: Boolean) {
        var snapshot: TopicAccessSnapshot = snapshotOf(krx)
        val authority = CountingAuthority(SnapshotTopicUseAuthority { snapshot })
        val premium = MutableStateFlow(confirmed(alice))
        val accessRevisions = MutableStateFlow(0L)
        val access = AlertSettingsAccess(
            { alice }, { TopicSessionFence(alice, "epoch-1", grantA) }, authority, { premium.value }, { true },
            GraphProtectedAdmission({ alice }, DeletionAdmissionStore()), authority, KrxContestSwitch(switchOn)
        )
        val gets = mutableListOf<Get>()
        val creates = mutableListOf<Create>()
        val edits = mutableListOf<Edit>()
        val deletes = mutableListOf<CompletableDeferred<AuthBoundResult<Unit>>>()
        private val job = SupervisorJob()
        private fun get(all: Boolean): suspend (AuthIdentityFence, () -> Boolean) -> AuthBoundResult<List<SourceAlertSetting>> =
            { _, _ -> Get(all).also { gets += it }.let { withContext(NonCancellable) { it.answer.await() } } }
        val owner = SourceAlertSettingsOwner(
            get(all = false), access, AlertRateLimitFloor({ test.testScheduler.currentTime }), AlertRetryPolicy(),
            { test.testScheduler.currentTime }, { 0.0 }, CoroutineScope(job + StandardTestDispatcher(test.testScheduler)), { delay(it) },
            premium, accessRevisions,
            { _, request, admitted -> Create(request, admitted).also { creates += it }.let { withContext(NonCancellable) { it.answer.await() } } },
            { _, id, request, _ -> Edit(id, request).also { edits += it }.let { withContext(NonCancellable) { it.answer.await() } } }, { _, _, _ -> CompletableDeferred<AuthBoundResult<Unit>>().also { deletes += it }.let { withContext(NonCancellable) { it.await() } } }, 1_000L,
            getAllSettings = get(all = true)
        )

        val settings: List<SourceAlertSetting>? get() = owner.state.value.settings
        fun settle() = test.runCurrent()
        fun foreground() {
            owner.onForeground(false)
            settle()
        }
        fun answer(index: Int, vararg rows: SourceAlertSetting) {
            check(gets[index].answer.complete(ok(*rows))) { "GET $index was already answered" }
            settle()
        }
        fun fail(index: Int, status: Int) {
            val failure = mapAlertHttpFailure(AuthenticatedHttpFailure(status, headersOf(), ByteArray(0), null, null,
                AuthenticatedFailureKind.UNKNOWN_AUTHORIZATION))
            check(gets[index].answer.complete(AuthBoundResult({}, Result.failure(failure), null))) { "GET $index was already answered" }
            settle()
        }
        /** What [scope]'s section shows of the owner's state now. */
        fun shown(scope: SourceAlertTabScope) = sourceAlertSectionState(owner.state.value, ManualRefreshState(), alice, scope).content
        fun publish(next: TopicAccessSnapshot) {
            snapshot = next
            accessRevisions.value++
            settle()
        }
        fun add(source: String, asset: String, threshold: Double) =
            owner.addAlert(SourceAlertDraft(source, AlertCondition.ABOVE, threshold, true, null, asset)).also { settle() }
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

    @Test fun `K3_O01 OFF reads no KRX, sends the exchange GET only, adopts no 달러선물 row and refuses its write`() = runTest {
        rig(this, switchOn = false, krx = true) {
            foreground()
            assertEquals("one GET", 1, gets.size)
            assertEquals("the exchange GET, as before K3", false, gets[0].all)
            answer(0, row(1, "upbit"), krxRow(2))
            assertEquals("only the exchange row", listOf(row(1, "upbit")), settings)
            assertNull("no KRX scope", owner.state.value.krx)
            val request = add(krxPair.first, krxPair.second, 1400.1)
            assertEquals("a 달러선물 write is not a pair OFF allows", SourceAlertSaveOutcome.Unsupported, request.outcome.value)
            assertEquals("nothing sent", 0, creates.size)
            publish(snapshotOf(krx = true, epoch = "K2"))
            assertEquals("an access publication sends nothing more", 1, gets.size)
            assertEquals("and no KRX access was read at all", 0, authority.krxReads)
        }
    }

    @Test fun `K3_O02 ON sends one GET without an asset and adopts the 달러선물 pair only`() = runTest {
        rig(this) {
            foreground()
            assertEquals("one GET", 1, gets.size)
            assertEquals("the full GET", true, gets[0].all)
            val kept = listOf(row(1, "upbit"), krxRow(8))
            answer(0, kept[0], row(3, "upbit", SourceAlertKrxPolicy.ASSET), row(4, "krx"), krxRow(5).copy(userId = "user-b"),
                krxRow(2), kept[1], krxRow(2, threshold = 9.9), row(6, "kb", "usd-krw"))
            assertEquals("the exchange row and the 달러선물 row; swapped pairs, another UID and both rows of a repeated id adopted 0",
                kept, settings)
            assertNotNull("read under the KRX use", owner.state.value.krx)
            assertEquals("still one GET", 1, gets.size)
        }
    }

    @Test fun `K3_O03 ON without the capability sends the exchange GET and refuses a 달러선물 write`() = runTest {
        rig(this, krx = false) {
            foreground()
            assertEquals("the exchange GET", listOf(false), gets.map { it.all })
            answer(0, row(1, "upbit"), krxRow(2))
            assertEquals("no 달러선물 row", listOf(row(1, "upbit")), settings)
            assertNull(owner.state.value.krx)
            val request = add(krxPair.first, krxPair.second, 1400.1)
            assertEquals("no KRX use, no write", SourceAlertSaveOutcome.NotSent(NotSentReason.UNADMITTED), request.outcome.value)
            assertEquals(0, creates.size)
        }
    }

    @Test fun `K3_O04 a withdrawal removes the 달러선물 rows and the scope in one update, and a grant asks again`() = runTest {
        rig(this) {
            foreground()
            answer(0, row(1, "upbit"), krxRow(2))
            publish(snapshotOf(krx = false))
            assertEquals("the exchange row stays", listOf(row(1, "upbit")), settings)
            assertNull("the scope goes", owner.state.value.krx)
            assertEquals("the exchange list is current, no GET", 1, gets.size)
            publish(snapshotOf(krx = true, epoch = "K2"))
            assertEquals("a grant asks in the new scope", listOf(true, true), gets.map { it.all })
            answer(1, row(1, "upbit"), krxRow(2))
            assertEquals(listOf(row(1, "upbit"), krxRow(2)), settings)
        }
    }

    @Test fun `K3_O05 a full answer whose KRX use was withdrawn in flight is dropped whole and the list goes on without KRX`() = runTest {
        rig(this) {
            foreground()
            publish(snapshotOf(krx = true, epoch = "K2"))
            answer(0, row(1, "upbit"), krxRow(2))
            assertNull("the old KRX use's whole answer is dropped", settings)
            assertEquals("and a GET under the current access follows", 2, gets.size)
            assertEquals("again with KRX, under the new epoch's use", true, gets[1].all)
            publish(snapshotOf(krx = false))
            answer(1, row(1, "upbit"), krxRow(2))
            assertNull("dropped again", settings)
            assertEquals("now the exchange GET", false, gets.last().all)
            answer(gets.lastIndex, row(1, "upbit"), krxRow(2))
            assertEquals(listOf(row(1, "upbit")), settings)
            assertNull(owner.state.value.krx)
        }
    }

    @Test fun `K3_O06 a 달러선물 create sends its asset and the 0_1 price`() = runTest {
        rig(this) {
            foreground()
            answer(0, row(1, "upbit"))
            val request = add(krxPair.first, krxPair.second, 1400.1)
            assertEquals("one create", 1, creates.size)
            assertEquals("its asset", SourceAlertKrxPolicy.ASSET, creates[0].request.asset)
            assertEquals("its source", SourceAlertKrxPolicy.SOURCE, creates[0].request.source)
            assertEquals("its price, not rounded", 1400.1, creates[0].request.threshold, 0.0)
            assertTrue(creates[0].answer.complete(AuthBoundResult({}, Result.success(krxRow(7, 1400.1)), null)))
            settle()
            val saved = request.outcome.value
            assertTrue("saved: $saved", saved is SourceAlertSaveOutcome.Saved)
            assertEquals(1400.1, (saved as SourceAlertSaveOutcome.Saved).row.threshold, 0.0)
        }
    }

    @Test fun `K3_O07 the family cap counts both tabs' rows`() = runTest {
        rig(this) {
            foreground()
            val tether = (1..28).map { row(it, "upbit") }
            answer(0, *(tether + krxRow(29)).toTypedArray())
            assertEquals(29, settings?.size)
            val first = add("bithumb", SourceAlertRowPolicy.SETTINGS_ASSET, 1500.0)
            val second = add(krxPair.first, krxPair.second, 1400.1)
            assertEquals("one place, one reservation", 1, creates.size)
            assertEquals("the second is refused by the cap", SourceAlertSaveOutcome.NotSent(NotSentReason.CAP), second.outcome.value)
            assertEquals(SourceAlertSaveOutcome.Pending, first.outcome.value)
        }
    }

    @Test fun `K3_O08 after a grant no tab adds until the list is read with KRX, and then the 달러선물 row counts in the cap`() = runTest {
        rig(this, krx = false) {
            foreground()
            val listed = (1..29).map { row(it, "upbit") } + krxRow(30)
            answer(0, *listed.toTypedArray())
            assertEquals("the exchange list", 29, settings?.size)
            publish(snapshotOf(krx = true, epoch = "K2"))
            assertEquals("a grant asks in the new scope", listOf(false, true), gets.map { it.all })
            val tether = add("bithumb", SourceAlertRowPolicy.SETTINGS_ASSET, 1500.0)
            assertEquals("no tether add before that answer", SourceAlertSaveOutcome.NotSent(NotSentReason.NOT_READY), tether.outcome.value)
            val dollar = add(krxPair.first, krxPair.second, 1400.1)
            assertEquals("nor a 달러선물 add", SourceAlertSaveOutcome.NotSent(NotSentReason.NOT_READY), dollar.outcome.value)
            answer(1, *listed.toTypedArray())
            assertEquals("the full list", 30, settings?.size)
            val late = add("bithumb", SourceAlertRowPolicy.SETTINGS_ASSET, 1500.0)
            assertEquals("the 달러선물 row now fills the cap", SourceAlertSaveOutcome.NotSent(NotSentReason.CAP), late.outcome.value)
            assertEquals("nothing sent", 0, creates.size)
        }
    }

    @Test fun `K3_O09 the owner marks a 달러선물 delivery only under a use carrying KRX`() = runTest {
        rig(this) {
            foreground()
            answer(0, row(1, "upbit"), krxRow(2))
            val general = requireNotNull(access.acquire())
            val event = SourceAlertDelivery(krxPair.first, krxPair.second, 2, "false")
            owner.onSourceDelivery(event, general)
            settle()
            assertEquals("under the general use nothing is marked", krxRow(2), settings?.single { it.id == 2 })
            assertEquals("and nothing is read", 1, gets.size)
            owner.onSourceDelivery(event, access.withAvailableKrx(general))
            settle()
            assertEquals("under the KRX use the once row is marked",
                krxRow(2).copy(isEnabled = false, triggered = true), settings?.single { it.id == 2 })
            assertEquals("and the full list is read again", listOf(true, true), gets.map { it.all })
        }
    }

    @Test fun `K3_O10 a 달러선물 delete rejected after a withdrawal does not bring the row back`() = runTest {
        rig(this) {
            foreground()
            answer(0, row(1, "upbit"), krxRow(2))
            owner.delete(2)
            settle()
            assertEquals("hidden at once", listOf(row(1, "upbit")), settings)
            assertEquals("one DELETE sent", 1, deletes.size)
            publish(snapshotOf(krx = false))
            assertNull("the scope goes", owner.state.value.krx)
            assertTrue(deletes[0].complete(rejected()))
            settle()
            assertEquals("the rejected delete does not restore the 달러선물 row", listOf(row(1, "upbit")), settings)
        }
    }

    @Test fun `K3_O12 a regrant before the access collector runs leaves no tab a create and no old 달러선물 row a write`() = runTest {
        rig(this) {
            foreground()
            answer(0, row(1, "upbit"), krxRow(2))
            val generationA = owner.state.value.krx
            assertNotNull("premise: read under the KRX use", generationA)
            // The same UID's KRX use is withdrawn and granted again under another record epoch; the collector has not run yet.
            snapshot = snapshotOf(krx = true, epoch = "K2")
            val tether = add("bithumb", SourceAlertRowPolicy.SETTINGS_ASSET, 1500.0)
            val dollar = add(krxPair.first, krxPair.second, 1400.1)
            assertEquals("no tether create on the old generation's list", SourceAlertSaveOutcome.NotSent(NotSentReason.NOT_READY), tether.outcome.value)
            assertEquals("nor a 달러선물 create", SourceAlertSaveOutcome.NotSent(NotSentReason.NOT_READY), dollar.outcome.value)
            val edit = owner.editAlert(2, SourceAlertEdit(threshold = 1400.3))
            owner.setEnabled(2, false)
            owner.delete(2)
            settle()
            assertEquals("no edit of the old generation's 달러선물 row", SourceAlertSaveOutcome.NotSent(NotSentReason.UNADMITTED), edit.outcome.value)
            assertEquals("no write sent at all", listOf(0, 0, 0), listOf(creates.size, edits.size, deletes.size))
            assertEquals("the row is neither hidden nor changed", krxRow(2), settings?.single { it.id == 2 })
            assertEquals("and nothing read yet", 1, gets.size)

            publish(snapshotOf(krx = true, epoch = "K2"))
            assertNull("the old generation's scope goes", owner.state.value.krx)
            assertEquals("with its 달러선물 rows", listOf(row(1, "upbit")), settings)
            assertEquals("the new generation is read with a full GET", listOf(true, true), gets.map { it.all })
            val waiting = add("bithumb", SourceAlertRowPolicy.SETTINGS_ASSET, 1500.0)
            assertEquals("still no create before that answer", SourceAlertSaveOutcome.NotSent(NotSentReason.NOT_READY), waiting.outcome.value)
            answer(1, row(1, "upbit"), krxRow(2))
            assertNotNull(owner.state.value.krx)
            assertNotEquals("read under the new generation", generationA, owner.state.value.krx)
            owner.delete(2)
            settle()
            assertEquals("now the 달러선물 row is written, once", 1, deletes.size)
            assertEquals("and nothing else", listOf(0, 0), listOf(creates.size, edits.size))
        }
    }

    @Test fun `K3_O13 a full GET's terminal failure reaches the dollar tab while the tether keeps its rows, and a retry lists the 달러선물 row`() = runTest {
        rig(this, krx = false) {
            foreground()
            answer(0, row(1, "upbit"), krxRow(2))
            publish(snapshotOf(krx = true, epoch = "K2"))
            assertEquals("a grant asks in the full scope", listOf(false, true), gets.map { it.all })
            fail(1, 403)
            assertEquals("the exchange rows stay", listOf(row(1, "upbit")), settings)
            assertNull(owner.state.value.krx)
            assertEquals("the dollar tab shows the failure, not a load that never ends",
                SourceAlertSectionState.Content.Error("접근 권한이 없습니다."), shown(SourceAlertTabScope.USD_KRX))
            assertEquals("the tether tab keeps its rows", SourceAlertSectionState.Content.Rows(listOf(row(1, "upbit"))),
                shown(SourceAlertTabScope.TETHER))
            owner.authoritative() // the section's 다시 시도
            settle()
            assertEquals("the retry reads the full list", listOf(false, true, true), gets.map { it.all })
            assertEquals("loading again meanwhile", SourceAlertSectionState.Content.Loading, shown(SourceAlertTabScope.USD_KRX))
            answer(2, row(1, "upbit"), krxRow(2))
            assertEquals("the 달러선물 row", SourceAlertSectionState.Content.Rows(listOf(krxRow(2))), shown(SourceAlertTabScope.USD_KRX))
            assertEquals(SourceAlertSectionState.Content.Rows(listOf(row(1, "upbit"))), shown(SourceAlertTabScope.TETHER))
        }
    }

    @Test fun `K3_O14 a 달러선물 create whose KRX use is withdrawn and granted again before a 401 resend is not resent and changes no row`() = runTest {
        rig(this) {
            foreground()
            answer(0, row(1, "upbit"))
            val request = add(krxPair.first, krxPair.second, 1400.1)
            assertEquals("one POST", 1, creates.size)
            assertTrue("premise: while its use stands the request may be resent", creates[0].admitted())
            publish(snapshotOf(krx = true, epoch = "K2"))
            assertEquals("the old request is not resent under the new generation", false, creates[0].admitted())
            assertEquals("no GET while the write is open", 1, gets.size)
            assertTrue(creates[0].answer.complete(AuthBoundResult({}, Result.success(krxRow(7, 1400.1)), null)))
            settle()
            assertEquals("its answer changes no row", listOf(row(1, "upbit")), settings)
            assertTrue("nor is taken as saved: ${request.outcome.value}", request.outcome.value is SourceAlertSaveOutcome.Failed)
            assertEquals("one full GET for the new generation", listOf(true, true), gets.map { it.all })
            answer(1, row(1, "upbit"), krxRow(7, 1400.1))
            assertEquals("the server's rows, read under the new generation", listOf(row(1, "upbit"), krxRow(7, 1400.1)), settings)
            assertEquals("still one POST", 1, creates.size)
        }
    }

    @Test fun `K3_O15 a grant while an exchange GET runs is owed the full GET however that GET ends, and its end is what the dollar tab shows`() = runTest {
        for (lastFails in listOf(false, true)) rig(this, krx = false) {
            foreground()
            answer(0, row(1, "upbit"))
            owner.authoritative() // the section's refresh: a second exchange GET
            settle()
            assertEquals("premise: a second exchange GET is in flight", listOf(false, false), gets.map { it.all })
            publish(snapshotOf(krx = true, epoch = "K2"))
            assertEquals("the grant waits for the GET in flight", 2, gets.size)
            fail(1, 403)
            assertEquals("its end starts the full GET ($lastFails)", listOf(false, false, true), gets.map { it.all })
            assertEquals("the dollar tab waits for it", SourceAlertSectionState.Content.Loading, shown(SourceAlertTabScope.USD_KRX))
            if (lastFails) {
                fail(2, 403)
                assertNull(owner.state.value.krx)
                assertEquals("the full GET's failure reaches the dollar tab",
                    SourceAlertSectionState.Content.Error("접근 권한이 없습니다."), shown(SourceAlertTabScope.USD_KRX))
            } else {
                answer(2, row(1, "upbit"), krxRow(2))
                assertNotNull(owner.state.value.krx)
                assertEquals("the 달러선물 row", SourceAlertSectionState.Content.Rows(listOf(krxRow(2))), shown(SourceAlertTabScope.USD_KRX))
            }
            assertEquals("the tether tab keeps its rows ($lastFails)", SourceAlertSectionState.Content.Rows(listOf(row(1, "upbit"))),
                shown(SourceAlertTabScope.TETHER))
            assertEquals("and no GET follows ($lastFails)", 3, gets.size)
        }

        rig(this, krx = false) {
            foreground()
            answer(0, row(1, "upbit"))
            owner.authoritative()
            settle()
            assertEquals(listOf(false, false), gets.map { it.all })

            // The 403 handler sees K2 before the access collector receives its publication.
            snapshot = snapshotOf(krx = true, epoch = "K2")
            fail(1, 403)
            assertEquals("the 403 starts the full GET", listOf(false, false, true), gets.map { it.all })
            accessRevisions.value++
            settle()
            answer(2, row(1, "upbit"), krxRow(2))
            assertEquals("K2", owner.state.value.krx?.krxCapabilityEpoch)
            assertEquals(SourceAlertSectionState.Content.Rows(listOf(krxRow(2))), shown(SourceAlertTabScope.USD_KRX))
            assertEquals("one full GET serves the grant", listOf(false, false, true), gets.map { it.all })
        }
    }

    @Test fun `K3_O16 a header refresh whose full GET fails shows the dollar tab's error and reads nothing more`() = runTest {
        rig(this, krx = false) {
            foreground()
            answer(0, row(1, "upbit"))
            publish(snapshotOf(krx = true, epoch = "K2"))
            fail(1, 403)
            assertTrue("premise: the automatic chain ended on the dollar tab's error",
                shown(SourceAlertTabScope.USD_KRX) is SourceAlertSectionState.Content.Error)
            owner.manual() // the header's refresh
            settle()
            assertEquals("the refresh reads the full list", listOf(false, true, true), gets.map { it.all })
            fail(2, 503)
            assertEquals("its failure is the dollar tab's error, not a load", SourceAlertSectionState.Content.Error("알림 설정을 불러오지 못했습니다."),
                shown(SourceAlertTabScope.USD_KRX))
            assertEquals("the tether tab keeps its rows", SourceAlertSectionState.Content.Rows(listOf(row(1, "upbit"))),
                shown(SourceAlertTabScope.TETHER))
            advanceTimeBy(60_000)
            settle()
            assertEquals("a refresh is not retried on its own", 3, gets.size)
        }
    }

    @Test fun `K3_O11 the 달러선물 pair is exactly krx and usd-krw-futures`() {
        assertTrue(SourceAlertKrxPolicy.isKrx("krx", "usd-krw-futures"))
        assertEquals("krx on another asset", false, SourceAlertKrxPolicy.isKrx("krx", "usdt-krw"))
        assertEquals("another source on the asset", false, SourceAlertKrxPolicy.isKrx("upbit", "usd-krw-futures"))
    }
}
