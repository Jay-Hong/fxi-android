package com.jay.fxi.ui.alert

import com.jay.fxi.data.alerts.SourceAlertKrxPolicy
import com.jay.fxi.data.alerts.SourceAlertRowPolicy
import com.jay.fxi.domain.model.Exchange
import com.jay.fxi.domain.model.FreeTab
import com.jay.fxi.domain.model.SourceAlertSetting
import com.jay.fxi.ui.rates.KRX_ROW_LABEL

/**
 * K3 (S10-37): the tab a source alert surface serves (iOS `SourceAlertScope`). The tether tab lists the five exchanges' `usdt-krw`
 * alerts with a picker and the remembered exchange, on the whole-won grid; the dollar tab lists the one 달러선물 pair, shown by a
 * fixed label with no picker and no remembered source, on the 0.1 grid. Both read and write through the one source owner.
 */
internal enum class SourceAlertTabScope(
    val tab: FreeTab,
    val asset: String,
    val sources: List<String>,
    /** Whether the add editor seeds from, and a save writes to, the remembered exchange (S8-5b). */
    val remembersSource: Boolean,
    /** Whether this tab's rows exist only in a list the owner read under the session's KRX use (`state.krx`). */
    val needsKrx: Boolean,
    /** The decimals a threshold is typed, rounded, compared, sent and shown with. */
    val digits: Int,
    val stepPolicy: ThresholdStepPolicy,
    val sectionTitle: String,
    val emptyText: String,
    val headerNoun: String,
    val pairCode: String,
    val scopeLine: String,
    /** The source's fixed name in place of the picker (iOS shows the single source's display name), or null for a picker. */
    val fixedSourceLabel: String?
) {
    TETHER(
        FreeTab.TETHER, SourceAlertRowPolicy.SETTINGS_ASSET, SourceAlertRowPolicy.EXCHANGES.sources(SourceAlertRowPolicy.SETTINGS_ASSET),
        true, false, 0, ThresholdStepPolicy.INTEGER, "테더 알림", "설정된 거래소 알림이 없습니다", "테더", "(USDT/KRW)",
        SOURCE_ALERT_SCOPE_LINE, null
    ),
    USD_KRX(
        FreeTab.USD, SourceAlertKrxPolicy.ASSET, listOf(SourceAlertKrxPolicy.SOURCE), false, true, 1, ThresholdStepPolicy.FX,
        "달러선물 알림", "설정된 달러선물 알림이 없습니다", "달러선물", "(USD/KRW)", "KRX 미국달러선물(USD/KRW) 시세 알림입니다",
        KRX_ROW_LABEL
    );

    /** The adopted rows of this tab's asset, in order. */
    fun project(rows: List<SourceAlertSetting>): List<SourceAlertSetting> = rows.filter { it.asset == asset }

    /** The history entry's and sheet's title; the tether keeps its pre-K3 text, the dollar tab names itself beside the bank history. */
    val historyTitle: String get() = if (fixedSourceLabel == null) "알림 히스토리" else "$sectionTitle 히스토리"

    /** A row's or a source's shown name. */
    fun name(source: String): String = fixedSourceLabel ?: Exchange.fromCode(source)?.displayName ?: source

    /** Whether a delivered alert of [source] belongs in this tab's history: a known exchange (as before K3), or this tab's source. */
    fun keepsHistory(source: String): Boolean =
        if (fixedSourceLabel == null) Exchange.fromCode(source) != null else source in sources
}
