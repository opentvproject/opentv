/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.ui.vod

import android.app.Application
import androidx.lifecycle.viewModelScope
import androidx.test.core.app.ApplicationProvider
import app.opentv.core.ServiceLocator
import app.opentv.data.model.Category
import app.opentv.data.model.Episode
import app.opentv.data.model.Movie
import app.opentv.data.model.PlaybackPosition
import app.opentv.data.model.Profile
import app.opentv.data.model.Series
import app.opentv.data.model.Source
import app.opentv.data.model.SourceKind
import app.opentv.data.model.StreamKind
import app.opentv.testing.ComposeScreen
import app.opentv.ui.VodViewModel
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * "Continue watching" on Shows and in My Views. Up to 0.17.2 a show was gone from there as soon as an
 * episode had ended, just when somebody who watches one a night looks for it.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33], qualifiers = "w800dp-h1200dp")
class ContinueShowsTest {

    @get:Rule
    val screen = ComposeScreen()

    private val app: Application = ApplicationProvider.getApplicationContext()
    private val graph get() = ServiceLocator.get(app)
    private lateinit var vm: VodViewModel
    private val opened = mutableListOf<String>()

    @Before
    fun setUp() = runBlocking<Unit> {
        ServiceLocator.resetForTests()
        val db = graph.database
        for (id in 1L..2L) db.sources().insert(Source(id = id, name = "Provider $id", kind = SourceKind.XTREAM, url = "http://$id.example"))
        db.categories().upsertAll(listOf(Category("1", 1, "Drama", StreamKind.SERIES), Category("1", 2, "Drama", StreamKind.SERIES)))
        show(1, "Harbour Lights", "Low Tide", "The Pilot Boat")
        show(2, "Signal Hill", "First Light", "Static", "Call Sign")
        vm = VodViewModel(app)
    }

    @After
    fun tearDown() = runBlocking<Unit> {
        vm.viewModelScope.cancel()
        graph.settings.showAllCategories(StreamKind.SERIES)
        graph.settings.setActiveProfile(1)
        withContext(Dispatchers.IO) { graph.database.clearAllTables() }
        ServiceLocator.resetForTests()
    }

    /** A show, of the provider with the same number if no other is given. */
    private suspend fun show(id: Long, name: String, vararg episodes: String, source: Long = id) {
        graph.database.series().upsertAll(
            listOf(
                Series(
                    id = id, sourceId = source, seriesId = "s$id", name = name, categoryId = "1", posterUrl = null, rating = null, year = null, plot = null,
                ),
            ),
        )
        graph.database.episodes().upsertAll(
            episodes.mapIndexed { at, title ->
                Episode(
                    id = id * 100 + at + 1, sourceId = source, seriesId = "s$id", episodeId = "$id-${at + 1}", season = 1,
                    episodeNumber = at + 1, title = title, plot = null, durationSeconds = null, stillUrl = null,
                    streamUrl = "http://$id.example/${at + 1}",
                )
            },
        )
    }

    /** A film that was left part-way. */
    private suspend fun filmLeft(id: Long, name: String, source: Long) {
        graph.database.movies().upsertAll(
            listOf(
                Movie(
                    id = id, sourceId = source, streamId = "$id", name = name, categoryId = null, posterUrl = null, rating = null, year = null,
                    plot = null, durationSeconds = null, containerExtension = "mp4", streamUrl = "http://$source.example/film/$id",
                ),
            ),
        )
        graph.playbackPositions.upsert(PlaybackPosition(1, "movie:$id", 30_000, 100_000, clock++))
    }

    private var clock = 1_000L

    private fun played(episode: Long, percent: Int = 100, profile: Long = 1) = runBlocking {
        graph.playbackPositions.upsert(PlaybackPosition(profile, "ep:$episode", percent * 1_000L, 100_000, clock++))
    }

    private fun openShows() = screen.show {
        SeriesScreen(
            onOpenSeries = {}, onResume = { key, url, title -> opened += "$key $url $title" }, onOpenSearch = {},
            hasSources = false, isSyncing = false, viewModel = vm,
        )
    }

    private fun openMovies() = screen.show {
        MoviesScreen(
            onOpenMovie = {}, onResume = { key, url, title -> opened += "$key $url $title" }, onOpenSearch = {},
            hasSources = false, isSyncing = false, viewModel = vm,
        )
    }

    private fun openMyViews() = screen.show {
        MyViewScreen(onOpenMovie = {}, onOpenSeries = {}, onResume = { key, url, title -> opened += "$key $url $title" }, viewModel = vm)
    }

    /** The episodes in the row, as their cards have them. */
    private fun row() = vm.continueWatchingEpisodes.value.map { it.title }

    private fun films() = vm.continueWatchingMovies.value.map { it.title }

    private fun until(vararg row: String) = screen.until("the row to be ${row.toList()}") { row() == row.toList() }

    @Test
    fun `on Shows, the next episode comes after a finished one, by name and without a bar`() {
        played(201, percent = 40)
        played(101)
        openShows()
        until("S1E2 · The Pilot Boat", "S1E1 · First Light")
        screen.until("the cards") { "S1E2 · The Pilot Boat" in screen.texts() && "S1E1 · First Light" in screen.texts() }
        assertThat(screen.progress("S1E2 · The Pilot Boat")).isNull()
        assertThat(screen.progress("S1E1 · First Light")).isWithin(0.001f).of(0.4f)

        screen.press("S1E2 · The Pilot Boat")
        assertThat(opened).containsExactly("ep:102 http://1.example/2 S1E2 · The Pilot Boat")

        // The last there is of this show.
        played(102)
        until("S1E1 · First Light")
    }

    @Test
    fun `there are thirty cards at most, and what is there of a chosen provider is found behind all the rest`() {
        played(201)
        runBlocking {
            filmLeft(1, "The Long Pier", source = 2)
            for (id in 11L..60L) {
                show(id, "Show $id", "One", "Two", source = 1)
                filmLeft(id, "Film $id", source = 1)
            }
        }
        for (id in 11L..60L) played(id * 100 + 1)

        openShows()
        screen.until("the last thirty shows") { vm.continueWatchingEpisodes.value.map { it.show?.name } == (60 downTo 31).map { "Show $it" } }
        openMovies()
        screen.until("the last thirty films") { films() == (60 downTo 31).map { "Film $it" } }

        vm.selectVodSource(2)
        screen.until("the film of the other provider") { films() == listOf("The Long Pier") }
        openShows()
        until("S1E2 · Static")
    }

    /** On the page of the show, or on another device. */
    @Test
    fun `it moves on when the next episode is ticked, and goes back when the ticks are taken away`() {
        played(201)
        openShows()
        until("S1E2 · Static")
        runBlocking { graph.playbackPositions.upsert(PlaybackPosition.watched(1, "ep:202", now = clock++)) }
        until("S1E3 · Call Sign")
        runBlocking { graph.playbackPositions.upsert(PlaybackPosition.watched(1, "ep:203", now = clock++)) }
        until()
        runBlocking { graph.playbackPositions.deleteAll(1, listOf("ep:202", "ep:203")) }
        until("S1E2 · Static")
    }

    @Test
    fun `it keeps to the provider that was chosen, and to those that are switched on`() {
        played(101)
        played(201)
        openShows()
        until("S1E2 · Static", "S1E2 · The Pilot Boat")
        vm.selectVodSource(1)
        until("S1E2 · The Pilot Boat")
        vm.selectVodSource(null)
        until("S1E2 · Static", "S1E2 · The Pilot Boat")

        switch(2, on = false)
        until("S1E2 · The Pilot Boat")
        // Nor one that was left part-way, or anything of a provider that has its shows switched off.
        played(202, percent = 30)
        runBlocking { graph.database.sources().setContent(1, live = true, movies = true, series = false) }
        until()
        switch(2, on = true)
        until("S1E2 · Static")
    }

    @Test
    fun `a show stays for somebody who is in the middle of it, also when its category is hidden`() {
        played(201, percent = 30)
        played(101)
        openShows()
        until("S1E2 · The Pilot Boat", "S1E1 · First Light")
        for (id in 1..2) graph.settings.toggleCategoryHidden(StreamKind.SERIES, "$id:1")
        screen.until("the show to be gone from the page") { vm.recentlyAddedSeries.value.isEmpty() }
        assertThat(row()).containsExactly("S1E2 · The Pilot Boat", "S1E1 · First Light").inOrder()
    }

    @Test
    fun `everybody has their own`() {
        runBlocking { graph.profiles.insert(Profile(id = 2, name = "Kids")) }
        played(101, profile = 1)
        played(202, profile = 2)
        openShows()
        until("S1E2 · The Pilot Boat")
        graph.settings.setActiveProfile(2)
        until("S1E3 · Call Sign")
    }

    /** Watches 250 episodes of one show. Children's programmes are short: that many don't take long. */
    private fun watchPipAndSam() = runBlocking {
        show(3, "Pip and Sam", *Array(260) { "Part ${it + 1}" }, source = 1)
        graph.playbackPositions.upsertAll((301L..550L).map { PlaybackPosition(1, "ep:$it", 99_000, 100_000, clock++) })
    }

    @Test
    fun `however many episodes of one show are watched, the other shows stay`() {
        played(201, percent = 40)
        played(101)
        watchPipAndSam()
        openShows()
        until("S1E251 · Part 251", "S1E2 · The Pilot Boat", "S1E1 · First Light")
    }

    @Test
    fun `however many episodes are watched, a film that was left part-way stays`() {
        runBlocking { filmLeft(1, "The Long Pier", source = 1) }
        watchPipAndSam()
        openMovies()
        screen.until("the film") { films() == listOf("The Long Pier") }
    }

    @Test
    fun `however many episodes are watched, My Views has the other shows and films as well`() {
        runBlocking { filmLeft(1, "The Long Pier", source = 1) }
        played(201, percent = 40)
        played(101)
        watchPipAndSam()
        openMyViews()
        screen.until("all of it") {
            vm.watchHistory.value.filter { !it.isWatched }.map { "${it.title}, ${it.subtitle}" } == listOf(
                "Pip and Sam, S1 E251 · Part 251", "Harbour Lights, S1 E2 · The Pilot Boat", "Signal Hill, S1 E1 · First Light", "The Long Pier, null",
            )
        }
    }

    @Test
    fun `My Views has the next episode as well, next to what has been watched`() {
        played(201, percent = 40)
        played(202)
        played(101)
        openMyViews()
        fun history(watched: Boolean) = vm.watchHistory.value.filter { it.isWatched == watched }.map { "${it.title}, ${it.subtitle}" }
        screen.until("both shows") { history(watched = false).size == 2 }
        assertThat(history(watched = false))
            .containsExactly("Harbour Lights, S1 E2 · The Pilot Boat", "Signal Hill, S1 E3 · Call Sign").inOrder()
        assertThat(history(watched = true)).containsExactly("Harbour Lights, S1 E1 · Low Tide", "Signal Hill, S1 E2 · Static").inOrder()
        screen.until("the cards") { "S1 E2 · The Pilot Boat" in screen.texts() }
        assertThat(screen.progress("S1 E2 · The Pilot Boat")).isNull()
        screen.press("S1 E2 · The Pilot Boat")
        assertThat(opened).containsExactly("ep:102 http://1.example/2 S1E2 · The Pilot Boat")

        switch(2, on = false)
        screen.until("one show to be left") { history(watched = false).size == 1 }
        // That it was watched stays true.
        assertThat(history(watched = true)).hasSize(2)

        vm.clearHistoryItem(vm.watchHistory.value.single { !it.isWatched })
        screen.until("nothing to be left") { history(watched = false).isEmpty() }
        assertThat(history(watched = true)).containsExactly("Signal Hill, S1 E2 · Static")
    }

    private fun switch(id: Long, on: Boolean) =
        runBlocking { graph.database.sources().byId(id)!!.let { graph.database.sources().update(it.copy(enabled = on)) } }
}
