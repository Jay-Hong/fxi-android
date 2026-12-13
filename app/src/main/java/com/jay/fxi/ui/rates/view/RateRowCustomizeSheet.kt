package com.jay.fxi.ui.rates.view

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.DragHandle
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jay.fxi.domain.model.RateRowList
import com.jay.fxi.ui.components.SourceIcon
import com.jay.fxi.ui.free.RateRowEditEntry
import com.jay.fxi.ui.free.RateRowEditor
import com.jay.fxi.ui.theme.ReferenceBorder
import com.jay.fxi.ui.theme.SecondaryText
import sh.calvin.reorderable.ReorderableItem
import sh.calvin.reorderable.rememberReorderableLazyListState

/** The list being edited, so a test can find it without guessing at row text. */
const val RATE_ROW_SHEET_TAG = "rate-row-sheet"

/** The ⋮ beside the hint, which holds 기본값으로 초기화. */
const val RATE_ROW_SHEET_MORE_TAG = "rate-row-sheet-more"

/**
 * Where the user says which sources they want and in what order.
 *
 * The skeleton is the paid sheet's (`ui/components/BankCustomizeSheet.kt`) — a modal sheet, a
 * cancel/title/done header, one reorderable row per source with a visibility eye. It is copied
 * rather than called for the same reason the rate row was: that file belongs to the removed
 * legacy screen's consumer chain, and it speaks a preference model this surface does not share.
 *
 * **Everything happens in a draft.** Nothing is written until 완료, so 취소 and a swipe-down both
 * mean "forget it" without needing an undo path. The draft is seeded once and deliberately not
 * re-seeded when a new snapshot lands: a list rearranging itself under a dragging finger is worse
 * than a list that is one refresh out of date for the seconds the sheet is open.
 *
 * The seed also travels back with the answer. Whether the user *reordered* can only be judged
 * against what they were shown, and it decides whether an order is stored at all — recording the
 * arrival order because somebody hid one bank would freeze the list, and every source the server
 * added afterwards would land at the end for good.
 *
 * S10-30 (iOS `BankCustomizeSheet`/`SourceCustomizeSheet`): under the header a hint names what the first row is for, and the
 * ⋮ beside it holds 기본값으로 초기화 — the arrived codes in arrival order with the default visibility
 * ([RateRowEditor.defaults]). Like every other edit it only changes the draft. 완료 after a reset answers through
 * [onApplyReset] instead of [onApply], with the default order in place of the seed — also when the draft was edited again
 * after the reset. iOS needs no such flag because it stores the whole list as given; here an absent preference is what
 * "the defaults" means, and only a reset may forget a stored one. A host that passes no [onApplyReset] gets no ⋮, rather
 * than a reset that would be stored like an ordinary edit.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RateRowCustomizeSheet(
    editor: RateRowEditor,
    onDismiss: () -> Unit,
    onApply: (seeded: List<String>, order: List<String>, hidden: Set<String>) -> Unit,
    onApplyReset: ((defaultOrder: List<String>, order: List<String>, hidden: Set<String>) -> Unit)? = null
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    // Seeded once, by the list this sheet was opened for — and the defaults with it, for the same reason.
    val seeded = remember(editor.list) { editor.entries }
    val defaults = remember(editor.list) { editor.defaults }
    var draft by remember(editor.list) { mutableStateOf(seeded) }
    var reset by remember(editor.list) { mutableStateOf(false) }

    val listState = rememberLazyListState()
    val reorderState = rememberReorderableLazyListState(listState) { from, to ->
        draft = draft.toMutableList().apply { add(to.index, removeAt(from.index)) }
    }

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(Modifier.fillMaxWidth().fillMaxHeight(0.9f).testTag(RATE_ROW_SHEET_TAG)) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                TextButton(onClick = onDismiss) { Text("취소") }
                Text(
                    text = editor.title,
                    modifier = Modifier.weight(1f),
                    style = MaterialTheme.typography.titleMedium,
                    textAlign = androidx.compose.ui.text.style.TextAlign.Center
                )
                TextButton(
                    onClick = {
                        val order = draft.map { it.code }
                        val hidden = draft.filterNot { it.visible }.map { it.code }.toSet()
                        val answerReset = onApplyReset?.takeIf { reset }
                        if (answerReset != null) answerReset(defaults.map { it.code }, order, hidden)
                        else onApply(seeded.map { it.code }, order, hidden)
                    }
                ) { Text("완료", fontWeight = FontWeight.SemiBold) }
            }

            Row(
                modifier = Modifier.fillMaxWidth().padding(start = 20.dp, top = 10.dp, end = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(Icons.Outlined.Info, contentDescription = null, tint = ReferenceBorder, modifier = Modifier.size(12.dp))
                Spacer(Modifier.width(6.dp))
                Text(
                    text = editor.list.referenceHint,
                    modifier = Modifier.weight(1f).padding(vertical = 4.dp),
                    color = SecondaryText,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium
                )
                if (onApplyReset != null) {
                    var menu by remember { mutableStateOf(false) }
                    Box {
                        // iOS draws 16pt dots; the touch target stays Android's 48dp.
                        IconButton(onClick = { menu = true }, modifier = Modifier.testTag(RATE_ROW_SHEET_MORE_TAG)) {
                            Icon(
                                imageVector = Icons.Default.MoreVert,
                                contentDescription = "더보기",
                                tint = SecondaryText,
                                modifier = Modifier.size(16.dp)
                            )
                        }
                        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                            DropdownMenuItem(
                                text = { Text("기본값으로 초기화") },
                                onClick = {
                                    draft = defaults
                                    reset = true
                                    menu = false
                                }
                            )
                        }
                    }
                }
            }

            LazyColumn(
                state = listState,
                modifier = Modifier.fillMaxWidth().weight(1f),
                contentPadding = androidx.compose.foundation.layout.PaddingValues(vertical = 8.dp)
            ) {
                items(draft, key = { it.code }) { entry ->
                    ReorderableItem(reorderState, key = entry.code) { _ ->
                        SheetRow(
                            entry = entry,
                            onToggle = {
                                draft = draft.map {
                                    if (it.code == entry.code) it.copy(visible = !it.visible) else it
                                }
                            },
                            dragHandle = {
                                Icon(
                                    imageVector = Icons.Default.DragHandle,
                                    contentDescription = "${entry.label} 순서 바꾸기",
                                    tint = SecondaryText,
                                    modifier = Modifier.size(24.dp).draggableHandle()
                                )
                            }
                        )
                    }
                }
            }
        }
    }
}

/** iOS's hint over each sheet (`BankCustomizeSheet.swift`, `SourceCustomizeSheet.swift`). */
private val RateRowList.referenceHint: String
    get() = when (this) {
        RateRowList.FX_BANKS -> "가장 위의 은행이 기준 환율이 됩니다"
        RateRowList.TETHER_EXCHANGES -> "가장 위의 소스가 기준 환율이 됩니다"
    }

/**
 * One source in the sheet.
 *
 * A hidden row stays legible rather than disappearing — it is the row somebody came here to turn
 * back on. Half opacity would make the very rows this screen exists for the hardest to read, so the
 * state is carried by the eye icon and by the accessibility label instead.
 */
@Composable
private fun SheetRow(
    entry: RateRowEditEntry,
    onToggle: () -> Unit,
    dragHandle: @Composable () -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth().height(52.dp).padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        IconButton(
            onClick = onToggle,
            modifier = Modifier.semantics {
                contentDescription = if (entry.visible) "${entry.label} 숨기기" else "${entry.label} 표시하기"
            }
        ) {
            Icon(
                imageVector = if (entry.visible) Icons.Default.Visibility else Icons.Default.VisibilityOff,
                contentDescription = null,
                tint = if (entry.visible) MaterialTheme.colorScheme.onSurface else SecondaryText
            )
        }
        SourceIcon(entry.code, entry.label, Modifier.size(28.dp), decorative = true)
        Column(Modifier.weight(1f)) {
            Text(entry.label, style = MaterialTheme.typography.bodyLarge)
            if (entry.projected) {
                // D18: the screen is showing this row even though the user hid it, because hiding
                // everything would have left the heading empty. Saying so here is the other half of
                // "설정 화면도 같은 effective 결과를 보여준다".
                Text("임시 표시 중", style = MaterialTheme.typography.bodySmall, color = SecondaryText)
            }
        }
        dragHandle()
    }
}
