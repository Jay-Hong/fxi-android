package com.jay.fxi.ui.alert

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.jay.fxi.data.alerts.ComparisonAlertHandle
import com.jay.fxi.data.alerts.ComparisonAlertKrxPolicy
import com.jay.fxi.data.alerts.ComparisonAlertNotSentReason
import com.jay.fxi.data.alerts.ComparisonAlertOutcome
import com.jay.fxi.data.auth.AuthIdentityFence
import com.jay.fxi.data.entitlements.KrxUseLifetime
import com.jay.fxi.domain.model.ComparisonAlertSetting
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

internal const val comparisonCap = "최대 30개까지 설정할 수 있습니다"
internal const val comparisonDuplicate = "이미 등록된 알림이에요. 목록에서 켜서 사용하세요."

/** [krx] (K4): the KRX use the opening offers 달러선물 under; cleared once that use ended for an opening without the leg. */
internal class ComparisonOpening(val original: ComparisonAlertSetting?, initial: ComparisonFields, var krx: KrxUseLifetime? = null) {
    var fields by mutableStateOf(initial)
    var pending by mutableStateOf(false)
    var latched by mutableStateOf(false)
    var error by mutableStateOf<String?>(null)
    var unsupported: ComparisonFields? by mutableStateOf(null)
    var handle: ComparisonAlertHandle? = null
}

/** [krx] (K4): the KRX use a 달러선물 row's confirmation was asked under; null for any other row, which no KRX use ends. */
internal class ComparisonConfirmation(val row: ComparisonAlertSetting, val krx: KrxUseLifetime?)

/** All entry points, including terminal callbacks, run on Main. */
internal class ComparisonAlertSectionHolder(
    private val source: ComparisonAlertSectionSource,
    private val identity: AuthIdentityFence,
    private val tab: String,
    private val kind: String,
    private val scope: CoroutineScope,
    private val live: () -> Boolean,
    private val historyOpen: () -> Boolean,
    private val quotes: () -> ComparisonQuotes,
    private val permission: (() -> Unit) -> Unit
) {
    var editor by mutableStateOf<ComparisonOpening?>(null)
        private set
    var confirm by mutableStateOf<ComparisonConfirmation?>(null)
        private set
    var rowMessage by mutableStateOf<String?>(null)
        private set
    var expanded by mutableStateOf(true)
        private set
    private var retired = false
    private var grantToken: Any? = null
    private var rowEpoch = Any()

    private fun active(): Boolean {
        if (!retired && !live()) retire()
        return !retired && expanded
    }
    private val supportedSlot = when (kind) {
        "absolute" -> tab in setOf("tether", "usd", "jpy", "eur")
        "signed" -> tab == "tether"
        else -> false
    }
    private fun snapshot() = source.state.value.takeIf { supportedSlot && active() && it.identity == identity }?.adopted
    private fun count() = snapshot()?.count
    val addAvailable get() = count()?.let { it < 30 } == true
    val remaining get() = count()?.let { 30 - it }?.takeIf { it in 1..3 }?.let { "(${it}개 남음)" }
    /** S10-31: alerts left for an add sheet's banner — 0 once the list reached 30 while the sheet stayed open. */
    val remainingCount get() = count()?.let { (30 - it).coerceAtLeast(0) }
    val modalFree get() = editor == null && confirm == null && !historyOpen()

    /** K4 (S10-39): the KRX use the shown list was read with, while it still stands now; only this slot's two kinds use it. */
    private fun krx() = source.state.value.takeIf { it.identity == identity && ComparisonAlertKrxPolicy.offers(tab, kind) }
        ?.krx?.takeIf(source::krxStands)

    private fun current(row: ComparisonAlertSetting) = snapshot()?.rows?.firstOrNull {
        it.tab == tab && it.diffType == kind && it.id == row.id && it.originalPair().matches(row.originalPair()) &&
            (!ComparisonKrxDisplay.involves(it) || krx() != null)
    }

    private fun opening(original: ComparisonAlertSetting?): ComparisonOpening {
        val krx = krx()
        val extra = krx?.let { ComparisonKrxDisplay.EXTRA }
        val fields = if (original == null) ComparisonFields.create(tab, kind, quotes(), extra) else ComparisonFields.restore(original, extra)
        return ComparisonOpening(original, fields, krx)
    }

    private fun holdsKrxLeg(token: ComparisonOpening) = token.original?.let(ComparisonKrxDisplay::involves) == true ||
        token.fields.selection.any { ComparisonKrxDisplay.isKrx(it.first, it.second) }

    /** K4: whether [token] may still be drawn: its KRX use stands, or it carries no 달러선물 leg. Pure; [settle] acts on it. */
    fun standing(token: ComparisonOpening) = token.krx.let { it == null || krx() == it } || !holdsKrxLeg(token)

    /**
     * K4: once the KRX use [token] was opened under ended (withdrawn, or another generation granted), an opening whose original
     * or selection has 달러선물 closes, pending or not, so its late answer lands nowhere; any other keeps its input and only
     * loses the 달러선물 choice.
     */
    private fun settle(token: ComparisonOpening): Boolean {
        val krx = token.krx ?: return true
        if (krx() == krx) return true
        if (holdsKrxLeg(token)) {
            dismiss(token)
            return false
        }
        token.krx = null
        token.fields = token.fields.copy(extra = null)
        return true
    }

    /** K4: a 달러선물 row's confirmation stands only under the KRX use it was asked under; a regrant reading the row again ends it. */
    fun standing(token: ComparisonConfirmation) = current(token.row) != null && token.krx.let { it == null || krx() == it }

    fun add() {
        if (!addAvailable || !modalFree) return
        val token = Any()
        grantToken = token
        permission {
            if (grantToken === token) {
                grantToken = null
                if (addAvailable && modalFree) editor = opening(null)
            }
        }
    }

    fun edit(row: ComparisonAlertSetting) {
        val target = current(row) ?: return
        if (!modalFree) return
        val token = opening(target)
        if (ComparisonKrxDisplay.involves(target) && token.krx == null) return
        editor = token
    }

    fun dismiss(token: ComparisonOpening) {
        if (editor === token) {
            editor = null
            grantToken = null
        }
    }

    fun dismiss(token: ComparisonConfirmation) {
        if (confirm === token) {
            confirm = null
            grantToken = null
        }
    }

    fun reconcile() {
        editor?.let { token ->
            if (settle(token) && !token.pending && (snapshot() == null || token.original?.let { current(it) == null } == true)) {
                dismiss(token)
            }
        }
        confirm?.let { if (!standing(it)) dismiss(it) }
    }

    fun expand(value: Boolean) {
        if (!value) resetOpenings()
        expanded = value
    }

    private fun resetOpenings() {
        grantToken = null
        editor = null
        confirm = null
        rowEpoch = Any()
        rowMessage = null
    }

    fun retire() {
        retired = true
        resetOpenings()
    }

    fun change(token: ComparisonOpening, update: (ComparisonFields, ComparisonQuotes) -> ComparisonFields) {
        if (active() && editor === token && !token.pending && settle(token)) token.fields = update(token.fields, quotes())
    }

    fun message(token: ComparisonOpening): String? = when {
        token.latched -> comparisonPartialFailure
        token.pending -> null
        token.error != null -> token.error
        token.original == null && !addAvailable -> comparisonCap
        token.fields.duplicate(snapshot()?.rows.orEmpty(), token.original?.id) -> comparisonDuplicate
        else -> null
    }

    fun canSave(token: ComparisonOpening): Boolean {
        val rows = snapshot() ?: return false
        val original = token.original
        return editor === token && standing(token) && !token.pending && !token.latched && token.fields != token.unsupported &&
            token.fields.draft() != null &&
            (if (original == null) addAvailable else current(original) != null) &&
            !token.fields.duplicate(rows.rows, original?.id)
    }

    fun save(token: ComparisonOpening) {
        if (!canSave(token) || !settle(token)) return
        val draft = token.fields.draft() ?: return
        val original = token.original
        token.error = null
        token.pending = true
        val handle = if (original == null) source.add(identity, draft)
            else source.edit(identity, original.id, original.originalPair(), draft)
        token.handle = handle
        observe(handle) { result ->
            if (editor === token && token.handle === handle && active()) {
                token.pending = false
                token.handle = null
                when (result) {
                    is ComparisonAlertOutcome.OldNotDeleted -> token.latched = true
                    is ComparisonAlertOutcome.Failed -> token.error = "저장에 실패했습니다. 잠시 후 다시 시도해주세요."
                    is ComparisonAlertOutcome.NotSent -> {
                        if (result.reason == ComparisonAlertNotSentReason.BACKGROUND ||
                            result.reason == ComparisonAlertNotSentReason.UNADMITTED && snapshot() == null) dismiss(token)
                        else {
                            if (result.reason == ComparisonAlertNotSentReason.UNSUPPORTED) token.unsupported = token.fields
                            token.error = reasonText(result.reason)
                        }
                    }
                    else -> dismiss(token)
                }
                reconcile()
            }
        }
    }

    fun toggle(row: ComparisonAlertSetting, enabled: Boolean) {
        if (current(row) == null || !modalFree) return
        rowResult(source.setEnabled(identity, row.id, enabled), "알림 변경에 실패했습니다.")
    }

    fun askDelete(row: ComparisonAlertSetting) {
        if (current(row) == null || !modalFree) return
        val use = if (ComparisonKrxDisplay.involves(row)) krx() ?: return else null
        confirm = ComparisonConfirmation(row, use)
    }

    fun delete(token: ComparisonConfirmation) {
        if (token !== confirm) return
        confirm = null
        if (standing(token)) rowResult(source.delete(identity, token.row.id), "알림을 삭제하지 못했습니다.")
    }

    private fun rowResult(handle: ComparisonAlertHandle, failure: String) {
        val epoch = rowEpoch
        rowMessage = null
        observe(handle) { result ->
            if (rowEpoch === epoch && active()) {
                rowMessage = when (result) {
                    is ComparisonAlertOutcome.Failed -> failure
                    is ComparisonAlertOutcome.NotSent -> reasonText(result.reason)
                    else -> null
                }
            }
        }
    }

    private fun observe(handle: ComparisonAlertHandle, apply: (ComparisonAlertOutcome) -> Unit) {
        val current = handle.outcome.value
        if (current != ComparisonAlertOutcome.Pending) apply(current)
        else scope.launch { apply(handle.outcome.first { it != ComparisonAlertOutcome.Pending }) }
    }

    private fun reasonText(reason: ComparisonAlertNotSentReason) = when (reason) {
        ComparisonAlertNotSentReason.NOT_READY -> "알림 목록을 다시 확인해 주세요."
        ComparisonAlertNotSentReason.UNSUPPORTED -> "지원하지 않는 알림 조건입니다."
        ComparisonAlertNotSentReason.CAP -> comparisonCap
        ComparisonAlertNotSentReason.BUSY -> "처리 중인 알림입니다."
        ComparisonAlertNotSentReason.UNADMITTED -> "접근 권한이 없습니다."
        ComparisonAlertNotSentReason.BACKGROUND -> null
    }
}
