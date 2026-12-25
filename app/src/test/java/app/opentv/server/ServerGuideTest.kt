/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.server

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
import app.opentv.data.remote.XtreamApi
import app.opentv.data.repo.EpgRepository
import app.opentv.server.JellyfinTestServers.Companion.channel
import app.opentv.testing.FakeHttpServer
import com.google.common.truth.Truth.assertThat
import java.io.IOException
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The guide a media server has for its own channels, beside the guides that come as files. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33])
class ServerGuideTest {

    private val hour = 3_600_000L
    private val day = 24 * hour
    private val now = 1_800_000_000_000L

    private lateinit var db: OpenTvDatabase
    private lateinit var epg: EpgRepository
    private var sourceId = 0L

    /** What is on, by start time. A test changes it as a broadcaster would. */
    private var schedule = (0 until 3 * 24).associate { now - hour + it * hour to "Hour $it" }
    private val asked = ArrayList<Pair<Long, Long>>()
    private var fails = false

    private val tunerGuide = FakeHttpServer { FakeHttpServer.Response(200, tunerXml, "application/xml") }
    private var tunerXml = ""

    @Before
    fun setUp() = runBlocking {
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), OpenTvDatabase::class.java)
            .allowMainThreadQueries().build()
        val http = OkHttpClient()
        epg = EpgRepository(
            programmeDao = db.programmes(), feedDao = db.epgFeeds(), aliasDao = db.epgAliases(), channelDao = db.channels(),
            sourceDao = db.sources(), api = XtreamApi(http), http = http,
            settings = AppSettings.get(ApplicationProvider.getApplicationContext()),
            serverGuide = { _, feedId, from, to ->
                asked += from to to
                if (fails) throw IOException("Attic isn't answering.")
                schedule.filterKeys { it < to && it + hour > from }.map { (start, title) ->
                    Programme(feedId = feedId, epgChannelId = "c1", title = title, startUtcMillis = start, endUtcMillis = start + hour)
                }
            },
            tunerGuide = { "${tunerGuide.url}/api/xmltv?DeviceAuth=today" },
        )
        sourceId = db.sources().insert(Source(name = "Attic", kind = SourceKind.JELLYFIN, url = "http://nas", authToken = "x"))
    }

    @After
    fun tearDown() {
        db.close()
        tunerGuide.close()
    }

    private suspend fun titles() = db.programmes().upcoming("c1", now - day, 500).map { it.title }

    @Test
    fun `a server without a tuner has no guide`() = runBlocking<Unit> {
        epg.syncAll(now)
        assertThat(db.epgFeeds().forProvider(sourceId)).isNull()
        assertThat(asked).isEmpty()
    }

    @Test
    fun `the guide is asked for a day at a time, until there is no more`() = runBlocking<Unit> {
        db.channels().upsertAll(listOf(channel("c1").copy(sourceId = sourceId)))
        val summary = epg.syncAll(now)
        assertThat(summary.feedsFailed).isEqualTo(0)
        assertThat(titles()).hasSize(3 * 24)
        assertThat(asked.first()).isEqualTo(now - 2 * hour to now - 2 * hour + day)
        assertThat(asked).hasSize(5)
        // Its own channel has a guide, and so has the same channel from somewhere else.
        assertThat(summary.channelsMatched).isEqualTo(1)
        val iptv = db.sources().insert(Source(name = "P", kind = SourceKind.XTREAM, url = "http://panel", syncLive = false))
        db.channels().upsertAll(listOf(channel("99").copy(sourceId = iptv, name = "UK| BBC ONE FHD", epgChannelId = null)))
        epg.runMatcher()
        assertThat(db.channels().forSource(iptv).single().matchedEpgId).isEqualTo("c1")
    }

    @Test
    fun `a programme that moved doesn't leave its old self behind`() = runBlocking<Unit> {
        db.channels().upsertAll(listOf(channel("c1").copy(sourceId = sourceId)))
        epg.syncAll(now)
        schedule = schedule.mapKeys { (start, _) -> start + 600_000 }
        epg.syncAll(now, force = true)
        assertThat(db.programmes().upcoming("c1", now - day, 500).map { it.startUtcMillis }).containsExactlyElementsIn(schedule.keys)
    }

    @Test
    fun `a server that doesn't answer leaves the guide as it was`() = runBlocking<Unit> {
        db.channels().upsertAll(listOf(channel("c1").copy(sourceId = sourceId)))
        epg.syncAll(now)
        fails = true
        assertThat(epg.syncAll(now, force = true).feedsFailed).isEqualTo(1)
        assertThat(titles()).hasSize(3 * 24)
        assertThat(db.epgFeeds().forProvider(sourceId)!!.lastSyncMillis).isEqualTo(now)

        fails = false
        schedule = emptyMap()
        epg.syncAll(now, force = true)
        assertThat(titles()).hasSize(3 * 24)
    }

    // ---- A tuner's guide ----

    private suspend fun tuner(): Long {
        val id = db.sources().insert(Source(name = "Loft", kind = SourceKind.HDHOMERUN, url = "http://192.168.1.20", serverId = "10A1B2C3"))
        db.channels().upsertAll(
            listOf("5.1" to "WNYW-HD", "7" to "Dave", "8.1" to "WABC").map { (number, name) ->
                channel(number).copy(sourceId = id, name = name, epgChannelId = null, cmd = null, streamUrl = "http://192.168.1.20:5004/auto/v$number")
            },
        )
        tunerXml = """<tv>
            <channel id="US28055"><display-name>FOX 5 New York</display-name><display-name>5.1</display-name></channel>
            <channel id="GB11"><display-name>Dave</display-name></channel>
            <channel id="US9"><display-name>Somewhere else</display-name><lcn>99</lcn></channel>
            <programme channel="US28055" start="20270115073000 +0000" stop="20270115090000 +0000"><title>Morning news</title></programme>
            <programme channel="GB11" start="20270115073000 +0000" stop="20270115090000 +0000"><title>Comedy</title></programme>
            </tv>"""
        return id
    }

    @Test
    fun `a tuner's channels are found in its guide by number, or else by name`() = runBlocking<Unit> {
        val id = tuner()
        assertThat(epg.syncAll(now).feedsFailed).isEqualTo(0)
        assertThat(db.channels().forSource(id).associate { it.name to it.matchedEpgId })
            .containsExactly("WNYW-HD", "US28055", "Dave", "GB11", "WABC", null)
        assertThat(db.programmes().upcoming("US28055", now - day, 10).map { it.title }).containsExactly("Morning news")
        assertThat(tunerGuide.requests.single().query).containsExactly("DeviceAuth", "today")
    }

    @Test
    fun `a channel that a provider has as well as a server and a tuner has a guide everywhere`() = runBlocking<Unit> {
        val iptv = db.sources().insert(Source(name = "P", kind = SourceKind.M3U, url = "http://panel"))
        db.channels().upsertAll(
            listOf("1" to "UK| Dave FHD", "2" to "UK| BBC ONE FHD").map { (id, name) ->
                channel(id).copy(sourceId = iptv, name = name, epgChannelId = null)
            },
        )
        val free = db.epgFeeds().insert(EpgFeed(name = "Free guide", url = "http://127.0.0.1:9/uk.xml", lastSyncMillis = now))
        db.epgAliases().upsertAll(listOf(EpgChannelAlias(free, "dave.uk", "Dave", "dave")))
        db.programmes().upsertAll(
            listOf(Programme(feedId = free, epgChannelId = "dave.uk", title = "Panel show", startUtcMillis = now, endUtcMillis = now + hour)),
        )
        epg.runMatcher()
        suspend fun guides(source: Long) = db.channels().forSource(source).associate { it.name to it.matchedEpgId }
        assertThat(guides(iptv)).containsExactly("UK| Dave FHD", "dave.uk", "UK| BBC ONE FHD", null)

        db.channels().upsertAll(listOf(channel("c1").copy(sourceId = sourceId)))
        val loft = tuner()
        epg.syncAll(now)
        // The provider's channel keeps the guide it had, and gets one from home where it had none.
        assertThat(guides(iptv)).containsExactly("UK| Dave FHD", "dave.uk", "UK| BBC ONE FHD", "c1")
        assertThat(guides(loft)).containsExactly("WNYW-HD", "US28055", "Dave", "GB11", "WABC", null)
        assertThat(db.channels().forSource(sourceId).single().epgCandidates.first()).isEqualTo("c1")
    }

    @Test
    fun `its maker is asked about once a day, however often the other guides are`() = runBlocking<Unit> {
        tuner()
        epg.syncAll(now)
        epg.syncAll(now + 19 * hour)
        assertThat(tunerGuide.requests).hasSize(1)
        epg.syncAll(now + 21 * hour)
        assertThat(tunerGuide.requests).hasSize(2)
        // Somebody who presses Refresh means it.
        epg.syncAll(now + 22 * hour, force = true)
        assertThat(tunerGuide.requests).hasSize(3)
    }
}
