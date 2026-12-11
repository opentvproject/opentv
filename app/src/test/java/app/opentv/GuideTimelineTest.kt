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
import org.junit.Test

class GuideTimelineTest {

    // ---- Minute clock -------------------------------------------------------------------------

    @Test
    fun minuteFloorDropsSecondsAndMillis() {
        val minute = 29_000_000L * 60_000L
        assertThat(GuideClock.minuteFloor(minute)).isEqualTo(minute)
        assertThat(GuideClock.minuteFloor(minute + 1)).isEqualTo(minute)
        assertThat(GuideClock.minuteFloor(minute + 59_999)).isEqualTo(minute)
        assertThat(GuideClock.minuteFloor(minute + 60_000)).isEqualTo(minute + 60_000)
    }

    @Test
    fun everyInstantInAMinuteGivesTheSameValue() {
        // The whole point: rows see one value for a whole minute, so they can be skipped.
        val minute = 29_000_000L * 60_000L
        val values = (0 until 60_000 step 997).map { GuideClock.minuteFloor(minute + it) }.toSet()
        assertThat(values).containsExactly(minute)
    }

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

    // ---- Strip layout -------------------------------------------------------------------------

    private val window = 1_000L * 60_000L
    private fun at(minutes: Int) = window + minutes * 60_000L

    @Test
    fun layoutPlacesBlocksByMinuteWithGapSpacers() {
        val slots = GuideStrip.layout(
            starts = listOf(at(0), at(60)),
            ends = listOf(at(30), at(120)),
            windowStartMillis = window,
            minuteDp = 4f,
            minBlockDp = 72f,
        )
        assertThat(slots).containsExactly(
            StripSlot.Block(0, 0f, 120f),
            StripSlot.Gap(120f),
            StripSlot.Block(1, 240f, 240f),
        ).inOrder()
    }

    @Test
    fun programmeStartedBeforeTheWindowIsDrawnFromItsStart() {
        val slots = GuideStrip.layout(
            starts = listOf(at(-45)),
            ends = listOf(at(30)),
            windowStartMillis = window,
            minuteDp = 4f,
            minBlockDp = 72f,
        )
        assertThat(slots).containsExactly(StripSlot.Block(0, 0f, 120f))
    }

    @Test
    fun shortBlockIsFlooredAndTheDebtIsRepaidFromTheNextGap() {
        // A 5-minute show would be 20dp; it borrows 52dp to reach 72dp, and the 30-minute gap
        // that follows (120dp) pays it back, so the next block still starts at its true minute.
        val slots = GuideStrip.layout(
            starts = listOf(at(0), at(35)),
            ends = listOf(at(5), at(65)),
            windowStartMillis = window,
            minuteDp = 4f,
            minBlockDp = 72f,
        )
        assertThat(slots).containsExactly(
            StripSlot.Block(0, 0f, 72f),
            StripSlot.Gap(68f),
            StripSlot.Block(1, 140f, 120f),
        ).inOrder()
    }

    // ---- Visible span -------------------------------------------------------------------------

    @Test
    fun spanIsUnknownUntilTheStripIsMeasured() {
        assertThat(GuideStrip.span(scrollPx = 0, viewportPx = 0, density = 2f)).isNull()
    }

    @Test
    fun spanCoversTheViewportWithAQuarterScreenEitherSide() {
        // 1600px viewport at density 2 = 800dp; steps of 400px = 200dp.
        val span = GuideStrip.span(scrollPx = 0, viewportPx = 1600, density = 2f)!!
        assertThat(span).isEqualTo(StripSpan(fromDp = -200f, toDp = 1200f))
    }

    @Test
    fun spanOnlyMovesInQuarterScreenSteps() {
        val a = GuideStrip.span(scrollPx = 0, viewportPx = 1600, density = 2f)
        val b = GuideStrip.span(scrollPx = 399, viewportPx = 1600, density = 2f)
        val c = GuideStrip.span(scrollPx = 400, viewportPx = 1600, density = 2f)
        assertThat(b).isEqualTo(a)
        assertThat(c).isEqualTo(StripSpan(fromDp = 0f, toDp = 1400f))
    }

    @Test
    fun spanAlwaysContainsWhatIsOnScreen() {
        val viewport = 1600
        val density = 2f
        for (scroll in 0..20_000 step 37) {
            val span = GuideStrip.span(scroll, viewport, density)!!
            assertThat(span.fromDp).isAtMost(scroll / density)
            assertThat(span.toDp).isAtLeast((scroll + viewport) / density)
        }
    }

    // ---- Culling ------------------------------------------------------------------------------

    /** Twenty-four one-hour blocks, back to back: 240dp each. */
    private val day: List<StripSlot> = GuideStrip.layout(
        starts = (0 until 24).map { at(it * 60) },
        ends = (0 until 24).map { at(it * 60 + 60) },
        windowStartMillis = window,
        minuteDp = 4f,
        minBlockDp = 72f,
    )

    private fun List<StripSlot>.totalWidth() = sumOf { it.widthDp.toDouble() }
    private fun List<StripSlot>.blockIndices() = filterIsInstance<StripSlot.Block>().map { it.index }

    @Test
    fun cullWithUnknownSpanKeepsEverything() {
        assertThat(GuideStrip.cull(day, null)).isSameInstanceAs(day)
    }

    @Test
    fun cullKeepsOverlappingBlocksPlusOneNeighbourEachSide() {
        // 600..1100dp overlaps hours 2, 3 and 4 (480..1200); 1 and 5 are the neighbours.
        val shown = GuideStrip.cull(day, StripSpan(600f, 1100f))
        assertThat(shown.blockIndices()).containsExactly(1, 2, 3, 4, 5).inOrder()
        assertThat(shown.first()).isEqualTo(StripSlot.Gap(240f))
        assertThat(shown.last()).isEqualTo(StripSlot.Gap(18 * 240f))
    }

    @Test
    fun cullNeverChangesTheStripWidth() {
        for (from in -500..6_000 step 113) {
            val shown = GuideStrip.cull(day, StripSpan(from.toFloat(), from + 1_400f))
            assertThat(shown.totalWidth()).isEqualTo(day.totalWidth())
            // Adjacent gaps are merged into one spacer.
            shown.zipWithNext().forEach { (a, b) ->
                assertThat(a is StripSlot.Gap && b is StripSlot.Gap).isFalse()
            }
        }
    }

    @Test
    fun cullAtTheStartKeepsTheFirstBlock() {
        val shown = GuideStrip.cull(day, StripSpan(-200f, 1200f))
        assertThat(shown.blockIndices()).containsExactly(0, 1, 2, 3, 4, 5).inOrder()
    }

    @Test
    fun rowWhoseScheduleEndsBeforeTheSpanKeepsItsLastBlock() {
        val short = day.take(3)
        val shown = GuideStrip.cull(short, StripSpan(2_000f, 3_400f))
        assertThat(shown.blockIndices()).containsExactly(2)
        assertThat(shown.totalWidth()).isEqualTo(short.totalWidth())
    }

    @Test
    fun rowWhoseScheduleStartsAfterTheSpanKeepsItsFirstBlock() {
        val late = GuideStrip.layout(
            starts = listOf(at(600), at(660)),
            ends = listOf(at(660), at(720)),
            windowStartMillis = window,
            minuteDp = 4f,
            minBlockDp = 72f,
        )
        val shown = GuideStrip.cull(late, StripSpan(-200f, 1200f))
        assertThat(shown.blockIndices()).containsExactly(0)
        assertThat(shown.totalWidth()).isEqualTo(late.totalWidth())
    }

    @Test
    fun culledBlocksKeepTheirPositions() {
        val shown = GuideStrip.cull(day, StripSpan(2_000f, 3_000f))
        var x = 0f
        for (slot in shown) {
            if (slot is StripSlot.Block) assertThat(slot.startDp).isEqualTo(x)
            x += slot.widthDp
        }
    }
}
