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
import app.opentv.data.model.EpgChannelAlias
import app.opentv.data.model.EpgFeed
import app.opentv.data.model.Programme
import app.opentv.data.model.Source
import app.opentv.data.model.SourceKind
import app.opentv.data.remote.StalkerApi
import app.opentv.data.remote.XtreamApi
import app.opentv.data.repo.CatalogRepository
import app.opentv.data.repo.EpgRepository
import app.opentv.ui.settings.isRemovableFeed
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Issue #109: a provider added from the phone with its own guide URL, then removed under
 * Providers, left "<name> (provider guide)" behind in TV guides — failing with "Provider for this
 * guide no longer exists." and with no Remove button, because a provider's own guide is only
 * ever toggled.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33])
class ProviderGuideRemovalTest {

    private lateinit var db: OpenTvDatabase
    private lateinit var epg: EpgRepository
    private lateinit var catalog: CatalogRepository

    @Before
    fun setUp() {
        db = Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext(),
            OpenTvDatabase::class.java,
        ).allowMainThreadQueries().build()
        val http = OkHttpClient()
        val settings = AppSettings.get(ApplicationProvider.getApplicationContext())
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
            onSourceDeleted = { epg.removeFeedsForProvider(it) },
        )
    }

    @After
    fun tearDown() {
        db.close()
    }

    private suspend fun provider(name: String): Long = db.sources().insert(
        Source(
            name = name,
            kind = SourceKind.M3U,
            url = "http://example.invalid/$name.m3u",
            epgUrl = "http://example.invalid/$name.xml",
        ),
    )

    private suspend fun withGuideData(feed: EpgFeed) {
        db.programmes().upsertAll(
            listOf(
                Programme(
                    feedId = feed.id,
                    epgChannelId = "ch.${feed.id}",
                    startUtcMillis = 0,
                    endUtcMillis = 3_600_000,
                    title = "Programme of ${feed.name}",
                ),
            ),
        )
        db.epgAliases().upsertAll(
            listOf(EpgChannelAlias(feed.id, "ch.${feed.id}", "Channel", "channel")),
        )
    }

    private suspend fun names() = db.epgFeeds().all().map { it.name }

    @Test
    fun removingAProviderRemovesItsGuidesAndTheirData() = runBlocking<Unit> {
        val gone = provider("EPG1")
        val kept = provider("Kept")
        epg.ensureFeeds()
        epg.addCustomFeed("Extra for EPG1", "http://example.invalid/extra.xml", providerSourceId = gone)
        epg.addCustomFeed("Everyone's", "http://example.invalid/all.xml")
        val doomed = db.epgFeeds().allForProvider(gone)
        assertThat(doomed).hasSize(2)
        doomed.forEach { withGuideData(it) }

        catalog.deleteSource(gone)

        assertThat(names()).containsNoneOf("EPG1 (provider guide)", "Extra for EPG1")
        assertThat(names()).containsAtLeast("Kept (provider guide)", "Everyone's")
        assertThat(db.epgFeeds().forProvider(kept)).isNotNull()
        doomed.forEach { assertThat(db.programmes().countForFeed(it.id)).isEqualTo(0) }
        assertThat(db.epgAliases().all()).isEmpty()
        assertThat(db.epgFeeds().orphaned()).isEmpty()
    }

    @Test
    fun guidesLeftBehindByAnOlderVersionAreClearedOnTheNextPass() = runBlocking<Unit> {
        val gone = provider("EPG2")
        val kept = provider("Kept")
        epg.ensureFeeds()
        epg.addCustomFeed("Extra for EPG2", "http://example.invalid/extra2.xml", providerSourceId = gone)
        val orphans = db.epgFeeds().allForProvider(gone)
        orphans.forEach { withGuideData(it) }
        // What 0.14 did: the provider row goes, its guides stay.
        db.sources().delete(gone)
        assertThat(db.epgFeeds().orphaned().map { it.id }).containsExactlyElementsIn(orphans.map { it.id })

        // Opening TV guides (or any sync) runs this.
        epg.ensureFeeds()

        assertThat(names()).containsNoneOf("EPG2 (provider guide)", "Extra for EPG2")
        assertThat(db.epgFeeds().forProvider(kept)).isNotNull()
        orphans.forEach { assertThat(db.programmes().countForFeed(it.id)).isEqualTo(0) }
        assertThat(db.epgAliases().all()).isEmpty()
    }

    @Test
    fun aDisabledProvidersGuideIsNotAnOrphan() = runBlocking<Unit> {
        val off = provider("Off")
        epg.ensureFeeds()
        db.sources().setEnabled(off, false)

        epg.ensureFeeds()

        assertThat(db.epgFeeds().forProvider(off)).isNotNull()
    }

    @Test
    fun everyUserAddedGuideAndEveryOrphanCanBeRemoved() {
        val providers = setOf(1L)
        val own = EpgFeed(name = "P (provider guide)", providerSourceId = 1)
        val orphan = EpgFeed(name = "EPG1 (provider guide)", providerSourceId = 9)
        val extra = EpgFeed(name = "Extra", url = "http://x/e.xml", providerSourceId = 1)
        val custom = EpgFeed(name = "Mine", url = "http://x/m.xml")
        val builtIn = EpgFeed(name = "UK", url = "http://x/uk.xml", builtIn = true)

        assertThat(isRemovableFeed(own, providers)).isFalse()
        assertThat(isRemovableFeed(orphan, providers)).isTrue()
        assertThat(isRemovableFeed(extra, providers)).isTrue()
        assertThat(isRemovableFeed(custom, providers)).isTrue()
        assertThat(isRemovableFeed(builtIn, providers)).isFalse()
        // Until the provider list loads, a provider's guide is not called an orphan.
        assertThat(isRemovableFeed(orphan, null)).isFalse()
    }
}
