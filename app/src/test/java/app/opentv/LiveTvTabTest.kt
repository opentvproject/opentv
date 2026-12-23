/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.opentv.data.db.OpenTvDatabase
import app.opentv.data.model.Source
import app.opentv.data.model.SourceKind
import app.opentv.server.JellyfinTestServers.Companion.channel
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Someone who only has a media server isn't shown a Live TV page with nothing on it. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33])
class LiveTvTabTest {

    private lateinit var db: OpenTvDatabase

    @Before
    fun setUp() {
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), OpenTvDatabase::class.java)
            .allowMainThreadQueries().build()
    }

    @After
    fun tearDown() = db.close()

    private suspend fun shown() = db.sources().observeHasLiveTv().first()
    private suspend fun add(kind: SourceKind) = db.sources().insert(Source(name = "$kind", kind = kind, url = "http://$kind"))

    @Test
    fun `media servers only have live TV once they have channels`() = runBlocking<Unit> {
        // Nothing yet: the page says how to add a provider.
        assertThat(shown()).isTrue()
        add(SourceKind.PLEX)
        add(SourceKind.EMBY)
        val attic = add(SourceKind.JELLYFIN)
        assertThat(shown()).isFalse()

        db.channels().upsertAll(listOf(channel("c1").copy(sourceId = attic)))
        assertThat(shown()).isTrue()
        db.sources().setContent(attic, live = false, movies = true, series = true)
        assertThat(shown()).isFalse()
    }

    @Test
    fun `any other provider has it, even before its channels are in`() = runBlocking<Unit> {
        add(SourceKind.PLEX)
        for (kind in listOf(SourceKind.XTREAM, SourceKind.M3U, SourceKind.STALKER, SourceKind.HDHOMERUN)) {
            val id = add(kind)
            assertThat(shown()).isTrue()
            db.sources().setEnabled(id, false)
            assertThat(shown()).isFalse()
        }
    }

    @Test
    fun `only providers with a place on live TV are offered there`() = runBlocking<Unit> {
        suspend fun offered() = db.sources().observeWithLiveTv().first().map { it.kind }
        val attic = add(SourceKind.JELLYFIN)
        val provider = add(SourceKind.XTREAM)
        add(SourceKind.PLEX)
        add(SourceKind.HDHOMERUN)
        assertThat(offered()).containsExactly(SourceKind.XTREAM, SourceKind.HDHOMERUN).inOrder()

        db.channels().upsertAll(listOf(channel("c1").copy(sourceId = attic)))
        db.sources().setContent(provider, live = false, movies = true, series = true)
        assertThat(offered()).containsExactly(SourceKind.JELLYFIN, SourceKind.HDHOMERUN).inOrder()
        db.sources().setEnabled(attic, false)
        assertThat(offered()).containsExactly(SourceKind.HDHOMERUN)
    }

    @Test
    fun `with everything switched off the page is there to say so`() = runBlocking<Unit> {
        db.sources().setEnabled(add(SourceKind.PLEX), false)
        assertThat(shown()).isTrue()
    }
}
