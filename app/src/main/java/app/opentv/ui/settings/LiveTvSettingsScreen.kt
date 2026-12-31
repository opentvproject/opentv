/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.ui.settings

import android.widget.Toast
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import app.opentv.BuildConfig
import app.opentv.R
import app.opentv.boot.StartOnBootReceiver
import app.opentv.core.AppSettings
import app.opentv.core.ServiceLocator
import app.opentv.core.isTelevisionDevice
import app.opentv.reminders.Reminders
import app.opentv.ui.OnOffSwitch
import app.opentv.ui.ScreenHeader
import app.opentv.ui.reminders.ReminderPermissions
import app.opentv.ui.rememberWayBack
import app.opentv.ui.reminders.rememberNotificationPermissionAsker
import java.text.DateFormat
import java.util.Date
import kotlinx.coroutines.launch

/**
 * Settings → Live TV: how changing channel feels, what the guide's preview waits for, whether the
 * TV opens on OpenTV, and reminders — their timing, the permissions they need and the list of the
 * ones waiting.
 */
@Composable
fun LiveTvSettingsScreen(onOpenRemoteButtons: () -> Unit, onOpenToolbar: () -> Unit, onBack: () -> Unit) {
    val context = LocalContext.current
    val graph = remember { ServiceLocator.get(context) }
    val settings = graph.settings
    val scope = rememberCoroutineScope()
    val zapDelay by settings.zapDelayMillis.collectAsState()
    val skipsDeadChannels by settings.skipsDeadChannels.collectAsState()
    val previewDelay by settings.previewDelayMillis.collectAsState()
    val previewVideo by settings.guidePreviewVideo.collectAsState()
    val liteMode by settings.liteMode.collectAsState()
    val startOnBoot by settings.startOnBoot.collectAsState()
    val leadMinutes by settings.reminderLeadMinutes.collectAsState()
    val reminders by graph.reminderRepository.observeAll().collectAsState(initial = emptyList())
    val isTelevision = remember { context.isTelevisionDevice() }
    val askNotifications = rememberNotificationPermissionAsker()

    // Permissions change in system settings, behind this screen: look again on every return.
    var resumes by remember { mutableIntStateOf(0) }
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_RESUME) resumes++ }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    val notificationsOk = remember(resumes) { ReminderPermissions.notificationsAllowed(context) }
    val exactOk = remember(resumes) { ReminderPermissions.exactAlarmsAllowed(context) }
    val bootOk = remember(resumes) { StartOnBootReceiver.canStartFromBackground(context) }

    Column(
        Modifier
            .fillMaxSize()
            .padding(horizontal = 32.dp, vertical = 24.dp),
    ) {
        ScreenHeader(stringResource(R.string.livetv_title)) {
            OutlinedButton(onClick = onBack) { Text(stringResource(R.string.common_done)) }
        }
        Spacer(Modifier.height(12.dp))
        Column(
            Modifier.verticalScroll(rememberScrollState()).widthIn(max = 760.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Section(stringResource(R.string.livetv_section_zapping)) {
                Text(stringResource(R.string.livetv_zap_delay_title), style = MaterialTheme.typography.titleMedium)
                Note(stringResource(R.string.livetv_zap_delay_note))
                ChoiceChips(
                    options = ZAP_DELAYS.map { it to delayLabel(it) },
                    selected = zapDelay,
                    onSelect = settings::setZapDelayMillis,
                )
                Spacer(Modifier.height(4.dp))
                ToggleLine(
                    title = stringResource(R.string.livetv_skip_dead_title),
                    subtitle = stringResource(R.string.livetv_skip_dead_note),
                    checked = skipsDeadChannels,
                    onToggle = settings::setSkipsDeadChannels,
                )
                Spacer(Modifier.height(4.dp))
                Note(stringResource(R.string.livetv_zap_keys_note))
                Spacer(Modifier.height(4.dp))
                Note(stringResource(R.string.buttons_entry_note))
                val back = rememberWayBack()
                OutlinedButton(onClick = { back.leave(); onOpenRemoteButtons() }, modifier = Modifier.focusRequester(back.focus)) {
                    Text(stringResource(R.string.buttons_title))
                }
            }

            Section(stringResource(R.string.live_toolbar_title)) {
                Note(stringResource(R.string.live_toolbar_note))
                val back = rememberWayBack()
                OutlinedButton(onClick = { back.leave(); onOpenToolbar() }, modifier = Modifier.focusRequester(back.focus)) {
                    Text(stringResource(R.string.common_edit))
                }
            }

            Section(stringResource(R.string.livetv_section_preview)) {
                if (liteMode) {
                    Note(stringResource(R.string.lite_mode_guide_note))
                } else {
                    ToggleLine(
                        title = stringResource(R.string.settings_live_preview_title),
                        subtitle = stringResource(R.string.livetv_preview_default_note),
                        checked = previewVideo,
                        onToggle = settings::setGuidePreviewVideo,
                    )
                    Text(stringResource(R.string.livetv_preview_delay_title), style = MaterialTheme.typography.titleMedium)
                    Note(stringResource(R.string.livetv_preview_delay_note))
                    ChoiceChips(
                        options = PREVIEW_DELAYS.map { it to delayLabel(it) },
                        selected = previewDelay,
                        onSelect = settings::setPreviewDelayMillis,
                    )
                }
            }

            if (isTelevision) {
                Section(stringResource(R.string.livetv_section_startup)) {
                    ToggleLine(
                        title = stringResource(R.string.livetv_boot_title),
                        subtitle = stringResource(R.string.livetv_boot_subtitle),
                        checked = startOnBoot,
                        onToggle = settings::setStartOnBoot,
                    )
                    if (startOnBoot && !bootOk) {
                        Note(
                            stringResource(
                                if (BuildConfig.PLAY_STORE) R.string.livetv_boot_blocked_play else R.string.livetv_boot_needs_overlay,
                            ),
                        )
                        if (!BuildConfig.PLAY_STORE) {
                            TextButton(onClick = {
                                if (!StartOnBootReceiver.openOverlaySettings(context)) {
                                    Toast.makeText(context, R.string.livetv_no_settings_page, Toast.LENGTH_LONG).show()
                                }
                            }) { Text(stringResource(R.string.livetv_boot_open_overlay)) }
                        }
                    }
                    Note(stringResource(R.string.livetv_boot_last_channel_note))
                }
            }

            Section(stringResource(R.string.livetv_section_reminders)) {
                Text(stringResource(R.string.livetv_lead_title), style = MaterialTheme.typography.titleMedium)
                Note(stringResource(R.string.livetv_lead_note))
                ChoiceChips(
                    options = LEAD_MINUTES.map {
                        it to if (it == 0) stringResource(R.string.livetv_lead_at_start)
                        else stringResource(R.string.livetv_lead_minutes, it)
                    },
                    selected = leadMinutes,
                    onSelect = { minutes ->
                        settings.setReminderLeadMinutes(minutes)
                        scope.launch { Reminders.rearmAll(context) }
                    },
                )
                if (!notificationsOk) {
                    PermissionLine(stringResource(R.string.livetv_notifications_off), stringResource(R.string.livetv_allow)) {
                        askNotifications()
                    }
                }
                if (!exactOk) {
                    PermissionLine(stringResource(R.string.livetv_exact_off), stringResource(R.string.livetv_allow)) {
                        if (!ReminderPermissions.openExactAlarmSettings(context)) {
                            Toast.makeText(context, R.string.livetv_no_settings_page, Toast.LENGTH_LONG).show()
                        }
                    }
                }
                val now = System.currentTimeMillis()
                val waiting = reminders.filter { !it.fired && it.endUtcMillis > now }
                Spacer(Modifier.height(4.dp))
                Text(stringResource(R.string.rec_upcoming_reminders), style = MaterialTheme.typography.titleMedium)
                if (waiting.isEmpty()) {
                    Note(stringResource(R.string.livetv_no_reminders))
                } else {
                    val format = remember { DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT) }
                    waiting.forEach { reminder ->
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(reminder.title, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Note(
                                    listOfNotNull(
                                        if (reminder.autoTune) stringResource(R.string.rec_reminder_autoswitch) else null,
                                        reminder.channelName,
                                        format.format(Date(reminder.startUtcMillis)),
                                    ).joinToString(" · "),
                                )
                            }
                            TextButton(onClick = { scope.launch { Reminders.cancel(context, reminder) } }) {
                                Text(stringResource(R.string.rec_cancel_reminder))
                            }
                        }
                    }
                }
            }
            Spacer(Modifier.height(24.dp))
        }
    }
}

/** Zap delays offered, in ms. 350 is the player's own long-standing default. */
private val ZAP_DELAYS = listOf(0, 150, AppSettings.DEFAULT_ZAP_DELAY_MILLIS, 700, 1_200)
private val PREVIEW_DELAYS = listOf(300, AppSettings.DEFAULT_PREVIEW_DELAY_MILLIS, 1_200, 2_000)
private val LEAD_MINUTES = listOf(0, 1, 2, 5, 10)

@Composable
private fun delayLabel(millis: Int): String = when {
    millis == 0 -> stringResource(R.string.livetv_delay_instant)
    millis < 1_000 -> stringResource(R.string.livetv_delay_ms, millis)
    else -> stringResource(R.string.livetv_delay_seconds, millis / 1000.0)
}

@Composable
private fun Section(title: String, content: @Composable () -> Unit) {
    Column {
        Text(title, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
        Spacer(Modifier.height(8.dp))
        Card {
            Column(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) { content() }
        }
    }
}

@Composable
private fun Note(text: String) {
    Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun ToggleLine(title: String, subtitle: String, checked: Boolean, onToggle: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().clickable { onToggle(!checked) }, verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Note(subtitle)
        }
        Spacer(Modifier.width(16.dp))
        OnOffSwitch(checked = checked, onCheckedChange = onToggle)
    }
}

@Composable
private fun PermissionLine(text: String, action: String, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error, modifier = Modifier.weight(1f))
        TextButton(onClick = onClick) { Text(action) }
    }
}
