/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.player.timeshift

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import app.opentv.recording.HlsPlaylist
import app.opentv.recording.HlsSegmentFeed
import app.opentv.testing.FakeHttpServer
import com.google.common.truth.Truth.assertThat
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList

/** The buffer behind "Pause live TV", with a provider that breaks off. Up to 0.15.8 the picture then stood still for good. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33])
class LocalTimeshiftBufferTest {

    private var answer: (n: Int, FakeHttpServer.Request) -> FakeHttpServer.Response = { _, _ -> FakeHttpServer.Response(503) }
    private var asked = 0
    private val server = FakeHttpServer { request -> answer(++asked, request) }
    private var buffer: LocalTimeshiftBuffer? = null

    @After
    fun tearDown() {
        buffer?.stop()
        server.close()
    }

    /** [seconds] of a channel, enough of it to be taken for one that works. Its clock starts at zero with every connection. */
    private fun video(seconds: Int, from: Int = 0): ByteArray {
        val out = ByteArrayOutputStream()
        fun packet(pcrMillis: Long?) {
            val p = ByteArray(TsChunker.PACKET) { 0xff.toByte() }
            p[0] = 0x47
            p[1] = if (pcrMillis != null) 0x41 else 0x01
            p[2] = 0
            p[3] = 0x10
            if (pcrMillis != null) {
                val base = pcrMillis * 90
                p[3] = 0x30
                p[4] = 7
                p[5] = 0x50
                for (i in 0..3) p[6 + i] = (base shr (25 - 8 * i)).toByte()
                p[10] = ((base and 1) shl 7).toByte()
            }
            out.write(p)
        }
        for (ms in 0L until seconds * 1_000L step 500) {
            packet(from * 1_000L + ms)
            repeat(400) { packet(null) }
        }
        return out.toByteArray()
    }

    private fun ts(seconds: Int) = FakeHttpServer.Response(200, video(seconds), mapOf("Content-Type" to "video/mp2t"))

    private fun start(
        url: String?, pausedAt: LocalTimeshiftBuffer.Place? = null, holds: Long = 600_000, ask: (suspend (failed: Boolean) -> String?)? = null,
    ): LocalTimeshiftBuffer =
        LocalTimeshiftBuffer(ApplicationProvider.getApplicationContext<Context>(), OkHttpClient(), url, "test", holds, ask, pausedAt)
            .also { buffer = it; it.start() }

    /** The pieces [from] to [to] of a channel, four seconds each. */
    private fun list(from: Int, to: Int) = FakeHttpServer.Response(
        200,
        "#EXTM3U\n#EXT-X-TARGETDURATION:1\n#EXT-X-MEDIA-SEQUENCE:$from\n" + (from..to).joinToString("") { "#EXTINF:4,\np$it.ts\n" },
        "application/vnd.apple.mpegurl",
    )

    private fun piece(request: FakeHttpServer.Request): FakeHttpServer.Response {
        val number = request.path.substringAfterLast("/p").removeSuffix(".ts").toInt()
        return FakeHttpServer.Response(200, video(seconds = 4, from = number * 4))
    }

    private fun fetched() = server.requests.map { it.path.substringAfterLast('/') }.filter { it.startsWith("p") }

    private fun LocalTimeshiftBuffer.playlistOnce(what: String, there: (String) -> Boolean): String {
        val until = System.nanoTime() + 20_000_000_000
        while (System.nanoTime() < until) {
            val text = runCatching { playlistFile.readText() }.getOrDefault("")
            if (there(text)) return text
            Thread.sleep(20)
        }
        error("Never: $what. Last: ${runCatching { playlistFile.readText() }}")
    }

    private fun durations(playlist: String) = Regex("(#EXT-X-DISCONTINUITY\n)?#EXTINF:([\\d.]+)").findAll(playlist)
        .map { (if (it.groupValues[1].isEmpty()) "" else "|") + it.groupValues[2] }.toList()

    @Test
    fun `a channel that breaks off goes on behind a mark`() {
        answer = { n, _ -> if (n <= 2) ts(seconds = 10) else FakeHttpServer.Response(503) }
        val playlist = start("${server.url}/live/7.ts").playlistOnce("two legs") { "DISCONTINUITY" in it && durations(it).size == 6 }
        assertThat(durations(playlist)).containsExactly("4.000", "4.000", "1.500", "|4.000", "4.000", "1.500").inOrder()
        // Waiting, and what there is can be watched meanwhile.
        assertThat(playlist).doesNotContain("ENDLIST")
        assertThat(buffer!!.failed.value).isFalse()
        // Every piece that is listed is there, in whole packets.
        val dir: File = buffer!!.playlistFile.parentFile!!
        val pieces = playlist.lines().filter { it.endsWith(".ts") }.map { File(dir, it) }
        assertThat(pieces.sumOf { it.length() }).isEqualTo(2L * video(10).size)
    }

    @Test
    fun `a channel whose links are good for one connection gets a new one each time`() {
        var links = 0
        answer = { n, _ -> if (n <= 3) ts(seconds = 6) else FakeHttpServer.Response(503) }
        start(null) { "${server.url}/live/7.ts?play=${++links}" }
            .playlistOnce("three legs") { it.split("DISCONTINUITY\n").size == 3 }
        assertThat(server.requests.take(3).map { it.query["play"] }).containsExactly("1", "2", "3").inOrder()
    }

    /** One that is asked for its address looks for another server only if the last had nothing. */
    @Test
    fun `it says whether the connection before has brought anything`() {
        val told = CopyOnWriteArrayList<Boolean>()
        answer = { n, _ -> if (n == 3) FakeHttpServer.Response(503) else ts(seconds = 6) }
        start(null) { failed -> "${server.url}/live/7.ts".also { told += failed } }
            .playlistOnce("three legs") { it.split("DISCONTINUITY\n").size == 3 }
        assertThat(told.take(4)).containsExactly(false, false, false, true).inOrder()
    }

    @Test
    fun `an error or a web page in its place is waited out and not taken for the channel`() {
        answer = { n, _ ->
            when (n) {
                2 -> FakeHttpServer.Response(503)
                3 -> FakeHttpServer.Response(200, "<html>" + "Back soon. ".repeat(100_000), "text/html; charset=utf-8")
                1, 4 -> ts(seconds = 6)
                else -> FakeHttpServer.Response(503)
            }
        }
        val playlist = start("${server.url}/live/7.ts").playlistOnce("the channel is back") { "DISCONTINUITY" in it }
        assertThat(durations(playlist).take(3)).containsExactly("4.000", "1.500", "|4.000").inOrder()
    }

    @Test
    fun `a channel in pieces goes on where it was`() {
        var playlists = 0
        answer = { _, request ->
            when {
                request.path.endsWith(".ts") -> piece(request)
                else -> when (++playlists) {
                    1 -> list(1, 3)
                    2, 3 -> FakeHttpServer.Response(503)
                    else -> list(3, 5)
                }
            }
        }
        // Each piece is known to be whole when the next begins.
        val playlist = start("${server.url}/live/7.m3u8").playlistOnce("all but the last") { durations(it).size == 4 }
        assertThat(playlist).doesNotContain("DISCONTINUITY")
        assertThat(fetched()).containsExactly("p1.ts", "p2.ts", "p3.ts", "p4.ts", "p5.ts").inOrder()
    }

    /** Up to 0.15.8 a pause left out what there was between the picture and the newest piece but two. */
    @Test
    fun `it begins with the piece that was on the screen`() {
        answer = { _, request -> if (request.path.endsWith(".ts")) piece(request) else list(10, 16) }
        val paused = start("${server.url}/live/7.m3u8", pausedAt = LocalTimeshiftBuffer.Place(11, 2_700))
        val playlist = paused.playlistOnce("all but the last") { durations(it).size == 5 }
        assertThat(playlist).doesNotContain("DISCONTINUITY")
        assertThat(fetched().first()).isEqualTo("p11.ts")
        assertThat(paused.startMillis).isEqualTo(2_700)
        assertThat(paused.isFull).isFalse()
        paused.stop()

        // Those are no longer listed, but the player knows where they were, and there they still are.
        val known = HlsSegmentFeed.Known("${server.url}/live/7.m3u8", (8L..12L).map { HlsPlaylist.Segment(it, "${server.url}/live/p$it.ts") })
        server.requests.clear()
        val dropped = start("${server.url}/live/7.m3u8", pausedAt = LocalTimeshiftBuffer.Place(8, 2_700, known))
        assertThat(dropped.playlistOnce("all but the last") { durations(it).size == 8 }).doesNotContain("DISCONTINUITY")
        assertThat(fetched()).containsExactlyElementsIn((8..16).map { "p$it.ts" }).inOrder()
        assertThat(dropped.startMillis).isEqualTo(2_700)
        dropped.stop()

        // They are gone for good. That is no reason to wait, and it starts with what there is.
        answer = { _, request ->
            when {
                request.path.endsWith("p8.ts") || request.path.endsWith("p9.ts") -> FakeHttpServer.Response(404)
                request.path.endsWith(".ts") -> piece(request)
                else -> list(10, 16)
            }
        }
        val gone = start("${server.url}/live/7.m3u8", pausedAt = LocalTimeshiftBuffer.Place(8, 2_700, known))
        val began = System.nanoTime()
        assertThat(durations(gone.playlistOnce("something") { durations(it).size >= 2 }).first()).isEqualTo("4.000")
        assertThat((System.nanoTime() - began) / 1_000_000).isLessThan(1_400)
        assertThat(gone.startMillis).isEqualTo(0)
    }

    @Test
    fun `it says when the oldest begins to go`() {
        answer = { _, request -> if (request.path.endsWith(".ts")) piece(request) else list(10, 16) }
        val buffer = start("${server.url}/live/7.m3u8", pausedAt = LocalTimeshiftBuffer.Place(10, 0), holds = 12_000)
        val playlist = buffer.playlistOnce("some have gone") { "MEDIA-SEQUENCE:3" in it }
        assertThat(durations(playlist)).hasSize(3)
        assertThat(buffer.isFull).isTrue()
    }

    @Test
    fun `sound that comes separately can't be buffered, and that is said at once`() {
        answer = { _, _ ->
            FakeHttpServer.Response(
                200,
                "#EXTM3U\n#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"a\",DEFAULT=YES,URI=\"a.m3u8\"\n#EXT-X-STREAM-INF:BANDWIDTH=1,AUDIO=\"a\"\nv.m3u8\n",
                "application/vnd.apple.mpegurl",
            )
        }
        val buffer = start("${server.url}/live/7.m3u8")
        val until = System.nanoTime() + 5_000_000_000
        while (!buffer.failed.value && System.nanoTime() < until) Thread.sleep(20)
        assertThat(buffer.failed.value).isTrue()
        assertThat(server.requests).hasSize(1)
    }
}
