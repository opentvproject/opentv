/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv

import app.opentv.core.GuideFit
import app.opentv.ui.channels.GuideClock
import app.opentv.ui.channels.GuideStrip
import app.opentv.ui.channels.StripSlot
import app.opentv.ui.channels.StripSpan
import com.google.common.truth.Truth.assertThat
import kotlin.math.roundToInt
import org.junit.Test

class GuideTimelineTest {

    @Test
    fun timeMarkerUsesTheSameScaleAsTheHeaderAndDisappearsBeyondEitherEdge() {
        val now = 30 * GuideClock.MINUTE_MILLIS
        assertThat(GuideStrip.nowOffset(now, 0, 4f, 1.5f, 30, 500)).isEqualTo(150)
        assertThat(GuideStrip.nowOffset(now, 0, 3f, 2f, 180, 500)).isEqualTo(0)
        assertThat(GuideStrip.nowOffset(now, 0, 4f, 2f, 241, 500)).isNull()
        assertThat(GuideStrip.nowOffset(now, 0, 4f, 2f, 0, 240)).isNull()
        assertThat(GuideStrip.nowOffset(0, now, 4f, 2f, 0, 500)).isNull()
        assertThat(GuideStrip.nowOffset(48 * now, 0, 4f, 2f, 0, 20000)).isNull()
    }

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

    private fun layout(starts: List<Int>, ends: List<Int>, density: Float = 1f, now: Int? = null, minuteDp: Float = 4f) =
        GuideStrip.layout(
            starts = starts.map(::at),
            ends = ends.map(::at),
            windowStartMillis = window,
            minuteDp = minuteDp,
            minBlockDp = GuideFit.minBlockDp(minuteDp),
            density = density,
            nowMillis = now?.let(::at) ?: Long.MIN_VALUE,
        )

    @Test
    fun layoutReadsTimesOncePerProgrammeEvenWithGapsAndClipping() {
        val times = listOf(-15 to 2, 2 to 40, 60 to 90)
        val starts = mutableListOf<Int>()
        val ends = mutableListOf<Int>()
        val blocks = GuideStrip.layout(
            count = times.size,
            windowStartMillis = window,
            minuteDp = 4f,
            minBlockDp = 72f,
            density = 1.5f,
            startAt = { index ->
                starts.add(index)
                at(times[index].first)
            },
            endAt = { index ->
                ends.add(index)
                at(times[index].second)
            },
        )
        assertThat(starts).containsExactly(0, 1, 2).inOrder()
        assertThat(ends).containsExactly(0, 1, 2).inOrder()
        assertThat(blocks).isEqualTo(layout(listOf(-15, 2, 60), listOf(2, 40, 90), 1.5f))
    }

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
    fun aProgrammeGivesBackWhatTheShortOneBeforeItBorrowed() {
        // Five minutes, and then no gap: the film is a little shorter, and what follows it is where its time is.
        assertThat(layout(listOf(0, 5, 95), listOf(5, 95, 125))).containsExactly(
            StripSlot.Block(0, 0, 72),
            StripSlot.Block(1, 72, 380),
            StripSlot.Block(2, 380, 500),
        ).inOrder()
    }

    @Test
    fun severalShortOnesInARowArePaidBackTogether() {
        val slots = layout(listOf(0, 5, 10, 15, 75), listOf(5, 10, 15, 75, 105)).filterIsInstance<StripSlot.Block>()
        assertThat(slots.map { it.widthPx }.take(3)).containsExactly(72, 72, 72)
        assertThat(slots[3].endPx).isEqualTo(75 * 4)
        assertThat(slots[4]).isEqualTo(StripSlot.Block(4, 300, 420))
    }

    @Test
    fun programmesThatOverlapDoNotPushTheRestOfTheDayAway() {
        assertThat(layout(listOf(0, 30, 90), listOf(35, 90, 120))).containsExactly(
            StripSlot.Block(0, 0, 140),
            StripSlot.Block(1, 140, 360),
            StripSlot.Block(2, 360, 480),
        ).inOrder()
    }

    @Test
    fun theTimeIsAlwaysWithinTheProgrammeThatIsOn() {
        // Every length there is, short ones above all, a minute at a time through the first two hours.
        val lengths = listOf(1, 3, 2, 30, 5, 5, 10, 60, 1, 15, 45, 120, 7, 240)
        val starts = lengths.runningFold(-20) { at, length -> at + length }.dropLast(1)
        val ends = starts.zip(lengths) { start, length -> start + length }
        for (minuteDp in listOf(2.4f, 2.75f, 4f, 5.5f)) for (now in 0 until 120) {
            val on = starts.indices.first { now in starts[it] until ends[it] }
            // The programmes that ended before the window are not in the row any more.
            val first = ends.indexOfFirst { it > 0 }
            val slots = layout(starts.drop(first), ends.drop(first), density = 2f, now = now, minuteDp = minuteDp)
            val block = slots.filterIsInstance<StripSlot.Block>()[on - first]
            val line = GuideStrip.nowOffset(at(now), window, minuteDp, 2f, 0, 100_000)!!
            // Just after one of a minute or two there is a hair between them: that one is widened to be seen at all.
            assertThat(line).isAtLeast(block.startPx - 6 * 2)
            assertThat(line).isLessThan(block.endPx)
        }
    }

    @Test
    fun theHighlightCanBeSeenOnAProgrammeOfAMinuteThatIsOver() {
        val slots = layout(listOf(0, 1), listOf(1, 60), now = 2).filterIsInstance<StripSlot.Block>()
        assertThat(slots.first().widthPx).isEqualTo(8)
        assertThat(slots.last().endPx).isEqualTo(240)
    }

    @Test
    fun moreHoursAcrossTheGridMakeTheShortestProgrammeNarrower() {
        assertThat(GuideFit.minBlockDp(4f)).isEqualTo(72f)
        assertThat(GuideFit.minBlockDp(6f)).isEqualTo(72f)
        assertThat(GuideFit.minBlockDp(3f)).isEqualTo(54f)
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

    // ---- Which blocks to compose -------------------------------------------------------------

    /** Twenty-four one-hour blocks, back to back: 240px each at density 1. */
    private val day: List<StripSlot> = layout((0 until 24).map { it * 60 }, (1..24).map { it * 60 })

    private fun List<StripSlot.Block>.indices() = map { it.index }

    @Test
    fun gapsDoNotChangeTheNeighboursKeptForFocusOrScrolling() {
        // Four programmes at 04, 06, 08 and 10, each half an hour long.
        val slots = layout(listOf(240, 360, 480, 600), listOf(270, 390, 510, 630))
        val between = StripSpan(1_600, 1_860)
        val after = StripSpan(2_600, 3_000)
        assertThat(GuideStrip.toCompose(slots, between).indices()).containsExactly(1, 2).inOrder()
        assertThat(GuideStrip.toCompose(slots, after).indices()).containsExactly(3)
        assertThat(GuideStrip.toCompose(slots, after, focusedIndex = 0).indices())
            .containsExactly(0, 1, 2, 3).inOrder()
        assertThat(GuideStrip.toCompose(emptyList(), between)).isEmpty()
    }

    @Test
    fun unknownSpanComposesEverything() {
        assertThat(GuideStrip.toCompose(day, null).indices()).isEqualTo((0 until 24).toList())
    }

    @Test
    fun overlappingBlocksPlusOneNeighbourEachSide() {
        // 600..1100 overlaps hours 2, 3 and 4 (480..1200); 1 and 5 are the neighbours.
        assertThat(GuideStrip.toCompose(day, StripSpan(600, 1100)).indices())
            .containsExactly(1, 2, 3, 4, 5).inOrder()
    }

    @Test
    fun focusedBlockOutsideTheScrollSpanKeepsItsNeighbours() {
        // The scroll still says hours 2..4 while focus has already run ahead to hour 9 (a held
        // RIGHT outrunning the scroll animation). The blocks around focus must be there so the
        // next RIGHT has somewhere to go.
        val keep = GuideStrip.keep(day, StripSpan(600, 1100), focusedIndex = 9)
        assertThat((0 until 24).filter(keep)).containsExactly(1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12).inOrder()
        assertThat(GuideStrip.FOCUS_NEIGHBOURS).isAtLeast(2)
    }

    @Test
    fun focusFarFromTheSpanKeepsTwoSeparateRuns() {
        assertThat(GuideStrip.toCompose(day, StripSpan(0, 500), focusedIndex = 20).indices())
            .containsExactly(0, 1, 2, 3, 17, 18, 19, 20, 21, 22, 23).inOrder()
    }

    @Test
    fun focusOnTheLastBlockKeepsIt() {
        // Focus parked on the row's last programme while the scroll span sits far back.
        assertThat(GuideStrip.toCompose(day, StripSpan(0, 500), focusedIndex = 23).indices())
            .containsAtLeast(21, 22, 23).inOrder()
    }

    @Test
    fun noFocusMeansOnlyTheSpan() {
        val keep = GuideStrip.keep(day, StripSpan(600, 1100), focusedIndex = -1)
        assertThat((0 until 24).filter(keep)).containsExactly(1, 2, 3, 4, 5).inOrder()
    }

    @Test
    fun composedBlocksKeepTheirAbsoluteEdgesAndTheStripItsWidth() {
        for (density in listOf(1f, 1.33f, 1.8f)) {
            val slots = layout((0 until 60).map { it * 23 }, (0 until 60).map { it * 23 + 9 }, density)
            val all = slots.filterIsInstance<StripSlot.Block>().associateBy { it.index }
            // 60 of them go on for 23 hours, in a strip of 24.
            assertThat(slots.sumOf { it.widthPx }).isAtMost(GuideStrip.widthPx(4f, density))
            for (from in -500..9_000 step 113) {
                for (focus in listOf(-1, 0, 30, 59)) {
                    val shown = GuideStrip.toCompose(slots, StripSpan(from, from + 1_400), focus)
                    shown.forEach { assertThat(it).isEqualTo(all.getValue(it.index)) }
                    assertThat(shown.indices()).isInOrder()
                }
            }
        }
    }

    @Test
    fun spanAtTheStartKeepsTheFirstBlock() {
        assertThat(GuideStrip.toCompose(day, StripSpan(-200, 1200)).indices())
            .containsExactly(0, 1, 2, 3, 4, 5).inOrder()
    }

    @Test
    fun rowWhoseScheduleEndsBeforeTheSpanKeepsItsLastBlock() {
        assertThat(GuideStrip.toCompose(day.take(3), StripSpan(2_000, 3_400)).indices()).containsExactly(2)
    }

    @Test
    fun rowWhoseScheduleStartsAfterTheSpanKeepsItsFirstBlock() {
        val late = layout(listOf(600, 660), listOf(660, 720))
        assertThat(GuideStrip.toCompose(late, StripSpan(-200, 1200)).indices()).containsExactly(0)
    }

    /** Some guides have one entry for a whole year. Drawn at its full length, no screen could show it: the app would close. */
    @Test
    fun aProgrammeWithoutAnEndGoesNoFurtherThanTheWindow() {
        val aDay = 24 * 60
        val aYear = 365 * aDay
        assertThat(layout(listOf(0), listOf(aYear), density = 4f)).containsExactly(StripSlot.Block(0, 0, aDay * 16))
        assertThat(layout(listOf(0, 30, 60), listOf(30, aYear, 90))).containsExactly(
            StripSlot.Block(0, 0, 120), StripSlot.Block(1, 120, aDay * 4),
        ).inOrder()
        // One that begins in the last minutes has no more room than there is, and one after them has none.
        assertThat(layout(listOf(aDay - 5, aDay + 10), listOf(aDay + 30, aDay + 60))).containsExactly(
            StripSlot.Gap((aDay - 5) * 4), StripSlot.Block(0, (aDay - 5) * 4, aDay * 4),
        ).inOrder()
    }
}
