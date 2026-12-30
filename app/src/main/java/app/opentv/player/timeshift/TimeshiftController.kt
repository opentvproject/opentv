/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.player.timeshift

import android.content.Context
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Timeline
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.UriUtil
import androidx.media3.exoplayer.hls.HlsManifest
import app.opentv.player.PlayerController
import app.opentv.recording.HlsPlaylist
import app.opentv.recording.HlsSegmentFeed
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Pause and rewind for live TV in the full-screen player.
 *
 * Two ways to do it, chosen per stream by [TimeshiftMath.mode]:
 *  - **The stream's own window.** An HLS or DASH channel that publishes a long rewind window can
 *    simply be paused and seeked in; ExoPlayer does the rest. Nothing is stored.
 *  - **A local buffer.** Anything else (a raw `.ts` feed, HLS with the usual one-minute window)
 *    starts a [LocalTimeshiftBuffer] the first time it is paused or rewound: the player lets go of
 *    the provider, the buffer takes over that one connection, and the player plays the buffer.
 *    From then on rewind reaches back to that moment, up to the buffer's length, and "Live" is the
 *    newest chunk. Changing channel throws the buffer away.
 *
 * Starting the buffer on demand rather than for every channel is deliberate: playing every channel
 * through a buffer would add seconds to every zap for a feature most zaps never use.
 */
@OptIn(UnstableApi::class)
class TimeshiftController(
    private val context: Context,
    private val controller: PlayerController,
    private val httpClient: OkHttpClient,
    private val scope: CoroutineScope,
    private val enabled: () -> Boolean,
    private val bufferMillis: () -> Long,
    // A live stream can supply a seekable window without local recording.
    private val observeSeeks: () -> Boolean = { false },
) {
    data class Status(
        val mode: TimeshiftMath.Mode = TimeshiftMath.Mode.OFF,
        /** How far behind live the picture is (0 at live). */
        val behindMillis: Long = 0,
        /** How far back can be reached from live right now. */
        val windowMillis: Long = 0,
        /** Paused or behind live: the bar offers "Live" and shows how far behind. */
        val timeshifted: Boolean = false,
        /** The local buffer is starting and has nothing to play yet. */
        val preparing: Boolean = false,
    )

    private val _status = MutableStateFlow(Status())
    val status: StateFlow<Status> = _status.asStateFlow()

    /** Fires once each time a channel turned out not to be bufferable, for the screen to say so. */
    private val _failures = MutableStateFlow(0)
    val failures: StateFlow<Int> = _failures.asStateFlow()

    private var live: PlayerController.Request? = null
    private var buffer: LocalTimeshiftBuffer? = null
    private var onLocal = false
    private var baseline: Long? = null
    private var playWhenLocalReady = false

    /** Paused because another app has the sound now. Nothing may play then before somebody says so. */
    private var silenced = false
    private val ticker: Job
    private val end: Job

    init {
        if (STALE_CLEANED.compareAndSet(false, true)) LocalTimeshiftBuffer.cleanUpStale(context)
        ticker = scope.launch {
            while (isActive) {
                tick()
                delay(TICK_MILLIS)
            }
        }
        end = scope.launch {
            controller.state.collect {
                // Nothing more comes of the buffer: the channel broke off for good, or for longer than
                // there was video for. It may be back, and waiting for it is the player's business.
                if (onLocal && (it is PlayerController.State.Ended || it is PlayerController.State.Error && !it.canRetry)) backToChannel()
            }
        }
    }

    /** The player was just tuned to [request] (a new channel, or another copy): start afresh. */
    fun onTuned(request: PlayerController.Request) {
        stopBuffer()
        live = request
        onLocal = false
        silenced = false
        baseline = null
        _status.value = Status(mode = currentMode())
    }

    /**
     * @param forOthers it isn't the viewer who pauses: another app has taken the sound. If the channel can't be
     * kept, it stands still then, instead of going on live over whatever is being heard.
     */
    fun pause(forOthers: Boolean = false) {
        silenced = forOthers
        playWhenLocalReady = false
        val mode = currentMode()
        if (mode == TimeshiftMath.Mode.NATIVE || reportingWindow()) captureBaseline()
        controller.setPaused(true)
        if (mode == TimeshiftMath.Mode.LOCAL && !onLocal && buffer == null) startLocal(playWhenReady = false)
        tick()
    }

    fun resume() {
        silenced = false
        if (buffer != null && !onLocal) {
            playWhenLocalReady = true
        } else {
            controller.setPaused(false)
        }
        tick()
    }

    /** Rewinds ([deltaMillis] < 0) or skips forward within what can be reached; past live goes live. */
    fun seekBy(deltaMillis: Long) {
        val player = controller.player
        when (currentMode()) {
            TimeshiftMath.Mode.OFF -> {
                if (reportingWindow()) captureBaseline()
                if (deltaMillis < 0) controller.seekBackward() else controller.seekForward()
            }
            TimeshiftMath.Mode.LOCAL -> if (!onLocal) {
                // Nothing buffered yet: start now, so rewinding works from this moment on.
                if (deltaMillis < 0 && buffer == null) startLocal(playWhenReady = player.playWhenReady)
            } else {
                seekWithin(deltaMillis)
            }
            TimeshiftMath.Mode.NATIVE -> {
                captureBaseline()
                seekWithin(deltaMillis)
            }
        }
        tick()
    }

    fun goLive() {
        val player = controller.player
        if (onLocal || currentMode() == TimeshiftMath.Mode.NATIVE || (baseline != null && reportingWindow())) {
            // To the same live point "behind live" is measured from. Not seekToDefaultPosition():
            // a live HLS window keeps the default position it had when it was prepared, which for
            // the local buffer is its very first chunk.
            val window = player.duration.takeIf { it != C.TIME_UNSET && it > 0 }
            if (window != null) {
                player.seekTo((window - baselineMillis()).coerceAtLeast(0L))
            } else {
                player.seekToDefaultPosition()
            }
        }
        silenced = false
        playWhenLocalReady = true
        controller.setPaused(false)
        tick()
    }

    /** The player is about to show something else, or nothing. */
    fun leave() {
        stopBuffer()
        live = null
        onLocal = false
        baseline = null
        _status.value = Status()
    }

    fun release() {
        ticker.cancel()
        end.cancel()
        stopBuffer()
    }

    private fun seekWithin(deltaMillis: Long) {
        val player = controller.player
        val window = player.duration.takeIf { it != C.TIME_UNSET && it > 0 } ?: return
        val target = TimeshiftMath.seekTarget(
            positionMillis = player.currentPosition,
            deltaMillis = deltaMillis,
            windowMillis = window,
            baselineMillis = baselineMillis(),
            safetyMillis = safetyMillis(),
        )
        if (target == null) {
            player.seekTo((window - baselineMillis()).coerceAtLeast(0L))
        } else {
            player.seekTo(target)
        }
    }

    private fun startLocal(playWhenReady: Boolean) {
        val request = live ?: return
        // Where it is playing from now, which for some channels is more than the request says.
        val address = (controller.address ?: request.url).takeUnless { request.served?.singleUse == true }
        val paused = placeOnScreen()
        captureBaseline()
        // Closer to live than the player was, it would be ahead of the channel it had been playing.
        val fromLive = maxOf(baselineMillis(), LocalTimeshiftBuffer.LIVE_OFFSET_MILLIS)
        // Let go of the provider before the buffer connects: a one-connection account would
        // otherwise see the second connection refused, or the first one cut. The paused picture
        // stays on screen while the buffer fills.
        controller.player.stop()
        val local = LocalTimeshiftBuffer(
            context, httpClient, address, request.userAgent, bufferMillis(), controller.asking(request), paused,
        )
        buffer = local
        playWhenLocalReady = playWhenReady
        local.start()
        _status.value = _status.value.copy(mode = TimeshiftMath.Mode.LOCAL, preparing = true, timeshifted = true)
        scope.launch {
            local.ready.first { it }
            if (buffer !== local) return@launch
            onLocal = true
            baseline = fromLive
            controller.play(
                PlayerController.Request(
                    url = Uri.fromFile(local.playlistFile).toString(),
                    title = request.title,
                    userAgent = request.userAgent,
                    isLive = true,
                    sourceId = request.sourceId,
                    liveTargetOffsetMillis = LocalTimeshiftBuffer.LIVE_OFFSET_MILLIS,
                    bufferOf = request.url,
                    decoder = request.decoder,
                ),
                debounce = false,
                paused = !playWhenLocalReady,
            )
            // From where it was paused, or else the start of the buffer: that is the moment of the pause.
            controller.player.seekTo(local.startMillis)
            tick()
        }
        scope.launch {
            local.failed.first { it }
            if (buffer !== local) return@launch
            // Couldn't buffer this one, so say so.
            val playsAgain = !silenced
            backToChannel()
            if (playsAgain) _failures.value++
        }
    }

    /** Which piece of a channel in pieces is on the screen. Null for a channel that is a single stream. */
    private fun placeOnScreen(): LocalTimeshiftBuffer.Place? {
        val player = controller.player
        val list = (player.currentManifest as? HlsManifest)?.mediaPlaylist ?: return null
        val position = player.currentPosition.coerceAtLeast(0L) * 1_000L
        val index = list.segments.indexOfLast { it.relativeStartTimeUs <= position }
        if (index < 0) return null
        // Only plain ones: for the rest it takes what else the playlist says about them.
        val pieces = list.segments.withIndex().drop(index).filter { (_, piece) ->
            piece.fullSegmentEncryptionKeyUri == null && piece.initializationSegment == null && piece.byteRangeLength == C.LENGTH_UNSET.toLong()
        }.map { (i, piece) ->
            HlsPlaylist.Segment(
                sequence = list.mediaSequence + i,
                url = UriUtil.resolve(list.baseUri, piece.url),
                afterBreak = i > 0 && list.segments[i - 1].relativeDiscontinuitySequence != piece.relativeDiscontinuitySequence,
            )
        }
        return LocalTimeshiftBuffer.Place(
            number = list.mediaSequence + index,
            millis = (position - list.segments[index].relativeStartTimeUs) / 1_000L,
            pieces = HlsSegmentFeed.Known(list.baseUri, pieces),
        )
    }

    /** Gives the buffer up for the channel itself, live. It stands still there while another app has the sound. */
    private fun backToChannel() {
        val request = live ?: return
        stopBuffer()
        onLocal = false
        baseline = null
        controller.play(request, debounce = false, paused = silenced)
        _status.value = Status(mode = TimeshiftMath.Mode.LOCAL)
    }

    private fun stopBuffer() {
        buffer?.stop()
        buffer = null
    }

    private fun reportingWindow(): Boolean {
        if (!observeSeeks()) return false
        val player = controller.player
        return TimeshiftMath.canObserveNativeSeek(
            enabled = enabled(),
            isLive = live?.isLive == true,
            isDynamic = player.isCurrentMediaItemDynamic,
            isSeekable = player.isCurrentMediaItemSeekable,
            windowMillis = player.duration,
        )
    }

    private fun currentMode(): TimeshiftMath.Mode {
        if (!enabled() || live == null) return TimeshiftMath.Mode.OFF
        if (onLocal || buffer != null) return TimeshiftMath.Mode.LOCAL
        val player = controller.player
        val timeline = player.currentTimeline
        val window = if (timeline.isEmpty) null else timeline.getWindow(player.currentMediaItemIndex, Timeline.Window())
        return TimeshiftMath.mode(
            enabled = true,
            isLive = live?.isLive == true,
            isDynamic = window?.isDynamic == true,
            isSeekable = window?.isSeekable == true,
            windowMillis = player.duration.takeIf { it != C.TIME_UNSET } ?: 0L,
            requestedBufferMillis = bufferMillis(),
        )
    }

    /** The distance from the window's end the player keeps at "live"; measured before the first pause. */
    private fun captureBaseline() {
        if (baseline != null) return
        val player = controller.player
        val window = player.duration.takeIf { it != C.TIME_UNSET } ?: return
        baseline = (window - player.currentPosition).coerceAtLeast(0L)
    }

    private fun baselineMillis(): Long = baseline ?: 0L

    /** How close to the start of the window is too close, as it moves on. */
    private fun safetyMillis(): Long = when {
        !onLocal -> NATIVE_SAFETY_MILLIS
        buffer?.isFull == true -> LocalTimeshiftBuffer.CHUNK_MILLIS * 2
        else -> 0L
    }

    private fun tick() {
        val mode = currentMode()
        val player = controller.player
        val window = player.duration.takeIf { it != C.TIME_UNSET && it > 0 } ?: 0L
        val shiftable = mode == TimeshiftMath.Mode.NATIVE || onLocal
        if (shiftable && window > 0) {
            // Paused long enough that the oldest video is being let go: carry on from the oldest
            // still kept, rather than fall out of the window and fail.
            val safety = safetyMillis()
            if (window > safety * 2 && player.currentPosition < safety) player.seekTo(safety)
        }
        val measured = shiftable || (baseline != null && reportingWindow())
        val behind = if (measured && window > 0) {
            TimeshiftMath.behindLive(window, player.currentPosition, baselineMillis())
        } else {
            0L
        }
        val preparing = buffer != null && !onLocal
        _status.value = Status(
            mode = mode,
            behindMillis = behind,
            windowMillis = if (measured) (window - baselineMillis()).coerceAtLeast(0L) else 0L,
            timeshifted = preparing ||
                (measured && (!TimeshiftMath.isAtLive(behind) || !player.playWhenReady)),
            preparing = preparing,
        )
    }

    private companion object {
        const val TICK_MILLIS = 1_000L
        const val NATIVE_SAFETY_MILLIS = 15_000L
        val STALE_CLEANED = AtomicBoolean(false)
    }
}
