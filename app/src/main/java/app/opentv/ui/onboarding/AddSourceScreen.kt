/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.ui.onboarding

import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import app.opentv.data.antenna.Antenna
import app.opentv.ui.focusWhenReady
import app.opentv.ui.ChoiceChip
import app.opentv.ui.RemoteTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import app.opentv.R
import app.opentv.core.AppSettings
import app.opentv.data.model.Source
import app.opentv.data.model.SourceKind
import app.opentv.data.model.servers
import app.opentv.data.parser.ServerAddresses
import app.opentv.data.repo.SourceRepository
import app.opentv.ui.SourcesViewModel
import app.opentv.ui.channels.readClipboardText

/**
 * First-run setup.
 *
 * Two things this screen does that most IPTV players do not:
 *
 * 1. **Test before saving.** The user finds out the password is wrong here, with a sentence
 *    explaining what to change, rather than staring at an empty channel list later.
 * 2. **Says where the credentials go.** People are handing over their provider login. They
 *    are entitled to know it stays on the device, and to be told so without having to go
 *    looking for a privacy policy.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AddSourceScreen(
    viewModel: SourcesViewModel,
    onFinished: () -> Unit,
    editingSourceId: Long? = null,
    /** Get everything from another device instead, or from a backup. Null where something is set up already. */
    onCopy: (() -> Unit)? = null,
    onTunerSetup: (Boolean) -> Unit = {},
) {
    val context = LocalContext.current
    // The QR "set it up from your phone" flow only makes sense on a TV — it serves a setup page
    // FROM this device for a phone to fill in. On a phone that same screen shows a QR meant to be
    // scanned BY a phone, which is nonsensical and traps the user — so a non-TV device defaults
    // straight to the direct entry form. On a TV the QR is still offered first, because typing a
    // server address and password with a d-pad is the worst moment in every app of this kind.
    //
    // "A TV" is the mode the user picked, not the device's guess: the mode is asked on this
    // screen, and the pairing screen follows the answer rather than the hardware.
    val settings = remember { AppSettings.get(context) }
    val appMode by settings.appMode.collectAsState()
    val isTelevision = appMode == AppSettings.AppMode.TV
    // Editing an existing provider always uses the direct form (the fields are pre-filled, and there
    // is nothing to pair); only a fresh add on a TV offers the phone-pairing QR first.
    // Kept, like all that a playlist needs below: while its file is being chosen, a small device closes the app.
    var usePhone by rememberSaveable { mutableStateOf(isTelevision && editingSourceId == null) }
    // What the form opens on when the pairing screen is left for it.
    var startKind by remember { mutableStateOf(SourceKind.XTREAM) }
    // A server that couldn't be signed in to with what the phone sent, and why.
    var sent by remember { mutableStateOf<Source?>(null) }
    var sentError by remember { mutableStateOf<String?>(null) }
    // Changing the mode here moves the screen with it: picking "phone" leaves the pairing
    // screen for the direct form, picking "TV" goes back to the QR. Only on a change — the
    // "type it here" button must not bounce the viewer back into the pairing screen.
    var modeAtEntry by remember { mutableStateOf(appMode) }
    LaunchedEffect(appMode) {
        if (appMode != modeAtEntry) {
            modeAtEntry = appMode
            usePhone = appMode == AppSettings.AppMode.TV && editingSourceId == null
        }
    }

    var antenna by rememberSaveable { mutableStateOf(false) }
    var returning by rememberSaveable { mutableStateOf(false) }
    fun startTuner() {
        onTunerSetup(true)
        antenna = true
    }
    if (antenna) {
        app.opentv.ui.settings.AntennaScreen(onLiveTv = {
            onTunerSetup(false)
            onFinished()
        }) {
            onTunerSetup(false)
            returning = true
            antenna = false
        }
        return
    }
    if (usePhone) {
        PhonePairingScreen(
            // Even on a failed sync, leave the pairing screen: the source is already saved, so the
            // home screen shows either the guide (success) or a recoverable error (failure) rather
            // than stranding the user on an endless "Got it — connecting…" spinner.
            // A server of one's own isn't saved until it has let us in, so there the form takes over.
            onReceived = { draft ->
                var saved = false
                viewModel.saveAndSync(draft, adding = true, onSaved = { saved = true }) {
                    if (saved) {
                        onFinished()
                    } else {
                        sent = draft
                        sentError = viewModel.ui.value.syncMessage
                        startKind = draft.kind
                        usePhone = false
                    }
                }
            },
            onCancel = { usePhone = false },
            onOwnServer = {
                sent = null
                sentError = null
                startKind = SourceKind.PLEX
                usePhone = false
            },
            onCopy = onCopy,
        )
        return
    }

    val ui by viewModel.ui.collectAsState()

    // When editing, find the source being edited and pre-fill every field from it. Keyed on its id
    // so the fields seed once the list has loaded; a fresh add leaves everything blank.
    val existing = remember(editingSourceId, ui.sources) {
        editingSourceId?.let { id -> ui.sources.firstOrNull { it.id == id } }
    }
    // When the app starts again on this page, the list isn't there yet. Then what is kept waits for it as well.
    if (editingSourceId != null && existing == null) return

    var kind by rememberSaveable(existing?.id) { mutableStateOf(existing?.kind ?: startKind) }
    // The row a first attempt left behind when the provider couldn't be loaded, so that trying
    // again with a corrected password changes that one instead of adding another.
    var savedId by rememberSaveable { mutableLongStateOf(0L) }
    fun save(draft: Source) {
        val again = if (draft.id == 0L) draft.copy(id = savedId) else draft
        viewModel.saveAndSync(again, adding = editingSourceId == null, onSaved = { savedId = it }) { ok -> if (ok) onFinished() }
    }
    var name by rememberSaveable(existing?.id) { mutableStateOf(existing?.name ?: "") }
    var url by rememberSaveable(existing?.id) { mutableStateOf(existing?.servers?.joinToString(" ") ?: "") }
    var username by remember(existing?.id) { mutableStateOf(existing?.username ?: "") }
    var password by remember(existing?.id) { mutableStateOf(existing?.password ?: "") }
    var mac by remember(existing?.id) { mutableStateOf(existing?.macAddress ?: "") }
    var epgUrl by rememberSaveable(existing?.id) { mutableStateOf(existing?.epgUrl ?: "") }
    var showAdvanced by remember { mutableStateOf(false) }
    var userAgent by remember(existing?.id) { mutableStateOf(existing?.userAgent ?: Source.DEFAULT_USER_AGENT) }
    var timezone by remember(existing?.id) { mutableStateOf(existing?.timezone ?: "") }

    // Editing copies onto the existing row, so id, enabled state, live format and last-sync stamp
    // are preserved; a fresh add starts from a blank Source (id 0, so save() inserts).
    fun draft(): Source = (existing ?: Source(name = "", kind = kind, url = "")).copy(
        name = name,
        kind = kind,
        url = url,
        // They are all in the one field.
        otherUrls = null,
        username = username.takeIf { it.isNotBlank() },
        password = password.takeIf { it.isNotBlank() },
        macAddress = mac.takeIf { it.isNotBlank() },
        epgUrl = epgUrl.takeIf { it.isNotBlank() },
        userAgent = userAgent.ifBlank { Source.DEFAULT_USER_AGENT },
        timezone = timezone.takeIf { it.isNotBlank() },
    )

    val canSubmit = url.isNotBlank() && when (kind) {
        SourceKind.XTREAM -> username.isNotBlank() && password.isNotBlank()
        SourceKind.M3U -> true
        SourceKind.STALKER -> mac.isNotBlank()
        else -> true
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Column(Modifier.widthIn(max = 640.dp)) {
            Text(
                stringResource(
                    if (existing != null) R.string.settings_edit_provider_title
                    else R.string.onboarding_add_provider_title,
                ),
                style = MaterialTheme.typography.displaySmall,
            )
            Spacer(Modifier.height(8.dp))
            Text(
                stringResource(R.string.onboarding_add_provider_desc),
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            if (onCopy != null) {
                Spacer(Modifier.height(16.dp))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    OutlinedButton(onClick = onCopy) { Text(stringResource(R.string.copy_from_device)) }
                    RestoreBackupButton()
                }
            }

            Spacer(Modifier.height(24.dp))

            // The mode, asked once and up front — it decides how the whole app behaves, so it
            // is worth asking before anything is typed. Skipped when editing a provider: by
            // then the mode is already known.
            if (editingSourceId == null) {
                ModeSelector(
                    mode = appMode,
                    onSelect = { settings.setAppMode(it) },
                )
                Spacer(Modifier.height(20.dp))
            }

            // A server of one's own is another matter than a login from a provider, and changing
            // one into the other would leave nothing of it: each only while it's being added, or
            // to its own kind.
            if (existing?.kind?.isOwn != true) {
                KindChips(
                    title = stringResource(R.string.onboarding_kind_iptv),
                    kinds = listOf(
                        SourceKind.XTREAM to stringResource(R.string.onboarding_xtream_login),
                        SourceKind.M3U to stringResource(R.string.onboarding_m3u_url),
                        SourceKind.STALKER to stringResource(R.string.onboarding_stalker_portal),
                    ),
                    selected = kind,
                    takeFocus = isTelevision && existing == null && !returning,
                    onSelect = { kind = it },
                )
                if (editingSourceId == null) {
                    Spacer(Modifier.height(12.dp))
                    KindChips(
                        title = stringResource(R.string.onboarding_kind_own),
                        kinds = listOf(SourceKind.PLEX, SourceKind.JELLYFIN, SourceKind.EMBY, SourceKind.HDHOMERUN)
                            .map { it to it.productName },
                        selected = kind,
                        takeFocus = isTelevision && !returning,
                        onSelect = { kind = it },
                    ) {
                        if (isTelevision && remember { Antenna.possible(context) }) {
                            val antennaFocus = remember { FocusRequester() }
                            LaunchedEffect(Unit) {
                                if (returning) {
                                    antennaFocus.focusWhenReady()
                                    returning = false
                                }
                            }
                            ChoiceChip(
                                selected = false,
                                onClick = {
                                    startKind = kind
                                    startTuner()
                                },
                                label = stringResource(R.string.antenna_title) + " · DVB / USB",
                                modifier = Modifier.focusRequester(antennaFocus),
                            )
                        }
                    }
                }
                Spacer(Modifier.height(20.dp))
            }

            if (kind.isOwn) {
                sentError?.takeIf { sent?.kind == kind }?.let { error ->
                    Card(Modifier.fillMaxWidth()) {
                        Text(
                            error,
                            Modifier.padding(16.dp),
                            color = MaterialTheme.colorScheme.error,
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    }
                    Spacer(Modifier.height(16.dp))
                }
                OwnServerForm(
                    kind = kind,
                    existing = existing,
                    sent = sent?.takeIf { it.kind == kind },
                    isTelevision = isTelevision,
                    saving = ui.syncing,
                    failed = ui.saveFailed,
                    message = ui.syncMessage,
                    onSave = ::save,
                )
                return@Column
            }

            RemoteTextField(
                value = name,
                onValueChange = { name = it },
                label = { Text(stringResource(R.string.epg_name_optional)) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(12.dp))

            RemoteTextField(
                value = url,
                onValueChange = { url = if (kind == SourceKind.XTREAM) ServerAddresses.oneLine(it) else it },
                label = {
                    Text(
                        when (kind) {
                            SourceKind.XTREAM -> stringResource(R.string.onboarding_server_address)
                            SourceKind.M3U -> stringResource(R.string.onboarding_playlist_url)
                            SourceKind.STALKER -> stringResource(R.string.onboarding_portal_url)
                            else -> stringResource(R.string.onboarding_server_address)
                        },
                    )
                },
                supportingText = {
                    Text(
                        when (kind) {
                            SourceKind.XTREAM ->
                                stringResource(R.string.onboarding_server_help) + "\n" + stringResource(R.string.onboarding_servers_help)
                            SourceKind.M3U ->
                                if (SourceRepository.isChosen(url)) SourceRepository.fileName(url)
                                else stringResource(R.string.onboarding_playlist_help)
                            SourceKind.STALKER -> stringResource(R.string.onboarding_portal_help)
                            else -> ""
                        },
                    )
                },
                trailingIcon = {
                    Row {
                        if (kind == SourceKind.M3U) PlaylistFileButton { url = it }
                        PasteButton { url = if (kind == SourceKind.XTREAM) ServerAddresses.joined(url, it) else url + it }
                    }
                },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                modifier = Modifier.fillMaxWidth(),
            )

            if (kind == SourceKind.XTREAM) {
                Spacer(Modifier.height(12.dp))
                RemoteTextField(
                    value = username,
                    onValueChange = { username = it },
                    label = { Text(stringResource(R.string.recset_field_username)) },
                    trailingIcon = { PasteButton { username += it } },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(12.dp))
                RemoteTextField(
                    value = password,
                    onValueChange = { password = it },
                    label = { Text(stringResource(R.string.recset_field_password)) },
                    trailingIcon = { PasteButton { password += it } },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    modifier = Modifier.fillMaxWidth(),
                )
            }

            if (kind == SourceKind.STALKER) {
                Spacer(Modifier.height(12.dp))
                RemoteTextField(
                    value = mac,
                    onValueChange = { mac = it },
                    label = { Text(stringResource(R.string.onboarding_mac_address)) },
                    supportingText = { Text(stringResource(R.string.onboarding_mac_help)) },
                    trailingIcon = { PasteButton { mac += it } },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            }

            Spacer(Modifier.height(12.dp))
            OutlinedButton(onClick = { showAdvanced = !showAdvanced }) {
                Text(if (showAdvanced) stringResource(R.string.onboarding_hide_advanced) else stringResource(R.string.onboarding_advanced))
            }

            if (showAdvanced) {
                Spacer(Modifier.height(12.dp))
                RemoteTextField(
                    value = epgUrl,
                    onValueChange = { epgUrl = it },
                    label = { Text(stringResource(R.string.onboarding_guide_url_optional)) },
                    supportingText = {
                        Text(stringResource(R.string.onboarding_guide_blank_help))
                    },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(12.dp))
                RemoteTextField(
                    value = userAgent,
                    onValueChange = { userAgent = it },
                    label = { Text("User-Agent") },
                    supportingText = {
                        Text(stringResource(R.string.onboarding_user_agent_help))
                    },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(12.dp))
                RemoteTextField(
                    value = timezone,
                    onValueChange = { timezone = it },
                    label = { Text(stringResource(R.string.onboarding_timezone_optional)) },
                    supportingText = {
                        Text(stringResource(R.string.onboarding_timezone_help))
                    },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            }

            Spacer(Modifier.height(20.dp))

            ui.testResult?.let { message ->
                Card(Modifier.fillMaxWidth()) {
                    Text(message, Modifier.padding(16.dp), style = MaterialTheme.typography.bodyMedium)
                }
                Spacer(Modifier.height(12.dp))
            }
            ui.testError?.let { message ->
                Card(Modifier.fillMaxWidth()) {
                    Text(
                        message,
                        Modifier.padding(16.dp),
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
                Spacer(Modifier.height(12.dp))
            }
            ui.syncMessage?.let { message ->
                Text(message, style = MaterialTheme.typography.bodyMedium)
                Spacer(Modifier.height(12.dp))
            }

            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedButton(
                    onClick = { viewModel.test(draft()) },
                    enabled = canSubmit && !ui.testing && !ui.syncing,
                ) {
                    if (ui.testing) {
                        CircularProgressIndicator(Modifier.height(18.dp), strokeWidth = 2.dp)
                    } else {
                        Text(stringResource(R.string.recset_test_connection))
                    }
                }
                Button(
                    onClick = { save(draft()) },
                    enabled = canSubmit && !ui.testing && !ui.syncing,
                ) {
                    Text(if (ui.syncing) stringResource(R.string.onboarding_working) else stringResource(R.string.onboarding_save_load))
                }
            }

            // "Set up from your phone" (the QR pairing flow) is offered only on a TV — see the
            // isTelevision note above. On a phone it would just show a QR to nowhere.
            if (isTelevision) {
                Spacer(Modifier.height(20.dp))
                OutlinedButton(onClick = { usePhone = true }) {
                    Text(stringResource(R.string.onboarding_use_phone))
                }
            }

            Spacer(Modifier.height(28.dp))
            Text(
                stringResource(R.string.onboarding_privacy_note),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/** One group of the kinds of provider there are. They go on to a second line where they don't fit on one. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun KindChips(
    title: String,
    kinds: List<Pair<SourceKind, String>>,
    selected: SourceKind,
    takeFocus: Boolean,
    onSelect: (SourceKind) -> Unit,
    trailing: @Composable () -> Unit = {},
) {
    val focus = remember { FocusRequester() }
    // With a remote there has to be somewhere to start from.
    LaunchedEffect(Unit) {
        if (takeFocus && kinds.any { it.first == selected }) runCatching { focus.requestFocus() }
    }
    Text(title, style = MaterialTheme.typography.titleMedium)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        for ((kind, name) in kinds) {
            ChoiceChip(
                selected = kind == selected,
                onClick = { onSelect(kind) },
                label = name,
                modifier = if (kind == selected) Modifier.focusRequester(focus) else Modifier,
            )
        }
        trailing()
    }
}

/**
 * A trailing "paste" affordance for a provider field: reads the system clipboard and appends it
 * via [onPaste]. A long Xtream URL or username is miserable to type on a d-pad, so this is exactly
 * what the reporter asked for. Reads the same clipboard as the on-screen keyboard's Paste key; an
 * empty clipboard just shows a brief message rather than doing nothing silently.
 */
@Composable
private fun PasteButton(onPaste: (String) -> Unit) {
    val context = LocalContext.current
    IconButton(
        onClick = {
            val pasted = readClipboardText(context)
            if (pasted != null) onPaste(pasted)
            else Toast.makeText(context, context.getString(R.string.kbd_clipboard_empty), Toast.LENGTH_SHORT).show()
        },
    ) {
        Icon(Icons.Filled.ContentPaste, contentDescription = stringResource(R.string.kbd_paste))
    }
}
