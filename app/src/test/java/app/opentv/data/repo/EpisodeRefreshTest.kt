/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.data.repo

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import app.opentv.core.ServiceLocator
import app.opentv.data.model.*
import app.opentv.testing.FakeHttpServer
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import org.junit.*
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33])
class EpisodeRefreshTest {
    private val graph get() = ServiceLocator.get(ApplicationProvider.getApplicationContext<Application>())
    private val db get() = graph.database
    private val profile get() = graph.settings.activeProfileId.value
    private fun movie(i: Int, source: Long = 1L, category: String = "m") = Movie(
        id = i.toLong(), sourceId = source, streamId = "v$i", name = "Cinema title $i", categoryId = category,
        posterUrl = null, rating = (i % 10).toDouble(), year = 2001, plot = "Plot number $i", genre = "Drama",
        containerExtension = "mp4", durationSeconds = 6200, streamUrl = "http://127.0.0.1:9/movie/$i",
        addedMillis = i * 1000L,
    )

    @Before fun setup() = runBlocking<Unit> {
        ServiceLocator.resetForTests()
        db.sources().insert(Source(id = 1, name = "Studio", kind = SourceKind.XTREAM, url = "http://127.0.0.1:9"))
        db.categories().upsertAll(listOf(Category("m", 1, "Spotlight", StreamKind.MOVIE),
            Category("n", 1, "Classics", StreamKind.MOVIE, sortIndex = 1),
            Category("s", 1, "Serials", StreamKind.SERIES)))
        db.movies().upsertAll((1..18).map { movie(it) } + movie(19, category = "n"))
        db.series().upsertAll(listOf(Series(id = 1, sourceId = 1, seriesId = "one", name = "High tide", categoryId = "s",
            posterUrl = null, rating = 7.5, year = 2024, plot = "One storm.", genre = "Drama")))
        db.episodes().upsertAll((1..8).map { i ->
            Episode(i.toLong(), 1, "one", "$i", 1 + (i - 1) / 4, (i - 1) % 4 + 1, "Wave $i",
                "In this episode $i", 1800, null, "http://127.0.0.1:9/tv/$i")
        })
    }
    @After fun teardown() {
        graph.scope.cancel()
        runBlocking(Dispatchers.IO) { db.clearAllTables() }
        ServiceLocator.resetForTests()
    }

    private val answer = """{"info":{"genre":"Science"},"episodes":{"1":[
        {"id":101,"episode_num":1,"title":"Moonrise","season":1},
        {"id":102,"episode_num":2,"title":"Sunrise","season":1}]}}"""

    @Test fun metadataUpdatePreservesUserAndProviderChanges() = runBlocking<Unit> {
        val film = db.movies().byId(1)!!
        val show = db.series().byId(1)!!
        db.movies().upsertAll(listOf(film.copy(streamUrl = "new address", favourite = true)))
        db.series().setFavourite(1, true)
        val updated = db.movies().enrich(film.copy(director = "Joe", streamUrl = "expired"))!!
        assertThat(updated.favourite).isTrue()
        assertThat(updated.streamUrl).isEqualTo("new address")
        assertThat(updated.director).isEqualTo("Joe")
        val series = db.series().enrich(show.copy(cast = "Jane"))!!
        assertThat(series.favourite).isTrue()
        assertThat(series.cast).isEqualTo("Jane")
        assertThat(db.series().enrich(show.copy(seriesId = "different"))).isNull()
        assertThat(db.movies().enrich(film.copy(sourceId = 5))).isNull()
    }

    @Test fun oldEpisodeAndArtworkRequestsCannotWriteAfterProviderChange() = runBlocking<Unit>(Dispatchers.IO) {
        val release = java.util.concurrent.CountDownLatch(1)
        val waiting = java.util.concurrent.CountDownLatch(2)
        FakeHttpServer {
            waiting.countDown()
            release.await(10, java.util.concurrent.TimeUnit.SECONDS)
            FakeHttpServer.Response(200,
                """{"info":{"cast":"Old cast"},"episodes":{"1":[{"id":151,"title":"Old title","episode_num":1}]}}""")
        }.use { station ->
            val first = db.sources().byId(1)!!.copy(url = station.url, username = "one", password = "old")
            db.sources().update(first)
            db.series().upsertAll(listOf(db.series().byId(1)!!.copy(genre = null)))
            db.movies().upsertAll(listOf(movie(1).copy(genre = null)))
            val repo = graph.catalogRepository
            val movie = async { repo.movieDetail(1) }
            val show = async { repo.seriesDetail(1) }
            val episodes = async { repo.ensureEpisodes(first, "one") }
            try {
                assertThat(waiting.await(5, java.util.concurrent.TimeUnit.SECONDS)).isTrue()
                db.sources().update(first.copy(password = "different"))
            } finally {
                release.countDown()
            }
            movie.await()
            show.await()
            assertThat(episodes.await()).isFalse()
            assertThat(db.episodes().byEpisodeIds(1, listOf("151"))).isEmpty()
            assertThat(db.movies().byId(1)?.cast).isNull()
            assertThat(db.series().byId(1)?.cast).isNull()
        }
    }
    @Test fun paddedEpisodeIdKeepsItsSavedProgressWhenRefreshed() = runBlocking<Unit> {
        val original = db.episodes().byId(1)!!
        db.episodes().upsertAll(listOf(original.copy(episodeId = "  101 ")))
        val progress = PlaybackPosition(profile, "ep:1", 36000, 180000, 100)
        graph.playbackPositions.upsert(progress)
        FakeHttpServer { FakeHttpServer.Response(200, answer) }.use { station ->
            val source = db.sources().byId(1)!!.copy(url = station.url)
            db.sources().update(source)
            assertThat(graph.catalogRepository.ensureEpisodes(source, "one")).isTrue()
            val refreshed = db.episodes().all().filter { it.episodeId.trim() == "101" }
            assertThat(refreshed.single().id).isEqualTo(original.id)
            assertThat(refreshed.single().streamUrl).endsWith("/101.mp4")
            assertThat(db.episodes().byId(8)).isNotNull()
            assertThat(graph.playbackPositions.get(profile, "ep:1")).isEqualTo(progress)
        }
    }

    @Test fun playbackAndBadgesSkipTheSameBrokenEpisodesAsTheGuide() = runBlocking<Unit> {
        val original = db.episodes().byId(1)!!
        db.episodes().deleteForSource(1)
        db.episodes().upsertAll(listOf(original, original.copy(id = 2, episodeNumber = 2, episodeId = "true"),
            original.copy(id = 3, episodeNumber = 3, episodeId = "3")))
        val rows = db.episodes().observeForSeries(1, "one").first()
        assertThat(rows.map { it.id }).containsExactly(1L, 3L)
        assertThat(db.episodes().nextForSeries(1, "one", 1, 1)?.id).isEqualTo(3)
        val positions = graph.playbackPositions
        positions.upsertAll(listOf(PlaybackPosition(profile, "ep:1", 180000, 180000, 100),
            PlaybackPosition(profile, "ep:2", 51000, 180000, 200), PlaybackPosition.watched(profile, "ep:3", 90)))
        assertThat(positions.seriesShelfProgress(profile).first().single().isWatched).isTrue()
        assertThat(positions.lastOfShows(profile).single().position.mediaKey).isEqualTo("ep:1")
        assertThat(positions.get(profile, "ep:2")).isNotNull()
    }

    @Test fun aPaddedDuplicateCannotPutTwoCopiesOnTheEpisodeStrip() = runBlocking<Unit> {
        val original = db.episodes().byId(1)!!
        db.episodes().upsertAll(listOf(original.copy(id = 20, episodeId = " 1 ")))
        val rows = db.episodes().observeForSeries(1, "one").first()
        assertThat(rows.map { it.id }).hasSize(8)
        assertThat(rows.first().id).isEqualTo(1)
    }

    @Test fun duplicateEpisodeRefreshKeepsEachProfilesLatestProgress() = runBlocking<Unit> {
        val source = db.sources().byId(1)!!
        val original = db.episodes().byId(1)!!
        val episodes = db.episodes()
        episodes.upsertAll(listOf(original.copy(id = 20, episodeId = " 1 ")))
        val positions = graph.playbackPositions
        val only = PlaybackPosition(profile, "ep:20", 80000, 180000, 130)
        val newer = only.copy(profileId = profile + 1, mediaKey = "ep:1", positionMillis = 91000, updatedAtMillis = 150)
        val older = newer.copy(profileId = profile + 2, updatedAtMillis = 95)
        positions.upsertAll(listOf(only, only.copy(profileId = profile + 1), newer, only.copy(profileId = profile + 2), older))
        episodes.storeXtream(source, "one", listOf(original))
        assertThat(positions.lastOfShows(profile).single().position).isEqualTo(only.copy(mediaKey = "ep:1"))
        assertThat(positions.observeShow(profile + 1, 1, "one").first().single()).isEqualTo(newer)
        assertThat(positions.get(profile + 2, "ep:1")).isEqualTo(only.copy(profileId = profile + 2, mediaKey = "ep:1"))
        positions.delete(profile + 1, "ep:1")
        episodes.storeXtream(source, "one", listOf(original))
        assertThat(positions.get(profile + 1, "ep:1")).isNull()
    }

    @Test fun duplicateRefreshPreservesOfflineFilesAndTheirSharedResumeKey() = runBlocking<Unit> {
        val source = db.sources().byId(1)!!
        val original = db.episodes().byId(1)!!
        db.episodes().upsertAll(listOf(original.copy(id = 20, episodeId = " 1 ")))
        val originalDownload = Download(id = 1, sourceId = 1, mediaKey = "ep:1", title = original.title,
            streamUrl = original.streamUrl, filePath = "/episode.mp4", status = DownloadStatus.COMPLETED)
        val legacy = originalDownload.copy(id = 2, mediaKey = "ep:20", filePath = "/other.mp4")
        db.downloads().insert(originalDownload)
        db.downloads().insert(legacy)
        db.episodes().storeXtream(source, "one", listOf(original))
        assertThat(db.downloads().byId(1)).isEqualTo(originalDownload)
        assertThat(db.downloads().byId(2)).isEqualTo(legacy.copy(mediaKey = originalDownload.mediaKey))
        val repo = DownloadRepository(db.downloads())
        suspend fun preferred(id: Long) {
            assertThat(repo.byMediaKey("ep:1")?.id).isEqualTo(id)
            assertThat(repo.observeByMediaKey("ep:1").first()?.id).isEqualTo(id)
            assertThat(repo.downloadsByKey().first()["ep:1"]?.id).isEqualTo(id)
        }
        preferred(2)
        repo.setStatus(2, DownloadStatus.FAILED)
        preferred(1)
        repo.setStatus(2, DownloadStatus.DOWNLOADING)
        preferred(1)
        repo.setStatus(1, DownloadStatus.FAILED)
        preferred(2)
        assertThat(repo.observeAll().first()).hasSize(2)
    }
}
