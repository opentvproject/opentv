/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.reminders

import android.content.Context
import app.opentv.core.ServiceLocator
import app.opentv.data.model.Channel
import app.opentv.data.model.Programme
import app.opentv.data.model.Reminder
import app.opentv.data.model.shownName
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Booking, cancelling and re-arming programme reminders: the one place the reminders table and
 * the alarms are kept in step, so the guide, guide search, settings and a restored backup all
 * book a reminder the same way.
 */
object Reminders {

    /** Books a reminder for a programme that has not started. False if one was already set. */
    suspend fun book(
        context: Context,
        channel: Channel,
        programme: Programme,
        autoTune: Boolean,
    ): Boolean {
        val graph = ServiceLocator.get(context)
        if (graph.reminderRepository.forProgramme(channel.id, programme.startUtcMillis) != null) return false
        val reminder = Reminder(
            channelId = channel.id,
            channelName = channel.shownName,
            logoUrl = channel.logoUrl,
            title = programme.title,
            startUtcMillis = programme.startUtcMillis,
            endUtcMillis = programme.endUtcMillis,
            autoTune = autoTune,
            createdAtMillis = System.currentTimeMillis(),
        )
        val id = graph.reminderRepository.insert(reminder)
        arm(context, reminder.copy(id = id))
        return true
    }

    suspend fun cancel(context: Context, reminder: Reminder) {
        ReminderScheduler.cancel(context, reminder.id)
        ServiceLocator.get(context).reminderRepository.delete(reminder.id)
    }

    /** Arms (or re-arms) one reminder's alarm for the current lead time. */
    fun arm(context: Context, reminder: Reminder, nowMillis: Long = System.currentTimeMillis()) {
        val lead = ServiceLocator.get(context).settings.reminderLeadMinutes.value
        val at = ReminderTiming.triggerAtMillis(reminder, lead, nowMillis) ?: return
        ReminderScheduler.set(context, reminder.id, at)
    }

    /**
     * Re-arms every waiting reminder. Alarms do not survive a reboot or a force-stop, and a new
     * lead time moves them all; arming the same alarm twice just replaces it.
     */
    suspend fun rearmAll(context: Context, nowMillis: Long = System.currentTimeMillis()) {
        val repo = ServiceLocator.get(context).reminderRepository
        ReminderTiming.toRearm(repo.upcoming(nowMillis), nowMillis).forEach { arm(context, it, nowMillis) }
    }
}

/**
 * Reminders due while OpenTV is on screen.
 *
 * A notification is the wrong tool when the viewer is already looking at the app: on a television
 * it appears as a small toast in a corner, if at all, and its "Watch now" needs the remote to reach
 * the notification shade. So while the app is in the foreground the alarm hands the reminder here
 * instead, and the app shows its own alert with a Switch button.
 */
object ReminderAlerts {

    /** Set by the activity as it starts and stops; read by the alarm receiver. */
    @Volatile var appInForeground: Boolean = false

    private val _due = MutableStateFlow<List<Reminder>>(emptyList())
    val due: StateFlow<List<Reminder>> = _due.asStateFlow()

    fun post(reminder: Reminder) {
        _due.value = _due.value.filterNot { it.id == reminder.id } + reminder
    }

    fun dismiss(id: Long) {
        _due.value = _due.value.filterNot { it.id == id }
    }
}
