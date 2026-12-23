/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.player

/**
 * When the player opens a stream that broke off again by itself, and when that has been tried enough.
 *
 * A provider that restarts a channel, or a router that restarts itself, needs a minute or two, so a channel
 * that was on is given that long. The waits grow, because it may also be another device on an account that
 * allows only one: each reconnect cuts that one off, and one of the two has to give in.
 */
internal class Restarts {
    private var used = 0

    /** The viewer chose something, or asked to try again. */
    fun reset() {
        used = 0
    }

    /**
     * How long to wait before the next try, or null to leave it.
     *
     * @param playedMillis how long the connection that broke off had been playing. Every [FORGIVEN_PER_MILLIS]
     *   of it makes up for an earlier break, so a poor channel can go on breaking off all evening.
     * @param patient it was on, and is worth waiting for.
     */
    fun waitMillis(playedMillis: Long, patient: Boolean): Long? {
        used = (used - playedMillis / FORGIVEN_PER_MILLIS).coerceAtLeast(0).toInt()
        return (if (patient) PATIENT else BRIEF).getOrNull(used)?.also { used++ }
    }

    companion object {
        /** From here on a wait is long enough for the viewer to be told why. */
        const val NOTICEABLE_MILLIS = 3_000L

        /** The same waits for whoever counts the [tries] in a row themselves. */
        fun patientMillis(tries: Int): Long? = PATIENT.getOrNull(tries - 1)

        private const val FORGIVEN_PER_MILLIS = 10_000L
        private val PATIENT = longArrayOf(500, 2_000, 5_000, 10_000, 20_000, 30_000, 30_000, 30_000)
        private val BRIEF = longArrayOf(1_500, 1_500)
    }
}
