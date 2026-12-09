/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.recording

import com.google.common.truth.Truth.assertThat
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

class HlsRecordingTest {

    // ---- Playlists -----------------------------------------------------------------------------

    @Test
    fun `tells a playlist from video`() {
        assertThat(HlsPlaylist.looksLikePlaylist("#EXTM3U\n#EXT-X".toByteArray())).isTrue()
        assertThat(HlsPlaylist.looksLikePlaylist("﻿\n#EXTM3U\n".toByteArray())).isTrue()
        assertThat(HlsPlaylist.looksLikePlaylist(byteArrayOf(0x47, 0x40, 0x00, 0x10, 0, 0, 0, 0))).isFalse()
        assertThat(HlsPlaylist.looksLikePlaylist("#EXT".toByteArray())).isFalse()
    }

    @Test
    fun `master playlist picks the best quality and finds its separate sound`() {
        val master = HlsPlaylist.parse(
            """
            #EXTM3U
            #EXT-X-STREAM-INF:BANDWIDTH=2147200,CODECS="avc1.4d401f,mp4a.40.2",RESOLUTION=640x360,AUDIO="program_audio"
            master360.m3u8
            #EXT-X-I-FRAME-STREAM-INF:BANDWIDTH=1003200,URI="master360_I-Frame.m3u8"
            #EXT-X-STREAM-INF:BANDWIDTH=8500800,CODECS="avc1.64002a,mp4a.40.2",RESOLUTION=1920x1080,AUDIO="program_audio"
            master1080.m3u8
            #EXT-X-MEDIA:TYPE=AUDIO,LANGUAGE="de",NAME="Klare Sprache",DEFAULT=NO,GROUP-ID="program_audio",URI="audio2.m3u8"
            #EXT-X-MEDIA:TYPE=AUDIO,LANGUAGE="de",NAME="Deutsch, Stereo",DEFAULT=YES,GROUP-ID="program_audio",URI="audio1.m3u8"
            #EXT-X-MEDIA:TYPE=SUBTITLES,NAME="Deutsch",GROUP-ID="subs",URI="subs.m3u8"
            """.trimIndent(),
            "https://cdn.example/live/int/master.m3u8",
        ) as HlsPlaylist.Master

        assertThat(master.variants).hasSize(2)
        val best = master.bestVariant()!!
        assertThat(best.url).isEqualTo("https://cdn.example/live/int/master1080.m3u8")
        assertThat(best.audioUrl).isEqualTo("https://cdn.example/live/int/audio1.m3u8")
    }

    @Test
    fun `sound carried with the picture has no playlist of its own`() {
        val master = HlsPlaylist.parse(
            """
            #EXTM3U
            #EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="a",NAME="Main",DEFAULT=YES
            #EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="a",NAME="Commentary",DEFAULT=NO,URI="commentary.m3u8"
            #EXT-X-STREAM-INF:BANDWIDTH=3000000,AUDIO="a"
            /abs/video.m3u8?token=1
            """.trimIndent(),
            "http://host/path/master.m3u8",
        ) as HlsPlaylist.Master

        val only = master.variants.single()
        assertThat(only.url).isEqualTo("http://host/abs/video.m3u8?token=1")
        assertThat(only.audioUrl).isNull()
    }

    @Test
    fun `media playlist numbers its segments and carries init section, ranges and key`() {
        val media = HlsPlaylist.parse(
            """
            #EXTM3U
            #EXT-X-TARGETDURATION:6
            #EXT-X-MEDIA-SEQUENCE:100
            #EXT-X-MAP:URI="init.mp4"
            #EXTINF:6.0,
            seg100.m4s
            #EXT-X-KEY:METHOD=AES-128,URI="https://keys.example/k",IV=0x000102030405060708090A0B0C0D0E0F
            #EXTINF:6.0,
            #EXT-X-BYTERANGE:1000@200
            all.m4s
            #EXTINF:6.0,
            #EXT-X-BYTERANGE:500
            all.m4s
            #EXT-X-KEY:METHOD=NONE
            #EXTINF:6.0,
            seg103.m4s
            """.trimIndent(),
            "https://cdn.example/a/b/video.m3u8",
        ) as HlsPlaylist.Media

        assertThat(media.targetDurationSeconds).isEqualTo(6)
        assertThat(media.ended).isFalse()
        assertThat(media.segments.map { it.sequence }).containsExactly(100L, 101L, 102L, 103L).inOrder()
        assertThat(media.segments[0].url).isEqualTo("https://cdn.example/a/b/seg100.m4s")
        assertThat(media.segments[0].init).isEqualTo(HlsPlaylist.Init("https://cdn.example/a/b/init.mp4"))
        assertThat(media.segments[0].key).isNull()
        assertThat(media.segments[1].range).isEqualTo(HlsPlaylist.ByteRange(200, 1000))
        assertThat(media.segments[1].range!!.header).isEqualTo("bytes=200-1199")
        assertThat(media.segments[1].key!!.url).isEqualTo("https://keys.example/k")
        assertThat(media.segments[1].key!!.iv!!.toList()).isEqualTo((0..15).map { it.toByte() })
        // A range without an offset carries on where the last one stopped.
        assertThat(media.segments[2].range).isEqualTo(HlsPlaylist.ByteRange(1200, 500))
        assertThat(media.segments[3].key).isNull()
        assertThat(media.segments[3].range).isNull()
    }

    @Test
    fun `a stream locked with DRM is refused rather than recorded as noise`() {
        assertThrows(HlsPlaylist.Unsupported::class.java) {
            HlsPlaylist.parse(
                "#EXTM3U\n#EXT-X-KEY:METHOD=SAMPLE-AES,URI=\"skd://x\"\n#EXTINF:4,\na.ts\n",
                "http://host/v.m3u8",
            )
        }
    }

    // ---- Capture -------------------------------------------------------------------------------

    /** A pretend server: each playlist address answers with its scripted texts in turn, then repeats the last. */
    private class FakeServer : HlsFetcher, HlsControl {
        val playlists = HashMap<String, ArrayDeque<String>>()
        val files = HashMap<String, ByteArray>()
        val redirects = HashMap<String, String>()
        val opened = ArrayList<String>()
        var slept = 0L
        var stopAfterSleeps = Int.MAX_VALUE
        private var sleeps = 0

        fun playlist(url: String, vararg texts: String) {
            playlists[url] = ArrayDeque(texts.map { it.trimIndent() })
        }

        override fun playlist(url: String): HlsFetcher.Fetched {
            val finalUrl = redirects[url] ?: url
            val queue = playlists[finalUrl] ?: throw IOException("HTTP 404")
            val text = if (queue.size > 1) queue.removeFirst() else queue.first()
            return HlsFetcher.Fetched(text, finalUrl)
        }

        override fun open(url: String, range: HlsPlaylist.ByteRange?): InputStream {
            opened += url
            val bytes = files[url] ?: throw IOException("HTTP 404")
            val slice = range?.let { bytes.copyOfRange(it.offset.toInt(), (it.offset + it.length).toInt()) } ?: bytes
            return ByteArrayInputStream(slice)
        }

        override fun shouldStop() = sleeps >= stopAfterSleeps

        override fun sleep(millis: Long) {
            slept += millis
            sleeps++
        }
    }

    private fun record(server: FakeServer, url: String): String {
        val out = ByteArrayOutputStream()
        HlsCapture(server, out, server, remux = { _, _ -> error("not a split stream") }).run(server.playlist(url))
        return out.toString(Charsets.ISO_8859_1.name())
    }

    @Test
    fun `live stream is joined near the edge and each new segment is saved once`() {
        val server = FakeServer()
        val url = "http://host/live/ch.m3u8"
        server.playlist(
            url,
            """
            #EXTM3U
            #EXT-X-TARGETDURATION:4
            #EXT-X-MEDIA-SEQUENCE:10
            #EXTINF:4,
            s10.ts
            #EXTINF:4,
            s11.ts
            #EXTINF:4,
            s12.ts
            #EXTINF:4,
            s13.ts
            #EXTINF:4,
            s14.ts
            """,
            // Unchanged on the next look, then two segments on.
            """
            #EXTM3U
            #EXT-X-TARGETDURATION:4
            #EXT-X-MEDIA-SEQUENCE:10
            #EXTINF:4,
            s10.ts
            #EXTINF:4,
            s11.ts
            #EXTINF:4,
            s12.ts
            #EXTINF:4,
            s13.ts
            #EXTINF:4,
            s14.ts
            """,
            """
            #EXTM3U
            #EXT-X-TARGETDURATION:4
            #EXT-X-MEDIA-SEQUENCE:13
            #EXTINF:4,
            s13.ts
            #EXTINF:4,
            s14.ts
            #EXTINF:4,
            s15.ts
            #EXTINF:4,
            s16.ts
            #EXT-X-ENDLIST
            """,
        )
        for (n in 10..16) server.files["http://host/live/s$n.ts"] = "[$n]".toByteArray()

        assertThat(record(server, url)).isEqualTo("[12][13][14][15][16]")
        // Waited once, half the target duration, for the playlist to move on.
        assertThat(server.slept).isEqualTo(2_000L)
    }

    @Test
    fun `master playlist is followed to its best variant, after a redirect`() {
        val server = FakeServer()
        server.redirects["http://panel/live/u/p/1.m3u8"] = "https://cdn.example/de/master.m3u8"
        server.playlist(
            "https://cdn.example/de/master.m3u8",
            """
            #EXTM3U
            #EXT-X-STREAM-INF:BANDWIDTH=1000
            low/index.m3u8
            #EXT-X-STREAM-INF:BANDWIDTH=5000
            high/index.m3u8
            """,
        )
        server.playlist(
            "https://cdn.example/de/high/index.m3u8",
            """
            #EXTM3U
            #EXT-X-TARGETDURATION:6
            #EXT-X-MAP:URI="init.mp4"
            #EXTINF:6,
            a.m4s
            #EXTINF:6,
            b.m4s
            #EXT-X-ENDLIST
            """,
        )
        server.files["https://cdn.example/de/high/init.mp4"] = "<init>".toByteArray()
        server.files["https://cdn.example/de/high/a.m4s"] = "A".toByteArray()
        server.files["https://cdn.example/de/high/b.m4s"] = "B".toByteArray()

        // A finished playlist is taken from the top, and the init section is written once.
        assertThat(record(server, "http://panel/live/u/p/1.m3u8")).isEqualTo("<init>AB")
    }

    @Test
    fun `separate sound is handed to the remuxer with both playlists`() {
        val server = FakeServer()
        server.playlist(
            "http://host/master.m3u8",
            """
            #EXTM3U
            #EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="a",DEFAULT=YES,URI="audio.m3u8"
            #EXT-X-STREAM-INF:BANDWIDTH=5000,AUDIO="a"
            video.m3u8
            """,
        )
        val ended = "#EXTM3U\n#EXT-X-MEDIA-SEQUENCE:7\n#EXTINF:2,\nx.ts\n#EXT-X-ENDLIST"
        server.playlist("http://host/video.m3u8", ended)
        server.playlist("http://host/audio.m3u8", ended.replace("x.ts", "x.aac"))
        server.files["http://host/x.ts"] = "V".toByteArray()
        server.files["http://host/x.aac"] = "A".toByteArray()

        var joined = ""
        HlsCapture(
            server, ByteArrayOutputStream(), server,
            remux = { video, audio ->
                joined = String(video.nextLoaded()!!.bytes) + String(audio.nextLoaded()!!.bytes)
                assertThat(video.startSequence).isEqualTo(7)
            },
        ).run(server.playlist("http://host/master.m3u8"))
        assertThat(joined).isEqualTo("VA")
    }

    @Test
    fun `segment that will not download is skipped, not fatal`() {
        val server = FakeServer()
        val url = "http://host/v.m3u8"
        server.playlist(url, "#EXTM3U\n#EXTINF:2,\na.ts\n#EXTINF:2,\nmissing.ts\n#EXTINF:2,\nc.ts\n#EXT-X-ENDLIST")
        server.files["http://host/a.ts"] = "A".toByteArray()
        server.files["http://host/c.ts"] = "C".toByteArray()

        assertThat(record(server, url)).isEqualTo("AC")
    }

    @Test
    fun `AES-128 segments are decrypted, with the sequence number as the default IV`() {
        val key = ByteArray(16) { (it * 3).toByte() }
        fun encrypt(plain: String, iv: ByteArray): ByteArray =
            Cipher.getInstance("AES/CBC/PKCS5Padding").run {
                init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
                doFinal(plain.toByteArray())
            }

        val server = FakeServer()
        val url = "http://host/v.m3u8"
        server.playlist(
            url,
            """
            #EXTM3U
            #EXT-X-MEDIA-SEQUENCE:258
            #EXT-X-KEY:METHOD=AES-128,URI="key.bin"
            #EXTINF:2,
            a.ts
            #EXT-X-KEY:METHOD=AES-128,URI="key.bin",IV=0x0102030405060708090a0b0c0d0e0f10
            #EXTINF:2,
            b.ts
            #EXT-X-ENDLIST
            """,
        )
        server.files["http://host/key.bin"] = key
        server.files["http://host/a.ts"] = encrypt("first segment", ByteArray(16).also { it[14] = 1; it[15] = 2 })
        server.files["http://host/b.ts"] = encrypt("second", ByteArray(16) { (it + 1).toByte() })

        assertThat(record(server, url)).isEqualTo("first segmentsecond")
        assertThat(server.opened.count { it.endsWith("key.bin") }).isEqualTo(1)
    }

    @Test
    fun `stopping the recording ends the capture`() {
        val server = FakeServer()
        val url = "http://host/v.m3u8"
        server.playlist(url, "#EXTM3U\n#EXT-X-TARGETDURATION:2\n#EXTINF:2,\na.ts")
        server.files["http://host/a.ts"] = "A".toByteArray()
        server.stopAfterSleeps = 3

        assertThat(record(server, url)).isEqualTo("A")
    }

    @Test
    fun `playlist that stops moving ends the capture instead of waiting for ever`() {
        val server = FakeServer()
        val url = "http://host/v.m3u8"
        server.playlist(url, "#EXTM3U\n#EXT-X-TARGETDURATION:2\n#EXTINF:2,\na.ts")
        server.files["http://host/a.ts"] = "A".toByteArray()

        assertThat(record(server, url)).isEqualTo("A")
        assertThat(server.slept).isAtLeast(15_000L)
    }
}
