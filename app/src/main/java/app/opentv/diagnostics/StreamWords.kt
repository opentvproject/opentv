/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.diagnostics

import android.media.AudioFormat
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.audio.AudioSink

/**
 * A stream's picture and sound in the words on the box of a television: "MPEG-2", "AC-3 5.1". The same in every
 * language, for the panel with the stream's figures.
 */
@OptIn(UnstableApi::class)
internal object StreamWords {

    /** "MPEG-2", or nothing without a picture. */
    fun picture(format: Format?): String = name(format?.sampleMimeType).orEmpty()

    /**
     * "AC-3 5.1 → AC-3" for sound that goes to the television as it came, and "AC-3 5.1 → PCM 2.0 · ffmpeg" for
     * sound that is decoded here, with the name of what does it.
     */
    fun sound(format: Format?, output: AudioSink.AudioTrackConfig?, decoder: String?): String {
        val came = name(format?.sampleMimeType) ?: return ""
        val into = output?.let {
            if (it.encoding in PCM) "PCM " + layout(Integer.bitCount(it.channelConfig)) else encoded(it.encoding)
        }
        return buildString {
            append(came)
            format?.channelCount?.takeIf { it > 0 }?.let { append(' ').append(layout(it)) }
            if (into != null) append(" → ").append(into)
            if (decoder != null && output != null && output.encoding in PCM) append(" · ").append(decoder)
        }
    }

    private fun name(mimeType: String?): String? = when (mimeType) {
        null -> null
        MimeTypes.VIDEO_H264 -> "H.264"
        MimeTypes.VIDEO_H265 -> "H.265"
        MimeTypes.VIDEO_MPEG2 -> "MPEG-2"
        MimeTypes.AUDIO_AAC -> "AAC"
        MimeTypes.AUDIO_MPEG_L1, MimeTypes.AUDIO_MPEG_L2 -> "MP2"
        MimeTypes.AUDIO_MPEG -> "MP3"
        MimeTypes.AUDIO_AC3 -> "AC-3"
        MimeTypes.AUDIO_E_AC3, MimeTypes.AUDIO_E_AC3_JOC -> "E-AC-3"
        MimeTypes.AUDIO_AC4 -> "AC-4"
        else -> mimeType.substringAfter('/').removePrefix("x-vnd.on2.").removePrefix("vnd.").uppercase()
    }

    private fun encoded(encoding: Int): String = when (encoding) {
        C.ENCODING_AC3 -> "AC-3"
        C.ENCODING_E_AC3, C.ENCODING_E_AC3_JOC -> "E-AC-3"
        C.ENCODING_AC4 -> "AC-4"
        C.ENCODING_AAC_LC, C.ENCODING_AAC_HE_V1, C.ENCODING_AAC_HE_V2 -> "AAC"
        C.ENCODING_DTS, C.ENCODING_DTS_HD -> "DTS"
        C.ENCODING_DOLBY_TRUEHD -> "TRUE-HD"
        else -> "#$encoding"
    }

    /** Six channels are written "5.1": the last one is for the low sounds only. */
    private fun layout(channels: Int): String = if (channels >= 6) "${channels - 1}.1" else "$channels.0"

    private val PCM = setOf(
        AudioFormat.ENCODING_PCM_16BIT, AudioFormat.ENCODING_PCM_8BIT, AudioFormat.ENCODING_PCM_FLOAT,
        C.ENCODING_PCM_24BIT, C.ENCODING_PCM_32BIT, C.ENCODING_PCM_16BIT_BIG_ENDIAN,
    )
}
