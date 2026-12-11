package com.jay.fxi.ui.subscription

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.jay.fxi.subscription.RevenueCatIdentity
import com.jay.fxi.subscription.RevenueCatPort
import com.jay.fxi.subscription.SubscriptionManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * P-63·P-66 on the real PaywallScreen with no product to offer: a build without a RevenueCat key ([RevenueCatPort.enabled] is
 * false), so `loadOfferings` only records its error and nothing reaches the SDK. Nothing here taps purchase or restore, and
 * the privacy policy (a WebView on a public page) is never opened.
 */
@RunWith(AndroidJUnit4::class)
class PaywallNoProductsDeviceTest {

    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private object NoKey : RevenueCatPort {
        override fun enabled() = false
        override fun listen(onSignal: () -> Unit) = error("not configured")
        override fun ensureConfigured() = false
        override fun appUserId() = error("not configured")
        override fun isAnonymous() = error("not configured")
        override fun logIn(uid: String, done: (Boolean?) -> Unit) = error("not configured")
        override fun logOut(done: (Boolean) -> Unit) = error("not configured")
        override fun premium(done: (Boolean?) -> Unit) = error("not configured")
    }

    private val work = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val manager = SubscriptionManager(
        rehydratePush = {},
        localPremiumSignal = { _, _ -> },
        identity = RevenueCatIdentity(NoKey),
        currentFence = { null },
        ticket = { null },
        revenueCatWork = work,
        log = { _, _ -> }
    )
    private var closes = 0

    @After fun stop() = work.cancel()

    private fun show() {
        compose.setContent { PaywallScreen(subscriptionManager = manager, onClose = { closes++ }) }
        compose.waitUntil(5_000) { compose.onAllNodes(hasText("구독 옵션을 불러올 수 없습니다")).fetchSemanticsNodes().isNotEmpty() }
    }

    /** P-63: the product list failed, yet restore is there and usable; purchase is there, disabled, and says why. */
    @Test fun t01_restoreAndADisabledPurchaseStayWithoutProducts() {
        show()
        compose.onNode(hasText("구매 복원") and hasClickAction()).performScrollTo().assertIsDisplayed().assertIsEnabled()
        compose.onNode(hasText("구독 옵션을 선택하세요") and hasClickAction()).performScrollTo().assertIsDisplayed().assertIsNotEnabled()
    }

    /** P-66: with no document open, system back closes the paywall once, back to the screen that opened it. */
    @Test fun t02_systemBackClosesThePaywall() {
        show()
        assertEquals(0, closes)
        compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
        compose.waitForIdle()
        assertEquals(1, closes)
    }
}
