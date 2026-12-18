/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv

import app.opentv.data.parser.KodiDrm
import app.opentv.data.parser.M3uParser
import app.opentv.player.StreamSpec
import com.google.common.truth.Truth.assertThat
import org.junit.Test

/**
 * inputstream.adaptive's newer DRM properties (#116): `drm_legacy` and the JSON `drm`, mapped
 * onto the same licence type/key the older `license_type` / `license_key` give. Keys, URLs and
 * hosts here are synthetic.
 */
class KodiDrmTest {

    private val kid = "00112233445566778899aabbccddeeff"
    private val key = "ffeeddccbbaa99887766554433221100"
    private val kid2 = "0102030405060708090a0b0c0d0e0f10"
    private val key2 = "a0a1a2a3a4a5a6a7a8a9aaabacadaeaf"

    /** The key set the player hands to Media3 for [kid]:[key]. */
    private val oneKeyJson =
        """{"keys":[{"kty":"oct","kid":"ABEiM0RVZneImaq7zN3u_w","k":"_-7dzLuqmYh3ZlVEMyIRAA"}],"type":"temporary"}"""

    private fun specOf(vararg directives: String, url: String = "https://cdn.example.test/live/index.mpd"): StreamSpec {
        val playlist = buildString {
            appendLine("#EXTM3U")
            appendLine("#EXTINF:-1 tvg-id=\"x\" group-title=\"DRM test\",Protected")
            directives.forEach { appendLine(it) }
            appendLine(url)
            appendLine("#EXTINF:-1,Next")
            appendLine("https://cdn.example.test/next.m3u8")
        }
        val channels = M3uParser.parse(playlist, sourceId = 1).channels
        // The DRM never leaks onto the next channel.
        assertThat(StreamSpec.parse(channels[1].streamUrl)).isEqualTo(StreamSpec("https://cdn.example.test/next.m3u8"))
        return StreamSpec.parse(channels[0].streamUrl)
    }

    // ---- drm_legacy ------------------------------------------------------------------------

    @Test
    fun `drm_legacy clearkey with one key`() {
        val spec = specOf("#KODIPROP:inputstream.adaptive.drm_legacy=org.w3.clearkey|$kid:$key")
        assertThat(spec.isClearKey).isTrue()
        assertThat(spec.licenseIsUrl).isFalse()
        assertThat(spec.clearKeyJson()).isEqualTo(oneKeyJson)
    }

    @Test
    fun `drm_legacy clearkey with several keys`() {
        val spec = specOf("#KODIPROP:inputstream.adaptive.drm_legacy=org.w3.clearkey|$kid:$key, $kid2:$key2")
        assertThat(spec.clearKeyJson()).contains("\"kid\":\"ABEiM0RVZneImaq7zN3u_w\"")
        assertThat(spec.clearKeyJson()).contains("\"kid\":\"AQIDBAUGBwgJCgsMDQ4PEA\"")
    }

    @Test
    fun `drm_legacy widevine licence server with headers`() {
        val spec = specOf(
            "#KODIPROP:inputstream.adaptive.drm_legacy=com.widevine.alpha|https://lic.example.test/wv?id=1|" +
                "User-Agent=Lab%2F1.0+%28Test%29&X-Token=abc%3D%3D",
        )
        assertThat(spec.isWidevine).isTrue()
        assertThat(spec.licenseIsUrl).isTrue()
        assertThat(spec.licenseUrl).isEqualTo("https://lic.example.test/wv?id=1")
        assertThat(spec.licenseRequestHeaders)
            .containsExactly("User-Agent", "Lab/1.0 (Test)", "X-Token", "abc==")
        // Licence headers are for the licence server, not the CDN.
        assertThat(spec.headers).isEmpty()
    }

    @Test
    fun `drm_legacy clearkey data URI is read as a key set`() {
        val b64 = java.util.Base64.getEncoder().encodeToString(oneKeyJson.toByteArray())
        val spec = specOf("#KODIPROP:inputstream.adaptive.drm_legacy=org.w3.clearkey|data:application/json;base64,$b64")
        assertThat(spec.licenseIsUrl).isFalse()
        assertThat(spec.clearKeyJson()).isEqualTo(oneKeyJson)
    }

    // ---- drm (JSON) ------------------------------------------------------------------------

    @Test
    fun `drm JSON clearkey keyids, the issue's own shape`() {
        val spec = specOf(
            """#KODIPROP:inputstream.adaptive.drm={"org.w3.clearkey":{"license":{"keyids":{"$kid":"$key"}}}}""",
        )
        assertThat(spec.isClearKey).isTrue()
        assertThat(spec.clearKeyJson()).isEqualTo(oneKeyJson)
    }

    @Test
    fun `drm JSON clearkey with several keyids`() {
        val licence = KodiDrm.parseJson("""{"org.w3.clearkey":{"license":{"keyids":{"$kid":"$key","$kid2":"$key2"}}}}""")
        assertThat(licence).isEqualTo(KodiDrm.Licence("org.w3.clearkey", "$kid:$key,$kid2:$key2"))
    }

    @Test
    fun `drm JSON widevine server, headers and params, unknown fields ignored`() {
        val spec = specOf(
            """#KODIPROP:inputstream.adaptive.drm={"com.widevine.alpha":{"persistent_storage":true,""" +
                """"license":{"server_url":"https://lic.example.test/wv","req_params":"?ch=7",""" +
                """"req_headers":"Origin=https%3A%2F%2Fsite.example.test&Authorization=Bearer+t",""" +
                """"wrapper":"base64","unwrapper":"json","use_http_get_request":false}}}""",
        )
        assertThat(spec.isWidevine).isTrue()
        assertThat(spec.licenseUrl).isEqualTo("https://lic.example.test/wv?ch=7")
        assertThat(spec.licenseRequestHeaders).containsExactly(
            "Origin", "https://site.example.test",
            "Authorization", "Bearer t",
        )
    }

    @Test
    fun `drm JSON picks a supported system, by priority, skipping PlayReady`() {
        val both = """{"com.microsoft.playready":{"priority":1,"license":{"server_url":"https://pr.example.test"}},""" +
            """"com.widevine.alpha":{"priority":3,"license":{"server_url":"https://wv.example.test"}},""" +
            """"org.w3.clearkey":{"priority":2,"license":{"keyids":{"$kid":"$key"}}}}"""
        assertThat(KodiDrm.parseJson(both)).isEqualTo(KodiDrm.Licence("org.w3.clearkey", "$kid:$key"))

        val playReadyOnly = """{"com.microsoft.playready":{"license":{"server_url":"https://pr.example.test"}}}"""
        assertThat(KodiDrm.parseJson(playReadyOnly)).isNull()
    }

    // ---- Headers --------------------------------------------------------------------------

    @Test
    fun `quoted EXTVLCOPT headers reach the manifest and the licence request`() {
        val spec = specOf(
            "#EXTVLCOPT:http-user-agent=\"Mozilla/5.0 (X11; Linux x86_64; rv:160.0) Gecko/20100101 Firefox/160.0\"",
            "#EXTVLCOPT:http-origin=https://site.example.test/",
            "#EXTVLCOPT:http-referrer=https://site.example.test/",
            "#KODIPROP:inputstream.adaptive.drm_legacy=com.widevine.alpha|https://lic.example.test/wv|X-Token=1",
        )
        val expected = mapOf(
            "User-Agent" to "Mozilla/5.0 (X11; Linux x86_64; rv:160.0) Gecko/20100101 Firefox/160.0",
            "Origin" to "https://site.example.test/",
            "Referer" to "https://site.example.test/",
        )
        assertThat(spec.headers).containsExactlyEntriesIn(expected)
        assertThat(spec.requestHeaders("Default/1")).containsExactlyEntriesIn(expected)
        assertThat(spec.licenseRequestHeaders).containsExactlyEntriesIn(expected + ("X-Token" to "1"))
    }

    @Test
    fun `licence headers override the stream's for the licence request only`() {
        val spec = specOf(
            "#EXTVLCOPT:http-user-agent=StreamUA",
            "#KODIPROP:inputstream.adaptive.drm_legacy=com.widevine.alpha|https://lic.example.test|user-agent=LicenceUA",
        )
        assertThat(spec.userAgent).isEqualTo("StreamUA")
        assertThat(spec.licenseRequestHeaders).containsExactly("user-agent", "LicenceUA")
    }

    @Test
    fun `old license_key with Kodi's header field gives a clean licence URL`() {
        val spec = specOf(
            "#KODIPROP:inputstream.adaptive.license_type=com.widevine.alpha",
            "#KODIPROP:inputstream.adaptive.license_key=https://lic.example.test/wv|Content-Type=application%2Foctet-stream|R{SSM}|",
        )
        assertThat(spec.licenseUrl).isEqualTo("https://lic.example.test/wv")
        assertThat(spec.licenseRequestHeaders).containsExactly("Content-Type", "application/octet-stream")
    }

    @Test
    fun `the new properties win over the old pair`() {
        val spec = specOf(
            "#KODIPROP:inputstream.adaptive.license_type=com.widevine.alpha",
            "#KODIPROP:inputstream.adaptive.license_key=https://old.example.test",
            "#KODIPROP:inputstream.adaptive.drm_legacy=org.w3.clearkey|$kid:$key",
        )
        assertThat(spec.isClearKey).isTrue()
        assertThat(spec.clearKeyJson()).isEqualTo(oneKeyJson)
    }

    // ---- Malformed --------------------------------------------------------------------------

    @Test
    fun `malformed DRM is skipped for that channel and the playlist still loads`() {
        val bad = listOf(
            "#KODIPROP:inputstream.adaptive.drm={\"org.w3.clearkey\":{\"license\":{\"keyids\":",
            "#KODIPROP:inputstream.adaptive.drm=not json",
            "#KODIPROP:inputstream.adaptive.drm=[]",
            "#KODIPROP:inputstream.adaptive.drm={\"org.w3.clearkey\":\"x\"}",
            "#KODIPROP:inputstream.adaptive.drm={\"org.w3.clearkey\":{\"license\":{\"keyids\":{\"zz\":\"yy\"}}}}",
            "#KODIPROP:inputstream.adaptive.drm=",
            "#KODIPROP:inputstream.adaptive.drm_legacy=",
            "#KODIPROP:inputstream.adaptive.drm_legacy=org.w3.clearkey",
            "#KODIPROP:inputstream.adaptive.drm_legacy=org.w3.clearkey|$kid",
            "#KODIPROP:inputstream.adaptive.drm_legacy=org.w3.clearkey|$kid:$key,nothex:00",
            "#KODIPROP:inputstream.adaptive.drm_legacy=com.microsoft.playready|https://pr.example.test",
            "#KODIPROP:inputstream.adaptive.drm_legacy=|||",
        )
        bad.forEach { line ->
            val spec = specOf(line)
            assertThat(spec.licenseType).isNull()
            assertThat(spec.licenseKey).isNull()
            assertThat(spec.url).isEqualTo("https://cdn.example.test/live/index.mpd")
        }
    }
}
