/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.player

import androidx.annotation.OptIn
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.mediacodec.MediaCodecUtil

/** Which kinds of video that television is broadcast in this device can't show. */
@OptIn(UnstableApi::class)
object MissingDecoders {

    /** By the names a media server uses for them. H.264 is left out: every Android device has that. */
    private val BROADCAST = mapOf(
        "mpeg2video" to MimeTypes.VIDEO_MPEG2,
        "hevc" to MimeTypes.VIDEO_H265,
    )

    /** Worked out once, on first use: asking Android what it can decode is slow. */
    val names: Set<String> by lazy {
        BROADCAST.filterValues { mimeType ->
            runCatching { MediaCodecUtil.getDecoderInfos(mimeType, /* secure = */ false, /* tunneling = */ false).isEmpty() }
                .getOrDefault(false)
        }.keys
    }
}
