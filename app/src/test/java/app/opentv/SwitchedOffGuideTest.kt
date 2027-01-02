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
import app.opentv.data.model.EpgChannelAlias
import app.opentv.data.model.EpgFeed
import app.opentv.data.model.Programme
import app.opentv.data.model.Source
import app.opentv.data.model.SourceKind
import app.opentv.data.remote.XtreamApi
import app.opentv.data.repo.EpgRepository
import app.opentv.data.repo.ViewerRules
import com.google.common.truth.Truth.assertThat
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.last
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * A guide that is switched off in Settings → TV guide: nothing of it is shown or matched, its listings
 * stay on disk, and they are back without a download when it is switched on again.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33])
class SwitchedOffGuideTest {

    private val hour = 3_600_000L
    private val now = 1_800_000_000_000L
    private val settings = AppSettings.get(ApplicationProvider.getApplicationContext())
    private val requested = CopyOnWriteArrayList<String>()
    private lateinit var db: OpenTvDatabase
    private lateinit var epg: EpgRepository
    private var kept = 0L
    private var switched = 0L

    @Before
    fun setUp() = runBlocking<Unit> {
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), OpenTvDatabase::class.java)
            .allowMainThreadQueries().build()
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            requested += chain.request().url.host
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(503).message("Down")
                .body("".toResponseBody()).build()
        }.build()
        epg = EpgRepository(
            programmeDao = db.programmes(), feedDao = db.epgFeeds(), aliasDao = db.epgAliases(), channelDao = db.channels(),
            sourceDao = db.sources(), api = XtreamApi(http), http = http, settings = settings,
        )
        kept = db.epgFeeds().insert(EpgFeed(name = "Kept", url = "http://kept.example/g.xml", lastSyncMillis = now))
        switched = db.epgFeeds().insert(EpgFeed(name = "Switched", url = "http://switched.example/g.xml", lastSyncMillis = now))
        val source = db.sources().insert(Source(name = "P", kind = SourceKind.M3U, url = "http://p.example/list"))
        db.channels().upsertAll(listOf(channel(source, "Harbour One"), channel(source, "Bay Two")))
        guide(kept, "harbour.kept", "Harbour One")
        guide(switched, "bay.switched", "Bay Two")
        epg.runMatcher()
    }

    @After
    fun tearDown() = db.close()

    private fun channel(source: Long, name: String) = Channel(
        sourceId = source, streamId = name, name = name, displayName = name, groupKey = name.lowercase().replace(" ", ""),
        streamUrl = "http://p.example/$name", logoUrl = null, categoryId = null, number = null, epgChannelId = null,
    )

    private suspend fun guide(feed: Long, id: String, name: String) {
        db.epgAliases().upsertAll(listOf(EpgChannelAlias(feed, id, name, name.lowercase().replace(" ", ""))))
        db.programmes().upsertAll(
            listOf(-1, 0, 1).map { i ->
                Programme(
                    feedId = feed, epgChannelId = id, title = "Show $i of $id",
                    startUtcMillis = now + i * hour - 1, endUtcMillis = now + (i + 1) * hour - 1,
                )
            },
        )
    }

    private suspend fun matches() = db.channels().allForMatching().associate { it.name to it.matchedEpgId }

    /** The guide channels that turn up in each way of reading the guide. */
    private suspend fun shown(): Map<String, Set<String>> {
        val both = listOf("harbour.kept", "bay.switched")
        return mapOf(
            "grid" to epg.observeWindow(now, now + hour).first().ids(),
            "one category" to epg.observeWindowFor(both, now, now + hour).first().ids(),
            "now" to epg.observeNow(now).first().ids(),
            "upcoming" to both.flatMap { epg.upcoming(it, now) }.ids(),
            "catch-up" to both.flatMap { epg.finished(listOf(it), now) }.ids(),
            "search" to epg.searchProgrammes("Show", now, ViewerRules().over(emptyList())).last().mapTo(HashSet()) { it.programme.epgChannelId },
            "guide channels to pick" to (epg.searchGuideChannels("harbour") + epg.searchGuideChannels("bay")).mapTo(HashSet()) { it.epgId },
            "has programmes" to db.programmes().withProgrammes(both, now).toSet(),
        )
    }

    private suspend fun switch(guide: Long, on: Boolean): Pair<Int, Int> {
        epg.setFeedEnabled(guide, on)
        return epg.runMatcher()
    }

    private fun List<Programme>.ids() = mapTo(HashSet()) { it.epgChannelId }

    @Test
    fun `it is shown nowhere, and everywhere again when it is back on`() = runBlocking<Unit> {
        shown().forEach { (where, ids) -> assertThat(where to ids).isEqualTo(where to setOf("harbour.kept", "bay.switched")) }

        switch(switched, false)
        shown().forEach { (where, ids) -> assertThat(where to ids).isEqualTo(where to setOf("harbour.kept")) }
        assertThat(db.programmes().countForFeed(switched)).isEqualTo(3)

        switch(switched, true)
        shown().forEach { (where, ids) -> assertThat(where to ids).isEqualTo(where to setOf("harbour.kept", "bay.switched")) }
        assertThat(requested).isEmpty()
    }

    @Test
    fun `channels are matched again among the guides that are on`() = runBlocking<Unit> {
        // Both guides have the channel under ids of their own: two answers, so none.
        guide(kept, "bay.kept", "Bay Two")
        epg.runMatcher()
        assertThat(matches()["Bay Two"]).isNull()

        assertThat(switch(switched, false)).isEqualTo(2 to 2)
        assertThat(matches()).containsExactly("Harbour One", "harbour.kept", "Bay Two", "bay.kept")

        assertThat(switch(kept, false)).isEqualTo(0 to 2)
        assertThat(matches().values.filterNotNull()).isEmpty()

        assertThat(switch(switched, true)).isEqualTo(1 to 2)
        assertThat(matches()["Bay Two"]).isEqualTo("bay.switched")
    }

    @Test
    fun `with no names the provider and chosen ids still work and old guesses are forgotten`() = runBlocking<Unit> {
        val rows = db.channels().allForMatching().associateBy { it.name }
        val harbour = rows.getValue("Harbour One")
        val bay = rows.getValue("Bay Two")
        assertThat(matches().values.filterNotNull()).hasSize(2)
        db.channels().upsertAll(listOf(harbour.copy(epgChannelId = "harbour.kept")))
        db.channels().setEpgOverride(bay.id, "bay.switched")
        db.epgAliases().deleteForFeed(kept)
        db.epgAliases().deleteForFeed(switched)

        assertThat(epg.runMatcher()).isEqualTo(2 to 2)
        assertThat(matches().values.filterNotNull()).isEmpty()
        assertThat(db.channels().byId(harbour.id)?.epgChannelId).isEqualTo("harbour.kept")
        assertThat(db.channels().byId(bay.id)?.epgOverrideId).isEqualTo("bay.switched")
        assertThat(switch(switched, false)).isEqualTo(1 to 2)

        guide(kept, "bay.kept", "Bay Two")
        assertThat(epg.runMatcher()).isEqualTo(2 to 2)
        assertThat(matches()["Bay Two"]).isEqualTo("bay.kept")
    }

    @Test
    fun `removing a guide matches its channels again`() = runBlocking<Unit> {
        guide(kept, "bay.kept", "Bay Two")
        epg.runMatcher()
        epg.removeFeed(db.epgFeeds().all().first { it.id == switched })
        epg.runMatcher()
        assertThat(matches()["Bay Two"]).isEqualTo("bay.kept")
        assertThat(db.programmes().countForFeed(switched)).isEqualTo(0)
    }

    @Test
    fun `the guide's version changes with every switch, and back`() = runBlocking<Unit> {
        val before = db.programmes().observeGuideVersion().first()
        switch(switched, false)
        assertThat(db.programmes().observeGuideVersion().first()).isNotEqualTo(before)
        switch(switched, true)
        assertThat(db.programmes().observeGuideVersion().first()).isEqualTo(before)
    }

    @Test
    fun `what is hidden is cleared by age even when no guide is on`() = runBlocking<Unit> {
        // Weeks on, all of it is over and past what is kept for catch-up.
        val later = now + 60 * 24 * hour
        db.epgFeeds().markSynced(kept, 0, 0, 0)
        switch(switched, false)
        // The guide that is on can't be downloaded: what there is of it stays.
        assertThat(epg.syncAll(later).feedsSucceeded).isEqualTo(0)
        assertThat(db.programmes().countForFeed(switched)).isEqualTo(0)
        assertThat(db.programmes().countForFeed(kept)).isEqualTo(3)
    }

    @Test
    fun `a guide channel picked by hand knows that its guide is off`() = runBlocking<Unit> {
        assertThat(epg.switchedOffGuideOf("bay.switched")).isNull()
        switch(switched, false)
        assertThat(epg.switchedOffGuideOf("bay.switched")).isEqualTo("Switched")
        assertThat(epg.switchedOffGuideOf("harbour.kept")).isNull()
        assertThat(epg.switchedOffGuideOf("unheard.of")).isNull()
        // Another guide that is on has the same channel.
        guide(kept, "bay.switched", "Bay Two")
        assertThat(epg.switchedOffGuideOf("bay.switched")).isNull()
    }

    @Test
    fun `only a guide that is out of date is downloaded`() = runBlocking<Unit> {
        val interval = settings.epgRefreshHours.value * hour
        val feeds = db.epgFeeds()
        feeds.markSynced(switched, now - interval, 0, 0)
        assertThat(feeds.all().filter { epg.isDue(it, now) && it.enabled }.map { it.id }).containsExactly(switched)

        epg.syncAll(now, force = false)
        assertThat(requested).contains("switched.example")
        assertThat(requested).doesNotContain("kept.example")
    }
}
