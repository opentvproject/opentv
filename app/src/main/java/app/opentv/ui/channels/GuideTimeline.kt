/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.ui.channels

import androidx.compose.runtime.Immutable
import java.text.DateFormat
import java.text.SimpleDateFormat
import java.time.Instant
import java.time.ZoneId
import java.util.Locale
import kotlin.math.roundToInt

/**
 * The guide's clock. Rows are handed a time that only changes once a minute, on the minute
 * boundary: an input that stays put between ticks lets Compose skip every row whose inputs did
 * not change, so a d-pad press redraws the two rows whose highlight moved instead of every row
 * on screen. The value itself is the real time at the tick, not a rounded one, so after a resume
 * the live highlight is right at once.
 */
object GuideClock {
    const val MINUTE_MILLIS = 60_000L

    /**
     * How long to wait so the next tick lands on the next minute boundary. Never zero, so a tick
     * that wakes exactly on the boundary waits a full minute rather than spinning.
     */
    fun millisUntilNextMinute(millis: Long): Long = MINUTE_MILLIS - Math.floorMod(millis, MINUTE_MILLIS)
}

/**
 * The days on the guide's time line. Past midnight, or a few days ahead, a time alone doesn't say which day it belongs
 * to, so every time that isn't today's has its date beside it (#233).
 */
object GuideDays {
    /** The local day [millis] falls on, as a number: it stays the same until midnight, and so does what is made of it. */
    fun dayOf(millis: Long, zone: ZoneId = ZoneId.systemDefault()): Long =
        Instant.ofEpochMilli(millis).atZone(zone).toLocalDate().toEpochDay()

    /**
     * A date as it is written in [locale], from the longest to the shortest: "Wed, 30 Dec", "Wed 30", "30/12". The
     * patterns are the system's. Should one have a letter in it that the formatter doesn't know, a plain one has to do.
     */
    fun forms(locale: Locale): List<DateFormat> =
        listOf("EEEdMMM" to "EEE d MMM", "EEEd" to "EEE d", "dM" to "d/M").map { (parts, plain) ->
            runCatching { SimpleDateFormat(android.text.format.DateFormat.getBestDateTimePattern(locale, parts), locale) }
                .getOrElse { SimpleDateFormat(plain, locale) }
        }
}

/**
 * One piece of a guide row's programme strip, left to right: either empty space or a programme
 * block. Sizes are whole pixels along the strip, measured from the window's start.
 */
@Immutable
sealed interface StripSlot {
    val widthPx: Int

    /** Space with nothing to draw: a gap in the schedule. */
    @Immutable
    data class Gap(override val widthPx: Int) : StripSlot

    /** The programme at [index] in the row's list, drawn from [startPx] to [endPx]. */
    @Immutable
    data class Block(val index: Int, val startPx: Int, val endPx: Int) : StripSlot {
        override val widthPx: Int get() = endPx - startPx
    }
}

/** The part of the strip worth composing, in pixels from the window's start. */
@Immutable
data class StripSpan(val fromPx: Int, val toPx: Int)

/**
 * The arithmetic behind a guide row's programme strip, kept out of Compose so it can be tested.
 *
 * Every row composes into one shared horizontal scroll that spans the whole day, but only a few
 * hours of it are on screen. [toCompose] leaves out the blocks that are well off screen; the
 * rest are placed at their absolute offsets in a strip of fixed width, so the strip keeps its
 * exact length (and the scroll its exact extent) while composing a fraction of the blocks. That matters most when the guide scrolls down: each row
 * that comes into view is composed from scratch.
 *
 * Everything is in whole pixels taken from rounded *absolute* positions. Rounding each piece's
 * width on its own would let the error add up along the row — at a fractional density (1.33, or
 * a 90 % guide size at 2×) blocks would drift off the time header.
 */
object GuideStrip {

    /** Position from the leading edge of the programme viewport, before RTL mirroring. */
    fun nowOffset(now: Long, start: Long, minuteDp: Float, density: Float, scroll: Int, width: Int): Int? {
        val elapsed = now - start
        if (elapsed !in 0 until WINDOW_HOURS * 60 * GuideClock.MINUTE_MILLIS) return null
        val offset = px(elapsed.toFloat() / GuideClock.MINUTE_MILLIS * minuteDp, density) - scroll
        return offset.takeIf { it in 0 until width }
    }

    /** Extra blocks kept either side of the visible span. */
    const val SPAN_NEIGHBOURS = 1

    /**
     * Blocks always kept either side of the focused one. The scroll trails focus while it
     * animates and a held RIGHT is not throttled, so the d-pad must find its next block from
     * focus, not from where the scroll happens to be.
     */
    const val FOCUS_NEIGHBOURS = 3

    /** [dp] from the window's start as an absolute pixel offset. */
    fun px(dp: Float, density: Float): Int = (dp * density).roundToInt()

    /** How much of the guide the grid scrolls through. */
    const val WINDOW_HOURS = 24

    /**
     * How wide the strip of every row is, whatever is on it. The rows share one scroll position, and each of them ends
     * it where its own strip ends: one with a shorter guide than the others would pull all of them back.
     */
    fun widthPx(minuteDp: Float, density: Float): Int = px(WINDOW_HOURS * 60 * minuteDp, density)

    /**
     * Lays out the programmes of one row. Starts and ends are parallel lists, start-ordered.
     *
     * A very short programme would otherwise be a sliver too thin to read its name, so each block
     * is at least [minBlockDp] wide. What follows it gives that width back, a gap or a programme
     * with some to spare: from there on everything is in line with the time header again, instead
     * of drifting right along the row.
     *
     * Those that have ended by [nowMillis] get no more than the time they took. They are to the
     * left of the one that is on, so that one is always where the time is now, and the line that
     * marks the time runs through it and not through the one before.
     *
     * A programme that started before the window is drawn from the window's start, and one that goes on after it up to
     * its end. Some guides have a single one for a whole year.
     */
    fun layout(
        starts: List<Long>,
        ends: List<Long>,
        windowStartMillis: Long,
        minuteDp: Float,
        minBlockDp: Float,
        density: Float,
        nowMillis: Long = Long.MIN_VALUE,
    ): List<StripSlot> = layout(
        starts.size, windowStartMillis, minuteDp, minBlockDp, density, nowMillis, { starts[it] }, { ends[it] },
    )

    /** Read the times directly from each programme instead of boxing two lists of timestamps. */
    internal inline fun layout(
        count: Int,
        windowStartMillis: Long,
        minuteDp: Float,
        minBlockDp: Float,
        density: Float,
        nowMillis: Long = Long.MIN_VALUE,
        startAt: (Int) -> Long,
        endAt: (Int) -> Long,
    ): List<StripSlot> {
        val slots = ArrayList<StripSlot>(count * 2)
        val widthPx = widthPx(minuteDp, density)
        var x = 0f
        var lastEndPx = 0
        for (i in 0 until count) {
            val end = endAt(i)
            val from = maxOf(x, widthDp(windowStartMillis, startAt(i), minuteDp))
            val least = if (end <= nowMillis) minOf(minBlockDp, ENDED_BLOCK_DP) else minBlockDp
            x = maxOf(widthDp(windowStartMillis, end, minuteDp), from + least)
            val startPx = px(from, density)
            val endPx = minOf(px(x, density), widthPx)
            if (startPx >= endPx) break
            if (startPx > lastEndPx) slots += StripSlot.Gap(startPx - lastEndPx)
            slots += StripSlot.Block(i, startPx, endPx)
            lastEndPx = endPx
        }
        return slots
    }

    /** Wide enough to see the highlight on it. Only a programme of a minute or two is ever widened to this. */
    private const val ENDED_BLOCK_DP = 8f

    /**
     * The span to compose for a scroll position. The position is rounded down to a step of a
     * quarter of the viewport, so the span — and with it every row — only changes every few
     * presses instead of on every pixel of scroll; a step of margin either side means blocks are
     * already there before they slide in. Returns null while the viewport is unknown, which means
     * "compose everything".
     */
    fun span(scrollPx: Int, viewportPx: Int): StripSpan? {
        if (viewportPx <= 0) return null
        val step = maxOf(1, viewportPx / 4)
        val snapped = scrollPx / step * step
        return StripSpan(snapped - step, snapped + viewportPx + 2 * step)
    }

    /**
     * Which block indices to compose: those overlapping [span] plus [SPAN_NEIGHBOURS] either
     * side, and [focusedIndex] (when a block in the row has focus) plus [FOCUS_NEIGHBOURS]
     * either side — wherever the scroll is. Null [span] keeps everything.
     */
    fun keep(slots: List<StripSlot>, span: StripSpan?, focusedIndex: Int = -1): (Int) -> Boolean {
        if (span == null) return { true }
        // Layout assigns each programme a consecutive index and leaves gaps unnumbered.
        // Walk the ends of the existing strip instead of copying out the entire schedule.
        val first = slots.firstOrNull { it is StripSlot.Block && it.endPx > span.fromPx } as? StripSlot.Block
        val last = slots.lastOrNull { it is StripSlot.Block && it.startPx < span.toPx } as? StripSlot.Block
        // Keep the nearest block when the schedule starts late or ends early.
        val from = if (first == null) last?.index ?: 0 else first.index - SPAN_NEIGHBOURS
        val to = if (last == null) 0 else last.index + SPAN_NEIGHBOURS
        val focusFrom = focusedIndex - FOCUS_NEIGHBOURS
        val focusTo = focusedIndex + FOCUS_NEIGHBOURS
        return { i -> i in from..to || (focusedIndex >= 0 && i in focusFrom..focusTo) }
    }

    /**
     * The blocks of [slots] worth composing, in order. Each keeps its own absolute
     * [StripSlot.Block.startPx], so leaving the others out never moves a kept block.
     */
    fun toCompose(slots: List<StripSlot>, span: StripSpan?, focusedIndex: Int = -1): List<StripSlot.Block> {
        val keep = keep(slots, span, focusedIndex)
        return buildList {
            for (slot in slots) {
                if (slot is StripSlot.Block && keep(slot.index)) add(slot)
            }
        }
    }

    /** Minutes between two instants, as strip width in dp. Never negative. */
    private fun widthDp(fromMillis: Long, toMillis: Long, minuteDp: Float): Float {
        val minutes = ((toMillis - fromMillis) / GuideClock.MINUTE_MILLIS).coerceAtLeast(0)
        return minutes * minuteDp
    }
}
