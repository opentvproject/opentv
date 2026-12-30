/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.player

import android.content.Context
import android.os.Handler
import androidx.annotation.OptIn
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.mediacodec.MediaCodecAdapter
import androidx.media3.exoplayer.mediacodec.MediaCodecInfo
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.video.MediaCodecVideoRenderer
import androidx.media3.exoplayer.video.VideoRendererEventListener
import app.opentv.core.ChannelDecoder
import app.opentv.core.DecoderPreference
import app.opentv.diagnostics.PicturePace
import java.util.Locale

/**
 * Which of the device's decoders are to be tried, and in which order.
 *
 * Some Android TV boxes ship a hardware decoder that mangles a particular codec: the
 * picture stutters, or turns green, and the app gets blamed for it. The software decoder is
 * slower but correct on those boxes, so a viewer can have it go first, for everything or for one
 * channel. The other kind stays in the list behind it, because ExoPlayer tries the decoders in the
 * order it is given and falls back when the first refuses to start.
 *
 * A secure or tunnelled stream has to use the platform's own decoder, so the order is left
 * alone for those.
 */
@OptIn(UnstableApi::class)
internal class DecoderOrder(
    private val everywhere: DecoderPreference,
    private val device: MediaCodecSelector = MediaCodecSelector.DEFAULT,
) : MediaCodecSelector {

    /**
     * What the viewer wants for the picture of the channel that is on, whatever the settings say. Set before
     * a stream is opened, and read on the playback thread as its decoder starts.
     */
    @Volatile
    var forChannel: ChannelDecoder? = null

    @Volatile
    var forAudio: ChannelDecoder? = null

    /** Somebody has said which decoder they want, so the next one is tried if that refuses to start. */
    val fallsBack: Boolean get() = forChannel != null || everywhere == DecoderPreference.SOFTWARE_FIRST
    val audioFallsBack: Boolean get() = forAudio != null || everywhere == DecoderPreference.SOFTWARE_FIRST

    override fun getDecoderInfos(
        mimeType: String,
        requiresSecureDecoder: Boolean,
        requiresTunneling: Boolean,
    ): List<MediaCodecInfo> {
        // The platform's own query, so the filtering it does — what the box actually has,
        // what the stream needs — is not re-implemented here.
        val all = device.getDecoderInfos(mimeType, requiresSecureDecoder, requiresTunneling)
        if (requiresSecureDecoder || requiresTunneling) return all
        val override = when {
            MimeTypes.isVideo(mimeType) -> forChannel
            MimeTypes.isAudio(mimeType) -> forAudio
            else -> null
        }
        val softwareFirst = when (override) {
            ChannelDecoder.SOFTWARE -> true
            ChannelDecoder.HARDWARE -> false
            null -> if (everywhere == DecoderPreference.SOFTWARE_FIRST) true else return all
        }
        val (software, hardware) = all.partition(::isSoftware)
        return if (softwareFirst) software + hardware else hardware + software
    }

    /**
     * Whether a codec is the software one.
     *
     * The platform's software decoders are named after the AOSP project that wrote them
     * (`c2.android.*`, `OMX.google.*`); the hardware ones carry the chipmaker's name. There
     * is no API for "is this decoder in software" — this is the naming convention every
     * Android box follows, and it is only ever used to *reorder* a list, so a wrong guess
     * costs nothing but the preference not taking effect.
     */
    private fun isSoftware(info: MediaCodecInfo): Boolean {
        val name = info.name.lowercase(Locale.ROOT)
        return name.contains("google") || name.contains("c2.android") || name.contains("omx.google")
    }
}

/**
 * Media3's own, with two differences. It asks each time a decoder starts whether the others may be tried as well:
 * Media3 wants to know once and for all, while here that depends on the channel. And it gives every picture a
 * refresh of the screen to itself, see [PictureSpacing]. [pace] hears when each of them is shown.
 */
@OptIn(UnstableApi::class)
internal open class OrderedVideoRenderer(
    context: Context,
    adapters: MediaCodecAdapter.Factory,
    selector: MediaCodecSelector,
    handler: Handler,
    listener: VideoRendererEventListener,
    joiningTimeMillis: Long,
    private val order: DecoderOrder,
    private val pace: PicturePace? = null,
) : MediaCodecVideoRenderer(
    Builder(context)
        .setCodecAdapterFactory(adapters)
        .setMediaCodecSelector(selector)
        .setAllowedJoiningTimeMs(joiningTimeMillis)
        .setEnableDecoderFallback(true)
        .setEventHandler(handler)
        .setEventListener(listener)
        .setMaxDroppedFramesToNotify(DefaultRenderersFactory.MAX_DROPPED_VIDEO_FRAME_COUNT_TO_NOTIFY),
) {
    override fun getDecoderInfos(selector: MediaCodecSelector, format: Format, requiresSecureDecoder: Boolean): List<MediaCodecInfo> =
        super.getDecoderInfos(selector, format, requiresSecureDecoder).let { if (order.fallsBack) it else it.take(1) }

    private val spacing = PictureSpacing()
    private val screen = ScreenRefresh(context)

    /** Whether two pictures share a refresh is for [spacing] to decide. */
    override fun shouldSkipBuffersWithIdenticalReleaseTime(): Boolean = false

    override fun onPositionReset(positionUs: Long, joining: Boolean, sampleStreamIsResetToKeyFrame: Boolean) {
        spacing.startAfresh()
        super.onPositionReset(positionUs, joining, sampleStreamIsResetToKeyFrame)
    }

    override fun renderOutputBufferV21(codec: MediaCodecAdapter, index: Int, presentationTimeUs: Long, releaseTimeNs: Long) {
        val at = spacing.place(releaseTimeNs, screen.nanos()) ?: return skipOutputBuffer(codec, index, presentationTimeUs)
        pace?.shown(at)
        super.renderOutputBufferV21(codec, index, presentationTimeUs, at)
    }
}
