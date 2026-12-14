package com.jay.fxi

import android.os.SystemClock
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.window.Dialog
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.jay.fxi.ui.theme.FXI_MAX_FONT_SCALE
import com.jay.fxi.ui.theme.FXiTheme
import kotlin.math.abs
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * S10-31, the system font scale every FXi window sees. A sheet, a menu and a dialog are windows of their own and make their
 * density again from the activity's Context, so [FXiTheme]'s capped density reaches only the main window; [MainActivity]
 * caps the Context itself at [FXI_MAX_FONT_SCALE]. For each system scale — 1.0, 1.1, 1.3, 2.0, then 1.0 again — the scale is
 * set, the application's own configuration is awaited (so a missed change cannot pass as the cap), a fresh [MainActivity]
 * is launched and its content replaced by a text in the main window, a bottom sheet, a dropdown menu and a dialog; each
 * text is laid out at `min(system, 1.1)`. As the control, a plain [ComponentActivity] at 1.3 lays its sheet out at 1.3 —
 * the cap is the activity's, not the probe's.
 *
 * It changes the device's `font_scale`. The test reads the key first and puts it back (or deletes it) at the end, reading it
 * again; the host that runs it does the same once more and fails on a mismatch.
 */
@RunWith(AndroidJUnit4::class)
class FontScaleCapDeviceTest {
    @get:Rule val compose = createEmptyComposeRule()

    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    private fun appScale() = instrumentation.targetContext.applicationContext.resources.configuration.fontScale

    private fun shell(command: String): String =
        instrumentation.uiAutomation.executeShellCommand(command).use { fd ->
            android.os.ParcelFileDescriptor.AutoCloseInputStream(fd).use { it.readBytes() }
        }.toString(Charsets.UTF_8).trim()

    private fun systemScale(value: Float) {
        shell("settings put system font_scale $value")
        val deadline = SystemClock.elapsedRealtime() + 10_000
        while (abs(appScale() - value) > 0.001f) {
            if (SystemClock.elapsedRealtime() > deadline) throw AssertionError("premise: 글꼴 배율 $value 이 앱에 반영되지 않음 (${appScale()})")
            SystemClock.sleep(50)
        }
    }

    private val windows = listOf("main", "sheet", "menu", "dialog")

    @OptIn(ExperimentalMaterial3Api::class)
    private fun probe(activity: ComponentActivity) {
        activity.setContent {
            FXiTheme {
                Column {
                    Text("본문", Modifier.testTag("probe-main"))
                    Box {
                        DropdownMenu(expanded = true, onDismissRequest = {}) {
                            DropdownMenuItem(text = { Text("메뉴", Modifier.testTag("probe-menu")) }, onClick = {})
                        }
                    }
                }
                ModalBottomSheet(onDismissRequest = {}, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
                    Text("시트", Modifier.testTag("probe-sheet"))
                }
                Dialog(onDismissRequest = {}) { Text("대화", Modifier.testTag("probe-dialog")) }
            }
        }
    }

    /** The font scale each window's text was laid out with. */
    private fun measured(): Map<String, Float> {
        compose.waitForIdle()
        compose.waitUntil(5_000) { windows.all { compose.onAllNodes(hasTestTag("probe-$it"), true).fetchSemanticsNodes().size == 1 } }
        compose.waitForIdle()
        return windows.associateWith { window ->
            val node = compose.onAllNodes(hasTestTag("probe-$window"), true).fetchSemanticsNodes().single()
            val results = mutableListOf<TextLayoutResult>()
            check(node.config[SemanticsActions.GetTextLayoutResult].action?.invoke(results) == true) { "premise: $window 글자 배치" }
            results.single().layoutInput.density.fontScale
        }
    }

    @Test fun everyWindowIsCapped() {
        // The device's own value ("null" when the key is absent) goes back in `finally`, read again; a failed restore fails the
        // test (or is attached to the failure already under way) — run directly, the test leaves nothing changed behind.
        val before = shell("settings get system font_scale")
        check(before.isNotEmpty()) { "premise: font_scale 를 읽지 못함" }
        var failure: Throwable? = null
        try {
            capsEveryWindow()
        } catch (t: Throwable) {
            failure = t
            throw t
        } finally {
            if (before == "null") shell("settings delete system font_scale") else shell("settings put system font_scale $before")
            val after = shell("settings get system font_scale")
            if (after != before) {
                val restore = AssertionError("글꼴 배율 복원 실패: 이전 $before, 이후 $after")
                failure?.addSuppressed(restore) ?: throw restore
            }
        }
    }

    private fun capsEveryWindow() {
        for (system in listOf(1.0f, 1.1f, 1.3f, 2.0f, 1.0f)) {
            systemScale(system)
            val expected = minOf(system, FXI_MAX_FONT_SCALE)
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                scenario.onActivity { activity ->
                    val own = activity.resources.configuration.fontScale
                    if (abs(own - expected) > 0.001f) throw AssertionError("시스템 $system: 활동 배율 $own ≠ $expected")
                    probe(activity)
                }
                val seen = measured()
                for ((window, scale) in seen) {
                    if (abs(scale - expected) > 0.001f) throw AssertionError("시스템 $system: $window 배율 $scale ≠ $expected — $seen")
                }
            }
            if (system == 1.3f) {
                // The control: without MainActivity's cap a sheet takes the system's scale.
                ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
                    scenario.onActivity { probe(it) }
                    val seen = measured()
                    if (abs(seen.getValue("main") - expected) > 0.001f) throw AssertionError("대조: 본문은 테마 상한 $seen")
                    for (window in listOf("sheet", "menu", "dialog")) {
                        if (abs(seen.getValue(window) - system) > 0.001f) throw AssertionError("대조: $window 는 시스템 배율 $seen")
                    }
                }
            }
        }
    }
}
