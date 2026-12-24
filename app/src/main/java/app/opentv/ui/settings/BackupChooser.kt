/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.ui.settings

import android.content.ActivityNotFoundException
import android.content.Context
import android.net.Uri
import android.text.format.Formatter
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.opentv.R
import app.opentv.backup.BackupCodec
import app.opentv.backup.BackupException
import app.opentv.backup.BackupFallback
import app.opentv.backup.BackupFile
import app.opentv.backup.BackupStorage
import app.opentv.backup.StoredBackup
import app.opentv.core.ServiceLocator
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Choosing a backup to put back, on whichever page that is offered: with the system's file picker, or on a TV
 * box that has none (#120) from a list of the backups OpenTV can find itself. The page shows
 * [BackupChooserDialogs]; whether to restore what was chosen is asked by [RestoreDialogs].
 */
@Stable
internal class BackupChooser(private val context: Context, private val scope: CoroutineScope) {
    private val restores = ServiceLocator.get(context).restores
    val storage = BackupStorage(context)
    lateinit var picker: ActivityResultLauncher<Array<String>>

    /** A backup is being read. */
    var busy by mutableStateOf(false)

    /** Why the one that was chosen is no good, or what became of one that was to be deleted. */
    var message by mutableStateOf<String?>(null)

    /** What the list that stands in for the picker has in it; null while it is closed. */
    var found by mutableStateOf<List<StoredBackup>?>(null)

    fun choose() {
        message = null
        val launched = storage.hasPicker(create = false) &&
            try {
                picker.launch(arrayOf("application/json", "text/plain", "application/octet-stream"))
                true
            } catch (_: ActivityNotFoundException) { false }
        if (!launched) scope.launch { list() }
    }

    private suspend fun list() {
        found = runCatching { storage.list() }.getOrDefault(emptyList())
    }

    fun read(uri: Uri) = read(R.string.backup_not_a_backup) { readBackup(context, uri) }

    /** Reads a backup and asks about it; the rest is up to [app.opentv.backup.Restores]. */
    fun read(unreadable: Int, read: suspend () -> BackupFile) {
        message = null
        busy = true
        scope.launch {
            try {
                restores.offer(read())
            } catch (e: BackupException) {
                message = context.getString(
                    if (e.reason == BackupException.Reason.TOO_NEW) R.string.backup_too_new else R.string.backup_not_a_backup,
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                message = context.getString(unreadable)
            }
            busy = false
        }
    }

    fun delete(backup: StoredBackup) {
        scope.launch {
            val deleted = storage.delete(backup)
            list()
            message = context.getString(if (deleted) R.string.backup_deleted else R.string.backup_delete_failed)
        }
    }
}

@Composable
internal fun rememberBackupChooser(): BackupChooser {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val chooser = remember { BackupChooser(context, scope) }
    chooser.picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> uri?.let(chooser::read) }
    return chooser
}

@Composable
internal fun BackupChooserDialogs(chooser: BackupChooser) {
    val context = LocalContext.current
    var toDelete by remember { mutableStateOf<StoredBackup?>(null) }

    chooser.found?.let { list ->
        val first = remember { FocusRequester() }
        AlertDialog(
            onDismissRequest = { chooser.found = null },
            title = { Text(stringResource(R.string.backup_fallback_list_title)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        stringResource(R.string.backup_fallback_list_note, remember { chooser.storage.dropFolderPath() }),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (list.isEmpty()) {
                        Text(stringResource(R.string.backup_fallback_list_empty), style = MaterialTheme.typography.bodyLarge)
                    } else {
                        val dateFormat = remember { SimpleDateFormat("d MMM yyyy, HH:mm", Locale.getDefault()) }
                        LazyColumn(Modifier.heightIn(max = 320.dp)) {
                            itemsIndexed(list, key = { _, b -> b.uri.toString() }) { index, backup ->
                                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                    TextButton(
                                        onClick = { chooser.found = null; chooser.read(backup.uri) },
                                        modifier = Modifier.weight(1f).let { if (index == 0) it.focusRequester(first) else it },
                                    ) {
                                        Column(Modifier.fillMaxWidth()) {
                                            Text(backup.name, style = MaterialTheme.typography.bodyLarge)
                                            // Two backups from the same day share a name; say which drive each is on.
                                            val where = if (backup.location == BackupFallback.Location.USB) {
                                                stringResource(R.string.backup_usb_default_label)
                                            } else {
                                                stringResource(R.string.backup_fallback_where_device)
                                            }
                                            Text(
                                                dateFormat.format(Date(backup.modifiedMillis)) + " · " +
                                                    Formatter.formatShortFileSize(context, backup.sizeBytes) + " · " + where,
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            )
                                        }
                                    }
                                    TextButton(onClick = { toDelete = backup }) { Text(stringResource(R.string.common_delete)) }
                                }
                            }
                        }
                        // On a TV the remote should land on the newest backup, not on Cancel.
                        LaunchedEffect(list) { runCatching { first.requestFocus() } }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { chooser.found = null }) { Text(stringResource(R.string.common_cancel)) }
            },
        )
    }

    toDelete?.let { backup ->
        AlertDialog(
            onDismissRequest = { toDelete = null },
            title = { Text(stringResource(R.string.common_delete)) },
            text = { Text(stringResource(R.string.backup_delete_confirm, backup.name)) },
            confirmButton = {
                TextButton(onClick = { toDelete = null; chooser.delete(backup) }) { Text(stringResource(R.string.common_delete)) }
            },
            dismissButton = {
                TextButton(onClick = { toDelete = null }) { Text(stringResource(R.string.common_cancel)) }
            },
        )
    }
}

/** With the channels of a very big playlist in it a backup has some ten megabytes; anything far larger is not one. */
private const val MAX_BACKUP_BYTES = 64L * 1024 * 1024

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
