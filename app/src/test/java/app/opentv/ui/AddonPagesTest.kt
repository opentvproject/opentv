/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.ui

import android.app.Application
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.test.core.app.ApplicationProvider
import app.opentv.addons.FakeAddon
import app.opentv.core.ServiceLocator
import app.opentv.data.model.AddonTitle
import app.opentv.data.model.Category
import app.opentv.data.model.Movie
import app.opentv.data.model.PlaybackPosition
import app.opentv.data.model.Series
import app.opentv.data.model.Source
import app.opentv.data.model.SourceKind
import app.opentv.data.model.StreamKind
import app.opentv.data.model.StremioStream
import app.opentv.data.remote.AddonException
import app.opentv.data.remote.AddonProblem
import app.opentv.data.repo.Addons
import app.opentv.testing.ComposeScreen
import app.opentv.ui.vod.AddonStreamPicker
import app.opentv.ui.vod.AddonTitleScreen
import app.opentv.ui.vod.MoviesScreen
import app.opentv.ui.vod.SeriesScreen
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Stremio add-ons on Movies and Shows, the page of one of their titles, and what there is to play it from. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33], qualifiers = "w411dp-h891dp")
class AddonPagesTest {

    @get:Rule
    val screen = ComposeScreen()

    private val app: Application = ApplicationProvider.getApplicationContext()
    private val graph get() = ServiceLocator.get(app)
    private val addons get() = graph.addons
    private val opened = mutableListOf<FakeAddon>()
    private val providers = mutableListOf<Long>()
    private val vm by lazy { VodViewModel(app) }

    /** What the pages led to. */
    private val titles = mutableListOf<Pair<String, AddonTitle>>()
    private val played = mutableListOf<Triple<String, String, String>>()

    @After
    fun tearDown() = runBlocking<Unit> {
        graph.settings.stremioAddons.value.forEach { addons.remove(it.manifestUrl) }
        addons.forgetAllBut(emptySet())
        for (id in providers) {
            graph.database.movies().deleteForSource(id)
            graph.database.series().deleteForSource(id)
            graph.database.categories().deleteForSource(id)
            graph.database.sources().delete(id)
        }
        graph.playbackPositions.deleteForProfile(graph.settings.activeProfileId.value)
        opened.forEach { it.close() }
    }

    private fun setUp(manifest: String, vararg answers: Pair<String, String>): FakeAddon {
        val addon = FakeAddon(manifest).also { opened += it }
        addon.answers += answers
        runBlocking { addons.add(addon.address) }
        return addon
    }

    private fun titles(type: String, vararg names: String) =
        names.joinToString(",", """{"metas":[""", "]}") { """{"id":"tt-$it","type":"$type","name":"$it","releaseInfo":"1922"}""" }

    /** Films only, in two lists, the second of which can be searched. */
    private fun harbour(vararg more: Pair<String, String>) = setUp(
        """{"id":"h","name":"Harbour","types":["movie"],"resources":["catalog","stream"],"catalogs":[
            {"type":"movie","id":"new","name":"New"},{"type":"movie","id":"top","name":"Popular","extra":[{"name":"search"}]}]}""",
        "/catalog/movie/new.json" to titles("movie", "Nosferatu", "Metropolis"),
        "/catalog/movie/top.json" to titles("movie", "The General"),
        "/catalog/movie/top/search=tide.json" to titles("movie", "Low Tide", "High Tide"),
        "/catalog/movie/top/search=xyz.json" to """{"metas":[]}""",
        *more,
    )

    private fun provider(name: String = "Attic") = runBlocking {
        val id = graph.database.sources().insert(Source(name = name, kind = SourceKind.JELLYFIN, url = "http://$name.example"))
        providers += id
        graph.database.movies().upsertAll(
            listOf(
                Movie(
                    sourceId = id, streamId = "f$name", name = "Film of $name", categoryId = "1", posterUrl = null, rating = 7.0, year = 1922,
                    plot = null, durationSeconds = 6000, containerExtension = "mkv", streamUrl = "http://$name.example/f", genre = "Drama",
                    addedMillis = 1_000,
                ),
            ),
        )
        graph.database.series().upsertAll(
            listOf(
                Series(
                    sourceId = id, seriesId = "s$name", name = "Show of $name", categoryId = "1", posterUrl = null, rating = 7.0, year = 1922,
                    plot = null, genre = "Drama", addedMillis = 1_000,
                ),
            ),
        )
        id
    }

    @Composable
    private fun Movies() = MoviesScreen(
        onOpenMovie = {}, onResume = { key, url, title -> played += Triple(key, url, title) }, onOpenSearch = {}, hasSources = false,
        isSyncing = false, onOpenAddonTitle = { address, title -> titles += address to title }, viewModel = vm,
    )

    @Composable
    private fun Shows() = SeriesScreen(
        onOpenSeries = {}, onResume = { _, _, _ -> }, onOpenSearch = {}, hasSources = false,
        isSyncing = false, onOpenAddonTitle = { address, title -> titles += address to title }, viewModel = vm,
    )

    private fun see(vararg texts: String) = screen.until("${texts.toList()} on screen") { screen.texts().containsAll(texts.toList()) }

    // ---- The lists ------------------------------------------------------------------------------

    @Test
    fun `an add-on can be chosen beside a provider, and is asked for nothing before that`() {
        provider()
        val harbour = harbour()
        screen.show { Movies() }
        see("Attic", "Harbour", "Film of Attic")
        assertThat(screen.texts()).doesNotContain("Popular")
        assertThat(harbour.asked).isEmpty()

        screen.press("Harbour")
        see("New", "Nosferatu", "Metropolis", "Popular", "The General")
        assertThat(screen.texts()).doesNotContain("Film of Attic")

        screen.press("Nosferatu")
        assertThat(titles.single().first).isEqualTo(harbour.address)
        assertThat(titles.single().second.id).isEqualTo("tt-Nosferatu")

        screen.press("Attic")
        see("Film of Attic")
        assertThat(screen.texts()).doesNotContain("Nosferatu")
    }

    @Test
    fun `without a provider the add-on fills the page`() {
        harbour()
        screen.show { Movies() }
        see("New", "Nosferatu", "Popular", "The General")
        // There is nothing else to choose.
        assertThat(screen.texts()).doesNotContain("Harbour")
    }

    @Test
    fun `an add-on that only has films is let go of on Shows`() {
        provider()
        harbour()
        var showsPage by mutableStateOf(false)
        screen.show { if (showsPage) Shows() else Movies() }
        see("Attic", "Harbour")
        screen.press("Harbour")
        see("Nosferatu")
        showsPage = true
        see("Show of Attic")
        assertThat(vm.selectedVodSource.value).isNull()
        assertThat(screen.texts()).doesNotContain("Harbour")
    }

    @Test
    fun `one list can be opened by itself`() {
        harbour()
        screen.show { Movies() }
        see("Nosferatu", "The General")
        screen.press("Category: All")
        see("New", "Popular")
        screen.press("Popular")
        screen.until("only that one is left") { screen.texts().let { "The General" in it && "Nosferatu" !in it } }
        assertThat(screen.texts()).contains("Category: Popular")
    }

    @Test
    fun `a search goes to the lists that can be searched, and clearing it brings the page back`() {
        val harbour = harbour()
        screen.show { Movies() }
        see("Nosferatu", "Search Harbour")
        screen.type("tide")
        see("Low Tide", "High Tide", "Popular")
        assertThat(screen.texts()).containsNoneOf("New", "Nosferatu")
        // Not with every letter.
        assertThat(harbour.asked.filter { "search" in it }).containsExactly("/catalog/movie/top/search=tide.json")

        screen.activity.onBackPressedDispatcher.onBackPressed()
        see("New", "Nosferatu")
        screen.type("xyz")
        see("No results for “xyz”.")
    }

    @Test
    fun `an add-on that fails can be asked again`() {
        val harbour = harbour().also { it.failing = 503 }
        screen.show { Movies() }
        // Not at the first of its two lists to fail: the other one's answer would still be on its way.
        screen.until("both lists have failed") { "Try again" in screen.texts() && "New" !in screen.texts() }
        see("Harbour answered with an error (503).")
        harbour.failing = 0
        screen.press("Try again")
        see("Nosferatu", "The General")
    }

    @Test
    @Config(qualifiers = "w1280dp-h420dp")
    fun `down the side of a wide screen the providers and add-ons can be seen from the start`() {
        val one = provider("One")
        provider("Two")
        harbour()
        runBlocking {
            graph.database.categories().upsertAll((1..30).map { Category("c$it", one, "Genre $it", StreamKind.MOVIE, sortIndex = it) })
        }
        screen.show { Movies() }
        see("One", "Two", "Harbour")
    }

    // ---- A title's page -------------------------------------------------------------------------

    private fun show(id: String = "tt9") = AddonTitle("series", id, "Tidewater")

    private fun tidewater(vararg more: Pair<String, String>) = setUp(
        """{"id":"t","name":"Tides","types":["series"],"resources":["catalog","meta","stream"],"catalogs":[{"type":"series","id":"top"}]}""",
        "/meta/series/tt9.json" to """{"meta":{"id":"tt9","type":"series","name":"Tidewater","description":"A ferry crew.","cast":["Ada Light"],"videos":[
            {"id":"tt9:0:1","season":0,"episode":1,"title":"Making of"},
            {"id":"tt9:1:1","season":1,"episode":1,"title":"Fog"},
            {"id":"tt9:1:2","season":1,"episode":2,"title":"Slack Water"},
            {"id":"tt9:2:1","season":2,"episode":1,"title":"Not yet","released":"2999-01-01T00:00:00.000Z"}]}}""",
        "/stream/series/tt9%3A1%3A1.json" to """{"streams":[{"name":"Only one","url":"http://a.example/1.mkv"}]}""",
        *more,
    )

    @Composable
    private fun Page(address: String, title: AddonTitle) =
        AddonTitleScreen(address, title, onPlay = { key, url, name -> played += Triple(key, url, name) }, onBack = {})

    @Test
    @Config(qualifiers = "w411dp-h1600dp")
    fun `a show's page lists what is out, with the extras at the end`() {
        val tides = tidewater()
        screen.show { Page(tides.address, show()) }
        see("Tidewater", "A ferry crew.", "Ada Light", "Watch now · S1E1", "Season 1", "Fog", "Slack Water", "Specials", "Making of")
        assertThat(screen.texts()).containsNoneOf("Not yet", "Season 2", "Season 0")
        assertThat(screen.texts().indexOf("Specials")).isGreaterThan(screen.texts().indexOf("Slack Water"))
    }

    @Test
    fun `the only stream there is starts by itself`() {
        val tides = tidewater()
        screen.show { Page(tides.address, show()) }
        see("Watch now · S1E1")
        screen.press("Watch now · S1E1")
        screen.until("it plays") { played.isNotEmpty() }
        assertThat(played).containsExactly(Triple("stremio:series:tt9:1:1", "http://a.example/1.mkv", "Tidewater · S1E1 · Fog"))
        assertThat(runBlocking { addons.watched("stremio:series:tt9:1:1") }?.name).isEqualTo("Tidewater")
    }

    @Test
    fun `what was begun goes on with the stream from the last time`() {
        val two = """{"streams":[{"name":"4K","url":"http://a.example/4k.mkv","behaviorHints":{"bingeGroup":"4k"}},
            {"name":"720p","url":"http://a.example/720.mkv","behaviorHints":{"bingeGroup":"720"}}]}"""
        val tides = tidewater("/stream/series/tt9%3A1%3A1.json" to two)
        screen.show { Page(tides.address, show()) }
        see("Watch now · S1E1")
        screen.press("Watch now · S1E1")
        see("Choose a stream", "4K", "720p")
        assertThat(played).isEmpty()
        screen.press("720p")
        screen.until("it plays") { played.size == 1 }

        runBlocking {
            graph.playbackPositions.upsert(
                PlaybackPosition(graph.settings.activeProfileId.value, "stremio:series:tt9:1:1", 60_000, 600_000, System.currentTimeMillis()),
            )
        }
        see("Resume · S1E1")
        screen.press("Resume · S1E1")
        screen.until("it goes on") { played.size == 2 }
        assertThat(played.last().second).isEqualTo("http://a.example/720.mkv")

        // It can still be another one, with the last one on top.
        screen.press("Choose a stream")
        see("4K", "720p")
        assertThat(screen.texts().filter { it == "4K" || it == "720p" }).containsExactly("720p", "4K").inOrder()
        assertThat(played).hasSize(2)
    }

    @Test
    fun `a page that can't be filled says so and can be tried again`() {
        val tides = tidewater().also { it.failing = 500 }
        screen.show { Page(tides.address, show()) }
        see("Tidewater", "Tides answered with an error (500).", "Try again")
        tides.failing = 0
        screen.press("Try again")
        see("Watch now · S1E1")
    }

    @Test
    fun `ticking off an episode moves on to the next`() {
        val tides = tidewater()
        screen.show { Page(tides.address, show()) }
        see("Watch now · S1E1")
        runBlocking {
            graph.playbackPositions.upsert(
                PlaybackPosition(graph.settings.activeProfileId.value, "stremio:series:tt9:1:1", 600_000, 600_000, System.currentTimeMillis()),
            )
        }
        see("Watch now · S1E2")
    }

    // ---- What there is to play ------------------------------------------------------------------

    private fun stream(title: String, url: String = "http://a.example/$title.mkv", from: String = "Harbour") =
        StremioStream(title = title, details = null, url = url, addonName = from)

    private fun pick(found: Flow<Addons.Found>?, carryOn: Boolean = false, last: String? = null): MutableList<StremioStream> {
        val picked = mutableListOf<StremioStream>()
        screen.show { AddonStreamPicker(find = { found }, onPick = { picked += it }, onDismiss = {}, wasPlayed = { it.title == last }, carryOn = carryOn) }
        return picked
    }

    @Test
    fun `two streams with the same address are both listed`() {
        val same = listOf(stream("Pier", "http://a.example/x.mkv"), stream("Quay", "http://a.example/x.mkv", from = "Other"))
        val picked = pick(flowOf(Addons.Found(same, asked = 2, answered = 2)))
        see("Pier", "Quay", "Harbour", "Other")
        screen.press("Quay")
        assertThat(picked.map { it.title }).containsExactly("Quay")
    }

    @Test
    fun `what comes later doesn't move what is there`() {
        val found = MutableStateFlow(Addons.Found(listOf(stream("First")), asked = 2, answered = 1))
        val picked = pick(found, last = "Second")
        see("First")
        found.value = Addons.Found(listOf(stream("First"), stream("Second")), asked = 2, answered = 2)
        see("First", "Second")
        assertThat(screen.texts().filter { it == "First" || it == "Second" }).containsExactly("First", "Second").inOrder()
        assertThat(picked).isEmpty()
    }

    @Test
    fun `the last one is gone on with as soon as it turns up`() {
        val found = MutableStateFlow(Addons.Found(listOf(stream("First")), asked = 3, answered = 1))
        val picked = pick(found, carryOn = true, last = "Second")
        // It may start by itself any moment, so there is nothing to press yet.
        assertThat(screen.texts()).doesNotContain("First")
        found.value = Addons.Found(listOf(stream("First"), stream("Second")), asked = 3, answered = 2)
        screen.until("it goes on") { picked.isNotEmpty() }
        assertThat(picked.single().title).isEqualTo("Second")
    }

    @Test
    fun `the only one doesn't start while an add-on that failed may have a better one`() {
        val picked = pick(flowOf(Addons.Found(listOf(stream("Only")), asked = 2, answered = 2, problem = AddonException(AddonProblem.UNREACHABLE))))
        see("Only")
        assertThat(picked).isEmpty()
    }

    @Test
    fun `it says why there is nothing to play`() {
        var found by mutableStateOf<Addons.Found?>(null)
        var asked = 0
        screen.show {
            androidx.compose.runtime.key(found) {
                AddonStreamPicker(find = { asked++; found?.let { flowOf(it) } }, onPick = {}, onDismiss = {})
            }
        }
        fun says(what: Addons.Found, text: String) {
            found = what
            screen.until(text) { screen.texts().any { it.startsWith(text) } }
        }
        says(Addons.Found(), "None of your add-ons has streams for titles like this one.")
        says(Addons.Found(asked = 1, answered = 1), "None of your add-ons has a stream for this title.")
        says(Addons.Found(asked = 1, answered = 1, elsewhere = 3), "Your add-ons only have torrents")
        assertThat(screen.texts()).contains("Close")
        says(Addons.Found(asked = 1, answered = 1, problem = AddonException(AddonProblem.UNREACHABLE)), "Your add-ons can't be reached.")
        val before = asked
        screen.press("Try again")
        assertThat(asked).isEqualTo(before + 1)
    }
}
