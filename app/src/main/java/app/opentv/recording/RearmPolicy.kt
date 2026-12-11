/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.recording

import app.opentv.data.model.Recording

/**
 * What to do with booked recordings when their alarms are set again — on every launch, and when
 * recording is switched back on — and with a Retry press. Kept free of Android and the database
 * so it can be tested on its own.
 *
 * The case it exists for: a booking whose whole slot went by while nothing could fire it (the
 * app was dead, or recording was switched off). Arming it would start a capture that opens a
 * file, finds the programme already over and fails with an empty file left behind. Such a
 * booking is closed as missed instead, and never reaches the capture service.
 */
internal object RearmPolicy {

    /** Bookings to arm, as (id, when), and bookings whose slot is already over. */
    data class Plan(val arm: List<Pair<Long, Long>>, val missed: List<Long>)

    /** A booking that is due fires this long after re-arming, rather than at an instant gone by. */
    const val DUE_DELAY_MILLIS = 1_000L

    fun plan(scheduled: List<Recording>, nowMillis: Long): Plan {
        val arm = mutableListOf<Pair<Long, Long>>()
        val missed = mutableListOf<Long>()
        for (rec in scheduled) {
            val end = rec.scheduledEndMillis
            if (end in 1..nowMillis) {
                missed += rec.id
                continue
            }
            val at = if (rec.scheduledStartMillis <= nowMillis) nowMillis + DUE_DELAY_MILLIS else rec.scheduledStartMillis
            arm += rec.id to at
        }
        return Plan(arm, missed)
    }

    /** What a Retry press does with a failed recording. */
    enum class Retry { REARM, START_NOW, NONE }

    /**
     * A booking still in the future is armed again; one whose slot is on now (or unbounded)
     * starts at once for what is left; one entirely in the past cannot be recovered. With
     * recording switched off nothing is started or armed.
     */
    fun retry(
        recordingEnabled: Boolean,
        startMillis: Long,
        endMillis: Long,
        nowMillis: Long,
        leadMillis: Long,
    ): Retry = when {
        !recordingEnabled -> Retry.NONE
        startMillis > nowMillis + leadMillis -> Retry.REARM
        endMillis == 0L || endMillis > nowMillis -> Retry.START_NOW
        else -> Retry.NONE
    }
}
