/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.recording

/** What a recording does while nothing arrives: how long it waits to connect again, and when it gives up. */
internal object ReconnectPolicy {
    private const val QUICK_TRIES = 5

    // Not quite two minutes in all, as long as the player waits for a channel that was on.
    private const val PATIENT_TRIES = 11
    private const val QUICK_WAIT_MILLIS = 1_500L
    private const val LONGEST_WAIT_MILLIS = 30_000L

    /**
     * How long to wait after [empty] connections in a row that brought nothing, or null to give up.
     *
     * A recording that [ends] by itself never gives up before then. The provider may be back in ten
     * minutes, and a tuner free again, and most of a match is better than none of it. One without an end
     * has to, or it would go on asking for a stream that is gone for good: within seconds if nothing ever
     * came, so that its user hears of it, but not so soon once it has [begun].
     */
    fun waitMillis(empty: Int, ends: Boolean, begun: Boolean): Long? = when {
        empty < QUICK_TRIES -> QUICK_WAIT_MILLIS
        ends || begun && empty < PATIENT_TRIES -> (QUICK_WAIT_MILLIS shl (empty - QUICK_TRIES + 1).coerceAtMost(5)).coerceAtMost(LONGEST_WAIT_MILLIS)
        else -> null
    }
}
