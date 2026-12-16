/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.ui.settings

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.opentv.R
import app.opentv.backup.BackupCodec
import app.opentv.backup.BackupException
import app.opentv.backup.BackupFile
import app.opentv.backup.BackupManager
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Settings → Back up & restore. The file goes wherever the viewer picks through the system's file
 * picker (a USB stick, Drive, Downloads), so OpenTV needs no storage permission for it.
 */
@Composable
fun BackupScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var includeCredentials by remember { mutableStateOf(false) }
    var confirmCredentials by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    var toRestore by remember { mutableStateOf<BackupFile?>(null) }
    var report by remember { mutableStateOf<BackupManager.RestoreReport?>(null) }

    val exportLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        busy = true
        scope.launch {
            message = runCatching { writeBackup(context, uri, includeCredentials) }
                .fold(
                    onSuccess = { context.getString(R.string.backup_saved) },
                    onFailure = { context.getString(R.string.backup_save_failed) },
                )
            busy = false
        }
    }
    val importLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            try {
                toRestore = readBackup(context, uri)
            } catch (e: BackupException) {
                message = context.getString(
                    if (e.reason == BackupException.Reason.TOO_NEW) R.string.backup_too_new else R.string.backup_not_a_backup,
                )
            } catch (e: Exception) {
                message = context.getString(R.string.backup_not_a_backup)
            }
        }
    }

    Column(Modifier.fillMaxSize().padding(horizontal = 32.dp, vertical = 24.dp)) {
        app.opentv.ui.ScreenHeader(stringResource(R.string.backup_title)) {
            OutlinedButton(onClick = onBack) { Text(stringResource(R.string.common_done)) }
        }
        Spacer(Modifier.height(12.dp))
        Column(
            Modifier.verticalScroll(rememberScrollState()).widthIn(max = 760.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Card {
                Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(stringResource(R.string.backup_export_title), style = MaterialTheme.typography.titleMedium)
                    Text(stringResource(R.string.backup_export_note), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Row(
                        Modifier.fillMaxWidth().clickable {
                            if (includeCredentials) includeCredentials = false else confirmCredentials = true
                        },
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Checkbox(checked = includeCredentials, onCheckedChange = null)
                        Spacer(Modifier.width(8.dp))
                        Text(stringResource(R.string.backup_include_logins), style = MaterialTheme.typography.bodyLarge)
                    }
                    if (includeCredentials) {
                        Text(stringResource(R.string.backup_logins_warning_short), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
                    }
                    Button(enabled = !busy, onClick = {
                        val stamp = SimpleDateFormat("yyyy-MM-dd", Locale.ROOT).format(Date())
                        exportLauncher.launch("opentv-backup-$stamp.json")
                    }) { Text(stringResource(R.string.backup_export_button)) }
                }
            }
            Card {
                Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(stringResource(R.string.backup_import_title), style = MaterialTheme.typography.titleMedium)
                    Text(stringResource(R.string.backup_import_note), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Button(enabled = !busy, onClick = { importLauncher.launch(arrayOf("application/json", "text/plain", "application/octet-stream")) }) {
                        Text(stringResource(R.string.backup_import_button))
                    }
                }
            }
            message?.let { Text(it, style = MaterialTheme.typography.bodyLarge) }
            if (busy) Text(stringResource(R.string.backup_working), style = MaterialTheme.typography.bodyMedium)
        }
    }

    if (confirmCredentials) {
        AlertDialog(
            onDismissRequest = { confirmCredentials = false },
            title = { Text(stringResource(R.string.backup_logins_warning_title)) },
            text = { Text(stringResource(R.string.backup_logins_warning)) },
            confirmButton = {
                TextButton(onClick = { includeCredentials = true; confirmCredentials = false }) {
                    Text(stringResource(R.string.backup_logins_include))
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmCredentials = false }) { Text(stringResource(R.string.common_cancel)) }
            },
        )
    }

    toRestore?.let { file ->
        AlertDialog(
            onDismissRequest = { toRestore = null },
            title = { Text(stringResource(R.string.backup_restore_confirm_title)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        stringResource(
                            R.string.backup_restore_summary,
                            SimpleDateFormat("d MMM yyyy, HH:mm", Locale.getDefault()).format(Date(file.createdAtMillis)),
                        ),
                    )
                    Text(pluralStringResource(R.plurals.backup_restore_providers, file.sources.size, file.sources.size))
                    Text(pluralStringResource(R.plurals.backup_restore_channels, file.channels.size, file.channels.size))
                    if (!file.includesCredentials && file.sources.isNotEmpty()) {
                        Text(stringResource(R.string.backup_restore_no_logins), color = MaterialTheme.colorScheme.error)
                    }
                    Text(stringResource(R.string.backup_restore_merge_note))
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    toRestore = null
                    busy = true
                    message = null
                    scope.launch {
                        val result = runCatching { BackupManager.from(context).restore(file) }
                        busy = false
                        result.onSuccess { report = it }
                            .onFailure { message = context.getString(R.string.backup_restore_failed) }
                    }
                }) { Text(stringResource(R.string.backup_restore_button)) }
            },
            dismissButton = {
                TextButton(onClick = { toRestore = null }) { Text(stringResource(R.string.common_cancel)) }
            },
        )
    }

    report?.let { r ->
        AlertDialog(
            onDismissRequest = {},
            title = { Text(stringResource(R.string.backup_restored_title)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(stringResource(R.string.backup_restored_summary, r.providersAdded, r.providersReused, r.channelChoicesApplied, r.remindersRestored))
                    if (r.providersNeedingLogin.isNotEmpty()) {
                        Text(
                            stringResource(R.string.backup_restored_need_login, r.providersNeedingLogin.joinToString(", ")),
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                    if (r.waiting > 0) Text(pluralStringResource(R.plurals.backup_restored_waiting, r.waiting, r.waiting))
                    Text(stringResource(R.string.backup_restored_restart))
                }
            },
            // Settings are read into memory at start-up; a restart is the honest way to pick them all up.
            confirmButton = { TextButton(onClick = { restartApp(context) }) { Text(stringResource(R.string.backup_restart)) } },
        )
    }
}

private suspend fun writeBackup(context: Context, uri: Uri, includeCredentials: Boolean) {
    val file = BackupManager.from(context).export(includeCredentials)
    val text = BackupCodec.encode(file)
    withContext(Dispatchers.IO) {
        context.contentResolver.openOutputStream(uri, "wt")!!.use { it.write(text.toByteArray(Charsets.UTF_8)) }
    }
}

/** A backup is a few hundred kilobytes; anything far larger is not one. */
private const val MAX_BACKUP_BYTES = 20L * 1024 * 1024

private suspend fun readBackup(context: Context, uri: Uri): BackupFile = withContext(Dispatchers.IO) {
    val bytes = context.contentResolver.openInputStream(uri)!!.use { input ->
        val buffer = java.io.ByteArrayOutputStream()
        val chunk = ByteArray(64 * 1024)
        while (true) {
            val n = input.read(chunk)
            if (n < 0) break
            buffer.write(chunk, 0, n)
            if (buffer.size() > MAX_BACKUP_BYTES) throw BackupException(BackupException.Reason.NOT_A_BACKUP)
        }
        buffer.toByteArray()
    }
    BackupCodec.decode(bytes.toString(Charsets.UTF_8))
}

private fun restartApp(context: Context) {
    val launch = context.packageManager.getLaunchIntentForPackage(context.packageName) ?: return
    context.startActivity(Intent.makeRestartActivityTask(launch.component))
    Runtime.getRuntime().exit(0)
}
