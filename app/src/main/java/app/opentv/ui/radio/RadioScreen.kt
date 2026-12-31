/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.ui.radio

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bedtime
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.PowerSettingsNew
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.outlined.StarOutline
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import app.opentv.R
import app.opentv.core.AppSettings
import app.opentv.core.ServiceLocator
import app.opentv.core.SleepTimer
import app.opentv.core.isTelevisionDevice
import app.opentv.data.model.Channel
import app.opentv.player.PlaybackQueue
import app.opentv.radio.RadioList
import app.opentv.radio.RadioPhase
import app.opentv.radio.RadioState
import app.opentv.radio.RadioStation
import app.opentv.ui.channels.RecordActionRow
import app.opentv.ui.formatTime
import app.opentv.ui.isCompactWidth
import app.opentv.ui.onlyFreshPresses
import app.opentv.ui.player.EnterPinDialog
import app.opentv.ui.reminders.rememberNotificationPermissionAsker
import app.opentv.ui.theme.OwnHighlight
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * What a station is watched on, there being no picture: its logo and name, what the guide and the
 * station itself say is on, and the controls. Going back leaves the radio playing; the bar on the main
 * screen and the notification lead here again.
 *
 * The remote's channel keys, and UP and DOWN, step through the list the station was opened from, as
 * they do in the player. A list from Live TV has television channels in it as well.
 *
 * @param channelId the station to put on, or null to show the one that is on already.
 * @param onOpenChannel opens a channel of that list that isn't a station to be heard here.
 */
@Composable
fun RadioScreen(channelId: Long?, onOpenChannel: (Channel) -> Unit, onBack: () -> Unit) {
    val context = LocalContext.current
    val graph = remember { ServiceLocator.get(context) }
    val settings = graph.settings
    val radio = graph.radio
    val state by radio.state.collectAsState()
    val list by graph.radioStations.list.collectAsState()

    // Saved, so that coming back to this screen after the radio went off doesn't switch it on again.
    var opened by rememberSaveable { mutableStateOf(channelId == null) }
    var locked by remember { mutableStateOf<RadioStation?>(null) }
    // The channel the remote has stepped to, while it may still be on its way further down the list.
    var picked by remember { mutableStateOf<PlaybackQueue.Item?>(null) }
    // Outlives the radio by the moment it takes to leave, so that the screen doesn't go blank first.
    var last by remember { mutableStateOf(state) }
    LaunchedEffect(state) { state?.let { last = it } }

    fun leave() {
        // Opened from Live TV, where Back would otherwise go straight to the last channel: this one.
        if (last?.station?.copies.orEmpty().any { it.id == settings.lastChannelId }) {
            graph.livePlaybackSession.noteBackedOutOfPlayer()
        }
        onBack()
    }

    fun putOn(station: RadioStation, stations: RadioList) {
        val browsed = stations.among(PlaybackQueue.items.map { it.id })
        val queue = if (browsed.any { it.id == station.id }) browsed else stations.neighboursOf(station.id)
        radio.play(station, queue.ifEmpty { listOf(station) })
        opened = true
    }

    LaunchedEffect(Unit) {
        if (opened || channelId == null) return@LaunchedEffect
        val stations = graph.radioStations.list.filterNotNull().first()
        val station = stations.stationOf(channelId)
            // Not on the Radio page: locked, or hidden and opened by a reminder.
            ?: graph.catalogRepository.channel(channelId)?.let { channel ->
                RadioStation(
                    (listOf(channel) + graph.catalogRepository.variants(channel)).distinctBy { it.id },
                    rawName = settings.playlistMode.value == AppSettings.PlaylistMode.ORIGINAL,
                )
            }
        when {
            station == null -> leave()
            station.copies.any(settings::needsPin) -> locked = station
            else -> putOn(station, stations)
        }
    }

    // Switched off, here or from the notification, or a picture has taken its place. Asked of the
    // radio itself: just after it was put on, [state] can still be a frame behind.
    LaunchedEffect(opened, state == null) { if (opened && radio.state.value == null) leave() }

    LaunchedEffect(picked) {
        val item = picked ?: return@LaunchedEffect
        delay(settings.zapDelayMillis.value.toLong())
        val stations = list ?: RadioList.EMPTY
        val station = stations.stationOf(item.id)
        val other = if (station == null) graph.catalogRepository.channel(item.id) else null
        if (other != null) {
            onOpenChannel(other)
        } else {
            if (station != null) putOn(station, stations)
            picked = null
        }
    }

    fun step(by: Int) {
        val station = state?.station ?: return
        val next = zapTarget(PlaybackQueue.items, station, picked, by)
        when {
            next != null -> picked = next
            by > 0 -> radio.next()
            else -> radio.previous()
        }
    }

    // Asked for once a station plays, when it is plain what the notification is for. A television has
    // no place where it would show.
    val askNotifications = rememberNotificationPermissionAsker()
    LaunchedEffect(state?.phase) {
        if (state?.phase != RadioPhase.PLAYING || settings.radioNotificationAsked || context.isTelevisionDevice()) {
            return@LaunchedEffect
        }
        settings.radioNotificationAsked = true
        askNotifications()
    }

    BackHandler { leave() }

    val compact = isCompactWidth()
    val shown = state ?: last
    Box(
        Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .onlyFreshPresses()
            .onPreviewKeyEvent { event ->
                val act: () -> Unit = when (event.key) {
                    Key.Back, Key.Escape -> {
                        // On release, as in the player, or the same press goes on to the main screen.
                        if (event.type == KeyEventType.KeyUp) leave()
                        return@onPreviewKeyEvent true
                    }
                    Key.ChannelUp, Key.PageUp -> ({ step(if (settings.invertChannelKeys.value) -1 else 1) })
                    Key.ChannelDown, Key.PageDown -> ({ step(if (settings.invertChannelKeys.value) 1 else -1) })
                    // Stacked on a narrow screen, the buttons need these to be reached.
                    Key.DirectionUp -> if (compact) return@onPreviewKeyEvent false else ({ step(-1) })
                    Key.DirectionDown -> if (compact) return@onPreviewKeyEvent false else ({ step(1) })
                    Key.MediaPlayPause -> radio::togglePlaying
                    Key.MediaPlay -> radio::resume
                    Key.MediaPause -> radio::pause
                    Key.MediaStop -> radio::stop
                    Key.MediaNext -> radio::next
                    Key.MediaPrevious -> radio::previous
                    else -> return@onPreviewKeyEvent false
                }
                if (event.type == KeyEventType.KeyDown) act()
                true
            }
            .windowInsetsPadding(WindowInsets.safeDrawing),
    ) {
        if (shown != null) {
            Station(
                state = shown,
                picked = picked,
                favourite = list?.stationOf(shown.station.id)?.favourite,
                compact = compact,
                onFavourite = { on ->
                    // On the app's scope: the star may be the last thing pressed before leaving.
                    graph.scope.launch {
                        shown.station.copies.forEach { graph.catalogRepository.setChannelFavourite(it.id, on) }
                    }
                },
                onPrevious = radio::previous,
                onNext = radio::next,
                onPlayPause = radio::togglePlaying,
                onSwitchOff = radio::stop,
            )
        }
    }

    locked?.let { station ->
        EnterPinDialog(
            title = stringResource(R.string.channel_locked_title, station.name),
            subtitle = stringResource(R.string.parental_enter_pin),
            onSubmit = { pin ->
                settings.verifyPin(pin).also { right ->
                    if (right) {
                        settings.unlockChannel(station.copies.map { it.id })
                        locked = null
                        putOn(station, list ?: RadioList.EMPTY)
                    }
                }
            },
            onCancel = { leave() },
        )
    }
}

/**
 * The channel [by] places along in the list that [station] was opened from. [picked] is where the
 * remote had got to already. Null when the station isn't in that list, or alone in it.
 */
internal fun zapTarget(
    items: List<PlaybackQueue.Item>,
    station: RadioStation,
    picked: PlaybackQueue.Item?,
    by: Int,
): PlaybackQueue.Item? {
    val at = if (picked != null) items.indexOf(picked) else items.indexOfFirst { item -> station.copies.any { it.id == item.id } }
    return if (at < 0 || items.size < 2) null else items[(at + by).mod(items.size)]
}

@Composable
private fun Station(
    state: RadioState,
    picked: PlaybackQueue.Item?,
    /** As the list has it, or null for a station that isn't listed. */
    favourite: Boolean?,
    compact: Boolean,
    onFavourite: (Boolean) -> Unit,
    onPrevious: () -> Unit,
    onNext: () -> Unit,
    onPlayPause: () -> Unit,
    onSwitchOff: () -> Unit,
) {
    val station = state.station
    var nowMillis by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(state.now) {
        while (true) {
            nowMillis = System.currentTimeMillis()
            delay(CLOCK_TICK_MILLIS)
        }
    }

    var starred by remember(station.id, favourite) { mutableStateOf(favourite ?: station.favourite) }
    var timerOpen by remember { mutableStateOf(false) }
    val sleepAt by SleepTimer.deadline.collectAsState()

    val playFocus = remember { FocusRequester() }
    LaunchedEffect(Unit) {
        repeat(FOCUS_TRIES) {
            if (runCatching { playFocus.requestFocus() }.isSuccess) return@LaunchedEffect
            withFrameNanos {}
        }
    }

    val logo: @Composable (Modifier) -> Unit = { modifier ->
        StationLogo(if (picked != null) picked.logoUrl else station.logoUrl, corner = 20.dp, modifier = modifier)
    }
    val favouriteButton: @Composable RowScope.() -> Unit = {
        ControlButton(
            if (starred) Icons.Filled.Star else Icons.Outlined.StarOutline,
            stringResource(if (starred) R.string.common_remove_favourite else R.string.common_favourite),
            Modifier.weight(1f),
            marked = starred,
        ) {
            starred = !starred
            onFavourite(starred)
        }
    }
    val transport: @Composable RowScope.() -> Unit = {
        if (state.canStep) {
            ControlButton(Icons.Filled.SkipPrevious, stringResource(R.string.radio_previous), Modifier.weight(1f), onClick = onPrevious)
        }
        ControlButton(
            icon = when {
                state.wantsSound -> Icons.Filled.Pause
                state.phase == RadioPhase.FAILED -> Icons.Filled.Refresh
                else -> Icons.Filled.PlayArrow
            },
            label = stringResource(
                when {
                    state.wantsSound -> R.string.player_pause
                    state.phase == RadioPhase.FAILED -> R.string.common_try_again
                    else -> R.string.common_play
                },
            ),
            marked = true,
            modifier = Modifier.weight(1f).focusRequester(playFocus),
            onClick = onPlayPause,
        )
        if (state.canStep) {
            ControlButton(Icons.Filled.SkipNext, stringResource(R.string.radio_next), Modifier.weight(1f), onClick = onNext)
        }
    }
    val timerAndOff: @Composable RowScope.() -> Unit = {
        val minutes = sleepAt?.let { SleepTimer.minutesRemaining(nowMillis) }
        ControlButton(
            Icons.Filled.Bedtime,
            if (minutes != null) stringResource(R.string.radio_sleep_left, minutes) else stringResource(R.string.settings_sleep_timer),
            Modifier.weight(1f),
            marked = minutes != null,
        ) { timerOpen = true }
        ControlButton(Icons.Filled.PowerSettingsNew, stringResource(R.string.radio_switch_off), Modifier.weight(1f), onClick = onSwitchOff)
    }

    if (compact) {
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            logo(Modifier.fillMaxWidth(0.7f).widthIn(max = 320.dp).aspectRatio(1f))
            Spacer(Modifier.height(24.dp))
            Details(state, picked, nowMillis, centred = true)
            Spacer(Modifier.height(24.dp))
            Row(Modifier.widthIn(max = BUTTON_WIDTH * 3), content = transport)
            Spacer(Modifier.height(12.dp))
            Row(Modifier.widthIn(max = BUTTON_WIDTH * 3)) {
                favouriteButton()
                timerAndOff()
            }
        }
    } else {
        Row(
            Modifier.fillMaxSize().padding(horizontal = 48.dp, vertical = 27.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            logo(Modifier.weight(0.3f, fill = false).widthIn(max = 320.dp).aspectRatio(1f))
            Spacer(Modifier.width(36.dp))
            Column(Modifier.weight(0.7f).verticalScroll(rememberScrollState())) {
                Details(state, picked, nowMillis, centred = false)
                Spacer(Modifier.height(24.dp))
                // One line, however narrow: UP and DOWN change the station here.
                Row(Modifier.widthIn(max = BUTTON_WIDTH * 6)) {
                    favouriteButton()
                    transport()
                    timerAndOff()
                }
            }
        }
    }

    if (timerOpen) SleepQuestion(armed = sleepAt != null, onDone = { timerOpen = false })
}

/** The name, what is on, and what is the matter if there is no sound. */
@Composable
private fun Details(state: RadioState, picked: PlaybackQueue.Item?, nowMillis: Long, centred: Boolean) {
    val align = if (centred) TextAlign.Center else TextAlign.Start
    val quiet = MaterialTheme.colorScheme.onSurfaceVariant
    Column(horizontalAlignment = if (centred) Alignment.CenterHorizontally else Alignment.Start) {
        Text(
            picked?.name ?: state.station.name,
            style = MaterialTheme.typography.headlineMedium,
            fontWeight = FontWeight.SemiBold,
            textAlign = align,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        Spacer(Modifier.height(6.dp))
        // Always there, if only as an empty line, so that nothing below it jumps.
        Text(
            when {
                picked != null -> ""
                state.phase == RadioPhase.CONNECTING -> stringResource(R.string.sync_connecting)
                state.phase == RadioPhase.PAUSED -> stringResource(R.string.ts_paused)
                state.phase == RadioPhase.INTERRUPTED -> stringResource(R.string.radio_interrupted)
                else -> state.message.orEmpty()
            },
            style = MaterialTheme.typography.bodyLarge,
            color = if (state.phase == RadioPhase.FAILED) MaterialTheme.colorScheme.error else quiet,
            textAlign = align,
        )
        if (picked != null) return@Column

        state.song?.let { song ->
            Spacer(Modifier.height(12.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Filled.MusicNote, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                Spacer(Modifier.width(8.dp))
                Text(
                    song,
                    style = MaterialTheme.typography.titleLarge,
                    color = MaterialTheme.colorScheme.primary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        state.now?.let { now ->
            Spacer(Modifier.height(12.dp))
            Text(
                "${formatTime(now.startUtcMillis)}–${formatTime(now.endUtcMillis)}  ${now.title}",
                style = MaterialTheme.typography.titleMedium,
                textAlign = align,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(6.dp))
            LinearProgressIndicator(
                progress = { now.progressAt(nowMillis) },
                modifier = Modifier.widthIn(max = 420.dp).fillMaxWidth().height(4.dp),
            )
        }
        state.next?.let { next ->
            Spacer(Modifier.height(6.dp))
            Text(
                stringResource(R.string.guide_next_prefix, formatTime(next.startUtcMillis), next.title),
                style = MaterialTheme.typography.bodyMedium,
                color = quiet,
                textAlign = align,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/** A round button with its name under it. A [marked] one stands out: it is the main one, or it is on. */
@Composable
private fun ControlButton(
    icon: ImageVector,
    label: String,
    modifier: Modifier = Modifier,
    marked: Boolean = false,
    onClick: () -> Unit,
) = OwnHighlight {
    var focused by remember { mutableStateOf(false) }
    val colours = MaterialTheme.colorScheme
    Column(
        modifier
            .onFocusChanged { focused = it.isFocused }
            .clip(RoundedCornerShape(12.dp))
            .clickable(role = Role.Button, onClick = onClick)
            .padding(vertical = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            Modifier
                .widthIn(max = 56.dp)
                .fillMaxWidth()
                .aspectRatio(1f)
                .background(
                    when {
                        focused -> colours.primary
                        marked -> colours.primaryContainer
                        else -> colours.surfaceVariant
                    },
                    CircleShape,
                ),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                icon,
                contentDescription = null,
                tint = when {
                    focused -> colours.onPrimary
                    marked -> colours.onPrimaryContainer
                    else -> colours.onSurfaceVariant
                },
                modifier = Modifier.size(28.dp),
            )
        }
        Spacer(Modifier.height(4.dp))
        Text(
            label,
            style = MaterialTheme.typography.labelMedium,
            color = if (focused) colours.onBackground else colours.onSurfaceVariant,
            textAlign = TextAlign.Center,
            maxLines = 2,
            minLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** The app's own sleep timer, which Settings has too. */
@Composable
private fun SleepQuestion(armed: Boolean, onDone: () -> Unit) {
    Dialog(onDismissRequest = onDone) {
        val first = remember { FocusRequester() }
        LaunchedEffect(Unit) { runCatching { first.requestFocus() } }
        Column(
            Modifier
                .widthIn(max = 360.dp)
                .fillMaxWidth()
                .clip(RoundedCornerShape(16.dp))
                .background(MaterialTheme.colorScheme.surface)
                .verticalScroll(rememberScrollState())
                .padding(20.dp),
        ) {
            Text(
                stringResource(R.string.settings_sleep_timer),
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.SemiBold,
            )
            Spacer(Modifier.height(12.dp))
            Column(Modifier.focusRequester(first)) {
                if (armed) {
                    RecordActionRow(stringResource(R.string.settings_sleep_off), primary = true) {
                        SleepTimer.clear()
                        onDone()
                    }
                }
                for (minutes in SleepTimer.presets) {
                    RecordActionRow(stringResource(R.string.settings_sleep_minutes, minutes)) {
                        SleepTimer.armMinutes(minutes)
                        onDone()
                    }
                }
            }
        }
    }
}

/** Room for a button's name. */
private val BUTTON_WIDTH = 92.dp
private const val FOCUS_TRIES = 10
private const val CLOCK_TICK_MILLIS = 15_000L
