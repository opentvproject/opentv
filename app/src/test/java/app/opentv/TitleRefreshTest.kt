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
import app.opentv.data.model.Category
import app.opentv.data.model.Channel
import app.opentv.data.model.Episode
import app.opentv.data.model.Movie
import app.opentv.data.model.Recording
import app.opentv.data.model.RecordingStatus
import app.opentv.data.model.Series
import app.opentv.data.model.Source
import app.opentv.data.model.SourceKind
import app.opentv.data.model.StreamKind
import app.opentv.data.remote.StalkerApi
import app.opentv.data.remote.XtreamApi
import app.opentv.data.repo.SourceRepository
import app.opentv.testing.TestCatalog
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Refreshing films, shows and episodes that are stored already. The live list has [CatalogueRefreshTest]. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33])
class TitleRefreshTest {

    private lateinit var db: OpenTvDatabase

    @Before
    fun setUp() {
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), OpenTvDatabase::class.java)
            .allowMainThreadQueries().build()
    }

    @After
    fun tearDown() = db.close()

    private fun film(id: String, login: String = "old", sourceId: Long = 7) = Movie(
        sourceId = sourceId,
        streamId = id,
        name = "Film $id",
        categoryId = "c1",
        posterUrl = "http://panel/$login/poster/$id.jpg",
        rating = null,
        year = null,
        plot = null,
        durationSeconds = null,
        containerExtension = "mkv",
        streamUrl = "http://panel/movie/$login/$id.mkv",
    )

    private fun show(id: String) = Series(
        sourceId = 7, seriesId = id, name = "Show $id", categoryId = "c2",
        posterUrl = "http://panel/old/$id.jpg", rating = null, year = null, plot = null,
    )

    private fun episode(id: String, login: String = "old", showId: String = "s1") = Episode(
        sourceId = 7, seriesId = showId, episodeId = id, season = 1, episodeNumber = 1, title = "Ep $id",
        plot = null, durationSeconds = null, stillUrl = null, streamUrl = "http://panel/series/$login/$id.mkv",
    )

    private suspend fun films() = db.movies().all().associateBy { it.streamId }

    @Test
    fun `a film that is stored already takes the new address and keeps what is the user's`() = runBlocking<Unit> {
        db.movies().store(7, listOf(film("1"), film("2")))
        val before = films().getValue("1")
        db.movies().setFavourite(before.id, true)

        db.movies().store(7, listOf(film("1", login = "new"), film("2", login = "new")))

        val after = films().getValue("1")
        assertThat(after.streamUrl).isEqualTo("http://panel/movie/new/1.mkv")
        assertThat(after.id).isEqualTo(before.id)
        assertThat(after.favourite).isTrue()
        assertThat(films()).hasSize(2)
    }

    @Test
    fun `details that were looked up stay, until the provider has something to say`() = runBlocking<Unit> {
        db.movies().store(7, listOf(film("1")))
        val stored = films().getValue("1")
        db.movies().upsertAll(listOf(stored.copy(plot = "A keeper finds a letter.", imdbId = "tt1", genre = "Drama", addedMillis = 5)))

        db.movies().store(7, listOf(film("1").copy(genre = "Mystery")))

        val after = films().getValue("1")
        assertThat(after.plot).isEqualTo("A keeper finds a letter.")
        assertThat(after.imdbId).isEqualTo("tt1")
        assertThat(after.addedMillis).isEqualTo(5)
        assertThat(after.genre).isEqualTo("Mystery")
    }

    @Test
    fun `a duplicate in a later batch cannot overwrite the first listing`() = runBlocking<Unit> {
        val incoming = (1..1001).map { film(it.toString()) } + film("1").copy(name = "Duplicate")
        db.movies().store(7, incoming, complete = true)
        val saved = films()
        assertThat(saved).hasSize(1001)
        assertThat(saved.getValue("1").name).isEqualTo("Film 1")
    }

    @Test
    fun `a film listed twice is stored once`() = runBlocking<Unit> {
        db.movies().store(7, listOf(film("1"), film("1").copy(name = "Again")))
        assertThat(films().values.map { it.name }).containsExactly("Film 1")
        db.movies().store(7, listOf(film("1"), film("1").copy(name = "Again")))
        assertThat(films().values.map { it.name }).containsExactly("Film 1")
    }

    @Test
    fun `only a complete list takes films away, and only that provider's`() = runBlocking<Unit> {
        // More than one part, and more than SQLite takes variables at once.
        val many = (1..1200).map { film("$it") }
        db.movies().store(7, many)
        db.movies().store(8, listOf(film("1", sourceId = 8), film("1200", sourceId = 8)))

        db.movies().store(7, many.take(5))
        assertThat(db.movies().count()).isEqualTo(1202)

        db.movies().store(7, many.take(5), complete = true)
        assertThat(db.movies().all().filter { it.sourceId == 7L }.map { it.streamId }).containsExactly("1", "2", "3", "4", "5")
        assertThat(db.movies().all().filter { it.sourceId == 8L }).hasSize(2)

        db.movies().store(7, emptyList(), complete = true)
        assertThat(db.movies().all().map { it.sourceId }.toSet()).containsExactly(8L)
    }

    @Test
    fun `shows and episodes are refreshed the same way`() = runBlocking<Unit> {
        db.series().store(7, listOf(show("s1"), show("s2")))
        val before = db.series().all().first { it.seriesId == "s1" }
        db.series().setFavourite(before.id, true)
        db.series().store(7, listOf(show("s1").copy(name = "Harbour Lights", posterUrl = null)), complete = true)
        val after = db.series().all().single()
        assertThat(after).isEqualTo(before.copy(name = "Harbour Lights", favourite = true))

        db.episodes().store(7, "s1", listOf(episode("e1"), episode("e2")))
        db.episodes().store(7, "s2", listOf(episode("e1-other", showId = "s2")))
        val first = db.episodes().byEpisodeIds(7, listOf("e1")).single()
        db.episodes().store(7, "s1", listOf(episode("e1", login = "new"), episode("e3")), complete = true)
        assertThat(db.episodes().byEpisodeIds(7, listOf("e1")).single())
            .isEqualTo(first.copy(streamUrl = "http://panel/series/new/e1.mkv"))
        assertThat(db.episodes().storedIds(7, "s1").map { it.itemId }).containsExactly("e1", "e3")
        assertThat(db.episodes().storedIds(7, "s2")).hasSize(1)
    }

    @Test
    fun `moving addresses changes how they begin, and nothing that only looks like it`() = runBlocking<Unit> {
        val moved = film("1").copy(
            streamUrl = "http://nas:32400/library/1.mkv?back=http://nas:32400/",
            posterUrl = "http://nas:32400/thumb/1",
            backdropUrl = null,
        )
        // Another port that starts the same, and a picture from somewhere else.
        val lookalike = film("2").copy(streamUrl = "http://nas:324001/library/2.mkv", posterUrl = "https://image.example/2.jpg")
        db.movies().store(7, listOf(moved, lookalike))
        db.movies().store(8, listOf(moved.copy(sourceId = 8)))
        db.series().store(7, listOf(show("s1").copy(posterUrl = "http://nas:32400/thumb/s1")))
        db.episodes().store(7, "s1", listOf(episode("e1").copy(streamUrl = "http://nas:32400/e1", stillUrl = "http://nas:32400/still")))
        db.channels().upsertAll(
            listOf(
                Channel(
                    sourceId = 7, streamId = "c", name = "One", categoryId = null, logoUrl = "http://nas:32400/logo",
                    epgChannelId = null, number = 1, streamUrl = "http://nas:32400/live/c",
                ),
            ),
        )

        val from = "http://nas:32400/"
        val to = "https://10-0-0-2.plex.direct:32400/"
        db.movies().moveAddresses(7, from, to)
        db.series().moveAddresses(7, from, to)
        db.episodes().moveAddresses(7, from, to)
        db.channels().moveAddresses(7, from, to)

        val after = db.movies().all().associateBy { it.sourceId to it.streamId }
        assertThat(after.getValue(7L to "1").streamUrl).isEqualTo("${to}library/1.mkv?back=http://nas:32400/")
        assertThat(after.getValue(7L to "1").posterUrl).isEqualTo("${to}thumb/1")
        assertThat(after.getValue(7L to "1").backdropUrl).isNull()
        assertThat(after.getValue(7L to "2").streamUrl).isEqualTo("http://nas:324001/library/2.mkv")
        assertThat(after.getValue(7L to "2").posterUrl).isEqualTo("https://image.example/2.jpg")
        assertThat(after.getValue(8L to "1").streamUrl).startsWith(from)
        assertThat(db.series().all().single().posterUrl).isEqualTo("${to}thumb/s1")
        val episode = db.episodes().byEpisodeIds(7, listOf("e1")).single()
        assertThat(listOf(episode.streamUrl, episode.stillUrl)).containsExactly("${to}e1", "${to}still")
        val channel = db.channels().forSource(7).single()
        assertThat(listOf(channel.streamUrl, channel.logoUrl)).containsExactly("${to}live/c", "${to}logo")
    }

    @Test
    fun `changing a provider's login changes it in what is stored and booked`() = runBlocking<Unit> {
        val settings = AppSettings.get(ApplicationProvider.getApplicationContext())
        TestCatalog(db, settings).use { catalog ->
            val api = XtreamApi(OkHttpClient())
            val sources = SourceRepository(db.sources(), api, StalkerApi(OkHttpClient()), catalog.repository::sourceEdited)
            val old = Source(name = "P", kind = SourceKind.XTREAM, url = "http://old.example:8080", username = "u", password = "p")
            val id = sources.save(old)
            val before = sources.byId(id)!!
            db.movies().store(id, listOf(film("1", sourceId = id).copy(streamUrl = api.vodStreamUrl(before, "1", "mkv"))))
            db.episodes().store(
                id, "s1", listOf(episode("e1").copy(sourceId = id, streamUrl = api.seriesStreamUrl(before, "e1", "mkv"))),
            )
            fun recording(status: RecordingStatus) = Recording(
                channelId = 1, sourceId = id, channelName = "One", title = "News", filePath = "/$status",
                streamUrl = api.liveStreamUrl(before, "5"), userAgent = "x", status = status,
            )
            db.recordings().insert(recording(RecordingStatus.SCHEDULED))
            db.recordings().insert(recording(RecordingStatus.COMPLETED))
            settings.setVodSyncedAtMillis(id, 99)

            // A new name alone changes nothing else.
            sources.save(before.copy(name = "Provider"))
            assertThat(settings.vodSyncedAtMillis(id)).isEqualTo(99)

            sources.save(before.copy(url = "https://new.example/", password = "p2"))

            assertThat(db.movies().all().single().streamUrl).isEqualTo("https://new.example/movie/u/p2/1.mkv")
            assertThat(db.episodes().all().single().streamUrl).isEqualTo("https://new.example/series/u/p2/e1.mkv")
            assertThat(db.recordings().all().associate { it.status to it.streamUrl }).containsExactly(
                RecordingStatus.SCHEDULED, "https://new.example/live/u/p2/5.m3u8",
                RecordingStatus.COMPLETED, "http://old.example:8080/live/u/p/5.m3u8",
            )
            assertThat(settings.vodSyncedAtMillis(id)).isEqualTo(0)
        }
    }

    @Test
    fun `categories that are gone are removed for one kind only`() = runBlocking<Unit> {
        for (id in listOf(7L, 8L)) db.sources().insert(Source(id = id, name = "Home", kind = SourceKind.JELLYFIN, url = "http://nas:8096"))
        fun category(id: String, kind: StreamKind, sourceId: Long = 7) = Category(id = id, sourceId = sourceId, name = id, kind = kind)
        db.categories().upsertAll(
            listOf(
                category("a", StreamKind.MOVIE), category("b", StreamKind.MOVIE), category("a", StreamKind.SERIES),
                category("b", StreamKind.MOVIE, sourceId = 8),
            ),
        )
        db.categories().deleteAllBut(7, StreamKind.MOVIE, listOf("a"))
        assertThat(db.categories().allByKind(StreamKind.MOVIE).map { it.sourceId to it.id }).containsExactly(7L to "a", 8L to "b")
        db.categories().deleteAllBut(7, StreamKind.MOVIE, emptyList())
        assertThat(db.categories().allByKind(StreamKind.MOVIE).map { it.sourceId }).containsExactly(8L)
        assertThat(db.categories().allByKind(StreamKind.SERIES)).hasSize(1)
    }
}
