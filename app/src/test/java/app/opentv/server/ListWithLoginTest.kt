/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.server

import android.app.Application
import android.net.Uri
import androidx.media3.datasource.DataSourceUtil
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource.InvalidResponseCodeException
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.test.core.app.ApplicationProvider
import app.opentv.R
import app.opentv.cast.CastRelay
import app.opentv.core.ServiceLocator
import app.opentv.data.model.Source
import app.opentv.data.model.SourceKind
import app.opentv.data.repo.CatalogRepository.SyncResult
import app.opentv.player.PlaybackErrors
import app.opentv.testing.AppDriver
import app.opentv.testing.FakeHttpServer
import app.opentv.testing.FakeHttpServer.Request
import app.opentv.testing.FakeHttpServer.Response
import app.opentv.testing.GuardedServer
import app.opentv.ui.settings.hostOf
import com.google.common.truth.Truth.assertThat
import java.net.InetAddress
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * A playlist whose address has the login in it (issue #156), all the way through the app: the list, its
 * guide, logos and streams, which have no login of their own although the server wants one.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33])
class ListWithLoginTest {

    private val app: Application = ApplicationProvider.getApplicationContext()
    private val graph get() = ServiceLocator.get(app)
    private val now = 1_800_000_000_000L
    private val server = GuardedServer(users = mapOf("tv guest" to "s3/cret"), pages = ::page)
    private val login = "tv%20guest:s3%2Fcret"

    @Before
    fun setUp() = ServiceLocator.resetForTests()

    @After
    fun tidyUp() {
        ServiceLocator.resetForTests()
        server.close()
    }

    private fun page(request: Request): Response {
        val here = "http://${request.headers["host"]}"
        return when (request.path) {
            "/playlist/channels" -> Response(
                200,
                "#EXTM3U\n#EXTINF:-1 tvg-logo=\"$here/imagecache/7\" tvg-id=\"harbour\",Harbour News\n" +
                    "$here/stream/channelid/7?profile=pass\n",
            )
            "/xmltv/channels" -> Response(
                200,
                """<?xml version="1.0"?><tv><channel id="harbour"><display-name>Harbour News</display-name></channel>""" +
                    """<programme start="20270115070000 +0000" stop="20270115090000 +0000" channel="harbour"><title>Tides</title></programme></tv>""",
            )
            "/imagecache/7", "/stream/channelid/7" -> Response(200, "bytes of ${request.path}")
            else -> Response(404)
        }
    }

    private suspend fun add(login: String): Source {
        val id = graph.sourceRepository.save(
            Source(
                name = "Home", kind = SourceKind.M3U,
                url = server.url("/playlist/channels", login), epgUrl = server.url("/xmltv/channels", login),
            ),
        )
        return graph.sourceRepository.byId(id)!!
    }

    /** As the player gets it. */
    private fun play(url: String): String {
        val source = OkHttpDataSource.Factory(graph.streamingHttpClient).createDataSource()
        return try {
            source.open(DataSpec(Uri.parse(url)))
            String(DataSourceUtil.readToEnd(source), Charsets.UTF_8)
        } finally {
            source.close()
        }
    }

    @Test
    fun `the login in the list's address opens all that belongs to it`() = runBlocking<Unit> {
        val source = add(login)
        assertThat(graph.catalogRepository.syncLive(source, now)).isEqualTo(SyncResult.Success(1, 0, 0))
        val channel = graph.database.channels().observe(source.id, null).first().single()
        assertThat(channel.streamUrl).isEqualTo("${server.url}/stream/channelid/7?profile=pass")
        assertThat(play(channel.streamUrl)).isEqualTo("bytes of /stream/channelid/7")

        val logo = okhttp3.Request.Builder().url(channel.logoUrl!!).build()
        assertThat(graph.imageHttpClient.newCall(logo).execute().use { it.body.string() }).isEqualTo("bytes of /imagecache/7")

        assertThat(graph.epgRepository.syncAll(now, force = true).feedsFailed).isEqualTo(0)
        assertThat(graph.database.programmes().observeNow(now).first().map { it.title }).containsExactly("Tides")

        // Another player signs in by itself, if it is told how.
        assertThat(graph.addressLogin.withLogin(channel.streamUrl)).isEqualTo(server.url("/stream/channelid/7?profile=pass", login))

        // For a television this device signs in, and passes on what it gets.
        val here = InetAddress.getByName("127.0.0.1")
        val relay = CastRelay(graph.streamingHttpClient, channel.streamUrl, emptyMap(), "127.0.0.1", here)
        try {
            val television = okhttp3.Request.Builder().url(relay.start().url).build()
            assertThat(OkHttpClient().newCall(television).execute().use { it.body.string() }).isEqualTo("bytes of /stream/channelid/7")
        } finally {
            relay.stop()
        }
    }

    @Test
    fun `a wrong login is told in the words the app has for it`() = runBlocking<Unit> {
        val refused = PlaybackErrors.describeHttpStatus(401)
        val source = add("tv%20guest:wrong")
        assertThat(graph.catalogRepository.syncLive(source, now)).isEqualTo(SyncResult.Failed(refused, null))
        graph.epgRepository.syncAll(now, force = true)
        assertThat(graph.database.epgFeeds().enabled().map { it.lastResult }).containsExactly(refused)
        // The player has those words for a 401 already.
        val failure = assertThrows(InvalidResponseCodeException::class.java) { play("${server.url}/stream/channelid/7") }
        assertThat(failure.responseCode).isEqualTo(401)
    }

    /** The form for the first provider closes as soon as that is saved, and takes its message along. */
    @Test
    fun `a new user with a wrong login is told so on the page that stays empty`() {
        val refused = PlaybackErrors.describeHttpStatus(401)
        AppDriver(remote = false).use { screen ->
            screen.tap(app.getString(R.string.onboarding_m3u_url))
            screen.type(app.getString(R.string.onboarding_playlist_url), server.url("/playlist/channels", "tv%20guest:wrong"))
            screen.tap(app.getString(R.string.onboarding_save_load))
            val empty = app.getString(R.string.guide_load_failed_title)
            screen.waitFor("the reason") { empty in screen.words && refused in screen.words }
            val before = server.requests.size
            screen.tap(app.getString(R.string.common_try_again))
            screen.waitFor("the reason after another try") { server.requests.size > before && empty in screen.words }
            assertThat(screen.words).contains(refused)
            assertThat(screen.words.filter { "wrong" in it }).isEmpty()
        }
    }

    /** The form for a playlist has no other place for it. */
    @Test
    fun `a list without its login says where that goes`() = runBlocking<Unit> {
        val source = Source(name = "Home", kind = SourceKind.M3U, url = "${server.url}/get/u/p/playlist?profile=pass")
        val told = (graph.catalogRepository.syncLive(source, now) as SyncResult.Failed).reason
        assertThat(told).isEqualTo(
            "This server wants a username and password. Put them in the address, like this: http://name:password@127.0.0.1:${server.port}/…",
        )
        // A provider that says 401 to a login in the rest of the address doesn't ask for another.
        FakeHttpServer { Response(401) }.use { provider ->
            val panel = source.copy(url = "${provider.url}/get.php?username=u&password=p")
            assertThat(graph.catalogRepository.syncLive(panel, now)).isEqualTo(SyncResult.Failed(PlaybackErrors.describeHttpStatus(401), null))
        }
    }

    @Test
    fun `a guide without a name isn't called by its login`() = runBlocking<Unit> {
        val address = server.url("/xmltv/channels", login)
        graph.epgRepository.addCustomFeed("", address)
        val feed = graph.database.epgFeeds().byUrl(address)!!
        assertThat(feed.name).isEqualTo("${server.url}/xmltv/channels")
        assertThat(graph.epgRepository.syncAll(now, force = true).feedsFailed).isEqualTo(0)
    }

    /** OkHttp says what is wrong with an address by quoting it. */
    @Test
    fun `an address that can't be read is told without its login`() = runBlocking<Unit> {
        val broken = "http://harry:s3/cret@home.test:9981/playlist/channels"
        val id = graph.sourceRepository.save(Source(name = "Home", kind = SourceKind.M3U, url = broken))
        val source = graph.sourceRepository.byId(id)!!
        val told = listOf(
            (graph.catalogRepository.syncLive(source, now) as SyncResult.Failed).reason,
            graph.sourceRepository.test(source).exceptionOrNull()!!.message!!,
        )
        assertThat(told.toSet()).containsExactly(
            "That address can't be read. If there is a /, ? or # in its password, write %2F, %3F or %23 instead.",
        )

        graph.epgRepository.addCustomFeed("", broken)
        graph.epgRepository.syncAll(now, force = true)
        val feeds = graph.database.epgFeeds().enabled()
        assertThat(feeds).hasSize(2)
        assertThat(feeds.map { it.name + it.lastResult }.filter { "harry" in it || "s3" in it || "cret" in it }).isEmpty()
        assertThat(graph.sourceRepository.test(Source(name = "", kind = SourceKind.M3U, url = "my list")).exceptionOrNull()!!.message)
            .isEqualTo("That address can't be read. Check it for typing mistakes.")
        assertThat(graph.sourceRepository.test(source.copy(url = "http://harry:s3%2Fcret@home.test:9981/list")).isSuccess).isTrue()
    }

    @Test
    fun `the list of providers shows the server only`() {
        assertThat(hostOf("http://harry:s3cret@home.test:9981/playlist/channels")).isEqualTo("home.test")
        assertThat(hostOf("http://harry:s3|cret@home.test:9981/playlist/channels")).isEqualTo("home.test")
        assertThat(hostOf("http://my_nas:9981/playlist/channels")).isEqualTo("my_nas")
        assertThat(hostOf("http://harry:s3/cret@home.test/playlist/channels?profile=pass")).isEqualTo("home.test/playlist/channels")
        assertThat(hostOf("file:///sdcard/lists/own@home.m3u")).isEqualTo("file:///sdcard/lists/own@home.m3u")
    }
}
