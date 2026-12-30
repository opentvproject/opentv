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
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.last
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Search's "Include hidden" (#145) brings back what the viewer hid one by one, and nothing that a
 * lock or a switched-off category keeps out. Every other channel search stays as it was.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33])
class SearchIncludeHiddenTest {

    private lateinit var db: OpenTvDatabase
    private lateinit var catalog: TestCatalog
    private lateinit var epg: EpgRepository
    private val settings = AppSettings.get(ApplicationProvider.getApplicationContext())
    private val now = 1_800_000_000_000L

    @Before
    fun setUp() = runBlocking<Unit> {
        reset()
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), OpenTvDatabase::class.java)
            .allowMainThreadQueries().build()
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
        db.sources().insert(Source(id = 1, name = "Provider", kind = SourceKind.XTREAM, url = "http://1.example"))
        db.categories().upsertAll(listOf(category("1", "News"), category("2", "Sport"), category("3", "Kids")))
        db.channels().upsertAll(
            listOf(channel("1", "Quay News"), channel("1", "Quay Shopping"), channel("2", "Quay Sports"), channel("3", "Quay Cartoons")),
        )
        db.channels().setHidden(db.channels().bySourceStream(1, "Quay Shopping")!!.id, true)
    }

    @After
    fun tearDown() {
        reset()
        catalog.close()
        db.close()
    }

    // The settings object outlives the test; leave it as every other test expects it.
    private fun reset() {
        settings.setSearchIncludeHidden(false)
        settings.setHiddenCategories(emptySet())
        settings.setHiddenUnlocked(false)
        settings.setCategoriesOff(settings.offCategories.value, false)
    }

    private fun category(id: String, name: String) = Category(id = id, sourceId = 1, name = name, kind = StreamKind.LIVE)

    private fun channel(category: String, name: String) = Channel(
        sourceId = 1, streamId = name, name = name, categoryId = category, logoUrl = null, epgChannelId = name,
        number = null, streamUrl = "http://1.example/$name.ts",
    )

    private suspend fun found(includeHidden: Boolean) =
        catalog.repository.searchChannels("quay", includeHidden).first().map { it.name }

    @Test
    fun `off by default`() {
        assertThat(settings.searchIncludeHidden.value).isFalse()
    }

    @Test
    fun `a channel hidden one by one is found only when asked for`() = runBlocking<Unit> {
        assertThat(found(includeHidden = false)).containsExactly("Quay News", "Quay Sports", "Quay Cartoons")
        assertThat(found(includeHidden = true)).containsExactly("Quay News", "Quay Shopping", "Quay Sports", "Quay Cartoons")
    }

    @Test
    fun `a switched-off category stays out either way`() = runBlocking<Unit> {
        settings.setCategoriesOff(listOf(AppSettings.categoryKey(1, "2")), true)
        assertThat(found(includeHidden = true)).doesNotContain("Quay Sports")
    }

    @Test
    fun `behind the PIN stays out until the PIN is entered`() = runBlocking<Unit> {
        settings.setHiddenCategories(setOf("kids"))
        assertThat(found(includeHidden = true)).doesNotContain("Quay Cartoons")
        settings.setHiddenUnlocked(true)
        assertThat(found(includeHidden = true)).contains("Quay Cartoons")
    }

    @Test
    fun `the other channel searches leave hidden channels out as before`() = runBlocking<Unit> {
        // The guide's own search and the channel pickers call this without the flag.
        assertThat(catalog.repository.searchChannels("quay").first().map { it.name }).doesNotContain("Quay Shopping")
    }

    @Test
    fun `the guide's programmes follow the same choice`() = runBlocking<Unit> {
        epg.addCustomFeed("Guide", "http://example.invalid/guide.xml")
        val feed = db.epgFeeds().all().first().id
        db.programmes().upsertAll(
            listOf("Quay Shopping", "Quay News", "Quay Cartoons").map {
                Programme(feedId = feed, epgChannelId = it, startUtcMillis = now, endUtcMillis = now + 3_600_000, title = "Regatta on $it")
            },
        )
        settings.setHiddenCategories(setOf("kids"))
        suspend fun found(includeHidden: Boolean) =
            epg.searchProgrammes("regatta", now, catalog.repository.observeVisible().first(), includeHidden = includeHidden).last()
                .map { it.channel.name }
        assertThat(found(includeHidden = false)).containsExactly("Quay News")
        assertThat(found(includeHidden = true)).containsExactly("Quay News", "Quay Shopping")
    }
}
