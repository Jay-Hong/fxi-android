package com.jay.fxi

import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.int
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull

/**
 * Exactly approved production changes from outside S6, on top of the frozen S6 source boundary (user decision
 * `R4c/S7/user_decision_s6freeze_A.r1.md`, design `s6freeze.codex.r1.md` §4).
 *
 * The S6 freeze tests keep their frozen inventory, BASELINE and S64b delta. Their meaning becomes "the original history plus the
 * exact bytes approved here": only an actual file whose hash equals its approved final hash is projected back to the history,
 * anything else stays visible to the same checks. KRX reference, caller and OFF scans keep reading the actual sources.
 *
 * The manifest's bytes are pinned by [APPROVED_SHA256]; changing the manifest, this pin, [NO_KRX_REVIEWED] or the forbidden
 * scope is a critical change (Claude·Codex exact-state agreement; S6 meaning or scope widening goes to the user).
 */
internal object PostS6ApprovedDelta {
    const val RESOURCE = "krx/post_s6/approved_delta.json"
    const val APPROVED_SHA256 = "ef268b52a3053674e3a0ff46e323ec9f2659985f3160b902de33eab2030c0c16"
    private const val BASE = S6Krx3bOffWiringContractTest.BASE
    private const val INVENTORY_SHA256 = "ee6b718c9ebc41f1e70a800bfb15d6073a66ef07041a2ba19b71e8a7a19d972f"
    private const val S64B_DELTA_SHA256 = "6a15c386a7c8220691c417e6e1f183d52614adb43b0dcd26ceb1bf712c61d536"
    private val HEX64 = Regex("^[0-9a-f]{64}$")
    private val HEX40 = Regex("^[0-9a-f]{40}$")

    /**
     * S10-37 predecessors at [S1037_PARENT] (the S10-36 commit), comment-free text with no KRX reference:
     * - fa5baa1e… ui/alert/SourceAlertDraftRules.kt (its last link), no KRX references.
     * - 5a607829… ui/alert/SourceAlertEditor.kt (its last link), no KRX references.
     * - 6f773e07… ui/alert/SourceAlertEditorSheet.kt (its last link), no KRX references.
     * - 8aaf8de8… ui/alert/SourceAlertFields.kt (its last link), no KRX references.
     * - 5eb61a0f… ui/alert/SourceHistoryStateHolder.kt (its last link), no KRX references.
     * S10-38 predecessors at [S1038_PARENT] (the S10-37 commit), comment-free text with no KRX reference:
     * - c1b861da… data/alerts/BankAlertSettingsOwner.kt (its last link), no KRX references.
     * - 84ef50ac… data/alerts/ComparisonAlertSettingsOwner.kt (its last link), no KRX references.
     * S10-39 predecessors at [S1039_PARENT] (the S10-38 commit), comment-free text with no KRX reference:
     * - 36f0f922… data/alerts/ComparisonAlertRowPolicy.kt (its last link), no KRX references.
     * - 80ac49d0… ui/alert/ComparisonAlertDraftRules.kt (its last link), no KRX references.
     * - 291c5eb4… ui/alert/ComparisonAlertEditorSheet.kt (its last link), no KRX references.
     * - 326349b5… ui/alert/ComparisonSourceGrid.kt (its last link), no KRX references.
     * S10-40 predecessors at [S1040_PARENT] (test-only, over the S10-39 commit), comment-free text with no KRX reference:
     * - ed11e268… ui/alert/AlertSection.kt (its last link), no KRX references.
     * - 8f5065fb… ui/alert/BankAlertSection.kt (its last link), no KRX references.
     * - 9a363edc… ui/alert/BankHistoryEntry.kt (its last link), no KRX references.
     * - e23572fe… ui/alert/ComparisonAlertEditorSheet.kt (its last link), no KRX references.
     * - 99ec6c97… ui/alert/SourceAlertEditorSheet.kt (its last link), no KRX references.
     * S10-43 predecessors at [S1043_PARENT] (the S10-42 commit), comment-free text with no KRX reference:
     * - 60ac4d80… ui/alert/AlertSection.kt (its last link), no KRX references.
     * - 5391a4a0… ui/alert/BankHistorySheet.kt (its last link), no KRX references.
     * S10-35 predecessors at [S1035_PARENT] (the S10-34 commit), comment-free text with no KRX reference:
     * - 13057667… ui/premium/PremiumTopicUiState.kt (its last link), KRX only in comments.
     * - 0f87933e… ui/premium/view/PremiumTopicRoute.kt (its last link), no KRX references.
     * S10-34 predecessors at [S1034_PARENT] (main after the PR #17 merge), comment-free text with no KRX reference:
     * - b006eb6a… ui/alert/BankAlertEditorFields.kt (its last link), no KRX references.
     * - 042a5c9c… ui/alert/SourceAlertFields.kt (its last link), no KRX references.
     * - d1aaaf7d… ui/alert/ThresholdStep.kt (its last link), no KRX references.
     * S10-32 predecessors at [S1032_PARENT] (main after the PR #16 merge), comment-free text with no KRX reference:
     * - 2fe249a1… ui/alert/BankAlertEditorFields.kt (its last link), no KRX references.
     * - f2f5234d… ui/alert/SourceAlertFields.kt (its last link), no KRX references.
     * S10-31 predecessors at [S1031_PARENT] (main after the PR #15 merge), comment-free text with no KRX reference:
     * - b6e57dc5… ui/alert/BankAlertEditorFields.kt (its last link), no KRX references.
     * - f40709c8… ui/alert/ComparisonAlertDraftRules.kt (its last link), no KRX references.
     * - ee3c7aef… ui/alert/ComparisonAlertEditor.kt (its last link), no KRX references.
     * - db8809cb… ui/alert/ComparisonAlertEditorSheet.kt (its last link), no KRX references.
     * - 7d8c2907… ui/alert/ComparisonAlertSection.kt (its last link), no KRX references.
     * - b5fba2ed… ui/alert/SourceAlertFields.kt (its last link), no KRX references.
     * - a240371d… ui/alert/ThresholdStep.kt (its last link), no KRX references.
     * - 021037d2… ui/components/SubscribeCTA.kt (its last link), no KRX references.
     * - 37c606cc… ui/free/FreeBankAlertPreviewSheet.kt (its last link), no KRX references.
     * - 5e584d92… ui/free/FreeComparisonAlertPreviewSheet.kt (its last link), no KRX references.
     * - 372fa21e… ui/free/FreeNewsTab.kt (its last link), no KRX references.
     * - b454aedc… ui/free/FreeSourceAlertPreviewSheet.kt (its last link), no KRX references.
     * - 639b5b2d… ui/premium/view/PremiumTopicRoute.kt (its last link), no KRX references.
     * - 550caa6c… ui/screen/NewsTabContent.kt (its last link), no KRX references.
     * - d331879b… ui/theme/Theme.kt (the S64b product base; this unit is its first change), no KRX references.
     * - 80549366… ui/viewmodel/NewsViewModel.kt (its last link), no KRX references.
     * S10-30 predecessors at [S1030_PARENT] (main after the PR #14 merge), comment-free text with no KRX reference:
     * - ce32b452… domain/model/RateRowRoster.kt (the S64b product base; this unit is its first change), no KRX references.
     * - 21123c98… ui/alert/SourceAlertFields.kt (its last link), no KRX references.
     * - 296eea13… ui/free/FreeSnapshotRoute.kt (its last link), no KRX references.
     * - 13efd780… ui/free/FreeSnapshotScreen.kt (its last link), no KRX references.
     * - 9d007d3c… ui/free/FreeSnapshotUiState.kt (its last link), KRX only in comments.
     * - dd687cb0… ui/free/FreeSnapshotViewModel.kt (its last link), no KRX references.
     * - 79e4bdfb… ui/premium/PremiumTopicConsumer.kt (its last link), no KRX references.
     * - f86730a1… ui/premium/PremiumTopicPresenter.kt (its last link), no KRX references.
     * - c262599a… ui/premium/view/PremiumTopicRoute.kt (its last link), no KRX references.
     * - 905a200d… ui/premium/view/PremiumTopicScreen.kt (its last link), no KRX references.
     * - 99438178… ui/rates/RateRowSources.kt (the S64b product base; this unit is its first change), no KRX references.
     * - a26df17d… ui/rates/view/RateRowCustomizeSheet.kt (its last link), no KRX references.
     * - 71a7004a… ui/settings/SettingsScreen.kt (its last link), no KRX references.
     * S10-29 predecessors at [S1029_PARENT] (main after the PR #13 merge), comment-free text with no KRX reference:
     * - d4d936a5… ui/alert/ComparisonAlertEditorSheet.kt (its last link), no KRX references.
     * - 9df3b28d… ui/components/OneLineFitText.kt (its last link), no KRX references.
     * - b02f26a3… ui/components/SubscribeCTA.kt (its last link), no KRX references.
     * - 7a9945fd… ui/free/FreeBankAlertPreviewSection.kt (its last link), no KRX references.
     * - 27424182… ui/free/FreeBankAlertPreviewSheet.kt (its last link), no KRX references.
     * - 42c1d410… ui/free/FreeComparisonAlertPreviewSection.kt (its last link), no KRX references.
     * - 4ead13bd… ui/free/FreeComparisonAlertPreviewSheet.kt (its last link), no KRX references.
     * - a1761887… ui/free/FreeSourceAlertPreviewSection.kt (its last link), no KRX references.
     * - d9665475… ui/free/FreeSourceAlertPreviewSheet.kt (its last link), no KRX references.
     * S10-28 predecessors at [S1028_PARENT] (main after the PR #12 merge), comment-free text with no KRX reference:
     * - edb9e67e… domain/model/Exchange.kt (its last link), no KRX references.
     * - 9233a744… ui/alert/SourceAlertSection.kt (its last link), no KRX references.
     * - 6b5663ed… ui/free/FreeSnapshotScreen.kt (its last link), no KRX references.
     * - 6d17b704… ui/graph/GraphSeriesStyle.kt (the S64b product base; this unit is its first change), no KRX references.
     * - ae95c959… ui/graph/GraphToggleRow.kt (its last link), no KRX references.
     * - 7a23c201… ui/premium/graph/GraphV2ToggleHeader.kt (its last link), no KRX references.
     * - b2186e6c… ui/rates/view/RateBarRow.kt (its last link), no KRX references.
     * S10-27 predecessors at [S1027_PARENT] (main after the PR #11 merge), comment-free text with no KRX reference:
     * - d40039c1… ui/components/PeriodTabBar.kt (its last link), no KRX references.
     * - f539935d… ui/free/FreeSnapshotScreen.kt (its last link), no KRX references.
     * - 3615ad25… ui/graph/GraphToggleRow.kt (its last link), no KRX references.
     * - 0fa8be18… ui/premium/view/PremiumTopicScreen.kt (its last link), no KRX references.
     * - 2cd0304a… ui/rates/view/RateBarRow.kt (its last link), no KRX references.
     * - 00009265… ui/rates/view/RateTableHeader.kt (its last link), no KRX references.
     * - 0f2e76eb… ui/theme/RateLayoutMetrics.kt (the S64b product base; this unit is its first change), no KRX references.
     * S10-26 predecessors at [S1026_PARENT] (polish-r2 after the S10-25 commit), comment-free text with no KRX reference:
     * - b901ed65… domain/model/Exchange.kt (its last link), no KRX references.
     * - 8cb6045a… ui/alert/SourceAlertDraftRules.kt (its last link), no KRX references.
     * - 81f724fd… ui/alert/SourceAlertEditor.kt (its last link), no KRX references.
     * - 1ccce0ac… ui/alert/SourceAlertEditorSheet.kt (its last link), no KRX references.
     * - d78e0883… ui/components/SourceIcon.kt (its last link), no KRX references.
     * - 81b6490b… ui/free/FreeSourceAlertPreviewSheet.kt (its last link), no KRX references.
     * S10-25 predecessors at [S1025_PARENT] (main after the PR #10 merge), comment-free text with no KRX reference:
     * - 2a61e883… ui/alert/ComparisonAlertDraftRules.kt (its last link), no KRX references.
     * - 5b6ef95f… ui/alert/ComparisonAlertEditorSheet.kt (its last link), no KRX references.
     * - 273d1126… ui/alert/ThresholdStep.kt (its last link), no KRX references.
     * - e3aefff9… ui/free/FreeSnapshotScreen.kt (its last link), no KRX references.
     * - 53eac8a9… ui/graph/GraphToggleRow.kt (its last link), no KRX references.
     * - 7654bc0d… ui/premium/view/PremiumTopicScreen.kt (its last link), no KRX references.
     * S10-24 predecessors at [S1024_PARENT] (polish-r1 after the S10-23 commit), comment-free text with no KRX reference:
     * - 3c6bf44b… ui/settings/SettingsScreen.kt (its last link), no KRX references.
     * - 22a3e1e2… ui/subscription/PaywallScreen.kt (its last link), no KRX references.
     * S10-23 predecessors at [S1023_PARENT] (polish-r1 after the S10-22 commit), comment-free text with no KRX reference:
     * - 171e9ec8… ui/components/PeriodTabBar.kt (the S64b product base; this unit is its first change), no KRX references.
     * - 756e9bf0… ui/free/FreeSnapshotScreen.kt (its last link), no KRX references.
     * - 00469b02… ui/free/FreeSnapshotUiState.kt (its last link), KRX only in comments.
     * - 5e6b8b51… ui/free/FreeSnapshotViewModel.kt (its last link), no KRX references.
     * - 5d672178… ui/graph/GraphChart.kt (the S64b product base; this unit is its first change), no KRX references.
     * - 8a153177… ui/graph/GraphGestures.kt (the S64b product base; this unit is its first change), no KRX references.
     * - e3696c5c… ui/graph/GraphProjection.kt (the S64b product base; this unit is its first change), no KRX references.
     * - d245faf4… ui/premium/graph/GraphV2SurfaceOwner.kt (the S64b product base; this unit is its first change), no KRX references.
     * - 6344219c… ui/premium/graph/GraphV2ToggleHeader.kt (the S64b product base; this unit is its first change), no KRX references.
     * - 71fb1f43… ui/premium/graph/GraphV2UiTags.kt (the S64b product base; this unit is its first change), no KRX references.
     * - a9432e2d… ui/rates/view/RateTableHeader.kt (its last link), no KRX references.
     * S10-22 predecessors at [S1022_PARENT] (main after the PR #9 merge), comment-free text with no KRX reference:
     * - 1282d736… data/free/FreeSnapshotScheduler.kt (its last link), no KRX references.
     * - c24c3ca3… domain/model/Exchange.kt (the S64b product base; this unit is its first change), no KRX references.
     * - 84b0c31b… ui/alert/BankAlertEditor.kt (its last link), no KRX references.
     * - b48e4832… ui/alert/BankAlertEditorFields.kt (its last link), no KRX references.
     * - debcd3d6… ui/alert/ComparisonAlertEditorSheet.kt (its last link), no KRX references.
     * - e62bffea… ui/alert/ComparisonAlertHistorySheet.kt (its last link), no KRX references.
     * - b56f116b… ui/alert/ComparisonAlertSection.kt (its last link), no KRX references.
     * - bbfecea4… ui/alert/SourceAlertDraftRules.kt (its last link), no KRX references.
     * - 6d89e5a1… ui/alert/SourceAlertEditor.kt (its last link), no KRX references.
     * - 4ef62dc3… ui/alert/SourceAlertEditorSheet.kt (its last link), no KRX references.
     * - a930e7b0… ui/alert/SourceAlertSection.kt (its last link), no KRX references.
     * - 40bd6d14… ui/alert/SourceHistorySheet.kt (its last link), no KRX references.
     * - 05000f97… ui/free/FreeNewsTab.kt (its last link), no KRX references.
     * - 50837949… ui/free/FreeSnapshotRoute.kt (its last link), no KRX references.
     * - 56897ea9… ui/free/FreeSnapshotScreen.kt (its last link), no KRX references.
     * - 39c5d0fc… ui/free/FreeSnapshotUiState.kt (its last link), KRX only in comments.
     * - 7464569f… ui/free/FreeSnapshotViewModel.kt (its last link), no KRX references.
     * - 819580ef… ui/free/FreeSourceAlertPreviewSheet.kt (its last link), no KRX references.
     * - 5c23277a… ui/premium/PremiumTopicConsumer.kt (its last link), no KRX references.
     * - 68680ded… ui/premium/PremiumTopicPresenter.kt (its last link), no KRX references.
     * - 64c42457… ui/premium/PremiumTopicUiState.kt (its last link), no KRX references.
     * - 5b40e609… ui/premium/view/PremiumTopicRoute.kt (its last link), no KRX references.
     * - 1007c309… ui/premium/view/PremiumTopicScreen.kt (its last link), no KRX references.
     * - 1462b6f4… ui/premium/view/PremiumTopicTags.kt (the S64b product base; this unit is its first change), no KRX references.
     * - ab04aaf9… ui/rates/view/RateBarRow.kt (its last link), no KRX references.
     * - 64a3bd03… ui/rates/view/RateRowCustomizeSheet.kt (the S64b product base; this unit is its first change), no KRX references.
     * - ff594943… ui/screen/NewsDetailOverlay.kt (its last link), no KRX references.
     * - d5db7129… ui/screen/NewsTabContent.kt (its last link), no KRX references.
     * - 6bd706bf… ui/viewmodel/NewsViewModel.kt (the S64b product base; this unit is its first change), no KRX references.
     * S10-20 predecessors at [S1020_PARENT] (main after the PR #7 merge), with no KRX reference anywhere, comments included:
     * - 41e8a6c6… ui/rates/view/RateBarRow.kt (the S64b product base; this unit is its first change), no KRX references.
     * - e0ef94fb… ui/subscription/PaywallScreen.kt (S10-6's change), no KRX references.
     * S10-16 predecessors at [S1016_PARENT] (main after the PR #6 merge), with no KRX reference anywhere, comments included:
     * - a1777c1b… ui/free/FreeBankAlertPreviewSheet.kt (S7-E5d's addition), no KRX references.
     * - 2d5b4941… ui/free/FreeSourceAlertPreviewSheet.kt (S8-7's addition), no KRX references.
     * S10-9 L3 predecessors at [L3_PARENT] (the S10-9 L2 land), comment-free text with no KRX reference:
     * - 91665a4f… service/PushPrefsPurgeAdapter.kt, no KRX references.
     * `/ordered` activation predecessors at [ORDERED_PARENT] (the P3i-6c land), comment-free text with no KRX reference:
     * - bd2d30eb… data/remote/AuthenticatedApiService.kt, KRX only in comments.
     * - dd4758ba… data/remote/AuthenticatedHttpResponse.kt, no KRX references.
     * - b1f04816… data/repository/DeletionAdmissionRevisions.kt, no KRX references.
     * - 6d4034c8… ui/alert/BankHistoryEntry.kt, no KRX references.
     * - 847bd61e… ui/alert/ComparisonAlertHistorySession.kt, no KRX references.
     * - cd7ed112… ui/alert/SourceHistoryEntry.kt, no KRX references.
     * - 264fde2d… ui/premium/view/PremiumTopicRoute.kt, no KRX references.
     * - 9c19961a… ui/settings/SettingsScreen.kt, no KRX references.
     * - 57fce7eb… ui/settings/SettingsViewModel.kt, no KRX references.
     * P3i-6c predecessors at [P3I6C_PARENT] (the P3i-6b land), comment-free text with no KRX reference:
     * - f64c9ec8… data/local/BackupableUserIntentStore.kt, no KRX references.
     * - 02820fd4… data/local/CacheService.kt, no KRX references.
     * - 4c683bde… data/local/PurgeWriterLifetime.kt, no KRX references.
     * - 81a3dfba… service/PushNotificationManager.kt, no KRX references.
     * - 5f16cdfb… service/PushPrefsStorage.kt, no KRX references.
     * - 13a3f06d… service/PushRegistrationCoordinator.kt, no KRX references.
     * P3i-6b predecessors at [P3I6B_PARENT] (the P3i-6a land), comment-free text with no KRX reference:
     * - 96ebf019… data/local/AppGraphCacheCutover.kt, no KRX references.
     * - 58745555… data/local/BackupableUserIntentStore.kt, no KRX references.
     * - 2add4ed4… data/local/CutoverSettlement.kt, no KRX references.
     * - 213f424b… data/local/FreeTabStore.kt, no KRX references.
     * - b85b4b50… data/local/FreeVisibleSeriesStore.kt, no KRX references.
     * - b5b133eb… data/local/GraphCacheCutover.kt, no KRX references.
     * - 35e9424a… data/local/GraphCacheMigration.kt, no KRX references.
     * - a63aa30e… data/local/LastBankSelectionMigration.kt, no KRX references.
     * - b5dd999b… data/local/LastSelectedBankMemory.kt, no KRX references.
     * - 1162b465… data/local/LastSelectedSourceMemory.kt, no KRX references.
     * - 933e8fac… data/local/RatesCacheCutover.kt, no KRX references.
     * - 534ad86e… data/local/RatesCacheMigration.kt, no KRX references.
     * - ff2a71eb… data/local/RetiredStores.kt, no KRX references.
     * - 98cc89bb… data/local/RetiredStoresPurgeAdapter.kt, no KRX references.
     * - 62ac2ff6… data/local/UserIntentDataStore.kt, no KRX references.
     * - a53e5a28… service/PushIntentReconciler.kt, no KRX references.
     * - 1d8281c7… service/PushNotificationManager.kt, no KRX references.
     * - 9e157043… service/PushPrefsPurgeAdapter.kt, no KRX references.
     * - b4bb09e8… service/PushRegistrationCoordinator.kt, no KRX references.
     * - 606e9609… ui/free/FreeSnapshotViewModel.kt, no KRX references.
     * - 7fb88070… ui/premium/PremiumTopicConsumer.kt, no KRX references.
     * - 611ce928… ui/premium/graph/GraphRuntimeRetirementPort.kt, no KRX references.
     * - 5c382784… ui/premium/graph/GraphScreenHost.kt, no KRX references.
     * - ab0c6778… ui/settings/SettingsViewModel.kt, no KRX references.
     * S10-7 predecessors at [S107_PARENT] (the S10-6 land), with no KRX reference anywhere, comments included:
     * - 6a96f3e9… AuthViewModel.kt.
     * - dc307960… FreeSnapshotRoute.kt.
     * - 45df86cc… FreeSnapshotScreen.kt.
     * - 9ab5c15f… SettingsScreen.kt.
     * - 5bad97a6… SettingsViewModel.kt.
     * S10-6 predecessors at 85d7a091 (S10-3 fix; tools only since 2e7e533b), comment-free text with no KRX reference:
     * - 25d793c1… FXiApplication.kt, no KRX references.
     * - d423d71a… PushRegistrationCoordinator.kt, no KRX references.
     * - 26eba5b9… SubscriptionManager.kt, no KRX references.
     * - a84b6741… AuthViewModel.kt, no KRX references.
     * - 45598d09… SettingsViewModel.kt, no KRX references.
     * - 736a9c5d… PaywallScreen.kt, no KRX references.
     * - dd9f8543… AuthenticatedApiService.kt, KRX only in comments.
     * S10-3 predecessors at c2d0c4ed (the S10-5 commit; none of these five changed since 59e04df2):
     * - b2c10ffc… domain/model/NewsItem.kt, (S10-1 successor), no KRX references.
     * - b2964add… ui/screen/NewsTabContent.kt, (S10-1 successor), no KRX references.
     * - f5782d59… ui/screen/NewsDetailOverlay.kt, no KRX references.
     * - 7f94fd1d… ui/free/FreeNewsTab.kt, no KRX references.
     * - 167b01c0… ui/premium/view/PremiumTopicRoute.kt, no KRX references.
     * S10-5 predecessors at 59e04df2 (same bytes as b602f368; S10-2 changed tests only):
     * - 8e244f23… FXiApplication.kt, no KRX references.
     * - aea18bcb… service/PushRegistrationCoordinator.kt, no KRX references.
     * - ad52c9ee… data/free/FreeSnapshotScheduler.kt, no KRX references.
     * - 105c98c6… ui/screen/RootDestination.kt, KRX only in the comment at :38.
     * - 0eb82807… ui/screen/RootViewModel.kt, no KRX references.
     * Reviewed SHA-256 values for predecessors whose comment-free text contains no KRX reference. Each ordinary change
     * needs a reviewed predecessor. A matching CoreException supplies its own pinned predecessor.
     * - f2223839…: HEAD AuthenticatedApiService.kt, KRX only in the comment at :348 (graph catalog kdoc).
     * - e4662299…: HEAD AlertRepository.kt, KRX only in the comment at :49 (source alerts kdoc).
     * - a3ac34d8…: 05382fa9 PremiumTopicRoute.kt, no KRX at all (comments included).
     * - 159fd2a9…: 05382fa9 SettingsViewModel.kt, no KRX at all (comments included).
     * - a3021bca…: 05382fa9 PremiumTopicConsumer.kt, no KRX at all (comments included).
     * - 14c2521d…: 05382fa9 PremiumTopicScreen.kt, no KRX at all (comments included).
     * - cdf05372…: 05405265 FXiApplication.kt, no KRX at all (comments included).
     * - 4ac58a30…: 05405265 AlertRepository.kt, KRX only in the comment at :49 (source alerts kdoc).
     * - 26aab0a5…: 05405265 AuthenticatedApiService.kt, KRX only in the comment at :348 (graph catalog kdoc).
     * - d9b0bd9d…: 530b4333 BankAlertSettingsOwner.kt, no KRX at all (comments included).
     * - 3b9ef40d…: 530b4333 AlertSection.kt, no KRX at all (comments included).
     * - dcef69a2…: 530b4333 PremiumTopicRoute.kt, no KRX at all (comments included).
     * - 7376946b…: 9f30832d AuthenticatedApiService.kt, KRX only in the comment at :349 (graph catalog kdoc).
     * - 07f599cf…: 9f30832d AlertRepository.kt, KRX only in the comment at :55 (source alerts kdoc).
     * - 576aa7dd…: 9f30832d BankAlertSettingsOwner.kt, no KRX at all (comments included).
     * - 6daaff32…: 9f30832d AlertSection.kt, no KRX at all (comments included).
     * - 4a93a045…: 9f30832d BankAlertSection.kt, no KRX at all (comments included).
     * - b437782a…: e06fbb02 AlertFamilyRefresherRegistry.kt, no KRX at all (comments included).
     * - 59fae3be…: e06fbb02 BankAlertSettingsOwner.kt, no KRX at all (comments included).
     * - bc27950c…: 222c520a BankAlertSettingsOwner.kt, no KRX at all (comments included).
     * - 45207074…: a3505187 AlertFamilyRefresherRegistry.kt, no KRX at all (comments included).
     * - 9dd93c1a…: a3505187 PushNotificationManager.kt, no KRX at all (comments included).
     * - fd04c1cb…: a3505187 PushRegistrationCoordinator.kt, no KRX at all (comments included).
     * - 74515ec3…: ca543aff SettingsScreen.kt, no KRX at all (comments included).
     * - 3fc33062…: 876a3cf3 AlertSection.kt, no KRX at all (comments included).
     * - fbd22459…: 876a3cf3 BankAlertSection.kt, no KRX at all (comments included).
     * - f0c690fd…: 668d073f AlertAddSheet.kt, no KRX at all (comments included).
     * - a98630aa…: 963835d6 AlertSection.kt, no KRX at all (comments included).
     * - 2ae1df82…: 963835d6 BankAlertSection.kt, no KRX at all (comments included).
     * - aa27fd5f…: 963835d6 PremiumTopicPresenter.kt, no KRX at all (comments included).
     * - 911158ec…: 963835d6 PremiumTopicUiState.kt, no KRX at all (comments included).
     * - a176ee43…: 963835d6 PremiumTopicRoute.kt, no KRX at all (comments included).
     * - cd4d21e4…: dc0a7db1 AlertRepository.kt, KRX only in the comment at :55 (source alerts kdoc).
     * - f20ce55c…: dc0a7db1 AuthenticatedApiService.kt, KRX only in the comment at :349 (graph catalog kdoc).
     * - fe174421…: a142ca22 AlertFamilyRefresherRegistry.kt, no KRX at all (comments included).
     * - 74779507…: b8b191e5 AlertFamilyRefresherRegistry.kt, no KRX at all (comments included).
     * - 463c69c3…: b8b191e5 PremiumTopicRoute.kt, no KRX at all (comments included).
     * - 152a7723…: d87bbd55 PremiumTopicRoute.kt, no KRX at all (comments included).
     * - 747f0bd7…: 34763f87 SourceAlertSettingsOwner.kt (S8-3's addition), no KRX at all (comments included).
     * - 88f046bd…: 34763f87 SourceAlertRowPolicy.kt (S8-3's addition), no KRX at all (comments included).
     * - b2f1c2fa…: 889dde0b SourceAlertSection.kt (S8-4a's addition), no KRX at all (comments included).
     * - c310135e…: 889dde0b PremiumTopicRoute.kt (S8-4b's change), no KRX at all (comments included).
     * - 3d85219d…: 889dde0b PremiumTopicScreen.kt (S7-c's change), no KRX at all (comments included).
     * - b3812b74…: 889dde0b PremiumTopicPresenter.kt (S7-E5b3b's change), no KRX at all (comments included).
     * - 2e51b6b7…: 707c3c4e BankAlertSettingsOwner.kt (S7-E5b4b's change), no KRX at all (comments included).
     * - dc822aa9…: 6d85e9ec AlertFamilyRefresherRegistry.kt (S8-4a's change), no KRX at all (comments included).
     * - 41466b59…: 6d85e9ec SourceAlertSettingsOwner.kt (S8-5a's change), no KRX at all (comments included).
     * - 73c7ec4b…: 478c0e4b AlertRepository.kt, KRX only in the comment at :56 (source alerts kdoc).
     * - a633dead…: 478c0e4b AuthenticatedApiService.kt, KRX only in the comment at :361 (graph catalog kdoc).
     * - 3ad2ca3c…: 70c903a0 AlertFamilyRefresherRegistry.kt (S8-6's change), no KRX including comments.
     * - d3974388…: 70c903a0 PremiumTopicRoute.kt (S8-5b's change), no KRX including comments.
     * - 27796335…: f94795ef ComparisonAlertSection.kt (S9-2b's addition), no KRX including comments.
     * - 8875b396…: f94795ef PremiumTopicRoute.kt (S9-2b's change), no KRX including comments.
     * - 3eea7127…: 84c710d1 NewsItem.kt (S10-1 predecessor), no KRX including comments.
     * - ef251c0d…: 84c710d1 NewsTabContent.kt (S10-1 predecessor), no KRX including comments.
     */
    val NO_KRX_REVIEWED = setOf(
        "60ac4d80a64de4eaa035234000a4b451a9a1295c345e5ae42bcb8212b6015c3f", // S10-43: AlertSection.kt
        "5391a4a07e138dcd2a44472d3124355e2539bc84f41d77523f6c4bd5b94564c1", // S10-43: BankHistorySheet.kt
        "ed11e2689dc2135485b556a79ea82ff1da7957fcb579c9c4a60159c103712cad", // S10-40: AlertSection.kt
        "8f5065fb39c923516cdf325e40df2652d83b2b11b7d7380c0fe60daf5d02777d", // S10-40: BankAlertSection.kt
        "9a363edc8aa22765e676b5a8ba5535f8c48d26535e26fc2b54c0566bb0af8f6c", // S10-40: BankHistoryEntry.kt
        "e23572fed97276a7ed7dbd684c953ca04c4862e3b0f7d6c9307f475b960e8f80", // S10-40: ComparisonAlertEditorSheet.kt
        "99ec6c97f70c32e2cd51ac9af1b55746fa428c2b02d5a59786fc6e87001e4204", // S10-40: SourceAlertEditorSheet.kt
        "36f0f92224b68abc6c60099c207476fe81239514efb844a6e1a378df602f8c17", // S10-39: ComparisonAlertRowPolicy.kt
        "80ac49d02f9354f93af8057abe4b3a085074210c18ecb268f0a84c94fe1e0593", // S10-39: ComparisonAlertDraftRules.kt
        "291c5eb4f8ae89988f095a08bb02f17b050278d46f65d1440ac963b15de1aba2", // S10-39: ComparisonAlertEditorSheet.kt
        "326349b5a2ad8c0d9678c1aac412c61ccb4ff40104fbba1db3a52d2d3bbc26b5", // S10-39: ComparisonSourceGrid.kt
        "c1b861daa1e4458198210d69cb7b6dc42b677de509a6b7a759a1625bc705ede5", // S10-38: BankAlertSettingsOwner.kt
        "84ef50acffc7f83ed7198a64add70c24324736bb6d393c72dbb4cc951d1f9eb5", // S10-38: ComparisonAlertSettingsOwner.kt
        "fa5baa1e6c74ff7ccfc20b598d873b98504d23e1a66da06108b2046fd0f88fe6", // S10-37: SourceAlertDraftRules.kt
        "5a607829e5e16bc423b42f90feb2ac93f7630d4f775f7d64a1bb58a5063faf09", // S10-37: SourceAlertEditor.kt
        "6f773e07a186d5572b875597a6799af53496c264fc1330badd0c859fcb067eb8", // S10-37: SourceAlertEditorSheet.kt
        "8aaf8de8ae21f6f28dd126a628e8a3beafe2bebd66aa9b0515b20dd9063b07bf", // S10-37: SourceAlertFields.kt
        "5eb61a0f41dfec633c19dd62bda5cd9ace7557a1ba2f97a92bd2c88d8380cfbf", // S10-37: SourceHistoryStateHolder.kt
        "13057667519618504520b336c0c0fb5cf835256e72bbe356b3dcb9b970b4c94c", // S10-35: PremiumTopicUiState.kt
        "0f87933e979714af1ed894e6aed10fc5dfc410b204c6ba29a1a86f2e0f21f3be", // S10-35: PremiumTopicRoute.kt
        "b006eb6a6310cbe79fb6604e0eadb426ed8c78544ffb2c0e44c8422b7935d90c", // S10-34: BankAlertEditorFields.kt
        "042a5c9c490536a30469cd9afa9b8433c67535f526cdc2b8ad46d9895fd6ddff", // S10-34: SourceAlertFields.kt
        "d1aaaf7dede0aebbb5ce72605b33dd201db73047cfbaf6d8a40099bfe9300bb6", // S10-34: ThresholdStep.kt
        "2fe249a100ea1fbbbc62c2d580de1aa3a31fc24ab630302cf36f3299fbcc89e6", // S10-32: BankAlertEditorFields.kt
        "f2f5234d0b00558f3b6d25dc6ff944efac9b81edf6d9a1359e7208c2944607e7", // S10-32: SourceAlertFields.kt
        "b6e57dc5d699e76e4b5d80bffe6db66cbd3f8e3608767b9f6577655d394fe82a", // S10-31: BankAlertEditorFields.kt
        "f40709c8f1d0c54bc7d80900fe88a35e0aae3726b7890bc8878f839ffffb265c", // S10-31: ComparisonAlertDraftRules.kt
        "ee3c7aeff7214a8d85eb8dbdfd4a4241d1fcd5f4a87dcfd77837209afbfc07e7", // S10-31: ComparisonAlertEditor.kt
        "db8809cb95866a78c67f1b6a073a43953eb7860652b48730ddb899208e3749d3", // S10-31: ComparisonAlertEditorSheet.kt
        "7d8c290750dafca78fb7892e015546fc3728bf89c7c2d517742cc232a971cedd", // S10-31: ComparisonAlertSection.kt
        "b5fba2ed1a5d958bf54d655b060f05133e9c9d60635354994ebc265b6755ff86", // S10-31: SourceAlertFields.kt
        "a240371dffe67a506eeeeb097df7c1f1b5ebc28b3090cc779bb0eacd55cb2c4f", // S10-31: ThresholdStep.kt
        "021037d2ec6e904c780b85698202a5ebcdb0e185dc5f0a86748f587e4970d1e2", // S10-31: SubscribeCTA.kt
        "37c606ccf6b5744a91db8fe047a205094f1c3aca6585d5ea15939d6931dc56ef", // S10-31: FreeBankAlertPreviewSheet.kt
        "5e584d92dcfbb028c9a8ec2ef53f416d4fd5a5b4346ae9a1a96c8ec5d0d27161", // S10-31: FreeComparisonAlertPreviewSheet.kt
        "372fa21e47e75443d84cc20fb2d90b81a0db23ca4ce87629f9c300448c3f5542", // S10-31: FreeNewsTab.kt
        "b454aedcb659271dd421a4637aa45226d3c29894141b45dacb6515126a1c0997", // S10-31: FreeSourceAlertPreviewSheet.kt
        "639b5b2d9815986693b1de22c4fa71a9c4f112aa219b49c799fa6fe2d2e2d2a5", // S10-31: PremiumTopicRoute.kt
        "550caa6ce6a08911af60b05d141231242231b0c389a01318ab7a8f6239c45ad0", // S10-31: NewsTabContent.kt
        "d331879bcf3b0846d165cebe9a83ebfe34dba3291c1cac1f357ac7810d634a21", // S10-31: Theme.kt
        "80549366a8d37041949f55304bee6dc4b9a83a546c8ec7021cd51e6ea8fef60b", // S10-31: NewsViewModel.kt
        "ce32b452e71b7074aafa7c03279959f5191d4d23ff31249d66e39b29e36d4a9c", // S10-30: RateRowRoster.kt
        "21123c98a3831ebab093cf71b550377de5d828f2c230d8a1ad652549197c3154", // S10-30: SourceAlertFields.kt
        "296eea13245bead6497602a3085282058776d8e86d0a4a028238ea6fd09903cf", // S10-30: FreeSnapshotRoute.kt
        "13efd7803137afc6e951c620363b451b832dcbf0cce33861101e8337b8079496", // S10-30: FreeSnapshotScreen.kt
        "9d007d3c888f0e80097fa87be62dfe22badaa5ad3fee6a4e7641fbc58442f8e1", // S10-30: FreeSnapshotUiState.kt
        "dd687cb0b25fd5500502ea882f1f2e64754cfcc9d7242de3d0be6039b37ef711", // S10-30: FreeSnapshotViewModel.kt
        "79e4bdfbb383da56e36f3a363a537e03cfa30d333b2c948a4b1cf2053455d2e8", // S10-30: PremiumTopicConsumer.kt
        "f86730a10541d2dac388056e95b1402a465f379ea2013fc46ad9688ebddb044d", // S10-30: PremiumTopicPresenter.kt
        "c262599a18ba3de7a04360ef645741ea09b0a7d46dd4090c52a600711cad1558", // S10-30: PremiumTopicRoute.kt
        "905a200d081e123c1324e79d4598ac5027b53fd8d175b4c5e287b3a237a2e878", // S10-30: PremiumTopicScreen.kt
        "994381785ee84aa5755bb08dfe8575d0493b57ae3a4f349f21ba4507ce6a63c0", // S10-30: RateRowSources.kt
        "a26df17dcb69e88ec1e3e7fe14657496f663e1e0ff6cf87fbb7a8999d3bd4316", // S10-30: RateRowCustomizeSheet.kt
        "71a7004a1085906213ceba837cda27331446ece2d1445c9bd1aacb0b0acdf0b1", // S10-30: SettingsScreen.kt
        "d4d936a5c4121d3dc445f9ed872bd63c7ca9d2cffecd78a21c5dbf219dd8f4d7", // S10-29: ComparisonAlertEditorSheet.kt
        "9df3b28d4d3c5ba3260de96701fbc915fe8b2b2f14f34a5fb40c98401c7c1845", // S10-29: OneLineFitText.kt
        "b02f26a37d539d474cbbd6412145e98ec510f85bb74f87ddf8b8a2ec2a152dfb", // S10-29: SubscribeCTA.kt
        "7a9945fd453d226c1ad872544ba0884958e4ad2d2cccacde632383e9c39036c3", // S10-29: FreeBankAlertPreviewSection.kt
        "274241827957ae292253c326f6c303c5e6d60f046f622afea4060b701f691fa1", // S10-29: FreeBankAlertPreviewSheet.kt
        "42c1d4104b1ee68ab016398174c34c4f55ebc724f687f1b662c880365bfc3d08", // S10-29: FreeComparisonAlertPreviewSection.kt
        "4ead13bde9dd321fc5555c4c3ec910945e57267be81fca6f42997c8265eeeb5c", // S10-29: FreeComparisonAlertPreviewSheet.kt
        "a17618878308af0ea8cf55cc064cb2d74fe951bd526f8922c25ae0256b7cdb99", // S10-29: FreeSourceAlertPreviewSection.kt
        "d9665475fbcd509bb0ff9e538604858420744fe060452079ac8b59830b7cb5a2", // S10-29: FreeSourceAlertPreviewSheet.kt
        "edb9e67ec44b32c9c0e7b28b24d4a6619befb5aa9c5f235c5c72ec140b85444b", // S10-28: Exchange.kt
        "9233a7446b158944afb156aa599c789f923bbbbccf01569615507b532d07b42a", // S10-28: SourceAlertSection.kt
        "6b5663ed231839f86c3d1749041c5c4879388664d5d66e4624fe89276dd27c48", // S10-28: FreeSnapshotScreen.kt
        "6d17b704939a48cecfdbef7f5e3deacdf6b3a65062e2f4703be2571ae2cf17dc", // S10-28: GraphSeriesStyle.kt
        "ae95c959be9f6c8cf030a3fcb0712c164452bfe740553d606bcda37c032d5b59", // S10-28: GraphToggleRow.kt
        "7a23c2017baed828cb0c5c971387396575a65004af2d8bb825bb59b3851cf329", // S10-28: GraphV2ToggleHeader.kt
        "b2186e6c8d613358340fef00d26b84f7ba322b5cacd8ead6d24b592e35f9e69a", // S10-28: RateBarRow.kt
        "d40039c1058e82dddceb332acb15fc64517a292155d53a0800e5c31ac910059c", // S10-27: PeriodTabBar.kt
        "f539935da982fd00366a39db95ab218fc859cc618b6fcb16bea1aeac0142b546", // S10-27: FreeSnapshotScreen.kt
        "3615ad2570d5c3add5d09be2df50ad957ae631aef597ebfeb186064c53356953", // S10-27: GraphToggleRow.kt
        "0fa8be18ad1d0c1bae84e8b9b2f12dbc26085e0720b189c13dc1dd2c88aea9ac", // S10-27: PremiumTopicScreen.kt
        "2cd0304a21afe415ad8c720d89812dd5869f940cec4b6b6899d32f2a9ae03edd", // S10-27: RateBarRow.kt
        "00009265e25f5cccfeb97a895a58c4a0c009323e4af95fb1c39e33b4ca3d9646", // S10-27: RateTableHeader.kt
        "0f2e76ebf54abad2043a4281f4d94813c87d5f5eb09877e46f4c8f21aff651f3", // S10-27: RateLayoutMetrics.kt
        "b901ed65f20853650b4e9a6146396770de1fd9316219143674c6af7150fce5a7", // S10-26: Exchange.kt
        "8cb6045a7b08ff8f389d533ad97eab0867c844b77c66749d2c07296238ac7df3", // S10-26: SourceAlertDraftRules.kt
        "81f724fd23856dd6d84ac67ff0dc845782621ab554771e388c1dabb888cf1400", // S10-26: SourceAlertEditor.kt
        "1ccce0ac4c4b0625f91fda7782f7d3cb74b52ff655026bfe57c45b40acd04b3f", // S10-26: SourceAlertEditorSheet.kt
        "d78e088388acdd96149d45a81907b9fedc0f8824042e838c0c762c4702075470", // S10-26: SourceIcon.kt
        "81b6490b07102c1020a7c3e6f33ddf73f60d4b37548081e1972525fe5c029189", // S10-26: FreeSourceAlertPreviewSheet.kt
        "2a61e8830192b77e699d9d0688150154795e3a53fdadf69fbf6e18c23b01c823", // S10-25: ComparisonAlertDraftRules.kt
        "5b6ef95fc7e15e41ac846d579a14770c9d592ba01dbdaf2e5df792bb9368c510", // S10-25: ComparisonAlertEditorSheet.kt
        "273d112611445c0551e3668630eb0e5a612750b47fc9bbb4853bd560889fec5f", // S10-25: ThresholdStep.kt
        "e3aefff9596f5ad468bf655bc3176e2e0a35f1aacc1979672428c3e8ba6d2280", // S10-25: FreeSnapshotScreen.kt
        "53eac8a98153c68f5e9c081dec52cd8466208b0b253a3ef70e3fac5088091a3b", // S10-25: GraphToggleRow.kt
        "7654bc0d60adfa61ec0354271ab3dcdccb88fd03afda5a3a4d8e17dcc649214f", // S10-25: PremiumTopicScreen.kt
        "3c6bf44b0fb1b4b57449389a21e282229d4a92f5dcb978f71eaa9c6edbc67627", // S10-24: SettingsScreen.kt
        "22a3e1e2226400e87b4b5e3d399f76ba2f7149c83477579f9b12c8d6b398a63d", // S10-24: PaywallScreen.kt
        "171e9ec8645ea15297a32476a588291b01554d6908ff7887d13e6658363f864a", // S10-23: PeriodTabBar.kt
        "756e9bf01e27d2d8785891219df8f4bdc04b4bfb9471c411fe9da251d555487c", // S10-23: FreeSnapshotScreen.kt
        "00469b023341326066597d454b65aba253bac5e9bdeb0480959d5bfb73ac237c", // S10-23: FreeSnapshotUiState.kt
        "5e6b8b519aa69a6633a44d3f8890d67fe9993732392975c59d697bb99256bce3", // S10-23: FreeSnapshotViewModel.kt
        "5d6721783c1f021871299fecc394b294180af2e57f59eea83f48b0dd241d2996", // S10-23: GraphChart.kt
        "8a1531779227daaf2a451aa7b9d5664008b8f56cda03d4f961ee4646c9e39d2c", // S10-23: GraphGestures.kt
        "e3696c5cc180347eca534366e65f88b31b13a08b03bde6b3ae23f0ee3d183395", // S10-23: GraphProjection.kt
        "d245faf487f197088a23b407f9ee4d1df4b6a2e0d294eeb84d83f7fbb8a7a737", // S10-23: GraphV2SurfaceOwner.kt
        "6344219cc50c3b4b9c3f62c162955e4b4e7350afa1edae78f7df675499f4e82f", // S10-23: GraphV2ToggleHeader.kt
        "71fb1f43d39b109fd52d12f9f96ba64ea5c0a5c57c5be642005419807aadac9d", // S10-23: GraphV2UiTags.kt
        "a9432e2d65c6acfad6a24bde3669035a53123856946ae3e0fbc7699328656988", // S10-23: RateTableHeader.kt
        "1282d73651c58e8397f60bf0d80aa9cb01f49ac3ad39c7a4509f6a6a4f94ad73", // S10-22: FreeSnapshotScheduler.kt
        "c24c3ca38173e8fb39aeb7740206ca5b7e680bdcd3e942ba5a3b0dfaed3b724a", // S10-22: Exchange.kt
        "84b0c31bdbb3103457329a437b13d36d892dbcc60224bc0fd7d2b532e97b83c3", // S10-22: BankAlertEditor.kt
        "b48e48328c69942c070060a4d8a9d883111c34fa52af0c3ac156909908c1d3f9", // S10-22: BankAlertEditorFields.kt
        "debcd3d6010c015af92f007dc47806f16d602f979e7509c95455164a603faca2", // S10-22: ComparisonAlertEditorSheet.kt
        "e62bffeafe43d58898109c0fbcbf47e618da83d3518e629ee59be863add1b9b9", // S10-22: ComparisonAlertHistorySheet.kt
        "b56f116bc5f9577531ad33fde3ea913854e681af221000e793eebe77bf0e3323", // S10-22: ComparisonAlertSection.kt
        "bbfecea42956210adbc86827707fabcd6bd6db4330cc81efb506cf3d6bf0062f", // S10-22: SourceAlertDraftRules.kt
        "6d89e5a1be45da7921210cd2da1ea668a18d0dab881db9fea9ae719168e95dae", // S10-22: SourceAlertEditor.kt
        "4ef62dc34bd50148a89e35f49b6812b6dcc04dc8b0db0653c5ad5e86e603afbe", // S10-22: SourceAlertEditorSheet.kt
        "a930e7b0a178886735669e7694fb6f4d0638aab52cf6b2b2f499296c5680a518", // S10-22: SourceAlertSection.kt
        "40bd6d148a5f1c62a67abea6253b6e77bf94d02f5fef84a7f2d4f9390756f281", // S10-22: SourceHistorySheet.kt
        "05000f9728a59db2cbe2f3d8e1e7fe10c710ec158e76b3fc9096445ba2c0bff3", // S10-22: FreeNewsTab.kt
        "50837949e8310efa8103b7ae085d5b233eba50b696a1521eb8c3b68dcae0fb8c", // S10-22: FreeSnapshotRoute.kt
        "56897ea9ee73cd8b0f024c4dc84de65f891253601151a54b3d5532592e011540", // S10-22: FreeSnapshotScreen.kt
        "39c5d0fc3262cfeef349ca857c46ab5ac931cff3505ce56cb4763fa447d92543", // S10-22: FreeSnapshotUiState.kt
        "7464569f35eb2f4b7d1066651e8224084fae1711fe3f22a89edd82901b3ddc88", // S10-22: FreeSnapshotViewModel.kt
        "819580efbd4e220730cd988cc8c7031e3a2815b58f1eee25bdbc632072950420", // S10-22: FreeSourceAlertPreviewSheet.kt
        "5c23277a9c093ecfb5edfe7ee7964e7d7a460ba7c4e5af2f76150fe515f3a9fa", // S10-22: PremiumTopicConsumer.kt
        "68680ded6837eaf057573f4ac8ec4c1795eeeba2ad55bfca549ebbb0dd3e1781", // S10-22: PremiumTopicPresenter.kt
        "64c424571a3669e6c8a5e7c9a6241831c04cbedc17b947cce9cb9fb18b66d44e", // S10-22: PremiumTopicUiState.kt
        "5b40e6094ce9f7f2980cefd11eee9f544380fb0fa3db3fc38d0d7be69437a7d0", // S10-22: PremiumTopicRoute.kt
        "1007c309541f92a1ca978044d096dae0b3dced2187a264414fac559b4bde1e12", // S10-22: PremiumTopicScreen.kt
        "1462b6f4c313c1f5c82c6ed742ca34d88ea168df2697a83d45419358c3f918aa", // S10-22: PremiumTopicTags.kt
        "ab04aaf9a2f2ba27fa5bffa9ed471c682b3243a1ceef0d2b6c1959d5bac69aa6", // S10-22: RateBarRow.kt
        "64a3bd0365266a70e6b0b515c8adf814f1a8cc1ad80fac70bd79bc980b4bfd4e", // S10-22: RateRowCustomizeSheet.kt
        "ff594943fadadae6239df47f6c108cf99c0bd31df1b6a83e715f26720d74aa68", // S10-22: NewsDetailOverlay.kt
        "d5db71291df29385f4a87844ea36fa4ff1651a0b5c3f891a0fe2889c4228fb06", // S10-22: NewsTabContent.kt
        "6bd706bfff9b47ff24ce7b75e5766fa44174fea6eec74e9e7b8ab4a76ac55018", // S10-22: NewsViewModel.kt
        "41e8a6c62fdc4094db70421aaffda18ff392c5dd12ce5f42833779b78ac13973", // S10-20: RateBarRow.kt
        "e0ef94fb2496652b49a0dd533fdf8aa97f9b3520a87b2934b431677fef229591", // S10-20: PaywallScreen.kt
        "a1777c1ba25d6c0e48bbdfbfa2da58b3f543fa9081a720f233e0753745677b3b", // S10-16: FreeBankAlertPreviewSheet.kt
        "2d5b4941ab19f5b26ce88f38cc7de9032ce81f655afc373fbf4d885fe9f27920", // S10-16: FreeSourceAlertPreviewSheet.kt
        "91665a4fb0cc69f82216559788454143ba48af494c13faf6444d5fc855efbaa1", // S10-9-L3: PushPrefsPurgeAdapter.kt
        "bd2d30eb91775148716e22eb7f280f4bfe8419e10058e1607eba0c1cd0e642c5", // Ordered-Activation: AuthenticatedApiService.kt
        "dd4758ba986f9df35339ef3813d86ae4cfdbc672dd29928caf259209d132f0b7", // Ordered-Activation: AuthenticatedHttpResponse.kt
        "b1f04816a7476c073eefc692dd76d5fefe27165bdb46b7f291b49f4f27c91434", // Ordered-Activation: DeletionAdmissionRevisions.kt
        "6d4034c847d240ea5bf4874f343925794737b77c1f523a2b16113ace76496377", // Ordered-Activation: BankHistoryEntry.kt
        "847bd61ea117ebf825a4ab212140cf0548494a13c92e3566143e42f6e3cf911b", // Ordered-Activation: ComparisonAlertHistorySession.kt
        "cd7ed1124eee385dd923381c3b239e33876fe0061ffb96be408af60415ae0e89", // Ordered-Activation: SourceHistoryEntry.kt
        "264fde2d4f414b1bb074a6cda87df2705e572dd578e29c8034448d2f192250ce", // Ordered-Activation: PremiumTopicRoute.kt
        "9c19961a2bf7ccbd1408eb9e1a7fb5d1742560735ad5b7a5cdc94fe28cc4764c", // Ordered-Activation: SettingsScreen.kt
        "57fce7ebb45f9c256bb57d85317ce0324217747ad25ccedb4cbd1130c311ce84", // Ordered-Activation: SettingsViewModel.kt
        "f64c9ec886048bb6ee968861a0d03d6a008f5a3f5e097f1cab76bebb4c365b2a", // P3i-6c: BackupableUserIntentStore.kt
        "02820fd4c0b411a46160a8ff19f573b7d970165ed85a43c33fe82e8832113ef3", // P3i-6c: CacheService.kt
        "4c683bde3fc2d886f63cd9ca641a89ea9a6aea4842c8a49ce71d6412a462d1c0", // P3i-6c: PurgeWriterLifetime.kt
        "81a3dfba10b304c2254ecaaef601a81cb389fc636e3f7bb0f7e2a37ccd4c26ae", // P3i-6c: PushNotificationManager.kt
        "5f16cdfb72d16859729eb78b591522e9690c08a2bcace7acd401f88fef53c703", // P3i-6c: PushPrefsStorage.kt
        "13a3f06d23c41e2e2c70f0c0f1e1ac5d33b6d92dc12a7929c8fe22fa8b1496cd", // P3i-6c: PushRegistrationCoordinator.kt
        "96ebf0196863ace66910288433e568bf75007bad70cd1e64cce5d2871c278c89", // P3i-6b: AppGraphCacheCutover.kt
        "58745555b764413ab9f1f09329522189764fc251be527df488ffc72920c42fe7", // P3i-6b: BackupableUserIntentStore.kt
        "2add4ed40d37e0fb72775e67e2a6ed134d23a6995e8611ed550dd632540ed13f", // P3i-6b: CutoverSettlement.kt
        "213f424b1fca8f3358b4e3adc80e3aa978fe50d3eb9b02e00d064e1c3c63e851", // P3i-6b: FreeTabStore.kt
        "b85b4b509606bb7d5f4cdf257dc805e97fd7ddc5e44e4496d4091fc304fd7d66", // P3i-6b: FreeVisibleSeriesStore.kt
        "b5b133eb93784ada9a4c6ded31ed96c8d432ead50866cf85da94ca9acb7fd3ed", // P3i-6b: GraphCacheCutover.kt
        "35e9424af960b6a9f61c1bcc519573bdb6e5ce0e03f249e8d2451397749fe2cf", // P3i-6b: GraphCacheMigration.kt
        "a63aa30e498729f2fbc5062fd2f8d1b66a4511c76af5eb4ca997cc1909d6af88", // P3i-6b: LastBankSelectionMigration.kt
        "b5dd999b5500e206ad6e1d3f639c5946043fd4bca11ffce5701594b5173a34f2", // P3i-6b: LastSelectedBankMemory.kt
        "1162b4659959380c8ad42c451c0013746f54e9f6da77e2dfedbf3fc799815618", // P3i-6b: LastSelectedSourceMemory.kt
        "933e8fac4225325ee643829d981215d5b6cb2b74f3dfeaba82e08bb52fb82bc5", // P3i-6b: RatesCacheCutover.kt
        "534ad86ef6239b92500b3feb3b02a6f40004bc5b2d25a41fe1b91e9e4ef37c15", // P3i-6b: RatesCacheMigration.kt
        "ff2a71eb73eb2d077011a19519cbfe6d10792ca85acb2e0d439637afef1fabf1", // P3i-6b: RetiredStores.kt
        "98cc89bbbd5461e41ddb759e12b51d6183605a96d4a23cfa0e5befea3e34dbf0", // P3i-6b: RetiredStoresPurgeAdapter.kt
        "62ac2ff61a956667ff0f30b35220879373e6ac6de281bafd124208a9a36e49d0", // P3i-6b: UserIntentDataStore.kt
        "a53e5a2887f76941e856fd29aed965442370217246e1a85bf986cf127bed7c55", // P3i-6b: PushIntentReconciler.kt
        "1d8281c7c964a0763a48a0c43ea0a8d6fd2efed997cb4dc3f150275b74ae1c1c", // P3i-6b: PushNotificationManager.kt
        "9e157043f659fab43dcb319cf7913a5da7a76d80e13140d93b112f571fc8c52e", // P3i-6b: PushPrefsPurgeAdapter.kt
        "b4bb09e8fef53920cb52c16a2776cc100855ad5fe9516f475a38ef79ce259d4e", // P3i-6b: PushRegistrationCoordinator.kt
        "606e9609a6590e7dffa0363c7d4a17a52bb56a53766d0bb87eb55a849798e15a", // P3i-6b: FreeSnapshotViewModel.kt
        "7fb88070921dc6b8530d39510e8e553b60e30098ddb1404abfa1801c27c1ee16", // P3i-6b: PremiumTopicConsumer.kt
        "611ce92838167706902c5a6ef89d673ed79a1040146cc96ec442fa8d210c65cd", // P3i-6b: GraphRuntimeRetirementPort.kt
        "5c38278473f6f3c2ab26ee91970f216b5f5f5e085a12f1a800ada59f9321ddd4", // P3i-6b: GraphScreenHost.kt
        "ab0c6778fc65624c912151059f7a1a730ff77e9e0e58a24870af62449a575894", // P3i-6b: SettingsViewModel.kt
        "fa136d33ac8c826c7bdf50efca1c0735c07c571be12ea2261955139a9b033c0a", // P3i-4: RetiredStores.kt
        "16c70a58612eb218e256cba9af338503783325070e52dcdef80ecd410a6b9dca", // P3i-2: CacheService.kt
        "7f9af54c77279d2f7c36a187eba40f14195f072b9e8c45b11a15d31a31cd16c5", // P3i-2: GraphCacheMigration.kt
        "406880ab25ebfdc0ab2263e1180731698521697bf21a40b7a95178c939e1ac58", // P3i-2: LastBankSelectionMigration.kt
        "6768b018b58cb809a9d3c30a34d6ffb617dcc23739755c7e3f5da59f709972d8", // P3i-2: RatesCacheMigration.kt
        "6a96f3e97c5affcbab3a1d005b8ab993349e16cc6d0644c73426765e6c468092", // S10-7: AuthViewModel.kt
        "dc307960d21fa48f7e0ca450fefc0cc59447c2d1fd7541e0f8c00c018e12f11c", // S10-7: FreeSnapshotRoute.kt
        "45df86ccc37fb7892c39de8b6aef220056a1d0a4c59bad3d73e14ace0d38af9a", // S10-7: FreeSnapshotScreen.kt
        "9ab5c15f8a78e83f834e3d1837147f5b511522825ef7c7c00dce7555bca7b063", // S10-7: SettingsScreen.kt
        "5bad97a61b69832c6157b8e616047b46c4072e8ca520497b311349fcd46b25eb", // S10-7: SettingsViewModel.kt
        "25d793c1589ed2cfd2b7b0b4fb156043cdd7584463e3d1dfa3b277611e47bc22", // S10-6: FXiApplication.kt
        "d423d71a6028c2985fa3b06f477060d562fee8549043fa627e7c08e7ed060a98", // S10-6: PushRegistrationCoordinator.kt
        "26eba5b9e456bc50802d51b97285e3aa5b5aa10574446d31cfeb35abc4a3fa9c", // S10-6: SubscriptionManager.kt
        "a84b67419386caf045d4736697730d30a46f6357ebf6201180c496f8c4c7e17b", // S10-6: AuthViewModel.kt
        "45598d09a869ebfa3b36e89dbbefccec78781266fd3c27fed90b9da002e08281", // S10-6: SettingsViewModel.kt
        "736a9c5d010079726c19a46ff50e79d4bc16c3959cfc1632c677fc0a8a9ff62f", // S10-6: PaywallScreen.kt
        "dd9f854309a40311c689f7fb594f0c339f0eba8cf9eac64555524b6a3c434205", // S10-6: AuthenticatedApiService.kt
        "b2c10ffca09d6e3bb189dbb87cd22c102c272fb40b4728a6f6884183d251ac4d", // S10-3: NewsItem.kt
        "b2964add71afb78fe5b988e994da414588d2481c648ac9b6fd17e522bc7aba2a", // S10-3: NewsTabContent.kt
        "f5782d59ef9d2397281c30c14bc3975fe1281d823693344b0f13560b603a9ad3", // S10-3: NewsDetailOverlay.kt
        "7f94fd1d98ba258f899ff0c513fd316e27375b1bcebe98a289cfde3ad7cf287c", // S10-3: FreeNewsTab.kt
        "167b01c0e2280475d7053b629b80f9080af85b575edf8eaa7510c4496e734d07", // S10-3: PremiumTopicRoute.kt
        "8e244f23412709efac8ac035a7be19bb5e682c8a12756cb6094e0b501a514afe",
        "aea18bcb284d8a2d39746348328b5668efa09f4167bdd7aab65d70b22c0b868e",
        "ad52c9ee1bcb093a480839e546f101090fa45d0402127ba25a13e1d6e8e6445f",
        "105c98c697ce201c20533a4bea59f2a5187c27500c0d92880dbf85a1f3490bf4",
        "0eb8280796c309a6f90b9ecf8433aa80f208fcc7ecfea16cf0c78793a283f3cc",
        "3eea71278290171ee6fd02d970aaf22403a07e4ce66fa8898187e25bd028884f", // S10-1: NewsItem.kt
        "ef251c0dd3c1c33040e0254b9e14a3c1eb03bcced14e1a230f19ad7f1333827f", // S10-1: NewsTabContent.kt
        "8fa175579559f8132f7a7ed82cfed5987dd5c1422429a4b19b8a2d6856dddb93", // S9-6: FreeSnapshotScreen.kt
        "f79454aa0551794e89d2443500bd554695c0aecc319735a4816007e19b91ebf0", // S9-6: FreeSnapshotUiState.kt
        // S9-5 comparison delivery predecessors.
        "725efe217ce9592a34dff062aee6ee6861d06cb5cff4451b03727798ba73d41e",
        "ad409a548f678d3eca93bf250f49a6b3ae8831d25e22fa224bf619cc5c560d31",
        // S9-4c field presentation predecessors.
        "9a9e8f0f8807c7a0c989f4630ca55d67515c30fd08b45dd3587fec5eda91e895",
        "2920fb11ccbbd70cbec0c3d14d17aef07e70572d24fadfc6d155694508cb09b0",
        // S9-4b comparison section and quote projection predecessors.
        "1fe4649659dfe6638901e32bbe4f6f6313ea97650214d884a5314fe34e506a99",
        "bbb56f0fc17058c8ae954ca229615ff1dfb882cb3a25319e760a98ab843e11e3",
        "961722112329f27cf5d7a344226b96747df2f77c3d253fdc4e0e548e5e60993f",
        "5a031537637ff67b4bf3d0a38b0fc453ac1fb0479156278ce0148e5f3f72ce46",
        "f22238393c489023bea5259c455d4bcaa4347ca40da5c9b306eb0787adedf7f9",
        "e46622991266bab843b30502d41789dbcff6807f6c449873037689e661c3a78f",
        "a3ac34d86bde39f742760e433bff8782dde92c83969beb64944b417dc5462bd5",
        "159fd2a92bba4a489e45f5ab4e43c8274a47df91e56c9005fc2884c2a4f2aa1d",
        "a3021bcad83f86aff42c9285b6adb47f98bc78be95e8a590c470f934857bc43a",
        "14c2521d76160a5f8be640966383ad47f843cf3ef035224e5a28262473058468",
        "cdf05372e6f59532fb9c3894e70e7d20a7756dfa9e8dab5281062fc4ebbffc7a",
        "4ac58a30a16701bdcd86f3232e24c1c652596d511346144ee5bfeeeef51d9026",
        "26aab0a503e6514df01d2006d2f27a2a5c32a4db70a7f80f72b5eb208ce2c242",
        "d9b0bd9dd13013116fb22a55dd8bbc082b9d16e6bb520d0006c0d323c65f1e3c",
        "3b9ef40d5735de6f7adc70bb293ff5221ac4543396347feba8b6776b32e35b3d",
        "dcef69a23db7b6c637161303c6bd0557bc6ab5591d4daf1057e5b64270e4f628",
        "7376946bf30934ec3fcdab88abe6bbd7dd47a0756e0cb108c97a395dbeee6ba9",
        "07f599cf0e454d5e8ee12490db4b4b4a7486833d7f7a5cba52273afe00b9b0d4",
        "576aa7ddfd66560aada3ab85071c9920517c0ba6938e0c0418a675ff24fec80f",
        "6daaff3217367923e4df4d052cc096c75c09deaebacb4c77d00e0535613068f1",
        "4a93a04557d9470addb0bff083204bc0433f3b433c893e7ca60b5c911eebc4ec",
        "b437782aa4648c50756f2f6d7ffbda1e516d4ecb16dc4845ec172e28de23ed11",
        "59fae3be294672e42230faf34979fb1a344509702d766d298fe5c9897fec1831",
        "bc27950c5be8cc77f63b1943c2f4bd0843318f7523cd327bc06c960e11554f52",
        "452070742a7d29de3dd087c845b15ed96be199a1fb1e743a61009a56157691d2",
        "9dd93c1a0f8e33a47ac214bb5c5aa02ab851a0c0e7828a7cfeab6e224aad389a",
        "fd04c1cb48d499147dcdb393fc7b69e581c063f8b2ac44239c2699950dcdeb5f",
        "74515ec37f53cbfaa0d775a063172cb182d8e91bdc338ecaa827c9c1c54b1f73",
        "3fc33062ac60f654eafdd6844f49393d9ca7b20d6ac1fd9198d73ff13fbbf6d5",
        "fbd224591bf6b1c5c378cb0b0cd6dd9244b7423f7b6ace287f21097eb51fb728",
        "f0c690fd2d15768c1d8fd10bf41f9a93501a34788092ace2605f9b0a2c1328a0",
        "a98630aa5ef2b06b5c123cfcd24114a9a35c003da251b54b9f68f80403ad2624",
        "2ae1df82a2a99837dfb8751228f4a0ed5d4b6209328e47bc53569e3ade0b1fc7",
        "aa27fd5f9d0324c70e5faee08106679cce0407b1093249b9b800131171f9dfbd",
        "911158ec110e3f1c752f24df933a88a43a03d8daacc4f7e4dff983709697bba1",
        "a176ee432d52ef660f415bf8496803679fc0f09d61c8cf1eacd991dd2944af46",
        "099a6869a8fe0c27547f1e8f59974b251083610040e6d9b1950cc285df066a47",
        "0372d88598f03e74a84c901df558bbda8ab21d073bc01ad6bc0dd4a453c6622c",
        "86f6cfb30dcf10d17a56ae135d0898fc263790fdc0b4275a93e9b500c66ff2a9",
        "40a4b5a45d95fb36fbff78bb40e044be45c89ab2f1a09a365a56dea9e6831a06",
        "ec85f148ca746fb4f53358e7b94b83c6399bf7c3147a616abb28aa8aa4002803",
        "94723eccf2713da07b9c8a5a1637a695ec9eb94eb74b3fa9367246c13d9ce1a5",
        "04797d3ba52391471e769ef644faca19165ff4f1866c8859fd7d232837c32590",
        "e058b0341895d4de3a643b956ec21b7374f0b409be69c2d4364717fa9a8c0cb7",
        "b75857ac30da3828fd27cb8aec152afb67e6dbd42326ddb0afe102ac22e60d54",
        "31b17296197780ed291b8b6bd65597c1f65184ba2a1995ca949883bc95dda5ab",
        "cd4d21e47f6881bb1fa0cccc07c7103961c06d9b1b792bb9a48a2cc891f5fc7a",
        "f20ce55c135b8cf46086760662b657e4527c30184e1fa7916e36cf0d64b16b82",
        "fe1744218ca333c96d9541aca411ce7b70d67123b8c91e5c89b46129adb0e9b9",
        "747795072e83a2c7abe512df77f4e69ad0980364dbe049f749f5f38a037a4de3",
        "463c69c36b81a95f4c5484a23ba975458caea27e7c06a21370e9252f830983c0",
        "152a77231ff5ebb874dbd09b42bc6a762b64314ca7d8d55ed8748033c3b1dca8",
        "747f0bd79ecf339433a3dd7276603de4221f89e6a936dae3394d0797ceb970dc",
        "88f046bd75eebefbe4fa2769fd3346c0e691ebafca3fd9e4f4b358c55b88ac67",
        "b2f1c2faab2fc5b1c09d8e53c4cb4ffc28960f9ef9f1dd328d5240fc3b689687",
        "c310135ef3cff7c3514e55d836ead1a1803eee7ed4469a21433ee66975ea630d",
        "3d85219d9aae8b60ed1944561f3c4d34f998c6994b1d050f9e32c79c856bda18",
        "b3812b742ab0764a699b9fa85e7fc151acdce8f76e8701b3c315a5af8b18e84c",
        "2e51b6b745b703fefae21a5bb2b83373418c5d2015a1936f5011960cef99dfc4",
        "dc822aa9712d8af9a1af3e223e97a7504915754d27e114ac742c608cfd655386",
        "41466b5904443e45f5d7519868fd3da424cbda9852094b45e4c1a13a90dd4f4d",
        "dc444dc627f2e53c27737e6ca85714ae29ffe7a6ab980a2068aa838e9c9f856c",
        "2abfc0fb3cbd73a73d053d9bcf127e51e61e0919fb660a8abf2e60527295d28a",
        "2987b0935ff8abcb34404634e67b168185eb66d2816287c8d40bcf8d18c08af5",
        "73c7ec4b1158b5934f42ef20b03cf61164f6f5ee538f6aed62ebe91d8edf801b",
        "a633deadf8c122233a639cca17c453ffdacf1f1b4a9af368fce01bfaec865072",
        "3ad2ca3c709ccbbd05297a32c072bcd1e2fde4130fd5d978a69847c608e20697",
        "d3974388047316c6fa64b5d118f819a91a7793b010a6380d87e888c517dea752",
        "2779633563f2c1ff023f3b54dbc20d60196619ac5d41b691a3c08f1cac51098d",
        "8875b3961e2baa49c0400123aeea0ea476acdc7d34f72d1071a72d15586382d2"
    )

    /**
     * A forbidden core change this ledger may carry, in its one unit only — that unit's id, source parent and approval record —
     * and only from and to these exact bytes. In place of the KRX-free rule its comment-free KRX lines are pinned by
     * [krxLinesSha256] ([krxLinesSha256] of the text). The forbidden scope itself is unchanged.
     * A path may continue in a later unit only through that later unit's separately pinned CoreException. parse validates every
     * predecessor; actualErrors uses the last changed entry's from and the final to. Projection still uses the original history hash.
     * - S7-c F1 (`R4c/S7/user_decision_s7c_F1.r1.md` cc93e4f7…): TopicRuntimeOwner.kt.
     * - S7-N1 (`R4c/S7/s7n1/s7n1_scope.confirmed.r1.md` 1ecc6234…, user decision `R4c/S7/user_decision_s7n1.r1.md` E1):
     *   FXiMessagingService.kt, the `sync_alerts` hand-over after the emit.
     * - S7-E5a2 (`R4c/S7/s7e5/s7e5a2_scope.confirmed.r1.md` 16ae2162…, user decision `R4c/S7/user_decision_s7e5next.r1.md` G1):
     *   AuthenticatedTransport.kt, the optional use check of one mutation's send. The file names no KRX, so its pinned KRX lines are
     *   the empty text.
     * - S7-E5c (`R4c/S7/s7e5/s7e5c_exact_proposal.claude.r3.md` d92df63a…, user decision `R4c/S7/user_decision_s7e5c.r1.md` D1/D2
     *   with its errata): FXiMessagingService.kt again, its second link from S7-N1's to (the raw setting_id/is_repeat hand-over and
     *   the app-made notification's is_repeat), and MainActivity.kt, its first link (the OFF parser's deliverTap and is_repeat removal).
     * - S8-6 (`R4c/S8/user_decision_s8_6.r1.md` 2b73b32b…, the user's decision delegated to Claude·Codex, both A):
     *   FXiMessagingService.kt, its third link (the exchange source push before the emit, published only while admitted), and
     *   MainActivity.kt, its second link (the OFF parser's source tap consumed first).
     * - S10-6 (R4c/S10/s10_456/user_decision_s10_456_forbidden.r1.md for RootScreen.kt, AuthTransitionCoordinator.kt and
     *   EntitlementsModule.kt; its appendix R4c/S10/s10_6/decision_s10_6_d0_appendix.r2.md for DeletionGate.kt,
     *   AuthenticatedTransport.kt, DeletionRecordStore.kt, PremiumAccessCoordinator.kt and NetworkModule.kt): the account
     *   deletion's send right, cancel and order, the probe's transaction binding and the deletion request's own admission.
     * - S10-4 (R4c/S10/s10_456/user_decision_s10_456_forbidden.r1.md): confirmed projection in
     *   DeletionAdmissionStore.kt. The predecessor and successor have no KRX lines, comments included.
     * - P3i-6b (`R4c/S10/p3i/decision_p3i6b_s6_scope.r4.md`, Claude·Codex under the user's standing delegation): the
     *   settlement's production wiring — restart restore, the settlement owner and its ports, the writer boundary.
     * - P3i-6c (`R4c/S10/p3i/decision_p3i6c_s6_scope.r1.md`, Claude·Codex under the user's standing delegation): the
     *   deletion terminal's binding — the writers closed per operation, the push and cache obligations, the runtime's absence.
     * - `/ordered` activation (`R4c/S10/deletion_open/decision_ordered_s6_scope.r2.md`, Claude·Codex under the user's standing delegation): account
     *   deletion in the release builds — one coordinator provider, the ordered route, the settings' coordinator-only start.
     * - S10-9 P-12 (`R4c/S10/s10_9/decision_p12_s6_scope.r1.md`, Claude·Codex under the user's standing delegation): the upgrade
     *   journey's death points — observation calls around the legacy recovery edit and before the purge removal is saved.
     * - S10-9 L2 (`R4c/S10/s10_9/decision_l2_s6_scope.r2.md`, Claude·Codex under the user's standing delegation): the seed
     *   journey's display reads and chart publications — observation calls where the topic last-known restore and the GENERAL
     *   graph read begin, and where a premium graph holder publishes the state it returns to the screen.
     * - S10-9 L3 (`R4c/S10/s10_9/decision_l3_s6_scope.r7.md`, Claude·Codex under the user's standing delegation): the deletion
     *   recovery journey's death points and held entitlement loss — observation calls where the rotation is saved and around
     *   the terminal obligations, and an awaited hook before an answered entitlement query is applied.
     * - S10-21 (`R4c/S10/s10_9/release_review/decision_s1021_s6_scope.r1.md`, Claude·Codex under the user's standing
     *   delegation): the sign-out recovery's cleanup — a barrier whose purges are left to a settlement worker not yet completed
     *   waits for that worker with the count of ended workers, instead of ending the run as a failed cleanup.
     * - S10-31 (`R4c/S10/s10_9/release_review/decision_s1031_s6_scope.r1.md`, Claude·Codex under the user's standing
     *   delegation): MainActivity.kt, its fifth link — the font scale every FXi window sees, capped at 1.1 through the
     *   activity's base context; its comment-free KRX lines are unchanged.
     * - S10-35 (`R4c/S10/s10_9/release_review/decision_s1035_s6_scope.r1.md`, the user's approval of KRX K1 on
     *   2026-12-15, the exact state by Claude·Codex): the 달러선물 row in the premium dollar and tether tables and their order
     *   sheets — TopicSessionCoordinator.kt publishes the session's row access and the row's freshness, the presenter,
     *   consumer, screen, projection and row roster show, answer and reset the row under that access; each path's
     *   comment-free KRX lines are pinned as they stand after this unit.
     * - S10-36 (`R4c/S10/s10_9/release_review/decision_s1036_s6_scope.r1.md`, Claude·Codex under the user's
     *   delegation of KRX K2 on 2026-12-15): the tether graph's 달러선물 series — ProcessGraphBuilder.kt hands each
     *   graph holder it builds the state of the process's KRX switch, and GraphV2ScreenStateHolder.kt, on the tether tab
     *   while that switch is on, resets the stored KRX pair once when the series' exposure flips, in the write that
     *   initialises the selection; each path's comment-free KRX lines are pinned as they stand after this unit.
     * - S10-37 (`R4c/S10/s10_9/release_review/decision_s1037_s6_scope.r1.md`): nine K3a alert paths outside the forbidden scope.
     *   Each exception pins the comment-free KRX lines of its exact changed link.
     * - S10-38 (`R4c/S10/s10_9/release_review/decision_s1038_s6_scope.r3.md`): four forbidden tap paths and two S10-37 alert cores.
     *   Only AlertTapEntry has zero KRX lines on both sides; its whole byte hashes still bind.
     * - S10-39 (`R4c/S10/s10_9/release_review/decision_s1039_s6_scope.r5.md`): eight K4 comparison alert paths outside the forbidden scope.
     *   Each exception pins the comment-free KRX lines of its exact changed link.
     * - S10-40 (`R4c/S10/s10_9/release_review/decision_s1040_s6_scope.r1.md`): five paid alert card paths outside the forbidden scope, each continuing
     *   its last core link. Each exception pins the comment-free KRX lines of its exact changed link.
     * - S10-41 (R4c/S10/s10_9/release_review/decision_s1041_s6_scope.r1.md): the presenter and UI state continue S10-39 outside the forbidden scope.
     *   Both exceptions retain the previous comment-free KRX lines.
     * - S10-42 (R4c/S10/s10_9/release_review/decision_s1042_s6_scope.r3.md): the coordinator continues S10-21 inside the forbidden scope.
     *   The exception retains the previous comment-free KRX lines.
     * - S10-43 (R4c/S10/s10_9/release_review/decision_s1043_s6_scope.r2.md): four paid alert paths outside the forbidden scope, each continuing
     *   its last core link. Each exception retains the previous comment-free KRX lines.
     * - S10-44 (R4c/S10/s10_9/release_review/decision_s1044_s6_scope.r2.md): the two paid alert row paths outside the forbidden scope, each continuing
     *   its last core link. Each exception retains the previous comment-free KRX lines.
     * - S10-45 (R4c/S10/s10_9/release_review/decision_s1045_s6_scope.r1.md): the graph series names outside the forbidden scope, continuing an ordinary
     *   S10-28 link from KRX-free bytes. The exception pins the comment-free KRX lines of its exact changed link.
     * - B05-P1 (R4c/release_h/krx_on/b11_binding_r1/binding.md) continues S10-42 for the coordinator
     *   and first changes the schedule. Both forbidden paths retain their KRX lines (none for the schedule).
     * - B12-ON (R4c/release_h/krx_on/b12_bb_binding_r1/binding.md): the application's own KRX switch is ON, a return to the foreground may ask for the entitlements once,
     *   and the graph's and the rate row's 달러선물 take iOS's colour (S10-46). Eight cores in all; each exception pins the comment-free KRX
     *   lines of its exact final link, and the signal's new file is an exact KRX-free addition.
     * - S10-47 (R4c/release_h/krx_on/b14_s1047_binding_r1/binding.md): a tapped comparison notification with a 달러선물 leg re-reads its list under the KRX use captured
     *   with the tap. Two paths outside the forbidden scope, each continuing its S10-39 link; each exception pins the comment-free KRX lines.
     * - S10-48 (R4c/release_h/krx_on/b14_s1048_binding_r1/binding.md): the 달러선물 wears iOS's mark, a white gift box on its own violet, and its chosen picker cell is
     *   ringed in that violet. Two paths outside the forbidden scope name KRX for the first time; each exception pins those lines.
     * - S10-51 (binding record): the rest of S1. 16 changed paths, 8 of them on forbidden surfaces; every changed path has one
     *   exception that pins the comment-free KRX lines of its exact final link. Of the two new files, the one under a forbidden prefix
     *   is an exact KRX-free addition.
     * - S10-52 (binding record): a restart asks for the entitlements once, after its settlement is saved. One path on a forbidden surface,
     *   continuing its S10-51 link; its exception pins the comment-free KRX lines, which stay as they were.
     * - S10-53 (binding record): the process's first screen may keep the splash where the free surface would be. Two changed paths, RootScreen
     *   on a forbidden surface; each has one exception for its exact final link, and neither names KRX. The new file is KRX-free and
     *   outside the forbidden scope.
     */
    class CoreException(val unitId: String, val sourceParent: String, val approvalRecordSha256: String, val path: String,
        val from: String, val to: String, val krxLinesSha256: String)

    // The unit manifest names the S10 scope; the path exceptions name the subsequent forbidden-path decision.
    private const val S104_PARENT = "2d93e723b4cfa2489f39b8f67d337075117bc480"
    private const val S10_SCOPE = "3cb46222283dd95946fff5bf708672f63588cd43e363e624c7daf675824daa54"
    private const val S104_DECISION = "1631bccffedeab2d3efa0ed24182d0d319f773fe39c96028798aee756ffa1cdb"

    internal const val S105_PARENT = "59e04df294e9bbd97c448c322c07afaf5ea7ad07"
    internal const val S106_PARENT = "85d7a0910476ac3a03a091e887bc9c6d637b8e5f"
    /** S10-7's parent, the S10-6 land commit. A placeholder in the reference tree; the land rebinds it to the real commit. */
    internal const val S107_PARENT = "a86e9d456c926530d142b97f3309cfdeabebbb00"
    /** P3i-1's parent, the S10-8 land commit, and its scope decision (R4c/S10/p3i/decision_p3i1_s6_added_krx.r1.md). */
    internal const val P3I1_PARENT = "3ee378447f51956a40269177414b3ca6b9e67f3b"
    internal const val P3I1_DECISION = "75690094c9475a39b35dda6bfd43563d28ad375d0a19c8abd026c62fc37530b8"
    internal const val P3I2_PARENT = "e33e2752e03fed813007f88758f2c2623cd7dc3b"
    internal const val P3I2_DECISION = "1811801098db731f2998f79402526a9ec9048b92a5e8620327ab3ede474af053"
    // P3i-3 design agreement K4 (R4c/S10/p3i/p3i3_design.agreed.record.r1.md).
    internal const val P3I3_PARENT = "7cccafd2ac3e5acd65e1ce0966cdd1bb36942466"
    internal const val P3I3_DECISION = "aeaafd9542f01f46f383b7a041200ff53dd3de06f6e5ecc04b4f2851f3fb69c9"
    // P3i-4 design agreement K7 (R4c/S10/p3i/p3i4_design.agreed.record.r1.md). Outside the forbidden scope: no path exception.
    internal const val P3I4_PARENT = "88cdd51dc3b8ff8c53b48c7212f4b2f1dde30668"
    internal const val P3I4_DECISION = "15027698f25948c15a5160e4f6e0f003942433cb1f0d1d7f548c43af5e293c68"
    // P3i-4b design agreement (R4c/S10/p3i/p3i4b_design.agreed.record.r1.md). Outside the forbidden scope: no path exception.
    internal const val P3I4B_PARENT = "329e835b8060a427609dfa79e17443ca9a027b86"
    internal const val P3I4B_DECISION = "21cb6e39759bbfbb5a27a009a42991db40039bd64875b98d88708e12d0d91e12"
    // P3i-5a design agreement (R4c/S10/p3i/p3i5a_design.agreed.record.r2.md). One addition under a forbidden prefix: an exact,
    // KRX-free path exception.
    internal const val P3I5A_PARENT = "4ca4ef6d5dcdbf921a6df0bd8bb002dd5bfe28f1"
    internal const val P3I5A_DECISION = "396ff17f8fd8ffd6e5328dbf42f580badcb49d63fd4e55bdfb839f857b44f16f"
    // P3i-5b design agreement (R4c/S10/p3i/p3i5b_design.agreed.record.r2.md). Two additions under a forbidden prefix: one exact,
    // KRX-free path exception each.
    internal const val P3I5B_PARENT = "12aad3a2a537518f5c8313fa0344a1554a14e372"
    internal const val P3I5B_DECISION = "b5ac387cad261e2fb89eedd0f5c2714ac46cc68f1aae6fee746bdeea684e6249"
    // P3i-6a design agreement (R4c/S10/p3i/p3i6a_design.agreed.record.r2.md). One addition under a forbidden prefix: one exact,
    // KRX-free path exception. One KDoc change to PurgeSettlementEngine.kt, the second link after its P3i-1 addition: one exact
    // core exception whose pinned KRX lines are the ones P3i-1 pinned.
    internal const val P3I6A_PARENT = "cb49c64347fd239c857f5a6036bac20060c4eb61"
    internal const val P3I6A_DECISION = "bd7083e5c5a6819b5b95e4245159f84b095371a1b31045687413675831d2a606"
    // P3i-6b S6 scope decision (R4c/S10/p3i/decision_p3i6b_s6_scope.r4.md). The settlement is wired into production:
    // 36 changes to forbidden S6 surfaces, one exact core exception each with its comment-free KRX lines pinned (the
    // lines themselves change in 14 of them), and 7 additions under a forbidden prefix, one exact path exception
    // each, 5 of them with pinned KRX lines. Its other 24 changes and 4 additions lie outside the forbidden scope.
    internal const val P3I6B_PARENT = "18a728168326f6fc8ae4783f29ac12d3ab5f842d"
    internal const val P3I6B_DECISION = "933b308356aa1f7c9a99c9b567b643762241a144daf9d4e945c7613bd2c33c4c"
    // P3i-6c S6 scope decision (R4c/S10/p3i/decision_p3i6c_s6_scope.r1.md). The deletion terminal is bound: 5 changes to forbidden
    // S6 surfaces, one exact core exception each with its comment-free KRX lines pinned (the lines themselves change in
    // 0 of them). Its other 6 changes lie outside the forbidden scope; no path is added.
    internal const val P3I6C_PARENT = "6c8164e61554ddff71c01d9e3b75ab0efb307ec0"
    internal const val P3I6C_DECISION = "096c7b6824f1f8eda9a227f79d22146b7c2f30d72f6fdb85e7c899fd95bff998"
    // `/ordered` activation S6 scope decision (R4c/S10/deletion_open/decision_ordered_s6_scope.r2.md). Account deletion opens in the release builds:
    // 2 changes to forbidden S6 surfaces, one exact core exception each with its comment-free KRX lines pinned
    // (the lines themselves change in 0 of them). Its other 9 changes lie outside the forbidden scope; 1 additions under a forbidden prefix, one exact path exception each, and 0 additions outside it.
    internal const val ORDERED_PARENT = "6d483c6922579cfd1e3cd94f6c8cc389f955a495"
    internal const val ORDERED_DECISION = "04261c6338f1f83760318c7676c30b7f45ba6ababd57141e781de736871fb268"
    // S10-9 P-12 S6 scope decision (R4c/S10/s10_9/decision_p12_s6_scope.r1.md). The death points of the upgrade journey:
    // 2 changes to forbidden S6 surfaces, each an observation call production leaves unset, one exact core exception each
    // with its comment-free KRX lines pinned (the lines themselves change in 0 of them). Its other 0 changes lie outside
    // the forbidden scope; no path is added.
    internal const val P12_PARENT = "2bc34a0eeb077b09d90d467aa7f98d677d269848"
    internal const val P12_DECISION = "9797d647f223e98a717438632db37984c8cdf830b7530fdfc7f298029ae2ceff"
    // S10-9 L2 S6 scope decision (R4c/S10/s10_9/decision_l2_s6_scope.r2.md). The display reads and chart publications the seed journey records:
    // 3 changes to forbidden S6 surfaces, each an observation call production leaves unset, one exact core exception each
    // with its comment-free KRX lines pinned (the lines themselves change in 0 of them). Its other 0 changes lie outside
    // the forbidden scope; no path is added.
    internal const val L2_PARENT = "b8cf0091feded51ce3311dd076d518cb818083d0"
    internal const val L2_DECISION = "79c809e285b6bdd5cc6e52d3ececc5937572fb708ceaaa7a760b1b2a65bb7e1d"
    // S10-9 L3 S6 scope decision (R4c/S10/s10_9/decision_l3_s6_scope.r7.md). The deletion recovery journey's death points and held entitlement loss:
    // 2 changes to forbidden S6 surfaces, each adding test hooks production leaves unset, one exact core exception each
    // with its comment-free KRX lines pinned (the lines themselves change in 0 of them). Its other 1 change lies outside
    // the forbidden scope and starts from reviewed KRX-free bytes; no path is added.
    internal const val L3_PARENT = "7ff1e0fdea3d6ed0bd9f682e96a1027ba1fe4684"
    internal const val L3_DECISION = "24337aaf3ecc14cac624b813ce805c4ba2e3bd51f1d67591ccef49694b47a04c"
    // S10-16 S6 scope decision (R4c/S10/s10_9/release_review/decision_s1016_s6_scope.r1.md). The free bank and tether preview
    // sheets' headers become a Row, close first and the title weighted: 0 changes to forbidden S6 surfaces. Its 2 changes lie
    // outside the forbidden scope and start from reviewed KRX-free bytes; no path is added.
    internal const val S1016_PARENT = "cc7fc8dbf58e594585075477e8a1cf7e0815af18"
    internal const val S1016_DECISION = "83eaeb00233638ad9b811c4320fab0ae4960c27caffa22719e4dc2f44e87509d"
    // S10-20 S6 scope decision (R4c/S10/s10_9/release_review/decision_s1020_s6_scope.r1.md). The rate row's two timestamp lines
    // get a 14sp line height and the Paywall's outer Box takes the navigation bar inset: 0 changes to forbidden S6 surfaces. Its
    // 2 changes lie outside the forbidden scope and start from reviewed KRX-free bytes; no path is added.
    internal const val S1020_PARENT = "28567ec9c7ba09075ce84c2989adcb19c9f9ccb2"
    internal const val S1020_DECISION = "9f1307b438a24aadc638b72229d998a642937548954270d08596310bbeb37823"
    // S10-21 S6 scope decision (R4c/S10/s10_9/release_review/decision_s1021_s6_scope.r1.md). A sign-out recovery run waits
    // for the settlement worker its cleanup is left to instead of ending as a failed cleanup: 3 changes to forbidden S6 surfaces,
    // one exact core exception each with its comment-free KRX lines pinned (the lines themselves change in none of them). No
    // other path changes and no path is added.
    internal const val S1021_PARENT = "996f091d22c8bc63bb3ff2ea49f3bf7eb660ba61"
    internal const val S1021_DECISION = "671592661fbce1ac82d7f5f8b616d819a9a4b4f527d2dd0fe5e7bc7eb1bf72f3"
    // S10-22 S6 scope decision (R4c/S10/s10_9/release_review/decision_s1022_s6_scope.r4.md). UI polish r1, units 1 and 2:
    // 0 changes to forbidden S6 surfaces. Its 29 changes lie outside the forbidden scope and start from reviewed
    // bytes whose comment-free text names no KRX; its 3 additions lie outside it and name no KRX outside comments.
    internal const val S1022_PARENT = "06201a503658e4c0d4a0a9681e9ac5916b367613"
    internal const val S1022_DECISION = "e9dc86d03f3bb04214085198a17433e84337748b83af0421ec278c7937255036"
    // S10-23 S6 scope decision (R4c/S10/s10_9/release_review/decision_s1023_s6_scope.r1.md). UI polish r1, unit 3 (the graph):
    // 0 changes to forbidden S6 surfaces. Its 11 changes lie outside the forbidden scope and start from reviewed
    // bytes whose comment-free text names no KRX; its 3 additions lie outside it and name no KRX outside comments.
    internal const val S1023_PARENT = "f7b74c451fb513b88c45fd2726875b8c20beec4c"
    internal const val S1023_DECISION = "e7895ea81365a209c787d6c7fe909157511c2acd05bab861e39e285bd989a007"
    // S10-24 S6 scope decision (R4c/S10/s10_9/release_review/decision_s1024_s6_scope.r1.md). UI polish r1, unit 5 (payment and terms):
    // 0 changes to forbidden S6 surfaces. Its 2 changes lie outside the forbidden scope and start from reviewed
    // bytes whose comment-free text names no KRX; its 0 additions lie outside it and name no KRX outside comments.
    internal const val S1024_PARENT = "913b31df921c5e408b88838261e26e437baa4226"
    internal const val S1024_DECISION = "aa8839e24e1f23d39bfa6a01f4ec774b31c7be795b1bee81b515021d2d5d00f7"
    // S10-25 S6 scope decision (R4c/S10/s10_9/release_review/decision_s1025_s6_scope.r1.md). UI polish r2, first commit:
    // 0 changes to forbidden S6 surfaces. Its 6 changes lie outside the forbidden scope and start from reviewed
    // bytes whose comment-free text names no KRX; its 0 additions lie outside it and name no KRX outside comments.
    internal const val S1025_PARENT = "a25cbd4f464d54555ae1a5b8b9feb114ed2e4bb7"
    internal const val S1025_DECISION = "5fdde5a0011b8d1fb44ebc2650cfc5f83707343d3559cf985134d47775f64f20"
    // S10-26 S6 scope decision (R4c/S10/s10_9/release_review/decision_s1026_s6_scope.r1.md). UI polish r2, second commit:
    // 0 changes to forbidden S6 surfaces. Its 6 changes lie outside the forbidden scope and start from reviewed
    // bytes whose comment-free text names no KRX; its 1 additions lie outside it and name no KRX outside comments.
    internal const val S1026_PARENT = "2fc351fa3711e22a28cff70fc0e824e928f80933"
    internal const val S1026_DECISION = "304d0d507821968c4e515fc037ee748aa1b40452ebe6b856f1fb2868095d96cc"
    // S10-27 S6 scope decision (R4c/S10/s10_9/release_review/decision_s1027_s6_scope.r1.md). UI polish r3:
    // 0 changes to forbidden S6 surfaces. Its 7 changes lie outside the forbidden scope and start from reviewed
    // bytes whose comment-free text names no KRX; its 1 additions lie outside it and name no KRX outside comments.
    internal const val S1027_PARENT = "ec4ffc25414a88302852de27ab220c920f5e0f5e"
    internal const val S1027_DECISION = "dca10c9d02a9346d98e68684473303a830e4ff0c30160ab758835eefda236533"
    // S10-28 S6 scope decision (R4c/S10/s10_9/release_review/decision_s1028_s6_scope.r1.md). The DigitalX rename:
    // 0 changes to forbidden S6 surfaces. Its 7 changes lie outside the forbidden scope and start from reviewed
    // bytes whose comment-free text names no KRX; its 1 additions lie outside it and name no KRX outside comments.
    internal const val S1028_PARENT = "3c6f2589b8649ec56efe4eac0f0f595399c8d898"
    internal const val S1028_DECISION = "6a9c81f63a315e05f5e96ef0dc2284044ba94e45f7682b97c2e6a3a8bbd4a2e8"
    // S10-29 S6 scope decision (R4c/S10/s10_9/release_review/decision_s1029_s6_scope.r1.md). UI polish r4:
    // 0 changes to forbidden S6 surfaces. Its 9 changes lie outside the forbidden scope and start from reviewed
    // bytes whose comment-free text names no KRX; its 3 additions lie outside it and name no KRX outside comments.
    internal const val S1029_PARENT = "7f19cb33e6e48e99a744774d06312f71c835eb6b"
    internal const val S1029_DECISION = "9b09ee87d2b9f06dd778050088cc9ad3474e2fa47a2c32b312303407ba213979"
    // S10-30 S6 scope decision (R4c/S10/s10_9/release_review/decision_s1030_s6_scope.r1.md). UI polish r5:
    // 0 changes to forbidden S6 surfaces. Its 13 changes lie outside the forbidden scope and start from reviewed
    // bytes whose comment-free text names no KRX; its 0 additions lie outside it and name no KRX outside comments.
    internal const val S1030_PARENT = "1a5794e7fc8cb0ea2f824c48d1948e55ea9e6839"
    internal const val S1030_DECISION = "cc901ab5ec07cf7518634f6336bf9fd40abd4609d1b7303a6f4677936a8c9f40"
    // S10-31 S6 scope decision (R4c/S10/s10_9/release_review/decision_s1031_s6_scope.r1.md). UI polish r6:
    // 1 change to a forbidden S6 surface, MainActivity.kt, under one exact core exception with its comment-free KRX lines
    // pinned and unchanged. Its 16 other changes lie outside the forbidden scope and start from reviewed bytes
    // whose comment-free text names no KRX; its 1 additions lie outside it and name no KRX outside comments.
    internal const val S1031_PARENT = "8f83ed243ded10f0f3ac1d4d247877dd1bc6f0dd"
    internal const val S1031_DECISION = "5ff8599cece1e1c0cc270c359f6456f3c75c238e40769516a7f2bd50de6cc6cf"
    // S10-32 S6 scope decision (R4c/S10/s10_9/release_review/decision_s1032_s6_scope.r3.md). UI polish r7:
    // 0 changes to forbidden S6 surfaces. Its 2 changes lie outside the forbidden scope and start from reviewed
    // bytes whose comment-free text names no KRX; its 1 additions lie outside it and name no KRX outside comments.
    internal const val S1032_PARENT = "e420fab4334568f85575c31a5db4678566b226e2"
    internal const val S1032_DECISION = "1986010eed2473f40ca7da2b88133d90497c93df9d80a2a91c606134d2bfa431"
    // S10-34 S6 scope decision (R4c/S10/s10_9/release_review/decision_s1034_s6_scope.r1.md). UI polish r8:
    // 0 changes to forbidden S6 surfaces. Its 3 changes lie outside the forbidden scope and start from reviewed
    // bytes whose comment-free text names no KRX; its 0 additions lie outside it and name no KRX outside comments.
    internal const val S1034_PARENT = "07be1d5275ecda0c48fe71e02b11f1b70cc922cf"
    internal const val S1034_DECISION = "41f17b7f19d62b3d7a757905d6dbe98f1c691c67779cf91d4b98407ef87de950"
    // S10-35 S6 scope decision (R4c/S10/s10_9/release_review/decision_s1035_s6_scope.r1.md). KRX K1, approved by the user on
    // 2026-12-15: 6 changes carry one exact core exception each with their comment-free KRX lines pinned (the lines
    // change in 6 of them): the forbidden S6 surface TopicSessionCoordinator.kt and 5 paths outside the
    // forbidden scope that name KRX after this unit. Its 2 other changes lie outside the forbidden scope and start
    // from reviewed bytes whose comment-free text names no KRX; no path is added.
    internal const val S1035_PARENT = "df97668b5a4f5b0631f08093d45d4d3338e87d24"
    internal const val S1035_DECISION = "abca1e2cda151abca677c832bdc730da5c289930f56acf5395bec5ed6354b3aa"
    // S10-36 S6 scope decision (R4c/S10/s10_9/release_review/decision_s1036_s6_scope.r1.md). KRX K2, Claude·Codex under the user's
    // delegation of 2026-12-15: 2 changes carry one exact core exception each with their comment-free KRX lines
    // pinned (the lines change in 2 of them): the forbidden S6 surfaces GraphV2ScreenStateHolder.kt and
    // ProcessGraphBuilder.kt. No other path changes and no path is added.
    internal const val S1036_PARENT = "6c0a483209984f3b375ec28f02d45f3c9d625403"
    internal const val S1036_DECISION = "68d0f2a641fb5381cf5cac5a91461706cd96fb5b06bab605270511f205379cf0"
    // S10-37 K3a dollar futures alerts (R4c/S10/s10_9/release_review/decision_s1037_s6_scope.r1.md). Each of the nine changed cores and
    // two new paths pins its own KRX lines. Five ordinary links start at reviewed KRX-free bytes.
    internal const val S1037_PARENT = "bdeb13dd336d2956f0745cc2c095b926da3fa06d"
    internal const val S1037_DECISION = "9ed24cedbf3fc7860b26a46ddd8b77bd96f9c51766d2c1c9bb25dc1f8427bad3"
    // S10-38 K3b notification taps (R4c/S10/s10_9/release_review/decision_s1038_s6_scope.r3.md). Four forbidden and two K3a core links;
    // the empty pin belongs to the exact AlertTapEntry link. Two ordinary parents are reviewed.
    internal const val S1038_PARENT = "6911ab927b0a33f7b72dba79f4eddd2e336b065e"
    internal const val S1038_DECISION = "acdfde527c555aead876e4b1efa5543a4b21ec57c843567202a765481e30637e"
    // S10-39 K4 comparison and kimchi alerts (R4c/S10/s10_9/release_review/decision_s1039_s6_scope.r5.md). Each of the eight changed cores and
    // two new paths pins its own KRX lines. Four ordinary links start at reviewed KRX-free bytes.
    internal const val S1039_PARENT = "e8980ea83dae57261bc4d3be76bfab7db5be1721"
    internal const val S1039_DECISION = "4f6b84c3c6b5afd0af6c5bd32f200ae574c77de8e3931067ee92adaa2136fa12"
    // S10-40 paid alert card rework (R4c/S10/s10_9/release_review/decision_s1040_s6_scope.r1.md). Five cores continue their last core links and
    // pin their own KRX lines. Five ordinary links start at reviewed KRX-free bytes; one KRX-free addition.
    internal const val S1040_PARENT = "b2a90a9e56a864932048860d337f868619a2210b"
    internal const val S1040_DECISION = "12d9ba28e7783e801227b28d0b739111270f7d5a2674f22aec43fac2f1f6f6fc"
    // S10-41 table timestamp excludes the dollar index (R4c/S10/s10_9/release_review/decision_s1041_s6_scope.r1.md).
    internal const val S1041_PARENT = "f447f377bbb86da22aa09687540d60bd34699b09"
    internal const val S1041_DECISION = "5b7b376aa310d73c2e6ddafd1135961422d24fc2960ac6fba13492912b50b02a"
    // S10-42 ciMinified-only C4 diagnostic in the coordinator (R4c/S10/s10_9/release_review/decision_s1042_s6_scope.r3.md).
    internal const val S1042_PARENT = "037320ee55105b0c2c2dfe954f5da2cf439837a3"
    internal const val S1042_DECISION = "16a8a7567e35ad268a8ddd8db3cd6dbbd1c93005dac3fc95ef2c657d3be219bf"
    // S10-43 paid alert row spacing and iOS-sized history sheets (R4c/S10/s10_9/release_review/decision_s1043_s6_scope.r2.md).
    // Four cores continue their last core links with unchanged KRX lines. Two ordinary links start at reviewed
    // KRX-free bytes; no addition.
    internal const val S1043_PARENT = "1cc240027b8510895c65290aa31c4dc578cde68a"
    internal const val S1043_DECISION = "2225a634bc93e247bbc74cd1596e749536bfc610f3566b6734b288ae172a74c0"
    // S10-44 paid tether, kimchi and comparison alert rows at the bank row's height (R4c/S10/s10_9/release_review/decision_s1044_s6_scope.r2.md).
    // Two cores continue their S10-43 core links with unchanged KRX lines; no ordinary change, no addition.
    internal const val S1044_PARENT = "b7daee6ea366446917dc8205baa3b0fa74bb1bf1"
    internal const val S1044_DECISION = "2d876b319313e923b2f0250a5e1e245ac442c29e888b5a4a411c5209ad4c9734"
    // S10-45 the graph's KRX series under the rate row's label (R4c/S10/s10_9/release_review/decision_s1045_s6_scope.r1.md).
    // One core continues its S10-28 ordinary link from KRX-free bytes; no ordinary change, no addition.
    internal const val S1045_PARENT = "33012f790d1ad6622ed844e8534ef27fa8ad4ac0"
    internal const val S1045_DECISION = "732123c44af1c497fea389dee69a5bd219b316e34f63f97eee3b12ce5f77117e"

    internal const val B05P1_PARENT = "b99cbfdf1f40a3a7a97424e1f32952a2cef0067a"
    internal const val B05P1_DECISION = "4ff0d19d6815581b7dc19fd145ee75b91e4602e7fcda04835c4399c2d332cd03"
    // B12-ON the KRX switch, the foreground return and the KRX series' colour (R4c/release_h/krx_on/b12_bb_binding_r1/binding.md).
    // Eight cores and one KRX-free addition; no ordinary change.
    internal const val B12ON_PARENT = "3fd6c4fb20cd6143a1b07a481ee6c562eb734bb5"
    internal const val B12ON_DECISION = "98a0e58f33b6edecd82f3a1d36fc136afa077ed46a3b7e293e526af3bcfb43b8"
    // S10-47 the tap on a comparison notification with a 달러선물 leg (R4c/release_h/krx_on/b14_s1047_binding_r1/binding.md).
    // Two cores outside the forbidden scope; no ordinary change and no addition.
    internal const val S1047_PARENT = "f531b281fa85e864f93b41d4017ba80b6bfb1ac5"
    internal const val S1047_DECISION = "eeebde1d5877d481ca326aec514901b3c4c1f44ad78910f07b88ee6e7bebdc99"
    // S10-48 the 달러선물 mark and the colour of its chosen cell (R4c/release_h/krx_on/b14_s1048_binding_r1/binding.md).
    // Two cores outside the forbidden scope; no ordinary change and no addition.
    internal const val S1048_PARENT = "79e578a897c52b1fef22668a8897aafc40bc91ad"
    internal const val S1048_DECISION = "9216f0646a2e2e9b6382f9682459232d8e463c59f2a340c858959198e905f2a0"
    // S10-51 the rest of S1 (binding record).
    internal const val S1051_PARENT = "a7b41a5ce8a1166086aa64875d372f8d44f6ec36"
    internal const val S1051_DECISION = "a2b5fdf2db9381fa7d35129f67e2d24a9542a5a3fd4faadf3e1eb552fed1a9d7"
    // S10-52 a restart's one question after its settlement (binding record).
    internal const val S1052_PARENT = "f529808ab4e2b6e71ab6243048968d79fe4d957c"
    internal const val S1052_DECISION = "6eda186dbe4701efb9d7fdcdafbe694b6617c7d3049ca81ce1d99983ba3ba358"
    // S10-53 the first screen's wait (binding record).
    internal const val S1053_PARENT = "be610af63882de50fbbf6592c0932dcd1a8c2337"
    internal const val S1053_DECISION = "dcbff18dd30a7772021270a981920cb08b2da9906ef0cddb45f723e1b5930959"
    /**
     * S10-6's own appendix to the S10-456 decision (R4c/S10/s10_6/decision_s10_6_d0_appendix.r2.md): the five forbidden paths
     * outside that decision's list. Its listed paths and its added files keep [S104_DECISION].
     */
    internal const val S106_APPENDIX = "4a15c28275f2a0d98475d152a009ebe3dad7651344f086363d1f17b80a3ff3fc"

    /** A unit with separate records: its manifest's scope record and the decision records its path exceptions may name. */
    private val separateApprovals = mapOf(
        "S10-4" to (S10_SCOPE to setOf(S104_DECISION)),
        "S10-5" to (S10_SCOPE to setOf(S104_DECISION)),
        "S10-6" to (S10_SCOPE to setOf(S104_DECISION, S106_APPENDIX))
    )

    private fun approvalMatches(id: String, manifestRecord: String, exceptionRecord: String): Boolean {
        val (scope, decisions) = separateApprovals[id] ?: return manifestRecord == exceptionRecord
        return manifestRecord == scope && exceptionRecord in decisions
    }

    /**
     * An exact addition in one unit. S10-37 and S10-39 each pin two KRX-bearing additions outside the forbidden scope. A null [krxLinesSha256] keeps the KRX-free rule;
     * a non-null one pins the comment-free KRX lines instead, and only while this addition is the path's last link
     * (P3i-1 decision `R4c/S10/p3i/decision_p3i1_s6_added_krx.r1.md`: one link, PurgeSettlementEngine.kt).
     */
    data class AddedException(val unitId: String, val sourceParent: String, val approvalRecordSha256: String,
        val path: String, val to: String, val krxLinesSha256: String? = null) {
        fun matches(id: String, unit: JsonObject, candidate: String, hash: String, existed: Boolean): Boolean =
            !existed && id == unitId && sourceParent == unit.string("source_parent") && candidate == path &&
                hash == to && approvalMatches(id, unit.string("approval_record_sha256"), approvalRecordSha256)
    }

    val ADDED_EXCEPTIONS = setOf(
        AddedException("S10-51", S1051_PARENT, S1051_DECISION, BASE + "data/entitlements/FreshPremiumRequests.kt",
            "c693bf4ea8c746ed2b6ff98138e682267637f380cbfe49c1c26ccc7a90fec20f"),
        AddedException("B12-ON", B12ON_PARENT, B12ON_DECISION, BASE + "data/entitlements/ForegroundReturnStream.kt",
            "a99ffd0a65bfefb3ced0408fb90f05c7b31a36a1b0b40b9b398660641806fd11"),
        AddedException(unitId = "S10-39", sourceParent = S1039_PARENT, approvalRecordSha256 = S1039_DECISION,
            path = BASE + "data/alerts/ComparisonAlertKrxPolicy.kt", to = "f640e17cc88d2b991b9044c1731855fd070cc64a401af5208e5aed30d9fdfe20", krxLinesSha256 = "59e9578ae79cb8960b0f413501cdd54e83fb27ca9aba5df557fa04c434653b58"),
        AddedException(unitId = "S10-39", sourceParent = S1039_PARENT, approvalRecordSha256 = S1039_DECISION,
            path = BASE + "ui/alert/ComparisonKrxDisplay.kt", to = "89293c480bd22376b24a3f148b9df53d65f68babf929d4b91223365a7a3c6114", krxLinesSha256 = "cd547d24ebcd9eccb899113da8d5350d26f4eda1b0003f548810d8abaf3a46f1"),
        AddedException(unitId = "S10-37", sourceParent = S1037_PARENT, approvalRecordSha256 = S1037_DECISION,
            path = BASE + "data/alerts/SourceAlertKrxPolicy.kt", to = "09ecb84f3be3529ef169618ce59ce2561701f0db13d8dedcf04c3c81e49e9f48", krxLinesSha256 = "083b9b35ff6cbdb40b701b0a4cce224e1d7b7777d2865a87274cd8fc83fb8c8f"),
        AddedException(unitId = "S10-37", sourceParent = S1037_PARENT, approvalRecordSha256 = S1037_DECISION,
            path = BASE + "ui/alert/SourceAlertTabScope.kt", to = "9f307867a4c3ab68a9cb21fdfb277b7d4f87451f2002722f31479f70ac4d8397", krxLinesSha256 = "f5da746b10e5e040a9dec537d867dcbc25bfd647f6d71812d72d0f32e1cebd01"),
        AddedException("Ordered-Activation", ORDERED_PARENT, ORDERED_DECISION, BASE + "di/AccountDeletionModule.kt",
            "c91a5c16a161abb0c646f2300cc5d7a47288124fded63e23047979ced1dcbb32"),
        AddedException("P3i-6b", P3I6B_PARENT, P3I6B_DECISION, BASE + "data/entitlements/AccessRestartCoordinator.kt",
            "febd1314e69b086d5ff6402ee12f3f2c617f8c5b5990b9b270015eb39903b5f8",
            krxLinesSha256 = "e9edbe66e8ce4fcb5e43cfee5e1490bbd9c86624cdc443f8c1e8943782b9170e"),
        AddedException("P3i-6b", P3I6B_PARENT, P3I6B_DECISION, BASE + "data/entitlements/DeletionSettlementOwner.kt",
            "c9f20ae06370f7f163c53cb3cdfaf95e711d45e8cb10cbb50865beed888c0428",
            krxLinesSha256 = "3772be9ab977e8660ac08b120e0638770dfa71d033dd4a53c8a030f2c89c689c"),
        AddedException("P3i-6b", P3I6B_PARENT, P3I6B_DECISION, BASE + "data/entitlements/purge/DerivedHereSettlementKeepPort.kt",
            "84a0111187d54e4d73e436df22823a9b4e890c9eab890961ca79216b39d2b864",
            krxLinesSha256 = "769b5b04de341e0549f155a8b2c99efa6df9f97fa6e903b63998c4b7bc65b7c9"),
        AddedException("P3i-6b", P3I6B_PARENT, P3I6B_DECISION, BASE + "data/entitlements/purge/KnownRowKeepSettlement.kt",
            "a2ad79174866d40a0d379d395f64c5ff3babe1f78b9fbd446bd23622962e49d9",
            krxLinesSha256 = "7b6e269a107746727bdcb831829f4aa246e79f718c4db954e391717572f956c4"),
        AddedException("P3i-6b", P3I6B_PARENT, P3I6B_DECISION, BASE + "data/entitlements/purge/SettlementAxisExecutor.kt",
            "b43ea13b9dd35f4e3e7f9843aae030c2d995e1102703206616ba0ea419a3caa6",
            krxLinesSha256 = "6759275cfba227a866cad8b3b4c8d844e1970b825d0d5c93f21508d85291cfff"),
        AddedException("P3i-6b", P3I6B_PARENT, P3I6B_DECISION, BASE + "data/entitlements/purge/SettlementPassHold.kt",
            "07e60e36b14827b26704290b7c79cadba0dd9ac75489eaeb3b04e018c88fffe0"),
        AddedException("P3i-6b", P3I6B_PARENT, P3I6B_DECISION, BASE + "di/SettlementModule.kt",
            "8cbbeaf8c5c32d085adfb8e47af8ba213852b239277a3549b0c856cb8ce38764"),
        AddedException("P3i-6a", P3I6A_PARENT, P3I6A_DECISION, BASE + "data/entitlements/purge/PurgeSettlementRunner.kt",
            "2d1766c0aa272d7dfee4ca5dd7c75ecc5ff550318c6c257d653e2db308fc3ce0"),
        AddedException("P3i-5b", P3I5B_PARENT, P3I5B_DECISION, BASE + "data/entitlements/purge/GraphSelectionDeletionPurge.kt",
            "64f740ce0776342c7df3c7de5e0287a4e12012918663861538718c0d453cdc55"),
        AddedException("P3i-5b", P3I5B_PARENT, P3I5B_DECISION, BASE + "data/entitlements/purge/OwnedPreferenceDeletionPurge.kt",
            "bfe45be0dc85e7aead3f583d4292a10657be67c55f0eb9c9773b44f785b880fc"),
        AddedException("P3i-5a", P3I5A_PARENT, P3I5A_DECISION, BASE + "data/entitlements/purge/DeletionPreferencePurge.kt",
            "94e44efb50ff3942a7a3031db9c634ebcb675bb827fa61953ec42635c142deb1"),
        AddedException("P3i-3", P3I3_PARENT, P3I3_DECISION, BASE + "data/entitlements/purge/DerivedHereAdapters.kt",
            "66b666e8a9e2f934c49d5c0ea6a38adfe64c9b93110708917729883ec99bae11",
            krxLinesSha256 = "3d9b9dea2fd4cf05ad93f7dff168c10f916fdcd60b66b9282b8f1382470b1e58"),
        AddedException("P3i-1", P3I1_PARENT, P3I1_DECISION, BASE + "data/entitlements/purge/PurgeSettlementEngine.kt",
            "ddb010bc315e84c4c6023646df6e59585956feb1f6167d3990e9138f086b9e91",
            krxLinesSha256 = "0b5b33a769c80a55a53f93911c465d14a83d27d12982db1ea8eefaf4754674f2"),
        AddedException("S10-6", S106_PARENT, S104_DECISION, BASE + "data/auth/FirebaseDeletionAdapter.kt",
            "1fe8b99ddee5d946d83683abd8a3a8e098d45c9cad8c56ec6345a2352c8dec78"),
        AddedException("S10-6", S106_PARENT, S104_DECISION, BASE + "data/entitlements/AccountDeletionCoordinator.kt",
            "f6b13a0032d91006e93d066b66632f4ecf566b160c46cae469208b66cc0ec403"),
        AddedException("S10-6", S106_PARENT, S104_DECISION, BASE + "data/entitlements/DeletionFinalizer.kt",
            "1328905f8cc128e46dca7965b1b72bd8e5b38ba401a3a3ad5ba193d95c938958"),
        AddedException("S10-5", S105_PARENT, S104_DECISION, BASE + "admission/DeletionGate.kt",
            "73fc06666c9fc6e437d58b45ebb14907efacec914f86cfe9105d980aed3c31a7"),
        AddedException("S10-4", S104_PARENT, S104_DECISION, BASE + "data/entitlements/DeletionRecordStore.kt",
            "93f105f3194cc5e07c7da27d5412c045853d54a520fbf2e9a784fdc6a8bc594b"),
        AddedException("S10-4", S104_PARENT, S104_DECISION, BASE + "data/entitlements/DeletionRecord.kt",
            "8133dea4f91e9e1b29796362a4e08337d444ca8f4130de92fb3eef9cb2581d42"),
        AddedException("S10-4", S104_PARENT, S104_DECISION, BASE + "data/entitlements/DeletionAuthorizationSource.kt",
            "d8d8e6d6bc42088098759f2e13a6a35286980a49fcaf1b3f4acae33d9effb71f")
    )

    val CORE_EXCEPTIONS: Set<CoreException> = setOf(
        CoreException("S10-53", S1053_PARENT, S1053_DECISION, BASE + "ui/screen/RootScreen.kt",
            "6b401e9fc4a00a42dd7309a59540122684b4617728739dd3814971dbfa27e23d",
            "50f1b438980f4cb40e281aa0b7b45bd0813ade4887f46dacfaa65fb7716ffa52",
            "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855"),
        CoreException("S10-53", S1053_PARENT, S1053_DECISION, BASE + "ui/screen/RootViewModel.kt",
            "0a1e22c599c6a3aa266acacbfdcb336f3309cabd3a28c6f4ece404b2e22a3093",
            "e69c3d868bf6c0919244aec4a853a9bf1a18845576ff8434e3cfc8eac1363f05",
            "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855"),
        CoreException("S10-52", S1052_PARENT, S1052_DECISION, BASE + "data/entitlements/PremiumAccessCoordinator.kt",
            "6ecbe5a934aa10de744e3cf0812dd7f2304db2c2c20b8ac88464435d80023d90",
            "1f03c192378958900022923157b72acd759a38c999316d513fbc622a7f775469",
            "eea0e37bf371f8d811d4cd1c0480bd87cc358182f63ad2f77ebd7989abcc09d5"),
        CoreException("S10-51", S1051_PARENT, S1051_DECISION, BASE + "data/alerts/AlertFamilyRefresherRegistry.kt",
            "e1a5866a1390f1b65151124a4992d55de488779ff078f7415153bda3bd514674",
            "c038a55140af8401d9745161643441cf55b73f4b91c0a5980242c1879e8adf2b",
            "e5615d68c8be15438707e4d2fc5a3f9b9748e289b416c52573c48b679d56bac7"),
        CoreException("S10-51", S1051_PARENT, S1051_DECISION, BASE + "data/entitlements/PremiumAccess.kt",
            "56f7b382495b0f2d4d385d5a513d21030d2fded093dc0a05641241b7ef7ae51c",
            "c257e56f666a5d3ed30978ad0967d9ced4456fc907f11acf1a6d0d2730e64d9a",
            "c8ee1e7f1b7c4a96b9bcb46586c125e2f5a76826e1cf3ca22c271babfd934f48"),
        CoreException("S10-51", S1051_PARENT, S1051_DECISION, BASE + "data/entitlements/PremiumAccessCoordinator.kt",
            "4c237eb8b1fd289a3618ddfd6da619b09e929dab05838edfd620f455d7b30a9a",
            "6ecbe5a934aa10de744e3cf0812dd7f2304db2c2c20b8ac88464435d80023d90",
            "eea0e37bf371f8d811d4cd1c0480bd87cc358182f63ad2f77ebd7989abcc09d5"),
        CoreException("S10-51", S1051_PARENT, S1051_DECISION, BASE + "data/entitlements/PremiumAccessReducer.kt",
            "9cb79eccc12a596c433f4f915f46a3bac425a8b6c6107ee3edd46f2a8bb7bea5",
            "64f629bde7dbf9eed77e615c59b3e772265eb75c97b70118d2ce3e6c49d66bdc",
            "3dd49951b83d1dd0de0b5b95e8d967d1e1ef162e2b7c212c3458f626b4e0402d"),
        CoreException("S10-51", S1051_PARENT, S1051_DECISION, BASE + "data/entitlements/RecheckSchedule.kt",
            "8e66aff42e972c48b16436df63413659458c7edd8792d47d4c8a0c5acf66b8a0",
            "31101964d80dd752ca7700b45d9bb1238db7317e13cbe1dcbc6cc06429733abe",
            "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855"),
        CoreException("S10-51", S1051_PARENT, S1051_DECISION, BASE + "data/entitlements/TopicAccessSnapshot.kt",
            "c4755d13f38c47e16b442c60ec53f594b6bfe9c00c5cc052de1c8488509780dc",
            "0eeb175ab98b54c83e5b43f87e8cae7979636bb3afc8b8e029a4d8e36eccdc1a",
            "1d4ab7ff4b290c0ab1f6bc09597df337ef8320aaac0b45b33bc5c3764773fbda"),
        CoreException("S10-51", S1051_PARENT, S1051_DECISION, BASE + "data/remote/AuthenticatedApiService.kt",
            "500e8d93f1163c301878df1f7db17b1ce03b1ccabde8e2f6a73edb3770a0133e",
            "46bbc5897cc321dfce1095fac7b507a20424809536f32f3fd6fa79449c6dc2f8",
            "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855"),
        CoreException("S10-51", S1051_PARENT, S1051_DECISION, BASE + "data/remote/AuthenticatedTransport.kt",
            "6447a42f2597287cb70f2c813c7fb0870ee819bf8e6f8342aa3e2b88c8e0ef1f",
            "06ad681afb75c4f49c2ce07224cd22cc6025ef3559d92dc7290f56a360c05804",
            "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855"),
        CoreException("S10-51", S1051_PARENT, S1051_DECISION, BASE + "data/remote/dto/EntitlementsResponse.kt",
            "92c2fa0a46ab0248a106db187be20eafd5f59c7e3ff34d32705be3f9a1e32b53",
            "76e63b8dba258cc157f3dcc60be3091ecb808a5cf00997ffba6856fcf6262019",
            "a93302b04cd32725f9f17b740d99feb41e4dd704702f373d186c45d7b41a4265"),
        CoreException("S10-51", S1051_PARENT, S1051_DECISION, BASE + "data/remote/dto/GraphV2Response.kt",
            "ad7df34a23e9aceaa13d329ab196b6fb8eb2ba7d851f8aefa6d3fd4415f47e5d",
            "6c4cd7397694083450cb51ac2dda5e980827bcb6a22ef9a6d56378cc07974d68",
            "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855"),
        CoreException("S10-51", S1051_PARENT, S1051_DECISION, BASE + "di/NetworkModule.kt",
            "f334caaa8c667fc52bb86dbaa260d19425b7b7f5e7292c22a3e4b37cebd9c47c",
            "54598c8e096c675002dc7df916157bb7e19a1321aae482245aac99ae384efd21",
            "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855"),
        CoreException("S10-51", S1051_PARENT, S1051_DECISION, BASE + "service/ApiPushDeviceServer.kt",
            "be591d9af65c37ac1be9663354859a48db2fa04a76925b59e83859d9918706bc",
            "22c4579c80bb1862820b596e614b2955a25742d6785cb90726fbb46266e71abd",
            "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855"),
        CoreException("S10-51", S1051_PARENT, S1051_DECISION, BASE + "service/FXiMessagingService.kt",
            "d30377d73f23538bfd6bd59df3731fcd5aafd5f8e91955d7555c2179a0c27099",
            "d5be8c417863da123d824be29aba14aa3ff18331000f37ad19c5db5d9d0b3407",
            "08e142a551e0e47752a09853de243aa65b727b5863c75171d1cb7157ece13d02"),
        CoreException("S10-51", S1051_PARENT, S1051_DECISION, BASE + "service/NotificationCapabilityMonitor.kt",
            "f45dcdcb6062680829c73462572794ba50519d3b56d5ec0bcf56b081b60eb97e",
            "3ebaae3a359521046fb12de9e3e2a7326d0c5bf81b3d12155747ecfc854b108a",
            "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855"),
        CoreException("S10-51", S1051_PARENT, S1051_DECISION, BASE + "service/PushNotificationManager.kt",
            "3c4f6a9c15f9bfa060ace7a0e571ad81f3c27694f86e53bf892c9407fd82bedb",
            "2378ed3c2743fd9f8b9c9b886c94acbbd03b808d15645d4c181decf6f1a28e05",
            "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855"),
        CoreException("S10-51", S1051_PARENT, S1051_DECISION, BASE + "service/PushRegistrationCoordinator.kt",
            "77f896c2cb0a47681286ee05b66fa49f02077bb112df4f5d94b4c8c42c474f31",
            "15b5462dc2f1130176299ccf11b2eb5a4d6575ecce3a43262eb4c1ccfa542013",
            "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855"),
        CoreException("S10-48", S1048_PARENT, S1048_DECISION, BASE + "ui/alert/ComparisonSourceGrid.kt",
            "31506c33b647f0ab3470aa0a82b5610f7da0d406172dd1cf63ce66816d10c54b",
            "880507f4b0d6062fe06a315516f68e5f6a7653d3abbd2572e91ad9020a80da80",
            "a76b1518efd74551b58e5601996823c2efeb28479871883f7115a2c2885b174d"),
        CoreException("S10-48", S1048_PARENT, S1048_DECISION, BASE + "ui/components/SourceIcon.kt",
            "31ab20a88244cb389fdf4282ac2167ab18ac10621e0abe6ac8919f514e7d60b8",
            "022127496a046d0a3273e46a5245442d653828f1212f5a7f839d27efe4fd83cf",
            "174d4f74f85cbc353b9cacfc6623bdc81515c2f1a477ba99df170eab874a10c0"),
        CoreException("S10-47", S1047_PARENT, S1047_DECISION, BASE + "data/alerts/AlertFamilyRefresherRegistry.kt",
            "310e047908e2ce05a455c7b536d886d11ceecb4eaeec1b241a7df6690a552641",
            "e1a5866a1390f1b65151124a4992d55de488779ff078f7415153bda3bd514674",
            "e5615d68c8be15438707e4d2fc5a3f9b9748e289b416c52573c48b679d56bac7"),
        CoreException("S10-47", S1047_PARENT, S1047_DECISION, BASE + "data/alerts/ComparisonAlertSettingsOwner.kt",
            "15ae7e6a8a4d048fdf9a4513eee6061b06a9bd14ba0e60265ad2e2fcd909aa68",
            "7bde14e41658904864f43cd3f6e9b56f47c698c4beb4ad36b96704a1c61852f7",
            "b03226bd58af9f8989f90e86debc2b75d3c7f1843f2311c4198c5ba1326efe6f"),
        CoreException("B12-ON", B12ON_PARENT, B12ON_DECISION, BASE + "data/entitlements/AuthAccessBinder.kt",
            "e4366c4ddc512defe89fe38de2433acf55792e7c1114101ba3ce2c784e230a9b",
            "bedc7073827a064936fba84547d14e09c0d66cefca6e9ecd91bc37de64ba3974",
            "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855"),
        CoreException("B12-ON", B12ON_PARENT, B12ON_DECISION, BASE + "data/entitlements/EntitlementsSource.kt",
            "57c10294a2a17f023e4fb98a3eff29b3989fab4595f42310aee937b4d87dbfb7",
            "9566742e1d327669ecee54a5ee4077b39db673053c8c40b3e27dfd9222eeb64c",
            "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855"),
        CoreException("B12-ON", B12ON_PARENT, B12ON_DECISION, BASE + "data/entitlements/PremiumAccessCoordinator.kt",
            "a19beb217301b2f5490f6ce17f08becabe46bc3b2a508b3bda1eb598162452ac",
            "4c237eb8b1fd289a3618ddfd6da619b09e929dab05838edfd620f455d7b30a9a",
            "eea0e37bf371f8d811d4cd1c0480bd87cc358182f63ad2f77ebd7989abcc09d5"),
        CoreException("B12-ON", B12ON_PARENT, B12ON_DECISION, BASE + "data/entitlements/RecheckSchedule.kt",
            "4a38a1967886194c2d38c6ae2d02b0e6ae6759d6d6fff6cf282d9bc01ea8ecf1",
            "8e66aff42e972c48b16436df63413659458c7edd8792d47d4c8a0c5acf66b8a0",
            "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855"),
        CoreException("B12-ON", B12ON_PARENT, B12ON_DECISION, BASE + "di/EntitlementsModule.kt",
            "bef9b1b6773fb4d02849268906c417bd86c12d0140ce097f1254c115bc7709be",
            "cb0fb558ce8907d63a845543ac4cfd3c4d239ac1d996cbe6518e21983eacd718",
            "7c1e6eca9ea82fe6d049379ccc9e4e62188b94c2d0ceb9f5719c09b1d7383d41"),
        CoreException("B12-ON", B12ON_PARENT, B12ON_DECISION, BASE + "ui/graph/GraphSeriesStyle.kt",
            "161b5fe3c114e3936f8c078685d1684eebc7e9a7e58bd33c1624497e5823b9bd",
            "57a77b69907a312e0d6bcac2ba88d85adf660f48ade70f01f06b1668e553ce6c",
            "0871dfd563ad8fc737fc00fbbd87df6e89196f5707678aa76ce68c5fb571793c"),
        CoreException("B12-ON", B12ON_PARENT, B12ON_DECISION, BASE + "ui/rates/KrxRateRowProjection.kt",
            "9704adc4857d7e75422eba7726a99892f365c3ec7e5da2692eb70aff4f6f5e26",
            "6f5f0ecdf4baf79f54057ae0af922ab606c66b40507f61ed8146957aced5725e",
            "a4c6188187dc6b5a82ac2857d5dfb3466c9289dc6fd307acac2f3e47d9f2bf69"),
        CoreException("B12-ON", B12ON_PARENT, B12ON_DECISION, BASE + "ui/rates/view/RateBarRow.kt",
            "6c74a4954978c3e36cb352770c3038c54a29e3ffc6209fb049e98211d3c320f0",
            "1da0286821b0c121041006b65badf8d89e7217bc3c9a8abf2afd816859a4dad4",
            "2b3aa144336a851254d3664e8d6cd99be535bd3395c13f404e894b1ed42291a4"),
        CoreException("B05-P1", B05P1_PARENT, B05P1_DECISION, BASE + "data/entitlements/PremiumAccessCoordinator.kt",
            "1e5d6afc0004197e9cdc92eb8fe1cd0302cda2c6a3b95e19ebd23dc252d1e7ce",
            "a19beb217301b2f5490f6ce17f08becabe46bc3b2a508b3bda1eb598162452ac",
            "0a4a00eb92147d5229c916e0220191a6b6c3bbfd8e260f0b20a0e484cadf8052"),
        CoreException("B05-P1", B05P1_PARENT, B05P1_DECISION, BASE + "data/entitlements/RecheckSchedule.kt",
            "0c1bd5cddc2bcf64e60bb1162e3e6a38f49791789d5561b55034bf8982dd6e02",
            "4a38a1967886194c2d38c6ae2d02b0e6ae6759d6d6fff6cf282d9bc01ea8ecf1",
            "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855"),
        CoreException("S10-45", S1045_PARENT, S1045_DECISION, BASE + "ui/graph/GraphSeriesStyle.kt",
            "728459d6b57f85c6ba31b4f1a59b356036d033e0bf1db233d5672b1a84c91eb7",
            "161b5fe3c114e3936f8c078685d1684eebc7e9a7e58bd33c1624497e5823b9bd",
            "420f919a97a169d018394e7064ca6131228f83f8a593ac15ea14f0143c7ef640"),
        CoreException("S10-44", S1044_PARENT, S1044_DECISION, BASE + "ui/alert/ComparisonAlertSection.kt",
            "ecb480d408ef383090f5186d6fb6f05073430e0672814744d233e323eee28270",
            "6487fc44831c060217d4e7168c3440a7cac2a953a563aae9616025d97edc34c4",
            "77754fbca1c3672db5fb4fee96ad54b3db90e153d2191447aff94bc574e890da"),
        CoreException("S10-44", S1044_PARENT, S1044_DECISION, BASE + "ui/alert/SourceAlertSection.kt",
            "b94b63b438c8c57f94bbbb6798f3c79d5656a8544d82e14bd5958024119a1354",
            "29fa5a9b3b9329bd31e9094f2d13a4934a90ab313ebda9a6a1e373083a0e5b8c",
            "383cf880bebbd0364d1d559ec1f001ab5d2143b76b32e49bb58de8359bd3ffe9"),
        CoreException("S10-43", S1043_PARENT, S1043_DECISION, BASE + "ui/alert/ComparisonAlertHistorySheet.kt",
            "c536fc052065c942441919d5fd9e8128ce85d997f29653f04314b6750eea357f",
            "19cde7ef33cd82274ca36489d063825cca7e22ae78b2e1e61e83bfa31906739c",
            "200f06ed9a87e85dd5b67ea176787a261eb505deb51fe442c8509335e48edc83"),
        CoreException("S10-43", S1043_PARENT, S1043_DECISION, BASE + "ui/alert/ComparisonAlertSection.kt",
            "ee1bda75886db84caea187bafd0aa3c020c5b088e9ab952bcd6a08110b547989",
            "ecb480d408ef383090f5186d6fb6f05073430e0672814744d233e323eee28270",
            "77754fbca1c3672db5fb4fee96ad54b3db90e153d2191447aff94bc574e890da"),
        CoreException("S10-43", S1043_PARENT, S1043_DECISION, BASE + "ui/alert/SourceAlertSection.kt",
            "e235197c19e3980d56f80ee4536a8c592c2a11939f8e6de0f06522005dc218fe",
            "b94b63b438c8c57f94bbbb6798f3c79d5656a8544d82e14bd5958024119a1354",
            "383cf880bebbd0364d1d559ec1f001ab5d2143b76b32e49bb58de8359bd3ffe9"),
        CoreException("S10-43", S1043_PARENT, S1043_DECISION, BASE + "ui/alert/SourceHistorySheet.kt",
            "54a0857df120eb1ad3ef928dc07747362b9c89bb67a2c95081ae16d748cc2053",
            "b3c6ddb6019ade0bf63fe21bcb54a2b4555204c825d6e4d5e46ed82748854b03",
            "a39d90d77f5168d52764ff830a6d48343fa27eb8577bb8cb32f526539c22c7c4"),
        CoreException("S10-42", S1042_PARENT, S1042_DECISION, BASE + "data/entitlements/PremiumAccessCoordinator.kt",
            "086ba7c9dc1acf90274dc7eb4aec3092e66dab41e8fdffc67060d19d902335b7",
            "1e5d6afc0004197e9cdc92eb8fe1cd0302cda2c6a3b95e19ebd23dc252d1e7ce",
            "0a4a00eb92147d5229c916e0220191a6b6c3bbfd8e260f0b20a0e484cadf8052"),
        CoreException("S10-41", S1041_PARENT, S1041_DECISION, BASE + "ui/premium/PremiumTopicPresenter.kt",
            "102efd2069d89185828157772f3a24a2b9a541b866c4812fb06d52a223f5b209",
            "e29e5d63d2bddc31b2fdd479b2adfedea4c7f6d062b2a6daf54fd3abc9b6c4b5",
            "16f9fae4465a42375435e3f8c11baf16f2f54290c7f46784e612d3edf56d43b4"),
        CoreException("S10-41", S1041_PARENT, S1041_DECISION, BASE + "ui/premium/PremiumTopicUiState.kt",
            "4fb7e57a33b45f0bf2214a996003fcb7bd9485e927dc22e608b3bb0b796b3e76",
            "07e2ca905b659dcea5ca8efaa71565790f1d9ceb72bd48da265b9f859dab8e2a",
            "dcb582ee501cd52e952e8925d260a695488543adde31dbe55e97b8bccec33b02"),
        CoreException("S10-40", S1040_PARENT, S1040_DECISION, BASE + "ui/alert/ComparisonAlertSection.kt",
            "dd374a217f70d8cbf6d750b9e6ed5b38c2d265b9062e2d802153d91e2874f28d",
            "ee1bda75886db84caea187bafd0aa3c020c5b088e9ab952bcd6a08110b547989",
            "77754fbca1c3672db5fb4fee96ad54b3db90e153d2191447aff94bc574e890da"),
        CoreException("S10-40", S1040_PARENT, S1040_DECISION, BASE + "ui/alert/SourceAlertSection.kt",
            "d9a1a86655b1a8adbd2880e80de0b6e6e1a427177ee0b1dafe79bd4c6cc3e8ab",
            "e235197c19e3980d56f80ee4536a8c592c2a11939f8e6de0f06522005dc218fe",
            "383cf880bebbd0364d1d559ec1f001ab5d2143b76b32e49bb58de8359bd3ffe9"),
        CoreException("S10-40", S1040_PARENT, S1040_DECISION, BASE + "ui/alert/SourceHistoryEntry.kt",
            "f4d667efb26964d622cf475465c809bbe018a83ddd84d38a2dd22cbd18626e2c",
            "49b3b9a38f6c855e510271a5f3d3b3fb36dd3f58e6ea79a7594ff84370dfb2d1",
            "7590472850f88ff2dbb2612a6d39a7d4088b27f9b646657b8474a0c45fc88435"),
        CoreException("S10-40", S1040_PARENT, S1040_DECISION, BASE + "ui/premium/view/PremiumTopicRoute.kt",
            "02b4f17f52c541035477310a2c43c35f841a4cdf89da69d653088aaae1028f5f",
            "66f523a5d0783845ed04e7793767733b5fd68078ac6d0afb9dfffec778382a80",
            "6b5e42cf9d8546b05d689318d8bceee984df1cc996b43d3bf248c2c891ff4980"),
        CoreException("S10-40", S1040_PARENT, S1040_DECISION, BASE + "ui/premium/view/PremiumTopicScreen.kt",
            "677f8b7bbd4ecce41043e5a0966fbd69cacf3909e69c0ad24f1e4eafafdfaac4",
            "2bd7d841bc6fdf2d7214235c32e595e4dcf5e3bbcd5fcb2f147bf55be2f19db1",
            "8eeee50d344f940c79296b8b38d9a261e68697691a92468ccd9606af2be4a098"),
        CoreException("S10-39", S1039_PARENT, S1039_DECISION, BASE + "data/alerts/AlertFamilyRefresherRegistry.kt",
            "d410f17548a67b1972a34c9e60aa70d38c09836c4f0f7e96924d2cff46dd87cf",
            "310e047908e2ce05a455c7b536d886d11ceecb4eaeec1b241a7df6690a552641",
            "2407a376decb0c730d291de1f75f671ac95d90f6bb9285c1d4a2807757c916e6"),
        CoreException("S10-39", S1039_PARENT, S1039_DECISION, BASE + "data/alerts/ComparisonAlertSettingsOwner.kt",
            "0d41dd0d431935d5940ea3a4bf33ee8e1567f9c13b63b7d6c39b5ffd11cb281f",
            "15ae7e6a8a4d048fdf9a4513eee6061b06a9bd14ba0e60265ad2e2fcd909aa68",
            "a3e317dd5cd87a6a5ee5073d8440fcc4b0297b4cbaf214a72aeb5d9a1003beab"),
        CoreException("S10-39", S1039_PARENT, S1039_DECISION, BASE + "ui/alert/ComparisonAlertEditor.kt",
            "57f40c4e59f43dbee4a1799471a921c97396a490184f72375e2ca5a7160ae914",
            "52cb49f6db8d7fe6e09bd58ff8428f85638bfd5e620b8e45b4f7b7cb65263101",
            "89999158e8a923f097b701c5cf1a62065e446c09ebdae720ecdba68e97c63884"),
        CoreException("S10-39", S1039_PARENT, S1039_DECISION, BASE + "ui/alert/ComparisonAlertHistorySession.kt",
            "123526bee7a4cfa8c993bb5bf6e2b1a7f2b20728f456d94b757b71752981f186",
            "20c55eb422a5a6c0c45557f554448b00694193ef8a406d736d215e7a6d478a5e",
            "db87a13f6e138660142e63ac3dc4745ec6211e1e60ebfffe34e0320b8170a1e3"),
        CoreException("S10-39", S1039_PARENT, S1039_DECISION, BASE + "ui/alert/ComparisonAlertHistorySheet.kt",
            "75e88450879ed1147a3ad6fdc0f76164c4c95917b54a6b8c7a02c474474fc0eb",
            "c536fc052065c942441919d5fd9e8128ce85d997f29653f04314b6750eea357f",
            "200f06ed9a87e85dd5b67ea176787a261eb505deb51fe442c8509335e48edc83"),
        CoreException("S10-39", S1039_PARENT, S1039_DECISION, BASE + "ui/alert/ComparisonAlertSection.kt",
            "c18da35c476ff6969abcabb27ad0bd30ba54ab8283eab40b5e72e04b49b5cbbb",
            "dd374a217f70d8cbf6d750b9e6ed5b38c2d265b9062e2d802153d91e2874f28d",
            "9bc6df9a1ba7c38838ba651a8b5aa0a5eccf02c327d5f3dfa33908835664cfd8"),
        CoreException("S10-39", S1039_PARENT, S1039_DECISION, BASE + "ui/premium/PremiumTopicPresenter.kt",
            "082dd782b687198a627a856e830f3b31692fe1e3cc8c16e35fe92fbdcb874b11",
            "102efd2069d89185828157772f3a24a2b9a541b866c4812fb06d52a223f5b209",
            "16f9fae4465a42375435e3f8c11baf16f2f54290c7f46784e612d3edf56d43b4"),
        CoreException("S10-39", S1039_PARENT, S1039_DECISION, BASE + "ui/premium/PremiumTopicUiState.kt",
            "15e5354f817329628ca57e476696e6f8aa84d498cb3a769c82ebb0b7dea8d488",
            "4fb7e57a33b45f0bf2214a996003fcb7bd9485e927dc22e608b3bb0b796b3e76",
            "dcb582ee501cd52e952e8925d260a695488543adde31dbe55e97b8bccec33b02"),
        CoreException("S10-38", S1038_PARENT, S1038_DECISION, BASE + "MainActivity.kt",
            "00942fe7305f0f010d713045d45dc4d89ad951d7c2b9deb5ca1c1b7fd9aa3a96",
            "f646f08d1cc55797e6712d02a41c7de498b05cabb15aa9451f080deaf7533690",
            "188e41881a3860382a8ecf83131994721ffee0835a8e81b648007614f268a064"),
        CoreException("S10-38", S1038_PARENT, S1038_DECISION, BASE + "data/alerts/AlertFamilyRefresherRegistry.kt",
            "18bbb0b124929ac671fc323019a85a9e3cae5ecd351eb42256813cc04bce079b",
            "d410f17548a67b1972a34c9e60aa70d38c09836c4f0f7e96924d2cff46dd87cf",
            "5eeb315067c9b97e3eef19f4467fe5760033b0688667b306da0f6ca5847c5464"),
        CoreException("S10-38", S1038_PARENT, S1038_DECISION, BASE + "data/alerts/SourceAlertSettingsOwner.kt",
            "82a146010db9f1ecdc0b43cf274e36d70a985dfe90794102f098835671765836",
            "267ffb877dc4f2630296207a14622c729d36710e4065a2738960d250aa3f3edf",
            "39d26155ee8e5a484816a9945a52f6e4b50fc846f4feab82c2bb1c74dccef693"),
        CoreException("S10-38", S1038_PARENT, S1038_DECISION, BASE + "service/AlertEventBus.kt",
            "134978c796ec28e29e3e0c4e8fd92c67e10d221f9198efbeee0fdfd5f2335f39",
            "c1c011c6846adb3492aea28d8dddc8678269404c251b962fcd4b9e5f41d30ce4",
            "08d1f94f6d8d18839dd6d55b183d3dcbe8cd3e57527b5293d3f259a5e5f7a18b"),
        CoreException("S10-38", S1038_PARENT, S1038_DECISION, BASE + "service/AlertTapEntry.kt",
            "6f92cb2a92bb83fa2dc655e1840559ec0cb07a7e0fefd3a366af4b3d2c431c1e",
            "ac3a2cf6e006d050c3d71935f24892cf07424e13ff88a7192067fc1a6ebdebb4",
            "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855"),
        CoreException("S10-38", S1038_PARENT, S1038_DECISION, BASE + "service/PendingAlertTapOwner.kt",
            "da01e932bcd45dbca4f82cd61aed6a4786e49f2397d8b50aae55f119dc6e9518",
            "2acb10765fe80e7798c22a334190b1eb461f02fdf241e2d0e17688ce444148cd",
            "35ead33dd696a014fb9d544ea9eb36a782e3484861cb3a3981ab488bcd7696d2"),
        CoreException("S10-37", S1037_PARENT, S1037_DECISION, BASE + "data/alerts/AlertFamilyRefresherRegistry.kt",
            "78e003910ff65d0428a8a6ab511f4affcb722432bd2493ffe141a2500f2f9a18",
            "18bbb0b124929ac671fc323019a85a9e3cae5ecd351eb42256813cc04bce079b",
            "1c6dc884fdaff42ebd89d7cea38cd4b2e9840f1a05d8820e90316f18935bd88a"),
        CoreException("S10-37", S1037_PARENT, S1037_DECISION, BASE + "data/alerts/AlertSettingsAccess.kt",
            "6086ddcd3ce4ab3abaa86987e0d48244c017c4ca4a4100ac8b280c022e3bd7b9",
            "2d032e0c68d63baf755168634c265ff7c7fe7876794832ccf40c8c636d6bb649",
            "c3dd417be23697dce834ac32957ee43edbb62def0455592d7356e363f13ec543"),
        CoreException("S10-37", S1037_PARENT, S1037_DECISION, BASE + "data/alerts/SourceAlertSettingsOwner.kt",
            "5add3283e50cce62bd14a3d5a97a5623d73bc4d20411eebfad6ed99ed818cbf8",
            "82a146010db9f1ecdc0b43cf274e36d70a985dfe90794102f098835671765836",
            "ee7d8cd2bcfd3b79470577c969979d17a4979f740e600efde96f750ab6b29b9d"),
        CoreException("S10-37", S1037_PARENT, S1037_DECISION, BASE + "ui/alert/SourceAlertSection.kt",
            "32393861d185004aba6585c292b3b5cc62d2bb7bb5982fc01c4dd6dd8c3d3cfb",
            "d9a1a86655b1a8adbd2880e80de0b6e6e1a427177ee0b1dafe79bd4c6cc3e8ab",
            "383cf880bebbd0364d1d559ec1f001ab5d2143b76b32e49bb58de8359bd3ffe9"),
        CoreException("S10-37", S1037_PARENT, S1037_DECISION, BASE + "ui/alert/SourceHistoryEntry.kt",
            "f1622a226e9d88bae255ad6ea1f168b0199cd37e34a5d4a4b7089fc26bf0f32b",
            "f4d667efb26964d622cf475465c809bbe018a83ddd84d38a2dd22cbd18626e2c",
            "7590472850f88ff2dbb2612a6d39a7d4088b27f9b646657b8474a0c45fc88435"),
        CoreException("S10-37", S1037_PARENT, S1037_DECISION, BASE + "ui/alert/SourceHistorySheet.kt",
            "95a59a53d4b6d09410da4b413ec82c30fcdf7a7679b51a982502d86bc9803abd",
            "54a0857df120eb1ad3ef928dc07747362b9c89bb67a2c95081ae16d748cc2053",
            "a39d90d77f5168d52764ff830a6d48343fa27eb8577bb8cb32f526539c22c7c4"),
        CoreException("S10-37", S1037_PARENT, S1037_DECISION, BASE + "ui/premium/PremiumTopicPresenter.kt",
            "4c6cf17ce972dae197380f16db89c435a622b434fe4f8f181a012b2bb649496e",
            "082dd782b687198a627a856e830f3b31692fe1e3cc8c16e35fe92fbdcb874b11",
            "2f778bb6d1eece826c44f5599e36dadfc5fe540bf2c7d88d2cf92f5b6ff901b7"),
        CoreException("S10-37", S1037_PARENT, S1037_DECISION, BASE + "ui/premium/PremiumTopicUiState.kt",
            "2fc5b0e6d3c068e5bb61a83a55513d94c21760f95db72b5ed61c117fb3093058",
            "15e5354f817329628ca57e476696e6f8aa84d498cb3a769c82ebb0b7dea8d488",
            "91707d2d74555d99872c45c1797d0ab47c5139bf7fde961338e0b01720018e50"),
        CoreException("S10-37", S1037_PARENT, S1037_DECISION, BASE + "ui/premium/view/PremiumTopicRoute.kt",
            "7f5035c7e0dd4477cc52427c62c87f48bbdea19f02f22136c90d9bb8d5fc06b1",
            "02b4f17f52c541035477310a2c43c35f841a4cdf89da69d653088aaae1028f5f",
            "6b5e42cf9d8546b05d689318d8bceee984df1cc996b43d3bf248c2c891ff4980"),
        CoreException("S10-36", S1036_PARENT, S1036_DECISION, BASE + "data/graph/ProcessGraphBuilder.kt",
            "bdabcc24a3b8212c87df1e2ba41f0bf510fd9a18ec9050d187c0f3600401df20",
            "995d7fb2c27023d2d3967400e80d0ece9737bc4dbc9d838c03ef905eef35d69c",
            "e85a0e385ef289d620dfc6c305009730ac07f240ee97400d34d9f78d477a5a67"),
        CoreException("S10-36", S1036_PARENT, S1036_DECISION, BASE + "ui/premium/graph/GraphV2ScreenStateHolder.kt",
            "a5fea5421878da75a9ff34212a0ad74d40c8eb4436d023b6875bae565723eec9",
            "242b7d15e46f9bc46a4c5c33f7e24185c4a92d26aabfcdd1af26a863b18f484f",
            "0cc76856995f7c47517e05bd36c6e3b4840f0bd76d7c4f23e78d916e5de67f4b"),
        CoreException("S10-35", S1035_PARENT, S1035_DECISION, BASE + "data/remote/TopicSessionCoordinator.kt",
            "8bd20b9fbba46c61f595d9ead83a4253f7dd4ed1bcb843b5b50f41e69bdd572a",
            "c59512fb7b5ca97da105d97d6b87fb6b26bdb84404d55c5b456f6a87f240daca",
            "218e51febc45122541127179961df0a7fc1a1baa9031cf7f2a7e71009fefc6a0"),
        CoreException("S10-35", S1035_PARENT, S1035_DECISION, BASE + "domain/model/RateRowRoster.kt",
            "0b6ac169232990f5f0727870198bdf919262731ae7489ac634ed9c7989c3c7ca",
            "5b6787d626d98b9573f5759b31fbc718d6eb86a5d8199a9874eec2caaaa84bbf",
            "d848671827d59bed671c923bbc061bb5f3a77e110e96630322dd1731229d6c37"),
        CoreException("S10-35", S1035_PARENT, S1035_DECISION, BASE + "ui/premium/PremiumTopicConsumer.kt",
            "6ade4553675a693548ae5d00a496e95f27e7d5120ded418e6fe61a832cbcdfaf",
            "44e19f45ae109b9f7538d373732bb15a9792afe5c20fb3a6191ca98034d6bcf7",
            "e938b00925a5c76098b1b76e3ce5bd0cf51e3fd367226b205feb56207c771af5"),
        CoreException("S10-35", S1035_PARENT, S1035_DECISION, BASE + "ui/premium/PremiumTopicPresenter.kt",
            "a383cfe69f287743632906df404362fd5b2496a29844ffcdce3143391dd84554",
            "4c6cf17ce972dae197380f16db89c435a622b434fe4f8f181a012b2bb649496e",
            "85f91b130084d07c1bc22847eb11f74eaf7ce8f4f66ddafbff8d3e7982eac95c"),
        CoreException("S10-35", S1035_PARENT, S1035_DECISION, BASE + "ui/premium/view/PremiumTopicScreen.kt",
            "05d7113ebd7a459cb0bd7606679e4b926f2f168cbe0eee49c14f6da47b60e569",
            "677f8b7bbd4ecce41043e5a0966fbd69cacf3909e69c0ad24f1e4eafafdfaac4",
            "8eeee50d344f940c79296b8b38d9a261e68697691a92468ccd9606af2be4a098"),
        CoreException("S10-35", S1035_PARENT, S1035_DECISION, BASE + "ui/rates/KrxRateRowProjection.kt",
            "998d433859125d8dd0c3093b38d03eee2a2cd98a2138c3a112a1684bd10d4597",
            "9704adc4857d7e75422eba7726a99892f365c3ec7e5da2692eb70aff4f6f5e26",
            "588c1929cc1457f08e20d75df3b454ec07aaa2cc84c3fbd9640dc9040ac9556e"),
        CoreException("S10-31", S1031_PARENT, S1031_DECISION, BASE + "MainActivity.kt",
            "7c5fe6265cb5efc227816d56a9cb7eb048e8c465fdce0285787bd4ebed089fa1",
            "00942fe7305f0f010d713045d45dc4d89ad951d7c2b9deb5ca1c1b7fd9aa3a96",
            "e61ab21d19206fde24d0b2a8d74e0e75def7397c1ac1d3be33f8514b07b725aa"),
        CoreException("S10-21", S1021_PARENT, S1021_DECISION, BASE + "data/entitlements/AuthAccessBinder.kt",
            "a05425c45e3f47bde66d204d700df8878c35dbb41fa8c0aed99d7da93958f72c",
            "e4366c4ddc512defe89fe38de2433acf55792e7c1114101ba3ce2c784e230a9b",
            "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855"),
        CoreException("S10-21", S1021_PARENT, S1021_DECISION, BASE + "data/entitlements/PremiumAccessCoordinator.kt",
            "823a7403a7c67f372c86bbe1c58ec9123fec8814d233e1b2e63648893168e74a",
            "086ba7c9dc1acf90274dc7eb4aec3092e66dab41e8fdffc67060d19d902335b7",
            "0a4a00eb92147d5229c916e0220191a6b6c3bbfd8e260f0b20a0e484cadf8052"),
        CoreException("S10-21", S1021_PARENT, S1021_DECISION, BASE + "data/entitlements/SignOutAttempt.kt",
            "2e22497752c16108073f7571a21000044f66717e8c9a866ad9427b3eefce34e2",
            "c94fdc28f22d545536a9b1c1180011ded91c74165d44cc2bd1805f3f338efb8a",
            "0212024257659f57a0136e830bd25d92e8716df53e1e182920035b73a2dad9ac"),
        CoreException("S10-9-L3", L3_PARENT, L3_DECISION, BASE + "data/entitlements/DeletionSettlementOwner.kt",
            "ce3b7fa6d254457288e19d155633d61a3aa6a9428f21f44dd14f4f1041d03838",
            "87ab87da26984a0f1e2a32d2dc2178fdcec1e1ea91691d0b0acaad1594c49d33",
            "3772be9ab977e8660ac08b120e0638770dfa71d033dd4a53c8a030f2c89c689c"),
        CoreException("S10-9-L3", L3_PARENT, L3_DECISION, BASE + "data/entitlements/PremiumAccessCoordinator.kt",
            "0adbb20e77991b7ac2320ec4d70c71ce6e3187c35a50c813d3b2e44d56225cc5",
            "823a7403a7c67f372c86bbe1c58ec9123fec8814d233e1b2e63648893168e74a",
            "0a4a00eb92147d5229c916e0220191a6b6c3bbfd8e260f0b20a0e484cadf8052"),
        CoreException("S10-9-L2", L2_PARENT, L2_DECISION, BASE + "data/graph/GraphV2DiskStore.kt",
            "5455e33f275ad2a6202730167d9a1f0283b5431cab8b7c641292725c265300a0",
            "d5f7c3724d56da88e563fef240bf3302775877de7da86a3222677e82727f0427",
            "16c9da79d5d200d5f2367bd942cb33422692b88aaa2e31dd5a5f3a409338e7e6"),
        CoreException("S10-9-L2", L2_PARENT, L2_DECISION, BASE + "data/local/TopicLastKnownStore.kt",
            "dbba24fff35877443d85f32d22e37d3ff0ebcc95fdcd15046e56362ed48e2dd6",
            "a31eda1072d7344420e629d94d8ccd0aeaa095430ddd2f2679a03944b5bd848d",
            "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855"),
        CoreException("S10-9-L2", L2_PARENT, L2_DECISION, BASE + "ui/premium/graph/GraphV2ScreenStateHolder.kt",
            "9ea384bbd12059e5550ef1be1957e417b4ed41c2055db47e9d1540db47237dc2",
            "a5fea5421878da75a9ff34212a0ad74d40c8eb4436d023b6875bae565723eec9",
            "bcb9b80cb17402ca6336edb2a5fc13c230378b17b5ed99e237e3004c7f7b024d"),
        CoreException("S10-9-P12", P12_PARENT, P12_DECISION, BASE + "data/entitlements/control/ControlRestartRunner.kt",
            "ed9ae7fd5acaf4ce050e0d61b34cc565cf7c9a3736266d516a0dc559e3218653",
            "042a0e71ea9635b0681635840cc7961a6fdfbdc148bcbe91ada6e482e8a91cff",
            "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855"),
        CoreException("S10-9-P12", P12_PARENT, P12_DECISION, BASE + "data/entitlements/purge/PurgeSettlementRunner.kt",
            "2d1766c0aa272d7dfee4ca5dd7c75ecc5ff550318c6c257d653e2db308fc3ce0",
            "9734de8ce6be2105516bbc51e7d674757dfdfe075ca8bffe920b6c1dc3282ca0",
            "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855"),
        CoreException("Ordered-Activation", ORDERED_PARENT, ORDERED_DECISION, BASE + "data/entitlements/AccountDeletionCoordinator.kt",
            "9f5c80a065e9946b747b30c8c78c8b491e860246231f644719ce1e448cec982d",
            "4ddb3535963cdd2fdc2b2b069aaa231388220facaff5baec763c11b00cfac63e",
            "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855"),
        CoreException("Ordered-Activation", ORDERED_PARENT, ORDERED_DECISION, BASE + "di/EntitlementsModule.kt",
            "b55a39608f33c923b1112653a22bc8908685df8a92b7bc466917a8bae2d25db9",
            "bef9b1b6773fb4d02849268906c417bd86c12d0140ce097f1254c115bc7709be",
            "5f4c513bf47f5f3d8275f977cacf867009fd00d2dddd8ccb64411734c13aaa62"),
        CoreException("P3i-6c", P3I6C_PARENT, P3I6C_DECISION, BASE + "admission/DeletionGate.kt",
            "6fcc983c7d03c3052c022a00fda2d2d0fcaef1ad07f9133eb9c2b23e170ebef6",
            "99bca694ba613cdfe890746d698716bfcb84ee42d5f2af02e136c64296293d48",
            "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855"),
        CoreException("P3i-6c", P3I6C_PARENT, P3I6C_DECISION, BASE + "data/auth/FirebaseAuthTokenSource.kt",
            "8871b96c1a343ec844efaeb5c1835c242ea6060ab9ad8de2b57a754dfe32ddac",
            "3e4e3be28ff216496c24626ce1b355cc15de74eb58bc860ab5586f9e111efe90",
            "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855"),
        CoreException("P3i-6c", P3I6C_PARENT, P3I6C_DECISION, BASE + "data/entitlements/DeletionSettlementOwner.kt",
            "c9f20ae06370f7f163c53cb3cdfaf95e711d45e8cb10cbb50865beed888c0428",
            "ce3b7fa6d254457288e19d155633d61a3aa6a9428f21f44dd14f4f1041d03838",
            "3772be9ab977e8660ac08b120e0638770dfa71d033dd4a53c8a030f2c89c689c"),
        CoreException("P3i-6c", P3I6C_PARENT, P3I6C_DECISION, BASE + "data/remote/TopicRuntimeOwner.kt",
            "87b4030ec0d5cebe051b678b3aa80b0dc6a82be97bbd265634fed3330ce92c9d",
            "5d2f6d3cd148332860c71db1a4fffa68a59d656c8173e6353951f136f0e5eaba",
            "234ddcf3be22830a470b42544091ab75bed096e27e420f9dee5158bc1f307260"),
        CoreException("P3i-6c", P3I6C_PARENT, P3I6C_DECISION, BASE + "di/SettlementModule.kt",
            "8cbbeaf8c5c32d085adfb8e47af8ba213852b239277a3549b0c856cb8ce38764",
            "f0befb42f2ec5e1200a4ff441efa8a57c79512095de8f34547b4ab66ed9425b6",
            "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855"),
        CoreException("P3i-6b", P3I6B_PARENT, P3I6B_DECISION, BASE + "data/entitlements/AccessEpochStore.kt",
            "99b30f7f09d2ea48eab90bb0db89acd0039d69b2007938fd91f286af37d13caa",
            "5e673896f90e53846318fd6aafbdb27e99729adc51fe72ad6e344f1942f9d9cc",
            "2f15f82b021312951ffc56c16d9ad69b99488c7df60dade68579b90e7a1ec45e"),
        CoreException("P3i-6b", P3I6B_PARENT, P3I6B_DECISION, BASE + "data/entitlements/AccountDeletionCoordinator.kt",
            "f6b13a0032d91006e93d066b66632f4ecf566b160c46cae469208b66cc0ec403",
            "9f5c80a065e9946b747b30c8c78c8b491e860246231f644719ce1e448cec982d",
            "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855"),
        CoreException("P3i-6b", P3I6B_PARENT, P3I6B_DECISION, BASE + "data/entitlements/AuthAccessBinder.kt",
            "c1c29faf3b21825dedc3eb501c3ec10749a9a31126797c49d6be77ce7c7f899d",
            "a05425c45e3f47bde66d204d700df8878c35dbb41fa8c0aed99d7da93958f72c",
            "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855"),
        CoreException("P3i-6b", P3I6B_PARENT, P3I6B_DECISION, BASE + "data/entitlements/DataStoreAccessEpochStore.kt",
            "e351c4da9442753aab7f4f22213e547a70277240898b2d6edb29d8d67c910db9",
            "52fcc81f7a70660794e349075c43769f224ad392dade607bc5bfcf0a6323c51b",
            "213340a8faf61f1cf4507ac00fdf9013c4a6c103b2128058d3ee30675ffb698a"),
        CoreException("P3i-6b", P3I6B_PARENT, P3I6B_DECISION, BASE + "data/entitlements/DeletionAuthorizationSource.kt",
            "d8d8e6d6bc42088098759f2e13a6a35286980a49fcaf1b3f4acae33d9effb71f",
            "9d472a345f2cd6e4e0ce686f7888cf2bccb90bc167fb00c1da039ac65978fea5",
            "7cc7d402fe1d1241d586cce0d7d9d8428276e2a6d7d25416e10436799b5282ff"),
        CoreException("P3i-6b", P3I6B_PARENT, P3I6B_DECISION, BASE + "data/entitlements/PremiumAccessCoordinator.kt",
            "a71ec0ba6e7434b8329d117ba925aa966dea58ed250090e59c42c2547d2f4934",
            "0adbb20e77991b7ac2320ec4d70c71ce6e3187c35a50c813d3b2e44d56225cc5",
            "0a4a00eb92147d5229c916e0220191a6b6c3bbfd8e260f0b20a0e484cadf8052"),
        CoreException("P3i-6b", P3I6B_PARENT, P3I6B_DECISION, BASE + "data/entitlements/control/ControlLifecycle.kt",
            "453f62c7572e7232044614fc72b771f4e424856f4b8c0136cb5eac294a4bced8",
            "d0d72c4573702465b309ea1cfd46ec5464966f302dddae6ea5b0629cc55c000b",
            "23c7cc104f6a47273f44f3300126c5d8fbbe4e80f931fe6b38034655bf98ba61"),
        CoreException("P3i-6b", P3I6B_PARENT, P3I6B_DECISION, BASE + "data/entitlements/control/ControlRecordStore.kt",
            "03166d5003b55821969d9dc83c33d9131b3af8468c6c4549da06daebc520d995",
            "72f0750d627f44ef1015c9bf408a6966be67888f687e74fa173dce3f37f16621",
            "4f2d9e82f098e766009f3b7886a07b03d6efedf84b855614f4bd21e9a4a153e6"),
        CoreException("P3i-6b", P3I6B_PARENT, P3I6B_DECISION, BASE + "data/entitlements/control/ControlRestartModel.kt",
            "4f34b1633239f49b1e4d1a737e586ad135d2af275946a7171bf78c6cd3cd5658",
            "a8e05797cb9181ef85e64ef44b9b46000ca28b8e24d066ebf3cfd9ec7d8f45d4",
            "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855"),
        CoreException("P3i-6b", P3I6B_PARENT, P3I6B_DECISION, BASE + "data/entitlements/control/ControlRestartRunner.kt",
            "a4f8ebf11b07a6976a34f02971c64ddda9d09933413a16c1aedbbe15ab2a051c",
            "ed9ae7fd5acaf4ce050e0d61b34cc565cf7c9a3736266d516a0dc559e3218653",
            "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855"),
        CoreException("P3i-6b", P3I6B_PARENT, P3I6B_DECISION, BASE + "data/entitlements/control/CurrentNullSettlementTransition.kt",
            "097b2001c956e7cd76521a0d852ab6e0d584daff4e7207dc695209e8923625b8",
            "d7cd3e5025054cb539d64cadba254ffc2a2f7cabdbccf0fda01501f1a4c05e76",
            "0c392a418ac1da8a4dd698cf8628816d28db0fe1be94392b741272ecdf90cfd3"),
        CoreException("P3i-6b", P3I6B_PARENT, P3I6B_DECISION, BASE + "data/entitlements/control/NamespaceSettlementTransition.kt",
            "4d91b38b71684a986c2d6f4968a9dcf952978cd8c67998897767a8f5d6ab8687",
            "ef6a85219ebd078cd4a1045125d46ba58bc4545c792fefc67f0ae793680b72dd",
            "a6a17cd9ffceee81e928105aff5cd6af2b4bff78b3173c4c7b9b379f46177aca"),
        CoreException("P3i-6b", P3I6B_PARENT, P3I6B_DECISION, BASE + "data/entitlements/control/RecoverHoldTransition.kt",
            "4de546bdcc99662e9e94462dc6d640cebb4a0719532746ef3c7ff75c93d657be",
            "b4f75868e2ee972d61b8a8267de438aed0d085bc44acca34843b30bb2231ee6c",
            "18c1be13f18837461cc3e05b3b90d95180e0b5a18c98005ae096b16e6346dc76"),
        CoreException("P3i-6b", P3I6B_PARENT, P3I6B_DECISION, BASE + "data/entitlements/control/RecoverIntentTransition.kt",
            "d79c51294b90c4e3103d0d399976c57b2c4094d65f9b6c3beea57cc65f3c8ae4",
            "5ed4205b200c595b0a7a75c7093316bc3058f245229fef106f150336eac429e1",
            "ee4b72088114ef9644d0f76b69961b763cc0a368f5971ee8ee13254cf551060d"),
        CoreException("P3i-6b", P3I6B_PARENT, P3I6B_DECISION, BASE + "data/entitlements/control/RecoverSchemaAbsentLegacy.kt",
            "6193459fbffff344f221f3f3fad94ad4dcdaa8130dd2bea2d62de9d073dd2388",
            "9796f120c72d63cb518e655e9968a460243bacfddbcaa7e2028d9ada6b7ba0be",
            "d5d8d525e0543a8e0f8b86c734a76fad2e7bab1fa3f1b0e34c3d48305016e866"),
        CoreException("P3i-6b", P3I6B_PARENT, P3I6B_DECISION, BASE + "data/entitlements/control/RetiredNamespaceSettlementTransition.kt",
            "9234e8c5fc9f9993d137ca6e7b5cb97c1104dfec40414881162c9874e6a007c8",
            "5f990c48cb02c55c1342d10ba0d0ce9c06776b2f5640916cdd783b4697a41a55",
            "96bf657628a0503e396160e50f532bda53a762dede46f45d5ba88eedd5310200"),
        CoreException("P3i-6b", P3I6B_PARENT, P3I6B_DECISION, BASE + "data/entitlements/control/RetiredNullSettlementTransition.kt",
            "afe9d48f748de1f79d374234aaeb5444feedcd568e8b38464a9be1324c1cc386",
            "20a59335b6aa2d1180bd384a92a91e114d625135b5a52163b62ab580878ae93d",
            "79f0aaeca4272d74ba281fe17f4dcb028a29ff98d6a26965bb8e4a9f4a73fea1"),
        CoreException("P3i-6b", P3I6B_PARENT, P3I6B_DECISION, BASE + "data/entitlements/purge/PurgeControlSnapshotReader.kt",
            "36dba039b6780f246cf4f17cf8cdbb0437513a5025abd37ae2e45187d040f5ba",
            "e36367a29031313438c18a37cb704dfd030fc0d15cb8c70a3aff76cd1b12e41b",
            "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855"),
        CoreException("P3i-6b", P3I6B_PARENT, P3I6B_DECISION, BASE + "data/entitlements/purge/PurgeJournalCodec.kt",
            "9194f2f81d2431f689e7a026071e2604cfdfbdcf8b24097fd542d7aaf88ff711",
            "97adf21694caa0a3c39b32bfb99cdf9117241edbea53f47624540149ac3530fb",
            "076ad79f2692b0f430ecadc62518b6da3b81bcdf75efb6e494946718ead1022c"),
        CoreException("P3i-6b", P3I6B_PARENT, P3I6B_DECISION, BASE + "data/entitlements/purge/PurgeSettlementEngine.kt",
            "4e9bcf1d067deab9eec7d6c299be15a4ce9cb42aea48ccee711ec31179787ad0",
            "13b74340af9e33a2dabb403e0b4b73061ecda16f7a93701e437fb9f76a17e592",
            "859add1ccdc1ba6b4cbd221b60a4dce14c379a310e84a3554d2b4628d4f6fcea"),
        CoreException("P3i-6b", P3I6B_PARENT, P3I6B_DECISION, BASE + "data/graph/GraphRecorder.kt",
            "1bb584fbbc938c41643832a869d005e8e0c9f4f308e962d48d9e6bdb05e428bc",
            "fd9e7f0544f2747219c5188798c3083e2a7e0625f941f2201f4214c9075a5580",
            "0d94ed1d788474fb7db9bbb0631458c74407f070bb6efba806c022f922f26e3e"),
        CoreException("P3i-6b", P3I6B_PARENT, P3I6B_DECISION, BASE + "data/graph/GraphRecorderTopicSink.kt",
            "64d41199863e7dc9a3f93f63f8b6e5ffc834797a291110db8055abc3723ad46d",
            "b7d602896c7486e79cd8c7be0a9080399f9377e54ec0b43c06ae34db56318ba2",
            "e3b85e89f7a1111929eeac2e60eade2db50625d17f5087bbf307db6668fd41a1"),
        CoreException("P3i-6b", P3I6B_PARENT, P3I6B_DECISION, BASE + "data/graph/GraphSeriesSelectionSession.kt",
            "75e770fedc161fc6eb554be8a06b74cb13f87126e8c493b8b087157c5cf03161",
            "5b5513298fe75e3514f40cf51e31a9c316348cf711f376c2fef622fe948cf5d8",
            "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855"),
        CoreException("P3i-6b", P3I6B_PARENT, P3I6B_DECISION, BASE + "data/graph/GraphV2DiskStore.kt",
            "1c5972f7d0652c98ad2d6d303bd747dfc8fb34a704fe82d947b76aa176861a94",
            "5455e33f275ad2a6202730167d9a1f0283b5431cab8b7c641292725c265300a0",
            "16c9da79d5d200d5f2367bd942cb33422692b88aaa2e31dd5a5f3a409338e7e6"),
        CoreException("P3i-6b", P3I6B_PARENT, P3I6B_DECISION, BASE + "data/graph/GraphV2RequestCoordinator.kt",
            "fe78ef8c7256134cabf971537c5a3cca9eae0fa5b56e1cefecc2471c72be31e9",
            "c2e8ebfac476213f60402a5cebc78e235ee7df3ca0778b5dbbc3f8e6aefb21ee",
            "7cbd662553dc7cf795a9973385f1f07acfd532f20afd86830646c16e70299edb"),
        CoreException("P3i-6b", P3I6B_PARENT, P3I6B_DECISION, BASE + "data/graph/KrxGraphMemoryPurge.kt",
            "fa27bedb89675c972eb58fd8a3e0fc4d354f737e8d4b230c3f3ded59f7dd30f3",
            "867ac6590bdc4c25c663573b8750b5a35836d6aa4384b8e4c779c2e0d8415659",
            "58cf7a1cd4a76faca4d6635bb42612472a5d51bb50cd2e2d977a51703202863b"),
        CoreException("P3i-6b", P3I6B_PARENT, P3I6B_DECISION, BASE + "data/graph/ProcessGraphBuilder.kt",
            "2b5391786f22f0d9ab7c77c2959b6654acd80e425296dfcdc1d4914ebbd63b69",
            "bdabcc24a3b8212c87df1e2ba41f0bf510fd9a18ec9050d187c0f3600401df20",
            "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855"),
        CoreException("P3i-6b", P3I6B_PARENT, P3I6B_DECISION, BASE + "data/local/TopicLastKnownStore.kt",
            "15fb04e2f573f3525c5e8368c40d01231acc7a6fa9d3cd29f81e0b33fda7f61f",
            "dbba24fff35877443d85f32d22e37d3ff0ebcc95fdcd15046e56362ed48e2dd6",
            "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855"),
        CoreException("P3i-6b", P3I6B_PARENT, P3I6B_DECISION, BASE + "data/remote/TopicFocusProvider.kt",
            "a31bb3c78061a9ee7a40ad12a4d217c5c6061f3053de860f3935bfada911ef0b",
            "54326b353068e22957479ac220f16487ea34e68403651eb196ebb6bb8fac642c",
            "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855"),
        CoreException("P3i-6b", P3I6B_PARENT, P3I6B_DECISION, BASE + "data/remote/TopicGraphLossLedger.kt",
            "00e3ddc6688c4ba30f3a1487bb387eb9c8b3a26b9a9ee9d2565159a5825b77db",
            "f8e6a7d712377857fcc37d1ce49592c6584e2163ef2e4b6dd5efefd39572d4f0",
            "29a1759417e3aba83848901c9390c0591826a7c5b49a99b48ff46b10c1490eb8"),
        CoreException("P3i-6b", P3I6B_PARENT, P3I6B_DECISION, BASE + "data/remote/TopicRuntime.kt",
            "9868dd2899829d33ef748b83f9e4f3a9eedc4772610be5f935c08a559d715fcc",
            "740673ecef1046dfdf82f5b1b7bf800b76c01ca2a4be4b6201236e3d86da9863",
            "02691d175f058f252fe15f7b3d480d75384d64a932b6613fd96c1335c2e8701d"),
        CoreException("P3i-6b", P3I6B_PARENT, P3I6B_DECISION, BASE + "data/remote/TopicRuntimeOwner.kt",
            "6d59050226db832f59653c97cf53898c3721fccd54681b20dffacb10d0a55277",
            "87b4030ec0d5cebe051b678b3aa80b0dc6a82be97bbd265634fed3330ce92c9d",
            "234ddcf3be22830a470b42544091ab75bed096e27e420f9dee5158bc1f307260"),
        CoreException("P3i-6b", P3I6B_PARENT, P3I6B_DECISION, BASE + "data/remote/TopicSessionCoordinator.kt",
            "aacc1f52e4d42b8912f4348465f713657ea70c070fb377d8ea06b2768e5a989a",
            "8bd20b9fbba46c61f595d9ead83a4253f7dd4ed1bcb843b5b50f41e69bdd572a",
            "733d7f18a8ab5b98d2c8d4571c319a57ce20e482b130148892f83f1eccdb0500"),
        CoreException("P3i-6b", P3I6B_PARENT, P3I6B_DECISION, BASE + "di/EntitlementsModule.kt",
            "9537ca1da7ccb3baf965a9eedc9344c742ca8f49a61a1a20cf3da35588475086",
            "b55a39608f33c923b1112653a22bc8908685df8a92b7bc466917a8bae2d25db9",
            "5f4c513bf47f5f3d8275f977cacf867009fd00d2dddd8ccb64411734c13aaa62"),
        CoreException("P3i-6b", P3I6B_PARENT, P3I6B_DECISION, BASE + "ui/premium/graph/GraphV2ScreenStateHolder.kt",
            "dbe6b0279924e9116924ea1bbc0e63604db863ccc1d8ec79c5cbfeba4a4fdc02",
            "9ea384bbd12059e5550ef1be1957e417b4ed41c2055db47e9d1540db47237dc2",
            "bcb9b80cb17402ca6336edb2a5fc13c230378b17b5ed99e237e3004c7f7b024d"),
        CoreException("P3i-6b", P3I6B_PARENT, P3I6B_DECISION, BASE + "ui/viewmodel/AlertViewModel.kt",
            "a1442a693dbccf8a087946ff9a212e90ed84dd412d850c592608711fedac4c83",
            "df235779cba4b6ab2d3870d107e42482a81bf477c838fb359665c95d93e6ac22",
            "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855"),
        CoreException("P3i-6a", P3I6A_PARENT, P3I6A_DECISION, BASE + "data/entitlements/purge/PurgeSettlementEngine.kt",
            "ddb010bc315e84c4c6023646df6e59585956feb1f6167d3990e9138f086b9e91",
            "4e9bcf1d067deab9eec7d6c299be15a4ce9cb42aea48ccee711ec31179787ad0",
            "0b5b33a769c80a55a53f93911c465d14a83d27d12982db1ea8eefaf4754674f2"),
        CoreException("P3i-3", P3I3_PARENT, P3I3_DECISION, BASE + "data/entitlements/purge/PurgeManifest.kt",
            "40a2dcf92bfe6710cd0cf652957f11d016ab36133d25cb2d465bd7db6af19dc6",
            "5401f578256f4cade294c18d0a8578819e067e6e07ad2ca310bd0a22c92e2920",
            "fae192d5611381d98365749407ccf3b6e9482717a72bf023c688d92effbd8b96"),
        CoreException("P3i-3", P3I3_PARENT, P3I3_DECISION, BASE + "data/remote/TopicSessionCoordinator.kt",
            "318580988673345564a64ea08480256d57a7074c8574e1686519ec935c1736ff",
            "aacc1f52e4d42b8912f4348465f713657ea70c070fb377d8ea06b2768e5a989a",
            "690b22bfe66f49caf36fcb7577443c3aa83d7e19deaee6dfbc26015c5497219f"),
        CoreException("S10-6", S106_PARENT, S104_DECISION, BASE + "ui/screen/RootScreen.kt",
            "7bd4d6e36d168759badce84baad552b2aecb2b6406ce592aab626bb640825406",
            "6b401e9fc4a00a42dd7309a59540122684b4617728739dd3814971dbfa27e23d",
            "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855"),
        CoreException("S10-6", S106_PARENT, S104_DECISION, BASE + "data/auth/AuthTransitionCoordinator.kt",
            "245cd648ab1d15f9e322044447a23d6d5b98860921dde82febcaae9ae7cde438",
            "98318387eb5e5167244c6a512c91bc0b5f967b336a86e5c6d055158cd4613d04",
            "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855"),
        CoreException("S10-6", S106_PARENT, S104_DECISION, BASE + "di/EntitlementsModule.kt",
            "8bfe2ea01f750365f437ce57ce5e6a4aa4155eaf0bb3a75b5da26b1c9eb2a73a",
            "9537ca1da7ccb3baf965a9eedc9344c742ca8f49a61a1a20cf3da35588475086",
            "03b74899d38f6ae37499a9c2dcae22bcfcd061b139e684e66a13cf6ce9976fec"),
        CoreException("S10-6", S106_PARENT, S106_APPENDIX, BASE + "admission/DeletionGate.kt",
            "73fc06666c9fc6e437d58b45ebb14907efacec914f86cfe9105d980aed3c31a7",
            "6fcc983c7d03c3052c022a00fda2d2d0fcaef1ad07f9133eb9c2b23e170ebef6",
            "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855"),
        CoreException("S10-6", S106_PARENT, S106_APPENDIX, BASE + "data/remote/AuthenticatedTransport.kt",
            "520879460eef899040ee679a75d09e19f21f689d20719027ddd484a1cb840224",
            "6447a42f2597287cb70f2c813c7fb0870ee819bf8e6f8342aa3e2b88c8e0ef1f",
            "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855"),
        CoreException("S10-6", S106_PARENT, S106_APPENDIX, BASE + "data/entitlements/DeletionRecordStore.kt",
            "93f105f3194cc5e07c7da27d5412c045853d54a520fbf2e9a784fdc6a8bc594b",
            "d7c908c49f4679251da9b9bdc668f7dafb945911f589d9479f8c450752e0091f",
            "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855"),
        CoreException("S10-6", S106_PARENT, S106_APPENDIX, BASE + "data/entitlements/PremiumAccessCoordinator.kt",
            "088c15c2aa8dab7b170b554a5f57340a93277b63604001230008b9cd6f4e68eb",
            "a71ec0ba6e7434b8329d117ba925aa966dea58ed250090e59c42c2547d2f4934",
            "50f3a3d02c272c68e98175a5fe47f19277232167947a9fb60a0aac694f63e025"),
        CoreException("S10-6", S106_PARENT, S106_APPENDIX, BASE + "di/NetworkModule.kt",
            "7db407309bd6ab93f51af289f21d37173d87d8e9fff9f6033af7dd13a597eeed",
            "f334caaa8c667fc52bb86dbaa260d19425b7b7f5e7292c22a3e4b37cebd9c47c",
            "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855"),
        CoreException("S10-5", S105_PARENT, S104_DECISION, BASE + "MainActivity.kt",
            "17bcaee7748430831b3d4f9e3962bb131444d2c56f7831b80d9117cfa16fb9fb",
            "7c5fe6265cb5efc227816d56a9cb7eb048e8c465fdce0285787bd4ebed089fa1",
            "e61ab21d19206fde24d0b2a8d74e0e75def7397c1ac1d3be33f8514b07b725aa"),
        CoreException("S10-5", S105_PARENT, S104_DECISION, BASE + "di/NetworkModule.kt",
            "90529ef377f69cd6a038858b0be5ff4bdac1219b8fb120200ed162e7eb0ed69e",
            "7db407309bd6ab93f51af289f21d37173d87d8e9fff9f6033af7dd13a597eeed",
            "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855"),
        CoreException("S10-5", S105_PARENT, S104_DECISION, BASE + "data/remote/AuthenticatedTransport.kt",
            "9699188899118ce692c3ee583ad69b521d08b240493dc2e41f744e09bb331023",
            "520879460eef899040ee679a75d09e19f21f689d20719027ddd484a1cb840224",
            "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855"),
        CoreException("S10-5", S105_PARENT, S104_DECISION, BASE + "data/remote/TopicTransport.kt",
            "52ef5a41abb12866b29d02002d6084260c3d377217c0c86bcabd61b6f8e9fee4",
            "6c6d2cd983adec7a87634c08aa17844f2be62cbb87822d2a2a21017a662675ef",
            "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855"),
        CoreException("S10-5", S105_PARENT, S104_DECISION, BASE + "data/remote/TopicRuntimeOwner.kt",
            "aef67386a820bc7db734ff786cabb3817a9394108bba468965b0c4c8069777f3",
            "6d59050226db832f59653c97cf53898c3721fccd54681b20dffacb10d0a55277",
            "234ddcf3be22830a470b42544091ab75bed096e27e420f9dee5158bc1f307260"),
        CoreException("S10-5", S105_PARENT, S104_DECISION, BASE + "data/graph/ProcessGraphStarter.kt",
            "e2293fa185e6ef640a7a6dfb47190928d0a5ee78797cd1972629282a321ff099",
            "4a98946bc3b7979c6b8fde209d063d6976a0cf8fed86ddbf51b877866ddb8e44",
            "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855"),
        CoreException("S10-5", S105_PARENT, S104_DECISION, BASE + "data/graph/GraphProtectedAdmission.kt",
            "684f8509bc45cd0e87cb83eb56248ae328d827b3fd8b4a0b2eb0bdbcc27f69a3",
            "e65f7c4ccde53d1e56feb8ce1d4561ce4fc181870b1df69ce4316da64df204da",
            "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855"),
        CoreException("S10-5", S105_PARENT, S104_DECISION, BASE + "service/FXiMessagingService.kt",
            "12c554dfd36ef3daf44886f5db88113b18d0bd207d21a45084471720d148c058",
            "d30377d73f23538bfd6bd59df3731fcd5aafd5f8e91955d7555c2179a0c27099",
            "08e142a551e0e47752a09853de243aa65b727b5863c75171d1cb7157ece13d02"),
        CoreException("S10-5", S105_PARENT, S104_DECISION, BASE + "service/AlertTapEntry.kt",
            "459367b76b76a030600c6e07ab59dfc3a5c122899e2ab7b1229066582c7d053c",
            "6f92cb2a92bb83fa2dc655e1840559ec0cb07a7e0fefd3a366af4b3d2c431c1e",
            "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855"),
        CoreException("S10-5", S105_PARENT, S104_DECISION, BASE + "service/PendingAlertTapOwner.kt",
            "cd672aab82b903805dd47fb9b8d3f497dd46bf78538799fcc04445347730443e",
            "da01e932bcd45dbca4f82cd61aed6a4786e49f2397d8b50aae55f119dc6e9518",
            "9aa495285aafceb68f74758be938c5cca9ceb52220f51acfe8c9c903761fb094"),
        CoreException("S10-5", S105_PARENT, S104_DECISION, BASE + "ui/screen/RootScreen.kt",
            "28f2a6758378f4b705336fe3a11cdf5cdaa53d5f44f4d408a545bb4f59577005",
            "7bd4d6e36d168759badce84baad552b2aecb2b6406ce592aab626bb640825406",
            "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855"),
        CoreException(
            unitId = "S7-c",
            sourceParent = "05382fa9980a43009c237af464a44510f64770fc",
            approvalRecordSha256 = "cc93e4f7c7143dadea05ada082e2bdf494cba353cab7b8b4a4962b7630b2ab88",
            path = BASE + "data/remote/TopicRuntimeOwner.kt",
            from = "a618496be598fc92aa78184e732286f05f61e8bbc510de5a7b4b4dd1c92a7f56",
            to = "aef67386a820bc7db734ff786cabb3817a9394108bba468965b0c4c8069777f3",
            krxLinesSha256 = "234ddcf3be22830a470b42544091ab75bed096e27e420f9dee5158bc1f307260"
        ),
        CoreException(
            unitId = "S7-N1",
            sourceParent = "0540526510b14447e171b4cc3522cdda00246b7f",
            approvalRecordSha256 = "1ecc6234c4d4aebb9d6a51b90984404f7758a2e28549590f3e3d6911717ed838",
            path = BASE + "service/FXiMessagingService.kt",
            from = "5c157653a1e692df586958c0f81fe002e6b2ddb3671e85944321be1e87c50923",
            to = "9f3ecfc91728b9bc30ad8652b2a0c82d5d53251b565a7babba543a3fcb06b6fe",
            krxLinesSha256 = "08e142a551e0e47752a09853de243aa65b727b5863c75171d1cb7157ece13d02"
        ),
        CoreException(
            unitId = "S7-E5a2",
            sourceParent = "9f30832d1a14f08940619c35ce79f6fbdf136505",
            approvalRecordSha256 = "16ae21627bfd6cfdad0cfb9d2a2d6aedb0fe443c6566ead1caf8519440a91128",
            path = BASE + "data/remote/AuthenticatedTransport.kt",
            from = "49dc53a37dc341be829965fd4a6123aee5f93d0ac7f678197aa3df0f4542b041",
            to = "9699188899118ce692c3ee583ad69b521d08b240493dc2e41f744e09bb331023",
            krxLinesSha256 = "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855"
        ),
        CoreException(
            unitId = "S7-E5c",
            sourceParent = "e06fbb0202ce9af0da72d4f52640b233d711c8c5",
            approvalRecordSha256 = "d92df63aa74097d2342511c0ecdeda141c20fbd973f321b3ede5f5a94c3f017e",
            path = BASE + "service/FXiMessagingService.kt",
            from = "9f3ecfc91728b9bc30ad8652b2a0c82d5d53251b565a7babba543a3fcb06b6fe",
            to = "8f05d0470162f67573e29499f54ce0de6028f9e863dbea1aee36b4a5588d5ee6",
            krxLinesSha256 = "08e142a551e0e47752a09853de243aa65b727b5863c75171d1cb7157ece13d02"
        ),
        CoreException(
            unitId = "S7-E5c",
            sourceParent = "e06fbb0202ce9af0da72d4f52640b233d711c8c5",
            approvalRecordSha256 = "d92df63aa74097d2342511c0ecdeda141c20fbd973f321b3ede5f5a94c3f017e",
            path = BASE + "MainActivity.kt",
            from = "29d3e6c4d779b3e3bd8c0d1414547f9228adef74dff6d499410cbe79a1adca82",
            to = "363279e89b869c63f4c5a7e59dff81db858e5cb00da41ec9fd3d6f00aba3854b",
            krxLinesSha256 = "e61ab21d19206fde24d0b2a8d74e0e75def7397c1ac1d3be33f8514b07b725aa"
        ),
        CoreException(
            unitId = "S8-6",
            sourceParent = "6d85e9ec25711eab2b839d39f2e429db019f8e81",
            approvalRecordSha256 = "2b73b32b65a5b9df5f685a7a014e61211c3af90c3f6e9ec2f0a112d483417875",
            path = BASE + "service/FXiMessagingService.kt",
            from = "8f05d0470162f67573e29499f54ce0de6028f9e863dbea1aee36b4a5588d5ee6",
            to = "3ab46e30fff43339bd09c4a5cde8fc0c0d429cfde93065d9fa086ac07a0a575a",
            krxLinesSha256 = "08e142a551e0e47752a09853de243aa65b727b5863c75171d1cb7157ece13d02"
        ),
        CoreException(
            unitId = "S8-6",
            sourceParent = "6d85e9ec25711eab2b839d39f2e429db019f8e81",
            approvalRecordSha256 = "2b73b32b65a5b9df5f685a7a014e61211c3af90c3f6e9ec2f0a112d483417875",
            path = BASE + "MainActivity.kt",
            from = "363279e89b869c63f4c5a7e59dff81db858e5cb00da41ec9fd3d6f00aba3854b",
            to = "3328908334f4388686891812483df4fe7ba3d043aa7b6f969850c6d670230de5",
            krxLinesSha256 = "e61ab21d19206fde24d0b2a8d74e0e75def7397c1ac1d3be33f8514b07b725aa"
        ),
        CoreException(
            unitId = "S9-5",
            sourceParent = "bf98a3c7ecd6db981885f73632d222eadb75e565",
            approvalRecordSha256 = "c2c4030998b1c8ee0ddbedff00763df77e7a0528b873e17afdcb4b3e7f3533e6",
            path = BASE + "service/FXiMessagingService.kt",
            from = "3ab46e30fff43339bd09c4a5cde8fc0c0d429cfde93065d9fa086ac07a0a575a",
            to = "12c554dfd36ef3daf44886f5db88113b18d0bd207d21a45084471720d148c058",
            krxLinesSha256 = "08e142a551e0e47752a09853de243aa65b727b5863c75171d1cb7157ece13d02"
        ),
        CoreException(
            unitId = "S9-5",
            sourceParent = "bf98a3c7ecd6db981885f73632d222eadb75e565",
            approvalRecordSha256 = "c2c4030998b1c8ee0ddbedff00763df77e7a0528b873e17afdcb4b3e7f3533e6",
            path = BASE + "MainActivity.kt",
            from = "3328908334f4388686891812483df4fe7ba3d043aa7b6f969850c6d670230de5",
            to = "17bcaee7748430831b3d4f9e3962bb131444d2c56f7831b80d9117cfa16fb9fb",
            krxLinesSha256 = "e61ab21d19206fde24d0b2a8d74e0e75def7397c1ac1d3be33f8514b07b725aa"
        ),
        CoreException(
            unitId = "S10-4",
            sourceParent = S104_PARENT,
            approvalRecordSha256 = S104_DECISION,
            path = BASE + "data/entitlements/DeletionAdmissionStore.kt",
            from = "56b34434ce4653c29e21e1e3bdb4059f444032e1ffd840f8ff4fe56b5144c1fd",
            to = "9d0e2246a94ed0132901679bbca5323427af5d1037ba5249b08ce467461a94e8",
            krxLinesSha256 = "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855"
        )
    )

    /** The exception a unit's changed entry is, by every one of its fields, or null. */
    private fun coreException(id: String, unit: JsonObject, path: String, entry: JsonObject?): CoreException? =
        CORE_EXCEPTIONS.firstOrNull {
            it.unitId == id && it.sourceParent == unit.string("source_parent") &&
                approvalMatches(id, unit.string("approval_record_sha256"), it.approvalRecordSha256) && it.path == path &&
                entry != null && entry.keys == setOf("from", "to") && entry.string("from") == it.from && entry.string("to") == it.to
        }

    /** UTF-8 SHA-256 of the comment-free lines that name KRX, each trimmed, in order, joined by LF with no final LF. */
    fun krxLinesSha256(source: String): String =
        sha(codeAndStrings(source).split("\n").filter { KRX.containsMatchIn(it) }.joinToString("\n") { it.trim() }.toByteArray(Charsets.UTF_8))

    /** S6's own approved and core surfaces: changes require an exact CoreException. */
    val FORBIDDEN_PATHS: Set<String> = S6Krx3bOffWiringContractTest.ALLOWED + S6Krx3bOffWiringContractTest.S64A_DELTA +
        S64bFixtureDelta.CHANGED + S64bFixtureDelta.ADDED + S6Krx3cOffContractTest.NORMAL
    val FORBIDDEN_PREFIXES: List<String> = listOf(
        "data/entitlements/", "data/graph/", "data/auth/", "di/", "admission/",
        "data/remote/Topic", "data/remote/Krx", "data/remote/AuthenticatedTransport.kt",
        "data/local/TopicLastKnown", "data/local/GraphSelection",
        "data/remote/DetachableGraphSinks.kt"
    ).map { BASE + it }

    /** The ledger folded over the S6 history: each path's original history hash (null when added) and its final approved hash. */
    class Ledger(
        val original: Map<String, String?>,
        val final: Map<String, String>,
        val lastFrom: Map<String, String?> = original,
        /** Paths whose last link is an addition carrying pinned KRX lines, with that addition's exception. */
        val lastAddedKrx: Map<String, AddedException> = emptyMap()
    ) {
        val changed: Set<String> get() = original.filterValues { it != null }.keys
        val added: Set<String> get() = original.filterValues { it == null }.keys
    }

    /**
     * S7-E5c's O04s exception (design `s7e5c_exact_proposal.claude.r3.md` §3): the approved bytes of exactly the FCM builder,
     * parser and clear spans, each over its untouched 0302 raw. The resource's bytes are pinned here; changing either is critical.
     */
    const val O04S_RESOURCE = "krx/post_s6/o04s_approved.json"
    const val O04S_APPROVED_SHA256 = "15bab3edfcad9f6ade31b30695fc199f1f632a7fad0aa5bf10f561507e81f806"
    val O04S_SPANS: Set<String> = setOf("FCM", "parser", "clear")

    class O04sApproval(val frozenSha256: String, val approvedSha256: String)

    fun o04sRaw(): ByteArray {
        val stream = PostS6ApprovedDelta::class.java.classLoader.getResourceAsStream(O04S_RESOURCE)
        assertNotNull("precondition(post-S6): $O04S_RESOURCE exists", stream)
        return stream!!.use { it.readBytes() }
    }

    /** Parses the approved span list; a null [expectedPin] skips only the pin check (the default checks it). Any error yields no list. */
    fun o04sApproved(raw: ByteArray, expectedPin: String? = O04S_APPROVED_SHA256): Pair<List<String>, Map<String, O04sApproval>?> {
        val out = mutableListOf<String>()
        if (expectedPin != null && sha(raw) != expectedPin) out += "o04s-pin"
        val text = raw.toString(Charsets.UTF_8)
        val duplicates = try { S64bFixtureDelta.RawKeys(text).scan() } catch (invalid: IllegalArgumentException) {
            return (out + "o04s-raw-json ${invalid.message}") to null
        }
        if (duplicates.isNotEmpty()) return (out + duplicates.map { "o04s-duplicate-key $it" }) to null
        val json = try { Json.parseToJsonElement(text) as? JsonObject } catch (invalid: IllegalArgumentException) { null }
            ?: return (out + "o04s-raw-json not an object") to null
        if (json.keys != O04S_SPANS) out += "o04s-spans ${json.keys.sorted()}"
        val approvals = linkedMapOf<String, O04sApproval>()
        for ((id, element) in json) {
            val entry = element as? JsonObject
            if (entry == null || entry.keys != setOf("unit", "frozen_sha256", "approved_sha256")) { out += "o04s-entry $id"; continue }
            if (entry.string("unit") != "S7-E5c") out += "o04s-unit $id"
            val frozen = entry.string("frozen_sha256"); val approved = entry.string("approved_sha256")
            if (!frozen.matches(HEX64) || !approved.matches(HEX64)) { out += "o04s-hash-form $id"; continue }
            approvals[id] = O04sApproval(frozen, approved)
        }
        return out to approvals.takeIf { out.isEmpty() }
    }

    /**
     * An unlisted O04s span must equal its frozen bytes. For a listed span, the frozen hash must match the list and the 0302 index.
     * The current UTF-8 hash must match the listed approval for non-parser spans. For the parser, the list must name the S7-E5c pin,
     * removing the four S9-5 lines must restore the S8-6 hash, and the complete parser must match the S9-5 hash.
     */
    fun o04sSpanErrors(id: String, frozen: ByteArray, indexSha256: String?, actual: String, approvals: Map<String, O04sApproval>): List<String> {
        val approval = approvals[id]
            ?: return if (frozen.contentEquals(actual.toByteArray(Charsets.UTF_8))) emptyList() else listOf("o04s-bytes $id")
        val out = mutableListOf<String>()
        if (sha(frozen) != approval.frozenSha256 || indexSha256 != approval.frozenSha256) out += "o04s-frozen $id"
        // The parser approval chain is S7-E5c (list), S8-6 (insertion removed), then S9-5 (full span).
        val expected = if (id == "parser") {
            if (approval.approvedSha256 != "22b20e12bc0f2bc72b2ca4a23058dc2ba7ea7d665e29f29e172032e6b38aa8b8") return out + "o04s-predecessor $id"
            val inserted = "        if (AlertFamilyRefresherRegistry.consumeComparisonTap(\n" +
                "                AndroidAlertTapExtras(intent),\n" +
                "                shouldStartAppOwnedServices(ReleaseAdmission.isOpen, BuildConfig.BENCHMARK_NO_DATA_MODE)\n" +
                "            ) { alertFamiliesProvider.get() }) return null\n"
            val prior = actual.replaceFirst(inserted, "")
            if (prior == actual || sha(prior.toByteArray(Charsets.UTF_8)) != "78aa21b1a2c6a6dfc220cca0d32fbad2b4c6ef344ac261c790834be2dfc1a4d3") return out + "o04s-predecessor $id"
            "89266e5fea2e4994d71b86ce7735e8193837ec486779b1ef5687bc87d7796c9b"
        } else approval.approvedSha256
        if (sha(actual.toByteArray(Charsets.UTF_8)) != expected) out += "o04s-approved $id"
        return out
    }

    fun raw(): ByteArray {
        val stream = PostS6ApprovedDelta::class.java.classLoader.getResourceAsStream(RESOURCE)
        assertNotNull("precondition(post-S6): $RESOURCE exists", stream)
        return stream!!.use { it.readBytes() }
    }

    /** The approved ledger; fails unless the manifest is exactly the approved one and every rule holds. */
    fun ledger(): Ledger {
        val raw = raw()
        val (errors, ledger) = parse(raw, S64bFixtureDelta.inventoryBytes(), S64bResourceBytes.delta(), expectedPin = APPROVED_SHA256)
        assertEquals("contract(post-S6): the approved ledger validates", emptyList<String>(), errors)
        return checkNotNull(ledger)
    }

    /**
     * Error codes for [raw], empty with the folded ledger when valid. [expectedPin] null skips only the approval pin, so the other
     * rules can be checked on altered inputs by the contract test.
     */
    fun parse(raw: ByteArray, inventoryBytes: ByteArray, s64bBytes: ByteArray, expectedPin: String?): Pair<List<String>, Ledger?> {
        val out = mutableListOf<String>()
        if (expectedPin != null && sha(raw) != expectedPin) out += "approval-pin"
        val text = raw.toString(Charsets.UTF_8)
        val duplicates = try { S64bFixtureDelta.RawKeys(text).scan() } catch (invalid: IllegalArgumentException) {
            return listOf("raw-json ${invalid.message}") to null
        }
        if (duplicates.isNotEmpty()) return (out + duplicates.map { "duplicate-key $it" }) to null
        val json = try { Json.parseToJsonElement(text) as? JsonObject } catch (invalid: IllegalArgumentException) { null }
            ?: return (out + "raw-json not an object") to null
        if (json.keys != setOf("schema", "note", "base", "units")) out += "keys ${json.keys}"
        if ((json["schema"] as? JsonPrimitive)?.let { if (it.isString) null else it.intOrNull } != 1) out += "schema"
        if ((json["note"] as? JsonPrimitive)?.isString != true) out += "note"
        val base = json["base"] as? JsonObject
        if (base == null || base.keys != setOf("product_commit", "source_inventory_sha256", "s64b_delta_sha256")) out += "base-keys"
        else {
            if (!base.string("product_commit").matches(HEX40)) out += "base-commit"
            if (base.string("source_inventory_sha256") != INVENTORY_SHA256 || sha(inventoryBytes) != INVENTORY_SHA256) out += "base-inventory"
            if (base.string("s64b_delta_sha256") != S64B_DELTA_SHA256 || sha(s64bBytes) != S64B_DELTA_SHA256) out += "base-s64b"
        }
        val units = json["units"] as? kotlinx.serialization.json.JsonArray ?: return (out + "units") to null
        if (units.isEmpty()) out += "units-empty"
        // The history before any post-S6 unit: the S64b product base, its changed `to` and its added journal.
        val s64b = Json.parseToJsonElement(s64bBytes.toString(Charsets.UTF_8)).jsonObject
        val current = linkedMapOf<String, String>()
        s64b.getValue("product_base").jsonObject.forEach { (path, hash) -> current[path] = hash.jsonPrimitive.content }
        s64b.getValue("changed").jsonObject.forEach { (path, entry) -> current[path] = entry.jsonObject.getValue("to").jsonPrimitive.content }
        s64b.getValue("added").jsonObject.forEach { (path, hash) -> current[path] = hash.jsonPrimitive.content }
        val original = linkedMapOf<String, String?>()
        val lastFrom = linkedMapOf<String, String?>()
        val lastAddedKrx = linkedMapOf<String, AddedException>()
        val ids = mutableSetOf<String>()
        for ((index, element) in units.withIndex()) {
            val unit = element as? JsonObject ?: run { out += "unit-$index not an object"; null } ?: continue
            if (unit.keys != setOf("id", "source_parent", "approval_record_sha256", "changed", "added")) { out += "unit-$index keys"; continue }
            val id = (unit["id"] as? JsonPrimitive)?.takeIf { it.isString }?.content.orEmpty()
            if (id.isBlank() || !ids.add(id)) out += "unit-id $index"
            if (!unit.string("source_parent").matches(HEX40)) out += "unit-parent $id"
            if (!unit.string("approval_record_sha256").matches(HEX64)) out += "unit-approval $id"
            val changed = unit["changed"] as? JsonObject ?: run { out += "unit-changed $id"; JsonObject(emptyMap()) }
            val added = unit["added"] as? JsonObject ?: run { out += "unit-added $id"; JsonObject(emptyMap()) }
            if (changed.isEmpty() && added.isEmpty()) out += "unit-empty $id"
            for (path in changed.keys + added.keys) {
                if (!pathForm(path)) out += "path-form $path"
                val excepted = when (path) {
                    in changed -> coreException(id, unit, path, changed[path] as? JsonObject) != null
                    else -> ADDED_EXCEPTIONS.any { it.matches(id, unit, path, added.string(path), path in current) }
                }
                if ((path in FORBIDDEN_PATHS || FORBIDDEN_PREFIXES.any { path.startsWith(it) }) && !excepted) out += "forbidden $path"
            }
            if ((changed.keys intersect added.keys).isNotEmpty()) out += "overlap ${changed.keys intersect added.keys}"
            for ((path, entry) in changed) {
                val e = entry as? JsonObject
                if (e == null || e.keys != setOf("from", "to")) { out += "changed-entry $path"; continue }
                val from = e.string("from"); val to = e.string("to")
                if (!from.matches(HEX64) || !to.matches(HEX64)) { out += "hash-form $path"; continue }
                val before = current[path]
                if (before == null) out += "changed-missing $path"
                else if (from != before) out += "from $path"
                if (from !in NO_KRX_REVIEWED && coreException(id, unit, path, e) == null) out += "krx-before-unreviewed $path"
                if (!original.containsKey(path)) original[path] = before
                lastFrom[path] = from
                lastAddedKrx.remove(path)
                current[path] = to
            }
            for ((path, hash) in added) {
                val h = (hash as? JsonPrimitive)?.takeIf { it.isString }?.content.orEmpty()
                if (!h.matches(HEX64)) { out += "hash-form $path"; continue }
                if (path in current) out += "added-existing $path"
                val addedRule = ADDED_EXCEPTIONS.singleOrNull { it.matches(id, unit, path, h, path in current) }
                if (addedRule?.krxLinesSha256 != null) lastAddedKrx[path] = addedRule
                if (!original.containsKey(path)) original[path] = null
                lastFrom[path] = null
                current[path] = h
            }
        }
        if (out.isNotEmpty()) return out to null
        return out to Ledger(original, original.keys.associateWith { current.getValue(it) }, lastFrom, lastAddedKrx.toMap())
    }

    /** Error codes for the actual sources against [ledger]: every approved path present, regular, at its final bytes, with its comment-free KRX lines pinned when its last link is a core exception and no KRX reference outside comments otherwise. */
    fun actualErrors(ledger: Ledger, actual: Map<String, ByteArray>, appRoot: File = File(".")): List<String> {
        val out = mutableListOf<String>()
        for ((path, want) in ledger.final) {
            val bytes = actual[path]
            if (bytes == null) { out += "missing $path"; continue }
            if (sha(bytes) != want) out += "actual-hash $path"
            val file = File(appRoot, path)
            if (!Files.isRegularFile(file.toPath(), LinkOption.NOFOLLOW_LINKS) || file.canonicalFile != file.absoluteFile.normalize())
                out += "alias $path"
            val text = bytes.toString(Charsets.UTF_8)
            // parse validates every unit and predecessor; only the last exact pair gets its pinned KRX lines.
            val core = CORE_EXCEPTIONS.firstOrNull { it.path == path && ledger.lastFrom[path] == it.from && want == it.to }
            val addedPin = ledger.lastAddedKrx[path]?.takeIf {
                path in ledger.lastFrom && ledger.lastFrom[path] == null && it.path == path && it.to == want
            }?.krxLinesSha256
            when {
                core != null -> if (krxLinesSha256(text) != core.krxLinesSha256) out += "core-krx-lines $path"
                addedPin != null -> if (krxLinesSha256(text) != addedPin) out += "added-krx-lines $path"
                KRX.containsMatchIn(codeAndStrings(text)) -> out += "krx-reference $path"
            }
        }
        return out
    }

    /** Asserts [actualErrors] is empty for the actual production sources. */
    fun requireExact(actual: Map<String, ByteArray>) =
        assertEquals("contract(post-S6): approved changes are exactly present", emptyList<String>(), actualErrors(ledger(), actual))

    /**
     * For the historical fingerprints only: an approved path whose actual hash equals its final approved hash goes back to its
     * history hash, an approved added path at its exact hash is dropped. Every other path and hash is returned as is.
     */
    fun project(hashes: Map<String, String>, ledger: Ledger = ledger()): Map<String, String> =
        hashes.filterNot { (path, hash) -> path in ledger.added && hash == ledger.final[path] }
            .mapValues { (path, hash) -> if (path in ledger.changed && hash == ledger.final[path]) ledger.original.getValue(path)!! else hash }

    /** The actual production source bytes, over the S6 freeze roots, relative to the app module. */
    fun actualSources(): Map<String, ByteArray> = S6Krx3bOffWiringContractTest.ROOTS.flatMap { root ->
        File(root).walkTopDown().filter { it.isFile && it.extension == "kt" }.toList()
    }.associate { it.invariantSeparatorsPath to it.readBytes() }

    private val KRX = Regex("(?i)krx")

    /** Kotlin source with comments removed and every string or char literal kept, so a reference cannot hide in either. */
    fun codeAndStrings(source: String): String = scanCode(source, keepLiterals = true)

    /** The same scan with every string and char literal emptied: only code is left to match a shape against. */
    fun codeWithoutLiterals(source: String): String = scanCode(source, keepLiterals = false)

    private fun scanCode(source: String, keepLiterals: Boolean): String {
        class Scanner {
            val out = StringBuilder(source.length)
            var i = 0
            fun at(text: String) = source.startsWith(text, i)
            fun copy(count: Int) {
                val end = minOf(i + count, source.length)
                out.append(source, i, end)
                i = end
            }
            fun lineComment() {
                out.append(' ')
                while (i < source.length && source[i] != '\n' && source[i] != '\r') i++
            }
            fun blockComment() {
                out.append(' ')
                var depth = 0
                while (i < source.length) {
                    when {
                        at("/*") -> { depth++; i += 2 }
                        at("*/") -> { depth--; i += 2; if (depth == 0) return }
                        else -> i++
                    }
                }
            }
            fun quoted(quote: Char, raw: Boolean = false) {
                val start = out.length
                copyQuoted(quote, raw)
                if (!keepLiterals && quote != '\u0060') {
                    out.setLength(start)
                    out.append(quote).append(quote)
                }
            }
            fun copyQuoted(quote: Char, raw: Boolean) {
                val delimiter = if (raw) "\"\"\"" else quote.toString()
                copy(delimiter.length)
                while (i < source.length) {
                    when {
                        at(delimiter) -> {
                            var count = delimiter.length
                            if (raw) while (source.getOrNull(i + count) == '"') count++
                            copy(count)
                            return
                        }
                        !raw && source[i] == '\\' -> {
                            val unicode = if (at("\\u") && i + 6 <= source.length)
                                source.substring(i + 2, i + 6).toIntOrNull(16) else null
                            if (unicode != null) {
                                out.append(unicode.toChar())
                                i += 6
                            } else copy(2)
                        }
                        quote == '"' && at("\${") -> {
                            copy(2)
                            code(template = true)
                        }
                        else -> copy(1)
                    }
                }
            }
            fun code(template: Boolean) {
                var braces = 0
                while (i < source.length) {
                    when {
                        at("//") -> lineComment()
                        at("/*") -> blockComment()
                        at("\"\"\"") -> quoted('"', raw = true)
                        source[i] == '"' || source[i] == '\'' || source[i] == '\u0060' -> quoted(source[i])
                        template && source[i] == '{' -> { braces++; copy(1) }
                        template && source[i] == '}' -> {
                            copy(1)
                            if (braces == 0) return
                            braces--
                        }
                        else -> copy(1)
                    }
                }
            }
        }
        val scanner = Scanner()
        scanner.code(template = false)
        return scanner.out.toString()
    }

    /**
     * S7 E5d-J (`e5dj_design.claude.r3.md` §3.1): the one production root besides main a unit may name — the preview host's no-op
     * hook accessor, compiled into every shipped and benchmark build type. No other root, and nothing outside this package tree.
     */
    private const val HOOKS_DEFAULT_BASE = "src/e5dHooksDefault/java/com/jay/fxi/"

    private fun pathForm(path: String) = (path.startsWith(BASE) || path.startsWith(HOOKS_DEFAULT_BASE)) && path.endsWith(".kt") && !path.startsWith("/") && '\\' !in path &&
        '\u0000' !in path && path.split('/').none { it.isEmpty() || it == "." || it == ".." }

    private fun JsonObject.string(key: String): String = (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content.orEmpty()

    fun sha(bytes: ByteArray): String = S6Krx3bOffWiringContractTest.sha(bytes)
}

/** The S64b delta resource bytes, read the same way the S64b helper reads its sibling inventory. */
internal object S64bResourceBytes {
    fun delta(): ByteArray {
        val stream = S64bResourceBytes::class.java.classLoader.getResourceAsStream("krx/s64b/fixture_delta.json")
        assertNotNull("precondition(post-S6): krx/s64b/fixture_delta.json exists", stream)
        return stream!!.use { it.readBytes() }
    }
}
