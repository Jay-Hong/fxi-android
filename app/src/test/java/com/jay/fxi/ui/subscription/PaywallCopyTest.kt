package com.jay.fxi.ui.subscription

import com.revenuecat.purchases.PackageType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * P-62·P-63·P-64: the paywall's benefit rows, the notice each store answer maps to (iOS `PaywallFeatureCopy`, `PaywallAlertKind`)
 * and the buttons' states by product count, product query and transaction.
 */
class PaywallCopyTest {
    @Test fun t01_benefitRowsAreIosItemsInOrder() {
        assertEquals(listOf(
            "실시간 환율·그래프 업데이트",
            "은행별 환율·비교 알림",
            "거래소 테더·김프·비교 알림",
            "뉴스속보 먼저 보기·환율 보고서",
        ), PAYWALL_FEATURES)
    }

    @Test fun t02_aStepThatSucceededIsTitledInProgress_anythingElseAnError() {
        assertEquals("확인 중" to "구독을 확인하는 중입니다. 잠시 후 자동으로 반영됩니다.",
            PaywallNotice.CONFIRMING.title to PaywallNotice.CONFIRMING.text)
        assertEquals("확인 중" to "결제가 처리 중입니다. 잠시 후 앱을 다시 시작해주세요.",
            PaywallNotice.PROCESSING.title to PaywallNotice.PROCESSING.text)
        assertEquals("오류" to "복원할 구독이 없습니다", PaywallNotice.NO_SUBSCRIPTION.title to PaywallNotice.NO_SUBSCRIPTION.text)
        assertEquals("오류" to "지금은 결제를 진행할 수 없습니다. 잠시 후 다시 시도해주세요.",
            PaywallNotice.UNAVAILABLE.title to PaywallNotice.UNAVAILABLE.text)
        assertEquals("오류", PaywallNotice("SDK error").title)
    }

    /** The mappings the purchase and restore callbacks call — swapping any two answers fails here, not only in the constants. */
    @Test fun t03_eachStoreAnswerMapsToItsNotice() {
        assertEquals(PaywallNotice.CONFIRMING, PaywallNotice.afterPurchase(premium = true))
        assertEquals(PaywallNotice.PROCESSING, PaywallNotice.afterPurchase(premium = false))
        assertNull(PaywallNotice.afterPurchaseError(userCancelled = true, message = "cancelled"))
        assertEquals("오류" to "SDK error", PaywallNotice.afterPurchaseError(userCancelled = false, message = "SDK error")!!.let { it.title to it.text })
        assertEquals(PaywallNotice.CONFIRMING, PaywallNotice.afterRestore(premium = true))
        assertEquals(PaywallNotice.NO_SUBSCRIPTION, PaywallNotice.afterRestore(premium = false))
        assertEquals("오류" to "SDK error", PaywallNotice.afterRestoreError("SDK error").let { it.title to it.text })
    }

    /** P-63, as (purchase enabled, restore enabled): the product comes from the current list; restore never needs one. */
    @Test fun t04_buttonsByProductsQueryAndTransaction() {
        fun buttons(type: PackageType, annual: String?, monthly: String?, purchasing: Boolean = false, loading: Boolean = false) =
            purchaseEnabled(chosenPackage(type, annual, monthly) != null, purchasing, loading) to restoreEnabled(purchasing, loading)
        assertEquals("query failed or an empty answer", false to true, buttons(PackageType.ANNUAL, null, null))
        assertEquals("chosen, then the list emptied", false to true, buttons(PackageType.MONTHLY, null, null))
        assertEquals("one product", true to true, buttons(PackageType.ANNUAL, null, "m"))
        assertEquals("two products, one chosen", true to true, buttons(PackageType.MONTHLY, "a", "m"))
        assertEquals("querying", false to false, buttons(PackageType.ANNUAL, "a", "m", loading = true))
        assertEquals("in a transaction", false to false, buttons(PackageType.ANNUAL, "a", "m", purchasing = true))
        assertEquals("the chosen kind", "m", chosenPackage(PackageType.MONTHLY, "a", "m"))
        assertEquals("annual first", "a", chosenPackage(PackageType.ANNUAL, "a", "m"))
        assertEquals("the chosen kind is gone", "a", chosenPackage(PackageType.MONTHLY, "a", null))
    }
}
