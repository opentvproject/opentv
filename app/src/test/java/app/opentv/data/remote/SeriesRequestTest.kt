/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.data.remote

import app.opentv.data.model.Source
import app.opentv.data.model.SourceKind
import app.opentv.testing.FakeHttpServer
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.*
import okhttp3.OkHttpClient
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class SeriesRequestTest {
    private val body = """{"info":{"genre":"Music"},"episodes":{"1":[{"id":99,"title":"Hello","episode_num":1}]}}"""

    private fun source(server: FakeHttpServer) =
        Source(id = 8, name = "Studio", kind = SourceKind.XTREAM, url = server.url, username = "tv", password = "one")

    @Test
    fun previewAndTitleShareOneRequestEvenWhenPreviewLeaves() = runBlocking(Dispatchers.IO) {
        val entered = CompletableDeferred<Unit>()
        val release = CountDownLatch(1)
        FakeHttpServer {
            entered.complete(Unit)
            release.await(5, TimeUnit.SECONDS)
            FakeHttpServer.Response(200, body)
        }.use { server ->
            val api = XtreamApi(OkHttpClient())
            val source = source(server)
            val preview = async { api.seriesInfo(source, "1") }
            withTimeout(5000) { entered.await() }
            val info = async(start = CoroutineStart.UNDISPATCHED) { api.seriesInfo(source, "1") }
            val episodes = async(start = CoroutineStart.UNDISPATCHED) { api.episodes(source, "1") }
            preview.cancel()
            release.countDown()
            assertThat(episodes.await().single().title).isEqualTo("Hello")
            assertThat(info.await()?.genre).isEqualTo("Music")
            assertThat(server.requests).hasSize(1)
            api.episodes(source, "1")
            assertThat(server.requests).hasSize(2)
        }
    }

    @Test
    fun oldCredentialsAndOtherShowsDoNotSupplyTheCurrentShow() = runBlocking(Dispatchers.IO) {
        val entered = CompletableDeferred<Unit>()
        val release = CountDownLatch(1)
        FakeHttpServer {
            if (it.query["password"] == "one" && it.query["series_id"] == "1") {
                entered.complete(Unit)
                release.await(5, TimeUnit.SECONDS)
                FakeHttpServer.Response(403, "")
            } else FakeHttpServer.Response(200, body)
        }.use { server ->
            val api = XtreamApi(OkHttpClient())
            val source = source(server)
            val first = async { api.seriesInfo(source, "1") }
            withTimeout(5000) { entered.await() }
            val second = async(start = CoroutineStart.UNDISPATCHED) { api.seriesInfo(source.copy(password = "two"), "1") }
            val other = async(start = CoroutineStart.UNDISPATCHED) { api.episodes(source, "2") }
            release.countDown()
            assertThat(first.await()).isNull()
            assertThat(second.await()?.genre).isEqualTo("Music")
            assertThat(other.await()).hasSize(1)
            assertThat(server.requests).hasSize(3)
        }
    }

    @Test
    fun aFailedPreviewDoesNotPoisonRetry() = runBlocking {
        var fail = true
        FakeHttpServer {
            if (fail) FakeHttpServer.Response(503, "") else FakeHttpServer.Response(200, body)
        }.use { server ->
            val api = XtreamApi(OkHttpClient())
            val source = source(server)
            assertThat(api.seriesInfo(source, "1")).isNull()
            fail = false
            assertThat(api.episodes(source, "1")).hasSize(1)
            assertThat(server.requests).hasSize(2)
        }
    }

    @Test
    fun completedPreviewIsUsedJustOnceAndIsScopedToItsLogin() = runBlocking {
        FakeHttpServer { FakeHttpServer.Response(200, body) }.use { server ->
            val api = XtreamApi(OkHttpClient())
            val source = source(server)
            api.seriesInfo(source, "1", this@runBlocking)
            api.episodes(source.copy(password = "changed"), "1")
            assertThat(server.requests).hasSize(2)
            assertThat(api.episodes(source, "1").single().title).isEqualTo("Hello")
            assertThat(server.requests).hasSize(2)
            api.episodes(source, "1")
            assertThat(server.requests).hasSize(3)
        }
    }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun onlyTheLastPreviewSurvivesAndItExpires() = runBlocking {
        val screen = kotlinx.coroutines.test.TestScope()
        FakeHttpServer { FakeHttpServer.Response(200, body) }.use { server ->
            val api = XtreamApi(OkHttpClient())
            val source = source(server)
            api.seriesInfo(source, "1", screen)
            api.seriesInfo(source, "2", screen)
            api.episodes(source, "1")
            assertThat(server.requests).hasSize(3)
            screen.testScheduler.advanceTimeBy(20_001L)
            api.episodes(source, "2")
            assertThat(server.requests).hasSize(4)
            api.seriesInfo(source, "3", screen)
            screen.cancel()
            api.episodes(source, "3")
            assertThat(server.requests).hasSize(6)
        }
    }

    @Test
    fun failedAndEmptyPreviewsAreNeverOffered() = runBlocking {
        val attempts = java.util.concurrent.atomic.AtomicInteger(0)
        FakeHttpServer {
            when (attempts.incrementAndGet()) {
                1 -> FakeHttpServer.Response(503, "")
                2 -> FakeHttpServer.Response(200, """{"episodes":[]}""")
                else -> FakeHttpServer.Response(200, body)
            }
        }.use { server ->
            val api = XtreamApi(OkHttpClient())
            val source = source(server)
            api.seriesInfo(source, "1", this@runBlocking)
            api.seriesInfo(source, "1", this@runBlocking)
            assertThat(api.episodes(source, "1").single().title).isEqualTo("Hello")
            assertThat(server.requests).hasSize(3)
        }
    }

    @Test
    fun emptySeasonBucketsOrMissingIdsDoNotQualifyAsAUsablePreview() = runBlocking {
        val answers = java.util.concurrent.ConcurrentLinkedQueue(
            listOf("""{"1":[]}""", """[null,[]]""", """{"1":[{}]}""", """{"1":{"id":null}}"""),
        )
        FakeHttpServer {
            val invalid = answers.poll()
            FakeHttpServer.Response(200, if (invalid == null) body else """{"info":{"plot":"Teaser"},"episodes":$invalid}""")
        }.use { server ->
            val api = XtreamApi(OkHttpClient())
            val source = source(server)
            repeat(4) { api.seriesInfo(source, "1", this@runBlocking) }
            assertThat(api.episodes(source, "1").single().title).isEqualTo("Hello")
            assertThat(server.requests).hasSize(5)
        }
    }

    @Test
    fun aPlotOnlyPreviewServesBothReadersInEitherOrder() = runBlocking {
        FakeHttpServer { FakeHttpServer.Response(200, body.replace("genre", "plot")) }.use { server ->
            val api = XtreamApi(OkHttpClient())
            val source = source(server)
            api.seriesInfo(source, "1", this@runBlocking)
            api.episodes(source, "1")
            assertThat(api.seriesInfo(source, "1")?.plot).isEqualTo("Music")
            assertThat(server.requests).hasSize(1)
            api.seriesInfo(source, "1", this@runBlocking)
            api.seriesInfo(source, "1")
            api.episodes(source, "1")
            assertThat(server.requests).hasSize(2)
            api.episodes(source, "1")
            assertThat(server.requests).hasSize(3)
        }
    }

    @Test
    fun moviePreviewAndDetailsShareOnlyWhilePending() = runBlocking(Dispatchers.IO) {
        val entered = CompletableDeferred<Unit>()
        val release = CountDownLatch(1)
        FakeHttpServer {
            entered.complete(Unit)
            release.await(5, TimeUnit.SECONDS)
            FakeHttpServer.Response(200, body)
        }.use { server ->
            val api = XtreamApi(OkHttpClient())
            val source = source(server)
            val preview = async { api.movieInfo(source, "10") }
            withTimeout(5000) { entered.await() }
            val info = async(start = CoroutineStart.UNDISPATCHED) { api.movieInfo(source, "10") }
            preview.cancel()
            release.countDown()
            assertThat(info.await()?.genre).isEqualTo("Music")
            assertThat(server.requests).hasSize(1)
            api.movieInfo(source, "10")
            assertThat(server.requests).hasSize(2)
        }
    }

    @Test
    fun overlappingMovieRequestsKeepTheirProviderAndStream() = runBlocking(Dispatchers.IO) {
        val entered = CompletableDeferred<Unit>()
        val release = CountDownLatch(1)
        FakeHttpServer {
            if (it.query["password"] == "one" && it.query["vod_id"] == "10") {
                entered.complete(Unit)
                release.await(5, TimeUnit.SECONDS)
                FakeHttpServer.Response(503, "")
            } else FakeHttpServer.Response(200, body)
        }.use { server ->
            val api = XtreamApi(OkHttpClient())
            val source = source(server)
            val first = async { api.movieInfo(source, "10") }
            withTimeout(5000) { entered.await() }
            val second = async(start = CoroutineStart.UNDISPATCHED) { api.movieInfo(source.copy(password = "two"), "10") }
            val other = async(start = CoroutineStart.UNDISPATCHED) { api.movieInfo(source, "11") }
            release.countDown()
            assertThat(first.await()).isNull()
            assertThat(second.await()?.genre).isEqualTo("Music")
            assertThat(other.await()?.genre).isEqualTo("Music")
            assertThat(server.requests).hasSize(3)
        }
    }

    @Test
    fun onlyPlayableEpisodeIdsCanPopulateAPreview() = runBlocking {
        val invalid = """{"episodes":{"1":[{"id":true},{"id":"   "},{"id":false},{"id":" null "}]}}"""
        val valid = """{"episodes":{"1":[{"id":" abc-15 "},{"id":123},{"id":false}]}}"""
        val attempts = java.util.concurrent.atomic.AtomicInteger(0)
        FakeHttpServer {
            FakeHttpServer.Response(200, if (attempts.incrementAndGet() == 1) invalid else valid)
        }.use { server ->
            val api = XtreamApi(OkHttpClient())
            val source = source(server)
            api.seriesInfo(source, "5", this@runBlocking)
            assertThat(api.episodes(source, "5").map { it.episodeId }).containsExactly("abc-15", "123")
            assertThat(server.requests).hasSize(2)
        }
    }
}
