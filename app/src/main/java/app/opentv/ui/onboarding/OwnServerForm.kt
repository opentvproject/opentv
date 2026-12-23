/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.ui.onboarding

import android.app.Application
import android.content.ActivityNotFoundException
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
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
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import app.opentv.R
import app.opentv.core.ServiceLocator
import app.opentv.core.findActivity
import app.opentv.data.model.Source
import app.opentv.data.model.SourceKind
import app.opentv.pairing.QrCodes
import app.opentv.ui.RemoteTextField
import java.net.URI

/** Keeps a sign-in going while the user is away in a browser to approve it. */
class ServerSignInViewModel(app: Application) : AndroidViewModel(app) {
    private val graph = ServiceLocator.get(app)
    val signedOut = graph.mediaServers.signedOut
    val signIn = SignIn(viewModelScope, graph.mediaServers.plex, graph.mediaServers.jellyfin, graph.hdHomeRun, graph.homeDevices)
    private var begun: Pair<SourceKind, Long?>? = null

    /** Does nothing if this is what is going on already: the screen starts over when the device is turned. */
    fun begin(kind: SourceKind, again: Source?) {
        if (begun == kind to again?.id) return
        begun = kind to again?.id
        signIn.begin(kind, again)
    }

    fun stop() {
        begun = null
        signIn.stop()
    }
}

/** What a kind of server calls itself. These are names, the same in every language. */
val SourceKind.productName: String
    get() = when (this) {
        SourceKind.PLEX -> "Plex"
        SourceKind.JELLYFIN -> "Jellyfin"
        SourceKind.EMBY -> "Emby"
        SourceKind.HDHOMERUN -> "HDHomeRun"
        SourceKind.XTREAM -> "Xtream"
        SourceKind.STALKER -> "Stalker"
        SourceKind.M3U -> "M3U"
    }

/**
 * Adding a media server or a tuner of the user's own, and signing in to it again later.
 *
 * There is next to nothing to fill in: the app looks on the network itself, and with Plex and
 * Jellyfin the user can approve this device on their phone instead of typing a password with a
 * remote. [onSave] gets a provider that is ready to be saved.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun OwnServerForm(
    kind: SourceKind,
    existing: Source?,
    /** What was filled in on a phone, if that is how the user got here: it didn't work as it was. */
    sent: Source?,
    isTelevision: Boolean,
    saving: Boolean,
    /** [message] says why it could not be saved or loaded. */
    failed: Boolean,
    message: String?,
    onSave: (Source) -> Unit,
    model: ServerSignInViewModel = viewModel(),
) {
    val signedOut by model.signedOut.collectAsState()
    var signingIn by rememberSaveable(kind, existing?.id) {
        mutableStateOf(
            existing == null || existing.id in signedOut || (kind.isMediaServer && existing.authToken.isNullOrBlank()),
        )
    }
    if (existing != null && !signingIn) {
        SavedServer(existing, saving, message.takeIf { failed }, onSave) { signingIn = true }
        return
    }

    val context = LocalContext.current
    val signIn = model.signIn
    val state by signIn.state.collectAsState()
    LaunchedEffect(kind, existing?.id, sent) { model.begin(kind, existing ?: sent) }
    DisposableEffect(Unit) {
        onDispose { if (context.findActivity()?.isChangingConfigurations != true) model.stop() }
    }

    // On a television something has to be highlighted at every step, or the remote appears dead.
    // Not at the very first one: there the highlight is still on the choice that led here.
    val first = remember { FocusRequester() }
    var steps by remember(kind) { mutableIntStateOf(0) }
    LaunchedEffect(state.step::class) {
        steps++
        // Nothing to go to while the app is busy, or while there is only a code to look at.
        if (isTelevision && steps > 1) runCatching { first.requestFocus() }
    }
    // Nor can a remote scroll down to something that is only there to be read, such as a code.
    val inView = remember { BringIntoViewRequester() }
    LaunchedEffect(state) {
        if (!isTelevision) return@LaunchedEffect
        withFrameNanos { } // Until it has been laid out.
        inView.bringIntoView()
    }

    Column(Modifier.bringIntoViewRequester(inView)) {
        state.error?.let { error ->
            Card(Modifier.fillMaxWidth()) {
                Text(error, Modifier.padding(16.dp), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium)
            }
            Spacer(Modifier.height(16.dp))
        }
        when (val step = state.step) {
            SignIn.Step.Busy -> Working(stringResource(R.string.server_connecting))
            is SignIn.Step.Where -> Where(step, signIn, first)
            is SignIn.Step.Who -> Who(kind, step, signIn, first)
            is SignIn.Step.Code -> Code(kind, step.code, isTelevision, signIn, first)
            is SignIn.Step.Which -> {
                Text(stringResource(R.string.server_which), style = MaterialTheme.typography.titleMedium)
                Spacer(Modifier.height(12.dp))
                step.servers.forEachIndexed { index, server ->
                    ChoiceRow(
                        title = server.name,
                        note = if (server.owned) null else stringResource(R.string.server_shared),
                        modifier = if (index == 0) Modifier.focusRequester(first) else Modifier,
                    ) { signIn.choose(server) }
                }
            }
            SignIn.Step.Stuck -> Button(onClick = { signIn.retry() }, modifier = Modifier.focusRequester(first)) {
                Text(stringResource(R.string.common_try_again))
            }
            is SignIn.Step.Done -> {
                LaunchedEffect(step) { if (signIn.handOver()) onSave(step.source) }
                if (!failed || message == null) {
                    Working(message ?: stringResource(R.string.onboarding_working))
                } else {
                    Text(message, style = MaterialTheme.typography.bodyMedium)
                    Spacer(Modifier.height(12.dp))
                    Button(onClick = { onSave(step.source) }) { Text(stringResource(R.string.common_try_again)) }
                }
            }
        }
    }
}

/** A server that is here already: its name can be changed, and the login renewed. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SavedServer(source: Source, saving: Boolean, error: String?, onSave: (Source) -> Unit, onSignIn: () -> Unit) {
    var name by rememberSaveable(source.id) { mutableStateOf(source.name) }
    // An error from before this page was opened belongs to something else.
    var pressed by rememberSaveable(source.id) { mutableStateOf(false) }
    Column {
        RemoteTextField(
            value = name,
            onValueChange = { name = it },
            label = { Text(stringResource(R.string.epg_name_optional)) },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(12.dp))
        Text(
            listOfNotNull(
                source.username?.ifBlank { null }?.let { stringResource(R.string.server_signed_in_as, it) },
                hostOf(source.url),
            ).joinToString(" · "),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(20.dp))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Button(
                onClick = {
                    pressed = true
                    onSave(source.copy(name = name.trim().ifEmpty { source.name }))
                },
                enabled = !saving,
            ) { Text(stringResource(R.string.common_save)) }
            OutlinedButton(onClick = onSignIn, enabled = !saving) {
                Text(stringResource(if (source.kind == SourceKind.HDHOMERUN) R.string.server_find_again else R.string.server_sign_in_again))
            }
        }
        if (pressed && error != null) {
            Spacer(Modifier.height(12.dp))
            Text(error, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium)
        }
    }
}

@Composable
private fun Where(step: SignIn.Step.Where, signIn: SignIn, first: FocusRequester) {
    var address by rememberSaveable { mutableStateOf(step.typed) }
    if (step.found.isNotEmpty()) {
        Text(stringResource(R.string.server_found), style = MaterialTheme.typography.titleMedium)
        Spacer(Modifier.height(12.dp))
        step.found.forEach { one -> ChoiceRow(title = one.name, note = hostOf(one.address)) { signIn.pick(one) } }
    }
    if (step.looking) {
        Working(stringResource(R.string.server_looking))
    } else if (step.found.isEmpty()) {
        Text(
            stringResource(R.string.server_none_found),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
    Spacer(Modifier.height(16.dp))
    RemoteTextField(
        value = address,
        onValueChange = { address = it },
        label = { Text(stringResource(R.string.server_address)) },
        supportingText = { Text(stringResource(R.string.server_address_help)) },
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Go),
        onSubmit = { if (address.isNotBlank()) signIn.reach(address) },
        modifier = Modifier.fillMaxWidth().focusRequester(first),
    )
    Spacer(Modifier.height(16.dp))
    Button(onClick = { signIn.reach(address) }, enabled = address.isNotBlank()) {
        Text(stringResource(R.string.server_continue))
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Who(kind: SourceKind, step: SignIn.Step.Who, signIn: SignIn, first: FocusRequester) {
    var username by rememberSaveable { mutableStateOf(step.username) }
    // Not saveable: a password has no business in the state the system keeps for the app.
    var password by remember { mutableStateOf("") }
    val go = remember { FocusRequester() }
    Text(stringResource(R.string.server_sign_in_to, kind.productName), style = MaterialTheme.typography.titleMedium)
    Text(hostOf(step.address), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    Spacer(Modifier.height(12.dp))
    RemoteTextField(
        value = username,
        onValueChange = { username = it },
        label = { Text(stringResource(R.string.recset_field_username)) },
        singleLine = true,
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
        modifier = Modifier.fillMaxWidth().focusRequester(first),
    )
    Spacer(Modifier.height(12.dp))
    RemoteTextField(
        value = password,
        onValueChange = { password = it },
        label = { Text(stringResource(R.string.recset_field_password)) },
        singleLine = true,
        visualTransformation = PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Go),
        onSubmit = { if (username.isNotBlank()) signIn.signIn(username, password) },
        // Of the buttons below, the one in the middle is the nearest, which isn't the one to press.
        modifier = Modifier.fillMaxWidth()
            .focusProperties { down = if (username.isNotBlank()) go else FocusRequester.Default },
    )
    Spacer(Modifier.height(20.dp))
    FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Button(
            onClick = { signIn.signIn(username, password) },
            enabled = username.isNotBlank(),
            modifier = Modifier.focusRequester(go),
        ) {
            Text(stringResource(R.string.server_sign_in))
        }
        if (step.offersCode) {
            OutlinedButton(onClick = signIn::useCode) { Text(stringResource(R.string.server_use_code)) }
        }
        OutlinedButton(onClick = { signIn.look(step.address) }) { Text(stringResource(R.string.server_other)) }
    }
    Spacer(Modifier.height(12.dp))
    Text(
        stringResource(R.string.server_password_note),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Code(kind: SourceKind, code: String, isTelevision: Boolean, signIn: SignIn, first: FocusRequester) {
    val isPlex = kind == SourceKind.PLEX
    val clipboard = LocalClipboardManager.current
    val browser = LocalUriHandler.current
    Row(verticalAlignment = Alignment.CenterVertically) {
        if (isPlex && isTelevision) {
            val qr = remember { QrCodes.render(PLEX_LINK, QR_PIXELS) }
            if (qr != null) {
                Image(
                    bitmap = qr.asImageBitmap(),
                    contentDescription = null,
                    modifier = Modifier.size(180.dp).clip(RoundedCornerShape(12.dp)).background(Color.White).padding(8.dp),
                )
                Spacer(Modifier.width(28.dp))
            }
        }
        Column {
            Text(
                stringResource(if (isPlex) R.string.server_code_plex else R.string.server_code_jellyfin),
                style = MaterialTheme.typography.bodyLarge,
            )
            Spacer(Modifier.height(12.dp))
            Text(
                // Spaced out because it is read across a room and typed into a phone.
                code.toCharArray().joinToString("  "),
                fontSize = 44.sp,
                lineHeight = 52.sp,
                color = MaterialTheme.colorScheme.primary,
            )
            Spacer(Modifier.height(12.dp))
            Working(stringResource(R.string.server_code_waiting))
        }
    }
    Spacer(Modifier.height(16.dp))
    FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        if (!isTelevision) {
            Button(
                onClick = {
                    clipboard.setText(AnnotatedString(code))
                    if (isPlex) {
                        try {
                            browser.openUri(PLEX_LINK)
                        } catch (_: ActivityNotFoundException) {
                            // No browser here. The address is on the screen as well.
                        } catch (_: IllegalArgumentException) {
                            // The same, said the way newer versions of Compose do.
                        }
                    }
                },
            ) { Text(stringResource(if (isPlex) R.string.server_code_copy_open else R.string.server_code_copy)) }
        }
        if (!isPlex) {
            OutlinedButton(onClick = signIn::usePassword, modifier = Modifier.focusRequester(first)) {
                Text(stringResource(R.string.server_use_password))
            }
        }
    }
    if (isPlex) {
        Spacer(Modifier.height(12.dp))
        Text(
            stringResource(R.string.server_plex_note),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun Working(text: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
        Spacer(Modifier.width(12.dp))
        Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** One of several servers to choose from. */
@Composable
private fun ChoiceRow(title: String, note: String?, modifier: Modifier = Modifier, onClick: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    val colors = MaterialTheme.colorScheme
    Column(
        Modifier
            .padding(bottom = 10.dp)
            .then(modifier)
            .fillMaxWidth()
            .clip(ROW_SHAPE)
            .background(if (focused) colors.primaryContainer else colors.surfaceVariant)
            .then(if (focused) Modifier.border(2.dp, colors.primary, ROW_SHAPE) else Modifier)
            .onFocusChanged { focused = it.isFocused }
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 12.dp),
    ) {
        Text(title, style = MaterialTheme.typography.titleMedium, color = if (focused) colors.onPrimaryContainer else colors.onSurface)
        if (note != null) {
            Text(
                note,
                style = MaterialTheme.typography.bodyMedium,
                color = if (focused) colors.onPrimaryContainer else colors.onSurfaceVariant,
            )
        }
    }
}

/** Host only, for a line that says which server is meant. */
private fun hostOf(url: String): String = runCatching { URI(url).host }.getOrNull() ?: url

private val ROW_SHAPE = RoundedCornerShape(14.dp)
private const val PLEX_LINK = "https://plex.tv/link"
private const val QR_PIXELS = 400
