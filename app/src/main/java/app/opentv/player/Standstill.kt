/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.player

import kotlin.math.abs

/**
 * Notices when a film no longer gets anywhere.
 *
 * The player doesn't always say so. With a file that breaks off, it may open it again and again and play
 * what little there is each time, or count as playing while the picture stands still.
 */
internal class Standstill {
    // Nowhere near where any film begins.
    private var atMillis = -NEARBY_MILLIS
    private var sinceMillis = 0L

    /**
     * For how long the film has been at [positionMillis], give or take a second.
     *
     * @param meantToMove false while it stands there for a good reason: it is paused, or hasn't begun yet.
     */
    fun millis(positionMillis: Long, nowMillis: Long, meantToMove: Boolean): Long {
        if (!meantToMove || abs(positionMillis - atMillis) >= NEARBY_MILLIS) {
            atMillis = positionMillis
            sinceMillis = nowMillis
        }
        return nowMillis - sinceMillis
    }

    companion object {
        /** A connection that is only catching its breath, or being made again, is back sooner. */
        const val TOO_LONG_MILLIS = 30_000L

        private const val NEARBY_MILLIS = 1_000L
    }
}
