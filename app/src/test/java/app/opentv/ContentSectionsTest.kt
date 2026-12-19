/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv

import android.app.Application
import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.opentv.core.AppSettings
import app.opentv.core.ContentSection
import app.opentv.core.ContentSections
import app.opentv.data.db.OpenTvDatabase
import app.opentv.data.model.Channel
import app.opentv.data.model.Movie
import app.opentv.data.model.Programme
import app.opentv.data.model.Series
import app.opentv.data.model.Source
import app.opentv.data.model.SourceKind
import app.opentv.data.remote.StalkerApi
import app.opentv.data.remote.XtreamApi
import app.opentv.data.repo.CatalogRepository
import app.opentv.data.repo.EpgRepository
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Settings → Content (#106 follow-up): a section switched off is hidden — no tab (see
 * [NavTabsTest]), nothing in Search, no sync — and the last section on can't be switched off.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
class ContentSectionsTest {
    private lateinit var db: OpenTvDatabase
    private lateinit var settings: AppSettings
    private lateinit var catalog: CatalogRepository
    private lateinit var epg: EpgRepository

    private val now = System.currentTimeMillis()

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, OpenTvDatabase::class.java).allowMainThreadQueries().build()
        settings = AppSettings.get(context)
        allOn()
        val http = OkHttpClient()
        catalog = CatalogRepository(
            sourceDao = db.sources(),
            channelDao = db.channels(),
            categoryDao = db.categories(),
            movieDao = db.movies(),
            seriesDao = db.series(),
            episodeDao = db.episodes(),
            positionDao = db.positions(),
            api = XtreamApi(http),
            stalkerApi = StalkerApi(http),
            http = http,
            settings = settings,
        )
        epg = EpgRepository(
            programmeDao = db.programmes(),
            feedDao = db.epgFeeds(),
            aliasDao = db.epgAliases(),
            channelDao = db.channels(),
            sourceDao = db.sources(),
            api = XtreamApi(http),
            http = http,
            settings = settings,
        )
    }

    @After
    fun tearDown() {
        // The settings object outlives the test; leave it as every other test expects it.
        allOn()
        db.close()
    }

    private fun allOn() {
        ContentSection.entries.forEach { settings.setSectionEnabled(it, true) }
    }

    // ---- The last-one rule ---------------------------------------------------------------------

    @Test
    fun `any section can go while another is on`() {
        val all = ContentSections.State(live = true, movies = true, series = true)
        ContentSection.entries.forEach { assertThat(ContentSections.canTurnOff(it, all)).isTrue() }
        val two = ContentSections.State(live = false, movies = true, series = true)
        assertThat(ContentSections.canTurnOff(ContentSection.MOVIES, two)).isTrue()
        assertThat(ContentSections.canTurnOff(ContentSection.SERIES, two)).isTrue()
    }

    @Test
    fun `the last section on can't be switched off`() {
        val onlyMovies = ContentSections.State(live = false, movies = true, series = false)
        assertThat(ContentSections.canTurnOff(ContentSection.MOVIES, onlyMovies)).isFalse()
        // Switching off what is already off is harmless.
        assertThat(ContentSections.canTurnOff(ContentSection.LIVE, onlyMovies)).isTrue()
    }

    @Test
    fun `settings refuse to switch off the last section`() {
        assertThat(settings.setLiveEnabled(false)).isTrue()
        assertThat(settings.setSeriesEnabled(false)).isTrue()
        assertThat(settings.setMoviesEnabled(false)).isFalse()

        assertThat(settings.moviesEnabled.value).isTrue()
        assertThat(settings.contentSections())
            .isEqualTo(ContentSections.State(live = false, movies = true, series = false))

        // Turning another back on frees Movies to go.
        assertThat(settings.setLiveEnabled(true)).isTrue()
        assertThat(settings.setMoviesEnabled(false)).isTrue()
        assertThat(settings.contentSections())
            .isEqualTo(ContentSections.State(live = true, movies = false, series = false))
    }

    @Test
    fun `everything off from an older version reads as everything on`() {
        assertThat(ContentSections.normalised(ContentSections.State(false, false, false)))
            .isEqualTo(ContentSections.State(true, true, true))
        val some = ContentSections.State(live = false, movies = true, series = false)
        assertThat(ContentSections.normalised(some)).isEqualTo(some)
    }

    // ---- Search --------------------------------------------------------------------------------

    private suspend fun seed() {
        val sourceId = db.sources().insert(
            Source(name = "Demo", kind = SourceKind.XTREAM, url = "http://example.invalid", username = "u", password = "p"),
        )
        db.channels().upsertAll(
            listOf(
                Channel(
                    sourceId = sourceId, streamId = "1", name = "Harbour News", categoryId = null, logoUrl = null,
                    epgChannelId = "harbour.news", number = null, streamUrl = "http://example.invalid/live/1.ts",
                ),
            ),
        )
        db.movies().upsertAll(
            listOf(
                Movie(
                    sourceId = sourceId, streamId = "2", name = "Harbour Lights", categoryId = null, posterUrl = null,
                    rating = null, year = null, plot = null, durationSeconds = null,
                    containerExtension = "mp4", streamUrl = "http://example.invalid/movie/2.mp4",
                ),
            ),
        )
        db.series().upsertAll(
            listOf(
                Series(
                    sourceId = sourceId, seriesId = "3", name = "Harbour Street", categoryId = null,
                    posterUrl = null, rating = null, year = null, plot = null,
                ),
            ),
        )
    }

    private suspend fun found(): Triple<Int, Int, Int> = Triple(
        catalog.searchChannels("harbour").first().size,
        catalog.searchMovies("harbour").first().size,
        catalog.searchSeries("harbour").first().size,
    )

    @Test
    fun `search finds every section while all are on`() = runBlocking {
        seed()
        assertThat(found()).isEqualTo(Triple(1, 1, 1))
    }

    @Test
    fun `search leaves out a section that is switched off`() = runBlocking {
        seed()

        settings.setMoviesEnabled(false)
        assertThat(found()).isEqualTo(Triple(1, 0, 1))

        settings.setSeriesEnabled(false)
        assertThat(found()).isEqualTo(Triple(1, 0, 0))

        settings.setMoviesEnabled(true)
        settings.setLiveEnabled(false)
        assertThat(found()).isEqualTo(Triple(0, 1, 0))
    }

    @Test
    fun `the channel manager still finds channels with live tv off`() = runBlocking {
        seed()
        settings.setLiveEnabled(false)
        assertThat(catalog.searchChannelsIncludingHidden("harbour").first()).hasSize(1)
    }

    @Test
    fun `guide search finds nothing with live tv off`() = runBlocking {
        seed()
        epg.addCustomFeed("Demo guide", "http://example.invalid/guide.xml")
        val feed = db.epgFeeds().all().first()
        db.programmes().upsertAll(
            listOf(
                Programme(
                    feedId = feed.id, epgChannelId = "harbour.news",
                    startUtcMillis = now - 60_000, endUtcMillis = now + 3_600_000, title = "Harbour Tonight",
                ),
            ),
        )
        assertThat(epg.searchProgrammes("harbour", now)).isNotEmpty()

        settings.setLiveEnabled(false)
        assertThat(epg.searchProgrammes("harbour", now)).isEmpty()
    }
}
