/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.player

import android.content.Context
import android.net.Uri
import android.os.SystemClock
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultLivePlaybackSpeedControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.drm.DefaultDrmSessionManager
import androidx.media3.exoplayer.drm.DefaultDrmSessionManagerProvider
import androidx.media3.exoplayer.drm.DrmSessionManager
import androidx.media3.exoplayer.drm.DrmSessionManagerProvider
import androidx.media3.exoplayer.drm.FrameworkMediaDrm
import androidx.media3.exoplayer.drm.LocalMediaDrmCallback
import androidx.media3.exoplayer.hls.playlist.HlsPlaylistTracker
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.LoadEventInfo
import androidx.media3.exoplayer.source.MediaLoadData
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy
import androidx.media3.extractor.ts.DefaultTsPayloadReaderFactory
import app.opentv.core.AppSettings
import app.opentv.core.BufferPreset
import app.opentv.core.ChannelDecoder
import app.opentv.diagnostics.PicturePace
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient

/**
 * Owns the single [ExoPlayer] instance and everything about switching what it is playing.
 *
 * ## Why one player, reused
 *
 * The obvious implementation of "change channel" is release the player and build a new one.
 * On a low-end TV box that takes long enough that a user pressing channel-up four times in a
 * row can queue four constructions and four teardowns, and the codec ends up in a state where
 * nothing plays until the app is killed. That is the "changing channels too quickly causes
 * streams to fail" class of bug, and it is entirely self-inflicted.
 *
 * OpenTV keeps exactly one player for the lifetime of its owning playback session and only ever
 * swaps its media item. Requests are debounced, and an in-flight switch is cancelled the moment a
 * newer one arrives, so holding channel-up costs one actual tune — the one the user stopped on.
 */
@OptIn(UnstableApi::class)
class PlayerController(
    context: Context,
    private val scope: CoroutineScope,
    httpClient: OkHttpClient,
    /**
     * Where the sound is asked for, so that other apps fall silent for this player. Without a default, for
     * nobody who makes a player to forget it. Null for the radio, which sees to that itself.
     */
    private val sound: SoundKeeper?,
    subtitlesEnabled: Boolean = true,
    /**
     * Whether the viewer can pause and rewind live TV. [app.opentv.player.timeshift.TimeshiftController] sees
     * to that, in the channel's own window or with a copy on the device's disk, so nothing is kept for it in
     * here. It used to be: two minutes of an HD channel are more than the player may hold, and every eighty
     * seconds or so its reserve ran all but dry (#236).
     */
    private val dvr: Boolean = false,
    /**
     * When set, `smb://` and `nfs://` media (a recording on a NAS) is read through this source so it plays
     * and seeks in-app. Null for the live player, which never sees any.
     */
    nasDataSourceFactory: androidx.media3.datasource.DataSource.Factory? = null,
    /**
     * When set, `optvrec://<id>` media (a recording still being written) is read through this
     * tail-following source so it can be watched while it records. Null everywhere except the
     * recording player.
     */
    growingDataSourceFactory: androidx.media3.datasource.DataSource.Factory? = null,
    /**
     * Playing a recording that is still being written (watch-while-recording). Playback is held a
     * cushion *behind* the file's growing edge (see the LIVE_REC_* constants) so the bursty arrival
     * of an IPTV source — worst when the recording is read back over SMB from a NAS, where each read
     * is a network round-trip — rides over the gaps instead of stalling on every one.
     */
    private val liveRecording: Boolean = false,
    /**
     * When set, everything this player does is observed and written down for the playback
     * diagnostics (stalls, provider drops, arrival rate). Purely a listener: it changes nothing
     * about how streams are played. Only the main live player sets it.
     */
    private val diagnostics: app.opentv.diagnostics.StreamHealthRecorder? = null,
    /**
     * Sound alone, for the radio. No picture or subtitles are decoded, playback pauses when the
     * headphones are pulled out, and the device can't fall asleep over it. A stream that breaks off is
     * reported and left at that: [app.opentv.radio.RadioSession] decides whether to open it again.
     */
    private val audioOnly: Boolean = false,
    /**
     * How much video to keep buffered. Read once per playback session, so changing the
     * setting never tears down a player that is running; it applies the next time a
     * playback session opens.
     */
    bufferPreset: BufferPreset = AppSettings.get(context).bufferPreset.value,
    /** Zero outside Multiview. All players in the pool use the same memory budget. */
    multiviewSlots: Int = 0,
) {

    private val tile = MultiviewBuffer.forPool(multiviewSlots, Runtime.getRuntime().maxMemory())
    private val switchDebounceMillis = if (tile != null) TILE_SWITCH_DEBOUNCE_MILLIS else SWITCH_DEBOUNCE_MILLIS

    /** For the error messages; the application context, so the player never holds an Activity. */
    private val appContext: Context = context.applicationContext

    sealed interface State {
        data object Idle : State
        data class Buffering(val title: String) : State
        data class Playing(val title: String) : State
        data object Ended : State
        /**
         * Playback stopped and retries are exhausted. [message] is written for humans.
         * [refused] when a server was asked for the stream and wouldn't give it; the message is its reason.
         * [channelId] is the channel that has the trouble, as in its [Request].
         */
        data class Error(
            val title: String,
            val message: String,
            val canRetry: Boolean,
            val refused: Boolean = false,
            val formatError: Boolean = false,
            val channelId: Long = 0,
            val reach: PlaybackErrors.Reach = PlaybackErrors.Reach.CHANNEL,
        ) : State
    }

    data class Request(
        /** The stream as stored: an address, possibly with `|headers` after it (see [StreamSpec]). */
        val url: String,
        val title: String,
        val userAgent: String,
        /** Live streams are never resumed; VOD is. */
        val startPositionMillis: Long = 0L,
        val isLive: Boolean = true,
        /** Which catalogue channel this is, for the playback diagnostics. 0 when it is not one. */
        val channelId: Long = 0,
        val sourceId: Long = 0,
        val groupKey: String = "",
        val externalSubtitle: ExternalSubtitle? = null,
        /**
         * A fixed distance to hold from the live edge, instead of the adaptive one learned per
         * channel. Set for the local timeshift buffer, whose "live" is a file on this device that
         * never stalls, so the cushion an IPTV feed needs would only put the picture further back.
         */
        val liveTargetOffsetMillis: Long? = null,
        /** Where to ask for the address, for a stream that has none until it is asked for. */
        val served: ServedStream? = null,
        /** For the local timeshift buffer: the [url] of the channel that is in it. */
        val bufferOf: String? = null,
        /** What the viewer wants the picture decoded with. Null if that is as in the settings. */
        val decoder: ChannelDecoder? = null,
    ) {
        /** What the viewer has chosen. A channel's buffer is still that channel. */
        internal val chosen: String get() = bufferOf ?: url
    }

    private val _state = MutableStateFlow<State>(State.Idle)
    val state: StateFlow<State> = _state.asStateFlow()

    /** The current stream's tracks (audio/text/video), for the in-player pickers. */
    private val _tracks = MutableStateFlow(Tracks.EMPTY)
    val tracks: StateFlow<Tracks> = _tracks.asStateFlow()

    /**
     * The HTTP status the last failure came with, when it was an HTTP refusal. Multiview reads it
     * to tell a provider's connection limit (403, 429, …) from a channel that is simply down.
     */
    private val _lastErrorHttpCode = MutableStateFlow<Int?>(null)
    val lastErrorHttpCode: StateFlow<Int?> = _lastErrorHttpCode.asStateFlow()

    /** The decoder that makes the picture, as the device calls it. Null while there is none. */
    private val _videoDecoder = MutableStateFlow<String?>(null)
    val videoDecoder: StateFlow<String?> = _videoDecoder.asStateFlow()

    /** How evenly the picture moves, which the player's own state says nothing about. */
    private val pace = PicturePace()

    /** A subtitle file was added and is to be shown, as soon as the player has it among its tracks. */
    private var showExternalSubtitle = false

    /** The viewer's sound and subtitle timing, read by the renderers as they go. */
    private val tuning = PlayerTuning()

    /** Subtitle timing for what is on now, in milliseconds; back to zero with each new stream. */
    private val _subtitleDelayMillis = MutableStateFlow(0)
    val subtitleDelayMillis: StateFlow<Int> = _subtitleDelayMillis.asStateFlow()

    fun setSubtitleDelay(millis: Int) {
        tuning.subtitleDelayMillis = millis
        _subtitleDelayMillis.value = millis
    }

    private var switchJob: Job? = null

    /** Finds out whether the server is gone, see [lookElsewhere]. */
    private var elsewhereJob: Job? = null

    /** The same one, from when it has asked until it has the answer. */
    private var elsewhereAsked: Job? = null
    private var current: Request? = null

    /** The viewer hasn't paused [current]: it plays, or will as soon as it has been opened. */
    private var going = false

    /** How loud the device's other apps let it be, from 0 to 1. */
    private var loudness = 1f

    /**
     * Whether this player is to be heard, which the guide's preview and the tiles of Multiview may not be.
     * Only what can be heard stops the music of other apps.
     */
    var audible = true
        set(value) {
            if (field == value) return
            field = value
            applyVolume()
            if (value) askForSound() else sound?.stop(voice)
        }

    /**
     * Set by a screen that has a pause button: called with true when another app has taken the sound, and with
     * false when that was only for a while and is over. With nobody to call, the picture goes on in silence.
     */
    var onSoundTaken: ((Boolean) -> Unit)? = null

    private val voice = object : SoundKeeper.Voice {
        override val pauses: Boolean get() = onSoundTaken != null

        override fun setLoudness(loudness: Float) {
            this@PlayerController.loudness = loudness
            applyVolume()
        }

        override fun onTaken() {
            val state = _state.value
            // Over, or given up: there is nothing to pause.
            if (state is State.Ended || state is State.Error && !state.canRetry) return
            onSoundTaken?.invoke(true)
        }

        override fun onBack() {
            onSoundTaken?.invoke(false)
        }
    }

    private fun applyVolume() {
        player.volume = if (audible) loudness else 0f
    }

    /** Has other apps fall silent for what is on, if it can be heard at all. Once it has the sound, this does nothing. */
    fun askForSound() {
        if (audible && going) sound?.start(voice)
    }

    /** Whether something is on, and has been paused. */
    val isPaused: Boolean get() = current != null && !going

    /** Pauses, even what is still being opened, or goes on. */
    fun setPaused(paused: Boolean) {
        going = !paused && current != null
        player.playWhenReady = !paused
        if (paused) sound?.pause(voice) else askForSound()
    }

    /** What the player was last given: which [Request.url] it was for, and the address to play it from. */
    private class Loaded(val url: String, val address: String)

    private var loaded: Loaded? = null
        set(value) {
            field = value
            StreamsInUse.set(this, value?.address)
        }

    /** Where the current stream is playing from, once that is known. */
    val address: String? get() = loaded?.address

    /** The address of [current] is being asked for at this moment. */
    private var asking = false

    /** This device can't play [current] as it is, so its server is asked to convert it. */
    private var converted = false

    /**
     * Why it can't, when it can't play it at all: what to say if the server won't convert it
     * either. Null when something of it does play, a picture without sound for instance.
     */
    private var unplayable: String? = null

    /** The server was asked to convert [current], and won't. */
    private var conversionRefused = false
    private val restarts = Restarts()

    /** What is on has played since the viewer chose it, over this connection or one before it. */
    var hasPlayed = false
        private set

    fun hasPlayed(channelId: Long): Boolean = hasPlayed && current?.channelId == channelId

    /** This connection has been playing, and from an address that had to be asked for. Read while loading. */
    @Volatile
    private var linkWorked = false

    /** Since when this connection has been playing, once [currentReachedReady]. */
    private var playingSince = 0L
    private var currentLiveTargetMillis = AdaptiveLivePolicy.DEFAULT_TARGET_MILLIS
    private var currentReachedReady = false

    /**
     * The address being retried as HLS because it failed as a plain file (#43). Kept while that
     * channel stays tuned, so a reconnect or a manual retry goes straight to what worked.
     */
    private var hlsFallbackUrl: String? = null

    // Reconnect a mislabelled live channel as raw media until the viewer retries or retunes.
    private var progressiveFallbackUrl: String? = null

    /**
     * Where the stream came from when it failed as what its address says, until it has played as the other kind. That may
     * have been somebody's page in place of the stream, and says nothing about what another server has.
     */
    private var fallbackFrom: String? = null

    private val liveTargetPreferences = context.getSharedPreferences(
        LIVE_TARGET_PREFERENCES,
        Context.MODE_PRIVATE,
    )

    /**
     * Media3 already moves its target after a rebuffer. Five seconds reacts quickly enough for
     * IPTV segment-publication gaps; the stock 500 ms step can require many visible stalls.
     */
    private val livePlaybackSpeedControl = DefaultLivePlaybackSpeedControl.Builder()
        .setTargetLiveOffsetIncrementOnRebufferMs(AdaptiveLivePolicy.REBUFFER_STEP_MILLIS)
        .build()

    private val streamCalls = StreamCalls()

    /**
     * Held so the User-Agent can be swapped per source before each tune.
     *
     * Providers commonly 403 any client whose UA they do not recognise, and the workaround —
     * "try a different User-Agent" — is useless unless the setting actually reaches the
     * player's HTTP layer. Setting it on the factory applies it to data sources created for
     * subsequent loads, which is exactly the granularity we need.
     */
    private val httpFactory = OkHttpDataSource.Factory(
        httpClient.newBuilder().eventListener(streamCalls).build(),
    ).apply {
        setDefaultRequestProperties(mapOf("User-Agent" to DEFAULT_USER_AGENT))
        if (diagnostics != null) setTransferListener(diagnostics)
    }

    private val dataSourceFactory: androidx.media3.datasource.DataSource.Factory =
        DefaultDataSource.Factory(context, httpFactory).let { default ->
            val custom = buildMap<String, androidx.media3.datasource.DataSource.Factory> {
                if (nasDataSourceFactory != null) for (scheme in listOf("smb", "nfs")) put(scheme, nasDataSourceFactory)
                if (growingDataSourceFactory != null) put("optvrec", growingDataSourceFactory)
            }
            if (custom.isEmpty()) default else RoutingDataSourceFactory(default, custom)
        }

    /**
     * DRM for protected channels (#13). A licence server goes through Media3's own provider, over
     * the same HTTP stack as the stream; ClearKey keys written into the playlist are answered
     * locally, with no server at all. The keys ride on the item as its tag (see [play]).
     */
    private val drmProvider = object : DrmSessionManagerProvider {
        private val remote = DefaultDrmSessionManagerProvider().apply { setDrmHttpDataSourceFactory(httpFactory) }

        override fun get(mediaItem: MediaItem): DrmSessionManager {
            val localKeys = mediaItem.localConfiguration?.tag as? ClearKeySet
                ?: return remote.get(mediaItem)
            val clearKey = DefaultDrmSessionManager.Builder()
                .setUuidAndExoMediaDrmProvider(C.CLEARKEY_UUID, FrameworkMediaDrm.DEFAULT_PROVIDER)
                .build(LocalMediaDrmCallback(localKeys.json.toByteArray(Charsets.UTF_8)))
            // A stream whose manifest names its key only under Widevine or PlayReady still
            // plays with the playlist's ClearKey keys, as it does in Kodi (#116).
            return ClearKeyAnyScheme(clearKey, ClearKeyAnyScheme.keyIdsOf(localKeys.json))
        }
    }

    /** ClearKey keys from the playlist, carried on a media item to [drmProvider]. */
    private class ClearKeySet(val json: String)

    /**
     * Retry policy tuned for IPTV rather than for CDNs.
     *
     * A provider under load returns 403, 429 or 500 for a few seconds and then serves the
     * stream perfectly well. ExoPlayer's default is to give up almost immediately on those,
     * which surfaces to the user as a channel that "doesn't work" but plays fine on the
     * second try. We retry them with backoff instead. 401 and 404 are not retried — those
     * genuinely will not fix themselves, and neither does a stream that could not be parsed.
     * The decisions live in [StreamFormat.loadRetryDelayMillis].
     */
    private val loadErrorPolicy = object : DefaultLoadErrorHandlingPolicy() {
        override fun getRetryDelayMsFor(info: LoadErrorHandlingPolicy.LoadErrorInfo): Long {
            val statusCode =
                (info.exception as? HttpDataSource.InvalidResponseCodeException)?.responseCode
            return StreamFormat.loadRetryDelayMillis(info.exception, statusCode, info.errorCount, linkWorked)
                ?: super.getRetryDelayMsFor(info)
        }

        override fun getMinimumLoadableRetryCount(dataType: Int): Int = StreamFormat.MAX_LOAD_RETRIES
    }

    /**
     * MPEG-TS that may start on any I-frame, the way VLC does. A raw broadcast feed relayed over
     * HTTP (udpxy, rtp2httpd, a tuner) is joined mid-stream, and many encoders send an IDR frame
     * rarely or never and don't mark their other I-frames as random-access points; without this
     * the picture never starts. (#34) HLS segments are read by the HLS module's own extractors
     * and are not affected.
     *
     * FLAG_DETECT_ACCESS_UNITS is deliberately not set: Media3 says to leave it off for streams
     * that carry access-unit delimiters, which broadcast H.264 does, and with it on such a stream
     * froze on its first frame.
     *
     * [InterlacedExtractors] is Media3's own factory with interlaced channels put right.
     */
    private val extractorsFactory = InterlacedExtractors(DefaultTsPayloadReaderFactory.FLAG_ALLOW_NON_IDR_KEYFRAMES)

    /**
     * Held so captions can be turned on and off at runtime. Prefer the device language when
     * captions are on; [setSubtitlesEnabled] flips the text renderer off entirely.
     */
    private val trackSelector = DefaultTrackSelector(context).apply {
        parameters = buildUponParameters()
            .setPreferredTextLanguage(java.util.Locale.getDefault().language)
            .setSelectUndeterminedTextLanguage(true)
            .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, !subtitlesEnabled || audioOnly)
            .setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, audioOnly)
            .build()
    }

    /**
     * Which decoder the player reaches for. The setting is read once per playback session, so changing
     * it never tears down a player that is running. A channel can have a choice of its own: see [Request.decoder].
     */
    private val decoders = DecoderOrder(AppSettings.get(context).decoderPreference.value)

    /**
     * The buffer this player uses.
     *
     * Multiview and a recording still being written keep their own tuning: each of those is
     * measured for what it does, and a user-chosen buffer would make the tiles hoard memory.
     */
    private val playbackBuffer =
        if (tile != null || liveRecording) BufferPreset.DEFAULT else bufferPreset

    internal val loadControl: DefaultLoadControl = DefaultLoadControl.Builder()
        .setBufferDurationsMs(
            tile?.minMillis ?: playbackBuffer.minBufferMillis,
            when {
                tile != null -> tile.maxMillis
                liveRecording -> LIVE_REC_MAX_BUFFER_MILLIS
                else -> playbackBuffer.maxBufferMillis
            },
            when {
                tile != null -> tile.startMillis
                liveRecording -> LIVE_REC_BUFFER_FOR_PLAYBACK_MILLIS
                else -> playbackBuffer.playbackBufferMillis
            },
            when {
                tile != null -> tile.resumeMillis
                liveRecording -> LIVE_REC_BUFFER_AFTER_REBUFFER_MILLIS
                else -> playbackBuffer.rebufferMillis
            },
        )
        .apply {
            // Otherwise the player takes up to 144 MB, whatever the device. A channel in 4K gets there.
            val most = tile?.targetBytes ?: LITE_RESERVE_BYTES.takeIf { AppSettings.get(context).liteMode.value }
            if (most != null) setTargetBufferBytes(most)
        }
        .build()

    /**
     * The renderers factory, and with it the decoder choice.
     *
     * With a preference for one kind of decoder the fallback is on, so a codec that refuses to
     * start is not the end of the road. Otherwise this is ExoPlayer's default factory. Either
     * way the emulator's decoders lose seamless resolution switching, which they get wrong
     * (see [EmulatorDecoderWorkaround]).
     *
     * It carries the bundled FFmpeg audio decoder behind the device's own ones (issue #125): a box
     * with no decoder for a channel's Dolby Digital, DTS or TrueHD sound, and no amplifier to pass it
     * through to, would otherwise play the picture in silence. The device's decoders, and passthrough,
     * still come first.
     */
    private val renderersFactory: DefaultRenderersFactory = TunableRenderersFactory(context, tuning, decoders, pace)
        .setMediaCodecSelector(EmulatorDecoderWorkaround(decoders))
        .setEnableDecoderFallback(decoders.fallsBack)
        .setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON)

    val player: ExoPlayer = ExoPlayer.Builder(context)
        .setSeekBackIncrementMs(SEEK_INCREMENT_MILLIS)
        .setSeekForwardIncrementMs(SEEK_INCREMENT_MILLIS)
        .setMediaSourceFactory(
            DefaultMediaSourceFactory(dataSourceFactory, extractorsFactory)
                .setDrmSessionManagerProvider(drmProvider)
                .setLoadErrorHandlingPolicy(loadErrorPolicy),
        )
        .setTrackSelector(trackSelector)
        .setLivePlaybackSpeedControl(livePlaybackSpeedControl)
        .setRenderersFactory(renderersFactory)
        .setLoadControl(loadControl)
        .build()
        .apply {
            if (audioOnly) {
                val music = AudioAttributes.Builder()
                    .setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build()
                setAudioAttributes(music, /* handleAudioFocus = */ false)
                setHandleAudioBecomingNoisy(true)
                setWakeMode(C.WAKE_MODE_NETWORK)
            }
            addAnalyticsListener(object : AnalyticsListener {
                override fun onVideoDecoderInitialized(
                    eventTime: AnalyticsListener.EventTime, decoderName: String, initializedTimestampMs: Long, initializationDurationMs: Long,
                ) {
                    _videoDecoder.value = decoderName
                }

                override fun onVideoDecoderReleased(eventTime: AnalyticsListener.EventTime, decoderName: String) {
                    _videoDecoder.value = null
                }

                override fun onLoadError(
                    eventTime: AnalyticsListener.EventTime, loadEventInfo: LoadEventInfo, mediaLoadData: MediaLoadData,
                    error: IOException, wasCanceled: Boolean,
                ) {
                    current?.takeIf { loaded?.url == it.url }?.let { lookElsewhere(it, failed = true) }
                }
            })
            addListener(object : Player.Listener {
                override fun onIsPlayingChanged(isPlaying: Boolean) {
                    if (isPlaying) pace.startAfresh()
                }

                override fun onTracksChanged(tracks: Tracks) {
                    _tracks.value = tracks
                    if (showExternalSubtitle) {
                        tracks.groups.firstOrNull { it.isExternalSubtitle() && it.isSupported }?.let { selectTrack(it, 0) }
                    }
                    val request = current ?: return
                    if (mayConvert(request) && StreamFormat.lacksDecoder(tracks)) playConverted(request, null)
                }

                override fun onPlaybackStateChanged(playbackState: Int) {
                    val title = current?.title.orEmpty()
                    if (
                        playbackState == Player.STATE_BUFFERING &&
                        currentReachedReady &&
                        tile == null &&
                        !dvr &&
                        current?.let(::usesAdaptiveHlsPolicy) == true
                    ) {
                        val learnedTarget = AdaptiveLivePolicy.targetAfterRebuffer(currentLiveTargetMillis)
                        if (learnedTarget != currentLiveTargetMillis) {
                            currentLiveTargetMillis = learnedTarget
                            current?.channelId?.takeIf { it != 0L }?.let { channelId ->
                                liveTargetPreferences.edit()
                                    .putLong(liveTargetKey(channelId), learnedTarget)
                                    .apply()
                            }
                        }
                    }
                    _state.value = when (playbackState) {
                        Player.STATE_BUFFERING -> State.Buffering(title)
                        Player.STATE_READY -> {
                            if (!currentReachedReady) playingSince = SystemClock.elapsedRealtime()
                            currentReachedReady = true
                            if (loaded?.url == current?.url) {
                                hasPlayed = true
                                fallbackFrom = null
                            }
                            linkWorked = current?.served?.elsewhere == false
                            State.Playing(title)
                        }
                        Player.STATE_IDLE -> _state.value
                        Player.STATE_ENDED -> {
                            // A broadcast has no end: its server has closed the connection. A file has one,
                            // in a list of channels as well.
                            val request = current?.takeIf {
                                it.isLive && it.bufferOf == null && !audioOnly && player.isCurrentMediaItemLive
                            }
                            when {
                                request == null -> State.Ended
                                restart(request, PlaybackErrors.LOST_CONNECTION) -> return
                                else -> State.Error(title, PlaybackErrors.LOST_CONNECTION, canRetry = false)
                            }
                        }
                        else -> _state.value
                    }
                    if (playbackState == Player.STATE_BUFFERING && currentReachedReady) current?.let(::lookElsewhere)
                }

                override fun onPlayerError(error: PlaybackException) {
                    _lastErrorHttpCode.value =
                        (error.cause as? HttpDataSource.InvalidResponseCodeException)?.responseCode
                    val request = current
                    // Nothing has been added to it for a while.
                    if (request?.bufferOf != null && error.cause is HlsPlaylistTracker.PlaylistStuckException) {
                        _state.value = State.Ended
                        return
                    }
                    val wasOn = request?.let(::isBroadcastThatWasOn) == true
                    if (request != null && mayConvert(request) &&
                        StreamFormat.isBeyondDevice(error.errorCode, error.cause, started = currentReachedReady || wasOn)
                    ) {
                        playConverted(request, PlaybackErrors.describe(appContext, error))
                        return
                    }
                    val item = player.currentMediaItem?.localConfiguration
                    val asHlsFallback = request != null && hlsFallbackUrl == request.url
                    val recovery = StreamFormat.recoveryFor(
                        errorCode = error.errorCode,
                        cause = error.cause,
                        declaredMimeType = item?.mimeType,
                        isHlsFallback = asHlsFallback,
                        wasOn = wasOn,
                        allowProgressive = request != null && loaded?.url == request.url && request.isLive &&
                            request.bufferOf == null && request.served?.elsewhere != false && !audioOnly &&
                            !currentReachedReady && item?.drmConfiguration == null,
                    )
                    val retryAsHls = recovery == StreamFormat.Recovery.RETRY_AS_HLS
                    if (request != null && (retryAsHls || recovery == StreamFormat.Recovery.RETRY_AS_PROGRESSIVE)) {
                        // Keep the spinner up and reuse the original address and headers.
                        if (retryAsHls) hlsFallbackUrl = request.url
                        else progressiveFallbackUrl = request.url
                        fallbackFrom = loaded?.address
                        this@PlayerController.play(request, debounce = false, null, restart = true, afresh = false)
                        return
                    }
                    val message = when {
                        // What came in the place of the stream isn't one: its server isn't back yet.
                        wasOn && StreamFormat.isParsingError(error.errorCode, error.cause) -> PlaybackErrors.LOST_CONNECTION
                        // Read as HLS it failed too: what the viewer needs to know is that the
                        // stream's format isn't one we can play, not why the HLS reading failed.
                        asHlsFallback && recovery == StreamFormat.Recovery.GIVE_UP -> PlaybackErrors.unsupportedContainer(appContext)
                        else -> PlaybackErrors.describe(appContext, error)
                    }
                    if (request != null && recovery == StreamFormat.Recovery.RESTART && restart(request, message)) return
                    val failure = State.Error(
                        request?.title.orEmpty(), message, canRetry = false,
                        formatError = !wasOn && StreamFormat.isParsingError(error.errorCode, error.cause),
                        // While the next channel is on its way, this is still about the last one.
                        channelId = request?.channelId?.takeIf { loaded?.url == request.url } ?: 0,
                        reach = PlaybackErrors.reachOf(error),
                    )
                    if (request == null || !triesElsewhere(request, failure)) _state.value = failure
                }
            })
        }

    init {
        diagnostics?.attach(player, pace)
    }

    // The sound delay belongs to the room (a soundbar, a Bluetooth speaker), not to the stream, so
    // every player follows the one setting, including while it is being changed.
    private val audioDelayJob = scope.launch {
        AppSettings.get(appContext).audioDelayMillis.collect { tuning.audioDelayMillis = it }
    }

    /** Something is wrong with [request], which was on until now, so it can be expected to come back. */
    private fun isBroadcastThatWasOn(request: Request): Boolean = request.isLive && hasPlayed && request.bufferOf == null

    /**
     * Opens [request] again after a while, by itself. False once that has been tried enough.
     *
     * @param why what the viewer reads if the wait is a long one, next to the button for trying at once.
     */
    private fun restart(request: Request, why: String): Boolean {
        // The radio has rules of its own.
        if (audioOnly) return false
        val wait = restarts.waitMillis(
            playedMillis = when {
                !currentReachedReady -> 0L
                request.isLive -> SystemClock.elapsedRealtime() - playingSince
                // A film carries on where it broke off, so every try gets further.
                else -> Long.MAX_VALUE
            },
            // One picture among four isn't worth taking the line from the others again and again.
            patient = isBroadcastThatWasOn(request) && tile == null,
        ) ?: return false
        _state.value = if (wait < Restarts.NOTICEABLE_MILLIS) State.Buffering(request.title)
        else State.Error(request.title, why, canRetry = true)
        switchJob?.cancel()
        switchJob = scope.launch {
            delay(wait)
            // Many servers end every connection after half a minute, which says nothing against them.
            val cutOff = currentReachedReady && request.served?.elsewhere == true
            play(request.fromHere(), debounce = false, debounceMillis = null, restart = true, afresh = !cutOff)
        }
        return true
    }

    /**
     * Goes on with [request] from another server if the one it is from is gone. Left to itself, the player can take a
     * minute to give up on that one. Asks once nothing has come for a while, or at once if something has [failed]: often
     * there are still some seconds to play by then, and the picture doesn't have to stop for it.
     */
    private fun lookElsewhere(request: Request, failed: Boolean = false) {
        val served = request.served?.takeIf { it.elsewhere } ?: return
        // What fails is tried again and again, which mustn't keep the question from being answered.
        if (elsewhereAsked?.isActive == true) return
        elsewhereJob?.cancel()
        elsewhereJob = scope.launch {
            var atOnce = failed
            fun wanted() = current === request && (atOnce || _state.value is State.Buffering)
            while (true) {
                if (!atOnce) delay(LOOK_ELSEWHERE_MILLIS)
                if (!wanted()) return@launch
                if (hasMoved(served)) break
                atOnce = false
            }
            if (wanted()) playElsewhere(request)
        }
    }

    private suspend fun hasMoved(served: ServedStream): Boolean {
        elsewhereAsked = currentCoroutineContext().job
        return served.moved().also { elsewhereAsked = null }
    }

    /**
     * Before the viewer reads of [failure], makes sure that it isn't the server of [request] that is gone, with another
     * to be had. False if there is nothing to find out.
     */
    private fun triesElsewhere(request: Request, failure: State.Error): Boolean {
        val served = request.served?.takeIf { it.elsewhere && loaded?.url == request.url } ?: return false
        _state.value = State.Buffering(request.title)
        elsewhereJob?.cancel()
        elsewhereJob = scope.launch {
            val moved = hasMoved(served)
            if (current !== request) return@launch
            if (moved) playElsewhere(request) else _state.value = failure
        }
        return true
    }

    private fun playElsewhere(request: Request) =
        play(request.fromHere(), debounce = false, debounceMillis = null, restart = true, afresh = false)

    /**
     * Switches playback.
     *
     * @param debounce when true (the default for channel surfing) the switch waits briefly so
     * that rapid presses collapse into a single tune. Pass false for a deliberate selection.
     * @param paused opens it, and leaves it standing at its first picture.
     */
    fun play(
        request: Request,
        debounce: Boolean = true,
        debounceMillis: Long? = null,
        paused: Boolean = false,
    ) {
        going = !paused
        if (paused) sound?.pause(voice)
        play(request, debounce, debounceMillis, restart = false)
    }

    /**
     * @param restart true only for the silent recovery after an error: same viewing, new connection.
     * @param afresh the address the stream was playing from is no good any more; ask for another.
     */
    private fun play(
        request: Request,
        debounce: Boolean,
        debounceMillis: Long?,
        restart: Boolean,
        afresh: Boolean = restart,
    ) {
        if (!audioOnly && !restart) VideoStarting.announce()
        // Cancelling here is what makes fast channel-changing safe: the previous switch never
        // reaches the player, so we never stack prepares.
        switchJob?.cancel()
        elsewhereJob?.cancel()
        asking = false
        if (current?.chosen != request.chosen) {
            // Audio "Off" is a per-stream choice: a channel that came up silent with no hint why
            // would look broken, so tuning to a different stream brings audio back.
            if (isAudioDisabled) enableAudio()
            setSubtitleDelay(0)
            converted = false
            conversionRefused = false
            hasPlayed = false
        }
        val added = request.externalSubtitle
        if (added != null && added.uri != current?.externalSubtitle?.uri) {
            // Picked by name once its track is there. Left to itself the player would rather have
            // one from the film that is in the viewer's language.
            showExternalSubtitle = added.shown
            if (added.shown) setTextAllowed(true)
        }
        current = request
        if (!restart) askForSound()
        app.opentv.diagnostics.PlaybackBusy.set(this, true)

        switchJob = scope.launch {
            if (debounce) delay(debounceMillis ?: switchDebounceMillis)
            // A silent restart keeps counting, so a stream that never starts stops being retried.
            if (!restart) restarts.reset()
            _lastErrorHttpCode.value = null
            diagnostics?.onPlayRequested(request, restart)
            currentReachedReady = false
            linkWorked = false
            if (hlsFallbackUrl != request.url) hlsFallbackUrl = null
            if (!restart || progressiveFallbackUrl != request.url) progressiveFallbackUrl = null
            val opened = open(request, afresh) ?: return@launch
            if (request.served?.elsewhere == true && fallbackFrom != null && fallbackFrom != opened.url) {
                hlsFallbackUrl = null
                progressiveFallbackUrl = null
            }
            diagnostics?.onOpened(opened.url)
            loaded = Loaded(request.url, opened.url)
            // A playlist can give a channel its own headers and licence, after a `|` on the URL.
            val spec = StreamSpec.parse(opened.url)
            httpFactory.setDefaultRequestProperties(spec.requestHeaders(request.userAgent))
            _state.value = State.Buffering(request.title)

            val adaptiveHls = usesAdaptiveHlsPolicy(request) && request.liveTargetOffsetMillis == null
            val savedLiveTarget = request.channelId.takeIf { adaptiveHls && it != 0L }?.let { channelId ->
                val key = liveTargetKey(channelId)
                if (liveTargetPreferences.contains(key)) liveTargetPreferences.getLong(key, 0L) else null
            }
            currentLiveTargetMillis = AdaptiveLivePolicy.targetFor(savedLiveTarget)

            val mediaItem = MediaItem.Builder()
                .setUri(spec.url)
                .apply {
                    // An explicit progressive type overrides the .m3u8 suffix. The extractors
                    // still sniff the response, including after an HTTP redirect.
                    val mimeType = when (request.url) {
                        progressiveFallbackUrl -> MimeTypes.VIDEO_MP2T
                        hlsFallbackUrl -> MimeTypes.APPLICATION_M3U8
                        else -> StreamFormat.declaredMimeType(spec.url)
                    }
                    mimeType?.let(::setMimeType)
                    drmConfigurationFor(spec)?.let(::setDrmConfiguration)
                    if (spec.isClearKey && !spec.licenseIsUrl) spec.clearKeyJson()?.let { setTag(ClearKeySet(it)) }
                    val fixedLiveOffset = request.liveTargetOffsetMillis
                    if (fixedLiveOffset != null) {
                        setLiveConfiguration(
                            MediaItem.LiveConfiguration.Builder()
                                .setTargetOffsetMs(fixedLiveOffset)
                                .build(),
                        )
                    } else if (adaptiveHls) {
                        setLiveConfiguration(
                            MediaItem.LiveConfiguration.Builder()
                                .setTargetOffsetMs(currentLiveTargetMillis)
                                .build(),
                        )
                    }
                    val subtitles = opened.subtitles.mapTo(mutableListOf()) { file ->
                        MediaItem.SubtitleConfiguration.Builder(Uri.parse(file.url))
                            .setMimeType(file.mimeType)
                            .setLanguage(file.language)
                            .setLabel(file.label)
                            .build()
                    }
                    request.externalSubtitle?.let { file ->
                        subtitles += MediaItem.SubtitleConfiguration.Builder(file.uri)
                            .setId(EXTERNAL_SUBTITLE_ID)
                            .setMimeType(file.mimeType)
                            .setLanguage(file.language ?: "und")
                            .setSelectionFlags(if (file.shown) C.SELECTION_FLAG_DEFAULT else 0)
                            .setLabel(file.label)
                            .build()
                    }
                    if (subtitles.isNotEmpty()) setSubtitleConfigurations(subtitles)
                }
                .build()

            // Asked for as the decoder starts, which is after this.
            decoders.forChannel = request.decoder
            with(player) {
                // stop() rather than release(): keeps the player and the surface alive.
                stop()
                clearMediaItems()
                streamCalls.hangUp()
                setMediaItem(mediaItem)
                if (!request.isLive && request.startPositionMillis > 0) {
                    seekTo(request.startPositionMillis)
                }
                playWhenReady = going
                prepare()
            }
            lookElsewhere(request)

            // A stream that never starts — a licence that never answers, a server that holds the
            // connection open — would otherwise leave the spinner up for good. Give up cleanly so
            // Back and the channel list keep working. (#13)
            delay(STARTUP_TIMEOUT_MILLIS)
            if (current == request && !currentReachedReady && _state.value is State.Buffering) {
                player.stop()
                if (isBroadcastThatWasOn(request) && restart(request, PlaybackErrors.LOST_CONNECTION)) return@launch
                _state.value = State.Error(
                    title = request.title,
                    message = "This channel didn't start. It may be offline, or protected in a way " +
                        "this device can't play.",
                    canRetry = true,
                    channelId = request.channelId,
                )
            }
        }
    }

    /**
     * Where to play [request] from, asking for that if need be. Null if there is no way to play it;
     * the viewer has been told why.
     */
    private suspend fun open(request: Request, afresh: Boolean): ServedStream.Opened? {
        val served = request.served ?: return ServedStream.Opened(request.url)
        _state.value = State.Buffering(request.title)
        // What was on has to go first: it may be holding the only tuner its server has.
        player.stop()
        player.clearMediaItems()
        streamCalls.hangUp()
        loaded = null
        asking = true
        var refusal: String? = null
        val opened = try {
            served.open(converted, afresh)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            refusal = e.message
            null
        }
        asking = false
        if (opened != null) return opened
        if (converted) {
            converted = false
            conversionRefused = true
            // Whatever this device does play of it is better than nothing.
            if (unplayable == null) return open(request, afresh = false)
            refusal = unplayable
        }
        val why = refusal ?: PlaybackErrors.notOpened()
        if (!isBroadcastThatWasOn(request) || !restart(request, why)) {
            _state.value = State.Error(
                request.title, why, canRetry = false, refused = true,
                channelId = request.channelId, reach = PlaybackErrors.Reach.PERHAPS_ALL,
            )
        }
        return null
    }

    /**
     * How to ask for [request] once more, for a copy of it to be made while it is not playing here: see
     * [ServedStream.again]. Null if it always has the same address.
     */
    fun asking(request: Request): (suspend (failed: Boolean) -> String?)? {
        val served = request.served ?: return null
        val converted = converted
        return { failed -> served.again(converted, failed)?.url }
    }

    private fun mayConvert(request: Request): Boolean =
        request.served?.converts == true && !converted && !conversionRefused

    /** Goes on with [request] in a version its server converts. [why] is as for [unplayable]. */
    private fun playConverted(request: Request, why: String?) {
        converted = true
        unplayable = why
        play(request.fromHere(), debounce = false, debounceMillis = null, restart = true, afresh = false)
    }

    /** The same request from where the player has got to, so a film that breaks off carries on there. */
    private fun Request.fromHere(): Request =
        if (isLive || player.mediaItemCount == 0) this else copy(startPositionMillis = player.currentPosition.coerceAtLeast(0L))

    fun retry() {
        going = true
        current?.let { play(it.fromHere(), debounce = false, debounceMillis = null, restart = false, afresh = true) }
    }

    /** Whether [request] is what this player is playing, or about to. */
    fun canReuse(request: Request): Boolean =
        current?.url == request.url && current?.decoder == request.decoder &&
            // Asking for the address a second time would only start that over.
            (asking || loaded?.url == request.url) &&
            (_state.value is State.Buffering || _state.value is State.Playing)

    /** Adds an external subtitle and resumes the current VOD item from its current position. */
    fun setExternalSubtitle(file: ExternalSubtitle) {
        val request = current ?: return
        if (request.externalSubtitle?.uri == file.uri) {
            // It is there already, only switched off or passed over for another.
            val track = _tracks.value.groups.firstOrNull { it.isExternalSubtitle() && it.isSupported }
            if (track != null) {
                selectTrack(track, 0)
            } else {
                showExternalSubtitle = true
                setTextAllowed(true)
            }
            return
        }
        play(
            request.copy(startPositionMillis = player.currentPosition.coerceAtLeast(0L), externalSubtitle = file),
            debounce = false,
            paused = !going,
        )
    }

    private fun setTextAllowed(allowed: Boolean) {
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
            .clearOverridesOfType(C.TRACK_TYPE_TEXT)
            .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, !allowed)
            .build()
    }

    /**
     * The quick captions toggle. On is *not* merely "allow the text renderer" — that leaves it
     * to the selector to guess a language, which for a lot of IPTV streams guesses nothing and
     * the user sees no captions even though they turned them on. So On explicitly selects the
     * first available subtitle track; Off disables text entirely.
     */
    fun setSubtitlesEnabled(enabled: Boolean) {
        if (!enabled) {
            disableText()
            return
        }
        val firstText = _tracks.value.groups.firstOrNull { it.type == C.TRACK_TYPE_TEXT && it.isSupported }
        if (firstText != null) {
            selectTrack(firstText, firstSupportedIndex(firstText))
        } else {
            // Nothing to select yet — allow the renderer so a track that arrives later can be
            // picked up, and re-assert once tracks change.
            setTextAllowed(true)
        }
    }

    /** Force a specific audio or text track on (used by the in-player pickers). */
    fun selectTrack(group: Tracks.Group, trackIndex: Int) {
        if (group.type == C.TRACK_TYPE_TEXT) showExternalSubtitle = false
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
            .setOverrideForType(TrackSelectionOverride(group.mediaTrackGroup, trackIndex))
            .setTrackTypeDisabled(group.type, false)
            .build()
    }

    /** Turn subtitles off entirely. */
    fun disableText() {
        showExternalSubtitle = false
        setTextAllowed(false)
    }

    /**
     * Turn audio off entirely (the "Off" entry in the audio picker). Unlike a mute this drops the
     * audio renderer, so nothing is decoded; it is undone by picking a track or by [enableAudio].
     */
    fun disableAudio() {
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
            .clearOverridesOfType(C.TRACK_TYPE_AUDIO)
            .setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, true)
            .build()
    }

    /** Let the selector pick an audio track again. */
    fun enableAudio() {
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
            .clearOverridesOfType(C.TRACK_TYPE_AUDIO)
            .setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, false)
            .build()
    }

    /**
     * Caps the picture the track selector picks, for a player whose view is only part of the
     * screen (a multiview tile). With an adaptive stream this picks the lowest rung that still
     * fills the tile; a single-rendition stream is unaffected and plays as it is. Null clears it.
     */
    fun setVideoCap(maxWidth: Int?, maxHeight: Int?) {
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
            .apply {
                if (maxWidth == null || maxHeight == null) clearVideoSizeConstraints()
                else setMaxVideoSize(maxWidth, maxHeight)
            }
            .build()
    }

    val isAudioDisabled: Boolean
        get() = player.trackSelectionParameters.disabledTrackTypes.contains(C.TRACK_TYPE_AUDIO)

    fun seekBackward() {
        if (player.isCurrentMediaItemSeekable) player.seekBack()
    }

    fun seekForward() {
        if (player.isCurrentMediaItemSeekable) player.seekForward()
    }

    val isSeekable: Boolean get() = player.isCurrentMediaItemSeekable

    /**
     * Back to the live edge.
     *
     * The edge is where the stream is being produced, not where playback is: a live player
     * deliberately rides a few seconds behind it so it can absorb a hiccup. ExoPlayer's
     * default position is exactly that point, and for a live window it is the live edge
     * minus the target offset — which is where the picture belongs.
     */
    fun seekToLive() {
        player.seekToDefaultPosition()
    }

    private fun firstSupportedIndex(group: Tracks.Group): Int {
        for (i in 0 until group.length) if (group.isTrackSupported(i)) return i
        return 0
    }

    fun stop() {
        switchJob?.cancel()
        elsewhereJob?.cancel()
        asking = false
        current = null
        going = false
        loaded = null
        app.opentv.diagnostics.PlaybackBusy.set(this, false)
        diagnostics?.onStopped()
        player.stop()
        player.clearMediaItems()
        streamCalls.hangUp()
        sound?.stop(voice)
        _state.value = State.Idle
    }

    /**
     * How long the picture has been standing still although its stream is there: this device can't keep up.
     * Zero as long as all is well, and for a stream without a picture.
     */
    fun standingMillis(): Long {
        val hasEnough = player.isPlaying && player.videoFormat != null && player.totalBufferedDuration >= ENOUGH_TO_PLAY_MILLIS
        return if (hasEnough) pace.lately().standingMillis else 0
    }

    fun release() {
        switchJob?.cancel()
        elsewhereJob?.cancel()
        loaded = null
        audioDelayJob.cancel()
        app.opentv.diagnostics.PlaybackBusy.set(this, false)
        diagnostics?.onStopped()
        player.release()
        streamCalls.hangUp()
        sound?.stop(voice)
        // Drop the shared NAS playback connection when the player goes away.
        runCatching { app.opentv.recording.Nas.releaseReadCache() }
    }

    private companion object {
        /** With less than this in store, a picture that stands still is waiting for its stream. */
        const val ENOUGH_TO_PLAY_MILLIS = 1_000L

        const val DEFAULT_USER_AGENT = "OpenTV/0.1 (Android)"

        const val SWITCH_DEBOUNCE_MILLIS = 350L
        const val STARTUP_TIMEOUT_MILLIS = 30_000L

        /** Most channels are there by then. */
        const val LOOK_ELSEWHERE_MILLIS = 4_000L
        const val LIVE_TARGET_PREFERENCES = "adaptive_live_targets_v1"

        /**
         * Larger than ExoPlayer's defaults. IPTV sources are much twitchier than a CDN, and a
         * deeper buffer is the difference between a momentary hiccup and a visible stall.
         */
        const val MIN_BUFFER_MILLIS = 15_000
        const val MAX_BUFFER_MILLIS = 60_000
        const val BUFFER_FOR_PLAYBACK_MILLIS = 2_500
        const val BUFFER_FOR_PLAYBACK_AFTER_REBUFFER_MILLIS = 5_000

        // Watch-while-recording: hold playback a cushion *behind* the file's growing edge rather than
        // right on it. IPTV sources arrive in bursts, so a shallow buffer drains to nothing between
        // bursts and the picture stalls every second or two — worst over SMB to a NAS, where every
        // read is a network round-trip. Waiting for ~8s of reservoir before playback (and rebuilding
        // it after any stall) rides straight over those gaps; because playback and the recorder both
        // advance at 1x, that cushion holds without ever catching the edge again.
        const val LIVE_REC_MAX_BUFFER_MILLIS = 60_000

        /** What the player keeps ready in Lite mode at most: 50 seconds of a channel in HD with 8 Mbit/s. */
        const val LITE_RESERVE_BYTES = 48 * 1024 * 1024
        const val LIVE_REC_BUFFER_FOR_PLAYBACK_MILLIS = 8_000
        const val LIVE_REC_BUFFER_AFTER_REBUFFER_MILLIS = 8_000

        const val TILE_SWITCH_DEBOUNCE_MILLIS = 700L
    }

    private fun liveTargetKey(channelId: Long): String = "channel_$channelId"

    private fun usesAdaptiveHlsPolicy(request: Request): Boolean =
        progressiveFallbackUrl != request.url &&
            (AdaptiveLivePolicy.appliesTo(request.isLive, StreamSpec.parse(address ?: request.url).url) ||
                (request.isLive && hlsFallbackUrl == request.url))

    /**
     * What Media3 needs to know about a protected stream. ClearKey keys in the playlist still
     * need a configuration, so the media source asks [drmProvider] for a session at all.
     */
    private fun drmConfigurationFor(spec: StreamSpec): MediaItem.DrmConfiguration? {
        val uuid = when {
            spec.isClearKey -> C.CLEARKEY_UUID
            spec.isWidevine -> C.WIDEVINE_UUID
            else -> return null
        }
        return MediaItem.DrmConfiguration.Builder(uuid)
            .apply {
                if (spec.licenseIsUrl) {
                    setLicenseUri(spec.licenseUrl)
                    setLicenseRequestHeaders(spec.licenseRequestHeaders)
                }
            }
            .build()
    }
}

/** How far the buttons for back and forward go. */
internal const val SEEK_INCREMENT_MILLIS = 15_000L

/** A subtitle file that isn't part of the film or episode it is shown with. */
data class ExternalSubtitle(
    val uri: Uri,
    val mimeType: String,
    val label: String?,
    /** A language tag, if known. */
    val language: String? = null,
    /** False to have it among the tracks but not on. */
    val shown: Boolean = true,
)

/** Whether this is the [ExternalSubtitle], rather than a track of the film's own. */
internal fun Tracks.Group.isExternalSubtitle(): Boolean =
    type == C.TRACK_TYPE_TEXT && getTrackFormat(0).id?.substringAfterLast(':') == EXTERNAL_SUBTITLE_ID

private const val EXTERNAL_SUBTITLE_ID = "opentv-external"
