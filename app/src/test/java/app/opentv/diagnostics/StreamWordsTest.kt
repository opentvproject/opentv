/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.diagnostics

import android.app.Application
import android.media.AudioFormat
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.audio.AudioSink
import app.opentv.ui.player.pictureWords
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** What the panel with the stream's figures says about the picture and the sound, for a photo that tells all. */
@OptIn(UnstableApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33])
class StreamWordsTest {
    private val dolby = Format.Builder().setSampleMimeType(MimeTypes.AUDIO_AC3).setChannelCount(6).build()

    private fun output(encoding: Int, channels: Int) =
        AudioSink.AudioTrackConfig(encoding, 48_000, channels, /* tunneling= */ false, /* offload= */ false, 0)

    @Test
    fun `sound that goes to the television as it came says so`() {
        val asItCame = output(C.ENCODING_AC3, AudioFormat.CHANNEL_OUT_5POINT1)
        assertThat(StreamWords.sound(dolby, asItCame, decoder = null)).isEqualTo("AC-3 5.1 → AC-3")
        // The decoder of the channel before may still be there.
        assertThat(StreamWords.sound(dolby, asItCame, "c2.android.aac.decoder")).isEqualTo("AC-3 5.1 → AC-3")
    }

    @Test
    fun `sound that is decoded here names what does it`() {
        val stereo = output(C.ENCODING_PCM_16BIT, AudioFormat.CHANNEL_OUT_STEREO)
        assertThat(StreamWords.sound(dolby, stereo, "ffmpeg")).isEqualTo("AC-3 5.1 → PCM 2.0 · ffmpeg")
        val aac = Format.Builder().setSampleMimeType(MimeTypes.AUDIO_AAC).setChannelCount(2).build()
        assertThat(StreamWords.sound(aac, stereo, "c2.android.aac.decoder")).isEqualTo("AAC 2.0 → PCM 2.0 · c2.android.aac.decoder")
    }

    @Test
    fun `nothing is said about sound or a picture that isn't there, and a stranger is called by its own name`() {
        assertThat(StreamWords.sound(null, null, null)).isEmpty()
        assertThat(StreamWords.picture(null)).isEmpty()
        assertThat(StreamWords.sound(dolby, null, null)).isEqualTo("AC-3 5.1")
        assertThat(StreamWords.picture(Format.Builder().setSampleMimeType("video/x-vnd.on2.vp9").build())).isEqualTo("VP9")
    }

    @Test
    fun `the picture is told with its pace, the screen and the decoder`() {
        val stats = LiveStats(
            channelId = 1, host = "", container = "", width = 1920, height = 1080, bitrateBps = 0, receivedBps = 0, linkBps = 0,
            bufferMillis = 0, deliveryPercent = 0, startupMillis = 0, watchedMillis = 0, stallCount = 0, stallMillis = 0, reconnects = 0,
            droppedFrames = 0, backwardJumps = 0, streamGaps = 0, lastError = null, vpn = false, transport = "", grade = HealthGrade.GOOD,
            struggling = false,
            picture = StreamWords.picture(Format.Builder().setSampleMimeType(MimeTypes.VIDEO_MPEG2).build()),
        )
        assertThat(pictureWords(stats, null)).isEqualTo("MPEG-2")
        val playing = stats.copy(pictureDecoder = "c2.maker.mpeg2.decoder", pace = PicturePace.Lately(29.97f, 34, 0))
        assertThat(pictureWords(playing, 59.94f)).isEqualTo("MPEG-2 · 29.97/s · max 34 ms · 59.94 Hz · c2.maker.mpeg2.decoder")
    }
}
