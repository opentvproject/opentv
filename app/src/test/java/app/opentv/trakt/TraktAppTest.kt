/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.trakt

import android.app.Application
import android.os.Looper
import app.opentv.data.model.Movie
import app.opentv.data.model.PlaybackPosition
import app.opentv.data.model.Profile
import app.opentv.data.model.Series
import app.opentv.data.model.Source
import app.opentv.data.model.SourceKind
import app.opentv.testing.FakeHttpServer
import app.opentv.ui.ProfilesViewModel
import app.opentv.ui.VodViewModel
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** The places in the rest of the app that Trakt reaches, wired up as they are in the app itself. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33])
class TraktAppTest {
    private val app = RuntimeEnvironment.getApplication()
    private val wired = WiredApp(app) { NOW }
    private val graph get() = wired.graph
    private val trakt get() = wired.trakt
    private val screen = CoroutineScope(Dispatchers.Main + Job())

    @After
    fun tearDown() {
        screen.cancel()
        wired.close()
    }

    /** Lets everything run that waits for the main thread, until [done]. */
    private fun eventually(done: () -> Boolean) {
        val end = System.nanoTime() + 20_000_000_000
        while (true) {
            shadowOf(Looper.getMainLooper()).idle()
            if (done()) return
            assertWithMessage("in time").that(System.nanoTime()).isLessThan(end)
            Thread.sleep(10)
        }
    }

    private fun film(source: Long, name: String) = Movie(
        sourceId = source, streamId = name, name = name, categoryId = null, posterUrl = null, rating = null, year = null,
        plot = null, durationSeconds = null, containerExtension = null, streamUrl = "http://x/$name",
    )

    @Test
    fun `what the player says is passed on`() = runBlocking<Unit> {
        val film = trakt.film("Dune", 2021)
        val source = graph.database.sources().insert(Source(name = "S", kind = SourceKind.M3U, url = "http://127.0.0.1:1/x"))
        graph.database.movies().upsertAll(listOf(film(source, "Dune (2021)")))
        wired.signIn(1)
        val viewing = graph.watchReporter.viewing("movie:${graph.database.movies().all().single().id}", 1)
        viewing.update(playing = true, positionMillis = 0, durationMillis = 100_000, nowMillis = 0)
        viewing.stop(97_000, 100_000)
        // Asked is not yet written down.
        eventually { trakt.asked("/scrobble/stop").isNotEmpty() && film.viewings[""] != null }
        assertThat(trakt.asked("/scrobble/start")).hasSize(1)
        assertThat(film.viewings[""]).containsExactly(NOW / 1_000)
    }

    @Test
    fun `opening a show brings its ticks, by its name or by the number that comes with its details`() = runBlocking<Unit> {
        trakt.show("Dark", 2017, tmdb = 70523).watched("1x2", NOW / 1_000 - 86_400)
        FakeHttpServer {
            FakeHttpServer.Response(
                200,
                """{"info":{"plot":"A child goes missing.","tmdb":"70523"},"episodes":{"1":[
                    {"id":"11","episode_num":1,"title":"Secrets","season":1},{"id":"12","episode_num":2,"title":"Lies","season":1}]}}""",
            )
        }.use { provider ->
            val source = Source(name = "S", kind = SourceKind.XTREAM, url = provider.url, username = "u", password = "p")
                .let { it.copy(id = graph.database.sources().insert(it)) }
            // Nobody at the provider has given it its year, and Trakt knows it by another name.
            graph.database.series().upsertAll(
                listOf(
                    Series(
                        sourceId = source.id, seriesId = "7", name = "Dark: Geheimnisse", categoryId = null, posterUrl = null,
                        rating = null, year = null, plot = null,
                    ),
                ),
            )
            wired.signIn(1)
            graph.trakt!!.syncSoon(1)
            eventually { runBlocking { graph.trakt!!.status(1).first()?.last != null } }

            graph.catalogRepository.ensureEpisodes(source, "7")
            val second = graph.database.episodes().all().single { it.episodeNumber == 2 }
            Thread.sleep(200)
            assertThat(graph.playbackPositions.all()).isEmpty()

            graph.catalogRepository.seriesDetail(graph.database.series().byProviderId(source.id, "7")!!.id)
            eventually { runBlocking { graph.playbackPositions.all().isNotEmpty() } }
            assertThat(graph.playbackPositions.all().single().mediaKey).isEqualTo("ep:${second.id}")
        }
    }

    @Test
    fun `My View shows a film with several copies once, and clears it from all of them`() = runBlocking<Unit> {
        val source = graph.database.sources().insert(Source(name = "S", kind = SourceKind.M3U, url = "http://127.0.0.1:1/x"))
        graph.database.movies().upsertAll(
            listOf("Dune (2021) HD", "Dune (2021) 4K", "Dune (1984)", "Heat (1995)", "Up (2009) HD", "Up (2009) 4K").map { film(source, it) },
        )
        val keys = graph.database.movies().all().associate { it.name to "movie:${it.id}" }
        // Three brought in from Trakt, all with one date. The last film was played here, and then marked in its other copy.
        for (name in listOf("Dune (2021) HD", "Dune (2021) 4K", "Dune (1984)", "Heat (1995)")) {
            graph.playbackPositions.upsert(PlaybackPosition.watched(1, keys.getValue(name), 5_000_000))
        }
        graph.playbackPositions.upsert(PlaybackPosition(1, keys.getValue("Up (2009) HD"), 40_000, 100_000, 6_000_000))
        graph.playbackPositions.upsert(PlaybackPosition.watched(1, keys.getValue("Up (2009) 4K"), 7_000_000))

        val viewModel = VodViewModel(app)
        screen.launch { viewModel.watchHistory.collect {} }
        eventually { viewModel.watchHistory.value.isNotEmpty() }
        val shown = viewModel.watchHistory.value
        assertThat(shown.map { it.movie!!.name }.take(2)).containsExactly("Up (2009) 4K", "Up (2009) HD").inOrder()
        assertThat(shown.map { it.movie!!.name }.drop(2)).containsExactly("Dune (2021) 4K", "Dune (1984)", "Heat (1995)")
        assertThat(shown.map { it.isWatched }).containsExactly(true, false, true, true, true).inOrder()

        viewModel.clearHistoryItem(shown.single { it.movie!!.name == "Dune (2021) 4K" })
        eventually { viewModel.watchHistory.value.size == 4 }
        assertThat(graph.playbackPositions.all().map { it.mediaKey }).containsExactly(
            keys["Dune (1984)"], keys["Heat (1995)"], keys["Up (2009) HD"], keys["Up (2009) 4K"],
        )
    }

    @Test
    fun `a profile that is removed is signed out`() = runBlocking<Unit> {
        graph.profiles.insert(Profile(id = 1, name = "Me"))
        val kids = graph.profiles.insert(Profile(name = "Kids"))
        wired.signIn(1)
        wired.signIn(kids)
        val viewModel = ProfilesViewModel(app)
        viewModel.remove(kids)
        eventually { runBlocking { graph.profiles.all().size == 1 } && trakt.asked("/oauth/revoke").isNotEmpty() }
        assertThat(TraktAccounts(app).all.value.keys).containsExactly(1L)
    }

    private companion object {
        const val NOW = 1_790_000_000_000L
    }
}
