/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.ui

import android.app.Application
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.test.core.app.ApplicationProvider
import app.opentv.core.AppSettings
import app.opentv.core.ServiceLocator
import app.opentv.data.model.Category
import app.opentv.data.model.Channel
import app.opentv.data.model.Programme
import app.opentv.data.model.Source
import app.opentv.data.model.SourceKind
import app.opentv.data.model.StreamKind
import app.opentv.diagnostics.StreamOptimizer
import app.opentv.testing.ComposeScreen
import app.opentv.ui.channels.HomeScreen
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Live TV with two providers that number their categories alike. Up to 0.15.8 a category also showed
 * what the other provider has under its number, and the list as the providers have it crashed.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33], qualifiers = "w411dp-h891dp")
class LiveCategoriesTest {

    @get:Rule
    val screen = ComposeScreen()

    private val graph = ServiceLocator.get(ApplicationProvider.getApplicationContext())
    private lateinit var live: ChannelsViewModel

    @Before
    fun setUp() = runBlocking<Unit> {
        // Another test may have removed a PIN, which opens what is hidden for the session.
        graph.settings.setHiddenUnlocked(false)
        for (id in listOf(1L, 2L)) {
            graph.database.sources().insert(Source(id = id, name = "Provider $id", kind = SourceKind.XTREAM, url = "http://$id.example"))
        }
        graph.database.categories().upsertAll(
            listOf(
                // First in the list, and nothing in it: what a provider has for the big events, between two of them.
                category(1, "1", "Events", 0), category(1, "2", "News", 1), category(1, "3", "Sport", 2),
                category(2, "2", "Kids", 3), category(2, "3", "News", 4),
            ),
        )
        graph.database.channels().upsertAll(
            listOf(
                channel(1, "2", "Harbour News"), channel(1, "3", "Coast Sports"),
                channel(2, "2", "Puddle Kids"), channel(2, "3", "Valley News"),
            ),
        )
    }

    @After
    fun tearDown() = runBlocking<Unit> {
        graph.settings.setPlaylistMode(AppSettings.PlaylistMode.MERGED)
        graph.settings.setHiddenCategories(emptySet())
        graph.settings.setHiddenUnlocked(false)
        for (id in listOf(1L, 2L)) {
            graph.database.channels().deleteForSource(id)
            graph.database.categories().deleteAllBut(id, StreamKind.LIVE, emptyList())
            graph.database.sources().delete(id)
        }
        ServiceLocator.resetForTests()
    }

    private fun category(source: Long, id: String, name: String, place: Int) =
        Category(id = id, sourceId = source, name = name, kind = StreamKind.LIVE, sortIndex = place)

    private fun channel(source: Long, category: String, name: String) = Channel(
        sourceId = source, streamId = name, name = name, categoryId = category, logoUrl = null, epgChannelId = null,
        number = null, streamUrl = "http://$source.example/$name.ts",
    )

    private fun open(mode: AppSettings.PlaylistMode) {
        graph.settings.setPlaylistMode(mode)
        screen.show {
            live = viewModel()
            HomeScreen(
                isTelevision = false, hasSources = true, isSyncing = false,
                onPlayChannel = {}, onAddSource = {}, onProviderSetup = {}, onRefresh = {}, viewModel = live,
            )
        }
    }

    private fun shows(vararg channels: String) {
        screen.until("${channels.toList()} listed") { live.rows.value.map { it.primary.name }.toSet() == channels.toSet() }
    }

    @Test
    fun `channels are available before the first programme query returns`() {
        screen.show { live = viewModel() }
        val station = channel(1, "2", "News").copy(id = 42, epgChannelId = "news")
        val row = ChannelsViewModel.Row(station, listOf(station), null, null, emptyList())
        val now = System.currentTimeMillis()
        runBlocking {
            val programmes = graph.database.programmes()
            programmes.upsertAll(listOf(Programme(
                feedId = 7, epgChannelId = "news", startUtcMillis = now - 60_000,
                endUtcMillis = now + 3_600_000, title = "Headlines",
            )))
            try {
                val updates = withTimeout(5_000) { live.withGuide(listOf(row)).take(2).toList() }
                assertThat(updates.first().single()).isSameInstanceAs(row)
                assertThat(updates.last().single().now?.title).isEqualTo("Headlines")
            } finally {
                programmes.deleteForFeed(7)
            }
        }
    }

    @Test
    fun `the first list needs no copy when no schedule can be reused`() {
        screen.show { live = viewModel() }
        val station = channel(1, "2", "News")
        val rows = listOf(ChannelsViewModel.Row(station, listOf(station), null, null, emptyList()))
        runBlocking {
            assertThat(live.withGuide(rows).first()).isSameInstanceAs(rows)
        }
    }

    @Test
    fun `switching groups does not transfer listings by merged name alone`() {
        screen.show { live = viewModel() }
        fun row(id: Long, guide: String): ChannelsViewModel.Row {
            val station = channel(1, "2", "News").copy(id = id, groupKey = "news", epgChannelId = guide)
            return ChannelsViewModel.Row(station, listOf(station, station.copy(id = id + 1)), null, null, emptyList())
        }
        val now = System.currentTimeMillis()
        runBlocking {
            val programmes = graph.database.programmes()
            programmes.upsertAll(listOf(Programme(
                feedId = 7, epgChannelId = "local", startUtcMillis = now - 60_000,
                endUtcMillis = now + 3_600_000, title = "Local headlines",
            )))
            try {
                val before = row(42, "local")
                val after = row(44, "national")
                assertThat(before.key).isEqualTo(after.key)
                val loaded = withTimeout(5_000) { live.withGuide(listOf(before)).take(2).toList() }
                assertThat(loaded.last().single().now?.title).isEqualTo("Local headlines")
                val initial = live.withGuide(listOf(after)).first().single()
                assertThat(initial.now).isNull()
                assertThat(initial.programmes).isEmpty()

                // The old id is still a fallback, but the new override must get first choice.
                val variants = before.variants.map { it.copy(epgOverrideId = "regional") }
                val changed = before.copy(primary = variants.first(), variants = variants)
                assertThat(live.withGuide(listOf(changed)).first().single().programmes).isEmpty()
            } finally {
                programmes.deleteForFeed(7)
            }
        }
    }

    /** A star changes the list of channels, and so does a refresh. The guide isn't to blink each time. */
    @Test
    fun `a channel that changes keeps its programmes while they are read again`() {
        screen.show { live = viewModel() }
        val station = channel(1, "2", "News").copy(id = 42, epgChannelId = "news")
        val row = ChannelsViewModel.Row(station, listOf(station), null, null, emptyList())
        val starred = station.copy(favourite = true)
        val changed = listOf(row.copy(primary = starred, variants = listOf(starred)), row.copy(primary = station.copy(id = 43), variants = listOf(station.copy(id = 43))))
        val now = System.currentTimeMillis()
        runBlocking {
            val programmes = graph.database.programmes()
            programmes.upsertAll(listOf(Programme(
                feedId = 7, epgChannelId = "news", startUtcMillis = now - 60_000,
                endUtcMillis = now + 3_600_000, title = "Headlines",
            )))
            try {
                withTimeout(5_000) { live.withGuide(listOf(row)).take(2).toList() }
                val atOnce = withTimeout(5_000) { live.withGuide(changed).first() }
                assertThat(atOnce.map { it.primary }).isEqualTo(changed.map { it.primary })
                assertThat(atOnce.map { it.now?.title }).containsExactly("Headlines", null).inOrder()
                assertThat(atOnce.first().programmes).hasSize(1)
            } finally {
                programmes.deleteForFeed(7)
            }
        }
    }

    @Test
    fun `switching provider picks its first populated category even while the rail shows the previous list`() {
        open(AppSettings.PlaylistMode.MERGED)
        shows("Harbour News", "Valley News")
        live.selectSource(2L)
        shows("Puddle Kids")
        live.selectSource(1L)
        shows("Harbour News")
    }

    @Test
    fun `a merged category has the channels of both, and no others`() {
        open(AppSettings.PlaylistMode.MERGED)
        // The app opens on the first one that has something to show.
        shows("Harbour News", "Valley News")
        assertThat(live.visibleCategoryGroups.value.map { it.label }).containsExactly("News", "Sport", "Kids").inOrder()
        live.selectCategory("sport")
        shows("Coast Sports")
        live.selectCategory("kids")
        shows("Puddle Kids")
    }

    @Test
    fun `as the providers have them, two with one number are two`() {
        open(AppSettings.PlaylistMode.ORIGINAL)
        shows("Harbour News")
        val offered = live.visibleCategoryGroups.value
        assertThat(offered.map { it.label }).containsExactly("News", "Sport", "Kids", "News").inOrder()
        for ((group, channel) in offered.zip(listOf("Harbour News", "Coast Sports", "Puddle Kids", "Valley News"))) {
            live.selectCategory(group.key)
            shows(channel)
        }
        // All of them are on screen, which is where it crashed.
        assertThat(screen.texts()).containsAtLeast("News", "Kids", "Sport")
    }

    @Test
    fun `hiding a category takes it and its channels away, and showing it brings both back`() {
        open(AppSettings.PlaylistMode.ORIGINAL)
        shows("Harbour News")
        val sport = live.categoryGroups.value.single { it.label == "Sport" }
        live.setCategoryLocked(sport, true)
        screen.until("it is off the list") { live.visibleCategoryGroups.value.map { it.label }.toSet() == setOf("News", "Kids") }
        live.selectCategory(null)
        shows("Harbour News", "Puddle Kids", "Valley News")

        graph.settings.setHiddenUnlocked(true)
        shows("Harbour News", "Puddle Kids", "Valley News", "Coast Sports")
        graph.settings.setHiddenUnlocked(false)
        shows("Harbour News", "Puddle Kids", "Valley News")

        live.setCategoryLocked(sport, false)
        shows("Harbour News", "Puddle Kids", "Valley News", "Coast Sports")
        assertThat(graph.settings.hiddenCategories.value).isEmpty()
    }

    @Test
    fun `the stream test of a category stays with it`() = runBlocking<Unit> {
        try {
            graph.settings.setOptimiseScope(StreamOptimizer.SCOPE_CATEGORIES)
            graph.settings.setOptimiseCategories(setOf("1|2"))
            assertThat(graph.optimizer.targets().map { it.name }).containsExactly("Harbour News")
            // Picked in an earlier version, which didn't note whose category it was.
            graph.settings.setOptimiseCategories(setOf("3"))
            assertThat(graph.optimizer.targets().map { it.name }).containsExactly("Coast Sports", "Valley News")
        } finally {
            graph.settings.setOptimiseCategories(emptySet())
            graph.settings.setOptimiseScope(StreamOptimizer.SCOPE_FAVOURITES)
        }
    }

    /** It used to say for ever that the channels would be there shortly. */
    @Test
    fun `where there is nothing to show, the page says so`() {
        graph.settings.setHiddenCategories(setOf("news", "sport", "kids"))
        open(AppSettings.PlaylistMode.MERGED)
        screen.until("a word about it") { "No channels in this category." in screen.texts() }
        graph.settings.setHiddenUnlocked(true)
        shows("Harbour News", "Valley News", "Puddle Kids", "Coast Sports")
        screen.until("the word about it is gone") { "No channels in this category." !in screen.texts() }
    }
}
