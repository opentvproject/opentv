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
import app.opentv.data.repo.ViewerRules
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.last
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Two guides that have the same channel under the same id, as two accounts with one provider have. Every
 * way of reading the guide has each programme once: from the better guide, and from the other one where the
 * better one has nothing. Until 0.17.3 both were shown one after the other, the second at the wrong hour.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33])
class SameGuideTwiceTest {

    private val now = 1_800_000_000_000L
    private val settings = AppSettings.get(ApplicationProvider.getApplicationContext())
    private lateinit var db: OpenTvDatabase
    private lateinit var epg: EpgRepository

    @Before
    fun setUp() = runBlocking<Unit> {
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), OpenTvDatabase::class.java)
            .allowMainThreadQueries().build()
        val http = OkHttpClient()
        epg = EpgRepository(
            programmeDao = db.programmes(), feedDao = db.epgFeeds(), aliasDao = db.epgAliases(), channelDao = db.channels(),
            sourceDao = db.sources(), api = XtreamApi(http), http = http, settings = settings,
        )
        val source = db.sources().insert(Source(name = "P", kind = SourceKind.M3U, url = "http://p.example/list"))
        db.channels().upsertAll(
            listOf(
                Channel(
                    sourceId = source, streamId = "1", name = "Harbour One", displayName = "Harbour One", groupKey = "harbourone",
                    streamUrl = "http://p.example/1", logoUrl = null, categoryId = null, number = null, epgChannelId = ID,
                ),
            ),
        )
    }

    @After
    fun tearDown() {
        settings.setEpgOffset(ID, 0)
        db.close()
    }

    private suspend fun provider(name: String) = db.epgFeeds().insert(EpgFeed(name = name, providerSourceId = 1))
    private suspend fun own(name: String) = db.epgFeeds().insert(EpgFeed(name = name, url = "http://$name.example/g.xml"))
    private suspend fun builtIn(name: String) =
        db.epgFeeds().insert(EpgFeed(name = name, url = "http://$name.example/g.xml", builtIn = true))

    /** What guide [feed] has on the channel: when each programme begins and ends, in minutes from now, and its title. */
    private suspend fun guide(feed: Long, vararg programmes: Triple<Int, Int, String>, id: String = ID) =
        db.programmes().upsertAll(
            programmes.map { (from, to, title) ->
                Programme(
                    feedId = feed, epgChannelId = id, title = title,
                    startUtcMillis = now + from * MINUTE, endUtcMillis = now + to * MINUTE,
                )
            },
        )

    private suspend fun guide(feed: Long, name: String, late: Int = 0) = guide(
        feed,
        Triple(-120 + late, -60 + late, "Earlier $name"),
        Triple(-60 + late, 0 + late, "Before $name"),
        Triple(0 + late, 60 + late, "Now $name"),
        Triple(60 + late, 120 + late, "Next $name"),
    )

    /** The titles in each way of reading the guide, in the order they come in. */
    private suspend fun shown() = mapOf(
        "grid" to epg.observeWindowFor(listOf(ID), now, now + 120 * MINUTE).first().sortedBy { it.startUtcMillis },
        "every channel" to epg.observeWindow(now, now + 120 * MINUTE).first(),
        "now" to epg.observeNow(now).first(),
        "now and next" to epg.nowNext(listOf(ID), now).toList().filterNotNull(),
        "upcoming" to epg.upcoming(ID, now),
        "catch-up" to epg.finished(listOf(ID), now),
        "search" to epg.searchProgrammes("guide", now, ViewerRules().over(emptyList())).last().map { it.programme },
    ).mapValues { (_, programmes) -> programmes.map { it.title } }

    private fun assertShows(shown: Map<String, List<String>>, toCome: List<String>, over: List<String>) {
        for ((where, titles) in shown) {
            val expected = when (where) {
                "now" -> toCome.take(1)
                "now and next" -> toCome.take(2)
                "catch-up" -> over
                else -> toCome
            }
            assertWithMessage(where).that(titles).containsExactlyElementsIn(expected).inOrder()
        }
    }

    private suspend fun assertOnly(name: String) =
        assertShows(shown(), toCome = listOf("Now $name", "Next $name"), over = listOf("Before $name", "Earlier $name"))

    @Test
    fun `every programme is there once`() = runBlocking<Unit> {
        guide(provider("A"), "guide A")
        guide(provider("B"), "guide B")
        assertOnly("guide A")
    }

    @Test
    fun `also when they don't agree on the minute`() = runBlocking<Unit> {
        guide(provider("A"), "guide A")
        guide(provider("B"), "guide B", late = 5)
        assertOnly("guide A")
    }

    @Test
    fun `the viewer's own guide goes first, then the provider's, and the built-in one last`() = runBlocking<Unit> {
        val builtIn = builtIn("free").also { guide(it, "guide free", late = -3) }
        assertOnly("guide free")
        val provider = provider("A").also { guide(it, "guide A", late = -2) }
        assertOnly("guide A")
        val own = own("mine").also { guide(it, "guide mine", late = -1) }
        // Newer than the one before, so that one stays.
        val other = own("other").also { guide(it, "guide other") }
        assertOnly("guide mine")

        // Each makes room for the next when it is switched off, and takes its place again.
        epg.setFeedEnabled(own, false)
        assertOnly("guide other")
        epg.setFeedEnabled(other, false)
        assertOnly("guide A")
        epg.setFeedEnabled(provider, false)
        assertOnly("guide free")
        epg.setFeedEnabled(provider, true)
        assertOnly("guide A")
        epg.setFeedEnabled(own, true)
        epg.setFeedEnabled(builtIn, false)
        assertOnly("guide mine")
    }

    @Test
    fun `where the better guide has nothing, the other one fills in`() = runBlocking<Unit> {
        val better = own("mine")
        val other = provider("A")
        guide(better, Triple(-60, 0, "Before guide"), Triple(0, 30, "Now guide"), Triple(60, 90, "Later guide"))
        guide(
            other,
            Triple(-240, -180, "Long ago, other guide"),
            // Reaches into what the better one has, so there's no room for it.
            Triple(-120, -50, "Covered, other guide"),
            Triple(0, 30, "Now, other guide"),
            Triple(30, 60, "In between, other guide"),
            Triple(60, 75, "Later, other guide"),
            Triple(75, 90, "Later still, other guide"),
            Triple(90, 120, "At the end, other guide"),
        )
        assertShows(
            shown(),
            toCome = listOf("Now guide", "In between, other guide", "Later guide", "At the end, other guide"),
            over = listOf("Before guide", "Long ago, other guide"),
        )
    }

    @Test
    fun `short programmes in the other guide don't push the next one out`() = runBlocking<Unit> {
        guide(own("mine"), Triple(0, 60, "Now guide"), Triple(60, 120, "Next guide"))
        guide(provider("A"), *Array(24) { Triple(it * 5, it * 5 + 5, "Bulletin $it, other guide") })
        assertThat(epg.nowNext(listOf(ID), now).toList().map { it?.title }).containsExactly("Now guide", "Next guide").inOrder()
        assertThat(epg.upcoming(ID, now, limit = 2).map { it.title }).containsExactly("Now guide", "Next guide").inOrder()
    }

    @Test
    fun `other channels have nothing to do with it`() = runBlocking<Unit> {
        guide(own("mine"), "guide mine")
        guide(provider("A"), Triple(0, 60, "Somewhere else"), id = "bay")
        assertThat(epg.upcoming("bay", now).map { it.title }).containsExactly("Somewhere else")
        assertThat(epg.observeWindow(now, now + MINUTE).first().map { it.title }).containsExactly("Somewhere else", "Now guide mine")
    }

    @Test
    fun `a time correction moves both`() = runBlocking<Unit> {
        guide(provider("A"), "guide A")
        guide(provider("B"), "guide B", late = 5)
        settings.setEpgOffset(ID, 60)
        assertThat(epg.nowNext(listOf(ID), now).toList().map { it?.title }).containsExactly("Before guide A", "Now guide A").inOrder()
        assertThat(epg.observeWindowFor(listOf(ID), now, now + 60 * MINUTE).first().map { it.title }).containsExactly("Before guide A")
    }

    private companion object {
        const val ID = "harbour"
        const val MINUTE = 60_000L
    }
}
