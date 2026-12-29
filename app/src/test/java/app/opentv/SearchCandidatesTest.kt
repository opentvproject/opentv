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
import app.opentv.data.db.ChannelDao
import app.opentv.data.db.MovieDao
import app.opentv.data.db.SeriesDao
import app.opentv.data.model.Category
import app.opentv.data.model.Channel
import app.opentv.data.model.Movie
import app.opentv.data.model.Series
import app.opentv.data.model.Source
import app.opentv.data.model.SourceKind
import app.opentv.data.model.StreamKind
import app.opentv.testing.TestCatalog
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.async
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33])
class SearchCandidatesTest {
    private lateinit var db: OpenTvDatabase
    private lateinit var catalog: TestCatalog

    @Before
    fun setUp() = runBlocking<Unit> {
        val app = ApplicationProvider.getApplicationContext<Application>()
        db = Room.inMemoryDatabaseBuilder(app, OpenTvDatabase::class.java).allowMainThreadQueries().build()
        catalog = TestCatalog(db, AppSettings.get(app))
        db.sources().insert(Source(id = 1, name = "Provider", kind = SourceKind.XTREAM, url = "http://example.invalid"))
    }

    @After
    fun tearDown() {
        catalog.close()
        db.close()
    }

    private fun movie(id: Long, name: String) = Movie(
        id = id, sourceId = 1, streamId = "$id", name = name, categoryId = null,
        posterUrl = "http://example.invalid/$id.jpg", rating = null, year = 2026,
        plot = "Large plot ".repeat(1_000), durationSeconds = 7_200, containerExtension = "mp4",
        streamUrl = "http://example.invalid/$id.mp4",
    )

    @Test
    fun `loose false positives are discarded before loading full movie records and order is retained`() = runBlocking<Unit> {
        // "___" over-matches everything: only the exact accent-blind matches survive.
        db.movies().upsertAll((1L..250L).map { movie(it, "Other %03d".format(it)) } +
            listOf(movie(900, "Zoo Two"), movie(800, "Zóó One")))
        val found = catalog.repository.searchMovies("zoo").first()
        assertThat(found.map { it.id }).containsExactly(900L, 800L).inOrder()
        assertThat(found.first()).isEqualTo(db.movies().byId(900))
        assertThat(found.last().plot).isEqualTo("Large plot ".repeat(1_000))
        assertThat(catalog.repository.searchMovies("not present").first()).isEmpty()
    }

    @Test
    fun `series full records follow candidate order rather than primary key order`() = runBlocking<Unit> {
        db.series().upsertAll(listOf(
            Series(id = 9, sourceId = 1, seriesId = "9", name = "Zoo Alpha", categoryId = null,
                posterUrl = null, rating = null, year = 2026, plot = "Plot Alpha"),
            Series(id = 2, sourceId = 1, seriesId = "2", name = "Zoo Beta", categoryId = null,
                posterUrl = null, rating = null, year = 2025, plot = "Plot Beta"),
        ))
        val found = catalog.repository.searchSeries("zoo").first()
        assertThat(found.map { it.id }).containsExactly(9L, 2L).inOrder()
        assertThat(found.map { it.plot }).containsExactly("Plot Alpha", "Plot Beta").inOrder()
    }

    @Test
    fun `channel full records retain favourites and candidate order`() = runBlocking<Unit> {
        fun channel(id: Long, name: String, favourite: Boolean) = Channel(
            id = id, sourceId = 1, streamId = "$id", name = name, displayName = name,
            categoryId = null, logoUrl = "http://example.invalid/$id.png", epgChannelId = "guide$id",
            number = null, streamUrl = "http://example.invalid/$id.ts", favourite = favourite,
        )
        db.channels().upsertAll(listOf(channel(2, "Zoo Alpha", false), channel(9, "Zoo Beta", true)))
        val found = catalog.repository.searchChannels("zoo").first()
        assertThat(found.map { it.id }).containsExactly(9L, 2L).inOrder()
        assertThat(found.first()).isEqualTo(db.channels().byId(9))
    }

    @Test
    fun `a metadata-only update invalidates the lightweight search`() = runBlocking<Unit> {
        db.movies().upsertAll(listOf(movie(1, "Zoo")))
        withTimeout(10_000) {
            val observed = CompletableDeferred<Unit>()
            val changed = async {
                catalog.repository.searchMovies("zoo").first {
                    if (it.singleOrNull()?.plot == movie(1, "Zoo").plot) observed.complete(Unit)
                    it.singleOrNull()?.plot == "Updated plot"
                }
            }
            observed.await()
            db.movies().upsertAll(listOf(movie(1, "Zoo").copy(plot = "Updated plot")))
            assertThat(changed.await().single().plot).isEqualTo("Updated plot")
        }
    }

    @Test
    fun `large matching catalogue still returns only one bounded result set`() = runBlocking<Unit> {
        db.movies().upsertAll((1L..250L).map { movie(it, "Zoo %03d".format(251 - it)) })
        val found = catalog.repository.searchMovies("zoo").first()
        assertThat(found).hasSize(200)
        assertThat(found.map { it.name }).isInOrder()
        assertThat(found.first().id).isEqualTo(250L)
    }

    @Test
    fun `channel changes between candidate selection and hydration do not leak into results`() = runBlocking<Unit> {
        val settings = AppSettings.get(ApplicationProvider.getApplicationContext())
        val closed = AppSettings.categoryKey(1, "closed")
        val original = (1L..3L).map {
            Channel(id = it, sourceId = 1, streamId = "$it", name = "Zoo $it", displayName = "Zoo $it",
                categoryId = null, logoUrl = null, epgChannelId = null, number = null,
                streamUrl = "http://example.invalid/$it.ts")
        }
        db.channels().upsertAll(original)
        settings.setCategoriesOff(listOf(closed), true)
        try {
            var changed = false
            val channels = object : ChannelDao by db.channels() {
                override suspend fun searchByIds(ids: List<Long>, includeHidden: Boolean): List<Channel> {
                    if (!changed) {
                        changed = true
                        assertThat(ids).hasSize(3)
                        db.channels().upsertAll(listOf(
                            original[0].copy(name = "Other", displayName = "Other"),
                            original[1].copy(hidden = true),
                            original[2].copy(categoryId = "closed"),
                        ))
                    }
                    return db.channels().searchByIds(ids, includeHidden)
                }
            }
            TestCatalog(db, settings, channels = channels).use {
                assertThat(it.repository.searchChannels("zoo").first()).isEmpty()
            }
        } finally {
            settings.setCategoriesOff(listOf(closed), false)
        }
    }

    @Test
    fun `movie hydration rechecks names categories and source switches`() = runBlocking<Unit> {
        val settings = AppSettings.get(ApplicationProvider.getApplicationContext())
        db.sources().insert(Source(id = 2, name = "Off", kind = SourceKind.XTREAM, url = "http://off.invalid", enabled = false))
        db.categories().upsertAll(listOf(Category("closed", 1, "Closed", StreamKind.MOVIE)))
        val original = (1L..3L).map { movie(it, "Zoo $it") }
        db.movies().upsertAll(original)
        settings.setUserHiddenMovieCategories(setOf("1:closed"))
        try {
            var changed = false
            val movies = object : MovieDao by db.movies() {
                override suspend fun searchByIds(ids: List<Long>, closed: String): List<Movie> {
                    if (!changed) {
                        changed = true
                        assertThat(ids).hasSize(3)
                        db.movies().upsertAll(listOf(
                            original[0].copy(name = "Other"),
                            original[1].copy(categoryId = "closed"),
                            original[2].copy(sourceId = 2),
                        ))
                    }
                    return db.movies().searchByIds(ids, closed)
                }
            }
            TestCatalog(db, settings, movies = movies).use {
                assertThat(it.repository.searchMovies("zoo").first()).isEmpty()
            }
        } finally {
            settings.setUserHiddenMovieCategories(emptySet())
        }
    }

    @Test
    fun `series hydration rechecks names and closed categories`() = runBlocking<Unit> {
        val settings = AppSettings.get(ApplicationProvider.getApplicationContext())
        db.categories().upsertAll(listOf(Category("closed", 1, "Closed", StreamKind.SERIES)))
        val original = (1L..2L).map {
            Series(id = it, sourceId = 1, seriesId = "$it", name = "Zoo $it", categoryId = null,
                posterUrl = null, rating = null, year = null, plot = null)
        }
        db.series().upsertAll(original)
        settings.setUserHiddenSeriesCategories(setOf("1:closed"))
        try {
            var changed = false
            val series = object : SeriesDao by db.series() {
                override suspend fun searchByIds(ids: List<Long>, closed: String): List<Series> {
                    if (!changed) {
                        changed = true
                        assertThat(ids).hasSize(2)
                        db.series().upsertAll(listOf(
                            original[0].copy(name = "Other"),
                            original[1].copy(categoryId = "closed"),
                        ))
                    }
                    return db.series().searchByIds(ids, closed)
                }
            }
            TestCatalog(db, settings, series = series).use {
                assertThat(it.repository.searchSeries("zoo").first()).isEmpty()
            }
        } finally {
            settings.setUserHiddenSeriesCategories(emptySet())
        }
    }
}
