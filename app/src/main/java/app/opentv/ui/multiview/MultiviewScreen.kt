/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.ui.multiview

import app.opentv.data.antenna.isAntenna
import android.view.SurfaceView
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.annotation.OptIn
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.absoluteOffset
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.PlayerView
import app.opentv.R
import app.opentv.core.AppSettings
import app.opentv.core.ServiceLocator
import app.opentv.core.findActivity
import app.opentv.data.model.Channel
import app.opentv.data.model.shownName
import app.opentv.multiview.FrozenTiles
import app.opentv.multiview.MoveDirection
import app.opentv.multiview.MultiviewCapability
import app.opentv.multiview.MultiviewErrors
import app.opentv.multiview.MultiviewLayout
import app.opentv.multiview.MultiviewState
import app.opentv.multiview.MultiviewStore
import app.opentv.multiview.TileRect
import app.opentv.multiview.VideoCap
import app.opentv.player.PlaybackQueue
import app.opentv.player.PlayerController
import app.opentv.player.SoundKeeper
import app.opentv.player.liveRequest
import app.opentv.ui.RemoteTextField
import app.opentv.ui.focusWhenReady
import app.opentv.ui.theme.OwnHighlight
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import kotlinx.coroutines.withContext

/**
 * Two to four live channels on screen at once.
 *
 * Each channel on screen has a player of its own — one stream, one decoder — taken from a small
 * pool when the channel arrives and handed back when it leaves. Players follow *channels*, not
 * tiles: swapping two tiles moves their pictures without re-tuning either, so a swap is instant
 * and costs the provider nothing.
 *
 * Sound follows focus unless pinned to a channel for this session. OK opens the focused
 * tile's actions. The screen remembers what it was showing, so it comes back as it was left, and
 * any arrangement can be saved under a name.
 */
@OptIn(UnstableApi::class)
@Composable
fun MultiviewScreen(
    onOpenChannel: (Long) -> Unit,
    onBack: () -> Unit,
) {
    app.opentv.ui.LandscapeOnPhones()
    app.opentv.ui.HideSystemBars()

    val context = LocalContext.current
    val view = LocalView.current
    val graph = remember { ServiceLocator.get(context) }
    val settings = remember { graph.settings }
    val store = remember { MultiviewStore.get(context) }
    val device = remember { MultiviewCapability.probe(context) }
    val maxTiles = remember { MultiviewCapability.maxTiles(device) }
    val scope = remember { CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate) }
    val pool = remember { TilePlayers(context, scope, graph.streamingHttpClient, graph.sound, maxTiles) }
    val playlistMode by settings.playlistMode.collectAsState()
    val savedLayouts by store.saved.collectAsState()
    val invertChannelKeys by settings.invertChannelKeys.collectAsState()
    val rawNames = playlistMode == AppSettings.PlaylistMode.ORIGINAL
    // What the arrows, OK and Menu do is nothing to tell somebody with a phone in their hand.
    val remote = settings.appMode.collectAsState().value == AppSettings.AppMode.TV

    var state by remember { mutableStateOf(store.last().fittedTo(maxTiles)) }
    var beforeEdit by remember { mutableStateOf<MultiviewState?>(null) }
    val press = remember { RemotePress() }
    var zoomed by remember { mutableStateOf(false) }
    // Keep a channel ID, not a tile number. A pin belongs to this viewing session.
    var pinnedSound by remember { mutableStateOf<Long?>(null) }
    val soundId = state.soundChannel(pinnedSound)
    var swapFrom by remember { mutableStateOf<Int?>(null) }
    var dialog by remember { mutableStateOf<MvDialog>(MvDialog.None) }
    // The first time a phone goes past two tiles, however they got there (the picker here, or
    // "add to multiview" from a channel), say once what more streams cost.
    var phoneNotice by remember { mutableStateOf(false) }
    LaunchedEffect(state.count) {
        if (device.isPhone && state.count > MultiviewCapability.PHONE_COMFORT_TILES &&
            !settings.multiviewPhoneNoticeSeen
        ) {
            settings.markMultiviewPhoneNoticeSeen()
            phoneNotice = true
        }
    }
    if (phoneNotice) {
        AlertDialog(
            onDismissRequest = { phoneNotice = false },
            title = { Text(stringResource(R.string.mv_phone_notice_title)) },
            text = { Text(stringResource(R.string.mv_phone_notice_body)) },
            confirmButton = {
                TextButton(onClick = { phoneNotice = false }) { Text(stringResource(R.string.mv_phone_notice_ok)) }
            },
        )
    }
    val channels = remember { mutableStateMapOf<Long, Channel>() }
    // Each tile's player state, reported up from the tiles so one tile's failure can be explained
    // by what the others from the same provider are doing.
    val tileStates = remember { mutableStateMapOf<Long, PlayerController.State>() }
    val rootFocus = remember { FocusRequester() }

    // The tile area in pixels, as last measured; zero until the first layout.
    var screenPx by remember { mutableStateOf(IntSize.Zero) }

    // The largest picture a tile's player should ask for, or null for no limit: small tiles ask
    // for small pictures; a full-screen or zoomed tile may have the full picture.
    fun capFor(index: Int): VideoCap? {
        val rect = state.layout?.tiles(state.corner)?.getOrNull(index) ?: FULL
        if ((zoomed && index == state.focused) || rect == FULL) return null
        if (screenPx.width <= 0 || screenPx.height <= 0) return null
        return MultiviewLayout.videoCapFor(rect, screenPx.width, screenPx.height)
    }

    fun applyCap(controller: PlayerController, index: Int) {
        val cap = capFor(index)
        controller.setVideoCap(cap?.maxWidth, cap?.maxHeight)
    }

    fun update(next: MultiviewState) {
        state = next
        if (next.count < 2 || pinnedSound !in next.channelIds) pinnedSound = null
        store.saveLast(next)
        if (next.count < 2) zoomed = false
    }

    app.opentv.core.KeepScreenAwake()
    DisposableEffect(Unit) {
        // The guide's preview and the full-screen player share one live player, and it would
        // otherwise keep its stream open until the screen below has finished animating away: one
        // stream more than the tiles, on a line that may allow only as many as there are tiles.
        graph.livePlaybackSession.stop()
        onDispose {
            pool.releaseAll()
            scope.cancel()
        }
    }

    fun applyAudio() {
        val heard = state.soundChannel(pinnedSound)?.let(pool::get)
        // First, so that the sound isn't let go of between two tiles.
        heard?.audible = true
        state.channelIds.mapNotNull(pool::get).forEach { if (it !== heard) it.audible = false }
    }

    /** Null for a PIN-locked channel (issue #126). It stays dark, and its tile says why: there is no PIN pad per tile. */
    suspend fun requestFor(channel: Channel): PlayerController.Request? {
        if (settings.needsPin(channel)) return null
        val source = graph.sourceRepository.byId(channel.sourceId)
        return graph.catalogRepository.liveRequest(channel, source, title = channel.shownName(rawNames), decoder = settings.decoderFor(channel))
    }

    // The channel the channel keys have led to.
    var stepped by remember { mutableStateOf<Long?>(null) }

    // Out of sight (Home, another app, the screen off) every tile lets go of its stream, and they
    // tune again on return: nobody is watching four hidden channels, and the provider still counts them.
    val lifecycleOwner = LocalLifecycleOwner.current
    var started by remember { mutableStateOf(true) }
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> started = true
                Lifecycle.Event.ON_STOP -> started = false
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    // Bring the players in line with the channels on screen: release the ones that left, tune the
    // ones that arrived. A channel the catalogue no longer has is dropped from its tile.
    LaunchedEffect(state.channelIds, started) {
        if (!started) {
            pool.retainOnly(emptySet())
            tileStates.clear()
            return@LaunchedEffect
        }
        pool.retainOnly(state.channelIds.toSet())
        tileStates.keys.retainAll(state.channelIds.toSet())
        val gone = mutableListOf<Long>()
        for (id in state.channelIds) {
            val channel = channels[id] ?: graph.catalogRepository.channel(id)?.also { channels[id] = it }
            if (channel == null || channel.isAntenna) {
                gone += id
                continue
            }
            if (!pool.has(id)) {
                // Before the tile gets its player: with one it counts as tuned, also if the channels change meanwhile.
                val request = requestFor(channel)
                val controller = pool.acquire(id)
                controller.audible = false
                // The tile's limit goes on before the stream is opened, so the first rendition
                // picked is already the tile's size rather than full HD switched down later.
                applyCap(controller, state.channelIds.indexOf(id))
                // The viewer may be on the way past a channel that a key led to: the same pause as in the player.
                if (request != null) controller.play(request, debounce = id == stepped, debounceMillis = settings.zapDelayMillis.value.toLong())
            }
        }
        if (gone.isNotEmpty()) {
            update(state.copy(channelIds = state.channelIds - gone.toSet()).fittedTo(maxTiles))
        }
        applyAudio()
    }
    LaunchedEffect(soundId) { applyAudio() }

    // A device that can't keep up lets pictures stand still without a word. Said once for the channels on screen.
    var tooMuch by remember { mutableStateOf(false) }
    LaunchedEffect(state.channelIds, started) {
        tooMuch = false
        if (!started || state.count < 2) return@LaunchedEffect
        var frozen = FrozenTiles()
        while (true) {
            delay(1_000)
            // An enlarged picture hides the others. Nothing of those is drawn, so of course they stand still.
            if (zoomed) frozen = FrozenTiles()
            else if (frozen.tooMuch(state.channelIds.map { pool.get(it)?.standingMillis() ?: 0 })) break
        }
        tooMuch = true
        delay(TOO_MUCH_MILLIS)
        tooMuch = false
    }

    // Without a picture there are buttons, and the remote goes from one to the other as anywhere else.
    val empty = state.count == 0
    val emptyFocus = remember { FocusRequester() }
    LaunchedEffect(dialog, empty) {
        if (dialog != MvDialog.None) return@LaunchedEffect
        if (empty) emptyFocus.focusWhenReady() else runCatching { rootFocus.requestFocus() }
    }

    // Only load a fallback queue when a channel key is used outside a guide session.
    var stepping by remember { mutableStateOf(false) }
    var loadedQueue by remember { mutableStateOf(emptyList<Long>()) }

    /**
     * What the channel keys go through from the tile the viewer is on: the list they came from if it has this channel,
     * or what the full-screen player would go through. A tile may have another copy of a channel than the list. There
     * it takes that one's place, or the keys would start from the beginning of the list.
     */
    suspend fun queueFor(at: MultiviewState): List<Long> {
        val here = at.channelIds[at.focused]
        val channel = channels[here] ?: return emptyList()
        val onScreen = (listOf(here) + at.channelIds).distinct().mapNotNull(channels::get)
        val inTile = HashMap<Long, Long>()
        onScreen.forEach { inTile[it.id] = it.id }
        if (!rawNames) onScreen.forEach { tile ->
            graph.catalogRepository.everyCopy(listOf(tile)).forEach { inTile.putIfAbsent(it.id, tile.id) }
        }
        fun List<Long>.withTiles() = map { inTile[it] ?: it }.distinct()
        return withContext(Dispatchers.Default) {
            // Without the TV tuner's channels: it has one picture at a time, which can't be a tile.
            val browsed = PlaybackQueue.items.filterNot { it.antenna }.map { it.id }.withTiles()
            if (here in browsed) return@withContext browsed
            if (here !in loadedQueue.withTiles()) {
                loadedQueue = graph.catalogRepository.listedWith(channel).filterNot { it.isAntenna || it.radio }.map { it.id }
            }
            loadedQueue.withTiles()
        }
    }

    fun stepChannel(forward: Boolean) {
        if (stepping || swapFrom != null || state.count == 0) return
        val before = state
        stepping = true
        scope.launch {
            try {
                val next = before.stepChannel(queueFor(before), forward)
                if (beforeEdit == null && next != before && started && state == before && dialog == MvDialog.None && swapFrom == null) {
                    stepped = next.channelIds[next.focused]
                    update(next)
                }
            } finally {
                stepping = false
            }
        }
    }

    fun handleBack() {
        when {
            beforeEdit != null -> {
                state = beforeEdit ?: state
                beforeEdit = null
            }
            swapFrom != null -> swapFrom = null
            zoomed -> zoomed = false
            else -> onBack()
        }
    }
    // A remote Back can also reach the system dispatcher between its key down and key up.
    // Claim the press in the dispatcher when it fires, otherwise finish it on key-up.
    var remoteBackDown by remember { mutableStateOf(false) }
    BackHandler(enabled = dialog == MvDialog.None) {
        remoteBackDown = false
        handleBack()
    }
    LaunchedEffect(started, dialog) { remoteBackDown = false; press.reset() }

    fun activate(index: Int) {
        if (state.count == 0) {
            dialog = MvDialog.Picker(null)
            return
        }
        val from = swapFrom
        if (from != null) {
            update(state.copy(focused = index).swap(from, index))
            swapFrom = null
        } else if (index == state.focused) {
            // Another app may have taken the sound in the meantime, and this tile has no pause button to get it back.
            state.soundChannel(pinnedSound)?.let(pool::get)?.askForSound()
            dialog = MvDialog.TileMenu
        } else {
            state = state.copy(focused = index)
        }
    }

    fun promote() {
        update(state.toggleMain(store.preferSeventy))
        dialog = MvDialog.None
    }

    fun movePip() {
        beforeEdit = state
        dialog = MvDialog.None
    }

    fun menuShortcut() {
        when {
            beforeEdit != null -> state = state.resizePip()
            swapFrom != null -> Unit
            state.count < 2 || zoomed -> activate(state.focused)
            state.layout?.insetSize != null && state.focused == 1 -> movePip()
            else -> dialog = MvDialog.Arrange
        }
    }

    fun finishPress(key: Key, held: Boolean) {
        when {
            key == Key.DirectionCenter || key == Key.Enter || key == Key.NumPadEnter -> when {
                beforeEdit != null -> {
                    update(state)
                    beforeEdit = null
                }
                held && state.count >= 2 && !zoomed && swapFrom == null -> promote()
                else -> activate(state.focused)
            }
            held && swapFrom == null && key == Key.DirectionUp && state.count >= 2 -> zoomed = !zoomed
            held && swapFrom == null && key == Key.DirectionLeft && state.count > 0 ->
                dialog = MvDialog.Picker(state.focused)
            held && swapFrom == null && key == Key.DirectionRight -> {
                if (state.canAdd(maxTiles)) dialog = MvDialog.Picker(null)
                else Toast.makeText(context, context.getString(R.string.mv_limit, maxTiles), Toast.LENGTH_SHORT).show()
            }
            !zoomed -> key.direction()?.let { state = state.move(it) }
        }
    }

    LaunchedEffect(started, state.count) {
        if (!started || state.count != 2) {
            press.reset()
            if (beforeEdit?.channelIds?.toSet() == state.channelIds.toSet()) state = beforeEdit ?: state
            beforeEdit = null
        }
    }

    val movingInset = beforeEdit != null
    var heldArrow by remember { mutableStateOf<MoveDirection?>(null) }
    LaunchedEffect(heldArrow, movingInset, started) {
        val arrow = heldArrow ?: return@LaunchedEffect
        if (!movingInset || !started) {
            heldArrow = null
            return@LaunchedEffect
        }
        delay(300)
        var tick = 0
        while (heldArrow == arrow && beforeEdit != null) {
            val pixels = when (tick++) {
                in 0..5 -> 4
                in 6..14 -> 12
                else -> (screenPx.width / 50).coerceAtLeast(20)
            }
            val next = state.nudge(arrow, screenPx.width, screenPx.height, pixels)
            if (next == state) break
            state = next
            delay(32)
        }
    }
    val hasInset = state.layout?.insetSize != null
    val pip = hasInset && !zoomed
    // What the remote's buttons do is said as the screen opens and whenever its shape changes. It would be in the way
    // of the pictures if it came back with every step from one to the next.
    var showHelp by remember { mutableStateOf(true) }
    LaunchedEffect(state.layout, state.count, started) {
        showHelp = true
        delay(HELP_MILLIS)
        showHelp = false
    }
    // Leave the full picture unobstructed once the viewer has picked a channel, and has had time to read the names:
    // they come out of the database, which can take a while on a slow box.
    var showPipLabels by remember { mutableStateOf(true) }
    val named = state.channelIds.all { it in channels }
    LaunchedEffect(pip, state, dialog, swapFrom, beforeEdit, named) {
        showPipLabels = true
        if (dialog == MvDialog.None && swapFrom == null && beforeEdit == null) {
            delay(NAME_MILLIS)
            showPipLabels = false
        }
    }
    // An enlarged picture has no name on it, but the channel keys work there too, and say where they have led.
    var showStep by remember { mutableStateOf(false) }
    LaunchedEffect(stepped) {
        if (stepped == null) return@LaunchedEffect
        showStep = true
        delay(NAME_MILLIS)
        showStep = false
    }

    BoxWithConstraints(
        Modifier
            .fillMaxSize()
            .background(Color.Black)
            .onPreviewKeyEvent { event ->
                if (dialog != MvDialog.None) return@onPreviewKeyEvent false
                if (event.key == Key.Back || event.key == Key.Escape) {
                    press.reset()
                    if (event.type == KeyEventType.KeyDown) {
                        remoteBackDown = true
                    } else if (event.type == KeyEventType.KeyUp) {
                        val pressed = remoteBackDown
                        remoteBackDown = false
                        if (pressed && !event.nativeKeyEvent.isCanceled) handleBack()
                    }
                    return@onPreviewKeyEvent true
                }
                val native = event.nativeKeyEvent
                val direction = event.key.direction()
                if (direction != null && movingInset) {
                    if (event.type == KeyEventType.KeyDown && native.repeatCount == 0) {
                        // Far enough to be seen from the sofa. Held down, it goes on from there.
                        state = state.nudge(direction, screenPx.width, screenPx.height, (screenPx.width / 100).coerceAtLeast(1))
                        heldArrow = direction
                    } else if (event.type == KeyEventType.KeyUp && heldArrow == direction) {
                        heldArrow = null
                    }
                    return@onPreviewKeyEvent true
                }
                if (direction != null || event.key == Key.DirectionCenter ||
                    event.key == Key.Enter || event.key == Key.NumPadEnter
                ) {
                    if (empty) return@onPreviewKeyEvent false
                    press.accept(event.key, native)?.let { held -> finishPress(event.key, held) }
                    return@onPreviewKeyEvent true
                }
                if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                when {
                    event.key == Key.Menu -> {
                        if (native.repeatCount == 0) menuShortcut()
                        true
                    }
                    movingInset -> false
                    event.key == Key.ChannelUp || event.key == Key.PageUp ||
                        event.key == Key.ChannelDown || event.key == Key.PageDown -> {
                        val up = event.key == Key.ChannelUp || event.key == Key.PageUp
                        if (event.nativeKeyEvent.repeatCount == 0) stepChannel(up != invertChannelKeys)
                        true
                    }
                    event.key == Key.Info -> {
                        if (native.repeatCount == 0) activate(state.focused)
                        true
                    }
                    else -> false
                }
            }
            .focusRequester(rootFocus)
            .focusable(),
    ) {
        val density = LocalDensity.current
        val screenWidthPx = with(density) { maxWidth.roundToPx() }
        val screenHeightPx = with(density) { maxHeight.roundToPx() }
        val rects: List<TileRect> = when {
            state.layout != null -> state.rectangles()
            else -> listOf(FULL)
        }
        SideEffect { screenPx = IntSize(screenWidthPx, screenHeightPx) }

        // Keep each tile's limit in step with its size. Also re-run as players arrive: a tile
        // whose channel was still being looked up when the layout changed has no player yet, and
        // would otherwise keep decoding the full picture until the next layout change.
        val playersReady = state.channelIds.count { pool.has(it) }
        LaunchedEffect(state.channelIds, state.layout, state.focused, zoomed, screenWidthPx, screenHeightPx, playersReady) {
            state.channelIds.forEachIndexed { index, id ->
                pool.get(id)?.let { applyCap(it, index) }
            }
        }

        state.channelIds.forEachIndexed { index, id ->
            if (zoomed && index != state.focused) return@forEachIndexed
            val rect = if (zoomed) FULL else rects.getOrNull(index) ?: return@forEachIndexed
            val controller = pool.get(id)
            // Surface order must be chosen before attachment. Keep the same surface when
            // zooming the inset so playback can continue while the other tile is hidden.
            val inset = hasInset && index == 1
            key(id, inset) {
                val tileState = controller?.state?.collectAsState()?.value ?: PlayerController.State.Idle
                val httpCode = controller?.lastErrorHttpCode?.collectAsState()?.value
                SideEffect { tileStates[id] = tileState }
                val channel = channels[id]
                val othersPlaying = state.channelIds.count { other ->
                    other != id && channels[other]?.sourceId == channel?.sourceId &&
                        tileStates[other] is PlayerController.State.Playing
                }
                Tile(
                    controller = controller,
                    name = channel?.shownName(rawNames).orEmpty(),
                    hasSound = id == soundId,
                    pinned = id == pinnedSound,
                    tileState = tileState,
                    connectionLimit = tileState is PlayerController.State.Error &&
                        MultiviewErrors.likelyConnectionLimit(httpCode, othersPlaying),
                    focused = index == state.focused,
                    swapSource = swapFrom == index,
                    locked = channel != null && settings.needsPin(channel),
                    showName = if (zoomed) showStep else !pip || showPipLabels,
                    showFrame = !zoomed && (!pip || showPipLabels),
                    pip = pip,
                    inset = inset,
                    // Keep even long channel names clear of either lower corner.
                    labelAtTop = pip && !inset && !state.corner.top,
                    onTap = { if (beforeEdit != null) finishPress(Key.DirectionCenter, false) else activate(index) },
                    onLongPress = {
                        if (beforeEdit != null) menuShortcut() else {
                            state = state.copy(focused = index)
                            dialog = MvDialog.TileMenu
                        }
                    },
                    // From the left in every language: the arrow keys go by these places.
                    modifier = Modifier
                        .align(AbsoluteAlignment.TopLeft)
                        .absoluteOffset(x = maxWidth * rect.left, y = maxHeight * rect.top)
                        .size(maxWidth * rect.width, maxHeight * rect.height)
                        .then(
                            if (inset && !zoomed) Modifier.pointerInput(Unit) {
                                detectDragGestures(
                                    // Saved once it lies where it is to stay. With the arrows, OK does that.
                                    onDragEnd = { if (beforeEdit == null) update(state) },
                                    onDragCancel = { if (beforeEdit == null) update(state) },
                                ) { change, by ->
                                    change.consume()
                                    state = state.drag(by.x / screenPx.width.coerceAtLeast(1), by.y / screenPx.height.coerceAtLeast(1))
                                }
                            } else Modifier,
                        ),
                )
            }
        }

        if (state.count == 0) {
            EmptyMultiview(
                maxTiles = maxTiles,
                hasSaved = savedLayouts.isNotEmpty(),
                onAdd = { dialog = MvDialog.Picker(null) },
                onOpenSaved = { dialog = MvDialog.Saved },
                first = emptyFocus,
                modifier = Modifier.align(Alignment.Center),
            )
        }

        val helps = remote && state.count >= 2 && !zoomed && swapFrom == null && (showHelp || movingInset) && dialog == MvDialog.None
        // Not over the small picture.
        val helpBelow = pip && state.corner.top
        val help = @Composable {
            Hint(
                if (movingInset) stringResource(R.string.mv_edit_move)
                else stringResource(
                    R.string.mv_edit_layout, promotionLabel(state),
                    stringResource(if (pip && state.focused == 1) R.string.mv_move_pip else R.string.mv_arrange),
                ),
            )
        }
        Column(
            Modifier.align(Alignment.TopCenter).padding(horizontal = 32.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            if (swapFrom != null) Hint(stringResource(R.string.mv_swap_hint))
            else if (tooMuch && !zoomed) Hint(stringResource(R.string.mv_too_much))
            if (helps && !helpBelow) help()
        }
        if (helps && helpBelow) Box(Modifier.align(Alignment.BottomCenter).padding(vertical = 14.dp)) { help() }
    }

    when (val open = dialog) {
        MvDialog.None -> Unit
        MvDialog.Arrange -> LayoutPicker(
            state = state,
            remote = remote,
            onChoose = {
                update(state.withLayout(it))
                dialog = MvDialog.None
            },
            onDismiss = { dialog = MvDialog.None },
        )
        MvDialog.TileMenu -> {
            val focusedId = state.channelIds.getOrNull(state.focused)
            TileMenu(
                title = stringResource(
                    R.string.mv_menu_title,
                    state.focused + 1,
                    focusedId?.let { channels[it]?.shownName(rawNames) }.orEmpty(),
                ),
                state = state,
                remote = remote,
                zoomed = zoomed,
                canAdd = state.canAdd(maxTiles),
                hasSaved = savedLayouts.isNotEmpty(),
                onZoom = { zoomed = !zoomed; dialog = MvDialog.None },
                onOpenPlayer = { focusedId?.let(onOpenChannel); dialog = MvDialog.None },
                pinned = pinnedSound != null,
                onTogglePin = {
                    pinnedSound = if (pinnedSound == null) focusedId else null
                    dialog = MvDialog.None
                },
                onSwap = { swapFrom = state.focused; dialog = MvDialog.None },
                onChange = { dialog = MvDialog.Picker(replaceIndex = state.focused) },
                onRemove = { update(state.remove(state.focused)); dialog = MvDialog.None },
                onAdd = { dialog = MvDialog.Picker(null) },
                onPromote = ::promote,
                onArrange = { dialog = MvDialog.Arrange },
                onPosition = ::movePip,
                onResize = { update(state.resizePip()); dialog = MvDialog.None },
                onMoveInset = { update(state.copy(corner = state.corner.next(), position = null)); dialog = MvDialog.None },
                onSave = { dialog = MvDialog.Save },
                onOpenSaved = { dialog = MvDialog.Saved },
                onDismiss = { dialog = MvDialog.None },
            )
        }
        is MvDialog.Picker -> ChannelPickerDialog(
            onScreen = state.channelIds.toSet(),
            rawNames = rawNames,
            onPick = { id ->
                val index = open.replaceIndex
                val next = if (index != null) state.replace(index, id) else state.add(id, maxTiles)
                if (index == null && next == state && !state.canAdd(maxTiles)) {
                    Toast.makeText(context, context.getString(R.string.mv_limit, maxTiles), Toast.LENGTH_SHORT).show()
                }
                update(next)
                dialog = MvDialog.None
            },
            onDismiss = { dialog = MvDialog.None },
        )
        MvDialog.Save -> SaveDialog(
            initial = store.suggestName(stringResource(R.string.mv_default_name)),
            onSave = { name ->
                store.save(name, state)
                Toast.makeText(context, context.getString(R.string.mv_saved_as, name.trim()), Toast.LENGTH_SHORT).show()
                dialog = MvDialog.None
            },
            onDismiss = { dialog = MvDialog.None },
        )
        MvDialog.Saved -> SavedDialog(
            store = store,
            onLoad = { saved ->
                pinnedSound = null
                zoomed = false
                update(saved.snapshot.toState().fittedTo(maxTiles))
                dialog = MvDialog.None
            },
            onDismiss = { dialog = MvDialog.None },
        )
    }
}

private val FULL = TileRect(0f, 0f, 1f, 1f)

private sealed interface MvDialog {
    data object None : MvDialog
    data object TileMenu : MvDialog
    data object Arrange : MvDialog
    data class Picker(val replaceIndex: Int?) : MvDialog
    data object Save : MvDialog
    data object Saved : MvDialog
}

/**
 * The players behind the tiles, keyed by channel. A player whose channel leaves the screen is
 * stopped and kept for the next channel that arrives, so adding and removing tiles doesn't build
 * and tear down ExoPlayer instances — the same reasoning as the single live player's.
 */
@OptIn(UnstableApi::class)
private class TilePlayers(
    private val context: android.content.Context,
    private val scope: CoroutineScope,
    private val httpClient: OkHttpClient,
    private val sound: SoundKeeper,
    private val maxTiles: Int,
) {
    private val byChannel = mutableStateMapOf<Long, PlayerController>()
    private val free = ArrayDeque<PlayerController>()

    fun get(channelId: Long): PlayerController? = byChannel[channelId]

    fun has(channelId: Long): Boolean = channelId in byChannel

    fun acquire(channelId: Long): PlayerController =
        byChannel[channelId] ?: (
            free.removeFirstOrNull() ?: PlayerController(
                context = context,
                scope = scope,
                httpClient = httpClient,
                sound = sound,
                subtitlesEnabled = false,
                multiviewSlots = maxTiles,
            )
            ).also { byChannel[channelId] = it }

    fun retainOnly(channelIds: Set<Long>) {
        byChannel.keys.filter { it !in channelIds }.forEach { id ->
            byChannel.remove(id)?.let {
                it.stop()
                it.setVideoCap(null, null)
                free.addLast(it)
            }
        }
    }

    fun releaseAll() {
        (byChannel.values + free).forEach { runCatching { it.release() } }
        byChannel.clear()
        free.clear()
    }
}

/**
 * Keeps the picture as large as its place on the screen.
 *
 * Compose gives a view its new size while it draws, and Android gives a video surface that size with the frame after
 * that one. Once a picture is enlarged, nothing else changes on the screen, so there may be no such frame: the picture
 * would stay small, in the corner. So every new size asks for one more frame.
 */
@OptIn(UnstableApi::class)
internal fun PlayerView.keepSurfaceInStep(): PlayerView = apply {
    videoSurfaceView?.addOnLayoutChangeListener { surface, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom ->
        if (right - left != oldRight - oldLeft || bottom - top != oldBottom - oldTop) surface.post(surface::invalidate)
    }
}

@OptIn(UnstableApi::class)
@Composable
private fun Tile(
    controller: PlayerController?,
    name: String,
    hasSound: Boolean,
    pinned: Boolean,
    tileState: PlayerController.State,
    connectionLimit: Boolean,
    focused: Boolean,
    swapSource: Boolean,
    locked: Boolean,
    showName: Boolean,
    showFrame: Boolean,
    pip: Boolean,
    inset: Boolean,
    labelAtTop: Boolean,
    onTap: () -> Unit,
    onLongPress: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val accent = MaterialTheme.colorScheme.primary
    val tap by rememberUpdatedState(onTap)
    val longPress by rememberUpdatedState(onLongPress)
    Box(
        modifier
            .padding(if (pip) 0.dp else 2.dp)
            .background(Color.Black)
            .then(
                when {
                    swapSource -> Modifier.border(3.dp, Color(0xFFFFC107))
                    focused && showFrame -> Modifier.border(3.dp, accent)
                    pip && inset -> Modifier.border(1.dp, Color.White.copy(alpha = 0.7f))
                    else -> Modifier
                },
            )
            .pointerInput(Unit) { detectTapGestures(onTap = { tap() }, onLongPress = { longPress() }) },
    ) {
        AndroidView(
            modifier = Modifier.fillMaxSize().padding(if (pip) 0.dp else 3.dp),
            factory = { ctx ->
                PlayerView(ctx).keepSurfaceInStep().apply {
                    useController = false
                    // Keep the inset above the main video but below the app's menus.
                    if (inset) (videoSurfaceView as? SurfaceView)?.setZOrderMediaOverlay(true)
                    layoutParams = ViewGroup.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT,
                    )
                }
            },
            update = { if (it.player !== controller?.player) it.player = controller?.player },
            onRelease = { it.player = null },
        )

        when (tileState) {
            is PlayerController.State.Buffering ->
                CircularProgressIndicator(Modifier.align(Alignment.Center).size(36.dp))
            is PlayerController.State.Error ->
                Column(
                    Modifier
                        .align(Alignment.Center)
                        .padding(12.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(Color.Black.copy(alpha = 0.8f))
                        .padding(12.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(
                        if (tileState.refused || tileState.formatError) tileState.message
                        else stringResource(if (connectionLimit) R.string.mv_tile_limit else R.string.mv_tile_failed),
                        color = Color.White,
                        style = MaterialTheme.typography.bodyMedium,
                        textAlign = TextAlign.Center,
                    )
                    if (focused) {
                        Spacer(Modifier.height(4.dp))
                        Text(
                            stringResource(R.string.mv_tile_hint),
                            color = Color.White.copy(alpha = 0.7f),
                            style = MaterialTheme.typography.labelMedium,
                        )
                    }
                }
            else -> Unit
        }
        if (locked) {
            Column(Modifier.align(Alignment.Center).padding(12.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Icon(Icons.Filled.Lock, contentDescription = null, tint = Color.White, modifier = Modifier.size(32.dp))
                Spacer(Modifier.height(4.dp))
                Text(
                    stringResource(R.string.channel_locked_title, name),
                    color = Color.White,
                    style = MaterialTheme.typography.bodyMedium,
                    textAlign = TextAlign.Center,
                )
            }
        }

        if (showName && name.isNotEmpty()) {
            Row(
                Modifier
                    .align(if (labelAtTop) Alignment.TopStart else Alignment.BottomStart)
                    .padding(8.dp)
                    .clip(RoundedCornerShape(6.dp))
                    .background(Color.Black.copy(alpha = 0.6f))
                    .padding(horizontal = 8.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (pinned) {
                    Icon(
                        Icons.Filled.PushPin,
                        contentDescription = stringResource(R.string.mv_audio_pinned),
                        tint = Color.White,
                        modifier = Modifier.size(16.dp),
                    )
                }
                if (hasSound) {
                    Icon(
                        Icons.AutoMirrored.Filled.VolumeUp,
                        contentDescription = null,
                        tint = Color.White,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(Modifier.width(6.dp))
                }
                Text(
                    name,
                    color = Color.White,
                    style = MaterialTheme.typography.labelLarge,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun EmptyMultiview(
    maxTiles: Int,
    hasSaved: Boolean,
    onAdd: () -> Unit,
    onOpenSaved: () -> Unit,
    first: FocusRequester,
    modifier: Modifier = Modifier,
) {
    Column(modifier.padding(32.dp).widthIn(max = 560.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Text(stringResource(R.string.mv_title), style = MaterialTheme.typography.headlineSmall, color = Color.White)
        Spacer(Modifier.height(12.dp))
        Text(
            if (maxTiles >= 2) stringResource(R.string.mv_empty, maxTiles) else stringResource(R.string.mv_unavailable),
            color = Color.White.copy(alpha = 0.8f),
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(20.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Button(onClick = onAdd, modifier = Modifier.focusRequester(first)) { Text(stringResource(R.string.mv_add_channel)) }
            if (hasSaved) OutlinedButton(onClick = onOpenSaved) { Text(stringResource(R.string.mv_saved)) }
        }
    }
}

private const val TOO_MUCH_MILLIS = 15_000L
private const val HELP_MILLIS = 6_000L
private const val NAME_MILLIS = 3_000L

@Composable
private fun Hint(text: String, modifier: Modifier = Modifier) {
    Text(
        text,
        color = Color.White,
        style = MaterialTheme.typography.titleMedium,
        modifier = modifier
            .clip(RoundedCornerShape(10.dp))
            .background(Color.Black.copy(alpha = 0.8f))
            .padding(horizontal = 18.dp, vertical = 10.dp),
    )
}

@Composable
private fun TileMenu(
    title: String,
    state: MultiviewState,
    /** Says beside each entry which button does the same. */
    remote: Boolean,
    zoomed: Boolean,
    canAdd: Boolean,
    hasSaved: Boolean,
    onZoom: () -> Unit,
    onOpenPlayer: () -> Unit,
    pinned: Boolean,
    onTogglePin: () -> Unit,
    onSwap: () -> Unit,
    onChange: () -> Unit,
    onRemove: () -> Unit,
    onAdd: () -> Unit,
    onPromote: () -> Unit,
    onArrange: () -> Unit,
    onPosition: () -> Unit,
    onResize: () -> Unit,
    onMoveInset: () -> Unit,
    onSave: () -> Unit,
    onOpenSaved: () -> Unit,
    onDismiss: () -> Unit,
) {
    val pip = !zoomed && state.layout?.insetSize != null
    val onPip = pip && state.focused == 1
    @Composable
    fun hold(button: String) = if (remote) stringResource(R.string.mv_hold, button) else null
    val menu = if (remote) stringResource(R.string.mv_menu) else null
    val back = if (remote) stringResource(R.string.common_back) else null
    MenuDialog(title, onDismiss, side = true) { first ->
        if (state.count >= 2 && !zoomed) {
            MenuRow(promotionLabel(state), first, trailing = hold("OK"), onClick = onPromote)
            MenuRow(stringResource(R.string.mv_arrange), trailing = menu.takeUnless { onPip }, onClick = onArrange)
            MenuRow(stringResource(if (pinned) R.string.mv_follow_focus else R.string.mv_pin_audio), onClick = onTogglePin)
            if (pip) {
                // A finger just drags it.
                if (remote) MenuRow(stringResource(R.string.mv_move_pip), trailing = menu.takeIf { onPip }, onClick = onPosition)
                MenuRow(stringResource(if (state.layout == MultiviewLayout.PIP_SMALL) R.string.mv_pip_large else R.string.mv_pip_small), onClick = onResize)
            }
        }
        if (state.count >= 2) {
            MenuRow(
                stringResource(if (zoomed) R.string.mv_exit_full_screen else R.string.mv_full_screen),
                if (zoomed) first else null, trailing = if (zoomed) back else hold("↑"), onClick = onZoom,
            )
            if (zoomed) MenuRow(stringResource(if (pinned) R.string.mv_follow_focus else R.string.mv_pin_audio), onClick = onTogglePin)
        }
        MenuRow(stringResource(R.string.mv_change_channel), if (state.count < 2) first else null, trailing = hold("←"), onClick = onChange)
        if (canAdd) MenuRow(stringResource(R.string.mv_add_channel), trailing = hold("→"), onClick = onAdd)
        if (state.count >= 2 && !zoomed) MenuRow(stringResource(R.string.mv_swap), onClick = onSwap)
        if (pip) MenuRow(stringResource(R.string.mv_move_inset), onClick = onMoveInset)
        MenuRow(stringResource(R.string.mv_open_player), onClick = onOpenPlayer)
        MenuRow(stringResource(R.string.mv_save), onClick = onSave)
        if (hasSaved) MenuRow(stringResource(R.string.mv_saved), onClick = onOpenSaved)
        MenuRow(stringResource(R.string.mv_remove), onClick = onRemove)
        MenuRow(stringResource(R.string.common_cancel), trailing = back, onClick = onDismiss)
    }
}

@Composable
private fun promotionLabel(state: MultiviewState): String = stringResource(
    when {
        state.mainSlot == state.focused -> R.string.mv_equal
        state.mainSlot != null -> R.string.mv_make_main
        else -> R.string.mv_enlarge
    },
)

private fun Key.direction(): MoveDirection? = when (this) {
    Key.DirectionUp -> MoveDirection.UP
    Key.DirectionDown -> MoveDirection.DOWN
    Key.DirectionLeft -> MoveDirection.LEFT
    Key.DirectionRight -> MoveDirection.RIGHT
    else -> null
}

/** Resolve a press once, on release, so repeats cannot select a row in a newly opened menu. */
private class RemotePress {
    private var pending: Key? = null
    private var start = 0L
    private var long = false

    fun reset() { pending = null }

    fun accept(key: Key, event: android.view.KeyEvent): Boolean? {
        if (event.action == android.view.KeyEvent.ACTION_DOWN) {
            if (event.repeatCount == 0) {
                pending = key
                start = event.downTime
                long = false
            }
            if (pending == key && event.isLongPress) long = true
        } else if (pending == key && event.action == android.view.KeyEvent.ACTION_UP) {
            reset()
            if (!event.isCanceled) return long || event.eventTime - start >= android.view.ViewConfiguration.getLongPressTimeout()
        }
        return null
    }
}

@Composable
private fun LayoutPicker(state: MultiviewState, remote: Boolean, onChoose: (MultiviewLayout) -> Unit, onDismiss: () -> Unit) {
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        LayoutChoices(state, remote, onChoose, onDismiss)
    }
}

@Composable
internal fun LayoutChoices(state: MultiviewState, remote: Boolean, onChoose: (MultiviewLayout) -> Unit, onDismiss: () -> Unit) {
    val options = state.arrangements()
    val selected = options.indexOf(state.layout).coerceAtLeast(0)
    val first = remember { FocusRequester() }
    BoxWithConstraints(Modifier.fillMaxSize().onTouch(onDismiss).padding(22.dp), contentAlignment = Alignment.BottomCenter) {
        val width = ((maxWidth - 82.dp) / options.size).coerceIn(84.dp, 123.dp)
        Column(
            Modifier.clip(RoundedCornerShape(16.dp)).background(Color(0xF510161F)).onTouch {}.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.mv_arrange), color = Color.White, style = MaterialTheme.typography.titleMedium)
                Spacer(Modifier.width(24.dp))
                if (remote) Text(stringResource(R.string.mv_layout_help), color = Color(0xFFBEC9D9), style = MaterialTheme.typography.labelMedium)
            }
            OwnHighlight {
                // As high as the highest: some languages need two lines for a name.
                Row(
                    Modifier.horizontalScroll(rememberScrollState()).height(IntrinsicSize.Max),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    options.forEachIndexed { index, option ->
                        var focused by remember { mutableStateOf(false) }
                        val shape = RoundedCornerShape(9.dp)
                        val active = option == state.layout
                        val accent = MaterialTheme.colorScheme.primary
                        val colour = if (focused) MaterialTheme.colorScheme.onPrimary else Color.White
                        Column(
                            Modifier.width(width).fillMaxHeight()
                                .then(if (index == selected) Modifier.focusRequester(first) else Modifier)
                                .onFocusChanged { focused = it.isFocused }
                                .clip(shape)
                                .background(if (focused) accent else Color(0xFF263344))
                                .clickable { onChoose(option) }.padding(8.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            val tiles = state.withLayout(option).rectangles()
                            Canvas(Modifier.fillMaxWidth().aspectRatio(16f / 9f).background(Color(0xFF0B111A))) {
                                tiles.forEachIndexed { i, tile ->
                                    val origin = Offset(tile.left * size.width, tile.top * size.height)
                                    val bounds = Size(tile.width * size.width, tile.height * size.height)
                                    drawRect(Color(0xFF0B111A), origin, bounds)
                                    val gap = 1.dp.toPx()
                                    drawRect(
                                        if (i == state.focused) Color(0xFF75D9FF) else Color(0xFF8795A8),
                                        origin + Offset(gap, gap), Size(bounds.width - gap * 2, bounds.height - gap * 2),
                                    )
                                }
                            }
                            Spacer(Modifier.height(6.dp))
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                if (active) Icon(Icons.Default.Check, null, Modifier.size(14.dp), tint = colour)
                                Text(
                                    layoutLabel(option), color = colour, style = MaterialTheme.typography.labelMedium,
                                    textAlign = TextAlign.Center, maxLines = 2, overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
    LaunchedEffect(Unit) { first.requestFocus() }
}

@Composable
private fun layoutLabel(layout: MultiviewLayout): String = when (layout) {
    MultiviewLayout.PIP_SMALL -> stringResource(R.string.mv_small_label)
    MultiviewLayout.PIP_LARGE -> stringResource(R.string.mv_large_label)
    MultiviewLayout.SIDE_BY_SIDE -> "50 / 50"
    MultiviewLayout.LEFT_60 -> stringResource(R.string.mv_split_60)
    MultiviewLayout.RIGHT_60 -> stringResource(R.string.mv_split_40)
    MultiviewLayout.LEFT_70 -> stringResource(R.string.mv_split_70)
    MultiviewLayout.RIGHT_70 -> stringResource(R.string.mv_split_30)
    MultiviewLayout.STACKED -> stringResource(R.string.mv_layout_stacked)
    MultiviewLayout.THREE_EQUAL, MultiviewLayout.GRID_2X2 -> stringResource(R.string.mv_equal)
    MultiviewLayout.ONE_PLUS_TWO -> "1 + 2"
    MultiviewLayout.ONE_PLUS_THREE -> "1 + 3"
}

@Composable
private fun ChannelPickerDialog(
    onScreen: Set<Long>,
    rawNames: Boolean,
    onPick: (Long) -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val graph = remember { ServiceLocator.get(context) }
    var items by remember { mutableStateOf<List<PlaybackQueue.Item>?>(null) }
    LaunchedEffect(Unit) {
        // The list being browsed in the guide, when there is one, otherwise favourites — the same
        // lists the player zaps through, so the order is familiar — then every other channel.
        val all = graph.catalogRepository.listedChannels().filterNot { it.isAntenna }
            .map { PlaybackQueue.Item(it.id, it.shownName(rawNames), it.logoUrl, it.channelNumber) }
        val first = PlaybackQueue.items.filterNot { it.antenna }.ifEmpty {
            graph.catalogRepository.listedFavourites().filterNot { it.isAntenna }
                .map { PlaybackQueue.Item(it.id, it.shownName(rawNames), it.logoUrl, it.channelNumber) }
        }
        val firstIds = first.mapTo(HashSet()) { it.id }
        items = (first + all.filter { it.id !in firstIds }).take(PICKER_LIMIT)
    }
    MenuDialog(stringResource(R.string.mv_pick_channel), onDismiss, scrollable = false) { first ->
        val list = items
        when {
            list == null -> CircularProgressIndicator(Modifier.padding(16.dp))
            list.isEmpty() -> Text(stringResource(R.string.mv_no_channels), color = Color.White, modifier = Modifier.padding(8.dp))
            else -> {
                LazyColumn(Modifier.heightIn(max = 420.dp)) {
                    itemsIndexed(list, key = { _, item -> item.id }) { index, item ->
                        val label = listOfNotNull(item.number?.toString(), item.name).joinToString("  ")
                        MenuRow(
                            label,
                            focusRequester = if (index == 0) first else null,
                            selected = item.id in onScreen,
                            trailing = if (item.id in onScreen) stringResource(R.string.mv_on_screen) else null,
                        ) { onPick(item.id) }
                    }
                }
                // The window is open before the list has come out of the database.
                LaunchedEffect(Unit) { first.focusWhenReady() }
            }
        }
    }
}

@Composable
private fun SaveDialog(initial: String, onSave: (String) -> Unit, onDismiss: () -> Unit) {
    var name by remember { mutableStateOf(initial) }
    val save = remember { FocusRequester() }
    MenuDialog(stringResource(R.string.mv_save), onDismiss) { first ->
        RemoteTextField(
            value = name,
            onValueChange = { name = it },
            label = { Text(stringResource(R.string.mv_name)) },
            singleLine = true,
            // Cancel lies nearer to the middle of the box, and Down would go there.
            modifier = Modifier.fillMaxWidth().focusRequester(first).focusProperties { if (name.isNotBlank()) down = save },
        )
        Spacer(Modifier.height(12.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Button(onClick = { onSave(name) }, enabled = name.isNotBlank(), modifier = Modifier.focusRequester(save)) {
                Text(stringResource(R.string.common_save))
            }
            OutlinedButton(onClick = onDismiss) { Text(stringResource(R.string.common_cancel)) }
        }
    }
}

@Composable
private fun SavedDialog(
    store: MultiviewStore,
    onLoad: (app.opentv.multiview.SavedMultiview) -> Unit,
    onDismiss: () -> Unit,
) {
    val saved by store.saved.collectAsState()
    MenuDialog(stringResource(R.string.mv_saved), onDismiss) { first ->
        saved.forEachIndexed { index, entry ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.weight(1f)) {
                    MenuRow(entry.name, if (index == 0) first else null) { onLoad(entry) }
                }
                Spacer(Modifier.width(8.dp))
                OutlinedButton(onClick = { store.delete(entry.name) }) { Text(stringResource(R.string.common_delete)) }
            }
        }
        if (saved.isEmpty()) MenuRow(stringResource(R.string.common_cancel), first, onClick = onDismiss)
    }
}

/** These dialogs fill the screen, so that a touch beside the box has to be told from one on it. */
@Composable
private fun Modifier.onTouch(action: () -> Unit): Modifier {
    val then by rememberUpdatedState(action)
    return pointerInput(Unit) { detectTapGestures { then() } }
}

@Composable
private fun MenuDialog(
    title: String,
    onDismiss: () -> Unit,
    scrollable: Boolean = true,
    side: Boolean = false,
    content: @Composable (first: FocusRequester) -> Unit,
) {
    val first = remember { FocusRequester() }
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = !side)) {
        Box(if (side) Modifier.fillMaxSize().onTouch(onDismiss).padding(18.dp) else Modifier, contentAlignment = Alignment.CenterEnd) {
        Column(
            Modifier
                .widthIn(max = if (side) 358.dp else 520.dp)
                .clip(RoundedCornerShape(16.dp))
                .background(Color(0xF0101418))
                .onTouch {}
                .padding(16.dp)
                .then(if (scrollable) Modifier.verticalScroll(rememberScrollState()) else Modifier),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(title, style = MaterialTheme.typography.titleMedium, color = Color.White.copy(alpha = 0.75f))
            Spacer(Modifier.height(6.dp))
            content(first)
        }
        }
        // As soon as it is there. A moment later, a key pressed in between would have been for nothing.
        LaunchedEffect(Unit) { first.focusWhenReady() }
    }
}

@Composable
private fun MenuRow(
    label: String,
    focusRequester: FocusRequester? = null,
    selected: Boolean = false,
    trailing: String? = null,
    onClick: () -> Unit,
) = OwnHighlight {
    var focused by remember { mutableStateOf(false) }
    Row(
        Modifier
            .fillMaxWidth()
            .then(if (focusRequester != null) Modifier.focusRequester(focusRequester) else Modifier)
            .onFocusChanged { focused = it.isFocused }
            .clip(RoundedCornerShape(10.dp))
            .background(if (focused) MaterialTheme.colorScheme.primary else Color.White.copy(alpha = 0.07f))
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val fg = if (focused) MaterialTheme.colorScheme.onPrimary else Color.White
        Text(label, color = fg, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
        if (trailing != null) {
            Text(trailing, color = fg.copy(alpha = 0.7f), style = MaterialTheme.typography.labelMedium)
            Spacer(Modifier.width(6.dp))
        }
        if (selected) Icon(Icons.Filled.Check, contentDescription = stringResource(R.string.common_selected), tint = fg)
    }
}

private const val PICKER_LIMIT = 5_000
