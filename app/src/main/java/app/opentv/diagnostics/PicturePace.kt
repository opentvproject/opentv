/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.diagnostics

/**
 * How evenly a stream's pictures reach the screen.
 *
 * A player says "playing" as long as it has something to play. Whether the picture moves is another matter: a
 * decoder that can't keep up, or a device that is too busy, lets it stand still for seconds without a word. So
 * this notes the moment of every picture. The playback thread tells it, the main thread asks.
 */
class PicturePace(private val clock: () -> Long = System::nanoTime) {

    /** The last few seconds: pictures in a second, the longest time one of them stood, and how long the last one has. */
    data class Lately(val perSecond: Float, val longestMillis: Long, val standingMillis: Long)

    private val shownAt = LongArray(MOST)
    private var shown = 0L
    private var begun = clock()

    /** A picture is on the screen from [at] on, in nanoseconds of the device's own clock. */
    @Synchronized
    fun shown(at: Long) {
        shownAt[(shown++ % MOST).toInt()] = at
    }

    /** Another stream, or this one after a pause: the time until its first picture is no fault. */
    @Synchronized
    fun startAfresh() {
        shown = 0
        begun = clock()
    }

    @Synchronized
    fun lately(): Lately {
        val now = clock()
        val last = if (shown == 0L) begun else shownAt[((shown - 1) % MOST).toInt()]
        // Pictures are handed over a little before their time, so the last one's may still be to come.
        val standing = (now - last).coerceAtLeast(0)
        var longest = standing
        var first = last
        var steps = 0
        for (number in shown - 2 downTo maxOf(0, shown - MOST)) {
            if (first < now - WINDOW_NANOS) break
            val at = shownAt[(number % MOST).toInt()]
            longest = maxOf(longest, first - at)
            first = at
            steps++
        }
        val until = if (standing > A_WHILE_NANOS) now else last
        return Lately(
            perSecond = if (until > first) steps * 1e9f / (until - first) else 0f,
            longestMillis = longest / 1_000_000,
            standingMillis = standing / 1_000_000,
        )
    }

    private companion object {
        /** Eight seconds of 120 pictures each. */
        const val MOST = 1_024
        const val WINDOW_NANOS = 8_000_000_000L
        /** Longer than any stream leaves between two pictures. */
        const val A_WHILE_NANOS = 500_000_000L
    }
}
