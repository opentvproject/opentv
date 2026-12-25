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
import app.opentv.core.AppSettings.PlaylistMode
import app.opentv.data.db.OpenTvDatabase
import app.opentv.data.model.Source
import app.opentv.data.model.SourceKind
import app.opentv.data.remote.XtreamApi
import app.opentv.data.repo.EpgRepository
import app.opentv.testing.FakeHttpServer
import app.opentv.testing.FakeHttpServer.Response
import app.opentv.testing.TestCatalog
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * A list and a guide that have nothing in common but the names of the channels. Tvheadend gives its
 * channels ids of its own, which a guide from elsewhere doesn't know (issue #156).
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33])
class GuideByNameTest {
    /** 15 January 2027, 08:00 UTC. */
    private val now = 1_800_000_000_000L
    private val settings = AppSettings.get(ApplicationProvider.getApplicationContext())
    private val http = OkHttpClient()
    private lateinit var db: OpenTvDatabase
    private lateinit var app: TestCatalog
    private lateinit var epg: EpgRepository

    private val pages = HashMap<String, String>()
    private val server = FakeHttpServer { asked -> pages[asked.path]?.let { Response(200, it, "text/plain") } ?: Response(404) }

    @Before
    fun setUp() {
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), OpenTvDatabase::class.java)
            .allowMainThreadQueries().build()
        app = TestCatalog(db, settings, http)
        epg = EpgRepository(
            programmeDao = db.programmes(), feedDao = db.epgFeeds(), aliasDao = db.epgAliases(), channelDao = db.channels(),
            sourceDao = db.sources(), api = XtreamApi(http), http = http, settings = settings,
        )
    }

    @After
    fun tearDown() {
        settings.setPlaylistMode(PlaylistMode.MERGED)
        app.close()
        db.close()
        server.close()
    }

    private fun idOf(number: Int) = "%032x".format(number)

    /** Tvheadend's list of these channels, and its own guide, which knows their names but not what is on. */
    private suspend fun tvheadendWith(vararg names: String, mode: PlaylistMode) {
        settings.setPlaylistMode(mode)
        pages["/playlist/channels"] = names.withIndex().joinToString("\n", prefix = "#EXTM3U\n") { (i, name) ->
            "#EXTINF:-1 tvg-id=\"${idOf(i)}\" tvg-chno=\"${i + 1}\",$name\n${server.url}/stream/channelid/$i?profile=pass"
        }
        pages["/xmltv/channels"] = guide(*names.mapIndexed { i, name -> idOf(i) to name }.toTypedArray(), filled = false)
        val source = Source(
            name = "Tvheadend", kind = SourceKind.M3U, url = "${server.url}/playlist/channels", epgUrl = "${server.url}/xmltv/channels",
        )
        app.repository.syncLive(source.copy(id = db.sources().insert(source)), now)
    }

    /** What is on is called like the channel's id. */
    private fun guide(vararg channels: Pair<String, String>, filled: Boolean = true) = buildString {
        append("<tv>")
        for ((id, name) in channels) append("""<channel id="$id"><display-name>$name</display-name></channel>""")
        if (filled) for ((id, _) in channels) {
            append("""<programme start="20270115070000 +0000" stop="20270115100000 +0000" channel="$id"><title>On $id</title></programme>""")
        }
        append("</tv>")
    }

    private suspend fun addOwnGuide(vararg channels: Pair<String, String>) = addOwnGuide(guide(*channels))

    private suspend fun addOwnGuide(xml: String) {
        pages["/own.xml"] = xml
        epg.addCustomFeed("My own", "${server.url}/own.xml")
        epg.syncAll(now, force = true)
    }

    private suspend fun onNow() =
        db.channels().allForMatching().associate { it.name to epg.nowNext(it.epgCandidates, now).first?.title }

    @Test
    fun `a channel the guide has in two qualities has a guide in both`() = runBlocking<Unit> {
        tvheadendWith("Harbour One", "Harbour One HD", "Quay News HD", "Lighthouse", mode = PlaylistMode.ORIGINAL)
        addOwnGuide(
            "one.uk" to "Harbour One", "onehd.uk" to "Harbour One HD",
            "quay.uk" to "Quay News", "quayhd.uk" to "Quay News HD",
            "light.uk" to "Lighthouse", "lighthd.uk" to "Lighthouse HD",
        )
        assertThat(onNow()).containsExactly(
            "Harbour One", "On one.uk", "Harbour One HD", "On onehd.uk",
            "Quay News HD", "On quayhd.uk", "Lighthouse", "On light.uk",
        )
    }

    @Test
    fun `copies that are one row in the list go by one guide`() = runBlocking<Unit> {
        tvheadendWith("Harbour One", "Harbour One HD", "Lighthouse", mode = PlaylistMode.MERGED)
        addOwnGuide(
            "one.uk" to "Harbour One", "onehd.uk" to "Harbour One HD",
            "light.uk" to "Lighthouse", "lighthd.uk" to "Lighthouse HD",
        )
        assertThat(onNow()).containsExactly(
            "Harbour One", "On onehd.uk", "Harbour One HD", "On onehd.uk", "Lighthouse", "On light.uk",
        )
    }

    @Test
    fun `of two guides that know a channel it stays with the first one`() = runBlocking<Unit> {
        tvheadendWith("Harbour One", mode = PlaylistMode.ORIGINAL)
        addOwnGuide("one.uk" to "Harbour One")
        pages["/other.xml"] = guide("harbour1.uk" to "Harbour One")
        epg.addCustomFeed("My other", "${server.url}/other.xml")
        epg.syncAll(now, force = true)
        assertThat(onNow()).containsExactly("Harbour One", "On one.uk")
        // Now only the first one is written anew, behind the other.
        pages.remove("/other.xml")
        epg.syncAll(now, force = true)
        assertThat(onNow()).containsExactly("Harbour One", "On one.uk")
    }

    /** In this order the American ones have their channels' names. */
    @Test
    fun `a guide that puts the number in front of its names is found by the names after it`() = runBlocking<Unit> {
        tvheadendWith("WHBR", "Harbour News HD", "Quay", mode = PlaylistMode.ORIGINAL)
        addOwnGuide(
            guide("I7.test" to "7 WHBR", "I8.test" to "8.1 HBRN", "I9.test" to "Quay", "I10.test" to "Quay West")
                .replace(">7 WHBR<", ">7 WHBR</display-name><display-name>7</display-name><display-name>WHBR<")
                .replace(">8.1 HBRN<", ">8.1 HBRN</display-name><display-name>HBRN</display-name><display-name>Harbour News<")
                // What is a channel's first name stays its own.
                .replace(">Quay West<", ">Quay West</display-name><display-name>Quay<"),
        )
        assertThat(onNow()).containsExactly("WHBR", "On I7.test", "Harbour News HD", "On I8.test", "Quay", "On I9.test")
        // And by any of them when it is picked by hand.
        assertThat(epg.searchGuideChannels("harbour").map { it.names to it.epgId })
            .containsExactly(listOf("HBRN", "Harbour News") to "I8.test", listOf("Harbour News HD") to idOf(1))
    }

    @Test
    fun `a guide without programmes doesn't stand in the way of one that has some`() = runBlocking<Unit> {
        for (mode in PlaylistMode.entries) {
            tvheadendWith("Harbour One", "Quay News HD", "Lighthouse Channel", mode = mode)
            addOwnGuide("one.uk" to "Harbour One", "quay.uk" to "Quay News", "light.uk" to "Lighthouse")
            assertWithMessage(mode.name).that(onNow()).containsExactly(
                "Harbour One", "On one.uk", "Quay News HD", "On quay.uk", "Lighthouse Channel", "On light.uk",
            )
            db.clearAllTables()
        }
    }
}
