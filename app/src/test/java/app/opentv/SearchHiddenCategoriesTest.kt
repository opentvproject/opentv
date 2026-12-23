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
import app.opentv.data.model.Movie
import app.opentv.data.model.Series
import app.opentv.data.model.Source
import app.opentv.data.model.SourceKind
import app.opentv.data.model.StreamKind
import app.opentv.data.repo.CatalogRepository
import app.opentv.testing.TestCatalog
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * A Movies or Shows category hidden from its tab is out of Search as well (#145). Up to 0.16.0 its
 * titles were still found.
 *
 * Two providers, and category "1" is a different thing to each of them.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33])
class SearchHiddenCategoriesTest {

    private lateinit var db: OpenTvDatabase
    private lateinit var testCatalog: TestCatalog
    private lateinit var catalog: CatalogRepository
    private val settings = AppSettings.get(ApplicationProvider.getApplicationContext())

    @Before
    fun setUp() = runBlocking<Unit> {
        reset()
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), OpenTvDatabase::class.java)
            .allowMainThreadQueries().build()
        testCatalog = TestCatalog(db, settings)
        catalog = testCatalog.repository
        for (id in listOf(1L, 2L)) db.sources().insert(Source(id = id, name = "Provider $id", kind = SourceKind.XTREAM, url = "http://$id.example"))
        db.categories().upsertAll(
            listOf(
                Category("1", 1, "Foreign Films", StreamKind.MOVIE), Category("2", 1, "Drama", StreamKind.MOVIE),
                Category("1", 2, "Comedy", StreamKind.MOVIE),
                Category("1", 1, "Foreign Shows", StreamKind.SERIES), Category("2", 1, "Crime", StreamKind.SERIES),
            ),
        )
        db.movies().upsertAll(
            listOf(movie(1, "1", "Harbour Abroad"), movie(1, "2", "Harbour Drama"), movie(2, "1", "Harbour Laughs")),
        )
        db.series().upsertAll(listOf(series(1, "1", "Harbour Overseas"), series(1, "2", "Harbour Cops")))
    }

    @After
    fun tearDown() {
        reset()
        testCatalog.close()
        db.close()
    }

    // The settings object outlives the test; leave it as every other test expects it.
    private fun reset() {
        settings.setUserHiddenMovieCategories(emptySet())
        settings.setUserHiddenSeriesCategories(emptySet())
    }

    private suspend fun movies(includeHidden: Boolean = false) =
        catalog.searchMovies("harbour", includeHidden).first().map { it.name }

    private suspend fun shows(includeHidden: Boolean = false) =
        catalog.searchSeries("harbour", includeHidden).first().map { it.name }

    @Test
    fun `nothing hidden finds every title`() = runBlocking<Unit> {
        assertThat(movies()).containsExactly("Harbour Abroad", "Harbour Drama", "Harbour Laughs")
        assertThat(shows()).containsExactly("Harbour Overseas", "Harbour Cops")
    }

    @Test
    fun `a hidden movie category is left out, and only that provider's`() = runBlocking<Unit> {
        settings.setUserHiddenMovieCategories(setOf("1:1"))
        assertThat(movies()).containsExactly("Harbour Drama", "Harbour Laughs")
    }

    @Test
    fun `a hidden show category is left out`() = runBlocking<Unit> {
        settings.setUserHiddenSeriesCategories(setOf("1:1"))
        assertThat(shows()).containsExactly("Harbour Cops")
    }

    @Test
    fun `a hide kept by category name leaves the title out`() = runBlocking<Unit> {
        settings.setUserHiddenMovieCategories(setOf("Foreign Films"))
        assertThat(movies()).containsExactly("Harbour Drama", "Harbour Laughs")
    }

    @Test
    fun `a hide kept by bare id holds for every provider with that id`() = runBlocking<Unit> {
        // How older versions stored it: there is no telling which provider was meant.
        settings.setUserHiddenMovieCategories(setOf("1"))
        assertThat(movies()).containsExactly("Harbour Drama")
    }

    @Test
    fun `asking for hidden categories finds them again`() = runBlocking<Unit> {
        settings.setUserHiddenMovieCategories(setOf("1:1"))
        settings.setUserHiddenSeriesCategories(setOf("1:1"))
        assertThat(movies(includeHidden = true)).containsExactly("Harbour Abroad", "Harbour Drama", "Harbour Laughs")
        assertThat(shows(includeHidden = true)).containsExactly("Harbour Overseas", "Harbour Cops")
    }

    @Test
    fun `a title without a category is never hidden`() = runBlocking<Unit> {
        db.movies().upsertAll(listOf(movie(1, null, "Harbour Loose", streamId = "loose")))
        settings.setUserHiddenMovieCategories(setOf("1:1", "1:2"))
        assertThat(movies()).containsExactly("Harbour Laughs", "Harbour Loose")
    }

    @Test
    fun `a big hidden category does not crowd out the titles that are shown`() = runBlocking<Unit> {
        // More hidden matches than one page of the database read, all sorting before the shown ones.
        db.movies().upsertAll((0 until 2_500).map { movie(1, "1", "Harbour %04d".format(it), streamId = "bulk$it") })
        settings.setUserHiddenMovieCategories(setOf("1:1"))
        assertThat(movies()).containsExactly("Harbour Drama", "Harbour Laughs")
    }

    private fun movie(sourceId: Long, categoryId: String?, name: String, streamId: String = name) = Movie(
        sourceId = sourceId, streamId = streamId, name = name, categoryId = categoryId, posterUrl = null,
        rating = null, year = null, plot = null, durationSeconds = null, containerExtension = "mp4",
        streamUrl = "http://$sourceId.example/movie/$streamId.mp4",
    )

    private fun series(sourceId: Long, categoryId: String?, name: String) = Series(
        sourceId = sourceId, seriesId = name, name = name, categoryId = categoryId,
        posterUrl = null, rating = null, year = null, plot = null,
    )
}
