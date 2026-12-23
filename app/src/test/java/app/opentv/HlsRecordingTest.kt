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

    private companion object {
        /** In a list of playlists: the server has nothing at the moment. */
        const val GONE = "gone"
    }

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

        /** Addresses that work from the second time on. */
        val flaky = HashSet<String>()
        var slept = 0L
        var stopAfterSleeps = Int.MAX_VALUE
        private var sleeps = 0

        /** Waits for one that has stopped, and for how many tries. */
        var patience = 0
        override fun waitMillis(tries: Int): Long? = if (patience == 0) super.waitMillis(tries) else 10_000L.takeIf { tries <= patience }
        override val outlastsEnd get() = patience > 0

        fun playlist(url: String, vararg texts: String) {
            playlists[url] = ArrayDeque(texts.map { it.trimIndent() })
        }

        override fun playlist(url: String): HlsFetcher.Fetched {
            val finalUrl = redirects[url] ?: url
            val queue = playlists[finalUrl] ?: throw IOException("HTTP 404")
            val text = if (queue.size > 1) queue.removeFirst() else queue.first()
            if (text == GONE) throw IOException("HTTP 503")
            return HlsFetcher.Fetched(text, finalUrl)
        }

        override fun open(url: String, range: HlsPlaylist.ByteRange?): InputStream {
            opened += url
            if (flaky.remove(url)) throw IOException("Connection reset")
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

    private fun record(server: FakeServer, url: String, after: Long? = null, known: HlsSegmentFeed.Known? = null): String {
        val out = ByteArrayOutputStream()
        capture = HlsCapture(
            server, out, server, after,
            onBreak = { out.write("|".toByteArray()) },
            known = known,
            remux = { _, _ -> error("not a split stream") },
        )
        capture.run(server.playlist(url))
        return out.toString(Charsets.ISO_8859_1.name())
    }

    private lateinit var capture: HlsCapture

    /** A playlist of the segments [from]..[to], and one file for each on [server]. */
    private fun live(server: FakeServer, from: Int, to: Int, last: Boolean = false, extra: Map<Int, String> = emptyMap()): String = buildString {
        append("#EXTM3U\n#EXT-X-TARGETDURATION:4\n#EXT-X-MEDIA-SEQUENCE:$from\n")
        for (n in from..to) {
            extra[n]?.let { append(it).append('\n') }
            append("#EXTINF:4,\ns$n.ts\n")
            server.files["http://host/live/s$n.ts"] = "[$n]".toByteArray()
        }
        if (last) append("#EXT-X-ENDLIST")
    }

    private val channel = "http://host/live/ch.m3u8"

    /** Up to 0.15.8 a recording of a channel in pieces ended with the first break of more than some seconds. */
    @Test
    fun `a channel that comes back is carried on with where it was`() {
        val server = FakeServer()
        server.patience = 6
        server.playlist(channel, live(server, 10, 12), GONE, GONE, GONE, GONE, GONE, live(server, 11, 15), live(server, 13, 16, last = true))
        // Nothing twice, and what was broadcast meanwhile is still there to be had.
        assertThat(record(server, channel)).isEqualTo("[10][11][12][13][14][15][16]")
        assertThat(server.slept).isAtLeast(50_000L)

        // One nobody has booked is given up, as nothing says when that would end.
        val brief = FakeServer()
        brief.playlist(channel, live(brief, 10, 12), GONE, GONE, GONE, GONE, GONE, live(brief, 11, 15))
        assertThat(record(brief, channel)).isEqualTo("[10][11][12]")
    }

    @Test
    fun `a channel marked as over may only be starting again`() {
        val server = FakeServer()
        server.patience = 3
        server.playlist(channel, live(server, 10, 12, last = false), live(server, 11, 13, last = true), live(server, 0, 1), live(server, 0, 3), live(server, 0, 3, last = true))
        assertThat(record(server, channel)).isEqualTo("[10][11][12][13]|[0][1][2][3]")

        // A file is over when it is.
        val file = FakeServer()
        file.patience = 3
        file.playlist(channel, live(file, 0, 4, last = true))
        assertThat(record(file, channel)).isEqualTo("[0][1][2][3][4]")
        assertThat(file.slept).isEqualTo(0)
    }

    @Test
    fun `breaks are told where the broadcaster marks them and where something is missing`() {
        val server = FakeServer()
        val marked = mapOf(12 to "#EXT-X-DISCONTINUITY", 10 to "#EXT-X-DISCONTINUITY-SEQUENCE:4")
        server.playlist(channel, live(server, 10, 12, extra = marked), live(server, 14, 16, last = true))
        server.files.remove("http://host/live/s15.ts")
        assertThat(record(server, channel)).isEqualTo("[10][11]|[12]|[14]|[16]")
    }

    @Test
    fun `another capture carries on after the last`() {
        val server = FakeServer()
        server.playlist(channel, live(server, 10, 15, last = true))
        assertThat(record(server, channel, after = 12)).isEqualTo("[13][14][15]")
        assertThat(capture.lastSequence).isEqualTo(15)
        assertThat(capture.canBeContinued).isTrue()
        // It is still marked as over, and there is nothing new in it.
        assertThat(record(server, channel, after = 15)).isEmpty()
        assertThat(capture.lastSequence).isEqualTo(15)
        // The list doesn't go back that far any more: all that is left of it is wanted.
        server.playlist(channel, live(server, 40, 45), live(server, 40, 45, last = true))
        assertThat(record(server, channel, after = 12)).isEqualTo("|[40][41][42][43][44][45]")
        server.playlist(channel, live(server, 40, 80), live(server, 40, 80, last = true))
        assertThat(record(server, channel, after = 12)).startsWith("|[71][72]")
        // Where the numbers are others altogether, or have started again, it is joined like any other.
        server.playlist(channel, live(server, 5_040, 5_045), live(server, 5_040, 5_045, last = true))
        assertThat(record(server, channel, after = 12)).isEqualTo("|[5043][5044][5045]")
        server.playlist(channel, live(server, 40, 45, last = true))
        assertThat(record(server, channel, after = 900)).isEqualTo("|[40][41][42][43][44][45]")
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
        // Such a file has a beginning, so another can't be put behind it.
        assertThat(capture.canBeContinued).isFalse()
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

        assertThat(record(server, url)).isEqualTo("A|C")

        // Four in a row are, and five are the end of it.
        fun missing(count: Int) = "#EXTM3U\n#EXTINF:2,\na.ts\n" + (1..count).joinToString("") { "#EXTINF:2,\ngone$it.ts\n" } + "#EXTINF:2,\nc.ts\n#EXT-X-ENDLIST"
        server.playlist(url, missing(4))
        assertThat(record(server, url)).isEqualTo("A|C")
        server.playlist(url, missing(5))
        assertThat(record(server, url)).isEqualTo("A")
    }

    /** Up to 0.15.8 any hiccup of the line left a gap of one segment, though it could still be had. */
    @Test
    fun `segment that failed once is there the second time`() {
        val server = FakeServer()
        server.playlist(channel, live(server, 10, 12), live(server, 11, 13), live(server, 11, 14, last = true))
        server.flaky += listOf("http://host/live/s11.ts", "http://host/live/s14.ts")
        assertThat(record(server, channel)).isEqualTo("[10][11][12][13][14]")
    }

    @Test
    fun `segments that have gone from the playlist meanwhile are not waited for one by one`() {
        val server = FakeServer()
        server.playlist(channel, live(server, 10, 15), live(server, 14, 18), live(server, 14, 18, last = true))
        for (n in 10..13) server.files.remove("http://host/live/s$n.ts")
        assertThat(record(server, channel, after = 9)).isEqualTo("|[14][15][16][17][18]")
        assertThat(server.opened.first()).endsWith("s10.ts")
        assertThat(server.opened.none { it.endsWith("s11.ts") || it.endsWith("s12.ts") || it.endsWith("s13.ts") }).isTrue()

        // The channel has been started again, and nothing it had before is there any more.
        val again = FakeServer()
        again.playlist(channel, live(again, 10, 15), live(again, 0, 2), live(again, 0, 3, last = true))
        for (n in 10..15) again.files.remove("http://host/live/s$n.ts")
        assertThat(record(again, channel, after = 9)).isEqualTo("|[0][1][2][3]")
        assertThat(again.opened.map { it.substringAfterLast('/') }).containsExactly("s10.ts", "s0.ts", "s1.ts", "s2.ts", "s3.ts").inOrder()
    }

    @Test
    fun `segments known from elsewhere come first, if they are of the same quality`() {
        val server = FakeServer()
        val master = "http://host/live/all.m3u8"
        server.playlist(channel, live(server, 10, 12, last = true))
        server.playlist(master, "#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=100\nlow.m3u8\n#EXT-X-STREAM-INF:BANDWIDTH=900\nch.m3u8\n")
        val pieces = (8L..10L).map { HlsPlaylist.Segment(it, "http://host/live/s$it.ts") }
        for (n in 8..9) server.files["http://host/live/s$n.ts"] = "[$n]".toByteArray()

        assertThat(record(server, master, after = 7, HlsSegmentFeed.Known(channel, pieces))).isEqualTo("[8][9][10][11][12]")
        assertThat(record(server, master, after = 7, HlsSegmentFeed.Known("http://host/live/low.m3u8", pieces))).isEqualTo("|[10][11][12]")
        // There is only one quality, whatever its address was the last time.
        assertThat(record(server, channel, after = 7, HlsSegmentFeed.Known("http://other/ch.m3u8", pieces))).isEqualTo("[8][9][10][11][12]")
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
