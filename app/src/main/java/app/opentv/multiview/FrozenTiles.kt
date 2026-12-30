/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.multiview

/**
 * Tells when a device can't keep up with the pictures side by side (issue #207).
 *
 * One of them then stands still for seconds, although its stream is there and its player says it is playing. A
 * hiccup now and then is no reason to say anything. Asked once a second.
 */
class FrozenTiles {
    private val lately = ArrayDeque<Boolean>()

    /** Takes in how long each picture has been standing still, and says whether that is too much. */
    fun tooMuch(standingMillis: List<Long>): Boolean {
        lately.addLast(standingMillis.any { it >= STILL_MILLIS })
        if (lately.size > WINDOW_SECONDS) lately.removeFirst()
        return lately.count { it } >= MOST_SECONDS
    }

    private companion object {
        const val STILL_MILLIS = 2_000L
        const val WINDOW_SECONDS = 60
        const val MOST_SECONDS = 5
    }
}
