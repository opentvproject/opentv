/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.core

import kotlin.math.floor
import kotlin.math.roundToInt

/** What the viewer chose about how the guide looks (issues #194 and #203). As it stands here, it looks as it always has. */
data class GuideAppearance(
    /** How many hours fit across the grid, from 2 to 4. Zero keeps the original fixed scale. */
    val hours: Int = 0,
    val logos: Boolean = true,
    /** Two lines for the title of a programme, where there is the height for them. */
    val twoLines: Boolean = true,
    /** A colour of their own for the programmes that are on now. */
    val highlight: Boolean = true,
    /** A line from top to bottom where the time is now. */
    val timeLine: Boolean = false,
    /** Two lines for the name of a channel. */
    val wrapNames: Boolean = false,
    /** A stronger frame around what has the highlight. */
    val outline: Boolean = false,
) {
    /** How wide a minute is in a grid of this width. The narrowest still needs room for the labels of its hours. */
    fun minuteDp(gridWidthDp: Float): Float {
        if (hours !in 2..4) return GuideFit.MINUTE_DP
        val timeline = gridWidthDp - GuideFit.CHANNEL_COLUMN_DP - GuideFit.COLUMN_GAP_DP
        return (timeline / (hours * 60)).coerceAtLeast(GuideFit.LABEL_DP / 60)
    }
}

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

    /** Below this width the pane above the guide leaves out its video card. */
    const val PREVIEW_PANE_NARROW_DP = 600f

    /** The fixed channel cell at the start of each row. */
    const val CHANNEL_COLUMN_DP = 220f
    const val COLUMN_GAP_DP = 3f

    /** Timeline width of one minute: half an hour is 120dp. */
    const val MINUTE_DP = 4f

    /** What the label of a time needs. Where half an hour is less than that, only every hour has one. */
    const val LABEL_DP = 72f

    /**
     * The least width of a programme, so that a very short one still shows its name. With more hours across the grid
     * everything on it is narrower, and so is this: as many minutes as ever.
     */
    fun minBlockDp(minuteDp: Float): Float = MIN_BLOCK_DP * minOf(1f, minuteDp / MINUTE_DP)

    private const val MIN_BLOCK_DP = 72f

    /**
     * The heights that "Compact guide" lowers. It takes from the space around the text and never
     * from the text itself, so more channels fit without anything getting harder to read.
     */
    data class Heights(
        /** The now/next pane above the guide, and the space it leaves above and below its content. */
        val paneDp: Float,
        val panePaddingDp: Float,
        /** The half-hour labels above the guide rows. */
        val timeHeaderDp: Float,
        /** One channel row, the gap between rows, and the channel's logo in its row. */
        val rowDp: Float,
        val rowGapDp: Float,
        val logoDp: Float,
    )

    private val ROOMY =
        Heights(paneDp = 212f, panePaddingDp = 12f, timeHeaderDp = 28f, rowDp = 64f, rowGapDp = 3f, logoDp = 34f)

    /**
     * A 1080p TV is 540dp high: 206 + 24 + 8 rows of 37 + 7 gaps of 2, so eight whole channels.
     * 37dp is also what a channel's name with a line below it needs, or a title of two lines.
     */
    private val COMPACT =
        Heights(paneDp = 206f, panePaddingDp = 9f, timeHeaderDp = 24f, rowDp = 37f, rowGapDp = 2f, logoDp = 30f)

    /** The heights to draw with, by the "Compact guide" setting. */
    fun heights(compactGuide: Boolean): Heights = if (compactGuide) COMPACT else ROOMY

    /**
     * How the wide Live TV screen lands on a window [widthPx] x [heightPx] (the area left once
     * system bars are taken off). [baseDensity] is the device's own px per dp; [uiPercent] and
     * [guidePercent] are the two size settings. [categoryRailOpen] is true on a touch screen,
     * where the category rail always stays open, and false for a remote, where it slides shut
     * once you are in the guide. [compactGuide] is the setting of that name, which also keeps the
     * nav rail out of sight.
     */
    fun layout(
        widthPx: Int,
        heightPx: Int,
        baseDensity: Float,
        uiPercent: Int,
        guidePercent: Int,
        categoryRailOpen: Boolean,
        compactGuide: Boolean = false,
        appearance: GuideAppearance = GuideAppearance(),
    ): Layout = layout(
        widthPx, heightPx, baseDensity,
        SizePercent.factor(uiPercent), SizePercent.factor(guidePercent),
        categoryRailOpen, compactGuide, appearance,
    )

    /** As above with the scales as factors (1.0 = 100 %), so an animation can pass values in between. */
    fun layout(
        widthPx: Int,
        heightPx: Int,
        baseDensity: Float,
        uiScale: Float,
        guideScale: Float,
        categoryRailOpen: Boolean,
        compactGuide: Boolean = false,
        appearance: GuideAppearance = GuideAppearance(),
    ): Layout {
        val ui = baseDensity * uiScale
        val guide = ui * guideScale
        val heights = heights(compactGuide)
        val navRail = if (compactGuide) 0f else NAV_RAIL_DP * ui
        val categoryRail = if (categoryRailOpen) CATEGORY_RAIL_DP * ui else 0f
        val guideWidth = (widthPx - navRail - categoryRail).coerceAtLeast(0f)
        // Whole pixels, as they are drawn. Over a screenful of low rows the parts of a pixel add up
        // to a row more or less.
        val pane = wholePx(heights.paneDp * ui)
        val header = wholePx(heights.timeHeaderDp * guide)
        val row = wholePx(heights.rowDp * guide)
        val gap = wholePx(heights.rowGapDp * guide)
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
            // The grid has 12dp of padding on either side inside the guide density.
            halfHourPx = 30 * appearance.minuteDp(guideWidth / guide - 24f) * guide,
            appearance = appearance,
            rowsFit = rowsFit(rowsArea, row, gap),
        )
    }

    private fun wholePx(px: Float): Float = px.roundToInt().toFloat()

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
        val appearance: GuideAppearance,
        /** Channel rows wholly on screen below the pane and the time labels. */
        val rowsFit: Int,
    )
}
