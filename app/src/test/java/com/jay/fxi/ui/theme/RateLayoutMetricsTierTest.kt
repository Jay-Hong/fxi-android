package com.jay.fxi.ui.theme

import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Android selects Compact below 375dp, matching the iOS threshold of 375pt. Phone starts at 375dp and Tablet at 600dp.
 * The compact direction symbol uses 11sp on Android. The other compact sizes asserted here follow iOS.
 */
class RateLayoutMetricsTierTest {

    @Test fun T01_theWidthPicksTheTier() {
        // 800dp tall: the graph's height multiplier is 1, so the tier comes back unchanged.
        assertEquals(RateLayoutMetrics.Compact, RateLayoutMetrics.fromWindow(320.dp, 800.dp))
        assertEquals(RateLayoutMetrics.Compact, RateLayoutMetrics.fromWindow(360.dp, 800.dp))
        assertEquals(RateLayoutMetrics.Compact, RateLayoutMetrics.fromWindow(374.9.dp, 800.dp))
        assertEquals(RateLayoutMetrics.Phone, RateLayoutMetrics.fromWindow(375.dp, 800.dp))
        assertEquals(RateLayoutMetrics.Phone, RateLayoutMetrics.fromWindow(392.7.dp, 800.dp))
        assertEquals(RateLayoutMetrics.Phone, RateLayoutMetrics.fromWindow(599.9.dp, 800.dp))
        assertEquals(RateLayoutMetrics.Tablet, RateLayoutMetrics.fromWindow(600.dp, 800.dp))
        assertEquals("fromWidth goes through the same split", RateLayoutMetrics.Compact.barHeight,
            RateLayoutMetrics.fromWidth(360.dp).barHeight)
    }

    @Test fun T02_theCompactTierKeepsTheHeightRule() {
        assertEquals(190.dp * 0.92f, RateLayoutMetrics.fromWindow(360.dp, 699.dp).graphHeight)
        assertEquals(190.dp * 1.1f, RateLayoutMetrics.fromWindow(360.dp, 880.dp).graphHeight)
    }

    /** iOS `LayoutMetrics` compact: bar 38, icon 28, figure 16, difference 13, time 10 in a 42 column 4 from the bar, title 15. */
    @Test fun T03_compactOverridesOnlyTheListedPhoneValues() {
        val c = RateLayoutMetrics.Compact
        assertEquals(38.dp, c.barHeight)
        assertEquals(28.dp, c.bankIconSize)
        assertEquals(16.sp, c.rateValueFontSize)
        assertEquals(13.sp, c.diffFontSize)
        assertEquals(11.sp, c.directionFontSize)
        assertEquals(10.sp, c.timestampFontSize)
        assertEquals(42.dp, c.timestampWidth)
        assertEquals(4.dp, c.barTimestampSpacing)
        assertEquals(15.sp, c.sectionTitleFontSize)
        val p = RateLayoutMetrics.Phone
        assertEquals("every other value is the phone's", p, c.copy(
            barHeight = p.barHeight, bankIconSize = p.bankIconSize, rateValueFontSize = p.rateValueFontSize,
            diffFontSize = p.diffFontSize, directionFontSize = p.directionFontSize, timestampFontSize = p.timestampFontSize,
            timestampWidth = p.timestampWidth, barTimestampSpacing = p.barTimestampSpacing,
            sectionTitleFontSize = p.sectionTitleFontSize))
    }

    /** The reference's name is two smaller than a difference, as iOS `diffSection` draws it; the phone's difference stays 15. */
    @Test fun T04_theReferenceNameIsTwoBelowTheDifference() {
        assertEquals(15.sp, RateLayoutMetrics.Phone.diffFontSize)
        assertEquals(13.sp, RateLayoutMetrics.Phone.referenceLabelFontSize)
        assertEquals(11.sp, RateLayoutMetrics.Compact.referenceLabelFontSize)
        assertEquals(12.sp, RateLayoutMetrics.Tablet.referenceLabelFontSize)
    }
}
