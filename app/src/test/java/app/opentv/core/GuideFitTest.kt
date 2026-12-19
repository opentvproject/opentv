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

    @Test
    fun aWindowShorterThanThePaneFitsNothing() {
        assertEquals(0, GuideFit.layout(1920, 300, 2f, 100, 100, categoryRailOpen = false).rowsFit)
    }
}
