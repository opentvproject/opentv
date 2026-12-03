/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv

import app.opentv.data.parser.M3uParser
import app.opentv.player.StreamSpec
import com.google.common.truth.Truth.assertThat
import org.junit.Test

/**
 * Per-channel headers and DRM licences, in the forms JioTV-style playlists write them (#13):
 * Kodi's `#KODIPROP` lines, VLC's `#EXTVLCOPT`, `#EXTHTTP` JSON and `url|Header=value`.
 */
class StreamSpecTest {

    private val kid = "00112233445566778899aabbccddeeff"
    private val key = "ffeeddccbbaa99887766554433221100"

    @Test
    fun `a plain URL is left exactly as it was`() {
        val playlist = """
            #EXTM3U
            #EXTINF:-1,Plain
            http://example.com/live/1.m3u8
        """.trimIndent()

        val channel = M3uParser.parse(playlist, sourceId = 1).channels.single()

        assertThat(channel.streamUrl).isEqualTo("http://example.com/live/1.m3u8")
        assertThat(StreamSpec.parse(channel.streamUrl)).isEqualTo(StreamSpec("http://example.com/live/1.m3u8"))
    }

    @Test
    fun `KODIPROP clearkey, EXTHTTP cookie and EXTVLCOPT user agent reach the stream`() {
        val playlist = """
            #EXTM3U
            #KODIPROP:inputstream.adaptive.license_type=clearkey
            #KODIPROP:inputstream.adaptive.license_key=$kid:$key
            #EXTVLCOPT:http-user-agent=plaYtv/7.1.3 (Linux;Android 13) ExoPlayerLib/2.11.6
            #EXTHTTP:{"cookie":"__hdnea__=st=1~exp=2~acl=/*~hmac=abc"}
            #EXTINF:-1 tvg-id="144" group-title="News",Some News
            https://example.com/bpk-tv/News/index.mpd
            #EXTINF:-1,Next Channel
            https://example.com/next.m3u8
        """.trimIndent()

        val channels = M3uParser.parse(playlist, sourceId = 1).channels
        val spec = StreamSpec.parse(channels[0].streamUrl)

        assertThat(spec.url).isEqualTo("https://example.com/bpk-tv/News/index.mpd")
        assertThat(spec.isClearKey).isTrue()
        assertThat(spec.licenseIsUrl).isFalse()
        assertThat(spec.userAgent).isEqualTo("plaYtv/7.1.3 (Linux;Android 13) ExoPlayerLib/2.11.6")
        assertThat(spec.headers["Cookie"]).isEqualTo("__hdnea__=st=1~exp=2~acl=/*~hmac=abc")
        assertThat(spec.clearKeyJson()).isEqualTo(
            """{"keys":[{"kty":"oct","kid":"ABEiM0RVZneImaq7zN3u_w","k":"_-7dzLuqmYh3ZlVEMyIRAA"}],"type":"temporary"}""",
        )
        // Nothing carries over to the next channel.
        assertThat(channels[1].streamUrl).isEqualTo("https://example.com/next.m3u8")
    }

    @Test
    fun `headers already on a pipe URL are kept and merged`() {
        val playlist = """
            #EXTM3U
            #KODIPROP:inputstream.adaptive.license_type=com.widevine.alpha
            #KODIPROP:inputstream.adaptive.license_key=https://licence.example.com/wv?id=1
            #EXTINF:-1,Protected
            https://example.com/a.mpd|Referer=https://example.com/&User-Agent=Box
        """.trimIndent()

        val spec = StreamSpec.parse(M3uParser.parse(playlist, sourceId = 1).channels.single().streamUrl)

        assertThat(spec.url).isEqualTo("https://example.com/a.mpd")
        assertThat(spec.headers).containsExactly("Referer", "https://example.com/", "User-Agent", "Box")
        assertThat(spec.isWidevine).isTrue()
        assertThat(spec.licenseIsUrl).isTrue()
        assertThat(spec.licenseKey).isEqualTo("https://licence.example.com/wv?id=1")
    }

    @Test
    fun `encode and parse round-trip values with separators in them`() {
        val spec = StreamSpec(
            url = "https://example.com/x.mpd?a=1&b=2",
            headers = mapOf("Cookie" to "a=b&c=d|e", "User-Agent" to "UA 1.0"),
            licenseType = "clearkey",
            licenseKey = "$kid:$key",
        )

        assertThat(StreamSpec.parse(spec.encode())).isEqualTo(spec)
    }

    @Test
    fun `request headers fall back to the source user agent`() {
        val spec = StreamSpec("https://example.com/a.m3u8", headers = mapOf("Referer" to "r"))

        assertThat(spec.requestHeaders("Default")).containsExactly("User-Agent", "Default", "Referer", "r")
    }

    @Test
    fun `base64 keys and JSON key sets are accepted, bad keys give no key set`() {
        assertThat(StreamSpec.toBase64Url("ABEiM0RVZneImaq7zN3u/w==")).isEqualTo("ABEiM0RVZneImaq7zN3u_w")
        val json = """{"keys":[{"kty":"oct","kid":"a","k":"b"}]}"""
        assertThat(StreamSpec("u", licenseType = "clearkey", licenseKey = json).clearKeyJson()).isEqualTo(json)
        assertThat(StreamSpec("u", licenseType = "clearkey", licenseKey = "nonsense").clearKeyJson()).isNull()
    }

    @Test
    fun `EXTHTTP header names are normalised`() {
        assertThat(M3uParser.extHttpHeaders("""{"cookie":"c=1","user-agent":"UA","X-Custom":"v"}"""))
            .containsExactly("Cookie", "c=1", "User-Agent", "UA", "X-Custom", "v")
    }
}
