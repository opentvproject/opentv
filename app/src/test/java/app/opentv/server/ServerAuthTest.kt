/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.server

import app.opentv.data.model.Source
import app.opentv.data.model.SourceKind
import app.opentv.data.remote.server.ServerAuth
import app.opentv.data.remote.server.ServerDevice
import app.opentv.testing.FakeHttpServer
import com.google.common.truth.Truth.assertThat
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.After
import org.junit.Before
import org.junit.Test

/** A media server's token goes to that server, and only there. */
class ServerAuthTest {

    private val device = ServerDevice(name = "Lounge \"TV\" ü", id = "abc-123", appVersion = "0.16.0")
    private lateinit var server: FakeHttpServer
    private lateinit var elsewhere: FakeHttpServer

    @Before
    fun start() {
        elsewhere = FakeHttpServer { FakeHttpServer.Response(200) }
        server = FakeHttpServer { request ->
            if (request.path.endsWith("/away")) {
                FakeHttpServer.Response(302, headers = mapOf("Location" to "${elsewhere.url}/landed"))
            } else {
                FakeHttpServer.Response(200)
            }
        }
    }

    @After
    fun stop() {
        server.close()
        elsewhere.close()
    }

    /** The headers of the last request the media server saw. */
    private fun sent() = server.requests.last().headers

    private fun base(path: String = "") = server.url + path

    private fun client(vararg sources: Source) =
        OkHttpClient.Builder().addNetworkInterceptor(ServerAuth(device) { sources.toList() }).build()

    private fun OkHttpClient.get(url: String, configure: Request.Builder.() -> Unit = {}) =
        newCall(Request.Builder().url(url).apply(configure).build()).execute().close()

    private fun source(kind: SourceKind, url: String = base(), token: String? = "s3cret") =
        Source(id = 1, name = "Home", kind = kind, url = url, authToken = token)

    @Test
    fun `each kind of server gets its token the way it asks for it`() {
        client(source(SourceKind.JELLYFIN)).get(base("/Items"))
        assertThat(sent()["authorization"]).isEqualTo(
            "MediaBrowser Token=\"s3cret\", Client=\"OpenTV\", Device=\"Lounge%20%22TV%22%20%C3%BC\", " +
                "DeviceId=\"abc-123\", Version=\"0.16.0\"",
        )
        client(source(SourceKind.EMBY)).get(base("/Items"))
        assertThat(sent()["x-emby-token"]).isEqualTo("s3cret")
        client(source(SourceKind.PLEX)).get(base("/library/sections"))
        assertThat(sent()["x-plex-token"]).isEqualTo("s3cret")
        assertThat(sent()["x-plex-client-identifier"]).isEqualTo("abc-123")
        assertThat(sent()["x-plex-device-name"]).isEqualTo("Lounge \"TV\"")
    }

    @Test
    fun `the token does not follow a redirect to another host`() {
        client(source(SourceKind.PLEX)).get(base("/away"))
        assertThat(sent()["x-plex-token"]).isEqualTo("s3cret")
        assertThat(elsewhere.requests.single().path).isEqualTo("/landed")
        assertThat(elsewhere.requests.single().headers.toString()).doesNotContain("s3cret")
    }

    @Test
    fun `other hosts, ordinary providers and signed-out servers get nothing`() {
        client(source(SourceKind.JELLYFIN)).get("${elsewhere.url}/x")
        client(source(SourceKind.XTREAM)).get(base("/player_api.php"))
        client(source(SourceKind.JELLYFIN, token = null)).get(base("/Items"))
        val all = server.requests + elsewhere.requests
        assertThat(all).hasSize(3)
        assertThat(all.joinToString()).doesNotContain("s3cret")
        assertThat(all.none { "authorization" in it.headers }).isTrue()
    }

    @Test
    fun `a request that brings its own login keeps it`() {
        client(source(SourceKind.JELLYFIN)).get(base("/Users/Me")) { header("Authorization", "MediaBrowser Token=\"new\"") }
        assertThat(sent()["authorization"]).isEqualTo("MediaBrowser Token=\"new\"")
    }

    @Test
    fun `a server under a path only covers that path`() {
        assertThat(ServerAuth.covers("http://nas/jellyfin", "http://nas/jellyfin/Items".toHttpUrl())).isTrue()
        assertThat(ServerAuth.covers("http://nas/jellyfin/", "http://nas/jellyfin".toHttpUrl())).isTrue()
        assertThat(ServerAuth.covers("http://nas/jellyfin", "http://nas/jellyfinance".toHttpUrl())).isFalse()
        assertThat(ServerAuth.covers("http://nas/jellyfin", "http://nas/other".toHttpUrl())).isFalse()
        assertThat(ServerAuth.covers("http://nas:8096", "http://nas:32400/x".toHttpUrl())).isFalse()
        assertThat(ServerAuth.covers("https://nas", "http://nas/x".toHttpUrl())).isFalse()
        assertThat(ServerAuth.covers("not an address", "http://nas/x".toHttpUrl())).isFalse()
    }
}
