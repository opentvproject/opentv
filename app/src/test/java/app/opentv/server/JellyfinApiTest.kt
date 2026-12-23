/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.server

import app.opentv.data.model.Movie
import app.opentv.data.model.SkipKind
import app.opentv.data.model.SourceKind
import app.opentv.data.model.StreamKind
import app.opentv.data.remote.server.JellyfinApi
import app.opentv.data.remote.server.JellyfinException
import app.opentv.data.remote.server.ServerEvent
import app.opentv.data.remote.server.ServerSignInException
import app.opentv.data.remote.server.ServerSkip
import app.opentv.data.remote.server.ServerSubtitle
import app.opentv.data.remote.server.ServerWatch
import app.opentv.server.JellyfinTestServers.Companion.FILMS
import app.opentv.server.JellyfinTestServers.Companion.SHOWS
import app.opentv.server.JellyfinTestServers.Companion.TOKEN
import app.opentv.server.JellyfinTestServers.Companion.USER
import app.opentv.server.JellyfinTestServers.Companion.calls
import app.opentv.server.JellyfinTestServers.Companion.done
import app.opentv.server.JellyfinTestServers.Companion.json
import app.opentv.server.JellyfinTestServers.Companion.last
import app.opentv.server.JellyfinTestServers.Companion.list
import app.opentv.server.JellyfinTestServers.Companion.moved
import app.opentv.server.JellyfinTestServers.Companion.page
import app.opentv.server.JellyfinTestServers.Companion.sent
import app.opentv.server.JellyfinTestServers.Companion.source
import app.opentv.server.JellyfinTestServers.Companion.status
import app.opentv.server.JellyfinTestServers.Companion.value
import app.opentv.testing.FakeHttpServer
import com.google.common.truth.Truth.assertThat
import java.time.Instant
import java.util.concurrent.CountDownLatch
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test

/** Signing in to a Jellyfin server, reading its library, and playing from it. Live TV has a test of its own. */
class JellyfinApiTest {

    @get:Rule
    val servers = JellyfinTestServers()

    private val api get() = servers.api

    private fun millis(date: String) = Instant.parse(date).toEpochMilli()

    // ---- Signing in ----

    private val info = """{"LocalAddress":"http://192.168.1.5:8096","ServerName":"Living Room NAS","Version":"12.4.0",
        "ProductName":"Jellyfin Server","OperatingSystem":"","Id":"c0a80105","StartupWizardCompleted":true}"""

    private val login = """{"User":{"Name":"alex","ServerId":"c0a80105","Id":"$USER","HasPassword":true,
        "Policy":{"IsAdministrator":false,"EnableVideoPlaybackTranscoding":true}},
        "SessionInfo":{"Id":"s1","UserId":"$USER"},"AccessToken":"$TOKEN","ServerId":"c0a80105"}"""

    @Test
    fun `signing in gives everything needed to save the server`() = runBlocking<Unit> {
        val server = servers.start { call, _ ->
            when (call) {
                "POST /Users/AuthenticateByName" -> json(login)
                "GET /System/Info/Public" -> json(info)
                else -> null
            }
        }
        val result = api.signIn(SourceKind.JELLYFIN, server.url, " alex ", " pass word ")

        assertThat(result.serverName).isEqualTo("Living Room NAS")
        assertThat(result.serverId).isEqualTo("c0a80105")
        assertThat(result.url).isEqualTo(server.url)
        assertThat(result.userId).isEqualTo(USER)
        assertThat(result.userName).isEqualTo("alex")
        assertThat(result.token).isEqualTo(TOKEN)
        val request = server.last("POST /Users/AuthenticateByName")
        assertThat(request.sent.value("Username")).isEqualTo("alex")
        // A password is taken exactly as typed.
        assertThat(request.sent.value("Pw")).isEqualTo(" pass word ")
        assertThat(request.query).isEmpty()
        assertThat(request.headers["content-type"]).startsWith("application/json")
        assertThat(request.headers["authorization"]).isEqualTo(
            "MediaBrowser Client=\"OpenTV\", Device=\"Lounge%20TV\", DeviceId=\"device-1\", Version=\"0.16.0\"",
        )
    }

    @Test
    fun `a wrong password or a locked account is a refused login`() {
        for (code in listOf(401, 403)) {
            val server = servers.start { _, _ -> status(code) }
            val refusal = assertThrows(ServerSignInException::class.java) {
                runBlocking { api.signIn(SourceKind.JELLYFIN, server.url, "alex", "hunter2") }
            }
            assertThat(refusal.message).doesNotContain("hunter2")
        }
    }

    @Test
    fun `a server in trouble is not a refused login`() {
        val server = servers.start { _, _ -> status(500) }
        val failure = assertThrows(JellyfinException::class.java) {
            runBlocking { api.signIn(SourceKind.JELLYFIN, server.url, "alex", "hunter2") }
        }
        assertThat(failure).hasMessageThat().contains("having problems (HTTP 500)")
    }

    @Test
    fun `Quick Connect waits, then signs in once the code is approved`() = runBlocking<Unit> {
        var approved = false
        val server = servers.start { call, request ->
            when (call) {
                "GET /QuickConnect/Enabled" -> json("true")
                "POST /QuickConnect/Initiate" -> json("""{"Authenticated":false,"Secret":"s3cr3t","Code":"482913","DeviceId":"device-1"}""")
                "GET /QuickConnect/Connect" ->
                    if (request.query["secret"] == "s3cr3t") json("""{"Authenticated":$approved,"Secret":"s3cr3t","Code":"482913"}""") else null
                "POST /Users/AuthenticateWithQuickConnect" -> if (approved && request.sent.value("Secret") == "s3cr3t") json(login) else status(401)
                "GET /System/Info/Public" -> json(info)
                else -> null
            }
        }
        assertThat(api.quickConnectAvailable(server.url)).isTrue()
        val code = api.quickConnectStart(server.url)
        assertThat(code).isEqualTo(JellyfinApi.QuickConnect("482913", "s3cr3t"))
        assertThat(api.quickConnectPoll(server.url, code.secret)).isNull()
        assertThat(server.calls()).doesNotContain("POST /Users/AuthenticateWithQuickConnect")

        approved = true
        val result = api.quickConnectPoll(server.url, code.secret)
        assertThat(result?.token).isEqualTo(TOKEN)
        assertThat(result?.serverName).isEqualTo("Living Room NAS")
    }

    @Test
    fun `a Quick Connect code that ran out says so`() {
        val server = servers.start { _, _ -> null }
        assertThrows(JellyfinApi.QuickConnectExpiredException::class.java) {
            runBlocking { api.quickConnectPoll(server.url, "old") }
        }
    }

    @Test
    fun `Quick Connect is not offered where it is switched off or unknown`() = runBlocking<Unit> {
        val off = servers.start { call, _ -> if (call == "GET /QuickConnect/Enabled") json("false") else status(401) }
        assertThat(api.quickConnectAvailable(off.url)).isFalse()
        val failure = assertThrows(JellyfinException::class.java) { runBlocking { api.quickConnectStart(off.url) } }
        assertThat(failure).hasMessageThat().contains("switched off")

        val old = servers.start { _, _ -> null }
        assertThat(api.quickConnectAvailable(old.url)).isFalse()
    }

    @Test
    fun `an older server hands out its Quick Connect code to a plain request`() = runBlocking<Unit> {
        val server = servers.start { call, _ ->
            when (call) {
                "POST /QuickConnect/Initiate" -> status(405)
                "GET /QuickConnect/Initiate" -> json("""{"Authenticated":false,"Secret":"s","Code":"111222"}""")
                else -> null
            }
        }
        assertThat(api.quickConnectStart(server.url).code).isEqualTo("111222")
    }

    @Test
    fun `checking gives the server's name while the login holds, and a refusal once it doesn't`() = runBlocking<Unit> {
        var valid = true
        val server = servers.start { call, _ ->
            when (call) {
                "GET /System/Info/Public" -> json(info)
                "GET /Users/Me" -> if (valid) json("""{"Name":"alex","Id":"$USER"}""") else status(401)
                else -> null
            }
        }
        assertThat(api.check(source(server))).isEqualTo("Living Room NAS")
        valid = false
        assertThrows(ServerSignInException::class.java) { runBlocking { api.check(source(server)) } }
    }

    @Test
    fun `signing out tells the server, and doesn't mind if that fails`() = runBlocking<Unit> {
        val server = servers.start { call, _ -> if (call == "POST /Sessions/Logout") done() else null }
        api.signOut(source(server))
        assertThat(server.requests.single().headers["authorization"]).contains("Token=\"$TOKEN\"")

        server.close()
        api.signOut(source(server))
        api.signOut(source(server).copy(authToken = null))
    }

    // ---- The library ----

    private fun view(id: String, name: String, type: String?, kind: String = "CollectionFolder") =
        """{"Name":"$name","Id":"$id","Type":"$kind","IsFolder":true,"CollectionType":${type?.let { "\"$it\"" }}}"""

    @Test
    fun `only libraries of films and shows are listed`() = runBlocking<Unit> {
        val server = servers.start { call, request ->
            when (call) {
                "GET /UserViews" -> list(
                    view("f", "Films", "movies"),
                    view("m", "Music", "music"),
                    view("s", "Shows", "tvshows"),
                    view("x", "Everything", null),
                    view("h", "Only films", null),
                    view("p", "Papers", null),
                    view("c", "Collections", "boxsets"),
                    view("t", "Trailers", null, kind = "Channel"),
                    view("l", "Live TV", "livetv", kind = "UserView"),
                )
                "GET /Items" -> {
                    val has = when (request.query["parentId"]) {
                        "x" -> true
                        "h" -> request.query["includeItemTypes"] == "Movie"
                        else -> false
                    }
                    if (has) list("""{"Id":"1","Name":"One"}""", total = 40) else list()
                }
                else -> null
            }
        }
        val found = api.libraries(source(server))
        assertThat(found.map { Triple(it.name, it.kind, it.id) }).containsExactly(
            Triple("Films", StreamKind.MOVIE, "f"),
            Triple("Shows", StreamKind.SERIES, "s"),
            Triple("Everything", StreamKind.MOVIE, "x"),
            Triple("Everything", StreamKind.SERIES, "x"),
            Triple("Only films", StreamKind.MOVIE, "h"),
        ).inOrder()
        assertThat(found.map { it.sortIndex }).isInOrder()
        assertThat(found.map { it.sourceId }.distinct()).containsExactly(7L)
        assertThat(server.last("GET /UserViews").query["userId"]).isEqualTo(USER)
        // Only the libraries with no type are looked into, and only for whether there is anything there.
        assertThat(server.requests.filter { it.path == "/Items" }.map { it.query["parentId"] }.distinct()).containsExactly("x", "h", "p")
        assertThat(server.requests.filter { it.path == "/Items" }.all { it.query["limit"] == "1" }).isTrue()
    }

    @Test
    fun `an older server has its libraries in the old place`() = runBlocking<Unit> {
        val server = servers.start { call, _ -> if (call == "GET /Users/$USER/Views") list(view("f", "Films", "movies")) else null }
        assertThat(api.libraries(source(server)).map { it.name }).containsExactly("Films")
    }

    private val arrival = """{
        "Name":"Arrival","ServerId":"c0a80105","Id":"11aa","SortName":"arrival","DateCreated":"2024-03-02T18:04:05.1234567Z",
        "Container":"mov,mp4,m4a,3gp,3g2,mj2","PremiereDate":"2016-11-10T00:00:00.0000000Z","Overview":"Twelve ships land.",
        "CommunityRating":7.6,"RunTimeTicks":69780000000,"ProductionYear":2016,"IsFolder":false,"Type":"Movie",
        "ProviderIds":{"Tmdb":"329865","Imdb":"tt2543164"},"Genres":["Drama","Science Fiction"],
        "People":[
          {"Name":"Denis Villeneuve","Id":"p1","Role":"Director","Type":"Director"},
          {"Name":"Amy Adams","Id":"p2","Role":"Louise Banks","Type":"Actor"},
          {"Name":"Robert Downey, Jr.","Id":"p3","Role":"Nobody","Type":"Actor"},
          {"Name":"Eric Heisserer","Id":"p4","Role":"Writer","Type":"Writer"}],
        "UserData":{"PlaybackPositionTicks":18000000000,"PlayCount":1,"IsFavorite":false,"LastPlayedDate":"2026-12-20T21:15:00.5Z","Played":false,"Key":"329865"},
        "VideoType":"VideoFile","ImageTags":{"Primary":"tagP","Logo":"tagL"},"BackdropImageTags":["tagB","tagC"],
        "LocationType":"FileSystem","MediaType":"Video"}"""

    @Test
    fun `a film comes with its details, its pictures and where the user left it`() = runBlocking<Unit> {
        val server = servers.start { call, _ -> if (call == "GET /Items") list(arrival) else null }
        val page = api.movies(source(server), FILMS)

        assertThat(page.items).containsExactly(
            Movie(
                sourceId = 7,
                streamId = "11aa",
                name = "Arrival",
                categoryId = "lib-films",
                posterUrl = "${server.url}/Items/11aa/Images/Primary?maxWidth=400&tag=tagP",
                rating = 7.6,
                year = 2016,
                plot = "Twelve ships land.",
                durationSeconds = 6978,
                containerExtension = "mp4",
                streamUrl = "${server.url}/Videos/11aa/stream.mp4?static=true&mediaSourceId=11aa",
                addedMillis = millis("2024-03-02T18:04:05.123Z"),
                backdropUrl = "${server.url}/Items/11aa/Images/Backdrop/0?maxWidth=1280&tag=tagB",
                cast = "Amy Adams, Robert Downey Jr.",
                genre = "Drama, Science Fiction",
                tmdbId = "329865",
                director = "Denis Villeneuve",
                imdbId = "tt2543164",
            ),
        )
        assertThat(page.watched).containsExactly(
            ServerWatch("11aa", positionMillis = 1_800_000, durationMillis = 6_978_000, played = false, lastPlayedMillis = millis("2026-12-20T21:15:00.5Z")),
        )
        val asked = server.requests.single().query
        assertThat(asked).containsAtLeast(
            "userId", USER, "parentId", "lib-films", "includeItemTypes", "Movie", "recursive", "true",
            "collapseBoxSetItems", "false", "startIndex", "0", "limit", "500",
        )
        assertThat(asked["fields"]!!.split(',')).containsExactly("Overview", "Genres", "People", "ProviderIds", "DateCreated")
    }

    @Test
    fun `a film the server knows little about is still there`() = runBlocking<Unit> {
        val server = servers.start { _, _ -> list("""{"Name":"Home video","Id":"22bb","Type":"Movie","PremiereDate":"1999-05-01T00:00:00Z"}""") }
        val film = api.movies(source(server), FILMS).items.single()
        assertThat(film.streamUrl).isEqualTo("${server.url}/Videos/22bb/stream?static=true&mediaSourceId=22bb")
        assertThat(film.containerExtension).isNull()
        assertThat(film.posterUrl).isNull()
        assertThat(film.backdropUrl).isNull()
        assertThat(film.cast).isNull()
        assertThat(film.genre).isNull()
        assertThat(film.durationSeconds).isNull()
        assertThat(film.addedMillis).isEqualTo(0)
        assertThat(film.year).isEqualTo(1999)
    }

    @Test
    fun `a row that makes no sense costs only itself`() = runBlocking<Unit> {
        val server = servers.start { _, _ ->
            list(
                "42", "null", "\"text\"", "[]", """{"Name":"No id"}""", """{"Id":"n1","Name":null}""", """{"Id":{},"Name":"Odd id"}""",
                """{"Id":"gone","Name":"Not here","LocationType":"Virtual"}""",
                """{"Id":"odd","Name":"Odd","Genres":"Drama","People":[1,{"Type":"Actor"}],"UserData":[],"RunTimeTicks":"long",
                    "ImageTags":[],"BackdropImageTags":{},"ProviderIds":"x","DateCreated":"yesterday","ProductionYear":{},"Container":"??"}""",
                arrival,
            )
        }
        val page = api.movies(source(server), FILMS)
        assertThat(page.items.map { it.name }).containsExactly("Odd", "Arrival").inOrder()
        assertThat(page.items.first().streamUrl).endsWith("/Videos/odd/stream?static=true&mediaSourceId=odd")
        assertThat(page.watched).hasSize(1)
    }

    /** A library of [count] films that gives at most [cap] at a time and says it has [total]. */
    private fun library(count: Int, cap: Int = Int.MAX_VALUE, total: Int = count, heedsStart: Boolean = true) = servers.start { _, request ->
        val start = if (heedsStart) request.query.getValue("startIndex").toInt() else 0
        val size = minOf(request.query.getValue("limit").toInt(), cap)
        val rows = (start until minOf(start + size, count)).map { """{"Name":"Film $it","Id":"id$it","Type":"Movie"}""" }
        list(*rows.toTypedArray(), total = total)
    }

    private fun ids(server: FakeHttpServer) = runBlocking { withTimeout(30_000) { api.movies(source(server), FILMS) } }.items.map { it.streamId }

    private fun starts(server: FakeHttpServer) = server.requests.map { it.query["startIndex"]!!.toInt() }

    @Test
    fun `a long library is read to its end, a page at a time`() {
        val server = library(1100)
        assertThat(ids(server)).isEqualTo((0 until 1100).map { "id$it" })
        assertThat(starts(server)).containsExactly(0, 500, 1000).inOrder()
    }

    @Test
    fun `a server that sends fewer at a time than asked for is read to the end as well`() {
        val server = library(250, cap = 100)
        assertThat(ids(server)).hasSize(250)
        assertThat(starts(server)).containsExactly(0, 100, 200).inOrder()
    }

    @Test
    fun `a wrong count neither cuts a library short nor goes on for ever`() {
        assertThat(ids(library(700, total = 0))).hasSize(700)
        assertThat(ids(library(700, total = 500))).hasSize(700)
        assertThat(ids(library(700, total = 1_000_000))).hasSize(700)
        assertThat(ids(library(500, total = 500))).hasSize(500)
        assertThat(ids(library(0, total = 9))).isEmpty()
    }

    @Test
    fun `a server that ignores where to start isn't asked for ever`() {
        val server = library(5000, heedsStart = false)
        assertThat(ids(server)).hasSize(500)
        assertThat(server.requests).hasSize(2)
    }

    @Test
    fun `a show comes with its details and no watch state`() = runBlocking<Unit> {
        val server = servers.start { call, _ ->
            if (call != "GET /Items") null else list(
                """{"Name":"Severance","Id":"55ee","Type":"Series","DateCreated":"2025-01-17T09:00:00Z","ProductionYear":2022,
                    "Overview":"Work and life, cut apart.","CommunityRating":8.4,"Genres":["Drama","Mystery"],
                    "ProviderIds":{"imdb":"tt11280740","TMDB":"95396","Tvdb":"371980"},
                    "People":[{"Name":"Adam Scott","Type":"Actor"},{"Name":"Britt Lower","Type":"Actor"},{"Name":"Adam Scott","Type":"Actor"}],
                    "UserData":{"UnplayedItemCount":3,"PlaybackPositionTicks":0,"Played":true},"ImageTags":{"Primary":"tp"},"BackdropImageTags":[]}""",
            )
        }
        val page = api.series(source(server), SHOWS)
        val show = page.items.single()
        assertThat(show.seriesId).isEqualTo("55ee")
        assertThat(show.categoryId).isEqualTo("lib-shows")
        assertThat(show.posterUrl).isEqualTo("${server.url}/Items/55ee/Images/Primary?maxWidth=400&tag=tp")
        assertThat(show.backdropUrl).isNull()
        assertThat(show.cast).isEqualTo("Adam Scott, Britt Lower")
        assertThat(show.tmdbId).isEqualTo("95396")
        assertThat(show.imdbId).isEqualTo("tt11280740")
        assertThat(show.addedMillis).isEqualTo(millis("2025-01-17T09:00:00Z"))
        assertThat(page.watched).isEmpty()
        assertThat(server.requests.single().query["includeItemTypes"]).isEqualTo("Series")
    }

    private fun episode(id: String, season: Int?, number: Int?, more: String = "") =
        """{"Name":"Ep $id","Id":"$id","Type":"Episode","SeriesId":"55ee","ParentIndexNumber":$season,"IndexNumber":$number,
            "Container":"mkv","RunTimeTicks":30000000000,"LocationType":"FileSystem"$more}"""

    @Test
    fun `episodes keep their numbers, and those without one don't collapse into each other`() = runBlocking<Unit> {
        val server = servers.start { call, _ ->
            if (call != "GET /Shows/55ee/Episodes") null else list(
                episode("s0", 0, 1),
                episode("extra1", 0, null),
                episode("e1", 1, 1, ""","Overview":"It begins.","ImageTags":{"Primary":"still"},"UserData":{"PlaybackPositionTicks":0,"Played":true,"LastPlayedDate":"2026-12-01T20:00:00Z"}"""),
                episode("lost1", 1, null),
                episode("e2", 1, 2, ""","UserData":{"PlaybackPositionTicks":6000000000,"Played":false}"""),
                episode("lost2", 1, null),
                episode("nowhere", null, null),
                episode("e3", 2, 1, ""","UserData":{"PlaybackPositionTicks":0,"Played":false}"""),
                """{"Name":"Not aired","Id":"missing","ParentIndexNumber":2,"IndexNumber":2,"LocationType":"Virtual"}""",
            )
        }
        val page = api.episodes(source(server), "55ee")
        assertThat(page.items.map { Triple(it.episodeId, it.season, it.episodeNumber) }).containsExactly(
            Triple("s0", 0, 1), Triple("extra1", 0, 2),
            Triple("e1", 1, 1), Triple("lost1", 1, 3), Triple("e2", 1, 2), Triple("lost2", 1, 4), Triple("nowhere", 1, 5),
            Triple("e3", 2, 1),
        ).inOrder()
        val first = page.items.first { it.episodeId == "e1" }
        assertThat(first.seriesId).isEqualTo("55ee")
        assertThat(first.title).isEqualTo("Ep e1")
        assertThat(first.plot).isEqualTo("It begins.")
        assertThat(first.durationSeconds).isEqualTo(3000)
        assertThat(first.stillUrl).isEqualTo("${server.url}/Items/e1/Images/Primary?maxWidth=480&tag=still")
        assertThat(first.streamUrl).isEqualTo("${server.url}/Videos/e1/stream.mkv?static=true&mediaSourceId=e1")
        assertThat(page.watched).containsExactly(
            ServerWatch("e1", 0, 3_000_000, played = true, lastPlayedMillis = millis("2026-12-01T20:00:00Z")),
            ServerWatch("e2", 600_000, 3_000_000, played = false, lastPlayedMillis = 0),
        ).inOrder()
        assertThat(server.requests.single().query["isMissing"]).isEqualTo("false")
    }

    @Test
    fun `shows left part-way and shows with a next episode are both in progress`() = runBlocking<Unit> {
        val server = servers.start { call, _ ->
            when (call) {
                "GET /UserItems/Resume" -> list("""{"Id":"e2","Type":"Episode","SeriesId":"one"}""", """{"Id":"odd","Type":"Episode"}""")
                "GET /Shows/NextUp" -> list("""{"Id":"e9","SeriesId":"two"}""", """{"Id":"e3","SeriesId":"one"}""")
                else -> null
            }
        }
        assertThat(api.showsInProgress(source(server))).containsExactly("one", "two").inOrder()
        assertThat(server.last("GET /UserItems/Resume").query).containsEntry("includeItemTypes", "Episode")
        assertThat(server.last("GET /Shows/NextUp").query).containsEntry("userId", USER)
    }

    @Test
    fun `an older server lists what is in progress in the old place`() = runBlocking<Unit> {
        val server = servers.start { call, _ ->
            when (call) {
                "GET /Users/$USER/Items/Resume" -> list("""{"Id":"e2","SeriesId":"one"}""")
                "GET /Shows/NextUp" -> list()
                else -> null
            }
        }
        assertThat(api.showsInProgress(source(server))).containsExactly("one")
    }

    // ---- Playing ----

    private fun playbackInfo(transcodingUrl: String?, supported: Boolean = true, streams: String = "") = """{"MediaSources":[
        {"Protocol":"File","Id":"11aa","Type":"Default","Container":"mkv","SupportsTranscoding":$supported,"SupportsDirectStream":false,
         "SupportsDirectPlay":false,"RequiresOpening":false,"MediaStreams":[{"Codec":"hevc","Type":"Video","Index":0,"IsExternal":false}$streams],
         "TranscodingUrl":${transcodingUrl?.let { "\"$it\"" }},"TranscodingSubProtocol":"hls"}],"PlaySessionId":"play-9"}"""

    private val transcoding = "/videos/11aa/master.m3u8?DeviceId=device-1&MediaSourceId=11aa&VideoCodec=h264&AudioCodec=aac" +
        "&PlaySessionId=play-9&ApiKey=$TOKEN&TranscodeReasons=VideoCodecNotSupported,%20AudioCodecNotSupported"

    @Test
    fun `the server's own conversion address is used, without the login in it`() = runBlocking<Unit> {
        val server = servers.start { call, _ -> if (call == "POST /Items/11aa/PlaybackInfo") json(playbackInfo(transcoding)) else null }
        val url = api.playback(source(server), "11aa").convertedUrl!!

        assertThat(url).startsWith("${server.url}/videos/11aa/master.m3u8?DeviceId=device-1&MediaSourceId=11aa&VideoCodec=h264")
        assertThat(url).doesNotContain(TOKEN)
        assertThat(url.lowercase()).doesNotContain("apikey")
        assertThat(JellyfinApi.sessionId(url)).isEqualTo("play-9")
        val asked = server.last("POST /Items/11aa/PlaybackInfo").sent
        assertThat(asked.value("UserId")).isEqualTo(USER)
        assertThat(asked.value("EnableDirectPlay")).isEqualTo("false")
        assertThat(asked.value("EnableDirectStream")).isEqualTo("false")
        assertThat(asked.value("EnableTranscoding")).isEqualTo("true")
        assertThat(asked["DeviceProfile"].toString()).contains(""""Protocol":"hls","Container":"ts","VideoCodec":"h264","AudioCodec":"aac"""")
    }

    @Test
    fun `a server under a path keeps that path in the conversion address, once`() = runBlocking<Unit> {
        for (given in listOf(transcoding, "/jellyfin$transcoding")) {
            val server = servers.start { call, _ -> if (call == "POST /jellyfin/Items/11aa/PlaybackInfo") json(playbackInfo(given)) else null }
            assertThat(api.playback(source(server, path = "/jellyfin"), "11aa").convertedUrl)
                .startsWith("${server.url}/jellyfin/videos/11aa/master.m3u8?")
        }
    }

    @Test
    fun `there is no conversion address for a user who may not convert`() = runBlocking<Unit> {
        val server = servers.start { call, _ ->
            if (call == "POST /Items/11aa/PlaybackInfo") json(playbackInfo(null, supported = false)) else null
        }
        assertThat(api.playback(source(server), "11aa").convertedUrl).isNull()
    }

    @Test
    fun `intro, recap and credits are read, and what isn't one of those is left`() = runBlocking<Unit> {
        val server = servers.start { call, _ ->
            when (call) {
                "POST /Items/11aa/PlaybackInfo" -> json(playbackInfo(null))
                "GET /MediaSegments/11aa" -> list(
                    """{"Id":"1","ItemId":"11aa","Type":"Recap","StartTicks":0,"EndTicks":300000000}""",
                    """{"Id":"2","ItemId":"11aa","Type":"Intro","StartTicks":300000000,"EndTicks":1200000000}""",
                    """{"Id":"3","ItemId":"11aa","Type":"Commercial","StartTicks":1300000000,"EndTicks":1400000000}""",
                    """{"Id":"4","ItemId":"11aa","Type":"Outro","StartTicks":25000000000,"EndTicks":26000000000}""",
                    """{"Id":"5","ItemId":"11aa","Type":"Intro","StartTicks":900000000,"EndTicks":900000000}""",
                )
                else -> null
            }
        }
        assertThat(api.playback(source(server), "11aa").skips).containsExactly(
            ServerSkip(SkipKind.RECAP, 0, 30_000),
            ServerSkip(SkipKind.INTRO, 30_000, 120_000),
            ServerSkip(SkipKind.CREDITS, 2_500_000, 2_600_000),
        ).inOrder()
    }

    @Test
    fun `a server that knows nothing of skip times still plays`() = runBlocking<Unit> {
        val server = servers.start { call, _ -> if (call == "POST /Items/11aa/PlaybackInfo") json(playbackInfo(transcoding)) else status(500) }
        val playback = api.playback(source(server), "11aa")
        assertThat(playback.skips).isEmpty()
        assertThat(playback.convertedUrl).isNotNull()
    }

    @Test
    fun `subtitle files beside the video are listed, and the ones inside it aren't`() = runBlocking<Unit> {
        val beside = """"IsExternal":true,"IsTextSubtitleStream":true"""
        val streams = listOf(
            """{"Codec":"subrip","Type":"Subtitle","Index":1,"Language":"eng","DisplayTitle":"English - SUBRIP - External",$beside}""",
            """{"Codec":"ass","Type":"Subtitle","Index":2,"Language":"jpn","Title":"Signs",$beside}""",
            """{"Codec":"webvtt","Type":"Subtitle","Index":3,$beside}""",
            """{"Codec":"ttml","Type":"Subtitle","Index":4,"Language":"fre",$beside}""",
            """{"Codec":"microdvd","Type":"Subtitle","Index":5,"Language":"pol",$beside}""",
            """{"Codec":"PGSSUB","Type":"Subtitle","Index":6,"IsExternal":true,"IsTextSubtitleStream":false}""",
            """{"Codec":"subrip","Type":"Subtitle","Index":7,"IsExternal":false,"IsTextSubtitleStream":true}""",
            """{"Codec":"subrip","Type":"Subtitle",$beside}""",
        ).joinToString("") { ",$it" }
        val server = servers.start { call, _ ->
            if (call == "POST /Items/11aa/PlaybackInfo") json(playbackInfo(null, streams = streams)) else null
        }
        val at = "${server.url}/Videos/11aa/11aa/Subtitles"
        assertThat(api.playback(source(server), "11aa").subtitles).containsExactly(
            ServerSubtitle("$at/1/Stream.srt", "application/x-subrip", "eng", "English - SUBRIP - External"),
            ServerSubtitle("$at/2/Stream.ass", "text/x-ssa", "jpn", "Signs"),
            ServerSubtitle("$at/3/Stream.vtt", "text/vtt", null, null),
            ServerSubtitle("$at/4/Stream.ttml", "application/ttml+xml", "fre", null),
            ServerSubtitle("$at/5/Stream.srt", "application/x-subrip", "pol", null),
        ).inOrder()
    }

    @Test
    fun `the server is told what is playing, from start to stop`() = runBlocking<Unit> {
        val server = servers.start { call, _ -> if (call.startsWith("POST /Sessions/Playing")) done() else null }
        val home = source(server)
        suspend fun tell(event: ServerEvent, at: Long) = api.report(home, "11aa", "mine-1", event, at, 6_978_000)
        tell(ServerEvent.START, 0)
        tell(ServerEvent.PROGRESS, 90_500)
        tell(ServerEvent.PAUSE, 91_000)
        tell(ServerEvent.STOP, -5)

        assertThat(server.calls()).containsExactly(
            "POST /Sessions/Playing", "POST /Sessions/Playing/Progress", "POST /Sessions/Playing/Progress", "POST /Sessions/Playing/Stopped",
        ).inOrder()
        val sent = server.requests.map { it.sent }
        for (body in sent) {
            assertThat(body.value("ItemId")).isEqualTo("11aa")
            assertThat(body.value("MediaSourceId")).isEqualTo("11aa")
            assertThat(body.value("PlaySessionId")).isEqualTo("mine-1")
        }
        // The server throws a position before the start back as an error.
        assertThat(sent.map { it.value("PositionTicks") }).containsExactly("0", "905000000", "910000000", "0").inOrder()
        assertThat(sent.map { it.value("IsPaused") }).containsExactly("false", "false", "true", null).inOrder()
        assertThat(sent.first().value("PlayMethod")).isEqualTo("DirectPlay")
        assertThat(sent.any { "EventName" in it }).isFalse()
    }

    @Test
    fun `a converted title is reported as one, so that stopping it ends the conversion`() = runBlocking<Unit> {
        val server = servers.start { call, _ ->
            if (call == "POST /Items/11aa/PlaybackInfo") json(playbackInfo(transcoding)) else if (call.startsWith("POST /Sessions")) done() else null
        }
        val session = JellyfinApi.sessionId(api.playback(source(server), "11aa").convertedUrl!!)!!
        api.report(source(server), "11aa", session, ServerEvent.START, 0, 0)
        api.report(source(server), "11aa", session, ServerEvent.STOP, 1_000, 0)
        assertThat(server.last("POST /Sessions/Playing").sent.value("PlayMethod")).isEqualTo("Transcode")
        assertThat(server.last("POST /Sessions/Playing/Stopped").sent.value("PlaySessionId")).isEqualTo("play-9")
    }

    @Test
    fun `a title is marked watched and not watched`() = runBlocking<Unit> {
        val server = servers.start { call, _ -> if (call.endsWith(" /UserPlayedItems/11aa")) json("""{"Played":true,"Key":"1"}""") else null }
        api.setWatched(source(server), "11aa", watched = true)
        api.setWatched(source(server), "11aa", watched = false)
        assertThat(server.calls()).containsExactly("POST /UserPlayedItems/11aa", "DELETE /UserPlayedItems/11aa").inOrder()
        assertThat(server.requests.map { it.query["userId"] }.distinct()).containsExactly(USER)

        val old = servers.start { call, _ -> if (call == "DELETE /Users/$USER/PlayedItems/11aa") json("{}") else null }
        api.setWatched(source(old), "11aa", watched = false)
        assertThat(old.calls().last()).isEqualTo("DELETE /Users/$USER/PlayedItems/11aa")
        assertThrows(JellyfinException::class.java) { runBlocking { api.setWatched(source(old), "gone", watched = true) } }
    }

    // ---- When things go wrong ----

    @Test
    fun `a refused token asks for a new login, whatever was being done`() {
        val server = servers.start { _, _ -> status(401) }
        val home = source(server)
        val calls = listOf<suspend () -> Unit>(
            { api.libraries(home) }, { api.movies(home, FILMS) }, { api.series(home, SHOWS) }, { api.episodes(home, "55ee") },
            { api.playback(home, "11aa") }, { api.report(home, "11aa", "s", ServerEvent.START, 0, 0) }, { api.setWatched(home, "11aa", true) },
            { api.liveChannels(home) }, { api.programmes(home, 1, 0, 1) }, { api.liveUrl(home, JellyfinTestServers.channel("c1")) },
        )
        for (call in calls) {
            val refusal = assertThrows(ServerSignInException::class.java) { runBlocking { call() } }
            assertThat(refusal).hasMessageThat().isEqualTo("Home doesn't accept this login any more. To sign in again, go to Settings, then Providers.")
        }
        assertThrows(ServerSignInException::class.java) { runBlocking { api.libraries(home.copy(authToken = null)) } }
    }

    @Test
    fun `an answer that isn't a list is not an empty library`() {
        for (answer in listOf(page(200, "<html>Sign in to continue</html>"), json("{}"), json("[]"), json(""), json("""{"Items":null}"""))) {
            val server = servers.start { _, _ -> answer }
            assertThrows(JellyfinException::class.java) { runBlocking { api.movies(source(server), FILMS) } }
            assertThrows(JellyfinException::class.java) { runBlocking { api.libraries(source(server)) } }
        }
    }

    @Test
    fun `what went wrong is put into words`() {
        fun words(server: FakeHttpServer) =
            assertThrows(JellyfinException::class.java) { runBlocking { api.movies(source(server), FILMS) } }
        assertThat(words(servers.start { _, _ -> page(503, "starting") })).hasMessageThat().contains("still starting up")
        assertThat(words(servers.start { _, _ -> status(403) })).hasMessageThat().contains("isn't allowed")
        assertThat(words(servers.start { _, _ -> status(404) }).code).isEqualTo(404)
        val off = servers.start { _, _ -> null }.apply { close() }
        assertThat(words(off)).hasMessageThat().startsWith("Couldn't connect to Home.")
    }

    @Test
    fun `the login doesn't follow a redirect`() {
        val elsewhere = servers.start { _, _ -> list() }
        val server = servers.start { _, _ -> moved("${elsewhere.url}/Items") }
        val failure = assertThrows(JellyfinException::class.java) { runBlocking { api.movies(source(server), FILMS) } }
        assertThat(failure).hasMessageThat().contains("moved to another address")
        assertThat(elsewhere.requests).isEmpty()
    }

    @Test
    fun `leaving the screen stops the download`() = runBlocking<Unit> {
        val stuck = CountDownLatch(1)
        val server = servers.start { _, _ ->
            stuck.await()
            list()
        }
        val reading = async { api.movies(source(server), FILMS) }
        try {
            withTimeout(20_000) {
                while (server.requests.isEmpty()) delay(10)
                reading.cancel()
                val ending = runCatching { reading.await() }.exceptionOrNull()
                assertThat(ending).isInstanceOf(CancellationException::class.java)
            }
        } finally {
            stuck.countDown()
        }
        assertThat(server.requests).hasSize(1)
    }

    @Test
    fun `the token is in the header of every request and in none of the addresses`() = runBlocking<Unit> {
        val server = servers.start { call, _ ->
            when (call) {
                "GET /UserViews" -> list(view("f", "Films", "movies"))
                "GET /Items" -> list(arrival)
                "GET /Shows/55ee/Episodes" -> list(episode("e1", 1, 1, ""","ImageTags":{"Primary":"still"}"""))
                "POST /Items/11aa/PlaybackInfo" -> json(
                    playbackInfo(transcoding, streams = """,{"Codec":"subrip","Type":"Subtitle","Index":1,"IsExternal":true,"IsTextSubtitleStream":true}"""),
                )
                else -> null
            }
        }
        val home = source(server)
        val films = api.movies(home, FILMS).items
        val shows = api.series(home, SHOWS).items
        val episodes = api.episodes(home, "55ee").items
        val playback = api.playback(home, "11aa")
        api.libraries(home)
        val addresses = films.flatMap { listOf(it.streamUrl, it.posterUrl, it.backdropUrl) } +
            shows.flatMap { listOf(it.posterUrl, it.backdropUrl) } + episodes.flatMap { listOf(it.streamUrl, it.stillUrl) } +
            playback.convertedUrl + playback.subtitles.map { it.url }
        assertThat(addresses).hasSize(9)
        for (address in addresses) {
            assertThat(address).startsWith(server.url)
            assertThat(address).doesNotContain(TOKEN)
        }
        assertThat(server.requests).isNotEmpty()
        for (request in server.requests) {
            assertThat(request.headers["authorization"]).startsWith("MediaBrowser Token=\"$TOKEN\"")
            assertThat(request.headers["user-agent"]).isEqualTo(home.userAgent)
            assertThat(request.query.values.joinToString()).doesNotContain(TOKEN)
        }
    }
}
