/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.ui.settings

import android.content.ActivityNotFoundException
import android.content.Context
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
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
import androidx.compose.runtime.LaunchedEffect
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
import app.opentv.backup.BackupFallback
import app.opentv.backup.BackupManager
import app.opentv.backup.BackupStorage
import app.opentv.backup.NasBackups
import app.opentv.backup.SavedBackup
import app.opentv.backup.UsbVolume
import app.opentv.core.ServiceLocator
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Settings → Back up & restore. The file goes wherever the viewer picks through the system's file
 * picker (a USB stick, Drive, Downloads), so OpenTV needs no storage permission for it.
 *
 * Many TV boxes have no picker at all (#120). There a save goes to a folder OpenTV can write
 * without a permission (see [BackupStorage]) and says where, with Share where something can
 * receive it; restore lists the backups OpenTV can find in those folders.
 */
@Composable
fun BackupScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var includeCredentials by remember { mutableStateOf(false) }
    var confirmCredentials by remember { mutableStateOf(false) }
    val chooser = rememberBackupChooser()
    // One thing at a time on this page, and one line about it.
    var busy by chooser::busy
    var message by chooser::message
    val graph = remember { ServiceLocator.get(context) }
    val nas = remember { NasBackups(graph.settings) }
    // The names of the backups on the share, while one is being chosen; null otherwise.
    var onNas by remember { mutableStateOf<List<String>?>(null) }
    val storage = remember { BackupStorage(context) }
    // A picker-less save that just landed, with whether it holds logins.
    var savedHere by remember { mutableStateOf<Pair<SavedBackup, Boolean>?>(null) }
    // A picker-less save waiting for the viewer to pick this device or a USB stick.
    var chooseWhere by remember { mutableStateOf<Pair<String, List<UsbVolume>>?>(null) }

    LaunchedEffect(Unit) { withContext(Dispatchers.IO) { runCatching { storage.clearShareCopies() } } }

    fun saveOnNas() {
        message = null
        busy = true
        val withLogins = includeCredentials
        scope.launch {
            message = try {
                val text = BackupCodec.encode(BackupManager.from(context).export(withLogins))
                context.getString(R.string.backup_nas_saved, nas.save(text, graph.serverDevice.name, System.currentTimeMillis()))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                context.getString(R.string.sync_nas_failed)
            }
            busy = false
        }
    }

    fun showBackupsOnNas() {
        message = null
        busy = true
        scope.launch {
            try {
                onNas = nas.list()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                message = context.getString(R.string.sync_nas_failed)
            }
            busy = false
        }
    }

    fun saveWithoutPicker(name: String, usb: UsbVolume?) {
        busy = true
        message = null
        val withLogins = includeCredentials
        scope.launch {
            runCatching {
                val text = BackupCodec.encode(BackupManager.from(context).export(withLogins))
                storage.save(name, text.toByteArray(Charsets.UTF_8), usb)
            }.onSuccess { savedHere = it to withLogins }
                .onFailure { message = context.getString(R.string.backup_save_failed) }
            busy = false
        }
    }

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
                        val name = BackupFallback.fileName(System.currentTimeMillis())
                        // TV boxes without DocumentsUI answer with a stub that only says "No
                        // application can handle this action", so check for a real picker first.
                        val launched = storage.hasPicker(create = true) &&
                            try { exportLauncher.launch(name); true } catch (_: ActivityNotFoundException) { false }
                        if (!launched) {
                            val usb = storage.usbVolumes()
                            if (usb.isEmpty()) saveWithoutPicker(name, null) else chooseWhere = name to usb
                        }
                    }) { Text(stringResource(R.string.backup_export_button)) }
                    if (nas.isSetUp) {
                        OutlinedButton(enabled = !busy, onClick = ::saveOnNas) { Text(stringResource(R.string.backup_nas_save)) }
                    }
                }
            }
            Card {
                Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(stringResource(R.string.backup_import_title), style = MaterialTheme.typography.titleMedium)
                    Text(stringResource(R.string.backup_import_note), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Button(enabled = !busy, onClick = chooser::choose) {
                        Text(stringResource(R.string.backup_import_button))
                    }
                    if (nas.isSetUp) {
                        OutlinedButton(enabled = !busy, onClick = ::showBackupsOnNas) { Text(stringResource(R.string.backup_nas_choose)) }
                    }
                }
            }
            message?.let { Text(it, style = MaterialTheme.typography.bodyLarge) }
            if (busy) Text(stringResource(R.string.backup_working), style = MaterialTheme.typography.bodyMedium)
        }
    }

    chooseWhere?.let { (name, volumes) ->
        val usbDefault = stringResource(R.string.backup_usb_default_label)
        AlertDialog(
            onDismissRequest = { chooseWhere = null },
            title = { Text(stringResource(R.string.backup_fallback_where_title)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    volumes.forEach { volume ->
                        TextButton(onClick = { chooseWhere = null; saveWithoutPicker(name, volume) }, modifier = Modifier.fillMaxWidth()) {
                            Text(stringResource(R.string.backup_fallback_where_usb, volume.label ?: usbDefault), Modifier.fillMaxWidth())
                        }
                    }
                    TextButton(onClick = { chooseWhere = null; saveWithoutPicker(name, null) }, modifier = Modifier.fillMaxWidth()) {
                        Text(stringResource(R.string.backup_fallback_where_device), Modifier.fillMaxWidth())
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { chooseWhere = null }) { Text(stringResource(R.string.common_cancel)) }
            },
        )
    }

    savedHere?.let { (saved, withLogins) ->
        val canShare = remember(saved) { storage.canShare() }
        AlertDialog(
            onDismissRequest = { savedHere = null },
            title = { Text(stringResource(R.string.backup_fallback_saved_title)) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        when (saved.location) {
                            BackupFallback.Location.DOWNLOADS -> stringResource(R.string.backup_fallback_saved_downloads, saved.where)
                            BackupFallback.Location.APP_FOLDER -> stringResource(R.string.backup_fallback_saved_app_folder, saved.where)
                            BackupFallback.Location.PRIVATE -> stringResource(R.string.backup_fallback_saved_private)
                            BackupFallback.Location.USB -> stringResource(
                                R.string.backup_fallback_saved_usb,
                                remember(saved) {
                                    storage.usbVolumes().firstOrNull { saved.where.startsWith(it.dir.absolutePath) }?.label
                                } ?: stringResource(R.string.backup_usb_default_label),
                                context.packageName,
                                saved.where,
                            )
                        },
                    )
                    if (withLogins) {
                        Text(stringResource(R.string.backup_fallback_logins_note), color = MaterialTheme.colorScheme.error)
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { savedHere = null }) { Text(stringResource(R.string.common_done)) }
            },
            dismissButton = if (canShare) {
                {
                    TextButton(onClick = {
                        scope.launch {
                            val share = runCatching { storage.shareIntent(saved.uri, saved.name) }.getOrNull()
                            val started = share != null && runCatching { context.startActivity(share) }.isSuccess
                            if (!started) message = context.getString(R.string.backup_share_failed)
                        }
                    }) { Text(stringResource(R.string.backup_share)) }
                }
            } else {
                null
            },
        )
    }

    BackupChooserDialogs(chooser)

    onNas?.let { names ->
        val first = remember { FocusRequester() }
        AlertDialog(
            onDismissRequest = { onNas = null },
            title = { Text(stringResource(R.string.backup_fallback_list_title)) },
            text = {
                if (names.isEmpty()) {
                    Text(stringResource(R.string.backup_fallback_list_empty), style = MaterialTheme.typography.bodyLarge)
                } else {
                    LazyColumn(Modifier.heightIn(max = 320.dp)) {
                        itemsIndexed(names) { index, name ->
                            TextButton(
                                onClick = { onNas = null; chooser.read(R.string.sync_nas_failed) { nas.read(name) } },
                                modifier = Modifier.fillMaxWidth().let { if (index == 0) it.focusRequester(first) else it },
                            ) {
                                Text(name.removePrefix("opentv-backup-").removeSuffix(".json"), Modifier.fillMaxWidth())
                            }
                        }
                    }
                    LaunchedEffect(names) { runCatching { first.requestFocus() } }
                }
            },
            confirmButton = {
                TextButton(onClick = { onNas = null }) { Text(stringResource(R.string.common_cancel)) }
            },
        )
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
}

private suspend fun writeBackup(context: Context, uri: Uri, includeCredentials: Boolean) {
    val file = BackupManager.from(context).export(includeCredentials)
    val text = BackupCodec.encode(file)
    withContext(Dispatchers.IO) {
        context.contentResolver.openOutputStream(uri, "wt")!!.use { it.write(text.toByteArray(Charsets.UTF_8)) }
    }
}
