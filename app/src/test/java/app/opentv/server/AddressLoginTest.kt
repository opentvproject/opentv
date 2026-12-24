/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.server

import app.opentv.data.remote.AddressLogin
import app.opentv.testing.FakeHttpServer
import app.opentv.testing.FakeHttpServer.Response
import app.opentv.testing.GuardedServer
import app.opentv.testing.GuardedServer.Asks
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import java.io.Closeable
import java.net.InetSocketAddress
import java.net.Proxy
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.After
import org.junit.Test

/** The login in an address goes to the server that asks for it, and to nobody else (issue #156). */
class AddressLoginTest {

    private val open = mutableListOf<Closeable>()
    private var typedIn = emptyList<String>()
    private val login = AddressLogin { typedIn }
    private val client = OkHttpClient.Builder().also(login::on).build()

    @After
    fun tidyUp() {
        client.connectionPool.evictAll()
        open.forEach { it.close() }
    }

    private fun <T : Closeable> T.toClose(): T = also(open::add)

    /** The answer's number and what came with it. */
    private fun OkHttpClient.get(url: String, header: Pair<String, String>? = null): Pair<Int, String> =
        newCall(Request.Builder().url(url).apply { header?.let { header(it.first, it.second) } }.build())
            .execute().use { it.code to it.body.string() }

    private val FakeHttpServer.Request.login: String? get() = headers["authorization"]

    @Test
    fun `an address with the login in it opens, once the server has asked`() {
        for (asks in Asks.entries) {
            val server = GuardedServer(asks).toClose()
            assertThat(client.get(server.url("/playlist/channels?profile=pass&sort=name", "demo:demo"))).isEqualTo(200 to "here")
            assertThat(server.requests.map { it.target }).containsExactly(
                "/playlist/channels?profile=pass&sort=name", "/playlist/channels?profile=pass&sort=name",
            )
            assertWithMessage("before it asked").that(server.requests.first().login).isNull()
        }
    }

    @Test
    fun `characters that an address can't have arrive as they are`() {
        for (asks in Asks.entries) {
            val server = GuardedServer(asks, users = mapOf("tv guest" to "p@ss:w/rd#1", "jörg" to "Straße")).toClose()
            assertThat(client.get(server.url("/", "tv%20guest:p%40ss%3Aw%2Frd%231"))).isEqualTo(200 to "here")
            assertThat(client.get(server.url("/", "j%C3%B6rg:Stra%C3%9Fe"))).isEqualTo(200 to "here")
        }
    }

    @Test
    fun `who doesn't ask isn't told`() {
        val server = FakeHttpServer { Response(200, "open to all") }.toClose()
        typedIn = listOf("http://demo:demo@127.0.0.1:${server.port}/list.m3u")
        client.get(typedIn.single())
        client.get("${server.url}/logo.png")
        assertThat(server.requests.map { it.login }).containsExactly(null, null)
    }

    @Test
    fun `the streams and logos of a list get in with the list's login`() {
        val server = GuardedServer().toClose()
        typedIn = listOf("http://somebody.test/open.m3u", server.url("/playlist/channels", "demo:demo"), "file:///sdcard/own.m3u", "no address")
        assertThat(client.get("${server.url}/imagecache/7")).isEqualTo(200 to "here")
        // A ticket that has run out by the time the channel is opened.
        assertThat(client.get("${server.url}/stream/channelid/7?ticket=0123&profile=pass")).isEqualTo(200 to "here")
    }

    @Test
    fun `a stream's own login goes before the list's`() {
        val server = GuardedServer(users = mapOf("demo" to "demo", "guest" to "guest")).toClose()
        typedIn = listOf(server.url("/playlist/channels", "demo:demo"))
        assertThat(client.get(server.url("/stream/channelid/7", "guest:guest")).first).isEqualTo(200)
        assertThat(server.requests.last().login).contains("username=\"guest\"")
        // What it says is what counts: another login wouldn't be the one that was asked for.
        assertThat(client.get(server.url("/stream/channelid/7", "guest:wrong")).first).isEqualTo(401)
    }

    @Test
    fun `another server never gets it`() {
        val server = GuardedServer().toClose()
        val another = GuardedServer(Asks.BASIC).toClose()
        typedIn = listOf(server.url("/playlist/channels", "demo:demo"))
        assertWithMessage("another port").that(client.get("${another.url}/stream").first).isEqualTo(401)
        assertThat(another.requests.map { it.login }).containsExactly(null)
        // The same machine, but not the name that the login was typed in for.
        assertWithMessage("another name").that(client.get("http://localhost:${server.port}/stream").first).isEqualTo(401)
        assertThat(server.requests.map { it.login }).containsExactly(null)
        typedIn = listOf("https://demo:demo@127.0.0.1:${server.port}/playlist/channels")
        assertWithMessage("another scheme").that(client.get("${server.url}/stream").first).isEqualTo(401)
        assertThat(server.requests.map { it.login }).containsExactly(null, null)
    }

    @Test
    fun `it doesn't go along to where a server redirects`() {
        for (asks in Asks.entries) {
            val another = GuardedServer(asks).toClose()
            val server = GuardedServer(asks, pages = { Response(302, headers = mapOf("Location" to "${another.url}/elsewhere")) }).toClose()
            typedIn = listOf(server.url("/playlist", "demo:demo"))
            assertThat(client.get(typedIn.single()).first).isEqualTo(401)
            assertThat(another.requests.map { it.target to it.login }).containsExactly("/elsewhere" to null)
        }
    }

    @Test
    fun `a redirect on the same server is asked for by itself`() {
        for (asks in Asks.entries) for (whole in listOf(true, false)) {
            var at = ""
            val server = GuardedServer(asks, pages = {
                if (it.path == "/playlist") Response(302, headers = mapOf("Location" to "$at/playlist/channels")) else Response(200, "the list")
            }).toClose()
            if (whole) at = server.url
            assertThat(client.get(server.url("/playlist", "demo:demo"))).isEqualTo(200 to "the list")
            assertThat(server.requests.map { it.target to (it.login != null) }).containsExactly(
                "/playlist" to false, "/playlist" to true, "/playlist/channels" to false, "/playlist/channels" to true,
            ).inOrder()
        }
    }

    /** With 401, however the server puts it: to the rest of the app, 403 has to do with other things. */
    @Test
    fun `a wrong login is refused, and not tried for ever`() {
        for (asks in Asks.entries) for (says in listOf(401, 403)) {
            val server = GuardedServer(asks, toAWrongLogin = says).toClose()
            assertWithMessage("$asks, $says").that(client.get(server.url("/playlist/channels", "demo:wrong")).first).isEqualTo(401)
            // Only where the same question comes again can it have been the question's fault: that is worth another go.
            val goes = if (asks == Asks.DIGEST && says == 401) 2 else 1
            assertWithMessage("$asks, $says").that(server.requests.count { it.login != null }).isEqualTo(goes)
            assertWithMessage("$asks, $says").that(server.requests.size).isEqualTo(2 * goes)
        }
    }

    @Test
    fun `403 without a login stays what it is`() {
        val server = FakeHttpServer { Response(403) }.toClose()
        assertThat(client.get("http://demo:demo@127.0.0.1:${server.port}/").first).isEqualTo(403)
    }

    /**
     * Somebody types the address without the login, sees that it doesn't work, and adds it. By then the
     * questions on the connections there are have run out, but Tvheadend goes on asking the same.
     */
    @Test
    fun `a question that has run out isn't taken for a wrong login`() {
        for (saysStale in listOf(true, false)) {
            val server = GuardedServer(toAWrongLogin = if (saysStale) 403 else 401, saysStale = saysStale).toClose()
            val twoAtATime = List(2) { client.newCall(Request.Builder().url("${server.url}/imagecache/$it").build()).execute() }
            assertThat(twoAtATime.map { it.code }).containsExactly(401, 401)
            twoAtATime.forEach { it.body.string() }
            server.letQuestionsRunOut()
            assertThat(client.get(server.url("/playlist/channels", "demo:demo"))).isEqualTo(200 to "here")
            assertThat(server.requests.map { it.connection }).containsExactly(1, 2, 1, 1, 3, 3).inOrder()
        }
    }

    /** With a channel's logo loaded some minutes ago, the channel has to open at the first go. */
    @Test
    fun `a connection isn't used again after its question has been answered`() {
        val server = GuardedServer(saysStale = false).toClose()
        typedIn = listOf(server.url("/playlist/channels", "demo:demo"))
        assertThat(client.get("${server.url}/imagecache/7").first).isEqualTo(200)
        server.letQuestionsRunOut()
        assertThat(client.get("${server.url}/stream/channelid/7").first).isEqualTo(200)
        assertThat(server.requests.map { it.connection }).containsExactly(1, 1, 2, 2).inOrder()
    }

    @Test
    fun `with two logins for one server the second gets its turn`() {
        for (asks in Asks.entries) for (says in listOf(401, 403)) {
            val server = GuardedServer(asks, toAWrongLogin = says).toClose()
            typedIn = listOf(server.url("/playlist/channels", "demo:old"), server.url("/playlist/channels", "demo:demo"))
            assertWithMessage("$asks, $says").that(client.get("${server.url}/imagecache/7")).isEqualTo(200 to "here")
            typedIn = listOf("a", "b", "c", "d", "e").map { server.url("/", "demo:$it") }
            assertWithMessage("$asks, $says").that(client.get("${server.url}/imagecache/7").first).isEqualTo(401)
        }
    }

    @Test
    fun `a login in a header of the stream's own is left alone`() {
        val server = GuardedServer(Asks.BASIC).toClose()
        assertThat(client.get(server.url("/", "demo:demo"), "Authorization" to "Bearer own").first).isEqualTo(401)
        assertThat(server.requests.map { it.login }).containsExactly("Bearer own")
    }

    @Test
    fun `a proxy isn't told the login`() {
        val proxy = GuardedServer(users = mapOf("demo" to "s3cret")).toClose()
        val through = client.newBuilder().proxy(Proxy(Proxy.Type.HTTP, InetSocketAddress("127.0.0.1", proxy.port))).build()
        assertThat(through.get("http://demo:s3cret@provider.test/playlist/channels")).isEqualTo(200 to "here")
        assertThat(proxy.requests.map { it.target }.toSet()).containsExactly("http://provider.test/playlist/channels")
        assertThat(proxy.requests.toString()).doesNotContain("s3cret")
    }

    @Test
    fun `another app gets the list's login in the stream's address`() = runBlocking<Unit> {
        typedIn = listOf("http://tv%20guest:p%40ss%2Fword@host.test:9981/playlist/channels")
        assertThat(login.withLogin("http://host.test:9981/stream/channelid/7?profile=pass"))
            .isEqualTo("http://tv%20guest:p%40ss%2Fword@host.test:9981/stream/channelid/7?profile=pass")
        assertThat(login.withLogin("http://host.test:9981/stream/channelid/7|User-Agent=TV&Referer=http://a.test/"))
            .isEqualTo("http://tv%20guest:p%40ss%2Fword@host.test:9981/stream/channelid/7|User-Agent=TV&Referer=http://a.test/")
        for (own in listOf("http://me:mine@host.test:9981/stream/channelid/7", "http://host.test/stream", "https://host.test:9981/stream", "rtsp://host.test:9981/x")) {
            assertThat(login.withLogin(own)).isEqualTo(own)
        }
    }
}
