/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.ui.settings

import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.Button
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.dp
import app.opentv.R
import app.opentv.recording.NfsClient
import app.opentv.recording.NfsConfig
import app.opentv.recording.NfsException
import app.opentv.ui.ChoiceChip
import app.opentv.ui.RemoteTextField
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Where the NAS is, which of its folders to use, and as whom. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun NfsSettings(config: NfsConfig, onChange: (NfsConfig) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var shared by remember { mutableStateOf<List<String>>(emptyList()) }
    var busy by remember { mutableStateOf(false) }
    var good by remember { mutableStateOf<String?>(null) }
    var bad by remember { mutableStateOf<String?>(null) }

    // The buttons stay as they are meanwhile: a remote's highlight would leave one that is switched off.
    fun ask(question: () -> String?) {
        if (busy) return
        busy = true
        good = null
        bad = null
        scope.launch {
            withContext(Dispatchers.IO) { runCatching(question) }
                .onSuccess { good = it }
                .onFailure { bad = it.said(context) }
            busy = false
        }
    }

    // A remote's arrow keys jump from one wide box to the next, past the small button between them.
    val find = remember { FocusRequester() }
    val canFind = config.host.isNotBlank()
    val toFind = if (canFind) find else FocusRequester.Default

    Column {
        Box(R.string.recset_field_server, config.host, "192.168.1.10") { onChange(config.copy(host = it).tidied()) }
        Box(
            R.string.recset_field_export, config.export, "/volume1/video",
            Modifier.focusProperties { if (shared.isEmpty()) down = toFind },
        ) { onChange(config.copy(export = it)) }
        if (shared.isNotEmpty()) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (it in shared) ChoiceChip(config.export == it, { onChange(config.copy(export = it)) }, it)
            }
        }
        OutlinedButton(
            modifier = Modifier.focusRequester(find),
            enabled = canFind,
            onClick = {
                ask {
                    shared = NfsClient.exports(config.host)
                    if (shared.isEmpty()) context.getString(R.string.recset_nfs_none) else null
                }
            },
        ) { Text(stringResource(R.string.recset_nfs_find)) }
        Spacer(Modifier.height(8.dp))
        Box(R.string.recset_field_folder, config.folder, "OpenTV", Modifier.focusProperties { up = toFind }) { onChange(config.copy(folder = it)) }
        Box(R.string.recset_field_ids, config.ids, "1000:1000") { onChange(config.copy(ids = it)) }
        Text(
            stringResource(R.string.recset_nfs_hint),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        Spacer(Modifier.height(12.dp))
        Button(
            enabled = config.isConfigured,
            onClick = {
                ask {
                    NfsClient.test(config)
                    context.getString(R.string.recset_status_connected)
                }
            },
        ) { Text(stringResource(if (busy) R.string.recset_status_testing else R.string.recset_test_connection)) }
        (bad ?: good)?.let { Answer(it, failed = bad != null) }
    }
}

@Composable
private fun Box(label: Int, value: String, example: String, modifier: Modifier = Modifier, onChange: (String) -> Unit) {
    RemoteTextField(
        value = value,
        onValueChange = onChange,
        label = { Text(stringResource(label)) },
        placeholder = { Text(example, style = LocalTextStyle.current.copy(textDirection = TextDirection.Ltr)) },
        singleLine = true,
        modifier = modifier.fillMaxWidth(),
    )
}

private fun Throwable.said(context: Context): String =
    (this as? NfsException)?.say(context) ?: message ?: javaClass.simpleName
