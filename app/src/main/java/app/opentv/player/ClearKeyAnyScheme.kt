/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.player

import android.os.Looper
import android.util.Base64
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.DrmInitData
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.analytics.PlayerId
import androidx.media3.exoplayer.drm.DrmSession
import androidx.media3.exoplayer.drm.DrmSessionEventListener
import androidx.media3.exoplayer.drm.DrmSessionManager
import androidx.media3.extractor.mp4.PsshAtomUtil
import java.nio.ByteBuffer
import java.util.UUID

/**
 * ClearKey for streams that only announce Widevine or PlayReady (#116).
 *
 * Media3 plays ClearKey only when the manifest says so, through a ClearKey entry or the common
 * `default_KID` on its "encrypted" (mp4protection) line. Many services put the key id on their
 * Widevine and PlayReady entries instead (a Kaltura video manifest, for one). The content is the
 * same CENC either way, and Kodi plays it with the playlist's keys; Media3 found nothing it could
 * use and the video never started.
 *
 * When a format has protection data but none ClearKey can use, this hands [delegate] the same
 * format with a common-scheme entry built from the playlist's own key ids added. Formats that
 * already carry ClearKey data, and clear formats, pass through untouched.
 */
@OptIn(UnstableApi::class)
internal class ClearKeyAnyScheme(
    private val delegate: DrmSessionManager,
    private val keyIds: List<UUID>,
) : DrmSessionManager {

    override fun prepare() = delegate.prepare()

    override fun release() = delegate.release()

    override fun setPlayer(playbackLooper: Looper, playerId: PlayerId) = delegate.setPlayer(playbackLooper, playerId)

    override fun preacquireSession(
        eventDispatcher: DrmSessionEventListener.EventDispatcher?,
        format: Format,
    ): DrmSessionManager.DrmSessionReference = delegate.preacquireSession(eventDispatcher, withClearKey(format))

    override fun acquireSession(
        eventDispatcher: DrmSessionEventListener.EventDispatcher?,
        format: Format,
    ): DrmSession? = delegate.acquireSession(eventDispatcher, withClearKey(format))

    override fun getCryptoType(format: Format): Int = delegate.getCryptoType(withClearKey(format))

    private fun withClearKey(format: Format): Format {
        val init = format.drmInitData ?: return format
        if (keyIds.isEmpty() || usableByClearKey(init)) return format
        val common = DrmInitData.SchemeData(
            C.COMMON_PSSH_UUID,
            MimeTypes.VIDEO_MP4,
            PsshAtomUtil.buildPsshAtom(C.COMMON_PSSH_UUID, keyIds.toTypedArray(), null),
        )
        val all = (0 until init.schemeDataCount).map { init.get(it) } + common
        return format.buildUpon().setDrmInitData(DrmInitData(init.schemeType, *all.toTypedArray())).build()
    }

    companion object {
        fun usableByClearKey(init: DrmInitData): Boolean =
            (0 until init.schemeDataCount).any {
                val data = init.get(it)
                data.matches(C.CLEARKEY_UUID) || data.matches(C.COMMON_PSSH_UUID)
            }

        /** The key ids in a W3C ClearKey JSON key set (`"kid":"<base64url>"`), as UUIDs. */
        fun keyIdsOf(json: String): List<UUID> =
            KID.findAll(json).mapNotNull { match ->
                val bytes = runCatching {
                    Base64.decode(match.groupValues[1], Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP)
                }.getOrNull()
                if (bytes == null || bytes.size != 16) return@mapNotNull null
                val buffer = ByteBuffer.wrap(bytes)
                UUID(buffer.long, buffer.long)
            }.distinct().toList()

        private val KID = Regex(""""kid"\s*:\s*"([A-Za-z0-9_\-+/=]+)"""")
    }
}
