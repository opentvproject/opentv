/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.opentv.core.AppSettings
import app.opentv.data.db.OpenTvDatabase
import app.opentv.data.model.Channel
import app.opentv.data.model.Recording
import app.opentv.data.model.RecordingStatus
import app.opentv.data.model.Source
import app.opentv.data.model.SourceKind
import app.opentv.data.model.servers
import app.opentv.data.remote.StalkerApi
import app.opentv.data.remote.XtreamApi
import app.opentv.data.repo.SourceRepository
import app.opentv.testing.FakeHttpServer
import app.opentv.testing.FakeHttpServer.Response
import app.opentv.testing.TestCatalog
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import java.net.ServerSocket
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** One login at several servers is one provider, which is there as long as any of them is (#303). */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33])
class XtreamServersTest {
    private val db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), OpenTvDatabase::class.java).build()
    private val http = OkHttpClient()
    private val api = XtreamApi(http)
    private val catalog = TestCatalog(db, AppSettings.get(ApplicationProvider.getApplicationContext()), http, api = api)
    private val sources = SourceRepository(db.sources(), api, StalkerApi(http), catalog.repository::sourceEdited)

    /** What the first server says instead of its own answer. Null while it is well. */
    private var fault: Response? = null
    private val first = FakeHttpServer { fault ?: panel(it) }
    private val second = FakeHttpServer(::panel)

    /** An address that nobody listens at. */
    private val nobody = ServerSocket(0).use { "http://127.0.0.1:${it.localPort}" }

    @After
    fun tearDown() {
        catalog.close()
        first.close()
        second.close()
        db.close()
    }

    private fun panel(request: FakeHttpServer.Request): Response = when (request.query["action"]) {
        null -> Response(200, """{"user_info":{"username":"ann","auth":1,"max_connections":"2"},"server_info":{}}""")
        "get_live_categories" -> Response(200, """[{"category_id":"1","category_name":"News"}]""")
        "get_vod_streams" -> Response(200, """[{"stream_id":1,"name":"One"},{"stream_id":2,"name":"Two"}]""")
        else -> Response(404, "")
    }

    private fun provider(vararg servers: String) = Source(
        name = "Harbour", kind = SourceKind.XTREAM, url = servers.joinToString(" "), username = "ann", password = "x",
    )

    private fun saved(vararg servers: String): Source = runBlocking { sources.byId(sources.save(provider(*servers)))!! }

    private fun actions(server: FakeHttpServer) = server.requests.map { it.query["action"] }

    @Test
    fun `while the first is well, nobody else is asked`() = runBlocking<Unit> {
        val provider = saved(first.url, second.url)
        assertThat(api.liveCategories(provider).map { it.name }).containsExactly("News")
        assertThat(actions(first)).containsExactly("get_live_categories")
        assertThat(second.requests).isEmpty()
    }

    @Test
    fun `whatever is wrong with the first, the second has the answer, and is asked from then on`() = runBlocking<Unit> {
        mapOf(
            "busy" to Response(503, ""),
            "another page" to Response(200, "<html>This domain is for sale</html>", "text/html"),
            "turned away" to Response(403, ""),
            "the login" to Response(200, """{"user_info":{"auth":0}}"""),
            "gone" to Response(404, ""),
        ).forEach { (what, answer) ->
            fault = answer
            second.requests.clear()
            val provider = saved(first.url, second.url)
            // The way every update of the channels begins.
            assertWithMessage(what).that(api.authenticate(provider).username).isEqualTo("ann")
            first.requests.clear()
            assertWithMessage(what).that(api.liveCategories(provider).map { it.name }).containsExactly("News")
            assertWithMessage(what).that(api.movies(provider).map { it.name }).containsExactly("One", "Two")
            assertWithMessage(what).that(first.requests).isEmpty()
            assertWithMessage(what).that(actions(second)).containsExactly(null, null, "get_live_categories", "get_vod_streams").inOrder()
        }
    }

    @Test
    fun `a server that isn't there is no different, and all that is stored keeps its address`() = runBlocking<Unit> {
        val provider = saved(nobody, second.url)
        val films = api.movies(provider)
        // Each row once, although it took two tries.
        assertThat(films.map { it.streamUrl }).containsExactly("$nobody/movie/ann/x/1.mp4", "$nobody/movie/ann/x/2.mp4")
        second.requests.clear()
        api.guideDownload(provider).read { it.readBytes() }
        assertThat(second.requests.single().path).isEqualTo("/xmltv.php")
    }

    @Test
    fun `what a server doesn't have is no reason to leave it`() {
        val provider = saved(first.url, second.url)
        val said = assertThrows(XtreamApi.XtreamException::class.java) { runBlocking { api.seriesCategories(provider) } }
        assertThat(said.notOffered).isTrue()
        assertThat(api.servers.inUse(provider).url).isEqualTo(first.url)
        assertThat(second.requests).isEmpty()
    }

    @Test
    fun `if nobody answers, what the first one said is passed on`() {
        fault = Response(503, "")
        val provider = saved(first.url, nobody)
        val said = assertThrows(XtreamApi.XtreamException::class.java) { runBlocking { api.liveCategories(provider) } }
        assertThat(said).hasMessageThat().contains("503")
        assertThat(api.servers.inUse(provider).url).isEqualTo(first.url)
    }

    @Test
    fun `the servers are kept in the order they were typed in, and the first is tried first again once they change`() = runBlocking<Unit> {
        val provider = saved("${first.url}/", nobody)
        assertThat(provider.servers).containsExactly(first.url, nobody).inOrder()
        assertThat(saved(first.url).otherUrls).isNull()

        fault = Response(503, "")
        sources.save(provider.copy(url = "${first.url}, ${second.url}", otherUrls = null))
        val more = sources.byId(provider.id)!!
        api.liveCategories(more)
        assertThat(api.servers.inUse(more).url).isEqualTo(second.url)
        // Saved as it was: nothing changes.
        sources.save(more.copy(name = "Quay"))
        assertThat(api.servers.inUse(more).url).isEqualTo(second.url)
        sources.save(more.copy(url = first.url, otherUrls = "$nobody\n${second.url}"))
        assertThat(api.servers.inUse(sources.byId(provider.id)!!).url).isEqualTo(first.url)
    }

    @Test
    fun `channels move only when the first server does`() = runBlocking<Unit> {
        val provider = saved(first.url, second.url)
        db.channels().upsertAll(listOf(channel(provider, "${first.url}/live/ann/x/5.ts")))
        suspend fun address() = db.channels().forSource(provider.id).single().streamUrl

        sources.save(provider.copy(url = "${first.url} $nobody ${second.url}", otherUrls = null))
        assertThat(address()).isEqualTo("${first.url}/live/ann/x/5.ts")
        sources.save(provider.copy(url = second.url, otherUrls = null))
        assertThat(address()).isEqualTo("${second.url}/live/ann/x/5.ts")
    }

    @Test
    fun `the connection test says which of them answer`() = runBlocking<Unit> {
        val both = sources.test(provider(first.url, second.url)).getOrThrow()
        assertThat(both).startsWith("Connected as ann · 2 connection(s)")
        assertThat(both).endsWith("2 of 2 servers answer.")

        fault = Response(503, "")
        val lines = sources.test(provider(first.url, second.url)).getOrThrow().lines()
        assertThat(lines[0]).startsWith("Connected as ann")
        assertThat(lines[1]).isEqualTo("1 of 2 servers answer.")
        assertThat(lines[2]).startsWith("${first.url}: ")
        assertThat(lines[2]).contains("503")
        assertThat(lines).hasSize(3)

        assertThat(sources.test(provider(first.url, nobody)).exceptionOrNull()).hasMessageThat().contains("503")
        fault = null
        assertThat(sources.test(provider(first.url)).getOrThrow()).isEqualTo("Connected as ann · 2 connection(s)")
    }

    private fun channel(provider: Source, address: String) = Channel(
        sourceId = provider.id, streamId = "5", name = "News", streamUrl = address, categoryId = null, logoUrl = null, epgChannelId = null, number = null,
    )

    @Test
    fun `a channel comes from the server in use, and moves when that is gone`() = runBlocking<Unit> {
        val provider = saved(first.url, second.url)
        val channel = channel(provider, "${first.url}/live/ann/x/5.ts")
        val stream = catalog.repository.served(channel, provider)!!
        assertThat(stream.elsewhere).isTrue()
        assertThat(stream.open(converted = false, afresh = false)!!.url).isEqualTo(channel.streamUrl)
        // Nobody is asked about a server just because a channel is opened, or a connection has ended.
        assertThat(stream.again(converted = false, failed = false)!!.url).isEqualTo(channel.streamUrl)
        assertThat(first.requests).isEmpty()

        fault = Response(503, "")
        assertThat(stream.moved()).isTrue()
        assertThat(stream.open(converted = false, afresh = false)!!.url).isEqualTo("${second.url}/live/ann/x/5.ts")
        assertThat(stream.moved()).isFalse()
        // The rest of the app goes there as well.
        assertThat(catalog.repository.resolvePlaybackUrl(channel, provider)).isEqualTo("${second.url}/live/ann/x/5.ts")
        assertThat(catalog.repository.serverInUse(provider)).isEqualTo(second.url)
    }

    @Test
    fun `films and the archive move along`() = runBlocking<Unit> {
        fault = Response(503, "")
        saved(first.url, second.url)
        for (address in listOf("movie/ann/x/1.mp4", "series/ann/x/2.mkv", "timeshift/ann/x/60/2027-01-01:20-00/5.ts")) {
            assertThat(catalog.repository.playable("${first.url}/$address")).isEqualTo("${second.url}/$address")
        }
        // Something of nobody's.
        assertThat(catalog.repository.served("${first.url}/other/1.mp4")).isNull()
    }

    @Test
    fun `a provider with one server plays from where it is stored`() = runBlocking<Unit> {
        val provider = saved(first.url)
        val channel = channel(provider, "${first.url}/live/ann/x/5.ts")
        assertThat(catalog.repository.served(channel, provider)).isNull()
        assertThat(catalog.repository.served("${first.url}/movie/ann/x/1.mp4")).isNull()
        assertThat(catalog.repository.resolvePlaybackUrl(channel, provider)).isEqualTo(channel.streamUrl)
    }

    @Test
    fun `before a recording begins, its server is made sure of`() = runBlocking<Unit> {
        val provider = saved(nobody, second.url)
        val recording = Recording(
            channelId = 1, sourceId = provider.id, channelName = "News", title = "News", filePath = "/x.ts", streamUrl = "$nobody/live/ann/x/5.ts",
            status = RecordingStatus.RECORDING,
        )
        val stream = catalog.repository.served(recording)!!
        assertThat(stream.open(converted = false, afresh = false)!!.url).isEqualTo("${second.url}/live/ann/x/5.ts")
        // Once is enough, as long as the connections bring something.
        second.requests.clear()
        stream.open(converted = false, afresh = false)
        assertThat(second.requests).isEmpty()
    }

    @Test
    fun `a provider that is removed leaves nothing behind`() = runBlocking<Unit> {
        val provider = saved(nobody, second.url)
        api.liveCategories(provider)
        catalog.repository.deleteSource(provider.id)
        assertThat(api.servers.inUse(provider).url).isEqualTo(nobody)
    }
}
