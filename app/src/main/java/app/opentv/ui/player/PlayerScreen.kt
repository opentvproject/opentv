/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
@file:kotlin.OptIn(ExperimentalTextApi::class)

package app.opentv.ui.player

import app.opentv.data.antenna.isAntenna
import android.view.WindowManager
import android.widget.TextClock
import androidx.activity.compose.BackHandler
import androidx.annotation.OptIn
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.AspectRatio
import androidx.compose.material.icons.filled.Dialpad
import androidx.compose.material.icons.filled.SwapHoriz
import androidx.compose.material.icons.filled.Audiotrack
import androidx.compose.material.icons.filled.Cast
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.FastForward
import androidx.compose.material.icons.filled.FastRewind
import androidx.compose.material.icons.filled.FiberManualRecord
import androidx.compose.material.icons.filled.GridView
import androidx.compose.material.icons.filled.HighQuality
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PictureInPictureAlt
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.Subtitles
import androidx.compose.material.icons.outlined.StarOutline
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.C
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.AspectRatioFrameLayout
import app.opentv.R
import app.opentv.core.AppSettings
import app.opentv.core.LiveTool
import app.opentv.core.PlayerAction
import app.opentv.core.PlayerButton
import app.opentv.core.PlayerPress
import app.opentv.core.ServiceLocator
import app.opentv.core.isTelevisionDevice
import app.opentv.core.SleepTimer
import app.opentv.core.findActivity
import app.opentv.core.requestIgnoreBatteryOptimizations
import app.opentv.data.model.Channel
import app.opentv.data.model.Programme
import app.opentv.data.model.shownName
import app.opentv.diagnostics.StreamHealthRecorder
import app.opentv.diagnostics.StreamSuggestion
import app.opentv.player.PlaybackQueue
import app.opentv.player.PlayerController
import app.opentv.player.applyLook
import app.opentv.player.LivePlaybackSession
import app.opentv.player.liveRequest
import app.opentv.ui.RecordingBackgroundDialog
import app.opentv.ui.RecordingBackgroundPrompt
import app.opentv.ui.focusWhenReady
import app.opentv.ui.isVolumeKey
import coil3.compose.AsyncImage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Locale

/**
 * Full-screen live playback.
 *
 * The video fills the screen with no permanent controls. A control bar at the bottom holds
 * transport (play/pause, rewind, forward), and pickers for subtitles, audio, quality and aspect
 * ratio. An explicit back button appears at the top start while the controls are visible.
 * The controls hide after a few seconds, leaving the picture clear.
 *
 * Subtitles and audio come from the actual tracks in the stream ([PlayerController.tracks]) and
 * are selected explicitly — that is the fix for "captions on but nothing shows", which happens
 * when the renderer is merely enabled and left to guess a language.
 */
@OptIn(UnstableApi::class)
@Composable
fun PlayerScreen(
    channelId: Long?,
    /** The channel to play, or one stepped to, is a radio station, which has a screen of its own. */
    onOpenStation: (Channel) -> Unit,
    onBack: () -> Unit,
    /** Another value each time a reminder asks for [channelId], as the viewer may have gone on from it since. */
    asked: Long = 0,
) {
    // Full-screen video on a phone is watched sideways; rotation is handed back on the way out.
    app.opentv.ui.LandscapeOnPhones()
    app.opentv.ui.HideSystemBars()

    val context = LocalContext.current
    val view = LocalView.current
    val graph = remember { ServiceLocator.get(context) }
    val settings = remember { graph.settings }
    val scope = remember { CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate) }
    val subtitlesDefault by settings.subtitlesEnabled.collectAsState()
    val liveSession = remember { graph.livePlaybackSession }
    val controller = liveSession.controller
    val recorder = liveSession.recorder
    val samples = recorder.live.collectAsState()
    val liveStats = remember(samples) { PlayerStats(samples) }
    val statsOverlay by settings.statsOverlayEnabled.collectAsState()
    val autoSwitch by settings.autoSwitchOnBuffering.collectAsState()
    val networkState by controller.state.collectAsState()
    var antennaChannel by remember { mutableStateOf<Channel?>(null) }
    var playbackJob by remember { mutableStateOf<Job?>(null) }
    // Whether anybody can see the channel. Nothing starts to play while nobody can: see [WhenOutOfSight].
    val inSight = remember { MutableStateFlow(true) }
    val pageSeen = rememberPageSeen()

    /** Waits until somebody is there, and for ever if this page has made way for a recording by then. */
    suspend fun untilSeen() {
        if (inSight.value) return
        inSight.first { it }
        pageSeen()
    }
    val state = antennaChannel?.let { PlayerController.State.Playing(it.shownName) } ?: networkState
    val tracks by controller.tracks.collectAsState()
    // What's recording right now, so the Record button can show as armed for this channel.
    val activeRecordings by graph.recordingRepository.observeActive().collectAsState(initial = emptyList())
    // Settings → Recordings can switch recording off; the Record chip then goes from the bar.
    val recordingEnabled by settings.recordingEnabled.collectAsState()

    // Pause and rewind live TV: the stream's own window when it has one, a local buffer otherwise.
    val timeshiftEnabled by settings.livePauseEnabled.collectAsState()
    val timeshift = remember {
        app.opentv.player.timeshift.TimeshiftController(
            context = context.applicationContext,
            controller = controller,
            httpClient = graph.streamingHttpClient,
            scope = scope,
            enabled = { settings.livePauseEnabled.value },
            bufferMillis = { settings.timeshiftMinutes.value * 60_000L },
        )
    }
    val timeshiftStatus by timeshift.status.collectAsState()
    val timeshiftFailures by timeshift.failures.collectAsState()

    // Hold the screen awake while the player is on screen: shared with the guide's preview, films
    // and Multiview, so one screen leaving never lets go of it for the one arriving (#136).
    app.opentv.core.KeepScreenAwake()
    // A tuner's channel has a rate of its own, and the last stream's is let go of for it.
    if (antennaChannel == null) AutoFrameRate(controller.player)

    DisposableEffect(Unit) {
        liveSession.attach(LivePlaybackSession.Surface.PLAYER)
        onDispose {
            timeshift.release()
            liveSession.detach(LivePlaybackSession.Surface.PLAYER)
            // Why it didn't work on a television is nothing for the next page to say.
            graph.castManager.dismissFailure()
            scope.cancel()
        }
    }

    var variants by remember { mutableStateOf<List<Channel>>(emptyList()) }
    var currentId by remember { mutableStateOf<Long?>(null) }
    // The row of the browsing list that is playing. Differs from [currentId] once the viewer (or
    // the buffering rescue) has moved to another copy of the channel, which has its own id and no
    // row of its own — channel up/down must still step from the row they were on.
    var queueId by remember { mutableStateOf<Long?>(null) }
    // The route still names the first channel even if the viewer has since zapped.
    // Keep the actual stream and its queue row on this back-stack entry only.
    var multiviewReturn by rememberSaveable(channelId, asked) { mutableStateOf<LongArray?>(null) }
    // A better copy of the struggling channel, on offer until taken, dismissed or timed out.
    var suggestion by remember { mutableStateOf<StreamSuggestion?>(null) }
    // Set briefly after the app changed copy by itself, so the change is explained.
    var switchedTo by remember { mutableStateOf<String?>(null) }
    // The copy the app moved away from by itself, for as long as OK can still take the viewer back.
    var switchedFrom by remember { mutableStateOf<Channel?>(null) }
    // Each channel gets one offer per visit to the player: a suggestion that keeps coming back
    // after being ignored is nagging, and an automatic switch that can repeat is a loop.
    val offered = remember { HashSet<Long>() }
    // The channel we were on before this one — powers the "Last channel" recall in the list.
    var previousId by remember { mutableStateOf<Long?>(null) }
    // Digits typed on the remote accumulate here, then jump to that channel number after a beat.
    var numberEntry by remember { mutableStateOf("") }
    // The on-screen number pad, for touch screens and remotes with no digit keys.
    var numberPadVisible by remember { mutableStateOf(false) }
    var paused by remember { mutableStateOf(false) }
    LaunchedEffect(timeshiftFailures) {
        if (timeshiftFailures > 0) {
            // It is playing again, live.
            paused = false
            android.widget.Toast.makeText(context, context.getString(R.string.ts_failed), android.widget.Toast.LENGTH_LONG).show()
        }
    }
    // The PIN-locked channel waiting for its PIN, and whether the PIN pad is up for it (#126).
    var lockedChannel by remember { mutableStateOf<Channel?>(null) }
    var pinPromptVisible by remember { mutableStateOf(false) }
    var resizeMode by remember { mutableIntStateOf(settings.playerResizeMode.value) }

    var controlsVisible by remember { mutableStateOf(true) }

    // ---- Channel banner ----------------------------------------------------------------
    // The channel the banner is describing, and the guide data for it. [bannerChannelId] is set
    // synchronously on every switch so the banner is on screen before anything touches the
    // network; the programme fields fill in a moment later.
    var bannerChannelId by remember { mutableStateOf<Long?>(null) }
    var bannerItem by remember { mutableStateOf<PlaybackQueue.Item?>(null) }
    var bannerNow by remember { mutableStateOf<Programme?>(null) }
    var bannerNext by remember { mutableStateOf<Programme?>(null) }
    var bannerResolvedChannel by remember { mutableStateOf<Long?>(null) }
    var bannerResolvedMinute by remember { mutableLongStateOf(Long.MIN_VALUE) }
    var bannerVisible by remember { mutableStateOf(false) }
    var infoExpanded by remember { mutableStateOf(false) }
    var bannerInteraction by remember { mutableIntStateOf(0) }
    // Drives the now/next progress bar. Ticked only while the banner is up.
    var clockMillis by remember { mutableLongStateOf(System.currentTimeMillis()) }
    var panel by remember { mutableStateOf(Panel.NONE) }
    // The sheet down the side for subtitle and sound adjustments, when it is open.
    var tuning by remember { mutableStateOf<TuningPage?>(null) }
    val subtitleLook by settings.subtitleLook.collectAsState()
    var channelListVisible by remember { mutableStateOf(false) }
    var interaction by remember { mutableIntStateOf(0) }
    // "2:35 behind live" on its own, after a skip with the bar closed. Each skip restarts its timer.
    var skipLineVisible by remember { mutableStateOf(false) }
    var skipCount by remember { mutableIntStateOf(0) }
    // Offered once per session the first time the user records here while OpenTV isn't exempt from
    // battery optimisation, so the capture survives the screen sleeping. Never blocks recording.
    var showBackgroundPrompt by remember { mutableStateOf(false) }

    // Picture-in-picture. While the player is on it is "eligible" to shrink to a floating window
    // (pressing Home does it, handled in MainActivity); [inPip] drives hiding all the chrome.
    val inPip by app.opentv.core.PipState.inPip.collectAsState()
    val pipSupported = remember {
        android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O &&
            context.packageManager.hasSystemFeature(
                android.content.pm.PackageManager.FEATURE_PICTURE_IN_PICTURE,
            )
    }
    DisposableEffect(Unit) {
        app.opentv.core.PipState.eligible = true
        onDispose {
            app.opentv.core.PipState.eligible = false
            app.opentv.core.PipState.isPlaying = false
        }
    }
    // What a TV tuner shows is only right in its full size.
    LaunchedEffect(paused, antennaChannel == null) { app.opentv.core.PipState.isPlaying = !paused && antennaChannel == null }
    val multiviewAvailable = remember { app.opentv.multiview.MultiviewCapability.maxTiles(context) >= 2 }
    // Casting is for phones and tablets: a television is already the big screen.
    val castAvailable = remember { !context.isTelevisionDevice() }
    val appMode by settings.appMode.collectAsState()
    val isTelevision = appMode == AppSettings.AppMode.TV
    val castManager = remember { graph.castManager }
    val castState by castManager.state.collectAsState()
    var castPickerVisible by remember { mutableStateOf(false) }
    val castSheet = remember { app.opentv.ui.cast.CastSheet() }
    val barFocus = remember { FocusRequester() }
    val panelFocus = remember { FocusRequester() }
    val rootFocus = remember { FocusRequester() }
    val listFocus = remember { FocusRequester() }

    val invertChannelKeys by settings.invertChannelKeys.collectAsState()
    val playerButtons by settings.playerButtons.collectAsState()
    val playerHolds by settings.playerHolds.collectAsState()
    var pendingPress by remember { mutableStateOf<PlayerPress?>(null) }

    // The channel list you were browsing, for channel up/down and the in-player list.
    // Reactive so it updates if loaded asynchronously or restored on boot.
    var queue by remember { mutableStateOf(PlaybackQueue.items) }
    // The numbers to be shown are the ones that can be typed: see [ZapPolicy.label].
    val channelNumbers by settings.channelNumbers.collectAsState()
    val goesRound by settings.guideGoesRound.collectAsState()
    val countsPlaces = remember(queue) { ZapPolicy.countsPlaces(queue) { it.number } }

    fun reveal() {
        // A PIN-locked channel has nothing to control, and its bar would offer Record (#126).
        if (lockedChannel != null) return
        tuning = null
        controlsVisible = true
        // One thing at the bottom of the screen at a time. The control bar already names the
        // channel, so a banner behind it would just be the same text twice.
        bannerVisible = false
        infoExpanded = false
        interaction++
    }

    /**
     * Flashes the channel banner for [id], optionally straight into its expanded form.
     *
     * Called with the *target* channel on a zap, before the tune is even requested — that is what
     * makes the banner instant and lets the user keep zapping without waiting for pictures.
     */
    fun showBanner(id: Long?, expand: Boolean = false) {
        if (id == null) return
        // Clear stale programme text when the channel actually changes, so the banner never shows
        // the previous channel's programme against the new channel's name.
        if (bannerChannelId != id) {
            bannerResolvedChannel = null
            bannerNow = null
            bannerNext = null
        }
        bannerChannelId = id
        bannerVisible = true
        if (expand) infoExpanded = true
        controlsVisible = false
        panel = Panel.NONE
        tuning = null
        clockMillis = System.currentTimeMillis()
        bannerInteraction++
    }

    // The television picked a moment ago; the next tune goes there.
    var castTarget by remember { mutableStateOf<app.opentv.cast.CastDevice?>(null) }

    fun tuneTo(channel: Channel, debounce: Boolean = false) {
        playbackJob?.cancel()
        antennaChannel = null
        currentId = channel.id
        paused = false
        settings.noteLastChannel(channel.id, chosen = queueId ?: channel.id)
        // A PIN-locked channel (issue #126) shows nothing until the PIN is given. Tuning anything
        // else locks the last unlocked channel again.
        settings.noteTuned(channel.id)
        if (settings.needsPin(channel)) {
            timeshift.leave()
            liveSession.stop()
            lockedChannel = channel
            pinPromptVisible = true
            controlsVisible = false
            return
        }
        lockedChannel = null
        pinPromptVisible = false
        playbackJob = scope.launch {
            untilSeen()
            if (channel.isAntenna) {
                timeshift.leave()
                liveSession.stop()
                castTarget = null
                if (debounce) delay(settings.zapDelayMillis.value.toLong())
                antennaChannel = channel
                return@launch
            }
            val source = graph.sourceRepository.byId(channel.sourceId)
            val request = graph.catalogRepository.liveRequest(
                channel, source,
                title = channel.shownName(settings.playlistMode.value == AppSettings.PlaylistMode.ORIGINAL),
                decoder = settings.decoderFor(channel),
            )
            // While casting, changing channel changes it on the television, not here. This player
            // stays off so the two never compete for the provider's connections.
            val castTo = castTarget ?: castManager.activeDevice
            castTarget = null
            if (castTo != null) {
                timeshift.leave()
                liveSession.stop()
                castManager.cast(
                    castTo,
                    app.opentv.cast.CastRequest(
                        rawUrl = request.url,
                        title = request.title,
                        defaultUserAgent = request.userAgent,
                        live = true,
                        served = request.served,
                    ),
                )
                return@launch
            }
            // Before the tune, so a buffer of the previous channel is gone before the new one plays.
            timeshift.onTuned(request)
            liveSession.play(
                request,
                debounce = debounce,
                // The viewer's zap delay (Settings → Live TV); a deliberate pick never waits.
                debounceMillis = if (debounce) settings.zapDelayMillis.value.toLong() else null,
            )
        }
    }

    /** Whether [channel] is to be heard on the radio's screen: any station, unless it is being cast. */
    fun belongsToRadio(channel: Channel): Boolean =
        channel.radio && castTarget == null && castManager.activeDevice == null

    var tuneJob by remember { mutableStateOf<Job?>(null) }

    fun playChannelId(id: Long, debounce: Boolean = false) {
        // Remember where we came from so "Last channel" can bounce straight back. Quality switches
        // go through tuneTo directly, so they never count as a channel change here.
        (queueId ?: currentId)?.let { if (it != id) previousId = it }
        queueId = id
        tuneJob?.cancel()
        tuneJob = scope.launch {
            val channel = graph.catalogRepository.channel(id) ?: return@launch
            if (belongsToRadio(channel)) {
                // The viewer may be on the way past it: the same pause as before tuning.
                if (debounce) delay(settings.zapDelayMillis.value.toLong())
                onOpenStation(channel)
                return@launch
            }
            // The copy that has been measured to play best, when optimising has anything to say.
            val pick = graph.diagnostics.preferredCopy(channel)
            val list = graph.catalogRepository.variants(pick)
            variants = if (list.none { it.id == pick.id }) list + pick else list
            tuneTo(pick, debounce)
        }
    }

    /** Finds the 0-based index of the currently active channel in [queue], resolving variants and names. */
    fun findCurrentIndex(): Int {
        if (queue.isEmpty()) return -1
        val targetId = queueId ?: currentId ?: channelId
        // 1. Direct ID match
        val direct = PlaybackQueue.indexOf(queue, targetId)
        if (direct >= 0) return direct

        // 2. Match against any quality variant of the current channel
        val variantIds = variants.map { it.id }.toSet()
        val variantMatch = PlaybackQueue.indexOfAny(queue, variantIds)
        if (variantMatch >= 0) return variantMatch

        // 3. Fallback: match by channel number or name
        val currentChannel = variants.firstOrNull { it.id == targetId }
        if (currentChannel != null) {
            val byNumber = currentChannel.channelNumber?.let { num ->
                queue.indexOfFirst { it.number == num }
            } ?: -1
            if (byNumber >= 0) return byNumber

            val byName = queue.indexOfFirst {
                it.name.equals(currentChannel.name, ignoreCase = true) ||
                it.name.equals(currentChannel.displayName, ignoreCase = true)
            }
            if (byName >= 0) return byName
        }
        return -1
    }

    /**
     * The Favourites list as the channel list, for a player that opened without one (straight into
     * the last channel at launch). Null unless the user asked for Live TV to open on Favourites and
     * [channel] is one of them: zapping needs the channel on screen to be in its own list.
     */
    suspend fun startupFavourites(channel: Channel): List<Channel>? {
        if (!settings.startOnFavourites.value) return null
        val favourites = graph.catalogRepository.run { onceEach(listedFavourites(), channel) }
        return favourites.takeIf { list -> list.any { it.id == channel.id } }
    }

    /** What up and down go through when the player was opened without a list. */
    suspend fun channelsAround(channel: Channel): List<Channel> = withContext(Dispatchers.IO) {
        startupFavourites(channel) ?: graph.catalogRepository.listedWith(channel)
    }

    val dead = remember { DeadChannels() }

    fun zapBy(delta: Int, debounce: Boolean = true) {
        if (queue.isEmpty()) return
        dead.walks(delta)
        val cur = findCurrentIndex()
        if (cur < 0) {
            // Channel not in current queue (e.g. queue was for another category or empty).
            // Fetch playlist channels from DB rather than arbitrarily jumping to 0.
            scope.launch {
                val targetId = queueId ?: currentId ?: channelId ?: return@launch
                val channel = graph.catalogRepository.channel(targetId) ?: return@launch
                val rawNames = (settings.playlistMode.value == AppSettings.PlaylistMode.ORIGINAL)
                val channels = channelsAround(channel)
                if (channels.isNotEmpty()) {
                    val newItems = channels.map {
                        PlaybackQueue.Item(it.id, it.shownName(rawNames), it.logoUrl, it.channelNumber, it.isAntenna)
                    }
                    queue = newItems
                    PlaybackQueue.items = newItems
                    val newCur = PlaybackQueue.indexOf(newItems, channel.id)
                    if (newCur >= 0) {
                        val next = (newCur + delta).mod(newItems.size)
                        showBanner(newItems[next].id)
                        playChannelId(newItems[next].id, debounce)
                    }
                }
            }
            return
        }

        // Wraps round, like a TV: up from the first channel lands on the last.
        val next = (cur + delta).mod(queue.size)
        if (next == cur) return
        // Banner first and synchronously — it paints on this frame, from the in-memory queue.
        showBanner(queue[next].id)
        // Debounced tune: hold channel-up through ten channels and only the one you settle on is
        // actually opened. Without this, fast zapping starts (and abandons) a stream per channel,
        // which is what makes surfing feel like wading on a cheap box.
        playChannelId(queue[next].id, debounce)
    }

    /** Moves to another copy of the channel that is on, keeping the viewer's place in the list. */
    fun switchCopy(target: StreamSuggestion) {
        suggestion = null
        switchedFrom = null
        // Said out loud whether the viewer or the app chose it, so a changed picture is no mystery.
        switchedTo = listOf(target.channel.name, target.sourceName).filter { it.isNotBlank() }.joinToString(" · ")
        // The quality picker only lists one copy per quality; make sure the one now playing is in it.
        if (variants.none { it.id == target.channel.id }) variants = variants + target.channel
        tuneTo(target.channel)
    }

    /** Undoes a switch the app made by itself: back to the copy the viewer was on. */
    fun undoSwitch() {
        val back = switchedFrom ?: return
        switchedFrom = null
        switchedTo = null
        tuneTo(back)
    }

    SkipsDeadChannels(
        dead, graph, controller, currentId,
        // Not from under a list or a picker that is open.
        active = antennaChannel == null && !paused && lockedChannel == null && castState is app.opentv.cast.CastState.Idle &&
            panel == Panel.NONE && tuning == null && !channelListVisible && !numberPadVisible,
    ) { move ->
        when (move) {
            is DeadChannels.Move.Copy -> {
                if (variants.none { it.id == move.channel.id }) variants = variants + move.channel
                tuneTo(move.channel)
            }
            is DeadChannels.Move.Step -> {
                // "Last channel" still leads to one that the viewer has seen.
                val seen = previousId
                zapBy(move.by, debounce = false)
                previousId = seen
            }
        }
    }

    fun zapChannel(up: Boolean) {
        // Standard TV remote convention: Channel Up (CH+ / Page Up) advances to next channel (+1),
        // Channel Down (CH- / Page Down) goes to previous channel (-1). Invertible in settings.
        val delta = if (up) {
            if (invertChannelKeys) -1 else 1
        } else {
            if (invertChannelKeys) 1 else -1
        }
        zapBy(delta)
    }

    fun zapDirection(up: Boolean) {
        // D-Pad navigation: Up is visual up in list (-1), Down is visual down (+1).
        val delta = if (up) -1 else 1
        zapBy(delta)
    }

    fun togglePause(forOthers: Boolean = false) {
        // Behind the PIN pad this would start the previous channel up again.
        if (lockedChannel != null || antennaChannel != null) return
        paused = !paused
        if (paused) timeshift.pause(forOthers) else timeshift.resume()
    }

    // Held while nobody can see it, and to go on by itself when somebody can.
    var goesOn by remember { mutableStateOf(false) }

    // Another app has the sound now, or has given it back: as if the viewer had pressed pause, and play.
    DisposableEffect(controller) {
        val onSoundTaken = { taken: Boolean ->
            if (!inSight.value) {
                if (!taken) goesOn = true
            } else {
                if (taken != paused) togglePause(forOthers = true)
                // The bar says why the picture stands still, and has the button to go on.
                if (paused && panel == Panel.NONE && tuning == null && !channelListVisible) reveal()
            }
        }
        controller.onSoundTaken = onSoundTaken
        // The guide has the same player, and no such button.
        onDispose { if (controller.onSoundTaken === onSoundTaken) controller.onSoundTaken = null }
    }

    /** Lets go of the channel, and of the provider's connection with it. It is put on again once somebody is there. */
    fun letGo() {
        timeshift.leave()
        liveSession.stop()
        val on = variants.firstOrNull { it.id == currentId } ?: return
        playbackJob?.cancel()
        playbackJob = scope.launch {
            untilSeen()
            // That may be the next morning, and its address another one by then.
            val now = graph.catalogRepository.channel(on.id) ?: on
            variants = variants.map { if (it.id == now.id) now else it }
            tuneTo(now)
        }
    }

    WhenOutOfSight(
        onTelevision = isTelevision || remember { context.isTelevisionDevice() },
        gone = {
            inSight.value = false
            when {
                // Nothing of it is on here: it waits for the PIN, or is on a television. A TV tuner's stops by itself.
                lockedChannel != null || antennaChannel != null || castState !is app.opentv.cast.CastState.Idle -> Unit
                // Paused or behind live, it keeps its place for as long as live pause reaches back.
                paused || timeshiftStatus.timeshifted -> {
                    goesOn = !paused
                    paused = true
                    // If the buffer fails meanwhile, the channel itself mustn't play either.
                    timeshift.pause(forOthers = true)
                    scope.launch {
                        val isBack = withTimeoutOrNull(settings.timeshiftMinutes.value * 60_000L) { untilSeen() }
                        if (isBack == null) letGo() else if (goesOn && paused) togglePause()
                    }
                }
                else -> letGo()
            }
        },
        back = { inSight.value = true },
    )

    fun toggleRecord() {
        val active = activeRecordings.firstOrNull { it.channelId == currentId }
        if (active != null) {
            graph.recordingEngine.stop(active.id)
        } else {
            val channel = variants.firstOrNull { it.id == currentId } ?: return
            scope.launch { graph.recordingEngine.startChannel(channel) }
            if (RecordingBackgroundPrompt.shouldShow(context)) {
                RecordingBackgroundPrompt.markShown()
                showBackgroundPrompt = true
            }
        }
        interaction++
    }

    fun toggleFavourite() {
        val target = !(variants.firstOrNull { it.id == currentId }?.favourite ?: false)
        scope.launch {
            // Same rule as the guide's star: favourite the whole logical channel, so the choice
            // survives switching quality variants from the player's Quality panel.
            val ids = variants.map { it.id }.ifEmpty { listOfNotNull(currentId) }
            ids.forEach { graph.catalogRepository.setChannelFavourite(it, target) }
            variants = variants.map { it.copy(favourite = target) }
        }
        interaction++
    }

    LaunchedEffect(channelId, asked) {
        val route = channelId ?: return@LaunchedEffect
        val saved = multiviewReturn?.takeIf { it[0] == route && it[1] == asked }
        multiviewReturn = null
        val returning = saved?.get(2)?.takeIf { graph.catalogRepository.mayList(it) }
            ?.let { graph.catalogRepository.channel(it) }
        val id = if (returning != null) saved[3] else route
        // For when a reminder leads here while another channel is on: nothing of that stays in the way.
        tuneJob?.cancel()
        (queueId ?: currentId)?.let { if (it != id) previousId = it }
        channelListVisible = false
        numberPadVisible = false
        numberEntry = ""
        val channel = returning ?: graph.catalogRepository.channel(id) ?: return@LaunchedEffect
        if (belongsToRadio(channel)) {
            onOpenStation(channel)
            return@LaunchedEffect
        }
        val pick = returning ?: graph.diagnostics.preferredCopy(channel)
        val list = graph.catalogRepository.variants(pick)
        variants = if (list.none { it.id == pick.id }) list + pick else list
        queueId = id
        showBanner(id)
        tuneTo(pick)

        // Ensure queue is populated (e.g. when booted straight to last channel or opened from search)
        if (queue.isEmpty() || findCurrentIndex() < 0) {
            val rawNames = (settings.playlistMode.value == AppSettings.PlaylistMode.ORIGINAL)
            val channels = channelsAround(channel)
            if (channels.isNotEmpty()) {
                val newItems = channels.map {
                    PlaybackQueue.Item(it.id, it.shownName(rawNames), it.logoUrl, it.channelNumber, it.isAntenna)
                }
                queue = newItems
                PlaybackQueue.items = newItems
            }
        }
    }

    // The buffering rescue. When the stream on screen keeps stalling, look for another copy of the
    // same channel with a better record on this device and offer it — or take it, if the viewer
    // has asked for that in settings. One that never started is left to SkipsDeadChannels, if that is on.
    val struggling = currentId != null && liveStats.strugglingChannel == currentId
    LaunchedEffect(struggling, currentId, dead.minds) {
        val id = currentId ?: return@LaunchedEffect
        // Keyed on the place in the channel list, not the copy: after a switch the new copy must
        // not earn a fresh offer, or two bad copies would bounce the viewer back and forth.
        if (!struggling || paused || dead.minds || !offered.add(queueId ?: id)) return@LaunchedEffect
        val channel = graph.catalogRepository.channel(id) ?: return@LaunchedEffect
        val best = graph.diagnostics.bestAlternative(channel) ?: return@LaunchedEffect
        if (currentId != id) return@LaunchedEffect
        if (autoSwitch) {
            // The copy being moved to has had its one chance too, so two bad copies cannot
            // bounce the viewer back and forth.
            offered.add(best.channel.id)
            switchCopy(best)
            switchedFrom = channel
        } else {
            suggestion = best
            // Clear the bottom of the screen so OK means "switch" and nothing else.
            if (panel == Panel.NONE && !channelListVisible) controlsVisible = false
        }
    }
    LaunchedEffect(suggestion) {
        if (suggestion == null) return@LaunchedEffect
        delay(SUGGESTION_TIMEOUT_MILLIS)
        suggestion = null
    }
    LaunchedEffect(switchedTo) {
        if (switchedTo == null) return@LaunchedEffect
        delay(SWITCHED_NOTICE_MILLIS)
        switchedTo = null
        switchedFrom = null
    }
    // An offer belongs to the channel it was made for.
    LaunchedEffect(queueId, currentId) { suggestion = null }
    // Going back only makes sense while still on the channel the switch happened on.
    LaunchedEffect(queueId) { switchedFrom = null }
    // The guide suppresses captions in its small preview. Re-apply the full-screen preference even
    // when the same prepared media item is handed over and its tracks therefore do not change.
    LaunchedEffect(subtitlesDefault) {
        if (subtitlesDefault) controller.setSubtitlesEnabled(true) else controller.disableText()
    }

    // Sleep timer: when the armed deadline passes, stop and leave the player. Re-arming from
    // settings restarts this effect with the new deadline.
    val sleepDeadline by SleepTimer.deadline.collectAsState()
    LaunchedEffect(sleepDeadline) {
        val d = sleepDeadline ?: return@LaunchedEffect
        val wait = d - System.currentTimeMillis()
        if (wait > 0) delay(wait)
        SleepTimer.clear()
        liveSession.stop()
        onBack()
    }

    // Apply the saved captions default once the stream's tracks arrive. Only auto-selects when
    // nothing is chosen yet, so it never overrides a track the user picked by hand.
    LaunchedEffect(tracks) {
        val hasText = tracks.groups.any { it.type == C.TRACK_TYPE_TEXT }
        val textChosen = tracks.groups.any { g ->
            g.type == C.TRACK_TYPE_TEXT && (0 until g.length).any { g.isTrackSelected(it) }
        }
        if (subtitlesDefault && hasText && !textChosen) controller.setSubtitlesEnabled(true)
    }

    // Resolve the banner's channel row and its guide data. The queue is checked first because
    // it is already in memory, so the compact row needs no I/O at all; the database is only
    // consulted for a channel that isn't in the list being browsed.
    LaunchedEffect(bannerChannelId, bannerVisible) {
        if (bannerResolvedChannel != bannerChannelId) {
            bannerResolvedChannel = null
            bannerItem = PlaybackQueue.itemOf(queue, bannerChannelId)
            bannerNow = null
            bannerNext = null
        }
        if (!bannerVisible) return@LaunchedEffect
        val id = bannerChannelId ?: return@LaunchedEffect
        val now = System.currentTimeMillis()
        val minute = now / 60_000
        if (bannerResolvedChannel == id && bannerResolvedMinute == minute) return@LaunchedEffect
        val fromQueue = PlaybackQueue.itemOf(queue, id)
        if (fromQueue != null) bannerItem = fromQueue
        val channel = graph.catalogRepository.channel(id) ?: return@LaunchedEffect
        if (fromQueue == null) {
            bannerItem = PlaybackQueue.Item(channel.id, channel.shownName, channel.logoUrl, channel.channelNumber, channel.isAntenna)
        }
        // This channel's candidates and then every variant's, in trust order: the same resolution
        // the guide grid uses, so the player and the guide never disagree about what's on. The
        // channel itself goes first because the grid may have been showing one provider only, while
        // the variants come from them all.
        val epgIds = (listOf(channel) + graph.catalogRepository.variants(channel)).flatMap { it.epgCandidates }.distinct()
        val (live, upNext) = graph.epgRepository.nowNext(epgIds, now)
        bannerNow = live
        bannerNext = upNext
        bannerResolvedChannel = id
        bannerResolvedMinute = minute
    }

    // Banner auto-hide. Expanded gets longer, because reading a synopsis takes longer than
    // reading a channel name.
    LaunchedEffect(bannerVisible, bannerInteraction, infoExpanded) {
        if (!bannerVisible) return@LaunchedEffect
        delay(if (infoExpanded) INFO_TIMEOUT_MILLIS else BANNER_TIMEOUT_MILLIS)
        bannerVisible = false
        infoExpanded = false
    }

    // The skip line leaves like the bar does, but stays while a rewind is still being prepared.
    LaunchedEffect(skipLineVisible, skipCount, timeshiftStatus.preparing) {
        if (!skipLineVisible || timeshiftStatus.preparing) return@LaunchedEffect
        delay(CONTROLS_TIMEOUT_MILLIS)
        skipLineVisible = false
    }

    // Tick while the banner is up so the progress bar creeps forward instead of freezing at
    // whatever it was when the banner appeared.
    LaunchedEffect(bannerVisible) {
        while (bannerVisible) {
            delay(CLOCK_TICK_MILLIS)
            clockMillis = System.currentTimeMillis()
        }
    }

    // The bar scrolls when it is too long for the screen; it always opens at its start.
    val barScroll = rememberScrollState()
    LaunchedEffect(controlsVisible) { if (controlsVisible) barScroll.scrollTo(0) }

    // Auto-hide the bar after a few seconds — but never while paused, with a picker open or while
    // it is being swiped along.
    LaunchedEffect(controlsVisible, interaction, state, paused, panel, barScroll.isScrollInProgress) {
        if (controlsVisible && !paused && panel == Panel.NONE && !barScroll.isScrollInProgress &&
            state is PlayerController.State.Playing
        ) {
            delay(CONTROLS_TIMEOUT_MILLIS)
            controlsVisible = false
        }
    }

    // Focus: a picker's first row when one is open, otherwise the bar, otherwise the full-screen
    // catcher (so the next remote press brings the bar back).
    LaunchedEffect(controlsVisible, panel, tuning) {
        // The sheet takes the focus itself; when it closes this hands it back.
        if (tuning != null) return@LaunchedEffect
        if (controlsVisible) {
            delay(40)
            runCatching { if (panel != Panel.NONE) panelFocus.requestFocus() else barFocus.requestFocus() }
        } else {
            runCatching { rootFocus.requestFocus() }
        }
    }

    /// Explicit exit: release timeshift or hand the live stream to the guide.
    fun exitPlayer() {
        if (timeshiftStatus.timeshifted || paused) {
            // Paused or behind live, the player is not showing the live channel the guide
            // would carry on with (it may be playing this device's own buffer): handing it
            // over would leave the preview frozen, or playing a buffer about to be deleted.
            timeshift.leave()
            liveSession.stop()
        } else {
            liveSession.prepareHandoff(LivePlaybackSession.Surface.GUIDE)
        }
        liveSession.noteBackedOutOfPlayer()
        onBack()
    }

    // Back steps back out one layer at a time — channel list, then picker, then the control bar —
    // and only leaves the player once nothing is on screen. From immersive it's a single press out,
    // so it never traps you. Leaving hands the stream to the guide, which carries on showing it
    // rather than reloading it.
    fun handleBack() {
        when {
            castSheet.close() -> Unit
            // Nothing of the player is on show while its picture is on the television.
            castState !is app.opentv.cast.CastState.Idle -> {
                liveSession.stop()
                liveSession.noteBackedOutOfPlayer()
                onBack()
            }
            numberPadVisible -> { numberPadVisible = false; numberEntry = "" }
            channelListVisible -> channelListVisible = false
            tuning != null -> tuning = null
            panel != Panel.NONE -> panel = Panel.NONE
            infoExpanded -> infoExpanded = false
            bannerVisible -> bannerVisible = false
            controlsVisible -> controlsVisible = false
            suggestion != null -> suggestion = null
            // The stats panel is a sticky switch; Back is the obvious way to be rid of it.
            statsOverlay -> settings.setStatsOverlayEnabled(false)
            else -> exitPlayer()
        }
    }
    // A phone's back gesture; the remote's Back key is taken in the key handler below.
    BackHandler { handleBack() }

    // Number entry: once digits stop coming, jump to that channel number in the browsing list.
    fun commitNumberEntry() {
        val num = numberEntry.toIntOrNull()
        numberEntry = ""
        numberPadVisible = false
        val target = num?.let { ZapPolicy.indexInQueue(queue, it) }?.let(queue::get)
        if (target != null) {
            showBanner(target.id)
            playChannelId(target.id)
        }
    }
    LaunchedEffect(numberEntry) {
        if (numberEntry.isEmpty()) return@LaunchedEffect
        delay(NUMBER_ENTRY_TIMEOUT_MILLIS)
        commitNumberEntry()
    }

    /** Back to the channel watched before this one; pressing again comes straight back. */
    fun jumpToLastChannel() {
        val target = ZapPolicy.lastChannelTarget(previousId, queueId ?: currentId) ?: return
        showBanner(target)
        playChannelId(target)
    }

    /** Opens the list of channels being browsed, in place of whatever is at the bottom. */
    fun openChannelList() {
        if (queue.isEmpty()) return
        panel = Panel.NONE
        tuning = null
        controlsVisible = false
        channelListVisible = true
    }

    /** The banner, and on a second press its full synopsis. */
    fun toggleInfo() {
        if (bannerVisible) {
            infoExpanded = !infoExpanded
            bannerInteraction++
        } else {
            showBanner(currentId, expand = true)
        }
    }

    /**
     * Rewind or forward from the remote. With the bar closed it stays closed, so the next press
     * skips again instead of moving along the bar; a line says how far behind live that leaves you.
     */
    fun skip(deltaMillis: Long) {
        if (lockedChannel != null || antennaChannel != null) return
        timeshift.seekBy(deltaMillis)
        when {
            controlsVisible -> interaction++
            // Nothing can be rewound here. The bar comes up, so that the press is not lost without a word.
            !timeshiftEnabled && !controller.isSeekable -> reveal()
            else -> {
                bannerVisible = false
                infoExpanded = false
                skipLineVisible = true
                skipCount++
            }
        }
    }

    /** Does what the viewer has given a remappable button to do (Settings → Remote buttons). */
    fun perform(action: PlayerAction) {
        when (action) {
            PlayerAction.PREVIOUS_CHANNEL -> zapDirection(up = true)
            PlayerAction.NEXT_CHANNEL -> zapDirection(up = false)
            PlayerAction.CHANNEL_LIST -> openChannelList()
            PlayerAction.QUALITY -> if (variants.size > 1) { reveal(); panel = Panel.QUALITY }
            PlayerAction.SHOW_CONTROLS -> reveal()
            PlayerAction.REWIND -> skip(-TIMESHIFT_STEP_MILLIS)
            PlayerAction.FORWARD -> skip(TIMESHIFT_STEP_MILLIS)
            PlayerAction.LAST_CHANNEL -> jumpToLastChannel()
            PlayerAction.PLAY_PAUSE -> { togglePause(); reveal() }
            PlayerAction.INFO -> toggleInfo()
            PlayerAction.NOTHING -> Unit
        }
    }

    // Focus the channel list when it opens; hand focus back to the video catcher when it closes.
    LaunchedEffect(Unit) {
        runCatching { rootFocus.requestFocus() }
    }
    LaunchedEffect(numberPadVisible) {
        if (!numberPadVisible && !controlsVisible && !channelListVisible) runCatching { rootFocus.requestFocus() }
    }
    LaunchedEffect(channelListVisible) {
        if (channelListVisible) {
            delay(40)
            runCatching { listFocus.requestFocus() }
        } else if (!controlsVisible) {
            runCatching { rootFocus.requestFocus() }
        }
    }

    Box(
        Modifier
            .fillMaxSize()
            .background(Color.Black)
            .onPreviewKeyEvent { event ->
                val button = playerButtonFor(event.key)
                val native = event.nativeKeyEvent
                val repeat = native.repeatCount > 0
                val released = event.type == KeyEventType.KeyUp
                if (!released && !repeat) pendingPress = null
                val pending = pendingPress
                if (pending != null && button == pending.button) {
                    if (released) pendingPress = null
                    val action = pending.resolve(
                        elapsedMillis = native.eventTime - native.downTime,
                        released = released,
                        longPress = native.isLongPress,
                        cancelled = native.isCanceled,
                    )
                    if (action != null && action.allowed(isRepeat = false, locked = lockedChannel != null)) {
                        perform(action)
                    }
                    return@onPreviewKeyEvent true
                }
                // Consume both halves of the TV remote's Back key here. Navigating on key-up keeps
                // that same event from reaching MainScreen's exit handler during the transition.
                if (event.key == Key.Back || event.key == Key.Escape) {
                    if (event.type == KeyEventType.KeyUp) handleBack()
                    return@onPreviewKeyEvent true
                }
                if (event.type != KeyEventType.KeyDown || isVolumeKey(event.key)) return@onPreviewKeyEvent false
                val digit = keyToDigit(event.key)
                when {
                    // A locked channel: OK or a number key brings the PIN pad back.
                    lockedChannel != null && (digit != null || isSelectKey(event.key)) -> {
                        pinPromptVisible = true; true
                    }
                    // Typing a channel number jumps to it, TiviMate-style.
                    digit != null -> {
                        numberEntry = (numberEntry + digit).take(ZapPolicy.MAX_DIGITS)
                        reveal(); interaction++; true
                    }
                    // The remote's Last / Recall key flips between this channel and the last one.
                    ZapPolicy.isLastChannelKey(event.key) -> { jumpToLastChannel(); true }
                    // The on-screen number pad owns the d-pad while it's up.
                    numberPadVisible -> false
                    // The remote's transport keys work without the bar: play/pause, rewind, forward.
                    event.key == Key.MediaPlayPause -> { togglePause(); reveal(); true }
                    event.key == Key.MediaPause -> { if (!paused) togglePause(); reveal(); true }
                    event.key == Key.MediaPlay -> { if (paused) togglePause(); reveal(); true }
                    event.key == Key.MediaRewind -> { skip(-TIMESHIFT_STEP_MILLIS); true }
                    event.key == Key.MediaFastForward -> { skip(TIMESHIFT_STEP_MILLIS); true }
                    // Info shows the banner, and a second press expands it to the full synopsis.
                    event.key == Key.Info -> { toggleInfo(); true }
                    // Dedicated remote channel keys (CH+, CH-, PageUp, PageDown) always change channels.
                    event.key == Key.ChannelUp || event.key == Key.PageUp -> { zapChannel(up = true); true }
                    event.key == Key.ChannelDown || event.key == Key.PageDown -> { zapChannel(up = false); true }
                    // A picker, the side sheet or the channel list owns the whole d-pad while it's up.
                    channelListVisible || panel != Panel.NONE || tuning != null -> {
                        interaction++
                        false
                    }
                    // A short OK must still answer an offer before it can open the controls.
                    !controlsVisible && isSelectKey(event.key) && suggestion != null -> {
                        suggestion?.let(::switchCopy); true
                    }
                    !controlsVisible && isSelectKey(event.key) && switchedFrom != null && switchedTo != null -> {
                        undoSwitch(); true
                    }
                    button != null && (!controlsVisible || button.worksWithControls) -> {
                        val tap = if (button == PlayerButton.OK) button.defaultAction
                            else playerButtons[button] ?: button.defaultAction
                        val hold = playerHolds[button]
                        if (hold == null) {
                            if (tap.allowed(repeat, locked = lockedChannel != null)) perform(tap)
                        } else if (!repeat) {
                            pendingPress = PlayerPress(
                                button, tap, hold, android.view.ViewConfiguration.getLongPressTimeout().toLong(),
                            )
                        }
                        true
                    }
                    // With the bar up, left/right drive its buttons; let them through.
                    controlsVisible -> {
                        interaction++
                        false
                    }
                    else -> { reveal(); true }
                }
            }
            .focusRequester(rootFocus)
            .focusable()
            .pointerInput(Unit) {
                detectTapGestures {
                    when {
                        // The bar's Channels button opens the list by touch too; a tap beside it closes it.
                        channelListVisible -> channelListVisible = false
                        lockedChannel != null -> pinPromptVisible = true
                        tuning != null -> tuning = null
                        controlsVisible -> controlsVisible = false
                        else -> reveal()
                    }
                }
            },
    ) {
        val tuner = antennaChannel
        if (tuner != null) {
            AntennaVideo(tuner, audible = true)
        } else AndroidView(
            modifier = Modifier.fillMaxSize(),
            factory = { ctx ->
                liveVideoView(ctx).apply {
                    player = controller.player
                }
            },
            update = {
                it.resizeMode = resizeMode
                it.subtitleView?.applyLook(subtitleLook)
            },
            onRelease = { it.player = null },
        )

        lockedChannel?.let { locked ->
            val name = locked.shownName(settings.playlistMode.value == AppSettings.PlaylistMode.ORIGINAL)
            // The pad says the same, and this would shine through behind it.
            if (!pinPromptVisible || inPip) Column(
                Modifier.align(Alignment.Center).padding(32.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Icon(Icons.Filled.Lock, contentDescription = null, tint = Color.White, modifier = Modifier.size(48.dp))
                Spacer(Modifier.height(12.dp))
                Text(stringResource(R.string.channel_locked_title, name), color = Color.White, style = MaterialTheme.typography.headlineSmall)
                if (!inPip) {
                    Spacer(Modifier.height(6.dp))
                    Text(stringResource(R.string.channel_locked_hint), color = Color.White.copy(alpha = 0.75f))
                }
            }
            if (pinPromptVisible && !inPip) {
                EnterPinDialog(
                    title = stringResource(R.string.channel_locked_title, name),
                    subtitle = stringResource(R.string.parental_enter_pin),
                    onSubmit = { pin ->
                        settings.verifyPin(pin).also { ok ->
                            if (ok) {
                                tuneJob = scope.launch {
                                    // Every copy: the app may move on to one that isn't among the [variants].
                                    settings.unlockChannel(graph.catalogRepository.everyCopy(variants + locked).map { it.id })
                                    tuneTo(locked)
                                }
                            }
                        }
                    },
                    onCancel = { pinPromptVisible = false },
                )
            }
        }

        if (numberPadVisible && !inPip) {
            ZapNumberPad(
                typed = numberEntry,
                onDigit = { d -> numberEntry = (numberEntry + d).take(ZapPolicy.MAX_DIGITS) },
                onDelete = { numberEntry = numberEntry.dropLast(1) },
                onGo = { commitNumberEntry() },
                onClose = { numberPadVisible = false; numberEntry = "" },
                modifier = Modifier.align(Alignment.CenterEnd).padding(32.dp),
            )
        }

        // The channel number as you type it, top-right, until it resolves.
        if (numberEntry.isNotEmpty() && !inPip && !numberPadVisible) {
            Box(
                Modifier
                    .align(Alignment.TopEnd)
                    .padding(32.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(Color.Black.copy(alpha = 0.82f))
                    .padding(horizontal = 28.dp, vertical = 16.dp),
            ) {
                Text(numberEntry, color = Color.White, style = MaterialTheme.typography.displaySmall)
            }
        }

        val backButtonVisible = controlsVisible && !inPip && panel == Panel.NONE &&
            !channelListVisible && !showBackgroundPrompt && !numberPadVisible

        // Stream health, top-left, for as long as the viewer has it switched on.
        val stats = liveStats.overlay(statsOverlay && !inPip && !channelListVisible)
        if (stats != null) {
            val statsModifier = if (backButtonVisible) {
                Modifier
                    .windowInsetsPadding(
                        WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal),
                    )
                    .padding(start = 24.dp, top = 84.dp, end = 24.dp, bottom = 24.dp)
            } else {
                Modifier.padding(24.dp)
            }
            StreamStatsOverlay(stats, Modifier.align(Alignment.TopStart).then(statsModifier))
        }

        if (state is PlayerController.State.Playing && !inPip && lockedChannel == null &&
            !channelListVisible && panel == Panel.NONE && tuning == null && !numberPadVisible &&
            numberEntry.isEmpty() && !showBackgroundPrompt && suggestion == null && switchedTo == null
        ) {
            LiveClockOverlay(settings, backButtonVisible, statsOverlay && stats != null)
        }

        // The buffering rescue: an offer while the screen is otherwise clear, or a note that the
        // switch was made.
        val offer = suggestion
        val switched = switchedTo
        val skipped = dead.notice
        if (!inPip && !channelListVisible) {
            when {
                skipped != null -> SkippedCard(skipped, Modifier.align(Alignment.TopCenter).padding(top = 28.dp))
                switched != null ->
                    StreamSwitchedCard(
                        switched,
                        canUndo = switchedFrom != null,
                        onUndo = ::undoSwitch,
                        modifier = Modifier.align(Alignment.TopCenter).padding(top = 28.dp),
                    )
                offer != null && !controlsVisible ->
                    StreamSuggestionCard(
                        offer,
                        onAccept = { switchCopy(offer) },
                        modifier = Modifier.align(Alignment.TopCenter).padding(top = 28.dp),
                    )
            }
        }

        when (val current = state) {
            is PlayerController.State.Buffering -> {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        CircularProgressIndicator()
                        Spacer(Modifier.height(16.dp))
                        Text(current.title, color = Color.White)
                    }
                }
            }

            is PlayerController.State.Error -> if (!dead.goesOn) {
                Box(
                    Modifier
                        .fillMaxSize()
                        .background(Color.Black.copy(alpha = 0.85f)),
                    contentAlignment = Alignment.Center,
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = Modifier.padding(48.dp),
                    ) {
                        Text(current.title, style = MaterialTheme.typography.headlineSmall, color = Color.White)
                        Spacer(Modifier.height(12.dp))
                        Text(
                            current.message,
                            color = Color.White.copy(alpha = 0.85f),
                            textAlign = TextAlign.Center,
                        )
                        Spacer(Modifier.height(24.dp))
                        Button(onClick = { controller.retry() }) { Text(stringResource(R.string.common_try_again)) }
                    }
                }
            }

            else -> Unit
        }

        if (backButtonVisible) {
            PlayerBackButton(
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .windowInsetsPadding(
                        WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal),
                    )
                    .padding(24.dp),
                onClick = ::exitPlayer,
            )
        }

        val channelTitle = when (val s = state) {
            is PlayerController.State.Buffering -> s.title
            is PlayerController.State.Playing -> s.title
            is PlayerController.State.Error -> s.title
            else -> ""
        }

        AnimatedVisibility(
            // No control bar on a PIN-locked channel: Record or Multiview would get round the lock.
            visible = controlsVisible && !inPip && lockedChannel == null,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier.align(Alignment.BottomCenter),
        ) {
            Column(
                Modifier
                    .fillMaxWidth()
                    .background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = 0.9f))))
                    // Keep the controls clear of the phone/tablet system nav bar (and the side nav
                    // bar / display cutout in landscape). Zero on a TV, so the 10-foot layout is
                    // unchanged; the gradient above stays full-bleed to the screen edge.
                    .windowInsetsPadding(
                        WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom),
                    )
                    .padding(horizontal = 28.dp, vertical = 20.dp),
            ) {
                // The open picker sits above the transport row.
                if (panel != Panel.NONE) {
                    OptionPanel(
                        panel = panel,
                        controller = controller,
                        settings = settings,
                        tracks = tracks,
                        variants = variants,
                        currentId = currentId,
                        resizeMode = resizeMode,
                        onResize = { resizeMode = it; settings.setPlayerResizeMode(it) },
                        onTune = { tuneTo(it) },
                        firstFocus = panelFocus,
                        onAdjust = { page ->
                            panel = Panel.NONE
                            controlsVisible = false
                            tuning = page
                        },
                        onDone = { panel = Panel.NONE; interaction++ },
                    )
                    Spacer(Modifier.height(16.dp))
                }

                if (channelTitle.isNotEmpty()) {
                    Text(
                        channelTitle,
                        style = MaterialTheme.typography.headlineSmall,
                        color = Color.White,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Spacer(Modifier.height(12.dp))
                }
                if (timeshiftStatus.timeshifted) {
                    TimeshiftLine(timeshiftStatus, paused)
                    Spacer(Modifier.height(8.dp))
                }

                // One row, never wrapped: UP and DOWN change channels while it is open, so a remote
                // could not get to a second one.
                //
                // On a television every chip has its full size, and the names that don't fit wait for
                // the remote (see BarNames). In the hand, the whole row is scaled down by a single
                // factor to fit the available width (see barScale). No per-label font switching: all
                // icons, text and gaps shrink together, and the factor is computed from the longest
                // label each chip can show so toggling a state (e.g. Favourite -> Remove favourite)
                // never resizes the bar.
                val labelStyle = MaterialTheme.typography.labelLarge
                val toolbar by settings.liveToolbar.collectAsState()
                val recordingThis = activeRecordings.any { it.channelId == currentId }
                val available = buildMap {
                    // A TV tuner only shows what is on: no pause, no other sound or picture, nothing to record.
                    if (tuner == null) {
                        val canShift = timeshiftEnabled || controller.isSeekable
                        if (canShift) {
                            put(LiveTool.REWIND, ChipSpec(Icons.Filled.FastRewind, stringResource(R.string.player_rewind), false, plain = true) {
                                timeshift.seekBy(-TIMESHIFT_STEP_MILLIS); interaction++
                            })
                        }
                        put(
                            LiveTool.PLAY_PAUSE,
                            ChipSpec(
                                icon = if (paused) Icons.Filled.PlayArrow else Icons.Filled.Pause,
                                label = if (paused) stringResource(R.string.common_play) else stringResource(R.string.player_pause),
                                selected = false,
                                focus = true,
                                plain = true,
                            ) {
                                togglePause()
                                interaction++
                            },
                        )
                        if (canShift) {
                            put(LiveTool.FORWARD, ChipSpec(Icons.Filled.FastForward, stringResource(R.string.player_forward), false, plain = true) {
                                timeshift.seekBy(TIMESHIFT_STEP_MILLIS); interaction++
                            })
                        }
                        if (timeshiftStatus.timeshifted && !timeshiftStatus.preparing) {
                            put(LiveTool.LIVE, ChipSpec(Icons.Filled.SkipNext, stringResource(R.string.ts_live), false, tint = Color(0xFFE53935)) {
                                timeshift.goLive(); paused = false; interaction++
                            })
                        }
                    }

                    put(LiveTool.INFO, ChipSpec(Icons.Filled.Info, stringResource(R.string.player_info), false) {
                        showBanner(currentId, expand = true)
                    })
                    if (queue.isNotEmpty()) {
                        put(LiveTool.CHANNELS, ChipSpec(Icons.AutoMirrored.Filled.List, stringResource(R.string.common_channels), false) {
                            openChannelList()
                        })
                    }
                    if (ZapPolicy.lastChannelTarget(previousId, queueId ?: currentId) != null) {
                        put(LiveTool.LAST, ChipSpec(Icons.Filled.SwapHoriz, stringResource(R.string.zap_last_channel), false) {
                            jumpToLastChannel(); interaction++
                        })
                    }
                    if (queue.isNotEmpty()) {
                        put(LiveTool.NUMBER, ChipSpec(Icons.Filled.Dialpad, stringResource(R.string.zap_number), numberPadVisible) {
                            controlsVisible = false
                            numberPadVisible = true
                        })
                    }
                    val favourite = variants.firstOrNull { it.id == currentId }?.favourite ?: false
                    put(
                        LiveTool.FAVOURITE,
                        ChipSpec(
                            icon = if (favourite) Icons.Filled.Star else Icons.Outlined.StarOutline,
                            label = stringResource(
                                if (favourite) R.string.common_remove_favourite else R.string.common_favourite,
                            ),
                            // Measure against the longer of the two labels so the bar doesn't resize.
                            measureLabel = stringResource(R.string.common_remove_favourite),
                            selected = favourite,
                            tint = if (favourite) Color(0xFFFFC107) else null,
                        ) { toggleFavourite() },
                    )

                    if (tuner == null) {
                        put(LiveTool.SUBTITLES, ChipSpec(Icons.Filled.Subtitles, stringResource(R.string.player_subtitles), panel == Panel.SUBTITLES) {
                            panel = if (panel == Panel.SUBTITLES) Panel.NONE else Panel.SUBTITLES; interaction++
                        })
                        put(LiveTool.AUDIO, ChipSpec(Icons.Filled.Audiotrack, stringResource(R.string.player_audio), panel == Panel.AUDIO) {
                            panel = if (panel == Panel.AUDIO) Panel.NONE else Panel.AUDIO; interaction++
                        })
                        if (variants.size > 1) {
                            put(LiveTool.QUALITY, ChipSpec(Icons.Filled.HighQuality, stringResource(R.string.player_quality), panel == Panel.QUALITY) {
                                panel = if (panel == Panel.QUALITY) Panel.NONE else Panel.QUALITY; interaction++
                            })
                        }
                        put(LiveTool.ASPECT, ChipSpec(Icons.Filled.AspectRatio, stringResource(R.string.player_aspect), panel == Panel.ASPECT) {
                            panel = if (panel == Panel.ASPECT) Panel.NONE else Panel.ASPECT; interaction++
                        })
                        put(
                            LiveTool.STATS,
                            ChipSpec(
                                icon = Icons.Filled.Speed,
                                label = stringResource(R.string.player_stats),
                                selected = statsOverlay,
                                tint = liveStats.grade?.let { gradeColor(it) },
                            ) { settings.setStatsOverlayEnabled(!statsOverlay); interaction++ },
                        )
                        if (app.opentv.ui.channels.RecordActionPolicy.showsRecordButton(recordingEnabled, recordingThis)) {
                            put(
                                LiveTool.RECORD,
                                ChipSpec(
                                    icon = Icons.Filled.FiberManualRecord,
                                    label = if (recordingThis) stringResource(R.string.common_stop) else stringResource(R.string.player_record),
                                    measureLabel = stringResource(R.string.player_record),
                                    selected = recordingThis,
                                    tint = Color(0xFFE53935),
                                ) { toggleRecord() },
                            )
                        }
                        if (multiviewAvailable) {
                            put(LiveTool.MULTIVIEW, ChipSpec(Icons.Filled.GridView, stringResource(R.string.mv_title), false) {
                                // The channel on screen becomes a tile; the others are the last multiview's.
                                // This player lets go of its stream (and any pause buffer) first, so the
                                // tiles never compete with it for the provider's connections.
                                timeshift.leave()
                                liveSession.stop()
                                val playing = currentId ?: queueId ?: channelId ?: return@ChipSpec
                                multiviewReturn = longArrayOf(channelId ?: playing, asked, playing, queueId ?: playing)
                                app.opentv.multiview.MultiviewRequests.add(context, playing)
                            })
                        }
                        if (castAvailable) {
                            put(LiveTool.CAST, ChipSpec(Icons.Filled.Cast, stringResource(R.string.cast_title), false) {
                                castPickerVisible = true
                                interaction++
                            })
                        }
                        if (pipSupported) {
                            put(LiveTool.POP_OUT, ChipSpec(Icons.Filled.PictureInPictureAlt, stringResource(R.string.player_pop_out), false) {
                                (context.findActivity() as? app.opentv.MainActivity)?.enterPipNow()
                                interaction++
                            })
                        }
                    }
                }
                // With a TV tuner there is no Pause, and all that is left may be hidden. An empty bar would leave the
                // remote nowhere to go.
                val tools = toolbar.arrange(available.entries.associateBy { it.key }, recordingThis).ifEmpty { available.entries.toList() }
                val chips = tools.map { it.value }
                val first = chips.indexOfFirst { it.focus }.coerceAtLeast(0)

                // The button with the highlight has left the bar: the highlight goes where it is when the bar opens.
                var lost by remember { mutableIntStateOf(0) }
                LaunchedEffect(lost) { if (lost > 0) barFocus.focusWhenReady() }
                BoxWithConstraints {
                    val scale = if (isTelevision) 1f else barScale(chips.map { it.measureLabel }, maxWidth, labelStyle)
                    val named = if (isTelevision) barNames(chips, maxWidth, labelStyle) else chips.indices.toSet()
                    Row(
                        // Only moves when the bar is too long even at its smallest readable size, or
                        // on a television without any names.
                        modifier = Modifier.horizontalScroll(barScroll),
                        horizontalArrangement = Arrangement.spacedBy(if (isTelevision) BAR_GAP_TELEVISION else BAR_GAP_BETWEEN * scale),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        tools.forEachIndexed { index, (tool, spec) ->
                            // By its name and not by its place. "Live" comes and goes, and where it stands before the
                            // button with the highlight, that would otherwise be on another one from then on.
                            androidx.compose.runtime.key(tool) {
                                BarChip(
                                    icon = spec.icon,
                                    label = spec.label,
                                    selected = spec.selected,
                                    focusRequester = if (index == first) barFocus else null,
                                    iconTint = spec.tint,
                                    iconSize = if (isTelevision) BAR_ICON_TELEVISION else BAR_ICON * scale,
                                    scale = scale,
                                    named = index in named,
                                    onGone = { lost++ },
                                    onClick = spec.onClick,
                                )
                            }
                        }
                    }
                }
            }
        }

        // Where a skip landed, when the bar is closed and so not there to say it.
        AnimatedVisibility(
            visible = skipLineVisible && timeshiftStatus.timeshifted && !controlsVisible && !bannerVisible &&
                !channelListVisible && !inPip && lockedChannel == null,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier
                .align(Alignment.BottomStart)
                .windowInsetsPadding(
                    WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom),
                )
                .padding(horizontal = 28.dp, vertical = 20.dp),
        ) {
            Box(
                Modifier
                    .clip(RoundedCornerShape(12.dp))
                    .background(Color.Black.copy(alpha = 0.82f))
                    .padding(horizontal = 16.dp, vertical = 10.dp),
            ) { TimeshiftLine(timeshiftStatus, paused) }
        }

        // The channel banner. Mutually exclusive with the control bar: both live at the bottom,
        // and the bar already carries the channel name.
        val bannerRow = bannerItem
        AnimatedVisibility(
            visible = bannerVisible && !controlsVisible && !inPip && bannerRow != null,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier.align(Alignment.BottomCenter),
        ) {
            if (bannerRow != null) {
                val place = remember(bannerRow, queue) { PlaybackQueue.indexOf(queue, bannerRow.id) }
                InfoBanner(
                    item = bannerRow,
                    // Its own number is always there. "Channel numbers" is about the lists, and about counting.
                    number = ZapPolicy.label(bannerRow.number, place, countsPlaces && channelNumbers && place >= 0),
                    now = bannerNow,
                    next = bannerNext,
                    expanded = infoExpanded,
                    nowMillis = clockMillis,
                )
            }
        }

        tuning?.takeIf { !inPip }?.let { page ->
            val channel = variants.firstOrNull { it.id == currentId }
            if (page != TuningPage.DECODER) TuningSheet(page, controller, settings, Modifier.align(Alignment.CenterEnd))
            else if (channel != null) DecoderSheet(channel, controller, settings, Modifier.align(Alignment.CenterEnd)) { tuneTo(channel) }
        }

        // Left-side transparent channel list, opened with d-pad Left (unless remapped) or from the
        // bar. Pick a channel to switch.
        AnimatedVisibility(
            visible = channelListVisible && !inPip,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier.align(Alignment.CenterStart),
        ) {
            val currentIndex = findCurrentIndex().coerceAtLeast(0)
            val listState = rememberLazyListState()
            LaunchedEffect(Unit) { runCatching { listState.scrollToItem(currentIndex) } }
            // "Jump from the last channel to the first" (issue #174), as in the guide. A row at the other
            // end is only there once the list has scrolled to it.
            val firstRow = remember { FocusRequester() }
            val lastRow = remember { FocusRequester() }
            fun jump(index: Int, row: FocusRequester): () -> Unit = {
                scope.launch {
                    listState.scrollToItem(index)
                    runCatching { row.requestFocus() }
                }
            }
            val round = goesRound && queue.size > 1
            val toFirst = if (round) jump(0, firstRow) else null
            val toLast = if (round) jump(queue.lastIndex, lastRow) else null
            Column(
                Modifier
                    .fillMaxHeight()
                    .background(Color.Black.copy(alpha = 0.72f))
                    // Clear of a phone's camera cutout; nothing on a TV.
                    .windowInsetsPadding(
                        WindowInsets.safeDrawing.only(WindowInsetsSides.Start + WindowInsetsSides.Vertical),
                    )
                    .width(380.dp)
                    .padding(vertical = 16.dp),
            ) {
                Text(
                    stringResource(R.string.common_channels),
                    style = MaterialTheme.typography.titleMedium,
                    color = Color.White.copy(alpha = 0.7f),
                    modifier = Modifier.padding(horizontal = 16.dp),
                )
                Spacer(Modifier.height(8.dp))
                // A quick "jump back to the channel you just left" pin, TiviMate-style.
                val lastItem = previousId?.let { pid -> queue.firstOrNull { it.id == pid } }
                    ?.takeIf { it.id != (queueId ?: currentId) }
                if (lastItem != null) {
                    ChannelListRow(
                        item = lastItem,
                        playing = false,
                        // It is above the first channel, so it has its place on the way round.
                        modifier = Modifier.atTheEnd(Key.DirectionUp, toLast),
                        leadingLabel = stringResource(R.string.player_last),
                        onClick = {
                            playChannelId(lastItem.id)
                            channelListVisible = false
                        },
                    )
                    Spacer(Modifier.height(4.dp))
                }
                LazyColumn(state = listState) {
                    itemsIndexed(queue, key = { _, item -> item.id }) { index, item ->
                        ChannelListRow(
                            item = item,
                            number = ZapPolicy.label(item.number, index, countsPlaces).takeIf { channelNumbers },
                            playing = item.id == (queueId ?: currentId),
                            modifier = Modifier
                                .then(if (index == currentIndex) Modifier.focusRequester(listFocus) else Modifier)
                                .then(
                                    when (index) {
                                        0 -> Modifier.focusRequester(firstRow)
                                            .atTheEnd(Key.DirectionUp, toLast.takeIf { lastItem == null })
                                        queue.lastIndex -> Modifier.focusRequester(lastRow).atTheEnd(Key.DirectionDown, toFirst)
                                        else -> Modifier
                                    },
                                ),
                            onClick = {
                                playChannelId(item.id)
                                channelListVisible = false
                            },
                        )
                    }
                }
            }
        }
    }

    // The picture is on the television: this covers the (stopped) player until it comes back.
    app.opentv.ui.cast.CastOverlay(castState, castSheet)
    app.opentv.ui.cast.CastReturn(castState) {
        val channel = variants.firstOrNull { it.id == currentId }
        when {
            channel == null -> (queueId ?: currentId)?.let { playChannelId(it) }
            // It was on this screen only to be cast.
            belongsToRadio(channel) -> onOpenStation(channel)
            else -> tuneTo(channel)
        }
    }
    if (castPickerVisible) {
        app.opentv.ui.cast.CastPickerDialog(
            onPick = { device ->
                castPickerVisible = false
                castTarget = device
                variants.firstOrNull { it.id == currentId }?.let { tuneTo(it) } ?: (queueId ?: currentId)?.let { playChannelId(it) }
            },
            onDismiss = { castPickerVisible = false },
        )
    }

    if (showBackgroundPrompt) {
        RecordingBackgroundDialog(
            onAllow = {
                showBackgroundPrompt = false
                context.requestIgnoreBatteryOptimizations()
            },
            onDismiss = { showBackgroundPrompt = false },
        )
    }
}

/** Explicit player exit, with the same focus colors as the transport controls. */
@Composable
private fun PlayerBackButton(
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    val container = if (focused) MaterialTheme.colorScheme.primary else Color.White.copy(alpha = 0.14f)
    val content = if (focused) MaterialTheme.colorScheme.onPrimary else Color.White

    Box(
        modifier = modifier
            .size(48.dp)
            .onFocusChanged { focused = it.isFocused }
            .clip(RoundedCornerShape(50))
            .background(container)
            .clickable(role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
            contentDescription = stringResource(R.string.common_back),
            modifier = Modifier.size(24.dp),
            tint = content,
        )
    }
}

@Composable
private fun ChannelListRow(
    item: PlaybackQueue.Item,
    playing: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    number: String? = null,
    leadingLabel: String? = null,
) {
    var focused by remember { mutableStateOf(false) }
    val bg = when {
        focused -> MaterialTheme.colorScheme.primary
        playing -> MaterialTheme.colorScheme.primary.copy(alpha = 0.4f)
        else -> Color.Transparent
    }
    val fg = if (focused) MaterialTheme.colorScheme.onPrimary else Color.White
    Row(
        modifier
            .fillMaxWidth()
            .onFocusChanged { focused = it.isFocused }
            .background(bg)
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // A "Last" tag, or the channel's number — a fixed-width slot so the logos and names line
        // up down the list.
        Text(
            leadingLabel ?: number.orEmpty(),
            style = MaterialTheme.typography.labelMedium,
            color = fg.copy(alpha = 0.7f),
            maxLines = 1,
            modifier = Modifier.widthIn(min = 40.dp).padding(end = 2.dp),
        )
        AsyncImage(
            model = item.logoUrl,
            contentDescription = null,
            modifier = Modifier.size(32.dp).clip(RoundedCornerShape(4.dp)),
        )
        Spacer(Modifier.width(12.dp))
        Text(item.name, style = MaterialTheme.typography.titleMedium, color = fg, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/**
 * What [key] does at the end of the channel list, if anything. By a press of its own, as in the guide:
 * held down, the key stops there.
 */
private fun Modifier.atTheEnd(key: Key, jump: (() -> Unit)?): Modifier = if (jump == null) this else onPreviewKeyEvent { event ->
    val here = event.type == KeyEventType.KeyDown && event.key == key
    if (here && event.nativeKeyEvent.repeatCount == 0) jump()
    here
}

private enum class Panel { NONE, SUBTITLES, AUDIO, QUALITY, ASPECT }

@OptIn(UnstableApi::class)
@Composable
private fun OptionPanel(
    panel: Panel,
    controller: PlayerController,
    settings: app.opentv.core.AppSettings,
    tracks: Tracks,
    variants: List<Channel>,
    currentId: Long?,
    resizeMode: Int,
    onResize: (Int) -> Unit,
    onTune: (Channel) -> Unit,
    firstFocus: FocusRequester,
    onAdjust: (TuningPage) -> Unit,
    onDone: () -> Unit,
) {
    val offLabel = stringResource(R.string.player_subtitles_off)
    val audioOffLabel = stringResource(R.string.player_audio_off)
    val adjustSubtitlesLabel = stringResource(R.string.tune_subtitles_title)
    val adjustSoundLabel = stringResource(R.string.tune_sound_delay)
    val standardLabel = stringResource(R.string.player_quality_standard)
    val fitLabel = stringResource(R.string.player_aspect_fit)
    val fillLabel = stringResource(R.string.player_aspect_fill)
    val stretchLabel = stringResource(R.string.player_aspect_stretch)
    val decoderLabel = stringResource(R.string.player_decoder_title)
    val options: List<Option> = when (panel) {
        // The adjustments go second: after "Off", ahead of what can be a long list of tracks.
        Panel.SUBTITLES -> buildSubtitleOptions(controller, settings, tracks, offLabel, onDone).toMutableList()
            .apply { add(1, Option(adjustSubtitlesLabel, false) { onAdjust(TuningPage.SUBTITLES) }) }
        Panel.AUDIO -> buildAudioOptions(controller, tracks, audioOffLabel, onDone).toMutableList()
            .apply { add(1, Option(adjustSoundLabel, false) { onAdjust(TuningPage.SOUND) }) }
        Panel.QUALITY -> variants.map { v ->
            Option(v.qualityLabel.ifEmpty { standardLabel }, v.id == currentId) { onTune(v); onDone() }
        }
        Panel.ASPECT -> listOf(
            Option(fitLabel, resizeMode == AspectRatioFrameLayout.RESIZE_MODE_FIT) {
                onResize(AspectRatioFrameLayout.RESIZE_MODE_FIT); onDone()
            },
            Option(fillLabel, resizeMode == AspectRatioFrameLayout.RESIZE_MODE_ZOOM) {
                onResize(AspectRatioFrameLayout.RESIZE_MODE_ZOOM); onDone()
            },
            Option(stretchLabel, resizeMode == AspectRatioFrameLayout.RESIZE_MODE_FILL) {
                onResize(AspectRatioFrameLayout.RESIZE_MODE_FILL); onDone()
            },
            Option(decoderLabel, false) { onAdjust(TuningPage.DECODER) },
        )
        Panel.NONE -> emptyList()
    }

    val title = when (panel) {
        Panel.SUBTITLES -> stringResource(R.string.player_subtitles)
        Panel.AUDIO -> stringResource(R.string.player_audio)
        Panel.QUALITY -> stringResource(R.string.player_quality)
        Panel.ASPECT -> stringResource(R.string.player_aspect_ratio_title)
        Panel.NONE -> ""
    }

    Column(
        Modifier
            .widthIn(max = 460.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(Color.Black.copy(alpha = 0.92f))
            .padding(16.dp),
    ) {
        Text(title, style = MaterialTheme.typography.titleMedium, color = Color.White.copy(alpha = 0.7f))
        Spacer(Modifier.height(8.dp))
        Column(
            Modifier.heightIn(max = 260.dp).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            if (options.isEmpty()) {
                Text(stringResource(R.string.player_none_available), color = Color.White.copy(alpha = 0.6f), modifier = Modifier.padding(8.dp))
            }
            options.forEachIndexed { index, option ->
                OptionRow(
                    label = option.label,
                    selected = option.selected,
                    onClick = option.onClick,
                    focusRequester = if (index == 0) firstFocus else null,
                )
            }
        }
    }
}

private data class Option(val label: String, val selected: Boolean, val onClick: () -> Unit)

@OptIn(UnstableApi::class)
private fun buildSubtitleOptions(
    controller: PlayerController,
    settings: app.opentv.core.AppSettings,
    tracks: Tracks,
    offLabel: String,
    onDone: () -> Unit,
): List<Option> {
    val textGroups = tracks.groups.filter { it.type == C.TRACK_TYPE_TEXT }
    val anySelected = textGroups.any { g -> (0 until g.length).any { g.isTrackSelected(it) } }
    val list = mutableListOf<Option>()
    list += Option(offLabel, !anySelected) {
        controller.disableText()
        settings.setSubtitlesEnabled(false)
        onDone()
    }
    textGroups.forEach { group ->
        for (i in 0 until group.length) {
            if (!group.isTrackSupported(i)) continue
            val format = group.getTrackFormat(i)
            list += Option(trackLabel(format.label, format.language, list.size), group.isTrackSelected(i)) {
                controller.selectTrack(group, i)
                settings.setSubtitlesEnabled(true)
                onDone()
            }
        }
    }
    return list
}

@OptIn(UnstableApi::class)
private fun buildAudioOptions(
    controller: PlayerController,
    tracks: Tracks,
    offLabel: String,
    onDone: () -> Unit,
): List<Option> {
    val audioGroups = tracks.groups.filter { it.type == C.TRACK_TYPE_AUDIO }
    val anySelected = audioGroups.any { g -> (0 until g.length).any { g.isTrackSelected(it) } }
    val list = mutableListOf<Option>()
    list += Option(offLabel, !anySelected) {
        controller.disableAudio()
        onDone()
    }
    audioGroups.forEach { group ->
        for (i in 0 until group.length) {
            if (!group.isTrackSupported(i)) continue
            val format = group.getTrackFormat(i)
            list += Option(trackLabel(format.label, format.language, list.size), group.isTrackSelected(i)) {
                controller.selectTrack(group, i)
                onDone()
            }
        }
    }
    return list
}

private fun trackLabel(label: String?, language: String?, index: Int): String {
    if (!label.isNullOrBlank()) return label
    if (!language.isNullOrBlank() && language != "und") {
        return runCatching { Locale(language).displayLanguage.ifBlank { language } }.getOrDefault(language)
    }
    return "Track ${index + 1}"
}

@Composable
private fun OptionRow(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    focusRequester: FocusRequester?,
) {
    SheetRow(onClick, if (focusRequester != null) Modifier.focusRequester(focusRequester) else Modifier) { colour ->
        Text(label, style = MaterialTheme.typography.titleMedium, color = colour, modifier = Modifier.weight(1f))
        if (selected) {
            Icon(Icons.Filled.Check, contentDescription = stringResource(R.string.common_selected), tint = colour)
        }
    }
}

/**
 * One control-bar button. [measureLabel] is the longest text this button may ever show. [plain]: an icon
 * that says it all, see [BarNames.Button.plain].
 */
private data class ChipSpec(
    val icon: ImageVector,
    val label: String,
    val selected: Boolean,
    val measureLabel: String = label,
    val tint: Color? = null,
    val focus: Boolean = false,
    val plain: Boolean = false,
    val onClick: () -> Unit,
)

/**
 * Uniform scale for the whole control bar: text widths are measured at the base style, fixed
 * overhead (icon, padding, icon/text gap, gap between buttons) is added, and the resulting natural
 * width is compared with what's available. Every button then uses the same factor, so no single
 * label gets a special font size. It stops at half size, past which the bar scrolls instead.
 * Measuring the longest possible label keeps the factor stable across state changes (favourite,
 * record).
 */
@Composable
private fun barScale(labels: List<String>, maxWidth: Dp, style: TextStyle): Float {
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    return remember(labels, maxWidth, style, density) {
        val textPx = labels.sumOf { measurer.measure(it, style).size.width }.toFloat()
        val perChipPx = with(density) { (BAR_PAD_HORIZONTAL * 2f + BAR_ICON + BAR_ICON_GAP).toPx() }
        val gapsPx = with(density) { (BAR_GAP_BETWEEN * (labels.size - 1).coerceAtLeast(0).toFloat()).toPx() }
        val naturalPx = textPx + labels.size.toFloat() * perChipPx + gapsPx
        if (naturalPx <= 0f) 1f else (with(density) { maxWidth.toPx() } / naturalPx).coerceIn(0.5f, 1f)
    }
}

/** The buttons that have their name beside them on a television, see [BarNames]. */
@Composable
private fun barNames(chips: List<ChipSpec>, maxWidth: Dp, style: TextStyle): Set<Int> {
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    val buttons = chips.map { it.label to it.plain }
    return remember(buttons, maxWidth, style, density) {
        with(density) {
            // A name brings its own space along, and makes a button out of what was a square.
            val besides = BAR_ICON_GAP + (BAR_PAD_HORIZONTAL - BAR_PAD_VERTICAL) * 2f
            val icons = (BAR_PAD_VERTICAL * 2f + BAR_ICON_TELEVISION) * chips.size.toFloat() + BAR_GAP_TELEVISION * (chips.size - 1).toFloat()
            BarNames.shown(
                buttons.map { (label, plain) -> BarNames.Button(measurer.measure(label, style).size.width + besides.toPx(), plain) },
                room = (maxWidth - icons).toPx(),
            )
        }
    }
}

@kotlin.OptIn(ExperimentalFoundationApi::class)
@Composable
private fun BarChip(
    icon: ImageVector,
    label: String,
    selected: Boolean,
    focusRequester: FocusRequester? = null,
    iconTint: Color? = null,
    iconSize: Dp = BAR_ICON,
    scale: Float = 1f,
    /** Has its name beside the icon. Without, it is there for as long as the remote is on the button. */
    named: Boolean = true,
    /** The button has left the bar, and the highlight was on it. */
    onGone: () -> Unit = {},
    onClick: () -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    // By the time the button is gone, the highlight has been taken from it. This still says what was drawn last.
    val highlighted by rememberUpdatedState(focused)
    DisposableEffect(Unit) { onDispose { if (highlighted) onGone() } }
    val whole = remember { BringIntoViewRequester() }
    // In a bar that is longer than the screen, a button that has just got its name is wider than what was
    // brought into view when the remote came to it.
    LaunchedEffect(focused) {
        if (focused && !named) {
            withFrameNanos {}
            whole.bringIntoView()
        }
    }
    val container = when {
        focused -> MaterialTheme.colorScheme.primary
        selected -> MaterialTheme.colorScheme.primary.copy(alpha = 0.55f)
        else -> Color.White.copy(alpha = 0.14f)
    }
    val content = if (focused) MaterialTheme.colorScheme.onPrimary else Color.White
    val style = MaterialTheme.typography.labelLarge.copy(fontSize = MaterialTheme.typography.labelLarge.fontSize * scale)

    Row(
        modifier = Modifier
            .bringIntoViewRequester(whole)
            .then(if (focusRequester != null) Modifier.focusRequester(focusRequester) else Modifier)
            .onFocusChanged { focused = it.isFocused }
            .clip(RoundedCornerShape(12.dp))
            .background(container)
            .then(
                if (focused) Modifier.border(2.dp * scale, MaterialTheme.colorScheme.primary, RoundedCornerShape(12.dp))
                else Modifier,
            )
            .clickable(onClick = onClick)
            .padding(
                horizontal = (if (named || focused) BAR_PAD_HORIZONTAL else BAR_PAD_VERTICAL) * scale,
                vertical = BAR_PAD_VERTICAL * scale,
            ),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, contentDescription = label, modifier = Modifier.size(iconSize), tint = if (focused) content else (iconTint ?: content))
        if (named || focused) {
            Spacer(Modifier.width(BAR_ICON_GAP * scale))
            Text(label, style = style, color = content, maxLines = 1, softWrap = false)
        }
    }
}

private val BAR_ICON = 18.dp

/** As under a film. The buttons are closer together, since there are more of them. */
private val BAR_ICON_TELEVISION = 24.dp
private val BAR_GAP_TELEVISION = 8.dp
private val BAR_PAD_HORIZONTAL = 14.dp
private val BAR_PAD_VERTICAL = 10.dp
private val BAR_ICON_GAP = 6.dp
private val BAR_GAP_BETWEEN = 10.dp

private const val CONTROLS_TIMEOUT_MILLIS = 5_000L

/** One press of rewind or forward while timeshifting. */
private const val TIMESHIFT_STEP_MILLIS = 30_000L

/** "Paused · 2:35 behind live · up to 30:00 back": above the transport, or alone after a skip. */
@Composable
private fun TimeshiftLine(status: app.opentv.player.timeshift.TimeshiftController.Status, paused: Boolean) {
    if (!status.timeshifted) return
    val text = when {
        status.preparing -> stringResource(R.string.ts_preparing)
        else -> listOfNotNull(
            if (paused) stringResource(R.string.ts_paused) else null,
            stringResource(R.string.ts_behind_live, formatClock(status.behindMillis)),
            if (status.windowMillis > 0) stringResource(R.string.ts_can_rewind, formatClock(status.windowMillis)) else null,
        ).joinToString("  ·  ")
    }
    Text(text, style = MaterialTheme.typography.labelLarge, color = Color(0xFFFFC107))
}

private fun formatClock(millis: Long): String {
    val total = (millis / 1000).coerceAtLeast(0)
    val h = total / 3600
    val m = (total % 3600) / 60
    val s = total % 60
    return if (h > 0) String.format(Locale.US, "%d:%02d:%02d", h, m, s) else String.format(Locale.US, "%d:%02d", m, s)
}

/** How long a "better copy available" offer waits for an answer before leaving. */
private const val SUGGESTION_TIMEOUT_MILLIS = 15_000L
private const val SWITCHED_NOTICE_MILLIS = 10_000L

private fun playerButtonFor(key: Key): PlayerButton? = when (key) {
    Key.DirectionUp -> PlayerButton.UP
    Key.DirectionDown -> PlayerButton.DOWN
    Key.DirectionLeft -> PlayerButton.LEFT
    Key.DirectionRight -> PlayerButton.RIGHT
    Key.Menu -> PlayerButton.MENU
    Key.DirectionCenter, Key.Enter, Key.NumPadEnter -> PlayerButton.OK
    else -> null
}

private fun isSelectKey(key: Key): Boolean =
    key == Key.DirectionCenter || key == Key.Enter || key == Key.NumPadEnter

/** How long the compact channel banner stays up after a zap. */
private const val BANNER_TIMEOUT_MILLIS = 5_000L

/** Longer, for the expanded synopsis — it's there to be read, not glanced at. */
private const val INFO_TIMEOUT_MILLIS = 15_000L

/** Progress-bar refresh while the banner is up. A minute's drift is invisible on a 4px bar. */
private const val CLOCK_TICK_MILLIS = 20_000L
private const val NUMBER_ENTRY_TIMEOUT_MILLIS = 2_000L

/** Maps a remote's number keys (top row and numeric keypad) to a digit, or null for other keys. */
private fun keyToDigit(key: Key): Char? = when (key) {
    Key.Zero, Key.NumPad0 -> '0'
    Key.One, Key.NumPad1 -> '1'
    Key.Two, Key.NumPad2 -> '2'
    Key.Three, Key.NumPad3 -> '3'
    Key.Four, Key.NumPad4 -> '4'
    Key.Five, Key.NumPad5 -> '5'
    Key.Six, Key.NumPad6 -> '6'
    Key.Seven, Key.NumPad7 -> '7'
    Key.Eight, Key.NumPad8 -> '8'
    Key.Nine, Key.NumPad9 -> '9'
    else -> null
}

@Composable
internal fun BoxScope.LiveClockOverlay(settings: AppSettings, showBack: Boolean, statsVisible: Boolean) {
    val clock by settings.liveClock.collectAsState()
    if (clock == AppSettings.LiveClock.OFF) return
    // The chosen corner is physical. The back button follows the reading direction.
    val left = clock == AppSettings.LiveClock.TOP_LEFT
    val atStart = left == (LocalLayoutDirection.current == LayoutDirection.Ltr)
    if (statsVisible && atStart) return
    val besideBack = showBack && atStart
    AndroidView(
        factory = { ctx ->
            // Android handles minute ticks, time zone changes and the user's 12/24-hour preference.
            TextClock(ctx).apply {
                setTextColor(android.graphics.Color.WHITE)
                textSize = 18f
            }
        },
        modifier = Modifier
            .align(if (left) AbsoluteAlignment.TopLeft else AbsoluteAlignment.TopRight)
            .windowInsetsPadding(
                WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal),
            )
            .padding(top = 24.dp, start = if (besideBack) 84.dp else 24.dp, end = 24.dp)
            .background(Color.Black.copy(alpha = 0.65f), RoundedCornerShape(8.dp))
            .padding(horizontal = 12.dp, vertical = 6.dp),
    )
}
