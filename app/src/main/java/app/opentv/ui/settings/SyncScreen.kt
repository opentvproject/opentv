/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import app.opentv.R
import app.opentv.core.KeepScreenAwake
import app.opentv.sync.DeviceCopy
import app.opentv.sync.SharingDevice
import app.opentv.sync.SyncServer
import app.opentv.ui.ChoiceChip
import app.opentv.ui.OnOffSwitch
import app.opentv.ui.ScreenHeader
import app.opentv.ui.SyncViewModel
import app.opentv.ui.player.pinDigit

/**
 * Between two OpenTV devices on the same wifi, with no servers of ours: one shares behind a code, the
 * other receives. Either a copy of everything that is set up, or the watch history and favourites.
 *
 * [setUp] is for a device that has nothing yet and is to get everything from another one.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SyncScreen(
    onBack: () -> Unit,
    setUp: Boolean = false,
    viewModel: SyncViewModel = viewModel(),
) {
    var mode by rememberSaveable { mutableStateOf(if (setUp) Mode.RECEIVE else Mode.SHARE) }

    Column(
        Modifier
            .fillMaxSize()
            .padding(horizontal = 32.dp, vertical = 24.dp),
    ) {
        ScreenHeader(stringResource(if (setUp) R.string.copy_from_device else R.string.settings_sync_title)) {
            OutlinedButton(onClick = onBack) { Text(stringResource(if (setUp) R.string.common_back else R.string.common_done)) }
        }
        Spacer(Modifier.height(8.dp))
        Column(Modifier.verticalScroll(rememberScrollState())) {
            if (!setUp) {
                Text(
                    stringResource(R.string.sync_desc),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.widthIn(max = 720.dp),
                )
                Spacer(Modifier.height(16.dp))
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    ChoiceChip(mode == Mode.SHARE, { mode = Mode.SHARE }, stringResource(R.string.sync_share_from_here))
                    ChoiceChip(mode == Mode.RECEIVE, { mode = Mode.RECEIVE }, stringResource(R.string.sync_receive))
                    ChoiceChip(mode == Mode.NAS, { mode = Mode.NAS }, stringResource(R.string.sync_nas))
                }
            }
            Spacer(Modifier.height(20.dp))

            when (mode) {
                Mode.SHARE -> SharePane(viewModel)
                Mode.RECEIVE -> ReceivePane(viewModel)
                Mode.NAS -> NasPane(viewModel)
            }
        }
    }
}

private enum class Mode { SHARE, RECEIVE, NAS }

@Composable
private fun SharePane(viewModel: SyncViewModel) {
    val state by viewModel.serverState.collectAsState()
    val preparing by viewModel.preparing.collectAsState()
    Column(Modifier.widthIn(max = 720.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        (state as? SyncServer.State.Sharing)?.let { sharing ->
            Sharing(sharing.session, onStop = viewModel::stopSharing)
            return@Column
        }
        (state as? SyncServer.State.Failed)?.let {
            Text(stringResource(it.reason), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.titleMedium)
        }
        Offer(stringResource(R.string.copy_title), stringResource(R.string.copy_desc)) {
            Button(enabled = !preparing, onClick = viewModel::startCopying) {
                Text(stringResource(if (preparing) R.string.backup_working else R.string.copy_start))
            }
        }
        Offer(stringResource(R.string.sync_history_title), stringResource(R.string.sync_will_share)) {
            OutlinedButton(enabled = !preparing, onClick = viewModel::startSharing) { Text(stringResource(R.string.sync_start_sharing)) }
        }
    }
}

@Composable
private fun Offer(title: String, text: String, button: @Composable () -> Unit) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(20.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(8.dp))
            Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.height(16.dp))
            button()
        }
    }
}

@Composable
private fun Sharing(session: SyncServer.Session, onStop: () -> Unit) {
    KeepScreenAwake()
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(20.dp)) {
            Text(stringResource(R.string.sync_ready_to_share), style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(12.dp))
            Text(stringResource(if (session.everything) R.string.copy_on_other_device else R.string.sync_on_other_device))
            Spacer(Modifier.height(16.dp))
            // Read across a room, and typed in on another device.
            Text(
                session.code.chunked(if (session.everything) 4 else 3).joinToString("  "),
                style = MaterialTheme.typography.displaySmall,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.primary,
            )
            Spacer(Modifier.height(12.dp))
            Field(stringResource(R.string.sync_address), session.address)
            Spacer(Modifier.height(8.dp))
            Text(
                stringResource(R.string.sync_type_in_one_go, session.address, session.code),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(16.dp))
            OutlinedButton(onClick = onStop) { Text(stringResource(R.string.sync_stop_sharing)) }
        }
    }
}

@Composable
private fun ReceivePane(viewModel: SyncViewModel) {
    val state by viewModel.receiveState.collectAsState()
    val devices by viewModel.sharingDevices.collectAsState()
    var chosen by remember { mutableStateOf<SharingDevice?>(null) }
    // The address goes in by hand as well, for a wifi on which devices don't see each other.
    var byHand by rememberSaveable { mutableStateOf(false) }
    val connecting = state is SyncViewModel.ReceiveState.Connecting
    var cameBack by remember { mutableStateOf(false) }
    val list = remember { FocusRequester() }
    fun backToList() {
        chosen = null
        byHand = false
        cameBack = true
        viewModel.resetReceive()
    }

    DisposableEffect(Unit) {
        viewModel.lookForDevices()
        onDispose { viewModel.stopLooking() }
    }

    Card(Modifier.widthIn(max = 640.dp).fillMaxWidth()) {
        Column(Modifier.padding(20.dp)) {
            val device = chosen
            when {
                byHand -> TypeIn(
                    title = stringResource(R.string.sync_type_what_shows),
                    hint = "address:port#code",
                    rows = listOf("123", "456", "789", ".0:", "#⌫"),
                    enabled = !connecting,
                    complete = { false },
                    onEntry = { viewModel.receive(it.substringBefore('#'), it.substringAfter('#', "")) },
                    connect = { '#' in it },
                    state = state,
                    onBack = ::backToList,
                )

                device != null -> {
                    val digits = if (device.everything) DeviceCopy.CODE_DIGITS else HISTORY_CODE_DIGITS
                    TypeIn(
                        title = stringResource(R.string.receive_type_code, device.name),
                        hint = "—".repeat(digits),
                        rows = listOf("123", "456", "789", " 0⌫"),
                        enabled = !connecting,
                        complete = { it.length == digits },
                        onEntry = { viewModel.receive(device.address, it) },
                        connect = null,
                        state = state,
                        onBack = ::backToList,
                    )
                }

                else -> {
                    Text(stringResource(R.string.receive_choose), style = MaterialTheme.typography.titleMedium)
                    Spacer(Modifier.height(8.dp))
                    Text(
                        stringResource(R.string.receive_how),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(16.dp))
                    if (devices.isEmpty()) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                            Text(stringResource(R.string.receive_looking))
                        }
                    }
                    // The highlight was on something that has gone.
                    LaunchedEffect(Unit) { if (cameBack) runCatching { list.requestFocus() } }
                    devices.forEachIndexed { i, it ->
                        Button(
                            onClick = { chosen = it; viewModel.resetReceive() },
                            modifier = Modifier.fillMaxWidth().then(if (i == 0) Modifier.focusRequester(list) else Modifier),
                        ) {
                            val what = stringResource(if (it.everything) R.string.receive_all else R.string.sync_history_title)
                            Text("${it.name} · $what")
                        }
                        Spacer(Modifier.height(8.dp))
                    }
                    Spacer(Modifier.height(16.dp))
                    OutlinedButton(
                        onClick = { byHand = true; viewModel.resetReceive() },
                        modifier = if (devices.isEmpty()) Modifier.focusRequester(list) else Modifier,
                    ) { Text(stringResource(R.string.receive_by_hand)) }
                    (state as? SyncViewModel.ReceiveState.Done)?.let {
                        Spacer(Modifier.height(12.dp))
                        Text(stringResource(R.string.sync_synced_items, it.merged), color = MaterialTheme.colorScheme.primary)
                    }
                }
            }
        }
    }
}

/** The six digits of a shared watch history. */
private const val HISTORY_CODE_DIGITS = 6

/**
 * Typing with a remote or a finger. Goes off by itself once [complete] says so, or else with a button
 * that [connect] switches on.
 */
@Composable
private fun TypeIn(
    title: String,
    hint: String,
    rows: List<String>,
    enabled: Boolean,
    complete: (String) -> Boolean,
    onEntry: (String) -> Unit,
    connect: ((String) -> Boolean)?,
    state: SyncViewModel.ReceiveState,
    onBack: () -> Unit,
) {
    BackHandler(onBack = onBack)
    var entry by remember { mutableStateOf("") }
    val first = remember { FocusRequester() }
    // The button that led here has gone, and the highlight with it.
    LaunchedEffect(Unit) { runCatching { first.requestFocus() } }
    // A code that wasn't right is typed again from the start.
    LaunchedEffect(state) { if (state is SyncViewModel.ReceiveState.Failed && connect == null) entry = "" }

    fun type(c: Char) {
        if (!enabled || entry.length >= MAX_ENTRY || complete(entry)) return
        entry += c
        if (complete(entry)) onEntry(entry)
    }

    Column(
        Modifier.onPreviewKeyEvent { e ->
            // A remote's own number keys.
            val digit = pinDigit(e.key) ?: return@onPreviewKeyEvent false
            if (e.type == KeyEventType.KeyDown) type(digit)
            true
        },
    ) {
        Text(title, style = MaterialTheme.typography.titleMedium)
        Spacer(Modifier.height(8.dp))
        Text(
            entry.ifEmpty { hint },
            style = MaterialTheme.typography.headlineSmall,
            color = if (entry.isEmpty()) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.primary,
        )
        Spacer(Modifier.height(16.dp))
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            for (row in rows) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (c in row) {
                        if (c == ' ') Spacer(Modifier.size(KEY_SIZE))
                        else NumKey(c.toString(), if (c == '1') Modifier.focusRequester(first) else Modifier) {
                            if (c == '⌫') entry = entry.dropLast(1) else type(c)
                        }
                    }
                }
            }
        }
        Spacer(Modifier.height(16.dp))
        when (state) {
            is SyncViewModel.ReceiveState.Connecting -> Text(stringResource(R.string.sync_connecting))
            is SyncViewModel.ReceiveState.Done ->
                Text(stringResource(R.string.sync_synced_items, state.merged), color = MaterialTheme.colorScheme.primary)
            is SyncViewModel.ReceiveState.Failed -> Text(stringResource(state.reason), color = MaterialTheme.colorScheme.error)
            SyncViewModel.ReceiveState.Idle -> Unit
        }
        if (state != SyncViewModel.ReceiveState.Idle) Spacer(Modifier.height(16.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            if (connect != null) {
                Button(enabled = enabled && connect(entry), onClick = { onEntry(entry) }) { Text(stringResource(R.string.sync_connect)) }
            }
            OutlinedButton(onClick = onBack) { Text(stringResource(R.string.common_back)) }
        }
    }
}

private const val MAX_ENTRY = 40
private val KEY_SIZE = 54.dp

/**
 * Free, server-less "cloud" sync through the user's own NAS: every device drops a small JSON file
 * into a shared folder on the NAS and reads the others'. No server, no account. Requires the
 * NAS to be set up under Recording settings first.
 */
@Composable
private fun NasPane(viewModel: SyncViewModel) {
    val nasState by viewModel.nasState.collectAsState()
    val autoSync by viewModel.nasAutoSync.collectAsState()
    val configured = viewModel.hasNas

    Card {
        Column(Modifier.padding(20.dp).widthIn(max = 640.dp)) {
            Text(stringResource(R.string.sync_nas_title), style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(8.dp))
            Text(
                stringResource(R.string.sync_nas_desc),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(16.dp))

            if (!configured) {
                Text(
                    stringResource(R.string.sync_nas_needs_setup),
                    color = MaterialTheme.colorScheme.error,
                )
            } else {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Button(
                        enabled = nasState !is SyncViewModel.NasState.Syncing,
                        onClick = { viewModel.syncNas() },
                    ) { Text(stringResource(R.string.sync_nas_sync_now)) }

                    when (val s = nasState) {
                        is SyncViewModel.NasState.Syncing ->
                            Text(stringResource(R.string.sync_nas_syncing))
                        is SyncViewModel.NasState.Done ->
                            Text(s.message, color = MaterialTheme.colorScheme.primary)
                        is SyncViewModel.NasState.Failed ->
                            Text(s.message, color = MaterialTheme.colorScheme.error)
                        else -> Unit
                    }
                }
            }

            Spacer(Modifier.height(20.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    stringResource(R.string.sync_nas_auto),
                    style = MaterialTheme.typography.titleSmall,
                    modifier = Modifier.weight(1f),
                )
                OnOffSwitch(checked = autoSync, onCheckedChange = { viewModel.setNasAutoSync(it) })
            }
        }
    }
}

@Composable
private fun Field(label: String, value: String) {
    Row {
        Text("$label:  ", fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.titleMedium)
        Text(value, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
    }
}

@Composable
private fun NumKey(label: String, modifier: Modifier = Modifier, onClick: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    val bg = if (focused) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceVariant
    val fg = if (focused) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface
    Box(
        modifier
            .size(KEY_SIZE)
            .onFocusChanged { focused = it.isFocused }
            .clip(RoundedCornerShape(8.dp))
            .background(bg)
            .then(
                if (focused) Modifier.border(2.dp, MaterialTheme.colorScheme.primary, RoundedCornerShape(8.dp))
                else Modifier,
            )
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold, color = fg)
    }
}
