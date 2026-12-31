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
import app.opentv.data.model.Channel
import app.opentv.data.model.Programme
import app.opentv.data.model.Source
import app.opentv.data.model.SourceKind
import app.opentv.data.model.StreamKind
import app.opentv.data.remote.XtreamApi
import app.opentv.data.repo.EpgRepository
import app.opentv.testing.TestCatalog
import com.google.common.truth.Truth.assertThat
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.last
import kotlinx.coroutines.flow.produceIn
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * A category behind the parental PIN is out of every list, not just out of the guide. Up to 0.15.8
 * Search still found its channels, and what was on them.
 *
 * There are two providers here, and what is number 1 to one of them is number 2 to the other.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33])
class ClosedCategoriesTest {

    private val queries = CopyOnWriteArrayList<String>()
    private lateinit var db: OpenTvDatabase
    private lateinit var catalog: TestCatalog
    private lateinit var epg: EpgRepository
    private val settings = AppSettings.get(ApplicationProvider.getApplicationContext())
    private val now = 1_800_000_000_000L

    @Before
    fun setUp() = runBlocking<Unit> {
        // One set of settings for all tests of a run, and removing a PIN opens what is hidden for the session.
        settings.setHiddenUnlocked(false)
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), OpenTvDatabase::class.java)
            .allowMainThreadQueries()
            .setQueryCallback({ sql, _ -> queries += sql }, Runnable::run).build()
        catalog = TestCatalog(db, settings)
        epg = EpgRepository(
            programmeDao = db.programmes(),
            sourceDao = db.sources(),
            channelDao = db.channels(),
            feedDao = db.epgFeeds(),
            aliasDao = db.epgAliases(),
            api = XtreamApi(OkHttpClient()),
            http = OkHttpClient(),
            settings = settings,
        )
        for (id in listOf(1L, 2L)) db.sources().insert(Source(id = id, name = "Provider $id", kind = SourceKind.XTREAM, url = "http://$id.example"))
        db.categories().upsertAll(
            listOf(
                category(1, "1", "News"), category(1, "2", "Sport"), category(1, "3", "Events"),
                category(2, "1", "Sport"), category(2, "2", "News"),
            ),
        )
        db.channels().upsertAll(
            listOf(
                channel(1, "1", "Quay News"), channel(1, "2", "Quay Sports", favourite = true),
                channel(2, "1", "Quay Racing"), channel(2, "2", "Quay Weather", favourite = true),
            ),
        )
    }

    @After
    fun tearDown() {
        settings.setHiddenCategories(emptySet())
        settings.setHiddenUnlocked(false)
        settings.setCategoriesOff(settings.offCategories.value, false)
        catalog.close()
        db.close()
    }

    private fun category(source: Long, id: String, name: String) =
        Category(id = id, sourceId = source, name = name, kind = StreamKind.LIVE)

    private fun channel(source: Long, category: String, name: String, favourite: Boolean = false) = Channel(
        sourceId = source, streamId = name, name = name, categoryId = category, logoUrl = null, epgChannelId = name,
        number = null, streamUrl = "http://$source.example/$name.ts", favourite = favourite,
    )

    private suspend fun names(channels: Flow<List<Channel>>) = channels.first().map { it.name }
    private suspend fun found() = names(catalog.repository.searchChannels("quay"))

    @Test
    fun `visibility without category locks needs no category query`() = runBlocking<Unit> {
        val sport = channel(1, "2", "Quay Sports")
        settings.setCategoriesOff(setOf("1|1"), true)
        settings.setPin("2468")
        settings.setChannelsLocked(listOf(sport), true)
        try {
            queries.clear()
            val visible = catalog.repository.observeVisible().first()
            assertThat(visible.closedCategories).containsExactly("1|1")
            assertThat(visible.lists(sport)).isTrue()
            assertThat(visible.shows(sport)).isFalse()
            assertThat(queries.filter { it.contains("FROM categories", ignoreCase = true) }).isEmpty()
        } finally {
            settings.setChannelsLocked(listOf(sport), false)
            settings.clearPin()
        }
    }

    @Test
    fun `a running list picks up the first lock and later category changes`() = runBlocking<Unit> {
        val updates = catalog.repository.observeVisible().produceIn(this)
        suspend fun closed() = withTimeout(5_000) { updates.receive().closedCategories }
        try {
            assertThat(closed()).isEmpty()
            settings.setHiddenCategories(setOf("sport"))
            assertThat(closed()).containsExactly("1|2", "2|1")
            db.categories().upsertAll(listOf(category(2, "3", "Sport")))
            assertThat(closed()).containsExactly("1|2", "2|1", "2|3")
            settings.setHiddenUnlocked(true)
            assertThat(closed()).isEmpty()
            settings.setHiddenUnlocked(false)
            assertThat(closed()).containsExactly("1|2", "2|1", "2|3")
            settings.setHiddenCategories(emptySet())
            assertThat(closed()).isEmpty()
        } finally {
            updates.cancel()
        }
    }

    @Test
    fun `behind the PIN it is out of every list until the PIN is entered`() = runBlocking<Unit> {
        assertThat(found()).containsExactly("Quay News", "Quay Sports", "Quay Racing", "Quay Weather")

        settings.setHiddenCategories(setOf("sport"))
        assertThat(found()).containsExactly("Quay News", "Quay Weather")
        assertThat(catalog.repository.listedChannels().map { it.name }).containsExactly("Quay News", "Quay Weather")
        assertThat(catalog.repository.listedChannels(sourceId = 2).map { it.name }).containsExactly("Quay Weather")
        assertThat(catalog.repository.listedFavourites().map { it.name }).containsExactly("Quay Weather")
        // The channel manager is there to tidy up what is hidden as well.
        assertThat(names(catalog.repository.searchChannelsIncludingHidden("quay"))).hasSize(4)

        settings.setHiddenUnlocked(true)
        assertThat(found()).hasSize(4)
        assertThat(catalog.repository.listedFavourites()).hasSize(2)
    }

    @Test
    fun `the app doesn't start on a channel from behind the PIN`() = runBlocking<Unit> {
        val sports = db.channels().bySourceStream(1, "Quay Sports")!!.id
        val news = db.channels().bySourceStream(1, "Quay News")!!.id
        assertThat(catalog.repository.mayList(sports)).isTrue()
        settings.setHiddenCategories(setOf("sport"))
        assertThat(catalog.repository.mayList(sports)).isFalse()
        assertThat(catalog.repository.mayList(news)).isTrue()
        assertThat(catalog.repository.mayList(12_345)).isFalse()
    }

    @Test
    fun `searching the guide doesn't tell what is on there either`() = runBlocking<Unit> {
        epg.addCustomFeed("Guide", "http://example.invalid/guide.xml")
        val feed = db.epgFeeds().all().first().id
        db.programmes().upsertAll(
            listOf("Quay Sports", "Quay News").map {
                Programme(feedId = feed, epgChannelId = it, startUtcMillis = now, endUtcMillis = now + 3_600_000, title = "Regatta on $it")
            },
        )
        suspend fun found() = epg.searchProgrammes("regatta", now, catalog.repository.observeVisible().first()).last().map { it.channel.name }
        assertThat(found()).containsExactly("Quay Sports", "Quay News")
        settings.setHiddenCategories(setOf("sport"))
        assertThat(found()).containsExactly("Quay News")
    }

    @Test
    fun `switched off, a category is out at its own provider only`() = runBlocking<Unit> {
        settings.setCategoriesOff(listOf(AppSettings.categoryKey(1, "1")), true)
        assertThat(found()).containsExactly("Quay Sports", "Quay Racing", "Quay Weather")
    }

    @Test
    fun `a category counts as filled while it has a channel to show`() = runBlocking<Unit> {
        suspend fun filled() = catalog.repository.observeFilledCategories().first()
        assertThat(filled()).containsExactly("1|1", "1|2", "2|1", "2|2")
        db.channels().setHidden(db.channels().bySourceStream(2, "Quay Racing")!!.id, true)
        assertThat(filled()).containsExactly("1|1", "1|2", "2|2")

        assertThat(catalog.repository.observeHasChannels(2).first()).isTrue()
        db.channels().setHidden(db.channels().bySourceStream(2, "Quay Weather")!!.id, true)
        assertThat(catalog.repository.observeHasChannels(2).first()).isFalse()
        assertThat(catalog.repository.observeHasChannels().first()).isTrue()
    }
}
