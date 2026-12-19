/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.core

import kotlin.math.floor

/**
 * The fixed sizes of the wide Live TV screen (nav rail, preview pane, time-grid guide), in dp, and
 * the maths for how they land on a real window at a given interface and guide size.
 *
 * The guide, the preview pane and the nav rail take their sizes from here, and so does the size
 * preview in Settings, so the preview can't drift from what the screens actually draw.
 */
object GuideFit {
    /** The app's own side rail (icons only) on a wide window. */
    const val NAV_RAIL_DP = 76f

    /** The Live TV category rail. A remote slides it shut once you are in the guide. */
    const val CATEGORY_RAIL_DP = 240f

    /** The now/next pane above the guide. */
    const val PREVIEW_PANE_DP = 212f

    /** Below this width the pane leaves out its video card. */
    const val PREVIEW_PANE_NARROW_DP = 600f

    /** The half-hour labels above the guide rows. */
    const val TIME_HEADER_DP = 28f

    /** One channel row of the time grid, and the gap between rows. */
    const val ROW_DP = 64f
    const val ROW_GAP_DP = 3f

    /** The fixed channel cell at the start of each row. */
    const val CHANNEL_COLUMN_DP = 220f

    /** Timeline width of one minute: half an hour is 120dp. */
    const val MINUTE_DP = 4f

    /**
     * How the wide Live TV screen lands on a window [widthPx] x [heightPx] (the area left once
     * system bars are taken off). [baseDensity] is the device's own px per dp; [uiPercent] and
     * [guidePercent] are the two size settings. [categoryRailOpen] is true on a touch screen,
     * where the category rail always stays open, and false for a remote, where it slides shut
     * once you are in the guide.
     */
    fun layout(
        widthPx: Int,
        heightPx: Int,
        baseDensity: Float,
        uiPercent: Int,
        guidePercent: Int,
        categoryRailOpen: Boolean,
    ): Layout = layout(
        widthPx, heightPx, baseDensity,
        SizePercent.factor(uiPercent), SizePercent.factor(guidePercent),
        categoryRailOpen,
    )

    /** As above with the scales as factors (1.0 = 100 %), so an animation can pass values in between. */
    fun layout(
        widthPx: Int,
        heightPx: Int,
        baseDensity: Float,
        uiScale: Float,
        guideScale: Float,
        categoryRailOpen: Boolean,
    ): Layout {
        val ui = baseDensity * uiScale
        val guide = ui * guideScale
        val navRail = NAV_RAIL_DP * ui
        val categoryRail = if (categoryRailOpen) CATEGORY_RAIL_DP * ui else 0f
        val guideWidth = (widthPx - navRail - categoryRail).coerceAtLeast(0f)
        val pane = PREVIEW_PANE_DP * ui
        val header = TIME_HEADER_DP * guide
        val row = ROW_DP * guide
        val gap = ROW_GAP_DP * guide
        val rowsArea = (heightPx - pane - header).coerceAtLeast(0f)
        return Layout(
            uiDensity = ui,
            guideDensity = guide,
            navRailPx = navRail,
            categoryRailPx = categoryRail,
            guideWidthPx = guideWidth,
            previewPanePx = pane,
            paneHasVideoCard = guideWidth / ui >= PREVIEW_PANE_NARROW_DP,
            timeHeaderPx = header,
            rowPx = row,
            rowGapPx = gap,
            channelColumnPx = CHANNEL_COLUMN_DP * guide,
            halfHourPx = 30 * MINUTE_DP * guide,
            rowsFit = rowsFit(rowsArea, row, gap),
        )
    }

    /** Whole rows of [rowPx], [gapPx] apart, that fit in [areaPx]. */
    fun rowsFit(areaPx: Float, rowPx: Float, gapPx: Float): Int {
        if (areaPx <= 0f || rowPx <= 0f) return 0
        // n rows take n * row + (n - 1) * gap. A hair of tolerance so 3 rows that fit exactly
        // aren't lost to float rounding.
        return floor((areaPx + gapPx + 0.01f) / (rowPx + gapPx)).toInt().coerceAtLeast(0)
    }

    data class Layout(
        val uiDensity: Float,
        val guideDensity: Float,
        val navRailPx: Float,
        val categoryRailPx: Float,
        val guideWidthPx: Float,
        val previewPanePx: Float,
        val paneHasVideoCard: Boolean,
        val timeHeaderPx: Float,
        val rowPx: Float,
        val rowGapPx: Float,
        val channelColumnPx: Float,
        val halfHourPx: Float,
        /** Channel rows wholly on screen below the pane and the time labels. */
        val rowsFit: Int,
    )
}
