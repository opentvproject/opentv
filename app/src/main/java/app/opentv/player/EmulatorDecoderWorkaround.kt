/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.player

import androidx.media3.common.MimeTypes
import androidx.media3.exoplayer.mediacodec.MediaCodecInfo
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import java.util.Locale

/**
 * Turns off seamless resolution switching for the Android emulator's video decoders.
 *
 * The emulator's decoders (`c2.goldfish.*`) claim adaptive playback, so ExoPlayer keeps the
 * same decoder when an HLS stream moves to a smaller rendition. They then write the smaller
 * picture into the top-left corner of the old, larger output buffer without reporting the new
 * size or crop, and the compositor scales the whole buffer: the picture shows at a fraction of
 * its tile, with what is left of earlier, larger frames around it. Multiview shows it most,
 * because a tile asks for a smaller rendition than the one it started with.
 *
 * Marked non-adaptive, a resolution change makes ExoPlayer start the decoder afresh at the new
 * size, which the emulator handles correctly. Real devices are left alone: their decoders report
 * the new size and switch without a gap.
 */
internal class EmulatorDecoderWorkaround(
    private val delegate: MediaCodecSelector,
) : MediaCodecSelector {

    override fun getDecoderInfos(
        mimeType: String,
        requiresSecureDecoder: Boolean,
        requiresTunneling: Boolean,
    ): List<MediaCodecInfo> {
        val infos = delegate.getDecoderInfos(mimeType, requiresSecureDecoder, requiresTunneling)
        if (!MimeTypes.isVideo(mimeType)) return infos
        return infos.map { info ->
            if (!info.adaptive || !isEmulatorDecoder(info.name)) {
                info
            } else {
                MediaCodecInfo.newInstance(
                    info.name,
                    info.mimeType,
                    info.codecMimeType,
                    info.capabilities,
                    info.hardwareAccelerated,
                    info.softwareOnly,
                    info.vendor,
                    /* forceDisableAdaptive = */ true,
                    /* forceSecure = */ info.secure,
                )
            }
        }
    }

    companion object {
        /** The emulator's host-backed decoders, named after its virtual board. */
        fun isEmulatorDecoder(name: String): Boolean {
            val lower = name.lowercase(Locale.ROOT)
            return lower.contains("goldfish") || lower.contains("ranchu")
        }
    }
}
