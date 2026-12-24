/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.radio

import android.content.Context
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import app.opentv.R
import app.opentv.player.PlayerController
import app.opentv.player.StreamFormat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient

/**
 * The radio's own player. The app's [PlayerController], so that a station gets the same treatment of
 * awkward providers as a channel does, set to sound only.
 */
internal class StreamRadioEngine(
    private val context: Context,
    scope: CoroutineScope,
    httpClient: OkHttpClient,
) : RadioEngine {
    private val controller = PlayerController(
        context = context,
        scope = scope,
        httpClient = httpClient,
        // The session asks for it.
        sound = null,
        subtitlesEnabled = false,
        audioOnly = true,
    )
    private var station = ""

    override var listener: RadioEngine.Listener? = null

    private val stateJob: Job

    init {
        controller.player.addListener(object : Player.Listener {
            override fun onMediaMetadataChanged(metadata: MediaMetadata) {
                listener?.onSong(songTitle(metadata.artist, metadata.title, station))
            }

            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                if (!playWhenReady && reason == Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_BECOMING_NOISY) {
                    listener?.onUnplugged()
                }
            }
        })
        stateJob = scope.launch { controller.state.collect(::onState) }
    }

    private fun onState(state: PlayerController.State) {
        when (state) {
            PlayerController.State.Idle -> Unit
            is PlayerController.State.Buffering -> listener?.onWaiting()
            is PlayerController.State.Playing -> listener?.onHeard()
            PlayerController.State.Ended ->
                listener?.onDropped(context.getString(R.string.radio_error_ended), hopeless = false)
            is PlayerController.State.Error -> {
                val error = controller.player.playerError
                when {
                    // The user's own server wouldn't open the station, and has said why.
                    state.refused -> listener?.onDropped(state.message, hopeless = true)
                    // The controller also gives up on a stream that never answers. There is no player
                    // error then, and what is left to say is that nothing came.
                    error == null -> listener?.onDropped(context.getString(R.string.radio_error_silent), hopeless = true)
                    else -> listener?.onDropped(state.message, hopeless = isHopeless(error))
                }
            }
        }
    }

    /** The address is wrong, or what is behind it can't be played here. Neither changes by asking again. */
    private fun isHopeless(error: PlaybackException): Boolean =
        controller.lastErrorHttpCode.value in GONE ||
            StreamFormat.isUnsupportedContainer(error.errorCode, error.cause) ||
            error.errorCode in NO_DECODER

    override fun open(stream: PlayerController.Request) {
        station = stream.title
        controller.play(stream, debounce = false)
    }

    override fun pause() {
        controller.player.playWhenReady = false
    }

    override fun resume() {
        controller.player.playWhenReady = true
    }

    override fun close() = controller.stop()

    override fun setVolume(volume: Float) {
        controller.player.volume = volume
    }

    override fun release() {
        listener = null
        stateJob.cancel()
        controller.release()
    }

    private companion object {
        val GONE = setOf(401, 404, 410)
        val NO_DECODER = setOf(
            PlaybackException.ERROR_CODE_DECODER_QUERY_FAILED,
            PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES,
            PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED,
        )
    }
}
