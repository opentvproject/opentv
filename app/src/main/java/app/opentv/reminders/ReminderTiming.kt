/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.reminders

import app.opentv.data.model.Reminder

/**
 * When a reminder rings, kept apart from AlarmManager so it can be tested.
 *
 * Two kinds of reminder want different moments:
 * - A plain reminder is a nudge: it rings [leadMinutes] early, so there is time to finish a cup of
 *   tea and find the remote.
 * - An auto-switch reminder changes the channel. Doing that five minutes early would cut off the
 *   end of whatever is on, so it always fires at the start, whatever the lead time.
 *
 * The lead time is read when the alarm is armed, not stored per reminder: changing it in settings
 * re-arms every waiting reminder ([Reminders.rearmAll]), so they all follow the one setting.
 */
object ReminderTiming {

    private const val MINUTE_MILLIS = 60_000L

    /**
     * The wall-clock time the alarm should fire, or null when there is nothing left to ring for
     * (already fired, or the programme has started). A moment already past but before the start —
     * a reminder booked four minutes ahead with a five-minute lead, or a box that was off when the
     * alarm was due — fires straight away rather than being lost.
     */
    fun triggerAtMillis(
        startUtcMillis: Long,
        autoTune: Boolean,
        leadMinutes: Int,
        nowMillis: Long,
        fired: Boolean = false,
    ): Long? {
        if (fired || startUtcMillis <= nowMillis) return null
        val lead = if (autoTune) 0L else leadMinutes.coerceAtLeast(0) * MINUTE_MILLIS
        return maxOf(startUtcMillis - lead, nowMillis)
    }

    fun triggerAtMillis(reminder: Reminder, leadMinutes: Int, nowMillis: Long): Long? =
        triggerAtMillis(reminder.startUtcMillis, reminder.autoTune, leadMinutes, nowMillis, reminder.fired)

    /** The reminders a reboot, an app start or a lead-time change has to arm again. */
    fun toRearm(reminders: List<Reminder>, nowMillis: Long): List<Reminder> =
        reminders.filter { !it.fired && it.startUtcMillis > nowMillis }

    /**
     * Whole minutes until the programme starts, as the alert should say it: 0 means "starting
     * now". A reminder that fires a few seconds late for a programme already under way is still
     * "starting now", never "-1 minutes".
     */
    fun minutesUntilStart(startUtcMillis: Long, nowMillis: Long): Int {
        val remaining = startUtcMillis - nowMillis
        if (remaining <= 30_000L) return 0
        return ((remaining + MINUTE_MILLIS - 1) / MINUTE_MILLIS).toInt()
    }

    /**
     * Whether an in-app alert for an auto-switch reminder should change the channel by itself
     * after its countdown: only once the programme has actually started. An auto-switch reminder
     * re-armed late, after the programme already ended, is never acted on.
     */
    fun shouldAutoSwitch(reminder: Reminder, nowMillis: Long): Boolean =
        reminder.autoTune && nowMillis >= reminder.startUtcMillis - 30_000L && nowMillis < reminder.endUtcMillis
}
