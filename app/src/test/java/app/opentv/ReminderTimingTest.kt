/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv

import app.opentv.data.model.Reminder
import app.opentv.reminders.ReminderTiming
import com.google.common.truth.Truth.assertThat
import org.junit.Test

/**
 * When a reminder rings. A reminder that rings late is a missed programme; one that rings for a
 * programme already over is a nuisance; one that auto-switches early cuts off what is on.
 */
class ReminderTimingTest {

    private val minute = 60_000L
    private val now = 1_800_000_000_000L

    private fun reminder(
        id: Long,
        start: Long,
        autoTune: Boolean = false,
        fired: Boolean = false,
        end: Long = start + 60 * minute,
    ) = Reminder(
        id = id, channelId = 1, channelName = "One", title = "Show $id",
        startUtcMillis = start, endUtcMillis = end, autoTune = autoTune, fired = fired,
    )

    @Test
    fun `with no lead time a reminder rings at the start`() {
        assertThat(ReminderTiming.triggerAtMillis(now + 30 * minute, autoTune = false, leadMinutes = 0, nowMillis = now))
            .isEqualTo(now + 30 * minute)
    }

    @Test
    fun `a lead time rings that much earlier`() {
        assertThat(ReminderTiming.triggerAtMillis(now + 30 * minute, autoTune = false, leadMinutes = 5, nowMillis = now))
            .isEqualTo(now + 25 * minute)
    }

    @Test
    fun `an auto-switch always fires at the start whatever the lead time`() {
        assertThat(ReminderTiming.triggerAtMillis(now + 30 * minute, autoTune = true, leadMinutes = 10, nowMillis = now))
            .isEqualTo(now + 30 * minute)
    }

    @Test
    fun `a lead time already past but before the start rings straight away`() {
        assertThat(ReminderTiming.triggerAtMillis(now + 3 * minute, autoTune = false, leadMinutes = 5, nowMillis = now))
            .isEqualTo(now)
    }

    @Test
    fun `nothing is armed for a programme that has started or a reminder that has fired`() {
        assertThat(ReminderTiming.triggerAtMillis(now, autoTune = false, leadMinutes = 0, nowMillis = now)).isNull()
        assertThat(ReminderTiming.triggerAtMillis(now - minute, autoTune = true, leadMinutes = 0, nowMillis = now)).isNull()
        assertThat(ReminderTiming.triggerAtMillis(reminder(1, now + minute, fired = true), 0, now)).isNull()
    }

    @Test
    fun `a negative lead time is treated as none`() {
        assertThat(ReminderTiming.triggerAtMillis(now + 10 * minute, autoTune = false, leadMinutes = -5, nowMillis = now))
            .isEqualTo(now + 10 * minute)
    }

    @Test
    fun `after a reboot only waiting reminders are armed again`() {
        val waiting = reminder(1, now + 10 * minute)
        val fired = reminder(2, now + 10 * minute, fired = true)
        val started = reminder(3, now - minute)
        val later = reminder(4, now + 120 * minute, autoTune = true)
        assertThat(ReminderTiming.toRearm(listOf(waiting, fired, started, later), now).map { it.id })
            .containsExactly(1L, 4L).inOrder()
    }

    @Test
    fun `the alert says starting now within half a minute and rounds up otherwise`() {
        assertThat(ReminderTiming.minutesUntilStart(now + 20_000, now)).isEqualTo(0)
        assertThat(ReminderTiming.minutesUntilStart(now - minute, now)).isEqualTo(0)
        assertThat(ReminderTiming.minutesUntilStart(now + 4 * minute + 1, now)).isEqualTo(5)
        assertThat(ReminderTiming.minutesUntilStart(now + 5 * minute, now)).isEqualTo(5)
    }

    @Test
    fun `an in-app alert auto-switches only for an auto-switch reminder that is on now`() {
        assertThat(ReminderTiming.shouldAutoSwitch(reminder(1, now, autoTune = true), now)).isTrue()
        assertThat(ReminderTiming.shouldAutoSwitch(reminder(2, now, autoTune = false), now)).isFalse()
        // Re-armed so late the programme is over: do not jump to whatever is on now.
        assertThat(ReminderTiming.shouldAutoSwitch(reminder(3, now - 90 * minute, autoTune = true), now)).isFalse()
        // Rang early (should not happen for auto-switch, but a plain lead-time ring must not switch).
        assertThat(ReminderTiming.shouldAutoSwitch(reminder(4, now + 5 * minute, autoTune = true), now)).isFalse()
    }
}
