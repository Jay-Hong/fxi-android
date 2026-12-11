package com.jay.fxi.ui.free

import com.jay.fxi.PostS6ApprovedDelta
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The free screen's saved UI state belongs to one account (polish r1 ②, Q8-5 and Q8-8).
 *
 * The screen can stay composed while its owner changes, so state saved with `rememberSaveable` would otherwise carry an open
 * rates fullscreen, an open news article or a scrolled list from account A onto account B's first view. Both holders are keyed
 * by the owner; a rotation keeps the same owner and so keeps them. The declarations are pinned whole, and the article flag is
 * pinned as saved state inside the news page, which is what puts it under the keyed page holder.
 */
class FreeAccountScopedStateTest {
    private fun code(name: String) = PostS6ApprovedDelta.codeAndStrings(File("src/main/java/com/jay/fxi/ui/free/$name").readText())

    private fun count(text: String, part: String) = text.split(part).size - 1

    @Test fun `the rates fullscreen flag and the page state holder are keyed by the owner`() {
        val screen = code("FreeSnapshotScreen.kt")
        assertEquals(1, count(screen, "var ratesFullscreen by key(state.uid) { rememberSaveable { mutableStateOf(false) } }"))
        assertEquals(1, count(screen, "val pageState = key(state.uid) { rememberSaveableStateHolder() }"))
        assertEquals("no second, unkeyed holder", 1, count(screen, "rememberSaveableStateHolder()"))
        assertEquals("every page saves into that holder", 1, count(screen, "pageState.SaveableStateProvider(tabs[page].name) {"))
    }

    @Test fun `the open article is saved state of the news page`() {
        val news = code("FreeNewsTab.kt")
        assertEquals(1, count(news, "var detailUrl by rememberSaveable { mutableStateOf<String?>(null) }"))
    }
}
