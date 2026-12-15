package com.jay.fxi.ui.premium.graph

import com.jay.fxi.data.auth.AuthIdentityFence
import com.jay.fxi.data.entitlements.TopicAccessBlock
import com.jay.fxi.data.graph.GraphKey
import com.jay.fxi.data.graph.GraphSeriesSelectionSession
import com.jay.fxi.data.local.GraphSelectionAudience
import com.jay.fxi.data.local.GraphSelectionKey
import com.jay.fxi.data.local.GraphSelectionReadResult
import com.jay.fxi.data.local.GraphSelectionStore
import com.jay.fxi.data.local.GraphSelectionWriteResult
import com.jay.fxi.data.local.GraphSelectionWriteResult.Committed
import com.jay.fxi.data.local.GraphSelectionWriteResult.NotCommitted
import com.jay.fxi.data.local.GraphSelectionWriteResult.Uncertain
import com.jay.fxi.data.remote.OwnedTopicFocus
import com.jay.fxi.domain.model.FreeTab
import com.jay.fxi.domain.model.GraphPeriod
import com.jay.fxi.domain.model.GraphSeriesSelection
import com.jay.fxi.ui.premium.graph.GraphV2Notice.SAVE_NOT_COMMITTED
import com.jay.fxi.ui.premium.graph.GraphV2SelectionStatus.CONFIRMING
import com.jay.fxi.ui.premium.graph.GraphV2SelectionStatus.INITIALIZING
import com.jay.fxi.ui.premium.graph.GraphV2SelectionStatus.READY
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

@OptIn(ExperimentalCoroutinesApi::class)
class GraphV2ScreenStateHolderNoticeK2Test {
    @get:Rule val folder = TemporaryFolder()

    private class Store(private val memory: TetherFakeSelectionStore) : GraphSelectionStore {
        var admissions = 0
        var writes = 0
        var confirms = 0
        var nextAdmission: (() -> Boolean)? = null
        var confirmGate: CompletableDeferred<Unit>? = null
        private var nextWrite: CompletableDeferred<GraphSelectionWriteResult>? = null

        fun holdNextWrite(): CompletableDeferred<GraphSelectionWriteResult> {
            check(nextWrite == null)
            return CompletableDeferred<GraphSelectionWriteResult>().also { nextWrite = it }
        }

        override fun acceptsGraphSelection(owner: AuthIdentityFence): Boolean {
            admissions++
            val admission = nextAdmission
            nextAdmission = null
            return admission?.invoke() ?: true
        }

        override suspend fun readGraphSelection(key: GraphSelectionKey) =
            memory.readGraphSelection(key)

        override suspend fun confirmGraphSelection(key: GraphSelectionKey): GraphSelectionReadResult {
            confirms++
            confirmGate?.await()
            return memory.confirmGraphSelection(key)
        }

        override suspend fun writeGraphSelection(
            key: GraphSelectionKey,
            selection: GraphSeriesSelection
        ): GraphSelectionWriteResult {
            writes++
            val gate = nextWrite
            nextWrite = null
            val result = gate?.await() ?: Committed
            return if (result == Committed) memory.writeGraphSelection(key, selection) else result
        }
    }

    private class Rig(val f: TetherGraphFixture, enabled: Boolean) {
        val key = GraphSelectionKey("u1", GraphSelectionAudience.PREMIUM, "tether")
        val store = Store(f.selections)
        val holder = GraphV2ScreenStateHolder(
            tab = "tether",
            coordinator = f.coordinator,
            selectionSession = GraphSeriesSelectionSession(
                store, GraphSelectionAudience.PREMIUM, "tether", f.scope, f.dispatcher
            ),
            liveIdentity = { f.identity },
            display = f.display,
            focus = f.focus,
            currentAccessFence = { f.fence },
            uses = f.uses,
            gate = f.gate,
            accessRevisions = f.accessRevisions,
            scope = f.scope,
            dispatcher = f.dispatcher,
            clock = f.clock,
            d17Enabled = enabled
        )

        val state get() = holder.currentState()
        fun token() = checkNotNull(state.inlineToken)

        fun open() {
            f.selections.committed[key] = GraphSeriesSelection(
                setOf("hana.usd"), TetherGraphData.TETHER_1D.toSet()
            )
            f.focus.value = OwnedTopicFocus(TetherGraphData.A, FreeTab.TETHER)
            f.coordinator.start()
            holder.start()
            f.run()
            holder.onActivated(TetherGraphData.OWNER_A)
            f.run()
            f.answer(
                GraphKey("tether", GraphPeriod.ONE_DAY),
                TetherGraphData.day("tether", TetherGraphData.TETHER_1D)
            )
            assertEquals(READY, state.selectionStatus)
            assertTrue(state.toggles.any { it.seriesId == "dxy" && it.enabled })
            assertEquals(0, store.writes)
        }

        // 게이트가 동기적으로 읽는 값과 홀더가 변경 통지를 받는 시점을 따로 제어한다.
        fun setVisibility(visible: Boolean) {
            val previous = f.snapshot
            val blocks = if (visible) emptySet() else setOf(TopicAccessBlock.NOT_GRANTED)
            f.snapshot = previous.copy(
                revision = previous.revision + 1,
                facts = previous.facts.copy(capabilityBlocks = blocks)
            )
        }

        fun grant() {
            setVisibility(true)
            holder.onContextChanged()
            f.run()
        }

        fun refuseFlip() {
            store.nextAdmission = { false }
            grant()
            assertNull(store.nextAdmission)
            assertEquals(INITIALIZING, state.selectionStatus)
            assertEquals(SAVE_NOT_COMMITTED, state.notice)
        }

        fun toggle() {
            holder.toggleSeries(token(), "dxy")
            f.run()
        }

        fun failToggle() {
            store.holdNextWrite().complete(NotCommitted(IOException("toggle")))
            toggle()
            assertEquals(1, store.writes)
            assertEquals(SAVE_NOT_COMMITTED, state.notice)
        }

        fun changePeriod() {
            holder.selectPeriod(token(), GraphPeriod.THREE_MONTHS)
            assertEquals(GraphPeriod.THREE_MONTHS, holder.state.value.activePeriod)
        }
    }

    private fun scenario(enabled: Boolean = true, body: Rig.() -> Unit) = runTest {
        val f = TetherGraphFixture(this, folder, krxCapability = false)
        try {
            Rig(f, enabled).body()
        } finally {
            f.close()
        }
    }

    @Test fun initialInactiveHasNoNotice() = scenario {
        val first = holder.state.value
        assertEquals(GraphV2Content.INACTIVE, first.content)
        assertNull(first.notice)
    }

    @Test fun periodDropsWriteNotice() = scenario(enabled = false) {
        open()
        failToggle()
        changePeriod()
        assertNull(holder.state.value.notice)
    }

    @Test fun periodDropsFlipNotice() = scenario {
        open()
        refuseFlip()
        assertEquals(0, store.writes)
        changePeriod()
        assertNull(holder.state.value.notice)
    }

    @Test fun oldPeriodRefusalHasNoNotice() = scenario {
        open()
        val oldToken = token()
        var periodAtRefusal: GraphPeriod? = null
        store.nextAdmission = {
            periodAtRefusal = holder.state.value.activePeriod
            false
        }

        // 첫 재조정이 1일 전환을 예약한다. 그 전환 코루틴보다 기간 변경을 먼저 실행한다.
        setVisibility(true)
        holder.onContextChanged()
        f.scope.launch { holder.selectPeriod(oldToken, GraphPeriod.THREE_MONTHS) }
        f.run()

        assertEquals(GraphPeriod.THREE_MONTHS, periodAtRefusal)
        assertEquals(oldToken.binding, token().binding)
        assertEquals(GraphPeriod.THREE_MONTHS, state.activePeriod)
        assertEquals(0, store.writes)
        assertNull(state.notice)
    }

    @Test fun notReadyFlipHasNoSaveNotice() = scenario {
        open()
        val toggleResult = store.holdNextWrite()
        toggle()
        assertEquals(1, store.writes)

        val beforeGrant = store.admissions
        grant()
        assertEquals(beforeGrant + 1, store.admissions)
        assertEquals(1, store.writes)

        val beforeRead = store.confirms
        val read = CompletableDeferred<Unit>()
        store.confirmGate = read
        toggleResult.complete(Uncertain(IOException("toggle outcome unknown")))
        f.run()

        assertEquals(beforeRead + 1, store.confirms)
        assertEquals(1, store.writes)
        assertEquals(CONFIRMING, state.selectionStatus)
        assertNull(state.notice)
        read.complete(Unit)
        f.run()
    }

    @Test fun retiredFlipDoesNotNotifyNewOwner() = scenario {
        open()
        val old = token()
        val oldWrite = store.holdNextWrite()
        grant()
        assertEquals(1, store.writes)

        val replacement = old.owner.copy(grantEpoch = old.owner.grantEpoch + 1)
        f.display.value = f.display.value.copy(owner = replacement)
        holder.onActivated(replacement)
        changePeriod() // 새 기간의 요청은 답하지 않아 후속 전환 쓰기가 시작되지 않는다.
        f.run()
        assertEquals(replacement, token().owner)
        assertEquals(old.binding, token().binding)
        assertNull(state.notice)

        oldWrite.complete(NotCommitted(IOException("retired flip")))
        f.run()
        assertEquals(replacement, token().owner)
        assertEquals(GraphV2Content.LOADING, state.content)
        assertEquals(1, store.writes)
        assertNull(state.notice)
    }

    @Test fun ordinaryCommitClearsWriteNotice() = scenario(enabled = false) {
        open()
        failToggle()
        toggle()
        assertEquals(2, store.writes)
        assertTrue("dxy" in f.selections.committed.getValue(key).visibleSeriesIds)
        assertEquals(READY, state.selectionStatus)
        assertNull(state.notice)
    }

    @Test fun ordinaryFailurePreservesFlipRetry() = scenario {
        open()
        val firstWrite = store.holdNextWrite()
        toggle()
        assertEquals(1, store.writes)
        refuseFlip()
        firstWrite.complete(NotCommitted(IOException("first toggle")))
        f.run()
        assertEquals(SAVE_NOT_COMMITTED, state.notice)

        // 기준 가시성이 잠시 돌아왔다. 아직 재조정이 실행되지 않은 동안
        // 토글은 READY 검사와 세션 안의 pendingFlip 검사를 모두 통과한다.
        setVisibility(false)
        assertEquals(READY, state.selectionStatus)
        val secondWrite = store.holdNextWrite()
        toggle()
        assertEquals(2, store.writes)

        // 이미 시작한 일반 쓰기가 끝날 때는 거절된 전환이 다시 필요하다.
        setVisibility(true)
        holder.onContextChanged()
        secondWrite.complete(Committed)
        f.run()

        assertEquals(2, store.writes)
        assertTrue("dxy" in f.selections.committed.getValue(key).visibleSeriesIds)
        assertEquals(INITIALIZING, state.selectionStatus)
        assertEquals(SAVE_NOT_COMMITTED, state.notice)
        assertTrue(resolveGraphV2Status(state).center.showSelectionRetry)
    }
}
