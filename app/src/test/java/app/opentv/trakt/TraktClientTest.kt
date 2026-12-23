/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.trakt

import app.opentv.BuildConfig
import app.opentv.testing.FakeHttpServer
import com.google.common.truth.Truth.assertThat
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import okhttp3.Dns
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.fail
import org.junit.Test

/** What is sent to Trakt, how fast, and what is made of its answers. */
class TraktClientTest {
    private var answer: (FakeHttpServer.Request) -> FakeHttpServer.Response = { json(200, "[]") }
    private val arrivals = CopyOnWriteArrayList<Long>()
    private val server = FakeHttpServer {
        arrivals += System.nanoTime() / 1_000_000
        answer(it)
    }
    private val client = client()

    private fun client(gap: Long = 0, base: String = server.url, http: OkHttpClient = OkHttpClient()) =
        TraktClient(http, TraktConfig("my-app", base, base), gap) { 5_000_000 }

    private fun json(code: Int, body: String = "", vararg headers: Pair<String, String>) =
        FakeHttpServer.Response(code, body.toByteArray(), mapOf("Content-Type" to "application/json") + headers)

    private suspend fun problemOf(call: suspend () -> Any?): TraktException {
        try {
            call()
        } catch (e: TraktException) {
            return e
        }
        fail("went through")
        throw IllegalStateException()
    }

    private val oneFilm = HistoryBody(movies = listOf(HistoryBody.Movie("Dune", 2021, TraktIds(tmdb = 438631), "2026-01-02T03:04:05Z")))

    @After
    fun tearDown() = server.close()

    @Test
    fun `every request says which app it is from and who is asking`() = runBlocking<Unit> {
        client.watchedMovies("secret")
        answer = { json(200, "{}") }
        client.addToHistory("secret", oneFilm)

        for (request in server.requests) {
            assertThat(request.headers["trakt-api-key"]).isEqualTo("my-app")
            assertThat(request.headers["trakt-api-version"]).isEqualTo("2")
            assertThat(request.headers["content-type"]).isEqualTo("application/json")
            assertThat(request.headers["user-agent"]).isEqualTo("OpenTV/${BuildConfig.VERSION_NAME}")
            assertThat(request.headers["authorization"]).isEqualTo("Bearer secret")
        }
        assertThat(server.requests.map { it.method to it.path })
            .containsExactly("GET" to "/sync/watched/movies", "POST" to "/sync/history").inOrder()
        assertThat(server.requests.last().body)
            .isEqualTo("""{"movies":[{"title":"Dune","year":2021,"ids":{"tmdb":438631},"watched_at":"2026-01-02T03:04:05Z"}]}""")
    }

    @Test
    fun `signing in sends the client id and never a secret`() = runBlocking<Unit> {
        answer = { json(200, """{"device_code":"d","user_code":"5055CC52","verification_url":"https://trakt.tv/activate","expires_in":600,"interval":5}""") }
        val code = client.deviceCode()
        assertThat(code.userCode).isEqualTo("5055CC52")
        assertThat(code.expiresInSeconds).isEqualTo(600)

        answer = { json(200, """{"access_token":"a","token_type":"bearer","expires_in":604800,"refresh_token":"r","scope":"public","created_at":1}""") }
        client.codeAnswer(code)
        client.refresh("old")

        assertThat(server.requests.map { it.path to it.body }).containsExactly(
            "/oauth/device/code" to """{"client_id":"my-app"}""",
            "/oauth/device/token" to """{"code":"d","client_id":"my-app"}""",
            "/oauth/token" to
                """{"client_id":"my-app","redirect_uri":"urn:ietf:wg:oauth:2.0:oob","refresh_token":"old","grant_type":"refresh_token"}""",
        ).inOrder()
        assertThat(server.requests.none { "authorization" in it.headers }).isTrue()
    }

    @Test
    fun `each answer to a waiting code means its own thing`() = runBlocking<Unit> {
        val code = DeviceCode("d", "u", "a", 600)
        suspend fun answerFor(status: Int, body: String = "") = run {
            answer = { json(status, body) }
            client.codeAnswer(code)
        }

        val yes = answerFor(200, """{"access_token":"a","expires_in":604800,"refresh_token":"r"}""") as CodeAnswer.Approved
        assertThat(yes.tokens.access to yes.tokens.refresh).isEqualTo("a" to "r")
        assertThat(yes.tokens.expiresInSeconds).isEqualTo(604_800)
        assertThat(answerFor(400)).isEqualTo(CodeAnswer.Waiting)
        assertThat(answerFor(404)).isEqualTo(CodeAnswer.Dead)
        assertThat(answerFor(409)).isEqualTo(CodeAnswer.Dead)
        assertThat(answerFor(410)).isEqualTo(CodeAnswer.Dead)
        assertThat(answerFor(418)).isEqualTo(CodeAnswer.Denied)
        assertThat(answerFor(429)).isEqualTo(CodeAnswer.SlowDown)
        assertThat(problemOf { answerFor(503) }.problem).isEqualTo(TraktProblem.TROUBLE)
        assertThat(problemOf { answerFor(403) }.problem).isEqualTo(TraktProblem.APP_REFUSED)
        // One request each: how soon to ask again is up to whoever is waiting.
        assertThat(server.requests).hasSize(9)
    }

    @Test
    fun `each refusal has a name`() = runBlocking<Unit> {
        val expected = mapOf(
            401 to TraktProblem.SIGN_IN_AGAIN,
            403 to TraktProblem.APP_REFUSED,
            420 to TraktProblem.ACCOUNT_FULL,
            423 to TraktProblem.ACCOUNT_LOCKED,
            302 to TraktProblem.UNEXPECTED,
            404 to TraktProblem.UNEXPECTED,
            500 to TraktProblem.TROUBLE,
            521 to TraktProblem.TROUBLE,
        )
        for ((status, problem) in expected) {
            answer = { json(status, "secret and refresh-token", "Location" to "${server.url}/elsewhere") }
            val thrown = problemOf { client.addToHistory("secret", oneFilm) }
            assertThat(thrown.problem).isEqualTo(problem)
            assertThat(thrown.code).isEqualTo(status)
            assertThat(thrown.message).isEqualTo("Trakt: $problem ($status)")
        }
        // Once each. In particular a redirect is not followed: it would take the token along.
        assertThat(server.requests).hasSize(expected.size)
    }

    @Test
    fun `an answer that makes no sense is a problem, and is not quoted`() = runBlocking<Unit> {
        answer = { json(200, """{"access_token":"very-secret","refresh_token":"even-more-so""") }
        val thrown = problemOf { client.refresh("old-secret") }
        assertThat(thrown.problem).isEqualTo(TraktProblem.UNEXPECTED)
        assertThat(thrown.stackTraceToString()).doesNotContain("secret")
        assertThat(thrown.cause).isNull()
    }

    @Test
    fun `a dead refresh token is told apart from other refusals`() = runBlocking<Unit> {
        answer = { json(400, """{"error":"invalid_grant","error_description":"The refresh token x is invalid"}""") }
        val dead = problemOf { client.refresh("x") }
        assertThat(dead.problem).isEqualTo(TraktProblem.SIGN_IN_AGAIN)
        assertThat(dead.message).doesNotContain("token")

        answer = { json(400, """{"error":"invalid_request"}""") }
        assertThat(problemOf { client.refresh("x") }.problem).isEqualTo(TraktProblem.UNEXPECTED)
        answer = { json(502, "<html>") }
        assertThat(problemOf { client.refresh("x") }.problem).isEqualTo(TraktProblem.TROUBLE)
    }

    @Test
    fun `no answer at all is a problem of its own`() = runBlocking<Unit> {
        val nobodyThere = client(base = "http://127.0.0.1:1")
        val thrown = problemOf { nobodyThere.watchedMovies("secret") }
        assertThat(thrown.problem).isEqualTo(TraktProblem.UNREACHABLE)
        assertThat(thrown.code).isNull()
    }

    @Test
    fun `posts are kept apart, whoever they are from, and reading is not held up by them`() = runBlocking<Unit> {
        answer = { json(200, "{}") }
        val client = client(gap = 200)
        List(4) { async { client.addToHistory("t$it", oneFilm) } }.awaitAll()
        val gaps = arrivals.zipWithNext { a, b -> b - a }
        assertThat(gaps).hasSize(3)
        assertThat(gaps.min()).isAtLeast(190)

        answer = { json(200, "[]") }
        val before = System.nanoTime()
        client.watchedMovies("t")
        assertThat((System.nanoTime() - before) / 1_000_000).isLessThan(150)
    }

    @Test
    fun `asked to wait a moment, it waits and tries again`() = runBlocking<Unit> {
        val refusals = AtomicInteger(1)
        answer = { if (refusals.getAndDecrement() > 0) json(429, "", "Retry-After" to "1") else json(200, """{"added":{"movies":1}}""") }

        assertThat(client.addToHistory("t", oneFilm)).isEqualTo(1)
        assertThat(arrivals).hasSize(2)
        assertThat(arrivals[1] - arrivals[0]).isAtLeast(990)
    }

    @Test
    fun `asked to wait for long, it gives up and leaves Trakt alone until then`() = runBlocking<Unit> {
        answer = { json(429, "", "Retry-After" to "300") }
        assertThat(problemOf { client.addToHistory("t", oneFilm) }.problem).isEqualTo(TraktProblem.TOO_MANY_REQUESTS)
        assertThat(problemOf { client.addToHistory("t", oneFilm) }.problem).isEqualTo(TraktProblem.TOO_MANY_REQUESTS)
        assertThat(problemOf { client.watchedShows("t") }.problem).isEqualTo(TraktProblem.TOO_MANY_REQUESTS)
        assertThat(server.requests).hasSize(1)
    }

    @Test
    fun `it does not ask for ever`() = runBlocking<Unit> {
        answer = { json(429, "", "Retry-After" to "0") }
        assertThat(problemOf { client.watchedMovies("t") }.code).isEqualTo(429)
        assertThat(server.requests).hasSize(3)
    }

    /** Trakt keeps both if the same thing is added twice, so better none than a second one. */
    @Test
    fun `a history that may have arrived is not sent again`() = runBlocking<Unit> {
        val calls = AtomicInteger()
        ServerSocket(0, 50, InetAddress.getByName("127.0.0.1")).use { socket ->
            thread(isDaemon = true) {
                while (!socket.isClosed) runCatching {
                    socket.accept().use { it.getInputStream().read(); calls.incrementAndGet() }
                }
            }
            // Trakt has several addresses, and OkHttp likes to try the next one.
            val twoAddresses = object : Dns {
                override fun lookup(hostname: String) = List(2) { InetAddress.getByName("127.0.0.1") }
            }
            val http = OkHttpClient.Builder().dns(twoAddresses).build()
            val client = client(base = "http://trakt.test:${socket.localPort}", http = http)
            assertThat(problemOf { client.addToHistory("t", oneFilm) }.problem).isEqualTo(TraktProblem.UNREACHABLE)
            Thread.sleep(200)
            assertThat(calls.get()).isEqualTo(1)
        }
    }

    /** One that Trakt has closed in the meantime would fail a request that can't be repeated. */
    @Test
    fun `a connection is not kept for the next request`() = runBlocking<Unit> {
        val connections = AtomicInteger()
        ServerSocket(0, 50, InetAddress.getByName("127.0.0.1")).use { socket ->
            thread(isDaemon = true) {
                while (!socket.isClosed) runCatching {
                    val connection = socket.accept()
                    connections.incrementAndGet()
                    // Says nothing of closing it, and would take more.
                    thread(isDaemon = true) {
                        connection.use {
                            val lines = it.getInputStream().bufferedReader()
                            while (true) {
                                while (lines.readLine()?.isNotEmpty() ?: return@use) Unit
                                it.getOutputStream().write("HTTP/1.1 200 OK\r\nContent-Length: 2\r\n\r\n[]".toByteArray())
                            }
                        }
                    }
                }
            }
            val client = client(base = "http://127.0.0.1:${socket.localPort}")
            repeat(2) { client.watchedMovies("t") }
            assertThat(connections.get()).isEqualTo(2)
        }
    }

    @Test
    fun `the lists of what was watched`() = runBlocking<Unit> {
        answer = {
            when (it.path) {
                "/sync/watched/movies" -> json(
                    200,
                    """[{"plays":4,"last_watched_at":"2014-10-11T17:00:54.000Z","last_updated_at":"2014-10-11T17:00:54.000Z",
                        "movie":{"title":"TRON: Legacy","year":2010,"ids":{"trakt":1,"slug":"tron-legacy-2010","imdb":"tt1104001","tmdb":20526}}},
                       {"plays":1,"last_watched_at":null,"movie":{"title":"No date","year":null,"ids":{"trakt":2,"imdb":null}},"new":{"a":[1]}}]""",
                )
                else -> json(
                    200,
                    """[{"plays":56,"last_watched_at":"2014-10-11T17:00:54.000Z","reset_at":null,
                        "show":{"title":"Breaking Bad","year":2008,"aired_episodes":62,"ids":{"trakt":1,"tvdb":81189,"imdb":"tt0903747","tmdb":1396}},
                        "seasons":[{"number":1,"episodes":[{"number":1,"plays":1,"last_watched_at":"2014-10-11T17:00:54.000Z"},
                                                           {"number":2,"plays":1,"last_watched_at":"2014-10-12T00:00:00Z"}]}]},
                       {"show":{"title":"Nothing in it","year":2001,"ids":{"trakt":9}},"reset_at":"2020-01-01T00:00:00.000Z","seasons":null}]""",
                )
            }
        }
        val watched = TraktWatched.of(client.watchedMovies("t"), client.watchedShows("t"))

        assertThat(watched.films.map { it.media.title to it.at }).containsExactly("TRON: Legacy" to 1413046854L, "No date" to 0L)
        assertThat(watched.films.first().media.ids).isEqualTo(TraktIds(1, "tt1104001", 20526))
        assertThat(watched.shows.map { it.media.title }).containsExactly("Breaking Bad", "Nothing in it")
        assertThat(watched.shows[0].episodes).containsExactly("1x1", 1413046854L, "1x2", 1413072000L)
        assertThat(watched.shows[0].resetAt).isNull()
        assertThat(watched.shows[1].resetAt).isEqualTo(1577836800L)
        assertThat(watched.shows[1].episodes).isEmpty()
    }

    /** A list cut short would have the rest of it sent to Trakt again. */
    @Test
    fun `a list that comes in pages is read to the end`() = runBlocking<Unit> {
        fun film(n: Int) = """[{"last_watched_at":"2014-10-11T17:00:54.000Z","movie":{"title":"Film $n","year":2010,"ids":{"trakt":$n}}}]"""
        answer = { json(200, film(it.query["page"]?.toInt() ?: 1), "X-Pagination-Page-Count" to "3") }
        assertThat(client.watchedMovies("t").map { it.movie?.title }).containsExactly("Film 1", "Film 2", "Film 3").inOrder()

        // And one that only pretends to have pages stops at the first empty one.
        answer = { json(200, if ("page" in it.query) "[]" else film(1), "X-Pagination-Page-Count" to "1000") }
        server.requests.clear()
        assertThat(client.watchedMovies("t")).hasSize(1)
        assertThat(server.requests).hasSize(2)
    }

    @Test
    fun `what became of a stop`() = runBlocking<Unit> {
        val film = ScrobbleBody(90.0, movie = TraktMedia("Dune", 2021, TraktIds()))
        val date = "Date" to "Tue, 22 Dec 2026 10:00:00 GMT"
        suspend fun outcome(status: Int, body: String, sent: ScrobbleBody = film, action: String = "stop") = run {
            answer = { json(status, body, date) }
            client.scrobble("t", action, sent)
        }

        val taken = outcome(201, """{"id":9,"action":"scrobble","progress":90}""")
        assertThat(taken.watched).isTrue()
        assertThat(taken.atSeconds).isEqualTo(1797933600L)
        assertThat(server.requests.last().body).isEqualTo("""{"progress":90.0,"movie":{"title":"Dune","year":2021,"ids":{}}}""")
        // Its published contract has another word for the same thing.
        assertThat(outcome(201, """{"id":9,"action":"stop","progress":90}""").watched).isTrue()
        assertThat(outcome(201, """{"id":0,"action":"pause","progress":90}""").watched).isFalse()
        assertThat(outcome(201, "", ScrobbleBody(79.9, film.movie)).watched).isFalse()
        assertThat(outcome(201, """{"action":"start"}""", action = "start").watched).isFalse()

        val again = outcome(409, """{"watched_at":"2014-10-15T22:21:29.000Z","expires_at":"2014-10-15T23:21:29.000Z"}""")
        assertThat(again.watched).isTrue()
        assertThat(again.atSeconds).isEqualTo(1413411689L)
        assertThat(outcome(409, "").atSeconds).isEqualTo(1797933600L)

        assertThat(outcome(422, "").watched).isFalse()
        assertThat(outcome(404, "").watched).isFalse()
        assertThat(problemOf { outcome(420, "") }.problem).isEqualTo(TraktProblem.ACCOUNT_FULL)
        assertThat(problemOf { outcome(500, "") }.problem).isEqualTo(TraktProblem.TROUBLE)
    }

    @Test
    fun `times are read the way Trakt writes them, and other ways`() {
        assertThat(Seconds.read("2014-10-11T17:00:54.000Z")).isEqualTo(1413046854L)
        assertThat(Seconds.read("2014-10-11T17:00:54Z")).isEqualTo(1413046854L)
        assertThat(Seconds.read("1970-01-01T00:00:00.000Z")).isEqualTo(0L)
        assertThat(Seconds.read("2024-02-29T23:59:59.999Z")).isEqualTo(1709251199L)
        assertThat(Seconds.read("yesterday")).isNull()
        assertThat(Seconds.read("")).isNull()
        assertThat(Seconds.read("2014-13-41T17:00:54.000Z")).isNull()
        assertThat(Seconds.write(1413046854L)).isEqualTo("2014-10-11T17:00:54Z")
    }
}
