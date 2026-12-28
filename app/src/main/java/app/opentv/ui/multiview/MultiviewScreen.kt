/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.ui.multiview

import android.view.SurfaceView
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.annotation.OptIn
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.absoluteOffset
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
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
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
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
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient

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
    val pool = remember { TilePlayers(context, scope, graph.streamingHttpClient, graph.sound) }
    val playlistMode by settings.playlistMode.collectAsState()
    val savedLayouts by store.saved.collectAsState()
    val invertChannelKeys by settings.invertChannelKeys.collectAsState()
    val rawNames = playlistMode == AppSettings.PlaylistMode.ORIGINAL

    var state by remember { mutableStateOf(store.last().fittedTo(maxTiles)) }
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

    suspend fun tune(controller: PlayerController, channel: Channel) {
        // A PIN-locked channel (issue #126) stays dark in a tile: there is no PIN pad per tile.
        if (graph.settings.needsPin(channel)) return
        val source = graph.sourceRepository.byId(channel.sourceId)
        controller.play(
            graph.catalogRepository.liveRequest(channel, source, title = channel.shownName(rawNames)),
            debounce = false,
        )
    }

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
            if (channel == null) {
                gone += id
                continue
            }
            if (!pool.has(id)) {
                val controller = pool.acquire(id)
                controller.audible = false
                // The tile's limit goes on before the stream is opened, so the first rendition
                // picked is already the tile's size rather than full HD switched down later.
                applyCap(controller, state.channelIds.indexOf(id))
                tune(controller, channel)
            }
        }
        if (gone.isNotEmpty()) {
            update(state.copy(channelIds = state.channelIds - gone.toSet()).fittedTo(maxTiles))
        }
        applyAudio()
    }
    LaunchedEffect(soundId) { applyAudio() }

    LaunchedEffect(dialog) {
        if (dialog == MvDialog.None) runCatching { rootFocus.requestFocus() }
    }

    // Only load a fallback queue when a channel key is used outside a guide session.
    var stepping by remember { mutableStateOf(false) }
    fun stepChannel(forward: Boolean) {
        if (stepping || swapFrom != null || state.count == 0) return
        val before = state
        stepping = true
        scope.launch {
            try {
                val queue = PlaybackQueue.items.map { it.id }.ifEmpty {
                    graph.catalogRepository.listedChannels().map { it.id }
                }
                val next = before.stepChannel(queue, forward)
                if (next != before && started && state == before && dialog == MvDialog.None && swapFrom == null) {
                    update(next)
                }
            } finally {
                stepping = false
            }
        }
    }

    fun handleBack() {
        when {
            swapFrom != null -> swapFrom = null
            zoomed -> zoomed = false
            else -> onBack()
        }
    }
    BackHandler(enabled = dialog == MvDialog.None) { handleBack() }

    fun activate(index: Int) {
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

    val hasInset = state.layout?.insetSize != null
    val pip = hasInset && !zoomed
    // Leave the full picture unobstructed once the viewer has picked a channel.
    var showPipLabels by remember { mutableStateOf(true) }
    LaunchedEffect(pip, state, dialog, swapFrom) {
        showPipLabels = true
        if (pip && dialog == MvDialog.None && swapFrom == null) {
            delay(3_000)
            showPipLabels = false
        }
    }

    BoxWithConstraints(
        Modifier
            .fillMaxSize()
            .background(Color.Black)
            .onPreviewKeyEvent { event ->
                if (dialog != MvDialog.None) return@onPreviewKeyEvent false
                if (event.key == Key.Back || event.key == Key.Escape) {
                    if (event.type == KeyEventType.KeyUp) handleBack()
                    return@onPreviewKeyEvent true
                }
                if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                val direction = when (event.key) {
                    Key.DirectionUp -> MoveDirection.UP
                    Key.DirectionDown -> MoveDirection.DOWN
                    Key.DirectionLeft -> MoveDirection.LEFT
                    Key.DirectionRight -> MoveDirection.RIGHT
                    else -> null
                }
                when {
                    event.key == Key.ChannelUp || event.key == Key.PageUp ||
                        event.key == Key.ChannelDown || event.key == Key.PageDown -> {
                        val up = event.key == Key.ChannelUp || event.key == Key.PageUp
                        if (event.nativeKeyEvent.repeatCount == 0) stepChannel(up != invertChannelKeys)
                        true
                    }
                    direction != null -> {
                        if (!zoomed) state = state.move(direction)
                        true
                    }
                    event.key == Key.DirectionCenter || event.key == Key.Enter || event.key == Key.NumPadEnter -> {
                        if (state.count == 0) dialog = MvDialog.Picker(replaceIndex = null)
                        else activate(state.focused)
                        true
                    }
                    event.key == Key.Menu || event.key == Key.Info -> {
                        dialog = if (state.count == 0) MvDialog.Picker(null) else MvDialog.TileMenu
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
            state.layout != null -> state.layout!!.tiles(state.corner)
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
                    showLabels = !zoomed && (!pip || showPipLabels),
                    pip = pip,
                    inset = inset,
                    // Keep even long channel names clear of either lower corner.
                    labelAtTop = pip && !inset && !state.corner.top,
                    onTap = { activate(index) },
                    onLongPress = { state = state.copy(focused = index); dialog = MvDialog.TileMenu },
                    modifier = (if (pip) {
                        Modifier.align(AbsoluteAlignment.TopLeft)
                            .absoluteOffset(maxWidth * rect.left, maxHeight * rect.top)
                    } else {
                        Modifier.offset(maxWidth * rect.left, maxHeight * rect.top)
                    })
                        .size(maxWidth * rect.width, maxHeight * rect.height),
                )
            }
        }

        if (state.count == 0) {
            EmptyMultiview(
                maxTiles = maxTiles,
                hasSaved = savedLayouts.isNotEmpty(),
                onAdd = { dialog = MvDialog.Picker(null) },
                onOpenSaved = { dialog = MvDialog.Saved },
                modifier = Modifier.align(Alignment.Center),
            )
        }

        if (swapFrom != null) {
            Hint(stringResource(R.string.mv_swap_hint), Modifier.align(Alignment.TopCenter).padding(top = 16.dp))
        }
    }

    when (val open = dialog) {
        MvDialog.None -> Unit
        MvDialog.TileMenu -> {
            val focusedId = state.channelIds.getOrNull(state.focused)
            TileMenu(
                title = stringResource(
                    R.string.mv_menu_title,
                    state.focused + 1,
                    focusedId?.let { channels[it]?.shownName(rawNames) }.orEmpty(),
                ),
                state = state,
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
                onLayout = { update(state.withLayout(it)); zoomed = false; dialog = MvDialog.None },
                onMoveInset = { update(state.copy(corner = state.corner.next())); dialog = MvDialog.None },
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
                // Short buffers: four deep live buffers is more memory than a TV box has to spare,
                // and a tile is not where a viewer notices the odd stall.
                preview = true,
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
    showLabels: Boolean,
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
                    focused && showLabels -> Modifier.border(3.dp, accent)
                    pip && inset -> Modifier.border(1.dp, Color.White.copy(alpha = 0.7f))
                    else -> Modifier
                },
            )
            .pointerInput(Unit) { detectTapGestures(onTap = { tap() }, onLongPress = { longPress() }) },
    ) {
        AndroidView(
            modifier = Modifier.fillMaxSize().padding(if (pip) 0.dp else 3.dp),
            factory = { ctx ->
                PlayerView(ctx).apply {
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
                        if (tileState.refused) tileState.message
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

        if (showLabels && name.isNotEmpty()) {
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
    modifier: Modifier = Modifier,
) {
    val first = remember { FocusRequester() }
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
    onLayout: (MultiviewLayout) -> Unit,
    onMoveInset: () -> Unit,
    onSave: () -> Unit,
    onOpenSaved: () -> Unit,
    onDismiss: () -> Unit,
) {
    MenuDialog(title, onDismiss) { first ->
        if (state.count >= 2) {
            MenuRow(stringResource(if (zoomed) R.string.mv_exit_full_screen else R.string.mv_full_screen), first, onClick = onZoom)
        }
        MenuRow(stringResource(R.string.mv_open_player), if (state.count < 2) first else null, onClick = onOpenPlayer)
        if (state.count >= 2) {
            MenuRow(stringResource(if (pinned) R.string.mv_follow_focus else R.string.mv_pin_audio), onClick = onTogglePin)
        }
        if (state.count >= 2 && !zoomed) MenuRow(stringResource(R.string.mv_swap), onClick = onSwap)
        MenuRow(stringResource(R.string.mv_change_channel), onClick = onChange)
        MenuRow(stringResource(R.string.mv_remove), onClick = onRemove)
        if (canAdd) MenuRow(stringResource(R.string.mv_add_channel), onClick = onAdd)
        MultiviewLayout.optionsFor(state.count).takeIf { it.size > 1 }?.forEach { layout ->
            MenuRow(layoutLabel(layout), selected = layout == state.layout) { onLayout(layout) }
        }
        if (!zoomed && state.layout?.insetSize != null) {
            MenuRow(stringResource(R.string.mv_move_inset), onClick = onMoveInset)
        }
        MenuRow(stringResource(R.string.mv_save), onClick = onSave)
        if (hasSaved) MenuRow(stringResource(R.string.mv_saved), onClick = onOpenSaved)
        MenuRow(stringResource(R.string.common_cancel), onClick = onDismiss)
    }
}

@Composable
private fun layoutLabel(layout: MultiviewLayout): String = stringResource(
    when (layout) {
        MultiviewLayout.PIP_SMALL -> R.string.mv_pip_small
        MultiviewLayout.PIP_LARGE -> R.string.mv_pip_large
        MultiviewLayout.SIDE_BY_SIDE -> R.string.mv_layout_side_by_side
        MultiviewLayout.LEFT_60 -> R.string.mv_split_60
        MultiviewLayout.RIGHT_60 -> R.string.mv_split_40
        MultiviewLayout.LEFT_70 -> R.string.mv_split_70
        MultiviewLayout.RIGHT_70 -> R.string.mv_split_30
        MultiviewLayout.STACKED -> R.string.mv_layout_stacked
        MultiviewLayout.ONE_PLUS_TWO -> R.string.mv_layout_one_plus_two
        MultiviewLayout.ONE_PLUS_THREE -> R.string.mv_layout_one_plus_three
        MultiviewLayout.GRID_2X2 -> R.string.mv_layout_grid
    },
)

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
        val all = graph.catalogRepository.listedChannels()
            .map { PlaybackQueue.Item(it.id, it.shownName(rawNames), it.logoUrl, it.channelNumber) }
        val first = PlaybackQueue.items.ifEmpty {
            graph.catalogRepository.listedFavourites()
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
            else -> LazyColumn(Modifier.heightIn(max = 420.dp)) {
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
        }
    }
}

@Composable
private fun SaveDialog(initial: String, onSave: (String) -> Unit, onDismiss: () -> Unit) {
    var name by remember { mutableStateOf(initial) }
    MenuDialog(stringResource(R.string.mv_save), onDismiss) { first ->
        RemoteTextField(
            value = name,
            onValueChange = { name = it },
            label = { Text(stringResource(R.string.mv_name)) },
            singleLine = true,
            modifier = Modifier.fillMaxWidth().focusRequester(first),
        )
        Spacer(Modifier.height(12.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Button(onClick = { onSave(name) }, enabled = name.isNotBlank()) { Text(stringResource(R.string.common_save)) }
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

@Composable
private fun MenuDialog(
    title: String,
    onDismiss: () -> Unit,
    scrollable: Boolean = true,
    content: @Composable (first: FocusRequester) -> Unit,
) {
    val first = remember { FocusRequester() }
    Dialog(onDismissRequest = onDismiss) {
        Column(
            Modifier
                .widthIn(max = 520.dp)
                .clip(RoundedCornerShape(16.dp))
                .background(Color(0xF0101418))
                .padding(16.dp)
                .then(if (scrollable) Modifier.verticalScroll(rememberScrollState()) else Modifier),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(title, style = MaterialTheme.typography.titleMedium, color = Color.White.copy(alpha = 0.75f))
            Spacer(Modifier.height(6.dp))
            content(first)
        }
    }
    LaunchedEffect(Unit) {
        kotlinx.coroutines.delay(60)
        runCatching { first.requestFocus() }
    }
}

@Composable
private fun MenuRow(
    label: String,
    focusRequester: FocusRequester? = null,
    selected: Boolean = false,
    trailing: String? = null,
    onClick: () -> Unit,
) {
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
