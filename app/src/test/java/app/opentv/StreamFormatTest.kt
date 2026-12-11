/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv

import androidx.media3.common.C
import androidx.media3.common.MimeTypes
import androidx.media3.common.ParserException
import androidx.media3.common.PlaybackException
import app.opentv.player.StreamFormat
import app.opentv.player.StreamFormat.Recovery
import com.google.common.truth.Truth.assertThat
import java.io.IOException
import org.junit.Test

class StreamFormatTest {

    @Test
    fun `an m3u8 path or an explicit format parameter declares HLS`() {
        assertThat(StreamFormat.declaredMimeType("http://h/live/1.m3u8")).isEqualTo(MimeTypes.APPLICATION_M3U8)
        assertThat(StreamFormat.declaredMimeType("http://h/live/1.M3U8?token=x")).isEqualTo(MimeTypes.APPLICATION_M3U8)
        assertThat(StreamFormat.declaredMimeType("http://h/get.php?id=1&type=m3u8")).isEqualTo(MimeTypes.APPLICATION_M3U8)
        assertThat(StreamFormat.declaredMimeType("http://h/play?output=hls")).isEqualTo(MimeTypes.APPLICATION_M3U8)
        assertThat(StreamFormat.declaredMimeType("http://h/play?extension=M3U8&x=1")).isEqualTo(MimeTypes.APPLICATION_M3U8)
    }

    @Test
    fun `anything else is left for Media3 to work out`() {
        assertThat(StreamFormat.declaredMimeType("http://h/play?id=1")).isNull()
        assertThat(StreamFormat.declaredMimeType("http://h:4022/udp/239.1.1.1:1234")).isNull()
        assertThat(StreamFormat.declaredMimeType("http://h/live/1.ts")).isNull()
        assertThat(StreamFormat.declaredMimeType("http://h/play?output=ts")).isNull()
        // m3u8 merely appearing in another parameter's value is not a format request.
        assertThat(StreamFormat.declaredMimeType("http://h/play?name=m3u8")).isNull()
        assertThat(StreamFormat.declaredMimeType("http://h/play?redirect=http://x/a.m3u8")).isNull()
        assertThat(StreamFormat.declaredMimeType("http://h/m3u8/stream")).isNull()
    }

    @Test
    fun `an unrecognised stream with a guessed type is retried once as HLS`() {
        assertThat(
            StreamFormat.recoveryFor(PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED, null, null),
        ).isEqualTo(Recovery.RETRY_AS_HLS)
    }

    @Test
    fun `an unrecognised stream whose type was declared is not retried`() {
        assertThat(
            StreamFormat.recoveryFor(
                PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED,
                null,
                MimeTypes.APPLICATION_M3U8,
            ),
        ).isEqualTo(Recovery.GIVE_UP)
    }

    @Test
    fun `the HLS retry failing to parse gives up instead of looping`() {
        val manifest = ParserException.createForMalformedManifest("no #EXTM3U", null)
        assertThat(
            StreamFormat.recoveryFor(
                PlaybackException.ERROR_CODE_PARSING_MANIFEST_MALFORMED,
                manifest,
                MimeTypes.APPLICATION_M3U8,
                isHlsFallback = true,
            ),
        ).isEqualTo(Recovery.GIVE_UP)
    }

    @Test
    fun `network failures still reconnect, even during the HLS retry`() {
        assertThat(
            StreamFormat.recoveryFor(PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED, IOException(), null),
        ).isEqualTo(Recovery.RESTART)
        assertThat(
            StreamFormat.recoveryFor(
                PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS,
                IOException(),
                MimeTypes.APPLICATION_M3U8,
                isHlsFallback = true,
            ),
        ).isEqualTo(Recovery.RESTART)
    }

    @Test
    fun `a malformed but recognised stream keeps the existing reconnect`() {
        assertThat(
            StreamFormat.recoveryFor(PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED, null, null),
        ).isEqualTo(Recovery.RESTART)
    }

    @Test
    fun `parser errors are not retried at the load level`() {
        val parser = ParserException.createForMalformedContainer("bad", null)
        assertThat(StreamFormat.loadRetryDelayMillis(parser, null, 1)).isEqualTo(C.TIME_UNSET)
    }

    @Test
    fun `network blips and overloaded providers back off`() {
        assertThat(StreamFormat.loadRetryDelayMillis(IOException(), null, 1)).isEqualTo(500L)
        assertThat(StreamFormat.loadRetryDelayMillis(IOException(), 503, 3)).isEqualTo(2_000L)
        assertThat(StreamFormat.loadRetryDelayMillis(IOException(), 403, 5)).isEqualTo(8_000L)
        assertThat(StreamFormat.loadRetryDelayMillis(IOException(), null, 6)).isEqualTo(C.TIME_UNSET)
    }

    @Test
    fun `gone streams fail at once and other statuses use the default`() {
        assertThat(StreamFormat.loadRetryDelayMillis(IOException(), 404, 1)).isEqualTo(C.TIME_UNSET)
        assertThat(StreamFormat.loadRetryDelayMillis(IOException(), 401, 1)).isEqualTo(C.TIME_UNSET)
        assertThat(StreamFormat.loadRetryDelayMillis(IOException(), 418, 1)).isNull()
    }
}
