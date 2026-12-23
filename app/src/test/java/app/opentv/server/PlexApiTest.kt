/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.server

import app.opentv.data.model.Category
import app.opentv.data.model.SkipKind
import app.opentv.data.model.Source
import app.opentv.data.model.SourceKind
import app.opentv.data.model.StreamKind
import app.opentv.data.remote.server.PlexApi
import app.opentv.data.remote.server.PlexException
import app.opentv.data.remote.server.PlexLink
import app.opentv.data.remote.server.PlexLinkExpiredException
import app.opentv.data.remote.server.ServerDevice
import app.opentv.data.remote.server.ServerEvent
import app.opentv.data.remote.server.ServerSignInException
import app.opentv.data.remote.server.ServerSkip
import app.opentv.data.remote.server.ServerWatch
import app.opentv.testing.FakeHttpServer
import app.opentv.testing.FakeHttpServer.Request
import app.opentv.testing.FakeHttpServer.Response
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import java.io.IOException
import java.io.InterruptedIOException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Test

/** The Plex client against a pretend plex.tv and a pretend server, answering the way the real ones are documented to. */
class PlexApiTest {

    private val device = ServerDevice(name = "Lounge", id = "device-1", appVersion = "0.16.0")

    /** What each side answers in a test. Null is a 404. */
    private var onPlexTv: (Request) -> Response? = { null }
    private var onServer: (Request) -> Response? = { null }

    private lateinit var plexTv: FakeHttpServer
    private lateinit var server: FakeHttpServer
    private lateinit var api: PlexApi
    private lateinit var source: Source

    @Before
    fun start() {
        plexTv = FakeHttpServer { onPlexTv(it) ?: Response(404, """{"errors":[{"code":1020,"message":"Code not found or expired","status":404}]}""") }
        server = FakeHttpServer { onServer(it) ?: Response(404, "<html><body><h1>404 Not Found</h1></body></html>", "text/html") }
        api = PlexApi(OkHttpClient(), device, plexTv = plexTv.url, plexClients = plexTv.url)
        source = Source(
            id = 7, name = "Home", kind = SourceKind.PLEX, url = server.url,
            authToken = "server-token", accountToken = "account-token", serverId = "machine-1",
        )
    }

    @After
    fun stop() {
        plexTv.close()
        server.close()
    }

    private val films = Category(id = "1", sourceId = 7, name = "Films", kind = StreamKind.MOVIE)
    private val shows = Category(id = "2", sourceId = 7, name = "TV", kind = StreamKind.SERIES)

    private fun json(body: String, code: Int = 200) = Response(code, body)

    /** An answer from the server, with [fields] inside the wrapper all of them have. */
    private fun container(fields: String) = json("""{"MediaContainer":{$fields}}""")

    private fun metadata(vararg rows: String) =
        container(""""size":${rows.size},"totalSize":${rows.size},"offset":0,"Metadata":[${rows.joinToString()}]""")

    private fun media(path: String, resolution: String = "1080", bitrate: Int = 8000, more: String = "") =
        """{"videoResolution":"$resolution","bitrate":$bitrate,"container":"mkv","Part":[{"key":"$path","container":"mkv"}]$more}"""

    private fun title(id: Any, more: String = "", media: String = media("/library/parts/$id/1700000000/file.mkv")) =
        """{"ratingKey":"$id","title":"Title $id","Media":[$media]$more}"""

    private inline fun <reified T : Throwable> failure(noinline block: suspend () -> Unit): T =
        assertThrows(T::class.java) { runBlocking { block() } }

    // ---- Linking an account ----

    private fun pin(token: String?, expiresIn: Int = 895) = """
        {"id":1837465290,"code":"K7QX","product":"OpenTV","trusted":false,"clientIdentifier":"device-1",
         "expiresIn":$expiresIn,"createdAt":"2026-12-20T18:00:00Z","expiresAt":"2026-12-20T18:15:00Z",
         "authToken":${token?.let { "\"$it\"" }},"newRegistration":null}"""

    @Test
    fun `a code is fetched and polled until somebody has typed it in`() = runBlocking<Unit> {
        var token: String? = null
        onPlexTv = { request ->
            when (request.method + " " + request.path) {
                "POST /api/v2/pins" -> json(pin(null, expiresIn = 900), code = 201)
                "GET /api/v2/pins/1837465290" -> json(pin(token))
                else -> null
            }
        }
        val link = api.startLink()
        assertThat(link).isEqualTo(PlexLink(id = "1837465290", code = "K7QX", expiresInSeconds = 900))
        assertThat(api.pollLink(link)).isNull()
        token = "account-token"
        assertThat(api.pollLink(link)).isEqualTo("account-token")

        assertThat(plexTv.requests.last().query).containsExactly("code", "K7QX")
        plexTv.requests.forEach {
            assertThat(it.headers["accept"]).isEqualTo("application/json")
            assertThat(it.headers["x-plex-product"]).isEqualTo("OpenTV")
            assertThat(it.headers["x-plex-client-identifier"]).isEqualTo("device-1")
            assertThat(it.headers).doesNotContainKey("x-plex-token")
        }
    }

    @Test
    fun `a code nobody typed in time is an error of its own`() {
        val link = PlexLink("1837465290", "K7QX", 900)
        // Forgotten by plex.tv, and still known to it but run out.
        failure<PlexLinkExpiredException> { api.pollLink(link) }
        onPlexTv = { json(pin(null, expiresIn = 0)) }
        failure<PlexLinkExpiredException> { api.pollLink(link) }
        // plex.tv in trouble says nothing about the code.
        onPlexTv = { json("", code = 502) }
        assertThat(failure<PlexException> { api.pollLink(link) }).isNotInstanceOf(PlexLinkExpiredException::class.java)
    }

    // ---- The account's servers ----

    private fun connection(url: String, local: Boolean = false, relay: Boolean = false) =
        """{"protocol":"http","address":"127.0.0.1","port":${url.substringAfterLast(':')},"uri":"$url",
            "local":$local,"relay":$relay,"IPv6":false}"""

    private fun resource(
        name: String,
        id: String,
        vararg connections: String,
        provides: String = "server",
        token: String? = "server-token",
        owned: Boolean = true,
    ) = """
        {"name":"$name","product":"Plex Media Server","productVersion":"1.42.2.10156-f737b826c","platform":"Linux",
         "device":"PC","clientIdentifier":"$id","createdAt":"2024-02-01T10:00:00Z","lastSeenAt":"2026-12-20T17:59:00Z",
         "provides":"$provides","ownerId":null,"sourceTitle":null,"publicAddress":"203.0.113.9",
         "accessToken":${token?.let { "\"$it\"" }},"owned":$owned,"home":false,"synced":false,"relay":true,
         "presence":true,"httpsRequired":false,"publicAddressMatches":true,"dnsRebindingProtection":false,
         "natLoopbackSupported":true,"connections":[${connections.joinToString()}]}"""

    /** plex.tv for an account with these [resources]. */
    private fun account(vararg resources: String): (Request) -> Response? = { request ->
        when (request.path) {
            "/api/v2/resources" -> json(resources.joinToString(prefix = "[", postfix = "]"))
            "/api/v2/user" -> json("""{"id":55512,"uuid":"a1b2","username":"robin_k","title":"robin_k","friendlyName":"Robin"}""")
            else -> null
        }
    }

    private fun identity(id: String) =
        container(""""size":0,"claimed":true,"machineIdentifier":"$id","version":"1.42.2.10156-f737b826c"""")

    @Test
    fun `only servers are listed out of everything on the account`() = runBlocking<Unit> {
        onPlexTv = account(
            resource("Home", "machine-1", connection("http://127.0.0.1:32400", local = true)),
            resource("Phone", "phone-1", provides = "client,player,pubsub-player"),
            resource("Browser", "web-1", provides = ""),
            resource("A friend's", "machine-2", provides = "client, server", token = "friend-token", owned = false),
            resource("No way in", "machine-3", token = null),
        )
        val servers = api.servers("account-token")
        assertThat(servers.map { it.name }).containsExactly("Home", "A friend's").inOrder()
        assertThat(servers.map { it.id }).containsExactly("machine-1", "machine-2").inOrder()
        assertThat(servers.map { it.accessToken }).containsExactly("server-token", "friend-token").inOrder()
        assertThat(servers.map { it.owned }).containsExactly(true, false).inOrder()
        with(servers[0].connections.single()) {
            assertThat(uri).isEqualTo("http://127.0.0.1:32400")
            assertThat(address).isEqualTo("127.0.0.1")
            assertThat(port).isEqualTo(32400)
            assertThat(local).isTrue()
            assertThat(relay).isFalse()
        }
        val request = plexTv.requests.single()
        assertThat(request.query).containsExactly("includeHttps", "1", "includeRelay", "1", "includeIPv6", "1")
        assertThat(request.headers["x-plex-token"]).isEqualTo("account-token")
    }

    @Test
    fun `the address at home wins over a quicker relay, and nobody is sent a token to find out`() = runBlocking<Unit> {
        val relay = FakeHttpServer { identity("machine-1") }
        onServer = { Thread.sleep(300); identity("machine-1") }
        onPlexTv = account(
            resource("Home", "machine-1", connection(relay.url, relay = true), connection(server.url, local = true)),
        )
        val login = relay.use { api.connect("account-token", api.servers("account-token").single()) }

        assertThat(login.url).isEqualTo(server.url)
        assertThat(login.serverName).isEqualTo("Home")
        assertThat(login.serverId).isEqualTo("machine-1")
        assertThat(login.userId).isEqualTo("55512")
        assertThat(login.userName).isEqualTo("Robin")
        assertThat(login.token).isEqualTo("server-token")
        assertThat(login.accountToken).isEqualTo("account-token")
        assertThat(relay.requests).isNotEmpty()
        (server.requests + relay.requests).forEach {
            assertThat(it.path).isEqualTo("/identity")
            assertThat(it.headers).doesNotContainKey("x-plex-token")
        }
    }

    @Test
    fun `an address where another server answers is passed over`() = runBlocking<Unit> {
        val stranger = FakeHttpServer { identity("machine-of-a-neighbour") }
        onServer = { identity("machine-1") }
        onPlexTv = account(
            resource("Home", "machine-1", connection(stranger.url, local = true), connection(server.url, relay = true)),
        )
        val login = stranger.use { api.connect("account-token", api.servers("account-token").single()) }
        assertThat(stranger.requests).isNotEmpty()
        assertThat(login.url).isEqualTo(server.url)
    }

    @Test
    fun `a sign-in doesn't fail for want of the account's name`() = runBlocking<Unit> {
        onServer = { identity("machine-1") }
        val home = resource("Home", "machine-1", connection(server.url, local = true))
        onPlexTv = { if (it.path == "/api/v2/user") json("", code = 500) else account(home)(it) }
        val login = api.connect("account-token", api.servers("account-token").single())
        assertThat(login.url).isEqualTo(server.url)
        assertThat(login.userName).isNull()
    }

    @Test
    fun `a server that is off and one that is starting up are told apart`() = runBlocking<Unit> {
        val off = FakeHttpServer { null!! }.also { it.close() }
        onPlexTv = account(resource("Home", "machine-1", connection(off.url, local = true)))
        val dead = api.servers("account-token").single()
        assertThat(failure<IOException> { api.connect("account-token", dead) }).hasMessageThat().contains("Couldn't reach Home")

        onPlexTv = account(resource("Home", "machine-1", connection(server.url, local = true)))
        onServer = { startingUp }
        val waking = api.servers("account-token").single()
        assertThat(failure<PlexException> { api.connect("account-token", waking) }).hasMessageThat().contains("still starting up")
    }

    @Test
    fun `a server that moved is found again, with the token it takes now`() = runBlocking<Unit> {
        onServer = { identity("machine-1") }
        onPlexTv = account(
            resource("Another", "machine-2", connection("http://127.0.0.1:9", local = true)),
            resource("Home", "machine-1", connection(server.url, local = true), token = "newer-token"),
        )
        val saved = source.copy(url = "http://192.168.1.50:32400")
        assertThat(api.findAgain(saved)).isEqualTo(saved.copy(url = server.url, authToken = "newer-token"))
        assertThat(plexTv.requests.single().headers["x-plex-token"]).isEqualTo("account-token")
    }

    @Test
    fun `a server that can't be found again is null, and a refused account says so`() = runBlocking<Unit> {
        // Taken away from the account.
        onPlexTv = account(resource("Another", "machine-2", connection(server.url, local = true)))
        assertThat(api.findAgain(source)).isNull()
        // Still on it, but not answering as itself.
        onServer = { identity("machine-2") }
        onPlexTv = account(resource("Home", "machine-1", connection(server.url, local = true)))
        assertThat(api.findAgain(source)).isNull()
        // plex.tv in trouble.
        onPlexTv = { json("", code = 503) }
        assertThat(api.findAgain(source)).isNull()
        // Nothing to ask with.
        assertThat(api.findAgain(source.copy(accountToken = null))).isNull()
        assertThat(api.findAgain(source.copy(serverId = null))).isNull()

        onPlexTv = { json("""{"errors":[{"code":1001,"message":"User could not be authenticated","status":401}]}""", code = 401) }
        failure<ServerSignInException> { api.findAgain(source) }
    }

    // ---- Libraries ----

    @Test
    fun `film and show libraries are listed, and music, photos and loose videos are not`() = runBlocking<Unit> {
        val sections = """"size":7,"allowSync":false,"title1":"Plex Library","Directory":[
            {"key":"1","type":"movie","title":"Films","agent":"tv.plex.agents.movie","scanner":"Plex Movie","hidden":0},
            {"key":"3","type":"artist","title":"Music","agent":"tv.plex.agents.music","scanner":"Plex Music","hidden":0},
            {"key":2,"type":"show","title":"TV","agent":"tv.plex.agents.series","scanner":"Plex TV Series","hidden":0},
            {"key":"4","type":"photo","title":"Photos","agent":"com.plexapp.agents.none","scanner":"Plex Photo Scanner"},
            {"key":"5","type":"movie","title":"Home videos","agent":"com.plexapp.agents.none","scanner":"Plex Video Files Scanner"},
            {"key":"6","type":"movie","title":"Old reels","agent":"com.plexapp.agents.none","scanner":"Plex Movie"},
            {"key":"8","type":"movie","title":"Nothing yet","agent":"com.plexapp.agents.none","scanner":"Plex Movie"}]"""
        onServer = { request ->
            when (request.path) {
                "/library/sections" -> container(sections)
                "/library/sections/5/all" -> metadata(title(501, ""","type":"movie","subtype":"clip""""))
                "/library/sections/6/all" -> metadata(title(601, ""","type":"movie""""))
                "/library/sections/8/all" -> container(""""size":0,"totalSize":0""")
                else -> null
            }
        }
        val libraries = api.libraries(source)
        assertThat(libraries.map { it.id }).containsExactly("1", "2", "6").inOrder()
        assertThat(libraries.map { it.name }).containsExactly("Films", "TV", "Old reels").inOrder()
        assertThat(libraries.map { it.kind })
            .containsExactly(StreamKind.MOVIE, StreamKind.SERIES, StreamKind.MOVIE).inOrder()
        assertThat(libraries.map { it.sourceId }.toSet()).containsExactly(7L)
        assertThat(libraries.map { it.sortIndex }).isInStrictOrder()
        // A list that isn't asked for by the page can come back cut short.
        assertThat(server.requests.first().headers).containsKey("x-plex-container-size")
        // One item is enough to tell.
        server.requests.filter { it.path.endsWith("/all") }.forEach {
            assertThat(it.headers["x-plex-container-size"]).isEqualTo("1")
        }
    }

    // ---- Long lists ----

    /** Serves [count] films by the page. [total] is what the server claims there are; null keeps it quiet. */
    private fun library(count: Int, total: Int?): (Request) -> Response? = { request ->
        val start = request.headers.getValue("x-plex-container-start").toInt()
        val size = request.headers.getValue("x-plex-container-size").toInt()
        val rows = (start until minOf(start + size, count)).map { title(1000 + it) }
        val claim = total?.let { ""","totalSize":$it""" }.orEmpty()
        container(""""size":${rows.size},"offset":$start$claim,"Metadata":[${rows.joinToString()}]""")
    }

    private fun starts() = server.requests.map { it.headers.getValue("x-plex-container-start").toInt() }

    @Test
    fun `a long library is read page by page`() = runBlocking<Unit> {
        onServer = library(count = 450, total = 450)
        val page = api.movies(source, films)
        assertThat(page.items.map { it.streamId }).isEqualTo((1000 until 1450).map { "$it" })
        assertThat(starts()).containsExactly(0, 200, 400).inOrder()
        with(server.requests.first()) {
            assertThat(path).isEqualTo("/library/sections/1/all")
            assertThat(query).containsExactly("type", "1", "includeGuids", "1")
        }
    }

    @Test
    fun `a total that is missing or wrong neither cuts a list short nor reads it for ever`() = runBlocking<Unit> {
        for (total in listOf(null, 0, 20, 400, 401, 99_999)) {
            for (count in listOf(0, 1, 199, 200, 201, 400, 401)) {
                server.requests.clear()
                onServer = library(count, total)
                assertWithMessage("$count films, total $total").that(api.movies(source, films).items).hasSize(count)
                assertWithMessage("$count films, total $total").that(server.requests.size).isAtMost(4)
            }
        }
    }

    @Test
    fun `a server that ignores paging is not asked over and over`() = runBlocking<Unit> {
        // The same short list, whatever page is asked for.
        onServer = { container(""""size":3,"Metadata":[${title(1)},${title(2)},${title(3)}]""") }
        assertThat(api.movies(source, films).items.map { it.streamId }).containsExactly("1", "2", "3").inOrder()
        assertThat(server.requests).hasSize(2)
        // A long one, sent whole.
        server.requests.clear()
        val all = (1..350).joinToString { title(it) }
        onServer = { container(""""size":350,"totalSize":350,"Metadata":[$all]""") }
        assertThat(api.movies(source, films).items).hasSize(350)
        assertThat(server.requests).hasSize(1)
    }

    // ---- Films ----

    private val longTide = """
        {"ratingKey":"2052","key":"/library/metadata/2052","guid":"plex://movie/5d7768ba96b655001fdc0408","type":"movie",
         "studio":"Harbour Films","title":"The Long Tide","titleSort":"Long Tide","contentRating":"gb/12",
         "summary":"A lighthouse keeper finds a letter meant for somebody else.","rating":7.4,"audienceRating":8.1,
         "viewOffset":1325000,"lastViewedAt":1765900000,"year":2021,"thumb":"/library/metadata/2052/thumb/1700000500",
         "art":"/library/metadata/2052/art/1700000500","duration":6420999,"originallyAvailableAt":"2021-09-10",
         "addedAt":1700000000,"updatedAt":1700000500,
         "Media":[{"id":3001,"duration":6420999,"bitrate":9800,"width":1920,"height":804,"aspectRatio":2.35,
           "audioChannels":6,"audioCodec":"eac3","videoCodec":"h264","videoResolution":"1080","container":"mkv",
           "Part":[{"id":4001,"key":"/library/parts/4001/1700000000/file.mkv","duration":6420999,
             "file":"/films/The Long Tide (2021).mkv","size":7864320000,"container":"mkv"}]}],
         "Genre":[{"tag":"Drama"},{"tag":"Mystery"}],"Country":[{"tag":"Portugal"}],"Director":[{"tag":"Ines Duarte"}],
         "Role":[{"tag":"Tom Arkwright"},{"tag":"Ada Nwosu"}],
         "Guid":[{"id":"imdb://tt7654321"},{"id":"tmdb://765432"},{"id":"tvdb://98765"}]}"""

    @Test
    fun `a film carries everything the app shows`() = runBlocking<Unit> {
        onServer = { metadata(longTide) }
        val film = api.movies(source, films).items.single()
        assertThat(film.sourceId).isEqualTo(7)
        assertThat(film.streamId).isEqualTo("2052")
        assertThat(film.name).isEqualTo("The Long Tide")
        assertThat(film.categoryId).isEqualTo("1")
        assertThat(film.streamUrl).isEqualTo("${server.url}/library/parts/4001/1700000000/file.mkv")
        assertThat(film.containerExtension).isEqualTo("mkv")
        assertThat(film.posterUrl).isEqualTo("${server.url}/library/metadata/2052/thumb/1700000500")
        assertThat(film.backdropUrl).isEqualTo("${server.url}/library/metadata/2052/art/1700000500")
        assertThat(film.rating).isEqualTo(8.1)
        assertThat(film.year).isEqualTo(2021)
        assertThat(film.plot).isEqualTo("A lighthouse keeper finds a letter meant for somebody else.")
        assertThat(film.durationSeconds).isEqualTo(6420)
        assertThat(film.genre).isEqualTo("Drama, Mystery")
        assertThat(film.cast).isEqualTo("Tom Arkwright, Ada Nwosu")
        assertThat(film.director).isEqualTo("Ines Duarte")
        assertThat(film.tmdbId).isEqualTo("765432")
        assertThat(film.imdbId).isEqualTo("tt7654321")
        assertThat(film.addedMillis).isEqualTo(1_700_000_000_000)
    }

    @Test
    fun `a film with next to nothing known about it is still a film`() = runBlocking<Unit> {
        onServer = {
            metadata(
                """{"ratingKey":12,"title":"Untitled reel","rating":6.5,"originallyAvailableAt":"1968-05-01","summary":"",
                    "thumb":"https://images.example.com/12.jpg",
                    "Media":[{"Part":[{"key":"/library/parts/12/0/file.avi","duration":600000}]}]}""",
                """{"ratingKey":"13","title":"Off the air","Media":[{"container":"mpegts","Part":[{"key":"/library/parts/13/0/file"}]}]}""",
            )
        }
        val (reel, offAir) = api.movies(source, films).items
        assertThat(reel.streamId).isEqualTo("12")
        assertThat(reel.rating).isEqualTo(6.5)
        assertThat(reel.year).isEqualTo(1968)
        assertThat(reel.durationSeconds).isEqualTo(600)
        assertThat(reel.containerExtension).isEqualTo("avi")
        // Some artwork is on Plex's own site and comes with its whole address.
        assertThat(reel.posterUrl).isEqualTo("https://images.example.com/12.jpg")
        listOf(reel.plot, reel.backdropUrl, reel.genre, reel.cast, reel.director, reel.tmdbId, reel.imdbId)
            .forEach { assertThat(it).isNull() }
        assertThat(reel.addedMillis).isEqualTo(0)
        // The app names a download after this.
        assertThat(offAir.containerExtension).isEqualTo("ts")
    }

    @Test
    fun `the sharpest version is the one played, then the one with the higher bitrate`() = runBlocking<Unit> {
        fun best(vararg versions: String): String {
            onServer = { metadata("""{"ratingKey":"9","title":"Nine","Media":[${versions.joinToString()}]}""") }
            return runBlocking { api.movies(source, films) }.items.single().streamUrl.removePrefix(server.url)
        }
        fun sized(path: String, width: Int, height: Int) =
            """{"width":$width,"height":$height,"Part":[{"key":"$path"}]}"""

        assertThat(best(media("/phone", "480", 1500), media("/hd", "1080", 9000), media("/uhd", "4k", 25000))).isEqualTo("/uhd")
        assertThat(best(media("/dvd", "576", 6000), media("/tv", "720p", 4000), media("/sd", "sd", 9000))).isEqualTo("/tv")
        assertThat(best(media("/small", "1080", 4000), media("/large", "1080", 12000))).isEqualTo("/large")
        assertThat(best(media("/one", "1080", 4000), media("/two", "1080", 4000))).isEqualTo("/one")
        // Without a label the size decides. A widescreen picture has fewer lines and is no less sharp.
        assertThat(best(sized("/tv", 1280, 720), sized("/wide", 1920, 804), sized("/dvd", 720, 576))).isEqualTo("/wide")
        // Only one file can be played, so half a film in 4K loses to a whole one.
        val discs = """{"videoResolution":"4k","bitrate":40000,"Part":[{"key":"/disc1"},{"key":"/disc2"}]}"""
        assertThat(best(discs, media("/whole", "720", 3000))).isEqualTo("/whole")
        assertThat(best(discs)).isEqualTo("/disc1")
    }

    @Test
    fun `rows that can't be used are left out and the rest kept`() = runBlocking<Unit> {
        onServer = {
            metadata(
                title(1), "null", "\"what\"", "{}",
                """{"ratingKey":"2","title":"No file"}""",
                """{"ratingKey":"3","title":"Empty file","Media":[{"Part":[]}]}""",
                """{"title":"No id","Media":[${media("/x")}]}""",
                """{"ratingKey":"5","Media":[${media("/x")}]}""",
                """{"ratingKey":{"odd":1},"title":[],"Media":"none"}""",
                title(6, ""","year":"soon","rating":"good","addedAt":null,"Genre":"Drama","Role":[1,{"tag":null},{"tag":"Ada Nwosu"}]"""),
            )
        }
        val items = api.movies(source, films).items
        assertThat(items.map { it.streamId }).containsExactly("1", "6").inOrder()
        assertThat(items[1].cast).isEqualTo("Ada Nwosu")
        assertThat(items[1].year).isNull()
    }

    @Test
    fun `ids are read from the list, or from what an old agent left`() = runBlocking<Unit> {
        onServer = {
            metadata(
                title(1, ""","guid":"plex://movie/5d77","Guid":[{"id":"tmdb://105"},{"id":"imdb://tt0000105"}]"""),
                title(2, ""","guid":"com.plexapp.agents.imdb://tt0000200?lang=en""""),
                title(3, ""","guid":"com.plexapp.agents.themoviedb://300?lang=en""""),
                title(4, ""","guid":"local://4""""),
            )
        }
        val items = api.movies(source, films).items
        assertThat(items.map { it.tmdbId }).containsExactly("105", null, "300", null).inOrder()
        assertThat(items.map { it.imdbId }).containsExactly("tt0000105", "tt0000200", null, null).inOrder()
    }

    @Test
    fun `where the user left each film comes along, and nothing is said of the rest`() = runBlocking<Unit> {
        onServer = {
            metadata(
                title(1, ""","duration":6000000"""),
                title(2, ""","duration":6000000,"viewOffset":1500000,"lastViewedAt":1765900000"""),
                title(3, ""","duration":6000000,"viewCount":2,"lastViewedAt":1765000000"""),
                title(4, ""","duration":6000000,"viewCount":1,"viewOffset":90000"""),
                title(5, ""","duration":6000000,"viewCount":0,"viewOffset":0"""),
            )
        }
        assertThat(api.movies(source, films).watched).containsExactly(
            ServerWatch("2", 1_500_000, 6_000_000, played = false, lastPlayedMillis = 1_765_900_000_000),
            ServerWatch("3", 0, 6_000_000, played = true, lastPlayedMillis = 1_765_000_000_000),
            ServerWatch("4", 90_000, 6_000_000, played = true, lastPlayedMillis = 0),
        ).inOrder()
    }

    // ---- Shows ----

    @Test
    fun `a show is listed without a watch state`() = runBlocking<Unit> {
        onServer = {
            metadata(
                """{"ratingKey":"300","key":"/library/metadata/300/children","type":"show","title":"Night Ferry","summary":"Nobody gets off.",
                    "audienceRating":"8.8","year":2019,"thumb":"/library/metadata/300/thumb/17","art":"/library/metadata/300/art/17",
                    "duration":2700000,"leafCount":20,"viewedLeafCount":7,"childCount":2,"viewCount":7,"lastViewedAt":1765900000,
                    "addedAt":1650000000,"Genre":[{"tag":"Thriller"}],"Role":[{"tag":"Ada Nwosu"}],
                    "Guid":[{"id":"imdb://tt0000300"},{"id":"tmdb://3003"}]}""",
            )
        }
        val page = api.series(source, shows)
        assertThat(page.watched).isEmpty()
        val show = page.items.single()
        assertThat(show.sourceId).isEqualTo(7)
        assertThat(show.seriesId).isEqualTo("300")
        assertThat(show.name).isEqualTo("Night Ferry")
        assertThat(show.categoryId).isEqualTo("2")
        assertThat(show.posterUrl).isEqualTo("${server.url}/library/metadata/300/thumb/17")
        assertThat(show.backdropUrl).isEqualTo("${server.url}/library/metadata/300/art/17")
        assertThat(show.rating).isEqualTo(8.8)
        assertThat(show.year).isEqualTo(2019)
        assertThat(show.plot).isEqualTo("Nobody gets off.")
        assertThat(show.genre).isEqualTo("Thriller")
        assertThat(show.cast).isEqualTo("Ada Nwosu")
        assertThat(show.imdbId).isEqualTo("tt0000300")
        assertThat(show.tmdbId).isEqualTo("3003")
        assertThat(show.addedMillis).isEqualTo(1_650_000_000_000)
        with(server.requests.single()) {
            assertThat(path).isEqualTo("/library/sections/2/all")
            assertThat(query["type"]).isEqualTo("2")
        }
    }

    @Test
    fun `all of a show's episodes come from one list, specials in season 0`() = runBlocking<Unit> {
        onServer = {
            metadata(
                title(311, ""","type":"episode","parentIndex":0,"index":1,"summary":"How it was made.""""),
                title(
                    321,
                    ""","type":"episode","parentIndex":1,"index":1,"duration":2700000,"thumb":"/library/metadata/321/thumb/17",
                        "parentThumb":"/library/metadata/320/thumb/17","viewCount":1,"lastViewedAt":1765900000""",
                ),
                title(322, ""","type":"episode","parentIndex":"1","index":"2","viewOffset":60000,"duration":2700000"""),
                title(331, ""","type":"episode","parentIndex":2,"index":1"""),
            )
        }
        val page = api.episodes(source, "300")
        assertThat(server.requests.single().path).isEqualTo("/library/metadata/300/allLeaves")
        assertThat(page.items.map { it.season to it.episodeNumber })
            .containsExactly(0 to 1, 1 to 1, 1 to 2, 2 to 1).inOrder()
        assertThat(page.items.map { it.seriesId }.toSet()).containsExactly("300")
        assertThat(page.items[0].plot).isEqualTo("How it was made.")
        with(page.items[1]) {
            assertThat(sourceId).isEqualTo(7)
            assertThat(episodeId).isEqualTo("321")
            assertThat(title).isEqualTo("Title 321")
            assertThat(durationSeconds).isEqualTo(2700)
            assertThat(stillUrl).isEqualTo("${server.url}/library/metadata/321/thumb/17")
            assertThat(streamUrl).isEqualTo("${server.url}/library/parts/321/1700000000/file.mkv")
        }
        assertThat(page.watched).containsExactly(
            ServerWatch("321", 0, 2_700_000, played = true, lastPlayedMillis = 1_765_900_000_000),
            ServerWatch("322", 60_000, 2_700_000, played = false, lastPlayedMillis = 0),
        ).inOrder()
    }

    @Test
    fun `shows in progress come from On Deck, which has films in it as well`() = runBlocking<Unit> {
        onServer = { request ->
            if (request.path != "/library/onDeck") null else metadata(
                """{"ratingKey":"31","type":"episode","grandparentRatingKey":"3","viewOffset":60000}""",
                """{"ratingKey":"9","type":"movie","viewOffset":60000}""",
                """{"ratingKey":"52","type":"episode","grandparentRatingKey":"5"}""",
                """{"ratingKey":"32","type":"episode","grandparentRatingKey":"3"}""",
            )
        }
        assertThat(api.showsInProgress(source)).containsExactly("3", "5").inOrder()
    }

    @Test
    fun `episodes without a number each get one of their own`() = runBlocking<Unit> {
        fun untitled(id: Int, more: String) = """{"ratingKey":"$id","Media":[${media("/$id")}]$more}"""
        onServer = {
            metadata(
                title(1, ""","parentIndex":2026,"originallyAvailableAt":"2026-03-01""""),
                title(2, ""","parentIndex":2026,"index":4"""),
                untitled(3, ""","parentIndex":2026,"index":-1,"originallyAvailableAt":"2026-03-03""""),
                untitled(4, ""","parentIndex":2026,"index":null"""),
                title(5, ""","parentIndex":0"""),
                title(6),
                title(7, ""","index":0"""),
            )
        }
        val episodes = api.episodes(source, "300").items
        assertThat(episodes.map { Triple(it.episodeId, it.season, it.episodeNumber) }).containsExactly(
            Triple("1", 2026, 5), Triple("2", 2026, 4), Triple("3", 2026, 6), Triple("4", 2026, 7),
            Triple("5", 0, 1),
            Triple("6", 1, 1), Triple("7", 1, 0),
        ).inOrder()
        assertThat(episodes[2].title).isEqualTo("Episode 6")
    }

    @Test
    fun `a season said once for the whole list counts for every episode in it`() = runBlocking<Unit> {
        onServer = { container(""""size":2,"totalSize":2,"parentIndex":3,"Metadata":[${title(1, ""","index":1""")},${title(2, ""","index":2""")}]""") }
        assertThat(api.episodes(source, "300").items.map { it.season to it.episodeNumber })
            .containsExactly(3 to 1, 3 to 2).inOrder()
    }

    // ---- Playing ----

    private fun marker(type: String, start: Any, end: Any) =
        """{"id":1025,"type":"$type","startTimeOffset":$start,"endTimeOffset":$end}"""

    @Test
    fun `intro and credits become skip times`() = runBlocking<Unit> {
        val markers = listOf(
            marker("credits", 2_580_000, 2_640_000), marker("credit", 2_650_000, 2_700_000),
            marker("intro", 61_000, 121_500), marker("commercial", 900_000, 960_000),
            marker("intro", 5_000, 5_000), marker("intro", "null", 9_000),
        )
        onServer = { metadata(title(321, ""","Marker":[${markers.joinToString()}]""")) }
        assertThat(api.playback(source, "321").skips).containsExactly(
            ServerSkip(SkipKind.INTRO, 61_000, 121_500),
            ServerSkip(SkipKind.CREDITS, 2_580_000, 2_640_000),
            ServerSkip(SkipKind.CREDITS, 2_650_000, 2_700_000),
        ).inOrder()
        with(server.requests.single()) {
            assertThat(path).isEqualTo("/library/metadata/321")
            assertThat(query).containsExactly("includeMarkers", "1")
        }
    }

    @Test
    fun `text subtitles in files of their own are offered, for the version that plays`() = runBlocking<Unit> {
        fun stream(id: Int, codec: String, more: String = ""","key":"/library/streams/$id"""") =
            """{"id":$id,"streamType":3,"codec":"$codec","language":"English","languageCode":"eng","displayTitle":"Track $id"$more}"""
        val streams = listOf(
            """{"id":1,"streamType":1,"codec":"h264","key":"/library/streams/1"}""",
            """{"id":2,"streamType":2,"codec":"aac","languageCode":"eng"}""",
            stream(10, "srt"), stream(11, "ass"), stream(12, "ssa"), stream(13, "vtt"),
            stream(14, "pgs"), stream(15, "vobsub"),
            stream(16, "srt", more = ""),
            stream(17, "SubRip", more = ""","key":"/library/streams/17","languageTag":"pt-BR""""),
        )
        onServer = {
            metadata(
                title(
                    5,
                    media = media("/small", "480") + """,{"videoResolution":"1080","Part":[{"key":"/large","Stream":[${streams.joinToString()}]}]}""",
                ),
            )
        }
        val subtitles = api.playback(source, "5").subtitles
        assertThat(subtitles.map { it.url to it.mimeType }).containsExactly(
            "${server.url}/library/streams/10?encoding=utf-8" to "application/x-subrip",
            "${server.url}/library/streams/11?encoding=utf-8" to "text/x-ssa",
            "${server.url}/library/streams/12?encoding=utf-8" to "text/x-ssa",
            "${server.url}/library/streams/13?encoding=utf-8" to "text/vtt",
            "${server.url}/library/streams/17?encoding=utf-8" to "application/x-subrip",
        ).inOrder()
        assertThat(subtitles.map { it.language }).containsExactly("eng", "eng", "eng", "eng", "pt-BR").inOrder()
        assertThat(subtitles[0].label).isEqualTo("Track 10")
    }

    @Test
    fun `there is an address where the server converts the title`() = runBlocking<Unit> {
        onServer = { metadata(title(5)) }
        val url = api.playback(source, "5").convertedUrl!!
        assertThat(url).startsWith("${server.url}/video/:/transcode/universal/start.m3u8?")
        with(url.toHttpUrl()) {
            assertThat(queryParameter("path")).isEqualTo("/library/metadata/5")
            assertThat(queryParameter("protocol")).isEqualTo("hls")
            assertThat(queryParameter("directPlay")).isEqualTo("0")
            assertThat(queryParameter("X-Plex-Client-Profile-Name")).isEqualTo("generic")
            assertThat(queryParameter("X-Plex-Client-Profile-Extra")).contains("videoCodec=h264&audioCodec=aac")
        }
        // Two viewers of one title must not end up in the same conversion.
        fun session(url: String) = url.toHttpUrl().queryParameter("transcodeSessionId")
        assertThat(session(url)).isNotEmpty()
        assertThat(session(api.playback(source, "5").convertedUrl!!)).isNotEqualTo(session(url))
        // Asking the server to decide would stop it handing out the file itself.
        assertThat(server.requests.map { it.path }.toSet()).containsExactly("/library/metadata/5")
    }

    @Test
    fun `the server is told what is playing`() = runBlocking<Unit> {
        onServer = { container(""""size":0""") }
        ServerEvent.entries.forEach { api.report(source, "321", "session-9", it, 61_000, 2_700_000) }
        assertThat(server.requests.map { it.query["state"] }).containsExactly("playing", "playing", "paused", "stopped").inOrder()
        server.requests.forEach {
            assertThat(it.method).isEqualTo("POST")
            assertThat(it.path).isEqualTo("/:/timeline")
            assertThat(it.query["ratingKey"]).isEqualTo("321")
            assertThat(it.query["key"]).isEqualTo("/library/metadata/321")
            assertThat(it.query["time"]).isEqualTo("61000")
            assertThat(it.query["duration"]).isEqualTo("2700000")
            assertThat(it.headers["x-plex-session-identifier"]).isEqualTo("session-9")
            assertThat(it.headers["x-plex-client-identifier"]).isEqualTo("device-1")
        }
        // A length the player doesn't know yet is left out, not sent as none at all.
        api.report(source, "321", "session-9", ServerEvent.START, -1, 0)
        assertThat(server.requests.last().query["time"]).isEqualTo("0")
        assertThat(server.requests.last().query).doesNotContainKey("duration")
    }

    @Test
    fun `a title is marked watched and not watched`() = runBlocking<Unit> {
        onServer = { Response(200) }
        api.setWatched(source, "321", watched = true)
        api.setWatched(source, "321", watched = false)
        assertThat(server.requests.map { it.method + " " + it.path })
            .containsExactly("PUT /:/scrobble", "PUT /:/unscrobble").inOrder()
        server.requests.forEach {
            assertThat(it.query).containsExactly("identifier", "com.plexapp.plugins.library", "key", "321")
        }
    }

    @Test
    fun `a server that only knows GET is asked that way`() = runBlocking<Unit> {
        onServer = { if (it.method == "GET") Response(200) else Response(405) }
        api.setWatched(source, "321", watched = true)
        api.report(source, "321", "session-9", ServerEvent.STOP, 5_000, 10_000)
        assertThat(server.requests.map { it.method + " " + it.path }).containsExactly(
            "PUT /:/scrobble", "GET /:/scrobble", "POST /:/timeline", "GET /:/timeline",
        ).inOrder()
        assertThat(server.requests.last().headers["x-plex-session-identifier"]).isEqualTo("session-9")
        // Neither way works: the title is gone, and that is worth saying.
        onServer = { null }
        failure<PlexException> { api.setWatched(source, "321", watched = true) }
    }

    // ---- When it goes wrong ----

    private val startingUp = Response(
        503,
        """{"Response":{"code":503,"title":"Maintenance","status":"Plex Media Server is currently running startup maintenance tasks."}}""",
    )

    /** Everything that can be asked of a server. */
    private val calls: Map<String, suspend () -> Unit> = mapOf(
        "check" to { api.check(source) },
        "libraries" to { api.libraries(source) },
        "movies" to { api.movies(source, films) },
        "series" to { api.series(source, shows) },
        "episodes" to { api.episodes(source, "300") },
        "playback" to { api.playback(source, "5") },
        "report" to { api.report(source, "5", "session-9", ServerEvent.PROGRESS, 1, 2) },
        "setWatched" to { api.setWatched(source, "5", true) },
    )

    @Test
    fun `check gives the server's name`() = runBlocking<Unit> {
        onServer = { container(""""size":25,"friendlyName":"Attic","machineIdentifier":"machine-1","version":"1.42.2.10156-f737b826c"""") }
        assertThat(api.check(source)).isEqualTo("Attic")
        // Its address has gone to another server since. That is one to look for again, not one to sign in to.
        onServer = { container(""""friendlyName":"Neighbour","machineIdentifier":"machine-2"""") }
        failure<IOException> { api.check(source) }
    }

    @Test
    fun `a refused token means signing in again`() {
        onServer = { Response(401, "<html><head><title>Unauthorized</title></head><body><h1>401 Unauthorized</h1></body></html>", "text/html") }
        calls.values.forEach { failure<ServerSignInException> { it() } }
        onPlexTv = { json("""{"errors":[{"code":1001,"message":"User could not be authenticated","status":401}]}""", code = 401) }
        failure<ServerSignInException> { api.servers("old-token") }
    }

    @Test
    fun `a server that is starting up is said to be`() {
        onServer = { startingUp }
        calls.forEach { (name, call) ->
            assertWithMessage(name).that(failure<PlexException> { call() }).hasMessageThat()
                .isEqualTo("Home is still starting up. Try again in a minute.")
        }
    }

    @Test
    fun `an answer that makes no sense is a failure, not an empty library`() {
        for (body in listOf("", "<html><body>Hello</body></html>", "[]", """{"Response":{}}""", """{"MediaContainer":""")) {
            onServer = { Response(200, body) }
            assertWithMessage(body).that(failure<PlexException> { api.movies(source, films) }).hasMessageThat().contains("couldn't read")
            assertWithMessage(body).that(failure<PlexException> { api.libraries(source) }).hasMessageThat().contains("couldn't read")
        }
    }

    @Test
    fun `a library that breaks off half way is a failure, not a shorter library`() {
        val whole = library(count = 450, total = 450)
        onServer = { if (it.headers["x-plex-container-start"] == "400") Response(500) else whole(it) }
        failure<PlexException> { api.movies(source, films) }
    }

    @Test
    fun `a server that isn't there is an IOException, and a timeout stays one`() {
        server.close()
        calls.forEach { (name, call) ->
            assertWithMessage(name).that(failure<IOException> { call() }).hasMessageThat().contains("Couldn't reach Home")
        }
        val slow = FakeHttpServer { Thread.sleep(2_000); Response(200) }
        val hasty = PlexApi(OkHttpClient.Builder().readTimeout(150, TimeUnit.MILLISECONDS).build(), device)
        slow.use { failure<InterruptedIOException> { hasty.check(source.copy(url = slow.url)) } }
        failure<IOException> { api.check(source.copy(url = "not an address")) }
    }

    @Test
    fun `giving up doesn't wait for the server`() = runBlocking<Unit> {
        onServer = { Thread.sleep(5_000); null }
        val began = System.nanoTime()
        assertThat(withTimeoutOrNull(200) { api.check(source) }).isNull()
        assertThat(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - began)).isLessThan(2_500)
    }

    // ---- The token ----

    @Test
    fun `no address handed out has the token in it, and every request has it in the header`() = runBlocking<Unit> {
        onServer = { request ->
            when (request.path) {
                "/" -> container(""""friendlyName":"Home","machineIdentifier":"machine-1"""")
                "/library/sections" -> container(""""Directory":[{"key":"1","type":"movie","title":"Films"},{"key":"2","type":"show","title":"TV"}]""")
                "/library/metadata/5" -> metadata(
                    title(5, media = """{"Part":[{"key":"/f.mkv","Stream":[{"streamType":3,"codec":"srt","key":"/library/streams/1"}]}]}"""),
                )
                else -> if (request.path.startsWith("/:/")) Response(200) else metadata(longTide)
            }
        }
        calls.values.forEach { it() }
        server.requests.forEach {
            assertWithMessage(it.path).that(it.headers["x-plex-token"]).isEqualTo("server-token")
            assertWithMessage(it.path).that(it.headers["accept"]).isEqualTo("application/json")
            assertWithMessage(it.path).that(it.query.toString()).doesNotContain("token")
        }
        val film = api.movies(source, films).items.single()
        val show = api.series(source, shows).items.single()
        val episode = api.episodes(source, "300").items.single()
        val playback = api.playback(source, "5")
        val handedOut = listOf(film.streamUrl, film.posterUrl, film.backdropUrl, show.posterUrl, show.backdropUrl) +
            listOf(episode.streamUrl, episode.stillUrl, playback.subtitles.single().url, playback.convertedUrl)
        handedOut.forEach {
            assertThat(it).startsWith(server.url)
            assertThat(it!!.lowercase()).doesNotContain("token")
        }
    }

    @Test
    fun `the token is not sent over plain http to an address outside the home`() {
        // Catches every request on its way out, so none of these leave this machine.
        val sent = CopyOnWriteArrayList<okhttp3.Request>()
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            sent += chain.request()
            throw IOException("caught")
        }.build()
        val api = PlexApi(http, device)

        val outside = source.copy(url = "http://203.0.113.9:32400")
        assertThat(failure<PlexException> { api.check(outside) }).hasMessageThat().contains("isn't encrypted")
        failure<PlexException> { api.movies(outside, films) }
        failure<PlexException> { api.setWatched(outside, "5", true) }
        assertThat(sent).isEmpty()

        // Encrypted, or inside the home, it does go.
        for (url in listOf("https://203-0-113-9.0123456789abcdef.plex.direct:32400", "http://192.168.1.50:32400")) {
            failure<IOException> { api.check(source.copy(url = url)) }
            assertThat(sent.last().url.toString()).isEqualTo("$url/")
            assertThat(sent.last().header("X-Plex-Token")).isEqualTo("server-token")
        }
    }

    @Test
    fun `a redirect is not followed, so the token stays with the server`() {
        val elsewhere = FakeHttpServer { Response(200) }
        onServer = { Response(302, headers = mapOf("Location" to "${elsewhere.url}/landed")) }
        elsewhere.use { calls.values.forEach { failure<PlexException> { it() } } }
        assertThat(elsewhere.requests).isEmpty()
    }
}
