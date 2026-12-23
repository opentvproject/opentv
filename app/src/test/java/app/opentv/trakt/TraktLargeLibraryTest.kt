/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.trakt

import android.app.Application
import app.opentv.data.model.Episode
import app.opentv.data.model.Movie
import app.opentv.data.model.Series
import com.google.common.truth.Truth.assertThat
import kotlin.system.measureTimeMillis
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** A big provider and a keen viewer: 35,000 films, 8,000 shows, and thousands of titles on Trakt's list. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33])
class TraktLargeLibraryTest {
    private lateinit var rig: TraktRig

    @Before
    fun setUp() {
        rig = TraktRig(RuntimeEnvironment.getApplication())
        rig.signIn()
    }

    @After
    fun tearDown() = rig.close()

    /** Another one for every number, in words: a bare 1080 in a name is taken for the picture quality. */
    private fun name(n: Int) = generateSequence(n) { it / WORDS.size }.take(5).joinToString(" ") { WORDS[it % WORDS.size] }

    @Test
    fun `is gone through in one go, in seconds`() = runBlocking<Unit> {
        rig.db.movies().upsertAll(List(35_000) { film(it) })
        rig.db.series().upsertAll(List(8_000) { show(it) })
        rig.db.episodes().upsertAll(List(30_000) { episode(it % 500, it / 500) })
        // One in ten films has no number on the provider's list, and one in ten has no year.
        for (n in 0 until 4_000) rig.trakt.film(name(n * 5), 1950 + n * 5 % 75, tmdb = 100_000L + n * 5).watched("", rig.seconds - n)
        for (n in 0 until 500) rig.trakt.show(name(n), 1950 + n % 75).apply {
            for (episode in 0 until 40) watched("1x${episode + 1}", rig.seconds - episode)
        }

        val first = measureTimeMillis { rig.sync.sync(1) }
        val result = rig.accounts[1]!!.last!!
        val second = measureTimeMillis { rig.sync.sync(1) }
        println("Large library: first sync $first ms, the next $second ms, $result")

        assertThat(result.problem).isNull()
        assertThat(result.broughtIn).isEqualTo(4_000 + 500 * 40)
        assertThat(rig.db.positions().forProfile(1)).hasSize(result.broughtIn)
        assertThat(rig.accounts[1]!!.last!!.broughtIn).isEqualTo(0)
        // Two requests each time, however much there is. Generous, for a busy computer.
        assertThat(rig.trakt.requests).hasSize(4)
        assertThat(first + second).isLessThan(30_000)
    }

    private fun film(n: Int) = Movie(
        sourceId = rig.source, streamId = "$n", name = "4K-EN - ${name(n)} (${1950 + n % 75})", categoryId = "1", posterUrl = "http://x/$n.jpg",
        rating = 5.0, year = if (n % 10 == 0) null else 1950 + n % 75, plot = "A plot. ".repeat(40), durationSeconds = 5_400,
        containerExtension = "mkv", streamUrl = "http://x/film/$n", tmdbId = if (n % 3 == 0) null else "${100_000 + n}",
    )

    private fun show(n: Int) = Series(
        sourceId = rig.source, seriesId = "$n", name = "EN - ${name(n)}", categoryId = "1", posterUrl = null, rating = 5.0,
        year = 1950 + n % 75, plot = "A plot. ".repeat(40),
    )

    private fun episode(show: Int, n: Int) = Episode(
        sourceId = rig.source, seriesId = "$show", episodeId = "$show-$n", season = 1, episodeNumber = n + 1, title = "Episode ${n + 1}",
        plot = null, durationSeconds = null, stillUrl = null, streamUrl = "http://x/episode/$show/$n",
    )

    private companion object {
        val WORDS = listOf("House", "Night", "River", "Café", "King", "Storm", "Garden", "Örümcek", "Road", "Sea", "Winter", "Stranger", "Island")
    }
}
