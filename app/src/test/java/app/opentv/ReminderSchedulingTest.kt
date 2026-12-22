/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv

import android.app.AlarmManager
import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import app.opentv.core.ServiceLocator
import app.opentv.data.model.Channel
import app.opentv.data.model.Programme
import app.opentv.reminders.Reminders
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * Booking a reminder arms an alarm at the right moment, and re-arming (what a reboot, an app start
 * and a lead-time change all do) puts back exactly the alarms still owed.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33])
class ReminderSchedulingTest {

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val graph get() = ServiceLocator.get(context)
    private val alarms get() = shadowOf(context.getSystemService(Context.ALARM_SERVICE) as AlarmManager)
    private val minute = 60_000L

    private val channel = Channel(
        id = 7, sourceId = 1, streamId = "7", name = "One", categoryId = null, logoUrl = null,
        epgChannelId = "one", number = 1, streamUrl = "http://example.invalid/7",
    )

    private fun programme(startsIn: Long) = System.currentTimeMillis().let { now ->
        Programme(feedId = 1, epgChannelId = "one", startUtcMillis = now + startsIn, endUtcMillis = now + startsIn + 60 * minute, title = "Film")
    }

    @Before
    fun setUp() {
        ServiceLocator.resetForTests()
        graph.settings.setReminderLeadMinutes(0)
    }

    @After
    fun tearDown() {
        graph.settings.setReminderLeadMinutes(0)
        runBlocking { graph.reminderRepository.deleteEndedBefore(Long.MAX_VALUE) }
        ServiceLocator.resetForTests()
    }

    @Test
    fun `booking arms an alarm at the start, once per programme`() = runBlocking<Unit> {
        val p = programme(startsIn = 30 * minute)
        assertThat(Reminders.book(context, channel, p, autoTune = false)).isTrue()
        assertThat(Reminders.book(context, channel, p, autoTune = false)).isFalse()
        assertThat(alarms.scheduledAlarms).hasSize(1)
        assertThat(alarms.nextScheduledAlarm!!.triggerAtTime).isEqualTo(p.startUtcMillis)
    }

    @Test
    fun `a lead time arms earlier, and changing it re-arms what is waiting`() = runBlocking<Unit> {
        val p = programme(startsIn = 30 * minute)
        graph.settings.setReminderLeadMinutes(5)
        Reminders.book(context, channel, p, autoTune = false)
        assertThat(alarms.nextScheduledAlarm!!.triggerAtTime).isEqualTo(p.startUtcMillis - 5 * minute)

        graph.settings.setReminderLeadMinutes(10)
        Reminders.rearmAll(context)
        // The same PendingIntent: re-arming replaces the alarm rather than adding a second one.
        assertThat(alarms.scheduledAlarms).hasSize(1)
        assertThat(alarms.nextScheduledAlarm!!.triggerAtTime).isEqualTo(p.startUtcMillis - 10 * minute)
    }

    @Test
    fun `cancelling removes both the alarm and the reminder`() = runBlocking<Unit> {
        val p = programme(startsIn = 30 * minute)
        Reminders.book(context, channel, p, autoTune = true)
        val reminder = graph.reminderRepository.forProgramme(channel.id, p.startUtcMillis)!!
        Reminders.cancel(context, reminder)
        assertThat(alarms.scheduledAlarms).isEmpty()
        assertThat(graph.reminderRepository.forProgramme(channel.id, p.startUtcMillis)).isNull()
    }

    @Test
    fun `re-arming after a reboot skips fired reminders`() = runBlocking<Unit> {
        val first = programme(startsIn = 20 * minute)
        val second = programme(startsIn = 40 * minute)
        Reminders.book(context, channel, first, autoTune = false)
        Reminders.book(context, channel, second, autoTune = false)
        val fired = graph.reminderRepository.forProgramme(channel.id, first.startUtcMillis)!!
        graph.reminderRepository.markFired(fired.id)
        // A reboot loses every alarm.
        val am = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        alarms.scheduledAlarms.toList().forEach { am.cancel(it.operation) }
        assertThat(alarms.scheduledAlarms).isEmpty()

        Reminders.rearmAll(context)

        assertThat(alarms.scheduledAlarms.map { it.triggerAtTime }).containsExactly(second.startUtcMillis)
    }
}
