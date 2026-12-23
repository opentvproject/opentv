/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.server

import app.opentv.data.model.SourceKind
import app.opentv.data.remote.server.JellyfinAddress
import app.opentv.data.remote.server.JellyfinException
import app.opentv.server.JellyfinTestServers.Companion.calls
import app.opentv.server.JellyfinTestServers.Companion.json
import app.opentv.server.JellyfinTestServers.Companion.moved
import app.opentv.server.JellyfinTestServers.Companion.page
import app.opentv.server.JellyfinTestServers.Companion.status
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test

/** From what someone types to the address of the server they mean. */
class JellyfinAddressTest {

    @get:Rule
    val servers = JellyfinTestServers()

    private val jellyfin = """{"LocalAddress":"http://192.168.1.5:8096","ServerName":"Home","Version":"12.4.0",
        "ProductName":"Jellyfin Server","OperatingSystem":"","Id":"c0a80105","StartupWizardCompleted":true}"""

    private val emby = """{"LocalAddress":"http://192.168.1.5:8096","WanAddress":"http://203.0.113.9:8096",
        "ServerName":"Home","Version":"4.9.1.80","Id":"e1b2"}"""

    private fun candidates(typed: String) = JellyfinAddress.candidates(typed).map { it.toString().trimEnd('/') }

    private fun find(typed: String, kind: SourceKind = SourceKind.JELLYFIN) = runBlocking { servers.api.findServer(kind, typed) }

    private fun failure(typed: String, kind: SourceKind = SourceKind.JELLYFIN): String =
        assertThrows(JellyfinException::class.java) { find(typed, kind) }.message.orEmpty()

    @Test
    fun `a bare address is tried as it is, then on the usual ports`() {
        assertThat(candidates("192.168.1.5")).containsExactly(
            "http://192.168.1.5", "http://192.168.1.5:8096", "https://192.168.1.5:8920", "https://192.168.1.5",
        ).inOrder()
        assertThat(candidates("  http://nas.local/  ")).containsExactly(
            "http://nas.local", "http://nas.local:8096", "https://nas.local:8920", "https://nas.local",
        ).inOrder()
    }

    @Test
    fun `a port that was typed is kept, and may be the secure one`() {
        assertThat(candidates("nas.local:8096")).containsExactly("http://nas.local:8096", "https://nas.local:8096").inOrder()
        assertThat(candidates("https://nas.local:8920")).containsExactly("https://nas.local:8920")
        assertThat(candidates("[fd00::5]:8096").first()).isEqualTo("http://[fd00::5]:8096")
        assertThat(candidates("[fd00::5]")).hasSize(4)
    }

    @Test
    fun `an address typed as https is never tried in the open`() {
        assertThat(candidates("https://media.example.com/jellyfin/")).containsExactly(
            "https://media.example.com/jellyfin", "https://media.example.com:8920/jellyfin",
        ).inOrder()
    }

    @Test
    fun `an address copied from a browser loses the web app's own path`() {
        assertThat(candidates("http://host:8096/web/index.html#/home").first()).isEqualTo("http://host:8096")
        assertThat(candidates("https://media.example.com/jellyfin/web/#/details?id=1").first())
            .isEqualTo("https://media.example.com/jellyfin")
        assertThat(candidates("http://host:8096/index.html").first()).isEqualTo("http://host:8096")
        assertThat(candidates("http://me:secret@host:8096/?a=b").first()).isEqualTo("http://host:8096")
    }

    @Test
    fun `what isn't an address says so`() {
        for (typed in listOf("", "   ", "ftp://nas", "my server", "http://")) {
            assertThat(candidates(typed)).isEmpty()
            assertThat(failure(typed)).contains("isn't an address")
        }
    }

    @Test
    fun `the server is found where it answers`() {
        val server = servers.start { call, _ -> if (call == "GET /System/Info/Public") json(jellyfin) else null }
        assertThat(find("127.0.0.1:${server.port}/web/index.html#/home")).isEqualTo(server.url)
        // Asked politely, and with nothing of the user's in it.
        val headers = server.requests.first().headers
        assertThat(headers["authorization"]).startsWith("MediaBrowser Client=\"OpenTV\"")
        assertThat(headers["authorization"]).doesNotContain("Token")
    }

    @Test
    fun `a server with a path of its own is found from the bare address`() {
        // Jellyfin sends everything outside its own path to its web pages.
        val server = servers.start { call, _ ->
            when (call) {
                "GET /jellyfin/System/Info/Public" -> json(jellyfin)
                "GET /jellyfin/web/" -> page(200, "<html><title>Jellyfin</title></html>")
                else -> moved("/jellyfin/web/")
            }
        }
        assertThat(find("127.0.0.1:${server.port}")).isEqualTo("${server.url}/jellyfin")
    }

    @Test
    fun `a server that has moved is found where it is now`() {
        val now = servers.start { call, _ -> if (call == "GET /media/System/Info/Public") json(jellyfin) else null }
        val before = servers.start { _, request -> moved("${now.url}/media${request.path}") }
        assertThat(find(before.url)).isEqualTo("${now.url}/media")
    }

    @Test
    fun `the wrong kind of server is called what it is`() {
        val embyServer = servers.start { call, _ ->
            if (call == "GET /System/Info/Public" || call == "GET /emby/System/Info/Public") json(emby) else null
        }
        val jellyfinServer = servers.start { call, _ -> if (call == "GET /System/Info/Public") json(jellyfin) else null }
        assertThat(failure(embyServer.url)).isEqualTo("That is an Emby server. Add it as Emby, not Jellyfin.")
        assertThat(failure(jellyfinServer.url, SourceKind.EMBY)).isEqualTo("That is a Jellyfin server. Add it as Jellyfin, not Emby.")
    }

    @Test
    fun `something else at the address is not a server`() {
        val router = servers.start { _, _ -> page(200, "<html><title>Router</title></html>") }
        val other = servers.start { _, _ -> json("""{"status":"ok"}""") }
        val nothing = servers.start { _, _ -> null }.apply { close() }
        // Side by side, because each is asked in https as well and these don't hang up on that.
        val results = runBlocking {
            listOf(router, other, nothing).map { async { runCatching { servers.api.findServer(SourceKind.JELLYFIN, it.url) } } }.awaitAll()
        }
        for (result in results) {
            assertThat(result.exceptionOrNull()).isInstanceOf(JellyfinException::class.java)
            assertThat(result.exceptionOrNull()).hasMessageThat().startsWith("No Jellyfin server answered at 127.0.0.1")
        }
        assertThat(router.calls()).contains("GET /System/Info/Public")
    }

    @Test
    fun `a server that is still starting says so`() {
        val server = servers.start { _, _ -> page(503, "The server is currently starting") }
        assertThat(failure(server.url)).contains("isn't ready yet")
    }

    @Test
    fun `Emby is used where its documentation puts it, or at the bare address if only that answers`() {
        val usual = servers.start { call, _ ->
            if (call == "GET /System/Info/Public" || call == "GET /emby/System/Info/Public") json(emby) else null
        }
        assertThat(find(usual.url, SourceKind.EMBY)).isEqualTo("${usual.url}/emby")
        assertThat(find("${usual.url}/emby/", SourceKind.EMBY)).isEqualTo("${usual.url}/emby")
        assertThat(usual.calls().distinct()).containsExactly("GET /emby/System/Info/Public")

        val behindProxy = servers.start { call, _ -> if (call == "GET /System/Info/Public") json(emby) else status(404) }
        assertThat(find(behindProxy.url, SourceKind.EMBY)).isEqualTo(behindProxy.url)
    }
}
