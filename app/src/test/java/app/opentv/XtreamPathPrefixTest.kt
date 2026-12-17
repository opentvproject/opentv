/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv

import app.opentv.data.model.Source
import app.opentv.data.model.SourceKind
import app.opentv.data.remote.XtreamApi
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Test

/**
 * A panel that lives under a path (#107).
 *
 * Behind a reverse proxy a panel's address is `http://host:8080/iptv`, and every script and
 * stream hangs off that, not off the host root. Asking the root for `player_api.php` gets a
 * 404 and a "no Xtream API here" for a login that works in every other player.
 */
class XtreamPathPrefixTest {

    private fun source(url: String) = Source(
        id = 1,
        name = "Panel",
        kind = SourceKind.XTREAM,
        url = url,
        username = "user",
        password = "pass",
    )

    @Test
    fun `the api script goes under the path prefix`() {
        assertThat(XtreamApi.endpointUrl("http://h:8080/abc", "player_api.php").toString())
            .isEqualTo("http://h:8080/abc/player_api.php")
        assertThat(XtreamApi.endpointUrl("http://h:8080/abc/", "player_api.php").toString())
            .isEqualTo("http://h:8080/abc/player_api.php")
        assertThat(XtreamApi.endpointUrl("http://h:8080/a/b", "xmltv.php").toString())
            .isEqualTo("http://h:8080/a/b/xmltv.php")
    }

    @Test
    fun `a bare host still gets the script at its root`() {
        assertThat(XtreamApi.endpointUrl("http://h:8080", "player_api.php").toString())
            .isEqualTo("http://h:8080/player_api.php")
        assertThat(XtreamApi.endpointUrl("http://h:8080/", "player_api.php").toString())
            .isEqualTo("http://h:8080/player_api.php")
        assertThat(XtreamApi.endpointUrl("not a url", "player_api.php")).isNull()
    }

    @Test
    fun `stream and catch-up addresses keep the path prefix`() {
        val api = XtreamApi(OkHttpClient())
        val s = source("http://h:8080/abc")

        assertThat(api.liveStreamUrl(s, "1")).isEqualTo("http://h:8080/abc/live/user/pass/1.m3u8")
        assertThat(api.vodStreamUrl(s, "2", "mkv")).isEqualTo("http://h:8080/abc/movie/user/pass/2.mkv")
        assertThat(api.seriesStreamUrl(s, "3", null)).isEqualTo("http://h:8080/abc/series/user/pass/3.mp4")
        assertThat(api.catchupUrl(s, "1", 0L, 30)).startsWith("http://h:8080/abc/timeshift/user/pass/30/")
    }

    @Test
    fun `api requests are sent under the path prefix`() {
        val asked = mutableListOf<String>()
        val http = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val request = chain.request()
                asked += request.url.encodedPath
                Response.Builder()
                    .request(request)
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body("[]".toResponseBody("application/json".toMediaType()))
                    .build()
            }
            .build()
        val api = XtreamApi(http)

        runBlocking { api.liveCategories(source("http://h:8080/abc")) }

        assertThat(asked).containsExactly("/abc/player_api.php")
    }
}
