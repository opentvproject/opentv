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
import app.opentv.data.model.Channel
import app.opentv.data.model.EpgFeed
import app.opentv.data.model.Programme
import app.opentv.data.model.Source
import app.opentv.data.model.SourceKind
import app.opentv.data.remote.XtreamApi
import app.opentv.data.repo.EpgRepository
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
 * A guide the viewer picks for a channel by hand. One channel of the list is often several of the
 * provider's, and the copy that is played needn't be the one that was in the list.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33])
class PickedGuideTest {
    private val now = 1_800_000_000_000L
    private val settings = AppSettings.get(ApplicationProvider.getApplicationContext())
    private lateinit var db: OpenTvDatabase
    private lateinit var epg: EpgRepository

    @Before
    fun setUp() = runBlocking<Unit> {
        settings.setPlaylistMode(AppSettings.PlaylistMode.MERGED)
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), OpenTvDatabase::class.java)
            .allowMainThreadQueries().build()
        val http = OkHttpClient()
        epg = EpgRepository(
            programmeDao = db.programmes(), feedDao = db.epgFeeds(), aliasDao = db.epgAliases(), channelDao = db.channels(),
            sourceDao = db.sources(), api = XtreamApi(http), http = http, settings = settings,
        )
        val provider = db.sources().insert(Source(name = "One", kind = SourceKind.M3U, url = "http://one.example/list"))
        val other = db.sources().insert(Source(name = "Two", kind = SourceKind.M3U, url = "http://two.example/list"))
        // The same channel in two categories, once more in high definition, and at another provider.
        db.channels().upsertAll(
            listOf(
                channel(provider, "film", "klasik", quality = 2), channel(provider, "all", "klasik", quality = 2),
                channel(provider, "hd", "klasik", quality = 3), channel(other, "x", "klasik", quality = 2),
                channel(provider, "news", "news", quality = 2), channel(provider, "nameless", "", quality = 2),
                channel(other, "nameless", "", quality = 2),
            ),
        )
        val feed = db.epgFeeds().insert(EpgFeed(name = "Guide", url = "http://guide.example"))
        db.programmes().upsertAll(listOf(Programme(feedId = feed, epgChannelId = "klasik.sk", title = "On now", startUtcMillis = now - 1, endUtcMillis = now + 1)))
    }

    @After
    fun tearDown() {
        db.close()
        settings.setPlaylistMode(AppSettings.PlaylistMode.MERGED)
    }

    private fun channel(source: Long, stream: String, key: String, quality: Int) = Channel(
        sourceId = source, streamId = stream, name = key, displayName = key, groupKey = key, streamUrl = "http://x/$stream",
        logoUrl = null, categoryId = stream, number = null, epgChannelId = null, qualityRank = quality,
    )

    private suspend fun all() = db.channels().allForMatching()
    private suspend fun picked() = all().filter { it.epgOverrideId != null }.map { it.streamId }
    private suspend fun id(stream: String) = all().first { it.streamId == stream }.id

    @Test
    fun `every copy of the channel gets it`() = runBlocking<Unit> {
        epg.setManualOverride(id("film"), "klasik.sk")
        assertThat(picked()).containsExactly("film", "all", "hd", "x")
        for (copy in all().filter { it.groupKey == "klasik" }) {
            assertThat(epg.nowNext(copy.epgCandidates, now).first?.title).isEqualTo("On now")
        }
        // Back to the automatic one, from any of them.
        epg.setManualOverride(id("hd"), null)
        epg.runMatcher()
        assertThat(picked()).isEmpty()
    }

    @Test
    fun `one that was picked for a single copy, or before there were more, goes for all`() = runBlocking<Unit> {
        db.channels().setEpgOverride(id("film"), "klasik.sk")
        epg.runMatcher()
        assertThat(picked()).containsExactly("film", "all", "hd", "x")
    }

    @Test
    fun `what was picked for another copy stays`() = runBlocking<Unit> {
        db.channels().setEpgOverride(id("film"), "klasik.sk")
        db.channels().setEpgOverride(id("x"), "other.sk")
        epg.runMatcher()
        assertThat(all().first { it.streamId == "film" }.epgOverrideId).isEqualTo("klasik.sk")
        assertThat(all().first { it.streamId == "x" }.epgOverrideId).isEqualTo("other.sk")
        assertThat(picked()).containsExactly("film", "all", "hd", "x")
    }

    @Test
    fun `channels without a name to go by have nothing to do with each other`() = runBlocking<Unit> {
        epg.setManualOverride(id("nameless"), "klasik.sk")
        epg.runMatcher()
        assertThat(picked()).hasSize(1)
    }

    @Test
    fun `in the provider's own list every entry stands for itself`() = runBlocking<Unit> {
        settings.setPlaylistMode(AppSettings.PlaylistMode.ORIGINAL)
        epg.setManualOverride(id("film"), "klasik.sk")
        epg.runMatcher()
        assertThat(picked()).containsExactly("film")
    }
}
