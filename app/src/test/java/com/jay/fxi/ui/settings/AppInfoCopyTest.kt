package com.jay.fxi.ui.settings

import com.jay.fxi.domain.model.RateSourceSets
import org.junit.Assert.assertEquals
import org.junit.Test

/** P-58: the app info lists the eight banks of the paid rate lists, in iOS `AppInfoView`'s order and names, and says how free shows Citi. */
class AppInfoCopyTest {
    @Test fun t01_theEightBanksOfEveryPaidList() {
        assertEquals("국민, 하나, 신한, 우리, 기업, 농협, SC제일, 부산", APP_INFO_BANKS)
        assertEquals(8, APP_INFO_BANKS.split(", ").size)
        assertEquals(RateSourceSets.PREMIUM_FX_SOURCES - "investing", setOf("kb", "hana", "shinhan", "woori", "ibk", "nh", "sc", "bs"))
        assertEquals(RateSourceSets.FX_RATE_SOURCES - RateSourceSets.PREMIUM_FX_SOURCES, setOf("citi"))
        assertEquals("무료 화면에서는 씨티 시세가 제공되면 ‘은행 순서 설정’에서 켤 수 있습니다.", APP_INFO_FREE_CITI_NOTE)
    }
}
