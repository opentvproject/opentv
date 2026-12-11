/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv

import app.opentv.ui.channels.GuideClock
import app.opentv.ui.channels.GuideStrip
import app.opentv.ui.channels.StripSlot
import app.opentv.ui.channels.StripSpan
import com.google.common.truth.Truth.assertThat
import kotlin.math.roundToInt
import org.junit.Test

class GuideTimelineTest {

    // ---- Minute clock -------------------------------------------------------------------------

    @Test
    fun nextTickLandsOnTheMinuteBoundary() {
        val minute = 29_000_000L * 60_000L
        for (offset in listOf(1L, 500L, 30_000L, 59_999L)) {
            val now = minute + offset
            assertThat(now + GuideClock.millisUntilNextMinute(now)).isEqualTo(minute + 60_000)
        }
    }

    @Test
    fun tickOnTheBoundaryWaitsAFullMinute() {
        val minute = 29_000_000L * 60_000L
        assertThat(GuideClock.millisUntilNextMinute(minute)).isEqualTo(60_000L)
    }

    @Test
    fun ticksStayOnTheBoundaryWhenTheyWakeLate() {
        // A tick that wakes a little late still aims the next one at the following boundary.
        var now = 29_000_000L * 60_000L + 12_345L
        repeat(5) {
            now += GuideClock.millisUntilNextMinute(now) + 7 // woke 7 ms late
            assertThat(Math.floorMod(now, 60_000L)).isEqualTo(7L)
        }
    }

    // ---- Strip layout -------------------------------------------------------------------------

    private val window = 1_000L * 60_000L
    private fun at(minutes: Int) = window + minutes * 60_000L

    private fun layout(starts: List<Int>, ends: List<Int>, density: Float = 1f) = GuideStrip.layout(
        starts = starts.map(::at),
        ends = ends.map(::at),
        windowStartMillis = window,
        minuteDp = 4f,
        minBlockDp = 72f,
        density = density,
    )

    @Test
    fun layoutPlacesBlocksByMinuteWithGapSpacers() {
        assertThat(layout(listOf(0, 60), listOf(30, 120))).containsExactly(
            StripSlot.Block(0, 0, 120),
            StripSlot.Gap(120),
            StripSlot.Block(1, 240, 480),
        ).inOrder()
    }

    @Test
    fun programmeStartedBeforeTheWindowIsDrawnFromItsStart() {
        assertThat(layout(listOf(-45), listOf(30))).containsExactly(StripSlot.Block(0, 0, 120))
    }

    @Test
    fun shortBlockIsFlooredAndTheDebtIsRepaidFromTheNextGap() {
        // A 5-minute show would be 20dp; it borrows 52dp to reach 72dp, and the 30-minute gap
        // that follows (120dp) pays it back, so the next block still starts at its true minute.
        assertThat(layout(listOf(0, 35), listOf(5, 65))).containsExactly(
            StripSlot.Block(0, 0, 72),
            StripSlot.Gap(68),
            StripSlot.Block(1, 140, 260),
        ).inOrder()
    }

    @Test
    fun fractionalDensityUsesRoundedAbsoluteEdges() {
        // 4dp a minute at 1.33 is 5.32px a minute; 72dp at 1.8 (90 % guide at 2x) is 129.6px.
        for (density in listOf(1.33f, 1.8f, 2.625f)) {
            val starts = (0 until 40).map { it * 37 }
            val slots = layout(starts, starts.map { it + if (it % 2 == 0) 5 else 31 }, density)
            var x = 0
            for (slot in slots) {
                if (slot is StripSlot.Block) {
                    assertThat(slot.startPx).isEqualTo(x)
                    // Every edge is the rounded absolute position, so it can never drift.
                    assertThat(slot.startPx).isEqualTo((starts[slot.index] * 4f * density).roundToInt())
                }
                x += slot.widthPx
            }
        }
    }

    @Test
    fun fractionalDensityEdgesMatchTheTimeHeader() {
        // Back-to-back half hours: each block edge must sit exactly on the header's slot edge.
        val density = 1.33f
        val slots = layout((0 until 48).map { it * 30 }, (1..48).map { it * 30 }, density)
        slots.filterIsInstance<StripSlot.Block>().forEachIndexed { i, block ->
            assertThat(block.startPx).isEqualTo(GuideStrip.px(i * 120f, density))
            assertThat(block.endPx).isEqualTo(GuideStrip.px((i + 1) * 120f, density))
        }
    }

    // ---- Visible span -------------------------------------------------------------------------

    @Test
    fun spanIsUnknownUntilTheStripIsMeasured() {
        assertThat(GuideStrip.span(scrollPx = 0, viewportPx = 0)).isNull()
    }

    @Test
    fun spanCoversTheViewportWithAQuarterScreenEitherSide() {
        assertThat(GuideStrip.span(scrollPx = 0, viewportPx = 1600)).isEqualTo(StripSpan(-400, 2400))
    }

    @Test
    fun spanOnlyMovesInQuarterScreenSteps() {
        val a = GuideStrip.span(scrollPx = 0, viewportPx = 1600)
        assertThat(GuideStrip.span(scrollPx = 399, viewportPx = 1600)).isEqualTo(a)
        assertThat(GuideStrip.span(scrollPx = 400, viewportPx = 1600)).isEqualTo(StripSpan(0, 2800))
    }

    @Test
    fun spanAlwaysContainsWhatIsOnScreen() {
        val viewport = 1600
        for (scroll in 0..20_000 step 37) {
            val span = GuideStrip.span(scroll, viewport)!!
            assertThat(span.fromPx).isAtMost(scroll)
            assertThat(span.toPx).isAtLeast(scroll + viewport)
        }
    }

    // ---- Culling ------------------------------------------------------------------------------

    /** Twenty-four one-hour blocks, back to back: 240px each at density 1. */
    private val day: List<StripSlot> = layout((0 until 24).map { it * 60 }, (1..24).map { it * 60 })

    private fun List<StripSlot>.totalWidth() = sumOf { it.widthPx }
    private fun List<StripSlot>.blockIndices() = filterIsInstance<StripSlot.Block>().map { it.index }

    @Test
    fun cullWithUnknownSpanKeepsEverything() {
        assertThat(GuideStrip.cull(day, null)).isSameInstanceAs(day)
    }

    @Test
    fun cullKeepsOverlappingBlocksPlusOneNeighbourEachSide() {
        // 600..1100 overlaps hours 2, 3 and 4 (480..1200); 1 and 5 are the neighbours.
        val shown = GuideStrip.cull(day, StripSpan(600, 1100))
        assertThat(shown.blockIndices()).containsExactly(1, 2, 3, 4, 5).inOrder()
        assertThat(shown.first()).isEqualTo(StripSlot.Gap(240))
        assertThat(shown.last()).isEqualTo(StripSlot.Gap(18 * 240))
    }

    @Test
    fun focusedBlockOutsideTheScrollSpanKeepsItsNeighbours() {
        // The scroll still says hours 2..4 while focus has already run ahead to hour 9 (a held
        // RIGHT outrunning the scroll animation). The blocks around focus must be there so the
        // next RIGHT has somewhere to go.
        val keep = GuideStrip.keep(day, StripSpan(600, 1100), focusedIndex = 9)
        val kept = (0 until 24).filter(keep)
        assertThat(kept).containsExactly(1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12).inOrder()
        for (i in 9 - GuideStrip.FOCUS_NEIGHBOURS..9 + GuideStrip.FOCUS_NEIGHBOURS) {
            assertThat(keep(i)).isTrue()
        }
        assertThat(GuideStrip.FOCUS_NEIGHBOURS).isAtLeast(2)
    }

    @Test
    fun focusFarFromTheSpanKeepsTwoSeparateRuns() {
        val shown = GuideStrip.cull(day, StripSpan(0, 500), focusedIndex = 20)
        assertThat(shown.blockIndices()).containsExactly(0, 1, 2, 3, 17, 18, 19, 20, 21, 22, 23).inOrder()
        assertThat(shown.totalWidth()).isEqualTo(day.totalWidth())
    }

    @Test
    fun noFocusMeansOnlyTheSpan() {
        val keep = GuideStrip.keep(day, StripSpan(600, 1100), focusedIndex = -1)
        assertThat((0 until 24).filter(keep)).containsExactly(1, 2, 3, 4, 5).inOrder()
    }

    @Test
    fun cullNeverChangesTheStripWidthOrAnyEdge() {
        for (density in listOf(1f, 1.33f, 1.8f)) {
            val slots = layout((0 until 60).map { it * 23 }, (0 until 60).map { it * 23 + 9 }, density)
            val edges = slots.filterIsInstance<StripSlot.Block>().associate { it.index to it.startPx }
            for (from in -500..9_000 step 113) {
                for (focus in listOf(-1, 0, 30, 59)) {
                    val shown = GuideStrip.cull(slots, StripSpan(from, from + 1_400), focus)
                    assertThat(shown.totalWidth()).isEqualTo(slots.totalWidth())
                    var x = 0
                    for (slot in shown) {
                        if (slot is StripSlot.Block) assertThat(x).isEqualTo(edges.getValue(slot.index))
                        x += slot.widthPx
                    }
                    // Adjacent gaps are merged into one spacer.
                    shown.zipWithNext().forEach { (a, b) ->
                        assertThat(a is StripSlot.Gap && b is StripSlot.Gap).isFalse()
                    }
                }
            }
        }
    }

    @Test
    fun cullAtTheStartKeepsTheFirstBlock() {
        val shown = GuideStrip.cull(day, StripSpan(-200, 1200))
        assertThat(shown.blockIndices()).containsExactly(0, 1, 2, 3, 4, 5).inOrder()
    }

    @Test
    fun rowWhoseScheduleEndsBeforeTheSpanKeepsItsLastBlock() {
        val short = day.take(3)
        val shown = GuideStrip.cull(short, StripSpan(2_000, 3_400))
        assertThat(shown.blockIndices()).containsExactly(2)
        assertThat(shown.totalWidth()).isEqualTo(short.totalWidth())
    }

    @Test
    fun rowWhoseScheduleStartsAfterTheSpanKeepsItsFirstBlock() {
        val late = layout(listOf(600, 660), listOf(660, 720))
        val shown = GuideStrip.cull(late, StripSpan(-200, 1200))
        assertThat(shown.blockIndices()).containsExactly(0)
        assertThat(shown.totalWidth()).isEqualTo(late.totalWidth())
    }
}
