/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.ui.cast

import android.os.SystemClock
import android.view.KeyEvent
import android.widget.Toast
import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.Cast
import androidx.compose.material.icons.filled.CastConnected
import androidx.compose.material.icons.filled.FastForward
import androidx.compose.material.icons.filled.FastRewind
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Subtitles
import androidx.compose.material.icons.filled.Tv
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.view.ViewCompat
import app.opentv.R
import app.opentv.cast.CastDevice
import app.opentv.cast.CastManager
import app.opentv.cast.CastPlayerState
import app.opentv.cast.CastState
import app.opentv.cast.CastStatus
import app.opentv.core.ServiceLocator
import app.opentv.pairing.PairingHttp
import app.opentv.player.SEEK_INCREMENT_MILLIS
import kotlinx.coroutines.delay

/**
 * Asks which television to cast to. Lists what answers on the Wi-Fi, and takes an address typed
 * by hand for networks where devices can't see each other's announcements.
 */
@Composable
fun CastPickerDialog(onPick: (CastDevice) -> Unit, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val discovery = remember { ServiceLocator.get(context).castManager.discovery }
    val devices by discovery.devices.collectAsState()
    var address by rememberSaveable { mutableStateOf("") }
    var badAddress by remember { mutableStateOf(false) }

    DisposableEffect(Unit) {
        discovery.start()
        onDispose { discovery.stop() }
    }

    // The cast shows a notification with a Stop button; ask for leave to show it, once.
    val askNotifications = app.opentv.ui.reminders.rememberNotificationPermissionAsker()
    val pick: (CastDevice) -> Unit = { device ->
        askNotifications()
        onPick(device)
    }
    val growing = remember { GrowingList() }
    SideEffect { growing.shows(devices.map { "${it.name} ${it.host}:${it.port}" }) }

    fun connectTyped() {
        val host = address.trim()
        // Only a device on this network: a cast is never sent out to the internet.
        if (parseLanAddress(host) == null) {
            badAddress = true
            return
        }
        pick(CastDevice(name = host, host = host))
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(Icons.Filled.Cast, contentDescription = null) },
        title = { Text(stringResource(R.string.cast_to_tv)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                if (devices.isEmpty()) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.width(12.dp))
                        Text(stringResource(R.string.cast_searching))
                    }
                    Spacer(Modifier.height(8.dp))
                    Text(
                        stringResource(R.string.cast_same_wifi),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                devices.forEach { device ->
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .clickable { if (growing.isSteady()) pick(device) }
                            .padding(vertical = 12.dp)
                            .testTag("cast-device"),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(Icons.Filled.Tv, contentDescription = null)
                        Spacer(Modifier.width(14.dp))
                        Column {
                            Text(device.name, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            // One that has no more to say for itself is at least of that kind.
                            (device.model ?: device.dlna?.let { "DLNA" })?.let {
                                Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
                            }
                        }
                    }
                }
                Spacer(Modifier.height(14.dp))
                OutlinedTextField(
                    value = address,
                    onValueChange = { address = it; badAddress = false },
                    // The complaint goes in the label, above the box: anything under it is behind
                    // the keyboard on a phone held sideways.
                    label = { Text(stringResource(if (badAddress) R.string.cast_address_bad else R.string.cast_address_label), maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    placeholder = { Text("192.168.1.20") },
                    singleLine = true,
                    isError = badAddress,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Go),
                    keyboardActions = KeyboardActions(onGo = { connectTyped() }),
                    modifier = Modifier.fillMaxWidth().testTag("cast-address"),
                )
            }
        },
        confirmButton = {
            if (address.isNotBlank()) TextButton(onClick = ::connectTyped) { Text(stringResource(R.string.cast_connect)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(android.R.string.cancel)) } },
    )
}

/**
 * A list that fills up while somebody looks at it. What turns up pushes the rest along, and a finger
 * on its way to one television would land on another: a tap just after a change isn't meant for what
 * is there now.
 */
internal class GrowingList(private val now: () -> Long = SystemClock::uptimeMillis) {
    private var shown: List<String> = emptyList()
    private var changedAt: Long? = null

    fun shows(what: List<String>) {
        if (what == shown) return
        shown = what
        changedAt = now()
    }

    fun isSteady(): Boolean = changedAt?.let { now() - it >= ON_ITS_WAY_MILLIS } ?: true

    private companion object {
        /** From seeing something to touching it takes a person about this long. */
        const val ON_ITS_WAY_MILLIS = 600L
    }
}

/** A typed address, if it is a plain IPv4 address on a home network. Names are not looked up. */
fun parseLanAddress(text: String): String? {
    val parts = text.trim().split('.')
    if (parts.size != 4 || parts.any { p -> p.isEmpty() || p.length > 3 || p.any { !it.isDigit() } || p.toInt() > 255 }) return null
    return text.trim().takeIf { PairingHttp.isPrivateAddress(it) }
}

/**
 * Covers the player while its picture is on the television instead: what is playing and where,
 * pause and seek, subtitles, and the way back. Draws nothing when nothing is being cast.
 *
 * The way back is the state itself: when it returns to idle, however that happens (stopped
 * here, stopped from the notification, the film ending, the message dismissed), the screen
 * underneath notices and carries on. See [CastReturn].
 *
 * @param film where the subtitles of a film come from. A channel only has those that are in it.
 * @param onTap a touch beside everything that can be touched.
 */
@Composable
internal fun CastOverlay(
    state: CastState,
    sheet: CastSheet = remember { CastSheet() },
    film: SubtitlesAway? = null,
    onTap: () -> Unit = { sheet.close() },
) {
    LaunchedEffect(state is CastState.Casting) { if (state !is CastState.Casting) sheet.close() }
    if (state is CastState.Idle) return
    val context = LocalContext.current
    val manager = remember { ServiceLocator.get(context).castManager }

    BoxWithConstraints(
        Modifier
            .fillMaxSize()
            .background(Color(0xFF101418))
            // Swallows touches so the hidden player's gestures don't fire underneath.
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = onTap)
            .testTag("cast-overlay"),
        contentAlignment = Alignment.Center,
    ) {
        // A phone held sideways. Everything has to fit without anybody having to look for it.
        val isLow = maxHeight < LOW
        Column(
            Modifier.widthIn(max = if (isLow) 760.dp else 520.dp).verticalScroll(rememberScrollState()).padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            when (state) {
                is CastState.Connecting -> {
                    CircularProgressIndicator()
                    Spacer(Modifier.height(18.dp))
                    Text(stringResource(R.string.cast_connecting_to, state.device.name), color = Color.White, style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center)
                    Spacer(Modifier.height(6.dp))
                    Text(state.title, color = Color.White.copy(alpha = 0.7f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (state.device.dlna != null) {
                        // Many ask their viewers the first time a phone wants to show something.
                        Spacer(Modifier.height(14.dp))
                        Text(stringResource(R.string.cast_tv_may_ask), color = Color.White.copy(alpha = 0.7f), style = MaterialTheme.typography.bodySmall, textAlign = TextAlign.Center, modifier = Modifier.testTag("cast-may-ask"))
                    }
                    Spacer(Modifier.height(20.dp))
                    OutlinedButton(onClick = { manager.stop() }) { Text(stringResource(android.R.string.cancel)) }
                }
                is CastState.Casting -> Casting(
                    state, manager, isLow,
                    onSubtitles = { sheet.page = CastSheet.Page.SUBTITLES }.takeIf { film != null || state.status.ownTexts.isNotEmpty() },
                )
                is CastState.Failed -> {
                    Icon(Icons.Filled.Cast, contentDescription = null, tint = Color.White.copy(alpha = 0.6f), modifier = Modifier.size(40.dp))
                    Spacer(Modifier.height(14.dp))
                    Text(failureText(state), color = Color.White, style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center)
                    Spacer(Modifier.height(20.dp))
                    Button(onClick = { manager.dismissFailure() }, modifier = Modifier.testTag("cast-failed-ok")) {
                        Text(stringResource(R.string.cast_watch_here))
                    }
                }
                CastState.Idle -> Unit
            }
        }
        if (state is CastState.Casting) {
            CastSubtitleSheet(state, sheet, film, Modifier.align(Alignment.CenterEnd))
            val unreadable = manager.subtitles.collectAsState().value.unreadable
            LaunchedEffect(unreadable) {
                if (unreadable != null) Toast.makeText(context, context.getString(R.string.cast_subtitles_failed, state.device.name), Toast.LENGTH_LONG).show()
            }
        }
    }
}

@Composable
private fun Casting(state: CastState.Casting, manager: CastManager, isLow: Boolean, onSubtitles: (() -> Unit)?) {
    val status = state.status
    if (!isLow) {
        Icon(Icons.Filled.CastConnected, contentDescription = null, tint = Color.White, modifier = Modifier.size(40.dp))
        Spacer(Modifier.height(12.dp))
    }
    Text(state.title, color = Color.White, style = MaterialTheme.typography.titleLarge, maxLines = 2, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center)
    Spacer(Modifier.height(4.dp))
    Text(stringResource(R.string.cast_playing_on, state.device.name), color = Color.White.copy(alpha = 0.75f), textAlign = TextAlign.Center)

    val duration = status.durationSeconds?.takeIf { it > 0 && !state.live }
    if (duration != null) {
        var scrub by remember { mutableFloatStateOf(-1f) }
        val goingTo by manager.goingTo.collectAsState()
        val shown = if (scrub >= 0f) scrub else (goingTo ?: status.positionSeconds).toFloat().coerceIn(0f, duration.toFloat())
        Spacer(Modifier.height(14.dp))
        Slider(
            value = shown,
            onValueChange = { scrub = it },
            onValueChangeFinished = {
                if (scrub >= 0f) manager.seekTo(scrub.toDouble())
                scrub = -1f
            },
            valueRange = 0f..duration.toFloat(),
            modifier = Modifier.fillMaxWidth().testTag("cast-seek"),
        )
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(clock(shown.toDouble()), color = Color.White.copy(alpha = 0.75f), style = MaterialTheme.typography.labelMedium)
            Text(clock(duration), color = Color.White.copy(alpha = 0.75f), style = MaterialTheme.typography.labelMedium)
        }
    }

    Spacer(Modifier.height(16.dp))
    if (isLow || duration == null && onSubtitles == null) {
        Buttons {
            Transport(status, manager, movable = duration != null, it)
            OtherButtons(manager, onSubtitles, it)
        }
    } else {
        Buttons { Transport(status, manager, movable = duration != null, it) }
        Spacer(Modifier.height(16.dp))
        Buttons { OtherButtons(manager, onSubtitles, it) }
    }
    Spacer(Modifier.height(16.dp))
    var volume by remember { mutableStateOf<Double?>(null) }
    var presses by remember { mutableIntStateOf(0) }
    VolumeKeys { louder -> manager.turnVolume(louder)?.also { volume = it; presses++ } != null }
    LaunchedEffect(presses) {
        delay(2_000)
        volume = null
    }
    Box(contentAlignment = Alignment.Center) {
        Text(
            stringResource(R.string.cast_keep_phone),
            color = Color.White.copy(alpha = if (volume == null) 0.6f else 0f),
            style = MaterialTheme.typography.bodySmall,
            textAlign = TextAlign.Center,
        )
        // In the place of the words for a moment, so that nothing moves.
        volume?.let { level ->
            Row(Modifier.width(200.dp).testTag("cast-volume"), verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.AutoMirrored.Filled.VolumeUp, contentDescription = null, tint = Color.White.copy(alpha = 0.75f), modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(10.dp))
                LinearProgressIndicator(progress = { level.toFloat() }, modifier = Modifier.weight(1f))
            }
        }
    }
}

/** In a row, or in two where the words are long and the phone is narrow. Each button has to have the modifier that it is given. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Buttons(content: @Composable (Modifier) -> Unit) = FlowRow(
    horizontalArrangement = Arrangement.spacedBy(14.dp, Alignment.CenterHorizontally),
    verticalArrangement = Arrangement.spacedBy(10.dp),
) { content(Modifier.align(Alignment.CenterVertically)) }

/** @param movable whether there is any going back and forward in it. */
@Composable
private fun Transport(status: CastStatus, manager: CastManager, movable: Boolean, modifier: Modifier) {
    if (movable) SkipButton(Icons.Filled.FastRewind, R.string.player_rewind, "cast-back", modifier) { manager.skip(-SKIP_SECONDS) }
    val paused = status.playerState == CastPlayerState.PAUSED
    FilledIconButton(onClick = { manager.togglePause() }, modifier = modifier.size(56.dp).testTag("cast-pause")) {
        if (status.playerState == CastPlayerState.BUFFERING) {
            CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp, color = Color.White)
        } else {
            Icon(
                if (paused) Icons.Filled.PlayArrow else Icons.Filled.Pause,
                contentDescription = stringResource(if (paused) R.string.common_play else R.string.player_pause),
            )
        }
    }
    if (movable) SkipButton(Icons.Filled.FastForward, R.string.player_forward, "cast-forward", modifier) { manager.skip(SKIP_SECONDS) }
}

@Composable
private fun SkipButton(icon: ImageVector, @StringRes label: Int, tag: String, modifier: Modifier, onClick: () -> Unit) =
    IconButton(onClick, modifier.size(56.dp).testTag(tag)) {
        Icon(icon, contentDescription = stringResource(label), tint = Color.White, modifier = Modifier.size(32.dp))
    }

@Composable
private fun OtherButtons(manager: CastManager, onSubtitles: (() -> Unit)?, modifier: Modifier) {
    if (onSubtitles != null) OutlinedButton(onSubtitles, modifier.testTag("cast-subtitles")) {
        Icon(Icons.Filled.Subtitles, contentDescription = null, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(8.dp))
        Text(stringResource(R.string.player_subtitles))
    }
    OutlinedButton(onClick = { manager.stop() }, modifier = modifier.testTag("cast-stop")) { Text(stringResource(R.string.cast_stop)) }
}

/** As far as the same buttons go on the phone. */
private const val SKIP_SECONDS = SEEK_INCREMENT_MILLIS / 1_000.0
private val LOW = 440.dp

/**
 * Hands over the phone's volume keys for as long as this is on the screen. A press that [onPress]
 * has no use for goes on to the phone.
 */
@Composable
internal fun VolumeKeys(onPress: (louder: Boolean) -> Boolean) {
    val view = LocalView.current
    val latest by rememberUpdatedState(onPress)
    DisposableEffect(view) {
        // The release belongs to whoever took the press.
        var taken = false
        val listener = ViewCompat.OnUnhandledKeyEventListenerCompat { _, event ->
            val louder = event.keyCode == KeyEvent.KEYCODE_VOLUME_UP
            if (!louder && event.keyCode != KeyEvent.KEYCODE_VOLUME_DOWN) return@OnUnhandledKeyEventListenerCompat false
            if (event.action == KeyEvent.ACTION_DOWN) taken = latest(louder)
            taken
        }
        ViewCompat.addOnUnhandledKeyEventListener(view, listener)
        onDispose { ViewCompat.removeOnUnhandledKeyEventListener(view, listener) }
    }
}

@Composable
private fun failureText(state: CastState.Failed): String = state.message ?: when (state.reason) {
    CastState.Reason.UNREACHABLE -> stringResource(R.string.cast_fail_unreachable, state.device.name)
    CastState.Reason.PROVIDER -> stringResource(R.string.cast_fail_provider)
    CastState.Reason.NOT_PLAYABLE -> stringResource(R.string.cast_fail_not_playable, state.device.name)
    CastState.Reason.PROTECTED -> stringResource(R.string.cast_fail_protected)
    CastState.Reason.LOST -> stringResource(R.string.cast_fail_lost, state.device.name)
    CastState.Reason.TAKEN_OVER -> stringResource(R.string.cast_fail_taken_over, state.device.name)
    CastState.Reason.STOPPED_THERE -> stringResource(R.string.cast_fail_stopped_there, state.device.name)
}

private fun clock(seconds: Double): String {
    val total = seconds.toLong().coerceAtLeast(0)
    val h = total / 3600
    val m = (total % 3600) / 60
    val s = total % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%d:%02d".format(m, s)
}

/**
 * Calls [onReturn] each time a cast that this screen saw in progress is over, so the player
 * that was stopped for it can start again.
 */
@Composable
fun CastReturn(state: CastState, onReturn: () -> Unit) {
    var wasCasting by remember { mutableStateOf(false) }
    val latest by rememberUpdatedState(onReturn)
    LaunchedEffect(state is CastState.Idle) {
        if (state is CastState.Idle) {
            if (wasCasting) {
                wasCasting = false
                latest()
            }
        } else {
            wasCasting = true
        }
    }
}
