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
import app.opentv.data.db.OpenTvDatabase
import app.opentv.data.model.Channel
import app.opentv.data.model.Movie
import app.opentv.data.model.Source
import app.opentv.data.model.SourceKind
import app.opentv.ui.Tab
import app.opentv.ui.visibleTabs
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The tabs along the bottom of a phone, or down the rail on a TV (#106).
 *
 * A content type switched off in Settings (to sync faster) took its tab with it, though its
 * channels and films were still on the device and still found by Search — leaving a phone with
 * only Shows and no way back to Live TV or Movies short of finding the switch again.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
class NavTabsTest {
    private lateinit var database: OpenTvDatabase

    @Before
    fun setUp() {
        database = Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext<Context>(),
            OpenTvDatabase::class.java,
        ).allowMainThreadQueries().build()
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun `every content type shows its tab, library last`() {
        assertThat(visibleTabs(live = true, movies = true, series = true))
            .containsExactly(Tab.LIVE, Tab.MY_VIEW, Tab.MOVIES, Tab.SHOWS, Tab.LIBRARY).inOrder()
    }

    @Test
    fun `the library is always there`() {
        assertThat(visibleTabs(live = false, movies = false, series = false)).containsExactly(Tab.LIBRARY)
    }

    @Test
    fun `the reported phone had only shows`() {
        // What the screenshot in #106 shows: Live TV and Movies off, Shows on.
        assertThat(visibleTabs(live = false, movies = false, series = true))
            .containsExactly(Tab.MY_VIEW, Tab.SHOWS, Tab.LIBRARY).inOrder()
    }

    @Test
    fun `the database says when there is something of each kind`() = runBlocking {
        assertThat(database.channels().observeAny().first()).isFalse()
        assertThat(database.movies().observeAny().first()).isFalse()
        assertThat(database.series().observeAny().first()).isFalse()

        val sourceId = database.sources().insert(
            Source(name = "Panel", kind = SourceKind.XTREAM, url = "http://panel", username = "u", password = "p"),
        )
        database.channels().upsertAll(
            listOf(Channel(sourceId = sourceId, streamId = "1", name = "One", categoryId = null, logoUrl = null, epgChannelId = null, number = null, streamUrl = "http://panel/live/u/p/1.ts")),
        )
        database.movies().upsertAll(
            listOf(
                Movie(
                    sourceId = sourceId, streamId = "2", name = "Film", categoryId = null, posterUrl = null,
                    rating = null, year = null, plot = null, durationSeconds = null,
                    containerExtension = "mp4", streamUrl = "http://panel/movie/u/p/2.mp4",
                ),
            ),
        )

        assertThat(database.channels().observeAny().first()).isTrue()
        assertThat(database.movies().observeAny().first()).isTrue()
        assertThat(database.series().observeAny().first()).isFalse()
    }

    @Test
    fun `a switched-off provider's rows do not count`() = runBlocking {
        val sourceId = database.sources().insert(
            Source(name = "Off", kind = SourceKind.XTREAM, url = "http://panel", username = "u", password = "p", enabled = false),
        )
        database.channels().upsertAll(
            listOf(Channel(sourceId = sourceId, streamId = "1", name = "One", categoryId = null, logoUrl = null, epgChannelId = null, number = null, streamUrl = "http://panel/live/u/p/1.ts")),
        )

        assertThat(database.channels().observeAny().first()).isFalse()
    }
}
