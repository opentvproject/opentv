/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.subtitles

import app.opentv.BuildConfig
import app.opentv.testing.FakeHttpServer
import app.opentv.testing.FakeHttpServer.Request
import app.opentv.testing.FakeHttpServer.Response
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import java.time.Instant
import kotlinx.coroutines.runBlocking
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.fail
import org.junit.Test

class OpenSubtitlesClientTest {
    private var answer: (Request) -> Response = { Response(500) }
    private val server = FakeHttpServer { answer(it) }
    private val pauses = mutableListOf<Long>()
    private val client = client(server.url)

    private fun client(address: String) =
        OpenSubtitlesClient(OkHttpClient(), OpenSubtitlesConfig("app-key", "$address/api/v1".toHttpUrl())) { pauses += it }

    @After fun close() = server.close()

    private val pass = SubtitlePass("token-1", null)
    private val film = SubtitleQuery("en", isMovie = true, imdbId = "tt0013442", tmdbId = "616", name = "Nosferatu", year = 1922)
    private val episode =
        SubtitleQuery("pt-br", isMovie = false, imdbId = "tt0944947", name = "Harbour Lights", year = 2011, season = 1, episode = 3)

    private fun problemOf(call: suspend () -> Unit): SubtitleException = runBlocking {
        try {
            call()
        } catch (e: SubtitleException) {
            return@runBlocking e
        }
        throw AssertionError("nothing went wrong")
    }

    private fun ticket(link: String) = SubtitleTicket(link.toHttpUrl(), null, null)

    // ---- Looking ------------------------------------------------------------------------------

    @Test fun `every request says which app it is`() = runBlocking<Unit> {
        answer = { Response(200, """{"data":[]}""") }
        client.search(film, pass)
        client.search(film, null)

        val (signedIn, guest) = server.requests
        assertThat(signedIn.headers["api-key"]).isEqualTo("app-key")
        assertThat(signedIn.headers["user-agent"]).isEqualTo("OpenTV v${BuildConfig.VERSION_NAME}")
        assertThat(signedIn.headers["authorization"]).isEqualTo("Bearer token-1")
        assertThat(guest.headers).doesNotContainKey("authorization")
    }

    @Test fun `a film is looked for by its number, without its letters and zeros`() = runBlocking<Unit> {
        answer = { Response(200, """{"data":[]}""") }
        client.search(film, null)
        client.search(film.copy(imdbId = null), null)

        assertThat(server.requests.map { it.path }.distinct()).containsExactly("/api/v1/subtitles")
        assertThat(server.requests[0].query).containsExactly("imdb_id", "13442", "languages", "en")
        assertThat(server.requests[1].query).containsExactly("tmdb_id", "616", "languages", "en")
    }

    @Test fun `a film without a number is looked for by name and year`() = runBlocking<Unit> {
        answer = { Response(200, """{"data":[]}""") }
        client.search(film.copy(imdbId = null, tmdbId = null, name = "The Cabinet of Dr. Caligari & Co"), null)

        assertThat(server.requests.single().query).containsExactly(
            "query", "the cabinet of dr. caligari & co", "type", "movie", "year", "1922", "languages", "en",
        )
    }

    @Test fun `an episode is looked for by its show's number and its own place`() = runBlocking<Unit> {
        answer = { Response(200, """{"data":[]}""") }
        client.search(episode, null)
        client.search(episode.copy(imdbId = null), null)

        assertThat(server.requests[0].query)
            .containsExactly("parent_imdb_id", "944947", "season_number", "1", "episode_number", "3", "languages", "pt-br")
        // Not the year: it would have to be the episode's own.
        assertThat(server.requests[1].query).containsExactly(
            "query", "harbour lights", "type", "episode", "season_number", "1", "episode_number", "3", "languages", "pt-br",
        )
    }

    /** Anything else is answered with a redirect, which makes two requests of one. */
    @Test fun `what is asked is in the order they like it in`() = runBlocking<Unit> {
        val asked = mutableListOf<List<String>>()
        val server = FakeHttpServer { asked += it.query.keys.toList(); Response(200, """{"data":[]}""") }
        server.use {
            client(server.url).search(episode.copy(imdbId = null), null)
            client(server.url).search(film.copy(imdbId = null, tmdbId = null), null)
        }
        for (names in asked) assertThat(names).isInOrder()
    }

    @Test fun `what is found is read, and what can't be used is left out`() = runBlocking<Unit> {
        answer = {
            Response(
                200,
                """{"total_count":6,"data":[
                {"id":"1","type":"subtitle","attributes":{"language":"en","download_count":697844,"new_download_count":80121,
                 "hearing_impaired":true,"fps":23.976,"ai_translated":false,"machine_translated":false,"foreign_parts_only":false,
                 "nb_cd":1,"release":" Nosferatu.1922.1080p.BluRay ",
                 "feature_details":{"feature_id":1,"year":1922,"title":"Nosferatu","movie_name":"1922 - Nosferatu"},
                 "files":[{"file_id":1923552,"cd_number":1,"file_name":"nosferatu.srt"}]}},
                {"id":"2","attributes":{"language":"pt-BR","download_count":null,"fps":0,"ai_translated":true,"release":"",
                 "feature_details":{"title":"Fog Warning","parent_title":"Harbour Lights","year":0},
                 "files":[{"file_id":2,"file_name":"harbour.lights.s01e03"}],"something_new":{"a":[1]}}},
                {"id":"3","attributes":{"language":"en","nb_cd":2,"release":"On two discs",
                 "files":[{"file_id":3,"cd_number":1},{"file_id":4,"cd_number":2}]}},
                {"id":"4","attributes":{"language":"en","release":"No file","files":[]}},
                {"id":"5","attributes":"not what was agreed"},
                {"id":"1","attributes":{"language":"en","release":"The same again","files":[{"file_id":1923552}]}}
                ]}""",
            )
        }
        assertThat(client.search(film, null)).containsExactly(
            OnlineSubtitle(
                fileId = 1923552, language = "en", release = "Nosferatu.1922.1080p.BluRay", downloads = 697844,
                framesPerSecond = 23.976f, hardOfHearing = true, machineMade = false, foreignPartsOnly = false,
                title = "Nosferatu", year = 1922,
            ),
            OnlineSubtitle(
                fileId = 2, language = "pt-br", release = "harbour.lights.s01e03", downloads = 0,
                framesPerSecond = null, hardOfHearing = false, machineMade = true, foreignPartsOnly = false,
                title = "Harbour Lights", year = null,
            ),
        ).inOrder()
    }

    // ---- Fetching -----------------------------------------------------------------------------

    @Test fun `a download says where the file is and how many are left`() = runBlocking<Unit> {
        answer = {
            Response(
                200,
                """{"link":"https://www.opensubtitles.com/download/ABC/subfile/n.srt","file_name":"n.srt","requests":3,
                "remaining":17,"message":"Your quota will be renewed in 07 hours","reset_time_utc":"2026-12-24T00:00:00.000Z"}""",
            )
        }
        val ticket = client.ticket(1923552, pass)

        assertThat(ticket.link.toString()).isEqualTo("https://www.opensubtitles.com/download/ABC/subfile/n.srt")
        assertThat(ticket.leftToday).isEqualTo(17)
        val request = server.requests.single()
        assertThat(request.method).isEqualTo("POST")
        assertThat(request.path).isEqualTo("/api/v1/download")
        assertThat(request.body).isEqualTo("""{"file_id":1923552}""")
        assertThat(request.headers["content-type"]).startsWith("application/json")
    }

    @Test fun `no more downloads today, and when there are again`() {
        answer = {
            Response(
                406,
                """{"requests":21,"remaining":-1,"message":"You have downloaded your allowed 20 subtitles for 24h.",
                "reset_time":"07 hours","reset_time_utc":"2026-12-24T00:00:00.000Z"}""",
            )
        }
        val problem = problemOf { client.ticket(1, pass) }
        assertThat(problem.problem).isEqualTo(SubtitleProblem.NO_MORE_TODAY)
        assertThat(problem.resetsAtMillis).isEqualTo(Instant.parse("2026-12-24T00:00:00Z").toEpochMilli())

        answer = { Response(406, """{"message":"You have downloaded your allowed 5 subtitles for 24h"}""") }
        assertThat(problemOf { client.ticket(1, null) }.problem).isEqualTo(SubtitleProblem.NO_MORE_TODAY)

        // Said without a refusal, but without a link either.
        answer = { Response(200, """{"remaining":-1,"message":"Come back tomorrow"}""") }
        assertThat(problemOf { client.ticket(1, null) }.problem).isEqualTo(SubtitleProblem.NO_MORE_TODAY)
    }

    @Test fun `a token that is no good any more is told apart from having none`() {
        answer = { Response(401, """{"message":"Unauthorized"}""") }
        assertThat(problemOf { client.ticket(1, pass) }.problem).isEqualTo(SubtitleProblem.TOKEN_REFUSED)
        assertThat(problemOf { client.search(film, pass) }.problem).isEqualTo(SubtitleProblem.TOKEN_REFUSED)
        assertThat(problemOf { client.ticket(1, null) }.problem).isEqualTo(SubtitleProblem.NO_MORE_TODAY)

        // They are known to say so in these ways as well.
        for (code in listOf(406, 500)) {
            answer = { Response(code, """{"message":"invalid token","status":$code}""") }
            assertThat(problemOf { client.ticket(1, pass) }.problem).isEqualTo(SubtitleProblem.TOKEN_REFUSED)
        }
    }

    @Test fun `a file that isn't there is nobody's fault`() {
        answer = { Response(406, """{"message":"Invalid file_id"}""") }
        assertThat(problemOf { client.ticket(1, pass) }.problem).isEqualTo(SubtitleProblem.UNUSABLE)
        answer = { Response(410, "gone", "text/plain") }
        assertThat(problemOf { client.file(ticket("${server.url}/f")) }.problem).isEqualTo(SubtitleProblem.UNUSABLE)
    }

    @Test fun `the file is fetched without the key and the login`() = runBlocking<Unit> {
        answer = { Response(200, "1\n00:00:01,000 --> 00:00:02,000\nÆther\n", "text/plain") }
        val content = client.file(ticket("${server.url}/f?x=1"))

        assertThat(content.decodeToString()).contains("Æther")
        assertThat(server.requests.single().headers.keys).containsNoneOf("api-key", "authorization")
    }

    @Test fun `only subtitles are taken for subtitles`() {
        for (body in listOf("", "<html>Prove that you are human</html>", "1\n00:00:01,000 --> \n" + "x".repeat(5 * 1024 * 1024))) {
            answer = { Response(200, body, "text/plain") }
            assertThat(problemOf { client.file(ticket("${server.url}/f")) }.problem).isEqualTo(SubtitleProblem.UNUSABLE)
        }
    }

    // ---- Signing in ---------------------------------------------------------------------------

    @Test fun `signing in`() = runBlocking<Unit> {
        answer = {
            Response(
                200,
                """{"user":{"allowed_downloads":100,"level":"Sub leecher","user_id":66,"vip":false},
                "base_url":"vip-api.opensubtitles.com","token":"token-9","status":200}""",
            )
        }
        val login = client.signIn("ada", "pass \"word\"")

        assertThat(login.token).isEqualTo("token-9")
        assertThat(login.host).isEqualTo("vip-api.opensubtitles.com")
        assertThat(login.downloadsADay).isEqualTo(100)
        val request = server.requests.single()
        assertThat(request.path).isEqualTo("/api/v1/login")
        assertThat(request.body).isEqualTo("""{"username":"ada","password":"pass \"word\""}""")
    }

    @Test fun `a wrong password is only tried once`() {
        answer = { Response(401, """{"message":"Error, invalid username/password","status":401}""") }
        assertThat(problemOf { client.signIn("ada", "wrong") }.problem).isEqualTo(SubtitleProblem.WRONG_LOGIN)
        assertThat(server.requests).hasSize(1)
        assertThat(pauses).isEmpty()
    }

    /** A login must not follow an address that came in an answer to just anywhere. */
    @Test fun `a login only goes to OpenSubtitles`() {
        val config = OpenSubtitlesConfig("app-key")
        fun hostFor(given: String?) = config.at(given).toString()

        assertThat(hostFor(null)).isEqualTo("https://api.opensubtitles.com/api/v1")
        assertThat(hostFor("vip-api.opensubtitles.com")).isEqualTo("https://vip-api.opensubtitles.com/api/v1")
        for (elsewhere in listOf("example.com", "opensubtitles.com.example.com", "notopensubtitles.com", "", "http://x/.opensubtitles.com")) {
            assertWithMessage(elsewhere).that(hostFor(elsewhere)).isEqualTo("https://api.opensubtitles.com/api/v1")
        }
    }

    @Test fun `after signing in everything goes where the viewer was sent`() = runBlocking<Unit> {
        val hosts = mutableListOf<String>()
        // Stands in front of the network, so nothing leaves this machine.
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            hosts += chain.request().url.host
            okhttp3.Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body("""{"data":[],"link":"https://www.opensubtitles.com/f"}""".toResponseBody()).build()
        }.build()
        val client = OpenSubtitlesClient(http, OpenSubtitlesConfig("app-key")) { }
        val pass = SubtitlePass("token-1", "vip-api.opensubtitles.com")

        client.search(film, pass)
        client.ticket(1, pass)
        client.signOut(pass)
        client.search(film, null)
        assertThat(hosts).containsExactly(
            "vip-api.opensubtitles.com", "vip-api.opensubtitles.com", "vip-api.opensubtitles.com", "api.opensubtitles.com",
        ).inOrder()
    }

    @Test fun `a pretend OpenSubtitles never sends anybody on to the real one`() {
        val config = OpenSubtitlesConfig("app-key", "http://10.0.2.2:8797/api/v1".toHttpUrl())
        assertThat(config.at("api.opensubtitles.com").host).isEqualTo("10.0.2.2")
    }

    // ---- When things go wrong -----------------------------------------------------------------

    @Test fun `too many requests or trouble there is given a second and another try`() = runBlocking<Unit> {
        for (code in listOf(429, 503)) {
            var times = 0
            answer = { if (times++ == 0) Response(code, "busy", "text/plain") else Response(200, """{"data":[]}""") }
            pauses.clear()
            assertThat(client.search(film, null)).isEmpty()
            assertThat(times).isEqualTo(2)
            assertThat(pauses).containsExactly(1_000L)
        }
    }

    @Test fun `every problem by its own name`() {
        val expected = mapOf(
            403 to SubtitleProblem.APP_REFUSED,
            429 to SubtitleProblem.TOO_MANY_REQUESTS,
            502 to SubtitleProblem.TROUBLE,
            400 to SubtitleProblem.UNEXPECTED,
        )
        for ((code, problem) in expected) {
            answer = { Response(code, "<html>whatever</html>", "text/html") }
            assertWithMessage("$code").that(problemOf { client.search(film, null) }.problem).isEqualTo(problem)
        }
        answer = { Response(200, "<html>whatever</html>", "text/html") }
        assertThat(problemOf { client.search(film, null) }.problem).isEqualTo(SubtitleProblem.UNEXPECTED)
        assertThat(problemOf { client.ticket(1, null) }.problem).isEqualTo(SubtitleProblem.UNEXPECTED)
        assertThat(problemOf { client.signIn("a", "b") }.problem).isEqualTo(SubtitleProblem.UNEXPECTED)

        server.close()
        assertThat(problemOf { client.search(film, null) }.problem).isEqualTo(SubtitleProblem.UNREACHABLE)
    }

    @Test fun `nothing private ends up in what is said of a problem`() {
        for (body in listOf("""{"message":"secret-word for ada"}""", "secret-word", """{"token":["secret-word"],"data":"secret-word","link":["secret-word"]}""")) {
            for (code in listOf(200, 401, 406, 500)) {
                answer = { Response(code, body) }
                val calls = listOf<suspend () -> Unit>(
                    { client.search(film, pass) }, { client.ticket(1, pass) }, { client.signIn("ada", "secret-word") },
                )
                for (call in calls) {
                    try {
                        runBlocking { call() }
                        fail("nothing went wrong with $code")
                    } catch (e: SubtitleException) {
                        val told = generateSequence<Throwable>(e) { it.cause }.joinToString { it.toString() }
                        assertThat(told).doesNotContain("secret-word")
                        assertThat(told).doesNotContain("token-1")
                        assertThat(told).doesNotContain("app-key")
                    }
                }
            }
        }
    }
}
