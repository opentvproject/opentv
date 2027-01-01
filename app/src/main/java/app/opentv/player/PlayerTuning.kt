/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.player

import android.content.Context
import android.os.Handler
import android.os.Looper
import androidx.annotation.OptIn
import androidx.media3.common.Format
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.audio.AudioRendererEventListener
import androidx.media3.exoplayer.audio.MediaCodecAudioRenderer
import androidx.media3.exoplayer.mediacodec.MediaCodecInfo
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ForwardingRenderer
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.ForwardingAudioSink
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.text.TextOutput
import androidx.media3.exoplayer.video.MediaCodecVideoRenderer
import androidx.media3.exoplayer.video.VideoRendererEventListener
import app.opentv.diagnostics.PicturePace
import java.util.ArrayList

/**
 * What a viewer nudges while something plays: the sound against the picture, and the subtitles
 * against both. Set from the screen and read on the playback thread, so each is one volatile value.
 */
class PlayerTuning {

    /** Above zero the sound comes later than the picture, below zero sooner. */
    @Volatile
    var audioDelayMillis: Int = 0

    /** Above zero subtitles appear later, below zero sooner. */
    @Volatile
    var subtitleDelayMillis: Int = 0

    companion object {
        /** One press. Fine enough that lips and words can be matched by eye. */
        const val AUDIO_STEP_MILLIS = 50
        const val AUDIO_LIMIT_MILLIS = 3_000

        const val SUBTITLE_STEP_MILLIS = 250
        const val SUBTITLE_LIMIT_MILLIS = 60_000

        /** [value] moved by [steps] presses of [step], kept within [limit] either way. */
        fun stepped(value: Int, steps: Int, step: Int, limit: Int): Int =
            (value + steps * step).coerceIn(-limit, limit)
    }
}

/**
 * Moves the sound against the picture by moving the clock, not the sound.
 *
 * The picture and the subtitles follow the position the audio output reports. Reporting it a
 * little further on shows each frame that much sooner, which is the same as playing the sound
 * later. The sound itself is never touched, so this works the same with Dolby Digital or DTS
 * passed straight through to an amplifier, where there are no samples to shift.
 */
@OptIn(UnstableApi::class)
internal class DelayedAudioSink(
    sink: AudioSink,
    private val tuning: PlayerTuning,
) : ForwardingAudioSink(sink) {

    override fun getCurrentPositionUs(sourceEnded: Boolean): Long {
        val position = super.getCurrentPositionUs(sourceEnded)
        return if (position == AudioSink.CURRENT_POSITION_NOT_SET) position
        else position + tuning.audioDelayMillis * 1_000L
    }
}

/**
 * Shows subtitles sooner or later than the stream says, by telling the subtitle renderer it is a
 * little later or earlier than it is.
 *
 * Media3 tells its own text renderer where the programme ends, which it cannot do through this
 * wrapper. Without that, a subtitle file longer than its film, or one moved later, would hold the
 * film's end back until the last line had been shown, and with it the next episode. So this always
 * says it has finished: the film then ends when its picture and sound do. Lines are drawn regardless.
 */
@OptIn(UnstableApi::class)
internal class ShiftedTextRenderer(
    renderer: Renderer,
    private val tuning: PlayerTuning,
) : ForwardingRenderer(renderer) {

    private fun shifted(positionUs: Long): Long = positionUs - tuning.subtitleDelayMillis * 1_000L

    override fun render(positionUs: Long, elapsedRealtimeUs: Long) =
        super.render(shifted(positionUs), elapsedRealtimeUs)

    override fun getDurationToProgressUs(positionUs: Long, elapsedRealtimeUs: Long): Long =
        super.getDurationToProgressUs(shifted(positionUs), elapsedRealtimeUs)

    override fun isEnded(): Boolean = true
}

/** Media3's own renderers, with the viewer's sound and subtitle timing applied, and their choice of [decoders]. [pace] hears of every picture. */
@OptIn(UnstableApi::class)
internal class TunableRenderersFactory(
    context: Context,
    private val tuning: PlayerTuning,
    private val decoders: DecoderOrder,
    private val pace: PicturePace? = null,
) : DefaultRenderersFactory(context) {

    override fun buildVideoRenderers(
        context: Context,
        extensionRendererMode: Int,
        mediaCodecSelector: MediaCodecSelector,
        enableDecoderFallback: Boolean,
        eventHandler: Handler,
        eventListener: VideoRendererEventListener,
        allowedVideoJoiningTimeMs: Long,
        out: ArrayList<Renderer>,
    ) {
        val first = out.size
        super.buildVideoRenderers(
            context, extensionRendererMode, mediaCodecSelector, enableDecoderFallback, eventHandler, eventListener, allowedVideoJoiningTimeMs, out,
        )
        for (i in first until out.size) {
            if (out[i] !is MediaCodecVideoRenderer) continue
            out[i] = OrderedVideoRenderer(
                context, codecAdapterFactory, mediaCodecSelector, eventHandler, eventListener, allowedVideoJoiningTimeMs, decoders, pace,
            )
        }
    }

    override fun buildAudioRenderers(
        context: Context,
        extensionRendererMode: Int,
        mediaCodecSelector: MediaCodecSelector,
        enableDecoderFallback: Boolean,
        audioSink: AudioSink,
        eventHandler: Handler,
        eventListener: AudioRendererEventListener,
        out: ArrayList<Renderer>,
    ) {
        val first = out.size
        super.buildAudioRenderers(
            context, extensionRendererMode, mediaCodecSelector, enableDecoderFallback,
            audioSink, eventHandler, eventListener, out,
        )
        // The player outlives each station. Decide fallback at codec creation, preserving
        // extension renderers and leaving automatic video selection independent.
        for (i in first until out.size) {
            if (out[i] !is MediaCodecAudioRenderer) continue
            out[i] = object : MediaCodecAudioRenderer(
                context, codecAdapterFactory, mediaCodecSelector, true, eventHandler, eventListener, audioSink,
            ) {
                override fun getDecoderInfos(
                    selector: MediaCodecSelector, format: Format, requiresSecureDecoder: Boolean,
                ): List<MediaCodecInfo> {
                    val choices = super.getDecoderInfos(selector, format, requiresSecureDecoder)
                    return if (decoders.audioFallsBack) choices else choices.take(1)
                }
            }
        }
    }

    override fun buildAudioSink(
        context: Context,
        enableFloatOutput: Boolean,
        enableAudioOutputPlaybackParams: Boolean,
    ): AudioSink? = super.buildAudioSink(context, enableFloatOutput, enableAudioOutputPlaybackParams)
        ?.let { DelayedAudioSink(it, tuning) }

    override fun buildTextRenderers(
        context: Context,
        output: TextOutput,
        outputLooper: Looper,
        extensionRendererMode: Int,
        out: ArrayList<Renderer>,
    ) {
        val first = out.size
        super.buildTextRenderers(context, output, outputLooper, extensionRendererMode, out)
        for (i in first until out.size) out[i] = ShiftedTextRenderer(out[i], tuning)
    }
}
