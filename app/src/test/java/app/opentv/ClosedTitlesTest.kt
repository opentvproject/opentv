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
import app.opentv.data.repo.PersonTitle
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
 * What is in a hidden category of films or shows is out of Search and of every row, not just out of the
 * list of categories as up to 0.16.0 (#145).
 *
 * There are two providers here, and what is number 1 to one of them is number 2 to the other. Films and
 * shows count their categories by themselves too.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33])
class ClosedTitlesTest {

    private lateinit var db: OpenTvDatabase
    private lateinit var catalog: TestCatalog
    private val settings = AppSettings.get(ApplicationProvider.getApplicationContext())
    private val library get() = catalog.repository

    @Before
    fun setUp() = runBlocking<Unit> {
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), OpenTvDatabase::class.java)
            .allowMainThreadQueries().build()
        catalog = TestCatalog(db, settings)
        for (id in listOf(1L, 2L)) db.sources().insert(Source(id = id, name = "Provider $id", kind = SourceKind.XTREAM, url = "http://$id.example"))
        db.categories().upsertAll(
            listOf(StreamKind.MOVIE, StreamKind.SERIES).flatMap { kind ->
                listOf(
                    Category("1", 1, "Drama", kind), Category("2", 1, "UK| Foreign", kind),
                    Category("1", 2, "Foreign", kind), Category("2", 2, "Drama", kind),
                )
            },
        )
        db.movies().upsertAll(listOf(film(1, "1", "A"), film(1, "2", "B"), film(2, "1", "C"), film(2, "2", "D"), film(2, null, "E")))
        db.series().upsertAll(listOf(show(1, "1", "A"), show(1, "2", "B"), show(2, "1", "C"), show(2, "2", "D")))
    }

    @After
    fun tearDown() {
        for (kind in StreamKind.entries) settings.showAllCategories(kind)
        catalog.close()
        db.close()
    }

    private fun film(source: Long, category: String?, letter: String) = Movie(
        sourceId = source, streamId = letter, name = "Tide $letter", categoryId = category, posterUrl = null, rating = null, year = null,
        plot = null, durationSeconds = null, containerExtension = null, streamUrl = "http://$source.example/$letter", genre = "Drama",
        cast = "Alex Reef", director = "Sam Quay",
    )

    private fun show(source: Long, category: String, letter: String) = Series(
        sourceId = source, seriesId = letter, name = "Tide $letter", categoryId = category, posterUrl = null, rating = null, year = null,
        plot = null, genre = "Drama", cast = "Alex Reef",
    )

    private fun List<Movie>.letters() = joinToString("") { it.streamId }.toSortedSet().joinToString("")
    private fun List<Series>.showLetters() = joinToString("") { it.seriesId }.toSortedSet().joinToString("")

    /** The films every way of getting at them has, which has to be the same everywhere. */
    private suspend fun films(): String {
        val ways = mapOf(
            "Search" to library.searchMovies("tide").first().letters(),
            "the newest" to library.recentlyAddedMovies().first().letters(),
            "the genres" to library.allMovies().letters(),
            "a person" to library.titlesWithPerson("Reef").filterIsInstance<PersonTitle.MovieItem>().map { it.movie }.letters(),
            "a director" to library.titlesWithPerson("Quay").filterIsInstance<PersonTitle.MovieItem>().map { it.movie }.letters(),
        )
        assertThat(ways.values.toSet()).hasSize(1)
        assertThat(library.movieCount()).isEqualTo(ways.values.first().length)
        return ways.values.first()
    }

    private suspend fun shows(): String {
        val ways = mapOf(
            "Search" to library.searchSeries("tide").first().showLetters(),
            "the newest" to library.recentlyAddedSeries().first().showLetters(),
            "the genres" to library.allSeries().showLetters(),
            "a person" to library.titlesWithPerson("Reef").filterIsInstance<PersonTitle.SeriesItem>().map { it.series }.showLetters(),
        )
        assertThat(ways.values.toSet()).hasSize(1)
        assertThat(library.seriesCount()).isEqualTo(ways.values.first().length)
        return ways.values.first()
    }

    @Test
    fun `a hidden category of films is hidden everywhere, at its own provider only`() = runBlocking<Unit> {
        assertThat(films()).isEqualTo("ABCDE")

        settings.toggleCategoryHidden(StreamKind.MOVIE, "1:2")
        assertThat(films()).isEqualTo("ACDE")
        settings.toggleCategoryHidden(StreamKind.MOVIE, "2:1")
        assertThat(films()).isEqualTo("ADE")
        // The shows have categories of their own, under the same numbers.
        assertThat(shows()).isEqualTo("ABCD")

        settings.toggleCategoryHidden(StreamKind.MOVIE, "1:2")
        assertThat(films()).isEqualTo("ABDE")
        settings.showAllCategories(StreamKind.MOVIE)
        assertThat(films()).isEqualTo("ABCDE")
    }

    @Test
    fun `and so is one of shows`() = runBlocking<Unit> {
        settings.toggleCategoryHidden(StreamKind.SERIES, "2:2")
        assertThat(shows()).isEqualTo("ABC")
        assertThat(films()).isEqualTo("ABCDE")
    }

    @Test
    fun `nothing from there is offered as more of the same`() = runBlocking<Unit> {
        settings.toggleCategoryHidden(StreamKind.MOVIE, "1:2")
        settings.toggleCategoryHidden(StreamKind.SERIES, "1:2")
        val film = db.movies().byStreamUrl("http://1.example/A")!!
        assertThat(library.moreLikeThis(film).letters()).isEqualTo("CDE")
        // Without a genre it is what else there is in the category, which is hidden itself when the film is a favourite.
        val hidden = db.movies().byStreamUrl("http://1.example/B")!!
        db.movies().upsertAll(listOf(film(1, "2", "F")))
        assertThat(library.moreLikeThis(hidden.copy(genre = null))).isEmpty()
        val show = db.series().byProviderId(1, "A")!!
        assertThat(library.moreLikeThisSeries(show).showLetters()).isEqualTo("CD")
        assertThat(library.moreLikeThisSeries(show.copy(genre = null, categoryId = "2"))).isEmpty()
    }

    @Test
    fun `a favourite stays one`() = runBlocking<Unit> {
        db.movies().setFavourite(db.movies().byStreamUrl("http://1.example/B")!!.id, true)
        settings.toggleCategoryHidden(StreamKind.MOVIE, "1:2")
        assertThat(library.observeFavouriteMovies().first().letters()).isEqualTo("B")
    }

    /** Someone who only wants their own language hides hundreds, more than a question can have parts on an older Android. */
    @Test
    fun `any number of categories can be hidden`() = runBlocking<Unit> {
        val many = (100..2_500).map { Category("$it", 1, "Category $it", StreamKind.MOVIE) }
        db.categories().upsertAll(many)
        db.movies().upsertAll(many.map { film(1, it.id, "n${it.id}").copy(name = "Tide 0") })
        assertThat(library.movieCount()).isEqualTo(5 + many.size)
        settings.hideCategories(StreamKind.MOVIE, many.map { "1:${it.id}" }.toSet())
        // They would come first, and there are more of them than Search looks at.
        assertThat(films()).isEqualTo("ABCDE")
    }
}
