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
import app.opentv.data.model.Source
import app.opentv.data.model.SourceKind
import app.opentv.data.model.StreamKind
import app.opentv.data.repo.CatalogRepository.SyncResult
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

/** A portal hands out a link for each viewing, and many of those work only once. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33])
class StalkerLinkTest {

    private lateinit var db: OpenTvDatabase
    private lateinit var app: TestCatalog
    private var links = 0

    /** What the portal says instead of giving a link. */
    private var refusal: String? = null

    /** How many calls in a row it answers with nothing, as when a token has run out. */
    private var silent = 0

    private val portal = FakeHttpServer { request ->
        val action = request.query["action"]
        if (action == "create_link" && silent > 0) return@FakeHttpServer FakeHttpServer.Response(200, "").also { silent-- }
        when (action) {
            "handshake" -> FakeHttpServer.Response(200, """{"js":{"token":"t1"}}""")
            "get_profile" -> FakeHttpServer.Response(200, """{"js":{"id":1}}""")
            "create_link" -> FakeHttpServer.Response(
                200,
                when {
                    refusal != null -> """{"js":{"id":7,"cmd":"","error":"$refusal"}}"""
                    request.query["cmd"].isNullOrEmpty() -> """{"js":{"id":7,"cmd":"ffmpeg ","error":""}}"""
                    else -> """{"js":{"cmd":"ffmpeg http://cdn/${request.query["cmd"]}?play=${++links}"}}"""
                },
            )
            "get_genres" -> FakeHttpServer.Response(200, """{"js":[{"id":"*","title":"All"},{"id":"1","title":"News"}]}""")
            "get_all_channels" -> FakeHttpServer.Response(
                200, """{"js":{"data":[{"id":"7","name":"Harbour News","number":"1","tv_genre_id":"1","cmd":"ch7"}]}}""",
            )
            else -> FakeHttpServer.Response(404)
        }
    }

    private val source by lazy { Source(id = 5, name = "Portal", kind = SourceKind.STALKER, url = portal.url, macAddress = "00:1A:79:00:00:01") }
    private val news = Channel(
        id = 1, sourceId = 5, streamId = "7", name = "News", categoryId = null, logoUrl = null, epgChannelId = null, number = 1,
        streamUrl = "stalker://5/7", cmd = "ch7",
    )

    @Before
    fun setUp() {
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), OpenTvDatabase::class.java)
            .allowMainThreadQueries().build()
        app = TestCatalog(db, AppSettings.get(ApplicationProvider.getApplicationContext()))
    }

    @After
    fun tearDown() {
        app.close()
        db.close()
        portal.close()
    }

    @Test
    fun `every connection gets a link of its own`() = runBlocking<Unit> {
        val viewing = app.repository.served(news, source)!!
        assertThat(viewing.singleUse).isTrue()
        assertThat(viewing.open(converted = false, afresh = false)!!.url).isEqualTo("http://cdn/ch7?play=1")
        assertThat(viewing.open(converted = false, afresh = false)!!.url).isEqualTo("http://cdn/ch7?play=2")
        assertThat(viewing.open(converted = false, afresh = true)!!.url).isEqualTo("http://cdn/ch7?play=3")
    }

    private fun whyNot(channel: Channel = news): String? = runBlocking {
        runCatching { app.repository.served(channel, source)!!.open(converted = false, afresh = false) }.exceptionOrNull()?.message
    }

    /** Up to 0.15.8 the player was given the placeholder instead of a link, and showed the code of the error that made. */
    @Test
    fun `a portal that gives no link has said why`() {
        refusal = "limit"
        assertThat(whyNot()).contains("as many devices as it allows")
        refusal = "access_denied"
        assertThat(whyNot()).contains("doesn't include this channel")
        for (other in listOf("nothing_to_play", "link_fault", "")) {
            refusal = other
            assertThat(whyNot()).contains("no stream for this channel")
        }
        refusal = null
        assertThat(whyNot(news.copy(cmd = null))).contains("no stream for this channel")
        assertThat(links).isEqualTo(0)
    }

    @Test
    fun `a token that has run out is replaced without a word`() = runBlocking<Unit> {
        silent = 1
        assertThat(app.repository.served(news, source)!!.open(converted = false, afresh = false)!!.url).isEqualTo("http://cdn/ch7?play=1")
        assertThat(portal.requests.count { it.query["action"] == "handshake" }).isEqualTo(2)
        // One that says nothing either way has no stream.
        silent = 2
        assertThat(whyNot()).contains("no stream for this channel")
    }

    @Test
    fun `a portal that isn't there is not one that refuses the MAC address`() {
        portal.close()
        assertThat(whyNot()).contains("Can't reach the portal")
        val result = runBlocking { app.repository.syncLive(source, nowUtcMillis = 1) } as SyncResult.Failed
        assertThat(result.reason).contains("Can't reach the portal")
    }

    @Test
    fun `a portal has no other version of a channel`() = runBlocking<Unit> {
        val viewing = app.repository.served(news, source)!!
        assertThat(viewing.converts).isFalse()
        assertThat(viewing.open(converted = true, afresh = false)).isNull()
        assertThat(links).isEqualTo(0)
    }

    /** Shown as a category up to 0.15.8, it was the first one, and the page it opened on. No channel is ever in it. */
    @Test
    fun `a portal's own entry for all channels is no category`() = runBlocking<Unit> {
        db.sources().insert(source)
        db.categories().upsertAll(listOf(Category(id = "*", sourceId = 5, name = "All", kind = StreamKind.LIVE)))
        assertThat(app.repository.syncLive(source, nowUtcMillis = 1)).isEqualTo(SyncResult.Success(1, 0, 0))
        assertThat(app.repository.liveCategories().map { it.name }).containsExactly("News")
        assertThat(app.repository.listedChannels().map { it.name }).containsExactly("Harbour News")
    }

    @Test
    fun `other providers' channels play from the address they came with`() {
        for (kind in listOf(SourceKind.XTREAM, SourceKind.M3U)) assertThat(app.repository.served(news, source.copy(kind = kind))).isNull()
        assertThat(app.repository.served(news, null)).isNull()
    }
}
