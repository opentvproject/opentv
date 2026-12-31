/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.ui.onboarding

import android.content.ActivityNotFoundException
import android.net.Uri
import android.text.format.DateUtils
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.opentv.R
import app.opentv.data.repo.PlaylistFiles
import java.io.File
import kotlinx.coroutines.launch

/**
 * Chooses a playlist that lies on the device, and hands on its address (#254): from those in OpenTV's own
 * folder, if there are any, and from everywhere else with the system's file picker, if the device has one.
 */
@Composable
internal fun PlaylistFileButton(onChosen: (String) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val files = remember { PlaylistFiles(context) }
    var found by remember { mutableStateOf<List<File>?>(null) }
    val button = remember { FocusRequester() }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { chosen ->
        scope.launch {
            if (chosen != null) {
                val address = files.addressOf(chosen)
                if (address != null) onChosen(address)
                else Toast.makeText(context, R.string.onboarding_playlist_unreadable, Toast.LENGTH_LONG).show()
            }
            // Where OpenTV had to start again behind the file picker, a remote has no highlight any more.
            runCatching { button.requestFocus() }
        }
    }
    fun browse(): Boolean = files.hasPicker() &&
        try {
            // File managers have their own ideas about what kind of file a playlist is.
            picker.launch(arrayOf("*/*"))
            true
        } catch (_: ActivityNotFoundException) { false }

    IconButton(
        onClick = {
            scope.launch {
                val here = files.list()
                if (here.isNotEmpty() || !browse()) found = here
            }
        },
        modifier = Modifier.focusRequester(button),
    ) {
        Icon(Icons.Filled.FolderOpen, contentDescription = stringResource(R.string.onboarding_playlist_choose))
    }

    found?.let { list ->
        val first = remember { FocusRequester() }
        AlertDialog(
            onDismissRequest = { found = null },
            title = { Text(stringResource(R.string.onboarding_playlist_choose)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        stringResource(R.string.onboarding_playlist_folder_note, remember { files.folder().path }),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (list.isEmpty()) {
                        Text(stringResource(R.string.onboarding_playlist_folder_empty), style = MaterialTheme.typography.bodyLarge)
                    } else {
                        LazyColumn(Modifier.heightIn(max = 320.dp)) {
                            itemsIndexed(list, key = { _, file -> file.path }) { index, file ->
                                TextButton(
                                    onClick = { found = null; onChosen(Uri.fromFile(file).toString()) },
                                    modifier = Modifier.fillMaxWidth().let { if (index == 0) it.focusRequester(first) else it },
                                ) {
                                    Column(Modifier.fillMaxWidth()) {
                                        Text(file.name, style = MaterialTheme.typography.bodyLarge)
                                        Text(
                                            DateUtils.formatDateTime(
                                                context, file.lastModified(),
                                                DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_YEAR or DateUtils.FORMAT_SHOW_TIME,
                                            ),
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                }
                            }
                        }
                        // On a TV the remote should land on a playlist, not on Cancel.
                        LaunchedEffect(list) { runCatching { first.requestFocus() } }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { found = null }) { Text(stringResource(R.string.common_cancel)) }
            },
            dismissButton = if (remember { files.hasPicker() }) {
                { TextButton(onClick = { found = null; browse() }) { Text(stringResource(R.string.onboarding_playlist_browse)) } }
            } else {
                null
            },
        )
    }
}
