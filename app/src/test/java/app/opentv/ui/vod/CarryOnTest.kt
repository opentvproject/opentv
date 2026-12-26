/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.ui.vod

import android.app.Application
import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.opentv.data.db.OpenTvDatabase
import app.opentv.data.model.Episode
import app.opentv.data.model.PlaybackPosition
import app.opentv.data.model.Series
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Where somebody carries on with their shows, out of what the database knows of them. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
class CarryOnTest {
    private val queries = CopyOnWriteArrayList<String>()
    private val database = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext<Context>(), OpenTvDatabase::class.java)
        .allowMainThreadQueries().setQueryCallback({ sql, _ -> queries += sql }, Runnable::run).build()

    @After
    fun tearDown() = database.close()

    /** A show whose seasons have so many episodes. Their numbers are "S1E2" and the like, unless there are none. */
    private fun show(name: String, vararg seasons: Int, source: Long = 1, numbered: Boolean = true) = runBlocking {
        database.series().upsertAll(
            listOf(
                Series(
                    sourceId = source, seriesId = name, name = name, categoryId = "1", posterUrl = null, rating = null, year = null, plot = null,
                ),
            ),
        )
        database.episodes().upsertAll(
            seasons.flatMapIndexed { season, count ->
                (1..count).map { number ->
                    Episode(
                        sourceId = source, seriesId = name, episodeId = "$name ${season + 1} $number", season = season + 1,
                        episodeNumber = if (numbered) number else 0, title = "Part $number", plot = null, durationSeconds = null, stillUrl = null,
                        streamUrl = "http://$source.example/$name/${season + 1}/$number",
                    )
                }
            },
        )
    }

    private var clock = 1_000L

    private suspend fun key(name: String, season: Int, number: Int, source: Long) =
        "ep:" + database.episodes().byEpisodeIds(source, listOf("$name $season $number")).single().id

    private fun played(name: String, season: Int, number: Int, percent: Int = 100, source: Long = 1, profile: Long = 1) = runBlocking {
        database.positions().upsert(PlaybackPosition(profile, key(name, season, number, source), percent * 1_000L, 100_000, clock++))
    }

    private fun ticked(name: String, season: Int, number: Int, profile: Long = 1) = runBlocking {
        database.positions().upsert(PlaybackPosition.watched(profile, key(name, season, number, source = 1), clock++))
    }

    /** Each show with where it goes on, those watched last first. The sign stands for how far into it they are. */
    private fun shelf(profile: Long = 1, atMost: Int = 30, offered: (Long) -> Boolean = { true }): List<String> = runBlocking {
        carryOn(database, profile, atMost, offered).map { place ->
            "${place.show?.name} S${place.episode.season}E${place.episode.episodeNumber} ${place.episode.title}" +
                (place.progress?.let { " at ${(it * 100).toInt()} %" } ?: "")
        }
    }

    @Test
    fun `an episode left part-way stays, and a finished one makes way for the next`() {
        show("Harbour Lights", 2, 1)
        played("Harbour Lights", 1, 1, percent = 40)
        assertThat(shelf()).containsExactly("Harbour Lights S1E1 Part 1 at 40 %")
        played("Harbour Lights", 1, 1)
        assertThat(shelf()).containsExactly("Harbour Lights S1E2 Part 2")
        played("Harbour Lights", 1, 2)
        assertThat(shelf()).containsExactly("Harbour Lights S2E1 Part 1")
        played("Harbour Lights", 2, 1)
        assertThat(shelf()).isEmpty()
    }

    @Test
    fun `a show is there once, for what was watched of it last, and the shows are in the order they were watched in`() {
        for (name in listOf("Harbour Lights", "Signal Hill", "The Long Pier")) show(name, 4)
        played("Harbour Lights", 1, 1, percent = 30)
        played("Signal Hill", 1, 2)
        played("Harbour Lights", 1, 2, percent = 50)
        played("The Long Pier", 1, 1, percent = 20)
        played("Harbour Lights", 1, 3)
        assertThat(shelf()).containsExactly(
            "Harbour Lights S1E4 Part 4", "The Long Pier S1E1 Part 1 at 20 %", "Signal Hill S1E3 Part 3",
        ).inOrder()
        played("Signal Hill", 1, 3, percent = 10)
        assertThat(shelf()).containsExactly(
            "Signal Hill S1E3 Part 3 at 10 %", "Harbour Lights S1E4 Part 4", "The Long Pier S1E1 Part 1 at 20 %",
        ).inOrder()
    }

    @Test
    fun `the next one may have been begun before`() {
        show("Signal Hill", 3)
        played("Signal Hill", 1, 2, percent = 60)
        played("Signal Hill", 1, 1)
        assertThat(shelf()).containsExactly("Signal Hill S1E2 Part 2 at 60 %")
    }

    @Test
    fun `somebody who has seen all of a show and watches it again goes on from there`() {
        show("Signal Hill", 3)
        for (number in 1..3) ticked("Signal Hill", 1, number)
        assertThat(shelf()).isEmpty()
        played("Signal Hill", 1, 1)
        assertThat(shelf()).containsExactly("Signal Hill S1E2 Part 2")
    }

    @Test
    fun `ticks bring in no show, but what they are on has been seen`() {
        for (name in listOf("Harbour Lights", "Signal Hill")) show(name, 4)
        for (number in 1..3) ticked("Harbour Lights", 1, number)
        assertThat(shelf()).isEmpty()
        played("Signal Hill", 1, 1)
        ticked("Signal Hill", 1, 2)
        assertThat(shelf()).containsExactly("Signal Hill S1E3 Part 3")
        for (number in 3..4) ticked("Signal Hill", 1, number)
        assertThat(shelf()).isEmpty()
    }

    @Test
    fun `everybody has their own`() {
        show("Signal Hill", 4)
        played("Signal Hill", 1, 1, profile = 1)
        ticked("Signal Hill", 1, 2, profile = 2)
        played("Signal Hill", 1, 3, profile = 2)
        assertThat(shelf(profile = 1)).containsExactly("Signal Hill S1E2 Part 2")
        assertThat(shelf(profile = 2)).containsExactly("Signal Hill S1E4 Part 4")
        assertThat(shelf(profile = 3)).isEmpty()
    }

    @Test
    fun `the shows of two providers are told apart`() {
        for (source in 1L..2L) show("Signal Hill", 3, source = source)
        played("Signal Hill", 1, 1, source = 1)
        played("Signal Hill", 1, 2, source = 2)
        assertThat(shelf()).containsExactly("Signal Hill S1E3 Part 3", "Signal Hill S1E2 Part 2").inOrder()
    }

    @Test
    fun `episodes without numbers follow each other as the provider has them`() {
        show("Signal Hill", 3, numbered = false)
        played("Signal Hill", 1, 1)
        assertThat(shelf()).containsExactly("Signal Hill S1E0 Part 2")
        played("Signal Hill", 1, 2)
        assertThat(shelf()).containsExactly("Signal Hill S1E0 Part 3")
        played("Signal Hill", 1, 3)
        assertThat(shelf()).isEmpty()
    }

    @Test
    fun `an episode that the provider has taken away does no harm`() {
        show("Signal Hill", 3)
        played("Signal Hill", 1, 1)
        runBlocking { database.episodes().deleteByIds(listOf(key("Signal Hill", 1, 1, source = 1).removePrefix("ep:").toLong())) }
        assertThat(shelf()).isEmpty()
        assertThat(shelf(profile = 7)).isEmpty()
    }

    /** Children's programmes are short: that is a few evenings. */
    @Test
    fun `however many episodes of one show are played, the others keep their place`() {
        show("Harbour Lights", 3)
        show("Signal Hill", 3)
        show("Pip and Sam", 700)
        played("Harbour Lights", 1, 1)
        played("Signal Hill", 1, 2, percent = 40)
        for (number in 1..600) played("Pip and Sam", 1, number)
        assertThat(shelf()).containsExactly("Pip and Sam S1E601 Part 601", "Signal Hill S1E2 Part 2 at 40 %", "Harbour Lights S1E2 Part 2").inOrder()
    }

    @Test
    fun `shows that have come to their end take up no place`() {
        show("Harbour Lights", 3)
        show("Signal Hill", 3)
        played("Harbour Lights", 1, 1)
        for (number in 1..25) show("Short $number", 1)
        for (number in 1..25) played("Short $number", 1, 1)
        played("Signal Hill", 1, 1, percent = 40)
        assertThat(shelf(atMost = 2)).containsExactly("Signal Hill S1E1 Part 1 at 40 %", "Harbour Lights S1E2 Part 2").inOrder()
        assertThat(shelf(atMost = 1)).containsExactly("Signal Hill S1E1 Part 1 at 40 %")
    }

    @Test
    fun `only the providers that are asked for count`() {
        for (source in 1L..3L) show("Signal Hill", 3, source = source)
        played("Signal Hill", 1, 2, source = 3)
        played("Signal Hill", 1, 1, source = 1)
        played("Signal Hill", 1, 1, percent = 40, source = 2)
        assertThat(shelf(atMost = 1) { it != 2L }).containsExactly("Signal Hill S1E2 Part 2")
        assertThat(shelf { it != 2L }).containsExactly("Signal Hill S1E2 Part 2", "Signal Hill S1E3 Part 3").inOrder()
        assertThat(shelf { it == 4L }).isEmpty()
    }

    /** What the database is asked to work out where to carry on. */
    private fun questions(atMost: Int = 30): List<String> = runBlocking {
        queries.clear()
        carryOn(database, 1, atMost)
        // Room still tidies up after what was written before.
        queries.filter { it.trimStart().startsWith("SELECT") && "FROM room_" !in it }
    }

    @Test
    fun `thirty shows take no more questions than one, and none that goes through everything there is`() {
        show("Show 0", 9)
        played("Show 0", 1, 1)
        val one = questions()

        for (number in 1..29) show("Show $number", 9)
        for (number in 1..29) played("Show $number", 1, 1 + number % 8, percent = if (number % 2 == 0) 50 else 100)
        val thirty = questions()
        assertThat(shelf()).hasSize(30)
        assertThat(thirty.size).isEqualTo(one.size)
        assertThat(thirty.size).isIn(1..6)
        // It stops as soon as there are enough.
        assertThat(questions(atMost = 5).size).isEqualTo(one.size)

        for (sql in thirty) {
            database.openHelper.readableDatabase.query("EXPLAIN QUERY PLAN " + sql.replace("?", "1")).use { plan ->
                while (plan.moveToNext()) {
                    assertWithMessage(sql).that(plan.getString(plan.getColumnIndexOrThrow("detail"))).doesNotMatch("SCAN .*")
                }
            }
        }
    }
}
