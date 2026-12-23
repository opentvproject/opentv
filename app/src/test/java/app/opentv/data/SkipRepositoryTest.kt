/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.data

import android.app.Application
import android.content.Context
import androidx.room.Room
import app.opentv.core.AppSettings
import app.opentv.data.db.OpenTvDatabase
import app.opentv.data.model.Episode
import app.opentv.data.model.Movie
import app.opentv.data.model.Series
import app.opentv.data.model.SkipKind
import app.opentv.data.model.Source
import app.opentv.data.model.SourceKind
import app.opentv.data.remote.IntroDbClient
import app.opentv.data.repo.CatalogRepository
import app.opentv.data.repo.SkipRepository
import app.opentv.player.skip.SkipSegment
import app.opentv.testing.FakeHttpServer
import app.opentv.testing.TestCatalog
import com.google.common.truth.Truth.assertThat
import java.io.IOException
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** Where intro times come from and how long they are kept, against a pretend IntroDB. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33])
class SkipRepositoryTest {

    private val context: Context get() = RuntimeEnvironment.getApplication()
    private lateinit var db: OpenTvDatabase
    private lateinit var settings: AppSettings
    private lateinit var catalog: CatalogRepository
    private lateinit var repo: SkipRepository
    private var answer: (FakeHttpServer.Request) -> FakeHttpServer.Response = { FakeHttpServer.Response(200, EMPTY) }
    private val server = FakeHttpServer { answer(it) }
    private var now = 1_000_000_000L
    private var ep1 = ""
    private var ep2 = ""
    private var nextSeason = ""
    private var film = ""

    @Before
    fun setUp() = runBlocking {
        db = Room.inMemoryDatabaseBuilder(context, OpenTvDatabase::class.java).allowMainThreadQueries().build()
        settings = AppSettings.get(context).apply { setTmdbApiKey(""); setSkipLookup(true) }
        val http = OkHttpClient()
        catalog = TestCatalog(db, settings, http).repository
        repo = SkipRepository(db.skipMarkers(), catalog, IntroDbClient(http, server.url), settings) { now }
        // A playlist source, so opening a title never asks a provider for details.
        val source = db.sources().insert(Source(name = "S", kind = SourceKind.M3U, url = "http://127.0.0.1:1/x"))
        db.series().upsertAll(listOf(series(source)))
        db.episodes().upsertAll(listOf(episode(source, "a", 1, 1), episode(source, "b", 1, 2), episode(source, "c", 2, 1)))
        db.movies().upsertAll(listOf(movie(source)))
        ep1 = "ep:${db.episodes().byStreamUrl("http://x/a")!!.id}"
        ep2 = "ep:${db.episodes().byStreamUrl("http://x/b")!!.id}"
        nextSeason = "ep:${db.episodes().byStreamUrl("http://x/c")!!.id}"
        film = "movie:${db.movies().byStreamUrl("http://x/film")!!.id}"
    }

    @After
    fun tearDown() {
        db.close()
        server.close()
        settings.setSkipLookup(false)
    }

    @Test
    fun `an episode is asked for by its show's number, season and episode`() = runBlocking {
        answer = { FakeHttpServer.Response(200, FULL) }

        val found = repo.online(ep2)

        assertThat(found).containsExactly(
            SkipSegment(SkipKind.INTRO, 60_000, 120_000),
            SkipSegment(SkipKind.CREDITS, 2_600_000, 2_700_000),
        )
        val asked = server.requests.single()
        assertThat(asked.path).isEqualTo("/segments")
        assertThat(asked.query).containsExactly("imdb_id", "tt0944947", "season", "1", "episode", "2")
        // Nothing but the question: no account, device or provider details.
        assertThat(asked.headers.keys).containsNoneOf("authorization", "cookie", "referer")
        assertThat(asked.headers["user-agent"]).isEqualTo("OpenTV")
    }

    @Test
    fun `a film is asked for as a film`() = runBlocking<Unit> {
        repo.online(film)
        assertThat(server.requests.single().query).containsExactly("imdb_id", "tt1160419", "is_movie", "true")
    }

    @Test
    fun `an answer is only asked for once`() = runBlocking<Unit> {
        answer = { FakeHttpServer.Response(200, FULL) }

        val first = repo.online(ep1)
        assertThat(repo.online(ep1)).containsExactlyElementsIn(first)
        assertThat(server.requests).hasSize(1)
    }

    @Test
    fun `finding nothing is remembered for a week`() = runBlocking {
        assertThat(repo.online(ep1)).isEmpty()
        assertThat(repo.online(ep1)).isEmpty()
        assertThat(server.requests).hasSize(1)

        now += 8L * 24 * 60 * 60 * 1000
        answer = { FakeHttpServer.Response(200, FULL) }
        assertThat(repo.online(ep1)).hasSize(2)
        assertThat(repo.online(ep1)).hasSize(2)
        assertThat(server.requests).hasSize(2)
    }

    @Test
    fun `a database that is down is asked again next time`() = runBlocking {
        answer = { FakeHttpServer.Response(503) }
        assertThat(repo.online(ep1)).isEmpty()

        answer = { FakeHttpServer.Response(200, FULL) }
        assertThat(repo.online(ep1)).hasSize(2)
    }

    @Test
    fun `nothing is ever asked while the lookup is off, and switching it off forgets its answers`() = runBlocking {
        answer = { FakeHttpServer.Response(200, FULL) }
        repo.online(ep1)
        repo.mark(ep1, SkipKind.INTRO, 30_000, 90_000)

        repo.setLookup(false)
        assertThat(repo.online(ep1)).isEmpty()
        assertThat(repo.online(ep2)).isEmpty()
        assertThat(server.requests).hasSize(1)
        assertThat(db.skipMarkers().byOrigin("introdb")).isEmpty()
        assertThat(repo.marked(ep1)).hasSize(1)
    }

    @Test
    fun `times marked on one episode are used for its whole season and no other`() = runBlocking {
        assertThat(repo.mark(ep1, SkipKind.INTRO, 30_000, 90_000)).isTrue()

        assertThat(repo.marked(ep2)).containsExactly(SkipSegment(SkipKind.INTRO, 30_000, 90_000, approximate = true))
        assertThat(repo.marked(nextSeason)).isEmpty()

        repo.forgetMarked(ep2)
        assertThat(repo.marked(ep1)).isEmpty()
    }

    @Test
    fun `a film or recording has no season to mark`() = runBlocking {
        assertThat(repo.mark(film, SkipKind.INTRO, 0, 60_000)).isFalse()
        assertThat(repo.mark("rec:7", SkipKind.INTRO, 0, 60_000)).isFalse()
        assertThat(repo.online("rec:7")).isEmpty()
        assertThat(server.requests).isEmpty()
    }

    @Test
    fun `an answer that makes no sense is not used`() = runBlocking {
        answer = { FakeHttpServer.Response(200, """{"intro":{"start_ms":90000,"end_ms":10},"recap":"x","outro":{"start_ms":null}}""") }
        assertThat(repo.online(ep1)).isEmpty()

        answer = { FakeHttpServer.Response(200, "<html>") }
        try {
            IntroDbClient(OkHttpClient(), server.url).segments("tt0944947", 1, 1)
            fail("a page that isn't an answer must not read as 'no intro'")
        } catch (_: IOException) {
        }
    }

    private fun series(source: Long) = Series(
        sourceId = source, seriesId = "9", name = "EN - Game of Thrones (2011)", categoryId = null, posterUrl = null,
        rating = null, year = null, plot = null, imdbId = "tt0944947",
    )

    private fun episode(source: Long, id: String, season: Int, number: Int) = Episode(
        sourceId = source, seriesId = "9", episodeId = id, season = season, episodeNumber = number, title = id,
        plot = null, durationSeconds = null, stillUrl = null, streamUrl = "http://x/$id",
    )

    private fun movie(source: Long) = Movie(
        sourceId = source, streamId = "1", name = "Dune (2021)", categoryId = null, posterUrl = null, rating = null,
        year = null, plot = null, durationSeconds = null, containerExtension = null, streamUrl = "http://x/film",
        imdbId = "tt1160419",
    )

    private companion object {
        const val EMPTY = """{"intro":null,"recap":null,"outro":null,"post_credits":null,"no_intro":false}"""
        const val FULL = """{"intro":{"start_ms":60000,"end_ms":120000,"start_sec":60,"confidence":0.9,"submission_count":4},
            "recap":null,"outro":{"start_ms":2600000,"end_ms":2700000},"post_credits":null}"""
    }
}
