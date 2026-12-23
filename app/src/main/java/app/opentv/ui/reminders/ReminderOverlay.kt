/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.ui.reminders

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import app.opentv.R
import app.opentv.core.PlayRequests
import app.opentv.data.model.Reminder
import app.opentv.reminders.ReminderAlarmReceiver
import app.opentv.reminders.ReminderAlerts
import app.opentv.reminders.ReminderTiming
import coil3.compose.AsyncImage
import kotlinx.coroutines.delay

/**
 * The in-app alert for a reminder that goes off while OpenTV is on screen.
 *
 * A dialog rather than a corner banner: a dialog takes the remote's focus, so Switch is one press
 * of OK away whatever screen the viewer is on, and gives focus back where it was when it closes.
 * An auto-switch reminder counts down and switches by itself, which is what the viewer asked for
 * when they booked it; Stay cancels it.
 */
@Composable
fun ReminderOverlay() {
    val due by ReminderAlerts.due.collectAsState()
    val reminder = due.firstOrNull() ?: return
    ReminderAlertDialog(
        reminder = reminder,
        onSwitch = {
            ReminderAlerts.dismiss(reminder.id)
            PlayRequests.request(reminder.channelId)
        },
        onDismiss = { ReminderAlerts.dismiss(reminder.id) },
    )
}

@Composable
private fun ReminderAlertDialog(reminder: Reminder, onSwitch: () -> Unit, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val autoSwitch = remember(reminder.id) { ReminderTiming.shouldAutoSwitch(reminder, System.currentTimeMillis()) }
    var countdown by remember(reminder.id) { mutableIntStateOf(AUTO_SWITCH_SECONDS) }
    val switchFocus = remember { FocusRequester() }

    LaunchedEffect(reminder.id) {
        runCatching { switchFocus.requestFocus() }
        if (!autoSwitch) return@LaunchedEffect
        while (countdown > 0) {
            delay(1_000)
            countdown--
        }
        onSwitch()
    }

    Dialog(onDismissRequest = onDismiss) {
        Column(
            Modifier
                .fillMaxWidth()
                .widthIn(max = 520.dp)
                .clip(RoundedCornerShape(16.dp))
                .background(MaterialTheme.colorScheme.surface)
                .padding(20.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (reminder.logoUrl != null) {
                    AsyncImage(
                        model = reminder.logoUrl,
                        contentDescription = null,
                        modifier = Modifier.size(48.dp).clip(RoundedCornerShape(8.dp)),
                    )
                    Spacer(Modifier.width(14.dp))
                }
                Column(Modifier.weight(1f)) {
                    Text(
                        stringResource(R.string.reminder_alert_heading),
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.primary,
                    )
                    Text(
                        reminder.title,
                        style = MaterialTheme.typography.headlineSmall,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        ReminderAlarmReceiver.reminderLine(context, reminder, System.currentTimeMillis()),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            if (autoSwitch) {
                Spacer(Modifier.height(10.dp))
                Text(
                    stringResource(R.string.reminder_alert_switching_in, countdown),
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
            Spacer(Modifier.height(16.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Button(onClick = onSwitch, modifier = Modifier.focusRequester(switchFocus)) {
                    Text(stringResource(R.string.reminder_alert_switch))
                }
                OutlinedButton(onClick = onDismiss) {
                    Text(stringResource(if (autoSwitch) R.string.reminder_alert_stay else R.string.reminder_alert_dismiss))
                }
            }
        }
    }
}

/** Long enough to read the title and press Stay; short enough that the start is not missed. */
private const val AUTO_SWITCH_SECONDS = 10
