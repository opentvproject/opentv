/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.cast

import app.opentv.recording.HlsPlaylist
import app.opentv.testing.FakeHttpServer
import app.opentv.testing.FakeHttpServer.Response
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import java.io.InputStream
import java.net.InetAddress
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.After
import org.junit.Assert.assertThrows
import org.junit.Test

/** What the phone gives a television that has DLNA. */
class DlnaRelayTest {
    private val clip = javaClass.classLoader!!.getResourceAsStream("cast/sample.ts")!!.use { it.readBytes() }.let { it.copyOf(it.size / 188 * 188) }
    private val film = byteArrayOf(0x1A, 0x45, 0xDF.toByte(), 0xA3.toByte()) + ByteArray(5_000) { (it % 251).toByte() }

    /** How many clips come on one connection before that breaks off. */
    @Volatile private var clips = Int.MAX_VALUE

    /**
     * A channel has five clips to begin with. The others come as the television watches, so that the phone
     * never has to drop any that it hasn't had yet, however slow the computer is.
     */
    private val more = Semaphore(0)

    /** How far a channel in pieces has got. */
    private val latest = AtomicInteger(10)

    /** The provider allows no parts of its films to be asked for, and doesn't say so either. */
    @Volatile private var wholeOnly = false

    private val provider = FakeHttpServer { request ->
        when (val path = request.path) {
            "/live.ts" -> Response(headers = mapOf("Content-Type" to "video/mp2t"), stream = { out ->
                for (i in 0 until clips) {
                    if (i >= 5 && !more.tryAcquire(5, TimeUnit.SECONDS)) break
                    out.write(clip)
                    out.flush()
                }
            })
            "/lump.ts" -> Response(headers = mapOf("Content-Type" to "video/mp2t"), stream = { out -> out.write(clip); out.flush(); Thread.sleep(6_000) })
            "/news.m3u8" -> {
                val last = if (more.tryAcquire()) latest.incrementAndGet() else latest.get()
                list("#EXT-X-TARGETDURATION:1\n#EXT-X-MEDIA-SEQUENCE:${last - 4}\n" + (last - 4..last).joinToString("") { "#EXTINF:4.0,\npiece$it.ts\n" })
            }
            "/film.m3u8" -> list("#EXT-X-TARGETDURATION:4\n#EXT-X-MEDIA-SEQUENCE:0\n" + (0..5).joinToString("") { "#EXTINF:4.0,\npiece$it.ts\n" } + "#EXT-X-ENDLIST\n")
            "/best.m3u8" -> list("#EXT-X-STREAM-INF:BANDWIDTH=1000\nlow.m3u8\n#EXT-X-STREAM-INF:BANDWIDTH=9000\nfilm.m3u8\n")
            "/separate.m3u8" -> list("#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"a\",NAME=\"English\",DEFAULT=YES,URI=\"sound.m3u8\"\n#EXT-X-STREAM-INF:BANDWIDTH=1000,AUDIO=\"a\"\nfilm.m3u8\n")
            "/other.m3u8" -> list("#EXT-X-TARGETDURATION:4\n#EXT-X-MAP:URI=\"init.mp4\"\n#EXTINF:4.0,\nfilm.mkv\n#EXT-X-ENDLIST\n")
            "/recording.ts" -> Response(200, clip, mapOf("Content-Type" to "video/mp2t", "Accept-Ranges" to "bytes"))
            "/radio" -> Response(headers = mapOf("Content-Type" to "audio/mpeg"), stream = { out -> repeat(200) { out.write(ByteArray(2_000)); out.flush(); Thread.sleep(50) } })
            "/film.mkv" -> {
                val range = request.headers["range"]
                val type = "Content-Type" to "application/octet-stream"
                if (range == null || wholeOnly) Response(200, film, mapOf(type))
                else {
                    val from = range.removePrefix("bytes=").substringBefore('-').toInt()
                    val to = range.substringAfter('-').toIntOrNull() ?: (film.size - 1)
                    Response(206, film.copyOfRange(from, to + 1), mapOf(type, "Content-Range" to "bytes $from-$to/${film.size}"))
                }
            }
            else -> if (path.startsWith("/piece")) Response(200, clip, mapOf("Content-Type" to "video/mp2t")) else Response(404)
        }
    }

    private fun list(lines: String) = Response(200, "#EXTM3U\n$lines", "application/vnd.apple.mpegurl")

    private val tv = DlnaControls(DlnaControls.Service("t", "u"), null, dlnaTypes(FakeDlnaTv.SINK))
    private val http = OkHttpClient()
    private val relays = ArrayList<CastRelay>()
    private val here = InetAddress.getByName("127.0.0.1")

    @After
    fun tearDown() {
        relays.forEach { it.stop() }
        provider.close()
    }

    private fun relay(path: String, from: Double = 0.0) =
        CastRelay(http, provider.url + path, emptyMap(), "127.0.0.1", here, tv = tv, startSeconds = from).also { relays += it }

    private fun ask(url: String, method: String = "GET", range: String? = null) =
        http.newCall(Request.Builder().url(url).method(method, null).apply { range?.let { header("Range", it) } }.build()).execute()

    private fun InputStream.take(bytes: Int): ByteArray {
        val out = ByteArray(bytes / 188 * 188)
        var n = 0
        more.release(5)
        while (n < out.size) {
            val got = read(out, n, out.size - n)
            assertWithMessage("it ended after $n of $bytes").that(got).isAtLeast(1)
            more.release((n + got) / clip.size - n / clip.size)
            n += got
        }
        return out
    }

    @Test
    fun `a channel is one stream that goes on and on`() {
        val started = relay("/live.ts").start()
        assertThat(started.url).endsWith("/live.ts")
        assertThat(started.contentType).isEqualTo("video/mpeg")
        assertThat(started.endless).isTrue()
        assertThat(started.seekable).isFalse()
        ask(started.url).use { response ->
            assertThat(response.code).isEqualTo(200)
            assertThat(response.header("Content-Type")).isEqualTo("video/mpeg")
            assertThat(response.header("Content-Length")).isNull()
            assertThat(response.header("transferMode.dlna.org")).isEqualTo("Streaming")
            assertThat(response.header("contentFeatures.dlna.org")).startsWith("DLNA.ORG_OP=00;")
            val got = response.body!!.byteStream().take(clip.size * 5)
            assertThat(got[0]).isEqualTo(0x47.toByte())
            // The clip begins anew in it again and again, as a channel does whose encoder is restarted.
            TsReading(got).checkSmooth("a channel")
        }
    }

    @Test
    fun `a channel that comes by the lump is handed on at the pace at which it is watched`() {
        // Fourteen seconds at once, and then nothing for a while.
        val started = relay("/lump.ts").start()
        ask(started.url).use { response ->
            val input = response.body!!.byteStream()
            val part = ByteArray(16 * 1024)
            val began = System.nanoTime()
            var last = began
            var silence = 0L
            var got = 0
            while (last - began < 1_500_000_000) {
                got += input.read(part)
                val now = System.nanoTime()
                silence = maxOf(silence, now - last)
                last = now
            }
            assertWithMessage("the longest silence").that(silence / 1_000_000).isLessThan(1_000)
            // Ten seconds of the fourteen at the most to begin with, and since then as many as have passed.
            assertWithMessage("what it was given").that(got).isIn(com.google.common.collect.Range.open(clip.size / 4, (clip.size * (11 + (last - began) / 1e9) / 14).toInt()))
        }
    }

    @Test
    fun `it is told apart from its beginning without being opened again`() {
        val started = relay("/live.ts").start()
        ask(started.url, "HEAD").use { response ->
            assertThat(response.code).isEqualTo(200)
            assertThat(response.header("Content-Type")).isEqualTo("video/mpeg")
            assertThat(response.header("contentFeatures.dlna.org")).isNotNull()
        }
        assertThat(provider.requests).hasSize(1)
    }

    @Test
    fun `a television that hangs up and asks again has the channel again`() {
        val started = relay("/live.ts").start()
        repeat(3) { ask(started.url).use { TsReading(it.body!!.byteStream().take(clip.size)).checkSmooth("time $it") } }
        assertThat(provider.requests).hasSize(1)
    }

    @Test
    fun `where the channel broke off there is no seam`() {
        clips = 2
        val started = relay("/live.ts").start()
        ask(started.url).use { response ->
            TsReading(response.body!!.byteStream().take(clip.size * 3)).checkSmooth("a channel that breaks off")
        }
        assertThat(provider.requests.size).isAtLeast(2)
    }

    @Test
    fun `a channel in pieces is put together again`() {
        val relay = relay("/news.m3u8")
        val started = relay.start()
        assertThat(started.url).endsWith("/live.ts")
        assertThat(started.contentType).isEqualTo("video/mpeg")
        assertThat(started.endless).isTrue()
        ask(started.url).use { response ->
            TsReading(response.body!!.byteStream().take(clip.size * 5)).checkSmooth("pieces")
        }
        assertThat(relay.comingMillis!!).isGreaterThan(0)
        // Each piece is only fetched once.
        val pieces = provider.requests.map { it.path }.filter { it.startsWith("/piece") }
        assertThat(pieces).containsNoDuplicates()
    }

    @Test
    fun `a film in pieces has an end`() {
        val started = relay("/best.m3u8").start()
        assertThat(started.endless).isFalse()
        assertThat(started.seekable).isFalse()
        assertThat(started.lengthSeconds).isEqualTo(24.0)
        assertThat(started.fromSeconds).isEqualTo(0.0)
        val whole = ask(started.url).use { it.body!!.bytes() }
        TsReading(whole).checkSmooth("a film")
        assertThat(provider.requests.map { it.path }.filter { it.startsWith("/piece") }).containsExactlyElementsIn((0..5).map { "/piece$it.ts" }).inOrder()
        // All six pieces of it, but for the tables that are put in front of every cut.
        assertThat(TsReading(whole).clocks.size).isAtLeast(TsReading(clip).clocks.size * 6 - 6)
    }

    @Test
    fun `a film in pieces is begun where it was left`() {
        val started = relay("/film.m3u8", from = 13.5).start()
        assertThat(started.fromSeconds).isEqualTo(12.0)
        assertThat(started.lengthSeconds).isEqualTo(24.0)
        ask(started.url).use { it.body!!.bytes() }
        assertThat(provider.requests.map { it.path }.filter { it.startsWith("/piece") }).containsExactly("/piece3.ts", "/piece4.ts", "/piece5.ts").inOrder()
    }

    @Test
    fun `what can't be put together is refused before the television is bothered`() {
        assertThrows(HlsPlaylist.Unsupported::class.java) { relay("/separate.m3u8").start() }
        assertThrows(HlsPlaylist.Unsupported::class.java) { relay("/other.m3u8").start() }
    }

    @Test
    fun `a film goes by its name and by the television's own word for it`() {
        val started = relay("/film.mkv").start()
        assertThat(started.url).endsWith("/film.mkv")
        assertThat(started.contentType).isEqualTo("video/x-mkv")
        assertThat(started.endless).isFalse()
        // The provider doesn't say so, but it does give parts.
        assertThat(started.seekable).isTrue()
        val asked = provider.requests.size
        ask(started.url, "HEAD").use { response ->
            assertThat(response.header("Content-Length")).isEqualTo("${film.size}")
            assertThat(response.header("Accept-Ranges")).isEqualTo("bytes")
            assertThat(response.header("contentFeatures.dlna.org")).startsWith("DLNA.ORG_OP=01;")
        }
        assertThat(provider.requests.size).isEqualTo(asked)
        ask(started.url, range = "bytes=100-199").use { response ->
            assertThat(response.code).isEqualTo(206)
            assertThat(response.header("Content-Type")).isEqualTo("video/x-mkv")
            assertThat(response.header("Content-Range")).isEqualTo("bytes 100-199/${film.size}")
            assertThat(response.body!!.bytes()).isEqualTo(film.copyOfRange(100, 200))
        }
        ask(started.url).use { assertThat(it.body!!.bytes()).isEqualTo(film) }
    }

    @Test
    fun `nobody is told that a film can be moved about in when it can't`() {
        wholeOnly = true
        val started = relay("/film.mkv").start()
        assertThat(started.seekable).isFalse()
        ask(started.url, "HEAD").use { assertThat(it.header("contentFeatures.dlna.org")).startsWith("DLNA.ORG_OP=00;") }
    }

    @Test
    fun `a recording is played as the file that it is`() {
        val started = relay("/recording.ts").start()
        assertThat(started.url).endsWith("/film.ts")
        assertThat(started.contentType).isEqualTo("video/mpeg")
        assertThat(started.seekable).isTrue()
        assertThat(started.endless).isFalse()
        ask(started.url).use { assertThat(it.body!!.bytes()).isEqualTo(clip) }
    }

    @Test
    fun `a radio station is passed on as it is`() {
        val started = relay("/radio").start()
        assertThat(started.contentType).isEqualTo("audio/mpeg")
        assertThat(started.url).endsWith("/film.mp3")
        assertThat(started.endless).isTrue()
        ask(started.url).use { assertThat(it.body!!.byteStream().read(ByteArray(2_000))).isAtLeast(1) }
    }

    @Test
    fun `stopping hangs up on a television that isn't reading`() {
        val relay = relay("/live.ts")
        val started = relay.start()
        val response = ask(started.url)
        more.release(10)
        Thread.sleep(300)
        relay.stop()
        // What is on its way still comes, and then there is an end.
        val end = System.currentTimeMillis() + 5_000
        val input = response.body!!.byteStream()
        val part = ByteArray(64 * 1024)
        while (runCatching { input.read(part) }.getOrDefault(-1) >= 0) assertThat(System.currentTimeMillis()).isLessThan(end)
        response.close()
    }

    @Test
    fun `nobody without the address gets anything`() {
        val started = relay("/live.ts").start()
        val token = started.url.substringAfter("//").substringAfter('/').substringBefore('/')
        assertThat(token.length).isAtLeast(16)
        ask(started.url.replace(token, "0".repeat(token.length))).use { assertThat(it.code).isEqualTo(404) }
    }
}
