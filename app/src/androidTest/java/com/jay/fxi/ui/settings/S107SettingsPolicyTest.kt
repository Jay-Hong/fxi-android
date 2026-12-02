package com.jay.fxi.ui.settings

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.jay.fxi.data.auth.AuthIdentityFence
import com.jay.fxi.data.entitlements.OwnedPremiumAccess
import com.jay.fxi.data.entitlements.PremiumAccessState
import com.jay.fxi.service.NotificationCapability
import com.jay.fxi.ui.alert.LocalNotificationPermissionEnvironment
import com.jay.fxi.ui.alert.NotificationPermissionEnvironment
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * S10-7 D2 (design record `s10_7_design.agreed.record.r1.md` §5): the real SettingsMainContent under the S7 environment seam,
 * with each caller's fixed policy. The free settings (`showRatingOption = false, showNotificationRow = false`) show neither
 * row, even for an owner the helper owes an action; the premium defaults keep the permission row on the action alone and the
 * rating row in both permission states. Same rig as S7E5B2B1SettingsRowTest; nothing here opens a dialog or a settings screen.
 */
@RunWith(AndroidJUnit4::class)
class S107SettingsPolicyTest {

    @get:Rule val compose = createComposeRule()

    private class Rig(capability: NotificationCapability) {
        val displayed = MutableStateFlow<NotificationCapability?>(capability)
        val requests = mutableListOf<AuthIdentityFence?>()
        val granted = mutableListOf<AuthIdentityFence>()
        val env = NotificationPermissionEnvironment(
            admitted = { true },
            liveIdentity = { A },
            premium = MutableStateFlow(OwnedPremiumAccess(A.uid, A.authGeneration, PremiumAccessState.PremiumConfirmed)),
            displayed = displayed,
            onRequestResult = { requests += it; false },
            onAlreadyGranted = { granted += it; true }
        )
    }

    private fun show(rig: Rig, free: Boolean) = compose.setContent {
        CompositionLocalProvider(LocalNotificationPermissionEnvironment provides rig.env) {
            SettingsMainContent(
                userInfo = null,
                showRatingOption = !free,
                onDismiss = {},
                onNavigateProfile = {},
                onNavigateAppInfo = {},
                onNavigateNotices = {},
                onNavigateAppRating = {},
                onNavigatePrivacyPolicy = {},
                showNotificationRow = !free
            )
        }
    }

    private fun permissionRows() = compose.onAllNodes(hasTestTag(SettingsTags.NOTIFICATION_ROW)).fetchSemanticsNodes().size
    private fun ratingRows() = compose.onAllNodes(hasText("앱 평가하기")).fetchSemanticsNodes().size

    @Test fun S107_D2a_theFreeSettingsShowNeitherRowEvenWhenTheActionIsOwed() {
        val rig = Rig(NotificationCapability.APP_DISABLED)
        show(rig, free = true)
        compose.waitForIdle()
        assertEquals("no permission row in the free settings", 0, permissionRows())
        assertEquals("no rating row in the free settings", 0, ratingRows())
        assertEquals("no request and no grant read", 0, rig.requests.size + rig.granted.size)
    }

    @Test fun S107_D2b_thePremiumSettingsShowThePermissionRowOnlyWhenOwedAndTheRatingRowInBothStates() {
        val rig = Rig(NotificationCapability.APP_DISABLED)
        show(rig, free = false)
        compose.waitForIdle()
        assertEquals("premium, notifications blocked: the row", 1, permissionRows())
        assertEquals(1, ratingRows())
        rig.displayed.value = NotificationCapability.GRANTED
        compose.waitForIdle()
        assertEquals("premium, notifications and channel shown: no row", 0, permissionRows())
        assertEquals("the rating row stays", 1, ratingRows())
    }

    private companion object {
        val A = AuthIdentityFence("user-a", 1L)
    }
}
