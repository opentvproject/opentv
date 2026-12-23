package app.opentv.cast

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class HlsRewriterTest {
    private val proxied: (String) -> String = { "P(" + it + ")" }

    @Test
    fun `relative and absolute segment addresses go through the phone`() {
        val playlist = "#EXTM3U\n#EXT-X-TARGETDURATION:6\n#EXTINF:6.0,\nseg1.ts?token=a\n#EXTINF:6.0,\nhttps://cdn.example/x/seg2.ts\n#EXTINF:6.0,\n/root/seg3.ts\n"
        val out = HlsRewriter.rewrite(playlist, "http://host.example:8080/live/u/p/1.m3u8?x=1", proxied)
        assertThat(out).contains("\nP(http://host.example:8080/live/u/p/seg1.ts?token=a)\n")
        assertThat(out).contains("\nP(https://cdn.example/x/seg2.ts)\n")
        assertThat(out).contains("\nP(http://host.example:8080/root/seg3.ts)\n")
        assertThat(out).contains("#EXT-X-TARGETDURATION:6")
    }

    @Test
    fun `variant playlists, keys, maps and alternate audio are rewritten`() {
        val playlist = listOf(
            "#EXTM3U",
            "#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"a\",NAME=\"English\",URI=\"audio/en.m3u8\"",
            "#EXT-X-STREAM-INF:BANDWIDTH=2000000,AUDIO=\"a\"",
            "video/hd.m3u8",
            "#EXT-X-KEY:METHOD=AES-128,URI=\"https://keys.example/k?id=1\",IV=0x01",
            "#EXT-X-MAP:URI=\"init.mp4\"",
        ).joinToString("\r\n")
        val out = HlsRewriter.rewrite(playlist, "https://a.example/m/master.m3u8", proxied)
        assertThat(out).contains("URI=\"P(https://a.example/m/audio/en.m3u8)\"")
        assertThat(out).contains("\nP(https://a.example/m/video/hd.m3u8)\n")
        assertThat(out).contains("#EXT-X-KEY:METHOD=AES-128,URI=\"P(https://keys.example/k?id=1)\",IV=0x01")
        assertThat(out).contains("#EXT-X-MAP:URI=\"P(https://a.example/m/init.mp4)\"")
        assertThat(out).contains("GROUP-ID=\"a\",NAME=\"English\"")
        assertThat(out).doesNotContain("\r")
    }

    @Test
    fun `a data key and ordinary tags are left alone`() {
        val playlist = "#EXTM3U\n#EXT-X-KEY:METHOD=AES-128,URI=\"data:text/plain;base64,AAAA\"\n#EXT-X-PROGRAM-DATE-TIME:2026-12-22T10:00:00Z\n#EXTINF:4,Title with URI=\"x\"\ns.ts\n"
        val out = HlsRewriter.rewrite(playlist, "http://h/p.m3u8", proxied)
        assertThat(out).contains("URI=\"data:text/plain;base64,AAAA\"")
        assertThat(out).contains("#EXTINF:4,Title with URI=\"x\"")
        assertThat(out).contains("#EXT-X-PROGRAM-DATE-TIME:2026-12-22T10:00:00Z")
    }

    @Test
    fun `addresses that aren't written by the rules go through the phone too`() {
        val playlist = "#EXTM3U\n#EXTINF:6,\nEvening News - 7.ts\n#EXTINF:6,\n/live/ann|x/p[1]/8.ts\n#EXTINF:6,\n9.ts?k={a|b}\n"
        val out = HlsRewriter.rewrite(playlist, "http://host.example/live/ann/secret/1.m3u8?k={a|b}", proxied)
        val pieces = out.lines().filter { it.isNotBlank() && !it.startsWith("#") }
        assertThat(pieces).hasSize(3)
        for (piece in pieces) assertThat(piece).startsWith("P(http://host.example/live/ann")
        assertThat(pieces.first()).isEqualTo("P(http://host.example/live/ann/secret/Evening%20News%20-%207.ts)")
    }

    private fun live(pieces: Int, seconds: Double, extra: String = "") =
        "#EXTM3U\n#EXT-X-TARGETDURATION:${seconds.toInt()}\n$extra" + (1..pieces).joinToString("") { "#EXTINF:$seconds,\n$it.ts\n" }

    /** A Chromecast wants ten seconds in hand before it starts, and stays three pieces from the end. */
    @Test
    fun `a channel in short pieces says how far to stay away`() {
        assertThat(HlsRewriter.withEnoughInHand(live(6, 2.0))).startsWith("#EXTM3U\n#EXT-X-SERVER-CONTROL:HOLD-BACK=12.0\n#EXT-X-TARGETDURATION:2\n")
        assertThat(HlsRewriter.withEnoughInHand(live(2, 5.0))).contains("HOLD-BACK=15.0\n")
        val enough = live(3, 4.0)
        assertThat(HlsRewriter.withEnoughInHand(enough)).isEqualTo(enough)
    }

    @Test
    fun `what isn't a channel, or says it by itself, is left alone`() {
        val others = listOf(
            live(6, 2.0) + "#EXT-X-ENDLIST\n",
            live(6, 2.0, "#EXT-X-PLAYLIST-TYPE:EVENT\n"),
            live(6, 2.0, "#EXT-X-SERVER-CONTROL:CAN-BLOCK-RELOAD=YES,HOLD-BACK=6.0\n"),
            "#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=2000000\nhd.m3u8\n",
        )
        for (playlist in others) assertThat(HlsRewriter.withEnoughInHand(playlist)).isEqualTo(playlist)
    }

    @Test
    fun `a key that isn't on the web is left alone`() {
        val playlist = "#EXTM3U\n#EXT-X-KEY:METHOD=SAMPLE-AES,URI=\"skd://key/1\"\n#EXTINF:4,\ns.ts\n"
        assertThat(HlsRewriter.rewrite(playlist, "http://h/p.m3u8", proxied)).contains("URI=\"skd://key/1\"")
    }

    @Test
    fun `an error page is not mistaken for a playlist`() {
        assertThat(HlsRewriter.looksLikePlaylist("﻿#EXTM3U\n")).isTrue()
        assertThat(HlsRewriter.looksLikePlaylist("<html>403</html>")).isFalse()
    }
}
