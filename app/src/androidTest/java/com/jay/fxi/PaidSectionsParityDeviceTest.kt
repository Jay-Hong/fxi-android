package com.jay.fxi

import android.graphics.Bitmap
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import com.jay.fxi.data.alerts.AlertLoadPhase
import com.jay.fxi.data.alerts.SourceAlertSettingsState
import com.jay.fxi.data.entitlements.OwnedPremiumAccess
import com.jay.fxi.data.entitlements.PremiumAccessState
import com.jay.fxi.data.local.SourceSelectionSnapshot
import com.jay.fxi.domain.model.AlertCondition
import com.jay.fxi.domain.model.AlertSetting
import com.jay.fxi.domain.model.FreeTab
import com.jay.fxi.domain.model.SourceAlertSetting
import com.jay.fxi.domain.model.SupportedCurrency
import com.jay.fxi.service.NotificationCapability
import com.jay.fxi.ui.alert.ALERT_ROW_SWITCH_SCALE
import com.jay.fxi.ui.alert.AlertSection
import com.jay.fxi.ui.alert.BankAlertAddAvailability
import com.jay.fxi.ui.alert.BankAlertSectionState
import com.jay.fxi.ui.alert.BankAlertSectionTags
import com.jay.fxi.ui.alert.LocalNotificationPermissionEnvironment
import com.jay.fxi.ui.alert.NotificationPermissionEnvironment
import com.jay.fxi.ui.alert.SourceAlertEditorSheetTags
import com.jay.fxi.ui.alert.SourceAlertSectionTags
import com.jay.fxi.ui.alert.SourceHistoryTags
import com.jay.fxi.ui.free.COMPARISON_PREVIEW_ABSOLUTE
import com.jay.fxi.ui.free.COMPARISON_PREVIEW_SIGNED
import com.jay.fxi.ui.free.FreeBankAlertPreviewSection
import com.jay.fxi.ui.free.FreeComparisonAlertPreviewSection
import com.jay.fxi.ui.free.FreeSourceAlertPreviewSection
import com.jay.fxi.ui.rates.RateFigureFit
import com.jay.fxi.ui.theme.FXiTheme
import com.jay.fxi.ui.theme.RateLayoutMetrics
import java.io.File
import kotlin.math.abs
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.datetime.Instant
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/**
 * Paid parity, 12-19 (the user: the free screen as the base, iOS for what only the paid screen has). On the paid tether tab
 * the three alert cards take the free card's frame — its 16dp inset, 24dp chevron, notice block and add button — inside the
 * page's side inset and section gap (iOS `LayoutMetrics`, which the iOS free and paid pages share); the paid parts follow iOS.
 * P01 page inset and gap, P02 header, P03 empty body, P04 the tether permission prompt with notifications off and no alerts,
 * P05 the tether banner with notifications off and alerts, P06 a comparison row on one line (the pair's column, then the
 * list's condition column), P07 the same rows on a 360 dp window at 1.15× text, every value and every name whole (a pair too
 * wide at the floor breaks once at its sign), P08 the tether history
 * button in its card's header, kept when the card is folded, P09 the add sheets' titles centred on the sheet, P10 the bank
 * card's empty body, prompt and banner, P11 (not asserted) the free page's cards for comparison, P12 and P13 the tether and bank
 * rows in P07's window: every text whole, the conditions on one edge before the switch, the name giving way, P14 and P15
 * (S10-44) the paid tether, kimchi and comparison rows at the bank row's height, in the phone window and P07's. Each test also
 * writes PNG captures under the app's external files `parity/` for a person to compare with iOS and the free screen; those
 * are not asserted.
 */
class PaidSectionsParityDeviceTest {
    private val route = ComparisonAlertSectionRouteTest()
    @get:Rule val rule = route.rule
    @After fun tearDown() = route.tearDown()

    private val phone = RateLayoutMetrics.Phone
    /** The page's side inset (iOS `horizontalPadding`), shared with the rates and the graph above the cards. */
    private val page = phone.horizontalPadding.value
    /** The free card's inner inset. */
    private val inset = 16f
    private val gap = phone.sectionSpacing.value
    private val t = Instant.parse("2026-10-01T01:00:00Z")

    private fun tetherRow(id: Int, exchange: String, enabled: Boolean = true) = SourceAlertSetting(id, route.a1.uid, exchange,
        "usdt-krw", AlertCondition.ABOVE, 1400.0 + id, enabled, false, null,
        Instant.fromEpochMilliseconds(t.toEpochMilliseconds() + id * 60_000L), t, null)

    /** Notifications off for the shown premium identity; null is the production default of this harness (inert, nothing asked). */
    private fun notificationsOff() = NotificationPermissionEnvironment(
        admitted = { true },
        liveIdentity = { route.a1 },
        premium = MutableStateFlow(OwnedPremiumAccess(route.a1.uid, route.a1.authGeneration, PremiumAccessState.PremiumConfirmed)),
        displayed = MutableStateFlow(NotificationCapability.APP_DISABLED),
        onRequestResult = { false },
        onAlreadyGranted = { false }
    )

    /** Notifications granted for the shown premium identity: an add opens its sheet at once (SourceAlertSectionRouteTest's). */
    private fun notificationsOn() = NotificationPermissionEnvironment(
        admitted = { true },
        liveIdentity = { route.a1 },
        premium = MutableStateFlow(OwnedPremiumAccess(route.a1.uid, route.a1.authGeneration, PremiumAccessState.PremiumConfirmed)),
        displayed = MutableStateFlow(NotificationCapability.GRANTED),
        onRequestResult = { false },
        onAlreadyGranted = { true }
    )

    /** [phone] false skips the phone-width premise: p09 also runs in a 360 dp window (session g's narrow pass). */
    private fun show(permission: NotificationPermissionEnvironment? = null, phone: Boolean = true) {
        rule.setContent { CompositionLocalProvider(LocalNotificationPermissionEnvironment provides permission) { FXiTheme { route.RouteContent() } } }
        rule.waitForIdle()
        if (phone) phoneWindow()
    }

    private fun phoneWindow() {
        val width = with(rule.density) { rule.onRoot().fetchSemanticsNode().boundsInRoot.width.toDp().value }
        assertTrue("premise: a phone-width window ($width dp) draws the Phone metrics", width >= 375f && width < 600f)
    }

    private fun box(tag: String): Rect = rule.onNodeWithTag(tag, true).fetchSemanticsNode().boundsInRoot
    private fun dp(px: Float) = with(rule.density) { px.toDp().value }
    private fun near(what: String, px: Float, expected: Float, tolerance: Float = 1f) {
        val actual = dp(px)
        assertTrue("$what: $actual dp, expected $expected ± $tolerance", abs(actual - expected) <= tolerance)
    }

    private fun count(tag: String) = rule.onAllNodesWithTag(tag, true).fetchSemanticsNodes().size

    private fun layoutOf(node: SemanticsNode): TextLayoutResult {
        val layouts = mutableListOf<TextLayoutResult>()
        rule.runOnUiThread { checkNotNull(node.config[SemanticsActions.GetTextLayoutResult].action).invoke(layouts) }
        return layouts.single()
    }

    /**
     * Every line of the text node containing [line] is centred on [card]: the drawn line's middle, in the root, against the
     * card's middle — so a line centred in a box that is itself off-centre fails too.
     */
    private fun centred(what: String, line: String, card: Rect, scope: SemanticsMatcher? = null) {
        val text = hasText(line, substring = true)
        val node = rule.onNode(if (scope == null) text else text and scope, true).fetchSemanticsNode()
        val layout = layoutOf(node)
        val bounds = node.boundsInRoot
        if (scope != null) {
            assertEquals("$what: exact title", line, layout.layoutInput.text.text)
            assertEquals("$what: one line", 1, layout.lineCount)
            assertTrue("$what: no ellipsis", !layout.isLineEllipsized(0))
            assertTrue("$what: fits", layout.multiParagraph.intrinsics.maxIntrinsicWidth <= bounds.width + 1f)
        }
        for (i in 0 until layout.lineCount) {
            val left = layout.getLineLeft(i)
            val right = layout.getLineRight(i)
            near("$what: line $i (left $left, right $right, box ${bounds.width} px) is centred on the card",
                bounds.left + (left + right) / 2 - card.center.x, 0f)
        }
    }

    private fun capture(name: String) {
        rule.waitForIdle()
        save(name, rule.onRoot().captureToImage().asAndroidBitmap())
    }

    /** The whole screen, every window: a sheet is its own window, which a root capture does not draw (session_e_r1). */
    private fun captureScreen(name: String) {
        rule.waitForIdle()
        save(name, checkNotNull(InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot()) { "a screenshot" })
    }

    private fun save(name: String, bitmap: Bitmap) {
        val dir = File(InstrumentationRegistry.getInstrumentation().targetContext.getExternalFilesDir(null), "parity")
        dir.mkdirs()
        File(dir, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun captureAround(name: String, lastTag: String) {
        capture("${name}_top")
        rule.onNodeWithTag(lastTag, true).performScrollTo()
        capture("${name}_bottom")
    }

    @Test fun p01_theTetherCardsShareThePageInsetAndTheSectionGap() {
        route.sources.settings.value = SourceAlertSettingsState(AlertLoadPhase.Ready,
            listOf(tetherRow(1, "upbit"), tetherRow(2, "bithumb", enabled = false)), route.a1)
        show()
        val root = rule.onRoot().fetchSemanticsNode().boundsInRoot
        val tether = box(SourceAlertSectionTags.ROOT)
        val signed = box("comparison-signed")
        val absolute = box("comparison-absolute")
        for ((name, card) in listOf("tether" to tether, "signed" to signed, "absolute" to absolute)) {
            near("$name: left inset", card.left - root.left, page)
            near("$name: right inset", root.right - card.right, page)
        }
        near("tether → signed gap", signed.top - tether.bottom, gap)
        near("signed → absolute gap", absolute.top - signed.bottom, gap)
        captureAround("p01_rows", "comparison-absolute")
    }

    @Test fun p02_theHeadersShareTheFreeCardsLayout() {
        route.sources.settings.value = SourceAlertSettingsState(AlertLoadPhase.Ready, listOf(tetherRow(1, "upbit")), route.a1)
        show()
        val tether = box(SourceAlertSectionTags.ROOT)
        val tetherFold = box(SourceAlertSectionTags.TOGGLE_EXPANDED)
        near("tether: fold button's right edge", tether.right - tetherFold.right, inset)
        near("tether: the free card's 24dp chevron", tetherFold.width, 24f, 0.5f)
        near("tether: refresh → fold", tetherFold.left - box(SourceAlertSectionTags.REFRESH).right, 12f)
        for (kind in listOf("signed", "absolute")) {
            val card = box("comparison-$kind")
            val icon = box(if (kind == "signed") "comparison-won-icon" else "comparison-swap-icon")
            near("$kind: icon size", icon.width, 16f, 0.5f)
            near("$kind: icon's left edge", icon.left - card.left, inset)
            near("$kind: history button", box("comparison-$kind-history").width, 32f, 0.5f)
            val refresh = box("comparison-$kind-refresh")
            val fold = box("comparison-$kind-expand")
            near("$kind: refresh button", refresh.width, 32f, 0.5f)
            near("$kind: the free card's 24dp chevron", fold.width, 24f, 0.5f)
            near("$kind: refresh → fold", fold.left - refresh.right, 12f)
            near("$kind: fold button's right edge", card.right - fold.right, inset)
            near("$kind: icon and fold on one line", icon.center.y - fold.center.y, 0f)
            assertEquals("$kind: a rule under the header", 1,
                rule.onAllNodesWithTag("comparison-$kind-rule", true).fetchSemanticsNodes().size)
        }
        // The fold button takes the rule away with the body, and the header line brings it back, as on the free card.
        rule.onNodeWithTag("comparison-signed-expand", true).performClick()
        rule.waitForIdle()
        assertTrue(rule.onAllNodesWithTag("comparison-row-81", true).fetchSemanticsNodes().isEmpty())
        assertTrue(rule.onAllNodesWithTag("comparison-signed-rule", true).fetchSemanticsNodes().isEmpty())
        rule.onNodeWithTag("comparison-signed-header", true).performClick()
        rule.waitForIdle()
        assertEquals("the header line opens the card again", 1, count("comparison-signed-rule"))
        // A tap on refresh refreshes once and leaves the card as it is.
        val before = route.factory.authoritatives.get()
        rule.onNodeWithTag("comparison-signed-refresh", true).performClick()
        rule.waitUntil(5_000) { route.factory.authoritatives.get() == before + 1 }
        rule.waitForIdle()
        assertEquals("the tap reaches refresh once", before + 1, route.factory.authoritatives.get())
        assertEquals("refresh does not fold the card", 1, count("comparison-signed-rule"))
    }

    @Test fun p03_anEmptyCardCentresItsLineOverAFullWidthAddButton() {
        route.factory = CountingComparisonSource(route.ready(emptyList()))
        route.sources.settings.value = SourceAlertSettingsState(AlertLoadPhase.Ready, emptyList(), route.a1)
        show()
        val lines = mapOf("signed" to "거래소 시세와 환율의 차이(김프/역프) 알림", "absolute" to "거래소 간 가격 차이 알림")
        for ((kind, line) in lines) {
            val card = box("comparison-$kind")
            val add = box("comparison-$kind-add")
            near("$kind: add button's left edge", add.left - card.left, inset)
            near("$kind: add button's right edge", card.right - add.right, inset)
            near("$kind: the notice icon is centred", box("comparison-$kind-guide-icon").center.x - card.center.x, 0f)
            centred("$kind: the empty line", line, card)
        }
        val tether = box(SourceAlertSectionTags.ROOT)
        centred("tether: the empty line", "설정된 거래소 알림이 없습니다", tether)
        val add = box(SourceAlertSectionTags.ADD_BUTTON)
        near("tether: add button's left edge", add.left - tether.left, inset)
        near("tether: add button's right edge", tether.right - add.right, inset)
        captureAround("p03_empty", "comparison-absolute")
    }

    @Test fun p04_notificationsOffWithNoAlertsShowThePromptWithAFullWidthButton() {
        route.sources.settings.value = SourceAlertSettingsState(AlertLoadPhase.Ready, emptyList(), route.a1)
        show(notificationsOff())
        rule.waitUntil(5_000) { count(SourceAlertSectionTags.NOTIFY_PROMPT) == 1 }
        val tether = box(SourceAlertSectionTags.ROOT)
        val button = box(SourceAlertSectionTags.NOTIFY_PROMPT_BUTTON)
        near("prompt button's left edge", button.left - tether.left, inset)
        near("prompt button's right edge", tether.right - button.right, inset)
        assertEquals("the card's button is the add entry: no add button under it", 0, count(SourceAlertSectionTags.ADD_BUTTON))
        assertEquals(0, count(SourceAlertSectionTags.NOTIFY_BANNER))
        centred("prompt", "알림 권한이 필요합니다", tether)
        captureAround("p04_prompt", "comparison-absolute")
    }

    @Test fun p05_notificationsOffWithAlertsKeepTheBannerAndTheAddButton() {
        route.sources.settings.value = SourceAlertSettingsState(AlertLoadPhase.Ready, listOf(tetherRow(1, "upbit")), route.a1)
        show(notificationsOff())
        rule.waitUntil(5_000) { count(SourceAlertSectionTags.NOTIFY_BANNER) == 1 }
        assertEquals(0, count(SourceAlertSectionTags.NOTIFY_PROMPT))
        val inBanner = hasAnyAncestor(hasTestTag(SourceAlertSectionTags.NOTIFY_BANNER))
        assertEquals("iOS's banner line", 1,
            rule.onAllNodes(inBanner and hasText("알림 권한이 꺼져 있어 푸시를 받을 수 없습니다"), true).fetchSemanticsNodes().size)
        val settings = rule.onNode(inBanner and hasText("설정"), true).fetchSemanticsNode().boundsInRoot
        val tether = box(SourceAlertSectionTags.ROOT)
        near("설정 ends on the card's inset", tether.right - settings.right, inset)
        val add = box(SourceAlertSectionTags.ADD_BUTTON)
        near("add button's left edge", add.left - tether.left, inset)
        near("add button's right edge", tether.right - add.right, inset)
        captureAround("p05_banner", "comparison-absolute")
    }

    @Test fun p06_aComparisonRowIsOneLineAsTheTetherRow() {
        route.sources.settings.value = SourceAlertSettingsState(AlertLoadPhase.Ready, emptyList(), route.a1)
        show()
        val card = box("comparison-signed")
        val inRow = hasAnyAncestor(hasTestTag("comparison-row-81"))
        val pair = rule.onNode(inRow and hasText("빗썸-하나"), true).fetchSemanticsNode().boundsInRoot
        val value = rule.onNode(inRow and hasText("+4.25"), true).fetchSemanticsNode().boundsInRoot
        val direction = rule.onNode(inRow and hasText("△ 이상"), true).fetchSemanticsNode().boundsInRoot
        val note = rule.onNode(inRow and hasText("1분마다"), true).fetchSemanticsNode().boundsInRoot
        val condition = box("comparison-condition-81")
        val edit = box("comparison-edit-81")
        near("pair's left edge", pair.left - card.left, inset)
        // S10-43: the pair's column gives way first, so on a window too narrow for iOS's column the condition ends the edit area.
        near("the condition column after the pair's column and the gap", condition.left - pair.left,
            minOf(phone.alertBankNameWidth.value + 45f + 12f, dp(edit.width - condition.width)))
        near("the direction closes the condition column", condition.right - direction.right, 0f)
        // S10-43: iOS's 12 between the edit area and the switch's frame, as the tether row keeps (the drawn switch is scaled
        // within that frame, as iOS's `scaleEffect` is).
        near("12 dp between the edit area and the switch's frame", switchFrameLeft("comparison-toggle-81") - edit.right, 12f)
        assertTrue("the value stands before the direction", value.right <= direction.left)
        assertTrue("the note is under the pair", note.top >= pair.bottom - 1f)
        assertTrue("the value stands within the pair and its note", value.center.y in pair.top..note.bottom)
        captureAround("p06_rows", "comparison-row-81")
    }

    /** No text of [tag]'s subtree is cut, and each stays inside [tag]'s box. */
    private fun whole(what: String, tag: String) {
        val room = box(tag)
        val texts = rule.onAllNodes(hasAnyAncestor(hasTestTag(tag)) and hasText("", substring = true), true).fetchSemanticsNodes()
        assertTrue("$what: texts found", texts.isNotEmpty())
        for (node in texts) {
            val layout = layoutOf(node)
            // The text's own need against its own box, not hasVisualOverflow: a one-line text (softWrap = false) is laid out at
            // its constraint's width, so that flag reads the column's width as overflow while every glyph shows (session_e_r1:
            // paragraph 317 px, box 129 px, line right 127.8 px). A text cut by its parent has a box narrower than its need.
            val need = layout.multiParagraph.intrinsics.maxIntrinsicWidth
            assertTrue("$what: '${layout.layoutInput.text}' is whole (needs $need px, box ${layout.size.width} px, node " +
                "${node.size.width} px, lines ${layout.lineCount}, ellipsis ${layout.isLineEllipsized(0)}, height overflow " +
                "${layout.didOverflowHeight}, line right ${layout.getLineRight(0)}, room ${room.width} px)",
                need <= layout.size.width + 0.5f &&
                    need <= node.boundsInRoot.width + 1f &&
                    layout.lineCount == 1 && !layout.isLineEllipsized(0) &&
                    !layout.didOverflowHeight)
            val bounds = node.boundsInRoot
            assertTrue("$what: '${layout.layoutInput.text}' ($bounds) stays in its room ($room)",
                bounds.left >= room.left - 1f && bounds.right <= room.right + 1f)
        }
    }

    /**
     * The user's phone, made stricter: a 360 dp window (the Compact metrics) at 1.15× text set inside the app's theme, so above
     * the app's 1.1 cap the phone itself renders at.
     */
    private fun showNarrow(content: @Composable () -> Unit) {
        rule.setContent {
            FXiTheme {
                val density = LocalDensity.current
                CompositionLocalProvider(LocalDensity provides Density(density.density, 1.15f)) {
                    Box(Modifier.width(360.dp)) { content() }
                }
            }
        }
        rule.waitForIdle()
    }

    /** Premise: [tag]'s text is laid out at 1.15×, so nothing between the test and the rows put the app's 1.1 cap back. */
    private fun narrowScale(tag: String) {
        val drawn = rule.onAllNodes(hasAnyAncestor(hasTestTag(tag)) and hasText("", substring = true), true)
            .fetchSemanticsNodes().first()
        assertEquals("premise: laid out at 1.15× text, above the app's 1.1 cap", 1.15f,
            layoutOf(drawn).layoutInput.density.fontScale, 1e-4f)
    }

    /**
     * A bank or tether row in the narrow window: brought into view, every text whole and inside the row's open area, and the
     * condition's word — the end of the list's column — before the switch. Returns that end, for the list's one edge.
     */
    private fun narrowRow(what: String, open: String, toggle: String, word: String): Float {
        rule.onNodeWithTag(open, true).performScrollTo()
        rule.waitForIdle()
        whole(what, open)
        val end = rule.onNode(hasAnyAncestor(hasTestTag(open)) and hasText(word), true).fetchSemanticsNode().boundsInRoot.right
        // S10-43: at least iOS's 12 dp between the condition and the switch's frame.
        assertTrue("$what: the condition ends ($end) 12 dp before the switch", dp(switchFrameLeft(toggle) - end) >= 12f - 0.5f)
        return end
    }

    /** The left of a row switch's frame: its drawn box is [ALERT_ROW_SWITCH_SCALE] of the frame about its centre. */
    private fun switchFrameLeft(tag: String): Float {
        val drawn = box(tag)
        return drawn.left - (drawn.width / ALERT_ROW_SWITCH_SCALE - drawn.width) / 2f
    }

    /**
     * P07: the comparison rows in [showNarrow]'s window. The widest threshold of each list keeps its value and direction
     * whole, the conditions of one list end on one edge, and nothing runs under the switch. The pair keeps to its column: one
     * line shrunk no further than the floor, and a pair still too wide there breaks once at its sign — after a kimchi pair's
     * hyphen, before a comparison pair's arrow — both lines at the floor size it had shrunk to, so no name is cut and none is
     * drawn larger than a long pair left on one line. The second row of each list pairs
     * the longest name (디지털엑스) with that list's widest value; row 83 is the longest kimchi pair the editor makes
     * (디지털엑스-인베스팅) at a usual threshold. Row 81's short pair stays one line; rows 83 and 9 break.
     */
    @Test fun p07_aNarrowWindowWithLargerTextKeepsEveryConditionWhole() {
        val signed = route.row(81, "tether", "signed")
        val absolute = route.row(8, "tether")
        route.factory = CountingComparisonSource(route.ready(listOf(
            signed,
            signed.copy(id = 82, leftSource = "korbit",
                threshold = -999.5, operator = "lte"),
            signed.copy(id = 83, leftSource = "korbit", rightSource = "investing", threshold = 12.5),
            absolute,
            absolute.copy(id = 9, leftSource = "korbit",
                rightSource = "coinone", threshold = 9999.99)
        )))
        val pairs = mapOf(81 to "빗썸-하나", 82 to "디지털엑스-하나", 83 to "디지털엑스-인베스팅", 8 to "빗썸↔업비트",
            9 to "디지털엑스↔코인원")
        val lineCounts = mutableMapOf<Int, Int>()
        route.sources.settings.value = SourceAlertSettingsState(AlertLoadPhase.Ready, emptyList(), route.a1)
        val shortWindow = mutableStateOf(false)
        val extraWidth = mutableStateOf(0)
        showNarrow {
            val density = LocalDensity.current
            val width = extraWidth.value
            CompositionLocalProvider(LocalDensity provides
                (if (width == 0) density else Density(density.density, 1.1f))) {
                Box((if (width == 0) Modifier else Modifier.width(width.dp))
                    .then(if (shortWindow.value) Modifier.height(640.dp) else Modifier)) {
                    route.RouteContent()
                }
            }
        }
        narrowScale("comparison-condition-81")
        capture("p07_narrow_first")
        for ((kind, ids) in listOf("signed" to listOf(81, 82, 83), "absolute" to listOf(8, 9))) {
            // A row below the window's fold has an empty box in the root (session_e_r2): each is brought into view first.
            rule.onNodeWithTag("comparison-$kind", true).performScrollTo()
            rule.waitForIdle()
            val card = box("comparison-$kind")
            near("premise: $kind card in the 360 dp window", card.width, 360f - 2 * RateLayoutMetrics.Compact.horizontalPadding.value)
            val ends = ids.map { id ->
                rule.onNodeWithTag("comparison-row-$id", true).performScrollTo()
                rule.waitForIdle()
                whole("row $id: condition", "comparison-condition-$id")
                whole("row $id: pair", "comparison-edit-$id")
                val condition = box("comparison-condition-$id")
                // S10-43: at least iOS's 12 dp between the condition and the switch's frame.
                assertTrue("row $id: the condition ends 12 dp before the switch",
                    dp(switchFrameLeft("comparison-toggle-$id") - condition.right) >= 12f - 0.5f)
                val pairTexts = rule.onAllNodes(hasAnyAncestor(hasTestTag("comparison-edit-$id")) and hasText("", substring = true) and
                    !hasAnyAncestor(hasTestTag("comparison-condition-$id")), true).fetchSemanticsNodes()
                    .sortedBy { it.boundsInRoot.top }
                for (node in pairTexts) assertTrue("row $id: the pair's column ends before the condition",
                    node.boundsInRoot.right <= condition.left + 1f)
                val layouts = pairTexts.map { layoutOf(it) }
                val texts = layouts.map { it.layoutInput.text.text }
                assertEquals("row $id: the note under the pair $texts", "1분마다", texts.last())
                val lines = texts.dropLast(1)
                assertTrue("row $id: the pair on one line or broken once $lines", lines.size in 1..2)
                assertEquals("row $id: the whole pair, in order", pairs.getValue(id), lines.joinToString(""))
                if (lines.size == 2) {
                    assertTrue("row $id: broken at its sign $lines",
                        if (kind == "signed") lines[0].endsWith("-") else lines[1].startsWith("↔"))
                    for (layout in layouts.dropLast(1)) assertEquals("row $id: both lines at the floor size",
                        15f * RateFigureFit.MIN_SCALE, layout.layoutInput.style.fontSize.value, 1e-3f)
                }
                lineCounts[id] = lines.size
                condition.right
            }
            for (end in ends.drop(1)) near("$kind: the conditions end on one edge", end - ends[0], 0f)
        }
        assertEquals("a short pair stays one line; the longest pairs break (rows 81, 83, 9)", listOf(1, 2, 2),
            listOf(lineCounts[81], lineCounts[83], lineCounts[9]))
        captureAround("p07_narrow", "comparison-row-9")
        rule.runOnIdle { shortWindow.value = true }
        rule.waitForIdle()
        rule.onNodeWithTag("comparison-row-9", true).performScrollTo()
        rule.waitForIdle()
        narrowScale("comparison-condition-9")
        whole("short compact row 9: condition", "comparison-condition-9")
        whole("short compact row 9: pair", "comparison-edit-9")
        assertTrue("short compact row 9: 12 dp before the switch",
            dp(switchFrameLeft("comparison-toggle-9") - box("comparison-condition-9").right) >= 11.5f)

        fun checkTallRow(id: Int, width: Int, scale: Float) {
            val tag = "comparison-row-$id"
            val outer = checkedHeight(hasTestTag(tag), oneLine = false, scale = scale)
            near("$tag: window width", box(tag).width,
                width.toFloat() - 2 * RateLayoutMetrics.Compact.horizontalPadding.value)
            val edit = checkedHeight(hasTestTag("comparison-edit-$id"), oneLine = false, scale = scale)
            assertTrue("$tag: edit target", edit >= 47.5f)
            assertEquals("$tag: natural height at $width dp and $scale",
                maxOf(48f, edit) + 2 * RateLayoutMetrics.Compact.alertRowVerticalPadding.value, outer, 1f)
            assertEquals("$tag: the repeat note remains", 1,
                rule.onAllNodes(hasAnyAncestor(hasTestTag(tag)) and hasText("1분마다"), true)
                    .fetchSemanticsNodes().size)
        }
        for (id in listOf(83, 9)) checkTallRow(id, 360, 1.15f)
        for (width in listOf(360, 320)) {
            rule.runOnIdle { extraWidth.value = width }
            rule.waitForIdle()
            for (id in listOf(83, 9)) checkTallRow(id, width, 1.1f)
        }
    }

    @Test fun p08_theTetherHistoryButtonSitsInTheHeaderAndStaysWhenFolded() {
        route.sources.settings.value = SourceAlertSettingsState(AlertLoadPhase.Ready, listOf(tetherRow(1, "upbit")), route.a1)
        show()
        fun inHeader(label: String) {
            assertEquals("$label: one tether history button", 1, count(SourceHistoryTags.ENTRY))
            val card = box(SourceAlertSectionTags.ROOT)
            val entry = box(SourceHistoryTags.ENTRY)
            val refresh = box(SourceAlertSectionTags.REFRESH)
            assertTrue("$label: the button ($entry) is inside the card ($card)", entry.left >= card.left - 0.5f &&
                entry.right <= card.right + 0.5f && entry.top >= card.top - 0.5f && entry.bottom <= card.bottom + 0.5f)
            near("$label: the button is on the header line", entry.center.y - refresh.center.y, 0f)
            assertTrue("$label: the button ($entry) is left of refresh ($refresh)", entry.right <= refresh.left + 0.5f)
            near("$label: the badge, then the button", entry.left - box(SourceAlertSectionTags.ACTIVE_COUNT).right, 8f)
            near("$label: the button's width", entry.width, 32f, 0.5f)
            near("$label: the button's height", entry.height, 32f, 0.5f)
        }
        assertEquals("open: one row", 1, count(SourceAlertSectionTags.ROW))
        inHeader("open")
        capture("p08_open")
        // The whole header line folds the card now; a tap on its refresh stays with refresh, and the card stays open.
        val manuals = route.sources.manuals.get()
        rule.onNodeWithTag(SourceAlertSectionTags.REFRESH, true).performClick()
        rule.waitUntil(5_000) { route.sources.manuals.get() == manuals + 1 }
        rule.waitForIdle()
        assertEquals("a tap on refresh leaves the card open", 1, count(SourceAlertSectionTags.ROW))
        rule.onNodeWithTag(SourceAlertSectionTags.TOGGLE_EXPANDED, true).performClick()
        rule.waitForIdle()
        assertEquals("folded: no row", 0, count(SourceAlertSectionTags.ROW))
        inHeader("folded")
        capture("p08_folded")
        rule.onNodeWithTag(SourceAlertSectionTags.TOGGLE_EXPANDED, true).performClick()
        rule.waitForIdle()
        assertEquals("open again: one row", 1, count(SourceAlertSectionTags.ROW))
        inHeader("open again")
    }

    /**
     * The free sheets' titles less their preview suffix, one line centred on the sheet between 취소 and 저장 (the free bar
     * centres it on the sheet; here two text buttons of one width keep it there). Each title is read exactly, on one line and
     * whole; session g runs this in a 360 dp window at 1.15× too, so the phone-width premise is skipped.
     */
    @Test fun p09_theAddSheetsCentreTheirTitles() {
        // The add takes a click only once the remembered exchange settled (S8-5b), as SourceAlertSectionRouteTest T05 sets it,
        // and opens its sheet only through a permission environment (null, this harness's default, is inert).
        route.sources.selection.value = SourceSelectionSnapshot.Ready(route.a1, 1, null)
        route.sources.settings.value = SourceAlertSettingsState(AlertLoadPhase.Ready, emptyList(), route.a1)
        show(notificationsOn(), phone = false)
        rule.onNodeWithTag(SourceAlertSectionTags.ADD_BUTTON, true).performClick()
        rule.waitUntil(5_000) { count(SourceAlertEditorSheetTags.TITLE) == 1 }
        assertEquals("테더 알림 추가", rule.onNodeWithTag(SourceAlertEditorSheetTags.TITLE, true).fetchSemanticsNode()
            .config[androidx.compose.ui.semantics.SemanticsProperties.Text].single().text)
        val tether = isRoot() and hasAnyDescendant(hasTestTag(SourceAlertEditorSheetTags.TITLE))
        centred("tether sheet title", "테더 알림 추가", rule.onNode(tether, true).fetchSemanticsNode().boundsInRoot,
            hasTestTag(SourceAlertEditorSheetTags.TITLE))
        captureScreen("p09_tether_sheet")
        rule.onNodeWithTag(SourceAlertEditorSheetTags.CANCEL, true).performClick()
        rule.waitUntil(5_000) { count(SourceAlertEditorSheetTags.TITLE) == 0 }
        rule.onNodeWithTag("comparison-signed-add", true).performScrollTo().performClick()
        rule.waitUntil(5_000) { count("comparison-title") == 1 }
        val sheet = isRoot() and hasAnyDescendant(hasTestTag("comparison-title"))
        // The card's add button reads "김프 알림 추가" too; the title is the sheet's own node.
        centred("kimchi sheet title", "김프 알림 추가", rule.onNode(sheet, true).fetchSemanticsNode().boundsInRoot,
            hasTestTag("comparison-title"))
        captureScreen("p09_kimchi_sheet")
        rule.onNode(hasText("취소") and hasAnyAncestor(hasTestTag("comparison-editor")), true).performClick()
        rule.waitUntil(5_000) { count("comparison-title") == 0 }
        rule.onNodeWithTag("comparison-absolute-add", true).performScrollTo().performClick()
        rule.waitUntil(5_000) { count("comparison-title") == 1 }
        centred("comparison sheet title", "비교 알림 추가", rule.onNode(sheet, true).fetchSemanticsNode().boundsInRoot,
            hasTestTag("comparison-title"))
        captureScreen("p09_comparison_sheet")
    }

    /**
     * Not asserted: the free tether page's four cards, unfolded, in the free page's own frame (20dp sides, 16dp gap, 12dp top),
     * captured for a person to set beside the paid cards (P01, P06, P10).
     */
    @Test fun p11_theFreeCardsForComparison() {
        rule.setContent {
            FXiTheme {
                Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp).padding(top = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp)) {
                    FreeBankAlertPreviewSection(expanded = true, onToggle = {}, onOpen = {})
                    FreeSourceAlertPreviewSection(expanded = true, onToggle = {}, onOpen = {})
                    FreeComparisonAlertPreviewSection(FreeTab.TETHER, COMPARISON_PREVIEW_SIGNED, true, {}, {})
                    FreeComparisonAlertPreviewSection(FreeTab.TETHER, COMPARISON_PREVIEW_ABSOLUTE, true, {}, {}, Modifier.testTag("free-last"))
                }
            }
        }
        captureAround("p11_free_cards", "free-last")
    }

    /** P07's window for the tether rows: the widest exchange name, the widest usual threshold, a note under a name. */
    @Test fun p12_aNarrowWindowWithLargerTextKeepsEveryTetherConditionWhole() {
        val rows = listOf(tetherRow(1, "korbit").copy(threshold = 2210.0),
            tetherRow(2, "upbit", enabled = false).copy(condition = AlertCondition.BELOW, threshold = 999.0, repeatIntervalSec = 300),
            tetherRow(3, "bithumb").copy(triggered = true))
        route.sources.settings.value = SourceAlertSettingsState(AlertLoadPhase.Ready, rows, route.a1)
        showNarrow { route.RouteContent() }
        narrowScale(SourceAlertSectionTags.rowOpen(1))
        assertEquals("premise: three tether rows", 3, count(SourceAlertSectionTags.ROW))
        near("premise: the tether card in the 360 dp window", box(SourceAlertSectionTags.ROOT).width,
            360f - 2 * RateLayoutMetrics.Compact.horizontalPadding.value)
        val ends = rows.map { row -> narrowRow("tether row ${row.id}", SourceAlertSectionTags.rowOpen(row.id),
            SourceAlertSectionTags.toggle(row.id), row.condition.displayText) }
        for (end in ends.drop(1)) near("tether: the conditions end on one edge", end - ends[0], 0f)
        rule.onNodeWithTag(SourceAlertSectionTags.ROOT, true).performScrollTo()
        capture("p12_tether_narrow")
    }

    /** P07's window for the bank rows (dollar tab): the widest usual threshold, a repeat note and a sent note. */
    @Test fun p13_aNarrowWindowWithLargerTextKeepsEveryBankConditionWhole() {
        val rows = listOf(bankSetting(1).copy(threshold = 2212.5), bankSetting(2, enabled = false, repeat = 300).copy(threshold = 999.0),
            bankSetting(3).copy(triggered = true))
        showNarrow {
            Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = RateLayoutMetrics.Compact.horizontalPadding)) {
                AlertSection(currency = SupportedCurrency.USD_KRW,
                    state = BankAlertSectionState(BankAlertSectionState.Content.Rows(rows), 2, false, true), onRetry = {},
                    onRefresh = {}, actionIdentity = null, onToggle = { _, _ -> }, onDelete = {}, notificationsBlocked = false,
                    onEnableNotifications = {}, addAvailability = BankAlertAddAvailability.Available(27), onAdd = {}, onEdit = {})
            }
        }
        narrowScale(BankAlertSectionTags.rowOpen(1))
        near("premise: the bank card in the 360 dp window", box(BankAlertSectionTags.ROOT).width,
            360f - 2 * RateLayoutMetrics.Compact.horizontalPadding.value)
        val ends = rows.map { row -> narrowRow("bank row ${row.id}", BankAlertSectionTags.rowOpen(row.id),
            BankAlertSectionTags.toggle(row.id), row.condition.displayText) }
        for (end in ends.drop(1)) near("bank: the conditions end on one edge", end - ends[0], 0f)
        capture("p13_bank_narrow")
    }

    /**
     * S10-44 (the user, 12-22: the tether tab's alert rows stood taller than the dollar tab's). The paid tether, kimchi and
     * comparison rows take the bank row's vertical rule — the metrics' row padding outside, the switch's 48 dp frame the floor
     * inside — so a row with the same lines is the bank row's height, while their edit area keeps a 48 dp minimum of its own
     * within that floor. One window: the bank list, then the tether tab's three lists, each with a plain row and a row with a
     * one-line note under its name; heights are the rows' laid-out sizes, each row brought into view first. [narrow] is P07's
     * window.
     */
    private fun rowsShareTheBankHeight(narrow: Boolean) {
        val tether = listOf(tetherRow(1, "upbit"), tetherRow(2, "bithumb").copy(repeatIntervalSec = 300))
        route.sources.settings.value = SourceAlertSettingsState(AlertLoadPhase.Ready, tether, route.a1)
        val signed = route.row(81, "tether", "signed")
        val absolute = route.row(8, "tether")
        route.factory = CountingComparisonSource(route.ready(listOf(signed.copy(repeatIntervalSec = null),
            signed.copy(id = 84, threshold = 5.5), absolute.copy(repeatIntervalSec = null), absolute.copy(id = 7, threshold = 5.5))))
        val bankRows = listOf(bankSetting(1), bankSetting(2, repeat = 300))
        val bank = mutableStateOf(true)
        val metrics = if (narrow) RateLayoutMetrics.Compact else phone
        val content: @Composable () -> Unit = {
            if (bank.value) Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = metrics.horizontalPadding)) {
                AlertSection(currency = SupportedCurrency.USD_KRW,
                    state = BankAlertSectionState(BankAlertSectionState.Content.Rows(bankRows), 2, false, true), onRetry = {},
                    onRefresh = {}, actionIdentity = null, onToggle = { _, _ -> }, onDelete = {}, notificationsBlocked = false,
                    onEnableNotifications = {}, addAvailability = BankAlertAddAvailability.Available(28), onAdd = {}, onEdit = {})
            } else route.RouteContent()
        }
        if (narrow) showNarrow(content) else {
            rule.setContent { FXiTheme { content() } }
            rule.waitForIdle()
            phoneWindow()
        }
        val which = if (narrow) "narrow" else "phone"
        fun height(matcher: SemanticsMatcher): Float =
            checkedHeight(matcher, oneLine = true, scale = if (narrow) 1.15f else null)
        fun texts(scope: String, text: String = "") = rule.onAllNodes(hasAnyAncestor(hasTestTag(scope)) and
            hasText(text, substring = true), true).fetchSemanticsNodes().size

        if (narrow) narrowScale(BankAlertSectionTags.rowOpen(1))
        val plain = height(hasTestTag(BankAlertSectionTags.row(1)))
        val noted = height(hasTestTag(BankAlertSectionTags.row(2)))
        assertEquals("premise: the bank's second row alone has its note", listOf(0, 1),
            listOf(texts(BankAlertSectionTags.row(1), "5분마다"), texts(BankAlertSectionTags.row(2), "5분마다")))
        if (!narrow) assertEquals("$which: the bank row is the switch's 48 dp frame and the row padding",
            48f + 2 * phone.alertRowVerticalPadding.value, plain, 1f)
        capture("p14_${which}_bank")

        rule.runOnIdle { bank.value = false }
        rule.waitForIdle()
        if (narrow) narrowScale(SourceAlertSectionTags.rowOpen(1))
        fun tetherRowOf(id: Int) =
            hasTestTag(SourceAlertSectionTags.ROW) and hasAnyDescendant(hasTestTag(SourceAlertSectionTags.rowOpen(id)))
        val rows = listOf(
            Triple("tether", tetherRowOf(1), tetherRowOf(2)),
            Triple("kimchi", hasTestTag("comparison-row-81"), hasTestTag("comparison-row-84")),
            Triple("comparison", hasTestTag("comparison-row-8"), hasTestTag("comparison-row-7")))
        for ((kind, plainRow, notedRow) in rows) {
            assertEquals("$which: a plain $kind row is the bank row's height", plain, height(plainRow), 1f)
            assertEquals("$which: a $kind row with its note is the bank row's height", noted, height(notedRow), 1f)
        }
        assertEquals("premise: the tether's second row alone has its note", listOf(0, 1),
            listOf(texts(SourceAlertSectionTags.rowOpen(1), "5분마다"), texts(SourceAlertSectionTags.rowOpen(2), "5분마다")))
        assertEquals("premise: only the second kimchi and comparison rows have the repeat note", listOf(0, 1, 0, 1),
            listOf(81, 84, 8, 7).map { id -> texts("comparison-edit-$id", "1분마다") })
        // The pair on one line, and a note under it only in the second row of each list (the condition's texts left out).
        assertEquals("premise: the pairs on one line, a note under the second", listOf(1, 2, 1, 2),
            listOf(81, 84, 8, 7).map { id -> rule.onAllNodes(hasAnyAncestor(hasTestTag("comparison-edit-$id")) and
                hasText("", substring = true) and !hasAnyAncestor(hasTestTag("comparison-condition-$id")), true)
                .fetchSemanticsNodes().size })
        for (edit in listOf(SourceAlertSectionTags.rowOpen(1), SourceAlertSectionTags.rowOpen(2), "comparison-edit-81",
                "comparison-edit-84", "comparison-edit-8", "comparison-edit-7"))
            assertTrue("$which: the edit area $edit keeps 48 dp", height(hasTestTag(edit)) >= 47.5f)
        captureAround("p14_${which}_paid", "comparison-row-7")
    }

    /** S10-44 in the phone window: the bank row is the switch's frame and its padding, and every paid row matches it. */
    @Test fun p14_thePaidAlertRowsShareTheBankRowHeight() = rowsShareTheBankHeight(narrow = false)

    /** S10-44 in P07's window: at 1.15× text a row with a note stands taller, by the same for every list. */
    @Test fun p15_aNarrowWindowWithLargerTextKeepsTheBankRowHeight() = rowsShareTheBankHeight(narrow = true)

    private fun checkedHeight(matcher: SemanticsMatcher, oneLine: Boolean, scale: Float?): Float {
        val interaction = rule.onNode(matcher, true)
        interaction.performScrollTo()
        rule.waitForIdle()
        val row = interaction.fetchSemanticsNode()
        val room = row.boundsInRoot
        assertTrue("$matcher: the full height is visible", room.height >= row.size.height - 1f)
        val texts = rule.onAllNodes(hasAnyAncestor(matcher) and hasText("", substring = true), true)
            .fetchSemanticsNodes()
        assertTrue("$matcher: texts found", texts.isNotEmpty())
        for (node in texts) {
            val layout = layoutOf(node)
            val bounds = node.boundsInRoot
            val label = "$matcher: '${layout.layoutInput.text}'"
            if (scale != null) assertEquals("$label scale", scale, layout.layoutInput.density.fontScale, 1e-4f)
            if (oneLine) {
                assertEquals("$label lines", 1, layout.lineCount)
                assertTrue("$label fits vertically", !layout.didOverflowHeight)
            }
            assertTrue("$label stays vertically inside $room",
                bounds.top >= room.top - 1f && bounds.bottom <= room.bottom + 1f &&
                    bounds.height >= node.size.height - 1f && node.size.height >= layout.size.height - 1)
        }
        return dp(row.size.height.toFloat())
    }

    private fun bankSetting(id: Int, enabled: Boolean = true, repeat: Int? = null): AlertSetting {
        val at = Instant.fromEpochSeconds(1_793_000_000L - id)
        return AlertSetting(id = id, userId = "uid-parity", bank = if (id % 2 == 0) "kb" else "hana",
            currency = SupportedCurrency.USD_KRW.code, condition = if (id % 2 == 0) AlertCondition.BELOW else AlertCondition.ABOVE,
            threshold = 1380.5 + id, isEnabled = enabled, triggered = false, createdAt = at, updatedAt = at, triggeredAt = null,
            repeatIntervalSec = repeat)
    }

    /** The bank card (dollar tab): the empty body, the prompt and the banner in the free frame, inside the page inset. */
    @Test fun p10_theBankCardTakesTheFreeFrame() {
        val state = mutableStateOf(BankAlertSectionState(BankAlertSectionState.Content.Empty, 0, false, true))
        val blocked = mutableStateOf(false)
        rule.setContent {
            FXiTheme {
                Box(Modifier.padding(horizontal = page.dp)) {
                    AlertSection(currency = SupportedCurrency.USD_KRW, state = state.value, onRetry = {}, onRefresh = {},
                        actionIdentity = null, onToggle = { _, _ -> }, onDelete = {}, notificationsBlocked = blocked.value,
                        onEnableNotifications = {}, addAvailability = BankAlertAddAvailability.Available(28), onAdd = {}, onEdit = {})
                }
            }
        }
        rule.waitForIdle()
        phoneWindow()
        var card = box(BankAlertSectionTags.ROOT)
        val add = box(BankAlertSectionTags.ADD_BUTTON)
        near("bank: add button's left edge", add.left - card.left, inset)
        near("bank: add button's right edge", card.right - add.right, inset)
        centred("bank: the empty line", "설정된 알림이 없습니다", card)
        near("bank: fold button's right edge", card.right - box(BankAlertSectionTags.TOGGLE_EXPANDED).right, inset)
        capture("p10_bank_empty")

        rule.runOnIdle { blocked.value = true }
        rule.waitForIdle()
        card = box(BankAlertSectionTags.ROOT)
        val button = box(BankAlertSectionTags.NOTIFY_PROMPT_BUTTON)
        near("bank: prompt button's left edge", button.left - card.left, inset)
        near("bank: prompt button's right edge", card.right - button.right, inset)
        centred("bank: the prompt", "알림 권한이 필요합니다", card)
        centred("bank: the prompt's second line", "원하는 환율에 도달하면", card)
        capture("p10_bank_prompt")

        val rows = listOf(bankSetting(1), bankSetting(2, enabled = false, repeat = 300), bankSetting(3))
        rule.runOnIdle { state.value = BankAlertSectionState(BankAlertSectionState.Content.Rows(rows), 2, false, true) }
        rule.waitForIdle()
        card = box(BankAlertSectionTags.ROOT)
        val banner = box(BankAlertSectionTags.NOTIFY_BANNER)
        near("bank: the banner box's left edge", banner.left - card.left, inset)
        near("bank: the banner box's right edge", card.right - banner.right, inset)
        capture("p10_bank_banner")

        rule.runOnIdle { blocked.value = false }
        rule.waitForIdle()
        capture("p10_bank_rows")
    }
}
