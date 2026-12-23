/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.radio

import android.app.Application
import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.opentv.core.AppSettings
import app.opentv.data.db.OpenTvDatabase
import app.opentv.data.model.Category
import app.opentv.data.model.Channel
import app.opentv.data.model.Source
import app.opentv.data.model.SourceKind
import app.opentv.data.model.StreamKind
import app.opentv.testing.FakeHttpServer
import app.opentv.testing.TestCatalog
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Stations are marked as they come in, whichever kind of provider they come from. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33])
class RadioImportTest {
    private lateinit var db: OpenTvDatabase
    private lateinit var app: TestCatalog
    private val catalog get() = app.repository

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, OpenTvDatabase::class.java).allowMainThreadQueries().build()
        app = TestCatalog(db, AppSettings.get(context))
    }

    @After
    fun tearDown() {
        app.close()
        db.close()
    }

    private suspend fun source(kind: SourceKind, url: String): Source {
        val source = Source(name = "Test", kind = kind, url = url, username = "u", password = "p", syncMovies = false, syncSeries = false)
        return source.copy(id = db.sources().insert(source))
    }

    private suspend fun stations() = db.channels().allForMatching().filter { it.radio }.map { it.name }

    @Test
    fun `an Xtream provider's stations, by its own mark and by category`() = runBlocking<Unit> {
        FakeHttpServer { request ->
            val body = when (request.query["action"]) {
                "get_live_categories" ->
                    """[{"category_id":"1","category_name":"News"},{"category_id":"4","category_name":"UK| RADIO"}]"""
                "get_live_streams" ->
                    """[{"num":1,"name":"Harbour News","stream_type":"live","stream_id":101,"category_id":"1"},
                        {"num":2,"name":"Talk Shoreline","stream_type":"radio_streams","stream_id":102,"category_id":"1"},
                        {"num":3,"name":"Jazz Quay","stream_type":"live","stream_id":103,"category_id":"4"},
                        {"num":4,"name":"Radio Days","stream_id":104,"category_id":null}]"""
                else -> """{"user_info":{"auth":1,"status":"Active"},"server_info":{}}"""
            }
            FakeHttpServer.Response(200, body)
        }.use { server ->
            catalog.syncLive(source(SourceKind.XTREAM, server.url), 1_000L)
        }
        assertThat(db.channels().allForMatching()).hasSize(4)
        assertThat(stations()).containsExactly("Talk Shoreline", "Jazz Quay")
    }

    @Test
    fun `a playlist's stations, by attribute and by group`() = runBlocking<Unit> {
        val playlist = """
            #EXTM3U
            #EXTINF:-1 tvg-id="a" group-title="Music" radio="true",Harbour FM
            http://127.0.0.1/a
            #EXTINF:-1 tvg-id="b" group-title="Rádio",Quay FM
            http://127.0.0.1/b
            #EXTINF:-1 tvg-id="c" group-title="Music",Music Hits TV
            http://127.0.0.1/c
            #EXTINF:-1 tvg-id="d" group-title="Radio Times TV" radio="false",Listings
            http://127.0.0.1/d
        """.trimIndent()
        FakeHttpServer { FakeHttpServer.Response(200, playlist, "audio/x-mpegurl") }.use { server ->
            catalog.syncLive(source(SourceKind.M3U, server.url + "/list.m3u"), 1_000L)
        }
        assertThat(db.channels().allForMatching()).hasSize(4)
        assertThat(stations()).containsExactly("Harbour FM", "Quay FM")
    }

    @Test
    fun `a tuner in the house called Radio still has television`() = runBlocking<Unit> {
        val lineup = """[{"GuideNumber":"1","GuideName":"Harbour News","URL":"http://127.0.0.1:5004/auto/v1"}]"""
        FakeHttpServer { FakeHttpServer.Response(200, lineup) }.use { tuner ->
            catalog.syncLive(source(SourceKind.HDHOMERUN, tuner.url).copy(name = "Radio"), 1_000L)
        }
        assertThat(db.channels().allForMatching().map { it.name }).containsExactly("Harbour News")
        assertThat(stations()).isEmpty()
    }

    @Test
    fun `channels stored before this are marked by their own provider's category`() = runBlocking<Unit> {
        // Both providers have a category 4, and one of them also has one for films.
        val first = source(SourceKind.XTREAM, "http://one")
        val second = source(SourceKind.XTREAM, "http://two")
        db.categories().upsertAll(
            listOf(
                Category("4", first.id, "Radio", StreamKind.LIVE, 0),
                Category("4", second.id, "News", StreamKind.LIVE, 0),
                Category("5", second.id, "Radio", StreamKind.MOVIE, 1),
            ),
        )
        db.channels().upsertAll(
            listOf(
                stored(first, "a", "Jazz Quay", "4"),
                stored(second, "b", "World Report", "4"),
                stored(second, "c", "Harbour News", "5"),
                stored(second, "d", "Talk Shoreline", null).copy(radio = true),
            ),
        )
        catalog.renormalizeAll()
        assertThat(stations()).containsExactly("Jazz Quay", "Talk Shoreline")
    }

    @Test
    fun `a station is not a quality of the channel that shares its name`() = runBlocking<Unit> {
        val source = source(SourceKind.XTREAM, "http://one")
        db.categories().upsertAll(
            listOf(
                Category("1", source.id, "General", StreamKind.LIVE, 0),
                Category("4", source.id, "Radio", StreamKind.LIVE, 1),
            ),
        )
        db.channels().upsertAll(
            listOf(
                stored(source, "a", "Harbour FHD", "1"),
                stored(source, "b", "Harbour HD", "1"),
                stored(source, "c", "Harbour", "4"),
                stored(source, "d", "Harbour HD", "4"),
            ),
        )
        catalog.renormalizeAll()
        suspend fun copiesOf(id: String) = catalog.variants(db.channels().allForMatching().first { it.streamId == id }).map { it.streamId }
        assertThat(copiesOf("a")).containsExactly("a", "b")
        assertThat(copiesOf("c")).containsExactly("c", "d")
    }

    private fun stored(source: Source, id: String, name: String, category: String?) = Channel(
        sourceId = source.id, streamId = id, name = name, categoryId = category, logoUrl = null, epgChannelId = null,
        number = null, streamUrl = "http://127.0.0.1/$id",
    )
}
