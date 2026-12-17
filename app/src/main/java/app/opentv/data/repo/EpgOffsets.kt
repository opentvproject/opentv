/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.data.repo

import app.opentv.data.model.Programme

/**
 * A viewer's correction for a guide that is out by a fixed amount.
 *
 * The usual cause is a guide published with the wrong zone on its times — a feed that writes
 * local time and labels it `+0000`, or a national guide reused for a channel that broadcasts an
 * hour later. The parser cannot know, so the viewer says "this channel's guide is an hour late"
 * and every programme read for that guide channel moves by that much.
 *
 * ## Why at read time, not at download
 *
 * Shifting rows as they are written would be cheaper per read, but it would bake the correction
 * into the database: changing it would need a re-download, and the unique index on
 * `(feedId, epgChannelId, startUtcMillis)` would stop matching the feed's own rows, so the next
 * sync would write a second copy of the day beside the shifted one. Shifting on the way out keeps
 * the stored guide exactly as published and makes a correction instant and reversible.
 *
 * Reads widen their time window by the largest correction in use, then shift and re-filter, so a
 * programme moved into the window is found and one moved out of it is dropped.
 */
object EpgOffsets {

    private const val MINUTE_MILLIS = 60_000L

    /** The correction for [epgChannelId], in milliseconds. */
    fun millisFor(offsets: Map<String, Int>, epgChannelId: String): Long =
        (offsets[epgChannelId] ?: 0) * MINUTE_MILLIS

    /** How far any read has to look beyond its window to catch every shifted programme. */
    fun maxSpreadMillis(offsets: Map<String, Int>): Long =
        (offsets.values.maxOfOrNull { kotlin.math.abs(it) } ?: 0) * MINUTE_MILLIS

    fun shift(programme: Programme, offsets: Map<String, Int>): Programme {
        val delta = millisFor(offsets, programme.epgChannelId)
        if (delta == 0L) return programme
        return programme.copy(
            startUtcMillis = programme.startUtcMillis + delta,
            endUtcMillis = programme.endUtcMillis + delta,
        )
    }

    fun shiftAll(programmes: List<Programme>, offsets: Map<String, Int>): List<Programme> =
        if (offsets.isEmpty()) programmes else programmes.map { shift(it, offsets) }

    /**
     * Shifts programmes read for a widened window and keeps only the ones that overlap the window
     * actually asked for — the same overlap test the database query uses.
     */
    fun shiftIntoWindow(
        programmes: List<Programme>,
        offsets: Map<String, Int>,
        fromUtcMillis: Long,
        toUtcMillis: Long,
    ): List<Programme> {
        if (offsets.isEmpty()) return programmes
        return programmes.asSequence()
            .map { shift(it, offsets) }
            .filter { it.endUtcMillis > fromUtcMillis && it.startUtcMillis < toUtcMillis }
            .sortedBy { it.startUtcMillis }
            .toList()
    }

    /**
     * The database "now" for one guide channel: what was on at `now - offset` by the published
     * times is what is on at `now` by the corrected ones.
     */
    fun publishedTimeFor(offsets: Map<String, Int>, epgChannelId: String, nowUtcMillis: Long): Long =
        nowUtcMillis - millisFor(offsets, epgChannelId)

    /** A human label for a correction: `+1 h`, `−30 min`, `+1 h 30 min`. Never for zero. */
    fun label(minutes: Int): String {
        if (minutes == 0) return "0"
        val sign = if (minutes > 0) "+" else "−"
        val abs = kotlin.math.abs(minutes)
        val h = abs / 60
        val m = abs % 60
        return buildString {
            append(sign)
            if (h > 0) append("$h h")
            if (h > 0 && m > 0) append(' ')
            if (m > 0) append("$m min")
        }
    }
}
