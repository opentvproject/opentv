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
import app.opentv.data.model.Movie
import app.opentv.data.model.Series
import app.opentv.data.model.Source
import app.opentv.data.model.SourceKind
import app.opentv.testing.TestCatalog
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import kotlin.random.Random
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * "More like this" compares the genres alone, for a large library in full is too much for a small device's memory
 * (#236). It has to come to the same as comparing whole films.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33])
class MoreLikeThisTest {
    private lateinit var db: OpenTvDatabase
    private lateinit var catalog: TestCatalog
    private val library get() = catalog.repository
    private val random = Random(236)

    @Before
    fun setUp() = runBlocking<Unit> {
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), OpenTvDatabase::class.java)
            .allowMainThreadQueries().build()
        catalog = TestCatalog(db, AppSettings.get(ApplicationProvider.getApplicationContext()))
        for (id in listOf(1L, 2L)) db.sources().insert(Source(id = id, name = "Provider $id", kind = SourceKind.XTREAM, url = "http://$id.example"))
    }

    @After
    fun tearDown() {
        catalog.close()
        db.close()
    }

    /** As providers write them: with commas or bars, twice, or not at all. */
    private fun genre(): String? = when (random.nextInt(8)) {
        0 -> null
        1 -> ""
        2 -> " , "
        else -> List(1 + random.nextInt(4)) { listOf("Drama", "Crime", "Comedy", "Action", "Science Fiction").random(random) }
            .joinToString(listOf(", ", ",", " | ", "|").random(random))
    }

    private fun rating() = if (random.nextInt(5) == 0) null else random.nextInt(4) + 5.0

    private fun genres(text: String?) = text.orEmpty().split(',', '|').map { it.trim() }.filter { it.isNotEmpty() }.toSet()

    /** The most genres in common first, then the same provider's, then the best rated, then the newest. */
    private fun <T> alike(all: List<T>, to: T, id: (T) -> Long, genre: (T) -> String?, source: (T) -> Long, rating: (T) -> Double?): List<T> {
        val wanted = genres(genre(to))
        return all.filter { id(it) != id(to) }
            .map { it to genres(genre(it)).intersect(wanted).size }
            .filter { it.second > 0 }
            .sortedWith(
                compareByDescending<Pair<T, Int>> { it.second }
                    .thenByDescending { source(it.first) == source(to) }
                    .thenByDescending { rating(it.first) ?: -1.0 },
            )
            .take(20).map { it.first }
    }

    @Test
    fun `the films are the same as when whole films are compared`() = runBlocking<Unit> {
        db.movies().upsertAll(
            List(400) {
                Movie(
                    sourceId = 1L + random.nextInt(2), streamId = "$it", name = "Tide $it", categoryId = null, posterUrl = null, rating = rating(),
                    year = null, plot = "A keeper finds a letter.", durationSeconds = null, containerExtension = null,
                    streamUrl = "http://1.example/$it", genre = genre(), addedMillis = random.nextInt().toLong() * 1_000 + it,
                )
            },
        )
        val all = library.allMovies()
        for (film in all.filter { genres(it.genre).isNotEmpty() }.shuffled(random).take(40)) {
            val expected = alike(all, film, Movie::id, Movie::genre, Movie::sourceId, Movie::rating)
            assertThat(expected).hasSize(20)
            assertWithMessage(film.genre).that(library.moreLikeThis(film)).containsExactlyElementsIn(expected).inOrder()
        }
    }

    @Test
    fun `and so are the shows`() = runBlocking<Unit> {
        db.series().upsertAll(
            List(400) {
                Series(
                    sourceId = 1L + random.nextInt(2), seriesId = "$it", name = "Quay $it", categoryId = null, posterUrl = null, rating = rating(),
                    year = null, plot = "A keeper finds a letter.", genre = genre(), addedMillis = random.nextInt().toLong() * 1_000 + it,
                )
            },
        )
        val all = library.allSeries()
        for (show in all.filter { genres(it.genre).isNotEmpty() }.shuffled(random).take(40)) {
            val expected = alike(all, show, Series::id, Series::genre, Series::sourceId, Series::rating)
            assertWithMessage(show.genre).that(library.moreLikeThisSeries(show)).containsExactlyElementsIn(expected).inOrder()
        }
    }
}
