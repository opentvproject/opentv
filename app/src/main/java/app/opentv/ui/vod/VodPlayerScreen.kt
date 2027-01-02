/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.ui.vod

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.SystemClock
import android.provider.OpenableColumns
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.view.WindowManager
import android.widget.TextClock
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.OptIn
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.Timelapse
import androidx.compose.material.icons.filled.Audiotrack
import androidx.compose.material.icons.filled.Cast
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ClosedCaption
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.FastForward
import androidx.compose.material.icons.filled.FastRewind
import androidx.compose.material.icons.filled.FiberManualRecord
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.PowerSettingsNew
import androidx.compose.material.icons.filled.SlowMotionVideo
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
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
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.common.Tracks
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.withStarted
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.PlayerView
import app.opentv.R
import app.opentv.core.AppSettings
import app.opentv.core.ServiceLocator
import app.opentv.core.SleepTimer
import app.opentv.data.model.DownloadStatus
import app.opentv.data.repo.Addons
import app.opentv.data.repo.NextVideo
import app.opentv.data.remote.PortalTitle
import app.opentv.data.remote.server.JellyfinApi
import app.opentv.data.repo.server.MediaServers
import app.opentv.data.work.Downloads
import app.opentv.player.ExternalPlayer
import app.opentv.player.ExternalSubtitle
import app.opentv.core.findActivity
import app.opentv.core.isTelevisionDevice
import app.opentv.core.hasRealActivityHandler
import app.opentv.pairing.SubtitleUploadServer
import app.opentv.player.PlayerController
import app.opentv.player.ServedStream
import app.opentv.player.Standstill
import app.opentv.player.applyLook
import app.opentv.player.isExternalSubtitle
import app.opentv.ui.cast.CastOverlay
import app.opentv.ui.cast.CastSheet
import app.opentv.ui.cast.SubtitlesAway
import app.opentv.ui.cast.forCast
import app.opentv.ui.player.SheetRow
import app.opentv.ui.player.TuningPage
import app.opentv.ui.player.TuningSheet
import app.opentv.ui.player.keepSurfaceInStep
import app.opentv.ui.player.rememberPageSeen
import java.util.Locale
import app.opentv.ui.TakesHighlight
import app.opentv.ui.formatDuration
import app.opentv.ui.isVolumeKey
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Plays a movie or episode: a single non-live stream, with resume and a proper transport bar.
 *
 * The bar is drawn in Compose rather than left to the Media3 view's own controller, because that
 * controller needs the embedded view to hold d-pad focus to be summoned — which it doesn't, on a
 * TV inside Compose, so it reads as "no controls". This is the same self-drawn, auto-hiding bar as
 * the live player, with a seek bar added since a film needs scrubbing.
 *
 * @param goingOn it follows the episode that was on until now, and nobody may be there to answer.
 * @param isCovered whether another page of the app is on top of this one by now.
 */
@OptIn(UnstableApi::class)
@Composable
fun VodPlayerScreen(
    mediaKey: String,
    streamUrl: String,
    title: String,
    userAgent: String,
    onPlayNext: (mediaKey: String, streamUrl: String, title: String) -> Unit,
    onBack: () -> Unit,
    goingOn: Boolean = false,
    isCovered: () -> Boolean = { false },
) {
    // Full-screen video on a phone is watched sideways; rotation is handed back on the way out.
    app.opentv.ui.LandscapeOnPhones()
    app.opentv.ui.HideSystemBars()

    val context = LocalContext.current
    val view = LocalView.current
    val graph = remember { ServiceLocator.get(context) }
    val settings = remember { graph.settings }
    val scope = remember { CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate) }
    // A recording that's still being written plays through the tail-following source. It behaves a
    // little differently in the transport: the "length" is how much has been recorded so far, which
    // keeps growing, and seeking is bounded to that recorded extent.
    val growingRec = remember(streamUrl) { streamUrl.startsWith("optvrec://") }
    // The SMB source lets a recording stored on a NAS play and seek in-app; harmless for the
    // http/file URLs of ordinary VOD.
    val controller = remember {
        PlayerController(
            context, scope, graph.streamingHttpClient, graph.sound, subtitlesEnabled = false,
            nasDataSourceFactory = app.opentv.player.NasDataSource.Factory(graph.settings),
            // Lets an `optvrec://<id>` recording play while it's still being written.
            growingDataSourceFactory =
                app.opentv.player.GrowingRecordingDataSource.Factory(context.applicationContext),
            liveRecording = growingRec,
        )
    }
    // Skip forward/back within the recorded portion. For a growing recording ExoPlayer won't report
    // the item as seekable (no fixed length), so we seek directly, clamped to what's on disk.
    fun seekRelative(deltaMs: Long) {
        val p = controller.player
        val ceiling = if (growingRec) p.bufferedPosition.coerceAtLeast(0L)
        else (p.duration.takeIf { it > 0 } ?: Long.MAX_VALUE)
        val position = p.currentPosition
        val target = (position + deltaMs).coerceIn(0L, ceiling)
        if (target != position) p.seekTo(target)
    }
    val state by controller.state.collectAsState()
    val tracks by controller.tracks.collectAsState()
    app.opentv.ui.player.AutoFrameRate(controller.player)

    var paused by remember { mutableStateOf(false) }
    // Resume prompt: if there's a saved position, ask "continue or start over" before playing rather
    // than silently resuming. Playback is held until the viewer chooses.
    var showResume by remember { mutableStateOf(false) }
    var resumeMs by remember { mutableLongStateOf(0L) }
    var started by remember { mutableStateOf(false) }
    val resumeFocus = remember { FocusRequester() }
    // An episode that comes by itself only waits so long for that answer, unless somebody shows up.
    var answersItself by remember { mutableStateOf(goingOn) }
    var answersInMs by remember { mutableLongStateOf(ANSWER_MILLIS) }
    var vodPanel by remember { mutableStateOf(VodPanel.NONE) }
    // The sheet down the side for subtitle and sound adjustments, when it is open.
    var tuning by remember { mutableStateOf<TuningPage?>(null) }
    val subtitleLook by settings.subtitleLook.collectAsState()
    // Marking a season's intro by hand: the sheet, and the start while the viewer plays on to the end.
    var skipTimesOpen by remember { mutableStateOf(false) }
    var markedIntroStart by remember(mediaKey) { mutableStateOf<Long?>(null) }
    var skipRevision by remember { androidx.compose.runtime.mutableIntStateOf(0) }
    val castManager = remember { graph.castManager }
    // Whether this is what has been given to the television. Something else may be on there until then, or all
    // the time while a recording plays here, and is no business of this page.
    var givenAway by remember(mediaKey) { mutableStateOf(false) }
    val onTelevision by castManager.state.collectAsState()
    val castState = if (givenAway) onTelevision else app.opentv.cast.CastState.Idle
    fun isAway() = givenAway && castManager.state.value !is app.opentv.cast.CastState.Idle

    // Subtitle files added to the title, and looking for some online.
    val added = remember(mediaKey) {
        AddedSubtitles(
            context, graph.subtitles, scope, mediaKey,
            showFile = { if (isAway()) castManager.showSubtitle(it.forCast()) else controller.setExternalSubtitle(it) },
            showTrack = controller::selectTrack,
        )
    }
    var findingSubtitles by remember { mutableStateOf(false) }
    val subtitleSearch = remember(mediaKey) {
        SubtitleSearch(
            graph.subtitles, added, scope, mediaKey,
            framesPerSecond = { controller.tracks.value.framesPerSecond() },
            onDone = { findingSubtitles = false },
        )
    }
    val castSheet = remember { CastSheet() }
    fun isSheetOpen() = tuning != null || skipTimesOpen || findingSubtitles || castSheet.page != null
    val sheetOpen = isSheetOpen()
    fun closeSheet() { tuning = null; skipTimesOpen = false; findingSubtitles = false; castSheet.close() }
    fun findSubtitles() { findingSubtitles = true; subtitleSearch.open() }
    val panelFocus = remember { FocusRequester() }
    var positionMs by remember { mutableLongStateOf(0L) }
    var durationMs by remember { mutableLongStateOf(0L) }
    val standstill = remember { Standstill() }
    var standsStill by remember { mutableStateOf(false) }
    var scrubbing by remember { mutableStateOf(false) }
    var scrubValue by remember { mutableFloatStateOf(0f) }
    // Playback speed: films, episodes, catch-up and recordings alike. Back to normal for each new item.
    var speed by remember(streamUrl) { mutableFloatStateOf(1f) }
    LaunchedEffect(speed) { controller.player.setPlaybackSpeed(speed) }
    var nextEpisode by remember(mediaKey) { mutableStateOf<NextVideo?>(null) }
    var nextEpisodeDismissed by remember(mediaKey) { mutableStateOf(false) }
    var showExternalSubtitleDialog by remember { mutableStateOf(false) }

    var controlsVisible by remember { mutableStateOf(true) }
    var interaction by remember { androidx.compose.runtime.mutableIntStateOf(0) }
    // Bumped to start the film again after the screen was taken away and came back.
    var restartToken by remember { androidx.compose.runtime.mutableIntStateOf(0) }
    val barFocus = remember { FocusRequester() }
    val nextFocus = remember { FocusRequester() }
    val rewindFocus = remember { FocusRequester() }
    val forwardFocus = remember { FocusRequester() }
    val rootFocus = remember { FocusRequester() }

    fun reveal() { controlsVisible = true; interaction++ }

    fun pause(now: Boolean) {
        paused = now
        controller.setPaused(now)
    }

    // Another app has the sound now, or has given it back.
    DisposableEffect(controller) {
        controller.onSoundTaken = { taken ->
            if (taken != paused) {
                pause(taken)
                // They say why the picture stands still, and have the button to go on.
                if (taken) reveal()
            }
        }
        onDispose { controller.onSoundTaken = null }
    }

    // The transport chips and the focused TV seek bar share the native skip behavior.
    // A hold accelerates the distance, not the rate of seek requests.
    fun seekStep(direction: Int, multiplier: Int = 1) {
        if (growingRec) {
            seekRelative(15_000L * direction * multiplier)
        } else if (multiplier == 1) {
            if (direction < 0) controller.seekBackward() else controller.seekForward()
        } else if (controller.isSeekable &&
            controller.player.isCommandAvailable(Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM)
        ) {
            // Read the increments configured by PlayerController rather than duplicating them.
            val p = controller.player
            val increment = if (direction < 0) p.seekBackIncrement else p.seekForwardIncrement
            seekRelative(increment * direction * multiplier)
        }
        interaction++
    }

    /** The buttons for play and pause that many remotes have; some have one for both. False for any other [key]. */
    fun remotePause(key: Key): Boolean {
        pause(
            when (key) {
                Key.MediaPlayPause -> !paused
                Key.MediaPause -> true
                Key.MediaPlay -> false
                else -> return false
            },
        )
        reveal()
        return true
    }

    // A channel of a Stremio add-on, which has neither an end nor a place to carry on from.
    val isChannel = Addons.isLive(mediaKey)
    // Whether another app or a television can have it too: a recording or a download plays from a file or
    // share that only OpenTV can read.
    val fromProvider = remember(streamUrl) { streamUrl.startsWith("http", ignoreCase = true) || PortalTitle.of(streamUrl) != null }

    // Casting: phones and tablets only.
    val castAvailable = fromProvider && remember { !context.isTelevisionDevice() }

    // An episode, of a provider or an add-on. It has a season to mark an intro for, and one after it.
    var isEpisode by remember(mediaKey) { mutableStateOf(mediaKey.startsWith("ep:")) }
    LaunchedEffect(mediaKey) {
        val episodeId = mediaKey.removePrefix("ep:").takeIf { it != mediaKey }?.toLongOrNull()
        nextEpisode = episodeId?.let { graph.catalogRepository.nextEpisode(it) }?.let { next ->
            // Out of the Library it goes on with the next one there: maybe there is no internet where they watch.
            val download = if (fromProvider) null else graph.downloadRepository.byMediaKey("ep:${next.id}")
            NextVideo.OfProvider(next, download?.takeIf { it.status == DownloadStatus.COMPLETED }?.let { Downloads.playbackUrl(it.filePath) })
        }
        if (Addons.isKey(mediaKey)) {
            isEpisode = graph.addons.watched(mediaKey)?.season != null
            nextEpisode = graph.addons.following(mediaKey)
        }
    }

    // Going on to the next episode finishes this one, however little of it is left.
    var movedOn by remember(mediaKey) { mutableStateOf(false) }

    // For a title on a portal, or on a media server, which knows its skip times and subtitle files,
    // and can turn it into something this device plays. Null for everything else.
    var served by remember(mediaKey) { mutableStateOf<ServedStream?>(null) }

    // Intros and recaps to skip, and where the end credits start.
    val skipMode by settings.skipMode.collectAsState()
    val serverSkips = (served as? MediaServers.TitleStream)?.let { it.playback.collectAsState().value.skips }.orEmpty()
    val skipPlan = rememberSkipPlan(mediaKey, tracks, if (growingRec) 0L else durationMs, serverSkips, skipRevision)
    val skip = remember {
        SkipControl { target ->
            controller.player.seekTo(target)
            positionMs = target
        }
    }
    LaunchedEffect(mediaKey) { skip.reset() }
    LaunchedEffect(skipPlan) { skip.plan = skipPlan }

    val nextEpisodeRemainingMs = (durationMs - positionMs).coerceAtLeast(0L)
    // The next episode is offered as the credits start, or for the last minute when nobody knows.
    val nextEpisodeFromMs = skipPlan.creditsStartMillis ?: (durationMs - 60_000L)
    val showNextEpisodePrompt = nextEpisode != null && !nextEpisodeDismissed && !sheetOpen &&
        durationMs > 0L && positionMs >= nextEpisodeFromMs

    // "Play next" gets the focus when it is what brought the controls up. Someone already using them
    // must not have OK turned into "next episode" under their thumb.
    var promptFirst by remember { mutableStateOf(false) }
    LaunchedEffect(showNextEpisodePrompt) {
        promptFirst = showNextEpisodePrompt && !controlsVisible
        if (showNextEpisodePrompt) {
            reveal()
            // An add-on has to be asked what it plays from. By the time it is wanted, that is known.
            nextEpisode?.address()
        }
    }
    // A button that goes away with the focus on it leaves a remote with nothing to act on.
    var somethingFocused by remember { mutableStateOf(false) }
    val skipOnBar = controlsVisible && skip.showing(withControls = true)
    TakesHighlight(showNextEpisodePrompt, skipOnBar) {
        if (controlsVisible && !sheetOpen && !somethingFocused) barFocus.requestFocus()
    }

    fun handlePickedSubtitleUri(uri: Uri?) {
        if (uri == null) return
        runCatching {
            context.contentResolver.takePersistableUriPermission(
                uri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION,
            )
        }
        val name = subtitleDisplayName(context, uri)
        val mimeType = SubtitleUploadServer.subtitleMimeTypeForName(
            name,
            context.contentResolver.getType(uri),
        )
        if (mimeType == null) {
            Toast.makeText(context, R.string.player_external_subtitle_unsupported, Toast.LENGTH_LONG).show()
        } else {
            added.add(uri, name, mimeType)
            reveal()
        }
    }

    val openDocumentLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument(),
        ::handlePickedSubtitleUri,
    )
    val getContentLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.GetContent(),
        ::handlePickedSubtitleUri,
    )

    fun launchExternalSubtitlePicker() {
        val mimeTypes = arrayOf("text/*", "application/x-subrip", "application/ttml+xml", "application/octet-stream")
        val openDocIntent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
            putExtra(Intent.EXTRA_MIME_TYPES, mimeTypes)
        }
        val getContentIntent = Intent(Intent.ACTION_GET_CONTENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
        }
        when {
            hasRealActivityHandler(context, openDocIntent) -> {
                try {
                    openDocumentLauncher.launch(mimeTypes)
                } catch (_: ActivityNotFoundException) {
                    showExternalSubtitleDialog = true
                }
            }
            hasRealActivityHandler(context, getContentIntent) -> {
                try {
                    getContentLauncher.launch("*/*")
                } catch (_: ActivityNotFoundException) {
                    showExternalSubtitleDialog = true
                }
            }
            else -> showExternalSubtitleDialog = true
        }
    }

    // The same for as long as it is on a television. A channel only has what is in it.
    val away = remember(mediaKey) { SubtitlesAway(castManager, controller, added, ::findSubtitles, ::launchExternalSubtitlePicker).takeIf { !isChannel } }

    /** How far somebody has got who leaves at [positionMillis]: nobody has to carry on with the credits. */
    fun reached(positionMillis: Long, durationMillis: Long): Long =
        if (movedOn) maxOf(positionMillis, durationMillis) else skip.plan.reached(positionMillis)

    /**
     * Saves where the film was.
     *
     * Stopping the player resets its position to zero, so anything that wants to remember
     * where the film was has to read the position *before* the stop and hand it over.
     */
    suspend fun savePositionAt(positionMillis: Long, durationMillis: Long) {
        val dur = durationMillis.takeIf { it > 0 && !isChannel } ?: return
        if (positionMillis > 5_000) {
            graph.playbackPositions.upsert(
                app.opentv.data.model.PlaybackPosition(
                    profileId = settings.activeProfileId.value,
                    mediaKey = mediaKey,
                    positionMillis = reached(positionMillis, dur),
                    durationMillis = dur,
                    updatedAtMillis = System.currentTimeMillis(),
                ),
            )
        }
    }

    suspend fun savePosition() {
        val player = controller.player
        savePositionAt(player.currentPosition, player.duration)
    }

    fun playNextEpisode() {
        val next = nextEpisode ?: return
        // Pressed while the countdown runs out, or twice while an add-on is still being asked.
        if (movedOn) return
        movedOn = true
        // Taken now: when this screen goes, a file that broke off may just be being opened again, its length unknown.
        val position = positionMs
        val duration = durationMs
        scope.launch {
            val url = next.address()
            if (url != null) {
                savePositionAt(position, duration)
                onPlayNext(next.mediaKey, url, next.title)
            } else {
                movedOn = false
                nextEpisodeDismissed = true
                Toast.makeText(context, R.string.addon_no_streams, Toast.LENGTH_LONG).show()
            }
        }
    }

    // For a media server or Trakt, which keep track of what is watched as well.
    val viewing = remember(mediaKey) { graph.watchReporter.viewing(mediaKey, settings.activeProfileId.value) }

    // Not every file has all of its last minute. If one breaks off once the next episode has been offered,
    // that is its end: going on is worth more than a message, or a picture that stands still.
    val over = state is PlayerController.State.Ended ||
        nextEpisode != null && durationMs > 0L && positionMs >= nextEpisodeFromMs &&
        (standsStill || (state as? PlayerController.State.Error)?.canRetry == false)
    LaunchedEffect(over, nextEpisode, nextEpisodeDismissed, paused) {
        if (over) {
            savePosition()
            viewing.stop(controller.player.currentPosition, controller.player.duration)
            if (nextEpisode != null && !nextEpisodeDismissed && !paused) {
                playNextEpisode()
            }
        }
    }

    // Keep the screen awake during playback — see the note in PlayerScreen; a film is exactly when
    // the screensaver must not fire.
    //
    // If the box sleeps anyway (standby), the film stops with the picture and picks up where it
    // was when the viewer comes back; stopping it for good is the transport bar's "Turn off".
    val appMode by settings.appMode.collectAsState()
    val isTelevision = appMode == AppSettings.AppMode.TV
    app.opentv.core.KeepScreenAwake()
    DisposableEffect(Unit) {
        // A channel that is being left for the film keeps its stream open until its page has faded away,
        // which would be one too many for an account that allows one.
        graph.stopLiveVideo()
        onDispose {
            // Read first, and saved by something that outlives this screen.
            val position = controller.player.currentPosition
            val duration = controller.player.duration
            graph.scope.launch { savePositionAt(position, duration) }
            // On the television it hasn't stopped but plays on: see castTo.
            if (!givenAway || castManager.activeDevice == null) viewing.stop(reached(position, duration), duration)
            // Why it didn't work there is nothing for the next page to say.
            castManager.dismissFailure()
            controller.release()
            scope.cancel()
        }
    }

    /** @param standing opens it, and leaves it standing at its first picture. */
    fun begin(fromMillis: Long, standing: Boolean = false) {
        if (started) served = served?.anew()
        givenAway = false
        paused = standing
        controller.play(
            PlayerController.Request(
                url = streamUrl,
                title = title,
                userAgent = userAgent,
                startPositionMillis = fromMillis,
                isLive = isChannel,
                externalSubtitle = added.loaded,
                served = served,
            ),
            debounce = false,
            paused = standing,
        )
        started = true
    }

    var castPickerVisible by remember { mutableStateOf(false) }
    // Where the film is on the television, so it carries on from there when it comes back.
    var castAtMs by remember(mediaKey) { mutableLongStateOf(0L) }
    LaunchedEffect(castState) {
        val status = (castState as? app.opentv.cast.CastState.Casting)?.status ?: return@LaunchedEffect
        if (status.positionSeconds > 0) castAtMs = (status.positionSeconds * 1000).toLong()
        val playing = status.playerState == app.opentv.cast.CastPlayerState.PLAYING
        if (playing || status.playerState == app.opentv.cast.CastPlayerState.PAUSED) {
            viewing.goesBy(castManager.address?.let(JellyfinApi::sessionId))
            viewing.update(
                playing, castAtMs, ((status.durationSeconds ?: 0.0) * 1000).toLong(), SystemClock.elapsedRealtime(),
            )
        }
    }

    fun castTo(device: app.opentv.cast.CastDevice, at: Long) {
        val duration = controller.player.duration
        val subtitles = away?.going()
        castAtMs = at
        givenAway = true
        showResume = false
        scope.launch { savePositionAt(at, duration) }
        controller.stop()
        val watched = viewing
        val plan = skip.plan
        val positions = graph.playbackPositions
        val profile = settings.activeProfileId.value
        val key = mediaKey
        castManager.cast(
            device,
            app.opentv.cast.CastRequest(
                rawUrl = streamUrl,
                title = title,
                defaultUserAgent = userAgent,
                live = isChannel,
                startMillis = at,
                lengthMillis = duration.coerceAtLeast(0L),
                served = served?.anew(),
                subtitles = subtitles?.first ?: app.opentv.cast.CastSubtitles(),
                subtitleOfItsOwn = subtitles?.second,
                // Runs even if this screen has gone: the place reached on the television is kept.
                onStopped = { positionMillis, durationMillis ->
                    val reached = plan.reached(positionMillis)
                    withContext(Dispatchers.Main) { watched.stop(reached, durationMillis) }
                    if (positionMillis > 5_000 && durationMillis > 0) {
                        positions.upsert(
                            app.opentv.data.model.PlaybackPosition(
                                profileId = profile,
                                mediaKey = key,
                                positionMillis = reached,
                                durationMillis = durationMillis,
                                updatedAtMillis = System.currentTimeMillis(),
                            ),
                        )
                    }
                },
            ),
        )
    }

    /** Plays it from [fromMillis]: on the television, if there is something on it already, as with a change of channel. */
    fun start(fromMillis: Long, standing: Boolean = false) {
        val television = castManager.activeDevice
        if (castAvailable && television != null) castTo(television, fromMillis) else begin(fromMillis, standing)
    }

    val stopsUnseen = isTelevision || remember { context.isTelevisionDevice() }
    var stoppedWithTheScreen by remember { mutableStateOf(false) }
    val pageSeen = rememberPageSeen()

    // Decide how to start: a live recording never resumes; otherwise, if there's a meaningful saved
    // position, show the resume prompt and wait for the choice. No saved position → just play.
    LaunchedEffect(mediaKey) {
        // Said of the title before, if this is a recording that began while nobody was there.
        stoppedWithTheScreen = false
        // Whoever presses pause from here on means this one, even if it has yet to begin: on a box that is
        // busy with its guide, all of this can take a moment.
        paused = false
        served = graph.mediaServers.stream(mediaKey, streamUrl)
            ?: graph.addons.served(mediaKey, streamUrl)
            ?: graph.catalogRepository.served(streamUrl)
        added.restore()
        val saved = graph.playbackPositions.get(settings.activeProfileId.value, mediaKey)
            ?.takeIf { !it.isFinished }?.positionMillis ?: 0L
        when {
            // It has been on the television all the while that this page was closed.
            castAvailable && castManager.isShowing(streamUrl) -> givenAway = true
            !growingRec && saved > RESUME_MIN_MILLIS -> {
                resumeMs = saved
                showResume = true
            }
            else -> {
                // Put up by such a recording, it would only be heard: see below.
                if (stopsUnseen) pageSeen()
                start(0L, standing = paused)
            }
        }
    }

    val tracksKnown = tracks.groups.isNotEmpty()
    LaunchedEffect(mediaKey, tracksKnown) {
        away?.known(tracks)
        if (tracksKnown && settings.subtitlesByItself.value) added.switchOn(tracks)
    }

    // Back from the screen going off (see the lifecycle observer below): carry on where it stopped.
    var stoppedAtMs by remember { mutableLongStateOf(0L) }
    LaunchedEffect(restartToken) {
        if (restartToken > 0) begin(stoppedAtMs)
    }

    // Periodic position save, only once playback has actually started.
    LaunchedEffect(started) {
        if (!started) return@LaunchedEffect
        while (isActive) {
            delay(15_000)
            savePosition()
        }
    }

    // Put focus on the resume prompt's default action when it appears.
    TakesHighlight(showResume) { if (showResume) resumeFocus.requestFocus() }

    // On a television, the box takes the screen away when the set is left alone — that is the
    // screensaver, and it is the television going dark. A television that keeps talking to an
    // empty room is not a television, so the film stops with the picture, and starts again
    // where it was when the viewer comes back.
    // On any device it stops for a channel that a reminder puts on top of it, and stops at once: the page
    // itself only goes when the two have faded into each other, and an account may allow one stream.
    val lifecycleOwner = LocalLifecycleOwner.current
    LaunchedEffect(showResume, answersItself) {
        if (!showResume || !answersItself) return@LaunchedEffect
        // Not while the screen is off.
        lifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
            answersInMs = ANSWER_MILLIS
            // On this thread, by whose clock a test lets the seconds pass.
            withContext(Dispatchers.Main) {
                while (answersInMs > 0) {
                    delay(1_000)
                    answersInMs -= 1_000
                }
            }
            showResume = false
            start(resumeMs)
        }
    }
    DisposableEffect(lifecycleOwner, stopsUnseen) {
        val observer = LifecycleEventObserver { _, event ->
            val outOfSight = event == Lifecycle.Event.ON_STOP && stopsUnseen ||
                event == Lifecycle.Event.ON_PAUSE && isCovered()
            val inSight = event == Lifecycle.Event.ON_START || event == Lifecycle.Event.ON_RESUME
            when {
                // With the "resume?" question still open there is nothing to stop, nor while the film is
                // on a television instead.
                outOfSight && started && !stoppedWithTheScreen && !isAway() -> {
                    // Read where the film was before the stop — stopping resets the
                    // position to zero, so the save has to come first.
                    val position = controller.player.currentPosition
                    val duration = controller.player.duration
                    stoppedAtMs = position
                    graph.scope.launch { savePositionAt(position, duration) }
                    viewing.stop(reached(position, duration), duration)
                    controller.stop()
                    stoppedWithTheScreen = true
                }
                inSight && stoppedWithTheScreen && !isCovered() -> {
                    stoppedWithTheScreen = false
                    // Wake up with the film still on, where it was left.
                    restartToken++
                }
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    // Sleep timer: leave the film when the armed deadline passes (position is saved on dispose).
    val sleepDeadline by SleepTimer.deadline.collectAsState()
    LaunchedEffect(sleepDeadline) {
        val d = sleepDeadline ?: return@LaunchedEffect
        val wait = d - System.currentTimeMillis()
        if (wait > 0) delay(wait)
        SleepTimer.clear()
        onBack()
    }

    // Poll position/duration for the seek bar while the film plays.
    LaunchedEffect(Unit) {
        while (isActive) {
            if (!scrubbing) {
                positionMs = controller.player.currentPosition.coerceAtLeast(0)
                // A growing recording has no fixed length; the recorded-so-far extent (how far you
                // can skip ahead) is what's been read into the buffer.
                durationMs = if (growingRec) controller.player.bufferedPosition.coerceAtLeast(0)
                else controller.player.duration.takeIf { it > 0 } ?: 0
                // Not before there is a picture: the button's few seconds would be spent behind the
                // "resume?" question.
                if (!showResume && durationMs > 0 && !isAway()) {
                    skip.update(
                        positionMs, SystemClock.elapsedRealtime(), skipMode,
                        playing = state is PlayerController.State.Playing && !paused,
                    )
                    if (state is PlayerController.State.Playing) {
                        viewing.goesBy(controller.address?.let(JellyfinApi::sessionId))
                        viewing.update(!paused, positionMs, durationMs, SystemClock.elapsedRealtime())
                    }
                }
            }
            standsStill = Standstill.TOO_LONG_MILLIS <= standstill.millis(
                controller.player.currentPosition, SystemClock.elapsedRealtime(),
                meantToMove = controller.hasPlayed && !paused && !scrubbing,
            )
            delay(500)
        }
    }

    // Auto-hide when playing and not paused/scrubbing and no picker open. A growing recording dips in
    // and out of Buffering as it rides the write head, so for that case Buffering counts as "playing"
    // here — otherwise a single hiccup would pin the transport bar on screen for the rest of the watch.
    LaunchedEffect(controlsVisible, interaction, state, paused, scrubbing, vodPanel, showNextEpisodePrompt, showExternalSubtitleDialog) {
        val activelyPlaying = state is PlayerController.State.Playing ||
            (growingRec && state is PlayerController.State.Buffering)
        if (controlsVisible && !showNextEpisodePrompt && !showExternalSubtitleDialog &&
            !paused && !scrubbing && vodPanel == VodPanel.NONE && activelyPlaying
        ) {
            delay(5_000)
            controlsVisible = false
        }
    }

    LaunchedEffect(controlsVisible, vodPanel, showResume, sheetOpen) {
        // The sheet takes the focus itself; when it closes this hands it back.
        if (showResume || sheetOpen) return@LaunchedEffect
        if (controlsVisible) delay(40)
        // Not on the way out, see [TakesHighlight].
        lifecycleOwner.lifecycle.withStarted {
            runCatching {
                when {
                    !controlsVisible -> rootFocus
                    vodPanel != VodPanel.NONE -> panelFocus
                    showNextEpisodePrompt && promptFirst -> nextFocus
                    else -> barFocus
                }.requestFocus()
            }
        }
    }

    fun handleBack() {
        val activelyPlaying = state is PlayerController.State.Playing ||
            (growingRec && state is PlayerController.State.Buffering)
        when {
            showResume -> onBack()
            showExternalSubtitleDialog -> showExternalSubtitleDialog = false
            findingSubtitles && subtitleSearch.back() -> Unit
            sheetOpen -> closeSheet()
            vodPanel != VodPanel.NONE -> vodPanel = VodPanel.NONE
            controlsVisible && activelyPlaying && !paused -> controlsVisible = false
            else -> onBack()
        }
    }
    // A phone's back gesture; the remote's Back key is taken in the key handler below.
    BackHandler { handleBack() }

    val repeatSeekEnabled = isTelevision && controlsVisible && !showResume &&
        vodPanel == VodPanel.NONE && !showExternalSubtitleDialog && !stoppedWithTheScreen

    // The remote's own buttons for the film, which work without the bar too.
    val remoteDrives = !showResume && !sheetOpen && !stoppedWithTheScreen && castState is app.opentv.cast.CastState.Idle

    Box(
        Modifier
            .fillMaxSize()
            .background(Color.Black)
            .repeatVodSeekOnHold(
                enabled = remoteDrives && !isChannel,
                mediaKey = mediaKey,
                directionForKey = { key ->
                    when (key) {
                        Key.MediaRewind -> -1
                        Key.MediaFastForward -> 1
                        else -> null
                    }
                },
                onStep = { direction, multiplier ->
                    reveal()
                    seekStep(direction, multiplier)
                },
            )
            .onPreviewKeyEvent { event ->
                // Pressed down: the key that chose "Play next" has yet to come up.
                if (showResume && event.type == KeyEventType.KeyDown) answersItself = false
                when {
                    // Compose would spend this press on moving the focus from a button to the player
                    // around it, and nothing would seem to happen. So both halves are taken here.
                    event.key == Key.Back || event.key == Key.Escape -> {
                        if (event.type == KeyEventType.KeyUp) handleBack()
                        true
                    }
                    sheetOpen || isVolumeKey(event.key) -> false
                    // Held down, a button repeats itself: once is enough.
                    remoteDrives && event.type == KeyEventType.KeyDown && event.nativeKeyEvent.repeatCount == 0 &&
                        remotePause(event.key) -> true
                    // "Skip intro" is on an otherwise clear screen: OK presses it.
                    event.type == KeyEventType.KeyDown && !controlsVisible && !showResume &&
                        isVodSelectKey(event.key) && skip.showing(withControls = false) && skip.press() -> true
                    event.type == KeyEventType.KeyDown && !controlsVisible -> { reveal(); true }
                    event.type == KeyEventType.KeyDown -> { interaction++; false }
                    else -> false
                }
            }
            .focusRequester(rootFocus)
            .onFocusChanged { somethingFocused = it.hasFocus }
            .focusable()
            .pointerInput(Unit) {
                detectTapGestures {
                    when {
                        // Asked for now: this is set up once, and would go on knowing what was open then.
                        isSheetOpen() -> closeSheet()
                        showResume -> answersItself = false
                        controlsVisible -> controlsVisible = false
                        else -> reveal()
                    }
                }
            },
    ) {
        AndroidView(
            modifier = Modifier.fillMaxSize(),
            factory = { ctx ->
                PlayerView(ctx).keepSurfaceInStep().apply {
                    player = controller.player
                    useController = false
                    layoutParams = ViewGroup.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT,
                    )
                }
            },
            update = { it.subtitleView?.applyLook(subtitleLook) },
        )

        when (val current = state) {
            is PlayerController.State.Buffering ->
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        CircularProgressIndicator()
                        Spacer(Modifier.height(16.dp))
                        Text(current.title, color = Color.White)
                    }
                }

            is PlayerController.State.Error ->
                Box(
                    Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.85f)),
                    contentAlignment = Alignment.Center,
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = Modifier.padding(48.dp),
                    ) {
                        Text(current.title, style = MaterialTheme.typography.headlineSmall, color = Color.White)
                        Spacer(Modifier.height(12.dp))
                        Text(current.message, color = Color.White.copy(alpha = 0.85f), textAlign = TextAlign.Center)
                        Spacer(Modifier.height(24.dp))
                        Button(onClick = { controller.retry() }) { Text(stringResource(R.string.common_try_again)) }
                    }
                }

            else -> Unit
        }

        val showBack = controlsVisible && !showResume && vodPanel == VodPanel.NONE && !showExternalSubtitleDialog
        if (state is PlayerController.State.Playing && remoteDrives &&
            !showExternalSubtitleDialog && vodPanel == VodPanel.NONE
        ) {
            PlaybackClock(settings, mediaKey, showBack)
        }
        if (showBack) {
            VodBackButton(
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .windowInsetsPadding(
                        WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal),
                    )
                    .padding(24.dp),
                onClick = onBack,
            )
        }

        AnimatedVisibility(
            visible = controlsVisible && !showResume,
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
                if (vodPanel == VodPanel.SPEED) {
                    SpeedPanel(
                        current = speed,
                        firstFocus = panelFocus,
                        onPick = { speed = it; vodPanel = VodPanel.NONE; interaction++ },
                    )
                    Spacer(Modifier.height(16.dp))
                } else if (vodPanel != VodPanel.NONE) {
                    TrackPanel(
                        panel = vodPanel,
                        controller = controller,
                        tracks = tracks,
                        added = added,
                        firstFocus = panelFocus,
                        onFindSubtitles = {
                            vodPanel = VodPanel.NONE
                            controlsVisible = false
                            findSubtitles()
                        },
                        onAddExternalSubtitle = {
                            vodPanel = VodPanel.NONE
                            launchExternalSubtitlePicker()
                        },
                        onTune = { page ->
                            vodPanel = VodPanel.NONE
                            controlsVisible = false
                            tuning = page
                        },
                        onDone = { vodPanel = VodPanel.NONE; interaction++ },
                    )
                    Spacer(Modifier.height(16.dp))
                }

                if (growingRec) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            Icons.Filled.FiberManualRecord,
                            contentDescription = null,
                            tint = Color(0xFFE53935),
                            modifier = Modifier.size(14.dp),
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            stringResource(R.string.rec_watching_live_badge),
                            style = MaterialTheme.typography.labelLarge,
                            color = Color(0xFFE53935),
                        )
                    }
                    Spacer(Modifier.height(4.dp))
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        title,
                        style = MaterialTheme.typography.headlineSmall,
                        color = Color.White,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    // Here rather than among the buttons below: on a phone those fill the row, and
                    // what came last was squeezed to nothing.
                    if (showNextEpisodePrompt) {
                        Spacer(Modifier.width(16.dp))
                        Text(
                            stringResource(R.string.player_next_episode_in, formatDuration(nextEpisodeRemainingMs)),
                            style = MaterialTheme.typography.bodyMedium,
                            color = Color.White.copy(alpha = 0.85f),
                        )
                        Spacer(Modifier.width(12.dp))
                        PromptButton(
                            stringResource(R.string.player_play_next),
                            Icons.Filled.SkipNext,
                            Modifier.focusRequester(nextFocus),
                            onClick = ::playNextEpisode,
                        )
                        Spacer(Modifier.width(8.dp))
                        VodChip(
                            Icons.Filled.Close,
                            stringResource(R.string.player_dismiss_next),
                            labelOnlyWhenFocused = true,
                        ) { nextEpisodeDismissed = true }
                    } else if (skipOnBar) {
                        Spacer(Modifier.width(16.dp))
                        SkipButton(skip) { interaction++ }
                    }
                }
                Spacer(Modifier.height(8.dp))

                // A channel has no timeline.
                if (!isChannel) {
                    // On TV, left/right seek without leaving the focused slider; down still reaches
                    // the transport buttons. Keep the existing keyboard behavior outside TV mode.
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(formatDuration(if (scrubbing) scrubValue.toLong() else positionMs), color = Color.White)
                        Spacer(Modifier.width(12.dp))
                        Slider(
                            value = if (scrubbing) scrubValue else positionMs.toFloat(),
                            valueRange = 0f..(durationMs.takeIf { it > 0 }?.toFloat() ?: 1f),
                            onValueChange = { scrubbing = true; scrubValue = it; interaction++ },
                            onValueChangeFinished = {
                                controller.player.seekTo(scrubValue.toLong())
                                positionMs = scrubValue.toLong()
                                scrubbing = false
                                interaction++
                            },
                            modifier = Modifier
                                .weight(1f)
                                .repeatVodSeekOnHold(
                                    enabled = repeatSeekEnabled,
                                    mediaKey = mediaKey,
                                    directionForKey = { key ->
                                        when (key) {
                                            Key.DirectionLeft -> -1
                                            Key.DirectionRight -> 1
                                            else -> null
                                        }
                                    },
                                    onStep = ::seekStep,
                                )
                                .focusProperties {
                                    left = rewindFocus
                                    right = forwardFocus
                                    down = barFocus
                                }
                                .onPreviewKeyEvent { event ->
                                    if (event.type == KeyEventType.KeyDown &&
                                        (event.key == Key.DirectionLeft || event.key == Key.DirectionRight)
                                    ) {
                                        val target = if (event.key == Key.DirectionLeft) rewindFocus else forwardFocus
                                        runCatching { target.requestFocus() }
                                        true
                                    } else false
                                },
                        )
                        Spacer(Modifier.width(12.dp))
                        Text(formatDuration(durationMs), color = Color.White)
                    }

                    Spacer(Modifier.height(10.dp))
                }

                // It scrolls, so nothing is ever cut off: how much fits depends on the screen and on
                // how long the words are in this language.
                Row(
                    Modifier.horizontalScroll(rememberScrollState()),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (!isChannel) {
                        VodChip(
                            icon = Icons.Filled.FastRewind,
                            label = stringResource(R.string.player_rewind),
                            focusRequester = rewindFocus,
                            labelOnlyWhenFocused = !isTelevision,
                            modifier = Modifier.repeatVodSeekOnHold(
                                enabled = repeatSeekEnabled,
                                mediaKey = mediaKey,
                                directionForKey = { key -> if (isVodSelectKey(key)) -1 else null },
                                onStep = ::seekStep,
                            ),
                        ) { seekStep(-1) }
                        Spacer(Modifier.width(10.dp))
                    }
                    VodChip(
                        icon = if (paused) Icons.Filled.PlayArrow else Icons.Filled.Pause,
                        label = if (paused) stringResource(R.string.common_play) else stringResource(R.string.player_pause),
                        focusRequester = barFocus,
                        labelOnlyWhenFocused = !isTelevision,
                    ) {
                        pause(!paused)
                        interaction++
                    }
                    if (!isChannel) {
                        Spacer(Modifier.width(10.dp))
                        VodChip(
                            icon = Icons.Filled.FastForward,
                            label = stringResource(R.string.player_forward),
                            focusRequester = forwardFocus,
                            labelOnlyWhenFocused = !isTelevision,
                            modifier = Modifier.repeatVodSeekOnHold(
                                enabled = repeatSeekEnabled,
                                mediaKey = mediaKey,
                                directionForKey = { key -> if (isVodSelectKey(key)) 1 else null },
                                onStep = ::seekStep,
                            ),
                        ) { seekStep(1) }
                    }
                    Spacer(Modifier.width(20.dp))
                    VodChip(Icons.Filled.ClosedCaption, stringResource(R.string.player_subtitles)) {
                        vodPanel = if (vodPanel == VodPanel.SUBTITLES) VodPanel.NONE else VodPanel.SUBTITLES
                        interaction++
                    }
                    Spacer(Modifier.width(10.dp))
                    VodChip(Icons.Filled.Audiotrack, stringResource(R.string.player_audio)) {
                        vodPanel = if (vodPanel == VodPanel.AUDIO) VodPanel.NONE else VodPanel.AUDIO
                        interaction++
                    }
                    if (!isChannel) {
                        Spacer(Modifier.width(10.dp))
                        VodChip(
                            Icons.Filled.SlowMotionVideo,
                            stringResource(R.string.speed_title) + " " + stringResource(R.string.speed_value, speedLabel(speed)),
                        ) {
                            vodPanel = if (vodPanel == VodPanel.SPEED) VodPanel.NONE else VodPanel.SPEED
                            interaction++
                        }
                    }
                    // Only an episode has a season to mark an intro for.
                    if (isEpisode) {
                        Spacer(Modifier.width(10.dp))
                        VodChip(
                            Icons.Filled.Timelapse,
                            stringResource(R.string.skip_times_title),
                            labelOnlyWhenFocused = true,
                        ) {
                            controlsVisible = false
                            skipTimesOpen = true
                        }
                    }
                    // Hand the film or episode to another app (#132), from where it is now.
                    if (fromProvider) {
                        Spacer(Modifier.width(10.dp))
                        // Icon only, the size of its neighbours: the full label wrapped onto four
                        // lines on a phone (#132). A remote's focus spells it out.
                        VodChip(
                            Icons.AutoMirrored.Filled.OpenInNew,
                            stringResource(R.string.guide_open_external),
                            labelOnlyWhenFocused = true,
                        ) {
                            val at = controller.player.currentPosition
                            pause(true)
                            ExternalPlayer.playVod(context, streamUrl, title, userAgent, startMs = at)
                        }
                    }
                    if (castAvailable) {
                        Spacer(Modifier.width(10.dp))
                        VodChip(Icons.Filled.Cast, stringResource(R.string.cast_to_tv), labelOnlyWhenFocused = true) {
                            castPickerVisible = true
                            interaction++
                        }
                    }
                    // The television's power button, from inside the app: the stream stops,
                    // the app gets out of the way, and the box is left idle. The screen-off
                    // the system does on its own stops the film too, and picks it up where
                    // it was when the viewer comes back.
                    if (isTelevision) {
                        Spacer(Modifier.width(10.dp))
                        VodChip(Icons.Filled.PowerSettingsNew, stringResource(R.string.player_turn_off)) {
                            // Stop the stream before the window goes, so the audio does not
                            // outlive the app by even a moment.
                            controller.stop()
                            context.findActivity()?.finish()
                        }
                    }
                }
            }
        }

        if (!controlsVisible && !sheetOpen && !showResume && skip.showing(withControls = false) &&
            castState is app.opentv.cast.CastState.Idle
        ) {
            SkipButton(
                skip,
                Modifier
                    .align(Alignment.BottomEnd)
                    .windowInsetsPadding(
                        WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom),
                    )
                    .padding(horizontal = 40.dp, vertical = 48.dp),
                selected = isTelevision,
            )
        }

        // The picture is on the television: this covers the (stopped) player until it comes back.
        CastOverlay(castState, castSheet, away, onTap = ::closeSheet)
        app.opentv.ui.cast.CastReturn(castState) {
            begin(castAtMs)
            away?.back()
        }

        tuning?.let { page ->
            TuningSheet(page, controller, settings, Modifier.align(Alignment.CenterEnd))
        }
        if (skipTimesOpen) {
            SkipTimesSheet(
                mediaKey = mediaKey,
                position = { controller.player.currentPosition.coerceAtLeast(0L) },
                duration = { controller.player.duration.coerceAtLeast(0L) },
                introStart = markedIntroStart,
                onIntroStart = { markedIntroStart = it },
                onChanged = { skipRevision++ },
                modifier = Modifier.align(Alignment.CenterEnd),
            )
        }

        graph.subtitles.account?.takeIf { findingSubtitles }?.let { account ->
            SubtitleSearchSheet(subtitleSearch, account, Modifier.align(Alignment.CenterEnd))
        }

        if (castPickerVisible) {
            app.opentv.ui.cast.CastPickerDialog(
                onPick = { device ->
                    castPickerVisible = false
                    castTo(device, if (started) controller.player.currentPosition.coerceAtLeast(0L) else resumeMs)
                },
                onDismiss = { castPickerVisible = false },
            )
        }

        // Resume-or-restart prompt, drawn on top of everything until the viewer chooses.
        if (showResume && castState is app.opentv.cast.CastState.Idle) {
            ResumePrompt(
                title = title,
                positionMs = resumeMs,
                answersInMs = answersInMs.takeIf { answersItself },
                firstFocus = resumeFocus,
                onResume = { showResume = false; start(resumeMs) },
                onStartOver = { showResume = false; start(0L) },
            )
        }

        if (showExternalSubtitleDialog) {
            ExternalSubtitleDialog(
                onPicked = { uri, name, mimeType ->
                    showExternalSubtitleDialog = false
                    added.add(uri, name, mimeType)
                    reveal()
                },
                onAddress = { file ->
                    showExternalSubtitleDialog = false
                    added.show(file)
                    reveal()
                },
                onDismiss = { showExternalSubtitleDialog = false },
            )
        }
    }
}

@Composable
internal fun BoxScope.PlaybackClock(settings: AppSettings, mediaKey: String, showBack: Boolean) {
    val clock by settings.vodClock.collectAsState()
    if (clock == AppSettings.VodClock.OFF) return

    // Recordings, catch-up and live add-on channels also use this player.
    val movieOrEpisode = mediaKey.startsWith("movie:") || mediaKey.startsWith("ep:") ||
        (Addons.isKey(mediaKey) && !Addons.isLive(mediaKey))
    if (!movieOrEpisode) return

    // The chosen corner is physical. The back button follows the reading direction.
    val left = clock == AppSettings.VodClock.TOP_LEFT
    val besideBack = showBack && left == (LocalLayoutDirection.current == LayoutDirection.Ltr)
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

/** Explicit exit, styled like the Live TV back button. */
@Composable
private fun VodBackButton(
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
            .clickable(role = Role.Button, onClick = onClick)
            .focusable(),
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

/** "You were watching — resume or start over?" shown when a film has a saved position. */
@Composable
private fun ResumePrompt(
    title: String,
    positionMs: Long,
    /** How long until it resumes by itself. Null if it waits for an answer. */
    answersInMs: Long?,
    firstFocus: FocusRequester,
    onResume: () -> Unit,
    onStartOver: () -> Unit,
) {
    Box(
        Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.9f)),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier.padding(48.dp).widthIn(max = 620.dp),
        ) {
            Text(title, style = MaterialTheme.typography.headlineSmall, color = Color.White, textAlign = TextAlign.Center)
            Spacer(Modifier.height(8.dp))
            Text(
                stringResource(R.string.vod_resume_at, formatDuration(positionMs)),
                color = Color.White.copy(alpha = 0.8f),
            )
            Spacer(Modifier.height(28.dp))
            Row {
                ResumeButton(
                    label = stringResource(R.string.vod_resume),
                    primary = true,
                    focusRequester = firstFocus,
                    onClick = onResume,
                )
                Spacer(Modifier.width(16.dp))
                ResumeButton(
                    label = stringResource(R.string.vod_start_over),
                    primary = false,
                    focusRequester = null,
                    onClick = onStartOver,
                )
            }
            Spacer(Modifier.height(20.dp))
            // It keeps its place when it goes, so the buttons don't jump under the thumb.
            Text(
                answersInMs?.let { stringResource(R.string.player_next_episode_in, formatDuration(it)) }.orEmpty(),
                color = Color.White.copy(alpha = 0.8f),
            )
        }
    }
}

@Composable
private fun ResumeButton(
    label: String,
    primary: Boolean,
    focusRequester: FocusRequester?,
    onClick: () -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    val base = if (primary) MaterialTheme.colorScheme.primary else Color.White.copy(alpha = 0.14f)
    val container = if (focused) MaterialTheme.colorScheme.primary else base
    val content = if (focused || primary) MaterialTheme.colorScheme.onPrimary else Color.White
    Row(
        modifier = Modifier
            .then(if (focusRequester != null) Modifier.focusRequester(focusRequester) else Modifier)
            .onFocusChanged { focused = it.isFocused }
            .clip(RoundedCornerShape(12.dp))
            .background(container)
            .then(
                if (focused) Modifier.border(2.dp, MaterialTheme.colorScheme.onPrimary, RoundedCornerShape(12.dp))
                else Modifier,
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 22.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, style = MaterialTheme.typography.titleMedium, color = content)
    }
}

@Composable
private fun VodChip(
    icon: ImageVector,
    label: String,
    focusRequester: FocusRequester? = null,
    modifier: Modifier = Modifier,
    /** Show just the icon until the chip has the focus; the label still reaches TalkBack. */
    labelOnlyWhenFocused: Boolean = false,
    onClick: () -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    val container = if (focused) MaterialTheme.colorScheme.primary else Color.White.copy(alpha = 0.14f)
    val content = if (focused) MaterialTheme.colorScheme.onPrimary else Color.White
    Row(
        modifier = modifier
            .then(if (focusRequester != null) Modifier.focusRequester(focusRequester) else Modifier)
            .onFocusChanged { focused = it.isFocused }
            .clip(RoundedCornerShape(12.dp))
            .background(container)
            // The border is always in the chain, transparent when the chip is not focused.
            // Adding and removing a modifier changes the chain, and a chain that changes
            // under a focus target can take the focus with it — and the chip becomes a
            // picture the arrows walk straight past.
            .border(
                2.dp,
                if (focused) MaterialTheme.colorScheme.primary else Color.Transparent,
                RoundedCornerShape(12.dp),
            )
            .clickable(onClick = onClick)
            // Focusable, or the chip is a picture on a television: the d-pad walked past every
            // button, and the only way to "press" one was to press OK on whatever had the
            // focus — which was play/pause.
            //
            // It goes after the clickable on purpose: Compose finds the key handler of a
            // focused element by walking the modifier chain and stopping at the first focus
            // target, so a focusable() in front of the clickable hides it and the OK button
            // stops doing anything.
            .focusable()
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, contentDescription = label, tint = content)
        if (!labelOnlyWhenFocused || focused) {
            Spacer(Modifier.width(6.dp))
            // One line always: a chip that wraps grows taller than the rest of the bar.
            Text(
                label,
                style = MaterialTheme.typography.labelLarge,
                color = content,
                maxLines = 1,
                softWrap = false,
            )
        }
    }
}

private const val VOD_SEEK_HOLD_DELAY_MILLIS = 400L
private const val VOD_SEEK_REPEAT_MILLIS = 250L
private const val VOD_SEEK_ACCEL_STAGE_1_MILLIS = 5_000L
private const val VOD_SEEK_ACCEL_STAGE_2_MILLIS = 10_000L
private const val VOD_SEEK_ACCEL_FACTOR_1 = 5
private const val VOD_SEEK_ACCEL_FACTOR_2 = 10

private fun vodSeekMultiplier(heldMillis: Long): Int = when {
    heldMillis >= VOD_SEEK_ACCEL_STAGE_2_MILLIS -> VOD_SEEK_ACCEL_FACTOR_2
    heldMillis >= VOD_SEEK_ACCEL_STAGE_1_MILLIS -> VOD_SEEK_ACCEL_FACTOR_1
    else -> 1
}

private fun isVodSelectKey(key: Key): Boolean =
    key == Key.DirectionCenter || key == Key.Enter || key == Key.NumPadEnter

private class VodSeekPress {
    var key: Key? = null
    var job: Job? = null

    fun stop() {
        job?.cancel()
        job = null
        key = null
    }
}

/**
 * A TV-only key hold: seek once immediately, then repeat at a controlled rate until release.
 * Increase the skip distance after a sustained hold without increasing the seek request rate.
 * Consume both halves of handled keys so the native slider/clickable cannot seek or click again.
 * Cancel on focus loss, window focus loss, a change of media, or removal/disable of the controls.
 */
@Composable
private fun Modifier.repeatVodSeekOnHold(
    enabled: Boolean,
    mediaKey: String,
    directionForKey: (Key) -> Int?,
    onStep: (direction: Int, multiplier: Int) -> Unit,
): Modifier {
    val scope = rememberCoroutineScope()
    val press = remember { VodSeekPress() }
    val latestOnStep by rememberUpdatedState(onStep)
    val view = LocalView.current

    DisposableEffect(enabled, mediaKey, view) {
        val observer = view.viewTreeObserver
        val listener = ViewTreeObserver.OnWindowFocusChangeListener { hasFocus ->
            if (!hasFocus) press.stop()
        }
        if (enabled && observer.isAlive) observer.addOnWindowFocusChangeListener(listener)
        onDispose {
            press.stop()
            if (enabled && observer.isAlive) observer.removeOnWindowFocusChangeListener(listener)
        }
    }

    return this
        .onFocusChanged { if (!it.hasFocus) press.stop() }
        .onPreviewKeyEvent { event ->
            if (!enabled) return@onPreviewKeyEvent false
            val key = event.key
            val direction = directionForKey(key) ?: return@onPreviewKeyEvent false
            when (event.type) {
                KeyEventType.KeyDown -> {
                    // OS repeats are consumed: the coroutine provides the repeat cadence.
                    // Ignore a key already held when focus moves onto this control.
                    if (event.nativeKeyEvent.repeatCount == 0 && press.key != key) {
                        press.stop()
                        press.key = key
                        val pressedAt = SystemClock.elapsedRealtime()
                        latestOnStep(direction, 1)
                        press.job = scope.launch {
                            delay(VOD_SEEK_HOLD_DELAY_MILLIS)
                            while (isActive && press.key == key && view.hasWindowFocus()) {
                                val heldMillis = SystemClock.elapsedRealtime() - pressedAt
                                latestOnStep(direction, vodSeekMultiplier(heldMillis))
                                delay(VOD_SEEK_REPEAT_MILLIS)
                            }
                        }
                    }
                    true
                }
                KeyEventType.KeyUp -> {
                    if (press.key == key) press.stop()
                    true
                }
                else -> false
            }
        }
}

private enum class VodPanel { NONE, SUBTITLES, AUDIO, SPEED }

private val SPEEDS = listOf(0.5f, 0.75f, 1f, 1.25f, 1.5f, 2f)

private fun speedLabel(speed: Float): String =
    if (speed == speed.toInt().toFloat()) speed.toInt().toString()
    else java.text.DecimalFormat("0.##").format(speed.toDouble())

@Composable
private fun SpeedPanel(current: Float, firstFocus: FocusRequester, onPick: (Float) -> Unit) {
    Column(
        Modifier
            .widthIn(max = 420.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(Color.Black.copy(alpha = 0.92f))
            .padding(16.dp),
    ) {
        Text(stringResource(R.string.speed_title), style = MaterialTheme.typography.titleMedium, color = Color.White.copy(alpha = 0.7f))
        Spacer(Modifier.height(8.dp))
        Column(Modifier.heightIn(max = 260.dp).verticalScroll(rememberScrollState())) {
            SPEEDS.forEachIndexed { index, value ->
                TrackRow(
                    stringResource(R.string.speed_value, speedLabel(value)),
                    value == current,
                    { onPick(value) },
                    if (index == 0) firstFocus else null,
                )
            }
        }
    }
}

@OptIn(UnstableApi::class)
@Composable
private fun TrackPanel(
    panel: VodPanel,
    controller: PlayerController,
    tracks: Tracks,
    added: AddedSubtitles,
    firstFocus: FocusRequester,
    onFindSubtitles: () -> Unit,
    onAddExternalSubtitle: () -> Unit,
    onTune: (TuningPage) -> Unit,
    onDone: () -> Unit,
) {
    val trackType = if (panel == VodPanel.SUBTITLES) C.TRACK_TYPE_TEXT else C.TRACK_TYPE_AUDIO
    val groups = tracks.groups.filter { it.type == trackType }
    val options = mutableListOf<Triple<String, Boolean, () -> Unit>>()

    val anySelected = groups.any { g -> (0 until g.length).any { g.isTrackSelected(it) } }
    if (panel == VodPanel.SUBTITLES) {
        options += Triple(stringResource(R.string.player_subtitles_off), !anySelected) {
            controller.disableText(); added.passOver(); onDone()
        }
        if (added.canSearch) options += Triple(stringResource(R.string.subs_menu), false, onFindSubtitles)
        options += Triple(stringResource(R.string.player_add_external_subtitle), false, onAddExternalSubtitle)
        options += Triple(stringResource(R.string.tune_subtitles_title), false) { onTune(TuningPage.SUBTITLES) }
    } else {
        options += Triple(stringResource(R.string.player_audio_off), !anySelected) { controller.disableAudio(); onDone() }
        options += Triple(stringResource(R.string.tune_sound_delay), false) { onTune(TuningPage.SOUND) }
    }
    groups.forEach { group ->
        for (i in 0 until group.length) {
            if (!group.isTrackSupported(i)) continue
            val format = group.getTrackFormat(i)
            options += Triple(vodTrackLabel(format.label, format.language, options.size), group.isTrackSelected(i)) {
                controller.selectTrack(group, i)
                if (group.isExternalSubtitle()) added.backOn() else if (panel == VodPanel.SUBTITLES) added.passOver()
                onDone()
            }
        }
    }
    if (panel == VodPanel.SUBTITLES) {
        // The player has one of the added files at a time. The others are a press away all the same.
        added.others.forEach { file -> options += Triple(file.label, false) { added.show(file); onDone() } }
    }

    Column(
        Modifier
            .widthIn(max = 420.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(Color.Black.copy(alpha = 0.92f))
            .padding(16.dp),
    ) {
        Text(
            if (panel == VodPanel.SUBTITLES) stringResource(R.string.player_subtitles) else stringResource(R.string.player_audio),
            style = MaterialTheme.typography.titleMedium,
            color = Color.White.copy(alpha = 0.7f),
        )
        Spacer(Modifier.height(8.dp))
        Column(Modifier.heightIn(max = 220.dp).verticalScroll(rememberScrollState())) {
            if (options.isEmpty()) {
                Text(stringResource(R.string.player_none_available), color = Color.White.copy(alpha = 0.6f), modifier = Modifier.padding(8.dp))
            }
            options.forEachIndexed { index, (label, selected, onClick) ->
                TrackRow(label, selected, onClick, if (index == 0) firstFocus else null)
            }
        }
    }
}

@Composable
private fun ExternalSubtitleDialog(
    onPicked: (uri: Uri, name: String?, mimeType: String) -> Unit,
    onAddress: (ExternalSubtitle) -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    var urlInput by remember { mutableStateOf("") }
    var urlError by remember { mutableStateOf<String?>(null) }
    var fileError by remember { mutableStateOf<String?>(null) }
    val unsupportedSubtitleMessage = stringResource(R.string.player_external_subtitle_unsupported)
    val pickerUnavailableMessage = stringResource(R.string.player_subtitle_file_picker_unavailable)

    // File picker — OpenDocument first, GetContent as fallback.
    val handleUri: (Uri?) -> Unit = { uri ->
        if (uri != null) {
            runCatching {
                context.contentResolver.takePersistableUriPermission(
                    uri, Intent.FLAG_GRANT_READ_URI_PERMISSION,
                )
            }
            val name = subtitleDisplayName(context, uri)
            val mime = SubtitleUploadServer.subtitleMimeTypeForName(
                name, context.contentResolver.getType(uri),
            )
            if (mime != null) {
                onPicked(uri, name, mime)
                fileError = null
            } else {
                fileError = unsupportedSubtitleMessage
            }
        }
    }
    val mimeTypes = arrayOf("text/*", "application/x-subrip", "application/ttml+xml", "application/octet-stream")
    val openDocLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument(), handleUri)
    val getContentLauncher = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { handleUri(it) }

    fun launchPicker() {
        val openDocIntent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE); type = "*/*"
            putExtra(Intent.EXTRA_MIME_TYPES, mimeTypes)
        }
        when {
            hasRealActivityHandler(context, openDocIntent) ->
                try { openDocLauncher.launch(mimeTypes) } catch (_: ActivityNotFoundException) {
                    val getContentIntent = Intent(Intent.ACTION_GET_CONTENT).apply {
                        addCategory(Intent.CATEGORY_OPENABLE); type = "*/*"
                    }
                    if (hasRealActivityHandler(context, getContentIntent)) {
                        try {
                            getContentLauncher.launch("*/*")
                        } catch (_: ActivityNotFoundException) {
                            fileError = pickerUnavailableMessage
                        }
                    } else {
                        fileError = pickerUnavailableMessage
                    }
                }
            hasRealActivityHandler(context, Intent(Intent.ACTION_GET_CONTENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE); type = "*/*"
            }) -> try {
                getContentLauncher.launch("*/*")
            } catch (_: ActivityNotFoundException) {
                fileError = pickerUnavailableMessage
            }
            else -> fileError = pickerUnavailableMessage
        }
    }

    Dialog(onDismissRequest = onDismiss) {
        Column(
            Modifier
                .widthIn(max = 480.dp)
                .clip(RoundedCornerShape(16.dp))
                .background(MaterialTheme.colorScheme.surface)
                .padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(stringResource(R.string.player_add_external_subtitle), style = MaterialTheme.typography.titleLarge)

            // File picker button
            var pickFocused by remember { mutableStateOf(false) }
            Row(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .background(
                        if (pickFocused) MaterialTheme.colorScheme.primary
                        else MaterialTheme.colorScheme.primaryContainer,
                    )
                    .onFocusChanged { pickFocused = it.isFocused }
                    .clickable { launchPicker() }
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Center,
            ) {
                val tint = if (pickFocused) MaterialTheme.colorScheme.onPrimary
                    else MaterialTheme.colorScheme.onPrimaryContainer
                Icon(
                    androidx.compose.material.icons.Icons.Filled.FolderOpen,
                    contentDescription = null,
                    tint = tint,
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    stringResource(R.string.player_subtitle_browse_file),
                    style = MaterialTheme.typography.titleMedium,
                    color = tint,
                )
            }
            fileError?.let { error ->
                Text(error, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
            }

            Text(
                stringResource(R.string.player_external_subtitle_formats),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            // URL input
            OutlinedTextField(
                value = urlInput,
                onValueChange = { urlInput = it; urlError = null },
                singleLine = true,
                label = { Text(stringResource(R.string.player_external_subtitle_url_label)) },
                modifier = Modifier.fillMaxWidth(),
            )
            urlError?.let { err ->
                Text(err, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
            }

            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                OutlinedButton(onClick = onDismiss) { Text(stringResource(R.string.common_cancel)) }
                Spacer(Modifier.width(10.dp))
                val unsupportedMsg = stringResource(R.string.player_external_subtitle_unsupported)
                val invalidUrlMsg = stringResource(R.string.player_external_subtitle_url_invalid)
                Button(
                    onClick = {
                        val trimmed = urlInput.trim()
                        val parsed = runCatching { Uri.parse(trimmed) }.getOrNull()
                        val scheme = parsed?.scheme?.lowercase(Locale.ROOT)
                        if (parsed == null || scheme !in setOf("http", "https")) {
                            urlError = invalidUrlMsg; return@Button
                        }
                        val mimeType = SubtitleUploadServer.subtitleMimeTypeForName(trimmed)
                        if (mimeType == null) { urlError = unsupportedMsg; return@Button }
                        val label = parsed.lastPathSegment?.substringBeforeLast('.')?.takeIf { it.isNotBlank() }
                        onAddress(ExternalSubtitle(parsed, mimeType, label))
                    },
                    enabled = urlInput.isNotBlank(),
                ) { Text(stringResource(R.string.player_external_subtitle_load_url)) }
            }
        }
    }
}

private fun hasRealActivityHandler(context: Context, intent: Intent): Boolean =
    context.hasRealActivityHandler(intent)

private fun subtitleDisplayName(context: Context, uri: Uri): String? =
    context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
        if (cursor.moveToFirst()) cursor.getString(0) else null
    }

@Composable
private fun TrackRow(label: String, selected: Boolean, onClick: () -> Unit, focusRequester: FocusRequester?) {
    SheetRow(onClick, if (focusRequester != null) Modifier.focusRequester(focusRequester) else Modifier) { colour ->
        Text(label, style = MaterialTheme.typography.titleMedium, color = colour, modifier = Modifier.weight(1f))
        if (selected) Icon(Icons.Filled.Check, contentDescription = stringResource(R.string.common_selected), tint = colour)
    }
}

private fun vodTrackLabel(label: String?, language: String?, index: Int): String {
    if (!label.isNullOrBlank()) return label
    if (!language.isNullOrBlank() && language != "und") {
        return runCatching { java.util.Locale(language).displayLanguage.ifBlank { language } }.getOrDefault(language)
    }
    return "Track ${index + 1}"
}

/** Below this, a saved position isn't worth a prompt — just start from the top. */
private const val RESUME_MIN_MILLIS = 15_000L

/** How long the next episode waits to be told where to start, before it goes on from where it was left. */
private const val ANSWER_MILLIS = 10_000L
