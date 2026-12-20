/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv

import android.app.Application
import android.os.Looper
import androidx.media3.common.C
import androidx.media3.common.DrmInitData
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.exoplayer.analytics.PlayerId
import androidx.media3.exoplayer.drm.DrmSession
import androidx.media3.exoplayer.drm.DrmSessionEventListener
import androidx.media3.exoplayer.drm.DrmSessionManager
import app.opentv.player.ClearKeyAnyScheme
import app.opentv.player.StreamSpec
import com.google.common.truth.Truth.assertThat
import java.util.UUID
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * #116: a video whose manifest names its key only under Widevine and PlayReady, played with the
 * playlist's ClearKey keys. Media3's ClearKey manager only looks for ClearKey or common-scheme
 * data, so the wrapper must add it — and leave formats that already have it alone.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33])
class ClearKeyAnySchemeTest {

    private val kid = UUID.fromString("566c9b55-636a-c5fa-f8f2-f43f0734e34f")
    private val widevine = UUID.fromString("edef8ba9-79d6-4ace-a3c8-27dcd51d21ed")

    /** Remembers what it was asked about, and plays only formats ClearKey can use. */
    private class Recorder : DrmSessionManager {
        var seen: Format? = null
        override fun setPlayer(playbackLooper: Looper, playerId: PlayerId) = Unit
        override fun acquireSession(eventDispatcher: DrmSessionEventListener.EventDispatcher?, format: Format): DrmSession? {
            seen = format
            return null
        }
        override fun getCryptoType(format: Format): Int {
            seen = format
            val init = format.drmInitData ?: return C.CRYPTO_TYPE_NONE
            return if (ClearKeyAnyScheme.usableByClearKey(init)) C.CRYPTO_TYPE_FRAMEWORK else C.CRYPTO_TYPE_UNSUPPORTED
        }
    }

    private fun format(vararg data: DrmInitData.SchemeData) =
        Format.Builder().setSampleMimeType(MimeTypes.VIDEO_H264).setDrmInitData(DrmInitData("cenc", *data)).build()

    @Test
    fun `the playlist's key ids are read back from the ClearKey key set`() {
        val spec = StreamSpec("https://x.invalid/a.mpd", licenseType = "clearkey",
            licenseKey = "566c9b55636ac5faf8f2f43f0734e34f:5bde87e7a9648fa8a64e8241c3114476")
        assertThat(ClearKeyAnyScheme.keyIdsOf(spec.clearKeyJson()!!)).containsExactly(kid)
    }

    @Test
    fun `a Widevine-only manifest becomes playable with ClearKey`() {
        val recorder = Recorder()
        val manager = ClearKeyAnyScheme(recorder, listOf(kid))
        val widevineOnly = format(DrmInitData.SchemeData(widevine, MimeTypes.VIDEO_MP4, byteArrayOf(1, 2, 3)))

        assertThat(recorder.getCryptoType(widevineOnly)).isEqualTo(C.CRYPTO_TYPE_UNSUPPORTED)
        assertThat(manager.getCryptoType(widevineOnly)).isEqualTo(C.CRYPTO_TYPE_FRAMEWORK)
        val init = recorder.seen!!.drmInitData!!
        assertThat((0 until init.schemeDataCount).map { init.get(it).uuid })
            .containsAtLeast(widevine, C.COMMON_PSSH_UUID)
    }

    @Test
    fun `formats that already carry ClearKey data, and clear ones, pass untouched`() {
        val recorder = Recorder()
        val manager = ClearKeyAnyScheme(recorder, listOf(kid))
        val common = format(DrmInitData.SchemeData(C.COMMON_PSSH_UUID, MimeTypes.VIDEO_MP4, byteArrayOf(9)))
        manager.getCryptoType(common)
        assertThat(recorder.seen).isSameInstanceAs(common)

        val clear = Format.Builder().setSampleMimeType(MimeTypes.VIDEO_H264).build()
        assertThat(manager.getCryptoType(clear)).isEqualTo(C.CRYPTO_TYPE_NONE)
        assertThat(recorder.seen).isSameInstanceAs(clear)
    }
}
