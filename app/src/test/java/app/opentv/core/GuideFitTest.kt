/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GuideFitTest {
    // A 1080p TV at xhdpi: 960 x 540 dp.
    private fun tv(ui: Int, guide: Int) =
        GuideFit.layout(1920, 1080, 2f, ui, guide, categoryRailOpen = false)

    @Test
    fun rowsFitCountsWholeRowsWithGapsBetween() {
        assertEquals(0, GuideFit.rowsFit(0f, 64f, 3f))
        assertEquals(0, GuideFit.rowsFit(63f, 64f, 3f))
        assertEquals(1, GuideFit.rowsFit(64f, 64f, 3f))
        assertEquals(1, GuideFit.rowsFit(130f, 64f, 3f))
        // Two rows and the gap between them, exactly.
        assertEquals(2, GuideFit.rowsFit(131f, 64f, 3f))
        assertEquals(0, GuideFit.rowsFit(500f, 0f, 3f))
    }

    @Test
    fun tvAtDefaultSizes() {
        // 540dp - 212 pane - 28 time labels = 300dp for rows of 64 + 3: four rows.
        val fit = tv(100, 100)
        assertEquals(4, fit.rowsFit)
        assertEquals(152f, fit.navRailPx, 0.01f)
        assertEquals(0f, fit.categoryRailPx, 0f)
        assertTrue(fit.paneHasVideoCard)
    }

    @Test
    fun smallerGuideFitsMoreRowsAndLargerFewer() {
        // Guide 70 %: (540 - 212 - 19.6) / (67 * 0.7) -> 6 rows.
        assertEquals(6, tv(100, 70).rowsFit)
        // Guide 130 %: (540 - 212 - 36.4) / (67 * 1.3) -> 3 rows.
        assertEquals(3, tv(100, 130).rowsFit)
    }

    @Test
    fun interfaceSizeGrowsThePaneAndTheGuideTogether() {
        // Interface 130 %: the window is 415dp; 415 - 212 - 28 = 175dp -> 2 rows.
        assertEquals(2, tv(130, 100).rowsFit)
        // Both at 130 %: the guide rows are 1.69x a dp of the device; one row left.
        assertEquals(1, tv(130, 130).rowsFit)
        // Both at 70 %: 771dp tall; (771 - 212 - 19.6) / 46.9 -> 11 rows.
        assertEquals(11, tv(70, 70).rowsFit)
    }

    @Test
    fun touchScreensKeepTheCategoryRailOpen() {
        val fit = GuideFit.layout(2400, 1000, 2.625f, 100, 100, categoryRailOpen = true)
        assertEquals(240f * 2.625f, fit.categoryRailPx, 0.01f)
        // 2400px is 914dp; less the two rails leaves 598dp, just short of room for the video card.
        assertFalse(fit.paneHasVideoCard)
        // 1000px is 381dp: 381 - 212 - 28 = 141dp -> 2 rows.
        assertEquals(2, fit.rowsFit)
    }

    private fun compactTv(ui: Int, guide: Int) =
        GuideFit.layout(1920, 1080, 2f, ui, guide, categoryRailOpen = false, compactGuide = true)

    @Test
    fun compactGuideShowsEightChannelsOnATelevision() {
        // 540dp - 206 pane - 24 time labels = 310dp: eight rows of 37 with seven gaps of 2, exactly.
        val fit = compactTv(100, 100)
        assertEquals(8, fit.rowsFit)
        // The guide has the whole width: the nav rail is out of sight.
        assertEquals(0f, fit.navRailPx, 0f)
        assertEquals(1920f, fit.guideWidthPx, 0f)
        assertTrue(fit.paneHasVideoCard)
    }

    @Test
    fun compactGuideAtOtherSizes() {
        // Guide 70 %: (540 - 206 - 16.8) / (39 * 0.7) -> 11 rows, and at 130 % 6.
        assertEquals(11, compactTv(100, 70).rowsFit)
        assertEquals(6, compactTv(100, 130).rowsFit)
        // Interface 130 %: the window is 415dp; 415 - 206 - 24 = 185dp -> 4 rows.
        assertEquals(4, compactTv(130, 100).rowsFit)
        // Both at 130 %, and both at 70 %.
        assertEquals(3, compactTv(130, 130).rowsFit)
        assertEquals(20, compactTv(70, 70).rowsFit)
    }

    @Test
    fun compactGuideOnATouchScreenHasRoomForTheVideoCard() {
        val fit = GuideFit.layout(2400, 1000, 2.625f, 100, 100, categoryRailOpen = true, compactGuide = true)
        // 914dp less the category rail alone leaves 674dp.
        assertTrue(fit.paneHasVideoCard)
        // 381 - 206 - 24 = 151dp -> 3 rows.
        assertEquals(3, fit.rowsFit)
    }

    /** Compose draws whole pixels, and with this many rows the difference adds up. */
    @Test
    fun rowsAreCountedAsTheyAreDrawn() {
        // 1.2 px a dp. Rows of 44.4 px and gaps of 2.4 are drawn as 44 and 2: 742 px have room for 16 and not 15.
        assertEquals(16, compactTv(75, 80).rowsFit)
        // 1.125 px a dp. Rows of 41.6 px are drawn as 42: 744 px have room for 16 and not 17.
        assertEquals(16, compactTv(75, 75).rowsFit)
        // 1.875 px a dp. Gaps of 5.6 px are drawn as 6: 497 px have room for 3 of the usual rows and not 4.
        assertEquals(3, tv(125, 75).rowsFit)
    }

    @Test
    fun aWindowShorterThanThePaneFitsNothing() {
        assertEquals(0, GuideFit.layout(1920, 300, 2f, 100, 100, categoryRailOpen = false).rowsFit)
    }

    @Test
    fun automaticAndUnknownSpansRetainTheOriginalScale() {
        for (hours in listOf(-1, 0, 1, 5)) {
            assertEquals(4f, GuideAppearance(hours).minuteDp(860f), 0f)
        }
    }

    @Test
    fun chosenHoursFitBetweenTheChannelColumnAndTheRightEdge() {
        for (hours in 2..4) {
            val appearance = GuideAppearance(hours)
            val fit = GuideFit.layout(1920, 1080, 2f, 100, 100, categoryRailOpen = false, appearance = appearance)
            val available = fit.guideWidthPx - fit.channelColumnPx - (24 + GuideFit.COLUMN_GAP_DP) * fit.guideDensity
            assertEquals(available, fit.halfHourPx * 2 * hours, 0.001f)
            assertEquals(appearance.minuteDp(860f) * 60, fit.halfHourPx, 0.001f)
        }
    }

    /** A phone on its side with the categories open has 575dp for the guide. There, 3 and 4 hours were the same once. */
    @Test
    fun aNarrowGridShowsAsManyHoursAsWereChosen() {
        for (hours in 2..4) {
            val minute = GuideAppearance(hours).minuteDp(575f)
            assertEquals(hours * 60f, (575f - GuideFit.CHANNEL_COLUMN_DP - GuideFit.COLUMN_GAP_DP) / minute, 0.01f)
        }
    }

    @Test
    fun theNarrowestGridStillHasRoomForTheLabelsOfItsHours() {
        assertEquals(GuideFit.LABEL_DP, GuideAppearance(4).minuteDp(210f) * 60, 0.001f)
    }
}
