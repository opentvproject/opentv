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
import app.opentv.player.PlaybackQueue
import app.opentv.testing.TestCatalog
import com.google.common.truth.Truth.assertThat
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * What up and down go through in a player that was opened without a list, straight into the last channel.
 * Up to 0.15.8 it stopped at every copy of a channel, though the list shows each channel once. Several
 * playlists of one country's channels, as in issue 140, have most of them more than once.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33])
class PlayerOrderTest {

    private val settings = AppSettings.get(ApplicationProvider.getApplicationContext())
    private lateinit var db: OpenTvDatabase
    private lateinit var catalog: TestCatalog

    private val quay = channel(1, "quay", quality = 1)
    private val family = channel(2, "family", quality = 1)
    private val familyInHd = channel(3, "family", quality = 3)
    private val films = channel(4, "films", quality = 2)
    private val familyElsewhere = channel(5, "family", quality = 3, source = 2)
    private val list = listOf(quay, family, familyInHd, films, familyElsewhere)

    @Before
    fun setUp() {
        settings.setPlaylistMode(AppSettings.PlaylistMode.MERGED)
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), OpenTvDatabase::class.java)
            .allowMainThreadQueries().build()
        catalog = TestCatalog(db, settings)
    }

    @After
    fun tearDown() {
        settings.setPlaylistMode(AppSettings.PlaylistMode.MERGED)
        catalog.close()
        db.close()
    }

    @Test
    fun `playback queue items are built only on access and not during id lookup`() {
        var built = 0
        val queue = PlaybackQueue.lazyItems((1L..300L).toList(), { it }) {
            built++
            PlaybackQueue.Item(it, "Channel $it", null)
        }
        assertThat(built).isEqualTo(0)
        assertThat(PlaybackQueue.indexOf(queue, 299)).isEqualTo(298)
        assertThat(PlaybackQueue.indexOfAny(queue, setOf(10, 20))).isEqualTo(9)
        assertThat(built).isEqualTo(0)
        assertThat(PlaybackQueue.itemOf(queue, 299)?.name).isEqualTo("Channel 299")
        assertThat(built).isEqualTo(1)
        assertThat(PlaybackQueue.itemOf(queue, 999)).isNull()
        assertThat(built).isEqualTo(1)
    }

    @Test
    fun `each channel comes once, where the list has it and in its best quality`() {
        assertThat(order(onScreen = quay)).containsExactly(quay, familyInHd, films).inOrder()
    }

    @Test
    fun `the copy that is on screen keeps its place, whichever it is`() {
        assertThat(order(onScreen = family)).containsExactly(quay, family, films).inOrder()
        // Not in the list itself: a favourite can be playing from a copy nobody marked.
        val another = channel(9, "quay", quality = 3, source = 2)
        assertThat(order(onScreen = another)).containsExactly(another, familyInHd, films).inOrder()
    }

    @Test
    fun `channels without a name to go by are no copies of each other`() {
        val nameless = listOf(channel(6, "", quality = 1), channel(7, "", quality = 1))
        assertThat(catalog.repository.onceEach(nameless, onScreen = nameless[1])).isEqualTo(nameless)
    }

    @Test
    fun `in the provider's own list every entry is a stop`() {
        settings.setPlaylistMode(AppSettings.PlaylistMode.ORIGINAL)
        assertThat(order(onScreen = family)).isEqualTo(list)
    }

    @Test
    fun `bounded picker navigation reads no playback records`() = kotlinx.coroutines.runBlocking<Unit> {
        for (id in 1L..2L) db.sources().insert(app.opentv.data.model.Source(
            id = id, name = "Provider $id", kind = app.opentv.data.model.SourceKind.M3U, url = "http://example.invalid",
        ))
        db.channels().upsertAll(list)
        val navigation = catalog.repository.listedNavigationChannels(limit = 2)
        assertThat(navigation).hasSize(2)
        assertThat(navigation.all { it.streamUrl.isEmpty() }).isTrue()
        assertThat(db.channels().byId(navigation.first().id)?.streamUrl).isNotEmpty()
    }

    private fun order(onScreen: Channel) = catalog.repository.onceEach(list, onScreen)

    private fun channel(id: Long, key: String, quality: Int, source: Long = 1) = Channel(
        id = id, sourceId = source, streamId = "$id", name = key, displayName = key, groupKey = key,
        streamUrl = "http://x/$id", logoUrl = null, categoryId = null, number = null, epgChannelId = null, qualityRank = quality,
    )
}
