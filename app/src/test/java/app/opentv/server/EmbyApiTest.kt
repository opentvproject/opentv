/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.server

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
import app.opentv.server.JellyfinTestServers.Companion.TOKEN
import app.opentv.server.JellyfinTestServers.Companion.USER
import app.opentv.server.JellyfinTestServers.Companion.calls
import app.opentv.server.JellyfinTestServers.Companion.channel
import app.opentv.server.JellyfinTestServers.Companion.done
import app.opentv.server.JellyfinTestServers.Companion.json
import app.opentv.server.JellyfinTestServers.Companion.last
import app.opentv.server.JellyfinTestServers.Companion.list
import app.opentv.server.JellyfinTestServers.Companion.sent
import app.opentv.server.JellyfinTestServers.Companion.status
import app.opentv.server.JellyfinTestServers.Companion.value
import app.opentv.testing.FakeHttpServer
import com.google.common.truth.Truth.assertThat
import java.time.Instant
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test

/** Where Emby differs from Jellyfin: other addresses, other ids, and its own way with skip times. */
class EmbyApiTest {

    @get:Rule
    val servers = JellyfinTestServers()

    private val api get() = servers.api

    private fun source(server: FakeHttpServer) = JellyfinTestServers.source(server, SourceKind.EMBY, path = "/emby")

    private val info = """{"LocalAddress":"http://192.168.1.5:8096","ServerName":"Attic","Version":"4.9.1.80","Id":"e1b2"}"""

    @Test
    fun `signing in works the same way, with Emby's own headers`() = runBlocking<Unit> {
        val server = servers.start { call, _ ->
            when (call) {
                "POST /emby/Users/AuthenticateByName" ->
                    json("""{"User":{"Name":"alex","ServerId":"e1b2","Id":"$USER"},"SessionInfo":{},"AccessToken":"$TOKEN","ServerId":"e1b2"}""")
                "GET /emby/System/Info/Public" -> json(info)
                else -> null
            }
        }
        val login = api.signIn(SourceKind.EMBY, "${server.url}/emby", "alex", "hunter2")
        assertThat(login.serverName).isEqualTo("Attic")
        assertThat(login.url).isEqualTo("${server.url}/emby")
        assertThat(login.token).isEqualTo(TOKEN)
        assertThat(login.userId).isEqualTo(USER)
        val headers = server.last("POST /emby/Users/AuthenticateByName").headers
        assertThat(headers["x-emby-authorization"]).startsWith("Emby Client=\"OpenTV\"")
        assertThat("x-emby-token" in headers).isFalse()
    }

    @Test
    fun `checking a login asks for the user by id`() = runBlocking<Unit> {
        val server = servers.start { call, _ ->
            when (call) {
                "GET /emby/System/Info/Public" -> json(info)
                "GET /emby/Users/$USER" -> json("""{"Name":"alex","Id":"$USER"}""")
                else -> null
            }
        }
        assertThat(api.check(source(server))).isEqualTo("Attic")
        assertThat(server.last("GET /emby/Users/$USER").headers["x-emby-token"]).isEqualTo(TOKEN)
        // Emby's addresses can't be made without the user's id.
        assertThrows(ServerSignInException::class.java) { runBlocking { api.check(source(server).copy(serverUserId = null)) } }
        val out = servers.start { call, _ -> if (call == "GET /emby/System/Info/Public") json(info) else status(401) }
        assertThrows(ServerSignInException::class.java) { runBlocking { api.check(source(out)) } }
    }

    @Test
    fun `libraries come from the user's own address`() = runBlocking<Unit> {
        val server = servers.start { call, request ->
            when (call) {
                "GET /emby/Users/$USER/Views" -> list(
                    """{"Name":"Films","Id":"4","Type":"CollectionFolder","CollectionType":"movies"}""",
                    """{"Name":"Shows","Id":"5","Type":"CollectionFolder","CollectionType":"tvshows"}""",
                    """{"Name":"Mixed","Id":"6","Type":"CollectionFolder"}""",
                    """{"Name":"Audiobooks","Id":"7","Type":"CollectionFolder","CollectionType":"audiobooks"}""",
                )
                "GET /emby/Users/$USER/Items" ->
                    if (request.query["IncludeItemTypes"] == "Series" && request.query["ParentId"] == "6") list("""{"Id":"9"}""") else list()
                else -> null
            }
        }
        assertThat(api.libraries(source(server)).map { it.name to it.kind }).containsExactly(
            "Films" to StreamKind.MOVIE, "Shows" to StreamKind.SERIES, "Mixed" to StreamKind.SERIES,
        ).inOrder()
    }

    @Test
    fun `a film's address has the file's own id in it`() = runBlocking<Unit> {
        val server = servers.start { call, _ ->
            if (call != "GET /emby/Users/$USER/Items") null else list(
                """{"Name":"Arrival","ServerId":"e1b2","Id":"1201","DateCreated":"2024-03-02T18:04:05.0000000Z","Container":"mkv","Type":"Movie",
                    "ProductionYear":2016,"RunTimeTicks":69780000000,"ProviderIds":{"Tmdb":"329865"},"ImageTags":{"Primary":"tp"},"BackdropImageTags":["tb"],
                    "MediaSources":[{"Id":"mediasource_1300","Container":"mp4","Name":"4K"},{"Id":"mediasource_1201","Container":"mkv","Name":"HD"}],
                    "UserData":{"PlaybackPositionTicks":0,"PlayCount":2,"Played":true,"LastPlayedDate":"2026-11-05T19:30:00.0000000Z"}}""",
                """{"Name":"Old","Id":"1202","MediaSources":[{"Id":"abc","Container":"avi"}]}""",
                """{"Name":"Unknown","Id":"1203"}""",
            )
        }
        val page = api.movies(source(server), FILMS)
        assertThat(page.items.map { it.streamUrl }).containsExactly(
            "${server.url}/emby/Videos/1201/stream.mkv?static=true&MediaSourceId=mediasource_1201",
            "${server.url}/emby/Videos/1202/stream.avi?static=true&MediaSourceId=abc",
            "${server.url}/emby/Videos/1203/stream?static=true",
        ).inOrder()
        assertThat(page.items.first().posterUrl).isEqualTo("${server.url}/emby/Items/1201/Images/Primary?MaxWidth=400&Tag=tp")
        assertThat(page.items.first().backdropUrl).isEqualTo("${server.url}/emby/Items/1201/Images/Backdrop/0?MaxWidth=1280&Tag=tb")
        assertThat(page.watched).containsExactly(
            ServerWatch("1201", 0, 6_978_000, played = true, lastPlayedMillis = Instant.parse("2026-11-05T19:30:00Z").toEpochMilli()),
        )
        val asked = server.requests.single().query
        assertThat(asked).containsAtLeast("ParentId", "lib-films", "Recursive", "true", "GroupItemsIntoCollections", "false", "StartIndex", "0")
        // Emby leaves out whatever isn't asked for.
        assertThat(asked["Fields"]!!.split(',')).containsAtLeast("MediaSources", "Container", "RunTimeTicks", "ProductionYear", "UserDataLastPlayedDate")
    }

    @Test
    fun `a long library is read to its end`() = runBlocking<Unit> {
        val server = servers.start { _, request ->
            val start = request.query.getValue("StartIndex").toInt()
            val rows = (start until minOf(start + request.query.getValue("Limit").toInt(), 450)).map { """{"Name":"Film $it","Id":"$it"}""" }
            list(*rows.toTypedArray(), total = 450)
        }
        assertThat(api.movies(source(server), FILMS).items).hasSize(450)
        assertThat(server.requests.size).isAtLeast(2)
    }

    @Test
    fun `episodes the server doesn't have are left out`() = runBlocking<Unit> {
        val server = servers.start { call, _ ->
            if (call != "GET /emby/Shows/77/Episodes") null else list(
                """{"Name":"Pilot","Id":"801","ParentIndexNumber":1,"IndexNumber":1,"Container":"mkv","MediaSources":[{"Id":"mediasource_801"}]}""",
                """{"Name":"Unaired","Id":"802","ParentIndexNumber":1,"IndexNumber":2,"LocationType":"Virtual"}""",
                """{"Name":"Special","Id":"803","ParentIndexNumber":0,"IndexNumber":1}""",
            )
        }
        val episodes = api.episodes(source(server), "77").items
        assertThat(episodes.map { Triple(it.episodeId, it.season, it.episodeNumber) })
            .containsExactly(Triple("801", 1, 1), Triple("803", 0, 1)).inOrder()
        assertThat(episodes.first().streamUrl).endsWith("/emby/Videos/801/stream.mkv?static=true&MediaSourceId=mediasource_801")
        assertThat(server.requests.single().query["UserId"]).isEqualTo(USER)
    }

    private fun chapter(at: Long, name: String, mark: String) = """{"StartPositionTicks":$at,"Name":"$name","MarkerType":"$mark","ChapterIndex":0}"""

    private val chapters = """"RunTimeTicks":30000000000,"Chapters":[${chapter(0, "Opening", "Chapter")},${chapter(600_000_000, "", "IntroStart")},
        ${chapter(1_500_000_000, "", "IntroEnd")},${chapter(28_000_000_000, "", "CreditsStart")}]"""

    private val playback = """{"MediaSources":[{"Id":"mediasource_801","Container":"mkv","SupportsTranscoding":true,
        "TranscodingUrl":"/videos/801/master.m3u8?DeviceId=device-1&MediaSourceId=mediasource_801&PlaySessionId=e5&api_key=$TOKEN",
        "MediaStreams":[{"Codec":"srt","Type":"Subtitle","Index":3,"Language":"eng","DisplayTitle":"English (SRT)","IsExternal":true,"IsTextSubtitleStream":true}]
        %s}],"PlaySessionId":"e5"}"""

    @Test
    fun `skip times are marks among the chapters`() = runBlocking<Unit> {
        val expected = listOf(ServerSkip(SkipKind.INTRO, 60_000, 150_000), ServerSkip(SkipKind.CREDITS, 2_800_000, 3_000_000))
        val onTitle = servers.start { call, _ ->
            when (call) {
                "GET /emby/Users/$USER/Items/801" -> json("""{"Id":"801","Name":"Pilot",$chapters}""")
                "POST /emby/Items/801/PlaybackInfo" -> json(playback.format(""))
                else -> null
            }
        }
        assertThat(api.playback(source(onTitle), "801").skips).isEqualTo(expected)

        val onFile = servers.start { call, _ -> if (call == "POST /emby/Items/801/PlaybackInfo") json(playback.format(",$chapters")) else null }
        assertThat(api.playback(source(onFile), "801").skips).isEqualTo(expected)

        // An intro that never ends is no use, and nor are credits in a title of unknown length.
        val half = servers.start { call, _ ->
            when (call) {
                "GET /emby/Users/$USER/Items/801" ->
                    json("""{"Id":"801","Chapters":[${chapter(0, "", "IntroStart")},${chapter(28_000_000_000, "", "CreditsStart")}]}""")
                "POST /emby/Items/801/PlaybackInfo" -> json(playback.format(""))
                else -> null
            }
        }
        assertThat(api.playback(source(half), "801").skips).isEmpty()
    }

    @Test
    fun `conversion and subtitle addresses stay under Emby's own path, without the login`() = runBlocking<Unit> {
        for (given in listOf(playback, playback.replace("/videos/801", "/emby/videos/801"))) {
            val server = servers.start { call, _ -> if (call == "POST /emby/Items/801/PlaybackInfo") json(given.format("")) else null }
            val result = api.playback(source(server), "801")
            assertThat(result.convertedUrl).isEqualTo(
                "${server.url}/emby/videos/801/master.m3u8?DeviceId=device-1&MediaSourceId=mediasource_801&PlaySessionId=e5",
            )
            assertThat(result.subtitles).containsExactly(
                ServerSubtitle("${server.url}/emby/Videos/801/mediasource_801/Subtitles/3/Stream.srt", "application/x-subrip", "eng", "English (SRT)"),
            )
        }
    }

    @Test
    fun `reports say what kind of progress it is, and which file`() = runBlocking<Unit> {
        val server = servers.start { call, _ ->
            if (call == "POST /emby/Items/801/PlaybackInfo") json(playback.format("")) else if (call.startsWith("POST /emby/Sessions")) done() else null
        }
        val home = source(server)
        // Not opened yet, so which file it is isn't known. Better nothing than a wrong id.
        api.report(home, "801", "mine", ServerEvent.START, 0, 0)
        assertThat("MediaSourceId" in server.last("POST /emby/Sessions/Playing").sent).isFalse()

        api.playback(home, "801")
        api.report(home, "801", "mine", ServerEvent.PROGRESS, 1_000, 0)
        val progress = server.last("POST /emby/Sessions/Playing/Progress").sent
        assertThat(progress.value("EventName")).isEqualTo("TimeUpdate")
        assertThat(progress.value("MediaSourceId")).isEqualTo("mediasource_801")
        assertThat(progress.value("PlayMethod")).isEqualTo("DirectPlay")
        api.report(home, "801", "mine", ServerEvent.PAUSE, 1_000, 0)
        assertThat(server.last("POST /emby/Sessions/Playing/Progress").sent.value("EventName")).isEqualTo("Pause")
        api.report(home, "801", "mine", ServerEvent.STOP, 2_000, 0)
        assertThat(server.last("POST /emby/Sessions/Playing/Stopped").sent.value("PositionTicks")).isEqualTo("20000000")
    }

    @Test
    fun `watched is marked under the user`() = runBlocking<Unit> {
        val server = servers.start { call, _ -> if (call.endsWith("/emby/Users/$USER/PlayedItems/801")) json("{}") else null }
        api.setWatched(source(server), "801", watched = true)
        api.setWatched(source(server), "801", watched = false)
        assertThat(server.calls()).containsExactly("POST /emby/Users/$USER/PlayedItems/801", "DELETE /emby/Users/$USER/PlayedItems/801").inOrder()
        assertThrows(JellyfinException::class.java) { runBlocking { api.setWatched(source(server), "nope", watched = true) } }
    }

    @Test
    fun `radio is told by its kind of media, and the guide by its own field names`() = runBlocking<Unit> {
        val server = servers.start { call, _ ->
            when (call) {
                "GET /emby/LiveTv/Channels" -> list(
                    """{"Name":"BBC One","Id":"31","Type":"TvChannel","MediaType":"Video","Number":"101"}""",
                    """{"Name":"Radio 4","Id":"32","Type":"TvChannel","MediaType":"Audio","ChannelNumber":"704"}""",
                )
                "GET /emby/LiveTv/Programs" ->
                    list("""{"Name":"News","Id":"9","ChannelId":"31","StartDate":"2026-12-22T22:00:00.0000000+00:00","EndDate":"2026-12-22T22:30:00.0000000+00:00"}""")
                else -> null
            }
        }
        val channels = api.liveChannels(source(server))
        assertThat(channels.map { Triple(it.name, it.number, it.radio) })
            .containsExactly(Triple("BBC One", 101, false), Triple("Radio 4", 704, true)).inOrder()
        assertThat(channels.first().streamUrl).isEqualTo("${server.url}/emby/LiveTv/Channels/31")
        val news = api.programmes(source(server), 3, 0, 1_000).single()
        assertThat(news.epgChannelId).isEqualTo("31")
        assertThat(news.startUtcMillis).isEqualTo(Instant.parse("2026-12-22T22:00:00Z").toEpochMilli())
        assertThat(server.last("GET /emby/LiveTv/Programs").query).containsAtLeast(
            "MinEndDate", "1970-01-01T00:00:00Z", "MaxStartDate", "1970-01-01T00:00:01Z", "UserId", USER,
        )
    }

    @Test
    fun `a channel plays at the address Emby gives, and closing it names the session too`() = runBlocking<Unit> {
        val server = servers.start { call, _ ->
            when (call) {
                "POST /emby/Items/31/PlaybackInfo" -> json(
                    """{"MediaSources":[{"Id":"s31","Container":"ts","SupportsDirectStream":true,"RequiresOpening":true,"OpenToken":"open"}],"PlaySessionId":"e9"}""",
                )
                "POST /emby/LiveStreams/Open" -> json(
                    """{"MediaSource":{"Id":"s31","Container":"ts","SupportsDirectStream":true,"LiveStreamId":"tuner_9",
                        "DirectStreamUrl":"/videos/31/stream.ts?MediaSourceId=s31&LiveStreamId=tuner_9&PlaySessionId=e9&api_key=$TOKEN"}}""",
                )
                "POST /emby/LiveStreams/Close" -> done()
                else -> null
            }
        }
        val url = api.liveUrl(source(server), channel("31"))!!
        assertThat(url).isEqualTo("${server.url}/emby/videos/31/stream.ts?MediaSourceId=s31&LiveStreamId=tuner_9&PlaySessionId=e9")
        assertThat(JellyfinApi.sessionId(url)).isEqualTo("e9")
        assertThat(server.last("POST /emby/Items/31/PlaybackInfo").sent.value("IsPlayback")).isEqualTo("true")
        // A number in Emby's documentation, so it is sent as one.
        assertThat(server.last("POST /emby/LiveStreams/Open").body).contains("\"ItemId\":31")

        api.closeLive(source(server), url)
        assertThat(server.last("POST /emby/LiveStreams/Close").query).containsExactly("LiveStreamId", "tuner_9", "PlaySessionId", "e9")
    }

    @Test
    fun `the token is in the header of every request and in none of the addresses`() = runBlocking<Unit> {
        val server = servers.start { call, _ ->
            when (call) {
                "GET /emby/Users/$USER/Items" -> list("""{"Name":"Arrival","Id":"1201","ImageTags":{"Primary":"tp"},"MediaSources":[{"Id":"m"}]}""")
                "POST /emby/Items/801/PlaybackInfo" -> json(playback.format(""))
                else -> null
            }
        }
        val film = api.movies(source(server), FILMS).items.single()
        val result = api.playback(source(server), "801")
        for (address in listOf(film.streamUrl, film.posterUrl, result.convertedUrl) + result.subtitles.map { it.url }) {
            assertThat(address).startsWith("${server.url}/emby/")
            assertThat(address).doesNotContain(TOKEN)
        }
        assertThat(server.requests).isNotEmpty()
        for (request in server.requests) {
            assertThat(request.headers["x-emby-token"]).isEqualTo(TOKEN)
            assertThat(request.query.values.joinToString()).doesNotContain(TOKEN)
        }
    }
}
