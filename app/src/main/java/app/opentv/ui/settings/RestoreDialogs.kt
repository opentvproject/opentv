/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.ui.settings

import android.content.Context
import android.content.Intent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.opentv.R
import app.opentv.backup.Restores
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** What [Restores] has to ask and to say. Shown over every page, because a restore doesn't belong to one. */
@Composable
fun RestoreDialogs(restores: Restores) {
    val context = LocalContext.current
    val state by restores.state.collectAsState()
    when (val now = state) {
        Restores.State.None -> Unit

        is Restores.State.Asking -> AlertDialog(
            onDismissRequest = restores::close,
            title = { Text(stringResource(if (now.copy) R.string.copy_confirm_title else R.string.backup_restore_confirm_title)) },
            text = {
                val file = now.file
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (!now.copy) {
                        Text(
                            stringResource(
                                R.string.backup_restore_summary,
                                SimpleDateFormat("d MMM yyyy, HH:mm", Locale.getDefault()).format(Date(file.createdAtMillis)),
                            ),
                        )
                    }
                    Text(pluralStringResource(R.plurals.backup_restore_providers, file.sources.size, file.sources.size))
                    Text(pluralStringResource(R.plurals.backup_restore_channels, file.channels.size, file.channels.size))
                    if (!file.includesCredentials && file.sources.isNotEmpty()) {
                        Text(stringResource(R.string.backup_restore_no_logins), color = MaterialTheme.colorScheme.error)
                    }
                    if (now.copy) Text(stringResource(R.string.copy_confirm_desc))
                    Text(stringResource(R.string.backup_restore_merge_note))
                }
            },
            confirmButton = {
                TextButton(onClick = restores::go) {
                    Text(stringResource(if (now.copy) R.string.copy_confirm_button else R.string.backup_restore_button))
                }
            },
            dismissButton = {
                TextButton(onClick = restores::close) { Text(stringResource(R.string.common_cancel)) }
            },
        )

        Restores.State.Running -> AlertDialog(
            // It can't be stopped half-way.
            onDismissRequest = {},
            title = {
                Row(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 3.dp)
                    Text(stringResource(R.string.backup_working))
                }
            },
            text = { Text(stringResource(R.string.backup_restore_merge_note)) },
            confirmButton = {},
        )

        is Restores.State.Done -> AlertDialog(
            onDismissRequest = {},
            title = { Text(stringResource(if (now.copy) R.string.copy_done_title else R.string.backup_restored_title)) },
            text = {
                val r = now.report
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(stringResource(R.string.backup_restored_summary, r.providersAdded, r.providersReused, r.channelChoicesApplied, r.remindersRestored))
                    if (r.providersNeedingLogin.isNotEmpty()) {
                        Text(
                            stringResource(R.string.backup_restored_need_login, r.providersNeedingLogin.joinToString(", ")),
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                    if (r.providersFromCopy.isNotEmpty()) {
                        Text(stringResource(R.string.backup_restored_from_copy, r.providersFromCopy.joinToString(", ")))
                    }
                    if (r.waiting > 0) Text(pluralStringResource(R.plurals.backup_restored_waiting, r.waiting, r.waiting))
                    Text(stringResource(R.string.backup_restored_restart))
                }
            },
            // Settings are read into memory at start-up; a restart is the honest way to pick them all up.
            confirmButton = { TextButton(onClick = { restartApp(context) }) { Text(stringResource(R.string.backup_restart)) } },
        )

        Restores.State.Failed -> AlertDialog(
            onDismissRequest = restores::close,
            text = { Text(stringResource(R.string.backup_restore_failed)) },
            confirmButton = { TextButton(onClick = restores::close) { Text(stringResource(R.string.common_done)) } },
        )
    }
}

private fun restartApp(context: Context) {
    val launch = context.packageManager.getLaunchIntentForPackage(context.packageName) ?: return
    context.startActivity(Intent.makeRestartActivityTask(launch.component))
    Runtime.getRuntime().exit(0)
}
