/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.ui.channels

import androidx.compose.runtime.Immutable

/**
 * The guide's clock. Rows are handed the time to the minute, not to the millisecond: a value
 * that only changes once a minute lets Compose skip every row whose inputs did not change, so a
 * d-pad press redraws the two rows whose highlight moved instead of every row on screen.
 */
object GuideClock {
    const val MINUTE_MILLIS = 60_000L

    /** [millis] rounded down to the start of its minute. */
    fun minuteFloor(millis: Long): Long = millis - Math.floorMod(millis, MINUTE_MILLIS)

    /**
     * How long to wait so the next tick lands on the next minute boundary. Never zero, so a tick
     * that wakes exactly on the boundary waits a full minute rather than spinning.
     */
    fun millisUntilNextMinute(millis: Long): Long = MINUTE_MILLIS - Math.floorMod(millis, MINUTE_MILLIS)
}

/**
 * One piece of a guide row's programme strip, left to right: either empty space or a programme
 * block. Positions and widths are in dp along the strip, measured from the window's start.
 */
@Immutable
sealed interface StripSlot {
    val widthDp: Float

    /** Space with nothing to draw: a gap in the schedule, or blocks culled off screen. */
    @Immutable
    data class Gap(override val widthDp: Float) : StripSlot

    /** The programme at [index] in the row's list, drawn [widthDp] wide from [startDp]. */
    @Immutable
    data class Block(val index: Int, val startDp: Float, override val widthDp: Float) : StripSlot
}

/** The part of the strip worth composing, in dp from the window's start. */
@Immutable
data class StripSpan(val fromDp: Float, val toDp: Float)

/**
 * The arithmetic behind a guide row's programme strip, kept out of Compose so it can be tested.
 *
 * Every row composes into one shared horizontal scroll that spans the whole day, but only a few
 * hours of it are on screen. [cull] turns the blocks that are well off screen into plain spacers
 * of the same width, so the strip keeps its exact length (and the scroll its exact extent) while
 * composing a fraction of the blocks. That matters most when the guide scrolls down: each row
 * that comes into view is composed from scratch.
 */
object GuideStrip {

    /**
     * Lays out the programmes of one row. Starts and ends are parallel lists, start-ordered.
     *
     * A programme almost over (or a very short one) would otherwise be a sliver too thin to read
     * its name, so each block is floored at [minBlockDp] and the borrowed width is carried as
     * debt and repaid out of the following gaps; everything downstream stays aligned with the
     * time header instead of drifting right. A programme that started before the window is
     * drawn from the window's start.
     */
    fun layout(
        starts: List<Long>,
        ends: List<Long>,
        windowStartMillis: Long,
        minuteDp: Float,
        minBlockDp: Float,
    ): List<StripSlot> {
        val slots = ArrayList<StripSlot>(starts.size * 2)
        var cursor = windowStartMillis
        var x = 0f
        var debt = 0f
        for (i in starts.indices) {
            val start = starts[i].coerceAtLeast(windowStartMillis)
            val gap = widthDp(cursor, start, minuteDp)
            val repaid = minOf(debt, gap)
            debt -= repaid
            val spacer = gap - repaid
            if (spacer > 0f) {
                slots += StripSlot.Gap(spacer)
                x += spacer
            }
            val end = ends[i]
            val trueWidth = widthDp(start, end, minuteDp)
            val drawn = maxOf(trueWidth, minBlockDp)
            debt += drawn - trueWidth
            slots += StripSlot.Block(i, x, drawn)
            x += drawn
            cursor = end
        }
        return slots
    }

    /**
     * The span to compose for a scroll position. The position is rounded down to a step of a
     * quarter of the viewport, so the span — and with it every row — only changes every few
     * presses instead of on every pixel of scroll; a step of margin either side means blocks are
     * already there before they slide in. Returns null while the viewport is unknown, which means
     * "compose everything".
     */
    fun span(scrollPx: Int, viewportPx: Int, density: Float): StripSpan? {
        if (viewportPx <= 0 || density <= 0f) return null
        val step = viewportPx / 4f
        val snapped = (scrollPx / step).toInt() * step
        val from = snapped - step
        val to = snapped + viewportPx + 2 * step
        return StripSpan(from / density, to / density)
    }

    /**
     * [slots] with every block outside [span] folded into gaps, adjacent gaps merged. The block
     * just before the span and the one just after are always kept, so the d-pad always has a
     * neighbour to move to and the scroll can follow it, exactly as if every block were there.
     * The total width never changes.
     */
    fun cull(slots: List<StripSlot>, span: StripSpan?): List<StripSlot> {
        if (span == null) return slots
        val blocks = slots.filterIsInstance<StripSlot.Block>()
        val first = blocks.indexOfFirst { it.startDp + it.widthDp > span.fromDp }
        val last = blocks.indexOfLast { it.startDp < span.toDp }
        // Keep one extra block either side. When nothing overlaps (a row whose schedule ends
        // early, or starts late), keep the nearest block on each side of the span.
        val keepFrom = if (first < 0) blocks.size - 1 else maxOf(0, first - 1)
        val keepTo = if (last < 0) 0 else minOf(blocks.size - 1, last + 1)
        val out = ArrayList<StripSlot>(slots.size)
        var pending = 0f
        var blockIndex = -1
        for (slot in slots) {
            val keep = slot is StripSlot.Block && ++blockIndex in keepFrom..keepTo
            if (keep) {
                if (pending > 0f) out += StripSlot.Gap(pending)
                pending = 0f
                out += slot
            } else {
                pending += slot.widthDp
            }
        }
        if (pending > 0f) out += StripSlot.Gap(pending)
        return out
    }

    /** Minutes between two instants, as strip width. Never negative. */
    private fun widthDp(fromMillis: Long, toMillis: Long, minuteDp: Float): Float {
        val minutes = ((toMillis - fromMillis) / GuideClock.MINUTE_MILLIS).coerceAtLeast(0)
        return minutes * minuteDp
    }
}
