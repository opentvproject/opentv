/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.player

/**
 * For whatever copies a channel rather than plays it, and opens it again each time the connection ends:
 * when it may do so.
 *
 * @param otherwise how long to wait after so many connections in a row that brought nothing; null to give up.
 */
internal class Reopening(private val otherwise: (tries: Int) -> Long?) {
    private var short = 0

    /** How many connections in a row have brought nothing. */
    var failures = 0
        private set

    /**
     * How long to leave the provider alone after a connection that brought so many [bytes] in so many
     * [millis], or null to give up.
     *
     * Not at all if it lasted: some servers end every connection after half a minute. But others answer
     * with a clip that says why there is no channel, and would send it thousands of times an hour.
     */
    fun waitMillis(bytes: Long, millis: Long): Long? {
        val lasted = bytes > 0 && millis >= LASTING_MILLIS
        if (!lasted && bytes < PLENTY_BYTES) return failed()
        failures = 0
        short = if (lasted) 0 else short + 1
        return if (short <= 1) 0 else (SHORTEST_MILLIS shl (short - 2).coerceAtMost(10)).coerceAtMost(LONGEST_MILLIS)
    }

    /** The same after one that couldn't even be tried. */
    fun failed(): Long? = otherwise(++failures)

    private companion object {
        const val PLENTY_BYTES = 512 * 1024L
        const val LASTING_MILLIS = 10_000L
        const val SHORTEST_MILLIS = 500L
        const val LONGEST_MILLIS = 10_000L
    }
}
